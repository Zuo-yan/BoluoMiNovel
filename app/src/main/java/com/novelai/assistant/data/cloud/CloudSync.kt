package com.novelai.assistant.data.cloud

import androidx.room.withTransaction
import com.novelai.assistant.data.db.NovelDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

internal val CLOUD_ACCOUNT_SWITCH_RESET_TABLES = listOf(
    "cloud_queue",
    "cloud_replica",
    "cloud_state",
    "cloud_book_identity"
)

internal const val CLOUD_ACCOUNT_SWITCH_REVIEW = "account_switch_review"
internal const val CLOUD_VAULT_TRANSFER_REVIEW = "vault_transfer_review"

internal fun resetCloudSyncTables(execSql: (String) -> Unit) {
    CLOUD_ACCOUNT_SWITCH_RESET_TABLES.forEach { table ->
        execSql("DELETE FROM $table")
    }
}

internal data class CloudPreview(val accountId: String, val revision: Long, val local: Int, val cloud: Int, val overlapping: Int)
internal data class CloudSyncStatus(
    val enabled: Boolean = false,
    val lastSync: Long = 0,
    val conflicts: Int = 0,
    val error: String? = null,
    val syncing: Boolean = false,
    val pausedByUser: Boolean = false,
    val accountSwitchReview: Boolean = false,
    val vaultTransferReview: Boolean = false
)

@Singleton
internal class CloudSync @Inject constructor(
    private val account: CloudAccount,
    private val api: CloudApi,
    private val database: NovelDatabase,
    private val projection: CloudProjection,
    private val preferences: CloudLocalPreferences,
    private val vault: CloudVault,
    private val inventoryBuilder: CloudSyncInventoryBuilder
) {
    private val dao get() = database.cloudDao()
    private val mutex = Mutex()
    private val _status = MutableStateFlow(CloudSyncStatus())
    val status = _status.asStateFlow()
    private val _inventory = MutableStateFlow(CloudSyncInventory())
    val inventory = _inventory.asStateFlow()

    fun reportFailure(message: String) {
        _status.value = _status.value.copy(error = message, syncing = false)
    }

    suspend fun loadStatus() = withContext(Dispatchers.IO) {
        val hasToken = account.token != null
        val storedEnabled = dao.value(ENABLED)
        val accountSwitchReview = dao.value(CLOUD_ACCOUNT_SWITCH_REVIEW) == 1L
        val enabled = hasToken && !accountSwitchReview && storedEnabled != 0L
        _status.value = _status.value.copy(
            enabled = enabled,
            lastSync = dao.value(LAST_SYNC) ?: 0,
            conflicts = dao.replica().count(::isConflict),
            pausedByUser = hasToken && storedEnabled == 0L,
            accountSwitchReview = accountSwitchReview,
            vaultTransferReview = dao.value(CLOUD_VAULT_TRANSFER_REVIEW) == 1L
        )
        vault.refreshLocalStatus()
    }

    suspend fun ensureAutoEnabled() = loadStatus()

    suspend fun refreshInventory() = withContext(Dispatchers.IO) {
        val baseline = dao.replica().associateBy { it.key }
        val pendingKeys = dao.queued().mapTo(HashSet()) { it.key }
        val local = database.withTransaction { capture(baseline) }.mapValues { it.value.value }
        vault.refreshLocalStatus()
        _inventory.value = inventoryBuilder.build(
            localValues = local,
            baseline = baseline,
            pendingKeys = pendingKeys,
            syncing = _status.value.syncing
        )
    }

    suspend fun preview(): CloudPreview = withContext(Dispatchers.IO) {
        mutex.withLock {
            val token = requireToken()
            val accountId = requireNotNull(account.profile.value).accountId
            val local = database.withTransaction { capture(dao.replica().associateBy { it.key }) }
            var revision = -1L
            var count = 0
            var overlap = 0
            scan(token, 0) { page ->
                if (revision < 0) revision = page.head
                if (revision != page.head) throw CloudResponseException(409)
                page.changes.forEach {
                    if (it.value != null && portable(it.key)) {
                        count++
                        if (it.key in local) overlap++
                    }
                }
            }
            CloudPreview(accountId, revision.coerceAtLeast(0), local.size, count, overlap)
        }
    }

    suspend fun enable(preview: CloudPreview) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val token = requireToken()
            check(account.profile.value?.accountId == preview.accountId) { "云账号已变更，请重新预览" }
            api.push(token, emptyList(), preview.revision)
            database.withTransaction {
                dao.set(CloudStateRow(ENABLED, 1))
                dao.removeState(CLOUD_ACCOUNT_SWITCH_REVIEW)
            }
            try {
                sync(token)
            } finally {
                loadStatus()
                refreshInventory()
            }
        }
    }

    suspend fun resume() = withContext(Dispatchers.IO) {
        mutex.withLock {
            check(dao.value(CLOUD_ACCOUNT_SWITCH_REVIEW) != 1L) { "请先预览本机数据与云端数据" }
            dao.set(CloudStateRow(ENABLED, 1))
            loadStatus()
        }
    }

    suspend fun allowVaultTransfer() = withContext(Dispatchers.IO) {
        mutex.withLock {
            requireToken()
            check(dao.value(CLOUD_ACCOUNT_SWITCH_REVIEW) != 1L) { "请先确认换号后的同步内容" }
            check(dao.value(ENABLED) == 1L) { "请先开启自动同步" }
            dao.removeState(CLOUD_VAULT_TRANSFER_REVIEW)
            loadStatus()
        }
    }

    suspend fun pause() = withContext(Dispatchers.IO) {
        mutex.withLock {
            dao.set(CloudStateRow(ENABLED, 0))
            loadStatus()
            refreshInventory()
        }
    }

    suspend fun resetAutoStateOnLogout() = withContext(Dispatchers.IO) {
        mutex.withLock {
            // 仅重置内存态，不覆盖用户主动暂停标志（ENABLED=0L），以免剩余身份重登后无法自动恢复同步
            _status.value = CloudSyncStatus()
            _inventory.value = CloudSyncInventory()
        }
    }

    /**
     * 安全切换云账号时重置本机同步状态：
     * 清空待推送队列（cloud_queue）、远端副本/冲突表（cloud_replica）、游标与开关（cloud_state）
     * 及书籍同步映射（cloud_book_identity），完整保留本机书籍、本地/AI 章节、创作工坊、设置与 API Key。
     */
    suspend fun resetForAccountSwitch() = withContext(Dispatchers.IO) {
        mutex.withLock {
            database.withTransaction {
                val db = database.openHelper.writableDatabase
                resetCloudSyncTables(db::execSQL)
                dao.set(CloudStateRow(CLOUD_ACCOUNT_SWITCH_REVIEW, 1L))
                dao.set(CloudStateRow(CLOUD_VAULT_TRANSFER_REVIEW, 1L))
            }
            _status.value = CloudSyncStatus(accountSwitchReview = true, vaultTransferReview = true)
            _inventory.value = CloudSyncInventory()
        }
    }

    suspend fun run() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val token = account.token ?: return@withLock
            if (dao.value(CLOUD_ACCOUNT_SWITCH_REVIEW) == 1L) return@withLock
            val stored = dao.value(ENABLED)
            if (stored == null) {
                dao.set(CloudStateRow(ENABLED, 1))
            } else if (stored != 1L) {
                return@withLock
            }
            _status.value = _status.value.copy(syncing = true, error = null)
            try {
                sync(token)
                _status.value = _status.value.copy(error = null)
            } finally {
                _status.value = _status.value.copy(syncing = false)
                loadStatus()
                refreshInventory()
            }
        }
    }

    suspend fun conflictCopies() = withContext(Dispatchers.IO) {
        dao.replica().filter(::isConflict).mapNotNull { it.cloudValue?.let(::decode) }
    }

    suspend fun dismissAllConflicts() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val token = requireToken()
            val conflicts = dao.replica().filter(::isConflict)
            if (conflicts.isEmpty()) return@withLock
            val deletions = conflicts.map { row ->
                CloudChange(
                    op = UUID.randomUUID().toString(),
                    key = row.key,
                    base = row.revision,
                    stamp = System.currentTimeMillis(),
                    value = null
                )
            }
            deletions.chunked(64).forEach { batch -> api.push(token, batch) }
            sync(token)
            loadStatus()
            refreshInventory()
        }
    }

    private suspend fun sync(token: String) {
        val baseline = dao.replica().associateBy { it.key }
        val state = database.withTransaction {
            val local = capture(baseline)
            val pending = dao.queued().associateBy { it.key }
            for (key in local.keys + baseline.keys) {
                if (key in pending || !portable(key)) continue
                val current = local[key]
                val previous = baseline[key]
                if (current?.value == previous?.localValue?.let(::decode)) continue
                dao.enqueue(newChange(key, previous?.revision ?: 0, current))
            }
            local to dao.queued()
        }

        val acknowledged = state.second.associateBy { it.key }
        var batch = mutableListOf<CloudChange>()
        var bytes = 0
        for (item in state.second) {
            val payloadBytes = item.value?.toByteArray(Charsets.UTF_8)?.size ?: 0
            require(payloadBytes <= 1024 * 1024) { "有一条同步记录超过 1 MiB，请缩短该草稿或拆分章节" }
            if (batch.size == 64 || bytes + payloadBytes > 2 * 1024 * 1024) {
                api.push(token, batch)
                batch = mutableListOf()
                bytes = 0
            }
            batch += CloudChange(item.operation, item.key, item.base, item.stamp, item.value?.let(::decode))
            bytes += payloadBytes
        }
        if (batch.isNotEmpty()) api.push(token, batch)

        val received = linkedMapOf<String, CloudRecord>()
        val cursor = dao.value(CURSOR) ?: 0
        val next = scan(token, cursor) { page -> page.changes.forEach { received[it.key] = it } }
        for (key in acknowledged.keys - received.keys) {
            val current = baseline[key] ?: continue
            received[key] = CloudRecord(key, current.revision, current.stamp, current.cloudValue?.let(::decode))
        }
        if (account.token != token) return

        database.withTransaction {
            val live = capture(baseline)
            val deferred = received.values.filter { item ->
                val frozen = state.first[item.key]?.value
                val submitted = acknowledged[item.key]
                item.value != null && (live[item.key]?.value != frozen ||
                    (submitted != null && submitted.value?.let(::decode) != frozen))
            }.mapTo(HashSet()) { it.key }
            val ready = received.values.filter { it.key !in deferred }
            val prefs = ready.filter { it.key.startsWith("prefs/") }.associate { it.key to it.value }
            projection.apply(ready)
            preferences.write(prefs)
            val updated = capture(baseline, ready)
            for (entry in received.values) {
                val remote = entry.value?.toString()
                val local = updated[entry.key]?.value?.toString()
                val needsReplay = entry.key in deferred && portable(entry.key)
                acknowledged[entry.key]?.let { dao.acknowledge(it.operation) }
                dao.saveReplica(CloudReplicaRow(entry.key, entry.revision, entry.stamp, remote, local))
                if (needsReplay) dao.enqueue(newChange(entry.key, entry.revision, live[entry.key]))
            }
            for ((key, item) in acknowledged) {
                if (key !in received) dao.acknowledge(item.operation)
            }
            dao.set(CloudStateRow(CURSOR, next))
            dao.set(CloudStateRow(LAST_SYNC, System.currentTimeMillis()))
        }
    }

    private suspend fun capture(
        baseline: Map<String, CloudReplicaRow>,
        applying: List<CloudRecord> = emptyList()
    ): Map<String, LocalCloudRecord> {
        val overridden = applying.mapTo(HashSet()) { it.key }
        val tombstones = baseline.values.filter { it.cloudValue == null && it.key !in overridden }
            .mapTo(HashSet()) { it.key }
        applying.filter { it.value == null }.forEach { tombstones.add(it.key) }
        return projection.capture(tombstones) + preferences.read().mapValues { LocalCloudRecord(it.value) }
    }

    private suspend fun scan(token: String, initial: Long, receive: (CloudPage) -> Unit): Long {
        var after = initial
        while (true) {
            val page = api.changes(token, after)
            check(page.next in after..page.head) { "云端同步游标无效" }
            receive(page)
            if (page.next == page.head) return page.next
            check(page.next > after) { "云端同步游标未移动" }
            after = page.next
        }
    }

    private fun newChange(key: String, base: Long, current: LocalCloudRecord?) = CloudQueueRow(
        key, UUID.randomUUID().toString(), base,
        current?.stamp?.takeIf { it > 0 } ?: System.currentTimeMillis(),
        current?.value?.toString()
    )

    private fun requireToken() = account.token ?: error("请先使用 Google 或 Microsoft 登录")
    private fun decode(raw: String) = cloudJson.decodeFromString<JsonObject>(raw)
    private fun portable(key: String) = !key.startsWith("vault/") && !key.startsWith("conflict/")
    private fun isConflict(row: CloudReplicaRow) = row.key.startsWith("conflict/") && row.cloudValue != null

    private companion object {
        const val ENABLED = "enabled"
        const val CURSOR = "cursor"
        const val LAST_SYNC = "last_sync"
    }
}
