// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 按上文调整候选顺序：只在读音相同的候选之间换位置，不新增也不删除候选。
 *
 * 一是读音相同的候选占用的编码键数一样，换顺序不会影响气泡与部分选字对音节的计算；
 * 二是每条候选只在自己那一组的原有格子里挪，别的候选绝对位置不变。
 * 读音取不到的候选原地不动，免得把不同切分的候选混成一组。
 */
object ContextReorder {

    /**
     * [candidates] 是引擎原序，[spellingOf] 给出每条候选的读音（空串表示取不到），
     * [evidence] 给出这条候选在当前上文字境下的得分，越大越该靠前，0 表示没有上文证据。
     */
    fun reorder(
        candidates: List<String>,
        spellingOf: (String) -> String,
        evidence: (String) -> Double,
    ): List<String> {
        if (candidates.size < 2) return candidates
        val groups = LinkedHashMap<String, MutableList<Int>>()
        for (index in candidates.indices) {
            val spelling = spellingOf(candidates[index])
            if (spelling.isEmpty()) continue
            groups.getOrPut(spelling) { ArrayList() }.add(index)
        }
        if (groups.values.none { it.size > 1 }) return candidates
        val scores = HashMap<Int, Double>(candidates.size)
        for (index in candidates.indices) {
            val score = evidence(candidates[index])
            if (score > 0.0) scores[index] = score
        }
        if (scores.isEmpty()) return candidates
        val output = candidates.toMutableList()
        for (slots in groups.values) {
            if (slots.size < 2) continue
            // 有上文证据的按分排在组内前面，其余保持引擎原序
            val ordered = slots.sortedWith(
                compareByDescending<Int> { scores[it] ?: 0.0 }.thenBy { it },
            )
            if (ordered == slots) continue
            for (position in slots.indices) output[slots[position]] = candidates[ordered[position]]
        }
        return output
    }

    /**
     * 在同读音调序的基础上，对首段等长（纯汉字字数 == [expectedSyllables] ≥ 2）的全消耗整词候选做跨读音上文提权。
     *
     * 例如上屏「人工智能」后输入简拼 `fz`，`负责` 与 `发展` 读音不同但同为消耗整串的 2 字候选；
     * 当 `发展` 的上文续写证据显著（≥ [minWholeWordEvidence]）时将其提到同长整词前面，且绝不越过 [pinned] 用户置顶词，
     * 也不触碰单字或短于 [expectedSyllables] 的部分选字候选，确保气泡与音节切分计算零副作用。
     */
    fun reorderWithWholeWordBoost(
        candidates: List<String>,
        expectedSyllables: Int,
        pinned: Set<String> = emptySet(),
        spellingOf: (String) -> String,
        evidence: (String) -> Double,
        minWholeWordEvidence: Double = 0.14,
    ): List<String> {
        val base = reorder(candidates, spellingOf, evidence)
        if (expectedSyllables < 2 || base.size < 2) return base

        var start = 0
        while (start < base.size && base[start] in pinned) {
            start++
        }
        val limit = minOf(base.size, start + MAX_WHOLE_WORD_WINDOW)
        var end = start
        while (end < limit && pureHanLength(base[end]) == expectedSyllables) {
            end++
        }
        if (end - start < 2) return base

        val leadScore = evidence(base[start])
        var hasStronger = false
        for (idx in (start + 1) until end) {
            val s = evidence(base[idx])
            if (s >= minWholeWordEvidence && s > leadScore + MIN_LEAD_MARGIN) {
                hasStronger = true
                break
            }
        }
        if (!hasStronger) return base

        val boosted = ArrayList<Int>()
        val rest = ArrayList<Int>(end - start)
        for (idx in start until end) {
            val s = evidence(base[idx])
            if (s >= minWholeWordEvidence) {
                boosted.add(idx)
            } else {
                rest.add(idx)
            }
        }
        if (boosted.isEmpty()) return base
        boosted.sortWith(compareByDescending<Int> { evidence(base[it]) }.thenBy { it })

        val out = base.toMutableList()
        var cursor = start
        for (idx in boosted) out[cursor++] = base[idx]
        for (idx in rest) out[cursor++] = base[idx]
        return out
    }

    private const val MAX_WHOLE_WORD_WINDOW = 16
    private const val MIN_LEAD_MARGIN = 0.06

    private fun pureHanLength(word: String): Int {
        if (word.isEmpty()) return -1
        var count = 0
        var i = 0
        while (i < word.length) {
            val cp = word.codePointAt(i)
            val isHan = cp in 0x4E00..0x9FFF || cp in 0x3400..0x4DBF || cp in 0x20000..0x3FFFF
            if (!isHan) return -1
            count++
            i += Character.charCount(cp)
        }
        return count
    }
}
