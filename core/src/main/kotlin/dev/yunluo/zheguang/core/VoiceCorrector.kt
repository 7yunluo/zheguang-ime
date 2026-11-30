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
 * 基于用户词库（手动词、导入个人词库、高频学习词）的同音/模糊音纠错器。
 *
 * 专门解决人名、专有名词在语音识别中被听成常见同音词的问题，只针对 2~6 字中文词替换，
 * 并通过「保护词表」防止把正常高频词误改成模糊音近词。
 */
class VoiceDictCorrector private constructor(
    private val exactIndex: Map<String, Target>,
    private val fuzzyIndex: Map<String, Target>,
    private val wordPriority: Map<String, Int>,
    private val protectedWords: Set<String>,
    private val fuzzyIds: Set<String>,
    private val maxWordLength: Int,
) {

    data class Target(
        val word: String,
        val pinyin: String,
        /** 3 = 手动添加词，2 = 导入个人词库 / 快捷短语，1 = 学习词。 */
        val priority: Int,
        val count: Int = 1,
    )

    val isEmpty: Boolean get() = exactIndex.isEmpty()

    fun correct(text: String): String {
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
                val correctedRun = correctHanRun(text.substring(i, runEnd))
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

    private fun correctHanRun(run: String): String? {
        val n = run.length
        val syllables = runSyllables(run)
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
            val prevToken = dpText[i].orEmpty()

            // 1. 保留当前单字
            val chStr = run.substring(i, i + 1)
            val charAssoc = if (i > 0 && hasAssoc(prevToken, chStr)) ASSOC_BONUS else 0f
            relax(i, i + 1, chStr, charAssoc, changed = false)

            // 2. 保留常见标准词或用户保护词（保证整句分词流畅度）
            val maxKeepLen = minOf(maxScan, n - i)
            for (len in 2..maxKeepLen) {
                val slice = run.substring(i, i + len)
                val inStd = isStandardWord(slice)
                val inProt = slice in protectedWords
                if (!inStd && !inProt) continue
                val base = WORD_STEP * (len - 1)
                val protBonus = if (inProt) PROTECTED_BONUS else 0f
                val assoc = if (i > 0 && hasAssoc(prevToken, slice)) ASSOC_BONUS else 0f
                relax(i, i + len, slice, base + protBonus + assoc, changed = false)
            }

            // 3. 候选词库同音/模糊音替换（只允许提升或等价且对齐分词边界的替换）
            val maxTargetLen = minOf(maxWordLength, n - i)
            for (len in maxTargetLen downTo 2) {
                val subSyl = syllables.subList(i, i + len)
                if (subSyl.any { it == null }) continue
                val slice = run.substring(i, i + len)
                val exactKey = subSyl.joinToString(" ") { it!! }

                val exactHit = exactIndex[exactKey]
                if (exactHit != null) {
                    val bonus = replacementScore(slice, exactHit, fuzzy = false)
                    if (bonus != null) {
                        val assoc = if (i > 0 && hasAssoc(prevToken, exactHit.word)) ASSOC_BONUS else 0f
                        relax(i, i + len, exactHit.word, bonus + assoc, changed = true)
                    }
                }

                if (fuzzyIds.isNotEmpty()) {
                    val fuzzyKey = subSyl.joinToString(" ") { normalizeFuzzySyllable(it!!, fuzzyIds) }
                    val fuzzyHit = fuzzyIndex[fuzzyKey]
                    if (fuzzyHit != null) {
                        val bonus = replacementScore(slice, fuzzyHit, fuzzy = true)
                        if (bonus != null) {
                            val assoc = if (i > 0 && hasAssoc(prevToken, fuzzyHit.word)) ASSOC_BONUS else 0f
                            relax(i, i + len, fuzzyHit.word, bonus + assoc, changed = true)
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

    private fun hasAssoc(prev: String, next: String): Boolean =
        AssociationTable.hasAssociation(prev, next)

    /**
     * 计算将 [slice] 替换为 [target] 的得分；返回 null 表示禁止替换。
     *
     * 核心原则：整句通顺度优先。若原文切分本就是完整标准词或受保护词，
     * 仅允许「用户手动添加的专有词 + 精确同音」在词边界完整对齐时覆盖；
     * 模糊音与学习词只修补零散不成词的误听片段（如 `章|伟`、`陈|工`）。
     */
    private fun replacementScore(slice: String, target: Target, fuzzy: Boolean): Float? {
        if (slice == target.word) return null
        val slicePriority = wordPriority[slice]
        if (slicePriority != null && slicePriority >= target.priority) return null
        if (slice in protectedWords) return null

        val base = WORD_STEP * (slice.length - 1)
        val intactStandard = isStandardWord(slice)
        if (intactStandard) {
            if (fuzzy || target.priority != PRIORITY_MANUAL) return null
            // 手动词精确同音替换非保护标准词：仅当没有上下文词组搭配且不切裂相邻词时允许
            return base + MANUAL_VS_STANDARD_BONUS
        }

        // 替换非标准片段一律带声学偏离惩罚（必须小于等词数的标准词切分，只能合并碎片，绝不拆散已有整词）
        if (fuzzy) {
            if (target.priority < PRIORITY_IMPORTED) return null
            val penalty = if (target.priority >= PRIORITY_MANUAL) 2.0f else 2.5f
            return base - penalty
        }

        val penalty = when {
            target.priority >= PRIORITY_MANUAL -> 1.0f
            target.priority >= PRIORITY_IMPORTED -> 1.5f
            else -> 2.0f
        }
        return base - penalty
    }

    companion object {
        const val PRIORITY_LEARNED = 1
        const val PRIORITY_IMPORTED = 2
        const val PRIORITY_MANUAL = 3
        const val PRIORITY_CONTACT = 4

        private const val MIN_WORD_LEN = 2
        private const val MAX_WORD_LEN = 6
        private const val MAX_STANDARD_WORD_LEN = 6

        /** 每多并成一个连续汉字给出的整词内聚分，跨词边界切裂必然损失该分值。 */
        private const val WORD_STEP = 4.0f
        private const val PROTECTED_BONUS = 2.0f
        private const val ASSOC_BONUS = 1.5f
        private const val MANUAL_VS_STANDARD_BONUS = 0.5f

        val EMPTY = VoiceDictCorrector(
            exactIndex = emptyMap(),
            fuzzyIndex = emptyMap(),
            wordPriority = emptyMap(),
            protectedWords = emptySet(),
            fuzzyIds = emptySet(),
            maxWordLength = MAX_WORD_LEN,
        )

        private fun isHan(c: Char): Boolean = c in '\u4E00'..'\u9FFF'

        private fun runSyllables(run: String): List<String?> {
            val whole = PinyinLexicon.pinyin(run)
            if (whole != null) {
                val parts = whole.split(' ')
                if (parts.size == run.length) return parts
            }
            return List(run.length) { idx ->
                PinyinLexicon.pinyin(run[idx].toString())
            }
        }

        private fun betterTarget(existing: Target?, candidate: Target): Target {
            if (existing == null) return candidate
            if (candidate.priority != existing.priority) {
                return if (candidate.priority > existing.priority) candidate else existing
            }
            return if (candidate.count > existing.count) candidate else existing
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
        ): VoiceDictCorrector {
            if (targets.isEmpty()) return EMPTY
            val normalizedFuzzy = FuzzyPinyinRules.normalize(fuzzyIds)
            val exactIndex = HashMap<String, Target>(targets.size)
            val fuzzyIndex = HashMap<String, Target>(targets.size)
            val wordPriority = HashMap<String, Int>(targets.size)
            var maxLen = MIN_WORD_LEN

            for (raw in targets) {
                val word = raw.word.trim()
                if (word.length !in MIN_WORD_LEN..MAX_WORD_LEN || !word.all(::isHan)) continue
                val rawPinyin = raw.pinyin.ifBlank { PinyinLexicon.pinyin(word).orEmpty() }
                val syllables = rawPinyin.trim().lowercase()
                    .replace('ü', 'v')
                    .split(Regex("\\s+"))
                    .filter { it.isNotEmpty() }
                if (syllables.size != word.length) continue

                maxLen = maxOf(maxLen, word.length)
                val prevPrio = wordPriority[word]
                if (prevPrio == null || raw.priority > prevPrio) {
                    wordPriority[word] = raw.priority
                }
                val cleanTarget = raw.copy(word = word, pinyin = syllables.joinToString(" "))
                exactIndex[cleanTarget.pinyin] = betterTarget(exactIndex[cleanTarget.pinyin], cleanTarget)

                if (normalizedFuzzy.isNotEmpty()) {
                    val fKey = syllables.joinToString(" ") { normalizeFuzzySyllable(it, normalizedFuzzy) }
                    fuzzyIndex[fKey] = betterTarget(fuzzyIndex[fKey], cleanTarget)
                }
            }

            if (exactIndex.isEmpty()) return EMPTY
            return VoiceDictCorrector(
                exactIndex = exactIndex,
                fuzzyIndex = fuzzyIndex,
                wordPriority = wordPriority,
                protectedWords = protectedWords,
                fuzzyIds = normalizedFuzzy,
                maxWordLength = maxLen,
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

/** 语音后处理纠错总入口：先跑用户词库同音纠错，再跑显式纠错规则兜底。 */
class VoiceCorrector(
    private val dictCorrector: VoiceDictCorrector = VoiceDictCorrector.EMPTY,
    private val rules: VoiceCorrectionRules = VoiceCorrectionRules.EMPTY,
) {
    fun apply(text: String): String {
        if (text.isEmpty()) return text
        val afterDict = dictCorrector.correct(text)
        return rules.apply(afterDict)
    }
}
