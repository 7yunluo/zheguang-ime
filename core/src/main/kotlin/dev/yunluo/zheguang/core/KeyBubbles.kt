// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/** 长按气泡里一格的含义。 */
enum class KeyBubbleKind { UPPER, PUNCTUATION, LOWER, OPTION }

/** 长按气泡的一格：`text` 是选中后上屏的内容。 */
data class KeyBubbleCell(val kind: KeyBubbleKind, val text: String)

/** 按键气泡的内容：按下的字符指示，与长按的大写/快捷标点/小写选择。 */
object KeyBubbles {

    /** 会弹按下指示气泡的按键动作。 */
    private val previewActions = setOf(KeyAction.TEXT, KeyAction.DIGIT, KeyAction.COMMA, KeyAction.PERIOD)

    /** 按下指示气泡显示的字符；工具键、非笔画图标键与空白键没有气泡。 */
    fun preview(spec: KeySpec): String? {
        if (spec.isTool) return null
        if (spec.icon != null && !spec.icon.isStroke) return null
        if (spec.action !in previewActions) return null
        // 笔画通配键（标签「通配」、提交 `*`）气泡直接显示「通配」
        if (spec.action == KeyAction.TEXT &&
            spec.text == StrokeKeys.WILDCARD.toString() &&
            spec.label.isNotEmpty()
        ) {
            return spec.label
        }
        // 单字键帽与提交内容不同（笔画、注音、仓颉）时气泡跟着键帽走
        val text = if (spec.text.isEmpty() || isLabelOnly(spec)) spec.label else spec.text
        if (text.length != 1 || text[0].isWhitespace()) return null
        return text
    }

    /**
     * 长按选择气泡的内容。
     *
     * 键上声明了 [KeySpec.longPressOptions] 时逐格列出它们（九键的 ABC、笔画键上的数字），
     * 否则按大字到小写排列；两者都没有时为空。
     */
    fun longPress(spec: KeySpec): List<KeyBubbleCell> {
        if (spec.longPressOptions.isNotEmpty()) {
            return spec.longPressOptions.filter { it.isNotEmpty() }
                .map { KeyBubbleCell(KeyBubbleKind.OPTION, it) }
        }
        if (spec.action != KeyAction.TEXT || spec.text.length != 1) return emptyList()
        // 键帽是字根或注音符号的键不弹大小写气泡
        if (isLabelOnly(spec)) return emptyList()
        if (!spec.text[0].isLetter()) return emptyList()
        val upper = spec.text.uppercase()
        val lower = spec.text.lowercase()
        if (upper == lower) return emptyList()
        val cells = ArrayList<KeyBubbleCell>(3)
        cells += KeyBubbleCell(KeyBubbleKind.UPPER, upper)
        if (spec.hint.isNotEmpty()) cells += KeyBubbleCell(KeyBubbleKind.PUNCTUATION, spec.hint)
        cells += KeyBubbleCell(KeyBubbleKind.LOWER, lower)
        return cells
    }

    /** 单字键帽不是这条键提交的字符（笔画送 h、注音送 1、仓颉送字母），多字母键帽的九键不算。 */
    private fun isLabelOnly(spec: KeySpec): Boolean =
        spec.label.length == 1 && !spec.label.equals(spec.text, ignoreCase = true)

    /** 默认选中的一格：有快捷标点时落在它上面，否则落在第一格。 */
    fun defaultIndex(cells: List<KeyBubbleCell>): Int =
        cells.indexOfFirst { it.kind == KeyBubbleKind.PUNCTUATION }.coerceAtLeast(0)

    /** 退格上滑清空、下滑撤销时气泡上的文字。 */
    fun backspaceSwipe(direction: KeyFlick): String =
        if (direction == KeyFlick.UP) "清空" else "撤销"

    /** 长按已经生效时气泡上的文字，没有长按动作的键返回 null。 */
    fun longPressHint(spec: KeySpec): String? = when (spec.action) {
        KeyAction.ENTER, KeyAction.SEND -> "换行"
        else -> null
    }
}
