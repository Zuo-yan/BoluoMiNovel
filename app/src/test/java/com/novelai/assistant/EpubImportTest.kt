package com.novelai.assistant

import com.novelai.assistant.data.db.BookEntity
import com.novelai.assistant.data.db.BookSourceType
import com.novelai.assistant.data.db.ChapterEntity
import com.novelai.assistant.data.db.ChapterOriginType
import com.novelai.assistant.data.importer.EpubImporter
import com.novelai.assistant.data.sf.BookExportFormat
import com.novelai.assistant.data.sf.BookExporter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubImportTest {
    @Test
    fun ownExportKeepsTitleAuthorAndChapterOrderWhenRenamed() = runBlocking {
        val book = BookEntity(
            id = "test-book",
            title = "风与潮",
            author = "测试作者",
            coverUri = null,
            sourcePath = "",
            sourceType = BookSourceType.LOCAL_EPUB,
            totalChapters = 2
        )
        val chapters = listOf("起风", "涨潮").mapIndexed { index, title ->
            ChapterEntity(
                id = "chapter-$index",
                bookId = book.id,
                chapterIndex = index,
                title = title,
                content = "正文第 ${index + 1} 段。",
                originType = ChapterOriginType.ORIGINAL
            )
        }
        val output = ByteArrayOutputStream()
        BookExporter.write(output, book, chapters, BookExportFormat.EPUB, allowPartial = false)

        val imported = EpubImporter().parse(output.toByteArray().inputStream(), "迁移后文件名.epub")

        assertEquals(book.title, imported.title)
        assertEquals(book.author, imported.author)
        assertEquals(chapters.map { it.title }, imported.chapters.map { it.title })
        assertEquals(chapters.map { it.content }, imported.chapters.map { it.content })
    }

    @Test
    fun manifestPathsKeepPlusAndResolveRelativeFoldersAndEncodedNames() = runBlocking {
        val archive = archiveOf(
            "META-INF/container.xml" to container("OPS/Book/content.opf"),
            "OPS/Book/content.opf" to """
                <package xmlns="http://www.idpf.org/2007/opf">
                  <metadata><title>路径测试</title></metadata>
                  <manifest>
                    <item id="first" href="first.xhtml" media-type="application/xhtml+xml"/>
                    <item id="second" href="../Text/Chapter+two%20%E6%96%87.xhtml#scene" media-type="application/xhtml+xml"/>
                    <item id="third" href="../Text/./Literal%2520.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine><itemref idref="first"/><itemref idref="second"/><itemref idref="third"/></spine>
                </package>
            """.trimIndent(),
            "OPS/Book/first.xhtml" to chapter("First"),
            "OPS/Text/Chapter+two 文.xhtml" to chapter("Second"),
            "OPS/Text/Literal%20.xhtml" to chapter("Third")
        )

        val imported = EpubImporter().parse(archive.inputStream(), "paths.epub")

        assertEquals("路径测试", imported.title)
        assertEquals(listOf("First", "Second", "Third"), imported.chapters.map { it.title })
    }

    @Test
    fun prefixedPackageReadsDublinCoreAndLegacyCoverDeclaration() = runBlocking {
        val archive = archiveOf(
            "META-INF/container.xml" to container("content.opf"),
            "content.opf" to """
                <opf:package xmlns:opf="http://www.idpf.org/2007/opf" xmlns:meta="http://purl.org/dc/elements/1.1/">
                  <opf:metadata>
                    <meta:title>旧版书名</meta:title><meta:creator>旧版作者</meta:creator>
                    <opf:meta name="cover" content="portrait"/>
                  </opf:metadata>
                  <opf:manifest>
                    <opf:item id="text" href="text.xhtml" media-type="application/xhtml+xml"/>
                    <opf:item id="portrait" href="assets/front+cover.jpg" media-type="image/jpeg"/>
                  </opf:manifest>
                  <opf:spine><opf:itemref idref="text"/></opf:spine>
                </opf:package>
            """.trimIndent(),
            "text.xhtml" to chapter("前言"),
            "assets/front+cover.jpg" to "image data"
        )

        val imported = EpubImporter().parse(archive.inputStream(), "legacy.epub")

        assertEquals("旧版书名", imported.title)
        assertEquals("旧版作者", imported.author)
        assertEquals("前言", imported.chapters.single().title)
        assertArrayEquals("image data".encodeToByteArray(), imported.coverBytes)
    }

    private fun sample(body: String, extra: String = "") = archiveOf(
        "META-INF/container.xml" to container("book.opf"),
        "book.opf" to """
            <package><manifest>
              <item id="a" href="a.xhtml" media-type="application/xhtml+xml"/>
              <item id="b" href="missing.xhtml" media-type="application/xhtml+xml"/>
            </manifest><spine><itemref idref="a"/>$extra</spine></package>
        """.trimIndent(),
        "a.xhtml" to "<html><body>$body</body></html>"
    )

    @Test fun mixedBlocksPreserveTextOrderAndHeading() = runBlocking {
        val bytes = sample("<header><h1>开篇</h1></header><div>甲<p>乙<em>丙</em></p>丁<br/>戊</div><p>末</p>")
        val chapter = EpubImporter().parse(bytes.inputStream(), "mixed.epub").chapters.single()
        assertEquals("开篇", chapter.title)
        assertEquals("甲\n\n乙丙\n\n丁\n\n戊\n\n末", chapter.content)
    }

    @Test fun titlePageDoesNotBlockValidChapters() = runBlocking {
        val archive = archiveOf(
            "META-INF/container.xml" to container("book.opf"),
            "book.opf" to """
                <package><manifest>
                  <item id="cover" href="cover.xhtml" media-type="application/xhtml+xml"/>
                  <item id="body" href="body.xhtml" media-type="application/xhtml+xml"/>
                </manifest><spine><itemref idref="cover"/><itemref idref="body"/></spine></package>
            """.trimIndent(),
            "cover.xhtml" to "<html><body><h1>封面</h1></body></html>",
            "body.xhtml" to chapter("正文")
        )
        val imported = EpubImporter().parse(archive.inputStream(), "title.epub")
        assertEquals("正文", imported.chapters.single().title)
    }

    @Test fun missingSpineFilesAndReferencesRejectPartialImport() = runBlocking {
        val bytes = sample("<p>正文</p>", """<itemref idref="b"/><itemref idref="unknown"/>""")
        val error = runCatching { EpubImporter().parse(bytes.inputStream(), "broken.epub") }.exceptionOrNull()
        val message = error?.message.orEmpty()
        org.junit.Assert.assertTrue(message, listOf("2", "missing.xhtml", "unknown").all { it in message })
    }

    private fun container(path: String) =
        """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="$path"/></rootfiles></container>"""

    private fun chapter(title: String) = "<html><body><h1>$title</h1><p>测试正文。</p></body></html>"

    private fun archiveOf(vararg entries: Pair<String, String>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { archive ->
            for ((name, contents) in entries) {
                archive.putNextEntry(ZipEntry(name))
                archive.write(contents.encodeToByteArray())
                archive.closeEntry()
            }
        }
        return output.toByteArray()
    }
}
