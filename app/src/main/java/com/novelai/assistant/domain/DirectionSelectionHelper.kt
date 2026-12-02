package com.novelai.assistant.domain

/**
 * 组合多选讨论选项与作者自定义补充文本。
 * 供「从零创作」和「续写剧情讨论」两处共用，避免单选立刻触发导致无法同时回应多个问题。
 */
fun composeMultiSelectDirectionReply(
    selectedOptions: List<String>,
    customNote: String
): String {
    val cleanOptions = selectedOptions
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .distinct()
    val cleanNote = customNote.trim()

    return when {
        cleanOptions.isEmpty() -> cleanNote
        cleanOptions.size == 1 && cleanNote.isBlank() ->
            "我倾向这个方向：${cleanOptions.first()}"
        cleanOptions.size == 1 ->
            "我倾向这个方向：${cleanOptions.first()}\n补充说明：$cleanNote"
        cleanNote.isBlank() -> buildString {
            appendLine("我综合选择以下方向/回答：")
            cleanOptions.forEachIndexed { index, option ->
                append("${index + 1}. $option")
                if (index < cleanOptions.lastIndex) appendLine()
            }
        }
        else -> buildString {
            appendLine("我综合选择以下方向/回答：")
            cleanOptions.forEachIndexed { index, option ->
                appendLine("${index + 1}. $option")
            }
            append("补充说明：$cleanNote")
        }
    }
}
