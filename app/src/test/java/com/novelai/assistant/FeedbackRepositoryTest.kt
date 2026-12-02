package com.novelai.assistant

import com.novelai.assistant.data.cloud.CloudApi
import com.novelai.assistant.data.cloud.DefaultFeedbackRepository
import com.novelai.assistant.data.cloud.FeedbackCategory
import com.novelai.assistant.data.cloud.FeedbackDeviceInfo
import com.novelai.assistant.data.cloud.FeedbackSubmitResult
import com.novelai.assistant.data.cloud.cloudJson
import com.novelai.assistant.data.cloud.feedbackCodePointCount
import com.novelai.assistant.data.cloud.sanitizeFeedbackContent
import com.novelai.assistant.data.cloud.sanitizeFeedbackSingleLine
import com.novelai.assistant.ui.settings.FeedbackUiState
import com.novelai.assistant.ui.settings.editFeedbackDraft
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class FeedbackRepositoryTest {

    @Test
    fun submitValidationRejectsInvalidLengthsWithoutNetworkCall() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val repo = DefaultFeedbackRepository.forTesting(CloudApi.forTesting(server.url("").toString()))
            val device = FeedbackDeviceInfo("1.4.0", "Android 15", "TestDevice")

            val tooShort = repo.submit(
                category = FeedbackCategory.BUG,
                rawContent = "  abc  ",
                rawContact = "",
                includeDeviceInfo = true,
                deviceInfo = device
            )
            assertTrue(tooShort is FeedbackSubmitResult.Failure)
            assertFalse((tooShort as FeedbackSubmitResult.Failure).isRateLimited)

            val tooLong = repo.submit(
                category = FeedbackCategory.SUGGESTION,
                rawContent = "字".repeat(3001),
                rawContact = "",
                includeDeviceInfo = true,
                deviceInfo = device
            )
            assertTrue(tooLong is FeedbackSubmitResult.Failure)

            val contactTooLong = repo.submit(
                category = FeedbackCategory.CONTACT,
                rawContent = "这是一条有效长度的反馈内容",
                rawContact = "x".repeat(121),
                includeDeviceInfo = false,
                deviceInfo = device
            )
            assertTrue(contactTooLong is FeedbackSubmitResult.Failure)
            assertEquals(0, server.requestCount)
        } finally {
            server.close()
        }
    }

    @Test
    fun submitAnonymousOmitsBearerAndDeviceInfoWhenDisabled() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "application/json")
                    .body("""{"id":"fb-101","delivered":true}""")
                    .build()
            )
            val repo = DefaultFeedbackRepository.forTesting(
                api = CloudApi.forTesting(server.url("").toString()),
                tokenProvider = { null }
            )

            val result = repo.submit(
                category = FeedbackCategory.SUGGESTION,
                rawContent = "  希望能支持更流畅的翻页动画效果  ",
                rawContact = "QQ: 10001\r\nBcc: blocked",
                includeDeviceInfo = false,
                deviceInfo = FeedbackDeviceInfo("1.4.0", "Android 15", "TestPhone")
            )

            assertEquals(FeedbackSubmitResult.Success("fb-101", delivered = true), result)
            val req = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("POST", req.method)
            assertEquals("/v1/feedback", req.url.encodedPath)
            assertEquals("1", req.headers["X-Boluomi-Account-Scope"])
            assertNull(req.headers["Authorization"])

            val body = cloudJson.parseToJsonElement(req.body!!.utf8()).jsonObject
            assertEquals("suggestion", body["category"]!!.jsonPrimitive.content)
            assertEquals("希望能支持更流畅的翻页动画效果", body["content"]!!.jsonPrimitive.content)
            assertEquals("QQ: 10001 Bcc: blocked", body["contact"]!!.jsonPrimitive.content)
            assertEquals("", body["appVersion"]!!.jsonPrimitive.content)
            assertEquals("", body["androidVersion"]!!.jsonPrimitive.content)
            assertEquals("", body["deviceModel"]!!.jsonPrimitive.content)
        } finally {
            server.close()
        }
    }

    @Test
    fun submitLoggedInSendsBearerTokenAndDeviceMetadataAndHandlesPendingDelivery() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "application/json")
                    .body("""{"id":"fb-202","delivered":false}""")
                    .build()
            )
            val repo = DefaultFeedbackRepository.forTesting(
                api = CloudApi.forTesting(server.url("").toString()),
                tokenProvider = { "test-session-token" }
            )

            val result = repo.submit(
                category = FeedbackCategory.BUG,
                rawContent = "在目录弹窗点击章节时偶现闪烁",
                rawContact = "",
                includeDeviceInfo = true,
                deviceInfo = FeedbackDeviceInfo("1.4.0", "Android 15", "HONOR AMG-AN00")
            )

            assertEquals(FeedbackSubmitResult.Success("fb-202", delivered = false), result)
            val req = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("Bearer test-session-token", req.headers["Authorization"])
            assertEquals("1", req.headers["X-Boluomi-Account-Scope"])

            val body = cloudJson.parseToJsonElement(req.body!!.utf8()).jsonObject
            assertEquals("bug", body["category"]!!.jsonPrimitive.content)
            assertEquals("1.4.0", body["appVersion"]!!.jsonPrimitive.content)
            assertEquals("Android 15", body["androidVersion"]!!.jsonPrimitive.content)
            assertEquals("HONOR AMG-AN00", body["deviceModel"]!!.jsonPrimitive.content)
        } finally {
            server.close()
        }
    }

    @Test
    fun submitMapsRateLimit429AndBadRequestErrors() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse.Builder()
                    .code(429)
                    .addHeader("Content-Type", "application/json")
                    .body("""{"error":"rate_limited"}""")
                    .build()
            )
            server.enqueue(
                MockResponse.Builder()
                    .code(400)
                    .addHeader("Content-Type", "application/json")
                    .body("""{"error":"invalid_content"}""")
                    .build()
            )
            val repo = DefaultFeedbackRepository.forTesting(CloudApi.forTesting(server.url("").toString()))
            val device = FeedbackDeviceInfo("1.4.0", "Android 15", "Pixel")

            val rateLimited = repo.submit(FeedbackCategory.CONTACT, "请问后续支持更多字体吗？", "", false, device)
            assertTrue(rateLimited is FeedbackSubmitResult.Failure)
            assertTrue((rateLimited as FeedbackSubmitResult.Failure).isRateLimited)
            assertTrue(rateLimited.message.contains("频繁"))

            val invalidContent = repo.submit(FeedbackCategory.BUG, "正常长度的问题反馈内容", "", false, device)
            assertTrue(invalidContent is FeedbackSubmitResult.Failure)
            assertFalse((invalidContent as FeedbackSubmitResult.Failure).isRateLimited)
            assertTrue(invalidContent.message.contains("5 至 3000"))
        } finally {
            server.close()
        }
    }

    @Test
    fun submitHandles5xxInvalidJsonAndNetworkDisconnectSafely() = runBlocking {
        val server = MockWebServer()
        server.start()
        val device = FeedbackDeviceInfo("1.4.0", "Android 15", "Pixel")
        try {
            server.enqueue(
                MockResponse.Builder()
                    .code(500)
                    .addHeader("Content-Type", "application/json")
                    .body("""{"error":"server_error"}""")
                    .build()
            )
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "application/json")
                    .body("not-valid-json")
                    .build()
            )
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "application/json")
                    .body("""{"delivered":true}""")
                    .build()
            )

            val repo = DefaultFeedbackRepository.forTesting(CloudApi.forTesting(server.url("").toString()))

            val serverErr = repo.submit(FeedbackCategory.BUG, "触发了服务端 500 错误", "", false, device)
            assertTrue(serverErr is FeedbackSubmitResult.Failure)
            assertEquals("云服务暂时无法完成请求（HTTP 500）", (serverErr as FeedbackSubmitResult.Failure).message)

            val badJson = repo.submit(FeedbackCategory.SUGGESTION, "测试 200 非法 JSON 响应", "", false, device)
            assertEquals(FeedbackSubmitResult.Failure("云端响应格式异常，请稍后重试"), badJson)

            val missingField = repo.submit(FeedbackCategory.CONTACT, "测试缺少 id 字段的响应", "", false, device)
            assertEquals(FeedbackSubmitResult.Failure("云端响应格式异常，请稍后重试"), missingField)

            server.close()
            val offline = repo.submit(FeedbackCategory.BUG, "测试断网状态提示文案", "", false, device)
            assertEquals(FeedbackSubmitResult.Failure("无法连接到云端服务，请检查网络后重试"), offline)
        } finally {
            runCatching { server.close() }
        }
    }

    @Test
    fun sanitizationMatchesFrontendCountingAndRejectsControlCharBypass() = runBlocking {
        val raw = "ab\u0000\u0007\u001Fcd"
        val sanitized = sanitizeFeedbackContent(raw)
        assertEquals("abcd", sanitized)
        assertEquals(4, feedbackCodePointCount(sanitized))

        val singleLine = sanitizeFeedbackSingleLine("  qq:\r\n12345  ", 120)
        assertEquals("qq: 12345", singleLine)

        val server = MockWebServer()
        server.start()
        try {
            val repo = DefaultFeedbackRepository.forTesting(CloudApi.forTesting(server.url("").toString()))
            val rejected = repo.submit(
                category = FeedbackCategory.BUG,
                rawContent = raw,
                rawContact = "ok",
                includeDeviceInfo = false,
                deviceInfo = FeedbackDeviceInfo("1.4.0", "Android 15", "Pixel")
            )
            assertTrue(rejected is FeedbackSubmitResult.Failure)
            assertEquals(0, server.requestCount)
        } finally {
            server.close()
        }
    }

    @Test
    fun submitPassesAndSanitizesIdempotencyClientIdAcrossRetries() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse.Builder()
                    .code(503)
                    .addHeader("Content-Type", "application/json")
                    .body("""{"error":"try_later"}""")
                    .build()
            )
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "application/json")
                    .body("""{"id":"fb-idemp-1","delivered":true}""")
                    .build()
            )
            val repo = DefaultFeedbackRepository.forTesting(CloudApi.forTesting(server.url("").toString()))
            val device = FeedbackDeviceInfo("1.4.0", "Android 15", "Pixel")
            val rawClientId = "draft_id-1234567890-abcd!@#$"

            val first = repo.submit(
                category = FeedbackCategory.BUG,
                rawContent = "测试幂等键重试提交是否保持一致",
                rawContact = "",
                includeDeviceInfo = false,
                deviceInfo = device,
                rawClientId = rawClientId
            )
            assertTrue(first is FeedbackSubmitResult.Failure)

            val second = repo.submit(
                category = FeedbackCategory.BUG,
                rawContent = "测试幂等键重试提交是否保持一致",
                rawContact = "",
                includeDeviceInfo = false,
                deviceInfo = device,
                rawClientId = rawClientId
            )
            assertEquals(FeedbackSubmitResult.Success("fb-idemp-1", delivered = true), second)

            val req1 = cloudJson.parseToJsonElement(server.takeRequest(5, TimeUnit.SECONDS)!!.body!!.utf8()).jsonObject
            val req2 = cloudJson.parseToJsonElement(server.takeRequest(5, TimeUnit.SECONDS)!!.body!!.utf8()).jsonObject
            assertEquals("draft_id-1234567890-abcd", req1["client_id"]!!.jsonPrimitive.content)
            assertEquals("draft_id-1234567890-abcd", req2["client_id"]!!.jsonPrimitive.content)
        } finally {
            server.close()
        }
    }

    @Test
    fun feedbackDraftRetainsClientIdOnNoopAndRefreshesOnEdit() {
        val initial = FeedbackUiState(
            category = FeedbackCategory.BUG,
            content = "初始反馈内容",
            contact = "qq:1001",
            includeDeviceInfo = true,
            clientId = "cid-initial",
            errorMessage = "请求失败"
        )

        // 未修改任何字段（直接重试）保持原 clientId
        val unchanged = initial.editFeedbackDraft(
            category = FeedbackCategory.BUG,
            content = "初始反馈内容",
            contact = "qq:1001\n",
            includeDeviceInfo = true
        )
        assertEquals("cid-initial", unchanged.clientId)

        // 修改正文 / 分类 / 联系方式 / 设备开关均刷新 clientId 并清空旧错误提示
        val afterContentEdit = initial.editFeedbackDraft(content = "修改后的反馈内容")
        assertNotEquals("cid-initial", afterContentEdit.clientId)
        assertNull(afterContentEdit.errorMessage)

        val afterCategoryEdit = afterContentEdit.editFeedbackDraft(category = FeedbackCategory.SUGGESTION)
        assertNotEquals(afterContentEdit.clientId, afterCategoryEdit.clientId)

        val afterContactEdit = afterCategoryEdit.editFeedbackDraft(contact = "qq:2002")
        assertNotEquals(afterCategoryEdit.clientId, afterContactEdit.clientId)

        val afterToggleEdit = afterContactEdit.editFeedbackDraft(includeDeviceInfo = false)
        assertNotEquals(afterContactEdit.clientId, afterToggleEdit.clientId)
    }
}
