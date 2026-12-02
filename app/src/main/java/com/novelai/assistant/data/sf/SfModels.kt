package com.novelai.assistant.data.sf

enum class SfFailureKind { AUTH, RISK, UNPURCHASED, NETWORK, SIGNATURE, INVALID, RATE_LIMIT, CLIENT, COOLDOWN }

class SfException(val kind: SfFailureKind, message: String, val retryAfterMillis: Long? = null) : Exception(message)

data class SfAccount(val id: String, val name: String, val vipLevel: Int = 0, val avatar: String? = null)

data class SfCloudShelf(val id: String, val name: String, val containsBook: Boolean?, val isDefault: Boolean)

enum class SfCloudShelfAddition { ADDED, ALREADY_PRESENT, REJECTED }

data class SfCloudShelfResult(val addition: SfCloudShelfAddition, val message: String) {
    val success: Boolean get() = addition != SfCloudShelfAddition.REJECTED
}

data class SfWealth(val fireMoney: Int = 0, val coupons: Int = 0, val vipLevel: Int = 0, val tickets: Int = 0)

data class SfSearchResult(
    val id: String,
    val title: String,
    val author: String,
    val cover: String?,
    val intro: String = "",
    val tags: List<String> = emptyList(),
    val point: Float = 0f,
    val markCount: Long = 0L,
    val viewTimes: Long = 0L,
    val charCount: Long = 0L,
    val isFinish: Boolean? = null
)

data class SfSysTag(val id: Int, val name: String)

enum class SfReviewKind { SHORT, LONG }

data class SfComment(
    val id: String,
    val displayName: String,
    val avatar: String?,
    val content: String,
    val createTime: String,
    val favCount: Int = 0,
    val replyNum: Int = 0,
    val vipLevel: Int = 0,
    val isStick: Boolean = false,
    val title: String? = null
)

data class SfBookDetail(
    val id: String,
    val title: String,
    val author: String,
    val cover: String?,
    val intro: String = "",
    val tags: List<String> = emptyList(),
    val typeName: String = "",
    val isFinish: Boolean = false,
    val charCount: Long = 0L,
    val markCount: Long = 0L,
    val viewTimes: Long = 0L,
    val favCount: Long = 0L,
    val ticketCount: Int = 0,
    val point: Float = 0f,
    val lastUpdateTime: String = "",
    val latestChapterTitle: String = "",
    val totalChapters: Int = 0,
    val authorId: String? = null
)

data class SfParagraphComment(
    val id: String,
    val row: Int,
    val displayName: String,
    val avatar: String?,
    val content: String,
    val createTime: String,
    val favCount: Int = 0,
    val replyNum: Int = 0,
    val roleName: String = "",
    val replies: List<SfParagraphReply> = emptyList()
)

data class SfParagraphReply(
    val id: String,
    val displayName: String,
    val avatar: String?,
    val content: String,
    val createTime: String,
    val roleName: String = ""
)

data class SfParagraphCommentSummary(
    val row: Int,
    val count: Int
)

data class SfSignResult(val success: Boolean, val message: String)

data class SfShelfBook(
    val id: String,
    val title: String,
    val author: String,
    val cover: String?,
    val shelf: String,
    val addedToShelfAt: Long? = null
)

data class SfRemoteChapter(val id: String, val title: String, val paid: Boolean, val volume: String)

data class SfCatalog(val id: String, val title: String, val author: String, val cover: String?, val chapters: List<SfRemoteChapter>)

data class SfResponse(
    val status: Int,
    val body: String,
    val cookies: List<String> = emptyList(),
    val retryAfterMillis: Long? = null
)

data class SfPurchasedBook(
    val id: String,
    val title: String,
    val author: String = "",
    val cover: String? = null,
    val intro: String = "",
    val isFinish: Boolean? = null,
    val purchasedChapterCount: Int? = null,
    val totalChapters: Int? = null,
    val lastPurchasedAt: String = ""
)

data class SfCouponItem(
    val id: String,
    val amount: Int,
    val remainAmount: Int = amount,
    val title: String = "阅读代券",
    val source: String = "",
    val expiresAt: String = "",
    val expiresAtMillis: Long? = null,
    val isExpired: Boolean = false,
    val isExpiringSoon: Boolean = false
)

data class SfCouponSummary(
    val items: List<SfCouponItem> = emptyList(),
    val totalCoupons: Int = 0,
    val detailsSupported: Boolean = true,
    val fallbackMessage: String? = null
)

data class SfSignCalendarState(
    val signedToday: Boolean = false,
    val continuousDays: Int = 0,
    val monthlySignedDays: List<Int> = emptyList(),
    val rewardHint: String = "",
    val supported: Boolean = true,
    val fallbackMessage: String? = null
)

enum class SfTaskStatus { IN_PROGRESS, CLAIMABLE, CLAIMED }

data class SfDailyTask(
    val id: String,
    val name: String,
    val description: String = "",
    val progress: Int = 0,
    val target: Int = 1,
    val rewardText: String = "",
    val status: SfTaskStatus = SfTaskStatus.IN_PROGRESS
)

data class SfTaskClaimResult(
    val success: Boolean,
    val message: String,
    val rewardText: String = ""
)

data class SfReadingFootprint(
    val novelId: String,
    val title: String,
    val author: String = "",
    val cover: String? = null,
    val chapterId: String? = null,
    val chapterTitle: String = "",
    val readAt: String = ""
)

data class SfAuthorDynamic(
    val id: String,
    val content: String,
    val createTime: String = "",
    val typeLabel: String = "",
    val likeCount: Int = 0,
    val replyCount: Int = 0,
    val targetTitle: String = "",
    val targetBookId: String? = null
)

data class SfFollowResult(
    val followed: Boolean,
    val message: String
)
