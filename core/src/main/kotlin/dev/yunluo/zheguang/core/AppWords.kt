// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 按应用记本机打过的词：同一个应用里常打的词，下次在这个应用里优先出。
 *
 * 数据只来自本机输入，不上传；文件格式 `包名<TAB>词<TAB>次数`。
 */
class AppWords private constructor(
    private val counts: MutableMap<String, MutableMap<String, Int>>,
) {

    private val lock = Any()

    /** 记一次上屏；包名为空或词长不在词频上限内时忽略。 */
    fun record(packageName: String?, word: String) {
        // 按应用记的常用词也统一成简体，繁体模式下打的词与简体模式共用一份
        val simplified = HanVariant.toSimplified(word)
        if (packageName.isNullOrEmpty() || !validWord(simplified)) return
        synchronized(lock) {
            if (!counts.containsKey(packageName) && counts.size >= MAX_APPS) {
                evictSmallestApp(counts)
            }
            val row = counts.getOrPut(packageName) { HashMap() }
            if (!row.containsKey(simplified) && row.size >= MAX_WORDS) {
                evictSmallestWord(row)
            }
            row[simplified] = (row[simplified] ?: 0) + 1
        }
    }

    /** 这个应用里最常打的几个词，从多到少；[minCount] 用于过滤只偶然打过一两次的词。 */
    fun top(packageName: String?, limit: Int = MAX_CANDIDATES, minCount: Int = 1): List<String> {
        if (packageName.isNullOrEmpty()) return emptyList()
        val floor = minCount.coerceAtLeast(1)
        synchronized(lock) {
            return counts[packageName]
                ?.entries
                ?.filter { it.value >= floor }
                ?.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                ?.take(limit)
                ?.map { it.key }
                .orEmpty()
        }
    }

    /** 落盘文本。 */
    fun toText(): String = synchronized(lock) {
        buildString {
            for ((packageName, row) in counts) {
                for ((word, count) in row) {
                    append(packageName).append('\t').append(word).append('\t').append(count).append('\n')
                }
            }
        }
    }

    companion object {
        const val MAX_APPS = 200
        const val MAX_WORDS = 200
        const val MAX_CANDIDATES = 2
        const val MIN_PROMOTE_COUNT = 3

        fun empty(): AppWords = AppWords(HashMap())

        fun parse(text: String): AppWords {
            val counts = HashMap<String, MutableMap<String, Int>>()
            text.lineSequence().forEach { line ->
                val fields = line.split('\t')
                if (fields.size < 3) return@forEach
                val packageName = fields[0].trim()
                val word = HanVariant.toSimplified(fields[1].trim())
                val count = fields[2].trim().toIntOrNull() ?: return@forEach
                if (packageName.isEmpty() || !validWord(word) || count <= 0) return@forEach
                counts.getOrPut(packageName) { HashMap() }[word] = count
            }
            while (counts.size > MAX_APPS) evictSmallestApp(counts)
            for (row in counts.values) {
                while (row.size > MAX_WORDS) evictSmallestWord(row)
            }
            return AppWords(counts)
        }

        /** 两个汉字以上、不超过统计词长上限。 */
        private fun validWord(word: String): Boolean =
            word.length in 2..TypingStats.MAX_WORD_LENGTH && word.all { it in '一'..'鿿' }

        /** 淘汰总次数最少的应用。 */
        private fun evictSmallestApp(counts: MutableMap<String, MutableMap<String, Int>>) {
            val victim = counts.minByOrNull { it.value.values.sum() }?.key ?: return
            counts.remove(victim)
        }

        /** 淘汰次数最少的词。 */
        private fun evictSmallestWord(row: MutableMap<String, Int>) {
            val victim = row.minByOrNull { it.value }?.key ?: return
            row.remove(victim)
        }
    }
}
