package dev.yunluo.zheguang.core

/**
 * 显式「语音纠错」规则（错词 -> 正词）。
 *
 * - 每行一条，支持 `->`、`→`、`=`、`\t` 或首个空白分隔。
 * - 从左往右扫，同位置优先匹配最长的错词；替换后的片段不再二次匹配（避免 A->B、B->C 连环替换）。
 * - 英文错词要求整词边界（不误改单词内部子串），中文按原文匹配。
 */
class VoiceCorrectionRules private constructor(
    private val byPrefix: Map<Int, List<Pair<String, String>>>,
    private val single: Map<Char, Pair<String, String>>,
) {
    val size: Int = byPrefix.values.sumOf { it.size } + single.size

    fun apply(text: String): String {
        if (size == 0 || text.isEmpty()) return text
        var out: StringBuilder? = null
        var copied = 0
        var i = 0
        while (i < text.length) {
            val first = text[i].lowercaseChar()
            val hit = (if (i + 1 < text.length) {
                byPrefix[prefixKey(first, text[i + 1])]?.firstOrNull { (wrong, _) -> matchesAt(text, i, wrong) }
            } else {
                null
            }) ?: single[first]?.takeIf { matchesAt(text, i, it.first) }
            if (hit == null) {
                i++
                continue
            }
            val sb = out ?: StringBuilder(text.length + 8).also { out = it }
            sb.append(text, copied, i).append(hit.second)
            i += hit.first.length
            copied = i
        }
        return out?.append(text, copied, text.length)?.toString() ?: text
    }

    private fun matchesAt(text: String, at: Int, wrong: String): Boolean {
        if (!text.regionMatches(at, wrong, 0, wrong.length, ignoreCase = wrong.any(::isAsciiAlphaNum))) return false
        val end = at + wrong.length
        if (isAsciiAlphaNum(wrong.first()) && at > 0 && isAsciiAlphaNum(text[at - 1])) return false
        if (isAsciiAlphaNum(wrong.last()) && end < text.length && isAsciiAlphaNum(text[end])) return false
        return true
    }

    companion object {
        val EMPTY = VoiceCorrectionRules(emptyMap(), emptyMap())
        private val SEPARATORS = listOf("->", "→", "=", "\t")

        private fun isAsciiAlphaNum(c: Char): Boolean = c.code < 128 && c.isLetterOrDigit()

        private fun prefixKey(a: Char, b: Char): Int =
            (a.lowercaseChar().code shl 16) or b.lowercaseChar().code

        fun parseLine(line: String): Pair<String, String>? {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return null
            val sep = SEPARATORS
                .mapNotNull { s -> trimmed.indexOf(s).takeIf { it > 0 }?.let { it to s.length } }
                .minByOrNull { it.first }
                ?: trimmed.indexOfFirst { it.isWhitespace() }.takeIf { it > 0 }?.let { it to 1 }
                ?: return null
            val wrong = trimmed.substring(0, sep.first).trim()
            val right = trimmed.substring(sep.first + sep.second).trim()
            return if (wrong.isEmpty() || right.isEmpty() || wrong == right) null else wrong to right
        }

        fun parse(rulesText: String): VoiceCorrectionRules {
            if (rulesText.isBlank()) return EMPTY
            val pairs = LinkedHashMap<String, String>()
            rulesText.lineSequence()
                .mapNotNull(::parseLine)
                .forEach { (wrong, right) ->
                    pairs.remove(wrong)
                    pairs[wrong] = right
                }
            if (pairs.isEmpty()) return EMPTY
            val (longer, short) = pairs.entries.map { it.key to it.value }.partition { it.first.length > 1 }
            val byPrefix = longer.groupBy { prefixKey(it.first[0], it.first[1]) }
                .mapValues { (_, list) -> list.sortedByDescending { it.first.length } }
            return VoiceCorrectionRules(byPrefix, short.associateBy { it.first[0].lowercaseChar() })
        }
    }
}

/**
 * 基于用户词库（联系人、手动词、快捷短语、自学习历史词、导入词库）与个人上下词搭配的同音/模糊音纠错器。
 *
 * 专门解决人名、专有名词在语音识别中被听成常见同音词的问题，只针对 2~6 字中文词替换，
 * 通过多候选动态规划、个人二元搭配与词频保护保证整句流畅度。
 */
class VoiceDictCorrector private constructor(
    private val exactIndex: Map<String, List<Target>>,
    private val fuzzyIndex: Map<String, List<Target>>,
    private val wordStats: Map<String, WordStat>,
    private val protectedWords: Set<String>,
    val personalProtectedWords: Set<String>,
    private val fuzzyIds: Set<String>,
    private val maxWordLength: Int,
    private val personalBigrams: ((prev: String, next: String) -> Int)?,
    private val wordWeight: ((String) -> Int)?,
) {

    data class Target(
        val word: String,
        val pinyin: String,
        /** 4 = 通讯录人名，3 = 手动添加词，2 = 快捷短语 / 导入词库，1 = 自学习历史词。 */
        val priority: Int,
        val count: Int = 1,
        val personalScore: Double = 0.0,
        val fromLearned: Boolean = false,
    )

    private data class WordStat(
        var maxPriority: Int = 0,
        var maxCount: Int = 0,
        var maxPersonalScore: Double = 0.0,
        var fromLearned: Boolean = false,
    )

    private data class BaselineSpan(
        val start: Int,
        val end: Int,
        val weight: Int,
        val isProtected: Boolean,
    )

    val isEmpty: Boolean get() = exactIndex.isEmpty()

    fun correct(text: String, prevWord: String = ""): String {
        if (isEmpty || text.length < 2) return text
        var out: StringBuilder? = null
        var copied = 0
        var i = 0
        while (i < text.length) {
            if (!isHan(text[i])) {
                i++
                continue
            }
            var runEnd = i + 1
            while (runEnd < text.length && isHan(text[runEnd])) runEnd++
            val runLen = runEnd - i
            if (runLen >= 2) {
                val leadingPrev = if (i == 0) prevWord else ""
                val correctedRun = correctHanRun(text.substring(i, runEnd), leadingPrev)
                if (correctedRun != null) {
                    val sb = out ?: StringBuilder(text.length + 8).also { out = it }
                    sb.append(text, copied, i).append(correctedRun)
                    copied = runEnd
                }
            }
            i = runEnd
        }
        return out?.append(text, copied, text.length)?.toString() ?: text
    }

    private fun wordWeightOf(word: String): Int =
        wordWeight?.invoke(word) ?: if (AssociationTable.containsWord(word)) 2500 else if (PinyinLexicon.hasWord(word)) 500 else 0

    private fun keepWordScore(word: String, len: Int, inProt: Boolean): Float {
        val base = WORD_STEP * (len - 1)
        val freq = standardWordFreqBonus(wordWeight?.invoke(word) ?: 0)
        val prot = if (inProt) PROTECTED_BONUS else 0f
        return base + freq + prot
    }

    private fun computeBaselineSpans(run: String, leadingPrevWord: String = ""): List<BaselineSpan> {
        val n = run.length
        val dpScore = FloatArray(n + 1) { Float.NEGATIVE_INFINITY }
        val dpPrev = IntArray(n + 1) { -1 }
        val dpWeight = IntArray(n + 1)
        val dpProt = BooleanArray(n + 1)
        val dpText = arrayOfNulls<String>(n + 1)
        dpScore[0] = 0f

        val maxScan = maxOf(maxWordLength, MAX_STANDARD_WORD_LEN)
        for (i in 0 until n) {
            if (dpScore[i] == Float.NEGATIVE_INFINITY) continue
            val prevToken = if (i == 0) leadingPrevWord else dpText[i].orEmpty()

            val chStr = run.substring(i, i + 1)
            val chScore = dpScore[i] + if (prevToken.isNotEmpty()) associationBonus(prevToken, chStr) else 0f
            if (chScore > dpScore[i + 1]) {
                dpScore[i + 1] = chScore
                dpPrev[i + 1] = i
                dpWeight[i + 1] = 0
                dpProt[i + 1] = false
                dpText[i + 1] = chStr
            }

            val maxKeepLen = minOf(maxScan, n - i)
            for (len in 2..maxKeepLen) {
                val slice = run.substring(i, i + len)
                val inStd = isStandardWord(slice)
                val inProt = slice in protectedWords
                if (!inStd && !inProt) continue
                val edge = keepWordScore(slice, len, inProt) +
                    if (prevToken.isNotEmpty()) associationBonus(prevToken, slice) else 0f
                if (dpScore[i] + edge > dpScore[i + len]) {
                    dpScore[i + len] = dpScore[i] + edge
                    dpPrev[i + len] = i
                    dpWeight[i + len] = wordWeight?.invoke(slice) ?: 0
                    dpProt[i + len] = inProt
                    dpText[i + len] = slice
                }
            }
        }

        val spans = ArrayList<BaselineSpan>()
        var cursor = n
        while (cursor > 0) {
            val prev = dpPrev[cursor]
            if (prev < 0) break
            if (cursor - prev >= 2) {
                spans.add(BaselineSpan(prev, cursor, dpWeight[cursor], dpProt[cursor]))
            }
            cursor = prev
        }
        spans.reverse()
        return spans
    }

    private fun crossesIntactBaselineWord(spans: List<BaselineSpan>, start: Int, end: Int): Boolean {
        for (sp in spans) {
            if (sp.end <= start) continue
            if (sp.start >= end) break
            if (start <= sp.start && end >= sp.end) continue
            return true
        }
        return false
    }

    private fun correctHanRun(run: String, leadingPrevWord: String = ""): String? {
        val n = run.length
        val baseSpans = computeBaselineSpans(run, leadingPrevWord)
        val syllables = runSyllables(run, baseSpans)
        val dpScore = FloatArray(n + 1) { Float.NEGATIVE_INFINITY }
        val dpPrev = IntArray(n + 1) { -1 }
        val dpText = arrayOfNulls<String>(n + 1)
        val dpChanged = BooleanArray(n + 1)
        dpScore[0] = 0f

        fun relax(from: Int, to: Int, token: String, edgeScore: Float, changed: Boolean) {
            val total = dpScore[from] + edgeScore
            if (total > dpScore[to]) {
                dpScore[to] = total
                dpPrev[to] = from
                dpText[to] = token
                dpChanged[to] = changed
            }
        }

        val maxScan = maxOf(maxWordLength, MAX_STANDARD_WORD_LEN)
        for (i in 0 until n) {
            if (dpScore[i] == Float.NEGATIVE_INFINITY) continue
            val prevToken = if (i == 0) leadingPrevWord else dpText[i].orEmpty()

            // 1. 保留当前单字
            val chStr = run.substring(i, i + 1)
            val charAssoc = if (prevToken.isNotEmpty()) associationBonus(prevToken, chStr) else 0f
            relax(i, i + 1, chStr, charAssoc, changed = false)

            // 2. 保留常见标准词或用户保护词（按词频加权，保证整句分词流畅度）
            val maxKeepLen = minOf(maxScan, n - i)
            for (len in 2..maxKeepLen) {
                val slice = run.substring(i, i + len)
                val inStd = isStandardWord(slice)
                val inProt = slice in protectedWords
                if (!inStd && !inProt) continue
                val edge = keepWordScore(slice, len, inProt) +
                    if (prevToken.isNotEmpty()) associationBonus(prevToken, slice) else 0f
                relax(i, i + len, slice, edge, changed = false)

                // 4~6 字中低频复合标准词（如 折光输入法）的前缀个人专有词组合纠偏（晢珖 + 输入法）
                if (inStd && !inProt && len in 4..6 && wordWeightOf(slice) <= 3500 &&
                    !crossesIntactBaselineWord(baseSpans, i, i + len)
                ) {
                    val maxPrefix = minOf(3, len - 2)
                    for (pLen in 2..maxPrefix) {
                        val suffix = run.substring(i + pLen, i + len)
                        if (!isStandardWord(suffix)) continue
                        val pSyl = syllables.subList(i, i + pLen)
                        if (pSyl.any { it == null }) continue
                        val pKey = pSyl.joinToString(" ") { it!! }
                        val pHits = exactIndex[pKey] ?: continue
                        val prefix = run.substring(i, i + pLen)
                        val prefixKeep = keepWordScore(prefix, pLen, false)
                        for (cand in pHits) {
                            if (isStandardWord(cand.word)) continue
                            val pBonus = replacementScore(prefix, cand, fuzzy = false, prevToken = prevToken)
                            if (pBonus == null || pBonus <= prefixKeep) continue
                            val gain = pBonus - prefixKeep
                            val assoc = if (prevToken.isNotEmpty()) associationBonus(prevToken, cand.word) else 0f
                            relax(i, i + len, cand.word + suffix, keepWordScore(slice, len, false) + gain + assoc, changed = true)
                        }
                    }
                }
            }

            // 3. 候选词库同音/模糊音替换（严禁跨词界切裂完整基线标准词）
            val maxTargetLen = minOf(maxWordLength, n - i)
            for (len in maxTargetLen downTo 2) {
                if (crossesIntactBaselineWord(baseSpans, i, i + len)) continue
                val subSyl = syllables.subList(i, i + len)
                if (subSyl.any { it == null }) continue
                val slice = run.substring(i, i + len)
                val exactKey = subSyl.joinToString(" ") { it!! }

                val exactHits = exactIndex[exactKey]
                if (exactHits != null) {
                    for (cand in exactHits) {
                        val bonus = replacementScore(slice, cand, fuzzy = false, prevToken = prevToken)
                        if (bonus != null) {
                            val assoc = if (prevToken.isNotEmpty()) associationBonus(prevToken, cand.word) else 0f
                            relax(i, i + len, cand.word, bonus + assoc, changed = true)
                        }
                    }
                }

                if (fuzzyIds.isNotEmpty()) {
                    val fuzzyKey = subSyl.joinToString(" ") { normalizeFuzzySyllable(it!!, fuzzyIds) }
                    val fuzzyHits = fuzzyIndex[fuzzyKey]
                    if (fuzzyHits != null) {
                        for (cand in fuzzyHits) {
                            val bonus = replacementScore(slice, cand, fuzzy = true, prevToken = prevToken)
                            if (bonus != null) {
                                val assoc = if (prevToken.isNotEmpty()) associationBonus(prevToken, cand.word) else 0f
                                relax(i, i + len, cand.word, bonus + assoc, changed = true)
                            }
                        }
                    }
                }
            }
        }

        // 回溯整句最优路径；若路径上没有发生过任何替换，直接返回 null 零分配
        var cursor = n
        var anyChanged = false
        val parts = ArrayList<String>()
        while (cursor > 0) {
            val prev = dpPrev[cursor]
            if (prev < 0) return null
            if (dpChanged[cursor]) anyChanged = true
            parts.add(dpText[cursor] ?: run.substring(prev, cursor))
            cursor = prev
        }
        if (!anyChanged) return null
        val sb = StringBuilder(n + 4)
        for (idx in parts.lastIndex downTo 0) sb.append(parts[idx])
        return sb.toString()
    }

    private fun isStandardWord(word: String): Boolean =
        AssociationTable.containsWord(word) || PinyinLexicon.hasWord(word)

    private fun personalAssocCount(prev: String, next: String): Int {
        val fn = personalBigrams ?: return 0
        if (prev.isEmpty() || next.isEmpty()) return 0
        val exact = fn(prev, next)
        if (exact > 0) return exact
        if (prev.length >= 3) {
            return fn(prev.takeLast(2), next)
        }
        return 0
    }

    private fun associationBonus(prev: String, next: String): Float {
        if (prev.isEmpty() || next.isEmpty()) return 0f
        val staticB = if (AssociationTable.hasAssociation(prev, next)) ASSOC_BONUS else 0f
        var personalB = 0f
        val fn = personalBigrams
        if (fn != null) {
            val exact = fn(prev, next)
            if (exact > 0) {
                personalB = minOf(3.5f, 1.8f + 0.65f * kotlin.math.ln(1.0 + exact).toFloat())
            } else if (prev.length >= 3) {
                val sufCnt = fn(prev.takeLast(2), next)
                if (sufCnt > 0) {
                    personalB = minOf(3.0f, 1.5f + 0.55f * kotlin.math.ln(1.0 + sufCnt).toFloat())
                }
            }
        }
        if (personalB > 0f && staticB > 0f) {
            return minOf(3.8f, personalB + 0.3f)
        }
        return maxOf(staticB, personalB)
    }

    /**
     * 计算将 [slice] 替换为 [target] 的得分；返回 null 表示禁止替换。
     *
     * 核心原则：整句通顺度优先。若原文切分本就是完整标准词，
     * 允许通讯录/手动词精确同音覆盖、个人上下词搭配命中覆盖、或极高置信度的非标准个人专有词覆盖，
     * 并尊重静态搭配与基础高频词保护，绝不破坏正常高频句子。
     */
    private fun replacementScore(
        slice: String,
        target: Target,
        fuzzy: Boolean,
        prevToken: String,
    ): Float? {
        if (slice == target.word) return null
        if (slice in protectedWords) return null

        val targetIsStd = isStandardWord(target.word)
        val targetWeight = wordWeight?.invoke(target.word)
            ?: if (AssociationTable.containsWord(target.word)) 2500 else if (PinyinLexicon.hasWord(target.word)) 500 else 0
        val targetPairCnt = if (prevToken.isNotEmpty()) personalAssocCount(prevToken, target.word) else 0
        val slicePairCnt = if (prevToken.isNotEmpty()) personalAssocCount(prevToken, slice) else 0
        val strongPersonalContext = targetPairCnt >= 1 && slicePairCnt == 0 && target.count >= 3

        val sliceStat = wordStats[slice]
        if (sliceStat != null) {
            if (sliceStat.maxPriority > target.priority) return null
            if (sliceStat.maxPriority == target.priority) {
                if (sliceStat.maxPriority >= PRIORITY_MANUAL) return null
                val dominantPersonal = !fuzzy && !targetIsStd &&
                    target.count >= 10 && target.count >= sliceStat.maxCount * 4
                val contextPersonal = !fuzzy && !targetIsStd && strongPersonalContext
                if (!dominantPersonal && !contextPersonal) return null
            }
        }

        val base = WORD_STEP * (slice.length - 1)
        val intactStandard = isStandardWord(slice)
        if (intactStandard) {
            if (fuzzy) return null
            val sliceWeight = wordWeightOf(slice)
            val keepBase = base + standardWordFreqBonus(wordWeight?.invoke(slice) ?: 0)
            if (target.priority >= PRIORITY_MANUAL) {
                val tierBonus = if (target.priority >= PRIORITY_CONTACT) 0.25f else 0f
                return keepBase + MANUAL_VS_STANDARD_BONUS + tierBonus
            }
            val allowContextTarget = !targetIsStd || (targetWeight in 1 until 1000)
            if (allowContextTarget && strongPersonalContext &&
                (sliceWeight <= 3500 || (targetPairCnt >= 2 && target.count >= 5))
            ) {
                return keepBase - 0.5f
            }
            if (!targetIsStd && !VoiceHotwords.isDecomposableCommonHanPhrase(target.word, ::isStandardWord)) {
                if (sliceWeight <= 1000) {
                    val highFreqOrRecent = target.count >= 15 ||
                        (target.fromLearned && target.count >= 5 && target.personalScore >= 5.5)
                    if (highFreqOrRecent) return keepBase + LEARNED_VS_STANDARD_BONUS
                } else if (sliceWeight <= 3500 &&
                    (target.count >= 100 || (slice.length >= 4 && (target.count >= 5 || target.personalScore >= 3.5)))
                ) {
                    return keepBase + LEARNED_VS_STANDARD_BONUS
                }
            }
            return null
        }

        // 批量层禁止拿常见标准词或含核心虚词的切片乱改未成词片段，避免出现 轻矿石 / 绘制结巴 / 是别上
        if (target.priority <= PRIORITY_LEARNED) {
            if (containsCoreFunctionChar(slice)) return null
            if (targetIsStd) {
                if (fuzzy || !strongPersonalContext || targetWeight >= 1000) return null
            }
        }

        // 替换非标准片段一律带声学偏离惩罚（只能合并碎片，绝不拆散已有整词）
        if (fuzzy) {
            if (target.priority >= PRIORITY_MANUAL) {
                return base - (if (target.priority >= PRIORITY_CONTACT) 1.5f else 2.0f)
            }
            if (target.priority >= PRIORITY_IMPORTED) {
                return base - 2.5f
            }
            val strongLearned = !targetIsStd && !containsCoreFunctionChar(slice) && (
                (slice.length >= 3 && target.count >= 5) ||
                    target.count >= 15 ||
                    (target.fromLearned && target.count >= 5 && target.personalScore >= 5.5)
                )
            if (!strongLearned) return null
            return base - 2.5f
        }

        val penalty = when {
            target.priority >= PRIORITY_CONTACT -> 0.5f
            target.priority >= PRIORITY_MANUAL -> 1.0f
            target.priority >= PRIORITY_IMPORTED -> 1.5f
            target.count >= 10 || target.personalScore >= 5.0 -> 2.15f
            else -> 2.3f
        }
        val tieBreak = minOf(0.25f, 0.05f * target.personalScore.toFloat())
        return base - penalty + tieBreak
    }

    companion object {
        const val PRIORITY_LEARNED = 1
        const val PRIORITY_IMPORTED = 2
        const val PRIORITY_MANUAL = 3
        const val PRIORITY_CONTACT = 4

        private const val MIN_WORD_LEN = 2
        private const val MAX_WORD_LEN = 6
        private const val MAX_STANDARD_WORD_LEN = 6
        private const val MAX_CANDIDATES_PER_KEY = 4

        /** 每多并成一个连续汉字给出的整词内聚分，跨词边界切裂必然损失该分值。 */
        private const val WORD_STEP = 4.0f
        private const val PROTECTED_BONUS = 2.0f
        private const val ASSOC_BONUS = 1.5f
        private const val MANUAL_VS_STANDARD_BONUS = 0.5f
        private const val LEARNED_VS_STANDARD_BONUS = 0.25f

        private val CORE_FUNCTION_CHARS = setOf(
            '的', '了', '着', '过', '是', '不', '没', '我', '你', '他', '她', '它',
            '在', '有', '这', '那', '就', '也', '都', '要', '会', '能', '把', '被',
            '给', '让', '吗', '呢', '吧', '啊', '呀', '个', '和', '跟',
        )

        val EMPTY = VoiceDictCorrector(
            exactIndex = emptyMap(),
            fuzzyIndex = emptyMap(),
            wordStats = emptyMap(),
            protectedWords = emptySet(),
            personalProtectedWords = emptySet(),
            fuzzyIds = emptySet(),
            maxWordLength = MAX_WORD_LEN,
            personalBigrams = null,
            wordWeight = null,
        )

        private fun isHan(c: Char): Boolean = c in '\u4E00'..'\u9FFF'

        private fun containsCoreFunctionChar(s: String): Boolean = s.any { it in CORE_FUNCTION_CHARS }

        private fun standardWordFreqBonus(weight: Int): Float =
            if (weight <= 0) 0f else minOf(0.8f, 0.08f * kotlin.math.ln(1.0 + weight).toFloat())

        private fun runSyllables(run: String, baseSpans: List<BaselineSpan>): List<String?> {
            val whole = PinyinLexicon.pinyin(run)
            if (whole != null) {
                val parts = whole.split(' ')
                if (parts.size == run.length) return parts
            }
            val out = MutableList<String?>(run.length) { idx ->
                PinyinLexicon.pinyin(run[idx].toString())
            }
            for (sp in baseSpans) {
                val w = run.substring(sp.start, sp.end)
                if (!PinyinLexicon.hasWord(w)) continue
                val wpy = PinyinLexicon.pinyin(w) ?: continue
                val parts = wpy.split(' ')
                if (parts.size == sp.end - sp.start) {
                    for (k in parts.indices) out[sp.start + k] = parts[k]
                }
            }
            return out
        }

        private fun targetBetter(a: Target, b: Target): Boolean {
            if (a.priority != b.priority) return a.priority > b.priority
            if (kotlin.math.abs(a.personalScore - b.personalScore) > 1e-9) {
                return a.personalScore > b.personalScore
            }
            return a.count > b.count
        }

        private fun insertCandidate(list: MutableList<Target>, cand: Target) {
            val idx = list.indexOfFirst { it.word == cand.word }
            if (idx >= 0) {
                if (targetBetter(cand, list[idx])) {
                    list[idx] = cand
                }
            } else {
                list.add(cand)
            }
            list.sortWith { a, b ->
                when {
                    targetBetter(a, b) -> -1
                    targetBetter(b, a) -> 1
                    else -> 0
                }
            }
            if (list.size > MAX_CANDIDATES_PER_KEY) {
                list.subList(MAX_CANDIDATES_PER_KEY, list.size).clear()
            }
        }

        fun normalizeFuzzySyllable(syllable: String, fuzzyIds: Set<String>): String {
            var s = syllable.trim().lowercase()
            if (s.isEmpty()) return s
            // 声母模糊（按先长后短顺序归一）
            if ("zh_z" in fuzzyIds && s.startsWith("zh")) s = "z" + s.substring(2)
            if ("ch_c" in fuzzyIds && s.startsWith("ch")) s = "c" + s.substring(2)
            if ("sh_s" in fuzzyIds && s.startsWith("sh")) s = "s" + s.substring(2)
            if ("n_l" in fuzzyIds && s.startsWith("l")) s = "n" + s.substring(1)
            if ("f_h" in fuzzyIds && s.startsWith("h")) s = "f" + s.substring(1)
            if ("r_l" in fuzzyIds && s.startsWith("r")) s = "l" + s.substring(1)
            // 韵母模糊
            if ("iang_ian" in fuzzyIds && s.endsWith("iang")) s = s.dropLast(4) + "ian"
            if ("uang_uan" in fuzzyIds && s.endsWith("uang")) s = s.dropLast(4) + "uan"
            if ("ang_an" in fuzzyIds && s.endsWith("ang")) s = s.dropLast(3) + "an"
            if ("eng_en" in fuzzyIds && s.endsWith("eng")) s = s.dropLast(3) + "en"
            if ("ing_in" in fuzzyIds && s.endsWith("ing")) s = s.dropLast(3) + "in"
            return s
        }

        fun build(
            targets: List<Target>,
            fuzzyIds: Set<String> = emptySet(),
            protectedWords: Set<String> = emptySet(),
            personalBigrams: ((prev: String, next: String) -> Int)? = null,
            wordWeight: ((String) -> Int)? = null,
        ): VoiceDictCorrector {
            if (targets.isEmpty()) return EMPTY
            val normalizedFuzzy = FuzzyPinyinRules.normalize(fuzzyIds)
            val exactIndex = HashMap<String, MutableList<Target>>(targets.size)
            val fuzzyIndex = HashMap<String, MutableList<Target>>(targets.size)
            val wordStats = HashMap<String, WordStat>(targets.size)
            val personalProtected = HashSet<String>(protectedWords)
            var maxLen = MIN_WORD_LEN
            val isStdFn: (String) -> Boolean = { w ->
                AssociationTable.containsWord(w) || PinyinLexicon.hasWord(w)
            }

            for (raw in targets) {
                val word = raw.word.trim()
                if (word.length !in MIN_WORD_LEN..MAX_WORD_LEN || !word.all(::isHan)) continue
                val rawPinyin = raw.pinyin.ifBlank { PinyinLexicon.pinyin(word).orEmpty() }
                val syllables = rawPinyin.trim().lowercase()
                    .replace('ü', 'v')
                    .split(Regex("\\s+"))
                    .filter { it.isNotEmpty() }
                if (syllables.size != word.length) continue

                val effScore = if (raw.personalScore > 0.0) {
                    raw.personalScore
                } else {
                    kotlin.math.ln(1.0 + raw.count.coerceAtLeast(0).toDouble())
                }
                val stat = wordStats.getOrPut(word) { WordStat() }
                if (raw.priority > stat.maxPriority) stat.maxPriority = raw.priority
                if (raw.count > stat.maxCount) stat.maxCount = raw.count
                if (effScore > stat.maxPersonalScore) stat.maxPersonalScore = effScore
                if (raw.fromLearned) stat.fromLearned = true

                val isStd = isStdFn(word)
                val stdWeight = wordWeight?.invoke(word)
                    ?: if (AssociationTable.containsWord(word)) 2500 else if (PinyinLexicon.hasWord(word)) 500 else 0

                if (raw.priority <= PRIORITY_LEARNED) {
                    if (!raw.fromLearned && raw.count < 5) continue
                    if (word.length == 2 && containsCoreFunctionChar(word)) continue
                    if (word.length >= 3 && VoiceHotwords.isDecomposableCommonHanPhrase(word, isStdFn)) continue
                    if (isStd && stdWeight >= 1000) continue
                }

                if (raw.priority >= PRIORITY_IMPORTED ||
                    (!isStd && (raw.count >= 3 || (raw.fromLearned && effScore >= 2.5)))
                ) {
                    personalProtected.add(word)
                }

                maxLen = maxOf(maxLen, word.length)

                val cleanTarget = raw.copy(
                    word = word,
                    pinyin = syllables.joinToString(" "),
                    personalScore = effScore,
                )
                insertCandidate(exactIndex.getOrPut(cleanTarget.pinyin) { ArrayList(2) }, cleanTarget)

                if (normalizedFuzzy.isNotEmpty()) {
                    val fKey = syllables.joinToString(" ") { normalizeFuzzySyllable(it, normalizedFuzzy) }
                    insertCandidate(fuzzyIndex.getOrPut(fKey) { ArrayList(2) }, cleanTarget)
                }
            }

            if (exactIndex.isEmpty()) return EMPTY
            return VoiceDictCorrector(
                exactIndex = exactIndex,
                fuzzyIndex = fuzzyIndex,
                wordStats = wordStats,
                protectedWords = protectedWords,
                personalProtectedWords = personalProtected,
                fuzzyIds = normalizedFuzzy,
                maxWordLength = maxLen,
                personalBigrams = personalBigrams,
                wordWeight = wordWeight,
            )
        }
    }
}

/** 从通讯录显示名提取干净的 2~4 字中文人名（剥离括号备注、手机号与分隔符）。 */
object ContactNameExtractor {

    private val BRACKET_REMARK = Regex("\\([^)]*\\)|（[^）]*）|\\[[^\\]]*]|【[^】]*】")
    private val HAN_SEGMENT = Regex("[\\u4E00-\\u9FFF]+")

    fun extractSingle(rawName: String): String? {
        val stripped = BRACKET_REMARK.replace(rawName, " ").trim()
        if (stripped.isEmpty()) return null
        val candidate = HAN_SEGMENT.find(stripped)?.value ?: return null
        return candidate.takeIf { it.length in 2..4 }
    }

    fun extractChineseNames(rawNames: Iterable<String>, limit: Int = 300): List<String> {
        if (limit <= 0) return emptyList()
        val seen = LinkedHashSet<String>()
        for (raw in rawNames) {
            val clean = extractSingle(raw) ?: continue
            if (seen.add(clean) && seen.size >= limit) break
        }
        return seen.toList()
    }
}

/**
 * 语音后处理纠错总入口：
 * 1) 用户词库与打字历史同音/模糊音/上下词搭配纠错
 * 2) 自学习英文专有词大小写还原（避开 URL/路径/文件名）
 * 3) 显式纠错规则兜底
 */
class VoiceCorrector(
    private val dictCorrector: VoiceDictCorrector = VoiceDictCorrector.EMPTY,
    private val rules: VoiceCorrectionRules = VoiceCorrectionRules.EMPTY,
    private val englishCaseMap: Map<String, String> = emptyMap(),
) {
    val personalProtectedWords: Set<String> get() = dictCorrector.personalProtectedWords

    fun apply(
        text: String,
        initialContext: String = "",
        lmRefine: ((afterDict: String, protectedWords: Set<String>) -> String)? = null,
    ): String {
        if (text.isEmpty()) return text
        val prevWord = extractTrailingHanWord(initialContext)
        var out = dictCorrector.correct(text, prevWord)
        if (lmRefine != null) {
            out = lmRefine(out, dictCorrector.personalProtectedWords)
        }
        val afterEng = applyEnglishCasing(out)
        return rules.apply(afterEng)
    }

    private fun extractTrailingHanWord(context: String): String {
        if (context.isEmpty()) return ""
        val tail = SessionContext.tailOf(context, maxChars = 4)
        return when {
            tail.length >= 2 -> tail.takeLast(2)
            else -> tail
        }
    }

    private fun applyEnglishCasing(text: String): String {
        if (englishCaseMap.isEmpty() || text.length < 2) return text
        var out: StringBuilder? = null
        var copied = 0
        var i = 0
        val n = text.length
        while (i < n) {
            if (!isAsciiLetter(text[i])) {
                i++
                continue
            }
            var end = i + 1
            while (end < n && isAsciiLetter(text[end])) end++
            val len = end - i
            var validBoundary = len >= 2
            if (validBoundary && i > 0) {
                val prev = text[i - 1]
                if (isAsciiAlphaNum(prev) || isIdentifierJoiner(prev) ||
                    (prev == '.' && i >= 2 && isAsciiAlphaNum(text[i - 2]))
                ) {
                    validBoundary = false
                }
            }
            if (validBoundary && end < n) {
                val next = text[end]
                if (isAsciiAlphaNum(next) || isIdentifierJoiner(next) ||
                    (next == '.' && end + 1 < n && isAsciiAlphaNum(text[end + 1]))
                ) {
                    validBoundary = false
                }
            }
            if (validBoundary) {
                val token = text.substring(i, end)
                val replacement = englishCaseMap[token.lowercase(java.util.Locale.ROOT)]
                if (replacement != null && replacement != token) {
                    val sb = out ?: StringBuilder(n + 8).also { out = it }
                    sb.append(text, copied, i).append(replacement)
                    copied = end
                }
            }
            i = end
        }
        return out?.append(text, copied, n)?.toString() ?: text
    }

    companion object {
        private fun isAsciiLetter(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z'
        private fun isAsciiAlphaNum(c: Char): Boolean = isAsciiLetter(c) || c in '0'..'9'
        private fun isIdentifierJoiner(c: Char): Boolean =
            c == '_' || c == '-' || c == '/' || c == '\\' || c == '@' || c == ':'

        /** 从自学习英文词表构建高频专有大小写映射（`count >= 3` 且含大写字母，跳过英文停用词）。 */
        fun buildEnglishCaseMap(entries: List<EnglishLearned.Entry>): Map<String, String> {
            if (entries.isEmpty()) return emptyMap()
            val best = HashMap<String, Pair<String, Int>>()
            for (e in entries) {
                if (e.word.length !in 2..32) continue
                val lower = e.word.lowercase(java.util.Locale.ROOT)
                val prev = best[lower]
                if (prev == null || e.count > prev.second) {
                    best[lower] = e.word to e.count
                }
            }
            val out = HashMap<String, String>()
            for ((lower, pair) in best) {
                val (word, count) = pair
                if (count >= 3 && word.any { it in 'A'..'Z' } && lower !in VoiceHotwords.COMMON_ENGLISH_STOPWORDS) {
                    out[lower] = word
                }
            }
            return out
        }
    }
}

/**
 * 语音后编辑隐式学习器：跟踪语音上屏后用户的短时手动改字。
 *
 * 当用户在语音提交后把 2~4 字片段 `W` 改写为等长且同音/近音（每音节声学代价 <= 0.45）的新词 `R` 时，
 * 自动累积观察次数并在达到阈值后推荐/晋升为显式 `VoiceCorrectionRules`（`W -> R`）。
 */
data class VoiceEditObservation(
    val wrong: String,
    val right: String,
    val acousticCost: Float,
    val count: Int,
    val shouldPromote: Boolean,
) {
    fun formatRuleLine(): String = "$wrong -> $right"
}

class PostVoiceEditLearner(
    private val promoteThreshold: Int = DEFAULT_PROMOTE_THRESHOLD,
    private val maxTrackedPairs: Int = DEFAULT_MAX_TRACKED,
    private val pinyinLookup: (String) -> String? = { PinyinLexicon.pinyin(it) },
) {
    private val counts = LinkedHashMap<Pair<String, String>, Int>()
    private val promoted = LinkedHashSet<Pair<String, String>>()

    /**
     * 比较语音原始提交文本与用户编辑后的文本，提取单处 2~4 字等长同音/近音改写并累计。
     * 若不满足单处同音/近音编辑条件则返回 null。
     */
    fun recordPostVoiceEdit(
        originalVoiceText: String,
        editedText: String,
    ): VoiceEditObservation? {
        if (originalVoiceText == editedText || originalVoiceText.length < 2 || editedText.length < 2) {
            return null
        }
        var prefix = 0
        val minLen = minOf(originalVoiceText.length, editedText.length)
        while (prefix < minLen && originalVoiceText[prefix] == editedText[prefix]) prefix++

        var suffix = 0
        while (suffix < minLen - prefix &&
            originalVoiceText[originalVoiceText.length - 1 - suffix] == editedText[editedText.length - 1 - suffix]
        ) {
            suffix++
        }

        val wrong = originalVoiceText.substring(prefix, originalVoiceText.length - suffix)
        val right = editedText.substring(prefix, editedText.length - suffix)
        return observePair(wrong, right)
    }

    /** 直接观察一条 `wrong -> right` 替换（例如已由编辑器 diff 提取出的片段）。 */
    fun observePair(wrong: String, right: String): VoiceEditObservation? {
        val w = wrong.trim()
        val r = right.trim()
        if (w == r || w.length != r.length || w.length !in MIN_LEN..MAX_LEN) return null
        if (!w.all(::isHan) || !r.all(::isHan)) return null

        val cost = phoneticDistance(w, r) ?: return null
        if (cost > MAX_AVG_ACOUSTIC_COST) return null

        val key = w to r
        val nextCount = (counts[key] ?: 0) + 1
        counts.remove(key)
        counts[key] = nextCount
        while (counts.size > maxTrackedPairs) {
            val eldest = counts.entries.first().key
            counts.remove(eldest)
        }
        val shouldPromote = nextCount >= promoteThreshold
        if (shouldPromote) {
            promoted.add(key)
        }
        return VoiceEditObservation(
            wrong = w,
            right = r,
            acousticCost = cost,
            count = nextCount,
            shouldPromote = shouldPromote,
        )
    }

    /** 返回已达到晋升阈值的 `wrong -> right` 规则列表。 */
    fun promotedRules(): List<Pair<String, String>> = promoted.toList()

    /** 返回尚未晋升但已观察到的候选纠错及次数。 */
    fun pendingSuggestions(): List<Pair<Pair<String, String>, Int>> =
        counts.entries
            .filter { it.key !in promoted }
            .sortedByDescending { it.value }
            .map { it.key to it.value }

    /** 将已晋升规则序列化为可直接追加到 `voice_correction_rules.txt` 的文本。 */
    fun formatPromotedRulesText(): String =
        promoted.joinToString("\n") { (w, r) -> "$w -> $r" }

    private fun phoneticDistance(wrong: String, right: String): Float? {
        val wSyls = resolveSyllables(wrong) ?: return null
        val rSyls = resolveSyllables(right) ?: return null
        if (wSyls.size != wrong.length || rSyls.size != right.length) return null
        var sum = 0f
        var nonExact = 0
        for (i in wrong.indices) {
            val c = VoiceLmCorrector.acousticCost(wSyls[i], rSyls[i])
            if (c > MAX_SYLLABLE_ACOUSTIC_COST) return null
            if (c > 0f) nonExact++
            sum += c
        }
        // 2 字词最多允许 1 个近音音节；3~4 字词最多允许 2 个近音音节，避免无关词误学
        val maxNonExact = if (wrong.length <= 2) 1 else 2
        if (nonExact > maxNonExact) return null
        return sum / wrong.length.toFloat()
    }

    private fun resolveSyllables(word: String): List<String>? {
        val whole = pinyinLookup(word)
        if (!whole.isNullOrBlank()) {
            val parts = whole.trim().lowercase(java.util.Locale.ROOT)
                .replace('ü', 'v')
                .split(Regex("\\s+"))
                .filter { it.isNotEmpty() }
            if (parts.size == word.length) return parts
        }
        val out = ArrayList<String>(word.length)
        for (ch in word) {
            val py = pinyinLookup(ch.toString())?.trim()?.lowercase(java.util.Locale.ROOT)?.replace('ü', 'v')
                ?: return null
            val first = py.substringBefore(' ').trim()
            if (first.isEmpty()) return null
            out.add(first)
        }
        return out
    }

    companion object {
        const val DEFAULT_PROMOTE_THRESHOLD = 2
        const val DEFAULT_MAX_TRACKED = 128
        private const val MIN_LEN = 2
        private const val MAX_LEN = 4
        private const val MAX_SYLLABLE_ACOUSTIC_COST = 0.45f
        private const val MAX_AVG_ACOUSTIC_COST = 0.45f

        private fun isHan(c: Char): Boolean = c in '\u4E00'..'\u9FFF'
    }
}
