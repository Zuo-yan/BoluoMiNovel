package com.novelai.assistant.domain

data class SanitizedStreamResult(
    val visibleText: String,
    val isThinking: Boolean
)

/**
 * AI 续写文本实时清洗器：
 * 1. 剥离推理模型输出的 `<think>...</think>` / `<thought>...</thought>` 思考过程，未闭合时隐藏思考文本并标记思考态；
 * 2. 剥离模型习惯性在正文首行附带的 `# 第X章`、`【第X章】`、`**第X章...**` 等多余章节标题头。
 */
object ContinuationTextSanitizer {

    private val CLOSED_THINK_REGEX = Regex(
        "(?is)[ \\t]*<(think|thought)\\b[^>]*>.*?</\\1>[ \\t]*(?:\\r?\\n)*"
    )
    private val UNCLOSED_THINK_REGEX = Regex(
        "(?is)[ \\t]*<(think|thought)\\b[^>]*>.*$"
    )
    private val MARKDOWN_HEADING_REGEX = Regex("^#{1,6}\\s+.*")
    private val CHAPTER_TITLE_BODY_REGEX = Regex(
        "^(?:第\\s*[零一二三四五六七八九十百千万两〇0-9]+\\s*[章节回卷话幕集](?:\$|\\s.*|[:：·\\-—|].*)|(?i)chapter\\s*\\d+(?:\$|\\s.*|[:：.\\-—|].*)|(?:章节)?标题\\s*[:：].*)$"
    )
    private val DIVIDER_LINE_REGEX = Regex("^[-*=]{3,}$")

    fun stripThinkingBlocks(raw: String): SanitizedStreamResult {
        if (raw.isEmpty()) return SanitizedStreamResult(visibleText = "", isThinking = false)
        var cleaned = CLOSED_THINK_REGEX.replace(raw, "")
        val hasUnclosed = UNCLOSED_THINK_REGEX.containsMatchIn(cleaned)
        if (hasUnclosed) {
            cleaned = UNCLOSED_THINK_REGEX.replace(cleaned, "")
        }
        val trimmed = if (raw.length != cleaned.length) {
            cleaned.trimStart('\r', '\n')
        } else {
            cleaned
        }
        return SanitizedStreamResult(
            visibleText = trimmed,
            isThinking = hasUnclosed
        )
    }

    fun cleanLeadingChapterNoise(text: String): String {
        if (text.isBlank()) return text
        val trimmedLeading = text.trimStart('\r', '\n', ' ', '\t')
        val newlineIdx = trimmedLeading.indexOf('\n')
        val firstLine = (if (newlineIdx >= 0) trimmedLeading.substring(0, newlineIdx) else trimmedLeading)
            .trim()
            .trimEnd('\r')

        if (!isChapterHeaderNoiseLine(firstLine)) {
            return text
        }
        if (newlineIdx < 0) {
            return ""
        }

        var rest = trimmedLeading.substring(newlineIdx + 1).trimStart('\r', '\n')
        val nextNewlineIdx = rest.indexOf('\n')
        val secondLine = (if (nextNewlineIdx >= 0) rest.substring(0, nextNewlineIdx) else rest)
            .trim()
            .trimEnd('\r')
        if (DIVIDER_LINE_REGEX.matches(secondLine)) {
            rest = if (nextNewlineIdx >= 0) {
                rest.substring(nextNewlineIdx + 1).trimStart('\r', '\n')
            } else {
                ""
            }
        }
        return rest
    }

    private fun isChapterHeaderNoiseLine(line: String): Boolean {
        if (line.isBlank() || line.length > 60) return false
        if (MARKDOWN_HEADING_REGEX.matches(line)) {
            val headingBody = line.replaceFirst(Regex("^#{1,6}\\s+"), "").trim()
            return headingBody.isNotEmpty() && !headingBody.contains('。')
        }
        val unwrapped = unwrapDecorations(line)
        val wasWrapped = unwrapped != line
        if (unwrapped.length > 42 || unwrapped.contains('。')) return false
        if (CHAPTER_TITLE_BODY_REGEX.matches(unwrapped)) return true
        // 形如 `【标题】` 且简短无标点句号
        if (wasWrapped && line.startsWith("【") && line.endsWith("】") && unwrapped.length <= 24) {
            return true
        }
        return false
    }

    private fun unwrapDecorations(line: String): String {
        var current = line.trim()
        repeat(3) {
            val next = when {
                current.startsWith("**") && current.endsWith("**") && current.length > 4 ->
                    current.substring(2, current.length - 2)
                current.startsWith("__") && current.endsWith("__") && current.length > 4 ->
                    current.substring(2, current.length - 2)
                current.startsWith("【") && current.endsWith("】") && current.length > 2 ->
                    current.substring(1, current.length - 1)
                current.startsWith("[") && current.endsWith("]") && current.length > 2 ->
                    current.substring(1, current.length - 1)
                current.startsWith("《") && current.endsWith("》") && current.length > 2 ->
                    current.substring(1, current.length - 1)
                else -> current
            }.trim()
            if (next == current) return current
            current = next
        }
        return current
    }
}
