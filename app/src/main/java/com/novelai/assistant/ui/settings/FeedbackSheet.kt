package com.novelai.assistant.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Feedback
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.novelai.assistant.data.cloud.FEEDBACK_MAX_CONTACT_LENGTH
import com.novelai.assistant.data.cloud.FEEDBACK_MAX_CONTENT_LENGTH
import com.novelai.assistant.data.cloud.FEEDBACK_MIN_CONTENT_LENGTH
import com.novelai.assistant.data.cloud.FeedbackCategory
import com.novelai.assistant.data.cloud.currentFeedbackDeviceInfo
import com.novelai.assistant.data.cloud.feedbackCodePointCount
import com.novelai.assistant.data.cloud.sanitizeFeedbackContent
import com.novelai.assistant.data.cloud.sanitizeFeedbackSingleLine
import com.novelai.assistant.ui.components.AdaptiveGlassDialog
import com.novelai.assistant.ui.components.GlassCapsuleButton
import com.novelai.assistant.ui.components.GlassFilterPill
import com.novelai.assistant.ui.components.LocalAdaptiveMetrics
import com.novelai.assistant.ui.theme.NovelColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FeedbackSheet(
    state: FeedbackUiState,
    onCategoryChange: (FeedbackCategory) -> Unit,
    onContentChange: (String) -> Unit,
    onContactChange: (String) -> Unit,
    onIncludeDeviceInfoChange: (Boolean) -> Unit,
    onSubmit: () -> Unit,
    onWriteAnother: () -> Unit,
    onDismiss: () -> Unit
) {
    val adaptive = LocalAdaptiveMetrics.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryText = MaterialTheme.colorScheme.onSurfaceVariant
    val deviceInfo = remember { currentFeedbackDeviceInfo() }

    val trimmedContentCount = feedbackCodePointCount(sanitizeFeedbackContent(state.content))
    val contactCount = feedbackCodePointCount(
        sanitizeFeedbackSingleLine(state.contact, maxCodePoints = Int.MAX_VALUE)
    )
    val isContentLengthValid = trimmedContentCount in FEEDBACK_MIN_CONTENT_LENGTH..FEEDBACK_MAX_CONTENT_LENGTH
    val isContactValid = contactCount <= FEEDBACK_MAX_CONTACT_LENGTH
    val canSubmit = !state.isSubmitting && isContentLengthValid && isContactValid

    AdaptiveGlassDialog(
        onDismissRequest = {
            if (!state.isSubmitting) {
                onDismiss()
            }
        },
        maxWidth = adaptive.maxDialogSheetWidth
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 580.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Feedback,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "反馈 Bug 和建议",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = primaryText
                    )
                    Text(
                        text = "可以提交 Bug、功能建议或联系开发者。",
                        style = MaterialTheme.typography.bodySmall,
                        color = secondaryText
                    )
                }
            }

            if (state.submittedId != null) {
                val successTint = NovelColors.Mint.copy(alpha = if (isDark) 0.16f else 0.12f)
                val successBorder = NovelColors.Mint.copy(alpha = if (isDark) 0.45f else 0.32f)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(successTint)
                        .border(0.8.dp, successBorder, RoundedCornerShape(18.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = NovelColors.Mint,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = "感谢反馈，已成功提交",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = primaryText
                        )
                    }
                    Text(
                        text = "反馈编号：${state.submittedId}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = primaryText
                    )
                    Text(
                        text = if (state.delivered == true) {
                            "投递状态：已直接推送通知给开发者"
                        } else {
                            "投递状态：反馈已保存（暂未触发邮件通知）"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = secondaryText
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    GlassCapsuleButton(
                        text = "再写一条",
                        onClick = onWriteAnother,
                        filled = false,
                        modifier = Modifier.weight(1f)
                    )
                    GlassCapsuleButton(
                        text = "完成",
                        onClick = onDismiss,
                        filled = true,
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "反馈分类",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = primaryText
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FeedbackCategory.entries.forEach { category ->
                            GlassFilterPill(
                                label = category.label,
                                selected = state.category == category,
                                onClick = {
                                    if (!state.isSubmitting) {
                                        onCategoryChange(category)
                                    }
                                }
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = state.content,
                        onValueChange = onContentChange,
                        enabled = !state.isSubmitting,
                        label = { Text("反馈内容（必填）") },
                        placeholder = {
                            Text(
                                when (state.category) {
                                    FeedbackCategory.BUG -> "请尽量描述遇到的问题现象、触发步骤或所在页面…"
                                    FeedbackCategory.SUGGESTION -> "欢迎描述希望新增的功能或优化体验的建议…"
                                    FeedbackCategory.CONTACT -> "请写下你想沟通交流的内容…"
                                }
                            )
                        },
                        minLines = 4,
                        maxLines = 8,
                        isError = trimmedContentCount > FEEDBACK_MAX_CONTENT_LENGTH,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val hintText = when {
                            trimmedContentCount == 0 -> "至少输入 $FEEDBACK_MIN_CONTENT_LENGTH 个字"
                            trimmedContentCount < FEEDBACK_MIN_CONTENT_LENGTH ->
                                "还需至少 ${FEEDBACK_MIN_CONTENT_LENGTH - trimmedContentCount} 个字"
                            trimmedContentCount > FEEDBACK_MAX_CONTENT_LENGTH ->
                                "已超出 $FEEDBACK_MAX_CONTENT_LENGTH 字限制"
                            else -> "格式符合要求"
                        }
                        val hintColor = when {
                            trimmedContentCount > FEEDBACK_MAX_CONTENT_LENGTH -> MaterialTheme.colorScheme.error
                            trimmedContentCount in 1 until FEEDBACK_MIN_CONTENT_LENGTH -> NovelColors.Amber
                            else -> secondaryText
                        }
                        Text(
                            text = hintText,
                            style = MaterialTheme.typography.labelSmall,
                            color = hintColor
                        )
                        Text(
                            text = "$trimmedContentCount / $FEEDBACK_MAX_CONTENT_LENGTH",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (trimmedContentCount > FEEDBACK_MAX_CONTENT_LENGTH) {
                                MaterialTheme.colorScheme.error
                            } else {
                                secondaryText
                            }
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedTextField(
                        value = state.contact,
                        onValueChange = onContactChange,
                        enabled = !state.isSubmitting,
                        singleLine = true,
                        label = { Text("联系方式（选填）") },
                        placeholder = { Text("如需回复，可填写邮箱、QQ 或其他联系方式") },
                        isError = !isContactValid,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Text(
                            text = "$contactCount / $FEEDBACK_MAX_CONTACT_LENGTH",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isContactValid) secondaryText else MaterialTheme.colorScheme.error
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(
                            if (isDark) Color.White.copy(alpha = 0.05f) else Color.Black.copy(alpha = 0.03f)
                        )
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "附带应用版本与设备型号（不含 API Key 与书架隐私）",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = primaryText
                        )
                        if (state.includeDeviceInfo) {
                            val summary = listOf(
                                deviceInfo.appVersion.takeIf { it.isNotEmpty() }?.let { "v$it" },
                                deviceInfo.androidVersion.takeIf { it.isNotEmpty() },
                                deviceInfo.deviceModel.takeIf { it.isNotEmpty() }
                            ).filterNotNull().joinToString(" · ")
                            if (summary.isNotEmpty()) {
                                Text(
                                    text = summary,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = secondaryText
                                )
                            }
                        }
                    }
                    Switch(
                        checked = state.includeDeviceInfo,
                        onCheckedChange = onIncludeDeviceInfoChange,
                        enabled = !state.isSubmitting
                    )
                }

                if (!state.errorMessage.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.error.copy(alpha = if (isDark) 0.18f else 0.10f))
                            .border(
                                0.7.dp,
                                MaterialTheme.colorScheme.error.copy(alpha = if (isDark) 0.42f else 0.28f),
                                RoundedCornerShape(14.dp)
                            )
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = state.errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }

                if (state.isSubmitting) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "正在提交反馈…",
                            style = MaterialTheme.typography.bodySmall,
                            color = secondaryText
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    GlassCapsuleButton(
                        text = "取消",
                        onClick = onDismiss,
                        filled = false,
                        enabled = !state.isSubmitting,
                        modifier = Modifier.weight(1f)
                    )
                    GlassCapsuleButton(
                        text = if (state.isSubmitting) "提交中…" else "提交反馈",
                        onClick = onSubmit,
                        filled = true,
                        enabled = canSubmit,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}
