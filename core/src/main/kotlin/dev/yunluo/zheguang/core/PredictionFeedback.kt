// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 本机联想的曝光与点击：记「哪个上文里，哪条候选被摆出来过几次、被点过几次」。
 *
 * 摆过 [MIN_SHOWN_TO_DEMOTE] 次还一次没点的词，下次不再占位置；点过的词按点击率加分。
 * 只用本机数据、不联网，换输入框也留着（和用户词库一个层级，不进主题文件）。
 */
class PredictionFeedback private constructor(
    private val rows: LinkedHashMap<String, LinkedHashMap<String, Stat>> = LinkedHashMap(),
) {

    /** 一条候选在一个上文里的曝光与点击次数。 */
    class Stat(var shown: Int = 0, var clicks: Int = 0)

    /** 联想行显示了一批候选。 */
    @Synchronized
    fun recordShown(context: String, words: List<String>) {
        if (context.isEmpty() || words.isEmpty()) return
        val row = rows.getOrPut(context) { LinkedHashMap() }
        for (word in words) {
            if (word.isEmpty()) continue
            row.getOrPut(word) { Stat() }.shown++
        }
        trimRow(row)
        trimContexts()
    }

    /** 点了这个上文下的这条候选。 */
    @Synchronized
    fun recordClick(context: String, word: String) {
        if (context.isEmpty() || word.isEmpty()) return
        val row = rows.getOrPut(context) { LinkedHashMap() }
        row.getOrPut(word) { Stat() }.clicks++
    }

    /**
     * 这条词在这个上文里的调整系数：点过的按点击率加分，摆够次数没人点的降为 0（不再占位置），
     * 其余保持 1。
     */
    @Synchronized
    fun multiplier(context: String, word: String): Double {
        val stat = rows[context]?.get(word) ?: return 1.0
        if (stat.clicks > 0) {
            val rate = stat.clicks.toDouble() / maxOf(stat.shown, 1)
            return 1.0 + CLICK_BONUS * minOf(1.0, rate * 2)
        }
        return if (stat.shown >= MIN_SHOWN_TO_DEMOTE) 0.0 else 1.0
    }

    /** 这个上文一共摆过多少条、点过多少次，调试与设置页展示用。 */
    @Synchronized
    fun stats(context: String): Pair<Int, Int> {
        val row = rows[context] ?: return 0 to 0
        return row.values.sumOf { it.shown } to row.values.sumOf { it.clicks }
    }

    @Synchronized
    fun isEmpty(): Boolean = rows.isEmpty()

    /** 该上文下是否至少发生过一次用户点击（用来区分「从未用过预测栏」与「主动挑过预测词」）。 */
    @Synchronized
    fun hasAnyClick(context: String): Boolean =
        rows[context]?.values?.any { it.clicks > 0 } == true

    /** 一行一条：`上文<TAB>词<TAB>展示<TAB>点击`。 */
    @Synchronized
    fun toText(): String = buildString {
        for ((context, row) in rows) {
            for ((word, stat) in row) {
                append(context).append('\t').append(word).append('\t')
                append(stat.shown).append('\t').append(stat.clicks).append('\n')
            }
        }
    }

    /** 一行最多留这么多条，超出时先踢没被点过的。 */
    private fun trimRow(row: LinkedHashMap<String, Stat>) {
        if (row.size <= MAX_WORDS_PER_CONTEXT) return
        val drop = row.entries
            .sortedWith(compareBy<Map.Entry<String, Stat>> { it.value.clicks }.thenBy { it.value.shown })
            .take(row.size - MAX_WORDS_PER_CONTEXT)
        for (entry in drop) row.remove(entry.key)
    }

    /** 上文太多时先丢摆得最少的那些。 */
    private fun trimContexts() {
        if (rows.size <= MAX_CONTEXTS) return
        val drop = rows.entries
            .sortedBy { entry -> entry.value.values.sumOf { it.shown } }
            .take(rows.size - MAX_CONTEXTS)
        for (entry in drop) rows.remove(entry.key)
    }

    companion object {
        /** 摆够这么多次还一次没点就不再出。 */
        const val MIN_SHOWN_TO_DEMOTE = 12

        /** 点过的词最多加这么多。 */
        const val CLICK_BONUS = 0.8

        const val MAX_CONTEXTS = 4_000

        const val MAX_WORDS_PER_CONTEXT = 24

        fun empty(): PredictionFeedback = PredictionFeedback()

        fun parse(text: String): PredictionFeedback {
            val rows = LinkedHashMap<String, LinkedHashMap<String, Stat>>()
            for (line in text.lineSequence()) {
                if (line.isBlank()) continue
                val fields = line.split('\t')
                if (fields.size < 4) continue
                val shown = fields[2].toIntOrNull() ?: continue
                val clicks = fields[3].toIntOrNull() ?: continue
                val context = fields[0]
                val word = fields[1]
                if (context.isEmpty() || word.isEmpty()) continue
                rows.getOrPut(context) { LinkedHashMap() }[word] = Stat(shown, clicks)
            }
            return PredictionFeedback(rows)
        }
    }
}
