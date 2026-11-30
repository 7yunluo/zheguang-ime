// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.unit.dp
import dev.yunluo.zheguang.settings.liquid.isInDarkTheme
import dev.yunluo.zheguang.settings.liquid.iosIndicatorSpecular
import dev.yunluo.zheguang.settings.liquid.lens
import dev.yunluo.zheguang.settings.liquid.rememberGravityRotatedHighlight
import dev.yunluo.zheguang.settings.liquid.rememberTiltState
import dev.yunluo.zheguang.settings.liquid.vibrancy
import top.yukonga.miuix.kmp.basic.InputField
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 设置页通用的搜索输入框：Miuix 的 [InputField]，打开液态玻璃时托在一枚玻璃胶囊上，
 * 按下带弹簧缩放，空着时提示字是灰的。
 *
 * @param label 空着时框里那行提示
 * @param expanded 外部管的展开态，null 表示自己管（标签页里的普通搜索框）
 * @param onExpandedChange 展开态变化，点框聚焦时会是 true
 */
@Composable
internal fun GlassSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    expanded: Boolean? = null,
    onExpandedChange: ((Boolean) -> Unit)? = null,
) {
    var localExpanded by remember { mutableStateOf(false) }
    val isExpanded = expanded ?: localExpanded
    val changeExpanded: (Boolean) -> Unit = { next ->
        localExpanded = next
        onExpandedChange?.invoke(next)
    }

    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    // 按下时像侧栏那几个玻璃钮一样弹一下
    val scale = remember { Animatable(1f) }
    LaunchedEffect(pressed) {
        scale.animateTo(
            targetValue = if (pressed) 0.96f else 1f,
            animationSpec = spring(dampingRatio = 0.42f, stiffness = 520f),
        )
    }
    // 空着的时候提示字用灰色，有内容时是正常字色
    val textStyle = if (query.isEmpty()) {
        MiuixTheme.textStyles.body1.copy(
            color = MiuixTheme.colorScheme.onBackgroundVariant.copy(alpha = 0.55f),
        )
    } else {
        MiuixTheme.textStyles.body1
    }
    val field: @Composable (Color) -> Unit = { color ->
        // 空着的时候提示字要灰：Miuix 的提示字色取自主题，始终包在同一层 MiuixTheme 里只换配色，
        // 避免 query 在空与非空之间切换时走不同分支把 InputField 重建、重新触发 requestFocus 弹键盘
        val base = MiuixTheme.colorScheme
        val colors = if (query.isEmpty()) {
            val gray = base.onBackgroundVariant.copy(alpha = 0.55f)
            base.copy(
                onSurfaceContainerHigh = gray,
                onSurfaceContainerHighest = gray,
            )
        } else {
            base
        }
        MiuixTheme(colors = colors) {
            InputField(
                query = query,
                onQueryChange = onQueryChange,
                onSearch = { changeExpanded(true) },
                expanded = isExpanded,
                onExpandedChange = changeExpanded,
                label = label,
                textStyle = textStyle,
                color = color,
                interactionSource = interactionSource,
            )
        }
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            },
    ) {
        if (LocalLiquidGlass.current) {
            GlassPill { field(Color.Transparent) }
        } else {
            field(MiuixTheme.colorScheme.surfaceContainerHigh)
        }
    }
}

/** 一枚胶囊形的液态玻璃底板，内容画在玻璃之上。 */
@Composable
private fun GlassPill(content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(percent = 50)
    val isDark = isInDarkTheme()
    val tint = MiuixTheme.colorScheme.surfaceContainer
    // 玻璃采样的是自己这一层：先铺胶囊底色，再在上面折射出高光，和设置页的玻璃开关同一套做法
    val backdrop = rememberLayerBackdrop()
    val tilt = rememberTiltState(active = isRuntimeShaderSupported())
    val highlight = rememberGravityRotatedHighlight(
        base = iosIndicatorSpecular.copy(alpha = 0.7f),
        extraDegrees = -45f,
        tiltState = tilt,
    )
    Box {
        Box(
            Modifier
                .matchParentSize()
                .layerBackdrop(backdrop)
                .background(tint, shape),
        )
        Box(
            Modifier
                .matchParentSize()
                .dropShadow(
                    shape = shape,
                    shadow = Shadow(
                        radius = 10.dp,
                        color = Color.Black,
                        alpha = if (isDark) 0.18f else 0.08f,
                    ),
                )
                .drawBackdrop(
                    backdrop = backdrop,
                    shape = { shape },
                    effects = {
                        vibrancy()
                        blur(4.dp.toPx(), 4.dp.toPx())
                        lens(
                            refractionHeight = 12.dp.toPx(),
                            refractionAmount = 14.dp.toPx(),
                        )
                    },
                    highlight = { highlight.value },
                ),
        )
        content()
    }
}
