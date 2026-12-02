package com.nitesh.auficlone

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.mlkit.nl.translate.TranslateLanguage
import com.nitesh.auficlone.media.MediaNotificationHelper
import com.nitesh.auficlone.parser.ContentExtractor
import com.nitesh.auficlone.parser.ExtractedChapter
import com.nitesh.auficlone.translate.TranslationManager
import com.nitesh.auficlone.tts.TtsManager
import com.nitesh.auficlone.tts.VoiceOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val NavyBg = Color(0xFF0E1422)
private val CardBg = Color(0xFF192236)
private val SurfaceElevated = Color(0xFF222D45)
private val AufiOrange = Color(0xFFF25C2A)
private val HighlightBg = Color(0xFF3A231D)
private val TextPrimary = Color(0xFFF3F4F6)
private val TextMuted = Color(0xFF9CA3AF)

enum class Screen { HOME, BROWSER, READER }

class MainActivity : ComponentActivity() {
    private lateinit var ttsManager: TtsManager
    private lateinit var mediaHelper: MediaNotificationHelper

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ttsManager = TtsManager(this)
        mediaHelper = MediaNotificationHelper(
            context = this,
            onPlayPause = {
                if (ttsManager.isPlaying.value) ttsManager.pause() else ttsManager.play()
            },
            onPrev = { ttsManager.skipBy(-1) },
            onNext = { ttsManager.skipBy(1) }
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = NavyBg,
                    surface = CardBg,
                    primary = AufiOrange,
                    onBackground = TextPrimary,
                    onSurface = TextPrimary
                )
            ) {
                AufiCloneApp(ttsManager, mediaHelper)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        mediaHelper.release()
        ttsManager.shutdown()
    }
}

@Composable
fun AufiCloneApp(ttsManager: TtsManager, mediaHelper: MediaNotificationHelper) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var currentScreen by remember { mutableStateOf(Screen.HOME) }
    var browserUrl by remember { mutableStateOf("https://www.google.com") }

    // Preloaded 10-chapter queue
    val chapterQueue = remember { mutableStateListOf<ExtractedChapter>() }
    var activeChapterIdx by remember { mutableIntStateOf(0) }
    var autoAdvance by remember { mutableStateOf(true) }

    // Translation state per chapter (stores translated sentences if active)
    var translatedSentences by remember { mutableStateOf<List<String>?>(null) }
    var isTranslating by remember { mutableStateOf(false) }
    var translateStatus by remember { mutableStateOf("") }
    var activeTargetLang by remember { mutableStateOf<String?>(null) }

    // Headless preloader URL state
    var preloadTargetUrl by remember { mutableStateOf<String?>(null) }
    var isPreloading by remember { mutableStateOf(false) }

    val isPlaying by ttsManager.isPlaying.collectAsState()
    val currentSentenceIdx by ttsManager.currentIndex.collectAsState()
    val speechRate by ttsManager.speechRate.collectAsState()
    val availableVoices by ttsManager.availableVoices.collectAsState()
    val selectedVoiceName by ttsManager.selectedVoiceName.collectAsState()

    val activeChapter = chapterQueue.getOrNull(activeChapterIdx)
    val displaySentences = translatedSentences ?: activeChapter?.sentences.orEmpty()

    // Keep media notification synced
    LaunchedEffect(activeChapter, isPlaying, currentSentenceIdx) {
        if (activeChapter != null) {
            val total = displaySentences.size.coerceAtLeast(1)
            mediaHelper.updateNotification(
                title = activeChapter.title,
                subtitle = "Sentence ${currentSentenceIdx + 1} / $total",
                isPlaying = isPlaying
            )
        }
    }

    fun playChapterAt(index: Int) {
        val ch = chapterQueue.getOrNull(index) ?: return
        activeChapterIdx = index
        translatedSentences = null
        activeTargetLang = null
        ttsManager.loadChapter(ch.sentences, 0)
        ttsManager.play(0)
        currentScreen = Screen.READER

        // Trigger preloader if queue has room (< 10)
        val lastNext = chapterQueue.lastOrNull()?.nextUrl
        if (chapterQueue.size < 10 && lastNext != null && !isPreloading) {
            preloadTargetUrl = lastNext
        }
    }

    // Auto-advance when chapter finishes
    DisposableEffect(ttsManager, autoAdvance, chapterQueue.size, activeChapterIdx) {
        ttsManager.onChapterComplete = {
            if (autoAdvance && activeChapterIdx + 1 < chapterQueue.size) {
                Handler(Looper.getMainLooper()).post {
                    playChapterAt(activeChapterIdx + 1)
                }
            }
        }
        onDispose { ttsManager.onChapterComplete = null }
    }

    // Hidden Background WebView for automatic 10-chapter preloading
    if (preloadTargetUrl != null) {
        HiddenChapterPreloader(
            url = preloadTargetUrl!!,
            onExtracted = { nextChapter ->
                if (nextChapter != null && chapterQueue.none { it.sourceUrl == nextChapter.sourceUrl }) {
                    chapterQueue.add(nextChapter)
                }
                val canLoadMore = chapterQueue.size < 10 && nextChapter?.nextUrl != null &&
                    chapterQueue.none { it.sourceUrl == nextChapter.nextUrl }
                if (canLoadMore) {
                    preloadTargetUrl = nextChapter?.nextUrl
                } else {
                    preloadTargetUrl = null
                    isPreloading = false
                }
            },
            onLoadingState = { isPreloading = it }
        )
    }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val fileName = getFileName(context, uri)
                val chapter = withContext(Dispatchers.IO) {
                    ContentExtractor.readLocalFile(context, uri, fileName)
                }
                if (chapter != null) {
                    chapterQueue.clear()
                    chapterQueue.add(chapter)
                    playChapterAt(0)
                } else {
                    Toast.makeText(context, "Could not read text from file", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun openInBrowser(input: String) {
        val trimmed = input.trim()
        browserUrl = when {
            trimmed.isEmpty() -> "https://www.google.com"
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.contains(".") && !trimmed.contains(" ") -> "https://$trimmed"
            else -> "https://www.google.com/search?q=${Uri.encode(trimmed)}"
        }
        currentScreen = Screen.BROWSER
    }

    Scaffold(
        containerColor = NavyBg,
        bottomBar = {
            if (activeChapter != null && currentScreen != Screen.READER) {
                MiniPlayerBar(
                    title = activeChapter.title,
                    progressText = "${currentSentenceIdx + 1}/${displaySentences.size}",
                    isPlaying = isPlaying,
                    onTogglePlay = { if (isPlaying) ttsManager.pause() else ttsManager.play() },
                    onOpenReader = { currentScreen = Screen.READER }
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (currentScreen) {
                Screen.HOME -> HomeScreen(
                    onOpenLink = { openInBrowser(it) },
                    onPickFile = {
                        filePicker.launch(arrayOf("text/plain", "application/epub+zip", "*/*"))
                    }
                )

                Screen.BROWSER -> InAppBrowserScreen(
                    initialUrl = browserUrl,
                    onClose = { currentScreen = Screen.HOME },
                    onExtractChapter = { chapter ->
                        chapterQueue.clear()
                        chapterQueue.add(chapter)
                        playChapterAt(0)
                        if (chapter.nextUrl != null) {
                            preloadTargetUrl = chapter.nextUrl
                        }
                    }
                )

                Screen.READER -> ReaderPlayerScreen(
                    chapter = activeChapter,
                    sentences = displaySentences,
                    currentIdx = currentSentenceIdx,
                    isPlaying = isPlaying,
                    speechRate = speechRate,
                    chapterQueue = chapterQueue,
                    activeChapterIdx = activeChapterIdx,
                    isPreloading = isPreloading,
                    autoAdvance = autoAdvance,
                    availableVoices = availableVoices,
                    selectedVoiceName = selectedVoiceName,
                    isTranslating = isTranslating,
                    translateStatus = translateStatus,
                    activeTargetLang = activeTargetLang,
                    onBack = { currentScreen = Screen.HOME },
                    onSentenceClick = { idx -> ttsManager.play(idx) },
                    onTogglePlay = { if (isPlaying) ttsManager.pause() else ttsManager.play() },
                    onSeek = { idx -> ttsManager.seekTo(idx) },
                    onSkipBy = { delta -> ttsManager.skipBy(delta) },
                    onChangeRate = { newRate -> ttsManager.setRate(newRate) },
                    onSelectChapter = { idx -> playChapterAt(idx) },
                    onToggleAutoAdvance = { autoAdvance = it },
                    onSelectVoice = { voice -> ttsManager.selectVoice(voice) },
                    onRefreshVoices = { ttsManager.refreshVoices() },
                    onTranslate = { sourceCode, targetCode ->
                        val baseSentences = activeChapter?.sentences ?: return@ReaderPlayerScreen
                        if (targetCode == null) {
                            translatedSentences = null
                            activeTargetLang = null
                            ttsManager.loadChapter(baseSentences, currentSentenceIdx)
                            if (isPlaying) ttsManager.play(currentSentenceIdx)
                        } else {
                            scope.launch {
                                isTranslating = true
                                val out = TranslationManager.translateSentences(
                                    sentences = baseSentences,
                                    sourceCode = sourceCode,
                                    targetCode = targetCode,
                                    onStatus = { translateStatus = it }
                                )
                                isTranslating = false
                                if (out != null) {
                                    translatedSentences = out
                                    activeTargetLang = targetCode
                                    ttsManager.selectLanguageByCode(targetCode)
                                    val resumeIdx = currentSentenceIdx.coerceIn(0, out.size - 1)
                                    ttsManager.loadChapter(out, resumeIdx)
                                    ttsManager.play(resumeIdx)
                                } else {
                                    Toast.makeText(context, translateStatus, Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    },
                    onNextChapter = {
                        if (activeChapterIdx + 1 < chapterQueue.size) {
                            playChapterAt(activeChapterIdx + 1)
                        } else if (activeChapter?.nextUrl != null) {
                            openInBrowser(activeChapter.nextUrl)
                        }
                    }
                )
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun HiddenChapterPreloader(
    url: String,
    onExtracted: (ExtractedChapter?) -> Unit,
    onLoadingState: (Boolean) -> Unit
) {
    val handler = remember { Handler(Looper.getMainLooper()) }
    var lastLoadedUrl by remember { mutableStateOf("") }

    AndroidView(
        factory = { ctx ->
            WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                        if (finishedUrl == null || finishedUrl == lastLoadedUrl) return
                        lastLoadedUrl = finishedUrl
                        handler.postDelayed({
                            view?.evaluateJavascript(ContentExtractor.EXTRACT_SCRIPT) { result ->
                                val ch = ContentExtractor.parseJsResult(result, finishedUrl)
                                onExtracted(ch)
                            }
                        }, 1600L)
                    }
                }
            }
        },
        update = { webView ->
            if (url != lastLoadedUrl) {
                onLoadingState(true)
                webView.loadUrl(url)
            }
        },
        modifier = Modifier.size(1.dp)
    )
}

@Composable
fun HomeScreen(
    onOpenLink: (String) -> Unit,
    onPickFile: () -> Unit
) {
    var query by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp)
    ) {
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "What to listen to today?",
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            color = TextPrimary
        )
        Spacer(modifier = Modifier.height(18.dp))

        Card(
            colors = CardDefaults.cardColors(containerColor = CardBg),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Paste a chapter link or search", color = TextMuted) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { onOpenLink(query) }),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = { onOpenLink(query) },
                    colors = ButtonDefaults.buttonColors(containerColor = AufiOrange),
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Icon(Icons.Default.Headphones, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Open in Browser & Listen", fontWeight = FontWeight.SemiBold)
                }
                Spacer(modifier = Modifier.height(10.dp))
                TextButton(
                    onClick = onPickFile,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) {
                    Text(
                        text = "or open an EPUB / TXT file",
                        color = AufiOrange,
                        fontSize = 14.sp
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
        Text("Quick Sites", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
        Spacer(modifier = Modifier.height(10.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            QuickSiteChip("wtr-lab.com") { onOpenLink("https://wtr-lab.com") }
            QuickSiteChip("google.com") { onOpenLink("https://www.google.com") }
        }
    }
}

@Composable
fun QuickSiteChip(label: String, onClick: () -> Unit) {
    Surface(
        color = CardBg,
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Icon(Icons.Default.Public, contentDescription = null, tint = AufiOrange, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(label, color = TextPrimary, fontSize = 13.sp)
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun InAppBrowserScreen(
    initialUrl: String,
    onClose: () -> Unit,
    onExtractChapter: (ExtractedChapter) -> Unit
) {
    val context = LocalContext.current
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var currentUrl by remember { mutableStateOf(initialUrl) }
    var progress by remember { mutableIntStateOf(0) }

    BackHandler {
        if (webViewRef?.canGoBack() == true) {
            webViewRef?.goBack()
        } else {
            onClose()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CardBg)
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                IconButton(onClick = onClose) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = TextPrimary)
                }
                IconButton(onClick = { if (webViewRef?.canGoBack() == true) webViewRef?.goBack() }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
                }
                IconButton(onClick = { if (webViewRef?.canGoForward() == true) webViewRef?.goForward() }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Forward", tint = TextPrimary)
                }
                Text(
                    text = currentUrl.removePrefix("https://").removePrefix("http://"),
                    color = TextMuted,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp)
                )
                IconButton(onClick = { webViewRef?.reload() }) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = TextPrimary)
                }
            }

            if (progress in 1..99) {
                LinearProgressIndicator(
                    progress = { progress / 100f },
                    color = AufiOrange,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                if (url != null) currentUrl = url
                            }
                        }
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                progress = newProgress
                            }
                        }
                        loadUrl(initialUrl)
                        webViewRef = this
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        FloatingActionButton(
            onClick = {
                webViewRef?.evaluateJavascript(ContentExtractor.EXTRACT_SCRIPT) { result ->
                    val chapter = ContentExtractor.parseJsResult(result, currentUrl)
                    if (chapter != null) {
                        onExtractChapter(chapter)
                    } else {
                        Toast.makeText(context, "Open a chapter page first to listen", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            containerColor = AufiOrange,
            contentColor = Color.White,
            shape = CircleShape,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(20.dp)
        ) {
            Icon(Icons.Default.Headphones, contentDescription = "Listen to this page")
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderPlayerScreen(
    chapter: ExtractedChapter?,
    sentences: List<String>,
    currentIdx: Int,
    isPlaying: Boolean,
    speechRate: Float,
    chapterQueue: List<ExtractedChapter>,
    activeChapterIdx: Int,
    isPreloading: Boolean,
    autoAdvance: Boolean,
    availableVoices: List<VoiceOption>,
    selectedVoiceName: String?,
    isTranslating: Boolean,
    translateStatus: String,
    activeTargetLang: String?,
    onBack: () -> Unit,
    onSentenceClick: (Int) -> Unit,
    onTogglePlay: () -> Unit,
    onSeek: (Int) -> Unit,
    onSkipBy: (Int) -> Unit,
    onChangeRate: (Float) -> Unit,
    onSelectChapter: (Int) -> Unit,
    onToggleAutoAdvance: (Boolean) -> Unit,
    onSelectVoice: (VoiceOption) -> Unit,
    onRefreshVoices: () -> Unit,
    onTranslate: (String, String?) -> Unit,
    onNextChapter: () -> Unit
) {
    if (chapter == null) return
    val context = LocalContext.current
    val listState = rememberLazyListState()

    var showChapterSheet by remember { mutableStateOf(false) }
    var showVoiceSheet by remember { mutableStateOf(false) }
    var showTranslateSheet by remember { mutableStateOf(false) }
    var showSettingsSheet by remember { mutableStateOf(false) }

    LaunchedEffect(currentIdx) {
        if (currentIdx in sentences.indices) {
            listState.animateScrollToItem((currentIdx - 1).coerceAtLeast(0))
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Top Header
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .background(CardBg)
                .padding(horizontal = 6.dp, vertical = 8.dp)
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = chapter.title,
                    color = TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Ch ${activeChapterIdx + 1} • Loaded ${chapterQueue.size}/10" + if (isPreloading) " (Loading...)" else "",
                    color = TextMuted,
                    fontSize = 11.sp
                )
            }
            IconButton(onClick = { showTranslateSheet = true }) {
                Icon(
                    Icons.Default.Translate,
                    contentDescription = "Translate",
                    tint = if (activeTargetLang != null) AufiOrange else TextPrimary
                )
            }
            IconButton(onClick = { showChapterSheet = true }) {
                Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = "Chapters", tint = TextPrimary)
            }
            IconButton(onClick = { showSettingsSheet = true }) {
                Icon(Icons.Default.MoreVert, contentDescription = "Settings", tint = TextPrimary)
            }
        }

        if (isTranslating) {
            LinearProgressIndicator(color = AufiOrange, modifier = Modifier.fillMaxWidth())
            Text(
                text = translateStatus,
                color = AufiOrange,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }

        // Sentences Reader
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f)
        ) {
            itemsIndexed(sentences) { index, sentence ->
                val isActive = index == currentIdx
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isActive) HighlightBg else Color.Transparent)
                        .then(
                            if (isActive) Modifier.border(1.dp, AufiOrange.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                            else Modifier
                        )
                        .clickable { onSentenceClick(index) }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = sentence,
                        color = if (isActive) Color.White else TextPrimary.copy(alpha = 0.88f),
                        fontSize = 17.sp,
                        lineHeight = 26.sp
                    )
                }
            }

            if (activeChapterIdx + 1 < chapterQueue.size || chapter.nextUrl != null) {
                item {
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = onNextChapter,
                        colors = ButtonDefaults.buttonColors(containerColor = AufiOrange),
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Next Chapter")
                    }
                }
            }
        }

        // Upgraded Media Player Dock
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(CardBg)
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            val maxIdx = (sentences.size - 1).coerceAtLeast(1)
            Slider(
                value = currentIdx.toFloat(),
                onValueChange = { onSeek(it.roundToInt()) },
                valueRange = 0f..maxIdx.toFloat(),
                colors = SliderDefaults.colors(
                    thumbColor = AufiOrange,
                    activeTrackColor = AufiOrange,
                    inactiveTrackColor = SurfaceElevated
                ),
                modifier = Modifier.height(24.dp)
            )

            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Sentence ${currentIdx + 1} / ${sentences.size}", color = TextMuted, fontSize = 11.sp)
                val pct = ((currentIdx + 1) * 100f / sentences.size.coerceAtLeast(1)).roundToInt()
                Text("$pct%", color = TextMuted, fontSize = 11.sp)
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                TextButton(onClick = { showVoiceSheet = true }) {
                    Icon(Icons.Default.RecordVoiceOver, contentDescription = "Voices", tint = AufiOrange, modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Voice", color = TextPrimary, fontSize = 12.sp)
                }

                IconButton(onClick = { onSkipBy(-5) }) {
                    Icon(Icons.Default.Replay5, contentDescription = "Back 5", tint = TextPrimary)
                }

                IconButton(onClick = { onSkipBy(-1) }) {
                    Icon(Icons.Default.SkipPrevious, contentDescription = "Prev", tint = TextPrimary, modifier = Modifier.size(30.dp))
                }

                IconButton(
                    onClick = onTogglePlay,
                    modifier = Modifier
                        .size(56.dp)
                        .background(AufiOrange, CircleShape)
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = "Play/Pause",
                        tint = Color.White,
                        modifier = Modifier.size(32.dp)
                    )
                }

                IconButton(onClick = { onSkipBy(1) }) {
                    Icon(Icons.Default.SkipNext, contentDescription = "Next", tint = TextPrimary, modifier = Modifier.size(30.dp))
                }

                IconButton(onClick = { onSkipBy(5) }) {
                    Icon(Icons.Default.Forward5, contentDescription = "Forward 5", tint = TextPrimary)
                }

                TextButton(onClick = {
                    val nextRate = when {
                        speechRate < 1.1f -> 1.25f
                        speechRate < 1.4f -> 1.5f
                        speechRate < 1.8f -> 2.0f
                        else -> 1.0f
                    }
                    onChangeRate(nextRate)
                }) {
                    Text("${speechRate}x", color = AufiOrange, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }
        }
    }

    // Chapter List Bottom Sheet (Aufi-style)
    if (showChapterSheet) {
        ModalBottomSheet(onDismissRequest = { showChapterSheet = false }, containerColor = CardBg) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("Chapter List", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                Text(
                    text = "Loaded ${chapterQueue.size}/10" + if (isPreloading) " • Preloading next chapters..." else "",
                    fontSize = 13.sp,
                    color = TextMuted
                )
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { (chapterQueue.size / 10f).coerceIn(0f, 1f) },
                    color = AufiOrange,
                    trackColor = SurfaceElevated,
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                )
                Spacer(modifier = Modifier.height(12.dp))

                LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                    itemsIndexed(chapterQueue) { idx, ch ->
                        val isCurrent = idx == activeChapterIdx
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isCurrent) HighlightBg else Color.Transparent)
                                .clickable {
                                    showChapterSheet = false
                                    onSelectChapter(idx)
                                }
                                .padding(horizontal = 12.dp, vertical = 12.dp)
                        ) {
                            Icon(
                                imageVector = if (isCurrent) Icons.Default.GraphicEq else Icons.Default.MenuBook,
                                contentDescription = null,
                                tint = if (isCurrent) AufiOrange else TextMuted
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${idx + 1} • ${ch.title}",
                                    color = if (isCurrent) AufiOrange else TextPrimary,
                                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (isCurrent) {
                                    Text("Now playing", color = TextMuted, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    // Offline Google TTS Voice Picker Sheet
    if (showVoiceSheet) {
        LaunchedEffect(Unit) { onRefreshVoices() }
        var offlineOnly by remember { mutableStateOf(true) }
        val filteredVoices = remember(availableVoices, offlineOnly) {
            if (offlineOnly) availableVoices.filter { it.isOffline } else availableVoices
        }

        ModalBottomSheet(onDismissRequest = { showVoiceSheet = false }, containerColor = CardBg) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("TTS Voices (${filteredVoices.size})", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                    TextButton(onClick = {
                        try {
                            context.startActivity(Intent("com.android.settings.TTS_SETTINGS"))
                        } catch (_: Exception) {}
                    }) {
                        Text("Download More", color = AufiOrange, fontSize = 12.sp)
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = offlineOnly,
                        onCheckedChange = { offlineOnly = it },
                        colors = CheckboxDefaults.colors(checkedColor = AufiOrange)
                    )
                    Text("Offline voices only", color = TextPrimary, fontSize = 13.sp)
                }

                LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                    itemsIndexed(filteredVoices) { _, voiceOpt ->
                        val isSelected = voiceOpt.voice.name == selectedVoiceName
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isSelected) HighlightBg else Color.Transparent)
                                .clickable { onSelectVoice(voiceOpt) }
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.RecordVoiceOver,
                                contentDescription = null,
                                tint = if (isSelected) AufiOrange else TextMuted
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(voiceOpt.displayName, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                Text(voiceOpt.languageLabel, color = TextMuted, fontSize = 11.sp)
                            }
                            if (isSelected) {
                                Icon(Icons.Default.Check, contentDescription = null, tint = AufiOrange)
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    // Translation Sheet (Offline ML Kit)
    if (showTranslateSheet) {
        var sourceCode by remember { mutableStateOf(TranslateLanguage.ENGLISH) }
        ModalBottomSheet(onDismissRequest = { showTranslateSheet = false }, containerColor = CardBg) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("Offline Chapter Translation", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                Text("Source: English • Tap target language to translate", fontSize = 12.sp, color = TextMuted)
                Spacer(modifier = Modifier.height(10.dp))

                if (activeTargetLang != null) {
                    OutlinedButton(
                        onClick = {
                            showTranslateSheet = false
                            onTranslate(sourceCode, null)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Show Original Text", color = AufiOrange)
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }

                LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                    itemsIndexed(TranslationManager.SUPPORTED_LANGUAGES) { _, lang ->
                        val isSelected = lang.mlKitCode == activeTargetLang
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isSelected) HighlightBg else Color.Transparent)
                                .clickable {
                                    showTranslateSheet = false
                                    onTranslate(sourceCode, lang.mlKitCode)
                                }
                                .padding(horizontal = 12.dp, vertical = 12.dp)
                        ) {
                            Text(lang.label, color = TextPrimary, fontSize = 15.sp, modifier = Modifier.weight(1f))
                            if (isSelected) {
                                Icon(Icons.Default.Check, contentDescription = null, tint = AufiOrange)
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    // Reading Settings Sheet (Aufi-style)
    if (showSettingsSheet) {
        ModalBottomSheet(onDismissRequest = { showSettingsSheet = false }, containerColor = CardBg) {
            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
                Text(chapter.title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Auto-advance when a chapter ends", color = TextPrimary, fontWeight = FontWeight.Medium)
                        Text("Move to next preloaded chapter automatically", color = TextMuted, fontSize = 12.sp)
                    }
                    Switch(
                        checked = autoAdvance,
                        onCheckedChange = onToggleAutoAdvance,
                        colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = AufiOrange)
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
fun MiniPlayerBar(
    title: String,
    progressText: String,
    isPlaying: Boolean,
    onTogglePlay: () -> Unit,
    onOpenReader: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .background(CardBg)
            .clickable(onClick = onOpenReader)
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Icon(Icons.Default.Headphones, contentDescription = null, tint = AufiOrange)
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(text = progressText, color = TextMuted, fontSize = 11.sp)
        }
        IconButton(onClick = onTogglePlay) {
            Icon(
                imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = "Play/Pause",
                tint = AufiOrange
            )
        }
    }
}

private fun getFileName(context: android.content.Context, uri: Uri): String {
    var name = "Local Book"
    context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (idx >= 0 && cursor.moveToFirst()) {
            name = cursor.getString(idx) ?: name
        }
    }
    return name
}
