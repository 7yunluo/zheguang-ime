// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import dev.yunluo.zheguang.core.BackspaceSpeed
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Tune
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 演示用的那行字，删空之后从头再来。 */
private const val DEMO_TEXT = "晢珖输入法打字真快呀"

/** 演示动画每一轮之间的停顿。 */
private const val DEMO_PAUSE_MS = 700L

/** 退格入口的摘要：连删速度、连续删除、两个左滑开关与快速清空。 */
internal fun backspaceSummary(state: SettingsUiState): String {
    val speed = "长按每秒 ${BackspaceSpeed.charsPerSecond(state.backspaceRepeatIntervalMs).toInt()} 字"
    val hold = if (state.backspaceContinuousDelete) speed else "$speed（删完组字就停）"
    val swipe = when {
        state.backspaceClearPreedit && state.backspaceFastDelete -> "左滑清预编辑 + 连删"
        state.backspaceClearPreedit -> "左滑清预编辑"
        state.backspaceFastDelete -> "左滑连删"
        else -> "左滑关闭"
    }
    val quick = if (state.quickClearInputEnabled) "上滑清空输入框" else "上滑关闭"
    return "$hold · $swipe · $quick"
}

/** 退格页：长按连删的速度与连续删除、左滑的两个开关、快速清空输入框与退格重出候选。 */
@Composable
internal fun BackspacePage(model: SettingsModel) {
    val state = model.state
    var liveInterval by remember { mutableIntStateOf(state.backspaceRepeatIntervalMs) }

    SettingsGroup(title = "长按退格") {
        CommitOnReleaseSlider(
            title = "删除速度",
            value = BackspaceSpeed.charsPerSecond(state.backspaceRepeatIntervalMs),
            onCommit = { value -> model.setBackspaceRepeatIntervalMs(BackspaceSpeed.intervalOf(value)) },
            startAction = { SettingIcon(MiuixIcons.Tune) },
            valueText = { value -> "每秒 ${value.toInt()} 个字" },
            valueRange = BackspaceSpeed.charsPerSecond(BackspaceSpeed.MAX_INTERVAL_MS)..
                BackspaceSpeed.charsPerSecond(BackspaceSpeed.MIN_INTERVAL_MS),
            onLiveChange = { value -> liveInterval = BackspaceSpeed.intervalOf(value) },
        )
        GroupDivider()
        BackspaceSpeedDemo(intervalMs = liveInterval)
        GroupDivider()
        GlassSwitchPreference(
            title = "连续删除",
            summary = "关掉后长按只把组字删完就停手，不会再接着删输入框里的字",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.backspaceContinuousDelete,
            onCheckedChange = model::setBackspaceContinuousDelete,
        )
    }

    SettingsGroup(title = "左滑") {
        GlassSwitchPreference(
            title = "清空预编辑区域",
            summary = "组字时左滑清掉整段正在组字的编码",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.backspaceClearPreedit,
            onCheckedChange = model::setBackspaceClearPreedit,
        )
        GroupDivider()
        GlassSwitchPreference(
            title = "快速删除",
            summary = "按滑动距离连续删，英文一个词、中文一个字",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.backspaceFastDelete,
            onCheckedChange = model::setBackspaceFastDelete,
        )
    }

    SettingsGroup(title = "快速清空输入框") {
        GlassSwitchPreference(
            title = "上滑清空 / 下滑撤销",
            summary = "按住退格上滑清空整个输入框，下滑把刚清掉的内容放回去",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.quickClearInputEnabled,
            onCheckedChange = model::setQuickClearInputEnabled,
        )
    }

    SettingsGroup(title = "重出候选") {
        GlassSwitchPreference(
            title = "退格时重新生成候选词",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.backspaceRecallCandidates,
            onCheckedChange = model::setBackspaceRecallCandidates,
        )
    }
}

/** 按当前速度循环删掉一行字，让滑条上的数字有个实际观感。 */
@Composable
private fun BackspaceSpeedDemo(intervalMs: Int) {
    var left by remember { mutableIntStateOf(DEMO_TEXT.length) }
    LaunchedEffect(intervalMs) {
        while (true) {
            delay(DEMO_PAUSE_MS)
            while (left > 0) {
                delay(intervalMs.toLong())
                left -= 1
            }
            delay(DEMO_PAUSE_MS)
            left = DEMO_TEXT.length
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 12.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Text(
                text = DEMO_TEXT.take(left.coerceIn(0, DEMO_TEXT.length)) + "▏",
                style = MiuixTheme.textStyles.body1,
                color = MiuixTheme.colorScheme.onSurface,
            )
        }
    }
}
