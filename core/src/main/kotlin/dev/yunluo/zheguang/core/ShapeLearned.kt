// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 字形输入（笔画 / 仓颉）里「这段码选过哪个字」的次数表。
 *
 * 笔画与仓颉的码推不出拼音，走不了拼音那套用户词置顶；这里按方案自己的码记一份，
 * 候选装配时把记得多的那几条提到最前。注音不走这里（它和拼音共用词库，直接吃拼音的置顶）。
 */
object ShapeLearned {

    /** 一行最多记到几次，够区分常用与否就行。 */
    const val MAX_COUNT = 99

    /** 一次最多把几个记住的词提到最前。 */
    const val PROMOTE_LIMIT = 3

    /** 表最多留多少行，超了先丢次数最少的。 */
    const val MAX_ROWS = 4000

    /** 读一行一条的 `码<TAB>词<TAB>次数`；坏行直接跳过。 */
    fun parse(text: String): MutableMap<String, MutableMap<String, Int>> {
        val table = LinkedHashMap<String, MutableMap<String, Int>>()
        for (line in text.lineSequence()) {
            val fields = line.split('\t')
            if (fields.size < 3) continue
            val count = fields[2].toIntOrNull() ?: continue
            if (fields[0].isEmpty() || fields[1].isEmpty() || count <= 0) continue
            table.getOrPut(fields[0]) { LinkedHashMap() }[fields[1]] = count.coerceAtMost(MAX_COUNT)
        }
        return table
    }

    /** 写回一行一条，按次数从多到少，超过 [MAX_ROWS] 就截断。 */
    fun serialize(table: Map<String, Map<String, Int>>): String = table.asSequence()
        .flatMap { (code, words) -> words.asSequence().map { Triple(code, it.key, it.value) } }
        .sortedWith(compareByDescending<Triple<String, String, Int>> { it.third }.thenBy { it.first })
        .take(MAX_ROWS)
        .joinToString("\n") { "${it.first}\t${it.second}\t${it.third}" }

    /** 记一次「这个码选中了这个词」。 */
    fun record(table: MutableMap<String, MutableMap<String, Int>>, code: String, word: String): Boolean {
        if (code.isEmpty() || word.isEmpty()) return false
        val words = table.getOrPut(code) { LinkedHashMap() }
        val next = ((words[word] ?: 0) + 1).coerceAtMost(MAX_COUNT)
        if (words[word] == next) return false
        words[word] = next
        return true
    }

    /** 撤销一次「这个码选中了这个词」（用于 5 秒内退格回滚误选）；减至 0 时移除条目。 */
    fun decrement(table: MutableMap<String, MutableMap<String, Int>>, code: String, word: String): Boolean {
        if (code.isEmpty() || word.isEmpty()) return false
        val words = table[code] ?: return false
        val cur = words[word] ?: return false
        if (cur <= 1) {
            words.remove(word)
            if (words.isEmpty()) table.remove(code)
        } else {
            words[word] = cur - 1
        }
        return true
    }

    /** 删掉一个词（长按删词时用），返回有没有动过表。 */
    fun forget(table: MutableMap<String, MutableMap<String, Int>>, word: String): Boolean {
        var changed = false
        for (words in table.values) {
            if (words.remove(word) != null) changed = true
        }
        table.entries.removeAll { it.value.isEmpty() }
        return changed
    }

    /**
     * 把这段码记过、而且本来就在候选里的词提到最前，其余顺序不动。
     *
     * 只认这一整段码（不做前缀匹配），所以不会把别的码的字串过来。
     */
    fun promote(
        candidates: List<String>,
        table: Map<String, Map<String, Int>>,
        code: String,
    ): List<String> {
        if (candidates.size < 2 || code.isEmpty()) return candidates
        val learned = table[code] ?: return candidates
        // 先挑出「这次候选里有的」再截断：记得多但这次没出现的词不该占名额
        val tops = learned.entries
            .sortedByDescending { it.value }
            .map { it.key }
            .filter { it in candidates }
            .take(PROMOTE_LIMIT)
        if (tops.isEmpty()) return candidates
        val head = ArrayList<String>(tops.size + candidates.size)
        head.addAll(tops)
        for (word in candidates) {
            if (word !in tops) head.add(word)
        }
        return head
    }
}
