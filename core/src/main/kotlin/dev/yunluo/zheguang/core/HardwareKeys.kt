// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/** 实体键盘上输入法关心的几类键，字符键另带字符。 */
enum class HardwareKey {
    CHAR,
    SPACE,
    ENTER,
    BACKSPACE,
    ESCAPE,
    TAB,
    LEFT,
    RIGHT,
    UP,
    DOWN,
    PAGE_UP,
    PAGE_DOWN,
    LANGUAGE_SWITCH,
    OTHER,
}

/** 实体键盘的输入语言。 */
enum class HardwareLanguage { CHINESE, ENGLISH, JAPANESE }

/** 决定一个实体键怎么处理时要看的会话状态。 */
data class HardwareKeyState(
    val language: HardwareLanguage,
    val composing: Boolean,
    /** 当前方案的分号是韵母键（微软双拼）。 */
    val semicolonInCode: Boolean = false,
    /**
     * 字形输入（笔画 / 仓颉 / 注音）的编码字母表：不为空时，表里的字符一律进组字，
     * 不当候选选择键——注音的数字键就是 ㄅㄉ 这些。
     */
    val codeAlphabet: String = "",
)

/** 实体键交给输入法后要做的事。 */
sealed interface HardwareAction {
    /** 不处理，交还给应用。 */
    data object PassThrough : HardwareAction

    /** 吃掉这个键，什么都不做。 */
    data object Consume : HardwareAction

    /** 追加到组字。 */
    data class Compose(val char: Char) : HardwareAction

    /** 插入音节分隔符。 */
    data object Separator : HardwareAction

    /** 选当前页第几个候选（从 0 起）。 */
    data class Select(val slot: Int) : HardwareAction

    /** 上屏高亮的候选。 */
    data object CommitHighlighted : HardwareAction

    /** 日语空格：在候选里循环转换。 */
    data object JapaneseConvert : HardwareAction

    /** 回车：组字原样上屏。 */
    data object Return : HardwareAction

    /** 组字退一格。 */
    data object Backspace : HardwareAction

    /** 清掉组字。 */
    data object Cancel : HardwareAction

    /** 移动高亮。 */
    data class MoveHighlight(val delta: Int) : HardwareAction

    /** 翻页。 */
    data class Page(val delta: Int) : HardwareAction

    /** 先把组字上屏，再上屏这个字符（中日文下按标点转换）。 */
    data class CommitThenChar(val char: Char) : HardwareAction

    /** 没有组字时输入一个可能要转成中文的标点。 */
    data class Punctuation(val char: Char) : HardwareAction

    /** 切换语言。 */
    data object CycleLanguage : HardwareAction
}

/** 实体键盘的按键分派与中文标点。 */
object HardwareKeys {

    /** 实体键盘的中文标点：在通用表之外补上电脑输入法的习惯。 */
    private val chineseExtras = mapOf(
        '\\' to "、",
        '^' to "……",
        '_' to "——",
        '$' to "￥",
        '`' to "·",
        '{' to "｛",
        '}' to "｝",
    )

    /** 按会话状态决定这个键怎么处理。 */
    fun route(key: HardwareKey, char: Char, state: HardwareKeyState, shift: Boolean = false): HardwareAction {
        if (key == HardwareKey.LANGUAGE_SWITCH) return HardwareAction.CycleLanguage
        if (state.language == HardwareLanguage.ENGLISH) return HardwareAction.PassThrough
        return if (state.composing) routeComposing(key, char, state, shift) else routeIdle(key, char, state)
    }

    private fun routeIdle(key: HardwareKey, char: Char, state: HardwareKeyState): HardwareAction {
        if (key != HardwareKey.CHAR) return HardwareAction.PassThrough
        return when {
            // 字形输入的码直接起组字
            state.codeAlphabet.isNotEmpty() && char in state.codeAlphabet -> HardwareAction.Compose(char)
            char in 'a'..'z' -> HardwareAction.Compose(char)
            isAsciiPunctuation(char) -> HardwareAction.Punctuation(char)
            else -> HardwareAction.PassThrough
        }
    }

    private fun routeComposing(
        key: HardwareKey,
        char: Char,
        state: HardwareKeyState,
        shift: Boolean,
    ): HardwareAction {
        val japanese = state.language == HardwareLanguage.JAPANESE
        return when (key) {
            HardwareKey.CHAR -> routeComposingChar(char, state, japanese)
            HardwareKey.SPACE -> if (japanese) HardwareAction.JapaneseConvert else HardwareAction.CommitHighlighted
            HardwareKey.ENTER -> HardwareAction.Return
            HardwareKey.BACKSPACE -> HardwareAction.Backspace
            HardwareKey.ESCAPE -> HardwareAction.Cancel
            HardwareKey.TAB -> HardwareAction.MoveHighlight(if (shift) -1 else 1)
            HardwareKey.LEFT -> HardwareAction.MoveHighlight(-1)
            HardwareKey.RIGHT -> HardwareAction.MoveHighlight(1)
            HardwareKey.UP, HardwareKey.PAGE_UP -> HardwareAction.Page(-1)
            HardwareKey.DOWN, HardwareKey.PAGE_DOWN -> HardwareAction.Page(1)
            HardwareKey.LANGUAGE_SWITCH -> HardwareAction.CycleLanguage
            HardwareKey.OTHER -> HardwareAction.Consume
        }
    }

    private fun routeComposingChar(char: Char, state: HardwareKeyState, japanese: Boolean): HardwareAction =
        when {
            // 字形输入的码优先于「数字选候选」：注音的 1 是 ㄅ 不是第一个候选
            state.codeAlphabet.isNotEmpty() && char in state.codeAlphabet -> HardwareAction.Compose(char)
            char in 'a'..'z' -> HardwareAction.Compose(char)
            char == ';' && state.semicolonInCode -> HardwareAction.Compose(char)
            char == '-' && japanese -> HardwareAction.Compose(char)
            char == '\'' && !japanese -> HardwareAction.Separator
            char in '1'..'9' -> HardwareAction.Select(char - '1')
            char == '0' -> HardwareAction.Consume
            char == '-' -> HardwareAction.Page(-1)
            char == '=' -> HardwareAction.Page(1)
            char.code in 0x21..0x7E -> HardwareAction.CommitThenChar(char)
            else -> HardwareAction.Consume
        }

    /** 可见的 ASCII 标点符号。 */
    fun isAsciiPunctuation(char: Char): Boolean =
        char.code in 0x21..0x7E && !char.isLetterOrDigit()

    /**
     * 中日文下实体键盘输入的标点要上屏成什么。
     *
     * [afterDigit] 为 true 时句点、逗号、冒号保持半角；[quoteOpen] 记录引号该开还是该合，返回新状态。
     */
    fun punctuation(
        char: Char,
        japanese: Boolean,
        afterDigit: Boolean,
        quoteOpen: QuoteState,
    ): Pair<String, QuoteState> {
        if (afterDigit && (char == '.' || char == ',' || char == ':')) return char.toString() to quoteOpen
        when (char) {
            '"' -> {
                val text = if (quoteOpen.double) "”" else "“"
                return text to quoteOpen.copy(double = !quoteOpen.double)
            }
            '\'' -> {
                val text = if (quoteOpen.single) "’" else "‘"
                return text to quoteOpen.copy(single = !quoteOpen.single)
            }
        }
        if (!japanese) chineseExtras[char]?.let { return it to quoteOpen }
        val raw = char.toString()
        return Punctuation.convert(raw, chinese = !japanese, japanese = japanese) to quoteOpen
    }

    /**
     * 上下文感知版实体键盘标点转换：统一复用 [SmartPunctuation]，
     * 支持数字（`3.14`、`12:30`）、URL/版本号/代码记号（`https://`、`v1.2`、`foo_bar`、`user@host`、`a/b`）
     * 及基于上文自动平衡的引号开合状态。
     */
    fun punctuation(
        char: Char,
        japanese: Boolean,
        beforeCursor: String,
        quoteOpen: QuoteState,
    ): Pair<String, QuoteState> {
        val result = SmartPunctuation.resolve(
            raw = char.toString(),
            language = if (japanese) PunctLanguage.JAPANESE else PunctLanguage.CHINESE,
            beforeCursor = beforeCursor,
            quoteState = quoteOpen,
            autoPair = false,
            desktopExtras = true,
        )
        return result.text to result.nextQuoteState
    }

    /** 中文引号已经开了一半（下一个要合上）。 */
    data class QuoteState(val double: Boolean = false, val single: Boolean = false)
}
