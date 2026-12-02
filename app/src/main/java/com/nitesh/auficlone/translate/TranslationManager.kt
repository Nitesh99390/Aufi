package com.nitesh.auficlone.translate

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

data class LanguageChoice(
    val label: String,
    val mlKitCode: String
)

object TranslationManager {

    val SUPPORTED_LANGUAGES = listOf(
        LanguageChoice("Hindi (हिन्दी)", TranslateLanguage.HINDI),
        LanguageChoice("English", TranslateLanguage.ENGLISH),
        LanguageChoice("Urdu (اردو)", TranslateLanguage.URDU),
        LanguageChoice("Marathi (मराठी)", TranslateLanguage.MARATHI),
        LanguageChoice("Bengali (বাংলা)", TranslateLanguage.BENGALI),
        LanguageChoice("Tamil (தமிழ்)", TranslateLanguage.TAMIL),
        LanguageChoice("Telugu (తెలుగు)", TranslateLanguage.TELUGU),
        LanguageChoice("Spanish", TranslateLanguage.SPANISH),
        LanguageChoice("Chinese", TranslateLanguage.CHINESE),
        LanguageChoice("Japanese", TranslateLanguage.JAPANESE)
    )

    suspend fun translateSentences(
        sentences: List<String>,
        sourceCode: String = TranslateLanguage.ENGLISH,
        targetCode: String = TranslateLanguage.HINDI,
        onStatus: (String) -> Unit
    ): List<String>? {
        val options = TranslatorOptions.Builder()
            .setSourceLanguage(sourceCode)
            .setTargetLanguage(targetCode)
            .build()
        val translator = Translation.getClient(options)

        onStatus("Downloading offline translation model...")
        val downloaded = suspendCancellableCoroutine<Boolean> { cont ->
            val conditions = DownloadConditions.Builder().build()
            translator.downloadModelIfNeeded(conditions)
                .addOnSuccessListener { if (cont.isActive) cont.resume(true) }
                .addOnFailureListener { if (cont.isActive) cont.resume(false) }
        }

        if (!downloaded) {
            translator.close()
            onStatus("Translation model download failed")
            return null
        }

        onStatus("Translating chapter...")
        val result = mutableListOf<String>()
        for (sentence in sentences) {
            val translated = suspendCancellableCoroutine<String> { cont ->
                translator.translate(sentence)
                    .addOnSuccessListener { out -> if (cont.isActive) cont.resume(out) }
                    .addOnFailureListener { if (cont.isActive) cont.resume(sentence) }
            }
            result.add(translated)
        }
        translator.close()
        return result
    }
}
