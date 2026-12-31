// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.handwriting

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import dev.yunluo.zheguang.core.AssociationTable
import dev.yunluo.zheguang.core.BertVocab
import dev.yunluo.zheguang.core.HanVariant
import dev.yunluo.zheguang.core.HanziReadings
import dev.yunluo.zheguang.core.OrtHeaderValidator
import dev.yunluo.zheguang.core.PredictionRanker
import dev.yunluo.zheguang.core.RerankerVocab
import dev.yunluo.zheguang.core.SentenceGuessModels
import dev.yunluo.zheguang.core.VoiceLmCorrector
import dev.yunluo.zheguang.engine.CandidateSource
import dev.yunluo.zheguang.engine.Correction
import dev.yunluo.zheguang.engine.DoublePinyinScheme
import dev.yunluo.zheguang.engine.GuessInputKind
import dev.yunluo.zheguang.engine.GuessProposal
import dev.yunluo.zheguang.engine.GuessRerankSelection
import dev.yunluo.zheguang.engine.GuessTrace
import dev.yunluo.zheguang.engine.PositionLogits
import dev.yunluo.zheguang.engine.SentenceGuessRequest
import dev.yunluo.zheguang.engine.SentenceGuessResult
import dev.yunluo.zheguang.engine.SentenceGuessScorer
import dev.yunluo.zheguang.engine.SpanLogits
import dev.yunluo.zheguang.engine.SentenceLexicon
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 推理进程内的「智能预测」双模型 ONNX/ORT 运行器（V4）。
 *
 * - 阶段一（CSC 编码器）：优先加载 `qideberta-csc-int8.onnx`，默认回落 `macbert4csc-int8.onnx`，
 *   结合词典同音成词生成多路候选改写整句；
 * - 阶段二（现代中文重排器，可选增强）：加载 `lm_step.ort`（msime 25M uint8），以最多 64 字多行聊天上文
 *   一次性对所有候选整句打分终审，兼具高召回与极低过纠。未安装重排模型时自动降级为单模型 V3。
 */
internal class SentenceGuessInference(private val context: Context) {

    private var environment: OrtEnvironment? = null
    private var session: OrtSession? = null
    private var vocab: BertVocab? = null
    private class PrefixKvCache(
        val contextText: String,
        val tokens: LongArray,
        val k: FloatArray,
        val v: FloatArray,
        val h: FloatArray,
        val z: FloatArray,
    )

    private var rerankerSession: OrtSession? = null
    private var rerankerVocab: RerankerVocab? = null
    private var prefixCache: PrefixKvCache? = null
    private var kvCacheEnabled: Boolean = true
    private var lexicon: SentenceLexicon? = null
    private var voiceLmCorrector: VoiceLmCorrector? = null
    private var loadedStamp: String = ""

    private var inputIdsName: String = "input_ids"
    private var attentionMaskName: String? = "attention_mask"
    private var tokenTypeIdsName: String? = "token_type_ids"
    private var outputName: String = "logits"

    @Volatile
    var lastGuessTrace: GuessTrace? = null
        private set

    @Synchronized
    fun isModelLoaded(): Boolean = session != null && vocab != null

    @Synchronized
    fun loadModel(): Boolean {
        val dir = File(context.filesDir, SentenceGuessModels.STORAGE_RELATIVE_DIR)
        val cscPair = SentenceGuessModels.resolveActiveCscPair(dir)
        if (cscPair == null) {
            release()
            return false
        }
        val (modelFile, vocabFile) = cscPair
        val stamp = "${modelFile.name}:${modelFile.length()}:${modelFile.lastModified()}:${vocabFile.length()}:${vocabFile.lastModified()}"
        if (session != null && vocab != null && stamp == loadedStamp) {
            loadReranker()
            return true
        }
        release()
        return try {
            val loadedVocab = BertVocab.load(vocabFile) ?: return false
            val env = environment ?: OrtEnvironment.getEnvironment().also { environment = it }
            val created = OrtSession.SessionOptions().use { options ->
                configureCpuSessionOptions(options)
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                env.createSession(modelFile.absolutePath, options)
            }
            val inputs = created.inputNames
            val idsName = inputs.firstOrNull { it.equals("input_ids", ignoreCase = true) }
                ?: inputs.firstOrNull()
                ?: run {
                    created.close()
                    return false
                }
            val maskName = inputs.firstOrNull { it.contains("mask", ignoreCase = true) }
            val typeName = inputs.firstOrNull { it.contains("type", ignoreCase = true) }
            val outName = created.outputNames.firstOrNull { it.equals("logits", ignoreCase = true) }
                ?: created.outputNames.firstOrNull()
                ?: run {
                    created.close()
                    return false
                }

            // 同步预热拼音表、繁简表与内置词表（用于 ≥3 字专名保护、双字跨度校验与同音高频成词）
            HanziReadings.warm()
            HanVariant.warm()
            if (lexicon == null) {
                loadDictAndHomophones()
            }

            session = created
            vocab = loadedVocab
            loadedStamp = stamp
            inputIdsName = idsName
            attentionMaskName = maskName
            tokenTypeIdsName = typeName
            outputName = outName
            loadReranker()
            true
        } catch (_: Throwable) {
            release()
            false
        }
    }

    /** 独立加载随包模型。智能预测的下载、开关和卸载只影响 CSC 会话。 */
    @Synchronized
    fun loadReranker(): Boolean {
        if (rerankerSession != null) return true
        return runCatching {
            val env = environment ?: OrtEnvironment.getEnvironment().also { environment = it }
            fun readAsset(name: String) = context.assets.open("rerank/" + name).bufferedReader().use { it.readText() }
            val rv = RerankerVocab.fromJsonStrings(
                readAsset(SentenceGuessModels.RERANKER_VOCAB_FILE_NAME),
                readAsset(SentenceGuessModels.RERANKER_CONFIG_FILE_NAME),
            ) ?: return false
            val bytes = context.assets.open("rerank/" + SentenceGuessModels.RERANKER_MODEL_FILE_NAME)
                .use { it.readBytes() }
            if (!OrtHeaderValidator.isValid(bytes, bytes.size.toLong())) return false
            val created = OrtSession.SessionOptions().use { options ->
                configureCpuSessionOptions(options)
                options.addConfigEntry("session.load_model_format", "ORT")
                env.createSession(bytes, options)
            }
            rerankerSession = created
            rerankerVocab = rv
            // 预热空上下文 BOS KV-Cache（P=0），避免首轮动态量化批次污染 BOS 隐状态导致跨次评分漂移
            val probe = if (rv.idOfChar('的') != rv.config.unkId) "的" else "一"
            runCatching { scoreRerankerBatch(env, created, rv, "", listOf(probe)) }
            true
        }.getOrDefault(false)
    }

    /**
     * 对候选列表执行因果 LM 批量打分，支持：
     * - 通过 [rightContext]（或 AIDL `context` 内 `\u001E` 编码段）进行双向句中插字打分
     *   `log P(c | L) + 0.65 * log P(R | L, c)`（与左上下文共用同一次 KV-Cache 前向）；
     * - 通过单元素哨兵 `WARM_SENTINEL` 在提交后异步预热前缀 KV-Cache；
     * - OOV 候选局部过滤：当个别生僻/手写候选不在词表时，仅跳过该条并赋有限保底分，不再整批作废。
     */
    @Synchronized
    fun rank(context: String, words: List<String>, rightContext: String = ""): FloatArray? {
        // 异步 KV-Cache 预热哨兵（不改 AIDL 接口即可跨进程预热）
        if (words.size == 1 && words[0] == SentenceGuessEngine.WARM_CONTEXT_SENTINEL) {
            return if (warmContext(context)) floatArrayOf(0f) else null
        }
        if (words.size !in 2..MAX_RANK_BATCH || !loadReranker()) return null
        val rv = rerankerVocab ?: return null
        val env = environment ?: return null
        val rrSession = rerankerSession ?: return null

        // 解包 AIDL 兼容编码的左/右上下文（若显式传了 rightContext 则优先使用）
        val splitIdx = context.indexOf(SentenceGuessEngine.RIGHT_CONTEXT_SEPARATOR)
        val leftCtx = if (splitIdx >= 0) context.substring(0, splitIdx) else context
        val effectiveRightRaw = if (rightContext.isNotEmpty()) {
            rightContext
        } else if (splitIdx >= 0) {
            context.substring(splitIdx + 1)
        } else {
            ""
        }

        // OOV 过滤：只把词表内合法候选送进 ONNX，单条 OOV 不再拖垮整批候选重排
        val validIndices = ArrayList<Int>(words.size)
        val validWords = ArrayList<String>(words.size)
        for (i in words.indices) {
            val w = words[i]
            if (w.length !in 1..SentenceGuessModels.MAX_CANDIDATE_CHARS) continue
            val simp = HanVariant.toSimplified(w)
            if (simp.isNotEmpty() && simp.all { rv.idOfChar(it) != rv.config.unkId }) {
                validIndices.add(i)
                validWords.add(simp)
            }
        }
        if (validWords.size < 2) return null

        val rightClean = dev.yunluo.zheguang.core.ModelContext.extractRightContext(
            textAfterCursor = effectiveRightRaw,
            maxChars = dev.yunluo.zheguang.core.ModelContext.RIGHT_CONTEXT_MAX_CHARS,
            isKnownChar = { ch -> rv.idOfChar(ch) != rv.config.unkId },
        )

        val validScores: FloatArray = if (rightClean.isNotEmpty()) {
            // 同一次 KV-Cache 前缀树前向中同时评分 [c_0..c_{n-1}] 与 [c_0+R..c_{n-1}+R]，
            // 按链式法则精准求得 (log P(c | L) + 0.65 * log P(R | L, c)) / |c|
            val n = validWords.size
            val combinedBatch = ArrayList<String>(n * 2)
            combinedBatch.addAll(validWords)
            for (w in validWords) combinedBatch.add(w + rightClean)
            val raw = scoreRerankerBatch(env, rrSession, rv, leftCtx, combinedBatch)
            if (raw != null && raw.size == n * 2) {
                val rLen = rightClean.length
                FloatArray(n) { i ->
                    val cLen = validWords[i].length
                    val logPc = raw[i] * cLen
                    val logPcR = raw[n + i] * (cLen + rLen)
                    val logPRGivenC = logPcR - logPc
                    // 两侧均按每字平均对数概率量纲对齐，避免 1 字与多字候选因右侧长度产生偏置
                    raw[i] + RIGHT_CONTEXT_WEIGHT * (logPRGivenC / rLen)
                }
            } else {
                scoreRerankerBatch(env, rrSession, rv, leftCtx, validWords) ?: return null
            }
        } else {
            scoreRerankerBatch(env, rrSession, rv, leftCtx, validWords) ?: return null
        }

        if (validIndices.size == words.size) return validScores
        var minValid = Float.POSITIVE_INFINITY
        for (s in validScores) {
            if (s.isFinite() && s < minValid) minValid = s
        }
        val oovFallback = if (minValid.isFinite()) {
            (minValid - OOV_SCORE_MARGIN).coerceAtLeast(OOV_SCORE_FLOOR)
        } else {
            OOV_SCORE_FLOOR
        }
        val full = FloatArray(words.size) { oovFallback }
        for (k in validIndices.indices) {
            full[validIndices[k]] = validScores[k]
        }
        return full
    }

    /** 异步预热左上下文的步进前缀 KV-Cache，使下一键进入重排时直接命中 `newCtx == 0`。 */
    @Synchronized
    fun warmContext(context: String): Boolean {
        if (context.isEmpty() || !loadReranker()) return false
        val rv = rerankerVocab ?: return false
        val env = environment ?: return false
        val rrSession = rerankerSession ?: return false
        val splitIdx = context.indexOf(SentenceGuessEngine.RIGHT_CONTEXT_SEPARATOR)
        val leftCtx = if (splitIdx >= 0) context.substring(0, splitIdx) else context
        val ctxSimp = HanVariant.toSimplified(leftCtx)
        val maxCtx = rv.config.contextChars.coerceIn(1, 128)
        val strided = dev.yunluo.zheguang.core.ModelContext.resolveStridedContext(
            contextSimplified = ctxSimp,
            cachedContext = prefixCache?.contextText,
            maxCtx = maxCtx,
            stride = KV_EVICT_STRIDE,
        )
        if (strided.isEmpty()) return false
        if (prefixCache?.contextText == strided) return true
        // 用单字高频词元作为极简探针，仅推进并缓存左侧前缀 KV 状态
        val probe = if (rv.idOfChar('的') != rv.config.unkId) "的" else "一"
        return scoreRerankerBatch(env, rrSession, rv, leftCtx, listOf(probe)) != null
    }

    /** 使用随包 `lm_step.ort` 对定稿语音文本执行同音/近音后处理纠错（不依赖可选 CSC 大模型）。 */
    @Synchronized
    fun correctVoiceText(
        text: String,
        protectedWords: Set<String>,
        personalPairs: Map<String, List<String>>,
        initialContext: String = "",
    ): String {
        if (text.length < 3 || !loadReranker()) return text
        val env = environment ?: return text
        val rrSession = rerankerSession ?: return text
        val rv = rerankerVocab ?: return text
        if (lexicon == null) {
            loadDictAndHomophones()
        }
        val dict = lexicon ?: return text
        val corrector = voiceLmCorrector ?: buildVoiceLmCorrector(dict, env, rrSession, rv).also {
            voiceLmCorrector = it
        }
        return corrector.correct(text, protectedWords, personalPairs, initialContext)
    }

    private fun buildVoiceLmCorrector(
        dict: SentenceLexicon,
        env: OrtEnvironment,
        rrSession: OrtSession,
        rv: RerankerVocab,
    ): VoiceLmCorrector {
        val adapter = object : VoiceLmCorrector.Lexicon {
            override fun charPinyin(ch: Char): String? = dict.charPinyinOf(ch)
            override fun exactWordPinyin(word: String): String? = dict.wordPinyinOf(word)
            override fun wordWeight(word: String): Int = dict.weightOf(word).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            override fun topCharsForSyllable(syllable: String): List<Char> = dict.topChars(syllable)
            override fun topWordsForPinyin(pinyinKey: String): List<VoiceLmCorrector.WeightedWord> =
                dict.homophones(pinyinKey).map { VoiceLmCorrector.WeightedWord(it.word, it.weight.toInt()) }
            override fun fourCharSuffixesForPrefix2(prefix2: String): List<String> = dict.fourCharSuffixes(prefix2)
            override fun assocTwoCharNext(prev2: String, limit: Int): List<String> = AssociationTable.twoCharNext(prev2, limit)
            override fun allSyllables(): Collection<String> = dict.allSyllables()
        }
        return VoiceLmCorrector(
            lexicon = adapter,
            scorer = { ctx, clauses -> scoreRerankerBatch(env, rrSession, rv, ctx, clauses) },
            inVocab = { s -> s.all { ch -> rv.idOfChar(ch) != rv.config.unkId } },
        )
    }

    @Synchronized
    fun close() {
        release()
        runCatching { rerankerSession?.close() }
        rerankerSession = null
        rerankerVocab = null
        voiceLmCorrector = null
        prefixCache = null
    }

    @Synchronized
    fun unloadModel() {
        release()
    }

    @Synchronized
    fun guess(
        candidate: String,
        rawInput: String,
        reading: String,
        precedingContext: String,
        inputKind: GuessInputKind,
        doublePinyinScheme: DoublePinyinScheme,
        traditional: Boolean,
        encodedNeighbors: String,
        protectedWords: Set<String>,
    ): String {
        val startNs = System.nanoTime()
        if (!SentenceGuessScorer.shouldTrigger(rawInput, candidate, inputKind)) {
            lastGuessTrace = GuessTrace(rawInput, candidate, 0, emptyMap(), false, 0.0, 0.0, 0, false, "not_triggered", 0.0)
            return ""
        }
        if (!loadModel()) {
            lastGuessTrace = GuessTrace(rawInput, candidate, 0, emptyMap(), false, 0.0, 0.0, 0, false, "model_unavailable", 0.0)
            return ""
        }
        val env = environment ?: return ""
        val activeSession = session ?: return ""
        val activeVocab = vocab ?: return ""

        val encoded = SentenceGuessScorer.encodeInput(
            vocab = activeVocab,
            candidate = candidate,
            precedingContext = precedingContext,
            appendTrailingPeriod = true,
        )
        val seqLen = encoded.inputIds.size
        val candLen = encoded.simplifiedCandidate.length
        if (seqLen < 4 || candLen == 0) return ""

        val positions1 = runForwardPass1(env, activeSession, activeVocab, encoded) ?: run {
            lastGuessTrace = GuessTrace(
                rawInput, candidate, 0, emptyMap(), false, 0.0, 0.0, 0, false,
                "csc_failed", (System.nanoTime() - startNs) / 1_000_000.0,
            )
            return ""
        }
        val neighbors = decodeNeighbors(encodedNeighbors).ifEmpty { Correction.defaultNeighbors }
        val dictionary = lexicon
        val wordExists = dictionary?.words?.let { it::contains }
        val wordWeight = dictionary?.let { it::weightOf }
        val request = SentenceGuessRequest(
            candidate = candidate,
            rawInput = rawInput,
            reading = reading,
            precedingContext = precedingContext,
            inputKind = inputKind,
            doublePinyinScheme = doublePinyinScheme,
            traditional = traditional,
            protectedWords = protectedWords,
        )

        val activeReranker = rerankerSession
        val activeRerankVocab = rerankerVocab
        val hasReranker = activeReranker != null && activeRerankVocab != null

        // 无重排模型时保持单模型 V3 快速路径
        if (!hasReranker) {
            SentenceGuessScorer.score(
                request = request,
                positions = positions1,
                neighbors = neighbors,
                maskPass = false,
                wordExists = wordExists,
                wordWeight = wordWeight,
            )?.let {
                lastGuessTrace = GuessTrace(
                    rawInput, candidate, 1, mapOf(CandidateSource.MACBERT to 1), false, 0.0, 0.0, it.edits, true,
                    "accepted", (System.nanoTime() - startNs) / 1_000_000.0,
                )
                return it.text
            }
        }

        // V5 双模型模式：
        // 1) 汇总「键盘词格召回 + MacBERT Pass 1 + 同音成词」（按窗口均衡配额，最多 32 条），
        //    由 msime 25M 一次前缀树终审；若已命中高置信整句直接返回（跳过 Pass 2 省 ~15ms）；
        // 2) 若首轮未命中强结果，再执行 MacBERT Pass 2 [MASK]/[MASK][MASK] 补全非邻键错字并二次重排。
        fun appendUnique(
            dest: MutableList<GuessProposal>,
            indexMap: MutableMap<String, Int>,
            list: List<GuessProposal>,
            maxTotal: Int,
        ) {
            for (p in list) {
                if (p.text.isEmpty() || p.text == encoded.simplifiedCandidate) continue
                val existingIdx = indexMap[p.text]
                if (existingIdx == null) {
                    if (dest.size >= maxTotal) continue
                    indexMap[p.text] = dest.size
                    dest.add(p)
                } else {
                    val cur = dest[existingIdx]
                    if (p.totalKeyCost < cur.totalKeyCost ||
                        (p.totalKeyCost == cur.totalKeyCost && p.lexAdj > cur.lexAdj)
                    ) {
                        dest[existingIdx] = p
                    }
                }
            }
        }

        val sourceCounts = LinkedHashMap<CandidateSource, Int>()
        var totalProposals = 0
        var rerankerUsed = false
        var bestSelection: GuessRerankSelection? = null

        fun recordSources(props: List<GuessProposal>) {
            totalProposals += props.size
            for (p in props) {
                sourceCounts[p.source] = (sourceCounts[p.source] ?: 0) + 1
            }
        }

        fun finishTrace(accepted: Boolean, res: SentenceGuessResult?, reason: String) {
            val win = bestSelection?.winningProposal
            lastGuessTrace = GuessTrace(
                guessInput = rawInput,
                baseCandidate = candidate,
                proposalCount = totalProposals,
                proposalSources = sourceCounts,
                rerankerUsed = rerankerUsed,
                rerankerBestDelta = bestSelection?.bestDelta ?: 0.0,
                keyCost = win?.totalKeyCost ?: 0.0,
                edits = res?.edits ?: (win?.edits ?: 0),
                accepted = accepted,
                rejectedReason = if (accepted) "accepted" else reason,
                latencyMs = (System.nanoTime() - startNs) / 1_000_000.0,
            )
        }

        fun rerankCandidates(props: List<GuessProposal>): GuessRerankSelection {
            if (props.isEmpty() || !hasReranker) {
                return GuessRerankSelection(null, 0.0, null, "empty_proposals")
            }
            val batchCands = ArrayList<String>(1 + props.size)
            batchCands.add(encoded.simplifiedCandidate)
            for (p in props) batchCands.add(p.text)
            rerankerUsed = true
            val scores = scoreRerankerBatch(
                env = env,
                rrSession = activeReranker,
                rrVocab = activeRerankVocab,
                precedingContext = precedingContext,
                cands = batchCands,
            ) ?: return GuessRerankSelection(null, 0.0, null, "reranker_failed")
            return SentenceGuessScorer.selectBestRerankedDetailed(request, props, scores)
        }

        val scoredIndex = HashMap<String, Int>(48)
        var bestSoFar: SentenceGuessResult? = null
        if (hasReranker) {
            val stage1Props = ArrayList<GuessProposal>(32)
            if (dictionary != null) {
                appendUnique(
                    stage1Props,
                    scoredIndex,
                    SentenceGuessScorer.proposeKeyboardLattice(
                        request = request,
                        wordsForSyllables = dictionary::homophones,
                        topCharsForSyllable = dictionary::topChars,
                        neighbors = neighbors,
                        wordExists = wordExists,
                        wordWeight = wordWeight,
                    ),
                    maxTotal = 26,
                )
            }
            appendUnique(
                stage1Props,
                scoredIndex,
                SentenceGuessScorer.proposePass1(
                    request = request,
                    positions = positions1,
                    neighbors = neighbors,
                    wordExists = wordExists,
                    wordWeight = wordWeight,
                ),
                maxTotal = 30,
            )
            if (dictionary != null) {
                appendUnique(
                    stage1Props,
                    scoredIndex,
                    SentenceGuessScorer.proposeHomophoneLexicon(
                        request = request,
                        topCharsForSyllable = dictionary::topChars,
                        wordExists = wordExists,
                        wordWeight = wordWeight,
                    ),
                    maxTotal = 32,
                )
            }
            recordSources(stage1Props)
            val sel1 = rerankCandidates(stage1Props)
            bestSelection = sel1
            bestSoFar = sel1.result
            if (bestSoFar != null && bestSoFar.score >= 4.0) {
                finishTrace(true, bestSoFar, "accepted")
                return bestSoFar.text
            }
        }

        // Pass 2：若首轮未产出强置信度改写，跳过受保护专名后合并最多 2 个单字 [MASK] + 2 个相邻双字 [MASK][MASK] 批量探测
        if (candLen >= 3 && activeVocab.maskId >= 0) {
            val protectedMask = SentenceGuessScorer.computeProtectedMask(
                simplifiedCandidate = encoded.simplifiedCandidate,
                protectedWords = protectedWords,
                wordExists = wordExists,
                wordWeight = wordWeight,
            )
            val suspicious = SentenceGuessScorer.selectSuspiciousPositions(
                simplifiedCandidate = encoded.simplifiedCandidate,
                pass1Positions = positions1,
                maxPositions = 4,
                protectedMask = protectedMask,
            )
            if (suspicious.isNotEmpty()) {
                val singles = suspicious.take(2)
                val spans = SentenceGuessScorer.selectSuspiciousSpans(
                    simplifiedCandidate = encoded.simplifiedCandidate,
                    suspicious = suspicious,
                    protectedMask = protectedMask,
                    maxSpans = 2,
                )
                val batchRes = runForwardMaskBatch(
                    env, activeSession, activeVocab, encoded, singles, spans,
                )
                if (batchRes != null) {
                    val (positions2, spanLogits) = batchRes
                    if (hasReranker) {
                        val p2All = SentenceGuessScorer.proposePass2(
                            request = request,
                            singleMaskPositions = positions2,
                            spans = spanLogits,
                            neighbors = neighbors,
                            wordExists = wordExists,
                            wordWeight = wordWeight,
                        )
                        val stage2Props = ArrayList<GuessProposal>(16)
                        val s2Index = HashMap<String, Int>(24)
                        for (p in p2All) {
                            if (p.text in scoredIndex) continue
                            appendUnique(stage2Props, s2Index, listOf(p), maxTotal = 16)
                        }
                        if (stage2Props.isNotEmpty()) {
                            recordSources(stage2Props)
                            val sel2 = rerankCandidates(stage2Props)
                            val best2 = sel2.result
                            if (best2 != null && (bestSoFar == null || best2.score > bestSoFar.score)) {
                                bestSoFar = best2
                                bestSelection = sel2
                            } else if (bestSoFar == null && sel2.bestDelta > (bestSelection?.bestDelta ?: Double.NEGATIVE_INFINITY)) {
                                bestSelection = sel2
                            }
                        }
                    } else {
                        val pass2Single = SentenceGuessScorer.score(
                            request = request,
                            positions = positions2,
                            neighbors = neighbors,
                            maskPass = true,
                            wordExists = wordExists,
                            wordWeight = wordWeight,
                        )
                        val pass2Span = SentenceGuessScorer.scoreSpans(
                            request = request,
                            spans = spanLogits,
                            neighbors = neighbors,
                            wordExists = wordExists,
                            wordWeight = wordWeight,
                        )
                        val chosen = if (pass2Span != null && (pass2Single == null || pass2Span.score >= pass2Single.score)) {
                            pass2Span
                        } else {
                            pass2Single
                        }
                        finishTrace(chosen != null, chosen, if (chosen != null) "accepted" else "csc_rejected")
                        return chosen?.text.orEmpty()
                    }
                }
            }
        }

        finishTrace(bestSoFar != null, bestSoFar, bestSelection?.rejectedReason ?: "no_proposal")
        return bestSoFar?.text.orEmpty()
    }

    private fun scoreRerankerBatch(
        env: OrtEnvironment,
        rrSession: OrtSession,
        rrVocab: RerankerVocab,
        precedingContext: String,
        cands: List<String>,
    ): FloatArray? {
        if (cands.isEmpty()) return null
        val cfg = rrVocab.config
        val ctxSimp = if (precedingContext.isEmpty()) "" else HanVariant.toSimplified(precedingContext)
        val maxCtx = cfg.contextChars.coerceIn(1, 128)
        // 16 字步进式 KV-Cache 窗口对齐：满窗后锚定在末尾 48 字，后续 16 次输入 100% 命中前缀缓存，消除 64 字滑动窗口 5x 延迟悬崖
        val trimmedCtx = dev.yunluo.zheguang.core.ModelContext.resolveStridedContext(
            contextSimplified = ctxSimp,
            cachedContext = prefixCache?.contextText,
            maxCtx = maxCtx,
            stride = KV_EVICT_STRIDE,
        )
        val ctxIds = LongArray(1 + trimmedCtx.length)
        ctxIds[0] = cfg.bosId
        for (i in trimmedCtx.indices) {
            ctxIds[i + 1] = rrVocab.idOfChar(trimmedCtx[i])
        }
        val mLen = ctxIds.size

        var maxLen = 1
        val bodies = ArrayList<LongArray>(cands.size)
        for (c in cands) {
            val arr = if (c.isEmpty()) longArrayOf(cfg.unkId) else LongArray(c.length) { rrVocab.idOfChar(c[it]) }
            if (arr.size > maxLen) maxLen = arr.size
            bodies.add(arr)
        }

        val prefIndex = LinkedHashMap<List<Long>, Int>()
        val prefixes = ArrayList<List<Long>>()
        for (b in bodies) {
            for (t in 1 until b.size) {
                val p = List(t) { b[it] }
                if (p !in prefIndex) {
                    prefIndex[p] = prefixes.size
                    prefixes.add(p)
                }
            }
        }
        val pCount = prefixes.size

        val lh = cfg.layers * cfg.heads
        val hd = cfg.headDim
        val width = cfg.width
        val cached = prefixCache
        val oldM = cached?.tokens?.size ?: 0
        val activeCache = if (kvCacheEnabled && cached != null && oldM > 0 &&
            cached.k.size == lh * oldM * hd &&
            cached.v.size == lh * oldM * hd &&
            cached.h.size == oldM * width &&
            cached.z.size == oldM
        ) {
            cached
        } else {
            null
        }
        val cacheValid = activeCache != null
        var common = 0
        if (activeCache != null) {
            val maxCommon = minOf(oldM, mLen)
            while (common < maxCommon && activeCache.tokens[common] == ctxIds[common]) {
                common++
            }
        }
        val exactCtxHit = cacheValid && common == mLen
        val needCacheUpdate = kvCacheEnabled && !exactCtxHit
        if (mLen - common + pCount == 0) {
            common = mLen - 1
        }
        val newCtx = mLen - common
        val totalNodes = newCtx + pCount
        val totalCols = common + totalNodes

        val kInArr: FloatArray?
        val vInArr: FloatArray?
        val hInArr: FloatArray?
        val zInArr: FloatArray?
        if (common > 0 && activeCache != null) {
            if (common == oldM) {
                kInArr = activeCache.k
                vInArr = activeCache.v
                hInArr = activeCache.h
                zInArr = activeCache.z
            } else {
                kInArr = FloatArray(lh * common * hd)
                vInArr = FloatArray(lh * common * hd)
                for (i in 0 until lh) {
                    System.arraycopy(activeCache.k, i * oldM * hd, kInArr, i * common * hd, common * hd)
                    System.arraycopy(activeCache.v, i * oldM * hd, vInArr, i * common * hd, common * hd)
                }
                hInArr = activeCache.h.copyOf(common * width)
                zInArr = activeCache.z.copyOf(common)
            }
        } else {
            kInArr = null
            vInArr = null
            hInArr = null
            zInArr = null
        }

        val nodes = LongArray(totalNodes)
        val positions = LongArray(totalNodes)
        for (i in 0 until newCtx) {
            nodes[i] = ctxIds[common + i]
            positions[i] = (common + i).toLong()
        }
        for (pi in prefixes.indices) {
            val p = prefixes[pi]
            nodes[newCtx + pi] = p.last()
            positions[newCtx + pi] = (mLen + p.size - 1).toLong()
        }

        val visible = Array(totalNodes) { BooleanArray(totalCols) }
        for (i in 0 until newCtx) {
            for (j in 0..(common + i)) visible[i][j] = true
        }
        for (pi in prefixes.indices) {
            val row = newCtx + pi
            for (j in 0 until mLen) visible[row][j] = true
            val p = prefixes[pi]
            for (qi in prefixes.indices) {
                val q = prefixes[qi]
                if (q.size <= p.size) {
                    var eq = true
                    for (k in q.indices) {
                        if (q[k] != p[k]) {
                            eq = false
                            break
                        }
                    }
                    if (eq) visible[row][mLen + qi] = true
                }
            }
        }

        val bCount = bodies.size
        val candMat = LongArray(bCount * maxLen)
        val stepsMat = LongArray(bCount * maxLen)
        val lengths = LongArray(bCount)
        for (i in 0 until bCount) {
            val b = bodies[i]
            lengths[i] = b.size.toLong()
            for (t in b.indices) {
                candMat[i * maxLen + t] = b[t]
                stepsMat[i * maxLen + t] = if (t == 0) {
                    (mLen - 1).toLong()
                } else {
                    (mLen + (prefIndex[List(t) { b[it] }] ?: 0)).toLong()
                }
            }
        }

        val tensors = LinkedHashMap<String, OnnxTensor>(10)
        return try {
            val kvShape = longArrayOf(cfg.layers.toLong(), cfg.heads.toLong(), common.toLong(), hd.toLong())
            val hShape = longArrayOf(common.toLong(), width.toLong())
            val zShape = longArrayOf(common.toLong())
            tensors["cache_k"] = if (kInArr != null) createFloatTensor(env, kInArr, kvShape) else createEmptyFloatTensor(env, kvShape)
            tensors["cache_v"] = if (vInArr != null) createFloatTensor(env, vInArr, kvShape) else createEmptyFloatTensor(env, kvShape)
            tensors["cache_h"] = if (hInArr != null) createFloatTensor(env, hInArr, hShape) else createEmptyFloatTensor(env, hShape)
            tensors["cache_z"] = if (zInArr != null) createFloatTensor(env, zInArr, zShape) else createEmptyFloatTensor(env, zShape)
            tensors["nodes"] = createLongTensor(env, nodes, longArrayOf(totalNodes.toLong()))
            tensors["positions"] = createLongTensor(env, positions, longArrayOf(totalNodes.toLong()))
            tensors["visible"] = OnnxTensor.createTensor(env, visible)
            tensors["candidates"] = createLongTensor(env, candMat, longArrayOf(bCount.toLong(), maxLen.toLong()))
            tensors["steps"] = createLongTensor(env, stepsMat, longArrayOf(bCount.toLong(), maxLen.toLong()))
            tensors["lengths"] = createLongTensor(env, lengths, longArrayOf(bCount.toLong()))

            val requested = if (needCacheUpdate) {
                setOf("scores", "next_k", "next_v", "next_h", "next_z")
            } else {
                setOf("scores")
            }
            rrSession.run(tensors, requested).use { result ->
                val outTensor = result.get("scores").orElse(null) as? OnnxTensor ?: return null
                val outBuf = outTensor.floatBuffer
                val scores = FloatArray(bCount)
                outBuf.get(scores, 0, bCount)

                if (needCacheUpdate) {
                    val tk = result.get("next_k").orElse(null) as? OnnxTensor
                    val tv = result.get("next_v").orElse(null) as? OnnxTensor
                    val th = result.get("next_h").orElse(null) as? OnnxTensor
                    val tz = result.get("next_z").orElse(null) as? OnnxTensor
                    if (tk != null && tv != null && th != null && tz != null) {
                        val dk = tk.info.shape
                        val dv = tv.info.shape
                        val dh = th.info.shape
                        val dz = tz.info.shape
                        val shapesOk = dk.size == 4 && dv.contentEquals(dk) &&
                            dk[0].toInt() == cfg.layers && dk[1].toInt() == cfg.heads && dk[3].toInt() == hd &&
                            dh.size == 2 && dh[0] == dk[2] && dh[1].toInt() == width &&
                            dz.size == 1 && dz[0] == dk[2]
                        if (shapesOk) {
                            val outLen = dk[2].toInt()
                            val bk = tk.floatBuffer
                            val bv = tv.floatBuffer
                            val bh = th.floatBuffer
                            val bz = tz.floatBuffer
                            if (outLen == totalCols) {
                                val nextK = FloatArray(lh * mLen * hd)
                                val nextV = FloatArray(lh * mLen * hd)
                                for (i in 0 until lh) {
                                    bk.position(i * outLen * hd)
                                    bk.get(nextK, i * mLen * hd, mLen * hd)
                                    bv.position(i * outLen * hd)
                                    bv.get(nextV, i * mLen * hd, mLen * hd)
                                }
                                val nextH = FloatArray(mLen * width)
                                bh.position(0)
                                bh.get(nextH, 0, mLen * width)
                                val nextZ = FloatArray(mLen)
                                bz.position(0)
                                bz.get(nextZ, 0, mLen)
                                prefixCache = PrefixKvCache(trimmedCtx, ctxIds, nextK, nextV, nextH, nextZ)
                            } else if (outLen == totalNodes) {
                                val nextK = FloatArray(lh * mLen * hd)
                                val nextV = FloatArray(lh * mLen * hd)
                                for (i in 0 until lh) {
                                    val dstOff = i * mLen * hd
                                    if (common > 0 && kInArr != null && vInArr != null) {
                                        System.arraycopy(kInArr, i * common * hd, nextK, dstOff, common * hd)
                                        System.arraycopy(vInArr, i * common * hd, nextV, dstOff, common * hd)
                                    }
                                    bk.position(i * outLen * hd)
                                    bk.get(nextK, dstOff + common * hd, newCtx * hd)
                                    bv.position(i * outLen * hd)
                                    bv.get(nextV, dstOff + common * hd, newCtx * hd)
                                }
                                val nextH = FloatArray(mLen * width)
                                val nextZ = FloatArray(mLen)
                                if (common > 0 && hInArr != null && zInArr != null) {
                                    System.arraycopy(hInArr, 0, nextH, 0, common * width)
                                    System.arraycopy(zInArr, 0, nextZ, 0, common)
                                }
                                bh.position(0)
                                bh.get(nextH, common * width, newCtx * width)
                                bz.position(0)
                                bz.get(nextZ, common, newCtx)
                                prefixCache = PrefixKvCache(trimmedCtx, ctxIds, nextK, nextV, nextH, nextZ)
                            }
                        }
                    }
                }
                scores
            }
        } catch (_: Throwable) {
            null
        } finally {
            for (tensor in tensors.values) {
                runCatching { tensor.close() }
            }
        }
    }

    private fun runForwardPass1(
        env: OrtEnvironment,
        activeSession: OrtSession,
        activeVocab: BertVocab,
        encoded: dev.yunluo.zheguang.engine.EncodedGuessInput,
    ): List<PositionLogits>? {
        val seqLen = encoded.inputIds.size
        val shape = longArrayOf(1L, seqLen.toLong())
        val tensors = LinkedHashMap<String, OnnxTensor>(3)
        return try {
            tensors[inputIdsName] = createLongTensor(env, encoded.inputIds, shape)
            attentionMaskName?.let { name ->
                tensors[name] = createLongTensor(env, encoded.attentionMask, shape)
            }
            tokenTypeIdsName?.let { name ->
                tensors[name] = createLongTensor(env, encoded.tokenTypeIds, shape)
            }
            activeSession.run(tensors, setOf(outputName)).use { result ->
                val outTensor = result.get(0) as? OnnxTensor ?: return null
                val outShape = outTensor.info.shape
                if (outShape.size != 3) return null
                val outSeq = outShape[1].toInt()
                val vocabDim = outShape[2].toInt()
                val candLen = encoded.simplifiedCandidate.length
                if (vocabDim <= 0 || encoded.candidateOffset + candLen > outSeq) return null

                val outBuf = outTensor.floatBuffer
                val row = FloatArray(vocabDim)
                val positions = ArrayList<PositionLogits>(candLen)
                for (i in 0 until candLen) {
                    val tokenPos = encoded.candidateOffset + i
                    val base = tokenPos * vocabDim
                    outBuf.position(base)
                    outBuf.get(row, 0, vocabDim)
                    val origId = encoded.inputIds[tokenPos].toInt()
                    positions.add(
                        SentenceGuessScorer.extractPositionTopK(
                            logitsRow = row,
                            origTokenId = origId,
                            vocab = activeVocab,
                            topK = 64,
                            minExtraGain = 1.0f,
                        ),
                    )
                }
                positions
            }
        } catch (_: Throwable) {
            null
        } finally {
            for (tensor in tensors.values) {
                runCatching { tensor.close() }
            }
        }
    }

    private fun runForwardMaskBatch(
        env: OrtEnvironment,
        activeSession: OrtSession,
        activeVocab: BertVocab,
        encoded: dev.yunluo.zheguang.engine.EncodedGuessInput,
        singles: List<Int>,
        spans: List<Int>,
    ): Pair<List<PositionLogits>, List<SpanLogits>>? {
        val batch = singles.size + spans.size
        if (batch == 0) return null
        val seqLen = encoded.inputIds.size
        val candLen = encoded.simplifiedCandidate.length
        val maskId = activeVocab.maskId.toLong()
        val batchIds = LongArray(batch * seqLen)
        val batchMask = LongArray(batch * seqLen) { 1L }
        val batchTypes = LongArray(batch * seqLen)
        for (k in singles.indices) {
            val maskPos = encoded.candidateOffset + singles[k]
            val offset = k * seqLen
            System.arraycopy(encoded.inputIds, 0, batchIds, offset, seqLen)
            batchIds[offset + maskPos] = maskId
        }
        for (k in spans.indices) {
            val rowIdx = singles.size + k
            val m0 = encoded.candidateOffset + spans[k]
            val offset = rowIdx * seqLen
            System.arraycopy(encoded.inputIds, 0, batchIds, offset, seqLen)
            batchIds[offset + m0] = maskId
            batchIds[offset + m0 + 1] = maskId
        }
        val shape = longArrayOf(batch.toLong(), seqLen.toLong())
        val tensors = LinkedHashMap<String, OnnxTensor>(3)
        return try {
            tensors[inputIdsName] = createLongTensor(env, batchIds, shape)
            attentionMaskName?.let { name ->
                tensors[name] = createLongTensor(env, batchMask, shape)
            }
            tokenTypeIdsName?.let { name ->
                tensors[name] = createLongTensor(env, batchTypes, shape)
            }
            activeSession.run(tensors, setOf(outputName)).use { result ->
                val outTensor = result.get(0) as? OnnxTensor ?: return null
                val outShape = outTensor.info.shape
                if (outShape.size != 3 || outShape[0].toInt() != batch) return null
                val outSeq = outShape[1].toInt()
                val vocabDim = outShape[2].toInt()
                if (vocabDim <= 0 || encoded.candidateOffset + candLen > outSeq) return null

                val outBuf = outTensor.floatBuffer
                val row = FloatArray(vocabDim)
                val empty = PositionLogits(-20f, emptyList(), false)
                val positions = MutableList(candLen) { empty }
                for (k in singles.indices) {
                    val candIdx = singles[k]
                    val tokenPos = encoded.candidateOffset + candIdx
                    val base = (k * outSeq + tokenPos) * vocabDim
                    outBuf.position(base)
                    outBuf.get(row, 0, vocabDim)
                    val origId = encoded.inputIds[tokenPos].toInt()
                    positions[candIdx] = SentenceGuessScorer.extractPositionTopK(
                        logitsRow = row,
                        origTokenId = origId,
                        vocab = activeVocab,
                        topK = 64,
                        minExtraGain = 1.5f,
                    )
                }
                val spanLogits = ArrayList<SpanLogits>(spans.size)
                for (k in spans.indices) {
                    val sp = spans[k]
                    val rowIdx = singles.size + k
                    val tp0 = encoded.candidateOffset + sp
                    val tp1 = tp0 + 1
                    outBuf.position((rowIdx * outSeq + tp0) * vocabDim)
                    outBuf.get(row, 0, vocabDim)
                    val first = SentenceGuessScorer.extractPositionTopK(
                        logitsRow = row,
                        origTokenId = encoded.inputIds[tp0].toInt(),
                        vocab = activeVocab,
                        topK = 64,
                        minExtraGain = 1.5f,
                    )
                    outBuf.position((rowIdx * outSeq + tp1) * vocabDim)
                    outBuf.get(row, 0, vocabDim)
                    val second = SentenceGuessScorer.extractPositionTopK(
                        logitsRow = row,
                        origTokenId = encoded.inputIds[tp1].toInt(),
                        vocab = activeVocab,
                        topK = 64,
                        minExtraGain = 1.5f,
                    )
                    spanLogits.add(SpanLogits(sp, first, second))
                }
                positions to spanLogits
            }
        } catch (_: Throwable) {
            null
        } finally {
            for (tensor in tensors.values) {
                runCatching { tensor.close() }
            }
        }
    }

    private fun loadDictAndHomophones() {
        lexicon = runCatching {
            context.assets.open(DICT_ASSET_PATH).bufferedReader().useLines {
                SentenceLexicon.read(it, prediction = true)
            }
        }.getOrNull()
    }

    private fun createEmptyFloatTensor(env: OrtEnvironment, shape: LongArray): OnnxTensor {
        val buf = ByteBuffer
            .allocateDirect(0)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        return OnnxTensor.createTensor(env, buf, shape)
    }

    private fun createFloatTensor(env: OrtEnvironment, data: FloatArray, shape: LongArray): OnnxTensor {
        val buf = ByteBuffer
            .allocateDirect(data.size * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        buf.put(data)
        buf.rewind()
        return OnnxTensor.createTensor(env, buf, shape)
    }

    private fun createLongTensor(env: OrtEnvironment, data: LongArray, shape: LongArray): OnnxTensor {
        val buf = ByteBuffer
            .allocateDirect(data.size * Long.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asLongBuffer()
        buf.put(data)
        buf.rewind()
        return OnnxTensor.createTensor(env, buf, shape)
    }

    private fun decodeNeighbors(encoded: String): Map<Char, List<Char>> {
        if (encoded.isEmpty()) return emptyMap()
        val body = encoded.removePrefix("~|")
        val result = HashMap<Char, List<Char>>(32)
        for (entry in body.split('|')) {
            if (entry.length < 3 || entry[1] != ':') continue
            val key = entry[0]
            val near = ArrayList<Char>(entry.length - 2)
            for (idx in 2 until entry.length) near.add(entry[idx])
            result[key] = near
        }
        return result
    }

    private fun release() {
        runCatching { session?.close() }
        session = null
        vocab = null
        lexicon = null
        voiceLmCorrector = null
        loadedStamp = ""
    }

    internal companion object {
        internal const val CPU_ARENA_ALLOCATOR_ENABLED = true
        internal const val INTER_OP_THREADS = 1
        internal val CPU_SESSION_CONFIG_ENTRIES: Map<String, String> = linkedMapOf(
            "session.intra_op.allow_spinning" to "1",
            "session.force_spinning_stop" to "1",
            "session.intra_op.spin_duration_us" to "500",
            "session.inter_op.allow_spinning" to "0",
        )

        /** 按设备逻辑核心数动态计算算子内线程数（8-10 核手机 4 线程，小核机型 2-3 线程）。 */
        internal fun resolveIntraOpThreads(
            availableProcessors: Int = Runtime.getRuntime().availableProcessors(),
        ): Int = (availableProcessors / 2).coerceIn(2, 4)

        /**
         * 配置端侧 CPU EP 会话参数（面向 ORT 1.28+ Arm KleidiAI SME2/i8mm 路径）：
         * - 启用 CPU Arena（配合 `:inference` 5 分钟空闲自动释放与 `TRIM_MEMORY_BACKGROUND` 回收）；
         * - 推理期间短时自旋（500us）并在 `Run()` 返回后强制停转，兼顾低延迟与空闲零耗电；
         * - 不启用 `mlas.enable_gemm_fastmath_arm64_bfloat16`，避免 CSC 精度退化。
         */
        internal fun configureCpuSessionOptions(
            options: OrtSession.SessionOptions,
            threads: Int = resolveIntraOpThreads(),
        ) {
            options.setCPUArenaAllocator(CPU_ARENA_ALLOCATOR_ENABLED)
            options.setIntraOpNumThreads(threads)
            options.setInterOpNumThreads(INTER_OP_THREADS)
            for ((key, value) in CPU_SESSION_CONFIG_ENTRIES) {
                options.addConfigEntry(key, value)
            }
        }

        private const val MAX_RANK_BATCH = 48
        private const val DICT_ASSET_PATH = "rime/zheguang_pinyin_26.dict.yaml"
        private const val KV_EVICT_STRIDE = dev.yunluo.zheguang.core.ModelContext.KV_CACHE_STRIDE
        private const val RIGHT_CONTEXT_WEIGHT = 0.65f
        private const val OOV_SCORE_MARGIN = 2.0f
        private const val OOV_SCORE_FLOOR = -12.0f
    }
}
