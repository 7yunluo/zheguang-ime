// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.PriorityQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream
import kotlin.math.ln

/** 展开面板的笔画数过滤档位。 */
enum class StrokeCountFilter {
    ALL,
    UP_TO_5,
    SIX_TO_9,
    TEN_PLUS,
    ;

    fun matches(strokeCount: Int): Boolean = when (this) {
        ALL -> true
        UP_TO_5 -> strokeCount in 1..5
        SIX_TO_9 -> strokeCount in 6..9
        TEN_PLUS -> strokeCount >= 10
    }
}

/** 一条带完整打分依据的笔画候选。 */
data class StrokeCandidate(
    val text: String,
    val code: String,
    val strokeCount: Int,
    val freq: Int,
    val tier: Int,
    val isExact: Boolean,
    val isVariant: Boolean,
    val score: Float,
)

/** 笔画查询分页结果。 */
data class StrokeQueryResult(
    val candidates: List<StrokeCandidate>,
    val hasMore: Boolean,
    val totalModernCount: Int,
) {
    /** 候选字面列表。 */
    val words: List<String> get() = candidates.map { it.text }
}

/** 次级续接部件/偏旁描述。 */
data class ContinuationComponent(
    val symbol: String,
    val codes: List<String>,
)

/**
 * 原生纯 Kotlin 高性能五笔画检索引擎（零 JNI / 零 Android 依赖）。
 *
 * 彻底绕开 `librime` `table_translator` 写死的“剩码长度优先 + BFS 分批截断”死锁：
 * - **双层紧凑索引**：
 *   1. **现代常用层（Tier-0 一级常用字 + Tier-1 通用 BMP）**：所有条目按五笔画序（`h<s<p<n<z`）
 *      排序摊平为原始数组，配合紧凑 5 叉 Trie 使任意前缀子树对应一段连续区间 `[subStart, subEnd)`；
 *      对大子树浅层节点懒缓存 Top-K，常规 1~4 画查询 O(1) < 0.05ms，5+ 画扫描 < 0.1ms；
 *   2. **生僻兜底层（Tier-2 Ext-A / Ext-B+ / 冷门字）**：按笔画序排序的紧凑数组二分查找，
 *      **绝不污染 1~5 画现代前缀 Top-10**，仅在所有 Tier-0/1 候选全部展示完毕后（精确全码优先）兜底出现；
 * - **全能力支持**：融合真字频 + 有界精确加分 + 温和余画罚分 + 容错变体轻罚分 + 任意多通配符 `*`
 *   分支定界检索 + 多变体部首前缀联合查询 + 次级部件推荐 + 上下文 bigram 提权 + 前缀级个人词频学习 + 真无限分页。
 */
class StrokeEngine private constructor(
    // 唯一汉字池（支持代理对 Ext-B+）
    private val charPool: Array<String>,
    private val bmpCharToId: IntArray,
    private val suppCharToId: HashMap<String, Int>,
    private val charCanonicalCode: Array<String>,
    private val charCanonicalLen: ByteArray,

    // Modern (Tier-0 & Tier-1) 按 (code, variant, -freq) 排序的扁平条目数组
    private val modCodes: Array<String>,
    private val modCharId: IntArray,
    private val modCodeLen: ByteArray,
    private val modFreq: IntArray,
    private val modLogFreq: FloatArray,
    private val modTier: ByteArray,
    private val modVariant: BooleanArray,

    // Modern 紧凑 5 叉 Trie（节点数 N，children 大小 N*5）
    private val trieChildren: IntArray,
    private val trieSubStart: IntArray,
    private val trieSubEnd: IntArray,
    private val trieMaxBaseScore: FloatArray,

    // 反向索引 CSR：charId -> modern 条目下标列表（O(1) 召回上下文/个人学习字，绝不被浅层缓存漏掉）
    private val charModOffsets: IntArray,
    private val charModEntries: IntArray,

    // Rare (Tier-2) 按 code 排序的紧凑二分表
    private val rareCodes: Array<String>,
    private val rareCharId: IntArray,
    private val rareFreq: IntArray,
    private val rareLogFreq: FloatArray,
    private val rareVariant: BooleanArray,
) {

    /** 打分超参数配置（默认参数经真实 `stroke_dict.tsv.gz` 全量基线与 #2 错位治理校准）。 */
    data class ScoringConfig(
        val tier0Bonus: Float = 1.00f,
        val remPenalty: Float = 0.04f,
        val maxRemCounted: Int = 14,
        val variantPenalty: Float = 2.20f,
        val variantExactPenalty: Float = 1.45f,
        val secondaryRadicalPenalty: Float = 0.12f,
        val len1HighFreqThreshold: Int = 500_000,
        val exactBonusLen1High: Float = 2.50f,
        val exactBonusLen1Low: Float = 0.35f,
        val exactBonusLen2Tier0: Float = 2.15f,
        val exactBonusLen2Tier1: Float = 0.90f,
        val exactBonusLen3Tier0: Float = 2.65f,
        val exactBonusLen3Tier0HighFreqSlope: Float = 0.35f,
        val exactBonusLen3Tier0HighFreqCap: Float = 0.65f,
        val exactBonusLen3Tier1: Float = 1.30f,
        val exactBonusLen4Tier0Base: Float = 2.90f,
        val exactBonusLen4Tier0Max: Float = 4.10f,
        val exactBonusLen5Tier0Base: Float = 3.40f,
        val exactBonusLen5Tier0Max: Float = 4.40f,
        val exactBonusLen6PlusTier0Base: Float = 4.10f,
        val exactBonusLen4PlusTier0: Float = 4.60f,
        val exactBonusLen4PlusTier1: Float = 2.60f,
        val exactVariantDiscount: Float = 0.68f,
        val capVariantUnderCanonicalExact: Boolean = true,
        val variantUnderCanonicalMargin: Float = 0.05f,
        val longUnfinishedContextDampMinRem: Int = 6,
        val longUnfinishedContextDampPerRem: Float = 0.03f,
        val longUnfinishedContextDampMaxSteps: Int = 5,
    )

    private class ShallowBucket(
        val entries: IntArray,
        val totalUnique: Int,
        val truncated: Boolean,
    )

    /** 大子树浅层节点的 Top-K 预排序缓存：nodeId -> 排序去重后的 modern 条目下标与精确总数。 */
    private val shallowCache = ConcurrentHashMap<Int, ShallowBucket>()

    /** 唯一汉字总数。 */
    val size: Int get() = charPool.size

    /** 总条目数（含变体与生僻兜底层）。 */
    val entryCount: Int get() = modCharId.size + rareCharId.size

    /** 现代常用层条目数（Tier-0 + Tier-1）。 */
    val modernEntryCount: Int get() = modCharId.size

    /** 引擎是否可用（非空词库）。 */
    val isAvailable: Boolean get() = charPool.isNotEmpty()

    private fun lookupCharId(char: String): Int {
        if (char.isEmpty()) return -1
        if (char.length == 1) {
            val code = char[0].code
            return if (code < bmpCharToId.size) bmpCharToId[code] else -1
        }
        return suppCharToId[char] ?: -1
    }

    /** 查询某字的最短规范笔画码；未收录返回 null。 */
    fun canonicalCodeOf(char: String): String? {
        val id = lookupCharId(char)
        if (id < 0) return null
        return charCanonicalCode[id].ifEmpty { null }
    }

    /** 查询某字的规范笔画数；未收录返回 0。 */
    fun strokeCountOf(char: String): Int {
        val id = lookupCharId(char)
        if (id < 0) return 0
        return charCanonicalLen[id].toInt() and 0xFF
    }

    /** 词库是否收录该字。 */
    fun containsChar(char: String): Boolean = lookupCharId(char) >= 0

    /** 便捷候选文本列表查询。 */
    fun candidates(
        code: String,
        limit: Int = DEFAULT_LIMIT,
        offset: Int = 0,
        filter: StrokeCountFilter = StrokeCountFilter.ALL,
        contextBoosts: Map<Char, Float> = emptyMap(),
        personalBoosts: Map<String, Float> = emptyMap(),
        personalHistory: StrokeUserHistory? = null,
        exactCodeCounts: Map<String, Int> = emptyMap(),
        nowSec: Long = System.currentTimeMillis() / 1000L,
        blocked: Set<String> = emptySet(),
        config: ScoringConfig = DEFAULT_CONFIG,
    ): List<String> = query(
        code = code,
        limit = limit,
        offset = offset,
        filter = filter,
        contextBoosts = contextBoosts,
        personalBoosts = personalBoosts,
        personalHistory = personalHistory,
        exactCodeCounts = exactCodeCounts,
        nowSec = nowSec,
        blocked = blocked,
        config = config,
    ).words

    /**
     * 单模式笔画查询（支持普通前缀 `[hspnz]+` 与任意多通配符 `*`）。
     */
    fun query(
        code: String,
        limit: Int = DEFAULT_LIMIT,
        offset: Int = 0,
        filter: StrokeCountFilter = StrokeCountFilter.ALL,
        contextBoosts: Map<Char, Float> = emptyMap(),
        personalBoosts: Map<String, Float> = emptyMap(),
        personalHistory: StrokeUserHistory? = null,
        exactCodeCounts: Map<String, Int> = emptyMap(),
        nowSec: Long = System.currentTimeMillis() / 1000L,
        blocked: Set<String> = emptySet(),
        config: ScoringConfig = DEFAULT_CONFIG,
    ): StrokeQueryResult {
        val clean = sanitizePattern(code)
        if (clean.isEmpty() || limit <= 0 || offset < 0 || !isAvailable) {
            return EMPTY_RESULT
        }
        return queryPatterns(
            patterns = listOf(clean),
            limit = limit,
            offset = offset,
            filter = filter,
            contextBoosts = contextBoosts,
            personalBoosts = personalBoosts,
            personalHistory = personalHistory,
            exactCodeCounts = exactCodeCounts,
            nowSec = nowSec,
            blocked = blocked,
            config = config,
        )
    }

    /**
     * 多变体部首前缀 + 后续笔画联合查询（例：`氵` 传 `["nnh", "nnn"]` + 后继 `"p*"`）。
     */
    fun queryWithRadicals(
        radicalCodes: List<String>,
        suffixCode: String = "",
        limit: Int = DEFAULT_LIMIT,
        offset: Int = 0,
        filter: StrokeCountFilter = StrokeCountFilter.ALL,
        contextBoosts: Map<Char, Float> = emptyMap(),
        personalBoosts: Map<String, Float> = emptyMap(),
        personalHistory: StrokeUserHistory? = null,
        exactCodeCounts: Map<String, Int> = emptyMap(),
        nowSec: Long = System.currentTimeMillis() / 1000L,
        blocked: Set<String> = emptySet(),
        config: ScoringConfig = DEFAULT_CONFIG,
    ): StrokeQueryResult {
        if (limit <= 0 || offset < 0 || !isAvailable) return EMPTY_RESULT
        val cleanSuffix = sanitizePattern(suffixCode)
        val patterns = ArrayList<String>(maxOf(1, radicalCodes.size))
        for (rad in radicalCodes) {
            val cleanRad = sanitizePattern(rad)
            if (cleanRad.isEmpty()) continue
            val combined = cleanRad + cleanSuffix
            if (combined.isNotEmpty() && combined !in patterns) patterns.add(combined)
        }
        if (patterns.isEmpty()) {
            return if (cleanSuffix.isEmpty()) EMPTY_RESULT else query(
                code = cleanSuffix,
                limit = limit,
                offset = offset,
                filter = filter,
                contextBoosts = contextBoosts,
                personalBoosts = personalBoosts,
                personalHistory = personalHistory,
                exactCodeCounts = exactCodeCounts,
                nowSec = nowSec,
                blocked = blocked,
                config = config,
            )
        }
        return queryPatterns(
            patterns = patterns,
            limit = limit,
            offset = offset,
            filter = filter,
            contextBoosts = contextBoosts,
            personalBoosts = personalBoosts,
            personalHistory = personalHistory,
            exactCodeCounts = exactCodeCounts,
            nowSec = nowSec,
            blocked = blocked,
            config = config,
        )
    }

    /**
     * 次级续接部件推荐：给定当前已输入笔画/部首前缀 [prefixCodes]，筛选接在其后能组成高频现代汉字的
     * 常用部件（供左侧 `StrokeRadicalStripView` 在无更长首部首匹配时展示）。
     */
    fun suggestContinuationComponents(
        prefixCodes: List<String>,
        components: List<ContinuationComponent>,
        limit: Int = 12,
    ): List<ContinuationComponent> {
        if (prefixCodes.isEmpty() || components.isEmpty() || limit <= 0 || !isAvailable) return emptyList()
        val cleanPrefixes = prefixCodes.mapNotNull { sanitizeExactStrokes(it).ifEmpty { null } }
        if (cleanPrefixes.isEmpty()) return emptyList()

        val scored = ArrayList<Pair<ContinuationComponent, Float>>(components.size)
        for (comp in components) {
            var bestScore = Float.NEGATIVE_INFINITY
            for (compCode in comp.codes) {
                val cleanComp = sanitizeExactStrokes(compCode)
                if (cleanComp.isEmpty()) continue
                for (prefix in cleanPrefixes) {
                    val combined = prefix + cleanComp
                    val range = findModernRange(combined)
                    if (range < 0L) continue
                    val start = (range ushr 32).toInt()
                    val end = range.toInt()
                    val count = end - start
                    if (count <= 0) continue
                    val maxScore = if (combined.length <= MAX_TRIE_DEPTH) {
                        val target = walkTrie(combined)
                        if (target >= 0) trieMaxBaseScore[target] else maxBaseScoreInRange(start, end)
                    } else {
                        maxBaseScoreInRange(start, end)
                    }
                    val sc = maxScore + 0.35f * ln(1.0 + count.toDouble()).toFloat()
                    if (sc > bestScore) bestScore = sc
                }
            }
            if (bestScore > Float.NEGATIVE_INFINITY) {
                scored.add(comp to bestScore)
            }
        }
        if (scored.isEmpty()) return emptyList()
        scored.sortByDescending { it.second }
        return scored.take(limit).map { it.first }
    }

    private fun queryPatterns(
        patterns: List<String>,
        limit: Int,
        offset: Int,
        filter: StrokeCountFilter,
        contextBoosts: Map<Char, Float>,
        personalBoosts: Map<String, Float>,
        personalHistory: StrokeUserHistory?,
        exactCodeCounts: Map<String, Int>,
        nowSec: Long,
        blocked: Set<String>,
        config: ScoringConfig,
    ): StrokeQueryResult {
        val want = offset + limit + 1 // 多取 1 条判断 hasMore
        val hasPersonal = personalBoosts.isNotEmpty() ||
            (personalHistory != null && !personalHistory.isEmpty()) ||
            exactCodeCounts.isNotEmpty()
        val useDefaultConfig = config == DEFAULT_CONFIG
        val canUseShallowCache = filter == StrokeCountFilter.ALL &&
            useDefaultConfig &&
            want <= SHALLOW_CACHE_SAFE_WANT

        // charId -> (bestEntryIdx, bestScore, bestIsExact)
        val bestByChar = HashMap<Int, BestMatch>(minOf(want * 2, 512))
        var anyModernTruncatedByCache = false
        var totalModernEstimate = 0

        fun personalBoostOf(word: String, inputLen: Int, isExact: Boolean): Float {
            if (!hasPersonal) return 0f
            var pb = personalBoosts[word] ?: 0f
            if (personalHistory != null) {
                pb += personalHistory.boostFor(
                    word = word,
                    inputLen = inputLen,
                    isExact = isExact,
                    nowSec = nowSec,
                    exactCodeCount = exactCodeCounts[word] ?: 0,
                )
            } else {
                val ec = exactCodeCounts[word] ?: 0
                if (ec > 0) {
                    val raw = if (ec == 1) 0.95f else (1.55 + 0.65 * ln(1.0 + ec.toDouble())).toFloat().coerceAtMost(2.9f)
                    pb += if (isExact) raw * 1.05f else raw
                }
            }
            return pb
        }

        fun contextBoostOf(word: String): Float {
            if (contextBoosts.isEmpty() || word.isEmpty()) return 0f
            return contextBoosts[word[0]] ?: 0f
        }

        fun considerModernEntry(entryIdx: Int, inputLen: Int, extraPenalty: Float) {
            val cid = modCharId[entryIdx]
            val canonicalLen = charCanonicalLen[cid].toInt() and 0xFF
            if (!filter.matches(canonicalLen)) return
            val word = charPool[cid]
            if (blocked.isNotEmpty() && word in blocked) return

            val codeLen = modCodeLen[entryIdx].toInt() and 0xFF
            val isExact = codeLen == inputLen
            val rem = (codeLen - inputLen).coerceAtLeast(0)
            val ctxBoost = contextBoostOf(word)
            val persBoost = personalBoostOf(word, inputLen, isExact)
            val score = scoreModernEntry(
                logFreq = modLogFreq[entryIdx],
                freq = modFreq[entryIdx],
                tier = modTier[entryIdx].toInt(),
                isVariant = modVariant[entryIdx],
                isExact = isExact,
                inputLen = inputLen,
                remaining = rem,
                contextBoost = ctxBoost,
                personalBoost = persBoost,
                extraPenalty = extraPenalty,
                config = config,
            )
            val prev = bestByChar[cid]
            if (prev == null || score > prev.score ||
                (score == prev.score && isExact && !prev.isExact) ||
                (score == prev.score && !modVariant[entryIdx] && modVariant[prev.entryIdx])
            ) {
                val hasPersonalOverride = (exactCodeCounts[word] ?: 0) >= 2
                bestByChar[cid] = BestMatch(entryIdx, score, isExact, hasPersonalOverride)
            }
        }

        for ((patIdx, pattern) in patterns.withIndex()) {
            val radPenalty = if (patIdx == 0) 0f else config.secondaryRadicalPenalty
            val inputLen = pattern.length
            val hasWildcard = pattern.indexOf(WILDCARD) >= 0

            if (!hasWildcard) {
                if (inputLen <= MAX_TRIE_DEPTH) {
                    val node = walkTrie(pattern)
                    if (node < 0) continue
                    val start = trieSubStart[node]
                    val end = trieSubEnd[node]
                    val span = end - start
                    if (canUseShallowCache && span > SHALLOW_SCAN_THRESHOLD) {
                        val bucket = getOrBuildShallowCache(node, inputLen)
                        totalModernEstimate += bucket.totalUnique
                        for (entryIdx in bucket.entries) {
                            considerModernEntry(entryIdx, inputLen, radPenalty)
                        }
                        if (bucket.truncated) anyModernTruncatedByCache = true
                    } else {
                        totalModernEstimate += span
                        for (entryIdx in start until end) {
                            considerModernEntry(entryIdx, inputLen, radPenalty)
                        }
                    }
                } else {
                    val range = findModernRange(pattern)
                    if (range < 0L) continue
                    val start = (range ushr 32).toInt()
                    val end = range.toInt()
                    totalModernEstimate += (end - start)
                    for (entryIdx in start until end) {
                        considerModernEntry(entryIdx, inputLen, radPenalty)
                    }
                }
            } else {
                val triePattern = if (inputLen <= MAX_TRIE_DEPTH) pattern else pattern.substring(0, MAX_TRIE_DEPTH)
                val needsTailFilter = inputLen > MAX_TRIE_DEPTH
                val nodes = collectWildcardNodes(triePattern)
                for (node in nodes) {
                    val start = trieSubStart[node]
                    val end = trieSubEnd[node]
                    val span = end - start
                    if (!needsTailFilter && canUseShallowCache && span > SHALLOW_SCAN_THRESHOLD) {
                        val bucket = getOrBuildShallowCache(node, inputLen)
                        totalModernEstimate += bucket.totalUnique
                        for (entryIdx in bucket.entries) {
                            considerModernEntry(entryIdx, inputLen, radPenalty)
                        }
                        if (bucket.truncated) anyModernTruncatedByCache = true
                    } else if (!needsTailFilter) {
                        totalModernEstimate += span
                        for (entryIdx in start until end) {
                            considerModernEntry(entryIdx, inputLen, radPenalty)
                        }
                    } else {
                        for (entryIdx in start until end) {
                            if (matchesPatternPrefix(modCodes[entryIdx], pattern)) {
                                totalModernEstimate++
                                considerModernEntry(entryIdx, inputLen, radPenalty)
                            }
                        }
                    }
                }
            }
        }

        // 若命中了浅层缓存，额外通过反向索引 O(1) 召回上下文提权字与个人常用字，防止高相关低频字被浅层缓存截断
        if (anyModernTruncatedByCache && (contextBoosts.isNotEmpty() || hasPersonal)) {
            val extraWords = HashSet<String>(64)
            for (ch in contextBoosts.keys) extraWords.add(ch.toString())
            for (w in personalBoosts.keys) extraWords.add(w)
            for (w in exactCodeCounts.keys) extraWords.add(w)
            if (personalHistory != null && !personalHistory.isEmpty()) {
                for (w in personalHistory.trackedWords()) extraWords.add(w)
            }
            for (word in extraWords) {
                if (blocked.isNotEmpty() && word in blocked) continue
                val cid = lookupCharId(word)
                if (cid < 0) continue
                val from = charModOffsets[cid]
                val until = charModOffsets[cid + 1]
                if (from >= until) continue
                for (idx in from until until) {
                    val entryIdx = charModEntries[idx]
                    val entryCode = modCodes[entryIdx]
                    for ((patIdx, pattern) in patterns.withIndex()) {
                        if (matchesPatternPrefix(entryCode, pattern)) {
                            val radPenalty = if (patIdx == 0) 0f else config.secondaryRadicalPenalty
                            considerModernEntry(entryIdx, pattern.length, radPenalty)
                        }
                    }
                }
            }
        }

        // 若因过滤或大量 blocked 导致浅层缓存结果不足 want，回退全量子树扫描一次
        if (anyModernTruncatedByCache && bestByChar.size < want && blocked.isNotEmpty()) {
            bestByChar.clear()
            for ((patIdx, pattern) in patterns.withIndex()) {
                val radPenalty = if (patIdx == 0) 0f else config.secondaryRadicalPenalty
                val inputLen = pattern.length
                val hasWild = pattern.indexOf(WILDCARD) >= 0
                if (!hasWild) {
                    val range = findModernRange(pattern)
                    if (range < 0L) continue
                    val start = (range ushr 32).toInt()
                    val end = range.toInt()
                    for (entryIdx in start until end) {
                        considerModernEntry(entryIdx, inputLen, radPenalty)
                    }
                } else {
                    val triePattern = if (inputLen <= MAX_TRIE_DEPTH) pattern else pattern.substring(0, MAX_TRIE_DEPTH)
                    val needsTailFilter = inputLen > MAX_TRIE_DEPTH
                    val nodes = collectWildcardNodes(triePattern)
                    for (node in nodes) {
                        for (entryIdx in trieSubStart[node] until trieSubEnd[node]) {
                            if (!needsTailFilter || matchesPatternPrefix(modCodes[entryIdx], pattern)) {
                                considerModernEntry(entryIdx, inputLen, radPenalty)
                            }
                        }
                    }
                }
            }
            anyModernTruncatedByCache = false
        }

        // 规范全码严格压制同码倒插笔变体全码（木/月/飞/几/反/五/队/公等正码稳居 #1，变体紧贴 #2；
        // 若用户在该精确码下已多次主动选过某变体字，尊重用户个人显式选择）
        if (config.capVariantUnderCanonicalExact && bestByChar.isNotEmpty()) {
            val singleExactPattern = patterns.size == 1 && patterns[0].indexOf(WILDCARD) < 0
            if (singleExactPattern) {
                var maxCanonT0Exact = Float.NEGATIVE_INFINITY
                for (m in bestByChar.values) {
                    if (m.isExact && !modVariant[m.entryIdx] && modTier[m.entryIdx].toInt() == 0 && m.score > maxCanonT0Exact) {
                        maxCanonT0Exact = m.score
                    }
                }
                if (maxCanonT0Exact > Float.NEGATIVE_INFINITY) {
                    val capScore = maxCanonT0Exact - config.variantUnderCanonicalMargin
                    for (m in bestByChar.values) {
                        if (m.isExact && modVariant[m.entryIdx] && !m.hasPersonalOverride && m.score >= maxCanonT0Exact) {
                            m.score = capScore
                        }
                    }
                }
            } else {
                var maxCanonByCode: HashMap<String, Float>? = null
                for (m in bestByChar.values) {
                    if (m.isExact && !modVariant[m.entryIdx] && modTier[m.entryIdx].toInt() == 0) {
                        val map = maxCanonByCode ?: HashMap<String, Float>(8).also { maxCanonByCode = it }
                        val code = modCodes[m.entryIdx]
                        val cur = map[code]
                        if (cur == null || m.score > cur) map[code] = m.score
                    }
                }
                val canonMap = maxCanonByCode
                if (canonMap != null) {
                    for (m in bestByChar.values) {
                        if (m.isExact && modVariant[m.entryIdx] && !m.hasPersonalOverride) {
                            val canonTop = canonMap[modCodes[m.entryIdx]]
                            if (canonTop != null && m.score >= canonTop) {
                                m.score = canonTop - config.variantUnderCanonicalMargin
                            }
                        }
                    }
                }
            }
        }

        // 排序现代常用候选
        val modernSorted = bestByChar.entries.sortedWith(
            Comparator { a, b ->
                val cmp = b.value.score.compareTo(a.value.score)
                if (cmp != 0) return@Comparator cmp
                val freqCmp = modFreq[b.value.entryIdx].compareTo(modFreq[a.value.entryIdx])
                if (freqCmp != 0) return@Comparator freqCmp
                a.key.compareTo(b.key)
            },
        )

        val modernUniqueCount = if (anyModernTruncatedByCache) {
            maxOf(modernSorted.size, totalModernEstimate)
        } else {
            modernSorted.size
        }

        // Tier-2 生僻/扩展 A 兜底策略：
        // - 当现代常用层已有候选时，仅在全部现代候选之后追加「精确全码」匹配的 Tier-2（绝不把非精确 Ext-A 补全塞进前 10 槽）；
        // - 当现代常用层完全无命中（0 条）时，允许返回 Tier-2 精确与前缀补全兜底，确保生僻字仍可查出。
        val rareCandidates = if (!anyModernTruncatedByCache && modernSorted.size < want && rareCodes.isNotEmpty()) {
            collectRareFallback(
                patterns = patterns,
                seenCharIds = bestByChar.keys,
                needed = want - modernSorted.size,
                includeCompletions = modernSorted.isEmpty(),
                filter = filter,
                blocked = blocked,
            )
        } else {
            emptyList()
        }

        val totalAvailable = modernSorted.size + rareCandidates.size
        val hasMore = anyModernTruncatedByCache || totalAvailable > offset + limit
        if (offset >= totalAvailable) {
            return StrokeQueryResult(emptyList(), hasMore = anyModernTruncatedByCache, totalModernCount = modernUniqueCount)
        }

        val endIdx = minOf(offset + limit, totalAvailable)
        val out = ArrayList<StrokeCandidate>(endIdx - offset)
        for (i in offset until endIdx) {
            if (i < modernSorted.size) {
                val entry = modernSorted[i]
                val cid = entry.key
                val m = entry.value
                val eIdx = m.entryIdx
                out.add(
                    StrokeCandidate(
                        text = charPool[cid],
                        code = modCodes[eIdx],
                        strokeCount = charCanonicalLen[cid].toInt() and 0xFF,
                        freq = modFreq[eIdx],
                        tier = modTier[eIdx].toInt(),
                        isExact = m.isExact,
                        isVariant = modVariant[eIdx],
                        score = m.score,
                    ),
                )
            } else {
                out.add(rareCandidates[i - modernSorted.size])
            }
        }
        return StrokeQueryResult(
            candidates = out,
            hasMore = hasMore,
            totalModernCount = modernUniqueCount,
        )
    }

    /** 懒构建并缓存大子树浅层节点的 Top-K 现代条目（默认参数、无上下文/个人加分时的静态基准排序）。 */
    private fun getOrBuildShallowCache(node: Int, inputLen: Int): ShallowBucket {
        shallowCache[node]?.let { return it }
        val start = trieSubStart[node]
        val end = trieSubEnd[node]
        val bestByChar = HashMap<Int, BestMatch>(minOf(end - start, 2048))
        val cfg = DEFAULT_CONFIG
        for (entryIdx in start until end) {
            val cid = modCharId[entryIdx]
            val codeLen = modCodeLen[entryIdx].toInt() and 0xFF
            val isExact = codeLen == inputLen
            val rem = (codeLen - inputLen).coerceAtLeast(0)
            val score = scoreModernEntry(
                logFreq = modLogFreq[entryIdx],
                freq = modFreq[entryIdx],
                tier = modTier[entryIdx].toInt(),
                isVariant = modVariant[entryIdx],
                isExact = isExact,
                inputLen = inputLen,
                remaining = rem,
                contextBoost = 0f,
                personalBoost = 0f,
                extraPenalty = 0f,
                config = cfg,
            )
            val prev = bestByChar[cid]
            if (prev == null || score > prev.score ||
                (score == prev.score && isExact && !prev.isExact) ||
                (score == prev.score && !modVariant[entryIdx] && modVariant[prev.entryIdx])
            ) {
                bestByChar[cid] = BestMatch(entryIdx, score, isExact)
            }
        }
        if (cfg.capVariantUnderCanonicalExact && bestByChar.isNotEmpty()) {
            var maxCanonT0Exact = Float.NEGATIVE_INFINITY
            for (m in bestByChar.values) {
                if (m.isExact && !modVariant[m.entryIdx] && modTier[m.entryIdx].toInt() == 0 && m.score > maxCanonT0Exact) {
                    maxCanonT0Exact = m.score
                }
            }
            if (maxCanonT0Exact > Float.NEGATIVE_INFINITY) {
                val capScore = maxCanonT0Exact - cfg.variantUnderCanonicalMargin
                for (m in bestByChar.values) {
                    if (m.isExact && modVariant[m.entryIdx] && m.score >= maxCanonT0Exact) {
                        m.score = capScore
                    }
                }
            }
        }
        val sorted = bestByChar.values.sortedWith(
            Comparator { a, b ->
                val cmp = b.score.compareTo(a.score)
                if (cmp != 0) cmp else modFreq[b.entryIdx].compareTo(modFreq[a.entryIdx])
            },
        )
        val truncated = sorted.size > SHALLOW_CACHE_SIZE
        val cap = minOf(sorted.size, SHALLOW_CACHE_SIZE)
        val bucket = ShallowBucket(
            entries = IntArray(cap) { sorted[it].entryIdx },
            totalUnique = sorted.size,
            truncated = truncated,
        )
        shallowCache.putIfAbsent(node, bucket)
        return bucket
    }

    /**
     * 收集通配符模式在 5 叉 Trie 中匹配的全部终节点：
     * - 1~3 个通配符直接快速 DFS 枚举全部合法分支；
     * - 4+ 个通配符自动切换分支定界优先队列，按子树 `trieMaxBaseScore` 剪枝保留最高潜力的节点集合。
     */
    private fun collectWildcardNodes(pattern: String): IntArray {
        val len = pattern.length
        var wildcardCount = 0
        for (i in 0 until len) if (pattern[i] == WILDCARD) wildcardCount++

        if (wildcardCount <= 3) {
            val out = IntArrayList(32)
            fun dfs(node: Int, pos: Int) {
                if (pos == len) {
                    out.add(node)
                    return
                }
                val ch = pattern[pos]
                val base = node * ALPHABET_SIZE
                if (ch == WILDCARD) {
                    for (d in 0 until ALPHABET_SIZE) {
                        val child = trieChildren[base + d]
                        if (child >= 0) dfs(child, pos + 1)
                    }
                } else {
                    val d = strokeIndex(ch)
                    if (d >= 0) {
                        val child = trieChildren[base + d]
                        if (child >= 0) dfs(child, pos + 1)
                    }
                }
            }
            dfs(0, 0)
            return out.toArray()
        }

        // 4+ 通配符：最佳优先分支定界（按子树最大基础分降序展开）
        data class SearchState(val node: Int, val pos: Int, val upperBound: Float)
        val pq = PriorityQueue<SearchState>(64) { a, b -> b.upperBound.compareTo(a.upperBound) }
        pq.add(SearchState(0, 0, trieMaxBaseScore[0]))
        val out = IntArrayList(MAX_WILDCARD_TERMINAL_NODES)
        var expansions = 0
        while (pq.isNotEmpty() && out.size < MAX_WILDCARD_TERMINAL_NODES && expansions < MAX_WILDCARD_EXPANSIONS) {
            val cur = pq.poll()!!
            if (cur.pos == len) {
                out.add(cur.node)
                continue
            }
            expansions++
            val ch = pattern[cur.pos]
            val base = cur.node * ALPHABET_SIZE
            if (ch == WILDCARD) {
                for (d in 0 until ALPHABET_SIZE) {
                    val child = trieChildren[base + d]
                    if (child >= 0) pq.add(SearchState(child, cur.pos + 1, trieMaxBaseScore[child]))
                }
            } else {
                val d = strokeIndex(ch)
                if (d >= 0) {
                    val child = trieChildren[base + d]
                    if (child >= 0) pq.add(SearchState(child, cur.pos + 1, trieMaxBaseScore[child]))
                }
            }
        }
        return out.toArray()
    }

    /** Tier-2 生僻/扩展 A 兜底查询：精确全码优先；仅当 [includeCompletions] 为真（现代层 0 命中）时附加前缀补全。 */
    private fun collectRareFallback(
        patterns: List<String>,
        seenCharIds: Set<Int>,
        needed: Int,
        includeCompletions: Boolean,
        filter: StrokeCountFilter,
        blocked: Set<String>,
    ): List<StrokeCandidate> {
        if (needed <= 0) return emptyList()
        val exactMap = LinkedHashMap<Int, StrokeCandidate>()
        val compMap = if (includeCompletions) LinkedHashMap<Int, StrokeCandidate>() else null

        fun considerRare(idx: Int, inputLen: Int) {
            val code = rareCodes[idx]
            val isExact = code.length == inputLen
            if (!isExact && compMap == null) return
            val cid = rareCharId[idx]
            if (cid in seenCharIds) return
            val canonicalLen = charCanonicalLen[cid].toInt() and 0xFF
            if (!filter.matches(canonicalLen)) return
            val word = charPool[cid]
            if (blocked.isNotEmpty() && word in blocked) return
            val isVariant = rareVariant[idx]
            val score = rareLogFreq[idx] +
                (if (isExact) 5.0f else -0.18f * (code.length - inputLen).coerceAtMost(16)) -
                (if (isVariant) 0.5f else 0f) - 100.0f // Tier-2 分数段严格低于 Tier-0/1
            val cand = StrokeCandidate(
                text = word,
                code = code,
                strokeCount = canonicalLen,
                freq = rareFreq[idx],
                tier = 2,
                isExact = isExact,
                isVariant = isVariant,
                score = score,
            )
            if (isExact) {
                val prev = exactMap[cid]
                if (prev == null || cand.score > prev.score) exactMap[cid] = cand
            } else if (compMap != null) {
                val prev = compMap[cid]
                if (prev == null || cand.score > prev.score) compMap[cid] = cand
            }
        }

        for (pattern in patterns) {
            val inputLen = pattern.length
            if (pattern.indexOf(WILDCARD) < 0) {
                var idx = lowerBoundRare(pattern)
                while (idx < rareCodes.size && rareCodes[idx].startsWith(pattern)) {
                    considerRare(idx, inputLen)
                    if (!includeCompletions && rareCodes[idx].length > inputLen) break
                    idx++
                }
            } else {
                // 带通配符兜底：若前缀无通配符则先缩小二分范围
                val fixedPrefixLen = pattern.indexOf(WILDCARD)
                val startIdx = if (fixedPrefixLen > 0) lowerBoundRare(pattern.substring(0, fixedPrefixLen)) else 0
                val fixedPrefix = if (fixedPrefixLen > 0) pattern.substring(0, fixedPrefixLen) else ""
                var idx = startIdx
                while (idx < rareCodes.size) {
                    val code = rareCodes[idx]
                    if (fixedPrefixLen > 0 && !code.startsWith(fixedPrefix)) break
                    if (matchesPatternPrefix(code, pattern)) {
                        considerRare(idx, inputLen)
                    }
                    idx++
                }
            }
        }

        val out = ArrayList<StrokeCandidate>(minOf(needed, exactMap.size + (compMap?.size ?: 0)))
        if (exactMap.isNotEmpty()) {
            val exactSorted = exactMap.values.sortedWith(
                compareByDescending<StrokeCandidate> { it.score }.thenByDescending { it.freq },
            )
            for (c in exactSorted) {
                out.add(c)
                if (out.size >= needed) return out
            }
        }
        if (compMap != null && compMap.isNotEmpty()) {
            val compSorted = compMap.values.asSequence()
                .filter { lookupCharId(it.text) !in exactMap }
                .sortedWith(
                    compareByDescending<StrokeCandidate> { it.score }
                        .thenBy { it.strokeCount }
                        .thenByDescending { it.freq },
                )
            for (c in compSorted) {
                out.add(c)
                if (out.size >= needed) break
            }
        }
        return out
    }

    private fun walkTrie(code: String): Int = walkTrieFrom(0, code)

    private fun walkTrieFrom(startNode: Int, code: String): Int {
        var node = startNode
        for (i in 0 until code.length) {
            val d = strokeIndex(code[i])
            if (d < 0) return -1
            val child = trieChildren[node * ALPHABET_SIZE + d]
            if (child < 0) return -1
            node = child
        }
        return node
    }

    /**
     * 查找精确无通配符前缀 [prefix] 在 `modCodes` 中的连续区间，打包返回 `(start shl 32) or end`；
     * 无匹配返回 -1L。长度 `<= MAX_TRIE_DEPTH` 时 O(L) 查 Trie，超出时在深度 `MAX_TRIE_DEPTH` 桶内二分。
     */
    private fun findModernRange(prefix: String): Long {
        val len = prefix.length
        if (len == 0) return -1L
        if (len <= MAX_TRIE_DEPTH) {
            val node = walkTrie(prefix)
            if (node < 0) return -1L
            val s = trieSubStart[node]
            val e = trieSubEnd[node]
            return if (s < e) (s.toLong() shl 32) or (e.toLong() and 0xFFFF_FFFFL) else -1L
        }
        var node = 0
        for (i in 0 until MAX_TRIE_DEPTH) {
            val d = strokeIndex(prefix[i])
            if (d < 0) return -1L
            val child = trieChildren[node * ALPHABET_SIZE + d]
            if (child < 0) return -1L
            node = child
        }
        val bucketStart = trieSubStart[node]
        val bucketEnd = trieSubEnd[node]
        var lo = bucketStart
        var hi = bucketEnd
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (compareStrokeCode(modCodes[mid], prefix) < 0) lo = mid + 1 else hi = mid
        }
        if (lo >= bucketEnd || !modCodes[lo].startsWith(prefix)) return -1L
        var end = lo + 1
        while (end < bucketEnd && modCodes[end].startsWith(prefix)) end++
        return (lo.toLong() shl 32) or (end.toLong() and 0xFFFF_FFFFL)
    }

    private fun maxBaseScoreInRange(start: Int, end: Int): Float {
        var best = Float.NEGATIVE_INFINITY
        val cfg = DEFAULT_CONFIG
        val tier0Bonus = cfg.tier0Bonus
        val exactMaxBonus = cfg.exactBonusLen4PlusTier0
        for (i in start until end) {
            val ub = modLogFreq[i] + (if (modTier[i].toInt() == 0) tier0Bonus else 0f) + exactMaxBonus
            if (ub > best) best = ub
        }
        return best
    }

    private fun lowerBoundRare(prefix: String): Int {
        var lo = 0
        var hi = rareCodes.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (compareStrokeCode(rareCodes[mid], prefix) < 0) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private class BestMatch(
        val entryIdx: Int,
        var score: Float,
        val isExact: Boolean,
        val hasPersonalOverride: Boolean = false,
    )

    private class IntArrayList(initialCapacity: Int) {
        private var data = IntArray(initialCapacity.coerceAtLeast(8))
        var size = 0
            private set

        fun add(value: Int) {
            if (size == data.size) data = data.copyOf(data.size * 2)
            data[size++] = value
        }

        fun toArray(): IntArray = data.copyOf(size)
    }

    companion object {
        const val DEFAULT_LIMIT = 32
        const val RESOURCE_PATH = "/stroke_dict.tsv.gz"
        const val WILDCARD = '*'
        private const val ALPHABET_SIZE = 5
        /**
         * 5 叉 Trie 最大索引深度：前 6 画覆盖 95%+ 查询且节点数可控（~1.1 万节点 / <400KB），
         * 7 画及以上直接落入对应 6 画桶内二分检索（桶均仅数条，耗时 < 1 微秒），
         * 同时让冷启动建树提速 3~5 倍、堆内存大幅缩减至 ~1.8MB。
         */
        private const val MAX_TRIE_DEPTH = 6

        /** 浅层大子树缓存阈值与容量。 */
        private const val SHALLOW_SCAN_THRESHOLD = 192
        private const val SHALLOW_CACHE_SIZE = 256
        private const val SHALLOW_CACHE_SAFE_WANT = 160

        /** 4+ 通配符分支定界上限。 */
        private const val MAX_WILDCARD_TERMINAL_NODES = 256
        private const val MAX_WILDCARD_EXPANSIONS = 2048

        val DEFAULT_CONFIG = ScoringConfig()
        private val EMPTY_RESULT = StrokeQueryResult(emptyList(), hasMore = false, totalModernCount = 0)

        /** 内置常见次级续接部件（右旁/下底高频部件，供无更长首部首时推荐）。 */
        val DEFAULT_CONTINUATION_COMPONENTS: List<ContinuationComponent> = listOf(
            ContinuationComponent("口", listOf("szh")),
            ContinuationComponent("日", listOf("szhh")),
            ContinuationComponent("月", listOf("pzhh", "szhh")),
            ContinuationComponent("木", listOf("hspn")),
            ContinuationComponent("土", listOf("hsh")),
            ContinuationComponent("工", listOf("hsh")),
            ContinuationComponent("可", listOf("hszhs", "hszhz")),
            ContinuationComponent("寸", listOf("hsn", "hzn")),
            ContinuationComponent("去", listOf("hshzn")),
            ContinuationComponent("青", listOf("hhshszhh", "hhshpzhh")),
            ContinuationComponent("每", listOf("phzznhn", "phzznnh")),
            ContinuationComponent("舌", listOf("phsszh")),
            ContinuationComponent("主", listOf("nhhsh")),
            ContinuationComponent("古", listOf("hsszh")),
            ContinuationComponent("也", listOf("zsz")),
            ContinuationComponent("子", listOf("zsh", "zzh")),
            ContinuationComponent("力", listOf("zp", "pz")),
            ContinuationComponent("又", listOf("zn")),
            ContinuationComponent("攵", listOf("phppn", "phpn")),
            ContinuationComponent("斤", listOf("pphs")),
            ContinuationComponent("戈", listOf("hzpn", "hznp")),
            ContinuationComponent("贝", listOf("szpn", "szpz")),
            ContinuationComponent("见", listOf("szpz")),
            ContinuationComponent("页", listOf("hpszpz", "hpszpn")),
            ContinuationComponent("欠", listOf("pzpn")),
            ContinuationComponent("包", listOf("pzzhz")),
            ContinuationComponent("方", listOf("nhzp", "nhpz")),
            ContinuationComponent("分", listOf("pnzp")),
            ContinuationComponent("合", listOf("pnhszh")),
            ContinuationComponent("同", listOf("szhhszh")),
            ContinuationComponent("白", listOf("pszhh")),
            ContinuationComponent("田", listOf("szhsh")),
            ContinuationComponent("目", listOf("szhhh")),
            ContinuationComponent("心", listOf("nznn")),
            ContinuationComponent("火", listOf("nppn", "npnp")),
            ContinuationComponent("水", listOf("szpn")),
            ContinuationComponent("马", listOf("zzh")),
            ContinuationComponent("鸟", listOf("pznzh")),
            ContinuationComponent("良", listOf("nzhhzpn")),
            ContinuationComponent("长", listOf("phzn")),
            ContinuationComponent("东", listOf("hzspn", "hzzpn")),
            ContinuationComponent("皮", listOf("pzszn", "zpszn")),
            ContinuationComponent("巴", listOf("zshz")),
            ContinuationComponent("交", listOf("nhpnpn")),
            ContinuationComponent("丁", listOf("hs", "hz")),
            ContinuationComponent("干", listOf("hhs")),
            ContinuationComponent("中", listOf("szhs")),
            ContinuationComponent("正", listOf("hshsh")),
            ContinuationComponent("止", listOf("shsh")),
            ContinuationComponent("且", listOf("szhhh")),
            ContinuationComponent("少", listOf("spnp", "zpnp")),
            ContinuationComponent("共", listOf("hsshp", "hsshpn")),
            ContinuationComponent("胡", listOf("hsszhpzhh")),
            ContinuationComponent("曼", listOf("szhhszsshhzn")),
        )

        private val loadLock = Any()

        @Volatile
        private var sharedInstance: StrokeEngine? = null

        /** 全局单例：首次访问时从 `/stroke_dict.tsv.gz` 加载。 */
        val shared: StrokeEngine
            get() {
                sharedInstance?.let { return it }
                return synchronized(loadLock) {
                    sharedInstance ?: fromResource(RESOURCE_PATH).also { sharedInstance = it }
                }
            }

        /** 是否已加载进内存（供主线程零阻塞检测）。 */
        fun isLoaded(): Boolean = sharedInstance != null

        /** 已加载时返回单例，未加载返回 null（绝不在主线程阻塞解压）。 */
        fun sharedIfLoaded(): StrokeEngine? = sharedInstance

        /** 后台预热默认词库。 */
        fun warm() {
            shared
        }

        /** 从 classpath gzip 资源加载。 */
        fun fromResource(resourcePath: String = RESOURCE_PATH): StrokeEngine {
            val stream = StrokeEngine::class.java.getResourceAsStream(resourcePath)
                ?: return emptyEngine()
            return stream.use { fromGzipStream(it) }
        }

        /** 从 gzip 流加载。 */
        fun fromGzipStream(stream: InputStream): StrokeEngine =
            GZIPInputStream(stream, 1 shl 16).use { gzip ->
                BufferedReader(InputStreamReader(gzip, Charsets.UTF_8), 1 shl 16).use { reader ->
                    fromReader(reader)
                }
            }

        /**
         * 从 5 列 TSV 文本流构建引擎：`char\tcode\tfreq\ttier\tflags`。
         *
         * 零 `RawRow` 临时对象分配；输入若已按五笔画序预排序则直走零排序快路径，稳态加载 < 15ms、堆内存 < 2MB。
         */
        fun fromLines(lines: Sequence<String>): StrokeEngine {
            val builder = EngineBuilder()
            for (line in lines) builder.consumeLine(line)
            return builder.build()
        }

        private fun fromReader(reader: BufferedReader): StrokeEngine {
            val builder = EngineBuilder()
            while (true) {
                val line = reader.readLine() ?: break
                builder.consumeLine(line)
            }
            return builder.build()
        }

        /** 零临时行对象流式构造器：直接写入紧凑原始数组，预排序输入命中零排序快路径（预留全 BMP ~4.4 万行容量零二次扩容）。 */
        private class EngineBuilder {
            private val charPoolList = ArrayList<String>(32768)
            private val bmpCharToId = IntArray(65536).apply { java.util.Arrays.fill(this, -1) }
            private val suppCharToId = HashMap<String, Int>(512)
            private val charBestCode = ArrayList<String>(32768)
            private val charBestIsCanonical = BooleanArrayBuilder(32768)

            // Modern 并行原始缓冲
            private var modCap = 18432
            private var modSize = 0
            private var modCodes = arrayOfNulls<String>(modCap)
            private var modSortKeys = LongArray(modCap)
            private var modCharId = IntArray(modCap)
            private var modCodeLen = ByteArray(modCap)
            private var modFreq = IntArray(modCap)
            private var modLogFreq = FloatArray(modCap)
            private var modTier = ByteArray(modCap)
            private var modVariant = BooleanArray(modCap)
            private var modSorted = true

            // Rare 并行原始缓冲（容纳全 BMP 剩余字 + Ext-A/B~G，避免扩容复制）
            private var rareCap = 30720
            private var rareSize = 0
            private var rareCodes = arrayOfNulls<String>(rareCap)
            private var rareSortKeys = LongArray(rareCap)
            private var rareCharId = IntArray(rareCap)
            private var rareFreq = IntArray(rareCap)
            private var rareLogFreq = FloatArray(rareCap)
            private var rareVariant = BooleanArray(rareCap)
            private var rareSorted = true

            private fun ensureModCap(needed: Int) {
                if (needed <= modCap) return
                val next = maxOf(needed, modCap + (modCap ushr 1) + 512)
                modCodes = modCodes.copyOf(next)
                modSortKeys = modSortKeys.copyOf(next)
                modCharId = modCharId.copyOf(next)
                modCodeLen = modCodeLen.copyOf(next)
                modFreq = modFreq.copyOf(next)
                modLogFreq = modLogFreq.copyOf(next)
                modTier = modTier.copyOf(next)
                modVariant = modVariant.copyOf(next)
                modCap = next
            }

            private fun ensureRareCap(needed: Int) {
                if (needed <= rareCap) return
                val next = maxOf(needed, rareCap + (rareCap ushr 1) + 512)
                rareCodes = rareCodes.copyOf(next)
                rareSortKeys = rareSortKeys.copyOf(next)
                rareCharId = rareCharId.copyOf(next)
                rareFreq = rareFreq.copyOf(next)
                rareLogFreq = rareLogFreq.copyOf(next)
                rareVariant = rareVariant.copyOf(next)
                rareCap = next
            }

            private fun compareEntry(
                keyA: Long, codeA: String, varA: Boolean, freqA: Int,
                keyB: Long, codeB: String, varB: Boolean, freqB: Int,
            ): Int {
                if (keyA != keyB) return if (keyA < keyB) -1 else 1
                if (codeA.length > 21 || codeB.length > 21) {
                    val cmp = compareStrokeCode(codeA, codeB)
                    if (cmp != 0) return cmp
                }
                if (varA != varB) return if (!varA) -1 else 1
                return freqB.compareTo(freqA)
            }

            fun consumeLine(rawLine: String) {
                val lineLen = rawLine.length
                if (lineLen == 0 || rawLine[0] == '#') return
                val t1 = rawLine.indexOf('\t')
                if (t1 <= 0) return
                val t2 = rawLine.indexOf('\t', t1 + 1)
                if (t2 <= t1 + 1) return
                val t3 = rawLine.indexOf('\t', t2 + 1)
                if (t3 <= t2 + 1) return
                val t4 = rawLine.indexOf('\t', t3 + 1)
                if (t4 <= t3 + 1) return

                val sortKey = packStrokeSortKey(rawLine, t1 + 1, t2)
                if (sortKey < 0L) return
                val freq = parsePositiveInt(rawLine, t2 + 1, t3)
                if (freq <= 0) return
                val tier = parseSmallInt(rawLine, t3 + 1, t4).coerceIn(0, 2)
                val flags = parseSmallInt(rawLine, t4 + 1, lineLen)
                val variant = (flags and 1) != 0
                val code = rawLine.substring(t1 + 1, t2)

                val cid: Int = if (t1 == 1) {
                    val c0 = rawLine[0].code
                    val existing = bmpCharToId[c0]
                    if (existing >= 0) {
                        existing
                    } else {
                        val id = charPoolList.size
                        charPoolList.add(rawLine.substring(0, 1))
                        bmpCharToId[c0] = id
                        charBestCode.add(code)
                        charBestIsCanonical.add(!variant)
                        id
                    }
                } else {
                    val ch = rawLine.substring(0, t1)
                    suppCharToId[ch] ?: run {
                        val id = charPoolList.size
                        charPoolList.add(ch)
                        suppCharToId[ch] = id
                        charBestCode.add(code)
                        charBestIsCanonical.add(!variant)
                        id
                    }
                }

                val curCanonical = charBestIsCanonical[cid]
                val curCode = charBestCode[cid]
                if ((!variant && !curCanonical) ||
                    (!variant == curCanonical && code.length < curCode.length)
                ) {
                    charBestCode[cid] = code
                    charBestIsCanonical[cid] = !variant
                }

                val logFreq = ln(freq.toDouble() + 1.0).toFloat()
                if (tier <= 1) {
                    val idx = modSize
                    ensureModCap(idx + 1)
                    if (modSorted && idx > 0) {
                        val prev = idx - 1
                        if (compareEntry(
                                modSortKeys[prev], modCodes[prev]!!, modVariant[prev], modFreq[prev],
                                sortKey, code, variant, freq,
                            ) > 0
                        ) {
                            modSorted = false
                        }
                    }
                    modCodes[idx] = code
                    modSortKeys[idx] = sortKey
                    modCharId[idx] = cid
                    modCodeLen[idx] = code.length.coerceAtMost(255).toByte()
                    modFreq[idx] = freq
                    modLogFreq[idx] = logFreq
                    modTier[idx] = tier.toByte()
                    modVariant[idx] = variant
                    modSize = idx + 1
                } else {
                    val idx = rareSize
                    ensureRareCap(idx + 1)
                    if (rareSorted && idx > 0) {
                        val prev = idx - 1
                        if (compareEntry(
                                rareSortKeys[prev], rareCodes[prev]!!, rareVariant[prev], rareFreq[prev],
                                sortKey, code, variant, freq,
                            ) > 0
                        ) {
                            rareSorted = false
                        }
                    }
                    rareCodes[idx] = code
                    rareSortKeys[idx] = sortKey
                    rareCharId[idx] = cid
                    rareFreq[idx] = freq
                    rareLogFreq[idx] = logFreq
                    rareVariant[idx] = variant
                    rareSize = idx + 1
                }
            }

            /** 原始 IntArray 归并排序下标，零装箱且稳定，仅在输入未预排序时触发。 */
            private fun sortOrder(
                n: Int,
                keys: LongArray,
                codes: Array<String?>,
                variants: BooleanArray,
                freqs: IntArray,
            ): IntArray {
                val order = IntArray(n) { it }
                val tmp = IntArray(n)
                var width = 1
                while (width < n) {
                    var left = 0
                    while (left < n) {
                        val mid = minOf(left + width, n)
                        val right = minOf(left + width * 2, n)
                        var i = left
                        var j = mid
                        var k = left
                        while (i < mid && j < right) {
                            val a = order[i]
                            val b = order[j]
                            if (compareEntry(
                                    keys[a], codes[a]!!, variants[a], freqs[a],
                                    keys[b], codes[b]!!, variants[b], freqs[b],
                                ) <= 0
                            ) {
                                tmp[k++] = a
                                i++
                            } else {
                                tmp[k++] = b
                                j++
                            }
                        }
                        while (i < mid) tmp[k++] = order[i++]
                        while (j < right) tmp[k++] = order[j++]
                        System.arraycopy(tmp, left, order, left, right - left)
                        left += width * 2
                    }
                    width = width shl 1
                }
                return order
            }

            fun build(): StrokeEngine {
                if (charPoolList.isEmpty()) return emptyEngine()

                val m = modSize
                val finalModCodes: Array<String>
                val finalModCharId: IntArray
                val finalModCodeLen: ByteArray
                val finalModFreq: IntArray
                val finalModLogFreq: FloatArray
                val finalModTier: ByteArray
                val finalModVariant: BooleanArray
                if (modSorted) {
                    @Suppress("UNCHECKED_CAST")
                    finalModCodes = modCodes.copyOf(m) as Array<String>
                    finalModCharId = if (m == modCap) modCharId else modCharId.copyOf(m)
                    finalModCodeLen = if (m == modCap) modCodeLen else modCodeLen.copyOf(m)
                    finalModFreq = if (m == modCap) modFreq else modFreq.copyOf(m)
                    finalModLogFreq = if (m == modCap) modLogFreq else modLogFreq.copyOf(m)
                    finalModTier = if (m == modCap) modTier else modTier.copyOf(m)
                    finalModVariant = if (m == modCap) modVariant else modVariant.copyOf(m)
                } else {
                    val order = sortOrder(m, modSortKeys, modCodes, modVariant, modFreq)
                    finalModCodes = Array(m) { modCodes[order[it]]!! }
                    finalModCharId = IntArray(m) { modCharId[order[it]] }
                    finalModCodeLen = ByteArray(m) { modCodeLen[order[it]] }
                    finalModFreq = IntArray(m) { modFreq[order[it]] }
                    finalModLogFreq = FloatArray(m) { modLogFreq[order[it]] }
                    finalModTier = ByteArray(m) { modTier[order[it]] }
                    finalModVariant = BooleanArray(m) { modVariant[order[it]] }
                }

                // 构建紧凑 5 叉 Trie（上限深度 MAX_TRIE_DEPTH=6，~1.1 万节点，零扩容且常驻内存 < 400KB）
                var cap = minOf(20480, maxOf(1024, m + (m ushr 2)))
                var children = IntArray(cap * ALPHABET_SIZE)
                java.util.Arrays.fill(children, -1)
                var subStart = IntArray(cap)
                java.util.Arrays.fill(subStart, -1)
                var subEnd = IntArray(cap)
                var maxBaseScore = FloatArray(cap)
                java.util.Arrays.fill(maxBaseScore, Float.NEGATIVE_INFINITY)
                var nodeCount = 1
                subStart[0] = 0
                subEnd[0] = m

                fun ensureNodeCapacity(needed: Int) {
                    if (needed <= cap) return
                    val nextCap = maxOf(needed, cap + (cap ushr 1) + 512)
                    val oldChildrenSize = children.size
                    children = children.copyOf(nextCap * ALPHABET_SIZE)
                    java.util.Arrays.fill(children, oldChildrenSize, children.size, -1)
                    val oldCap = cap
                    subStart = subStart.copyOf(nextCap)
                    java.util.Arrays.fill(subStart, oldCap, nextCap, -1)
                    subEnd = subEnd.copyOf(nextCap)
                    maxBaseScore = maxBaseScore.copyOf(nextCap)
                    java.util.Arrays.fill(maxBaseScore, oldCap, nextCap, Float.NEGATIVE_INFINITY)
                    cap = nextCap
                }

                val cfg = DEFAULT_CONFIG
                val tier0Bonus = cfg.tier0Bonus
                val exactMaxBonus = cfg.exactBonusLen4PlusTier0
                for (i in 0 until m) {
                    val code = finalModCodes[i]
                    val upperBound = finalModLogFreq[i] +
                        (if (finalModTier[i].toInt() == 0) tier0Bonus else 0f) +
                        exactMaxBonus
                    if (upperBound > maxBaseScore[0]) maxBaseScore[0] = upperBound

                    var node = 0
                    val trieLen = minOf(code.length, MAX_TRIE_DEPTH)
                    for (pos in 0 until trieLen) {
                        val d = STROKE_IDX_ASCII[code[pos].code]
                        val slot = node * ALPHABET_SIZE + d
                        var child = children[slot]
                        if (child < 0) {
                            ensureNodeCapacity(nodeCount + 1)
                            child = nodeCount++
                            children[slot] = child
                            subStart[child] = i
                        }
                        subEnd[child] = i + 1
                        if (upperBound > maxBaseScore[child]) maxBaseScore[child] = upperBound
                        node = child
                    }
                }

                // 构建 charId -> modern entries 反向 CSR 索引
                val charCount = charPoolList.size
                val counts = IntArray(charCount)
                for (i in 0 until m) counts[finalModCharId[i]]++
                val charModOffsets = IntArray(charCount + 1)
                for (c in 0 until charCount) charModOffsets[c + 1] = charModOffsets[c] + counts[c]
                val charModEntries = IntArray(m)
                val cursor = charModOffsets.copyOf(charCount)
                for (i in 0 until m) {
                    val c = finalModCharId[i]
                    charModEntries[cursor[c]++] = i
                }

                // Tier-2 兜底层（预排序时零拷贝直出）
                val r = rareSize
                val finalRareCodes: Array<String>
                val finalRareCharId: IntArray
                val finalRareFreq: IntArray
                val finalRareLogFreq: FloatArray
                val finalRareVariant: BooleanArray
                if (rareSorted) {
                    @Suppress("UNCHECKED_CAST")
                    finalRareCodes = rareCodes.copyOf(r) as Array<String>
                    finalRareCharId = if (r == rareCap) rareCharId else rareCharId.copyOf(r)
                    finalRareFreq = if (r == rareCap) rareFreq else rareFreq.copyOf(r)
                    finalRareLogFreq = if (r == rareCap) rareLogFreq else rareLogFreq.copyOf(r)
                    finalRareVariant = if (r == rareCap) rareVariant else rareVariant.copyOf(r)
                } else {
                    val order = sortOrder(r, rareSortKeys, rareCodes, rareVariant, rareFreq)
                    finalRareCodes = Array(r) { rareCodes[order[it]]!! }
                    finalRareCharId = IntArray(r) { rareCharId[order[it]] }
                    finalRareFreq = IntArray(r) { rareFreq[order[it]] }
                    finalRareLogFreq = FloatArray(r) { rareLogFreq[order[it]] }
                    finalRareVariant = BooleanArray(r) { rareVariant[order[it]] }
                }

                val charPool = charPoolList.toTypedArray()
                val canonicalCodeArr = charBestCode.toTypedArray()
                val canonicalLenArr = ByteArray(charCount) { canonicalCodeArr[it].length.coerceAtMost(255).toByte() }

                return StrokeEngine(
                    charPool = charPool,
                    bmpCharToId = bmpCharToId,
                    suppCharToId = suppCharToId,
                    charCanonicalCode = canonicalCodeArr,
                    charCanonicalLen = canonicalLenArr,
                    modCodes = finalModCodes,
                    modCharId = finalModCharId,
                    modCodeLen = finalModCodeLen,
                    modFreq = finalModFreq,
                    modLogFreq = finalModLogFreq,
                    modTier = finalModTier,
                    modVariant = finalModVariant,
                    trieChildren = if (nodeCount == cap) children else children.copyOf(nodeCount * ALPHABET_SIZE),
                    trieSubStart = if (nodeCount == cap) subStart else subStart.copyOf(nodeCount),
                    trieSubEnd = if (nodeCount == cap) subEnd else subEnd.copyOf(nodeCount),
                    trieMaxBaseScore = if (nodeCount == cap) maxBaseScore else maxBaseScore.copyOf(nodeCount),
                    charModOffsets = charModOffsets,
                    charModEntries = charModEntries,
                    rareCodes = finalRareCodes,
                    rareCharId = finalRareCharId,
                    rareFreq = finalRareFreq,
                    rareLogFreq = finalRareLogFreq,
                    rareVariant = finalRareVariant,
                )
            }
        }

        private fun emptyEngine(): StrokeEngine = StrokeEngine(
            charPool = emptyArray(),
            bmpCharToId = IntArray(0),
            suppCharToId = HashMap(),
            charCanonicalCode = emptyArray(),
            charCanonicalLen = ByteArray(0),
            modCodes = emptyArray(),
            modCharId = IntArray(0),
            modCodeLen = ByteArray(0),
            modFreq = IntArray(0),
            modLogFreq = FloatArray(0),
            modTier = ByteArray(0),
            modVariant = BooleanArray(0),
            trieChildren = IntArray(ALPHABET_SIZE) { -1 },
            trieSubStart = IntArray(1),
            trieSubEnd = IntArray(1),
            trieMaxBaseScore = FloatArray(1) { Float.NEGATIVE_INFINITY },
            charModOffsets = IntArray(1),
            charModEntries = IntArray(0),
            rareCodes = emptyArray(),
            rareCharId = IntArray(0),
            rareFreq = IntArray(0),
            rareLogFreq = FloatArray(0),
            rareVariant = BooleanArray(0),
        )

        internal fun scoreModernEntry(
            logFreq: Float,
            freq: Int,
            tier: Int,
            isVariant: Boolean,
            isExact: Boolean,
            inputLen: Int,
            remaining: Int,
            contextBoost: Float,
            personalBoost: Float,
            extraPenalty: Float,
            config: ScoringConfig,
        ): Float {
            var score = logFreq
            if (tier == 0) score += config.tier0Bonus
            if (isExact) {
                val rawExact = when {
                    inputLen <= 1 -> if (freq >= config.len1HighFreqThreshold) config.exactBonusLen1High else config.exactBonusLen1Low
                    inputLen == 2 -> if (tier == 0) config.exactBonusLen2Tier0 else config.exactBonusLen2Tier1
                    inputLen == 3 -> if (tier == 0) {
                        val lift = ((logFreq - 9.5f) * config.exactBonusLen3Tier0HighFreqSlope)
                            .coerceIn(0f, config.exactBonusLen3Tier0HighFreqCap)
                        config.exactBonusLen3Tier0 + lift
                    } else {
                        config.exactBonusLen3Tier1
                    }
                    inputLen == 4 -> if (tier == 0) {
                        val lift = ((logFreq - 8.0f) * 0.42f).coerceAtLeast(0f)
                        minOf(config.exactBonusLen4Tier0Max, config.exactBonusLen4Tier0Base + lift)
                    } else {
                        config.exactBonusLen4PlusTier1
                    }
                    inputLen == 5 -> if (tier == 0) {
                        val lift = ((logFreq - 8.0f) * 0.42f).coerceAtLeast(0f)
                        minOf(config.exactBonusLen5Tier0Max, config.exactBonusLen5Tier0Base + lift)
                    } else {
                        config.exactBonusLen4PlusTier1
                    }
                    else -> if (tier == 0) {
                        val lift = ((logFreq - 7.5f) * 0.35f).coerceAtLeast(0f)
                        minOf(config.exactBonusLen4PlusTier0, config.exactBonusLen6PlusTier0Base + lift)
                    } else {
                        config.exactBonusLen4PlusTier1
                    }
                }
                score += if (isVariant) rawExact * config.exactVariantDiscount else rawExact
            } else {
                score -= config.remPenalty * minOf(remaining, config.maxRemCounted)
            }
            if (isVariant) {
                score -= if (isExact) config.variantExactPenalty else config.variantPenalty
            }
            score -= extraPenalty
            if (contextBoost > 0f) {
                val effCtx = if (!isExact &&
                    config.longUnfinishedContextDampPerRem > 0f &&
                    remaining >= config.longUnfinishedContextDampMinRem
                ) {
                    val steps = minOf(
                        remaining - config.longUnfinishedContextDampMinRem + 1,
                        config.longUnfinishedContextDampMaxSteps,
                    )
                    contextBoost * (1.0f - config.longUnfinishedContextDampPerRem * steps)
                } else {
                    contextBoost
                }
                score += effCtx
            }
            score += personalBoost
            return score
        }

        private val STROKE_IDX_ASCII = IntArray(128) { -1 }.apply {
            this['h'.code] = 0
            this['s'.code] = 1
            this['p'.code] = 2
            this['n'.code] = 3
            this['z'.code] = 4
        }

        internal fun strokeIndex(ch: Char): Int {
            val c = ch.code
            return if (c < 128) STROKE_IDX_ASCII[c] else -1
        }

        /**
         * 将笔画串前 21 画打包进 63 位正长整型（每画 3 bit：1=h,2=s,3=p,4=n,5=z,0=结束），
         * 使绝大多数编码比较退化为单条 `Long` 比较；含非法字符时返回 -1L。
         */
        private fun packStrokeSortKey(s: String, start: Int, end: Int): Long {
            if (start >= end) return -1L
            var key = 0L
            var shift = 60
            for (i in start until end) {
                val c = s[i].code
                val d = if (c < 128) STROKE_IDX_ASCII[c] else -1
                if (d < 0) return -1L
                if (shift >= 0) {
                    key = key or ((d + 1).toLong() shl shift)
                    shift -= 3
                }
            }
            return key
        }

        private fun sanitizePattern(raw: String): String {
            if (raw.isEmpty()) return ""
            var clean = true
            for (i in 0 until raw.length) {
                val c = raw[i]
                if (strokeIndex(c) < 0 && c != WILDCARD) {
                    clean = false
                    break
                }
            }
            if (clean) return raw
            val sb = StringBuilder(raw.length)
            for (i in 0 until raw.length) {
                val c = raw[i].lowercaseChar()
                if (strokeIndex(c) >= 0 || c == WILDCARD) sb.append(c)
            }
            return sb.toString()
        }

        private fun sanitizeExactStrokes(raw: String): String {
            if (raw.isEmpty()) return ""
            var clean = true
            for (i in 0 until raw.length) {
                if (strokeIndex(raw[i]) < 0) {
                    clean = false
                    break
                }
            }
            if (clean) return raw
            val sb = StringBuilder(raw.length)
            for (i in 0 until raw.length) {
                val c = raw[i].lowercaseChar()
                if (strokeIndex(c) >= 0) sb.append(c)
            }
            return sb.toString()
        }

        /** 按五笔画自定义序 `h(0) < s(1) < p(2) < n(3) < z(4)` 比较编码。 */
        internal fun compareStrokeCode(a: String, b: String): Int {
            val minLen = minOf(a.length, b.length)
            for (i in 0 until minLen) {
                val da = strokeIndex(a[i])
                val db = strokeIndex(b[i])
                if (da != db) return da - db
            }
            return a.length - b.length
        }

        internal fun matchesPatternPrefix(code: String, pattern: String): Boolean {
            if (code.length < pattern.length) return false
            for (i in 0 until pattern.length) {
                val p = pattern[i]
                if (p != WILDCARD && code[i] != p) return false
            }
            return true
        }

        private fun parsePositiveInt(s: String, start: Int, end: Int): Int {
            var value = 0L
            var digits = 0
            for (i in start until end) {
                val c = s[i]
                if (c in '0'..'9') {
                    value = (value * 10L + (c - '0')).coerceAtMost(Int.MAX_VALUE.toLong())
                    digits++
                }
            }
            return if (digits > 0) value.toInt() else 0
        }

        private fun parseSmallInt(s: String, start: Int, end: Int): Int {
            var value = 0
            for (i in start until end) {
                val c = s[i]
                if (c in '0'..'9') value = value * 10 + (c - '0')
            }
            return value
        }

        private class BooleanArrayBuilder(initialCap: Int) {
            private var data = BooleanArray(initialCap)
            var size = 0
                private set

            fun add(v: Boolean) {
                if (size == data.size) data = data.copyOf(data.size * 2)
                data[size++] = v
            }

            operator fun get(i: Int): Boolean = data[i]
            operator fun set(i: Int, v: Boolean) { data[i] = v }
        }
    }
}
