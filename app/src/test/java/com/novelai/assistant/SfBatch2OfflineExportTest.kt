package com.novelai.assistant

import com.novelai.assistant.data.db.BookEntity
import com.novelai.assistant.data.db.BookSourceType
import com.novelai.assistant.data.db.ChapterEntity
import com.novelai.assistant.data.db.ChapterOriginType
import com.novelai.assistant.data.sf.BookExportFormat
import com.novelai.assistant.data.sf.BookExportProgress
import com.novelai.assistant.data.sf.BookExporter
import com.novelai.assistant.data.sf.DefaultEpubIllustrationFetcher
import com.novelai.assistant.data.sf.EpubIllustrationFetcher
import com.novelai.assistant.data.sf.EpubIllustrationPacker
import com.novelai.assistant.data.sf.FetchedIllustration
import com.novelai.assistant.data.sf.SfBatchDownloadQueue
import com.novelai.assistant.data.sf.SfChapterDownloader
import com.novelai.assistant.data.sf.SfDownloadQueueState
import com.novelai.assistant.data.sf.SfException
import com.novelai.assistant.data.sf.SfFailureKind
import com.novelai.assistant.data.sf.SfIncrementalDiff
import com.novelai.assistant.data.sf.SfQueueItemStatus
import com.novelai.assistant.data.sf.SfQueueStorage
import com.novelai.assistant.data.sf.SfQueuedBookTask
import com.novelai.assistant.data.sf.SfRemoteChapter
import com.novelai.assistant.data.sf.SfSafetyState
import com.novelai.assistant.data.sf.SfUpdateCheckStore
import com.novelai.assistant.data.sf.ShelfUpdate
import com.novelai.assistant.data.sf.reconcileSfCatalog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.coroutines.Continuation
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

class SfBatch2OfflineExportTest {

    private val pngHeaderBytes = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52
    )
    private val jpgHeaderBytes = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
        0x00, 0x10, 0x4A, 0x46, 0x49, 0x46
    )

    private val testBook = BookEntity(
        id = "sf:10086",
        title = "星海与圣剑",
        author = "月下独酌",
        coverUri = null,
        sourcePath = "https://book.sfacg.com/Novel/10086/",
        sourceType = BookSourceType.BOLUOBAO,
        totalChapters = 3
    )

    private fun chapter(
        index: Int,
        content: String,
        bookId: String = testBook.id,
        remoteId: String = "${index + 1}",
        isPaid: Boolean = false,
        downloaded: Boolean = false
    ) = ChapterEntity(
        id = "$bookId:$remoteId",
        bookId = bookId,
        chapterIndex = index,
        title = "第${index + 1}章 测试标题",
        content = content,
        originType = ChapterOriginType.ORIGINAL,
        remoteId = remoteId,
        isPaid = isPaid,
        downloaded = downloaded
    )

    private data class UnzippedEpub(
        val firstEntryName: String,
        val firstEntryMethod: Int,
        val entries: LinkedHashMap<String, ByteArray>
    )

    private fun unzipAll(bytes: ByteArray): UnzippedEpub {
        val entries = linkedMapOf<String, ByteArray>()
        var firstName = ""
        var firstMethod = -1
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            if (entry != null) {
                firstName = entry.name
                firstMethod = entry.method
            }
            while (entry != null) {
                entries[entry.name] = zip.readBytes()
                entry = zip.nextEntry
            }
        }
        return UnzippedEpub(firstName, firstMethod, entries)
    }

    // ==================== (a) 带插图 EPUB 生成、SSRF 防护、魔数校验与「作者的话」美化 ====================

    @Test
    fun epubPacksIllustrationsDeduplicatesHandlesFaultsStylesAuthorNoteAndKeepsMimetypeFirst() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val img1Url = server.url("/img/hero.png").toString()
            val img2Url = server.url("/img/scene.jpg").toString()
            val missing404Url = server.url("/img/missing.png").toString()
            val spoofedPngUrl = server.url("/img/spoofed.png").toString()

            // 按请求顺序入队：hero.png(只下一次，后续去重)、404、伪造MIME(image/png但内容为HTML)、scene.jpg
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "image/png")
                    .body(Buffer().write(pngHeaderBytes))
                    .build()
            )
            server.enqueue(
                MockResponse.Builder()
                    .code(404)
                    .body("not found")
                    .build()
            )
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "image/png")
                    .body("<html>not a real png</html>")
                    .build()
            )
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "image/jpeg")
                    .body(Buffer().write(jpgHeaderBytes))
                    .build()
            )

            val ch0 = chapter(
                0,
                """
                开篇正文段落，包含 XML 1.0 非法码点${"\uFFFE"}${"\uFFFF"}应被自动过滤。
                [img=700,875]$img1Url[/img]
                [img]file:///etc/passwd[/img]
                [img]https://user:pass@example.com/secret.jpg[/img]
                [img]$missing404Url[/img]
                [img]$spoofedPngUrl[/img]
                【作者的话】
                感谢各位读者的月票与火券支持！
                下周开始日更两章。
                """.trimIndent()
            )
            val ch1 = chapter(
                1,
                """
                第二章再次引用同一张插图，应当命中 URL 去重缓存：
                [img]$img1Url[/img]
                以及一张新图：
                [img=800,600]$img2Url[/img]
                """.trimIndent()
            )

            val progressEvents = mutableListOf<BookExportProgress>()
            val out = ByteArrayOutputStream()
            val result = BookExporter.write(
                out = out,
                book = testBook,
                selected = listOf(ch0, ch1),
                format = BookExportFormat.EPUB,
                allowPartial = false,
                includeIllustrations = true,
                illustrationFetcher = DefaultEpubIllustrationFetcher(allowLoopbackForTesting = true),
                allowLoopbackForTesting = true,
                onProgress = { progressEvents += it }
            )

            // 1. 仅向 MockWebServer 发送了 4 次请求（重复的 img1Url 命中缓存，file:// 和含密码 URL 未发网）
            assertEquals(4, server.requestCount)
            assertEquals(2, result.exportedChapters)
            assertEquals(7, result.totalImageRefs)
            assertEquals(2, result.packedImages)
            assertEquals(1, result.deduplicatedImages)
            assertEquals(4, result.failedImages)
            assertEquals((pngHeaderBytes.size + jpgHeaderBytes.size).toLong(), result.packedImageBytes)
            assertTrue(result.summaryMessage().contains("已打包 2 张插图"))
            assertTrue(result.summaryMessage().contains("复用去重 1 处"))
            assertTrue(result.summaryMessage().contains("4 处失败已占位"))
            assertEquals(2, progressEvents.size)

            // 2. 验证 mimetype 为首项且 STORED，图片条目完整，且全部 XML/XHTML/OPF 合法
            val unzipped = unzipAll(out.toByteArray())
            assertEquals("mimetype", unzipped.firstEntryName)
            assertEquals(ZipEntry.STORED, unzipped.firstEntryMethod)
            val entries = unzipped.entries
            assertEquals("application/epub+zip", entries.getValue("mimetype").toString(Charsets.UTF_8))
            assertArrayEquals(pngHeaderBytes, entries.getValue("OEBPS/images/img_001.png"))
            assertArrayEquals(jpgHeaderBytes, entries.getValue("OEBPS/images/img_002.jpg"))
            assertTrue(entries.containsKey("OEBPS/styles.css"))
            assertTrue(entries.getValue("OEBPS/styles.css").toString(Charsets.UTF_8).contains(".author-note"))

            val xmlFactory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            entries.filterKeys { it.endsWith(".xml") || it.endsWith(".xhtml") || it.endsWith(".opf") }
                .forEach { (_, bytes) ->
                    xmlFactory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
                }

            // 3. 验证 content.opf manifest 包含图片条目与样式表
            val opf = entries.getValue("OEBPS/content.opf").toString(Charsets.UTF_8)
            assertTrue(opf.contains("""<item id="img_001" href="images/img_001.png" media-type="image/png"/>"""))
            assertTrue(opf.contains("""<item id="img_002" href="images/img_002.jpg" media-type="image/jpeg"/>"""))
            assertTrue(opf.contains("""<item id="css" href="styles.css" media-type="text/css"/>"""))

            // 4. 验证章节 XHTML 含 <img>、失败占位、.author-note 样式且无非法 U+FFFE/U+FFFF
            val xhtml0 = entries.getValue("OEBPS/chapter0.xhtml").toString(Charsets.UTF_8)
            val xhtml1 = entries.getValue("OEBPS/chapter1.xhtml").toString(Charsets.UTF_8)
            assertFalse(xhtml0.contains('\uFFFE'))
            assertFalse(xhtml0.contains('\uFFFF'))
            assertTrue(xhtml0.contains("""<div class="illustration"><img src="images/img_001.png" alt="插图"/></div>"""))
            assertTrue(xhtml0.contains("illustration-fallback"))
            assertTrue(xhtml0.contains("""<aside class="author-note">"""))
            assertTrue(xhtml0.contains("感谢各位读者的月票与火券支持！"))
            assertTrue(xhtml1.contains("""<div class="illustration"><img src="images/img_001.png" alt="插图"/></div>"""))
            assertTrue(xhtml1.contains("""<div class="illustration"><img src="images/img_002.jpg" alt="插图"/></div>"""))
        } finally {
            server.close()
        }
    }

    @Test
    fun productionDefaultsRejectLoopbackPrivateIpsAndRedirectsToPrivateNetwork() = runBlocking {
        // 生产默认严禁访问 localhost、回环与私网/元数据/CGNAT/ULA/IPv4-mapped 地址
        val blockedUrls = listOf(
            "http://localhost:8080/a.png",
            "http://127.0.0.1/a.png",
            "http://10.0.0.1/a.png",
            "http://192.168.1.2/a.png",
            "http://172.16.0.5/a.png",
            "http://169.254.169.254/latest/meta-data/",
            "http://100.64.0.1/a.png",
            "http://0.0.0.1/a.png",
            "http://[::1]/a.png",
            "http://[fc00::1]/a.png",
            "http://[::ffff:127.0.0.1]/a.png",
            "http://[::ffff:10.0.0.1]/a.png",
            "file:///etc/passwd",
            "javascript:alert(1)",
            "https://user:pass@cdn.sfacg.com/a.jpg"
        )
        blockedUrls.forEach { url ->
            assertNull("Expected blocked URL: $url", EpubIllustrationPacker.validateImageUrl(url))
        }
        assertEquals("https://cdn.sfacg.com/a.jpg", EpubIllustrationPacker.validateImageUrl("https://cdn.sfacg.com/a.jpg"))

        // 验证 IPv4-mapped IPv6 与公网 IP 判定
        val mappedPrivate = InetAddress.getByAddress(
            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xFF.toByte(), 0xFF.toByte(), 10, 0, 0, 1)
        )
        assertFalse(EpubIllustrationPacker.isPublicAddress(mappedPrivate))
        assertTrue(EpubIllustrationPacker.isPublicAddress(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))))

        // 验证生产默认 DefaultEpubIllustrationFetcher 直接拦截对 MockWebServer(localhost) 的访问，不发任何请求
        val server = MockWebServer()
        server.start()
        try {
            val prodFetcher = DefaultEpubIllustrationFetcher() // allowLoopbackForTesting = false
            val blocked = prodFetcher.fetch(server.url("/secret.png").toString())
            assertTrue(blocked.isFailure)
            assertEquals(0, server.requestCount)

            // 验证即使允许测试回环，302 跳转至内网私网/元数据地址仍会被逐跳校验拦截
            server.enqueue(
                MockResponse.Builder()
                    .code(302)
                    .addHeader("Location", "http://169.254.169.254/latest/meta-data/")
                    .build()
            )
            server.enqueue(
                MockResponse.Builder()
                    .code(302)
                    .addHeader("Location", "http://10.0.0.8/internal.png")
                    .build()
            )
            val testFetcher = DefaultEpubIllustrationFetcher(allowLoopbackForTesting = true)
            assertTrue(testFetcher.fetch(server.url("/redir1").toString()).isFailure)
            assertTrue(testFetcher.fetch(server.url("/redir2").toString()).isFailure)
            assertEquals(2, server.requestCount)
        } finally {
            server.close()
        }
    }

    @Test
    fun epubEnforcesRemainingBudgetStreamingTruncationAndStrictMagicValidation() = runBlocking {
        // 魔数强校验：伪造 image/png 头部或类型不匹配一律拒绝
        assertNull(EpubIllustrationPacker.resolveAllowedMime("image/png", "<html>fake</html>".toByteArray()))
        assertNull(EpubIllustrationPacker.resolveAllowedMime("image/png", jpgHeaderBytes))
        assertEquals("image/png", EpubIllustrationPacker.resolveAllowedMime("image/png", pngHeaderBytes))
        assertEquals("image/jpeg", EpubIllustrationPacker.resolveAllowedMime("application/octet-stream", jpgHeaderBytes))

        val server = MockWebServer()
        server.start()
        try {
            val imgOk1 = server.url("/ok1.png").toString()
            val imgOverRemaining = server.url("/over-remaining.png").toString()

            val payload70 = pngHeaderBytes + ByteArray(54) { 1 } // 70 bytes
            val payload50 = pngHeaderBytes + ByteArray(34) { 2 } // 50 bytes -> 70+50=120 > 100 剩余配额 30B，流式截断拒绝
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "image/png")
                    .body(Buffer().write(payload70))
                    .build()
            )
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "image/png")
                    .body(Buffer().write(payload50))
                    .build()
            )

            val ch = chapter(
                0,
                """
                [img]$imgOk1[/img]
                [img]$imgOverRemaining[/img]
                """.trimIndent()
            )
            val out = ByteArrayOutputStream()
            val result = BookExporter.write(
                out = out,
                book = testBook,
                selected = listOf(ch),
                format = BookExportFormat.EPUB,
                allowPartial = false,
                includeIllustrations = true,
                illustrationFetcher = DefaultEpubIllustrationFetcher(
                    maxSingleImageBytes = 500,
                    allowLoopbackForTesting = true
                ),
                maxSingleImageBytes = 500,
                maxTotalImageBytes = 100L,
                allowLoopbackForTesting = true
            )

            assertEquals(1, result.packedImages)
            assertEquals(1, result.failedImages)
            assertEquals(70L, result.packedImageBytes)
            val unzipped = unzipAll(out.toByteArray())
            assertTrue(unzipped.entries.containsKey("OEBPS/images/img_001.png"))
            assertFalse(unzipped.entries.containsKey("OEBPS/images/img_002.png"))
        } finally {
            server.close()
        }
    }

    @Test
    fun txtAndMarkdownFormatAuthorNoteClearlyAndLegacySyncSignatureWorks() {
        val ch = chapter(
            0,
            """
            正文第一段。
            [img=600,400]https://cdn.example.com/pic.jpg[/img]
            【作者的话】：今天双更，欢迎吐槽！
            明天继续加更。
            """.trimIndent()
        )

        val txtOut = ByteArrayOutputStream()
        BookExporter.write(txtOut, testBook, listOf(ch), BookExportFormat.TXT, allowPartial = false)
        val txt = txtOut.toString("UTF-8")
        assertTrue(txt.contains("[插图]"))
        assertTrue(txt.contains("────────────────────"))
        assertTrue(txt.contains("【作者的话】"))
        assertTrue(txt.contains("今天双更，欢迎吐槽！"))

        val mdOut = ByteArrayOutputStream()
        BookExporter.write(mdOut, testBook, listOf(ch), BookExportFormat.MARKDOWN, allowPartial = false)
        val md = mdOut.toString("UTF-8")
        assertTrue(md.contains("---"))
        assertTrue(md.contains("> **作者的话**"))
        assertTrue(md.contains("> 今天双更，欢迎吐槽！"))
        assertTrue(md.contains("> 明天继续加更。"))
    }

    @Test
    fun catalogRefreshPreservesOldContentAndUsesUniqueOrderedPositions() {
        val moved = chapter(1, "已下载正文", downloaded = true)
        val absent = chapter(0, "目录已移除，但正文仍可离线读")
        val local = chapter(2, "AI 草稿").copy(id = "branch", remoteId = null)
        val remote = listOf(
            SfRemoteChapter(moved.remoteId!!, "改名的章节", false, "卷一"),
            SfRemoteChapter("4", "新章", true, "卷二")
        )
        val result = reconcileSfCatalog(testBook.id, remote, listOf(moved, absent, local))
        assertEquals(listOf(moved.id, "${testBook.id}:4", absent.id, local.id), result.map { it.id })
        assertEquals(listOf(0, 1, 2, 3), result.map { it.chapterIndex })
        assertEquals(moved.copy(chapterIndex = 0, title = "改名的章节"), result.first())
        assertEquals(absent.content, result[2].content)
    }

    @Test
    fun txtKeepsOriginalParagraphSpacingAndUsesCatalogPositions() {
        val opening = chapter(0, "　　原文第一段。\n\n原文第二段。").copy(title = "晚风")
        val missing = chapter(1, "").copy(title = "暂不可读")
        val ending = chapter(2, "后续正文。").copy(title = "第3章 星光")
        val out = ByteArrayOutputStream()
        BookExporter.write(out, testBook, listOf(ending, missing, opening, opening), BookExportFormat.TXT, true)
        val txt = out.toString("UTF-8").replace("\r\n", "\n")
        assertTrue(txt.contains("不完整版本：缺少 1 章"))
        assertTrue(txt.contains("2. 暂不可读"))
        assertTrue(txt.contains("第1章 晚风\n\n　　原文第一段。\n\n原文第二段。"))
        assertTrue(txt.indexOf("第1章 晚风") < txt.indexOf("第3章 星光"))
        assertEquals(1, Regex("第1章 晚风").findAll(txt).count())
        assertFalse(txt.contains("第3章 第3章"))
    }

    // ==================== (b) 增量追更差分计算与并发回写防覆盖 ====================

    @Test
    fun incrementalDiffSeparatesCachedNewFreeAndNewVipChapters() {
        val bookId = "sf:2001"
        val local = listOf(
            chapter(0, "已缓存免费章", bookId = bookId, remoteId = "101", isPaid = false, downloaded = true),
            chapter(1, "已购并缓存的VIP章", bookId = bookId, remoteId = "102", isPaid = true, downloaded = false),
            chapter(2, "　\n", bookId = bookId, remoteId = "103", isPaid = false, downloaded = true)
        )
        val remote = listOf(
            SfRemoteChapter("101", "第一章", paid = false, volume = "卷一"),
            SfRemoteChapter("102", "第二章 VIP已购", paid = true, volume = "卷一"),
            SfRemoteChapter("103", "第三章 旧未缓", paid = false, volume = "卷一"),
            SfRemoteChapter("104", "第四章 新增免费", paid = false, volume = "卷一"),
            SfRemoteChapter("105", "第五章 新增VIP", paid = true, volume = "卷一"),
            SfRemoteChapter("106", "第六章 新增免费2", paid = false, volume = "卷一")
        )

        val diff = SfIncrementalDiff.compute(
            bookId = bookId,
            bookTitle = "异界冒险记",
            localChapters = local,
            remoteChapters = remote,
            previousPendingIds = setOf("$bookId:101", "$bookId:103")
        )

        assertFalse(diff.isInitialSync)
        assertEquals(2, diff.alreadyCachedCount)
        assertEquals(3, diff.newFreeCount)
        assertEquals(listOf("$bookId:103", "$bookId:104", "$bookId:106"), diff.newDownloadableIds)
        assertEquals(1, diff.newVipCount)
        assertEquals(listOf("$bookId:105"), diff.newVipIds)
        assertFalse("$bookId:101" in diff.newDownloadableIds)
        assertFalse("$bookId:102" in diff.newVipIds)

        val syncedLocal = remote.mapIndexed { idx, rc ->
            val prev = local.firstOrNull { it.remoteId == rc.id }
            ChapterEntity(
                id = "$bookId:${rc.id}",
                bookId = bookId,
                chapterIndex = idx,
                title = rc.title,
                content = prev?.content.orEmpty(),
                originType = ChapterOriginType.ORIGINAL,
                remoteId = rc.id,
                isPaid = rc.paid,
                downloaded = prev?.downloaded ?: false
            )
        }
        val filtered = SfIncrementalDiff.filterDownloadableTargets(
            localChapters = syncedLocal,
            candidateIds = listOf("$bookId:101", "$bookId:102", "$bookId:103", "$bookId:104", "$bookId:105", "$bookId:106")
        )
        assertEquals(listOf("$bookId:103", "$bookId:104", "$bookId:106"), filtered)
    }

    @Test
    fun incrementalDiffBaselineShelfUpdateSerializationAndStoreRaceProtection() {
        val remote = listOf(
            SfRemoteChapter("1", "序章", paid = false, volume = "卷一"),
            SfRemoteChapter("2", "VIP章", paid = true, volume = "卷一")
        )
        val diff = SfIncrementalDiff.compute("sf:99", "新书", emptyList(), remote)
        assertTrue(diff.isInitialSync)
        assertFalse(diff.hasUpdates)
        assertEquals(listOf("sf:99:1"), diff.allUncachedFreeIds)
        assertEquals(listOf("sf:99:2"), diff.allUncachedVipIds)

        var now = 1_000L
        var persisted: String? = null
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val store = SfUpdateCheckStore(
            json = json,
            readRaw = { persisted },
            writeRaw = { persisted = it },
            clock = { now }
        )

        // T=1000 追更开始；T=1500 后台把 sf:99:10 下完并标记；T=2000 追更回写旧快照时必须自动剔除 sf:99:10
        now = 1_500L
        store.markChaptersDownloaded("sf:99", setOf("sf:99:10"))

        val staleResult = ShelfUpdate(
            latest = "第12章",
            time = "2026-12-02 18:00:00",
            unread = 4,
            added = listOf("sf:99:10", "sf:99:11", "sf:99:12"),
            checkedAt = 1_000L,
            addedFree = listOf("sf:99:10", "sf:99:11"),
            addedVip = listOf("sf:99:12"),
            addedTitles = listOf("第10章", "第11章", "第12章"),
            bookTitle = "新书"
        )
        now = 2_000L
        store.put("sf:99", staleResult)

        val stored = store.updates.value.getValue("sf:99")
        assertEquals(listOf("sf:99:11"), stored.addedFree)
        assertEquals(listOf("sf:99:11", "sf:99:12"), stored.added)
        assertEquals(1, stored.newFreeCount)
        assertEquals(1, stored.newVipCount)
        assertTrue(stored.label().contains("新增可下 1 章"))
        assertTrue(stored.label().contains("新增 VIP 1 章"))
    }

    // ==================== (c) 多书批量下载队列（顺序 / 去重 / freeOnly VIP复核 / 合并防吞 / 熔断 / 恢复） ====================

    private class InMemoryQueueStorage(var raw: String? = null) : SfQueueStorage {
        override fun read(): String? = raw
        override fun write(raw: String) {
            this.raw = raw
        }
    }

    @Test
    fun batchQueueProcessesBooksSequentiallyDeduplicatesSkipsCachedAndHonorsFreeOnlyVipRecheck() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val storage = InMemoryQueueStorage()
            val safety = MutableStateFlow(SfSafetyState())
            val cached = mutableSetOf("sf:1:c1")
            val paidNow = setOf("sf:2:b1", "sf:2:b2")
            val downloadedOrder = CopyOnWriteArrayList<String>()

            val queue = SfBatchDownloadQueue(
                downloader = object : SfChapterDownloader {
                    override suspend fun isCached(chapterId: String): Boolean = chapterId in cached
                    override suspend fun markDownloaded(chapterId: String) { cached += chapterId }
                    override suspend fun downloadChapter(chapterId: String) = downloadChapter(chapterId, false)
                    override suspend fun downloadChapter(chapterId: String, freeOnly: Boolean) {
                        if (freeOnly && chapterId in paidNow) {
                            throw SfException(SfFailureKind.UNPURCHASED, "执行前复核已转为 VIP，跳过")
                        }
                        downloadedOrder += chapterId
                        cached += chapterId
                    }
                },
                storage = storage,
                safetyState = safety,
                scope = scope,
                ioDispatcher = Dispatchers.Default,
                delayProvider = {}
            )

            queue.pause("预备排队")
            assertTrue(queue.enqueueBook("sf:1", "书A", listOf("sf:1:c1", "sf:1:c2"), autoStart = false, freeOnly = true))
            assertFalse(queue.enqueueBook("sf:1", "书A", listOf("sf:1:c1", "sf:1:c2"), autoStart = false, freeOnly = true))
            assertTrue(queue.enqueueBook("sf:1", "书A", listOf("sf:1:c2", "sf:1:c3"), autoStart = false, freeOnly = true))
            assertTrue(queue.enqueueBook("sf:2", "书B", listOf("sf:2:b1", "sf:2:b2"), autoStart = false, freeOnly = true))
            assertTrue(queue.enqueueBook("sf:2", "书B", listOf("sf:2:b2"), autoStart = false))

            assertEquals(2, queue.state.value.items.size)
            assertEquals(listOf("sf:1:c1", "sf:1:c2", "sf:1:c3"), queue.state.value.items[0].chapterIds)

            queue.resume()
            queue.awaitIdle()

            // sf:1:c1 已缓存跳过；sf:2:b1 在 freeOnly 执行前复核为 VIP 直接跳过不发网
            assertEquals(listOf("sf:1:c2", "sf:1:c3", "sf:2:b2"), downloadedOrder.toList())
            assertFalse(queue.state.value.running)
            assertEquals(2, queue.state.value.completedCount)
            assertTrue("sf:2:b1" in queue.state.value.items[1].failures)
            assertNotNull(storage.raw)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun retryMissingOnlyRequestsFailedChaptersOfSelectedBook() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val requested = CopyOnWriteArrayList<String>()
            val completedA = "sf:1:1"
            val missingA = "sf:1:2"
            val missingB = "sf:2:1"
            val storage = InMemoryQueueStorage()
            storage.write(Json.encodeToString(SfDownloadQueueState(items = listOf(
                SfQueuedBookTask("sf:1", "书一", listOf(completedA, missingA), listOf(completedA),
                    mapOf(missingA to "连接中断"), SfQueueItemStatus.COMPLETED),
                SfQueuedBookTask("sf:2", "书二", listOf(missingB),
                    failures = mapOf(missingB to "连接中断"), status = SfQueueItemStatus.COMPLETED)
            ))))
            val queue = SfBatchDownloadQueue(
                downloader = object : SfChapterDownloader {
                    override suspend fun isCached(chapterId: String) = false
                    override suspend fun markDownloaded(chapterId: String) = Unit
                    override suspend fun downloadChapter(chapterId: String) { requested += chapterId }
                },
                storage = storage,
                safetyState = MutableStateFlow(SfSafetyState()),
                scope = scope,
                ioDispatcher = Dispatchers.Default,
                delayProvider = {}
            )
            queue.retryMissing("sf:1")
            queue.awaitIdle()
            assertEquals(listOf(missingA), requested.toList())
            assertEquals(listOf(completedA, missingA), queue.state.value.items[0].completedIds)
            assertTrue(queue.state.value.items[0].failures.isEmpty())
            assertEquals(setOf(missingB), queue.state.value.items[1].failures.keys)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun batchQueueDoesNotDropChaptersMergedRightBeforeCompletion() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val storage = InMemoryQueueStorage()
            val safety = MutableStateFlow(SfSafetyState())
            val cached = mutableSetOf<String>()
            val c1Entered = CompletableDeferred<Unit>()
            val allowC1Finish = CompletableDeferred<Unit>()
            val downloaded = CopyOnWriteArrayList<String>()

            val queue = SfBatchDownloadQueue(
                downloader = object : SfChapterDownloader {
                    override suspend fun isCached(chapterId: String): Boolean = chapterId in cached
                    override suspend fun markDownloaded(chapterId: String) { cached += chapterId }
                    override suspend fun downloadChapter(chapterId: String) {
                        if (chapterId == "sf:1:c1") {
                            c1Entered.complete(Unit)
                            allowC1Finish.await()
                        }
                        downloaded += chapterId
                        cached += chapterId
                    }
                },
                storage = storage,
                safetyState = safety,
                scope = scope,
                ioDispatcher = Dispatchers.Default,
                delayProvider = {}
            )

            queue.enqueueBook("sf:1", "书A", listOf("sf:1:c1"), autoStart = true)
            c1Entered.await()
            // 在最后一章即将结束前向同一本书合并新章 c2，同时追加新书 sf:2
            assertTrue(queue.enqueueBook("sf:1", "书A", listOf("sf:1:c2"), autoStart = true))
            assertTrue(queue.enqueueBook("sf:2", "书B", listOf("sf:2:b1"), autoStart = true))
            allowC1Finish.complete(Unit)

            queue.awaitIdle()

            assertEquals(listOf("sf:1:c1", "sf:1:c2", "sf:2:b1"), downloaded.toList())
            assertEquals(2, queue.state.value.completedCount)
            assertEquals(listOf("sf:1:c1", "sf:1:c2"), queue.state.value.items[0].completedIds)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun batchQueueCircuitBreaksImmediatelyOnRiskRateLimitAndAuthAndResumesCleanly() = runBlocking {
        for (fatalKind in listOf(SfFailureKind.RISK, SfFailureKind.RATE_LIMIT, SfFailureKind.AUTH)) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val storage = InMemoryQueueStorage()
                val safety = MutableStateFlow(SfSafetyState())
                val cached = mutableSetOf<String>()
                val requests = CopyOnWriteArrayList<String>()
                var shouldTrip = true

                val queue = SfBatchDownloadQueue(
                    downloader = object : SfChapterDownloader {
                        override suspend fun isCached(chapterId: String): Boolean = chapterId in cached
                        override suspend fun markDownloaded(chapterId: String) { cached += chapterId }
                        override suspend fun downloadChapter(chapterId: String) {
                            requests += chapterId
                            if (chapterId == "sf:1:c2" && shouldTrip) {
                                throw SfException(fatalKind, "触发 $fatalKind")
                            }
                            cached += chapterId
                        }
                    },
                    storage = storage,
                    safetyState = safety,
                    scope = scope,
                    ioDispatcher = Dispatchers.Default,
                    delayProvider = {}
                )

                queue.enqueueBooks(
                    listOf(
                        Triple("sf:1", "书A", listOf("sf:1:c1", "sf:1:c2", "sf:1:c3")),
                        Triple("sf:2", "书B", listOf("sf:2:b1", "sf:2:b2"))
                    ),
                    autoStart = true
                )
                queue.awaitIdle()

                val tripped = queue.state.value
                assertTrue("Expected circuitBroken for $fatalKind", tripped.circuitBroken)
                assertEquals(fatalKind, tripped.circuitBreakKind)
                assertTrue(tripped.paused)
                assertFalse(tripped.running)
                assertTrue(tripped.statusMessage.contains("熔断"))
                assertEquals(listOf("sf:1:c1", "sf:1:c2"), requests.toList())
                assertEquals(SfQueueItemStatus.PAUSED, tripped.items[0].status)
                assertEquals(listOf("sf:1:c1"), tripped.items[0].completedIds)
                assertEquals(SfQueueItemStatus.QUEUED, tripped.items[1].status)

                shouldTrip = false
                queue.resume()
                queue.awaitIdle()

                val finished = queue.state.value
                assertFalse(finished.circuitBroken)
                assertFalse(finished.running)
                assertEquals(2, finished.completedCount)
                assertEquals(
                    listOf("sf:1:c1", "sf:1:c2", "sf:1:c2", "sf:1:c3", "sf:2:b1", "sf:2:b2"),
                    requests.toList()
                )
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun batchQueueIgnoresLateFailureFromRemovedBook() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val removedRequest = CompletableDeferred<Pair<Job, Continuation<Unit>>>()
        val nextBookStarted = CompletableDeferred<Unit>()
        val finishNextBook = CompletableDeferred<Unit>()
        try {
            withTimeout(5_000) {
                val queue = SfBatchDownloadQueue(
                    downloader = object : SfChapterDownloader {
                        override suspend fun isCached(chapterId: String) = false
                        override suspend fun markDownloaded(chapterId: String) = Unit
                        override suspend fun downloadChapter(chapterId: String) {
                            if (chapterId == "sf:1:c1") {
                                val job = currentCoroutineContext().job
                                suspendCoroutine<Unit> { removedRequest.complete(job to it) }
                            } else {
                                nextBookStarted.complete(Unit)
                                finishNextBook.await()
                            }
                        }
                    },
                    storage = InMemoryQueueStorage(),
                    safetyState = MutableStateFlow(SfSafetyState()),
                    scope = scope,
                    ioDispatcher = Dispatchers.Default
                )
                queue.enqueueBooks(listOf(
                    Triple("sf:1", "书A", listOf("sf:1:c1")),
                    Triple("sf:2", "书B", listOf("sf:2:c1"))
                ))
                val (oldJob, request) = removedRequest.await()
                queue.removeBook("sf:1")
                nextBookStarted.await()

                request.resumeWithException(SfException(SfFailureKind.AUTH, "迟到的旧请求错误"))
                oldJob.join()

                assertFalse(queue.state.value.circuitBroken)
                assertTrue(queue.state.value.running)
                finishNextBook.complete(Unit)
                queue.awaitIdle()
                assertEquals(listOf("sf:2:c1"), queue.state.value.items.single().completedIds)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun batchQueueSupportsRemoveActiveBookClearAndRestoresPersistedRunningSnapshotAsPaused() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val storage = InMemoryQueueStorage()
            val safety = MutableStateFlow(SfSafetyState())
            val cached = mutableSetOf<String>()
            val c1Started = CompletableDeferred<Unit>()
            val allowC1Finish = CompletableDeferred<Unit>()
            val downloaded = CopyOnWriteArrayList<String>()

            val queue = SfBatchDownloadQueue(
                downloader = object : SfChapterDownloader {
                    override suspend fun isCached(chapterId: String): Boolean = chapterId in cached
                    override suspend fun markDownloaded(chapterId: String) { cached += chapterId }
                    override suspend fun downloadChapter(chapterId: String) {
                        if (chapterId == "sf:1:c1") {
                            c1Started.complete(Unit)
                            allowC1Finish.await()
                        }
                        if (chapterId == "sf:2:b1") {
                            throw SfException(SfFailureKind.UNPURCHASED, "VIP未购")
                        }
                        downloaded += chapterId
                        cached += chapterId
                    }
                },
                storage = storage,
                safetyState = safety,
                scope = scope,
                ioDispatcher = Dispatchers.Default,
                delayProvider = {}
            )

            queue.enqueueBooks(
                listOf(
                    Triple("sf:1", "书A", listOf("sf:1:c1", "sf:1:c2")),
                    Triple("sf:2", "书B", listOf("sf:2:b1", "sf:2:b2"))
                ),
                autoStart = true
            )
            c1Started.await()

            // 移除正在下载的 书A，应自动取消 书A 并无缝推进到 书B
            queue.removeBook("sf:1")
            queue.awaitIdle()

            val afterRemove = queue.state.value
            assertEquals(1, afterRemove.items.size)
            assertEquals("sf:2", afterRemove.items.single().bookId)
            assertEquals(SfQueueItemStatus.COMPLETED, afterRemove.items.single().status)
            assertEquals(listOf("sf:2:b2"), afterRemove.items.single().completedIds)
            assertTrue("sf:2:b1" in afterRemove.items.single().failures)

            // 模拟进程被杀前快照残留 RUNNING 状态 -> 重启恢复必须将 RUNNING 转为 PAUSED 并保留已完成章节
            val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
            val crashedSnapshot = SfDownloadQueueState(
                items = listOf(
                    SfQueuedBookTask(
                        bookId = "sf:2",
                        title = "书B",
                        chapterIds = listOf("sf:2:b2"),
                        completedIds = listOf("sf:2:b2"),
                        status = SfQueueItemStatus.COMPLETED,
                        message = "下载完成"
                    ),
                    SfQueuedBookTask(
                        bookId = "sf:3",
                        title = "书C",
                        chapterIds = listOf("sf:3:d1", "sf:3:d2"),
                        completedIds = listOf("sf:3:d1"),
                        status = SfQueueItemStatus.RUNNING,
                        message = "正在下载",
                        freeOnly = true
                    )
                ),
                activeBookId = "sf:3",
                running = true,
                paused = false
            )
            val crashStorage = InMemoryQueueStorage(json.encodeToString(crashedSnapshot))
            val restoredQueue = SfBatchDownloadQueue(
                downloader = object : SfChapterDownloader {
                    override suspend fun isCached(chapterId: String): Boolean = false
                    override suspend fun markDownloaded(chapterId: String) = Unit
                    override suspend fun downloadChapter(chapterId: String) = Unit
                },
                storage = crashStorage,
                safetyState = safety,
                scope = scope,
                ioDispatcher = Dispatchers.Default,
                delayProvider = {}
            )
            assertEquals(2, restoredQueue.state.value.items.size)
            assertFalse(restoredQueue.state.value.running)
            assertTrue(restoredQueue.state.value.paused)
            assertEquals(SfQueueItemStatus.PAUSED, restoredQueue.state.value.items[1].status)
            assertEquals(listOf("sf:3:d1"), restoredQueue.state.value.items[1].completedIds)
            assertTrue(restoredQueue.state.value.items[1].freeOnly)

            // 清理已完成 + 清空队列
            restoredQueue.clearCompleted()
            assertEquals(listOf("sf:3"), restoredQueue.state.value.items.map { it.bookId })
            restoredQueue.clearQueue()
            assertTrue(restoredQueue.state.value.items.isEmpty())
            assertFalse(restoredQueue.state.value.paused)
        } finally {
            scope.cancel()
        }
    }
}
