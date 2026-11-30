// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.Syllables


/** 用首选候选的读音提示判断引擎有没有读通输入。 */
object CorrectionCoverage {

    private val spaces = Regex("\\s+")

    private val syllables: Set<String> = Syllables.FULL_PINYIN_ALL.toSet()

    private val prefixes: Set<String> = buildSet {
        for (syllable in Syllables.FULL_PINYIN_ALL) {
            for (length in 1 until syllable.length) add(syllable.substring(0, length))
        }
    }

    private val maxSyllableLength: Int = Syllables.FULL_PINYIN_ALL.maxOf { it.length }

    /** 判断读音是否把输入读成末音节只打了一半。 */
    fun readsPartialTail(spelling: String, input: String): Boolean {
        val canonical = Syllables.canonicalFullPinyin(input)
        if (spelling.isEmpty() || canonical.isEmpty()) return false
        val flat = StringBuilder()
        val boundaries = HashSet<Int>()
        for (token in spelling.trim().split(spaces)) {
            val letters = token.filter { it in 'a'..'z' }
            if (letters.isEmpty()) continue
            flat.append(letters)
            boundaries.add(flat.length)
        }
        if (!flat.startsWith(canonical)) return false
        return canonical.length !in boundaries
    }

    /** 判断读音读完后，输入剩余部分是否还能按音节读下去。 */
    fun coversWithReadableTail(spelling: String, input: String): Boolean {
        val canonical = Syllables.canonicalFullPinyin(input)
        val flat = flatten(spelling)
        if (flat.isEmpty() || canonical.length <= flat.length || !canonical.startsWith(flat)) return false
        val rest = canonical.substring(flat.length)
        val reachable = BooleanArray(rest.length + 1)
        reachable[0] = true
        for (index in rest.indices) {
            if (!reachable[index]) continue
            val tail = rest.substring(index)
            if (tail in prefixes && tail !in syllables) return true
            val maxLength = minOf(maxSyllableLength, rest.length - index)
            for (length in 1..maxLength) {
                if (rest.substring(index, index + length) in syllables) reachable[index + length] = true
            }
        }
        return reachable[rest.length]
    }

    /** 判断首选读音能不能解释整串输入：末音节没打完、剩余部分还读得下去、或者整串是简拼。 */
    fun reads(spelling: String, input: String): Boolean {
        if (spelling.isEmpty() || input.isEmpty()) return false
        return readsPartialTail(spelling, input) ||
            coversWithReadableTail(spelling, input) ||
            readsAsAbbreviation(spelling, input)
    }

    /**
     * 判断输入能不能按简拼读出来：读音的每个音节取开头几个字母依次拼成输入。
     *
     * 简拼只算「前面几个音节取首字母、后面整个打」这一种（末尾那个音节可以不完整），
     * `wychifan` 读成 `wo ye chi fan` 的 `w y chi fan`、`wsm` 读成 `wei shen me` 的三个首字母；
     * 前半截整个打了、后半截只剩首字母的（`womn` 读成 `wo m n`）是打错，不算读得通。
     */
    fun readsAsAbbreviation(spelling: String, input: String): Boolean {
        val canonical = Syllables.canonicalFullPinyin(input)
        if (canonical.isEmpty()) return false
        val tokens = spelling.trim().split(spaces)
            .map { token -> token.filter { it in 'a'..'z' } }
            .filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return false
        // 每个音节取能对上的最长一段，记下这一段是不是整个音节
        val abbreviated = ArrayList<Boolean>(tokens.size)
        val pieces = ArrayList<String>(tokens.size)
        var index = 0
        for (token in tokens) {
            if (index >= canonical.length) break
            var take = 0
            while (take < token.length && index + take < canonical.length && canonical[index + take] == token[take]) {
                take++
            }
            if (take == 0) return false
            pieces.add(canonical.substring(index, index + take))
            index += take
            abbreviated.add(take < token.length)
        }
        // 输入还有没读到的字母，说明这串读音解释不完
        if (index < canonical.length) return false
        // 1 个完整音节后紧跟两个单字母（如 womn 读成 wo m n）多半是漏键而非简拼；
        // 更长的「前全拼+后简拼」（如 nihaobzd、wobzdle、womenyqqchifan）照常放行
        if (abbreviated.size == 3 && !abbreviated[0] && abbreviated[1] && abbreviated[2] &&
            pieces[1].length == 1 && pieces[2].length == 1
        ) {
            return false
        }
        // 把未成音节的声母+元音硬拆成「声母简拼 + 零声母元音」是打错了
        // （如 zhognguo → zhe ou guan nan guo 的 zh + o、nihap → ni h a p、jintiam → jin ti a m）
        for (position in 0 until abbreviated.size - 1) {
            if (abbreviated[position]) {
                val next = pieces[position + 1]
                if (next == "a" || next == "e" || next == "o") {
                    val joined = pieces[position] + next
                    if (joined in syllables || joined in prefixes) return false
                }
            }
            if (!abbreviated[position] && abbreviated[position + 1]) {
                val next = pieces[position + 1]
                if ((next == "a" || next == "e" || next == "o") &&
                    (pieces[position] + next) in prefixes
                ) {
                    return false
                }
            }
        }
        return abbreviated.isNotEmpty()
    }

    /** 去掉读音里的空格和音节分隔，只留下字母。 */
    private fun flatten(spelling: String): String = buildString {
        for (token in spelling.trim().split(spaces)) {
            for (char in token) {
                if (char in 'a'..'z') append(char)
            }
        }
    }
}