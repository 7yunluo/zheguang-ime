// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import dev.yunluo.zheguang.core.PredictionRanker.Candidate

/**
 * 中文联想的整链路：几路上文各查一遍表，各路信号按自己的最高分归一后加权相加。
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
        val personalWeight: Double = 0.85,
        val rimeWeight: Double = 0.50,
        val continuationWeight: Double = 2.2,
        val staticWeight: Double = 0.15,
        val confidenceEvents: Int = 3,
        val limit: Int = 20,
        val continuationLimit: Int = 24,
        /** 只回退到 1 个字的连续表行时最多取几条（0 表示不另外限制）。 */
        val singleCharLimit: Int = 14,
        /** 旧口径：各路取最大值、只用第一个上文。只用来量收益，不跟着改。 */
        val maxFusion: Boolean = false,
        /**
         * 几路上文并进同一路一起查。默认关掉：本会话那串、上一个词、输入框里的那段互相包含，
         * 并成一路只是重复计数，实测比「按次序取第一个查得到词的」低 0.5 个点。
         */
        val allContexts: Boolean = false,
        /** 每路上文各算一路信号、按 [contextDecay] 逐路降权；关掉时把几路上文并进同一路。 */
        val perContextSignals: Boolean = false,
        val contextDecay: Double = 1.0,
        /** 联想行里不带出单字虚词（的 / 就 / 都…）：用户不会点它们，占了位置还不如留空。 */
        val dropFunctionWords: Boolean = false,
        /** 虚词柔性降权系数（< 1.0 时让多字实词优先排前，强搭配与用户点过的虚词豁免）。 */
        val functionWordFactor: Double = 1.0,
        /** 开启级联后缀回退与连续表置信度校准。 */
        val cascading: Boolean = true,
        val usePersonal: Boolean = true,
        val useRime: Boolean = true,
        val useContinuation: Boolean = true,
        val useStatic: Boolean = true,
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
     */
    fun merge(
        contexts: List<String>,
        rime: List<String>,
        personal: Personal?,
        wholeWord: Boolean,
        display: (String) -> String = { it },
        adjust: ((String) -> Double)? = null,
        config: Config = Config(),
    ): List<String> = mergeScored(contexts, rime, personal, wholeWord, display, adjust, config).map { it.word }

    /** 保留各路融合后的分差、来源分层计数与个人词软保护标记。 */
    data class PredictionFusionResult(
        val candidates: List<Candidate>,
        val sourceCounts: Map<PredictionSource, Int>,
    )

    fun mergeScored(
        contexts: List<String>,
        rime: List<String>,
        personal: Personal?,
        wholeWord: Boolean,
        display: (String) -> String = { it },
        adjust: ((String) -> Double)? = null,
        config: Config = Config(),
    ): List<Candidate> = mergeDetailed(contexts, rime, personal, wholeWord, display, adjust, config).candidates

    /** 融合候选并输出每一路的贡献计数，供评测与诊断 trace 使用。 */
    fun mergeDetailed(
        contexts: List<String>,
        rime: List<String>,
        personal: Personal?,
        wholeWord: Boolean,
        display: (String) -> String = { it },
        adjust: ((String) -> Double)? = null,
        config: Config = Config(),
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
        val signals = if (!config.allContexts) {
            // 几路上文互相包含，并进同一路只会重复计数：级联模式下仅在首路上文稀疏或弱置信时按衰减补入次路上文
            val personalSig = if (config.cascading) {
                personalSignal(usable, personal, display, config, 1.0)
            } else {
                usable.firstNotNullOfOrNull { personalSignal(listOf(it), personal, display, config, 1.0) }
            }
            val continuationSig = if (config.cascading) {
                continuationSignal(usable, wholeWord, display, config, 1.0)
            } else {
                usable.firstNotNullOfOrNull {
                    continuationSignal(listOf(it), wholeWord, display, config, 1.0)
                }
            }
            listOfNotNull(
                personalSig,
                rimeSignal(rime, config),
                continuationSig,
                staticSignal(usable, display, config, 1.0),
            )
        } else {
            listOfNotNull(
                personalSignal(usable, personal, display, config, 1.0),
                rimeSignal(rime, config),
                continuationSignal(usable, wholeWord, display, config, 1.0),
                staticSignal(usable, display, config, 1.0),
            )
        }
        val sourceCounts = countSignalSources(signals)
        val ranked = limitSingleCharContext(rank(signals, config, adjust), usable, config)
        return PredictionFusionResult(ranked, sourceCounts)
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
        for ((index, context) in contexts.withIndex()) {
            val decay = config.contextDecay.pow(index)
            personalSignal(listOf(context), personal, display, config, decay)?.let(signals::add)
        }
        rimeSignal(rime, config)?.let(signals::add)
        for ((index, context) in contexts.withIndex()) {
            val decay = config.contextDecay.pow(index)
            continuationSignal(listOf(context), wholeWord, display, config, decay)?.let(signals::add)
            staticSignal(listOf(context), display, config, decay)?.let(signals::add)
        }
        return rank(signals, config, adjust)
    }

    /** 单字上文（光标前只有一个字）多半只能靠 1 字回退行，整行噪声大，最后只留几条。 */
    private fun limitSingleCharContext(ranked: List<Candidate>, contexts: List<String>, config: Config): List<Candidate> {
        if (config.singleCharLimit <= 0) return ranked
        if (contexts.firstOrNull()?.length != 1) return ranked
        return if (ranked.size > config.singleCharLimit) ranked.take(config.singleCharLimit) else ranked
    }

    /** 排序；开了虚词过滤时先把单字虚词从各路里剔掉，好让后面的词顶上来。 */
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
        } else if (config.functionWordFactor in 0.001..0.999) {
            signals.map { signal ->
                PredictionRanker.Signal(
                    signal.weight,
                    signal.entries.map { (word, score) ->
                        val isSoftFunc = word.length == 1 && word[0] in SOFT_FUNCTION_WORDS
                        val userClicked = adjust != null && adjust(word) > 1.02
                        // 强对话接续（如「谢谢 → 你」「怎么 → 了」，原始概率 ≥ 0.30）或用户曾主动点过的虚词不降权
                        if (isSoftFunc && !userClicked && score < 0.30) {
                            word to (score * config.functionWordFactor)
                        } else {
                            word to score
                        }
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

    /** 自学习那一路：几个上文各查一遍，同一个词取最高的那次。 */
    private fun personalSignal(
        contexts: List<String>,
        personal: Personal?,
        display: (String) -> String,
        config: Config,
        weight: Double,
    ): PredictionRanker.Signal? {
        if (personal == null || !config.usePersonal || contexts.isEmpty() || weight <= 0.0) return null
        val entries = LinkedHashMap<String, Double>()
        var confidence = 0.0
        for ((idx, context) in contexts.withIndex()) {
            val total = personal.observations(context)
            if (total <= 0) continue
            val ctxDecay = if (config.cascading && !config.allContexts && idx > 0) 0.6.pow(idx) else 1.0
            confidence = maxOf(confidence, minOf(1.0, total / config.confidenceEvents.toDouble()) * ctxDecay)
            val cascaded = if (config.cascading) personal.cascadingScores(context, config.limit) else null
            if (cascaded != null) {
                for ((word, prob) in cascaded) {
                    val text = display(word)
                    val score = prob * ctxDecay
                    if (score > (entries[text] ?: 0.0)) entries[text] = score
                }
            } else {
                for ((word, count) in personal.candidateScores(context)) {
                    val text = display(word)
                    val score = (count.toDouble() / total) * ctxDecay
                    if (score > (entries[text] ?: 0.0)) entries[text] = score
                }
            }
            if (config.cascading && !config.allContexts && entries.size >= config.limit / 2) break
        }
        if (entries.isEmpty()) return null
        // 一条上文接过许多不同的词时，按最大值归一会把很小的概率放大到满权重。
        // 保留高频固定搭配的优势，分散的历史仅作为辅助。
        val concentration = ((entries.values.maxOrNull() ?: 0.0) / 0.4).coerceIn(0.2, 1.0)
        return PredictionRanker.Signal(
            config.personalWeight * confidence * concentration * weight,
            entries.map { it.key to it.value },
            PredictionSource.PERSONAL,
        )
    }

    /** rime 预测段那一路：按引擎名次折算。 */
    private fun rimeSignal(rime: List<String>, config: Config): PredictionRanker.Signal? {
        if (!config.useRime || rime.isEmpty()) return null
        return PredictionRanker.Signal(
            config.rimeWeight,
            rime.mapIndexed { index, word -> word to 0.5.pow(index) },
            PredictionSource.RIME,
        )
    }

    /** 连续表那一路：按末尾几个字的条件概率。 */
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
                // 句首只能取完整上文。刚上屏的短词和会话后缀已经包含在整句回退里。
                val primary = contexts.first()
                val full = contexts.filter { it.endsWith(primary) }.maxBy { it.length }
                val sources = if (config.allContexts) contexts else listOf(full)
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
                if (entries.isNotEmpty()) {
                    val peak = entries.values.max()
                    // 置信度校准：弱匹配行（首词概率仅 3%–5%）降低归一化放大权重，防止噪声压过词组固定搭配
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
     * 静态表那一路：老词表按名次给的 top-3 常用搭配。
     *
     * 静态表与连续表并行参与融合，补充连续表裁剪掉的搭配。
     */
    private fun staticSignal(
        contexts: List<String>,
        display: (String) -> String,
        config: Config,
        weight: Double,
    ): PredictionRanker.Signal? {
        if (!config.useStatic || contexts.isEmpty() || weight <= 0.0) return null
        val entries = LinkedHashMap<String, Double>()
        if (config.cascading) {
            for ((idx, context) in contexts.withIndex()) {
                val ctxFactor = if (idx == 0) 1.0 else 0.6.pow(idx)
                for ((word, rawScore) in AssociationTable.candidatesCascading(HanVariant.toSimplified(context), limit = 16)) {
                    val text = display(word)
                    val score = rawScore * ctxFactor
                    if (score > (entries[text] ?: 0.0)) entries[text] = score
                }
                if (entries.size >= 16) break
            }
        } else {
            // 静态表是简体，繁体模式下的上文先归一再去查，命中的词再换回繁体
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

    /** 单字虚词：当「下一个词」猜出来没有点击价值，只是占位置。 */
    private const val FUNCTION_WORDS = "的了着过是在有和就不都也还只很太更最我你他她它这那哪谁吗呢吧啊呀哦嗯个些么地得之而"

    /** 柔性降权用的单字虚词表（保留「有/不/没/好」等实义高频应答字不降权，低概率助词/连词让位于多字实词）。 */
    private const val SOFT_FUNCTION_WORDS = "的了着过是在和就都也还只很太更最这那吗呢吧啊呀哦嗯个些么地得之而"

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
