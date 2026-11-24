package com.novelai.assistant.data.cloud

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.novelai.assistant.di.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 全局云同步头像缓存库：
 * 按 provider ("google" / "microsoft") 分别拉取并磁盘缓存头像，
 * 供菠萝包顶栏头像、设置页卡片与个人资料切换器直接复用，避免每次进入页面闪烁。
 */
@Singleton
internal class CloudAvatarStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val account: CloudAccount,
    private val api: CloudApi,
    @ApplicationScope private val scope: CoroutineScope
) {
    private val cacheDir = File(context.filesDir, "cloud_avatars")
    private val _avatars = MutableStateFlow<Map<String, Bitmap>>(emptyMap())
    val avatars = _avatars.asStateFlow()

    init {
        scope.launch {
            account.activeProfile.collectLatest { active ->
                if (active == null) {
                    _avatars.value = emptyMap()
                    withContext(Dispatchers.IO) { cacheDir.deleteRecursively() }
                    return@collectLatest
                }
                val token = account.token ?: return@collectLatest

                // 先从本地磁盘缓存立即恢复，减少冷启动闪烁
                val cached = withContext(Dispatchers.IO) {
                    active.linked.mapNotNull { provider ->
                        val file = avatarFile(provider)
                        if (!file.exists()) return@mapNotNull null
                        decodeSampled(file.readBytes())?.let { provider to it }
                    }.toMap()
                }
                if (cached.isNotEmpty()) {
                    _avatars.value = cached
                }

                // 后台并行更新各已绑定提供商的头像
                val candidates = active.linked.filter { provider ->
                    active.availableProfiles[provider]?.avatar ?: (provider == active.loginProvider && active.hasAvatar)
                }
                for (provider in candidates) {
                    launch {
                        try {
                            val raw = api.avatar(token, provider)
                            val bitmap = withContext(Dispatchers.Default) { decodeSampled(raw) } ?: return@launch
                            withContext(Dispatchers.IO) {
                                if (!cacheDir.exists()) cacheDir.mkdirs()
                                avatarFile(provider).writeBytes(raw)
                            }
                            _avatars.value = _avatars.value + (provider to bitmap)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            // 单提供商拉取失败保留本地缓存或回退首字头像
                        }
                    }
                }
            }
        }
    }

    private fun avatarFile(provider: String): File = File(cacheDir, "$provider.img")

    private fun decodeSampled(raw: ByteArray): Bitmap? {
        if (raw.isEmpty()) return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, options)
        if (options.outWidth !in 1..4096 || options.outHeight !in 1..4096) return null
        options.inJustDecodeBounds = false
        options.inSampleSize = (maxOf(options.outWidth, options.outHeight) / 256).coerceAtLeast(1)
        return BitmapFactory.decodeByteArray(raw, 0, raw.size, options)
    }
}
