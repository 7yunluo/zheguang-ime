// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.AnalyzedGlideTrail
import dev.yunluo.zheguang.core.GlideAnchor
import dev.yunluo.zheguang.core.GlideTrail
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 英文滑行输入解码器。
 *
 * 结合首尾键剪枝、骨架拐点单调对齐、重采样折线误差（Location + Shape）
 * 以及 Unigram 词频与上文 Bigram 语言模型，输出候选单词列表。
 */
object EnglishGlideDecoder {

    /** 默认最多返回的英文滑行候选词数。 */
    const val DEFAULT_LIMIT = 12

    /** 每个首尾字母桶最多参评的高频候选数（保证极低延迟）。 */
    private const val MAX_PER_BUCKET = 220

    private class IndexedWord(
        val word: String,
        val display: String,
        val skeleton: String,
        val frequency: Int,
    )

    private class DictionaryIndex(
        val buckets: Array<List<IndexedWord>>,
    )

    private val indexCache = IdentityHashMap<EnglishDictionary, DictionaryIndex>()

    private fun indexFor(dictionary: EnglishDictionary): DictionaryIndex {
        synchronized(indexCache) {
            indexCache[dictionary]?.let { return it }
            val rawBuckets = Array(26 * 26) { ArrayList<IndexedWord>() }
            val seen = HashSet<String>(dictionary.size + EnglishDictionary.CONTRACTIONS.size)
            for (word in dictionary.vocabulary) {
                if (word.length < 2 || !seen.add(word)) continue
                val first = word.first() - 'a'
                val last = word.last() - 'a'
                if (first !in 0..25 || last !in 0..25) continue
                val freq = dictionary.frequencyOf(word)
                if (freq <= 0) continue
                rawBuckets[first * 26 + last].add(
                    IndexedWord(
                        word = word,
                        display = word,
                        skeleton = collapseRepeats(word),
                        frequency = freq,
                    ),
                )
            }
            // 把常见无撇号缩写（如 dont→don't、cant→can't、youre→you're）也纳入滑行索引
            val contractionFreq = (dictionary.topFrequency / 8).coerceAtLeast(100)
            for ((key, contraction) in EnglishDictionary.CONTRACTIONS) {
                if (key.length < 2 || !key.all { it in 'a'..'z' }) continue
                val first = key.first() - 'a'
                val last = key.last() - 'a'
                if (first !in 0..25 || last !in 0..25) continue
                rawBuckets[first * 26 + last].add(
                    IndexedWord(
                        word = key,
                        display = contraction,
                        skeleton = collapseRepeats(key),
                        frequency = contractionFreq,
                    ),
                )
            }
            val sortedBuckets = Array<List<IndexedWord>>(26 * 26) { idx ->
                rawBuckets[idx].sortedByDescending { it.frequency }
            }
            val built = DictionaryIndex(sortedBuckets)
            indexCache[dictionary] = built
            return built
        }
    }

    /**
     * 解码一条英文滑行轨迹，返回按综合置信度从高到低排列的单词列表。
     *
     * 静态词表词默认小写；命中 [learnedWords] 时保留学过的大小写并给词频加成，
     * 静态词表外的新词也会参与同一套几何打分。
     *
     * @param trail 已预处理的滑行轨迹
     * @param dictionary 英文词表
     * @param bigram 随包二元语法表（可选）
     * @param previousWord 上文刚上屏的前一个英文单词（可选）
     * @param learnedNext 本机自学习的后继词对及频次
     * @param learnedWords 本机自学习的英文单词及频次（保留大小写）
     * @param limit 返回候选数量上限
     */
    fun decode(
        trail: AnalyzedGlideTrail,
        dictionary: EnglishDictionary = EnglishDictionary.shared,
        bigram: EnglishBigram? = null,
        previousWord: String? = null,
        learnedNext: List<Pair<String, Int>> = emptyList(),
        learnedWords: List<Pair<String, Int>> = emptyList(),
        limit: Int = DEFAULT_LIMIT,
    ): List<String> {
        if (trail.anchors.isEmpty() || limit <= 0) return emptyList()
        val startHits = trail.anchors.first().hits.take(3)
        val endHits = trail.anchors.last().hits.take(3)
        if (startHits.isEmpty() || endHits.isEmpty()) return emptyList()

        val index = indexFor(dictionary)
        val prev = previousWord?.lowercase()?.takeIf { it.isNotEmpty() }
        val bigramMap: Map<String, Float> = if (prev != null && bigram != null) {
            bigram.nextWords(prev, limit = 32).toMap()
        } else {
            emptyMap()
        }
        val learnedMap: Map<String, Int> = if (learnedNext.isNotEmpty()) {
            learnedNext.toMap()
        } else {
            emptyMap()
        }
        val learnedCaseMap = HashMap<String, String>(learnedWords.size)
        val learnedCountMap = HashMap<String, Int>(learnedWords.size)
        for ((word, count) in learnedWords) {
            if (word.length < 2 || count <= 0) continue
            val lower = word.lowercase()
            if (!lower.all { it in 'a'..'z' }) continue
            if (lower !in learnedCaseMap) {
                learnedCaseMap[lower] = word
                learnedCountMap[lower] = count
            }
        }

        val interiorCorners = trail.anchors.drop(1).dropLast(1).count { it.corner }
        // 放宽短词骨架长度剪枝下限，避免短轨迹上 1–2 个抖动拐点把 2–3 字母常见词（the/you/and）误剪掉
        val minSkeletonLen = (interiorCorners - 1).coerceAtLeast(1)

        data class Scored(val word: String, val score: Float)
        val candidates = ArrayList<Scored>(128)
        val evaluated = HashSet<String>(256)

        fun scoreCandidate(
            lowerWord: String,
            outputWord: String,
            skeleton: String,
            unigram: Float,
            endpointPenalty: Float,
            learnedWordCount: Int,
        ): Boolean {
            if (skeleton.length < minSkeletonLen) return false
            val centers = idealCentersOf(skeleton, trail) ?: return false
            val idealLen = polylineLength(centers)
            // 理想折线长度与实测轨迹长度差距悬殊的直接剪枝
            if (idealLen > trail.pathLength * 1.95f + trail.keyWidth * 1.6f) return false
            if (idealLen < trail.pathLength * 0.35f - trail.keyWidth * 1.3f) return false

            val anchorErr = anchorAlignmentError(skeleton, trail)
            if (anchorErr > 1.85f) return true

            val polyErr = GlideTrail.polylineError(trail, centers)
            val lenDiff = abs(idealLen - trail.pathLength) /
                max(trail.pathLength, trail.keyWidth * 2f)

            val totalError = polyErr * 1.35f +
                anchorErr * 1.15f +
                endpointPenalty * 0.55f +
                lenDiff * 0.35f
            val spatialScore = exp(-totalError * 1.55f)

            val bgBonus = bigramMap[lowerWord]?.let { EnglishScore.bigramScore(it) * 0.22f } ?: 0f
            val learnedBonus = learnedMap[lowerWord]?.let { EnglishScore.learnedScore(it) * 0.18f } ?: 0f
            val learnedWordBonus = if (learnedWordCount > 0) {
                EnglishScore.learnedScore(learnedWordCount) * 0.16f
            } else {
                0f
            }
            // 常见双字母词（如 hello / look / good / need）与单字母骨架共享完全相同的轨迹，略微补偿词频影响
            val languageFactor = 0.42f + 0.58f * unigram + bgBonus + learnedBonus + learnedWordBonus
            val finalScore = spatialScore * languageFactor

            candidates.add(Scored(outputWord, finalScore))
            return true
        }

        for (sHit in startHits) {
            val sIdx = sHit.code - 'a'
            if (sIdx !in 0..25) continue
            for (eHit in endHits) {
                val eIdx = eHit.code - 'a'
                if (eIdx !in 0..25) continue
                val endpointPenalty = (sHit.distance * 0.85f + eHit.distance * 0.85f)
                val bucket = index.buckets[sIdx * 26 + eIdx]
                var checked = 0
                for (entry in bucket) {
                    if (checked >= MAX_PER_BUCKET) break
                    if (entry.skeleton.length < minSkeletonLen) continue
                    val outputWord = if (entry.display != entry.word) {
                        entry.display
                    } else {
                        learnedCaseMap[entry.word] ?: entry.word
                    }
                    if (!evaluated.add(outputWord)) continue

                    val lwCount = learnedCountMap[entry.word] ?: 0
                    val unigram = EnglishScore.unigramScore(entry.frequency, dictionary.topFrequency)
                    if (scoreCandidate(entry.word, outputWord, entry.skeleton, unigram, endpointPenalty, lwCount)) {
                        checked++
                    }
                }
            }
        }

        // 静态词表外或未进前 MAX_PER_BUCKET 的自学习英文词，单独走同一套几何打分
        if (learnedCaseMap.isNotEmpty()) {
            for ((lower, outputWord) in learnedCaseMap) {
                if (!evaluated.add(lower)) continue
                val first = lower.first()
                val last = lower.last()
                val sHit = startHits.firstOrNull { it.code == first } ?: continue
                val eHit = endHits.firstOrNull { it.code == last } ?: continue
                val endpointPenalty = (sHit.distance * 0.85f + eHit.distance * 0.85f)
                val count = learnedCountMap[lower] ?: 1
                val dictUnigram = EnglishScore.unigramScore(dictionary.frequencyOf(lower), dictionary.topFrequency)
                val effectiveUnigram = max(dictUnigram, 0.38f + 0.22f * EnglishScore.learnedScore(count))
                scoreCandidate(
                    lowerWord = lower,
                    outputWord = outputWord,
                    skeleton = collapseRepeats(lower),
                    unigram = effectiveUnigram,
                    endpointPenalty = endpointPenalty,
                    learnedWordCount = count,
                )
            }
        }

        return candidates
            .sortedByDescending { it.score }
            .take(limit)
            .map { it.word }
    }

    /** 折叠单词中相邻重复的字母（如 `hello` -> `helo`）。 */
    internal fun collapseRepeats(word: String): String {
        if (word.length <= 1) return word
        val sb = StringBuilder(word.length)
        sb.append(word[0])
        for (i in 1 until word.length) {
            if (word[i] != word[i - 1]) sb.append(word[i])
        }
        return sb.toString()
    }

    /** 生成骨架字母对应的键位中心序列。 */
    private fun idealCentersOf(
        skeleton: String,
        trail: AnalyzedGlideTrail,
    ): List<Pair<Float, Float>>? {
        val result = ArrayList<Pair<Float, Float>>(skeleton.length)
        var refX = trail.points.first().x
        var refY = trail.points.first().y
        for (ch in skeleton) {
            val key = trail.closestKey(ch, refX, refY) ?: return null
            result.add(key.centerX to key.centerY)
            refX = key.centerX
            refY = key.centerY
        }
        return result
    }

    private fun polylineLength(centers: List<Pair<Float, Float>>): Float {
        var sum = 0f
        for (i in 1 until centers.size) {
            sum += hypot(
                centers[i].first - centers[i - 1].first,
                centers[i].second - centers[i - 1].second,
            )
        }
        return sum
    }

    /**
     * 计算单词骨架与轨迹锚点的单调对齐误差（O(k * m) 单调动态规划 / DTW）：
     * 1. 用精确单调 DP 求所有骨架字母到轨迹锚点的全局最优单调匹配，彻底修复贪心匹配在重复字母词
     *    （如 `remember`、`tomorrow`、`banana`、`minimum`）上误跳到尾端锚点的问题；
     * 2. 轨迹上的强拐点若离单词匹配的字母都很远，则施加未解释拐点惩罚。
     */
    internal fun anchorAlignmentError(
        skeleton: String,
        trail: AnalyzedGlideTrail,
    ): Float {
        val anchors = trail.anchors
        val m = anchors.size
        val k = skeleton.length
        if (k == 0 || m == 0) return 10f
        val invW = 1f / trail.keyWidth.coerceAtLeast(1f)
        val invH = 1f / trail.keyHeight.coerceAtLeast(1f)

        fun distToChar(anchor: GlideAnchor, ch: Char): Float {
            anchor.hits.firstOrNull { it.code == ch }?.let { return it.distance }
            val key = trail.closestKey(ch, anchor.x, anchor.y) ?: return 3f
            return hypot((anchor.x - key.centerX) * invW, (anchor.y - key.centerY) * invH)
        }

        // 1. O(k * m) 单调 DTW：dp[j][i] 表示骨架前 j+1 个字母对齐到锚点 i 的最小加权距离
        var prevRow = FloatArray(m)
        var curRow = FloatArray(m)
        val startWeight = 1.2f
        val firstCh = skeleton[0]
        for (i in 0 until m) {
            // 首字母靠近起点锚点更可信，给过晚对齐施加温和位移罚分
            prevRow[i] = distToChar(anchors[i], firstCh) * startWeight + i * 0.14f
        }
        val prefixMin = FloatArray(m)
        for (j in 1 until k) {
            val ch = skeleton[j]
            val weight = if (j == k - 1) 1.2f else 0.75f
            var runningMin = Float.POSITIVE_INFINITY
            for (i in 0 until m) {
                val p = prevRow[i]
                if (p < runningMin) runningMin = p
                prefixMin[i] = runningMin
            }
            for (i in 0 until m) {
                val advanceBest = if (i > 0) prefixMin[i - 1] else Float.POSITIVE_INFINITY
                // 允许相邻不同字母共用同一锚点（快滑跳过中间锚点时），但施加轻微驻留罚分优先前进
                val stayBest = prevRow[i] + 0.18f
                val basePrev = min(advanceBest, stayBest)
                curRow[i] = basePrev + distToChar(anchors[i], ch) * weight
            }
            val tmp = prevRow
            prevRow = curRow
            curRow = tmp
        }
        // 末字母对齐到终点锚点（容忍末尾 1 个抖动锚点，轻微罚分）
        var bestEndCost = prevRow[m - 1]
        if (m >= 2) {
            bestEndCost = min(bestEndCost, prevRow[m - 2] + 0.25f)
        }
        val avgLetterCost = bestEndCost / k

        // 2. 检查轨迹上的强拐点是否都能被单词骨架中的某个字母解释
        var unexplainedCornerCost = 0f
        var cornerCount = 0
        for (i in 1 until m - 1) {
            val anchor = anchors[i]
            if (!anchor.corner) continue
            cornerCount++
            var bestCharDist = Float.MAX_VALUE
            for (j in 0 until k) {
                val d = distToChar(anchor, skeleton[j])
                if (d < bestCharDist) bestCharDist = d
            }
            if (bestCharDist > 0.65f) {
                unexplainedCornerCost += (bestCharDist - 0.55f) * anchor.weight
            }
        }
        val cornerPenalty = if (cornerCount > 0) unexplainedCornerCost / cornerCount else 0f
        return avgLetterCost + cornerPenalty * 0.9f
    }
}
