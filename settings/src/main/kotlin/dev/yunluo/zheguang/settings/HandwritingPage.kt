package dev.yunluo.zheguang.settings

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.yunluo.zheguang.core.HandwritingEngineMode
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Info
import top.yukonga.miuix.kmp.icon.extended.Tune
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference

/** 停笔时长滑条的档位：200–2000ms，每档 100ms。 */
private const val PAUSE_STEPS = 17

/** 停笔时长显示成「0.5 秒」。 */
private fun pauseLabel(ms: Int): String = "${ms / 1000}.${ms % 1000 / 100} 秒"

/** 手写推理库只随包带了 arm64，别的 ABI 上按不可用处理。 */
private fun handwritingModelAvailable(): Boolean = "arm64-v8a" in Build.SUPPORTED_ABIS

/** 手写入口的摘要：引擎模式、停笔时长、标读音与边写边显示。 */
internal fun handwritingSummary(state: SettingsUiState): String {
    val mode = HandwritingEngineMode.of(state.handwritingEngineMode)
    val kb = if (state.keyboardHandwriting) " · 键盘手写" else ""
    val overlap = if (state.handwritingOverlapWrite) " · 叠字连写" else ""
    val readings = if (state.handwritingReadings) " · 标读音" else ""
    val live = if (state.handwritingLivePreview) " · 边写边显示" else ""
    return "${mode.label} · 停笔 ${pauseLabel(state.handwritingPauseMs)}$kb$overlap$readings$live"
}

/** 手写页：识别引擎切换、停笔时长、边写边显示、标拼音读音与内置模型说明。 */
@Composable
internal fun HandwritingPage(
    model: SettingsModel,
) {
    val state = model.state
    var livePauseMs by remember { mutableIntStateOf(state.handwritingPauseMs) }

    val modes = HandwritingEngineMode.entries
    val selectedMode = HandwritingEngineMode.of(state.handwritingEngineMode)

    SettingsGroup(title = "识别") {
        OverlayDropdownPreference(
            items = modes.map { it.label },
            selectedIndex = modes.indexOf(selectedMode).coerceAtLeast(0),
            title = "识别引擎",
            summary = selectedMode.summary,
            startAction = { SettingIcon(MiuixIcons.Tune) },
            onSelectedIndexChange = { index ->
                model.setHandwritingEngineMode(modes[index].code)
            },
        )
        GroupDivider()
        CommitOnReleaseSlider(
            title = "停笔时长",
            value = state.handwritingPauseMs.toFloat(),
            onCommit = { value -> model.setHandwritingPauseMs(value.roundToInt()) },
            onLiveChange = { value -> livePauseMs = value.roundToInt() },
            summary = "笔停 ${pauseLabel(livePauseMs)} 后出候选",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            valueText = { value -> pauseLabel(value.roundToInt()) },
            valueRange = ZgSettings.MIN_HANDWRITING_PAUSE_MS.toFloat()..
                ZgSettings.MAX_HANDWRITING_PAUSE_MS.toFloat(),
            steps = PAUSE_STEPS,
        )
        GroupDivider()
        GlassSwitchPreference(
            title = "键盘手写",
            summary = "在普通键盘上直接滑动手写，至少滑出两个键起笔（与快捷标点、滑动移光标等滑动功能互斥）",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.keyboardHandwriting,
            onCheckedChange = model::setKeyboardHandwriting,
        )
        GroupDivider()
        GlassSwitchPreference(
            title = "全键盘书写",
            summary = "整个键盘都是书写区，滑起来才是写字，按一下仍然是那颗键",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.handwritingFullKeyboard,
            onCheckedChange = model::setHandwritingFullKeyboard,
        )
        GroupDivider()
        GlassSwitchPreference(
            title = "叠字连写",
            summary = "在同一位置连续叠写多个字，笔迹定时淡出、写新字时前一个字自动上屏",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.handwritingOverlapWrite,
            onCheckedChange = model::setHandwritingOverlapWrite,
        )
        GroupDivider()
        GlassSwitchPreference(
            title = "边写边显示",
            summary = "每写一笔就在输入框和候选里显示当前认到的字，停笔后才落字",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.handwritingLivePreview,
            onCheckedChange = model::setHandwritingLivePreview,
        )
        GroupDivider()
        GlassSwitchPreference(
            title = "标拼音读音",
            summary = "候选后面标出读音，多音字用逗号隔开（长 → chang,zhang）",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.handwritingReadings,
            onCheckedChange = model::setHandwritingReadings,
        )
    }

    val ortAvailable = handwritingModelAvailable()
    SettingsGroup(title = "模型") {
        BasicComponent(
            title = "PP-OCRv5 图像识别模型",
            summary = "4.2 MB · 内置 · 15,702 汉字 · 无视倒插笔与笔顺，支持一行多字连写 · ${if (ortAvailable) "已就绪" else "当前设备不支持"}",
            startAction = { SettingIcon(MiuixIcons.Info) },
        )
        GroupDivider()
        BasicComponent(
            title = "OchwPro 轨迹识别模型",
            summary = "2.2 MB (+4.4 MB 生僻字模板) · 内置 · 笔画时序与空间重排 · ${if (ortAvailable) "已就绪" else "当前设备不支持"}",
            startAction = { SettingIcon(MiuixIcons.Info) },
        )
    }
}
