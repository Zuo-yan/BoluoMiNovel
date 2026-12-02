package com.novelai.assistant.ui.discover

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.novelai.assistant.data.sf.SfBrowseFilter
import com.novelai.assistant.data.sf.SfCategory
import com.novelai.assistant.data.sf.SfFinishFilter
import com.novelai.assistant.data.sf.SfSearchHistoryCodec
import com.novelai.assistant.data.sf.SfSearchHistoryStore
import com.novelai.assistant.data.sf.SfSearchResult
import com.novelai.assistant.data.sf.SfSessionRepository
import com.novelai.assistant.data.sf.SfSysTag
import com.novelai.assistant.data.sf.SfWordCountFilter
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

internal const val SF_BROWSE_PAGE_SIZE = 20

/**
 * 合并榜单/筛选/搜索分页结果并按作品 id 去重：
 * - 首屏与后续页均防重复 key 崩溃；
 * - 当返回条数不足一页或全部为重复项（无净新增）时立即停止分页。
 */
internal fun mergeDistinctBrowsePage(
    existing: List<SfSearchResult>,
    incoming: List<SfSearchResult>,
    pageSize: Int = SF_BROWSE_PAGE_SIZE
): Pair<List<SfSearchResult>, Boolean> {
    val merged = (existing + incoming).distinctBy { it.id }
    val added = merged.size > existing.size
    val hasMore = incoming.size >= pageSize && added
    return merged to hasMore
}

data class SfBrowseUiState(
    val busy: Boolean = false,
    val error: String? = null
)

@HiltViewModel
class SfBrowseViewModel @Inject constructor(
    private val session: SfSessionRepository,
    private val searchHistoryStore: SfSearchHistoryStore
) : ViewModel() {
    val safety = session.safety

    private val _state = MutableStateFlow(SfBrowseUiState())
    val state = _state.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery = _searchQuery.asStateFlow()

    private val _searchResults = MutableStateFlow<List<SfSearchResult>>(emptyList())
    val searchResults = _searchResults.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching = _isSearching.asStateFlow()

    private val _rankList = MutableStateFlow<List<SfSearchResult>>(emptyList())
    val rankList = _rankList.asStateFlow()

    private val _currentSort = MutableStateFlow("all")
    val currentSort = _currentSort.asStateFlow()

    val officialTags = MutableStateFlow<List<SfSysTag>>(emptyList())
    val categories = MutableStateFlow<List<SfCategory>>(emptyList())
    val hotSearchWords = MutableStateFlow<List<String>>(emptyList())

    val searchHistory: StateFlow<List<String>> = searchHistoryStore.history
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _browseFilter = MutableStateFlow(SfBrowseFilter())
    val browseFilter = _browseFilter.asStateFlow()

    val hasMoreBrowse = MutableStateFlow(true)
    val isBrowseLoadingMore = MutableStateFlow(false)

    private var browsePage = 1
    private var browseRevision = 0
    private var browseJob: Job? = null
    private var moreBrowseJob: Job? = null
    private var optionsJob: Job? = null

    fun search(query: String) {
        val cleaned = SfSearchHistoryCodec.normalizeQueryForSearch(query)
        if (cleaned.isBlank()) {
            loadRank()
            return
        }
        invalidateBrowsePage()
        browsePage = 1
        hasMoreBrowse.value = true
        _searchQuery.value = cleaned
        _isSearching.value = true
        _searchResults.value = emptyList()
        viewModelScope.launch {
            runCatching { searchHistoryStore.record(cleaned) }
        }
        val revision = browseRevision
        browseJob?.cancel()
        browseJob = viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null) }
            try {
                val results = session.search(cleaned)
                if (revision != browseRevision) return@launch
                val (distinct, hasMore) = mergeDistinctBrowsePage(emptyList(), results)
                _searchResults.value = distinct
                hasMoreBrowse.value = hasMore
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (revision == browseRevision) {
                    _state.update { it.copy(error = e.message ?: "搜索失败") }
                }
            } finally {
                if (revision == browseRevision) {
                    _state.update { it.copy(busy = false) }
                }
            }
        }
    }

    fun removeSearchHistory(keyword: String) {
        viewModelScope.launch {
            runCatching { searchHistoryStore.remove(keyword) }
        }
    }

    fun clearSearchHistory() {
        viewModelScope.launch {
            runCatching { searchHistoryStore.clear() }
        }
    }

    private fun clearSearch() {
        invalidateBrowsePage()
        _searchQuery.value = ""
        _searchResults.value = emptyList()
        _isSearching.value = false
    }

    fun loadRank(sort: String = _currentSort.value) {
        clearSearch()
        // Filtered browsing uses the supported category endpoint sorts, rather than
        // presenting a sales/week rank that the filtered endpoint does not provide.
        _currentSort.value = if (browseFilter.value.active && sort !in listOf("month", "latest")) "month" else sort
        browsePage = 1
        hasMoreBrowse.value = true
        _rankList.value = emptyList()
        val filter = browseFilter.value
        val selectedSort = currentSort.value
        val revision = browseRevision
        browseJob?.cancel()
        browseJob = viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null) }
            try {
                val list = browsePage(filter, selectedSort, 1)
                if (revision != browseRevision) return@launch
                val (distinct, hasMore) = mergeDistinctBrowsePage(emptyList(), list)
                _rankList.value = distinct
                hasMoreBrowse.value = hasMore
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (revision == browseRevision) {
                    _state.update { it.copy(error = e.message ?: "作品列表加载失败") }
                }
            } finally {
                if (revision == browseRevision) {
                    _state.update { it.copy(busy = false) }
                }
            }
        }
    }

    fun fetchOfficialTags() {
        val hasAll = officialTags.value.isNotEmpty() &&
            categories.value.isNotEmpty() &&
            hotSearchWords.value.isNotEmpty()
        if (optionsJob?.isActive == true || hasAll) return
        // 元数据（标签/分类/热词）彼此独立加载，单项失败绝不阻断其余项，也不覆盖作品列表的 error 状态。
        optionsJob = viewModelScope.launch {
            if (officialTags.value.isEmpty()) {
                try {
                    officialTags.value = session.fetchOfficialTags()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
            if (categories.value.isEmpty()) {
                try {
                    categories.value = session.fetchCategories()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
            if (hotSearchWords.value.isEmpty()) {
                try {
                    hotSearchWords.value = session.hotSearchWords()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
        }
    }

    fun selectCategory(categoryId: Int) {
        _browseFilter.update { it.copy(categoryId = categoryId) }
        loadRank()
    }

    fun selectFinishFilter(finishFilter: SfFinishFilter) {
        _browseFilter.update { it.copy(finishFilter = finishFilter) }
        loadRank()
    }

    fun selectWordCountFilter(wordCountFilter: SfWordCountFilter) {
        _browseFilter.update { it.copy(wordCountFilter = wordCountFilter) }
        loadRank()
    }

    fun loadMultiTagNovels(sysTagIds: List<Int>) {
        _browseFilter.update { it.copy(tagIds = sysTagIds.toSet()) }
        loadRank()
    }

    fun applySheetFilters(
        tagIds: Set<Int>,
        finishFilter: SfFinishFilter,
        wordCountFilter: SfWordCountFilter
    ) {
        _browseFilter.update {
            it.copy(
                tagIds = tagIds,
                finishFilter = finishFilter,
                wordCountFilter = wordCountFilter
            )
        }
        loadRank()
    }

    fun clearActiveSheetFilters() {
        _browseFilter.update {
            it.copy(
                tagIds = emptySet(),
                finishFilter = SfFinishFilter.ALL,
                wordCountFilter = SfWordCountFilter.ALL
            )
        }
        loadRank()
    }

    private fun invalidateBrowsePage() {
        browseRevision++
        moreBrowseJob?.cancel()
        isBrowseLoadingMore.value = false
    }

    private suspend fun browsePage(filter: SfBrowseFilter, sort: String, page: Int) =
        if (filter.active) session.browseFiltered(filter, page, if (sort == "latest") "updatetime" else "viewtimes")
        else session.browseRank(sort, page)

    fun loadMoreBrowse() {
        if (isBrowseLoadingMore.value || !hasMoreBrowse.value || state.value.busy) return
        val nextPage = browsePage + 1
        val revision = browseRevision
        val filter = browseFilter.value
        val sort = currentSort.value
        val searching = isSearching.value
        val query = searchQuery.value
        moreBrowseJob = viewModelScope.launch {
            isBrowseLoadingMore.value = true
            try {
                val newItems = if (searching) session.search(query, nextPage) else browsePage(filter, sort, nextPage)
                if (revision != browseRevision) return@launch
                if (newItems.isEmpty()) {
                    hasMoreBrowse.value = false
                } else {
                    val existing = if (searching) _searchResults.value else _rankList.value
                    val (merged, hasMore) = mergeDistinctBrowsePage(existing, newItems)
                    if (merged.size > existing.size) {
                        browsePage = nextPage
                        if (searching) {
                            _searchResults.value = merged
                        } else {
                            _rankList.value = merged
                        }
                    }
                    hasMoreBrowse.value = hasMore
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (revision == browseRevision) {
                    _state.update { it.copy(error = e.message ?: "下一页加载失败") }
                }
            } finally {
                if (revision == browseRevision) isBrowseLoadingMore.value = false
            }
        }
    }

    fun acknowledgeCooldown() {
        viewModelScope.launch {
            try {
                session.acknowledgeCooldown()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: "解除暂停失败") }
            }
        }
    }

    fun forceBypassSafety() {
        viewModelScope.launch { session.forceBypassSafety() }
    }
}
