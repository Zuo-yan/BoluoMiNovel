package com.novelai.assistant.ui.reader

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.novelai.assistant.data.db.BookSourceType
import com.novelai.assistant.data.db.ChapterEntity
import com.novelai.assistant.data.prefs.ReadingAnchor
import com.novelai.assistant.data.prefs.AppThemeMode
import com.novelai.assistant.data.prefs.PageMode
import com.novelai.assistant.data.prefs.ReaderBgTheme
import com.novelai.assistant.data.prefs.SortDirection
import com.novelai.assistant.data.sf.SfAccount
import com.novelai.assistant.data.sf.SfFailureKind
import com.novelai.assistant.data.sf.SfOfficialAppLauncher
import com.novelai.assistant.data.sf.SfWealth
import com.novelai.assistant.ui.components.AdaptiveSupportingPane
import com.novelai.assistant.ui.components.GlassCapsuleButton
import com.novelai.assistant.ui.components.LocalAdaptiveMetrics
import com.novelai.assistant.ui.components.LocalGlassHazeState
import com.novelai.assistant.ui.components.LocalInsideGlassOverlay
import com.novelai.assistant.ui.components.NovelMotion
import com.novelai.assistant.ui.components.glassSource
import com.novelai.assistant.ui.components.rememberGlassState
import com.novelai.assistant.ui.discover.SfBookToolsDialog
import com.novelai.assistant.ui.discover.SfLoginDialog
import com.novelai.assistant.ui.theme.NovelAITheme
import com.novelai.assistant.ui.theme.NovelColors
import com.novelai.assistant.ui.theme.ReaderPalettes

@Composable
fun ReaderScreen(
    bookId: String,
    onBack: () -> Unit,
    onGenerate: (bookId: String, chapterId: String, mode: String) -> Unit,
    onOpenTree: (String) -> Unit,
    onAsk: (bookId: String, quote: String, action: String) -> Unit,
    onOpenDetail: ((String) -> Unit)? = null,
    viewModel: ReaderViewModel = hiltViewModel()
) {
    val book by viewModel.book.collectAsStateWithLifecycle()
    val chapters by viewModel.chapters.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val chapterIndex by viewModel.chapterIndex.collectAsStateWithLifecycle()
    val currentChapter by viewModel.currentChapter.collectAsStateWithLifecycle()
    val chapterError by viewModel.chapterError.collectAsStateWithLifecycle()
    val chapterFailureKind by viewModel.chapterFailureKind.collectAsStateWithLifecycle()
    val sfAccount by viewModel.sfAccount.collectAsStateWithLifecycle()
    val sfWealth by viewModel.sfWealth.collectAsStateWithLifecycle()
    val sfSafety by viewModel.sfSafety.collectAsStateWithLifecycle()
    val sfLoggedIn by viewModel.sfLoggedIn.collectAsStateWithLifecycle()
    val sfLoginPending by viewModel.sfLoginPending.collectAsStateWithLifecycle()
    val exportMessage by viewModel.exportMessage.collectAsStateWithLifecycle()
    var sfToolsOpen by remember { mutableStateOf(false) }
    val chromeVisible by viewModel.chromeVisible.collectAsStateWithLifecycle()
    val tocOpen by viewModel.tocOpen.collectAsStateWithLifecycle()
    val settingsOpen by viewModel.settingsOpen.collectAsStateWithLifecycle()
    val tocFilter by viewModel.tocFilter.collectAsStateWithLifecycle()
    val tocDirection by viewModel.tocDirection.collectAsStateWithLifecycle()
    val tocDrawerTab by viewModel.tocDrawerTab.collectAsStateWithLifecycle()
    val tocItems by viewModel.tocItems.collectAsStateWithLifecycle()
    val bookmarks by viewModel.bookmarks.collectAsStateWithLifecycle()
    val bookmarkJumpSeq by viewModel.bookmarkJumpSeq.collectAsStateWithLifecycle()
    val quotedText by viewModel.quotedText.collectAsStateWithLifecycle()
    val paragraphCommentsQuote by viewModel.paragraphCommentsQuote.collectAsStateWithLifecycle()
    val paragraphCommentsRow by viewModel.paragraphCommentsRow.collectAsStateWithLifecycle()
    val paragraphComments by viewModel.paragraphComments.collectAsStateWithLifecycle()
    val paragraphCommentsLoading by viewModel.paragraphCommentsLoading.collectAsStateWithLifecycle()
    val paragraphCommentsLoadingMore by viewModel.paragraphCommentsLoadingMore.collectAsStateWithLifecycle()
    val paragraphCommentsError by viewModel.paragraphCommentsError.collectAsStateWithLifecycle()
    val paragraphCommentsSort by viewModel.paragraphCommentsSort.collectAsStateWithLifecycle()
    val paragraphCommentsOpen by viewModel.paragraphCommentsOpen.collectAsStateWithLifecycle()
    val paragraphCommentCounts by viewModel.paragraphCommentCounts.collectAsStateWithLifecycle()
    val replyThreads by viewModel.replyThreads.collectAsStateWithLifecycle()
    val expandedParagraphReplies by viewModel.expandedParagraphReplies.collectAsStateWithLifecycle()
    val paragraphCommentDraft by viewModel.paragraphCommentDraft.collectAsStateWithLifecycle()
    val postingParagraphComment by viewModel.postingParagraphComment.collectAsStateWithLifecycle()
    val paragraphReplyDrafts by viewModel.paragraphReplyDrafts.collectAsStateWithLifecycle()
    val postingParagraphReplyIds by viewModel.postingParagraphReplyIds.collectAsStateWithLifecycle()
    val likingParagraphCommentIds by viewModel.likingParagraphCommentIds.collectAsStateWithLifecycle()
    val likedParagraphCommentIds by viewModel.likedParagraphCommentIds.collectAsStateWithLifecycle()
    val tsukkomiCooldownSeconds by viewModel.tsukkomiCooldownSeconds.collectAsStateWithLifecycle()
    val tsukkomiInteractionError by viewModel.tsukkomiInteractionError.collectAsStateWithLifecycle()
    val tsukkomiInteractionNotice by viewModel.tsukkomiInteractionNotice.collectAsStateWithLifecycle()
    val tsukkomiRequiresLogin by viewModel.tsukkomiRequiresLogin.collectAsStateWithLifecycle()
    val tsukkomiAiSuggestions by viewModel.tsukkomiAiSuggestions.collectAsStateWithLifecycle()
    val tsukkomiAiGenerating by viewModel.tsukkomiAiGenerating.collectAsStateWithLifecycle()
    val tsukkomiAiError by viewModel.tsukkomiAiError.collectAsStateWithLifecycle()
    val tsukkomiAiTargetCommentId by viewModel.tsukkomiAiTargetCommentId.collectAsStateWithLifecycle()
    val ttsSpeaking by viewModel.ttsSpeaking.collectAsStateWithLifecycle()
    val ttsPaused by viewModel.ttsPaused.collectAsStateWithLifecycle()
    val ttsReady by viewModel.ttsReady.collectAsStateWithLifecycle()
    val ttsPosition by viewModel.ttsPosition.collectAsStateWithLifecycle()
    val ttsSpeed by viewModel.ttsSpeed.collectAsStateWithLifecycle()
    val ttsTimerMode by viewModel.ttsTimerMode.collectAsStateWithLifecycle()
    val ttsTimerRemainingSeconds by viewModel.ttsTimerRemainingSeconds.collectAsStateWithLifecycle()
    val isCurrentBookSpeaking by viewModel.isCurrentBookSpeaking.collectAsStateWithLifecycle()
    val activeSpeaking = isCurrentBookSpeaking && ttsSpeaking
    val activePaused = isCurrentBookSpeaking && ttsPaused
    val activePosition = if (isCurrentBookSpeaking) ttsPosition else -1
    var timerSheetOpen by remember { mutableStateOf(false) }

    val isThemeDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val effectiveBgTheme = when (settings.appThemeMode) {
        AppThemeMode.FOLLOW_SYSTEM -> if (isThemeDark) ReaderBgTheme.DARK else ReaderBgTheme.WHITE
        AppThemeMode.DARK -> ReaderBgTheme.DARK
        AppThemeMode.LIGHT -> ReaderBgTheme.WHITE
    }
    val palette = ReaderPalettes.of(effectiveBgTheme.name)
    val bgColor by animateColorAsState(
        targetValue = Color(palette.background),
        animationSpec = NovelMotion.spatialSpring(),
        label = "readerBgColor"
    )

    val isEffectiveDark = effectiveBgTheme == ReaderBgTheme.DARK
    val isDarkReader = isEffectiveDark

    // 控制栏文本与图标色：依据控制栏底层真实明度自适应（深色固定高对比度 #F2F2F7，浅色使用调色板暗墨色）
    val isChromeDark = isDarkReader || Color(palette.chrome).luminance() < 0.5f
    val onChromeColor = if (isChromeDark) NovelColors.GlassOnDarkText else Color(palette.onChrome)
    val secondaryColor = if (isChromeDark) Color(0xFFB0B0BE) else Color(palette.secondaryText)
    val haptics = LocalHapticFeedback.current

    var exportMarkdown by remember { mutableStateOf(true) }
    var selectionMode by remember { mutableStateOf(false) }
    var overflowMenuOpen by remember { mutableStateOf(false) }
    var actionChapter by remember { mutableStateOf<ChapterEntity?>(null) }
    var renameChapterTarget by remember { mutableStateOf<ChapterEntity?>(null) }
    var renameTitleDraft by remember { mutableStateOf("") }
    var confirmDeleteChapter by remember { mutableStateOf<ChapterEntity?>(null) }
    var currentVisibleParaIndex by remember { mutableIntStateOf(0) }
    var currentAnchor by remember(currentChapter?.id, bookmarkJumpSeq) {
        mutableStateOf(
            currentChapter?.id?.let { viewModel.readPosition(it) } ?: ReadingAnchor()
        )
    }
    val isCurrentBookmarked = currentChapter?.id?.let { chId ->
        ReaderBookmarkHelper.findMatchingBookmark(bookmarks, chId, currentAnchor.paragraph) != null
    } == true

    LaunchedEffect(chromeVisible, tocOpen, settingsOpen) {
        if (!chromeVisible || tocOpen || settingsOpen) {
            overflowMenuOpen = false
        }
    }

    // 阅读亮度（1.0 = 跟随系统）
    var brightness by remember { mutableFloatStateOf(1f) }
    val view = LocalView.current
    // 后台支持持续听书，由前台服务与通知栏控制，不随页面销毁强制中断
    DisposableEffect(brightness) {
        val window = (view.context as? Activity)?.window
        val old = window?.attributes?.screenBrightness
        if (window != null) {
            window.attributes = window.attributes.apply {
                screenBrightness = if (brightness >= 0.99f) {
                    WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                } else brightness
            }
        }
        onDispose {
            if (window != null && old != null) {
                window.attributes = window.attributes.apply { screenBrightness = old }
            }
        }
    }

    // 状态栏图标：依据当前书页背景真实亮度自适应（浅色背景用深色图标，深色背景用浅色图标）
    val isBgDark = bgColor.luminance() < 0.5f
    DisposableEffect(isBgDark) {
        val window = (view.context as? Activity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        val original = controller?.isAppearanceLightStatusBars
        if (controller != null) controller.isAppearanceLightStatusBars = !isBgDark
        onDispose {
            if (controller != null && original != null) controller.isAppearanceLightStatusBars = original
        }
    }

    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var awaitingOfficialPurchase by remember(currentChapter?.id) { mutableStateOf(false) }
    var sfLoginOpen by remember(currentChapter?.id) { mutableStateOf(false) }
    var officialAppUnavailable by remember(currentChapter?.id) { mutableStateOf(false) }
    var titleCopied by remember(currentChapter?.id) { mutableStateOf(false) }

    val openOfficialVerificationAction = {
        val launched = SfOfficialAppLauncher.launchOfficialApp(context)
        if (!launched && !SfOfficialAppLauncher.openOfficialNovelWeb(context, bookId)) {
            Toast.makeText(context, "未检测到官方菠萝包 App，请手动前往官方完成安全验证", Toast.LENGTH_SHORT).show()
        }
    }

    // 跳转到官方菠萝包购章并切回阅读器时，自动触发单次正文与余额刷新
    DisposableEffect(lifecycleOwner, currentChapter?.id, chapterFailureKind) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME &&
                awaitingOfficialPurchase &&
                chapterFailureKind == SfFailureKind.UNPURCHASED
            ) {
                awaitingOfficialPurchase = false
                viewModel.refreshAfterPurchase()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(exportMessage) {
        exportMessage?.let { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            viewModel.clearExportMessage()
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* 通知权限授权结果 */ }

    fun checkNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri -> viewModel.exportChapter(uri, exportMarkdown) }

    // 正序打开时定位当前章，倒序打开时从最新章节开始。
    val tocListState = rememberLazyListState()
    LaunchedEffect(tocOpen, tocFilter, tocDirection, tocItems) {
        if (tocOpen && tocItems.isNotEmpty()) {
            val targetIdx = if (tocDirection == SortDirection.DESC) {
                0
            } else {
                tocItems.indexOfFirst { it.chapter.id == currentChapter?.id }
            }
            tocListState.scrollToItem((targetIdx - 2).coerceAtLeast(0))
        }
    }

    BackHandler(
        enabled = overflowMenuOpen || selectionMode || tocOpen || settingsOpen || timerSheetOpen ||
            quotedText != null || paragraphCommentsOpen ||
            actionChapter != null || renameChapterTarget != null || confirmDeleteChapter != null
    ) {
        when {
            overflowMenuOpen -> overflowMenuOpen = false
            selectionMode -> {
                selectionMode = false
                viewModel.clearQuote()
            }
            actionChapter != null -> actionChapter = null
            renameChapterTarget != null -> renameChapterTarget = null
            confirmDeleteChapter != null -> confirmDeleteChapter = null
            timerSheetOpen -> timerSheetOpen = false
            tocOpen -> viewModel.closeToc()
            settingsOpen -> viewModel.closeSettings()
            paragraphCommentsOpen -> viewModel.closeParagraphComments()
            quotedText != null -> viewModel.clearQuote()
        }
    }

    val statusBarPad = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBarPad = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    var topBarBottomDp by remember(statusBarPad) { mutableStateOf(statusBarPad + 76.dp) }
    val readerHazeState = rememberGlassState()

    NovelAITheme(darkTheme = isEffectiveDark, accentColor = settings.appAccentColor) {
        CompositionLocalProvider(LocalGlassHazeState provides readerHazeState) {
            val adaptive = LocalAdaptiveMetrics.current
            val accent = MaterialTheme.colorScheme.primary

            Box(
                Modifier
                    .fillMaxSize()
                    .background(bgColor)
            ) {
                AdaptiveSupportingPane(
                    showSupporting = paragraphCommentsOpen,
                    twoPaneEnabled = adaptive.twoPaneEnabled,
                    supportingWidth = adaptive.supportingPaneWidth.coerceIn(380.dp, 420.dp),
                    spacing = 0.dp,
                    mainPane = {
                        Box(Modifier.fillMaxSize()) {
                            // ---------- 内容（标记为 Haze 实时背景采样源） ----------
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .glassSource(readerHazeState)
                            ) {
                                currentChapter?.takeIf { it.content.isNotBlank() }?.let { chapter ->
                                    val paragraphs = remember(chapter.id, chapter.content) { Paginator.splitParagraphs(chapter.content) }
                                    val content: @Composable () -> Unit = {
                                        if (settings.pageMode == PageMode.PAGED) {
                                            PagedContent(
                                                chapterId = chapter.id,
                                                readPosition = { viewModel.readPosition(chapter.id) },
                                                savePosition = { anchor ->
                                                    currentAnchor = anchor
                                                    viewModel.savePosition(chapter.id, anchor)
                                                },
                                                paragraphs = paragraphs,
                                                settings = settings,
                                                palette = palette,
                                                statusBarPad = statusBarPad,
                                                navBarPad = navBarPad,
                                                chromeVisible = chromeVisible,
                                                ttsSpeaking = activeSpeaking,
                                                ttsPaused = activePaused,
                                                ttsPosition = activePosition,
                                                isDarkReader = isDarkReader,
                                                onToggleChrome = { viewModel.toggleChrome() },
                                                onQuote = { text, idx -> viewModel.quoteParagraph(text, idx) },
                                                commentCounts = paragraphCommentCounts,
                                                onOpenComments = { text, idx ->
                                                    viewModel.openParagraphComments(quote = text, row = idx)
                                                },
                                                onPageTurn = {
                                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    viewModel.scheduleProgressSave()
                                                },
                                                onVisibleParaChange = { currentVisibleParaIndex = it },
                                                onNextChapter = { viewModel.openNextChapter() },
                                                onPrevChapter = { viewModel.openPreviousChapter() },
                                                hasNextChapter = chapterIndex < chapters.lastIndex,
                                                hasPrevChapter = chapterIndex > 0,
                                                selectionMode = selectionMode,
                                                targetPageProvider = { viewModel.consumeTargetPage() },
                                                anchorVersion = bookmarkJumpSeq
                                            )
                                        } else {
                                            ScrollContent(
                                                chapterId = chapter.id,
                                                readPosition = { viewModel.readPosition(chapter.id) },
                                                savePosition = { anchor ->
                                                    currentAnchor = anchor
                                                    viewModel.savePosition(chapter.id, anchor)
                                                },
                                                paragraphs = paragraphs,
                                                settings = settings,
                                                palette = palette,
                                                statusBarPad = statusBarPad,
                                                navBarPad = navBarPad,
                                                ttsSpeaking = activeSpeaking,
                                                ttsPaused = activePaused,
                                                ttsPosition = activePosition,
                                                isDarkReader = isDarkReader,
                                                onToggleChrome = { viewModel.toggleChrome() },
                                                onQuote = { text, idx -> viewModel.quoteParagraph(text, idx) },
                                                commentCounts = paragraphCommentCounts,
                                                onOpenComments = { text, idx ->
                                                    viewModel.openParagraphComments(quote = text, row = idx)
                                                },
                                                onProgress = { viewModel.scheduleProgressSave() },
                                                onVisibleParaChange = { currentVisibleParaIndex = it },
                                                selectionMode = selectionMode,
                                                anchorVersion = bookmarkJumpSeq
                                            )
                                        }
                                    }
                                    if (selectionMode) {
                                        SelectionContainer(modifier = Modifier.fillMaxSize()) { content() }
                                    } else {
                                        content()
                                    }
                                } ?: Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    if (chapterError == null) {
                                        CircularProgressIndicator(color = Color(palette.text))
                                    } else if (chapterFailureKind == SfFailureKind.UNPURCHASED) {
                                        ReaderUnpurchasedChapterCard(
                                            bookId = bookId,
                                            bookTitle = book?.title.orEmpty(),
                                            chapterTitle = currentChapter?.title.orEmpty(),
                                            errorMessage = chapterError.orEmpty(),
                                            account = sfAccount,
                                            wealth = sfWealth,
                                            isDarkReader = isDarkReader,
                                            textColor = Color(palette.text),
                                            secondaryColor = secondaryColor,
                                            accentColor = accent,
                                            officialAppUnavailable = officialAppUnavailable,
                                            titleCopied = titleCopied,
                                            onCopyBookTitle = {
                                                val titleToCopy = book?.title.orEmpty()
                                                if (titleToCopy.isNotBlank()) {
                                                    clipboardManager.setText(AnnotatedString(titleToCopy))
                                                    titleCopied = true
                                                    Toast.makeText(context, "已复制书名：$titleToCopy", Toast.LENGTH_SHORT).show()
                                                }
                                            },
                                            onLaunchOfficialApp = {
                                                val launched = SfOfficialAppLauncher.launchOfficialApp(context)
                                                if (launched) {
                                                    awaitingOfficialPurchase = true
                                                    officialAppUnavailable = false
                                                } else {
                                                    officialAppUnavailable = true
                                                }
                                            },
                                            onOpenOfficialWeb = {
                                                val opened = SfOfficialAppLauncher.openOfficialNovelWeb(context, bookId)
                                                if (opened) {
                                                    awaitingOfficialPurchase = true
                                                } else {
                                                    Toast.makeText(context, "无法打开系统浏览器，请手动前往官方购买", Toast.LENGTH_SHORT).show()
                                                }
                                            },
                                            onRefreshChapter = {
                                                awaitingOfficialPurchase = false
                                                viewModel.refreshAfterPurchase()
                                            },
                                            modifier = Modifier.padding(
                                                start = 20.dp,
                                                end = 20.dp,
                                                top = statusBarPad + 64.dp,
                                                bottom = navBarPad + 84.dp
                                            )
                                        )
                                    } else {
                                        Column(Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                            Text(chapterError.orEmpty(), color = Color(palette.text))
                                            if (chapterFailureKind == SfFailureKind.AUTH) {
                                                TextButton(onClick = { sfLoginOpen = true }, enabled = !sfLoginPending) {
                                                    Text(if (sfLoginPending) "正在登录…" else "重新登录菠萝包")
                                                }
                                            } else {
                                                TextButton(onClick = { viewModel.retryChapter() }) { Text("重新加载") }
                                            }
                                            if (chapterFailureKind == SfFailureKind.SIGNATURE) {
                                                Text("这不是账号封禁提示。请检查设备日期与时间，稍后重试。", color = Color(palette.text), style = MaterialTheme.typography.bodySmall)
                                            }
                                        }
                                    }
                                }
                            }

                            // ---------- 顶栏（浮动液态玻璃岛） ----------
                            ReaderTopBar(
                                visible = chromeVisible && !tocOpen,
                                statusBarPad = statusBarPad,
                                hazeState = readerHazeState,
                                isDarkReader = isDarkReader,
                                palette = palette,
                                onChromeColor = onChromeColor,
                                secondaryColor = secondaryColor,
                                accent = accent,
                                bookTitle = book?.title ?: "",
                                chapterTitle = currentChapter?.title ?: "",
                                chapterIndex = chapterIndex,
                                totalChapters = chapters.size,
                                overflowMenuOpen = overflowMenuOpen,
                                onBack = onBack,
                                onOpenDetailOrToc = {
                                    overflowMenuOpen = false
                                    onOpenDetail?.invoke(bookId) ?: viewModel.openToc()
                                },
                                onToggleNightMode = {
                                    overflowMenuOpen = false
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.toggleNightMode(isDarkReader)
                                },
                                onToggleOverflowMenu = { overflowMenuOpen = !overflowMenuOpen },
                                onTopBarBottomChanged = { topBarBottomDp = it }
                            )

                            // ---------- 顶栏右上角「更多」液态玻璃浮层 ----------
                            ReaderOverflowMenu(
                                visible = chromeVisible && !tocOpen && overflowMenuOpen,
                                topOffset = topBarBottomDp,
                                hazeState = readerHazeState,
                                isDarkReader = isDarkReader,
                                palette = palette,
                                onChromeColor = onChromeColor,
                                secondaryColor = secondaryColor,
                                accent = accent,
                                sourceType = book?.sourceType,
                                hasChapterContent = currentChapter?.content?.isNotBlank() == true,
                                selectionMode = selectionMode,
                                isCurrentBookmarked = isCurrentBookmarked,
                                bookmarkCount = bookmarks.size,
                                onDismiss = { overflowMenuOpen = false },
                                onToggleBookmark = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.toggleBookmarkAt(currentAnchor)
                                },
                                onOpenBookmarks = { viewModel.openToc(ReaderDrawerTab.BOOKMARKS) },
                                onOpenSfTools = { sfToolsOpen = true },
                                onToggleSelectionMode = {
                                    selectionMode = !selectionMode
                                    if (selectionMode) viewModel.clearQuote()
                                },
                                onExportMarkdown = {
                                    exportMarkdown = true
                                    exportLauncher.launch("${currentChapter?.title ?: "chapter"}.md")
                                },
                                onExportTxt = {
                                    exportMarkdown = false
                                    exportLauncher.launch("${currentChapter?.title ?: "chapter"}.txt")
                                }
                            )

                            // ---------- 底栏（浮动液态玻璃控制岛） ----------
                            ReaderBottomBar(
                                visible = chromeVisible && !tocOpen,
                                navBarPad = navBarPad,
                                hazeState = readerHazeState,
                                isDarkReader = isDarkReader,
                                palette = palette,
                                onChromeColor = onChromeColor,
                                secondaryColor = secondaryColor,
                                accent = accent,
                                isCurrentBookSpeaking = isCurrentBookSpeaking,
                                activeSpeaking = activeSpeaking,
                                activePaused = activePaused,
                                activePosition = activePosition,
                                ttsReady = ttsReady,
                                ttsSpeed = ttsSpeed,
                                ttsTimerMode = ttsTimerMode,
                                ttsTimerRemainingSeconds = ttsTimerRemainingSeconds,
                                onOpenTimer = { timerSheetOpen = true },
                                onResumeTts = { viewModel.resumeTts() },
                                onPauseTts = { viewModel.pauseTts() },
                                onStopOrToggleTts = { viewModel.toggleTts() },
                                onSetTtsSpeed = { viewModel.setTtsSpeed(it) },
                                onOpenToc = { viewModel.openToc() },
                                onPrevChapter = { if (chapterIndex > 0) viewModel.setChapterIndex(chapterIndex - 1) },
                                onToggleTts = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    checkNotificationPermission()
                                    viewModel.toggleTts(currentVisibleParaIndex)
                                },
                                onGenerate = {
                                    currentChapter?.let { ch ->
                                        onGenerate(viewModel.bookId, ch.id, "CONTINUATION")
                                    }
                                },
                                onNextChapter = { if (chapterIndex < chapters.lastIndex) viewModel.setChapterIndex(chapterIndex + 1) },
                                onOpenSettings = { viewModel.openSettings() }
                            )

                            // ---------- 划线即问（浮动液态玻璃胶囊） ----------
                            val quoteBottomPadding = when {
                                chromeVisible && (activeSpeaking || activePaused) -> navBarPad + 180.dp
                                chromeVisible -> navBarPad + 104.dp
                                activeSpeaking || activePaused -> navBarPad + 104.dp
                                else -> navBarPad + 28.dp
                            }
                            ReaderQuoteBar(
                                quotedText = quotedText,
                                bottomPadding = quoteBottomPadding,
                                hazeState = readerHazeState,
                                isDarkReader = isDarkReader,
                                isEffectiveDark = isEffectiveDark,
                                palette = palette,
                                accent = accent,
                                isSfacgBook = book?.sourceType == BookSourceType.BOLUOBAO,
                                onPlayFromHere = {
                                    checkNotificationPermission()
                                    viewModel.playFromQuotedParagraph()
                                },
                                onAskAction = { text, action ->
                                    viewModel.clearQuote()
                                    onAsk(viewModel.bookId, text, action)
                                },
                                onOpenComments = { quote ->
                                    val row = viewModel.quotedParaIndex.value
                                    viewModel.clearQuote()
                                    viewModel.openParagraphComments(quote = quote, row = row)
                                },
                                onDismiss = { viewModel.clearQuote() }
                            )

                            // ---------- 文字选择模式底部提示浮岛 ----------
                            ReaderSelectionHintBar(
                                visible = selectionMode && quotedText == null,
                                navBarPad = navBarPad,
                                hazeState = readerHazeState,
                                isDarkReader = isDarkReader,
                                palette = palette,
                                accent = accent,
                                onExitSelectionMode = {
                                    selectionMode = false
                                    viewModel.clearQuote()
                                }
                            )

                            // ---------- 目录与书签抽屉 / 平板悬浮玻璃侧栏 ----------
                            ReaderTocDrawer(
                                visible = tocOpen,
                                bgColor = bgColor,
                                palette = palette,
                                isEffectiveDark = isEffectiveDark,
                                accent = accent,
                                statusBarPad = statusBarPad,
                                navBarPad = navBarPad,
                                totalChapters = chapters.size,
                                drawerTab = tocDrawerTab,
                                tocFilter = tocFilter,
                                tocDirection = tocDirection,
                                tocItems = tocItems,
                                bookmarks = bookmarks,
                                isCurrentBookmarked = isCurrentBookmarked,
                                currentChapterId = currentChapter?.id,
                                tocListState = tocListState,
                                onDismiss = { viewModel.closeToc() },
                                onSelectDrawerTab = { viewModel.setTocDrawerTab(it) },
                                onSelectFilter = { viewModel.setTocFilter(it) },
                                onToggleTocDirection = viewModel::toggleTocDirection,
                                onSelectChapter = { ch ->
                                    val idx = chapters.indexOfFirst { it.id == ch.id }
                                        .takeIf { it >= 0 } ?: ch.chapterIndex
                                    viewModel.setChapterIndex(idx)
                                    viewModel.closeToc()
                                },
                                onLongClickChapter = { ch ->
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    actionChapter = ch
                                },
                                onToggleCurrentBookmark = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.toggleBookmarkAt(currentAnchor)
                                },
                                onSelectBookmark = { bm ->
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.jumpToBookmark(bm)
                                },
                                onDeleteBookmark = { bm ->
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.deleteBookmark(bm.id)
                                }
                            )
                        }
                    },
                    supportingPane = {
                        ParagraphCommentsSupportingPane(
                            comments = paragraphComments,
                            loading = paragraphCommentsLoading,
                            loadingMore = paragraphCommentsLoadingMore,
                            error = paragraphCommentsError,
                            sort = paragraphCommentsSort,
                            paragraph = paragraphCommentsQuote,
                            chapterTitle = currentChapter?.title.orEmpty(),
                            expandedReplies = expandedParagraphReplies,
                            replyThreads = replyThreads,
                            isEffectiveDark = isEffectiveDark,
                            palette = palette,
                            statusBarPad = statusBarPad,
                            navBarPad = navBarPad,
                            onRetryReplies = viewModel::loadReplies,
                            onSort = { viewModel.openParagraphComments(it) },
                            onLoadMore = { viewModel.loadMoreParagraphComments() },
                            onToggleReplies = { viewModel.toggleParagraphReplies(it) },
                            onRetry = { viewModel.openParagraphComments(quote = paragraphCommentsQuote) },
                            onDismiss = { viewModel.closeParagraphComments() },
                            row = paragraphCommentsRow,
                            isLoggedIn = sfLoggedIn,
                            safety = sfSafety,
                            commentDraft = paragraphCommentDraft,
                            postingComment = postingParagraphComment,
                            replyDrafts = paragraphReplyDrafts,
                            postingReplyIds = postingParagraphReplyIds,
                            likingCommentIds = likingParagraphCommentIds,
                            likedCommentIds = likedParagraphCommentIds,
                            cooldownSeconds = tsukkomiCooldownSeconds,
                            interactionError = tsukkomiInteractionError,
                            interactionNotice = tsukkomiInteractionNotice,
                            interactionRequiresLogin = tsukkomiRequiresLogin,
                            aiSuggestions = tsukkomiAiSuggestions,
                            aiGenerating = tsukkomiAiGenerating,
                            aiError = tsukkomiAiError,
                            aiTargetCommentId = tsukkomiAiTargetCommentId,
                            onCommentDraftChange = viewModel::updateParagraphCommentDraft,
                            onSubmitComment = viewModel::submitParagraphComment,
                            onReplyDraftChange = viewModel::updateParagraphReplyDraft,
                            onSubmitReply = viewModel::submitParagraphReply,
                            onLikeComment = viewModel::likeParagraphComment,
                            onRequestAiSuggestions = viewModel::requestAiCommentSuggestions,
                            onApplyAiSuggestion = viewModel::applyAiCommentSuggestion,
                            onClearAiSuggestions = viewModel::clearAiCommentSuggestions,
                            onRequestLogin = { sfLoginOpen = true },
                            onOpenOfficialVerification = openOfficialVerificationAction,
                            onDismissInteractionMessage = viewModel::clearTsukkomiMessages
                        )
                    }
                )

                // ---------- 紧凑/单栏模式间贴弹窗 ----------
                if (paragraphCommentsOpen && !adaptive.twoPaneEnabled) {
                    ParagraphCommentsSheet(
                        comments = paragraphComments,
                        loading = paragraphCommentsLoading,
                        loadingMore = paragraphCommentsLoadingMore,
                        error = paragraphCommentsError,
                        sort = paragraphCommentsSort,
                        paragraph = paragraphCommentsQuote,
                        chapterTitle = currentChapter?.title.orEmpty(),
                        expandedReplies = expandedParagraphReplies,
                        replyThreads = replyThreads,
                        isEffectiveDark = isEffectiveDark,
                        onRetryReplies = viewModel::loadReplies,
                        onSort = { viewModel.openParagraphComments(it) },
                        onLoadMore = { viewModel.loadMoreParagraphComments() },
                        onToggleReplies = { viewModel.toggleParagraphReplies(it) },
                        onRetry = { viewModel.openParagraphComments(quote = paragraphCommentsQuote) },
                        onDismiss = { viewModel.closeParagraphComments() },
                        row = paragraphCommentsRow,
                        isLoggedIn = sfLoggedIn,
                        safety = sfSafety,
                        commentDraft = paragraphCommentDraft,
                        postingComment = postingParagraphComment,
                        replyDrafts = paragraphReplyDrafts,
                        postingReplyIds = postingParagraphReplyIds,
                        likingCommentIds = likingParagraphCommentIds,
                        likedCommentIds = likedParagraphCommentIds,
                        cooldownSeconds = tsukkomiCooldownSeconds,
                        interactionError = tsukkomiInteractionError,
                        interactionNotice = tsukkomiInteractionNotice,
                        interactionRequiresLogin = tsukkomiRequiresLogin,
                        aiSuggestions = tsukkomiAiSuggestions,
                        aiGenerating = tsukkomiAiGenerating,
                        aiError = tsukkomiAiError,
                        aiTargetCommentId = tsukkomiAiTargetCommentId,
                        onCommentDraftChange = viewModel::updateParagraphCommentDraft,
                        onSubmitComment = viewModel::submitParagraphComment,
                        onReplyDraftChange = viewModel::updateParagraphReplyDraft,
                        onSubmitReply = viewModel::submitParagraphReply,
                        onLikeComment = viewModel::likeParagraphComment,
                        onRequestAiSuggestions = viewModel::requestAiCommentSuggestions,
                        onApplyAiSuggestion = viewModel::applyAiCommentSuggestion,
                        onClearAiSuggestions = viewModel::clearAiCommentSuggestions,
                        onRequestLogin = { sfLoginOpen = true },
                        onOpenOfficialVerification = openOfficialVerificationAction,
                        onDismissInteractionMessage = viewModel::clearTsukkomiMessages
                    )
                }

                // ---------- 目录长按操作底板与弹窗 ----------
                actionChapter?.let { ch ->
                    ChapterActionSheet(
                        chapter = ch,
                        isEffectiveDark = isEffectiveDark,
                        appAccentColor = settings.appAccentColor,
                        onDismiss = { actionChapter = null },
                        onRename = { target ->
                            actionChapter = null
                            renameChapterTarget = target
                            renameTitleDraft = target.title
                        },
                        onDelete = { target ->
                            actionChapter = null
                            confirmDeleteChapter = target
                        }
                    )
                }

                renameChapterTarget?.let { target ->
                    RenameChapterDialog(
                        draft = renameTitleDraft,
                        isEffectiveDark = isEffectiveDark,
                        appAccentColor = settings.appAccentColor,
                        onDraftChange = { renameTitleDraft = it },
                        onConfirm = {
                            viewModel.renameChapter(target.id, renameTitleDraft)
                            renameChapterTarget = null
                        },
                        onDismiss = { renameChapterTarget = null }
                    )
                }

                confirmDeleteChapter?.let { target ->
                    DeleteChapterConfirmDialog(
                        chapterTitle = target.title,
                        isEffectiveDark = isEffectiveDark,
                        appAccentColor = settings.appAccentColor,
                        onConfirm = {
                            viewModel.deleteChapter(target.id)
                            confirmDeleteChapter = null
                        },
                        onDismiss = { confirmDeleteChapter = null }
                    )
                }

                // ---------- 阅读设置（自适应玻璃弹窗 / 底板） ----------
                if (settingsOpen) {
                    ReaderSettingsSheet(
                        settings = settings.copy(bgTheme = effectiveBgTheme),
                        brightness = brightness,
                        isDark = isEffectiveDark,
                        timerMode = ttsTimerMode,
                        timerRemainingSeconds = ttsTimerRemainingSeconds,
                        onBrightnessChange = { brightness = it },
                        onFontSizeChange = viewModel::setFontSize,
                        onLineSpacingChange = viewModel::setLineSpacing,
                        onHorizontalPaddingChange = viewModel::setHorizontalPadding,
                        onParagraphSpacingChange = viewModel::setParagraphSpacing,
                        onBgThemeChange = viewModel::setBgTheme,
                        onSerifChange = viewModel::setSerif,
                        onPageModeChange = viewModel::setPageMode,
                        onOpenTimer = {
                            viewModel.closeSettings()
                            timerSheetOpen = true
                        },
                        onDismiss = { viewModel.closeSettings() }
                    )
                }

                if (sfToolsOpen) {
                    SfBookToolsDialog(bookId, chapterIndex.coerceAtLeast(0), { sfToolsOpen = false })
                }

                // ---------- 听书定时面板（自适应玻璃弹窗 / 底板） ----------
                if (timerSheetOpen) {
                    TtsTimerSheet(
                        currentMode = ttsTimerMode,
                        remainingSeconds = ttsTimerRemainingSeconds,
                        isDark = isEffectiveDark,
                        onSelectMode = { viewModel.setTtsTimerMode(it) },
                        onDismiss = { timerSheetOpen = false }
                    )
                }

                if (sfLoginOpen) {
                    SfLoginDialog(onDismiss = { sfLoginOpen = false }, protection = sfSafety) { username, password ->
                        sfLoginOpen = false
                        viewModel.reconnectSf(username, password)
                    }
                }
            }
        }
    }
}

/** 未购 VIP 章节安全引导卡片：展示只读资产余额并提供跳转官方菠萝包购章与回流刷新 */
@Composable
private fun ReaderUnpurchasedChapterCard(
    bookId: String,
    bookTitle: String,
    chapterTitle: String,
    errorMessage: String,
    account: SfAccount?,
    wealth: SfWealth?,
    isDarkReader: Boolean,
    textColor: Color,
    secondaryColor: Color,
    accentColor: Color,
    officialAppUnavailable: Boolean,
    titleCopied: Boolean,
    onCopyBookTitle: () -> Unit,
    onLaunchOfficialApp: () -> Unit,
    onOpenOfficialWeb: () -> Unit,
    onRefreshChapter: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cardBg = if (isDarkReader) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.04f)
    val borderColor = if (isDarkReader) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.10f)
    val badgeBg = if (isDarkReader) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.06f)
    val cardShape = RoundedCornerShape(24.dp)
    val hasWebFallback = remember(bookId) { SfOfficialAppLauncher.buildOfficialNovelUrl(bookId) != null }

    CompositionLocalProvider(LocalInsideGlassOverlay provides true) {
        Column(
            modifier = modifier
                .widthIn(max = 440.dp)
                .fillMaxWidth()
                .clip(cardShape)
                .background(cardBg, cardShape)
                .border(0.8.dp, borderColor, cardShape)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(accentColor.copy(alpha = if (isDarkReader) 0.22f else 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(24.dp)
                )
            }

            Text(
                text = "本章需要订阅",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = textColor
            )

            if (bookTitle.isNotBlank() || chapterTitle.isNotBlank()) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (bookTitle.isNotBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = "《$bookTitle》",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = textColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Spacer(Modifier.width(4.dp))
                            TextButton(onClick = onCopyBookTitle) {
                                Icon(
                                    imageVector = Icons.Rounded.ContentCopy,
                                    contentDescription = "复制书名",
                                    tint = accentColor,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = if (titleCopied) "已复制" else "复制书名",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = accentColor
                                )
                            }
                        }
                    }
                    if (chapterTitle.isNotBlank()) {
                        Text(
                            text = chapterTitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = secondaryColor,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (errorMessage.isNotBlank()) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = secondaryColor,
                    textAlign = TextAlign.Center
                )
            }

            if (wealth != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(badgeBg)
                        .padding(horizontal = 12.dp, vertical = 9.dp)
                ) {
                    Text(
                        text = "当前账号余额：火券 ${wealth.fireMoney} · 代券 ${wealth.coupons}（仅展示，请在官方端购章）",
                        style = MaterialTheme.typography.labelMedium,
                        color = textColor,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            } else if (account == null) {
                Text(
                    text = "若已在官方购买，请先返回菠萝包页登录同一账号",
                    style = MaterialTheme.typography.bodySmall,
                    color = accentColor,
                    textAlign = TextAlign.Center
                )
            }

            Spacer(Modifier.height(2.dp))

            GlassCapsuleButton(
                text = "前往官方菠萝包购章",
                onClick = onLaunchOfficialApp,
                filled = true,
                icon = Icons.AutoMirrored.Rounded.OpenInNew,
                modifier = Modifier.fillMaxWidth(),
                height = 44.dp
            )

            if (officialAppUnavailable) {
                Text(
                    text = "本机未检测到官方菠萝包 App",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center
                )
                if (hasWebFallback) {
                    GlassCapsuleButton(
                        text = "在浏览器打开官方作品页",
                        onClick = onOpenOfficialWeb,
                        filled = false,
                        icon = Icons.AutoMirrored.Rounded.OpenInNew,
                        modifier = Modifier.fillMaxWidth(),
                        height = 42.dp
                    )
                }
            }

            GlassCapsuleButton(
                text = "我已购买，刷新本章",
                onClick = onRefreshChapter,
                filled = false,
                icon = Icons.Rounded.Refresh,
                modifier = Modifier.fillMaxWidth(),
                height = 42.dp
            )
        }
    }
}
