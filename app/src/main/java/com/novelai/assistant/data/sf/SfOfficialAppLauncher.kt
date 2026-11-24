package com.novelai.assistant.data.sf

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * 官方菠萝包轻小说 App 与作品网页跳转辅助工具。
 * 仅通过标准 Android Intent 拉起官方客户端或浏览器页面，不传递会话 Cookie 或触碰购章接口。
 */
object SfOfficialAppLauncher {
    const val OFFICIAL_PACKAGE = "com.sfacg"
    private val digitsOnly = Regex("\\d+")

    /** 根据内部 bookId（支持 "sf:123" 或纯数字）构造官方作品页链接。 */
    fun buildOfficialNovelUrl(bookId: String): String? {
        val rawId = bookId.trim().removePrefix("sf:").trim()
        if (!digitsOnly.matches(rawId)) return null
        return "https://book.sfacg.com/Novel/$rawId/"
    }

    /** 拉起设备已安装的官方菠萝包 App，未安装或启动失败返回 false。 */
    fun launchOfficialApp(context: Context): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(OFFICIAL_PACKAGE)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: return false
        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    /** 使用系统浏览器打开官方作品网页，供未安装官方 App 时降级使用。 */
    fun openOfficialNovelWeb(context: Context, bookId: String): Boolean {
        val url = buildOfficialNovelUrl(bookId) ?: return false
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}
