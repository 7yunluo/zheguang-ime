// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings.liquid

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.highlight.Highlight
import top.yukonga.miuix.kmp.blur.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop

/**
 * 液态玻璃底板：先铺一层半透明底色，再在它上面做磨砂、折射与边缘高光，内容画在玻璃之上。
 *
 * @param shape 底板形状
 * @param tint 玻璃底色
 * @param blurRadius 磨砂半径
 * @param refractionHeight 边缘折射带的高度
 * @param refractionAmount 折射的弯折量
 * @param vibrant 是否提饱和，小面积的强调色玻璃要关掉，否则颜色会压不住
 */
@Composable
internal fun GlassSurface(
    shape: Shape,
    tint: Color,
    modifier: Modifier = Modifier,
    blurRadius: Dp = 4.dp,
    refractionHeight: Dp = 12.dp,
    refractionAmount: Dp = 12.dp,
    highlight: Highlight = iosIndicatorSpecular,
    vibrant: Boolean = true,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val isDark = isInDarkTheme()
    val backdrop = rememberLayerBackdrop()
    val tilt = rememberTiltState(active = isRuntimeShaderSupported())
    val dynamicHighlight = rememberGravityRotatedHighlight(
        base = highlight,
        extraDegrees = -45f,
        tiltState = tilt,
    )
    Box(modifier = modifier) {
        // 采样层：只有自己的底色，玻璃折射的就是这一层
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
                        radius = 8.dp,
                        color = Color.Black,
                        alpha = if (isDark) 0.18f else 0.08f,
                    ),
                )
                .drawBackdrop(
                    backdrop = backdrop,
                    shape = { shape },
                    effects = {
                        downscaleFactor = 2
                        if (vibrant) vibrancy()
                        blur(blurRadius.toPx(), blurRadius.toPx())
                        lens(
                            refractionHeight = refractionHeight.toPx(),
                            refractionAmount = refractionAmount.toPx(),
                        )
                    },
                    highlight = { dynamicHighlight.value },
                ),
        )
        content()
    }
}
