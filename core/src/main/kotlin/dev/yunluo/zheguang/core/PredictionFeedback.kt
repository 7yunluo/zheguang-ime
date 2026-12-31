// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 本机联想的曝光与点击反馈（Empirical Bayes Beta-Binomial 平滑点击率 + 30 天时间衰减）：
 *
 * - 使用先验 `Beta(α0 = 0.6, β0 = 5.4)`（基准点击率 10%）对稀疏曝光/点击平滑估计；
 * - 未点击的高曝光词平滑衰减至软底限 [MIN_MULTIPLIER]（0.25），绝不永久硬杀归零；
 * - 点击率高于先验的词按后验点击率平滑加分至 `1 + CLICK_BONUS`（1.8x）；
 * - 曝光与点击按 30 天半衰期懒惰衰减，老习惯不锁死新偏好，兼容旧 4 列与新 5 列 TSV 落盘格式。
 */
class PredictionFeedback private constructor(
    private val rows: LinkedHashMap<String, LinkedHashMap<String, Stat>> = LinkedHashMap(),
) {

    /** 一条候选在一个上文里的衰减曝光与点击计数。 */
    class Stat(
        var shown: Double = 0.0,
        var clicks: Double = 0.0,
        var lastSec: Long = currentUnixSec(),
    )

    /** 联想行显示了一批候选。 */
    @Synchronized
    fun recordShown(
        context: String,
        words: List<String>,
        nowSec: Long = currentUnixSec(),
    ) {
        if (context.isEmpty() || words.isEmpty()) return
        val row = rows.getOrPut(context) { LinkedHashMap() }
        for (word in words) {
            if (word.isEmpty()) continue
            val stat = row.getOrPut(word) { Stat(0.0, 0.0, nowSec) }
            val factor = decayFactor(stat.lastSec, nowSec)
            stat.shown = (stat.shown * factor + 1.0).coerceAtMost(MAX_STAT_VALUE)
            stat.clicks = (stat.clicks * factor).coerceAtMost(MAX_STAT_VALUE)
            stat.lastSec = nowSec
        }
        trimRow(row, nowSec)
        trimContexts(nowSec)
    }

    /** 点了这个上文下的这条候选。 */
    @Synchronized
    fun recordClick(
        context: String,
        word: String,
        nowSec: Long = currentUnixSec(),
    ) {
        if (context.isEmpty() || word.isEmpty()) return
        val row = rows.getOrPut(context) { LinkedHashMap() }
        val stat = row.getOrPut(word) { Stat(0.0, 0.0, nowSec) }
        val factor = decayFactor(stat.lastSec, nowSec)
        stat.shown = (stat.shown * factor).coerceAtMost(MAX_STAT_VALUE)
        stat.clicks = (stat.clicks * factor + 1.0).coerceAtMost(MAX_STAT_VALUE)
        stat.lastSec = nowSec
    }

    /**
     * Empirical Bayes Beta-Binomial 平滑点击率对应的调整系数：
     * - 未记录或衰减归零时返回 `1.0`；
     * - 有点击时按后验点击率 `ctr = (clicks + α0) / (shown + α0 + β0)` 相对先验均值 `μ0 = 0.10`
     *   平滑加分至 `1.0 + CLICK_BONUS`（点击率低于先验时轻微收缩，但不低于 [MIN_MULTIPLIER]）；
     * - 仅有曝光无点击时，随曝光量平滑回落至软底限 [MIN_MULTIPLIER]（0.25），绝不硬杀至 0。
     */
    @Synchronized
    fun multiplier(
        context: String,
        word: String,
        nowSec: Long = currentUnixSec(),
    ): Double {
        val stat = rows[context]?.get(word) ?: return 1.0
        val factor = decayFactor(stat.lastSec, nowSec)
        if (factor <= 0.0) return 1.0
        val effShown = stat.shown * factor
        val effClicks = stat.clicks * factor
        if (effShown < MIN_KEEP_VALUE && effClicks < MIN_KEEP_VALUE) return 1.0

        val effectiveTrials = maxOf(effShown, effClicks)
        val posteriorCtr = (effClicks + PRIOR_ALPHA) / (effectiveTrials + PRIOR_STRENGTH)
        if (effClicks >= MIN_KEEP_VALUE) {
            return if (posteriorCtr >= PRIOR_MEAN) {
                val lift = ((posteriorCtr - PRIOR_MEAN) / (SATURATION_CTR - PRIOR_MEAN)).coerceIn(0.0, 1.0)
                1.0 + CLICK_BONUS * lift
            } else {
                (posteriorCtr / PRIOR_MEAN).coerceIn(MIN_MULTIPLIER, 1.0)
            }
        }
        // 仅曝光无点击：平滑收缩到软底限 MIN_MULTIPLIER（不再硬杀归零）
        return (posteriorCtr / PRIOR_MEAN).coerceIn(MIN_MULTIPLIER, 1.0)
    }

    /** 这个上文一共摆过多少条、点过多少次（四舍五入为整数，供调试与设置页展示）。 */
    @Synchronized
    fun stats(context: String, nowSec: Long = currentUnixSec()): Pair<Int, Int> {
        val row = rows[context] ?: return 0 to 0
        var shownSum = 0.0
        var clickSum = 0.0
        for (stat in row.values) {
            val factor = decayFactor(stat.lastSec, nowSec)
            shownSum += stat.shown * factor
            clickSum += stat.clicks * factor
        }
        return shownSum.roundToInt() to clickSum.roundToInt()
    }

    @Synchronized
    fun isEmpty(): Boolean = rows.isEmpty()

    /** 该上文下是否至少发生过一次有效点击。 */
    @Synchronized
    fun hasAnyClick(context: String, nowSec: Long = currentUnixSec()): Boolean {
        val row = rows[context] ?: return false
        return row.values.any { it.clicks * decayFactor(it.lastSec, nowSec) >= MIN_KEEP_VALUE }
    }

    /**
     * 返回该上文下用户显式点击过的联想词及衰减后点击次数（按点击强度降序），
     * 供笔画等组字上下文提权反哺使用。
     */
    @Synchronized
    fun clickedWords(
        context: String,
        limit: Int = 12,
        nowSec: Long = currentUnixSec(),
    ): List<Pair<String, Double>> {
        if (context.isEmpty() || limit <= 0) return emptyList()
        val row = rows[context] ?: return emptyList()
        val out = ArrayList<Pair<String, Double>>()
        for ((word, stat) in row) {
            val factor = decayFactor(stat.lastSec, nowSec)
            if (factor <= 0.0) continue
            val effClicks = stat.clicks * factor
            if (effClicks >= MIN_KEEP_VALUE) {
                out.add(word to effClicks)
            }
        }
        if (out.isEmpty()) return emptyList()
        out.sortByDescending { it.second }
        return if (out.size > limit) out.subList(0, limit) else out
    }

    /** 撤销一次刚记入的点击（5 秒内退格回滚误点联想词）。 */
    @Synchronized
    fun decrementClick(
        context: String,
        word: String,
        nowSec: Long = currentUnixSec(),
    ): Boolean {
        val row = rows[context] ?: return false
        val stat = row[word] ?: return false
        val factor = decayFactor(stat.lastSec, nowSec)
        val effClicks = (stat.clicks * factor - 1.0).coerceAtLeast(0.0)
        stat.shown = (stat.shown * factor).coerceAtMost(MAX_STAT_VALUE)
        stat.clicks = effClicks
        stat.lastSec = nowSec
        if (stat.shown < MIN_KEEP_VALUE && stat.clicks < MIN_KEEP_VALUE) {
            row.remove(word)
            if (row.isEmpty()) rows.remove(context)
        }
        return true
    }

    /** 清空全部反馈记录。 */
    @Synchronized
    fun clear() {
        rows.clear()
    }

    /** 一行一条：`上文<TAB>词<TAB>展示<TAB>点击<TAB>时间戳`。 */
    @Synchronized
    fun toText(nowSec: Long = currentUnixSec()): String = buildString {
        for ((context, row) in rows) {
            for ((word, stat) in row) {
                val factor = decayFactor(stat.lastSec, nowSec)
                if (factor <= 0.0) continue
                val effShown = stat.shown * factor
                val effClicks = stat.clicks * factor
                if (effShown < MIN_KEEP_VALUE && effClicks < MIN_KEEP_VALUE) continue
                append(context).append('\t').append(word).append('\t')
                    .append(formatStat(effShown)).append('\t')
                    .append(formatStat(effClicks)).append('\t')
                    .append(if (nowSec > 0L) nowSec else stat.lastSec)
                    .append('\n')
            }
        }
    }

    /** 一行最多留这么多条，超出时先踢后验点击率与点击量最低的。 */
    private fun trimRow(row: LinkedHashMap<String, Stat>, nowSec: Long) {
        if (row.size <= MAX_WORDS_PER_CONTEXT) return
        val drop = row.entries
            .sortedWith(
                compareBy<Map.Entry<String, Stat>> { it.value.clicks * decayFactor(it.value.lastSec, nowSec) }
                    .thenBy { it.value.shown * decayFactor(it.value.lastSec, nowSec) },
            )
            .take(row.size - MAX_WORDS_PER_CONTEXT)
        for (entry in drop) row.remove(entry.key)
    }

    /** 上文太多时先丢有效曝光最少的那些。 */
    private fun trimContexts(nowSec: Long) {
        if (rows.size <= MAX_CONTEXTS) return
        val drop = rows.entries
            .sortedBy { entry ->
                entry.value.values.sumOf { it.shown * decayFactor(it.lastSec, nowSec) }
            }
            .take(rows.size - MAX_CONTEXTS)
        for (entry in drop) rows.remove(entry.key)
    }

    companion object {
        /** 兼容旧常量：达到此曝光量后未点击词已显著降权至接近底限。 */
        const val MIN_SHOWN_TO_DEMOTE = 12

        /** 点过的词最多加这么多（最高 1.8x）。 */
        const val CLICK_BONUS = 0.8

        /** 未点击词的软底限（绝不永久硬杀归零）。 */
        const val MIN_MULTIPLIER = 0.25

        /** Empirical Bayes Beta(α0, β0) 先验参数：基准点击率 10%。 */
        const val PRIOR_ALPHA = 0.6
        const val PRIOR_BETA = 5.4
        private const val PRIOR_STRENGTH = PRIOR_ALPHA + PRIOR_BETA
        private const val PRIOR_MEAN = PRIOR_ALPHA / PRIOR_STRENGTH
        private const val SATURATION_CTR = 0.45

        /** 30 天半衰期与 180 天陈旧清理上限。 */
        const val HALF_LIFE_SEC = 30.0 * 24.0 * 3600.0
        const val MAX_AGE_SEC = 180L * 24L * 3600L

        const val MAX_CONTEXTS = 4_000
        const val MAX_WORDS_PER_CONTEXT = 24

        private const val MAX_STAT_VALUE = 10_000.0
        private const val MIN_KEEP_VALUE = 0.02

        fun empty(): PredictionFeedback = PredictionFeedback()

        fun parse(text: String, nowSec: Long = currentUnixSec()): PredictionFeedback {
            val rows = LinkedHashMap<String, LinkedHashMap<String, Stat>>()
            for (line in text.lineSequence()) {
                if (line.isBlank() || line.startsWith("#")) continue
                val fields = line.split('\t')
                if (fields.size < 4) continue
                val shown = fields[2].trim().toDoubleOrNull() ?: continue
                val clicks = fields[3].trim().toDoubleOrNull() ?: continue
                val lastSec = fields.getOrNull(4)?.trim()?.toLongOrNull()?.takeIf { it > 0L } ?: nowSec
                val context = fields[0]
                val word = fields[1]
                if (context.isEmpty() || word.isEmpty() || shown < 0.0 || clicks < 0.0) continue
                val factor = decayFactor(lastSec, nowSec)
                if (factor <= 0.0) continue
                if (shown * factor < MIN_KEEP_VALUE && clicks * factor < MIN_KEEP_VALUE) continue
                rows.getOrPut(context) { LinkedHashMap() }[word] = Stat(
                    shown = shown.coerceAtMost(MAX_STAT_VALUE),
                    clicks = clicks.coerceAtMost(MAX_STAT_VALUE),
                    lastSec = lastSec,
                )
            }
            return PredictionFeedback(rows)
        }

        private fun decayFactor(lastSec: Long, nowSec: Long): Double {
            if (lastSec <= 0L || nowSec <= 0L || nowSec <= lastSec) return 1.0
            val age = nowSec - lastSec
            if (age > MAX_AGE_SEC) return 0.0
            return 0.5.pow(age.toDouble() / HALF_LIFE_SEC)
        }

        private fun formatStat(v: Double): String {
            val rounded = v.roundToInt()
            return if (kotlin.math.abs(v - rounded) < 1e-4) rounded.toString()
            else String.format(Locale.US, "%.3f", v)
        }

        private fun currentUnixSec(): Long = System.currentTimeMillis() / 1000L
    }
}
