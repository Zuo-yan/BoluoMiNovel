package com.novelai.assistant.data.sf

import androidx.room.withTransaction
import com.novelai.assistant.data.db.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

internal fun reconcileSfCatalog(
    bookId: String,
    remote: List<SfRemoteChapter>,
    local: List<ChapterEntity>
): List<ChapterEntity> {
    val previous = local.associateBy { it.id }
    val current = remote.distinctBy { it.id }.mapIndexed { index, chapter ->
        val id = "$bookId:${chapter.id}"
        previous[id]?.copy(chapterIndex = index, title = chapter.title, remoteId = chapter.id, isPaid = chapter.paid)
            ?: ChapterEntity(id, bookId, index, chapter.title, "", ChapterOriginType.ORIGINAL,
                remoteId = chapter.id, isPaid = chapter.paid)
    }
    val currentIds = current.mapTo(HashSet()) { it.id }
    // Keep chapters left out of the current catalog because their existing IDs may have saved text and bookmarks.
    val retained = local.filterNot { it.id in currentIds }
        .sortedWith(compareBy<ChapterEntity> { it.chapterIndex }.thenBy { it.id })
        .mapIndexed { index, chapter -> chapter.copy(chapterIndex = current.size + index) }
    return current + retained
}

/**
 * 单章增量差分条目（纯数据模型，便于在纯 JVM 单测中直接验证）。
 */
data class SfIncrementalChapter(
    val localId: String,
    val remoteId: String,
    val title: String,
    val isPaid: Boolean,
    val volume: String = ""
)

/**
 * 单本菠萝包书籍的本地缓存与远端目录增量差分结果。
 */
data class SfIncrementalDiff(
    val bookId: String,
    val bookTitle: String,
    val alreadyCachedCount: Int,
    val totalRemoteCount: Int,
    val newDownloadableChapters: List<SfIncrementalChapter>,
    val newVipChapters: List<SfIncrementalChapter>,
    val allUncachedFreeIds: List<String>,
    val allUncachedVipIds: List<String>,
    val isInitialSync: Boolean = false
) {
    val newFreeCount: Int get() = newDownloadableChapters.size
    val newVipCount: Int get() = newVipChapters.size
    val newDownloadableIds: List<String> get() = newDownloadableChapters.map { it.localId }
    val newVipIds: List<String> get() = newVipChapters.map { it.localId }
    val allNewChapterIds: List<String> get() = (newDownloadableIds + newVipIds).distinct()
    val newChapterTitles: List<String> get() = (newDownloadableChapters + newVipChapters).map { it.title }
    val hasUpdates: Boolean get() = newDownloadableChapters.isNotEmpty() || newVipChapters.isNotEmpty()

    companion object {
        /**
         * 对比本地章节（含已缓存状态）与远端最新目录，区分：
         * - 已缓存/已下载章节（绝不重复下载）
         * - 新增免费/可下载章节（加入一键增量补下载目标）
         * - 新增未购 VIP 章节（仅统计与提示，绝不尝试绕过）
         */
        fun compute(
            bookId: String,
            bookTitle: String,
            localChapters: List<ChapterEntity>,
            remoteChapters: List<SfRemoteChapter>,
            previousPendingIds: Set<String> = emptySet()
        ): SfIncrementalDiff {
            val localById = localChapters.associateBy { it.id }
            val cachedIds = localChapters
                .filter { it.content.isNotBlank() }
                .map { it.id }
                .toSet()
            val isInitialSync = localChapters.isEmpty()

            var alreadyCached = 0
            val newDownloadable = mutableListOf<SfIncrementalChapter>()
            val newVip = mutableListOf<SfIncrementalChapter>()
            val allUncachedFree = mutableListOf<String>()
            val allUncachedVip = mutableListOf<String>()

            for (rc in remoteChapters) {
                val localId = "$bookId:${rc.id}"
                if (localId in cachedIds) {
                    alreadyCached++
                    continue
                }
                if (rc.paid) {
                    allUncachedVip += localId
                } else {
                    allUncachedFree += localId
                }

                val isNewlyAdded = !isInitialSync && localId !in localById
                val isStillPending = localId in previousPendingIds
                if (isNewlyAdded || isStillPending) {
                    val item = SfIncrementalChapter(
                        localId = localId,
                        remoteId = rc.id,
                        title = rc.title,
                        isPaid = rc.paid,
                        volume = rc.volume
                    )
                    if (rc.paid) {
                        newVip += item
                    } else {
                        newDownloadable += item
                    }
                }
            }

            return SfIncrementalDiff(
                bookId = bookId,
                bookTitle = bookTitle,
                alreadyCachedCount = alreadyCached,
                totalRemoteCount = remoteChapters.size,
                newDownloadableChapters = newDownloadable,
                newVipChapters = newVip,
                allUncachedFreeIds = allUncachedFree,
                allUncachedVipIds = allUncachedVip,
                isInitialSync = isInitialSync
            )
        }

        /**
         * 二次安全过滤：从候选章节中仅保留「本地未缓存且非未购 VIP」的可下载章节 ID。
         */
        fun filterDownloadableTargets(
            localChapters: List<ChapterEntity>,
            candidateIds: Collection<String>
        ): List<String> {
            val wanted = candidateIds.toSet()
            if (wanted.isEmpty()) return emptyList()
            return localChapters
                .filter { ch ->
                    ch.id in wanted &&
                        !ch.isPaid &&
                        ch.content.isBlank()
                }
                .map { it.id }
        }
    }
}

/**
 * 单本书执行增量追更后的完整结果（同时包含差分明细与可直接落库的 ShelfUpdate）。
 */
data class SfIncrementalUpdateResult(
    val diff: SfIncrementalDiff,
    val shelfUpdate: ShelfUpdate
)

@Singleton
class SfLibraryRepository @Inject constructor(
    private val db: NovelDatabase,
    private val session: SfSessionRepository
) {
    private val locks = ConcurrentHashMap<String, Mutex>()
    val cacheBytes: Flow<Long> = db.chapterDao().observeCacheBytes()
    suspend fun clearReadingCache() = db.chapterDao().clearReadingCache()

    fun observeOfflineCoverage(): Flow<Map<String, SfOfflineBookCoverage>> =
        db.chapterDao().observeOfflineBookCoverage(BookSourceType.BOLUOBAO)
            .map { coverage -> coverage.associateBy { it.bookId } }

    suspend fun ensureLocalCatalog(bookId: String) {
        val chapters = db.chapterDao()
        if (chapters.hasRemoteChapters(bookId)) return
        openBook(bookId.removePrefix("sf:"))
        check(chapters.hasRemoteChapters(bookId)) { "未获取到章节目录，请稍后重试" }
    }

    suspend fun getMissingFreeChapterIds(bookId: String): List<String> {
        ensureLocalCatalog(bookId)
        return db.chapterDao().getMissingFreeChapterIds(bookId)
    }

    /** Refresh directory metadata, preserving cached text, downloads, AI chapters and local progress. */
    suspend fun openBook(remoteId: String): String {
        val catalog = session.catalog(remoteId)
        return syncCatalogToDb(remoteId, catalog)
    }

    internal suspend fun syncCatalogToDb(remoteId: String, catalog: SfCatalog): String {
        val bookId = "sf:$remoteId"
        db.withTransaction {
            val previous = db.bookDao().getById(bookId)
            val old = db.chapterDao().getByBook(bookId)
            val chapters = reconcileSfCatalog(bookId, catalog.chapters, old)
            val oldById = old.associateBy { it.id }
            db.chapterDao().insertAll(chapters.filter { it != oldById[it.id] })
            val oldPosition = previous?.currentReadingChapterIndex
            val lastReadId = if ((previous?.lastReadAt ?: 0L) > 0) {
                old.firstOrNull { it.chapterIndex == oldPosition }?.id
            } else null
            val updatedPosition = chapters.firstOrNull { it.id == lastReadId }?.chapterIndex
            val count = chapters.size
            db.bookDao().insert(previous?.copy(title = catalog.title, author = catalog.author,
                coverUri = previous.coverUri ?: catalog.cover, totalChapters = count,
                currentReadingChapterIndex = updatedPosition ?: oldPosition ?: 0)
                ?: BookEntity(bookId, catalog.title, catalog.author, catalog.cover,
                    "https://book.sfacg.com/Novel/$remoteId/", BookSourceType.BOLUOBAO, count, inBookshelf = false))
        }
        return bookId
    }

    /**
     * 检查单本菠萝包书籍增量更新：
     * 先读取本地已缓存章节，再拉取远端最新目录与详情并计算差分，同步目录后按最新 Room 缓存二次剔除刚下完的章节。
     */
    suspend fun checkBookIncrementalUpdate(
        bookId: String,
        previousUpdate: ShelfUpdate? = null
    ): SfIncrementalUpdateResult {
        val checkStartedAt = System.currentTimeMillis()
        val remoteId = bookId.removePrefix("sf:")
        val beforeChapters = db.chapterDao().getByBook(bookId).filter { it.remoteId != null }
        val detail = session.novelDetail(remoteId)
        val catalog = session.catalog(remoteId)
        val resolvedTitle = detail.title.ifBlank { catalog.title }.ifBlank {
            db.bookDao().getById(bookId)?.title.orEmpty()
        }
        val previousPending = buildSet {
            previousUpdate?.added?.let { addAll(it) }
            previousUpdate?.addedFree?.let { addAll(it) }
            previousUpdate?.addedVip?.let { addAll(it) }
        }
        val rawDiff = SfIncrementalDiff.compute(
            bookId = bookId,
            bookTitle = resolvedTitle,
            localChapters = beforeChapters,
            remoteChapters = catalog.chapters,
            previousPendingIds = previousPending
        )
        syncCatalogToDb(remoteId, catalog)

        val currentBook = db.bookDao().getById(bookId)
        val remoteIds = catalog.chapters.mapTo(HashSet()) { it.id }
        val syncedChapters = db.chapterDao().getByBook(bookId).filter { it.remoteId in remoteIds }
        val cachedNow = syncedChapters
            .filter { it.content.isNotBlank() }
            .map { it.id }
            .toSet()
        // 追更期间若后台队列已下完部分章节，立即剔除防旧快照覆盖
        val filteredFree = rawDiff.newDownloadableChapters.filterNot { it.localId in cachedNow }
        val filteredVip = rawDiff.newVipChapters.filterNot { it.localId in cachedNow }
        val diff = rawDiff.copy(
            alreadyCachedCount = cachedNow.size,
            newDownloadableChapters = filteredFree,
            newVipChapters = filteredVip,
            allUncachedFreeIds = rawDiff.allUncachedFreeIds.filterNot { it in cachedNow },
            allUncachedVipIds = rawDiff.allUncachedVipIds.filterNot { it in cachedNow }
        )

        val unread = syncedChapters.count { c ->
            c.chapterIndex > (currentBook?.takeIf { it.lastReadAt > 0 }?.currentReadingChapterIndex ?: -1)
        }
        val shelfUpdate = ShelfUpdate(
            latest = detail.latestChapterTitle.ifBlank { syncedChapters.lastOrNull()?.title.orEmpty() },
            time = detail.lastUpdateTime.replace("T", " "),
            unread = unread,
            added = diff.allNewChapterIds,
            checkedAt = checkStartedAt,
            error = null,
            addedFree = diff.newDownloadableIds,
            addedVip = diff.newVipIds,
            addedTitles = diff.newChapterTitles.take(30),
            bookTitle = resolvedTitle
        )
        return SfIncrementalUpdateResult(diff = diff, shelfUpdate = shelfUpdate)
    }

    suspend fun readable(chapterId: String, pin: Boolean = false, freeOnly: Boolean = false): ChapterEntity =
        locks.getOrPut(chapterId) { Mutex() }.withLock {
            val chapter = db.chapterDao().getById(chapterId) ?: error("章节已被删除")
            if (chapter.content.isNotBlank()) {
                if (pin && chapter.remoteId != null) db.chapterDao().cacheRemote(chapter.id, chapter.content, true)
                return@withLock chapter.copy(downloaded = chapter.downloaded || pin)
            }
            if (freeOnly && chapter.isPaid) {
                throw SfException(SfFailureKind.UNPURCHASED, "本章为 VIP 章节，已自动跳过（仅下载免费章）")
            }
            val remoteId = chapter.remoteId ?: error(chapter.fetchError.ifBlank { "本章没有可阅读的正文" })
            try {
                val content = session.chapter(remoteId, chapter.isPaid)
                db.chapterDao().cacheRemote(chapter.id, content, pin)
                chapter.copy(content = content, downloaded = chapter.downloaded || pin, fetchError = "")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                db.chapterDao().setFetchError(chapter.id, e.message ?: "正文加载失败")
                throw e
            }
        }

    /**
     * Load the chapter once for read/cache, along with row/count summaries.
     * Cached text is still paired with a fresh anonymous summary request so
     * comment badges do not become stale; failures only affect the badges.
     */
    suspend fun readableWithComments(
        chapterId: String
    ): Pair<ChapterEntity, List<SfParagraphCommentSummary>> =
        locks.getOrPut(chapterId) { Mutex() }.withLock {
            val chapter = db.chapterDao().getById(chapterId) ?: error("章节已被删除")
            val remoteId = chapter.remoteId ?: return@withLock chapter to emptyList()
            var loaded = chapter
            if (chapter.content.isBlank()) {
                val (content, summaries) = session.chapterWithComments(remoteId, chapter.isPaid)
                db.chapterDao().cacheRemote(chapter.id, content, false)
                loaded = chapter.copy(content = content, fetchError = "")
                loaded to summaries
            } else {
                // A cached chapter does not contain server metadata. Fetch just
                // the summary fields as part of this one read; if the optional
                // response cannot be read, return text without inventing badges.
                val summaries = runCatching {
                    session.chapterWithComments(remoteId, chapter.isPaid).second
                }.getOrDefault(emptyList())
                loaded to summaries
            }
        }
}
