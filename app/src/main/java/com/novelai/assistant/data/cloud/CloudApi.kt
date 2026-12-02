package com.novelai.assistant.data.cloud

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
internal data class CloudAuthStart(val url: String, val attempt: String? = null)

@Serializable
internal data class CloudAuthResult(val status: String, val ticket: String? = null)

internal fun parseCloudErrorCode(rawBody: String?): String? {
    if (rawBody.isNullOrBlank()) return null
    return runCatching {
        val obj = cloudJson.parseToJsonElement(rawBody).jsonObject
        val primitive = obj["error"] as? JsonPrimitive
        primitive?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()
}

@Singleton
internal class CloudApi private constructor(
    private val baseUrl: String
) {
    @Inject constructor() : this(CLOUD_ORIGIN)

    internal companion object {
        fun forTesting(baseUrl: String): CloudApi = CloudApi(baseUrl.trimEnd('/'))
    }

    private val client = OkHttpClient.Builder()
        .callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun start(provider: String, challenge: String, linkToken: String?, expectedAccount: String?): CloudAuthStart {
        val body = buildJsonObject {
            put("provider", provider)
            put("challenge", challenge)
            put("link", linkToken != null)
        }
        return cloudJson.decodeFromString(
            request("/v1/auth/start", linkToken, body.toString(), expectedAccount = expectedAccount).decodeToString()
        )
    }

    suspend fun authorizationResult(attempt: String, verifier: String): CloudAuthResult {
        val body = buildJsonObject { put("attempt", attempt); put("verifier", verifier) }
        return cloudJson.decodeFromString(request("/v1/auth/result", null, body.toString()).decodeToString())
    }

    suspend fun exchange(ticket: String, verifier: String): String {
        val body = buildJsonObject { put("ticket", ticket); put("verifier", verifier) }
        return field(request("/v1/auth/exchange", null, body.toString()), "token")
    }

    suspend fun profile(token: String): CloudProfile =
        cloudJson.decodeFromString(request("/v1/me", token).decodeToString())

    suspend fun avatar(token: String, provider: String? = null): ByteArray {
        val path = if (provider.isNullOrBlank()) "/v1/avatar" else "/v1/avatar?provider=$provider"
        return request(path, token, maxBytes = 512 * 1024)
    }

    suspend fun logout(token: String) { request("/v1/auth/logout", token, "{}") }

    suspend fun unlink(token: String, provider: String): CloudProfile {
        val body = buildJsonObject { put("provider", provider) }
        return cloudJson.decodeFromString(
            request("/v1/auth/unlink", token, body.toString()).decodeToString()
        )
    }

    suspend fun submitFeedback(token: String?, payload: CloudFeedbackRequest): CloudFeedbackResponse {
        return cloudJson.decodeFromString(
            request("/v1/feedback", token, cloudJson.encodeToString(payload)).decodeToString()
        )
    }

    suspend fun changes(token: String, after: Long): CloudPage =
        cloudJson.decodeFromString(request("/v1/sync?after=$after", token).decodeToString())

    suspend fun vaultKey(token: String): String =
        field(request("/v1/vault/key", token), "key")

    suspend fun vault(token: String): CloudRecord =
        cloudJson.decodeFromString(request("/v1/vault", token).decodeToString())

    suspend fun push(token: String, changes: List<CloudChange>, preview: Long? = null) {
        request("/v1/sync", token, cloudJson.encodeToString(CloudPush(changes, preview)))
    }

    private fun field(response: ByteArray, key: String): String =
        cloudJson.parseToJsonElement(response.decodeToString()).jsonObject.getValue(key).jsonPrimitive.content

    private suspend fun request(
        path: String,
        token: String?,
        body: String? = null,
        maxBytes: Long = 3L * 1024 * 1024,
        expectedAccount: String? = null
    ): ByteArray = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url(baseUrl + path)
            .header("X-Boluomi-Account-Scope", "1")
        expectedAccount?.let { builder.header("X-Boluomi-Expected-Account", it) }
        token?.let { builder.header("Authorization", "Bearer $it") }
        body?.let { builder.post(it.toRequestBody("application/json".toMediaType())) }
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                val rawError = runCatching { response.peekBody(16L * 1024L).string() }.getOrNull()
                throw CloudResponseException(response.code, parseCloudErrorCode(rawError))
            }
            val source = response.body?.source() ?: return@withContext ByteArray(0)
            if (source.request(maxBytes + 1)) throw IOException("云端响应超过大小限制")
            source.readByteArray()
        }
    }
}
