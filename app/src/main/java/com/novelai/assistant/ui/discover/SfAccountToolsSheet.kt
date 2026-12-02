package com.novelai.assistant.ui.discover

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ConfirmationNumber
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.ShoppingBag
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.novelai.assistant.data.sf.SfCouponItem
import com.novelai.assistant.data.sf.SfCouponSummary
import com.novelai.assistant.data.sf.SfDailyTask
import com.novelai.assistant.data.sf.SfPurchasedBook
import com.novelai.assistant.data.sf.SfReadingFootprint
import com.novelai.assistant.data.sf.SfSafetyState
import com.novelai.assistant.data.sf.SfSignCalendarState
import com.novelai.assistant.data.sf.SfTaskStatus
import com.novelai.assistant.data.sf.SfWealth
import com.novelai.assistant.ui.components.AdaptiveGlassSheet
import com.novelai.assistant.ui.components.AsyncCover
import com.novelai.assistant.ui.components.GlassCapsuleButton
import com.novelai.assistant.ui.components.GlassCircleButton
import com.novelai.assistant.ui.components.GlassFilterPill
import com.novelai.assistant.ui.components.LocalAdaptiveMetrics
import com.novelai.assistant.ui.theme.NovelColors
import java.time.YearMonth

enum class SfAccountToolTab(val label: String) {
    PURCHASED("已购书籍"),
    COUPONS("代券明细"),
    SIGN_TASKS("签到任务"),
    HISTORY("阅读足迹")
}

data class SfAccountToolsState(
    val activeTab: SfAccountToolTab = SfAccountToolTab.PURCHASED,
    val purchasedLoading: Boolean = false,
    val purchasedLoadingMore: Boolean = false,
    val purchasedHasMore: Boolean = false,
    val purchasedPage: Int = 0,
    val purchasedBooks: List<SfPurchasedBook> = emptyList(),
    val purchasedError: String? = null,
    val enqueuingBookId: String? = null,
    val couponsLoading: Boolean = false,
    val couponSummary: SfCouponSummary? = null,
    val couponsError: String? = null,
    val signTasksLoading: Boolean = false,
    val signCalendar: SfSignCalendarState? = null,
    val dailyTasks: List<SfDailyTask> = emptyList(),
    val signTasksError: String? = null,
    val signingNow: Boolean = false,
    val claimingTaskId: String? = null,
    val historyLoading: Boolean = false,
    val historyLoadingMore: Boolean = false,
    val historyHasMore: Boolean = false,
    val historyPage: Int = 0,
    val readingHistory: List<SfReadingFootprint> = emptyList(),
    val historyError: String? = null,
    val feedbackMessage: String? = null
)

@Composable
internal fun SfAccountToolsSheet(
    state: SfAccountToolsState,
    wealth: SfWealth?,
    safety: SfSafetyState,
    onDismiss: () -> Unit,
    onSelectTab: (SfAccountToolTab) -> Unit,
    onRefreshTab: (SfAccountToolTab) -> Unit,
    onOpenBook: (String) -> Unit,
    onEnqueuePurchased: (SfPurchasedBook) -> Unit,
    onLoadMorePurchased: () -> Unit,
    onSignToday: () -> Unit,
    onClaimTask: (SfDailyTask) -> Unit,
    onLoadMoreHistory: () -> Unit,
    onClearFeedback: () -> Unit
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryText = MaterialTheme.colorScheme.onSurfaceVariant
    val accentText = MaterialTheme.colorScheme.primary

    AdaptiveGlassSheet(
        onDismissRequest = onDismiss,
        maxWidth = LocalAdaptiveMetrics.current.maxDialogSheetWidth
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 620.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "菠萝包账号实用工具",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = primaryText
                    )
                    Text(
                        text = "只读同步与手动触发写操作，绝不涉及购章扣费",
                        style = MaterialTheme.typography.bodySmall,
                        color = secondaryText
                    )
                }
                GlassCircleButton(
                    icon = Icons.Rounded.Refresh,
                    contentDescription = "刷新当前页",
                    onClick = { onRefreshTab(state.activeTab) },
                    size = 36.dp
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SfAccountToolTab.entries.forEach { tab ->
                    val icon = when (tab) {
                        SfAccountToolTab.PURCHASED -> Icons.Rounded.ShoppingBag
                        SfAccountToolTab.COUPONS -> Icons.Rounded.ConfirmationNumber
                        SfAccountToolTab.SIGN_TASKS -> Icons.Rounded.TaskAlt
                        SfAccountToolTab.HISTORY -> Icons.Rounded.History
                    }
                    GlassFilterPill(
                        label = tab.label,
                        selected = state.activeTab == tab,
                        leadingIcon = icon,
                        onClick = { onSelectTab(tab) }
                    )
                }
            }

            state.feedbackMessage?.let { msg ->
                Surface(
                    color = accentText.copy(alpha = if (isDark) 0.22f else 0.12f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = primaryText,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onClearFeedback,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                        ) {
                            Text("知道了", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            when (state.activeTab) {
                SfAccountToolTab.PURCHASED -> PurchasedBooksContent(
                    state = state,
                    primaryText = primaryText,
                    secondaryText = secondaryText,
                    accentText = accentText,
                    isDark = isDark,
                    onOpenBook = onOpenBook,
                    onEnqueue = onEnqueuePurchased,
                    onLoadMore = onLoadMorePurchased
                )
                SfAccountToolTab.COUPONS -> CouponsContent(
                    state = state,
                    wealth = wealth,
                    primaryText = primaryText,
                    secondaryText = secondaryText,
                    accentText = accentText,
                    isDark = isDark
                )
                SfAccountToolTab.SIGN_TASKS -> SignAndTasksContent(
                    state = state,
                    safety = safety,
                    primaryText = primaryText,
                    secondaryText = secondaryText,
                    accentText = accentText,
                    isDark = isDark,
                    onSignToday = onSignToday,
                    onClaimTask = onClaimTask
                )
                SfAccountToolTab.HISTORY -> ReadingHistoryContent(
                    state = state,
                    primaryText = primaryText,
                    secondaryText = secondaryText,
                    accentText = accentText,
                    isDark = isDark,
                    onOpenBook = onOpenBook,
                    onLoadMore = onLoadMoreHistory
                )
            }
        }
    }
}

@Composable
private fun PurchasedBooksContent(
    state: SfAccountToolsState,
    primaryText: Color,
    secondaryText: Color,
    accentText: Color,
    isDark: Boolean,
    onOpenBook: (String) -> Unit,
    onEnqueue: (SfPurchasedBook) -> Unit,
    onLoadMore: () -> Unit
) {
    if (state.purchasedLoading && state.purchasedBooks.isEmpty()) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    state.purchasedError?.let { err ->
        DegradedNoticeBox(err, isError = state.purchasedBooks.isNotEmpty(), isDark = isDark)
    }
    if (state.purchasedBooks.isEmpty() && !state.purchasedLoading) {
        if (state.purchasedError == null) {
            EmptyTabNotice("暂无已购书籍记录", "在官方 App 订阅的作品会显示在这里", secondaryText)
        }
        return
    }
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 440.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(state.purchasedBooks, key = { it.id }) { book ->
            val cardBg = if (isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.035f)
            Surface(
                color = cardBg,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onOpenBook("sf:${book.id}") }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AsyncCover(
                        title = book.title,
                        uri = book.cover,
                        modifier = Modifier
                            .width(48.dp)
                            .height(66.dp),
                        shape = RoundedCornerShape(8.dp),
                        maxDimension = 192
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = book.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = primaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (book.author.isNotBlank()) {
                            Text(
                                text = book.author,
                                style = MaterialTheme.typography.bodySmall,
                                color = secondaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        val meta = buildList {
                            book.purchasedChapterCount?.let { add("已购 $it 章") }
                            if (book.lastPurchasedAt.isNotBlank()) add(book.lastPurchasedAt)
                        }.joinToString(" · ")
                        if (meta.isNotBlank()) {
                            Text(
                                text = meta,
                                style = MaterialTheme.typography.labelSmall,
                                color = accentText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    val enqueuing = state.enqueuingBookId == book.id
                    if (enqueuing) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    } else {
                        GlassCapsuleButton(
                            text = "加入队列",
                            icon = Icons.Rounded.Download,
                            filled = false,
                            enabled = state.enqueuingBookId == null,
                            onClick = { onEnqueue(book) }
                        )
                    }
                }
            }
        }
        if (state.purchasedHasMore) {
            item {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    TextButton(onClick = onLoadMore, enabled = !state.purchasedLoadingMore) {
                        Text(if (state.purchasedLoadingMore) "加载中..." else "加载更多已购书籍")
                    }
                }
            }
        }
    }
}

@Composable
private fun CouponsContent(
    state: SfAccountToolsState,
    wealth: SfWealth?,
    primaryText: Color,
    secondaryText: Color,
    accentText: Color,
    isDark: Boolean
) {
    if (state.couponsLoading && state.couponSummary == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    state.couponsError?.let { err ->
        DegradedNoticeBox(err, isError = true, isDark = isDark)
    }
    val summary = state.couponSummary
    val totalCoupons = summary?.totalCoupons ?: wealth?.coupons ?: 0
    val expiringSoonList = summary?.items?.filter { it.isExpiringSoon }.orEmpty()
    val soonTotal = expiringSoonList.sumOf { it.remainAmount }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 440.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Surface(
                color = if (isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.04f),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("可用代券总额", style = MaterialTheme.typography.titleSmall, color = primaryText)
                        Text(
                            text = "$totalCoupons 代券",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = accentText
                        )
                    }
                    if (soonTotal > 0) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Warning,
                                contentDescription = null,
                                tint = NovelColors.Amber,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "到期提醒：共 $soonTotal 代券（${expiringSoonList.size} 张）将于 3 天内过期",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isDark) NovelColors.Amber else Color(0xFF9C5B00),
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                    summary?.fallbackMessage?.let { fallback ->
                        Text(
                            text = fallback,
                            style = MaterialTheme.typography.bodySmall,
                            color = secondaryText
                        )
                    }
                }
            }
        }

        if (summary != null && summary.detailsSupported) {
            if (summary.items.isEmpty()) {
                item {
                    EmptyTabNotice("暂无代券逐张记录", "签到或完成任务领取的代券会展示在此", secondaryText)
                }
            } else {
                items(summary.items, key = { it.id }) { item ->
                    CouponCard(item = item, primaryText = primaryText, secondaryText = secondaryText, isDark = isDark)
                }
            }
        }
    }
}

@Composable
private fun CouponCard(
    item: SfCouponItem,
    primaryText: Color,
    secondaryText: Color,
    isDark: Boolean
) {
    val bg = when {
        item.isExpiringSoon -> NovelColors.Amber.copy(alpha = if (isDark) 0.16f else 0.12f)
        isDark -> Color.White.copy(alpha = 0.06f)
        else -> Color.Black.copy(alpha = 0.035f)
    }
    Surface(
        color = bg,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = primaryText
                    )
                    when {
                        item.isExpired -> StatusPill("已过期", MaterialTheme.colorScheme.error, isDark)
                        item.isExpiringSoon -> StatusPill("即将过期", Color(0xFFD97706), isDark)
                    }
                }
                if (item.source.isNotBlank()) {
                    Text(item.source, style = MaterialTheme.typography.bodySmall, color = secondaryText)
                }
                Text(
                    text = if (item.expiresAt.isNotBlank()) "有效期至 ${item.expiresAt}" else "有效期见官方说明",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (item.isExpiringSoon) Color(0xFFB45309) else secondaryText
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "${item.remainAmount}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (item.isExpired) secondaryText else MaterialTheme.colorScheme.primary
                )
                if (item.amount > item.remainAmount) {
                    Text(
                        text = "原面额 ${item.amount}",
                        style = MaterialTheme.typography.labelSmall,
                        color = secondaryText
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SignAndTasksContent(
    state: SfAccountToolsState,
    safety: SfSafetyState,
    primaryText: Color,
    secondaryText: Color,
    accentText: Color,
    isDark: Boolean,
    onSignToday: () -> Unit,
    onClaimTask: (SfDailyTask) -> Unit
) {
    if (state.signTasksLoading && state.signCalendar == null && state.dailyTasks.isEmpty()) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    state.signTasksError?.let { err ->
        DegradedNoticeBox(err, isError = false, isDark = isDark)
    }

    val calendar = state.signCalendar
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 440.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Surface(
                color = if (isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.04f),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.CalendarMonth, null, tint = accentText)
                            Column {
                                Text(
                                    text = when {
                                        calendar?.signedToday == true -> "今日已签到"
                                        calendar?.supported == false -> "每日签到"
                                        else -> "今日尚未签到"
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = primaryText
                                )
                                val sub = buildList {
                                    if ((calendar?.continuousDays ?: 0) > 0) add("已连续签到 ${calendar!!.continuousDays} 天")
                                    if (!calendar?.rewardHint.isNullOrBlank()) add(calendar!!.rewardHint)
                                    if (!calendar?.fallbackMessage.isNullOrBlank()) add(calendar!!.fallbackMessage!!)
                                }.joinToString(" · ")
                                if (sub.isNotBlank()) {
                                    Text(sub, style = MaterialTheme.typography.bodySmall, color = secondaryText)
                                }
                            }
                        }
                        GlassCapsuleButton(
                            text = when {
                                state.signingNow -> "签到中..."
                                calendar?.signedToday == true -> "已签到"
                                else -> "今日签到"
                            },
                            filled = calendar?.signedToday != true,
                            enabled = !state.signingNow && calendar?.signedToday != true && !safety.blocked,
                            onClick = onSignToday
                        )
                    }

                    val signedDays = calendar?.monthlySignedDays.orEmpty().toSet()
                    if (signedDays.isNotEmpty()) {
                        val daysInMonth = YearMonth.now().lengthOfMonth()
                        Text(
                            text = "本月签到日历（已签 ${signedDays.size} 天）",
                            style = MaterialTheme.typography.labelMedium,
                            color = secondaryText
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            for (day in 1..daysInMonth) {
                                val signed = day in signedDays
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .background(
                                            when {
                                                signed -> accentText.copy(alpha = if (isDark) 0.35f else 0.18f)
                                                isDark -> Color.White.copy(alpha = 0.05f)
                                                else -> Color.Black.copy(alpha = 0.04f)
                                            }
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "$day",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = if (signed) FontWeight.Bold else FontWeight.Normal,
                                        color = if (signed) accentText else secondaryText
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "每日任务",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = primaryText
                )
                Text(
                    text = "需手动点击领取，不做自动刷领",
                    style = MaterialTheme.typography.labelSmall,
                    color = secondaryText
                )
            }
        }

        if (state.dailyTasks.isEmpty() && !state.signTasksLoading) {
            item {
                EmptyTabNotice("暂无可展示的每日任务", "接口未返回任务项或暂不支持任务同步", secondaryText)
            }
        } else {
            items(state.dailyTasks, key = { it.id }) { task ->
                DailyTaskRow(
                    task = task,
                    claiming = state.claimingTaskId == task.id,
                    disabled = safety.blocked || state.claimingTaskId != null,
                    primaryText = primaryText,
                    secondaryText = secondaryText,
                    accentText = accentText,
                    isDark = isDark,
                    onClaim = { onClaimTask(task) }
                )
            }
        }
    }
}

@Composable
private fun DailyTaskRow(
    task: SfDailyTask,
    claiming: Boolean,
    disabled: Boolean,
    primaryText: Color,
    secondaryText: Color,
    accentText: Color,
    isDark: Boolean,
    onClaim: () -> Unit
) {
    Surface(
        color = if (isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.035f),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = task.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = primaryText
                    )
                    if (task.description.isNotBlank()) {
                        Text(task.description, style = MaterialTheme.typography.bodySmall, color = secondaryText)
                    }
                    val meta = listOfNotNull(
                        "进度 ${task.progress.coerceAtMost(task.target)}/${task.target}",
                        task.rewardText.takeIf { it.isNotBlank() }
                    ).joinToString(" · ")
                    Text(meta, style = MaterialTheme.typography.labelSmall, color = accentText)
                }
                Spacer(Modifier.width(8.dp))
                when (task.status) {
                    SfTaskStatus.CLAIMED -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Rounded.CheckCircle, null, tint = NovelColors.Mint, modifier = Modifier.size(16.dp))
                            Text("已领取", style = MaterialTheme.typography.labelMedium, color = secondaryText)
                        }
                    }
                    SfTaskStatus.CLAIMABLE -> {
                        GlassCapsuleButton(
                            text = if (claiming) "领取中..." else "领取奖励",
                            filled = true,
                            enabled = !disabled,
                            onClick = onClaim
                        )
                    }
                    SfTaskStatus.IN_PROGRESS -> {
                        StatusPill("进行中", secondaryText, isDark)
                    }
                }
            }
            LinearProgressIndicator(
                progress = { (task.progress.toFloat() / task.target.coerceAtLeast(1)).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(3.dp))
            )
        }
    }
}

@Composable
private fun ReadingHistoryContent(
    state: SfAccountToolsState,
    primaryText: Color,
    secondaryText: Color,
    accentText: Color,
    isDark: Boolean,
    onOpenBook: (String) -> Unit,
    onLoadMore: () -> Unit
) {
    if (state.historyLoading && state.readingHistory.isEmpty()) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    state.historyError?.let { err ->
        DegradedNoticeBox(err, isError = state.readingHistory.isNotEmpty(), isDark = isDark)
    }
    if (state.readingHistory.isEmpty() && !state.historyLoading) {
        if (state.historyError == null) {
            EmptyTabNotice("暂无云端阅读足迹", "在官方账号下阅读的作品记录会同步到这里", secondaryText)
        }
        return
    }
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 440.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(state.readingHistory, key = { it.novelId }) { item ->
            Surface(
                color = if (isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.035f),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onOpenBook("sf:${item.novelId}") }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AsyncCover(
                        title = item.title,
                        uri = item.cover,
                        modifier = Modifier
                            .width(46.dp)
                            .height(64.dp),
                        shape = RoundedCornerShape(8.dp),
                        maxDimension = 192
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = item.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = primaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (item.chapterTitle.isNotBlank()) {
                            Text(
                                text = "上次读到：${item.chapterTitle}",
                                style = MaterialTheme.typography.bodySmall,
                                color = accentText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        val sub = listOfNotNull(
                            item.author.takeIf { it.isNotBlank() },
                            item.readAt.takeIf { it.isNotBlank() }
                        ).joinToString(" · ")
                        if (sub.isNotBlank()) {
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.labelSmall,
                                color = secondaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
        if (state.historyHasMore) {
            item {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    TextButton(onClick = onLoadMore, enabled = !state.historyLoadingMore) {
                        Text(if (state.historyLoadingMore) "加载中..." else "加载更多足迹")
                    }
                }
            }
        }
    }
}

@Composable
private fun DegradedNoticeBox(text: String, isError: Boolean, isDark: Boolean) {
    Surface(
        color = if (isError) {
            MaterialTheme.colorScheme.errorContainer.copy(alpha = if (isDark) 0.55f else 0.78f)
        } else {
            if (isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.04f)
        },
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(12.dp)
        )
    }
}

@Composable
private fun EmptyTabNotice(title: String, subtitle: String, secondaryText: Color) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(Icons.Rounded.MenuBook, null, tint = secondaryText.copy(alpha = 0.7f), modifier = Modifier.size(34.dp))
        Text(title, style = MaterialTheme.typography.titleSmall, color = secondaryText)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = secondaryText.copy(alpha = 0.8f))
    }
}

@Composable
private fun StatusPill(text: String, color: Color, isDark: Boolean) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = if (isDark) 0.22f else 0.14f))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(text = text, style = MaterialTheme.typography.labelSmall, color = color)
    }
}
