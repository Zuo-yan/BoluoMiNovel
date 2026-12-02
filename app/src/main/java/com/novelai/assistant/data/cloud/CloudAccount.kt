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
import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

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

internal fun resolveCloudProfile(
    profile: CloudProfile?,
    cachedProfiles: Map<String, CloudIdentityProfile>,
    preferredProvider: String?
): ResolvedCloudProfile? {
    if (profile == null) return null
    val merged = linkedMapOf<String, CloudIdentityProfile>()
    merged.putAll(cachedProfiles)
    profile.profiles.forEach { merged[it.provider] = it }
    merged[profile.provider] = CloudIdentityProfile(profile.provider, profile.name, profile.avatar)

    val linked = (profile.linked + merged.keys + profile.provider).distinct()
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
internal class CloudAccount @Inject constructor(
    private val secure: SecureStorage,
    private val api: CloudApi,
    private val store: DataStore<Preferences>,
    private val database: NovelDatabase,
    @ApplicationScope private val scope: CoroutineScope
) {
    private val lock = Mutex()
    private val profileProviderKey = stringPreferencesKey("cloud_profile_provider")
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
    val token: String? get() = session?.token

    private val preferredProfileProvider = store.data.map { it[profileProviderKey] }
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
            val existingPreference = store.data.first()[profileProviderKey]
            if (existingPreference.isNullOrBlank() && !currentProvider.isNullOrBlank()) {
                store.edit { it[profileProviderKey] = currentProvider }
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
        store.edit { it[profileProviderKey] = provider }
    }

    suspend fun refreshProfile() = lock.withLock {
        val current = session ?: return@withLock
        val fresh = try {
            api.profile(current.token)
        } catch (error: CancellationException) {
            throw error
        } catch (error: CloudResponseException) {
            if (error.status == 401) _error.value = error.message
            return@withLock
        } catch (_: Exception) {
            return@withLock
        }
        if (fresh.accountId == current.profile.accountId) {
            saveSession(current.token, fresh, current.cachedProfiles)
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
                _error.value = if (error.status == 410) "这次授权已过期，请重新登录"
                else "授权未完成。请使用本机原有账号登录，并确认绑定的身份未被其他云账号使用。"
            } else {
                _error.value = error.message
            }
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
        saveSession(newToken, fresh, session?.cachedProfiles.orEmpty())
        storePending(null)
        _error.value = null
        if (previous != null && previous != newToken) {
            revoke(previous)
        }
    }

    private suspend fun localAccountId(): String? {
        secure.getDecrypted(LOCAL_ACCOUNT)?.let { return it }
        check(!secure.containsEncrypted(LOCAL_ACCOUNT)) { "无法读取本机云账号归属" }
        session?.profile?.let { return it.accountId }
        return if (database.cloudDao().hasSyncHistory()) LEGACY_CLOUD_ACCOUNT else null
    }

    private fun saveSession(
        authToken: String,
        freshProfile: CloudProfile,
        existingCache: Map<String, CloudIdentityProfile>
    ) {
        val merged = linkedMapOf<String, CloudIdentityProfile>()
        merged.putAll(existingCache)
        freshProfile.profiles.forEach { merged[it.provider] = it }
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
        secure.putEncrypted(SESSION, "")
        session = null
        _sessionState.value = null
        storePending(null)
        _state.value = null
        _error.value = null
        runCatching { store.edit { it.remove(profileProviderKey) } }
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

    private companion object {
        const val SESSION = "novel_cloud_session"
        const val ATTEMPT = "novel_cloud_login_proof"
        const val LOCAL_ACCOUNT = "novel_cloud_local_account"
        const val ACCOUNT_MISMATCH = "此安装已关联其他云账号。请使用原账号，或在另一个设备上登录。"
    }
}
