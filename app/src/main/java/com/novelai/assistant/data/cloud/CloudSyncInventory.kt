package com.novelai.assistant.data.cloud

import com.novelai.assistant.data.db.NovelDatabase
import com.novelai.assistant.data.sf.SfSessionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import javax.inject.Inject
import javax.inject.Singleton

internal enum class SyncItemState {
    SYNCED,
    PENDING,
    SYNCING,
    NEEDS_ACTION,
    LOCAL_ONLY
}

internal data class SyncBookDetail(
    val title: String,
    val sourceLabel: String,
    val state: SyncItemState,
    val detailText: String
)

internal data class SyncCategorySummary(
    val id: String,
    val title: String,
    val subtitle: String,
    val totalCount: Int,
    val syncedCount: Int,
    val pendingCount: Int,
    val state: SyncItemState,
    val bookDetails: List<SyncBookDetail> = emptyList()
)

internal data class CloudSyncInventory(
    val totalSyncedRecords: Int = 0,
    val totalPendingRecords: Int = 0,
    val totalLocalOnlyRecords: Int = 0,
    val syncedCategories: List<SyncCategorySummary> = emptyList(),
    val localOnlyCategories: List<SyncCategorySummary> = emptyList()
)

internal data class InventoryKeyStatus(
    val total: Int,
    val synced: Int,
    val pending: Int
)

internal data class LocalBookInventoryRow(
    val id: String,
    val syncId: String,
    val title: String,
    val sourceType: String,
    val inBookshelf: Boolean
)

internal data class CachedBookInventoryRow(
    val title: String,
    val cachedChapters: Int
)

internal data class LocalSourceBookRow(
    val title: String,
    val sourceType: String,
    val originalChapters: Int
)

internal fun classifyPortableKeys(
    localValues: Map<String, JsonObject>,
    baseline: Map<String, CloudReplicaRow>,
    pendingKeys: Set<String>
): Map<String, Boolean> {
    val result = linkedMapOf<String, Boolean>()
    val keys = (localValues.keys + baseline.keys).filter { !it.startsWith("vault/") && !it.startsWith("conflict/") }
    for (key in keys) {
        val current = localValues[key]
        val previous = baseline[key]
        val previousLocal = previous?.localValue?.let {
            runCatching { cloudJson.decodeFromString<JsonObject>(it) }.getOrNull()
        }
        val isPending = key in pendingKeys ||
            (current != null && current != previousLocal) ||
            (current == null && previous?.cloudValue != null)
        if (current != null || isPending) {
            result[key] = isPending
        }
    }
    return result
}

internal fun summarizePortableCategories(
    keyPendingMap: Map<String, Boolean>,
    syncing: Boolean,
    vaultState: CloudVaultSyncState,
    vaultPending: Boolean,
    providerCount: Int,
    routeCount: Int,
    shelfBookRows: List<LocalBookInventoryRow>
): List<SyncCategorySummary> {
    fun countByPrefixes(vararg prefixes: String): InventoryKeyStatus {
        var total = 0
        var synced = 0
        var pending = 0
        keyPendingMap.forEach { (key, isPending) ->
            if (prefixes.any { key.startsWith(it) }) {
                total++
                if (isPending) pending++ else synced++
            }
        }
        return InventoryKeyStatus(total, synced, pending)
    }

    fun resolveState(pending: Int, total: Int): SyncItemState = when {
        pending > 0 && syncing -> SyncItemState.SYNCING
        pending > 0 -> SyncItemState.PENDING
        total >= 0 -> SyncItemState.SYNCED
        else -> SyncItemState.SYNCED
    }

    val bookshelfStats = countByPrefixes("book/", "category/")
    val progressStats = countByPrefixes("progress/", "bookmark/")
    val chapterStats = countByPrefixes("chapter/")
    val creationStats = countByPrefixes("outline/", "discussion/", "chat/", "project/", "message/", "note/")
    val prefStats = countByPrefixes("prefs/")

    val bookDetails = shelfBookRows
        .filter { it.inBookshelf || keyPendingMap["book/${it.syncId}"] == true }
        .map { row ->
            val bookPending = keyPendingMap["book/${row.syncId}"] == true
            val progressPending = keyPendingMap["progress/${row.syncId}"] == true
            val isPending = bookPending || progressPending
            val state = when {
                isPending && syncing -> SyncItemState.SYNCING
                isPending -> SyncItemState.PENDING
                else -> SyncItemState.SYNCED
            }
            val detail = when {
                !row.inBookshelf && bookPending -> "移出书架待同步"
                bookPending || progressPending -> "书架信息或阅读进度待自动同步"
                else -> "书架与阅读进度已同步"
            }
            SyncBookDetail(
                title = row.title.ifBlank { "未命名书籍" },
                sourceLabel = sourceTypeDisplayName(row.sourceType),
                state = state,
                detailText = detail
            )
        }

    val vaultTotal = providerCount + routeCount
    val vaultCategoryState = when {
        vaultState == CloudVaultSyncState.LEGACY_PASSPHRASE_REQUIRED ||
            vaultState == CloudVaultSyncState.SERVER_UPGRADE_REQUIRED ||
            vaultState == CloudVaultSyncState.ERROR -> SyncItemState.NEEDS_ACTION
        syncing && vaultPending -> SyncItemState.SYNCING
        vaultPending || vaultState == CloudVaultSyncState.PENDING -> SyncItemState.PENDING
        else -> SyncItemState.SYNCED
    }
    val vaultPendingCount = if (vaultCategoryState == SyncItemState.PENDING || vaultCategoryState == SyncItemState.SYNCING) {
        maxOf(1, vaultTotal)
    } else 0
    val vaultSyncedCount = if (vaultCategoryState == SyncItemState.SYNCED) vaultTotal else 0
    val vaultSubtitle = when (vaultState) {
        CloudVaultSyncState.LEGACY_PASSPHRASE_REQUIRED -> "检测到旧版加密密钥库，需输入旧恢复口令迁移或重建"
        CloudVaultSyncState.SERVER_UPGRADE_REQUIRED -> "云端服务尚未升级免口令密钥接口，待服务端更新"
        CloudVaultSyncState.ERROR -> "密钥库同步遇到异常，可重试自动同步"
        else -> "已配置 $providerCount 个服务商 · $routeCount 个场景路由（端到端加密自动同步）"
    }

    return listOf(
        SyncCategorySummary(
            id = "bookshelf",
            title = "书架与分类",
            subtitle = "书架藏书清单、自定义分类与书架排序状态",
            totalCount = bookshelfStats.total,
            syncedCount = bookshelfStats.synced,
            pendingCount = bookshelfStats.pending,
            state = resolveState(bookshelfStats.pending, bookshelfStats.total),
            bookDetails = bookDetails
        ),
        SyncCategorySummary(
            id = "progress",
            title = "阅读进度与书签",
            subtitle = "章节位置、段落锚点与书签标记",
            totalCount = progressStats.total,
            syncedCount = progressStats.synced,
            pendingCount = progressStats.pending,
            state = resolveState(progressStats.pending, progressStats.total)
        ),
        SyncCategorySummary(
            id = "ai_chapters",
            title = "AI 续写与原创章节",
            subtitle = "所有 AI 续写分支章节及 AI 原创作品正文",
            totalCount = chapterStats.total,
            syncedCount = chapterStats.synced,
            pendingCount = chapterStats.pending,
            state = resolveState(chapterStats.pending, chapterStats.total)
        ),
        SyncCategorySummary(
            id = "creation",
            title = "大纲、伴读与创作工坊",
            subtitle = "双层大纲、剧情讨论、伴读对话、工坊项目与设定笔记",
            totalCount = creationStats.total,
            syncedCount = creationStats.synced,
            pendingCount = creationStats.pending,
            state = resolveState(creationStats.pending, creationStats.total)
        ),
        SyncCategorySummary(
            id = "vault",
            title = "API Key 与模型路由",
            subtitle = vaultSubtitle,
            totalCount = vaultTotal,
            syncedCount = vaultSyncedCount,
            pendingCount = vaultPendingCount,
            state = vaultCategoryState
        ),
        SyncCategorySummary(
            id = "prefs",
            title = "阅读与个人资料偏好",
            subtitle = "字号行距、主题外观、听书设置与个人资料展示偏好",
            totalCount = prefStats.total,
            syncedCount = prefStats.synced,
            pendingCount = prefStats.pending,
            state = resolveState(prefStats.pending, prefStats.total)
        )
    )
}

internal fun summarizeLocalOnlyCategories(
    cachedBooks: List<CachedBookInventoryRow>,
    localSourceBooks: List<LocalSourceBookRow>,
    localReferenceFileCount: Int,
    sfAccountName: String?,
    sfHasSession: Boolean
): List<SyncCategorySummary> {
    val cachedChaptersTotal = cachedBooks.sumOf { it.cachedChapters }
    val cachedDetails = cachedBooks.map {
        SyncBookDetail(
            title = it.title.ifBlank { "未命名书籍" },
            sourceLabel = "云端书缓存",
            state = SyncItemState.LOCAL_ONLY,
            detailText = "本机已缓存 ${it.cachedChapters} 章正文 · 书架与进度自动同步"
        )
    }

    val localOriginalChaptersTotal = localSourceBooks.sumOf { it.originalChapters }
    val localDetails = localSourceBooks.map {
        SyncBookDetail(
            title = it.title.ifBlank { "未命名本地书" },
            sourceLabel = sourceTypeDisplayName(it.sourceType),
            state = SyncItemState.LOCAL_ONLY,
            detailText = "原著 ${it.originalChapters} 章仅留本机 · AI 续写与进度自动同步"
        )
    }

    val sfDetails = if (sfHasSession) {
        listOf(
            SyncBookDetail(
                title = sfAccountName?.takeIf { it.isNotBlank() } ?: "菠萝包账号",
                sourceLabel = "仅本机",
                state = SyncItemState.LOCAL_ONLY,
                detailText = "登录凭证由本机 Keystore 加密保管，不上传云端"
            )
        )
    } else emptyList()

    return listOf(
        SyncCategorySummary(
            id = "cached_chapters",
            title = "云端书本机缓存正文",
            subtitle = "菠萝包 / 番茄已缓存正文本地保留，换机按需加载；书架和阅读进度仍自动同步",
            totalCount = cachedChaptersTotal,
            syncedCount = 0,
            pendingCount = 0,
            state = SyncItemState.LOCAL_ONLY,
            bookDetails = cachedDetails
        ),
        SyncCategorySummary(
            id = "local_books",
            title = "本地导入原书与附件",
            subtitle = "共 ${localSourceBooks.size} 本原书（$localOriginalChaptersTotal 章）与 $localReferenceFileCount 份参考文件；仅留本机以保护存储空间",
            totalCount = localSourceBooks.size + localReferenceFileCount,
            syncedCount = 0,
            pendingCount = 0,
            state = SyncItemState.LOCAL_ONLY,
            bookDetails = localDetails
        ),
        SyncCategorySummary(
            id = "sf_session",
            title = "菠萝包平台账号会话",
            subtitle = if (sfHasSession) "已在本机加密保存，不参与跨设备云同步" else "当前未登录第三方小说平台账号",
            totalCount = if (sfHasSession) 1 else 0,
            syncedCount = 0,
            pendingCount = 0,
            state = SyncItemState.LOCAL_ONLY,
            bookDetails = sfDetails
        )
    )
}

internal fun sourceTypeDisplayName(sourceType: String): String = when (sourceType) {
    "BOLUOBAO" -> "菠萝包"
    "FANQIE" -> "番茄小说"
    "LOCAL_TXT" -> "本地 TXT"
    "LOCAL_EPUB" -> "本地 EPUB"
    "LOCAL_MD" -> "本地 Markdown"
    "AI_ORIGINAL" -> "AI 原创"
    else -> "书籍"
}

@Singleton
internal class CloudSyncInventoryBuilder @Inject constructor(
    private val database: NovelDatabase,
    private val vault: CloudVault,
    private val sfSession: SfSessionRepository
) {
    private val db get() = database.openHelper.readableDatabase

    suspend fun build(
        localValues: Map<String, JsonObject>,
        baseline: Map<String, CloudReplicaRow>,
        pendingKeys: Set<String>,
        syncing: Boolean
    ): CloudSyncInventory = withContext(Dispatchers.IO) {
        val keyPendingMap = classifyPortableKeys(localValues, baseline, pendingKeys)

        val shelfRows = queryShelfBooks()
        val cachedBooks = queryCachedBooks()
        val localSourceBooks = queryLocalSourceBooks()
        val localRefCount = queryLocalReferenceFileCount()

        val syncedCategories = summarizePortableCategories(
            keyPendingMap = keyPendingMap,
            syncing = syncing,
            vaultState = vault.state.value,
            vaultPending = vault.hasPendingLocalChanges(),
            providerCount = vault.configuredProviderCount(),
            routeCount = vault.configuredRouteCount(),
            shelfBookRows = shelfRows
        )

        val sfAccount = sfSession.account.value
        val localOnlyCategories = summarizeLocalOnlyCategories(
            cachedBooks = cachedBooks,
            localSourceBooks = localSourceBooks,
            localReferenceFileCount = localRefCount,
            sfAccountName = sfAccount?.name,
            sfHasSession = sfSession.hasSession || sfAccount != null
        )

        CloudSyncInventory(
            totalSyncedRecords = syncedCategories.sumOf { it.syncedCount },
            totalPendingRecords = syncedCategories.sumOf { it.pendingCount },
            totalLocalOnlyRecords = localOnlyCategories.sumOf { it.totalCount },
            syncedCategories = syncedCategories,
            localOnlyCategories = localOnlyCategories
        )
    }

    private fun queryShelfBooks(): List<LocalBookInventoryRow> = db.query(
        """
        SELECT b.id, COALESCE(i.syncId, b.id), b.title, b.sourceType, b.inBookshelf
        FROM books b
        LEFT JOIN cloud_book_identity i ON i.localId = b.id
        ORDER BY b.inBookshelf DESC, b.lastReadAt DESC, b.createdAt DESC
        """.trimIndent()
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(
                    LocalBookInventoryRow(
                        id = cursor.getString(0),
                        syncId = cursor.getString(1),
                        title = cursor.getString(2),
                        sourceType = cursor.getString(3),
                        inBookshelf = cursor.getInt(4) != 0
                    )
                )
            }
        }
    }

    private fun queryCachedBooks(): List<CachedBookInventoryRow> = db.query(
        """
        SELECT b.title, COUNT(c.id)
        FROM chapters c
        JOIN books b ON c.bookId = b.id
        WHERE c.remoteId IS NOT NULL AND (c.downloaded = 1 OR length(c.content) > 0)
        GROUP BY b.id
        ORDER BY b.lastReadAt DESC, COUNT(c.id) DESC
        """.trimIndent()
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(CachedBookInventoryRow(cursor.getString(0), cursor.getInt(1)))
            }
        }
    }

    private fun queryLocalSourceBooks(): List<LocalSourceBookRow> = db.query(
        """
        SELECT b.title, b.sourceType,
               (SELECT COUNT(*) FROM chapters c WHERE c.bookId = b.id AND c.originType = 'ORIGINAL')
        FROM books b
        WHERE b.sourceType LIKE 'LOCAL_%'
        ORDER BY b.createdAt DESC
        """.trimIndent()
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(LocalSourceBookRow(cursor.getString(0), cursor.getString(1), cursor.getInt(2)))
            }
        }
    }

    private fun queryLocalReferenceFileCount(): Int = db.query(
        "SELECT COUNT(*) FROM creation_references WHERE sourceType <> 'MANUAL_NOTE'"
    ).use { cursor ->
        if (cursor.moveToFirst()) cursor.getInt(0) else 0
    }
}
