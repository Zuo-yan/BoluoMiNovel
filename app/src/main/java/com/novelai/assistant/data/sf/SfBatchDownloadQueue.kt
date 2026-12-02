package com.novelai.assistant.data.sf

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
enum class SfQueueItemStatus {
    QUEUED,
    RUNNING,
    PAUSED,
    COMPLETED,
    FAILED
}

@Serializable
data class SfQueuedBookTask(
    val bookId: String,
    val title: String,
    val chapterIds: List<String>,
    val completedIds: List<String> = emptyList(),
    val failures: Map<String, String> = emptyMap(),
    val status: SfQueueItemStatus = SfQueueItemStatus.QUEUED,
    val message: String = "等待下载",
    val enqueuedAt: Long = System.currentTimeMillis(),
    val freeOnly: Boolean = false,
    val paidAllowedIds: Set<String>? = null
) {
    fun requiresFreeChapter(id: String): Boolean =
        paidAllowedIds?.let { id !in it } ?: freeOnly

    val totalCount: Int get() = chapterIds.size
    val completedCount: Int get() = completedIds.size
    val processedCount: Int get() = (completedIds.size + failures.size).coerceAtMost(chapterIds.size)
    val progress: Float get() = if (chapterIds.isEmpty()) 0f else processedCount.toFloat() / chapterIds.size
    val isFinished: Boolean get() = status == SfQueueItemStatus.COMPLETED

    fun toLegacyTask(queueRunning: Boolean): SfDownloadTask = SfDownloadTask(
        bookId = bookId,
        title = title,
        chapterIds = chapterIds,
        completed = completedIds.size,
        failures = failures,
        running = status == SfQueueItemStatus.RUNNING && queueRunning,
        paused = status == SfQueueItemStatus.PAUSED,
        message = message
    )
}

@Serializable
data class SfDownloadQueueState(
    val items: List<SfQueuedBookTask> = emptyList(),
    val activeBookId: String? = null,
    val running: Boolean = false,
    val paused: Boolean = false,
    val circuitBroken: Boolean = false,
    val circuitBreakKind: SfFailureKind? = null,
    val statusMessage: String = ""
) {
    val activeItem: SfQueuedBookTask?
        get() = items.firstOrNull { it.bookId == activeBookId }
            ?: items.firstOrNull { it.status == SfQueueItemStatus.RUNNING }
            ?: items.firstOrNull { it.status == SfQueueItemStatus.PAUSED }
            ?: items.firstOrNull { it.status == SfQueueItemStatus.QUEUED }
            ?: items.lastOrNull()

    val pendingCount: Int
        get() = items.count {
            it.status == SfQueueItemStatus.QUEUED ||
                it.status == SfQueueItemStatus.PAUSED ||
                it.status == SfQueueItemStatus.RUNNING
        }

    val completedCount: Int
        get() = items.count { it.status == SfQueueItemStatus.COMPLETED }

    val hasAnyItems: Boolean get() = items.isNotEmpty()
}

interface SfQueueStorage {
    fun read(): String?
    fun write(raw: String)
}

interface SfChapterDownloader {
    suspend fun isCached(chapterId: String): Boolean
    suspend fun markDownloaded(chapterId: String)
    suspend fun downloadChapter(chapterId: String)
    suspend fun downloadChapter(chapterId: String, freeOnly: Boolean): Unit = downloadChapter(chapterId)
    suspend fun chapterLabel(chapterId: String, fallbackIndex: Int): String = "第 ${fallbackIndex + 1} 章"
}

/**
 * 多书批量下载队列核心调度器（纯 JVM 可测）：
 * - 按入队顺序逐本、逐章下载，自动跳过已缓存章节，并在 `freeOnly` 模式下于执行前复核 VIP 权限
 * - 相同书号去重入队并合并新增章节，收尾前在同一把锁内复查防吞新章/新书
 * - 持久化队列状态并在重启或异常中止时将残留 `RUNNING` 转为 `PAUSED`
 * - 遇到 RISK / RATE_LIMIT / AUTH / CLIENT / COOLDOWN 立即零重试全局熔断暂停整条队列
 */
class SfBatchDownloadQueue(
    private val downloader: SfChapterDownloader,
    private val storage: SfQueueStorage,
    private val safetyState: StateFlow<SfSafetyState>,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val delayProvider: suspend (Long) -> Unit = { delay(it) },
    private val maxTransientRetries: Int = 2,
    private val onChapterDownloaded: (bookId: String, chapterId: String) -> Unit = { _, _ -> }
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val stateLock = Any()
    private val _state = MutableStateFlow(restorePersistedState())
    val state: StateFlow<SfDownloadQueueState> = _state.asStateFlow()

    private var drainJob: Job? = null
    private var generation = 0

    init {
        scope.launch {
            safetyState.collect { protection ->
                if (protection.blocked) {
                    val runId = synchronized(stateLock) { generation.takeIf { _state.value.running } }
                    if (runId != null) {
                        triggerCircuitBreak(
                            kind = protection.kind ?: SfFailureKind.RISK,
                            rawMessage = protection.message,
                            runId = runId
                        )
                    }
                }
            }
        }
    }

    private fun restorePersistedState(): SfDownloadQueueState {
        val raw = runCatching { storage.read() }.getOrNull().orEmpty()
        if (raw.isBlank()) return SfDownloadQueueState()
        val decoded = runCatching { json.decodeFromString<SfDownloadQueueState>(raw) }.getOrNull()
            ?: return SfDownloadQueueState()
        val hadRunningItem = decoded.items.any { it.status == SfQueueItemStatus.RUNNING }
        val restoredItems = decoded.items.map { item ->
            if (item.status == SfQueueItemStatus.RUNNING) {
                item.copy(status = SfQueueItemStatus.PAUSED, message = "可继续上次下载，已有正文会被复用")
            } else {
                item
            }
        }
        val hasPending = restoredItems.any {
            it.status == SfQueueItemStatus.QUEUED || it.status == SfQueueItemStatus.PAUSED
        }
        val hasPausedItem = restoredItems.any { it.status == SfQueueItemStatus.PAUSED }
        val restored = decoded.copy(
            items = restoredItems,
            running = false,
            paused = decoded.paused || hasPausedItem || ((decoded.running || hadRunningItem) && hasPending),
            statusMessage = when {
                decoded.circuitBroken -> decoded.statusMessage
                (decoded.running || hadRunningItem) && hasPending -> "可继续上次下载队列，已有正文会被复用"
                else -> decoded.statusMessage
            }
        )
        if (hadRunningItem || decoded.running) {
            runCatching { storage.write(json.encodeToString(restored)) }
        }
        return restored
    }

    /**
     * 将单本书及待下载章节加入队列（自动按 bookId 去重合并）。
     * @param freeOnly true 表示仅允许下载免费章，实际发网前若检测到已转为 VIP 必须直接跳过。
     * @return true 表示新增了书籍或合入了新的待下载章节；false 表示队列中已包含全部相同章节（去重忽略）。
     */
    fun enqueueBook(
        bookId: String,
        title: String,
        chapterIds: List<String>,
        autoStart: Boolean = true,
        freeOnly: Boolean = false
    ): Boolean {
        val cleanIds = chapterIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (bookId.isBlank() || cleanIds.isEmpty()) return false

        var changed = false
        var launchedJob: Job? = null
        synchronized(stateLock) {
            val current = _state.value
            val existingIdx = current.items.indexOfFirst { it.bookId == bookId }
            val nextItems = current.items.toMutableList()
            val resolvedTitle = title.ifBlank { bookId }

            if (existingIdx >= 0) {
                val existing = nextItems[existingIdx]
                when (existing.status) {
                    SfQueueItemStatus.COMPLETED, SfQueueItemStatus.FAILED -> {
                        nextItems[existingIdx] = SfQueuedBookTask(
                            bookId = bookId,
                            title = resolvedTitle,
                            chapterIds = cleanIds,
                            status = SfQueueItemStatus.QUEUED,
                            message = "等待下载",
                            freeOnly = freeOnly
                        )
                        changed = true
                    }
                    SfQueueItemStatus.QUEUED, SfQueueItemStatus.PAUSED, SfQueueItemStatus.RUNNING -> {
                        val mergedIds = (existing.chapterIds + cleanIds).distinct()
                        val previousPaid = existing.chapterIds.filterNot(existing::requiresFreeChapter).toSet()
                        val allowedPaid = if (freeOnly) previousPaid else previousPaid + cleanIds
                        if (mergedIds.size > existing.chapterIds.size || allowedPaid != previousPaid) {
                            nextItems[existingIdx] = existing.copy(
                                title = resolvedTitle,
                                chapterIds = mergedIds,
                                freeOnly = allowedPaid.isEmpty(),
                                paidAllowedIds = allowedPaid.takeIf { it.isNotEmpty() && it.size < mergedIds.size }
                            )
                            changed = true
                        }
                    }
                }
            } else {
                nextItems += SfQueuedBookTask(
                    bookId = bookId,
                    title = resolvedTitle,
                    chapterIds = cleanIds,
                    status = SfQueueItemStatus.QUEUED,
                    message = "等待下载",
                    freeOnly = freeOnly
                )
                changed = true
            }

            if (changed) {
                val blocked = safetyState.value.blocked
                val nextState = current.copy(
                    items = nextItems,
                    statusMessage = when {
                        current.circuitBroken -> current.statusMessage
                        blocked -> safetyState.value.message.ifBlank { "请求保护生效中，请解除后手动恢复队列" }
                        current.running -> current.statusMessage
                        current.paused -> "已加入队列（当前已暂停，点击恢复开始下载）"
                        else -> "已加入下载队列（共 ${nextItems.count { !it.isFinished }} 本待下载）"
                    }
                )
                _state.value = nextState
                persistLocked(nextState)
                val shouldStart = autoStart &&
                    !nextState.running &&
                    !nextState.paused &&
                    !nextState.circuitBroken &&
                    !blocked
                if (shouldStart) {
                    launchedJob = prepareDrainLocked()
                }
            }
        }

        launchedJob?.start()
        return changed
    }

    /**
     * 批量入队多本书籍，返回实际新增/合并的书籍数。
     */
    fun enqueueBooks(
        entries: List<Triple<String, String, List<String>>>,
        autoStart: Boolean = true,
        freeOnly: Boolean = false
    ): Int {
        var addedCount = 0
        for ((bookId, title, chapterIds) in entries) {
            if (enqueueBook(bookId, title, chapterIds, autoStart = false, freeOnly = freeOnly)) {
                addedCount++
            }
        }
        if (autoStart && addedCount > 0) {
            val launchedJob = synchronized(stateLock) {
                val cur = _state.value
                if (!cur.running && !cur.paused && !cur.circuitBroken && !safetyState.value.blocked) {
                    prepareDrainLocked()
                } else {
                    null
                }
            }
            launchedJob?.start()
        }
        return addedCount
    }

    fun pause(message: String = "已暂停下载队列，已完成章节已保存") {
        val jobToCancel: Job?
        synchronized(stateLock) {
            generation++
            jobToCancel = drainJob
            drainJob = null
            val current = _state.value
            val updatedItems = current.items.map { item ->
                if (item.status == SfQueueItemStatus.RUNNING) {
                    item.copy(status = SfQueueItemStatus.PAUSED, message = message)
                } else {
                    item
                }
            }
            val next = current.copy(
                items = updatedItems,
                running = false,
                paused = updatedItems.any { it.status == SfQueueItemStatus.QUEUED || it.status == SfQueueItemStatus.PAUSED },
                statusMessage = message
            )
            _state.value = next
            persistLocked(next)
        }
        jobToCancel?.cancel()
    }

    fun resume() {
        val protection = safetyState.value
        if (protection.blocked) {
            triggerCircuitBreak(
                kind = protection.kind ?: SfFailureKind.RISK,
                rawMessage = protection.message
            )
            return
        }
        val launchedJob = synchronized(stateLock) {
            val current = _state.value
            val hasPending = current.items.any {
                it.status == SfQueueItemStatus.PAUSED || it.status == SfQueueItemStatus.QUEUED
            }
            if (hasPending) {
                val next = current.copy(
                    paused = false,
                    circuitBroken = false,
                    circuitBreakKind = null,
                    statusMessage = "正在恢复下载队列..."
                )
                _state.value = next
                persistLocked(next)
                return@synchronized prepareDrainLocked()
            }
            val hasRetryable = current.items.any {
                it.status == SfQueueItemStatus.COMPLETED && it.failures.isNotEmpty()
            }
            if (!hasRetryable) return@synchronized null
            val requeued = current.items.map { item ->
                if (item.status == SfQueueItemStatus.COMPLETED && item.failures.isNotEmpty()) {
                    item.copy(
                        failures = emptyMap(),
                        status = SfQueueItemStatus.QUEUED,
                        message = "等待重试未完成章节"
                    )
                } else {
                    item
                }
            }
            val next = current.copy(
                items = requeued,
                paused = false,
                circuitBroken = false,
                circuitBreakKind = null,
                statusMessage = "正在重试未完成章节..."
            )
            _state.value = next
            persistLocked(next)
            prepareDrainLocked()
        }
        launchedJob?.start()
    }

    fun retryMissing(bookId: String) {
        val job = synchronized(stateLock) {
            val current = _state.value
            if (current.circuitBroken || safetyState.value.blocked) return
            val item = current.items.firstOrNull { it.bookId == bookId } ?: return
            if (!item.isFinished || item.failures.isEmpty()) return
            val queued = item.copy(
                failures = emptyMap(),
                status = SfQueueItemStatus.QUEUED,
                message = "等待补下载"
            )
            val next = current.copy(items = current.items.map { if (it.bookId == bookId) queued else it })
            _state.value = next
            persistLocked(next)
            if (next.running || next.paused) null else prepareDrainLocked()
        }
        job?.start()
    }

    fun removeBook(bookId: String) {
        var jobToCancel: Job? = null
        var nextJobToStart: Job? = null
        synchronized(stateLock) {
            val current = _state.value
            val target = current.items.firstOrNull { it.bookId == bookId } ?: return
            val removingActive = current.activeBookId == bookId || target.status == SfQueueItemStatus.RUNNING
            val wasRunning = current.running
            if (removingActive) {
                generation++
                jobToCancel = drainJob
                drainJob = null
            }
            val remaining = current.items.filterNot { it.bookId == bookId }
            val hasPending = remaining.any {
                it.status == SfQueueItemStatus.QUEUED || it.status == SfQueueItemStatus.PAUSED
            }
            val next = current.copy(
                items = remaining,
                activeBookId = if (removingActive) null else current.activeBookId,
                running = if (removingActive) false else current.running,
                paused = if (!hasPending) false else current.paused,
                circuitBroken = if (remaining.isEmpty()) false else current.circuitBroken,
                circuitBreakKind = if (remaining.isEmpty()) null else current.circuitBreakKind,
                statusMessage = if (remaining.isEmpty()) "" else "已移出《${target.title}》"
            )
            _state.value = next
            persistLocked(next)
            val restartDrain = removingActive && wasRunning && hasPending &&
                !next.paused && !next.circuitBroken && !safetyState.value.blocked
            if (restartDrain) {
                nextJobToStart = prepareDrainLocked()
            }
        }
        jobToCancel?.cancel()
        nextJobToStart?.start()
    }

    fun clearCompleted() {
        synchronized(stateLock) {
            val current = _state.value
            val remaining = current.items.filterNot { it.status == SfQueueItemStatus.COMPLETED }
            val next = current.copy(
                items = remaining,
                activeBookId = current.activeBookId?.takeIf { id -> remaining.any { it.bookId == id } },
                statusMessage = if (remaining.isEmpty()) "" else current.statusMessage
            )
            _state.value = next
            persistLocked(next)
        }
    }

    fun clearQueue() {
        val jobToCancel: Job?
        synchronized(stateLock) {
            generation++
            jobToCancel = drainJob
            drainJob = null
            val empty = SfDownloadQueueState()
            _state.value = empty
            persistLocked(empty)
        }
        jobToCancel?.cancel()
    }

    internal suspend fun awaitIdle() {
        while (true) {
            val job = synchronized(stateLock) { drainJob } ?: break
            job.join()
            val nextJob = synchronized(stateLock) { drainJob }
            if (nextJob == null || nextJob === job) break
        }
    }

    /**
     * 必须在 [stateLock] 持有期间调用：原子完成运行代次递增、状态切换与 lazy worker 登记，
     * 随后在锁外调用 `job.start()` 启动，彻底消除并发启动与 job 登记竞态。
     */
    private fun prepareDrainLocked(): Job? {
        if (drainJob?.isActive == true && _state.value.running) return null
        val runId = ++generation
        val next = _state.value.copy(
            running = true,
            paused = false,
            circuitBroken = false,
            circuitBreakKind = null
        )
        _state.value = next
        persistLocked(next)
        val launched = scope.launch(ioDispatcher, start = CoroutineStart.LAZY) {
            runDrainLoop(runId)
        }
        drainJob = launched
        return launched
    }

    private suspend fun runDrainLoop(runId: Int) {
        var normalExit = false
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                if (!isRunCurrent(runId)) return

                val protection = safetyState.value
                if (protection.blocked) {
                    triggerCircuitBreak(
                        kind = protection.kind ?: SfFailureKind.RISK,
                        rawMessage = protection.message,
                        runId = runId
                    )
                    normalExit = true
                    return
                }

                // 在同一把锁内原子挑选下一本或确认队列全部完成退出（防止收尾前刚入队的新书被吞）
                val nextBook = pickNextBookOrFinishLocked(runId)
                if (nextBook == null) {
                    normalExit = true
                    return
                }

                val shouldContinue = processBook(runId, nextBook.bookId)
                if (!shouldContinue) {
                    normalExit = true
                    return
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val reason = e.message?.takeIf { it.isNotBlank() } ?: "下载任务异常中止"
            pauseDrain(runId, "下载异常暂停（$reason），已保存进度可随时继续")
            normalExit = true
        } finally {
            if (!normalExit) {
                withContext(NonCancellable) {
                    pauseDrain(runId, "下载任务已中断，已保存进度可随时继续")
                }
            }
        }
    }

    private fun pauseDrain(runId: Int, message: String) {
        synchronized(stateLock) {
            if (generation != runId) return
            drainJob = null
            val current = _state.value
            val updatedItems = current.items.map { item ->
                if (item.status == SfQueueItemStatus.RUNNING) {
                    item.copy(status = SfQueueItemStatus.PAUSED, message = message)
                } else {
                    item
                }
            }
            val hasPending = updatedItems.any {
                it.status == SfQueueItemStatus.QUEUED || it.status == SfQueueItemStatus.PAUSED
            }
            val next = current.copy(
                items = updatedItems,
                running = false,
                paused = hasPending || current.paused,
                statusMessage = if (hasPending) message else current.statusMessage
            )
            _state.value = next
            persistLocked(next)
        }
    }

    private fun isRunCurrent(runId: Int): Boolean = synchronized(stateLock) { generation == runId }

    private fun pickNextBookOrFinishLocked(runId: Int): SfQueuedBookTask? = synchronized(stateLock) {
        if (generation != runId) return@synchronized null
        val current = _state.value
        val candidate = current.items.firstOrNull { it.status == SfQueueItemStatus.PAUSED }
            ?: current.items.firstOrNull { it.status == SfQueueItemStatus.QUEUED }

        if (candidate == null) {
            val doneCount = current.items.count { it.status == SfQueueItemStatus.COMPLETED }
            val next = current.copy(
                activeBookId = null,
                running = false,
                paused = false,
                statusMessage = if (doneCount > 0) "队列下载完成：共 $doneCount 本" else ""
            )
            _state.value = next
            drainJob = null
            persistLocked(next)
            return@synchronized null
        }

        val updatedItems = current.items.map { item ->
            if (item.bookId == candidate.bookId) {
                item.copy(status = SfQueueItemStatus.RUNNING, message = "正在下载")
            } else {
                item
            }
        }
        val next = current.copy(
            items = updatedItems,
            activeBookId = candidate.bookId,
            running = true,
            paused = false,
            statusMessage = "正在下载《${candidate.title}》"
        )
        _state.value = next
        persistLocked(next)
        updatedItems.first { it.bookId == candidate.bookId }
    }

    private data class NextChapterStep(
        val chapterId: String,
        val index: Int,
        val freeOnly: Boolean
    )

    /**
     * @return true 表示本书处理完毕可继续下一本；false 表示已触发全局熔断或中止，立即停止整条队列。
     */
    private suspend fun processBook(runId: Int, bookId: String): Boolean {
        var cursor = 0
        val finished = synchronized(stateLock) {
            val item = _state.value.items.firstOrNull { it.bookId == bookId } ?: return false
            item.completedIds.toHashSet().apply { addAll(item.failures.keys) }
        }
        var consecutiveTransientFailures = 0

        while (true) {
            currentCoroutineContext().ensureActive()
            if (!isRunCurrent(runId)) return false

            // 在同一把锁内读取下一章；若当前所有章节都已处理，则同锁复查无新合入章节后原子标 COMPLETED
            val step = synchronized(stateLock) {
                if (generation != runId) return@synchronized null
                val current = _state.value
                val item = current.items.firstOrNull { it.bookId == bookId } ?: return@synchronized null
                while (cursor < item.chapterIds.size && item.chapterIds[cursor] in finished) cursor++
                if (cursor < item.chapterIds.size) {
                    val chapterId = item.chapterIds[cursor]
                    NextChapterStep(
                        chapterId = chapterId,
                        index = cursor++,
                        freeOnly = item.requiresFreeChapter(chapterId)
                    )
                } else {
                    val updatedItems = current.items.map { existing ->
                        if (existing.bookId == bookId) {
                            val doneMsg = if (existing.failures.isEmpty()) {
                                "下载完成：共 ${existing.completedIds.size} 章"
                            } else {
                                "下载结束：已保存 ${existing.completedIds.size} 章，缺少 ${existing.failures.size} 章"
                            }
                            existing.copy(status = SfQueueItemStatus.COMPLETED, message = doneMsg)
                        } else {
                            existing
                        }
                    }
                    val finished = current.copy(items = updatedItems)
                    _state.value = finished
                    persistLocked(finished)
                    null
                }
            }

            if (step == null) {
                return isRunCurrent(runId)
            }

            val chapterId = step.chapterId

            if (downloader.isCached(chapterId)) {
                downloader.markDownloaded(chapterId)
                recordChapterSuccess(runId, bookId, chapterId)
                onChapterDownloaded(bookId, chapterId)
                consecutiveTransientFailures = 0
                continue
            }

            var chapterSuccess = false
            var circuitBreakError: SfException? = null
            var nonFatalError: Exception? = null
            val totalAttempts = maxTransientRetries + 1

            for (attempt in 1..totalAttempts) {
                currentCoroutineContext().ensureActive()
                if (!isRunCurrent(runId)) return false
                try {
                    downloader.downloadChapter(chapterId, step.freeOnly)
                    chapterSuccess = true
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SfException) {
                    if (isCircuitBreakKind(e.kind)) {
                        circuitBreakError = e
                        break
                    }
                    when (e.kind) {
                        SfFailureKind.UNPURCHASED, SfFailureKind.INVALID -> {
                            nonFatalError = e
                            break
                        }
                        SfFailureKind.NETWORK, SfFailureKind.SIGNATURE -> {
                            nonFatalError = e
                            if (attempt < totalAttempts) {
                                val label = downloader.chapterLabel(chapterId, step.index)
                                val reason = if (e.kind == SfFailureKind.SIGNATURE) "签名重试" else "网络重试"
                                updateBookMessage(runId, bookId, "$label $reason ($attempt/$maxTransientRetries)")
                                delayProvider(1200L * attempt)
                            }
                        }
                        else -> {
                            circuitBreakError = e
                            break
                        }
                    }
                } catch (e: Exception) {
                    nonFatalError = e
                    if (attempt < totalAttempts) {
                        val label = downloader.chapterLabel(chapterId, step.index)
                        updateBookMessage(runId, bookId, "$label 网络波动重试 ($attempt/$maxTransientRetries)")
                        delayProvider(1200L * attempt)
                    }
                }
            }

            if (circuitBreakError != null) {
                triggerCircuitBreak(
                    kind = circuitBreakError.kind,
                    rawMessage = circuitBreakError.message.orEmpty(),
                    runId = runId
                )
                return false
            }

            if (chapterSuccess) {
                consecutiveTransientFailures = 0
                recordChapterSuccess(runId, bookId, chapterId)
                onChapterDownloaded(bookId, chapterId)
            } else {
                val ex = nonFatalError
                if (ex is SfException &&
                    (ex.kind == SfFailureKind.UNPURCHASED || ex.kind == SfFailureKind.INVALID)
                ) {
                    consecutiveTransientFailures = 0
                    val reason = ex.message?.ifBlank {
                        if (ex.kind == SfFailureKind.UNPURCHASED) "未购买" else "章节数据无效"
                    } ?: "已跳过"
                    recordChapterFailure(runId, bookId, chapterId, reason)
                } else {
                    consecutiveTransientFailures++
                    val reason = ex?.message?.ifBlank { "网络或签名异常" } ?: "网络或签名异常"
                    if (consecutiveTransientFailures >= MAX_CONSECUTIVE_TRANSIENT_FAILURES) {
                        pauseDrain(runId, "连续下载失败（$reason），已自动暂停队列，请检查网络后手动恢复")
                        return false
                    }
                    recordChapterFailure(runId, bookId, chapterId, reason)
                }
            }
        }
    }

    private fun recordChapterSuccess(runId: Int, bookId: String, chapterId: String) {
        synchronized(stateLock) {
            if (generation != runId) return
            val current = _state.value
            val updatedItems = current.items.map { item ->
                if (item.bookId == bookId) {
                    val nextCompleted = if (chapterId in item.completedIds) item.completedIds else item.completedIds + chapterId
                    item.copy(
                        completedIds = nextCompleted,
                        failures = item.failures - chapterId,
                        message = "正在下载 (${nextCompleted.size}/${item.chapterIds.size})"
                    )
                } else {
                    item
                }
            }
            val next = current.copy(items = updatedItems)
            _state.value = next
            persistLocked(next)
        }
    }

    private fun recordChapterFailure(runId: Int, bookId: String, chapterId: String, reason: String) {
        synchronized(stateLock) {
            if (generation != runId) return
            val current = _state.value
            val updatedItems = current.items.map { item ->
                if (item.bookId == bookId) {
                    item.copy(failures = item.failures + (chapterId to reason))
                } else {
                    item
                }
            }
            val next = current.copy(items = updatedItems)
            _state.value = next
            persistLocked(next)
        }
    }

    private fun updateBookMessage(runId: Int, bookId: String, message: String) {
        synchronized(stateLock) {
            if (generation != runId) return
            val current = _state.value
            val updatedItems = current.items.map { item ->
                if (item.bookId == bookId) item.copy(message = message) else item
            }
            _state.value = current.copy(items = updatedItems, statusMessage = message)
        }
    }

    private fun triggerCircuitBreak(kind: SfFailureKind, rawMessage: String, runId: Int? = null) {
        val friendlyMessage = formatCircuitBreakMessage(kind, rawMessage)
        val jobToCancel: Job?
        synchronized(stateLock) {
            if (runId != null && (generation != runId || !_state.value.running)) return
            generation++
            jobToCancel = drainJob
            drainJob = null
            val current = _state.value
            val updatedItems = current.items.map { item ->
                if (item.status == SfQueueItemStatus.RUNNING) {
                    item.copy(status = SfQueueItemStatus.PAUSED, message = friendlyMessage)
                } else {
                    item
                }
            }
            val next = current.copy(
                items = updatedItems,
                running = false,
                paused = true,
                circuitBroken = true,
                circuitBreakKind = kind,
                statusMessage = friendlyMessage
            )
            _state.value = next
            persistLocked(next)
        }
        jobToCancel?.cancel()
    }

    private fun persistLocked(snapshot: SfDownloadQueueState) {
        runCatching { storage.write(json.encodeToString(snapshot)) }
    }

    companion object {
        private const val MAX_CONSECUTIVE_TRANSIENT_FAILURES = 3

        fun isCircuitBreakKind(kind: SfFailureKind): Boolean = when (kind) {
            SfFailureKind.RISK,
            SfFailureKind.RATE_LIMIT,
            SfFailureKind.AUTH,
            SfFailureKind.CLIENT,
            SfFailureKind.COOLDOWN -> true
            else -> false
        }

        fun formatCircuitBreakMessage(kind: SfFailureKind, rawMessage: String): String {
            val detail = rawMessage.trim().takeIf { it.isNotEmpty() }
            return when (kind) {
                SfFailureKind.RISK ->
                    "触发平台安全风控，已全局熔断暂停全部下载队列，请在官方 App 完成安全验证后再手动恢复" +
                        (detail?.let { "（$it）" } ?: "")
                SfFailureKind.RATE_LIMIT ->
                    "触发平台频率限制，已全局熔断暂停全部下载队列以保护账号，请稍后再手动恢复" +
                        (detail?.let { "（$it）" } ?: "")
                SfFailureKind.AUTH ->
                    "菠萝包登录状态已失效，已全局熔断暂停全部下载队列，请重新登录后再手动恢复" +
                        (detail?.let { "（$it）" } ?: "")
                SfFailureKind.CLIENT, SfFailureKind.COOLDOWN ->
                    "触发请求保护限制，已暂停全部下载队列" +
                        (detail?.let { "（$it）" } ?: "")
                else -> detail ?: "下载队列已暂停"
            }
        }
    }
}
