package com.novelai.assistant.data.sf

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 已拉取并经过魔数与安全校验的插图二进制载荷。
 */
data class FetchedIllustration(
    val bytes: ByteArray,
    val mimeType: String
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FetchedIllustration) return false
        return mimeType == other.mimeType && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int = 31 * mimeType.hashCode() + bytes.contentHashCode()
}

/**
 * 可替换的 EPUB 插图拉取器接口，便于在纯 JVM 单测中注入 MockWebServer 或假实现。
 */
fun interface EpubIllustrationFetcher {
    suspend fun fetch(url: String): Result<FetchedIllustration>

    /**
     * 带剩余容量上限的拉取入口，默认委托给 [fetch]，支持实现方在读取响应流时即按剩余配额截断。
     */
    suspend fun fetch(url: String, maxBytes: Int): Result<FetchedIllustration> = fetch(url)
}

/**
 * 打包进 EPUB 归档的单张离线插图元数据（不常驻图片字节数组，避免整书导出峰值 OOM）。
 */
data class PackedIllustration(
    val id: String,
    val href: String,
    val zipPath: String,
    val mediaType: String,
    val sizeBytes: Long
)

/**
 * 导出实时进度快照（用于弹窗进度条与插图统计展示）。
 */
data class BookExportProgress(
    val completedChapters: Int = 0,
    val totalChapters: Int = 0,
    val packedImages: Int = 0,
    val failedImages: Int = 0,
    val message: String = ""
) {
    val fraction: Float
        get() = if (totalChapters <= 0) 0f else (completedChapters.toFloat() / totalChapters).coerceIn(0f, 1f)
}

/**
 * 书籍导出完成统计摘要。
 */
data class BookExportResult(
    val format: BookExportFormat,
    val exportedChapters: Int,
    val missingChapters: Int = 0,
    val includeIllustrations: Boolean = false,
    val totalImageRefs: Int = 0,
    val packedImages: Int = 0,
    val deduplicatedImages: Int = 0,
    val failedImages: Int = 0,
    val packedImageBytes: Long = 0L
) {
    fun summaryMessage(): String {
        val base = "已导出 ${format.extension.uppercase()}（共 $exportedChapters 章" +
            (if (missingChapters > 0) "，缺 $missingChapters 章" else "") + "）"
        if (format != BookExportFormat.EPUB || !includeIllustrations || totalImageRefs == 0) {
            return base
        }
        val sizeMb = String.format(Locale.US, "%.2f", packedImageBytes / 1_048_576.0)
        val imgParts = buildList {
            add("已打包 $packedImages 张插图（$sizeMb MB）")
            if (deduplicatedImages > 0) add("复用去重 $deduplicatedImages 处")
            if (failedImages > 0) add("$failedImages 处失败已占位")
        }
        return "$base · ${imgParts.joinToString("，")}"
    }
}

/**
 * 默认安全的 OkHttp 插图拉取器：
 * - 生产默认严禁访问回环与非公网私网 IP（含 DNS 解析阶段全量校验与 IPv4-mapped/ULA 拦截），仅测试可显式开启 [allowLoopbackForTesting]
 * - 关闭自动重定向并手动逐跳处理（最多 5 跳），每跳重新校验协议、无 userInfo 与公网目标
 * - 独立连接 8s / 读取 12s / 写入 8s / 整体调用 20s 超时，支持协程取消时立即 `call.cancel()`
 * - 强制按 `min(maxSingleImageBytes, 剩余整书配额)` 流式读取截断，并通过魔数强校验防止伪造 MIME
 */
class DefaultEpubIllustrationFetcher(
    private val maxSingleImageBytes: Int = EpubIllustrationPacker.DEFAULT_MAX_SINGLE_IMAGE_BYTES,
    private val allowLoopbackForTesting: Boolean = false,
    private val client: OkHttpClient = defaultClient(allowLoopbackForTesting)
) : EpubIllustrationFetcher {

    private sealed interface HopOutcome {
        data class Success(val payload: FetchedIllustration) : HopOutcome
        data class Redirect(val location: String?, val baseUrl: HttpUrl) : HopOutcome
        data class Failed(val error: Throwable) : HopOutcome
    }

    override suspend fun fetch(url: String): Result<FetchedIllustration> =
        fetch(url, maxSingleImageBytes)

    override suspend fun fetch(url: String, maxBytes: Int): Result<FetchedIllustration> {
        val effectiveMaxBytes = minOf(maxSingleImageBytes, maxBytes).coerceAtLeast(0)
        if (effectiveMaxBytes <= 0) {
            return Result.failure(IllegalStateException("整书插图容量配额已耗尽"))
        }

        var currentUrl = EpubIllustrationPacker.validateImageUrl(url, allowLoopbackForTesting)
            ?: return Result.failure(IllegalArgumentException("不支持或被拦截的插图地址"))

        for (hop in 0..MAX_REDIRECT_HOPS) {
            val request = Request.Builder()
                .url(currentUrl)
                .header("Accept", "image/webp,image/png,image/jpeg,image/gif,*/*;q=0.8")
                .header("User-Agent", "BoluoMiNovel/1.6 (EPUB Illustration Packer)")
                .get()
                .build()

            when (val outcome = executeSingleHop(request, effectiveMaxBytes)) {
                is HopOutcome.Success -> return Result.success(outcome.payload)
                is HopOutcome.Failed -> return Result.failure(outcome.error)
                is HopOutcome.Redirect -> {
                    if (hop >= MAX_REDIRECT_HOPS) {
                        return Result.failure(IllegalStateException("插图重定向次数过多"))
                    }
                    val location = outcome.location?.trim()
                    if (location.isNullOrEmpty()) {
                        return Result.failure(IllegalStateException("重定向缺少目标地址"))
                    }
                    val resolved = outcome.baseUrl.resolve(location)?.toString()
                        ?: return Result.failure(IllegalArgumentException("非法重定向地址"))
                    val validatedNext = EpubIllustrationPacker.validateImageUrl(resolved, allowLoopbackForTesting)
                        ?: return Result.failure(IllegalArgumentException("重定向目标地址不受允许"))
                    currentUrl = validatedNext
                }
            }
        }
        return Result.failure(IllegalStateException("插图重定向次数过多"))
    }

    private suspend fun executeSingleHop(request: Request, effectiveMaxBytes: Int): HopOutcome =
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (!cont.isActive) return
                    if (call.isCanceled()) {
                        cont.resumeWithException(CancellationException("插图下载已取消", e))
                    } else {
                        cont.resume(HopOutcome.Failed(e))
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        response.use { resp ->
                            val code = resp.code
                            if (code in REDIRECT_CODES) {
                                if (cont.isActive) {
                                    cont.resume(HopOutcome.Redirect(resp.header("Location"), resp.request.url))
                                }
                                return
                            }
                            if (!resp.isSuccessful) {
                                if (cont.isActive) cont.resume(HopOutcome.Failed(IllegalStateException("HTTP $code")))
                                return
                            }
                            val body = resp.body
                            if (body == null) {
                                if (cont.isActive) cont.resume(HopOutcome.Failed(IllegalStateException("空响应体")))
                                return
                            }
                            val declaredLength = body.contentLength()
                            if (declaredLength > effectiveMaxBytes.toLong()) {
                                if (cont.isActive) cont.resume(HopOutcome.Failed(IllegalStateException("图片体积超过配额上限")))
                                return
                            }
                            val bytes = readBoundedBytes(body.byteStream(), effectiveMaxBytes)
                            if (bytes == null) {
                                if (cont.isActive) cont.resume(HopOutcome.Failed(IllegalStateException("图片体积超过配额上限")))
                                return
                            }
                            if (bytes.isEmpty()) {
                                if (cont.isActive) cont.resume(HopOutcome.Failed(IllegalStateException("图片内容为空")))
                                return
                            }
                            val mime = EpubIllustrationPacker.resolveAllowedMime(resp.header("Content-Type"), bytes)
                            if (mime == null) {
                                if (cont.isActive) {
                                    cont.resume(HopOutcome.Failed(IllegalArgumentException("图片格式不受支持或内容与声明不符")))
                                }
                                return
                            }
                            if (cont.isActive) cont.resume(HopOutcome.Success(FetchedIllustration(bytes, mime)))
                        }
                    } catch (e: CancellationException) {
                        if (cont.isActive) cont.resumeWithException(e)
                    } catch (e: Exception) {
                        if (!cont.isActive) return
                        if (call.isCanceled()) {
                            cont.resumeWithException(CancellationException("插图下载已取消", e))
                        } else {
                            cont.resume(HopOutcome.Failed(e))
                        }
                    }
                }
            })
        }

    private fun readBoundedBytes(stream: InputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    companion object {
        private const val MAX_REDIRECT_HOPS = 5
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

        fun defaultClient(allowLoopbackForTesting: Boolean = false): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .dns(safeDns(allowLoopbackForTesting))
            .build()

        internal fun safeDns(allowLoopbackForTesting: Boolean): Dns = Dns { hostname ->
            val resolved = Dns.SYSTEM.lookup(hostname)
            if (resolved.isEmpty() || resolved.any { !EpubIllustrationPacker.isPublicAddress(it, allowLoopbackForTesting) }) {
                throw UnknownHostException("拒绝访问非公网地址: $hostname")
            }
            resolved
        }
    }
}

/**
 * 负责单本 EPUB 导出过程中的插图 URL 校验、按 URL 去重缓存、剩余体积配额控制、魔数强校验与资源编号。
 * 配合 [onImagePacked] 回调支持边打包边流式写入归档，不在内存中累计全书图片字节。
 */
class EpubIllustrationPacker(
    private val fetcher: EpubIllustrationFetcher = DefaultEpubIllustrationFetcher(),
    private val maxSingleImageBytes: Int = DEFAULT_MAX_SINGLE_IMAGE_BYTES,
    private val maxTotalImageBytes: Long = DEFAULT_MAX_TOTAL_IMAGE_BYTES,
    private val allowLoopbackForTesting: Boolean = false,
    private val onImagePacked: (meta: PackedIllustration, bytes: ByteArray) -> Unit = { _, _ -> }
) {
    sealed interface PackOutcome {
        data class Packed(val item: PackedIllustration, val deduplicated: Boolean) : PackOutcome
        data class Fallback(val reason: String) : PackOutcome
    }

    private sealed interface CacheEntry {
        data class Ready(val item: PackedIllustration) : CacheEntry
        data class Failed(val reason: String) : CacheEntry
    }

    private val cache = LinkedHashMap<String, CacheEntry>()
    private val packedList = mutableListOf<PackedIllustration>()
    private var nextIndex = 1
    var totalImageRefs: Int = 0
        private set
    var deduplicatedHits: Int = 0
        private set
    var failedCount: Int = 0
        private set
    var totalBytes: Long = 0L
        private set

    val packedItems: List<PackedIllustration> get() = packedList.toList()

    suspend fun pack(rawUrl: String): PackOutcome {
        totalImageRefs++
        val normalizedUrl = validateImageUrl(rawUrl, allowLoopbackForTesting)
        if (normalizedUrl == null) {
            failedCount++
            return PackOutcome.Fallback("插图链接无效或不受允许，已省略")
        }

        cache[normalizedUrl]?.let { cached ->
            return when (cached) {
                is CacheEntry.Ready -> {
                    deduplicatedHits++
                    PackOutcome.Packed(cached.item, deduplicated = true)
                }
                is CacheEntry.Failed -> {
                    failedCount++
                    PackOutcome.Fallback(cached.reason)
                }
            }
        }

        val remainingBookBudget = (maxTotalImageBytes - totalBytes).coerceAtLeast(0L)
        if (remainingBookBudget <= 0L) {
            val reason = "整书插图总容量已达上限，已跳过"
            cache[normalizedUrl] = CacheEntry.Failed(reason)
            failedCount++
            return PackOutcome.Fallback(reason)
        }

        val effectiveMaxBytes = minOf(maxSingleImageBytes.toLong(), remainingBookBudget).toInt()
        val fetched = try {
            fetcher.fetch(normalizedUrl, effectiveMaxBytes)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }

        val failure = fetched.exceptionOrNull()
        if (failure is CancellationException) {
            throw failure
        }

        val payload = fetched.getOrNull()
        if (payload == null) {
            val detail = failure?.message?.takeIf { it.isNotBlank() } ?: "下载失败"
            val reason = "插图下载失败（$detail）"
            cache[normalizedUrl] = CacheEntry.Failed(reason)
            failedCount++
            return PackOutcome.Fallback(reason)
        }

        if (payload.bytes.isEmpty()) {
            val reason = "插图内容为空"
            cache[normalizedUrl] = CacheEntry.Failed(reason)
            failedCount++
            return PackOutcome.Fallback(reason)
        }

        if (payload.bytes.size > maxSingleImageBytes) {
            val reason = "插图超过单张大小限制，已跳过"
            cache[normalizedUrl] = CacheEntry.Failed(reason)
            failedCount++
            return PackOutcome.Fallback(reason)
        }

        if (totalBytes + payload.bytes.size > maxTotalImageBytes) {
            val reason = "整书插图总容量超出上限，已跳过"
            cache[normalizedUrl] = CacheEntry.Failed(reason)
            failedCount++
            return PackOutcome.Fallback(reason)
        }

        val resolvedMime = resolveAllowedMime(payload.mimeType, payload.bytes)
        if (resolvedMime == null) {
            val reason = "不支持或与魔数不符的插图格式"
            cache[normalizedUrl] = CacheEntry.Failed(reason)
            failedCount++
            return PackOutcome.Fallback(reason)
        }

        val ext = extensionForMime(resolvedMime)
        val seq = String.format(Locale.US, "%03d", nextIndex++)
        val id = "img_$seq"
        val href = "images/$id.$ext"
        val item = PackedIllustration(
            id = id,
            href = href,
            zipPath = "OEBPS/$href",
            mediaType = resolvedMime,
            sizeBytes = payload.bytes.size.toLong()
        )
        onImagePacked(item, payload.bytes)
        totalBytes += item.sizeBytes
        packedList += item
        cache[normalizedUrl] = CacheEntry.Ready(item)
        return PackOutcome.Packed(item, deduplicated = false)
    }

    companion object {
        const val DEFAULT_MAX_SINGLE_IMAGE_BYTES = 5 * 1024 * 1024
        const val DEFAULT_MAX_TOTAL_IMAGE_BYTES = 80L * 1024 * 1024

        /**
         * 匹配所有 `[img]url[/img]` 或 `[img=w,h]url[/img]` 标记（含非法协议以便做安全容错回退）。
         */
        val ILLUSTRATION_TAG_REGEX = Regex(
            "\\[img(?:=[^]]*)?]\\s*([^\\s\\[]+?)\\s*\\[/img]",
            RegexOption.IGNORE_CASE
        )

        private val ALLOWED_MIMES = setOf("image/png", "image/jpeg", "image/webp", "image/gif")
        private val IPV4_LITERAL_REGEX = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

        fun validateImageUrl(rawUrl: String, allowLoopbackForTesting: Boolean = false): String? {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) return null
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
            if (scheme != "http" && scheme != "https") return null
            val host = uri.host?.trim()?.lowercase(Locale.ROOT) ?: return null
            if (host.isEmpty()) return null
            if (uri.userInfo != null) return null

            val cleanHost = host.removePrefix("[").removeSuffix("]")
            if (!allowLoopbackForTesting) {
                if (cleanHost == "localhost" ||
                    cleanHost.endsWith(".localhost") ||
                    cleanHost.endsWith(".local") ||
                    cleanHost.endsWith(".internal")
                ) {
                    return null
                }
            }

            if (isIpLiteral(cleanHost)) {
                val parsedIp = runCatching { InetAddress.getByName(cleanHost) }.getOrNull() ?: return null
                if (!isPublicAddress(parsedIp, allowLoopbackForTesting)) return null
            }
            return trimmed
        }

        private fun isIpLiteral(host: String): Boolean =
            IPV4_LITERAL_REGEX.matches(host) || host.contains(':')

        /**
         * 严格判定 [address] 是否为可安全访问的公网 IP；
         * 拒绝回环、链路本地、私网、多播、0.0.0.0/8、100.64.0.0/10 (CGNAT)、IPv6 ULA (fc00::/7) 与 IPv4-mapped 非公网地址。
         */
        fun isPublicAddress(address: InetAddress, allowLoopbackForTesting: Boolean = false): Boolean {
            val raw = address.address
            // IPv6 IPv4-mapped (::ffff:a.b.c.d) -> 解包按 IPv4 规则校验
            if (raw.size == 16 && isIpv4Mapped(raw)) {
                val v4Bytes = raw.copyOfRange(12, 16)
                val v4 = runCatching { InetAddress.getByAddress(v4Bytes) }.getOrNull() ?: return false
                return isPublicAddress(v4, allowLoopbackForTesting)
            }

            if (address.isLoopbackAddress) {
                return allowLoopbackForTesting
            }
            if (address.isAnyLocalAddress ||
                address.isLinkLocalAddress ||
                address.isSiteLocalAddress ||
                address.isMulticastAddress
            ) {
                return false
            }

            return when (address) {
                is Inet4Address -> isPublicIpv4(raw)
                is Inet6Address -> isPublicIpv6(raw)
                else -> false
            }
        }

        private fun isIpv4Mapped(bytes16: ByteArray): Boolean {
            for (i in 0..9) {
                if (bytes16[i] != 0.toByte()) return false
            }
            return bytes16[10] == 0xFF.toByte() && bytes16[11] == 0xFF.toByte()
        }

        private fun isPublicIpv4(bytes: ByteArray): Boolean {
            if (bytes.size != 4) return false
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            return when {
                b0 == 0 -> false // 0.0.0.0/8
                b0 == 10 -> false // 10.0.0.0/8
                b0 == 100 && b1 in 64..127 -> false // 100.64.0.0/10 CGNAT
                b0 == 127 -> false // 127.0.0.0/8 loopback
                b0 == 169 && b1 == 254 -> false // 169.254.0.0/16 link-local / cloud metadata
                b0 == 172 && b1 in 16..31 -> false // 172.16.0.0/12
                b0 == 192 && b1 == 0 && b2 == 0 -> false // 192.0.0.0/24 IETF protocol assignments
                b0 == 192 && b1 == 0 && b2 == 2 -> false // 192.0.2.0/24 TEST-NET-1
                b0 == 192 && b1 == 168 -> false // 192.168.0.0/16
                b0 == 198 && b1 in 18..19 -> false // 198.18.0.0/15 benchmarking
                b0 == 198 && b1 == 51 && b2 == 100 -> false // 198.51.100.0/24 TEST-NET-2
                b0 == 203 && b1 == 0 && b2 == 113 -> false // 203.0.113.0/24 TEST-NET-3
                b0 >= 224 -> false // multicast & reserved/broadcast
                else -> true
            }
        }

        private fun isPublicIpv6(bytes: ByteArray): Boolean {
            if (bytes.size != 16) return false
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            // fc00::/7 Unique Local Address (ULA)
            if ((b0 and 0xFE) == 0xFC) return false
            // fe80::/10 Link-local, fec0::/10 deprecated site-local
            if (b0 == 0xFE && (b1 and 0xC0) in setOf(0x80, 0xC0)) return false
            // ff00::/8 Multicast
            if (b0 == 0xFF) return false
            // 2001:db8::/32 Documentation
            if (b0 == 0x20 && b1 == 0x01 && b2 == 0x0D && b3 == 0xB8) return false
            return true
        }

        /**
         * 魔数强校验：无论响应头声明何种 MIME，均必须通过魔数嗅探确认真实二进制格式；
         * 若响应头显式声明了图片类型，则必须与魔数嗅探结果一致，彻底防止伪造 MIME 的 HTML/文本入包。
         */
        fun resolveAllowedMime(rawContentType: String?, bytes: ByteArray): String? {
            if (bytes.isEmpty()) return null
            val sniffed = sniffMagicMime(bytes) ?: return null
            val normalizedHeader = rawContentType
                ?.substringBefore(';')
                ?.trim()
                ?.lowercase(Locale.ROOT)
                ?.let { if (it == "image/jpg") "image/jpeg" else it }
                .orEmpty()

            if (normalizedHeader.isEmpty() ||
                normalizedHeader == "application/octet-stream" ||
                normalizedHeader == "binary/octet-stream"
            ) {
                return sniffed
            }
            if (normalizedHeader in ALLOWED_MIMES && normalizedHeader == sniffed) {
                return sniffed
            }
            return null
        }

        fun sniffMagicMime(bytes: ByteArray): String? {
            if (bytes.size >= 8 &&
                bytes[0] == 0x89.toByte() &&
                bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x4E.toByte() &&
                bytes[3] == 0x47.toByte() &&
                bytes[4] == 0x0D.toByte() &&
                bytes[5] == 0x0A.toByte() &&
                bytes[6] == 0x1A.toByte() &&
                bytes[7] == 0x0A.toByte()
            ) {
                return "image/png"
            }
            if (bytes.size >= 3 &&
                bytes[0] == 0xFF.toByte() &&
                bytes[1] == 0xD8.toByte() &&
                bytes[2] == 0xFF.toByte()
            ) {
                return "image/jpeg"
            }
            if (bytes.size >= 6 &&
                bytes[0] == 0x47.toByte() &&
                bytes[1] == 0x49.toByte() &&
                bytes[2] == 0x46.toByte() &&
                bytes[3] == 0x38.toByte() &&
                (bytes[4] == 0x37.toByte() || bytes[4] == 0x39.toByte()) &&
                bytes[5] == 0x61.toByte()
            ) {
                return "image/gif"
            }
            if (bytes.size >= 12 &&
                bytes[0] == 0x52.toByte() &&
                bytes[1] == 0x49.toByte() &&
                bytes[2] == 0x46.toByte() &&
                bytes[3] == 0x46.toByte() &&
                bytes[8] == 0x57.toByte() &&
                bytes[9] == 0x45.toByte() &&
                bytes[10] == 0x42.toByte() &&
                bytes[11] == 0x50.toByte()
            ) {
                return "image/webp"
            }
            return null
        }

        fun extensionForMime(mime: String): String = when (mime) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            else -> "jpg"
        }
    }
}
