package com.novelai.assistant.ui.cloud

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.novelai.assistant.data.cloud.CloudAccount
import com.novelai.assistant.data.cloud.CloudAvatarStore
import com.novelai.assistant.data.cloud.CloudResponseException
import com.novelai.assistant.data.cloud.CloudSync
import com.novelai.assistant.data.cloud.CloudVault
import com.novelai.assistant.data.cloud.CloudWork
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import javax.inject.Inject

@HiltViewModel
internal class CloudViewModel @Inject constructor(
    private val account: CloudAccount,
    avatarStore: CloudAvatarStore,
    private val sync: CloudSync,
    private val vault: CloudVault,
    private val work: CloudWork
) : ViewModel() {
    val activeProfile = account.activeProfile
    val avatars = avatarStore.avatars
    val loginError = account.error
    val hasPendingLogin = account.hasPendingLogin
    val syncStatus = sync.status
    val inventory = sync.inventory
    val vaultState = vault.state
    val vaultError = vault.lastError

    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()
    private val _feedback = MutableStateFlow<String?>(null)
    val feedback = _feedback.asStateFlow()
    private val _conflicts = MutableStateFlow<List<JsonObject>>(emptyList())
    val conflicts = _conflicts.asStateFlow()

    init {
        viewModelScope.launch {
            account.activeProfile.collectLatest { current ->
                sync.loadStatus()
                if (current != null) {
                    sync.refreshInventory()
                }
            }
        }
    }

    fun onScreenResumed() {
        viewModelScope.launch {
            if (account.hasPendingLogin.value) {
                if (account.resumePendingLogin()) {
                    sync.ensureAutoEnabled()
                    work.schedule()
                    _feedback.value = "登录成功，已开始自动同步"
                }
            } else if (account.token != null) {
                account.refreshProfile()
                sync.loadStatus()
                sync.refreshInventory()
                if (sync.status.value.enabled) {
                    work.schedule()
                }
            }
        }
    }

    fun authorize(provider: String, link: Boolean, open: (Intent) -> Unit) = action {
        open(account.authorize(provider, link))
    }

    fun finishBrowserLogin() = action {
        if (account.resumePendingLogin(showWaiting = true)) {
            sync.ensureAutoEnabled()
            work.schedule()
            _feedback.value = "登录成功，已开始自动同步"
        }
    }

    fun selectProfileProvider(provider: String) = action {
        account.selectProfileProvider(provider)
        work.schedule()
    }

    fun setAutoSyncEnabled(enabled: Boolean) = action {
        if (enabled) {
            sync.resume()
            work.schedule()
            _feedback.value = "已开启自动同步"
        } else {
            sync.pause()
            work.cancel()
            _feedback.value = "已暂停自动同步"
        }
    }

    fun retrySyncOnError() = action {
        sync.run()
        if (sync.status.value.enabled) {
            vault.synchronize()
        }
        sync.refreshInventory()
    }

    fun migrateLegacyVault(passphrase: String) = action {
        _feedback.value = vault.migrateLegacyVault(passphrase)
        sync.refreshInventory()
    }

    fun resetVaultToAuto() = action {
        _feedback.value = vault.resetAndRebuildAuto()
        sync.refreshInventory()
    }

    fun showConflicts() = action {
        _conflicts.value = sync.conflictCopies()
    }

    fun closeConflicts() {
        _conflicts.value = emptyList()
    }

    fun dismissAllConflicts() = action {
        sync.dismissAllConflicts()
        _conflicts.value = emptyList()
        _feedback.value = "已标记冲突副本为已处理"
    }

    fun logout() = action {
        work.cancel()
        sync.resetAutoStateOnLogout()
        vault.forgetDeviceKey()
        account.logout()
        _feedback.value = "已退出登录"
    }

    fun clearFeedback() {
        _feedback.value = null
    }

    private fun action(block: suspend () -> Unit) {
        if (_busy.value) return
        _busy.value = true
        _feedback.value = null
        viewModelScope.launch {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (_: IOException) {
                _feedback.value = "暂时无法连接云服务，请稍后重试"
            } catch (error: CloudResponseException) {
                _feedback.value = error.message
            } catch (error: Exception) {
                _feedback.value = error.message ?: "操作未完成，请重试"
            } finally {
                _busy.value = false
            }
        }
    }
}
