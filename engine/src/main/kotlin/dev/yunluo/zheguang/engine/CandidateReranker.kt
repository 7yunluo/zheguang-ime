// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.AssociationTable
import dev.yunluo.zheguang.core.BertVocab
import dev.yunluo.zheguang.core.ContinuationTable
import dev.yunluo.zheguang.core.HanVariant
import dev.yunluo.zheguang.core.SentenceGuessModels
import dev.yunluo.zheguang.core.Syllables

/** 比较覆盖完整编码的同音候选，补词和原候选共用一次打分。 */
object CandidateReranker {

    const val MAX_POOL = 8
    const val MAX_COMPLETIONS = 2
    private const val TIE_EPSILON = 1e-4f
    private const val EDIT_COST_PENALTY = 1.6f
    private const val FUZZY_MATCH_PENALTY = 0.35f
    private const val LATTICE_OVER_TRUSTED_MIN_GAIN = 2.2f
    private const val EDIT_OVER_TRUSTED_MIN_GAIN = 2.2f
    private const val ZERO_CONTEXT_NBEST_LEAD = 1.1f

    data class RerankResult(
        val words: List<String>,
        val evidences: List<CandidateEvidence>,
        val trace: RerankTrace,
    )

    private fun countSources(evidences: List<CandidateEvidence>): Map<CandidateSource, Int> {
        if (evidences.isEmpty()) return emptyMap()
        val map = LinkedHashMap<CandidateSource, Int>()
        for (ev in evidences) {
            map[ev.source] = (map[ev.source] ?: 0) + 1
        }
        return map
    }

    private fun appendCompletions(
        texts: MutableList<String>,
        limit: Int,
        context: String,
        syllables: List<String>,
        dictionary: SentenceLexicon,
        allowed: (String) -> Boolean,
    ) {
        val original = texts.first()
        fun add(word: String) {
            if (texts.size < limit && word !in texts && allowed(word)) texts.add(word)
        }
        for ((word, _) in AssociationTable.candidatesCascading(HanVariant.toSimplified(context))) {
            if (word.length == original.length && word.indices.all { dictionary.hasReading(word[it], syllables[it]) }) {
                add(word)
            }
        }
        if (texts.size >= limit || original in dictionary.words) return
        val locked = SentenceGuessScorer.computeProtectedMask(original, wordWeight = dictionary::weightOf)
        val alternatives = syllables.map { dictionary.topChars(Syllables.canonicalFullPinyinSyllable(it)) }
        // 按词频逐轮取字。三字以上要求完整组合能在词库中查到。
        for (rank in 0 until 6) {
            for (i in original.indices) {
                if (texts.size >= limit) return
                val ch = alternatives[i].getOrNull(rank) ?: continue
                if (locked[i] || ch == original[i]) continue
                val text = original.replaceRange(i, i + 1, ch.toString())
                if (original.length == 2 || text in dictionary.words) add(text)
            }
        }
    }

    /** 阶段 D 补词策略：仅在受控条件下加入，最多 [MAX_COMPLETIONS] 条。`collocationOnly = true` 时仅查连续/搭配表，不做单字替换。 */
    private fun appendCoordinatedCompletions(
        texts: MutableList<String>,
        completionLimit: Int,
        context: String,
        syllables: List<String>,
        dictionary: SentenceLexicon,
        collocationOnly: Boolean = false,
        allowed: (String) -> Boolean,
    ): Int {
        if (completionLimit <= 0) return 0
        val original = texts.first()
        val startSize = texts.size
        val targetMax = startSize + completionLimit
        val simplifiedCtx = HanVariant.toSimplified(context)
        fun add(word: String) {
            if (texts.size < targetMax && word !in texts && allowed(word)) texts.add(word)
        }
        if (ContinuationTable.available) {
            for (entry in ContinuationTable.candidatesCascading(simplifiedCtx, limit = 16, wholeWordOnly = false)) {
                val word = entry.text
                if (word.length == original.length && word.indices.all { dictionary.hasReading(word[it], syllables[it]) }) {
                    add(word)
                }
            }
        }
        if (texts.size < targetMax) {
            for ((word, _) in AssociationTable.candidatesCascading(simplifiedCtx)) {
                if (word.length == original.length && word.indices.all { dictionary.hasReading(word[it], syllables[it]) }) {
                    add(word)
                }
            }
        }
        if (!collocationOnly && texts.size < targetMax && original !in dictionary.words) {
            val locked = SentenceGuessScorer.computeProtectedMask(original, wordWeight = dictionary::weightOf)
            val alternatives = syllables.map { dictionary.topChars(Syllables.canonicalFullPinyinSyllable(it)) }
            for (rank in 0 until 6) {
                for (i in original.indices) {
                    if (texts.size >= targetMax) break
                    val ch = alternatives[i].getOrNull(rank) ?: continue
                    if (locked[i] || ch == original[i]) continue
                    val text = original.replaceRange(i, i + 1, ch.toString())
                    if (original.length == 2 || text in dictionary.words) add(text)
                }
            }
        }
        return texts.size - startSize
    }

    /** 保留旧 `List<String>` 重载（内部构造默认证据），确保调用方与回退路径完全兼容。 */
    fun rank(
        words: List<String>,
        context: String,
        pinned: Set<String>,
        reading: String,
        spellingOf: (String) -> String,
        dictionary: SentenceLexicon? = null,
        allowed: (String) -> Boolean = { true },
        display: (String) -> String = { it },
        score: (String, List<String>) -> FloatArray?,
    ): List<String> {
        if (words.isEmpty() || reading.isEmpty()) return words
        val length = words.first().length
        if (length !in 1..SentenceGuessModels.MAX_CANDIDATE_CHARS ||
            (length < 3 && context.isEmpty()) || words.first() in pinned
        ) return words

        val limit = (64 / length).coerceIn(2, MAX_POOL)
        val slots = ArrayList<Int>(limit)
        val texts = ArrayList<String>(limit)
        for (i in 0 until minOf(24, words.size)) {
            val word = words[i]
            if (word in pinned) break
            if (word.length != length || !word.all(BertVocab::isCommonHan) || spellingOf(word) != reading) {
                if (i == 0) return words
                continue
            }
            slots.add(i)
            texts.add(HanVariant.toSimplified(word))
            if (slots.size == limit) break
        }
        if (dictionary != null && context.isNotEmpty() && pinned.isEmpty() && length in 2..6 && slots.size < limit) {
            val syllables = reading.split(PreeditText.SEPARATOR)
            if (syllables.size == length && syllables.none { it.isEmpty() }) {
                appendCompletions(texts, limit, context, syllables, dictionary) {
                    allowed(it) && display(it) !in words
                }
            }
        }
        if (texts.size < 2) return words
        val scores = score(context, texts) ?: return words
        if (scores.size != texts.size || scores.any { !it.isFinite() }) return words
        if (texts.size > slots.size) {
            val best = (slots.size until texts.size).maxBy { scores[it] }
            val original = slots.indices.maxOf { scores[it] }
            if (scores[best] >= -6.5f && (scores[best] - original) * length > 2f) {
                return listOf(display(texts[best])) + words
            }
        }
        // 分数始终按原候选下标读取，只移动同音项。换首选后保留原首选作备选。
        val order = IntArray(slots.size) { it }
        val positions = if (context.isEmpty()) 1 else minOf(3, slots.size - 1)
        var changed = false
        for (pos in 0 until positions) {
            var best = pos
            var lead = if (context.isEmpty()) 1.6f else 0.65f
            val penalty = if (pos == 0 && context.isNotEmpty()) 0.25f else 0.35f
            for (i in pos + 1 until slots.size) {
                val distance = if (pos == 0 && length == 1) minOf(i, 4) else i - pos
                val gain = (scores[order[i]] - scores[order[pos]]) * length - penalty * distance
                if (gain > lead) {
                    lead = gain
                    best = i
                }
            }
            if (best == pos) continue
            val winner = order[best]
            for (i in best downTo pos + 1) order[i] = order[i - 1]
            order[pos] = winner
            changed = true
            if (pos == 0) break
        }
        if (!changed) return words
        val result = words.toMutableList()
        for (i in slots.indices) result[slots[i]] = words[slots[order[i]]]
        // 候选栏可能已经附上一个表情，词条换位后让表情跟着它的原词。
        val emoji = words.indexOfFirst(CandidateOrder::isEmoji)
        if (emoji > 0 && emoji - 1 in slots) {
            val anchor = words[emoji - 1]
            val value = result.removeAt(emoji)
            result.add(result.indexOf(anchor) + 1, value)
        }
        return result
    }

    /** 便捷重载：返回重排后的候选文本列表。 */
    fun rank(
        evidences: List<CandidateEvidence>,
        context: String,
        reading: String,
        mode: RerankMode = RerankMode.COORDINATED_V1,
        dictionary: SentenceLexicon? = null,
        protectedWords: Set<String> = emptySet(),
        inVocab: ((Char) -> Boolean)? = null,
        allowed: (String) -> Boolean = { true },
        display: (String) -> String = { it },
        rawInput: String = "",
        inputKind: GuessInputKind = GuessInputKind.FULL_PINYIN,
        doublePinyinScheme: DoublePinyinScheme = DoublePinyinScheme.XIAOHE,
        fuzzyIds: Set<String> = emptySet(),
        allowCrossReading: Boolean? = null,
        allowZeroContextRerank: Boolean = false,
        allowLatticeOverTrusted: Boolean = false,
        allowAbbreviation: Boolean = false,
        allowCompletions: Boolean = true,
        extraBoosts: Map<String, Float> = emptyMap(),
        explicitRegretBoosts: Map<String, Float> = emptyMap(),
        score: (String, List<String>) -> FloatArray?,
    ): List<String> = rankWithEvidence(
        evidences = evidences,
        context = context,
        reading = reading,
        mode = mode,
        dictionary = dictionary,
        protectedWords = protectedWords,
        inVocab = inVocab,
        allowed = allowed,
        display = display,
        rawInput = rawInput,
        inputKind = inputKind,
        doublePinyinScheme = doublePinyinScheme,
        fuzzyIds = fuzzyIds,
        allowCrossReading = allowCrossReading,
        allowZeroContextRerank = allowZeroContextRerank,
        allowLatticeOverTrusted = allowLatticeOverTrusted,
        allowAbbreviation = allowAbbreviation,
        allowCompletions = allowCompletions,
        extraBoosts = extraBoosts,
        explicitRegretBoosts = explicitRegretBoosts,
        score = score,
    ).words

    /** 带统一候选证据、保守门控与结构化 trace 的重排入口。 */
    fun rankWithEvidence(
        evidences: List<CandidateEvidence>,
        context: String,
        reading: String,
        mode: RerankMode = RerankMode.COORDINATED_V1,
        dictionary: SentenceLexicon? = null,
        protectedWords: Set<String> = emptySet(),
        inVocab: ((Char) -> Boolean)? = null,
        allowed: (String) -> Boolean = { true },
        display: (String) -> String = { it },
        rawInput: String = "",
        inputKind: GuessInputKind = GuessInputKind.FULL_PINYIN,
        doublePinyinScheme: DoublePinyinScheme = DoublePinyinScheme.XIAOHE,
        fuzzyIds: Set<String> = emptySet(),
        allowCrossReading: Boolean? = null,
        allowZeroContextRerank: Boolean = false,
        allowLatticeOverTrusted: Boolean = false,
        allowAbbreviation: Boolean = false,
        allowCompletions: Boolean = true,
        extraBoosts: Map<String, Float> = emptyMap(),
        explicitRegretBoosts: Map<String, Float> = emptyMap(),
        score: (String, List<String>) -> FloatArray?,
    ): RerankResult {
        val totalStartNs = System.nanoTime()
        val words = evidences.map { it.text }
        val beforeSources = countSources(evidences)
        val first = evidences.firstOrNull()
        val trustedTop = first != null && first.trustedDictionaryHit &&
            first.coversWholeInput && !first.corrected && !first.completion
        val pinnedTop = first?.userPinned == true

        fun unchanged(
            eligibleCount: Int,
            modelCalled: Boolean,
            modelResult: String,
            modelNs: Long = 0L,
        ): RerankResult = RerankResult(
            words = words,
            evidences = evidences,
            trace = RerankTrace(
                rerankKind = "composition",
                contextChars = context.length,
                candidateCount = evidences.size,
                eligibleCount = eligibleCount,
                trustedTop = trustedTop,
                pinnedTop = pinnedTop,
                modelCalled = modelCalled,
                modelResult = modelResult,
                winnerSource = first?.source,
                winnerOriginalRank = if (first != null) 1 else 0,
                beforeSources = beforeSources,
                afterSources = beforeSources,
                evidenceMs = 0.0,
                modelMs = modelNs / 1_000_000.0,
                totalMs = (System.nanoTime() - totalStartNs) / 1_000_000.0,
            ),
        )

        if (evidences.isEmpty() || mode == RerankMode.BASELINE_RIME || mode == RerankMode.MSIME_OFF) {
            return unchanged(eligibleCount = 0, modelCalled = false, modelResult = "skipped")
        }

        if (mode == RerankMode.CURRENT_MSIME) {
            val normalizedReading = CandidateGate.normalizeSpelling(reading)
            if (normalizedReading.isEmpty()) {
                return unchanged(eligibleCount = 0, modelCalled = false, modelResult = "skipped")
            }
            val length = first!!.text.length
            if (length !in 1..SentenceGuessModels.MAX_CANDIDATE_CHARS ||
                (length < 3 && context.isEmpty()) || pinnedTop
            ) {
                return unchanged(eligibleCount = 0, modelCalled = false, modelResult = "skipped")
            }
            val limit = (64 / length).coerceIn(2, MAX_POOL)
            val slots = ArrayList<Int>(limit)
            val texts = ArrayList<String>(limit)
            for (i in 0 until minOf(24, evidences.size)) {
                val ev = evidences[i]
                if (ev.userPinned) break
                if (ev.text.length != length || !ev.text.all(BertVocab::isCommonHan) ||
                    ev.source == CandidateSource.QUICK_PHRASE ||
                    CandidateGate.normalizeSpelling(ev.spelling) != normalizedReading
                ) {
                    if (i == 0) return unchanged(eligibleCount = 0, modelCalled = false, modelResult = "skipped")
                    continue
                }
                slots.add(i)
                texts.add(HanVariant.toSimplified(ev.text))
                if (slots.size == limit) break
            }
            val anyPinned = evidences.any { it.userPinned }
            val allowComp = allowCompletions && dictionary != null && context.isNotEmpty() && !anyPinned &&
                length in 2..6 && slots.size < limit
            if (allowComp) {
                val syllables = normalizedReading.split(PreeditText.SEPARATOR)
                if (syllables.size == length && syllables.none { it.isEmpty() }) {
                    appendCompletions(texts, limit, context, syllables, dictionary) {
                        allowed(it) && display(it) !in words
                    }
                }
            }
            if (texts.size < 2) {
                return unchanged(eligibleCount = slots.size, modelCalled = false, modelResult = "skipped")
            }
            val modelStart = System.nanoTime()
            val scores = score(context, texts)
            val modelNs = System.nanoTime() - modelStart
            if (scores == null) {
                return unchanged(eligibleCount = slots.size, modelCalled = true, modelResult = "timeout", modelNs = modelNs)
            }
            if (scores.size != texts.size || scores.any { !it.isFinite() }) {
                return unchanged(eligibleCount = slots.size, modelCalled = true, modelResult = "invalid", modelNs = modelNs)
            }
            if (texts.size > slots.size) {
                val best = (slots.size until texts.size).maxBy { scores[it] }
                val original = slots.indices.maxOf { scores[it] }
                if (scores[best] >= -6.5f && (scores[best] - original) * length > 2f) {
                    val insertedText = display(texts[best])
                    val insertedEv = CandidateEvidence(
                        text = insertedText,
                        spelling = normalizedReading,
                        originalIndex = -1,
                        source = CandidateSource.ASSOCIATION_COMPLETION,
                        coversWholeInput = true,
                        corrected = false,
                        trustedDictionaryHit = false,
                        dictionaryWeight = dictionary?.weightOf(texts[best]) ?: 0L,
                        userPinned = false,
                        userLearned = false,
                        completion = true,
                    )
                    val outEvs = listOf(insertedEv) + evidences
                    return RerankResult(
                        words = listOf(insertedText) + words,
                        evidences = outEvs,
                        trace = RerankTrace(
                            rerankKind = "composition",
                            contextChars = context.length,
                            candidateCount = evidences.size,
                            eligibleCount = slots.size,
                            trustedTop = trustedTop,
                            pinnedTop = pinnedTop,
                            modelCalled = true,
                            modelResult = "promoted",
                            winnerSource = CandidateSource.ASSOCIATION_COMPLETION,
                            winnerOriginalRank = 0,
                            beforeSources = beforeSources,
                            afterSources = countSources(outEvs),
                            modelMs = modelNs / 1_000_000.0,
                            totalMs = (System.nanoTime() - totalStartNs) / 1_000_000.0,
                            trustedTopChanged = trustedTop,
                            pinnedChanged = pinnedTop,
                        ),
                    )
                }
            }
            val order = IntArray(slots.size) { it }
            val positions = if (context.isEmpty()) 1 else minOf(3, slots.size - 1)
            var changed = false
            for (pos in 0 until positions) {
                var best = pos
                var lead = if (context.isEmpty()) 1.6f else 0.65f
                val penalty = if (pos == 0 && context.isNotEmpty()) 0.25f else 0.35f
                for (i in pos + 1 until slots.size) {
                    val distance = if (pos == 0 && length == 1) minOf(i, 4) else i - pos
                    val gain = (scores[order[i]] - scores[order[pos]]) * length - penalty * distance
                    if (gain > lead) {
                        lead = gain
                        best = i
                    }
                }
                if (best == pos) continue
                val winner = order[best]
                for (i in best downTo pos + 1) order[i] = order[i - 1]
                order[pos] = winner
                changed = true
                if (pos == 0) break
            }
            if (!changed) {
                return unchanged(eligibleCount = slots.size, modelCalled = true, modelResult = "kept", modelNs = modelNs)
            }
            return buildSwappedResult(
                evidences = evidences,
                slots = slots,
                order = order,
                contextChars = context.length,
                trustedTop = trustedTop,
                pinnedTop = pinnedTop,
                beforeSources = beforeSources,
                modelNs = modelNs,
                totalStartNs = totalStartNs,
            )
        }

        // COORDINATED_V1 / COORDINATED_V2
        val tiered = mode == RerankMode.COORDINATED_V2
        val resolvedCrossReading = allowCrossReading ?: (
            tiered && (
                inputKind == GuessInputKind.NINE_KEY ||
                    fuzzyIds.isNotEmpty() ||
                    rawInput.isNotEmpty() ||
                    evidences.any {
                        it.editCost > 0f || it.fuzzyMatched || it.source == CandidateSource.KEYBOARD_LATTICE
                    }
                )
            )
        val decision = CandidateGate.shouldRerank(
            evidences = evidences,
            context = context,
            expectedReading = reading,
            protectedWords = protectedWords,
            inVocab = inVocab,
            maxPool = MAX_POOL,
            tieredMode = tiered,
            rawInput = rawInput,
            inputKind = inputKind,
            doublePinyinScheme = doublePinyinScheme,
            fuzzyIds = fuzzyIds,
            allowCrossReading = resolvedCrossReading,
            allowZeroContextRerank = allowZeroContextRerank,
            allowLatticeOverTrusted = allowLatticeOverTrusted,
            allowAbbreviation = allowAbbreviation,
        )
        val slots = decision.eligibleIndices
        if (!decision.shouldCallModel || slots.isEmpty()) {
            return unchanged(eligibleCount = slots.size, modelCalled = false, modelResult = "skipped")
        }
        val length = first!!.text.length
        val normalizedReading = CandidateGate.normalizeSpelling(reading)
        val texts = ArrayList<String>(slots.size + MAX_COMPLETIONS)
        for (idx in slots) {
            texts.add(HanVariant.toSimplified(evidences[idx].text))
        }
        var addedCompletions = 0
        if (allowCompletions && decision.allowCompletions && dictionary != null && length in 2..6 &&
            slots.size < MAX_POOL && normalizedReading.isNotEmpty()
        ) {
            val syllables = normalizedReading.split(PreeditText.SEPARATOR)
            if (syllables.size == length && syllables.none { it.isEmpty() }) {
                val cap = minOf(MAX_COMPLETIONS, MAX_POOL - slots.size)
                addedCompletions = appendCoordinatedCompletions(
                    texts = texts,
                    completionLimit = cap,
                    context = context,
                    syllables = syllables,
                    dictionary = dictionary,
                    collocationOnly = decision.collocationOnlyCompletions,
                ) { word ->
                    allowed(word) && display(word) !in words && CandidateGate.isEligibleText(word, protectedWords, inVocab)
                }
            }
        }
        val movableCount = if (decision.lockTopSlot) maxOf(0, slots.size - 1) else slots.size
        if (texts.size < 2 || (decision.lockTopSlot && movableCount < 2 && addedCompletions == 0)) {
            return unchanged(eligibleCount = slots.size, modelCalled = false, modelResult = "skipped")
        }

        val modelStart = System.nanoTime()
        val scores = score(context, texts)
        val modelNs = System.nanoTime() - modelStart
        if (scores == null) {
            return unchanged(eligibleCount = slots.size, modelCalled = true, modelResult = "timeout", modelNs = modelNs)
        }
        if (scores.size != texts.size || scores.any { !it.isFinite() }) {
            return unchanged(eligibleCount = slots.size, modelCalled = true, modelResult = "invalid", modelNs = modelNs)
        }

        // 补词晋升：v1 仅在无任何可信精确命中时允许；v2 对高置信搭配补词放宽到更严阈值 (-5.5 / 2.8)
        val allowCompPromotion = when {
            addedCompletions == 0 -> false
            !decision.hasTrustedExactHit && !decision.lockTopSlot -> true
            tiered && decision.collocationOnlyCompletions && !pinnedTop &&
                first.source != CandidateSource.QUICK_PHRASE -> true
            else -> false
        }
        if (allowCompPromotion) {
            val best = (slots.size until texts.size).maxBy { scores[it] }
            val original = slots.indices.maxOf { scores[it] }
            val minBestScore = if (decision.collocationOnlyCompletions) -5.5f else -6.5f
            val minDeltaGain = if (decision.collocationOnlyCompletions) 2.8f else 2.0f
            if (scores[best] >= minBestScore && (scores[best] - original) * length > minDeltaGain) {
                val insertedText = display(texts[best])
                val insertedEv = CandidateEvidence(
                    text = insertedText,
                    spelling = normalizedReading,
                    originalIndex = -1,
                    source = CandidateSource.ASSOCIATION_COMPLETION,
                    coversWholeInput = true,
                    corrected = false,
                    trustedDictionaryHit = false,
                    dictionaryWeight = dictionary?.weightOf(texts[best]) ?: 0L,
                    userPinned = false,
                    userLearned = false,
                    completion = true,
                )
                val outEvs = listOf(insertedEv) + evidences
                return RerankResult(
                    words = listOf(insertedText) + words,
                    evidences = outEvs,
                    trace = RerankTrace(
                        rerankKind = "composition",
                        contextChars = context.length,
                        candidateCount = evidences.size,
                        eligibleCount = slots.size,
                        trustedTop = trustedTop,
                        pinnedTop = pinnedTop,
                        modelCalled = true,
                        modelResult = "promoted",
                        winnerSource = CandidateSource.ASSOCIATION_COMPLETION,
                        winnerOriginalRank = 0,
                        beforeSources = beforeSources,
                        afterSources = countSources(outEvs),
                        modelMs = modelNs / 1_000_000.0,
                        totalMs = (System.nanoTime() - totalStartNs) / 1_000_000.0,
                        trustedTopChanged = trustedTop,
                    ),
                )
            }
        }

        val zeroContextNBest = allowZeroContextRerank && context.isEmpty() && length >= 4 && !trustedTop
        val topIsPolar = !evidences[slots[0]].corrected && evidences[slots[0]].coversWholeInput &&
            length >= 4 && findPolarSpan(HanVariant.toSimplified(evidences[slots[0]].text), dictionary) >= 0
        val order = IntArray(slots.size) { it }
        val startPos = if (decision.lockTopSlot) 1 else 0
        val maxPos = if (context.isEmpty() && !zeroContextNBest) 1 else minOf(3, slots.size - 1)
        var changed = false
        for (pos in startPos until maxPos) {
            val topEv = evidences[slots[order[pos]]]
            val topExtra = extraBoostOf(extraBoosts, topEv.text)
            val topRegret = extraBoostOf(explicitRegretBoosts, topEv.text)
            var best = pos
            var lead = when {
                zeroContextNBest -> if (pos == 0) (if (length >= 5) 0.85f else ZERO_CONTEXT_NBEST_LEAD) else 0.45f
                context.isEmpty() -> if (tiered) 1.8f else 1.6f
                tiered && pos == 0 && trustedTop && context.length == 1 -> 1.05f
                else -> 0.65f
            }
            val penalty = if (pos == 0 && context.isNotEmpty()) 0.25f else 0.35f
            for (i in pos + 1 until slots.size) {
                val candEv = evidences[slots[order[i]]]
                val regretDelta = extraBoostOf(explicitRegretBoosts, candEv.text) - topRegret
                val isScoredEditChallenge = tiered && decision.crossReadingEnabled &&
                    (candEv.corrected || candEv.source == CandidateSource.KEYBOARD_LATTICE) &&
                    candEv.editCost > 0f
                val scoreDiff = scores[order[i]] - scores[order[pos]]
                // 规则 5：无显式 editCost 的纠错候选在存在可信精确命中时禁止抢首位；
                // 且 4+ 字无纠错完整整句只有在整句纠错带来显著字均困惑度降幅（>= 0.48 nat/字）时才放行，
                // 严防「连接处 / 买一份 / 三十分钟」误劫持，同时保留真实长句错字（如「谢谢你的帮助 / 我一会儿发给你」）
                if (pos == 0 && candEv.corrected) {
                    if (decision.hasTrustedExactHit && !isScoredEditChallenge) continue
                    if (!topEv.corrected && topEv.coversWholeInput && length >= 4 &&
                        !candEv.trustedDictionaryHit && !isScoredEditChallenge &&
                        (topIsPolar || scoreDiff < 0.48f)
                    ) {
                        continue
                    }
                }
                // 保护经结构精修/精确命中成形的 A不AB / A没AB / A不A得B 首位（无论有无左上下文），
                // 避免书面 LM 把合法正反问翻回非词典碰撞碎片（如 去不去小 / 面部免费 / 西部希望 / 开不开是），
                // 同时放行同为合法正反问的备选（含同一正反问的长句）、可信词典词、用户词与强显式退格纠偏。
                if (pos == 0 && topIsPolar &&
                    !candEv.trustedDictionaryHit && !candEv.userLearned &&
                    !candEv.userPinned && regretDelta < 1.5f
                ) {
                    val candSimp = HanVariant.toSimplified(candEv.text)
                    if (findPolarSpan(candSimp, dictionary) < 0) {
                        continue
                    }
                }
                // 保护用户学习词：非学习候选不得把已前移到次选位的学习词或词典外自造首选顶下去
                if (topEv.userLearned && !candEv.userLearned && regretDelta < 1.5f &&
                    (pos > 0 || !topEv.trustedDictionaryHit)
                ) {
                    continue
                }
                // v2 分级保护：可信词典首位默认不被非可信组句抢占，除非满足 3+ 字高置信多词 RIME_LATTICE 或显式 editCost 挑战条件
                val isLatticeOverTrusted = tiered && pos == 0 && trustedTop && !candEv.trustedDictionaryHit &&
                    decision.allowLatticeChallenge && candEv.source == CandidateSource.RIME_LATTICE && !candEv.corrected
                if (tiered && pos == 0 && trustedTop && !candEv.trustedDictionaryHit &&
                    !isLatticeOverTrusted && !isScoredEditChallenge && regretDelta < 1.5f
                ) {
                    continue
                }
                val distance = if (pos == 0 && length == 1) minOf(i, 4) else i - pos
                val candExtra = extraBoostOf(extraBoosts, candEv.text)
                val editDelta = (candEv.editCost - topEv.editCost) * EDIT_COST_PENALTY
                val fuzzyDelta = (if (candEv.fuzzyMatched) FUZZY_MATCH_PENALTY else 0f) -
                    (if (topEv.fuzzyMatched) FUZZY_MATCH_PENALTY else 0f)
                var gain = scoreDiff * length + (candExtra - topExtra) + regretDelta -
                    penalty * distance - editDelta - fuzzyDelta
                if (candEv.corrected && !topEv.corrected && candEv.editCost <= 0f) {
                    gain -= if (pos == 0 && topEv.coversWholeInput && length >= 4) 2.0f else 0.85f
                }
                if (tiered && pos == 0 && trustedTop && candEv.trustedDictionaryHit) {
                    if (topEv.dictionaryWeight > 0L && candEv.dictionaryWeight > 0L) {
                        val logRatio = kotlin.math.ln(
                            (topEv.dictionaryWeight + 10.0) / (candEv.dictionaryWeight + 10.0),
                        ).coerceIn(-1.5, 4.0)
                        gain -= (logRatio * 0.12).toFloat()
                    }
                    val learnedAdj = (if (topEv.userLearned) 0.35f else 0f) -
                        (if (candEv.userLearned) 0.25f else 0f)
                    gain -= learnedAdj
                }
                val requiredLead = when {
                    isLatticeOverTrusted -> maxOf(lead, LATTICE_OVER_TRUSTED_MIN_GAIN)
                    isScoredEditChallenge && pos == 0 && decision.hasTrustedExactHit ->
                        maxOf(lead, EDIT_OVER_TRUSTED_MIN_GAIN)
                    else -> lead
                }
                if (gain > requiredLead) {
                    lead = gain
                    best = i
                } else if (kotlin.math.abs(gain - lead) <= TIE_EPSILON && best != pos && gain >= requiredLead) {
                    // 规则 10：同分稳定排序（学习词 > 词库权重 > 原始下标）
                    if (isTiePreferred(candEv, evidences[slots[order[best]]])) {
                        best = i
                    }
                }
            }
            if (best == pos) continue
            val winner = order[best]
            for (i in best downTo pos + 1) order[i] = order[i - 1]
            order[pos] = winner
            changed = true
            if (pos == 0 && !zeroContextNBest) break
        }
        val baseResult = if (!changed) {
            unchanged(eligibleCount = slots.size, modelCalled = true, modelResult = "kept", modelNs = modelNs)
        } else {
            buildSwappedResult(
                evidences = evidences,
                slots = slots,
                order = order,
                contextChars = context.length,
                trustedTop = trustedTop,
                pinnedTop = pinnedTop,
                beforeSources = beforeSources,
                modelNs = modelNs,
                totalStartNs = totalStartNs,
            )
        }
        return demoteImplausibleSentences(
            base = baseResult,
            origEvidences = evidences,
            slots = slots,
            scores = scores,
            tiered = tiered,
            length = length,
            dictionary = dictionary,
            totalStartNs = totalStartNs,
        )
    }

    private fun isBuCollisionTail(ch: Char): Boolean =
        ch == '部' || ch == '步' || ch == '补' || ch == '布' || ch == '捕' || ch == '埠'

    private fun isValidPolarAt(text: String, i: Int, dictionary: SentenceLexicon?): Boolean {
        if (i + 3 >= text.length || text[i] != text[i + 2]) return false
        if (text[i + 1] == '不' && i + 4 < text.length && text[i + 3] == '得') {
            return dictionary == null || dictionary.weightOf(text[i + 4].toString()) >= 500L
        }
        if ((text[i + 1] == '不' || text[i + 1] == '没') && text[i + 3] != '的') {
            return dictionary == null || dictionary.weightOf(text.substring(i + 2, i + 4)) >= 200L
        }
        return false
    }

    private fun findPolarSpan(text: String, dictionary: SentenceLexicon?): Int {
        if (text.length < 4) return -1
        for (i in 0 until text.length - 3) {
            if (isValidPolarAt(text, i, dictionary)) return i
        }
        return -1
    }

    private fun isPolarNoiseSibling(
        topSimp: String,
        topPolarStart: Int,
        candSimp: String,
        dictionary: SentenceLexicon?,
    ): Boolean {
        if (topPolarStart < 0 || candSimp.length != topSimp.length) return false
        if (topPolarStart + 3 >= candSimp.length || isValidPolarAt(candSimp, topPolarStart, dictionary)) {
            return false
        }
        val topMid = topSimp[topPolarStart + 1]
        val candMid = candSimp[topPolarStart + 1]
        if (topMid == '不' && isBuCollisionTail(candMid)) {
            return true
        }
        if (candMid == topMid) {
            val mismatchHead = candSimp[topPolarStart] != candSimp[topPolarStart + 2]
            val wrongDe = topMid == '不' && topPolarStart + 4 < topSimp.length &&
                topSimp[topPolarStart + 3] == '得' && candSimp[topPolarStart + 3] == '的'
            return dictionary != null || mismatchHead || wrongDe
        }
        return false
    }

    /**
     * 清除候选栏前排不通顺的整句噪声（与桌面端 `candidate_gate.cpp` 对齐）：
     * 在 4+ 字整句且存在更短前缀词时，把明显不通顺的非词典组句碎片（如「想喝认贴贴 / 餐补参与 / 祥和人贴贴」）、
     * 合法正反问首位后的碰撞/残尾碎片（如「面部免费 / 西部希望 / 退步退货 / 开不开是 / 去不去小」）
     * 及干净整句后的低置信纠错异音碎片沉降到前 8 个前缀词之后，立刻露出可点选的前缀词。
     */
    private fun demoteImplausibleSentences(
        base: RerankResult,
        origEvidences: List<CandidateEvidence>,
        slots: List<Int>,
        scores: FloatArray,
        tiered: Boolean,
        length: Int,
        dictionary: SentenceLexicon?,
        totalStartNs: Long,
    ): RerankResult {
        val outEvs = base.evidences
        if (!tiered || length < 4 || slots.size < 2) {
            return base
        }
        // 按原槽位文本映射得分，防止 buildSwappedResult 移动表情后导致下标偏移
        val scoreByText = HashMap<String, Float>(slots.size * 2)
        for (k in slots.indices) {
            scoreByText.putIfAbsent(origEvidences[slots[k]].text, scores[k])
        }
        val activeSlots = ArrayList<Int>(slots.size)
        for (i in outEvs.indices) {
            if (activeSlots.size >= slots.size) break
            val t = outEvs[i].text
            if (CandidateOrder.isEmoji(t)) continue
            if (t in scoreByText) activeSlots.add(i)
        }
        if (activeSlots.size < 2) return base
        val blockEnd = activeSlots.last()
        if (blockEnd + 1 >= outEvs.size) return base
        var hasShorterPrefix = false
        for (i in blockEnd + 1 until outEvs.size) {
            if (!outEvs[i].coversWholeInput && !CandidateOrder.isEmoji(outEvs[i].text)) {
                hasShorterPrefix = true
                break
            }
        }
        if (!hasShorterPrefix) return base

        val topEv = outEvs[activeSlots[0]]
        val topSimp = HanVariant.toSimplified(topEv.text)
        val finalTopPolarStart = if (!topEv.corrected && topEv.coversWholeInput && topSimp.length >= 4) {
            findPolarSpan(topSimp, dictionary)
        } else {
            -1
        }
        val finalTopIsPolar = finalTopPolarStart >= 0
        val topScore = scoreByText[topEv.text] ?: return base
        val topTotal = topScore * topEv.text.length
        val demoteMask = BooleanArray(outEvs.size)
        var anyDemoted = false
        for (k in 1 until activeSlots.size) {
            val idx = activeSlots[k]
            val ev = outEvs[idx]
            if (ev.trustedDictionaryHit || ev.userPinned || ev.userLearned ||
                ev.source == CandidateSource.QUICK_PHRASE ||
                ev.source == CandidateSource.ASSOCIATION_COMPLETION
            ) {
                continue
            }
            val candLen = ev.text.length
            if (candLen == 0) continue
            val candScore = scoreByText[ev.text] ?: continue
            val candTotal = candScore * candLen
            val gap = topTotal - candTotal
            val avgGap = gap / candLen
            val implausible = (gap >= 3.5f && avgGap >= 0.45f) ||
                (gap >= 3.2f && avgGap >= 0.75f) ||
                gap >= 8.5f
            val noisyCorr = !topEv.corrected && ev.corrected &&
                (finalTopIsPolar || gap >= -2.5f || (-gap / candLen) < 0.48f)
            val polarNoise = finalTopIsPolar && !ev.corrected &&
                isPolarNoiseSibling(topSimp, finalTopPolarStart, HanVariant.toSimplified(ev.text), dictionary)
            if (implausible || noisyCorr || polarNoise) {
                demoteMask[idx] = true
                if (idx + 1 < outEvs.size && CandidateOrder.isEmoji(outEvs[idx + 1].text)) {
                    demoteMask[idx + 1] = true
                }
                anyDemoted = true
            }
        }
        if (!anyDemoted) return base

        val kept = ArrayList<CandidateEvidence>(outEvs.size)
        val demoted = ArrayList<CandidateEvidence>(slots.size)
        var prefixesAfterBlock = 0
        var inserted = false
        for (i in outEvs.indices) {
            if (demoteMask[i]) {
                demoted.add(outEvs[i])
                continue
            }
            if (!inserted && i > blockEnd &&
                !outEvs[i].coversWholeInput && !CandidateOrder.isEmoji(outEvs[i].text)
            ) {
                prefixesAfterBlock++
            }
            kept.add(outEvs[i])
            if (!inserted && prefixesAfterBlock >= 8) {
                val nextIsEmoji = i + 1 < outEvs.size && !demoteMask[i + 1] &&
                    CandidateOrder.isEmoji(outEvs[i + 1].text)
                if (!nextIsEmoji) {
                    kept.addAll(demoted)
                    demoted.clear()
                    inserted = true
                }
            }
        }
        if (!inserted && demoted.isNotEmpty()) {
            kept.addAll(demoted)
        }
        val nextResult = if (base.trace.modelResult == "kept") "reordered" else base.trace.modelResult
        return RerankResult(
            words = kept.map { it.text },
            evidences = kept,
            trace = base.trace.copy(
                modelResult = nextResult,
                afterSources = countSources(kept),
                totalMs = (System.nanoTime() - totalStartNs) / 1_000_000.0,
            ),
        )
    }

    private fun extraBoostOf(extraBoosts: Map<String, Float>, text: String): Float {
        if (extraBoosts.isEmpty()) return 0f
        extraBoosts[text]?.let { if (it.isFinite()) return it }
        val simplified = HanVariant.toSimplified(text)
        if (simplified != text) {
            extraBoosts[simplified]?.let { if (it.isFinite()) return it }
        }
        return 0f
    }

    private fun isTiePreferred(candidate: CandidateEvidence, incumbent: CandidateEvidence): Boolean {
        if (candidate.userLearned != incumbent.userLearned) return candidate.userLearned
        if (candidate.dictionaryWeight != incumbent.dictionaryWeight) {
            return candidate.dictionaryWeight > incumbent.dictionaryWeight
        }
        return candidate.originalIndex in 0 until incumbent.originalIndex
    }

    private fun buildSwappedResult(
        evidences: List<CandidateEvidence>,
        slots: List<Int>,
        order: IntArray,
        contextChars: Int,
        trustedTop: Boolean,
        pinnedTop: Boolean,
        beforeSources: Map<CandidateSource, Int>,
        modelNs: Long,
        totalStartNs: Long,
    ): RerankResult {
        val outEvs = evidences.toMutableList()
        for (i in slots.indices) {
            outEvs[slots[i]] = evidences[slots[order[i]]]
        }
        val emojiIdx = evidences.indexOfFirst { CandidateOrder.isEmoji(it.text) }
        if (emojiIdx > 0 && (emojiIdx - 1) in slots) {
            val anchorText = evidences[emojiIdx - 1].text
            val emojiEv = outEvs.removeAt(emojiIdx)
            val newAnchor = outEvs.indexOfFirst { it.text == anchorText }
            if (newAnchor >= 0) {
                outEvs.add(newAnchor + 1, emojiEv)
            } else {
                outEvs.add(minOf(emojiIdx, outEvs.size), emojiEv)
            }
        }
        val newTop = outEvs.first()
        val oldTop = evidences.first()
        val promoted = newTop.text != oldTop.text
        val winnerOriginalIdx = evidences.indexOfFirst { it.text == newTop.text }
        val pinnedChanged = evidences.indices.any { evidences[it].userPinned && outEvs[it].text != evidences[it].text }
        return RerankResult(
            words = outEvs.map { it.text },
            evidences = outEvs,
            trace = RerankTrace(
                rerankKind = "composition",
                contextChars = contextChars,
                candidateCount = evidences.size,
                eligibleCount = slots.size,
                trustedTop = trustedTop,
                pinnedTop = pinnedTop,
                modelCalled = true,
                modelResult = if (promoted) "promoted" else "reordered",
                winnerSource = newTop.source,
                winnerOriginalRank = if (winnerOriginalIdx >= 0) winnerOriginalIdx + 1 else 0,
                beforeSources = beforeSources,
                afterSources = countSources(outEvs),
                modelMs = modelNs / 1_000_000.0,
                totalMs = (System.nanoTime() - totalStartNs) / 1_000_000.0,
                trustedTopChanged = trustedTop && promoted,
                untrustedOverTrusted = trustedTop && promoted && !newTop.trustedDictionaryHit && !newTop.completion,
                pinnedChanged = pinnedChanged,
                correctedPromoted = promoted && newTop.corrected,
            ),
        )
    }
}
