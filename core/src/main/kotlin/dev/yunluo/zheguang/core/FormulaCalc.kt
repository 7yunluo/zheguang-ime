// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import net.objecthunter.exp4j.ExpressionBuilder
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * 算式识别与求值：从光标前的文字里取出末尾那段算式，交给 exp4j 算结果。
 *
 * 只认字符串，不认识键盘与会话状态。
 */
object FormulaCalc {

    /** 最多往回看多少个字符。 */
    const val MAX_SCAN = 64

    /** 结果保留的有效数字位数。 */
    private val RESULT_CONTEXT: MathContext = MathContext(12, RoundingMode.HALF_UP)

    /** 算式的字符集：数字、小数点、运算符、括号与空白。 */
    private const val FORMULA_CHARS = "0123456789.+-*/^%()×÷＋－＊／＾％（）．　 \t"

    /** 算式里至少要有一个二元运算符，光一个数字（含 `-5` 这种负数）不算算式。 */
    private const val OPERATORS = "+-*/^%×÷＋－＊／＾％"

    /** 一段算式、它算出来的值，以及算式后面是不是已经跟着一个「=」。 */
    data class Formula(val text: String, val value: Double, val afterEquals: Boolean = false) {

        /** 候选栏里显示、选中后上屏的样子：已经有「=」时只写结果，否则带上「=」。 */
        val display: String
            get() {
                val result = format(value)
                if (result.isEmpty()) return ""
                return if (afterEquals) result else "=$result"
            }
    }

    /**
     * 文字末尾那段算式，算不出来时返回 null。
     *
     * [truncated] 表示 [text] 只是光标前的一段（更左边还有字看不到），
     * 这时算式贴着开头就当作截断了、不去算。
     */
    fun trailing(text: String, truncated: Boolean = false): Formula? {
        var end = text.length
        while (end > 0 && text[end - 1].isWhitespace()) end--
        if (end == 0) return null
        // 末尾那个「=」是算式后面的等号，它本身不参与计算
        var afterEquals = false
        if (text[end - 1] == '=' || text[end - 1] == '＝') {
            afterEquals = true
            end--
            while (end > 0 && text[end - 1].isWhitespace()) end--
            if (end == 0) return null
        }
        var start = end
        while (start > 0 && isFormulaChar(text[start - 1])) start--
        while (start < end && text[start].isWhitespace()) start++
        while (end > start && text[end - 1].isWhitespace()) end--
        if (start >= end) return null
        if (truncated && start == 0) return null
        // 前面紧挨着「词里的连接符」时不当算式：1e3、v1.2 是词里的片段，
        // 12:30+1、1,000+2、a/b+1 里的数字也是同一个记号的一部分，不是独立算式
        if (start > 0 && continuesToken(text[start - 1])) return null
        val expression = text.substring(start, end)
        if (!hasBinaryOperator(expression)) return null
        val value = evaluate(expression) ?: return null
        return Formula(expression, value, afterEquals)
    }

    /**
     * 算式前面那个字符是不是「同一个记号里的连接符」。
     *
     * 字母数字、`_`、ASCII 里的 `,:;/\\-+=%&|<>` 都算；空白与中文标点（。，；：！？）
     * 是句子的边界，算式可以从那里起头。
     */
    private fun continuesToken(prev: Char): Boolean {
        if (prev.isWhitespace()) return false
        // 汉字与中文标点都当边界：「合计12+34」里的算式照样要算
        if (prev.code >= 0x80) return false
        if (prev.isLetterOrDigit()) return true
        // 等号后面是另起一个算式（1+2=3×5），所以等号不算连接符
        return prev in "_:,;/\\-+%&|<>~#'\""
    }

    /** 求一个算式的值，算不了或结果不是有限数时返回 null。 */
    fun evaluate(expression: String): Double? {
        val normalized = normalize(expression)
        if (normalized.isEmpty()) return null
        val value = runCatching { ExpressionBuilder(normalized).build().evaluate() }.getOrNull()
        return value?.takeIf { it.isFinite() }
    }

    /** 结果上屏用的写法：最多 12 位有效数字，去掉末尾多余的 0。 */
    fun format(value: Double): String {
        if (!value.isFinite()) return ""
        return BigDecimal(value).round(RESULT_CONTEXT).stripTrailingZeros().toPlainString()
    }

    /**
     * 候选栏里该显示的那一条，前面不是算式时返回 null。
     *
     * [truncated] 同 [trailing]。
     */
    fun preview(before: String, truncated: Boolean = false): String? {
        val formula = trailing(before, truncated) ?: return null
        return formula.display.takeIf { it.isNotEmpty() }
    }

    /**
     * 全键盘 / 实体键盘通用的算式预览（不再局限于数字页）。
     *
     * 为避免普通文本里输入日期（如 `2026-12-25`）或带短横线的电话号码（如 `138-1234-5678`）误弹计算结果：
     * - 算式以 `=` / `＝` 结尾时直接求值（如 `128*3=`、`200*10%=`、`2026-1995=`）；
     * - 不带等号时跳过形如 ISO 日期或手机号分段的纯减号串；
     * - [requireExplicitEquals] 为 true 时仅在以等号结尾时触发。
     */
    fun previewAnywhere(
        before: String,
        truncated: Boolean = false,
        requireExplicitEquals: Boolean = false,
    ): String? {
        val formula = trailing(before, truncated) ?: return null
        if (requireExplicitEquals && !formula.afterEquals) return null
        if (!formula.afterEquals && looksLikeDateOrPhone(formula.text)) return null
        return formula.display.takeIf { it.isNotEmpty() }
    }

    private val ISO_DATE_LIKE = Regex("""^\d{4}-\d{1,2}-\d{1,2}$""")
    private val HYPHEN_PHONE_LIKE = Regex("""^(?:1[3-9]\d-\d{4}-\d{4}|0\d{2,3}-\d{7,8}|(?:400|800)-\d{3}-\d{4})$""")

    private fun looksLikeDateOrPhone(expression: String): Boolean {
        val compact = expression.replace(" ", "").replace("－", "-")
        return ISO_DATE_LIKE.matches(compact) || HYPHEN_PHONE_LIKE.matches(compact)
    }

    /** 全角运算符换成 exp4j 认的写法，单独结尾的 % 按百分比算。 */
    private fun normalize(expression: String): String {
        val out = StringBuilder(expression.length + 8)
        expression.forEachIndexed { index, ch ->
            when (ch) {
                '×', '＊' -> out.append('*')
                '÷', '／' -> out.append('/')
                '＋' -> out.append('+')
                '－', '−' -> out.append('-')
                '＾' -> out.append('^')
                '．' -> out.append('.')
                '（' -> out.append('(')
                '）' -> out.append(')')
                '%', '％' -> out.append(if (isPercent(expression, index)) "*0.01" else '%')
                else -> out.append(ch)
            }
        }
        return out.toString().trim()
    }

    /** 「%」后面没跟着操作数时是百分比，跟着操作数时留给 exp4j 当取模。 */
    private fun isPercent(expression: String, index: Int): Boolean {
        for (position in index + 1 until expression.length) {
            val ch = expression[position]
            if (ch.isWhitespace()) continue
            return !(ch.isDigit() || ch == '.' || ch == '(' || ch == '（')
        }
        return true
    }

    private fun isFormulaChar(ch: Char): Boolean = ch in FORMULA_CHARS

    /** 有没有两边都接着操作数的运算符；`-5`、`(-5)`、`( -5)` 这类只有正负号的算式返回 false。 */
    private fun hasBinaryOperator(expression: String): Boolean {
        for (index in 1 until expression.length) {
            if (expression[index] !in OPERATORS) continue
            // 运算符前面的空白不算操作数，往回找最近的那个非空白字符
            var before = index - 1
            while (before >= 0 && expression[before].isWhitespace()) before--
            if (before < 0) continue
            val prev = expression[before]
            if (prev == '(' || prev == '（' || prev in OPERATORS) continue
            return true
        }
        return false
    }

    private fun isAsciiWordChar(ch: Char): Boolean =
        ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '_'
}
