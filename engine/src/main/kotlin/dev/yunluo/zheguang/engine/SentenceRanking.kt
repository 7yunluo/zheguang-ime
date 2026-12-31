// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.AssociationTable
import dev.yunluo.zheguang.core.BertVocab
import dev.yunluo.zheguang.core.CorrectionStrength
import dev.yunluo.zheguang.core.HanVariant
import dev.yunluo.zheguang.core.SentenceGuessModels

/** 候选栏与面板共用的同步整句调整。保留真实读音供部分选字、退格与学习。 */
object SentenceRanking {
    /** 只提取当前候选中已获准组句的个人词，优先匹配长词，避免传输整份词库。 */
    fun protectedWords(text: String, trusted: Set<String>, dictionary: SentenceLexicon?): Set<String> {
        if (trusted.isEmpty() || text.length < 2) return emptySet()
        if (text in trusted) return setOf(text)
        return buildSet {
            for (length in minOf(8, text.length) downTo 2) {
                for (start in 0..(text.length - length)) {
                    val word = text.substring(start, start + length)
                    if (word in trusted && dictionary?.words?.contains(word) != true) add(word)
                    if (size == 64) return@buildSet
                }
            }
        }
    }

    data class Result(
        val candidates: List<String>,
        val word: String,
        val reading: String,
        val correctedCode: String? = null,
    )

    fun refine(
        candidates: List<String>,
        input: String,
        reading: String,
        dictionary: SentenceLexicon,
        kind: GuessInputKind,
        scheme: DoublePinyinScheme,
        strength: CorrectionStrength,
        neighbors: Map<Char, List<Char>> = Correction.defaultNeighbors,
        userWords: Set<String> = emptySet(),
        protectedWords: Set<String> = emptySet(),
        repeated: (String, String) -> Boolean = { _, _ -> false },
        traditional: Boolean = false,
        blocked: Set<String> = emptySet(),
    ): Result? {
        val first = candidates.firstOrNull() ?: return null
        if (first.length !in 4..SentenceGuessModels.MAX_CANDIDATE_CHARS ||
            reading.isEmpty() || !first.all(BertVocab::isCommonHan)
        ) return null
        val original = HanVariant.toSimplified(first)
        if (original in dictionary.words || original in userWords || original.length != first.length) return null
        val syllables = reading.split(' ', PreeditText.SEPARATOR[0]).filter(String::isNotEmpty).toMutableList()
        if (syllables.size != first.length) return null
        val encoded = when (kind) {
            GuessInputKind.FULL_PINYIN -> UserWordCode.full(syllables)
            GuessInputKind.DOUBLE_PINYIN -> DoublePinyin.encode(syllables, scheme)
            GuessInputKind.NINE_KEY -> UserWordCode.nineDigits(syllables)
            GuessInputKind.OTHER -> return null
        }
        if (encoded != input || (kind == GuessInputKind.DOUBLE_PINYIN && encoded.length != first.length * 2)) return null
        val locked = SentenceGuessScorer.computeProtectedMask(
            original, protectedWords, dictionary.words::contains, dictionary::weightOf,
        )
        val chars = original.toCharArray()
        val ending = preferredEnding(original, syllables.last(), dictionary)
        if (ending != null && protectedWords.none { original.endsWith(it) }) chars[chars.lastIndex] = ending
        val ratio = when (strength) {
            CorrectionStrength.NEVER -> 0
            CorrectionStrength.CAREFUL -> 200
            CorrectionStrength.STANDARD -> 100
            CorrectionStrength.EAGER -> 20
        }
        val corrected = kind == GuessInputKind.DOUBLE_PINYIN && ratio > 0 &&
            correctRarePair(chars, syllables, input, scheme, ratio, dictionary, locked, userWords, neighbors)
        val refined = String(chars)
        val promote = refined != original
        val candidate = if (promote) refined else {
            learnedAlternative(original, syllables, dictionary, locked, repeated) ?: return null
        }
        val display = if (traditional) HanVariant.toTraditional(candidate) else candidate
        if (display == first || display in blocked || candidate in blocked) return null
        if (!promote && display in candidates) return null
        val ordered = candidates.filterNotTo(ArrayList(candidates.size + 1)) { it == display }
        ordered.add(if (promote) 0 else 1, display)
        return Result(
            ordered, display, syllables.joinToString(PreeditText.SEPARATOR),
            if (corrected) DoublePinyin.encode(syllables, scheme) else null,
        )
    }

    private fun preferredEnding(text: String, syllable: String, dict: SentenceLexicon): Char? {
        val common = dict.topChars(syllable).firstOrNull() ?: return null
        val last = text.last()
        if (common == last || dict.weightOf(common.toString()) <= dict.weightOf(last.toString())) return null
        val ending = text.takeLast(3)
        val weight = dict.weightOf(ending.dropLast(1) + common)
        if (weight == 0L || text.takeLast(2) in dict.words) return null
        val knownEnding = weight >= 300 && ending !in dict.words
        val evidence = AssociationTable.candidatesCascading(text.takeLast(4).dropLast(1))
        if (evidence.any { it.first == last.toString() }) return null
        return common.takeIf { knownEnding || evidence.any { it.first == common.toString() } }
    }

    private fun correctRarePair(
        chars: CharArray,
        syllables: MutableList<String>,
        input: String,
        scheme: DoublePinyinScheme,
        ratio: Int,
        dict: SentenceLexicon,
        locked: BooleanArray,
        userWords: Set<String>,
        neighbors: Map<Char, List<Char>>,
    ): Boolean {
        for (i in 1 until chars.lastIndex) {
            if (locked[i - 1] || locked[i]) continue
            val pair = String(chars, i - 1, 2)
            val weight = dict.weightOf(pair)
            if (weight !in 1L..299L || pair in userWords || String(chars, i, 2) in dict.words) continue
            val rightWord = i + 2 < chars.size && dict.weightOf(String(chars, i + 1, 2)) >= 1000
            var bestWeight = maxOf(10_000L, weight * ratio) - 1
            var best: GuessSyllableWord? = null
            var reading = ""
            for (key in neighbors[input[i * 2 + 1]].orEmpty()) {
                val code = input[i * 2].toString() + key
                for (alt in DoublePinyin.syllablesOf(code, scheme)) {
                    val choice = dict.homophones(syllables[i - 1] + " " + alt).firstOrNull() ?: continue
                    if (choice.weight <= bestWeight || choice.word[0] != chars[i - 1] || choice.word == pair) continue
                    if (!rightWord && choice.word + chars[i + 1] !in dict.words) continue
                    best = choice
                    bestWeight = choice.weight
                    reading = alt
                }
            }
            if (best != null) {
                chars[i] = best.word[1]
                syllables[i] = reading
                return true
            }
        }
        return false
    }

    private fun learnedAlternative(
        text: String,
        syllables: List<String>,
        dict: SentenceLexicon,
        locked: BooleanArray,
        repeated: (String, String) -> Boolean,
    ): String? {
        for (i in 1 until text.length) {
            if (locked[i - 1] && locked[i]) continue
            val pair = text.substring(i - 1, i + 1)
            val weight = dict.weightOf(pair)
            if (weight < 300) continue
            val key = syllables[i - 1] + " " + syllables[i]
            for (alt in dict.homophones(key)) {
                if (alt.word == pair || alt.weight * 4 < weight || !repeated(alt.word, key)) continue
                val first = alt.word[0] != pair[0]
                val last = alt.word[1] != pair[1]
                if (first == last || locked[if (first) i - 1 else i]) continue
                return text.replaceRange(i - 1, i + 1, alt.word)
            }
        }
        return null
    }

    /**
     * 长句与四字短语（4–20 字非词典整句）同音神经 LM 精修（与桌面端 `pipeline.cpp` 完全对齐）：
     * 严格保持原读音（0 编辑代价），结合单趟前缀链逐字惊奇度扫描、汉语结构模式（A不AB / A没AB / A了AB / A不A得B / A一A / AA）、
     * 易混功能字、2/3 字同音词、高惊奇度单字及跨边界 2+2 / 1+2+1 / 1+3 / 3+1 重切分，用内置神经 LM 做最多 2–3 轮贪心精修。
     * 支持可选总耗时上限 [totalBudgetMs] 与单批上限 [maxBatch]，保障移动端主线程不超预算且不污染缓存。
     */
    fun refineWithLm(
        candidates: List<String>,
        input: String,
        reading: String,
        dictionary: SentenceLexicon,
        kind: GuessInputKind,
        scheme: DoublePinyinScheme,
        context: String = "",
        rightContext: String = "",
        userWords: Set<String> = emptySet(),
        protectedWords: Set<String> = emptySet(),
        traditional: Boolean = false,
        blocked: Set<String> = emptySet(),
        spellingOf: (String) -> String = { "" },
        correctedWords: Set<String> = emptySet(),
        maxRoundsOverride: Int = 0,
        maxBatch: Int = 32,
        maxTrieNodes: Int = 0,
        totalBudgetMs: Long = 0L,
        clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
        score: (String, List<String>, String) -> FloatArray?,
    ): Result? {
        val first = candidates.firstOrNull() ?: return null
        val n = first.length
        if (n !in 4..SentenceGuessModels.MAX_CANDIDATE_CHARS ||
            reading.isEmpty() || !first.all(BertVocab::isCommonHan)
        ) return null
        val initStr = HanVariant.toSimplified(first)
        if (initStr.length != n || initStr in dictionary.words || initStr in userWords) return null
        val syllables = reading.split(' ', PreeditText.SEPARATOR[0]).filter(String::isNotEmpty)
        if (syllables.size != n) return null
        val encoded = when (kind) {
            GuessInputKind.FULL_PINYIN -> UserWordCode.full(syllables)
            GuessInputKind.DOUBLE_PINYIN -> DoublePinyin.encode(syllables, scheme)
            GuessInputKind.NINE_KEY -> UserWordCode.nineDigits(syllables)
            GuessInputKind.OTHER -> return null
        }
        val cleanInput = input.filter { it != PreeditText.SEPARATOR[0] }.lowercase()
        if (encoded != cleanInput || (kind == GuessInputKind.DOUBLE_PINYIN && encoded.length != n * 2)) return null
        val canonicalReading = syllables.joinToString(PreeditText.SEPARATOR)

        val cacheKey = if (blocked.isEmpty() && protectedWords.isEmpty()) {
            "$context\u001E$rightContext\u001E$initStr\u001E$canonicalReading"
        } else {
            null
        }
        if (cacheKey != null) {
            synchronized(lmRefineCache) {
                lmRefineCache[cacheKey]?.let { cached ->
                    return buildLmRefinedResult(
                        candidates = candidates,
                        first = first,
                        initStr = initStr,
                        refined = cached,
                        canonicalReading = canonicalReading,
                        traditional = traditional,
                        blocked = blocked,
                    )
                }
            }
        }

        // 若同读音 N-best 中已有显著更通顺的非纠错整句，先以它作为精修起点
        val deadlineMs = if (totalBudgetMs > 0L) clockMs() + totalBudgetMs else Long.MAX_VALUE
        fun budgetExpired(): Boolean = totalBudgetMs > 0L && clockMs() >= deadlineMs
        var scoredCleanly = false
        var scorerFailed = false
        var cur = initStr
        run {
            val seedCands = ArrayList<String>(6)
            seedCands.add(cur)
            val scanN = minOf(candidates.size, 8)
            for (i in 1 until scanN) {
                if (seedCands.size >= 6) break
                val item = candidates[i]
                if (item.length != n || item in correctedWords || !item.all(BertVocab::isCommonHan)) continue
                val itemReading = CandidateGate.normalizeSpelling(spellingOf(item))
                if (itemReading != canonicalReading) continue
                val simp = HanVariant.toSimplified(item)
                if (simp.length != n || simp == cur || item in blocked || simp in blocked) continue
                if (simp !in seedCands) seedCands.add(simp)
            }
            if (seedCands.size >= 2 && !budgetExpired()) {
                val sc = score(context, seedCands, rightContext)
                if (sc != null && sc.size == seedCands.size && sc[0].isFinite()) {
                    var bestI = 0
                    var bestS = sc[0] * n
                    val leadBase = if (n >= 5) 0.85f else 1.15f
                    for (idx in 1 until sc.size) {
                        if (!sc[idx].isFinite()) continue
                        val candS = sc[idx] * n
                        if (candS - bestS > leadBase + 0.35f * idx) {
                            bestS = candS
                            bestI = idx
                        }
                    }
                    if (bestI > 0) cur = seedCands[bestI]
                } else {
                    scorerFailed = true
                }
            }
        }
        if (scorerFailed) return null

        data class LmProposal(
            val text: String,
            val suspScore: Float,
            val candWeight: Long,
            val origSpanWeight: Long,
            val pronounOnly: Boolean,
            val structural: Boolean,
            val breaksDict3: Boolean,
            val structBonus: Float = 0f,
            val orphanRescue: Boolean = false,
        )

        val maxRounds = if (maxRoundsOverride > 0) maxRoundsOverride else if (n >= 8) 3 else 2
        val effectiveMaxBatch = maxBatch.coerceIn(8, 32)
        for (round in 0 until maxRounds) {
            if (budgetExpired()) {
                scorerFailed = true
                break
            }
            val chars = cur.toCharArray()
            val lp = FloatArray(n) { -6.0f }
            val hot = BooleanArray(n)
            var baseTotal = 0f
            var hasBaseTotal = false

            if (n >= 6) {
                if (budgetExpired()) {
                    scorerFailed = true
                    break
                }
                val prefixes = List(n) { k -> cur.substring(0, k + 1) }
                val psc = score(context, prefixes, "")
                if (psc != null && psc.size == n && psc[n - 1].isFinite()) {
                    scoredCleanly = true
                    var prev = 0f
                    for (k in 0 until n) {
                        val tot = psc[k] * (k + 1)
                        lp[k] = tot - prev
                        prev = tot
                    }
                    if (rightContext.isEmpty()) {
                        baseTotal = psc[n - 1] * n
                        hasBaseTotal = true
                    }
                    val byLp = (0 until n).sortedBy { lp[it] }
                    for (k in 0 until minOf(5, n)) hot[byLp[k]] = true
                    for (i in 0 until n) {
                        if (lp[i] <= -5.5f) hot[i] = true
                        if (i + 1 < n && lp[i + 1] <= -6.5f) {
                            hot[i] = true
                            hot[i + 1] = true
                        }
                    }
                } else {
                    scorerFailed = true
                    break
                }
            } else {
                hot.fill(true)
            }

            // 检测词边界处的极端高惊奇孤字（如「完全不同+顺」中「顺」lp=-10.2 且与左右邻字均不成词）
            fun isStrandedOrphan(pos: Int): Boolean {
                if (pos !in 0 until n || lp[pos] > -9.2f) return false
                if (pos > 0 && dictionary.weightOf(cur.substring(pos - 1, pos + 1)) >= 100L) return false
                if (pos + 1 < n && dictionary.weightOf(cur.substring(pos, pos + 2)) >= 100L) return false
                if (pos >= 2 && dictionary.weightOf(cur.substring(pos - 2, pos + 1)) >= 200L) return false
                if (pos >= 1 && pos + 1 < n && dictionary.weightOf(cur.substring(pos - 1, pos + 2)) >= 200L) return false
                if (pos + 2 < n && dictionary.weightOf(cur.substring(pos, pos + 3)) >= 200L) return false
                return true
            }

            // 选择性保护：锁定用户保护词、高频 4+ 字词（紧邻词尾/词首出现极端惊奇孤字时放开贴边单字）
            // 与稳固 3 字词（如「冰美式 / 连接池」），放行低权误切 3 字词（如「大堡礁」310）
            // 及「在/再/那/哪」开头搭配（如「在过去」）
            val locked = BooleanArray(n)
            for (i in 0 until n) {
                val maxLen = minOf(8, n - i)
                for (len in 2..maxLen) {
                    val sub = cur.substring(i, i + len)
                    if (sub in protectedWords) {
                        for (k in i until i + len) locked[k] = true
                        continue
                    }
                    if (len >= 4) {
                        val w4 = dictionary.weightOf(sub)
                        var shouldLock = w4 >= 1000L
                        if (!shouldLock && w4 >= 50L) {
                            var worst = 0f
                            for (k in i until i + len) worst = minOf(worst, lp[k])
                            shouldLock = worst > -8.5f
                        }
                        if (shouldLock) {
                            val rightOrphan = i + len < n && isStrandedOrphan(i + len)
                            val leftOrphan = i > 0 && isStrandedOrphan(i - 1)
                            for (k in i until i + len) {
                                if (rightOrphan && k + 1 == i + len) continue
                                if (leftOrphan && k == i) continue
                                locked[k] = true
                            }
                        }
                    }
                }
                if (i + 3 <= n) {
                    val w3 = dictionary.weightOf(cur.substring(i, i + 3))
                    val lead = chars[i]
                    val confLead = lead == '在' || lead == '再' || lead == '那' || lead == '哪'
                    if (w3 >= 800L && !confLead) {
                        for (k in i until i + 3) locked[k] = true
                    } else if (w3 >= 400L && !confLead) {
                        var worst = 0f
                        for (k in i until minOf(n, i + 4)) worst = minOf(worst, lp[k])
                        if (worst > -8.5f) {
                            for (k in i until i + 3) locked[k] = true
                        }
                    }
                }
            }

            fun maxTouchingWeight(start: Int, len: Int): Long {
                var mx = 0L
                if (len == 2) mx = maxOf(mx, dictionary.weightOf(cur.substring(start, start + 2)))
                else if (len == 3) mx = maxOf(mx, dictionary.weightOf(cur.substring(start, start + 3)))
                if (start > 0) mx = maxOf(mx, dictionary.weightOf(cur.substring(start - 1, start + 1)))
                if (start + len < n) mx = maxOf(mx, dictionary.weightOf(cur.substring(start + len - 1, start + len + 1)))
                return mx
            }

            fun breaksDict3(start: Int, len: Int, nextChars: CharArray): Boolean {
                if (n < 3) return false
                val sMin = maxOf(0, start - 2)
                val sMax = minOf(n - 3, start + len - 1)
                for (s in sMin..sMax) {
                    if (dictionary.weightOf(cur.substring(s, s + 3)) >= 300L &&
                        dictionary.weightOf(String(nextChars, s, 3)) < 200L
                    ) {
                        return true
                    }
                }
                return false
            }

            fun spanSusp(start: Int, len: Int): Float {
                var mn = 0f
                val end = minOf(n, start + len)
                for (k in start until end) mn = minOf(mn, lp[k])
                if (start + len < n) mn = minOf(mn, lp[start + len] + 0.8f)
                return mn
            }

            val bStruct = ArrayList<LmProposal>()
            val bConf = ArrayList<LmProposal>()
            val bWord2 = ArrayList<LmProposal>()
            val bChar1 = ArrayList<LmProposal>()
            val bReseg = ArrayList<LmProposal>()

            fun pushIfValid(
                bucket: MutableList<LmProposal>,
                text: String,
                susp: Float,
                candW: Long,
                origW: Long,
                pronoun: Boolean = false,
                structural: Boolean = false,
                breaks3: Boolean = false,
                structBonus: Float = 0f,
                orphanRescue: Boolean = false,
            ) {
                if (text == cur || text in blocked) return
                bucket.add(
                    LmProposal(
                        text, susp, candW, origW, pronoun, structural, breaks3, structBonus, orphanRescue,
                    ),
                )
            }

            // 1. 汉语重叠/正反问结构模式：A不AB / A没AB / A了AB / A不A得B / A一A / A不A / AA
            for (i in 0 until n - 2) {
                if (syllables[i] != syllables[i + 2]) continue
                val mid = PARTICLE_BY_SYLLABLE[syllables[i + 1]] ?: continue
                val isPolar = mid == '不' || mid == '没'
                if (i + 3 < n) {
                    val origLeft2 = cur.substring(i, i + 2)
                    val origRight2 = cur.substring(i + 2, i + 4)
                    val origAbW = dictionary.weightOf(origRight2)
                    val isBuCollision = mid == '不' && chars[i + 1] in BU_COLLISION_TAILS &&
                        origLeft2 != origRight2
                    val k2 = "${syllables[i + 2]} ${syllables[i + 3]}"
                    for (w2 in dictionary.homophones(k2).take(6)) {
                        if (w2.weight < 200L || w2.word.length != 2) continue
                        val next = chars.copyOf()
                        next[i] = w2.word[0]
                        next[i + 1] = mid
                        next[i + 2] = w2.word[0]
                        next[i + 3] = w2.word[1]
                        var bonus = 0f
                        if (isPolar) {
                            if (isBuCollision && w2.weight >= 1000L) {
                                // 异字 X部+AB（如 面部免费 / 西部希望 / 餐补参与）的书面偏置更强，
                                // 与同字真词（如 内部内容 / 面部面霜）拉开安全间隔
                                bonus += if (chars[i] != w2.word[0]) 4.0f else 2.8f
                            } else if (chars[i + 1] == mid) {
                                if (w2.weight >= 1000L && w2.weight > origAbW * 3L) {
                                    val ratio = kotlin.math.ln((w2.weight + 50.0) / (origAbW + 50.0))
                                    bonus += (0.60 * ratio).coerceIn(0.0, 4.2).toFloat()
                                } else if (chars[i] != chars[i + 2] &&
                                    origRight2 == w2.word &&
                                    dictionary.weightOf(origLeft2) < 300L
                                ) {
                                    bonus += 1.2f
                                }
                            }
                            val abPrior = kotlin.math.ln((w2.weight + 50.0) / 1000.0)
                            bonus += (0.40 * abPrior).coerceIn(-0.6, 0.8).toFloat()
                        }
                        pushIfValid(
                            bStruct, String(next), -20f, w2.weight, origAbW,
                            structural = true, structBonus = bonus,
                        )
                    }
                }
                // 可能补语正反问：A不A得B（如 做不做得完 / 吃不吃得完 / 看不看得见）
                if (mid == '不' && i + 4 < n && syllables[i + 3] == "de") {
                    val verbs = if (chars[i] == chars[i + 2]) {
                        charArrayOf(chars[i + 2])
                    } else {
                        charArrayOf(chars[i + 2], chars[i])
                    }
                    val tails = dictionary.topChars(syllables[i + 4]).take(4)
                    for (verb in verbs) {
                        for (tailCh in tails) {
                            val tw = dictionary.weightOf(tailCh.toString())
                            if (tw < 500L) continue
                            val next = chars.copyOf()
                            next[i] = verb
                            next[i + 1] = mid
                            next[i + 2] = verb
                            next[i + 3] = '得'
                            next[i + 4] = tailCh
                            pushIfValid(
                                bStruct, String(next), -19f, maxOf(500L, tw), 0L,
                                structural = true, structBonus = 0.3f,
                            )
                        }
                    }
                }
                if (chars[i] != chars[i + 2]) {
                    for (rep in charArrayOf(chars[i + 2], chars[i])) {
                        val next = chars.copyOf()
                        next[i] = rep
                        next[i + 1] = mid
                        next[i + 2] = rep
                        val rw = maxOf(500L, dictionary.weightOf(rep.toString()))
                        pushIfValid(bStruct, String(next), -18f, rw, 0L, structural = true)
                    }
                }
            }
            for (i in 0 until n - 1) {
                if (syllables[i] == syllables[i + 1] && chars[i] != chars[i + 1]) {
                    for (rep in charArrayOf(chars[i], chars[i + 1])) {
                        val next = chars.copyOf()
                        next[i] = rep
                        next[i + 1] = rep
                        val rw = maxOf(500L, dictionary.weightOf("$rep$rep"))
                        pushIfValid(bStruct, String(next), -15f, rw, 0L, structural = true)
                    }
                }
            }

            // 极通顺长句快速短路
            if (round == 0 && n >= 6 && hasBaseTotal && bStruct.isEmpty()) {
                var worstLp = 0f
                var hotConf = false
                for (i in 0 until n) {
                    worstLp = minOf(worstLp, lp[i])
                    if (lp[i] <= -4.2f && CONFUSION_GROUPS.any { chars[i] in it }) {
                        hotConf = true
                    }
                }
                if (worstLp > -6.0f && !hotConf) break
            }

            // 2. 易混同音功能字
            for (i in 0 until n) {
                if (locked[i]) continue
                val ch = chars[i]
                for (grp in CONFUSION_GROUPS) {
                    if (ch !in grp) continue
                    val isPron = ch == '他' || ch == '她' || ch == '它'
                    val origW = maxTouchingWeight(i, 1)
                    val sp = spanSusp(i, 1) + if (isPron) 5f else 0f
                    for (alt in grp) {
                        if (alt == ch || !dictionary.hasReading(alt, syllables[i])) continue
                        val next = chars.copyOf()
                        next[i] = alt
                        pushIfValid(
                            bConf, String(next), sp, 5000L, origW,
                            pronoun = isPron, breaks3 = breaksDict3(i, 1, next),
                        )
                    }
                }
            }

            // 3. 2 字 / 3 字同音词典竞争替换
            for (i in 0 until n - 1) {
                if (locked[i] && locked[i + 1]) continue
                val isHot = hot[i] || hot[i + 1]
                val orig2 = cur.substring(i, i + 2)
                val orig2W = dictionary.weightOf(orig2)
                val lim = if (isHot) 8 else 3
                val sp = spanSusp(i, 2) + if (isHot) 0f else 4f
                val key = "${syllables[i]} ${syllables[i + 1]}"
                for (alt in dictionary.homophones(key).take(lim)) {
                    if (alt.word == orig2 || alt.weight < 100L || alt.word.length != 2) continue
                    if (!isHot && orig2W >= 200_000L && alt.weight < 300L) continue
                    val next = chars.copyOf()
                    next[i] = alt.word[0]
                    next[i + 1] = alt.word[1]
                    var touchW = orig2W
                    if (i > 0) {
                        val lw = dictionary.weightOf(cur.substring(i - 1, i + 1))
                        val nextLw = dictionary.weightOf("${next[i - 1]}${next[i]}")
                        if (nextLw < 300L) touchW = maxOf(touchW, lw)
                    }
                    if (i + 2 < n) {
                        val rw = dictionary.weightOf(cur.substring(i + 1, i + 3))
                        val nextRw = dictionary.weightOf("${next[i + 1]}${next[i + 2]}")
                        if (nextRw < 300L) touchW = maxOf(touchW, rw)
                    }
                    val breaks3 = breaksDict3(i, 2, next)
                    val rescue = orig2W == 0L && touchW == 0L && alt.weight >= 300L && !breaks3 &&
                        (isStrandedOrphan(i) || isStrandedOrphan(i + 1))
                    pushIfValid(
                        bWord2, String(next), sp, alt.weight, touchW,
                        breaks3 = breaks3, orphanRescue = rescue,
                    )
                }
            }
            for (i in 0 until n - 2) {
                if (!(hot[i] || hot[i + 1] || hot[i + 2])) continue
                if (locked[i] && locked[i + 1] && locked[i + 2]) continue
                val orig3 = cur.substring(i, i + 3)
                val orig3W = dictionary.weightOf(orig3)
                val key = "${syllables[i]} ${syllables[i + 1]} ${syllables[i + 2]}"
                val sp = spanSusp(i, 3) - 1f
                for (alt in dictionary.homophones(key).take(3)) {
                    if (alt.word == orig3 || alt.weight < 200L || alt.word.length != 3) continue
                    val next = chars.copyOf()
                    next[i] = alt.word[0]
                    next[i + 1] = alt.word[1]
                    next[i + 2] = alt.word[2]
                    val leftSafe = i == 0 ||
                        dictionary.weightOf(cur.substring(i - 1, i + 1)) < 300L ||
                        dictionary.weightOf("${next[i - 1]}${next[i]}") >= 300L ||
                        (i >= 2 && dictionary.weightOf(cur.substring(i - 2, i)) >= 300L)
                    val rightSafe = i + 3 >= n ||
                        dictionary.weightOf(cur.substring(i + 2, i + 4)) < 300L ||
                        dictionary.weightOf("${next[i + 2]}${next[i + 3]}") >= 300L ||
                        (i + 4 < n && dictionary.weightOf(cur.substring(i + 3, i + 5)) >= 300L)
                    val rescue = orig3W == 0L && leftSafe && rightSafe && alt.weight >= 300L &&
                        (isStrandedOrphan(i) || isStrandedOrphan(i + 1) || isStrandedOrphan(i + 2))
                    pushIfValid(
                        bWord2, String(next), sp, alt.weight,
                        if (rescue) 0L else maxTouchingWeight(i, 3),
                        orphanRescue = rescue,
                    )
                }
            }

            // 4. 单字同音替换（每位置最多贡献 4 条，按顺位递增 susp 使各热点公平进入批处理）
            fun readingMatchedWeight(word: String, sylKey: String): Long {
                for (entry in dictionary.homophones(sylKey)) {
                    if (entry.word == word) return entry.weight
                }
                return 0L
            }
            for (i in 0 until n) {
                if (locked[i]) continue
                val isHot = hot[i]
                val origTouch = maxTouchingWeight(i, 1)
                val origChW = dictionary.weightOf(chars[i].toString())
                val sp = spanSusp(i, 1)
                val topChars = dictionary.topChars(syllables[i]).take(if (isHot) 7 else 4)
                var addedAtPos = 0
                for (rank in topChars.indices) {
                    val ch = topChars[rank]
                    if (ch == chars[i]) continue
                    // 保护已成形的 A不AB / A没AB 词尾（如 退不退货），严禁高频孤字（如 或）砸碎词典词 AB
                    if (i >= 3 && chars[i - 3] == chars[i - 1] &&
                        (chars[i - 2] == '不' || chars[i - 2] == '没') &&
                        dictionary.weightOf("${chars[i - 1]}${chars[i]}") >= 200L
                    ) {
                        val newAbW = readingMatchedWeight(
                            "${chars[i - 1]}$ch",
                            "${syllables[i - 1]} ${syllables[i]}",
                        )
                        if (newAbW < 200L) continue
                    }
                    // 拦截多音字跨读音假朋友（如 du zai 下拼出「都在」但「都在」读音为 dou zai）
                    var polyphoneTrap = false
                    var bestW = 0L
                    var formed3 = false
                    if (i >= 1) {
                        val w2s = "${chars[i - 1]}$ch"
                        val rw = readingMatchedWeight(w2s, "${syllables[i - 1]} ${syllables[i]}")
                        if (rw >= 300L) {
                            bestW = maxOf(bestW, rw)
                        } else if (rw == 0L && dictionary.weightOf(w2s) >= 1000L) {
                            polyphoneTrap = true
                        }
                    }
                    if (!polyphoneTrap && i + 1 < n) {
                        val w2s = "$ch${chars[i + 1]}"
                        val rw = readingMatchedWeight(w2s, "${syllables[i]} ${syllables[i + 1]}")
                        if (rw >= 300L) {
                            bestW = maxOf(bestW, rw)
                        } else if (rw == 0L && dictionary.weightOf(w2s) >= 1000L) {
                            polyphoneTrap = true
                        }
                    }
                    if (polyphoneTrap) continue
                    if (i >= 2) {
                        val w3 = readingMatchedWeight(
                            "${chars[i - 2]}${chars[i - 1]}$ch",
                            "${syllables[i - 2]} ${syllables[i - 1]} ${syllables[i]}",
                        )
                        if (w3 >= 200L) { bestW = maxOf(bestW, w3); formed3 = true }
                    }
                    if (i >= 1 && i + 1 < n) {
                        val w3 = readingMatchedWeight(
                            "${chars[i - 1]}$ch${chars[i + 1]}",
                            "${syllables[i - 1]} ${syllables[i]} ${syllables[i + 1]}",
                        )
                        if (w3 >= 200L) { bestW = maxOf(bestW, w3); formed3 = true }
                    }
                    if (i + 2 < n) {
                        val w3 = readingMatchedWeight(
                            "$ch${chars[i + 1]}${chars[i + 2]}",
                            "${syllables[i]} ${syllables[i + 1]} ${syllables[i + 2]}",
                        )
                        if (w3 >= 200L) { bestW = maxOf(bestW, w3); formed3 = true }
                    }
                    if (bestW == 0L) {
                        val chW = dictionary.weightOf(ch.toString())
                        if (isHot && chW >= 800L) {
                            bestW = chW
                        } else if (rank < 2 && chW >= 5000L) {
                            bestW = chW
                        } else {
                            continue
                        }
                    }
                    val next = chars.copyOf()
                    next[i] = ch
                    val effOrigW = if (formed3) 0L else if (origTouch >= 300L) origTouch else origChW
                    val effSusp = sp + addedAtPos * 0.85f - (if (formed3) 2f else 0f) + (if (isHot) 0f else 4f)
                    pushIfValid(
                        bChar1, String(next), effSusp, bestW, effOrigW,
                        breaks3 = breaksDict3(i, 1, next),
                    )
                    if (++addedAtPos >= 4) break
                }
            }

            // 5. 极高惊奇度 4 字跨界重切分（2+2 与 1+2+1）
            for (i in 0 until n - 3) {
                if (locked[i] || locked[i + 1] || locked[i + 2] || locked[i + 3]) continue
                var sp4 = 0f
                for (k in i until i + 4) sp4 = minOf(sp4, lp[k])
                if (sp4 > -8.5f) continue
                val cur4 = cur.substring(i, i + 4)
                val lefts = dictionary.homophones("${syllables[i]} ${syllables[i + 1]}").take(2)
                val rights = dictionary.homophones("${syllables[i + 2]} ${syllables[i + 3]}").take(2)
                for (lw in lefts) {
                    if (lw.weight < 300L || lw.word.length != 2) continue
                    for (rw in rights) {
                        if (rw.weight < 300L || rw.word.length != 2 || lw.word + rw.word == cur4) continue
                        val next = chars.copyOf()
                        next[i] = lw.word[0]; next[i + 1] = lw.word[1]
                        next[i + 2] = rw.word[0]; next[i + 3] = rw.word[1]
                        pushIfValid(bReseg, String(next), sp4, minOf(lw.weight, rw.weight), maxTouchingWeight(i, 4))
                    }
                }
                val mid = dictionary.homophones("${syllables[i + 1]} ${syllables[i + 2]}").firstOrNull()
                if (mid != null && mid.weight >= 2000L && mid.word.length == 2 && mid.word != cur.substring(i + 1, i + 3)) {
                    val c0s = dictionary.topChars(syllables[i]).take(4)
                    val c3s = dictionary.topChars(syllables[i + 3]).take(2)
                    for (c0 in c0s) {
                        for (c3 in c3s) {
                            if ("$c0${mid.word}$c3" == cur4) continue
                            val next = chars.copyOf()
                            next[i] = c0; next[i + 1] = mid.word[0]
                            next[i + 2] = mid.word[1]; next[i + 3] = c3
                            pushIfValid(bReseg, String(next), sp4 + 1.5f, mid.weight, maxTouchingWeight(i, 4))
                        }
                    }
                }
                // 1+3（如 显示一下 -> 先+试一下）与 3+1 跨边界词典重切分
                val right3s = dictionary.homophones("${syllables[i + 1]} ${syllables[i + 2]} ${syllables[i + 3]}").take(2)
                for (w3 in right3s) {
                    if (w3.weight < 300L || w3.word.length != 3) continue
                    for (c0 in dictionary.topChars(syllables[i]).take(3)) {
                        if (dictionary.weightOf(c0.toString()) < 1000L || "$c0${w3.word}" == cur4) continue
                        val next = chars.copyOf()
                        next[i] = c0; next[i + 1] = w3.word[0]
                        next[i + 2] = w3.word[1]; next[i + 3] = w3.word[2]
                        pushIfValid(bReseg, String(next), sp4 + 0.5f, w3.weight, maxTouchingWeight(i, 4))
                    }
                }
                val left3s = dictionary.homophones("${syllables[i]} ${syllables[i + 1]} ${syllables[i + 2]}").take(2)
                for (w3 in left3s) {
                    if (w3.weight < 300L || w3.word.length != 3) continue
                    for (c3 in dictionary.topChars(syllables[i + 3]).take(3)) {
                        if (dictionary.weightOf(c3.toString()) < 1000L || "${w3.word}$c3" == cur4) continue
                        val next = chars.copyOf()
                        next[i] = w3.word[0]; next[i + 1] = w3.word[1]
                        next[i + 2] = w3.word[2]; next[i + 3] = c3
                        pushIfValid(bReseg, String(next), sp4 + 0.5f, w3.weight, maxTouchingWeight(i, 4))
                    }
                }
            }

            // 6. 按家族配额合并候选（移动端可配 maxTrieNodes 控制前缀树节点预算以稳住帧率）
            val useTrieCap = maxTrieNodes > 0
            val effectiveMaxTrie = if (useTrieCap) maxTrieNodes.coerceAtLeast(32) else Int.MAX_VALUE
            val ranked = ArrayList<LmProposal>(effectiveMaxBatch)
            val seen = HashSet<String>(64)
            val triePrefixes = if (useTrieCap) HashSet<String>(effectiveMaxTrie + 32) else null
            if (triePrefixes != null) {
                for (k in 1 until n) triePrefixes.add(cur.substring(0, k))
            }
            val comparator = Comparator<LmProposal> { a, b ->
                if (kotlin.math.abs(a.suspScore - b.suspScore) > 1e-4f) {
                    a.suspScore.compareTo(b.suspScore)
                } else if (a.candWeight != b.candWeight) {
                    b.candWeight.compareTo(a.candWeight)
                } else {
                    a.text.compareTo(b.text)
                }
            }
            fun takeFrom(bucket: MutableList<LmProposal>, cap: Int, ignoreTrieCap: Boolean = false) {
                if (bucket.isEmpty() || cap <= 0 || ranked.size >= effectiveMaxBatch) return
                bucket.sortWith(comparator)
                var added = 0
                for (item in bucket) {
                    if (added >= cap || ranked.size >= effectiveMaxBatch) break
                    if (item.text in seen) continue
                    if (triePrefixes != null && !ignoreTrieCap && ranked.size >= 6) {
                        var newNodes = 0
                        for (k in 1 until item.text.length) {
                            if (item.text.substring(0, k) !in triePrefixes) newNodes++
                        }
                        if (triePrefixes.size + newNodes > effectiveMaxTrie) continue
                    }
                    seen.add(item.text)
                    if (triePrefixes != null) {
                        for (k in 1 until item.text.length) triePrefixes.add(item.text.substring(0, k))
                    }
                    ranked.add(item)
                    added++
                }
            }
            takeFrom(bStruct, 6, ignoreTrieCap = true)
            takeFrom(bConf, 6)
            takeFrom(bReseg, 6)
            takeFrom(bWord2, 14)
            takeFrom(bChar1, 12)
            if (ranked.size < effectiveMaxBatch) {
                takeFrom(bWord2, effectiveMaxBatch - ranked.size)
                takeFrom(bChar1, effectiveMaxBatch - ranked.size)
                takeFrom(bReseg, effectiveMaxBatch - ranked.size)
                takeFrom(bConf, effectiveMaxBatch - ranked.size)
            }
            if (ranked.isEmpty()) break
            if (budgetExpired()) {
                scorerFailed = true
                break
            }

            val batch = ArrayList<String>((if (hasBaseTotal) 0 else 1) + ranked.size)
            if (!hasBaseTotal) batch.add(cur)
            for (p in ranked) batch.add(p.text)

            val scores = score(context, batch, rightContext)
            if (scores == null || scores.size != batch.size) {
                scorerFailed = true
                break
            }
            val scoreOffset = if (hasBaseTotal) 0 else {
                if (!scores[0].isFinite()) {
                    scorerFailed = true
                    break
                }
                baseTotal = scores[0] * n
                1
            }
            scoredCleanly = true

            var bestIdx = -1
            var bestEff = 0f
            var bestRawDelta = 0f
            for (i in ranked.indices) {
                val sc = scores[scoreOffset + i]
                if (!sc.isFinite()) continue
                val p = ranked[i]
                val delta = sc * n - baseTotal
                var freqAdj = 0f
                if (!p.structural && p.candWeight > 0L) {
                    if (p.origSpanWeight > 0L) {
                        val ratio = kotlin.math.ln((p.origSpanWeight + 50.0) / (p.candWeight + 50.0))
                        freqAdj = if (ratio > 0.0) {
                            (-0.25 * minOf(3.0, ratio)).toFloat()
                        } else {
                            (-0.20 * maxOf(-2.0, ratio)).toFloat()
                        }
                    } else {
                        val prior = kotlin.math.ln((p.candWeight + 50.0) / 800.0)
                        freqAdj = (prior * 0.15).coerceIn(-0.35, 0.35).toFloat()
                        if (p.orphanRescue && freqAdj < 0f) freqAdj = 0f
                    }
                }
                val effDelta = delta + freqAdj + p.structBonus - (if (p.breaksDict3) 2f else 0f)
                val minDelta = when {
                    p.structural -> 0.8f
                    p.pronounOnly && context.isEmpty() -> 4.2f
                    p.orphanRescue && delta >= 0.10f -> 0.10f
                    p.suspScore <= -9.2f && p.candWeight >= 500L && p.origSpanWeight == 0L -> 0.8f
                    p.suspScore <= -9.2f && p.candWeight >= 500L && p.origSpanWeight < 5000L -> 1.0f
                    p.suspScore <= -8.8f && p.candWeight >= 500L -> 1.6f
                    p.origSpanWeight >= 5000L -> 2.4f
                    else -> 1.9f
                }
                if (effDelta >= minDelta && effDelta > bestEff) {
                    bestEff = effDelta
                    bestRawDelta = delta
                    bestIdx = i
                }
            }
            if (bestIdx < 0) break
            val wonStructural = ranked[bestIdx].structural
            cur = ranked[bestIdx].text
            if (wonStructural && n == 4) break
            if (bestRawDelta < 1.8f && bestEff < 2.2f) break
        }

        if (cacheKey != null && scoredCleanly && !scorerFailed) {
            synchronized(lmRefineCache) {
                if (lmRefineCache.size >= LM_REFINE_CACHE_SIZE) {
                    lmRefineCache.remove(lmRefineCache.keys.first())
                }
                lmRefineCache[cacheKey] = cur
            }
        }
        return buildLmRefinedResult(
            candidates = candidates,
            first = first,
            initStr = initStr,
            refined = cur,
            canonicalReading = canonicalReading,
            traditional = traditional,
            blocked = blocked,
        )
    }

    private fun buildLmRefinedResult(
        candidates: List<String>,
        first: String,
        initStr: String,
        refined: String,
        canonicalReading: String,
        traditional: Boolean,
        blocked: Set<String>,
    ): Result? {
        if (refined == initStr) return null
        val display = if (traditional) HanVariant.toTraditional(refined) else refined
        if (display == first || display in blocked || refined in blocked) return null
        val ordered = candidates.filterNotTo(ArrayList(candidates.size + 1)) { it == display }
        ordered.add(0, display)
        return Result(ordered, display, canonicalReading)
    }

    private const val LM_REFINE_CACHE_SIZE = 32
    private val lmRefineCache = LinkedHashMap<String, String>(LM_REFINE_CACHE_SIZE, 0.75f, true)

    private val PARTICLE_BY_SYLLABLE = mapOf(
        "bu" to '不',
        "mei" to '没',
        "yi" to '一',
        "le" to '了',
    )

    private val BU_COLLISION_TAILS = charArrayOf('部', '步', '补', '布', '捕', '埠')

    private val CONFUSION_GROUPS = listOf(
        charArrayOf('在', '再'),
        charArrayOf('做', '作'),
        charArrayOf('他', '她', '它'),
        charArrayOf('像', '向'),
        charArrayOf('已', '以'),
        charArrayOf('的', '得', '地'),
        charArrayOf('那', '哪'),
        charArrayOf('须', '需'),
        charArrayOf('带', '代'),
        charArrayOf('因', '应'),
        charArrayOf('进', '近'),
        charArrayOf('常', '长'),
        charArrayOf('清', '轻'),
        charArrayOf('响', '想'),
        charArrayOf('站', '战'),
        charArrayOf('坐', '座'),
    )

    /** 只对历史单次误选让位，保留原候选供主动重选。 */
    fun preferCompleteEnding(
        candidates: List<String>,
        dictionary: SentenceLexicon,
        reading: String,
        spellingOf: (String) -> String,
    ): List<String> {
        val first = candidates.firstOrNull() ?: return candidates
        if (first.length < 4 || first in dictionary.words || first.takeLast(2) in dictionary.words) return candidates
        val prefix = first.dropLast(1)
        val better = candidates.firstOrNull {
            it != first && it.length == first.length && it.startsWith(prefix) &&
                spellingOf(it) == reading && dictionary.weightOf(it.takeLast(2)) >= 300 &&
                dictionary.weightOf(it.takeLast(3)) >= 300
        } ?: return candidates
        return CandidateOrder.promote(candidates, listOf(better))
    }
}
