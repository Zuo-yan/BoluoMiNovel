package com.novelai.assistant.data.sf

import android.content.ContentResolver
import android.net.Uri
import com.novelai.assistant.data.db.BookEntity
import com.novelai.assistant.data.db.BookSourceType
import com.novelai.assistant.data.db.ChapterEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

enum class BookExportFormat(val extension: String, val mime: String) {
    TXT("txt", "text/plain"), MARKDOWN("md", "text/markdown"), EPUB("epub", "application/epub+zip")
}

object BookExporter {
    private const val AUTHOR_NOTE_MARKER = "【作者的话】"

    internal data class SplitChapterSections(
        val bodyLines: List<String>,
        val authorNoteLines: List<String>
    )

    suspend fun exportToUri(
        contentResolver: ContentResolver,
        uri: Uri,
        book: BookEntity,
        selected: List<ChapterEntity>,
        format: BookExportFormat,
        allowPartial: Boolean,
        includeIllustrations: Boolean = false,
        illustrationFetcher: EpubIllustrationFetcher? = null,
        onProgress: ((BookExportProgress) -> Unit)? = null
    ): BookExportResult = withContext(Dispatchers.IO) {
        val out = contentResolver.openOutputStream(uri, "wt")
            ?: error("无法写入所选文件")
        try {
            out.use {
                write(
                    out = it,
                    book = book,
                    selected = selected,
                    format = format,
                    allowPartial = allowPartial,
                    includeIllustrations = includeIllustrations,
                    illustrationFetcher = illustrationFetcher ?: DefaultEpubIllustrationFetcher(),
                    onProgress = onProgress
                )
            }
        } catch (e: CancellationException) {
            runCatching { contentResolver.delete(uri, null, null) }
            throw e
        } catch (e: Exception) {
            runCatching { contentResolver.delete(uri, null, null) }
            throw e
        }
    }

    /**
     * 兼容旧同步签名的导出方法（默认不打包在线插图）。
     */
    fun write(
        out: OutputStream,
        book: BookEntity,
        selected: List<ChapterEntity>,
        format: BookExportFormat,
        allowPartial: Boolean
    ) {
        val prepared = prepareExport(selected, allowPartial)
        if (format == BookExportFormat.EPUB) {
            writeEpubSyncStreaming(out, book, prepared.ready, prepared.notice, onProgress = null)
        } else {
            writePlainOrMarkdown(out, book, prepared.ready, prepared.notice, format, onProgress = null)
        }
    }

    /**
     * 增强异步导出接口：支持 EPUB 离线插图边下边流式打包、自定义插图拉取器、进度回调与打包统计返回。
     */
    suspend fun write(
        out: OutputStream,
        book: BookEntity,
        selected: List<ChapterEntity>,
        format: BookExportFormat,
        allowPartial: Boolean,
        includeIllustrations: Boolean,
        illustrationFetcher: EpubIllustrationFetcher = DefaultEpubIllustrationFetcher(),
        maxSingleImageBytes: Int = EpubIllustrationPacker.DEFAULT_MAX_SINGLE_IMAGE_BYTES,
        maxTotalImageBytes: Long = EpubIllustrationPacker.DEFAULT_MAX_TOTAL_IMAGE_BYTES,
        allowLoopbackForTesting: Boolean = false,
        onProgress: ((BookExportProgress) -> Unit)? = null
    ): BookExportResult {
        val prepared = prepareExport(selected, allowPartial)
        return if (format == BookExportFormat.EPUB) {
            if (!includeIllustrations) {
                writeEpubSyncStreaming(out, book, prepared.ready, prepared.notice, onProgress)
                BookExportResult(
                    format = format,
                    exportedChapters = prepared.ready.size,
                    missingChapters = prepared.missing.size,
                    includeIllustrations = false
                )
            } else {
                writeEpubStreamingWithIllustrations(
                    out = out,
                    book = book,
                    chapters = prepared.ready,
                    missingCount = prepared.missing.size,
                    notice = prepared.notice,
                    illustrationFetcher = illustrationFetcher,
                    maxSingleImageBytes = maxSingleImageBytes,
                    maxTotalImageBytes = maxTotalImageBytes,
                    allowLoopbackForTesting = allowLoopbackForTesting,
                    onProgress = onProgress
                )
            }
        } else {
            writePlainOrMarkdown(out, book, prepared.ready, prepared.notice, format, onProgress)
            BookExportResult(
                format = format,
                exportedChapters = prepared.ready.size,
                missingChapters = prepared.missing.size,
                includeIllustrations = false
            )
        }
    }

    private data class PreparedExport(
        val ready: List<ChapterEntity>,
        val missing: List<ChapterEntity>,
        val notice: String
    )

    private fun prepareExport(selected: List<ChapterEntity>, allowPartial: Boolean): PreparedExport {
        require(selected.isNotEmpty()) { "没有可导出的章节" }
        val ordered = selected.distinctBy { it.id }
            .sortedWith(compareBy<ChapterEntity> { it.chapterIndex }.thenBy { it.id })
        val missing = ordered.filter { it.content.isBlank() }
        require(allowPartial || missing.isEmpty()) { "存在缺章，请先确认是否导出不完整版本" }
        val ready = ordered.filter { it.content.isNotBlank() }
        require(ready.isNotEmpty()) { "没有已取得正文的章节，请先下载" }
        val notice = if (missing.isEmpty()) {
            ""
        } else {
            "不完整版本：缺少 ${missing.size} 章\n" + missing.joinToString("\n") {
                "${it.chapterIndex + 1}. ${it.title}：${it.fetchError.ifBlank { "未下载" }}"
            }
        }
        return PreparedExport(ready = ready, missing = missing, notice = notice)
    }

    internal fun splitBodyAndAuthorNote(content: String, preserveSpacing: Boolean = false): SplitChapterSections {
        val rawLines = content.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val markerIdx = rawLines.indexOfFirst { it.trim().startsWith(AUTHOR_NOTE_MARKER) }
        if (markerIdx < 0) {
            return SplitChapterSections(
                bodyLines = if (preserveSpacing) rawLines else rawLines.filter { it.isNotBlank() },
                authorNoteLines = emptyList()
            )
        }
        val body = rawLines.subList(0, markerIdx)
        val bodyLines = if (preserveSpacing) body else body.filter { it.isNotBlank() }
        val noteLines = mutableListOf<String>()
        val firstNoteRemainder = rawLines[markerIdx]
            .trim()
            .removePrefix(AUTHOR_NOTE_MARKER)
            .trimStart(':', '：', ' ', '\t')
            .trim()
        if (firstNoteRemainder.isNotEmpty()) {
            noteLines += firstNoteRemainder
        }
        for (i in (markerIdx + 1) until rawLines.size) {
            val line = if (preserveSpacing) rawLines[i] else rawLines[i].trim()
            if (preserveSpacing || line.isNotEmpty()) {
                noteLines += line
            }
        }
        return SplitChapterSections(bodyLines = bodyLines, authorNoteLines = noteLines)
    }

    private fun replaceIllustrationTagsPlain(line: String): String =
        EpubIllustrationPacker.ILLUSTRATION_TAG_REGEX.replace(line, "[插图]")

    private fun writePlainOrMarkdown(
        out: OutputStream,
        book: BookEntity,
        ready: List<ChapterEntity>,
        notice: String,
        format: BookExportFormat,
        onProgress: ((BookExportProgress) -> Unit)?
    ) {
        val isMarkdown = format == BookExportFormat.MARKDOWN
        val heading = if (isMarkdown) "# " else ""
        out.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.appendLine("$heading${book.title}").appendLine(book.author).appendLine()
            if (notice.isNotBlank()) writer.appendLine(notice).appendLine()
            ready.forEachIndexed { index, chapter ->
                val title = if (format == BookExportFormat.TXT && book.sourceType == BookSourceType.BOLUOBAO) {
                    val name = chapter.title.lineSequence().joinToString(" ").trim()
                    val headingNumber = "第${chapter.chapterIndex + 1}章"
                    if (name == headingNumber || name.startsWith("$headingNumber ")) name
                    else headingNumber + if (name.isEmpty()) "" else " $name"
                } else chapter.title
                writer.appendLine("${if (isMarkdown) "## " else ""}$title").appendLine()
                val sections = splitBodyAndAuthorNote(chapter.content, preserveSpacing = !isMarkdown)
                sections.bodyLines.forEach { line ->
                    writer.appendLine(replaceIllustrationTagsPlain(line))
                }
                if (sections.authorNoteLines.isNotEmpty()) {
                    writer.appendLine()
                    if (isMarkdown) {
                        writer.appendLine("---")
                        writer.appendLine("> **作者的话**")
                        writer.appendLine(">")
                        sections.authorNoteLines.forEach { noteLine ->
                            writer.appendLine("> ${replaceIllustrationTagsPlain(noteLine)}")
                        }
                    } else {
                        writer.appendLine("────────────────────")
                        writer.appendLine(AUTHOR_NOTE_MARKER)
                        sections.authorNoteLines.forEach { noteLine ->
                            writer.appendLine(replaceIllustrationTagsPlain(noteLine))
                        }
                    }
                }
                writer.appendLine()
                onProgress?.invoke(
                    BookExportProgress(
                        completedChapters = index + 1,
                        totalChapters = ready.size,
                        message = "正在导出第 ${index + 1}/${ready.size} 章"
                    )
                )
            }
        }
    }

    /**
     * XML 1.0 安全转义：剔除非法控制字符、孤立代理对以及 U+FFFE / U+FFFF 码点，避免解析器失败。
     */
    internal fun xml(value: String): String {
        val sb = StringBuilder(value.length + 16)
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            val cp: Int
            if (Character.isHighSurrogate(ch)) {
                if (i + 1 < value.length && Character.isLowSurrogate(value[i + 1])) {
                    cp = Character.toCodePoint(ch, value[i + 1])
                    i += 2
                } else {
                    i++
                    continue
                }
            } else if (Character.isLowSurrogate(ch)) {
                i++
                continue
            } else {
                cp = ch.code
                i++
            }

            if (!isValidXml10CodePoint(cp)) continue
            when (cp) {
                '&'.code -> sb.append("&amp;")
                '<'.code -> sb.append("&lt;")
                '>'.code -> sb.append("&gt;")
                '"'.code -> sb.append("&quot;")
                '\''.code -> sb.append("&apos;")
                else -> sb.appendCodePoint(cp)
            }
        }
        return sb.toString()
    }

    private fun isValidXml10CodePoint(cp: Int): Boolean =
        cp == 0x9 ||
            cp == 0xA ||
            cp == 0xD ||
            cp in 0x20..0xD7FF ||
            cp in 0xE000..0xFFFD ||
            cp in 0x10000..0x10FFFF

    private fun writeZipEntryBytes(zip: ZipOutputStream, name: String, bytes: ByteArray, stored: Boolean = false) {
        zip.putNextEntry(ZipEntry(name).apply {
            if (stored) {
                method = ZipEntry.STORED
                size = bytes.size.toLong()
                compressedSize = size
                crc = CRC32().apply { update(bytes) }.value
            }
        })
        zip.write(bytes)
        zip.closeEntry()
    }

    private fun writeZipEntryText(zip: ZipOutputStream, name: String, text: String, stored: Boolean = false) =
        writeZipEntryBytes(zip, name, text.toByteArray(Charsets.UTF_8), stored)

    private fun epubPage(title: String, body: String): String =
        """<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml" lang="zh-CN"><head><title>${xml(title)}</title><meta charset="UTF-8"/><link rel="stylesheet" type="text/css" href="styles.css"/></head><body><h1>${xml(title)}</h1>$body</body></html>"""

    private fun writeEpubHeaderEntries(
        zip: ZipOutputStream,
        notice: String,
        items: MutableList<String>,
        spine: MutableList<String>,
        nav: MutableList<String>
    ) {
        // EPUB 规范要求 mimetype 为首项且未压缩 (STORED)
        writeZipEntryText(zip, "mimetype", "application/epub+zip", stored = true)
        writeZipEntryText(
            zip,
            "META-INF/container.xml",
            """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""
        )
        writeZipEntryText(zip, "OEBPS/styles.css", EPUB_STYLESHEET)

        items += """<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>"""
        items += """<item id="css" href="styles.css" media-type="text/css"/>"""

        if (notice.isNotBlank()) {
            writeZipEntryText(
                zip,
                "OEBPS/notice.xhtml",
                epubPage("下载缺章说明", "<p>${xml(notice).replace("\n", "</p><p>")}</p>")
            )
            items += """<item id="notice" href="notice.xhtml" media-type="application/xhtml+xml"/>"""
            spine += """<itemref idref="notice"/>"""
            nav += """<li><a href="notice.xhtml">下载缺章说明</a></li>"""
        }
    }

    private fun writeEpubTrailerEntries(
        zip: ZipOutputStream,
        book: BookEntity,
        items: List<String>,
        spine: List<String>,
        nav: List<String>
    ) {
        writeZipEntryText(
            zip,
            "OEBPS/nav.xhtml",
            """<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" lang="zh-CN"><head><title>目录</title><link rel="stylesheet" type="text/css" href="styles.css"/></head><body><nav epub:type="toc"><h1>目录</h1><ol>${nav.joinToString("")}</ol></nav></body></html>"""
        )
        writeZipEntryText(
            zip,
            "OEBPS/content.opf",
            """<?xml version="1.0" encoding="UTF-8"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="book-id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="book-id">${xml(book.id)}</dc:identifier><dc:title>${xml(book.title)}</dc:title><dc:creator>${xml(book.author.ifBlank { "未知作者" })}</dc:creator><dc:language>zh-CN</dc:language><meta property="dcterms:modified">${java.time.Instant.now().toString().substringBefore('.').substringBefore('Z')}Z</meta></metadata><manifest>${items.joinToString("")}</manifest><spine>${spine.joinToString("")}</spine></package>"""
        )
    }

    private fun writeEpubSyncStreaming(
        out: OutputStream,
        book: BookEntity,
        chapters: List<ChapterEntity>,
        notice: String,
        onProgress: ((BookExportProgress) -> Unit)?
    ) {
        ZipOutputStream(out).use { zip ->
            val items = mutableListOf<String>()
            val spine = mutableListOf<String>()
            val nav = mutableListOf<String>()
            writeEpubHeaderEntries(zip, notice, items, spine, nav)

            chapters.forEachIndexed { index, chapter ->
                val sections = splitBodyAndAuthorNote(chapter.content)
                val bodyHtml = buildString {
                    sections.bodyLines.forEach { line ->
                        append(renderLineSync(line))
                    }
                    if (sections.authorNoteLines.isNotEmpty()) {
                        append("<aside class=\"author-note\"><p class=\"author-note-title\">作者的话</p>")
                        sections.authorNoteLines.forEach { noteLine ->
                            append(renderLineSync(noteLine))
                        }
                        append("</aside>")
                    }
                }
                val name = "chapter$index.xhtml"
                writeZipEntryText(zip, "OEBPS/$name", epubPage(chapter.title, bodyHtml))
                items += """<item id="c$index" href="$name" media-type="application/xhtml+xml"/>"""
                spine += """<itemref idref="c$index"/>"""
                nav += """<li><a href="$name">${xml(chapter.title)}</a></li>"""

                onProgress?.invoke(
                    BookExportProgress(
                        completedChapters = index + 1,
                        totalChapters = chapters.size,
                        message = "正在封装第 ${index + 1}/${chapters.size} 章"
                    )
                )
            }

            writeEpubTrailerEntries(zip, book, items, spine, nav)
        }
    }

    /**
     * 流式带图 EPUB 打包：每张图片下载校验后立即写入 ZipOutputStream 随后释放字节，
     * 每章 XHTML 渲染完毕后立即流式写入归档，避免整书图片与 HTML 同时常驻内存导致 OOM。
     */
    private suspend fun writeEpubStreamingWithIllustrations(
        out: OutputStream,
        book: BookEntity,
        chapters: List<ChapterEntity>,
        missingCount: Int,
        notice: String,
        illustrationFetcher: EpubIllustrationFetcher,
        maxSingleImageBytes: Int,
        maxTotalImageBytes: Long,
        allowLoopbackForTesting: Boolean,
        onProgress: ((BookExportProgress) -> Unit)?
    ): BookExportResult {
        ZipOutputStream(out).use { zip ->
            val items = mutableListOf<String>()
            val spine = mutableListOf<String>()
            val nav = mutableListOf<String>()
            writeEpubHeaderEntries(zip, notice, items, spine, nav)

            val packer = EpubIllustrationPacker(
                fetcher = illustrationFetcher,
                maxSingleImageBytes = maxSingleImageBytes,
                maxTotalImageBytes = maxTotalImageBytes,
                allowLoopbackForTesting = allowLoopbackForTesting,
                onImagePacked = { meta, bytes ->
                    writeZipEntryBytes(zip, meta.zipPath, bytes)
                    items += """<item id="${xml(meta.id)}" href="${xml(meta.href)}" media-type="${xml(meta.mediaType)}"/>"""
                }
            )

            chapters.forEachIndexed { index, chapter ->
                currentCoroutineContext().ensureActive()
                val sections = splitBodyAndAuthorNote(chapter.content)
                val bodyHtml = buildString {
                    sections.bodyLines.forEach { line ->
                        append(renderLineAsync(line, packer))
                    }
                    if (sections.authorNoteLines.isNotEmpty()) {
                        append("<aside class=\"author-note\"><p class=\"author-note-title\">作者的话</p>")
                        sections.authorNoteLines.forEach { noteLine ->
                            append(renderLineAsync(noteLine, packer))
                        }
                        append("</aside>")
                    }
                }
                val name = "chapter$index.xhtml"
                writeZipEntryText(zip, "OEBPS/$name", epubPage(chapter.title, bodyHtml))
                items += """<item id="c$index" href="$name" media-type="application/xhtml+xml"/>"""
                spine += """<itemref idref="c$index"/>"""
                nav += """<li><a href="$name">${xml(chapter.title)}</a></li>"""

                onProgress?.invoke(
                    BookExportProgress(
                        completedChapters = index + 1,
                        totalChapters = chapters.size,
                        packedImages = packer.packedItems.size,
                        failedImages = packer.failedCount,
                        message = "正在打包第 ${index + 1}/${chapters.size} 章（插图 ${packer.packedItems.size} 张）"
                    )
                )
            }

            writeEpubTrailerEntries(zip, book, items, spine, nav)

            return BookExportResult(
                format = BookExportFormat.EPUB,
                exportedChapters = chapters.size,
                missingChapters = missingCount,
                includeIllustrations = true,
                totalImageRefs = packer.totalImageRefs,
                packedImages = packer.packedItems.size,
                deduplicatedImages = packer.deduplicatedHits,
                failedImages = packer.failedCount,
                packedImageBytes = packer.totalBytes
            )
        }
    }

    private fun renderLineSync(line: String): String {
        val matches = EpubIllustrationPacker.ILLUSTRATION_TAG_REGEX.findAll(line).toList()
        if (matches.isEmpty()) return "<p>${xml(line)}</p>"
        val sb = StringBuilder()
        var cursor = 0
        for (match in matches) {
            val before = line.substring(cursor, match.range.first).trim()
            if (before.isNotEmpty()) sb.append("<p>").append(xml(before)).append("</p>")
            sb.append("<p class=\"illustration-fallback\">[插图]</p>")
            cursor = match.range.last + 1
        }
        val after = line.substring(cursor).trim()
        if (after.isNotEmpty()) sb.append("<p>").append(xml(after)).append("</p>")
        return sb.toString()
    }

    private suspend fun renderLineAsync(line: String, packer: EpubIllustrationPacker): String {
        val matches = EpubIllustrationPacker.ILLUSTRATION_TAG_REGEX.findAll(line).toList()
        if (matches.isEmpty()) return "<p>${xml(line)}</p>"
        val sb = StringBuilder()
        var cursor = 0
        for (match in matches) {
            currentCoroutineContext().ensureActive()
            val before = line.substring(cursor, match.range.first).trim()
            if (before.isNotEmpty()) sb.append("<p>").append(xml(before)).append("</p>")
            val rawUrl = match.groupValues[1]
            when (val outcome = packer.pack(rawUrl)) {
                is EpubIllustrationPacker.PackOutcome.Packed -> {
                    sb.append("<div class=\"illustration\"><img src=\"")
                        .append(xml(outcome.item.href))
                        .append("\" alt=\"插图\"/></div>")
                }
                is EpubIllustrationPacker.PackOutcome.Fallback -> {
                    sb.append("<p class=\"illustration-fallback\">[")
                        .append(xml(outcome.reason))
                        .append("]</p>")
                }
            }
            cursor = match.range.last + 1
        }
        val after = line.substring(cursor).trim()
        if (after.isNotEmpty()) sb.append("<p>").append(xml(after)).append("</p>")
        return sb.toString()
    }

    private const val EPUB_STYLESHEET = """
body { font-family: -apple-system, "PingFang SC", "Noto Serif CJK SC", serif; line-height: 1.8; margin: 1em; color: #222; }
h1 { font-size: 1.35em; margin: 0.6em 0 1em 0; font-weight: 600; }
p { margin: 0.6em 0; text-indent: 2em; }
.illustration { margin: 1.2em 0; text-align: center; page-break-inside: avoid; }
.illustration img { max-width: 100%; height: auto; border-radius: 6px; }
.illustration-fallback { margin: 0.9em 0; padding: 0.55em 0.9em; text-indent: 0; text-align: center; font-size: 0.9em; color: #757a85; background-color: #f3f4f6; border-radius: 6px; }
.author-note { margin-top: 1.8em; padding: 0.9em 1.1em; border-left: 3px solid #9aa2b1; background-color: #f6f7f9; color: #525866; border-radius: 0 8px 8px 0; font-size: 0.92em; line-height: 1.7; }
.author-note p { text-indent: 0; margin: 0.35em 0; }
.author-note-title { font-weight: 600; color: #363c48; margin-bottom: 0.45em; }
"""
}
