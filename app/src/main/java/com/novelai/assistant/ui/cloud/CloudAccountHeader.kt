package com.novelai.assistant.ui.cloud

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.novelai.assistant.data.cloud.CloudSyncInventory
import com.novelai.assistant.data.cloud.CloudSyncStatus
import com.novelai.assistant.data.cloud.ResolvedCloudProfile
import com.novelai.assistant.data.cloud.cloudProviderDisplayName
import com.novelai.assistant.ui.components.GlassCircleButton
import com.novelai.assistant.ui.components.GlassSceneType
import com.novelai.assistant.ui.components.GlassWidgetSize
import com.novelai.assistant.ui.components.LiquidGlassBox
import com.novelai.assistant.ui.components.tactileScale
import com.novelai.assistant.ui.theme.NovelColors

@Composable
internal fun SettingsCloudAccountHeader(
    onOpen: () -> Unit,
    viewModel: CloudViewModel = hiltViewModel()
) {
    val profile by viewModel.activeProfile.collectAsStateWithLifecycle()
    val avatars by viewModel.avatars.collectAsStateWithLifecycle()
    val sync by viewModel.syncStatus.collectAsStateWithLifecycle()
    val inventory by viewModel.inventory.collectAsStateWithLifecycle()
    val avatar = profile?.let { avatars[it.displayProvider] }
    CloudAccountHeader(profile, avatar, sync, inventory, onOpen)
}

/**
 * 菠萝包顶部导航栏最右侧账号头像按钮：
 * - 已登录且获取到头像时，直接渲染纯圆形 Google / Microsoft 头像，不套人像背景与多余底盘；
 * - 已登录无头像时，渲染首字圆形徽标；
 * - 未登录时，渲染简洁人像入口按钮。
 */
@Composable
internal fun CloudTopBarAvatarButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: CloudViewModel = hiltViewModel()
) {
    val profile by viewModel.activeProfile.collectAsStateWithLifecycle()
    val avatars by viewModel.avatars.collectAsStateWithLifecycle()
    val sync by viewModel.syncStatus.collectAsStateWithLifecycle()
    val current = profile
    val avatar = current?.let { avatars[it.displayProvider] }

    if (current == null) {
        GlassCircleButton(
            icon = Icons.Rounded.PersonOutline,
            contentDescription = "使用 Google 或 Microsoft 登录同步",
            onClick = onClick,
            modifier = modifier
        )
        return
    }

    val haptics = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val borderColor = if (isDark) Color.White.copy(alpha = 0.22f) else Color.Black.copy(alpha = 0.12f)
    val label = "${cloudProviderDisplayName(current.displayProvider)} 账号：${current.displayName}"

    Box(
        modifier = modifier
            .size(44.dp)
            .tactileScale(interactionSource)
            .semantics {
                role = Role.Button
                contentDescription = label
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        CloudProfileAvatar(
            avatar = avatar,
            displayName = current.displayName,
            provider = current.displayProvider,
            size = 42.dp,
            borderColor = borderColor
        )
        if (sync.error != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(11.dp)
                    .background(MaterialTheme.colorScheme.error, CircleShape)
                    .border(1.5.dp, MaterialTheme.colorScheme.background, CircleShape)
            )
        }
    }
}

@Composable
internal fun CloudAccountHeader(
    profile: ResolvedCloudProfile?,
    avatar: Bitmap?,
    sync: CloudSyncStatus,
    inventory: CloudSyncInventory = CloudSyncInventory(),
    onOpen: (() -> Unit)? = null
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryText = MaterialTheme.colorScheme.onSurfaceVariant
    val accentText = MaterialTheme.colorScheme.primary

    val statusText = when {
        profile == null -> "使用 Google 或 Microsoft 登录 · 书架、进度与 API Key 自动同步"
        sync.error != null -> "同步待重试"
        sync.pausedByUser -> "自动同步已暂停"
        sync.syncing -> "正在自动同步…"
        inventory.totalPendingRecords > 0 -> "待自动同步 ${inventory.totalPendingRecords} 项"
        sync.lastSync == 0L -> "已开启自动同步 · 准备就绪"
        else -> "自动同步已开启 · 已同步 ${inventory.totalSyncedRecords} 项"
    }

    val statusColor = when {
        profile != null && sync.error != null -> MaterialTheme.colorScheme.error
        profile != null && !sync.pausedByUser && sync.syncing -> accentText
        else -> secondaryText
    }

    LiquidGlassBox(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 24.dp,
        widgetSize = GlassWidgetSize.BIG,
        sceneType = GlassSceneType.GENERAL,
        interactive = onOpen != null,
        skipRenderLayer = true,
        shadowElevation = 6.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (onOpen != null) Modifier.clickable(role = Role.Button, onClick = onOpen) else Modifier)
                .heightIn(min = 84.dp)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CloudProfileAvatar(
                avatar = avatar,
                displayName = profile?.displayName,
                provider = profile?.displayProvider,
                size = 52.dp,
                showProviderBadge = profile != null
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = profile?.displayName ?: "云同步与个人资料",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (profile != null) {
                        ProviderBrandIcon(profile.displayProvider, Modifier.size(14.dp))
                    }
                    Text(
                        text = if (profile == null) statusText else "${cloudProviderDisplayName(profile.displayProvider)} · $statusText",
                        color = statusColor,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (onOpen != null) {
                Icon(Icons.Rounded.ChevronRight, null, tint = secondaryText)
            }
        }
    }
}

@Composable
internal fun CloudProfileAvatar(
    avatar: Bitmap?,
    displayName: String?,
    provider: String?,
    size: Dp = 52.dp,
    showProviderBadge: Boolean = false,
    borderColor: Color? = null
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val ringColor = borderColor ?: if (isDark) Color.White.copy(alpha = 0.18f) else Color.Black.copy(alpha = 0.08f)

    Box(modifier = Modifier.size(size)) {
        if (avatar != null) {
            Image(
                bitmap = avatar.asImageBitmap(),
                contentDescription = displayName,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape)
                    .border(0.8.dp, ringColor, CircleShape),
                contentScale = ContentScale.Crop
            )
        } else {
            val trimmed = displayName?.trim()?.takeIf { it.isNotEmpty() }
            val containerColor = when (provider) {
                "google" -> MaterialTheme.colorScheme.primaryContainer
                "microsoft" -> MaterialTheme.colorScheme.secondaryContainer
                else -> if (isDark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.06f)
            }
            val contentColor = when (provider) {
                "google" -> MaterialTheme.colorScheme.onPrimaryContainer
                "microsoft" -> MaterialTheme.colorScheme.onSecondaryContainer
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(containerColor, CircleShape)
                    .border(0.8.dp, ringColor, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                if (trimmed == null) {
                    Icon(
                        imageVector = Icons.Rounded.Person,
                        contentDescription = null,
                        modifier = Modifier.size(size * 0.48f),
                        tint = contentColor
                    )
                } else {
                    Text(
                        text = String(Character.toChars(trimmed.codePointAt(0))).uppercase(),
                        color = contentColor,
                        style = if (size >= 50.dp) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        if (showProviderBadge && provider != null) {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(20.dp),
                shape = CircleShape,
                color = if (isDark) NovelColors.GlassSurfaceDark else NovelColors.GlassSurfaceLight,
                tonalElevation = 2.dp,
                shadowElevation = 2.dp
            ) {
                Box(Modifier.fillMaxSize().padding(3.dp), contentAlignment = Alignment.Center) {
                    ProviderBrandIcon(provider, Modifier.fillMaxSize())
                }
            }
        }
    }
}
