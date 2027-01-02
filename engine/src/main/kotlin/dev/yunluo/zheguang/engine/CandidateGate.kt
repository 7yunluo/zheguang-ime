// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.BertVocab
import dev.yunluo.zheguang.core.ContextualRegret
import dev.yunluo.zheguang.core.CoreNative
import dev.yunluo.zheguang.core.FuzzyReadings
import dev.yunluo.zheguang.core.HanVariant

/**
 * 候选重排纯门控函数集合：覆盖判断、可信词典命中判定、证据装配与重排准入决策。
 *
 * 门控、编码覆盖、环境软加分过滤与悔恨重排已全部统一委托给共享 C++20 核心 `core-native/src/candidate_gate.cpp`。
 */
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

    internal fun schemaIdOf(scheme: DoublePinyinScheme): String = when (scheme) {
        DoublePinyinScheme.XIAOHE -> "zheguang_flypy"
        DoublePinyinScheme.ZIRANMA -> "zheguang_ziranma"
        DoublePinyinScheme.MICROSOFT -> "zheguang_microsoft"
    }

    internal fun inputKindOrdinalOf(inputKind: GuessInputKind): Int = when (inputKind) {
        GuessInputKind.FULL_PINYIN -> 0
        GuessInputKind.DOUBLE_PINYIN -> 1
        GuessInputKind.NINE_KEY -> 2
        GuessInputKind.OTHER -> 3
    }

    internal class PackedEvidences(
        val texts: Array<String>,
        val spellings: Array<String>,
        val origIndices: IntArray,
        val sourceOrdinals: IntArray,
        val flags: IntArray,
        val dictWeights: LongArray,
        val learnedCounts: IntArray,
        val editCosts: FloatArray,
        val readingWeights: LongArray,
        val maxWordWeights: LongArray,
    )

    internal fun packEvidences(evidences: List<CandidateEvidence>): PackedEvidences {
        val n = evidences.size
        val texts = Array(n) { evidences[it].text }
        val spellings = Array(n) { evidences[it].spelling }
        val origIndices = IntArray(n) { evidences[it].originalIndex }
        val sourceOrdinals = IntArray(n) { evidences[it].source.ordinal }
        val flags = IntArray(n) { i ->
            val ev = evidences[i]
            var f = 0
            if (ev.coversWholeInput) f = f or CoreNative.EV_FLAG_COVERS_WHOLE_INPUT
            if (ev.corrected) f = f or CoreNative.EV_FLAG_CORRECTED
            if (ev.trustedDictionaryHit) f = f or CoreNative.EV_FLAG_TRUSTED_DICT_HIT
            if (ev.userPinned) f = f or CoreNative.EV_FLAG_USER_PINNED
            if (ev.userLearned) f = f or CoreNative.EV_FLAG_USER_LEARNED
            if (ev.completion) f = f or CoreNative.EV_FLAG_COMPLETION
            if (ev.fuzzyMatched) f = f or CoreNative.EV_FLAG_FUZZY_MATCHED
            if (ev.ctxCompoundReadingMatch) f = f or CoreNative.EV_FLAG_CTX_COMPOUND_READING_MATCH
            f
        }
        val dictWeights = LongArray(n) { evidences[it].dictionaryWeight }
        val learnedCounts = IntArray(n) { evidences[it].userLearnedCount }
        val editCosts = FloatArray(n) { evidences[it].editCost }
        val readingWeights = LongArray(n) { evidences[it].readingWeight }
        val maxWordWeights = LongArray(n) { evidences[it].maxWordWeight }
        return PackedEvidences(
            texts = texts,
            spellings = spellings,
            origIndices = origIndices,
            sourceOrdinals = sourceOrdinals,
            flags = flags,
            dictWeights = dictWeights,
            learnedCounts = learnedCounts,
            editCosts = editCosts,
            readingWeights = readingWeights,
            maxWordWeights = maxWordWeights,
        )
    }

    internal fun buildInVocabFlags(
        evidences: List<CandidateEvidence>,
        inVocab: ((Char) -> Boolean)?,
    ): BooleanArray? {
        if (inVocab == null) return null
        return BooleanArray(evidences.size) { i ->
            val simplified = HanVariant.toSimplified(evidences[i].text)
            simplified.all(inVocab)
        }
    }

    /** 将 Rime/用户词拼音规整为小写、音节以 [PreeditText.SEPARATOR] 分隔的形式。 */
    fun normalizeSpelling(spelling: String): String {
        if (spelling.isEmpty()) return ""
        CoreNative.ensureLoaded()
        return CoreNative.nativeNormalizeSpelling(spelling)
    }

    /** 清洗原始输入串（去除分隔符，微软双拼保留 `;`）。 */
    fun cleanRawInput(
        rawInput: String,
        inputKind: GuessInputKind,
        doublePinyinScheme: DoublePinyinScheme = DoublePinyinScheme.XIAOHE,
    ): String {
        if (rawInput.isEmpty()) return ""
        CoreNative.ensureLoaded()
        return CoreNative.nativeCleanRawCode(
            rawInput = rawInput,
            inputKindOrdinal = inputKindOrdinalOf(inputKind),
            schemaId = schemaIdOf(doublePinyinScheme),
        )
    }

    /** 判断候选是否完整覆盖当前输入编码（委托共享 C++20 `zg::candidateCoversWholeInputEx`）。 */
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
        if (candidateText.isEmpty() || rawInput.isEmpty() || spelling.isEmpty()) return false
        CoreNative.ensureLoaded()
        return CoreNative.nativeCoversWholeInput(
            candidateText = candidateText,
            spelling = spelling,
            rawInput = rawInput,
            inputKindOrdinal = inputKindOrdinalOf(inputKind),
            schemaId = schemaIdOf(doublePinyinScheme),
            corrected = corrected,
            correctedConsumedKeys = correctedConsumedKeys,
            correctedSourceCode = correctedSourceCode,
            fuzzyIds = fuzzyIds.toTypedArray(),
            allowAbbreviation = allowAbbreviation,
        )
    }

    /** 跨读音输入等价门控。 */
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
        if ((ev.corrected || ev.source == CandidateSource.KEYBOARD_LATTICE || ev.editCost > 0f) &&
            ev.coversWholeInput
        ) {
            return true
        }
        if (ev.fuzzyMatched && ev.coversWholeInput) return true
        if (fuzzyIds.isNotEmpty() && normalizedExpected.isNotEmpty() && candSpelling.isNotEmpty()) {
            if (FuzzyReadings.spellingsRelated(candSpelling, normalizedExpected, fuzzyIds, PreeditText.SEPARATOR[0])) {
                return true
            }
        }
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
        CoreNative.ensureLoaded()
        return CoreNative.nativeIsTrustedDictionaryHit(
            text = text,
            coversWholeInput = coversWholeInput,
            corrected = corrected,
            completion = completion,
            dictExists = dictionaryExists,
            dictWeight = dictionaryWeight,
        )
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
        return isTrustedDictionaryHit(
            text = text,
            coversWholeInput = coversWholeInput,
            corrected = corrected,
            completion = completion,
            dictionaryExists = simplified in dictionary.words,
            dictionaryWeight = dictionary.weightOf(simplified),
        )
    }

    /** 文本是否允许送入重排器（委托共享 C++20 `zg::isEligibleCandidateText` + 可选词表回调）。 */
    fun isEligibleText(
        text: String,
        protectedWords: Set<String> = emptySet(),
        inVocab: ((Char) -> Boolean)? = null,
    ): Boolean {
        if (text.isEmpty()) return false
        CoreNative.ensureLoaded()
        if (!CoreNative.nativeIsEligibleText(text, protectedWords.toTypedArray())) return false
        if (inVocab != null) {
            val simplified = HanVariant.toSimplified(text)
            for (i in simplified.indices) {
                if (!inVocab(simplified[i])) return false
            }
        }
        return true
    }

    /** 根据候选证据与门控规则，计算是否调用模型、是否锁定首位及是否允许补词（委托共享 C++20）。 */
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
        CoreNative.ensureLoaded()
        val packed = packEvidences(evidences)
        val res = CoreNative.nativeEvaluateCandidateGate(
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
            expectedReading = expectedReading,
            protectedWords = protectedWords.toTypedArray(),
            inVocabCandidateFlags = buildInVocabFlags(evidences, inVocab),
            maxPool = maxPool,
            tieredMode = tieredMode,
            rawInput = rawInput,
            inputKindOrdinal = inputKindOrdinalOf(inputKind),
            schemaId = schemaIdOf(doublePinyinScheme),
            fuzzyIds = fuzzyIds.toTypedArray(),
            allowCrossReading = allowCrossReading,
            allowZeroContextNBest = allowZeroContextRerank,
            allowLatticeOverTrusted = allowLatticeOverTrusted,
            allowAbbreviation = allowAbbreviation,
        )
        return GateDecision(
            shouldCallModel = res.shouldCallModel,
            lockTopSlot = res.lockTopSlot,
            allowCompletions = res.allowCompletions,
            eligibleIndices = res.eligibleIndices.asList(),
            trustedTop = res.trustedTop,
            pinnedTop = res.pinnedTop,
            hasTrustedExactHit = res.hasTrustedExactHit,
            reason = res.reason,
            hardLockTop = res.hardLockTop,
            collocationOnlyCompletions = res.collocationOnlyCompletions,
            allowLatticeChallenge = res.allowLatticeChallenge,
            crossReadingEnabled = res.crossReadingEnabled,
        )
    }

    /** 为装配后的候选列表构建一一对应的 [CandidateEvidence] 列表（单字自动填入分读音词频与上文成词标记）。 */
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
        learnedCountOf: (String) -> Int = { 0 },
        context: String = "",
    ): List<CandidateEvidence> {
        if (words.isEmpty()) return emptyList()
        val hasFuzzy = fuzzyIds.isNotEmpty()
        val ctxLastChar = extractLastHanChar(context)
        return words.mapIndexed { idx, word ->
            val rawRec = rawRecordOf(word)
            val isQuickPhrase = word in quickPhrases
            val isPinned = word in pinnedWords
            val learnedCount = learnedCountOf(word).coerceAtLeast(0)
            val isLearned = word in learnedWords || learnedCount > 0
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
            val maxWordWeight = if (dictionary != null && simplified.isNotEmpty()) dictionary.weightOf(simplified) else 0L
            val isSingleChar = simplified.length == 1
            val readingWeight = if (dictionary != null && isSingleChar &&
                normalizedSpelling.isNotEmpty() && PreeditText.SEPARATOR !in normalizedSpelling
            ) {
                dictionary.weightOfReading(simplified, normalizedSpelling)
            } else {
                maxWordWeight
            }
            val dictWeight = if (isSingleChar) readingWeight else maxWordWeight
            val dictExists = dictionary != null && simplified.isNotEmpty() &&
                (simplified in dictionary.words || maxWordWeight > 0L)
            val ctxCompoundMatch = dictionary != null && isSingleChar && ctxLastChar != null &&
                normalizedSpelling.isNotEmpty() && PreeditText.SEPARATOR !in normalizedSpelling &&
                dictionary.hasWordEndingWithReading("$ctxLastChar$simplified", normalizedSpelling)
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
                userLearnedCount = if (isLearned) maxOf(1, learnedCount) else 0,
                readingWeight = readingWeight,
                maxWordWeight = maxWordWeight,
                ctxCompoundReadingMatch = ctxCompoundMatch,
            )
        }
    }

    /** 过滤环境话题/应用软加分（委托共享 C++20 `zg::filterAmbientBoosts`）。 */
    fun filterAmbientBoosts(
        evidences: List<CandidateEvidence>,
        rawBoosts: Map<String, Float>,
        context: String,
        completeInput: Boolean,
        topIsStopWord: Boolean = false,
    ): Map<String, Float> {
        if (rawBoosts.isEmpty() || evidences.isEmpty() || !completeInput) return emptyMap()
        CoreNative.ensureLoaded()
        val packed = packEvidences(evidences)
        val keys = rawBoosts.keys.toTypedArray()
        val vals = FloatArray(keys.size) { rawBoosts.getValue(keys[it]) }
        val filtered = CoreNative.nativeFilterAmbientBoosts(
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
            rawKeys = keys,
            rawVals = vals,
            context = context,
            completeInput = completeInput,
            topIsStopWord = topIsStopWord,
        )
        var out: HashMap<String, Float>? = null
        for (i in keys.indices) {
            val v = filtered[i]
            if (v != 0f) {
                val map = out ?: HashMap<String, Float>(keys.size).also { out = it }
                map[keys[i]] = v
            }
        }
        return out ?: emptyMap()
    }

    /** 离线/跳过神经重排时的悔恨表安全重排入口（委托共享 C++20 `zg::rerankWithRegret`）。 */
    fun rerankWithRegret(
        regret: ContextualRegret,
        evidences: List<CandidateEvidence>,
        context: String,
        code: String,
        completeInput: Boolean,
        nowSec: Long,
    ): List<CandidateEvidence> {
        if (!completeInput || evidences.size < 2) return evidences
        CoreNative.ensureLoaded()
        val packed = packEvidences(evidences)
        val order = regret.withNativeHandle(null) { handle ->
            CoreNative.nativeRerankWithRegret(
                regretHandle = handle,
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
                code = code,
                completeInput = completeInput,
                nowSec = nowSec,
            )
        } ?: return evidences
        return buildList(order.size) {
            for (idx in order) {
                evidences.getOrNull(idx)?.let(::add)
            }
        }
    }

    internal fun extractLastHanChar(context: String): Char? {
        if (context.isEmpty()) return null
        val simp = HanVariant.toSimplified(context)
        for (i in simp.length - 1 downTo 0) {
            val ch = simp[i]
            if (BertVocab.isCommonHan(ch)) return ch
        }
        return null
    }
}
