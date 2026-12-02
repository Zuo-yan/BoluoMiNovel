package com.novelai.assistant.data.sf

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import org.jsoup.Jsoup
import org.jsoup.nodes.TextNode
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalQueries

internal fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
internal fun JsonObject.obj(key: String): JsonObject = get(key) as? JsonObject ?: JsonObject(emptyMap())
internal fun JsonObject.array(key: String): List<JsonElement> = (get(key) as? JsonArray).orEmpty()
internal fun JsonObject.flag(key: String): Boolean = text(key) == "true" || text(key) == "1"

object SfProtocol {
    // The legacy SF App protocol currently rejects unregistered random IDs (401 / 507).
    // This is the compatibility identifier used by the referenced client, not a hardware identifier.
    const val COMPATIBLE_DEVICE = "910D166A-736E-3231-8B21-8D12DFD75F16"

    private data class BookCoreMeta(
        val title: String,
        val author: String,
        val cover: String?,
        val intro: String,
        val tags: List<String>,
        val point: Float,
        val markCount: Long,
        val viewTimes: Long
    )

    private data class CommentAuthor(
        val displayName: String,
        val avatar: String?,
        val roleName: String
    )

    fun signature(nonce: String, timestamp: Long, device: String): String {
        val repeat = nonce.repeat(4)
        val lengths = listOf(13, 16, 36, 36)
        val mix = lengths.mapIndexed { i, n -> repeat.substring(repeat[i + 1].code % 36).take(n) }.joinToString("")
        val auth = "$timestamp" + "lPQDb9AKO7\$LjkPG" + device + nonce
        require(mix.length == 101 && auth.length >= 101)
        val value = mix.mapIndexed { i, c -> ((c.code + auth[i].code) shr 1).toChar() }.joinToString("")
        val reordered = value.substring(65) + value.substring(0, 13) + value.substring(29, 65) + value.substring(13, 29)
        val normalized = reordered.map { c ->
            val n = c.code
            when {
                n < 48 -> if (n + 19 in 58..64) '9' else (n + 19).toChar()
                n in 58..64 || n in 91..96 -> (n + 19).toChar()
                else -> c
            }
        }.joinToString("")
        return MessageDigest.getInstance("MD5").digest(normalized.toByteArray()).joinToString("") { "%02X".format(it) }
    }

    fun loginCookie(headers: List<String>): String {
        val combined = headers.joinToString(", ")
        return listOf(".SFCommunity", "session_APP").joinToString("; ") { name ->
            val match = Regex("(?:^|[,;]\\s*)${Regex.escape(name)}=([^;,\\s]+)").find(combined)
                ?: throw SfException(SfFailureKind.INVALID, "登录未返回完整的 App 会话，请稍后重试")
            "$name=${match.groupValues[1]}"
        }
    }

    fun account(data: JsonObject): SfAccount {
        val id = data.text("accountId").ifBlank { data.text("userId") }.ifBlank { data.text("id") }
        if (id.isBlank()) throw SfException(SfFailureKind.INVALID, "账号验证返回格式已变化")
        val vip = data.text("vipLevel").toIntOrNull() ?: data.obj("expand").text("vipLevel").toIntOrNull() ?: 0
        val avatar = data.text("avatar").ifBlank { data.obj("expand").text("avatar") }.takeIf { it.isNotBlank() }
        return SfAccount(
            id,
            data.text("nickName").ifBlank { data.text("nickname") }.ifBlank { data.text("userName") }.ifBlank { "菠萝包读者" },
            vip,
            avatar
        )
    }

    fun shelfBook(data: JsonObject, shelf: String): SfShelfBook? {
        val book = (data["novel"] as? JsonObject) ?: data
        val id = book.text("novelId")
        if (!id.matches(Regex("\\d+"))) return null
        return SfShelfBook(
            id,
            book.text("novelName").ifBlank { "未命名作品" },
            book.text("authorName"),
            book.text("novelCover").ifBlank { book.obj("expand").text("bigNovelCover") }.takeIf { it.isNotBlank() },
            shelf,
            parseShelfMarkTime(data.text("markDateTime").ifBlank { book.text("markDateTime") })
        )
    }

    private fun parseShelfMarkTime(value: String): Long? = runCatching {
        val timestamp = DateTimeFormatter.ISO_DATE_TIME.parse(value.trim().replace(' ', 'T'))
        val offset = timestamp.query(TemporalQueries.offset()) ?: ZoneOffset.ofHours(8)
        LocalDateTime.from(timestamp).toInstant(offset).toEpochMilli().takeIf { it > 0 }
    }.getOrNull()

    fun content(data: JsonObject, paid: Boolean = true, decode: (String) -> String): String {
        if ((paid && listOf("isPurchased", "isBuy").any {
                data.text(it) == "false" || data.obj("expand").text(it) == "false"
            }) || data.flag("isPreview") || data.obj("expand").flag("isPreview")
        ) {
            throw SfException(SfFailureKind.UNPURCHASED, "本章未购买或只返回试读内容，请在官方 App 确认订阅")
        }
        val raw = data.text("content") + data.obj("expand").text("content")
        if (raw.isBlank()) throw SfException(SfFailureKind.UNPURCHASED, "未取得完整正文，请在官方 App 确认本章已购买")
        val text = normalizeSfParagraphRows(decode(raw))
        if (text.isBlank() || Regex("^(请先登录|登录后阅读|购买本章|订阅本章)").containsMatchIn(text)) {
            throw SfException(SfFailureKind.UNPURCHASED, "本章没有可阅读正文，请确认订阅权限")
        }
        val authorNote = extractAuthorNote(data)
        if (authorNote.isBlank() || text.contains("$AUTHOR_NOTE_HEADER\n$authorNote")) {
            return text
        }
        return "$text\n\n$AUTHOR_NOTE_HEADER\n$authorNote"
    }

    const val AUTHOR_NOTE_HEADER = "【作者的话】"

    /**
     * Extracts optional end-of-chapter author commentary (`expand.authorTalk` / `authorSay` / `notes`).
     * Cleans each candidate as plain text (stripping external `<img>` tags so untrusted author notes
     * cannot inject reader illustration markers) and returns the first non-blank result.
     * Appended after the chapter body so 0-based `tsukkomi.row` paragraph indices stay intact.
     */
    fun extractAuthorNote(data: JsonObject): String {
        val expand = data.obj("expand")
        return sequenceOf(
            expand.text("authorTalk"),
            data.text("authorTalk"),
            expand.text("authorSay"),
            data.text("authorSay"),
            expand.text("notes"),
            data.text("notes")
        ).map(::cleanPlainAuthorNote)
            .firstOrNull { it.isNotBlank() }
            .orEmpty()
    }

    private val bbcodeImageRegex = Regex(
        """\[img(?:=[^\]]*)?][\s\S]*?\[/img]""",
        RegexOption.IGNORE_CASE
    )

    private fun cleanPlainAuthorNote(raw: String): String {
        if (raw.isBlank()) return ""
        val withoutBbImg = bbcodeImageRegex.replace(raw, "")
        val document = Jsoup.parse(
            withoutBbImg.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
                .replace(Regex("</p\\s*>", RegexOption.IGNORE_CASE), "\n")
        )
        document.select("img").remove()
        return document.wholeText()
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    /**
     * The App returns one server paragraph row per newline. Markdown-style
     * paragraph breaks were doubling those rows and shifting `tsukkomi.row`.
     */
    fun normalizeSfParagraphRows(html: String): String =
        Jsoup.parse(
            html.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
                .replace(Regex("</p\\s*>", RegexOption.IGNORE_CASE), "\n")
        ).also { document ->
            document.select("img[src]").forEach { image ->
                image.replaceWith(TextNode("[img]${image.attr("src")}[/img]"))
            }
        }.wholeText().replace("\r\n", "\n").replace('\r', '\n').trim()

    /**
     * Chapter responses expose an `expand.tsukkomi` summary with row/count.
     * This is the only field that ties comments to paragraph positions; the
     * paged comment endpoint itself does not provide a reliable row mapping.
     */
    fun paragraphCommentSummaries(data: JsonObject): List<SfParagraphCommentSummary> {
        val expand = data.obj("expand")
        val items = when (val value = expand["tsukkomi"]) {
            is JsonArray -> value
            is JsonObject -> value.array("items")
            else -> emptyList()
        }
        return items.mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            val row = item.text("row").toIntOrNull() ?: item.text("paraIndex").toIntOrNull()
            val count = item.text("count").toIntOrNull() ?: item.text("tsukkomiCount").toIntOrNull()
            if (row == null || row < 0 || count == null || count <= 0) null
            else SfParagraphCommentSummary(row, count)
        }.groupBy { it.row }.map { (row, grouped) ->
            // If the server supplies multiple entries for one row, use the
            // largest count instead of summing and inventing duplicate totals.
            SfParagraphCommentSummary(row, grouped.maxOf { it.count })
        }.sortedBy { it.row }
    }

    fun chapterContentAndCommentSummaries(
        data: JsonObject,
        paid: Boolean,
        decode: (String) -> String
    ): Pair<String, List<SfParagraphCommentSummary>> =
        content(data, paid, decode) to paragraphCommentSummaries(data)

    private fun extractBookTags(obj: JsonObject, exp: JsonObject): List<String> =
        (exp["sysTags"] as? JsonArray ?: obj["sysTags"] as? JsonArray
            ?: exp["tags"] as? JsonArray ?: obj["tags"] as? JsonArray)
            ?.mapNotNull {
                (it as? JsonObject)?.text("tagName")?.takeIf { t -> t.isNotBlank() }
                    ?: (it as? JsonPrimitive)?.contentOrNull?.takeIf { t -> t.isNotBlank() }
            }
            ?: emptyList()

    private fun extractBookCore(obj: JsonObject, exp: JsonObject = obj.obj("expand")): BookCoreMeta =
        BookCoreMeta(
            title = obj.text("novelName").ifBlank { obj.text("name") }.ifBlank { "未命名作品" },
            author = obj.text("authorName").ifBlank { obj.text("author") },
            cover = exp.text("bigNovelCover").ifBlank { obj.text("novelCover") }.takeIf { it.isNotBlank() },
            intro = exp.text("intro").ifBlank { obj.text("intro") },
            tags = extractBookTags(obj, exp),
            point = obj.text("point").toFloatOrNull() ?: exp.text("point").toFloatOrNull() ?: 0f,
            markCount = obj.text("markCount").toLongOrNull() ?: exp.text("markCount").toLongOrNull() ?: 0L,
            viewTimes = obj.text("viewTimes").toLongOrNull() ?: exp.text("viewTimes").toLongOrNull() ?: 0L
        )

    fun parseSearchResult(obj: JsonObject): SfSearchResult? {
        val id = obj.text("novelId").ifBlank { obj.text("id") }
        if (!id.matches(Regex("\\d+"))) return null
        val exp = obj.obj("expand")
        val core = extractBookCore(obj, exp)
        val charCount = obj.text("charCount").toLongOrNull() ?: exp.text("charCount").toLongOrNull() ?: 0L
        val isFinish = when {
            obj.text("isFinish").isNotBlank() -> obj.flag("isFinish")
            exp.text("isFinish").isNotBlank() -> exp.flag("isFinish")
            else -> null
        }
        return SfSearchResult(
            id = id,
            title = core.title,
            author = core.author,
            cover = core.cover,
            intro = core.intro,
            tags = core.tags,
            point = core.point,
            markCount = core.markCount,
            viewTimes = core.viewTimes,
            charCount = charCount,
            isFinish = isFinish
        )
    }

    fun parseSearchResults(data: JsonElement): List<SfSearchResult> {
        val list = if (data is JsonArray) data else (data as? JsonObject)?.array("novels") ?: emptyList()
        return list.mapNotNull { (it as? JsonObject)?.let(::parseSearchResult) }
    }

    fun parseBookDetail(id: String, meta: JsonObject): SfBookDetail {
        val exp = meta.obj("expand")
        val core = extractBookCore(meta, exp)
        val typeName = meta.text("typeName").ifBlank { exp.text("typeName") }
        val isFinish = meta.flag("isFinish") || meta.text("isFinish") == "1"
        val charCount = meta.text("charCount").toLongOrNull() ?: exp.text("charCount").toLongOrNull() ?: 0L
        val favCount = exp.text("fav").toLongOrNull() ?: meta.text("fav").toLongOrNull() ?: 0L
        val ticketCount = exp.text("ticket").toIntOrNull()
            ?: exp.text("ticketForMonth").toIntOrNull()
            ?: meta.text("ticket").toIntOrNull()
            ?: 0
        val lastUpdateTime = meta.text("lastUpdateTime").ifBlank { meta.text("signStatus") }
        val latestChapterTitle = meta.text("latestChapTitle").ifBlank { exp.text("latestChapTitle") }
        val authorId = sequenceOf(
            meta.text("authorId"),
            meta.text("accountId"),
            exp.obj("authorInfo").text("accountId"),
            exp.obj("author").text("accountId"),
            exp.text("authorId")
        ).firstOrNull { it.matches(Regex("\\d+")) }
        return SfBookDetail(
            id = id,
            title = core.title,
            author = core.author,
            cover = core.cover,
            intro = core.intro,
            tags = core.tags,
            typeName = typeName,
            isFinish = isFinish,
            charCount = charCount,
            markCount = core.markCount,
            viewTimes = core.viewTimes,
            favCount = favCount,
            ticketCount = ticketCount,
            point = core.point,
            lastUpdateTime = lastUpdateTime,
            latestChapterTitle = latestChapterTitle,
            authorId = authorId
        )
    }

    private fun extractCommentAuthor(obj: JsonObject, includeReplyUser: Boolean = false): CommentAuthor {
        val user = (if (includeReplyUser) obj["replyUser"] as? JsonObject else null)
            ?: obj["postUser"] as? JsonObject
            ?: obj["user"] as? JsonObject
            ?: obj.obj("expand")["user"] as? JsonObject
        val displayName = user?.text("nickName").orEmpty()
            .ifBlank { obj.text("displayName") }
            .ifBlank { "菠萝包读者" }
        val avatar = user?.text("avatar").orEmpty()
            .ifBlank { user?.obj("expand")?.text("avatar").orEmpty() }
            .ifBlank { obj.text("avatar") }
            .takeIf { it.isNotBlank() }
        val roleName = obj.text("roleName").ifBlank { obj.text("title") }
        return CommentAuthor(displayName, avatar, roleName)
    }

    private fun formatSfTimestamp(vararg candidates: String): String =
        candidates.firstOrNull { it.isNotBlank() }.orEmpty()
            .replace("T", " ")
            .substringBefore('.')

    fun parseParagraphComments(data: JsonElement): List<SfParagraphComment> {
        val list = when (data) {
            is JsonArray -> data
            is JsonObject -> data.array("tsukkomis")
                .ifEmpty { data.array("items") }
            else -> throw SfException(SfFailureKind.INVALID, "章节间贴返回格式已变化")
        }
        if (list.any { it !is JsonObject }) throw SfException(SfFailureKind.INVALID, "章节间贴条目格式已变化")
        return list.map { item ->
            val obj = item.jsonObject
            val id = obj.text("tsukkomiId").ifBlank { obj.text("id") }
            val content = obj.text("content").ifBlank { obj.text("text") }.let(::plainComment)
            if (!id.matches(Regex("\\d+")) || content.isBlank()) {
                throw SfException(SfFailureKind.INVALID, "章节间贴条目缺少编号或正文")
            }
            val author = extractCommentAuthor(obj, includeReplyUser = false)
            val row = obj.text("row").toIntOrNull()
                ?: obj.text("paraIndex").toIntOrNull()
                ?: obj.text("paragraphIndex").toIntOrNull()
                ?: obj.text("chapParaIndex").toIntOrNull()
                ?: 0
            SfParagraphComment(
                id = id,
                row = row,
                displayName = author.displayName,
                avatar = author.avatar,
                content = content,
                createTime = formatSfTimestamp(obj.text("postDate"), obj.text("createTime")),
                favCount = obj.text("favNum").toIntOrNull()
                    ?: obj.text("favCount").toIntOrNull()
                    ?: obj.text("likeCount").toIntOrNull()
                    ?: 0,
                replyNum = obj.text("replyNum").toIntOrNull() ?: 0,
                roleName = author.roleName,
                replies = parseParagraphReplies(obj)
            )
        }
    }

    fun parseParagraphReplies(comment: JsonObject): List<SfParagraphReply> {
        val candidates = sequenceOf(
            comment.obj("expand")["replys"],
            comment["replys"],
            comment["replies"],
            comment["replyInfos"],
            comment["replyInfo"]
        )
        val items = candidates
            .filterIsInstance<JsonArray>()
            .firstOrNull()
            ?: return emptyList()
        return items.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val id = obj.text("replyId").ifBlank { obj.text("tsukkomiReplyId") }
                .ifBlank { obj.text("id") }
            val content = obj.text("content").ifBlank { obj.text("replyContent") }
                .let(::plainComment)
            if (id.isBlank() || content.isBlank()) return@mapNotNull null
            val author = extractCommentAuthor(obj, includeReplyUser = true)
            SfParagraphReply(
                id = id,
                displayName = author.displayName,
                avatar = author.avatar,
                content = content,
                createTime = formatSfTimestamp(
                    obj.text("replyDate"),
                    obj.text("postDate"),
                    obj.text("createTime")
                ),
                roleName = author.roleName
            )
        }.distinctBy { it.id }
    }

    fun parseNovelComments(data: JsonElement, kind: SfReviewKind = SfReviewKind.SHORT): List<SfComment> {
        val list = when (data) {
            is JsonArray -> data
            is JsonObject -> data.array("cmts")
                .ifEmpty { data.array("comments") }
                .ifEmpty { data.array("items") }
            else -> emptyList()
        }
        return list.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val id = obj.text("commentId")
            val name = obj.text("displayName").ifBlank { "菠萝包读者" }
            val avatar = obj.text("avatar").takeIf { it.isNotBlank() }
            val raw = obj.text("content")
            val content = (if (kind == SfReviewKind.LONG) plainComment(raw) else raw)
                .ifBlank { return@mapNotNull null }
            val title = if (kind == SfReviewKind.LONG) Jsoup.parse(obj.text("title")).text().ifBlank { null } else null
            val time = formatSfTimestamp(obj.text("createTime"))
            val fav = obj.text("favCount").toIntOrNull() ?: 0
            val reply = obj.text("replyNum").toIntOrNull() ?: 0
            val vip = obj.text("vipLevel").toIntOrNull() ?: 0
            val stick = obj.flag("isStick")
            SfComment(
                id.ifBlank { "${obj.text("accountId")}:${obj.text("createTime")}" },
                name, avatar, content, time, fav, reply, vip, stick, title
            )
        }
    }

    private fun plainComment(raw: String): String =
        Jsoup.parse(
            raw.replace(Regex("\\[em:sfgirl:\\d+]", RegexOption.IGNORE_CASE), "[表情]")
                .replace(Regex("<br\\s*/?>|</p>", RegexOption.IGNORE_CASE), "\n")
        ).wholeText().trim()

    private fun parseSfTimestampMillis(value: String): Long? {
        val raw = value.trim()
        if (raw.isBlank()) return null
        raw.toLongOrNull()?.let { numeric ->
            return when {
                numeric <= 0L -> null
                numeric < 10_000_000_000L -> numeric * 1000L
                else -> numeric
            }
        }
        parseShelfMarkTime(raw)?.let { return it }
        return runCatching {
            LocalDate.parse(raw.take(10), DateTimeFormatter.ISO_LOCAL_DATE)
                .atTime(23, 59, 59)
                .toInstant(ZoneOffset.ofHours(8))
                .toEpochMilli()
        }.getOrNull()
    }

    private fun JsonObject.firstInt(vararg keys: String): Int? =
        keys.firstNotNullOfOrNull { k -> text(k).toDoubleOrNull()?.toInt() }

    private fun JsonObject.extractArray(vararg keys: String): List<JsonElement>? {
        for (key in keys) {
            val arr = get(key) as? JsonArray
            if (arr != null) return arr
        }
        return null
    }

    fun parsePostedParagraphComment(
        data: JsonElement,
        fallbackRow: Int,
        fallbackContent: String,
        fallbackAccount: SfAccount? = null,
        nowMs: Long = System.currentTimeMillis()
    ): SfParagraphComment {
        val root = data as? JsonObject
        val obj = root?.let {
            (it["tsukkomi"] as? JsonObject) ?: (it["item"] as? JsonObject) ?: it
        }
        val id = obj?.text("tsukkomiId")?.ifBlank { obj.text("id") }
            ?.takeIf { it.matches(Regex("\\d+")) }
            ?: "local-$nowMs"
        val row = obj?.firstInt("row", "paraIndex", "paragraphIndex", "chapParaIndex") ?: fallbackRow
        val content = obj?.text("content")?.ifBlank { obj.text("text") }?.let(::plainComment)
            ?.ifBlank { null }
            ?: fallbackContent.trim()
        val parsedAuthor = obj?.let { extractCommentAuthor(it, includeReplyUser = false) }
        val displayName = parsedAuthor?.displayName?.takeIf { it != "菠萝包读者" }
            ?: fallbackAccount?.name?.ifBlank { null }
            ?: "我"
        val avatar = parsedAuthor?.avatar ?: fallbackAccount?.avatar
        return SfParagraphComment(
            id = id,
            row = row.coerceAtLeast(0),
            displayName = displayName,
            avatar = avatar,
            content = content,
            createTime = formatSfTimestamp(obj?.text("postDate").orEmpty(), obj?.text("createTime").orEmpty())
                .ifBlank { "刚刚" },
            favCount = obj?.firstInt("favNum", "favCount", "likeCount") ?: 0,
            replyNum = obj?.firstInt("replyNum") ?: 0,
            roleName = parsedAuthor?.roleName.orEmpty(),
            replies = obj?.let(::parseParagraphReplies).orEmpty()
        )
    }

    fun parsePostedParagraphReply(
        data: JsonElement,
        fallbackContent: String,
        fallbackAccount: SfAccount? = null,
        nowMs: Long = System.currentTimeMillis()
    ): SfParagraphReply {
        val root = data as? JsonObject
        val obj = root?.let {
            (it["reply"] as? JsonObject) ?: (it["item"] as? JsonObject) ?: it
        }
        val id = obj?.text("replyId")?.ifBlank { obj.text("tsukkomiReplyId") }
            ?.ifBlank { obj.text("id") }
            ?.takeIf { it.isNotBlank() }
            ?: "local-reply-$nowMs"
        val content = obj?.text("content")?.ifBlank { obj.text("replyContent") }?.let(::plainComment)
            ?.ifBlank { null }
            ?: fallbackContent.trim()
        val parsedAuthor = obj?.let { extractCommentAuthor(it, includeReplyUser = true) }
        val displayName = parsedAuthor?.displayName?.takeIf { it != "菠萝包读者" }
            ?: fallbackAccount?.name?.ifBlank { null }
            ?: "我"
        val avatar = parsedAuthor?.avatar ?: fallbackAccount?.avatar
        return SfParagraphReply(
            id = id,
            displayName = displayName,
            avatar = avatar,
            content = content,
            createTime = formatSfTimestamp(
                obj?.text("replyDate").orEmpty(),
                obj?.text("postDate").orEmpty(),
                obj?.text("createTime").orEmpty()
            ).ifBlank { "刚刚" },
            roleName = parsedAuthor?.roleName.orEmpty()
        )
    }

    fun parsePostedNovelComment(
        data: JsonElement,
        fallbackContent: String,
        fallbackAccount: SfAccount? = null,
        nowMs: Long = System.currentTimeMillis()
    ): SfComment {
        val root = data as? JsonObject
        val obj = root?.let {
            (it["cmt"] as? JsonObject) ?: (it["comment"] as? JsonObject) ?: it
        }
        val id = obj?.text("commentId")?.ifBlank { obj.text("id") }
            ?.takeIf { it.isNotBlank() }
            ?: "local-cmt-$nowMs"
        val content = obj?.text("content")?.let(::plainComment)?.ifBlank { null }
            ?: fallbackContent.trim()
        val name = obj?.text("displayName")?.ifBlank { obj.obj("postUser").text("nickName") }
            ?.ifBlank { null }
            ?: fallbackAccount?.name?.ifBlank { null }
            ?: "我"
        val avatar = obj?.text("avatar")?.takeIf { it.isNotBlank() }
            ?: fallbackAccount?.avatar
        return SfComment(
            id = id,
            displayName = name,
            avatar = avatar,
            content = content,
            createTime = formatSfTimestamp(obj?.text("createTime").orEmpty(), obj?.text("postDate").orEmpty())
                .ifBlank { "刚刚" },
            favCount = obj?.firstInt("favCount", "favNum", "likeCount") ?: 0,
            replyNum = obj?.firstInt("replyNum") ?: 0,
            vipLevel = obj?.firstInt("vipLevel") ?: (fallbackAccount?.vipLevel ?: 0),
            isStick = obj?.flag("isStick") == true
        )
    }

    fun parseLikeCount(data: JsonElement): Int? = when (data) {
        is JsonPrimitive -> data.contentOrNull?.toIntOrNull()
        is JsonObject -> {
            val exp = data.obj("expand")
            data.firstInt("favNum", "favCount", "likeCount", "count", "num")
                ?: exp.firstInt("favNum", "favCount", "likeCount", "count")
        }
        else -> null
    }

    fun parsePurchasedBooks(data: JsonElement): List<SfPurchasedBook> {
        val list = when (data) {
            is JsonArray -> data
            is JsonObject -> data.extractArray("novels", "buyNovels", "items", "list", "records")
                ?: throw SfException(SfFailureKind.INVALID, "已购书籍清单返回格式已变化")
            else -> throw SfException(SfFailureKind.INVALID, "已购书籍清单返回格式已变化")
        }
        return list.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val novel = (obj["novel"] as? JsonObject) ?: obj
            val exp = novel.obj("expand")
            val id = novel.text("novelId").ifBlank { obj.text("novelId") }.ifBlank { novel.text("id") }
            if (!id.matches(Regex("\\d+"))) return@mapNotNull null
            val finishFlag = when {
                novel.text("isFinish").isNotBlank() -> novel.flag("isFinish")
                exp.text("isFinish").isNotBlank() -> exp.flag("isFinish")
                else -> null
            }
            val purchasedCount = obj.firstInt("buyChapCount", "buyCount", "purchasedCount", "chapCount")
                ?: novel.firstInt("buyChapCount", "buyCount")
            val totalChapters = novel.firstInt("totalChapCount", "chapNum", "totalChapters")
                ?: exp.firstInt("chapNum")
            val buyTime = formatSfTimestamp(
                obj.text("lastBuyTime"),
                obj.text("buyTime"),
                obj.text("buyDateTime"),
                novel.text("lastUpdateTime")
            )
            SfPurchasedBook(
                id = id,
                title = novel.text("novelName").ifBlank { novel.text("name") }.ifBlank { "未命名作品" },
                author = novel.text("authorName").ifBlank { exp.text("authorName") },
                cover = exp.text("bigNovelCover").ifBlank { novel.text("novelCover") }.takeIf { it.isNotBlank() },
                intro = exp.text("intro").ifBlank { novel.text("intro") },
                isFinish = finishFlag,
                purchasedChapterCount = purchasedCount,
                totalChapters = totalChapters,
                lastPurchasedAt = buyTime
            )
        }.distinctBy { it.id }
    }

    fun parseCoupons(
        data: JsonElement,
        totalFallback: Int = 0,
        nowMs: Long = System.currentTimeMillis()
    ): SfCouponSummary {
        val list = when (data) {
            is JsonArray -> data
            is JsonObject -> {
                val arr = data.extractArray("coupons", "items", "list", "records", "couponList")
                if (arr == null) {
                    val total = data.firstInt("couponsRemain", "coupons", "totalCoupon", "total") ?: totalFallback
                    return SfCouponSummary(
                        items = emptyList(),
                        totalCoupons = total,
                        detailsSupported = false,
                        fallbackMessage = "当前平台仅返回代券总额（$total），未提供逐张有效期明细"
                    )
                }
                arr
            }
            else -> return SfCouponSummary(
                items = emptyList(),
                totalCoupons = totalFallback,
                detailsSupported = false,
                fallbackMessage = "当前平台仅返回代券总额（$totalFallback），未提供逐张有效期明细"
            )
        }
        val items = list.mapIndexedNotNull { index, element ->
            val obj = element as? JsonObject ?: return@mapIndexedNotNull null
            val exp = obj.obj("expand")
            val remain = obj.firstInt("remain", "remainCoupon", "couponsRemain", "balance", "coupon", "amount", "money")
                ?: exp.firstInt("remain", "couponsRemain")
                ?: return@mapIndexedNotNull null
            val amount = obj.firstInt("totalCoupon", "originCoupon", "amount", "coupon", "money") ?: remain
            val id = obj.text("couponId").ifBlank { obj.text("id") }.ifBlank { "coupon-$index" }
            val rawExpire = sequenceOf(
                obj.text("endTime"),
                obj.text("expireTime"),
                obj.text("expiredTime"),
                obj.text("validEndTime"),
                obj.text("endDate"),
                exp.text("endTime")
            ).firstOrNull { it.isNotBlank() }.orEmpty()
            val expireMs = parseSfTimestampMillis(rawExpire)
            val isExpired = obj.flag("isExpired") || (expireMs != null && expireMs <= nowMs)
            val isExpiringSoon = !isExpired && expireMs != null && (expireMs - nowMs) <= 3L * 24L * 3600_000L
            SfCouponItem(
                id = id,
                amount = amount.coerceAtLeast(0),
                remainAmount = remain.coerceAtLeast(0),
                title = obj.text("name").ifBlank { obj.text("title") }.ifBlank { obj.text("typeName") }.ifBlank { "阅读代券" },
                source = obj.text("source").ifBlank { obj.text("from") }.ifBlank { obj.text("desc") }.ifBlank { obj.text("remark") },
                expiresAt = formatSfTimestamp(rawExpire),
                expiresAtMillis = expireMs,
                isExpired = isExpired,
                isExpiringSoon = isExpiringSoon
            )
        }
        val sum = items.filterNot { it.isExpired }.sumOf { it.remainAmount }.takeIf { items.isNotEmpty() } ?: totalFallback
        return SfCouponSummary(
            items = items,
            totalCoupons = (data as? JsonObject)
                ?.firstInt("couponsRemain", "coupons", "totalCoupon", "total")
                ?.coerceAtLeast(0) ?: maxOf(sum, totalFallback),
            detailsSupported = true,
            fallbackMessage = null
        )
    }

    fun parseSignCalendar(data: JsonElement): SfSignCalendarState {
        val obj = data as? JsonObject
            ?: throw SfException(SfFailureKind.INVALID, "签到状态格式已变化")
        val exp = obj.obj("expand")
        val signKeys = listOf("isSigned", "signedToday", "todaySigned", "isSign")
        val signSource = listOf(obj, exp).firstOrNull { source ->
            signKeys.any { source.text(it).lowercase() in setOf("true", "false", "1", "0") }
        } ?: throw SfException(SfFailureKind.INVALID, "签到响应缺少今日状态")
        val signedToday = signKeys.any(signSource::flag)
        val continuousDays = obj.firstInt("continuousDays", "continueDays", "serialDays", "signDays", "days")
            ?: exp.firstInt("continuousDays", "continueDays", "signDays")
            ?: 0
        val rawDays = obj.extractArray("signedDays", "signDates", "calendar", "records", "monthSignDays")
            ?: exp.extractArray("signedDays", "signDates", "calendar", "records")
            ?: emptyList()
        val days = rawDays.mapNotNull { el ->
            when (el) {
                is JsonPrimitive -> {
                    val raw = el.contentOrNull?.trim().orEmpty()
                    raw.toIntOrNull()?.takeIf { it in 1..31 }
                        ?: Regex("\\d{4}-\\d{1,2}-(\\d{1,2})").find(raw)?.groupValues?.get(1)?.toIntOrNull()
                }
                is JsonObject -> {
                    val signed = if (el.text("signed").isNotBlank() || el.text("isSigned").isNotBlank()) {
                        el.flag("signed") || el.flag("isSigned")
                    } else true
                    if (!signed) null
                    else el.firstInt("day", "dayOfMonth", "dateDay")?.takeIf { it in 1..31 }
                        ?: Regex("\\d{4}-\\d{1,2}-(\\d{1,2})").find(el.text("date").ifBlank { el.text("signDate") })
                            ?.groupValues?.get(1)?.toIntOrNull()
                }
                else -> null
            }
        }.distinct().sorted()
        val hint = obj.text("rewardDesc").ifBlank { obj.text("msg") }.ifBlank { exp.text("rewardDesc") }
        return SfSignCalendarState(
            signedToday = signedToday,
            continuousDays = continuousDays.coerceAtLeast(0),
            monthlySignedDays = days,
            rewardHint = hint,
            supported = true
        )
    }

    fun parseDailyTasks(data: JsonElement): List<SfDailyTask> {
        val list = when (data) {
            is JsonArray -> data
            is JsonObject -> data.extractArray("tasks", "dailyTasks", "items", "list", "records")
                ?: throw SfException(SfFailureKind.INVALID, "每日任务返回格式已变化")
            else -> throw SfException(SfFailureKind.INVALID, "每日任务返回格式已变化")
        }
        return list.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val exp = obj.obj("expand")
            val id = obj.text("taskId").ifBlank { obj.text("id") }
            if (id.isBlank()) return@mapNotNull null
            val name = obj.text("name").ifBlank { obj.text("title") }.ifBlank { obj.text("taskName") }
            if (name.isBlank()) return@mapNotNull null
            val progress = obj.firstInt("progress", "curCount", "completeCount", "current", "finishNum") ?: 0
            val target = (obj.firstInt("target", "requireCount", "maxCount", "total", "requireNum") ?: 1).coerceAtLeast(1)
            val rawStatus = obj.text("status").ifBlank { obj.text("state") }.lowercase()
            val isReceived = obj.flag("isReceived") || obj.flag("received") || obj.flag("isAwarded") ||
                rawStatus in setOf("2", "claimed", "received", "awarded", "done")
            val isClaimable = !isReceived && (
                obj.flag("canReceive") || obj.flag("isFinished") || obj.flag("finished") ||
                    rawStatus in setOf("1", "claimable", "completed", "finish") ||
                    progress >= target
                )
            val status = when {
                isReceived -> SfTaskStatus.CLAIMED
                isClaimable -> SfTaskStatus.CLAIMABLE
                else -> SfTaskStatus.IN_PROGRESS
            }
            val couponReward = obj.firstInt("coupons", "coupon", "rewardCoupon") ?: exp.firstInt("coupons")
            val expReward = obj.firstInt("exp", "rewardExp")
            val rewardText = obj.text("rewardDesc").ifBlank { obj.text("reward") }.ifBlank {
                listOfNotNull(
                    couponReward?.takeIf { it > 0 }?.let { "代券 +$it" },
                    expReward?.takeIf { it > 0 }?.let { "经验 +$it" }
                ).joinToString(" · ")
            }
            SfDailyTask(
                id = id,
                name = name,
                description = obj.text("desc").ifBlank { obj.text("description") },
                progress = progress.coerceAtLeast(0),
                target = target,
                rewardText = rewardText,
                status = status
            )
        }.distinctBy { it.id }
    }

    fun parseTaskClaimResult(data: JsonElement): SfTaskClaimResult {
        val obj = data as? JsonObject
        val msg = obj?.text("msg")?.ifBlank { obj.text("message") }?.ifBlank { null } ?: "已领取任务奖励"
        val coupon = obj?.firstInt("coupons", "coupon", "rewardCoupon")
        val rewardText = obj?.text("rewardDesc")?.ifBlank { null }
            ?: coupon?.takeIf { it > 0 }?.let { "代券 +$it" }
            ?: ""
        return SfTaskClaimResult(success = true, message = msg, rewardText = rewardText)
    }

    fun parseReadingFootprints(data: JsonElement): List<SfReadingFootprint> {
        val list = when (data) {
            is JsonArray -> data
            is JsonObject -> data.extractArray("items", "novels", "history", "records", "list")
                ?: throw SfException(SfFailureKind.INVALID, "阅读足迹返回格式已变化")
            else -> throw SfException(SfFailureKind.INVALID, "阅读足迹返回格式已变化")
        }
        return list.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val exp = obj.obj("expand")
            val novel = (obj["novel"] as? JsonObject) ?: (exp["novel"] as? JsonObject) ?: obj
            val novelExp = novel.obj("expand")
            val novelId = novel.text("novelId").ifBlank { obj.text("novelId") }.ifBlank { novel.text("id") }
            if (!novelId.matches(Regex("\\d+"))) return@mapNotNull null
            val chapterObj = (obj["lastReadChapter"] as? JsonObject) ?: (exp["lastReadChapter"] as? JsonObject)
            val chapterId = chapterObj?.text("chapId").orEmpty().ifBlank { obj.text("chapId") }
                .ifBlank { obj.text("lastReadChapId") }.takeIf { it.matches(Regex("\\d+")) }
            val chapterTitle = chapterObj?.text("title").orEmpty().ifBlank { chapterObj?.text("chapName").orEmpty() }
                .ifBlank { obj.text("chapTitle") }.ifBlank { obj.text("chapName") }.ifBlank { obj.text("lastReadChapName") }
            val readAt = formatSfTimestamp(
                obj.text("readDate"),
                obj.text("lastReadTime"),
                obj.text("readTime"),
                obj.text("updateTime"),
                obj.text("markDateTime")
            )
            SfReadingFootprint(
                novelId = novelId,
                title = novel.text("novelName").ifBlank { novel.text("name") }.ifBlank { "未命名作品" },
                author = novel.text("authorName").ifBlank { novelExp.text("authorName") },
                cover = novelExp.text("bigNovelCover").ifBlank { exp.text("bigNovelCover") }
                    .ifBlank { novel.text("novelCover") }.takeIf { it.isNotBlank() },
                chapterId = chapterId,
                chapterTitle = chapterTitle,
                readAt = readAt
            )
        }.distinctBy { it.novelId }
    }

    fun parseAuthorDynamics(data: JsonElement): List<SfAuthorDynamic> {
        val list = when (data) {
            is JsonArray -> data
            is JsonObject -> data.extractArray("dynamics", "items", "list", "records")
                ?: throw SfException(SfFailureKind.INVALID, "作者动态返回格式已变化")
            else -> throw SfException(SfFailureKind.INVALID, "作者动态返回格式已变化")
        }
        return list.mapIndexedNotNull { index, element ->
            val obj = element as? JsonObject ?: return@mapIndexedNotNull null
            val exp = obj.obj("expand")
            val novel = (obj["novel"] as? JsonObject) ?: (exp["novel"] as? JsonObject)
            val id = obj.text("dynamicId").ifBlank { obj.text("id") }.ifBlank { "dyn-$index" }
            val content = sequenceOf(
                obj.text("content"),
                obj.text("text"),
                obj.text("summary"),
                obj.text("desc"),
                obj.text("title")
            ).map(::plainComment).firstOrNull { it.isNotBlank() }.orEmpty()
            val targetTitle = novel?.text("novelName").orEmpty().ifBlank { obj.text("novelName") }.ifBlank { obj.text("targetTitle") }
            if (content.isBlank() && targetTitle.isBlank()) return@mapIndexedNotNull null
            val targetBookId = novel?.text("novelId")?.ifBlank { obj.text("novelId") }?.takeIf { it.matches(Regex("\\d+")) }
            val typeLabel = obj.text("typeName").ifBlank {
                when (obj.text("type").ifBlank { obj.text("dynamicType") }) {
                    "1", "novel", "update" -> "作品动态"
                    "2", "post", "talk" -> "作者动态"
                    else -> ""
                }
            }
            SfAuthorDynamic(
                id = id,
                content = content.ifBlank { "发布了关于《$targetTitle》的动态" },
                createTime = formatSfTimestamp(
                    obj.text("createTime"),
                    obj.text("postDate"),
                    obj.text("addTime"),
                    obj.text("updateDateTime")
                ),
                typeLabel = typeLabel,
                likeCount = obj.firstInt("favNum", "favCount", "likeCount") ?: 0,
                replyCount = obj.firstInt("replyNum", "commentNum", "replyCount") ?: 0,
                targetTitle = targetTitle,
                targetBookId = targetBookId
            )
        }.distinctBy { it.id }
    }

    fun parseFollowState(data: JsonElement): Boolean? {
        val obj = data as? JsonObject ?: return null
        val exp = obj.obj("expand")
        val keys = listOf("isAttention", "isFollow", "followed", "isFollowing", "attention")
        for (k in keys) {
            val v = obj.text(k).ifBlank { exp.text(k) }.lowercase()
            if (v == "true" || v == "1") return true
            if (v == "false" || v == "0") return false
        }
        return null
    }
}
