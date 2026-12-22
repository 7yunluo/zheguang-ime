// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 上屏词对计数：记「上一个词 → 这个词」出现过几次，用来给英文联想排候选。
 *
 * 数据只来自本机输入，没有随包语料，所以打过几次之后才有可用的联想。
 */
class WordPairs private constructor(
    private val counts: MutableMap<String, MutableMap<String, Int>>,
) {

    private val lock = Any()

    /** 记一次上屏，两个词都有内容才记。 */
    fun record(previous: String, word: String) {
        // 词对统一按简体记，繁体模式打出来的词与简体模式共用同一份
        val from = HanVariant.toSimplified(previous)
        val next = HanVariant.toSimplified(word)
        if (from.isEmpty() || next.isEmpty() || from == next) return
        synchronized(lock) {
            if (!counts.containsKey(from) && counts.size >= MAX_PREFIXES) {
                evictSmallestPrefix(counts)
            }
            val row = counts.getOrPut(from) { HashMap() }
            if (row.size >= MAX_NEXT && !row.containsKey(next)) {
                val victim = row.minByOrNull { it.value }
                if (victim != null) {
                    if (victim.value > 1) {
                        for (entry in row.entries) {
                            entry.setValue((entry.value - 1).coerceAtLeast(1))
                        }
                    }
                    row.remove(victim.key)
                }
            }
            row[next] = (row[next] ?: 0) + 1
        }
    }

    /** 某个词后面最常接的几个词与次数，从多到少。 */
    fun candidatesWithCounts(previous: String, limit: Int = MAX_CANDIDATES): List<Pair<String, Int>> =
        synchronized(lock) {
            counts[HanVariant.toSimplified(previous)]
                ?.entries
                ?.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                ?.take(limit)
                ?.map { it.key to it.value }
                .orEmpty()
        }

    /** 某个词后面最常接的几个词，从多到少。 */
    fun candidates(previous: String, limit: Int = MAX_CANDIDATES): List<String> =
        candidatesWithCounts(previous, limit).map { it.first }

    /** 某个词作为前缀时记录的总次数，用来判断个人联想有多可信。 */
    fun observations(previous: String): Int = synchronized(lock) {
        counts[HanVariant.toSimplified(previous)]?.values?.sum() ?: 0
    }

    /** 精确词对（前词 → 后词）的累计出现次数。 */
    fun countOf(previous: String, next: String): Int {
        if (previous.isEmpty() || next.isEmpty()) return 0
        val from = HanVariant.toSimplified(previous)
        val to = HanVariant.toSimplified(next)
        return synchronized(lock) {
            counts[from]?.get(to) ?: 0
        }
    }

    /** 落盘用的文本，一行一条「前词 TAB 后词 TAB 次数」。 */
    fun toText(): String = synchronized(lock) {
        buildString {
            // 每个前缀的总数先算好，避免排序比较时反复求和
            val ranked = ArrayList<Pair<Int, Map.Entry<String, MutableMap<String, Int>>>>(counts.size)
            for (entry in counts.entries) {
                var total = 0
                for (count in entry.value.values) total += count
                ranked.add(total to entry)
            }
            ranked.sortWith(compareByDescending { it.first })
            val keptCount = if (ranked.size > MAX_PREFIXES) MAX_PREFIXES else ranked.size
            for (index in 0 until keptCount) {
                val entry = ranked[index].second
                for ((word, count) in entry.value) {
                    append(entry.key).append('\t').append(word).append('\t').append(count).append('\n')
                }
            }
        }
    }

    companion object {
        /** 一个前缀最多记几个后继词。 */
        const val MAX_NEXT = 16

        /** 一次最多给几个联想候选。 */
        const val MAX_CANDIDATES = 12

        /** 最多保留几个前缀。 */
        const val MAX_PREFIXES = 12_000

        fun empty(): WordPairs = WordPairs(HashMap())

        /** 读回落盘文本，坏行直接丢掉。 */
        fun parse(text: String): WordPairs {
            val counts = HashMap<String, MutableMap<String, Int>>()
            text.lineSequence().forEach { line ->
                val fields = line.split('\t')
                if (fields.size < 3) return@forEach
                // 老数据里可能留着繁体词对，读进来先归一，落盘时自然就合掉了
                val previous = HanVariant.toSimplified(fields[0].trim())
                val word = HanVariant.toSimplified(fields[1].trim())
                val count = fields[2].trim().toIntOrNull() ?: return@forEach
                if (previous.isEmpty() || word.isEmpty() || count <= 0) return@forEach
                counts.getOrPut(previous) { HashMap() }[word] = count
            }
            while (counts.size > MAX_PREFIXES) evictSmallestPrefix(counts)
            return WordPairs(counts)
        }

        /** 淘汰总次数最少的前缀。 */
        private fun evictSmallestPrefix(counts: MutableMap<String, MutableMap<String, Int>>) {
            val victim = counts.minByOrNull { it.value.values.sum() }?.key ?: return
            counts.remove(victim)
        }
    }
}
