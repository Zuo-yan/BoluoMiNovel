package com.novelai.assistant

import androidx.compose.ui.graphics.luminance
import com.novelai.assistant.data.db.BookEntity
import com.novelai.assistant.data.db.BookSourceType
import com.novelai.assistant.data.db.ChapterEntity
import com.novelai.assistant.data.db.ChapterOriginType
import com.novelai.assistant.data.prefs.AppAccentColor
import com.novelai.assistant.data.repository.deriveAutoProjectTitle
import com.novelai.assistant.data.repository.isDefaultProjectTitle
import com.novelai.assistant.domain.AiSkills
import com.novelai.assistant.domain.ContinuationLengthMode
import com.novelai.assistant.domain.ContinuationTextSanitizer
import com.novelai.assistant.domain.PromptBuilder
import com.novelai.assistant.domain.WorkshopStyleMode
import com.novelai.assistant.ui.theme.buildAppColorScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class V120UpgradesTest {

    private fun sampleBook() = BookEntity(
        id = "book-v120",
        title = "折光之夜",
        author = "林昼",
        coverUri = null,
        sourcePath = "local/test.txt",
        sourceType = BookSourceType.LOCAL_TXT,
        totalChapters = 10
    )

    private fun sampleChapter(title: String = "第十二章", content: String = "窗外雨声未歇。") = ChapterEntity(
        id = "ch-12",
        bookId = "book-v120",
        chapterIndex = 11,
        title = title,
        content = content,
        originType = ChapterOriginType.ORIGINAL
    )

    @Test
    fun accentColorsProvide8DistinctPalettesWithHighContrastInLightAndDark() {
        assertEquals(8, AppAccentColor.entries.size)
        val distinctLight = AppAccentColor.entries.map {
            buildAppColorScheme(darkTheme = false, accent = it).primary
        }.toSet()
        val distinctDark = AppAccentColor.entries.map {
            buildAppColorScheme(darkTheme = true, accent = it).primary
        }.toSet()
        assertEquals(8, distinctLight.size)
        assertEquals(8, distinctDark.size)

        for (accent in AppAccentColor.entries) {
            val light = buildAppColorScheme(darkTheme = false, accent = accent)
            val dark = buildAppColorScheme(darkTheme = true, accent = accent)
            assertNotEquals(light.primary, dark.primary)
            assertTrue("Light primary should be darker than background", light.primary.luminance() < 0.55f)
            assertTrue("Dark primary should be bright enough on OLED black", dark.primary.luminance() > 0.25f)
        }
    }

    @Test
    fun deriveAutoProjectTitleAndDefaultTitleCheckBehaveCleanly() {
        assertTrue(isDefaultProjectTitle(""))
        assertTrue(isDefaultProjectTitle("  未命名创作项目  "))
        assertTrue(isDefaultProjectTitle("未命名新书"))
        assertFalse(isDefaultProjectTitle("雨夜灯塔"))

        assertEquals("赛博修仙宗门模拟器", deriveAutoProjectTitle("帮我写一个关于赛博修仙宗门模拟器，主角是废柴炼器师。"))
        assertEquals("失眠症侦探与古董怀表", deriveAutoProjectTitle("我想写一本《失眠症侦探与古董怀表》，节奏紧张！"))
        assertEquals("", deriveAutoProjectTitle("   。。。？！  "))
        val truncated = deriveAutoProjectTitle("关于在废弃海底实验室里与时间闭环对抗的漫长故事")
        assertTrue(truncated.length in 1..14)
    }

    @Test
    fun continuationTextSanitizerStripsThinkingBlocksAndLeadingNoise() {
        val unclosed = ContinuationTextSanitizer.stripThinkingBlocks(
            "<think>\n先分析一下主角当前处境……"
        )
        assertTrue(unclosed.isThinking)
        assertEquals("", unclosed.visibleText)

        val closed = ContinuationTextSanitizer.stripThinkingBlocks(
            "<think>推导完毕</think>\n\n雨点打在廊檐上，陈砚合拢了怀表。"
        )
        assertFalse(closed.isThinking)
        assertEquals("雨点打在廊檐上，陈砚合拢了怀表。", closed.visibleText)

        val thoughtClosed = ContinuationTextSanitizer.stripThinkingBlocks(
            "<thought>先铺垫悬念</thought>\n门轴发出一声轻响。"
        )
        assertFalse(thoughtClosed.isThinking)
        assertEquals("门轴发出一声轻响。", thoughtClosed.visibleText)

        assertEquals(
            "石阶湿滑，风声从钟楼顶部灌下来。",
            ContinuationTextSanitizer.cleanLeadingChapterNoise("# 第十五章 雨夜钟鸣\n---\n石阶湿滑，风声从钟楼顶部灌下来。")
        )
        assertEquals(
            "林墨推门走进茶楼，掌柜抬头看了他一眼。",
            ContinuationTextSanitizer.cleanLeadingChapterNoise("【第十六章：茶楼试探】\n林墨推门走进茶楼，掌柜抬头看了他一眼。")
        )
        assertEquals(
            "正文第一句没有标题头。",
            ContinuationTextSanitizer.cleanLeadingChapterNoise("正文第一句没有标题头。")
        )
    }

    @Test
    fun companionMessagesNoLongerInjectRoastSkillByDefault() {
        val book = sampleBook()
        val ch = sampleChapter()

        val defaultSys = PromptBuilder.companionMessages(
            book = book,
            currentChapter = ch,
            history = emptyList(),
            question = "这段对话背后的人物动机是什么？",
            skillPrompt = ""
        ).first { it.role == "system" }.content

        assertFalse(defaultSys.contains(AiSkills.COMMENT_SMART_REPLY.systemPrompt))
        assertTrue(defaultSys.contains("【默认伴读准则】"))
        assertTrue(defaultSys.contains("严禁使用段评玩梗"))

        val explicitRoastSys = PromptBuilder.companionMessages(
            book = book,
            currentChapter = ch,
            history = emptyList(),
            question = PromptBuilder.QUICK_ROAST,
            skillPrompt = AiSkills.COMMENT_SMART_REPLY.systemPrompt
        ).first { it.role == "system" }.content

        assertTrue(explicitRoastSys.contains(AiSkills.COMMENT_SMART_REPLY.systemPrompt))
    }

    @Test
    fun reviseDraftMessagesAndChapterSummaryThreePointSamplingWorkAsExpected() {
        val book = sampleBook()
        val parent = sampleChapter()
        val draft = "他深吸一口气，决定去看看到底发生了什么。门外黑漆漆的。"
        val reviseMsgs = PromptBuilder.reviseDraftMessages(
            book = book,
            parentChapter = parent,
            currentDraft = draft,
            revisionInstruction = "清洗 AI 腔调，把微动作写具体",
            useWorkshopCraft = true,
            styleMode = WorkshopStyleMode.ORIGINAL_MIMIC,
            lengthMode = ContinuationLengthMode.STANDARD_CHAPTER
        )
        assertEquals(2, reviseMsgs.size)
        assertTrue(reviseMsgs[0].content.contains("定向润色精修"))
        assertTrue(reviseMsgs[0].content.contains("清洗 AI 腔调，把微动作写具体"))
        assertTrue(reviseMsgs[0].content.contains(AiSkills.ANTI_AI_CLICHE_RULES))
        assertTrue(reviseMsgs[1].content.contains(draft))

        val longContent = buildString {
            append("开头锚点段落。")
            append("填充前文。".repeat(320))
            append("【中段关键伏笔：地下密室编号零柒】")
            append("填充后文。".repeat(320))
            append("结尾悬念段落。")
        }
        val summaryUser = PromptBuilder.chapterSummaryMessages(
            book = book,
            chapter = sampleChapter(content = longContent)
        ).last { it.role == "user" }.content

        assertTrue(summaryUser.contains("开头锚点段落"))
        assertTrue(summaryUser.contains("地下密室编号零柒"))
        assertTrue(summaryUser.contains("结尾悬念段落"))
    }
}
