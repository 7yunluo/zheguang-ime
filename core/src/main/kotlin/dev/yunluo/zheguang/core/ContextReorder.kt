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
}
