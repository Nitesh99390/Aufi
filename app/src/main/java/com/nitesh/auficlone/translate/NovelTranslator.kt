package com.nitesh.auficlone.translate

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

data class LangOption(
    val code: String,
    val label: String,
    val shortBadge: String
)

object NovelTranslator {

    val LANGUAGES = listOf(
        LangOption("off", "Original (No Translate)", "OFF"),
        LangOption("hi", "हिंदी (Hindi)", "HI"),
        LangOption("bn", "বাংলা (Bengali)", "BN"),
        LangOption("mr", "मराठी (Marathi)", "MR"),
        LangOption("ta", "தமிழ் (Tamil)", "TA"),
        LangOption("te", "తెలుగు (Telugu)", "TE"),
        LangOption("gu", "ગુજરાતી (Gujarati)", "GU"),
        LangOption("ur", "اردو (Urdu)", "UR"),
        LangOption("en", "English", "EN")
    )

    private val chapterCache = ConcurrentHashMap<String, List<String>>()

    fun badgeFor(code: String): String =
        LANGUAGES.firstOrNull { it.code == code }?.shortBadge ?: "OFF"

    fun labelFor(code: String): String =
        LANGUAGES.firstOrNull { it.code == code }?.label ?: "Original"

    suspend fun translateSentences(
        sentences: List<String>,
        targetLang: String
    ): List<String> = withContext(Dispatchers.IO) {
        if (targetLang == "off" || targetLang.isBlank() || sentences.isEmpty()) {
            return@withContext sentences
        }
        val cacheKey = "$targetLang|${sentences.firstOrNull().orEmpty().take(40)}|${sentences.size}|${sentences.hashCode()}"
        chapterCache[cacheKey]?.let { return@withContext it }

        val batches = ArrayList<List<String>>()
        val current = ArrayList<String>()
        var currentChars = 0
        for (s in sentences) {
            if ((currentChars + s.length > 1200 || current.size >= 22) && current.isNotEmpty()) {
                batches.add(current.toList())
                current.clear()
                currentChars = 0
            }
            current.add(s)
            currentChars += s.length + 4
        }
        if (current.isNotEmpty()) batches.add(current.toList())

        val fail = Failure()
        val output = ArrayList<String>(sentences.size)
        for ((idx, b) in batches.withIndex()) {
            if (idx > 0) try { Thread.sleep(150L) } catch (_: Throwable) {}
            output.addAll(translateBatch(b, targetLang, fail))
        }

        val finalResult = if (output.size == sentences.size) output else sentences
        if (!fail.failed && output.size == sentences.size) {
            chapterCache[cacheKey] = finalResult
        }
        finalResult
    }

    private class Failure { @Volatile var failed = false }

    private fun translateBatch(lines: List<String>, targetLang: String, fail: Failure): List<String> {
        if (lines.size == 1) {
            return listOf(translateSingle(lines[0], targetLang, fail))
        }
        val joined = lines.joinToString("\n")
        val translatedJoined = translateSingle(joined, targetLang, fail)
        val split = translatedJoined.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
        if (split.size == lines.size) {
            return split
        }
        if (fail.failed) return lines
        return lines.map { translateSingle(it, targetLang, fail) }
    }

    private fun translateSingle(text: String, targetLang: String, fail: Failure): String {
        if (text.isBlank()) return text
        val encoded = URLEncoder.encode(text, "UTF-8")

        // 1) Primary: Google Translate gtx via POST (handles huge CJK/Unicode without HTTP 414)
        postGtx(
            "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=$targetLang&dt=t",
            encoded
        )?.let { return it }

        // 2) Fallback 1: Google clients5 dict-chrome-ex endpoint (separate rate-limit bucket!)
        postClients5(
            "https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=auto&tl=$targetLang",
            encoded
        )?.let { return it }

        // 3) Fallback 2: GET gtx for shorter strings
        if (encoded.length < 1800) {
            getGtx(
                "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=$targetLang&dt=t&q=$encoded"
            )?.let { return it }
        }

        fail.failed = true
        return text
    }

    private fun postGtx(endpoint: String, encodedQ: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            val bodyBytes = ("q=$encodedQ").toByteArray(Charsets.UTF_8)
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 9_000
                readTimeout = 12_000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                setRequestProperty("Content-Length", bodyBytes.size.toString())
            }
            conn.outputStream.use { it.write(bodyBytes) }
            if (conn.responseCode !in 200..299) return null
            val raw = conn.inputStream.use { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() }
            parseGtxArray(raw)
        } catch (_: Throwable) {
            null
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    private fun postClients5(endpoint: String, encodedQ: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            val bodyBytes = ("q=$encodedQ").toByteArray(Charsets.UTF_8)
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 9_000
                readTimeout = 12_000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                setRequestProperty("Content-Length", bodyBytes.size.toString())
            }
            conn.outputStream.use { it.write(bodyBytes) }
            if (conn.responseCode !in 200..299) return null
            val raw = conn.inputStream.use { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() }
            val arr = JSONArray(raw)
            // dict-chrome-ex returns either [["translated", "src"]] or ["translated"]
            val first = arr.opt(0)
            when (first) {
                is JSONArray -> first.optString(0)?.takeIf { it.isNotBlank() }
                is String -> first.takeIf { it.isNotBlank() }
                else -> null
            }
        } catch (_: Throwable) {
            null
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    private fun getGtx(endpoint: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 9_000
                readTimeout = 12_000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
            }
            if (conn.responseCode !in 200..299) return null
            val raw = conn.inputStream.use { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() }
            parseGtxArray(raw)
        } catch (_: Throwable) {
            null
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    private fun parseGtxArray(raw: String): String? {
        val outer = JSONArray(raw)
        val segments = outer.optJSONArray(0) ?: return null
        val sb = StringBuilder()
        for (i in 0 until segments.length()) {
            val seg = segments.optJSONArray(i)
            val part = seg?.optString(0)
            if (!part.isNullOrEmpty()) sb.append(part)
        }
        return sb.toString().ifBlank { null }
    }
}
