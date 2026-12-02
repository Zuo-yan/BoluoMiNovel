package com.novelai.assistant.ui.discover

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.novelai.assistant.data.sf.SfBookListDetail
import com.novelai.assistant.data.sf.SfBookListEntry
import com.novelai.assistant.data.sf.SfBookListPage
import com.novelai.assistant.data.sf.SfSessionRepository
import com.novelai.assistant.ui.components.AdaptiveCenteredContainer
import com.novelai.assistant.ui.components.GlassCapsuleButton
import com.novelai.assistant.ui.components.GlassCircleButton
import com.novelai.assistant.ui.components.GlassScrollContainerScope
import com.novelai.assistant.ui.components.GlassSectionCard
import com.novelai.assistant.ui.components.LargeTitleHeader
import com.novelai.assistant.ui.components.LocalAdaptiveMetrics
import com.novelai.assistant.ui.components.SfAvatar
import com.novelai.assistant.ui.theme.NovelColors
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

internal const val SF_BOOK_LIST_PAGE_SIZE = 20

data class SfBookListDetailUiState(
    val detail: SfBookListDetail? = null,
    val entries: List<SfBookListEntry> = emptyList(),
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val page: Int = 0,
    val hasMore: Boolean = false,
    val error: String? = null,
    val fallbackNotice: String? = null
)

/**
 * 纯函数聚合书单首屏加载结果，明确区分：
 * 1) 作品接口成功返回空列表（直接展示空态，不回退旧预览）；
 * 2) 作品接口失败（有预览则展示降级提示，否则展示错误）；
 * 3) `remoteDetail == null` 且无缓存时 `totalBooks` 保持 0（未知总数），不把首屏 20 条误当成全部总数导致无法翻页。
 */
internal fun resolveBookListInitialState(
    listId: String,
    remoteDetail: SfBookListDetail?,
    previewDetail: SfBookListDetail?,
    fetchedPage: SfBookListPage?,
    novelsError: String?
): SfBookListDetailUiState {
    if (remoteDetail == null && fetchedPage == null) {
        val reason = novelsError?.ifBlank { null } ?: "无法读取完整书单"
        return if (previewDetail != null) {
            SfBookListDetailUiState(
                detail = previewDetail,
                entries = previewDetail.entries,
                loading = false,
                page = 1,
                hasMore = false,
                fallbackNotice = "远端书单完整接口暂不可用（$reason），当前展示已获取的 ${previewDetail.entries.size} 部预览作品。"
            )
        } else {
            SfBookListDetailUiState(
                loading = false,
                error = reason
            )
        }
    }

    val knownTotal = remoteDetail?.totalBooks
        ?: previewDetail?.totalBooks
        ?: 0

    val resolvedDetail = (remoteDetail ?: previewDetail ?: SfBookListDetail(
        id = listId,
        title = "读者书单 #$listId",
        summary = "",
        author = "菠萝包书单主",
        totalBooks = 0
    )).copy(totalBooks = knownTotal)

    if (fetchedPage != null) {
        val distinctEntries = fetchedPage.entries.distinctBy { it.book.id }
        val updatedTotal = if (knownTotal > 0) maxOf(knownTotal, distinctEntries.size) else 0
        val hasMore = fetchedPage.rawCount >= SF_BOOK_LIST_PAGE_SIZE &&
            distinctEntries.isNotEmpty() &&
            (updatedTotal == 0 || distinctEntries.size < updatedTotal)
        return SfBookListDetailUiState(
            detail = resolvedDetail.copy(totalBooks = updatedTotal),
            entries = distinctEntries,
            loading = false,
            page = 1,
            hasMore = hasMore,
            fallbackNotice = null
        )
    }

    // 作品分页接口失败，但详情或预览存在：降级展示内嵌/预览作品或错误
    val fallbackEntries = when {
        resolvedDetail.entries.isNotEmpty() -> resolvedDetail.entries
        previewDetail != null && previewDetail.entries.isNotEmpty() -> previewDetail.entries
        else -> emptyList()
    }
    val reason = novelsError?.ifBlank { null } ?: "网络异常"
    return if (fallbackEntries.isNotEmpty()) {
        SfBookListDetailUiState(
            detail = resolvedDetail,
            entries = fallbackEntries,
            loading = false,
            page = 1,
            hasMore = false,
            fallbackNotice = "书单作品分页接口暂不可用（$reason），以下展示已获取的 ${fallbackEntries.size} 部预览作品。"
        )
    } else {
        SfBookListDetailUiState(
            detail = resolvedDetail,
            entries = emptyList(),
            loading = false,
            page = 0,
            hasMore = false,
            error = "书单作品列表加载失败：$reason"
        )
    }
}

@HiltViewModel
class SfBookListDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val session: SfSessionRepository
) : ViewModel() {
    val listId: String = savedStateHandle.get<String>("listId").orEmpty().trim()

    private val _state = MutableStateFlow(SfBookListDetailUiState())
    val state = _state.asStateFlow()

    private var loadJob: Job? = null
    private var revision = 0

    init {
        load(refresh = true)
    }

    fun load(refresh: Boolean = false) {
        if (!refresh && (_state.value.loading || _state.value.loadingMore || !_state.value.hasMore)) return
        if (refresh) {
            loadJob?.cancel()
        }
        val gen = ++revision
        if (refresh) {
            val cached = session.cachedBookListPreview(listId)
            val previewDetail = cached?.let {
                SfBookListDetail(
                    id = it.id,
                    title = it.title,
                    summary = it.summary,
                    author = it.author,
                    totalBooks = it.totalBooks,
                    markCount = it.markCount,
                    recommendCount = it.recommendCount,
                    entries = it.books.map { book -> SfBookListEntry(book = book) }
                )
            }
            _state.value = SfBookListDetailUiState(
                detail = previewDetail,
                entries = previewDetail?.entries.orEmpty(),
                loading = true
            )
            loadJob = viewModelScope.launch {
                try {
                    val remoteDetail = try {
                        session.bookListDetail(listId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    if (gen != revision) return@launch

                    var novelsError: String? = null
                    val fetchedPage = try {
                        session.bookListNovelsPage(listId, page = 1, size = SF_BOOK_LIST_PAGE_SIZE)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        novelsError = e.message
                        null
                    }
                    if (gen != revision) return@launch

                    _state.value = resolveBookListInitialState(
                        listId = listId,
                        remoteDetail = remoteDetail,
                        previewDetail = previewDetail,
                        fetchedPage = fetchedPage,
                        novelsError = novelsError
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (gen == revision) {
                        val current = _state.value
                        if (current.entries.isNotEmpty()) {
                            _state.value = current.copy(
                                loading = false,
                                fallbackNotice = "完整书单加载失败（${e.message ?: "网络异常"}），当前展示预览作品。"
                            )
                        } else {
                            _state.value = current.copy(
                                loading = false,
                                error = e.message ?: "书单加载失败"
                            )
                        }
                    }
                }
            }
        } else {
            val current = _state.value
            val nextPage = current.page + 1
            _state.value = current.copy(loadingMore = true, error = null)
            loadJob = viewModelScope.launch {
                try {
                    val more = session.bookListNovelsPage(listId, page = nextPage, size = SF_BOOK_LIST_PAGE_SIZE)
                    if (gen != revision) return@launch
                    val merged = (current.entries + more.entries).distinctBy { it.book.id }
                    val added = merged.size > current.entries.size
                    val knownTotal = current.detail?.totalBooks ?: 0
                    val hasMore = added && more.rawCount >= SF_BOOK_LIST_PAGE_SIZE &&
                        (knownTotal == 0 || merged.size < knownTotal)
                    _state.value = current.copy(
                        entries = merged,
                        loadingMore = false,
                        page = nextPage,
                        hasMore = hasMore
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (gen == revision) {
                        _state.value = current.copy(
                            loadingMore = false,
                            error = e.message ?: "加载更多作品失败"
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun SfBookListDetailScreen(
    onBack: () -> Unit,
    onOpenBookDetail: (String) -> Unit,
    viewModel: SfBookListDetailViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val adaptive = LocalAdaptiveMetrics.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryText = MaterialTheme.colorScheme.onSurfaceVariant
    val accentText = MaterialTheme.colorScheme.primary
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val detail = state.detail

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
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    GlassCircleButton(
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "返回",
                        onClick = onBack
                    )
                    LargeTitleHeader(
                        title = detail?.title?.ifBlank { "书单详情" } ?: "书单详情",
                        subtitle = detail?.let {
                            val countText = when {
                                it.totalBooks > 0 -> "共 ${it.totalBooks} 部作品"
                                state.entries.isNotEmpty() -> "已加载 ${state.entries.size} 部作品"
                                else -> null
                            }
                            listOfNotNull(
                                it.author.takeIf { a -> a.isNotBlank() }?.let { a -> "单主：$a" },
                                countText
                            ).joinToString(" · ")
                        } ?: "正在加载书单内容",
                        horizontalPadding = 0.dp,
                        modifier = Modifier.weight(1f)
                    ) {
                        GlassCircleButton(
                            icon = Icons.Rounded.Refresh,
                            contentDescription = "刷新",
                            onClick = { if (!state.loading) viewModel.load(refresh = true) },
                            tint = if (state.loading) secondaryText.copy(alpha = 0.45f) else primaryText
                        )
                    }
                }
            }

            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                val extraSide = ((maxWidth - adaptive.maxContentWidth) / 2).coerceAtLeast(0.dp)
                val horizontalPad = adaptive.horizontalPadding + extraSide
                val columns = adaptive.listGridColumns

                GlassScrollContainerScope {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(columns),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = horizontalPad,
                            end = horizontalPad,
                            top = 8.dp,
                            bottom = navBottom + 24.dp
                        ),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (state.loading) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                            }
                        }

                        if (detail != null) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                GlassSectionCard(contentPadding = PaddingValues(16.dp)) {
                                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            SfAvatar(
                                                avatarUrl = detail.authorAvatar,
                                                name = detail.author,
                                                modifier = Modifier.size(32.dp)
                                            )
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    text = detail.author.ifBlank { "菠萝包书单主" },
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = primaryText
                                                )
                                                val stats = buildList {
                                                    if (detail.totalBooks > 0) add("收录 ${detail.totalBooks} 部")
                                                    else if (state.entries.isNotEmpty()) add("已载入 ${state.entries.size} 部")
                                                    if (detail.markCount > 0) add("收藏 ${detail.markCount}")
                                                    if (detail.recommendCount > 0) add("推荐 ${detail.recommendCount}")
                                                    if (detail.lastUpdateTime.isNotBlank()) add("更新 ${detail.lastUpdateTime.take(10)}")
                                                }.joinToString(" · ")
                                                if (stats.isNotBlank()) {
                                                    Text(
                                                        text = stats,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = secondaryText
                                                    )
                                                }
                                            }
                                        }
                                        if (detail.summary.isNotBlank()) {
                                            Text(
                                                text = detail.summary,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = primaryText.copy(alpha = 0.88f)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        state.fallbackNotice?.let { notice ->
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(NovelColors.Amber.copy(alpha = if (isDark) 0.16f else 0.10f))
                                        .border(
                                            0.7.dp,
                                            NovelColors.Amber.copy(alpha = 0.35f),
                                            RoundedCornerShape(14.dp)
                                        )
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Info,
                                        contentDescription = null,
                                        tint = NovelColors.Amber,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = notice,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = primaryText
                                    )
                                }
                            }
                        }

                        items(state.entries, key = { "entry:${it.book.id}" }) { entry ->
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                SfSearchResultCard(
                                    item = entry.book,
                                    onClick = { onOpenBookDetail("sf:${entry.book.id}") }
                                )
                                if (entry.note.isNotBlank() || entry.recommendCount > 0) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(
                                                if (isDark) Color.White.copy(alpha = 0.05f)
                                                else Color.Black.copy(alpha = 0.035f)
                                            )
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "单主评语",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = accentText
                                            )
                                            if (entry.recommendCount > 0) {
                                                Text(
                                                    text = "赞同 ${entry.recommendCount}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = secondaryText
                                                )
                                            }
                                        }
                                        if (entry.note.isNotBlank()) {
                                            Text(
                                                text = entry.note,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = primaryText.copy(alpha = 0.85f)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        state.error?.let { err ->
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                GlassSectionCard(contentPadding = PaddingValues(16.dp)) {
                                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Text(
                                            text = err,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                        GlassCapsuleButton(
                                            text = "重试",
                                            onClick = { viewModel.load(refresh = state.entries.isEmpty()) },
                                            filled = false
                                        )
                                    }
                                }
                            }
                        }

                        if (!state.loading && state.error == null) {
                            if (state.entries.isEmpty()) {
                                item(span = { GridItemSpan(maxLineSpan) }) {
                                    GlassSectionCard(contentPadding = PaddingValues(24.dp)) {
                                        Column(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.AutoStories,
                                                contentDescription = null,
                                                tint = secondaryText,
                                                modifier = Modifier.size(36.dp)
                                            )
                                            Text(
                                                text = "该书单暂未收录可展示的作品",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = secondaryText
                                            )
                                        }
                                    }
                                }
                            } else if (state.hasMore) {
                                item(span = { GridItemSpan(maxLineSpan) }) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (state.loadingMore) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(18.dp),
                                                    strokeWidth = 2.dp
                                                )
                                                Text(
                                                    text = "正在加载更多书单作品…",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = secondaryText
                                                )
                                            }
                                        } else {
                                            GlassCapsuleButton(
                                                text = "加载更多作品",
                                                onClick = { viewModel.load(refresh = false) },
                                                filled = false
                                            )
                                        }
                                    }
                                }
                            } else {
                                item(span = { GridItemSpan(maxLineSpan) }) {
                                    Text(
                                        text = "已展示书单中全部 ${state.entries.size} 部作品",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = secondaryText,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 12.dp)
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
