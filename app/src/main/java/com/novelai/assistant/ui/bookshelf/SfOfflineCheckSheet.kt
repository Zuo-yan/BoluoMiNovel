package com.novelai.assistant.ui.bookshelf

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.novelai.assistant.data.db.BookEntity
import com.novelai.assistant.data.db.SfOfflineBookCoverage
import com.novelai.assistant.ui.components.AdaptiveGlassSheet
import com.novelai.assistant.ui.components.LocalAdaptiveMetrics
import com.novelai.assistant.ui.theme.NovelColors

@Composable
internal fun SfOfflineCheckSheet(
    books: List<BookEntity>,
    coverage: Map<String, SfOfflineBookCoverage>?,
    checkingCatalog: String?,
    catalogErrors: Map<String, String>,
    onCheckCatalog: (String) -> Unit,
    onDownload: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val adaptive = LocalAdaptiveMetrics.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primary = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondary = primary.copy(alpha = 0.75f)

    AdaptiveGlassSheet(onDismissRequest = onDismiss, maxWidth = adaptive.maxDialogSheetWidth) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("离线检查", color = primary, style = MaterialTheme.typography.titleLarge)
            when {
                books.isEmpty() -> Text("当前筛选下没有菠萝包书籍", color = secondary)
                coverage == null -> Text("正在检查本机目录…", color = secondary)
                else -> {
                    Text("统计本机目录中的章节正文", color = secondary, style = MaterialTheme.typography.bodySmall)
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(books, key = { it.id }) { book ->
                            val entry = coverage[book.id]
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                HorizontalDivider(color = primary.copy(alpha = 0.13f))
                                Text(book.title, color = primary, fontWeight = FontWeight.SemiBold)
                                if (entry == null) {
                                    Text(
                                        catalogErrors[book.id] ?: "暂无本机目录",
                                        color = secondary,
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    TextButton(
                                        enabled = checkingCatalog == null,
                                        onClick = { onCheckCatalog(book.id) },
                                        modifier = Modifier.align(Alignment.End)
                                    ) {
                                        Text(if (checkingCatalog == book.id) "正在获取目录…" else "获取目录并检查")
                                    }
                                } else {
                                    Text(
                                        "已下载 ${entry.downloaded} 章 · 临时缓存 ${entry.temporaryCached} 章",
                                        color = secondary,
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    if (entry.missingFree + entry.missingVip > 0) {
                                        Text(
                                            "免费缺章 ${entry.missingFree} · VIP 缺章 ${entry.missingVip}",
                                            color = secondary,
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                    }
                                    if (entry.missingFree > 0) {
                                        TextButton(
                                            onClick = { onDownload(book.id) },
                                            modifier = Modifier.align(Alignment.End)
                                        ) { Text("补下载免费缺章") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
