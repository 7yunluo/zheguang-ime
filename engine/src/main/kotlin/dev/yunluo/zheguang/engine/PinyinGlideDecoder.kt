// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.AnalyzedGlideTrail
import dev.yunluo.zheguang.core.GlideTrail
import dev.yunluo.zheguang.core.Syllables
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max

/**
 * 26 键全拼滑行输入解码器。
 *
 * 在 411 个合法普通话音节构成的音节 Trie 上按轨迹锚点做束搜索（Beam Search），
 * 融合空间距离、拐点约束、[SyllableBigram] 音节转移与词级词频权重，
 * 支持实时滑行过程中的未完音节前缀（如 `wo'shi'q`）及长句多词连续滑行（如 `jin'tian'tian'qi'ru'he`）。
 */
object PinyinGlideDecoder {

    /** 默认最多产出的全拼编码变体数。 */
    const val DEFAULT_LIMIT = 5

    private const val BEAM_WIDTH = 44

    /** 语料音节二元转移分数的参考上限（保证每次音节切分代价恒为正值，防止乱切碎音节）。 */
    private const val BIGRAM_REF_MAX = 12.0

    /** 单字母音节只认 a / e / o，避免路过 m / n 被切出伪音节。 */
    private val SINGLE_LETTER_SYLLABLES = setOf("a", "e", "o")

    private val VALID_SYLLABLES: List<String> = Syllables.ALL
        .distinct()
        .filter { it.length >= 2 || it in SINGLE_LETTER_SYLLABLES }

    private class TrieNode {
        val children = IntArray(26) { -1 }
        var syllable: String? = null
        var depth: Int = 0
    }

    private val nodes: List<TrieNode>

    init {
        val list = ArrayList<TrieNode>(1024)
        list.add(TrieNode())
        for (syllable in VALID_SYLLABLES) {
            if (syllable.any { it !in 'a'..'z' }) continue
            var cur = 0
            for (i in syllable.indices) {
                val idx = syllable[i] - 'a'
                var next = list[cur].children[idx]
                if (next < 0) {
                    next = list.size
                    val created = TrieNode()
                    created.depth = i + 1
                    list.add(created)
                    list[cur].children[idx] = next
                }
                cur = next
            }
            list[cur].syllable = syllable
        }
        nodes = list
    }

    private data class BeamState(
        val node: Int,
        val code: String,
        val syllables: List<String>,
        val lastSyllable: String?,
        val cost: Double,
    )

    /**
     * 解码 26 键全拼滑行轨迹。
     *
     * @param trail 已预处理的滑行轨迹
     * @param weightOf 查询无分隔拼音串在词库中的词频（来自 Rime 词典哈希表）
     * @param limit 最多返回的编码变体条数
     */
    fun decode(
        trail: AnalyzedGlideTrail,
        weightOf: (String) -> Int = { 0 },
        limit: Int = DEFAULT_LIMIT,
    ): List<InputVariant> {
        val anchors = trail.anchors
        if (anchors.isEmpty() || limit <= 0) return emptyList()

        var beam = listOf(
            BeamState(
                node = 0,
                code = "",
                syllables = emptyList(),
                lastSyllable = null,
                cost = 0.0,
            ),
        )

        for (i in anchors.indices) {
            val anchor = anchors[i]
            val isStart = i == 0
            val isEnd = i == anchors.lastIndex
            val nextStates = HashMap<Pair<Int, String>, BeamState>(BEAM_WIDTH * 4)

            fun push(state: BeamState) {
                val key = state.node to state.code
                val prev = nextStates[key]
                if (prev == null || state.cost < prev.cost) {
                    nextStates[key] = state
                }
            }

            for (state in beam) {
                // 1. 中间锚点允许跳过（直线路过键跳过几乎无代价，强拐点跳过代价高）
                if (!isStart && !isEnd) {
                    val skipPenalty = if (anchor.corner) {
                        1.75 * anchor.weight
                    } else {
                        0.02
                    }
                    push(state.copy(cost = state.cost + skipPenalty))
                }

                // 2. 消费当前锚点上的候选键
                for (hit in anchor.hits) {
                    val chIdx = hit.code - 'a'
                    if (chIdx !in 0..25) continue
                    val hitCost = hit.distance * (if (anchor.corner) 0.85 else 1.02) +
                        (if (anchor.corner) 0.0 else 0.16)

                    advanceAndBranch(
                        base = state,
                        ch = hit.code,
                        chIdx = chIdx,
                        stepCost = hitCost,
                        isEnd = isEnd,
                        weightOf = weightOf,
                        push = ::push,
                    )
                }
            }

            if (nextStates.isEmpty()) return emptyList()
            beam = nextStates.values
                .sortedBy { it.cost }
                .take(if (isEnd) BEAM_WIDTH * 2 else BEAM_WIDTH)
        }

        val candidates = beam.filter { it.code.isNotEmpty() && (it.node == 0 || it.syllables.isNotEmpty() || anchors.size <= 2) }
        if (candidates.isEmpty()) return emptyList()

        data class Ranked(val code: String, val totalCost: Double)
        val ranked = ArrayList<Ranked>(candidates.size)
        val seenCodes = HashSet<String>(candidates.size)

        for (state in candidates) {
            if (!seenCodes.add(state.code)) continue
            val skeleton = EnglishGlideDecoder.collapseRepeats(state.code)
            val centers = idealCenters(skeleton, trail) ?: continue
            val polyErr = GlideTrail.polylineError(trail, centers)
            val idealLen = polylineLength(centers)
            val lenDiff = abs(idealLen - trail.pathLength) / max(trail.pathLength, trail.keyWidth * 2f)

            val meanBigram = if (state.syllables.isNotEmpty()) {
                SyllableBigram.score(state.syllables) / (state.syllables.size + 1).toDouble()
            } else {
                0.0
            }
            val fullWeight = weightOf(state.code)
            val fullDictBonus = if (fullWeight > 0) {
                (ln(1.0 + fullWeight) * 0.22).coerceAtMost(2.6)
            } else {
                0.0
            }
            // 末尾停在未完成音节前缀（如 wo'shi'q）时收一点未闭合代价，完整音节存在时优先完整音节
            val unfinishedPenalty = if (state.node == 0) 0.0 else 0.85
            // 多音节长滑行减少全局折线误差权重，避免跨词弧长微偏扭曲音节切分
            val polyWeight = if (state.syllables.size >= 3) 0.75 else 1.45

            val totalCost = state.cost * 0.82 +
                polyErr * polyWeight +
                lenDiff * 0.45 +
                unfinishedPenalty -
                meanBigram * 0.26 -
                fullDictBonus

            ranked.add(Ranked(state.code, totalCost))
        }

        if (ranked.isEmpty()) return emptyList()
        ranked.sortBy { it.totalCost }
        val bestCost = ranked.first().totalCost
        return ranked.take(limit).mapIndexed { idx, item ->
            val relPenalty = if (idx == 0) {
                0.0
            } else {
                (item.totalCost - bestCost).coerceIn(0.25, 4.0)
            }
            InputVariant(item.code, relPenalty)
        }
    }

    private fun syllableTransitionCost(
        prevSyllables: List<String>,
        nextSyllable: String,
        weightOf: (String) -> Int,
    ): Double {
        val lastSyllable = prevSyllables.lastOrNull()
        val bg = SyllableBigram.transition(lastSyllable, nextSyllable)
        val singleTax = if (nextSyllable.length == 1) 1.25 else 0.0
        // 词级加分：支持 2/3/4 音节词组（如 jintian / weishenme / buhaoyisi / shenmeshihou），
        // 在束搜索内部直接奖励常见多音节词与四字成语，避免长词在束剪枝阶段被淘汰
        var phraseBonus = 0.0
        val count = prevSyllables.size
        if (count >= 1) {
            val s2 = prevSyllables[count - 1] + nextSyllable
            val w2 = weightOf(s2)
            if (w2 > 0) {
                phraseBonus = maxOf(phraseBonus, (ln(1.0 + w2) * 0.12).coerceAtMost(1.35))
            }
        }
        if (count >= 2) {
            val s3 = prevSyllables[count - 2] + prevSyllables[count - 1] + nextSyllable
            val w3 = weightOf(s3)
            if (w3 > 0) {
                phraseBonus = maxOf(phraseBonus, (ln(1.0 + w3) * 0.15).coerceAtMost(1.75))
            }
        }
        if (count >= 3) {
            val s4 = prevSyllables[count - 3] + prevSyllables[count - 2] + prevSyllables[count - 1] + nextSyllable
            val w4 = weightOf(s4)
            if (w4 > 0) {
                phraseBonus = maxOf(phraseBonus, (ln(1.0 + w4) * 0.18).coerceAtMost(2.05))
            }
        }
        val baseCost = 1.48 + singleTax + (BIGRAM_REF_MAX - bg).coerceAtLeast(0.0) * 0.14 - phraseBonus
        return baseCost.coerceAtLeast(0.30)
    }

    private fun advanceAndBranch(
        base: BeamState,
        ch: Char,
        chIdx: Int,
        stepCost: Double,
        isEnd: Boolean,
        weightOf: (String) -> Int,
        push: (BeamState) -> Unit,
    ) {
        val nextNode = nodes[base.node].children[chIdx]
        if (nextNode < 0) return
        val newCode = base.code + ch
        val newCost = base.cost + stepCost

        // 分支 A：继续留在当前未完音节内（若在终点，仅当为合法声母/前缀时保留供实时显示如 wo'shi'q）
        if (!isEnd || nodes[nextNode].depth <= 2) {
            push(
                base.copy(
                    node = nextNode,
                    code = newCode,
                    cost = newCost,
                ),
            )
            // 若当前是声母 z / c / s，允许顺带桥接 h（应对快速滑行时 h 未单独成拐点的情况）
            if (!isEnd) {
                val hIdx = 'h' - 'a'
                if ((ch == 'z' || ch == 'c' || ch == 's') && nodes[nextNode].children[hIdx] >= 0) {
                    val zhNode = nodes[nextNode].children[hIdx]
                    push(
                        base.copy(
                            node = zhNode,
                            code = newCode + 'h',
                            cost = newCost + 0.50,
                        ),
                    )
                }
            }
        }

        // 分支 B：到达合法音节终点，完成该音节并回到根节点
        val syl = nodes[nextNode].syllable
        if (syl != null) {
            val completedCost = newCost + syllableTransitionCost(base.syllables, syl, weightOf)
            val completed = BeamState(
                node = 0,
                code = newCode,
                syllables = base.syllables + syl,
                lastSyllable = syl,
                cost = completedCost,
            )
            push(completed)

            // 分支 C：跨音节同字母叠键（如 zhongguo 的 g+g、jintiantian 的 n/t），同一锚点同时作为下一音节首字母
            if (!isEnd) {
                val restartNode = nodes[0].children[chIdx]
                if (restartNode >= 0) {
                    push(
                        completed.copy(
                            node = restartNode,
                            code = newCode + ch,
                            cost = completedCost + 0.52,
                        ),
                    )
                }
            }
        }
    }

    private fun idealCenters(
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
}
