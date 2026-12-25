// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.math.abs
import kotlin.math.ln

/**
 * 语音定稿阶段的神经语言模型（`lm_step.ort`）同音 / 近音纠错器。
 *
 * 与桌面端 `desktop-speech/src/voice_lm_corrector.cpp` 保持 1:1 语义一致：
 * - 仅在整句/分段定稿后触发，不增加实时流式预览延迟；
 * - 保护完整标准词与用户专有词（通讯录/手动词/高频非标准个人词），严禁破坏正常语句；
 * - 对超过 24 字的长无标点连续汉字串采用 20 字滑窗（步长 14）并携带前 48 字上文，
 *   保证时延可控（单句通常 5~30ms）。
 */
class VoiceLmCorrector(
    private val lexicon: Lexicon,
    private val personalPairs: Map<String, List<String>> = emptyMap(),
    private val protectedWords: Set<String> = emptySet(),
    private val scorer: (context: String, clauses: List<String>) -> FloatArray?,
    private val inVocab: (String) -> Boolean = { true },
) {

    data class WeightedWord(val word: String, val weight: Int)

    interface Lexicon {
        fun charPinyin(ch: Char): String?
        fun exactWordPinyin(word: String): String?
        fun wordWeight(word: String): Int
        fun topCharsForSyllable(syllable: String): List<Char>
        fun topWordsForPinyin(pinyinKey: String): List<WeightedWord>
        fun fourCharSuffixesForPrefix2(prefix2: String): List<String>
        fun assocTwoCharNext(prev2: String, limit: Int = 12): List<String>
        fun allSyllables(): Collection<String>
    }

    private data class BaselineSpan(val start: Int, val end: Int, val weight: Int)

    private data class ProposalMeta(
        val cost: Float,
        val edits: Int,
        val origWeight: Int,
        val candWeight: Int,
        val collocated: Boolean,
        val confusionSet: Boolean = false,
        val deParticleConfusion: Boolean = false,
        val pronounConfusion: Boolean = false,
        val fourCharIdiom: Boolean = false,
    )

    private val nearMap: Map<String, List<Pair<String, Float>>> by lazy { buildNearSyllableMap() }

    private fun buildNearSyllableMap(): Map<String, List<Pair<String, Float>>> {
        val allSyls = lexicon.allSyllables().distinct()
        val map = HashMap<String, List<Pair<String, Float>>>(allSyls.size * 2)
        for (s in allSyls) {
            val list = ArrayList<Pair<String, Float>>(8)
            list.add(s to 0f)
            for (t in allSyls) {
                if (t == s) continue
                val c = acousticCost(s, t)
                if (c <= 0.45f) {
                    list.add(t to c)
                }
            }
            list.sortWith { x, y ->
                if (abs(x.second - y.second) > 1e-6f) x.second.compareTo(y.second)
                else x.first.compareTo(y.first)
            }
            map[s] = list
        }
        return map
    }

    fun correct(
        text: String,
        protectedWords: Set<String> = this.protectedWords,
        personalPairs: Map<String, List<String>> = this.personalPairs,
        initialContext: String = "",
    ): String {
        if (text.length < MIN_RUN_CHARS) return text
        val out = StringBuilder(text.length + 8)
        val ctx = StringBuilder(MAX_CONTEXT_CHARS * 2)
        if (initialContext.isNotEmpty()) {
            for (ch in initialContext) {
                if (isHan(ch) || isChineseContextPunct(ch)) {
                    ctx.append(ch)
                }
            }
            if (ctx.length > MAX_CONTEXT_CHARS) {
                ctx.delete(0, ctx.length - MAX_CONTEXT_CHARS)
            }
        }

        var i = 0
        val n = text.length
        while (i < n) {
            val ch = text[i]
            if (!isHan(ch)) {
                out.append(ch)
                if (isChineseContextPunct(ch)) {
                    ctx.append(ch)
                    if (ctx.length > MAX_CONTEXT_CHARS * 2) {
                        ctx.delete(0, ctx.length - MAX_CONTEXT_CHARS)
                    }
                }
                i++
                continue
            }
            var runEnd = i + 1
            while (runEnd < n && isHan(text[runEnd])) runEnd++
            val run = text.substring(i, runEnd)
            val contextStr = if (ctx.length > MAX_CONTEXT_CHARS) {
                ctx.substring(ctx.length - MAX_CONTEXT_CHARS)
            } else {
                ctx.toString()
            }
            val repaired = if (run.length >= MIN_RUN_CHARS) {
                repairRun(run, contextStr, protectedWords, personalPairs)
            } else {
                run
            }
            out.append(repaired)
            ctx.append(repaired)
            if (ctx.length > MAX_CONTEXT_CHARS * 2) {
                ctx.delete(0, ctx.length - MAX_CONTEXT_CHARS)
            }
            i = runEnd
        }
        return out.toString()
    }

    private fun repairRun(
        run: String,
        context: String,
        protectedWords: Set<String>,
        personalPairs: Map<String, List<String>>,
    ): String {
        if (run.length < MIN_RUN_CHARS) return run
        if (run.length <= DIRECT_WINDOW_MAX_CHARS) {
            return repairWindow(run, context, protectedWords, personalPairs)
        }
        val cur = StringBuilder(run)
        var pos = 0
        while (pos < cur.length) {
            val end = minOf(cur.length, pos + SLIDE_WINDOW_CHARS)
            if (end - pos < 4) break
            val fullCtx = context + cur.substring(0, pos)
            val winCtx = if (fullCtx.length > MAX_CONTEXT_CHARS) {
                fullCtx.substring(fullCtx.length - MAX_CONTEXT_CHARS)
            } else {
                fullCtx
            }
            val fixed = repairWindow(cur.substring(pos, end), winCtx, protectedWords, personalPairs)
            if (fixed.length == end - pos) {
                cur.replace(pos, end, fixed)
            }
            if (end == cur.length) break
            pos += SLIDE_STRIDE_CHARS
        }
        return cur.toString()
    }

    private fun segmentBaseline(run: String): List<BaselineSpan> {
        val n = run.length
        val dp = FloatArray(n + 1) { Float.NEGATIVE_INFINITY }
        val prev = IntArray(n + 1) { -1 }
        val wtAt = IntArray(n + 1)
        dp[0] = 0f

        for (i in 0 until n) {
            if (dp[i] == Float.NEGATIVE_INFINITY) continue
            if (dp[i] > dp[i + 1]) {
                dp[i + 1] = dp[i]
                prev[i + 1] = i
                wtAt[i + 1] = 0
            }
            val maxL = minOf(4, n - i)
            for (len in 2..maxL) {
                val w = run.substring(i, i + len)
                val wt = lexicon.wordWeight(w)
                if (wt <= 0) continue
                if (len == 2 && run[i + 1] in ASPECT_TAIL_CHARS && wt < 5000) continue
                val sc = 4.0f * (len - 1) + 0.12f * ln(1.0 + wt.toDouble()).toFloat()
                if (dp[i] + sc > dp[i + len]) {
                    dp[i + len] = dp[i] + sc
                    prev[i + len] = i
                    wtAt[i + len] = wt
                }
            }
        }
        val spans = ArrayList<BaselineSpan>()
        var c = n
        while (c > 0) {
            val p = prev[c]
            if (p < 0) break
            if (c - p >= 2) {
                spans.add(BaselineSpan(p, c, wtAt[c]))
            }
            c = p
        }
        spans.reverse()
        return spans
    }

    private fun resolveSyllables(run: String, spans: List<BaselineSpan>): Array<String> {
        val syls = Array(run.length) { idx -> lexicon.charPinyin(run[idx]).orEmpty() }
        for (sp in spans) {
            val w = run.substring(sp.start, sp.end)
            val wpy = lexicon.exactWordPinyin(w) ?: continue
            val parts = wpy.split(' ').filter { it.isNotEmpty() }
            if (parts.size == sp.end - sp.start) {
                for (k in parts.indices) syls[sp.start + k] = parts[k]
            }
        }
        return syls
    }

    private fun maxCoveredBaselineWeight(spans: List<BaselineSpan>, start: Int, end: Int): Int {
        var mx = 0
        for (sp in spans) {
            if (sp.start < end && start < sp.end && sp.weight > mx) {
                mx = sp.weight
            }
        }
        return mx
    }

    private fun repairWindow(
        initial: String,
        context: String,
        protectedWords: Set<String>,
        personalPairs: Map<String, List<String>>,
    ): String {
        var cur = initial
        if (cur.length < MIN_RUN_CHARS) return cur

        for (round in 0 until MAX_ROUNDS_PER_WINDOW) {
            val n = cur.length
            val baseSpans = segmentBaseline(cur)
            val syls = resolveSyllables(cur, baseSpans)

            val protMask = BooleanArray(n)
            // 词表外的生僻字（如「晢珖」中的「珖」）仅保护该位置本身，不中止整窗精校
            for (i in 0 until n) {
                if (!inVocab(cur[i].toString())) {
                    protMask[i] = true
                }
            }
            if (protectedWords.isNotEmpty()) {
                for (i in 0 until n) {
                    val maxL = minOf(6, n - i)
                    for (len in 2..maxL) {
                        if (cur.substring(i, i + len) in protectedWords) {
                            for (k in i until i + len) protMask[k] = true
                        }
                    }
                }
            }

            val props = HashMap<String, ProposalMeta>()
            fun addProp(
                cand: String,
                replacement: String,
                cost: Float,
                edits: Int,
                ow: Int,
                cw: Int,
                collocated: Boolean,
                confusionSet: Boolean = false,
                deParticleConfusion: Boolean = false,
                pronounConfusion: Boolean = false,
                fourCharIdiom: Boolean = false,
            ) {
                if (cand == cur || !inVocab(replacement)) return
                val prev = props[cand]
                if (prev == null || cost < prev.cost ||
                    (abs(cost - prev.cost) <= 1e-6f && collocated && !prev.collocated)
                ) {
                    props[cand] = ProposalMeta(
                        cost = cost,
                        edits = edits,
                        origWeight = ow,
                        candWeight = cw,
                        collocated = collocated,
                        confusionSet = confusionSet,
                        deParticleConfusion = deParticleConfusion,
                        pronounConfusion = pronounConfusion,
                        fourCharIdiom = fourCharIdiom,
                    )
                }
            }

            // 1. 2 字窗口：同音/经典模糊音/送气近音标准词 + 强搭配近音召回
            for (i in 0 until n - 1) {
                if (protMask[i] || protMask[i + 1]) continue
                val sa = syls[i]
                val sb = syls[i + 1]
                if (sa.isEmpty() || sb.isEmpty()) continue
                val origW = cur.substring(i, i + 2)
                val ow = maxOf(lexicon.wordWeight(origW), maxCoveredBaselineWeight(baseSpans, i, i + 2))
                val exactOnly = ow > 0
                val listA = if (exactOnly) listOf(sa to 0f) else (nearMap[sa] ?: listOf(sa to 0f))
                val listB = if (exactOnly) listOf(sb to 0f) else (nearMap[sb] ?: listOf(sb to 0f))

                for ((a, ca) in listA) {
                    for ((b, cb) in listB) {
                        if (ca > 0f && cb > 0f) continue
                        val tc = ca + cb
                        if (tc > 0.45f) continue
                        val hits = lexicon.topWordsForPinyin("$a $b")
                        val lim = minOf(4, hits.size)
                        for (h in 0 until lim) {
                            val hw = hits[h]
                            if (hw.word == origW || hw.word.length != 2 || hw.weight < 300) continue
                            if (tc == 0f && ow >= 2000 && hw.weight < 1000) continue
                            val edits = (if (hw.word[0] != origW[0]) 1 else 0) +
                                (if (hw.word[1] != origW[1]) 1 else 0)
                            val cand = cur.substring(0, i) + hw.word + cur.substring(i + 2)
                            addProp(cand, hw.word, tc, edits, ow, hw.weight, collocated = false)
                        }
                    }
                }

                // 1b. 强搭配近音召回（个人二元词对 + 四字标准词前后半 + 静态联想）
                if (i >= 2) {
                    val prev2 = cur.substring(i - 2, i)
                    val colCands = ArrayList<String>(10)
                    val seenCol = HashSet<String>(16)
                    fun pushCol(src: List<String>) {
                        for (pw in src) {
                            if (pw.length == 2 && pw != origW && seenCol.add(pw)) {
                                colCands.add(pw)
                                if (colCands.size >= 10) return
                            }
                        }
                    }
                    personalPairs[prev2]?.let(::pushCol)
                    if (colCands.size < 10) pushCol(lexicon.fourCharSuffixesForPrefix2(prev2))
                    if (colCands.size < 10) pushCol(lexicon.assocTwoCharNext(prev2, 12))

                    for (pw in colCands) {
                        val ppy = lexicon.exactWordPinyin(pw)
                        val pa: String
                        val pb: String
                        if (ppy != null) {
                            val parts = ppy.split(' ').filter { it.isNotEmpty() }
                            if (parts.size != 2) continue
                            pa = parts[0]
                            pb = parts[1]
                        } else {
                            pa = lexicon.charPinyin(pw[0]).orEmpty()
                            pb = lexicon.charPinyin(pw[1]).orEmpty()
                        }
                        if (pa.isEmpty() || pb.isEmpty()) continue
                        val c1 = pairLooseAcousticCost(sa, pa)
                        val c2 = pairLooseAcousticCost(sb, pb)
                        if (c1 <= 0.80f && c2 <= 0.80f && (c1 + c2) <= 1.55f) {
                            val edits = (if (pw[0] != origW[0]) 1 else 0) +
                                (if (pw[1] != origW[1]) 1 else 0)
                            val cw = maxOf(maxOf(lexicon.wordWeight(pw), 500), lexicon.wordWeight(prev2 + pw))
                            val cand = cur.substring(0, i) + pw + cur.substring(i + 2)
                            addProp(cand, pw, (c1 + c2) * 0.45f, edits, ow, cw, collocated = true)
                        }
                    }
                }
            }

            // 2. 3 字精确同音标准词
            for (i in 0 until n - 2) {
                if (protMask[i] || protMask[i + 1] || protMask[i + 2]) continue
                if (syls[i].isEmpty() || syls[i + 1].isEmpty() || syls[i + 2].isEmpty()) continue
                val origW = cur.substring(i, i + 3)
                val ow = maxOf(lexicon.wordWeight(origW), maxCoveredBaselineWeight(baseSpans, i, i + 3))
                val hits = lexicon.topWordsForPinyin("${syls[i]} ${syls[i + 1]} ${syls[i + 2]}")
                val lim = minOf(3, hits.size)
                for (h in 0 until lim) {
                    val hw = hits[h]
                    if (hw.word == origW || hw.word.length != 3 || hw.weight < 300) continue
                    var edits = 0
                    for (k in 0 until 3) if (hw.word[k] != origW[k]) edits++
                    val cand = cur.substring(0, i) + hw.word + cur.substring(i + 3)
                    addProp(cand, hw.word, 0f, edits, ow, hw.weight, collocated = false)
                }
            }

            // 2b. 4 字成语/惯用语：精确同音及（原串非标准四字词时）单音节近音 1-2 字纠错
            for (i in 0 until n - 3) {
                if (protMask[i] || protMask[i + 1] || protMask[i + 2] || protMask[i + 3]) continue
                val s0 = syls[i]
                val s1 = syls[i + 1]
                val s2 = syls[i + 2]
                val s3 = syls[i + 3]
                if (s0.isEmpty() || s1.isEmpty() || s2.isEmpty() || s3.isEmpty()) continue
                val origW = cur.substring(i, i + 4)
                val direct4 = lexicon.wordWeight(origW)
                val exactHits = lexicon.topWordsForPinyin("$s0 $s1 $s2 $s3")
                for (h in 0 until minOf(3, exactHits.size)) {
                    val hw = exactHits[h]
                    if (hw.word == origW || hw.word.length != 4 || hw.weight < 300) continue
                    var edits = 0
                    for (k in 0 until 4) if (hw.word[k] != origW[k]) edits++
                    if (edits !in 1..3) continue
                    val cand = cur.substring(0, i) + hw.word + cur.substring(i + 4)
                    addProp(
                        cand = cand,
                        replacement = hw.word,
                        cost = 0f,
                        edits = edits,
                        ow = direct4,
                        cw = hw.weight,
                        collocated = false,
                        fourCharIdiom = true,
                    )
                }
                if (direct4 == 0) {
                    val baseSyls = arrayOf(s0, s1, s2, s3)
                    for (p in 0 until 4) {
                        val nears = nearMap[baseSyls[p]] ?: continue
                        for ((altSyl, ac) in nears) {
                            if (ac <= 0f || ac > 0.45f) continue
                            val altKey = buildString(24) {
                                for (k in 0 until 4) {
                                    if (k > 0) append(' ')
                                    append(if (k == p) altSyl else baseSyls[k])
                                }
                            }
                            val nearHits = lexicon.topWordsForPinyin(altKey)
                            for (h in 0 until minOf(2, nearHits.size)) {
                                val hw = nearHits[h]
                                if (hw.word == origW || hw.word.length != 4 || hw.weight < 500) continue
                                var edits = 0
                                for (k in 0 until 4) if (hw.word[k] != origW[k]) edits++
                                if (edits !in 1..2) continue
                                val cand = cur.substring(0, i) + hw.word + cur.substring(i + 4)
                                addProp(
                                    cand = cand,
                                    replacement = hw.word,
                                    cost = ac,
                                    edits = edits,
                                    ow = 0,
                                    cw = hw.weight,
                                    collocated = false,
                                    fourCharIdiom = true,
                                )
                            }
                        }
                    }
                }
            }

            // 3. 单字精确同音成词 + 高频功能字/易混字集合纠错（的得地/在再/做作/他她它/哪那/像向象/已以/因应/即既/带代待）
            for (i in 0 until n) {
                if (protMask[i]) continue
                val origCh = cur[i]
                val ow = maxCoveredBaselineWeight(baseSpans, i, i + 1)

                val confusionAlts = CONFUSION_BY_CHAR[origCh]
                if (confusionAlts != null) {
                    val isDeParticle = origCh in DE_PARTICLE_CHARS
                    val isPronoun = origCh in PRONOUN_CONFUSION_CHARS
                    for (alt in confusionAlts) {
                        if (alt == origCh) continue
                        val cost = confusionAcousticCost(origCh, alt, syls[i], lexicon.charPinyin(alt).orEmpty())
                        val cand = cur.substring(0, i) + alt + cur.substring(i + 1)
                        addProp(
                            cand = cand,
                            replacement = alt.toString(),
                            cost = cost,
                            edits = 1,
                            ow = ow,
                            cw = 2000,
                            collocated = false,
                            confusionSet = true,
                            deParticleConfusion = isDeParticle,
                            pronounConfusion = isPronoun,
                        )
                    }
                }

                if (syls[i].isEmpty()) continue
                val charsForSyl = lexicon.topCharsForSyllable(syls[i])
                val lim = minOf(8, charsForSyl.size)
                for (k in 0 until lim) {
                    val ch = charsForSyl[k]
                    if (ch == origCh) continue
                    var cw = 0
                    if (i > 0) {
                        val lw = lexicon.wordWeight("${cur[i - 1]}$ch")
                        if (lw >= 300) cw = maxOf(cw, lw)
                    }
                    if (i + 1 < n) {
                        val rw = lexicon.wordWeight("$ch${cur[i + 1]}")
                        if (rw >= 300) cw = maxOf(cw, rw)
                    }
                    if (cw == 0) continue
                    val cand = cur.substring(0, i) + ch + cur.substring(i + 1)
                    addProp(cand, ch.toString(), 0f, 1, ow, cw, collocated = false)
                }
            }

            if (props.isEmpty()) break

            val ranked = props.entries
                .sortedWith { a, b ->
                    val ma = a.value
                    val mb = b.value
                    val prioA = proposalPriority(ma)
                    val prioB = proposalPriority(mb)
                    when {
                        prioA != prioB -> prioA.compareTo(prioB)
                        abs(ma.cost - mb.cost) > 1e-6f -> ma.cost.compareTo(mb.cost)
                        ma.origWeight != mb.origWeight -> ma.origWeight.compareTo(mb.origWeight)
                        ma.candWeight != mb.candWeight -> mb.candWeight.compareTo(ma.candWeight)
                        else -> a.key.compareTo(b.key)
                    }
                }
                .take(MAX_PROPOSALS_PER_ROUND)

            val batch = ArrayList<String>(1 + ranked.size)
            batch.add(cur)
            for (e in ranked) batch.add(e.key)

            val scores = scorer(context, batch) ?: break
            if (scores.size != batch.size || !scores[0].isFinite()) break

            val base = scores[0] * n.toFloat()
            var bestCand: String? = null
            var bestNet = 0f
            for (idx in ranked.indices) {
                val sc = scores[idx + 1]
                if (!sc.isFinite()) continue
                val meta = ranked[idx].value
                val delta = sc * n.toFloat() - base
                var minDelta = when {
                    meta.collocated -> 4.0f + 1.1f * meta.cost + if (meta.origWeight >= 500) 0.5f else 0f
                    meta.fourCharIdiom -> {
                        val baseIdiom = if (meta.origWeight >= 3000) 9.5f else 6.5f
                        baseIdiom + 1.8f * meta.cost + if (meta.edits >= 3) 1.0f else 0f
                    }
                    meta.confusionSet -> {
                        val baseConf = when {
                            meta.pronounConfusion -> 6.8f
                            meta.deParticleConfusion -> if (meta.origWeight >= 10000) 4.8f else 3.2f
                            meta.origWeight >= 3000 -> 6.2f
                            meta.origWeight >= 500 -> 4.6f
                            else -> 3.2f
                        }
                        baseConf + 1.4f * meta.cost
                    }
                    meta.cost == 0f -> {
                        val baseMin = when {
                            meta.origWeight < 300 -> 3.8f
                            meta.origWeight < 3000 -> 5.0f
                            else -> 6.2f
                        }
                        if (meta.edits >= 2) {
                            baseMin + if (meta.origWeight >= 3000) 0.6f else 0.7f
                        } else {
                            baseMin
                        }
                    }
                    else -> 4.5f + 1.8f * meta.cost
                }
                if (!meta.collocated && !meta.confusionSet && isSingleCharBeforeAspect(cur, ranked[idx].key)) {
                    minDelta += 2.0f
                }
                val net = delta - 2.0f * meta.cost
                if (delta >= minDelta && net > bestNet) {
                    bestNet = net
                    bestCand = ranked[idx].key
                }
            }
            if (bestCand == null) break
            cur = bestCand
        }
        return cur
    }

    companion object {
        private const val MIN_RUN_CHARS = 3
        private const val DIRECT_WINDOW_MAX_CHARS = 24
        private const val SLIDE_WINDOW_CHARS = 20
        private const val SLIDE_STRIDE_CHARS = 14
        private const val MAX_CONTEXT_CHARS = 48
        private const val MAX_PROPOSALS_PER_ROUND = 32
        private const val MAX_ROUNDS_PER_WINDOW = 2

        private val CONFUSION_GROUPS: List<List<Char>> = listOf(
            listOf('的', '得', '地'),
            listOf('在', '再'),
            listOf('做', '作'),
            listOf('他', '她', '它'),
            listOf('哪', '那'),
            listOf('像', '向', '象'),
            listOf('已', '以'),
            listOf('因', '应'),
            listOf('即', '既'),
            listOf('带', '代', '待'),
        )
        private val CONFUSION_BY_CHAR: Map<Char, List<Char>> = buildMap {
            for (group in CONFUSION_GROUPS) {
                for (ch in group) put(ch, group)
            }
        }
        private val PRONOUN_CONFUSION_CHARS = setOf('他', '她', '它')
        private val DE_PARTICLE_CHARS = setOf('的', '得', '地')

        private fun proposalPriority(meta: ProposalMeta): Int = when {
            meta.collocated -> 0
            meta.fourCharIdiom -> 1
            meta.confusionSet && !meta.pronounConfusion -> 2
            else -> 3
        }

        private fun confusionAcousticCost(orig: Char, alt: Char, origSyl: String, altSyl: String): Float {
            if (orig in DE_PARTICLE_CHARS && alt in DE_PARTICLE_CHARS) return 0f
            if (origSyl.isNotEmpty() && origSyl == altSyl) return 0f
            val c = acousticCost(origSyl, altSyl)
            return if (c < 1.0f) minOf(c, 0.25f) else 0.25f
        }

        private val INITIALS = arrayOf(
            "zh", "ch", "sh", "b", "p", "m", "f", "d", "t", "n", "l",
            "g", "k", "h", "j", "q", "x", "r", "z", "c", "s", "y", "w",
        )
        private val FUZZY_INIT = setOf(
            "zh" to "z", "z" to "zh", "ch" to "c", "c" to "ch",
            "sh" to "s", "s" to "sh", "n" to "l", "l" to "n",
            "f" to "h", "h" to "f", "r" to "l", "l" to "r",
        )
        private val ASP_INIT = setOf(
            "zh" to "ch", "ch" to "zh", "z" to "c", "c" to "z",
            "b" to "p", "p" to "b", "d" to "t", "t" to "d",
            "g" to "k", "k" to "g", "j" to "q", "q" to "j",
        )
        private val FUZZY_FIN = setOf(
            "an" to "ang", "ang" to "an", "en" to "eng", "eng" to "en",
            "in" to "ing", "ing" to "in", "ian" to "iang", "iang" to "ian",
            "uan" to "uang", "uang" to "uan",
        )
        private val CLOSE_FIN = setOf(
            "u" to "uo", "uo" to "u", "u" to "ou", "ou" to "u",
            "uo" to "ou", "ou" to "uo", "i" to "ie", "ie" to "i",
            "e" to "ei", "ei" to "e", "a" to "ai", "ai" to "a",
            "a" to "ao", "ao" to "a", "en" to "un", "un" to "en",
            "in" to "vn", "vn" to "in", "an" to "uan", "uan" to "an",
            "ong" to "eng", "eng" to "ong", "ia" to "ie", "ie" to "ia",
            "ua" to "uo", "uo" to "ua", "ao" to "ou", "ou" to "ao",
        )
        private val SONORANT_INITS = setOf("", "y", "r", "l", "w")
        private val ASPECT_TAIL_CHARS = setOf('了', '过', '着')
        private val EXTENDED_ASPECT_CHARS = setOf('了', '过', '着', '的', '得', '地', '吗', '呢', '吧', '啊', '呀')

        private fun isHan(c: Char): Boolean = c in '\u4E00'..'\u9FFF'

        private fun isChineseContextPunct(c: Char): Boolean =
            c == '，' || c == '。' || c == '？' || c == '！' || c == '、' || c == '；' || c == '：'

        private fun splitInitialFinal(syl: String): Pair<String, String> {
            for (ini in INITIALS) {
                if (syl.startsWith(ini)) return ini to syl.substring(ini.length)
            }
            return "" to syl
        }

        private fun isSingleCharBeforeAspect(orig: String, cand: String): Boolean {
            if (orig.length != cand.length) return false
            var diffIdx = -1
            var diffs = 0
            for (i in orig.indices) {
                if (orig[i] != cand[i]) {
                    diffIdx = i
                    diffs++
                    if (diffs > 1) return false
                }
            }
            return diffs == 1 && diffIdx + 1 < orig.length && orig[diffIdx + 1] in EXTENDED_ASPECT_CHARS
        }

        fun acousticCost(a: String, b: String): Float {
            if (a.isEmpty() || b.isEmpty()) return 9.9f
            if (a == b) return 0f
            val (ia, fa) = splitInitialFinal(a)
            val (ib, fb) = splitInitialFinal(b)
            if (ia == ib) {
                if ((fa to fb) in FUZZY_FIN) return 0.35f
                if ((fa to fb) in CLOSE_FIN) return 0.55f
                return 9.9f
            }
            if (fa == fb) {
                if ((ia to ib) in FUZZY_INIT) return 0.35f
                if ((ia to ib) in ASP_INIT) return 0.45f
                return 9.9f
            }
            if ((ia to ib) in FUZZY_INIT && (fa to fb) in FUZZY_FIN) return 0.65f
            if ((ia to ib) in FUZZY_INIT && (fa to fb) in CLOSE_FIN) return 0.75f
            return 9.9f
        }

        fun pairLooseAcousticCost(a: String, b: String): Float {
            val c = acousticCost(a, b)
            if (c < 9.0f) return c
            val (ia, fa) = splitInitialFinal(a)
            val (ib, fb) = splitInitialFinal(b)
            if ((fa to fb) in CLOSE_FIN && ia in SONORANT_INITS && ib in SONORANT_INITS) {
                return 0.75f
            }
            return 9.9f
        }
    }
}
