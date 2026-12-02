package com.novelai.assistant.ui.creation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.LibraryBooks
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.novelai.assistant.data.db.BookEntity
import com.novelai.assistant.data.db.CreationMode
import com.novelai.assistant.data.db.CreationProjectEntity
import com.novelai.assistant.data.db.CreationReferenceEntity
import com.novelai.assistant.data.db.ReferenceRole
import com.novelai.assistant.data.db.ReferenceSourceType
import com.novelai.assistant.data.repository.BookExcerptScope
import com.novelai.assistant.domain.ContinuationLengthMode
import com.novelai.assistant.domain.CreationContextSnapshot
import com.novelai.assistant.domain.OutlineBeatCodec
import com.novelai.assistant.ui.components.AdaptiveGlassDialog
import com.novelai.assistant.ui.components.GlassCapsuleButton
import com.novelai.assistant.ui.components.GlassCircleButton
import com.novelai.assistant.ui.components.GlassFilterPill
import com.novelai.assistant.ui.components.LocalAdaptiveMetrics
import com.novelai.assistant.ui.components.LocalInsideGlassOverlay
import com.novelai.assistant.ui.components.SegmentedControl
import com.novelai.assistant.ui.theme.NovelColors

@Composable
internal fun CreationRenameProjectDialog(
    initialTitle: String,
    isLinkedToBookshelf: Boolean,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val adaptive = LocalAdaptiveMetrics.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryText = if (isDark) Color(0xFFB5B5C2) else MaterialTheme.colorScheme.onSurfaceVariant

    var draft by remember(initialTitle) { mutableStateOf(initialTitle.trim()) }
    var showEmptyError by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    val trimmed = draft.trim()
    val isValid = trimmed.isNotEmpty()
    val submit = {
        if (isValid) {
            onConfirm(trimmed)
        } else {
            showEmptyError = true
        }
    }

    AdaptiveGlassDialog(
        onDismissRequest = onDismiss,
        maxWidth = adaptive.maxDialogSheetWidth
    ) {
        Text(
            text = "重命名创作项目",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = primaryText
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = if (isLinkedToBookshelf) {
                "该项目已入书架，重命名后将同步更新书架中的书籍名称。"
            } else {
                "给你的小说项目起一个正式或暂定书名，回车即可保存。"
            },
            style = MaterialTheme.typography.bodySmall,
            color = secondaryText
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = draft,
            onValueChange = {
                draft = it
                if (it.isBlank()) {
                    showEmptyError = true
                } else if (showEmptyError) {
                    showEmptyError = false
                }
            },
            label = { Text("项目名称 / 书名") },
            placeholder = { Text("输入项目名称或书名…") },
            singleLine = true,
            isError = showEmptyError && !isValid,
            supportingText = if (showEmptyError && !isValid) {
                { Text("名称不能为空，请输入至少 1 个字符") }
            } else null,
            trailingIcon = if (draft.isNotEmpty()) {
                {
                    IconButton(onClick = {
                        draft = ""
                        showEmptyError = true
                    }) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = "清空名称",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            } else null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = if (isDark) Color(0xFF1F2030) else Color.White.copy(alpha = 0.90f),
                unfocusedContainerColor = if (isDark) Color(0xFF1C1D2A) else Color.White.copy(alpha = 0.78f)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester)
        )
        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onDismiss) { Text("取消") }
            GlassCapsuleButton(
                text = "确认重命名",
                onClick = submit,
                filled = true,
                enabled = isValid,
                icon = Icons.Rounded.Check,
                state = null
            )
        }
    }
}

@Composable
internal fun CreationProjectListSheet(
    projects: List<CreationProjectEntity>,
    currentProjectId: String,
    onSelectProject: (String) -> Unit,
    onCreateProject: () -> Unit,
    onRenameProject: (projectId: String, title: String) -> Unit,
    onDeleteProject: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val adaptive = LocalAdaptiveMetrics.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryText = if (isDark) Color(0xFFB5B5C2) else MaterialTheme.colorScheme.onSurfaceVariant
    var pendingDelete by remember { mutableStateOf<CreationProjectEntity?>(null) }
    var pendingRename by remember { mutableStateOf<CreationProjectEntity?>(null) }

    AdaptiveGlassDialog(
        onDismissRequest = onDismiss,
        maxWidth = adaptive.maxDialogSheetWidth
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "创作项目 (${projects.size})",
                style = MaterialTheme.typography.titleLarge,
                color = primaryText,
                modifier = Modifier.weight(1f)
            )
            GlassCapsuleButton(
                text = "新建项目",
                onClick = {
                    onCreateProject()
                    onDismiss()
                },
                filled = true,
                icon = Icons.Rounded.Add,
                state = null
            )
        }
        Spacer(Modifier.height(10.dp))
        if (projects.isEmpty()) {
            Text(
                text = "暂无已保存的创作项目，点击上方「新建项目」或直接发送灵感即可开始。",
                style = MaterialTheme.typography.bodyMedium,
                color = secondaryText,
                modifier = Modifier.padding(vertical = 16.dp)
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(projects, key = { it.id }) { project ->
                    val selected = project.id == currentProjectId
                    val displayTitle = project.title.ifBlank {
                        project.themePrompt.take(18).ifBlank { "未命名创作项目" }
                    }
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (selected) {
                            MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.24f else 0.12f)
                        } else if (isDark) {
                            Color.White.copy(alpha = 0.06f)
                        } else {
                            Color.Black.copy(alpha = 0.04f)
                        },
                        border = BorderStroke(
                            0.8.dp,
                            if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.50f)
                            else Color.Transparent
                        ),
                        onClick = {
                            onSelectProject(project.id)
                            onDismiss()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = displayTitle,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = primaryText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (!project.linkedBookId.isNullOrBlank()) {
                                        Surface(
                                            shape = CircleShape,
                                            color = NovelColors.Mint.copy(alpha = if (isDark) 0.24f else 0.16f)
                                        ) {
                                            Text(
                                                text = "已入书架",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (isDark) NovelColors.Mint else Color(0xFF007E77),
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                            )
                                        }
                                    }
                                }
                                val summary = buildString {
                                    if (project.masterOutline.isNotBlank()) append("已有总纲")
                                    if (project.upcomingPlan.isNotBlank()) {
                                        if (isNotEmpty()) append(" · ")
                                        val count = OutlineBeatCodec.parseBeats(project.upcomingPlan).size
                                        append(if (count > 0) "细纲 $count 章" else "已有细纲")
                                    }
                                    if (project.firstChapterDraft.isNotBlank()) {
                                        if (isNotEmpty()) append(" · ")
                                        append("第一章 ${project.firstChapterDraft.length} 字")
                                    }
                                    if (isEmpty()) append("刚立项，待构思")
                                }
                                Text(
                                    text = summary,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = secondaryText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(
                                onClick = { pendingRename = project },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.Edit,
                                    contentDescription = "重命名项目",
                                    tint = if (selected) MaterialTheme.colorScheme.primary else secondaryText,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                            IconButton(
                                onClick = { pendingDelete = project },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.DeleteOutline,
                                    contentDescription = "删除项目",
                                    tint = secondaryText,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    }

    pendingRename?.let { target ->
        CreationRenameProjectDialog(
            initialTitle = target.title.ifBlank { target.themePrompt.take(14) },
            isLinkedToBookshelf = !target.linkedBookId.isNullOrBlank(),
            onConfirm = { newTitle ->
                pendingRename = null
                onRenameProject(target.id, newTitle)
            },
            onDismiss = { pendingRename = null }
        )
    }

    pendingDelete?.let { target ->
        AdaptiveGlassDialog(
            onDismissRequest = { pendingDelete = null },
            maxWidth = adaptive.maxDialogSheetWidth
        ) {
            Text(
                text = "删除创作项目？",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = primaryText
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "将删除「${target.title.ifBlank { "未命名创作项目" }}」的讨论记录、参考资料与未入书架的大纲草稿（已保存到书架的书籍不会被删除）。",
                style = MaterialTheme.typography.bodyMedium,
                color = secondaryText
            )
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
            ) {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
                TextButton(onClick = {
                    pendingDelete = null
                    onDeleteProject(target.id)
                }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReferenceManagerSheet(
    references: List<CreationReferenceEntity>,
    bookshelfBooks: List<BookEntity>,
    importing: Boolean,
    onPickFile: (ReferenceRole) -> Unit,
    onAddManual: (name: String, content: String, role: ReferenceRole) -> Unit,
    onImportBook: (bookId: String, scope: BookExcerptScope, role: ReferenceRole) -> Unit,
    onToggleEnabled: (CreationReferenceEntity) -> Unit,
    onCycleRole: (CreationReferenceEntity) -> Unit,
    onDeleteReference: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryText = if (isDark) Color(0xFFB5B5C2) else MaterialTheme.colorScheme.onSurfaceVariant
    val accentColor = MaterialTheme.colorScheme.primary
    val dialogBg = if (isDark) Color(0xFF151622) else Color(0xFFF7F8FC)
    val dialogBorder = Brush.verticalGradient(
        if (isDark) listOf(Color.White.copy(alpha = 0.18f), Color.White.copy(alpha = 0.06f))
        else listOf(Color.Black.copy(alpha = 0.08f), Color.Black.copy(alpha = 0.05f))
    )

    var selectedUploadRole by remember { mutableStateOf(ReferenceRole.PLOT_MATERIAL) }
    var showManualDialog by remember { mutableStateOf(false) }
    var showBookshelfDialog by remember { mutableStateOf(false) }
    var previewRef by remember { mutableStateOf<CreationReferenceEntity?>(null) }

    val enabledCount = references.count { it.enabled }
    val enabledChars = references.filter { it.enabled }.sumOf { it.charCount }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        CompositionLocalProvider(LocalInsideGlassOverlay provides true) {
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = dialogBg,
                shadowElevation = 20.dp,
                border = BorderStroke(0.8.dp, dialogBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 22.dp)
                    .widthIn(max = 720.dp)
                    .fillMaxHeight(0.86f)
            ) {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Description,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "创作参考资料库",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = primaryText
                            )
                            Text(
                                text = "已启用 $enabledCount/${references.size} 份 · 共 $enabledChars 字（每次注入上限 12,000 字，超限智能节选）",
                                style = MaterialTheme.typography.labelSmall,
                                color = secondaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        GlassCircleButton(
                            icon = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            onClick = onDismiss,
                            size = 34.dp,
                            state = null
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "导入新资料默认用途：",
                            style = MaterialTheme.typography.labelSmall,
                            color = secondaryText
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ReferenceRole.entries.forEach { role ->
                                GlassFilterPill(
                                    label = role.label,
                                    selected = selectedUploadRole == role,
                                    onClick = { selectedUploadRole = role }
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            GlassCapsuleButton(
                                text = if (importing) "读取中…" else "本地文件",
                                onClick = { onPickFile(selectedUploadRole) },
                                filled = true,
                                enabled = !importing,
                                icon = Icons.Rounded.UploadFile,
                                state = null,
                                modifier = Modifier.weight(1f)
                            )
                            GlassCapsuleButton(
                                text = "粘贴笔记",
                                onClick = { showManualDialog = true },
                                filled = false,
                                icon = Icons.Rounded.EditNote,
                                state = null,
                                modifier = Modifier.weight(1f)
                            )
                            GlassCapsuleButton(
                                text = "引用书架",
                                onClick = { showBookshelfDialog = true },
                                filled = false,
                                enabled = bookshelfBooks.isNotEmpty(),
                                icon = Icons.AutoMirrored.Rounded.LibraryBooks,
                                state = null,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.32f))

                    if (references.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "还没有参考资料。\n可以上传 TXT / MD / EPUB 设定集、粘贴人物小传或世界观笔记，或引用书架书籍的文风样本与大纲。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = secondaryText
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            contentPadding = PaddingValues(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(references, key = { it.id }) { ref ->
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = if (isDark) Color(0xFF1F2030) else Color.White.copy(alpha = 0.85f),
                                    border = BorderStroke(
                                        0.7.dp,
                                        if (ref.enabled) MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                                        else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.30f)
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { previewRef = ref }
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                                Text(
                                                    text = ref.name,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = primaryText,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Surface(
                                                        shape = CircleShape,
                                                        color = MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.24f else 0.12f),
                                                        onClick = { onCycleRole(ref) }
                                                    ) {
                                                        Text(
                                                            text = "${ref.role.label} ↻",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = accentColor,
                                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                                        )
                                                    }
                                                    val srcTag = when (ref.sourceType) {
                                                        ReferenceSourceType.LOCAL_FILE -> "文件"
                                                        ReferenceSourceType.MANUAL_NOTE -> "笔记"
                                                        ReferenceSourceType.BOOK_EXCERPT -> "书架"
                                                    }
                                                    Text(
                                                        text = "$srcTag · ${ref.charCount} 字",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = secondaryText
                                                    )
                                                }
                                            }
                                            Switch(
                                                checked = ref.enabled,
                                                onCheckedChange = { onToggleEnabled(ref) }
                                            )
                                            IconButton(
                                                onClick = { onDeleteReference(ref.id) },
                                                modifier = Modifier.size(30.dp)
                                            ) {
                                                Icon(
                                                    Icons.Rounded.DeleteOutline,
                                                    contentDescription = "删除资料",
                                                    tint = secondaryText,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                        Text(
                                            text = ref.content.replace("\n", " ").take(120),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = secondaryText,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showManualDialog) {
        AddManualReferenceDialog(
            initialRole = selectedUploadRole,
            onConfirm = { name, content, role ->
                showManualDialog = false
                onAddManual(name, content, role)
            },
            onDismiss = { showManualDialog = false }
        )
    }

    if (showBookshelfDialog) {
        PickBookshelfReferenceDialog(
            books = bookshelfBooks,
            initialRole = selectedUploadRole,
            onConfirm = { bookId, scope, role ->
                showBookshelfDialog = false
                onImportBook(bookId, scope, role)
            },
            onDismiss = { showBookshelfDialog = false }
        )
    }

    previewRef?.let { ref ->
        AdaptiveGlassDialog(
            onDismissRequest = { previewRef = null },
            maxWidth = 620.dp
        ) {
            Text(
                text = ref.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = primaryText
            )
            Text(
                text = "${ref.role.label} · ${ref.charCount} 字",
                style = MaterialTheme.typography.labelSmall,
                color = secondaryText
            )
            Spacer(Modifier.height(10.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = ref.content,
                    style = MaterialTheme.typography.bodySmall,
                    color = primaryText
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { previewRef = null }) { Text("关闭") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddManualReferenceDialog(
    initialRole: ReferenceRole,
    onConfirm: (name: String, content: String, role: ReferenceRole) -> Unit,
    onDismiss: () -> Unit
) {
    val adaptive = LocalAdaptiveMetrics.current
    var name by remember { mutableStateOf("") }
    var content by remember { mutableStateOf("") }
    var role by remember { mutableStateOf(initialRole) }

    AdaptiveGlassDialog(
        onDismissRequest = onDismiss,
        maxWidth = adaptive.maxDialogSheetWidth
    ) {
        Text(
            text = "添加设定笔记 / 参考文本",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ReferenceRole.entries.forEach { item ->
                GlassFilterPill(
                    label = item.label,
                    selected = role == item,
                    onClick = { role = item }
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("资料名称（可选）") },
            placeholder = { Text("例如：修仙境界划分 / 女主性格小传") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = content,
            onValueChange = { content = it },
            label = { Text("资料内容") },
            placeholder = { Text("粘贴世界观、势力关系、人物卡、参考文段或创作禁区…") },
            minLines = 5,
            maxLines = 10,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            TextButton(onClick = onDismiss) { Text("取消") }
            Spacer(Modifier.width(8.dp))
            TextButton(
                onClick = { onConfirm(name, content, role) },
                enabled = content.isNotBlank()
            ) {
                Text("保存挂载")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PickBookshelfReferenceDialog(
    books: List<BookEntity>,
    initialRole: ReferenceRole,
    onConfirm: (bookId: String, scope: BookExcerptScope, role: ReferenceRole) -> Unit,
    onDismiss: () -> Unit
) {
    val adaptive = LocalAdaptiveMetrics.current
    var selectedScope by remember { mutableStateOf(BookExcerptScope.OPENING_STYLE) }
    var selectedRole by remember { mutableStateOf(initialRole) }

    AdaptiveGlassDialog(
        onDismissRequest = onDismiss,
        maxWidth = adaptive.maxDialogSheetWidth
    ) {
        Text(
            text = "引用书架书籍作为参考",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(Modifier.height(8.dp))
        SegmentedControl(
            options = BookExcerptScope.entries,
            selected = selectedScope,
            labelOf = { it.label },
            onSelect = {
                selectedScope = it
                if (it == BookExcerptScope.OPENING_STYLE && selectedRole == ReferenceRole.PLOT_MATERIAL) {
                    selectedRole = ReferenceRole.STYLE_SAMPLE
                }
            }
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = selectedScope.hint,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ReferenceRole.entries.forEach { role ->
                GlassFilterPill(
                    label = role.label,
                    selected = selectedRole == role,
                    onClick = { selectedRole = role }
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 280.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(books, key = { it.id }) { book ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    onClick = { onConfirm(book.id, selectedScope, selectedRole) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.MenuBook,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = book.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${book.author.ifBlank { "未知作者" }} · ${book.totalChapters} 章",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CreationOutlineAndDraftSheet(
    project: CreationProjectEntity,
    chapterStreamingText: String,
    chapterGenerating: Boolean,
    publishingBook: Boolean,
    initialTab: Int = 0,
    onSaveOutline: (title: String, master: String, upcoming: String) -> Unit,
    onSaveDraft: (title: String, content: String) -> Unit,
    onSelectLengthMode: (ContinuationLengthMode) -> Unit,
    onGenerateFirstChapter: (extraInstruction: String) -> Unit,
    onStopGenerating: () -> Unit,
    onPublishAndOpenReader: () -> Unit,
    onPublishAndOpenContinuation: () -> Unit,
    onDismiss: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryText = if (isDark) Color(0xFFB5B5C2) else MaterialTheme.colorScheme.onSurfaceVariant
    val accentColor = MaterialTheme.colorScheme.primary
    val dialogBg = if (isDark) Color(0xFF151622) else Color(0xFFF7F8FC)
    val dialogBorder = Brush.verticalGradient(
        if (isDark) listOf(Color.White.copy(alpha = 0.18f), Color.White.copy(alpha = 0.06f))
        else listOf(Color.Black.copy(alpha = 0.08f), Color.Black.copy(alpha = 0.05f))
    )

    var activeTab by remember(initialTab) { mutableIntStateOf(initialTab) }
    var bookTitle by remember(project.id, project.title) { mutableStateOf(project.title) }
    var masterOutline by remember(project.id, project.masterOutline) { mutableStateOf(project.masterOutline) }
    var upcomingPlan by remember(project.id, project.upcomingPlan) { mutableStateOf(project.upcomingPlan) }
    var chapterTitle by remember(project.id, project.firstChapterTitle) { mutableStateOf(project.firstChapterTitle) }
    var chapterContent by remember(project.id, project.firstChapterDraft) { mutableStateOf(project.firstChapterDraft) }
    var extraInstruction by remember { mutableStateOf("") }

    val parsedBeats = remember(upcomingPlan) { OutlineBeatCodec.parseBeats(upcomingPlan) }
    val currentLengthMode = ContinuationLengthMode.fromId(project.lengthModeId)
    val effectiveDraft = if (chapterGenerating && chapterStreamingText.isNotBlank()) chapterStreamingText else chapterContent

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        CompositionLocalProvider(LocalInsideGlassOverlay provides true) {
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = dialogBg,
                shadowElevation = 20.dp,
                border = BorderStroke(0.8.dp, dialogBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 18.dp)
                    .widthIn(max = 780.dp)
                    .fillMaxHeight(0.92f)
                    .imePadding()
            ) {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = project.title.ifBlank { "作品大纲与第一章工作区" },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = primaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (parsedBeats.isNotEmpty()) {
                                    "已规划 ${parsedBeats.size} 章细纲 · 第一章 ${effectiveDraft.trim().length} 字"
                                } else {
                                    "编辑总纲与分章细纲，生成第一章后一键加入书架"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = secondaryText
                            )
                        }
                        GlassCircleButton(
                            icon = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            onClick = onDismiss,
                            size = 34.dp,
                            state = null
                        )
                    }

                    SegmentedControl(
                        options = listOf(0, 1),
                        selected = activeTab,
                        labelOf = { if (it == 0) "作品大纲与细纲" else "第一章正文 (${effectiveDraft.trim().length} 字)" },
                        onSelect = { activeTab = it },
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
                    )

                    Spacer(Modifier.height(6.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

                    if (activeTab == 0) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            OutlinedTextField(
                                value = bookTitle,
                                onValueChange = { bookTitle = it },
                                label = { Text("书名") },
                                placeholder = { Text("输入正式书名") },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedContainerColor = if (isDark) Color(0xFF1F2030) else Color.White.copy(alpha = 0.90f),
                                    unfocusedContainerColor = if (isDark) Color(0xFF1C1D2A) else Color.White.copy(alpha = 0.78f)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = masterOutline,
                                onValueChange = { masterOutline = it },
                                label = { Text("全书主线总纲 / 世界观与人设") },
                                placeholder = { Text("填写核心主线、主角成长线与关键伏笔…") },
                                minLines = 4,
                                maxLines = 8,
                                shape = RoundedCornerShape(14.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedContainerColor = if (isDark) Color(0xFF1F2030) else Color.White.copy(alpha = 0.90f),
                                    unfocusedContainerColor = if (isDark) Color(0xFF1C1D2A) else Color.White.copy(alpha = 0.78f)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = upcomingPlan,
                                onValueChange = { upcomingPlan = it },
                                label = { Text("开篇前 6~8 章分章细纲") },
                                placeholder = { Text("格式：- [ ] 1. 《章节标题》 | 核心剧情：... | 章末钩子：...") },
                                minLines = 5,
                                maxLines = 10,
                                shape = RoundedCornerShape(14.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedContainerColor = if (isDark) Color(0xFF1F2030) else Color.White.copy(alpha = 0.90f),
                                    unfocusedContainerColor = if (isDark) Color(0xFF1C1D2A) else Color.White.copy(alpha = 0.78f)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (parsedBeats.isNotEmpty()) {
                                Text(
                                    text = "细纲节拍预览（入书架后将直接进入续写队列）：",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = secondaryText
                                )
                                parsedBeats.forEach { beat ->
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = if (isDark) Color.White.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.8f),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(10.dp),
                                            verticalArrangement = Arrangement.spacedBy(3.dp)
                                        ) {
                                            Text(
                                                text = "${beat.displayNumber}. 《${beat.chapterTitle}》",
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.SemiBold,
                                                color = accentColor
                                            )
                                            Text(
                                                text = beat.summary,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = primaryText
                                            )
                                            if (beat.hook.isNotBlank()) {
                                                Text(
                                                    text = "钩子：${beat.hook}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = secondaryText
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            GlassCapsuleButton(
                                text = "保存修改",
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSaveOutline(bookTitle, masterOutline, upcomingPlan)
                                },
                                filled = false,
                                icon = Icons.Rounded.Check,
                                state = null,
                                modifier = Modifier.weight(1f)
                            )
                            GlassCapsuleButton(
                                text = "按此大纲写第一章",
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onSaveOutline(bookTitle, masterOutline, upcomingPlan)
                                    activeTab = 1
                                    onGenerateFirstChapter(extraInstruction)
                                },
                                filled = true,
                                icon = Icons.Rounded.AutoAwesome,
                                state = null,
                                modifier = Modifier.weight(1.35f)
                            )
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                ContinuationLengthMode.entries.forEach { mode ->
                                    GlassFilterPill(
                                        label = "${mode.label}（${mode.wordHint}）",
                                        selected = currentLengthMode == mode,
                                        onClick = { onSelectLengthMode(mode) }
                                    )
                                }
                            }

                            OutlinedTextField(
                                value = extraInstruction,
                                onValueChange = { extraInstruction = it },
                                label = { Text("本轮写作补充要求（可选）") },
                                placeholder = { Text("例如：用雨夜当铺开场、节奏再紧凑一些、突出反差感…") },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth()
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (chapterGenerating) {
                                    GlassCapsuleButton(
                                        text = "停止生成",
                                        onClick = onStopGenerating,
                                        filled = true,
                                        icon = Icons.Rounded.Stop,
                                        state = null,
                                        modifier = Modifier.weight(1f)
                                    )
                                } else {
                                    GlassCapsuleButton(
                                        text = if (chapterContent.isBlank()) "生成第一章正文" else "重新生成第一章",
                                        onClick = {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            onSaveOutline(bookTitle, masterOutline, upcomingPlan)
                                            onGenerateFirstChapter(extraInstruction)
                                        },
                                        filled = true,
                                        icon = Icons.Rounded.AutoAwesome,
                                        state = null,
                                        modifier = Modifier.weight(1.25f)
                                    )
                                    if (chapterContent.isNotBlank()) {
                                        GlassCapsuleButton(
                                            text = "保存草稿",
                                            onClick = { onSaveDraft(chapterTitle, chapterContent) },
                                            filled = false,
                                            icon = Icons.Rounded.Check,
                                            state = null,
                                            modifier = Modifier.weight(0.9f)
                                        )
                                    }
                                }
                            }

                            OutlinedTextField(
                                value = chapterTitle,
                                onValueChange = { chapterTitle = it },
                                label = { Text("第一章标题") },
                                placeholder = { Text("第1章 开篇") },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth()
                            )

                            if (chapterGenerating) {
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = if (isDark) Color(0xFF1F2030) else Color.White.copy(alpha = 0.88f),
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
                                                strokeWidth = 2.dp
                                            )
                                            Text(
                                                text = "正在逐字创作第一章（${effectiveDraft.length} 字）…",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = accentColor
                                            )
                                        }
                                        Text(
                                            text = if (effectiveDraft.isNotBlank()) "$effectiveDraft ▌" else "正在构思黄金开篇场景…",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = primaryText
                                        )
                                    }
                                }
                            } else {
                                OutlinedTextField(
                                    value = chapterContent,
                                    onValueChange = { chapterContent = it },
                                    label = { Text("第一章正文") },
                                    placeholder = { Text("点击上方「生成第一章正文」，或直接在此手写/修改正文…") },
                                    minLines = 10,
                                    maxLines = 22,
                                    shape = RoundedCornerShape(14.dp),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedContainerColor = if (isDark) Color(0xFF1F2030) else Color.White.copy(alpha = 0.90f),
                                        unfocusedContainerColor = if (isDark) Color(0xFF1C1D2A) else Color.White.copy(alpha = 0.78f)
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                        val canPublish = !chapterGenerating && !publishingBook && chapterContent.trim().isNotBlank()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            GlassCapsuleButton(
                                text = "入书架并阅读",
                                onClick = {
                                    onSaveDraft(chapterTitle, chapterContent)
                                    onPublishAndOpenReader()
                                },
                                filled = false,
                                enabled = canPublish,
                                icon = Icons.AutoMirrored.Rounded.MenuBook,
                                state = null,
                                modifier = Modifier.weight(1f)
                            )
                            GlassCapsuleButton(
                                text = if (publishingBook) "正在入库…" else "入书架并续写",
                                onClick = {
                                    onSaveDraft(chapterTitle, chapterContent)
                                    onPublishAndOpenContinuation()
                                },
                                filled = true,
                                enabled = canPublish,
                                icon = Icons.Rounded.AutoAwesome,
                                state = null,
                                modifier = Modifier.weight(1.1f)
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 创作上下文与长期记忆透明总览：
 * 直观展示每次发给 AI 的「永久常驻设定」「参考资料」「早期共识记忆」与「近期原话滑窗」长度及占比，
 * 并支持调整原话窗口大小与手动/AI 浓缩早期讨论，彻底解决聊多后忘设定的黑盒问题。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CreationContextInspectorSheet(
    project: CreationProjectEntity?,
    snapshot: CreationContextSnapshot,
    modelLabel: String,
    compressingMemory: Boolean,
    onUpdateWindowLimit: (Int) -> Unit,
    onUpdateSummary: (String) -> Unit,
    onCompressNow: () -> Unit,
    onOpenReferences: () -> Unit,
    onOpenOutline: () -> Unit,
    onDismiss: () -> Unit
) {
    val adaptive = LocalAdaptiveMetrics.current
    val haptics = LocalHapticFeedback.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryText = if (isDark) Color(0xFFB5B5C2) else MaterialTheme.colorScheme.onSurfaceVariant
    val accentColor = MaterialTheme.colorScheme.primary
    val doneMint = if (isDark) NovelColors.Mint else Color(0xFF007E77)

    var editingSummary by remember { mutableStateOf(false) }
    var summaryDraft by remember(project?.id, project?.conversationSummary) {
        mutableStateOf(project?.conversationSummary.orEmpty())
    }

    AdaptiveGlassDialog(
        onDismissRequest = onDismiss,
        maxWidth = adaptive.maxDialogSheetWidth,
        contentPadding = PaddingValues(16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 580.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    Icons.Rounded.History,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(20.dp)
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "创作上下文与长期记忆",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = primaryText
                    )
                    Text(
                        text = modelLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = secondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                GlassCircleButton(
                    icon = Icons.Rounded.Close,
                    contentDescription = "关闭",
                    onClick = onDismiss,
                    size = 34.dp,
                    state = null
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // 1. 本轮实际发送体量预估
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.16f else 0.08f),
                    border = BorderStroke(0.7.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "下轮发给 AI 的上下文估算",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = accentColor
                            )
                            Text(
                                text = "${"%,d".format(snapshot.estimatedTotalChars)} 字 · 约 ${"%,d".format(snapshot.estimatedTokens)} tokens",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = primaryText
                            )
                        }
                        val limit = snapshot.modelContextLimit
                        if (limit != null && limit > 0) {
                            val ratio = (snapshot.estimatedTokens.toFloat() / limit.toFloat()).coerceIn(0f, 1f)
                            LinearProgressIndicator(
                                progress = { ratio },
                                color = if (ratio > 0.8f) MaterialTheme.colorScheme.error else accentColor,
                                trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                text = "当前模型容量上限 ${"%,d".format(limit)} tokens（已用约 ${(ratio * 100).toInt()}%）",
                                style = MaterialTheme.typography.labelSmall,
                                color = secondaryText
                            )
                        } else {
                            Text(
                                text = "当前模型未返回最大上下文上限，可到「设置 → 模型服务 → 重新识别」查看或按下方条数控制窗口。",
                                style = MaterialTheme.typography.labelSmall,
                                color = secondaryText
                            )
                        }
                    }
                }

                // 2. 永久常驻层（绝不会因对话轮数变多而被忘掉）
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (isDark) Color.White.copy(alpha = 0.05f) else Color.White.copy(alpha = 0.78f),
                    border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "① 永久常驻设定（每轮必带，永不遗忘）",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = primaryText
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            GlassFilterPill(
                                label = if (snapshot.hasMasterOutline || snapshot.hasUpcomingPlan) {
                                    "大纲/设定 ${snapshot.projectOverviewChars} 字"
                                } else {
                                    "尚无正式大纲 · 点击编写"
                                },
                                selected = snapshot.hasMasterOutline || snapshot.hasUpcomingPlan,
                                onClick = {
                                    onDismiss()
                                    onOpenOutline()
                                }
                            )
                            GlassFilterPill(
                                label = "资料 ${snapshot.referenceCount} 份 (${snapshot.referenceInjectedChars}字)",
                                selected = snapshot.referenceCount > 0,
                                onClick = {
                                    onDismiss()
                                    onOpenReferences()
                                }
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = if (snapshot.summaryChars > 0) {
                                    "早期共识记忆（已常驻 ${snapshot.summaryChars} 字）"
                                } else {
                                    "早期共识记忆（尚未生成）"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium,
                                color = if (snapshot.summaryChars > 0) doneMint else secondaryText
                            )
                            TextButton(
                                onClick = { editingSummary = !editingSummary },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) {
                                Text(if (editingSummary) "收起" else "查看/编辑", style = MaterialTheme.typography.labelSmall)
                            }
                        }

                        if (editingSummary) {
                            OutlinedTextField(
                                value = summaryDraft,
                                onValueChange = { summaryDraft = it },
                                label = { Text("早期讨论共识备忘（永久带入每轮对话）") },
                                placeholder = { Text("记录关键主角设定、世界观硬规则、你否决的点…") },
                                minLines = 3,
                                maxLines = 7,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                            ) {
                                if (summaryDraft.isNotBlank()) {
                                    TextButton(onClick = {
                                        summaryDraft = ""
                                        onUpdateSummary("")
                                    }) {
                                        Text("清空", color = MaterialTheme.colorScheme.error)
                                    }
                                }
                                GlassCapsuleButton(
                                    text = "保存记忆",
                                    onClick = {
                                        onUpdateSummary(summaryDraft)
                                        editingSummary = false
                                    },
                                    filled = true,
                                    icon = Icons.Rounded.Check,
                                    state = null
                                )
                            }
                        } else if (project?.conversationSummary?.isNotBlank() == true) {
                            Text(
                                text = project.conversationSummary,
                                style = MaterialTheme.typography.bodySmall,
                                color = secondaryText,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis
                            )
                        } else {
                            Text(
                                text = if (snapshot.hasOverflow) {
                                    "已有 ${snapshot.overflowMessages} 条较早讨论滑出直传窗口，建议点击下方按钮立即浓缩为长期记忆。"
                                } else {
                                    "当对话超过 ${snapshot.windowLimit} 条时，系统会自动把更早讨论浓缩到此处防止遗忘。"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (snapshot.hasNeedsCompression) MaterialTheme.colorScheme.error else secondaryText
                            )
                        }

                        GlassCapsuleButton(
                            text = if (compressingMemory) "正在浓缩早期讨论…" else "立即浓缩早期讨论为长期记忆",
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onCompressNow()
                            },
                            filled = snapshot.hasNeedsCompression,
                            enabled = !compressingMemory && snapshot.totalMessages > 0,
                            icon = Icons.Rounded.AutoAwesome,
                            state = null,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                // 3. 近期原话滑动窗口调节
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (isDark) Color.White.copy(alpha = 0.05f) else Color.White.copy(alpha = 0.78f),
                    border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "② 近期原话滑动窗口（当前保留 ${snapshot.includedRecentMessages}/${snapshot.totalMessages} 条）",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = primaryText
                        )
                        Text(
                            text = if (snapshot.overflowMessages > 0) {
                                "发给 AI 时直传最近 ${snapshot.windowLimit} 条原话；更早的 ${snapshot.overflowMessages} 条改由上方「早期共识记忆」承接。"
                            } else {
                                "当前全部 ${snapshot.totalMessages} 条对话都在直传窗口内（上限 ${snapshot.windowLimit} 条），一字未丢。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = secondaryText
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                12 to "12 条 (6轮)",
                                20 to "20 条 (10轮)",
                                32 to "32 条 (16轮)",
                                50 to "50 条 (25轮)"
                            ).forEach { (limitVal, label) ->
                                GlassFilterPill(
                                    label = label,
                                    selected = snapshot.windowLimit == limitVal,
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onUpdateWindowLimit(limitVal)
                                    }
                                )
                            }
                        }
                    }
                }

                Text(
                    text = "提示：每 1 轮“你发一句 + AI 回一句”等于 2 条消息。重要设定建议及时点击「采纳/定稿大纲」或「浓缩记忆」，无论聊多少轮都不会丢。",
                    style = MaterialTheme.typography.labelSmall,
                    color = secondaryText
                )
            }
        }
    }
}

/**
 * 手机端「创作工作台」整合抽屉：
 * 收纳 3 种创作模式切换、4 步进度向导、项目管理、参考资料与大纲正文入口，解放主聊天区屏幕空间。
 */
@Composable
internal fun CreationWorkbenchHubSheet(
    project: CreationProjectEntity?,
    activeMode: CreationMode,
    enabledRefCount: Int,
    beatsCount: Int,
    hasMessages: Boolean,
    discussionGenerating: Boolean,
    chapterGenerating: Boolean,
    publishingBook: Boolean,
    onSelectMode: (CreationMode) -> Unit,
    onOpenProjectList: () -> Unit,
    onRenameProject: () -> Unit,
    onCreateNewProject: () -> Unit,
    onOpenReferences: () -> Unit,
    onOpenOutlineTab: (Int) -> Unit,
    onSynthesizeOutline: () -> Unit,
    onPublishAndOpenContinuation: () -> Unit,
    onClearMessages: () -> Unit,
    onDismiss: () -> Unit
) {
    val adaptive = LocalAdaptiveMetrics.current
    val haptics = LocalHapticFeedback.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryText = if (isDark) Color(0xFFB5B5C2) else MaterialTheme.colorScheme.onSurfaceVariant

    AdaptiveGlassDialog(
        onDismissRequest = onDismiss,
        maxWidth = adaptive.maxDialogSheetWidth,
        contentPadding = PaddingValues(16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 580.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    Icons.Rounded.Tune,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        text = project?.title?.takeIf { it.isNotBlank() } ?: "未命名创作项目",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = primaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "创作模式 · 流程进度 · 项目与资产",
                        style = MaterialTheme.typography.labelSmall,
                        color = secondaryText
                    )
                }
                GlassCircleButton(
                    icon = Icons.Rounded.Close,
                    contentDescription = "关闭",
                    onClick = onDismiss,
                    size = 34.dp,
                    state = null
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "当前创作模式",
                        style = MaterialTheme.typography.labelMedium,
                        color = secondaryText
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
                        onSelect = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectMode(it)
                            onDismiss()
                        }
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "4 步创作进度",
                        style = MaterialTheme.typography.labelMedium,
                        color = secondaryText
                    )
                    CreationWizardStepper(
                        project = project,
                        hasMessages = hasMessages,
                        enabledRefCount = enabledRefCount,
                        activeMode = activeMode,
                        isBusy = discussionGenerating || chapterGenerating || publishingBook,
                        hazeState = null,
                        onStepIdeationClick = {
                            onDismiss()
                            onOpenReferences()
                        },
                        onStepOutlineClick = {
                            val hasOutline = project?.masterOutline?.isNotBlank() == true ||
                                project?.upcomingPlan?.isNotBlank() == true
                            onDismiss()
                            if (!hasOutline && activeMode == CreationMode.CO_CREATE && hasMessages && !discussionGenerating) {
                                onSynthesizeOutline()
                            } else {
                                onOpenOutlineTab(0)
                            }
                        },
                        onStepFirstChapterClick = {
                            onDismiss()
                            onOpenOutlineTab(1)
                        },
                        onStepPublishClick = {
                            val hasDraft = project?.firstChapterDraft?.isNotBlank() == true
                            onDismiss()
                            if (hasDraft && !publishingBook && !chapterGenerating) {
                                onPublishAndOpenContinuation()
                            } else {
                                onOpenOutlineTab(1)
                            }
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GlassCapsuleButton(
                        text = "参考资料 ($enabledRefCount)",
                        onClick = {
                            onDismiss()
                            onOpenReferences()
                        },
                        filled = false,
                        icon = Icons.Rounded.Description,
                        state = null,
                        modifier = Modifier.weight(1f)
                    )
                    GlassCapsuleButton(
                        text = if (project?.firstChapterDraft?.isNotBlank() == true) {
                            "大纲·正文"
                        } else {
                            "大纲 ($beatsCount)"
                        },
                        onClick = {
                            onDismiss()
                            onOpenOutlineTab(if (project?.firstChapterDraft?.isNotBlank() == true) 1 else 0)
                        },
                        filled = true,
                        icon = Icons.Rounded.EditNote,
                        state = null,
                        modifier = Modifier.weight(1f)
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GlassCapsuleButton(
                        text = "切换项目",
                        onClick = {
                            onDismiss()
                            onOpenProjectList()
                        },
                        filled = false,
                        icon = Icons.Rounded.FolderOpen,
                        state = null,
                        modifier = Modifier.weight(1f)
                    )
                    GlassCapsuleButton(
                        text = "改名",
                        onClick = {
                            onDismiss()
                            onRenameProject()
                        },
                        filled = false,
                        icon = Icons.Rounded.Edit,
                        state = null,
                        modifier = Modifier.weight(0.8f)
                    )
                    GlassCapsuleButton(
                        text = "新建",
                        onClick = {
                            onDismiss()
                            onCreateNewProject()
                        },
                        filled = false,
                        icon = Icons.Rounded.Add,
                        state = null,
                        modifier = Modifier.weight(0.8f)
                    )
                }

                if (hasMessages && activeMode != CreationMode.FREE_THEME) {
                    TextButton(
                        onClick = {
                            onDismiss()
                            onClearMessages()
                        },
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Icon(
                            Icons.Rounded.DeleteOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("清空当前对话消息", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}
