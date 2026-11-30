// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.yunluo.zheguang.settings.liquid.LiquidToggle
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 设置页当前是否启用液态玻璃：用户打开了开关并且设备能跑玻璃着色器，默认关。 */
internal val LocalLiquidGlass = compositionLocalOf { false }

/** 当前页所在的标签页是否在屏上：隐藏页还留在组合里，循环演示与逐帧动画靠它停下。 */
internal val LocalTabActive = compositionLocalOf { true }

/** 开关：启用液态玻璃时是液态玻璃开关，否则是 Miuix 开关；[surfaceColor] 是开关所在底板的颜色。 */
@Composable
internal fun GlassSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    surfaceColor: Color = MiuixTheme.colorScheme.surfaceContainer,
) {
    val glass = LocalLiquidGlass.current
    if (glass) {
        LiquidToggle(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = modifier,
            enabled = enabled,
            surfaceColor = surfaceColor,
        )
    } else {
        Switch(checked = checked, onCheckedChange = onCheckedChange, modifier = modifier, enabled = enabled)
    }
}

/** 带标题与说明的开关行，排版同 Miuix 的 SwitchPreference，点整行也能切换。 */
@Composable
internal fun GlassSwitchPreference(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    title: String,
    modifier: Modifier = Modifier,
    summary: String? = null,
    startAction: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
) {
    BasicComponent(
        modifier = modifier,
        title = title,
        summary = summary,
        startAction = startAction,
        endActions = {
            GlassSwitch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                modifier = Modifier.padding(start = 12.dp),
                enabled = enabled,
            )
        },
        onClick = { onCheckedChange(!checked) },
        role = Role.Switch,
        enabled = enabled,
    )
}
