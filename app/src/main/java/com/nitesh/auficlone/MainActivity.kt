package com.nitesh.auficlone

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.webkit.JavascriptInterface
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.nitesh.auficlone.data.LibraryEntry
import com.nitesh.auficlone.data.LibraryStore
import com.nitesh.auficlone.data.ReaderThemeMode
import com.nitesh.auficlone.parser.ContentExtractor
import com.nitesh.auficlone.parser.ExtractedChapter
import com.nitesh.auficlone.parser.EpubExporter
import com.nitesh.auficlone.parser.WebLiveReader
import com.nitesh.auficlone.parser.WebViewChapterPreloader
import com.nitesh.auficlone.parser.WtrLabDirectFetcher
import com.nitesh.auficlone.translate.NovelTranslator
import com.nitesh.auficlone.tts.TtsManager
import com.nitesh.auficlone.ui.AufiReaderScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val ObsidianBg = Color(0xFF0B0E14)
private val ObsidianCard = Color(0xFF11151E)
private val ObsidianBorder = Color(0xFF222938)
private val AufiOrange = Color(0xFFE05A2B)
private val AufiOrangeDeep = Color(0xFFC84116)
private val TextPrimary = Color(0xFFF4F6FA)
private val TextMuted = Color(0xFF8B95A7)

enum class AppScreen { HOME, LIBRARY, SETTINGS, BROWSER, READER }

class MainActivity : ComponentActivity() {
    private lateinit var ttsManager: TtsManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }
        ttsManager = TtsManager(this)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = ObsidianBg,
                    surface = ObsidianCard,
                    surfaceContainer = ObsidianCard,
                    primary = AufiOrange,
                    primaryContainer = Color(0xFF2B1811),
                    onPrimaryContainer = Color(0xFFFFB899),
                    outline = Color(0xFF2E384D),
                    outlineVariant = ObsidianBorder,
                    onBackground = TextPrimary,
                    onSurface = TextPrimary,
                    onSurfaceVariant = TextMuted
                )
            ) {
                NovelxplinAufiApp(ttsManager)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        ttsManager.shutdown()
    }
}

@Composable
fun NovelxplinAufiApp(ttsManager: TtsManager) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var currentScreen by remember { mutableStateOf(AppScreen.HOME) }
    var browserUrl by remember { mutableStateOf("https://wtr-lab.com") }
    var returnToReaderFromBrowser by remember { mutableStateOf(false) }

    // Persistent Library & Reader Preferences
    var library by remember { mutableStateOf(LibraryStore.getEntries(context)) }
    var themeMode by remember { mutableStateOf(LibraryStore.getTheme(context)) }
    var fontSizeSp by remember { mutableFloatStateOf(LibraryStore.getFontSize(context)) }
    var autoAdvance by remember { mutableStateOf(LibraryStore.getAutoAdvance(context)) }
    var autoPlay by remember { mutableStateOf(LibraryStore.getAutoPlay(context)) }
    var translateLang by remember { mutableStateOf(LibraryStore.getTranslateLang(context)) }

    // Active Book / Chapters / Translation State
    var activeBookId by remember { mutableStateOf("") }
    var activeBookTitle by remember { mutableStateOf("") }
    var chapters by remember { mutableStateOf<List<ExtractedChapter>>(emptyList()) }
    var activeChapterIdx by remember { mutableIntStateOf(0) }
    var displayedSentences by remember { mutableStateOf<List<String>>(emptyList()) }
    var isTranslating by remember { mutableStateOf(false) }
    var isPreloading by remember { mutableStateOf(false) }
    var isExportingEpub by remember { mutableStateOf(false) }
    var preloadJob by remember { mutableStateOf<Job?>(null) }
    val translatedCache = remember { mutableStateMapOf<Int, List<String>>() }
    // Guards against a slow translation of an old chapter overwriting a newer chapter selection
    val activateGen = remember { intArrayOf(0) }
    val activateJob = remember { arrayOfNulls<Job>(1) }

    val isPlaying by ttsManager.isPlaying.collectAsState()
    val currentSentenceIdx by ttsManager.currentIndex.collectAsState()
    val wordRange by ttsManager.wordRange.collectAsState()
    val speechRate by ttsManager.speechRate.collectAsState()
    val sleepLabel by ttsManager.sleepLabel.collectAsState()

    LaunchedEffect(translateLang) {
        ttsManager.setLanguageForCode(translateLang)
    }

    // Load a chapter into TTS + translate if needed + start playing
    fun activateChapter(
        bookId: String,
        bookTitle: String,
        chapterList: List<ExtractedChapter>,
        chIdx: Int,
        startSentence: Int = 0,
        shouldAutoPlay: Boolean = autoPlay
    ) {
        val ch = chapterList.getOrNull(chIdx) ?: return
        // Translations are cached by chapter index, so they must never leak across books
        if (activeBookId != bookId) translatedCache.clear()
        activeBookId = bookId
        activeBookTitle = bookTitle
        chapters = chapterList
        activeChapterIdx = chIdx

        val gen = ++activateGen[0]
        activateJob[0]?.cancel()
        activateJob[0] = scope.launch {
            val lang = translateLang
            val sentences = if (lang != "off") {
                isTranslating = true
                // Stop reading the previous chapter while the new one is being translated
                ttsManager.pause()
                displayedSentences = ch.sentences
                val tr = try {
                    NovelTranslator.translateSentences(ch.sentences, lang)
                } finally {
                    if (gen == activateGen[0]) isTranslating = false
                }
                if (gen != activateGen[0]) return@launch
                tr
            } else {
                isTranslating = false
                ch.sentences
            }
            if (lang != "off") translatedCache[chIdx] = sentences
            displayedSentences = sentences
            ttsManager.setLanguageForCode(lang)
            ttsManager.loadChapter(ch.title, sentences, startSentence)
            LibraryStore.updateProgress(
                context, bookId, chIdx, chapterList.size,
                startSentence, sentences.size, ch.sourceUrl
            )
            library = LibraryStore.getEntries(context)
            if (shouldAutoPlay) {
                ttsManager.play(startSentence)
            }
            // Background translate next chapter ahead so transitions are instant!
            val nextCh = chapterList.getOrNull(chIdx + 1)
            if (lang != "off" && nextCh != null) {
                launch(Dispatchers.IO) {
                    NovelTranslator.translateSentences(nextCh.sentences, lang)
                }
            }
        }
    }

    // Continuous Endless Full-Book Preloader (NEVER stops at 10 — extracts Ch 2, 3... 11, 12... until full book completes!)
    fun startWebPreload(seedChapters: List<ExtractedChapter>, bookId: String) {
        if (seedChapters.isEmpty()) return
        preloadJob?.cancel()
        preloadJob = scope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) { isPreloading = true }
            val loaded = seedChapters.toMutableList()
            var cursor = loaded.last()
            val visited = HashSet<String>().apply {
                loaded.mapNotNull { it.sourceUrl }.forEach { add(it) }
            }
            var consecutiveFailures = 0

            // If no traditional Next link exists (infinite-scroll site like alicesw.com), auto-scroll in hidden WebView!
            val initialNext = cursor.nextUrl ?: ContentExtractor.inferNextChapterUrl(cursor.sourceUrl)
            if (initialNext.isNullOrBlank() && !cursor.sourceUrl.isNullOrBlank()) {
                val pageUrl = cursor.sourceUrl!!
                WebViewChapterPreloader.fetchInfiniteScrollChapters(
                    context = context,
                    url = pageUrl,
                    alreadyLoadedCount = loaded.size,
                    maxScrollSteps = 12
                ) { updatedAll ->
                    if (activeBookId == bookId && updatedAll.size > chapters.size) {
                        chapters = updatedAll
                        LibraryStore.updateProgress(
                            context, bookId, activeChapterIdx, updatedAll.size,
                            ttsManager.currentIndex.value, displayedSentences.size.coerceAtLeast(1)
                        )
                        library = LibraryStore.getEntries(context)
                        // Pre-translate newly discovered next chapter ahead of listening position!
                        val nextIdx = activeChapterIdx + 1
                        val nextCh = updatedAll.getOrNull(nextIdx)
                        if (translateLang != "off" && nextCh != null && !translatedCache.containsKey(nextIdx)) {
                            scope.launch(Dispatchers.IO) {
                                val tr = NovelTranslator.translateSentences(nextCh.sentences, translateLang)
                                withContext(Dispatchers.Main) { translatedCache[nextIdx] = tr }
                            }
                        }
                    }
                }
                withContext(Dispatchers.Main) { isPreloading = false }
                return@launch
            }

            while (activeBookId == bookId && loaded.size < 2000) {
                val nextUrl = cursor.nextUrl ?: ContentExtractor.inferNextChapterUrl(cursor.sourceUrl) ?: break
                // On WTR-LAB, keep a smart 3-chapter rolling buffer ahead of current chapter so IP rate-limit captcha never triggers!
                if (WtrLabDirectFetcher.isWtrLabChapterUrl(nextUrl)) {
                    while (activeBookId == bookId && loaded.size >= activeChapterIdx + 4) {
                        kotlinx.coroutines.delay(2_500L)
                    }
                    if (activeBookId != bookId) break
                }
                if (visited.contains(nextUrl)) break
                visited.add(nextUrl)

                val candidate = WtrLabDirectFetcher.fetchChapter(nextUrl, loaded.size + 1)
                    ?: ContentExtractor.fetchChapterFromUrl(nextUrl, loaded.size + 1)
                    ?: WebViewChapterPreloader.fetchRenderedChapter(context, nextUrl, loaded.size + 1)

                // Never pollute chapter list with Cloudflare / WTR-LAB IP security check pages!
                if (candidate != null && ContentExtractor.isBlockedOrChallengeText(candidate.sentences)) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            context,
                            "Site security check / login required — tap Web button to verify",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    break
                }

                val fetched = candidate
                if (fetched == null) {
                    consecutiveFailures++
                    if (consecutiveFailures >= 2) break
                    continue
                }
                consecutiveFailures = 0
                loaded.add(fetched)
                cursor = fetched
                val snapshot = loaded.toList()
                val newIdx = snapshot.lastIndex
                withContext(Dispatchers.Main) {
                    if (activeBookId == bookId) {
                        chapters = snapshot
                        LibraryStore.updateProgress(
                            context, bookId, activeChapterIdx, snapshot.size,
                            ttsManager.currentIndex.value, displayedSentences.size.coerceAtLeast(1)
                        )
                        library = LibraryStore.getEntries(context)
                    }
                }
                // Keep next 3 chapters pre-translated ahead of current listening position!
                if (translateLang != "off" && newIdx <= activeChapterIdx + 3) {
                    val tr = NovelTranslator.translateSentences(fetched.sentences, translateLang)
                    withContext(Dispatchers.Main) { translatedCache[newIdx] = tr }
                }
                // Polite anti-Cloudflare pacing: 12s/chapter on WTR-LAB (never rate-limits when logged in!), 1.5s on other sites
                val delayMs = if (WtrLabDirectFetcher.isWtrLabChapterUrl(nextUrl)) 12_000L else 1_500L
                kotlinx.coroutines.delay(delayMs)
            }
            withContext(Dispatchers.Main) { isPreloading = false }
        }
    }

    // Wire TTS progress saving + auto-advance when chapter finishes
    DisposableEffect(activeBookId, chapters, activeChapterIdx, autoAdvance) {
        ttsManager.onProgressSaved = { sIdx, total ->
            if (activeBookId.isNotBlank()) {
                LibraryStore.updateProgress(
                    context, activeBookId, activeChapterIdx, chapters.size.coerceAtLeast(1), sIdx, total
                )
            }
        }
        ttsManager.onChapterComplete = {
            if (autoAdvance) {
                if (activeChapterIdx + 1 < chapters.size) {
                    activateChapter(activeBookId, activeBookTitle, chapters, activeChapterIdx + 1, 0, shouldAutoPlay = true)
                } else {
                    val cur = chapters.getOrNull(activeChapterIdx)
                    val nextUrl = cur?.nextUrl ?: ContentExtractor.inferNextChapterUrl(cur?.sourceUrl)
                    if (!nextUrl.isNullOrBlank()) {
                        scope.launch {
                            Toast.makeText(context, "Loading next chapter...", Toast.LENGTH_SHORT).show()
                            val fetched = withContext(Dispatchers.IO) {
                                WtrLabDirectFetcher.fetchChapter(nextUrl, chapters.size + 1)
                                    ?: ContentExtractor.fetchChapterFromUrl(nextUrl, chapters.size + 1)
                            } ?: WebViewChapterPreloader.fetchRenderedChapter(context, nextUrl, chapters.size + 1)
                            if (fetched != null) {
                                val updated = chapters + fetched
                                chapters = updated
                                activateChapter(activeBookId, activeBookTitle, updated, updated.lastIndex, 0, shouldAutoPlay = true)
                                startWebPreload(updated, activeBookId)
                            } else {
                                Toast.makeText(context, "Could not auto-load next chapter", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }
        }
        onDispose {}
    }

    fun openLocalUri(uri: Uri, fileName: String) {
        scope.launch {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Throwable) {}
            val parsedChapters = withContext(Dispatchers.IO) {
                ContentExtractor.readLocalBookChapters(context, uri, fileName)
            }
            if (parsedChapters.isEmpty()) {
                Toast.makeText(context, "Could not extract readable text from file", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val cleanBookTitle = fileName.substringBeforeLast('.')
            val bookId = LibraryStore.normalizeBookKey(cleanBookTitle)
            // Universal Exact Resume: detect if user already listened to this same file anywhere!
            val prev = LibraryStore.findByNormalizedTitle(context, cleanBookTitle)
            val resumeCh = (prev?.chapterIndex ?: 0).coerceIn(0, parsedChapters.lastIndex)
            val resumeLine = if (prev != null && resumeCh == prev.chapterIndex) prev.sentenceIndex else 0

            library = LibraryStore.upsertEntry(
                context,
                LibraryEntry(
                    id = bookId,
                    title = cleanBookTitle,
                    sourceLabel = if (fileName.endsWith(".epub", true)) "EPUB" else "TXT",
                    sourceUrl = null,
                    localUri = uri.toString(),
                    isLocal = true,
                    chapterIndex = resumeCh,
                    totalChapters = parsedChapters.size,
                    sentenceIndex = resumeLine,
                    totalSentences = parsedChapters[resumeCh].sentences.size
                )
            )
            currentScreen = AppScreen.READER
            activateChapter(bookId, cleanBookTitle, parsedChapters, resumeCh, resumeLine, shouldAutoPlay = autoPlay)
        }
    }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            val fileName = getFileName(context, uri)
            openLocalUri(uri, fileName)
        }
    }

    fun openInBrowser(input: String, fromReader: Boolean = false) {
        val trimmed = input.trim()
        browserUrl = when {
            trimmed.isEmpty() -> "https://wtr-lab.com"
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.contains(".") && !trimmed.contains(" ") -> "https://$trimmed"
            else -> "https://www.google.com/search?q=${Uri.encode(trimmed)}"
        }
        returnToReaderFromBrowser = fromReader
        currentScreen = AppScreen.BROWSER
    }

    fun openLibraryEntry(entry: LibraryEntry) {
        if (entry.isLocal && !entry.localUri.isNullOrBlank()) {
            openLocalUri(Uri.parse(entry.localUri), "${entry.title}.${entry.sourceLabel.lowercase()}")
        } else if (!entry.sourceUrl.isNullOrBlank()) {
            scope.launch {
                Toast.makeText(context, "Loading ${entry.title}...", Toast.LENGTH_SHORT).show()
                val ch = withContext(Dispatchers.IO) {
                    WtrLabDirectFetcher.fetchChapter(entry.sourceUrl, entry.chapterIndex + 1)
                        ?: ContentExtractor.fetchChapterFromUrl(entry.sourceUrl, entry.chapterIndex + 1)
                } ?: WebViewChapterPreloader.fetchRenderedChapter(context, entry.sourceUrl, entry.chapterIndex + 1)
                if (ch != null) {
                    currentScreen = AppScreen.READER
                    activateChapter(entry.id, entry.title, listOf(ch), 0, entry.sentenceIndex, shouldAutoPlay = autoPlay)
                    startWebPreload(listOf(ch), entry.id)
                } else {
                    openInBrowser(entry.sourceUrl)
                }
            }
        }
    }

    // System back from Reader / Library / Settings goes Home instead of closing the whole app
    BackHandler(enabled = currentScreen == AppScreen.READER || currentScreen == AppScreen.LIBRARY || currentScreen == AppScreen.SETTINGS) {
        if (currentScreen == AppScreen.READER) library = LibraryStore.getEntries(context)
        currentScreen = AppScreen.HOME
    }

    val showBottomChrome = currentScreen == AppScreen.HOME || currentScreen == AppScreen.LIBRARY || currentScreen == AppScreen.SETTINGS

    Scaffold(
        containerColor = ObsidianBg,
        bottomBar = {
            if (showBottomChrome) {
                Column {
                    if (chapters.isNotEmpty()) {
                        AufiMiniPlayerBar(
                            title = chapters.getOrNull(activeChapterIdx)?.title ?: activeBookTitle,
                            subtitle = "Line ${currentSentenceIdx + 1}/${displayedSentences.size.coerceAtLeast(1)} • ${"%.1f".format(speechRate)}x",
                            isPlaying = isPlaying,
                            onTogglePlay = { if (isPlaying) ttsManager.pause() else ttsManager.play() },
                            onOpenReader = { currentScreen = AppScreen.READER }
                        )
                    }
                    NavigationBar(
                        containerColor = ObsidianCard,
                        tonalElevation = 0.dp
                    ) {
                        NavigationBarItem(
                            selected = currentScreen == AppScreen.HOME,
                            onClick = { currentScreen = AppScreen.HOME },
                            icon = { Icon(Icons.Default.Home, contentDescription = "Home") },
                            label = { Text("Home") },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = AufiOrange,
                                selectedTextColor = AufiOrange,
                                indicatorColor = Color(0xFF2B1811),
                                unselectedIconColor = TextMuted,
                                unselectedTextColor = TextMuted
                            )
                        )
                        NavigationBarItem(
                            selected = currentScreen == AppScreen.LIBRARY,
                            onClick = {
                                library = LibraryStore.getEntries(context)
                                currentScreen = AppScreen.LIBRARY
                            },
                            icon = { Icon(Icons.AutoMirrored.Filled.LibraryBooks, contentDescription = "Library") },
                            label = { Text("Library") },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = AufiOrange,
                                selectedTextColor = AufiOrange,
                                indicatorColor = Color(0xFF2B1811),
                                unselectedIconColor = TextMuted,
                                unselectedTextColor = TextMuted
                            )
                        )
                        NavigationBarItem(
                            selected = currentScreen == AppScreen.SETTINGS,
                            onClick = { currentScreen = AppScreen.SETTINGS },
                            icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
                            label = { Text("Settings") },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = AufiOrange,
                                selectedTextColor = AufiOrange,
                                indicatorColor = Color(0xFF2B1811),
                                unselectedIconColor = TextMuted,
                                unselectedTextColor = TextMuted
                            )
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (currentScreen) {
                AppScreen.HOME -> AufiHomeScreen(
                    continueItems = library.take(5),
                    translateLang = translateLang,
                    onOpenLink = { openInBrowser(it) },
                    onPickFile = { filePicker.launch(arrayOf("application/epub+zip", "text/plain", "*/*")) },
                    onOpenEntry = { openLibraryEntry(it) },
                    onSeeAllLibrary = { currentScreen = AppScreen.LIBRARY }
                )

                AppScreen.LIBRARY -> AufiLibraryScreen(
                    entries = library,
                    onOpenEntry = { openLibraryEntry(it) },
                    onToggleFav = { id -> library = LibraryStore.toggleFavorite(context, id) },
                    onDelete = { id -> library = LibraryStore.deleteEntry(context, id) },
                    onImportFile = { filePicker.launch(arrayOf("application/epub+zip", "text/plain", "*/*")) }
                )

                AppScreen.SETTINGS -> AufiSettingsScreen(
                    themeMode = themeMode,
                    translateLang = translateLang,
                    autoAdvance = autoAdvance,
                    autoPlay = autoPlay,
                    fontSizeSp = fontSizeSp,
                    onChangeTheme = { themeMode = it; LibraryStore.setTheme(context, it) },
                    onChangeLang = {
                        if (it != translateLang) translatedCache.clear()
                        translateLang = it
                        LibraryStore.setTranslateLang(context, it)
                    },
                    onToggleAutoAdvance = { autoAdvance = it; LibraryStore.setAutoAdvance(context, it) },
                    onToggleAutoPlay = { autoPlay = it; LibraryStore.setAutoPlay(context, it) },
                    onChangeFontSize = { fontSizeSp = it; LibraryStore.setFontSize(context, it) }
                )

                AppScreen.BROWSER -> AufiBrowserScreen(
                    initialUrl = browserUrl,
                    translateLang = translateLang,
                    ttsManager = ttsManager,
                    onChangeLang = { newLang ->
                        if (newLang != translateLang) translatedCache.clear()
                        translateLang = newLang
                        LibraryStore.setTranslateLang(context, newLang)
                    },
                    onClose = {
                        currentScreen = if (returnToReaderFromBrowser && chapters.isNotEmpty()) AppScreen.READER else AppScreen.HOME
                        returnToReaderFromBrowser = false
                    },
                    onExtractChapters = { extractedList ->
                        val firstCh = extractedList.first()
                        val bookId = LibraryStore.normalizeBookKey(firstCh.title)
                        val prev = LibraryStore.findByNormalizedTitle(context, firstCh.title)
                        val resumeCh = (prev?.chapterIndex ?: 0).coerceIn(0, extractedList.lastIndex)
                        val resumeLine = prev?.sentenceIndex ?: 0
                        library = LibraryStore.upsertEntry(
                            context,
                            LibraryEntry(
                                id = bookId,
                                title = firstCh.title,
                                sourceLabel = ContentExtractor.extractHost(firstCh.sourceUrl),
                                sourceUrl = firstCh.sourceUrl,
                                localUri = null,
                                isLocal = false,
                                chapterIndex = resumeCh,
                                totalChapters = extractedList.size,
                                sentenceIndex = resumeLine,
                                totalSentences = extractedList[resumeCh].sentences.size
                            )
                        )
                        currentScreen = AppScreen.READER
                        translatedCache.clear()
                        activateChapter(bookId, firstCh.title, extractedList, resumeCh, resumeLine, shouldAutoPlay = true)
                        if (extractedList.size > 1) {
                            Toast.makeText(context, "Loaded ${extractedList.size} chapters from page!", Toast.LENGTH_SHORT).show()
                        }
                        startWebPreload(extractedList, bookId)
                    }
                )

                AppScreen.READER -> AufiReaderScreen(
                    bookTitle = activeBookTitle,
                    chapters = chapters,
                    activeChapterIdx = activeChapterIdx,
                    displayedSentences = displayedSentences,
                    isTranslating = isTranslating,
                    isPreloading = isPreloading,
                    translateLang = translateLang,
                    currentSentenceIdx = currentSentenceIdx,
                    wordRange = wordRange,
                    isPlaying = isPlaying,
                    speechRate = speechRate,
                    sleepLabel = sleepLabel,
                    themeMode = themeMode,
                    fontSizeSp = fontSizeSp,
                    autoAdvance = autoAdvance,
                    autoPlay = autoPlay,
                    ttsManager = ttsManager,
                    onClose = {
                        library = LibraryStore.getEntries(context)
                        currentScreen = AppScreen.HOME
                    },
                    onSentenceTap = { idx -> ttsManager.play(idx) },
                    onTogglePlay = { if (isPlaying) ttsManager.pause() else ttsManager.play() },
                    onPrevSentence = { ttsManager.skipPrevious() },
                    onNextSentence = { ttsManager.skipNext() },
                    onSelectChapter = { idx ->
                        activateChapter(activeBookId, activeBookTitle, chapters, idx, 0, shouldAutoPlay = autoPlay)
                    },
                    onChangeTranslateLang = { newLang ->
                        if (newLang != translateLang) translatedCache.clear()
                        translateLang = newLang
                        LibraryStore.setTranslateLang(context, newLang)
                        activateChapter(
                            activeBookId, activeBookTitle, chapters, activeChapterIdx,
                            currentSentenceIdx, shouldAutoPlay = isPlaying
                        )
                    },
                    onChangeRate = { ttsManager.setRate(it) },
                    onChangeTheme = { themeMode = it; LibraryStore.setTheme(context, it) },
                    onChangeFontSize = { fontSizeSp = it; LibraryStore.setFontSize(context, it) },
                    onToggleAutoAdvance = { autoAdvance = it; LibraryStore.setAutoAdvance(context, it) },
                    onToggleAutoPlay = { autoPlay = it; LibraryStore.setAutoPlay(context, it) },
                    onViewWebPage = { url -> openInBrowser(url, fromReader = true) },
                    onLoadNextWebChapter = { nextUrl ->
                        scope.launch {
                            Toast.makeText(context, "Loading next chapter...", Toast.LENGTH_SHORT).show()
                            val fetched = withContext(Dispatchers.IO) {
                                WtrLabDirectFetcher.fetchChapter(nextUrl, chapters.size + 1)
                                    ?: ContentExtractor.fetchChapterFromUrl(nextUrl, chapters.size + 1)
                            } ?: WebViewChapterPreloader.fetchRenderedChapter(context, nextUrl, chapters.size + 1)
                            if (fetched != null) {
                                val updated = chapters + fetched
                                chapters = updated
                                activateChapter(activeBookId, activeBookTitle, updated, updated.lastIndex, 0, shouldAutoPlay = true)
                                startWebPreload(updated, activeBookId)
                            } else {
                                openInBrowser(nextUrl)
                            }
                        }
                    },
                    onExportEpub = {
                        if (!isExportingEpub && chapters.isNotEmpty()) {
                            scope.launch {
                                isExportingEpub = true
                                Toast.makeText(context, "Building EPUB (${chapters.size} chapters)...", Toast.LENGTH_SHORT).show()
                                val res = EpubExporter.exportChaptersToEpub(
                                    context = context,
                                    bookTitle = activeBookTitle.ifBlank { "ANE_Book" },
                                    chapters = chapters,
                                    translatedMap = if (translateLang == "off") emptyMap() else translatedCache.toMap(),
                                    langCode = translateLang
                                )
                                isExportingEpub = false
                                if (res.ok) {
                                    Toast.makeText(context, "Saved EPUB: ${res.locationLabel}", Toast.LENGTH_LONG).show()
                                } else {
                                    Toast.makeText(context, "EPUB error: ${res.error}", Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    },
                    onToggleContinuousExtract = {
                        if (isPreloading) {
                            preloadJob?.cancel()
                            isPreloading = false
                            Toast.makeText(context, "Paused background extraction", Toast.LENGTH_SHORT).show()
                        } else if (chapters.isNotEmpty()) {
                            val last = chapters.last()
                            val next = last.nextUrl ?: ContentExtractor.inferNextChapterUrl(last.sourceUrl)
                            if (next.isNullOrBlank() && last.sourceUrl.isNullOrBlank()) {
                                Toast.makeText(context, "No web source URL found for this chapter", Toast.LENGTH_SHORT).show()
                            } else {
                                val msg = if (next.isNullOrBlank()) "Auto-scrolling page to extract more chapters..." else "Loading next chapters in background..."
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                startWebPreload(chapters, activeBookId)
                            }
                        }
                    },
                    isExportingEpub = isExportingEpub
                )
            }
        }
    }
}

@Composable
fun AufiHomeScreen(
    continueItems: List<LibraryEntry>,
    translateLang: String,
    onOpenLink: (String) -> Unit,
    onPickFile: () -> Unit,
    onOpenEntry: (LibraryEntry) -> Unit,
    onSeeAllLibrary: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current

    LazyColumn(
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item {
            Text(
                text = buildAnnotatedString {
                    append("What to listen to ")
                    withStyle(SpanStyle(color = AufiOrange)) { append("today?") }
                },
                fontSize = 27.sp,
                fontWeight = FontWeight.ExtraBold,
                color = TextPrimary
            )
        }

        // Aufi-style Paste Link / Search Hero Card
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(ObsidianCard)
                    .border(1.dp, ObsidianBorder, RoundedCornerShape(20.dp))
                    .padding(16.dp)
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Paste a chapter link or search", color = TextMuted) },
                    leadingIcon = { Icon(Icons.Default.Link, contentDescription = null, tint = TextMuted) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { onOpenLink(query) }),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = {
                        if (query.isBlank()) {
                            val clip = clipboard.getText()?.text?.trim().orEmpty()
                            if (clip.startsWith("http")) onOpenLink(clip)
                            else onOpenLink("https://wtr-lab.com")
                        } else {
                            onOpenLink(query)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AufiOrangeDeep),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Icon(
                        imageVector = if (query.isBlank()) Icons.Default.ContentPaste else Icons.Default.Headphones,
                        contentDescription = null,
                        tint = Color.White
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (query.isBlank()) "Paste link / Open WTR-LAB" else "Listen now",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPickFile() }
                        .padding(vertical = 6.dp)
                ) {
                    Text("or ", color = TextMuted, fontSize = 13.5.sp)
                    Text(
                        text = "open an EPUB, TXT file",
                        color = AufiOrange,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.5.sp
                    )
                }
            }
        }

        // "You read often" Quick Site Chips (Aufi 17523.mp4 style!)
        item {
            Column {
                Text("You read often", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    listOf(
                        "wtr-lab.com" to "https://wtr-lab.com",
                        "novelfire.net" to "https://novelfire.net",
                        "novelbin.com" to "https://novelbin.com",
                        "royalroad.com" to "https://www.royalroad.com",
                        "google.com" to "https://www.google.com"
                    ).forEach { (label, url) ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(24.dp))
                                .background(ObsidianCard)
                                .border(1.dp, ObsidianBorder, RoundedCornerShape(24.dp))
                                .clickable { onOpenLink(url) }
                                .padding(horizontal = 14.dp, vertical = 9.dp)
                        ) {
                            Icon(Icons.Default.Public, contentDescription = null, tint = AufiOrange, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(label, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }

        // Continue Listening Section
        if (continueItems.isNotEmpty()) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("Continue listening", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp, modifier = Modifier.weight(1f))
                    Text(
                        text = "See all",
                        color = AufiOrange,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        modifier = Modifier.clickable { onSeeAllLibrary() }
                    )
                }
            }
            items(continueItems, key = { it.id }) { entry ->
                LibraryItemCard(
                    entry = entry,
                    onClick = { onOpenEntry(entry) },
                    onToggleFav = null,
                    onDelete = null
                )
            }
        }

        // Active Translate Badge Info
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(ObsidianCard)
                    .border(1.dp, ObsidianBorder, RoundedCornerShape(14.dp))
                    .padding(14.dp)
            ) {
                Icon(Icons.Default.Translate, contentDescription = null, tint = AufiOrange)
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text("Auto-Translate Engine", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text(
                        text = "Active: ${NovelTranslator.labelFor(translateLang)} • Switch anytime inside Reader or Settings",
                        color = TextMuted,
                        fontSize = 12.sp
                    )
                }
            }
        }
    }
}

@Composable
fun AufiLibraryScreen(
    entries: List<LibraryEntry>,
    onOpenEntry: (LibraryEntry) -> Unit,
    onToggleFav: (String) -> Unit,
    onDelete: (String) -> Unit,
    onImportFile: () -> Unit
) {
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("All") }

    val filtered = remember(entries, search, filter) {
        entries.filter { e ->
            val matchText = search.isBlank() || e.title.contains(search, ignoreCase = true) || e.sourceLabel.contains(search, ignoreCase = true)
            val matchFilter = when (filter) {
                "Favorites" -> e.isFavorite
                "Local" -> e.isLocal
                "Web" -> !e.isLocal
                else -> true
            }
            matchText && matchFilter
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Library", color = TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f))
            FilledTonalButton(
                onClick = onImportFile,
                colors = ButtonDefaults.filledTonalButtonColors(containerColor = AufiOrangeDeep, contentColor = Color.White),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Import", fontWeight = FontWeight.Bold)
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            placeholder = { Text("Search your books & web novels...", color = TextMuted) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = TextMuted) },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("All", "Favorites", "Local", "Web").forEach { tab ->
                val sel = filter == tab
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(if (sel) AufiOrange else ObsidianCard)
                        .border(1.dp, if (sel) AufiOrange else ObsidianBorder, RoundedCornerShape(20.dp))
                        .clickable { filter = tab }
                        .padding(horizontal = 14.dp, vertical = 7.dp)
                ) {
                    Text(tab, color = if (sel) Color.White else TextMuted, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        if (filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No books yet — open a link or import an EPUB/TXT!", color = TextMuted, fontSize = 14.sp)
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                items(filtered, key = { it.id }) { entry ->
                    LibraryItemCard(
                        entry = entry,
                        onClick = { onOpenEntry(entry) },
                        onToggleFav = { onToggleFav(entry.id) },
                        onDelete = { onDelete(entry.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun LibraryItemCard(
    entry: LibraryEntry,
    onClick: () -> Unit,
    onToggleFav: (() -> Unit)?,
    onDelete: (() -> Unit)?
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(ObsidianCard)
            .border(1.dp, ObsidianBorder, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(50.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF1A2233))
                .border(1.dp, ObsidianBorder, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = entry.title.firstOrNull()?.uppercase() ?: "N",
                color = AufiOrange,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 20.sp
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.title,
                color = TextPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 14.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${entry.sourceLabel} • Ch ${entry.chapterIndex + 1}/${entry.totalChapters} • ${entry.progressPercent}%",
                color = TextMuted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color(0xFF212735))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth((entry.progressPercent / 100f).coerceIn(0.04f, 1f))
                        .height(4.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(AufiOrange)
                )
            }
        }
        if (onToggleFav != null) {
            IconButton(onClick = onToggleFav) {
                Icon(
                    imageVector = if (entry.isFavorite) Icons.Default.Star else Icons.Default.StarBorder,
                    contentDescription = "Favorite",
                    tint = if (entry.isFavorite) AufiOrange else TextMuted
                )
            }
        }
        if (onDelete != null) {
            IconButton(onClick = onDelete) {
                Icon(Icons.Default.DeleteOutline, contentDescription = "Delete", tint = TextMuted)
            }
        }
    }
}

@Composable
fun AufiSettingsScreen(
    themeMode: ReaderThemeMode,
    translateLang: String,
    autoAdvance: Boolean,
    autoPlay: Boolean,
    fontSizeSp: Float,
    onChangeTheme: (ReaderThemeMode) -> Unit,
    onChangeLang: (String) -> Unit,
    onToggleAutoAdvance: (Boolean) -> Unit,
    onToggleAutoPlay: (Boolean) -> Unit,
    onChangeFontSize: (Float) -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item {
            Text("Settings", color = TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
        }
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(ObsidianCard)
                    .border(1.dp, ObsidianBorder, RoundedCornerShape(16.dp))
                    .padding(14.dp)
            ) {
                Text("Default Translation Language", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    NovelTranslator.LANGUAGES.forEach { lang ->
                        val sel = lang.code == translateLang
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (sel) AufiOrange else ObsidianBg)
                                .border(1.dp, if (sel) AufiOrange else ObsidianBorder, RoundedCornerShape(12.dp))
                                .clickable { onChangeLang(lang.code) }
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Text(lang.label, color = if (sel) Color.White else TextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(ObsidianCard)
                    .border(1.dp, ObsidianBorder, RoundedCornerShape(16.dp))
                    .padding(14.dp)
            ) {
                Text("Reader Theme", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Spacer(modifier = Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    ReaderThemeMode.entries.forEach { m ->
                        val sel = m == themeMode
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (sel) AufiOrange else ObsidianBg)
                                .border(1.dp, if (sel) AufiOrange else ObsidianBorder, RoundedCornerShape(12.dp))
                                .clickable { onChangeTheme(m) }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(m.label, color = if (sel) Color.White else TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(ObsidianCard)
                    .border(1.dp, ObsidianBorder, RoundedCornerShape(16.dp))
                    .padding(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Auto-advance chapters", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp)
                        Text("Automatically play next preloaded chapter", color = TextMuted, fontSize = 12.sp)
                    }
                    Switch(checked = autoAdvance, onCheckedChange = onToggleAutoAdvance)
                }
                HorizontalDivider(color = ObsidianBorder, modifier = Modifier.padding(vertical = 10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Auto-play on open", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp)
                        Text("Start speaking automatically when opening a chapter", color = TextMuted, fontSize = 12.sp)
                    }
                    Switch(checked = autoPlay, onCheckedChange = onToggleAutoPlay)
                }
                HorizontalDivider(color = ObsidianBorder, modifier = Modifier.padding(vertical = 10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Reader Font Size", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp)
                    Spacer(modifier = Modifier.weight(1f))
                    Text("${fontSizeSp.toInt()} sp", color = AufiOrange, fontWeight = FontWeight.Bold)
                }
                Slider(value = fontSizeSp, onValueChange = onChangeFontSize, valueRange = 14f..24f)
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun AufiBrowserScreen(
    initialUrl: String,
    translateLang: String,
    ttsManager: TtsManager,
    onChangeLang: (String) -> Unit,
    onClose: () -> Unit,
    onExtractChapters: (List<ExtractedChapter>) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var currentUrl by remember { mutableStateOf(initialUrl) }
    var progress by remember { mutableIntStateOf(0) }

    // Live On-Website Reader state
    var liveActive by remember { mutableStateOf(false) }
    var liveTitle by remember { mutableStateOf("") }
    var liveOriginals by remember { mutableStateOf<List<String>>(emptyList()) }
    var liveNextUrl by remember { mutableStateOf<String?>(null) }
    var isLiveTranslating by remember { mutableStateOf(false) }
    var showLangDialog by remember { mutableStateOf(false) }
    var autoContinueOnPageFinish by remember { mutableStateOf(false) }
    val liveGen = remember { intArrayOf(0) }

    val isPlaying by ttsManager.isPlaying.collectAsState()
    val currentIdx by ttsManager.currentIndex.collectAsState()
    val speechRate by ttsManager.speechRate.collectAsState()

    fun startLiveOnCurrentPage(startAt: Int = 0, allowGoogleRetry: Boolean = true) {
        val wv = webViewRef ?: return
        val gen = ++liveGen[0]
        val lang = translateLang

        wv.evaluateJavascript(WebLiveReader.TAG_AND_EXTRACT_JS) { raw ->
            val page = WebLiveReader.parseTagResult(raw)
            if (page == null || page.paragraphs.isEmpty()) {
                Toast.makeText(context, "Open a chapter page first to listen", Toast.LENGTH_SHORT).show()
                return@evaluateJavascript
            }
            liveActive = true
            liveTitle = page.title
            liveOriginals = page.paragraphs
            liveNextUrl = page.nextUrl ?: ContentExtractor.inferNextChapterUrl(wv.url ?: currentUrl)

            // If user wants translation & Chrome-style Google Page Translator hasn't translated DOM yet, inject it first!
            if (lang != "off" && !page.translatedByGooglePage && allowGoogleRetry) {
                isLiveTranslating = true
                ttsManager.pause()
                wv.evaluateJavascript(WebLiveReader.injectGooglePageTranslateJs(lang), null)
                scope.launch {
                    kotlinx.coroutines.delay(2_200L)
                    if (gen != liveGen[0]) return@launch
                    startLiveOnCurrentPage(startAt = startAt, allowGoogleRetry = false)
                }
                return@evaluateJavascript
            }

            scope.launch {
                val spokenLines = if (lang != "off" && page.translatedByGooglePage) {
                    // Already translated cleanly by Google Page Translator right inside the webpage — instant TTS!
                    isLiveTranslating = false
                    page.paragraphs
                } else if (lang != "off") {
                    // Fallback ONLY if a strict CSP website blocked Google's element.js
                    isLiveTranslating = true
                    ttsManager.pause()
                    val tr = try {
                        NovelTranslator.translateSentences(page.paragraphs, lang)
                    } finally {
                        if (gen == liveGen[0]) isLiveTranslating = false
                    }
                    if (gen != liveGen[0]) return@launch
                    wv.evaluateJavascript(WebLiveReader.applyTranslationsJs(tr), null)
                    tr
                } else {
                    isLiveTranslating = false
                    page.paragraphs
                }
                val safeStart = startAt.coerceIn(0, spokenLines.lastIndex.coerceAtLeast(0))
                ttsManager.setLanguageForCode(lang)
                ttsManager.loadChapter(page.title, spokenLines, safeStart)
                ttsManager.play(safeStart)
                wv.evaluateJavascript(WebLiveReader.highlightJs(safeStart), null)
            }
        }
    }

    // Highlight & smoothly auto-scroll the live webpage as TTS moves through paragraphs!
    LaunchedEffect(liveActive, currentIdx, isPlaying) {
        if (liveActive) {
            webViewRef?.evaluateJavascript(WebLiveReader.highlightJs(currentIdx), null)
        }
    }

    // Re-translate live webpage immediately when user switches language in browser!
    LaunchedEffect(translateLang) {
        val wv = webViewRef
        if (wv != null) {
            if (translateLang != "off") {
                wv.evaluateJavascript(WebLiveReader.injectGooglePageTranslateJs(translateLang), null)
            } else {
                wv.evaluateJavascript(WebLiveReader.CLEAR_GOOGLE_TRANSLATE_JS, null)
                wv.reload()
            }
        }
        if (liveActive && liveOriginals.isNotEmpty()) {
            val resumeIdx = currentIdx
            startLiveOnCurrentPage(startAt = resumeIdx)
        }
    }

    // Auto-advance when current webpage finishes reading: click Next link OR auto-scroll infinite-scroll sites!
    DisposableEffect(liveActive, liveNextUrl, liveOriginals.size) {
        if (liveActive) {
            ttsManager.onChapterComplete = {
                val wv = webViewRef
                val next = liveNextUrl
                if (wv != null && !next.isNullOrBlank()) {
                    Toast.makeText(context, "Loading next chapter on website...", Toast.LENGTH_SHORT).show()
                    autoContinueOnPageFinish = true
                    wv.loadUrl(next)
                } else if (wv != null) {
                    // Infinite-scroll site (e.g. alicesw.com): scroll to bottom & continue seamlessly!
                    val prevCount = liveOriginals.size
                    wv.evaluateJavascript(WebLiveReader.SCROLL_BOTTOM_JS, null)
                    scope.launch {
                        kotlinx.coroutines.delay(2_400L)
                        wv.evaluateJavascript(WebLiveReader.TAG_AND_EXTRACT_JS) { raw ->
                            val updated = WebLiveReader.parseTagResult(raw)
                            if (updated != null && updated.paragraphs.size > prevCount) {
                                startLiveOnCurrentPage(startAt = prevCount)
                            }
                        }
                    }
                }
            }
        }
        onDispose {
            if (liveActive) {
                ttsManager.onChapterComplete = null
            }
        }
    }

    BackHandler {
        if (webViewRef?.canGoBack() == true) webViewRef?.goBack()
        else onClose()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(ObsidianCard)
                    .padding(horizontal = 6.dp, vertical = 6.dp)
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
                    fontSize = 12.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 6.dp)
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (translateLang != "off") AufiOrange.copy(alpha = 0.22f) else ObsidianBg)
                        .border(1.dp, if (translateLang != "off") AufiOrange else ObsidianBorder, RoundedCornerShape(8.dp))
                        .clickable { showLangDialog = true }
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = "A文 ${NovelTranslator.badgeFor(translateLang)}",
                        color = if (translateLang != "off") AufiOrange else TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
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

            if (isLiveTranslating) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(AufiOrange.copy(alpha = 0.16f))
                        .padding(vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Translating live page to ${NovelTranslator.labelFor(translateLang)}...",
                        color = AufiOrange,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        addJavascriptInterface(object {
                            @JavascriptInterface
                            fun onParagraphTap(idx: Int) {
                                post {
                                    if (liveActive) {
                                        ttsManager.play(idx)
                                    }
                                }
                            }
                        }, "AneBridge")
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                if (url != null) currentUrl = url
                                if (translateLang != "off") {
                                    view?.evaluateJavascript(WebLiveReader.injectGooglePageTranslateJs(translateLang), null)
                                }
                                if (autoContinueOnPageFinish) {
                                    autoContinueOnPageFinish = false
                                    postDelayed({ startLiveOnCurrentPage(startAt = 0) }, 1_800L)
                                }
                            }

                            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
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
                onRelease = { it.stopLoading(); it.destroy() },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            )

            // Sleek On-Website Floating Audio Dock (Play, Translate, Speed, Prev/Next right on the website!)
            Surface(
                color = ObsidianCard,
                tonalElevation = 6.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, ObsidianBorder)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    // Speed Cycle Chip
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(ObsidianBg)
                            .border(1.dp, ObsidianBorder, RoundedCornerShape(10.dp))
                            .clickable {
                                val speeds = listOf(0.8f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
                                val next = speeds.firstOrNull { it > speechRate + 0.05f } ?: speeds.first()
                                ttsManager.setRate(next)
                                LibraryStore.setSpeechRate(context, next)
                            }
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                    ) {
                        Text(
                            text = "${String.format(java.util.Locale.US, "%.2g", speechRate)}x",
                            color = TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    IconButton(onClick = { if (liveActive) ttsManager.skipPrevious() }) {
                        Icon(Icons.Default.SkipPrevious, contentDescription = "Previous", tint = TextPrimary)
                    }

                    // Main Play / Pause right on the website!
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(AufiOrangeDeep)
                            .clickable {
                                if (!liveActive) {
                                    startLiveOnCurrentPage(startAt = 0)
                                } else if (isPlaying) {
                                    ttsManager.pause()
                                } else {
                                    ttsManager.play(currentIdx)
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (liveActive && isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = "Play on Website",
                            tint = Color.White,
                            modifier = Modifier.size(28.dp)
                        )
                    }

                    IconButton(onClick = { if (liveActive) ttsManager.skipNext() }) {
                        Icon(Icons.Default.SkipNext, contentDescription = "Next", tint = TextPrimary)
                    }

                    // Optional: Open in Clean Reader / EPUB Export Mode
                    IconButton(onClick = {
                        ttsManager.pause()
                        liveActive = false
                        webViewRef?.evaluateJavascript(ContentExtractor.EXTRACT_SCRIPT) { result ->
                            val liveUrl = webViewRef?.url ?: currentUrl
                            val extracted = ContentExtractor.parseJsResults(result, liveUrl)
                            if (extracted.isNotEmpty()) {
                                onExtractChapters(extracted)
                            } else {
                                Toast.makeText(context, "Open a chapter page first", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.LibraryBooks,
                            contentDescription = "Clean Reader Mode",
                            tint = TextMuted
                        )
                    }
                }
            }
        }
    }

    if (showLangDialog) {
        AlertDialog(
            onDismissRequest = { showLangDialog = false },
            containerColor = ObsidianCard,
            title = { Text("Translate Website Live", color = TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    NovelTranslator.LANGUAGES.forEach { opt ->
                        val selected = opt.code == translateLang
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) AufiOrange.copy(alpha = 0.2f) else ObsidianBg)
                                .clickable {
                                    showLangDialog = false
                                    onChangeLang(opt.code)
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = opt.label,
                                color = if (selected) AufiOrange else TextPrimary,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                fontSize = 14.sp,
                                modifier = Modifier.weight(1f)
                            )
                            if (selected) {
                                Icon(Icons.Default.Check, contentDescription = null, tint = AufiOrange, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLangDialog = false }) {
                    Text("Close", color = AufiOrange)
                }
            }
        )
    }
}

@Composable
fun AufiMiniPlayerBar(
    title: String,
    subtitle: String,
    isPlaying: Boolean,
    onTogglePlay: () -> Unit,
    onOpenReader: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF161C28))
            .border(1.dp, ObsidianBorder, RoundedCornerShape(16.dp))
            .clickable(onClick = onOpenReader)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(AufiOrange.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.Headphones, contentDescription = null, tint = AufiOrange, modifier = Modifier.size(20.dp))
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = TextMuted, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(AufiOrangeDeep)
                .clickable(onClick = onTogglePlay),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = "Play/Pause",
                tint = Color.White,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

private fun getFileName(context: android.content.Context, uri: Uri): String {
    var name = "Local Book.txt"
    context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (idx >= 0 && cursor.moveToFirst()) {
            name = cursor.getString(idx) ?: name
        }
    }
    return name
}
