package com.novelai.assistant.ui.cloud

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LibraryBooks
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.novelai.assistant.data.cloud.CloudSyncInventory
import com.novelai.assistant.data.cloud.CloudSyncStatus
import com.novelai.assistant.data.cloud.CloudVaultSyncState
import com.novelai.assistant.data.cloud.ResolvedCloudProfile
import com.novelai.assistant.data.cloud.SyncCategorySummary
import com.novelai.assistant.data.cloud.SyncItemState
import com.novelai.assistant.data.cloud.cloudProviderDisplayName
import com.novelai.assistant.ui.components.AdaptiveCenteredContainer
import com.novelai.assistant.ui.components.AdaptiveGlassDialog
import com.novelai.assistant.ui.components.GlassCapsuleButton
import com.novelai.assistant.ui.components.GlassCircleButton
import com.novelai.assistant.ui.components.GlassFilterPill
import com.novelai.assistant.ui.components.GlassSceneType
import com.novelai.assistant.ui.components.GlassScrollContainerScope
import com.novelai.assistant.ui.components.GlassSectionCard
import com.novelai.assistant.ui.components.GlassWidgetSize
import com.novelai.assistant.ui.components.LargeTitleHeader
import com.novelai.assistant.ui.components.LiquidGlassBox
import com.novelai.assistant.ui.components.LocalAdaptiveMetrics
import com.novelai.assistant.ui.components.SensitiveScreen
import com.novelai.assistant.ui.theme.NovelColors
import kotlinx.serialization.json.JsonPrimitive
import java.text.DateFormat
import java.util.Date

private enum class InventoryFilter(val label: String) {
    ALL("全部"),
    SYNCED("已同步"),
    PENDING("待同步"),
    LOCAL_ONLY("仅本机")
}

@Composable
internal fun CloudAccountScreen(
    onBack: () -> Unit,
    viewModel: CloudViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val activeProfile by viewModel.activeProfile.collectAsStateWithLifecycle()
    val avatars by viewModel.avatars.collectAsStateWithLifecycle()
    val status by viewModel.syncStatus.collectAsStateWithLifecycle()
    val inventory by viewModel.inventory.collectAsStateWithLifecycle()
    val vaultState by viewModel.vaultState.collectAsStateWithLifecycle()
    val vaultError by viewModel.vaultError.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val feedback by viewModel.feedback.collectAsStateWithLifecycle()
    val loginError by viewModel.loginError.collectAsStateWithLifecycle()
    val hasPendingLogin by viewModel.hasPendingLogin.collectAsStateWithLifecycle()
    val hasBoundLocalAccount by viewModel.hasBoundLocalAccount.collectAsStateWithLifecycle()
    val conflicts by viewModel.conflicts.collectAsStateWithLifecycle()
    val switchPreview by viewModel.switchPreview.collectAsStateWithLifecycle()

    var selectedFilter by remember { mutableStateOf(InventoryFilter.ALL) }
    val expandedCategories = remember { mutableStateMapOf<String, Boolean>() }
    var showLegacyDialog by remember { mutableStateOf(false) }
    var legacyPassphrase by remember { mutableStateOf("") }
    var showResetVaultDialog by remember { mutableStateOf(false) }
    var showLogoutDialog by remember { mutableStateOf(false) }
    var showSwitchAccountDialog by remember { mutableStateOf(false) }
    var showVaultTransferDialog by remember { mutableStateOf(false) }
    var unlinkConfirmProvider by remember { mutableStateOf<String?>(null) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.onScreenResumed()
    }

    val adaptive = LocalAdaptiveMetrics.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryText = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryText = MaterialTheme.colorScheme.onSurfaceVariant
    val accentText = MaterialTheme.colorScheme.primary
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { _ ->
        GlassScrollContainerScope {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = navBottom + 28.dp)
            ) {
                AdaptiveCenteredContainer(
                    maxWidth = adaptive.maxFormWidth,
                    horizontalPadding = adaptive.horizontalPadding
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            GlassCircleButton(
                                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "返回",
                                onClick = onBack
                            )
                            LargeTitleHeader(
                                title = "账号与云同步",
                                subtitle = if (activeProfile == null) "Google / Microsoft 自动同步" else "全自动云端同步 · 个人资料与明细",
                                horizontalPadding = 0.dp,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        if (busy || status.syncing) {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(999.dp))
                            )
                        }

                        val bannerMessage = feedback ?: loginError ?: status.error ?: vaultError
                        if (bannerMessage != null || hasPendingLogin) {
                            StatusNoticeBanner(
                                message = bannerMessage,
                                isError = loginError != null || status.error != null || vaultError != null,
                                hasPendingLogin = hasPendingLogin,
                                canRetrySync = activeProfile != null && status.error != null,
                                busy = busy,
                                onCheckLogin = viewModel::finishBrowserLogin,
                                onRetrySync = viewModel::retrySyncOnError,
                                onDismissFeedback = if (feedback != null) viewModel::clearFeedback else null
                            )
                        }

                        val person = activeProfile
                        if (person == null) {
                            SignedOutSection(
                                busy = busy,
                                hasBoundLocalAccount = hasBoundLocalAccount,
                                primaryText = primaryText,
                                secondaryText = secondaryText,
                                onAuthorize = { provider ->
                                    viewModel.authorize(provider, false, context::startActivity)
                                },
                                onRequestSwitchAccount = { showSwitchAccountDialog = true }
                            )
                        } else {
                            ProfileSwitcherCard(
                                profile = person,
                                avatars = avatars,
                                status = status,
                                inventory = inventory,
                                busy = busy,
                                isDark = isDark,
                                primaryText = primaryText,
                                secondaryText = secondaryText,
                                accentText = accentText,
                                onSelectProfile = viewModel::selectProfileProvider,
                                onBindProvider = { provider ->
                                    viewModel.authorize(provider, true, context::startActivity)
                                },
                                onUnlinkProvider = { provider ->
                                    unlinkConfirmProvider = provider
                                }
                            )

                            if (status.error?.contains("重新") == true) {
                                GlassSectionCard(title = "重新验证登录", contentPadding = PaddingValues(16.dp)) {
                                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Text(
                                            text = "当前登录凭证需要刷新验证，本机数据与同步队列均安全保留。",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = secondaryText
                                        )
                                        ProviderAuthButtons(busy = busy) { provider ->
                                            viewModel.authorize(provider, false, context::startActivity)
                                        }
                                    }
                                }
                            }

                            if (status.accountSwitchReview) {
                                GlassSectionCard(title = "同步前确认", contentPadding = PaddingValues(16.dp)) {
                                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Text(
                                            "本机数据可能来自原账号。请先查看新账号与本机的数据，再决定是否合并。",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = secondaryText
                                        )
                                        TextButton(onClick = viewModel::previewAccountSwitchSync, enabled = !busy) {
                                            Text("预览同步内容")
                                        }
                                    }
                                }
                            } else {
                                if (status.vaultTransferReview) {
                                    GlassSectionCard(title = "模型配置与 API Key", contentPadding = PaddingValues(16.dp)) {
                                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                            Text("仅保留在本机。你可以单独开启这一项同步。", color = secondaryText)
                                            TextButton(
                                                onClick = { showVaultTransferDialog = true },
                                                enabled = !busy && status.enabled
                                            ) {
                                                Text("开启模型配置同步")
                                            }
                                        }
                                    }
                                }
                                SyncInventorySection(
                                    status = status,
                                    inventory = inventory,
                                    vaultState = if (status.vaultTransferReview) CloudVaultSyncState.PENDING else vaultState,
                                    filter = selectedFilter,
                                    expandedCategories = expandedCategories,
                                    busy = busy,
                                    isDark = isDark,
                                    primaryText = primaryText,
                                    secondaryText = secondaryText,
                                    accentText = accentText,
                                    onFilterChange = { selectedFilter = it },
                                    onToggleAutoSync = viewModel::setAutoSyncEnabled,
                                    onRetrySync = viewModel::retrySyncOnError,
                                    onShowConflicts = viewModel::showConflicts,
                                    onOpenLegacyMigration = { showLegacyDialog = true },
                                    onOpenResetVault = { showResetVaultDialog = true }
                                )
                            }

                            GlassSectionCard(contentPadding = PaddingValues(16.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = "当前登录：${cloudProviderDisplayName(person.loginProvider)}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = primaryText
                                        )
                                        Text(
                                            text = "退出不会删除本机书籍、本地缓存或已配置的 API Key",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = secondaryText
                                        )
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    TextButton(onClick = { showLogoutDialog = true }, enabled = !busy) {
                                        Text("退出登录", color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showLegacyDialog) {
        SensitiveScreen()
        AdaptiveGlassDialog(
            onDismissRequest = { showLegacyDialog = false; legacyPassphrase = "" }
        ) {
            SensitiveScreen()
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "迁移历史 API Key 密钥库",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = primaryText
                )
                Text(
                    text = "检测到云端存有旧版恢复口令加密的 API Key。输入一次旧口令即可解密合并，并自动升级为免口令同步。",
                    style = MaterialTheme.typography.bodySmall,
                    color = secondaryText
                )
                OutlinedTextField(
                    value = legacyPassphrase,
                    onValueChange = { legacyPassphrase = it },
                    label = { Text("旧版恢复口令") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    GlassCapsuleButton(
                        text = "取消",
                        onClick = { showLegacyDialog = false; legacyPassphrase = "" },
                        filled = false,
                        modifier = Modifier.weight(1f)
                    )
                    GlassCapsuleButton(
                        text = "迁移并开启",
                        onClick = {
                            val code = legacyPassphrase.trim()
                            showLegacyDialog = false
                            legacyPassphrase = ""
                            viewModel.migrateLegacyVault(code)
                        },
                        filled = true,
                        enabled = legacyPassphrase.trim().length >= 20 && !busy,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }

    if (showResetVaultDialog) {
        AdaptiveGlassDialog(onDismissRequest = { showResetVaultDialog = false }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "用本机配置启用自动同步？",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = primaryText
                )
                Text(
                    text = "若已忘记旧版恢复口令，可使用本机当前 API Key 与模型路由覆盖云端旧密文，后续将全程自动加密同步。",
                    style = MaterialTheme.typography.bodySmall,
                    color = secondaryText
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    GlassCapsuleButton(
                        text = "取消",
                        onClick = { showResetVaultDialog = false },
                        filled = false,
                        modifier = Modifier.weight(1f)
                    )
                    GlassCapsuleButton(
                        text = "确认重建",
                        onClick = {
                            showResetVaultDialog = false
                            viewModel.resetVaultToAuto()
                        },
                        filled = true,
                        enabled = !busy,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }

    if (showLogoutDialog) {
        AdaptiveGlassDialog(onDismissRequest = { showLogoutDialog = false }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "退出当前登录？",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = primaryText
                )
                Text(
                    text = "退出后将停止后台同步。本机已导入的原书、缓存正文、AI 续写与 API Key 均会保留。",
                    style = MaterialTheme.typography.bodySmall,
                    color = secondaryText
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    GlassCapsuleButton(
                        text = "取消",
                        onClick = { showLogoutDialog = false },
                        filled = false,
                        modifier = Modifier.weight(1f)
                    )
                    GlassCapsuleButton(
                        text = "确认退出",
                        onClick = {
                            showLogoutDialog = false
                            viewModel.logout()
                        },
                        filled = true,
                        enabled = !busy,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }

    if (showSwitchAccountDialog) {
        AdaptiveGlassDialog(onDismissRequest = { showSwitchAccountDialog = false }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "切换到其他云账号？",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = primaryText
                )
                Text(
                    text = "切换会重置本机的同步状态。书籍、创作、阅读进度、设置及 API Key 会留在本机。登录新账号后，自动同步会暂停，直到你查看并确认合并。",
                    style = MaterialTheme.typography.bodySmall,
                    color = secondaryText
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    GlassCapsuleButton(
                        text = "取消",
                        onClick = { showSwitchAccountDialog = false },
                        filled = false,
                        modifier = Modifier.weight(1f)
                    )
                    GlassCapsuleButton(
                        text = "确认切换",
                        onClick = {
                            showSwitchAccountDialog = false
                            viewModel.switchCloudAccount()
                        },
                        filled = true,
                        enabled = !busy,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }

    switchPreview?.let { preview ->
        AdaptiveGlassDialog(onDismissRequest = viewModel::dismissAccountSwitchPreview) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("确认合并并同步", style = MaterialTheme.typography.titleLarge, color = primaryText)
                Text(
                    "本机 ${preview.local} 项 · 新账号云端 ${preview.cloud} 项 · 重合 ${preview.overlapping} 项",
                    style = MaterialTheme.typography.bodyMedium,
                    color = secondaryText
                )
                Text(
                    "开启后会同步本机书架、进度、创作和设置。模型配置与 API Key 需单独开启同步。",
                    style = MaterialTheme.typography.bodySmall,
                    color = secondaryText
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = viewModel::dismissAccountSwitchPreview) { Text("暂不同步") }
                    TextButton(onClick = viewModel::confirmAccountSwitchSync, enabled = !busy) { Text("确认合并") }
                }
            }
        }
    }

    if (showVaultTransferDialog) {
        AdaptiveGlassDialog(onDismissRequest = { showVaultTransferDialog = false }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("同步模型配置与 API Key？", style = MaterialTheme.typography.titleLarge, color = primaryText)
                Text(
                    "本机模型和 API Key 可能来自原账号。确认后会将它们加密同步到当前账号。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = secondaryText
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { showVaultTransferDialog = false }) { Text("仅留本机") }
                    TextButton(
                        onClick = {
                            showVaultTransferDialog = false
                            viewModel.confirmVaultTransfer()
                        },
                        enabled = !busy
                    ) { Text("确认同步") }
                }
            }
        }
    }

    unlinkConfirmProvider?.let { targetProvider ->
        val providerLabel = cloudProviderDisplayName(targetProvider)
        AdaptiveGlassDialog(onDismissRequest = { unlinkConfirmProvider = null }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "解除 $providerLabel 绑定？",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = primaryText
                )
                Text(
                    text = "解除后将无法再使用该 $providerLabel 账号登录此云同步空间，当前资料若来自 $providerLabel 将自动切回剩余已绑定身份。\n\n云端与本机数据均会保留，后续也可随时重新绑定。",
                    style = MaterialTheme.typography.bodySmall,
                    color = secondaryText
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    GlassCapsuleButton(
                        text = "取消",
                        onClick = { unlinkConfirmProvider = null },
                        filled = false,
                        modifier = Modifier.weight(1f)
                    )
                    GlassCapsuleButton(
                        text = "确认解除",
                        onClick = {
                            unlinkConfirmProvider = null
                            viewModel.unlinkProvider(targetProvider)
                        },
                        filled = true,
                        enabled = !busy,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }

    if (conflicts.isNotEmpty()) {
        AdaptiveGlassDialog(onDismissRequest = viewModel::closeConflicts) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "草稿冲突副本（${conflicts.size}）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = primaryText
                )
                Text(
                    text = "多端同时编辑同一草稿时，保留的另一端版本如下，可按需复制后标记已处理：",
                    style = MaterialTheme.typography.bodySmall,
                    color = secondaryText
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 300.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    conflicts.forEach { copy ->
                        val text = listOf("title", "firstChapterTitle", "firstChapterDraft", "masterOutline", "upcomingPlan", "content")
                            .mapNotNull { (copy[it] as? JsonPrimitive)?.content?.takeIf(String::isNotBlank) }
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.04f)
                        ) {
                            SelectionContainer {
                                Text(
                                    text = text.joinToString("\n\n").ifBlank { copy.toString() },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = primaryText,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    GlassCapsuleButton(
                        text = "关闭",
                        onClick = viewModel::closeConflicts,
                        filled = false,
                        modifier = Modifier.weight(1f)
                    )
                    GlassCapsuleButton(
                        text = "标记已处理",
                        onClick = viewModel::dismissAllConflicts,
                        filled = true,
                        enabled = !busy,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusNoticeBanner(
    message: String?,
    isError: Boolean,
    hasPendingLogin: Boolean,
    canRetrySync: Boolean,
    busy: Boolean,
    onCheckLogin: () -> Unit,
    onRetrySync: () -> Unit,
    onDismissFeedback: (() -> Unit)?
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val tint = if (isError) {
        MaterialTheme.colorScheme.error.copy(alpha = if (isDark) 0.22f else 0.12f)
    } else null
    val hasActions = hasPendingLogin || canRetrySync || (onDismissFeedback != null && !isError && !hasPendingLogin)
    LiquidGlassBox(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (isError) {
                    Modifier.border(
                        width = 0.8.dp,
                        color = MaterialTheme.colorScheme.error.copy(alpha = if (isDark) 0.42f else 0.26f),
                        shape = RoundedCornerShape(18.dp)
                    )
                } else Modifier
            ),
        cornerRadius = 18.dp,
        widgetSize = GlassWidgetSize.SMALL,
        sceneType = GlassSceneType.GENERAL,
        interactive = false,
        skipRenderLayer = true,
        showShadow = false,
        shadowElevation = 0.dp,
        tint = tint
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!message.isNullOrBlank()) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                )
            }
            if (hasActions) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (hasPendingLogin) {
                        GlassCapsuleButton(
                            text = "已授权，检查登录结果",
                            onClick = onCheckLogin,
                            filled = true,
                            enabled = !busy
                        )
                    }
                    if (canRetrySync) {
                        GlassCapsuleButton(
                            text = "重试同步",
                            onClick = onRetrySync,
                            filled = false,
                            enabled = !busy
                        )
                    }
                    if (onDismissFeedback != null && !isError && !hasPendingLogin) {
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = onDismissFeedback) { Text("知道了") }
                    }
                }
            }
        }
    }
}

@Composable
private fun SignedOutSection(
    busy: Boolean,
    hasBoundLocalAccount: Boolean,
    primaryText: Color,
    secondaryText: Color,
    onAuthorize: (String) -> Unit,
    onRequestSwitchAccount: () -> Unit
) {
    GlassSectionCard(
        title = "登录并自动同步",
        contentPadding = PaddingValues(16.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = "用 Google 或 Microsoft 个人账号登录即可开通云同步。可以在账号页绑定另一种登录方式，两种方式共用书架、进度和模型配置。",
                style = MaterialTheme.typography.bodyMedium,
                color = secondaryText
            )
            ProviderAuthButtons(busy = busy, onSelect = onAuthorize)
            if (hasBoundLocalAccount) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "当前安装曾绑定过云账号，默认继续原账号。如需登录其他 Google 或 Microsoft 云账号，可先解除旧账号绑定。",
                        style = MaterialTheme.typography.bodySmall,
                        color = secondaryText
                    )
                    GlassCapsuleButton(
                        text = "切换到其他云账号",
                        icon = Icons.Rounded.SwapHoriz,
                        onClick = onRequestSwitchAccount,
                        filled = false,
                        enabled = !busy
                    )
                }
            }
        }
    }

    GlassSectionCard(
        title = "自动同步范围说明",
        contentPadding = PaddingValues(16.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ScopeBulletRow(
                icon = Icons.Rounded.CloudDone,
                title = "登录后全自动同步",
                detail = "书架与分类、阅读进度与书签、AI 续写/原创章节、大纲与创作工坊、API Key 与路由、阅读与资料偏好",
                primaryText = primaryText,
                secondaryText = secondaryText
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            ScopeBulletRow(
                icon = Icons.Rounded.PhoneAndroid,
                title = "仅保存在本机",
                detail = "云端书本机缓存正文、本地导入的原书文件与附件、菠萝包平台账号会话（换机按需加载）",
                primaryText = primaryText,
                secondaryText = secondaryText
            )
        }
    }
}

@Composable
private fun ProviderAuthButtons(
    busy: Boolean,
    onSelect: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(16.dp))
                .clickable(enabled = !busy) { onSelect("google") },
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Surface(shape = CircleShape, color = Color.White, modifier = Modifier.size(24.dp)) {
                    Box(Modifier.fillMaxSize().padding(3.dp), contentAlignment = Alignment.Center) {
                        GoogleBrandIcon(Modifier.fillMaxSize())
                    }
                }
                Spacer(Modifier.width(10.dp))
                Text("使用 Google 登录", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            }
        }

        OutlinedButton(
            onClick = { onSelect("microsoft") },
            enabled = !busy,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
        ) {
            MicrosoftBrandIcon(Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text("使用 Microsoft 登录", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun ProfileSwitcherCard(
    profile: ResolvedCloudProfile,
    avatars: Map<String, android.graphics.Bitmap>,
    status: CloudSyncStatus,
    inventory: CloudSyncInventory,
    busy: Boolean,
    isDark: Boolean,
    primaryText: Color,
    secondaryText: Color,
    accentText: Color,
    onSelectProfile: (String) -> Unit,
    onBindProvider: (String) -> Unit,
    onUnlinkProvider: (String) -> Unit
) {
    val activeAvatar = avatars[profile.displayProvider]
    val pillText = when {
        status.error != null -> "待重试"
        status.pausedByUser -> "已暂停"
        status.syncing -> "自动同步中"
        inventory.totalPendingRecords > 0 -> "待同步 ${inventory.totalPendingRecords}"
        else -> "已自动同步"
    }
    val pillBg = when {
        status.error != null -> MaterialTheme.colorScheme.errorContainer
        status.pausedByUser -> if (isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f)
        else -> MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.24f else 0.14f)
    }
    val pillFg = when {
        status.error != null -> MaterialTheme.colorScheme.onErrorContainer
        status.pausedByUser -> secondaryText
        else -> accentText
    }

    LiquidGlassBox(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 24.dp,
        widgetSize = GlassWidgetSize.BIG,
        sceneType = GlassSceneType.GENERAL,
        interactive = false,
        skipRenderLayer = true,
        shadowElevation = 6.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                CloudProfileAvatar(
                    avatar = activeAvatar,
                    displayName = profile.displayName,
                    provider = profile.displayProvider,
                    size = 64.dp,
                    showProviderBadge = true
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = profile.displayName,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = primaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ProviderBrandIcon(profile.displayProvider, Modifier.size(15.dp))
                        Text(
                            text = "个人资料来自 ${cloudProviderDisplayName(profile.displayProvider)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = secondaryText
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = pillBg
                ) {
                    Text(
                        text = pillText,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = pillFg,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "个人资料与账号绑定",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = primaryText
                )
                Text(
                    text = "两种登录方式共用同一份云同步数据，可随时自由选择使用 Google 或 Microsoft 的头像与昵称。",
                    style = MaterialTheme.typography.bodySmall,
                    color = secondaryText
                )
                listOf("google", "microsoft").forEach { providerId ->
                    val linked = providerId in profile.linked
                    val selected = profile.displayProvider == providerId
                    val itemProfile = profile.availableProfiles[providerId]
                    val itemAvatar = avatars[providerId]
                    val itemName = itemProfile?.name?.takeIf { it.isNotBlank() }
                        ?: if (linked) "${cloudProviderDisplayName(providerId)} 账号" else "未绑定"
                    val rowBg = if (selected) {
                        MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.20f else 0.10f)
                    } else {
                        if (isDark) Color.White.copy(alpha = 0.05f) else Color.Black.copy(alpha = 0.03f)
                    }
                    val border = if (selected) {
                        BorderStroke(1.dp, accentText.copy(alpha = 0.65f))
                    } else {
                        BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    }

                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .then(
                                if (linked && !selected && !busy) {
                                    Modifier.clickable { onSelectProfile(providerId) }
                                } else Modifier
                            ),
                        shape = RoundedCornerShape(16.dp),
                        color = rowBg,
                        border = border
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                ProviderBrandIcon(providerId, Modifier.size(20.dp))
                                if (linked) {
                                    CloudProfileAvatar(
                                        avatar = itemAvatar,
                                        displayName = itemName,
                                        provider = providerId,
                                        size = 32.dp
                                    )
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = cloudProviderDisplayName(providerId),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = primaryText
                                    )
                                    Text(
                                        text = if (linked) itemName else "绑定后可用作登录入口及个人资料来源",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = secondaryText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                when {
                                    selected -> {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.CheckCircle,
                                                contentDescription = "当前使用",
                                                tint = accentText,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Text(
                                                text = "当前资料",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = accentText
                                            )
                                        }
                                    }
                                    linked -> {
                                        Text(
                                            text = "使用此资料",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = accentText
                                        )
                                    }
                                    else -> {
                                        GlassCapsuleButton(
                                            text = "绑定",
                                            onClick = { onBindProvider(providerId) },
                                            filled = false,
                                            enabled = !busy,
                                            height = 32.dp
                                        )
                                    }
                                }
                            }
                            if (linked && profile.linked.size >= 2) {
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = if (selected) "当前展示此身份资料" else "已绑定，可作为备用登录入口",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = secondaryText
                                    )
                                    Text(
                                        text = "解除绑定",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.error.copy(alpha = if (!busy) 1f else 0.45f),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable(enabled = !busy) { onUnlinkProvider(providerId) }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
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
private fun SyncInventorySection(
    status: CloudSyncStatus,
    inventory: CloudSyncInventory,
    vaultState: CloudVaultSyncState,
    filter: InventoryFilter,
    expandedCategories: MutableMap<String, Boolean>,
    busy: Boolean,
    isDark: Boolean,
    primaryText: Color,
    secondaryText: Color,
    accentText: Color,
    onFilterChange: (InventoryFilter) -> Unit,
    onToggleAutoSync: (Boolean) -> Unit,
    onRetrySync: () -> Unit,
    onShowConflicts: () -> Unit,
    onOpenLegacyMigration: () -> Unit,
    onOpenResetVault: () -> Unit
) {
    val lastSyncLabel = status.lastSync.takeIf { it > 0 }?.let {
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it))
    }

    GlassSectionCard(
        title = "自动同步与数据明细",
        contentPadding = PaddingValues(16.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = if (status.pausedByUser) "自动同步已暂停" else "自动同步已开启",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = primaryText
                    )
                    val timeHint = if (lastSyncLabel != null) "最近同步 $lastSyncLabel" else "数据变更后将在后台自动同步"
                    Text(
                        text = "$timeHint · 已同步 ${inventory.totalSyncedRecords} · 待同步 ${inventory.totalPendingRecords} · 仅本机 ${inventory.totalLocalOnlyRecords}",
                        style = MaterialTheme.typography.bodySmall,
                        color = secondaryText
                    )
                }
                Switch(
                    checked = !status.pausedByUser,
                    onCheckedChange = onToggleAutoSync,
                    enabled = !busy
                )
            }

            if (status.error != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.error.copy(alpha = 0.12f))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = status.error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onRetrySync, enabled = !busy) {
                        Text("重试")
                    }
                }
            }

            if (status.conflicts > 0) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(enabled = !busy, onClick = onShowConflicts),
                    shape = RoundedCornerShape(14.dp),
                    color = NovelColors.Amber.copy(alpha = if (isDark) 0.18f else 0.14f)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(Icons.Rounded.WarningAmber, null, tint = NovelColors.Amber, modifier = Modifier.size(18.dp))
                        Text(
                            text = "发现 ${status.conflicts} 份多端并发编辑保留的冲突副本，点击查看",
                            style = MaterialTheme.typography.bodySmall,
                            color = primaryText,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                InventoryFilter.entries.forEach { option ->
                    GlassFilterPill(
                        label = option.label,
                        selected = filter == option,
                        onClick = { onFilterChange(option) }
                    )
                }
            }

            val visibleSynced = inventory.syncedCategories.filter { cat ->
                when (filter) {
                    InventoryFilter.ALL -> true
                    InventoryFilter.SYNCED -> cat.state == SyncItemState.SYNCED
                    InventoryFilter.PENDING -> cat.state == SyncItemState.PENDING ||
                        cat.state == SyncItemState.SYNCING ||
                        cat.state == SyncItemState.NEEDS_ACTION
                    InventoryFilter.LOCAL_ONLY -> false
                }
            }

            val visibleLocal = inventory.localOnlyCategories.filter {
                filter == InventoryFilter.ALL || filter == InventoryFilter.LOCAL_ONLY
            }

            if (visibleSynced.isNotEmpty()) {
                Text(
                    text = "自动云同步项目",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = accentText
                )
                visibleSynced.forEach { category ->
                    InventoryCategoryRow(
                        category = category,
                        expanded = expandedCategories[category.id] == true,
                        onToggleExpand = {
                            expandedCategories[category.id] = !(expandedCategories[category.id] ?: false)
                        },
                        isDark = isDark,
                        primaryText = primaryText,
                        secondaryText = secondaryText,
                        accentText = accentText,
                        extraContent = if (category.id == "vault" && vaultState == CloudVaultSyncState.LEGACY_PASSPHRASE_REQUIRED) {
                            {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    GlassCapsuleButton(
                                        text = "输入旧口令迁移",
                                        onClick = onOpenLegacyMigration,
                                        filled = true,
                                        enabled = !busy,
                                        height = 34.dp
                                    )
                                    GlassCapsuleButton(
                                        text = "用本机配置重建",
                                        onClick = onOpenResetVault,
                                        filled = false,
                                        enabled = !busy,
                                        height = 34.dp
                                    )
                                }
                            }
                        } else null
                    )
                }
            } else if (filter == InventoryFilter.PENDING) {
                Text(
                    text = "太棒了！当前所有可同步数据均已自动同步完成，没有等待上传的条目。",
                    style = MaterialTheme.typography.bodySmall,
                    color = secondaryText,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
            }

            if (visibleLocal.isNotEmpty()) {
                if (visibleSynced.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                }
                Text(
                    text = "仅保存在本机（未同步）",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = secondaryText
                )
                visibleLocal.forEach { category ->
                    InventoryCategoryRow(
                        category = category,
                        expanded = expandedCategories[category.id] == true,
                        onToggleExpand = {
                            expandedCategories[category.id] = !(expandedCategories[category.id] ?: false)
                        },
                        isDark = isDark,
                        primaryText = primaryText,
                        secondaryText = secondaryText,
                        accentText = accentText
                    )
                }
            }
        }
    }
}

@Composable
private fun InventoryCategoryRow(
    category: SyncCategorySummary,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    isDark: Boolean,
    primaryText: Color,
    secondaryText: Color,
    accentText: Color,
    extraContent: (@Composable () -> Unit)? = null
) {
    val hasDetails = category.bookDetails.isNotEmpty()
    val containerColor = if (isDark) Color.White.copy(alpha = 0.04f) else Color.Black.copy(alpha = 0.03f)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .then(if (hasDetails) Modifier.clickable(onClick = onToggleExpand) else Modifier),
        shape = RoundedCornerShape(16.dp),
        color = containerColor
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = categoryIcon(category.id),
                    contentDescription = null,
                    tint = if (category.state == SyncItemState.LOCAL_ONLY) secondaryText else accentText,
                    modifier = Modifier.size(20.dp)
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = category.title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = primaryText
                    )
                    Text(
                        text = category.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = secondaryText
                    )
                }
                SyncStatusChip(category, isDark, secondaryText, accentText)
                if (hasDetails) {
                    Icon(
                        imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = if (expanded) "收起明细" else "查看明细",
                        tint = secondaryText,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            extraContent?.invoke()

            AnimatedVisibility(visible = expanded && hasDetails) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                    category.bookDetails.forEach { detail ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = "${detail.title}（${detail.sourceLabel}）",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                    color = primaryText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = detail.detailText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = secondaryText
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = when (detail.state) {
                                    SyncItemState.SYNCED -> "已同步"
                                    SyncItemState.PENDING -> "待同步"
                                    SyncItemState.SYNCING -> "同步中"
                                    SyncItemState.NEEDS_ACTION -> "需处理"
                                    SyncItemState.LOCAL_ONLY -> "仅本机"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = when (detail.state) {
                                    SyncItemState.SYNCED -> NovelColors.Mint
                                    SyncItemState.PENDING, SyncItemState.SYNCING -> accentText
                                    SyncItemState.NEEDS_ACTION -> MaterialTheme.colorScheme.error
                                    SyncItemState.LOCAL_ONLY -> secondaryText
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncStatusChip(
    category: SyncCategorySummary,
    isDark: Boolean,
    secondaryText: Color,
    accentText: Color
) {
    val (label, bg, fg) = when (category.state) {
        SyncItemState.SYNCED -> Triple(
            if (category.totalCount > 0) "已同步 ${category.syncedCount}" else "已就绪",
            NovelColors.Mint.copy(alpha = if (isDark) 0.18f else 0.14f),
            if (isDark) NovelColors.Mint else Color(0xFF008780)
        )
        SyncItemState.PENDING -> Triple(
            "待同步 ${category.pendingCount}",
            accentText.copy(alpha = if (isDark) 0.22f else 0.14f),
            accentText
        )
        SyncItemState.SYNCING -> Triple(
            "同步中",
            accentText.copy(alpha = if (isDark) 0.22f else 0.14f),
            accentText
        )
        SyncItemState.NEEDS_ACTION -> Triple(
            "需处理",
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer
        )
        SyncItemState.LOCAL_ONLY -> Triple(
            if (category.totalCount > 0) "仅本机 ${category.totalCount}" else "仅本机",
            if (isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f),
            secondaryText
        )
    }

    Surface(shape = RoundedCornerShape(999.dp), color = bg) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun ScopeBulletRow(
    icon: ImageVector,
    title: String,
    detail: String,
    primaryText: Color,
    secondaryText: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = primaryText)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = secondaryText)
        }
    }
}

private fun categoryIcon(id: String): ImageVector = when (id) {
    "bookshelf" -> Icons.Rounded.LibraryBooks
    "progress" -> Icons.Rounded.Bookmarks
    "ai_chapters" -> Icons.Rounded.AutoAwesome
    "creation" -> Icons.Rounded.MenuBook
    "vault" -> Icons.Rounded.Key
    "prefs" -> Icons.Rounded.Tune
    "cached_chapters" -> Icons.Rounded.DownloadDone
    "local_books" -> Icons.Rounded.FolderOpen
    "sf_session" -> Icons.Rounded.PhoneAndroid
    else -> Icons.Rounded.Sync
}
