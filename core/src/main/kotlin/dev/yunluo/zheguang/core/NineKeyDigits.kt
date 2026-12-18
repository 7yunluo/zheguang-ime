// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 九键数字码与拼音音节的换算。
 *
 * 数字码跟 rime 的 t9 方案一致：abc→2 def→3 ghi→4 jkl→5 mno→6 pqrs→7 tuv→8 wxyz→9。
 */
object NineKeyDigits {

    private const val LETTERS = "abcdefghijklmnopqrstuvwxyz"

    private const val DIGITS = "22233344455566677778889999"

    /** t9 方案里给了也拼不出候选的音节：方案 erase 掉的 m / n，和词库里没有拼法的 lue / nue / ng / hm。 */
    private val ERASED: Set<String> = setOf("m", "n", "lue", "nue", "ng", "hm")

    /** 一个数字码最多能装几个字母的音节。 */
    private const val MAX_SYLLABLE_DIGITS = 6

    /** 同一个数字码最多留几种切法。 */
    private const val MAX_PATHS = 16

    /** 数字码 → 可能的音节。 */
    private val BY_DIGITS: Map<String, List<String>> = buildMap<String, MutableList<String>> {
        for (syllable in Syllables.ALL) {
            if (syllable in ERASED) continue
            val digits = digitsOf(syllable)
            if (digits.isEmpty()) continue
            getOrPut(digits) { ArrayList(2) }.add(syllable)
        }
    }

    /** 音节对应的数字码；有映射不到的字母时返回空串。 */
    fun digitsOf(syllable: String): String {
        val builder = StringBuilder(syllable.length)
        for (letter in syllable) {
            val at = LETTERS.indexOf(letter)
            if (at < 0) return ""
            builder.append(DIGITS[at])
        }
        return builder.toString()
    }

    /** 是不是一串纯数字。 */
    fun isDigits(text: String): Boolean = text.isNotEmpty() && text.all { it in '0'..'9' }

    /**
     * 数字码拆回拼音，音节之间用空格分隔；拆不开时返回 null。
     *
     * 一个数字码常常对应好几个音节（`54` 既是 `li` 也是 `ji`），有 [word] 时先按它的字典读音挑切法。
     */
    fun toPinyin(digits: String, word: String? = null): String? {
        if (!isDigits(digits)) return null
        val paths = arrayOfNulls<List<List<String>>>(digits.length + 1)
        paths[0] = listOf(emptyList())
        for (end in 1..digits.length) {
            val found = ArrayList<List<String>>()
            for (start in maxOf(0, end - MAX_SYLLABLE_DIGITS) until end) {
                val head = paths[start] ?: continue
                val syllables = BY_DIGITS[digits.substring(start, end)] ?: continue
                for (path in head) {
                    for (syllable in syllables) {
                        if (found.size >= MAX_PATHS) break
                        found.add(path + syllable)
                    }
                }
            }
            if (found.isEmpty()) continue
            paths[end] = found.sortedWith(compareBy({ it.size }, { it.joinToString("") })).take(MAX_PATHS)
        }
        val candidates = paths[digits.length] ?: return null
        val dictionary = word?.let { PinyinLexicon.pinyin(it)?.split(' ') }
        if (dictionary != null) {
            candidates.firstOrNull { it == dictionary }?.let { return it.joinToString(" ") }
        }
        // 词典里没有这个词时按字数挑：一个汉字一个音节
        val size = word?.length
        val pool = if (size == null) candidates else candidates.filter { it.size == size }.ifEmpty { candidates }
        return pool.first().joinToString(" ")
    }
}
