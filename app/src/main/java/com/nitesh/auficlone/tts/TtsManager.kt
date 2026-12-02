package com.nitesh.auficlone.tts

import android.content.Context
import android.os.Bundle
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

data class VoiceOption(
    val voice: Voice,
    val displayName: String,
    val languageLabel: String,
    val isOffline: Boolean
)

class TtsManager(private val context: Context) : TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = null
    private var isReady = false
    private var sentences: List<String> = emptyList()
    private var wakeLock: PowerManager.WakeLock? = null

    private val _currentIndex = MutableStateFlow(0)
    val currentIndex: StateFlow<Int> = _currentIndex

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying

    private val _speechRate = MutableStateFlow(1.0f)
    val speechRate: StateFlow<Float> = _speechRate

    private val _availableVoices = MutableStateFlow<List<VoiceOption>>(emptyList())
    val availableVoices: StateFlow<List<VoiceOption>> = _availableVoices

    private val _selectedVoiceName = MutableStateFlow<String?>(null)
    val selectedVoiceName: StateFlow<String?> = _selectedVoiceName

    var onChapterComplete: (() -> Unit)? = null
    var onPlaybackStateChanged: ((Boolean, Int) -> Unit)? = null

    init {
        tts = TextToSpeech(context.applicationContext, this)
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AufiClone::TtsWakeLock")
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale.US
            isReady = true
            refreshVoices()
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}

                override fun onDone(utteranceId: String?) {
                    val doneIdx = utteranceId?.toIntOrNull() ?: return
                    if (!_isPlaying.value) return
                    val next = doneIdx + 1
                    if (next < sentences.size) {
                        _currentIndex.value = next
                        onPlaybackStateChanged?.invoke(true, next)
                        speakCurrent()
                    } else {
                        _isPlaying.value = false
                        releaseWakeLock()
                        onPlaybackStateChanged?.invoke(false, doneIdx)
                        onChapterComplete?.invoke()
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    _isPlaying.value = false
                    releaseWakeLock()
                    onPlaybackStateChanged?.invoke(false, _currentIndex.value)
                }
            })
        }
    }

    fun refreshVoices() {
        val rawVoices = tts?.voices ?: return
        val mapped = rawVoices
            .filter { it.locale != null }
            .sortedWith(
                compareBy<Voice>(
                    { it.isNetworkConnectionRequired },
                    { it.locale.displayLanguage },
                    { it.name }
                )
            )
            .mapIndexed { idx, v ->
                val lang = v.locale.displayName
                val offlineTag = if (!v.isNetworkConnectionRequired) "Offline" else "Online"
                val shortCode = v.name.substringAfter("-x-").substringBefore("-").uppercase()
                val label = "${v.locale.displayLanguage} (${v.locale.country}) • $shortCode #$idx"
                VoiceOption(
                    voice = v,
                    displayName = label,
                    languageLabel = "$lang • $offlineTag",
                    isOffline = !v.isNetworkConnectionRequired
                )
            }
        _availableVoices.value = mapped
        if (_selectedVoiceName.value == null) {
            _selectedVoiceName.value = tts?.voice?.name
        }
    }

    fun selectVoice(option: VoiceOption, preview: Boolean = true) {
        if (!isReady) return
        tts?.voice = option.voice
        _selectedVoiceName.value = option.voice.name
        if (_isPlaying.value) {
            speakCurrent()
        } else if (preview) {
            tts?.setSpeechRate(_speechRate.value)
            tts?.speak("Hello, this voice is ready for your novel.", TextToSpeech.QUEUE_FLUSH, null, "preview")
        }
    }

    fun selectLanguageByCode(langCode: String) {
        val match = _availableVoices.value.firstOrNull {
            it.voice.locale.language.equals(langCode, ignoreCase = true) && it.isOffline
        } ?: _availableVoices.value.firstOrNull {
            it.voice.locale.language.equals(langCode, ignoreCase = true)
        }
        if (match != null) {
            tts?.voice = match.voice
            _selectedVoiceName.value = match.voice.name
        } else {
            tts?.language = Locale(langCode)
        }
    }

    fun loadChapter(newSentences: List<String>, startIndex: Int = 0) {
        stop()
        sentences = newSentences
        _currentIndex.value = startIndex.coerceIn(0, (newSentences.size - 1).coerceAtLeast(0))
    }

    fun play(fromIndex: Int = _currentIndex.value) {
        if (!isReady || sentences.isEmpty()) return
        _currentIndex.value = fromIndex.coerceIn(0, sentences.size - 1)
        _isPlaying.value = true
        acquireWakeLock()
        onPlaybackStateChanged?.invoke(true, _currentIndex.value)
        speakCurrent()
    }

    fun pause() {
        _isPlaying.value = false
        tts?.stop()
        releaseWakeLock()
        onPlaybackStateChanged?.invoke(false, _currentIndex.value)
    }

    fun stop() {
        _isPlaying.value = false
        tts?.stop()
        releaseWakeLock()
        onPlaybackStateChanged?.invoke(false, _currentIndex.value)
    }

    fun seekTo(index: Int) {
        if (sentences.isEmpty()) return
        val clamped = index.coerceIn(0, sentences.size - 1)
        _currentIndex.value = clamped
        onPlaybackStateChanged?.invoke(_isPlaying.value, clamped)
        if (_isPlaying.value) speakCurrent()
    }

    fun skipBy(delta: Int) {
        seekTo(_currentIndex.value + delta)
    }

    fun setRate(rate: Float) {
        _speechRate.value = rate
        tts?.setSpeechRate(rate)
        if (_isPlaying.value) speakCurrent()
    }

    private fun speakCurrent() {
        val idx = _currentIndex.value
        val text = sentences.getOrNull(idx) ?: return
        tts?.setSpeechRate(_speechRate.value)
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), idx.toString())
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == false) {
            wakeLock?.acquire(90 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        if (wakeLock?.isHeld == true) {
            wakeLock?.release()
        }
    }

    fun shutdown() {
        stop()
        tts?.shutdown()
    }
}
