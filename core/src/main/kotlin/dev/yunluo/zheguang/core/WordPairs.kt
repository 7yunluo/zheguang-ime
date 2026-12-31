// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.util.Locale
import kotlin.math.ceil
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 上屏词对计数（支持 45 天半衰期懒惰衰减、跳词二元 skip-gram、英文三元回退、中英跨语种词对与原子回滚）：
 *
 * - 数据只来自本机输入，兼容旧 3 列 TSV (`前词\t后词\t次数`) 与新 4 列衰减格式 (`前词\t后词\t权重\t时间戳`)；
 * - 保留汉字简体归一，同时保留英文/安全技术词（如 `Rust`, `PR`, `GPT-4`, `VSCode`）的大小写形式；
 * - 支持 skip-gram `(w_{t-2}, _, w_t)`（以 `~skip:` 前缀序列化）与英文 trigram `(w_{t-2} w_{t-1} -> w_t)` 回退。
 */
class WordPairs private constructor(
    private val counts: MutableMap<String, MutableMap<String, PairStat>>,
    private val skipCounts: MutableMap<String, MutableMap<String, PairStat>>,
) {

    private class PairStat(
        var weight: Double,
        var lastSec: Long,
    )

    private val lock = Any()

    /** 记一次上屏，两个词都有内容才记（45 天懒惰衰减累加；支持中文单字叠词如 谢→谢 / 看→看）。 */
    fun record(previous: String, word: String, nowSec: Long = currentUnixSec()) {
        val from = normalizeToken(previous)
        val next = normalizeToken(word)
        val isSingleHanRedup = from.length == 1 && next.length == 1 && from[0] in '\u4E00'..'\u9FFF'
        if (from.isEmpty() || next.isEmpty() || (from == next && !isSingleHanRedup)) return
        synchronized(lock) {
            recordIntoLocked(counts, from, next, MAX_PREFIXES, MAX_NEXT, nowSec)
        }
    }

    /** 记录跳词二元 skip-gram `(w_{t-2}, _, w_t)`（例如「去 机场 接人」里的 `去 -> 接人`）。 */
    fun recordSkip(prevPrev: String, word: String, nowSec: Long = currentUnixSec()) {
        val from = normalizeToken(prevPrev)
        val next = normalizeToken(word)
        if (from.isEmpty() || next.isEmpty() || from == next) return
        synchronized(lock) {
            recordIntoLocked(skipCounts, from, next, MAX_SKIP_PREFIXES, MAX_SKIP_NEXT, nowSec)
        }
    }

    /** 记录英文/混合三元组 `(w_{t-2} w_{t-1} -> w_t)` 与常规二元组 `(w_{t-1} -> w_t)`。 */
    fun recordTrigram(
        prevPrev: String?,
        previous: String,
        word: String,
        nowSec: Long = currentUnixSec(),
    ) {
        record(previous, word, nowSec)
        if (prevPrev.isNullOrBlank()) return
        val p2 = normalizeToken(prevPrev)
        val p1 = normalizeToken(previous)
        val next = normalizeToken(word)
        if (p2.isEmpty() || p1.isEmpty() || next.isEmpty() || p1 == next) return
        val triKey = "$p2 $p1"
        synchronized(lock) {
            recordIntoLocked(counts, triKey, next, MAX_PREFIXES, MAX_NEXT, nowSec)
        }
    }

    /** 原子回滚刚记录的词对（退格删错词时防止污染词对表）。 */
    fun decrement(
        previous: String,
        word: String,
        amount: Double = 1.0,
        nowSec: Long = currentUnixSec(),
    ): Boolean {
        if (amount <= 0.0) return false
        val from = normalizeToken(previous)
        val next = normalizeToken(word)
        if (from.isEmpty() || next.isEmpty()) return false
        synchronized(lock) {
            val row = counts[from] ?: return false
            val stat = row[next] ?: return false
            val eff = stat.weight * decayFactor(stat.lastSec, nowSec) - amount
            if (eff < MIN_KEEP_WEIGHT) {
                row.remove(next)
                if (row.isEmpty()) counts.remove(from)
            } else {
                stat.weight = eff
                stat.lastSec = nowSec
            }
            return true
        }
    }

    /** 某个词后面最常接的几个词与有效次数（整数口径，向后兼容），从多到少。 */
    fun candidatesWithCounts(
        previous: String,
        limit: Int = MAX_CANDIDATES,
        nowSec: Long = currentUnixSec(),
    ): List<Pair<String, Int>> = decayedCandidates(previous, limit, nowSec)
        .map { (word, weight) -> word to weight.roundToInt().coerceAtLeast(1) }

    /** 某个词后面最常接的几个词与 45 天衰减浮点权重，从多到少。 */
    fun decayedCandidates(
        previous: String,
        limit: Int = MAX_CANDIDATES,
        nowSec: Long = currentUnixSec(),
    ): List<Pair<String, Double>> {
        if (previous.isEmpty() || limit <= 0) return emptyList()
        val key = normalizeToken(previous)
        if (key.isEmpty()) return emptyList()
        return synchronized(lock) {
            queryRowLocked(counts, key, limit, nowSec)
        }
    }

    /** 查询 skip-gram `(prevPrev, _, w)` 的衰减后继词表。 */
    fun skipCandidates(
        prevPrev: String,
        limit: Int = MAX_CANDIDATES,
        nowSec: Long = currentUnixSec(),
    ): List<Pair<String, Double>> {
        if (prevPrev.isEmpty() || limit <= 0) return emptyList()
        val key = normalizeToken(prevPrev)
        if (key.isEmpty()) return emptyList()
        return synchronized(lock) {
            queryRowLocked(skipCounts, key, limit, nowSec)
        }
    }

    /** 查询 skip-gram 前缀的衰减总权重。 */
    fun skipObservations(prevPrev: String, nowSec: Long = currentUnixSec()): Double {
        val key = normalizeToken(prevPrev)
        if (key.isEmpty()) return 0.0
        return synchronized(lock) { rowTotalLocked(skipCounts[key], nowSec) }
    }

    /**
     * 英文/混合三元回退查询：优先查 `(prevPrev prev -> w)`，再按 `TRIGRAM_BACKOFF`（0.45）回退融合 `(prev -> w)`。
     */
    fun trigramCandidates(
        prevPrev: String?,
        previous: String,
        limit: Int = MAX_CANDIDATES,
        nowSec: Long = currentUnixSec(),
    ): List<Pair<String, Double>> {
        if (previous.isEmpty() || limit <= 0) return emptyList()
        val p1 = normalizeToken(previous)
        if (p1.isEmpty()) return emptyList()
        val p2 = prevPrev?.let(::normalizeToken).orEmpty()
        synchronized(lock) {
            val merged = LinkedHashMap<String, Double>()
            val triKey = if (p2.isNotEmpty()) "$p2 $p1" else ""
            val hasTri = triKey.isNotEmpty() && rowTotalLocked(counts[triKey], nowSec) > 0.0
            if (hasTri) {
                val triTotal = rowTotalLocked(counts[triKey], nowSec)
                for ((word, w) in queryRowLocked(counts, triKey, limit, nowSec)) {
                    val prob = w / (triTotal + 1.5)
                    merged[word] = prob
                }
            }
            val biTotal = rowTotalLocked(counts[p1], nowSec)
            if (biTotal > 0.0) {
                val backoff = if (hasTri) TRIGRAM_BACKOFF else 1.0
                for ((word, w) in queryRowLocked(counts, p1, limit, nowSec)) {
                    val prob = (w / (biTotal + 1.5)) * backoff
                    if (prob > (merged[word] ?: 0.0)) merged[word] = prob
                }
            }
            return merged.entries
                .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
                .take(limit)
                .map { it.key to it.value }
        }
    }

    /** 某个词后面最常接的几个词，从多到少。 */
    fun candidates(
        previous: String,
        limit: Int = MAX_CANDIDATES,
        nowSec: Long = currentUnixSec(),
    ): List<String> = decayedCandidates(previous, limit, nowSec).map { it.first }

    /** 某个词作为前缀时记录的有效总次数（向后兼容整数口径）。 */
    fun observations(previous: String, nowSec: Long = currentUnixSec()): Int =
        decayedObservations(previous, nowSec).roundToInt()

    /** 某个词作为前缀时的衰减有效总权重。 */
    fun decayedObservations(previous: String, nowSec: Long = currentUnixSec()): Double {
        val key = normalizeToken(previous)
        if (key.isEmpty()) return 0.0
        return synchronized(lock) { rowTotalLocked(counts[key], nowSec) }
    }

    /** 精确词对（前词 → 后词）的累计有效出现次数。 */
    fun countOf(previous: String, next: String, nowSec: Long = currentUnixSec()): Int =
        decayedWeightOf(previous, next, nowSec).roundToInt()

    /** 精确词对的 45 天衰减权重。 */
    fun decayedWeightOf(previous: String, next: String, nowSec: Long = currentUnixSec()): Double {
        if (previous.isEmpty() || next.isEmpty()) return 0.0
        val from = normalizeToken(previous)
        val to = normalizeToken(next)
        if (from.isEmpty() || to.isEmpty()) return 0.0
        return synchronized(lock) {
            val stat = counts[from]?.get(to) ?: return 0.0
            stat.weight * decayFactor(stat.lastSec, nowSec)
        }
    }

    /** 落盘用的文本，一行一条「前词 TAB 后词 TAB 权重 TAB 时间戳」（skip-gram 以 `~skip:` 标记）。 */
    fun toText(nowSec: Long = currentUnixSec()): String = synchronized(lock) {
        buildString {
            writeTableLocked(this, counts, prefixTag = "", maxPrefixes = MAX_PREFIXES, nowSec = nowSec)
            writeTableLocked(this, skipCounts, prefixTag = SKIP_PREFIX_TAG, maxPrefixes = MAX_SKIP_PREFIXES, nowSec = nowSec)
        }
    }

    private fun writeTableLocked(
        sb: StringBuilder,
        table: MutableMap<String, MutableMap<String, PairStat>>,
        prefixTag: String,
        maxPrefixes: Int,
        nowSec: Long,
    ) {
        val ranked = ArrayList<Pair<Double, Map.Entry<String, MutableMap<String, PairStat>>>>(table.size)
        for (entry in table.entries) {
            val total = rowTotalLocked(entry.value, nowSec)
            if (total >= MIN_KEEP_WEIGHT) ranked.add(total to entry)
        }
        ranked.sortWith(compareByDescending { it.first })
        val keptCount = minOf(ranked.size, maxPrefixes)
        for (index in 0 until keptCount) {
            val entry = ranked[index].second
            for ((word, stat) in entry.value) {
                val eff = stat.weight * decayFactor(stat.lastSec, nowSec)
                if (eff < MIN_KEEP_WEIGHT) continue
                val rounded = ceil(eff - 1e-9).toInt().coerceAtLeast(1)
                val formatted = if (kotlin.math.abs(eff - rounded) < 1e-4) {
                    rounded.toString()
                } else {
                    String.format(Locale.US, "%.4f", eff)
                }
                sb.append(prefixTag).append(entry.key).append('\t')
                    .append(word).append('\t')
                    .append(formatted).append('\t')
                    .append(if (nowSec > 0L) nowSec else stat.lastSec)
                    .append('\n')
            }
        }
    }

    private fun recordIntoLocked(
        table: MutableMap<String, MutableMap<String, PairStat>>,
        from: String,
        next: String,
        maxPrefixes: Int,
        maxNext: Int,
        nowSec: Long,
    ) {
        if (!table.containsKey(from) && table.size >= maxPrefixes) {
            evictSmallestPrefixLocked(table, nowSec)
        }
        val row = table.getOrPut(from) { HashMap() }
        if (row.size >= maxNext && !row.containsKey(next)) {
            val victim = row.minByOrNull { it.value.weight * decayFactor(it.value.lastSec, nowSec) }
            if (victim != null) {
                val victimEff = victim.value.weight * decayFactor(victim.value.lastSec, nowSec)
                if (victimEff > 1.0) {
                    for (entry in row.entries) {
                        val eff = entry.value.weight * decayFactor(entry.value.lastSec, nowSec)
                        entry.value.weight = (eff - 1.0).coerceAtLeast(1.0)
                        entry.value.lastSec = nowSec
                    }
                }
                row.remove(victim.key)
            }
        }
        val existing = row[next]
        if (existing == null) {
            row[next] = PairStat(1.0, nowSec)
        } else {
            val decayed = existing.weight * decayFactor(existing.lastSec, nowSec)
            existing.weight = (decayed + 1.0).coerceAtMost(MAX_PAIR_WEIGHT)
            existing.lastSec = nowSec
        }
    }

    private fun queryRowLocked(
        table: MutableMap<String, MutableMap<String, PairStat>>,
        key: String,
        limit: Int,
        nowSec: Long,
    ): List<Pair<String, Double>> {
        val row = table[key] ?: return emptyList()
        return row.entries
            .mapNotNull { (word, stat) ->
                val eff = stat.weight * decayFactor(stat.lastSec, nowSec)
                if (eff >= MIN_KEEP_WEIGHT) word to eff else null
            }
            .sortedWith(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first })
            .take(limit)
    }

    private fun rowTotalLocked(row: Map<String, PairStat>?, nowSec: Long): Double {
        if (row == null || row.isEmpty()) return 0.0
        var sum = 0.0
        for (stat in row.values) {
            val eff = stat.weight * decayFactor(stat.lastSec, nowSec)
            if (eff >= MIN_KEEP_WEIGHT) sum += eff
        }
        return sum
    }

    companion object {
        /** 一个前缀最多记几个后继词。 */
        const val MAX_NEXT = 16

        /** 一次最多给几个联想候选。 */
        const val MAX_CANDIDATES = 12

        /** 最多保留几个前缀。 */
        const val MAX_PREFIXES = 12_000

        /** skip-gram 表容量上限与默认权重。 */
        const val MAX_SKIP_PREFIXES = 4_000
        const val MAX_SKIP_NEXT = 8
        const val SKIP_WEIGHT = 0.45

        /** 英文三元回退系数。 */
        const val TRIGRAM_BACKOFF = 0.45

        /** 长期指数衰减半衰期（45 天）与最大有效寿命（365 天）。 */
        const val LONG_HALF_LIFE_SEC = 45.0 * 24.0 * 3600.0
        const val MAX_AGE_SEC = 365L * 24L * 3600L

        private const val SKIP_PREFIX_TAG = "~skip:"
        private const val MAX_PAIR_WEIGHT = 50_000.0
        private const val MIN_KEEP_WEIGHT = 0.05

        fun empty(): WordPairs = WordPairs(HashMap(), HashMap())

        /** 读回落盘文本（兼容旧 3 列与新 4 列含时间戳，以及 `~skip:` 跳词行），坏行直接丢掉。 */
        fun parse(text: String, nowSec: Long = currentUnixSec()): WordPairs {
            val counts = HashMap<String, MutableMap<String, PairStat>>()
            val skipCounts = HashMap<String, MutableMap<String, PairStat>>()
            text.lineSequence().forEach { line ->
                if (line.isBlank() || line.startsWith("#")) return@forEach
                val fields = line.split('\t')
                if (fields.size < 3) return@forEach
                val rawPrev = fields[0].trim()
                val isSkip = rawPrev.startsWith(SKIP_PREFIX_TAG)
                val previous = normalizeToken(if (isSkip) rawPrev.removePrefix(SKIP_PREFIX_TAG) else rawPrev)
                val word = normalizeToken(fields[1].trim())
                val weight = fields[2].trim().toDoubleOrNull() ?: return@forEach
                val lastSec = fields.getOrNull(3)?.trim()?.toLongOrNull()?.takeIf { it > 0L } ?: nowSec
                if (previous.isEmpty() || word.isEmpty() || weight <= 0.0) return@forEach
                val eff = weight * decayFactor(lastSec, nowSec)
                if (eff < MIN_KEEP_WEIGHT) return@forEach
                val targetTable = if (isSkip) skipCounts else counts
                val row = targetTable.getOrPut(previous) { HashMap() }
                val existing = row[word]
                if (existing == null) {
                    row[word] = PairStat(weight.coerceAtMost(MAX_PAIR_WEIGHT), lastSec)
                } else {
                    val prevEff = existing.weight * decayFactor(existing.lastSec, nowSec)
                    existing.weight = (prevEff + eff).coerceAtMost(MAX_PAIR_WEIGHT)
                    existing.lastSec = maxOf(existing.lastSec, lastSec)
                }
            }
            while (counts.size > MAX_PREFIXES) evictSmallestPrefixLocked(counts, nowSec)
            while (skipCounts.size > MAX_SKIP_PREFIXES) evictSmallestPrefixLocked(skipCounts, nowSec)
            return WordPairs(counts, skipCounts)
        }

        private fun normalizeToken(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            // 仅对含汉字部分转简体，完整保留英文/技术词原始大小写
            return HanVariant.toSimplified(trimmed)
        }

        private fun decayFactor(lastSec: Long, nowSec: Long): Double {
            if (lastSec <= 0L || nowSec <= 0L || nowSec <= lastSec) return 1.0
            val age = nowSec - lastSec
            if (age > MAX_AGE_SEC) return 0.0
            return 0.5.pow(age.toDouble() / LONG_HALF_LIFE_SEC)
        }

        private fun evictSmallestPrefixLocked(
            table: MutableMap<String, MutableMap<String, PairStat>>,
            nowSec: Long,
        ) {
            val victim = table.minByOrNull { (_, row) ->
                var sum = 0.0
                for (st in row.values) sum += st.weight * decayFactor(st.lastSec, nowSec)
                sum
            }?.key ?: return
            table.remove(victim)
        }

        private fun currentUnixSec(): Long = System.currentTimeMillis() / 1000L
    }
}
