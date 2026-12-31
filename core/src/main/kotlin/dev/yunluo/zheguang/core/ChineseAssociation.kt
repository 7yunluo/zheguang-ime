// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.math.pow

/**
 * 中文与中英混合联想自学习：
 * - 记「上一个词 → 这个词」及 2–4 字后缀键，底层采用 45 天半衰期衰减 [WordPairs]；
 * - 支持中英跨语种词对（如 `提交 → PR`、`用 → Rust`、`VSCode → 插件`）；
 * - 支持 skip-gram `(w_{t-2}, _, w_t)`（权重 0.45）与原子退格回滚 [decrement]；
 * - 叠加 30 分钟会话内热启动加权，实现新习惯 1 次上屏即可热身召回。
 */
class ChineseAssociation private constructor(
    private val pairs: WordPairs,
) {

    private val lock = Any()

    /** 本会话内刚出现过的词对时间戳（毫秒），用于新习惯热启动加权，不落盘。 */
    private val recentSessionPairs = LinkedHashMap<String, HashMap<String, Long>>(64, 0.75f, true)

    /** 记一次上屏（纯汉字词或安全英文/技术词）。 */
    fun record(previous: String, word: String) {
        recordAll(null, previous, word)
    }

    /**
     * 记一次上屏：[context] 与 [previous] 各自的整词和 2-4 字汉字后缀去重后各记一次，
     * 并可选记录 skip-gram `(prevPrev, _, word)`。
     *
     * 返回是否真的记下了词对。
     */
    fun recordAll(
        context: String?,
        previous: String?,
        word: String,
        prevPrev: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val trimmedWord = word.trim()
        if (!isValidTargetWord(trimmedWord)) return false
        val keys = LinkedHashSet<String>()
        fun addKeys(text: String?) {
            if (text.isNullOrBlank()) return
            val t = text.trim()
            if (isPureHan(t)) {
                if (t.length > TypingStats.MAX_WORD_LENGTH) return
                keys.add(t)
                for (length in 2..minOf(MAX_SUFFIX, t.length - 1)) {
                    keys.add(t.takeLast(length))
                }
            } else if (EnglishLearned.isLearnableToken(t)) {
                keys.add(t)
            }
        }
        addKeys(context)
        addKeys(previous)
        val validSkipPrev = prevPrev?.trim()?.takeIf {
            (isPureHan(it) && it.length in 1..TypingStats.MAX_WORD_LENGTH) || EnglishLearned.isLearnableToken(it)
        }
        if (keys.isEmpty() && validSkipPrev == null) return false
        val nowSec = nowMs / 1000L
        synchronized(lock) {
            for (key in keys) {
                pairs.record(key, trimmedWord, nowSec)
                val simpKey = HanVariant.toSimplified(key)
                val simpWord = HanVariant.toSimplified(trimmedWord)
                val allowHot = simpKey != simpWord || (simpKey.length == 1 && isPureHan(simpKey))
                if (simpKey.isNotEmpty() && simpWord.isNotEmpty() && allowHot) {
                    val row = recentSessionPairs.getOrPut(simpKey) { HashMap() }
                    row[simpWord] = nowMs
                    if (row.size > WordPairs.MAX_NEXT) {
                        val oldest = row.minByOrNull { it.value }?.key
                        if (oldest != null) row.remove(oldest)
                    }
                    while (recentSessionPairs.size > MAX_SESSION_PREFIXES) {
                        val eldest = recentSessionPairs.keys.firstOrNull() ?: break
                        recentSessionPairs.remove(eldest)
                    }
                }
            }
            if (validSkipPrev != null && validSkipPrev != previous?.trim()) {
                pairs.recordSkip(validSkipPrev, trimmedWord, nowSec)
            }
        }
        return true
    }

    /** 原子回滚刚记录的误上屏词对（配合退格回滚防止误词污染）。 */
    fun decrement(
        context: String?,
        previous: String?,
        word: String,
        nowSec: Long = System.currentTimeMillis() / 1000L,
    ) {
        val trimmedWord = word.trim()
        if (trimmedWord.isEmpty()) return
        val keys = LinkedHashSet<String>()
        fun addKeys(text: String?) {
            if (text.isNullOrBlank()) return
            val t = text.trim()
            if (isPureHan(t)) {
                if (t.length > TypingStats.MAX_WORD_LENGTH) return
                keys.add(t)
                for (length in 2..minOf(MAX_SUFFIX, t.length - 1)) {
                    keys.add(t.takeLast(length))
                }
            } else if (EnglishLearned.isLearnableToken(t)) {
                keys.add(t)
            }
        }
        addKeys(context)
        addKeys(previous)
        if (keys.isEmpty()) return
        val simpWord = HanVariant.toSimplified(trimmedWord)
        synchronized(lock) {
            for (key in keys) {
                pairs.decrement(key, trimmedWord, 1.0, nowSec)
                val simpKey = HanVariant.toSimplified(key)
                recentSessionPairs[simpKey]?.remove(simpWord)
            }
        }
    }

    /** 从整词往 1 字后缀回退，返回第一个有结果的后继词表。 */
    fun candidates(previous: String, limit: Int = WordPairs.MAX_CANDIDATES): List<String> =
        candidateScores(previous, limit).map { it.first }

    /** 同 [candidates]，但带上每个后继词的次数。 */
    fun candidateScores(previous: String, limit: Int = WordPairs.MAX_CANDIDATES): List<Pair<String, Int>> {
        synchronized(lock) {
            val key = resolvedKey(previous) ?: return emptyList()
            return pairs.candidatesWithCounts(key, limit)
        }
    }

    /**
     * 级联后缀回退得分：从整词逐级回退到 1 字后缀，合并多层 45 天衰减个人词对并按 Stupid-Backoff 衰减，
     * 同时叠加当前会话内热启动奖励与可选 skip-gram `(prevPrev, _, word)`（权重 0.45）。
     */
    fun cascadingScores(
        previous: String,
        limit: Int = WordPairs.MAX_CANDIDATES,
        nowMs: Long = System.currentTimeMillis(),
        prevPrev: String? = null,
    ): List<Pair<String, Double>> {
        if (previous.isEmpty() || limit <= 0) return emptyList()
        val simpPrev = HanVariant.toSimplified(previous.trim())
        val nowSec = nowMs / 1000L
        synchronized(lock) {
            val candidateKeys = ArrayList<Pair<String, Int>>(MAX_SUFFIX + 1)
            candidateKeys.add(simpPrev to simpPrev.length)
            if (isPureHan(simpPrev)) {
                for (length in minOf(MAX_SUFFIX, simpPrev.length - 1) downTo 1) {
                    candidateKeys.add(simpPrev.takeLast(length) to length)
                }
            }
            val scores = LinkedHashMap<String, Double>()
            var matchedLongest = -1
            for ((key, len) in candidateKeys) {
                val total = pairs.decayedObservations(key, nowSec)
                if (total <= 0.0) continue
                if (matchedLongest < 0) matchedLongest = len
                val dropped = (matchedLongest - len).coerceAtLeast(0)
                val backoff = if (len == 1 && simpPrev.length > 1) {
                    SINGLE_CHAR_BACKOFF * SUFFIX_BACKOFF.pow((dropped - 1).coerceAtLeast(0))
                } else {
                    SUFFIX_BACKOFF.pow(dropped)
                }
                val sessionRow = recentSessionPairs[key]
                for ((word, decayedWeight) in pairs.decayedCandidates(key, limit, nowSec)) {
                    var effectiveCount = decayedWeight
                    var effectiveTotal = total
                    val recentAt = sessionRow?.get(word)
                    if (recentAt != null && nowMs >= recentAt && nowMs - recentAt <= SESSION_WINDOW_MS) {
                        val boost = SESSION_HOT_BOOST * 0.5.pow((nowMs - recentAt).toDouble() / SESSION_HALF_LIFE_MS)
                        effectiveCount += boost
                        effectiveTotal += boost
                    }
                    val prob = (effectiveCount / effectiveTotal) * backoff
                    if (prob > (scores[word] ?: 0.0)) {
                        scores[word] = prob
                    }
                }
                if (scores.size >= limit && len <= 2) break
            }

            // 叠加 skip-gram (w_{t-2}, _, w_t) 信号
            if (!prevPrev.isNullOrBlank()) {
                val skipKey = HanVariant.toSimplified(prevPrev.trim())
                val skipTotal = pairs.skipObservations(skipKey, nowSec)
                if (skipTotal > 0.0) {
                    for ((word, w) in pairs.skipCandidates(skipKey, limit, nowSec)) {
                        val prob = (w / (skipTotal + 1.0)) * WordPairs.SKIP_WEIGHT
                        if (prob > (scores[word] ?: 0.0)) {
                            scores[word] = prob
                        }
                    }
                }
            }

            return scores.entries
                .sortedByDescending { it.value }
                .take(limit)
                .map { it.key to it.value }
        }
    }

    /** 这个上下文一共被记过多少次。 */
    fun observations(previous: String): Int {
        synchronized(lock) {
            val key = resolvedKey(previous) ?: return 0
            return pairs.observations(key)
        }
    }

    /** 精确词对次数（前词 3 字及以上未命中时自动回退查末尾 2 字后缀），供语音同音上下文纠错使用。 */
    fun pairCount(previous: String, next: String): Int {
        if (previous.isEmpty() || next.isEmpty()) return 0
        synchronized(lock) {
            val exact = pairs.countOf(previous, next)
            if (exact > 0) return exact
            if (previous.length >= 3 && isPureHan(previous)) {
                return pairs.countOf(previous.takeLast(2), next)
            }
            return 0
        }
    }

    /** 提取 [text] 中涉及的 2 字个人强搭配（`count >= minCount`，编码为 `prev\tnext` 传给推理进程）。 */
    fun relevantTwoCharPairsForText(
        text: String,
        minCount: Int = 2,
        perPrefixLimit: Int = 8,
        maxTotal: Int = 128,
    ): List<String> {
        if (text.length < 4 || maxTotal <= 0) return emptyList()
        val seenPrev = HashSet<String>(16)
        val out = ArrayList<String>(16)
        synchronized(lock) {
            for (i in 0..text.length - 4) {
                if (text[i] !in '\u4E00'..'\u9FFF' || text[i + 1] !in '\u4E00'..'\u9FFF') continue
                val prev2 = text.substring(i, i + 2)
                if (!seenPrev.add(prev2)) continue
                var kept = 0
                for ((next, cnt) in pairs.candidatesWithCounts(prev2, perPrefixLimit * 2)) {
                    if (cnt < minCount) continue
                    if (next.length == 2 && next.all { it in '\u4E00'..'\u9FFF' }) {
                        out.add("$prev2\t$next")
                        kept++
                        if (kept >= perPrefixLimit || out.size >= maxTotal) break
                    }
                }
                if (out.size >= maxTotal) break
            }
        }
        return out
    }

    /** 整词优先、逐级回退到 1 字后缀，返回第一个有记录的前缀。 */
    private fun resolvedKey(previous: String): String? {
        if (previous.isEmpty()) return null
        if (pairs.observations(previous) > 0) return previous
        if (isPureHan(previous)) {
            for (length in minOf(MAX_SUFFIX, previous.length - 1) downTo 1) {
                val key = previous.takeLast(length)
                if (pairs.observations(key) > 0) return key
            }
        }
        return null
    }

    private fun isPureHan(text: String): Boolean =
        text.isNotEmpty() && text.all { it in '\u4E00'..'\u9FFF' }

    private fun isValidTargetWord(word: String): Boolean {
        if (word.isEmpty()) return false
        if (isPureHan(word)) return word.length <= TypingStats.MAX_WORD_LENGTH
        return EnglishLearned.isLearnableToken(word)
    }

    /** 落盘文本，格式同 [WordPairs]。 */
    fun toText(): String = synchronized(lock) { pairs.toText() }

    companion object {
        /** 后缀键最多记几个字。 */
        const val MAX_SUFFIX = 4

        private const val SUFFIX_BACKOFF = 0.45
        private const val SINGLE_CHAR_BACKOFF = 0.18
        private const val MAX_SESSION_PREFIXES = 128
        private const val SESSION_HOT_BOOST = 1.5
        private const val SESSION_HALF_LIFE_MS = 10 * 60_000.0
        private const val SESSION_WINDOW_MS = 30 * 60_000L

        fun empty(): ChineseAssociation = ChineseAssociation(WordPairs.empty())

        fun parse(text: String): ChineseAssociation = ChineseAssociation(WordPairs.parse(text))
    }
}
