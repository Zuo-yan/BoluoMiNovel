package com.novelai.assistant.ui.bookshelf

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CallMerge
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.HideImage
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Queue
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.novelai.assistant.data.db.BookEntity
import com.novelai.assistant.data.db.BookSourceType
import com.novelai.assistant.data.importer.BookImportManager
import com.novelai.assistant.data.sf.BookExportFormat
import com.novelai.assistant.data.sf.SfDownloadQueueState
import com.novelai.assistant.data.sf.SfSafetyState
import com.novelai.assistant.data.sf.ShelfUpdate
import com.novelai.assistant.ui.components.AdaptiveGlassDialog
import com.novelai.assistant.ui.components.AdaptiveGlassSheet
import com.novelai.assistant.ui.components.GlassCapsuleButton
import com.novelai.assistant.ui.components.GlassFilterPill
import com.novelai.assistant.ui.components.LocalAdaptiveMetrics
import com.novelai.assistant.ui.discover.SfDownloadQueuePanel
import com.novelai.assistant.ui.theme.NovelColors

@Composable
internal fun BookActionSheet(
    book: BookEntity,
    onDismiss: () -> Unit,
    onContinueReading: () -> Unit,
    onOpenTree: () -> Unit,
    onMoveToCategory: () -> Unit,
    onExport: () -> Unit = {},
    onEnqueueDownload: (() -> Unit)? = null,
    onPickCover: () -> Unit,
    onClearCover: () -> Unit,
    onDelete: () -> Unit
) {
    val adaptive = LocalAdaptiveMetrics.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryText = if (isDark) {
        NovelColors.GlassOnDarkText.copy(alpha = 0.72f)
    } else {
        NovelColors.GlassOnLightText.copy(alpha = 0.65f)
    }
    val accent = MaterialTheme.colorScheme.primary

    AdaptiveGlassSheet(
        onDismissRequest = onDismiss,
        maxWidth = adaptive.maxDialogSheetWidth
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BookCover(
                book = book,
                modifier = Modifier
                    .width(46.dp)
                    .aspectRatio(0.72f),
                corner = RoundedCornerShape(10.dp),
                elevation = 4.dp,
                showBadges = false
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = book.title,
                    style = MaterialTheme.typography.titleLarge,
                    color = primaryText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${BookImportManager.sourceTypeLabel(book.sourceType)} · ${book.category} · ${book.readingProgressPercent.toInt()}%",
                    style = MaterialTheme.typography.bodySmall,
                    color = secondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        HorizontalDivider(
            color = if (isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.08f)
        )
        Spacer(Modifier.height(6.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 460.dp)
                .verticalScroll(rememberScrollState())
        ) {
            SimpleAction(
                icon = Icons.Rounded.Menu,
                label = "继续阅读",
                tint = accent,
                textColor = primaryText,
                isDark = isDark,
                onClick = onContinueReading
            )
            SimpleAction(
                icon = Icons.Rounded.FileUpload,
                label = "导出电子书（EPUB / TXT / MD）",
                tint = NovelColors.Mint,
                textColor = primaryText,
                isDark = isDark,
                onClick = onExport
            )
            if (book.sourceType == BookSourceType.BOLUOBAO && onEnqueueDownload != null) {
                SimpleAction(
                    icon = Icons.Rounded.Queue,
                    label = "加入批量下载队列",
                    tint = accent,
                    textColor = primaryText,
                    isDark = isDark,
                    onClick = onEnqueueDownload
                )
            }
            SimpleAction(
                icon = Icons.Rounded.CallMerge,
                label = "章节衍生图谱",
                tint = NovelColors.Teal,
                textColor = primaryText,
                isDark = isDark,
                onClick = onOpenTree
            )
            SimpleAction(
                icon = Icons.Rounded.DriveFileMove,
                label = "移动到书单",
                tint = NovelColors.Amber,
                textColor = primaryText,
                isDark = isDark,
                onClick = onMoveToCategory
            )
            if (book.sourceType != BookSourceType.BOLUOBAO) {
                SimpleAction(
                    icon = Icons.Rounded.Image,
                    label = if (book.coverUri.isNullOrBlank()) "设置封面" else "更换封面",
                    tint = NovelColors.Mint,
                    textColor = primaryText,
                    isDark = isDark,
                    onClick = onPickCover
                )
                if (!book.coverUri.isNullOrBlank()) {
                    SimpleAction(
                        icon = Icons.Rounded.HideImage,
                        label = "恢复默认封面",
                        tint = secondaryText,
                        textColor = primaryText,
                        isDark = isDark,
                        onClick = onClearCover
                    )
                }
            }
            SimpleAction(
                icon = Icons.Rounded.Delete,
                label = "删除本书",
                tint = MaterialTheme.colorScheme.error,
                textColor = MaterialTheme.colorScheme.error,
                isDark = isDark,
                onClick = onDelete
            )
        }
    }
}

private data class ShelfExportPending(
    val format: BookExportFormat,
    val includeIllustrations: Boolean,
    val allowPartial: Boolean,
    val fileName: String
)

@Composable
internal fun BookExportDialog(
    book: BookEntity,
    exportState: BookshelfExportState,
    onPrepare: () -> Unit,
    onExport: (uri: Uri, format: BookExportFormat, includeIllustrations: Boolean, allowPartial: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    LaunchedEffect(book.id) { onPrepare() }

    val adaptive = LocalAdaptiveMetrics.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryText = if (isDark) {
        NovelColors.GlassOnDarkText.copy(alpha = 0.72f)
    } else {
        NovelColors.GlassOnLightText.copy(alpha = 0.65f)
    }
    val accent = MaterialTheme.colorScheme.primary

    var selectedFormat by remember(book.id) { mutableStateOf(BookExportFormat.EPUB) }
    var includeIllustrations by remember(book.id) { mutableStateOf(true) }
    var pending by remember { mutableStateOf<ShelfExportPending?>(null) }
    var confirmPartial by remember { mutableStateOf<ShelfExportPending?>(null) }

    fun onUriPicked(uri: Uri?) {
        val choice = pending
        pending = null
        if (uri != null && choice != null) {
            onExport(uri, choice.format, choice.includeIllustrations, choice.allowPartial)
        }
    }

    val txtLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain"), ::onUriPicked)
    val mdLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown"), ::onUriPicked)
    val epubLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/epub+zip"), ::onUriPicked)

    fun launchPicker(choice: ShelfExportPending) {
        pending = choice
        when (choice.format) {
            BookExportFormat.TXT -> txtLauncher.launch(choice.fileName)
            BookExportFormat.MARKDOWN -> mdLauncher.launch(choice.fileName)
            BookExportFormat.EPUB -> epubLauncher.launch(choice.fileName)
        }
    }

    AdaptiveGlassDialog(
        onDismissRequest = { if (!exportState.exporting) onDismiss() },
        maxWidth = adaptive.maxDialogSheetWidth
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "导出电子书",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = primaryText
            )
            Text(
                text = if (exportState.loadingChapters) {
                    "《${book.title}》 · 正在统计章节..."
                } else {
                    "《${book.title}》 · 已缓存 ${exportState.readyChapters}/${exportState.totalChapters} 章"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = secondaryText
            )

            Text(
                text = "选择导出格式",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = primaryText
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
                        onClick = { if (!exportState.exporting) selectedFormat = format }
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
                                color = primaryText
                            )
                            Text(
                                text = "下载章节内插图并嵌入 EPUB，同图去重；单图失败自动占位且不中断导出。",
                                style = MaterialTheme.typography.bodySmall,
                                color = secondaryText
                            )
                        }
                        Switch(
                            checked = includeIllustrations,
                            onCheckedChange = { includeIllustrations = it },
                            enabled = !exportState.exporting
                        )
                    }
                }
            }

            if (exportState.exporting) {
                val prog = exportState.progress
                if (prog != null && prog.totalChapters > 0) {
                    LinearProgressIndicator(
                        progress = { prog.fraction },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = prog.message.ifBlank { "正在导出 ${prog.completedChapters}/${prog.totalChapters} 章" },
                        style = MaterialTheme.typography.bodySmall,
                        color = secondaryText
                    )
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }

            exportState.result?.let { res ->
                Surface(
                    color = accent.copy(alpha = if (isDark) 0.18f else 0.10f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = res.summaryMessage(),
                        style = MaterialTheme.typography.bodySmall,
                        color = accent,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            exportState.error?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)
            ) {
                GlassCapsuleButton(
                    text = "关闭",
                    filled = false,
                    enabled = !exportState.exporting,
                    onClick = onDismiss
                )
                GlassCapsuleButton(
                    text = "导出 ${selectedFormat.extension.uppercase()}",
                    icon = Icons.Rounded.FileUpload,
                    filled = true,
                    enabled = !exportState.loadingChapters && !exportState.exporting && exportState.readyChapters > 0,
                    onClick = {
                        val partial = exportState.missingChapters > 0
                        val safeTitle = book.title.replace(Regex("[\\\\/:*?\"<>|]"), "_")
                        val fileName = "${safeTitle}${if (partial) "_不完整" else ""}.${selectedFormat.extension}"
                        val choice = ShelfExportPending(
                            format = selectedFormat,
                            includeIllustrations = selectedFormat == BookExportFormat.EPUB && includeIllustrations,
                            allowPartial = partial,
                            fileName = fileName
                        )
                        if (partial) confirmPartial = choice else launchPicker(choice)
                    }
                )
            }
        }
    }

    confirmPartial?.let { choice ->
        AdaptiveGlassDialog(
            onDismissRequest = { confirmPartial = null },
            maxWidth = adaptive.maxDialogSheetWidth
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "本书尚有 ${exportState.missingChapters} 章未缓存",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = primaryText
                )
                Text(
                    text = "将仅导出已缓存的 ${exportState.readyChapters} 章正文，并在文件中附上缺章说明。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = secondaryText
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)
                ) {
                    GlassCapsuleButton(
                        text = "取消",
                        filled = false,
                        onClick = { confirmPartial = null }
                    )
                    GlassCapsuleButton(
                        text = "继续导出",
                        filled = true,
                        onClick = {
                            confirmPartial = null
                            launchPicker(choice)
                        }
                    )
                }
            }
        }
    }
}

@Composable
internal fun SfUpdatesCenterSheet(
    sfBooks: List<BookEntity>,
    updates: Map<String, ShelfUpdate>,
    checking: Boolean,
    onCheckUpdates: () -> Unit,
    onCancelCheck: () -> Unit,
    onDownloadAll: () -> Unit,
    onDownloadBook: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val adaptive = LocalAdaptiveMetrics.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryText = MaterialTheme.colorScheme.onSurfaceVariant
    val accent = MaterialTheme.colorScheme.primary

    val updatedPairs = remember(sfBooks, updates) {
        sfBooks.mapNotNull { book ->
            val update = updates[book.id]
            if (update != null && (update.hasAnyUpdates || update.error != null)) book to update else null
        }
    }
    val totalDownloadableBooks = updatedPairs.count { (_, u) -> u.hasDownloadableUpdates }
    val totalFreeChapters = updatedPairs.sumOf { (_, u) -> u.newFreeCount }
    val totalVipChapters = updatedPairs.sumOf { (_, u) -> u.newVipCount }

    AdaptiveGlassSheet(
        onDismissRequest = onDismiss,
        maxWidth = adaptive.maxDialogSheetWidth
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 580.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "菠萝包追更中心",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = primaryText
                    )
                    Text(
                        text = "共追踪 ${sfBooks.size} 本 · ${updatedPairs.size} 本有动态",
                        style = MaterialTheme.typography.bodySmall,
                        color = secondaryText
                    )
                }
                GlassCapsuleButton(
                    text = if (checking) "停止检查" else "检查更新",
                    icon = Icons.Rounded.Refresh,
                    filled = false,
                    onClick = { if (checking) onCancelCheck() else onCheckUpdates() }
                )
            }

            if (checking) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }

            if (totalFreeChapters > 0) {
                Surface(
                    color = accent.copy(alpha = if (isDark) 0.16f else 0.10f),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "共 $totalDownloadableBooks 本书有 $totalFreeChapters 章新增免费章节可离线补下载" +
                                (if (totalVipChapters > 0) "（另有 $totalVipChapters 章未购 VIP 将自动跳过）" else ""),
                            style = MaterialTheme.typography.bodySmall,
                            color = primaryText
                        )
                        GlassCapsuleButton(
                            text = "一键增量补下载（$totalFreeChapters 章）",
                            icon = Icons.Rounded.Download,
                            filled = true,
                            onClick = onDownloadAll,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            if (updatedPairs.isEmpty()) {
                Text(
                    text = if (checking) "正在逐本检查远端最新目录..." else "暂无待处理更新，点击右上角「检查更新」对比远端最新目录。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = secondaryText,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            } else {
                updatedPairs.forEach { (book, update) ->
                    Surface(
                        color = if (isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.035f),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = book.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = primaryText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (update.hasDownloadableUpdates) {
                                    GlassCapsuleButton(
                                        text = "补下 ${update.newFreeCount} 章",
                                        filled = false,
                                        onClick = { onDownloadBook(book.id) }
                                    )
                                }
                            }
                            if (update.error != null) {
                                Text(
                                    text = update.error,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            } else {
                                Text(
                                    text = "最新：${update.latest.ifBlank { "未知" }} · ${update.time}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = secondaryText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (update.newFreeCount > 0) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(NovelColors.Mint.copy(alpha = if (isDark) 0.22f else 0.14f))
                                                .padding(horizontal = 7.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = "新增可下 ${update.newFreeCount} 章",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (isDark) NovelColors.Mint else Color(0xFF0A7D56)
                                            )
                                        }
                                    }
                                    if (update.newVipCount > 0) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(NovelColors.Amber.copy(alpha = if (isDark) 0.22f else 0.14f))
                                                .padding(horizontal = 7.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = "新增 VIP ${update.newVipCount} 章",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (isDark) NovelColors.Amber else Color(0xFF9C5B00)
                                            )
                                        }
                                    }
                                }
                                if (update.addedTitles.isNotEmpty()) {
                                    Text(
                                        text = "新增章节：${update.addedTitles.take(3).joinToString(" / ")}" +
                                            (if (update.addedTitles.size > 3) " 等 ${update.addedTitles.size} 章" else ""),
                                        style = MaterialTheme.typography.labelSmall,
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

@Composable
internal fun SfBatchDownloadQueueSheet(
    queue: SfDownloadQueueState,
    safety: SfSafetyState,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRemoveBook: (String) -> Unit,
    onClearCompleted: () -> Unit,
    onClearAll: () -> Unit,
    onQuickExport: (String) -> Unit,
    onAcknowledgeCooldown: () -> Unit,
    onForceBypassSafety: () -> Unit,
    onDismiss: () -> Unit
) {
    val adaptive = LocalAdaptiveMetrics.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText

    AdaptiveGlassSheet(
        onDismissRequest = onDismiss,
        maxWidth = adaptive.maxDialogSheetWidth
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 580.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "批量下载队列（${queue.items.size}）",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = primaryText
            )
            SfDownloadQueuePanel(
                queue = queue,
                safety = safety,
                onPause = onPause,
                onResume = onResume,
                onRemoveBook = onRemoveBook,
                onClearCompleted = onClearCompleted,
                onClearAll = onClearAll,
                onQuickExport = onQuickExport,
                onAcknowledgeCooldown = onAcknowledgeCooldown,
                onForceBypassSafety = onForceBypassSafety
            )
        }
    }
}

@Composable
internal fun MoveToCategorySheet(
    bookTitle: String,
    categories: List<String>,
    currentCategory: String? = null,
    onDismiss: () -> Unit,
    onSelectCategory: (String) -> Unit
) {
    val adaptive = LocalAdaptiveMetrics.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryText = if (isDark) {
        NovelColors.GlassOnDarkText.copy(alpha = 0.72f)
    } else {
        NovelColors.GlassOnLightText.copy(alpha = 0.65f)
    }
    val accent = MaterialTheme.colorScheme.primary
    val targets = categories.filter { it != "全部" }

    AdaptiveGlassSheet(
        onDismissRequest = onDismiss,
        maxWidth = adaptive.maxDialogSheetWidth
    ) {
        Text(
            text = "移动《$bookTitle》到书单",
            style = MaterialTheme.typography.titleLarge,
            color = primaryText,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(10.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 360.dp)
                .verticalScroll(rememberScrollState())
        ) {
            if (targets.isEmpty()) {
                Text(
                    text = "暂无自定义书单，请先在书架顶部创建新书单。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = secondaryText,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            } else {
                targets.forEach { cat ->
                    val isCurrent = cat == currentCategory
                    SimpleAction(
                        icon = if (isCurrent) Icons.Rounded.Check else Icons.Rounded.DriveFileMove,
                        label = if (isCurrent) "$cat（当前）" else cat,
                        tint = if (isCurrent) accent else primaryText.copy(alpha = 0.85f),
                        textColor = if (isCurrent) accent else primaryText,
                        isDark = isDark,
                        onClick = { onSelectCategory(cat) }
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "提示：可在书架顶部「新建书单」创建更多分类",
            style = MaterialTheme.typography.bodySmall,
            color = secondaryText
        )
    }
}

@Composable
internal fun AddCategoryDialog(
    name: String,
    onNameChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val adaptive = LocalAdaptiveMetrics.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryText = if (isDark) {
        NovelColors.GlassOnDarkText.copy(alpha = 0.72f)
    } else {
        NovelColors.GlassOnLightText.copy(alpha = 0.65f)
    }

    AdaptiveGlassDialog(
        onDismissRequest = onDismiss,
        maxWidth = adaptive.maxDialogSheetWidth
    ) {
        Text(
            text = "新建书单",
            style = MaterialTheme.typography.titleLarge,
            color = primaryText
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = name,
            onValueChange = onNameChange,
            placeholder = {
                Text(
                    text = "如：奇幻 / 已读完 / AI 推演中",
                    color = secondaryText
                )
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = primaryText,
                unfocusedTextColor = primaryText,
                focusedBorderColor = MaterialTheme.colorScheme.primary,
                unfocusedBorderColor = if (isDark) Color.White.copy(alpha = 0.24f) else Color.Black.copy(alpha = 0.16f)
            ),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(18.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)
        ) {
            GlassCapsuleButton(
                text = "取消",
                filled = false,
                onClick = onDismiss
            )
            GlassCapsuleButton(
                text = "创建",
                filled = true,
                enabled = name.isNotBlank(),
                onClick = onConfirm
            )
        }
    }
}

@Composable
internal fun DeleteCategoryDialog(
    category: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val adaptive = LocalAdaptiveMetrics.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryText = if (isDark) {
        NovelColors.GlassOnDarkText.copy(alpha = 0.78f)
    } else {
        NovelColors.GlassOnLightText.copy(alpha = 0.72f)
    }

    AdaptiveGlassDialog(
        onDismissRequest = onDismiss,
        maxWidth = adaptive.maxDialogSheetWidth
    ) {
        Text(
            text = "删除书单「$category」？",
            style = MaterialTheme.typography.titleLarge,
            color = primaryText
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = "该书单将被删除，该书单下的书籍将保留在书架中（移至默认分类）。",
            style = MaterialTheme.typography.bodyMedium,
            color = secondaryText
        )
        Spacer(Modifier.height(18.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)
        ) {
            GlassCapsuleButton(
                text = "取消",
                filled = false,
                onClick = onDismiss
            )
            DestructiveCapsuleButton(
                text = "删除",
                onClick = onConfirm
            )
        }
    }
}

@Composable
internal fun DeleteBookDialog(
    bookTitle: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val adaptive = LocalAdaptiveMetrics.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryText = if (isDark) {
        NovelColors.GlassOnDarkText.copy(alpha = 0.78f)
    } else {
        NovelColors.GlassOnLightText.copy(alpha = 0.72f)
    }

    AdaptiveGlassDialog(
        onDismissRequest = onDismiss,
        maxWidth = adaptive.maxDialogSheetWidth
    ) {
        Text(
            text = "删除《$bookTitle》？",
            style = MaterialTheme.typography.titleLarge,
            color = primaryText
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = "章节、AI 续写与分支记录将一并删除，且不可恢复。",
            style = MaterialTheme.typography.bodyMedium,
            color = secondaryText
        )
        Spacer(Modifier.height(18.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)
        ) {
            GlassCapsuleButton(
                text = "取消",
                filled = false,
                onClick = onDismiss
            )
            DestructiveCapsuleButton(
                text = "删除",
                onClick = onConfirm
            )
        }
    }
}

@Composable
private fun DestructiveCapsuleButton(
    text: String,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(percent = 50)
    Box(
        modifier = Modifier
            .height(38.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.error)
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onError,
            maxLines = 1
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SimpleAction(
    icon: ImageVector,
    label: String,
    tint: Color,
    textColor: Color,
    isDark: Boolean,
    onClick: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .combinedClickable(onClick = onClick, onLongClick = onClick)
            .padding(vertical = 10.dp, horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(tint.copy(alpha = if (isDark) 0.20f else 0.12f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(12.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
