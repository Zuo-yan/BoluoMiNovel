package com.novelai.assistant

import com.novelai.assistant.data.db.CreationMessageEntity
import com.novelai.assistant.data.db.CreationMode
import com.novelai.assistant.data.db.CreationProjectEntity
import com.novelai.assistant.data.db.CreationReferenceEntity
import com.novelai.assistant.data.db.ReferenceRole
import com.novelai.assistant.data.db.ReferenceSourceType
import com.novelai.assistant.data.network.AiProtocol
import com.novelai.assistant.data.network.ChatMessage
import com.novelai.assistant.data.network.ProviderKind
import com.novelai.assistant.data.network.ThinkingEffort
import com.novelai.assistant.data.repository.ApiProviderConfig
import com.novelai.assistant.domain.CreationPromptBuilder
import com.novelai.assistant.domain.composeMultiSelectDirectionReply
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V130CreationAndThinkingTest {

    private fun provider(
        kind: ProviderKind,
        model: String = "test-model",
        effort: ThinkingEffort = ThinkingEffort.DEFAULT,
        budget: Int? = null,
        tempEnabled: Boolean = true
    ) = ApiProviderConfig(
        providerName = "Test",
        baseUrl = "https://example.test/v1",
        apiKey = "test-key",
        selectedModel = model,
        kind = kind,
        configVersion = 2,
        temperatureEnabled = tempEnabled,
        thinkingEffort = effort,
        thinkingBudgetTokens = budget
    )

    private val sampleMessages = listOf(
        ChatMessage("system", "系统规则"),
        ChatMessage("user", "请帮忙构思设定")
    )

    @Test
    fun thinkingEffortDefaultAddsNoExtraThinkingFieldsAcrossAllProtocols() {
        for (kind in ProviderKind.entries) {
            val body = AiProtocol.body(provider(kind, effort = ThinkingEffort.DEFAULT), sampleMessages, 2048, 0.7f)
            assertNull(body["reasoning_effort"])
            assertNull(body["reasoning"])
            assertNull(body["thinking"])
            assertNull(body["generationConfig"]?.jsonObject?.get("thinkingConfig"))
        }
    }

    @Test
    fun thinkingEffortMapsCleanlyForOpenAiAnthropicAndGemini() {
        val openAiChat = AiProtocol.body(
            provider(ProviderKind.OPENAI_COMPATIBLE, effort = ThinkingEffort.HIGH),
            sampleMessages,
            2048,
            0.7f
        )
        assertEquals("high", openAiChat["reasoning_effort"]!!.jsonPrimitive.content)

        val openAiRespOff = AiProtocol.body(
            provider(ProviderKind.OPENAI_RESPONSES, effort = ThinkingEffort.OFF),
            sampleMessages,
            2048,
            0.7f
        )
        assertEquals("none", openAiRespOff["reasoning"]!!.jsonObject["effort"]!!.jsonPrimitive.content)

        // Anthropic 开启 thinking 时必须满足 max_tokens > budget_tokens 且自动省略 temperature
        val anthropicMedium = AiProtocol.body(
            provider(ProviderKind.ANTHROPIC, effort = ThinkingEffort.MEDIUM, budget = 6144, tempEnabled = true),
            sampleMessages,
            2048,
            0.7f
        )
        assertEquals("enabled", anthropicMedium["thinking"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(6144, anthropicMedium["thinking"]!!.jsonObject["budget_tokens"]!!.jsonPrimitive.int)
        assertTrue(anthropicMedium["max_tokens"]!!.jsonPrimitive.int > 6144)
        assertNull(anthropicMedium["temperature"])

        val anthropicOff = AiProtocol.body(
            provider(ProviderKind.ANTHROPIC, effort = ThinkingEffort.OFF, tempEnabled = true),
            sampleMessages,
            2048,
            0.7f
        )
        assertEquals("disabled", anthropicOff["thinking"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertNotNull(anthropicOff["temperature"])

        // Gemini-3 用 thinkingLevel，Gemini-2.5 或自定义预算用 thinkingBudget
        val gemini3 = AiProtocol.body(
            provider(ProviderKind.GOOGLE_GEMINI, model = "gemini-3-pro", effort = ThinkingEffort.HIGH),
            sampleMessages,
            4096,
            0.7f
        )
        assertEquals(
            "HIGH",
            gemini3["generationConfig"]!!.jsonObject["thinkingConfig"]!!.jsonObject["thinkingLevel"]!!.jsonPrimitive.content
        )

        val gemini25 = AiProtocol.body(
            provider(ProviderKind.GOOGLE_GEMINI, model = "gemini-2.5-flash", effort = ThinkingEffort.LOW, budget = 3072),
            sampleMessages,
            4096,
            0.7f
        )
        assertEquals(
            3072,
            gemini25["generationConfig"]!!.jsonObject["thinkingConfig"]!!.jsonObject["thinkingBudget"]!!.jsonPrimitive.int
        )

        val geminiOff = AiProtocol.body(
            provider(ProviderKind.GOOGLE_GEMINI, model = "gemini-2.5-flash", effort = ThinkingEffort.OFF),
            sampleMessages,
            4096,
            0.7f
        )
        assertEquals(
            0,
            geminiOff["generationConfig"]!!.jsonObject["thinkingConfig"]!!.jsonObject["thinkingBudget"]!!.jsonPrimitive.int
        )
    }

    @Test
    fun creationContextInspectionAndSlidingWindowSummaryWorkAccurately() {
        val project = CreationProjectEntity(
            id = "p-1",
            title = "长夜守灯人",
            themePrompt = "末日地下城守灯人",
            genreTags = "科幻悬疑",
            mode = CreationMode.CO_CREATE,
            masterOutline = "主角寻找第一盏不灭炉心。",
            conversationSummary = "【已确认设定】主角叫陈夜，左手义肢能探测时间残响，已否决后宫路线。",
            contextWindowMessages = 10
        )
        val refs = listOf(
            CreationReferenceEntity(
                id = "r1",
                projectId = "p-1",
                name = "世界观",
                sourceType = ReferenceSourceType.MANUAL_NOTE,
                role = ReferenceRole.WORLD_BUILDING,
                content = "地下城分为九层。",
                charCount = 8,
                enabled = true
            )
        )
        val allMsgs = (1..14).map { idx ->
            CreationMessageEntity(
                id = "m-$idx",
                projectId = "p-1",
                role = if (idx % 2 == 1) "user" else "assistant",
                content = "消息内容编号-$idx"
            )
        }

        val snapshot = CreationPromptBuilder.inspectContext(
            project = project,
            references = refs,
            allMessages = allMsgs,
            modelContextLimit = 128_000
        )
        assertEquals(14, snapshot.totalMessages)
        assertEquals(10, snapshot.windowLimit)
        assertEquals(10, snapshot.includedRecentMessages)
        assertEquals(4, snapshot.overflowMessages)
        assertTrue(snapshot.summaryChars > 0)
        assertFalse(snapshot.hasNeedsCompression)
        assertTrue(snapshot.estimatedTotalChars > 0)
        assertTrue(snapshot.estimatedTokens > 0)
        assertEquals(128_000, snapshot.modelContextLimit)

        val historyChat = allMsgs.map { ChatMessage(it.role, it.content) }
        val built = CreationPromptBuilder.discussionMessages(
            project = project,
            references = refs,
            history = historyChat,
            userMessage = "下一轮怎么展开？"
        )
        val sys = built.first().content
        assertTrue(sys.contains("早期讨论共识记忆"))
        assertTrue(sys.contains("陈夜"))
        assertTrue(sys.contains("多选组合回复"))
        // system + 10 recent + 1 current user = 12
        assertEquals(12, built.size)
        assertTrue(built.none { it.content == "消息内容编号-1" })
        assertTrue(built.any { it.content == "消息内容编号-14" })

        val compressMsgs = CreationPromptBuilder.compressHistoryMessages(
            project = project,
            existingSummary = project.conversationSummary,
            overflowMessages = allMsgs.take(4)
        )
        assertEquals(2, compressMsgs.size)
        assertTrue(compressMsgs.last().content.contains("消息内容编号-1"))
        assertTrue(compressMsgs.last().content.contains("陈夜"))
    }

    @Test
    fun composeMultiSelectDirectionReplyHandlesAllCombinations() {
        assertEquals("", composeMultiSelectDirectionReply(emptyList(), "   "))
        assertEquals("我想先立住反派动机", composeMultiSelectDirectionReply(emptyList(), "  我想先立住反派动机  "))
        assertEquals(
            "我倾向这个方向：走悬疑反套路开局",
            composeMultiSelectDirectionReply(listOf("走悬疑反套路开局"), "")
        )
        assertEquals(
            "我倾向这个方向：走悬疑反套路开局\n补充说明：节奏放慢一点",
            composeMultiSelectDirectionReply(listOf("走悬疑反套路开局"), "节奏放慢一点")
        )
        assertEquals(
            "我综合选择以下方向/回答：\n1. [问题1] 主角性格冷静克制\n2. [问题2] 反派先友后敌",
            composeMultiSelectDirectionReply(
                listOf("[问题1] 主角性格冷静克制", "[问题2] 反派先友后敌", "[问题1] 主角性格冷静克制"),
                ""
            )
        )
        assertEquals(
            "我综合选择以下方向/回答：\n1. A路线\n2. B设定\n补充说明：第一章末尾加反转",
            composeMultiSelectDirectionReply(listOf("A路线", "B设定"), "第一章末尾加反转")
        )
    }
}
