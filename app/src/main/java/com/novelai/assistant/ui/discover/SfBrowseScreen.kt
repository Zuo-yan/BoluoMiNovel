package com.novelai.assistant.ui.discover

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Badge
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.novelai.assistant.data.fetcher.SfacgFetcher
import com.novelai.assistant.data.sf.SfCategory
import com.novelai.assistant.data.sf.SfFinishFilter
import com.novelai.assistant.data.sf.SfSearchHistoryCodec
import com.novelai.assistant.data.sf.SfWordCountFilter
import com.novelai.assistant.ui.components.AdaptiveCenteredContainer
import com.novelai.assistant.ui.components.AdaptiveGlassSheet
import com.novelai.assistant.ui.components.GlassCapsuleButton
import com.novelai.assistant.ui.components.GlassCircleButton
import com.novelai.assistant.ui.components.GlassFilterPill
import com.novelai.assistant.ui.components.GlassScrollContainerScope
import com.novelai.assistant.ui.components.GlassSearchCapsule
import com.novelai.assistant.ui.components.GlassSectionCard
import com.novelai.assistant.ui.components.LocalAdaptiveMetrics
import com.novelai.assistant.ui.theme.NovelColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SfBrowseScreen(
    onBack: () -> Unit,
    onOpenBookDetail: (String) -> Unit,
    viewModel: SfBrowseViewModel = hiltViewModel()
) {
    val searchResults by viewModel.searchResults.collectAsStateWithLifecycle()
    val isSearching by viewModel.isSearching.collectAsStateWithLifecycle()
    val rankList by viewModel.rankList.collectAsStateWithLifecycle()
    val currentSort by viewModel.currentSort.collectAsStateWithLifecycle()
    val officialTags by viewModel.officialTags.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val hotSearchWords by viewModel.hotSearchWords.collectAsStateWithLifecycle()
    val searchHistory by viewModel.searchHistory.collectAsStateWithLifecycle()
    val browseFilter by viewModel.browseFilter.collectAsStateWithLifecycle()
    val hasMoreBrowse by viewModel.hasMoreBrowse.collectAsStateWithLifecycle()
    val isBrowseLoadingMore by viewModel.isBrowseLoadingMore.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val safety by viewModel.safety.collectAsStateWithLifecycle()

    var searchInput by remember { mutableStateOf("") }
    val selectedTagIds = browseFilter.tagIds
    val activeFilterCount = browseFilter.activeSheetFilterCount
    var showTagFilterSheet by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.fetchOfficialTags()
        if (rankList.isEmpty() && !isSearching) {
            viewModel.loadRank("all")
        }
    }

    val adaptive = LocalAdaptiveMetrics.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryText = MaterialTheme.colorScheme.onSurfaceVariant
    val accentText = MaterialTheme.colorScheme.primary
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val displayList = if (isSearching) searchResults else rankList

    fun submitSearch(raw: String = searchInput) {
        val trimmed = raw.trim()
        searchInput = trimmed
        val extracted = SfacgFetcher.extractBookId(trimmed)
        if (extracted != null) {
            onOpenBookDetail("sf:$extracted")
        } else if (trimmed.isNotBlank()) {
            viewModel.search(trimmed)
        }
    }

    val historySuggestions = remember(searchHistory, searchInput) {
        SfSearchHistoryCodec.filterSuggestions(searchHistory, searchInput)
    }
    val effectiveHotWords = remember(hotSearchWords, officialTags) {
        if (hotSearchWords.isNotEmpty()) hotSearchWords.take(10)
        else officialTags.take(8).map { it.name }
    }
    val hotWordIsTagFallback = hotSearchWords.isEmpty() && effectiveHotWords.isNotEmpty()

    Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { _ ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            AdaptiveCenteredContainer(
                maxWidth = adaptive.maxContentWidth,
                horizontalPadding = adaptive.horizontalPadding
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp, bottom = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        GlassCircleButton(
                            icon = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "返回",
                            onClick = onBack
                        )
                        GlassSearchCapsule(
                            query = searchInput,
                            placeholder = "搜索书名 / 作者 / 题材 / 书号",
                            onQueryChange = {
                                searchInput = it
                                if (it.isEmpty() && isSearching) {
                                    viewModel.loadRank()
                                }
                            },
                            onSearch = { if (!state.busy) submitSearch() },
                            modifier = Modifier
                                .weight(1f)
                                .widthIn(max = 640.dp),
                            trailingContent = {
                                if (searchInput.isNotBlank()) {
                                    IconButton(
                                        onClick = { if (!state.busy) submitSearch() },
                                        modifier = Modifier.size(30.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Search,
                                            contentDescription = "执行搜索",
                                            tint = accentText,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        )
                        Box {
                            GlassCircleButton(
                                icon = Icons.Rounded.FilterList,
                                contentDescription = "多维筛选",
                                onClick = { showTagFilterSheet = true },
                                tint = if (activeFilterCount > 0) accentText else primaryText
                            )
                            if (activeFilterCount > 0) {
                                Badge(
                                    modifier = Modifier.align(Alignment.TopEnd)
                                ) {
                                    Text("$activeFilterCount")
                                }
                            }
                        }
                        GlassCircleButton(
                            icon = Icons.Rounded.Refresh,
                            contentDescription = "刷新",
                            onClick = {
                                if (!state.busy) {
                                    if (isSearching) {
                                        viewModel.search(searchInput.trim())
                                    } else {
                                        viewModel.loadRank(currentSort)
                                    }
                                    viewModel.fetchOfficialTags()
                                }
                            },
                            tint = if (state.busy) secondaryText.copy(alpha = 0.45f) else primaryText
                        )
                    }

                    SfSafetyNotice(
                        protection = safety,
                        onAcknowledgeCooldown = { viewModel.acknowledgeCooldown() },
                        onForceBypass = { viewModel.forceBypassSafety() }
                    )

                    // 输入联想：基于本地搜索历史实时匹配
                    if (searchInput.isNotBlank() && historySuggestions.isNotEmpty() && !isSearching) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.History,
                                contentDescription = null,
                                tint = secondaryText,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "历史联想",
                                style = MaterialTheme.typography.labelSmall,
                                color = secondaryText
                            )
                            historySuggestions.forEach { suggestion ->
                                GlassFilterPill(
                                    label = suggestion,
                                    selected = false,
                                    onClick = { submitSearch(suggestion) }
                                )
                            }
                        }
                    }

                    // 搜索热词与本地搜索历史快捷栏（非搜索结果态下展示）
                    if (!isSearching && searchInput.isBlank()) {
                        if (effectiveHotWords.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.LocalFireDepartment,
                                    contentDescription = null,
                                    tint = NovelColors.Amber,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = if (hotWordIsTagFallback) "热门标签" else "热搜",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = secondaryText
                                )
                                effectiveHotWords.forEach { word ->
                                    GlassFilterPill(
                                        label = word,
                                        selected = false,
                                        onClick = { submitSearch(word) }
                                    )
                                }
                            }
                        }

                        if (searchHistory.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.History,
                                    contentDescription = null,
                                    tint = secondaryText,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = "最近",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = secondaryText
                                )
                                searchHistory.forEach { historyItem ->
                                    SfSearchHistoryChip(
                                        keyword = historyItem,
                                        onClick = { submitSearch(historyItem) },
                                        onRemove = { viewModel.removeSearchHistory(historyItem) }
                                    )
                                }
                                TextButton(
                                    onClick = { viewModel.clearSearchHistory() },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                ) {
                                    Text("清空", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }

                    // 分类栏
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        (listOf(SfCategory(0, "全部")) + categories).forEach { cat ->
                            GlassFilterPill(
                                label = cat.name,
                                selected = browseFilter.categoryId == cat.id && !isSearching,
                                onClick = {
                                    searchInput = ""
                                    viewModel.selectCategory(cat.id)
                                }
                            )
                        }
                    }

                    // 榜单维度 / 筛选排序栏
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val sorts = if (browseFilter.active) {
                            listOf("month" to "人气最高", "latest" to "最新更新")
                        } else {
                            listOf(
                                "all" to "畅销总榜",
                                "newhit" to "新书榜",
                                "ticket" to "月票榜",
                                "mark" to "收藏榜",
                                "month" to "人气月榜",
                                "week" to "飙升周榜",
                                "finish" to "完结榜",
                                "latest" to "最新更新"
                            )
                        }
                        sorts.forEach { (sortKey, label) ->
                            GlassFilterPill(
                                label = label,
                                selected = currentSort == sortKey && !isSearching,
                                onClick = {
                                    searchInput = ""
                                    viewModel.loadRank(sortKey)
                                }
                            )
                        }
                    }

                    // 快捷连载/完结与字数区间筛选栏
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SfFinishFilter.entries.filter { it != SfFinishFilter.ALL }.forEach { status ->
                            val selected = browseFilter.finishFilter == status && !isSearching
                            GlassFilterPill(
                                label = status.label,
                                selected = selected,
                                onClick = {
                                    searchInput = ""
                                    viewModel.selectFinishFilter(
                                        if (selected) SfFinishFilter.ALL else status
                                    )
                                }
                            )
                        }
                        SfWordCountFilter.entries.filter { it != SfWordCountFilter.ALL }.forEach { range ->
                            val selected = browseFilter.wordCountFilter == range && !isSearching
                            GlassFilterPill(
                                label = range.label,
                                selected = selected,
                                onClick = {
                                    searchInput = ""
                                    viewModel.selectWordCountFilter(
                                        if (selected) SfWordCountFilter.ALL else range
                                    )
                                }
                            )
                        }
                    }

                    // 已选条件摘要（状态 / 字数 / 标签）
                    if (activeFilterCount > 0) {
                        val idToName = remember(officialTags) { officialTags.associate { it.id to it.name } }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "已选筛选：",
                                style = MaterialTheme.typography.labelMedium,
                                color = accentText
                            )
                            if (browseFilter.finishFilter != SfFinishFilter.ALL) {
                                GlassFilterPill(
                                    label = browseFilter.finishFilter.label,
                                    selected = true,
                                    leadingIcon = Icons.Rounded.Close,
                                    onClick = {
                                        searchInput = ""
                                        viewModel.selectFinishFilter(SfFinishFilter.ALL)
                                    }
                                )
                            }
                            if (browseFilter.wordCountFilter != SfWordCountFilter.ALL) {
                                GlassFilterPill(
                                    label = browseFilter.wordCountFilter.label,
                                    selected = true,
                                    leadingIcon = Icons.Rounded.Close,
                                    onClick = {
                                        searchInput = ""
                                        viewModel.selectWordCountFilter(SfWordCountFilter.ALL)
                                    }
                                )
                            }
                            selectedTagIds.forEach { tagId ->
                                GlassFilterPill(
                                    label = idToName[tagId] ?: "标签$tagId",
                                    selected = true,
                                    leadingIcon = Icons.Rounded.Close,
                                    onClick = {
                                        val updated = selectedTagIds - tagId
                                        searchInput = ""
                                        viewModel.loadMultiTagNovels(updated.toList())
                                    }
                                )
                            }
                            TextButton(
                                onClick = {
                                    searchInput = ""
                                    viewModel.clearActiveSheetFilters()
                                },
                                contentPadding = PaddingValues(horizontal = 6.dp)
                            ) {
                                Text("清空筛选", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }

                    if (state.busy) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    state.error?.let { error ->
                        Text(
                            text = error,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            if (displayList.isNotEmpty()) {
                BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    val extraSide = ((maxWidth - adaptive.maxContentWidth) / 2).coerceAtLeast(0.dp)
                    val horizontalPad = adaptive.horizontalPadding + extraSide

                    GlassScrollContainerScope {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(adaptive.listGridColumns),
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = horizontalPad,
                                end = horizontalPad,
                                top = 6.dp,
                                bottom = navBottom + 24.dp
                            ),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(displayList, key = { it.id }) { item ->
                                SfSearchResultCard(
                                    item = item,
                                    onClick = { onOpenBookDetail("sf:${item.id}") }
                                )
                            }

                            if (hasMoreBrowse) {
                                item(span = { GridItemSpan(maxLineSpan) }) {
                                    LaunchedEffect(displayList.size) {
                                        if (!isBrowseLoadingMore) {
                                            viewModel.loadMoreBrowse()
                                        }
                                    }
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 12.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (isBrowseLoadingMore) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(18.dp),
                                                    strokeWidth = 2.dp
                                                )
                                                Text(
                                                    text = "正在加载下一页...",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = secondaryText
                                                )
                                            }
                                        } else {
                                            GlassCapsuleButton(
                                                text = "点击加载更多",
                                                onClick = { viewModel.loadMoreBrowse() },
                                                filled = false
                                            )
                                        }
                                    }
                                }
                            } else {
                                item(span = { GridItemSpan(maxLineSpan) }) {
                                    Text(
                                        text = "已翻到底部啦 ~",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = secondaryText,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            } else if (!state.busy) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    AdaptiveCenteredContainer(maxWidth = adaptive.maxDialogSheetWidth) {
                        GlassSectionCard(contentPadding = PaddingValues(24.dp)) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SearchOff,
                                    contentDescription = null,
                                    tint = secondaryText,
                                    modifier = Modifier.size(46.dp)
                                )
                                Text(
                                    text = if (isSearching) {
                                        "未找到匹配书籍"
                                    } else {
                                        "没有同时符合当前分类、状态、字数与标签的作品，可放宽条件后重试。"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = secondaryText,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showTagFilterSheet) {
        var tempSelectedTags by remember(selectedTagIds) { mutableStateOf(selectedTagIds) }
        var tempFinish by remember(browseFilter.finishFilter) { mutableStateOf(browseFilter.finishFilter) }
        var tempWordCount by remember(browseFilter.wordCountFilter) { mutableStateOf(browseFilter.wordCountFilter) }
        val tagAccent = if (isDark) Color(0xFFFF7B81) else Color(0xFFE53935)
        val tempTotalCount = tempSelectedTags.size +
            (if (tempFinish != SfFinishFilter.ALL) 1 else 0) +
            (if (tempWordCount != SfWordCountFilter.ALL) 1 else 0)

        AdaptiveGlassSheet(
            onDismissRequest = { showTagFilterSheet = false },
            maxWidth = 600.dp
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "多维作品筛选",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = primaryText
                )
                Text(
                    text = "支持按连载/完结、字数区间与多个官方标签组合筛选，分类条件会同步保留。",
                    style = MaterialTheme.typography.bodySmall,
                    color = secondaryText
                )

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "连载状态",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = primaryText
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SfFinishFilter.entries.forEach { status ->
                            GlassFilterPill(
                                label = status.label,
                                selected = tempFinish == status,
                                onClick = { tempFinish = status }
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "作品字数",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = primaryText
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SfWordCountFilter.entries.forEach { range ->
                            GlassFilterPill(
                                label = range.label,
                                selected = tempWordCount == range,
                                onClick = { tempWordCount = range }
                            )
                        }
                    }
                }

                Text(
                    text = "官方作品标签（多选交集）",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = tagAccent
                )

                if (officialTags.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(160.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(104.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(officialTags, key = { it.id }) { tag ->
                            val isSelected = tempSelectedTags.contains(tag.id)
                            val pillBg = when {
                                isSelected -> tagAccent.copy(alpha = if (isDark) 0.24f else 0.12f)
                                isDark -> Color.White.copy(alpha = 0.08f)
                                else -> Color.Black.copy(alpha = 0.04f)
                            }
                            val pillBorder = if (isSelected) {
                                tagAccent
                            } else if (isDark) {
                                Color.White.copy(alpha = 0.16f)
                            } else {
                                Color.Black.copy(alpha = 0.10f)
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(pillBg)
                                    .border(
                                        width = 1.dp,
                                        color = pillBorder,
                                        shape = RoundedCornerShape(20.dp)
                                    )
                                    .clickable {
                                        tempSelectedTags = if (isSelected) {
                                            tempSelectedTags - tag.id
                                        } else {
                                            tempSelectedTags + tag.id
                                        }
                                    }
                                    .padding(vertical = 10.dp, horizontal = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = tag.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontSize = 13.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isSelected) tagAccent else primaryText,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    GlassCapsuleButton(
                        text = "重置",
                        onClick = {
                            tempSelectedTags = emptySet()
                            tempFinish = SfFinishFilter.ALL
                            tempWordCount = SfWordCountFilter.ALL
                        },
                        filled = false,
                        modifier = Modifier.weight(1f)
                    )
                    GlassCapsuleButton(
                        text = "确定" + if (tempTotalCount > 0) " ($tempTotalCount)" else "",
                        onClick = {
                            showTagFilterSheet = false
                            searchInput = ""
                            viewModel.applySheetFilters(
                                tagIds = tempSelectedTags,
                                finishFilter = tempFinish,
                                wordCountFilter = tempWordCount
                            )
                        },
                        filled = true,
                        modifier = Modifier.weight(1.4f)
                    )
                }
            }
        }
    }
}

@Composable
private fun SfSearchHistoryChip(
    keyword: String,
    onClick: () -> Unit,
    onRemove: () -> Unit
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val bg = if (isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.045f)
    val border = if (isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.09f)
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryText = MaterialTheme.colorScheme.onSurfaceVariant

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .border(0.7.dp, border, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(start = 10.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = keyword,
            style = MaterialTheme.typography.labelMedium,
            color = primaryText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 140.dp)
        )
        Box(
            modifier = Modifier
                .size(18.dp)
                .clip(RoundedCornerShape(9.dp))
                .clickable(onClick = onRemove),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "删除历史 $keyword",
                tint = secondaryText,
                modifier = Modifier.size(12.dp)
            )
        }
    }
}
