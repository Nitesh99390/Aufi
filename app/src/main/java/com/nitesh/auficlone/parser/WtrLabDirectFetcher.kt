package com.nitesh.auficlone.parser

import android.util.Base64
import android.webkit.CookieManager
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Direct ultra-fast WTR-LAB API fetcher (0.4s/chapter, zero WebView overhead, zero ad-blocker junk).
 */
object WtrLabDirectFetcher {

    private const val AES_KEY = "IJAFUUxjM25hyzL2AZrn0wl7cESED6Ru"
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    fun isWtrLabChapterUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return url.contains("wtr-lab.com", ignoreCase = true) &&
            url.contains("/novel/", ignoreCase = true) &&
            url.contains("/chapter-", ignoreCase = true)
    }

    fun fetchChapter(url: String, chapterNum: Int): ExtractedChapter? {
        if (!isWtrLabChapterUrl(url)) return null
        return try {
            val cleanBase = url.substringBefore("?")
            val urlWithService = "$cleanBase?service=web"
            val browserCookies = try {
                CookieManager.getInstance().getCookie("https://wtr-lab.com").orEmpty()
            } catch (_: Throwable) { "" }

            val req = Jsoup.connect(urlWithService)
                .userAgent("Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36")
                .timeout(15_000)
                .followRedirects(true)
            if (browserCookies.isNotBlank()) req.header("Cookie", browserCookies)
            val doc = req.get()

            val nextDataStr = doc.selectFirst("#__NEXT_DATA__")?.data() ?: return null
            val rootJson = JSONObject(nextDataStr)
            val serie = rootJson
                .optJSONObject("props")
                ?.optJSONObject("pageProps")
                ?.optJSONObject("serie")
                ?: return null

            val chapterObj = serie.optJSONObject("chapter") ?: return null
            val serieData = serie.optJSONObject("serie_data") ?: return null

            val chapterId = chapterObj.optLong("id", 0L)
            val rawId = serieData.optLong("raw_id", 0L)
            val chOrder = chapterObj.optInt("order", chapterNum)
            val chTitle = chapterObj.optString("title", "")
            val totalChapters = serieData.optInt("chapter_count", 0)

            if (chapterId <= 0L || rawId <= 0L) return null

            // 1) Prefer the English AI translation (served from content_url).
            //    translate=web only returns the ORIGINAL (e.g. Chinese) text, which the English TTS voice cannot read.
            var title = chTitle
            var rawParagraphs: List<String> = emptyList()
            var glossaryTerms: JSONArray? = null
            val aiResp = postReaderApi(chapterId.toString(), chOrder.toString(), rawId.toString(), "ai", browserCookies)
            if (aiResp != null) {
                aiResp.optJSONObject("chapter")?.optString("title")?.takeIf { it.isNotBlank() }?.let { title = it }
                glossaryTerms = extractGlossaryTerms(aiResp)
                val contentUrl = aiResp.optString("content_url", "")
                if (contentUrl.isNotBlank()) {
                    val full = if (contentUrl.startsWith("http")) contentUrl else "https://wtr-lab.com$contentUrl"
                    val contentJson = getJson(full, browserCookies)
                    val inner = contentJson?.optJSONObject("data")?.optJSONObject("data")
                    inner?.optString("title")?.takeIf { it.isNotBlank() }?.let { title = it }
                    extractGlossaryTerms(contentJson)?.let { glossaryTerms = it }
                    rawParagraphs = bodyToParagraphs(inner?.opt("body"))
                } else {
                    rawParagraphs = bodyToParagraphs(aiResp.optJSONObject("data")?.optJSONObject("data")?.opt("body"))
                }
            }

            // If AI translation returned a guest registration wall or challenge (guests limited to Ch 1-10 on WTR-LAB),
            // discard it and seamlessly fall back to Google Web translation (works for ALL chapters without login!)
            if (rawParagraphs.isNotEmpty() && ContentExtractor.isBlockedOrChallengeText(rawParagraphs)) {
                rawParagraphs = emptyList()
            }

            // 2) Fallback: Google Web translation (works past Ch 10 even without WTR-LAB login!)
            if (rawParagraphs.isEmpty()) {
                val webResp = postReaderApi(chapterId.toString(), chOrder.toString(), rawId.toString(), "web", browserCookies)
                    ?: return null
                extractGlossaryTerms(webResp)?.let { glossaryTerms = it }
                val webContentUrl = webResp.optString("content_url", "")
                if (webContentUrl.isNotBlank()) {
                    val full = if (webContentUrl.startsWith("http")) webContentUrl else "https://wtr-lab.com$webContentUrl"
                    val contentJson = getJson(full, browserCookies)
                    extractGlossaryTerms(contentJson)?.let { glossaryTerms = it }
                    rawParagraphs = bodyToParagraphs(contentJson?.optJSONObject("data")?.optJSONObject("data")?.opt("body"))
                } else {
                    rawParagraphs = bodyToParagraphs(webResp.optJSONObject("data")?.optJSONObject("data")?.opt("body"))
                }
            }

            // Replace WTR-LAB glossary tokens (※0∴, ※4∴, ※5∴) with real character & term names!
            val resolvedParagraphs = applyGlossary(rawParagraphs, glossaryTerms)
            title = applyGlossaryToLine(title, glossaryTerms)
            val sentences = ContentExtractor.cleanAndSplitParagraphs(resolvedParagraphs.joinToString("\n"))
            if (sentences.isEmpty() || ContentExtractor.isBlockedOrChallengeText(sentences)) return null

            val nextUrl = if (totalChapters <= 0 || chOrder < totalChapters) {
                ContentExtractor.inferNextChapterUrl(cleanBase)
            } else {
                null
            }

            ExtractedChapter(
                title = ContentExtractor.cleanTitle(formatTitle(chOrder, title)),
                sentences = sentences,
                nextUrl = nextUrl,
                sourceUrl = cleanBase,
                chapterNumber = chOrder
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun formatTitle(order: Int, title: String): String {
        val t = title.trim()
        if (t.isEmpty()) return "Chapter $order"
        // AI titles already look like "Chapter 1: Foo" - avoid "Ch.1: Chapter 1: Foo"
        return if (t.startsWith("Chapter", ignoreCase = true) || t.startsWith("Ch.", ignoreCase = true)) t
        else "Ch.$order: $t"
    }

    private fun bodyToParagraphs(bodyNode: Any?): List<String> = when (bodyNode) {
        is JSONArray -> (0 until bodyNode.length()).mapNotNull { i ->
            bodyNode.optString(i).trim().takeIf { it.isNotEmpty() }
        }
        is String -> try { decryptContent(bodyNode) } catch (_: Throwable) { emptyList() }
        else -> emptyList()
    }

    private fun applyCommonHeaders(conn: HttpURLConnection, cookies: String) {
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.setRequestProperty("Origin", "https://wtr-lab.com")
        conn.setRequestProperty("Referer", "https://wtr-lab.com/")
        if (cookies.isNotBlank()) conn.setRequestProperty("Cookie", cookies)
    }

    private fun getJson(url: String, cookies: String): JSONObject? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12_000
                readTimeout = 15_000
                applyCommonHeaders(this, cookies)
            }
            if (conn.responseCode !in 200..299) return null
            val resp = conn.inputStream.use { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() }
            JSONObject(resp)
        } catch (_: Throwable) {
            null
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    private fun postReaderApi(
        chapterId: String,
        chapterNo: String,
        rawId: String,
        translate: String,
        cookies: String = ""
    ): JSONObject? {
        var conn: HttpURLConnection? = null
        return try {
            val form = listOf(
                "chapter_id" to chapterId,
                "chapter_no" to chapterNo,
                "force_retry" to "false",
                "language" to "en",
                "raw_id" to rawId,
                "retry" to "false",
                "translate" to translate
            ).joinToString("&") { (k, v) ->
                "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
            }

            conn = (URL("https://wtr-lab.com/api/reader/get").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12_000
                readTimeout = 20_000
                doOutput = true
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                applyCommonHeaders(this, cookies)
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(form) }
            if (conn.responseCode !in 200..299) return null
            val resp = conn.inputStream.use { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() }
            JSONObject(resp)
        } catch (_: Throwable) {
            null
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    private fun decryptContent(encryptedText: String): List<String> {
        if (encryptedText.isBlank()) return emptyList()
        var isArray = false
        var rawText = encryptedText.trim()
        if (rawText.startsWith("arr:")) {
            isArray = true
            rawText = rawText.removePrefix("arr:")
        } else if (rawText.startsWith("str:")) {
            rawText = rawText.removePrefix("str:")
        }
        val parts = rawText.split(":")
        if (parts.size != 3) return listOf(encryptedText)

        val ivBytes = Base64.decode(parts[0], Base64.DEFAULT)
        val shortCipher = Base64.decode(parts[1], Base64.DEFAULT)
        val longCipher = Base64.decode(parts[2], Base64.DEFAULT)

        val cipherBytes = ByteArray(longCipher.size + shortCipher.size)
        System.arraycopy(longCipher, 0, cipherBytes, 0, longCipher.size)
        System.arraycopy(shortCipher, 0, cipherBytes, longCipher.size, shortCipher.size)

        val secretKey = SecretKeySpec(AES_KEY.substring(0, 32).toByteArray(Charsets.UTF_8), "AES")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, ivBytes))
        val decrypted = cipher.doFinal(cipherBytes).toString(Charsets.UTF_8)

        return if (isArray) {
            val arr = JSONArray(decrypted)
            (0 until arr.length()).mapNotNull { i -> arr.optString(i)?.trim()?.takeIf { it.isNotEmpty() } }
        } else {
            decrypted.split(Regex("\\r?\\n+")).map { it.trim() }.filter { it.isNotEmpty() }
        }
    }

    private fun extractGlossaryTerms(root: JSONObject?): JSONArray? {
        if (root == null) return null
        val data = root.optJSONObject("data")
        val inner = data?.optJSONObject("data")
        val gd = inner?.optJSONObject("glossary_data")
            ?: data?.optJSONObject("glossary_data")
            ?: root.optJSONObject("glossary_data")
        return gd?.optJSONArray("terms")?.takeIf { it.length() > 0 }
    }

    private fun applyGlossaryToLine(line: String, terms: JSONArray?): String {
        if (terms == null || !line.contains("※")) return line
        var out = line
        for (i in 0 until terms.length()) {
            val entry = terms.optJSONArray(i)
            val termName = entry?.optString(0)?.takeIf { it.isNotBlank() }
                ?: terms.optString(i).takeIf { it.isNotBlank() && !it.startsWith("[") }
                ?: continue
            out = out.replace("※$i∴", termName).replace("※$i※", termName)
        }
        return out
    }

    private fun applyGlossary(paragraphs: List<String>, terms: JSONArray?): List<String> {
        if (terms == null || terms.length() == 0) return paragraphs
        return paragraphs.map { applyGlossaryToLine(it, terms) }
    }
}
