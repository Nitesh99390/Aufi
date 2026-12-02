package com.nitesh.auficlone.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class LibraryEntry(
    val id: String,
    val title: String,
    val sourceLabel: String,
    val sourceUrl: String?,
    val localUri: String?,
    val isLocal: Boolean,
    val chapterIndex: Int,
    val totalChapters: Int,
    val sentenceIndex: Int,
    val totalSentences: Int,
    val isFavorite: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
) {
    val progressPercent: Int
        get() = if (totalSentences > 0) ((sentenceIndex + 1) * 100 / totalSentences).coerceIn(0, 100) else 0
}

enum class ReaderThemeMode(val label: String) {
    OBSIDIAN("Obsidian"),
    SEPIA("Aufi Cream"),
    LIGHT("Paper White")
}

object LibraryStore {
    private const val PREFS = "nx_aufi_library_v2"
    private const val KEY_ENTRIES = "library_entries_json"
    private const val KEY_THEME = "reader_theme"
    private const val KEY_FONT_SIZE = "reader_font_size"
    private const val KEY_AUTO_ADVANCE = "reader_auto_advance"
    private const val KEY_AUTO_PLAY = "reader_auto_play"
    private const val KEY_TRANSLATE_LANG = "reader_translate_lang"
    private const val KEY_SPEECH_RATE = "reader_speech_rate"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun normalizeBookKey(rawTitle: String): String {
        return rawTitle
            .lowercase(Locale.ROOT)
            .replace(Regex("\\.(epub|txt|pdf|mobi|azw3)$"), "")
            .replace(Regex("\\s*\\(\\d+\\)$"), "")
            .replace(Regex("[^a-z0-9\\p{L}]+"), "_")
            .trim('_')
            .take(96)
            .ifBlank { "book_default" }
    }

    fun getEntries(context: Context): List<LibraryEntry> {
        val raw = prefs(context).getString(KEY_ENTRIES, "[]") ?: "[]"
        val out = ArrayList<LibraryEntry>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(
                    LibraryEntry(
                        id = o.optString("id"),
                        title = o.optString("title", "Untitled"),
                        sourceLabel = o.optString("sourceLabel", "Web"),
                        sourceUrl = o.optString("sourceUrl", "").ifBlank { null },
                        localUri = o.optString("localUri", "").ifBlank { null },
                        isLocal = o.optBoolean("isLocal", false),
                        chapterIndex = o.optInt("chapterIndex", 0),
                        totalChapters = o.optInt("totalChapters", 1).coerceAtLeast(1),
                        sentenceIndex = o.optInt("sentenceIndex", 0),
                        totalSentences = o.optInt("totalSentences", 1).coerceAtLeast(1),
                        isFavorite = o.optBoolean("isFavorite", false),
                        updatedAt = o.optLong("updatedAt", 0L)
                    )
                )
            }
        } catch (_: Throwable) {}
        return out.sortedByDescending { it.updatedAt }
    }

    private fun saveEntries(context: Context, list: List<LibraryEntry>) {
        val arr = JSONArray()
        list.take(120).forEach { e ->
            arr.put(
                JSONObject().apply {
                    put("id", e.id)
                    put("title", e.title)
                    put("sourceLabel", e.sourceLabel)
                    put("sourceUrl", e.sourceUrl ?: "")
                    put("localUri", e.localUri ?: "")
                    put("isLocal", e.isLocal)
                    put("chapterIndex", e.chapterIndex)
                    put("totalChapters", e.totalChapters)
                    put("sentenceIndex", e.sentenceIndex)
                    put("totalSentences", e.totalSentences)
                    put("isFavorite", e.isFavorite)
                    put("updatedAt", e.updatedAt)
                }
            )
        }
        prefs(context).edit().putString(KEY_ENTRIES, arr.toString()).apply()
    }

    fun upsertEntry(context: Context, entry: LibraryEntry): List<LibraryEntry> {
        val current = getEntries(context).toMutableList()
        val existingIdx = current.indexOfFirst { it.id == entry.id }
        val merged = if (existingIdx >= 0) {
            val prev = current[existingIdx]
            current.removeAt(existingIdx)
            entry.copy(isFavorite = prev.isFavorite || entry.isFavorite)
        } else {
            entry
        }
        current.add(0, merged)
        saveEntries(context, current)
        return current
    }

    fun updateProgress(
        context: Context,
        bookId: String,
        chapterIndex: Int,
        totalChapters: Int,
        sentenceIndex: Int,
        totalSentences: Int,
        sourceUrl: String? = null
    ) {
        val current = getEntries(context).toMutableList()
        val idx = current.indexOfFirst { it.id == bookId }
        if (idx < 0) return
        val old = current[idx]
        current[idx] = old.copy(
            chapterIndex = chapterIndex,
            totalChapters = totalChapters.coerceAtLeast(old.totalChapters),
            sentenceIndex = sentenceIndex,
            totalSentences = totalSentences.coerceAtLeast(1),
            sourceUrl = sourceUrl ?: old.sourceUrl,
            updatedAt = System.currentTimeMillis()
        )
        saveEntries(context, current)
    }

    fun findByNormalizedTitle(context: Context, title: String): LibraryEntry? {
        val key = normalizeBookKey(title)
        return getEntries(context).firstOrNull { it.id == key }
    }

    fun toggleFavorite(context: Context, bookId: String): List<LibraryEntry> {
        val current = getEntries(context).toMutableList()
        val idx = current.indexOfFirst { it.id == bookId }
        if (idx >= 0) {
            current[idx] = current[idx].copy(isFavorite = !current[idx].isFavorite)
            saveEntries(context, current)
        }
        return current.sortedByDescending { it.updatedAt }
    }

    fun deleteEntry(context: Context, bookId: String): List<LibraryEntry> {
        val current = getEntries(context).filterNot { it.id == bookId }
        saveEntries(context, current)
        return current
    }

    // Reader Preferences
    fun getTheme(context: Context): ReaderThemeMode {
        val name = prefs(context).getString(KEY_THEME, ReaderThemeMode.OBSIDIAN.name)
        return try { ReaderThemeMode.valueOf(name ?: ReaderThemeMode.OBSIDIAN.name) }
        catch (_: Throwable) { ReaderThemeMode.OBSIDIAN }
    }

    fun setTheme(context: Context, mode: ReaderThemeMode) {
        prefs(context).edit().putString(KEY_THEME, mode.name).apply()
    }

    fun getFontSize(context: Context): Float = prefs(context).getFloat(KEY_FONT_SIZE, 18f).coerceIn(14f, 26f)
    fun setFontSize(context: Context, sp: Float) {
        prefs(context).edit().putFloat(KEY_FONT_SIZE, sp.coerceIn(14f, 26f)).apply()
    }

    fun getAutoAdvance(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTO_ADVANCE, true)
    fun setAutoAdvance(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_ADVANCE, enabled).apply()
    }

    fun getAutoPlay(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTO_PLAY, true)
    fun setAutoPlay(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_PLAY, enabled).apply()
    }

    fun getTranslateLang(context: Context): String = prefs(context).getString(KEY_TRANSLATE_LANG, "off") ?: "off"
    fun setTranslateLang(context: Context, code: String) {
        prefs(context).edit().putString(KEY_TRANSLATE_LANG, code).apply()
    }

    fun getSpeechRate(context: Context): Float = prefs(context).getFloat(KEY_SPEECH_RATE, 1.0f).coerceIn(0.6f, 2.5f)
    fun setSpeechRate(context: Context, rate: Float) {
        prefs(context).edit().putFloat(KEY_SPEECH_RATE, rate.coerceIn(0.6f, 2.5f)).apply()
    }

    fun getSavedVoiceForLang(context: Context, langCode: String): String? {
        val clean = langCode.lowercase(Locale.ROOT).ifBlank { "en" }
        return prefs(context).getString("voice_$clean", null)?.ifBlank { null }
    }

    fun saveVoiceForLang(context: Context, langCode: String, voiceName: String) {
        val clean = langCode.lowercase(Locale.ROOT).ifBlank { "en" }
        prefs(context).edit().putString("voice_$clean", voiceName).apply()
    }
}
