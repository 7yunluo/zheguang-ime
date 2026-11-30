// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import kotlin.math.sqrt

/**
 * 手写候选的边用边学：用户点选过的字按笔迹特征存成模板，下次相近的笔迹优先出它。
 *
 * 特征与生僻字模板同一套（模型输出开方归一化后取最大的几十项），所以模板和模型强绑定，
 * 换模型（含量化）必须清空重学。
 */
class UserHandwritingTemplates private constructor(
    private val items: MutableList<Item>,
) {

    /** 一条模板：这个字 + 它的笔迹特征。 */
    data class Item(val word: String, val entries: List<Pair<Int, Float>>)

    /** 表里有多少条模板。 */
    val count: Int get() = items.size

    /** 学会一个字；同一个字超过 [MAX_PER_WORD] 条时丢掉最旧的那条。 */
    fun add(word: String, entries: List<Pair<Int, Float>>) {
        if (word.isEmpty() || entries.isEmpty()) return
        items += Item(word, entries)
        val same = items.indices.filter { items[it].word == word }
        if (same.size > MAX_PER_WORD) {
            for (index in same.take(same.size - MAX_PER_WORD).reversed()) items.removeAt(index)
        }
        while (items.size > MAX_TOTAL) items.removeAt(0)
    }

    /** 删掉某个字的模板；[word] 为空表示全清。返回有没有改动。 */
    fun remove(word: String): Boolean {
        if (word.isEmpty()) {
            val had = items.isNotEmpty()
            items.clear()
            return had
        }
        return items.removeAll { it.word == word }
    }

    /** 和查询最像的字：同一个字取最像的一条，相似度不低于 [minSimilarity]，降序。 */
    fun match(
        query: List<Pair<Int, Float>>,
        limit: Int,
        minSimilarity: Float,
    ): List<Pair<String, Float>> {
        if (query.isEmpty() || items.isEmpty() || limit <= 0) return emptyList()
        val values = HashMap<Int, Float>(query.size)
        var square = 0f
        for ((dimension, value) in query) {
            values[dimension] = value
            square += value * value
        }
        val norm = sqrt(square).coerceAtLeast(1e-6f)
        val best = HashMap<String, Float>()
        for (item in items) {
            var dot = 0f
            for ((dimension, value) in item.entries) {
                dot += (values[dimension] ?: 0f) * value
            }
            val score = dot / norm
            if (score < minSimilarity) continue
            val current = best[item.word]
            if (current == null || score > current) best[item.word] = score
        }
        return best.entries.sortedByDescending { it.value }.take(limit).map { it.key to it.value }
    }

    /** 存成一行一条的文本：`字<TAB>类号,数值;类号,数值…`。 */
    fun serialize(): String = items.joinToString("\n") { item ->
        item.word + "\t" + item.entries.joinToString(";") { (dimension, value) -> "$dimension,$value" }
    }

    companion object {

        /** 每个字最多留几条模板。 */
        const val MAX_PER_WORD = 4

        /** 整张表最多多少条。 */
        const val MAX_TOTAL = 2_000

        /** 匹配时至少要有多像才算「就是它」。自己写同一个字，比生僻字模板的门限要严。 */
        const val MIN_SIMILARITY = 0.85f

        /** 一次最多补几个学过的字。 */
        const val MAX_MATCHES = 3

        fun empty(): UserHandwritingTemplates = UserHandwritingTemplates(ArrayList())

        /** 读回模板表；坏行跳过，读不到任何条目时给空表。 */
        fun parse(text: String): UserHandwritingTemplates {
            val items = ArrayList<Item>()
            for (line in text.lineSequence()) {
                val tab = line.indexOf('\t')
                if (tab <= 0) continue
                val word = line.substring(0, tab)
                if (word.isEmpty()) continue
                val entries = line.substring(tab + 1)
                    .split(';')
                    .mapNotNull { part ->
                        val comma = part.indexOf(',')
                        if (comma <= 0) return@mapNotNull null
                        val dimension = part.substring(0, comma).toIntOrNull() ?: return@mapNotNull null
                        val value = part.substring(comma + 1).toFloatOrNull() ?: return@mapNotNull null
                        dimension to value
                    }
                if (entries.isNotEmpty()) items += Item(word, entries)
            }
            return UserHandwritingTemplates(items.takeLast(MAX_TOTAL).toMutableList())
        }
    }
}

/** 把模型原始输出压成模板特征：开方归一化后取最大的若干项，与生僻字模板同一口径。 */
object HandwritingFeatures {

    /**
     * [raw] 是「类序号 + 概率」按概率降序的前几百项，返回前 [keep] 项（类序号 + 归一化数值）。
     */
    fun templateEntries(
        raw: List<Pair<Int, Float>>,
        keep: Int = RareHandwritingTemplates.KEEP,
    ): List<Pair<Int, Float>> {
        if (raw.isEmpty() || keep <= 0) return emptyList()
        val top = raw.asSequence()
            .take(RareHandwritingTemplates.QUERY_TOP)
            .filter { it.second > 0f && it.second.isFinite() && it.first >= 0 }
            .toList()
        if (top.isEmpty()) return emptyList()
        val values = top.map { (index, probability) -> index to sqrt(probability) }
        var square = 0f
        for ((_, value) in values) square += value * value
        val norm = sqrt(square).coerceAtLeast(1e-6f)
        return values.take(keep).map { (index, value) -> index to value / norm }
    }
}
