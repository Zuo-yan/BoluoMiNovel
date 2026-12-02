package com.novelai.assistant.ui.reader

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.novelai.assistant.data.sf.SfParagraphComment
import com.novelai.assistant.data.sf.SfSafetyState
import com.novelai.assistant.ui.components.AdaptiveGlassSheet
import com.novelai.assistant.ui.components.GlassCapsuleButton
import com.novelai.assistant.ui.components.GlassSceneType
import com.novelai.assistant.ui.components.GlassWidgetSize
import com.novelai.assistant.ui.components.LiquidGlassBox
import com.novelai.assistant.ui.components.LocalAdaptiveMetrics
import com.novelai.assistant.ui.components.LocalGlassHazeState
import com.novelai.assistant.ui.components.SfAvatar
import com.novelai.assistant.ui.theme.NovelColors
import com.novelai.assistant.ui.theme.ReaderPalette

/**
 * 平板双栏 Supporting Pane 模式的右侧液态玻璃间贴面板（与左侧正文并排对照阅读）。
 */
@Composable
internal fun ParagraphCommentsSupportingPane(
    comments: List<SfParagraphComment>,
    loading: Boolean,
    loadingMore: Boolean,
    error: String?,
    sort: String,
    paragraph: String,
    chapterTitle: String,
    expandedReplies: Set<String>,
    replyThreads: Map<String, ReplyThread>,
    isEffectiveDark: Boolean,
    palette: ReaderPalette,
    statusBarPad: Dp,
    navBarPad: Dp,
    onRetryReplies: (String) -> Unit,
    onSort: (String) -> Unit,
    onLoadMore: () -> Unit,
    onToggleReplies: (String) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    row: Int? = null,
    isLoggedIn: Boolean = false,
    safety: SfSafetyState = SfSafetyState(),
    commentDraft: String = "",
    postingComment: Boolean = false,
    replyDrafts: Map<String, String> = emptyMap(),
    postingReplyIds: Set<String> = emptySet(),
    likingCommentIds: Set<String> = emptySet(),
    likedCommentIds: Set<String> = emptySet(),
    cooldownSeconds: Int = 0,
    interactionError: String? = null,
    interactionNotice: String? = null,
    interactionRequiresLogin: Boolean = false,
    aiSuggestions: List<String> = emptyList(),
    aiGenerating: Boolean = false,
    aiError: String? = null,
    aiTargetCommentId: String? = null,
    onCommentDraftChange: (String) -> Unit = {},
    onSubmitComment: () -> Unit = {},
    onReplyDraftChange: (String, String) -> Unit = { _, _ -> },
    onSubmitReply: (String) -> Unit = {},
    onLikeComment: (String) -> Unit = {},
    onRequestAiSuggestions: (String?) -> Unit = {},
    onApplyAiSuggestion: (String, String?) -> Unit = { _, _ -> },
    onClearAiSuggestions: () -> Unit = {},
    onRequestLogin: () -> Unit = {},
    onOpenOfficialVerification: () -> Unit = {},
    onDismissInteractionMessage: () -> Unit = {}
) {
    val hazeState = LocalGlassHazeState.current
    val paneTint = if (isEffectiveDark) {
        Color(0xFF151620).copy(alpha = 0.86f)
    } else {
        Color(palette.chrome).copy(alpha = 0.88f)
    }

    LiquidGlassBox(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = statusBarPad + 12.dp, bottom = navBarPad + 12.dp, end = 12.dp),
        state = hazeState,
        tint = paneTint,
        cornerRadius = 28.dp,
        widgetSize = GlassWidgetSize.BIG,
        sceneType = GlassSceneType.GENERAL,
        interactive = false,
        skipRenderLayer = true,
        shadowElevation = 14.dp
    ) {
        ParagraphCommentsContent(
            comments = comments,
            loading = loading,
            loadingMore = loadingMore,
            error = error,
            sort = sort,
            paragraph = paragraph,
            chapterTitle = chapterTitle,
            expandedReplies = expandedReplies,
            replyThreads = replyThreads,
            isEffectiveDark = isEffectiveDark,
            onRetryReplies = onRetryReplies,
            onSort = onSort,
            onLoadMore = onLoadMore,
            onToggleReplies = onToggleReplies,
            onRetry = onRetry,
            onDismiss = onDismiss,
            row = row,
            isLoggedIn = isLoggedIn,
            safety = safety,
            commentDraft = commentDraft,
            postingComment = postingComment,
            replyDrafts = replyDrafts,
            postingReplyIds = postingReplyIds,
            likingCommentIds = likingCommentIds,
            likedCommentIds = likedCommentIds,
            cooldownSeconds = cooldownSeconds,
            interactionError = interactionError,
            interactionNotice = interactionNotice,
            interactionRequiresLogin = interactionRequiresLogin,
            aiSuggestions = aiSuggestions,
            aiGenerating = aiGenerating,
            aiError = aiError,
            aiTargetCommentId = aiTargetCommentId,
            onCommentDraftChange = onCommentDraftChange,
            onSubmitComment = onSubmitComment,
            onReplyDraftChange = onReplyDraftChange,
            onSubmitReply = onSubmitReply,
            onLikeComment = onLikeComment,
            onRequestAiSuggestions = onRequestAiSuggestions,
            onApplyAiSuggestion = onApplyAiSuggestion,
            onClearAiSuggestions = onClearAiSuggestions,
            onRequestLogin = onRequestLogin,
            onOpenOfficialVerification = onOpenOfficialVerification,
            onDismissInteractionMessage = onDismissInteractionMessage,
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 14.dp, bottom = 6.dp)
                .imePadding()
        )
    }
}

/**
 * 紧凑/窄屏模式下的自适应玻璃间贴弹窗/底板。
 */
@Composable
internal fun ParagraphCommentsSheet(
    comments: List<SfParagraphComment>,
    loading: Boolean,
    loadingMore: Boolean,
    error: String?,
    sort: String,
    paragraph: String,
    chapterTitle: String,
    expandedReplies: Set<String>,
    replyThreads: Map<String, ReplyThread>,
    isEffectiveDark: Boolean,
    onRetryReplies: (String) -> Unit,
    onSort: (String) -> Unit,
    onLoadMore: () -> Unit,
    onToggleReplies: (String) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    row: Int? = null,
    isLoggedIn: Boolean = false,
    safety: SfSafetyState = SfSafetyState(),
    commentDraft: String = "",
    postingComment: Boolean = false,
    replyDrafts: Map<String, String> = emptyMap(),
    postingReplyIds: Set<String> = emptySet(),
    likingCommentIds: Set<String> = emptySet(),
    likedCommentIds: Set<String> = emptySet(),
    cooldownSeconds: Int = 0,
    interactionError: String? = null,
    interactionNotice: String? = null,
    interactionRequiresLogin: Boolean = false,
    aiSuggestions: List<String> = emptyList(),
    aiGenerating: Boolean = false,
    aiError: String? = null,
    aiTargetCommentId: String? = null,
    onCommentDraftChange: (String) -> Unit = {},
    onSubmitComment: () -> Unit = {},
    onReplyDraftChange: (String, String) -> Unit = { _, _ -> },
    onSubmitReply: (String) -> Unit = {},
    onLikeComment: (String) -> Unit = {},
    onRequestAiSuggestions: (String?) -> Unit = {},
    onApplyAiSuggestion: (String, String?) -> Unit = { _, _ -> },
    onClearAiSuggestions: () -> Unit = {},
    onRequestLogin: () -> Unit = {},
    onOpenOfficialVerification: () -> Unit = {},
    onDismissInteractionMessage: () -> Unit = {}
) {
    val adaptive = LocalAdaptiveMetrics.current
    AdaptiveGlassSheet(
        onDismissRequest = onDismiss,
        maxWidth = adaptive.maxDialogSheetWidth,
        contentPadding = PaddingValues(top = 10.dp, bottom = 8.dp)
    ) {
        ParagraphCommentsContent(
            comments = comments,
            loading = loading,
            loadingMore = loadingMore,
            error = error,
            sort = sort,
            paragraph = paragraph,
            chapterTitle = chapterTitle,
            expandedReplies = expandedReplies,
            replyThreads = replyThreads,
            isEffectiveDark = isEffectiveDark,
            onRetryReplies = onRetryReplies,
            onSort = onSort,
            onLoadMore = onLoadMore,
            onToggleReplies = onToggleReplies,
            onRetry = onRetry,
            onDismiss = onDismiss,
            row = row,
            isLoggedIn = isLoggedIn,
            safety = safety,
            commentDraft = commentDraft,
            postingComment = postingComment,
            replyDrafts = replyDrafts,
            postingReplyIds = postingReplyIds,
            likingCommentIds = likingCommentIds,
            likedCommentIds = likedCommentIds,
            cooldownSeconds = cooldownSeconds,
            interactionError = interactionError,
            interactionNotice = interactionNotice,
            interactionRequiresLogin = interactionRequiresLogin,
            aiSuggestions = aiSuggestions,
            aiGenerating = aiGenerating,
            aiError = aiError,
            aiTargetCommentId = aiTargetCommentId,
            onCommentDraftChange = onCommentDraftChange,
            onSubmitComment = onSubmitComment,
            onReplyDraftChange = onReplyDraftChange,
            onSubmitReply = onSubmitReply,
            onLikeComment = onLikeComment,
            onRequestAiSuggestions = onRequestAiSuggestions,
            onApplyAiSuggestion = onApplyAiSuggestion,
            onClearAiSuggestions = onClearAiSuggestions,
            onRequestLogin = onRequestLogin,
            onOpenOfficialVerification = onOpenOfficialVerification,
            onDismissInteractionMessage = onDismissInteractionMessage,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 380.dp, max = 660.dp)
                .imePadding()
        )
    }
}

@Composable
private fun ParagraphCommentsContent(
    comments: List<SfParagraphComment>,
    loading: Boolean,
    loadingMore: Boolean,
    error: String?,
    sort: String,
    paragraph: String,
    chapterTitle: String,
    expandedReplies: Set<String>,
    replyThreads: Map<String, ReplyThread>,
    isEffectiveDark: Boolean,
    onRetryReplies: (String) -> Unit,
    onSort: (String) -> Unit,
    onLoadMore: () -> Unit,
    onToggleReplies: (String) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    row: Int?,
    isLoggedIn: Boolean,
    safety: SfSafetyState,
    commentDraft: String,
    postingComment: Boolean,
    replyDrafts: Map<String, String>,
    postingReplyIds: Set<String>,
    likingCommentIds: Set<String>,
    likedCommentIds: Set<String>,
    cooldownSeconds: Int,
    interactionError: String?,
    interactionNotice: String?,
    interactionRequiresLogin: Boolean,
    aiSuggestions: List<String>,
    aiGenerating: Boolean,
    aiError: String?,
    aiTargetCommentId: String?,
    onCommentDraftChange: (String) -> Unit,
    onSubmitComment: () -> Unit,
    onReplyDraftChange: (String, String) -> Unit,
    onSubmitReply: (String) -> Unit,
    onLikeComment: (String) -> Unit,
    onRequestAiSuggestions: (String?) -> Unit,
    onApplyAiSuggestion: (String, String?) -> Unit,
    onClearAiSuggestions: () -> Unit,
    onRequestLogin: () -> Unit,
    onOpenOfficialVerification: () -> Unit,
    onDismissInteractionMessage: () -> Unit,
    modifier: Modifier = Modifier
) {
    val primaryText = if (isEffectiveDark) NovelColors.GlassOnDarkText else MaterialTheme.colorScheme.onSurface
    val secondaryText = if (isEffectiveDark) Color(0xFFA8A8B6) else MaterialTheme.colorScheme.onSurfaceVariant
    val mutedText = if (isEffectiveDark) Color(0xFF8C8C9B) else MaterialTheme.colorScheme.outline
    val accent = MaterialTheme.colorScheme.primary
    val cardBg = if (isEffectiveDark) Color.White.copy(alpha = 0.07f) else Color.Black.copy(alpha = 0.045f)
    val cardBorder = if (isEffectiveDark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.06f)
    val dividerColor = if (isEffectiveDark) Color.White.copy(alpha = 0.10f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val safetyBlocked = safety.blocked
    val canWriteNow = isLoggedIn && !safetyBlocked

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = primaryText,
        unfocusedTextColor = primaryText,
        disabledTextColor = secondaryText,
        focusedBorderColor = accent,
        unfocusedBorderColor = cardBorder,
        disabledBorderColor = cardBorder.copy(alpha = 0.5f),
        focusedPlaceholderColor = mutedText,
        unfocusedPlaceholderColor = mutedText,
        disabledPlaceholderColor = mutedText
    )

    Column(modifier = modifier) {
        Column(
            Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            "本章间贴",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = primaryText
                        )
                        if (row != null && row >= 0) {
                            Surface(
                                color = accent.copy(alpha = if (isEffectiveDark) 0.22f else 0.12f),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text(
                                    text = "第 ${row + 1} 段",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = accent,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                    if (chapterTitle.isNotBlank()) {
                        Text(
                            chapterTitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = secondaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                IconButton(onDismiss) {
                    Icon(Icons.Rounded.Close, "关闭", tint = secondaryText)
                }
            }
            // 引文与排序并排：引文占剩余宽度，排序贴右下，避免整行留白
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                if (paragraph.isNotBlank()) {
                    Surface(
                        color = cardBg,
                        border = BorderStroke(0.6.dp, cardBorder),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Row(
                            Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                Modifier
                                    .width(3.dp)
                                    .height(14.dp)
                                    .background(
                                        accent.copy(alpha = 0.72f),
                                        RoundedCornerShape(2.dp)
                                    )
                            )
                            Text(
                                paragraph,
                                maxLines = 2,
                                style = MaterialTheme.typography.bodySmall,
                                color = secondaryText,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                } else Spacer(Modifier.weight(1f))
                Surface(
                    color = cardBg,
                    border = BorderStroke(0.6.dp, cardBorder),
                    shape = RoundedCornerShape(50)
                ) {
                    Row(Modifier.padding(3.dp)) {
                        listOf("hot" to "最热", "new" to "最新").forEach { (value, label) ->
                            val selected = sort == value
                            Surface(
                                color = if (selected) accent.copy(alpha = if (isEffectiveDark) 0.28f else 0.16f)
                                else Color.Transparent,
                                shape = RoundedCornerShape(50),
                                modifier = Modifier.clickable {
                                    if (!selected) onSort(value)
                                }
                            ) {
                                Text(
                                    label,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (selected) accent else secondaryText
                                )
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider(Modifier.padding(top = 6.dp), color = dividerColor)

        Box(Modifier.weight(1f, fill = true).fillMaxWidth()) {
            when {
                loading -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(12.dp))
                }
                error != null -> {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(error, color = MaterialTheme.colorScheme.error)
                        TextButton(onRetry) {
                            Text("重试", color = accent)
                        }
                    }
                }
                comments.isEmpty() -> {
                    Box(Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
                        Text(
                            "本段暂无间贴，快来发第一条吐槽吧",
                            color = secondaryText,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        itemsIndexed(comments, key = { _, comment -> comment.id }) { index, comment ->
                            val isLiked = comment.id in likedCommentIds
                            val isLiking = comment.id in likingCommentIds
                            val isExpanded = comment.id in expandedReplies
                            val replyDraft = replyDrafts[comment.id].orEmpty()
                            val isSendingReply = comment.id in postingReplyIds

                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                SfAvatar(comment.avatar, comment.displayName, Modifier.size(36.dp))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            comment.displayName,
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Medium,
                                            color = primaryText
                                        )
                                        if (comment.roleName.isNotBlank()) {
                                            Text(
                                                comment.roleName,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = accent
                                            )
                                        }
                                    }
                                    Text(
                                        comment.content,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = primaryText
                                    )
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            comment.createTime,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = mutedText
                                        )
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            val likeColor = if (isLiked) accent else secondaryText
                                            val likeEnabled = !isLiking && (!isLoggedIn || (!safetyBlocked && !isLiked && cooldownSeconds == 0))
                                            Row(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(50))
                                                    .background(
                                                        if (isLiked) accent.copy(alpha = if (isEffectiveDark) 0.22f else 0.12f)
                                                        else Color.Transparent
                                                    )
                                                    .clickable(enabled = likeEnabled) {
                                                        if (!isLoggedIn) onRequestLogin()
                                                        else onLikeComment(comment.id)
                                                    }
                                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                if (isLiking) {
                                                    CircularProgressIndicator(
                                                        modifier = Modifier.size(13.dp),
                                                        strokeWidth = 1.6.dp,
                                                        color = accent
                                                    )
                                                } else {
                                                    Icon(
                                                        imageVector = if (isLiked) Icons.Rounded.ThumbUp else Icons.Outlined.ThumbUp,
                                                        contentDescription = "点赞间贴",
                                                        tint = likeColor,
                                                        modifier = Modifier.size(14.dp)
                                                    )
                                                }
                                                Text(
                                                    text = if (comment.favCount > 0) "${comment.favCount}" else "赞",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = if (isLiked) FontWeight.SemiBold else FontWeight.Normal,
                                                    color = likeColor
                                                )
                                            }
                                            TextButton(
                                                onClick = { onToggleReplies(comment.id) },
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                                modifier = Modifier.heightIn(min = 32.dp)
                                            ) {
                                                Text(
                                                    text = when {
                                                        isExpanded -> "收起回复"
                                                        comment.replyNum > 0 || comment.replies.isNotEmpty() -> "回复（${comment.replyNum}）"
                                                        else -> "回复"
                                                    },
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = accent
                                                )
                                            }
                                        }
                                    }

                                    if (isExpanded) {
                                        val thread = replyThreads[comment.id] ?: ReplyThread()
                                        Column(
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(start = 6.dp, top = 2.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            if (thread.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                                            thread.error?.let { message ->
                                                Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                                TextButton({ onRetryReplies(comment.id) }) {
                                                    Text("重试回复", color = accent)
                                                }
                                            }
                                            thread.replies.forEach { reply ->
                                                Surface(
                                                    color = cardBg,
                                                    border = BorderStroke(0.6.dp, cardBorder),
                                                    shape = RoundedCornerShape(10.dp)
                                                ) {
                                                    Row(
                                                        Modifier
                                                            .fillMaxWidth()
                                                            .padding(10.dp),
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                        verticalAlignment = Alignment.Top
                                                    ) {
                                                        SfAvatar(reply.avatar, reply.displayName, Modifier.size(26.dp))
                                                        Column(
                                                            Modifier.weight(1f),
                                                            verticalArrangement = Arrangement.spacedBy(3.dp)
                                                        ) {
                                                            Row(
                                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                                verticalAlignment = Alignment.CenterVertically
                                                            ) {
                                                                Text(
                                                                    reply.displayName,
                                                                    style = MaterialTheme.typography.labelMedium,
                                                                    fontWeight = FontWeight.Medium,
                                                                    color = primaryText
                                                                )
                                                                if (reply.roleName.isNotBlank()) {
                                                                    Text(
                                                                        reply.roleName,
                                                                        style = MaterialTheme.typography.labelSmall,
                                                                        color = accent
                                                                    )
                                                                }
                                                            }
                                                            Text(
                                                                reply.content,
                                                                style = MaterialTheme.typography.bodySmall,
                                                                color = primaryText
                                                            )
                                                            Text(
                                                                reply.createTime,
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = mutedText
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                            if (thread.loaded) {
                                                Text(
                                                    "已显示 ${thread.replies.size} 条可见回复",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = secondaryText
                                                )
                                            }

                                            // 楼中楼 AI 神评灵感（仅回填楼中楼输入框）
                                            if (aiTargetCommentId == comment.id &&
                                                (aiGenerating || aiError != null || aiSuggestions.isNotEmpty())
                                            ) {
                                                AiSuggestionsPanel(
                                                    suggestions = aiSuggestions,
                                                    generating = aiGenerating,
                                                    error = aiError,
                                                    isEffectiveDark = isEffectiveDark,
                                                    primaryText = primaryText,
                                                    secondaryText = secondaryText,
                                                    accent = accent,
                                                    onPick = { text -> onApplyAiSuggestion(text, comment.id) },
                                                    onRetry = { onRequestAiSuggestions(comment.id) },
                                                    onDismiss = onClearAiSuggestions
                                                )
                                            }

                                            // 楼中楼回复输入条
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                OutlinedTextField(
                                                    value = replyDraft,
                                                    onValueChange = { onReplyDraftChange(comment.id, it) },
                                                    enabled = canWriteNow && !isSendingReply,
                                                    placeholder = {
                                                        Text(
                                                            text = when {
                                                                !isLoggedIn -> "登录后可回复…"
                                                                safetyBlocked -> "需官方安全验证…"
                                                                else -> "回复 ${comment.displayName}…"
                                                            },
                                                            style = MaterialTheme.typography.bodySmall,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    },
                                                    textStyle = MaterialTheme.typography.bodySmall,
                                                    maxLines = 3,
                                                    shape = RoundedCornerShape(12.dp),
                                                    colors = fieldColors,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                IconButton(
                                                    onClick = { onRequestAiSuggestions(comment.id) },
                                                    enabled = !aiGenerating,
                                                    modifier = Modifier.size(34.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.AutoAwesome,
                                                        contentDescription = "AI 生成回复灵感",
                                                        tint = if (aiGenerating) mutedText else accent,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                                GlassCapsuleButton(
                                                    text = when {
                                                        isSendingReply -> "发送中"
                                                        cooldownSeconds > 0 -> "${cooldownSeconds}s"
                                                        else -> "发送"
                                                    },
                                                    onClick = {
                                                        if (!isLoggedIn) onRequestLogin()
                                                        else onSubmitReply(comment.id)
                                                    },
                                                    filled = true,
                                                    enabled = canWriteNow && !isSendingReply && cooldownSeconds == 0 && replyDraft.isNotBlank(),
                                                    height = 34.dp
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            if (index < comments.lastIndex) {
                                HorizontalDivider(color = dividerColor)
                            }
                        }
                        if (comments.size >= 20) {
                            item("load-more") {
                                TextButton(
                                    onClick = onLoadMore,
                                    enabled = !loadingMore,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        if (loadingMore) "正在加载更多…" else "加载更多间贴",
                                        color = accent
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = dividerColor)

        // 底部互动面板：账号/风控提示 + AI 神评灵感 + 发表间贴输入条
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!isLoggedIn) {
                Surface(
                    color = accent.copy(alpha = if (isEffectiveDark) 0.16f else 0.09f),
                    border = BorderStroke(0.6.dp, accent.copy(alpha = 0.28f)),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "登录菠萝包账号后可发表间贴、回复与点赞",
                            style = MaterialTheme.typography.bodySmall,
                            color = primaryText,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onRequestLogin,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Text("去登录", color = accent, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            } else if (safetyBlocked) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = if (isEffectiveDark) 0.48f else 0.72f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = safety.message.ifBlank { "账号触发安全限制，请先前往官方完成验证后再互动" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onOpenOfficialVerification,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                        ) {
                            Text("官方验证", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }

            if (interactionError != null) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = if (isEffectiveDark) 0.45f else 0.68f),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = interactionError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        if (interactionRequiresLogin) {
                            TextButton(
                                onClick = onRequestLogin,
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) {
                                Text("登录", color = MaterialTheme.colorScheme.error)
                            }
                        }
                        IconButton(
                            onClick = onDismissInteractionMessage,
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = "关闭提示",
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            } else if (interactionNotice != null) {
                Surface(
                    color = NovelColors.Mint.copy(alpha = if (isEffectiveDark) 0.18f else 0.12f),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = interactionNotice,
                            style = MaterialTheme.typography.bodySmall,
                            color = NovelColors.Mint,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = onDismissInteractionMessage,
                            modifier = Modifier.size(22.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = "关闭提示",
                                tint = NovelColors.Mint,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }

            if (aiTargetCommentId == null && (aiGenerating || aiError != null || aiSuggestions.isNotEmpty())) {
                AiSuggestionsPanel(
                    suggestions = aiSuggestions,
                    generating = aiGenerating,
                    error = aiError,
                    isEffectiveDark = isEffectiveDark,
                    primaryText = primaryText,
                    secondaryText = secondaryText,
                    accent = accent,
                    onPick = { text -> onApplyAiSuggestion(text, null) },
                    onRetry = { onRequestAiSuggestions(null) },
                    onDismiss = onClearAiSuggestions
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (row != null && row >= 0) "发表段首间贴（第 ${row + 1} 段）" else "发表本章间贴",
                    style = MaterialTheme.typography.labelMedium,
                    color = secondaryText
                )
                Surface(
                    color = accent.copy(alpha = if (isEffectiveDark) 0.20f else 0.11f),
                    border = BorderStroke(0.6.dp, accent.copy(alpha = 0.30f)),
                    shape = RoundedCornerShape(50),
                    modifier = Modifier.clickable(enabled = !aiGenerating) {
                        onRequestAiSuggestions(null)
                    }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = if (aiGenerating && aiTargetCommentId == null) "灵感生成中…" else "AI 生成神评灵感",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = accent
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = commentDraft,
                    onValueChange = onCommentDraftChange,
                    enabled = canWriteNow && !postingComment,
                    placeholder = {
                        Text(
                            text = when {
                                !isLoggedIn -> "请先登录后发表间贴"
                                safetyBlocked -> "请先完成官方安全验证"
                                else -> "发一条有梗的间贴吐槽…"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    textStyle = MaterialTheme.typography.bodySmall,
                    maxLines = 3,
                    shape = RoundedCornerShape(14.dp),
                    colors = fieldColors,
                    modifier = Modifier.weight(1f)
                )
                GlassCapsuleButton(
                    text = when {
                        postingComment -> "发送中"
                        cooldownSeconds > 0 -> "${cooldownSeconds}s"
                        else -> "发送"
                    },
                    icon = if (!postingComment && cooldownSeconds == 0) Icons.AutoMirrored.Rounded.Send else null,
                    onClick = {
                        if (!isLoggedIn) onRequestLogin()
                        else onSubmitComment()
                    },
                    filled = true,
                    enabled = canWriteNow && !postingComment && cooldownSeconds == 0 && commentDraft.isNotBlank(),
                    height = 42.dp
                )
            }
        }
    }
}

@Composable
private fun AiSuggestionsPanel(
    suggestions: List<String>,
    generating: Boolean,
    error: String?,
    isEffectiveDark: Boolean,
    primaryText: Color,
    secondaryText: Color,
    accent: Color,
    onPick: (String) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit
) {
    val boxBg = accent.copy(alpha = if (isEffectiveDark) 0.14f else 0.08f)
    val boxBorder = accent.copy(alpha = if (isEffectiveDark) 0.34f else 0.22f)
    val chipBg = if (isEffectiveDark) Color.White.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.85f)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(boxBg)
            .border(0.6.dp, boxBorder, RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = "AI 神评灵感（点击一键回填，发送前可自由修改）",
                    style = MaterialTheme.typography.labelSmall,
                    color = accent,
                    fontWeight = FontWeight.Medium
                )
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(22.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "收起 AI 灵感",
                    tint = secondaryText,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
        when {
            generating -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 1.8.dp, color = accent)
                    Text("正在结合上下文构思神评…", style = MaterialTheme.typography.bodySmall, color = secondaryText)
                }
            }
            error != null -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = onRetry,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                    ) {
                        Text("重试", color = accent, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            else -> {
                suggestions.forEach { suggestion ->
                    Surface(
                        color = chipBg,
                        border = BorderStroke(0.6.dp, boxBorder),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPick(suggestion) }
                    ) {
                        Text(
                            text = suggestion,
                            style = MaterialTheme.typography.bodySmall,
                            color = primaryText,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                        )
                    }
                }
            }
        }
    }
}
