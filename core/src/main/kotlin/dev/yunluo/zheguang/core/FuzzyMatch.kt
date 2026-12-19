// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 设置页搜索用的模糊匹配：先按完全相同 / 前缀 / 包含 / 子序列打分，再给出近似建议。
 *
 * 只处理文本，不认识任何设置项；索引与展示在调用方。
 */
object FuzzyMatch {

    /** 完全相同。 */
    const val SCORE_EXACT = 1000

    /** 开头匹配。 */
    const val SCORE_PREFIX = 800

    /** 中间某段匹配。 */
    const val SCORE_CONTAINS = 600

    /** 只有字符按顺序出现（中间隔着别的字）。 */
    const val SCORE_SUBSEQUENCE = 300

    /** 归一化：转小写、全角转半角、去掉空白与几个分隔符。 */
    fun normalize(text: String): String {
        val out = StringBuilder(text.length)
        for (raw in text) {
            val c = when {
                raw in '！'..'～' -> raw - 0xFEE0
                else -> raw
            }
            when {
                c.isWhitespace() -> Unit
                c == '-' || c == '_' || c == '/' || c == '·' || c == '、' -> Unit
                else -> out.append(c.lowercaseChar())
            }
        }
        return out.toString()
    }

    /** 查询与文本的匹配得分，0 表示不匹配。 */
    fun score(query: String, text: String): Int = scoreNormalized(normalize(query), normalize(text))

    private fun scoreNormalized(q: String, t: String): Int {
        if (q.isEmpty() || t.isEmpty()) return 0
        if (q == t) return SCORE_EXACT
        if (t.startsWith(q)) return SCORE_PREFIX - (t.length - q.length).coerceAtMost(100)
        val at = t.indexOf(q)
        if (at >= 0) return SCORE_CONTAINS - at.coerceAtMost(100)
        val gaps = subsequenceGaps(q, t)
        if (gaps >= 0) return SCORE_SUBSEQUENCE - gaps.coerceAtMost(100)
        return 0
    }

    /**
     * 一行里所有文本的最高分；任何一段完全相同都算完全相同。
     *
     * 同一档里的加成：命中越多段越高，用来把「标题命中」排在「关键词命中」前面由调用方决定，
     * 这里只做同一档内的加分。
     */
    fun bestScore(query: String, texts: List<String>): Int =
        bestScoreNormalized(normalize(query), texts.map(::normalize))

    /** 用于固定索引，查询和各字段已经过 [normalize]。 */
    fun bestScoreNormalized(query: String, texts: List<String>): Int {
        var best = 0
        var exactHits = 0
        for (text in texts) {
            val s = scoreNormalized(query, text)
            if (s == SCORE_EXACT) exactHits++
            if (s > best) best = s
        }
        return if (best == 0) 0 else best + (exactHits - 1).coerceAtLeast(0)
    }

    /** 编辑距离，用来在一条都没搜到时给「你要找的是不是」。 */
    fun distance(a: String, b: String): Int = distanceNormalized(normalize(a), normalize(b))

    /** 同 [distance]，参数已经过 [normalize]。 */
    fun distanceNormalized(s: String, t: String): Int {
        if (s.isEmpty()) return t.length
        if (t.isEmpty()) return s.length
        var previous = IntArray(t.length + 1) { it }
        var current = IntArray(t.length + 1)
        for (i in 1..s.length) {
            current[0] = i
            for (j in 1..t.length) {
                val cost = if (s[i - 1] == t[j - 1]) 0 else 1
                current[j] = minOf(
                    current[j - 1] + 1,
                    previous[j] + 1,
                    previous[j - 1] + cost,
                )
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[t.length]
    }

    /** 近似程度：查询越长允许的偏差越大。 */
    fun maxDistanceFor(query: String): Int {
        val length = normalize(query).length
        return when {
            length <= 1 -> 0
            length <= 3 -> 1
            length <= 6 -> 2
            else -> 3
        }
    }

    /** 查询的字符是否按顺序出现在文本里；是的话返回跳过的字符数，否则返回 -1。 */
    private fun subsequenceGaps(query: String, text: String): Int {
        var from = 0
        var gaps = 0
        for (c in query) {
            val at = text.indexOf(c, from)
            if (at < 0) return -1
            gaps += at - from
            from = at + 1
        }
        return gaps
    }
}
