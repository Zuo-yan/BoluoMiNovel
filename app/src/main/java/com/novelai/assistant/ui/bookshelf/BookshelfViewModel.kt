package com.novelai.assistant.ui.bookshelf

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.novelai.assistant.data.db.BookEntity
import com.novelai.assistant.data.db.BookSourceType
import com.novelai.assistant.data.db.NovelDatabase
import com.novelai.assistant.data.importer.BookImportManager
import com.novelai.assistant.data.prefs.BookshelfPreferences
import com.novelai.assistant.data.prefs.BookshelfSort
import com.novelai.assistant.data.prefs.BookshelfSortState
import com.novelai.assistant.data.prefs.SortDirection
import com.novelai.assistant.data.repository.BookRepository
import com.novelai.assistant.data.repository.CategoryRepository
import com.novelai.assistant.data.sf.BookExportFormat
import com.novelai.assistant.data.sf.BookExportProgress
import com.novelai.assistant.data.sf.BookExportResult
import com.novelai.assistant.data.sf.BookExporter
import com.novelai.assistant.data.sf.SfDownloadManager
import com.novelai.assistant.data.sf.SfDownloadQueueState
import com.novelai.assistant.data.sf.SfException
import com.novelai.assistant.data.sf.SfFailureKind
import com.novelai.assistant.data.sf.SfIncrementalDiff
import com.novelai.assistant.data.sf.SfLibraryRepository
import com.novelai.assistant.data.sf.SfSafetyState
import com.novelai.assistant.data.sf.SfSessionRepository
import com.novelai.assistant.data.sf.SfUpdateCheckStore
import com.novelai.assistant.data.sf.ShelfUpdate
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.Collator
import java.util.Locale
import javax.inject.Inject

enum class ShelfViewMode { GRID, LIST }

data class BookshelfExportState(
    val bookId: String = "",
    val loadingChapters: Boolean = false,
    val totalChapters: Int = 0,
    val readyChapters: Int = 0,
    val exporting: Boolean = false,
    val progress: BookExportProgress? = null,
    val result: BookExportResult? = null,
    val error: String? = null
) {
    val missingChapters: Int get() = (totalChapters - readyChapters).coerceAtLeast(0)
}

internal fun sortLocalBooks(
    books: List<BookEntity>,
    sort: BookshelfSort,
    direction: SortDirection = sort.defaultDirection
): List<BookEntity> {
    if (books.size <= 1) return books
    val collator = Collator.getInstance(Locale.CHINA)
    val asc = direction == SortDirection.ASC
    return when (sort) {
        BookshelfSort.RECENTLY_READ -> {
            val read = books.filter { it.lastReadAt > 0L }
            val unread = books.filter { it.lastReadAt <= 0L }
            val sortedRead = if (asc) {
                read.sortedWith(compareBy<BookEntity> { it.lastReadAt }.thenBy { it.createdAt })
            } else {
                read.sortedWith(compareByDescending<BookEntity> { it.lastReadAt }.thenByDescending { it.createdAt })
            }
            sortedRead + unread
        }
        BookshelfSort.DATE_ADDED -> {
            if (asc) {
                books.sortedBy { it.bookshelfAddedAt ?: it.createdAt }
            } else {
                books.sortedByDescending { it.bookshelfAddedAt ?: it.createdAt }
            }
        }
        BookshelfSort.TITLE -> {
            books.sortedWith { a, b ->
                val cmp = collator.compare(a.title, b.title)
                if (asc) cmp else -cmp
            }
        }
        BookshelfSort.AUTHOR -> {
            val withAuthor = books.filter { it.author.isNotBlank() }
            val noAuthor = books.filter { it.author.isBlank() }
            val sorted = withAuthor.sortedWith { a, b ->
                val cmp = collator.compare(a.author, b.author)
                val finalCmp = if (cmp != 0) cmp else collator.compare(a.title, b.title)
                if (asc) finalCmp else -finalCmp
            }
            sorted + noAuthor
        }
        BookshelfSort.PROGRESS -> {
            if (asc) {
                books.sortedWith(compareBy<BookEntity> { it.readingProgressPercent }.thenBy { it.title })
            } else {
                books.sortedWith(compareByDescending<BookEntity> { it.readingProgressPercent }.thenBy { it.title })
            }
        }
        BookshelfSort.CHAPTER_COUNT -> {
            if (asc) {
                books.sortedWith(compareBy<BookEntity> { it.totalChapters }.thenBy { it.title })
            } else {
                books.sortedWith(compareByDescending<BookEntity> { it.totalChapters }.thenBy { it.title })
            }
        }
    }
}

@HiltViewModel
class BookshelfViewModel @Inject constructor(
    private val bookRepository: BookRepository,
    private val categoryRepository: CategoryRepository,
    private val preferences: BookshelfPreferences,
    private val sfLibrary: SfLibraryRepository,
    private val sfDownloads: SfDownloadManager,
    private val sfUpdateStore: SfUpdateCheckStore,
    private val sfSession: SfSessionRepository,
    private val db: NovelDatabase,
    @ApplicationContext private val context: Context
) : ViewModel() {

    private val selectedCategory = MutableStateFlow("全部")
    private val viewModeInternal = MutableStateFlow(ShelfViewMode.GRID)
    val viewMode: StateFlow<ShelfViewMode> = viewModeInternal.asStateFlow()

    private val allBooks = bookRepository.observeBooks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val categories: StateFlow<List<String>> = categoryRepository.observeCategories()
        .map { cats -> listOf("全部") + cats.map { it.name } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), listOf("全部"))

    val currentCategory: StateFlow<String> = selectedCategory.asStateFlow()
    val sortState: StateFlow<BookshelfSortState> = preferences.localSortState
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), BookshelfSortState())

    val books: StateFlow<List<BookEntity>> =
        combine(allBooks, selectedCategory, sortState) { list, cat, order ->
            val categoryBooks = if (cat == "全部") list else list.filter { it.category == cat }
            sortLocalBooks(categoryBooks, order.sort, order.direction)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val sfUpdates: StateFlow<Map<String, ShelfUpdate>> = sfUpdateStore.updates
    val sfOfflineCoverage = sfLibrary.observeOfflineCoverage()
    private val _checkingCatalog = MutableStateFlow<String?>(null)
    val checkingCatalog = _checkingCatalog.asStateFlow()
    private val _catalogErrors = MutableStateFlow<Map<String, String>>(emptyMap())
    val catalogErrors = _catalogErrors.asStateFlow()

    fun checkOfflineCatalog(bookId: String) {
        if (!bookId.startsWith("sf:") || !_checkingCatalog.compareAndSet(null, bookId)) return
        _catalogErrors.update { it - bookId }
        viewModelScope.launch {
            try {
                sfLibrary.ensureLocalCatalog(bookId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _catalogErrors.update { it + (bookId to (e.message ?: "获取目录失败，请重试")) }
            } finally {
                _checkingCatalog.value = null
            }
        }
    }

    val downloadQueue: StateFlow<SfDownloadQueueState> = sfDownloads.queue
    val safetyState: StateFlow<SfSafetyState> = sfSession.safety

    private val _checkingUpdates = MutableStateFlow(false)
    val checkingUpdates: StateFlow<Boolean> = _checkingUpdates.asStateFlow()

    private val _exportState = MutableStateFlow(BookshelfExportState())
    val exportState: StateFlow<BookshelfExportState> = _exportState.asStateFlow()

    private val _importMessage = MutableStateFlow<String?>(null)
    val importMessage: StateFlow<String?> = _importMessage.asStateFlow()

    private val _importing = MutableStateFlow(false)
    val importing: StateFlow<Boolean> = _importing.asStateFlow()

    private var updateCheckJob: Job? = null
    private var exportJob: Job? = null

    fun setViewMode(mode: ShelfViewMode) { viewModeInternal.value = mode }

    fun setSort(sort: BookshelfSort) {
        viewModelScope.launch { preferences.setLocalSort(sort) }
    }

    fun toggleSortDirection() {
        viewModelScope.launch { preferences.toggleLocalSortDirection() }
    }

    fun selectCategory(name: String) { selectedCategory.value = name }

    fun importBook(uri: Uri?) {
        if (uri == null || _importing.value) return
        viewModelScope.launch {
            _importing.value = true
            try {
                when (val result = bookRepository.import(uri)) {
                    is BookImportManager.ImportResult.Success ->
                        _importMessage.value = "《${result.title}》导入成功，共 ${result.chapterCount} 章"
                    is BookImportManager.ImportResult.Failure ->
                        _importMessage.value = result.message
                }
            } finally {
                _importing.value = false
            }
        }
    }

    fun consumeMessage() { _importMessage.value = null }

    fun deleteBook(book: BookEntity) {
        viewModelScope.launch { bookRepository.deleteBook(book.id) }
    }

    fun moveBookToCategory(book: BookEntity, category: String) {
        viewModelScope.launch { bookRepository.updateCategory(book.id, category) }
    }

    fun addCategory(name: String) {
        if (name.isBlank()) return
        viewModelScope.launch { categoryRepository.addCategory(name) }
    }

    fun deleteCategory(name: String) {
        if (name == "全部" || name.isBlank()) return
        viewModelScope.launch {
            categoryRepository.deleteCategoryByName(name)
            bookRepository.resetCategoryBooks(name)
            if (selectedCategory.value == name) {
                selectedCategory.value = "全部"
            }
        }
    }

    fun setBookCover(bookId: String, uri: Uri) {
        viewModelScope.launch {
            val ok = bookRepository.setManualCover(bookId, uri)
            _importMessage.value = if (ok) "封面设置成功" else "封面设置失败，请重试"
        }
    }

    fun clearBookCover(bookId: String) {
        viewModelScope.launch {
            bookRepository.clearManualCover(bookId)
            _importMessage.value = "已恢复默认封面"
        }
    }

    /**
     * 检查书架中所有菠萝包书籍的增量更新，区分新增免费可下载章节与新增未购 VIP 章节。
     */
    fun checkSfUpdates(targetBookIds: Set<String>? = null) {
        if (_checkingUpdates.value) return
        val sfBooks = allBooks.value.filter {
            it.sourceType == BookSourceType.BOLUOBAO &&
                it.id.startsWith("sf:") &&
                (targetBookIds == null || it.id in targetBookIds)
        }
        if (sfBooks.isEmpty()) {
            _importMessage.value = "当前书架分类中暂无菠萝包书籍"
            return
        }
        _checkingUpdates.value = true
        updateCheckJob = viewModelScope.launch {
            var succeededCount = 0
            var failedCount = 0
            var updatedBooksCount = 0
            var totalNewFree = 0
            var totalNewVip = 0
            var stoppedReason: String? = null
            var wasCancelled = false
            try {
                for (book in sfBooks) {
                    ensureActive()
                    try {
                        val res = sfLibrary.checkBookIncrementalUpdate(book.id, sfUpdates.value[book.id])
                        sfUpdateStore.put(book.id, res.shelfUpdate)
                        succeededCount++
                        if (res.diff.hasUpdates) {
                            updatedBooksCount++
                            totalNewFree += res.diff.newFreeCount
                            totalNewVip += res.diff.newVipCount
                        }
                    } catch (e: CancellationException) {
                        wasCancelled = true
                        throw e
                    } catch (e: Exception) {
                        failedCount++
                        sfUpdateStore.put(
                            book.id,
                            (sfUpdates.value[book.id] ?: ShelfUpdate(bookTitle = book.title))
                                .copy(error = e.message ?: "检查失败", bookTitle = book.title)
                        )
                        if (e is SfException && e.kind in listOf(
                                SfFailureKind.RISK,
                                SfFailureKind.RATE_LIMIT,
                                SfFailureKind.AUTH,
                                SfFailureKind.CLIENT,
                                SfFailureKind.COOLDOWN
                            )
                        ) {
                            stoppedReason = e.message ?: "触发保护机制，已停止继续检查"
                            break
                        }
                    }
                }
            } finally {
                _checkingUpdates.value = false
                _importMessage.value = when {
                    wasCancelled -> if (succeededCount > 0) "已停止追更检查（已完成 $succeededCount 本）" else "已取消追更检查"
                    stoppedReason != null -> stoppedReason
                    succeededCount == 0 && failedCount > 0 -> "追更失败：$failedCount 本均检查失败，请检查网络后重试"
                    updatedBooksCount > 0 -> buildString {
                        append("追更完成：$updatedBooksCount 本有更新")
                        if (totalNewFree > 0) append("，新增可下 $totalNewFree 章")
                        if (totalNewVip > 0) append("，新增 VIP $totalNewVip 章")
                        if (failedCount > 0) append("（另有 $failedCount 本检查失败）")
                    }
                    failedCount > 0 -> "追更完成：成功检查 $succeededCount 本无更新，另有 $failedCount 本检查失败"
                    else -> "追更完成：${sfBooks.size} 本菠萝包书籍均已是最新"
                }
            }
        }
    }

    fun cancelSfUpdateCheck() {
        updateCheckJob?.cancel()
    }

    /**
     * 一键增量补下载：仅把尚未缓存的新增免费/可下载章节加入批量下载队列，绝不重复下载已缓存章节或绕过 VIP。
     */
    fun downloadAllIncrementalUpdates(targetBookIds: Set<String>? = null) {
        viewModelScope.launch {
            try {
                val sfBookIds = targetBookIds ?: books.value
                    .filter { it.sourceType == BookSourceType.BOLUOBAO && it.id.startsWith("sf:") }
                    .map { it.id }
                    .toSet()
                val snapshot = sfUpdates.value
                val entries = mutableListOf<Pair<String, List<String>>>()
                var totalChapters = 0
                withContext(Dispatchers.IO) {
                    for ((bookId, update) in snapshot) {
                        if (bookId !in sfBookIds) continue
                        val targets = SfIncrementalDiff.filterDownloadableTargets(
                            localChapters = db.chapterDao().getByBook(bookId),
                            candidateIds = update.downloadableIds
                        )
                        if (targets.isNotEmpty()) {
                            entries += bookId to targets
                            totalChapters += targets.size
                        }
                    }
                }
                if (entries.isEmpty()) {
                    _importMessage.value = "暂无待补下载的新增免费章节（已缓存与未购 VIP 已自动跳过）"
                    return@launch
                }
                val addedBooks = sfDownloads.enqueueBooks(entries, freeOnly = true)
                _importMessage.value = if (addedBooks > 0) {
                    "已将 $addedBooks 本书共 $totalChapters 章新增免费内容加入下载队列"
                } else {
                    "新增章节均已在下载队列中"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _importMessage.value = e.message ?: "一键增量补下载失败"
            }
        }
    }

    fun downloadBookIncrementalUpdate(bookId: String) {
        viewModelScope.launch {
            try {
                val update = sfUpdates.value[bookId]
                val targets = withContext(Dispatchers.IO) {
                    SfIncrementalDiff.filterDownloadableTargets(
                        localChapters = db.chapterDao().getByBook(bookId),
                        candidateIds = update?.downloadableIds.orEmpty()
                    )
                }
                if (targets.isEmpty()) {
                    _importMessage.value = if ((update?.newVipCount ?: 0) > 0) {
                        "新增章节均为未购 VIP，已跳过自动下载"
                    } else {
                        "本书新增免费章节均已缓存"
                    }
                    return@launch
                }
                val added = sfDownloads.enqueueBook(bookId, targets, update?.bookTitle, freeOnly = true)
                _importMessage.value = if (added) {
                    "已将 ${targets.size} 个新增免费章节加入下载队列"
                } else {
                    "本书新增章节已在下载队列中"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _importMessage.value = e.message ?: "加入下载队列失败"
            }
        }
    }

    /**
     * 将书架多选中的菠萝包书籍加入多书批量下载队列（仅加入尚未缓存的免费章节，执行前复核 VIP 权限）。
     */
    fun enqueueSelectedBooksForDownload(bookIds: Set<String>) {
        if (bookIds.isEmpty()) return
        viewModelScope.launch {
            try {
                val entries = mutableListOf<Pair<String, List<String>>>()
                var totalChapters = 0
                var skippedAlreadyCachedBooks = 0
                for (bookId in bookIds) {
                    val book = withContext(Dispatchers.IO) { db.bookDao().getById(bookId) } ?: continue
                    if (book.sourceType != BookSourceType.BOLUOBAO || !book.id.startsWith("sf:")) continue
                    val targets = sfLibrary.getMissingFreeChapterIds(bookId)
                    if (targets.isNotEmpty()) {
                        entries += bookId to targets
                        totalChapters += targets.size
                    } else {
                        skippedAlreadyCachedBooks++
                    }
                }
                if (entries.isEmpty()) {
                    _importMessage.value = if (skippedAlreadyCachedBooks > 0) {
                        "所选书籍的免费章节均已离线缓存（未购 VIP 章节不会自动加入）"
                    } else {
                        "所选书籍中没有可下载的菠萝包章节"
                    }
                    return@launch
                }
                val added = sfDownloads.enqueueBooks(entries, freeOnly = true)
                _importMessage.value = if (added > 0) {
                    "已将 $added 本书共 $totalChapters 章加入批量下载队列"
                } else {
                    "所选书籍已在下载队列中"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _importMessage.value = e.message ?: "加入批量下载队列失败"
            }
        }
    }

    fun pauseDownloadQueue() = sfDownloads.pauseQueue()
    fun resumeDownloadQueue() = sfDownloads.resumeQueue()
    fun removeQueuedBook(bookId: String) = sfDownloads.removeBook(bookId)
    fun clearCompletedQueue() = sfDownloads.clearCompleted()
    fun clearDownloadQueue() = sfDownloads.clearQueue()

    fun acknowledgeCooldown() {
        viewModelScope.launch {
            runCatching { sfSession.acknowledgeCooldown() }
                .onFailure { _importMessage.value = it.message ?: "解除冷却失败" }
        }
    }

    fun forceBypassSafety() {
        viewModelScope.launch { sfSession.forceBypassSafety() }
    }

    fun prepareExportBook(bookId: String) {
        _exportState.value = BookshelfExportState(bookId = bookId, loadingChapters = true)
        viewModelScope.launch {
            val chapters = withContext(Dispatchers.IO) { db.chapterDao().getByBook(bookId) }
            val ready = chapters.count { it.content.isNotBlank() }
            _exportState.update {
                if (it.bookId != bookId) it
                else it.copy(
                    loadingChapters = false,
                    totalChapters = chapters.size,
                    readyChapters = ready
                )
            }
        }
    }

    fun exportBook(
        book: BookEntity,
        uri: Uri,
        format: BookExportFormat,
        includeIllustrations: Boolean,
        allowPartial: Boolean
    ) {
        if (exportJob?.isActive == true) return
        exportJob = viewModelScope.launch {
            _exportState.update {
                it.copy(
                    bookId = book.id,
                    exporting = true,
                    progress = BookExportProgress(0, it.readyChapters, message = "正在准备导出..."),
                    result = null,
                    error = null
                )
            }
            try {
                val chapters = withContext(Dispatchers.IO) { db.chapterDao().getByBook(book.id) }
                val result = BookExporter.exportToUri(
                    contentResolver = context.contentResolver,
                    uri = uri,
                    book = book,
                    selected = chapters,
                    format = format,
                    allowPartial = allowPartial,
                    includeIllustrations = format == BookExportFormat.EPUB && includeIllustrations,
                    onProgress = { progress ->
                        _exportState.update { state -> state.copy(progress = progress) }
                    }
                )
                _exportState.update {
                    it.copy(
                        exporting = false,
                        progress = null,
                        result = result,
                        error = null
                    )
                }
                _importMessage.value = result.summaryMessage()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _exportState.update {
                    it.copy(
                        exporting = false,
                        progress = null,
                        error = e.message ?: "导出失败"
                    )
                }
            }
        }
    }

    fun clearExportState() {
        _exportState.value = BookshelfExportState()
    }
}
