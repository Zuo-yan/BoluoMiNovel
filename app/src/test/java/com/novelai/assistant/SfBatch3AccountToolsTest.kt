package com.novelai.assistant

import com.novelai.assistant.data.sf.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class SfBatch3AccountToolsTest {
    private val device = SfProtocol.COMPATIBLE_DEVICE
    private fun ok(data: String) = SfResponse(200, """{"status":{"httpCode":200},"data":$data}""")
    private fun obj(value: String) = Json.parseToJsonElement(value).jsonObject

    @Test
    fun interactiveWriteEndpointsSendExpectedRoutesPayloadsAndHandleFallbacks() = runBlocking {
        var clock = 10_000L
        val guard = SfRequestGuard(now = { clock }, wait = {})
        val calls = mutableListOf<Triple<String, String, String?>>()
        val api = SfApi(
            transport = object : SfTransport {
                override suspend fun exchange(path: String, headers: Map<String, String>, body: String?): SfResponse =
                    error("Must pass method")

                override suspend fun exchange(
                    path: String,
                    headers: Map<String, String>,
                    body: String?,
                    method: String
                ): SfResponse {
                    assertEquals("test-cookie", headers["Cookie"])
                    calls += Triple(method, path, body)
                    return when {
                        method == "POST" && path == "chaps/0/6367390/tsukkomis" ->
                            ok("""{"tsukkomiId":9001,"row":3,"content":"吐槽正文","postDate":"2026-12-02T10:00:00"}""")
                        method == "POST" && path == "tsukkomis/9001/replys" ->
                            ok("""{}""") // 兼容仅返回空对象成功
                        method == "POST" && path == "tsukkomis/9001/favs" ->
                            ok("""{"favNum":28}""")
                        method == "POST" && path == "novels/155640/Cmts" ->
                            ok("""{"cmt":{"commentId":7002,"content":"神作","favCount":1}}""")
                        method == "POST" && path == "cmts/7002/favs" ->
                            SfResponse(204, "") // 兼容 204 无响应体返回 null
                        else -> error("Unexpected call: $method $path")
                    }
                }
            },
            device = device,
            guard = guard
        )

        val account = SfAccount("42", "测试读者", vipLevel = 2)
        val postedComment = api.postParagraphComment("test-cookie", "6367390", " 吐槽正文 ", row = 3, fallbackAccount = account)
        assertEquals("9001", postedComment.id)
        assertEquals(3, postedComment.row)
        assertEquals("吐槽正文", postedComment.content)

        clock += 2_600L
        val postedReply = api.replyParagraphComment("test-cookie", "9001", "楼中楼回复", fallbackAccount = account)
        assertTrue(postedReply.id.startsWith("local-reply-"))
        assertEquals("测试读者", postedReply.displayName)
        assertEquals("楼中楼回复", postedReply.content)

        clock += 2_600L
        assertEquals(28, api.likeParagraphComment("test-cookie", "9001"))

        clock += 2_600L
        val novelComment = api.postNovelComment("test-cookie", "sf:155640", "神作", fallbackAccount = account)
        assertEquals("7002", novelComment.id)
        assertEquals("神作", novelComment.content)

        clock += 2_600L
        assertNull(api.likeNovelComment("test-cookie", "7002"))

        assertEquals(5, calls.size)
        assertEquals("POST", calls[0].first)
        assertTrue(obj(calls[0].third!!)["row"].toString() == "3")
    }

    @Test
    fun requestWriteEnforcesCooldownAndKeepsReadsAt300msGap() = runBlocking {
        var clock = 1_000L
        val waited = mutableListOf<Long>()
        val guard = SfRequestGuard(
            now = { clock },
            wait = { ms ->
                waited += ms
                clock += ms
            }
        )
        var writeCount = 0
        var readCount = 0

        guard.requestWrite("user/tasks/1", cooldownMs = 2_500L) { writeCount++ }
        assertEquals(1, writeCount)
        assertTrue(guard.writeCooldownRemainingMillis() in 1..2_500L)

        // 写冷却期内再次写请求应立即被 COOLDOWN 拦截
        clock += 1_000L
        try {
            guard.requestWrite("user/tasks/2", cooldownMs = 2_500L) { writeCount++ }
            fail("Expected COOLDOWN")
        } catch (e: SfException) {
            assertEquals(SfFailureKind.COOLDOWN, e.kind)
            assertEquals(1_500L, e.retryAfterMillis)
        }
        assertEquals(1, writeCount)

        // 写冷却期内只读请求仍保持 300ms REQUEST_GAP，不被 2500ms 写冷却阻塞
        guard.request("novels/155640") { readCount++ }
        assertEquals(1, readCount)
        guard.request("novels/155640") { readCount++ }
        assertEquals(2, readCount)
        assertEquals(listOf(SfRequestGuard.REQUEST_GAP), waited)

        // 超过 2500ms 冷却后写请求恢复
        clock += 1_600L
        guard.requestWrite("user/tasks/2", cooldownMs = 2_500L) { writeCount++ }
        assertEquals(2, writeCount)
    }

    @Test
    fun rateLimitDuringRecoveryCannotShortenActiveRiskProtection() = runBlocking {
        val now = 10_000L
        val riskExpiry = now + SfRequestGuard.RISK_COOLING
        val guard = SfRequestGuard(
            initial = SfSafetyState(SfFailureKind.RISK, "安全验证", riskExpiry),
            now = { now },
            wait = {}
        )
        try {
            guard.request("user/info", recovery = true) {
                throw SfException(SfFailureKind.RATE_LIMIT, "请求过多", retryAfterMillis = 30_000L)
            }
        } catch (e: SfException) {
            assertEquals(SfFailureKind.RATE_LIMIT, e.kind)
        }
        assertEquals(SfFailureKind.RISK, guard.state.value.kind)
        assertEquals(riskExpiry, guard.state.value.until)
    }

    @Test
    fun requestWriteTripsCircuitBreakerOn1148RiskAnd429RateLimit() = runBlocking {
        // 1. 1148 RISK 熔断
        run {
            var clock = 10_000L
            var calls = 0
            val guard = SfRequestGuard(now = { clock }, wait = {})
            val api = SfApi(
                transport = SfTransport { _, _, _ ->
                    calls++
                    SfResponse(422, """{"status":{"httpCode":422,"errorCode":1148}}""")
                },
                device = device,
                guard = guard
            )
            try {
                api.claimTask("test-cookie", "t1")
                fail("Expected RISK")
            } catch (e: SfException) {
                assertEquals(SfFailureKind.RISK, e.kind)
            }
            assertTrue(guard.state.value.kind == SfFailureKind.RISK)
            clock += 5_000L
            try {
                api.claimTask("test-cookie", "t2")
                fail("Subsequent write must be blocked by circuit breaker")
            } catch (e: SfException) {
                assertEquals(SfFailureKind.RISK, e.kind)
            }
            assertEquals(1, calls)
        }

        // 2. 429 RATE_LIMIT 熔断
        run {
            var clock = 20_000L
            var calls = 0
            val guard = SfRequestGuard(now = { clock }, wait = {})
            val api = SfApi(
                transport = SfTransport { _, _, _ ->
                    calls++
                    SfResponse(429, """{"status":{"httpCode":429}}""", retryAfterMillis = 60_000L)
                },
                device = device,
                guard = guard
            )
            try {
                api.setAuthorFollow("test-cookie", "33542", true)
                fail("Expected RATE_LIMIT")
            } catch (e: SfException) {
                assertEquals(SfFailureKind.RATE_LIMIT, e.kind)
            }
            assertEquals(SfFailureKind.RATE_LIMIT, guard.state.value.kind)
            clock += 5_000L
            try {
                api.setAuthorFollow("test-cookie", "33542", false)
                fail("Subsequent write must be blocked after 429")
            } catch (e: SfException) {
                assertEquals(SfFailureKind.RATE_LIMIT, e.kind)
            }
            assertEquals(1, calls)
        }
    }

    @Test
    fun purchasedNovelsParsesVariantsAndDegradesOn404() = runBlocking {
        val paths = mutableListOf<String>()
        val api = SfApi(
            transport = SfTransport { path, _, _ ->
                paths += path
                if (path.contains("page=0")) {
                    ok(
                        """{"novels":[
                          {"novelId":155640,"novelName":"血姬与骑士","authorName":"漢唐歸來","buyChapCount":45,"lastBuyTime":"2026-12-01T08:00:00"},
                          {"novel":{"novelId":48704,"novelName":"嵌套作品","authorName":"作者B","expand":{"bigNovelCover":"https://img/b.jpg"}},"buyCount":12,"buyTime":"2026-11-30 12:00:00"}
                        ]}"""
                    )
                } else {
                    SfResponse(404, "Not Found")
                }
            },
            device = device
        )

        val list = api.purchasedNovels("test-cookie", page = 1, size = 20)
        assertEquals(2, list.size)
        assertEquals("155640", list[0].id)
        assertEquals(45, list[0].purchasedChapterCount)
        assertEquals("48704", list[1].id)
        assertEquals("https://img/b.jpg", list[1].cover)
        assertEquals(12, list[1].purchasedChapterCount)
        assertTrue(paths[0].startsWith("user/buyNovels?page=0&size=20"))

        try {
            api.purchasedNovels("test-cookie", page = 2, size = 20)
            fail("Expected graceful 404 SfException")
        } catch (e: SfException) {
            assertEquals(SfFailureKind.INVALID, e.kind)
            assertTrue(e.message!!.contains("暂不支持"))
        }
    }

    @Test
    fun couponsDetailFlagsExpiringSoonAndDegradesWhenUnsupported() = runBlocking {
        // 2026-12-02T12:00:00+08:00
        val nowMs = 1796184000_000L
        val api = SfApi(
            transport = SfTransport { path, _, _ ->
                assertTrue(path.startsWith("user/coupons"))
                ok(
                    """[
                      {"couponId":1,"name":"签到代券","remain":50,"totalCoupon":50,"endTime":"2026-12-03T12:00:00"},
                      {"couponId":2,"name":"活动代券","remain":100,"endTime":"2026-12-20T00:00:00"},
                      {"couponId":3,"name":"过期券","remain":20,"endTime":"2026-11-30"}
                    ]"""
                )
            },
            device = device
        )

        val summary = api.coupons("test-cookie", totalFallback = 150, nowMs = nowMs)
        assertTrue(summary.detailsSupported)
        assertEquals(3, summary.items.size)
        assertTrue(summary.items[0].isExpiringSoon)
        assertFalse(summary.items[0].isExpired)
        assertFalse(summary.items[1].isExpiringSoon)
        assertFalse(summary.items[1].isExpired)
        assertTrue(summary.items[2].isExpired)
        assertEquals(150, summary.totalCoupons)

        // 404 降级仅展示总额
        val degradedApi = SfApi(
            transport = SfTransport { _, _, _ -> SfResponse(404, """{"status":{"httpCode":404}}""") },
            device = device
        )
        val degraded = degradedApi.coupons("test-cookie", totalFallback = 360, nowMs = nowMs)
        assertFalse(degraded.detailsSupported)
        assertEquals(360, degraded.totalCoupons)
        assertTrue(degraded.items.isEmpty())
        assertNotNull(degraded.fallbackMessage)
    }

    @Test
    fun signCalendarAndDailyTasksParseMultiVariantsAndManualClaim() = runBlocking {
        var clock = 10_000L
        val guard = SfRequestGuard(now = { clock }, wait = {})
        val calls = mutableListOf<Pair<String, String>>()
        val api = SfApi(
            transport = object : SfTransport {
                override suspend fun exchange(path: String, headers: Map<String, String>, body: String?): SfResponse =
                    exchange(path, headers, body, "GET")

                override suspend fun exchange(
                    path: String,
                    headers: Map<String, String>,
                    body: String?,
                    method: String
                ): SfResponse {
                    calls += method to path
                    return when {
                        method == "GET" && path == "user/newSign" -> ok("{}")
                        method == "GET" && path == "user/signInfo" ->
                            ok("""{"signedToday":true,"continueDays":7,"signedDays":[1,2,{"day":5,"signed":true},"2026-12-06"]}""")
                        method == "GET" && path == "user/tasks" ->
                            ok(
                                """{"tasks":[
                                  {"taskId":"t1","name":"阅读 10 分钟","progress":5,"target":10,"coupons":20,"status":0},
                                  {"taskId":"t2","name":"发表 1 条间贴","progress":1,"target":1,"coupons":15,"canReceive":true},
                                  {"taskId":"t3","name":"每日签到","progress":1,"target":1,"rewardDesc":"代券 +10","isReceived":true}
                                ]}"""
                            )
                        method == "PUT" && path == "user/tasks/t2" ->
                            ok("""{"msg":"领取成功","coupons":15}""")
                        else -> error("Unexpected: $method $path")
                    }
                }
            },
            device = device,
            guard = guard
        )

        val cal = api.signCalendar("test-cookie")
        assertTrue(cal.supported)
        assertTrue(cal.signedToday)
        assertEquals(7, cal.continuousDays)
        assertEquals(listOf(1, 2, 5, 6), cal.monthlySignedDays)

        val tasks = api.dailyTasks("test-cookie")
        assertEquals(3, tasks.size)
        assertEquals(SfTaskStatus.IN_PROGRESS, tasks[0].status)
        assertEquals("代券 +20", tasks[0].rewardText)
        assertEquals(SfTaskStatus.CLAIMABLE, tasks[1].status)
        assertEquals(SfTaskStatus.CLAIMED, tasks[2].status)

        val claim = api.claimTask("test-cookie", "t2")
        assertTrue(claim.success)
        assertEquals("代券 +15", claim.rewardText)
        assertTrue(calls.contains("PUT" to "user/tasks/t2"))
    }

    @Test
    fun cloudShelfGroupCreateRenameMoveAndReadingHistoryWorkAsExpected() = runBlocking {
        var clock = 10_000L
        val guard = SfRequestGuard(now = { clock }, wait = { clock += it })
        var targetAddAt = 0L
        val calls = mutableListOf<Triple<String, String, String?>>()
        val api = SfApi(
            transport = object : SfTransport {
                override suspend fun exchange(path: String, headers: Map<String, String>, body: String?): SfResponse =
                    exchange(path, headers, body, "GET")

                override suspend fun exchange(
                    path: String,
                    headers: Map<String, String>,
                    body: String?,
                    method: String
                ): SfResponse {
                    calls += Triple(method, path, body)
                    return when {
                        method == "POST" && path == "user/Pockets" -> ok("""{"pocketId":88,"name":"异世界"}""")
                        method == "PUT" && path == "pockets/88" -> ok("""{"name":"轻小说收藏"}""")
                        method == "POST" && path == "pockets/88/novels" -> {
                            targetAddAt = clock
                            SfResponse(422, """{"status":{"httpCode":422,"msg":"当前火袋(分类)已经有该作品,不能添加"}}""")
                        }
                        method == "DELETE" && path == "pockets/45/novels/155640" -> {
                            assertTrue(clock - targetAddAt >= SfRequestGuard.WRITE_GAP)
                            SfResponse(204, "")
                        }
                        method == "GET" && path.startsWith("user/readingHistory") ->
                            SfResponse(404, "not found")
                        method == "GET" && path.startsWith("user/readHistory") ->
                            ok("""[{"novel":{"novelId":155640,"novelName":"血姬与骑士","authorName":"漢唐歸來"},"chapId":999,"chapName":"第十二章","readDate":"2026-12-02T11:30:00"}]""")
                        else -> error("Unexpected: $method $path")
                    }
                }
            },
            device = device,
            guard = guard
        )

        val created = api.createCloudShelf("test-cookie", "异世界")
        assertEquals("88", created.id)
        assertEquals("异世界", created.name)

        // 不允许重命名默认书架 -1
        try {
            api.renameCloudShelf("test-cookie", "-1", "新名字")
            fail("Default shelf rename should fail")
        } catch (e: SfException) {
            assertEquals(SfFailureKind.INVALID, e.kind)
        }

        clock += 2_600L
        val renamed = api.renameCloudShelf("test-cookie", "88", "轻小说收藏")
        assertEquals("轻小说收藏", renamed.name)

        clock += 2_600L
        val moved = api.moveBookBetweenCloudShelves("test-cookie", "sf:155640", "45", "88")
        assertTrue(moved.success)

        val history = api.readingHistory("test-cookie")
        assertEquals(1, history.size)
        assertEquals("155640", history[0].novelId)
        assertEquals("999", history[0].chapterId)
        assertEquals("第十二章", history[0].chapterTitle)
        assertEquals("2026-12-02 11:30:00", history[0].readAt)
    }

    @Test
    fun authorDetailIdDynamicsAndFollowToggleWorkCorrectly() = runBlocking {
        var clock = 10_000L
        val guard = SfRequestGuard(now = { clock }, wait = {})
        val calls = mutableListOf<Pair<String, String>>()
        val api = SfApi(
            transport = object : SfTransport {
                override suspend fun exchange(path: String, headers: Map<String, String>, body: String?): SfResponse =
                    exchange(path, headers, body, "GET")

                override suspend fun exchange(
                    path: String,
                    headers: Map<String, String>,
                    body: String?,
                    method: String
                ): SfResponse {
                    calls += method to path
                    return when {
                        method == "GET" && path.startsWith("novels/155640") ->
                            ok("""{"novelId":155640,"novelName":"血姬与骑士","authorId":43294,"authorName":"漢唐歸來"}""")
                        method == "GET" && path.startsWith("users/43294/dynamics") ->
                            ok("""[{"dynamicId":1,"content":"今晚双更<br>敬请期待","type":"1","favNum":50,"replyNum":8,"createTime":"2026-12-02T19:00:00","expand":{"novel":{"novelId":155640,"novelName":"血姬与骑士"}}}]""")
                        method == "GET" && path.startsWith("users/43294?") ->
                            ok("""{"accountId":43294,"isAttention":false}""")
                        method == "POST" && path == "user/follows" -> {
                            assertEquals("43294", obj(body!!)["accountId"].toString())
                            ok("""{"msg":"关注成功"}""")
                        }
                        method == "DELETE" && path == "user/follows/43294" ->
                            SfResponse(204, "")
                        else -> error("Unexpected: $method $path")
                    }
                }
            },
            device = device,
            guard = guard
        )

        val detail = api.novelDetail("155640")
        assertEquals("43294", detail.authorId)

        val dynamics = api.authorDynamics("43294")
        assertEquals(1, dynamics.size)
        assertEquals("今晚双更\n敬请期待", dynamics[0].content)
        assertEquals("作品动态", dynamics[0].typeLabel)
        assertEquals("155640", dynamics[0].targetBookId)
        assertEquals(50, dynamics[0].likeCount)

        assertEquals(false, api.authorFollowState("test-cookie", "43294"))

        val followed = api.setAuthorFollow("test-cookie", "43294", true)
        assertTrue(followed.followed)

        clock += 2_600L
        val unfollowed = api.setAuthorFollow("test-cookie", "43294", false)
        assertFalse(unfollowed.followed)
        assertTrue(calls.contains("POST" to "user/follows"))
        assertTrue(calls.contains("DELETE" to "user/follows/43294"))
    }

    @Test
    fun claimTaskRejectsUnsafeTaskIdAndReadChannel429TripsGuard() = runBlocking {
        var calls = 0
        var clock = 30_000L
        val guard = SfRequestGuard(now = { clock }, wait = {})
        val api = SfApi(
            transport = SfTransport { _, _, _ ->
                calls++
                SfResponse(429, """{"status":{"httpCode":429}}""", retryAfterMillis = 45_000L)
            },
            device = device,
            guard = guard
        )

        // 1. 不合法 taskId 应被直接拒绝且不发请求
        for (badId in listOf("", "../admin", "123/456", "task?a=1", "task id")) {
            try {
                api.claimTask("test-cookie", badId)
                fail("Unsafe taskId must be rejected: $badId")
            } catch (_: IllegalArgumentException) {
            }
        }
        assertEquals(0, calls)

        // 2. 读通道遇 429 也应写入 RATE_LIMIT 熔断状态并拦截后续请求
        try {
            api.authorDynamics("43294")
            fail("Expected RATE_LIMIT")
        } catch (e: SfException) {
            assertEquals(SfFailureKind.RATE_LIMIT, e.kind)
        }
        assertEquals(SfFailureKind.RATE_LIMIT, guard.state.value.kind)
        assertEquals(75_000L, guard.state.value.until)

        clock += 5_000L
        try {
            api.authorDynamics("43294")
            fail("Subsequent read must be blocked during 429 cooldown")
        } catch (e: SfException) {
            assertEquals(SfFailureKind.RATE_LIMIT, e.kind)
        }
        assertEquals(1, calls)

        // 3. 作者动态解析按 ID 去重
        val parsed = SfProtocol.parseAuthorDynamics(
            Json.parseToJsonElement(
                """[
                  {"dynamicId":10,"content":"第一条"},
                  {"dynamicId":10,"content":"重复条"},
                  {"dynamicId":11,"content":"第二条"}
                ]"""
            )
        )
        assertEquals(listOf("10", "11"), parsed.map { it.id })
    }
}
