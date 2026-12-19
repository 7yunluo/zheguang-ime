// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.BertVocab
import dev.yunluo.zheguang.core.HanVariant
import dev.yunluo.zheguang.core.SentenceGuessModels

/** 候选重排纯门控函数集合：覆盖判断、可信词典命中判定、证据装配与重排准入决策。 */
object CandidateGate {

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

    /** 判断候选是否完整覆盖当前输入编码：严格基于候选真实拼写和原始输入编码，不使用字数近似。 */
    fun coversWholeInput(
        candidateText: String,
        spelling: String,
        rawInput: String,
        inputKind: GuessInputKind,
        doublePinyinScheme: DoublePinyinScheme = DoublePinyinScheme.XIAOHE,
        corrected: Boolean = false,
        correctedConsumedKeys: Int = -1,
        correctedSourceCode: String = "",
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
        return if (!corrected) {
            encoded == cleanRaw
        } else {
            when {
                correctedConsumedKeys > 0 -> correctedConsumedKeys == cleanRaw.length
                correctedSourceCode.isNotEmpty() ->
                    encoded == cleanRawInput(correctedSourceCode, inputKind, doublePinyinScheme)
                else -> encoded == cleanRaw
            }
        }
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
        if (normalizedExpected.isEmpty()) {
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
            if (normalizeSpelling(ev.spelling) != normalizedExpected) continue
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
            lockTopSlot = pinnedTop || first.source == CandidateSource.QUICK_PHRASE ||
                isProtectedTop || uniqueTrusted || strongUniqueLong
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
        val shouldCall = enoughNative || (allowCompletions && eligible.isNotEmpty())
        val reason = when {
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
    ): List<CandidateEvidence> {
        if (words.isEmpty()) return emptyList()
        return words.mapIndexed { idx, word ->
            val rawRec = rawRecordOf(word)
            val isQuickPhrase = word in quickPhrases
            val isPinned = word in pinnedWords
            val isLearned = word in learnedWords
            val corrConsumed = rawRec?.correctedConsumedKeys ?: -1
            val corrSource = correctionSourceOf(word)
            val isCorrected = corrConsumed > 0 || word in correctedWords || corrSource.isNotEmpty()
            val rawSpelling = if (isQuickPhrase) "" else {
                spellingOf(word).ifEmpty { rawRec?.spelling.orEmpty() }
            }
            val normalizedSpelling = normalizeSpelling(rawSpelling)
            val covers = !isQuickPhrase && coversWholeInput(
                candidateText = word,
                spelling = normalizedSpelling,
                rawInput = rawInput,
                inputKind = inputKind,
                doublePinyinScheme = doublePinyinScheme,
                corrected = isCorrected,
                correctedConsumedKeys = corrConsumed,
                correctedSourceCode = corrSource,
            )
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
            )
        }
    }
}
