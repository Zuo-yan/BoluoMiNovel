package com.novelai.assistant.data.cloud

import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import com.novelai.assistant.data.db.CreationProjectEntity
import com.novelai.assistant.data.db.NovelDatabase
import com.novelai.assistant.data.prefs.ReadingPreferencesRepository
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import javax.inject.Inject

internal data class LocalCloudRecord(val value: JsonObject, val stamp: Long = 0)

/** An allowlist of portable fields. Cached chapters, file paths and device-local credentials never enter this projection. */
internal class CloudProjection @Inject constructor(
    private val database: NovelDatabase,
    private val reading: ReadingPreferencesRepository
) {
    private val dao get() = database.cloudDao()
    private val db get() = database.openHelper.writableDatabase
    private val books = Table("book", "books", "id",
        "title author sourceType totalChapters category createdAt inBookshelf bookshelfAddedAt")
    private val tables = listOf(
        Table("category", "categories", "id", "name createdAt"),
        Table("chapter", "chapters", "id",
            "bookId chapterIndex title content originType parentChapterId promptUsed isFavorite createdAt",
            "remoteId IS NULL AND (originType <> 'ORIGINAL' OR bookId IN (SELECT id FROM books WHERE sourceType='AI_ORIGINAL'))"),
        Table("bookmark", "bookmarks", "id",
            "bookId chapterId chapterIndex chapterTitle paragraphIndex charOffset createdAt"),
        Table("chat", "ai_chat_records", "id", "bookId chapterId role content modelUsed timestamp"),
        Table("outline", "book_outlines", "bookId", "masterOutline upcomingPlan useInContinuation updatedAt"),
        Table("discussion", "outline_discussions", "id",
            "bookId anchorChapterId role content quickOptionsJson proposedMasterOutline proposedUpcomingPlan modelUsed timestamp"),
        Table("project", "creation_projects", "id",
            "title themePrompt genreTags mode masterOutline upcomingPlan firstChapterTitle firstChapterDraft lengthModeId linkedBookId createdAt updatedAt"),
        Table("message", "creation_messages", "id",
            "projectId role content quickOptionsJson proposalsJson proposedTitle proposedMasterOutline proposedUpcomingPlan modelUsed timestamp"),
        Table("note", "creation_references", "id",
            "projectId name sourceType role content charCount enabled sourceBookId createdAt", "sourceType='MANUAL_NOTE'")
    )

    val order = (listOf("book") + tables.map { it.kind } + listOf("progress", "prefs")).distinct()

    suspend fun capture(tombstones: Set<String>): Map<String, LocalCloudRecord> {
        val result = linkedMapOf<String, LocalCloudRecord>()
        val identity = identities()
        select(books).forEach { (localId, value) ->
            val syncId = identity.syncBook(localId)
            if (value.int("inBookshelf") == 0 && "book/$syncId" in tombstones) return@forEach
            result["book/$syncId"] = LocalCloudRecord(value)
            progress(localId, identity)?.let { result["progress/$syncId"] = it }
        }
        tables.forEach { table ->
            select(table).forEach { (localId, value) ->
                val key = if (table.id == "bookId") identity.syncBook(localId) else localId
                val portable = transform(value, identity, outward = true)
                result["${table.kind}/$key"] = LocalCloudRecord(portable, portable.long("updatedAt") ?: 0)
            }
        }
        return result
    }

    suspend fun apply(items: List<CloudRecord>) {
        val identity = identities()
        val sorted = items.sortedBy { order.indexOf(it.key.substringBefore('/')).takeIf { index -> index >= 0 } ?: Int.MAX_VALUE }
        for (item in sorted) {
            val kind = item.key.substringBefore('/')
            val id = item.key.substringAfter('/')
            val value = item.value
            when (kind) {
                "book" -> {
                    val localId = identity.localBook(id)
                    if (value == null) {
                        db.execSQL("UPDATE books SET inBookshelf=0, bookshelfAddedAt=NULL, lastReadAt=0 WHERE id=?", arrayOf(localId))
                    } else {
                        upsert(books, localId, value, mapOf(
                            "sourcePath" to JsonPrimitive(if (id.startsWith("sf:"))
                                "https://book.sfacg.com/Novel/${id.removePrefix("sf:")}/" else ""),
                            "currentReadingChapterIndex" to JsonPrimitive(0),
                            "readingProgressPercent" to JsonPrimitive(0),
                            "lastReadAt" to JsonPrimitive(0)
                        ))
                        dao.identify(CloudBookIdentityRow(localId, id))
                        identity.bookIds[localId] = id
                    }
                }
                "progress" -> if (value != null) applyProgress(identity.localBook(id), value, identity)
                else -> {
                    val table = tables.firstOrNull { it.kind == kind } ?: continue
                    val localId = if (table.id == "bookId") identity.localBook(id) else id
                    if (value == null) {
                        db.execSQL("DELETE FROM ${table.name} WHERE ${table.id}=? AND (${table.filter})", arrayOf(localId))
                    } else {
                        val extra = when (kind) {
                            "bookmark" -> mapOf("excerpt" to JsonPrimitive(""), "scrollOffset" to JsonPrimitive(0))
                            "chapter" -> mapOf("downloaded" to JsonPrimitive(0), "isPaid" to JsonPrimitive(0), "fetchError" to JsonPrimitive(""))
                            "project" -> {
                                val defaults = CreationProjectEntity(id = localId)
                                mapOf(
                                    "conversationSummary" to JsonPrimitive(defaults.conversationSummary),
                                    "contextWindowMessages" to JsonPrimitive(defaults.contextWindowMessages)
                                )
                            }
                            else -> emptyMap()
                        }
                        upsert(table, localId, transform(value, identity, outward = false), extra)
                    }
                }
            }
        }
    }

    private fun select(table: Table): List<Pair<String, JsonObject>> =
        db.query("SELECT ${table.id},${table.fields.joinToString(",")} FROM ${table.name} WHERE ${table.filter}").use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    val fields = table.fields.mapIndexed { index, name -> name to rows.primitive(index + 1) }.toMap()
                    add(rows.getString(0) to JsonObject(fields))
                }
            }
        }

    private suspend fun identities(): Identity {
        val bookIds = dao.identities().associate { it.localId to it.syncId }.toMutableMap()
        val unknown = db.query("SELECT id,sourceType FROM books WHERE id NOT IN (SELECT localId FROM cloud_book_identity)").use { rows ->
            buildList { while (rows.moveToNext()) add(rows.getString(0) to rows.getString(1)) }
        }
        for ((id, source) in unknown) {
            val syncId = if (source.startsWith("LOCAL_") && !id.startsWith("file:")) {
                db.query("SELECT content FROM chapters WHERE bookId=? AND originType='ORIGINAL' ORDER BY chapterIndex,id", arrayOf(id)).use { rows ->
                    cloudFileId(generateSequence { if (rows.moveToNext()) rows.getString(0) else null })
                } ?: id
            } else id
            if (syncId != id || !source.startsWith("LOCAL_") || id.startsWith("file:")) {
                dao.identify(CloudBookIdentityRow(id, syncId))
                bookIds[id] = syncId
            }
        }
        return Identity(bookIds)
    }

    private inner class Identity(val bookIds: MutableMap<String, String>) {
        fun syncBook(id: String) = bookIds[id] ?: id
        fun localBook(id: String) = bookIds.entries.firstOrNull { it.value == id }?.key ?: id

        fun syncChapter(id: String): String = db.query(
            "SELECT bookId,chapterIndex FROM chapters WHERE id=? AND originType='ORIGINAL' AND remoteId IS NULL",
            arrayOf(id)
        ).use { rows ->
            if (!rows.moveToFirst()) return@use id
            val book = syncBook(rows.getString(0))
            if (book.startsWith("file:")) cloudOriginalChapterId(book, rows.getInt(1)) else id
        }

        fun localChapter(id: String): String {
            if (!id.startsWith("file:")) return id
            val index = id.substringAfterLast(":original:", "").toIntOrNull() ?: return id
            val book = localBook(id.substringBeforeLast(":original:"))
            return db.query(
                "SELECT id FROM chapters WHERE bookId=? AND chapterIndex=? AND originType='ORIGINAL' LIMIT 1",
                arrayOf<Any>(book, index)
            ).use { if (it.moveToFirst()) it.getString(0) else cloudOriginalChapterId(book, index) }
        }
    }

    private fun transform(value: JsonObject, identity: Identity, outward: Boolean): JsonObject = JsonObject(
        value.mapValues { (name, element) ->
            val id = (element as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapValues element
            when (name) {
                "bookId", "linkedBookId", "sourceBookId" -> JsonPrimitive(if (outward) identity.syncBook(id) else identity.localBook(id))
                "chapterId", "parentChapterId", "anchorChapterId" -> JsonPrimitive(if (outward) identity.syncChapter(id) else identity.localChapter(id))
                else -> element
            }
        }
    )

    private fun progress(localId: String, ids: Identity): LocalCloudRecord? = db.query(
        """SELECT b.currentReadingChapterIndex,b.readingProgressPercent,b.lastReadAt,
            (SELECT c.id FROM chapters c WHERE c.bookId=b.id AND c.chapterIndex=b.currentReadingChapterIndex LIMIT 1)
            FROM books b WHERE b.id=? AND b.lastReadAt>0""", arrayOf(localId)
    ).use { rows ->
        if (!rows.moveToFirst()) return@use null
        val index = rows.getInt(0)
        val stamp = rows.getLong(2)
        val localChapter = rows.getString(3) ?: cloudOriginalChapterId(localId, index)
        val anchor = reading.getChapterAnchor(localChapter)
        LocalCloudRecord(JsonObject(mapOf(
            "chapter" to JsonPrimitive(ids.syncChapter(localChapter)),
            "index" to JsonPrimitive(index), "percent" to JsonPrimitive(rows.getDouble(1)),
            "readAt" to JsonPrimitive(stamp), "paragraph" to JsonPrimitive(anchor.paragraph.coerceAtLeast(0)),
            "character" to JsonPrimitive(anchor.character.coerceAtLeast(0))
        )), stamp)
    }

    private fun applyProgress(bookId: String, value: JsonObject, ids: Identity) {
        val index = value.int("index")?.coerceAtLeast(0) ?: return
        val stamp = value.long("readAt")?.coerceAtLeast(0) ?: return
        val chapterId = value.text("chapter")?.let(ids::localChapter) ?: cloudOriginalChapterId(bookId, index)
        val actualIndex = db.query("SELECT chapterIndex FROM chapters WHERE id=? AND bookId=?", arrayOf(chapterId,bookId))
            .use { if (it.moveToFirst()) it.getInt(0) else index }
        val percent = value.text("percent")?.toDoubleOrNull()?.takeIf(Double::isFinite)?.coerceIn(0.0, 100.0) ?: 0.0
        db.execSQL("UPDATE books SET currentReadingChapterIndex=?, readingProgressPercent=?, lastReadAt=? WHERE id=?",
            arrayOf<Any>(actualIndex, percent, stamp, bookId))
        reading.restoreSyncedAnchor(bookId, chapterId, actualIndex, value.int("paragraph")?.coerceAtLeast(0) ?: 0,
            value.int("character")?.coerceAtLeast(0) ?: 0)
    }

    private fun upsert(table: Table, id: String, value: JsonObject, insertOnly: Map<String, JsonPrimitive> = emptyMap()) {
        require(table.fields.all(value::containsKey)) { "云端记录缺少必要字段" }
        val positional = table.fields.map { column -> value.getValue(column).asSqlValue() }
        val columns = listOf(table.id) + table.fields + insertOnly.keys
        db.execSQL("INSERT OR IGNORE INTO ${table.name} (${columns.joinToString(",")}) VALUES (${columns.joinToString(",") { "?" }})",
            (listOf(id) + positional + insertOnly.values.map { it.asSqlValue() }).toTypedArray())
        db.execSQL("UPDATE ${table.name} SET ${table.fields.joinToString(",") { "$it=?" }} WHERE ${table.id}=?",
            (positional + id).toTypedArray())
    }

    private fun Cursor.primitive(index: Int) = when (getType(index)) {
        Cursor.FIELD_TYPE_INTEGER -> JsonPrimitive(getLong(index))
        Cursor.FIELD_TYPE_FLOAT -> JsonPrimitive(getDouble(index))
        Cursor.FIELD_TYPE_STRING -> JsonPrimitive(getString(index))
        else -> JsonNull
    }

    private fun kotlinx.serialization.json.JsonElement.asSqlValue(): Any? {
        require(this is JsonPrimitive)
        if (this is JsonNull) return null
        if (isString) return content
        return longOrNull ?: content.toDoubleOrNull()?.takeIf(Double::isFinite) ?: error("云端字段格式错误")
    }

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.int(key: String) = (this[key] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.long(key: String) = (this[key] as? JsonPrimitive)?.longOrNull

    private class Table(val kind: String, val name: String, val id: String, fields: String, val filter: String = "1=1") {
        val fields = fields.split(' ')
    }
}
