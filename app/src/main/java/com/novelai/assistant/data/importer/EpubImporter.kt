package com.novelai.assistant.data.importer

import com.novelai.assistant.data.db.BookSourceType
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeVisitor
import org.jsoup.parser.Parser
import java.io.File
import java.io.InputStream
import java.net.URLDecoder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton

/**
 * EPUB 导入：container.xml → OPF → spine 顺序解析，jsoup 提取正文与封面。
 * 结构异常时宽容降级（缺标题用「第 N 节」）。
 */
@Singleton
class EpubImporter @Inject constructor() : BookImporter {

    override fun sourceType(): BookSourceType = BookSourceType.LOCAL_EPUB

    override suspend fun parse(inputStream: InputStream, fileName: String): ParsedBook {
        val tmp = File.createTempFile("novelai_epub", ".zip")
        try {
            inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
            ZipFile(tmp).use { zip ->
                return parseZip(zip, fileName)
            }
        } finally {
            tmp.delete()
        }
    }

    private fun parseZip(zip: ZipFile, fileName: String): ParsedBook {
        val containerEntry = zip.getEntry("META-INF/container.xml")
            ?: return fallback(zip, fileName)
        val container = parseEntry(zip, containerEntry, Parser.xmlParser())
        val opfEntry = container.getAllElements().asSequence()
            .filter { it.tag().localName() == "rootfile" }
            .firstNotNullOfOrNull { findEntry(zip, "", it.attr("full-path")) }
            ?: return fallback(zip, fileName)
        val opfBaseDir = opfEntry.name.substringBeforeLast('/', "")
        val opf = parseEntry(zip, opfEntry, Parser.xmlParser())
        val elements = opf.getAllElements()
        val metadata = elements.firstOrNull { it.tag().localName() == "metadata" } ?: opf
        val title = metadata.dublinCoreText("title") ?: cleanTitle(fileName)
        val author = metadata.dublinCoreText("creator").orEmpty()

        // manifest: id → (href, mediaType, properties)
        data class ManifestItem(val id: String, val href: String, val mediaType: String, val properties: String)
        val manifest = elements.asSequence()
            .filter { it.tag().localName() == "item" }
            .mapNotNull { el ->
                val id = el.attr("id")
                val href = el.attr("href")
                if (id.isBlank() || href.isBlank()) null
                else ManifestItem(id, href, el.attr("media-type"), el.attr("properties"))
            }
            .toList()
        val byId = manifest.associateBy { it.id }

        val legacyCoverId = metadata.children().firstOrNull {
            it.tag().localName() == "meta" && it.attr("name").equals("cover", ignoreCase = true)
        }?.attr("content")?.trim()
        val coverItem = manifest.firstOrNull { "cover-image" in it.properties.split(WHITESPACE) }
            ?: legacyCoverId?.let(byId::get)
            ?: manifest.firstOrNull { it.id.contains("cover", true) && it.mediaType.startsWith("image/") }
        val coverBytes = coverItem?.let { findEntry(zip, opfBaseDir, it.href) }
            ?.let { entry -> zip.getInputStream(entry).use { it.readBytes() } }

        val chapters = mutableListOf<ParsedChapter>()
        val missing = mutableListOf<String>()
        for (ref in elements.filter { it.tag().localName() == "itemref" }) {
            val id = ref.attr("idref")
            val item = byId[id]
            val entry = item?.let { findEntry(zip, opfBaseDir, it.href) }
            if (item == null || entry == null) {
                missing += item?.href ?: id.ifBlank { "无章节标识" }
                continue
            }
            if (!item.mediaType.contains("html", true) && !isHtmlPath(entry.name)) continue
            val doc = parseEntry(zip, entry, Parser.htmlParser())
            doc.select("script,style,nav").remove()
            val heading = doc.selectFirst("h1,h2,h3")
            val docTitle = heading?.text().orEmpty().trim().ifBlank { doc.title().trim() }
            heading?.remove()
            doc.select("footer").remove()
            val paragraphs = extractParagraphs(doc.body())
            if (paragraphs.isEmpty()) {
                // A title page, illustration or table of contents can lack body text.
                if (heading?.hasText() != true && doc.selectFirst("img,svg,image") == null &&
                    "nav" !in item.properties.split(WHITESPACE) && ref.attr("linear") != "no"
                ) missing += docTitle.ifBlank { item.href }
                continue
            }
            chapters += ParsedChapter(docTitle.ifBlank { "第 ${chapters.size + 1} 节" }, paragraphs.joinToString("\n\n"))
        }
        require(missing.isEmpty()) {
            "EPUB 有 ${missing.size} 个章节文件缺失或无正文，未导入：" +
                missing.joinToString("、", limit = 5, truncated = "…")
        }

        if (chapters.isEmpty()) return fallback(zip, fileName, title, author, coverBytes)
        return ParsedBook(title, author, coverBytes, chapters, sourceType(), fileName)
    }

    // Visit each text node once so nested blocks do not duplicate their descendants.
    private fun extractParagraphs(body: Element): List<String> {
        val paragraphs = mutableListOf<String>()
        val line = StringBuilder()
        fun flush() {
            if (line.isEmpty()) return
            collapse(line.toString()).takeIf { it.isNotBlank() }?.let(paragraphs::add)
            line.clear()
        }
        body.traverse(object : NodeVisitor {
            override fun head(node: Node, depth: Int) {
                when {
                    node is TextNode -> line.append(node.wholeText)
                    node is Element && (node.isBlock || node.normalName() == "br") -> flush()
                }
            }

            override fun tail(node: Node, depth: Int) {
                if (node is Element && node.isBlock) flush()
            }
        })
        flush()
        return paragraphs
    }

    private fun fallback(
        zip: ZipFile,
        fileName: String,
        title: String = cleanTitle(fileName),
        author: String = "",
        coverBytes: ByteArray? = null
    ): ParsedBook {
        // 兜底：抓取 zip 内所有 html/xhtml 按文件名顺序拼接为单章
        val allText = zip.entries().asSequence()
            .filter { !it.isDirectory && isHtmlPath(it.name) }
            .sortedBy { it.name }
            .mapNotNull { entry ->
                runCatching {
                    val doc = parseEntry(zip, entry, Parser.htmlParser())
                    doc.select("script,style").remove()
                    doc.body()?.text()
                }.getOrNull()
            }
            .filter { !it.isNullOrBlank() }
            .joinToString("\n\n") { collapse(it) }
        val chapters = if (allText.isBlank()) emptyList() else listOf(ParsedChapter(title, allText))
        return ParsedBook(title, author, coverBytes, chapters, sourceType(), fileName)
    }

    private fun parseEntry(zip: ZipFile, entry: ZipEntry, parser: Parser) =
        zip.getInputStream(entry).use { Jsoup.parse(it, null, "", parser) }

    private fun Element.dublinCoreText(name: String): String? {
        val candidates = getAllElements().filter { it.tag().localName() == name && it.hasText() }
        return candidates.firstOrNull { it.tag().namespace() == DUBLIN_CORE_NAMESPACE }?.text()
            ?: candidates.firstOrNull { it.tagName() == name }?.text()
    }

    private fun findEntry(zip: ZipFile, baseDir: String, reference: String): ZipEntry? {
        val path = reference.trim().substringBefore('#').substringBefore('?')
        if (path.isEmpty() || path.startsWith('/') || URL_SCHEME.containsMatchIn(path)) return null

        // URLDecoder follows form rules. Preserve literal plus signs in EPUB paths.
        val decoded = decodePath(path.replace("+", "%2B"))
        return sequenceOf(decoded, path, decodePath(path))
            .distinct()
            .mapNotNull { resolveArchivePath(baseDir, it)?.let(zip::getEntry) }
            .firstOrNull { !it.isDirectory }
    }

    private fun decodePath(path: String): String =
        runCatching { URLDecoder.decode(path, "UTF-8") }.getOrDefault(path)

    private fun resolveArchivePath(baseDir: String, path: String): String? {
        if (path.startsWith('/')) return null
        val segments = ArrayDeque(baseDir.split('/').filter { it.isNotEmpty() })
        for (segment in path.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (segments.isEmpty()) return null else segments.removeLast()
                else -> segments.addLast(segment)
            }
        }
        return segments.joinToString("/").takeIf { it.isNotEmpty() }
    }

    private fun isHtmlPath(path: String): Boolean =
        path.substringAfterLast('.', "").lowercase() in HTML_EXTENSIONS

    private fun collapse(text: String): String = text.replace(WHITESPACE, " ").trim()

    private fun cleanTitle(fileName: String): String =
        fileName.substringAfterLast('/').substringAfterLast('\\').substringBeforeLast('.').ifBlank { "未命名" }

    private companion object {
        const val DUBLIN_CORE_NAMESPACE = "http://purl.org/dc/elements/1.1/"
        val WHITESPACE = Regex("\\s+")
        val URL_SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
        val HTML_EXTENSIONS = setOf("xhtml", "html", "htm")
    }
}
