// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.FuzzyPinyinRules
import dev.yunluo.zheguang.core.FuzzyReadings


/** 把组字编码拆成音节，以及计算全拼候选吃掉的按键数。 */
object SyllablePick {

    private const val NO_MATCH = -1L
    private const val FULL_WEIGHT = 1L shl 32
    private const val EXACT_WEIGHT = 1L shl 16
    private const val KEY_MASK = 0xFFFFL

    private data class Form(val text: String, val exact: Boolean)

    /**
     * 把编码拆成音节。
     *
     * @param input 当前编码
     * @param doublePinyin 双拼每两个字母一个音节
     * @param separator 手动分词用的分隔符
     */
    fun syllables(input: String, doublePinyin: Boolean, separator: Char): List<String> {
        if (input.isEmpty()) return emptyList()
        if (!doublePinyin) {
            return PreeditText.fullPinyin(input).split(separator).filter { it.isNotEmpty() }
        }
        if (input.contains(separator)) return input.split(separator).filter { it.isNotEmpty() }
        return input.chunked(2)
    }

    /**
     * 全拼下把候选的拼音音节序列对齐到当前组字编码，算出这条候选吃掉的按键数（不含手动分词符）。
     *
     * 支持完整音节、声母简拼（首字母与 zh/ch/sh）、组尾/串尾前缀补全、手动分词符与模糊音等价读法；
     * 无法对齐时返回 0，由调用方按切分结果回落。
     */
    fun consumedFullPinyinKeys(
        input: String,
        syllables: List<String>,
        separator: Char = PreeditText.SEPARATOR[0],
        fuzzyIds: Set<String> = emptySet(),
    ): Int {
        if (input.isEmpty() || syllables.isEmpty()) return 0
        val raw = input.lowercase()
        val n = raw.length
        val m = syllables.size
        val activeFuzzy = FuzzyPinyinRules.normalize(fuzzyIds)
        val forms = Array(m) { index -> formsOf(syllables[index], activeFuzzy) }
        if (forms.any { it.isEmpty() }) return 0

        val skipSep = IntArray(n + 1)
        skipSep[n] = n
        for (pos in n - 1 downTo 0) {
            skipSep[pos] = if (raw[pos] == separator) skipSep[pos + 1] else pos
        }
        val nextSep = IntArray(n + 1)
        nextSep[n] = n
        for (pos in n - 1 downTo 0) {
            nextSep[pos] = if (raw[pos] == separator) pos else nextSep[pos + 1]
        }

        // dp[sIdx][pos] 存最大匹配分（高 16 位完整音节数、中 16 位精确读音数、低 16 位吃掉的键数）
        var nextRow = LongArray(n + 1) { 0L }
        for (sIdx in m - 1 downTo 0) {
            val row = LongArray(n + 1) { NO_MATCH }
            val syllableForms = forms[sIdx]
            for (pos in n downTo 0) {
                val start = skipSep[pos]
                if (start == n) {
                    // 输入已经吃满，剩余音节属于引擎前缀补全
                    row[pos] = 0L
                    continue
                }
                val groupEnd = nextSep[start]
                val avail = groupEnd - start
                var best = NO_MATCH
                for (form in syllableForms) {
                    val f = form.text
                    val exactWeight = if (form.exact) EXACT_WEIGHT else 0L
                    // 1. 完整音节匹配
                    if (f.length <= avail && raw.regionMatches(start, f, 0, f.length)) {
                        val tail = nextRow[start + f.length]
                        if (tail != NO_MATCH) {
                            val cand = FULL_WEIGHT + exactWeight + f.length.toLong() + tail
                            if (cand > best) best = cand
                        }
                    }
                    // 2. zh / ch / sh 双字母声母简拼
                    if (f.length > 2 && avail >= 2 && isDigraphPrefix(f) &&
                        raw.regionMatches(start, f, 0, 2)
                    ) {
                        val tail = nextRow[start + 2]
                        if (tail != NO_MATCH) {
                            val cand = exactWeight + 2L + tail
                            if (cand > best) best = cand
                        }
                    }
                    // 3. 单字母声母简拼
                    if (f.length > 1 && raw[start] == f[0]) {
                        val tail = nextRow[start + 1]
                        if (tail != NO_MATCH) {
                            val cand = exactWeight + 1L + tail
                            if (cand > best) best = cand
                        }
                    }
                    // 4. 分段末尾或输入末尾的前缀补全（如 hmi → hou mian）
                    if (avail in 2 until f.length && raw.regionMatches(start, f, 0, avail)) {
                        val tail = nextRow[groupEnd]
                        if (tail != NO_MATCH) {
                            val cand = exactWeight + avail.toLong() + tail
                            if (cand > best) best = cand
                        }
                    }
                }
                row[pos] = best
            }
            nextRow = row
        }
        val best = nextRow[0]
        return if (best == NO_MATCH) 0 else (best and KEY_MASK).toInt()
    }

    /**
     * 从编码开头去掉 [count] 个按键，途中跳过手动分词符。
     *
     * @return 剩余编码；整串都被吃掉时返回空串
     */
    fun dropKeys(input: String, count: Int, separator: Char): String {
        var remaining = count
        var index = 0
        while (index < input.length && remaining > 0) {
            if (input[index] != separator) remaining--
            index++
        }
        return input.substring(index).trimStart(separator)
    }

    private fun formsOf(syllable: String, activeFuzzy: Set<String>): List<Form> {
        val clean = syllable.lowercase().filter { it in 'a'..'z' }
        if (clean.isEmpty()) return emptyList()
        val seen = HashSet<String>(4)
        val out = ArrayList<Form>(4)
        fun add(text: String, exact: Boolean) {
            if (text.isNotEmpty() && seen.add(text)) out.add(Form(text, exact))
        }
        add(clean, exact = true)
        when (clean) {
            "lve" -> add("lue", exact = true)
            "lue" -> add("lve", exact = true)
            "nve" -> add("nue", exact = true)
            "nue" -> add("nve", exact = true)
        }
        if (clean.length >= 2 && clean[0] in "jqxy") {
            when (clean[1]) {
                'u' -> add("${clean[0]}v${clean.substring(2)}", exact = true)
                'v' -> add("${clean[0]}u${clean.substring(2)}", exact = true)
            }
        }
        if (activeFuzzy.isNotEmpty()) {
            for (alt in FuzzyReadings.alternatives(clean, activeFuzzy)) {
                add(alt, exact = false)
            }
        }
        return out
    }

    private fun isDigraphPrefix(syllable: String): Boolean =
        syllable.length >= 2 && syllable[1] == 'h' &&
            (syllable[0] == 'z' || syllable[0] == 'c' || syllable[0] == 's')
}
