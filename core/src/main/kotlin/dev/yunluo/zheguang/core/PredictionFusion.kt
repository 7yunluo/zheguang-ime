// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import dev.yunluo.zheguang.core.PredictionRanker.Candidate
import kotlin.math.ln

/**
 * 中文联想的整链路：多路上文结合连续表（含二步词组链式补全）、自学习词对、Rime 预测段、
 * 静态搭配与跨句会话话题缓存（熵自适应第 5 路），融合后抑制单字虚词垄断。
 *
 * 服务层与评测工装走的是同一个入口，量到的顺序才和用户看到的一致。
 */
object PredictionFusion {

    /** 自学习词对那一层：服务传 `ChineseAssociation`，评测传自己的夹具。 */
    interface Personal {
        /** 这个上文一共被记过多少次。 */
        fun observations(context: String): Int

        /** 这个上文后面接过的词与次数。 */
        fun candidateScores(context: String): List<Pair<String, Int>>

        /** 可选：级联后缀回退与会话热启动后的归一化得分（返回 null 时走 [candidateScores]）。 */
        fun cascadingScores(context: String, limit: Int): List<Pair<String, Double>>? = null
    }

    /** 权重、条数与消融开关。 */
    class Config(
        val personalWeight: Double = 0.22,
        val rimeWeight: Double = 0.15,
        val rimeSparseWeight: Double = 0.35,
        val continuationWeight: Double = 3.0,
        val staticWeight: Double = 0.10,
        val topicWeight: Double = 0.48,
        val confidenceEvents: Int = 3,
        val limit: Int = 20,
        val continuationLimit: Int = 24,
        /** 只回退到 1 个字的连续表行时最多取几条（0 表示不另外限制）。 */
        val singleCharLimit: Int = 14,
        /** 旧口径：各路取最大值、只用第一个上文。只用来量收益，不跟着改。 */
        val maxFusion: Boolean = false,
        /**
         * 几路上文并进同一路一起查。默认关掉：本会话那串、上一个词、输入框里的那段互相包含，
         * 并成一路只是重复计数。
         */
        val allContexts: Boolean = false,
        /** 每路上文各算一路信号、按 [contextDecay] 逐路降权；关掉时把几路上文并进同一路。 */
        val perContextSignals: Boolean = false,
        val contextDecay: Double = 1.0,
        /** 联想行里不带出单字虚词（的 / 就 / 都…）：用户不会点它们，占了位置还不如留空。 */
        val dropFunctionWords: Boolean = false,
        /** 虚词柔性降权系数（温和抑制非首位弱单字虚词，强搭配与首位高概率词豁免）。 */
        val functionWordFactor: Double = 0.96,
        /** 2–4 字多字实词内容增益系数（温和提升多字词排名，保护首位高概率单字）。 */
        val multiCharBoost: Double = 1.05,
        /** 开启 2 步贪心词组接续（如「明天→有空」「不好→意思」「没→问题」）。 */
        val enablePhraseChain: Boolean = true,
        /** 词组接续加权系数。 */
        val phraseChainWeight: Double = 0.55,
        /** 前 3 槽最多保留几个低置信单字虚词（保护前 2 槽原序，仅在槽 3 抑制弱虚词扎堆；0 表示不限制）。 */
        val maxTop3WeakFunctionWords: Int = 2,
        /** 强连续表下 1~2 字上文个人单字后继的缩放系数（默认 0.45 保持拼音平衡，笔画逐字模式可调高）。 */
        val personalSingleCharScale: Double = 0.45,
        /** 强连续表下当上文 ≥2 字时是否仍允许回退 1 字个人词对（默认 false 保持拼音平衡，笔画模式可开启）。 */
        val allowSingleCharPersonalSuffix: Boolean = false,
        /** 开启级联后缀回退与连续表置信度校准。 */
        val cascading: Boolean = true,
        val usePersonal: Boolean = true,
        val useRime: Boolean = true,
        val useContinuation: Boolean = true,
        val useStatic: Boolean = true,
        val useTopicCache: Boolean = true,
    )

    /**
     * 融合出一行联想候选。
     *
     * @param contexts 能当上文的几串文字，长的在前（本会话刚打的、上一个词、输入框里的）
     * @param rime rime 预测段给的候选，按引擎原序
     * @param personal 自学习词对，null 表示没有这一路
     * @param wholeWord 上屏的是整词，只有单字上文时跳过查询
     * @param display 词面从词库口径换成显示口径（繁体模式要换回字形）
     * @param adjust 本机曝光/点击给出的调整系数，返回 0 表示这条不再出（null 表示不调）
     * @param topicCache 可选跨句话题与实体缓存（熵自适应第 5 路信号）
     */
    fun merge(
        contexts: List<String>,
        rime: List<String>,
        personal: Personal?,
        wholeWord: Boolean,
        display: (String) -> String = { it },
        adjust: ((String) -> Double)? = null,
        config: Config = Config(),
        topicCache: SessionTopicCache? = null,
    ): List<String> = mergeScored(contexts, rime, personal, wholeWord, display, adjust, config, topicCache).map { it.word }

    /** 保留各路融合后的分差、来源分层计数与个人词软保护标记。 */
    data class PredictionFusionResult(
        val candidates: List<Candidate>,
        val sourceCounts: Map<PredictionSource, Int>,
        val topicCacheCount: Int = 0,
    )

    fun mergeScored(
        contexts: List<String>,
        rime: List<String>,
        personal: Personal?,
        wholeWord: Boolean,
        display: (String) -> String = { it },
        adjust: ((String) -> Double)? = null,
        config: Config = Config(),
        topicCache: SessionTopicCache? = null,
    ): List<Candidate> = mergeDetailed(contexts, rime, personal, wholeWord, display, adjust, config, topicCache).candidates

    /** 融合候选并输出每一路的贡献计数，供评测与诊断 trace 使用。 */
    fun mergeDetailed(
        contexts: List<String>,
        rime: List<String>,
        personal: Personal?,
        wholeWord: Boolean,
        display: (String) -> String = { it },
        adjust: ((String) -> Double)? = null,
        config: Config = Config(),
        topicCache: SessionTopicCache? = null,
    ): PredictionFusionResult {
        val usable = contexts.filter { it.isNotEmpty() }
        if (config.maxFusion) {
            val list = mergeMax(usable, rime, personal, wholeWord, display, config)
            return PredictionFusionResult(list, emptyMap())
        }
        if (config.perContextSignals) {
            val list = mergePerContext(usable, rime, personal, wholeWord, display, config, adjust)
            return PredictionFusionResult(list, countCandidateSources(list))
        }

        val continuationSig = if (!config.allContexts && !config.cascading) {
            usable.firstNotNullOfOrNull {
                continuationSignal(listOf(it), wholeWord, display, config, 1.0)
            }
        } else {
            continuationSignal(usable, wholeWord, display, config, 1.0)
        }
        val contPeak = continuationSig?.entries?.maxOfOrNull { it.second } ?: 0.0
        val contStrong = continuationSig != null && continuationSig.entries.size >= 4 && contPeak >= 0.08
        val primaryLen = usable.firstOrNull()?.length ?: 0

        val personalSig = if (!config.allContexts && !config.cascading) {
            usable.firstNotNullOfOrNull {
                personalSignal(listOf(it), personal, display, config, 1.0, contStrong, primaryLen)
            }
        } else {
            personalSignal(usable, personal, display, config, 1.0, contStrong, primaryLen)
        }

        val rimeSig = rimeSignal(rime, config, sparse = !contStrong)
        val staticSig = staticSignal(usable, display, config, 1.0, requireMultiChar = continuationSig != null)

        val baseSignals = listOfNotNull(personalSig, rimeSig, continuationSig, staticSig)
        val topicSig = if (config.useTopicCache && topicCache != null && usable.isNotEmpty()) {
            topicSignal(usable.first(), topicCache, baseSignals, display, config)
        } else {
            null
        }
        val signals = if (topicSig != null) baseSignals + topicSig else baseSignals
        val sourceCounts = countSignalSources(signals)
        val ranked = limitSingleCharContext(
            applyDiversityAndRank(signals, continuationSig, config, adjust),
            usable,
            config,
        )
        return PredictionFusionResult(ranked, sourceCounts, topicSig?.entries?.size ?: 0)
    }

    private fun countSignalSources(signals: List<PredictionRanker.Signal>): Map<PredictionSource, Int> {
        val map = LinkedHashMap<PredictionSource, Int>()
        for (src in PredictionSource.entries) map[src] = 0
        for (sig in signals) {
            val src = sig.source ?: continue
            if (sig.weight > 0.0 && sig.entries.isNotEmpty()) {
                map[src] = (map[src] ?: 0) + sig.entries.size
            }
        }
        return map
    }

    private fun countCandidateSources(candidates: List<Candidate>): Map<PredictionSource, Int> {
        val map = LinkedHashMap<PredictionSource, Int>()
        for (src in PredictionSource.entries) map[src] = 0
        for (cand in candidates) {
            for (src in cand.sources) {
                map[src] = (map[src] ?: 0) + 1
            }
        }
        return map
    }

    /** 每路上文单独一路信号、按出现次序逐路降权：靠得越近的上文越可信。 */
    private fun mergePerContext(
        contexts: List<String>,
        rime: List<String>,
        personal: Personal?,
        wholeWord: Boolean,
        display: (String) -> String,
        config: Config,
        adjust: ((String) -> Double)? = null,
    ): List<Candidate> {
        val signals = ArrayList<PredictionRanker.Signal>(contexts.size * 2 + 1)
        val primaryLen = contexts.firstOrNull()?.length ?: 0
        for ((index, context) in contexts.withIndex()) {
            val decay = config.contextDecay.pow(index)
            personalSignal(listOf(context), personal, display, config, decay, contStrong = false, primaryLen = primaryLen)?.let(signals::add)
        }
        rimeSignal(rime, config, sparse = false)?.let(signals::add)
        for ((index, context) in contexts.withIndex()) {
            val decay = config.contextDecay.pow(index)
            continuationSignal(listOf(context), wholeWord, display, config, decay)?.let(signals::add)
            staticSignal(listOf(context), display, config, decay, requireMultiChar = false)?.let(signals::add)
        }
        return rank(signals, config, adjust)
    }

    /** 单字上文（光标前只有一个字）多半只能靠 1 字回退行，整行噪声大，最后只留几条。 */
    private fun limitSingleCharContext(ranked: List<Candidate>, contexts: List<String>, config: Config): List<Candidate> {
        if (config.singleCharLimit <= 0) return ranked
        if (contexts.firstOrNull()?.length != 1) return ranked
        return if (ranked.size > config.singleCharLimit) ranked.take(config.singleCharLimit) else ranked
    }

    /** 融合排序 + 多字实词增益 + 弱单字虚词前 3 槽多样性上限。 */
    private fun applyDiversityAndRank(
        signals: List<PredictionRanker.Signal>,
        continuationSig: PredictionRanker.Signal?,
        config: Config,
        adjust: ((String) -> Double)?,
    ): List<Candidate> {
        val ranked = rank(signals, config, adjust)
        if (config.maxTop3WeakFunctionWords <= 0 || ranked.size < 4 || config.dropFunctionWords) {
            return ranked
        }
        // 记录连续表原始概率，强搭配单字（如「谢谢→你」「怎么→了」，p >= 0.24）绝不挪位
        val contProb = HashMap<String, Double>(continuationSig?.entries?.size ?: 0)
        if (continuationSig != null) {
            for ((w, p) in continuationSig.entries) contProb[w] = p
        }
        fun isWeakFuncWord(cand: Candidate): Boolean {
            if (cand.word.length != 1 || cand.word[0] !in SOFT_FUNCTION_WORDS) return false
            if (cand.personalBoosted) return false
            val p = contProb[cand.word] ?: 0.0
            return p < STRONG_FUNC_PROB
        }

        // 槽位 0 与槽位 1 保护高概率原序；当槽位 2（第 3 位）仍是低置信弱单字虚词且前 3 槽弱虚词扎堆时，
        // 把紧随其后高竞争力的多字实词温和提入第 3 位
        val out = ranked.toMutableList()
        var weakFuncCount = 0
        for (slot in 0..2) {
            if (slot >= out.size) break
            if (!isWeakFuncWord(out[slot])) continue
            if (slot < 2 || weakFuncCount < config.maxTop3WeakFunctionWords) {
                weakFuncCount++
                continue
            }
            val slotWeight = out[slot].weight
            var promoteIdx = -1
            for (j in (slot + 1) until minOf(out.size, 7)) {
                val cand = out[j]
                if (cand.word.length >= 2 && cand.weight >= slotWeight * DIVERSITY_PROMOTE_RATIO) {
                    promoteIdx = j
                    break
                }
            }
            if (promoteIdx > slot) {
                val promoted = out.removeAt(promoteIdx)
                out.add(slot, promoted)
            } else {
                weakFuncCount++
            }
        }
        return out
    }

    /** 排序；应用虚词柔性降权、多字实词增益与本机曝光/点击反馈。 */
    private fun rank(
        signals: List<PredictionRanker.Signal>,
        config: Config,
        adjust: ((String) -> Double)? = null,
    ): List<Candidate> {
        var kept = if (config.dropFunctionWords) {
            signals.map { signal ->
                PredictionRanker.Signal(
                    signal.weight,
                    signal.entries.filterNot { it.first.length == 1 && it.first[0] in FUNCTION_WORDS },
                    signal.source,
                )
            }
        } else if (config.functionWordFactor in 0.001..0.999 || config.multiCharBoost != 1.0) {
            signals.map { signal ->
                val isCont = signal.source == PredictionSource.CONTINUATION
                val signalMax = if (isCont) (signal.entries.maxOfOrNull { it.second } ?: 0.0) else 0.0
                PredictionRanker.Signal(
                    signal.weight,
                    signal.entries.map { (word, score) ->
                        var adjusted = score
                        val isSoftFunc = word.length == 1 && word[0] in SOFT_FUNCTION_WORDS
                        val userClicked = adjust != null && adjust(word) > 1.02
                        if (isSoftFunc && !userClicked && config.functionWordFactor < 1.0) {
                            // 连续表首位主导项或强接续（如「谢谢→你」「不会→吧」）豁免降权
                            val strongDirect = isCont && (score >= STRONG_FUNC_PROB || (signalMax > 0.0 && score >= signalMax * 0.92))
                            if (!strongDirect) {
                                adjusted *= config.functionWordFactor
                            }
                        } else if (word.length in 2..4 && config.multiCharBoost > 1.0) {
                            // 保护连续表绝对首位单字不被温和增益强行反超
                            val boosted = adjusted * config.multiCharBoost
                            adjusted = if (isCont && signalMax > 0.0 && score < signalMax * 0.96) {
                                minOf(boosted, signalMax * 0.995)
                            } else {
                                boosted
                            }
                        }
                        word to adjusted
                    },
                    signal.source,
                )
            }
        } else {
            signals
        }
        if (adjust != null) {
            kept = kept.map { signal ->
                PredictionRanker.Signal(
                    signal.weight,
                    signal.entries.mapNotNull { (word, score) ->
                        val factor = adjust(word)
                        if (factor <= 0.0) null else word to score * factor
                    },
                    signal.source,
                )
            }
        }
        val boostedCheck: ((String) -> Boolean)? = if (adjust == null) null else { word -> adjust(word) > 1.02 }
        return PredictionRanker.rankScored(kept, config.limit, boostedCheck)
    }

    /** 自学习那一路：4→2 字真级联后缀回退 + 贝叶斯平滑 + 单字虚词抑噪，真正互补长上文连续表。 */
    private fun personalSignal(
        contexts: List<String>,
        personal: Personal?,
        display: (String) -> String,
        config: Config,
        weight: Double,
        contStrong: Boolean,
        primaryLen: Int,
    ): PredictionRanker.Signal? {
        if (personal == null || !config.usePersonal || contexts.isEmpty() || weight <= 0.0) return null
        val entries = LinkedHashMap<String, Double>()
        var confidence = 0.0

        // 构造级联查询键：优先原 contexts 与最长汉字上文的 4→2 字后缀（强连续表下跳过高噪声 1 字个人键）
        val probes = LinkedHashMap<String, Double>()
        if (config.cascading) {
            val primary = contexts.first()
            val full = contexts.filter { it.endsWith(primary) }.maxByOrNull { it.length } ?: primary
            val fullSimp = HanVariant.toSimplified(full)
            val maxSuffix = minOf(4, fullSimp.length)
            val minSuffix = if (contStrong && primaryLen >= 2 && !config.allowSingleCharPersonalSuffix) 2 else 1
            for (len in maxSuffix downTo minSuffix) {
                val sub = fullSimp.substring(fullSimp.length - len)
                val lenWeight = when {
                    len >= 4 -> 1.00
                    len == 3 -> 0.88
                    len == 2 -> 0.60
                    else -> when {
                        !contStrong -> 1.0
                        config.allowSingleCharPersonalSuffix -> 0.55
                        else -> 0.15
                    }
                }
                if (lenWeight > (probes[sub] ?: 0.0)) probes[sub] = lenWeight
            }
            for ((idx, ctx) in contexts.withIndex()) {
                if (contStrong && primaryLen >= 2 && ctx.length == 1 && !config.allowSingleCharPersonalSuffix) continue
                val w = if (idx == 0 || config.allContexts) 1.0 else 0.70.pow(idx)
                if (w > (probes[ctx] ?: 0.0)) probes[ctx] = w
            }
        } else {
            for ((idx, ctx) in contexts.withIndex()) {
                probes[ctx] = if (config.allContexts || idx == 0) 1.0 else 0.65.pow(idx)
            }
        }

        var matchedLongest = 0
        var rawPeak = 0.0
        for ((query, keyFactor) in probes) {
            val total = personal.observations(query)
            if (total <= 0) continue
            if (query.length > matchedLongest) matchedLongest = query.length
            val cascaded = if (config.cascading) personal.cascadingScores(query, config.limit) else null
            val obsConf = if (cascaded != null) {
                minOf(1.0, total / config.confidenceEvents.toDouble())
            } else {
                total.toDouble() / (total + PERSONAL_CONF_PRIOR)
            }
            confidence = maxOf(confidence, obsConf * keyFactor)
            if (cascaded != null) {
                for ((word, prob) in cascaded) {
                    val text = display(word)
                    val rawScore = prob * keyFactor
                    if (rawScore > rawPeak) rawPeak = rawScore
                    val wordScale = when {
                        !contStrong -> 1.0
                        word.length == 1 && word[0] in FUNCTION_WORDS -> 0.20
                        word.length == 1 && query.length <= 2 -> config.personalSingleCharScale
                        else -> 1.0
                    }
                    val score = rawScore * wordScale
                    if (score > (entries[text] ?: 0.0)) entries[text] = score
                }
            } else {
                val denom = total.toDouble() + PERSONAL_DIRICHLET_PRIOR
                for ((word, count) in personal.candidateScores(query)) {
                    val text = display(word)
                    val rawScore = (count.toDouble() / denom) * keyFactor
                    if (rawScore > rawPeak) rawPeak = rawScore
                    val wordScale = when {
                        !contStrong -> 1.0
                        word.length == 1 && word[0] in FUNCTION_WORDS -> 0.20
                        word.length == 1 && query.length <= 2 -> config.personalSingleCharScale
                        else -> 1.0
                    }
                    val score = rawScore * wordScale
                    if (score > (entries[text] ?: 0.0)) entries[text] = score
                }
            }
            if (!config.allContexts && !config.cascading && entries.isNotEmpty()) break
        }
        if (entries.isEmpty()) return null
        val afterPeak = entries.values.maxOrNull() ?: 0.0
        // 抵消 PredictionRanker 的 /afterPeak 归一，防止被降权的虚词在全虚词行里被重新放大回 1.0
        val antiReinflate = if (rawPeak > 0.0) (afterPeak / rawPeak).coerceIn(0.20, 1.0) else 1.0
        val concentration = (rawPeak / 0.35).coerceIn(0.25, 1.0)
        // 无连续表支撑时放开至完整权重；强连续表下 3–4 字长命中给予更高个人权重，2 字温和互补
        val effectiveWeight = when {
            !contStrong -> maxOf(config.personalWeight, 0.55)
            matchedLongest >= 3 -> config.personalWeight * 1.90
            else -> config.personalWeight
        }
        return PredictionRanker.Signal(
            effectiveWeight * confidence * concentration * antiReinflate * weight,
            entries.map { it.key to it.value },
            PredictionSource.PERSONAL,
        )
    }

    /** rime 预测段那一路：常规下轻权（0.15），连续表稀疏时抬升至 [Config.rimeSparseWeight] 兜底。 */
    private fun rimeSignal(rime: List<String>, config: Config, sparse: Boolean): PredictionRanker.Signal? {
        if (!config.useRime || rime.isEmpty()) return null
        val w = if (sparse) maxOf(config.rimeWeight, config.rimeSparseWeight) else config.rimeWeight
        if (w <= 0.0) return null
        return PredictionRanker.Signal(
            w,
            rime.mapIndexed { index, word -> word to 0.5.pow(index) },
            PredictionSource.RIME,
        )
    }

    /** 连续表那一路：按末尾 1–4 字与句首条件概率 + 可选 2 步贪心词组接续。 */
    private fun continuationSignal(
        contexts: List<String>,
        wholeWord: Boolean,
        display: (String) -> String,
        config: Config,
        weight: Double,
    ): PredictionRanker.Signal? {
        if (contexts.isEmpty() || weight <= 0.0) return null
        val entries = LinkedHashMap<String, Double>()
        if (config.useContinuation && ContinuationTable.available) {
            if (config.cascading) {
                val primary = contexts.first()
                val full = contexts.filter { it.endsWith(primary) }.maxBy { it.length }
                val sources = if (config.allContexts) contexts else listOf(full)
                val fullSimp = HanVariant.toSimplified(full)
                for (context in sources) {
                    val list = ContinuationTable.candidatesCascading(
                        HanVariant.toSimplified(context),
                        config.continuationLimit,
                        wholeWord,
                        config.singleCharLimit,
                        sentenceStart = context == full,
                    )
                    for (word in list) {
                        val text = display(word.text)
                        val score = word.probability.toDouble()
                        if (score > (entries[text] ?: 0.0)) entries[text] = score
                    }
                }
                if (config.enablePhraseChain && entries.isNotEmpty() && fullSimp.isNotEmpty()) {
                    appendTwoStepPhraseChains(fullSimp, entries, display, config)
                }
                if (entries.isNotEmpty()) {
                    val peak = entries.values.max()
                    val confidence = if (peak >= 0.12) {
                        1.0
                    } else {
                        (0.45 + 0.55 * (peak / 0.12)).coerceIn(0.45, 1.0)
                    }
                    return PredictionRanker.Signal(
                        config.continuationWeight * confidence * weight,
                        entries.map { it.key to it.value },
                        PredictionSource.CONTINUATION,
                    )
                }
            } else {
                for (context in contexts) {
                    ContinuationTable.candidates(
                        HanVariant.toSimplified(context),
                        config.continuationLimit,
                        wholeWord,
                        config.singleCharLimit,
                    ).forEach { word ->
                        val text = display(word.text)
                        val score = word.probability.toDouble()
                        if (score > (entries[text] ?: 0.0)) entries[text] = score
                    }
                }
                if (entries.isNotEmpty()) {
                    return PredictionRanker.Signal(
                        config.continuationWeight * weight,
                        entries.map { it.key to it.value },
                        PredictionSource.CONTINUATION,
                    )
                }
            }
        }
        return null
    }

    /**
     * 2 步贪心词组接续：对连续表前 6 个 1–2 字前缀 `w1` 再向前走 1 步 `ContinuationTable(ctx + w1)`，
     * 将成词的高联合概率 2–4 字词组（如「最棒」「知道」「没问题」「不好意思」「有空」）补入/加强。
     */
    private fun appendTwoStepPhraseChains(
        fullSimp: String,
        entries: LinkedHashMap<String, Double>,
        display: (String) -> String,
        config: Config,
    ) {
        val seeds = entries.entries
            .asSequence()
            .filter { it.key.length in 1..2 && it.value >= CHAIN_MIN_FIRST_PROB }
            .sortedByDescending { it.value }
            .take(CHAIN_SEED_LIMIT)
            .toList()
        if (seeds.isEmpty()) return

        val sortedBase = entries.values.sortedDescending()
        val baseMax = sortedBase.firstOrNull() ?: return
        val tailAnchor = sortedBase.getOrElse(minOf(4, sortedBase.lastIndex)) { baseMax * 0.4 }
        val additions = HashMap<String, Pair<Double, Double>>(8) // phrase -> (boostedScore, cap)
        for ((w1Disp, p1) in seeds) {
            val w1 = HanVariant.toSimplified(w1Disp)
            if (w1.length == 1 && w1[0] in SOFT_FUNCTION_WORDS) continue
            val nextList = ContinuationTable.candidatesCascading(
                text = (fullSimp + w1).takeLast(6),
                limit = 4,
                wholeWordOnly = false,
                singleCharLimit = 4,
                sentenceStart = false,
            )
            for (w2 in nextList) {
                // 过滤挂尾虚词伪拼接（如「走了」「多了」「人的」「了吧」「都不」），只保留真正成词的实词词组
                if (w2.text.length == 1 && w2.text[0] in SOFT_FUNCTION_WORDS) continue
                val phrase = w1 + w2.text
                if (phrase.length !in 2..4) continue
                val joint = p1 * w2.probability.toDouble()
                if (joint < CHAIN_MIN_JOINT_PROB) continue
                val dispPhrase = display(phrase)
                val alreadyInBase = dispPhrase in entries
                val lexical = alreadyInBase || AssociationTable.containsWord(phrase)
                if (!lexical) continue
                // 新增派生词组落在前 5 槽之外补全长尾，绝不挤占连续表实打实的前排命中
                val newCap = minOf(p1 * 0.55, tailAnchor * 0.92)
                val boosted = joint * config.phraseChainWeight
                val prev = additions[dispPhrase]
                if (prev == null || boosted > prev.first) {
                    additions[dispPhrase] = boosted to newCap
                }
            }
        }
        for ((phrase, pair) in additions) {
            val (addScore, newCap) = pair
            val existing = entries[phrase]
            if (existing != null) {
                // 已有词获得 2 步链式独立佐证：温和加强但不反超绝对首位
                val bolstered = existing + addScore * 0.40
                entries[phrase] = if (existing < baseMax) minOf(bolstered, baseMax * 0.94) else bolstered
            } else {
                entries[phrase] = minOf(addScore, newCap)
            }
        }
    }

    /**
     * 静态表那一路：强连续表命中时仅保留 ≥2 字精确搭配作为轻量佐证，避免 1 字新闻回退（如「农→产品」）污染对话。
     */
    private fun staticSignal(
        contexts: List<String>,
        display: (String) -> String,
        config: Config,
        weight: Double,
        requireMultiChar: Boolean,
    ): PredictionRanker.Signal? {
        if (!config.useStatic || contexts.isEmpty() || weight <= 0.0 || config.staticWeight <= 0.0) return null
        val entries = LinkedHashMap<String, Double>()
        if (config.cascading) {
            for ((idx, context) in contexts.withIndex()) {
                val simp = HanVariant.toSimplified(context)
                if (requireMultiChar && simp.length < 2) continue
                val ctxFactor = if (idx == 0) 1.0 else 0.55.pow(idx)
                val hits = if (requireMultiChar) {
                    multiCharStaticOnly(simp, limit = 10)
                } else {
                    AssociationTable.candidatesCascading(simp, limit = 16)
                }
                for ((word, rawScore) in hits) {
                    val text = display(word)
                    val score = rawScore * ctxFactor
                    if (score > (entries[text] ?: 0.0)) entries[text] = score
                }
                if (entries.size >= 10) break
            }
        } else {
            AssociationTable.candidates(HanVariant.toSimplified(contexts.first())).forEachIndexed { index, word ->
                val text = display(word)
                val score = 0.5.pow(index)
                if (score > (entries[text] ?: 0.0)) entries[text] = score
            }
        }
        if (entries.isEmpty()) return null
        return PredictionRanker.Signal(
            config.staticWeight * weight,
            entries.map { it.key to it.value },
            PredictionSource.STATIC,
        )
    }

    /** 仅查 4→2 字后缀的静态多字实词搭配（跳过 1 字键与单字虚词，避免新闻/代词噪声污染对话）。 */
    private fun multiCharStaticOnly(simp: String, limit: Int): List<Pair<String, Double>> {
        val len = simp.length
        if (len < 2) return emptyList()
        val scores = LinkedHashMap<String, Double>(limit)
        for (l in minOf(4, len) downTo 2) {
            val sub = simp.substring(len - l)
            if (!AssociationTable.containsWord(sub)) continue
            val cands = AssociationTable.candidates(sub, limit = 6)
            for ((idx, w) in cands.withIndex()) {
                if (w.length < 2) continue
                val s = 0.6.pow(minOf(4, len) - l) * 0.72.pow(idx)
                if (s > (scores[w] ?: 0.0)) scores[w] = s
            }
            if (scores.size >= limit) break
        }
        return scores.entries.sortedByDescending { it.value }.take(limit).map { it.key to it.value }
    }

    /** 熵自适应第 5 路：基础预测分布越不确定（熵越高），跨句话题与实体缓存权重越高。 */
    private fun topicSignal(
        recentContext: String,
        topicCache: SessionTopicCache,
        baseSignals: List<PredictionRanker.Signal>,
        display: (String) -> String,
        config: Config,
    ): PredictionRanker.Signal? {
        if (config.topicWeight <= 0.0) return null
        val raw = topicCache.predictionSignal(recentContext, limit = 8)
        if (raw.isEmpty()) return null
        val entropyNorm = normalizedEntropyOf(baseSignals)
        val adaptiveWeight = config.topicWeight * (0.35 + 0.65 * entropyNorm)
        val entries = raw.map { (word, score) -> display(word) to score }
        return PredictionRanker.Signal(adaptiveWeight, entries, PredictionSource.PERSONAL)
    }

    /** 计算基础信号混合后前 8 项的归一化香农熵 ∈ [0.0, 1.0]。 */
    private fun normalizedEntropyOf(signals: List<PredictionRanker.Signal>): Double {
        if (signals.isEmpty()) return 1.0
        val agg = HashMap<String, Double>(24)
        for (sig in signals) {
            if (sig.weight <= 0.0 || sig.entries.isEmpty()) continue
            val max = sig.entries.maxOfOrNull { it.second } ?: continue
            if (max <= 0.0) continue
            for ((w, s) in sig.entries) {
                if (s > 0.0) agg[w] = (agg[w] ?: 0.0) + sig.weight * s / max
            }
        }
        val top = agg.values.sortedDescending().take(8)
        if (top.size < 2) return 0.2
        val sum = top.sum()
        if (sum <= 0.0) return 1.0
        var h = 0.0
        for (v in top) {
            val p = v / sum
            if (p > 1e-12) h -= p * ln(p)
        }
        val maxH = ln(top.size.toDouble())
        return if (maxH > 0.0) (h / maxH).coerceIn(0.0, 1.0) else 1.0
    }

    private fun safeHasPinyinWord(word: String): Boolean =
        runCatching { PinyinLexicon.hasWord(word) }.getOrDefault(false)

    private const val PERSONAL_DIRICHLET_PRIOR = 3.0
    private const val PERSONAL_CONF_PRIOR = 4.0
    private const val STRONG_FUNC_PROB = 0.16
    private const val DIVERSITY_PROMOTE_RATIO = 0.78
    private const val CHAIN_SEED_LIMIT = 6
    private const val CHAIN_MIN_FIRST_PROB = 0.03
    private const val CHAIN_MIN_JOINT_PROB = 0.012

    /** 单字虚词：当「下一个词」猜出来没有点击价值，只是占位置。 */
    private const val FUNCTION_WORDS = "的了着过是在有和就不都也还只很太更最我你他她它这那哪谁吗呢吧啊呀哦嗯个些么地得之而"

    /** 柔性降权用的单字虚词表（保留「有/不/没/好/我/你/他」等高频实义/人称字不降权，低概率助词/语气词让位于多字实词）。 */
    private const val SOFT_FUNCTION_WORDS = "的了着过是在和就都也还只很太更最这那吗呢吧啊呀哦嗯啦嘛个些么地得之而"

    /** 2026-11 之前的融法：各路算各自的分，同一条词取最大值，且只看第一个上文。 */
    private fun mergeMax(
        contexts: List<String>,
        rime: List<String>,
        personal: Personal?,
        wholeWord: Boolean,
        display: (String) -> String,
        config: Config,
    ): List<Candidate> {
        val scores = LinkedHashMap<String, Double>()
        fun add(word: String, score: Double) {
            if (word.isEmpty()) return
            scores[word] = maxOf(scores[word] ?: 0.0, score)
        }
        if (config.usePersonal && personal != null) {
            for (context in contexts) {
                val total = personal.observations(context)
                if (total <= 0) continue
                val confidence = minOf(1.0, total / config.confidenceEvents.toDouble())
                for ((word, count) in personal.candidateScores(context)) {
                    add(display(word), config.personalWeight * confidence * count / total)
                }
                break
            }
        }
        if (config.useRime) {
            rime.forEachIndexed { index, word -> add(word, config.rimeWeight * 0.5.pow(index)) }
        }
        val continuation = contexts.firstOrNull().orEmpty()
        if (config.useContinuation && continuation.isNotEmpty() && ContinuationTable.available) {
            ContinuationTable.candidates(
                HanVariant.toSimplified(continuation),
                config.continuationLimit,
                wholeWord,
            ).forEach { word ->
                add(display(word.text), config.continuationWeight * word.probability)
            }
        } else if (config.useStatic) {
            for (context in contexts) {
                AssociationTable.candidates(HanVariant.toSimplified(context)).forEachIndexed { index, word ->
                    add(display(word), config.staticWeight * 0.5.pow(index))
                }
            }
        }
        return scores.entries.sortedByDescending { it.value }.take(config.limit).map { Candidate(it.key, it.value) }
    }

    private fun Double.pow(exponent: Int): Double = Math.pow(this, exponent.toDouble())
}
