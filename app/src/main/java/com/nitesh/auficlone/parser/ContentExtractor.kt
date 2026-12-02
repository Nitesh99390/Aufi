package com.nitesh.auficlone.parser

import android.content.Context
import android.net.Uri
import android.text.Html
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.zip.ZipInputStream

data class ExtractedChapter(
    val id: String,
    val title: String,
    val sentences: List<String>,
    val nextUrl: String? = null,
    val sourceUrl: String? = null
)

object ContentExtractor {

    // Smart JS extractor tuned for wtr-lab.com and general webnovel sites
    val EXTRACT_SCRIPT = """
        (function() {
            try {
                var clone = document.body.cloneNode(true);
                var removeSelectors = [
                    'script', 'style', 'noscript', 'iframe', 'svg',
                    'nav', 'header', 'footer', 'aside', 'button', 'select', 'input', 'form',
                    '.ads', '.advertisement', '.ad-container', '.ad-wrapper', '[class*="ad-"]', '[id*="ad-"]',
                    '.comments', '#comments', '.sidebar', '.chapter-nav', '.nav-links', '.pagination',
                    '.breadcrumb', '.breadcrumbs', '.share', '.social', '.toolbar', '.menu',
                    '[class*="unlock"]', '[class*="contributor"]', '[class*="report"]'
                ].join(', ');
                clone.querySelectorAll(removeSelectors).forEach(function(el) { el.remove(); });

                var containerSelectors = [
                    '.chapter-body', '.chapter-content', '#chapter-content',
                    '.novel-content', '.reading-content', '.entry-content',
                    'article', 'main', '.content'
                ];
                var container = null;
                for (var i = 0; i < containerSelectors.length; i++) {
                    var found = clone.querySelector(containerSelectors[i]);
                    if (found && (found.innerText || '').trim().length > 200) {
                        container = found;
                        break;
                    }
                }
                if (!container) container = clone;

                var junkPatterns = [
                    /ad blocker detected/i,
                    /disable your ad blocker/i,
                    /problematic ad\?/i,
                    /become a contributor/i,
                    /^prevch\.?$/i,
                    /^next$/i,
                    /^prev$/i,
                    /^web\s*web\+?ai/i,
                    /^gemini-\d/i,
                    /^\d+\s*\/\s*\d+/,
                    /^\d+(\.\d+)?%\s*(next|prev)?$/i
                ];

                function isJunk(t) {
                    if (!t || t.length < 15) return true;
                    for (var j = 0; j < junkPatterns.length; j++) {
                        if (junkPatterns[j].test(t)) return true;
                    }
                    return false;
                }

                var blocks = [];
                var nodes = container.querySelectorAll('p, h1, h2, h3');
                nodes.forEach(function(n) {
                    var t = (n.innerText || n.textContent || '').replace(/\s+/g, ' ').trim();
                    if (!isJunk(t)) {
                        blocks.push(t);
                    }
                });

                if (blocks.length < 3) {
                    var fallback = (container.innerText || container.textContent || '').split(/\n+/);
                    blocks = fallback
                        .map(function(s) { return s.replace(/\s+/g, ' ').trim(); })
                        .filter(function(s) { return !isJunk(s) && s.length > 25; });
                }

                // Clean heading title
                var h1 = document.querySelector('h1, .chapter-title, .entry-title');
                var cleanTitle = (h1 && h1.innerText ? h1.innerText.trim() : '') || document.title || 'Web Chapter';
                cleanTitle = cleanTitle.replace(/\s*[-|]\s*WTR-LAB.*$/i, '').trim();

                // Detect Next Chapter link
                var nextUrl = '';
                var nextEl = document.querySelector('a[rel="next"]');
                if (nextEl && nextEl.href) {
                    nextUrl = nextEl.href;
                } else {
                    var links = document.querySelectorAll('a[href]');
                    for (var k = 0; k < links.length; k++) {
                        var href = links[k].href || '';
                        if (!href || href.startsWith('javascript:')) continue;
                        var txt = (links[k].innerText || '').replace(/\s+/g, ' ').trim().toLowerCase();
                        if (txt === 'next' || txt === 'next chapter' || txt === 'next ch.' || txt === 'next ch' || txt.indexOf('next chap') !== -1 || txt === 'next >' || txt === '>') {
                            nextUrl = href;
                            break;
                        }
                    }
                }

                return JSON.stringify({
                    title: cleanTitle,
                    text: blocks.join('\n'),
                    nextUrl: nextUrl
                });
            } catch (e) {
                return JSON.stringify({ title: document.title || 'Error', text: '', nextUrl: '' });
            }
        })();
    """.trimIndent()

    fun parseJsResult(rawResult: String?, currentUrl: String?): ExtractedChapter? {
        if (rawResult.isNullOrBlank() || rawResult == "null") return null
        return try {
            val unescaped = JSONObject("{\"v\":$rawResult}").getString("v")
            val obj = JSONObject(unescaped)
            val title = obj.optString("title", "Web Chapter").ifBlank { "Web Chapter" }
            val text = obj.optString("text", "")
            val nextUrl = obj.optString("nextUrl", "").ifBlank { null }
            val sentences = splitIntoSentences(text)
            if (sentences.isEmpty()) null
            else ExtractedChapter(
                id = currentUrl ?: System.currentTimeMillis().toString(),
                title = title,
                sentences = sentences,
                nextUrl = if (nextUrl == currentUrl) null else nextUrl,
                sourceUrl = currentUrl
            )
        } catch (_: Exception) {
            null
        }
    }

    fun readLocalFile(context: Context, uri: Uri, fileName: String): ExtractedChapter? {
        val lower = fileName.lowercase()
        return if (lower.endsWith(".epub")) {
            readEpub(context, uri, fileName)
        } else {
            readPlainText(context, uri, fileName)
        }
    }

    private fun readPlainText(context: Context, uri: Uri, title: String): ExtractedChapter? {
        val sb = StringBuilder()
        context.contentResolver.openInputStream(uri)?.use { input ->
            BufferedReader(InputStreamReader(input)).useLines { lines ->
                lines.forEach { line ->
                    if (line.isNotBlank()) sb.append(line.trim()).append("\n")
                }
            }
        }
        val sentences = splitIntoSentences(sb.toString())
        return if (sentences.isEmpty()) null else ExtractedChapter(uri.toString(), title, sentences)
    }

    private fun readEpub(context: Context, uri: Uri, title: String): ExtractedChapter? {
        val htmlEntries = mutableListOf<Pair<String, String>>()
        context.contentResolver.openInputStream(uri)?.use { input ->
            ZipInputStream(input).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val name = entry.name.lowercase()
                    if (!entry.isDirectory && (name.endsWith(".html") || name.endsWith(".xhtml") || name.endsWith(".htm"))) {
                        val content = zip.readBytes().toString(Charsets.UTF_8)
                        htmlEntries.add(entry.name to content)
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
        }
        if (htmlEntries.isEmpty()) return null
        val combined = htmlEntries.sortedBy { it.first }.joinToString("\n") { (_, html) ->
            Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT).toString()
        }
        val sentences = splitIntoSentences(combined)
        return if (sentences.isEmpty()) null else ExtractedChapter(uri.toString(), title.removeSuffix(".epub"), sentences)
    }

    fun splitIntoSentences(rawText: String): List<String> {
        // Normalize spaces and insert missing space after punctuation like "stopped.Spending"
        val normalized = rawText
            .replace(Regex("\\s+"), " ")
            .replace(Regex("([.!?])([A-Z\"“])"), "$1 $2")
            .replace(Regex(",([A-Za-z])"), ", $1")
            .trim()
        if (normalized.isBlank()) return emptyList()

        val noisePhrases = listOf(
            "Ad Blocker Detected",
            "disable your ad blocker",
            "Problematic ad?",
            "Become a contributor"
        )

        return normalized.split(Regex("(?<=[.!?।])\\s+"))
            .map { it.trim() }
            .filter { s ->
                s.length > 3 && noisePhrases.none { noise -> s.contains(noise, ignoreCase = true) }
            }
    }
}
