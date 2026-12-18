// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import dev.yunluo.zheguang.core.QuickPunctuation
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import dev.yunluo.zheguang.settings.liquid.LiquidGlassCircleButton
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 分组说明短到这个长度以内才能和标题排在同一行。 */
private const val HINT_INLINE_LIMIT = 12

/** 分组标题与说明文字的左右缩进：与卡片内文字同一条竖线（卡片 12dp + 内边距 16dp）。 */
private val GROUP_SIDE_PADDING = 28.dp

/** 设置页的分类页面。 */
internal enum class SettingsPage(val title: String) {
    INPUT("输入"),
    KEYBOARD("键盘"),
    MULTILINGUAL("多语言"),
    PUNCTUATION("快捷标点"),
    FUZZY("模糊音"),
    GRAMMAR_MODEL("语言模型"),
    CORRECTION("智能纠错"),
    SENTENCE_GUESS("智能预测"),
    BACKSPACE("退格"),
    HANDWRITING("手写"),
    VOICE("语音输入"),
    TRANSLATE("即时翻译"),
    QUICK_PHRASE("快捷短语"),
    DICTIONARY("词库"),
    DICTIONARY_USER("用户词库"),
    DICTIONARY_DOWNLOAD("词库下载"),
    DICTIONARY_SOGOU("搜狗词库"),
    DICTIONARY_DETAIL("词库详情"),
    DICTIONARY_BLOCKED("已屏蔽词"),
    FEEDBACK("音效与震动"),
    STATS_TODAY("今日输入"),
    STATS_ANALYSIS("输入分析"),
    STATS_WORDS("输入词可视化"),
    SYNC("同步"),
}

/**
 * 分组标题加卡片容器。
 *
 * @param hint 标题那句灰色说明，不传就只画标题；太长时排到标题下面一行
 */
@Composable
internal fun SettingsGroup(
    title: String,
    hint: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (hint == null) {
        SmallTitle(text = title)
    } else if (hint.length > HINT_INLINE_LIMIT) {
        // 长说明单独占一行，和标题挤在一行会把标题压成一列竖排字
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = GROUP_SIDE_PADDING, end = GROUP_SIDE_PADDING, top = 20.dp, bottom = 6.dp),
        ) {
            Text(
                text = title,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onBackgroundVariant,
            )
            Text(
                text = hint,
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onBackgroundVariant.copy(alpha = 0.6f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = GROUP_SIDE_PADDING, end = GROUP_SIDE_PADDING, top = 20.dp, bottom = 6.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Text(
                text = title,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onBackgroundVariant,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = hint,
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onBackgroundVariant.copy(alpha = 0.6f),
            )
        }
    }
    SettingsCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        content = content,
    )
}

/** 卡片内条目之间的分隔线。 */
@Composable
internal fun GroupDivider() {
    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
}

/** 条目左侧的图标。 */
@Composable
internal fun SettingIcon(icon: ImageVector, tint: Color = MiuixTheme.colorScheme.onBackgroundVariant) {
    Icon(
        imageVector = icon,
        contentDescription = null,
        modifier = Modifier.size(24.dp),
        tint = tint,
    )
}

/** 条目右侧的当前值。 */
@Composable
internal fun ValueText(text: String) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.body2,
        color = MiuixTheme.colorScheme.onBackgroundVariant,
    )
}

/** 分类页顶栏的返回按钮。 */
@Composable
internal fun BackButton(onClick: () -> Unit, backdrop: LayerBackdrop? = null) {
    // 能模糊的机器上做成液态玻璃圆钮，和底栏同一套质感
    if (backdrop != null) {
        LiquidGlassCircleButton(
            icon = MiuixIcons.Back,
            active = false,
            onClick = onClick,
            backdrop = backdrop,
            isBlurActive = true,
            sizeDp = 44.dp,
            modifier = Modifier.padding(start = 4.dp),
            contentDescription = "返回",
        )
        return
    }
    IconButton(
        onClick = onClick,
        modifier = Modifier.padding(start = 4.dp),
    ) {
        Icon(
            imageVector = MiuixIcons.Back,
            contentDescription = "返回",
            modifier = Modifier.size(22.dp),
            tint = MiuixTheme.colorScheme.onSurface,
        )
    }
}

/** 词库概况：用户词库（含导入的那几份）与下载词库分开统计。 */
internal data class DictionarySummary(
    val userCount: Int = 0,
    val userTotal: Int = 0,
    val learned: Int = 0,
    val imported: Int = 0,
    val importedWords: Int = 0,
    val dictionaries: Int = 0,
    val enabledDictionaries: Int = 0,
    val dictionaryWords: Int = 0,
)

/** 首页「词库」条目的当前值。 */
internal fun dictionarySummary(summary: DictionarySummary): String {
    val user = if (summary.userTotal > 0) "${summary.userTotal} 条用户词" else ""
    val dictionaries = if (summary.dictionaries > 0) "${summary.dictionaries} 个词库" else ""
    return listOf(user, dictionaries).filter { it.isNotEmpty() }.joinToString(" · ")
        .ifEmpty { "用户词库、导入与下载词库" }
}

/** 输入方式与双拼方案的选项表。 */
internal object InputModeOptions {
    val layouts = listOf("26 键", "9 键 T9", "笔画", "仓颉", "注音", "手写", "语音")
    val schemes = listOf("关闭", "小鹤", "自然码", "微软")

    /** 布局选项对应的 `input_layout` 取值，顺序与 [layouts] 一致。 */
    private val layoutCodes = listOf(
        ZgSettingsKeys.LAYOUT_QWERTY,
        ZgSettingsKeys.LAYOUT_NINE,
        ZgSettingsKeys.LAYOUT_STROKE,
        ZgSettingsKeys.LAYOUT_CANGJIE,
        ZgSettingsKeys.LAYOUT_ZHUYIN,
        ZgSettingsKeys.LAYOUT_HANDWRITING,
        ZgSettingsKeys.LAYOUT_VOICE,
    )

    fun layoutIndex(layout: String): Int = layoutCodes.indexOf(layout).coerceAtLeast(0)

    fun schemeIndex(scheme: String): Int = when (scheme) {
        "xiaohe" -> 1
        "ziranma" -> 2
        "microsoft" -> 3
        else -> 0
    }

    fun schemeAt(index: Int): String = when (index) {
        1 -> "xiaohe"
        2 -> "ziranma"
        3 -> "microsoft"
        else -> "none"
    }

    fun schemeLabel(scheme: String): String = schemes[schemeIndex(scheme)]

    fun layoutLabel(layout: String): String = layouts[layoutIndex(layout)]
}

/** 主题选项表。 */
internal object ThemeOptions {
    val labels = listOf("跟随系统", "浅色", "深色")

    fun indexOf(mode: String): Int = when (mode) {
        ZgSettings.THEME_LIGHT -> 1
        ZgSettings.THEME_DARK -> 2
        else -> 0
    }

    fun modeAt(index: Int): String = when (index) {
        1 -> ZgSettings.THEME_LIGHT
        2 -> ZgSettings.THEME_DARK
        else -> ZgSettings.THEME_SYSTEM
    }

    fun labelOf(mode: String): String = labels[indexOf(mode)]
}

/** 首页「键盘」条目的当前值：现在用的布局与方案。 */
internal fun keyboardSummary(state: SettingsUiState): String = when {
    state.inputLanguage == ZgSettings.LANGUAGE_JAPANESE -> "日语 · 全键罗马音"
    state.inputLayout in SHAPE_LAYOUTS -> InputModeOptions.layoutLabel(state.inputLayout)
    state.inputLayout == ZgSettingsKeys.LAYOUT_HANDWRITING -> InputModeOptions.layoutLabel(state.inputLayout)
    state.inputLayout == ZgSettingsKeys.LAYOUT_VOICE -> InputModeOptions.layoutLabel(state.inputLayout)
    state.inputLayout == ZgSettingsKeys.LAYOUT_NINE -> "9 键 T9"
    state.doublePinyin == "none" -> "26 键 · 全拼"
    else -> "26 键 · 双拼 · ${InputModeOptions.schemeLabel(state.doublePinyin)}"
}

/** 首页「输入」条目的当前值：开着的智能输入项。 */
internal fun smartInputSummary(state: SettingsUiState): String {
    val enabled = buildList {
        if (state.correctionEnabled) add("智能纠错")
        if (state.fuzzyPinyinEnabled) add("模糊音")
        if (state.emojiSpellEnabled) add("Emoji 候选")
        if (state.mixedInputEnabled) add("中英混输")
    }
    return enabled.ifEmpty { listOf("智能输入全关") }.joinToString(" · ")
}

/** 笔画 / 仓颉 / 注音这三种字形布局的 `input_layout` 取值。 */
internal val SHAPE_LAYOUTS = setOf(
    ZgSettingsKeys.LAYOUT_STROKE,
    ZgSettingsKeys.LAYOUT_CANGJIE,
    ZgSettingsKeys.LAYOUT_ZHUYIN,
)

/** 首页「音效与震动」条目的当前值。 */
internal fun feedbackSummary(state: SettingsUiState): String {
    val sound = if (state.soundEnabled) "音效开" else "音效关"
    val haptic = when {
        !state.hapticEnabled -> "震动关"
        state.hapticFollowSystem -> "震动跟随系统"
        else -> "震动 ${(state.hapticStrength * 100).toInt()}%"
    }
    return "$sound · $haptic"
}

/**
 * 只在抬手时写回设置的滑条：拖动过程中只更新本地值，避免每帧整页重组与写 prefs。
 *
 * @param onLiveChange 拖动中的每个值，给预览实时跟随用
 */
@Composable
internal fun CommitOnReleaseSlider(
    title: String,
    value: Float,
    onCommit: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    valueText: (Float) -> String,
    startAction: @Composable () -> Unit,
    steps: Int = 0,
    enabled: Boolean = true,
    onLiveChange: ((Float) -> Unit)? = null,
    summary: String? = null,
) {
    var local by remember(value) { mutableFloatStateOf(value) }
    top.yukonga.miuix.kmp.preference.SliderPreference(
        title = title,
        summary = summary,
        value = local,
        onValueChange = {
            local = it
            onLiveChange?.invoke(it)
        },
        startAction = startAction,
        valueText = valueText(local),
        valueRange = valueRange,
        steps = steps,
        enabled = enabled,
        sliderColors = themeSliderColors(),
        onValueChangeFinished = { onCommit(local) },
    )
}

/** 从 Context 链里找到所在的 Activity。 */
internal fun Context.findActivity(): Activity? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

/**
 * 居中弹窗：走独立的 Dialog 窗口，不会被底部的悬浮胶囊栏或撤销按钮挡住。
 */
@Composable
internal fun CenteredDialog(
    show: Boolean = true,
    title: String,
    summary: String? = null,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!show) return
    Dialog(onDismissRequest = onDismissRequest) {
        SettingsCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
            ) {
                Text(
                    text = title,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                if (!summary.isNullOrEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = summary,
                        fontSize = 13.sp,
                        color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.72f),
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))
                content()
            }
        }
    }
}
