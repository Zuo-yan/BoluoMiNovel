package com.novelai.assistant.data.sf

import com.novelai.assistant.data.db.NovelDatabase
import com.novelai.assistant.data.security.SecureStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class SfDownloadTask(
    val bookId: String = "",
    val title: String = "",
    val chapterIds: List<String> = emptyList(),
    val completed: Int = 0,
    val failures: Map<String, String> = emptyMap(),
    val running: Boolean = false,
    val paused: Boolean = false,
    val message: String = ""
)

/**
 * 菠萝包离线下载管理器：
 * - 底层由 [SfBatchDownloadQueue] 驱动，支持多本书有序排队、持久化恢复、执行前 VIP 复核与全局风控/限流熔断；
 * - 保持单书 [task] / [start] / [pause] / [resume] 兼容 API，供既有阅读器与目录界面无感复用。
 */
@Singleton
class SfDownloadManager @Inject constructor(
    private val library: SfLibraryRepository,
    private val db: NovelDatabase,
    private val storage: SecureStorage,
    private val api: SfApi,
    private val updateStore: SfUpdateCheckStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val queueEngine = SfBatchDownloadQueue(
        downloader = object : SfChapterDownloader {
            override suspend fun isCached(chapterId: String): Boolean = withContext(Dispatchers.IO) {
                db.chapterDao().getById(chapterId)?.content?.isNotBlank() == true
            }

            override suspend fun markDownloaded(chapterId: String) {
                withContext(Dispatchers.IO) {
                    val chapter = db.chapterDao().getById(chapterId)
                    if (chapter != null && chapter.content.isNotBlank() && !chapter.downloaded) {
                        db.chapterDao().cacheRemote(chapterId, chapter.content, true)
                    }
                }
            }

            override suspend fun downloadChapter(chapterId: String) {
                downloadChapter(chapterId, freeOnly = false)
            }

            override suspend fun downloadChapter(chapterId: String, freeOnly: Boolean) {
                // 实际发起网络请求前重读 Room 最新状态，复核缓存与 VIP 权限
                val latest = withContext(Dispatchers.IO) { db.chapterDao().getById(chapterId) }
                    ?: throw SfException(SfFailureKind.INVALID, "章节已被删除")
                if (latest.content.isNotBlank()) {
                    if (!latest.downloaded) {
                        withContext(Dispatchers.IO) {
                            db.chapterDao().cacheRemote(chapterId, latest.content, true)
                        }
                    }
                    return
                }
                if (freeOnly && latest.isPaid) {
                    throw SfException(SfFailureKind.UNPURCHASED, "本章为 VIP 章节，已自动跳过（仅下载免费章）")
                }
                // 严格复用 SfLibraryRepository -> SfSessionRepository -> SfApi -> SfRequestGuard 节流与风控保护
                library.readable(chapterId, pin = true, freeOnly = freeOnly)
            }

            override suspend fun chapterLabel(chapterId: String, fallbackIndex: Int): String =
                withContext(Dispatchers.IO) {
                    db.chapterDao().getById(chapterId)?.title?.ifBlank { "第 ${fallbackIndex + 1} 章" }
                        ?: "第 ${fallbackIndex + 1} 章"
                }
        },
        storage = object : SfQueueStorage {
            override fun read(): String? {
                val persisted = storage.getPlain(KEY_QUEUE)
                if (!persisted.isNullOrBlank()) return persisted
                // 兼容迁移旧版单书下载任务
                val legacyRaw = storage.getPlain(KEY_LEGACY_TASK) ?: return null
                val legacy = runCatching { json.decodeFromString<SfDownloadTask>(legacyRaw) }.getOrNull()
                    ?: return null
                if (legacy.bookId.isBlank() || legacy.chapterIds.isEmpty()) return null
                val migrated = SfDownloadQueueState(
                    items = listOf(
                        SfQueuedBookTask(
                            bookId = legacy.bookId,
                            title = legacy.title.ifBlank { legacy.bookId },
                            chapterIds = legacy.chapterIds.distinct(),
                            failures = legacy.failures,
                            status = if (legacy.running || legacy.paused) SfQueueItemStatus.PAUSED else SfQueueItemStatus.COMPLETED,
                            message = legacy.message
                        )
                    ),
                    activeBookId = legacy.bookId,
                    running = false,
                    paused = legacy.running || legacy.paused,
                    statusMessage = legacy.message
                )
                return json.encodeToString(migrated)
            }

            override fun write(raw: String) {
                storage.putPlain(KEY_QUEUE, raw)
            }
        },
        safetyState = api.guard.state,
        scope = scope,
        ioDispatcher = Dispatchers.IO,
        onChapterDownloaded = { bookId, chapterId ->
            updateStore.markChaptersDownloaded(bookId, setOf(chapterId))
        }
    )

    val queue: StateFlow<SfDownloadQueueState> = queueEngine.state

    private val _task = MutableStateFlow(projectLegacyTask(queueEngine.state.value))
    val task: StateFlow<SfDownloadTask> = _task.asStateFlow()

    init {
        scope.launch {
            queueEngine.state.collect { state ->
                val legacy = projectLegacyTask(state)
                _task.value = legacy
                runCatching { storage.putPlain(KEY_LEGACY_TASK, json.encodeToString(legacy)) }
            }
        }
    }

    /**
     * 兼容旧单书入口：将本书加入队列；若队列处于手动暂停或全局熔断态则仅入队而不强制拉起全队列。
     */
    suspend fun start(bookId: String, chapterIds: List<String>) {
        val protection = api.guard.state.value
        if (protection.blocked) throw SfException(protection.kind!!, protection.message)
        require(chapterIds.isNotEmpty()) { "请选择章节" }
        val title = withContext(Dispatchers.IO) {
            db.bookDao().getById(bookId)?.title.orEmpty()
        }
        val current = queueEngine.state.value
        queueEngine.enqueueBook(
            bookId = bookId,
            title = title,
            chapterIds = chapterIds.distinct(),
            autoStart = !current.paused && !current.circuitBroken,
            freeOnly = false
        )
    }

    /**
     * 加入多书批量下载队列（按 bookId 去重合并）。
     */
    suspend fun enqueueBook(
        bookId: String,
        chapterIds: List<String>,
        title: String? = null,
        freeOnly: Boolean = false
    ): Boolean {
        val protection = api.guard.state.value
        if (protection.blocked) throw SfException(protection.kind!!, protection.message)
        val cleanIds = chapterIds.distinct()
        if (cleanIds.isEmpty()) return false
        val resolvedTitle = title?.takeIf { it.isNotBlank() }
            ?: withContext(Dispatchers.IO) { db.bookDao().getById(bookId)?.title.orEmpty() }
        return queueEngine.enqueueBook(
            bookId = bookId,
            title = resolvedTitle,
            chapterIds = cleanIds,
            autoStart = true,
            freeOnly = freeOnly
        )
    }

    /**
     * 批量将多本书及待下载章节加入队列，返回实际入队/更新的书籍数。
     */
    suspend fun enqueueBooks(
        entries: List<Pair<String, List<String>>>,
        freeOnly: Boolean = false
    ): Int {
        val protection = api.guard.state.value
        if (protection.blocked) throw SfException(protection.kind!!, protection.message)
        if (entries.isEmpty()) return 0
        val resolved = withContext(Dispatchers.IO) {
            entries.mapNotNull { (bookId, chapterIds) ->
                val clean = chapterIds.distinct()
                if (clean.isEmpty()) null
                else Triple(bookId, db.bookDao().getById(bookId)?.title.orEmpty().ifBlank { bookId }, clean)
            }
        }
        return queueEngine.enqueueBooks(resolved, autoStart = true, freeOnly = freeOnly)
    }

    fun pause(message: String = "已暂停，成功章节已保存") = queueEngine.pause(message)

    fun resume() = queueEngine.resume()

    fun pauseQueue(message: String = "已暂停下载队列，已完成章节已保存") = queueEngine.pause(message)

    fun resumeQueue() = queueEngine.resume()

    fun retryMissing(bookId: String) = queueEngine.retryMissing(bookId)

    fun removeBook(bookId: String) = queueEngine.removeBook(bookId)

    fun clearCompleted() = queueEngine.clearCompleted()

    fun clearQueue() = queueEngine.clearQueue()

    private fun projectLegacyTask(state: SfDownloadQueueState): SfDownloadTask {
        val item = state.activeItem ?: return SfDownloadTask()
        val legacy = item.toLegacyTask(state.running)
        return if (state.circuitBroken && state.statusMessage.isNotBlank()) {
            legacy.copy(running = false, paused = true, message = state.statusMessage)
        } else {
            legacy
        }
    }

    private companion object {
        const val KEY_QUEUE = "sf_download_queue_v2"
        const val KEY_LEGACY_TASK = "sf_download_task"
    }
}
