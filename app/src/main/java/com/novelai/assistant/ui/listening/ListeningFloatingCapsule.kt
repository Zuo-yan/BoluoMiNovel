package com.novelai.assistant.ui.listening

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.novelai.assistant.data.generation.BackgroundGenerationState
import com.novelai.assistant.data.generation.GenerationTaskStatus
import com.novelai.assistant.ui.components.AdaptiveGlassDialog
import com.novelai.assistant.ui.components.AdaptiveNavigationType
import com.novelai.assistant.ui.components.GlassBackdropPolicy
import com.novelai.assistant.ui.components.GlassCapsuleButton
import com.novelai.assistant.ui.components.GlassSceneType
import com.novelai.assistant.ui.components.GlassWidgetSize
import com.novelai.assistant.ui.components.LiquidGlassBox
import com.novelai.assistant.ui.components.LocalAdaptiveMetrics
import com.novelai.assistant.ui.components.LocalGlassHazeState
import com.novelai.assistant.ui.components.bottomBarContentPadding
import com.novelai.assistant.ui.components.navigationRailContentStartPadding
import com.novelai.assistant.ui.theme.NovelColors
import dev.chrisbanes.haze.HazeState
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * App 内贴边吸附统一「灵动单胶囊」：
 * 1. 同屏永远只存在 1 个胶囊：自动承载 听书 / 后台 AI 续写生成 / 两者并行双态；
 * 2. 支持手指任意拖动，松手自动物理回弹吸附至可用区域最近侧边缘（避让平板 Navigation Rail 与手机底栏）；
 * 3. 位置跨启动持久化；双态并行时点击胶囊弹出轻量卡片，一键进入听书或返回草稿。
 */
@Composable
fun ListeningFloatingCapsule(
    isVisible: Boolean,
    paused: Boolean,
    bookTitle: String,
    chapterTitle: String,
    positionFrac: Pair<Float, Float>,
    onTogglePlayPause: () -> Unit,
    onSavePosition: (xFrac: Float, yFrac: Float) -> Unit,
    onOpenListening: () -> Unit,
    modifier: Modifier = Modifier,
    showTts: Boolean = isVisible,
    generationState: BackgroundGenerationState? = null,
    onOpenGeneration: (BackgroundGenerationState) -> Unit = {},
    onStopGeneration: () -> Unit = {},
    onDismissGeneration: () -> Unit = {},
    hazeState: HazeState? = LocalGlassHazeState.current,
    railVisible: Boolean = LocalAdaptiveMetrics.current.navigationType == AdaptiveNavigationType.NAVIGATION_RAIL,
    bottomDockVisible: Boolean = LocalAdaptiveMetrics.current.navigationType == AdaptiveNavigationType.BOTTOM_BAR
) {
    val adaptive = LocalAdaptiveMetrics.current
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f

    val activeGen = generationState?.takeIf { it.hasDisplayableState }
    val showGen = activeGen != null
    val isDualMode = showTts && showGen

    var showDualSheet by remember { mutableStateOf(false) }
    LaunchedEffect(isDualMode) {
        if (!isDualMode) showDualSheet = false
    }

    val pulseAlpha by rememberInfiniteTransition(label = "genPulse").animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850),
            repeatMode = RepeatMode.Reverse
        ),
        label = "genPulseAlpha"
    )

    val primaryInk = if (isDark) NovelColors.GlassOnDarkText else NovelColors.GlassOnLightText
    val secondaryInk = if (isDark) Color(0xFFBEBECA) else Color(0xFF5B5B66)
    val accentInk = MaterialTheme.colorScheme.primary

    val railStartClearanceDp = if (railVisible) navigationRailContentStartPadding() else 0.dp
    val statusTopDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottomDp = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottomClearanceDp = if (bottomDockVisible) {
        bottomBarContentPadding(extra = 12.dp)
    } else {
        navBottomDp + 16.dp
    }

    AnimatedVisibility(
        visible = isVisible && (showTts || showGen),
        enter = fadeIn(spring(stiffness = Spring.StiffnessMediumLow)) + scaleIn(spring(stiffness = Spring.StiffnessMediumLow)),
        exit = fadeOut() + scaleOut()
    ) {
        BoxWithConstraints(modifier = modifier.fillMaxSize()) {
            val screenWidthPx = with(density) { maxWidth.toPx() }
            val screenHeightPx = with(density) { maxHeight.toPx() }

            val capsuleWidthDp = when {
                isDualMode -> 228.dp
                showGen -> 208.dp
                else -> 192.dp
            }
            val capsuleHeightDp = if (isDualMode) 56.dp else 52.dp
            val capsuleWidthPx = with(density) { capsuleWidthDp.toPx() }
            val capsuleHeightPx = with(density) { capsuleHeightDp.toPx() }

            val marginPx = with(density) { 12.dp.toPx() }
            val railClearancePx = with(density) { railStartClearanceDp.toPx() }
            val minTopPx = with(density) { maxOf(statusTopDp + 12.dp, 52.dp).toPx() }
            val bottomClearancePx = with(density) { bottomClearanceDp.toPx() }
            val bounds = computeCapsuleBounds(
                screenWidthPx = screenWidthPx,
                screenHeightPx = screenHeightPx,
                capsuleWidthPx = capsuleWidthPx,
                capsuleHeightPx = capsuleHeightPx,
                marginPx = marginPx,
                railClearancePx = railClearancePx,
                minTopPx = minTopPx,
                bottomClearancePx = bottomClearancePx
            )
            val minXPx = bounds.minX
            val maxXPx = bounds.maxX
            val minYPx = bounds.minY
            val maxYPx = bounds.maxY

            var isDragging by remember { mutableStateOf(false) }
            var pendingSaveTarget by remember { mutableStateOf<Pair<Float, Float>?>(null) }
            var awaitingIntermediateBeforeTarget by remember { mutableStateOf(false) }
            val initialOffset = remember {
                offsetForCapsuleFraction(
                    xFrac = positionFrac.first,
                    yFrac = positionFrac.second,
                    minX = minXPx,
                    maxX = maxXPx,
                    minY = minYPx,
                    maxY = maxYPx
                )
            }
            var offsetX by remember { mutableFloatStateOf(initialOffset.x) }
            var offsetY by remember { mutableFloatStateOf(initialOffset.y) }

            // 兜底超时清理：防止 DataStore 合并/丢弃回写时 pendingSaveTarget 与中间态标记长期滞留
            LaunchedEffect(pendingSaveTarget, awaitingIntermediateBeforeTarget) {
                if (pendingSaveTarget != null) {
                    delay(1500)
                    pendingSaveTarget = null
                    awaitingIntermediateBeforeTarget = false
                }
            }

            // 监听持久化坐标与屏幕/导航轨避让边界变化；仅当跨过预期中间态且容差匹配时才清除 pendingSaveTarget
            LaunchedEffect(
                positionFrac,
                minXPx,
                maxXPx,
                minYPx,
                maxYPx,
                isDragging,
                pendingSaveTarget,
                awaitingIntermediateBeforeTarget
            ) {
                if (!isDragging) {
                    val state = resolveEffectiveCapsuleFraction(
                        positionFrac = positionFrac,
                        pendingSaveTarget = pendingSaveTarget,
                        awaitingIntermediateBeforeTarget = awaitingIntermediateBeforeTarget
                    )
                    if (state.nextPendingTarget != pendingSaveTarget) {
                        pendingSaveTarget = state.nextPendingTarget
                    }
                    if (state.nextAwaitingIntermediate != awaitingIntermediateBeforeTarget) {
                        awaitingIntermediateBeforeTarget = state.nextAwaitingIntermediate
                    }
                    val resolved = offsetForCapsuleFraction(
                        xFrac = state.effectiveFrac.first,
                        yFrac = state.effectiveFrac.second,
                        minX = minXPx,
                        maxX = maxXPx,
                        minY = minYPx,
                        maxY = maxYPx
                    )
                    offsetX = resolved.x
                    offsetY = resolved.y
                }
            }

            val animatedX by animateFloatAsState(
                targetValue = offsetX,
                animationSpec = if (isDragging) {
                    spring(dampingRatio = 0.92f, stiffness = 1400f)
                } else {
                    spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessMediumLow)
                },
                label = "capsuleX"
            )
            val animatedY by animateFloatAsState(
                targetValue = offsetY,
                animationSpec = if (isDragging) {
                    spring(dampingRatio = 0.92f, stiffness = 1400f)
                } else {
                    spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMedium)
                },
                label = "capsuleY"
            )
            val dragScale by animateFloatAsState(
                targetValue = if (isDragging) 1.05f else 1f,
                animationSpec = spring(dampingRatio = 0.65f, stiffness = 500f),
                label = "capsuleDragScale"
            )

            val rimBrush = if (isDark) {
                Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = if (isDragging) 0.44f else 0.26f),
                        accentInk.copy(alpha = if (isDragging) 0.24f else 0.14f),
                        Color.White.copy(alpha = 0.15f)
                    )
                )
            } else {
                Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = 0.95f),
                        accentInk.copy(alpha = if (isDragging) 0.36f else 0.20f),
                        Color.White.copy(alpha = 0.62f)
                    )
                )
            }
            val capsuleShape = RoundedCornerShape(if (isDualMode) 28.dp else 26.dp)
            val capsuleInteractionSource = remember { MutableInteractionSource() }

            // 用 rememberUpdatedState 持有动态边界与回调，确保外层 pointerInput(Unit) 永不重启或被内部分支销毁
            val currentMinX by rememberUpdatedState(minXPx)
            val currentMaxX by rememberUpdatedState(maxXPx)
            val currentMinY by rememberUpdatedState(minYPx)
            val currentMaxY by rememberUpdatedState(maxYPx)
            val currentCapsuleWidth by rememberUpdatedState(capsuleWidthPx)
            val currentPositionFrac by rememberUpdatedState(positionFrac)
            val currentAnimatedX by rememberUpdatedState(animatedX)
            val currentAnimatedY by rememberUpdatedState(animatedY)
            val currentOnSavePosition by rememberUpdatedState(onSavePosition)
            val currentIsDualMode by rememberUpdatedState(isDualMode)
            val currentActiveGen by rememberUpdatedState(activeGen)
            val currentShowTts by rememberUpdatedState(showTts)
            val currentOnOpenListening by rememberUpdatedState(onOpenListening)
            val currentOnOpenGeneration by rememberUpdatedState(onOpenGeneration)
            val currentHaptics by rememberUpdatedState(haptics)

            // 稳定宿主 Box 承担位置、缩放、拖动与点击手势；内部 LiquidGlassBox 保持固定 backdropPolicy，
            // 避免拖动时销毁重建 HnVisualEffectLayout 导致手势协程中断或画面闪烁。
            Box(
                modifier = Modifier
                    .offset { IntOffset(animatedX.roundToInt(), animatedY.roundToInt()) }
                    .width(capsuleWidthDp)
                    .height(capsuleHeightDp)
                    .clickable(
                        interactionSource = capsuleInteractionSource,
                        indication = null
                    ) {
                        currentHaptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val gen = currentActiveGen
                        when {
                            currentIsDualMode -> showDualSheet = true
                            gen != null && !currentShowTts -> currentOnOpenGeneration(gen)
                            else -> currentOnOpenListening()
                        }
                    }
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = {
                                isDragging = true
                                val startClamped = clampCapsuleOffset(
                                    x = currentAnimatedX,
                                    y = currentAnimatedY,
                                    minX = currentMinX,
                                    maxX = currentMaxX,
                                    minY = currentMinY,
                                    maxY = currentMaxY
                                )
                                offsetX = startClamped.x
                                offsetY = startClamped.y
                                currentHaptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                val next = clampCapsuleOffset(
                                    x = offsetX + dragAmount.x,
                                    y = offsetY + dragAmount.y,
                                    minX = currentMinX,
                                    maxX = currentMaxX,
                                    minY = currentMinY,
                                    maxY = currentMaxY
                                )
                                offsetX = next.x
                                offsetY = next.y
                            },
                            onDragEnd = {
                                val fallbackFrac = resolveDragEndFallbackFraction(
                                    pendingSaveTarget = pendingSaveTarget,
                                    confirmedPositionFrac = currentPositionFrac
                                )
                                val resolved = resolveCapsuleDragEnd(
                                    x = offsetX,
                                    y = offsetY,
                                    minX = currentMinX,
                                    maxX = currentMaxX,
                                    minY = currentMinY,
                                    maxY = currentMaxY,
                                    capsuleWidth = currentCapsuleWidth,
                                    fallbackXFrac = fallbackFrac.first,
                                    fallbackYFrac = fallbackFrac.second
                                )
                                val newTarget = resolved.xFrac to resolved.yFrac
                                awaitingIntermediateBeforeTarget = shouldAwaitIntermediateBeforeTarget(
                                    previousPendingTarget = pendingSaveTarget,
                                    newTarget = newTarget,
                                    confirmedPositionFrac = currentPositionFrac
                                )
                                pendingSaveTarget = newTarget
                                isDragging = false
                                offsetX = resolved.targetX
                                offsetY = resolved.targetY
                                currentHaptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                currentOnSavePosition(resolved.xFrac, resolved.yFrac)
                            },
                            onDragCancel = {
                                val restoreFrac = resolveDragEndFallbackFraction(
                                    pendingSaveTarget = pendingSaveTarget,
                                    confirmedPositionFrac = currentPositionFrac
                                )
                                isDragging = false
                                val restored = offsetForCapsuleFraction(
                                    xFrac = restoreFrac.first,
                                    yFrac = restoreFrac.second,
                                    minX = currentMinX,
                                    maxX = currentMaxX,
                                    minY = currentMinY,
                                    maxY = currentMaxY
                                )
                                offsetX = restored.x
                                offsetY = restored.y
                            }
                        )
                    }
                    .graphicsLayer {
                        scaleX = dragScale
                        scaleY = dragScale
                    }
            ) {
                LiquidGlassBox(
                    modifier = Modifier.fillMaxSize(),
                    state = hazeState,
                    cornerRadius = if (isDualMode) 28.dp else 26.dp,
                    shape = capsuleShape,
                    widgetSize = GlassWidgetSize.SMALL,
                    sceneType = GlassSceneType.IMMERSIVE,
                    interactive = true,
                    transparencyLevel = 0.96f,
                    showShadow = false,
                    tint = if (isDark) {
                        Color(0xFF181A24).copy(alpha = 0.24f)
                    } else {
                        Color(0xFFF6F7FB).copy(alpha = 0.30f)
                    },
                    shadowElevation = 0.dp,
                    borderWidth = 0.dp,
                    blurRadius = 20.dp,
                    isDarkBackdrop = isDark,
                    backdropPolicy = GlassBackdropPolicy.AUTO
                ) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .background(
                                color = if (isDragging) {
                                    Color.White.copy(alpha = if (isDark) 0.08f else 0.16f)
                                } else {
                                    Color.Transparent
                                },
                                shape = capsuleShape
                            )
                            .border(
                                width = if (isDragging) 1.25.dp else 0.8.dp,
                                brush = rimBrush,
                                shape = capsuleShape
                            )
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 8.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val badgeIcon = when {
                            showTts -> Icons.Rounded.Headphones
                            activeGen?.status == GenerationTaskStatus.COMPLETED -> Icons.Rounded.CheckCircle
                            activeGen?.status == GenerationTaskStatus.FAILED -> Icons.Rounded.ErrorOutline
                            else -> Icons.Rounded.AutoAwesome
                        }
                        val badgeTint = when {
                            !showTts && activeGen?.status == GenerationTaskStatus.FAILED -> MaterialTheme.colorScheme.error
                            !showTts && activeGen?.isRunning == true -> accentInk.copy(alpha = pulseAlpha)
                            else -> accentInk
                        }

                        // 左侧图标徽章（双态运行时角落叠加脉冲指示点）
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(accentInk.copy(alpha = if (isDark) 0.22f else 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                badgeIcon,
                                contentDescription = null,
                                tint = badgeTint,
                                modifier = Modifier.size(18.dp)
                            )
                            if (isDualMode && activeGen != null) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(3.dp)
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (activeGen.isRunning) accentInk.copy(alpha = pulseAlpha)
                                            else if (activeGen.status == GenerationTaskStatus.FAILED) MaterialTheme.colorScheme.error
                                            else Color(0xFF34C759)
                                        )
                                )
                            }
                        }

                        Spacer(Modifier.width(8.dp))

                        if (isDualMode && activeGen != null) {
                            // 双态融合展示：上方听书，下方 AI 后台生成实时字数
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = (if (paused) "已暂停 · " else "") + bookTitle.ifBlank { "正在听书" },
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = primaryInk,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = formatGenerationHeadline(activeGen),
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                    color = if (activeGen.status == GenerationTaskStatus.FAILED) MaterialTheme.colorScheme.error else accentInk,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            // 双态右侧保留最常用的音频播控按钮；完整切换通过点击胶囊呼出浮层
                            IconButton(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onTogglePlayPause()
                                },
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                            ) {
                                Icon(
                                    imageVector = if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                    contentDescription = if (paused) "继续" else "暂停",
                                    tint = accentInk,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        } else if (!showTts && activeGen != null) {
                            // 仅 AI 生成展示
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = formatGenerationHeadline(activeGen),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = primaryInk,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = when {
                                        activeGen.status == GenerationTaskStatus.FAILED && activeGen.hasDraft ->
                                            "生成中断 · 点此断点续写"
                                        activeGen.status == GenerationTaskStatus.FAILED && !activeGen.error.isNullOrBlank() ->
                                            activeGen.error
                                        else ->
                                            "《${activeGen.bookTitle}》· 点此回看"
                                    },
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                    color = if (activeGen.status == GenerationTaskStatus.FAILED) MaterialTheme.colorScheme.error else secondaryInk,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            IconButton(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    if (activeGen.isRunning) onStopGeneration() else onDismissGeneration()
                                },
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                            ) {
                                Icon(
                                    imageVector = if (activeGen.isRunning) Icons.Rounded.Stop else Icons.Rounded.Close,
                                    contentDescription = if (activeGen.isRunning) "停止生成" else "关闭悬浮提示",
                                    tint = if (activeGen.isRunning) accentInk else secondaryInk,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        } else {
                            // 仅听书展示（保持原有体验）
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = bookTitle.ifBlank { "正在听书" },
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = primaryInk,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (paused) "已暂停" else chapterTitle.ifBlank { "正在朗读" },
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                    color = if (paused) secondaryInk else accentInk,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            IconButton(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onTogglePlayPause()
                                },
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                            ) {
                                Icon(
                                    imageVector = if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                    contentDescription = if (paused) "继续" else "暂停",
                                    tint = accentInk,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDualSheet && showTts && activeGen != null) {
        AdaptiveGlassDialog(
            onDismissRequest = { showDualSheet = false },
            maxWidth = adaptive.maxDialogSheetWidth
        ) {
            Text(
                "后台并行任务",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(12.dp))
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 1. 听书控制行
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Rounded.Headphones, contentDescription = null, tint = accentInk)
                    Column(Modifier.weight(1f)) {
                        Text(
                            bookTitle.ifBlank { "正在听书" },
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            if (paused) "已暂停 · ${chapterTitle.ifBlank { "听书" }}" else chapterTitle.ifBlank { "正在朗读" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = onTogglePlayPause) {
                        Icon(
                            if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                            contentDescription = if (paused) "继续" else "暂停",
                            tint = accentInk
                        )
                    }
                    GlassCapsuleButton(
                        text = "听书",
                        onClick = {
                            showDualSheet = false
                            onOpenListening()
                        },
                        filled = false
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                // 2. AI 后台生成行
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = accentInk)
                    Column(Modifier.weight(1f)) {
                        Text(
                            formatGenerationHeadline(activeGen),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            if (activeGen.status == GenerationTaskStatus.FAILED && activeGen.hasDraft) {
                                "生成中断 · 点此断点续写"
                            } else {
                                "《${activeGen.bookTitle}》 · ${activeGen.modelLabel}"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = {
                            if (activeGen.isRunning) {
                                onStopGeneration()
                            } else {
                                onDismissGeneration()
                                showDualSheet = false
                            }
                        }
                    ) {
                        Icon(
                            if (activeGen.isRunning) Icons.Rounded.Stop else Icons.Rounded.Close,
                            contentDescription = if (activeGen.isRunning) "停止生成" else "移除提示",
                            tint = secondaryInk
                        )
                    }
                    GlassCapsuleButton(
                        text = "查看",
                        onClick = {
                            showDualSheet = false
                            onOpenGeneration(activeGen)
                        },
                        filled = true
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { showDualSheet = false }) { Text("收起") }
            }
        }
    }
}

internal data class CapsuleBounds(
    val minX: Float,
    val maxX: Float,
    val minY: Float,
    val maxY: Float
)

internal data class CapsuleOffset(
    val x: Float,
    val y: Float
)

internal data class CapsuleDragEndResolution(
    val targetX: Float,
    val targetY: Float,
    val xFrac: Float,
    val yFrac: Float,
    val snappedLeft: Boolean
)

/**
 * 计算悬浮胶囊在屏幕安全区与 Navigation Rail / 底栏避让后的可移动边界。
 * 在超窄屏或超矮分屏下保证 `maxX >= minX`、`maxY >= minY`，防止后续夹紧崩溃。
 */
internal fun computeCapsuleBounds(
    screenWidthPx: Float,
    screenHeightPx: Float,
    capsuleWidthPx: Float,
    capsuleHeightPx: Float,
    marginPx: Float,
    railClearancePx: Float,
    minTopPx: Float,
    bottomClearancePx: Float
): CapsuleBounds {
    val safeMargin = if (marginPx.isFinite()) marginPx.coerceAtLeast(0f) else 0f
    val safeRail = if (railClearancePx.isFinite()) railClearancePx.coerceAtLeast(0f) else 0f
    val safeBottom = if (bottomClearancePx.isFinite()) bottomClearancePx.coerceAtLeast(0f) else 0f
    val rightEdgeFallback = (screenWidthPx - capsuleWidthPx - safeMargin).coerceAtLeast(safeMargin)
    val minX = (safeRail + safeMargin).coerceAtMost(rightEdgeFallback)
    val maxX = (screenWidthPx - capsuleWidthPx - safeMargin).coerceAtLeast(minX)
    val minY = if (minTopPx.isFinite()) minTopPx.coerceAtLeast(0f) else 0f
    val maxY = (screenHeightPx - capsuleHeightPx - safeBottom).coerceAtLeast(minY)
    return CapsuleBounds(minX = minX, maxX = maxX, minY = minY, maxY = maxY)
}

/**
 * 将胶囊像素坐标安全夹紧在 `[minX, maxX]` 与 `[minY, maxY]` 内，兼容倒置边界与非有限浮点输入。
 */
internal fun clampCapsuleOffset(
    x: Float,
    y: Float,
    minX: Float,
    maxX: Float,
    minY: Float,
    maxY: Float
): CapsuleOffset {
    val safeMaxX = maxOf(minX, maxX)
    val safeMaxY = maxOf(minY, maxY)
    val safeX = if (x.isFinite()) x.coerceIn(minX, safeMaxX) else minX
    val safeY = if (y.isFinite()) y.coerceIn(minY, safeMaxY) else minY
    return CapsuleOffset(x = safeX, y = safeY)
}

/**
 * 将持久化的比例坐标 `(xFrac, yFrac)` 映射为当前屏幕边界内的像素坐标。
 */
internal fun offsetForCapsuleFraction(
    xFrac: Float,
    yFrac: Float,
    minX: Float,
    maxX: Float,
    minY: Float,
    maxY: Float
): CapsuleOffset {
    val safeMaxX = maxOf(minX, maxX)
    val safeMaxY = maxOf(minY, maxY)
    val safeXFrac = if (xFrac.isFinite()) xFrac.coerceIn(0f, 1f) else 1f
    val safeYFrac = if (yFrac.isFinite()) yFrac.coerceIn(0f, 1f) else 0f
    return clampCapsuleOffset(
        x = minX + (safeMaxX - minX) * safeXFrac,
        y = minY + (safeMaxY - minY) * safeYFrac,
        minX = minX,
        maxX = safeMaxX,
        minY = minY,
        maxY = safeMaxY
    )
}

/**
 * 计算拖拽松手后的最近侧吸边目标与归一化持久化比例 `(xFrac, yFrac)`。
 * 窄屏退化（`maxX <= minX`）或超矮退化（`maxY <= minY`）时在对应轴保留原比例 `fallbackXFrac` / `fallbackYFrac`。
 */
internal fun resolveCapsuleDragEnd(
    x: Float,
    y: Float,
    minX: Float,
    maxX: Float,
    minY: Float,
    maxY: Float,
    capsuleWidth: Float,
    fallbackXFrac: Float = 1f,
    fallbackYFrac: Float = 0f
): CapsuleDragEndResolution {
    val safeMaxX = maxOf(minX, maxX)
    val safeMaxY = maxOf(minY, maxY)
    val clamped = clampCapsuleOffset(x, y, minX, safeMaxX, minY, safeMaxY)
    val safeWidth = if (capsuleWidth.isFinite()) capsuleWidth.coerceAtLeast(0f) else 0f
    val safeFallbackXFrac = if (fallbackXFrac.isFinite()) fallbackXFrac.coerceIn(0f, 1f) else 1f
    val safeFallbackYFrac = if (fallbackYFrac.isFinite()) fallbackYFrac.coerceIn(0f, 1f) else 0f
    val canMoveHorizontally = safeMaxX > minX
    val availableCenterX = (minX + safeMaxX + safeWidth) / 2f
    val capsuleCenterX = clamped.x + safeWidth / 2f
    val snappedLeft = if (canMoveHorizontally) {
        capsuleCenterX < availableCenterX
    } else {
        safeFallbackXFrac < 0.5f
    }
    val targetX = if (canMoveHorizontally) {
        if (snappedLeft) minX else safeMaxX
    } else {
        minX
    }
    val xFrac = if (canMoveHorizontally) {
        if (snappedLeft) 0f else 1f
    } else {
        safeFallbackXFrac
    }
    val yRange = safeMaxY - minY
    val yFrac = if (yRange > 0f) {
        ((clamped.y - minY) / yRange).coerceIn(0f, 1f)
    } else {
        safeFallbackYFrac
    }
    return CapsuleDragEndResolution(
        targetX = targetX,
        targetY = clamped.y,
        xFrac = xFrac,
        yFrac = yFrac,
        snappedLeft = snappedLeft
    )
}

/**
 * 判断来自 DataStore 的持久化比例是否已在容差范围内匹配待确认的拖拽目标。
 */
internal fun isCapsuleFractionMatched(
    actual: Pair<Float, Float>,
    expected: Pair<Float, Float>,
    tolerance: Float = 1e-4f
): Boolean {
    if (!actual.first.isFinite() || !actual.second.isFinite() ||
        !expected.first.isFinite() || !expected.second.isFinite()
    ) {
        return false
    }
    return abs(actual.first - expected.first) <= tolerance &&
        abs(actual.second - expected.second) <= tolerance
}

internal data class EffectiveCapsuleFractionState(
    val effectiveFrac: Pair<Float, Float>,
    val nextPendingTarget: Pair<Float, Float>?,
    val nextAwaitingIntermediate: Boolean
)

/**
 * 判断 `A -> B -> A` 连续快速拖拽时，是否需先等待中间值 `B` 到达后再接受与 `A` 匹配的目标清除条件。
 */
internal fun shouldAwaitIntermediateBeforeTarget(
    previousPendingTarget: Pair<Float, Float>?,
    newTarget: Pair<Float, Float>,
    confirmedPositionFrac: Pair<Float, Float>,
    tolerance: Float = 1e-4f
): Boolean {
    if (previousPendingTarget == null) return false
    return !isCapsuleFractionMatched(previousPendingTarget, newTarget, tolerance) &&
        isCapsuleFractionMatched(confirmedPositionFrac, newTarget, tolerance)
}

/**
 * 解析当前生效的胶囊比例及下一状态下的 `pendingSaveTarget` / `awaitingIntermediateBeforeTarget`：
 * 连续快速拖拽时（含 `A -> B -> A` 回到原点），旧一笔异步回写不会提前清除最新目标。
 */
internal fun resolveEffectiveCapsuleFraction(
    positionFrac: Pair<Float, Float>,
    pendingSaveTarget: Pair<Float, Float>?,
    awaitingIntermediateBeforeTarget: Boolean = false,
    tolerance: Float = 1e-4f
): EffectiveCapsuleFractionState {
    if (pendingSaveTarget == null) {
        return EffectiveCapsuleFractionState(
            effectiveFrac = positionFrac,
            nextPendingTarget = null,
            nextAwaitingIntermediate = false
        )
    }
    val matched = isCapsuleFractionMatched(positionFrac, pendingSaveTarget, tolerance)
    if (awaitingIntermediateBeforeTarget) {
        return EffectiveCapsuleFractionState(
            effectiveFrac = pendingSaveTarget,
            nextPendingTarget = pendingSaveTarget,
            nextAwaitingIntermediate = matched
        )
    }
    return if (matched) {
        EffectiveCapsuleFractionState(
            effectiveFrac = positionFrac,
            nextPendingTarget = null,
            nextAwaitingIntermediate = false
        )
    } else {
        EffectiveCapsuleFractionState(
            effectiveFrac = pendingSaveTarget,
            nextPendingTarget = pendingSaveTarget,
            nextAwaitingIntermediate = false
        )
    }
}

/**
 * 连续拖拽场景下解析 `onDragEnd` 使用的退化轴回退比例：优先沿用尚未落盘的 `pendingSaveTarget`。
 */
internal fun resolveDragEndFallbackFraction(
    pendingSaveTarget: Pair<Float, Float>?,
    confirmedPositionFrac: Pair<Float, Float>
): Pair<Float, Float> = pendingSaveTarget ?: confirmedPositionFrac

private fun formatGenerationHeadline(gen: BackgroundGenerationState): String {
    return when (gen.status) {
        GenerationTaskStatus.RUNNING ->
            if (gen.text.isEmpty()) "AI 续写召回中…" else "AI 续写中 · ${gen.text.length}字"
        GenerationTaskStatus.COMPLETED -> "续写完成 · ${gen.text.length}字"
        GenerationTaskStatus.FAILED -> "续写中断 · ${gen.text.length}字"
        GenerationTaskStatus.CANCELLED -> "续写草稿 · ${gen.text.length}字"
    }
}
