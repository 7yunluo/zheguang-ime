// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow

/**
 * 持久化 1-Shot 纠错记忆与上下文悔恨表：
 *
 * - 当用户上屏了错误词 `wrong` 后立即退格并重选了 `right`（`recordBackspaceReplace`），
 *   立刻在 `(ctx2, code)` 与全局 `code` 下对 `wrong` 施加悔恨罚分（-2.2）、对 `right` 施加奖励（+2.2），
 *   实现「错一次就永远记住、不再重犯」的 1-shot 纠错免疫；
 * - 当用户主动跳过首位候选 `skippedTop1` 而点选了次位候选 `chosen`（`recordSkipTop1`），
 *   仅在非空上下文 `ctx2` 下给予 `chosen` +0.35、`skippedTop1` -0.10 的温和局部偏好（全局为 0），
 *   避免单次正常点选次选位破坏全局首位肌肉记忆；
 * - 当用户之后主动选择某个曾被惩罚的词（`recordIntentionalPick`），立即清零该词的悔恨值；
 * - 所有权重按 21 天半衰期懒惰衰减，支持 TSV 持久化与跨会话复用，且不污染无关编码（OOD = 0）。
 */
class ContextualRegret private constructor(
    private val entries: LinkedHashMap<EntryKey, EntryStat> = LinkedHashMap(),
) {

    private data class EntryKey(
        val ctx2: String,
        val code: String,
        val word: String,
    )

    private class EntryStat(
        var regret: Double,
        var boost: Double,
        var lastSec: Long,
    )

    private val lock = Any()

    /**
     * 记录「退格替换」强反馈：在 [context] 与输入码 [code] 下把刚上屏的 [wrongWord] 删掉并改选了 [rightWord]。
     */
    fun recordBackspaceReplace(
        context: String,
        code: String,
        wrongWord: String,
        rightWord: String,
        nowSec: Long = currentUnixSec(),
    ) {
        val normCode = normalizeCode(code)
        val normWrong = normalizeWord(wrongWord)
        val normRight = normalizeWord(rightWord)
        if (normCode.isEmpty() || normWrong.isEmpty() || normRight.isEmpty() || normWrong == normRight) return
        val ctx2 = extractCtx2(context)
        synchronized(lock) {
            if (ctx2.isNotEmpty()) {
                applyUpdateLocked(ctx2, normCode, normWrong, addRegret = BACKSPACE_REGRET, addBoost = 0.0, decayBoostFactor = 0.25, clearRegret = false, nowSec = nowSec)
                applyUpdateLocked(ctx2, normCode, normRight, addRegret = 0.0, addBoost = BACKSPACE_BOOST, decayBoostFactor = 1.0, clearRegret = true, nowSec = nowSec)
            }
            // 全局编码级混淆记录：即便上下文略变也能立即免疫，同时保留局部上下文更高权重
            applyUpdateLocked("", normCode, normWrong, addRegret = GLOBAL_BACKSPACE_REGRET, addBoost = 0.0, decayBoostFactor = 0.5, clearRegret = false, nowSec = nowSec)
            applyUpdateLocked("", normCode, normRight, addRegret = 0.0, addBoost = GLOBAL_BACKSPACE_BOOST, decayBoostFactor = 1.0, clearRegret = true, nowSec = nowSec)
            evictIfNeededLocked(nowSec)
        }
    }

    /**
     * 记录「跳过首位」温和反馈：用户未采纳首位 [skippedTop1]，主动选中了同码候选 [chosenWord]。
     *
     * 仅记录局部上下文 `ctx2` 的温和偏好，不写入全局无上下文项，避免单次选第 2 位永久翻转全局首位。
     */
    fun recordSkipTop1(
        context: String,
        code: String,
        skippedTop1: String,
        chosenWord: String,
        nowSec: Long = currentUnixSec(),
    ) {
        val normCode = normalizeCode(code)
        val normSkipped = normalizeWord(skippedTop1)
        val normChosen = normalizeWord(chosenWord)
        if (normCode.isEmpty() || normSkipped.isEmpty() || normChosen.isEmpty() || normSkipped == normChosen) return
        val ctx2 = extractCtx2(context)
        if (ctx2.isEmpty() && GLOBAL_SKIP_REGRET <= 0.0 && GLOBAL_SKIP_BOOST <= 0.0) return
        synchronized(lock) {
            if (ctx2.isNotEmpty()) {
                applyUpdateLocked(ctx2, normCode, normSkipped, addRegret = SKIP_REGRET, addBoost = 0.0, decayBoostFactor = 0.85, clearRegret = false, nowSec = nowSec)
                applyUpdateLocked(ctx2, normCode, normChosen, addRegret = 0.0, addBoost = SKIP_BOOST, decayBoostFactor = 1.0, clearRegret = true, nowSec = nowSec)
            }
            if (GLOBAL_SKIP_REGRET > 0.0) {
                applyUpdateLocked("", normCode, normSkipped, addRegret = GLOBAL_SKIP_REGRET, addBoost = 0.0, decayBoostFactor = 0.90, clearRegret = false, nowSec = nowSec)
            }
            if (GLOBAL_SKIP_BOOST > 0.0) {
                applyUpdateLocked("", normCode, normChosen, addRegret = 0.0, addBoost = GLOBAL_SKIP_BOOST, decayBoostFactor = 1.0, clearRegret = true, nowSec = nowSec)
            }
            evictIfNeededLocked(nowSec)
        }
    }

    /**
     * 用户主动点选了某个词：立刻清除该词在当前上下文与全局编码下的悔恨值（宽容复位）。
     */
    fun recordIntentionalPick(
        context: String,
        code: String,
        word: String,
        nowSec: Long = currentUnixSec(),
    ) {
        val normCode = normalizeCode(code)
        val normWord = normalizeWord(word)
        if (normCode.isEmpty() || normWord.isEmpty()) return
        val ctx2 = extractCtx2(context)
        synchronized(lock) {
            if (ctx2.isNotEmpty()) {
                clearRegretLocked(ctx2, normCode, normWord, nowSec)
            }
            clearRegretLocked("", normCode, normWord, nowSec)
        }
    }

    /**
     * 计算某条候选在 `(context, code)` 下的净加减分（正值表示偏好奖励，负值表示纠错悔恨），
     * 可直接注入 `CandidateReranker` 的 `extraBoosts`。未涉及的编码与词严格返回 `0f`。
     */
    fun netDelta(
        context: String,
        code: String,
        word: String,
        nowSec: Long = currentUnixSec(),
    ): Float {
        val normCode = normalizeCode(code)
        val normWord = normalizeWord(word)
        if (normCode.isEmpty() || normWord.isEmpty()) return 0f
        val ctx2 = extractCtx2(context)
        synchronized(lock) {
            val localDelta = if (ctx2.isNotEmpty()) {
                decayedDeltaLocked(EntryKey(ctx2, normCode, normWord), nowSec)
            } else {
                0.0
            }
            val globalRaw = decayedDeltaLocked(EntryKey("", normCode, normWord), nowSec)
            val total = if (ctx2.isNotEmpty()) {
                localDelta + GLOBAL_MIX_WEIGHT * globalRaw
            } else {
                globalRaw
            }
            return total.coerceIn(-MAX_NET_DELTA, MAX_NET_DELTA).toFloat()
        }
    }

    /** 批量构造候选表的 `extraBoosts` 映射（只含非零项，零额外分配）。 */
    fun buildExtraBoosts(
        context: String,
        code: String,
        candidates: Collection<String>,
        nowSec: Long = currentUnixSec(),
    ): Map<String, Float> {
        if (candidates.isEmpty()) return emptyMap()
        val normCode = normalizeCode(code)
        if (normCode.isEmpty()) return emptyMap()
        val ctx2 = extractCtx2(context)
        var out: HashMap<String, Float>? = null
        synchronized(lock) {
            if (entries.isEmpty()) return emptyMap()
            for (cand in candidates) {
                val normWord = normalizeWord(cand)
                if (normWord.isEmpty()) continue
                val localDelta = if (ctx2.isNotEmpty()) {
                    decayedDeltaLocked(EntryKey(ctx2, normCode, normWord), nowSec)
                } else {
                    0.0
                }
                val globalRaw = decayedDeltaLocked(EntryKey("", normCode, normWord), nowSec)
                val total = (if (ctx2.isNotEmpty()) localDelta + GLOBAL_MIX_WEIGHT * globalRaw else globalRaw)
                    .coerceIn(-MAX_NET_DELTA, MAX_NET_DELTA)
                if (abs(total) > 1e-4) {
                    val map = out ?: HashMap<String, Float>(4).also { out = it }
                    map[cand] = total.toFloat()
                }
            }
        }
        return out ?: emptyMap()
    }

    /**
     * 纯规则重排兜底（不依赖神经模型）：对候选按 `baseRankScore + netDelta` 稳定调序，
     * 用于无神经模型或离线状态机验证；若所有候选 `netDelta == 0` 则原样返回。
     *
     * 可选门控：
     * - [eligibleForReorder] 过滤允许参与重排的候选（若首位不合格直接原样返回，保护不完整前缀）；
     * - [canSwapTop1] 在候选试图改换第 1 位时做最终准入校验（如要求同读音或显式退格悔恨净差 >= 1.5）。
     */
    fun rerank(
        context: String,
        code: String,
        candidates: List<String>,
        nowSec: Long = currentUnixSec(),
        eligibleForReorder: ((String) -> Boolean)? = null,
        canSwapTop1: ((top: String, challenger: String, spread: Double) -> Boolean)? = null,
    ): List<String> {
        if (candidates.size < 2) return candidates
        val topWord = candidates[0]
        if (eligibleForReorder != null && !eligibleForReorder(topWord)) return candidates
        val boosts = buildExtraBoosts(context, code, candidates, nowSec)
        if (boosts.isEmpty()) return candidates
        val eligibleIndices = ArrayList<Int>(candidates.size)
        for (i in candidates.indices) {
            if (eligibleForReorder == null || eligibleForReorder(candidates[i])) {
                eligibleIndices.add(i)
            }
        }
        if (eligibleIndices.size < 2) return candidates

        val topDelta = boosts[topWord]?.toDouble() ?: 0.0
        val scored = eligibleIndices.map { origIdx ->
            val word = candidates[origIdx]
            // 原始位次分按 -0.45 * idx 递减，保证单次退格替换稳压首位，小噪声不乱动首位与后排
            val base = -0.45 * origIdx
            val delta = boosts[word]?.toDouble() ?: 0.0
            Triple(word, base + delta, origIdx)
        }
        val comparator = compareByDescending<Triple<String, Double, Int>> { it.second }.thenBy { it.third }
        val sorted = scored.sortedWith(comparator)
        val finalOrder = if (canSwapTop1 == null || sorted.first().first == topWord) {
            sorted
        } else {
            val topItem = scored.first()
            val winner = sorted.firstOrNull { item ->
                item.first == topWord || (
                    item.second > topItem.second &&
                        canSwapTop1(topWord, item.first, (boosts[item.first]?.toDouble() ?: 0.0) - topDelta)
                    )
            } ?: topItem
            if (winner == sorted.first()) {
                sorted
            } else {
                buildList(scored.size) {
                    add(winner)
                    for (item in sorted) {
                        if (item.third != winner.third) add(item)
                    }
                }
            }
        }
        val out = candidates.toMutableList()
        for (pos in eligibleIndices.indices) {
            out[eligibleIndices[pos]] = finalOrder[pos].first
        }
        return out
    }

    fun size(): Int = synchronized(lock) { entries.size }

    fun isEmpty(): Boolean = synchronized(lock) { entries.isEmpty() }

    fun clear() = synchronized(lock) { entries.clear() }

    /** TSV 落盘：`ctx2\tcode\tword\tregret\tboost\tlastSec`。 */
    fun toText(nowSec: Long = currentUnixSec()): String = synchronized(lock) {
        buildString(entries.size * 32) {
            for ((key, stat) in entries) {
                val factor = decayFactor(stat.lastSec, nowSec)
                if (factor <= 0.0) continue
                val effRegret = stat.regret * factor
                val effBoost = stat.boost * factor
                if (effRegret < MIN_KEEP_MAGNITUDE && effBoost < MIN_KEEP_MAGNITUDE) continue
                append(key.ctx2).append('\t')
                    .append(key.code).append('\t')
                    .append(key.word).append('\t')
                    .append(formatNum(effRegret)).append('\t')
                    .append(formatNum(effBoost)).append('\t')
                    .append(if (nowSec > 0L) nowSec else stat.lastSec)
                    .append('\n')
            }
        }
    }

    private fun applyUpdateLocked(
        ctx2: String,
        code: String,
        word: String,
        addRegret: Double,
        addBoost: Double,
        decayBoostFactor: Double,
        clearRegret: Boolean,
        nowSec: Long,
    ) {
        val key = EntryKey(ctx2, code, word)
        val existing = entries[key]
        if (existing == null) {
            val r = if (clearRegret) 0.0 else addRegret.coerceIn(0.0, MAX_COMPONENT)
            val b = addBoost.coerceIn(0.0, MAX_COMPONENT)
            if (r >= MIN_KEEP_MAGNITUDE || b >= MIN_KEEP_MAGNITUDE) {
                entries[key] = EntryStat(r, b, nowSec)
            }
            return
        }
        val factor = decayFactor(existing.lastSec, nowSec)
        val nextRegret = if (clearRegret) 0.0 else (existing.regret * factor + addRegret).coerceIn(0.0, MAX_COMPONENT)
        val nextBoost = (existing.boost * factor * decayBoostFactor + addBoost).coerceIn(0.0, MAX_COMPONENT)
        if (nextRegret < MIN_KEEP_MAGNITUDE && nextBoost < MIN_KEEP_MAGNITUDE) {
            entries.remove(key)
        } else {
            existing.regret = nextRegret
            existing.boost = nextBoost
            existing.lastSec = nowSec
        }
    }

    private fun clearRegretLocked(ctx2: String, code: String, word: String, nowSec: Long) {
        val key = EntryKey(ctx2, code, word)
        val existing = entries[key] ?: return
        val factor = decayFactor(existing.lastSec, nowSec)
        existing.regret = 0.0
        existing.boost = (existing.boost * factor).coerceIn(0.0, MAX_COMPONENT)
        existing.lastSec = nowSec
        if (existing.boost < MIN_KEEP_MAGNITUDE) {
            entries.remove(key)
        }
    }

    private fun decayedDeltaLocked(key: EntryKey, nowSec: Long): Double {
        val stat = entries[key] ?: return 0.0
        val factor = decayFactor(stat.lastSec, nowSec)
        if (factor <= 0.0) return 0.0
        return (stat.boost - stat.regret) * factor
    }

    private fun evictIfNeededLocked(nowSec: Long) {
        if (entries.size <= MAX_ENTRIES) return
        val dropCount = entries.size - MAX_ENTRIES
        val victims = entries.entries
            .sortedBy { (_, stat) ->
                val factor = decayFactor(stat.lastSec, nowSec)
                (stat.boost + stat.regret) * factor
            }
            .take(dropCount)
            .map { it.key }
        for (k in victims) entries.remove(k)
    }

    companion object {
        const val MAX_ENTRIES = 4_000
        const val HALF_LIFE_SEC = 21.0 * 24.0 * 3600.0
        const val MAX_AGE_SEC = 90L * 24L * 3600L

        const val BACKSPACE_REGRET = 2.2
        const val BACKSPACE_BOOST = 2.2
        const val GLOBAL_BACKSPACE_REGRET = 1.4
        const val GLOBAL_BACKSPACE_BOOST = 1.4

        const val SKIP_REGRET = 0.10
        const val SKIP_BOOST = 0.35
        const val GLOBAL_SKIP_REGRET = 0.0
        const val GLOBAL_SKIP_BOOST = 0.0

        /** 跨读音或无上文场景下允许改换第 1 位的显式退格悔恨最小净差门槛。 */
        const val EXPLICIT_BACKSPACE_SWAP_THRESHOLD = 1.5

        private const val GLOBAL_MIX_WEIGHT = 0.55
        private const val MAX_COMPONENT = 8.0
        private const val MAX_NET_DELTA = 6.0
        private const val MIN_KEEP_MAGNITUDE = 0.02

        fun empty(): ContextualRegret = ContextualRegret()

        fun parse(text: String, nowSec: Long = currentUnixSec()): ContextualRegret {
            val map = LinkedHashMap<EntryKey, EntryStat>()
            for (line in text.lineSequence()) {
                if (line.isBlank() || line.startsWith("#")) continue
                val fields = line.split('\t')
                if (fields.size < 6) continue
                val ctx2 = extractCtx2(fields[0])
                val code = normalizeCode(fields[1])
                val word = normalizeWord(fields[2])
                val regret = fields[3].trim().toDoubleOrNull() ?: continue
                val boost = fields[4].trim().toDoubleOrNull() ?: continue
                val lastSec = fields[5].trim().toLongOrNull() ?: continue
                if (code.isEmpty() || word.isEmpty() || lastSec <= 0L) continue
                val factor = decayFactor(lastSec, nowSec)
                if (factor <= 0.0) continue
                if (regret * factor < MIN_KEEP_MAGNITUDE && boost * factor < MIN_KEEP_MAGNITUDE) continue
                map[EntryKey(ctx2, code, word)] = EntryStat(
                    regret = regret.coerceIn(0.0, MAX_COMPONENT),
                    boost = boost.coerceIn(0.0, MAX_COMPONENT),
                    lastSec = lastSec,
                )
            }
            val instance = ContextualRegret(map)
            synchronized(instance.lock) { instance.evictIfNeededLocked(nowSec) }
            return instance
        }

        /** 提取最多末尾 2 个简体汉字（或末尾 ASCII 词）作为紧凑上下文键。 */
        fun extractCtx2(context: String): String {
            if (context.isBlank()) return ""
            val simp = HanVariant.toSimplified(context.trim())
            val hanTail = simp.takeLastWhile { it in '\u4E00'..'\u9FFF' }
            if (hanTail.isNotEmpty()) return hanTail.takeLast(2)
            val asciiTail = simp.takeLastWhile { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }
            return asciiTail.lowercase(Locale.ROOT).takeLast(12)
        }

        private fun normalizeCode(code: String): String {
            if (code.isEmpty()) return ""
            val sb = StringBuilder(code.length)
            for (ch in code) {
                val lower = ch.lowercaseChar()
                if (lower in 'a'..'z' || lower in '0'..'9' || lower == ';') sb.append(lower)
            }
            return sb.toString()
        }

        private fun normalizeWord(word: String): String {
            val trimmed = word.trim()
            if (trimmed.isEmpty()) return ""
            return HanVariant.toSimplified(trimmed)
        }

        private fun decayFactor(lastSec: Long, nowSec: Long): Double {
            if (lastSec <= 0L || nowSec <= 0L || nowSec <= lastSec) return 1.0
            val age = nowSec - lastSec
            if (age > MAX_AGE_SEC) return 0.0
            return 0.5.pow(age.toDouble() / HALF_LIFE_SEC)
        }

        private fun formatNum(value: Double): String =
            String.format(Locale.US, "%.4f", value)

        private fun currentUnixSec(): Long = System.currentTimeMillis() / 1000L
    }
}
