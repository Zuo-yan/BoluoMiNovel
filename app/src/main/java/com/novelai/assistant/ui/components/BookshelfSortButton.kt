package com.novelai.assistant.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.novelai.assistant.data.prefs.BookshelfSort
import com.novelai.assistant.data.prefs.SortDirection

@Composable
fun BookshelfSortButton(
    sort: BookshelfSort,
    onSort: (BookshelfSort) -> Unit,
    size: Dp = 44.dp,
    direction: SortDirection = sort.defaultDirection,
    onToggleDirection: (() -> Unit)? = null
) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box {
            GlassCircleButton(
                icon = Icons.AutoMirrored.Rounded.Sort,
                contentDescription = "书架排序，当前${sort.label}（${direction.label}）",
                size = size,
                onClick = { expanded = true }
            )
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                BookshelfSort.entries.forEach { option ->
                    val isCurrent = option == sort
                    DropdownMenuItem(
                        text = {
                            Text(
                                if (isCurrent) "${option.label}（${direction.label}）" else option.label
                            )
                        },
                        trailingIcon = if (isCurrent) {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = "当前排序",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        } else {
                            null
                        },
                        onClick = {
                            expanded = false
                            onSort(option)
                        }
                    )
                }
            }
        }
        if (onToggleDirection != null) {
            GlassCircleButton(
                icon = if (direction == SortDirection.DESC) Icons.Rounded.ArrowDownward else Icons.Rounded.ArrowUpward,
                contentDescription = "切换正倒序，当前${direction.label}",
                size = size,
                onClick = onToggleDirection
            )
        }
    }
}
