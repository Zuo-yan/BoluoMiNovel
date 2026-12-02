package com.novelai.assistant.ui.discover

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Queue
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.novelai.assistant.data.sf.BookExportFormat
import com.novelai.assistant.data.sf.SfDownloadQueueState
import com.novelai.assistant.data.sf.SfDownloadTask
import com.novelai.assistant.data.sf.SfQueueItemStatus
import com.novelai.assistant.data.sf.SfSafetyState
import com.novelai.assistant.ui.components.AdaptiveGlassDialog
import com.novelai.assistant.ui.components.GlassCapsuleButton
import com.novelai.assistant.ui.components.GlassFilterPill
import com.novelai.assistant.ui.components.GlassSectionCard
import com.novelai.assistant.ui.components.SensitiveScreen
import com.novelai.assistant.ui.theme.NovelColors
import kotlinx.coroutines.delay

@Composable
internal fun SfLoginDialog(
    onDismiss: () -> Unit,
    protection: SfSafetyState = SfSafetyState(),
    onLogin: (String, String) -> Unit
) {
    SensitiveScreen()
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val clock by produceState(System.currentTimeMillis(), protection.until) {
        while (true) {
            value = System.currentTimeMillis()
            delay(1000)
        }
    }
    val canLogin = !protection.blocked || (protection.requiresLogin && clock >= protection.until)
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val titleColor = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText

    AdaptiveGlassDialog(
        onDismissRequest = { password = ""; onDismiss() }
    ) {
        SensitiveScreen()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "登录菠萝包",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = titleColor
            )
            Text(
                text = "使用菠萝包账号或手机号与密码登录。若账号需要验证码或安全验证，请先在官方 App 完成。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = username,
                onValueChange = { username = it },
                label = { Text("账号 / 手机号") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("密码") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "密码仅用于本次登录请求，不会保存。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "通过非官方协议接入，平台可能要求验证或限制账号；本应用不能承诺避免封号。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (!canLogin) {
                Text(
                    text = "请求保护仍在生效，请返回处理暂停原因并等待冷却结束。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                GlassCapsuleButton(
                    text = "取消",
                    onClick = { password = ""; onDismiss() },
                    filled = false,
                    modifier = Modifier.weight(1f)
                )
                GlassCapsuleButton(
                    text = "登录",
                    onClick = {
                        val value = password
                        password = ""
                        onLogin(username, value)
                    },
                    filled = true,
                    enabled = canLogin && username.isNotBlank() && password.isNotBlank(),
                    modifier = Modifier.weight(1.2f)
                )
            }
        }
    }
}

@Composable
fun SfTaskCard(
    task: SfDownloadTask,
    safety: SfSafetyState,
    chapterTitles: Map<String, String>,
    onRetryMissing: () -> Unit,
    canRetryMissing: Boolean,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onAcknowledgeCooldown: () -> Unit,
    onForceBypassSafety: () -> Unit
) {
    if (task.chapterIds.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryColor = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText

    GlassSectionCard(
        title = "下载任务 · ${task.title}",
        contentPadding = PaddingValues(16.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SfSafetyNotice(safety, onAcknowledgeCooldown, onForceBypassSafety)
            Text(
                text = "${task.message} · ${task.completed}/${task.chapterIds.size}",
                style = MaterialTheme.typography.bodyMedium,
                color = primaryColor
            )
            if (task.running) {
                LinearProgressIndicator(
                    progress = { (task.completed + task.failures.size).toFloat() / task.chapterIds.size },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (task.running) {
                    GlassCapsuleButton(
                        text = "暂停下载",
                        onClick = onPause,
                        filled = false
                    )
                } else if (task.paused) {
                    GlassCapsuleButton(
                        text = "继续下载",
                        onClick = onResume,
                        filled = true
                    )
                } else if (canRetryMissing && task.failures.isNotEmpty()) {
                    GlassCapsuleButton(
                        text = "补下载缺章",
                        onClick = onRetryMissing,
                        enabled = !safety.blocked,
                        filled = true
                    )
                }
                if (task.failures.isNotEmpty()) {
                    TextButton({ expanded = !expanded }) {
                        Text("缺章清单（${task.failures.size}）")
                    }
                }
            }
            if (expanded) {
                task.failures.entries.take(50).forEach { (id, error) ->
                    Text(
                        text = "${chapterTitles[id]?.takeIf { it.isNotBlank() } ?: "章节 ${id.substringAfterLast(':')}"}：$error",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (task.failures.size > 50) {
                    Text(
                        text = "共 ${task.failures.size} 条，导出缺章说明会保留完整清单",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/**
 * 通用多书批量下载队列控制面板（供菠萝包页与书架页复用）。
 */
@Composable
fun SfDownloadQueuePanel(
    queue: SfDownloadQueueState,
    safety: SfSafetyState,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRemoveBook: (String) -> Unit,
    onClearCompleted: () -> Unit,
    onClearAll: () -> Unit,
    onQuickExport: ((String) -> Unit)? = null,
    onAcknowledgeCooldown: () -> Unit,
    onForceBypassSafety: () -> Unit
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryColor = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryColor = MaterialTheme.colorScheme.onSurfaceVariant
    val accentColor = MaterialTheme.colorScheme.primary

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SfSafetyNotice(safety, onAcknowledgeCooldown, onForceBypassSafety)

        if (queue.circuitBroken) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = if (isDark) 0.55f else 0.85f),
                shape = RoundedCornerShape(14.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "已触发全局风控/限流熔断",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Text(
                            text = queue.statusMessage.ifBlank { "整条队列已自动暂停并保留进度，请确认安全后再手动恢复。" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }
        }

        if (queue.items.isEmpty()) {
            Text(
                text = "当前下载队列为空，可在书架多选菠萝包书籍或使用「一键增量补下载」加入队列。",
                style = MaterialTheme.typography.bodyMedium,
                color = secondaryColor,
                modifier = Modifier.padding(vertical = 8.dp)
            )
            return
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (queue.running) {
                GlassCapsuleButton(
                    text = "暂停队列",
                    icon = Icons.Rounded.Pause,
                    filled = false,
                    onClick = onPause
                )
            } else if (queue.pendingCount > 0 || queue.items.any { it.failures.isNotEmpty() }) {
                GlassCapsuleButton(
                    text = if (queue.circuitBroken) "手动恢复队列" else "继续队列",
                    icon = Icons.Rounded.PlayArrow,
                    filled = true,
                    onClick = onResume
                )
            }
            if (queue.completedCount > 0) {
                TextButton(onClick = onClearCompleted) {
                    Text("清理已完成")
                }
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onClearAll) {
                Text("清空队列", color = MaterialTheme.colorScheme.error)
            }
        }

        if (queue.statusMessage.isNotBlank() && !queue.circuitBroken) {
            Text(
                text = queue.statusMessage,
                style = MaterialTheme.typography.bodySmall,
                color = secondaryColor
            )
        }

        queue.items.forEach { item ->
            val statusLabel = when (item.status) {
                SfQueueItemStatus.RUNNING -> "下载中"
                SfQueueItemStatus.QUEUED -> "排队中"
                SfQueueItemStatus.PAUSED -> "已暂停"
                SfQueueItemStatus.COMPLETED -> "已完成"
                SfQueueItemStatus.FAILED -> "已终止"
            }
            val badgeBg = when (item.status) {
                SfQueueItemStatus.RUNNING -> accentColor.copy(alpha = if (isDark) 0.25f else 0.14f)
                SfQueueItemStatus.COMPLETED -> NovelColors.Mint.copy(alpha = if (isDark) 0.24f else 0.16f)
                SfQueueItemStatus.PAUSED -> NovelColors.Amber.copy(alpha = if (isDark) 0.24f else 0.16f)
                SfQueueItemStatus.FAILED -> MaterialTheme.colorScheme.error.copy(alpha = 0.16f)
                SfQueueItemStatus.QUEUED -> if (isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f)
            }
            val badgeFg = when (item.status) {
                SfQueueItemStatus.RUNNING -> accentColor
                SfQueueItemStatus.COMPLETED -> if (isDark) NovelColors.Mint else Color(0xFF0A7D56)
                SfQueueItemStatus.PAUSED -> if (isDark) NovelColors.Amber else Color(0xFF9C5B00)
                SfQueueItemStatus.FAILED -> MaterialTheme.colorScheme.error
                SfQueueItemStatus.QUEUED -> secondaryColor
            }

            Surface(
                color = if (isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.035f),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = item.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = primaryColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${item.message} · ${item.completedCount}/${item.totalCount} 章" +
                                    (if (item.failures.isNotEmpty()) " · 跳过 ${item.failures.size}" else ""),
                                style = MaterialTheme.typography.bodySmall,
                                color = secondaryColor,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(badgeBg)
                                .padding(horizontal = 7.dp, vertical = 3.dp)
                        ) {
                            Text(
                                text = statusLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = badgeFg
                            )
                        }
                        IconButton(
                            onClick = { onRemoveBook(item.bookId) },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "移出队列",
                                tint = secondaryColor,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }

                    if (item.totalCount > 0 && (item.status == SfQueueItemStatus.RUNNING || item.completedCount > 0)) {
                        LinearProgressIndicator(
                            progress = { item.progress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(3.dp))
                        )
                    }

                    if (item.status == SfQueueItemStatus.COMPLETED && onQuickExport != null && item.completedCount > 0) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            GlassCapsuleButton(
                                text = "快捷导出",
                                icon = Icons.Rounded.FileUpload,
                                filled = false,
                                onClick = { onQuickExport(item.bookId) }
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class ExportChoice(
    val format: BookExportFormat,
    val ids: List<String>,
    val partial: Boolean,
    val name: String,
    val includeIllustrations: Boolean
)

@Composable
fun SfBookToolsDialog(
    bookId: String,
    currentChapterIndex: Int,
    onDismiss: () -> Unit,
    viewModel: SfBookToolsViewModel = hiltViewModel(key = "sf-tools")
) {
    LaunchedEffect(bookId) { viewModel.selectLocal(bookId) }
    val observedBook by viewModel.book.collectAsStateWithLifecycle()
    val book = observedBook?.takeIf { it.id == bookId }
    val observedChapters by viewModel.chapters.collectAsStateWithLifecycle()
    val chapters = remember(observedChapters, bookId) { observedChapters.filter { it.bookId == bookId } }
    val exporting by viewModel.exporting.collectAsStateWithLifecycle()
    val exportProgress by viewModel.exportProgress.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val successMessage by viewModel.successMessage.collectAsStateWithLifecycle()
    val queue by viewModel.queue.collectAsStateWithLifecycle()
    val safety by viewModel.safety.collectAsStateWithLifecycle()
    val currentItem = queue.items.firstOrNull { it.bookId == bookId }
    val chapterTitles = remember(chapters) { chapters.associate { it.id to it.title } }
    val otherActiveBook = remember(queue, bookId) {
        queue.activeItem?.takeIf { it.bookId != bookId && queue.running }
    }
    var from by remember(bookId, currentChapterIndex) { mutableStateOf((currentChapterIndex + 1).toString()) }
    var to by remember(bookId, currentChapterIndex) { mutableStateOf((currentChapterIndex + 1).toString()) }
    var selectedFormat by remember { mutableStateOf(BookExportFormat.EPUB) }
    var includeIllustrations by remember { mutableStateOf(true) }
    var pending by remember { mutableStateOf<ExportChoice?>(null) }
    var confirmPartial by remember { mutableStateOf<ExportChoice?>(null) }
    val begin = from.toIntOrNull()
    val end = to.toIntOrNull()
    val selected = remember(chapters, begin, end) {
        if (begin != null && end != null && begin in 1..end && end <= chapters.size) {
            chapters.subList(begin - 1, end)
        } else emptyList()
    }
    val missingCount = remember(selected) { selected.count { it.content.isBlank() } }

    fun result(uri: Uri?) {
        val choice = pending
        pending = null
        if (uri != null && choice != null) {
            viewModel.export(
                uri = uri,
                format = choice.format,
                chapterIds = choice.ids,
                allowPartial = choice.partial,
                includeIllustrations = choice.includeIllustrations
            )
        }
    }

    val txt = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain"), ::result)
    val md = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown"), ::result)
    val epub = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/epub+zip"), ::result)

    fun launch(choice: ExportChoice) {
        pending = choice
        when (choice.format) {
            BookExportFormat.TXT -> txt.launch(choice.name)
            BookExportFormat.MARKDOWN -> md.launch(choice.name)
            BookExportFormat.EPUB -> epub.launch(choice.name)
        }
    }

    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val titleColor = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryColor = MaterialTheme.colorScheme.onSurfaceVariant
    val accentColor = MaterialTheme.colorScheme.primary

    AdaptiveGlassDialog(
        onDismissRequest = onDismiss
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 600.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "下载与导出",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = titleColor
            )
            Text(
                text = "${book?.title.orEmpty()} · ${chapters.size} 章",
                style = MaterialTheme.typography.bodyMedium,
                color = secondaryColor
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = from,
                    onValueChange = { from = it },
                    label = { Text("起始章") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = to,
                    onValueChange = { to = it },
                    label = { Text("结束章") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val isCurrentChapter = from == "${currentChapterIndex + 1}" && to == from
                val isFullBook = from == "1" && to == chapters.size.toString() && chapters.isNotEmpty()
                GlassFilterPill(
                    label = "本章",
                    selected = isCurrentChapter,
                    onClick = { from = "${currentChapterIndex + 1}"; to = from }
                )
                GlassFilterPill(
                    label = "全书",
                    selected = isFullBook,
                    onClick = { from = "1"; to = chapters.size.toString() }
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                val enqueueOnly = queue.running || queue.paused || queue.circuitBroken
                GlassCapsuleButton(
                    text = if (enqueueOnly) "加入下载队列" else "下载所选章节",
                    onClick = { viewModel.enqueueDownload(bookId, selected.map { it.id }) },
                    filled = true,
                    enabled = selected.isNotEmpty() && !safety.blocked,
                    icon = if (enqueueOnly) Icons.Rounded.Queue else Icons.Rounded.Download,
                    modifier = Modifier.weight(1f)
                )
            }
            Text(
                text = when {
                    safety.blocked -> safety.message.ifBlank { "下载请求暂时受限，请稍后恢复队列。" }
                    queue.circuitBroken -> "队列已自动暂停，恢复后继续下载。"
                    queue.paused -> "当前批量队列已暂停，新选章节将加入排队，恢复队列后自动继续。"
                    otherActiveBook != null -> "队列正在下载《${otherActiveBook.title}》，本书将按顺序自动排队下载。"
                    selected.isNotEmpty() -> "所选 ${selected.size} 章 · 正文已就绪 ${selected.size - missingCount} 章 · 缺少 $missingCount 章"
                    else -> "请选择有效的章节范围"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (queue.circuitBroken) MaterialTheme.colorScheme.error else secondaryColor
            )
            currentItem?.let { item ->
                SfTaskCard(
                    task = item.toLegacyTask(queue.running),
                    safety = safety,
                    chapterTitles = chapterTitles,
                    onRetryMissing = { viewModel.downloads.retryMissing(bookId) },
                    canRetryMissing = item.isFinished && !queue.circuitBroken,
                    onPause = { viewModel.downloads.pause() },
                    onResume = { viewModel.downloads.resume() },
                    onAcknowledgeCooldown = { viewModel.acknowledgeCooldown() },
                    onForceBypassSafety = { viewModel.forceBypassSafety() }
                )
            }
            Text(
                text = "导出所选范围",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = titleColor
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BookExportFormat.entries.forEach { format ->
                    GlassFilterPill(
                        label = when (format) {
                            BookExportFormat.TXT -> "TXT"
                            BookExportFormat.MARKDOWN -> "Markdown"
                            BookExportFormat.EPUB -> "EPUB"
                        },
                        selected = selectedFormat == format,
                        onClick = { selectedFormat = format }
                    )
                }
            }
            AnimatedVisibility(visible = selectedFormat == BookExportFormat.EPUB) {
                Surface(
                    color = if (isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.04f),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "打包章节插图（离线可读）",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = titleColor
                            )
                            Text(
                                text = "自动下载正文插图并写入 EPUB，同图去重；单图失败自动回退文字占位。",
                                style = MaterialTheme.typography.bodySmall,
                                color = secondaryColor
                            )
                        }
                        Switch(
                            checked = includeIllustrations,
                            onCheckedChange = { includeIllustrations = it },
                            enabled = !exporting
                        )
                    }
                }
            }
            GlassCapsuleButton(
                text = "导出为 ${selectedFormat.extension.uppercase()}",
                icon = Icons.Rounded.FileUpload,
                filled = true,
                enabled = !exporting && pending == null && selected.isNotEmpty(),
                onClick = {
                    val partial = missingCount > 0
                    val safeTitle = book?.title.orEmpty().replace(Regex("[\\\\/:*?\"<>|]"), "_")
                    val name = "${safeTitle}_${begin}-${end}${if (partial) "_不完整" else ""}.${selectedFormat.extension}"
                    val choice = ExportChoice(
                        format = selectedFormat,
                        ids = selected.map { it.id },
                        partial = partial,
                        name = name,
                        includeIllustrations = selectedFormat == BookExportFormat.EPUB && includeIllustrations
                    )
                    if (partial) confirmPartial = choice else launch(choice)
                },
                modifier = Modifier.fillMaxWidth()
            )
            if (exporting) {
                val prog = exportProgress
                if (prog != null && prog.totalChapters > 0) {
                    LinearProgressIndicator(
                        progress = { prog.fraction },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = prog.message.ifBlank { "正在导出 ${prog.completedChapters}/${prog.totalChapters} 章" },
                        style = MaterialTheme.typography.bodySmall,
                        color = secondaryColor
                    )
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            successMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = accentColor) }
            error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                Spacer(Modifier.weight(1f))
                GlassCapsuleButton(
                    text = "关闭",
                    onClick = onDismiss,
                    filled = false
                )
            }
        }
    }

    confirmPartial?.let { choice ->
        val choiceIds = remember(choice) { choice.ids.toHashSet() }
        val missing = remember(chapters, choiceIds) { chapters.filter { it.id in choiceIds && it.content.isBlank() } }
        AdaptiveGlassDialog(
            onDismissRequest = { confirmPartial = null }
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = if (missing.isEmpty()) "所选章节已就绪" else "所选范围缺少 ${missing.size} 章",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = titleColor
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "缺章会在导出文件中列出。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = secondaryColor
                    )
                    missing.take(20).forEach {
                        Text(
                            text = "${it.chapterIndex + 1}. ${it.title}",
                            style = MaterialTheme.typography.bodySmall,
                            color = secondaryColor
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    GlassCapsuleButton(
                        text = "补下载缺章",
                        enabled = missing.isNotEmpty() && !safety.blocked,
                        onClick = {
                            confirmPartial = null
                            viewModel.enqueueDownload(bookId, missing.map { it.id })
                        },
                        filled = false,
                        modifier = Modifier.weight(1f)
                    )
                    GlassCapsuleButton(
                        text = if (missing.isEmpty()) "继续导出" else "导出不完整版本",
                        enabled = missing.size < choice.ids.size,
                        onClick = {
                            confirmPartial = null
                            val output = if (missing.isEmpty()) {
                                choice.copy(partial = false, name = choice.name.replace("_不完整.${choice.format.extension}", ".${choice.format.extension}"))
                            } else choice
                            launch(output)
                        },
                        filled = true,
                        modifier = Modifier.weight(1.2f)
                    )
                }
            }
        }
    }
}
