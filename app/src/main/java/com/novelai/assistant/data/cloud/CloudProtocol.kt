package com.novelai.assistant.data.cloud

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

internal const val CLOUD_ORIGIN = "https://novel-sync.zuoyan.shop"
internal const val CLOUD_HOST = "novel-sync.zuoyan.shop"
internal const val LEGACY_CLOUD_ACCOUNT = "legacy"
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
    val profiles: List<CloudIdentityProfile> = emptyList(),
    val accountId: String = LEGACY_CLOUD_ACCOUNT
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

@Serializable
internal data class CloudFeedbackRequest(
    val category: String,
    val content: String,
    val contact: String = "",
    val appVersion: String = "",
    val androidVersion: String = "",
    val deviceModel: String = "",
    val extraContext: String = "",
    @SerialName("client_id")
    val clientId: String = ""
)

@Serializable
internal data class CloudFeedbackResponse(
    val id: String,
    val delivered: Boolean = false
)

internal class CloudResponseException(
    val status: Int,
    val code: String? = null
) : Exception(mapCloudErrorMessage(status, code))
