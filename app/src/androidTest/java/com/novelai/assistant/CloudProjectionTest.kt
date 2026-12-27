package com.novelai.assistant

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import androidx.room.Room
import androidx.room.withTransaction
import com.novelai.assistant.data.cloud.CloudProjection
import com.novelai.assistant.data.cloud.CloudRecord
import com.novelai.assistant.data.cloud.cloudFileId
import com.novelai.assistant.data.cloud.cloudOriginalChapterId
import com.novelai.assistant.data.db.BookEntity
import com.novelai.assistant.data.db.BookSourceType
import com.novelai.assistant.data.db.BookmarkEntity
import com.novelai.assistant.data.db.ChapterEntity
import com.novelai.assistant.data.db.ChapterOriginType
import com.novelai.assistant.data.db.CreationProjectEntity
import com.novelai.assistant.data.db.NovelDatabase
import com.novelai.assistant.data.prefs.ReadingAnchor
import com.novelai.assistant.data.prefs.ReadingPreferencesRepository
import kotlinx.coroutines.runBlocking
import java.util.UUID

class CloudTestInstrumentation : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = Bundle()
        try {
            runBlocking {
                verifyOfflineCoverage(targetContext, context.assets)
                twoStoresRestorePortableRecordsAndPreserveLocalFiles(targetContext)
            }
            result.putString("stream", "\nPASS offline coverage migration, cache and queue checks\nPASS two Android Room stores restored portable records and preserved local files\n")
            finish(Activity.RESULT_OK, result)
        } catch (failure: Throwable) {
            result.putString("stream", "\nFAIL ${failure.stackTraceToString()}\n")
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private suspend fun twoStoresRestorePortableRecordsAndPreserveLocalFiles(context: Context) {
        val positions = UUID.randomUUID().toString()
        fun preferenceNamespace(suffix: String) = object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int) =
                context.getSharedPreferences("cloud-test-$positions-$suffix-$name", mode)
        }
        val readingStore = ReadingPreferencesRepository.createDataStore(context)
        val readOnA = ReadingPreferencesRepository(readingStore, preferenceNamespace("a"))
        val readOnB = ReadingPreferencesRepository(readingStore, preferenceNamespace("b"))
        fun emptyStore() = Room.inMemoryDatabaseBuilder(context, NovelDatabase::class.java).build()

        val local = emptyStore()
        try {
            val other = emptyStore()
            try {
                val a = CloudProjection(local, readOnA)
                val b = CloudProjection(other, readOnB)
                local.bookDao().insert(BookEntity(
                    "local-book", "测试书", "读者", null, "/private/original.txt", BookSourceType.LOCAL_TXT,
                    2, readingProgressPercent = 50f, lastReadAt = 100
                ))
                local.chapterDao().insert(ChapterEntity(
                    "local-chapter", "local-book", 0, "原书", "本机原文",
                    ChapterOriginType.ORIGINAL
                ))
                local.chapterDao().insert(ChapterEntity(
                    "ai-chapter", "local-book", 1, "续写", "可同步的续写",
                    ChapterOriginType.AI_CONTINUATION, parentChapterId = "local-chapter"
                ))
                local.bookmarkDao().insert(BookmarkEntity(
                    "bookmark", "local-book", "local-chapter", 0, "原书", 2, 3, 100, "本机原文"
                ))
                local.creationProjectDao().upsert(CreationProjectEntity(
                    "project", firstChapterDraft = "初稿", linkedBookId = "local-book",
                    conversationSummary = "设备 A 摘要", contextWindowMessages = 40
                ))
                readOnA.saveChapterAnchor("local-book", "local-chapter", 0, ReadingAnchor(2, 3, 100))
                val snapshot = local.withTransaction { a.capture(emptySet()) }
                val cloudKey = cloudFileId(sequenceOf("本机原文"))!!
                check("book/$cloudKey" in snapshot)
                check(!snapshot.toString().contains("/private/original.txt"))
                check(!snapshot.toString().contains("本机原文"))
                check(!snapshot.toString().contains("设备 A 摘要"))
                val incoming = snapshot.entries.mapIndexed { index, (key, record) ->
                    CloudRecord(key, index.toLong() + 1, record.stamp, record.value)
                }
                other.withTransaction { b.apply(incoming.reversed()) }
                val restored = other.bookDao().getById(cloudKey)!!
                check(restored.title == "测试书")
                check(restored.sourcePath.isBlank())
                check(restored.readingProgressPercent == 50f)
                val portableChapter = cloudOriginalChapterId(cloudKey, 0)
                check(other.chapterDao().getById("ai-chapter")!!.parentChapterId == portableChapter)
                check(readOnB.getChapterAnchor(portableChapter) == ReadingAnchor(2, 3, 0))
                check(readOnB.getLastChapterId(cloudKey) == portableChapter)
                check(other.bookmarkDao().getByBook(cloudKey).single().chapterId == portableChapter)
                val restoredProject = checkNotNull(other.creationProjectDao().getById("project")) {
                    "Cloud project did not restore on a fresh database"
                }
                val defaultProject = CreationProjectEntity("project")
                check(restoredProject.linkedBookId == cloudKey && restoredProject.firstChapterDraft == "初稿")
                check(restoredProject.conversationSummary == defaultProject.conversationSummary)
                check(restoredProject.contextWindowMessages == defaultProject.contextWindowMessages)
                check(other.chapterDao().getByBook(cloudKey).size == 1)

                val customizedProject = restoredProject.copy(conversationSummary = "设备 B 摘要", contextWindowMessages = 32)
                other.creationProjectDao().upsert(customizedProject)
                other.withTransaction { b.apply(incoming.filter { it.key == "project/project" }) }
                check(other.creationProjectDao().getById("project") == customizedProject)

                local.withTransaction { a.apply(listOf(CloudRecord("book/$cloudKey", 300, 300, null))) }
                check(local.chapterDao().getById("local-chapter") != null)
                check(!local.bookDao().getById("local-book")!!.inBookshelf)
            } finally {
                other.close()
            }
        } finally {
            local.close()
        }
    }
}
