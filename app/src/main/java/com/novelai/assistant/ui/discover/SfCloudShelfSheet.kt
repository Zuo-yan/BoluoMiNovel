package com.novelai.assistant.ui.discover

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.novelai.assistant.data.sf.SfOfficialAppLauncher
import com.novelai.assistant.ui.components.AdaptiveGlassDialog
import com.novelai.assistant.ui.components.AdaptiveGlassSheet
import com.novelai.assistant.ui.components.GlassCapsuleButton
import com.novelai.assistant.ui.components.LocalAdaptiveMetrics

@Composable
internal fun SfCloudShelfSheet(
    bookTitle: String,
    state: SfCloudShelfState,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onSelect: (String) -> Unit,
    onCreateShelf: ((String) -> Unit)? = null,
    onRenameShelf: ((String, String) -> Unit)? = null
) {
    var showBookListGuide by remember { mutableStateOf(false) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var renamingShelf by remember { mutableStateOf<Pair<String, String>?>(null) }

    AdaptiveGlassSheet(onDismissRequest = onDismiss, maxWidth = LocalAdaptiveMetrics.current.maxDialogSheetWidth) {
        Text("加入云端书架 · $bookTitle", style = MaterialTheme.typography.titleLarge)
        Text(
            text = "如需移出或移动书架分组，可在菠萝包主页书卡右上角 ⋮ 菜单中操作。",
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
                            trailingContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (onRenameShelf != null && !shelf.isDefault) {
                                        IconButton(
                                            onClick = { renamingShelf = shelf.id to shelf.name },
                                            enabled = state.updatingShelfId == null
                                        ) {
                                            Icon(Icons.Rounded.Edit, contentDescription = "重命名 ${shelf.name}")
                                        }
                                    }
                                    if (state.updatingShelfId == shelf.id) {
                                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                    }
                                }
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
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (onCreateShelf != null) {
                TextButton(onClick = { showCreateDialog = true }) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("新建分组")
                }
            }
            TextButton(onClick = { showBookListGuide = true }) { Text("编辑我的菠萝包书单") }
        }
    }
    if (showBookListGuide) {
        SfOfficialBookListGuide(onDismiss = { showBookListGuide = false })
    }
    if (showCreateDialog && onCreateShelf != null) {
        SfCreateCloudShelfDialog(
            busy = state.updatingShelfId != null,
            onDismiss = { showCreateDialog = false },
            onConfirm = { name ->
                showCreateDialog = false
                onCreateShelf(name)
            }
        )
    }
    renamingShelf?.let { (id, currentName) ->
        if (onRenameShelf != null) {
            SfRenameCloudShelfDialog(
                currentName = currentName,
                busy = state.updatingShelfId != null,
                onDismiss = { renamingShelf = null },
                onConfirm = { newName ->
                    renamingShelf = null
                    onRenameShelf(id, newName)
                }
            )
        }
    }
}

@Composable
internal fun SfCreateCloudShelfDialog(
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    AdaptiveGlassDialog(onDismissRequest = onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("新建云端书架分组", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            OutlinedTextField(
                value = name,
                onValueChange = { if (it.length <= 24) name = it },
                label = { Text("分组名称（最多 24 字）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassCapsuleButton(text = "取消", onClick = onDismiss, filled = false, modifier = Modifier.weight(1f))
                GlassCapsuleButton(
                    text = if (busy) "创建中..." else "确认新建",
                    onClick = { onConfirm(name.trim()) },
                    filled = true,
                    enabled = !busy && name.trim().isNotEmpty(),
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
internal fun SfRenameCloudShelfDialog(
    currentName: String,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var name by remember(currentName) { mutableStateOf(currentName) }
    AdaptiveGlassDialog(onDismissRequest = onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("重命名书架分组", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            OutlinedTextField(
                value = name,
                onValueChange = { if (it.length <= 24) name = it },
                label = { Text("新的分组名称") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassCapsuleButton(text = "取消", onClick = onDismiss, filled = false, modifier = Modifier.weight(1f))
                GlassCapsuleButton(
                    text = if (busy) "保存中..." else "确认重命名",
                    onClick = { onConfirm(name.trim()) },
                    filled = true,
                    enabled = !busy && name.trim().isNotEmpty() && name.trim() != currentName,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
internal fun SfMoveCloudShelfDialog(
    bookTitle: String,
    currentShelfId: String,
    shelves: List<Pair<String, String>>,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSelectTarget: (String) -> Unit
) {
    val targets = shelves.filter { it.first != currentShelfId }
    AdaptiveGlassDialog(onDismissRequest = onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("移动《$bookTitle》到分组", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            if (targets.isEmpty()) {
                Text("暂无其他书架分组，请先新建分组。", style = MaterialTheme.typography.bodyMedium)
            } else {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                    items(targets, key = { it.first }) { (id, name) ->
                        ListItem(
                            headlineContent = { Text(name) },
                            leadingContent = { Icon(Icons.Rounded.DriveFileMove, null) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable(enabled = !busy) { onSelectTarget(id) }
                        )
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        }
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
