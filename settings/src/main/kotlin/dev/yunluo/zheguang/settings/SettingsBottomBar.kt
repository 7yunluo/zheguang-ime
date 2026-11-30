// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.yunluo.zheguang.settings.liquid.LiquidGlassLabelButton
import dev.yunluo.zheguang.settings.liquid.LiquidGlassNavigationBar
import top.yukonga.miuix.kmp.basic.NavigationItem
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Home
import top.yukonga.miuix.kmp.icon.extended.Redo
import top.yukonga.miuix.kmp.icon.extended.Undo
import top.yukonga.miuix.kmp.icon.extended.Settings
import top.yukonga.miuix.kmp.icon.extended.Theme

/** 特效标签页星芒图标。 */
private val EffectsTabIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "EffectsSparkles",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        // 主四角星芒
        path(fill = SolidColor(Color.Black)) {
            moveTo(11f, 2f)
            lineTo(13.2f, 8.3f)
            lineTo(19.5f, 10.5f)
            lineTo(13.2f, 12.7f)
            lineTo(11f, 19f)
            lineTo(8.8f, 12.7f)
            lineTo(2.5f, 10.5f)
            lineTo(8.8f, 8.3f)
            close()
        }
        // 右上小星芒
        path(fill = SolidColor(Color.Black)) {
            moveTo(19f, 2f)
            lineTo(19.9f, 4.6f)
            lineTo(22.5f, 5.5f)
            lineTo(19.9f, 6.4f)
            lineTo(19f, 9f)
            lineTo(18.1f, 6.4f)
            lineTo(15.5f, 5.5f)
            lineTo(18.1f, 4.6f)
            close()
        }
        // 右下小星芒
        path(fill = SolidColor(Color.Black)) {
            moveTo(18.5f, 14.5f)
            lineTo(19.3f, 16.9f)
            lineTo(21.7f, 17.7f)
            lineTo(19.3f, 18.5f)
            lineTo(18.5f, 20.9f)
            lineTo(17.7f, 18.5f)
            lineTo(15.3f, 17.7f)
            lineTo(17.7f, 16.9f)
            close()
        }
    }.build()
}

/** 独立圆形键盘预览按钮图标（圆角键盘造型，带两排键粒与空格键）。 */
private val KeyboardActionIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "KeyboardPreviewAction",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(
            fill = SolidColor(Color.Black),
            pathFillType = androidx.compose.ui.graphics.PathFillType.EvenOdd,
        ) {
            // 外框圆角矩形 (x: 2..22, y: 5..19, r=2.5)
            moveTo(4.5f, 5f)
            lineTo(19.5f, 5f)
            quadTo(22f, 5f, 22f, 7.5f)
            lineTo(22f, 16.5f)
            quadTo(22f, 19f, 19.5f, 19f)
            lineTo(4.5f, 19f)
            quadTo(2f, 19f, 2f, 16.5f)
            lineTo(2f, 7.5f)
            quadTo(2f, 5f, 4.5f, 5f)
            close()

            // 第一排 5 个键粒 (y: 8..10)
            for (i in 0 until 5) {
                val x = 4.6f + i * 3.2f
                moveTo(x, 8f)
                lineTo(x + 2f, 8f)
                lineTo(x + 2f, 10f)
                lineTo(x, 10f)
                close()
            }
            // 第二排 5 个键粒 (y: 11.4..13.4)
            for (i in 0 until 5) {
                val x = 4.6f + i * 3.2f
                moveTo(x, 11.4f)
                lineTo(x + 2f, 11.4f)
                lineTo(x + 2f, 13.4f)
                lineTo(x, 13.4f)
                close()
            }
            // 底部空格键 (x: 7.5..16.5, y: 15..16.8)
            moveTo(7.5f, 15f)
            lineTo(16.5f, 15f)
            lineTo(16.5f, 16.8f)
            lineTo(7.5f, 16.8f)
            close()
        }
    }.build()
}

/** 导航栏的四个一级页面。 */
internal enum class SettingsTab(val label: String, val title: String, val icon: ImageVector) {
    HOME("主页", "输入统计", MiuixIcons.Home),
    APPEARANCE("外观", "键盘外观", MiuixIcons.Theme),
    EFFECTS("特效", "键盘特效", EffectsTabIcon),
    SETTINGS("设置", "晢珖设置", MiuixIcons.Settings),
}

/**
 * 悬浮液态玻璃导航栏（窄屏竖屏在底部居中固定宽度，宽屏/横屏移到屏幕右侧纵向排布），
 * 最右（或最下）附带一个分离的圆形液态玻璃键盘按钮，用于随时呼出/收起键盘预览。
 *
 * @param backdrop 底下内容层，为 null 时退回不透明底色（系统不支持实时模糊）
 */
@Composable
internal fun SettingsBottomBar(
    selected: SettingsTab,
    onSelect: (SettingsTab) -> Unit,
    backdrop: LayerBackdrop?,
    modifier: Modifier = Modifier,
    vertical: Boolean = false,
    endInset: androidx.compose.ui.unit.Dp? = null,
    keyboardActive: Boolean = false,
    onToggleKeyboard: (() -> Unit)? = null,
) {
    val tabs = SettingsTab.entries
    val items = remember(tabs) { tabs.map { NavigationItem(label = it.label, icon = it.icon) } }
    LiquidGlassNavigationBar(
        items = items,
        selectedIndex = selected.ordinal,
        onItemClick = { index -> tabs.getOrNull(index)?.let(onSelect) },
        backdrop = backdrop,
        isBlurActive = backdrop != null,
        modifier = modifier,
        vertical = vertical,
        endInsetOverride = endInset,
        actionIcon = KeyboardActionIcon,
        actionActive = keyboardActive,
        onActionClick = onToggleKeyboard,
    )
}

/** 撤销 / 重做圆钮的直径，与侧栏里的键盘按钮同尺寸。 */
internal val HISTORY_BUTTON_SIZE = 58.dp

/**
 * 侧栏上的单颗撤销 / 重做，浮在侧栏的一头。
 *
 * @param growDown 水滴从哪头涨出来
 */
@Composable
internal fun HistoryDroplet(
    visible: Boolean,
    icon: ImageVector,
    label: String,
    enabled: () -> Boolean,
    onClick: () -> Unit,
    backdrop: LayerBackdrop?,
    growDown: Boolean,
    modifier: Modifier = Modifier,
) {
    DropletAppear(visible = visible, dropDown = growDown, modifier = modifier) {
        HistoryButton(icon, label, enabled(), onClick, backdrop)
    }
}

/** 窄屏时浮在底栏上方的两个圆钮，靠右排；同样从底部长出来。 */
@Composable
internal fun HistoryButtonsRow(
    visible: Boolean,
    history: AppearanceHistory,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    backdrop: LayerBackdrop?,
    modifier: Modifier = Modifier,
) {
    DropletAppear(visible = visible, modifier = modifier) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HistoryButton(MiuixIcons.Undo, "撤销", history.canUndo, onUndo, backdrop)
            HistoryButton(MiuixIcons.Redo, "重做", history.canRedo, onRedo, backdrop)
        }
    }
}

/**
 * 水滴式出现 / 消失：从底边顶点弹出来，收回去时缩回那个点。
 *
 * @param visible 要不要露出来
 */
@Composable
private fun DropletAppear(
    visible: Boolean,
    dropDown: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val progressState = animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.52f, stiffness = 420f),
        label = "historyDroplet",
    )
    val shown by remember { derivedStateOf { progressState.value > 0.01f } }
    if (!shown) return
    Box(
        modifier = modifier.graphicsLayer {
            val progress = progressState.value
            val scale = 0.35f + 0.65f * progress
            scaleX = scale
            scaleY = scale
            alpha = progress.coerceIn(0f, 1f)
            translationY = (1f - progress) * 10.dp.toPx() * if (dropDown) -1f else 1f
            transformOrigin = TransformOrigin(0.5f, if (dropDown) 0f else 1f)
        },
    ) {
        content()
    }
}

/** 一颗撤销 / 重做钮：图标和文字都印在钮里面，没得退或没得重做时压暗且点了不动。 */
@Composable
private fun HistoryButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    backdrop: LayerBackdrop?,
) {
    LiquidGlassLabelButton(
        icon = icon,
        label = label,
        enabled = enabled,
        onClick = onClick,
        backdrop = backdrop,
        isBlurActive = backdrop != null,
        sizeDp = HISTORY_BUTTON_SIZE,
    )
}
