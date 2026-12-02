package com.novelai.assistant.data.network

import kotlinx.serialization.Serializable

/** 模型推理/思考长度档位；DEFAULT 不额外传参，兼容所有普通非推理模型 */
@Serializable
enum class ThinkingEffort(
    val label: String,
    val shortLabel: String,
    val subtitle: String
) {
    DEFAULT("跟随默认", "默认", "不额外传递思考参数，保持模型与服务端默认行为（兼容普通模型）"),
    OFF("关闭思考", "关闭", "尽量关闭思考过程，减少等待时间与思考 Token 消耗"),
    LOW("低 · 轻度思考", "低", "简短推理，兼顾响应速度与基础逻辑校验"),
    MEDIUM("中 · 均衡思考", "中", "速度与推演深度均衡，适合日常剧情讨论与续写"),
    HIGH("高 · 深度思考", "高", "充分推演复杂剧情、伏笔与人物动机，耗时和消耗更高")
}

/** 四种协议适配后的流式事件；Usage 表示本次请求的累计用量。 */
sealed interface StreamEvent {
    data class Delta(val text: String) : StreamEvent
    data class Usage(val promptTokens: Long, val completionTokens: Long) : StreamEvent
    data class Done(val finishReason: String?) : StreamEvent
    data class Error(val message: String) : StreamEvent
}

data class ChatMessage(
    val role: String, // system | user | assistant
    val content: String
)

enum class ProviderKind(val label: String) {
    OPENAI_COMPATIBLE("OpenAI Chat Completions"),
    OPENAI_RESPONSES("OpenAI Responses"),
    ANTHROPIC("Anthropic Messages"),
    GOOGLE_GEMINI("Google Gemini")
}
