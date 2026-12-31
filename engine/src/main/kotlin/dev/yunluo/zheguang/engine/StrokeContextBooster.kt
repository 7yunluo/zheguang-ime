// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.AssociationTable
import dev.yunluo.zheguang.core.ContinuationTable
import dev.yunluo.zheguang.core.HanVariant
import dev.yunluo.zheguang.core.SessionContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * 笔画组字中上下文提权构建器（< 0.2ms，纯内存查表）：
 *
 * 笔画输入逐字上屏，因此同时需要两类上下文信号：
 * 1. **词内成词补全（Intra-word）**：已输入「中」「我」「谢」「不」「手」「电」等首字后，
 *    复用随包 `/assoc_char.tsv.gz`（按对话频次排序的 2–3 字前缀键）与 `/assoc_zh.tsv.gz`（标准词典 2 字词键 + [HanziFrequency]），
 *    在用户仅敲 1~2 画时即可将「中国 / 我们 / 谢谢 / 不是 / 手机 / 电脑」的下一字直推首位；
 * 2. **词间续写预测（Inter-word）**：复用已常驻的 [ContinuationTable]、[AssociationTable]、个人词对与会话话题缓存。
 */
object StrokeContextBooster {

    private const val MAX_CONTEXT_CHARS = 6
    private const val MAX_CHAR_BOOST = 9.2f
    private const val ASSOC_CHAR_RESOURCE = "/assoc_char.tsv.gz"
    private const val ASSOC_ZH_RESOURCE = "/assoc_zh.tsv.gz"
    private const val MAX_LEXICON_NEXT_PER_CHAR = 40

    /** 高频虚词/系词集合：仅来自单字词间续写时适度衰减，避免盖过真实 2 字专名/实词成词（如 中→国）。 */
    private const val GENERIC_FUNCTION_CHARS = "的了是在就有不也都很我你他她这那个啊吧吗呢哦呀啦"

    /** 紧凑词内成词索引：1–2 字前缀 -> 按常用度排序的后继单字串（不常驻大量 List/String）。 */
    private class IntraWordIndex(
        val char1Next: HashMap<Char, String>,
        val char2Next: HashMap<String, String>,
        val lexicon2Next: HashMap<Char, String>,
        val lexicon2StrongCount: HashMap<Char, Int>,
    )

    private val indexLock = Any()

    @Volatile
    private var loadedIndex: IntraWordIndex? = null

    /** 词内成词索引是否已在内存就绪（主线程可非阻塞探测）。 */
    val isWarmed: Boolean get() = loadedIndex != null

    /** 后台预热词内成词索引与常用字频表。 */
    fun warm() {
        HanziFrequency.warm()
        intraWordIndex()
    }

    private fun intraWordIndex(): IntraWordIndex {
        loadedIndex?.let { return it }
        return synchronized(indexLock) {
            loadedIndex ?: loadIntraWordIndex().also { loadedIndex = it }
        }
    }

    /**
     * 基于左侧上下文构建下一字提权表。
     *
     * @param leftContext 光标前左侧文本（可含繁简体或标点，内部自动取尾部纯简体汉字）
     * @param personalBigram 可选个人词对回调（如 `ChineseAssociation.cascadingScores`，可返回概率 `(0,1]` 或原始次数）
     * @param topicWords 可选当前会话话题实体词集合（如来自 `SessionTopicCache`）
     * @param wordWeightOf 可选完整词库词频回调（如 `SentenceLexicon::weightOf`），用于精准区隔高/低频成词
     * @param maxChars 最多输出的提权字符数
     * @param nonBlocking 为 true 时若索引尚未预热完成则仅使用已就绪部分，绝不阻塞主线程解压 gzip
     * @param personalObservations 可选个人词对总观测次数回调（用于校准概率置信度）
     * @param clickedPredictions 可选本机联想点击反馈回调（返回 `(词, 有效点击次数)`，让选过的联想词反哺组字上下文）
     */
    fun build(
        leftContext: String,
        personalBigram: ((context: String, limit: Int) -> List<Pair<String, Double>>)? = null,
        topicWords: Collection<String> = emptyList(),
        wordWeightOf: ((String) -> Long)? = null,
        maxChars: Int = 64,
        nonBlocking: Boolean = false,
        personalObservations: ((context: String) -> Int)? = null,
        clickedPredictions: ((context: String, limit: Int) -> List<Pair<String, Double>>)? = null,
    ): Map<Char, Float> {
        val rawTail = SessionContext.tailOf(leftContext, MAX_CONTEXT_CHARS)
        val tail = if (rawTail.isNotEmpty()) HanVariant.toSimplified(rawTail) else ""
        if (tail.isEmpty() && topicWords.isEmpty()) return emptyMap()

        val boosts = HashMap<Char, Float>(96)

        fun addBoost(ch: Char, delta: Float) {
            if (!isCommonHan(ch) || delta <= 0f) return
            val prev = boosts[ch] ?: 0f
            val next = if (prev <= 0f) {
                delta
            } else {
                maxOf(prev, delta) + minOf(prev, delta) * 0.25f
            }
            boosts[ch] = next.coerceAtMost(MAX_CHAR_BOOST)
        }

        if (tail.isNotEmpty()) {
            val lastChar = tail[tail.length - 1]
            val last2 = if (tail.length >= 2) tail.substring(tail.length - 2) else ""

            // 1. 词内成词补全（笔画逐字输入的核心场景：如 中→国、我→们、谢→谢、不→是、没→有、手→机）
            val intra = if (nonBlocking) loadedIndex else intraWordIndex()
            if (intra != null) {
                if (last2.isNotEmpty()) {
                    val nextFrom2 = intra.char2Next[last2]
                    if (nextFrom2 != null) {
                        for (i in 0 until nextFrom2.length) {
                            val ch = nextFrom2[i]
                            val score = (4.2f / (1f + i * 0.14f)).coerceAtLeast(1.8f)
                            addBoost(ch, score)
                        }
                    }
                }
                val lexNext = intra.lexicon2Next[lastChar]
                val strongCount = intra.lexicon2StrongCount[lastChar] ?: 0
                if (lexNext != null) {
                    for (i in 0 until lexNext.length) {
                        val ch = lexNext[i]
                        // 有真实词典共现入度支撑的 2 字核心词（如 中国/我们/不是/没有/谢谢/手机/电脑/问题/时间/如果）给强提权
                        val base = if (i < strongCount) {
                            (4.70f / (1f + i * 0.055f)).coerceAtLeast(2.5f)
                        } else {
                            (2.40f / (1f + (i - strongCount) * 0.06f)).coerceAtLeast(1.1f)
                        }
                        val wBonus = wordWeightBonus(wordWeightOf, lastChar, ch)
                        addBoost(ch, maxOf(base, wBonus))
                    }
                }
                val nextFrom1 = intra.char1Next[lastChar]
                if (nextFrom1 != null) {
                    for (i in 0 until nextFrom1.length) {
                        val ch = nextFrom1[i]
                        val inStrongLex = lexNext != null && lexNext.indexOf(ch) in 0 until strongCount
                        val rawRankScore = (3.75f / (1f + i * 0.08f)).coerceAtLeast(1.3f)
                        val rankScore = if (!inStrongLex && ch in GENERIC_FUNCTION_CHARS) {
                            rawRankScore * 0.45f
                        } else {
                            rawRankScore
                        }
                        val wBonus = wordWeightBonus(wordWeightOf, lastChar, ch)
                        addBoost(ch, maxOf(rankScore, wBonus))
                    }
                }
            }

            // 2. 对话连续表（词间高频续写）
            if (!nonBlocking || ContinuationTable.available) {
                if (ContinuationTable.available) {
                    val cont = ContinuationTable.candidatesCascading(
                        text = tail,
                        limit = 28,
                        wholeWordOnly = false,
                        singleCharLimit = 24,
                    )
                    for ((idx, item) in cont.withIndex()) {
                        val text = item.text
                        if (text.isEmpty()) continue
                        val prob = item.probability.toDouble().coerceAtLeast(1e-4)
                        val rankDecay = 1.0f / (1.0f + idx * 0.06f)
                        val raw = (4.2 + 0.68 * ln(prob)).toFloat().coerceIn(0.75f, 3.8f)
                        val funcFactor = if (tail.length == 1 && text.length == 1 && text[0] in GENERIC_FUNCTION_CHARS) {
                            0.42f
                        } else {
                            1.0f
                        }
                        addBoost(text[0], raw * rankDecay * funcFactor)
                    }
                }
            }

            // 3. 静态词/字联想表（补充成语、固定搭配）
            if (!nonBlocking || AssociationTable.available) {
                if (AssociationTable.available) {
                    val lexNext = intra?.lexicon2Next?.get(lastChar)
                    val strongCount = intra?.lexicon2StrongCount?.get(lastChar) ?: 0
                    val assoc = AssociationTable.candidatesCascading(tail, limit = 20)
                    for ((idx, pair) in assoc.withIndex()) {
                        val word = pair.first
                        if (word.isEmpty()) continue
                        val firstCh = word[0]
                        val score = pair.second.toFloat().coerceIn(0.05f, 1.5f)
                        val rankDecay = 1.0f / (1.0f + idx * 0.08f)
                        val raw = (1.35f + 1.55f * score) * rankDecay
                        val inStrongLex = lexNext != null && lexNext.indexOf(firstCh) in 0 until strongCount
                        val funcFactor = if (tail.length == 1 && !inStrongLex && firstCh in GENERIC_FUNCTION_CHARS) {
                            0.40f
                        } else {
                            1.0f
                        }
                        addBoost(firstCh, (raw * funcFactor).coerceIn(0.35f, 2.9f))
                    }
                }
            }

            // 4. 个人自学习词对（兼容归一化概率 (0,1] 与原始频次 >1 两种标度，高置信个人搭配可压过静态表）
            if (personalBigram != null) {
                val personal = runCatching { personalBigram(tail, 16) }.getOrDefault(emptyList())
                if (personal.isNotEmpty()) {
                    val obs = if (personalObservations != null) {
                        val obsTail = runCatching { personalObservations(tail) }.getOrDefault(0)
                        val obsLast = if (tail.length > 1) {
                            runCatching { personalObservations(lastChar.toString()) }.getOrDefault(0)
                        } else {
                            0
                        }
                        maxOf(obsTail, obsLast)
                    } else {
                        0
                    }
                    val probConfidence = if (obs <= 0) 0.62f else if (obs == 1) 0.48f else 1.0f
                    for ((idx, pair) in personal.withIndex()) {
                        val word = HanVariant.toSimplified(pair.first)
                        if (word.isEmpty()) continue
                        val weight = pair.second.coerceAtLeast(0.0)
                        if (weight <= 0.0) continue
                        val rankDecay = 1.0f / (1.0f + idx * 0.07f)
                        val raw = if (weight <= 1.0) {
                            // cascadingScores 返回归一化概率 p ∈ (0, 1]：
                            // 单次偶发保持温和（~4.2f 不劫持首位），2+ 次高置信个人搭配可压过 700 倍频差「的」直跃首位（~8.8f）
                            (3.60f + 5.20f * sqrt(weight).toFloat()) * probConfidence * rankDecay
                        } else {
                            (2.80 + 1.85 * ln(1.0 + weight)).toFloat() * rankDecay
                        }
                        addBoost(word[0], raw.coerceIn(1.2f, 8.80f))
                    }
                }
            }

            // 4b. 本机显式点击过的联想词反哺组字上下文（用户点过 中→午，下次打 中 再写 午 前 1~2 画即冲首位）
            if (clickedPredictions != null) {
                val probeContexts = ArrayList<Pair<String, Float>>(3)
                probeContexts.add(tail to 1.0f)
                if (tail.length >= 3) probeContexts.add(last2 to 0.92f)
                if (tail.length >= 2) probeContexts.add(lastChar.toString() to 0.85f)
                for ((ctxKey, ctxScale) in probeContexts) {
                    val clicked = runCatching { clickedPredictions(ctxKey, 12) }.getOrDefault(emptyList())
                    for ((idx, pair) in clicked.withIndex()) {
                        val word = HanVariant.toSimplified(pair.first)
                        if (word.isEmpty()) continue
                        val clicks = pair.second.coerceAtLeast(0.0)
                        if (clicks <= 0.0) continue
                        val rankDecay = 1.0f / (1.0f + idx * 0.08f)
                        val raw = (3.80 + 2.40 * ln(1.0 + clicks)).toFloat() * rankDecay * ctxScale
                        addBoost(word[0], raw.coerceIn(2.2f, 7.80f))
                    }
                }
            }
        }

        // 5. 会话话题实体词
        for (word in topicWords) {
            if (word.isEmpty()) continue
            val simp = HanVariant.toSimplified(word)
            if (simp.isNotEmpty()) addBoost(simp[0], 0.85f)
        }

        if (boosts.size <= maxChars) return boosts
        return boosts.entries
            .sortedByDescending { it.value }
            .take(maxChars)
            .associate { it.key to it.value }
    }

    private fun wordWeightBonus(
        wordWeightOf: ((String) -> Long)?,
        first: Char,
        second: Char,
    ): Float {
        if (wordWeightOf == null) return 0f
        val w = wordWeightOf("$first$second")
        if (w <= 0L) return 0f
        // weight 100 -> ~1.9, 10k -> ~3.3, 1M -> ~4.4
        return (0.65 + 0.28 * ln(1.0 + w.toDouble())).toFloat().coerceIn(1.2f, 4.5f)
    }

    private fun loadIntraWordIndex(): IntraWordIndex {
        val char1Builders = HashMap<Char, StringBuilder>(2048)
        val char2Builders = HashMap<String, StringBuilder>(4096)

        // 读取 assoc_char.tsv.gz（按语料频次降序排列，直接保序收集 2 字、3 字键）
        StrokeContextBooster::class.java.getResourceAsStream(ASSOC_CHAR_RESOURCE)?.use { raw ->
            runCatching {
                GZIPInputStream(raw, 1 shl 15).use { gzip ->
                    BufferedReader(InputStreamReader(gzip, Charsets.UTF_8), 1 shl 15).useLines { lines ->
                        for (line in lines) {
                            val tab = line.indexOf('\t')
                            val key = if (tab > 0) line.substring(0, tab) else continue
                            when (key.length) {
                                2 -> {
                                    val c0 = key[0]
                                    val c1 = key[1]
                                    if (isCommonHan(c0) && isCommonHan(c1)) {
                                        val sb = char1Builders.getOrPut(c0) { StringBuilder(16) }
                                        if (sb.length < 32 && sb.indexOf(c1) < 0) sb.append(c1)
                                    }
                                }
                                3 -> {
                                    val c0 = key[0]
                                    val c1 = key[1]
                                    val c2 = key[2]
                                    if (isCommonHan(c0) && isCommonHan(c1) && isCommonHan(c2)) {
                                        val pfx = key.substring(0, 2)
                                        val sb = char2Builders.getOrPut(pfx) { StringBuilder(8) }
                                        if (sb.length < 12 && sb.indexOf(c2) < 0) sb.append(c2)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 读取 assoc_zh.tsv.gz：单趟同时统计 2 字词的被引用入度（还原真实常用词流行度），
        // 避免高单字频的冷门组合把「中国/手机/电脑/问题/时间」压到后面。
        val lexRaw = HashMap<Char, HashSet<Char>>(4096)
        val inDegree = HashMap<Int, Int>(32768)
        StrokeContextBooster::class.java.getResourceAsStream(ASSOC_ZH_RESOURCE)?.use { raw ->
            runCatching {
                GZIPInputStream(raw, 1 shl 16).use { gzip ->
                    BufferedReader(InputStreamReader(gzip, Charsets.UTF_8), 1 shl 16).useLines { lines ->
                        for (line in lines) {
                            val tab = line.indexOf('\t')
                            if (tab <= 0) continue
                            if (tab == 2) {
                                val c0 = line[0]
                                val c1 = line[1]
                                if (isCommonHan(c0) && isCommonHan(c1)) {
                                    val simp = HanVariant.toSimplified(line.substring(0, 2))
                                    if (simp.length == 2 && isCommonHan(simp[0]) && isCommonHan(simp[1])) {
                                        lexRaw.getOrPut(simp[0]) { HashSet(16) }.add(simp[1])
                                    }
                                }
                            }
                            // 统计右侧目标词（2 字词）的入度
                            var pos = tab + 1
                            val len = line.length
                            while (pos < len) {
                                val next = line.indexOf('\t', pos)
                                val end = if (next < 0) len else next
                                if (end - pos == 2) {
                                    val v0 = line[pos]
                                    val v1 = line[pos + 1]
                                    if (isCommonHan(v0) && isCommonHan(v1)) {
                                        val simp = HanVariant.toSimplified(line.substring(pos, end))
                                        if (simp.length == 2 && isCommonHan(simp[0]) && isCommonHan(simp[1])) {
                                            val packed = (simp[0].code shl 16) or simp[1].code
                                            inDegree[packed] = (inDegree[packed] ?: 0) + 1
                                        }
                                    }
                                }
                                pos = end + 1
                            }
                        }
                    }
                }
            }
        }
        val lexicon2Next = HashMap<Char, String>(lexRaw.size)
        val lexicon2StrongCount = HashMap<Char, Int>(lexRaw.size)
        for ((c0, set) in lexRaw) {
            val list = ArrayList(set)
            val c0Hi = c0.code shl 16
            if (list.size > 1) {
                list.sortWith(
                    compareByDescending<Char> { inDegree[c0Hi or it.code] ?: 0 }
                        .thenByDescending { HanziFrequency.weightOf(it) },
                )
            }
            val cap = minOf(list.size, MAX_LEXICON_NEXT_PER_CHAR)
            val sb = StringBuilder(cap)
            var strong = 0
            for (i in 0 until cap) {
                val ch = list[i]
                sb.append(ch)
                if ((inDegree[c0Hi or ch.code] ?: 0) >= 2) strong++
            }
            if (sb.isNotEmpty()) {
                lexicon2Next[c0] = sb.toString()
                if (strong > 0) lexicon2StrongCount[c0] = strong
            }
        }

        val char1Next = HashMap<Char, String>(char1Builders.size)
        for ((k, v) in char1Builders) char1Next[k] = v.toString()
        val char2Next = HashMap<String, String>(char2Builders.size)
        for ((k, v) in char2Builders) char2Next[k] = v.toString()

        return IntraWordIndex(char1Next, char2Next, lexicon2Next, lexicon2StrongCount)
    }

    private fun isCommonHan(ch: Char): Boolean = ch in '\u4E00'..'\u9FFF'
}
