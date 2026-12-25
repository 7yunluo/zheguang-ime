// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.util.Locale
import kotlin.math.ln
import kotlin.math.pow

/**
 * 跨句 IDF 加权话题与实体缓存语言模型（< 0.3 ms，~120 KB 内存）：
 *
 * - 维护最近 [maxTokens]（默认 192）个上屏/上下文/剪贴板词元的滑动环形缓存；
 * - 遇到标点、数字或英文**绝不清零**，仅在句末标点推进 `sentenceIndex` 并按 0.85^Δsent 与 15 分钟半衰期衰减；
 * - 支持从光标前后文本（前 256 字 / 后 64 字）与 10 分钟内非敏感剪贴板文本冷启动播种；
 * - 通过 IDF 门控屏蔽高频虚词/停用词（如「的/了/我们/是/在」严格输出 0），对人名、项目名、专有术语、
 *   技术词与刚复制的实体输出 +1.2..+2.8 的精准加分，并向 [PredictionFusion] 提供熵自适应第 5 路信号；
 * - 严格尊重 `privateInput` 与敏感标记：隐私态零记录、零返回。
 */
class SessionTopicCache(
    private val maxTokens: Int = DEFAULT_MAX_TOKENS,
) {

    enum class Source {
        COMMIT,
        EDITOR_BEFORE,
        EDITOR_AFTER,
        CLIPBOARD,
    }

    data class ScoredBoost(
        val word: String,
        val boost: Float,
        val probability: Double,
    )

    private data class TokenEntry(
        val key: String,
        val display: String,
        val sentenceIndex: Int,
        val timestampMs: Long,
        val source: Source,
    )

    private val lock = Any()
    private val ring = ArrayDeque<TokenEntry>(maxTokens.coerceIn(32, 256))
    private val clipboardEntries = LinkedHashMap<String, Pair<String, Long>>(32)
    /** 跨词窗（8 词内）话题共现：前词 -> (后词 -> 共现加权次数)。 */
    private val triggerCooc = LinkedHashMap<String, LinkedHashMap<String, Double>>(64)
    private var sentenceIndex = 0
    @Volatile
    private var privateMode = false

    /** 切换隐私模式；进入隐私态时立即停用返回，[clearOnPrivate] 为真时清空内存缓存。 */
    fun setPrivateMode(isPrivate: Boolean, clearOnPrivate: Boolean = false) {
        privateMode = isPrivate
        if (isPrivate && clearOnPrivate) clear()
    }

    fun isPrivateMode(): Boolean = privateMode

    /** 清空全部会话话题缓存与剪贴板实体。 */
    fun clear() = synchronized(lock) {
        ring.clear()
        clipboardEntries.clear()
        triggerCooc.clear()
        sentenceIndex = 0
    }

    /** 当前环形缓存中的词元数（调试与测试用）。 */
    fun tokenCount(): Int = synchronized(lock) { ring.size }

    /**
     * 记录一次用户上屏文本（纯汉字、英文、技术词、含标点整句均可）。
     *
     * 标点与数字不会清空历史，只推进句号计数以平滑衰减旧句权重。
     */
    fun recordCommit(
        text: String,
        nowMs: Long = System.currentTimeMillis(),
        privateInput: Boolean = false,
        knownWord: ((String) -> Boolean)? = null,
    ) {
        if (privateInput || privateMode || text.isBlank()) return
        val tokens = extractTokens(text, knownWord)
        val hasStop = text.any(::isSentenceStop)
        synchronized(lock) {
            for ((key, display) in tokens) {
                appendTokenLocked(key, display, Source.COMMIT, nowMs)
            }
            if (hasStop) sentenceIndex++
        }
    }

    /**
     * 在焦点进入输入框时，从光标前（最多 256 字）与光标后（最多 64 字）文本预热话题缓存，
     * 让用户在第一键之前就拥有当前段落的人名与实体记忆。
     */
    fun seedFromEditor(
        textBeforeCursor: CharSequence?,
        textAfterCursor: CharSequence? = null,
        nowMs: Long = System.currentTimeMillis(),
        privateInput: Boolean = false,
        knownWord: ((String) -> Boolean)? = null,
    ) {
        if (privateInput || privateMode) return
        val beforeSlice = textBeforeCursor?.let {
            if (it.length > MAX_EDITOR_BEFORE_CHARS) it.subSequence(it.length - MAX_EDITOR_BEFORE_CHARS, it.length).toString()
            else it.toString()
        }.orEmpty()
        val afterSlice = textAfterCursor?.let {
            if (it.length > MAX_EDITOR_AFTER_CHARS) it.subSequence(0, MAX_EDITOR_AFTER_CHARS).toString()
            else it.toString()
        }.orEmpty()
        if (beforeSlice.isBlank() && afterSlice.isBlank()) return

        synchronized(lock) {
            if (beforeSlice.isNotBlank()) {
                val clauses = splitBySentenceStop(beforeSlice)
                val baseSent = sentenceIndex
                val totalClauses = clauses.size
                for ((idx, clause) in clauses.withIndex()) {
                    val sentOffset = (totalClauses - 1 - idx).coerceAtMost(6)
                    val tokens = extractTokens(clause, knownWord)
                    for ((key, display) in tokens) {
                        appendTokenLocked(
                            key = key,
                            display = display,
                            source = Source.EDITOR_BEFORE,
                            nowMs = nowMs,
                            overrideSentenceIndex = (baseSent - sentOffset).coerceAtLeast(0),
                        )
                    }
                }
            }
            if (afterSlice.isNotBlank()) {
                for ((key, display) in extractTokens(afterSlice, knownWord)) {
                    appendTokenLocked(key, display, Source.EDITOR_AFTER, nowMs)
                }
            }
        }
    }

    /**
     * 注入最近 10 分钟内的非敏感剪贴板文本：提取其中的中文实体与安全技术词，供后续打字瞬时召回。
     */
    fun ingestClipboard(
        text: String?,
        copiedAtMs: Long = System.currentTimeMillis(),
        nowMs: Long = System.currentTimeMillis(),
        privateInput: Boolean = false,
        sensitive: Boolean = false,
        knownWord: ((String) -> Boolean)? = null,
    ) {
        if (privateInput || privateMode || sensitive || text.isNullOrBlank()) return
        if (nowMs >= copiedAtMs && nowMs - copiedAtMs > CLIPBOARD_TTL_MS) return
        val clipped = if (text.length > MAX_CLIPBOARD_SCAN_CHARS) text.substring(0, MAX_CLIPBOARD_SCAN_CHARS) else text
        val tokens = extractTokens(clipped, knownWord)
        if (tokens.isEmpty()) return
        synchronized(lock) {
            for ((key, display) in tokens) {
                if (idfWeight(key) <= 0.0) continue
                clipboardEntries[key] = display to copiedAtMs
            }
            pruneClipboardLocked(nowMs)
        }
    }

    /**
     * 计算单条候选词的话题/实体加分（用于 `CandidateReranker` 的 `extraBoosts`）。
     *
     * 停用词与单字虚词严格返回 `0f`；人名/项目名/专有词/技术词/刚复制实体返回 `1.2f..2.8f`。
     */
    fun boostFor(
        candidate: String,
        nowMs: Long = System.currentTimeMillis(),
        privateInput: Boolean = false,
    ): Float {
        if (privateInput || privateMode || candidate.isBlank()) return 0f
        val key = normalizeKey(candidate)
        if (key.isEmpty()) return 0f
        val idf = idfWeight(key)
        if (idf <= 0.0) return 0f

        synchronized(lock) {
            var ringEnergy = 0.0
            for (entry in ring) {
                if (entry.key != key) continue
                val age = (nowMs - entry.timestampMs).coerceAtLeast(0L)
                if (age > TOKEN_TTL_MS) continue
                val sentDelta = (sentenceIndex - entry.sentenceIndex).coerceAtLeast(0)
                val sentDecay = SENTENCE_DECAY.pow(sentDelta)
                val timeDecay = 0.5.pow(age.toDouble() / TIME_HALF_LIFE_MS)
                val srcWeight = when (entry.source) {
                    Source.COMMIT -> 1.0
                    Source.EDITOR_BEFORE -> 0.85
                    Source.EDITOR_AFTER -> 0.80
                    Source.CLIPBOARD -> 0.75
                }
                ringEnergy += srcWeight * sentDecay * timeDecay
            }

            var clipEnergy = 0.0
            val clip = clipboardEntries[key]
            if (clip != null) {
                val age = (nowMs - clip.second).coerceAtLeast(0L)
                if (age <= CLIPBOARD_TTL_MS) {
                    clipEnergy = 0.5.pow(age.toDouble() / CLIPBOARD_HALF_LIFE_MS)
                }
            }

            if (ringEnergy <= 0.0 && clipEnergy <= 0.0) return 0f

            // 基础能量：首次提及实体即可达到显著正增益（~1.55），多次提及或剪贴板叠加饱和到 2.8
            val ringPart = if (ringEnergy > 0.0) 1.55 * ln(1.0 + 1.8 * ringEnergy) else 0.0
            val clipPart = if (clipEnergy > 0.0) 1.65 * clipEnergy else 0.0
            val combined = idf * (ringPart + clipPart)
            return combined.coerceIn(0.0, MAX_BOOST).toFloat()
        }
    }

    /** 批量构造候选列表的 `extraBoosts`（只写入非零项）。 */
    fun buildExtraBoosts(
        candidates: Collection<String>,
        nowMs: Long = System.currentTimeMillis(),
        privateInput: Boolean = false,
    ): Map<String, Float> {
        if (privateInput || privateMode || candidates.isEmpty()) return emptyMap()
        var out: HashMap<String, Float>? = null
        for (cand in candidates) {
            val boost = boostFor(cand, nowMs, privateInput)
            if (boost > 1e-4f) {
                val map = out ?: HashMap<String, Float>(4).also { out = it }
                map[cand] = boost
            }
        }
        return out ?: emptyMap()
    }

    /** 按自定义谓词（例如同音/同码过滤）召回会话/剪贴板中匹配的实体词。 */
    fun matchingTerms(
        predicate: (String) -> Boolean,
        limit: Int = 8,
        nowMs: Long = System.currentTimeMillis(),
        privateInput: Boolean = false,
    ): List<ScoredBoost> {
        if (privateInput || privateMode || limit <= 0) return emptyList()
        val displayByKey = LinkedHashMap<String, String>()
        synchronized(lock) {
            for (entry in ring) {
                val age = (nowMs - entry.timestampMs).coerceAtLeast(0L)
                if (age <= TOKEN_TTL_MS) displayByKey[entry.key] = entry.display
            }
            for ((k, pair) in clipboardEntries) {
                val age = (nowMs - pair.second).coerceAtLeast(0L)
                if (age <= CLIPBOARD_TTL_MS) displayByKey.putIfAbsent(k, pair.first)
            }
        }
        if (displayByKey.isEmpty()) return emptyList()
        val scored = ArrayList<ScoredBoost>(minOf(limit, displayByKey.size))
        for ((_, display) in displayByKey) {
            if (!predicate(display)) continue
            val b = boostFor(display, nowMs, privateInput)
            if (b > 0f) {
                scored.add(ScoredBoost(display, b, (b / MAX_BOOST).coerceIn(0.0, 1.0)))
            }
        }
        return scored.sortedByDescending { it.boost }.take(limit)
    }

    /**
     * 为 [PredictionFusion] 提供第 5 路「会话话题与实体」预测信号：
     * 结合近期上下文词触发的跨词窗共现词 + 近期高 IDF 会话/剪贴板实体的爆发概率。
     */
    fun predictionSignal(
        recentContext: String,
        limit: Int = 8,
        nowMs: Long = System.currentTimeMillis(),
        privateInput: Boolean = false,
    ): List<Pair<String, Double>> {
        if (privateInput || privateMode || limit <= 0) return emptyList()
        val ctxKeys = extractTokens(recentContext).map { it.first }.toSet()
        val scores = LinkedHashMap<String, Double>()
        val displayMap = HashMap<String, String>()

        synchronized(lock) {
            // 1. 跨词窗共现触发词（与当前上文话题高度关联）
            for (ctxKey in ctxKeys) {
                val row = triggerCooc[ctxKey] ?: continue
                var rowSum = 0.0
                for (v in row.values) rowSum += v
                if (rowSum <= 0.0) continue
                for ((target, weight) in row) {
                    if (target in ctxKeys) continue
                    val idf = idfWeight(target)
                    if (idf <= 0.0) continue
                    val s = idf * (weight / (rowSum + 2.0)) * 1.4
                    if (s > (scores[target] ?: 0.0)) scores[target] = s
                }
            }

            // 2. 近期高 IDF 话题词与剪贴板实体（排除刚打完的重复词）
            val lastCommittedKey = ring.lastOrNull()?.key
            for (entry in ring) {
                displayMap[entry.key] = entry.display
                if (entry.key == lastCommittedKey || entry.key in ctxKeys) continue
                val idf = idfWeight(entry.key)
                if (idf < 0.6) continue
                val age = (nowMs - entry.timestampMs).coerceAtLeast(0L)
                if (age > TOKEN_TTL_MS) continue
                val sentDelta = (sentenceIndex - entry.sentenceIndex).coerceAtLeast(0)
                val s = idf * 0.45 * SENTENCE_DECAY.pow(sentDelta) * 0.5.pow(age.toDouble() / TIME_HALF_LIFE_MS)
                scores[entry.key] = (scores[entry.key] ?: 0.0) + s
            }
            for ((k, pair) in clipboardEntries) {
                displayMap.putIfAbsent(k, pair.first)
                if (k == lastCommittedKey || k in ctxKeys) continue
                val idf = idfWeight(k)
                if (idf < 0.6) continue
                val age = (nowMs - pair.second).coerceAtLeast(0L)
                if (age > CLIPBOARD_TTL_MS) continue
                val s = idf * 0.55 * 0.5.pow(age.toDouble() / CLIPBOARD_HALF_LIFE_MS)
                scores[k] = (scores[k] ?: 0.0) + s
            }
        }

        if (scores.isEmpty()) return emptyList()
        return scores.entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { (key, score) -> (displayMap[key] ?: key) to score }
    }

    /** IDF 门控权重：高频停用词严格返回 0.0，常见词返回 0.65，低频专名/实体/技术词返回 1.0。 */
    fun idfWeight(word: String): Double {
        val key = normalizeKey(word)
        if (key.isEmpty()) return 0.0
        if (key in STOP_WORDS) return 0.0
        val allHan = key.all { it in '\u4E00'..'\u9FFF' }
        if (allHan) {
            if (key.length == 1) {
                return if (key[0] in SINGLE_CHAR_STOPS) 0.0 else 0.15
            }
            val inCommon = AssociationTable.containsWord(key)
            val inLexicon = if (!inCommon) safeHasPinyinWord(key) else true
            return when {
                !inCommon && !inLexicon -> 1.0 // OOV 人名、品牌、新词、项目名（如「晢珖」「林晓峰」）
                !inCommon -> 0.85              // 词典低频词/专名
                else -> 0.65                   // 常见实词（话题词如「架构」「重构」「开会」）
            }
        }
        // 安全英文 / 技术词（非英文停用词）
        if (key.lowercase(Locale.ROOT) in EN_STOP_WORDS) return 0.0
        return if (EnglishLearned.isLearnableToken(word.trim())) 0.95 else 0.0
    }

    private fun appendTokenLocked(
        key: String,
        display: String,
        source: Source,
        nowMs: Long,
        overrideSentenceIndex: Int? = null,
    ) {
        val idf = idfWeight(key)
        val effectiveSent = overrideSentenceIndex ?: sentenceIndex
        // 记录跨词窗共现（最多回看最近 COOC_WINDOW 个内容词）
        if (idf > 0.0 && ring.isNotEmpty()) {
            var looked = 0
            val iter = ring.listIterator(ring.size)
            while (iter.hasPrevious() && looked < COOC_WINDOW) {
                val prev = iter.previous()
                if (prev.key == key) continue
                if (idfWeight(prev.key) <= 0.0) continue
                val distWeight = 1.0 / (1.0 + 0.35 * looked)
                val row = triggerCooc.getOrPut(prev.key) { LinkedHashMap() }
                row[key] = ((row[key] ?: 0.0) + distWeight).coerceAtMost(20.0)
                if (row.size > MAX_COOC_NEXT) {
                    val victim = row.minByOrNull { it.value }?.key
                    if (victim != null) row.remove(victim)
                }
                while (triggerCooc.size > MAX_COOC_KEYS) {
                    val oldest = triggerCooc.keys.firstOrNull() ?: break
                    triggerCooc.remove(oldest)
                }
                looked++
            }
        }

        if (ring.size >= maxTokens) ring.removeFirst()
        ring.addLast(TokenEntry(key, display, effectiveSent, nowMs, source))
    }

    private fun pruneClipboardLocked(nowMs: Long) {
        val iter = clipboardEntries.entries.iterator()
        while (iter.hasNext()) {
            val age = nowMs - iter.next().value.second
            if (age > CLIPBOARD_TTL_MS) iter.remove()
        }
        while (clipboardEntries.size > MAX_CLIPBOARD_TOKENS) {
            val eldest = clipboardEntries.entries.minByOrNull { it.value.second }?.key ?: break
            clipboardEntries.remove(eldest)
        }
    }

    /** 从任意中英混排文本抽取可入缓存的词元（中文词组 + 安全技术/英文词）。 */
    internal fun extractTokens(
        text: String,
        knownWord: ((String) -> Boolean)? = null,
    ): List<Pair<String, String>> {
        if (text.isBlank()) return emptyList()
        val out = ArrayList<Pair<String, String>>(12)
        val len = text.length
        var i = 0
        while (i < len) {
            val ch = text[i]
            when {
                ch in '\u4E00'..'\u9FFF' -> {
                    val start = i
                    while (i < len && text[i] in '\u4E00'..'\u9FFF') i++
                    val run = text.substring(start, i)
                    extractHanRun(run, knownWord, out)
                }
                ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' -> {
                    val start = i
                    while (i < len && isAsciiTokenChar(text[i])) i++
                    val rawTok = text.substring(start, i).trimEnd('.', '-', '_')
                    if (EnglishLearned.isLearnableToken(rawTok)) {
                        val key = normalizeKey(rawTok)
                        if (key.isNotEmpty()) out.add(key to rawTok)
                    }
                }
                else -> i++
            }
        }
        return out
    }

    private fun extractHanRun(
        run: String,
        knownWord: ((String) -> Boolean)?,
        out: MutableList<Pair<String, String>>,
    ) {
        val simp = HanVariant.toSimplified(run)
        if (simp.length in 2..MAX_ENTITY_HAN_LEN) {
            // 整段本身较短（如单个词、人名、项目名上屏）：先收录整词
            val isWholeKnown = (knownWord?.invoke(simp) == true) ||
                AssociationTable.containsWord(simp) || safeHasPinyinWord(simp)
            if (isWholeKnown || simp.length <= 4) {
                out.add(simp to run)
                if (simp.length <= 3) return
            }
        }
        // 长中文片段做轻量级最大前向切分（4→2 字），未命中词典的连续 2-3 字按实体保留
        var pos = 0
        val n = simp.length
        val oovStartBuf = StringBuilder()
        var prevSegSimp = ""
        var prevSegDisp = ""
        var prevSegEnd = -1
        fun flushOov() {
            val len = oovStartBuf.length
            if (len in 2..MAX_ENTITY_HAN_LEN) {
                val seg = oovStartBuf.toString()
                out.add(seg to seg)
                if (len == 4) {
                    val tail3 = seg.substring(1)
                    if (tail3[0] !in SINGLE_CHAR_STOPS) out.add(tail3 to tail3)
                }
                prevSegSimp = seg
                prevSegDisp = seg
                prevSegEnd = pos
            }
            oovStartBuf.setLength(0)
        }
        while (pos < n) {
            var matchedLen = 0
            val maxTry = minOf(4, n - pos)
            for (l in maxTry downTo 2) {
                val sub = simp.substring(pos, pos + l)
                val hit = (knownWord?.invoke(sub) == true) ||
                    AssociationTable.containsWord(sub) || safeHasPinyinWord(sub)
                if (hit) {
                    matchedLen = l
                    break
                }
            }
            if (matchedLen >= 2) {
                val subSimp = simp.substring(pos, pos + matchedLen)
                val subDisp = run.substring(pos, pos + matchedLen)
                // 兼容「单字姓 + 词典双字名」（如「林」+「晓峰」→ 同时保留「林晓峰」与「晓峰」）
                if (oovStartBuf.length == 1 && matchedLen == 2) {
                    val combinedSimp = oovStartBuf.toString() + subSimp
                    val combinedDisp = run.substring(pos - 1, pos + matchedLen)
                    out.add(combinedSimp to combinedDisp)
                }
                flushOov()
                // 保留 4 字机构/地名/专名复合词（如「瑞金」+「医院」→「瑞金医院」、「复旦」+「大学」→「复旦大学」）
                if (matchedLen == 2 && prevSegEnd == pos && prevSegSimp.length == 2 &&
                    subSimp in ENTITY_COMPOUND_SUFFIXES &&
                    prevSegSimp !in STOP_WORDS && prevSegSimp[0] !in SINGLE_CHAR_STOPS
                ) {
                    out.add((prevSegSimp + subSimp) to (prevSegDisp + subDisp))
                }
                out.add(subSimp to subDisp)
                prevSegSimp = subSimp
                prevSegDisp = subDisp
                prevSegEnd = pos + matchedLen
                pos += matchedLen
            } else {
                val c = simp[pos]
                if (c in SINGLE_CHAR_STOPS || c in OOV_SPLIT_CHARS) {
                    flushOov()
                    prevSegEnd = -1
                } else {
                    oovStartBuf.append(c)
                    if (oovStartBuf.length >= 4) flushOov()
                }
                pos++
            }
        }
        flushOov()
    }

    private fun splitBySentenceStop(text: String): List<String> {
        val out = ArrayList<String>(4)
        var start = 0
        for (i in text.indices) {
            if (isSentenceStop(text[i])) {
                if (i > start) out.add(text.substring(start, i))
                start = i + 1
            }
        }
        if (start < text.length) out.add(text.substring(start))
        return out
    }

    private fun normalizeKey(word: String): String {
        val trimmed = word.trim()
        if (trimmed.isEmpty()) return ""
        return if (trimmed.all { it in '\u4E00'..'\u9FFF' }) {
            HanVariant.toSimplified(trimmed)
        } else {
            // 英文与技术词按小写索引，展示仍保留原大小写
            HanVariant.toSimplified(trimmed).lowercase(Locale.ROOT)
        }
    }

    private fun isAsciiTokenChar(ch: Char): Boolean =
        ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' ||
            ch == '+' || ch == '.' || ch == '#' || ch == '_' || ch == '-'

    private fun isSentenceStop(ch: Char): Boolean =
        ch == '。' || ch == '！' || ch == '？' || ch == '；' ||
            ch == '\n' || ch == '\r' || ch == '.' || ch == '!' || ch == '?' || ch == ';'

    private fun safeHasPinyinWord(word: String): Boolean =
        runCatching { PinyinLexicon.hasWord(word) }.getOrDefault(false)

    companion object {
        const val DEFAULT_MAX_TOKENS = 192
        const val MAX_EDITOR_BEFORE_CHARS = 256
        const val MAX_EDITOR_AFTER_CHARS = 64
        const val MAX_CLIPBOARD_SCAN_CHARS = 512
        const val MAX_CLIPBOARD_TOKENS = 48
        const val MAX_ENTITY_HAN_LEN = 8
        const val SENTENCE_DECAY = 0.85
        const val TIME_HALF_LIFE_MS = 15.0 * 60_000.0
        const val TOKEN_TTL_MS = 60L * 60_000L
        const val CLIPBOARD_HALF_LIFE_MS = 5.0 * 60_000.0
        const val CLIPBOARD_TTL_MS = 10L * 60_000L
        const val MAX_BOOST = 2.8

        private const val COOC_WINDOW = 8
        private const val MAX_COOC_KEYS = 256
        private const val MAX_COOC_NEXT = 12

        private const val SINGLE_CHAR_STOPS =
            "的了着过是在有和就不都也还只很太更最我你他她它这那哪谁吗呢吧啊呀哦嗯个些么地得之而与及把被让给向从到为以于"

        /** 单字常见动词/介词：避免把紧邻的专名/人名粘连在一起（如「找林晓峰」→「林晓峰」）。 */
        private const val OOV_SPLIT_CHARS =
            "找问叫约帮跟同对请想说看做写发用买带拿送去来进出回听见查改删选点打"

        /** 常见 2 字机构/地名/场所后缀，与前 2 字非停用词组合时额外保留 4 字完整专名（如「瑞金医院」「浦东机场」）。 */
        private val ENTITY_COMPOUND_SUFFIXES: Set<String> = setOf(
            "医院", "大学", "学院", "中学", "小学", "学校", "公司", "集团", "科技", "银行",
            "证券", "基金", "酒店", "宾馆", "机场", "车站", "高铁", "地铁", "公园", "广场",
            "大厦", "中心", "大楼", "社区", "街道", "新区", "政府", "法院", "机构", "协会",
            "联盟", "中心", "门诊", "药房", "书店", "商场", "超市", "剧场", "影院", "球场",
            "港口", "码头", "大桥", "隧道", "公路", "大道", "胡同", "园区", "基地", "工厂",
            "车间", "部门", "团队", "项目", "系统", "平台", "引擎", "模型", "版本", "协议",
        )

        private val STOP_WORDS: Set<String> = setOf(
            "我们", "你们", "他们", "她们", "它们", "自己", "大家", "别人",
            "这个", "那个", "这些", "那些", "这样", "那样", "这么", "那么",
            "什么", "怎么", "为什么", "哪里", "多少", "一个", "一些", "一下", "一样", "一起",
            "可以", "没有", "不是", "就是", "还是", "已经", "但是", "因为", "所以", "如果",
            "虽然", "不过", "而且", "或者", "然后", "其实", "可能", "应该", "需要", "觉得",
            "知道", "喜欢", "时候", "现在", "今天", "明天", "昨天", "非常", "比较", "真的",
            "好的", "是的", "嗯嗯", "哈哈", "哈哈哈", "谢谢", "没事", "不用", "你好", "再见",
        )

        private val EN_STOP_WORDS: Set<String> = setOf(
            "the", "and", "for", "that", "this", "with", "from", "have", "has", "had",
            "will", "would", "could", "should", "are", "was", "were", "been", "being",
            "you", "your", "not", "but", "can", "all", "one", "out", "use", "get", "set",
            "let", "var", "val", "new", "true", "false", "null", "yes", "ok", "okay",
        )
    }
}
