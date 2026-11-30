// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 中文联想自学习：记「上一个词 → 这个词」，并额外记 2-4 字后缀键，
 * 让「中国政府」这类多字词组上屏后，输入「政府」也能接出后继词。
 */
class ChineseAssociation private constructor(
    private val pairs: WordPairs,
) {

    private val lock = Any()

    /** 记一次中文上屏，两个词都必须是纯汉字。 */
    fun record(previous: String, word: String) {
        recordAll(null, previous, word)
    }

    /**
     * 记一次上屏：[context] 与 [previous] 各自的整词和 2-4 字后缀去重后各记一次。
     *
     * 返回是否真的记下了词对。
     */
    fun recordAll(context: String?, previous: String?, word: String): Boolean {
        if (word.isEmpty() || word.length > TypingStats.MAX_WORD_LENGTH) return false
        if (word.any { it !in '一'..'鿿' }) return false
        val keys = LinkedHashSet<String>()
        fun addKeys(text: String?) {
            if (text.isNullOrEmpty() || text.length > TypingStats.MAX_WORD_LENGTH) return
            keys.add(text)
            for (length in 2..minOf(MAX_SUFFIX, text.length - 1)) {
                keys.add(text.takeLast(length))
            }
        }
        addKeys(context)
        addKeys(previous)
        if (keys.isEmpty()) return false
        synchronized(lock) {
            for (key in keys) pairs.record(key, word)
        }
        return true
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

    /** 这个上下文一共被记过多少次。 */
    fun observations(previous: String): Int {
        synchronized(lock) {
            val key = resolvedKey(previous) ?: return 0
            return pairs.observations(key)
        }
    }

    /** 整词优先、逐级回退到 1 字后缀，返回第一个有记录的前缀。 */
    private fun resolvedKey(previous: String): String? {
        if (previous.isEmpty()) return null
        if (pairs.observations(previous) > 0) return previous
        for (length in minOf(MAX_SUFFIX, previous.length - 1) downTo 1) {
            val key = previous.takeLast(length)
            if (pairs.observations(key) > 0) return key
        }
        return null
    }

    /** 落盘文本，格式同 [WordPairs]。 */
    fun toText(): String = synchronized(lock) { pairs.toText() }

    companion object {
        /** 后缀键最多记几个字。 */
        const val MAX_SUFFIX = 4

        fun empty(): ChineseAssociation = ChineseAssociation(WordPairs.empty())

        fun parse(text: String): ChineseAssociation = ChineseAssociation(WordPairs.parse(text))
    }
}
