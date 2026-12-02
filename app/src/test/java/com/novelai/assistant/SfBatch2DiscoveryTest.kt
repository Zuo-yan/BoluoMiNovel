package com.novelai.assistant

import com.novelai.assistant.data.sf.SfApi
import com.novelai.assistant.data.sf.SfBookDetail
import com.novelai.assistant.data.sf.SfBookListDetail
import com.novelai.assistant.data.sf.SfBookListEntry
import com.novelai.assistant.data.sf.SfBookListPage
import com.novelai.assistant.data.sf.SfBrowseFilter
import com.novelai.assistant.data.sf.SfComment
import com.novelai.assistant.data.sf.SfException
import com.novelai.assistant.data.sf.SfFailureKind
import com.novelai.assistant.data.sf.SfFinishFilter
import com.novelai.assistant.data.sf.SfProtocol
import com.novelai.assistant.data.sf.SfResponse
import com.novelai.assistant.data.sf.SfSearchHistoryCodec
import com.novelai.assistant.data.sf.SfSearchResult
import com.novelai.assistant.data.sf.SfTransport
import com.novelai.assistant.data.sf.SfWordCountFilter
import com.novelai.assistant.ui.discover.SF_BOOK_LIST_PAGE_SIZE
import com.novelai.assistant.ui.discover.SfReviewAiAdvisor
import com.novelai.assistant.ui.discover.mergeDistinctBrowsePage
import com.novelai.assistant.ui.discover.resolveBookListInitialState
import com.novelai.assistant.ui.discover.resolveReviewAiMaxTokens
import com.novelai.assistant.ui.reader.Paginator
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SfBatch2DiscoveryTest {
    private val device = SfProtocol.COMPATIBLE_DEVICE
    private fun ok(data: String) = SfResponse(200, """{"status":{"httpCode":200},"data":$data}""")
    private fun obj(value: String) = Json.parseToJsonElement(value).jsonObject

    private fun hasUnpairedSurrogate(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= text.length || !Character.isLowSurrogate(text[i + 1])) return true
                i += 2
            } else if (Character.isLowSurrogate(c)) {
                return true
            } else {
                i++
            }
        }
        return false
    }

    // -------------------------------------------------------------------------
    // 1. 长书评 AI 无剧透排雷 Prompt 构造、安全截断与严格结构解析
    // -------------------------------------------------------------------------

    @Test
    fun reviewAiPromptEnforcesNoSpoilerAndTruncatesSafely() {
        val detail = SfBookDetail(
            id = "540307",
            title = "凤傲天小说里的黄毛反派也想幸福",
            author = "子与我非鱼",
            cover = null,
            intro = "简介内容".repeat(200),
            tags = listOf("变身", "反派", "日常"),
            typeName = "魔幻",
            isFinish = false,
            charCount = 1_500_000L
        )
        val longReviews = (1..15).map { idx ->
            SfComment(
                id = "L$idx",
                displayName = "读者$idx",
                avatar = null,
                content = "第${idx}条长书评：" + "文笔流畅角色立体但前期节奏偏慢。".repeat(40),
                createTime = "2026-10-20 12:00:00",
                favCount = idx * 3,
                replyNum = idx,
                title = "长评标题$idx"
            )
        }
        val shortReviews = listOf(
            SfComment("S1", "短评读者", null, "短评内容不应该在长评充足时混入", "2026-10-20")
        )

        val payload = SfReviewAiAdvisor.buildPromptPayload(
            detail = detail,
            bookTitle = detail.title,
            longReviews = longReviews,
            shortReviews = shortReviews,
            maxReviews = 10,
            maxSingleReviewChars = 120,
            maxTotalReviewChars = 900
        )

        assertNotNull(payload)
        payload!!
        assertEquals(2, payload.messages.size)
        assertEquals("system", payload.messages[0].role)
        assertEquals("user", payload.messages[1].role)
        assertTrue(payload.messages[0].content.contains("严禁剧透"))
        assertTrue(payload.messages[0].content.contains("【看点】"))
        assertTrue(payload.messages[0].content.contains("【潜在雷点】"))
        assertTrue(payload.includedLongCount in 1..10)
        assertEquals(0, payload.includedShortCount)
        assertFalse(payload.messages[1].content.contains("短评内容不应该"))
        assertTrue(payload.messages[1].content.contains("…"))
        // 总长度受控，不会被 15 条超长书评撑爆上下文
        assertTrue(payload.messages[1].content.length < 2200)
    }

    @Test
    fun reviewAiPromptSupplementsShortReviewsWhenLongReviewsAreScarce() {
        val longReviews = listOf(
            SfComment("L1", "甲", null, "唯一一条长书评，写得很详细。", "2026-10-20", title = "读后感")
        )
        val shortReviews = listOf(
            SfComment("S1", "乙", null, "节奏偏慢热，但人物讨喜", "2026-10-20"),
            SfComment("S2", "丙", null, "注意有轻微虐点", "2026-10-20")
        )
        val payload = SfReviewAiAdvisor.buildPromptPayload(
            detail = null,
            bookTitle = "测试作品",
            longReviews = longReviews,
            shortReviews = shortReviews
        )
        assertNotNull(payload)
        assertEquals(1, payload!!.includedLongCount)
        assertEquals(2, payload.includedShortCount)
        assertEquals("基于 1 条长书评与 2 条简评", payload.sourceLabel)
        assertTrue(payload.messages[1].content.contains("[长书评]"))
        assertTrue(payload.messages[1].content.contains("[简评]"))
    }

    @Test
    fun reviewAiPromptReturnsNullWhenNoReviewsExist() {
        val payload = SfReviewAiAdvisor.buildPromptPayload(
            detail = null,
            bookTitle = "空书评书",
            longReviews = listOf(SfComment("1", "甲", null, "   ", "2026-10-20")),
            shortReviews = emptyList()
        )
        assertNull(payload)
    }

    @Test
    fun unicodeCodePointTruncationNeverSplitsEmojiSurrogatePairs() {
        val emojiText = "推荐🔥🎉🚀🌟📚✨💎🎯"
        for (limit in 2..10) {
            val truncated = SfReviewAiAdvisor.truncateText(emojiText, limit)
            assertFalse("Unpaired surrogate at limit=$limit", hasUnpairedSurrogate(truncated))
            assertTrue(truncated.codePointCount(0, truncated.length) <= limit)
        }

        val longEmojiQuery = "🔥".repeat(75)
        val normalizedHistory = SfSearchHistoryCodec.normalize(longEmojiQuery)
        assertFalse(hasUnpairedSurrogate(normalizedHistory))
        assertEquals(SfSearchHistoryCodec.MAX_QUERY_LENGTH, normalizedHistory.codePointCount(0, normalizedHistory.length))
        // 搜索请求本身不强行套用 60 字历史截断
        assertEquals(75, SfSearchHistoryCodec.normalizeQueryForSearch(longEmojiQuery).codePointCount(0, longEmojiQuery.length))
    }

    @Test
    fun reviewAiSummaryParserRequiresExplicitHeaderBoundariesAndDoesNotSplitProse() {
        val structured = SfReviewAiAdvisor.parseSummary(
            rawText = """
                【看点】
                - 人物塑造扎实，反派视角新鲜
                风格偏轻松，节奏慢热但耐看
                雷点不多，整体好评
                【风格定位】
                轻松日常向轻小说，节奏偏慢热
                【潜在雷点】
                - 前 30 章铺垫较长
                【适合读者】
                喜欢反套路人设与细腻互动的读者
            """.trimIndent(),
            reviewCount = 6,
            sourceLabel = "基于 6 条长书评",
            modelLabel = "DeepSeek · deepseek-chat"
        )
        assertTrue(structured.hasStructuredSections)
        // 普通句子“风格偏轻松…”与“雷点不多…”必须留在【看点】内，不得被误切为独立分段标题
        assertTrue(structured.highlights.contains("风格偏轻松，节奏慢热但耐看"))
        assertTrue(structured.highlights.contains("雷点不多，整体好评"))
        assertEquals("轻松日常向轻小说，节奏偏慢热", structured.styleTone)
        assertEquals("- 前 30 章铺垫较长", structured.potentialMines)
        assertTrue(structured.targetAudience.contains("反套路"))

        val markdownStyle = SfReviewAiAdvisor.parseSummary(
            rawText = """
                ### 1. **看点**：世界观宏大
                **潜在雷点**：更新偏慢
            """.trimIndent()
        )
        assertTrue(markdownStyle.hasStructuredSections)
        assertEquals("世界观宏大", markdownStyle.highlights)
        assertEquals("更新偏慢", markdownStyle.potentialMines)

        val unstructured = SfReviewAiAdvisor.parseSummary("风格偏轻松，这是一段未按模板分段的自由总结文本。")
        assertFalse(unstructured.hasStructuredSections)
    }

    // -------------------------------------------------------------------------
    // 2. 相关书单详情、头像白名单与分页边界
    // -------------------------------------------------------------------------

    @Test
    fun bookListDetailAndEntriesParseRealSchemaAndSanitizeNonHttpAvatar() = runBlocking {
        val paths = mutableListOf<String>()
        val api = SfApi(SfTransport { path, headers, body ->
            assertNull(headers["Cookie"])
            assertNull(body)
            paths += path
            when {
                path == "bookList/1036?expand=user" -> ok(
                    """{
                        "bookListID": 1036,
                        "title": "高口碑轻小说精选",
                        "summary": "精选慢热剧情流<br>欢迎补充",
                        "markNum": 657,
                        "recommendNum": 286,
                        "novelNum": 13,
                        "lastUpdateDateTime": "2026-09-28T10:19:12",
                        "user": {
                            "nickName": "黑曜石CRY",
                            "expand": {"avatar": "https://rss.sfacg.com/avatar.jpg"}
                        }
                    }"""
                )
                path == "bookList/2048?expand=user" -> ok(
                    """{
                        "bookListID": 2048,
                        "title": "本地路径头像过滤测试",
                        "novelNum": 2,
                        "user": {"nickName": "测试单主", "avatar": "file:///data/local/tmp/avatar.png"}
                    }"""
                )
                path == "bookList/1036/novel?page=1&size=20" -> ok(
                    """{
                        "items": [
                            {
                                "recordID": 18398,
                                "novelID": 730611,
                                "recommendNum": 95,
                                "summary": "文笔不错，节奏舒适",
                                "novels": {
                                    "novelId": 730611,
                                    "novelName": "恶役少爷怎么可能会是圣女？",
                                    "authorName": "漢唐歸來",
                                    "novelCover": "https://rss.sfacg.com/cover1.jpg",
                                    "markCount": 91623,
                                    "viewTimes": 33879449,
                                    "charCount": 3038689,
                                    "isFinish": false
                                }
                            },
                            {
                                "recordID": 18399,
                                "novelID": 730611,
                                "recommendNum": 1,
                                "summary": "重复条目应去重",
                                "novels": {"novelId": 730611, "novelName": "重复"}
                            },
                            {
                                "recordID": 18400,
                                "novelID": 155640,
                                "recommendNum": 42,
                                "summary": "经典完结佳作",
                                "novels": {
                                    "novelId": 155640,
                                    "novelName": "血姬与骑士",
                                    "authorName": "蒸汽姬一只",
                                    "charCount": 3725152,
                                    "isFinish": true
                                }
                            }
                        ]
                    }"""
                )
                else -> error("Unexpected path: $path")
            }
        }, device)

        val detail = api.bookListDetail("1036")
        assertEquals("1036", detail.id)
        assertEquals("高口碑轻小说精选", detail.title)
        assertEquals("精选慢热剧情流\n欢迎补充", detail.summary)
        assertEquals("黑曜石CRY", detail.author)
        assertEquals("https://rss.sfacg.com/avatar.jpg", detail.authorAvatar)
        assertEquals(657, detail.markCount)
        assertEquals(286, detail.recommendCount)
        assertEquals(13, detail.totalBooks)
        assertEquals("2026-09-28 10:19:12", detail.lastUpdateTime)

        val localAvatarDetail = api.bookListDetail("2048")
        assertNull(localAvatarDetail.authorAvatar)

        val entries = api.bookListNovels("1036", page = 2, size = 20)
        assertEquals(2, entries.size)
        assertEquals("730611", entries[0].book.id)
        assertEquals("文笔不错，节奏舒适", entries[0].note)
        assertEquals(95, entries[0].recommendCount)
        assertEquals(3038689L, entries[0].book.charCount)
        assertEquals(false, entries[0].book.isFinish)
        assertEquals("155640", entries[1].book.id)
        assertEquals(true, entries[1].book.isFinish)
        assertEquals(
            listOf("bookList/1036?expand=user", "bookList/2048?expand=user", "bookList/1036/novel?page=1&size=20"),
            paths
        )
    }

    @Test
    fun bookListRejectsInvalidIdsEmptyObjectAndMismatchedDetailId() = runBlocking {
        var calls = 0
        val api = SfApi(SfTransport { path, _, _ ->
            calls++
            if (path.contains("9999")) ok("""{"bookListID":1234,"title":"错位ID"}""") else ok("{}")
        }, device)
        try {
            api.bookListDetail("../bad")
            fail()
        } catch (_: IllegalArgumentException) {
        }
        try {
            api.bookListNovels("abc")
            fail()
        } catch (_: IllegalArgumentException) {
        }
        assertEquals(0, calls)

        try {
            api.bookListDetail("1036")
            fail("Empty object must throw INVALID")
        } catch (e: SfException) {
            assertEquals(SfFailureKind.INVALID, e.kind)
        }
        try {
            api.bookListDetail("9999")
            fail("Mismatched bookListID must throw INVALID")
        } catch (e: SfException) {
            assertEquals(SfFailureKind.INVALID, e.kind)
        }
        try {
            api.bookListNovels("1036")
            fail("Malformed object without items/novels should throw INVALID")
        } catch (e: SfException) {
            assertEquals(SfFailureKind.INVALID, e.kind)
        }
    }

    @Test
    fun reviewAiMaxTokensNeverRaisesUserConfiguredLowerLimit() {
        assertEquals(128, resolveReviewAiMaxTokens(128))
        assertEquals(512, resolveReviewAiMaxTokens(512))
        assertEquals(1536, resolveReviewAiMaxTokens(4096))
        assertEquals(1536, resolveReviewAiMaxTokens(0))
        assertEquals(1536, resolveReviewAiMaxTokens(-1))
    }

    @Test
    fun bookListInitialStatePreservesHasMoreWhenDetailIsNullAndUsesRawCount() = runBlocking {
        val fullFirstPage = (1..SF_BOOK_LIST_PAGE_SIZE).map { idx ->
            SfBookListEntry(SfSearchResult("$idx", "作品$idx", "作者", null))
        }
        // remoteDetail == null 且无缓存，首屏 20 条应保持 totalBooks == 0 与 hasMore == true
        val unknownTotalState = resolveBookListInitialState(
            listId = "1036",
            remoteDetail = null,
            previewDetail = null,
            fetchedPage = SfBookListPage(entries = fullFirstPage, rawCount = SF_BOOK_LIST_PAGE_SIZE),
            novelsError = null
        )
        assertEquals(0, unknownTotalState.detail?.totalBooks)
        assertEquals(SF_BOOK_LIST_PAGE_SIZE, unknownTotalState.entries.size)
        assertTrue(unknownTotalState.hasMore)
        assertNull(unknownTotalState.fallbackNotice)

        // 服务端返回 20 条但含 1 条重复（去重后 19 条），按原始 rawCount == 20 仍继续保留 hasMore == true
        val withOneDuplicate = (1..19).map { idx ->
            """{"recordID":$idx,"novelID":$idx,"novels":{"novelId":$idx,"novelName":"书$idx"}}"""
        } + """{"recordID":20,"novelID":1,"novels":{"novelId":1,"novelName":"书1重复"}}"""
        val api = SfApi(SfTransport { path, _, _ ->
            if (path.contains("bookList/1036/novel")) ok("""{"items":[${withOneDuplicate.joinToString(",")}]}""")
            else ok("""{"items":[{"bad":1},{"bad":2}]}""")
        }, device)
        val parsedPage = api.bookListNovelsPage("1036", page = 1, size = SF_BOOK_LIST_PAGE_SIZE)
        assertEquals(19, parsedPage.entries.size)
        assertEquals(20, parsedPage.rawCount)
        val duplicatePageState = resolveBookListInitialState(
            listId = "1036",
            remoteDetail = null,
            previewDetail = null,
            fetchedPage = parsedPage,
            novelsError = null
        )
        assertTrue(duplicatePageState.hasMore)

        // 非空响应但条目全部无效，必须抛出 INVALID，绝不误判为空书单
        try {
            api.bookListNovelsPage("2048", page = 1, size = SF_BOOK_LIST_PAGE_SIZE)
            fail("Non-empty items array with zero parseable entries must throw INVALID")
        } catch (e: SfException) {
            assertEquals(SfFailureKind.INVALID, e.kind)
        }

        val stalePreview = SfBookListDetail(
            id = "1036",
            title = "缓存书单",
            summary = "简介",
            author = "单主",
            totalBooks = 3,
            entries = listOf(SfBookListEntry(SfSearchResult("1", "旧预览", "作者", null)))
        )
        // 远端作品接口成功返回空列表：必须展示空态，不能回退显示旧预览
        val emptySuccess = resolveBookListInitialState(
            listId = "1036",
            remoteDetail = stalePreview.copy(entries = emptyList(), totalBooks = 0),
            previewDetail = stalePreview,
            fetchedPage = SfBookListPage(entries = emptyList(), rawCount = 0),
            novelsError = null
        )
        assertTrue(emptySuccess.entries.isEmpty())
        assertFalse(emptySuccess.hasMore)
        assertNull(emptySuccess.fallbackNotice)
        assertNull(emptySuccess.error)

        // 远端作品接口失败：优雅降级展示缓存预览并给出明确提示
        val failureFallback = resolveBookListInitialState(
            listId = "1036",
            remoteDetail = null,
            previewDetail = stalePreview,
            fetchedPage = null,
            novelsError = "请求超时"
        )
        assertEquals(1, failureFallback.entries.size)
        assertFalse(failureFallback.hasMore)
        assertNotNull(failureFallback.fallbackNotice)
        assertTrue(failureFallback.fallbackNotice!!.contains("请求超时"))
    }

    // -------------------------------------------------------------------------
    // 3. 榜单维度扩展、首页去重/分页停止、完结/字数筛选与搜索热词
    // -------------------------------------------------------------------------

    @Test
    fun expandedRankRoutesMapToVerifiedEndpoints() {
        assertTrue(SfApi.buildRankRoute("all", 1, 20).startsWith("ranks/all/novels?page=0&size=20&rtype=sale&ntype=origin"))
        assertTrue(SfApi.buildRankRoute("newhit", 2, 20).startsWith("ranks/all/novels?page=1&size=20&rtype=newhit&ntype=origin"))
        assertTrue(SfApi.buildRankRoute("ticket", 1, 20).startsWith("ranks/month/novels?page=0&size=20&rtype=ticket&ntype=origin"))
        assertTrue(SfApi.buildRankRoute("mark", 1, 20).startsWith("ranks/all/novels?page=0&size=20&rtype=mark&ntype=origin"))
        assertTrue(SfApi.buildRankRoute("month", 1, 20).startsWith("ranks/month/novels?page=0&size=20&rtype=view&ntype=origin"))
        assertTrue(SfApi.buildRankRoute("week", 1, 20).startsWith("ranks/week/novels?page=0&size=20&rtype=mark&ntype=origin"))
        assertTrue(SfApi.buildRankRoute("finish", 1, 20).startsWith("novels/0/sysTags/novels?page=0&size=20&sort=viewtimes&isfinish=is"))
        assertTrue(SfApi.buildRankRoute("latest", 1, 20).startsWith("novels/0/sysTags/novels?page=0&size=20&sort=updatetime"))
    }

    @Test
    fun browsePaginationDeduplicatesFirstPageAndStopsOnDuplicateOnlyNextPage() {
        val rawFirstPage = listOf(
            SfSearchResult("1", "书1", "作者", null),
            SfSearchResult("2", "书2", "作者", null),
            SfSearchResult("1", "书1重复", "作者", null)
        )
        val (firstMerged, firstHasMore) = mergeDistinctBrowsePage(emptyList(), rawFirstPage, pageSize = 3)
        assertEquals(listOf("1", "2"), firstMerged.map { it.id })
        assertTrue(firstHasMore)

        // 下一页虽然返回满页 3 条，但全部已存在 -> 无净新增，必须立即停止分页
        val duplicateNextPage = listOf(
            SfSearchResult("1", "书1", "作者", null),
            SfSearchResult("2", "书2", "作者", null),
            SfSearchResult("2", "书2重复", "作者", null)
        )
        val (secondMerged, secondHasMore) = mergeDistinctBrowsePage(firstMerged, duplicateNextPage, pageSize = 3)
        assertEquals(listOf("1", "2"), secondMerged.map { it.id })
        assertFalse(secondHasMore)
    }

    @Test
    fun browseFilterRouteIncludesFinishAndWordCountParams() {
        val filter = SfBrowseFilter(
            categoryId = 21,
            tagIds = setOf(58, 22),
            finishFilter = SfFinishFilter.FINISHED,
            wordCountFilter = SfWordCountFilter.W50_TO_100
        )
        assertTrue(filter.active)
        assertEquals(4, filter.activeSheetFilterCount)

        val route = SfApi.buildBrowseFilterRoute(filter, page = 2, size = 20, sort = "updatetime")
        assertTrue(route.startsWith("novels/21/sysTags/novels?page=1&size=20&sort=updatetime"))
        assertTrue(route.contains("&systagids=22,58"))
        assertTrue(route.contains("&isfinish=is"))
        assertTrue(route.contains("&charcountbegin=500000&charcountend=1000000"))

        val serialOverMillion = SfBrowseFilter(
            finishFilter = SfFinishFilter.SERIALIZING,
            wordCountFilter = SfWordCountFilter.OVER_100W
        )
        assertTrue(serialOverMillion.active)
        val route2 = SfApi.buildBrowseFilterRoute(serialOverMillion, page = 1)
        assertTrue(route2.startsWith("novels/0/sysTags/novels?"))
        assertTrue(route2.contains("&isfinish=not"))
        assertTrue(route2.contains("&charcountbegin=1000000&charcountend=0"))
        assertFalse(route2.contains("systagids="))

        val under30w = SfBrowseFilter(wordCountFilter = SfWordCountFilter.UNDER_30W)
        val route3 = SfApi.buildBrowseFilterRoute(under30w, page = 1)
        assertTrue(route3.contains("&charcountbegin=0&charcountend=300000"))
        assertFalse(route3.contains("isfinish="))
    }

    @Test
    fun hotSearchWordsParsesAndDeduplicatesOfficialEndpoint() = runBlocking {
        var requestedPath = ""
        val api = SfApi(SfTransport { path, headers, _ ->
            assertNull(headers["Cookie"])
            requestedPath = path
            ok("""["异世界","  龙姬 ","异世界","","变身"]""")
        }, device)
        val words = api.hotSearchWords()
        assertEquals("search/hotwords", requestedPath)
        assertEquals(listOf("异世界", "龙姬", "变身"), words)
    }

    // -------------------------------------------------------------------------
    // 4. 章节「作者的话」保留、过滤外部 <img> 且不偏移正文段落索引
    // -------------------------------------------------------------------------

    @Test
    fun chapterAppendsAuthorTalkStripsExternalImgAndPreservesBodyParagraphIndices() = runBlocking {
        val paths = mutableListOf<String>()
        val api = SfApi(SfTransport { path, _, _ ->
            paths += path
            ok(
                """{
                    "content": "第一段正文\n第二段正文\n第三段正文",
                    "expand": {
                        "authorTalk": "感谢大家的月票！<img src=\"https://evil.example/tracker.png\"/><br>明天加更一章。",
                        "tsukkomi": [{"row": 0, "count": 5}, {"row": 2, "count": 3}]
                    }
                }"""
            )
        }, device)

        val text = api.chapter("6367390", "", false) { it }
        val (textWithComments, summaries) = api.chapterWithComments("6367390", "", false) { it }

        assertTrue(paths[0].contains("authorTalk"))
        assertTrue(paths[1].contains("authorTalk"))
        assertEquals(text, textWithComments)
        assertTrue(text.contains("【作者的话】\n感谢大家的月票！\n明天加更一章。"))
        assertFalse(text.contains("[img]"))
        assertFalse(text.contains("evil.example"))

        // 验证正文段落 0..2 的行号与服务端 tsukkomi.row 完全对齐
        val rows = Paginator.splitParagraphs(text)
        assertEquals("第一段正文", rows[0])
        assertEquals("第二段正文", rows[1])
        assertEquals("第三段正文", rows[2])
        assertEquals(listOf(0, 2), summaries.map { it.row })
    }

    @Test
    fun chapterAuthorNoteFallsThroughImageOnlyFieldAndDoesNotDropShortMatchingTail() {
        val plain = SfProtocol.content(obj("""{"content":"纯正文","expand":{"authorTalk":"   "}}""")) { it }
        assertEquals("纯正文", plain)
        assertFalse(plain.contains(SfProtocol.AUTHOR_NOTE_HEADER))

        // authorTalk 仅含 HTML <img> 或 BBCode [img] 清洗后为空，应顺延提取 authorSay
        val fallthrough = SfProtocol.content(
            obj("""{"content":"正文","expand":{"authorTalk":"<img src='https://x.test/a.jpg'/>[img=300,200]https://evil.test/b.png[/img]"},"authorSay":"顺延作者留言"}""")
        ) { it }
        assertEquals("正文\n\n【作者的话】\n顺延作者留言", fallthrough)
        assertFalse(fallthrough.contains("[img"))
        assertFalse(fallthrough.contains("evil.test"))

        // 混合正文与 BBCode [IMG]...[/IMG] 时仅保留纯文本附言
        val mixedBbImg = SfProtocol.content(
            obj("""{"content":"正文","expand":{"authorTalk":"求月票！[IMG]https://evil.test/track.gif[/IMG]明天继续"}}""")
        ) { it }
        assertEquals("正文\n\n【作者的话】\n求月票！明天继续", mixedBbImg)

        // 即使正文末尾碰巧以“谢谢”结尾，也不能误省略简短的作者附言“谢谢”
        val shortTail = SfProtocol.content(
            obj("""{"content":"她轻声说了声谢谢","expand":{"authorTalk":"谢谢"}}""")
        ) { it }
        assertEquals("她轻声说了声谢谢\n\n【作者的话】\n谢谢", shortTail)

        val fromNotes = SfProtocol.content(obj("""{"content":"正文","expand":{"notes":"<p>章末留言</p>"}}""")) { it }
        assertEquals("正文\n\n【作者的话】\n章末留言", fromNotes)
    }

    // -------------------------------------------------------------------------
    // 5. 搜索历史去重、置顶、删除、上限截断与联想过滤
    // -------------------------------------------------------------------------

    @Test
    fun searchHistoryCodecDeduplicatesCapsRemovesAndSuggests() {
        var list = emptyList<String>()
        list = SfSearchHistoryCodec.record(list, "  异世界   冒险  ")
        list = SfSearchHistoryCodec.record(list, "血姬")
        list = SfSearchHistoryCodec.record(list, "异世界 冒险") // 去重并置顶
        list = SfSearchHistoryCodec.record(list, "   ") // 空白忽略
        assertEquals(listOf("异世界 冒险", "血姬"), list)

        // 超过上限 12 条时截断最旧记录
        for (i in 1..15) {
            list = SfSearchHistoryCodec.record(list, "关键词$i")
        }
        assertEquals(SfSearchHistoryCodec.MAX_HISTORY_ITEMS, list.size)
        assertEquals("关键词15", list.first())
        assertFalse(list.contains("血姬"))

        // 单条删除
        val afterRemove = SfSearchHistoryCodec.remove(list, "关键词14")
        assertEquals(11, afterRemove.size)
        assertFalse(afterRemove.contains("关键词14"))

        // 联想过滤（不返回与输入完全一致的词）
        val suggestions = SfSearchHistoryCodec.filterSuggestions(
            listOf("恶役少爷", "恶役大小姐", "血姬与骑士", "恶役"),
            "恶役"
        )
        assertEquals(listOf("恶役少爷", "恶役大小姐"), suggestions)

        // JSON 编解码往返与异常容错
        val encoded = SfSearchHistoryCodec.encode(listOf("血姬", "血姬", "  ", "英雄再临"))
        assertEquals(listOf("血姬", "英雄再临"), SfSearchHistoryCodec.decode(encoded))
        assertEquals(emptyList<String>(), SfSearchHistoryCodec.decode("not-valid-json"))
        assertEquals(emptyList<String>(), SfSearchHistoryCodec.decode(null))
    }
}
