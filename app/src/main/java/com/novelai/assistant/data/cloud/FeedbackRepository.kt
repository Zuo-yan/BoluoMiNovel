package com.novelai.assistant.data.cloud

import android.os.Build
import com.novelai.assistant.BuildConfig
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

enum class FeedbackCategory(val wireValue: String, val label: String) {
    BUG("bug", "Bug 反馈"),
    SUGGESTION("suggestion", "功能建议"),
    CONTACT("contact", "联系交流")
}

data class FeedbackDeviceInfo(
    val appVersion: String,
    val androidVersion: String,
    val deviceModel: String
)

sealed interface FeedbackSubmitResult {
    data class Success(val id: String, val delivered: Boolean) : FeedbackSubmitResult
    data class Failure(val message: String, val isRateLimited: Boolean = false) : FeedbackSubmitResult
}

interface FeedbackRepository {
    suspend fun submit(
        category: FeedbackCategory,
        rawContent: String,
        rawContact: String,
        includeDeviceInfo: Boolean,
        deviceInfo: FeedbackDeviceInfo = currentFeedbackDeviceInfo(),
        rawClientId: String = ""
    ): FeedbackSubmitResult
}

internal const val FEEDBACK_MIN_CONTENT_LENGTH = 5
internal const val FEEDBACK_MAX_CONTENT_LENGTH = 3000
internal const val FEEDBACK_MAX_CONTACT_LENGTH = 120

internal fun currentFeedbackDeviceInfo(): FeedbackDeviceInfo {
    val appVersion = BuildConfig.VERSION_NAME.orEmpty().trim()
    val release = Build.VERSION.RELEASE.orEmpty().trim()
    val androidVersion = if (release.isNotEmpty()) "Android $release" else ""
    val manufacturer = Build.MANUFACTURER.orEmpty().trim()
    val model = Build.MODEL.orEmpty().trim()
    val deviceModel = listOf(manufacturer, model)
        .filter { it.isNotEmpty() }
        .joinToString(" ")
        .trim()
    return FeedbackDeviceInfo(
        appVersion = appVersion,
        androidVersion = androidVersion,
        deviceModel = deviceModel
    )
}

internal fun sanitizeFeedbackSingleLine(value: String, maxCodePoints: Int): String {
    val cleaned = buildString(value.length) {
        for (ch in value) {
            if (ch == '\r' || ch == '\n' || ch == '\t' || ch.code < 0x20 || ch.code == 0x7F) {
                append(' ')
            } else {
                append(ch)
            }
        }
    }.trim().replace(Regex("\\s{2,}"), " ")
    return truncateByCodePoints(cleaned, maxCodePoints)
}

internal fun sanitizeFeedbackContent(value: String): String {
    val normalized = value.replace("\r\n", "\n").replace('\r', '\n')
    val cleaned = buildString(normalized.length) {
        for (ch in normalized) {
            if (ch == '\n' || ch == '\t' || (ch.code >= 0x20 && ch.code != 0x7F)) {
                append(ch)
            }
        }
    }
    return cleaned.trim()
}

internal fun sanitizeFeedbackClientId(value: String): String {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return ""
    val filtered = trimmed.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }
        .take(64)
    return if (filtered.length >= 16) filtered else ""
}

internal fun feedbackCodePointCount(value: String): Int =
    if (value.isEmpty()) 0 else value.codePointCount(0, value.length)

private fun truncateByCodePoints(value: String, maxCodePoints: Int): String {
    if (maxCodePoints <= 0 || value.isEmpty()) return ""
    if (value.codePointCount(0, value.length) <= maxCodePoints) return value
    val endIndex = value.offsetByCodePoints(0, maxCodePoints)
    return value.substring(0, endIndex)
}

internal sealed interface FeedbackValidationResult {
    data class Valid(val request: CloudFeedbackRequest) : FeedbackValidationResult
    data class Invalid(val message: String) : FeedbackValidationResult
}

internal fun buildValidatedFeedbackRequest(
    category: FeedbackCategory,
    rawContent: String,
    rawContact: String,
    includeDeviceInfo: Boolean,
    deviceInfo: FeedbackDeviceInfo,
    rawClientId: String = ""
): FeedbackValidationResult {
    val content = sanitizeFeedbackContent(rawContent)
    val contentCount = feedbackCodePointCount(content)
    if (contentCount < FEEDBACK_MIN_CONTENT_LENGTH) {
        return FeedbackValidationResult.Invalid("请至少输入 $FEEDBACK_MIN_CONTENT_LENGTH 个字的反馈内容")
    }
    if (contentCount > FEEDBACK_MAX_CONTENT_LENGTH) {
        return FeedbackValidationResult.Invalid("反馈内容不能超过 $FEEDBACK_MAX_CONTENT_LENGTH 字")
    }

    val contact = sanitizeFeedbackSingleLine(rawContact, maxCodePoints = Int.MAX_VALUE)
    if (feedbackCodePointCount(contact) > FEEDBACK_MAX_CONTACT_LENGTH) {
        return FeedbackValidationResult.Invalid("联系方式不能超过 $FEEDBACK_MAX_CONTACT_LENGTH 字")
    }

    val appVersion = if (includeDeviceInfo) sanitizeFeedbackSingleLine(deviceInfo.appVersion, 48) else ""
    val androidVersion = if (includeDeviceInfo) sanitizeFeedbackSingleLine(deviceInfo.androidVersion, 48) else ""
    val deviceModel = if (includeDeviceInfo) sanitizeFeedbackSingleLine(deviceInfo.deviceModel, 96) else ""
    val clientId = sanitizeFeedbackClientId(rawClientId)

    return FeedbackValidationResult.Valid(
        CloudFeedbackRequest(
            category = category.wireValue,
            content = content,
            contact = contact,
            appVersion = appVersion,
            androidVersion = androidVersion,
            deviceModel = deviceModel,
            clientId = clientId
        )
    )
}

internal fun mapFeedbackErrorMessage(error: CloudResponseException): Pair<String, Boolean> {
    if (error.status == 429 || error.code == "rate_limited") {
        return "提交过于频繁，请稍后再试" to true
    }
    val message = when (error.code) {
        "invalid_category" -> "请选择有效的反馈分类"
        "invalid_content" -> "反馈正文需在 $FEEDBACK_MIN_CONTENT_LENGTH 至 $FEEDBACK_MAX_CONTENT_LENGTH 字之间"
        "invalid_contact" -> "联系方式格式无效或超过 $FEEDBACK_MAX_CONTACT_LENGTH 字"
        "invalid_request", "invalid_payload" -> "反馈格式无效，请检查输入内容后重试"
        else -> mapCloudErrorMessage(error.status, error.code)
    }
    return message to false
}

@Singleton
internal class DefaultFeedbackRepository private constructor(
    private val api: CloudApi,
    private val tokenProvider: () -> String?
) : FeedbackRepository {

    @Inject
    constructor(
        api: CloudApi,
        account: CloudAccount
    ) : this(api = api, tokenProvider = { account.token })

    internal companion object {
        fun forTesting(
            api: CloudApi,
            tokenProvider: () -> String? = { null }
        ): FeedbackRepository = DefaultFeedbackRepository(api, tokenProvider)
    }

    override suspend fun submit(
        category: FeedbackCategory,
        rawContent: String,
        rawContact: String,
        includeDeviceInfo: Boolean,
        deviceInfo: FeedbackDeviceInfo,
        rawClientId: String
    ): FeedbackSubmitResult {
        val validated = when (
            val result = buildValidatedFeedbackRequest(
                category = category,
                rawContent = rawContent,
                rawContact = rawContact,
                includeDeviceInfo = includeDeviceInfo,
                deviceInfo = deviceInfo,
                rawClientId = rawClientId
            )
        ) {
            is FeedbackValidationResult.Valid -> result.request
            is FeedbackValidationResult.Invalid -> return FeedbackSubmitResult.Failure(result.message)
        }

        return try {
            val response = api.submitFeedback(tokenProvider(), validated)
            FeedbackSubmitResult.Success(
                id = response.id,
                delivered = response.delivered
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: CloudResponseException) {
            val (message, isRateLimited) = mapFeedbackErrorMessage(error)
            FeedbackSubmitResult.Failure(message = message, isRateLimited = isRateLimited)
        } catch (_: SerializationException) {
            FeedbackSubmitResult.Failure("云端响应格式异常，请稍后重试")
        } catch (_: IllegalArgumentException) {
            FeedbackSubmitResult.Failure("云端响应格式异常，请稍后重试")
        } catch (_: IOException) {
            FeedbackSubmitResult.Failure("无法连接到云端服务，请检查网络后重试")
        } catch (_: Exception) {
            FeedbackSubmitResult.Failure("提交反馈失败，请稍后重试")
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class FeedbackModule {
    @Binds
    @Singleton
    abstract fun bindFeedbackRepository(impl: DefaultFeedbackRepository): FeedbackRepository
}
