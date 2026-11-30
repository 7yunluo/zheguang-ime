// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 日语按罗马音记下选过的词：同一串罗马音再打一遍时，选过的词排在假名候选前面。
 *
 * 一行一条 `罗马音<TAB>词<TAB>次数`；同一个读音里按最近选过的排在前面，次数用来淘汰。
 */
object JapaneseLearned {

    /** 一个读音最多记几个词。 */
    const val MAX_PER_CODE = 6

    /** 整份表最多记多少条。 */
    const val MAX_ENTRIES = 2000

    /** 一条最多记到几次。 */
    const val MAX_COUNT = 99

    data class Entry(val word: String, val count: Int)

    /** 解析 `罗马音<TAB>词<TAB>次数`，坏行跳过。 */
    fun parse(text: String): Map<String, List<Entry>> {
        val result = LinkedHashMap<String, MutableList<Entry>>()
        for (line in text.lineSequence()) {
            val parts = line.trimEnd().split('\t')
            if (parts.size < 2) continue
            val code = parts[0].trim()
            val word = parts[1].trim()
            if (code.isEmpty() || word.isEmpty()) continue
            val count = parts.getOrNull(2)?.toIntOrNull()?.coerceIn(1, MAX_COUNT) ?: 1
            val list = result.getOrPut(code) { ArrayList() }
            if (list.none { it.word == word }) list.add(Entry(word, count))
        }
        return result.mapValues { (_, list) -> list.take(MAX_PER_CODE) }
    }

    /** 编回文本，顺序与表里一致。 */
    fun encode(entries: Map<String, List<Entry>>): String = buildString {
        for ((code, list) in entries) {
            for (entry in list) {
                append(code).append('\t').append(entry.word).append('\t').append(entry.count).append('\n')
            }
        }
    }

    /** 记一次：这个读音下把它挪到最前，次数加一。 */
    fun add(entries: Map<String, List<Entry>>, code: String, word: String): Map<String, List<Entry>> {
        if (code.isEmpty() || word.isEmpty()) return entries
        val old = entries[code].orEmpty()
        val count = ((old.firstOrNull { it.word == word }?.count ?: 0) + 1).coerceAtMost(MAX_COUNT)
        val updated = ArrayList<Entry>(old.size + 1)
        updated.add(Entry(word, count))
        old.filterTo(updated) { it.word != word }
        val result = LinkedHashMap<String, List<Entry>>()
        result[code] = updated.take(MAX_PER_CODE)
        // 别的读音原样留着，新记的这一条排在最前
        for ((key, list) in entries) if (key != code) result[key] = list
        return trim(result)
    }

    /** 这个读音下选过的词，最近选的在最前。 */
    fun wordsFor(entries: Map<String, List<Entry>>, code: String): List<String> =
        entries[code].orEmpty().map { it.word }

    /** 超过总条数上限时按次数淘汰，次数相同的丢更早的。 */
    private fun trim(entries: Map<String, List<Entry>>): Map<String, List<Entry>> {
        val total = entries.values.sumOf { it.size }
        if (total <= MAX_ENTRIES) return entries
        val ranked = entries.flatMap { (code, list) -> list.map { code to it } }
            .sortedByDescending { it.second.count }
            .take(MAX_ENTRIES)
        val keep = ranked.toSet()
        val result = LinkedHashMap<String, List<Entry>>()
        for ((code, list) in entries) {
            val kept = list.filter { (code to it) in keep }
            if (kept.isNotEmpty()) result[code] = kept
        }
        return result
    }
}
