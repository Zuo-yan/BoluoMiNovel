package com.novelai.assistant.ui.continuation

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.NumberFormat
import java.util.Locale
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.novelai.assistant.data.db.ChapterEntity
import com.novelai.assistant.domain.ContinuationLengthMode
import com.novelai.assistant.domain.OutlineBeat
import com.novelai.assistant.ui.components.AdaptiveCenteredContainer
import com.novelai.assistant.ui.components.AdaptiveGlassDialog
import com.novelai.assistant.ui.components.AdaptiveTwoPane
import com.novelai.assistant.ui.components.GlassCapsuleButton
import com.novelai.assistant.ui.components.GlassCircleButton
import com.novelai.assistant.ui.components.GlassFilterPill
import com.novelai.assistant.ui.components.GlassGradientBar
import com.novelai.assistant.ui.components.GlassGradientDirection
import com.novelai.assistant.ui.components.GlassSceneType
import com.novelai.assistant.ui.components.GlassScrollContainerScope
import com.novelai.assistant.ui.components.GlassSectionCard
import com.novelai.assistant.ui.components.GlassWidgetSize
import com.novelai.assistant.ui.components.LiquidGlassBox
import com.novelai.assistant.ui.components.LocalAdaptiveMetrics
import com.novelai.assistant.ui.components.LocalGlassHazeState
import com.novelai.assistant.ui.components.MarkdownText
import com.novelai.assistant.ui.components.OriginBadge
import com.novelai.assistant.ui.components.SegmentedControl
import com.novelai.assistant.ui.theme.NovelColors
import dev.chrisbanes.haze.HazeState

private val ContinuationPresets = listOf(
    "冲突升级" to "重点描写主角与反派/对手的正面交锋与局势升级，节奏紧凑。",
    "伏笔回收" to "自然串联前文埋下的线索与人物动机，揭示一层出乎意料的真相。",
    "相反抉择" to "如果主角在这个关键节点做出了与原本完全不同的选择，局势会如何反转？",
    "反派视角" to "切换至关键对手或配角的隐秘视角，揭示另一面的动机与暗线行动。",
    "细腻互动" to "放慢节奏刻画角色间的微表情、潜台词与情感张力。",
    "章末悬念" to "推进主线并在章节末尾留下强烈的反转悬念钩子。"
)

private val RevisionPresets = listOf(
    "去AI味精修" to "全面消除AI腔调、套话与机械排比，替换为贴合人物的真实动作、口语对白与克制留白。",
    "拉满冲突" to "强化场景中的核心矛盾、立场碰撞与危机压迫感，让人物博弈更激烈抓人。",
    "细腻对白" to "打磨角色对话的潜台词、语气停顿与微动作交互，让人物性格更加鲜明立体。",
    "精简节奏" to "删减冗余铺垫与重复描写，加快叙事推进节奏，保留关键信息与高光瞬间。"
)

private fun targetCharCountFor(mode: ContinuationLengthMode): Int = when (mode) {
    ContinuationLengthMode.SHORT_SCENE -> 1250
    ContinuationLengthMode.STANDARD_CHAPTER -> 2500
    ContinuationLengthMode.LONG_DEEP -> 4200
}

private fun formatCharCount(count: Int): String =
    NumberFormat.getIntegerInstance(Locale.US).format(count.coerceAtLeast(0))

@Composable
private fun rememberSmartFollowScrollState(
    streaming: Boolean,
    contentKey: String,
    enabled: Boolean
): ScrollState {
    val scrollState = rememberScrollState()
    val thresholdPx = with(LocalDensity.current) { 72.dp.toPx() }
    var autoFollow by remember { mutableStateOf(true) }
    var isProgrammaticScroll by remember { mutableStateOf(false) }
    var prevStreaming by remember { mutableStateOf(false) }

    LaunchedEffect(scrollState) {
        snapshotFlow {
            Triple(scrollState.value, scrollState.maxValue, scrollState.isScrollInProgress)
        }.collect { (value, maxVal, inProgress) ->
            if (!isProgrammaticScroll && inProgress) {
                autoFollow = (maxVal - value) <= thresholdPx
            }
        }
    }

    LaunchedEffect(enabled, streaming, contentKey, scrollState.maxValue) {
        if (!enabled) {
            prevStreaming = streaming
            return@LaunchedEffect
        }
        val justStarted = streaming && !prevStreaming
        if (justStarted) {
            autoFollow = true
        }
        prevStreaming = streaming
        if (streaming && autoFollow && scrollState.maxValue > scrollState.value) {
            isProgrammaticScroll = true
            try {
                if (justStarted) {
                    scrollState.animateScrollTo(scrollState.maxValue)
                } else {
                    scrollState.scrollTo(scrollState.maxValue)
                }
            } finally {
                isProgrammaticScroll = false
            }
        }
    }
    return scrollState
}

@Suppress("UNUSED_PARAMETER")
@Composable
fun ContinuationScreen(
    bookId: String,
    parentChapterId: String,
    mode: String,
    onBack: () -> Unit,
    onSaved: () -> Unit,
    viewModel: ContinuationViewModel = hiltViewModel()
) {
    val adaptive = LocalAdaptiveMetrics.current
    val hazeState = LocalGlassHazeState.current

    val book by viewModel.book.collectAsStateWithLifecycle()
    val parent by viewModel.parentChapter.collectAsStateWithLifecycle()
    val workbenchMode by viewModel.workbenchMode.collectAsStateWithLifecycle()
    val instruction by viewModel.instruction.collectAsStateWithLifecycle()
    val customTitle by viewModel.customTitle.collectAsStateWithLifecycle()
    val streaming by viewModel.streaming.collectAsStateWithLifecycle()
    val isThinking by viewModel.isThinking.collectAsStateWithLifecycle()
    val canUndoRevision by viewModel.canUndoRevision.collectAsStateWithLifecycle()
    val failedWithDraft by viewModel.failedWithDraft.collectAsStateWithLifecycle()
    val streamingText by viewModel.streamingText.collectAsStateWithLifecycle()
    val finished by viewModel.finished.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val useCraft by viewModel.useWorkshopCraft.collectAsStateWithLifecycle()
    val lengthMode by viewModel.lengthMode.collectAsStateWithLifecycle()
    val retrievedTitles by viewModel.retrievedChapterTitles.collectAsStateWithLifecycle()
    val retrievedUsedEmbedding by viewModel.retrievedUsedEmbedding.collectAsStateWithLifecycle()
    val activeModelLabel by viewModel.activeModelLabel.collectAsStateWithLifecycle()
    val outlineModelLabel by viewModel.outlineModelLabel.collectAsStateWithLifecycle()
    val allChapters by viewModel.allChapters.collectAsStateWithLifecycle()
    val continuousCount by viewModel.continuousCount.collectAsStateWithLifecycle()
    val latestCh by viewModel.latestChapter.collectAsStateWithLifecycle()
    val currentReadingCh by viewModel.currentReadingChapter.collectAsStateWithLifecycle()
    val anchorMode by viewModel.anchorMode.collectAsStateWithLifecycle()

    val outline by viewModel.outline.collectAsStateWithLifecycle()
    val outlineBeats by viewModel.outlineBeats.collectAsStateWithLifecycle()
    val selectedBeatIndex by viewModel.selectedBeatIndex.collectAsStateWithLifecycle()
    val activeOutlineBeat by viewModel.activeOutlineBeat.collectAsStateWithLifecycle()
    val nextBeatAfterCurrent by viewModel.nextBeatAfterCurrent.collectAsStateWithLifecycle()
    val remainingUnwrittenBeatsCount by viewModel.remainingUnwrittenBeatsCount.collectAsStateWithLifecycle()
    val recommendedTitles by viewModel.recommendedTitles.collectAsStateWithLifecycle()
    val suggestingTitles by viewModel.suggestingTitles.collectAsStateWithLifecycle()
    val titleSuggestionError by viewModel.titleSuggestionError.collectAsStateWithLifecycle()
    val pendingOutlineProposal by viewModel.pendingOutlineProposal.collectAsStateWithLifecycle()
    val discussionMessages by viewModel.discussionMessages.collectAsStateWithLifecycle()
    val discussionStreamingText by viewModel.discussionStreamingText.collectAsStateWithLifecycle()
    val discussionGenerating by viewModel.discussionGenerating.collectAsStateWithLifecycle()
    val discussionError by viewModel.discussionError.collectAsStateWithLifecycle()
    val validSummaryCount by viewModel.validSummaryCount.collectAsStateWithLifecycle()
    val persistedVectorCount by viewModel.persistedVectorCount.collectAsStateWithLifecycle()
    val isWarmingSummaries by viewModel.isWarmingSummaries.collectAsStateWithLifecycle()
    val memoryStatusMessage by viewModel.memoryStatusMessage.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* 通知权限结果 */ }
    val ensureNotificationPermission: () -> Unit = {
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

    var showChapterPicker by remember { mutableStateOf(false) }
    var showPlotDiscussion by remember { mutableStateOf(false) }
    var showOutlineEditor by remember { mutableStateOf(false) }

    val singlePaneScrollState = rememberSmartFollowScrollState(
        streaming = streaming,
        contentKey = streamingText,
        enabled = !adaptive.twoPaneEnabled
    )
    val twoPanePreviewScrollState = rememberSmartFollowScrollState(
        streaming = streaming,
        contentKey = streamingText,
        enabled = adaptive.twoPaneEnabled
    )

    val renderControls: @Composable () -> Unit = {
        ContinuationControlsColumn(
            workbenchMode = workbenchMode,
            onSwitchWorkbenchMode = { viewModel.switchWorkbenchMode(it) },
            outline = outline,
            outlineBeats = outlineBeats,
            selectedBeatIndex = selectedBeatIndex,
            activeOutlineBeat = activeOutlineBeat,
            remainingUnwrittenBeatsCount = remainingUnwrittenBeatsCount,
            discussionCount = discussionMessages.size,
            validSummaryCount = validSummaryCount,
            totalChapterCount = allChapters.size,
            persistedVectorCount = persistedVectorCount,
            onSelectBeat = { viewModel.selectOutlineBeat(it) },
            onClearSelectedBeat = { viewModel.clearSelectedBeat() },
            onToggleBeatCompleted = { viewModel.toggleBeatCompleted(it) },
            onOpenDiscussion = { showPlotDiscussion = true },
            onExtendOutlinePlan = {
                showPlotDiscussion = true
                if (!discussionGenerating) {
                    viewModel.requestExtendOutlinePlan(6)
                }
            },
            onOpenOutlineEditor = { showOutlineEditor = true },
            continuousCount = continuousCount,
            anchorMode = anchorMode,
            latestCh = latestCh,
            currentReadingCh = currentReadingCh,
            parent = parent,
            customTitle = customTitle,
            recommendedTitles = recommendedTitles,
            suggestingTitles = suggestingTitles,
            titleSuggestionError = titleSuggestionError,
            instruction = instruction,
            useCraft = useCraft,
            lengthMode = lengthMode,
            retrievedTitles = retrievedTitles,
            retrievedUsedEmbedding = retrievedUsedEmbedding,
            streaming = streaming,
            finished = finished,
            error = error,
            hazeState = hazeState,
            onSelectLatest = { viewModel.selectLatestChapter() },
            onSelectCurrent = { viewModel.selectCurrentReadingChapter() },
            onOpenChapterPicker = { showChapterPicker = true },
            onCustomTitleChange = { viewModel.customTitle.value = it },
            onApplyRecommendedTitle = { viewModel.applyRecommendedTitle(it) },
            onSuggestTitles = { viewModel.suggestChapterTitles() },
            onInstructionChange = { viewModel.instruction.value = it },
            onToggleCraft = { viewModel.toggleWorkshopCraft() },
            onSelectLengthMode = { viewModel.selectLengthMode(it) },
            onGenerate = {
                ensureNotificationPermission()
                viewModel.generate()
            },
            onStop = { viewModel.stop() },
            onMinimizeToRead = onBack
        )
    }

    val renderPreview: @Composable (Boolean) -> Unit = { showEmptyPlaceholder ->
        ContinuationPreviewPane(
            workbenchMode = workbenchMode,
            parent = parent,
            activeOutlineBeat = if (workbenchMode == ContinuationWorkbenchMode.OUTLINE) activeOutlineBeat else null,
            nextBeatAfterCurrent = if (workbenchMode == ContinuationWorkbenchMode.OUTLINE) nextBeatAfterCurrent else null,
            recommendedTitles = recommendedTitles,
            suggestingTitles = suggestingTitles,
            titleSuggestionError = titleSuggestionError,
            lengthMode = lengthMode,
            streaming = streaming,
            isThinking = isThinking,
            failedWithDraft = failedWithDraft,
            canUndoRevision = canUndoRevision,
            error = error,
            streamingText = streamingText,
            finished = finished,
            customTitle = customTitle,
            hazeState = hazeState,
            showEmptyPlaceholder = showEmptyPlaceholder,
            onCustomTitleChange = { viewModel.customTitle.value = it },
            onApplyRecommendedTitle = { viewModel.applyRecommendedTitle(it) },
            onSuggestTitles = { viewModel.suggestChapterTitles() },
            onStreamingTextChange = { viewModel.updateGeneratedText(it) },
            onContinueGenerating = {
                ensureNotificationPermission()
                viewModel.continueGenerating()
            },
            onRegenerate = {
                ensureNotificationPermission()
                viewModel.regenerate()
            },
            onReviseDraft = { direction ->
                ensureNotificationPermission()
                viewModel.reviseDraft(direction)
            },
            onUndoRevision = { viewModel.undoRevision() },
            onSaveAndContinue = { viewModel.saveAndContinue(autoGenerateNext = false) },
            onSaveAndExit = { viewModel.save(onSaved) },
            onAppendToParent = { viewModel.appendToParentChapter(onSaved) },
            onReset = { viewModel.reset() }
        )
    }

    Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            GlassGradientBar(
                direction = GlassGradientDirection.TOP_TO_BOTTOM,
                state = hazeState,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    GlassCircleButton(
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "返回",
                        onClick = onBack,
                        size = 40.dp,
                        state = hazeState
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "AI 续写工作台",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "《${book?.title ?: ""}》· $activeModelLabel",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (activeModelLabel == "未配置模型") {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (continuousCount > 0) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Text(
                                text = "连写 $continuousCount 章",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .navigationBarsPadding()
        ) {
            if (adaptive.twoPaneEnabled) {
                AdaptiveTwoPane(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = adaptive.horizontalPadding, vertical = 8.dp),
                    splitEnabled = true,
                    primaryFraction = 0.42f,
                    primaryPane = {
                        GlassScrollContainerScope {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(bottom = 24.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                renderControls()
                            }
                        }
                    },
                    secondaryPane = {
                        GlassScrollContainerScope {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(twoPanePreviewScrollState)
                                    .padding(bottom = 24.dp)
                            ) {
                                renderPreview(true)
                            }
                        }
                    }
                )
            } else {
                AdaptiveCenteredContainer(
                    maxWidth = adaptive.maxFormWidth,
                    modifier = Modifier.fillMaxSize()
                ) {
                    GlassScrollContainerScope {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(singlePaneScrollState)
                                .padding(horizontal = adaptive.horizontalPadding, vertical = 10.dp)
                                .padding(bottom = 24.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            renderControls()

                            if (streamingText.isNotBlank() || streaming || finished) {
                                renderPreview(false)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showChapterPicker) {
        ChapterAnchorPickerDialog(
            allChapters = allChapters,
            latestChapter = latestCh,
            currentReadingChapter = currentReadingCh,
            onSelectLatest = { viewModel.selectLatestChapter() },
            onSelectCurrent = { viewModel.selectCurrentReadingChapter() },
            onSelectChapter = { ch -> viewModel.selectParentChapter(ch) },
            onDismiss = { showChapterPicker = false }
        )
    }

    if (showPlotDiscussion) {
        PlotDiscussionDialog(
            bookTitle = book?.title.orEmpty(),
            anchorChapter = parent,
            anchorChapterTitle = parent?.title ?: "未选章节",
            totalChapters = allChapters.size,
            anchorMode = anchorMode,
            latestChapter = latestCh,
            currentReadingChapter = currentReadingCh,
            allChapters = allChapters,
            activeModelLabel = outlineModelLabel,
            hasExistingUpcomingPlan = !outline?.upcomingPlan.isNullOrBlank() || outlineBeats.isNotEmpty(),
            pendingOutlineProposal = pendingOutlineProposal,
            messages = discussionMessages,
            streamingText = discussionStreamingText,
            generating = discussionGenerating,
            error = discussionError,
            hazeState = hazeState,
            decodeQuickOptions = viewModel::decodeQuickOptions,
            onSelectLatestAnchor = { viewModel.selectLatestChapter() },
            onSelectCurrentAnchor = { viewModel.selectCurrentReadingChapter() },
            onSelectCustomAnchor = { ch -> viewModel.selectParentChapter(ch) },
            onSendMessage = { text -> viewModel.sendPlotDiscussion(text, requestSynthesizeOutline = false) },
            onSynthesizeOutline = {
                viewModel.sendPlotDiscussion("", requestSynthesizeOutline = true)
            },
            onExtendOutlinePlan = {
                viewModel.requestExtendOutlinePlan(6)
            },
            onAdoptOutline = { master, upcoming, appendBeats ->
                viewModel.adoptProposedOutline(master, upcoming, appendBeats = appendBeats)
            },
            onAcceptProposalAndGenerate = {
                ensureNotificationPermission()
                viewModel.acceptOutlineProposalAndGenerate()
            },
            onApplyProposalOnly = {
                viewModel.applyOutlineProposalOnly()
            },
            onDismissProposal = {
                viewModel.dismissOutlineProposal()
            },
            onStopGenerating = { viewModel.stopPlotDiscussion() },
            onClearDiscussion = { viewModel.clearDiscussion() },
            onDismiss = { showPlotDiscussion = false }
        )
    }

    if (showOutlineEditor) {
        OutlineEditorDialog(
            outline = outline,
            validSummaryCount = validSummaryCount,
            totalChapterCount = allChapters.size,
            persistedVectorCount = persistedVectorCount,
            isWarmingSummaries = isWarmingSummaries,
            memoryStatusMessage = memoryStatusMessage,
            hazeState = hazeState,
            onToggleUseOutline = { viewModel.toggleUseOutline() },
            onSaveOutline = { master, upcoming ->
                viewModel.saveOutlineManual(master, upcoming, proposeContinuation = true)
            },
            onClearOutline = { viewModel.clearOutline() },
            onWarmUpSummaries = { viewModel.warmUpMissingSummaries() },
            onDismiss = {
                viewModel.dismissMemoryStatusMessage()
                showOutlineEditor = false
            }
        )
    }

    val externalProposal = pendingOutlineProposal
    if (externalProposal != null && !showPlotDiscussion && !showOutlineEditor) {
        AdaptiveGlassDialog(
            onDismissRequest = { viewModel.dismissOutlineProposal() },
            maxWidth = adaptive.maxDialogSheetWidth,
            contentPadding = PaddingValues(10.dp)
        ) {
            PendingOutlineProposalCard(
                proposal = externalProposal,
                shadowElevation = 0.dp,
                onAcceptAndGenerate = {
                    ensureNotificationPermission()
                    viewModel.acceptOutlineProposalAndGenerate()
                },
                onApplyOnly = {
                    viewModel.applyOutlineProposalOnly()
                },
                onDismiss = {
                    viewModel.dismissOutlineProposal()
                }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ContinuationControlsColumn(
    workbenchMode: ContinuationWorkbenchMode,
    onSwitchWorkbenchMode: (ContinuationWorkbenchMode) -> Unit,
    outline: com.novelai.assistant.data.db.BookOutlineEntity?,
    outlineBeats: List<OutlineBeat>,
    selectedBeatIndex: Int?,
    activeOutlineBeat: OutlineBeat?,
    remainingUnwrittenBeatsCount: Int,
    discussionCount: Int,
    validSummaryCount: Int,
    totalChapterCount: Int,
    persistedVectorCount: Int,
    onSelectBeat: (OutlineBeat) -> Unit,
    onClearSelectedBeat: () -> Unit,
    onToggleBeatCompleted: (OutlineBeat) -> Unit,
    onOpenDiscussion: () -> Unit,
    onExtendOutlinePlan: () -> Unit,
    onOpenOutlineEditor: () -> Unit,
    continuousCount: Int,
    anchorMode: AnchorChapterMode,
    latestCh: ChapterEntity?,
    currentReadingCh: ChapterEntity?,
    parent: ChapterEntity?,
    customTitle: String,
    recommendedTitles: List<String>,
    suggestingTitles: Boolean,
    titleSuggestionError: String?,
    instruction: String,
    useCraft: Boolean,
    lengthMode: ContinuationLengthMode,
    retrievedTitles: List<String>,
    retrievedUsedEmbedding: Boolean,
    streaming: Boolean,
    finished: Boolean,
    error: String?,
    hazeState: HazeState?,
    onSelectLatest: () -> Unit,
    onSelectCurrent: () -> Unit,
    onOpenChapterPicker: () -> Unit,
    onCustomTitleChange: (String) -> Unit,
    onApplyRecommendedTitle: (String) -> Unit,
    onSuggestTitles: () -> Unit,
    onInstructionChange: (String) -> Unit,
    onToggleCraft: () -> Unit,
    onSelectLengthMode: (ContinuationLengthMode) -> Unit,
    onGenerate: () -> Unit,
    onStop: () -> Unit,
    onMinimizeToRead: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val accentColor = MaterialTheme.colorScheme.primary
    var anchorExpanded by remember { mutableStateOf(false) }
    var advancedExpanded by remember { mutableStateOf(false) }

    // 1. 顶部双模式切换：快速续写（不用大纲，一屏开写） vs 大纲精写（双层大纲 + 细纲队列）
    SegmentedControl(
        options = ContinuationWorkbenchMode.entries,
        selected = workbenchMode,
        labelOf = { it.label },
        onSelect = onSwitchWorkbenchMode
    )

    // 2. 紧凑基准衔接章节条（默认单行展示，点击可展开三态切换或选章）
    CompactAnchorCard(
        anchorMode = anchorMode,
        latestCh = latestCh,
        currentReadingCh = currentReadingCh,
        parent = parent,
        totalChapterCount = totalChapterCount,
        expanded = anchorExpanded,
        hazeState = hazeState,
        onToggleExpanded = { anchorExpanded = !anchorExpanded },
        onSelectLatest = onSelectLatest,
        onSelectCurrent = onSelectCurrent,
        onOpenChapterPicker = onOpenChapterPicker
    )

    if (continuousCount > 0) {
        LiquidGlassBox(
            modifier = Modifier.fillMaxWidth(),
            state = hazeState,
            cornerRadius = 16.dp,
            widgetSize = GlassWidgetSize.SMALL,
            sceneType = GlassSceneType.GENERAL,
            interactive = false,
            skipRenderLayer = true,
            shadowElevation = 4.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "连续创作中 · 已连写 $continuousCount 章，正基于新章衔接",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }

    // 3. 大纲精写模式专属控制台
    if (workbenchMode == ContinuationWorkbenchMode.OUTLINE) {
        OutlineAndMemoryCard(
            outline = outline,
            outlineBeats = outlineBeats,
            selectedBeatIndex = selectedBeatIndex,
            activeOutlineBeat = activeOutlineBeat,
            remainingUnwrittenBeatsCount = remainingUnwrittenBeatsCount,
            discussionCount = discussionCount,
            validSummaryCount = validSummaryCount,
            totalChapterCount = totalChapterCount,
            persistedVectorCount = persistedVectorCount,
            hazeState = hazeState,
            onSelectBeat = onSelectBeat,
            onClearSelectedBeat = onClearSelectedBeat,
            onToggleBeatCompleted = onToggleBeatCompleted,
            onOpenDiscussion = onOpenDiscussion,
            onExtendOutlinePlan = onExtendOutlinePlan,
            onOpenOutlineEditor = onOpenOutlineEditor
        )
    }

    // 4. 精简写前输入 + 篇幅 + 折叠高阶设置 + 立即生成主按钮
    GlassSectionCard(
        title = if (workbenchMode == ContinuationWorkbenchMode.QUICK) "本章想法与开写" else "本章细纲微调与开写",
        state = hazeState,
        contentPadding = PaddingValues(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (workbenchMode == ContinuationWorkbenchMode.OUTLINE && activeOutlineBeat != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.18f else 0.09f),
                    border = BorderStroke(0.65.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "正按第${activeOutlineBeat.displayNumber}步《${activeOutlineBeat.chapterTitle}》推进",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            color = accentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (selectedBeatIndex != null) {
                            IconButton(
                                onClick = onClearSelectedBeat,
                                modifier = Modifier.size(20.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.Close,
                                    contentDescription = "取消锁定细纲",
                                    tint = accentColor,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }
                }
            }

            if (workbenchMode == ContinuationWorkbenchMode.QUICK) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ContinuationPresets.forEach { (label, prompt) ->
                        val selected = instruction.trim() == prompt
                        GlassFilterPill(
                            label = label,
                            selected = selected,
                            onClick = {
                                onInstructionChange(if (selected) "" else prompt)
                            }
                        )
                    }
                }
            }

            OutlinedTextField(
                value = instruction,
                onValueChange = onInstructionChange,
                placeholder = {
                    Text(
                        if (workbenchMode == ContinuationWorkbenchMode.QUICK) {
                            "想写什么剧情？（留空也可，AI 将顺着上文自然续写）"
                        } else {
                            "针对本章的补充微调（可选，已自动带入锁定细纲）"
                        }
                    )
                },
                minLines = if (workbenchMode == ContinuationWorkbenchMode.QUICK) 2 else 3,
                maxLines = 5,
                trailingIcon = if (instruction.isNotBlank()) {
                    {
                        IconButton(onClick = { onInstructionChange("") }) {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = "清空指令",
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                } else {
                    null
                },
                modifier = Modifier.fillMaxWidth()
            )

            // 篇幅档位一行搞定
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ContinuationLengthMode.entries.forEach { mode ->
                    GlassFilterPill(
                        label = "${mode.label} · ${mode.wordHint}",
                        selected = lengthMode == mode,
                        onClick = { onSelectLengthMode(mode) }
                    )
                }
            }

            // 可折叠高级设置：文风去AI味 + 写前预填章名（避免写前写后重复占屏）
            val summaryStatus = buildString {
                append(if (useCraft) "原著高仿已开" else "原著高仿已关")
                if (customTitle.isNotBlank()) append(" · 预设《${customTitle.take(10)}》")
                else append(" · 写完再定章名")
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { advancedExpanded = !advancedExpanded }
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "更多设置（$summaryStatus）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = if (advancedExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (advancedExpanded) "收起更多设置" else "展开更多设置",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }

            AnimatedVisibility(visible = advancedExpanded) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "原著高仿 · 深度去 AI 味",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "复刻原著口吻与声纹，清洗套话与机械排比",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(checked = useCraft, onCheckedChange = { onToggleCraft() })
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "写前自定章节标题（可选）",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        SuggestTitleCapsuleButton(
                            label = "换拟标题",
                            suggesting = suggestingTitles,
                            onClick = onSuggestTitles
                        )
                    }

                    OutlinedTextField(
                        value = customTitle,
                        onValueChange = onCustomTitleChange,
                        placeholder = {
                            Text(
                                activeOutlineBeat?.chapterTitle?.takeIf { it.isNotBlank() }?.let { "推荐：$it" }
                                    ?: "留空则在写完后AI自动拟定或命名"
                            )
                        },
                        singleLine = true,
                        trailingIcon = if (customTitle.isNotBlank()) {
                            {
                                IconButton(onClick = { onCustomTitleChange("") }) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = "清空标题",
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        } else {
                            null
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (!titleSuggestionError.isNullOrBlank()) {
                        Text(
                            text = titleSuggestionError,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    if (recommendedTitles.isNotEmpty()) {
                        RecommendedTitleChipsRow(
                            recommendedTitles = recommendedTitles,
                            selectedTitle = customTitle,
                            activeOutlineBeatTitle = activeOutlineBeat?.chapterTitle,
                            onSelectTitle = onApplyRecommendedTitle
                        )
                    }
                }
            }

            if (streaming) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GlassCapsuleButton(
                        text = "停止生成",
                        onClick = onStop,
                        filled = false,
                        icon = Icons.Rounded.Stop,
                        state = hazeState,
                        modifier = Modifier.weight(1f)
                    )
                    GlassCapsuleButton(
                        text = "收起去阅读",
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onMinimizeToRead()
                        },
                        filled = true,
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        state = hazeState,
                        modifier = Modifier.weight(1f)
                    )
                }
                Text(
                    text = "已开启后台保活：可返回继续阅读，悬浮胶囊会实时显示字数",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else if (!finished) {
                GlassCapsuleButton(
                    text = if (workbenchMode == ContinuationWorkbenchMode.QUICK) "开始快速续写" else "按大纲开始续写",
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onGenerate()
                    },
                    filled = true,
                    icon = Icons.Rounded.AutoAwesome,
                    state = hazeState,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }

    if (retrievedTitles.isNotEmpty()) {
        LiquidGlassBox(
            modifier = Modifier.fillMaxWidth(),
            state = hazeState,
            cornerRadius = 16.dp,
            widgetSize = GlassWidgetSize.SMALL,
            sceneType = GlassSceneType.GENERAL,
            interactive = false,
            skipRenderLayer = true,
            shadowElevation = 4.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "已召回前文记忆${if (retrievedUsedEmbedding) "（语义混合）" else ""}：${retrievedTitles.joinToString("、")}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }

    error?.let {
        Text(
            text = it,
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
private fun CompactAnchorCard(
    anchorMode: AnchorChapterMode,
    latestCh: ChapterEntity?,
    currentReadingCh: ChapterEntity?,
    parent: ChapterEntity?,
    totalChapterCount: Int,
    expanded: Boolean,
    hazeState: HazeState?,
    onToggleExpanded: () -> Unit,
    onSelectLatest: () -> Unit,
    onSelectCurrent: () -> Unit,
    onOpenChapterPicker: () -> Unit
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val accentColor = MaterialTheme.colorScheme.primary
    val modeLabel = when (anchorMode) {
        AnchorChapterMode.LATEST -> "接续末章"
        AnchorChapterMode.CURRENT -> "接续当前阅读"
        AnchorChapterMode.CUSTOM -> "接续指定章"
    }

    GlassSectionCard(
        state = hazeState,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpanded),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OriginBadge(parent?.originType?.name ?: "ORIGINAL")
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "$modeLabel · ${parent?.title ?: "加载中…"}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!expanded && parent != null) {
                        val idxTag = if (totalChapterCount > 0) "#${parent.chapterIndex + 1}/$totalChapterCount · " else ""
                        Text(
                            text = "$idxTag${parent.content.replace("\n", " ").take(42)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                TextButton(
                    onClick = onToggleExpanded,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                ) {
                    Text(
                        text = if (expanded) "收起" else "切换",
                        style = MaterialTheme.typography.labelMedium,
                        color = accentColor
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AnchorChapterSelectorBar(
                        anchorMode = anchorMode,
                        latestChapter = latestCh,
                        currentReadingChapter = currentReadingCh,
                        activeChapter = parent,
                        totalChapters = totalChapterCount,
                        showActiveSummary = false,
                        onSelectLatest = onSelectLatest,
                        onSelectCurrent = onSelectCurrent,
                        onSelectCustom = onOpenChapterPicker
                    )
                    if (parent != null) {
                        Text(
                            text = parent.content.takeLast(160),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(
                            onClick = onOpenChapterPicker,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Text("从完整目录选章", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ContinuationPreviewPane(
    workbenchMode: ContinuationWorkbenchMode,
    parent: ChapterEntity?,
    activeOutlineBeat: OutlineBeat?,
    nextBeatAfterCurrent: OutlineBeat?,
    recommendedTitles: List<String>,
    suggestingTitles: Boolean,
    titleSuggestionError: String?,
    lengthMode: ContinuationLengthMode,
    streaming: Boolean,
    isThinking: Boolean,
    failedWithDraft: Boolean,
    canUndoRevision: Boolean,
    error: String?,
    streamingText: String,
    finished: Boolean,
    customTitle: String,
    hazeState: HazeState?,
    showEmptyPlaceholder: Boolean,
    onCustomTitleChange: (String) -> Unit,
    onApplyRecommendedTitle: (String) -> Unit,
    onSuggestTitles: () -> Unit,
    onStreamingTextChange: (String) -> Unit,
    onContinueGenerating: () -> Unit,
    onRegenerate: () -> Unit,
    onReviseDraft: (String) -> Unit,
    onUndoRevision: () -> Unit,
    onSaveAndContinue: () -> Unit,
    onSaveAndExit: () -> Unit,
    onAppendToParent: () -> Unit,
    onReset: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val bodyTextColor = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val accentColor = MaterialTheme.colorScheme.primary
    var isEditing by remember { mutableStateOf(false) }
    var revisePanelExpanded by remember { mutableStateOf(false) }
    var revisionInput by remember { mutableStateOf("") }

    LaunchedEffect(streaming, finished) {
        if (streaming || !finished) {
            isEditing = false
        }
        if (streaming) {
            revisePanelExpanded = false
        }
    }

    LiquidGlassBox(
        modifier = Modifier.fillMaxWidth(),
        state = hazeState,
        cornerRadius = 24.dp,
        widgetSize = GlassWidgetSize.BIG,
        sceneType = GlassSceneType.GENERAL,
        interactive = false,
        skipRenderLayer = true,
        shadowElevation = 8.dp
    ) {
        if (streamingText.isBlank() && !streaming && !finished && showEmptyPlaceholder) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 28.dp, vertical = 48.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    Icons.Rounded.EditNote,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.65f),
                    modifier = Modifier.size(48.dp)
                )
                Text(
                    text = "AI 续写实时预览区",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = bodyTextColor
                )
                Text(
                    text = if (workbenchMode == ContinuationWorkbenchMode.QUICK) {
                        "当前处于「快速续写」模式：无需大纲，写句想法（或留空）点击「开始快速续写」即可直接出稿。"
                    } else {
                        "当前处于「大纲精写」模式：可在左侧点选细纲节点或讨论剧情，生成正文将在此流式呈现并可直接编辑保存。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            val charCount = streamingText.length
            val targetChars = targetCharCountFor(lengthMode)
            val targetProgress = (charCount.toFloat() / targetChars.toFloat()).coerceIn(0f, 1f)
            val animatedProgress by animateFloatAsState(
                targetValue = targetProgress,
                label = "continuationWordProgress"
            )
            val statusText = when {
                streaming && isThinking -> "模型深度思考中…"
                streaming -> "生成中…"
                failedWithDraft -> "生成中断 · 已保留断点"
                else -> "生成完成"
            }
            val statusColor = if (failedWithDraft && !streaming) {
                MaterialTheme.colorScheme.error
            } else {
                accentColor
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (failedWithDraft && !streaming) {
                                Icons.Rounded.WarningAmber
                            } else {
                                Icons.Rounded.AutoAwesome
                            },
                            contentDescription = null,
                            tint = statusColor,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = statusColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (finished && !streaming && streamingText.isNotBlank()) {
                            TextButton(
                                onClick = { isEditing = !isEditing },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Text(
                                    text = if (isEditing) "完成编辑" else "编辑正文",
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                        if (streamingText.isNotBlank() || streaming) {
                            Text(
                                text = "${formatCharCount(charCount)} 字 / 目标约 ${formatCharCount(targetChars)} 字",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                        if (streaming) {
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .padding(start = 8.dp)
                                    .size(14.dp),
                                strokeWidth = 2.dp
                            )
                        }
                    }

                    if (streaming && isThinking && streamingText.isBlank()) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(CircleShape),
                            color = accentColor,
                            trackColor = accentColor.copy(alpha = 0.14f)
                        )
                    } else if (streamingText.isNotBlank() || streaming) {
                        LinearProgressIndicator(
                            progress = { animatedProgress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(CircleShape),
                            color = statusColor,
                            trackColor = statusColor.copy(alpha = 0.14f)
                        )
                    }
                }

                if (streaming && isThinking && streamingText.isBlank()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = accentColor.copy(alpha = if (isDark) 0.14f else 0.08f),
                        border = BorderStroke(0.65.dp, accentColor.copy(alpha = 0.24f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = accentColor
                            )
                            Text(
                                text = "模型正在深度思考剧情结构与人物动机，思考完成后将自动过滤推理标签并输出纯正文…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else if (isEditing && finished && !streaming) {
                    OutlinedTextField(
                        value = streamingText,
                        onValueChange = onStreamingTextChange,
                        label = { Text("编辑生成正文") },
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = bodyTextColor),
                        minLines = 8,
                        maxLines = 24,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else if (streamingText.isNotBlank()) {
                    SelectionContainer {
                        MarkdownText(
                            markdown = streamingText,
                            style = MaterialTheme.typography.bodyLarge,
                            color = bodyTextColor,
                            secondaryColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (finished && !streaming) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    if (failedWithDraft) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = if (isDark) 0.34f else 0.72f),
                            border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.42f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.WarningAmber,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = error?.takeIf { it.isNotBlank() }
                                            ?: "生成途中发生中断，已为你保留当前断点草稿",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                GlassCapsuleButton(
                                    text = "从断点接着写",
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        isEditing = false
                                        onContinueGenerating()
                                    },
                                    filled = true,
                                    icon = Icons.Rounded.PlayArrow,
                                    state = hazeState,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    // 1. 草稿精修条
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "草稿精修",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = bodyTextColor
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (!failedWithDraft) {
                                GlassCapsuleButton(
                                    text = "接着往下写",
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        isEditing = false
                                        onContinueGenerating()
                                    },
                                    filled = false,
                                    icon = Icons.Rounded.AutoAwesome,
                                    state = hazeState
                                )
                            }
                            GlassCapsuleButton(
                                text = "重新生成",
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    isEditing = false
                                    onRegenerate()
                                },
                                filled = false,
                                icon = Icons.Rounded.Refresh,
                                state = hazeState
                            )
                            GlassCapsuleButton(
                                text = "AI 润色微调",
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    revisePanelExpanded = !revisePanelExpanded
                                },
                                filled = revisePanelExpanded,
                                icon = Icons.Rounded.Tune,
                                state = hazeState
                            )
                            if (canUndoRevision) {
                                GlassCapsuleButton(
                                    text = "撤销回上一版",
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        isEditing = false
                                        onUndoRevision()
                                    },
                                    filled = false,
                                    icon = Icons.AutoMirrored.Rounded.Undo,
                                    state = hazeState
                                )
                            }
                        }

                        AnimatedVisibility(visible = revisePanelExpanded) {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = accentColor.copy(alpha = if (isDark) 0.12f else 0.06f),
                                border = BorderStroke(0.65.dp, accentColor.copy(alpha = 0.24f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text(
                                        text = "选择精修方向或输入自定义修改意见：",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        RevisionPresets.forEach { (label, prompt) ->
                                            val selected = revisionInput.trim() == prompt
                                            GlassFilterPill(
                                                label = label,
                                                selected = selected,
                                                onClick = {
                                                    revisionInput = if (selected) "" else prompt
                                                }
                                            )
                                        }
                                    }
                                    OutlinedTextField(
                                        value = revisionInput,
                                        onValueChange = { revisionInput = it },
                                        placeholder = { Text("输入润色要求，例如：压缩心理独白、让两人对话更有火药味…") },
                                        minLines = 2,
                                        maxLines = 4,
                                        trailingIcon = if (revisionInput.isNotBlank()) {
                                            {
                                                IconButton(onClick = { revisionInput = "" }) {
                                                    Icon(
                                                        Icons.Rounded.Close,
                                                        contentDescription = "清空精修意见",
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            }
                                        } else {
                                            null
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    GlassCapsuleButton(
                                        text = "开始 AI 润色",
                                        onClick = {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            isEditing = false
                                            revisePanelExpanded = false
                                            onReviseDraft(revisionInput)
                                        },
                                        filled = true,
                                        enabled = revisionInput.isNotBlank(),
                                        icon = Icons.Rounded.AutoAwesome,
                                        state = hazeState,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

                    // 2. 章节标题区
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "章节标题",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = bodyTextColor,
                                modifier = Modifier.weight(1f)
                            )
                            SuggestTitleCapsuleButton(
                                label = "AI 拟定标题",
                                suggesting = suggestingTitles,
                                onClick = onSuggestTitles
                            )
                        }

                        if (!titleSuggestionError.isNullOrBlank()) {
                            Text(
                                text = titleSuggestionError,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }

                        if (recommendedTitles.isNotEmpty()) {
                            RecommendedTitleChipsRow(
                                recommendedTitles = recommendedTitles,
                                selectedTitle = customTitle,
                                activeOutlineBeatTitle = activeOutlineBeat?.chapterTitle,
                                onSelectTitle = onApplyRecommendedTitle
                            )
                        }

                        OutlinedTextField(
                            value = customTitle,
                            onValueChange = onCustomTitleChange,
                            label = { Text("章节标题（可自定义，留空自动命名）") },
                            placeholder = {
                                Text(
                                    activeOutlineBeat?.chapterTitle?.takeIf { it.isNotBlank() }
                                        ?: "AI 续写 · ${parent?.title?.take(12) ?: "新章"}"
                                )
                            },
                            singleLine = true,
                            trailingIcon = if (customTitle.isNotBlank()) {
                                {
                                    IconButton(onClick = { onCustomTitleChange("") }) {
                                        Icon(
                                            Icons.Rounded.Close,
                                            contentDescription = "清空标题",
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            } else {
                                null
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    // 3. 保存操作区
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "保存已生成内容",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = bodyTextColor
                        )

                        if (nextBeatAfterCurrent != null) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.18f else 0.09f),
                                border = BorderStroke(0.65.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.AutoAwesome,
                                        contentDescription = null,
                                        tint = accentColor,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = "保存后将自动衔接下一节细纲：《${nextBeatAfterCurrent.chapterTitle}》",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Medium,
                                        color = accentColor,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            GlassCapsuleButton(
                                text = "保存并续写下一章",
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onSaveAndContinue()
                                },
                                filled = true,
                                icon = Icons.Rounded.AutoAwesome,
                                state = hazeState,
                                modifier = Modifier.weight(1.3f)
                            )
                            GlassCapsuleButton(
                                text = "保存并退出",
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onSaveAndExit()
                                },
                                filled = false,
                                state = hazeState,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            OutlinedButton(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onAppendToParent()
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text("追加到本章末", maxLines = 1) }
                            OutlinedButton(
                                onClick = onReset,
                                modifier = Modifier.weight(1f)
                            ) { Text("清空重来", maxLines = 1) }
                        }
                    }
                }
            }
        }
    }
}
