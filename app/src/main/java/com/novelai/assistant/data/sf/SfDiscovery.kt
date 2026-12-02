package com.novelai.assistant.data.sf

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.jsoup.Jsoup

data class SfBookList(
    val id: String,
    val title: String,
    val summary: String,
    val author: String,
    val totalBooks: Int,
    val books: List<SfSearchResult>,
    val markCount: Int = 0,
    val recommendCount: Int = 0
)

data class SfBookListEntry(
    val book: SfSearchResult,
    val note: String = "",
    val recommendCount: Int = 0
)

data class SfBookListPage(
    val entries: List<SfBookListEntry>,
    val rawCount: Int
)

data class SfBookListDetail(
    val id: String,
    val title: String,
    val summary: String,
    val author: String,
    val authorAvatar: String? = null,
    val totalBooks: Int = 0,
    val markCount: Int = 0,
    val recommendCount: Int = 0,
    val lastUpdateTime: String = "",
    val entries: List<SfBookListEntry> = emptyList()
)

internal object SfDiscoveryParser {
    fun recommendations(data: JsonElement): List<SfSearchResult> {
        val entries = (data as? JsonObject)?.let { it["newPush"] ?: it["newpush"] } as? JsonArray
            ?: throw SfException(SfFailureKind.INVALID, "新书推荐返回格式已变化")
        return entries.mapNotNull { entry ->
            val obj = entry as? JsonObject ?: return@mapNotNull null
            SfProtocol.parseSearchResult((obj["novel"] as? JsonObject) ?: obj)
        }.distinctBy { it.id }
    }

    fun bookLists(data: JsonElement): List<SfBookList> {
        val entries = (data as? JsonObject)?.get("items") as? JsonArray
            ?: throw SfException(SfFailureKind.INVALID, "相关书单返回格式已变化")
        return entries.mapNotNull { entry ->
            val item = entry as? JsonObject ?: return@mapNotNull null
            val id = item.text("bookListID").ifBlank { item.text("bookListId") }
            if (!id.matches(Regex("\\d+"))) return@mapNotNull null
            val books = item.array("novels")
                .mapNotNull { (it as? JsonObject)?.let(SfProtocol::parseSearchResult) }
                .distinctBy { it.id }
            SfBookList(
                id = id,
                title = item.text("title").ifBlank { "未命名书单" },
                summary = Jsoup.parse(item.text("summary")).text(),
                author = item.obj("user").text("nickName"),
                totalBooks = (item.text("novelNum").toIntOrNull() ?: books.size).coerceAtLeast(books.size),
                books = books,
                markCount = item.text("markNum").toIntOrNull() ?: 0,
                recommendCount = item.text("recommendNum").toIntOrNull() ?: 0
            )
        }.distinctBy { it.id }
    }

    fun bookListDetail(expectedId: String, data: JsonElement): SfBookListDetail {
        val item = data as? JsonObject
            ?: throw SfException(SfFailureKind.INVALID, "书单详情返回格式已变化")
        if (item.isEmpty()) {
            throw SfException(SfFailureKind.INVALID, "书单详情返回内容为空")
        }
        val rawId = item.text("bookListID").ifBlank { item.text("bookListId") }
        if (rawId.isBlank() || !rawId.matches(Regex("\\d+")) || rawId != expectedId) {
            throw SfException(SfFailureKind.INVALID, "书单详情编号缺失或不匹配")
        }
        val user = item.obj("user").let { u ->
            if (u.isNotEmpty()) u else item.obj("expand").obj("user")
        }
        val embeddedNovels = (item["novels"] as? JsonArray ?: item.obj("expand")["novels"] as? JsonArray)
            .orEmpty()
            .mapNotNull { (it as? JsonObject)?.let(SfProtocol::parseSearchResult) }
            .distinctBy { it.id }
            .map { SfBookListEntry(book = it) }
        val total = (item.text("novelNum").toIntOrNull() ?: embeddedNovels.size)
            .coerceAtLeast(embeddedNovels.size)
        val avatar = sanitizeHttpUrl(
            user.text("avatar").ifBlank { user.obj("expand").text("avatar") }
        )
        val lastUpdate = item.text("lastUpdateDateTime")
            .ifBlank { item.text("createDateTime") }
            .replace('T', ' ')
            .substringBefore('.')
        return SfBookListDetail(
            id = rawId,
            title = item.text("title").ifBlank { "未命名书单" },
            summary = cleanMultilineText(item.text("summary")),
            author = user.text("nickName").ifBlank { "菠萝包书单主" },
            authorAvatar = avatar,
            totalBooks = total,
            markCount = item.text("markNum").toIntOrNull() ?: 0,
            recommendCount = item.text("recommendNum").toIntOrNull() ?: 0,
            lastUpdateTime = lastUpdate,
            entries = embeddedNovels
        )
    }

    internal fun sanitizeHttpUrl(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase()
        return if (lower.startsWith("https://") || lower.startsWith("http://")) trimmed else null
    }

    fun bookListPage(data: JsonElement): SfBookListPage {
        val rawItems = when (data) {
            is JsonArray -> data
            is JsonObject -> data["items"] as? JsonArray
                ?: data["novels"] as? JsonArray
                ?: throw SfException(SfFailureKind.INVALID, "书单作品列表格式已变化")
            else -> throw SfException(SfFailureKind.INVALID, "书单作品列表格式已变化")
        }
        val entries = rawItems.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val novelObj = (obj["novels"] as? JsonObject)
                ?: (obj["novel"] as? JsonObject)
                ?: obj
            val parsedBook = SfProtocol.parseSearchResult(novelObj)
                ?: obj.text("novelID").takeIf { it.matches(Regex("\\d+")) }?.let { fallbackId ->
                    SfSearchResult(
                        id = fallbackId,
                        title = obj.text("novelName").ifBlank { "作品 #$fallbackId" },
                        author = obj.text("authorName"),
                        cover = null
                    )
                }
                ?: return@mapNotNull null
            val note = cleanMultilineText(obj.text("summary"))
            val recommend = obj.text("recommendNum").toIntOrNull() ?: 0
            SfBookListEntry(book = parsedBook, note = note, recommendCount = recommend)
        }.distinctBy { it.book.id }
        if (rawItems.isNotEmpty() && entries.isEmpty()) {
            throw SfException(SfFailureKind.INVALID, "书单作品条目均无法解析")
        }
        return SfBookListPage(entries = entries, rawCount = rawItems.size)
    }

    fun bookListEntries(data: JsonElement): List<SfBookListEntry> = bookListPage(data).entries

    fun hotSearchWords(data: JsonElement): List<String> {
        val items = when (data) {
            is JsonArray -> data
            is JsonObject -> data.array("hotwords")
                .ifEmpty { data.array("words") }
                .ifEmpty { data.array("items") }
            else -> emptyList()
        }
        return items.mapNotNull { element ->
            when (element) {
                is JsonPrimitive -> element.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                is JsonObject -> element.text("word")
                    .ifBlank { element.text("keyword") }
                    .ifBlank { element.text("name") }
                    .trim()
                    .takeIf { it.isNotEmpty() }
                else -> null
            }
        }.distinctBy { it.lowercase() }
    }

    private fun cleanMultilineText(raw: String): String {
        if (raw.isBlank()) return ""
        return Jsoup.parse(
            raw.replace(Regex("<br\\s*/?>|</p>", RegexOption.IGNORE_CASE), "\n")
        ).wholeText()
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }
}
