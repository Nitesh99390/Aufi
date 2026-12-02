package com.nitesh.auficlone.tts

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.nitesh.auficlone.data.LibraryStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

class TtsManager(private val context: Context) : TextToSpeech.OnInitListener {

    private val appCtx = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var tts: TextToSpeech? = null
    private var isReady = false
    private var sentences: List<String> = emptyList()
    private var wakeLock: PowerManager.WakeLock? = null

    private var currentTitle: String = "ANE"
    private var currentLangCode: String = "en"
    private var sleepEndAtMs: Long = 0L
    private var sleepAfterChapter: Boolean = false
    private var pendingPlayIndex: Int? = null
    private var resumeOnFocusGain = false
    private var consecutiveErrors = 0

    private val _currentIndex = MutableStateFlow(0)
    val currentIndex: StateFlow<Int> = _currentIndex

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying

    private val _speechRate = MutableStateFlow(LibraryStore.getSpeechRate(appCtx))
    val speechRate: StateFlow<Float> = _speechRate

    private val _pitch = MutableStateFlow(1.0f)
    val pitch: StateFlow<Float> = _pitch

    private val _wordRange = MutableStateFlow<IntRange?>(null)
    val wordRange: StateFlow<IntRange?> = _wordRange

    private val _activeVoiceName = MutableStateFlow<String?>(null)
    val activeVoiceName: StateFlow<String?> = _activeVoiceName

    private val _sleepLabel = MutableStateFlow<String?>(null)
    val sleepLabel: StateFlow<String?> = _sleepLabel

    var onChapterComplete: (() -> Unit)? = null
    var onProgressSaved: ((sentenceIndex: Int, totalSentences: Int) -> Unit)? = null

    private val sleepTicker = object : Runnable {
        override fun run() {
            if (sleepEndAtMs > 0L) {
                val rem = sleepEndAtMs - System.currentTimeMillis()
                if (rem <= 0L) {
                    sleepEndAtMs = 0L
                    _sleepLabel.value = null
                    pause()
                    return
                } else {
                    val mins = ((rem + 59_999L) / 60_000L).coerceAtLeast(1L)
                    _sleepLabel.value = "${mins}m"
                    mainHandler.postDelayed(this, 10_000L)
                }
            }
        }
    }

    init {
        AudioPlaybackService.activeManager = this
        // Explicitly prefer Google Speech Services (highest natural neural voice quality!)
        tts = try {
            TextToSpeech(appCtx, this, "com.google.android.tts")
        } catch (_: Throwable) {
            TextToSpeech(appCtx, this)
        }
        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ANE::TtsWakeLock").apply {
            setReferenceCounted(false)
        }
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            // Fallback to default device engine if Google TTS package isn't installed
            if (tts != null) {
                try { tts?.shutdown() } catch (_: Throwable) {}
                tts = TextToSpeech(appCtx) { st ->
                    if (st == TextToSpeech.SUCCESS) finishEngineSetup()
                }
            }
            return
        }
        finishEngineSetup()
    }

    private fun finishEngineSetup() {
        isReady = true
        // Use high-fidelity MEDIA + SPEECH audio channel (crisp studio clarity, never tinny voice-call channel!)
        try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            tts?.setAudioAttributes(attrs)
        } catch (_: Throwable) {}

        applyLanguageAndSavedVoice(currentLangCode)

        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                consecutiveErrors = 0
                _wordRange.value = null
            }

            override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                if (utteranceId == "preview") return
                if (end > start && start >= 0) {
                    _wordRange.value = start until end
                }
            }

            override fun onDone(utteranceId: String?) {
                if (utteranceId == "preview") return
                val doneIdx = utteranceId?.toIntOrNull() ?: return
                if (!_isPlaying.value) return
                // Ignore late callbacks from an utterance that was already flushed (skip / seek)
                if (doneIdx != _currentIndex.value) return
                _wordRange.value = null
                val next = doneIdx + 1
                if (next < sentences.size) {
                    _currentIndex.value = next
                    onProgressSaved?.invoke(next, sentences.size)
                    speakCurrent()
                } else {
                    if (sleepAfterChapter) {
                        sleepAfterChapter = false
                        _sleepLabel.value = null
                        pause()
                        return
                    }
                    _isPlaying.value = false
                    releaseWakeLock()
                    abandonAudioFocus()
                    mainHandler.post { onChapterComplete?.invoke() }
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                handleUtteranceError(utteranceId)
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                handleUtteranceError(utteranceId)
            }
        })

        // play() may have been requested before the engine finished initialising
        pendingPlayIndex?.let { idx ->
            pendingPlayIndex = null
            mainHandler.post { play(idx) }
        }
    }

    // One bad sentence must not kill the whole chapter: skip it, but give up after repeated failures
    private fun handleUtteranceError(utteranceId: String?) {
        if (utteranceId == "preview") return
        _wordRange.value = null
        val idx = utteranceId?.toIntOrNull()
        consecutiveErrors++
        if (_isPlaying.value && idx != null && idx == _currentIndex.value && consecutiveErrors <= 3 && idx + 1 < sentences.size) {
            _currentIndex.value = idx + 1
            mainHandler.post { if (_isPlaying.value) speakCurrent() }
        } else {
            _isPlaying.value = false
            releaseWakeLock()
            abandonAudioFocus()
        }
    }

    fun setLanguageForCode(langCode: String) {
        val clean = if (langCode == "off" || langCode.isBlank()) "en" else langCode.lowercase(Locale.ROOT)
        currentLangCode = clean
        if (isReady) {
            applyLanguageAndSavedVoice(clean)
        }
    }

    private fun voiceQualityScore(v: Voice): Int {
        val n = v.name.lowercase(Locale.ROOT)
        var score = v.quality // 100..500
        // Penalize legacy robotic "*-language" fallback voices
        if (n.endsWith("-language")) score -= 400
        // Prefer natural neural voices (HID/HIC/HIA/HIE for Hindi, TPD/TPF/IOL/SFG for English)
        if (n.contains("hid") || n.contains("hic") || n.contains("tpd") || n.contains("tpf") || n.contains("iol")) {
            score += 180
        } else if (n.contains("hie") || n.contains("hia") || n.contains("sfg") || n.contains("iom")) {
            score += 120
        }
        // Slight preference for fast offline neural voices when quality is equal
        if (!v.isNetworkConnectionRequired) score += 60
        return score
    }

    private fun applyLanguageAndSavedVoice(langCode: String) {
        val engine = tts ?: return
        val locale = localeForCode(langCode)
        try { engine.language = locale } catch (_: Throwable) {}

        val savedVoiceName = LibraryStore.getSavedVoiceForLang(appCtx, langCode)
        val voices = getVoicesForLanguage(langCode)
        val match = savedVoiceName?.let { name -> voices.firstOrNull { it.name == name } }
            ?: voices.maxByOrNull { voiceQualityScore(it) }

        if (match != null) {
            try {
                engine.voice = match
                _activeVoiceName.value = match.name
            } catch (_: Throwable) {}
        }
    }

    fun getVoicesForLanguage(langCode: String): List<Voice> {
        val engine = tts ?: return emptyList()
        val target = if (langCode == "off" || langCode.isBlank()) "en" else langCode.lowercase(Locale.ROOT)
        val all = try { engine.voices?.toList().orEmpty() } catch (_: Throwable) { emptyList() }
        val filtered = all.filter {
            it.locale?.language?.lowercase(Locale.ROOT) == target && !it.name.endsWith("-language", true)
        }.ifEmpty {
            all.filter { it.locale?.language?.lowercase(Locale.ROOT) == target }
        }
        val list = if (filtered.isNotEmpty()) filtered else all
        return list.sortedWith(
            compareBy<Voice>({ it.isNetworkConnectionRequired }, { -voiceQualityScore(it) }, { it.name })
        )
    }

    fun selectVoice(voice: Voice, langCode: String) {
        val clean = if (langCode == "off" || langCode.isBlank()) "en" else langCode.lowercase(Locale.ROOT)
        LibraryStore.saveVoiceForLang(appCtx, clean, voice.name)
        try {
            tts?.voice = voice
            _activeVoiceName.value = voice.name
        } catch (_: Throwable) {}
        if (_isPlaying.value) speakCurrent()
    }

    fun previewVoice(voice: Voice, langCode: String) {
        val sample = when (langCode.lowercase(Locale.ROOT)) {
            "hi" -> "नमस्ते, यह ए एन ई की हाई-क्वालिटी आवाज़ है।"
            "bn" -> "নমস্কার, এটি নভেলএক্সপ্লিন ভয়েসের একটি নমুনা।"
            "mr" -> "नमस्कार, हा नॉवेलएक्सप्लिन आवाजाचा नमुना आहे."
            else -> "Hello, this is a studio voice preview for ANE."
        }
        try {
            if (_isPlaying.value) pause()
            tts?.voice = voice
            tts?.setSpeechRate(_speechRate.value)
            tts?.setPitch(_pitch.value)
            tts?.speak(sample, TextToSpeech.QUEUE_FLUSH, Bundle(), "preview")
        } catch (_: Throwable) {}
    }

    fun loadChapter(title: String, newSentences: List<String>, startIndex: Int = 0) {
        stopInternal(stopNotif = false)
        currentTitle = title.ifBlank { "ANE" }
        sentences = newSentences
        _currentIndex.value = startIndex.coerceIn(0, (newSentences.size - 1).coerceAtLeast(0))
        _wordRange.value = null
    }

    fun play(fromIndex: Int = _currentIndex.value) {
        if (!isReady) {
            pendingPlayIndex = fromIndex
            return
        }
        if (sentences.isEmpty()) return
        _currentIndex.value = fromIndex.coerceIn(0, sentences.size - 1)
        _isPlaying.value = true
        requestAudioFocus()
        acquireWakeLock()
        speakCurrent()
    }

    fun pause(updateNotification: Boolean = true) {
        pendingPlayIndex = null
        resumeOnFocusGain = false
        _isPlaying.value = false
        _wordRange.value = null
        try { tts?.stop() } catch (_: Throwable) {}
        releaseWakeLock()
        abandonAudioFocus()
        if (updateNotification) {
            AudioPlaybackService.updateNotification(
                appCtx,
                currentTitle,
                "Paused • Line ${_currentIndex.value + 1}/${sentences.size.coerceAtLeast(1)}",
                false
            )
        }
    }

    // Transient focus loss (call, notification): stop speaking but KEEP the focus request,
    // otherwise Android never tells us when focus comes back and we could not auto-resume.
    private fun suspendForFocusLoss() {
        if (!_isPlaying.value) return
        _isPlaying.value = false
        _wordRange.value = null
        try { tts?.stop() } catch (_: Throwable) {}
        releaseWakeLock()
        resumeOnFocusGain = true
        AudioPlaybackService.updateNotification(
            appCtx, currentTitle,
            "Paused • Line ${_currentIndex.value + 1}/${sentences.size.coerceAtLeast(1)}", false
        )
    }

    fun stop() {
        stopInternal(stopNotif = true)
    }

    private fun stopInternal(stopNotif: Boolean) {
        pendingPlayIndex = null
        resumeOnFocusGain = false
        _isPlaying.value = false
        _wordRange.value = null
        try { tts?.stop() } catch (_: Throwable) {}
        releaseWakeLock()
        abandonAudioFocus()
        if (stopNotif) AudioPlaybackService.stopService(appCtx)
    }

    fun skipNext() {
        if (sentences.isEmpty()) return
        val next = (_currentIndex.value + 1).coerceAtMost(sentences.size - 1)
        _currentIndex.value = next
        _wordRange.value = null
        onProgressSaved?.invoke(next, sentences.size)
        if (_isPlaying.value) speakCurrent()
    }

    fun skipPrevious() {
        if (sentences.isEmpty()) return
        val prev = (_currentIndex.value - 1).coerceAtLeast(0)
        _currentIndex.value = prev
        _wordRange.value = null
        onProgressSaved?.invoke(prev, sentences.size)
        if (_isPlaying.value) speakCurrent()
    }

    fun setRate(rate: Float) {
        val clamped = rate.coerceIn(0.6f, 2.5f)
        _speechRate.value = clamped
        LibraryStore.setSpeechRate(appCtx, clamped)
        try { tts?.setSpeechRate(clamped) } catch (_: Throwable) {}
        if (_isPlaying.value) speakCurrent()
    }

    fun setPitch(newPitch: Float) {
        val clamped = newPitch.coerceIn(0.8f, 1.25f)
        _pitch.value = clamped
        try { tts?.setPitch(clamped) } catch (_: Throwable) {}
        if (_isPlaying.value) speakCurrent()
    }

    fun setSleepTimerMinutes(minutes: Int) {
        mainHandler.removeCallbacks(sleepTicker)
        sleepAfterChapter = false
        if (minutes <= 0) {
            sleepEndAtMs = 0L
            _sleepLabel.value = null
        } else {
            sleepEndAtMs = System.currentTimeMillis() + minutes * 60_000L
            _sleepLabel.value = "${minutes}m"
            mainHandler.postDelayed(sleepTicker, 10_000L)
        }
    }

    fun setSleepEndOfChapter() {
        mainHandler.removeCallbacks(sleepTicker)
        sleepEndAtMs = 0L
        sleepAfterChapter = true
        _sleepLabel.value = "End Ch"
    }

    private fun speakCurrent() {
        val idx = _currentIndex.value
        val text = sentences.getOrNull(idx) ?: return
        try {
            tts?.setSpeechRate(_speechRate.value)
            tts?.setPitch(_pitch.value)
            val params = Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
            }
            val rc = tts?.speak(text, TextToSpeech.QUEUE_FLUSH, params, idx.toString())
            if (rc == TextToSpeech.ERROR) {
                handleUtteranceError(idx.toString())
                return
            }
            AudioPlaybackService.updateNotification(
                appCtx,
                currentTitle,
                "Line ${idx + 1}/${sentences.size} • ${"%.2f".format(_speechRate.value)}x",
                true
            )
        } catch (_: Throwable) {}
    }

    private fun requestAudioFocus() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setOnAudioFocusChangeListener { change ->
                        when (change) {
                            AudioManager.AUDIOFOCUS_LOSS -> {
                                if (_isPlaying.value) mainHandler.post { pause() }
                            }
                            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                                if (_isPlaying.value) {
                                    mainHandler.post { suspendForFocusLoss() }
                                }
                            }
                            AudioManager.AUDIOFOCUS_GAIN -> {
                                if (resumeOnFocusGain) {
                                    resumeOnFocusGain = false
                                    mainHandler.post { play() }
                                }
                            }
                        }
                    }
                    .build()
                focusRequest = req
                audioManager?.requestAudioFocus(req)
            }
        } catch (_: Throwable) {}
    }

    private fun abandonAudioFocus() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { audioManager?.abandonAudioFocusRequest(it) }
                focusRequest = null
            }
        } catch (_: Throwable) {}
    }

    private fun acquireWakeLock() {
        try {
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(120 * 60 * 1000L)
            }
        } catch (_: Throwable) {}
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Throwable) {}
    }

    fun shutdown() {
        mainHandler.removeCallbacks(sleepTicker)
        stopInternal(stopNotif = true)
        if (AudioPlaybackService.activeManager === this) {
            AudioPlaybackService.activeManager = null
        }
        try { tts?.shutdown() } catch (_: Throwable) {}
    }

    companion object {
        fun localeForCode(code: String): Locale = when (code.lowercase(Locale.ROOT)) {
            "hi" -> Locale("hi", "IN")
            "bn" -> Locale("bn", "IN")
            "mr" -> Locale("mr", "IN")
            "ta" -> Locale("ta", "IN")
            "te" -> Locale("te", "IN")
            "gu" -> Locale("gu", "IN")
            "ur" -> Locale("ur", "PK")
            else -> Locale.US
        }

        fun friendlyVoiceLabel(voice: Voice): String {
            val n = voice.name.lowercase(Locale.ROOT)
            val gender = when {
                n.contains("hid") || n.contains("hie") || (n.contains("male") && !n.contains("female")) ||
                    n.contains("-b-") || n.contains("-d-") || n.contains("tpd") -> "Male"
                n.contains("hia") || n.contains("hic") || n.contains("female") ||
                    n.contains("-a-") || n.contains("-c-") || n.contains("-f-") || n.contains("tpf") -> "Female"
                else -> "Voice"
            }
            val code = voice.name
                .substringAfterLast("#", voice.name)
                .substringBefore("-local")
                .substringBefore("-network")
                .substringAfterLast("-")
                .uppercase(Locale.ROOT)
                .take(8)
            val mode = if (voice.isNetworkConnectionRequired) "Online HD" else "Offline HD"
            return "$gender ($code) • $mode"
        }
    }
}
