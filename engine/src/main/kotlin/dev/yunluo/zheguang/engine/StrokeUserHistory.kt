// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import kotlin.math.ln
import kotlin.math.pow

/**
 * 笔画输入法的个人选字频次历史（前缀级自适应提权，防单次误选劫持首位）。
 *
 * 与仅认精确全码的 [dev.yunluo.zheguang.core.ShapeLearned] 互补：
 * - 按单个汉字累计选中次数与最近使用时间（7 天半衰期余温），在用户输入该字任意笔画前缀时给予有界提权；
 * - 单次偶发选中（`count == 1`）严格限制加分幅度，绝不压过高频系统首选，仅在同频邻近字间温和前移；
 * - 持久化采用紧凑 TSV 格式：`字<TAB>次数<TAB>最近使用秒时间戳`，最多保留 [MAX_ROWS] 条。
 */
class StrokeUserHistory private constructor(
    private val entries: LinkedHashMap<String, Entry>,
) {

    data class Entry(
        val word: String,
        val count: Int,
        val lastUsedSec: Long,
    )

    private val lock = Any()

    /** 当前是否为空。 */
    fun isEmpty(): Boolean = synchronized(lock) { entries.isEmpty() }

    /** 已记录字数。 */
    val size: Int get() = synchronized(lock) { entries.size }

    /** 查询某字的累计选中次数。 */
    fun countOf(word: String): Int = synchronized(lock) { entries[word]?.count ?: 0 }

    /** 记一次用户主动选字上屏；返回是否有改动。 */
    fun record(word: String, nowSec: Long = System.currentTimeMillis() / 1000L): Boolean {
        val trimmed = word.trim()
        if (trimmed.isEmpty() || trimmed.codePointCount(0, trimmed.length) != 1) return false
        synchronized(lock) {
            val existing = entries[trimmed]
            val nextCount = ((existing?.count ?: 0) + 1).coerceAtMost(MAX_COUNT)
            val ts = maxOf(existing?.lastUsedSec ?: 0L, nowSec.coerceAtLeast(0L))
            entries[trimmed] = Entry(trimmed, nextCount, ts)
            if (entries.size > MAX_ROWS) {
                pruneLocked(nowSec)
            }
            return true
        }
    }

    /** 撤销一次刚记入的选字记录（5 秒内退格删错字回滚）；减至 0 时移除条目。 */
    fun decrement(word: String): Boolean {
        val trimmed = word.trim()
        if (trimmed.isEmpty()) return false
        synchronized(lock) {
            val existing = entries[trimmed] ?: return false
            if (existing.count <= 1) {
                entries.remove(trimmed)
            } else {
                entries[trimmed] = existing.copy(count = existing.count - 1)
            }
            return true
        }
    }

    /** 长按删词时遗忘该字；返回是否发生删除。 */
    fun forget(word: String): Boolean {
        if (word.isEmpty()) return false
        synchronized(lock) {
            return entries.remove(word) != null
        }
    }

    /** 清空全部记录。 */
    fun clear() = synchronized(lock) { entries.clear() }

    /** 返回当前全部已学习字符快照（用于引擎前缀召回保底）。 */
    fun trackedWords(): List<String> = synchronized(lock) {
        if (entries.isEmpty()) emptyList() else entries.keys.toList()
    }

    /**
     * 计算 [word] 在当前输入长度 [inputLen] 下的有界个人提权分：
     * - `count == 1`：单次误选保护，仅给温和加分（≤ 0.55），不劫持高频系统首位；
     * - `count >= 2`：对数频次 + 7 天半衰期余温，按输入画数平滑放大（1 画保肌肉记忆，2~3+ 画快速前置）；
     * - 若用户曾在该输入码（不论全码或前缀）显式选过此字（[exactCodeCount] > 0），立即叠加同码选字记忆加分。
     */
    fun boostFor(
        word: String,
        inputLen: Int,
        isExact: Boolean,
        nowSec: Long = System.currentTimeMillis() / 1000L,
        exactCodeCount: Int = 0,
    ): Float {
        val entry = synchronized(lock) { entries[word] }
        val count = entry?.count ?: 0
        if (count <= 0 && exactCodeCount <= 0) return 0f

        var boost = 0f
        if (count > 0) {
            val warm = warmBonus(entry!!.lastUsedSec, nowSec)
            val lenScale = when {
                inputLen <= 1 -> LEN1_SCALE
                inputLen == 2 -> LEN2_SCALE
                else -> 1.0f
            }
            boost += if (count == 1) {
                // 单次选中防劫持：总加分封顶 0.55
                ((ONE_OFF_BASE + warm * 0.25f) * lenScale).coerceAtMost(ONE_OFF_CAP)
            } else {
                val base = (0.95 * ln(1.0 + count.toDouble())).toFloat() + warm
                (base * lenScale).coerceAtMost(MAX_PREFIX_BOOST)
            }
        }
        if (exactCodeCount > 0) {
            // 同输入前缀（如 2 画 sz 选过「国」）或全码显式选字记忆：不再受限于写满全码才生效
            val rawCodeBonus = if (exactCodeCount == 1) {
                EXACT_ONE_OFF_BONUS
            } else {
                (1.55 + 0.65 * ln(1.0 + exactCodeCount.toDouble())).toFloat().coerceAtMost(MAX_EXACT_BONUS)
            }
            boost += if (isExact) rawCodeBonus * 1.05f else rawCodeBonus
        }
        return boost.coerceAtMost(MAX_TOTAL_BOOST)
    }

    /** 导出为紧凑 TSV 文本。 */
    fun serialize(): String = synchronized(lock) {
        if (entries.isEmpty()) return ""
        entries.values
            .sortedWith(compareByDescending<Entry> { it.count }.thenByDescending { it.lastUsedSec }.thenBy { it.word })
            .take(MAX_ROWS)
            .joinToString("\n") { "${it.word}\t${it.count}\t${it.lastUsedSec}" }
    }

    private fun pruneLocked(nowSec: Long) {
        if (entries.size <= MAX_ROWS) return
        val keep = entries.values
            .sortedByDescending { it.count.toDouble() + warmBonus(it.lastUsedSec, nowSec) * 2.0 }
            .take(PRUNE_TARGET)
        entries.clear()
        for (item in keep) entries[item.word] = item
    }

    companion object {
        const val MAX_COUNT = 999
        const val MAX_ROWS = 4000
        private const val PRUNE_TARGET = 3600

        private const val WARM_BOOST_MAX = 0.85f
        private const val WARM_HALF_LIFE_SEC = 7.0 * 24.0 * 3600.0
        private const val WARM_MAX_AGE_SEC = 90L * 24L * 3600L

        private const val LEN1_SCALE = 0.42f
        private const val LEN2_SCALE = 0.78f
        private const val ONE_OFF_BASE = 0.35f
        private const val ONE_OFF_CAP = 0.55f
        private const val MAX_PREFIX_BOOST = 3.1f
        private const val EXACT_ONE_OFF_BONUS = 0.95f
        private const val MAX_EXACT_BONUS = 2.9f
        private const val MAX_TOTAL_BOOST = 4.8f

        fun empty(): StrokeUserHistory = StrokeUserHistory(LinkedHashMap())

        fun parse(text: String): StrokeUserHistory {
            val map = LinkedHashMap<String, Entry>()
            for (line in text.lineSequence()) {
                if (line.isEmpty() || line[0] == '#') continue
                val fields = line.split('\t')
                if (fields.size < 2) continue
                val word = fields[0].trim()
                val count = fields[1].toIntOrNull() ?: continue
                val ts = fields.getOrNull(2)?.toLongOrNull() ?: 0L
                if (word.isEmpty() || word.codePointCount(0, word.length) != 1 || count <= 0) continue
                val clamped = count.coerceAtMost(MAX_COUNT)
                val prev = map[word]
                if (prev == null || clamped > prev.count || (clamped == prev.count && ts > prev.lastUsedSec)) {
                    map[word] = Entry(word, clamped, ts.coerceAtLeast(0L))
                }
            }
            return StrokeUserHistory(map)
        }

        internal fun warmBonus(lastUsedSec: Long, nowSec: Long): Float {
            if (lastUsedSec <= 0L || nowSec <= 0L) return 0f
            val age = nowSec - lastUsedSec
            if (age < 0L || age > WARM_MAX_AGE_SEC) return 0f
            return (WARM_BOOST_MAX * 0.5.pow(age.toDouble() / WARM_HALF_LIFE_SEC)).toFloat()
        }
    }
}
