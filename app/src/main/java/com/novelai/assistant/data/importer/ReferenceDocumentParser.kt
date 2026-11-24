package com.novelai.assistant.data.importer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import javax.inject.Singleton

data class ParsedReferenceDocument(
    val fileName: String,
    val content: String,
    val originalCharCount: Int,
    val wasTruncated: Boolean
)

/**
 * 从零创作参考资料解析器：
 * - 支持 TXT / MD / EPUB / JSON / CSV 等文本资料提取与编码自动识别（兼容 UTF-8 / GB18030）
 * - 单条写入文本受 120,000 字符上限保护，防止 SQLite CursorWindow 溢出
 */
@Singleton
class ReferenceDocumentParser @Inject constructor(
    @ApplicationContext private val context: Context,
    private val txtImporter: TxtImporter,
    private val epubImporter: EpubImporter
) {
    suspend fun parseFromUri(uri: Uri): Result<ParsedReferenceDocument> = withContext(Dispatchers.IO) {
        runCatching {
            val fileName = queryDisplayName(uri)?.takeIf { it.isNotBlank() }
                ?: error("无法读取文件名")
            val ext = fileName.substringAfterLast('.', "").lowercase()

            if (ext in UNSUPPORTED_BINARY_EXTS) {
                error("暂不支持 .$ext 二进制文档，请先转为 TXT / MD / EPUB 后再上传")
            }

            val rawText = when (ext) {
                "epub" -> {
                    val parsed = context.contentResolver.openInputStream(uri)?.use { stream ->
                        epubImporter.parse(stream, fileName)
                    } ?: error("无法打开 EPUB 文件")
                    buildString {
                        if (parsed.title.isNotBlank()) appendLine("《${parsed.title}》")
                        if (parsed.author.isNotBlank()) appendLine("作者：${parsed.author}")
                        if (isNotEmpty()) appendLine()
                        parsed.chapters.forEach { ch ->
                            if (ch.title.isNotBlank()) appendLine("### ${ch.title}")
                            appendLine(ch.content.trim())
                            appendLine()
                        }
                    }.trim()
                }
                in SUPPORTED_TEXT_EXTS, "" -> {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { stream ->
                        readBoundedBytes(stream, MAX_READ_BYTES)
                    } ?: error("无法打开文件")
                    if (bytes.isEmpty()) error("文件内容为空")
                    if (looksLikeBinary(bytes)) {
                        error("文件似乎为二进制格式（.$ext），请使用 TXT / MD / EPUB 等文本文件")
                    }
                    txtImporter.decodeText(bytes).trim()
                }
                else -> error("暂不支持 .$ext 格式（当前支持 TXT / MD / EPUB / JSON / CSV）")
            }

            if (rawText.isBlank()) {
                error("未从文件中提取到有效文字内容")
            }

            val normalized = rawText.replace("\r\n", "\n").trim()
            val originalLen = normalized.length
            val truncated = originalLen > MAX_STORED_CHARS
            val finalContent = if (truncated) normalized.take(MAX_STORED_CHARS) else normalized

            ParsedReferenceDocument(
                fileName = fileName,
                content = finalContent,
                originalCharCount = originalLen,
                wasTruncated = truncated
            )
        }
    }

    private fun readBoundedBytes(stream: java.io.InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (total < maxBytes) {
            val read = stream.read(buffer, 0, minOf(buffer.size, maxBytes - total))
            if (read <= 0) break
            out.write(buffer, 0, read)
            total += read
        }
        return out.toByteArray()
    }

    private fun looksLikeBinary(bytes: ByteArray): Boolean {
        val sampleSize = minOf(bytes.size, 4096)
        if (sampleSize == 0) return false
        // 若包含 UTF-16 BOM 则视作合法文本
        if (bytes.size >= 2 &&
            ((bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) ||
                (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()))
        ) {
            return false
        }
        var nulCount = 0
        for (i in 0 until sampleSize) {
            if (bytes[i] == 0.toByte()) nulCount++
        }
        return nulCount > 2
    }

    private fun queryDisplayName(uri: Uri): String? {
        if (uri.scheme == "content") {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (cursor.moveToFirst() && nameIdx >= 0) {
                    return cursor.getString(nameIdx)
                }
            }
        }
        return uri.lastPathSegment
    }

    companion object {
        const val MAX_STORED_CHARS = 120_000
        private const val MAX_READ_BYTES = 3 * 1024 * 1024

        private val SUPPORTED_TEXT_EXTS = setOf("txt", "md", "markdown", "json", "csv", "text", "yaml", "yml")
        private val UNSUPPORTED_BINARY_EXTS = setOf(
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx",
            "jpg", "jpeg", "png", "webp", "gif", "zip", "rar", "7z", "apk"
        )
    }
}
