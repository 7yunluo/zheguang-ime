// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 字形输入（笔画 / 仓颉 / 注音）的键位与显示映射。
 *
 * 键面画的是字根或注音符号，送进引擎的是方案里的 ASCII 码；气泡里再把码换回符号显示。
 */
object StrokeKeys {

    /** 键面笔画 → 方案编码（横竖撇点折）。 */
    private val pairs = listOf(
        "一" to 'h',
        "丨" to 's',
        "丿" to 'p',
        "丶" to 'n',
        "乛" to 'z',
    )

    /** 方案里收的字母。 */
    const val ALPHABET = "hspnz"

    /** 通配符：代替任意一笔。 */
    const val WILDCARD = '*'

    /** 键盘与输入串里认的键：五个笔画码加通配符。 */
    const val INPUT = "hspnz*"

    /** 键盘上的笔画键，按显示顺序。 */
    val keys: List<Pair<String, Char>> = pairs

    /**
     * 把通配符展开成具体编码，按「先填最左边那个」的固定顺序，最多 [maxVariants] 个。
     *
     * rime 侧不认通配符，笔画键盘的 `*` 靠这一层展开成若干个真实编码再分别取候选。
     */
    fun expandWildcards(input: CharSequence, maxVariants: Int = 25): List<String> {
        val text = input.toString()
        if (!text.contains(WILDCARD) || maxVariants <= 0) return emptyList()
        val results = ArrayList<String>(maxVariants)
        val builder = StringBuilder(text)
        fun fill(index: Int) {
            if (results.size >= maxVariants) return
            val at = builder.indexOf(WILDCARD.toString(), index)
            if (at < 0) {
                results += builder.toString()
                return
            }
            for (code in ALPHABET) {
                if (results.size >= maxVariants) return
                builder.setCharAt(at, code)
                fill(at + 1)
            }
            builder.setCharAt(at, WILDCARD)
        }
        fill(0)
        return results
    }

    /** 编码换成康熙部首显示；不是笔画码时原样返回。 */
    fun display(code: Char): Char = when (code) {
        'h' -> '⼀'
        's' -> '⼁'
        'p' -> '⼃'
        'n' -> '⼂'
        'z' -> '⼄'
        else -> code
    }

    /** 输入串换成笔画符号显示；音节分隔符原样留着。 */
    fun display(codes: CharSequence): String =
        codes.map { if (it == SEPARATOR) it else display(it) }.joinToString("")

    /** 音节分隔符，与引擎侧 PreeditText.SEPARATOR 同一个字符。 */
    private const val SEPARATOR = '\''
}

/** 仓颉的字根表：字母码 → 字根。 */
object CangjieRoots {

    /** 26 个字母码，与仓颉五代的字根一一对应。 */
    const val ALPHABET = "abcdefghijklmnopqrstuvwxyz"

    /** 方案里的字根顺序，下标即字母。 */
    const val ROOTS = "日月金木水火土竹戈十大中一弓人心手口尸廿山女田難卜符"

    /** 字母码对应的字根。 */
    fun rootOf(code: Char): String {
        val index = code - 'a'
        return if (index in ROOTS.indices) ROOTS[index].toString() else code.toString()
    }

    /** 字母串换成字根串，用于气泡显示。 */
    fun display(codes: CharSequence): String = codes.map { rootOf(it) }.joinToString("")
}

/** 注音（大千式）键位表：注音符号 ↔ 方案里的 ASCII 键码。 */
object ZhuyinKeys {

    /** 37 个注音符号加 4 个声调（ˊˇˋ˙），顺序与 [CODES] 一一对应。 */
    const val SYMBOLS = "ㄅㄆㄇㄈㄉㄊㄋㄌㄍㄎㄏㄐㄑㄒㄓㄔㄕㄖㄗㄘㄙㄧㄨㄩㄚㄛㄜㄝㄞㄟㄠㄡㄢㄣㄤㄥㄦˊˇˋ˙"

    /** 大千键盘上每个符号的键码。 */
    const val CODES = "1qaz2wsxedcrfv5tgbyhnujm8ik,9ol.0p;/-6347"

    /** 声调键的键码（一聲不打，轻聲是 ˙）。 */
    const val TONES = "6347"

    /** 方案收的所有输入键。 */
    const val ALPHABET = CODES

    /** 大千键盘的四行键帽，键码与 [symbolsOf] 一一对应。 */
    val rows: List<List<String>> = listOf(
        listOf("ㄅ", "ㄉ", "ˇ", "ˋ", "ㄓ", "ˊ", "˙", "ㄚ", "ㄞ", "ㄢ", "ㄦ"),
        listOf("ㄆ", "ㄊ", "ㄍ", "ㄐ", "ㄔ", "ㄗ", "ㄧ", "ㄛ", "ㄟ", "ㄣ"),
        listOf("ㄇ", "ㄋ", "ㄎ", "ㄑ", "ㄕ", "ㄘ", "ㄨ", "ㄜ", "ㄠ", "ㄤ"),
        listOf("ㄈ", "ㄌ", "ㄏ", "ㄒ", "ㄖ", "ㄙ", "ㄩ", "ㄝ", "ㄡ", "ㄥ"),
    )

    /** 注音符号对应的键码；不是注音符号时返回 null。 */
    fun codeOf(symbol: String): Char? {
        val index = SYMBOLS.indexOf(symbol)
        return if (index < 0) null else CODES[index]
    }

    /** 键码对应的注音符号；不是注音码时原样返回。 */
    fun symbolOf(code: Char): Char {
        val index = CODES.indexOf(code)
        return if (index < 0) code else SYMBOLS[index]
    }

    /** 输入串换成注音符号显示；空格打出来的一声分隔符显示成 ˉ。 */
    fun display(codes: CharSequence): String =
        codes.map { if (it == SEPARATOR) FIRST_TONE else symbolOf(it) }.joinToString("")

    /** 声调键：结束一个音节并标出声调，候选的声调过滤见 [ZhuyinTones]。 */
    fun isTone(code: Char): Boolean = code in TONES

    /** 音节分隔符，与引擎侧 PreeditText.SEPARATOR 同一个字符；注音里空格按下去就是一聲。 */
    const val SEPARATOR = '\''

    /** 一聲标记在气泡里显示的符号。 */
    private const val FIRST_TONE = 'ˉ'
}
