package com.novelai.assistant.ui.discover

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.novelai.assistant.data.sf.SfOfficialAppLauncher
import com.novelai.assistant.ui.components.AdaptiveGlassDialog
import com.novelai.assistant.ui.components.AdaptiveGlassSheet
import com.novelai.assistant.ui.components.LocalAdaptiveMetrics

@Composable
internal fun SfCloudShelfSheet(
    bookTitle: String,
    state: SfCloudShelfState,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onSelect: (String) -> Unit
) {
    var showBookListGuide by remember { mutableStateOf(false) }
    AdaptiveGlassSheet(onDismissRequest = onDismiss, maxWidth = LocalAdaptiveMetrics.current.maxDialogSheetWidth) {
        Text("加入云端书架 · $bookTitle", style = MaterialTheme.typography.titleLarge)
        Text(
            text = "如需移出云端书架，请在菠萝包主页书卡右上角 ⋮ 菜单中操作。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp, bottom = 4.dp)
        )
        when {
            state.loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
            state.shelves.isEmpty() -> {
                Text(state.error ?: "账号暂无可选的云端书架分类", style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = onRetry) { Text("重新加载") }
            }
            else -> {
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
                    items(state.shelves, key = { it.id }) { shelf ->
                        val alreadyAdded = shelf.containsBook == true
                        ListItem(
                            headlineContent = { Text(if (shelf.isDefault) "${shelf.name}（默认）" else shelf.name) },
                            supportingContent = if (alreadyAdded) {
                                { Text("已在此分类", color = MaterialTheme.colorScheme.primary) }
                            } else {
                                null
                            },
                            leadingContent = {
                                Icon(if (alreadyAdded) Icons.Rounded.CheckCircle else Icons.Rounded.FolderOpen, null)
                            },
                            trailingContent = if (state.updatingShelfId == shelf.id) {
                                { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }
                            } else {
                                null
                            },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = if (alreadyAdded) Modifier else Modifier.clickable(
                                enabled = state.updatingShelfId == null,
                                onClick = { onSelect(shelf.id) }
                            )
                        )
                    }
                }
            }
        }
        TextButton(onClick = { showBookListGuide = true }) { Text("编辑我的菠萝包书单") }
    }
    if (showBookListGuide) {
        SfOfficialBookListGuide(onDismiss = { showBookListGuide = false })
    }
}

@Composable
private fun SfOfficialBookListGuide(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var unavailable by remember { mutableStateOf(false) }
    AdaptiveGlassDialog(onDismissRequest = onDismiss) {
        Text("编辑自建书单", style = MaterialTheme.typography.titleLarge)
        Text("在官方菠萝包 App 打开「我的 → 我的书单」，选择你创建的书单，在编辑页移出作品。")
        if (unavailable) {
            Text("这台设备未找到官方菠萝包 App。", color = MaterialTheme.colorScheme.error)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss) { Text("关闭") }
            TextButton(onClick = {
                if (SfOfficialAppLauncher.launchOfficialApp(context)) {
                    onDismiss()
                } else {
                    unavailable = true
                }
            }) { Text("打开官方菠萝包") }
        }
    }
}
