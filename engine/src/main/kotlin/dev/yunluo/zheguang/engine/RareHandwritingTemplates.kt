// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * 手写生僻字模板：模型字表外的字靠笔顺模板补召回。
 *
 * 做法与 CyIME 一致——把模型输出（概率最高的 [QUERY_TOP] 类开方归一化）当特征，和每个生僻字的模板比余弦。
 * 模板由 `engine-handwriting/tools/build_rare_templates.py` 用**同一份模型**生成，换模型（含量化）必须重跑。
 */
class RareHandwritingTemplates private constructor(
    private val labels: String,
    private val labelOf: IntArray,
    private val cls: ShortArray,
    private val vals: ByteArray,
    private val keep: Int,
    private val bucketStart: IntArray,
    private val bucketItems: IntArray,
) {

    /** 表里有多少条模板。 */
    val templateCount: Int get() = labelOf.size

    /**
     * 和查询最像的生僻字。
     *
     * [raw] 是「类序号 + 概率」按概率降序的前几百项；返回（字、余弦）降序，同一个字取最像的一条。
     */
    fun match(
        raw: List<Pair<Int, Float>>,
        limit: Int,
        minSimilarity: Float,
    ): List<Pair<String, Float>> {
        if (raw.isEmpty() || limit <= 0) return emptyList()
        val top = raw.asSequence()
            .take(QUERY_TOP)
            .filter { it.second > 0f && it.second.isFinite() && it.first >= 0 }
            .toList()
        if (top.isEmpty()) return emptyList()
        val size = maxOf(bucketStart.size - 1, top.maxOf { it.first } + 1)
        val query = FloatArray(size)
        var square = 0f
        for ((index, probability) in top) {
            if (index >= size) continue
            val value = sqrt(probability)
            query[index] = value
            square += value * value
        }
        val norm = sqrt(square).coerceAtLeast(1e-6f)
        val best = HashMap<Int, Float>()
        for ((index, _) in top.take(BUCKET_TOP)) {
            if (index + 1 >= bucketStart.size) continue
            for (slot in bucketStart[index] until bucketStart[index + 1]) {
                val template = bucketItems[slot]
                val base = template * keep
                var dot = 0f
                for (k in 0 until keep) {
                    val dimension = cls[base + k].toInt() and 0xFFFF
                    if (dimension >= size) continue
                    dot += query[dimension] * ((vals[base + k].toInt() and 0xFF) / 255f)
                }
                val score = dot / norm
                if (score < minSimilarity) continue
                val label = labelOf[template]
                val current = best[label]
                if (current == null || score > current) best[label] = score
            }
        }
        return best.entries
            .sortedByDescending { it.value }
            .take(limit)
            .mapNotNull { entry -> textOf(entry.key)?.let { it to entry.value } }
    }

    private fun textOf(label: Int): String? =
        if (label in labels.indices) labels[label].toString() else null

    companion object {

        /** 查询时取模型概率最高的多少类做特征。 */
        const val QUERY_TOP = 320

        /** 只在查询的前多少类里找模板（模板按首位类分桶）。 */
        const val BUCKET_TOP = 32

        /** 模板存多少项。 */
        const val KEEP = 32

        /**
         * 解出模板表；数据长度或项数对不上时返回 null（当作没有模板，手写照旧只是不出生僻字）。
         *
         * [bin] 每条 = `uint16 字序号` + [keep] 组 `(uint16 类序号, uint8 数值×255)`，小端。
         */
        fun decode(labels: String, keep: Int, bin: ByteArray): RareHandwritingTemplates? {
            if (labels.isEmpty() || keep <= 0) return null
            val record = 2 + keep * 3
            if (bin.isEmpty() || bin.size % record != 0) return null
            val count = bin.size / record
            val buffer = ByteBuffer.wrap(bin).order(ByteOrder.LITTLE_ENDIAN)
            val labelOf = IntArray(count)
            val cls = ShortArray(count * keep)
            val vals = ByteArray(count * keep)
            var maxClass = 0
            for (template in 0 until count) {
                labelOf[template] = buffer.short.toInt() and 0xFFFF
                for (k in 0 until keep) {
                    val dimension = buffer.short.toInt() and 0xFFFF
                    cls[template * keep + k] = dimension.toShort()
                    vals[template * keep + k] = buffer.get()
                    if (dimension > maxClass) maxClass = dimension
                }
            }
            val start = IntArray(maxClass + 2)
            for (template in 0 until count) {
                val first = cls[template * keep].toInt() and 0xFFFF
                start[first + 1]++
            }
            for (index in 1 until start.size) start[index] += start[index - 1]
            val items = IntArray(count)
            val cursor = start.copyOf()
            for (template in 0 until count) {
                val first = cls[template * keep].toInt() and 0xFFFF
                items[cursor[first]++] = template
            }
            return RareHandwritingTemplates(labels, labelOf, cls, vals, keep, start, items)
        }
    }
}
