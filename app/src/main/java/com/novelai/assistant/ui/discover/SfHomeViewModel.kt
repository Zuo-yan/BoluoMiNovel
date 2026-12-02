package com.novelai.assistant.ui.discover

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.novelai.assistant.data.db.BookEntity
import com.novelai.assistant.data.db.BookSourceType
import com.novelai.assistant.data.db.NovelDatabase
import com.novelai.assistant.data.fetcher.SfacgFetcher
import com.novelai.assistant.data.prefs.BookshelfPreferences
import com.novelai.assistant.data.prefs.BookshelfSort
import com.novelai.assistant.data.prefs.BookshelfSortState
import com.novelai.assistant.data.prefs.SortDirection
import com.novelai.assistant.data.sf.SfDailyTask
import com.novelai.assistant.data.sf.SfDownloadManager
import com.novelai.assistant.data.sf.SfException
import com.novelai.assistant.data.sf.SfFailureKind
import com.novelai.assistant.data.sf.SfIncrementalDiff
import com.novelai.assistant.data.sf.SfLibraryRepository
import com.novelai.assistant.data.sf.SfPurchasedBook
import com.novelai.assistant.data.sf.SfSessionRepository
import com.novelai.assistant.data.sf.SfShelfBook
import com.novelai.assistant.data.sf.SfTaskStatus
import com.novelai.assistant.data.sf.SfUpdateCheckStore
import com.novelai.assistant.data.sf.ShelfUpdate
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SfBrowserState(
    val busy: Boolean = false,
    val error: String? = null,
    val needsLogin: Boolean = false,
    val shelves: List<Pair<String, String>> = emptyList(),
    val selectedShelf: String? = null,
    val books: List<SfShelfBook> = emptyList(),
    val localBookId: String? = null,
    val destination: String = ""
)

internal fun sortCloudShelf(
    books: List<SfShelfBook>,
    reading: Map<String, BookEntity>,
    sort: BookshelfSort,
    direction: SortDirection = sort.defaultDirection
): List<SfShelfBook> {
    if (books.size <= 1) return books
    val collator = java.text.Collator.getInstance(java.util.Locale.CHINA)
    val asc = direction == SortDirection.ASC
    return when (sort) {
        BookshelfSort.RECENTLY_READ -> {
            val read = books.filter { (reading["sf:${it.id}"]?.lastReadAt ?: 0L) > 0L }
            val unread = books.filter { (reading["sf:${it.id}"]?.lastReadAt ?: 0L) <= 0L }
            val sortedRead = if (asc) {
                read.sortedBy { reading["sf:${it.id}"]?.lastReadAt ?: 0L }
            } else {
                read.sortedByDescending { reading["sf:${it.id}"]?.lastReadAt ?: 0L }
            }
            sortedRead + unread
        }
        BookshelfSort.DATE_ADDED -> {
            val dated = books.filter { it.addedToShelfAt != null }
            val undated = books.filter { it.addedToShelfAt == null }
            val sortedDated = if (asc) {
                dated.sortedBy { it.addedToShelfAt!! }
            } else {
                dated.sortedByDescending { it.addedToShelfAt!! }
            }
            sortedDated + undated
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
                books.sortedBy { reading["sf:${it.id}"]?.readingProgressPercent ?: 0f }
            } else {
                books.sortedByDescending { reading["sf:${it.id}"]?.readingProgressPercent ?: 0f }
            }
        }
        BookshelfSort.CHAPTER_COUNT -> {
            if (asc) {
                books.sortedBy { reading["sf:${it.id}"]?.totalChapters ?: 0 }
            } else {
                books.sortedByDescending { reading["sf:${it.id}"]?.totalChapters ?: 0 }
            }
        }
    }
}

@HiltViewModel
class SfHomeViewModel @Inject constructor(
    private val session: SfSessionRepository,
    private val library: SfLibraryRepository,
    private val db: NovelDatabase,
    val downloads: SfDownloadManager,
    private val updateStore: SfUpdateCheckStore,
    private val preferences: BookshelfPreferences
) : ViewModel() {
    val account = session.account
    val sessionExpired = session.sessionExpired
    val wealth = session.wealth
    val safety = session.safety
    val task = downloads.task
    val queue = downloads.queue
    val updates = updateStore.updates
    val sortState = preferences.cloudSortState
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), BookshelfSortState())
    val readingBooks = db.bookDao().observeBySource(BookSourceType.BOLUOBAO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val localBooks = readingBooks.map { list -> list.filter { it.inBookshelf } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val cacheBytes = library.cacheBytes
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0L)

    private val _state = MutableStateFlow(SfBrowserState())
    val state = _state.asStateFlow()

    private val _signMessage = MutableStateFlow<String?>(null)
    val signMessage = _signMessage.asStateFlow()

    data class ShelfMessage(val text: String, val offerOfficialApp: Boolean = false)

    private val _shelfMessage = MutableStateFlow<ShelfMessage?>(null)
    val shelfMessage = _shelfMessage.asStateFlow()

    private val _checkingUpdates = MutableStateFlow(false)
    val checkingUpdates = _checkingUpdates.asStateFlow()

    private val _accountTools = MutableStateFlow(SfAccountToolsState())
    val accountTools = _accountTools.asStateFlow()

    private var shelfJob: Job? = null
    private var shelfRevision = 0
    private var loadedCloudShelfRevision = -1L
    private var wealthJob: Job? = null
    private var signJob: Job? = null
    private var openRemoteJob: Job? = null
    private var updateJob: Job? = null
    private var cacheJob: Job? = null
    private var purchasedJob: Job? = null
    private var couponsJob: Job? = null
    private var signTasksJob: Job? = null
    private var historyJob: Job? = null
    private var claimJob: Job? = null
    private var enqueuePurchasedJob: Job? = null

    init {
        viewModelScope.launch {
            account.collect { current ->
                if (current == null) {
                    _state.update {
                        it.copy(
                            shelves = emptyList(),
                            books = emptyList()
                        )
                    }
                }
            }
        }
    }

    private fun launchShelfAction(block: suspend () -> Unit) {
        val revision = ++shelfRevision
        shelfJob?.cancel()
        shelfJob = viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null) }
            try {
                block()
                if (revision == shelfRevision) _state.update { it.copy(needsLogin = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (revision == shelfRevision) {
                    _state.update {
                        it.copy(
                            error = e.message ?: "操作失败",
                            needsLogin = it.needsLogin || (e as? SfException)?.kind == SfFailureKind.AUTH
                        )
                    }
                }
            } finally {
                if (revision == shelfRevision) {
                    _state.update { it.copy(busy = false) }
                }
            }
        }
    }

    fun restoreSession() {
        if (!session.hasSession || shelfJob?.isActive == true) return
        val needsSession = state.value.shelves.isEmpty()
        if (!needsSession && loadedCloudShelfRevision == session.cloudShelfRevision.value) return
        launchShelfAction {
            if (needsSession) session.validate()
            refreshShelvesInternal()
        }
    }

    fun login(username: String, password: String) = launchShelfAction {
        session.login(username, password)
        refreshShelvesInternal()
        runCatching { session.refreshWealth() }
    }

    fun logout() {
        shelfRevision++
        shelfJob?.cancel()
        wealthJob?.cancel()
        signJob?.cancel()
        openRemoteJob?.cancel()
        updateJob?.cancel()
        purchasedJob?.cancel()
        couponsJob?.cancel()
        signTasksJob?.cancel()
        historyJob?.cancel()
        claimJob?.cancel()
        enqueuePurchasedJob?.cancel()
        downloads.pause()
        _state.value = SfBrowserState()
        _accountTools.value = SfAccountToolsState()
        _signMessage.value = null
        _shelfMessage.value = null
        viewModelScope.launch { session.logout() }
    }

    fun refreshShelves() = launchShelfAction {
        session.validate()
        refreshShelvesInternal()
        runCatching { session.refreshWealth() }
    }

    fun selectShelf(id: String) = launchShelfAction {
        val name = state.value.shelves.firstOrNull { it.first == id }?.second.orEmpty()
        _state.update { it.copy(books = emptyList(), selectedShelf = id) }
        loadShelfInternal(id, name)
    }

    fun setSort(sort: BookshelfSort) {
        viewModelScope.launch { preferences.setCloudSort(sort) }
    }

    fun toggleSortDirection() {
        viewModelScope.launch { preferences.toggleCloudSortDirection() }
    }

    private suspend fun refreshShelvesInternal() {
        val revision = session.cloudShelfRevision.value
        val shelves = session.shelves()
        val selected = shelves.firstOrNull { it.first == state.value.selectedShelf }
            ?: shelves.firstOrNull()
        _state.update {
            it.copy(shelves = shelves, books = emptyList(), selectedShelf = selected?.first)
        }
        selected?.let { loadShelfInternal(it.first, it.second) }
        loadedCloudShelfRevision = revision
    }

    private suspend fun loadShelfInternal(id: String, name: String) {
        val books = session.shelfBooks(id, name)
        _state.update { it.copy(selectedShelf = id, books = books) }
    }

    fun refreshWealth() {
        if (wealthJob?.isActive == true) return
        wealthJob = viewModelScope.launch {
            _state.update { it.copy(error = null) }
            try {
                session.refreshWealth()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: "刷新资产失败") }
            }
        }
    }

    fun sign() {
        if (signJob?.isActive == true) return
        signJob = viewModelScope.launch {
            _accountTools.update { it.copy(signingNow = true, feedbackMessage = null) }
            try {
                val res = session.sign()
                _signMessage.value = res.message
                _accountTools.update { cur ->
                    cur.copy(
                        signingNow = false,
                        feedbackMessage = res.message,
                        signCalendar = if (res.success) {
                            (cur.signCalendar ?: com.novelai.assistant.data.sf.SfSignCalendarState()).copy(signedToday = true)
                        } else {
                            cur.signCalendar
                        }
                    )
                }
            } catch (e: CancellationException) {
                _accountTools.update { it.copy(signingNow = false) }
                throw e
            } catch (e: Exception) {
                val msg = e.message ?: "签到失败"
                _signMessage.value = msg
                _accountTools.update { it.copy(signingNow = false, feedbackMessage = msg) }
            }
        }
    }

    fun openAccountTool(tab: SfAccountToolTab) {
        _accountTools.update { it.copy(activeTab = tab) }
        val cur = _accountTools.value
        when (tab) {
            SfAccountToolTab.PURCHASED -> if (cur.purchasedBooks.isEmpty() && cur.purchasedError == null) loadPurchasedBooks(false)
            SfAccountToolTab.COUPONS -> if (cur.couponSummary == null && cur.couponsError == null) loadCoupons()
            SfAccountToolTab.SIGN_TASKS -> if (cur.signCalendar == null && cur.dailyTasks.isEmpty() && cur.signTasksError == null) loadSignAndTasks()
            SfAccountToolTab.HISTORY -> if (cur.readingHistory.isEmpty() && cur.historyError == null) loadReadingHistory(false)
        }
    }

    fun refreshAccountToolTab(tab: SfAccountToolTab) {
        when (tab) {
            SfAccountToolTab.PURCHASED -> loadPurchasedBooks(loadMore = false)
            SfAccountToolTab.COUPONS -> loadCoupons()
            SfAccountToolTab.SIGN_TASKS -> loadSignAndTasks()
            SfAccountToolTab.HISTORY -> loadReadingHistory(loadMore = false)
        }
    }

    fun clearAccountToolFeedback() {
        _accountTools.update { it.copy(feedbackMessage = null) }
    }

    fun loadPurchasedBooks(loadMore: Boolean = false) {
        if (!session.hasSession) {
            _accountTools.update { it.copy(purchasedError = "请先登录菠萝包账号") }
            return
        }
        val cur = _accountTools.value
        if (loadMore && (cur.purchasedLoading || cur.purchasedLoadingMore || !cur.purchasedHasMore)) return
        val nextPage = if (loadMore) cur.purchasedPage + 1 else 1
        purchasedJob?.cancel()
        purchasedJob = viewModelScope.launch {
            _accountTools.update {
                if (loadMore) it.copy(purchasedLoadingMore = true, purchasedError = null)
                else it.copy(purchasedLoading = true, purchasedError = null)
            }
            try {
                val list = session.purchasedNovels(page = nextPage, size = ACCOUNT_PAGE_SIZE)
                _accountTools.update { latest ->
                    val merged = (if (loadMore) latest.purchasedBooks + list else list).distinctBy { it.id }
                    latest.copy(
                        purchasedLoading = false,
                        purchasedLoadingMore = false,
                        purchasedPage = nextPage,
                        purchasedBooks = merged,
                        purchasedHasMore = list.size >= ACCOUNT_PAGE_SIZE && (!loadMore || merged.size > latest.purchasedBooks.size)
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _accountTools.update {
                    it.copy(
                        purchasedLoading = false,
                        purchasedLoadingMore = false,
                        purchasedError = e.message ?: "已购书籍加载失败"
                    )
                }
            }
        }
    }

    fun enqueuePurchasedBook(book: SfPurchasedBook) {
        if (enqueuePurchasedJob?.isActive == true) return
        enqueuePurchasedJob = viewModelScope.launch {
            _accountTools.update { it.copy(enqueuingBookId = book.id, feedbackMessage = null) }
            try {
                val localBookId = library.openBook(book.id)
                val chapters = db.chapterDao().getByBook(localBookId)
                val targets = chapters.filter { !it.downloaded && it.content.isBlank() }.map { it.id }
                if (targets.isEmpty()) {
                    _accountTools.update {
                        it.copy(enqueuingBookId = null, feedbackMessage = "《${book.title}》全部章节已缓存在本机")
                    }
                    return@launch
                }
                downloads.enqueueBook(localBookId, targets, book.title, freeOnly = false)
                _accountTools.update {
                    it.copy(
                        enqueuingBookId = null,
                        feedbackMessage = "已将《${book.title}》共 ${targets.size} 章加入本地批量下载队列"
                    )
                }
            } catch (e: CancellationException) {
                _accountTools.update { it.copy(enqueuingBookId = null) }
                throw e
            } catch (e: Exception) {
                _accountTools.update {
                    it.copy(
                        enqueuingBookId = null,
                        feedbackMessage = e.message ?: "加入下载队列失败"
                    )
                }
            }
        }
    }

    fun loadCoupons() {
        if (!session.hasSession) return
        couponsJob?.cancel()
        couponsJob = viewModelScope.launch {
            _accountTools.update { it.copy(couponsLoading = true, couponsError = null) }
            try {
                val summary = session.coupons()
                _accountTools.update { it.copy(couponsLoading = false, couponSummary = summary) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _accountTools.update {
                    it.copy(
                        couponsLoading = false,
                        couponsError = e.message ?: "代券明细获取失败"
                    )
                }
            }
        }
    }

    fun loadSignAndTasks() {
        if (!session.hasSession) {
            _accountTools.update { it.copy(signTasksError = "请先登录菠萝包账号") }
            return
        }
        signTasksJob?.cancel()
        signTasksJob = viewModelScope.launch {
            _accountTools.update { it.copy(signTasksLoading = true, signTasksError = null) }
            try {
                var taskErr: String? = null
                val calendar = try {
                    session.signCalendar()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    taskErr = e.message ?: "签到状态加载失败"
                    null
                }
                val tasks = try {
                    session.dailyTasks()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    taskErr = listOfNotNull(taskErr, e.message ?: "每日任务加载失败").distinct().joinToString("\n")
                    emptyList()
                }
                _accountTools.update {
                    it.copy(
                        signTasksLoading = false,
                        signCalendar = calendar,
                        dailyTasks = tasks,
                        signTasksError = taskErr
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _accountTools.update {
                    it.copy(
                        signTasksLoading = false,
                        signTasksError = e.message ?: "签到与任务信息加载失败"
                    )
                }
            }
        }
    }

    fun claimTask(task: SfDailyTask) {
        if (task.status != SfTaskStatus.CLAIMABLE || claimJob?.isActive == true) return
        claimJob = viewModelScope.launch {
            _accountTools.update { it.copy(claimingTaskId = task.id, feedbackMessage = null) }
            try {
                val res = session.claimTask(task.id)
                _accountTools.update { cur ->
                    val updated = cur.dailyTasks.map {
                        if (it.id == task.id) it.copy(status = SfTaskStatus.CLAIMED) else it
                    }
                    val note = listOfNotNull(res.message, res.rewardText.takeIf { it.isNotBlank() }).joinToString(" · ")
                    cur.copy(claimingTaskId = null, dailyTasks = updated, feedbackMessage = note)
                }
            } catch (e: CancellationException) {
                _accountTools.update { it.copy(claimingTaskId = null) }
                throw e
            } catch (e: Exception) {
                _accountTools.update {
                    it.copy(claimingTaskId = null, feedbackMessage = e.message ?: "领取任务奖励失败")
                }
            }
        }
    }

    fun loadReadingHistory(loadMore: Boolean = false) {
        if (!session.hasSession) {
            _accountTools.update { it.copy(historyError = "请先登录菠萝包账号") }
            return
        }
        val cur = _accountTools.value
        if (loadMore && (cur.historyLoading || cur.historyLoadingMore || !cur.historyHasMore)) return
        val nextPage = if (loadMore) cur.historyPage + 1 else 1
        historyJob?.cancel()
        historyJob = viewModelScope.launch {
            _accountTools.update {
                if (loadMore) it.copy(historyLoadingMore = true, historyError = null)
                else it.copy(historyLoading = true, historyError = null)
            }
            try {
                val list = session.readingHistory(page = nextPage, size = ACCOUNT_PAGE_SIZE)
                _accountTools.update { latest ->
                    val merged = (if (loadMore) latest.readingHistory + list else list).distinctBy { it.novelId }
                    latest.copy(
                        historyLoading = false,
                        historyLoadingMore = false,
                        historyPage = nextPage,
                        readingHistory = merged,
                        historyHasMore = list.size >= ACCOUNT_PAGE_SIZE && (!loadMore || merged.size > latest.readingHistory.size)
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _accountTools.update {
                    it.copy(
                        historyLoading = false,
                        historyLoadingMore = false,
                        historyError = e.message ?: "阅读足迹加载失败"
                    )
                }
            }
        }
    }

    fun createCloudShelf(name: String) {
        if (state.value.busy) return
        launchShelfAction {
            val created = session.createCloudShelf(name)
            refreshShelvesInternal()
            if (created.id.isNotBlank() && state.value.shelves.any { it.first == created.id }) {
                _state.update { it.copy(selectedShelf = created.id) }
                loadShelfInternal(created.id, created.name)
            }
            _shelfMessage.value = ShelfMessage("已新建云端书架分组「${created.name}」")
        }
    }

    fun renameCloudShelf(pocketId: String, name: String) {
        if (state.value.busy) return
        launchShelfAction {
            val renamed = session.renameCloudShelf(pocketId, name)
            refreshShelvesInternal()
            _shelfMessage.value = ShelfMessage("已将分组重命名为「${renamed.name}」")
        }
    }

    fun moveBookBetweenCloudShelves(book: SfShelfBook, targetPocketId: String) {
        if (state.value.busy) return
        val fromPocketId = state.value.selectedShelf ?: return
        val targetName = state.value.shelves.firstOrNull { it.first == targetPocketId }?.second ?: "目标分组"
        launchShelfAction {
            val res = session.moveBookBetweenCloudShelves(book.id, fromPocketId, targetPocketId)
            if (!res.success) {
                _shelfMessage.value = ShelfMessage(res.message)
                return@launchShelfAction
            }
            if (fromPocketId != targetPocketId) {
                _state.update { current ->
                    current.copy(books = current.books.filterNot { it.id == book.id })
                }
            }
            loadedCloudShelfRevision = session.cloudShelfRevision.value
            _shelfMessage.value = ShelfMessage("已将《${book.title}》移动至「$targetName」")
        }
    }

    private companion object {
        const val ACCOUNT_PAGE_SIZE = 20
    }

    fun clearSignMessage() {
        _signMessage.value = null
    }

    fun clearShelfMessage() {
        _shelfMessage.value = null
    }

    /** 将书籍从当前选中的菠萝包云端书架分类移出，仅解绑云端书架并保留本机缓存 */
    fun removeBookFromCloudShelf(book: SfShelfBook) {
        if (state.value.busy) return
        val pocketId = state.value.selectedShelf ?: return
        val shelfName = state.value.shelves.firstOrNull { it.first == pocketId }?.second ?: "云端书架"
        launchShelfAction {
            if (!session.removeFromCloudShelf(book.id, pocketId)) {
                _shelfMessage.value = ShelfMessage("云端仍未确认移出，请在官方菠萝包书架中操作。", offerOfficialApp = true)
                return@launchShelfAction
            }
            _state.update { current ->
                current.copy(books = current.books.filterNot { it.id == book.id })
            }
            loadedCloudShelfRevision = session.cloudShelfRevision.value
            _shelfMessage.value = ShelfMessage("已将《${book.title}》从「$shelfName」移出")
        }
    }

    fun checkUpdates() {
        if (_checkingUpdates.value) return
        val ids = (localBooks.value.map { it.id } + state.value.books.map { "sf:${it.id}" }).distinct()
        _checkingUpdates.value = true
        updateJob = viewModelScope.launch {
            try {
                for (id in ids) {
                    ensureActive()
                    try {
                        val result = library.checkBookIncrementalUpdate(id, updates.value[id])
                        updateStore.put(id, result.shelfUpdate)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        updateStore.put(
                            id,
                            (updates.value[id] ?: ShelfUpdate()).copy(error = e.message ?: "检查失败")
                        )
                        if (e is SfException && e.kind in listOf(
                                SfFailureKind.RISK,
                                SfFailureKind.RATE_LIMIT,
                                SfFailureKind.AUTH,
                                SfFailureKind.SIGNATURE,
                                SfFailureKind.CLIENT,
                                SfFailureKind.COOLDOWN
                            )
                        ) {
                            break
                        }
                    }
                }
            } finally {
                _checkingUpdates.value = false
            }
        }
    }

    fun cancelUpdateCheck() {
        updateJob?.cancel()
    }

    fun downloadUpdates(id: String) {
        viewModelScope.launch {
            try {
                val update = updates.value[id]
                val candidates = update?.downloadableIds.orEmpty()
                val targets = SfIncrementalDiff.filterDownloadableTargets(
                    localChapters = db.chapterDao().getByBook(id),
                    candidateIds = candidates
                )
                if (targets.isEmpty()) {
                    val vipCount = update?.newVipCount ?: 0
                    val msg = if (vipCount > 0) {
                        "新增的 $vipCount 章均为未购 VIP 章节，已跳过自动下载"
                    } else {
                        "没有待下载的新增免费章节，请先检查更新"
                    }
                    error(msg)
                }
                downloads.enqueueBook(id, targets, update?.bookTitle, freeOnly = true)
                _shelfMessage.value = ShelfMessage("已将 ${targets.size} 个新增可下载章节加入队列")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: "无法下载新增章节") }
            }
        }
    }

    fun downloadAllUpdates(targetBookIds: Set<String>? = null) {
        viewModelScope.launch {
            try {
                val allowedIds = targetBookIds ?: if (account.value != null) {
                    state.value.books.map { "sf:${it.id}" }.toSet()
                } else {
                    localBooks.value.map { it.id }.toSet()
                }
                val snapshot = updates.value
                val entries = mutableListOf<Pair<String, List<String>>>()
                var totalChapters = 0
                for ((bookId, update) in snapshot) {
                    if (bookId !in allowedIds) continue
                    val targets = SfIncrementalDiff.filterDownloadableTargets(
                        localChapters = db.chapterDao().getByBook(bookId),
                        candidateIds = update.downloadableIds
                    )
                    if (targets.isNotEmpty()) {
                        entries += bookId to targets
                        totalChapters += targets.size
                    }
                }
                if (entries.isEmpty()) {
                    _shelfMessage.value = ShelfMessage("暂无需要补下载的新增免费章节")
                    return@launch
                }
                val addedBooks = downloads.enqueueBooks(entries, freeOnly = true)
                _shelfMessage.value = ShelfMessage("已将 $addedBooks 本书共 $totalChapters 章新增内容加入下载队列")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: "一键增量补下载失败") }
            }
        }
    }

    fun openRemote(input: String, destination: String = "read") {
        openRemoteJob?.cancel()
        openRemoteJob = viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null) }
            try {
                val id = SfacgFetcher.extractBookId(input) ?: error("请输入菠萝包书号或书籍链接")
                val local = db.bookDao().getById("sf:$id")?.takeIf { it.totalChapters > 0 }?.id
                    ?: library.openBook(id)
                _state.update { it.copy(localBookId = local, destination = destination) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: "打开书籍失败") }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    fun localAction(id: String, destination: String) {
        _state.update { it.copy(localBookId = id, destination = destination) }
    }

    fun consumeDestination() {
        _state.update { it.copy(destination = "") }
    }

    fun clearCache() {
        if (cacheJob?.isActive == true) return
        cacheJob = viewModelScope.launch {
            try {
                library.clearReadingCache()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: "清理缓存失败") }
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
