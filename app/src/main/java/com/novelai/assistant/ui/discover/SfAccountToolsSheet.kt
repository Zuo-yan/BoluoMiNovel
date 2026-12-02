package com.novelai.assistant.ui.discover

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.novelai.assistant.data.sf.SfCouponSummary
import com.novelai.assistant.data.sf.SfDailyTask
import com.novelai.assistant.data.sf.SfSignCalendarState

data class SfAccountToolsState(
    val accountId: String? = null,
    val loading: Boolean = false,
    val couponSummary: SfCouponSummary? = null,
    val signCalendar: SfSignCalendarState? = null,
    val dailyTasks: List<SfDailyTask> = emptyList()
)

@Composable
internal fun SfAccountDetails(state: SfAccountToolsState) {
    val coupons = state.couponSummary?.items.orEmpty()
    if (coupons.isNotEmpty()) {
        val expiring = coupons.filter { it.isExpiringSoon && it.remainAmount > 0 }
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            AccountDetailTitle("代券明细")
            if (expiring.isNotEmpty()) {
                AccountDetailText("${expiring.size} 张代券即将过期，共 ${expiring.sumOf { it.remainAmount }} 代券")
            }
            coupons.forEach { coupon ->
                AccountDetailText(buildString {
                    append("${coupon.title} · 剩余 ${coupon.remainAmount}")
                    if (coupon.expiresAt.isNotBlank()) append(" · ${coupon.expiresAt} 到期")
                    if (coupon.isExpired) append(" · 已过期")
                })
            }
        }
    }

    state.signCalendar?.let { calendar ->
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            AccountDetailTitle(if (calendar.signedToday) "今日已签到" else "今日未签到")
            if (calendar.continuousDays > 0) AccountDetailText("连续签到 ${calendar.continuousDays} 天")
            if (calendar.monthlySignedDays.isNotEmpty()) {
                AccountDetailText("本月已签到：${calendar.monthlySignedDays.joinToString("、")} 日")
            }
        }
    }

    if (state.dailyTasks.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AccountDetailTitle("每日任务")
            state.dailyTasks.forEach { task ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(task.name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                    if (task.description.isNotBlank()) AccountDetailText(task.description)
                    if (task.progress != null && task.target != null) {
                        AccountDetailText("进度 ${task.progress} / ${task.target}")
                    }
                    if (task.rewardText.isNotBlank()) AccountDetailText(task.rewardText)
                }
            }
        }
    }
}

@Composable
private fun AccountDetailTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface
    )
}

@Composable
private fun AccountDetailText(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
