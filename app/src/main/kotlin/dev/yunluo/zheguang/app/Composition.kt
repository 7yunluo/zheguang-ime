// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import dev.yunluo.zheguang.engine.NineKeySyllables

/**
 * 一次组字的全部状态：输入串、九键已确认音节、已选片段、攒下的原文与气泡光标。
 *
 * 组字的改动都从这里走，清空时五样一起清，不会漏掉某一个。
 */
internal class Composition {

    /** 已选但还没上屏的一段：文字、它对应的音节与吃掉的编码。 */
    data class Picked(val text: String, val syllables: List<String>, val input: String)

    /** 组字里打进来的一段原文：它前面打了几个编码字符，以及原文本身。 */
    data class Literal(val keys: Int, val text: String)

    /** 输入串；按键、退格与光标编辑改它。 */
    val text = StringBuilder()

    /** 九键已确认的音节，按顺序把切分固定在 rime 里。 */
    val fixed = ArrayList<NineKeySyllables.Reading>()

    /** 已选中的片段，整串编码选完才一次上屏。 */
    val picked = ArrayList<Picked>()

    /** 组字中打进来的大写字母，按打的位置夹在编码中间，不喂引擎。 */
    val literals = ArrayList<Literal>()

    /** 气泡里正在编辑的光标：光标前有几个按键字符，-1 表示没在编辑。 */
    var caret = -1

    /** 已选文字，拼起来给候选与上屏。 */
    val pickedText: String get() = picked.joinToString("") { it.text }

    /** 攒下的全部原文。 */
    val literalsText: String get() = literals.joinToString("") { it.text }

    /** 已选片段的音节。 */
    val pickedSyllables: List<String> get() = picked.flatMap { it.syllables }

    /** 这一轮组字是不是空的：没有编码、没有已选文字、也没有攒下的原文。 */
    val isEmpty: Boolean get() = text.isEmpty() && picked.isEmpty() && literals.isEmpty()

    /** 清掉整套组字状态。 */
    fun clearAll() {
        text.setLength(0)
        fixed.clear()
        picked.clear()
        literals.clear()
        caret = -1
    }
}
