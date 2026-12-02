package com.novelai.assistant.data.cloud

import com.novelai.assistant.data.db.NovelDatabase

import com.novelai.assistant.data.repository.AiConfigRepository
import com.novelai.assistant.data.repository.ApiProviderConfig
import com.novelai.assistant.data.repository.ModelRoute
import com.novelai.assistant.data.repository.TaskScene
import com.novelai.assistant.data.security.SecureStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
internal data class EncryptedCloudPart(val nonce: String, val ciphertext: String)

@Serializable
internal data class CloudVaultEnvelope(
    val version: Int = 2,
    val generation: String,
    val salt: String? = null,
    val wrappedKey: EncryptedCloudPart? = null,
    val encrypted: EncryptedCloudPart
)

internal enum class CloudVaultSyncState {
    SIGNED_OUT,
    SYNCED,
    PENDING,
    LEGACY_PASSPHRASE_REQUIRED,
    SERVER_UPGRADE_REQUIRED,
    ERROR
}

internal object CloudVaultCrypto {
    private val random = SecureRandom()
    private fun randomBytes(size: Int) = ByteArray(size).also(random::nextBytes)
    fun encode(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    fun decode(value: String): ByteArray = Base64.getUrlDecoder().decode(value)
    fun digest(raw: ByteArray): String = encode(MessageDigest.getInstance("SHA-256").digest(raw))
    fun recoveryCode(): String = encode(randomBytes(24)).chunked(4).joinToString(" ")

    fun create(passphrase: String, payload: ByteArray): Pair<CloudVaultEnvelope, ByteArray> {
        val salt = randomBytes(16)
        val key = randomBytes(32)
        val generation = UUID.randomUUID().toString()
        val derived = derive(passphrase, salt)
        try {
            return CloudVaultEnvelope(
                version = 1,
                generation = generation,
                salt = encode(salt),
                wrappedKey = seal(derived, key, "boluomi-vault/1/key/$generation"),
                encrypted = seal(key, payload, "boluomi-vault/1/document/$generation")
            ) to key
        } finally {
            derived.fill(0)
        }
    }

    fun unwrap(envelope: CloudVaultEnvelope, passphrase: String): ByteArray {
        require(envelope.version == 1) { "密钥库格式需要新版菠萝蜜小说" }
        val salt = requireNotNull(envelope.salt) { "密钥库缺少盐值" }
        val wrappedKey = requireNotNull(envelope.wrappedKey) { "密钥库缺少封装密钥" }
        val derived = derive(passphrase, decode(salt))
        return try {
            open(derived, wrappedKey, "boluomi-vault/1/key/${envelope.generation}").also { require(it.size == 32) }
        } catch (_: AEADBadTagException) {
            error("恢复口令不正确")
        } finally {
            derived.fill(0)
        }
    }

    fun decrypt(envelope: CloudVaultEnvelope, key: ByteArray): ByteArray {
        require(envelope.version == 1)
        return open(key, envelope.encrypted, "boluomi-vault/1/document/${envelope.generation}")
    }

    fun update(envelope: CloudVaultEnvelope, key: ByteArray, payload: ByteArray): CloudVaultEnvelope {
        require(envelope.version == 1)
        return envelope.copy(encrypted = seal(key, payload, "boluomi-vault/1/document/${envelope.generation}"))
    }

    fun createAuto(key: ByteArray, payload: ByteArray): CloudVaultEnvelope {
        require(key.size == 32)
        val generation = UUID.randomUUID().toString()
        return CloudVaultEnvelope(
            version = 2,
            generation = generation,
            encrypted = seal(key, payload, "boluomi-vault/2/document/$generation")
        )
    }

    fun decryptAuto(envelope: CloudVaultEnvelope, key: ByteArray): ByteArray {
        require(envelope.version == 2)
        return open(key, envelope.encrypted, "boluomi-vault/2/document/${envelope.generation}")
    }

    fun updateAuto(envelope: CloudVaultEnvelope, key: ByteArray, payload: ByteArray): CloudVaultEnvelope {
        require(envelope.version == 2)
        return envelope.copy(
            salt = null,
            wrappedKey = null,
            encrypted = seal(key, payload, "boluomi-vault/2/document/${envelope.generation}")
        )
    }

    private fun derive(passphrase: String, salt: ByteArray): ByteArray {
        require(salt.size == 16 && passphrase.length in 20..512) { "请输入完整恢复口令" }
        val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withSalt(salt).withMemoryAsKB(64 * 1024).withIterations(3).withParallelism(1).build()
        val input = passphrase.trim().toByteArray(Charsets.UTF_8)
        return try {
            ByteArray(32).also { key ->
                Argon2BytesGenerator().apply { init(params) }.generateBytes(input, key)
            }
        } finally {
            input.fill(0)
        }
    }

    private fun seal(key: ByteArray, value: ByteArray, aad: String): EncryptedCloudPart {
        val nonce = randomBytes(12)
        return EncryptedCloudPart(encode(nonce), encode(cipher(Cipher.ENCRYPT_MODE, key, nonce, aad).doFinal(value)))
    }

    private fun open(key: ByteArray, value: EncryptedCloudPart, aad: String): ByteArray =
        cipher(Cipher.DECRYPT_MODE, key, decode(value.nonce), aad).doFinal(decode(value.ciphertext))

    private fun cipher(mode: Int, key: ByteArray, nonce: ByteArray, aad: String): Cipher {
        require(key.size == 32 && nonce.size == 12)
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(aad.toByteArray())
        }
    }
}

@Serializable
internal data class VaultContents(
    val providers: List<ApiProviderConfig>,
    val routes: Map<String, ModelRoute>
)

internal fun mergeVaultContents(local: VaultContents, remote: VaultContents): VaultContents {
    val mergedProviders = linkedMapOf<String, ApiProviderConfig>()
    remote.providers.forEach { mergedProviders[it.id] = it }
    local.providers.forEach { mergedProviders[it.id] = it }

    val mergedRoutes = linkedMapOf<String, ModelRoute>()
    (remote.routes.keys + local.routes.keys).forEach { scene ->
        val localRoute = local.routes[scene]
        val remoteRoute = remote.routes[scene]
        mergedRoutes[scene] = when {
            localRoute != null && !localRoute.providerId.isNullOrBlank() -> localRoute
            remoteRoute != null && !remoteRoute.providerId.isNullOrBlank() -> remoteRoute
            else -> localRoute ?: remoteRoute ?: ModelRoute()
        }
    }
    return VaultContents(
        providers = mergedProviders.values.sortedBy { it.id },
        routes = mergedRoutes
    )
}

@Serializable
private data class VaultDevice(
    val generation: String,
    val revision: Long,
    val digest: String,
    val key: String = ""
)

@Singleton
internal class CloudVault @Inject constructor(
    private val account: CloudAccount,
    private val api: CloudApi,
    private val config: AiConfigRepository,
    private val secure: SecureStorage,
    private val database: NovelDatabase
) {
    private val lock = Mutex()
    private val _state = MutableStateFlow(
        if (account.token == null) CloudVaultSyncState.SIGNED_OUT else CloudVaultSyncState.PENDING
    )
    val state = _state.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError = _lastError.asStateFlow()

    fun refreshLocalStatus() {
        if (account.token == null) {
            _state.value = CloudVaultSyncState.SIGNED_OUT
            return
        }
        val currentState = _state.value
        if (currentState == CloudVaultSyncState.LEGACY_PASSPHRASE_REQUIRED ||
            currentState == CloudVaultSyncState.SERVER_UPGRADE_REQUIRED
        ) {
            return
        }
        val local = readLocalState()
        _state.value = if (local != null && local.digest == CloudVaultCrypto.digest(snapshotBytes())) {
            CloudVaultSyncState.SYNCED
        } else {
            CloudVaultSyncState.PENDING
        }
    }

    fun hasPendingLocalChanges(): Boolean {
        if (account.token == null) return false
        val local = readLocalState() ?: return hasConfiguredData(snapshotContents())
        return CloudVaultCrypto.digest(snapshotBytes()) != local.digest
    }

    fun configuredProviderCount(): Int = config.providers.value.size

    fun configuredRouteCount(): Int = TaskScene.entries.count { !config.route(it).providerId.isNullOrBlank() }

    suspend fun synchronize() = withContext(Dispatchers.Default) {
        lock.withLock {
            val token = account.token
            if (token == null) {
                _state.value = CloudVaultSyncState.SIGNED_OUT
                return@withLock
            }
            if (isTransferReviewPending()) return@withLock
            _lastError.value = null
            val autoKey = try {
                resolveAutoKey(token)
            } catch (error: CloudResponseException) {
                if (error.status == 404) {
                    _state.value = CloudVaultSyncState.SERVER_UPGRADE_REQUIRED
                    _lastError.value = "云同步服务端尚未升级，暂不支持免口令同步 API Key"
                    return@withLock
                }
                _state.value = CloudVaultSyncState.ERROR
                _lastError.value = error.message
                throw error
            }
            try {
                val remote = api.vault(token)
                val envelope = remote.value?.let(::envelope)
                val localContents = snapshotContents()
                val currentBytes = encodeContents(localContents)

                when {
                    envelope == null -> {
                        if (hasConfiguredData(localContents)) {
                            val created = CloudVaultCrypto.createAuto(autoKey, currentBytes)
                            publish(token, remote.revision, created)
                            val latest = api.vault(token)
                            remember(created.generation, latest.revision, currentBytes)
                        } else {
                            remember("empty", remote.revision, currentBytes)
                        }
                        _state.value = CloudVaultSyncState.SYNCED
                    }
                    envelope.version == 1 -> {
                        val legacyState = readLocalState()
                        val legacyKey = legacyState?.takeIf { it.generation == envelope.generation && it.key.isNotBlank() }
                            ?.let { runCatching { CloudVaultCrypto.decode(it.key) }.getOrNull() }
                        if (legacyKey != null) {
                            try {
                                val remoteBytes = CloudVaultCrypto.decrypt(envelope, legacyKey)
                                val remoteContents = decodeContents(remoteBytes)
                                val merged = mergeVaultContents(localContents, remoteContents)
                                restore(merged)
                                val mergedBytes = encodeContents(snapshotContents())
                                val upgraded = CloudVaultCrypto.createAuto(autoKey, mergedBytes)
                                publish(token, remote.revision, upgraded)
                                val latest = api.vault(token)
                                remember(upgraded.generation, latest.revision, mergedBytes)
                                _state.value = CloudVaultSyncState.SYNCED
                            } finally {
                                legacyKey.fill(0)
                            }
                        } else {
                            _state.value = CloudVaultSyncState.LEGACY_PASSPHRASE_REQUIRED
                        }
                    }
                    envelope.version == 2 -> {
                        val local = readLocalState()
                        val currentDigest = CloudVaultCrypto.digest(currentBytes)
                        val sameGeneration = local != null && local.generation == envelope.generation

                        if (!sameGeneration) {
                            val remoteContents = decodeContents(CloudVaultCrypto.decryptAuto(envelope, autoKey))
                            if (hasConfiguredData(localContents)) {
                                val merged = mergeVaultContents(localContents, remoteContents)
                                restore(merged)
                                val mergedBytes = encodeContents(snapshotContents())
                                if (CloudVaultCrypto.digest(mergedBytes) != CloudVaultCrypto.digest(encodeContents(remoteContents))) {
                                    val updated = CloudVaultCrypto.updateAuto(envelope, autoKey, mergedBytes)
                                    publish(token, remote.revision, updated)
                                    val latest = api.vault(token)
                                    remember(envelope.generation, latest.revision, mergedBytes)
                                } else {
                                    remember(envelope.generation, remote.revision, mergedBytes)
                                }
                            } else {
                                restore(remoteContents)
                                remember(envelope.generation, remote.revision, encodeContents(snapshotContents()))
                            }
                            _state.value = CloudVaultSyncState.SYNCED
                            return@withLock
                        }

                        val localChanged = currentDigest != local.digest
                        val remoteChanged = remote.revision != local.revision
                        when {
                            localChanged && remoteChanged -> {
                                val remoteContents = decodeContents(CloudVaultCrypto.decryptAuto(envelope, autoKey))
                                val merged = mergeVaultContents(localContents, remoteContents)
                                restore(merged)
                                val mergedBytes = encodeContents(snapshotContents())
                                val updated = CloudVaultCrypto.updateAuto(envelope, autoKey, mergedBytes)
                                publish(token, remote.revision, updated)
                                val latest = api.vault(token)
                                remember(envelope.generation, latest.revision, mergedBytes)
                            }
                            localChanged -> {
                                val updated = CloudVaultCrypto.updateAuto(envelope, autoKey, currentBytes)
                                publish(token, remote.revision, updated)
                                val latest = api.vault(token)
                                remember(envelope.generation, latest.revision, currentBytes)
                            }
                            remoteChanged -> {
                                val remoteContents = decodeContents(CloudVaultCrypto.decryptAuto(envelope, autoKey))
                                restore(remoteContents)
                                remember(envelope.generation, remote.revision, encodeContents(snapshotContents()))
                            }
                        }
                        _state.value = CloudVaultSyncState.SYNCED
                    }
                    else -> {
                        _state.value = CloudVaultSyncState.ERROR
                        _lastError.value = "密钥库版本需要更新版菠萝蜜小说"
                    }
                }
            } finally {
                autoKey.fill(0)
            }
        }
    }

    suspend fun migrateLegacyVault(passphrase: String): String = withContext(Dispatchers.Default) {
        lock.withLock {
            val token = account.token ?: error("请先使用 Google 或 Microsoft 登录")
            check(!isTransferReviewPending()) { "请先确认同步模型配置和 API Key" }
            val autoKey = resolveAutoKey(token)
            try {
                val remote = api.vault(token)
                val envelope = remote.value?.let(::envelope)
                if (envelope == null || envelope.version == 2) {
                    return@withLock "当前已处于免口令自动同步状态"
                }
                val legacyKey = CloudVaultCrypto.unwrap(envelope, passphrase)
                val remoteContents = try {
                    decodeContents(CloudVaultCrypto.decrypt(envelope, legacyKey))
                } finally {
                    legacyKey.fill(0)
                }
                val merged = mergeVaultContents(snapshotContents(), remoteContents)
                restore(merged)
                val mergedBytes = encodeContents(snapshotContents())
                val upgraded = CloudVaultCrypto.createAuto(autoKey, mergedBytes)
                publish(token, remote.revision, upgraded)
                val latest = api.vault(token)
                remember(upgraded.generation, latest.revision, mergedBytes)
                _state.value = CloudVaultSyncState.SYNCED
                _lastError.value = null
                "已迁移历史密钥并开启免口令自动同步"
            } finally {
                autoKey.fill(0)
            }
        }
    }

    suspend fun resetAndRebuildAuto(): String = withContext(Dispatchers.Default) {
        lock.withLock {
            val token = account.token ?: error("请先使用 Google 或 Microsoft 登录")
            check(!isTransferReviewPending()) { "请先确认同步模型配置和 API Key" }
            val autoKey = resolveAutoKey(token)
            try {
                val remote = api.vault(token)
                val currentBytes = snapshotBytes()
                val created = CloudVaultCrypto.createAuto(autoKey, currentBytes)
                publish(token, remote.revision, created)
                val latest = api.vault(token)
                remember(created.generation, latest.revision, currentBytes)
                _state.value = CloudVaultSyncState.SYNCED
                _lastError.value = null
                "已使用本机配置重新启用免口令自动同步"
            } finally {
                autoKey.fill(0)
            }
        }
    }

    suspend fun forgetDeviceKey() = withContext(Dispatchers.IO) {
        lock.withLock {
            secure.putEncrypted(LOCAL, "")
            secure.putEncrypted(VAULT_KEY, "")
            _lastError.value = null
            _state.value = if (account.token == null) CloudVaultSyncState.SIGNED_OUT else CloudVaultSyncState.PENDING
        }
    }

    private suspend fun isTransferReviewPending(): Boolean =
        database.cloudDao().value(CLOUD_ACCOUNT_SWITCH_REVIEW) == 1L ||
            database.cloudDao().value(CLOUD_VAULT_TRANSFER_REVIEW) == 1L

    private suspend fun resolveAutoKey(token: String): ByteArray {
        val cached = secure.getDecrypted(VAULT_KEY)?.takeIf { it.isNotBlank() }
        if (cached != null) {
            val bytes = runCatching { CloudVaultCrypto.decode(cached) }.getOrNull()
            if (bytes != null && bytes.size == 32) return bytes
        }
        val fetched = api.vaultKey(token)
        val decoded = CloudVaultCrypto.decode(fetched)
        require(decoded.size == 32) { "云端返回的密钥长度无效" }
        secure.putEncrypted(VAULT_KEY, fetched)
        return decoded
    }

    private suspend fun publish(token: String, base: Long, payload: CloudVaultEnvelope?) {
        val value = payload?.let { env ->
            if (env.version == 2) {
                buildJsonObject {
                    put("version", 2)
                    put("generation", env.generation)
                    put("encrypted", cloudJson.encodeToJsonElement(env.encrypted))
                }
            } else {
                cloudJson.encodeToJsonElement(CloudVaultEnvelope.serializer(), env).jsonObject
            }
        }
        api.push(token, listOf(CloudChange(UUID.randomUUID().toString(), "vault/root", base, System.currentTimeMillis(), value)))
    }

    private fun envelope(json: JsonObject) = cloudJson.decodeFromJsonElement(CloudVaultEnvelope.serializer(), json)

    private fun snapshotContents() = VaultContents(
        providers = config.providers.value.sortedBy { it.id },
        routes = TaskScene.entries.associate { it.name to config.route(it) }
    )

    private fun snapshotBytes() = encodeContents(snapshotContents())

    private fun encodeContents(contents: VaultContents) =
        cloudJson.encodeToString(VaultContents.serializer(), contents).toByteArray()

    private fun decodeContents(data: ByteArray) =
        cloudJson.decodeFromString(VaultContents.serializer(), data.decodeToString())

    private fun hasConfiguredData(contents: VaultContents): Boolean =
        contents.providers.isNotEmpty() || contents.routes.values.any { !it.providerId.isNullOrBlank() }

    private fun restore(contents: VaultContents) {
        config.restoreCloudProviders(contents.providers)
        TaskScene.entries.forEach { scene ->
            contents.routes[scene.name]?.let { config.saveRoute(scene, it) }
        }
    }

    private fun readLocalState(): VaultDevice? =
        secure.getDecrypted(LOCAL)?.takeIf { it.isNotBlank() }?.let {
            runCatching { cloudJson.decodeFromString<VaultDevice>(it) }.getOrNull()
        }

    private fun remember(generation: String, revision: Long, current: ByteArray) {
        val state = VaultDevice(generation, revision, CloudVaultCrypto.digest(current))
        secure.putEncrypted(LOCAL, cloudJson.encodeToString(VaultDevice.serializer(), state))
    }

    private companion object {
        const val LOCAL = "novel_cloud_vault_device"
        const val VAULT_KEY = "novel_cloud_vault_auto_key"
    }
}
