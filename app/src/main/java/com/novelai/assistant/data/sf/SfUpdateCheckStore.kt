package com.novelai.assistant.data.sf

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class ShelfUpdate(
    val latest: String = "",
    val time: String = "",
    val unread: Int = 0,
    val added: List<String> = emptyList(),
    val checkedAt: Long = 0,
    val error: String? = null,
    val addedFree: List<String> = emptyList(),
    val addedVip: List<String> = emptyList(),
    val addedTitles: List<String> = emptyList(),
    val bookTitle: String = ""
) {
    /**
     * 本次新增且可直接补下载的免费章节 ID 列表（兼容旧数据仅填充 `added` 的情况）。
     */
    val downloadableIds: List<String>
        get() = if (addedFree.isNotEmpty() || addedVip.isNotEmpty()) addedFree else added

    val newFreeCount: Int get() = downloadableIds.size
    val newVipCount: Int get() = addedVip.size
    val hasDownloadableUpdates: Boolean get() = downloadableIds.isNotEmpty()
    val hasAnyUpdates: Boolean get() = added.isNotEmpty() || addedFree.isNotEmpty() || addedVip.isNotEmpty()

    fun withoutChapters(downloadedIds: Set<String>): ShelfUpdate {
        if (downloadedIds.isEmpty()) return this
        val nextAdded = added.filterNot { it in downloadedIds }
        val nextFree = addedFree.filterNot { it in downloadedIds }
        val nextVip = addedVip.filterNot { it in downloadedIds }
        if (nextAdded == added && nextFree == addedFree && nextVip == addedVip) return this
        return copy(
            added = nextAdded,
            addedFree = nextFree,
            addedVip = nextVip
        )
    }

    fun label(): String {
        if (error != null) return error
        val base = "更新：$time · 未读 $unread 章\n$latest"
        val details = buildList {
            if (addedFree.isNotEmpty() || addedVip.isNotEmpty()) {
                if (addedFree.isNotEmpty()) add("新增可下 ${addedFree.size} 章")
                if (addedVip.isNotEmpty()) add("新增 VIP ${addedVip.size} 章")
            } else if (added.isNotEmpty()) {
                add("新增 ${added.size} 章")
            }
        }
        return if (details.isEmpty()) base else "$base · ${details.joinToString(" / ")}"
    }
}

@Singleton
class SfUpdateCheckStore internal constructor(
    private val json: Json,
    private val readRaw: () -> String?,
    private val writeRaw: (String) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        json: Json
    ) : this(
        json = json,
        readRaw = {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_RESULTS, null)
        },
        writeRaw = { encoded ->
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_RESULTS, encoded)
                .apply()
        }
    )

    private val storeLock = Any()
    private val downloadedAtByBook = HashMap<String, MutableMap<String, Long>>()
    private val _updates = MutableStateFlow(load())
    val updates: StateFlow<Map<String, ShelfUpdate>> = _updates.asStateFlow()

    fun load(): Map<String, ShelfUpdate> = runCatching {
        val raw = readRaw() ?: return@runCatching emptyMap()
        json.decodeFromString<Map<String, ShelfUpdate>>(raw)
    }.getOrDefault(emptyMap())

    fun save(map: Map<String, ShelfUpdate>) {
        synchronized(storeLock) {
            val sanitized = map.mapValues { (bookId, entry) -> stripRecentlyDownloadedLocked(bookId, entry) }
            _updates.value = sanitized
            writeRaw(json.encodeToString(sanitized))
        }
    }

    fun put(bookId: String, entry: ShelfUpdate) {
        synchronized(storeLock) {
            val sanitized = stripRecentlyDownloadedLocked(bookId, entry)
            val snapshot = _updates.value + (bookId to sanitized)
            _updates.value = snapshot
            writeRaw(json.encodeToString(snapshot))
        }
    }

    /**
     * 将已成功缓存/下载的章节从待补下载列表中移除，并记录完成时间戳以防并发中的旧追更任务回写覆盖。
     */
    fun markChaptersDownloaded(bookId: String, downloadedIds: Set<String>) {
        if (downloadedIds.isEmpty()) return
        synchronized(storeLock) {
            val now = clock()
            val bookHistory = downloadedAtByBook.getOrPut(bookId) { LinkedHashMap() }
            downloadedIds.forEach { id -> bookHistory[id] = now }
            if (bookHistory.size > MAX_BOOK_HISTORY) {
                val overflow = bookHistory.size - MAX_BOOK_HISTORY
                val iterator = bookHistory.entries.iterator()
                repeat(overflow) {
                    if (iterator.hasNext()) {
                        iterator.next()
                        iterator.remove()
                    }
                }
            }

            val current = _updates.value
            val existing = current[bookId] ?: return
            val updated = existing.withoutChapters(downloadedIds)
            if (updated == existing) return
            val snapshot = current + (bookId to updated)
            _updates.value = snapshot
            writeRaw(json.encodeToString(snapshot))
        }
    }

    private fun stripRecentlyDownloadedLocked(bookId: String, entry: ShelfUpdate): ShelfUpdate {
        val history = downloadedAtByBook[bookId] ?: return entry
        if (history.isEmpty()) return entry
        val cutoff = entry.checkedAt
        val downloadedAfterCheck = history.entries
            .filter { (_, ts) -> cutoff <= 0L || ts >= cutoff }
            .map { it.key }
            .toSet()
        return entry.withoutChapters(downloadedAfterCheck)
    }

    private companion object {
        const val PREFS_NAME = "sf_update_checks"
        const val KEY_RESULTS = "results"
        const val MAX_BOOK_HISTORY = 500
    }
}
