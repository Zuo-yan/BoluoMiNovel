package com.novelai.assistant

import com.novelai.assistant.data.db.ChapterEntity
import com.novelai.assistant.data.db.ChapterOriginType
import com.novelai.assistant.data.sf.SfComment
import com.novelai.assistant.data.sf.SfException
import com.novelai.assistant.data.sf.SfFailureKind
import com.novelai.assistant.data.sf.SfParagraphComment
import com.novelai.assistant.data.sf.SfParagraphReply
import com.novelai.assistant.data.sf.SfRequestGuard
import com.novelai.assistant.data.sf.SfSafetyState
import com.novelai.assistant.ui.discover.applyReviewLikeCount
import com.novelai.assistant.ui.discover.mergeSfComments
import com.novelai.assistant.ui.reader.ReaderTsukkomiController
import com.novelai.assistant.ui.reader.TsukkomiAiReplyHelper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SfBatch3InteractTest {

    private fun sfChapter(remoteId: String = "6367390") = ChapterEntity(
        id = "sf:540307:$remoteId",
        bookId = "sf:540307",
        chapterIndex = 0,
        title = "第一章 初遇",
        content = "第一段\n第二段",
        originType = ChapterOriginType.ORIGINAL,
        remoteId = remoteId
    )

    private fun sampleComment(
        id: String = "1001",
        row: Int = 2,
        favCount: Int = 5,
        replyNum: Int = 1
    ) = SfParagraphComment(
        id = id,
        row = row,
        displayName = "书友甲",
        avatar = null,
        content = "这段太草了",
        createTime = "2026-12-02 19:00:00",
        favCount = favCount,
        replyNum = replyNum
    )

    private fun newUnconfinedScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @Test
    fun submitCommentSuccessInsertsCommentClearsDraftUpdatesRowCountAndEnforcesCooldown() = runBlocking {
        val scope = newUnconfinedScope()
        var nowMs = 10_000L
        var postCalls = 0
        var lastPosted: Triple<String, String, Int?>? = null

        val controller = ReaderTsukkomiController(
            scope = scope,
            fetchComments = { _, _, _, _ -> listOf(sampleComment("1001", row = 3)) },
            fetchReplies = { emptyList() },
            postComment = { chapterId, content, row ->
                postCalls++
                lastPosted = Triple(chapterId, content, row)
                SfParagraphComment(
                    id = "2002",
                    row = row ?: 0,
                    displayName = "我",
                    avatar = null,
                    content = content,
                    createTime = "刚刚",
                    favCount = 0,
                    replyNum = 0
                )
            },
            isLoggedIn = { true },
            writeCooldownMillis = 3_000L,
            now = { nowMs }
        )
        try {
            val chapter = sfChapter()
            controller.setCommentCounts(mapOf(3 to 1))
            controller.open(chapter, quote = "主角拔剑而出", row = 3)
            assertEquals(1, controller.comments.value.size)

            controller.updateCommentDraft("  名场面打卡  ")
            controller.submitComment(chapter)

            assertEquals(1, postCalls)
            assertEquals(Triple("6367390", "名场面打卡", 3), lastPosted)
            assertEquals("", controller.commentDraft.value)
            assertEquals(listOf("2002", "1001"), controller.comments.value.map { it.id })
            assertEquals(2, controller.commentCounts.value[3])
            assertEquals(3, controller.cooldownSeconds.value)
            assertEquals("间贴已发送", controller.interactionNotice.value)

            // 冷却期内再次发送应被客户端拦截，绝不触发网络请求且保留新草稿
            controller.updateCommentDraft("冷却期测试草稿")
            controller.submitComment(chapter)
            assertEquals(1, postCalls)
            assertEquals("冷却期测试草稿", controller.commentDraft.value)
            assertTrue(controller.interactionError.value?.contains("操作过于频繁") == true)

            // 推进虚拟时钟超过 3 秒后可恢复发送
            nowMs += 3_100L
            controller.submitComment(chapter)
            assertEquals(2, postCalls)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun submitReplySuccessExpandsThreadUpdatesReplyCountAndClearsReplyDraft() = runBlocking {
        val scope = newUnconfinedScope()
        var replyCalls = 0
        val controller = ReaderTsukkomiController(
            scope = scope,
            fetchComments = { _, _, _, _ -> listOf(sampleComment("1001", replyNum = 1)) },
            fetchReplies = {
                listOf(SfParagraphReply("r1", "老读者", null, "确实", "19:01"))
            },
            replyComment = { commentId, content ->
                replyCalls++
                SfParagraphReply("r2", "我", null, "$commentId:$content", "刚刚")
            },
            writeCooldownMillis = 0L
        )
        try {
            controller.open(sfChapter(), row = 2)
            controller.updateReplyDraft("1001", "  +1 附议  ")
            controller.submitReply("1001")

            assertEquals(1, replyCalls)
            assertFalse("1001" in controller.replyDrafts.value)
            assertTrue("1001" in controller.expandedReplies.value)
            assertEquals(2, controller.comments.value.first { it.id == "1001" }.replyNum)
            assertEquals(listOf("r2"), controller.replyThreads.value["1001"]?.replies?.map { it.id })
            assertEquals("回复已发送", controller.interactionNotice.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun likeCommentUsesServerCountOrFallbackAndPreventsDuplicateLike() = runBlocking {
        val scope = newUnconfinedScope()
        var likeCalls = 0
        val controller = ReaderTsukkomiController(
            scope = scope,
            fetchComments = { _, _, _, _ ->
                listOf(
                    sampleComment("1001", favCount = 5),
                    sampleComment("1002", favCount = 9)
                )
            },
            fetchReplies = { emptyList() },
            likeComment = { id ->
                likeCalls++
                if (id == "1001") 42 else null
            },
            writeCooldownMillis = 0L
        )
        try {
            controller.open(sfChapter(), row = 2)

            controller.toggleLikeComment("1001")
            assertEquals(1, likeCalls)
            assertEquals(42, controller.comments.value.first { it.id == "1001" }.favCount)
            assertTrue("1001" in controller.likedCommentIds.value)

            // 已点赞过不应重复发送写请求
            controller.toggleLikeComment("1001")
            assertEquals(1, likeCalls)

            // 服务端未返回具体赞数（null）时按 +1 更新
            controller.toggleLikeComment("1002")
            assertEquals(2, likeCalls)
            assertEquals(10, controller.comments.value.first { it.id == "1002" }.favCount)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun unauthenticatedAndBlankInputsAreInterceptedWithoutNetworkCalls() = runBlocking {
        val scope = newUnconfinedScope()
        var loggedIn = false
        var writeCalls = 0
        val controller = ReaderTsukkomiController(
            scope = scope,
            fetchComments = { _, _, _, _ -> listOf(sampleComment("1001")) },
            fetchReplies = { emptyList() },
            postComment = { _, _, _ -> writeCalls++; sampleComment("999") },
            replyComment = { _, _ -> writeCalls++; SfParagraphReply("r", "u", null, "c", "t") },
            likeComment = { _ -> writeCalls++; 1 },
            isLoggedIn = { loggedIn },
            writeCooldownMillis = 0L
        )
        try {
            val chapter = sfChapter()
            controller.open(chapter, row = 1)

            controller.updateCommentDraft("未登录草稿保留")
            controller.submitComment(chapter)
            assertEquals(0, writeCalls)
            assertTrue(controller.interactionRequiresLogin.value)
            assertEquals("未登录草稿保留", controller.commentDraft.value)
            assertTrue(controller.interactionError.value?.contains("登录") == true)

            controller.updateReplyDraft("1001", "未登录回复草稿")
            controller.submitReply("1001")
            assertEquals(0, writeCalls)
            assertEquals("未登录回复草稿", controller.replyDrafts.value["1001"])

            controller.toggleLikeComment("1001")
            assertEquals(0, writeCalls)
            assertFalse("1001" in controller.likedCommentIds.value)

            // 登录后拦截纯空白输入
            loggedIn = true
            controller.updateCommentDraft("   \n  ")
            controller.submitComment(chapter)
            assertEquals(0, writeCalls)
            assertEquals("请输入间贴内容后再发送", controller.interactionError.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun doubleTapIsLockedWhileSendingAndFailuresPreserveDrafts() = runBlocking {
        val scope = newUnconfinedScope()
        val gate = CompletableDeferred<Unit>()
        var postCalls = 0
        var replyCalls = 0
        var likeCalls = 0

        val controller = ReaderTsukkomiController(
            scope = scope,
            fetchComments = { _, _, _, _ -> listOf(sampleComment("1001", favCount = 7)) },
            fetchReplies = { emptyList() },
            postComment = { _, _, _ ->
                postCalls++
                gate.await()
                throw SfException(SfFailureKind.NETWORK, "网络开小差了")
            },
            replyComment = { _, _ ->
                replyCalls++
                throw SfException(SfFailureKind.INVALID, "回复审核未通过")
            },
            likeComment = { _ ->
                likeCalls++
                throw SfException(SfFailureKind.NETWORK, "点赞超时")
            },
            writeCooldownMillis = 0L
        )
        try {
            val chapter = sfChapter()
            controller.open(chapter, row = 1)
            controller.updateCommentDraft("写得很辛苦的草稿")

            controller.submitComment(chapter)
            assertTrue(controller.postingComment.value)
            // 连点第二次应直接被锁住
            controller.submitComment(chapter)
            assertEquals(1, postCalls)

            // 放行并触发失败 -> 必须保留草稿
            gate.complete(Unit)
            yield()
            assertFalse(controller.postingComment.value)
            assertEquals("写得很辛苦的草稿", controller.commentDraft.value)
            assertEquals("网络开小差了", controller.interactionError.value)

            // 回复失败保留回复草稿
            controller.updateReplyDraft("1001", "楼中楼草稿")
            controller.submitReply("1001")
            assertEquals(1, replyCalls)
            assertEquals("楼中楼草稿", controller.replyDrafts.value["1001"])
            assertEquals("回复审核未通过", controller.interactionError.value)

            // 点赞失败不伪造点赞状态或赞数
            controller.toggleLikeComment("1001")
            assertEquals(1, likeCalls)
            assertFalse("1001" in controller.likedCommentIds.value)
            assertEquals(7, controller.comments.value.first { it.id == "1001" }.favCount)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun risk1148AndRateLimit429FuseImmediatelyWithClearPrompt() = runBlocking {
        val scope = newUnconfinedScope()
        var currentSafety = SfSafetyState(
            kind = SfFailureKind.RISK,
            message = "账号需要安全验证（1148）",
            until = System.currentTimeMillis() + 60_000L
        )
        var networkCalls = 0
        val controller = ReaderTsukkomiController(
            scope = scope,
            fetchComments = { _, _, _, _ -> listOf(sampleComment("1001")) },
            fetchReplies = { emptyList() },
            postComment = { _, _, _ ->
                networkCalls++
                throw SfException(SfFailureKind.RATE_LIMIT, "请求被限流", retryAfterMillis = 5_000L)
            },
            safetyState = { currentSafety },
            writeCooldownMillis = 0L
        )
        try {
            val chapter = sfChapter()
            controller.open(chapter, row = 1)
            controller.updateCommentDraft("风控期间草稿")
            controller.submitComment(chapter)

            // 本地风控熔断状态下不得发出写请求，并保留草稿
            assertEquals(0, networkCalls)
            assertTrue(controller.interactionRiskBlocked.value)
            assertEquals("风控期间草稿", controller.commentDraft.value)
            assertTrue(controller.interactionError.value?.contains("1148") == true)

            // 解除本地阻塞后若服务端返回 429 RATE_LIMIT，应立即终止、提示限流并启动退避倒计时
            currentSafety = SfSafetyState()
            controller.submitComment(chapter)
            assertEquals(1, networkCalls)
            assertEquals("风控期间草稿", controller.commentDraft.value)
            assertEquals("请求被限流", controller.interactionError.value)
            assertEquals(5, controller.cooldownSeconds.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aiSmartReplyFormattingAndFillOnlyNeverAutoSubmits() = runBlocking {
        // 1. 验证提示词与安全截断（含 Emoji 代理对不截断乱码）
        val messages = TsukkomiAiReplyHelper.buildPromptMessages(
            paragraph = "「我绝不会输给你！」她拔出木剑。" + "🔥".repeat(250),
            chapterTitle = "第十二章 决斗",
            replyToContent = "前面立 FLAG 太快了吧"
        )
        assertEquals(2, messages.size)
        assertEquals("system", messages[0].role)
        assertTrue(messages[0].content.contains("神级读者"))
        assertTrue(messages[1].content.contains("第十二章 决斗"))
        assertTrue(messages[1].content.contains("正在回复的间贴"))
        assertFalse(hasUnpairedSurrogate(messages[1].content))

        // 2. 验证 AI 返回文本清洗、去编号/标签/引号并限制条数
        val parsed = TsukkomiAiReplyHelper.parseSuggestions(
            """
            1. 【吐槽】"Flag 立得飞起，下一秒就要被打脸了吧"
            2. [玩梗] 「这波啊，这波是经典回旋镖」
            3. 共鸣：明明嘴上逞强，其实手都在抖啊
            4. 多余的第四条应该被截断
            """.trimIndent()
        )
        assertEquals(
            listOf(
                "Flag 立得飞起，下一秒就要被打脸了吧",
                "这波啊，这波是经典回旋镖",
                "明明嘴上逞强，其实手都在抖啊"
            ),
            parsed
        )

        // 3. 验证点击 AI 灵感仅回填输入框，绝不自动调用发送接口
        val scope = newUnconfinedScope()
        var postCalls = 0
        var replyCalls = 0
        val controller = ReaderTsukkomiController(
            scope = scope,
            fetchComments = { _, _, _, _ -> listOf(sampleComment("1001")) },
            fetchReplies = { emptyList() },
            postComment = { _, _, _ -> postCalls++; sampleComment("999") },
            replyComment = { _, _ -> replyCalls++; SfParagraphReply("r", "u", null, "c", "t") },
            generateAiReplies = { _, _, replyTo ->
                if (replyTo == null) listOf("高能名场面预定！", "嘴硬现场+1")
                else listOf("赞同楼上，这伏笔回收太稳了")
            }
        )
        try {
            controller.open(sfChapter(), quote = "她轻轻叹了口气。", row = 4)
            controller.requestAiSuggestions("第一章 初遇", replyToCommentId = null)
            assertEquals(listOf("高能名场面预定！", "嘴硬现场+1"), controller.aiSuggestions.value)

            controller.applyAiSuggestion("高能名场面预定！")
            assertEquals("高能名场面预定！", controller.commentDraft.value)
            assertEquals(0, postCalls)

            // 楼中楼 AI 回填仅填充对应楼中楼草稿，绝不自动发送
            controller.requestAiSuggestions("第一章 初遇", replyToCommentId = "1001")
            controller.applyAiSuggestion("赞同楼上，这伏笔回收太稳了", targetCommentId = "1001")
            assertEquals("赞同楼上，这伏笔回收太稳了", controller.replyDrafts.value["1001"])
            assertEquals(0, replyCalls)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun reviewLikeAndMergeHelpersUpdateTargetWithoutCorruptingOtherItems() {
        val list = listOf(
            SfComment("c1", "读者1", null, "好看", "2026-12-01", favCount = 3),
            SfComment("c2", "读者2", null, "一般", "2026-12-01", favCount = 8)
        )
        val serverUpdated = applyReviewLikeCount(list, "c1", serverCount = 15)
        assertEquals(15, serverUpdated[0].favCount)
        assertEquals(8, serverUpdated[1].favCount)

        val fallbackUpdated = applyReviewLikeCount(list, "c2", serverCount = null)
        assertEquals(3, fallbackUpdated[0].favCount)
        assertEquals(9, fallbackUpdated[1].favCount)

        val merged = mergeSfComments(
            listOf(SfComment("new1", "我", null, "刚发的短评", "刚刚")),
            list
        )
        assertEquals(listOf("new1", "c1", "c2"), merged.map { it.id })
        assertTrue(SfRequestGuard.WRITE_GAP in 2_000L..3_500L)
    }

    @Test
    fun openGenerationGuardsPreventStaleFinallyFromClearingNewLoading() = runBlocking {
        val scope = newUnconfinedScope()
        val ch1Gate = CompletableDeferred<Unit>()
        val ch2Gate = CompletableDeferred<Unit>()
        val controller = ReaderTsukkomiController(
            scope = scope,
            fetchComments = { chapterId, _, _, _ ->
                if (chapterId == "6367390") {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { ch1Gate.await() }
                    listOf(sampleComment("old-c1", row = 1))
                } else {
                    ch2Gate.await()
                    listOf(sampleComment("new-c2", row = 2))
                }
            },
            fetchReplies = { emptyList() }
        )
        try {
            val ch1 = sfChapter("6367390")
            val ch2 = sfChapter("6367391")
            controller.open(ch1, row = 1)
            assertTrue(controller.loading.value)

            // 快速切章重开 ch2：ch1 旧请求稍后完成时，不得把 ch2 的 loading 置为 false，也不得覆盖列表
            controller.open(ch2, row = 2)
            assertTrue(controller.loading.value)

            ch1Gate.complete(Unit)
            yield()
            assertTrue(controller.loading.value)
            assertTrue(controller.comments.value.isEmpty())

            ch2Gate.complete(Unit)
            yield()
            assertFalse(controller.loading.value)
            assertEquals(listOf("new-c2"), controller.comments.value.map { it.id })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun submitCommentAcrossChapterSwitchDoesNotPolluteNewChapter() = runBlocking {
        val scope = newUnconfinedScope()
        val ch1PostGate = CompletableDeferred<Unit>()
        val ch2PostGate = CompletableDeferred<Unit>()
        val controller = ReaderTsukkomiController(
            scope = scope,
            fetchComments = { chapterId, _, _, _ ->
                if (chapterId == "6367390") emptyList() else listOf(sampleComment("c2-init", row = 1))
            },
            fetchReplies = { emptyList() },
            postComment = { chapterId, content, row ->
                if (chapterId == "6367390") {
                    ch1PostGate.await()
                    sampleComment("posted-ch1", row = row ?: 0)
                } else {
                    ch2PostGate.await()
                    SfParagraphComment("posted-ch2", row ?: 0, "我", null, content, "刚刚")
                }
            },
            writeCooldownMillis = 0L
        )
        try {
            val ch1 = sfChapter("6367390")
            val ch2 = sfChapter("6367391")
            controller.setCommentCounts(mapOf(2 to 0))
            controller.open(ch1, row = 2)
            controller.updateCommentDraft("第一章在途间贴")
            controller.submitComment(ch1)
            assertTrue(controller.postingComment.value)
            controller.open(ch1, sort = "hot", row = 2)
            assertTrue(controller.postingComment.value)
            controller.submitComment(ch1)
            assertTrue(controller.postingComment.value)

            // 切到第二章并立即发新间贴
            controller.clearCommentCounts()
            controller.setCommentCounts(mapOf(1 to 5))
            controller.open(ch2, row = 1)
            assertFalse(controller.postingComment.value)
            controller.updateCommentDraft("第二章新间贴")
            controller.submitComment(ch2)
            assertTrue(controller.postingComment.value)

            // 第一章旧请求后返回：不得污染第二章列表、行计数或解开第二章 postingComment 锁
            ch1PostGate.complete(Unit)
            yield()
            assertTrue(controller.postingComment.value)
            assertEquals(listOf("c2-init"), controller.comments.value.map { it.id })
            assertEquals(5, controller.commentCounts.value[1])
            assertNull(controller.commentCounts.value[2])

            ch2PostGate.complete(Unit)
            yield()
            assertFalse(controller.postingComment.value)
            assertEquals(listOf("posted-ch2", "c2-init"), controller.comments.value.map { it.id })
            assertEquals(6, controller.commentCounts.value[1])
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun aiSuggestionsGenerationGuardsPreventStaleResultAndLoadingFlag() = runBlocking {
        val scope = newUnconfinedScope()
        val firstGate = CompletableDeferred<Unit>()
        val secondGate = CompletableDeferred<Unit>()
        var callIndex = 0
        val controller = ReaderTsukkomiController(
            scope = scope,
            fetchComments = { _, _, _, _ -> emptyList() },
            fetchReplies = { emptyList() },
            generateAiReplies = { _, _, _ ->
                callIndex++
                if (callIndex == 1) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { firstGate.await() }
                    listOf("旧段落的过期神评")
                } else {
                    secondGate.await()
                    listOf("新段落的神评灵感")
                }
            }
        )
        try {
            val ch1 = sfChapter("6367390")
            val ch2 = sfChapter("6367391")
            controller.open(ch1, quote = "旧段落", row = 0)
            controller.requestAiSuggestions("第一章")
            assertTrue(controller.aiGenerating.value)

            // 切章后重新请求 AI 灵感，旧请求晚归不得把新请求的 aiGenerating 置为 false
            controller.open(ch2, quote = "新段落", row = 1)
            assertFalse(controller.aiGenerating.value)
            controller.requestAiSuggestions("第二章")
            assertTrue(controller.aiGenerating.value)

            firstGate.complete(Unit)
            yield()
            assertTrue(controller.aiGenerating.value)
            assertTrue(controller.aiSuggestions.value.isEmpty())

            secondGate.complete(Unit)
            yield()
            assertFalse(controller.aiGenerating.value)
            assertEquals(listOf("新段落的神评灵感"), controller.aiSuggestions.value)
        } finally {
            scope.cancel()
        }
    }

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
}
