// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.util.Locale
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.pow

/**
 * 按应用记本机打过的词（支持中/英与技术词、30 天半衰期衰减、编码索引与 PMI/Lift 门控）：
 *
 * - 每个应用最多维护 [MAX_WORDS]（500）个衰减词条，突破过去全局 top(2) 的局限；
 * - 按当前输入编码（全拼、简拼首字母或英文前缀）精确召回当前应用专属词；
 * - 多应用下通过 PMI/Lift 门控（`lift > 0.7 && effCount >= 2`）过滤各应用都高频出现的泛化停用词，
 *   让微信人名、淘宝物流词、IDE 技术词各归其位、互不污染；
 * - 保持与旧格式 `包名<TAB>词<TAB>次数` 的读写兼容，扩展格式为 `包名<TAB>词<TAB>权重<TAB>时间戳<TAB>编码`。
 */
class AppWords private constructor(
    private val apps: MutableMap<String, MutableMap<String, WordStat>>,
    private val codeIndex: MutableMap<String, MutableMap<String, MutableSet<String>>>,
) {

    private class WordStat(
        var weight: Double,
        var lastSec: Long,
        var code: String = "",
    )

    data class ScoredAppWord(
        val word: String,
        val effectiveCount: Double,
        val lift: Double,
        val boost: Float,
    )

    private val lock = Any()

    /** 记一次上屏（向后兼容旧签名，自动推导编码）；支持纯汉字多字词与安全英文/技术词。 */
    fun record(packageName: String?, word: String) {
        recordWithCode(packageName, word, explicitCode = null, nowSec = currentUnixSec())
    }

    /** 记一次带可选编码与时间戳的上屏。 */
    fun recordWithCode(
        packageName: String?,
        word: String,
        explicitCode: String? = null,
        nowSec: Long = currentUnixSec(),
    ) {
        if (packageName.isNullOrBlank()) return
        val normalized = normalizeWord(word) ?: return
        val pkg = packageName.trim()
        val resolvedCode = normalizeCode(explicitCode) ?: deriveCode(normalized)
        synchronized(lock) {
            if (!apps.containsKey(pkg) && apps.size >= MAX_APPS) {
                evictSmallestAppLocked(nowSec)
            }
            val row = apps.getOrPut(pkg) { HashMap() }
            if (!row.containsKey(normalized) && row.size >= MAX_WORDS) {
                evictSmallestWordLocked(pkg, row, nowSec)
            }
            val existing = row[normalized]
            if (existing == null) {
                row[normalized] = WordStat(1.0, nowSec, resolvedCode)
                indexWordLocked(pkg, normalized, resolvedCode)
            } else {
                existing.weight = (existing.weight * decayFactor(existing.lastSec, nowSec) + 1.0).coerceAtMost(MAX_WEIGHT)
                existing.lastSec = nowSec
                if (existing.code.isEmpty() && resolvedCode.isNotEmpty()) {
                    existing.code = resolvedCode
                    indexWordLocked(pkg, normalized, resolvedCode)
                }
            }
        }
    }

    /** 原子回滚误上屏词（配合 [BackspaceDemoteTracker] 防止误词污染应用词频）。 */
    fun decrement(
        packageName: String?,
        word: String,
        amount: Double = 1.0,
        nowSec: Long = currentUnixSec(),
    ): Boolean {
        if (packageName.isNullOrBlank() || amount <= 0.0) return false
        val normalized = normalizeWord(word) ?: return false
        val pkg = packageName.trim()
        synchronized(lock) {
            val row = apps[pkg] ?: return false
            val stat = row[normalized] ?: return false
            val eff = stat.weight * decayFactor(stat.lastSec, nowSec) - amount
            if (eff < MIN_KEEP_WEIGHT) {
                removeFromIndexLocked(pkg, normalized, stat.code)
                row.remove(normalized)
                if (row.isEmpty()) {
                    apps.remove(pkg)
                    codeIndex.remove(pkg)
                }
            } else {
                stat.weight = eff
                stat.lastSec = nowSec
            }
            return true
        }
    }

    /** 这个应用里最常打的几个词，从多到少；[minCount] 用于过滤只偶然打过一两次的词。 */
    fun top(
        packageName: String?,
        limit: Int = MAX_CANDIDATES,
        minCount: Int = 1,
        nowSec: Long = currentUnixSec(),
    ): List<String> {
        if (packageName.isNullOrBlank() || limit <= 0) return emptyList()
        val floor = minCount.coerceAtLeast(1).toDouble()
        val pkg = packageName.trim()
        synchronized(lock) {
            return apps[pkg]
                ?.entries
                ?.mapNotNull { (word, stat) ->
                    val eff = stat.weight * decayFactor(stat.lastSec, nowSec)
                    if (eff + 1e-6 >= floor) word to eff else null
                }
                ?.sortedWith(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first })
                ?.take(limit)
                ?.map { it.first }
                .orEmpty()
        }
    }

    /**
     * 按当前输入编码（全拼、简拼首字母或英文前缀）召回当前应用的专属高区分度词，
     * 通过 PMI/Lift 门控（`lift > MIN_LIFT && effCount >= MIN_CODE_PROMOTE_COUNT`）排除跨应用泛化词。
     */
    fun lookupByCode(
        packageName: String?,
        code: String,
        limit: Int = 6,
        minCount: Double = MIN_CODE_PROMOTE_COUNT,
        minLift: Double = MIN_LIFT,
        nowSec: Long = currentUnixSec(),
    ): List<ScoredAppWord> {
        if (packageName.isNullOrBlank() || limit <= 0) return emptyList()
        val queryCode = normalizeCode(code) ?: return emptyList()
        val pkg = packageName.trim()
        synchronized(lock) {
            val appRow = apps[pkg] ?: return emptyList()
            val candidates = LinkedHashSet<String>()
            // 1. 精确编码索引命中（含全拼、简拼首字母、英文全词）
            codeIndex[pkg]?.get(queryCode)?.let(candidates::addAll)
            // 2. 英文/技术词前缀命中（queryCode 为纯字母数字 >=2 时扫描应用内非汉字词）
            if (queryCode.length >= 2) {
                for ((word, stat) in appRow) {
                    if (word in candidates) continue
                    if (!isPureHan(word)) {
                        val lowerWord = word.lowercase(Locale.ROOT)
                        if (lowerWord.startsWith(queryCode) || (stat.code.isNotEmpty() && stat.code == queryCode)) {
                            candidates.add(word)
                        }
                    }
                }
            }
            if (candidates.isEmpty()) return emptyList()

            val stats = computeTotalsLocked(pkg, nowSec)
            val multiApp = apps.size >= 2
            val out = ArrayList<ScoredAppWord>(candidates.size)
            for (word in candidates) {
                val stat = appRow[word] ?: continue
                val eff = stat.weight * decayFactor(stat.lastSec, nowSec)
                if (eff + 1e-6 < minCount) continue
                val lift = computeLiftLocked(word, eff, stats, multiApp, nowSec)
                if (lift <= minLift) continue
                // 平滑对数增益，供 CandidateReranker extraBoosts 使用
                val boost = (0.45 * ln(1.0 + eff) * ln(1.0 + lift)).coerceIn(0.15, MAX_APP_BOOST).toFloat()
                out.add(ScoredAppWord(word, eff, lift, boost))
            }
            return out
                .sortedWith(compareByDescending<ScoredAppWord> { it.boost }.thenByDescending { it.effectiveCount }.thenBy { it.word })
                .take(limit)
        }
    }

    /** 计算某词在当前应用下的 PMI/Lift 区分度（供 `CandidateReranker` extraBoosts 注入）。 */
    fun boostFor(
        packageName: String?,
        word: String,
        minCount: Double = MIN_CODE_PROMOTE_COUNT,
        minLift: Double = MIN_LIFT,
        nowSec: Long = currentUnixSec(),
    ): Float {
        if (packageName.isNullOrBlank()) return 0f
        val norm = normalizeWord(word) ?: return 0f
        val pkg = packageName.trim()
        synchronized(lock) {
            val appRow = apps[pkg] ?: return 0f
            val stat = appRow[norm] ?: return 0f
            val eff = stat.weight * decayFactor(stat.lastSec, nowSec)
            if (eff + 1e-6 < minCount) return 0f
            val totals = computeTotalsLocked(pkg, nowSec)
            val lift = computeLiftLocked(norm, eff, totals, apps.size >= 2, nowSec)
            if (lift <= minLift) return 0f
            return (0.45 * ln(1.0 + eff) * ln(1.0 + lift)).coerceIn(0.15, MAX_APP_BOOST).toFloat()
        }
    }

    /** 落盘文本（保持前 3 列兼容旧格式，并附带时间戳与编码）。 */
    fun toText(nowSec: Long = currentUnixSec()): String = synchronized(lock) {
        buildString {
            for ((packageName, row) in apps) {
                for ((word, stat) in row) {
                    val eff = stat.weight * decayFactor(stat.lastSec, nowSec)
                    if (eff < MIN_KEEP_WEIGHT) continue
                    val rounded = ceil(eff - 1e-9).toInt().coerceAtLeast(1)
                    append(packageName).append('\t')
                        .append(word).append('\t')
                        .append(if (eff == rounded.toDouble()) rounded.toString() else String.format(Locale.US, "%.4f", eff))
                        .append('\t').append(if (nowSec > 0L) nowSec else stat.lastSec)
                    if (stat.code.isNotEmpty()) {
                        append('\t').append(stat.code)
                    }
                    append('\n')
                }
            }
        }
    }

    private data class Totals(val appTotal: Double, val globalTotal: Double)

    private fun computeTotalsLocked(pkg: String, nowSec: Long): Totals {
        var appTotal = 0.0
        var globalTotal = 0.0
        for ((appName, row) in apps) {
            var sum = 0.0
            for (stat in row.values) {
                sum += stat.weight * decayFactor(stat.lastSec, nowSec)
            }
            if (appName == pkg) appTotal = sum
            globalTotal += sum
        }
        return Totals(appTotal, globalTotal)
    }

    private fun computeLiftLocked(
        word: String,
        appEff: Double,
        totals: Totals,
        multiApp: Boolean,
        nowSec: Long,
    ): Double {
        if (isGenericStopWord(word)) {
            // 泛化停用词在单应用冷启动阶段就压低；多应用下只有高度集中于某应用才放行
            if (!multiApp) return 0.3
        }
        if (!multiApp) return 1.5
        var wordGlobal = 0.0
        var appSpread = 0
        for (row in apps.values) {
            val st = row[word] ?: continue
            val eff = st.weight * decayFactor(st.lastSec, nowSec)
            if (eff >= MIN_KEEP_WEIGHT) {
                wordGlobal += eff
                appSpread++
            }
        }
        val pWordGivenApp = (appEff + 0.1) / (totals.appTotal + 1.0)
        val pWordGlobal = (wordGlobal + 0.1) / (totals.globalTotal + 1.0)
        val rawLift = if (pWordGlobal > 0.0) pWordGivenApp / pWordGlobal else 0.0
        // 若该词在绝大多数应用均匀出现（且本应用占比不高），再做轻微跨应用熵惩罚
        val spreadPenalty = if (appSpread >= 3 && appEff / wordGlobal.coerceAtLeast(1e-6) < 0.45) 0.55 else 1.0
        return rawLift * spreadPenalty
    }

    private fun indexWordLocked(pkg: String, word: String, code: String) {
        if (code.isEmpty()) return
        val pkgIdx = codeIndex.getOrPut(pkg) { HashMap() }
        pkgIdx.getOrPut(code) { LinkedHashSet(2) }.add(word)
        if (isPureHan(word)) {
            val abbrev = initialsOfPinyin(word)
            if (abbrev.length >= 2 && abbrev != code) {
                pkgIdx.getOrPut(abbrev) { LinkedHashSet(2) }.add(word)
            }
        }
    }

    private fun removeFromIndexLocked(pkg: String, word: String, code: String) {
        val pkgIdx = codeIndex[pkg] ?: return
        if (code.isNotEmpty()) {
            pkgIdx[code]?.remove(word)
            if (pkgIdx[code]?.isEmpty() == true) pkgIdx.remove(code)
        }
        if (isPureHan(word)) {
            val abbrev = initialsOfPinyin(word)
            if (abbrev.isNotEmpty()) {
                pkgIdx[abbrev]?.remove(word)
                if (pkgIdx[abbrev]?.isEmpty() == true) pkgIdx.remove(abbrev)
            }
        }
    }

    private fun evictSmallestAppLocked(nowSec: Long) {
        val victim = apps.minByOrNull { (_, row) ->
            row.values.sumOf { it.weight * decayFactor(it.lastSec, nowSec) }
        }?.key ?: return
        apps.remove(victim)
        codeIndex.remove(victim)
    }

    private fun evictSmallestWordLocked(pkg: String, row: MutableMap<String, WordStat>, nowSec: Long) {
        val victim = row.minByOrNull { (_, stat) ->
            stat.weight * decayFactor(stat.lastSec, nowSec)
        } ?: return
        removeFromIndexLocked(pkg, victim.key, victim.value.code)
        row.remove(victim.key)
    }

    companion object {
        const val MAX_APPS = 200
        const val MAX_WORDS = 500
        const val MAX_CANDIDATES = 2
        const val MIN_PROMOTE_COUNT = 3
        const val MIN_CODE_PROMOTE_COUNT = 2.0
        const val MIN_LIFT = 0.7
        const val HALF_LIFE_SEC = 30.0 * 24.0 * 3600.0
        const val MAX_AGE_SEC = 180L * 24L * 3600L

        private const val MAX_WEIGHT = 5000.0
        private const val MIN_KEEP_WEIGHT = 0.05
        private const val MAX_APP_BOOST = 2.2

        private val GENERIC_STOPS = setOf(
            "我们", "你们", "他们", "这个", "那个", "什么", "怎么", "没有", "可以",
            "不是", "就是", "还是", "已经", "但是", "因为", "所以", "如果", "好的",
            "谢谢", "知道", "觉得", "时候", "现在", "今天", "明天", "一下", "一个",
        )

        fun empty(): AppWords = AppWords(HashMap(), HashMap())

        fun parse(text: String, nowSec: Long = currentUnixSec()): AppWords {
            val instance = AppWords(HashMap(), HashMap())
            text.lineSequence().forEach { line ->
                if (line.isBlank() || line.startsWith("#")) return@forEach
                val fields = line.split('\t')
                if (fields.size < 3) return@forEach
                val pkg = fields[0].trim()
                val word = normalizeWord(fields[1]) ?: return@forEach
                val weight = fields[2].trim().toDoubleOrNull() ?: return@forEach
                val lastSec = fields.getOrNull(3)?.trim()?.toLongOrNull()?.takeIf { it > 0L } ?: nowSec
                val explicitCode = fields.getOrNull(4)?.trim()
                if (pkg.isEmpty() || weight <= 0.0) return@forEach
                val eff = weight * decayFactor(lastSec, nowSec)
                if (eff < MIN_KEEP_WEIGHT) return@forEach
                val code = normalizeCode(explicitCode) ?: deriveCode(word)
                val row = instance.apps.getOrPut(pkg) { HashMap() }
                val existing = row[word]
                if (existing == null) {
                    row[word] = WordStat(weight.coerceAtMost(MAX_WEIGHT), lastSec, code)
                    instance.indexWordLocked(pkg, word, code)
                } else {
                    existing.weight = maxOf(existing.weight, weight).coerceAtMost(MAX_WEIGHT)
                    existing.lastSec = maxOf(existing.lastSec, lastSec)
                    if (existing.code.isEmpty() && code.isNotEmpty()) {
                        existing.code = code
                        instance.indexWordLocked(pkg, word, code)
                    }
                }
            }
            while (instance.apps.size > MAX_APPS) instance.evictSmallestAppLocked(nowSec)
            for ((pkg, row) in instance.apps) {
                while (row.size > MAX_WORDS) instance.evictSmallestWordLocked(pkg, row, nowSec)
            }
            return instance
        }

        private fun normalizeWord(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            if (isPureHan(trimmed)) {
                val simp = HanVariant.toSimplified(trimmed)
                return simp.takeIf { it.length in 2..TypingStats.MAX_WORD_LENGTH }
            }
            return trimmed.takeIf { EnglishLearned.isLearnableToken(it) }
        }

        private fun isPureHan(word: String): Boolean =
            word.isNotEmpty() && word.all { it in '\u4E00'..'\u9FFF' }

        private fun isGenericStopWord(word: String): Boolean = word in GENERIC_STOPS

        private fun normalizeCode(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val sb = StringBuilder(raw.length)
            for (ch in raw) {
                val lower = ch.lowercaseChar()
                if (lower in 'a'..'z' || lower in '0'..'9' || lower == ';') sb.append(lower)
            }
            return sb.toString().ifEmpty { null }
        }

        private fun deriveCode(word: String): String {
            if (!isPureHan(word)) return word.lowercase(Locale.ROOT).filter { it in 'a'..'z' || it in '0'..'9' }
            val pinyin = runCatching { PinyinLexicon.pinyin(word) }.getOrNull() ?: return ""
            return pinyin.replace(" ", "").lowercase(Locale.ROOT)
        }

        private fun initialsOfPinyin(word: String): String {
            val pinyin = runCatching { PinyinLexicon.pinyin(word) }.getOrNull() ?: return ""
            val parts = pinyin.split(' ').filter { it.isNotEmpty() }
            if (parts.size < 2) return ""
            val sb = StringBuilder(parts.size)
            for (p in parts) sb.append(p[0].lowercaseChar())
            return sb.toString()
        }

        private fun decayFactor(lastSec: Long, nowSec: Long): Double {
            if (lastSec <= 0L || nowSec <= 0L || nowSec <= lastSec) return 1.0
            val age = nowSec - lastSec
            if (age > MAX_AGE_SEC) return 0.0
            return 0.5.pow(age.toDouble() / HALF_LIFE_SEC)
        }

        private fun currentUnixSec(): Long = System.currentTimeMillis() / 1000L
    }
}
