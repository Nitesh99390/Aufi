package com.nitesh.auficlone.parser

import android.content.Context
import android.net.Uri
import android.text.Html
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.zip.ZipInputStream

data class ExtractedChapter(
    val title: String,
    val sentences: List<String>,
    val nextUrl: String? = null,
    val sourceUrl: String? = null
)

object ContentExtractor {

    // JavaScript injected into WebView to extract clean story text + next chapter link
    val EXTRACT_SCRIPT = """
        (function() {
            try {
                var clone = document.body.cloneNode(true);
                var removeSelectors = 'script, style, noscript, iframe, nav, header, footer, aside, .ads, .advertisement, .comments, #comments, .sidebar';
                clone.querySelectorAll(removeSelectors).forEach(function(el) { el.remove(); });

                // Prefer common novel / article containers
                var container = clone.querySelector('article, .chapter-content, #chapter-content, .entry-content, .reading-content, main, .content') || clone;

                var blocks = [];
                var nodes = container.querySelectorAll('p, h1, h2, h3');
                nodes.forEach(function(n) {
                    var t = (n.innerText || n.textContent || '').replace(/\s+/g, ' ').trim();
                    if (t.length > 20) {
                        blocks.push(t);
                    }
                });

                if (blocks.length < 3) {
                    var fallback = (container.innerText || container.textContent || '').split(/\n+/);
                    blocks = fallback.map(function(s) { return s.trim(); }).filter(function(s) { return s.length > 25; });
                }

                // Try to find "Next" chapter link
                var nextUrl = '';
                var links = document.querySelectorAll('a[href]');
                for (var i = 0; i < links.length; i++) {
                    var txt = (links[i].innerText || '').trim().toLowerCase();
                    if (txt === 'next' || txt === 'next chapter' || txt.indexOf('next chap') !== -1 || txt === 'next >' || txt === '>') {
                        nextUrl = links[i].href;
                        break;
                    }
                }

                return JSON.stringify({
                    title: document.title || 'Web Chapter',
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
            // evaluateJavascript returns a JSON-encoded string
            val unescaped = JSONObject("{\"v\":$rawResult}").getString("v")
            val obj = JSONObject(unescaped)
            val title = obj.optString("title", "Web Chapter").ifBlank { "Web Chapter" }
            val text = obj.optString("text", "")
            val nextUrl = obj.optString("nextUrl", "").ifBlank { null }
            val sentences = splitIntoSentences(text)
            if (sentences.isEmpty()) null else ExtractedChapter(title, sentences, nextUrl, currentUrl)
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
        return if (sentences.isEmpty()) null else ExtractedChapter(title, sentences)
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
        return if (sentences.isEmpty()) null else ExtractedChapter(title.removeSuffix(".epub"), sentences)
    }

    fun splitIntoSentences(rawText: String): List<String> {
        val cleaned = rawText.replace(Regex("\\s+"), " ").trim()
        if (cleaned.isBlank()) return emptyList()
        // Split on sentence boundaries while keeping punctuation
        return cleaned.split(Regex("(?<=[.!?])\\s+"))
            .map { it.trim() }
            .filter { it.length > 2 }
    }
}
