// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.Syllables
import dev.yunluo.zheguang.core.YueSyllables


/** 预编辑气泡里展示的编码，按音节插入分隔符。 */
object PreeditText {

    /** 音节分隔符。 */
    const val SEPARATOR = "'"

    /** 粤拼声调键后缀，跟在音节后面时不拆成单独一段。 */
    private val YUE_TONE_SUFFIXES = listOf("vv", "xx", "qq", "v", "x", "q")

    private val jyutpingSplitter: SyllableSplitter by lazy {
        val base = YueSyllables.all
        val withTones = ArrayList<String>(base.size * (1 + YUE_TONE_SUFFIXES.size))
        for (syllable in base) {
            withTones.add(syllable)
            for (tone in YUE_TONE_SUFFIXES) {
                withTones.add(syllable + tone)
            }
        }
        SyllableSplitter(
            syllables = withTones.toHashSet(),
            prefixes = prefixesOf(base),
            maxLength = (base.maxOfOrNull { it.length } ?: 0) + 2,
            segmenter = PinyinSegmenter(withTones),
        )
    }

    /** 全拼：按音节与简拼动态规划切分，末尾还不成音节的前缀原样保留。 */
    fun fullPinyin(input: String): String = eachSegment(input) { FullPinyinSplitter.format(it) }

    /**
     * 全拼切分后的非空段列表（小写），供长度统计与简拼二义性展开复用。
     *
     * 展示上仍把 `zh`/`ch`/`sh` 合并为一段，但像 `smsh`（`s'm's'h` 什么时候）、`zsh`（`z's'h` 这时候）
     * 在候选长度上限计算时可展开为 2 个单字母声母。
     */
    fun fullPinyinTokens(input: String): List<String> {
        val text = input.trim().lowercase()
        if (text.isEmpty()) return emptyList()
        val formatted = fullPinyin(text)
        return formatted.split(SEPARATOR).filter { it.isNotEmpty() }
    }

    /** 是否为可在简拼中二义性拆成两个单声母（`z'h`/`c'h`/`s'h`）的裸双字母声母段。 */
    fun isBareDigraphInitial(token: String): Boolean =
        token == "zh" || token == "ch" || token == "sh"

    /** 粤拼：按粤拼音节切分（含末尾声调键），末尾还不成音节的输入原样保留。 */
    fun jyutping(input: String): String = eachSegment(input) { jyutpingSplitter.format(it) }

    /** 双拼：每个音节固定两个按键。 */
    fun doublePinyin(input: String): String = eachSegment(input) { doublePinyinSegment(it) }

    /** 拉丁输入：原样显示整串字母，不按音节切分。 */
    fun latin(input: String): String = input.replace(SEPARATOR, "")

    /** 组字期间允许留在预编辑气泡里的原文：只允许大写字母（A-Z）。 */
    fun isAllowedLiteral(text: String): Boolean =
        text.isNotEmpty() && text.all { it in 'A'..'Z' }

    /**
     * 组字串里第 [keys] 个按键字符之后的下标，串尾给串长。
     *
     * 气泡编辑时用它把「光标前有几个按键」换算回组字串下标，手打的分隔符不算按键。
     */
    fun indexAfterKeys(input: CharSequence, keys: Int): Int {
        var seen = 0
        for (index in input.indices) {
            if (input[index] == SEPARATOR[0]) continue
            if (seen == keys) return index
            seen++
        }
        return input.length
    }

    /** 显示串里第 [keys] 个按键字符的位置，串尾给串长。 */
    fun displayIndex(display: CharSequence, keys: Int): Int {
        var seen = 0
        for (index in display.indices) {
            if (display[index] == SEPARATOR[0]) continue
            if (seen == keys) return index
            seen++
        }
        return display.length
    }

    /** 显示串第 [at] 个位置之前有几个按键字符。 */
    fun keysAt(display: CharSequence, at: Int): Int {
        var seen = 0
        for (index in 0 until at.coerceIn(0, display.length)) {
            if (display[index] != SEPARATOR[0]) seen++
        }
        return seen
    }

    /** 手动输入了分隔符时按段处理，段内再自动分词；末尾的分隔符照常显示。 */
    private fun eachSegment(input: String, chunk: (String) -> String): String {
        if (!input.contains(SEPARATOR)) return chunk(input)
        val joined = input.split(SEPARATOR)
            .filter { it.isNotEmpty() }
            .joinToString(SEPARATOR) { chunk(it) }
        return if (joined.isNotEmpty() && input.endsWith(SEPARATOR)) joined + SEPARATOR else joined
    }

    private fun doublePinyinSegment(input: String): String {
        if (input.length < 3) return input
        return input.chunked(2).joinToString(SEPARATOR)
    }

    private fun prefixesOf(syllables: Collection<String>): Set<String> =
        syllables.flatMap { syllable ->
            (1..syllable.length).map { syllable.substring(0, it) }
        }.toSet()

    /**
     * 普通话全拼分词器：用反向动态规划统一切分全拼、简拼与末尾半截音节。
     *
     * 排除词库里不存在的鼻音叹词（m / n / ng / hm），避免 `hmian` 被切成 `hm'i'an`、
     * `nge` 被切成 `ng'e`；同时支持 `zh` / `ch` / `sh` 双字母声母简拼与末尾合法音节前缀。
     *
     * 代价按字典序最小化 `(非法散字母数, 非完整音节数, 总段数, 非完整音节占的字母数)`，
     * 同分时优先左侧取更长一段（保持 `fangan -> fang'an`、`nanan -> nan'an`）。
     */
    private object FullPinyinSplitter {

        /** 词库里不存在、作为独立音节会劫持简拼的叹词音节。 */
        private val EXCLUDED_SYLLABLES: Set<String> = setOf("m", "n", "ng", "hm")

        /** 合法完整全拼音节集合（含 j/q/x/y+v）。 */
        private val fullSyllables: Set<String> = Syllables.FULL_PINYIN_ALL.toHashSet() - EXCLUDED_SYLLABLES

        /** 长度至少为 2 的音节真前缀（末尾半截音节，如 `zhon`、`do`、`be`、`ten`）。 */
        private val trailingPrefixes: Set<String> = buildSet {
            for (syllable in fullSyllables) {
                for (length in 2 until syllable.length) {
                    val prefix = syllable.substring(0, length)
                    if (prefix !in fullSyllables) add(prefix)
                }
            }
        }

        private val maxLength: Int = fullSyllables.maxOfOrNull { it.length } ?: 0

        /** 15 位分段打包的代价常数（各字段上限 32767，远超实际组字长度）。 */
        private const val RAW_BIT = 1L shl 45
        private const val NON_FULL_BIT = 1L shl 30
        private const val TOKEN_BIT = 1L shl 15
        private const val FULL_COST = TOKEN_BIT
        private const val NON_FULL_BASE = NON_FULL_BIT + TOKEN_BIT
        private const val DIGRAPH_COST = NON_FULL_BASE + 2L
        private const val SINGLE_INITIAL_COST = NON_FULL_BASE + 1L
        private const val RAW_COST = RAW_BIT + NON_FULL_BASE + 1L

        fun format(input: String): String {
            if (input.length < 2) return input
            val n = input.length
            val lower = input.lowercase()
            val dp = LongArray(n + 1)
            val take = IntArray(n + 1)
            for (index in n - 1 downTo 0) {
                var bestCost = Long.MAX_VALUE
                var bestLen = 1
                val maxTake = minOf(maxLength, n - index)
                for (length in maxTake downTo 1) {
                    val end = index + length
                    val tokenCost = costOf(lower, index, end, n)
                    if (tokenCost < 0L) continue
                    val candidate = tokenCost + dp[end]
                    if (candidate < bestCost) {
                        bestCost = candidate
                        bestLen = length
                    }
                }
                dp[index] = bestCost
                take[index] = bestLen
            }
            val result = StringBuilder(n + n / 2)
            var index = 0
            while (index < n) {
                if (index > 0) result.append(SEPARATOR)
                val length = take[index]
                result.append(input, index, index + length)
                index += length
            }
            return result.toString()
        }

        private fun costOf(lower: String, start: Int, end: Int, total: Int): Long {
            val length = end - start
            if (length == 1) {
                val ch = lower[start]
                return when (ch) {
                    'a', 'e', 'o' -> FULL_COST
                    in 'a'..'z' -> if (ch == 'i' || ch == 'u' || ch == 'v') RAW_COST else SINGLE_INITIAL_COST
                    else -> RAW_COST
                }
            }
            val token = lower.substring(start, end)
            if (token in fullSyllables) return FULL_COST
            if (length == 2 && (token == "zh" || token == "ch" || token == "sh")) return DIGRAPH_COST
            if (end == total && token in trailingPrefixes) return NON_FULL_BASE + length.toLong()
            return -1L
        }
    }

    private class SyllableSplitter(
        private val syllables: Set<String>,
        private val prefixes: Set<String>,
        private val maxLength: Int,
        private val segmenter: PinyinSegmenter,
    ) {
        fun format(input: String): String {
            if (input.length < 2) return input
            val split = segmenter.split(input)
            val parts = ArrayList<String>(split.syllables)
            parts.addAll(tailParts(split.rest))
            return parts.joinToString(SEPARATOR)
        }

        /**
         * 切不动的尾巴：半个音节原样留着（zh、ni 的前缀），其余从右往左并出能成音节的最长一段，
         * 剩下的字母各算一个简拼首字母，dnysi 的尾巴是 si 而不是 s'i。
         */
        private fun tailParts(rest: String): List<String> {
            if (rest.isEmpty()) return emptyList()
            if (rest in prefixes) return listOf(rest)
            val parts = ArrayList<String>(rest.length)
            var end = rest.length
            while (end > 0) {
                var length = 1
                for (candidate in minOf(maxLength, end) downTo 2) {
                    if (rest.substring(end - candidate, end) in syllables) {
                        length = candidate
                        break
                    }
                }
                parts.add(rest.substring(end - length, end))
                end -= length
            }
            parts.reverse()
            return parts
        }
    }
}
