package com.novelai.assistant.ui.creation

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.novelai.assistant.data.db.CreationMessageEntity
import com.novelai.assistant.data.db.CreationMode
import com.novelai.assistant.data.db.CreationProjectEntity
import com.novelai.assistant.data.db.CreationReferenceEntity
import com.novelai.assistant.data.db.ReferenceRole
import com.novelai.assistant.data.repository.CreationRepository
import com.novelai.assistant.domain.ContinuationLengthMode
import com.novelai.assistant.domain.OutlineBeatCodec
import com.novelai.assistant.domain.StoryProposal
import com.novelai.assistant.domain.composeMultiSelectDirectionReply
import com.novelai.assistant.ui.assistant.GlassChatInputCapsule
import com.novelai.assistant.ui.components.AdaptiveGlassDialog
import com.novelai.assistant.ui.components.GlassCapsuleButton
import com.novelai.assistant.ui.components.GlassCircleButton
import com.novelai.assistant.ui.components.GlassFilterPill
import com.novelai.assistant.ui.components.GlassSceneType
import com.novelai.assistant.ui.components.GlassSectionCard
import com.novelai.assistant.ui.components.GlassWidgetSize
import com.novelai.assistant.ui.components.LiquidGlassBox
import com.novelai.assistant.ui.components.LocalAdaptiveMetrics
import com.novelai.assistant.ui.components.MarkdownText
import com.novelai.assistant.ui.components.SegmentedControl
import com.novelai.assistant.ui.components.buildMarkdownInlineAnnotatedString
import com.novelai.assistant.ui.theme.NovelColors
import dev.chrisbanes.haze.HazeState

private val CreationGenrePresets = listOf(
    "玄幻仙侠",
    "都市异能",
    "科幻悬疑",
    "轻小说日常",
    "古风权谋",
    "西幻冒险",
    "克苏鲁",
    "无限流",
    "甜宠恋爱",
    "反转脑洞"
)

/** 平板双栏布局左侧创作控制台 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CreationSidebarPane(
    viewModel: CreationViewModel,
    hazeState: HazeState?,
    bottomPadding: Dp,
    modeSwitchHeader: @Composable () -> Unit,
    onOpenReader: (bookId: String) -> Unit = {},
    onOpenContinuation: (bookId: String, chapterId: String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val projects by viewModel.projects.collectAsStateWithLifecycle()
    val currentProject by viewModel.currentProject.collectAsStateWithLifecycle()
    val references by viewModel.references.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val bookshelfBooks by viewModel.bookshelfBooks.collectAsStateWithLifecycle()
    val importingReference by viewModel.importingReference.collectAsStateWithLifecycle()
    val discussionGenerating by viewModel.discussionGenerating.collectAsStateWithLifecycle()
    val chapterGenerating by viewModel.chapterGenerating.collectAsStateWithLifecycle()
    val chapterStreamingText by viewModel.chapterStreamingText.collectAsStateWithLifecycle()
    val publishingBook by viewModel.publishingBook.collectAsStateWithLifecycle()
    val activeOutlineModelLabel by viewModel.activeOutlineModelLabel.collectAsStateWithLifecycle()
    val contextSnapshot by viewModel.contextSnapshot.collectAsStateWithLifecycle()
    val compressingMemory by viewModel.compressingMemory.collectAsStateWithLifecycle()

    var showReferenceSheet by remember { mutableStateOf(false) }
    var showOutlineDraftSheet by remember { mutableStateOf(false) }
    var showContextSheet by remember { mutableStateOf(false) }
    var outlineSheetInitialTab by remember { mutableIntStateOf(0) }
    var pendingUploadRole by remember { mutableStateOf(ReferenceRole.PLOT_MATERIAL) }
    var renamingProject by remember { mutableStateOf<CreationProjectEntity?>(null) }

    val fileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        viewModel.importReferenceFile(uri, pendingUploadRole)
    }

    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val haptics = LocalHapticFeedback.current
    val enabledRefs = references.count { it.enabled }
    val activeMode = currentProject?.mode ?: CreationMode.CO_CREATE
    val beatsCount = remember(currentProject?.upcomingPlan) {
        OutlineBeatCodec.parseBeats(currentProject?.upcomingPlan.orEmpty()).size
    }

    Column(
        modifier = modifier.padding(bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        modeSwitchHeader()

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "AI 创作工坊",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "共创讨论 · 剧情提案 · 自由开书",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            GlassCircleButton(
                icon = Icons.Rounded.Add,
                contentDescription = "新建创作项目",
                onClick = { viewModel.createNewProject(activeMode) },
                size = 38.dp,
                state = hazeState
            )
        }

        // 参考资料 & 大纲工作区快捷卡片
        GlassSectionCard(
            title = "创作资产与大纲",
            state = hazeState,
            contentPadding = PaddingValues(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GlassCapsuleButton(
                        text = "参考资料 ($enabledRefs)",
                        onClick = { showReferenceSheet = true },
                        filled = false,
                        icon = Icons.Rounded.Description,
                        state = hazeState,
                        modifier = Modifier.weight(1f)
                    )
                    GlassCapsuleButton(
                        text = if (currentProject?.firstChapterDraft?.isNotBlank() == true) "大纲·正文" else "大纲 ($beatsCount)",
                        onClick = {
                            outlineSheetInitialTab = if (currentProject?.firstChapterDraft?.isNotBlank() == true) 1 else 0
                            showOutlineDraftSheet = true
                        },
                        filled = true,
                        icon = Icons.Rounded.EditNote,
                        state = hazeState,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (activeMode == CreationMode.CO_CREATE && messages.isNotEmpty()) {
                    GlassCapsuleButton(
                        text = "整理定稿书名与双层大纲",
                        onClick = { viewModel.synthesizeOutline() },
                        filled = false,
                        enabled = !discussionGenerating,
                        icon = Icons.Rounded.AutoAwesome,
                        state = hazeState,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                GlassCapsuleButton(
                    text = "上下文与记忆 (${contextSnapshot.includedRecentMessages}/${contextSnapshot.totalMessages})",
                    onClick = { showContextSheet = true },
                    filled = false,
                    icon = Icons.Rounded.History,
                    state = hazeState,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // 多项目管理列表
        GlassSectionCard(
            title = "创作项目 (${projects.size})",
            state = hazeState,
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(8.dp)
        ) {
            if (projects.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "点击右上角 + 或直接开聊创建项目",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(projects, key = { it.id }) { project ->
                        val selected = project.id == currentProject?.id
                        val cardBg = if (selected) {
                            MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.24f else 0.14f)
                        } else {
                            Color.Transparent
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(cardBg)
                                .then(
                                    if (selected) {
                                        Modifier.border(
                                            1.dp,
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.55f),
                                            RoundedCornerShape(14.dp)
                                        )
                                    } else {
                                        Modifier
                                    }
                                )
                                .clickable {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.selectProject(project.id)
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = project.title.ifBlank {
                                        project.themePrompt.take(16).ifBlank { "未命名创作项目" }
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = buildString {
                                        append(
                                            when (project.mode) {
                                                CreationMode.CO_CREATE -> "共创讨论"
                                                CreationMode.AI_PROPOSAL -> "AI 提案"
                                                CreationMode.FREE_THEME -> "主题直写"
                                            }
                                        )
                                        if (!project.linkedBookId.isNullOrBlank()) append(" · 已入书架")
                                        else if (project.firstChapterDraft.isNotBlank()) append(" · 已写第1章")
                                        else if (project.masterOutline.isNotBlank()) append(" · 已定纲")
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(
                                onClick = { renamingProject = project },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.Edit,
                                    contentDescription = "重命名项目",
                                    tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                            if (selected && projects.size > 1) {
                                IconButton(
                                    onClick = { viewModel.deleteProject(project.id) },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.DeleteOutline,
                                        contentDescription = "删除项目",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    renamingProject?.let { target ->
        CreationRenameProjectDialog(
            initialTitle = target.title.ifBlank { target.themePrompt.take(14) },
            isLinkedToBookshelf = !target.linkedBookId.isNullOrBlank(),
            onConfirm = { newTitle ->
                renamingProject = null
                viewModel.renameProject(target.id, newTitle)
            },
            onDismiss = { renamingProject = null }
        )
    }

    if (showReferenceSheet) {
        ReferenceManagerSheet(
            references = references,
            bookshelfBooks = bookshelfBooks,
            importing = importingReference,
            onPickFile = { role ->
                pendingUploadRole = role
                fileLauncher.launch(arrayOf("*/*"))
            },
            onAddManual = { name, content, role -> viewModel.addManualReference(name, content, role) },
            onImportBook = { bookId, scope, role -> viewModel.importBookReference(bookId, scope, role) },
            onToggleEnabled = { viewModel.toggleReferenceEnabled(it) },
            onCycleRole = { viewModel.cycleReferenceRole(it) },
            onDeleteReference = { viewModel.deleteReference(it) },
            onDismiss = { showReferenceSheet = false }
        )
    }

    if (showOutlineDraftSheet && currentProject != null) {
        CreationOutlineAndDraftSheet(
            project = currentProject!!,
            chapterStreamingText = chapterStreamingText,
            chapterGenerating = chapterGenerating,
            publishingBook = publishingBook,
            initialTab = outlineSheetInitialTab,
            onSaveOutline = { t, m, u -> viewModel.saveManualOutline(t, m, u) },
            onSaveDraft = { t, c -> viewModel.updateFirstChapterDraft(t, c) },
            onSelectLengthMode = { viewModel.updateLengthMode(it) },
            onGenerateFirstChapter = { viewModel.generateFirstChapter(it) },
            onStopGenerating = { viewModel.stopAllGeneration() },
            onPublishAndOpenReader = {
                viewModel.publishToBookshelf { target ->
                    showOutlineDraftSheet = false
                    onOpenReader(target.bookId)
                }
            },
            onPublishAndOpenContinuation = {
                viewModel.publishToBookshelf { target ->
                    showOutlineDraftSheet = false
                    onOpenContinuation(target.bookId, target.firstChapterId)
                }
            },
            onDismiss = { showOutlineDraftSheet = false }
        )
    }

    if (showContextSheet) {
        CreationContextInspectorSheet(
            project = currentProject,
            snapshot = contextSnapshot,
            modelLabel = activeOutlineModelLabel,
            compressingMemory = compressingMemory,
            onUpdateWindowLimit = { viewModel.updateContextWindowMessages(it) },
            onUpdateSummary = { viewModel.updateConversationSummaryManual(it) },
            onCompressNow = { viewModel.compressEarlierHistoryNow(silent = false) },
            onOpenReferences = { showReferenceSheet = true },
            onOpenOutline = {
                outlineSheetInitialTab = 0
                showOutlineDraftSheet = true
            },
            onDismiss = { showContextSheet = false }
        )
    }
}

/**
 * 从零创作主工作区：支持手机紧凑单栏（含顶部项目与资料条）和平板右侧主栏。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CreationStudioPane(
    viewModel: CreationViewModel,
    twoPane: Boolean,
    horizontalPadding: Dp,
    inputBottomPadding: Dp,
    hazeState: HazeState?,
    onOpenReader: (bookId: String) -> Unit,
    onOpenContinuation: (bookId: String, chapterId: String) -> Unit,
    modifier: Modifier = Modifier
) {
    val projects by viewModel.projects.collectAsStateWithLifecycle()
    val currentProject by viewModel.currentProject.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val references by viewModel.references.collectAsStateWithLifecycle()
    val bookshelfBooks by viewModel.bookshelfBooks.collectAsStateWithLifecycle()
    val activeOutlineModelLabel by viewModel.activeOutlineModelLabel.collectAsStateWithLifecycle()
    val discussionStreamingText by viewModel.discussionStreamingText.collectAsStateWithLifecycle()
    val discussionGenerating by viewModel.discussionGenerating.collectAsStateWithLifecycle()
    val chapterStreamingText by viewModel.chapterStreamingText.collectAsStateWithLifecycle()
    val chapterGenerating by viewModel.chapterGenerating.collectAsStateWithLifecycle()
    val autoPipelineStage by viewModel.autoPipelineStage.collectAsStateWithLifecycle()
    val importingReference by viewModel.importingReference.collectAsStateWithLifecycle()
    val publishingBook by viewModel.publishingBook.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val statusMessage by viewModel.statusMessage.collectAsStateWithLifecycle()
    val contextSnapshot by viewModel.contextSnapshot.collectAsStateWithLifecycle()
    val compressingMemory by viewModel.compressingMemory.collectAsStateWithLifecycle()

    val haptics = LocalHapticFeedback.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryText = if (isDark) Color(0xFFB5B5C2) else MaterialTheme.colorScheme.onSurfaceVariant
    val accentColor = MaterialTheme.colorScheme.primary

    var input by remember { mutableStateOf("") }
    var selectedDirections by remember { mutableStateOf<List<String>>(emptyList()) }
    var showProjectSheet by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var showReferenceSheet by remember { mutableStateOf(false) }
    var showOutlineDraftSheet by remember { mutableStateOf(false) }
    var showContextSheet by remember { mutableStateOf(false) }
    var showWorkbenchHubSheet by remember { mutableStateOf(false) }
    var showQuickActionsDrawer by remember { mutableStateOf(false) }
    var outlineSheetInitialTab by remember { mutableIntStateOf(0) }
    var confirmClearMessages by remember { mutableStateOf(false) }
    var pendingUploadRole by remember { mutableStateOf(ReferenceRole.PLOT_MATERIAL) }

    val listState = rememberLazyListState()
    val activeMode = currentProject?.mode ?: CreationMode.CO_CREATE
    val enabledRefs = references.filter { it.enabled }
    val beatsCount = remember(currentProject?.upcomingPlan) {
        OutlineBeatCodec.parseBeats(currentProject?.upcomingPlan.orEmpty()).size
    }

    LaunchedEffect(currentProject?.id, messages.lastOrNull()?.id) {
        selectedDirections = emptyList()
    }

    val fileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        viewModel.importReferenceFile(uri, pendingUploadRole)
    }

    LaunchedEffect(messages.size, discussionStreamingText, discussionGenerating) {
        val count = messages.size + (if (discussionGenerating || discussionStreamingText.isNotBlank()) 1 else 0)
        if (count > 0) {
            listState.animateScrollToItem((count - 1).coerceAtLeast(0))
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // 顶部项目信息与工具条：手机单栏极简压缩为 1 行（项目 + 上下文记忆微胶囊 + 工作台抽屉），平板保留完整控制
        val headerPad = if (twoPane) 0.dp else horizontalPadding
        val projectTitleDisplay = currentProject?.title?.ifBlank {
            currentProject?.themePrompt?.take(16)?.ifBlank { "未命名创作项目" }
        } ?: "未命名创作项目"
        val compactStageNum = when {
            !currentProject?.linkedBookId.isNullOrBlank() || currentProject?.firstChapterDraft?.isNotBlank() == true -> 4
            currentProject?.masterOutline?.isNotBlank() == true || currentProject?.upcomingPlan?.isNotBlank() == true -> 3
            enabledRefs.isNotEmpty() || messages.isNotEmpty() || currentProject?.themePrompt?.isNotBlank() == true -> 2
            else -> 1
        }
        val modeShortLabel = when (activeMode) {
            CreationMode.CO_CREATE -> "共创"
            CreationMode.AI_PROPOSAL -> "提案"
            CreationMode.FREE_THEME -> "直写"
        }

        LiquidGlassBox(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = headerPad)
                .padding(bottom = 6.dp),
            state = hazeState,
            cornerRadius = if (twoPane) 20.dp else 16.dp,
            widgetSize = GlassWidgetSize.SMALL,
            sceneType = GlassSceneType.GENERAL,
            interactive = false,
            skipRenderLayer = true,
            shadowElevation = if (twoPane) 4.dp else 2.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (twoPane) 12.dp else 10.dp, vertical = if (twoPane) 8.dp else 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { showProjectSheet = true }
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Icon(
                        Icons.Rounded.FolderOpen,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(17.dp)
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = projectTitleDisplay,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = primaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (twoPane) {
                                buildString {
                                    append("模型：$activeOutlineModelLabel")
                                    if (beatsCount > 0) append(" · 细纲 $beatsCount 章")
                                    if (currentProject?.firstChapterDraft?.isNotBlank() == true) {
                                        append(" · 正文 ${currentProject!!.firstChapterDraft.length} 字")
                                    }
                                }
                            } else {
                                buildString {
                                    append("$modeShortLabel · 步$compactStageNum/4")
                                    if (enabledRefs.isNotEmpty()) append(" · 资料${enabledRefs.size}")
                                    if (beatsCount > 0) append(" · 细纲${beatsCount}章")
                                }
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = secondaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // 透明上下文胶囊：随时点击查看本轮发送了多少设定、摘要与近况原话
                Surface(
                    shape = CircleShape,
                    color = when {
                        contextSnapshot.hasNeedsCompression -> MaterialTheme.colorScheme.error.copy(alpha = if (isDark) 0.24f else 0.14f)
                        contextSnapshot.summaryChars > 0 -> NovelColors.Mint.copy(alpha = if (isDark) 0.20f else 0.14f)
                        else -> MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.18f else 0.10f)
                    },
                    border = BorderStroke(
                        0.6.dp,
                        if (contextSnapshot.hasNeedsCompression) {
                            MaterialTheme.colorScheme.error.copy(alpha = 0.45f)
                        } else {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                        }
                    ),
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        showContextSheet = true
                    }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            Icons.Rounded.History,
                            contentDescription = "上下文与记忆",
                            tint = if (contextSnapshot.hasNeedsCompression) MaterialTheme.colorScheme.error else accentColor,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = "${contextSnapshot.includedRecentMessages}/${contextSnapshot.windowLimit}" +
                                if (contextSnapshot.summaryChars > 0) "·忆" else "",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = if (contextSnapshot.hasNeedsCompression) MaterialTheme.colorScheme.error else primaryText,
                            maxLines = 1
                        )
                    }
                }

                if (twoPane) {
                    IconButton(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            showRenameDialog = true
                        },
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.18f else 0.11f))
                    ) {
                        Icon(
                            Icons.Rounded.Edit,
                            contentDescription = "重命名项目",
                            tint = accentColor,
                            modifier = Modifier.size(15.dp)
                        )
                    }

                    GlassFilterPill(
                        label = "资料 ${enabledRefs.size}",
                        selected = enabledRefs.isNotEmpty(),
                        onClick = { showReferenceSheet = true }
                    )
                    GlassFilterPill(
                        label = if (currentProject?.firstChapterDraft?.isNotBlank() == true) "大纲·正文" else "大纲/写章",
                        selected = currentProject?.masterOutline?.isNotBlank() == true ||
                            currentProject?.firstChapterDraft?.isNotBlank() == true,
                        onClick = {
                            outlineSheetInitialTab = if (currentProject?.firstChapterDraft?.isNotBlank() == true) 1 else 0
                            showOutlineDraftSheet = true
                        }
                    )
                    if (messages.isNotEmpty() && activeMode != CreationMode.FREE_THEME) {
                        IconButton(
                            onClick = { confirmClearMessages = true },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                contentDescription = "清空对话",
                                tint = secondaryText,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                } else {
                    GlassCircleButton(
                        icon = Icons.Rounded.Tune,
                        contentDescription = "打开创作工作台（切换模式、向导、资料、大纲）",
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            showWorkbenchHubSheet = true
                        },
                        size = 34.dp,
                        state = null,
                        tint = accentColor
                    )
                }
            }
        }

        if (twoPane) {
            // 平板宽屏保留常驻 4 步向导与模式切换，手机端已整合进「工作台」与上下文弹窗释放主屏高度
            CreationWizardStepper(
                project = currentProject,
                hasMessages = messages.isNotEmpty(),
                enabledRefCount = enabledRefs.size,
                activeMode = activeMode,
                isBusy = discussionGenerating || chapterGenerating || publishingBook,
                hazeState = hazeState,
                onStepIdeationClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    showReferenceSheet = true
                },
                onStepOutlineClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    val hasOutline = currentProject?.masterOutline?.isNotBlank() == true ||
                        currentProject?.upcomingPlan?.isNotBlank() == true
                    if (!hasOutline && activeMode == CreationMode.CO_CREATE && messages.isNotEmpty() && !discussionGenerating) {
                        viewModel.synthesizeOutline()
                    } else {
                        outlineSheetInitialTab = 0
                        showOutlineDraftSheet = true
                    }
                },
                onStepFirstChapterClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    outlineSheetInitialTab = 1
                    showOutlineDraftSheet = true
                },
                onStepPublishClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    val hasDraft = currentProject?.firstChapterDraft?.isNotBlank() == true
                    if (hasDraft && !publishingBook && !chapterGenerating) {
                        viewModel.publishToBookshelf { target ->
                            onOpenContinuation(target.bookId, target.firstChapterId)
                        }
                    } else {
                        outlineSheetInitialTab = 1
                        showOutlineDraftSheet = true
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = headerPad)
                    .padding(bottom = 8.dp)
            )

            SegmentedControl(
                options = CreationMode.entries,
                selected = activeMode,
                labelOf = { mode ->
                    when (mode) {
                        CreationMode.CO_CREATE -> "共创讨论"
                        CreationMode.AI_PROPOSAL -> "AI 提案"
                        CreationMode.FREE_THEME -> "主题直写"
                    }
                },
                onSelect = { viewModel.updateMode(it) },
                modifier = Modifier
                    .padding(horizontal = headerPad)
                    .padding(bottom = 8.dp)
            )
        }

        statusMessage?.let { msg ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = NovelColors.Mint.copy(alpha = if (isDark) 0.18f else 0.13f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = headerPad)
                    .padding(bottom = 6.dp)
                    .clickable { viewModel.dismissStatusMessage() }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        Icons.Rounded.Check,
                        contentDescription = null,
                        tint = if (isDark) NovelColors.Mint else Color(0xFF007E77),
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.labelMedium,
                        color = primaryText,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        if (activeMode == CreationMode.FREE_THEME) {
            FreeThemeStudioContent(
                project = currentProject,
                references = enabledRefs,
                discussionGenerating = discussionGenerating,
                chapterGenerating = chapterGenerating,
                discussionStreamingText = discussionStreamingText,
                chapterStreamingText = chapterStreamingText,
                autoPipelineStage = autoPipelineStage,
                publishingBook = publishingBook,
                horizontalPadding = headerPad,
                bottomPadding = inputBottomPadding,
                onSaveMeta = { theme, tags -> viewModel.updateThemeAndGenres(theme, tags) },
                onSelectLengthMode = { viewModel.updateLengthMode(it) },
                onOpenReferences = { showReferenceSheet = true },
                onRunFreeCreate = { theme, tags, autoWrite, preferredTitle ->
                    viewModel.runFreeThemeCreate(theme, tags, autoWrite, preferredTitle)
                },
                onStop = { viewModel.stopAllGeneration() },
                onOpenOutlineSheet = { tab ->
                    outlineSheetInitialTab = tab
                    showOutlineDraftSheet = true
                },
                onPublishAndRead = {
                    viewModel.publishToBookshelf { target ->
                        onOpenReader(target.bookId)
                    }
                },
                onPublishAndContinue = {
                    viewModel.publishToBookshelf { target ->
                        onOpenContinuation(target.bookId, target.firstChapterId)
                    }
                },
                modifier = Modifier.weight(1f)
            )
        } else {
            // 共创讨论 / AI 提案 对话流
            CreationChatList(
                mode = activeMode,
                project = currentProject,
                messages = messages,
                references = enabledRefs,
                streamingText = discussionStreamingText,
                generating = discussionGenerating,
                listState = listState,
                horizontalPadding = headerPad,
                maxBubbleWidth = if (twoPane) 560.dp else 340.dp,
                selectedDirections = selectedDirections,
                decodeQuickOptions = viewModel::decodeQuickOptions,
                decodeProposals = viewModel::decodeProposals,
                onStarterPrompt = { prompt ->
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    viewModel.sendDiscussion(prompt)
                },
                onRequestProposals = { hint ->
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    viewModel.requestProposals(hint)
                },
                onToggleDirection = { dir ->
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    selectedDirections = if (dir in selectedDirections) {
                        selectedDirections - dir
                    } else {
                        selectedDirections + dir
                    }
                },
                onAdoptProposal = { proposal, buildOutline ->
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    viewModel.adoptProposal(proposal, buildOutline)
                },
                onAdoptOutline = { msg ->
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    viewModel.adoptOutlineFromMessage(
                        title = msg.proposedTitle,
                        masterOutline = msg.proposedMasterOutline,
                        upcomingPlan = msg.proposedUpcomingPlan
                    )
                },
                onAdoptAndWriteFirstChapter = { msg ->
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    viewModel.adoptOutlineFromMessage(
                        title = msg.proposedTitle,
                        masterOutline = msg.proposedMasterOutline,
                        upcomingPlan = msg.proposedUpcomingPlan
                    )
                    outlineSheetInitialTab = 1
                    showOutlineDraftSheet = true
                    viewModel.generateFirstChapter()
                },
                onOpenReferences = { showReferenceSheet = true },
                onSynthesizeOutline = { viewModel.synthesizeOutline() },
                onOpenOutlineSheet = { tab ->
                    outlineSheetInitialTab = tab
                    showOutlineDraftSheet = true
                },
                onPublishAndRead = {
                    viewModel.publishToBookshelf { target ->
                        onOpenReader(target.bookId)
                    }
                },
                onPublishAndContinue = {
                    viewModel.publishToBookshelf { target ->
                        onOpenContinuation(target.bookId, target.firstChapterId)
                    }
                },
                modifier = Modifier.weight(1f)
            )
        }

        error?.let { err ->
            Text(
                text = err,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .padding(horizontal = headerPad.coerceAtLeast(14.dp), vertical = 4.dp)
                    .clickable { viewModel.dismissError() }
            )
        }

        if (activeMode != CreationMode.FREE_THEME) {
            val bottomPad = if (twoPane) 0.dp else 14.dp
            // 1. 多选待发送提示条（勾选 1 项及以上走向/问题选项时才出现）
            AnimatedVisibility(visible = selectedDirections.isNotEmpty() && !discussionGenerating) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = bottomPad)
                        .padding(bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.22f else 0.12f),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = "已勾选 ${selectedDirections.size} 项（可直接发送或输入补充）",
                            style = MaterialTheme.typography.labelSmall,
                            color = accentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
                        )
                    }
                    TextButton(
                        onClick = { selectedDirections = emptyList() },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                    ) {
                        Text("清空", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            // 2. 折叠式快捷工具抽屉：默认收起不占屏，平板或点击 + 号时展开
            AnimatedVisibility(visible = twoPane || showQuickActionsDrawer) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = bottomPad)
                        .padding(bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GlassFilterPill(
                        label = "参考资料(${enabledRefs.size})",
                        selected = enabledRefs.isNotEmpty(),
                        onClick = {
                            showQuickActionsDrawer = false
                            showReferenceSheet = true
                        }
                    )
                    if (activeMode == CreationMode.AI_PROPOSAL) {
                        GlassFilterPill(
                            label = "换一批 3 套剧情走向",
                            selected = true,
                            onClick = {
                                showQuickActionsDrawer = false
                                if (!discussionGenerating) {
                                    val combined = composeMultiSelectDirectionReply(selectedDirections, input)
                                    selectedDirections = emptyList()
                                    if (combined.isNotBlank()) input = ""
                                    viewModel.requestProposals(combined)
                                }
                            }
                        )
                    } else {
                        GlassFilterPill(
                            label = "整理定稿大纲",
                            selected = messages.isNotEmpty(),
                            onClick = {
                                showQuickActionsDrawer = false
                                if (!discussionGenerating) viewModel.synthesizeOutline()
                            }
                        )
                        GlassFilterPill(
                            label = "帮我想 3 个走向",
                            selected = false,
                            onClick = {
                                showQuickActionsDrawer = false
                                if (!discussionGenerating) {
                                    val combined = composeMultiSelectDirectionReply(selectedDirections, input)
                                    selectedDirections = emptyList()
                                    if (combined.isNotBlank()) input = ""
                                    viewModel.requestProposals(combined)
                                }
                            }
                        )
                    }
                    if (!twoPane) {
                        GlassFilterPill(
                            label = if (currentProject?.firstChapterDraft?.isNotBlank() == true) "大纲·正文" else "大纲/写章",
                            selected = false,
                            onClick = {
                                showQuickActionsDrawer = false
                                outlineSheetInitialTab = if (currentProject?.firstChapterDraft?.isNotBlank() == true) 1 else 0
                                showOutlineDraftSheet = true
                            }
                        )
                        GlassFilterPill(
                            label = "工作台",
                            selected = false,
                            onClick = {
                                showQuickActionsDrawer = false
                                showWorkbenchHubSheet = true
                            }
                        )
                    }
                }
            }

            val canSendCombined = input.isNotBlank() ||
                selectedDirections.isNotEmpty() ||
                activeMode == CreationMode.AI_PROPOSAL
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = bottomPad)
                    .padding(bottom = inputBottomPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GlassCircleButton(
                    icon = if (!twoPane && showQuickActionsDrawer) Icons.Rounded.Close else if (twoPane) Icons.Rounded.AttachFile else Icons.Rounded.Add,
                    contentDescription = if (twoPane) "上传参考资料" else "展开创作快捷操作",
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        if (twoPane) {
                            showReferenceSheet = true
                        } else {
                            showQuickActionsDrawer = !showQuickActionsDrawer
                        }
                    },
                    size = 44.dp,
                    state = hazeState
                )
                GlassChatInputCapsule(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = when {
                        discussionGenerating -> "AI 正在构思创作方案…"
                        selectedDirections.isNotEmpty() -> "补充想法，或直接点发送已选 ${selectedDirections.size} 项…"
                        activeMode == CreationMode.AI_PROPOSAL -> "输入补充偏好（留空也可直接让 AI 提案）…"
                        else -> "输入脑洞、回复问题，或勾选上方选项一并发送…"
                    },
                    generating = discussionGenerating,
                    canSend = canSendCombined,
                    onSend = {
                        val combined = composeMultiSelectDirectionReply(selectedDirections, input)
                        input = ""
                        selectedDirections = emptyList()
                        showQuickActionsDrawer = false
                        if (activeMode == CreationMode.AI_PROPOSAL) {
                            viewModel.requestProposals(combined)
                        } else if (combined.isNotBlank()) {
                            viewModel.sendDiscussion(combined)
                        }
                    },
                    onStop = { viewModel.stopAllGeneration() },
                    hazeState = hazeState,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }

    if (showRenameDialog) {
        CreationRenameProjectDialog(
            initialTitle = currentProject?.title?.ifBlank {
                currentProject?.themePrompt?.take(14).orEmpty()
            }.orEmpty(),
            isLinkedToBookshelf = !currentProject?.linkedBookId.isNullOrBlank(),
            onConfirm = { newTitle ->
                showRenameDialog = false
                viewModel.updateTitle(newTitle)
            },
            onDismiss = { showRenameDialog = false }
        )
    }

    if (showProjectSheet) {
        CreationProjectListSheet(
            projects = projects,
            currentProjectId = currentProject?.id.orEmpty(),
            onSelectProject = { viewModel.selectProject(it) },
            onCreateProject = { viewModel.createNewProject(activeMode) },
            onRenameProject = { id, newTitle -> viewModel.renameProject(id, newTitle) },
            onDeleteProject = { viewModel.deleteProject(it) },
            onDismiss = { showProjectSheet = false }
        )
    }

    if (showReferenceSheet) {
        ReferenceManagerSheet(
            references = references,
            bookshelfBooks = bookshelfBooks,
            importing = importingReference,
            onPickFile = { role ->
                pendingUploadRole = role
                fileLauncher.launch(arrayOf("*/*"))
            },
            onAddManual = { name, content, role -> viewModel.addManualReference(name, content, role) },
            onImportBook = { bookId, scope, role -> viewModel.importBookReference(bookId, scope, role) },
            onToggleEnabled = { viewModel.toggleReferenceEnabled(it) },
            onCycleRole = { viewModel.cycleReferenceRole(it) },
            onDeleteReference = { viewModel.deleteReference(it) },
            onDismiss = { showReferenceSheet = false }
        )
    }

    if (showOutlineDraftSheet && currentProject != null) {
        CreationOutlineAndDraftSheet(
            project = currentProject!!,
            chapterStreamingText = chapterStreamingText,
            chapterGenerating = chapterGenerating,
            publishingBook = publishingBook,
            initialTab = outlineSheetInitialTab,
            onSaveOutline = { t, m, u -> viewModel.saveManualOutline(t, m, u) },
            onSaveDraft = { t, c -> viewModel.updateFirstChapterDraft(t, c) },
            onSelectLengthMode = { viewModel.updateLengthMode(it) },
            onGenerateFirstChapter = { viewModel.generateFirstChapter(it) },
            onStopGenerating = { viewModel.stopAllGeneration() },
            onPublishAndOpenReader = {
                viewModel.publishToBookshelf { target ->
                    showOutlineDraftSheet = false
                    onOpenReader(target.bookId)
                }
            },
            onPublishAndOpenContinuation = {
                viewModel.publishToBookshelf { target ->
                    showOutlineDraftSheet = false
                    onOpenContinuation(target.bookId, target.firstChapterId)
                }
            },
            onDismiss = { showOutlineDraftSheet = false }
        )
    }

    if (showContextSheet) {
        CreationContextInspectorSheet(
            project = currentProject,
            snapshot = contextSnapshot,
            modelLabel = activeOutlineModelLabel,
            compressingMemory = compressingMemory,
            onUpdateWindowLimit = { viewModel.updateContextWindowMessages(it) },
            onUpdateSummary = { viewModel.updateConversationSummaryManual(it) },
            onCompressNow = { viewModel.compressEarlierHistoryNow(silent = false) },
            onOpenReferences = { showReferenceSheet = true },
            onOpenOutline = {
                outlineSheetInitialTab = 0
                showOutlineDraftSheet = true
            },
            onDismiss = { showContextSheet = false }
        )
    }

    if (showWorkbenchHubSheet) {
        CreationWorkbenchHubSheet(
            project = currentProject,
            activeMode = activeMode,
            enabledRefCount = enabledRefs.size,
            beatsCount = beatsCount,
            hasMessages = messages.isNotEmpty(),
            discussionGenerating = discussionGenerating,
            chapterGenerating = chapterGenerating,
            publishingBook = publishingBook,
            onSelectMode = { viewModel.updateMode(it) },
            onOpenProjectList = { showProjectSheet = true },
            onRenameProject = { showRenameDialog = true },
            onCreateNewProject = { viewModel.createNewProject(activeMode) },
            onOpenReferences = { showReferenceSheet = true },
            onOpenOutlineTab = { tab ->
                outlineSheetInitialTab = tab
                showOutlineDraftSheet = true
            },
            onSynthesizeOutline = { viewModel.synthesizeOutline() },
            onPublishAndOpenContinuation = {
                viewModel.publishToBookshelf { target ->
                    onOpenContinuation(target.bookId, target.firstChapterId)
                }
            },
            onClearMessages = { confirmClearMessages = true },
            onDismiss = { showWorkbenchHubSheet = false }
        )
    }

    if (confirmClearMessages) {
        AdaptiveGlassDialog(
            onDismissRequest = { confirmClearMessages = false }
        ) {
            Text(
                text = "清空当前创作讨论？",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = primaryText
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "只会清空当前项目的对话消息，已采纳的大纲、参考资料和第一章草稿会保留。",
                style = MaterialTheme.typography.bodyMedium,
                color = secondaryText
            )
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
            ) {
                TextButton(onClick = { confirmClearMessages = false }) { Text("取消") }
                TextButton(onClick = {
                    confirmClearMessages = false
                    viewModel.clearDiscussionMessages()
                }) {
                    Text("清空", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
internal fun CreationWizardStepper(
    project: CreationProjectEntity?,
    hasMessages: Boolean,
    enabledRefCount: Int,
    activeMode: CreationMode,
    isBusy: Boolean,
    hazeState: HazeState?,
    onStepIdeationClick: () -> Unit,
    onStepOutlineClick: () -> Unit,
    onStepFirstChapterClick: () -> Unit,
    onStepPublishClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryText = if (isDark) Color(0xFFB5B5C2) else MaterialTheme.colorScheme.onSurfaceVariant
    val accentColor = MaterialTheme.colorScheme.primary
    val doneMint = if (isDark) NovelColors.Mint else Color(0xFF007E77)

    val hasIdeaInput = enabledRefCount > 0 ||
        hasMessages ||
        project?.themePrompt?.isNotBlank() == true ||
        project?.genreTags?.isNotBlank() == true
    val hasOutline = project?.masterOutline?.isNotBlank() == true ||
        project?.upcomingPlan?.isNotBlank() == true
    val hasDraft = project?.firstChapterDraft?.isNotBlank() == true
    val isPublished = !project?.linkedBookId.isNullOrBlank()

    val currentStepIndex = when {
        isPublished -> 3
        hasDraft -> 3
        hasOutline -> 2
        hasIdeaInput -> 1
        else -> 0
    }
    val stepCompleted = listOf(
        hasIdeaInput || hasOutline || hasDraft || isPublished,
        hasOutline || hasDraft || isPublished,
        hasDraft || isPublished,
        isPublished
    )
    val stepTitles = listOf("1. 构思/资料", "2. 敲定大纲", "3. 写第一章", "4. 入书架续写")
    val stepActions = listOf(
        onStepIdeationClick,
        onStepOutlineClick,
        onStepFirstChapterClick,
        onStepPublishClick
    )

    val (nextHint, nextAction) = when {
        isPublished -> "已同步至书架 · 点击继续连载第 2 章" to onStepPublishClick
        hasDraft -> "第一章已就绪 · 点击「入书架续写」开启后续连载" to onStepPublishClick
        hasOutline -> "大纲已就绪 · 点击「写第一章」生成黄金开篇" to onStepFirstChapterClick
        hasIdeaInput && activeMode == CreationMode.CO_CREATE && hasMessages ->
            "已积累讨论思路 · 点击「敲定大纲」汇总定稿" to onStepOutlineClick
        hasIdeaInput -> "已有灵感底稿 · 点击「敲定大纲」生成或编辑双层大纲" to onStepOutlineClick
        else -> "先发一句话脑洞，或点「构思/资料」挂载参考设定" to onStepIdeationClick
    }

    LiquidGlassBox(
        modifier = modifier,
        state = hazeState,
        cornerRadius = 16.dp,
        widgetSize = GlassWidgetSize.SMALL,
        sceneType = GlassSceneType.GENERAL,
        interactive = false,
        skipRenderLayer = true,
        shadowElevation = 2.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                stepTitles.forEachIndexed { idx, label ->
                    val isDone = stepCompleted[idx]
                    val isCurrent = idx == currentStepIndex && !(idx == 3 && isPublished)
                    val chipBg = when {
                        isCurrent -> accentColor.copy(alpha = if (isDark) 0.24f else 0.14f)
                        isDone -> NovelColors.Mint.copy(alpha = if (isDark) 0.18f else 0.12f)
                        else -> if (isDark) Color.White.copy(alpha = 0.05f) else Color.Black.copy(alpha = 0.04f)
                    }
                    val chipBorder = when {
                        isCurrent -> accentColor.copy(alpha = 0.68f)
                        isDone -> doneMint.copy(alpha = 0.36f)
                        else -> Color.Transparent
                    }
                    val chipTextColor = when {
                        isCurrent -> accentColor
                        isDone -> doneMint
                        else -> secondaryText
                    }
                    Surface(
                        shape = CircleShape,
                        color = chipBg,
                        border = BorderStroke(0.8.dp, chipBorder),
                        onClick = stepActions[idx]
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (isDone && !isCurrent) {
                                Icon(
                                    Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = doneMint,
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (isCurrent || isDone) FontWeight.SemiBold else FontWeight.Normal,
                                color = chipTextColor,
                                maxLines = 1
                            )
                        }
                    }
                    if (idx < stepTitles.lastIndex) {
                        Text(
                            text = "→",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (stepCompleted[idx]) doneMint.copy(alpha = 0.7f) else secondaryText.copy(alpha = 0.45f)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = !isBusy) { nextAction() }
                    .padding(horizontal = 4.dp, vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(12.dp)
                )
                Text(
                    text = nextHint,
                    style = MaterialTheme.typography.labelSmall,
                    color = primaryText.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = if (isBusy) "处理中…" else "前往 ›",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = accentColor
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CreationChatList(
    mode: CreationMode,
    project: CreationProjectEntity?,
    messages: List<CreationMessageEntity>,
    references: List<CreationReferenceEntity>,
    streamingText: String,
    generating: Boolean,
    listState: LazyListState,
    horizontalPadding: Dp,
    maxBubbleWidth: Dp,
    selectedDirections: List<String>,
    decodeQuickOptions: (String) -> List<String>,
    decodeProposals: (String) -> List<StoryProposal>,
    onStarterPrompt: (String) -> Unit,
    onRequestProposals: (String) -> Unit,
    onToggleDirection: (String) -> Unit,
    onAdoptProposal: (StoryProposal, Boolean) -> Unit,
    onAdoptOutline: (CreationMessageEntity) -> Unit,
    onAdoptAndWriteFirstChapter: (CreationMessageEntity) -> Unit,
    onOpenReferences: () -> Unit,
    onSynthesizeOutline: () -> Unit,
    onOpenOutlineSheet: (Int) -> Unit,
    onPublishAndRead: () -> Unit,
    onPublishAndContinue: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryText = if (isDark) Color(0xFFB5B5C2) else MaterialTheme.colorScheme.onSurfaceVariant
    val accentColor = MaterialTheme.colorScheme.primary

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (project != null && (project.masterOutline.isNotBlank() || project.firstChapterDraft.isNotBlank())) {
            item(key = "project_ready_banner") {
                CreationReadyStatusCard(
                    project = project,
                    isDark = isDark,
                    primaryText = primaryText,
                    secondaryText = secondaryText,
                    accentColor = accentColor,
                    onOpenOutlineSheet = onOpenOutlineSheet,
                    onPublishAndRead = onPublishAndRead,
                    onPublishAndContinue = onPublishAndContinue
                )
            }
        }

        if (messages.isEmpty() && !generating) {
            item(key = "creation_empty_guide") {
                CreationEmptyGuideCard(
                    mode = mode,
                    enabledRefCount = references.size,
                    isDark = isDark,
                    primaryText = primaryText,
                    secondaryText = secondaryText,
                    accentColor = accentColor,
                    onStarterPrompt = onStarterPrompt,
                    onRequestProposals = onRequestProposals,
                    onOpenReferences = onOpenReferences
                )
            }
        }

        itemsIndexed(messages, key = { _, m -> m.id }) { idx, msg ->
            val isLatestAssistant = msg.role == "assistant" &&
                idx == messages.indexOfLast { it.role == "assistant" }
            if (msg.role == "user") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    Surface(
                        shape = RoundedCornerShape(
                            topStart = 18.dp,
                            topEnd = 18.dp,
                            bottomStart = 18.dp,
                            bottomEnd = 4.dp
                        ),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.widthIn(max = maxBubbleWidth)
                    ) {
                        Text(
                            text = msg.content,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                        )
                    }
                }
            } else {
                val quickOptions = remember(msg.id, msg.quickOptionsJson) {
                    decodeQuickOptions(msg.quickOptionsJson)
                }
                val proposals = remember(msg.id, msg.proposalsJson) {
                    decodeProposals(msg.proposalsJson)
                }
                CreationAssistantMessageCard(
                    message = msg,
                    quickOptions = quickOptions,
                    proposals = proposals,
                    selectedDirections = selectedDirections,
                    isLatestAssistant = isLatestAssistant,
                    generating = generating,
                    isDark = isDark,
                    primaryText = primaryText,
                    secondaryText = secondaryText,
                    accentColor = accentColor,
                    onToggleDirection = onToggleDirection,
                    onAdoptProposal = onAdoptProposal,
                    onAdoptOutline = { onAdoptOutline(msg) },
                    onAdoptAndWriteFirstChapter = { onAdoptAndWriteFirstChapter(msg) },
                    onSynthesizeOutline = onSynthesizeOutline
                )
            }
        }

        if (generating || streamingText.isNotBlank()) {
            item(key = "creation_streaming") {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = if (isDark) Color(0xFF1F2030).copy(alpha = 0.88f)
                    else Color.White.copy(alpha = 0.86f),
                    border = BorderStroke(0.7.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.30f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = accentColor
                            )
                            Text(
                                text = "AI 正在构思大纲与剧情方案…",
                                style = MaterialTheme.typography.labelMedium,
                                color = accentColor
                            )
                        }
                        if (streamingText.isNotBlank()) {
                            SelectionContainer {
                                MarkdownText(
                                    markdown = streamingText,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = primaryText,
                                    secondaryColor = secondaryText
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CreationEmptyGuideCard(
    mode: CreationMode,
    enabledRefCount: Int,
    isDark: Boolean,
    primaryText: Color,
    secondaryText: Color,
    accentColor: Color,
    onStarterPrompt: (String) -> Unit,
    onRequestProposals: (String) -> Unit,
    onOpenReferences: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = if (isDark) Color.White.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.82f),
        border = BorderStroke(0.7.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = if (mode == CreationMode.AI_PROPOSAL) Icons.Rounded.Lightbulb else Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = if (mode == CreationMode.AI_PROPOSAL) "AI 为你提案 3 套剧情走向" else "从零开始共创一部新小说",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = primaryText
                )
            }
            Text(
                text = if (mode == CreationMode.AI_PROPOSAL) {
                    "不用自己想完整框架——可以直接点下方按钮，让 AI 基于你的灵感或参考资料（当前已挂载 $enabledRefCount 份）生成 3 套差异鲜明的故事走向。"
                } else {
                    "可以和 AI 像跟编辑聊剧本一样打磨主角、核心卖点、世界观和开篇冲突；也可以先上传设定/文风参考资料（当前已挂载 $enabledRefCount 份）。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = secondaryText
            )

            if (mode == CreationMode.AI_PROPOSAL) {
                val proposalStarters = listOf(
                    "完全自由发挥，给我 3 套高概念强悬念的原创故事方案" to "",
                    "来 3 套反套路轻小说 / 轻松吐槽向开局" to "偏轻小说、高互动感、反套路和人物反差",
                    "结合我上传的参考资料，策划 3 条不同剧情主线" to "充分吸收我挂载的参考资料设定，给出 3 套不同主角切入点与主线走向"
                )
                proposalStarters.forEach { (label, hint) ->
                    StarterActionItem(
                        label = label,
                        accentColor = accentColor,
                        primaryText = primaryText,
                        onClick = { onRequestProposals(hint) }
                    )
                }
            } else {
                val discussionStarters = listOf(
                    "我有个模糊脑洞，想和你一起把世界观和主角性格聊透",
                    "帮我从主角的核心执念与开篇困境切入，向我提 2 个关键问题",
                    "先吸收我上传的参考资料，再一起规划前 8 章的开篇节奏"
                )
                discussionStarters.forEach { prompt ->
                    StarterActionItem(
                        label = prompt,
                        accentColor = accentColor,
                        primaryText = primaryText,
                        onClick = { onStarterPrompt(prompt) }
                    )
                }
            }

            OutlinedButton(
                onClick = onOpenReferences,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (enabledRefCount > 0) "管理参考资料（已挂载 $enabledRefCount 份）" else "上传参考资料（TXT / MD / EPUB / 笔记 / 书架）")
            }
        }
    }
}

@Composable
private fun StarterActionItem(
    label: String,
    accentColor: Color,
    primaryText: Color,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
        border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
        onClick = onClick,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(15.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = primaryText
            )
        }
    }
}

@Composable
private fun CreationAssistantMessageCard(
    message: CreationMessageEntity,
    quickOptions: List<String>,
    proposals: List<StoryProposal>,
    selectedDirections: List<String>,
    isLatestAssistant: Boolean,
    generating: Boolean,
    isDark: Boolean,
    primaryText: Color,
    secondaryText: Color,
    accentColor: Color,
    onToggleDirection: (String) -> Unit,
    onAdoptProposal: (StoryProposal, Boolean) -> Unit,
    onAdoptOutline: () -> Unit,
    onAdoptAndWriteFirstChapter: () -> Unit,
    onSynthesizeOutline: () -> Unit
) {
    val cardColor = if (isDark) Color(0xFF1F2030).copy(alpha = 0.88f) else Color.White.copy(alpha = 0.86f)
    val hasOutlineDraft = !message.proposedMasterOutline.isNullOrBlank() ||
        !message.proposedUpcomingPlan.isNullOrBlank() ||
        !message.proposedTitle.isNullOrBlank()

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = cardColor,
        border = BorderStroke(0.7.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = message.modelUsed?.takeIf { it.isNotBlank() } ?: "创作策划 AI",
                    style = MaterialTheme.typography.labelSmall,
                    color = secondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            SelectionContainer {
                MarkdownText(
                    markdown = message.content,
                    style = MaterialTheme.typography.bodyMedium,
                    color = primaryText,
                    secondaryColor = secondaryText
                )
            }

            if (proposals.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    proposals.forEachIndexed { index, proposal ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.14f else 0.07f),
                            border = BorderStroke(0.7.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.30f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Text(
                                    text = "提案 ${index + 1} · 《${proposal.title}》",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = accentColor
                                )
                                Text(
                                    text = "核心卖点：${proposal.pitch}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = primaryText
                                )
                                if (proposal.protagonist.isNotBlank()) {
                                    Text(
                                        text = "主角设定：${proposal.protagonist}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = secondaryText
                                    )
                                }
                                if (proposal.plotArc.isNotBlank()) {
                                    Text(
                                        text = "主线走向：${proposal.plotArc}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = secondaryText
                                    )
                                }
                                if (proposal.openingHook.isNotBlank()) {
                                    Text(
                                        text = "开篇切入：${proposal.openingHook}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = accentColor
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    GlassCapsuleButton(
                                        text = "采纳并生成大纲",
                                        onClick = { onAdoptProposal(proposal, true) },
                                        filled = true,
                                        enabled = !generating,
                                        icon = Icons.Rounded.AutoAwesome,
                                        state = null,
                                        modifier = Modifier.weight(1.2f)
                                    )
                                    GlassCapsuleButton(
                                        text = "继续深聊",
                                        onClick = { onAdoptProposal(proposal, false) },
                                        filled = false,
                                        enabled = !generating,
                                        state = null,
                                        modifier = Modifier.weight(0.85f)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (hasOutlineDraft) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.16f else 0.08f),
                    border = BorderStroke(0.7.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.34f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = if (!message.proposedTitle.isNullOrBlank()) {
                                "作品定稿草案 · 《${message.proposedTitle}》"
                            } else {
                                "作品大纲与细纲草案"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = accentColor
                        )
                        if (!message.proposedMasterOutline.isNullOrBlank()) {
                            Text(
                                text = "【全书主线总纲】",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = accentColor
                            )
                            MarkdownText(
                                markdown = message.proposedMasterOutline,
                                style = MaterialTheme.typography.bodySmall,
                                color = primaryText,
                                secondaryColor = secondaryText
                            )
                        }
                        if (!message.proposedUpcomingPlan.isNullOrBlank()) {
                            Text(
                                text = "【开篇分章细纲】",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = accentColor
                            )
                            MarkdownText(
                                markdown = message.proposedUpcomingPlan,
                                style = MaterialTheme.typography.bodySmall,
                                color = primaryText,
                                secondaryColor = secondaryText
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            GlassCapsuleButton(
                                text = "采纳并写第一章",
                                onClick = onAdoptAndWriteFirstChapter,
                                filled = true,
                                enabled = !generating,
                                icon = Icons.Rounded.AutoAwesome,
                                state = null,
                                modifier = Modifier.weight(1.2f)
                            )
                            GlassCapsuleButton(
                                text = "仅采纳大纲",
                                onClick = onAdoptOutline,
                                filled = false,
                                enabled = !generating,
                                icon = Icons.Rounded.Check,
                                state = null,
                                modifier = Modifier.weight(0.9f)
                            )
                        }
                    }
                }
            }

            if (quickOptions.isNotEmpty() || isLatestAssistant) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                if (quickOptions.isNotEmpty()) {
                    Text(
                        text = "勾选多项组合回复（也可在下方输入补充后一并发送）：",
                        style = MaterialTheme.typography.labelSmall,
                        color = secondaryText
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        quickOptions.forEach { option ->
                            val picked = option in selectedDirections
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.primary.copy(
                                    alpha = when {
                                        picked -> if (isDark) 0.28f else 0.16f
                                        else -> if (isDark) 0.14f else 0.08f
                                    }
                                ),
                                border = BorderStroke(
                                    width = if (picked) 1.dp else 0.6.dp,
                                    color = MaterialTheme.colorScheme.primary.copy(
                                        alpha = if (picked) 0.72f else 0.24f
                                    )
                                ),
                                enabled = !generating,
                                onClick = { onToggleDirection(option) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = if (picked) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                                        contentDescription = if (picked) "已勾选" else "未勾选",
                                        tint = if (picked) accentColor else secondaryText.copy(alpha = 0.7f),
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = buildMarkdownInlineAnnotatedString(
                                            text = option,
                                            accentColor = accentColor,
                                            codeBackgroundColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.11f),
                                            codeTextColor = primaryText
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = primaryText,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                }
                if (isLatestAssistant && !hasOutlineDraft) {
                    GlassFilterPill(
                        label = "思路足够了，整理定稿大纲",
                        selected = false,
                        onClick = { if (!generating) onSynthesizeOutline() }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FreeThemeStudioContent(
    project: CreationProjectEntity?,
    references: List<CreationReferenceEntity>,
    discussionGenerating: Boolean,
    chapterGenerating: Boolean,
    discussionStreamingText: String,
    chapterStreamingText: String,
    autoPipelineStage: String?,
    publishingBook: Boolean,
    horizontalPadding: Dp,
    bottomPadding: Dp,
    onSaveMeta: (theme: String, genreTags: String) -> Unit,
    onSelectLengthMode: (ContinuationLengthMode) -> Unit,
    onOpenReferences: () -> Unit,
    onRunFreeCreate: (theme: String, genreTags: String, autoWriteFirstChapter: Boolean, preferredTitle: String) -> Unit,
    onStop: () -> Unit,
    onOpenOutlineSheet: (Int) -> Unit,
    onPublishAndRead: () -> Unit,
    onPublishAndContinue: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryText = if (isDark) Color(0xFFB5B5C2) else MaterialTheme.colorScheme.onSurfaceVariant
    val accentColor = MaterialTheme.colorScheme.primary

    var preferredTitleText by remember(project?.id, project?.title) {
        mutableStateOf(
            project?.title
                ?.takeUnless { CreationRepository.isDefaultProjectTitle(it) }
                .orEmpty()
        )
    }
    var themeText by remember(project?.id) { mutableStateOf(project?.themePrompt.orEmpty()) }
    var selectedTags by remember(project?.id) {
        mutableStateOf(
            project?.genreTags.orEmpty()
                .split("、", ",", "，")
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .toSet()
        )
    }

    val currentLengthMode = ContinuationLengthMode.fromId(project?.lengthModeId)
    val isBusy = discussionGenerating || chapterGenerating

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = horizontalPadding)
            .padding(bottom = bottomPadding + 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = if (isDark) Color.White.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.85f),
            border = BorderStroke(0.7.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "给一个主题或脑洞，AI 全权自由发挥",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = primaryText
                )
                Text(
                    text = "可以只写一句话梗概、选几个题材标签，也可以什么都不填直接让 AI 自由脑洞（如有挂载参考资料会自动融合）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = secondaryText
                )

                OutlinedTextField(
                    value = preferredTitleText,
                    onValueChange = { preferredTitleText = it },
                    label = { Text("暂定书名（留空由 AI 自动起名）") },
                    placeholder = { Text("例如：旧书店倒计时（可留空）") },
                    singleLine = true,
                    trailingIcon = if (preferredTitleText.isNotEmpty()) {
                        {
                            IconButton(onClick = { preferredTitleText = "" }) {
                                Icon(
                                    Icons.Rounded.Close,
                                    contentDescription = "清空暂定书名",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    } else null,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = if (isDark) Color(0xFF1F2030) else Color.White.copy(alpha = 0.90f),
                        unfocusedContainerColor = if (isDark) Color(0xFF1C1D2A) else Color.White.copy(alpha = 0.78f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = themeText,
                    onValueChange = {
                        themeText = it
                        onSaveMeta(it, selectedTags.joinToString("、"))
                    },
                    label = { Text("主题 / 核心脑洞（可留空完全自由发挥）") },
                    placeholder = { Text("例如：一个只能看见他人「倒计时」的旧书店老板，在雨夜收到一本写着自己名字的死前日记…") },
                    minLines = 3,
                    maxLines = 6,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = if (isDark) Color(0xFF1F2030) else Color.White.copy(alpha = 0.90f),
                        unfocusedContainerColor = if (isDark) Color(0xFF1C1D2A) else Color.White.copy(alpha = 0.78f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    text = "题材与口味偏好（可多选）：",
                    style = MaterialTheme.typography.labelMedium,
                    color = secondaryText
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CreationGenrePresets.forEach { tag ->
                        val picked = tag in selectedTags
                        GlassFilterPill(
                            label = tag,
                            selected = picked,
                            onClick = {
                                val next = if (picked) selectedTags - tag else selectedTags + tag
                                selectedTags = next
                                onSaveMeta(themeText, next.joinToString("、"))
                            }
                        )
                    }
                }

                Text(
                    text = "第一章目标篇幅：",
                    style = MaterialTheme.typography.labelMedium,
                    color = secondaryText
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ContinuationLengthMode.entries.forEach { mode ->
                        GlassFilterPill(
                            label = "${mode.label} · ${mode.wordHint}",
                            selected = currentLengthMode == mode,
                            onClick = { onSelectLengthMode(mode) }
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.14f else 0.07f),
                    onClick = onOpenReferences,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Description,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (references.isEmpty()) {
                                "未挂载参考资料 · 点击上传 TXT/MD/EPUB 或设定笔记"
                            } else {
                                "已挂载 ${references.size} 份参考资料：${references.joinToString("、") { it.name }}"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = primaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                if (isBusy) {
                    GlassCapsuleButton(
                        text = "停止当前生成",
                        onClick = onStop,
                        filled = true,
                        icon = Icons.Rounded.Stop,
                        state = null,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        GlassCapsuleButton(
                            text = "自由构思并直写第一章",
                            onClick = {
                                onRunFreeCreate(
                                    themeText,
                                    selectedTags.joinToString("、"),
                                    true,
                                    preferredTitleText.trim()
                                )
                            },
                            filled = true,
                            icon = Icons.Rounded.AutoAwesome,
                            state = null,
                            modifier = Modifier.weight(1.3f)
                        )
                        GlassCapsuleButton(
                            text = "仅生成大纲",
                            onClick = {
                                onRunFreeCreate(
                                    themeText,
                                    selectedTags.joinToString("、"),
                                    false,
                                    preferredTitleText.trim()
                                )
                            },
                            filled = false,
                            state = null,
                            modifier = Modifier.weight(0.85f)
                        )
                    }
                }
            }
        }

        if (isBusy || autoPipelineStage != null) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = if (isDark) Color(0xFF1F2030).copy(alpha = 0.90f) else Color.White.copy(alpha = 0.88f),
                border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(15.dp),
                            strokeWidth = 2.dp,
                            color = accentColor
                        )
                        Text(
                            text = autoPipelineStage ?: "AI 正在自由创作…",
                            style = MaterialTheme.typography.labelLarge,
                            color = accentColor
                        )
                    }
                    val previewText = when {
                        chapterGenerating && chapterStreamingText.isNotBlank() -> "$chapterStreamingText ▌"
                        discussionGenerating && discussionStreamingText.isNotBlank() -> discussionStreamingText
                        else -> ""
                    }
                    if (previewText.isNotBlank()) {
                        MarkdownText(
                            markdown = previewText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = primaryText,
                            secondaryColor = secondaryText
                        )
                    }
                }
            }
        }

        if (!isBusy && project != null && (project.masterOutline.isNotBlank() || project.firstChapterDraft.isNotBlank())) {
            CreationReadyStatusCard(
                project = project,
                isDark = isDark,
                primaryText = primaryText,
                secondaryText = secondaryText,
                accentColor = accentColor,
                publishingBook = publishingBook,
                onOpenOutlineSheet = onOpenOutlineSheet,
                onPublishAndRead = onPublishAndRead,
                onPublishAndContinue = onPublishAndContinue
            )
        }
    }
}

@Composable
private fun CreationReadyStatusCard(
    project: CreationProjectEntity,
    isDark: Boolean,
    primaryText: Color,
    secondaryText: Color,
    accentColor: Color,
    publishingBook: Boolean = false,
    onOpenOutlineSheet: (tab: Int) -> Unit,
    onPublishAndRead: () -> Unit,
    onPublishAndContinue: () -> Unit
) {
    val beatsCount = remember(project.upcomingPlan) {
        OutlineBeatCodec.parseBeats(project.upcomingPlan).size
    }
    val hasDraft = project.firstChapterDraft.isNotBlank()

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.16f else 0.08f),
        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.34f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(18.dp)
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        text = project.title.ifBlank { "已生成作品大纲" },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = primaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildString {
                            if (project.masterOutline.isNotBlank()) append("主线总纲已就绪")
                            if (beatsCount > 0) {
                                if (isNotEmpty()) append(" · ")
                                append("已规划 $beatsCount 章细纲")
                            }
                            if (hasDraft) {
                                if (isNotEmpty()) append(" · ")
                                append("第一章 ${project.firstChapterDraft.length} 字")
                            }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = secondaryText
                    )
                }
            }

            if (hasDraft) {
                Text(
                    text = project.firstChapterDraft.replace("\n", " ").take(130) +
                        if (project.firstChapterDraft.length > 130) "…" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = primaryText.copy(alpha = 0.88f),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            } else if (project.masterOutline.isNotBlank()) {
                Text(
                    text = project.masterOutline.replace("\n", " ").take(120),
                    style = MaterialTheme.typography.bodySmall,
                    color = primaryText.copy(alpha = 0.88f),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!hasDraft) {
                    GlassCapsuleButton(
                        text = "编辑大纲",
                        onClick = { onOpenOutlineSheet(0) },
                        filled = false,
                        icon = Icons.Rounded.EditNote,
                        state = null,
                        modifier = Modifier.weight(0.95f)
                    )
                    GlassCapsuleButton(
                        text = "生成第一章正文",
                        onClick = { onOpenOutlineSheet(1) },
                        filled = true,
                        icon = Icons.Rounded.AutoAwesome,
                        state = null,
                        modifier = Modifier.weight(1.25f)
                    )
                } else {
                    GlassCapsuleButton(
                        text = "查看/改稿",
                        onClick = { onOpenOutlineSheet(1) },
                        filled = false,
                        icon = Icons.Rounded.EditNote,
                        state = null,
                        modifier = Modifier.weight(0.9f)
                    )
                    GlassCapsuleButton(
                        text = "入书架阅读",
                        onClick = onPublishAndRead,
                        filled = false,
                        enabled = !publishingBook,
                        icon = Icons.AutoMirrored.Rounded.MenuBook,
                        state = null,
                        modifier = Modifier.weight(1f)
                    )
                    GlassCapsuleButton(
                        text = if (publishingBook) "入库中…" else "去续写连载",
                        onClick = onPublishAndContinue,
                        filled = true,
                        enabled = !publishingBook,
                        icon = Icons.Rounded.AutoAwesome,
                        state = null,
                        modifier = Modifier.weight(1.1f)
                    )
                }
            }
        }
    }
}
