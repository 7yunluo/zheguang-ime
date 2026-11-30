// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.yunluo.zheguang.core.PaletteSeeds
import dev.yunluo.zheguang.core.ThemeTokens
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Ok
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 配色来源的文案与取值。 */
internal object ColorSourceOptions {

    val labels = listOf("跟随系统主题色", "自选颜色")

    fun indexOf(source: String): Int = when (source) {
        ZgSettings.COLOR_SOURCE_CUSTOM -> 1
        else -> 0
    }

    fun sourceAt(index: Int): String = when (index) {
        1 -> ZgSettings.COLOR_SOURCE_CUSTOM
        else -> ZgSettings.COLOR_SOURCE_SYSTEM
    }

    fun labelOf(source: String): String = labels[indexOf(source)]
}

/** 自选配色的色板。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PaletteSeedGrid(
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        maxItemsInEachRow = 6,
    ) {
        PaletteSeeds.presets.forEach { seed ->
            PaletteSwatch(seed = seed, selected = seed == selected, onClick = { onSelect(seed) })
        }
    }
}

/** 色板上的一个颜色圆点，选中的套一圈主色并打勾。 */
@Composable
private fun PaletteSwatch(seed: Int, selected: Boolean, onClick: () -> Unit) {
    val ring = MiuixTheme.colorScheme.primary
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(Color(seed))
            .then(if (selected) Modifier.border(2.5.dp, ring, CircleShape) else Modifier)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Icon(
                imageVector = MiuixIcons.Ok,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = if (luminanceOf(seed) > 0.55f) Color(0xFF1B1B1F) else Color.White,
            )
        }
    }
}

/** 按背景亮度给圆点上的勾选图标挑黑白。 */
private fun luminanceOf(color: Int): Float {
    val r = (color shr 16) and 0xFF
    val g = (color shr 8) and 0xFF
    val b = color and 0xFF
    return (0.299f * r + 0.587f * g + 0.114f * b) / 255f
}

/** 预览用的配色：自选时用色板里的种子色，跟随系统时用系统种子色。 */
@Composable
internal fun previewTokens(source: String, seed: Int): ThemeTokens {
    val context = LocalContext.current
    // 预览的明暗：按外观模式取，跟随系统时取系统夜间模式
    val systemDark = isSystemInDarkTheme()
    val dark = when (ZgSettings.themeMode(context)) {
        ZgSettings.THEME_DARK -> true
        ZgSettings.THEME_LIGHT -> false
        else -> systemDark
    }
    val systemSeed = remember(source, dark) { KeyboardPalettes.systemSeed(context) }
    val useSeed = if (source == ZgSettings.COLOR_SOURCE_CUSTOM) seed else systemSeed
    return remember(source, seed, dark, useSeed) { KeyboardPalettes.tokensOf(source, useSeed, dark) }
}

/** 键盘配色的效果预览：一条候选栏加一行按键。 */
@Composable
internal fun KeyboardColorPreview(
    tokens: ThemeTokens,
    cornerRadiusDp: Float,
    modifier: Modifier = Modifier,
) {
    val keyShape = RoundedCornerShape(cornerRadiusDp.coerceIn(0f, 32f).dp)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(Color(tokens.keyboardBackground))
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CandidatePill("你好", tokens, selected = true)
            CandidatePill("你哈", tokens, selected = false)
            CandidatePill("泥嚎", tokens, selected = false)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PreviewKey("Q", tokens, keyShape, Modifier.weight(1f))
            PreviewKey("W", tokens, keyShape, Modifier.weight(1f))
            PreviewKey("E", tokens, keyShape, Modifier.weight(1f), pressed = true)
            PreviewKey("回车", tokens, keyShape, Modifier.weight(1.4f), accent = true)
        }
    }
}

/** 预览里的一个候选药丸。 */
@Composable
private fun CandidatePill(text: String, tokens: ThemeTokens, selected: Boolean) {
    val background = if (selected) {
        withAlpha(tokens.candidateHighlight, 0x2E)
    } else {
        withAlpha(tokens.candidateText, 0x14)
    }
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(background)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    ) {
        Text(
            text = text,
            color = if (selected) Color(tokens.candidateHighlight) else Color(tokens.candidateText),
            fontSize = 15.sp,
        )
    }
}

/** 预览里的一个键。 */
@Composable
private fun PreviewKey(
    label: String,
    tokens: ThemeTokens,
    shape: RoundedCornerShape,
    modifier: Modifier = Modifier,
    pressed: Boolean = false,
    accent: Boolean = false,
) {
    val background = when {
        accent -> Color(tokens.accentKey)
        pressed -> Color(tokens.keyPressed)
        else -> Color(tokens.keyBackground)
    }
    val text = if (accent) Color(contrastOf(tokens.accentKey)) else Color(tokens.keyText)
    Box(
        modifier = modifier
            .height(46.dp)
            .clip(shape)
            .background(background)
            .border(1.dp, Color(tokens.keyStroke), shape),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = label, color = text, fontSize = if (label.length > 1) 14.sp else 18.sp)
    }
}

/** 给强调键挑对比色文字。 */
private fun contrastOf(color: Int): Int = if (luminanceOf(color) > 0.55f) 0xFF1B1B1F.toInt() else 0xFFFFFFFF.toInt()

/** 换成指定不透明度。 */
private fun withAlpha(color: Int, alpha: Int): Color =
    Color((color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24))
