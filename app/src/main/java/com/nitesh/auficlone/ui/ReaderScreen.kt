package com.nitesh.auficlone.ui

import android.speech.tts.Voice
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nitesh.auficlone.data.ReaderThemeMode
import com.nitesh.auficlone.parser.ExtractedChapter
import com.nitesh.auficlone.translate.NovelTranslator
import com.nitesh.auficlone.tts.TtsManager
import kotlinx.coroutines.launch

private val AufiOrange = Color(0xFFE05A2B)
private val AufiOrangeDeep = Color(0xFFC84116)

private data class ReaderColors(
    val bg: Color,
    val barBg: Color,
    val cardBg: Color,
    val border: Color,
    val textPrimary: Color,
    val textMuted: Color,
    val sentenceBg: Color,
    val wordBg: Color
)

private fun colorsFor(mode: ReaderThemeMode): ReaderColors = when (mode) {
    ReaderThemeMode.OBSIDIAN -> ReaderColors(
        bg = Color(0xFF0B0E14),
        barBg = Color(0xFF11151E),
        cardBg = Color(0xFF161C28),
        border = Color(0xFF263042),
        textPrimary = Color(0xFFF4F6FA),
        textMuted = Color(0xFF8B95A7),
        sentenceBg = Color(0x33E05A2B),
        wordBg = Color(0x88E05A2B)
    )
    ReaderThemeMode.SEPIA -> ReaderColors(
        bg = Color(0xFFFAF5E8),
        barBg = Color(0xFFF3ECDC),
        cardBg = Color(0xFFEFE8D6),
        border = Color(0xFFDCD3BE),
        textPrimary = Color(0xFF1E1B18),
        textMuted = Color(0xFF6D655B),
        sentenceBg = Color(0x38E05A2B),
        wordBg = Color(0x77E05A2B)
    )
    ReaderThemeMode.LIGHT -> ReaderColors(
        bg = Color(0xFFFFFFFF),
        barBg = Color(0xFFF8FAFC),
        cardBg = Color(0xFFF1F5F9),
        border = Color(0xFFE2E8F0),
        textPrimary = Color(0xFF0F172A),
        textMuted = Color(0xFF64748B),
        sentenceBg = Color(0x2EE05A2B),
        wordBg = Color(0x66E05A2B)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AufiReaderScreen(
    bookTitle: String,
    chapters: List<ExtractedChapter>,
    activeChapterIdx: Int,
    displayedSentences: List<String>,
    isTranslating: Boolean,
    isPreloading: Boolean,
    translateLang: String,
    currentSentenceIdx: Int,
    wordRange: IntRange?,
    isPlaying: Boolean,
    speechRate: Float,
    sleepLabel: String?,
    themeMode: ReaderThemeMode,
    fontSizeSp: Float,
    autoAdvance: Boolean,
    autoPlay: Boolean,
    ttsManager: TtsManager,
    onClose: () -> Unit,
    onSentenceTap: (Int) -> Unit,
    onTogglePlay: () -> Unit,
    onPrevSentence: () -> Unit,
    onNextSentence: () -> Unit,
    onSelectChapter: (Int) -> Unit,
    onChangeTranslateLang: (String) -> Unit,
    onChangeRate: (Float) -> Unit,
    onChangeTheme: (ReaderThemeMode) -> Unit,
    onChangeFontSize: (Float) -> Unit,
    onToggleAutoAdvance: (Boolean) -> Unit,
    onToggleAutoPlay: (Boolean) -> Unit,
    onViewWebPage: (String) -> Unit,
    onLoadNextWebChapter: (String) -> Unit,
    onExportEpub: () -> Unit,
    onToggleContinuousExtract: () -> Unit,
    isExportingEpub: Boolean
) {
    val activeChapter = chapters.getOrNull(activeChapterIdx) ?: return
    val colors = colorsFor(themeMode)
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    var autoFollow by remember { mutableStateOf(true) }
    var showPlayerSheet by remember { mutableStateOf(false) }
    var showChapterSheet by remember { mutableStateOf(false) }
    var showSettingsSheet by remember { mutableStateOf(false) }
    var showTranslateSheet by remember { mutableStateOf(false) }
    var showVoiceSheet by remember { mutableStateOf(false) }

    // Detect user manual scroll so we NEVER yank the screen back while browsing!
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress && isPlaying) {
            autoFollow = false
        }
    }

    // Smooth auto-follow ONLY when autoFollow is true
    LaunchedEffect(currentSentenceIdx, activeChapterIdx) {
        if (autoFollow && currentSentenceIdx in displayedSentences.indices) {
            listState.animateScrollToItem((currentSentenceIdx - 1).coerceAtLeast(0))
        }
    }

    // @Voice Aloud Reader style: pressing Play pulls screen straight back to highlighted line!
    fun jumpToHighlighted() {
        autoFollow = true
        scope.launch {
            if (currentSentenceIdx in displayedSentences.indices) {
                listState.animateScrollToItem((currentSentenceIdx - 1).coerceAtLeast(0))
            }
        }
    }

    val progressFraction = if (displayedSentences.isNotEmpty()) {
        ((currentSentenceIdx + 1).toFloat() / displayedSentences.size.toFloat()).coerceIn(0.02f, 1f)
    } else 0.05f

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bg)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Aufi Reader Bar
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.barBg)
                    .padding(horizontal = 8.dp, vertical = 8.dp)
            ) {
                IconButton(onClick = onClose) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = colors.textPrimary)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = activeChapter.title,
                        color = colors.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Ch ${activeChapterIdx + 1}/${chapters.size} • ${bookTitle.take(28)}",
                        color = colors.textMuted,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                // 1-Tap Jump to Source Website / Chapter Page
                val srcUrl = activeChapter.sourceUrl
                if (!srcUrl.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .padding(end = 6.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.cardBg)
                            .border(1.dp, colors.border, RoundedCornerShape(12.dp))
                            .clickable { onViewWebPage(srcUrl) }
                            .padding(horizontal = 9.dp, vertical = 6.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Language,
                                contentDescription = "Open Source Website",
                                tint = AufiOrange,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Web",
                                color = colors.textPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
                // Quick Translate Pill
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (translateLang != "off") AufiOrange.copy(alpha = 0.16f) else colors.cardBg)
                        .border(
                            1.dp,
                            if (translateLang != "off") AufiOrange else colors.border,
                            RoundedCornerShape(12.dp)
                        )
                        .clickable { showTranslateSheet = true }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "A文 ${NovelTranslator.badgeFor(translateLang)}",
                        color = if (translateLang != "off") AufiOrange else colors.textPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                IconButton(onClick = { showSettingsSheet = true }) {
                    Icon(Icons.Default.MoreHoriz, contentDescription = "Settings", tint = colors.textPrimary)
                }
            }

            // Live Preload / Translation Status Banner (Aufi style!)
            if (isTranslating || isPreloading || chapters.size > 1) {
                val pillText = when {
                    isTranslating -> "Translating to ${NovelTranslator.labelFor(translateLang)}..."
                    isPreloading -> "Extracting book live (${chapters.size} chapters ready)..."
                    else -> "✓ ${chapters.size} chapters ready • Line ${currentSentenceIdx + 1}/${displayedSentences.size.coerceAtLeast(1)}"
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.cardBg)
                        .border(1.dp, colors.border, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = pillText,
                        color = if (isTranslating) AufiOrange else colors.textMuted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            // Story Body with Live Word-by-Word Karaoke Highlight
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f)
            ) {
                item(key = "chapter_heading") {
                    Text(
                        text = activeChapter.title,
                        color = colors.textPrimary,
                        fontSize = (fontSizeSp + 5f).sp,
                        fontWeight = FontWeight.ExtraBold,
                        lineHeight = (fontSizeSp + 12f).sp,
                        modifier = Modifier.padding(bottom = 6.dp)
                    )
                }

                itemsIndexed(displayedSentences) { index, sentence ->
                    val isActive = index == currentSentenceIdx
                    val annotated = remember(sentence, isActive, wordRange) {
                        buildAnnotatedString {
                            if (isActive && wordRange != null && wordRange.first >= 0 && wordRange.last < sentence.length) {
                                val s = wordRange.first.coerceIn(0, sentence.length)
                                val e = (wordRange.last + 1).coerceIn(s, sentence.length)
                                append(sentence.substring(0, s))
                                withStyle(SpanStyle(background = colors.wordBg, fontWeight = FontWeight.Bold)) {
                                    append(sentence.substring(s, e))
                                }
                                append(sentence.substring(e))
                            } else {
                                append(sentence)
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isActive) colors.sentenceBg else Color.Transparent)
                            .clickable {
                                autoFollow = true
                                onSentenceTap(index)
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = annotated,
                            color = colors.textPrimary,
                            fontSize = fontSizeSp.sp,
                            lineHeight = (fontSizeSp * 1.55f).sp
                        )
                    }
                }

                // Bottom Next Chapter CTA
                item(key = "next_ch_btn") {
                    val hasNextLoaded = activeChapterIdx + 1 < chapters.size
                    val nextUrl = activeChapter.nextUrl
                    if (hasNextLoaded || nextUrl != null) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Button(
                            onClick = {
                                if (hasNextLoaded) onSelectChapter(activeChapterIdx + 1)
                                else if (nextUrl != null) onLoadNextWebChapter(nextUrl)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = AufiOrange),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                        ) {
                            Text(
                                text = if (hasNextLoaded) "Next Chapter (${activeChapterIdx + 2}/${chapters.size})" else "Load Next Chapter",
                                color = Color.White,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            // Always-Visible Aufi Bottom Player Dock (Exact 17507.jpg Layout!)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.barBg)
            ) {
                // Top progress hairline
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.5.dp)
                        .background(colors.border)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(progressFraction)
                            .height(2.5.dp)
                            .background(AufiOrange)
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 8.dp)
                ) {
                    // 1. Expand Aufi Player Sheet (^)
                    IconButton(onClick = { showPlayerSheet = true }) {
                        Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Player Controls", tint = colors.textPrimary, modifier = Modifier.size(28.dp))
                    }
                    // 2. Previous sentence
                    IconButton(onClick = onPrevSentence) {
                        Icon(Icons.Default.SkipPrevious, contentDescription = "Previous", tint = colors.textPrimary, modifier = Modifier.size(28.dp))
                    }
                    // 3. Big Burnt-Orange Play/Pause Circle (@Voice Aloud pull-to-highlight on Play!)
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .clip(CircleShape)
                            .background(AufiOrangeDeep)
                            .clickable {
                                if (!isPlaying) jumpToHighlighted()
                                onTogglePlay()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = "Play/Pause",
                            tint = Color.White,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                    // 4. Next sentence
                    IconButton(onClick = onNextSentence) {
                        Icon(Icons.Default.SkipNext, contentDescription = "Next", tint = colors.textPrimary, modifier = Modifier.size(28.dp))
                    }
                    // 5. Thick 3-Line Menu (Chapter List & Quick Controls)
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .clickable { showChapterSheet = true },
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            repeat(3) {
                                Box(
                                    modifier = Modifier
                                        .width(22.dp)
                                        .height(3.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .background(colors.textPrimary)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Aufi-style Floating "Return to Highlighted Audio" Button (🎧↑) when user scrolls away
        if (!autoFollow && isPlaying) {
            FloatingActionButton(
                onClick = { jumpToHighlighted() },
                containerColor = AufiOrange,
                contentColor = Color.White,
                shape = CircleShape,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 18.dp, bottom = 86.dp)
                    .size(50.dp)
            ) {
                Icon(Icons.Default.Headphones, contentDescription = "Return to Audio")
            }
        }
    }

    // 1. Full Aufi Player Sheet (Speed, Voice, Sleep Timer, Translate, Theme)
    if (showPlayerSheet) {
        ModalBottomSheet(
            onDismissRequest = { showPlayerSheet = false },
            containerColor = colors.barBg
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
            ) {
                Text(
                    text = activeChapter.title,
                    color = colors.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Ch ${activeChapterIdx + 1}/${chapters.size} • Speed ${"%.2f".format(speechRate)}x${sleepLabel?.let { " • Sleep $it" } ?: ""}",
                    color = colors.textMuted,
                    fontSize = 12.5.sp
                )
                Spacer(modifier = Modifier.height(16.dp))

                // Speed Slider
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Speed", color = colors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Spacer(modifier = Modifier.weight(1f))
                    Text("${"%.2f".format(speechRate)}x", color = AufiOrange, fontWeight = FontWeight.Bold)
                }
                Slider(
                    value = speechRate,
                    onValueChange = onChangeRate,
                    valueRange = 0.75f..2.25f,
                    steps = 5,
                    colors = SliderDefaults.colors(thumbColor = AufiOrange, activeTrackColor = AufiOrange)
                )

                val pitch by ttsManager.pitch.collectAsState()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Voice Pitch", color = colors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Spacer(modifier = Modifier.weight(1f))
                    Text("${"%.2f".format(pitch)}x", color = AufiOrange, fontWeight = FontWeight.Bold)
                }
                Slider(
                    value = pitch,
                    onValueChange = { ttsManager.setPitch(it) },
                    valueRange = 0.85f..1.20f,
                    colors = SliderDefaults.colors(thumbColor = AufiOrange, activeTrackColor = AufiOrange)
                )

                Spacer(modifier = Modifier.height(10.dp))

                // Quick Action Row: Voice | Translate | Sleep Timer | Chapters
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    SheetActionChip("🎙 Voice", colors, Modifier.weight(1f)) {
                        showPlayerSheet = false
                        showVoiceSheet = true
                    }
                    SheetActionChip("A文 ${NovelTranslator.badgeFor(translateLang)}", colors, Modifier.weight(1f)) {
                        showPlayerSheet = false
                        showTranslateSheet = true
                    }
                    SheetActionChip("📑 Chapters", colors, Modifier.weight(1f)) {
                        showPlayerSheet = false
                        showChapterSheet = true
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                Text("Sleep Timer", color = colors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    listOf(0 to "Off", 15 to "15m", 30 to "30m", 60 to "60m").forEach { (mins, lbl) ->
                        SheetActionChip(lbl, colors, Modifier.weight(1f)) {
                            ttsManager.setSleepTimerMinutes(mins)
                        }
                    }
                    SheetActionChip("End Ch", colors, Modifier.weight(1.2f)) {
                        ttsManager.setSleepEndOfChapter()
                    }
                }
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    // 2. Aufi Voice Picker Sheet (Male & Female, Offline + Online + ▶ Preview!)
    if (showVoiceSheet) {
        val activeLang = if (translateLang == "off") "en" else translateLang
        val voices = remember(activeLang) { ttsManager.getVoicesForLanguage(activeLang) }
        val activeVoiceName by ttsManager.activeVoiceName.collectAsState()

        ModalBottomSheet(
            onDismissRequest = { showVoiceSheet = false },
            containerColor = colors.barBg
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .padding(horizontal = 16.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 12.dp)) {
                    Text(
                        text = "Voice (${activeLang.uppercase()})",
                        color = colors.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Text("${voices.size} installed", color = colors.textMuted, fontSize = 12.sp)
                }
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 24.dp)
                ) {
                    itemsIndexed(voices.take(30)) { _, voice: Voice ->
                        val isSel = voice.name == activeVoiceName
                        val label = TtsManager.friendlyVoiceLabel(voice)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (isSel) AufiOrange.copy(alpha = 0.16f) else colors.cardBg)
                                .border(1.dp, if (isSel) AufiOrange else colors.border, RoundedCornerShape(14.dp))
                                .clickable {
                                    ttsManager.selectVoice(voice, activeLang)
                                    showVoiceSheet = false
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = label,
                                    color = if (isSel) AufiOrange else colors.textPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp
                                )
                                Text(
                                    text = if (voice.isNetworkConnectionRequired) "HD Cloud Voice • Online" else "Fast Device Voice • Offline",
                                    color = colors.textMuted,
                                    fontSize = 11.5.sp
                                )
                            }
                            IconButton(onClick = { ttsManager.previewVoice(voice, activeLang) }) {
                                Icon(Icons.Default.PlayArrow, contentDescription = "Preview", tint = AufiOrange)
                            }
                        }
                    }
                }
            }
        }
    }

    // 3. Aufi Chapter List Sheet (Exact 17536.jpg Style: Loaded X/Y + Orange Now Playing Row!)
    if (showChapterSheet) {
        ModalBottomSheet(
            onDismissRequest = { showChapterSheet = false },
            containerColor = colors.barBg
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .padding(horizontal = 16.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Chapter List", color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                        Text(
                            text = if (isPreloading) "Extracting live: ${chapters.size} chapters ready…" else "Loaded ${chapters.size} chapter(s)",
                            color = if (isPreloading) AufiOrange else colors.textMuted,
                            fontSize = 12.5.sp
                        )
                    }
                    FilledTonalButton(
                        onClick = onToggleContinuousExtract,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = if (isPreloading) Color(0xFF3B181E) else colors.cardBg,
                            contentColor = if (isPreloading) Color(0xFFFCA5A5) else AufiOrange
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(if (isPreloading) "Pause" else "Load More", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Button(
                    onClick = {
                        showChapterSheet = false
                        onExportEpub()
                    },
                    enabled = !isExportingEpub,
                    colors = ButtonDefaults.buttonColors(containerColor = AufiOrangeDeep),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                        .height(44.dp)
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isExportingEpub) "Building EPUB..." else "Save Book as EPUB (${chapters.size} ch)",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.5.sp
                    )
                }
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 24.dp)
                ) {
                    itemsIndexed(chapters) { idx, ch ->
                        val isCurrent = idx == activeChapterIdx
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (isCurrent) AufiOrange.copy(alpha = 0.16f) else colors.cardBg)
                                .border(1.dp, if (isCurrent) AufiOrange else colors.border, RoundedCornerShape(14.dp))
                                .clickable {
                                    showChapterSheet = false
                                    onSelectChapter(idx)
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp)
                        ) {
                            if (isCurrent) {
                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(CircleShape)
                                        .background(AufiOrange),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.GraphicEq, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${idx + 1} · ${ch.title}",
                                    color = if (isCurrent) AufiOrange else colors.textPrimary,
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (isCurrent) {
                                    Text("Now playing", color = colors.textMuted, fontSize = 11.5.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 4. Translate Language Picker Sheet
    if (showTranslateSheet) {
        ModalBottomSheet(
            onDismissRequest = { showTranslateSheet = false },
            containerColor = colors.barBg
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
            ) {
                Text("Translate Chapter & Audio", color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text("Auto-switches TTS voice to match your language", color = colors.textMuted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 12.dp))
                NovelTranslator.LANGUAGES.forEach { opt ->
                    val isSel = opt.code == translateLang
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (isSel) AufiOrange.copy(alpha = 0.16f) else colors.cardBg)
                            .border(1.dp, if (isSel) AufiOrange else colors.border, RoundedCornerShape(14.dp))
                            .clickable {
                                showTranslateSheet = false
                                onChangeTranslateLang(opt.code)
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp)
                    ) {
                        Text(
                            text = opt.label,
                            color = if (isSel) AufiOrange else colors.textPrimary,
                            fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                            fontSize = 14.5.sp,
                            modifier = Modifier.weight(1f)
                        )
                        if (isSel) {
                            Icon(Icons.Default.Check, contentDescription = null, tint = AufiOrange)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(20.dp))
            }
        }
    }

    // 5. Aufi Reader Settings Sheet (Exact 17534.jpg!)
    if (showSettingsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSettingsSheet = false },
            containerColor = colors.barBg
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 6.dp)
            ) {
                Text(bookTitle, color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(modifier = Modifier.height(14.dp))

                // Toggle Card (Auto-advance + Auto-play)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(colors.cardBg)
                        .border(1.dp, colors.border, RoundedCornerShape(16.dp))
                        .padding(14.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Auto-advance when a chapter ends", color = colors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text("Move to next chapter and keep reading aloud", color = colors.textMuted, fontSize = 12.sp)
                        }
                        Switch(
                            checked = autoAdvance,
                            onCheckedChange = onToggleAutoAdvance,
                            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = AufiOrange)
                        )
                    }
                    HorizontalDivider(color = colors.border, modifier = Modifier.padding(vertical = 10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Auto-play while reading", color = colors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text("Start speaking automatically when changing chapters", color = colors.textMuted, fontSize = 12.sp)
                        }
                        Switch(
                            checked = autoPlay,
                            onCheckedChange = onToggleAutoPlay,
                            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = AufiOrange)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                Text("Reader Theme", color = colors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    ReaderThemeMode.entries.forEach { mode ->
                        val isSel = mode == themeMode
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isSel) AufiOrange.copy(alpha = 0.16f) else colors.cardBg)
                                .border(1.dp, if (isSel) AufiOrange else colors.border, RoundedCornerShape(12.dp))
                                .clickable { onChangeTheme(mode) }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(mode.label, color = if (isSel) AufiOrange else colors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Font Size", color = colors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Spacer(modifier = Modifier.weight(1f))
                    Text("${fontSizeSp.toInt()} sp", color = AufiOrange, fontWeight = FontWeight.Bold)
                }
                Slider(
                    value = fontSizeSp,
                    onValueChange = onChangeFontSize,
                    valueRange = 14f..24f,
                    colors = SliderDefaults.colors(thumbColor = AufiOrange, activeTrackColor = AufiOrange)
                )

                val webUrl = activeChapter.sourceUrl
                if (!webUrl.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = {
                            showSettingsSheet = false
                            onViewWebPage(webUrl)
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Language, contentDescription = null, tint = AufiOrange)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("View Web Page", color = colors.textPrimary)
                    }
                }
                Spacer(modifier = Modifier.height(22.dp))
            }
        }
    }
}

@Composable
private fun SheetActionChip(label: String, colors: ReaderColors, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(colors.cardBg)
            .border(1.dp, colors.border, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = colors.textPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
