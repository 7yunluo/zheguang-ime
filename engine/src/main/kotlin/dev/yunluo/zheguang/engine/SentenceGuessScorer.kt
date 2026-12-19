// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.BertVocab
import dev.yunluo.zheguang.core.HanVariant
import dev.yunluo.zheguang.core.HanziReadings
import dev.yunluo.zheguang.core.SentenceGuessModels
import dev.yunluo.zheguang.core.Syllables
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/** 「猜你想打」触发时的输入编码方式，用来选择按键距离度量口径。 */
enum class GuessInputKind(val code: String) {
    FULL_PINYIN("full_pinyin"),
    DOUBLE_PINYIN("double_pinyin"),
    NINE_KEY("nine_key"),
    OTHER("other"),
    ;

    companion object {
        fun of(code: String?): GuessInputKind = entries.firstOrNull { it.code == code } ?: FULL_PINYIN
    }
}

/** 模型在某个汉字位置给出的单个候选字及其对数概率。 */
data class TokenChoice(val char: Char, val logProb: Float)

/** 模型在某个汉字位置的打分摘要：原字的对数概率与 Top-K 候选字。 */
data class PositionLogits(
    val origLogProb: Float,
    val topK: List<TokenChoice>,
    val collapsedNonHan: Boolean = false,
)

/** 一次「猜你想打」请求的全部上下文信息。 */
data class SentenceGuessRequest(
    val candidate: String,
    val rawInput: String,
    val reading: String = "",
    val precedingContext: String = "",
    val inputKind: GuessInputKind = GuessInputKind.FULL_PINYIN,
    val doublePinyinScheme: DoublePinyinScheme = DoublePinyinScheme.XIAOHE,
    val traditional: Boolean = false,
    val protectedWords: Set<String> = emptySet(),
)

/** 一次「智能预测」的最终输出。 */
data class SentenceGuessResult(
    val text: String,
    val score: Double,
    val edits: Int,
)

/** 二阶段 `[MASK][MASK]` 双字跨度 `(startIndex, startIndex + 1)` 对应的模型输出。 */
data class SpanLogits(
    val startIndex: Int,
    val first: PositionLogits,
    val second: PositionLogits,
)

/** 词库中某音节串对应的词条与权重（供 V5 键盘邻键词格召回使用）。 */
data class GuessSyllableWord(
    val word: String,
    val weight: Long,
)

/** 阶段一（CSC / 词库）产出的单个候选改写整句，交由阶段二 msime 重排模型终审。 */
data class GuessProposal(
    val text: String,
    val totalKeyCost: Double,
    val edits: Int,
    val lexAdj: Double,
    val cscConfidence: Double = 0.0,
    val source: CandidateSource = CandidateSource.MACBERT,
    val trustedDictionaryHit: Boolean = false,
)

/** 阶段二 msime 终审的详细结果（保留最优增量与拒绝原因，便于 trace 与评测统计）。 */
data class GuessRerankSelection(
    val result: SentenceGuessResult?,
    val bestDelta: Double,
    val winningProposal: GuessProposal?,
    val rejectedReason: String,
)

/** 智能纠错单次请求的结构化 trace。 */
data class GuessTrace(
    val guessInput: String,
    val baseCandidate: String,
    val proposalCount: Int,
    val proposalSources: Map<CandidateSource, Int>,
    val rerankerUsed: Boolean,
    val rerankerBestDelta: Double,
    val keyCost: Double,
    val edits: Int,
    val accepted: Boolean,
    val rejectedReason: String,
    val latencyMs: Double,
) {
    fun toTraceString(): String {
        val sourcesText = proposalSources.entries.joinToString(",") { "${it.key.name.lowercase()}:${it.value}" }
        return buildString {
            append("rerank_kind=guess")
            append(" guess_input=").append(guessInput)
            append(" base_candidate=").append(baseCandidate)
            append(" proposal_count=").append(proposalCount)
            append(" proposal_sources=").append(sourcesText)
            append(" reranker_used=").append(rerankerUsed)
            append(" reranker_best_delta=").append(String.format(java.util.Locale.US, "%.3f", rerankerBestDelta))
            append(" key_cost=").append(String.format(java.util.Locale.US, "%.3f", keyCost))
            append(" edits=").append(edits)
            append(" accepted=").append(accepted)
            append(" rejected_reason=").append(rejectedReason)
            append(" latency_ms=").append(String.format(java.util.Locale.US, "%.3f", latencyMs))
        }
    }
}

/** BERT 输入编码结果（固定为单字 1-to-1 对齐）。 */
data class EncodedGuessInput(
    val inputIds: LongArray,
    val attentionMask: LongArray,
    val tokenTypeIds: LongArray,
    val candidateOffset: Int,
    val simplifiedCandidate: String,
)

/**
 * 「智能预测」联合打分器：
 *
 * 把端侧 ONNX 语义纠错模型（MacBERT4CSC）输出的字级概率分布，与词典专名保护、
 * 用户真实按键的拼音/双拼/九键及键盘几何邻近度联合重打分，兼顾高纠错率与极低过纠率。
 */
object SentenceGuessScorer {

    /** 单个位置至少要有多大的 LM 对数概率增益才进入联合评估。 */
    private const val MIN_LM_GAIN = 1.5

    /** 联合打分里按键距离罚分系数：jointScore = lmGain - KEY_COST_WEIGHT * keyCost + lexAdj。 */
    private const val KEY_COST_WEIGHT = 1.5

    /** 2 字短词的验收门槛与最低概率（更保守，避免误改常见双字词）。 */
    private const val SHORT_ACCEPT_THRESHOLD = 2.8
    private const val SHORT_MIN_ALT_PROB = 0.25
    private const val SHORT_MAX_KEY_COST = 1.4

    /** ≥3 字短语/整句的验收门槛与最低概率。 */
    private const val LONG_ACCEPT_THRESHOLD = 2.0
    private const val LONG_MIN_ALT_PROB = 0.05
    private const val LONG_MAX_KEY_COST = 2.0

    /** 二阶段 `[MASK]` 批量探测的严格门槛（消除原字锚定偏差，同时避免过纠）。 */
    private const val MASK_MIN_LM_GAIN = 2.5
    private const val MASK_KEY_COST_WEIGHT = 1.6
    private const val MASK_ACCEPT_THRESHOLD = 2.8
    private const val MASK_MIN_ALT_PROB = 0.06
    private const val MASK_MAX_KEY_COST = 1.5
    private const val SUSPICIOUS_ORIG_PROB_THRESHOLD = 0.62

    /** 词典成词加分与破词罚分。 */
    private const val LEX_FORM_WORD_BONUS = 0.6
    private const val LEX_BREAK_WORD_PENALTY_PASS1 = -1.2
    private const val LEX_BREAK_WORD_PENALTY_MASK = -1.5

    /** 二阶段 `[MASK][MASK]` 双字跨度联合打分参数。 */
    private const val SPAN_MIN_CHAR_GAIN = 2.0
    private const val SPAN_MIN_CHAR_PROB = 0.004
    private const val SPAN_MAX_CHAR_COST = 1.2
    private const val SPAN_MAX_PAIR_COST = 1.25
    private const val SPAN_COST_WEIGHT = 2.4
    private const val SPAN_ORIG_WORD_PENALTY = 1.5
    private const val SPAN_DUAL_ACCEPT_THRESHOLD = 6.5
    private const val SPAN_SINGLE_ACCEPT_THRESHOLD = 3.5

    /** 无关读音的默认高罚分。 */
    private const val UNRELATED_KEY_COST = 4.5

    /** 提取模型 Top-K 候选时的默认条数。 */
    const val DEFAULT_TOP_K = 12

    private val readingSeparator = Regex("[\\s']+")

    /** 常见汉语声母/韵母易混淆组（用于判断近音错别字）。 */
    private val FUZZY_INITIAL_PAIRS: Set<Pair<String, String>> = setOf(
        "z" to "zh", "zh" to "z",
        "c" to "ch", "ch" to "c",
        "s" to "sh", "sh" to "s",
        "l" to "n", "n" to "l",
        "f" to "h", "h" to "f",
        "r" to "l", "l" to "r",
    )

    private val FUZZY_FINAL_PAIRS: Set<Pair<String, String>> = setOf(
        "an" to "ang", "ang" to "an",
        "en" to "eng", "eng" to "en",
        "in" to "ing", "ing" to "in",
        "ian" to "iang", "iang" to "ian",
        "uan" to "uang", "uang" to "uan",
    )

    /** 汉字 → 去声调标准全拼列表缓存。 */
    private val tonelessCache = ConcurrentHashMap<Char, List<String>>()

    /** 快速前置门禁：满足 ≥2 个音节/汉字且长度在模型安全窗口内才发起异步猜测。 */
    fun shouldTrigger(
        rawInput: String,
        candidate: String,
        inputKind: GuessInputKind = GuessInputKind.FULL_PINYIN,
    ): Boolean {
        if (rawInput.isEmpty() || candidate.isEmpty()) return false
        if (candidate.length > SentenceGuessModels.MAX_CANDIDATE_CHARS) return false
        var hanCount = 0
        for (ch in candidate) {
            if (BertVocab.isCommonHan(ch)) hanCount++
        }
        if (hanCount < SentenceGuessModels.MIN_SYLLABLES) return false
        return when (inputKind) {
            GuessInputKind.DOUBLE_PINYIN -> {
                val clean = rawInput.count { it in 'a'..'z' || it in 'A'..'Z' || it == ';' }
                clean >= SentenceGuessModels.MIN_SYLLABLES * 2
            }
            GuessInputKind.NINE_KEY -> rawInput.count { it in '2'..'9' } >= SentenceGuessModels.MIN_SYLLABLES
            GuessInputKind.FULL_PINYIN -> rawInput.count { it in 'a'..'z' || it in 'A'..'Z' } >= 2
            GuessInputKind.OTHER -> true
        }
    }

    /** 取光标前最近一小段同一从句内的中文上文（遇到句末标点截断）。 */
    fun extractTrailingContext(
        preceding: String,
        maxChars: Int = SentenceGuessModels.MAX_CONTEXT_CHARS,
    ): String {
        if (preceding.isEmpty() || maxChars <= 0) return ""
        var start = preceding.length
        var kept = 0
        while (start > 0 && kept < maxChars) {
            val ch = preceding[start - 1]
            if (ch == '。' || ch == '！' || ch == '？' || ch == '；' ||
                ch == '\n' || ch == '\r' || ch == '.' || ch == '!' || ch == '?' || ch == ';'
            ) {
                break
            }
            start--
            kept++
        }
        val slice = preceding.substring(start).trim()
        if (slice.isEmpty()) return ""
        return HanVariant.toSimplified(slice)
    }

    /** 把前文与当前首选整句编成 BERT 单字输入序列（`[CLS] + context + candidate (+ 。) + [SEP]`）。 */
    fun encodeInput(
        vocab: BertVocab,
        candidate: String,
        precedingContext: String = "",
        appendTrailingPeriod: Boolean = true,
    ): EncodedGuessInput {
        val simplified = HanVariant.toSimplified(candidate)
        val context = extractTrailingContext(precedingContext)
        val lastCh = simplified.lastOrNull()
        val needPeriod = appendTrailingPeriod && vocab.periodId >= 0 && lastCh != null &&
            lastCh != '。' && lastCh != '！' && lastCh != '？' && lastCh != '；' &&
            lastCh != '.' && lastCh != '!' && lastCh != '?' && lastCh != ';'
        val seqLen = 1 + context.length + simplified.length + (if (needPeriod) 1 else 0) + 1
        val inputIds = LongArray(seqLen)
        val attentionMask = LongArray(seqLen) { 1L }
        val tokenTypeIds = LongArray(seqLen)
        var cursor = 0
        inputIds[cursor++] = vocab.clsId.toLong()
        for (ch in context) {
            inputIds[cursor++] = vocab.idOfChar(ch).toLong()
        }
        val candidateOffset = cursor
        for (ch in simplified) {
            inputIds[cursor++] = vocab.idOfChar(ch).toLong()
        }
        if (needPeriod) {
            inputIds[cursor++] = vocab.periodId.toLong()
        }
        inputIds[cursor] = vocab.sepId.toLong()
        return EncodedGuessInput(
            inputIds = inputIds,
            attentionMask = attentionMask,
            tokenTypeIds = tokenTypeIds,
            candidateOffset = candidateOffset,
            simplifiedCandidate = simplified,
        )
    }

    /**
     * 从单个位置的词表 logits 向量中计算汉字子词表 log-softmax，提取原字对数概率、
     * 非汉字坍缩标记，以及全局 Top-64 单汉字候选（不按词表下标截断）。
     */
    fun extractPositionTopK(
        logitsRow: FloatArray,
        origTokenId: Int,
        vocab: BertVocab,
        topK: Int = DEFAULT_TOP_K,
        @Suppress("UNUSED_PARAMETER") minExtraGain: Float = 1.0f,
    ): PositionLogits {
        val n = minOf(logitsRow.size, vocab.size)
        if (n <= 0) return PositionLogits(-20f, emptyList(), false)
        val hanMask = vocab.singleHanMask
        var maxAll = Float.NEGATIVE_INFINITY
        var argmaxAll = 0
        var maxHan = Float.NEGATIVE_INFINITY
        for (i in 0 until n) {
            val v = logitsRow[i]
            if (v > maxAll) {
                maxAll = v
                argmaxAll = i
            }
            if (hanMask[i] && v > maxHan) maxHan = v
        }
        val collapsedNonHan = !hanMask[argmaxAll]
        if (!maxHan.isFinite()) return PositionLogits(-20f, emptyList(), collapsedNonHan)

        val maxKeep = maxOf(64, topK.coerceIn(1, 64))
        val keepFloor = maxHan - 12.0f
        var sumHan = 0.0
        val scored = ArrayList<Pair<Float, Int>>(256)
        for (i in 0 until n) {
            if (!hanMask[i]) continue
            val v = logitsRow[i]
            sumHan += exp((v - maxHan).toDouble())
            if (v >= keepFloor) {
                scored.add(v to i)
            }
        }
        if (scored.size < minOf(maxKeep, topK.coerceIn(1, 64))) {
            scored.clear()
            for (i in 0 until n) {
                if (hanMask[i]) scored.add(logitsRow[i] to i)
            }
        }

        val logZHan = (maxHan.toDouble() + ln(sumHan)).toFloat()
        val validOrig = origTokenId in 0 until n
        val origRaw = if (validOrig) logitsRow[origTokenId] else (maxHan - 20f)
        val origLogProb = if (validOrig) origRaw - logZHan else -20f

        scored.sortByDescending { it.first }
        val keep = minOf(maxKeep, scored.size)
        val choices = ArrayList<TokenChoice>(keep)
        for (idx in 0 until keep) {
            val (v, id) = scored[idx]
            choices.add(TokenChoice(vocab.singleHanChar[id], v - logZHan))
        }
        return PositionLogits(origLogProb, choices, collapsedNonHan)
    }

    /**
     * 计算受保护汉字掩码：覆盖 ≥4 字词库词组、高频 3 字词库专名（weight ≥ 300，如「绝区零」「黑神话」）
     * 以及用户保护词表中的每个位置，防止模型误改专有名词，同时放行低频 3 字搭配（如「早上起」）。
     */
    fun computeProtectedMask(
        simplifiedCandidate: String,
        protectedWords: Set<String> = emptySet(),
        wordExists: ((String) -> Boolean)? = null,
        wordWeight: ((String) -> Long)? = null,
    ): BooleanArray {
        val n = simplifiedCandidate.length
        val prot = BooleanArray(n)
        if (n == 0 || (wordExists == null && wordWeight == null && protectedWords.isEmpty())) return prot
        for (i in 0 until n) {
            val maxLen = minOf(8, n - i)
            for (len in 2..maxLen) {
                val sub = simplifiedCandidate.substring(i, i + len)
                val hitUser = sub in protectedWords
                val hitDict = when {
                    len >= 4 -> (wordExists?.invoke(sub) == true) || ((wordWeight?.invoke(sub) ?: 0L) > 0L)
                    len == 3 -> when {
                        wordWeight != null -> {
                            val weight = wordWeight(sub)
                            // 三字搭配里的高频尾字可能属于下一个词，如「向来是 / 是看」。
                            val looseEnding = weight < 1000 && wordWeight(sub.take(2)) >= 1000 &&
                                wordWeight(sub.takeLast(1)) >= 100_000
                            weight >= 300 && !looseEnding
                        }
                        wordExists != null -> wordExists(sub)
                        else -> false
                    }
                    else -> false
                }
                if (hitUser || hitDict) {
                    for (k in i until i + len) prot[k] = true
                }
            }
        }
        return prot
    }

    /** 从首轮预测中筛选置信度偏低或坍缩到非汉字标记的可疑下标，供二阶段 `[MASK]` 探测。 */
    fun selectSuspiciousPositions(
        simplifiedCandidate: String,
        pass1Positions: List<PositionLogits>,
        maxPositions: Int = 3,
        protectedMask: BooleanArray? = null,
    ): List<Int> {
        val n = minOf(simplifiedCandidate.length, pass1Positions.size)
        val useMask = protectedMask != null && protectedMask.size == n
        val ranked = ArrayList<Pair<Double, Int>>(n)
        for (i in 0 until n) {
            if (useMask && protectedMask!![i]) continue
            if (!BertVocab.isCommonHan(simplifiedCandidate[i])) continue
            val pos = pass1Positions[i]
            val origProb = exp(pos.origLogProb.toDouble())
            val notTop = pos.topK.firstOrNull()?.char != null && pos.topK[0].char != simplifiedCandidate[i]
            if (pos.collapsedNonHan || notTop || origProb < SUSPICIOUS_ORIG_PROB_THRESHOLD) {
                ranked.add((if (pos.collapsedNonHan) -1.0 else origProb) to i)
            }
        }
        ranked.sortBy { it.first }
        return ranked.take(maxPositions).map { it.second }
    }

    /** 从可疑位置中挑出最多 [maxSpans] 个相邻双字跨度 `(i, i+1)`，用于二阶段 `[MASK][MASK]` 词级纠错。 */
    fun selectSuspiciousSpans(
        simplifiedCandidate: String,
        suspicious: List<Int>,
        protectedMask: BooleanArray? = null,
        maxSpans: Int = 2,
    ): List<Int> {
        val n = simplifiedCandidate.length
        if (n < 3 || suspicious.isEmpty() || maxSpans <= 0) return emptyList()
        val useMask = protectedMask != null && protectedMask.size == n
        fun validPair(i: Int): Boolean {
            if (i < 0 || i + 1 >= n) return false
            if (useMask && (protectedMask!![i] || protectedMask[i + 1])) return false
            return BertVocab.isCommonHan(simplifiedCandidate[i]) &&
                BertVocab.isCommonHan(simplifiedCandidate[i + 1])
        }
        val suspSet = suspicious.toHashSet()
        val spans = ArrayList<Int>(maxSpans)
        for (i in 0 until n - 1) {
            if (spans.size >= maxSpans) break
            if (validPair(i) && i in suspSet && (i + 1) in suspSet) {
                spans.add(i)
            }
        }
        if (spans.isEmpty()) {
            val s0 = suspicious.first()
            if (validPair(s0) && spans.size < maxSpans) spans.add(s0)
            if (s0 > 0 && validPair(s0 - 1) && spans.size < maxSpans) spans.add(s0 - 1)
        }
        return spans
    }

    /**
     * 核心联合打分：结合模型字级对数概率增益、词典边界保护与按键/语音距离，返回预测整句或 null。
     *
     * [positions] 的长度须与 `HanVariant.toSimplified(request.candidate).length` 一致。
     */
    fun score(
        request: SentenceGuessRequest,
        positions: List<PositionLogits>,
        neighbors: Map<Char, List<Char>> = Correction.defaultNeighbors,
        readingsProvider: (Char) -> List<String> = ::tonelessReadingsOf,
        maskPass: Boolean = false,
        wordExists: ((String) -> Boolean)? = null,
        wordWeight: ((String) -> Long)? = null,
    ): SentenceGuessResult? {
        val simplified = HanVariant.toSimplified(request.candidate)
        if (simplified.length != positions.size) return null
        if (simplified in request.protectedWords || request.candidate in request.protectedWords) {
            return null
        }

        var hanCount = 0
        for (ch in simplified) {
            if (BertVocab.isCommonHan(ch)) hanCount++
        }
        if (hanCount < SentenceGuessModels.MIN_SYLLABLES || hanCount > SentenceGuessModels.MAX_CANDIDATE_CHARS) {
            return null
        }

        val protectedMask = computeProtectedMask(simplified, request.protectedWords, wordExists, wordWeight)
        val alignedSyllables = parseAlignedSyllables(request.reading, hanCount)
        val isShort = hanCount == 2
        val minLmGain = if (maskPass) MASK_MIN_LM_GAIN else MIN_LM_GAIN
        val keyWeight = if (maskPass) MASK_KEY_COST_WEIGHT else KEY_COST_WEIGHT
        val acceptThreshold = when {
            maskPass -> MASK_ACCEPT_THRESHOLD
            isShort -> SHORT_ACCEPT_THRESHOLD
            else -> LONG_ACCEPT_THRESHOLD
        }
        val minAltProb = when {
            maskPass -> MASK_MIN_ALT_PROB
            isShort -> SHORT_MIN_ALT_PROB
            else -> LONG_MIN_ALT_PROB
        }
        val maxKeyCost = when {
            maskPass -> MASK_MAX_KEY_COST
            isShort -> SHORT_MAX_KEY_COST
            else -> LONG_MAX_KEY_COST
        }
        val breakPenalty = if (maskPass) LEX_BREAK_WORD_PENALTY_MASK else LEX_BREAK_WORD_PENALTY_PASS1

        data class CandidateEdit(val index: Int, val replacement: Char, val jointScore: Double)

        val edits = ArrayList<CandidateEdit>()
        var hanCursor = 0
        for (i in simplified.indices) {
            val origChar = simplified[i]
            if (!BertVocab.isCommonHan(origChar)) continue
            val typedSyl = alignedSyllables?.getOrNull(hanCursor)
            hanCursor++
            if (protectedMask[i]) continue

            val pos = positions[i]
            if (pos.topK.isEmpty()) continue
            val origReadings = readingsProvider(origChar)
            val origInWord = formsKnownWordAt(simplified, i, origChar, wordExists)
            var bestChar = '\u0000'
            var bestJoint = Double.NEGATIVE_INFINITY

            for (choice in pos.topK) {
                if (choice.char == origChar) continue
                if (!BertVocab.isCommonHan(choice.char)) continue
                val lmGain = (choice.logProb - pos.origLogProb).toDouble()
                if (lmGain < minLmGain) continue
                val altProb = exp(choice.logProb.toDouble())
                if (altProb < minAltProb) continue

                val altReadings = readingsProvider(choice.char)
                val cost = keystrokeCost(
                    typedSyl = typedSyl,
                    origReadings = origReadings,
                    altReadings = altReadings,
                    inputKind = request.inputKind,
                    scheme = request.doublePinyinScheme,
                    neighbors = neighbors,
                )
                if (cost > maxKeyCost) continue
                val altInWord = formsKnownWordAt(simplified, i, choice.char, wordExists)
                val lexAdj = when {
                    altInWord && !origInWord -> LEX_FORM_WORD_BONUS
                    !altInWord && origInWord -> breakPenalty
                    else -> 0.0
                }
                val joint = lmGain - keyWeight * cost + lexAdj
                if (joint >= acceptThreshold && joint > bestJoint) {
                    bestJoint = joint
                    bestChar = choice.char
                }
            }
            if (bestChar != '\u0000') {
                edits.add(CandidateEdit(i, bestChar, bestJoint))
            }
        }

        if (edits.isEmpty()) return null
        val maxEdits = when {
            hanCount <= 3 -> 1
            hanCount <= 8 -> 2
            else -> 3
        }
        edits.sortByDescending { it.jointScore }
        val chosen = edits.take(maxEdits)

        val chars = simplified.toCharArray()
        var scoreSum = 0.0
        for (edit in chosen) {
            chars[edit.index] = edit.replacement
            scoreSum += edit.jointScore
        }
        val guessedSimplified = String(chars)
        if (guessedSimplified == simplified) return null
        val finalText = if (request.traditional) {
            HanVariant.toTraditional(guessedSimplified)
        } else {
            guessedSimplified
        }
        if (finalText == request.candidate) return null
        return SentenceGuessResult(
            text = finalText,
            score = scoreSum / chosen.size,
            edits = chosen.size,
        )
    }

    /** 评估二阶段 `[MASK][MASK]` 双字跨度，纠正强耦合双字误打（如「挑起→天气」）并要求结果成词。 */
    fun scoreSpans(
        request: SentenceGuessRequest,
        spans: List<SpanLogits>,
        neighbors: Map<Char, List<Char>> = Correction.defaultNeighbors,
        readingsProvider: (Char) -> List<String> = ::tonelessReadingsOf,
        wordExists: ((String) -> Boolean)? = null,
        wordWeight: ((String) -> Long)? = null,
    ): SentenceGuessResult? {
        if (spans.isEmpty() || wordExists == null) return null
        val simplified = HanVariant.toSimplified(request.candidate)
        if (simplified in request.protectedWords || request.candidate in request.protectedWords) {
            return null
        }
        val n = simplified.length
        var hanCount = 0
        val hanIndexOfChar = IntArray(n) { -1 }
        for (i in 0 until n) {
            if (BertVocab.isCommonHan(simplified[i])) {
                hanIndexOfChar[i] = hanCount++
            }
        }
        if (hanCount < 3 || hanCount > SentenceGuessModels.MAX_CANDIDATE_CHARS) return null

        val protectedMask = computeProtectedMask(simplified, request.protectedWords, wordExists, wordWeight)
        val alignedSyllables = parseAlignedSyllables(request.reading, hanCount)

        data class SlotCand(val ch: Char, val gain: Double, val cost: Double)

        fun gatherSlot(idx: Int, pos: PositionLogits): List<SlotCand> {
            val orig = simplified[idx]
            val list = ArrayList<SlotCand>(8)
            list.add(SlotCand(orig, 0.0, 0.0))
            if (!BertVocab.isCommonHan(orig) || pos.topK.isEmpty()) return list
            val hi = hanIndexOfChar[idx]
            val typedSyl = if (hi >= 0) alignedSyllables?.getOrNull(hi) else null
            val origReadings = readingsProvider(orig)
            for (choice in pos.topK) {
                if (choice.char == orig || !BertVocab.isCommonHan(choice.char)) continue
                val gain = (choice.logProb - pos.origLogProb).toDouble()
                val prob = exp(choice.logProb.toDouble())
                if (gain < SPAN_MIN_CHAR_GAIN || prob < SPAN_MIN_CHAR_PROB) continue
                val cost = keystrokeCost(
                    typedSyl = typedSyl,
                    origReadings = origReadings,
                    altReadings = readingsProvider(choice.char),
                    inputKind = request.inputKind,
                    scheme = request.doublePinyinScheme,
                    neighbors = neighbors,
                )
                if (cost <= SPAN_MAX_CHAR_COST) {
                    list.add(SlotCand(choice.char, gain, cost))
                }
            }
            return list
        }

        var bestScore = Double.NEGATIVE_INFINITY
        var bestStart = -1
        var bestC0 = '\u0000'
        var bestC1 = '\u0000'
        var bestEdits = 0

        for (span in spans) {
            val sp = span.startIndex
            if (sp < 0 || sp + 1 >= n || protectedMask[sp] || protectedMask[sp + 1]) continue
            val c0s = gatherSlot(sp, span.first)
            val c1s = gatherSlot(sp + 1, span.second)
            val origWasWord = wordExists(simplified.substring(sp, sp + 2))
            for (a in c0s) {
                for (b in c1s) {
                    val changed = (if (a.ch != simplified[sp]) 1 else 0) +
                        (if (b.ch != simplified[sp + 1]) 1 else 0)
                    if (changed == 0) continue
                    val pairCost = a.cost + b.cost
                    if (pairCost > SPAN_MAX_PAIR_COST) continue
                    val pairWord = "${a.ch}${b.ch}"
                    if (!wordExists(pairWord)) continue
                    val pairScore = (a.gain + b.gain) - SPAN_COST_WEIGHT * pairCost -
                        (if (origWasWord) SPAN_ORIG_WORD_PENALTY else 0.0)
                    val minReq = if (changed == 2) SPAN_DUAL_ACCEPT_THRESHOLD else SPAN_SINGLE_ACCEPT_THRESHOLD
                    if (pairScore >= minReq && pairScore > bestScore) {
                        bestScore = pairScore
                        bestStart = sp
                        bestC0 = a.ch
                        bestC1 = b.ch
                        bestEdits = changed
                    }
                }
            }
        }

        if (bestEdits == 0 || bestStart < 0) return null
        val chars = simplified.toCharArray()
        chars[bestStart] = bestC0
        chars[bestStart + 1] = bestC1
        val guessedSimplified = String(chars)
        if (guessedSimplified == simplified) return null
        val finalText = if (request.traditional) {
            HanVariant.toTraditional(guessedSimplified)
        } else {
            guessedSimplified
        }
        if (finalText == request.candidate) return null
        return SentenceGuessResult(
            text = finalText,
            score = bestScore,
            edits = bestEdits,
        )
    }

    /** 阶段一（V4 双模型模式）：宽松召回 Pass 1 候选改写整句（单字及双字组合）。 */
    fun proposePass1(
        request: SentenceGuessRequest,
        positions: List<PositionLogits>,
        neighbors: Map<Char, List<Char>> = Correction.defaultNeighbors,
        readingsProvider: (Char) -> List<String> = ::tonelessReadingsOf,
        wordExists: ((String) -> Boolean)? = null,
        wordWeight: ((String) -> Long)? = null,
    ): List<GuessProposal> {
        val out = ArrayList<GuessProposal>()
        val simplified = HanVariant.toSimplified(request.candidate)
        if (simplified.length != positions.size) return out
        if (simplified in request.protectedWords || request.candidate in request.protectedWords) return out
        var hanCount = 0
        for (ch in simplified) if (BertVocab.isCommonHan(ch)) hanCount++
        if (hanCount < SentenceGuessModels.MIN_SYLLABLES || hanCount > SentenceGuessModels.MAX_CANDIDATE_CHARS) {
            return out
        }

        val protectedMask = computeProtectedMask(simplified, request.protectedWords, wordExists, wordWeight)
        val alignedSyllables = parseAlignedSyllables(request.reading, hanCount)
        val maxKeyCost = if (hanCount == 2) SHORT_MAX_KEY_COST else LONG_MAX_KEY_COST

        data class SingleEdit(val idx: Int, val ch: Char, val cost: Double, val cscScore: Double, val lex: Double)
        val singles = ArrayList<SingleEdit>()
        var hanCursor = 0
        for (i in simplified.indices) {
            val origChar = simplified[i]
            if (!BertVocab.isCommonHan(origChar)) continue
            val typedSyl = alignedSyllables?.getOrNull(hanCursor)
            hanCursor++
            if (protectedMask[i]) continue
            val pos = positions[i]
            if (pos.topK.isEmpty()) continue
            val origReadings = readingsProvider(origChar)
            val origInWord = formsKnownWordAt(simplified, i, origChar, wordExists)
            var addedAtI = 0
            for (choice in pos.topK) {
                if (choice.char == origChar || !BertVocab.isCommonHan(choice.char)) continue
                val gain = (choice.logProb - pos.origLogProb).toDouble()
                val prob = exp(choice.logProb.toDouble())
                if (gain < 0.8 || prob < 0.02) continue
                val cost = keystrokeCost(
                    typedSyl = typedSyl,
                    origReadings = origReadings,
                    altReadings = readingsProvider(choice.char),
                    inputKind = request.inputKind,
                    scheme = request.doublePinyinScheme,
                    neighbors = neighbors,
                )
                if (cost > maxKeyCost) continue
                val altInWord = formsKnownWordAt(simplified, i, choice.char, wordExists)
                val lex = when {
                    altInWord && !origInWord -> LEX_FORM_WORD_BONUS
                    !altInWord && origInWord -> -1.0
                    else -> 0.0
                }
                val cscScore = gain - KEY_COST_WEIGHT * cost + lex
                val chars = simplified.toCharArray()
                chars[i] = choice.char
                val propText = String(chars)
                out.add(
                    GuessProposal(
                        text = propText,
                        totalKeyCost = cost,
                        edits = 1,
                        lexAdj = lex,
                        cscConfidence = cscScore,
                        source = CandidateSource.MACBERT,
                        trustedDictionaryHit = wordExists?.invoke(propText) == true,
                    ),
                )
                singles.add(SingleEdit(i, choice.char, cost, cscScore, lex))
                if (++addedAtI >= 2) break
            }
        }

        singles.sortByDescending { it.cscScore }
        if (singles.size >= 2 && hanCount >= 4) {
            for (b in 1 until minOf(4, singles.size)) {
                if (singles[b].idx != singles[0].idx && singles[0].cost + singles[b].cost <= 2.2) {
                    val chars = simplified.toCharArray()
                    chars[singles[0].idx] = singles[0].ch
                    chars[singles[b].idx] = singles[b].ch
                    val propText = String(chars)
                    out.add(
                        GuessProposal(
                            text = propText,
                            totalKeyCost = singles[0].cost + singles[b].cost,
                            edits = 2,
                            lexAdj = singles[0].lex + singles[b].lex,
                            cscConfidence = (singles[0].cscScore + singles[b].cscScore) * 0.5,
                            source = CandidateSource.MACBERT,
                            trustedDictionaryHit = wordExists?.invoke(propText) == true,
                        ),
                    )
                    break
                }
            }
        }
        return out
    }

    /** 阶段一（V4 双模型模式）：宽松召回二阶段单字 `[MASK]` 与双字 `[MASK][MASK]` 候选改写整句。 */
    fun proposePass2(
        request: SentenceGuessRequest,
        singleMaskPositions: List<PositionLogits>,
        spans: List<SpanLogits>,
        neighbors: Map<Char, List<Char>> = Correction.defaultNeighbors,
        readingsProvider: (Char) -> List<String> = ::tonelessReadingsOf,
        wordExists: ((String) -> Boolean)? = null,
        wordWeight: ((String) -> Long)? = null,
    ): List<GuessProposal> {
        val out = ArrayList<GuessProposal>()
        val simplified = HanVariant.toSimplified(request.candidate)
        if (simplified in request.protectedWords || request.candidate in request.protectedWords) return out
        val n = simplified.length
        var hanCount = 0
        val hanIndexOfChar = IntArray(n) { -1 }
        for (i in 0 until n) {
            if (BertVocab.isCommonHan(simplified[i])) hanIndexOfChar[i] = hanCount++
        }
        if (hanCount < 3 || hanCount > SentenceGuessModels.MAX_CANDIDATE_CHARS) return out

        val protectedMask = computeProtectedMask(simplified, request.protectedWords, wordExists, wordWeight)
        val alignedSyllables = parseAlignedSyllables(request.reading, hanCount)

        if (singleMaskPositions.size == n) {
            for (i in 0 until n) {
                if (protectedMask[i] || hanIndexOfChar[i] < 0) continue
                val pos = singleMaskPositions[i]
                if (pos.topK.isEmpty()) continue
                val orig = simplified[i]
                val typedSyl = alignedSyllables?.getOrNull(hanIndexOfChar[i])
                val origReadings = readingsProvider(orig)
                val origInWord = formsKnownWordAt(simplified, i, orig, wordExists)
                var added = 0
                for (choice in pos.topK) {
                    if (choice.char == orig || !BertVocab.isCommonHan(choice.char)) continue
                    val gain = (choice.logProb - pos.origLogProb).toDouble()
                    val prob = exp(choice.logProb.toDouble())
                    if (gain < 1.5 || prob < 0.02) continue
                    val cost = keystrokeCost(
                        typedSyl = typedSyl,
                        origReadings = origReadings,
                        altReadings = readingsProvider(choice.char),
                        inputKind = request.inputKind,
                        scheme = request.doublePinyinScheme,
                        neighbors = neighbors,
                    )
                    if (cost > MASK_MAX_KEY_COST) continue
                    val altInWord = formsKnownWordAt(simplified, i, choice.char, wordExists)
                    val lex = when {
                        altInWord && !origInWord -> LEX_FORM_WORD_BONUS
                        !altInWord && origInWord -> -1.0
                        else -> 0.0
                    }
                    val chars = simplified.toCharArray()
                    chars[i] = choice.char
                    val propText = String(chars)
                    out.add(
                        GuessProposal(
                            text = propText,
                            totalKeyCost = cost,
                            edits = 1,
                            lexAdj = lex,
                            cscConfidence = gain - MASK_KEY_COST_WEIGHT * cost + lex,
                            source = CandidateSource.MACBERT,
                            trustedDictionaryHit = wordExists?.invoke(propText) == true,
                        ),
                    )
                    if (++added >= 3) break
                }
            }
        }

        if (wordExists != null) {
            data class SlotCand(val ch: Char, val gain: Double, val cost: Double)
            fun gatherSlot(idx: Int, pos: PositionLogits): List<SlotCand> {
                val orig = simplified[idx]
                val list = ArrayList<SlotCand>(8)
                list.add(SlotCand(orig, 0.0, 0.0))
                if (hanIndexOfChar[idx] < 0 || pos.topK.isEmpty()) return list
                val typedSyl = alignedSyllables?.getOrNull(hanIndexOfChar[idx])
                val origReadings = readingsProvider(orig)
                for (choice in pos.topK) {
                    if (choice.char == orig || !BertVocab.isCommonHan(choice.char)) continue
                    val gain = (choice.logProb - pos.origLogProb).toDouble()
                    val prob = exp(choice.logProb.toDouble())
                    if (gain < 1.5 || prob < 0.002) continue
                    val cost = keystrokeCost(
                        typedSyl = typedSyl,
                        origReadings = origReadings,
                        altReadings = readingsProvider(choice.char),
                        inputKind = request.inputKind,
                        scheme = request.doublePinyinScheme,
                        neighbors = neighbors,
                    )
                    if (cost <= SPAN_MAX_CHAR_COST) list.add(SlotCand(choice.char, gain, cost))
                }
                return list
            }
            for (span in spans) {
                val sp = span.startIndex
                if (sp < 0 || sp + 1 >= n || protectedMask[sp] || protectedMask[sp + 1]) continue
                val c0s = gatherSlot(sp, span.first)
                val c1s = gatherSlot(sp + 1, span.second)
                val origWasWord = wordExists(simplified.substring(sp, sp + 2))
                for (a in c0s) {
                    for (b in c1s) {
                        val changed = (if (a.ch != simplified[sp]) 1 else 0) +
                            (if (b.ch != simplified[sp + 1]) 1 else 0)
                        if (changed == 0) continue
                        val pairCost = a.cost + b.cost
                        if (pairCost > SPAN_MAX_PAIR_COST) continue
                        if (!wordExists("${a.ch}${b.ch}")) continue
                        val chars = simplified.toCharArray()
                        chars[sp] = a.ch
                        chars[sp + 1] = b.ch
                        val propText = String(chars)
                        out.add(
                            GuessProposal(
                                text = propText,
                                totalKeyCost = pairCost,
                                edits = changed,
                                lexAdj = if (origWasWord) -0.6 else LEX_FORM_WORD_BONUS,
                                cscConfidence = (a.gain + b.gain) - SPAN_COST_WEIGHT * pairCost,
                                source = CandidateSource.MACBERT,
                                trustedDictionaryHit = wordExists(propText),
                            ),
                        )
                    }
                }
            }
        }
        return out
    }

    /** 阶段一（零模型延迟）：对非保护位按同音高频字探测能新成 2～4 字词库词的改写（外卖/奶茶/游戏名纠错）。 */
    fun proposeHomophoneLexicon(
        request: SentenceGuessRequest,
        topCharsForSyllable: (String) -> List<Char>,
        readingsProvider: (Char) -> List<String> = ::tonelessReadingsOf,
        wordExists: ((String) -> Boolean)? = null,
        wordWeight: ((String) -> Long)? = null,
    ): List<GuessProposal> {
        val out = ArrayList<GuessProposal>()
        if (wordExists == null) return out
        val simplified = HanVariant.toSimplified(request.candidate)
        if (simplified in request.protectedWords || request.candidate in request.protectedWords) return out
        var hanCount = 0
        for (ch in simplified) if (BertVocab.isCommonHan(ch)) hanCount++
        if (hanCount < 3 || hanCount > SentenceGuessModels.MAX_CANDIDATE_CHARS) return out

        val protectedMask = computeProtectedMask(simplified, request.protectedWords, wordExists, wordWeight)
        val alignedSyllables = parseAlignedSyllables(request.reading, hanCount)
        var hanCursor = 0
        for (i in simplified.indices) {
            val orig = simplified[i]
            if (!BertVocab.isCommonHan(orig)) continue
            val typedSyl = alignedSyllables?.getOrNull(hanCursor)
            hanCursor++
            if (protectedMask[i]) continue
            val syls = if (typedSyl.isNullOrEmpty()) readingsProvider(orig) else listOf(typedSyl)
            val origInWord = formsKnownWordAt(simplified, i, orig, wordExists)
            var addedAtI = 0
            for (syl in syls) {
                for (alt in topCharsForSyllable(syl)) {
                    if (alt == orig || !formsKnownWordAt(simplified, i, alt, wordExists)) continue
                    val chars = simplified.toCharArray()
                    chars[i] = alt
                    val propText = String(chars)
                    out.add(
                        GuessProposal(
                            text = propText,
                            totalKeyCost = 0.0,
                            edits = 1,
                            lexAdj = if (origInWord) 0.0 else LEX_FORM_WORD_BONUS,
                            source = CandidateSource.HOMOPHONE_LEXICON,
                            trustedDictionaryHit = wordExists(propText),
                        ),
                    )
                    if (++addedAtI >= 3) break
                }
                if (addedAtI >= 3) break
            }
        }
        return out
    }

    /**
     * 阶段一（V5 零模型延迟键盘词格召回）：
     * 基于真实双拼原始键码或全拼音节，在 2 字（及 3~4 字专名）滑动窗口内生成同音词、
     * 单键邻键/模糊音词替换以及分词错位回补（如「明廷→明天」「挑起→天气」「匿名听→你明天」「河北奶茶→喝杯奶茶」），
     * 按窗口轮询均衡配额输出，避免高频窗口挤占其他窗口的候选名额。
     */
    fun proposeKeyboardLattice(
        request: SentenceGuessRequest,
        wordsForSyllables: (String) -> List<GuessSyllableWord>,
        topCharsForSyllable: (String) -> List<Char>,
        neighbors: Map<Char, List<Char>> = Correction.defaultNeighbors,
        readingsProvider: (Char) -> List<String> = ::tonelessReadingsOf,
        wordExists: ((String) -> Boolean)? = null,
        wordWeight: ((String) -> Long)? = null,
    ): List<GuessProposal> {
        val out = ArrayList<GuessProposal>()
        val simplified = HanVariant.toSimplified(request.candidate)
        if (simplified in request.protectedWords || request.candidate in request.protectedWords) return out
        val n = simplified.length
        var hanCount = 0
        val hanIndexOfChar = IntArray(n) { -1 }
        for (i in 0 until n) {
            if (BertVocab.isCommonHan(simplified[i])) hanIndexOfChar[i] = hanCount++
        }
        if (hanCount < SentenceGuessModels.MIN_SYLLABLES || hanCount > SentenceGuessModels.MAX_CANDIDATE_CHARS) {
            return out
        }

        val protectedMask = computeProtectedMask(simplified, request.protectedWords, wordExists, wordWeight)
        val isDp = request.inputKind == GuessInputKind.DOUBLE_PINYIN
        val keepSemi = isDp && request.doublePinyinScheme == DoublePinyinScheme.MICROSOFT
        val cleanRaw = buildString(request.rawInput.length) {
            for (ch in request.rawInput) {
                val lo = ch.lowercaseChar()
                if (lo in 'a'..'z' || (keepSemi && lo == ';')) append(lo)
            }
        }
        val alignedDp = isDp && cleanRaw.length == 2 * hanCount
        val alignedReading = parseAlignedSyllables(request.reading, hanCount)
        val splitFull: List<String>? = if (!isDp && alignedReading == null && cleanRaw.isNotEmpty()) {
            PinyinSegmenter.FULL_PINYIN.segment(cleanRaw)
                ?.takeIf { it.size == hanCount }
                ?.map { Syllables.canonicalFullPinyinSyllable(it) }
        } else {
            null
        }

        val syls = Array(n) { "" }
        val rawDp = Array(n) { "" }
        for (i in 0 until n) {
            val h = hanIndexOfChar[i]
            if (h < 0) continue
            val rds = readingsProvider(simplified[i])
            var s = ""
            if (alignedDp) {
                val code = cleanRaw.substring(2 * h, 2 * h + 2)
                rawDp[i] = code
                val dpSyls = DoublePinyin.syllablesOf(code, request.doublePinyinScheme)
                s = rds.firstOrNull { it in dpSyls }
                    ?: dpSyls.firstOrNull()?.let { Syllables.canonicalFullPinyinSyllable(it) }
                    ?: ""
            } else if (alignedReading != null && h < alignedReading.size && alignedReading[h].isNotEmpty()) {
                s = alignedReading[h]
            } else if (splitFull != null && h < splitFull.size && splitFull[h].isNotEmpty()) {
                s = splitFull[h]
            }
            if (s.isEmpty() && rds.isNotEmpty()) s = rds[0]
            syls[i] = s
        }

        data class NearSyl(val syl: String, val cost: Double)
        val maxSylCost = if (isDp) 0.76 else 1.40
        val nearSyls = Array<List<NearSyl>>(n) { emptyList() }
        for (i in 0 until n) {
            val base = syls[i]
            if (base.isEmpty()) continue
            val list = ArrayList<NearSyl>(16)
            list.add(NearSyl(base, 0.0))
            val rCode = rawDp[i]
            for (alt in Syllables.BASE) {
                if (alt == base) continue
                var c = syllablePairCost(
                    base,
                    alt,
                    request.inputKind,
                    request.doublePinyinScheme,
                    neighbors,
                )
                if (isDp && rCode.length == 2) {
                    val altDp = DoublePinyin.encodeSyllable(alt, request.doublePinyinScheme)
                    if (altDp.length == 2) {
                        when {
                            rCode == altDp -> c = 0.0
                            rCode[0] == altDp[0] && altDp[1] in neighbors[rCode[1]].orEmpty() ->
                                c = minOf(c, 0.55)
                            rCode[1] == altDp[1] && altDp[0] in neighbors[rCode[0]].orEmpty() ->
                                c = minOf(c, 0.60)
                        }
                    }
                }
                if (c <= maxSylCost) list.add(NearSyl(alt, c))
            }
            list.sortBy { it.cost }
            nearSyls[i] = if (list.size > 14) list.subList(0, 14) else list
        }

        data class RankedProp(
            val prop: GuessProposal,
            val rankScore: Double,
            val w0: Char = '\u0000',
            val w1: Char = '\u0000',
        )

        val homoBuckets = ArrayList<List<RankedProp>>()
        val neighBuckets = ArrayList<List<RankedProp>>()

        data class Repair(val start: Int, val word: String, val cost: Double, val edits: Int, val gain: Double)
        val repairs = ArrayList<Repair>()
        fun remember(start: Int, entry: GuessSyllableWord, original: Long, cost: Double, edits: Int) {
            if (n < 4 || entry.weight < 300 || cost > 0.7) return
            val gain = ln((entry.weight + 100.0) / (original + 100.0)) - 3.0 * cost
            if (gain >= 1.0) repairs.add(Repair(start, entry.word, cost, edits, gain))
        }

        fun isWord(s: String): Boolean = (wordExists?.invoke(s) == true) || ((wordWeight?.invoke(s) ?: 0L) > 0L)

        // 1. 2 字滑动窗口 + 分词错位回补
        for (i in 0 until n - 1) {
            if (hanIndexOfChar[i] < 0 || hanIndexOfChar[i + 1] < 0) continue
            if (protectedMask[i] && protectedMask[i + 1]) continue
            val origPair = simplified.substring(i, i + 2)
            val origWeight = wordWeight?.invoke(origPair) ?: 0L
            val origWasWord = isWord(origPair)
            val prevWasWord = i > 0 && isWord(simplified.substring(i - 1, i + 1))
            val nextWasWord = i + 2 < n && isWord(simplified.substring(i + 1, i + 3))

            val winHomo = ArrayList<RankedProp>()
            val winNeigh = ArrayList<RankedProp>()
            for (a in nearSyls[i]) {
                for (b in nearSyls[i + 1]) {
                    if (a.cost > 0.0 && b.cost > 0.0) continue
                    val totalCost = a.cost + b.cost
                    if (totalCost > maxSylCost) continue
                    val words = wordsForSyllables("${a.syl} ${b.syl}")
                    if (words.isEmpty()) continue
                    val lim = minOf(words.size, if (totalCost == 0.0) 3 else 4)
                    for (k in 0 until lim) {
                        val w = words[k]
                        if (w.word.length != 2) continue
                        if (totalCost == 0.0 && origWeight > 0L && w.weight * 50L < origWeight) continue
                        val w0 = w.word[0]
                        val w1 = w.word[1]
                        if (protectedMask[i] && w0 != simplified[i]) continue
                        if (protectedMask[i + 1] && w1 != simplified[i + 1]) continue
                        val edits = (if (w0 != simplified[i]) 1 else 0) +
                            (if (w1 != simplified[i + 1]) 1 else 0)
                        if (edits == 0) continue
                        if (k == 0 && (totalCost == 0.0 || (edits == 1 && origWasWord))) {
                            remember(i, w, origWeight, totalCost, edits)
                        }
                        val chars = simplified.toCharArray()
                        chars[i] = w0
                        chars[i + 1] = w1
                        val lexAdj = when {
                            !origWasWord -> LEX_FORM_WORD_BONUS
                            totalCost > 0.0 && origWeight >= 1000L && origWeight >= w.weight * 3L -> -1.5
                            else -> 0.0
                        }
                        val rank = (w.weight + 1L).toDouble() / (1.0 + 2.0 * totalCost)
                        val propText = String(chars)
                        val rp = RankedProp(
                            GuessProposal(
                                text = propText,
                                totalKeyCost = totalCost,
                                edits = edits,
                                lexAdj = lexAdj,
                                source = CandidateSource.KEYBOARD_LATTICE,
                                trustedDictionaryHit = isWord(propText),
                            ),
                            rank,
                            w0,
                            w1,
                        )
                        if (totalCost <= 0.01) winHomo.add(rp) else winNeigh.add(rp)
                    }
                }
            }

            fun sortDedup(src: List<RankedProp>, cap: Int): MutableList<RankedProp> {
                val sorted = src.sortedByDescending { it.rankScore }
                val clean = ArrayList<RankedProp>(cap + 4)
                val seenTxt = HashSet<String>(cap * 2)
                for (item in sorted) {
                    if (seenTxt.add(item.prop.text)) {
                        clean.add(item)
                        if (clean.size >= cap) break
                    }
                }
                return clean
            }

            val topHomo = sortDedup(winHomo, 2)
            val topNeigh = sortDedup(winNeigh, 4)

            fun addBoundaryRepairs(bucket: MutableList<RankedProp>, maxSeeds: Int) {
                val seeds = minOf(bucket.size, maxSeeds)
                val extras = ArrayList<RankedProp>()
                for (sIdx in 0 until seeds) {
                    val seed = bucket[sIdx]
                    if (prevWasWord && seed.w0 != simplified[i] && !protectedMask[i - 1] && syls[i - 1].isNotEmpty()) {
                        for (altPrev in topCharsForSyllable(syls[i - 1]).take(2)) {
                            if (altPrev == simplified[i - 1]) continue
                            val chars = simplified.toCharArray()
                            chars[i - 1] = altPrev
                            chars[i] = seed.w0
                            chars[i + 1] = seed.w1
                            val propText = String(chars)
                            extras.add(
                                RankedProp(
                                    GuessProposal(
                                        text = propText,
                                        totalKeyCost = seed.prop.totalKeyCost,
                                        edits = seed.prop.edits + 1,
                                        lexAdj = seed.prop.lexAdj,
                                        source = CandidateSource.KEYBOARD_LATTICE,
                                        trustedDictionaryHit = isWord(propText),
                                    ),
                                    seed.rankScore * 0.9,
                                    seed.w0,
                                    seed.w1,
                                ),
                            )
                        }
                    }
                    if (nextWasWord && seed.w1 != simplified[i + 1] && !protectedMask[i + 2] && syls[i + 2].isNotEmpty()) {
                        for (altNext in topCharsForSyllable(syls[i + 2]).take(2)) {
                            if (altNext == simplified[i + 2]) continue
                            val chars = simplified.toCharArray()
                            chars[i] = seed.w0
                            chars[i + 1] = seed.w1
                            chars[i + 2] = altNext
                            val propText = String(chars)
                            extras.add(
                                RankedProp(
                                    GuessProposal(
                                        text = propText,
                                        totalKeyCost = seed.prop.totalKeyCost,
                                        edits = seed.prop.edits + 1,
                                        lexAdj = seed.prop.lexAdj,
                                        source = CandidateSource.KEYBOARD_LATTICE,
                                        trustedDictionaryHit = isWord(propText),
                                    ),
                                    seed.rankScore * 0.9,
                                    seed.w0,
                                    seed.w1,
                                ),
                            )
                        }
                    }
                }
                bucket.addAll(extras)
            }
            addBoundaryRepairs(topNeigh, 2)
            addBoundaryRepairs(topHomo, 1)

            if (topHomo.isNotEmpty()) homoBuckets.add(topHomo)
            if (topNeigh.isNotEmpty()) neighBuckets.add(topNeigh)

            // 低频词可能是两个独立的高频字，叠词也可能没有整词词条。
            if (wordWeight != null && n >= 4 && !protectedMask[i] && !protectedMask[i + 1]) {
                val alternatives = ArrayList<RankedProp>()
                fun addPair(first: Char, second: Char) {
                    val edits = (if (first != simplified[i]) 1 else 0) +
                        (if (second != simplified[i + 1]) 1 else 0)
                    if (edits == 0) return
                    val text = simplified.replaceRange(i, i + 2, "$first$second")
                    alternatives.add(
                        RankedProp(
                            GuessProposal(
                                text = text,
                                totalKeyCost = 0.0,
                                edits = edits,
                                lexAdj = -0.6,
                                source = CandidateSource.KEYBOARD_LATTICE,
                                trustedDictionaryHit = isWord(text),
                            ),
                            0.0,
                        ),
                    )
                }
                if (origWeight in 1L until 300L) {
                    val first = topCharsForSyllable(syls[i]).firstOrNull()
                    val second = topCharsForSyllable(syls[i + 1]).firstOrNull()
                    if (first != null && second != null) addPair(first, second)
                } else if (!origWasWord && simplified[i] == simplified[i + 1] && syls[i] == syls[i + 1]) {
                    for (ch in topCharsForSyllable(syls[i]).take(3)) addPair(ch, ch)
                }
                if (alternatives.isNotEmpty()) homoBuckets.add(alternatives)
            }
        }

        // 2. 3~4 字窗口：修复专名与高频长词
        for (len in 3..4) {
            if (n < len) continue
            for (i in 0..(n - len)) {
                var allHan = true
                var allProt = true
                for (k in 0 until len) {
                    if (hanIndexOfChar[i + k] < 0 || syls[i + k].isEmpty()) {
                        allHan = false
                        break
                    }
                    if (!protectedMask[i + k]) allProt = false
                }
                if (!allHan || allProt) continue
                val origSpan = simplified.substring(i, i + len)
                val originalWeight = wordWeight?.invoke(origSpan) ?: 0L
                if (originalWeight >= 300L) continue

                val winLong = ArrayList<RankedProp>()
                fun trySpanKey(key: String, cost: Double) {
                    val w = wordsForSyllables(key).firstOrNull() ?: return
                    if (w.word == origSpan || w.word.length != len) return
                    var edits = 0
                    for (k in 0 until len) {
                        if (w.word[k] == simplified[i + k]) continue
                        if (protectedMask[i + k]) return
                        edits++
                    }
                    if (edits == 0 || edits > 2) return
                    remember(i, w, originalWeight, cost, edits)
                    val chars = simplified.toCharArray()
                    for (k in 0 until len) chars[i + k] = w.word[k]
                    val propText = String(chars)
                    winLong.add(
                        RankedProp(
                            GuessProposal(
                                text = propText,
                                totalKeyCost = cost,
                                edits = edits,
                                lexAdj = LEX_FORM_WORD_BONUS,
                                source = CandidateSource.KEYBOARD_LATTICE,
                                trustedDictionaryHit = isWord(propText),
                            ),
                            (w.weight + 1L).toDouble(),
                        ),
                    )
                }

                val exactKey = (0 until len).joinToString(" ") { syls[i + it] }
                trySpanKey(exactKey, 0.0)
                for (mod in 0 until len) {
                    for (alt in nearSyls[i + mod]) {
                        if (alt.cost <= 0.0 || alt.cost > 0.65) continue
                        val key = (0 until len).joinToString(" ") { if (it == mod) alt.syl else syls[i + it] }
                        trySpanKey(key, alt.cost)
                    }
                }
                if (winLong.isNotEmpty()) {
                    val best = winLong.sortedByDescending { it.rankScore }.take(2)
                    if (best[0].prop.totalKeyCost <= 0.01) homoBuckets.add(best) else neighBuckets.add(best)
                }
            }
        }

        // 两个不重叠的错误一起交给整句模型。最多四条组合，至多一次邻键改动。
        val seen = HashMap<String, Int>(32)
        repairs.sortByDescending { it.gain }
        val count = minOf(repairs.size, 8)
        combine@ for (i in 0 until count) {
            val a = repairs[i]
            for (j in i + 1 until count) {
                val b = repairs[j]
                if (a.cost > 0 && b.cost > 0) continue
                if (a.start + a.word.length > b.start && b.start + b.word.length > a.start) continue
                val chars = simplified.toCharArray()
                a.word.toCharArray(chars, a.start)
                b.word.toCharArray(chars, b.start)
                val text = String(chars)
                if (text in seen) continue
                seen[text] = out.size
                out.add(
                    GuessProposal(
                        text = text,
                        totalKeyCost = a.cost + b.cost,
                        edits = a.edits + b.edits,
                        lexAdj = 0.0,
                        source = CandidateSource.KEYBOARD_LATTICE,
                        trustedDictionaryHit = isWord(text),
                    ),
                )
                if (out.size >= 4) break@combine
            }
        }
        fun drainRoundRobin(buckets: List<List<RankedProp>>, limit: Int) {
            var added = 0
            var rank = 0
            while (added < limit) {
                var any = false
                for (b in buckets) {
                    if (rank >= b.size) continue
                    any = true
                    val p = b[rank].prop
                    if (p.text.isEmpty() || p.text == simplified) continue
                    val idx = seen[p.text]
                    if (idx == null) {
                        seen[p.text] = out.size
                        out.add(p)
                        if (++added >= limit) break
                    } else if (p.totalKeyCost < out[idx].totalKeyCost) {
                        out[idx] = p
                    }
                }
                if (!any) break
                rank++
            }
        }
        drainRoundRobin(homoBuckets, 10)
        drainRoundRobin(neighBuckets, 28 - out.size)
        return out
    }

    /** 阶段二（V4/V5 双模型终审）：结合 `msime` 现代中文重排模型输出的每字平均对数概率选出最优预测整句。 */
    fun selectBestReranked(
        request: SentenceGuessRequest,
        proposals: List<GuessProposal>,
        meanLogProbs: FloatArray,
    ): SentenceGuessResult? = selectBestRerankedDetailed(request, proposals, meanLogProbs).result

    /** 保留所有既有数值阈值，返回最优增量、胜出提案与拒绝原因。 */
    fun selectBestRerankedDetailed(
        request: SentenceGuessRequest,
        proposals: List<GuessProposal>,
        meanLogProbs: FloatArray,
    ): GuessRerankSelection {
        if (proposals.isEmpty()) {
            return GuessRerankSelection(null, 0.0, null, "empty_proposals")
        }
        if (meanLogProbs.size < proposals.size + 1) {
            return GuessRerankSelection(null, 0.0, null, "invalid_scores")
        }
        val simplified = HanVariant.toSimplified(request.candidate)
        val candLen = simplified.length
        if (candLen < SentenceGuessModels.MIN_SYLLABLES) {
            return GuessRerankSelection(null, 0.0, null, "too_short")
        }
        val isShort = candLen == 2
        val baseMean = meanLogProbs[0].toDouble()

        var bestDelta = Double.NEGATIVE_INFINITY
        var bestDeltaProp: GuessProposal? = null
        var anyPassedMinDelta = false
        var bestFinal = Double.NEGATIVE_INFINITY
        var bestProp: GuessProposal? = null
        for (i in proposals.indices) {
            val p = proposals[i]
            if (p.text.isEmpty() || p.text == simplified) continue
            val dTotal = (meanLogProbs[i + 1].toDouble() - baseMean) * candLen.toDouble()
            if (dTotal > bestDelta) {
                bestDelta = dTotal
                bestDeltaProp = p
            }
            val homophone = candLen >= 4 && p.edits == 1 && p.totalKeyCost == 0.0 && p.lexAdj >= 0.0
            val minDelta = when {
                isShort -> 3.5
                homophone -> 2.0
                p.edits >= 3 -> 6.5
                p.edits == 2 -> 4.8
                else -> 2.5
            }
            if (dTotal < minDelta) continue
            anyPassedMinDelta = true
            val finalScore = dTotal - 2.1 * p.totalKeyCost + p.lexAdj
            val thresh = when {
                isShort -> 3.8
                homophone -> 2.1
                p.edits >= 3 -> 7.0
                p.edits == 2 -> 5.0
                else -> 2.8
            }
            if (finalScore >= thresh && finalScore > bestFinal) {
                bestFinal = finalScore
                bestProp = p
            }
        }
        val reportedDelta = if (bestDelta.isFinite()) bestDelta else 0.0
        val chosen = bestProp
            ?: return GuessRerankSelection(
                result = null,
                bestDelta = reportedDelta,
                winningProposal = bestDeltaProp,
                rejectedReason = if (anyPassedMinDelta) "below_threshold" else "below_min_delta",
            )
        val finalText = if (request.traditional) {
            HanVariant.toTraditional(chosen.text)
        } else {
            chosen.text
        }
        if (finalText == request.candidate) {
            return GuessRerankSelection(null, reportedDelta, chosen, "unchanged")
        }
        return GuessRerankSelection(
            result = SentenceGuessResult(
                text = finalText,
                score = bestFinal,
                edits = chosen.edits,
            ),
            bestDelta = reportedDelta,
            winningProposal = chosen,
            rejectedReason = "accepted",
        )
    }

    private fun formsKnownWordAt(
        simplified: String,
        idx: Int,
        replacement: Char,
        wordExists: ((String) -> Boolean)?,
    ): Boolean {
        if (wordExists == null) return false
        val n = simplified.length
        val minStart = maxOf(0, idx - 3)
        for (start in minStart..idx) {
            for (len in 2..4) {
                val end = start + len
                if (end > n || end <= idx) continue
                val candidate = if (replacement == simplified[idx]) {
                    simplified.substring(start, end)
                } else {
                    buildString(len) {
                        for (k in start until end) {
                            append(if (k == idx) replacement else simplified[k])
                        }
                    }
                }
                if (wordExists(candidate)) return true
            }
        }
        return false
    }

    /** 计算把当前位置改成 [altReadings] 所对应的最小按键/近音代价，越小越贴近用户输入。 */
    fun keystrokeCost(
        typedSyl: String?,
        origReadings: List<String>,
        altReadings: List<String>,
        inputKind: GuessInputKind,
        scheme: DoublePinyinScheme = DoublePinyinScheme.XIAOHE,
        neighbors: Map<Char, List<Char>> = Correction.defaultNeighbors,
    ): Double {
        if (altReadings.isEmpty()) return UNRELATED_KEY_COST
        val sources = if (typedSyl.isNullOrEmpty()) origReadings else listOf(typedSyl)
        if (sources.isEmpty()) return UNRELATED_KEY_COST

        var best = UNRELATED_KEY_COST
        for (src in sources) {
            if (src.isEmpty()) continue
            for (alt in altReadings) {
                val c = syllablePairCost(src, alt, inputKind, scheme, neighbors)
                if (c < best) best = c
                if (best == 0.0) return 0.0
            }
        }
        return best
    }

    /** 两个去声调规范音节在当前输入方式下的按键/近音代价。 */
    fun syllablePairCost(
        src: String,
        alt: String,
        inputKind: GuessInputKind,
        scheme: DoublePinyinScheme = DoublePinyinScheme.XIAOHE,
        neighbors: Map<Char, List<Char>> = Correction.defaultNeighbors,
    ): Double {
        if (src == alt) return 0.0
        var best = UNRELATED_KEY_COST

        if (isFuzzyPair(src, alt)) {
            best = minOf(best, 0.35)
        }

        if (inputKind == GuessInputKind.DOUBLE_PINYIN) {
            // 双拼模式严格按双拼键位邻近度计分，防止全拼的跨键替换（如 qi↔di、tiao↔jiao）误穿透；
            // 仅对同声母单字母漏键（如 hua↔huai）保留中等容错代价。
            val dpSrc = DoublePinyin.encodeSyllable(src, scheme)
            val dpAlt = DoublePinyin.encodeSyllable(alt, scheme)
            best = minOf(best, doublePinyinCodeCost(dpSrc, dpAlt, neighbors))
            val (ia, _) = Syllables.split(src)
            val (ib, _) = Syllables.split(alt)
            if (ia == ib && fullPinyinEditCost(src, alt, neighbors) <= 0.90) {
                best = minOf(best, 1.15)
            }
            return best
        }

        val fullCost = fullPinyinEditCost(src, alt, neighbors)
        best = minOf(best, fullCost)

        if (inputKind == GuessInputKind.NINE_KEY) {
            val t9Src = t9DigitsOf(src)
            val t9Alt = t9DigitsOf(alt)
            val t9Cost = t9CodeCost(t9Src, t9Alt)
            best = minOf(best, t9Cost)
        }

        return best
    }

    /** 把带声调拼音（如 `cháng`、`lǚ`）洗成无声调规范全拼（`chang`、`lve`/`lv`）。 */
    fun stripToneMarks(reading: String): String {
        if (reading.isEmpty()) return ""
        val sb = StringBuilder(reading.length)
        for (ch in reading) {
            val mapped = when (ch) {
                'ā', 'á', 'ǎ', 'à', 'Ā', 'Á', 'Ǎ', 'À' -> 'a'
                'ē', 'é', 'ě', 'è', 'Ē', 'É', 'Ě', 'È' -> 'e'
                'ī', 'í', 'ǐ', 'ì', 'Ī', 'Í', 'Ǐ', 'Ì' -> 'i'
                'ō', 'ó', 'ǒ', 'ò', 'Ō', 'Ó', 'Ǒ', 'Ò' -> 'o'
                'ū', 'ú', 'ǔ', 'ù', 'Ū', 'Ú', 'Ǔ', 'Ù' -> 'u'
                'ǖ', 'ǘ', 'ǚ', 'ǜ', 'ü', 'Ǖ', 'Ǘ', 'Ǚ', 'Ǜ', 'Ü' -> 'v'
                'ń', 'ň', 'ǹ' -> 'n'
                'ḿ' -> 'm'
                in 'A'..'Z' -> ch.lowercaseChar()
                in 'a'..'z' -> ch
                else -> '\u0000'
            }
            if (mapped != '\u0000') sb.append(mapped)
        }
        val raw = sb.toString()
        if (raw.isEmpty()) return ""
        return Syllables.canonicalFullPinyinSyllable(raw)
    }

    /** 查单个汉字的去声调规范拼音列表（带内存缓存）。 */
    fun tonelessReadingsOf(ch: Char): List<String> = tonelessCache.computeIfAbsent(ch) { c ->
        val raw = HanziReadings.readingsOf(c)
        if (raw.isEmpty()) return@computeIfAbsent emptyList()
        val out = ArrayList<String>(raw.size)
        for (item in raw) {
            val clean = stripToneMarks(item)
            if (clean.isNotEmpty() && clean !in out) out.add(clean)
        }
        out
    }

    private fun parseAlignedSyllables(reading: String, expectedHan: Int): List<String>? {
        if (reading.isEmpty() || expectedHan <= 0) return null
        val parts = reading.trim().split(readingSeparator)
            .map { stripToneMarks(it) }
            .filter { it.isNotEmpty() }
        return if (parts.size == expectedHan) parts else null
    }

    private fun isFuzzyPair(a: String, b: String): Boolean {
        val (ia, fa) = Syllables.split(a)
        val (ib, fb) = Syllables.split(b)
        val initialSame = ia == ib
        val finalSame = fa == fb
        if (initialSame && (fa to fb) in FUZZY_FINAL_PAIRS) return true
        if (finalSame && (ia to ib) in FUZZY_INITIAL_PAIRS) return true
        if ((ia to ib) in FUZZY_INITIAL_PAIRS && (fa to fb) in FUZZY_FINAL_PAIRS) return true
        return false
    }

    private fun fullPinyinEditCost(
        a: String,
        b: String,
        neighbors: Map<Char, List<Char>>,
    ): Double {
        if (a == b) return 0.0
        val lenDiff = abs(a.length - b.length)
        if (lenDiff > 2) return UNRELATED_KEY_COST

        // 1. 等长：单键替换或相邻对调
        if (a.length == b.length) {
            var diff1 = -1
            var diff2 = -1
            var diffs = 0
            for (i in a.indices) {
                if (a[i] != b[i]) {
                    diffs++
                    if (diffs == 1) diff1 = i
                    else if (diffs == 2) diff2 = i
                    else break
                }
            }
            if (diffs == 1) {
                val c1 = a[diff1]
                val c2 = b[diff1]
                return if (c2 in neighbors[c1].orEmpty()) 0.70 else 1.35
            }
            if (diffs == 2 && diff2 == diff1 + 1 && a[diff1] == b[diff2] && a[diff2] == b[diff1]) {
                return 0.75
            }
        }

        // 2. 差 1 字母：漏键或多键（如 hua <-> huai）
        if (lenDiff == 1) {
            val shorter = if (a.length < b.length) a else b
            val longer = if (a.length < b.length) b else a
            var i = 0
            var j = 0
            var skipped = 0
            while (i < shorter.length && j < longer.length) {
                if (shorter[i] == longer[j]) {
                    i++
                    j++
                } else {
                    skipped++
                    if (skipped > 1) break
                    j++
                }
            }
            if (skipped <= 1) return 0.85
        }

        // 3. 标准 Damerau-Levenshtein <= 2（且共享声母或首字母，避免完全无关的两音节）
        if (a.isNotEmpty() && b.isNotEmpty() && a[0] == b[0]) {
            val d = damerauDistance(a, b)
            if (d == 2) return 1.95
        }
        return UNRELATED_KEY_COST
    }

    private fun doublePinyinCodeCost(
        a: String,
        b: String,
        neighbors: Map<Char, List<Char>>,
    ): Double {
        if (a == b) return 0.0
        if (a.length != 2 || b.length != 2) return UNRELATED_KEY_COST
        if (a[0] == b[1] && a[1] == b[0]) return 0.75
        if (a[0] == b[0]) {
            return if (b[1] in neighbors[a[1]].orEmpty()) 0.55 else 2.6
        }
        if (a[1] == b[1]) {
            return if (b[0] in neighbors[a[0]].orEmpty()) 0.55 else 2.6
        }
        return UNRELATED_KEY_COST
    }

    private fun t9DigitsOf(syllable: String): String = buildString(syllable.length) {
        for (ch in syllable) {
            val d = when (ch) {
                'a', 'b', 'c' -> '2'
                'd', 'e', 'f' -> '3'
                'g', 'h', 'i' -> '4'
                'j', 'k', 'l' -> '5'
                'm', 'n', 'o' -> '6'
                'p', 'q', 'r', 's' -> '7'
                't', 'u', 'v' -> '8'
                'w', 'x', 'y', 'z' -> '9'
                else -> '\u0000'
            }
            if (d != '\u0000') append(d)
        }
    }

    private fun t9CodeCost(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return UNRELATED_KEY_COST
        if (a == b) return 0.15
        if (abs(a.length - b.length) <= 1 && damerauDistance(a, b) == 1) return 0.75
        return UNRELATED_KEY_COST
    }

    private fun damerauDistance(a: String, b: String): Int {
        val m = a.length
        val n = b.length
        val dp = Array(m + 1) { IntArray(n + 1) }
        for (i in 0..m) dp[i][0] = i
        for (j in 0..n) dp[0][j] = j
        for (i in 1..m) {
            for (j in 1..n) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var best = minOf(dp[i - 1][j] + 1, dp[i][j - 1] + 1, dp[i - 1][j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    best = minOf(best, dp[i - 2][j - 2] + 1)
                }
                dp[i][j] = best
            }
        }
        return dp[m][n]
    }
}
