package com.novelai.assistant

import android.content.Context
import android.content.res.AssetManager
import androidx.room.Room
import com.novelai.assistant.data.db.BookEntity
import com.novelai.assistant.data.db.BookSourceType
import com.novelai.assistant.data.db.NovelDatabase
import com.novelai.assistant.data.db.OFFLINE_COVERAGE_MIGRATION_9_10
import com.novelai.assistant.data.db.SfOfflineBookCoverage
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import java.util.UUID

private fun createLegacyStore(context: Context, name: String, assets: AssetManager) {
    val schema = assets.open("${NovelDatabase::class.java.name}/9.json").bufferedReader().use { it.readText() }
    val entities = JSONObject(schema).getJSONObject("database").getJSONArray("entities")
    context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
        for (i in 0 until entities.length()) {
            val entity = entities.getJSONObject(i)
            fun create(definition: JSONObject) {
                db.execSQL(definition.getString("createSql").replace("\${TABLE_NAME}", entity.getString("tableName")))
            }
            create(entity)
            entity.optJSONArray("indices")?.let { indices ->
                for (j in 0 until indices.length()) create(indices.getJSONObject(j))
            }
        }
        listOf("已下载", "缓存", "\t　", "").forEachIndexed { index, text ->
            db.execSQL(
                "INSERT INTO chapters (id,bookId,chapterIndex,title,content,originType,isFavorite," +
                    "createdAt,remoteId,isPaid,downloaded) VALUES (?, 'sf:42', ?, ?, ?, 'ORIGINAL', 0, 0, ?, ?, ?)",
                arrayOf("sf:42:$index", index, "第 $index 章", text, index.toString(),
                    if (index == 3) 1 else 0, if (index == 0) 1 else 0)
            )
        }
        db.version = 9
    }
}

internal suspend fun verifyOfflineCoverage(context: Context, assets: AssetManager) {
    val name = "coverage-${UUID.randomUUID()}.db"
    try {
        createLegacyStore(context, name, assets)
        val database = Room.databaseBuilder(context, NovelDatabase::class.java, name)
            .addMigrations(OFFLINE_COVERAGE_MIGRATION_9_10)
            .build()
        try {
            verifyMigratedChapters(database)
        } finally {
            database.close()
        }
    } finally {
        context.deleteDatabase(name)
    }
}

private suspend fun verifyMigratedChapters(db: NovelDatabase) {
    val bookId = "sf:42"
    val source = BookSourceType.BOLUOBAO
    db.bookDao().insert(BookEntity(bookId, "测试", "", null, "", source, 4))
    val dao = db.chapterDao()
    val original = checkNotNull(dao.getById("$bookId:0"))
    check(original.content == "已下载" && original.downloaded)
    suspend fun coverage() = dao.observeOfflineBookCoverage(source).first().single()
    val expected = SfOfflineBookCoverage(bookId, 4, 1, 1, 1)
    check(coverage() == expected)

    check(dao.getMissingFreeChapterIds(bookId) == listOf("sf:42:2"))
    dao.cacheRemote("sf:42:2", "补下载", true)
    dao.clearReadingCache()
    check(coverage() == SfOfflineBookCoverage(bookId, 4, 2, 0, 1))
    check(dao.getMissingFreeChapterIds(bookId) == listOf("sf:42:1"))
    dao.updateContent(original.id, "　")
    check(dao.getMissingFreeChapterIds(bookId) == listOf(original.id, "sf:42:1"))
    dao.update(original.copy(content = "恢复"))
    check(coverage() == SfOfflineBookCoverage(bookId, 4, 2, 0, 1))
    dao.insert(original.copy(id = "new", remoteId = "5", content = "新增", downloaded = false))
    check(coverage() == SfOfflineBookCoverage(bookId, 5, 2, 1, 1))
}
