package com.novelai.assistant

import com.novelai.assistant.data.db.BookSourceType
import com.novelai.assistant.data.db.CreationMode
import com.novelai.assistant.data.db.CreationProjectEntity
import com.novelai.assistant.data.db.CreationReferenceEntity
import com.novelai.assistant.data.db.ReferenceRole
import com.novelai.assistant.data.db.ReferenceSourceType
import com.novelai.assistant.data.importer.BookImportManager
import com.novelai.assistant.domain.ContinuationLengthMode
import com.novelai.assistant.domain.CreationCodec
import com.novelai.assistant.domain.CreationPromptBuilder
import com.novelai.assistant.domain.StoryProposal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CreationStudioTest {

    @Test
    fun `parse extracts title proposals outline and directions cleanly`() {
        val raw = """
            我结合你的悬疑古风设定，整理了以下 3 个切入方向：

            [[BOOK_TITLE]]
            《暮钟录》
            [[/BOOK_TITLE]]

            [[PROPOSALS]]
            - 书名：《暮钟录》 | 核心卖点：守钟人每敲一次钟就能回溯一天 | 主角：失忆敲钟少年谢无舟 | 主线走向：追查朝堂灭门案 | 开篇切入：雨夜古刹钟声反响
            - 书名：《白昼书》 | 核心卖点：只能写实话的禁书铺 | 主角：病弱掌柜沈砚 | 主线走向：以书改命周旋三王 | 开篇切入：死人拿着银票买书
            [[/PROPOSALS]]

            [[MASTER_OUTLINE]]
            主线围绕失落古钟与朝堂暗桩展开。
            [[/MASTER_OUTLINE]]

            [[UPCOMING_PLAN]]
            - [ ] 1. 《雨夜钟鸣》 | 核心剧情：主角第一次敲钟逆转客栈刺杀 | 章末钩子：袖中多出陌生血字
            - [ ] 2. 《旧寺血契》 | 核心剧情：循血字找到旧寺地窖 | 章末钩子：发现自己竟在通缉令上
            [[/UPCOMING_PLAN]]

            [[DIRECTIONS]]
            - 强化主角与女主的对立试探
            - 把开篇节奏调得更悬疑紧凑
            [[/DIRECTIONS]]
        """.trimIndent()

        val parsed = CreationCodec.parse(raw)
        assertEquals("我结合你的悬疑古风设定，整理了以下 3 个切入方向：", parsed.displayContent)
        assertEquals("暮钟录", parsed.proposedTitle)
        assertEquals(2, parsed.proposals.size)
        assertEquals("暮钟录", parsed.proposals[0].title)
        assertEquals("守钟人每敲一次钟就能回溯一天", parsed.proposals[0].pitch)
        assertEquals("失忆敲钟少年谢无舟", parsed.proposals[0].protagonist)
        assertEquals("追查朝堂灭门案", parsed.proposals[0].plotArc)
        assertEquals("雨夜古刹钟声反响", parsed.proposals[0].openingHook)
        assertEquals("白昼书", parsed.proposals[1].title)
        assertEquals("主线围绕失落古钟与朝堂暗桩展开。", parsed.proposedMasterOutline)
        assertTrue(parsed.proposedUpcomingPlan.orEmpty().contains("《雨夜钟鸣》"))
        assertEquals(2, parsed.directions.size)
    }

    @Test
    fun `parse supports multiline proposal fallback format`() {
        val raw = """
            [[PROPOSALS]]
            方案1：
            书名：《灰烬档案馆》
            核心卖点：烧毁档案就能获得死者最后十分钟记忆
            主角：档案员周迟
            主线走向：调查失踪局长真相
            开篇切入：停尸房寄来的牛皮纸袋

            方案2：
            书名：《九号站台》
            核心卖点：只在凌晨停靠的幽灵列车
            [[/PROPOSALS]]
        """.trimIndent()

        val parsed = CreationCodec.parse(raw)
        assertEquals(2, parsed.proposals.size)
        assertEquals("灰烬档案馆", parsed.proposals[0].title)
        assertEquals("烧毁档案就能获得死者最后十分钟记忆", parsed.proposals[0].pitch)
        assertEquals("档案员周迟", parsed.proposals[0].protagonist)
        assertEquals("九号站台", parsed.proposals[1].title)
    }

    @Test
    fun `stripStreamingTags hides opened and partial protocol blocks`() {
        assertEquals("先聊聊设定：", CreationCodec.stripStreamingTags("先聊聊设定：\n[[BOOK_TI"))
        assertEquals("先聊聊设定：", CreationCodec.stripStreamingTags("先聊聊设定：\n[[PROPOSALS]]\n- 书名：《A》"))
        assertEquals(
            "先聊聊设定：",
            CreationCodec.stripStreamingTags("先聊聊设定：\n[[DIRECTIONS]]\n- 方向一\n[[/DIRECTIONS]]")
        )
    }

    @Test
    fun `buildReferenceContextBlock filters disabled refs and enforces budget`() {
        val longBody = "第一章开篇世界观背景设定：九州分灵域。\n\n" +
            "无关填充段落。" .repeat(400) +
            "\n\n关键线索：青铜罗盘只能由守夜人血脉催动。"
        val refs = listOf(
            CreationReferenceEntity(
                id = "r1",
                projectId = "p1",
                name = "世界观资料",
                sourceType = ReferenceSourceType.LOCAL_FILE,
                role = ReferenceRole.WORLD_BUILDING,
                content = longBody,
                charCount = longBody.length,
                enabled = true
            ),
            CreationReferenceEntity(
                id = "r2",
                projectId = "p1",
                name = "禁用资料",
                sourceType = ReferenceSourceType.MANUAL_NOTE,
                role = ReferenceRole.CHARACTER,
                content = "不应当被注入的保密草稿",
                charCount = 12,
                enabled = false
            )
        )

        val block = CreationCodec.buildReferenceContextBlock(
            references = refs,
            query = "青铜罗盘 守夜人",
            maxTotalChars = 1200
        )

        assertTrue(block.contains("【世界观设定：世界观资料】"))
        assertFalse(block.contains("禁用资料"))
        assertFalse(block.contains("不应当被注入的保密草稿"))
        assertTrue(block.contains("青铜罗盘"))
        assertTrue(block.length <= 1500)
    }

    @Test
    fun `prompt builders inject references and writing rules`() {
        val project = CreationProjectEntity(
            id = "p1",
            title = "风雪客栈",
            themePrompt = "雪夜孤客在边关客栈卷入失踪案",
            genreTags = "古风悬疑",
            mode = CreationMode.FREE_THEME,
            masterOutline = "主角追踪边关军饷失踪案。",
            upcomingPlan = "- [ ] 1. 《雪夜敲门》 | 核心剧情：商队半夜投宿少了一人 | 章末钩子：门外雪地只有进来的脚印"
        )
        val ref = CreationReferenceEntity(
            id = "r1",
            projectId = "p1",
            name = "白描文风范例",
            sourceType = ReferenceSourceType.BOOK_EXCERPT,
            role = ReferenceRole.STYLE_SAMPLE,
            content = "风雪压着屋檐，油灯晃了一下。",
            charCount = 16,
            enabled = true
        )

        val proposalMsgs = CreationPromptBuilder.proposalMessages(project, listOf(ref), emptyList())
        val proposalSys = proposalMsgs.first { it.role == "system" }.content
        assertTrue(proposalSys.contains("[[PROPOSALS]]"))
        assertTrue(proposalSys.contains("白描文风范例"))

        val adoptMsgs = CreationPromptBuilder.adoptProposalOutlineMessages(
            project = project,
            proposal = StoryProposal("风雪客栈", "雪夜迷局", "捕快林彻"),
            references = listOf(ref)
        )
        assertTrue(adoptMsgs.first().content.contains("[[MASTER_OUTLINE]]"))
        assertTrue(adoptMsgs.first().content.contains("[[UPCOMING_PLAN]]"))

        val freeMsgs = CreationPromptBuilder.freeThemePackageMessages(project, "雪夜推理", "古风悬疑", listOf(ref))
        assertTrue(freeMsgs.first().content.contains("[[BOOK_TITLE]]"))

        val chapterMsgs = CreationPromptBuilder.firstChapterMessages(
            project = project,
            references = listOf(ref),
            lengthMode = ContinuationLengthMode.STANDARD_CHAPTER
        )
        val chapterSys = chapterMsgs.first { it.role == "system" }.content
        assertTrue(chapterSys.contains("雪夜敲门"))
        assertTrue(chapterSys.contains("去 AI 味强制清洗"))
        assertTrue(chapterSys.contains("文风范例"))
    }

    @Test
    fun `ai original source type label is localized`() {
        assertEquals("原创", BookImportManager.sourceTypeLabel(BookSourceType.AI_ORIGINAL))
    }
}
