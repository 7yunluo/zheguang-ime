// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.AssociationTable
import dev.yunluo.zheguang.core.BertVocab
import dev.yunluo.zheguang.core.ContinuationTable
import dev.yunluo.zheguang.core.CoreNative
import dev.yunluo.zheguang.core.HanVariant
import dev.yunluo.zheguang.core.SentenceGuessModels
import dev.yunluo.zheguang.core.Syllables

/**
 * 比较覆盖完整编码的同音候选，补词和原候选共用一次打分。
 *
 * 门控、打分增益、单字多音字护栏、`userLearnedCount` 加权、正反问保护、不通顺长句沉降与表情锚定
 * 已全部统一委托给共享 C++20 核心 `zg::rerankCandidatesWithGateEx`。
 */
object CandidateReranker {

    const val MAX_POOL = 8
    const val MAX_COMPLETIONS = 2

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

    private fun collectCompletions(
        original: String,
        maxCompletions: Int,
        context: String,
        syllables: List<String>,
        dictionary: SentenceLexicon,
        collocationOnly: Boolean,
        useContinuation: Boolean,
        allowed: (String) -> Boolean,
    ): List<String> {
        if (maxCompletions <= 0) return emptyList()
        val added = ArrayList<String>(maxCompletions)
        val simplifiedCtx = HanVariant.toSimplified(context)
        fun add(word: String) {
            if (added.size < maxCompletions && word != original && word !in added && allowed(word)) {
                added.add(word)
            }
        }
        if (useContinuation && ContinuationTable.available) {
            for (entry in ContinuationTable.candidatesCascading(simplifiedCtx, limit = 16, wholeWordOnly = false)) {
                val word = entry.text
                if (word.length == original.length && word.indices.all { dictionary.hasReading(word[it], syllables[it]) }) {
                    add(word)
                }
            }
        }
        if (added.size < maxCompletions) {
            for ((word, _) in AssociationTable.candidatesCascading(simplifiedCtx)) {
                if (word.length == original.length && word.indices.all { dictionary.hasReading(word[it], syllables[it]) }) {
                    add(word)
                }
            }
        }
        if (!collocationOnly && added.size < maxCompletions && original !in dictionary.words) {
            val locked = SentenceGuessScorer.computeProtectedMask(original, wordWeight = dictionary::weightOf)
            val alternatives = syllables.map { dictionary.topChars(Syllables.canonicalFullPinyinSyllable(it)) }
            for (rank in 0 until 6) {
                for (i in original.indices) {
                    if (added.size >= maxCompletions) break
                    val ch = alternatives[i].getOrNull(rank) ?: continue
                    if (locked[i] || ch == original[i]) continue
                    val text = original.replaceRange(i, i + 1, ch.toString())
                    if (original.length == 2 || text in dictionary.words) add(text)
                }
            }
        }
        return added
    }

    /** 保留旧 `List<String>` 重载（内部构造默认证据并走共享 C++20 `CURRENT_MSIME`），确保调用方完全兼容。 */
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
        val normalizedReading = CandidateGate.normalizeSpelling(reading)
        val evidences = words.mapIndexed { idx, w ->
            val sp = CandidateGate.normalizeSpelling(spellingOf(w))
            val isPinned = w in pinned
            CandidateEvidence(
                text = w,
                spelling = sp,
                originalIndex = idx,
                source = if (isPinned) CandidateSource.USER_PINNED else CandidateSource.RIME_LATTICE,
                coversWholeInput = sp == normalizedReading,
                userPinned = isPinned,
            )
        }
        return rankWithEvidence(
            evidences = evidences,
            context = context,
            reading = normalizedReading,
            mode = RerankMode.CURRENT_MSIME,
            dictionary = dictionary,
            allowed = allowed,
            display = display,
            score = score,
        ).words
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

    /** 带统一候选证据、保守门控与结构化 trace 的重排入口（委托共享 C++20 `zg::rerankCandidatesWithGateEx`）。 */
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
        val words = evidences.map { it.text }
        val beforeSources = countSources(evidences)
        val first = evidences.firstOrNull()
        val trustedTop = first != null && first.trustedDictionaryHit &&
            first.coversWholeInput && !first.corrected && !first.completion
        val pinnedTop = first?.userPinned == true

        if (evidences.isEmpty() || mode == RerankMode.BASELINE_RIME || mode == RerankMode.MSIME_OFF) {
            return RerankResult(
                words = words,
                evidences = evidences,
                trace = RerankTrace(
                    rerankKind = "composition",
                    contextChars = context.length,
                    candidateCount = evidences.size,
                    eligibleCount = 0,
                    trustedTop = trustedTop,
                    pinnedTop = pinnedTop,
                    modelCalled = false,
                    modelResult = "skipped",
                    winnerSource = first?.source,
                    winnerOriginalRank = if (first != null) 1 else 0,
                    beforeSources = beforeSources,
                    afterSources = beforeSources,
                ),
            )
        }

        CoreNative.ensureLoaded()
        val normalizedReading = CandidateGate.normalizeSpelling(reading)
        // 为手动构造的 1 字证据补齐分读音权重与上文成词标记，确保单字多音字护栏始终可用
        val enrichedEvidences = enrichSingleCharPolyphoneEvidences(
            evidences = evidences,
            context = context,
            fallbackReading = normalizedReading,
            dictionary = dictionary,
        )
        val packed = CandidateGate.packEvidences(enrichedEvidences)
        val dictSnippet = buildPolarDictSnippet(enrichedEvidences, dictionary)
        val tiered = mode == RerankMode.COORDINATED_V2
        val resolvedCrossReading = allowCrossReading ?: (
            tiered && (
                inputKind == GuessInputKind.NINE_KEY ||
                    fuzzyIds.isNotEmpty() ||
                    rawInput.isNotEmpty() ||
                    enrichedEvidences.any {
                        it.editCost > 0f || it.fuzzyMatched || it.source == CandidateSource.KEYBOARD_LATTICE
                    }
                )
            )

        val extraKeys = extraBoosts.keys.toTypedArray()
        val extraVals = FloatArray(extraKeys.size) { extraBoosts.getValue(extraKeys[it]) }
        val regretKeys = explicitRegretBoosts.keys.toTypedArray()
        val regretVals = FloatArray(regretKeys.size) { explicitRegretBoosts.getValue(regretKeys[it]) }

        val firstText = HanVariant.toSimplified(first!!.text)
        val syllables = if (normalizedReading.isNotEmpty()) normalizedReading.split(PreeditText.SEPARATOR) else emptyList()
        val canBuildCompletions = allowCompletions && dictionary != null && context.isNotEmpty() &&
            firstText.length in 2..6 && syllables.size == firstText.length && syllables.none { it.isEmpty() }
        val completionCb: CoreNative.CompletionCallback? = if (canBuildCompletions) {
            val useContinuation = mode != RerankMode.CURRENT_MSIME
            val wordSet = words.toHashSet()
            CoreNative.CompletionCallback { maxComp, collocationOnly ->
                collectCompletions(
                    original = firstText,
                    maxCompletions = maxComp,
                    context = context,
                    syllables = syllables,
                    dictionary = dictionary,
                    collocationOnly = collocationOnly,
                    useContinuation = useContinuation,
                ) { cand ->
                    allowed(cand) && display(cand) !in wordSet &&
                        (mode == RerankMode.CURRENT_MSIME || CandidateGate.isEligibleText(cand, protectedWords, inVocab))
                }.toTypedArray()
            }
        } else {
            null
        }
        val scoreCb = CoreNative.ScoreCallback { ctx, batch ->
            score(ctx, batch.asList())
        }

        val nativeRes = CoreNative.nativeRerankCandidatesWithGate(
            texts = packed.texts,
            spellings = packed.spellings,
            origIndices = packed.origIndices,
            sourceOrdinals = packed.sourceOrdinals,
            flags = packed.flags,
            dictWeights = packed.dictWeights,
            learnedCounts = packed.learnedCounts,
            editCosts = packed.editCosts,
            readingWeights = packed.readingWeights,
            maxWordWeights = packed.maxWordWeights,
            context = context,
            expectedReading = normalizedReading,
            modeOrdinal = mode.ordinal,
            protectedWords = protectedWords.toTypedArray(),
            inVocabCandidateFlags = CandidateGate.buildInVocabFlags(enrichedEvidences, inVocab),
            dictSnippet = dictSnippet,
            rawInput = rawInput,
            inputKindOrdinal = CandidateGate.inputKindOrdinalOf(inputKind),
            schemaId = CandidateGate.schemaIdOf(doublePinyinScheme),
            fuzzyIds = fuzzyIds.toTypedArray(),
            allowCrossReading = resolvedCrossReading,
            allowZeroContextNBest = allowZeroContextRerank,
            allowLatticeOverTrusted = allowLatticeOverTrusted,
            allowAbbreviation = allowAbbreviation,
            allowCompletions = allowCompletions,
            extraBoostKeys = extraKeys,
            extraBoostVals = extraVals,
            regretBoostKeys = regretKeys,
            regretBoostVals = regretVals,
            scoreCallback = scoreCb,
            completionCallback = completionCb,
        )

        val outEvs = ArrayList<CandidateEvidence>(nativeRes.orderedTexts.size)
        val outWords = ArrayList<String>(nativeRes.orderedTexts.size)
        for (i in nativeRes.orderedTexts.indices) {
            val origIdx = nativeRes.orderedOrigIndices.getOrElse(i) { -1 }
            if (origIdx in evidences.indices) {
                val ev = evidences[origIdx]
                outEvs.add(ev)
                outWords.add(ev.text)
            } else {
                val rawComp = nativeRes.orderedTexts[i]
                val shown = display(rawComp)
                val simp = HanVariant.toSimplified(rawComp)
                outEvs.add(
                    CandidateEvidence(
                        text = shown,
                        spelling = normalizedReading,
                        originalIndex = -1,
                        source = CandidateSource.ASSOCIATION_COMPLETION,
                        coversWholeInput = true,
                        corrected = false,
                        trustedDictionaryHit = false,
                        dictionaryWeight = dictionary?.weightOf(simp) ?: 0L,
                        userPinned = false,
                        userLearned = false,
                        completion = true,
                    ),
                )
                outWords.add(shown)
            }
        }

        val winnerSrc = if (nativeRes.hasWinnerSource) {
            CandidateSource.entries.getOrNull(nativeRes.winnerSourceOrdinal)
        } else {
            outEvs.firstOrNull()?.source
        }
        return RerankResult(
            words = outWords,
            evidences = outEvs,
            trace = RerankTrace(
                rerankKind = "composition",
                contextChars = context.length,
                candidateCount = evidences.size,
                eligibleCount = nativeRes.eligibleCount,
                trustedTop = nativeRes.trustedTop,
                pinnedTop = nativeRes.pinnedTop,
                modelCalled = nativeRes.modelCalled,
                modelResult = nativeRes.modelResult,
                winnerSource = winnerSrc,
                winnerOriginalRank = nativeRes.winnerOriginalRank,
                beforeSources = beforeSources,
                afterSources = countSources(outEvs),
                evidenceMs = 0.0,
                modelMs = nativeRes.modelUs / 1_000.0,
                totalMs = nativeRes.totalUs / 1_000.0,
                trustedTopChanged = nativeRes.trustedTopChanged,
                untrustedOverTrusted = nativeRes.untrustedOverTrusted,
                pinnedChanged = nativeRes.pinnedChanged,
                correctedPromoted = nativeRes.correctedPromoted,
            ),
        )
    }

    private fun enrichSingleCharPolyphoneEvidences(
        evidences: List<CandidateEvidence>,
        context: String,
        fallbackReading: String,
        dictionary: SentenceLexicon?,
    ): List<CandidateEvidence> {
        if (dictionary == null || evidences.isEmpty()) return evidences
        val ctxLast = CandidateGate.extractLastHanChar(context)
        var changed = false
        val out = ArrayList<CandidateEvidence>(evidences.size)
        for (ev in evidences) {
            val simp = HanVariant.toSimplified(ev.text)
            if (simp.length == 1 && BertVocab.isCommonHan(simp[0])) {
                val syl = CandidateGate.normalizeSpelling(ev.spelling).ifEmpty { fallbackReading }
                if (syl.isNotEmpty() && PreeditText.SEPARATOR !in syl) {
                    val maxW = if (ev.maxWordWeight > 0L) ev.maxWordWeight else dictionary.weightOf(simp)
                    val readW = if (ev.maxWordWeight > 0L) ev.readingWeight else dictionary.weightOfReading(simp, syl)
                    val ctxMatch = ev.ctxCompoundReadingMatch ||
                        (ctxLast != null && dictionary.hasWordEndingWithReading("$ctxLast$simp", syl))
                    val effectiveDictWeight = if (ev.dictionaryWeight == maxW && readW != maxW) readW else ev.dictionaryWeight
                    if (maxW != ev.maxWordWeight || readW != ev.readingWeight ||
                        ctxMatch != ev.ctxCompoundReadingMatch || effectiveDictWeight != ev.dictionaryWeight
                    ) {
                        out.add(
                            ev.copy(
                                dictionaryWeight = effectiveDictWeight,
                                readingWeight = readW,
                                maxWordWeight = maxW,
                                ctxCompoundReadingMatch = ctxMatch,
                            ),
                        )
                        changed = true
                        continue
                    }
                }
            }
            out.add(ev)
        }
        return if (changed) out else evidences
    }

    /**
     * 为 C++ `isValidPolarAt` 构造极小临时词典片段（仅含 4+ 字候选正反问所需的 1~2 字子串权重），
     * 避免在 Android 原生堆上重复常驻一份完整大词表。
     */
    private fun buildPolarDictSnippet(
        evidences: List<CandidateEvidence>,
        dictionary: SentenceLexicon?,
    ): String {
        if (dictionary == null || evidences.none { it.text.length >= 4 }) return ""
        val sb = StringBuilder(128)
        // 至少写入一行占位让 C++ localWordSet.loaded() 为真，从而启用词典校验语义
        sb.append("__loaded__\ta\t1\n")
        val added = HashSet<String>(16)
        for (ev in evidences) {
            val simp = HanVariant.toSimplified(ev.text)
            if (simp.length < 4) continue
            for (i in 0 until simp.length - 3) {
                if (simp[i] != simp[i + 2]) continue
                if (simp[i + 1] == '不' && i + 4 < simp.length && simp[i + 3] == '得') {
                    val tail1 = simp[i + 4].toString()
                    if (added.add(tail1)) {
                        val w = dictionary.weightOf(tail1)
                        if (w > 0L) sb.append(tail1).append("\ta\t").append(w).append('\n')
                    }
                }
                if (simp[i + 1] == '不' || simp[i + 1] == '没') {
                    val pair = simp.substring(i + 2, i + 4)
                    if (added.add(pair)) {
                        val w = dictionary.weightOf(pair)
                        if (w > 0L) sb.append(pair).append("\ta a\t").append(w).append('\n')
                    }
                }
            }
        }
        return sb.toString()
    }
}
