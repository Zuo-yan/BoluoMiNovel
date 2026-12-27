package com.novelai.assistant.ui.bookshelf

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items as listItems
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.OfflinePin
import androidx.compose.material.icons.rounded.Queue
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.ViewList
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.novelai.assistant.data.db.BookEntity
import com.novelai.assistant.data.db.BookSourceType
import com.novelai.assistant.data.importer.BookImportManager
import com.novelai.assistant.ui.components.AdaptiveCenteredContainer
import com.novelai.assistant.ui.components.BookshelfSortButton
import com.novelai.assistant.ui.components.EmptyState
import com.novelai.assistant.ui.components.GlassCapsuleButton
import com.novelai.assistant.ui.components.GlassCircleButton
import com.novelai.assistant.ui.components.GlassFilterPill
import com.novelai.assistant.ui.components.GlassSceneType
import com.novelai.assistant.ui.components.GlassSearchCapsule
import com.novelai.assistant.ui.components.GlassSectionCard
import com.novelai.assistant.ui.components.GlassWidgetSize
import com.novelai.assistant.ui.components.LargeTitleHeader
import com.novelai.assistant.ui.components.LiquidGlassBox
import com.novelai.assistant.ui.components.LocalAdaptiveMetrics
import com.novelai.assistant.ui.components.NovelMotion
import com.novelai.assistant.ui.components.adaptiveContentPadding
import com.novelai.assistant.ui.components.bottomBarContentPadding
import com.novelai.assistant.ui.components.tactileScale
import com.novelai.assistant.ui.theme.NovelColors
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BookshelfScreen(
    onOpenBook: (String) -> Unit,
    onOpenTree: (String) -> Unit,
    viewModel: BookshelfViewModel = hiltViewModel()
) {
    val books by viewModel.books.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val currentCategory by viewModel.currentCategory.collectAsStateWithLifecycle()
    val viewMode by viewModel.viewMode.collectAsStateWithLifecycle()
    val sortState by viewModel.sortState.collectAsStateWithLifecycle()
    val importing by viewModel.importing.collectAsStateWithLifecycle()
    val message by viewModel.importMessage.collectAsStateWithLifecycle()
    val sfUpdates by viewModel.sfUpdates.collectAsStateWithLifecycle()
    val checkingUpdates by viewModel.checkingUpdates.collectAsStateWithLifecycle()
    val downloadQueue by viewModel.downloadQueue.collectAsStateWithLifecycle()
    val safetyState by viewModel.safetyState.collectAsStateWithLifecycle()
    val exportState by viewModel.exportState.collectAsStateWithLifecycle()

    val adaptive = LocalAdaptiveMetrics.current
    val snackbarHostState = remember { SnackbarHostState() }
    val haptics = LocalHapticFeedback.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText

    var searchVisible by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var showAddCategory by remember { mutableStateOf(false) }
    var categoryToDelete by remember { mutableStateOf<String?>(null) }
    var newCategoryName by remember { mutableStateOf("") }
    var actionBook by remember { mutableStateOf<BookEntity?>(null) }
    var exportBook by remember { mutableStateOf<BookEntity?>(null) }
    var moveBook by remember { mutableStateOf<BookEntity?>(null) }
    var confirmDelete by remember { mutableStateOf<BookEntity?>(null) }
    var pendingCoverBookId by remember { mutableStateOf<String?>(null) }
    var showUpdatesSheet by remember { mutableStateOf(false) }
    var showOfflineCheck by remember { mutableStateOf(false) }
    var showQueueSheet by remember { mutableStateOf(false) }
    var multiSelectMode by remember { mutableStateOf(false) }
    var selectedBookIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    val displayedBooks = remember(books, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) books
        else books.filter {
            it.title.contains(q, ignoreCase = true) ||
                it.author.contains(q, ignoreCase = true) ||
                it.category.contains(q, ignoreCase = true)
        }
    }

    val sfBooks = remember(books) {
        books.filter { it.sourceType == BookSourceType.BOLUOBAO && it.id.startsWith("sf:") }
    }
    val visibleSfIds = remember(displayedBooks, sfBooks) {
        val downloadableIds = sfBooks.mapTo(HashSet()) { it.id }
        displayedBooks.mapNotNullTo(LinkedHashSet()) { it.id.takeIf(downloadableIds::contains) }
    }
    val visibleSelection = selectedBookIds.intersect(visibleSfIds)
    val updatedSfBooksCount = remember(sfBooks, sfUpdates) {
        sfBooks.count { sfUpdates[it.id]?.hasAnyUpdates == true }
    }
    val totalFreeUpdateChapters = remember(sfBooks, sfUpdates) {
        sfBooks.sumOf { sfUpdates[it.id]?.newFreeCount ?: 0 }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> viewModel.importBook(uri) }

    val coverPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        val bid = pendingCoverBookId
        if (bid != null && uri != null) {
            viewModel.setBookCover(bid, uri)
        }
        pendingCoverBookId = null
    }

    LaunchedEffect(message) {
        message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = bottomBarContentPadding(8.dp))
            )
        }
    ) { _ ->
        AdaptiveCenteredContainer(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
            maxWidth = adaptive.maxContentWidth
        ) {
            Column(Modifier.fillMaxSize()) {
                LargeTitleHeader(
                    title = "书架",
                    subtitle = when {
                        multiSelectMode -> "已选 ${visibleSelection.size} 本菠萝包书籍"
                        searchQuery.isNotBlank() -> "找到 ${displayedBooks.size} 本"
                        books.isEmpty() -> null
                        else -> "共 ${books.size} 本"
                    },
                    horizontalPadding = adaptive.horizontalPadding,
                    actions = {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            GlassCircleButton(
                                icon = if (searchVisible) Icons.Rounded.Close else Icons.Rounded.Search,
                                contentDescription = if (searchVisible) "关闭搜索" else "搜索书架",
                                onClick = {
                                    if (searchVisible) {
                                        searchVisible = false
                                        searchQuery = ""
                                    } else {
                                        searchVisible = true
                                    }
                                }
                            )
                            if (importing) {
                                LiquidGlassBox(
                                    modifier = Modifier.size(44.dp),
                                    cornerRadius = 22.dp,
                                    shape = CircleShape,
                                    widgetSize = GlassWidgetSize.SMALL,
                                    sceneType = GlassSceneType.IMMERSIVE,
                                    interactive = false,
                                    shadowElevation = 8.dp,
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp
                                    )
                                }
                            } else {
                                GlassCircleButton(
                                    icon = Icons.Rounded.UploadFile,
                                    contentDescription = "导入书籍",
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        importLauncher.launch(arrayOf("*/*"))
                                    }
                                )
                            }
                            GlassCircleButton(
                                icon = if (viewMode == ShelfViewMode.GRID) Icons.Rounded.ViewList else Icons.Rounded.GridView,
                                contentDescription = "切换视图",
                                onClick = {
                                    viewModel.setViewMode(
                                        if (viewMode == ShelfViewMode.GRID) ShelfViewMode.LIST else ShelfViewMode.GRID
                                    )
                                }
                            )
                            BookshelfSortButton(
                                sort = sortState.sort,
                                direction = sortState.direction,
                                onSort = viewModel::setSort,
                                onToggleDirection = viewModel::toggleSortDirection
                            )
                        }
                    }
                )

                AnimatedVisibility(
                    visible = searchVisible,
                    enter = fadeIn() + expandVertically(NovelMotion.expressiveSpring()),
                    exit = fadeOut() + shrinkVertically(NovelMotion.spatialSpring())
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = adaptive.horizontalPadding, vertical = 4.dp)
                    ) {
                        GlassSearchCapsule(
                            query = searchQuery,
                            placeholder = "搜索书名、作者或书单…",
                            onQueryChange = { searchQuery = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 560.dp)
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(end = adaptive.horizontalPadding),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LazyRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(start = adaptive.horizontalPadding, top = 6.dp, bottom = 6.dp)
                    ) {
                        listItems(categories) { cat ->
                            val isSelected = cat == currentCategory
                            val isCustom = cat != "全部"
                            GlassFilterPill(
                                label = cat,
                                selected = isSelected,
                                leadingIcon = if (isCustom && isSelected) Icons.Rounded.Close else null,
                                onClick = {
                                    if (isSelected && isCustom) categoryToDelete = cat
                                    else viewModel.selectCategory(cat)
                                }
                            )
                        }
                        item {
                            GlassFilterPill(
                                label = "书单",
                                selected = false,
                                leadingIcon = Icons.Rounded.Add,
                                onClick = { showAddCategory = true }
                            )
                        }
                    }

                    var downloadsExpanded by remember { mutableStateOf(false) }
                    Box {
                        GlassCircleButton(
                            icon = Icons.Rounded.Download,
                            contentDescription = "下载菜单",
                            tint = if (updatedSfBooksCount > 0 || downloadQueue.running || multiSelectMode)
                                MaterialTheme.colorScheme.primary else primaryText,
                            onClick = { downloadsExpanded = true }
                        )
                        DropdownMenu(expanded = downloadsExpanded, onDismissRequest = { downloadsExpanded = false }) {
                            if (sfBooks.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = {
                                        Text(when {
                                            checkingUpdates -> "正在检查更新"
                                            totalFreeUpdateChapters > 0 -> "追更（$updatedSfBooksCount 本 / +$totalFreeUpdateChapters 章）"
                                            updatedSfBooksCount > 0 -> "追更（$updatedSfBooksCount 本更新）"
                                            else -> "追更检查"
                                        })
                                    },
                                    leadingIcon = { Icon(Icons.Rounded.Refresh, contentDescription = null) },
                                    onClick = { downloadsExpanded = false; showUpdatesSheet = true }
                                )
                                DropdownMenuItem(
                                    text = { Text(if (multiSelectMode) "退出多选" else "批量下载多选") },
                                    leadingIcon = { Icon(Icons.Rounded.Checklist, contentDescription = null) },
                                    onClick = {
                                        downloadsExpanded = false
                                        multiSelectMode = !multiSelectMode
                                        if (!multiSelectMode) selectedBookIds = emptySet()
                                    }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("离线检查") },
                                leadingIcon = { Icon(Icons.Rounded.OfflinePin, contentDescription = null) },
                                onClick = {
                                    downloadsExpanded = false
                                    showOfflineCheck = true
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(when {
                                        downloadQueue.circuitBroken -> "下载队列（已暂停）"
                                        downloadQueue.running -> "下载中（${downloadQueue.pendingCount} 本）"
                                        downloadQueue.hasAnyItems -> "下载队列（${downloadQueue.items.size} 本）"
                                        else -> "下载队列"
                                    })
                                },
                                leadingIcon = { Icon(Icons.Rounded.Queue, contentDescription = null) },
                                onClick = { downloadsExpanded = false; showQueueSheet = true }
                            )
                        }
                    }
                }

                AnimatedVisibility(
                    visible = multiSelectMode,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Surface(
                        color = if (isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = adaptive.horizontalPadding, vertical = 4.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "已选 ${visibleSelection.size}/${visibleSfIds.size} 本",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = primaryText,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                enabled = visibleSfIds.isNotEmpty(),
                                onClick = { selectedBookIds = if (visibleSelection == visibleSfIds) emptySet() else visibleSfIds }
                            ) {
                                Text(if (visibleSfIds.isNotEmpty() && visibleSelection == visibleSfIds) "全不选" else "全选")
                            }
                            GlassCapsuleButton(
                                text = "加入队列",
                                icon = Icons.Rounded.Download,
                                filled = true,
                                enabled = visibleSelection.isNotEmpty(),
                                onClick = {
                                    val targets = visibleSelection
                                    multiSelectMode = false
                                    selectedBookIds = emptySet()
                                    viewModel.enqueueSelectedBooksForDownload(targets)
                                    showQueueSheet = true
                                }
                            )
                        }
                    }
                }

                Spacer(Modifier.height(4.dp))

                val shelfContentState = when {
                    displayedBooks.isEmpty() -> 0
                    viewMode == ShelfViewMode.GRID -> 1
                    else -> 2
                }
                AnimatedContent(
                    targetState = shelfContentState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    transitionSpec = {
                        (fadeIn(androidx.compose.animation.core.tween(210, easing = NovelMotion.fluidDecelerate)) +
                            scaleIn(initialScale = 0.98f, animationSpec = NovelMotion.spatialSpring())) togetherWith
                            (fadeOut(androidx.compose.animation.core.tween(140)) +
                                scaleOut(targetScale = 0.985f))
                    },
                    label = "bookshelfContentMode"
                ) { modeState ->
                    when (modeState) {
                        0 -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = adaptive.horizontalPadding)
                                    .padding(bottom = bottomBarContentPadding(12.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(
                                    modifier = Modifier.widthIn(max = 420.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    if (searchQuery.isNotBlank() && books.isNotEmpty()) {
                                        EmptyState(
                                            icon = Icons.Rounded.Search,
                                            title = "未找到「$searchQuery」",
                                            hint = "试试更换关键词，或清空搜索条件"
                                        )
                                        GlassCapsuleButton(
                                            text = "清空搜索",
                                            filled = false,
                                            onClick = { searchQuery = "" }
                                        )
                                    } else {
                                        EmptyState(
                                            icon = Icons.Rounded.UploadFile,
                                            title = if (currentCategory == "全部") "书架空空如也" else "「$currentCategory」书单为空",
                                            hint = if (currentCategory == "全部") {
                                                "点击右上角导入 TXT / Markdown / EPUB\n或在「菠萝包」页打开与下载书籍"
                                            } else {
                                                "长按书籍可将其移动到此书单"
                                            }
                                        )
                                        if (currentCategory == "全部") {
                                            GlassCapsuleButton(
                                                text = "导入本地书籍",
                                                icon = Icons.Rounded.UploadFile,
                                                filled = true,
                                                onClick = { importLauncher.launch(arrayOf("*/*")) }
                                            )
                                        } else {
                                            TextButton(
                                                onClick = { categoryToDelete = currentCategory }
                                            ) {
                                                Icon(
                                                    Icons.Rounded.DeleteOutline,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(16.dp),
                                                    tint = MaterialTheme.colorScheme.error
                                                )
                                                Spacer(Modifier.width(4.dp))
                                                Text("删除此书单", color = MaterialTheme.colorScheme.error)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        1 -> {
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(minSize = adaptive.bookshelfMinCardWidth),
                                contentPadding = adaptiveContentPadding(top = 8.dp, bottomExtra = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(if (adaptive.isTablet) 18.dp else 14.dp),
                                verticalArrangement = Arrangement.spacedBy(if (adaptive.isTablet) 22.dp else 18.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                gridItems(displayedBooks, key = { it.id }) { book ->
                                    val isSfSelectable = book.sourceType == BookSourceType.BOLUOBAO && book.id.startsWith("sf:")
                                    val isSelected = book.id in selectedBookIds
                                    val updateBadgeCount = sfUpdates[book.id]?.newFreeCount ?: 0
                                    ShelfCard(
                                        book = book,
                                        multiSelectMode = multiSelectMode,
                                        selectable = isSfSelectable,
                                        selected = isSelected,
                                        updateBadgeCount = updateBadgeCount,
                                        modifier = Modifier.animateItem(placementSpec = NovelMotion.itemPlacementSpec),
                                        onClick = {
                                            if (multiSelectMode) {
                                                if (isSfSelectable) {
                                                    selectedBookIds = if (isSelected) selectedBookIds - book.id else selectedBookIds + book.id
                                                }
                                            } else {
                                                onOpenBook(book.id)
                                            }
                                        },
                                        onLongPress = {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            actionBook = book
                                        }
                                    )
                                }
                            }
                        }
                        else -> {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(adaptive.listGridColumns),
                                contentPadding = adaptiveContentPadding(top = 8.dp, bottomExtra = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                gridItems(displayedBooks, key = { it.id }) { book ->
                                    val isSfSelectable = book.sourceType == BookSourceType.BOLUOBAO && book.id.startsWith("sf:")
                                    val isSelected = book.id in selectedBookIds
                                    val updateBadgeCount = sfUpdates[book.id]?.newFreeCount ?: 0
                                    ShelfRow(
                                        book = book,
                                        multiSelectMode = multiSelectMode,
                                        selectable = isSfSelectable,
                                        selected = isSelected,
                                        updateBadgeCount = updateBadgeCount,
                                        modifier = Modifier.animateItem(placementSpec = NovelMotion.itemPlacementSpec),
                                        onClick = {
                                            if (multiSelectMode) {
                                                if (isSfSelectable) {
                                                    selectedBookIds = if (isSelected) selectedBookIds - book.id else selectedBookIds + book.id
                                                }
                                            } else {
                                                onOpenBook(book.id)
                                            }
                                        },
                                        onLongPress = {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            actionBook = book
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 长按操作菜单
    actionBook?.let { book ->
        BookActionSheet(
            book = book,
            onDismiss = { actionBook = null },
            onContinueReading = {
                actionBook = null
                onOpenBook(book.id)
            },
            onOpenTree = {
                actionBook = null
                onOpenTree(book.id)
            },
            onMoveToCategory = {
                moveBook = book
                actionBook = null
            },
            onExport = {
                actionBook = null
                exportBook = book
            },
            onEnqueueDownload = if (book.sourceType == BookSourceType.BOLUOBAO && book.id.startsWith("sf:")) {
                {
                    actionBook = null
                    viewModel.enqueueSelectedBooksForDownload(setOf(book.id))
                    showQueueSheet = true
                }
            } else {
                null
            },
            onPickCover = {
                val bid = book.id
                actionBook = null
                pendingCoverBookId = bid
                coverPickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
            },
            onClearCover = {
                viewModel.clearBookCover(book.id)
                actionBook = null
            },
            onDelete = {
                actionBook = null
                confirmDelete = book
            }
        )
    }

    // 导出电子书弹窗（支持 EPUB 离线插图打包开关与进度统计）
    exportBook?.let { book ->
        BookExportDialog(
            book = book,
            exportState = exportState,
            onPrepare = { viewModel.prepareExportBook(book.id) },
            onExport = { uri, format, includeIllustrations, allowPartial ->
                viewModel.exportBook(book, uri, format, includeIllustrations, allowPartial)
            },
            onDismiss = {
                exportBook = null
                viewModel.clearExportState()
            }
        )
    }

    // 菠萝包追更中心与一键增量补下载
    if (showUpdatesSheet) {
        val visibleSfIds = remember(sfBooks) { sfBooks.map { it.id }.toSet() }
        SfUpdatesCenterSheet(
            sfBooks = sfBooks,
            updates = sfUpdates,
            checking = checkingUpdates,
            onCheckUpdates = { viewModel.checkSfUpdates(visibleSfIds) },
            onCancelCheck = { viewModel.cancelSfUpdateCheck() },
            onDownloadAll = {
                viewModel.downloadAllIncrementalUpdates(visibleSfIds)
                showUpdatesSheet = false
                showQueueSheet = true
            },
            onDownloadBook = { bookId ->
                viewModel.downloadBookIncrementalUpdate(bookId)
            },
            onDismiss = { showUpdatesSheet = false }
        )
    }

    if (showOfflineCheck) {
        val coverage by viewModel.sfOfflineCoverage.collectAsStateWithLifecycle(initialValue = null)
        val checkedBooks = remember(displayedBooks, visibleSfIds) {
            displayedBooks.filter { it.id in visibleSfIds }
        }
        val checkingCatalog by viewModel.checkingCatalog.collectAsStateWithLifecycle()
        val catalogErrors by viewModel.catalogErrors.collectAsStateWithLifecycle()
        SfOfflineCheckSheet(
            checkingCatalog = checkingCatalog,
            catalogErrors = catalogErrors,
            onCheckCatalog = viewModel::checkOfflineCatalog,
            books = checkedBooks,
            coverage = coverage,
            onDownload = { bookId ->
                viewModel.enqueueSelectedBooksForDownload(setOf(bookId))
                showOfflineCheck = false
            },
            onDismiss = { showOfflineCheck = false }
        )
    }

    // 多书批量下载队列弹窗
    if (showQueueSheet) {
        SfBatchDownloadQueueSheet(
            queue = downloadQueue,
            safety = safetyState,
            onPause = { viewModel.pauseDownloadQueue() },
            onResume = { viewModel.resumeDownloadQueue() },
            onRemoveBook = { viewModel.removeQueuedBook(it) },
            onClearCompleted = { viewModel.clearCompletedQueue() },
            onClearAll = { viewModel.clearDownloadQueue() },
            onQuickExport = { targetBookId ->
                val target = books.firstOrNull { it.id == targetBookId }
                if (target != null) {
                    showQueueSheet = false
                    exportBook = target
                }
            },
            onAcknowledgeCooldown = { viewModel.acknowledgeCooldown() },
            onForceBypassSafety = { viewModel.forceBypassSafety() },
            onDismiss = { showQueueSheet = false }
        )
    }

    // 移动到书单
    moveBook?.let { book ->
        MoveToCategorySheet(
            bookTitle = book.title,
            categories = categories,
            currentCategory = book.category,
            onDismiss = { moveBook = null },
            onSelectCategory = { cat ->
                viewModel.moveBookToCategory(book, cat)
                moveBook = null
            }
        )
    }

    // 新建书单
    if (showAddCategory) {
        AddCategoryDialog(
            name = newCategoryName,
            onNameChange = { newCategoryName = it },
            onDismiss = { showAddCategory = false },
            onConfirm = {
                viewModel.addCategory(newCategoryName)
                newCategoryName = ""
                showAddCategory = false
            }
        )
    }

    // 删除书单确认
    categoryToDelete?.let { cat ->
        DeleteCategoryDialog(
            category = cat,
            onDismiss = { categoryToDelete = null },
            onConfirm = {
                categoryToDelete = null
                viewModel.deleteCategory(cat)
            }
        )
    }

    // 确认删除
    confirmDelete?.let { book ->
        DeleteBookDialog(
            bookTitle = book.title,
            onDismiss = { confirmDelete = null },
            onConfirm = {
                viewModel.deleteBook(book)
                confirmDelete = null
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ShelfCard(
    book: BookEntity,
    multiSelectMode: Boolean = false,
    selectable: Boolean = false,
    selected: Boolean = false,
    updateBadgeCount: Int = 0,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val titleColor = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val subtitleColor = if (isDark) {
        NovelColors.GlassOnDarkText.copy(alpha = 0.68f)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val accent = MaterialTheme.colorScheme.primary
    val interactionSource = remember { MutableInteractionSource() }

    Column(
        modifier
            .fillMaxWidth()
            .alpha(if (multiSelectMode && !selectable) 0.45f else 1f)
            .tactileScale(interactionSource, pressedScale = 0.95f)
            .clip(RoundedCornerShape(18.dp))
            .combinedClickable(
                interactionSource = interactionSource,
                indication = androidx.compose.foundation.LocalIndication.current,
                onClick = onClick,
                onLongClick = onLongPress
            )
            .padding(bottom = 4.dp)
    ) {
        Box(Modifier.fillMaxWidth()) {
            BookCover(
                book = book,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.72f),
                corner = RoundedCornerShape(18.dp),
                elevation = 10.dp,
                showBadges = true
            )
            if (multiSelectMode && selectable) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(if (selected) accent else Color.Black.copy(alpha = 0.45f))
                        .border(1.5.dp, Color.White, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    if (selected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = "已选中",
                            tint = Color.White,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            } else if (updateBadgeCount > 0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(accent)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "+$updateBadgeCount",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = book.title,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = titleColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp)
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = "${book.readingProgressPercent.toInt()}% · ${formatTime(book.lastReadAt)}",
            style = MaterialTheme.typography.bodySmall,
            color = subtitleColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp)
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ShelfRow(
    book: BookEntity,
    multiSelectMode: Boolean = false,
    selectable: Boolean = false,
    selected: Boolean = false,
    updateBadgeCount: Int = 0,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryTextColor = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryTextColor = if (isDark) {
        NovelColors.GlassOnDarkText.copy(alpha = 0.72f)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val accentColor = MaterialTheme.colorScheme.primary
    val interactionSource = remember { MutableInteractionSource() }

    GlassSectionCard(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (multiSelectMode && !selectable) 0.45f else 1f)
            .tactileScale(interactionSource, pressedScale = 0.97f)
            .clip(RoundedCornerShape(20.dp))
            .combinedClickable(
                interactionSource = interactionSource,
                indication = androidx.compose.foundation.LocalIndication.current,
                onClick = onClick,
                onLongClick = onLongPress
            ),
        cornerRadius = 20.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (multiSelectMode && selectable) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(if (selected) accentColor else Color.Transparent)
                        .border(1.5.dp, if (selected) accentColor else secondaryTextColor, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    if (selected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = "已选中",
                            tint = Color.White,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
            }
            BookCover(
                book = book,
                modifier = Modifier
                    .width(56.dp)
                    .aspectRatio(0.72f),
                corner = RoundedCornerShape(12.dp),
                elevation = 4.dp,
                showBadges = false
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = book.title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = primaryTextColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (updateBadgeCount > 0) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(accentColor.copy(alpha = if (isDark) 0.24f else 0.14f))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "+$updateBadgeCount 章",
                                style = MaterialTheme.typography.labelSmall,
                                color = accentColor
                            )
                        }
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "${BookImportManager.sourceTypeLabel(book.sourceType)} · ${book.category} · ${formatTime(book.lastReadAt)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = secondaryTextColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(7.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    LinearProgressIndicator(
                        progress = { (book.readingProgressPercent / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier
                            .weight(1f)
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = accentColor,
                        trackColor = if (isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.08f)
                    )
                    Text(
                        text = "${book.readingProgressPercent.toInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = secondaryTextColor
                    )
                }
            }
        }
    }
}

private val BOOK_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")

private fun formatTime(ts: Long): String =
    if (ts <= 0) "未读"
    else Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()).format(BOOK_TIME_FORMATTER)
