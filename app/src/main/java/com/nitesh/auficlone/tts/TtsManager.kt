package com.nitesh.auficlone.tts

import android.content.Context
import android.os.Bundle
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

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

    var onChapterComplete: (() -> Unit)? = null

    init {
        tts = TextToSpeech(context.applicationContext, this)
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AufiClone::TtsWakeLock")
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale.US
            isReady = true
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}

                override fun onDone(utteranceId: String?) {
                    val doneIdx = utteranceId?.toIntOrNull() ?: return
                    if (!_isPlaying.value) return
                    val next = doneIdx + 1
                    if (next < sentences.size) {
                        _currentIndex.value = next
                        speakCurrent()
                    } else {
                        _isPlaying.value = false
                        releaseWakeLock()
                        onChapterComplete?.invoke()
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    _isPlaying.value = false
                    releaseWakeLock()
                }
            })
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
        speakCurrent()
    }

    fun pause() {
        _isPlaying.value = false
        tts?.stop()
        releaseWakeLock()
    }

    fun stop() {
        _isPlaying.value = false
        tts?.stop()
        releaseWakeLock()
    }

    fun skipNext() {
        if (sentences.isEmpty()) return
        val next = (_currentIndex.value + 1).coerceAtMost(sentences.size - 1)
        _currentIndex.value = next
        if (_isPlaying.value) speakCurrent()
    }

    fun skipPrevious() {
        if (sentences.isEmpty()) return
        val prev = (_currentIndex.value - 1).coerceAtLeast(0)
        _currentIndex.value = prev
        if (_isPlaying.value) speakCurrent()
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
        val params = Bundle()
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, params, idx.toString())
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == false) {
            wakeLock?.acquire(60 * 60 * 1000L)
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
