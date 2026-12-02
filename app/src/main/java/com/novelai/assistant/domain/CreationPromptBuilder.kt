package com.novelai.assistant.domain

import com.novelai.assistant.data.db.CreationMessageEntity
import com.novelai.assistant.data.db.CreationProjectEntity
import com.novelai.assistant.data.db.CreationReferenceEntity
import com.novelai.assistant.data.db.ReferenceRole
import com.novelai.assistant.data.network.ChatMessage
import kotlin.math.ceil

/**
 * 当前创作项目上下文状态快照，用于 UI 透明展示给作者：
 * 哪些内容作为永久设定常驻、保留了多少条近期原话、有多少较早讨论已浓缩进记忆。
 */
data class CreationContextSnapshot(
    val projectOverviewChars: Int = 0,
    val referenceCount: Int = 0,
    val referenceInjectedChars: Int = 0,
    val summaryChars: Int = 0,
    val totalMessages: Int = 0,
    val windowLimit: Int = 20,
    val includedRecentMessages: Int = 0,
    val overflowMessages: Int = 0,
    val estimatedTotalChars: Int = 0,
    val estimatedTokens: Int = 0,
    val modelContextLimit: Int? = null,
    val hasMasterOutline: Boolean = false,
    val hasUpcomingPlan: Boolean = false
) {
    val hasNeedsCompression: Boolean get() = overflowMessages > 0 && summaryChars == 0
    val hasOverflow: Boolean get() = overflowMessages > 0
}

/**
 * 从零创作 Prompt 构建器：
 * 1. 共创讨论（讨论世界观/人物/剧情走向，注入长期共识记忆 + 滑动原话窗口）
 * 2. AI 提案（一次性提供 3 套差异鲜明的剧情走向供点选）
 * 3. 主题自由发挥（仅给主题/脑洞 + 可选资料，自动构思全套书名+大纲+细纲）
 * 4. 第一章正文写作（融入 Sepia 叙事规则、深度去 AI 味、参考资料约束与黄金开篇钩子）
 * 5. 早期讨论滚动浓缩（防聊长后忘设定）
 */
object CreationPromptBuilder {

    fun discussionMessages(
        project: CreationProjectEntity,
        references: List<CreationReferenceEntity>,
        history: List<ChatMessage>,
        userMessage: String,
        requestSynthesizeOutline: Boolean = false
    ): List<ChatMessage> {
        val refBlock = CreationCodec.buildReferenceContextBlock(
            references = references,
            query = "${project.title} ${project.themePrompt} ${project.genreTags} $userMessage"
        )
        val system = buildString {
            appendLine("你是资深网文与轻小说策划主编，正在帮助作者「从零开始」构思并打磨一部全新的原创小说。")
            appendLine()
            appendProjectOverview(project)
            if (refBlock.isNotBlank()) {
                appendLine(refBlock)
                appendLine()
            }
            appendLine("【从零创作沟通准则】")
            if (requestSynthesizeOutline) {
                appendLine("1. 作者希望把目前讨论的灵感与参考资料整理定稿为可立即开写的新书总纲与分章细纲；")
                appendLine("2. 请充分吸收上述全部对话共识、题材偏好与参考资料中的人物/世界观设定，先用简明要点总结定稿思路，并在回复末尾**必须完整输出**以下三个标签块（不要包在 Markdown 代码块内）：")
                appendOutlinePackageSpec()
                appendLine("3. 最后可附带 `[[DIRECTIONS]]` 提供 2 个微调或开篇角度供作者确认。")
            } else {
                appendLine("1. 与作者共同打磨核心卖点、主角欲望与缺陷、金手指/核心规则、开篇前三章冲突以及中长期剧情主线；")
                appendLine("2. 如果挂载了参考资料（世界观/人设/文风范例），必须先精准吸收其中的设定要点再展开讨论；")
                appendLine("3. 每次回复都要避免泛泛而谈的套话，提出 **1~2 个聚焦的关键决策问题**，帮助作者把模糊想法具体化；")
                appendLine("4. 每次回复末尾**必须**附上 `[[DIRECTIONS]]` 区块，给出 **2~4 个差异鲜明、可直接点选的剧情方向或设定分支**（每条 15~45 字）；若本轮同时抛出 2 个及以上问题或可组合选项，请在每条前用 `[问题1] ` / `[分支A] ` 标明归属，方便作者多选组合回复；")
                appendLine("5. 当核心主线已经聊透或作者明确表示“定稿/出大纲”时，可一并附上 `[[BOOK_TITLE]]`、`[[MASTER_OUTLINE]]` 与 `[[UPCOMING_PLAN]]`（6~8 章细纲）供一键采纳。")
            }
            appendLine()
            appendDirectionsExample()
        }

        val windowLimit = project.contextWindowMessages.coerceIn(8, 60)
        val messages = mutableListOf(ChatMessage("system", system))
        messages.addAll(history.takeLast(windowLimit))
        val finalUser = if (requestSynthesizeOutline) {
            userMessage.ifBlank {
                "请综合我们的全部讨论、题材定位与参考资料，帮我定稿书名、全书主线总纲和前 6~8 章分章细纲。"
            }
        } else {
            userMessage
        }
        messages.add(ChatMessage("user", finalUser))
        return messages
    }

    fun proposalMessages(
        project: CreationProjectEntity,
        references: List<CreationReferenceEntity>,
        history: List<ChatMessage>,
        userHint: String = ""
    ): List<ChatMessage> {
        val refBlock = CreationCodec.buildReferenceContextBlock(
            references = references,
            query = "${project.themePrompt} ${project.genreTags} $userHint"
        )
        val system = buildString {
            appendLine("你是极具爆款网文嗅觉与故事构造力的总策划编辑，擅长根据模糊灵感或参考资料快速构思多套截然不同的高吸引力小说方案。")
            appendLine()
            appendProjectOverview(project)
            if (refBlock.isNotBlank()) {
                appendLine(refBlock)
                appendLine()
            }
            appendLine("【提案任务要求】")
            appendLine("1. 请构思 **3 套差异鲜明** 的完整剧情走向方案（例如：在题材切口、主角人设、核心冲突或节奏爽点上各走不同路线，避免同质化换皮）；")
            appendLine("2. 若作者提供了主题、题材标签或参考资料，必须在 3 套方案中体现不同角度的化用；若作者几乎未给限定，则大胆给出高概念、高张力的原创脑洞；")
            appendLine("3. 正文先用 2~3 句简评点明这 3 套思路的看点对比，随后**必须严格使用** `[[PROPOSALS]]...[[/PROPOSALS]]` 输出 3 行结构化提案，每行一条格式如下（字段之间用 ` | ` 分隔，不要换行）：")
            appendLine("[[PROPOSALS]]")
            appendLine("- 书名：《示例书名1》 | 核心卖点：一句话高概念钩子 | 主角：姓名与性格反差/核心困境 | 主线走向：前期冲突与中后期升级线 | 开篇切入：第一章的具象开场场景")
            appendLine("- 书名：《示例书名2》 | 核心卖点：... | 主角：... | 主线走向：... | 开篇切入：...")
            appendLine("- 书名：《示例书名3》 | 核心卖点：... | 主角：... | 主线走向：... | 开篇切入：...")
            appendLine("[[/PROPOSALS]]")
            appendLine("4. 最后附上 `[[DIRECTIONS]]` 给出 2~3 个追问或调整口味的方向（如更偏轻松吐槽/更偏暗黑权谋/强化某配角戏份），可用 `[方向] ` / `[微调] ` 前缀标注便于作者多选组合。")
        }

        val windowLimit = project.contextWindowMessages.coerceIn(8, 60)
        val messages = mutableListOf(ChatMessage("system", system))
        messages.addAll(history.takeLast(minOf(windowLimit, 24)))
        val prompt = userHint.trim().ifBlank {
            if (project.themePrompt.isNotBlank() || project.genreTags.isNotBlank()) {
                "请结合我的主题灵感与参考资料，给我 3 套风格和走向完全不同的小说策划方案。"
            } else {
                "我现在还没有想好具体故事，请完全由你自由发挥，给我 3 套风格迥异、极有吸引力的小说走向提案！"
            }
        }
        messages.add(ChatMessage("user", prompt))
        return messages
    }

    fun adoptProposalOutlineMessages(
        project: CreationProjectEntity,
        proposal: StoryProposal,
        references: List<CreationReferenceEntity>
    ): List<ChatMessage> {
        val refBlock = CreationCodec.buildReferenceContextBlock(
            references = references,
            query = "${proposal.title} ${proposal.pitch} ${proposal.plotArc}"
        )
        val system = buildString {
            appendLine("你是资深长篇小说大纲策划主编，负责把选中的故事提案深化定稿为可直接开写全书的正式大纲与细纲。")
            appendLine()
            appendProjectOverview(project)
            if (refBlock.isNotBlank()) {
                appendLine(refBlock)
                appendLine()
            }
            appendLine("【任务要求】")
            appendLine("请基于作者选定的以下核心提案，扩写并定稿全书书名、主线总纲和前 6~8 章可逐章落地的分章细纲。")
            appendLine("正文简要说明核心伏笔与开篇节奏设计（约 150 字），并在末尾**必须完整输出**以下标签块：")
            appendOutlinePackageSpec()
        }
        val user = buildString {
            appendLine("我选定了这套剧情走向方案，请帮我直接整理定稿为完整大纲与前 6~8 章细纲：")
            appendLine("• 暂定书名：《${proposal.title}》")
            appendLine("• 核心卖点：${proposal.pitch}")
            if (proposal.protagonist.isNotBlank()) appendLine("• 主角设定：${proposal.protagonist}")
            if (proposal.plotArc.isNotBlank()) appendLine("• 主线走向：${proposal.plotArc}")
            if (proposal.openingHook.isNotBlank()) appendLine("• 开篇切入：${proposal.openingHook}")
        }
        return listOf(ChatMessage("system", system), ChatMessage("user", user))
    }

    fun freeThemePackageMessages(
        project: CreationProjectEntity,
        theme: String,
        genreTags: String,
        references: List<CreationReferenceEntity>,
        preferredTitle: String = ""
    ): List<ChatMessage> {
        val cleanPreferredTitle = preferredTitle.trim()
            .replace(Regex("""^[《「"']+|[》」"']+$"""), "")
            .trim()
        val refBlock = CreationCodec.buildReferenceContextBlock(
            references = references,
            query = "$cleanPreferredTitle $theme $genreTags"
        )
        val system = buildString {
            appendLine("你是独立操盘爆款原创小说的金牌作家兼策划主编。作者会给出一个主题/脑洞（或仅挂载参考资料），请你全权自由发挥，完成从 0 到 1 的作品立项。")
            appendLine()
            if (refBlock.isNotBlank()) {
                appendLine(refBlock)
                appendLine()
            }
            appendLine("【自由创作立项要求】")
            appendLine("1. 立意新颖，拒绝流水账与常见 AI 套路人设（避免动辄“林枫/叶辰”“废柴退婚”除非主题明确要求）；")
            appendLine("2. 若作者提供了参考资料（如世界观、人物小传、文风范例），必须在书名、总纲与前几章细纲中自然融合；")
            if (cleanPreferredTitle.isNotBlank()) {
                appendLine("3. 作者已指定暂定书名《$cleanPreferredTitle》，请严格尊重并保留该书名，在 `[[BOOK_TITLE]]` 标签中直接输出 `$cleanPreferredTitle`，围绕该书名意象设计总纲与开篇；")
                appendLine("4. 先用精炼的 2~3 段话概述本作的核心爽点/悬念与基调，然后**必须完整输出**以下三个标签块（不要包在 Markdown 代码块内）：")
            } else {
                appendLine("3. 先用精炼的 2~3 段话概述本作的核心爽点/悬念与基调，然后**必须完整输出**以下三个标签块（不要包在 Markdown 代码块内）：")
            }
            appendOutlinePackageSpec()
        }
        val user = buildString {
            appendLine("请按以下创作输入自由发挥，为我构思一部全新小说的书名、主线总纲和前 6~8 章分章细纲：")
            if (cleanPreferredTitle.isNotBlank()) {
                appendLine("• 暂定书名：《$cleanPreferredTitle》（请保留并使用该书名）")
            }
            appendLine("• 主题 / 脑洞：${theme.trim().ifBlank { "完全由你自由发挥一个高概念、强吸引力的原创题材" }}")
            if (genreTags.isNotBlank()) appendLine("• 题材 / 风格倾向：$genreTags")
        }
        return listOf(ChatMessage("system", system), ChatMessage("user", user))
    }

    fun firstChapterMessages(
        project: CreationProjectEntity,
        references: List<CreationReferenceEntity>,
        lengthMode: ContinuationLengthMode,
        extraInstruction: String = ""
    ): List<ChatMessage> {
        val beats = OutlineBeatCodec.parseBeats(project.upcomingPlan)
        val firstBeat = beats.firstOrNull()
        val hasStyleSample = references.any { it.enabled && it.role == ReferenceRole.STYLE_SAMPLE }
        val refBlock = CreationCodec.buildReferenceContextBlock(
            references = references,
            query = "${project.title} ${project.themePrompt} ${firstBeat?.summary.orEmpty()} $extraInstruction"
        )

        val system = buildString {
            appendLine("你是资深中文小说作家，正在从零创作全新小说《${project.title.ifBlank { "未命名新书" }}》的第一章正文。")
            appendLine()
            if (project.genreTags.isNotBlank()) {
                appendLine("【题材与标签】：${project.genreTags}")
            }
            if (project.themePrompt.isNotBlank()) {
                appendLine("【作者主题 / 核心灵感】：${project.themePrompt.trim()}")
            }
            if (project.masterOutline.isNotBlank()) {
                appendLine("=== 全书主线总纲与核心设定 ===")
                appendLine(project.masterOutline.trim())
                appendLine("=== 总纲结束 ===")
                appendLine()
            }
            if (firstBeat != null) {
                appendLine("=== 第一章细纲目标 ===")
                appendLine("目标章节名：《${firstBeat.chapterTitle}》")
                if (firstBeat.summary.isNotBlank()) appendLine("本章核心剧情：${firstBeat.summary}")
                if (firstBeat.hook.isNotBlank()) appendLine("预期章末钩子：${firstBeat.hook}")
                appendLine("=== 第一章目标结束 ===")
                appendLine()
            } else if (project.upcomingPlan.isNotBlank()) {
                appendLine("=== 近期章节规划参考 ===")
                appendLine(project.upcomingPlan.trim().take(1200))
                appendLine("=== 规划结束 ===")
                appendLine()
            }
            if (refBlock.isNotBlank()) {
                appendLine(refBlock)
                if (hasStyleSample) {
                    appendLine("文风要求：请仔细体会上述【文风范例】资料中的叙事视距、句式长短、对白口吻与用词习惯，在本章写作中保持贴近的质感。")
                }
                appendLine()
            }
            appendLine(lengthMode.promptGuidance)
            appendLine()
            appendLine("【第一章开篇黄金法则】")
            appendLine("1. 禁止在开头堆砌大段百科式世界观科普或人物简历，必须直接把主角抛进具体场景、行动或突发摩擦中；")
            appendLine("2. 前 300 字内立住主角性格、当下处境或核心异常点，用细节与对话迅速抓住读者注意力；")
            appendLine("3. 输出纯小说正文，绝对不要在正文开头输出“第一章”“《标题》”、任何前缀、写作思路或结尾感言；")
            appendLine("4. 章末必须停在局势反转、关键危机降临或新悬念抛出的瞬间，切忌平淡收尾。")
            if (extraInstruction.isNotBlank()) {
                appendLine("5. 作者本轮额外要求：${extraInstruction.trim()}")
            }
            appendLine()
            appendLine(AiSkills.SEPIA_NARRATIVE_DISCOURSE_RULES)
            appendLine()
            appendLine(AiSkills.ANTI_AI_CLICHE_RULES)
        }

        val user = buildString {
            appendLine("请直接开始撰写《${project.title.ifBlank { "未命名新书" }}》的第一章正文。")
            if (firstBeat != null) {
                appendLine("第一章预定标题为《${firstBeat.chapterTitle}》，请严格落实该章的核心事件与章末钩子（但不要在正文中重复写出标题）。")
            }
            if (extraInstruction.isNotBlank()) {
                appendLine("补充指示：${extraInstruction.trim()}")
            }
        }
        return listOf(ChatMessage("system", system), ChatMessage("user", user))
    }

    private fun StringBuilder.appendProjectOverview(project: CreationProjectEntity) {
        val hasMeta = project.title.isNotBlank() ||
            project.themePrompt.isNotBlank() ||
            project.genreTags.isNotBlank() ||
            project.masterOutline.isNotBlank() ||
            project.upcomingPlan.isNotBlank() ||
            project.conversationSummary.isNotBlank()
        if (!hasMeta) {
            appendLine("（当前为全新空白创作项目，尚未定稿书名与大纲。）")
            appendLine()
            return
        }
        appendLine("=== 当前创作项目设定 ===")
        if (project.title.isNotBlank()) appendLine("• 暂定书名：《${project.title}》")
        if (project.genreTags.isNotBlank()) appendLine("• 题材标签：${project.genreTags}")
        if (project.themePrompt.isNotBlank()) appendLine("• 主题 / 核心脑洞：${project.themePrompt.trim()}")
        if (project.conversationSummary.isNotBlank()) {
            appendLine("• 早期讨论共识记忆（更早对话已浓缩保留，以下已敲定设定须持续遵守）：")
            appendLine(project.conversationSummary.trim())
        }
        if (project.masterOutline.isNotBlank()) {
            appendLine("• 已有主线总纲：")
            appendLine(project.masterOutline.trim())
        }
        if (project.upcomingPlan.isNotBlank()) {
            appendLine("• 已有前几章细纲：")
            appendLine(project.upcomingPlan.trim())
        }
        appendLine("=== 项目设定结束 ===")
        appendLine()
    }

    /**
     * 统计当前项目在下次发给 AI 时将实际组装的上下文长度与记忆构成。
     */
    fun inspectContext(
        project: CreationProjectEntity?,
        references: List<CreationReferenceEntity>,
        allMessages: List<CreationMessageEntity>,
        modelContextLimit: Int?
    ): CreationContextSnapshot {
        val safeProject = project ?: CreationProjectEntity(id = "temp")
        val windowLimit = safeProject.contextWindowMessages.coerceIn(8, 60)
        val enabledRefs = references.filter { it.enabled }
        val refBlock = CreationCodec.buildReferenceContextBlock(
            references = enabledRefs,
            query = "${safeProject.title} ${safeProject.themePrompt} ${safeProject.genreTags}"
        )
        val overviewChars = buildString { appendProjectOverview(safeProject) }.length
        val recentSlice = allMessages.takeLast(windowLimit)
        val recentChars = recentSlice.sumOf { it.content.length }
        val overflowCount = (allMessages.size - recentSlice.size).coerceAtLeast(0)
        val promptRuleOverhead = 450
        val totalChars = overviewChars + refBlock.length + recentChars + promptRuleOverhead
        // 中文对话+设定混合经验系数：约 0.72 Token / 字符
        val estTokens = ceil(totalChars * 0.72).toInt().coerceAtLeast(0)

        return CreationContextSnapshot(
            projectOverviewChars = overviewChars,
            referenceCount = enabledRefs.size,
            referenceInjectedChars = refBlock.length,
            summaryChars = safeProject.conversationSummary.trim().length,
            totalMessages = allMessages.size,
            windowLimit = windowLimit,
            includedRecentMessages = recentSlice.size,
            overflowMessages = overflowCount,
            estimatedTotalChars = totalChars,
            estimatedTokens = estTokens,
            modelContextLimit = modelContextLimit?.takeIf { it > 0 },
            hasMasterOutline = safeProject.masterOutline.isNotBlank(),
            hasUpcomingPlan = safeProject.upcomingPlan.isNotBlank()
        )
    }

    /**
     * 构建早期讨论浓缩摘要 Prompt：将已滑出原话窗口的旧消息与现有摘要融合提炼，确保核心设定不遗忘。
     */
    fun compressHistoryMessages(
        project: CreationProjectEntity,
        existingSummary: String,
        overflowMessages: List<CreationMessageEntity>
    ): List<ChatMessage> {
        val system = """
            你是小说策划项目的长期记忆归档助手。请把【已有长期记忆】与即将滑出短期聊天窗口的【更早对话记录】合并浓缩为精炼可靠的设定备忘录，确保 AI 在后续几十轮讨论中绝不遗忘作者拍板的关键设定。
            要求：
            1. 严格提炼已确认的核心信息，用简明分点（纯文本，不要输出 [[...]] 协议标签）：
               - 【核心卖点与基调】
               - 【主角与关键角色（姓名/性格/关系/金手指）】
               - 【世界观与核心规则】
               - 【作者否决或明确回避的点】
               - 【待继续推进的悬念或问题】
            2. 控制在 220~500 字以内，只写具体事实与已达成的共识，不要废话客套。
        """.trimIndent()
        val user = buildString {
            if (project.title.isNotBlank()) appendLine("作品名：《${project.title}》")
            if (existingSummary.isNotBlank()) {
                appendLine("【已有早期共识记忆】")
                appendLine(existingSummary.trim())
                appendLine()
            }
            appendLine("【待归档的更早对话内容】")
            overflowMessages.takeLast(28).forEach { msg ->
                val speaker = if (msg.role == "user") "作者" else "AI策划"
                val snippet = msg.content.replace(Regex("\\s+"), " ").trim().take(420)
                appendLine("- $speaker：$snippet")
            }
        }
        return listOf(ChatMessage("system", system), ChatMessage("user", user))
    }

    private fun StringBuilder.appendOutlinePackageSpec() {
        appendLine("   - `[[BOOK_TITLE]]`新书正式书名（2~14字，不带书名号）`[[/BOOK_TITLE]]`")
        appendLine("   - `[[MASTER_OUTLINE]]`全书主线总纲（核心卖点、世界观基石、主角人设与目标、核心反派/冲突、中长期伏笔线，250~500字）`[[/MASTER_OUTLINE]]`")
        appendLine("   - `[[UPCOMING_PLAN]]`从第 1 章开始的 **6~8 章** 分章细纲，严格按每行一条格式输出（第1章必须适合作为黄金开篇）：")
        appendLine("     - [ ] 1. 《章节标题》 | 核心剧情：... | 章末钩子：...")
        appendLine("     - [ ] 2. 《章节标题》 | 核心剧情：... | 章末钩子：...")
        appendLine("     ……（共 6~8 章）`[[/UPCOMING_PLAN]]`")
    }

    private fun StringBuilder.appendDirectionsExample() {
        appendLine("标签格式示例（严格按标记名书写，不要包在 Markdown 代码块内）：")
        appendLine("[[DIRECTIONS]]")
        appendLine("- 选项一的简明描述")
        appendLine("- 选项二的简明描述")
        appendLine("[[/DIRECTIONS]]")
    }
}
