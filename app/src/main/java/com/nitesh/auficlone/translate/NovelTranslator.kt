package com.nitesh.auficlone.translate

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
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
            // Keep batches compact (~850 chars / max 18 lines) so CJK & Hindi translate fast & reliably via POST
            if ((currentChars + s.length > 850 || current.size >= 18) && current.isNotEmpty()) {
                batches.add(current.toList())
                current.clear()
                currentChars = 0
            }
            current.add(s)
            currentChars += s.length + 4
        }
        if (current.isNotEmpty()) batches.add(current.toList())

        val fail = Failure()
        val gate = Semaphore(3)
        val translatedBatches = coroutineScope {
            batches.map { b ->
                async(Dispatchers.IO) {
                    gate.withPermit {
                        translateBatch(b, targetLang, fail)
                    }
                }
            }.awaitAll()
        }

        val output = ArrayList<String>(sentences.size)
        for (tb in translatedBatches) output.addAll(tb)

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
        // POST avoids HTTP 414 Request-URI Too Long on Chinese/CJK text (where each char expands 9x in URL encoding!)
        val endpoint = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=$targetLang&dt=t"
        val bodyBytes = ("q=" + URLEncoder.encode(text, "UTF-8")).toByteArray(Charsets.UTF_8)

        for (attempt in 0..1) {
            var conn: HttpURLConnection? = null
            try {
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
                if (conn.responseCode in 200..299) {
                    val raw = conn.inputStream.use { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() }
                    val outer = JSONArray(raw)
                    val segments = outer.optJSONArray(0) ?: return text
                    val sb = StringBuilder()
                    for (i in 0 until segments.length()) {
                        val seg = segments.optJSONArray(i)
                        val part = seg?.optString(0)
                        if (!part.isNullOrEmpty()) sb.append(part)
                    }
                    return sb.toString().ifBlank { text }
                }
            } catch (_: Throwable) {
                // Retry once on transient network blip
            } finally {
                try { conn?.disconnect() } catch (_: Throwable) {}
            }
            if (attempt == 0) try { Thread.sleep(350) } catch (_: Throwable) {}
        }
        fail.failed = true
        return text
    }
}
