package com.novelai.assistant.domain

import com.novelai.assistant.data.db.CreationReferenceEntity
import com.novelai.assistant.data.db.ReferenceRole
import kotlinx.serialization.Serializable
import kotlin.math.max

@Serializable
data class StoryProposal(
    val title: String,
    val pitch: String,
    val protagonist: String = "",
    val plotArc: String = "",
    val openingHook: String = ""
)

data class ParsedCreationReply(
    val displayContent: String,
    val directions: List<String> = emptyList(),
    val proposals: List<StoryProposal> = emptyList(),
    val proposedTitle: String? = null,
    val proposedMasterOutline: String? = null,
    val proposedUpcomingPlan: String? = null
)

/**
 * 从零创作结构化协议编解码与参考资料预算控制：
 * - 解析 [[BOOK_TITLE]]、[[PROPOSALS]]、[[MASTER_OUTLINE]]、[[UPCOMING_PLAN]]、[[DIRECTIONS]]
 * - 支持流式输出实时剥离半截标签
 * - 按 12,000 字预算自动裁剪与按相关度召回参考资料
 */
object CreationCodec {

    private const val TITLE_START = "[[BOOK_TITLE]]"
    private const val TITLE_END = "[[/BOOK_TITLE]]"
    private const val PROPOSALS_START = "[[PROPOSALS]]"
    private const val PROPOSALS_END = "[[/PROPOSALS]]"
    private const val MASTER_START = "[[MASTER_OUTLINE]]"
    private const val MASTER_END = "[[/MASTER_OUTLINE]]"
    private const val PLAN_START = "[[UPCOMING_PLAN]]"
    private const val PLAN_END = "[[/UPCOMING_PLAN]]"
    private const val DIR_START = "[[DIRECTIONS]]"
    private const val DIR_END = "[[/DIRECTIONS]]"

    private val blockMarkers = listOf(
        TITLE_START,
        PROPOSALS_START,
        MASTER_START,
        PLAN_START,
        DIR_START
    )

    fun parse(rawText: String): ParsedCreationReply {
        if (rawText.isBlank()) return ParsedCreationReply("")

        var working = rawText
        val rawTitle = extractBlock(working, TITLE_START, TITLE_END)?.also {
            working = removeBlock(working, TITLE_START, TITLE_END)
        }
        val proposalBlock = extractBlock(working, PROPOSALS_START, PROPOSALS_END)?.also {
            working = removeBlock(working, PROPOSALS_START, PROPOSALS_END)
        }
        val master = extractBlock(working, MASTER_START, MASTER_END)?.also {
            working = removeBlock(working, MASTER_START, MASTER_END)
        }
        val upcoming = extractBlock(working, PLAN_START, PLAN_END)?.also {
            working = removeBlock(working, PLAN_START, PLAN_END)
        }
        val dirBlock = extractBlock(working, DIR_START, DIR_END)?.also {
            working = removeBlock(working, DIR_START, DIR_END)
        }

        val cleanedTitle = rawTitle
            ?.replace(Regex("""^[《「"']+|[》」"']+$"""), "")
            ?.replace(Regex("""\s+"""), " ")
            ?.trim()
            ?.takeIf { it.isNotBlank() }

        val directions = dirBlock
            ?.lineSequence()
            ?.map { line ->
                line.trim()
                    .removePrefix("- ")
                    .removePrefix("* ")
                    .removePrefix("• ")
                    .replace(Regex("^\\d+[.、)）]\\s*"), "")
                    .trim()
            }
            ?.filter { it.isNotBlank() }
            ?.distinct()
            ?.take(4)
            ?.toList()
            .orEmpty()

        val proposals = proposalBlock?.let(::parseProposalsBlock).orEmpty()

        return ParsedCreationReply(
            displayContent = stripTrailingPartialTag(working).trim(),
            directions = directions,
            proposals = proposals,
            proposedTitle = cleanedTitle,
            proposedMasterOutline = master?.takeIf { it.isNotBlank() },
            proposedUpcomingPlan = upcoming?.takeIf { it.isNotBlank() }
        )
    }

    /** 流式生成过程中剥离完整与半截协议标签，防止界面闪烁原始标签 */
    fun stripStreamingTags(rawText: String): String {
        if (rawText.isBlank()) return ""
        var text = rawText
        text = removeBlock(text, TITLE_START, TITLE_END)
        text = removeBlock(text, PROPOSALS_START, PROPOSALS_END)
        text = removeBlock(text, MASTER_START, MASTER_END)
        text = removeBlock(text, PLAN_START, PLAN_END)
        text = removeBlock(text, DIR_START, DIR_END)

        val earliestOpen = blockMarkers
            .mapNotNull { marker -> text.indexOf(marker).takeIf { it >= 0 } }
            .minOrNull()
        if (earliestOpen != null) {
            text = text.substring(0, earliestOpen)
        }
        return stripTrailingPartialTag(text).trimEnd()
    }

    /**
     * 解析 [[PROPOSALS]] 区块：
     * - 优先支持标准单行竖线格式：`- 书名：《xxx》 | 核心卖点：... | 主角：... | 主线走向：... | 开篇切入：...`
     * - 兼容多行分段键值对或编号条目格式
     */
    internal fun parseProposalsBlock(block: String): List<StoryProposal> {
        if (block.isBlank()) return emptyList()
        val lines = block.lines().map { it.trim() }.filter { it.isNotBlank() }
        if (lines.isEmpty()) return emptyList()

        // 1. 先检查单行竖线格式（至少出现包含 | 且带有书名/卖点特征的行）
        val pipeItems = lines
            .filter { it.contains("|") || it.contains("｜") }
            .mapNotNull { parsePipeProposalLine(it) }
        if (pipeItems.isNotEmpty()) {
            return pipeItems.take(4)
        }

        // 2. 降级按多行分组解析（以「方案N / 提案N / 1. / - 书名」起头分组）
        val groups = mutableListOf<MutableList<String>>()
        val groupStartRegex = Regex("""^(?:[-*•]\s*)?(?:(?:方案|提案|走向)\s*[0-9一二三四]+|\d+\s*[.、)）]|(?:\*\*)?书名\s*[：:])""")
        for (line in lines) {
            val clean = line.removePrefix("- ").removePrefix("* ").removePrefix("• ").trim()
            if (groups.isEmpty() || groupStartRegex.containsMatchIn(line)) {
                groups += mutableListOf(clean)
            } else {
                groups.last() += clean
            }
        }
        return groups.mapNotNull { groupLines ->
            parseMultiLineProposalGroup(groupLines)
        }.take(4)
    }

    private fun parsePipeProposalLine(rawLine: String): StoryProposal? {
        val stripped = rawLine
            .removePrefix("- ")
            .removePrefix("* ")
            .removePrefix("• ")
            .replace(Regex("""^\d+\s*[.、)）]\s*"""), "")
            .trim()
        val segments = stripped.split(Regex("""\s*[|｜]\s*"""))
            .map { it.trim() }
            .filter { it.isNotBlank() }
        if (segments.isEmpty()) return null

        var title = ""
        var pitch = ""
        var protagonist = ""
        var plotArc = ""
        var openingHook = ""

        for ((idx, seg) in segments.withIndex()) {
            val kv = Regex("""^(?:\*\*)?([^：:]{1,12})(?:\*\*)?\s*[：:]\s*(.+)$""").matchEntire(seg)
            if (kv != null) {
                val key = kv.groupValues[1].trim()
                val value = kv.groupValues[2].trim()
                when {
                    key.contains("书名") || key.contains("标题") || key.contains("题目") ->
                        title = cleanBookTitle(value)
                    key.contains("卖点") || key.contains("核心") || key.contains("简介") || key.contains("梗概") ->
                        pitch = value
                    key.contains("主角") || key.contains("人设") || key.contains("角色") ->
                        protagonist = value
                    key.contains("主线") || key.contains("走向") || key.contains("冲突") || key.contains("剧情") ->
                        plotArc = value
                    key.contains("开篇") || key.contains("切入") || key.contains("开头") || key.contains("钩子") ->
                        openingHook = value
                    else -> if (pitch.isBlank()) pitch = value else plotArc = appendPart(plotArc, value)
                }
            } else if (idx == 0) {
                title = cleanBookTitle(seg)
            } else if (pitch.isBlank()) {
                pitch = seg
            } else {
                plotArc = appendPart(plotArc, seg)
            }
        }

        if (title.isBlank() && pitch.isBlank()) return null
        if (title.isBlank()) title = "未命名灵感"
        if (pitch.isBlank()) pitch = plotArc.ifBlank { openingHook.ifBlank { title } }
        return StoryProposal(
            title = title,
            pitch = pitch,
            protagonist = protagonist,
            plotArc = plotArc,
            openingHook = openingHook
        )
    }

    private fun parseMultiLineProposalGroup(lines: List<String>): StoryProposal? {
        if (lines.isEmpty()) return null
        var title = ""
        var pitch = ""
        var protagonist = ""
        var plotArc = ""
        var openingHook = ""

        for ((idx, line) in lines.withIndex()) {
            val normalized = line
                .replace(Regex("""^(?:方案|提案|走向)\s*[0-9一二三四]+\s*[：:.\-]?\s*"""), "")
                .replace(Regex("""^\d+\s*[.、)）]\s*"""), "")
                .trim()
            val kv = Regex("""^(?:\*\*)?([^：:]{1,12})(?:\*\*)?\s*[：:]\s*(.+)$""").matchEntire(normalized)
            if (kv != null) {
                val key = kv.groupValues[1].trim()
                val value = kv.groupValues[2].trim()
                when {
                    key.contains("书名") || key.contains("标题") -> title = cleanBookTitle(value)
                    key.contains("卖点") || key.contains("核心") || key.contains("梗概") -> pitch = value
                    key.contains("主角") || key.contains("人设") -> protagonist = value
                    key.contains("主线") || key.contains("走向") -> plotArc = value
                    key.contains("开篇") || key.contains("切入") -> openingHook = value
                    else -> if (pitch.isBlank()) pitch = value else plotArc = appendPart(plotArc, value)
                }
            } else if (idx == 0 && normalized.isNotBlank()) {
                val quoted = Regex("""《([^》]+)》""").find(normalized)?.groupValues?.get(1)
                if (!quoted.isNullOrBlank()) {
                    title = cleanBookTitle(quoted)
                    val rest = normalized.replace("《$quoted》", "").trim(' ', '：', ':', '-', '—')
                    if (rest.isNotBlank()) pitch = rest
                } else {
                    title = cleanBookTitle(normalized.take(20))
                    if (normalized.length > 20) pitch = normalized
                }
            } else if (normalized.isNotBlank()) {
                if (pitch.isBlank()) pitch = normalized else plotArc = appendPart(plotArc, normalized)
            }
        }
        if (title.isBlank() && pitch.isBlank()) return null
        return StoryProposal(
            title = title.ifBlank { "灵感提案" },
            pitch = pitch.ifBlank { plotArc.ifBlank { title } },
            protagonist = protagonist,
            plotArc = plotArc,
            openingHook = openingHook
        )
    }

    private fun cleanBookTitle(raw: String): String = raw
        .replace("**", "")
        .replace("《", "")
        .replace("》", "")
        .replace("「", "")
        .replace("」", "")
        .replace("\"", "")
        .trim()

    private fun appendPart(existing: String, incoming: String): String =
        if (existing.isBlank()) incoming else "$existing；$incoming"

    /**
     * 按 12,000 字预算组装启用的参考资料块：
     * - 未超限时全量注入；
     * - 超限时按份均分预算，保留前 40% 核心设定头部 + 后 60% 基于查询相关度挑选的片段。
     */
    fun buildReferenceContextBlock(
        references: List<CreationReferenceEntity>,
        query: String = "",
        maxTotalChars: Int = 12_000
    ): String {
        val enabled = references.filter { it.enabled && it.content.isNotBlank() }
        if (enabled.isEmpty()) return ""

        val totalChars = enabled.sumOf { it.content.length }
        val sorted = enabled.sortedBy { refPriority(it.role) }
        val perItemMinBudget = 400
        val overheadReserve = sorted.size * 64
        val effectiveBudget = max(perItemMinBudget * sorted.size, maxTotalChars - overheadReserve)

        return buildString {
            appendLine("=== 作者挂载的参考资料（共 ${sorted.size} 份） ===")
            sorted.forEach { ref ->
                appendLine("【${ref.role.label}：${ref.name}】")
                if (totalChars <= effectiveBudget) {
                    appendLine(ref.content.trim())
                } else {
                    val share = ((ref.content.length.toDouble() / totalChars.coerceAtLeast(1)) * effectiveBudget)
                        .toInt()
                        .coerceAtLeast(perItemMinBudget)
                    if (ref.content.length <= share) {
                        appendLine(ref.content.trim())
                    } else {
                        appendLine(condenseReferenceText(ref.content, query, share))
                        appendLine("（注：原资料共 ${ref.content.length} 字，已按相关度智能节选）")
                    }
                }
                appendLine()
            }
            append("=== 参考资料结束 ===")
        }.trim()
    }

    private fun refPriority(role: ReferenceRole): Int = when (role) {
        ReferenceRole.WORLD_BUILDING -> 0
        ReferenceRole.CHARACTER -> 1
        ReferenceRole.STYLE_SAMPLE -> 2
        ReferenceRole.PLOT_MATERIAL -> 3
    }

    private fun condenseReferenceText(content: String, query: String, budgetChars: Int): String {
        val clean = content.trim()
        if (clean.length <= budgetChars) return clean

        val headBudget = (budgetChars * 0.42).toInt().coerceAtLeast(180)
        val tailBudget = (budgetChars - headBudget - 16).coerceAtLeast(150)
        val head = clean.take(headBudget).trimEnd()
        val remainder = clean.substring(headBudget)
        if (remainder.length <= tailBudget) {
            return "$head\n$remainder"
        }

        val tokens = extractQueryTokens(query)
        val paragraphs = remainder.split(Regex("""\n{2,}|\n"""))
            .map { it.trim() }
            .filter { it.isNotBlank() }
        if (paragraphs.isEmpty() || tokens.isEmpty()) {
            return "$head\n……（中略）……\n${remainder.take(tailBudget)}"
        }

        val scored = paragraphs.mapIndexed { idx, para ->
            val score = scoreParagraph(para, tokens)
            Triple(idx, score, para)
        }
        val pickedEntries = mutableListOf<Triple<Int, Int, String>>()
        var usedChars = 0
        for ((idx, score, para) in scored.sortedWith(
            compareByDescending<Triple<Int, Int, String>> { it.second }.thenBy { it.first }
        )) {
            if (score <= 0 && pickedEntries.any { it.second > 0 }) break
            val remaining = tailBudget - usedChars
            if (remaining < 8) break
            val slice = if (para.length <= remaining) {
                para
            } else if (remaining >= 24) {
                para.take(remaining)
            } else {
                continue
            }
            pickedEntries += Triple(idx, score, slice)
            usedChars += slice.length + 1
        }

        if (pickedEntries.isEmpty()) {
            return "$head\n……（中略）……\n${remainder.take(tailBudget)}"
        }

        val excerpt = pickedEntries
            .sortedBy { it.first }
            .joinToString("\n") { it.third }
        return "$head\n……（以下为高相关节选）……\n$excerpt"
    }

    private fun extractQueryTokens(query: String): Set<String> {
        val clean = query.replace(Regex("""[\s\p{Punct}]+"""), "").lowercase()
        if (clean.length < 2) return emptySet()
        val tokens = mutableSetOf<String>()
        for (i in 0 until clean.length - 1) {
            tokens += clean.substring(i, i + 2)
            if (tokens.size >= 60) break
        }
        return tokens
    }

    private fun scoreParagraph(para: String, tokens: Set<String>): Int {
        val lower = para.lowercase()
        var score = 0
        for (token in tokens) {
            if (lower.contains(token)) score++
        }
        return score
    }

    private fun extractBlock(source: String, startTag: String, endTag: String): String? {
        val start = source.indexOf(startTag)
        if (start < 0) return null
        val contentStart = start + startTag.length
        val end = source.indexOf(endTag, startIndex = contentStart)
        val raw = if (end >= 0) {
            source.substring(contentStart, end)
        } else {
            source.substring(contentStart)
        }
        return raw.trim()
    }

    private fun removeBlock(source: String, startTag: String, endTag: String): String {
        val start = source.indexOf(startTag)
        if (start < 0) return source
        val end = source.indexOf(endTag, startIndex = start + startTag.length)
        return if (end >= 0) {
            source.removeRange(start, end + endTag.length)
        } else {
            source.substring(0, start)
        }
    }

    private fun stripTrailingPartialTag(text: String): String {
        val trimmedEnd = text.trimEnd()
        val lastOpen = trimmedEnd.lastIndexOf("[[")
        if (lastOpen < 0) return text
        val tail = trimmedEnd.substring(lastOpen)
        val looksLikeTagPrefix = blockMarkers.any { marker ->
            marker.startsWith(tail) || (tail.startsWith("[[") && !tail.contains("]]"))
        }
        return if (looksLikeTagPrefix) {
            trimmedEnd.substring(0, lastOpen)
        } else {
            text
        }
    }
}
