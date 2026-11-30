// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import dev.yunluo.zheguang.settings.liquid.GlassSurface
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 液态玻璃卡片底色的不透明度。 */
internal const val GLASS_CARD_ALPHA = 0.45f

/**
 * 设置页的卡片：开了液态玻璃换成半透明玻璃底板，关着时还是 Miuix 卡片。
 *
 * @param onClick 整张卡可点时的回调
 */
@Composable
internal fun SettingsCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!LocalLiquidGlass.current) {
        if (onClick != null) {
            Card(onClick = onClick, modifier = modifier, content = content)
        } else {
            Card(modifier = modifier, content = content)
        }
        return
    }
    val shape = RoundedCornerShape(CardDefaults.CornerRadius)
    Box(modifier = modifier) {
        GlassSurface(
            shape = shape,
            tint = MiuixTheme.colorScheme.surfaceContainer.copy(alpha = GLASS_CARD_ALPHA),
            modifier = Modifier.matchParentSize(),
            blurRadius = 6.dp,
            refractionHeight = 14.dp,
            refractionAmount = 12.dp,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
            content = content,
        )
    }
}
