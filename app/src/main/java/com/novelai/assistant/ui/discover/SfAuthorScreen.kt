package com.novelai.assistant.ui.discover

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DynamicFeed
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.novelai.assistant.data.sf.SfAuthorDynamic
import com.novelai.assistant.ui.components.AdaptiveCenteredContainer
import com.novelai.assistant.ui.components.GlassCapsuleButton
import com.novelai.assistant.ui.components.GlassCircleButton
import com.novelai.assistant.ui.components.GlassFilterPill
import com.novelai.assistant.ui.components.GlassSectionCard
import com.novelai.assistant.ui.components.LocalAdaptiveMetrics
import com.novelai.assistant.ui.components.SfAvatar
import com.novelai.assistant.ui.theme.NovelColors

@Composable
fun SfAuthorScreen(
    bookId: String,
    authorName: String,
    onBack: () -> Unit,
    onOpenBook: (String) -> Unit,
    viewModel: SfBookDetailViewModel = hiltViewModel(),
    socialViewModel: SfAuthorAccountViewModel = hiltViewModel()
) {
    val portfolio by viewModel.authorPortfolio.collectAsStateWithLifecycle()
    val books by viewModel.authorNovels.collectAsStateWithLifecycle()
    val loading by viewModel.isAuthorLoading.collectAsStateWithLifecycle()
    val error by viewModel.authorError.collectAsStateWithLifecycle()
    val socialState by socialViewModel.state.collectAsStateWithLifecycle()
    val safety by socialViewModel.safety.collectAsStateWithLifecycle()
    val displayName = portfolio?.name?.ifBlank { authorName } ?: authorName

    LaunchedEffect(bookId) {
        viewModel.loadAuthor(bookId)
        socialViewModel.loadForBook(bookId)
    }
    LaunchedEffect(portfolio?.accountId) {
        val paId = portfolio?.accountId
        if (!paId.isNullOrBlank() && socialState.authorAccountId.isNullOrBlank()) {
            socialViewModel.loadForBook(bookId, paId)
        }
    }

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(socialState.followMessage) {
        socialState.followMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            socialViewModel.clearFollowMessage()
        }
    }

    var selectedTab by remember { mutableIntStateOf(0) } // 0 = 全部作品, 1 = 作者动态

    val adaptive = LocalAdaptiveMetrics.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryText = MaterialTheme.colorScheme.onSurfaceVariant
    val accentText = MaterialTheme.colorScheme.primary
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Scaffold(
        containerColor = Color.Transparent,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { _ ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            AdaptiveCenteredContainer(
                maxWidth = adaptive.maxContentWidth,
                horizontalPadding = adaptive.horizontalPadding
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    GlassCircleButton(
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "返回",
                        onClick = onBack
                    )
                    Text(
                        text = displayName.ifBlank { "作者作品集" },
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = primaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            if (loading && books.isEmpty()) {
                AdaptiveCenteredContainer(
                    maxWidth = adaptive.maxContentWidth,
                    horizontalPadding = adaptive.horizontalPadding
                ) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }

            when {
                error != null -> Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    AdaptiveCenteredContainer(maxWidth = adaptive.maxDialogSheetWidth) {
                        GlassSectionCard(contentPadding = PaddingValues(20.dp)) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text(
                                    text = error.orEmpty(),
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                GlassCapsuleButton(
                                    text = "重试",
                                    onClick = { viewModel.loadAuthor(bookId) },
                                    filled = false
                                )
                            }
                        }
                    }
                }
                !loading && books.isEmpty() -> Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    AdaptiveCenteredContainer(maxWidth = adaptive.maxDialogSheetWidth) {
                        GlassSectionCard(contentPadding = PaddingValues(24.dp)) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "作品集暂无公开作品",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = primaryText
                                )
                                Text(
                                    text = "官方页面没有列出这位作者的作品",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = secondaryText
                                )
                            }
                        }
                    }
                }
                else -> BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    val extraSide = ((maxWidth - adaptive.maxContentWidth) / 2).coerceAtLeast(0.dp)
                    val horizontalPad = adaptive.horizontalPadding + extraSide

                    LazyVerticalGrid(
                        columns = GridCells.Fixed(adaptive.listGridColumns),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = horizontalPad,
                            end = horizontalPad,
                            top = 6.dp,
                            bottom = navBottom + 24.dp
                        ),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            GlassSectionCard(contentPadding = PaddingValues(16.dp)) {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                                    ) {
                                        SfAvatar(portfolio?.avatar, displayName, Modifier.size(54.dp))
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                text = displayName,
                                                style = MaterialTheme.typography.titleLarge,
                                                fontWeight = FontWeight.SemiBold,
                                                color = primaryText
                                            )
                                            Text(
                                                text = buildString {
                                                    append("作品集 · ${books.size} 部")
                                                    socialState.authorAccountId?.let { append(" · ID $it") }
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = secondaryText
                                            )
                                        }
                                        val followEnabled = !socialState.accountIdMissing &&
                                            !socialState.authorAccountId.isNullOrBlank() &&
                                            !socialState.followBusy &&
                                            !safety.blocked
                                        GlassCapsuleButton(
                                            text = when {
                                                socialState.followBusy -> "处理中..."
                                                socialState.isFollowed == true -> "已关注"
                                                else -> "关注"
                                            },
                                            icon = if (socialState.isFollowed == true) Icons.Rounded.Check else Icons.Rounded.Add,
                                            filled = socialState.isFollowed != true,
                                            enabled = followEnabled,
                                            onClick = { socialViewModel.toggleFollow() }
                                        )
                                    }
                                    if (socialState.accountIdMissing && !socialState.missingReason.isNullOrBlank()) {
                                        Text(
                                            text = socialState.missingReason!!,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = secondaryText
                                        )
                                    }
                                }
                            }
                        }
                        if (loading) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                            }
                        }
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 2.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                GlassFilterPill(
                                    label = "全部作品 (${books.size})",
                                    selected = selectedTab == 0,
                                    leadingIcon = Icons.Rounded.MenuBook,
                                    onClick = { selectedTab = 0 }
                                )
                                GlassFilterPill(
                                    label = if (socialState.dynamics.isNotEmpty()) {
                                        "作者动态 (${socialState.dynamics.size})"
                                    } else {
                                        "作者动态"
                                    },
                                    selected = selectedTab == 1,
                                    leadingIcon = Icons.Rounded.DynamicFeed,
                                    onClick = { selectedTab = 1 }
                                )
                            }
                        }
                        if (selectedTab == 0) {
                            items(books, key = { it.id }) { book ->
                                SfSearchResultCard(
                                    item = book,
                                    onClick = { onOpenBook("sf:${book.id}") }
                                )
                            }
                        } else {
                            if (socialState.dynamicsLoading && socialState.dynamics.isEmpty()) {
                                item(span = { GridItemSpan(maxLineSpan) }) {
                                    LinearProgressIndicator(Modifier.fillMaxWidth())
                                }
                            } else if (socialState.accountIdMissing) {
                                item(span = { GridItemSpan(maxLineSpan) }) {
                                    GlassSectionCard(contentPadding = PaddingValues(20.dp)) {
                                        Text(
                                            text = socialState.missingReason ?: "缺少作者账号 ID，无法拉取作者动态",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = secondaryText
                                        )
                                    }
                                }
                            } else if (socialState.dynamicsError != null && socialState.dynamics.isEmpty()) {
                                item(span = { GridItemSpan(maxLineSpan) }) {
                                    GlassSectionCard(contentPadding = PaddingValues(20.dp)) {
                                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                            Text(
                                                text = socialState.dynamicsError.orEmpty(),
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.error
                                            )
                                            GlassCapsuleButton(
                                                text = "重试",
                                                filled = false,
                                                onClick = { socialViewModel.loadForBook(bookId, portfolio?.accountId) }
                                            )
                                        }
                                    }
                                }
                            } else if (socialState.dynamics.isEmpty()) {
                                item(span = { GridItemSpan(maxLineSpan) }) {
                                    GlassSectionCard(contentPadding = PaddingValues(20.dp)) {
                                        Text(
                                            text = "该作者暂无公开动态",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = secondaryText
                                        )
                                    }
                                }
                            } else {
                                items(socialState.dynamics, span = { GridItemSpan(maxLineSpan) }, key = { it.id }) { dyn ->
                                    AuthorDynamicCard(
                                        dynamic = dyn,
                                        primaryText = primaryText,
                                        secondaryText = secondaryText,
                                        accentText = accentText,
                                        isDark = isDark,
                                        onOpenTargetBook = { targetId -> onOpenBook("sf:$targetId") }
                                    )
                                }
                                if (socialState.dynamicsHasMore) {
                                    item(span = { GridItemSpan(maxLineSpan) }) {
                                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                            TextButton(
                                                onClick = { socialViewModel.loadMoreDynamics() },
                                                enabled = !socialState.dynamicsLoadingMore
                                            ) {
                                                Text(if (socialState.dynamicsLoadingMore) "加载中..." else "加载更多动态")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AuthorDynamicCard(
    dynamic: SfAuthorDynamic,
    primaryText: Color,
    secondaryText: Color,
    accentText: Color,
    isDark: Boolean,
    onOpenTargetBook: (String) -> Unit
) {
    GlassSectionCard(contentPadding = PaddingValues(14.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                if (dynamic.typeLabel.isNotBlank()) {
                    Surface(
                        color = accentText.copy(alpha = if (isDark) 0.22f else 0.12f),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = dynamic.typeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = accentText,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                } else {
                    Spacer(Modifier.size(1.dp))
                }
                if (dynamic.createTime.isNotBlank()) {
                    Text(
                        text = dynamic.createTime,
                        style = MaterialTheme.typography.labelSmall,
                        color = secondaryText
                    )
                }
            }
            Text(
                text = dynamic.content,
                style = MaterialTheme.typography.bodyMedium,
                color = primaryText
            )
            if (dynamic.targetTitle.isNotBlank() && dynamic.targetBookId != null) {
                Surface(
                    color = if (isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.04f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onOpenTargetBook(dynamic.targetBookId) }
                ) {
                    Text(
                        text = "相关作品：《${dynamic.targetTitle}》",
                        style = MaterialTheme.typography.labelMedium,
                        color = accentText,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (dynamic.likeCount > 0 || dynamic.replyCount > 0) {
                Text(
                    text = "赞 ${dynamic.likeCount} · 回复 ${dynamic.replyCount}",
                    style = MaterialTheme.typography.labelSmall,
                    color = secondaryText
                )
            }
        }
    }
}
