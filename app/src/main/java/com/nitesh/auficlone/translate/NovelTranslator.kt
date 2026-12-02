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

    // Cache key: "$targetLang|${sentences.hashCode()}|${sentences.size}"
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

        val fail = Failure()
        val output = ArrayList<String>(sentences.size)
        val batch = ArrayList<String>()
        var batchChars = 0

        suspend fun flushBatch() {
            if (batch.isEmpty()) return
            val translated = translateBatch(batch, targetLang, fail)
            output.addAll(translated)
            batch.clear()
            batchChars = 0
        }

        for (s in sentences) {
            if (batchChars + s.length > 1500 && batch.isNotEmpty()) {
                flushBatch()
            }
            batch.add(s)
            batchChars += s.length + 6
        }
        flushBatch()

        val finalResult = if (output.size == sentences.size) output else sentences
        // Only cache real translations; a failed/rate-limited attempt must be retried next time
        if (!fail.failed && output.size == sentences.size) chapterCache[cacheKey] = finalResult
        finalResult
    }

    // Set when any request failed (rate limit, offline...) so we never cache untranslated text as "translated"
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
        // Fallback: translate individually if line count drifted (skip when the service is failing anyway)
        if (fail.failed) return lines
        return lines.map { translateSingle(it, targetLang, fail) }
    }

    private fun translateSingle(text: String, targetLang: String, fail: Failure): String {
        if (text.isBlank()) return text
        var conn: HttpURLConnection? = null
        return try {
            val encoded = URLEncoder.encode(text, "UTF-8")
            val endpoint = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=$targetLang&dt=t&q=$encoded"
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 12_000
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            if (conn.responseCode !in 200..299) {
                fail.failed = true
                return text
            }
            val raw = conn.inputStream.use { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() }
            val outer = JSONArray(raw)
            val segments = outer.optJSONArray(0) ?: return text
            val sb = StringBuilder()
            for (i in 0 until segments.length()) {
                val seg = segments.optJSONArray(i)
                val part = seg?.optString(0)
                if (!part.isNullOrEmpty()) sb.append(part)
            }
            sb.toString().ifBlank { text }
        } catch (_: Throwable) {
            fail.failed = true
            text
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }
}
