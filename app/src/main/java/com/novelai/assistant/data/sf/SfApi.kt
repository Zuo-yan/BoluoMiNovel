package com.novelai.assistant.data.sf

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.net.URLEncoder
import java.util.UUID

class SfApi(
    private val transport: SfTransport,
    private val device: String,
    val guard: SfRequestGuard = SfRequestGuard()
) {
    private data class Pocket(val id: String, val name: String, val books: List<SfShelfBook>?) {
        val isDefault: Boolean get() = name == "未分类" || id == "-1"
    }

    private val otherMediaShelfNames = setOf("对话小说", "声音视频", "声音/视频", "漫画")
    private val json = Json { ignoreUnknownKeys = true }
    private var embeddedShelves: Map<String, List<SfShelfBook>> = emptyMap()
    fun clearShelfCache() { embeddedShelves = emptyMap() }

    private suspend fun request(
        path: String,
        cookie: String = "",
        body: String? = null,
        method: String = if (body == null) "GET" else "POST",
        recovery: Boolean = false
    ): Pair<JsonElement, SfResponse> {
        // Public reads carry no account session. A transient 417 is a protocol error,
        // not proof of account risk. Re-sign and retry, still using the shared queue.
        val anonymousRead = cookie.isBlank() && body == null && method == "GET" &&
            (path == "noveltypes" || path == "comictypes" ||
                listOf("novels/", "novel/", "bookList/", "comics", "ranks/", "search/", "Chaps/", "users/").any { path.startsWith(it) })
        val comicChapters = path.startsWith("comics/") && path.endsWith("/chaps")
        val attempts = when {
            comicChapters -> 7
            anonymousRead -> 3
            else -> 1
        }
        repeat(attempts) { attempt ->
            try {
                return requestOnce(path, cookie, body, method, recovery)
            } catch (e: SfException) {
                if (e.kind != SfFailureKind.SIGNATURE || attempt == attempts - 1) throw e
                val backoffMs = if (comicChapters) (attempt + 1).coerceAtMost(3) * 350L else (attempt + 1) * 1_000L
                delay(backoffMs)
            }
        }
        error("Unreachable")
    }

    private suspend fun requestOnce(
        path: String,
        cookie: String,
        body: String?,
        method: String = if (body == null) "GET" else "POST",
        recovery: Boolean = false
    ): Pair<JsonElement, SfResponse> = guard.request(path, recovery) {
        executeHttp(path, cookie, body, method)
    }

    private suspend fun requestWrite(
        path: String,
        cookie: String,
        body: String? = null,
        method: String = "POST",
        cooldownMs: Long = SfRequestGuard.WRITE_GAP
    ): Pair<JsonElement, SfResponse> = guard.requestWrite(path, cooldownMs) {
        executeHttp(path, cookie, body, method)
    }

    private suspend fun executeHttp(
        path: String,
        cookie: String,
        body: String?,
        method: String
    ): Pair<JsonElement, SfResponse> {
        val nonce = UUID.randomUUID().toString().uppercase()
        val timestamp = System.currentTimeMillis()
        val headers = mutableMapOf(
            "Accept" to "application/vnd.sfacg.api+json;version=1",
            "Authorization" to "Basic YW5kcm9pZHVzZXI6MWEjJDUxLXl0Njk7KkFjdkBxeHE=",
            "User-Agent" to "boluobao/5.2.16(android;35)/OPPO/${device.lowercase()}/OPPO",
            "sfsecurity" to "nonce=$nonce&timestamp=$timestamp&devicetoken=$device&sign=${SfProtocol.signature(nonce, timestamp, device)}"
        )
        if (cookie.isNotBlank()) headers["Cookie"] = cookie
        if (body != null) headers["Content-Type"] = "application/json; charset=UTF-8"
        val response = try {
            transport.exchange(path, headers, body, method)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SfException) {
            throw e
        } catch (_: Exception) {
            throw SfException(SfFailureKind.NETWORK, "无法连接菠萝包，请检查网络后重试")
        }
        // HTTP-level controls must be processed even when a proxy returns HTML or an empty body.
        if (response.status == 429) throw SfException(SfFailureKind.RATE_LIMIT, "请求被限流", response.retryAfterMillis)
        if (response.status in 500..599 && response.status != 501 || response.status == 408) {
            throw SfException(SfFailureKind.NETWORK, "服务暂不可用，请稍后重试")
        }
        if (response.status in 300..399) {
            throw SfException(SfFailureKind.CLIENT, "服务要求重定向，请检查客户端更新")
        }
        if (method in listOf("POST", "PUT", "DELETE") && response.status in 200..299 && response.body.isBlank()) {
            return JsonNull to response
        }
        val payload = try {
            json.parseToJsonElement(response.body).jsonObject
        } catch (_: Exception) {
            if (Regex("验证码|安全验证|captcha", RegexOption.IGNORE_CASE).containsMatchIn(response.body)) {
                throw SfException(SfFailureKind.RISK, "平台要求安全验证，已停止请求")
            }
            if (response.status == 417) throw SfException(SfFailureKind.SIGNATURE, SIGNATURE_MESSAGE)
            if (response.status == 422) throw validationFailure(path, method, response.status)
            if (response.status in listOf(404, 405, 501)) {
                throw SfException(SfFailureKind.INVALID, "当前官方接口暂不支持或已变更（${response.status}）")
            }
            throw SfException(
                when (response.status) {
                    401 -> SfFailureKind.AUTH
                    403 -> SfFailureKind.RISK
                    else -> SfFailureKind.NETWORK
                },
                "服务未返回可识别的数据，已停止本次操作"
            )
        }
        val status = payload.obj("status")
        val code = status.text("httpCode").toIntOrNull() ?: response.status
        val messageCandidates = listOf(status.text("msg"), status.text("message"), payload.text("msg"), payload.text("message"))
        val serverMessage = messageCandidates.joinToString(" ")
        // 立即熔断风控，绝不盲目重试防止账号封控
        if (status.text("errorCode") == "1148") {
            throw SfException(SfFailureKind.RISK, "账号需要安全验证（1148）。请到官方菠萝包 App 完成验证，再回来重新登录")
        }
        if (Regex("验证码|安全验证|风险|风控|请求频繁|异常登录|captcha|verification", RegexOption.IGNORE_CASE).containsMatchIn(serverMessage)) {
            throw SfException(SfFailureKind.RISK, "平台要求安全验证，已停止请求")
        }
        if (status.text("errorCode") == "507") {
            throw SfException(SfFailureKind.CLIENT, "菠萝包拒绝了当前客户端标识（507），接口适配需要更新")
        }
        if (code == 429) throw SfException(SfFailureKind.RATE_LIMIT, "请求被限流", response.retryAfterMillis)
        if (code == 417 || response.status == 417) throw SfException(SfFailureKind.SIGNATURE, SIGNATURE_MESSAGE)
        if (code == 401 || response.status == 401) {
            throw SfException(
                SfFailureKind.AUTH,
                if (path != "sessions") "登录已失效，请重新登录"
                else "登录未成功，请检查账号密码；若需安全验证，请先到官方 App 完成"
            )
        }
        if (code == 403 || response.status == 403) {
            throw SfException(
                if (path.startsWith("Chaps/") && Regex("购买|订阅|未购|未订|权限").containsMatchIn(serverMessage)) {
                    SfFailureKind.UNPURCHASED
                } else {
                    SfFailureKind.RISK
                },
                "账号无权读取此内容，请在官方 App 确认权限或安全验证"
            )
        }
        if (code == 422 || response.status == 422) {
            val reason = messageCandidates.firstNotNullOfOrNull { safeValidationMessage(it, path, cookie) }
            val kind = if (path.startsWith("Chaps/") && subscriptionRequired.containsMatchIn(serverMessage)) {
                SfFailureKind.UNPURCHASED
            } else {
                SfFailureKind.INVALID
            }
            throw validationFailure(path, method, response.status, status.text("errorCode").toIntOrNull(), kind, reason)
        }
        val effectiveCode = if (code in 200..299) response.status else code
        if (effectiveCode in listOf(404, 405, 501)) {
            throw SfException(SfFailureKind.INVALID, "当前官方接口暂不支持或已变更（$effectiveCode）")
        }
        if (code !in 200..299 || response.status !in 200..299) {
            throw SfException(
                if (code in 500..599) SfFailureKind.NETWORK else SfFailureKind.INVALID,
                "菠萝包接口返回状态 ${effectiveCode}，请稍后重试"
            )
        }
        return (payload["data"] ?: JsonNull) to response
    }

    private fun validationFailure(
        path: String,
        method: String,
        httpStatus: Int,
        errorCode: Int? = null,
        kind: SfFailureKind = SfFailureKind.INVALID,
        reason: String? = null
    ): SfException {
        val route = path.substringBefore('?').replace(routeId, "{id}")
        Log.w("SfApi", "$method $route: HTTP $httpStatus, 业务状态 422, 错误码 ${errorCode ?: "未知"}, 类型 $kind")
        val message = when {
            kind == SfFailureKind.UNPURCHASED -> "本章需要订阅，请在官方菠萝包 App 确认购买状态"
            reason != null -> reason
            else -> "菠萝包拒绝了本次操作（422），请检查操作条件"
        }
        return SfException(kind, message)
    }

    private fun safeValidationMessage(text: String, path: String, cookie: String): String? {
        val message = text.trim()
        if (path == "sessions" || message.isEmpty() || message.length > 160 || credentialText.containsMatchIn(message)) return null
        val containsCookieValue = cookie.split(';').any {
            val value = it.substringAfter('=', "").trim()
            value.isNotEmpty() && message.contains(value)
        }
        return message.takeUnless { containsCookieValue }
    }

    private fun validateChapterRequest(id: String, cookie: String, paid: Boolean): String {
        require(id.matches(Regex("\\d+")))
        if (paid && cookie.isBlank()) {
            throw SfException(SfFailureKind.AUTH, "请先登录菠萝包账号，再读取已购章节")
        }
        return if (paid) cookie else ""
    }

    companion object {
        private const val SIGNATURE_MESSAGE = "菠萝包暂未接受请求签名，请稍后重新加载（417）"
        private val subscriptionRequired = Regex("未购|未订阅|需要(?:先)?(?:购买|订阅)|请(?:先)?(?:购买|订阅)|(?:购买|订阅)后|无权阅读")
        private val duplicateShelfBook = Regex(
            "已(?:经)?在.{0,10}书架|已(?:经)?(?:加入|添加|有(?:该|此)(?:作品|书籍|小说))|已存在|重复添加"
        )
        private val routeId = Regex("(?<=/)-?\\d+(?=/|$)")
        private val credentialText = Regex("""\b(?:cookie|authorization|bearer|sfsecurity|token|password|session[_-]?(?:app|pc))\b|\.SFCommunity|https?://|[\p{Cc}<>]""", RegexOption.IGNORE_CASE)

        fun buildRankRoute(sort: String = "all", page: Int = 1, size: Int = 20): String {
            val p0 = (page - 1).coerceAtLeast(0)
            return when (sort.lowercase()) {
                "newhit", "new" -> "ranks/all/novels?page=$p0&size=$size&rtype=newhit&ntype=origin&expand=bigNovelCover,sysTags,tags,intro"
                "ticket" -> "ranks/month/novels?page=$p0&size=$size&rtype=ticket&ntype=origin&expand=bigNovelCover,sysTags,tags,intro"
                "mark" -> "ranks/all/novels?page=$p0&size=$size&rtype=mark&ntype=origin&expand=bigNovelCover,sysTags,tags,intro"
                "month", "view" -> "ranks/month/novels?page=$p0&size=$size&rtype=view&ntype=origin&expand=bigNovelCover,sysTags,tags,intro"
                "week" -> "ranks/week/novels?page=$p0&size=$size&rtype=mark&ntype=origin&expand=bigNovelCover,sysTags,tags,intro"
                "finish" -> "novels/0/sysTags/novels?page=$p0&size=$size&sort=viewtimes&isfinish=is&expand=bigNovelCover,sysTags,tags,intro"
                "date", "latest" -> "novels/0/sysTags/novels?page=$p0&size=$size&sort=updatetime&expand=bigNovelCover,sysTags,tags,intro"
                else -> "ranks/all/novels?page=$p0&size=$size&rtype=sale&ntype=origin&expand=bigNovelCover,sysTags,tags,intro"
            }
        }

        fun buildBrowseFilterRoute(
            filter: SfBrowseFilter,
            page: Int = 1,
            size: Int = 20,
            sort: String = "viewtimes"
        ): String {
            require(filter.categoryId >= 0 && filter.tagIds.all { it > 0 } && page > 0 && size in 1..50)
            require(sort in listOf("viewtimes", "updatetime"))
            val p0 = (page - 1).coerceAtLeast(0)
            val ids = filter.tagIds.sorted().joinToString(",")
            val tags = if (ids.isEmpty()) "" else "&systagids=$ids"
            val finish = filter.finishFilter.queryValue?.let { "&isfinish=$it" }.orEmpty()
            val words = if (filter.wordCountFilter.begin != null && filter.wordCountFilter.end != null) {
                "&charcountbegin=${filter.wordCountFilter.begin}&charcountend=${filter.wordCountFilter.end}"
            } else {
                ""
            }
            return "novels/${filter.categoryId}/sysTags/novels?page=$p0&size=$size&sort=$sort$tags$finish$words&expand=bigNovelCover,sysTags,tags,intro"
        }
    }

    suspend fun login(username: String, password: String): Pair<SfAccount, String> {
        require(username.isNotBlank() && password.isNotBlank()) { "请填写账号和密码" }
        val body = buildJsonObject {
            put("username", username.trim())
            put("password", password)
            put("shuMeiId", "")
        }.toString()
        val response = request("sessions", body = body, recovery = true).second
        val cookie = SfProtocol.loginCookie(response.cookies)
        val account = SfProtocol.account(request("user", cookie, recovery = true).first.jsonObject)
        guard.loginSucceeded()
        return account to cookie
    }

    suspend fun inspect(cookie: String): SfAccount = SfProtocol.account(request("user", cookie).first.jsonObject)

    private suspend fun pockets(cookie: String): List<Pocket> {
        if (cookie.isBlank()) throw SfException(SfFailureKind.AUTH, "请先登录菠萝包账号")
        val data = request("user/Pockets?expand=novels", cookie).first as? JsonArray
            ?: throw SfException(SfFailureKind.INVALID, "书架列表格式已变化")
        return data.mapNotNull { item ->
            val shelf = item as? JsonObject ?: return@mapNotNull null
            val id = shelf.text("pocketId").takeIf { it.matches(Regex("-?\\d+")) } ?: return@mapNotNull null
            val name = shelf.text("name").ifBlank { if (id == "-1") "默认书架" else "分类 $id" }
            val books = (shelf.obj("expand")["novels"] as? JsonArray)?.mapNotNull {
                (it as? JsonObject)?.let { book -> SfProtocol.shelfBook(book, name) }
            }
            Pocket(id, name, books)
        }.distinctBy { it.id }.sortedBy { !it.isDefault }
    }

    private suspend fun novelPockets(cookie: String): List<Pocket> = pockets(cookie).filterNot { pocket ->
        val name = pocket.name.trim().replace('／', '/')
        !pocket.isDefault && pocket.books == null && name in otherMediaShelfNames
    }

    suspend fun shelves(cookie: String): List<Pair<String, String>> {
        val pockets = novelPockets(cookie)
        embeddedShelves = pockets.mapNotNull { pocket -> pocket.books?.let { pocket.id to it } }.toMap()
        return pockets.map { it.id to it.name }
    }

    suspend fun cloudShelfOptions(cookie: String, novelId: String): List<SfCloudShelf> {
        require(novelId.matches(Regex("\\d+"))) { "无效书号" }
        return novelPockets(cookie).map { pocket ->
            SfCloudShelf(pocket.id, pocket.name, pocket.books?.any { it.id == novelId }, pocket.isDefault)
        }
    }

    suspend fun shelfPage(cookie: String, shelfId: String, name: String, page: Int): List<SfShelfBook> {
        if (cookie.isBlank()) throw SfException(SfFailureKind.AUTH, "请先登录菠萝包账号")
        require(shelfId.matches(Regex("-?\\d+")) && page > 0)
        embeddedShelves[shelfId]?.let { return it.drop((page - 1) * 30).take(30) }
        val data = request("pockets/$shelfId/novels?page=$page&size=30&expand=novel", cookie).first
        val list = if (data is JsonArray) data else (data as? JsonObject)?.array("novels")
            ?: throw SfException(SfFailureKind.INVALID, "书架作品列表格式已变化")
        return list.mapNotNull { (it as? JsonObject)?.let { item -> SfProtocol.shelfBook(item, name) } }
    }

    suspend fun shelfBooks(cookie: String, shelfId: String, name: String): List<SfShelfBook> {
        if (cookie.isBlank()) throw SfException(SfFailureKind.AUTH, "请先登录菠萝包账号")
        embeddedShelves[shelfId]?.let { return it.distinctBy(SfShelfBook::id) }
        val books = linkedMapOf<String, SfShelfBook>()
        var page = 1
        do {
            val batch = shelfPage(cookie, shelfId, name, page++)
            val countBefore = books.size
            batch.forEach { book -> books.putIfAbsent(book.id, book) }
        } while (batch.size == 30 && books.size > countBefore)
        return books.values.toList()
    }

    suspend fun catalog(id: String): SfCatalog {
        require(id.matches(Regex("\\d+"))) { "无效书号" }
        val meta = request("novels/$id?expand=bigNovelCover").first.jsonObject
        val dirs = request("novels/$id/dirs?expand=originNeedFireMoney").first.jsonObject
        val chapters = dirs.array("volumeList").flatMap { volume ->
            val v = volume.jsonObject
            v.array("chapterList").map { item ->
                val c = item.jsonObject
                SfRemoteChapter(
                    c.text("chapId"),
                    c.text("title").ifBlank { c.text("chapName") },
                    c.flag("isVip") || (c.text("needFireMoney").toDoubleOrNull() ?: 0.0) > 0 ||
                        (c.text("originNeedFireMoney").toDoubleOrNull() ?: 0.0) > 0,
                    v.text("title")
                )
            }
        }.distinctBy { it.id }
        if (chapters.isEmpty() || chapters.any { !it.id.matches(Regex("\\d+")) }) {
            throw SfException(SfFailureKind.INVALID, "没有取得有效章节目录")
        }
        return SfCatalog(
            id,
            meta.text("novelName"),
            meta.text("authorName"),
            meta.obj("expand").text("bigNovelCover").ifBlank { meta.text("novelCover") }.takeIf { it.isNotBlank() },
            chapters
        )
    }

    suspend fun chapter(id: String, cookie: String, paid: Boolean, decode: (String) -> String): String {
        val requestCookie = validateChapterRequest(id, cookie, paid)
        val data = request("Chaps/$id?expand=content%2Cexpand.content%2CauthorTalk", requestCookie).first.jsonObject
        return SfProtocol.content(data, paid, decode)
    }

    suspend fun chapterWithComments(
        id: String,
        cookie: String,
        paid: Boolean,
        decode: (String) -> String
    ): Pair<String, List<SfParagraphCommentSummary>> {
        val requestCookie = validateChapterRequest(id, cookie, paid)
        val data = request(
            "Chaps/$id?expand=content%2Cexpand.content%2CauthorTalk%2Ctsukkomi%2Cchatlines&autoOrder=false",
            requestCookie
        ).first.jsonObject
        return SfProtocol.chapterContentAndCommentSummaries(data, paid, decode)
    }

    suspend fun search(keyword: String, page: Int = 1, size: Int = 20): List<SfSearchResult> {
        val q = URLEncoder.encode(keyword.trim(), "UTF-8")
        val data = request("search/novels/result?q=$q&page=$page&size=$size&expand=sysTags,tags,intro,bigNovelCover").first
        return SfProtocol.parseSearchResults(data)
    }

    suspend fun hotSearchWords(): List<String> =
        SfDiscoveryParser.hotSearchWords(request("search/hotwords").first)

    suspend fun browseRank(sort: String = "hot", page: Int = 1, size: Int = 20): List<SfSearchResult> {
        val route = buildRankRoute(sort, page, size)
        val data = request(route).first
        return SfProtocol.parseSearchResults(data)
    }

    suspend fun novelDetail(id: String): SfBookDetail {
        require(id.matches(Regex("\\d+"))) { "无效书号" }
        val meta = request("novels/$id?expand=bigNovelCover,tags,sysTags,intro,typeName,authorName,author,authorInfo,point,ticket,fav")
            .first.jsonObject
        return SfProtocol.parseBookDetail(id, meta)
    }

    suspend fun paragraphReplies(commentId: String): List<SfParagraphReply> {
        require(commentId.matches(Regex("\\d+")))
        val data = request("tsukkomis/$commentId/replys?expand=avatar%2CroleName").first
        if (data !is JsonArray) throw SfException(SfFailureKind.INVALID, "回复返回格式已变化")
        return SfProtocol.parseParagraphReplies(JsonObject(mapOf("replys" to data)))
    }

    suspend fun paragraphComments(
        chapterId: String,
        page: Int = 1,
        size: Int = 20,
        sort: String = "hot",
        row: Int? = null
    ): List<SfParagraphComment> {
        require(chapterId.matches(Regex("\\d+")) && page > 0 && size in 1..50)
        val p0 = page - 1
        val order = if (sort == "new") "addtime" else "hot"
        val rowQuery = row?.takeIf { it >= 0 }?.let { "&row=$it" }.orEmpty()
        val expand = "&expand=vipLevel%2Cavatar%2CroleName%2Cwidgets%2Cgrowup%2Creplys"
        val data = request("chaps/0/$chapterId/tsukkomis?page=$p0&size=$size&sort=$order$rowQuery$expand").first
        return SfProtocol.parseParagraphComments(data)
    }

    suspend fun fetchOfficialTags(): List<SfSysTag> {
        val data = request("novels/0/sysTags").first
        val list = if (data is JsonArray) data else (data as? JsonObject)?.array("sysTags") ?: emptyList()
        return list.mapNotNull {
            val obj = it as? JsonObject ?: return@mapNotNull null
            val id = obj.text("sysTagId").toIntOrNull() ?: return@mapNotNull null
            val name = obj.text("tagName").ifBlank { return@mapNotNull null }
            SfSysTag(id, name)
        }
    }

    suspend fun fetchCategories(): List<SfCategory> = request("noveltypes").first.jsonArray.mapNotNull {
        val category = it as? JsonObject ?: return@mapNotNull null
        val id = category.text("typeId").toIntOrNull() ?: return@mapNotNull null
        category.text("typeName").takeIf { name -> name.isNotBlank() }?.let { name -> SfCategory(id, name) }
    }

    suspend fun browseFiltered(
        filter: SfBrowseFilter,
        page: Int = 1,
        size: Int = 20,
        sort: String = "viewtimes"
    ): List<SfSearchResult> {
        val route = buildBrowseFilterRoute(filter, page, size, sort)
        val data = request(route).first
        return SfProtocol.parseSearchResults(data)
    }

    suspend fun wealth(cookie: String): SfWealth {
        if (cookie.isBlank()) throw SfException(SfFailureKind.AUTH, "请先登录菠萝包账号")
        val data = request("user/money", cookie).first.jsonObject
        val exp = data.obj("expand")
        val fireMoney = data.text("fireMoneyRemain").toIntOrNull()
            ?: data.text("fireMoney").toIntOrNull()
            ?: exp.text("fireMoneyRemain").toIntOrNull()
            ?: data.text("money").toIntOrNull()
            ?: data.text("fireCoin").toIntOrNull()
            ?: 0
        val coupons = data.text("couponsRemain").toIntOrNull()
            ?: data.text("coupons").toIntOrNull()
            ?: exp.text("couponsRemain").toIntOrNull()
            ?: data.text("coupon").toIntOrNull()
            ?: 0
        val vipLevel = data.text("vipLevel").toIntOrNull()
            ?: exp.text("vipLevel").toIntOrNull()
            ?: 0
        val tickets = data.text("ticketRemain").toIntOrNull()
            ?: data.text("ticket").toIntOrNull()
            ?: data.text("tickets").toIntOrNull()
            ?: exp.text("ticket").toIntOrNull()
            ?: 0
        return SfWealth(fireMoney, coupons, vipLevel, tickets)
    }

    suspend fun newRecommendations(page: Int = 1, size: Int = 20): List<SfSearchResult> {
        require(page > 0 && size in 1..50)
        return SfDiscoveryParser.recommendations(
            request("novels/specialpushs?pushNames=newpush&page=${page - 1}&size=$size&expand=bigNovelCover,sysTags,intro").first
        )
    }

    suspend fun relatedBookLists(id: String, page: Int = 1, size: Int = 20): List<SfBookList> {
        require(id.matches(Regex("\\d+")) && page > 0 && size in 1..50)
        return SfDiscoveryParser.bookLists(request("novel/$id/bookList?page=${page - 1}&size=$size").first)
    }

    suspend fun bookListDetail(listId: String): SfBookListDetail {
        require(listId.matches(Regex("\\d+"))) { "无效书单编号" }
        return SfDiscoveryParser.bookListDetail(listId, request("bookList/$listId?expand=user").first)
    }

    suspend fun bookListNovelsPage(listId: String, page: Int = 1, size: Int = 20): SfBookListPage {
        require(listId.matches(Regex("\\d+")) && page > 0 && size in 1..50)
        return SfDiscoveryParser.bookListPage(
            request("bookList/$listId/novel?page=${page - 1}&size=$size").first
        )
    }

    suspend fun bookListNovels(listId: String, page: Int = 1, size: Int = 20): List<SfBookListEntry> =
        bookListNovelsPage(listId, page, size).entries

    private fun isUnsupportedStatusError(e: SfException): Boolean =
        e.kind == SfFailureKind.INVALID &&
            Regex("404|405|501|暂不支持").containsMatchIn(e.message.orEmpty())

    private fun requireLoginCookie(cookie: String) {
        if (cookie.isBlank()) throw SfException(SfFailureKind.AUTH, "请先登录菠萝包账号")
    }

    suspend fun sign(cookie: String): SfSignResult {
        requireLoginCookie(cookie)
        return try {
            val (data, _) = requestWrite("user/newSign", cookie, body = "{}", method = "PUT")
            val msg = (data as? JsonObject)?.text("msg")?.ifBlank { "签到成功，已领取代券" } ?: "签到成功"
            SfSignResult(true, msg)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SfException) {
            val err = e.message.orEmpty()
            if (e.kind == SfFailureKind.INVALID &&
                (err.contains("已签到") || err.contains("重复") || err.contains("今天已经签到") || err.contains("明日再来"))
            ) {
                SfSignResult(true, err.ifBlank { "今日已完成签到，无需重复签到" })
            } else {
                throw e
            }
        }
    }

    suspend fun addToCloudShelf(cookie: String, novelId: String, pocketId: String = "-1"): SfCloudShelfResult {
        requireLoginCookie(cookie)
        require(pocketId.matches(Regex("-?\\d+"))) { "无效书架分类" }
        val numId = novelId.removePrefix("sf:").toIntOrNull() ?: throw SfException(SfFailureKind.INVALID, "无效书号")
        val body = buildJsonObject { put("novelId", numId) }.toString()
        return try {
            val (data, _) = requestWrite("pockets/$pocketId/novels", cookie, body = body, method = "POST")
            embeddedShelves = embeddedShelves - pocketId
            val msg = (data as? JsonObject)?.text("msg")?.ifBlank { "已成功加入菠萝包云端书架" } ?: "已成功加入菠萝包云端书架"
            SfCloudShelfResult(SfCloudShelfAddition.ADDED, msg)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SfException) {
            val err = e.message.orEmpty()
            if (e.kind == SfFailureKind.INVALID && duplicateShelfBook.containsMatchIn(err)) {
                embeddedShelves = embeddedShelves - pocketId
                SfCloudShelfResult(SfCloudShelfAddition.ALREADY_PRESENT, "该书已在菠萝包云端书架")
            } else {
                SfCloudShelfResult(SfCloudShelfAddition.REJECTED, err.ifBlank { "加入云端书架失败，请稍后重试" })
            }
        }
    }

    suspend fun removeFromCloudShelf(cookie: String, novelId: String, pocketId: String): Boolean {
        requireLoginCookie(cookie)
        require(novelId.matches(Regex("\\d+")) && pocketId.matches(Regex("-?\\d+"))) { "无效的书号或书架分类" }
        requestWrite("pockets/$pocketId/novels/$novelId", cookie, method = "DELETE")
        embeddedShelves = embeddedShelves - pocketId
        val updatedPocket = pockets(cookie).firstOrNull { it.id == pocketId } ?: return false
        val books = updatedPocket.books ?: shelfBooks(cookie, pocketId, updatedPocket.name)
        return books.none { it.id == novelId }
    }

    // region 第 3 批交互写接口（间贴 / 书评发表、回复、点赞）

    suspend fun postParagraphComment(
        cookie: String,
        chapterId: String,
        content: String,
        row: Int? = null,
        fallbackAccount: SfAccount? = null
    ): SfParagraphComment {
        requireLoginCookie(cookie)
        require(chapterId.matches(Regex("\\d+"))) { "无效章节编号" }
        val trimmed = content.trim()
        if (trimmed.isEmpty()) throw SfException(SfFailureKind.INVALID, "请输入间贴内容")
        val body = buildJsonObject {
            put("content", trimmed)
            if (row != null && row >= 0) put("row", row)
        }.toString()
        val (data, _) = requestWrite("chaps/0/$chapterId/tsukkomis", cookie, body = body, method = "POST")
        return SfProtocol.parsePostedParagraphComment(
            data = data,
            fallbackRow = (row ?: 0).coerceAtLeast(0),
            fallbackContent = trimmed,
            fallbackAccount = fallbackAccount
        )
    }

    suspend fun replyParagraphComment(
        cookie: String,
        commentId: String,
        content: String,
        fallbackAccount: SfAccount? = null
    ): SfParagraphReply {
        requireLoginCookie(cookie)
        require(commentId.matches(Regex("\\d+"))) { "无效间贴编号" }
        val trimmed = content.trim()
        if (trimmed.isEmpty()) throw SfException(SfFailureKind.INVALID, "请输入回复内容")
        val body = buildJsonObject { put("content", trimmed) }.toString()
        val (data, _) = requestWrite("tsukkomis/$commentId/replys", cookie, body = body, method = "POST")
        return SfProtocol.parsePostedParagraphReply(
            data = data,
            fallbackContent = trimmed,
            fallbackAccount = fallbackAccount
        )
    }

    suspend fun likeParagraphComment(cookie: String, commentId: String): Int? {
        requireLoginCookie(cookie)
        require(commentId.matches(Regex("\\d+"))) { "无效间贴编号" }
        val (data, _) = requestWrite("tsukkomis/$commentId/favs", cookie, body = "{}", method = "POST")
        return SfProtocol.parseLikeCount(data)
    }

    suspend fun postNovelComment(
        cookie: String,
        novelId: String,
        content: String,
        fallbackAccount: SfAccount? = null
    ): SfComment {
        requireLoginCookie(cookie)
        val numId = novelId.removePrefix("sf:")
        require(numId.matches(Regex("\\d+"))) { "无效书号" }
        val trimmed = content.trim()
        if (trimmed.isEmpty()) throw SfException(SfFailureKind.INVALID, "请输入书评内容")
        val body = buildJsonObject { put("content", trimmed) }.toString()
        val (data, _) = requestWrite("novels/$numId/Cmts", cookie, body = body, method = "POST")
        return SfProtocol.parsePostedNovelComment(
            data = data,
            fallbackContent = trimmed,
            fallbackAccount = fallbackAccount
        )
    }

    suspend fun likeNovelComment(cookie: String, commentId: String): Int? {
        requireLoginCookie(cookie)
        require(commentId.matches(Regex("\\d+"))) { "无效书评编号" }
        val (data, _) = requestWrite("cmts/$commentId/favs", cookie, body = "{}", method = "POST")
        return SfProtocol.parseLikeCount(data)
    }

    // endregion

    // region 第 3 批账号实用面板协议接口（已购、代券、签到日历/任务、云端书架分组、足迹、作者关注与动态）

    suspend fun purchasedNovels(cookie: String, page: Int = 1, size: Int = 20): List<SfPurchasedBook> {
        requireLoginCookie(cookie)
        require(page > 0 && size in 1..50)
        val p0 = page - 1
        return try {
            val data = request(
                "user/buyNovels?page=$p0&size=$size&expand=bigNovelCover,sysTags,tags,intro,authorName",
                cookie
            ).first
            SfProtocol.parsePurchasedBooks(data)
        } catch (e: SfException) {
            if (isUnsupportedStatusError(e)) {
                throw SfException(SfFailureKind.INVALID, "当前官方接口暂不支持直接拉取已购书籍清单，可前往「我的书架」或官方 App 查看")
            }
            throw e
        }
    }

    suspend fun coupons(
        cookie: String,
        page: Int = 1,
        size: Int = 50,
        totalFallback: Int = 0,
        nowMs: Long = System.currentTimeMillis()
    ): SfCouponSummary {
        requireLoginCookie(cookie)
        require(page > 0 && size in 1..100)
        val p0 = page - 1
        return try {
            val data = request("user/coupons?page=$p0&size=$size", cookie).first
            SfProtocol.parseCoupons(data, totalFallback = totalFallback, nowMs = nowMs)
        } catch (e: SfException) {
            if (isUnsupportedStatusError(e)) {
                SfCouponSummary(
                    items = emptyList(),
                    totalCoupons = totalFallback,
                    detailsSupported = false,
                    fallbackMessage = "当前平台接口未开放代券逐张明细，仅展示账号代券总额（$totalFallback）"
                )
            } else {
                throw e
            }
        }
    }

    suspend fun signCalendar(cookie: String): SfSignCalendarState {
        requireLoginCookie(cookie)
        return try {
            SfProtocol.parseSignCalendar(request("user/newSign", cookie).first)
        } catch (e: SfException) {
            if (e.kind != SfFailureKind.INVALID) throw e
            try {
                SfProtocol.parseSignCalendar(request("user/signInfo", cookie).first)
            } catch (fallbackError: SfException) {
                if (fallbackError.kind == SfFailureKind.INVALID) {
                    SfSignCalendarState(
                        supported = false,
                        fallbackMessage = "当前账号接口暂不支持签到日历详情，可直接点击下方按钮完成今日签到"
                    )
                } else {
                    throw fallbackError
                }
            }
        }
    }

    suspend fun dailyTasks(cookie: String): List<SfDailyTask> {
        requireLoginCookie(cookie)
        return try {
            SfProtocol.parseDailyTasks(request("user/tasks", cookie).first)
        } catch (e: SfException) {
            if (isUnsupportedStatusError(e)) {
                throw SfException(SfFailureKind.INVALID, "当前官方接口暂不支持拉取每日任务列表，请前往官方 App 查看")
            }
            throw e
        }
    }

    suspend fun claimTask(cookie: String, taskId: String): SfTaskClaimResult {
        requireLoginCookie(cookie)
        require(taskId.matches(Regex("^[A-Za-z0-9_-]+$"))) { "无效任务编号" }
        val (data, _) = requestWrite("user/tasks/$taskId", cookie, body = "{}", method = "PUT")
        return SfProtocol.parseTaskClaimResult(data)
    }

    suspend fun createCloudShelf(cookie: String, name: String): SfCloudShelf {
        requireLoginCookie(cookie)
        val trimmed = name.trim()
        if (trimmed.isEmpty()) throw SfException(SfFailureKind.INVALID, "请输入书架分组名称")
        if (trimmed.length > 24) throw SfException(SfFailureKind.INVALID, "书架分组名称不能超过 24 个字")
        val body = buildJsonObject { put("name", trimmed) }.toString()
        val (data, _) = requestWrite("user/Pockets", cookie, body = body, method = "POST")
        clearShelfCache()
        val obj = data as? JsonObject
        val id = obj?.text("pocketId")?.ifBlank { obj.text("id") }?.takeIf { it.matches(Regex("-?\\d+")) }.orEmpty()
        val resolvedName = obj?.text("name")?.ifBlank { null } ?: trimmed
        return SfCloudShelf(id = id, name = resolvedName, containsBook = false, isDefault = false)
    }

    suspend fun renameCloudShelf(cookie: String, pocketId: String, name: String): SfCloudShelf {
        requireLoginCookie(cookie)
        require(pocketId.matches(Regex("-?\\d+"))) { "无效书架分组" }
        if (pocketId == "-1") throw SfException(SfFailureKind.INVALID, "默认书架不支持重命名")
        val trimmed = name.trim()
        if (trimmed.isEmpty()) throw SfException(SfFailureKind.INVALID, "请输入新的分组名称")
        if (trimmed.length > 24) throw SfException(SfFailureKind.INVALID, "书架分组名称不能超过 24 个字")
        val body = buildJsonObject { put("name", trimmed) }.toString()
        val (data, _) = requestWrite("pockets/$pocketId", cookie, body = body, method = "PUT")
        clearShelfCache()
        val obj = data as? JsonObject
        val resolvedName = obj?.text("name")?.ifBlank { null } ?: trimmed
        return SfCloudShelf(id = pocketId, name = resolvedName, containsBook = null, isDefault = false)
    }

    suspend fun moveBookBetweenCloudShelves(
        cookie: String,
        novelId: String,
        fromPocketId: String,
        toPocketId: String,
        onTargetConfirmed: () -> Unit = {}
    ): SfCloudShelfResult {
        requireLoginCookie(cookie)
        val numId = novelId.removePrefix("sf:").toIntOrNull() ?: throw SfException(SfFailureKind.INVALID, "无效书号")
        require(fromPocketId.matches(Regex("-?\\d+")) && toPocketId.matches(Regex("-?\\d+"))) { "无效书架分组" }
        if (fromPocketId == toPocketId) {
            return SfCloudShelfResult(SfCloudShelfAddition.ALREADY_PRESENT, "该书已在当前分组")
        }
        val addBody = buildJsonObject { put("novelId", numId) }.toString()
        guard.requestWrite("pockets/$toPocketId/novels") {
            try {
                executeHttp("pockets/$toPocketId/novels", cookie, body = addBody, method = "POST")
            } catch (e: SfException) {
                val err = e.message.orEmpty()
                if (!(e.kind == SfFailureKind.INVALID && duplicateShelfBook.containsMatchIn(err))) {
                    throw e
                }
            }
            embeddedShelves = embeddedShelves - fromPocketId - toPocketId
        }
        onTargetConfirmed()
        val removePath = "pockets/$fromPocketId/novels/$numId"
        guard.requestWrite(removePath, waitForCooldown = true) {
            executeHttp(removePath, cookie, body = null, method = "DELETE")
            embeddedShelves = embeddedShelves - fromPocketId - toPocketId
        }
        return SfCloudShelfResult(SfCloudShelfAddition.ADDED, "已移动至目标书架分组")
    }

    suspend fun readingHistory(cookie: String, page: Int = 1, size: Int = 20): List<SfReadingFootprint> {
        requireLoginCookie(cookie)
        require(page > 0 && size in 1..50)
        val p0 = page - 1
        return try {
            val data = request(
                "user/readingHistory?page=$p0&size=$size&expand=novel,bigNovelCover,lastReadChapter",
                cookie
            ).first
            SfProtocol.parseReadingFootprints(data)
        } catch (e: SfException) {
            if (!isUnsupportedStatusError(e)) throw e
            try {
                val fallback = request(
                    "user/readHistory?page=$p0&size=$size&expand=novel,bigNovelCover,lastReadChapter",
                    cookie
                ).first
                SfProtocol.parseReadingFootprints(fallback)
            } catch (fallbackError: SfException) {
                if (isUnsupportedStatusError(fallbackError)) {
                    throw SfException(SfFailureKind.INVALID, "当前官方接口暂不支持拉取云端阅读足迹，可参考本机「继续阅读」")
                }
                throw fallbackError
            }
        }
    }

    suspend fun authorDynamics(
        authorAccountId: String,
        page: Int = 1,
        size: Int = 20,
        cookie: String = ""
    ): List<SfAuthorDynamic> {
        require(authorAccountId.matches(Regex("\\d+")) && page > 0 && size in 1..50) { "无效作者账号编号" }
        val p0 = page - 1
        return try {
            val data = request("users/$authorAccountId/dynamics?page=$p0&size=$size&expand=novel", cookie).first
            SfProtocol.parseAuthorDynamics(data)
        } catch (e: SfException) {
            if (isUnsupportedStatusError(e)) {
                throw SfException(SfFailureKind.INVALID, "该作者动态接口暂不可用（${e.message.orEmpty()}）")
            }
            throw e
        }
    }

    suspend fun authorFollowState(cookie: String, authorAccountId: String): Boolean? {
        if (cookie.isBlank() || !authorAccountId.matches(Regex("\\d+"))) return null
        return try {
            val data = request("users/$authorAccountId?expand=isAttention", cookie).first
            SfProtocol.parseFollowState(data)
        } catch (e: CancellationException) {
            throw e
        } catch (_: SfException) {
            null
        }
    }

    suspend fun setAuthorFollow(
        cookie: String,
        authorAccountId: String,
        follow: Boolean
    ): SfFollowResult {
        requireLoginCookie(cookie)
        require(authorAccountId.matches(Regex("\\d+"))) { "缺少有效作者账号 ID，无法执行关注操作" }
        return if (follow) {
            val body = buildJsonObject {
                put("accountId", authorAccountId.toLongOrNull() ?: 0L)
            }.toString()
            requestWrite("user/follows", cookie, body = body, method = "POST")
            SfFollowResult(followed = true, message = "已关注作者")
        } else {
            requestWrite("user/follows/$authorAccountId", cookie, body = null, method = "DELETE")
            SfFollowResult(followed = false, message = "已取消关注")
        }
    }

    // endregion

    suspend fun novelComments(
        novelId: String,
        page: Int = 1,
        size: Int = 20,
        kind: SfReviewKind = SfReviewKind.SHORT
    ): List<SfComment> {
        val numId = novelId.removePrefix("sf:")
        require(numId.matches(Regex("\\d+"))) { "无效书号" }
        val p0 = (page - 1).coerceAtLeast(0)
        val path = when (kind) {
            SfReviewKind.SHORT -> "novels/$numId/Cmts?page=$p0&size=$size&type=clear&sort=smart&replyUserId=0"
            SfReviewKind.LONG -> "novels/$numId/lcmts?page=$p0&size=$size&sort=addtime&charlen=2000"
        }
        return SfProtocol.parseNovelComments(request(path).first, kind)
    }

    fun parseNovelComments(data: JsonElement): List<SfComment> = SfProtocol.parseNovelComments(data)

    suspend fun comicTypes(): List<SfCategory> =
        SfComicLibrary.parseApiComicTypes(request("comictypes").first)

    suspend fun comicCatalog(categoryId: Int? = null, page: Int = 1, size: Int = 20): List<SfComic> {
        require(page > 0 && size in 1..50)
        val p0 = page - 1
        val tidQuery = categoryId?.let { "&tid=$it" }.orEmpty()
        val data = request("comics?page=$p0&size=$size$tidQuery&expand=typeName,comicType,intro,authorName").first
        return SfComicLibrary.parseApiComicList(data)
    }

    suspend fun comicSearch(keyword: String, page: Int = 1, size: Int = 20): List<SfComic> {
        require(page > 0 && size in 1..50)
        val q = URLEncoder.encode(keyword.trim(), "UTF-8")
        val p0 = page - 1
        val data = request("search/comics/result?q=$q&page=$p0&size=$size&expand=typeName,comicType,intro,authorName").first
        val list = (data as? JsonObject)?.get("comics") ?: data
        return SfComicLibrary.parseApiComicList(list)
    }

    suspend fun comicDetail(comicId: String): SfComicInfo {
        require(comicId.matches(Regex("\\d+"))) { "无效漫画编号" }
        val meta = request("comics/$comicId?expand=typeName,comicType,intro,authorName").first.jsonObject
        val chaps = request("comics/$comicId/chaps").first
        return SfComicLibrary.parseApiComicDetail(meta, chaps)
    }
}
