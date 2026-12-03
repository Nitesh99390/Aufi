package com.nitesh.auficlone.parser

import android.content.Context
import android.net.Uri
import android.text.Html
import android.webkit.CookieManager
import org.json.JSONObject
import org.jsoup.Jsoup
import net.dankito.readability4j.extended.Readability4JExtended
import org.jsoup.nodes.Document
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URI
import java.util.Locale
import java.util.zip.ZipInputStream

data class ExtractedChapter(
    val title: String,
    val sentences: List<String>,
    val nextUrl: String? = null,
    val prevUrl: String? = null,
    val sourceUrl: String? = null,
    val chapterNumber: Int = 1
)

object ContentExtractor {

    // Noise patterns commonly injected by WTR-LAB & web-novel sites (adblock banners, nav pills, AI model tags)
    private val NOISE_LINE_PATTERNS = listOf(
        Regex("(?i)ad\\s*blocker\\s*detected.*"),
        Regex("(?i)please\\s+disable\\s+your\\s+ad\\s*blocker.*"),
        Regex("(?i)problematic\\s+ad\\?.*"),
        Regex("(?i)become\\s+a\\s+contributor.*"),
        Regex("(?i)disable\\s+popup\\s+ads.*"),
        Regex("(?i)^(prev|next|contents|table\\s+of\\s+contents|edit\\s+terms|add\\s+to\\s+library|display|settings|more|read)$"),
        Regex("(?i)^prevch\\.?$"),
        Regex("(?i)^\\d+\\s*/\\s*\\d+\\s*\\d*\\.?\\d*%?\\s*(next|prev)?$"),
        Regex("(?i)^(web|web\\+|ai|webweb\\+ai)$"),
        Regex("(?i)^gemini[-\\w.]*$"),
        Regex("(?i)^#\\d+#\\d+.*")
    )

    private val INLINE_NOISE_PATTERNS = listOf(
        Regex("(?i)Ad\\s*Blocker\\s*Detected.*?becoming\\s+a\\s+contributor\\.?"),
        Regex("(?i)Please\\s+disable\\s+your\\s+ad\\s*blocker.*?free\\s+content\\.?"),
        Regex("(?i)Problematic\\s+ad\\?\\s*Report\\s+it\\s+here"),
        Regex("(?i)You\\s+can\\s+disable\\s+popup\\s+ads\\s+by\\s+becoming\\s+a\\s+contributor\\.?"),
        Regex("(?i)Become\\s+a\\s+contributor(#\\d+)*"),
        Regex("(?i)\\bPrevCh\\.\\s*\\d+\\s*/\\s*\\d+\\.?\\d*%?\\s*Next\\b"),
        Regex("(?i)\\bWebWeb\\+AI\\b"),
        Regex("(?i)\\bgemini-[a-z0-9.-]+\\b")
    )

    // Clean JS extractor injected into WebView — strips nav/adblock/model badges before reading paragraphs
    val EXTRACT_SCRIPT = """
        (function() {
            try {
                var clone = document.body.cloneNode(true);
                var removeSelectors = [
                    'script','style','noscript','iframe','svg','canvas','form','input','select','textarea',
                    'nav','header','footer','aside','button',
                    '.ads','.advertisement','.ad-container','.adblock','.ad-blocker','.ad-notice',
                    '.comments','#comments','.sidebar','.nav','.navbar','.pagination','.chapter-nav',
                    '.breadcrumb','.share','.social','.alert','.modal','.popup','.toast',
                    '.model-selector','.translation-mode','.chapter-controls','.reader-controls',
                    '[class*="adblock"]','[class*="ad-box"]','[id*="adblock"]','[class*="contributor"]'
                ].join(',');
                clone.querySelectorAll(removeSelectors).forEach(function(el) { el.remove(); });

                var preferredSelectors = [
                    '.chapter-body', '.chapter-content', '#chapter-content', '#chapter',
                    '.reading-content', '.entry-content', '.novel-content', '.chr-c',
                    '#chr-content', '.txt', '#txt', '.text-left', 'article', 'main', '.content', '#content'
                ];
                var container = null;
                var bestScore = 0;
                var multiWrapper = null;
                for (var s = 0; s < preferredSelectors.length; s++) {
                    var cands = clone.querySelectorAll(preferredSelectors[s]);
                    var validCands = [];
                    for (var k = 0; k < cands.length; k++) {
                        var cand = cands[k];
                        var txtLen = (cand.innerText || '').trim().length;
                        var pCount = cand.querySelectorAll('p').length;
                        var score = txtLen + pCount * 80;
                        if (txtLen > 200) {
                            validCands.push(cand);
                            if (score > bestScore) {
                                bestScore = score;
                                container = cand;
                            }
                        }
                    }
                    // Infinite-scroll novel pages (e.g. alicesw.com) append multiple chapter containers in one DOM!
                    if (validCands.length >= 2 && !multiWrapper) {
                        var wrap = document.createElement('div');
                        for (var m = 0; m < validCands.length; m++) {
                            wrap.appendChild(validCands[m].cloneNode(true));
                        }
                        multiWrapper = wrap;
                    }
                }
                if (multiWrapper && (multiWrapper.innerText || '').length > (container ? (container.innerText || '').length * 1.35 : 0)) {
                    container = multiWrapper;
                }
                // Detect infinite-scroll multi-chapter pages (e.g. alicesw.com with 第2章, 第3章, Chapter 2 in body)
                var bodyAllText = (clone.innerText || clone.textContent || '');
                var multiChMatches = bodyAllText.match(/(^|\n)\s*(第\s*[0-9一二三四五六七八九十百千万两]+\s*[章回节话卷集]|Chapter\s+\d+)/gi);
                if (multiChMatches && multiChMatches.length >= 2) {
                    var cLen = container ? (container.innerText || '').length : 0;
                    if (bodyAllText.length > cLen * 1.25) {
                        container = clone;
                    }
                }
                // Universal Readability fallback: pick highest text-density div/section on any unknown website
                if (!container) {
                    var divs = clone.querySelectorAll('div, section');
                    for (var d = 0; d < divs.length; d++) {
                        var el = divs[d];
                        var tLen = (el.innerText || '').trim().length;
                        if (tLen < 300) continue;
                        var linkLen = 0;
                        el.querySelectorAll('a').forEach(function(a) { linkLen += (a.innerText || '').length; });
                        if (linkLen > tLen * 0.35) continue;
                        var sc = tLen - linkLen * 2 + el.querySelectorAll('p').length * 60;
                        if (sc > bestScore) {
                            bestScore = sc;
                            container = el;
                        }
                    }
                }
                if (!container) container = clone;

                var heading = '';
                var hEl = container.querySelector('h1, h2, .chapter-title') || document.querySelector('h1, .chapter-title');
                if (hEl) heading = (hEl.innerText || '').replace(/\s+/g, ' ').trim();

                // Zero-missing-line extraction: WTR-LAB div[data-line] + <p> + <br> preservation
                var blocks = [];
                var dataLines = container.querySelectorAll('div[data-line]');
                if (dataLines.length >= 3) {
                    dataLines.forEach(function(n) {
                        var t = (n.innerText || n.textContent || '').replace(/\s+/g, ' ').trim();
                        if (t.length >= 2) blocks.push(t);
                    });
                }
                var pNodes = blocks.length >= 3 ? [] : container.querySelectorAll('h1, h2, h3, h4, p');
                if (pNodes.length >= 4) {
                    pNodes.forEach(function(n) {
                        var htmlWithNl = (n.innerHTML || '').replace(/<br\s*\/?>/gi, '\n');
                        var tmp = document.createElement('div');
                        tmp.innerHTML = htmlWithNl;
                        var parts = (tmp.innerText || tmp.textContent || '').split(/\n+/);
                        parts.forEach(function(pt) {
                            var clean = pt.replace(/\s+/g, ' ').trim();
                            if (clean.length >= 2) blocks.push(clean);
                        });
                    });
                }
                // If site puts text in <div>/<br> instead of <p>, capture every single line cleanly!
                var rawLines = (container.innerText || container.textContent || '').split(/\n+/)
                    .map(function(s) { return s.replace(/\s+/g, ' ').trim(); })
                    .filter(function(s) { return s.length >= 2; });
                if (blocks.join(' ').length < rawLines.join(' ').length * 0.65) {
                    blocks = rawLines;
                }

                // Find Next / Prev chapter links (English, Chinese, Hindi, Japanese, Korean + rel/id/class selectors)
                var nextUrl = '';
                var prevUrl = '';
                var relNext = document.querySelector('link[rel="next"], a[rel="next"], #next_chap, #next-chapter, .next-chapter a, a.next_page, a.btn-next, a.next');
                if (relNext && relNext.href && relNext.href.indexOf('javascript:') !== 0 && relNext.href !== window.location.href) {
                    nextUrl = relNext.href;
                }
                var links = document.querySelectorAll('a[href]');
                for (var i = 0; i < links.length; i++) {
                    var href = links[i].href || '';
                    if (!href || href.indexOf('javascript:') === 0 || href.indexOf('#') === 0 || href === window.location.href) continue;
                    var rawTxt = (links[i].innerText || links[i].textContent || links[i].getAttribute('aria-label') || links[i].title || '').replace(/\s+/g, ' ').trim();
                    var txt = rawTxt.toLowerCase();
                    var cls = ((links[i].className || '') + ' ' + (links[i].id || '')).toLowerCase();
                    if (!nextUrl && (
                        txt === 'next' || txt === 'next chapter' || txt === 'next page' || txt === 'next >' || txt === 'next »' || txt === '→' || txt === '»' ||
                        txt.indexOf('next chap') !== -1 || txt.indexOf('next page') !== -1 ||
                        rawTxt.indexOf('下一章') !== -1 || rawTxt.indexOf('下一页') !== -1 || rawTxt.indexOf('下章') !== -1 ||
                        rawTxt.indexOf('下页') !== -1 || rawTxt.indexOf('下一节') !== -1 || rawTxt.indexOf('下一篇') !== -1 ||
                        rawTxt.indexOf('下一话') !== -1 || rawTxt.indexOf('下一話') !== -1 || rawTxt.indexOf('下回') !== -1 ||
                        rawTxt.indexOf('अगला') !== -1 || rawTxt.indexOf('次の話') !== -1 || rawTxt.indexOf('다음화') !== -1 ||
                        cls.indexOf('next_chap') !== -1 || cls.indexOf('next-chap') !== -1 || cls.indexOf('btn-next') !== -1 || cls.indexOf('nextpage') !== -1
                    )) {
                        nextUrl = href;
                    }
                    if (!prevUrl && (
                        txt === 'prev' || txt === 'previous' || txt === 'prev chapter' || txt === '< prev' || txt.indexOf('prev chap') !== -1 ||
                        rawTxt.indexOf('上一章') !== -1 || rawTxt.indexOf('上一页') !== -1 || rawTxt.indexOf('上章') !== -1 ||
                        cls.indexOf('prev_chap') !== -1 || cls.indexOf('prev-chap') !== -1
                    )) {
                        prevUrl = href;
                    }
                }

                var cleanTitle = heading || document.title || 'Web Chapter';
                return JSON.stringify({
                    title: cleanTitle,
                    text: blocks.join('\n'),
                    nextUrl: nextUrl,
                    prevUrl: prevUrl
                });
            } catch (e) {
                return JSON.stringify({ title: document.title || 'Error', text: '', nextUrl: '', prevUrl: '' });
            }
        })();
    """.trimIndent()

    fun parseJsResult(rawResult: String?, currentUrl: String?, chapterNum: Int = 1): ExtractedChapter? {
        if (rawResult.isNullOrBlank() || rawResult == "null") return null
        return try {
            val unescaped = JSONObject("{\"v\":$rawResult}").getString("v")
            val obj = JSONObject(unescaped)
            val title = cleanTitle(obj.optString("title", "Web Chapter"))
            val text = obj.optString("text", "")
            val rawNext = obj.optString("nextUrl", "").ifBlank { null }
            val nextUrl = rawNext ?: inferNextChapterUrl(currentUrl)
            val prevUrl = obj.optString("prevUrl", "").ifBlank { null }
            val sentences = cleanAndSplitParagraphs(text)
            if (sentences.isEmpty()) null
            else ExtractedChapter(title, sentences, nextUrl, prevUrl, currentUrl, chapterNum)
        } catch (_: Exception) {
            null
        }
    }

    private val MULTI_CHAPTER_HEADING = Regex("^\\s*(第\\s*[0-9一二三四五六七八九十百千万两]+\\s*[章回节话卷集].*|Chapter\\s+\\d+.*|Ch\\.?\\s*\\d+.*|अध्याय\\s+\\d+.*)$", RegexOption.IGNORE_CASE)

    /**
     * Splits infinite-scroll multi-chapter pages (e.g. alicesw.com with 第2章, 第3章, 第4章 in one DOM)
     * into individual ExtractedChapter entries so Chapter List, TTS, and Translation all work seamlessly!
     */
    fun parseJsResults(rawResult: String?, currentUrl: String?): List<ExtractedChapter> {
        val single = parseJsResult(rawResult, currentUrl, 1) ?: return emptyList()
        val lines = single.sentences
        val headingIndices = ArrayList<Int>()
        for (i in lines.indices) {
            val line = lines[i].trim()
            if (line.length <= 65 && MULTI_CHAPTER_HEADING.matches(line)) {
                // Avoid splitting two adjacent heading lines
                if (headingIndices.isEmpty() || i - headingIndices.last() >= 5) {
                    headingIndices.add(i)
                }
            }
        }
        if (headingIndices.size < 2 && (headingIndices.isEmpty() || headingIndices[0] < 8)) {
            return listOf(single)
        }

        val out = ArrayList<ExtractedChapter>()
        // Capture Chapter 1 text before the first detected 第2章 heading if present
        if (headingIndices.first() >= 5) {
            val firstSlice = lines.subList(0, headingIndices.first())
            out.add(
                ExtractedChapter(
                    title = single.title,
                    sentences = firstSlice,
                    nextUrl = null,
                    prevUrl = single.prevUrl,
                    sourceUrl = currentUrl,
                    chapterNumber = 1
                )
            )
        }
        for (hIdx in headingIndices.indices) {
            val start = headingIndices[hIdx]
            val end = if (hIdx + 1 < headingIndices.size) headingIndices[hIdx + 1] else lines.size
            if (end - start < 3) continue
            val chTitle = cleanTitle(lines[start])
            val chSentences = lines.subList(start, end)
            val isLast = hIdx == headingIndices.lastIndex
            out.add(
                ExtractedChapter(
                    title = chTitle,
                    sentences = chSentences,
                    nextUrl = if (isLast) single.nextUrl else null,
                    prevUrl = if (out.isEmpty()) single.prevUrl else null,
                    sourceUrl = currentUrl,
                    chapterNumber = out.size + 1
                )
            )
        }
        return if (out.isNotEmpty()) out else listOf(single)
    }

    /**
     * Background HTTP chapter fetcher for Aufi-style 10-chapter auto-preloading!
     */
    fun fetchChapterFromUrl(url: String, chapterNum: Int): ExtractedChapter? {
        return try {
            val browserCookies = try {
                CookieManager.getInstance().getCookie(url).orEmpty()
            } catch (_: Throwable) { "" }
            val conn = Jsoup.connect(url)
                .userAgent("Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36")
                .timeout(15_000)
                .followRedirects(true)
            if (browserCookies.isNotBlank()) conn.header("Cookie", browserCookies)
            val doc: Document = conn.get()

            var nextUrl: String? = null
            var prevUrl: String? = null
            for (a in doc.select("a[href]")) {
                val absHref = a.absUrl("href")
                if (absHref.isBlank() || absHref == url) continue
                val txt = a.text().trim().lowercase(Locale.ROOT)
                val cls = a.className().lowercase(Locale.ROOT)
                if (nextUrl == null && (txt == "next" || txt == "next chapter" || txt.contains("next chap") || txt == "next >" || txt.contains("下一章") || txt.contains("下一页") || txt.contains("下章") || txt.contains("下一节") || cls.contains("next"))) {
                    nextUrl = absHref
                }
                if (prevUrl == null && (txt == "prev" || txt == "previous" || txt.contains("prev chap") || cls.contains("prev"))) {
                    prevUrl = absHref
                }
            }

            doc.select("script,style,noscript,iframe,svg,nav,header,footer,aside,button,form,select,.ads,.advertisement,.ad-container,.adblock,.comments,#comments,.sidebar,.pagination,.chapter-nav,.alert,.modal,.popup").remove()

            // Use Mozilla Firefox Readability4JExtended for universal ad-free extraction on ANY website!
            val article = try {
                Readability4JExtended(url, doc.outerHtml()).parse()
            } catch (_: Throwable) {
                null
            }
            val readabilityText = article?.textContent?.trim().orEmpty()
            val title = cleanTitle(article?.title?.takeIf { it.isNotBlank() } ?: doc.title())

            val sentences = if (readabilityText.length >= 160) {
                cleanAndSplitParagraphs(readabilityText)
            } else {
                val selectors = listOf(
                    ".chapter-body", ".chapter-content", "#chapter-content",
                    ".reading-content", ".entry-content", ".novel-content",
                    "article", "main", ".content"
                )
                val container = selectors.firstNotNullOfOrNull { sel ->
                    doc.selectFirst(sel)?.takeIf { it.text().length > 200 }
                } ?: doc.body()
                val rawBlocks = container.select("div[data-line], p")
                    .map { it.text().trim() }
                    .filter { it.length >= 2 }
                    .ifEmpty {
                        container.text().split(Regex("\\n+")).map { it.trim() }.filter { it.length > 10 }
                    }
                cleanAndSplitParagraphs(rawBlocks.joinToString("\n"))
            }
            if (sentences.size < 2) return null

            ExtractedChapter(
                title = title,
                sentences = sentences,
                nextUrl = nextUrl ?: inferNextChapterUrl(url),
                prevUrl = prevUrl,
                sourceUrl = url,
                chapterNumber = chapterNum
            )
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Reads local EPUB / TXT into clean individual chapters (real EPUB spine order!)
     */
    fun readLocalBookChapters(context: Context, uri: Uri, fileName: String): List<ExtractedChapter> {
        val lower = fileName.lowercase(Locale.ROOT)
        return if (lower.endsWith(".epub")) {
            readEpubChapters(context, uri, fileName)
        } else {
            readPlainTextChapters(context, uri, fileName)
        }
    }

    private fun readPlainTextChapters(context: Context, uri: Uri, fileName: String): List<ExtractedChapter> {
        val raw = StringBuilder()
        context.contentResolver.openInputStream(uri)?.use { input ->
            BufferedReader(InputStreamReader(input, Charsets.UTF_8)).useLines { lines ->
                lines.forEach { raw.append(it).append('\n') }
            }
        }
        val fullText = raw.toString().trim()
        if (fullText.isBlank()) return emptyList()

        val baseTitle = fileName.substringBeforeLast('.')
        // Split large TXT files into clean ~6000-char parts or natural Chapter headings
        val chapterRegex = Regex("(?m)^\\s*(Chapter\\s+\\d+[^\\n]*|Ch\\.?\\s*\\d+[^\\n]*|अध्याय\\s+\\d+[^\\n]*)")
        val matches = chapterRegex.findAll(fullText).toList()

        if (matches.size >= 2) {
            val out = ArrayList<ExtractedChapter>()
            for (i in matches.indices) {
                val start = matches[i].range.first
                val end = if (i + 1 < matches.size) matches[i + 1].range.first else fullText.length
                val chunk = fullText.substring(start, end).trim()
                val titleLine = matches[i].value.trim().take(80)
                val sentences = cleanAndSplitParagraphs(chunk)
                if (sentences.isNotEmpty()) {
                    out.add(ExtractedChapter(titleLine, sentences, chapterNumber = out.size + 1))
                }
            }
            if (out.isNotEmpty()) return out
        }

        // Fallback: split into comfortable 50-sentence parts so navigation is snappy
        val allSentences = cleanAndSplitParagraphs(fullText)
        if (allSentences.isEmpty()) return emptyList()
        if (allSentences.size <= 80) {
            return listOf(ExtractedChapter(baseTitle, allSentences, chapterNumber = 1))
        }
        return allSentences.chunked(60).mapIndexed { idx, part ->
            ExtractedChapter("$baseTitle — Part ${idx + 1}", part, chapterNumber = idx + 1)
        }
    }

    private fun isEpubTextEntry(name: String): Boolean {
        val l = name.lowercase(Locale.ROOT)
        return l.endsWith(".xhtml") || l.endsWith(".html") || l.endsWith(".htm") ||
            l.endsWith(".xml") || l.endsWith(".opf") || l.endsWith(".ncx")
    }

    private fun normalizeZipPath(path: String): String {
        val out = ArrayList<String>()
        for (seg in path.split('/')) {
            when (seg) {
                "", "." -> {}
                ".." -> if (out.isNotEmpty()) out.removeAt(out.lastIndex)
                else -> out.add(seg)
            }
        }
        return out.joinToString("/")
    }

    private fun readEpubChapters(context: Context, uri: Uri, fileName: String): List<ExtractedChapter> {
        val entries = LinkedHashMap<String, ByteArray>()
        context.contentResolver.openInputStream(uri)?.use { input ->
            ZipInputStream(input).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory && isEpubTextEntry(entry.name)) {
                        entries[entry.name] = zip.readBytes()
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
        }
        if (entries.isEmpty()) return emptyList()

        // Try reading OPF spine order for accurate chapter ordering
        val orderedHtmlPaths = ArrayList<String>()
        try {
            val containerXml = entries["META-INF/container.xml"]?.toString(Charsets.UTF_8)
            val opfPath = containerXml?.let {
                Regex("full-path=\"([^\"]+)\"").find(it)?.groupValues?.getOrNull(1)
            }
            val opfBytes = opfPath?.let { entries[it] }
                ?: entries.entries.firstOrNull { it.key.endsWith(".opf", true) }?.value
            val opfDir = opfPath?.substringBeforeLast('/', "")?.let { if (it.isEmpty()) "" else "$it/" } ?: ""

            if (opfBytes != null) {
                val opfText = opfBytes.toString(Charsets.UTF_8)
                val idToHref = HashMap<String, String>()
                Regex("<item\\b[^>]*>").findAll(opfText).forEach { m ->
                    val tag = m.value
                    val id = Regex("\\bid=[\"']([^\"']+)[\"']").find(tag)?.groupValues?.getOrNull(1)
                    val href = Regex("\\bhref=[\"']([^\"']+)[\"']").find(tag)?.groupValues?.getOrNull(1)
                    if (id != null && href != null) idToHref[id] = href
                }
                Regex("<itemref\\b[^>]*idref=[\"']([^\"']+)[\"']").findAll(opfText).forEach { m ->
                    val idref = m.groupValues[1]
                    val href = idToHref[idref] ?: return@forEach
                    val decoded = try { java.net.URLDecoder.decode(href.replace("+", "%2B"), "UTF-8") } catch (_: Throwable) { href }
                    val full = normalizeZipPath(opfDir + decoded)
                    val raw = normalizeZipPath(opfDir + href)
                    when {
                        entries.containsKey(full) -> orderedHtmlPaths.add(full)
                        entries.containsKey(raw) -> orderedHtmlPaths.add(raw)
                    }
                }
            }
        } catch (_: Throwable) {}

        val htmlKeys = if (orderedHtmlPaths.isNotEmpty()) {
            orderedHtmlPaths
        } else {
            entries.keys.filter {
                val l = it.lowercase(Locale.ROOT)
                l.endsWith(".xhtml") || l.endsWith(".html") || l.endsWith(".htm")
            }.sorted()
        }

        val chapters = ArrayList<ExtractedChapter>()
        val baseTitle = fileName.substringBeforeLast('.')
        for (path in htmlKeys) {
            val html = entries[path]?.toString(Charsets.UTF_8) ?: continue
            val doc = Jsoup.parse(html)
            doc.select("script,style,nav").remove()
            val heading = doc.selectFirst("h1, h2, h3, title")?.text()?.trim().orEmpty()
            val paragraphs = doc.select("p")
                .map { it.text().trim() }
                .filter { it.length >= 2 }
                .ifEmpty {
                    Html.fromHtml(doc.body().html(), Html.FROM_HTML_MODE_COMPACT)
                        .toString()
                        .split(Regex("\\n+"))
                        .map { it.trim() }
                        .filter { it.length >= 2 }
                }
            val sentences = cleanAndSplitParagraphs(paragraphs.joinToString("\n"))
            if (sentences.size >= 2) {
                val chTitle = cleanTitle(heading.ifBlank { "$baseTitle — Ch ${chapters.size + 1}" })
                chapters.add(ExtractedChapter(chTitle, sentences, chapterNumber = chapters.size + 1))
            }
        }
        return chapters
    }

    fun cleanAndSplitParagraphs(rawText: String): List<String> {
        val result = ArrayList<String>()
        val lines = rawText.split(Regex("\\r?\\n+"))
        for (rawLine in lines) {
            var line = rawLine.replace(Regex("\\s+"), " ").trim()
            if (line.length < 2) continue
            for (rx in INLINE_NOISE_PATTERNS) {
                line = rx.replace(line, " ").replace(Regex("\\s+"), " ").trim()
            }
            if (line.length < 2) continue
            // Separator lines like "-----" or "* * *" have nothing to read aloud
            if (line.none { it.isLetterOrDigit() }) continue
            if (NOISE_LINE_PATTERNS.any { it.matches(line) }) continue

            // Split long paragraphs into crisp sentences (English .!? / Hindi । / CJK 。！？)
            if (line.length > 260) {
                val parts = line.split(SENTENCE_SPLIT)
                    .map { it.trim() }
                    .filter { it.length >= 2 }
                    .flatMap { hardChunk(it) }
                result.addAll(parts)
            } else {
                result.add(line)
            }
        }
        return result
    }

    private val SENTENCE_SPLIT = Regex("(?<=[.!?।])\\s+|(?<=[。！？])")

    // TextToSpeech rejects input longer than getMaxSpeechInputLength() (4000), so never hand it a huge line
    private const val MAX_UTTERANCE_CHARS = 3000

    private fun hardChunk(text: String): List<String> {
        if (text.length <= MAX_UTTERANCE_CHARS) return listOf(text)
        val out = ArrayList<String>()
        var rest = text
        while (rest.length > MAX_UTTERANCE_CHARS) {
            val window = rest.substring(0, MAX_UTTERANCE_CHARS)
            val cut = window.lastIndexOfAny(charArrayOf(' ', ',', '，', '、', ';', '；')).let {
                if (it < MAX_UTTERANCE_CHARS / 2) MAX_UTTERANCE_CHARS else it + 1
            }
            out.add(rest.substring(0, cut).trim())
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) out.add(rest)
        return out.filter { it.isNotEmpty() }
    }


    /**
     * Detects Cloudflare / WTR-LAB IP security check or guest registration walls
     * so error/captcha pages are NEVER saved as fake chapters!
     */
    fun isBlockedOrChallengeText(sentences: List<String>): Boolean {
        if (sentences.isEmpty()) return true
        val sample = sentences.take(12).joinToString(" ").lowercase(Locale.ROOT)
        val markers = listOf(
            "unusual reading activity",
            "security check required",
            "complete the challenge below",
            "complete the security check",
            "loading security challenge",
            "ai translation requires registration",
            "guests can preview ai translation",
            "verify you are human",
            "checking if the site connection is secure"
        )
        return markers.any { sample.contains(it) }
    }

    fun cleanTitle(raw: String): String {
        var t = raw.replace(Regex("\\s+"), " ").trim()
        t = t.replace(Regex("(?i)\\s*[-|•]\\s*(wtr-lab|novelfire|novelbin|royal road).*$"), "").trim()
        return t.ifBlank { "Untitled Chapter" }
    }

    fun inferNextChapterUrl(currentUrl: String?): String? {
        if (currentUrl.isNullOrBlank()) return null
        val patterns = listOf(
            Regex("(?i)(chapter[-_/])(\\d+)"),
            Regex("(?i)(ch[-_/])(\\d+)"),
            Regex("(?i)(/c)(\\d+)(?=[./?#]|$)"),
            Regex("(?i)(/)(\\d+)(\\.html?)(?=[?#]|$)"),
            Regex("(?i)(/)(\\d+)(/?)(?=[?#]|$)")
        )
        for (rx in patterns) {
            val matches = rx.findAll(currentUrl).toList()
            val last = matches.lastOrNull() ?: continue
            val prefix = last.groupValues[1]
            val num = last.groupValues[2].toIntOrNull() ?: continue
            if (num in 0..50_000) {
                val suffix = last.groupValues.getOrNull(3).orEmpty()
                val replaced = prefix + (num + 1).toString() + suffix
                return currentUrl.substring(0, last.range.first) + replaced + currentUrl.substring(last.range.last + 1)
            }
        }
        return null
    }

    fun extractHost(url: String?): String {
        if (url.isNullOrBlank()) return "Local File"
        return try {
            URI(url).host?.removePrefix("www.") ?: "Web"
        } catch (_: Throwable) {
            "Web"
        }
    }
}
