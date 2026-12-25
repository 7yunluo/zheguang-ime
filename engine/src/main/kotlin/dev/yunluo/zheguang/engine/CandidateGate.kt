// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.BertVocab
import dev.yunluo.zheguang.core.ContextualRegret
import dev.yunluo.zheguang.core.FuzzyPinyinRules
import dev.yunluo.zheguang.core.FuzzyReadings
import dev.yunluo.zheguang.core.HanVariant
import dev.yunluo.zheguang.core.SentenceGuessModels

/** 候选重排纯门控函数集合：覆盖判断、可信词典命中判定、证据装配与重排准入决策。 */
object CandidateGate {

    /** 3 字及以上高权专名/高频整词的默认硬锁阈值（如 50000 权重的专名）；显式放开时仍允许高置信组句翻盘。 */
    const val HIGH_WEIGHT_PROPER_NOUN_LOCK = 10_000L

    data class GateDecision(
        val shouldCallModel: Boolean,
        val lockTopSlot: Boolean,
        val allowCompletions: Boolean,
        val eligibleIndices: List<Int>,
        val trustedTop: Boolean,
        val pinnedTop: Boolean,
        val hasTrustedExactHit: Boolean,
        val reason: String,
        val hardLockTop: Boolean = lockTopSlot,
        val collocationOnlyCompletions: Boolean = false,
        val allowLatticeChallenge: Boolean = false,
        val crossReadingEnabled: Boolean = false,
    )

    /** 将 Rime/用户词拼音规整为小写、音节以 [PreeditText.SEPARATOR] 分隔的形式。 */
    fun normalizeSpelling(spelling: String): String {
        if (spelling.isEmpty()) return ""
        val separator = PreeditText.SEPARATOR[0]
        var fastOk = true
        var prevSep = true
        for (i in spelling.indices) {
            val c = spelling[i]
            if (c in 'a'..'z') {
                prevSep = false
            } else if (c == separator && !prevSep) {
                prevSep = true
            } else {
                fastOk = false
                break
            }
        }
        if (fastOk && !prevSep) return spelling
        val builder = StringBuilder(spelling.length)
        for (i in spelling.indices) {
            val lower = spelling[i].lowercaseChar()
            val mapped = if (lower == ' ' || lower == '\'') separator else lower
            if (mapped !in 'a'..'z' && mapped != separator) continue
            if (mapped == separator && (builder.isEmpty() || builder[builder.length - 1] == separator)) continue
            builder.append(mapped)
        }
        while (builder.isNotEmpty() && builder[builder.length - 1] == separator) {
            builder.setLength(builder.length - 1)
        }
        return builder.toString()
    }

    /** 清洗原始输入串（去除分隔符，微软双拼保留 `;`）。 */
    fun cleanRawInput(
        rawInput: String,
        inputKind: GuessInputKind,
        doublePinyinScheme: DoublePinyinScheme = DoublePinyinScheme.XIAOHE,
    ): String {
        if (rawInput.isEmpty()) return ""
        val keepSemi = inputKind == GuessInputKind.DOUBLE_PINYIN &&
            doublePinyinScheme == DoublePinyinScheme.MICROSOFT
        val sb = StringBuilder(rawInput.length)
        for (ch in rawInput) {
            when (inputKind) {
                GuessInputKind.NINE_KEY -> if (ch in '0'..'9') sb.append(ch)
                else -> {
                    val lower = ch.lowercaseChar()
                    if (lower in 'a'..'z' || (keepSemi && lower == ';')) sb.append(lower)
                }
            }
        }
        return sb.toString()
    }

    /**
     * 判断候选是否完整覆盖当前输入编码：严格基于候选真实拼写和原始输入编码，不使用字数近似。
     *
     * 支持全拼精确、全拼/双拼简拼首字母（[allowAbbreviation]）、开启模糊音等价读法（[fuzzyIds]）、
     * 九键同数字串及显式纠错覆盖。
     */
    fun coversWholeInput(
        candidateText: String,
        spelling: String,
        rawInput: String,
        inputKind: GuessInputKind,
        doublePinyinScheme: DoublePinyinScheme = DoublePinyinScheme.XIAOHE,
        corrected: Boolean = false,
        correctedConsumedKeys: Int = -1,
        correctedSourceCode: String = "",
        fuzzyIds: Set<String> = emptySet(),
        allowAbbreviation: Boolean = false,
    ): Boolean {
        if (candidateText.isEmpty()) return false
        val cleanRaw = cleanRawInput(rawInput, inputKind, doublePinyinScheme)
        if (cleanRaw.isEmpty()) return false
        val normalized = normalizeSpelling(spelling)
        if (normalized.isEmpty()) return false
        val syllables = normalized.split(PreeditText.SEPARATOR)
        if (syllables.isEmpty() || syllables.any { it.isEmpty() }) return false
        if (candidateText.length != syllables.size) return false
        val encoded = when (inputKind) {
            GuessInputKind.NINE_KEY -> UserWordCode.nineDigits(syllables)
            GuessInputKind.FULL_PINYIN -> UserWordCode.full(syllables)
            GuessInputKind.DOUBLE_PINYIN -> DoublePinyin.encode(syllables, doublePinyinScheme)
            GuessInputKind.OTHER -> return false
        }
        if (encoded.isEmpty()) return false
        if (corrected) {
            return when {
                correctedConsumedKeys > 0 -> correctedConsumedKeys == cleanRaw.length
                correctedSourceCode.isNotEmpty() ->
                    encoded == cleanRawInput(correctedSourceCode, inputKind, doublePinyinScheme)
                else -> encoded == cleanRaw
            }
        }
        if (encoded == cleanRaw) return true
        val activeFuzzy = if (fuzzyIds.isEmpty()) emptySet() else FuzzyPinyinRules.normalize(fuzzyIds)
        if (activeFuzzy.isEmpty() && !allowAbbreviation) return false
        return when (inputKind) {
            GuessInputKind.FULL_PINYIN -> matchesFullPinyinInput(
                cleanRaw = cleanRaw,
                syllables = syllables,
                activeFuzzy = activeFuzzy,
                allowAbbreviation = allowAbbreviation,
            )
            GuessInputKind.DOUBLE_PINYIN -> matchesDoublePinyinInput(
                cleanRaw = cleanRaw,
                syllables = syllables,
                scheme = doublePinyinScheme,
                activeFuzzy = activeFuzzy,
                allowAbbreviation = allowAbbreviation,
            )
            GuessInputKind.NINE_KEY -> activeFuzzy.isNotEmpty() && matchesNineKeyFuzzy(
                cleanRaw = cleanRaw,
                syllables = syllables,
                activeFuzzy = activeFuzzy,
            )
            GuessInputKind.OTHER -> false
        }
    }

    /**
     * 跨读音输入等价门控：判断候选是否与当前输入在同输入编码下等价竞争，
     * 覆盖 (a) 精确全拼同音、(b) 简拼首字母、(c) 激活模糊音等价读法、(d) 九键同数字多读音、
     * 以及 (e) 携带显式 [CandidateEvidence.editCost] 的纠错/滑行候选。
     */
    fun matchesInputEquivalence(
        ev: CandidateEvidence,
        normalizedExpected: String,
        rawInput: String = "",
        inputKind: GuessInputKind = GuessInputKind.FULL_PINYIN,
        doublePinyinScheme: DoublePinyinScheme = DoublePinyinScheme.XIAOHE,
        fuzzyIds: Set<String> = emptySet(),
        allowCrossReading: Boolean = false,
        allowAbbreviation: Boolean = false,
    ): Boolean {
        val candSpelling = normalizeSpelling(ev.spelling)
        if (normalizedExpected.isNotEmpty() && candSpelling == normalizedExpected) return true
        if (!allowCrossReading) return false

        // (e) 携带显式 editCost 的纠错/滑行候选（已通过整串覆盖检查）
        if ((ev.corrected || ev.source == CandidateSource.KEYBOARD_LATTICE || ev.editCost > 0f) &&
            ev.coversWholeInput
        ) {
            return true
        }
        // (c) 模糊音等价读法
        if (ev.fuzzyMatched && ev.coversWholeInput) return true
        if (fuzzyIds.isNotEmpty() && normalizedExpected.isNotEmpty() && candSpelling.isNotEmpty()) {
            if (FuzzyReadings.spellingsRelated(candSpelling, normalizedExpected, fuzzyIds, PreeditText.SEPARATOR[0])) {
                return true
            }
        }
        // (a/b/c/d) 给定原始输入编码时直接按统一输入等价校验（全拼简拼、双拼简拼、模糊音、九键同数字）
        if (rawInput.isNotEmpty()) {
            if (candSpelling.isEmpty()) return ev.coversWholeInput
            return coversWholeInput(
                candidateText = ev.text,
                spelling = candSpelling,
                rawInput = rawInput,
                inputKind = inputKind,
                doublePinyinScheme = doublePinyinScheme,
                corrected = ev.corrected,
                fuzzyIds = fuzzyIds,
                allowAbbreviation = allowAbbreviation,
            )
        }
        // 未传入 rawInput 时的九键同数字 / 简拼首字母回退判定
        if (candSpelling.isEmpty() || normalizedExpected.isEmpty()) return false
        val candSyllables = candSpelling.split(PreeditText.SEPARATOR)
        val expSyllables = normalizedExpected.split(PreeditText.SEPARATOR)
        if (candSyllables.size != expSyllables.size) return false
        if (inputKind == GuessInputKind.NINE_KEY) {
            val candDigits = UserWordCode.nineDigits(candSyllables)
            val expDigits = UserWordCode.nineDigits(expSyllables)
            if (candDigits.isNotEmpty() && candDigits == expDigits) return true
        }
        if (allowAbbreviation) {
            val sameInitials = candSyllables.indices.all { i ->
                candSyllables[i].isNotEmpty() && expSyllables[i].isNotEmpty() &&
                    candSyllables[i][0] == expSyllables[i][0]
            }
            if (sameInitials) return true
        }
        return false
    }

    /** 可信词典命中：完整覆盖输入、未经纠错、非补词且命中词典。 */
    fun isTrustedDictionaryHit(
        text: String,
        coversWholeInput: Boolean,
        corrected: Boolean,
        completion: Boolean,
        dictionaryExists: Boolean,
        dictionaryWeight: Long = 0L,
    ): Boolean {
        if (text.isEmpty() || !coversWholeInput || corrected || completion) return false
        return dictionaryExists || dictionaryWeight > 0L
    }

    /** 基于 [SentenceLexicon] 判定可信词典命中（自动转简体查表）。 */
    fun isTrustedDictionaryHit(
        text: String,
        coversWholeInput: Boolean,
        corrected: Boolean,
        completion: Boolean,
        dictionary: SentenceLexicon?,
    ): Boolean {
        if (dictionary == null || text.isEmpty() || !coversWholeInput || corrected || completion) {
            return false
        }
        val simplified = HanVariant.toSimplified(text)
        return simplified in dictionary.words || dictionary.weightOf(simplified) > 0L
    }

    /** 文本是否允许送入 MSIME：非空、长度合法、非拉丁/表情、全为常见汉字、非受保护词、无词表外字符。 */
    fun isEligibleText(
        text: String,
        protectedWords: Set<String> = emptySet(),
        inVocab: ((Char) -> Boolean)? = null,
    ): Boolean {
        if (text.isEmpty() || text.length !in 1..SentenceGuessModels.MAX_CANDIDATE_CHARS) return false
        if (CandidateOrder.isEmoji(text) || MixedCandidates.isLatin(text)) return false
        if (text in protectedWords) return false
        val simplified = HanVariant.toSimplified(text)
        if (simplified in protectedWords) return false
        for (i in simplified.indices) {
            val ch = simplified[i]
            if (!BertVocab.isCommonHan(ch)) return false
            if (inVocab != null && !inVocab(ch)) return false
        }
        return true
    }

    /** 根据候选证据与门控规则，计算是否调用 MSIME、是否锁定首位及是否允许补词。 */
    fun shouldRerank(
        evidences: List<CandidateEvidence>,
        context: String,
        expectedReading: String,
        protectedWords: Set<String> = emptySet(),
        inVocab: ((Char) -> Boolean)? = null,
        maxPool: Int = 8,
        tieredMode: Boolean = false,
        rawInput: String = "",
        inputKind: GuessInputKind = GuessInputKind.FULL_PINYIN,
        doublePinyinScheme: DoublePinyinScheme = DoublePinyinScheme.XIAOHE,
        fuzzyIds: Set<String> = emptySet(),
        allowCrossReading: Boolean = tieredMode && (
            inputKind == GuessInputKind.NINE_KEY ||
                fuzzyIds.isNotEmpty() ||
                rawInput.isNotEmpty() ||
                evidences.any {
                    it.editCost > 0f || it.fuzzyMatched || it.source == CandidateSource.KEYBOARD_LATTICE
                }
            ),
        allowZeroContextRerank: Boolean = false,
        allowLatticeOverTrusted: Boolean = false,
        allowAbbreviation: Boolean = false,
    ): GateDecision {
        if (evidences.isEmpty()) {
            return GateDecision(false, false, false, emptyList(), false, false, false, "empty")
        }
        val first = evidences.first()
        val pinnedTop = first.userPinned
        val trustedTop = first.trustedDictionaryHit && first.coversWholeInput && !first.corrected && !first.completion
        val normalizedExpected = normalizeSpelling(expectedReading)
        val hasTrustedExactHit = evidences.any {
            it.trustedDictionaryHit && it.coversWholeInput && !it.corrected && !it.completion
        }
        val topEligible = first.coversWholeInput &&
            first.source != CandidateSource.QUICK_PHRASE &&
            !first.userPinned &&
            isEligibleText(first.text, protectedWords, inVocab)
        val length = first.text.length
        if (length !in 1..SentenceGuessModels.MAX_CANDIDATE_CHARS) {
            return GateDecision(false, pinnedTop || trustedTop, false, emptyList(), trustedTop, pinnedTop, hasTrustedExactHit, "length")
        }
        if (length < 3 && context.isEmpty()) {
            return GateDecision(false, pinnedTop || trustedTop, false, emptyList(), trustedTop, pinnedTop, hasTrustedExactHit, "short_no_context")
        }
        if (pinnedTop) {
            return GateDecision(false, true, false, emptyList(), trustedTop, true, hasTrustedExactHit, "pinned_top")
        }
        if (first.source == CandidateSource.QUICK_PHRASE) {
            return GateDecision(false, true, false, emptyList(), trustedTop, false, hasTrustedExactHit, "quick_phrase_top")
        }
        if (!first.coversWholeInput) {
            return GateDecision(false, false, false, emptyList(), trustedTop, false, hasTrustedExactHit, "top_not_whole_input")
        }
        if (!topEligible) {
            return GateDecision(false, false, false, emptyList(), trustedTop, false, hasTrustedExactHit, "top_ineligible")
        }
        if (normalizedExpected.isEmpty() && !(allowCrossReading && rawInput.isNotEmpty())) {
            return GateDecision(false, trustedTop, false, emptyList(), trustedTop, false, hasTrustedExactHit, "missing_reading")
        }
        val effectiveLimit = minOf(maxPool.coerceAtLeast(2), (64 / length).coerceIn(2, 8))
        val eligible = ArrayList<Int>(effectiveLimit)
        val scanLimit = minOf(24, evidences.size)
        for (i in 0 until scanLimit) {
            val ev = evidences[i]
            if (ev.userPinned) break
            if (!ev.coversWholeInput || ev.source == CandidateSource.QUICK_PHRASE) continue
            if (ev.text.length != length) continue
            if (!matchesInputEquivalence(
                    ev = ev,
                    normalizedExpected = normalizedExpected,
                    rawInput = rawInput,
                    inputKind = inputKind,
                    doublePinyinScheme = doublePinyinScheme,
                    fuzzyIds = fuzzyIds,
                    allowCrossReading = allowCrossReading,
                    allowAbbreviation = allowAbbreviation,
                )
            ) {
                continue
            }
            if (!isEligibleText(ev.text, protectedWords, inVocab)) continue
            eligible.add(i)
            if (eligible.size >= effectiveLimit) break
        }
        val isProtectedTop = first.text in protectedWords || HanVariant.toSimplified(first.text) in protectedWords
        val hasOtherTrusted = if (eligible.size > 1) {
            eligible.subList(1, eligible.size).any { idx ->
                val ev = evidences[idx]
                ev.trustedDictionaryHit && ev.coversWholeInput && !ev.corrected && !ev.completion
            }
        } else {
            false
        }
        val hasOtherStrongTrusted = if (eligible.size > 1) {
            eligible.subList(1, eligible.size).any { idx ->
                val ev = evidences[idx]
                ev.trustedDictionaryHit && ev.coversWholeInput && !ev.corrected &&
                    !ev.completion && ev.dictionaryWeight >= 300L
            }
        } else {
            false
        }
        val hasLatticeChallenger = if (eligible.size > 1) {
            eligible.subList(1, eligible.size).any { idx ->
                val ev = evidences[idx]
                ev.source == CandidateSource.RIME_LATTICE && !ev.corrected && ev.coversWholeInput
            }
        } else {
            false
        }
        val hasScoredEditChallenger = if (allowCrossReading && eligible.size > 1) {
            eligible.subList(1, eligible.size).any { idx ->
                val ev = evidences[idx]
                (ev.corrected || ev.source == CandidateSource.KEYBOARD_LATTICE) && ev.editCost > 0f
            }
        } else {
            false
        }
        val allowLatticeChallenge = tieredMode &&
            length >= 3 &&
            trustedTop &&
            !pinnedTop &&
            first.source != CandidateSource.QUICK_PHRASE &&
            !isProtectedTop &&
            hasLatticeChallenger &&
            (allowLatticeOverTrusted || first.dictionaryWeight < HIGH_WEIGHT_PROPER_NOUN_LOCK)
        val strongUniqueLong = length >= 3 && trustedTop && first.dictionaryWeight >= 300L && !hasOtherStrongTrusted
        val lockTopSlot: Boolean
        val allowCompletions: Boolean
        val collocationOnly: Boolean
        if (!tieredMode) {
            lockTopSlot = trustedTop
            allowCompletions = !hasTrustedExactHit && !trustedTop && !pinnedTop &&
                !first.corrected && context.isNotEmpty() && length in 2..6
            collocationOnly = false
        } else {
            val uniqueTrusted = trustedTop && !hasOtherTrusted
            val hardLocked = pinnedTop || first.source == CandidateSource.QUICK_PHRASE || isProtectedTop
            lockTopSlot = hardLocked ||
                (!allowLatticeChallenge && !hasScoredEditChallenger && (uniqueTrusted || strongUniqueLong))
            val canTryComp = !pinnedTop && first.source != CandidateSource.QUICK_PHRASE &&
                !first.corrected && !isProtectedTop && context.isNotEmpty() && length in 2..6
            if (!canTryComp) {
                allowCompletions = false
                collocationOnly = false
            } else if (!hasTrustedExactHit) {
                allowCompletions = true
                collocationOnly = false
            } else if (!(length >= 3 && trustedTop && first.dictionaryWeight >= 300L)) {
                allowCompletions = true
                collocationOnly = true
            } else {
                allowCompletions = false
                collocationOnly = false
            }
        }
        val movableCount = if (lockTopSlot) maxOf(0, eligible.size - 1) else eligible.size
        val enoughNative = movableCount >= 2
        val zeroContextNBest = allowZeroContextRerank && context.isEmpty() && length >= 4 && eligible.size >= 2
        val shouldCall = enoughNative || zeroContextNBest || (allowCompletions && eligible.isNotEmpty())
        val reason = when {
            shouldCall && zeroContextNBest -> "rerank_zero_context_nbest"
            shouldCall && allowLatticeChallenge -> "rerank_lattice_challenge"
            shouldCall && allowCrossReading && !lockTopSlot -> "rerank_cross_reading"
            shouldCall && lockTopSlot && allowCompletions && collocationOnly -> "rerank_with_collocation"
            shouldCall && lockTopSlot -> "rerank_tail"
            shouldCall && allowCompletions && eligible.size < 2 -> "rerank_with_completion"
            shouldCall && tieredMode && trustedTop && !lockTopSlot -> "rerank_homophone_tiered"
            shouldCall -> "rerank_full"
            evidences.size < 2 -> "too_few_candidates"
            lockTopSlot -> "trusted_top_only_one_tail"
            else -> "too_few_eligible"
        }
        return GateDecision(
            shouldCallModel = shouldCall,
            lockTopSlot = lockTopSlot,
            allowCompletions = allowCompletions,
            eligibleIndices = eligible,
            trustedTop = trustedTop,
            pinnedTop = false,
            hasTrustedExactHit = hasTrustedExactHit,
            reason = reason,
            hardLockTop = lockTopSlot,
            collocationOnlyCompletions = collocationOnly,
            allowLatticeChallenge = allowLatticeChallenge,
            crossReadingEnabled = allowCrossReading,
        )
    }

    /** 为装配后的候选列表构建一一对应的 [CandidateEvidence] 列表。 */
    fun buildEvidences(
        words: List<String>,
        rawInput: String,
        inputKind: GuessInputKind,
        doublePinyinScheme: DoublePinyinScheme = DoublePinyinScheme.XIAOHE,
        rawRecordOf: (String) -> RawCandidateRecord? = { null },
        spellingOf: (String) -> String = { "" },
        pinnedWords: Set<String> = emptySet(),
        learnedWords: Set<String> = emptySet(),
        quickPhrases: Set<String> = emptySet(),
        correctedWords: Set<String> = emptySet(),
        correctionSourceOf: (String) -> String = { "" },
        dictionary: SentenceLexicon? = null,
        fuzzyIds: Set<String> = emptySet(),
        allowAbbreviation: Boolean = false,
        editCostOf: (String) -> Float = { 0f },
    ): List<CandidateEvidence> {
        if (words.isEmpty()) return emptyList()
        val hasFuzzy = fuzzyIds.isNotEmpty()
        return words.mapIndexed { idx, word ->
            val rawRec = rawRecordOf(word)
            val isQuickPhrase = word in quickPhrases
            val isPinned = word in pinnedWords
            val isLearned = word in learnedWords
            val corrConsumed = rawRec?.correctedConsumedKeys ?: -1
            val corrSource = correctionSourceOf(word)
            val editCost = editCostOf(word).coerceAtLeast(0f)
            val isCorrected = corrConsumed > 0 || word in correctedWords || corrSource.isNotEmpty()
            val rawSpelling = if (isQuickPhrase) "" else {
                spellingOf(word).ifEmpty { rawRec?.spelling.orEmpty() }
            }
            val normalizedSpelling = normalizeSpelling(rawSpelling)
            val exactCovers = !isQuickPhrase && coversWholeInput(
                candidateText = word,
                spelling = normalizedSpelling,
                rawInput = rawInput,
                inputKind = inputKind,
                doublePinyinScheme = doublePinyinScheme,
                corrected = isCorrected,
                correctedConsumedKeys = corrConsumed,
                correctedSourceCode = corrSource,
                fuzzyIds = emptySet(),
                allowAbbreviation = allowAbbreviation,
            )
            val covers = exactCovers || (
                !isQuickPhrase && hasFuzzy && coversWholeInput(
                    candidateText = word,
                    spelling = normalizedSpelling,
                    rawInput = rawInput,
                    inputKind = inputKind,
                    doublePinyinScheme = doublePinyinScheme,
                    corrected = isCorrected,
                    correctedConsumedKeys = corrConsumed,
                    correctedSourceCode = corrSource,
                    fuzzyIds = fuzzyIds,
                    allowAbbreviation = allowAbbreviation,
                )
                )
            val fuzzyMatched = !exactCovers && covers && hasFuzzy && !isCorrected
            val simplified = if (dictionary != null && word.isNotEmpty()) HanVariant.toSimplified(word) else ""
            val dictWeight = if (dictionary != null && simplified.isNotEmpty()) dictionary.weightOf(simplified) else 0L
            val dictExists = dictionary != null && simplified.isNotEmpty() && (simplified in dictionary.words || dictWeight > 0L)
            val trusted = isTrustedDictionaryHit(
                text = word,
                coversWholeInput = covers,
                corrected = isCorrected,
                completion = false,
                dictionaryExists = dictExists,
                dictionaryWeight = dictWeight,
            )
            val source = when {
                isQuickPhrase -> CandidateSource.QUICK_PHRASE
                isPinned -> CandidateSource.USER_PINNED
                isCorrected -> CandidateSource.RIME_CORRECTED
                isLearned -> CandidateSource.USER_LEARNED
                dictExists -> CandidateSource.RIME_DICTIONARY
                else -> CandidateSource.RIME_LATTICE
            }
            CandidateEvidence(
                text = word,
                spelling = normalizedSpelling,
                originalIndex = rawRec?.originalIndex?.takeIf { it >= 0 } ?: idx,
                source = source,
                coversWholeInput = covers,
                corrected = isCorrected,
                trustedDictionaryHit = trusted,
                dictionaryWeight = dictWeight,
                userPinned = isPinned,
                userLearned = isLearned,
                completion = false,
                editCost = editCost,
                fuzzyMatched = fuzzyMatched,
            )
        }
    }

    /**
     * 过滤环境话题/应用软加分（`SessionTopicCache`、`AppWords`）：
     * - 不完整前缀（`!completeInput` 或首位 `!coversWholeInput`）一律返回空，绝不劫持首位；
     * - 空上下文时若首位是停用词/高泛化词（[topIsStopWord]）则整体跳过以消除停用词不对称劫持，
     *   否则仅对与首位同读音且完整覆盖输入的候选放行（保住同音实体召回，拦截跨读音误劫持）；
     * - 非空上下文时对完整覆盖输入的候选正常放行。
     */
    fun filterAmbientBoosts(
        evidences: List<CandidateEvidence>,
        rawBoosts: Map<String, Float>,
        context: String,
        completeInput: Boolean,
        topIsStopWord: Boolean = false,
    ): Map<String, Float> {
        if (rawBoosts.isEmpty() || evidences.isEmpty() || !completeInput) return emptyMap()
        val first = evidences.first()
        if (!first.coversWholeInput || first.userPinned || first.source == CandidateSource.QUICK_PHRASE) {
            return emptyMap()
        }
        if (context.isEmpty() && topIsStopWord) return emptyMap()
        val topReading = normalizeSpelling(first.spelling)
        var out: HashMap<String, Float>? = null
        for (ev in evidences) {
            val boost = rawBoosts[ev.text] ?: continue
            if (boost == 0f || !ev.coversWholeInput) continue
            if (context.isEmpty()) {
                val candReading = normalizeSpelling(ev.spelling)
                if (topReading.isEmpty() || candReading != topReading) continue
            }
            val map = out ?: HashMap<String, Float>(rawBoosts.size).also { out = it }
            map[ev.text] = boost
        }
        return out ?: emptyMap()
    }

    /**
     * 离线/跳过神经重排时的悔恨表安全重排入口：
     * - 不完整前缀（`!completeInput` 或首位 `!coversWholeInput`）一律跳过；
     * - 仅允许完整覆盖输入且非强置顶的候选参与重排；
     * - 改换第 1 位要求满足「与首位同读音」或「显式退格替换强悔恨（净差 >= [ContextualRegret.EXPLICIT_BACKSPACE_SWAP_THRESHOLD]）」。
     */
    fun rerankWithRegret(
        regret: ContextualRegret,
        evidences: List<CandidateEvidence>,
        context: String,
        code: String,
        completeInput: Boolean,
        nowSec: Long,
    ): List<CandidateEvidence> {
        if (!completeInput || evidences.size < 2) return evidences
        val first = evidences.first()
        if (!first.coversWholeInput || first.userPinned || first.source == CandidateSource.QUICK_PHRASE) {
            return evidences
        }
        val words = evidences.map { it.text }
        val evByText = HashMap<String, CandidateEvidence>(evidences.size * 2)
        for (ev in evidences) evByText.putIfAbsent(ev.text, ev)
        val topReading = normalizeSpelling(first.spelling)
        val reordered = regret.rerank(
            context = context,
            code = code,
            candidates = words,
            nowSec = nowSec,
            eligibleForReorder = { w ->
                val ev = evByText[w]
                ev != null && ev.coversWholeInput && !ev.userPinned && ev.source != CandidateSource.QUICK_PHRASE
            },
            canSwapTop1 = { _, challenger, spread ->
                val chalEv = evByText[challenger]
                val sameReading = topReading.isNotEmpty() && chalEv != null &&
                    normalizeSpelling(chalEv.spelling) == topReading
                sameReading || spread >= ContextualRegret.EXPLICIT_BACKSPACE_SWAP_THRESHOLD
            },
        )
        if (reordered == words) return evidences
        return reordered.mapNotNull { evByText[it] }
    }

    /** 精确整串 DP：要求每个音节都至少吃掉 1 个键，且恰好消耗完整个 [cleanRaw]（不放行超长补全）。 */
    private fun matchesFullPinyinInput(
        cleanRaw: String,
        syllables: List<String>,
        activeFuzzy: Set<String>,
        allowAbbreviation: Boolean,
    ): Boolean {
        val m = syllables.size
        val n = cleanRaw.length
        if (m == 0 || n < m) return false
        val forms = Array(m) { syllableForms(syllables[it], activeFuzzy) }
        if (forms.any { it.isEmpty() }) return false
        var next = BooleanArray(n + 1)
        next[n] = true
        for (sIdx in m - 1 downTo 0) {
            val row = BooleanArray(n + 1)
            val sForms = forms[sIdx]
            for (pos in 0 until n) {
                val avail = n - pos
                var ok = false
                for (f in sForms) {
                    if (f.length <= avail && cleanRaw.regionMatches(pos, f, 0, f.length) && next[pos + f.length]) {
                        ok = true
                        break
                    }
                    if (allowAbbreviation) {
                        if (f.length > 2 && avail >= 2 && isDigraphPrefix(f) &&
                            cleanRaw.regionMatches(pos, f, 0, 2) && next[pos + 2]
                        ) {
                            ok = true
                            break
                        }
                        if (f.length > 1 && cleanRaw[pos] == f[0] && next[pos + 1]) {
                            ok = true
                            break
                        }
                    }
                }
                row[pos] = ok
            }
            next = row
        }
        return next[0]
    }

    private fun matchesDoublePinyinInput(
        cleanRaw: String,
        syllables: List<String>,
        scheme: DoublePinyinScheme,
        activeFuzzy: Set<String>,
        allowAbbreviation: Boolean,
    ): Boolean {
        val m = syllables.size
        val n = cleanRaw.length
        if (m == 0 || n < m || n > m * 2) return false
        val pairForms = Array(m) { idx ->
            val out = LinkedHashSet<String>(4)
            for (form in syllableForms(syllables[idx], activeFuzzy)) {
                val code = DoublePinyin.encodeSyllable(form, scheme)
                if (code.length == 2) out.add(code)
            }
            out.toList()
        }
        if (pairForms.any { it.isEmpty() }) return false
        if (n == m * 2) {
            return (0 until m).all { i ->
                val pair = cleanRaw.substring(i * 2, i * 2 + 2)
                pair in pairForms[i]
            }
        }
        if (!allowAbbreviation) return false
        var next = BooleanArray(n + 1)
        next[n] = true
        for (sIdx in m - 1 downTo 0) {
            val row = BooleanArray(n + 1)
            val codes = pairForms[sIdx]
            for (pos in 0 until n) {
                var ok = false
                for (code in codes) {
                    if (pos + 2 <= n && cleanRaw.regionMatches(pos, code, 0, 2) && next[pos + 2]) {
                        ok = true
                        break
                    }
                    if (cleanRaw[pos] == code[0] && next[pos + 1]) {
                        ok = true
                        break
                    }
                }
                row[pos] = ok
            }
            next = row
        }
        return next[0]
    }

    private fun matchesNineKeyFuzzy(
        cleanRaw: String,
        syllables: List<String>,
        activeFuzzy: Set<String>,
    ): Boolean {
        val m = syllables.size
        val n = cleanRaw.length
        if (m == 0 || n < m) return false
        val digitForms = Array(m) { idx ->
            val out = LinkedHashSet<String>(4)
            for (form in syllableForms(syllables[idx], activeFuzzy)) {
                val digits = NineKeySyllables.code(form)
                if (digits.isNotEmpty()) out.add(digits)
            }
            out.toList()
        }
        if (digitForms.any { it.isEmpty() }) return false
        var next = BooleanArray(n + 1)
        next[n] = true
        for (sIdx in m - 1 downTo 0) {
            val row = BooleanArray(n + 1)
            val forms = digitForms[sIdx]
            for (pos in 0 until n) {
                val avail = n - pos
                var ok = false
                for (digits in forms) {
                    if (digits.length <= avail &&
                        cleanRaw.regionMatches(pos, digits, 0, digits.length) &&
                        next[pos + digits.length]
                    ) {
                        ok = true
                        break
                    }
                }
                row[pos] = ok
            }
            next = row
        }
        return next[0]
    }

    private fun syllableForms(syllable: String, activeFuzzy: Set<String>): List<String> {
        val clean = syllable.lowercase().filter { it in 'a'..'z' }
        if (clean.isEmpty()) return emptyList()
        val seen = LinkedHashSet<String>(4)
        seen.add(clean)
        when (clean) {
            "lve" -> seen.add("lue")
            "lue" -> seen.add("lve")
            "nve" -> seen.add("nue")
            "nue" -> seen.add("nve")
        }
        if (clean.length >= 2 && clean[0] in "jqxy") {
            when (clean[1]) {
                'u' -> seen.add("${clean[0]}v${clean.substring(2)}")
                'v' -> seen.add("${clean[0]}u${clean.substring(2)}")
            }
        }
        if (activeFuzzy.isNotEmpty()) {
            seen.addAll(FuzzyReadings.alternatives(clean, activeFuzzy))
        }
        return seen.toList()
    }

    private fun isDigraphPrefix(syllable: String): Boolean =
        syllable.length >= 2 && syllable[1] == 'h' &&
            (syllable[0] == 'z' || syllable[0] == 'c' || syllable[0] == 's')
}
