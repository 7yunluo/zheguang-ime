// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 粤拼音节表：把一串输入码按最长匹配切成音节，并换算带调拼写与 rime 输入码之间的声调键。
 *
 * 资源 `yue_syllables.txt` 由 `dict/build_yue_syllables.py` 从随包粤拼词库的码列抽出，
 * 一行一个不带调的音节，已排序。
 */
object YueSyllables {

    private const val RESOURCE = "/yue_syllables.txt"

    /** 声调数字对应的 rime 输入键，方案里 1 → v、4 → vv 这样成对。 */
    private val TONE_KEYS: Map<Char, String> =
        mapOf('1' to "v", '2' to "x", '3' to "q", '4' to "vv", '5' to "xx", '6' to "qq")

    /** 输入码里只用来标声调的字母，粤拼本身不用这三个。 */
    private const val TONE_LETTERS = "vxq"

    /** 声调数字的字符区间。 */
    private fun isToneDigit(char: Char): Boolean = char in '1'..'6'

    /** 音节之间的分隔符：单引号或空白。 */
    private fun isSeparator(char: Char): Boolean = char == '\'' || char.isWhitespace()

    /** 全部音节，按字母序。 */
    val all: List<String> by lazy { load() }

    /** 同一批音节做成集合，切分时按它查表。 */
    val set: Set<String> by lazy { all.toHashSet() }

    /** 表里最长的音节字数，切分时从这么长的前缀开始试。 */
    private val maxLength: Int by lazy { all.maxOfOrNull { it.length } ?: 0 }

    /** 预热：把音节表读进内存。 */
    fun warm() {
        all
    }

    /**
     * 把一串连续字母切成音节；每个位置取能匹配的最长音节，切不完整返回 null。
     *
     * 只收字母，夹了空格、`'`、数字或声调键时不算可切分的输入码。
     */
    fun split(input: String): List<String>? {
        val text = input.lowercase()
        if (text.isEmpty() || text.any { it !in 'a'..'z' }) return null
        // 每个位置的结果只算一次，回溯到同一起点时直接取
        val memo = HashMap<Int, List<String>?>(text.length + 1)
        memo[text.length] = emptyList()

        fun from(index: Int): List<String>? {
            memo[index]?.let { return it }
            val longest = minOf(maxLength, text.length - index)
            for (length in longest downTo 1) {
                val candidate = text.substring(index, index + length)
                if (candidate !in set) continue
                val rest = from(index + length) ?: continue
                val result = listOf(candidate) + rest
                memo[index] = result
                return result
            }
            memo[index] = null
            return null
        }

        return from(0)
    }

    /** 带调拼写末尾的声调数字；没有声调时返回 0。 */
    fun toneDigitOf(syllable: String): Int {
        val last = syllable.lastOrNull() ?: return 0
        return if (isToneDigit(last)) last.digitToInt() else 0
    }

    /** 去掉拼写末尾的声调数字。 */
    fun stripTone(spelling: String): String {
        val last = spelling.lastOrNull() ?: return spelling
        return if (isToneDigit(last)) spelling.dropLast(1) else spelling
    }

    /**
     * 带调拼写翻成 rime 实际吃的输入码：`nei5 hou2` → `neiv hou`。
     *
     * 每个音节末位的声调数字换成声调键，没带数字的原样保留，音节之间的空格与 `'` 留着。
     */
    fun inputCodeOf(spelling: String): String =
        spelling.split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
            .joinToString(" ") { token ->
                token.split('\'').joinToString("'") { toneKeyed(it) }
            }

    /** 输入码能切成几个音节；切不出来返回 0。 */
    fun syllableCountOf(input: String): Int {
        if (input.isEmpty()) return 0
        val code = buildString(input.length) {
            for (char in input.lowercase()) {
                if (isSeparator(char) || isToneDigit(char) || char in TONE_LETTERS) continue
                append(char)
            }
        }
        if (code.isEmpty()) return 0
        return split(code)?.size ?: 0
    }

    /** 单个音节的末位声调数字换成声调键。 */
    private fun toneKeyed(syllable: String): String {
        val last = syllable.lastOrNull() ?: return syllable
        val keys = TONE_KEYS[last] ?: return syllable
        return syllable.dropLast(1) + keys
    }

    private fun load(): List<String> {
        val stream = YueSyllables::class.java.getResourceAsStream(RESOURCE) ?: return emptyList()
        return runCatching {
            stream.bufferedReader().useLines { lines ->
                lines.map { it.trim() }.filter { it.isNotEmpty() }.toList()
            }
        }.getOrDefault(emptyList())
    }
}
