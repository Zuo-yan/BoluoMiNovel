package com.novelai.assistant.data.cloud

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

internal const val CLOUD_ORIGIN = "https://novel-sync.zuoyan.shop"
internal const val CLOUD_HOST = "novel-sync.zuoyan.shop"
internal val cloudJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

@Serializable
internal data class CloudIdentityProfile(
    val provider: String,
    val name: String,
    val avatar: Boolean = false
)

@Serializable
internal data class CloudProfile(
    val name: String,
    val provider: String,
    val avatar: Boolean,
    val linked: List<String>,
    val profiles: List<CloudIdentityProfile> = emptyList()
)

internal fun cloudProviderDisplayName(provider: String): String = when (provider) {
    "google" -> "Google"
    "microsoft" -> "Microsoft"
    else -> "云同步"
}

@Serializable
internal data class CloudRecord(
    val key: String,
    val revision: Long,
    val stamp: Long,
    val value: JsonObject?
)

@Serializable
internal data class CloudChange(
    val op: String,
    val key: String,
    val base: Long,
    val stamp: Long,
    val value: JsonObject?
)

@Serializable
internal data class CloudPage(val next: Long, val head: Long, val changes: List<CloudRecord>)

@Serializable
internal data class CloudPush(val changes: List<CloudChange>, val preview: Long? = null)

internal class CloudResponseException(val status: Int) : Exception(
    when (status) {
        401 -> "登录凭证已过期，请重新使用 Google 或 Microsoft 登录"
        403 -> "这个账号尚未获得授权，或登录链接已失效"
        409 -> "云端数据已更新，正在自动重试"
        428 -> "请先使用指定的 Google 账号登录，再在账号页绑定 Microsoft"
        507 -> "云端存储空间已满"
        else -> "云服务暂时无法完成请求（HTTP $status）"
    }
)
