// Copyright 2026, compose-miuix-ui contributors
// SPDX-License-Identifier: Apache-2.0

package dev.yunluo.zheguang.settings.liquid

// Adapted from Kyant0/AndroidLiquidGlass — https://github.com/Kyant0/AndroidLiquidGlass (Apache 2.0).

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.math.abs
import kotlin.math.sign
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 液态玻璃开关：与底栏/分段滑块同源交互与折射逻辑，松手时是干净的玻璃底座配白钮，按住或拖动时放大成透明透镜。 */
@Composable
internal fun LiquidToggle(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    surfaceColor: Color = MiuixTheme.colorScheme.surfaceContainer,
) {
    val isDark = isInDarkTheme()
    val blurActive = isRuntimeShaderSupported()
    val accentColor = MiuixTheme.colorScheme.primary
    val trackColor = if (isDark) Color(0xFF787880).copy(alpha = 0.36f) else Color(0xFF787878).copy(alpha = 0.22f)
    val interactive = enabled && onCheckedChange != null
    val currentChecked by rememberUpdatedState(checked)
    val currentOnChange by rememberUpdatedState(onCheckedChange)

    val density = LocalDensity.current
    val touchSlop = LocalViewConfiguration.current.touchSlop
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val dragWidth = with(density) { (TRACK_WIDTH - THUMB_SIZE - THUMB_PADDING * 2).toPx() }
    val trackWidthPx = with(density) { TRACK_WIDTH.toPx() }
    val rubberBandPx = with(density) { RUBBER_BAND_DP.toPx() }
    val animationScope = rememberCoroutineScope()

    val offsetAnimation = remember { Animatable(0f) }
    val panelOffset by remember(rubberBandPx, trackWidthPx) {
        derivedStateOf {
            if (trackWidthPx <= 0f) {
                0f
            } else {
                val fraction = (offsetAnimation.value / trackWidthPx).coerceIn(-1f, 1f)
                rubberBandPx * fraction.sign * EaseOut.transform(abs(fraction))
            }
        }
    }

    var didDrag by remember { mutableStateOf(false) }
    var cumulativeDragX by remember { mutableFloatStateOf(0f) }
    var startFraction by remember { mutableFloatStateOf(if (checked) 1f else 0f) }
    var fraction by remember { mutableFloatStateOf(if (checked) 1f else 0f) }

    val dampedDragAnimation = remember(animationScope, touchSlop, dragWidth, isLtr) {
        DampedDragAnimation(
            animationScope = animationScope,
            initialValue = fraction,
            valueRange = 0f..1f,
            visibilityThreshold = 0.001f,
            initialScale = 1f,
            pressedScale = 1.5f,
            onDragStarted = {
                didDrag = false
                cumulativeDragX = 0f
                startFraction = if (currentChecked) 1f else 0f
            },
            onDragStopped = {
                if (didDrag) {
                    fraction = if (targetValue >= 0.5f) 1f else 0f
                } else {
                    fraction = if (currentChecked) 0f else 1f
                }
                didDrag = false
                animationScope.launch {
                    offsetAnimation.animateTo(0f, spring(1f, 300f, 0.5f))
                }
                val next = fraction == 1f
                if (next != currentChecked) currentOnChange?.invoke(next)
            },
            onDragCancelled = {
                didDrag = false
                fraction = if (currentChecked) 1f else 0f
                updateValue(fraction)
                animationScope.launch {
                    offsetAnimation.animateTo(0f, spring(1f, 300f, 0.5f))
                }
            },
            onDrag = { _, dragAmount ->
                val rawDelta = dragAmount.x
                if (rawDelta == 0f) return@DampedDragAnimation
                cumulativeDragX += rawDelta
                if (!didDrag && abs(cumulativeDragX) > touchSlop) {
                    didDrag = true
                }
                if (didDrag) {
                    val excess = cumulativeDragX - cumulativeDragX.sign * touchSlop
                    val signedExcess = if (isLtr) excess else -excess
                    fraction = (startFraction + signedExcess / dragWidth).coerceIn(0f, 1f)
                    animationScope.launch {
                        offsetAnimation.snapTo(offsetAnimation.value + rawDelta)
                    }
                }
            },
        )
    }
    LaunchedEffect(dampedDragAnimation) {
        snapshotFlow { fraction }.collectLatest { dampedDragAnimation.updateValue(it) }
    }
    // 外部改了开关状态（或整行点击触发）时滑回对应位置并播一次透镜起伏
    LaunchedEffect(dampedDragAnimation, checked) {
        val target = if (checked) 1f else 0f
        if (target != fraction) {
            fraction = target
            dampedDragAnimation.animateToValue(target)
        }
    }

    val interactiveHighlight = remember(animationScope) {
        InteractiveHighlight(animationScope = animationScope)
    }

    val tilt = rememberTiltState(active = blurActive)
    val trackHighlight = rememberGravityRotatedHighlight(iosIndicatorSpecular, extraDegrees = -45f, tiltState = tilt)
    val thumbHighlight = rememberGravityRotatedHighlight(toggleHighlight, extraDegrees = 90f, tiltState = tilt)

    // 底层采样与合成层分开：轨道折射卡片底色，滑块透镜折射轨道与边缘底色
    val surfaceBackdrop = rememberLayerBackdrop()
    val trackBackdrop = rememberLayerBackdrop()

    Box(
        modifier = modifier
            .size(TRACK_WIDTH, TRACK_HEIGHT)
            .alpha(if (enabled) 1f else 0.5f)
            .semantics {
                role = Role.Switch
                stateDescription = if (checked) "开" else "关"
            }
            .then(
                if (interactive) {
                    // 消耗放在最外层：Inner(dampedDrag / interactiveHighlight) 先于 Main 读到事件，再截断防整行误触与列表抢滑
                    Modifier
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                down.consume()
                                do {
                                    val event = awaitPointerEvent()
                                    event.changes.forEach { it.consume() }
                                } while (event.changes.any { it.pressed })
                            }
                        }
                        .then(if (blurActive) interactiveHighlight.gestureModifier else Modifier)
                        .then(dampedDragAnimation.modifier)
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (blurActive) {
            Box(
                Modifier
                    .align(Alignment.Center)
                    .requiredSize(TRACK_WIDTH + SAMPLE_MARGIN * 2, TRACK_HEIGHT + SAMPLE_MARGIN * 2)
                    .clearAndSetSemantics {}
                    .alpha(0f)
                    .layerBackdrop(surfaceBackdrop)
                    .drawBehind { drawRect(surfaceColor) },
            )
            Box(
                Modifier
                    .align(Alignment.Center)
                    .requiredSize(TRACK_WIDTH + SAMPLE_MARGIN * 2, TRACK_HEIGHT + SAMPLE_MARGIN * 2)
                    .clearAndSetSemantics {}
                    .alpha(0f)
                    .layerBackdrop(trackBackdrop)
                    .graphicsLayer { translationX = panelOffset }
                    .drawBehind {
                        drawRect(surfaceColor)
                        val margin = SAMPLE_MARGIN.toPx()
                        val trackSize = Size(size.width - margin * 2, size.height - margin * 2)
                        drawRoundRect(
                            color = lerp(trackColor, accentColor, dampedDragAnimation.value),
                            topLeft = Offset(margin, margin),
                            size = trackSize,
                            cornerRadius = CornerRadius(trackSize.height / 2f),
                        )
                    },
            )
        }

        // 玻璃胶囊轨道：与底栏/分段滑块同款的边缘高光、触控亮斑与按压微胀
        Box(
            Modifier
                .matchParentSize()
                .graphicsLayer { translationX = panelOffset }
                .dropShadow(
                    shape = CircleShape,
                    shadow = Shadow(
                        radius = 6.dp,
                        color = Color.Black,
                        alpha = if (isDark) 0.18f else 0.08f,
                    ),
                )
                .then(
                    if (blurActive) {
                        Modifier
                            .drawBackdrop(
                                backdrop = surfaceBackdrop,
                                shape = { CircleShape },
                                effects = {
                                    downscaleFactor = 2
                                    val refraction = 6.dp.toPx()
                                    padding = maxOf(padding, refraction + 2.dp.toPx())
                                    vibrancy()
                                    blur(4.dp.toPx(), 4.dp.toPx())
                                    lens(
                                        refractionHeight = refraction,
                                        refractionAmount = refraction,
                                    )
                                },
                                highlight = { trackHighlight.value.copy(alpha = 0.65f) },
                                layerBlock = {
                                    val extent = size.width.coerceAtLeast(1f)
                                    val s = lerp(1f, 1f + 4.dp.toPx() / extent, dampedDragAnimation.pressProgress)
                                    scaleX = s
                                    scaleY = s
                                },
                                onDrawSurface = {
                                    val onTint = accentColor.copy(alpha = 0.88f)
                                    drawRect(lerp(trackColor, onTint, dampedDragAnimation.value))
                                },
                            )
                            .then(interactiveHighlight.modifier)
                    } else {
                        Modifier.background(lerp(trackColor, accentColor, dampedDragAnimation.value), CircleShape)
                    },
                ),
        )

        // 滑块圆钮：松手时纯白简洁、无多余畸变，按住时化作折射背后色彩与高光的液态玻璃透镜
        Box(
            Modifier
                .graphicsLayer {
                    val padding = THUMB_PADDING.toPx()
                    val progress = dampedDragAnimation.value
                    translationX = panelOffset + if (isLtr) {
                        lerp(padding, padding + dragWidth, progress)
                    } else {
                        lerp(-padding, -(padding + dragWidth), progress)
                    }
                }
                .dropShadow(
                    shape = CircleShape,
                    shadow = Shadow(
                        radius = 4.dp,
                        color = Color.Black,
                        alpha = if (isDark) 0.22f else 0.14f,
                    ),
                )
                .then(
                    if (blurActive) {
                        Modifier
                            .drawBackdrop(
                                backdrop = trackBackdrop,
                                shape = { CircleShape },
                                effects = {
                                    val progress = dampedDragAnimation.pressProgress
                                    padding = maxOf(padding, SAMPLE_MARGIN.toPx())
                                    lens(
                                        refractionHeight = (THUMB_SIZE.toPx() / 2f) * progress,
                                        refractionAmount = SAMPLE_MARGIN.toPx() * progress,
                                        depthEffect = true,
                                        chromaticAberration = 1.5f * progress,
                                    )
                                },
                                highlight = { thumbHighlight.value.copy(alpha = dampedDragAnimation.pressProgress) },
                                layerBlock = {
                                    scaleX = dampedDragAnimation.scaleX
                                    scaleY = dampedDragAnimation.scaleY
                                    val velocity = dampedDragAnimation.velocity / 25f
                                    scaleX /= 1f - (velocity * 0.75f).coerceIn(-0.2f, 0.2f)
                                    scaleY *= 1f - (velocity * 0.25f).coerceIn(-0.2f, 0.2f)
                                },
                                onDrawSurface = {
                                    val progress = dampedDragAnimation.pressProgress
                                    drawRect(Color.White.copy(alpha = lerp(1f, 0f, progress)))
                                },
                            )
                            .innerShadow(CircleShape) {
                                val progress = dampedDragAnimation.pressProgress
                                if (progress <= 0.01f) {
                                    null
                                } else {
                                    InnerShadow(radius = 4.dp * progress, alpha = progress)
                                }
                            }
                    } else {
                        Modifier.background(Color.White, CircleShape)
                    },
                )
                .size(THUMB_SIZE),
        )
    }
}

private val TRACK_WIDTH = 50.dp
private val TRACK_HEIGHT = 28.dp
private val THUMB_SIZE = 24.dp
private val THUMB_PADDING = 2.dp
private val RUBBER_BAND_DP = 3.dp

/** 采样层比轨道多出的一圈，容得下按住时放大的滑块。 */
private val SAMPLE_MARGIN = 14.dp

/** 滑块按住时的玻璃描边高光。 */
private val toggleHighlight = iosIndicatorSpecular.copy(width = 1.dp)
