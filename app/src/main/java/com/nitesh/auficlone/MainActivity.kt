package com.nitesh.auficlone

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Bundle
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
import com.nitesh.auficlone.parser.ContentExtractor
import com.nitesh.auficlone.parser.ExtractedChapter
import com.nitesh.auficlone.tts.TtsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val NavyBg = Color(0xFF0E1422)
private val CardBg = Color(0xFF192236)
private val AufiOrange = Color(0xFFF25C2A)
private val HighlightBg = Color(0xFF3A231D)
private val TextPrimary = Color(0xFFF3F4F6)
private val TextMuted = Color(0xFF9CA3AF)

enum class Screen { HOME, BROWSER, READER }

class MainActivity : ComponentActivity() {
    private lateinit var ttsManager: TtsManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ttsManager = TtsManager(this)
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
                AufiCloneApp(ttsManager)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        ttsManager.shutdown()
    }
}

@Composable
fun AufiCloneApp(ttsManager: TtsManager) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var currentScreen by remember { mutableStateOf(Screen.HOME) }
    var browserUrl by remember { mutableStateOf("https://www.google.com") }
    var activeChapter by remember { mutableStateOf<ExtractedChapter?>(null) }

    val isPlaying by ttsManager.isPlaying.collectAsState()
    val currentSentenceIdx by ttsManager.currentIndex.collectAsState()
    val speechRate by ttsManager.speechRate.collectAsState()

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
                    activeChapter = chapter
                    ttsManager.loadChapter(chapter.sentences)
                    ttsManager.play(0)
                    currentScreen = Screen.READER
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
                    title = activeChapter!!.title,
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
                        activeChapter = chapter
                        ttsManager.loadChapter(chapter.sentences)
                        ttsManager.play(0)
                        currentScreen = Screen.READER
                    }
                )

                Screen.READER -> ReaderPlayerScreen(
                    chapter = activeChapter,
                    currentIdx = currentSentenceIdx,
                    isPlaying = isPlaying,
                    speechRate = speechRate,
                    onBack = { currentScreen = Screen.HOME },
                    onSentenceClick = { idx -> ttsManager.play(idx) },
                    onTogglePlay = { if (isPlaying) ttsManager.pause() else ttsManager.play() },
                    onPrev = { ttsManager.skipPrevious() },
                    onNext = { ttsManager.skipNext() },
                    onChangeRate = { newRate -> ttsManager.setRate(newRate) },
                    onNextChapter = { nextUrl -> openInBrowser(nextUrl) }
                )
            }
        }
    }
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
            // Top browser toolbar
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

        // Aufi-style floating orange Headphone button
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

@Composable
fun ReaderPlayerScreen(
    chapter: ExtractedChapter?,
    currentIdx: Int,
    isPlaying: Boolean,
    speechRate: Float,
    onBack: () -> Unit,
    onSentenceClick: (Int) -> Unit,
    onTogglePlay: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onChangeRate: (Float) -> Unit,
    onNextChapter: (String) -> Unit
) {
    if (chapter == null) return
    val listState = rememberLazyListState()

    LaunchedEffect(currentIdx) {
        if (currentIdx in chapter.sentences.indices) {
            listState.animateScrollToItem((currentIdx - 1).coerceAtLeast(0))
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Header
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .background(CardBg)
                .padding(horizontal = 8.dp, vertical = 10.dp)
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
            }
            Text(
                text = chapter.title,
                color = TextPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = {
                val nextRate = when {
                    speechRate < 1.1f -> 1.25f
                    speechRate < 1.4f -> 1.5f
                    speechRate < 1.8f -> 2.0f
                    else -> 1.0f
                }
                onChangeRate(nextRate)
            }) {
                Text("${speechRate}x", color = AufiOrange, fontWeight = FontWeight.Bold)
            }
        }

        // Sentences list with synced highlight
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f)
        ) {
            itemsIndexed(chapter.sentences) { index, sentence ->
                val isActive = index == currentIdx
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isActive) HighlightBg else Color.Transparent)
                        .then(
                            if (isActive) Modifier.border(1.dp, AufiOrange.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                            else Modifier
                        )
                        .clickable { onSentenceClick(index) }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = sentence,
                        color = if (isActive) Color.White else TextPrimary.copy(alpha = 0.85f),
                        fontSize = 17.sp,
                        lineHeight = 26.sp
                    )
                }
            }

            if (chapter.nextUrl != null) {
                item {
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = { onNextChapter(chapter.nextUrl) },
                        colors = ButtonDefaults.buttonColors(containerColor = AufiOrange),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Load Next Chapter")
                    }
                }
            }
        }

        // Bottom Audio Controls
        Row(
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .background(CardBg)
                .padding(vertical = 12.dp)
        ) {
            IconButton(onClick = onPrev) {
                Icon(Icons.Default.SkipPrevious, contentDescription = "Previous", tint = TextPrimary, modifier = Modifier.size(32.dp))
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
            IconButton(onClick = onNext) {
                Icon(Icons.Default.SkipNext, contentDescription = "Next", tint = TextPrimary, modifier = Modifier.size(32.dp))
            }
        }
    }
}

@Composable
fun MiniPlayerBar(
    title: String,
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
        Text(
            text = title,
            color = TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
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
