package com.novelai.assistant

import com.novelai.assistant.data.db.BookEntity
import com.novelai.assistant.data.db.BookSourceType
import com.novelai.assistant.data.db.ChapterEntity
import com.novelai.assistant.data.db.ChapterOriginType
import com.novelai.assistant.data.prefs.BookshelfSort
import com.novelai.assistant.data.prefs.SortDirection
import com.novelai.assistant.data.sf.SfShelfBook
import com.novelai.assistant.domain.PromptBuilder
import com.novelai.assistant.ui.bookshelf.sortLocalBooks
import com.novelai.assistant.ui.continuation.ContinuationWorkbenchMode
import com.novelai.assistant.ui.continuation.resolveInitialWorkbenchMode
import com.novelai.assistant.ui.discover.sortCloudShelf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShelfSortAndWorkbenchTest {

    private fun book(
        id: String,
        title: String,
        author: String = "",
        totalChapters: Int = 10,
        progress: Float = 0f,
        lastReadAt: Long = 0L,
        createdAt: Long = 100L,
        addedAt: Long? = null
    ) = BookEntity(
        id = id,
        title = title,
        author = author,
        coverUri = null,
        sourcePath = "local/$id.txt",
        sourceType = BookSourceType.LOCAL_TXT,
        totalChapters = totalChapters,
        readingProgressPercent = progress,
        lastReadAt = lastReadAt,
        createdAt = createdAt,
        bookshelfAddedAt = addedAt
    )

    @Test
    fun `sortLocalBooks handles all dimensions and asc-desc directions`() {
        val b1 = book("1", "长安夜", "张三", totalChapters = 20, progress = 80f, lastReadAt = 200L, createdAt = 10L, addedAt = 100L)
        val b2 = book("2", "白夜行", "李四", totalChapters = 50, progress = 15f, lastReadAt = 500L, createdAt = 20L, addedAt = 300L)
        val b3 = book("3", "大奉打更人", "", totalChapters = 10, progress = 0f, lastReadAt = 0L, createdAt = 30L, addedAt = 200L)
        val list = listOf(b1, b2, b3)

        // 最近阅读：已读在前，未读沉底
        assertEquals(
            listOf("2", "1", "3"),
            sortLocalBooks(list, BookshelfSort.RECENTLY_READ, SortDirection.DESC).map { it.id }
        )
        assertEquals(
            listOf("1", "2", "3"),
            sortLocalBooks(list, BookshelfSort.RECENTLY_READ, SortDirection.ASC).map { it.id }
        )

        // 加入时间
        assertEquals(
            listOf("2", "3", "1"),
            sortLocalBooks(list, BookshelfSort.DATE_ADDED, SortDirection.DESC).map { it.id }
        )
        assertEquals(
            listOf("1", "3", "2"),
            sortLocalBooks(list, BookshelfSort.DATE_ADDED, SortDirection.ASC).map { it.id }
        )

        // 书名（拼音正序/倒序）
        assertEquals(
            listOf("2", "1", "3"),
            sortLocalBooks(list, BookshelfSort.TITLE, SortDirection.ASC).map { it.id }
        )
        assertEquals(
            listOf("3", "1", "2"),
            sortLocalBooks(list, BookshelfSort.TITLE, SortDirection.DESC).map { it.id }
        )

        // 作者（空作者沉底）
        assertEquals(
            listOf("2", "1", "3"),
            sortLocalBooks(list, BookshelfSort.AUTHOR, SortDirection.ASC).map { it.id }
        )
        assertEquals(
            listOf("1", "2", "3"),
            sortLocalBooks(list, BookshelfSort.AUTHOR, SortDirection.DESC).map { it.id }
        )

        // 阅读进度
        assertEquals(
            listOf("1", "2", "3"),
            sortLocalBooks(list, BookshelfSort.PROGRESS, SortDirection.DESC).map { it.id }
        )
        assertEquals(
            listOf("3", "2", "1"),
            sortLocalBooks(list, BookshelfSort.PROGRESS, SortDirection.ASC).map { it.id }
        )

        // 章节数
        assertEquals(
            listOf("2", "1", "3"),
            sortLocalBooks(list, BookshelfSort.CHAPTER_COUNT, SortDirection.DESC).map { it.id }
        )
        assertEquals(
            listOf("3", "1", "2"),
            sortLocalBooks(list, BookshelfSort.CHAPTER_COUNT, SortDirection.ASC).map { it.id }
        )
    }

    @Test
    fun `sortCloudShelf supports directions and preserves undated tail`() {
        val s1 = SfShelfBook("1", "星河", "甲", null, "45", addedToShelfAt = 1000L)
        val s2 = SfShelfBook("2", "沧海", "乙", null, "45", addedToShelfAt = 3000L)
        val s3 = SfShelfBook("3", "云雾", "丙", null, "45", addedToShelfAt = null)
        val reading = mapOf(
            "sf:1" to book("sf:1", "星河", totalChapters = 80, progress = 90f, lastReadAt = 200L),
            "sf:2" to book("sf:2", "沧海", totalChapters = 30, progress = 25f, lastReadAt = 500L)
        )

        assertEquals(
            listOf("2", "1", "3"),
            sortCloudShelf(listOf(s1, s2, s3), reading, BookshelfSort.DATE_ADDED, SortDirection.DESC).map { it.id }
        )
        assertEquals(
            listOf("1", "2", "3"),
            sortCloudShelf(listOf(s1, s2, s3), reading, BookshelfSort.DATE_ADDED, SortDirection.ASC).map { it.id }
        )
        assertEquals(
            listOf("1", "2", "3"),
            sortCloudShelf(listOf(s1, s2, s3), reading, BookshelfSort.PROGRESS, SortDirection.DESC).map { it.id }
        )
        assertEquals(
            listOf("3", "2", "1"),
            sortCloudShelf(listOf(s1, s2, s3), reading, BookshelfSort.PROGRESS, SortDirection.ASC).map { it.id }
        )
        assertEquals(
            listOf("1", "2", "3"),
            sortCloudShelf(listOf(s1, s2, s3), reading, BookshelfSort.CHAPTER_COUNT, SortDirection.DESC).map { it.id }
        )
        assertEquals(
            listOf("2", "1", "3"),
            sortCloudShelf(listOf(s1, s2, s3), reading, BookshelfSort.TITLE, SortDirection.ASC).map { it.id }
        )
    }

    @Test
    fun `resolveInitialWorkbenchMode defaults cleanly and respects active task`() {
        assertEquals(
            ContinuationWorkbenchMode.QUICK,
            resolveInitialWorkbenchMode(hasSavedOutline = false, outlineUseEnabled = true, activeTaskUseOutline = null)
        )
        assertEquals(
            ContinuationWorkbenchMode.QUICK,
            resolveInitialWorkbenchMode(hasSavedOutline = true, outlineUseEnabled = false, activeTaskUseOutline = null)
        )
        assertEquals(
            ContinuationWorkbenchMode.OUTLINE,
            resolveInitialWorkbenchMode(hasSavedOutline = true, outlineUseEnabled = true, activeTaskUseOutline = null)
        )
        assertEquals(
            ContinuationWorkbenchMode.QUICK,
            resolveInitialWorkbenchMode(hasSavedOutline = true, outlineUseEnabled = true, activeTaskUseOutline = false)
        )
        assertEquals(
            ContinuationWorkbenchMode.OUTLINE,
            resolveInitialWorkbenchMode(hasSavedOutline = false, outlineUseEnabled = false, activeTaskUseOutline = true)
        )
    }

    @Test
    fun `quick mode omits outline block from continuation prompt`() {
        val sampleBook = book("b1", "雪夜行", "顾明")
        val ch1 = ChapterEntity("c1", "b1", 0, "第一章", "风雪扑面，马蹄踩碎薄冰。", ChapterOriginType.ORIGINAL)
        val quickPrompt = PromptBuilder.continuationMessages(
            book = sampleBook,
            previousChapters = listOf(ch1),
            instruction = "随便写写客栈偶遇",
            outline = null,
            activeOutlineBeat = null
        ).first { it.role == "system" }.content

        assertFalse(quickPrompt.contains("作者长期大纲与剧情规划"))
        assertFalse(quickPrompt.contains("本章指定目标与细纲节拍"))
        assertTrue(quickPrompt.contains("随便写写客栈偶遇"))
    }
}
