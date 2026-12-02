package com.novelai.assistant.data.cloud

import android.content.Intent
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.novelai.assistant.data.db.NovelDatabase
import com.novelai.assistant.data.security.SecureStorage
import com.novelai.assistant.di.ApplicationScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

internal fun mapCloudErrorMessage(status: Int, code: String? = null): String = when (code) {
    "unsupported_tenant" -> "目前仅支持 Microsoft 个人账号，暂不支持学校或企业工作账号"
    "identity_already_linked" -> "该 Google / Microsoft 账号已关联了另一个云同步空间，无法重复绑定"
    "account_mismatch" -> "与本机当前关联的云账号不一致"
    "registration_closed" -> "当前云同步暂未开放新账号注册"
    "last_identity" -> "至少需保留一种登录方式，无法解绑最后一个身份"
    "client_update_required" -> "请更新菠萝蜜小说后再使用此云账号"
    "session_required" -> "登录凭证已过期，请重新使用 Google 或 Microsoft 登录"
    "oauth_failed" -> "第三方授权未完成，请重试"
    "rate_limited", "try_later" -> "请求过于频繁，请稍后再试"
    else -> when (status) {
        401 -> "登录凭证已过期，请重新使用 Google 或 Microsoft 登录"
        403 -> "授权未完成，或所选身份已属于其他云账号"
        409 -> "云端数据已更新，正在自动重试"
        410 -> "这次授权已过期，请重新登录"
        426 -> "请更新菠萝蜜小说后再使用此云账号"
        428 -> "这个登录方式尚未绑定，请先登录现有云账号"
        429 -> "请求过于频繁，请稍后再试"
        507 -> "云端存储空间已满"
        else -> "云服务暂时无法完成请求（HTTP $status）"
    }
}

@Serializable
private data class CloudSession(
    val token: String,
    val profile: CloudProfile,
    val cachedProfiles: Map<String, CloudIdentityProfile> = emptyMap()
)

@Serializable
private data class PendingCloudLogin(val attempt: String?, val verifier: String, val exchangedToken: String? = null)

internal data class ResolvedCloudProfile(
    val loginProvider: String,
    val displayProvider: String,
    val displayName: String,
    val hasAvatar: Boolean,
    val linked: List<String>,
    val availableProfiles: Map<String, CloudIdentityProfile>
)

internal interface CloudCredentialStore {
    fun getDecrypted(key: String): String?
    fun putEncrypted(key: String, plainText: String)
    fun containsEncrypted(key: String): Boolean
}

internal interface CloudProfilePreferenceStore {
    val preferredProvider: Flow<String?>
    suspend fun currentPreferredProvider(): String?
    suspend fun setPreferredProvider(provider: String?)
}

internal interface CloudSyncHistoryChecker {
    suspend fun hasSyncHistory(): Boolean
}

private class SecureCloudCredentialStore(private val secure: SecureStorage) : CloudCredentialStore {
    override fun getDecrypted(key: String): String? = secure.getDecrypted(key)
    override fun putEncrypted(key: String, plainText: String) = secure.putEncrypted(key, plainText)
    override fun containsEncrypted(key: String): Boolean = secure.containsEncrypted(key)
}

private class DataStoreCloudProfilePreferenceStore(
    private val store: DataStore<Preferences>
) : CloudProfilePreferenceStore {
    private val key = stringPreferencesKey("cloud_profile_provider")
    override val preferredProvider: Flow<String?> = store.data.map { it[key] }
    override suspend fun currentPreferredProvider(): String? = store.data.first()[key]
    override suspend fun setPreferredProvider(provider: String?) {
        store.edit { prefs ->
            if (provider == null) prefs.remove(key) else prefs[key] = provider
        }
    }
}

private class DatabaseCloudSyncHistoryChecker(
    private val database: NovelDatabase
) : CloudSyncHistoryChecker {
    override suspend fun hasSyncHistory(): Boolean =
        database.cloudDao().hasSyncHistory(listOf(CLOUD_ACCOUNT_SWITCH_REVIEW, CLOUD_VAULT_TRANSFER_REVIEW))
}

internal fun resolveCloudProfile(
    profile: CloudProfile?,
    cachedProfiles: Map<String, CloudIdentityProfile>,
    preferredProvider: String?
): ResolvedCloudProfile? {
    if (profile == null) return null
    val activeLinked = (profile.linked + profile.provider).distinct()
    val merged = linkedMapOf<String, CloudIdentityProfile>()
    cachedProfiles.filterKeys { it in activeLinked }.forEach { (k, v) -> merged[k] = v }
    profile.profiles.filter { it.provider in activeLinked }.forEach { merged[it.provider] = it }
    merged[profile.provider] = CloudIdentityProfile(profile.provider, profile.name, profile.avatar)

    val linked = (activeLinked + merged.keys).distinct()
    val preferred = preferredProvider?.takeIf { it.isNotBlank() && it in linked }
    val displayProvider = preferred ?: profile.provider
    val selected = merged[displayProvider]
    val fallbackName = if (displayProvider == "microsoft") "Microsoft 用户" else "Google 用户"
    val displayName = selected?.name?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackName
    return ResolvedCloudProfile(
        loginProvider = profile.provider,
        displayProvider = displayProvider,
        displayName = displayName,
        hasAvatar = selected?.avatar ?: false,
        linked = linked,
        availableProfiles = merged
    )
}

@Singleton
internal class CloudAccount internal constructor(
    private val secure: CloudCredentialStore,
    private val profilePrefs: CloudProfilePreferenceStore,
    private val historyChecker: CloudSyncHistoryChecker,
    private val api: CloudApi,
    private val scope: CoroutineScope
) {
    @Inject
    constructor(
        secure: SecureStorage,
        api: CloudApi,
        store: DataStore<Preferences>,
        database: NovelDatabase,
        @ApplicationScope scope: CoroutineScope
    ) : this(
        secure = SecureCloudCredentialStore(secure),
        profilePrefs = DataStoreCloudProfilePreferenceStore(store),
        historyChecker = DatabaseCloudSyncHistoryChecker(database),
        api = api,
        scope = scope
    )

    private val lock = Mutex()
    @Volatile private var session = secure.getDecrypted(SESSION)?.let {
        runCatching { cloudJson.decodeFromString<CloudSession>(it) }.getOrNull()
    }
    private val _sessionState = MutableStateFlow(session)
    private val _state = MutableStateFlow(session?.profile)
    val profile = _state.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()
    private var pending = secure.getDecrypted(ATTEMPT)?.let { raw ->
        if (validToken(raw)) PendingCloudLogin(null, raw)
        else runCatching { cloudJson.decodeFromString<PendingCloudLogin>(raw) }.getOrNull()
    }
    private val _hasPendingLogin = MutableStateFlow(pending?.attempt != null || pending?.exchangedToken != null)
    val hasPendingLogin = _hasPendingLogin.asStateFlow()
    private val _hasBoundLocalAccount = MutableStateFlow(
        session != null || secure.containsEncrypted(LOCAL_ACCOUNT)
    )
    val hasBoundLocalAccount = _hasBoundLocalAccount.asStateFlow()
    val token: String? get() = session?.token

    fun clearError() {
        _error.value = null
    }

    private val preferredProfileProvider = profilePrefs.preferredProvider
    val activeProfile: StateFlow<ResolvedCloudProfile?> = combine(
        _sessionState,
        preferredProfileProvider
    ) { currentSession, preferred ->
        resolveCloudProfile(
            profile = currentSession?.profile,
            cachedProfiles = currentSession?.cachedProfiles.orEmpty(),
            preferredProvider = preferred
        )
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = resolveCloudProfile(
            profile = session?.profile,
            cachedProfiles = session?.cachedProfiles.orEmpty(),
            preferredProvider = null
        )
    )

    suspend fun authorize(provider: String, link: Boolean): Intent = lock.withLock {
        _error.value = null
        val linkToken = if (link) token ?: error("请先使用 Google 或 Microsoft 登录") else null
        if (link) {
            val currentProvider = session?.profile?.provider
            val existingPreference = profilePrefs.currentPreferredProvider()
            if (existingPreference.isNullOrBlank() && !currentProvider.isNullOrBlank()) {
                profilePrefs.setPreferredProvider(currentProvider)
            }
        }
        val verifier = base64(ByteArray(32).also(SecureRandom()::nextBytes))
        val proof = base64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val start = api.start(provider, proof, linkToken, localAccountId())
        val url = Uri.parse(start.url)
        val host = when (provider) {
            "google" -> "accounts.google.com"
            "microsoft" -> "login.microsoftonline.com"
            else -> error("登录方式无效")
        }
        require(url.scheme == "https" && url.host == host)
        storePending(PendingCloudLogin(start.attempt?.takeIf(::validToken), verifier))
        Intent(Intent.ACTION_VIEW, url)
    }

    suspend fun selectProfileProvider(provider: String) {
        require(provider == "google" || provider == "microsoft") { "个人资料来源无效" }
        val linked = activeProfile.value?.linked.orEmpty()
        require(provider in linked) { "该登录方式尚未绑定" }
        profilePrefs.setPreferredProvider(provider)
    }

    suspend fun unlinkProvider(provider: String, onSessionInvalidated: suspend () -> Unit = {}): CloudProfile = lock.withLock {
        _error.value = null
        require(provider == "google" || provider == "microsoft") { "登录方式无效" }
        val current = session ?: error("请先使用 Google 或 Microsoft 登录")
        // A confirmed unlink may commit remotely even if the screen leaves before the response.
        // Keep the request and its local cleanup together until the request completes.
        withContext(NonCancellable) {
            val fresh = try {
                api.unlink(current.token, provider)
            } catch (error: CloudResponseException) {
                _error.value = mapCloudErrorMessage(error.status, error.code)
                throw error
            }
            val activeLinked = (fresh.linked + fresh.profiles.map { it.provider } + fresh.provider).distinct()
            if (current.profile.provider == provider) {
                clearSessionOnlyLocked()
                onSessionInvalidated()
            } else {
                val filteredCache = current.cachedProfiles.filterKeys { it != provider && it in activeLinked }
                saveSession(current.token, fresh, filteredCache)
            }
            try {
                val currentPreferred = profilePrefs.currentPreferredProvider()
                if (currentPreferred == provider || (currentPreferred != null && currentPreferred !in activeLinked)) {
                    val fallbackProvider = activeLinked.firstOrNull { it != provider } ?: fresh.provider
                    profilePrefs.setPreferredProvider(fallbackProvider)
                }
            } catch (_: Exception) {
                // Display preference is best-effort once the authoritative binding changed.
            }
            fresh
        }
    }

    suspend fun refreshLocalAccountBinding(): Boolean = lock.withLock {
        refreshLocalAccountBindingLocked()
    }

    suspend fun clearLocalAccountBinding(resetSyncState: suspend () -> Unit) = lock.withLock {
        val current = token
        // 1. 先立即使内存与磁盘上的 session 和 pending 登录失效，阻断在途同步与回调写回
        clearSessionOnlyLocked()
        storePending(null)
        _error.value = null
        // 2. 在 NonCancellable 中彻底清理 4 张同步表与 Vault 密钥；若清理失败则保留 LOCAL_ACCOUNT 防止旧密钥被新账号复用
        // 3. 清理完毕后紧贴着清除 LOCAL_ACCOUNT 与内存绑定标志并清空偏好，确保状态更新原子一致
        withContext(NonCancellable) {
            resetSyncState()
            secure.putEncrypted(LOCAL_ACCOUNT, "")
            _hasBoundLocalAccount.value = false
            clearPreferredProviderSafely()
            refreshLocalAccountBindingLocked()
        }
        if (current != null) {
            revoke(current)
        }
    }

    suspend fun refreshProfile(onSessionInvalidated: suspend () -> Unit = {}) = lock.withLock {
        val current = session ?: return@withLock
        val fresh = try {
            api.profile(current.token)
        } catch (error: CancellationException) {
            throw error
        } catch (error: CloudResponseException) {
            if (error.status == 401) {
                withContext(NonCancellable) {
                    clearSessionOnlyLocked()
                    _error.value = mapCloudErrorMessage(error.status, error.code)
                    onSessionInvalidated()
                }
            }
            return@withLock
        } catch (_: Exception) {
            return@withLock
        }
        if (fresh.accountId == current.profile.accountId) {
            saveSession(current.token, fresh, current.cachedProfiles)
            val activeLinked = (fresh.linked + fresh.profiles.map { it.provider } + fresh.provider).distinct()
            val preferred = try {
                profilePrefs.currentPreferredProvider()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (preferred != null && preferred !in activeLinked) {
                try {
                    profilePrefs.setPreferredProvider(fresh.provider)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
        } else {
            _error.value = ACCOUNT_MISMATCH
        }
    }

    suspend fun handleCallback(uri: Uri): Boolean = lock.withLock {
        if (uri.scheme != "https" || uri.host != CLOUD_HOST || uri.path != "/app/auth") return@withLock false
        val ticket = uri.getQueryParameter("ticket")?.takeIf(::validToken) ?: return@withLock false
        val local = pending ?: return@withLock false
        try {
            finishLogin(local, ticket)
            true
        } catch (error: CancellationException) {
            throw error
        } catch (error: CloudResponseException) {
            _error.value = mapCloudErrorMessage(error.status, error.code)
            false
        } catch (error: Exception) {
            _error.value = if (_hasPendingLogin.value) "回跳未完成，请在 App 内检查登录结果"
            else error.message ?: "登录未完成，请重试"
            false
        }
    }

    suspend fun resumePendingLogin(showWaiting: Boolean = false): Boolean = lock.withLock {
        val local = pending ?: return@withLock false
        if (local.attempt == null && local.exchangedToken == null) return@withLock false
        try {
            val ticket = if (local.exchangedToken == null) {
                val result = api.authorizationResult(requireNotNull(local.attempt), local.verifier)
                when (result.status) {
                    "pending" -> {
                        if (showWaiting) _error.value = "仍在等待授权。请在浏览器完成授权后再回来。"
                        return@withLock false
                    }
                    "ready" -> requireNotNull(result.ticket?.takeIf(::validToken))
                    else -> error("云端返回的授权状态无效")
                }
            } else null
            finishLogin(local, ticket)
            true
        } catch (error: CancellationException) {
            throw error
        } catch (error: CloudResponseException) {
            if (error.status == 410 || error.status == 403 || error.status == 401) {
                storePending(null)
            }
            _error.value = mapCloudErrorMessage(error.status, error.code)
            false
        } catch (_: Exception) {
            _error.value = "暂时无法核对登录结果，请稍后再试"
            false
        }
    }

    private suspend fun finishLogin(local: PendingCloudLogin, ticket: String?) {
        val newToken = local.exchangedToken ?: api.exchange(requireNotNull(ticket), local.verifier).also {
            check(validToken(it))
            storePending(local.copy(exchangedToken = it))
        }
        val previous = token
        val fresh = api.profile(newToken)
        val boundAccount = localAccountId()
        if (boundAccount != null && boundAccount != fresh.accountId) {
            storePending(null)
            if (previous != newToken) revoke(newToken)
            error(ACCOUNT_MISMATCH)
        }
        check(fresh.accountId == LEGACY_CLOUD_ACCOUNT || validToken(fresh.accountId)) { "云账号标识无效" }
        // Persist ownership before publishing the token to background sync. Logout retains local data and ownership.
        secure.putEncrypted(LOCAL_ACCOUNT, fresh.accountId)
        _hasBoundLocalAccount.value = true
        saveSession(newToken, fresh, session?.cachedProfiles.orEmpty())
        storePending(null)
        _error.value = null
        if (previous != null && previous != newToken) {
            revoke(previous)
        }
    }

    private suspend fun refreshLocalAccountBindingLocked(): Boolean {
        val bound = try {
            localAccountId() != null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            session != null || secure.containsEncrypted(LOCAL_ACCOUNT)
        }
        _hasBoundLocalAccount.value = bound
        return bound
    }

    private suspend fun localAccountId(): String? {
        secure.getDecrypted(LOCAL_ACCOUNT)?.let { return it }
        check(!secure.containsEncrypted(LOCAL_ACCOUNT)) { "无法读取本机云账号归属" }
        session?.profile?.let { return it.accountId }
        return if (historyChecker.hasSyncHistory()) LEGACY_CLOUD_ACCOUNT else null
    }

    private fun clearSessionOnlyLocked() {
        secure.putEncrypted(SESSION, "")
        session = null
        _sessionState.value = null
        _state.value = null
    }

    private suspend fun clearPreferredProviderSafely() {
        try {
            profilePrefs.setPreferredProvider(null)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private fun saveSession(
        authToken: String,
        freshProfile: CloudProfile,
        existingCache: Map<String, CloudIdentityProfile>
    ) {
        val activeLinked = (freshProfile.linked + freshProfile.provider).distinct()
        val merged = linkedMapOf<String, CloudIdentityProfile>()
        existingCache.filterKeys { it in activeLinked }.forEach { (k, v) -> merged[k] = v }
        freshProfile.profiles.filter { it.provider in activeLinked }.forEach { merged[it.provider] = it }
        merged[freshProfile.provider] = CloudIdentityProfile(
            provider = freshProfile.provider,
            name = freshProfile.name,
            avatar = freshProfile.avatar
        )
        val credential = CloudSession(authToken, freshProfile, merged)
        secure.putEncrypted(SESSION, cloudJson.encodeToString(CloudSession.serializer(), credential))
        session = credential
        _sessionState.value = credential
        _state.value = freshProfile
    }

    private fun storePending(value: PendingCloudLogin?) {
        secure.putEncrypted(ATTEMPT, value?.let { cloudJson.encodeToString(PendingCloudLogin.serializer(), it) }.orEmpty())
        pending = value
        _hasPendingLogin.value = value?.attempt != null || value?.exchangedToken != null
    }

    suspend fun logout() = lock.withLock {
        val current = token
        clearSessionOnlyLocked()
        storePending(null)
        _error.value = null
        clearPreferredProviderSafely()
        refreshLocalAccountBindingLocked()
        if (current != null) {
            revoke(current)
        }
    }

    private suspend fun revoke(token: String) {
        try { api.logout(token) } catch (error: CancellationException) { throw error } catch (_: Exception) { }
    }

    private fun validToken(value: String) = value.length == 43 && value.all {
        it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_'
    }

    private fun base64(data: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(data)

    internal companion object {
        const val SESSION = "novel_cloud_session"
        const val ATTEMPT = "novel_cloud_login_proof"
        const val LOCAL_ACCOUNT = "novel_cloud_local_account"
        const val ACCOUNT_MISMATCH = "与本机当前关联的云账号不一致"

        fun forTesting(
            credentials: CloudCredentialStore,
            profilePrefs: CloudProfilePreferenceStore,
            historyChecker: CloudSyncHistoryChecker,
            api: CloudApi,
            scope: CoroutineScope
        ): CloudAccount = CloudAccount(
            secure = credentials,
            profilePrefs = profilePrefs,
            historyChecker = historyChecker,
            api = api,
            scope = scope
        )
    }
}
