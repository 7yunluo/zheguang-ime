// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.FuzzyPinyinRules
import dev.yunluo.zheguang.core.FuzzyReadings
import dev.yunluo.zheguang.core.Syllables

/**
 * 九键数字编码的音节解读。
 *
 * 数字码与 rime 方案里那条 `xlit` 一致：abc→2 def→3 ghi→4 jkl→5 mno→6 pqrs→7 tuv→8 wxyz→9。
 */
object NineKeySyllables {

    /**
     * 一个可选读音：字母与它占用的数字位数。
     *
     * [near] 为真表示这是模糊音推出来的相近读音，用户按的数字不是这个读音本身的数字码。
     */
    data class Reading(val letters: String, val digits: Int, val near: Boolean = false)

    private const val LETTERS = "abcdefghijklmnopqrstuvwxyz"

    private const val DIGITS = "22233344455566677778889999"

    private val KEY_DIGITS: Map<Char, Char> = LETTERS.zip(DIGITS).toMap()

    /**
     * 词库里拼不出候选的音节：t9 方案 `erase` 掉的 `m` / `n`，
     * 和运行词库里没有任何拼法的 `lue` / `nue` / `ng` / `hm`（词库写的是 `lve` / `nve`）。
     */
    private val ERASED: Set<String> = setOf("m", "n", "lue", "nue", "ng", "hm")

    /** 有效音节（已去重、排除拼不出候选的音节）。 */
    private val ACTIVE_SYLLABLES: List<String> = Syllables.ALL
        .distinct()
        .filterNot { it in ERASED }

    /** 每个音节的数字码。 */
    private val CODES: Map<String, String> = Syllables.ALL.associateWith { code(it) }

    /** 有效音节数字码集合，供切分与可达性判断使用。 */
    private val ACTIVE_CODE_SET: Set<String> = ACTIVE_SYLLABLES
        .mapNotNull { CODES[it]?.takeIf { code -> code.isNotEmpty() } }
        .toHashSet()

    /** 音节对应的数字码；出现映射不到数字的字母时返回空串。 */
    fun code(syllable: String): String {
        val builder = StringBuilder(syllable.length)
        for (letter in syllable) {
            val digit = KEY_DIGITS[letter] ?: return ""
            builder.append(digit)
        }
        return builder.toString()
    }

    /** 已确认音节一共占掉几位数字。 */
    fun digitCount(fixed: List<Reading>): Int = fixed.sumOf { it.digits }

    /**
     * 气泡里剩余数字的显示。
     *
     * [spellings] 是候选的拼写提示，按引擎顺序。取能覆盖最多剩余数字的一条，
     * 只显示这些数字对应的拼音字母；末尾还没打完的音节取它的前几个字母。
     * 一条都没覆盖到的尾巴由 [spellDigits] 按音节表自己拆，拆不动才退回数字。
     */
    fun restSpelling(
        rest: String,
        spellings: List<String>,
        fixedCount: Int = 0,
        prevSyllable: String? = null,
        bigram: SyllableBigram? = null,
    ): String {
        val maxKeys = rest.count { it != PreeditText.SEPARATOR[0] }
        if (maxKeys <= 0) return rest
        val digits = rest.filter { it != PreeditText.SEPARATOR[0] }
        var best = ""
        var bestKeys = 0
        for (spelling in spellings) {
            val parts = spelling.split(PreeditText.SEPARATOR).filter { it.isNotEmpty() }.drop(fixedCount)
            if (parts.isEmpty()) continue
            val text = StringBuilder()
            var used = 0
            var valid = true
            for (part in parts) {
                val partDigits = code(part)
                if (partDigits.isEmpty()) {
                    valid = false
                    break
                }
                val remaining = maxKeys - used
                if (remaining <= 0) break
                if (partDigits.length <= remaining) {
                    if (!digits.startsWith(partDigits, used)) {
                        valid = false
                        break
                    }
                    if (text.isNotEmpty()) text.append(PreeditText.SEPARATOR)
                    text.append(part)
                    used += partDigits.length
                } else {
                    val prefix = part.take(remaining)
                    if (code(prefix) != digits.substring(used, used + remaining)) {
                        valid = false
                        break
                    }
                    if (text.isNotEmpty()) text.append(PreeditText.SEPARATOR)
                    text.append(prefix)
                    used = maxKeys
                    break
                }
            }
            if (!valid || used == 0) continue
            if (used > bestKeys) {
                best = text.toString()
                bestKeys = used
                if (used == maxKeys) break
            }
        }
        if (bestKeys >= maxKeys) return best
        // 一条拼写都没配上时照原样给数字，不凭空猜读法
        if (best.isEmpty()) return rest
        // 前缀之外没被覆盖的尾巴按音节表补上，补不出来就照原样给数字
        val leftover = digits.substring(bestKeys)
        val tailPrev = best.substringAfterLast(PreeditText.SEPARATOR).ifEmpty { prevSyllable }
        return best + PreeditText.SEPARATOR + spellDigits(leftover, tailPrev, bigram).ifEmpty { leftover }
    }

    /**
     * 一串数字拆成音节字母，给候选拼写没覆盖到的尾巴用。
     *
     * 默认保持按最长音节的确定性拆法；传入 [bigram] 或 [prevSyllable] 时用 Viterbi 动态规划
     * 按「最少音节数 > 音节转移 bigram 总分 > 一元词频」选出最自然读音（如 `64426` → `ni'hao`）。
     */
    fun spellDigits(
        digits: String,
        prevSyllable: String? = null,
        bigram: SyllableBigram? = null,
    ): String {
        if (digits.isEmpty()) return ""
        val activeBigram = bigram?.takeIf { it.available }
            ?: SyllableBigram.takeIf { prevSyllable != null && it.available }
        if (activeBigram != null) {
            return spellDigitsWithBigram(digits, prevSyllable?.trim()?.lowercase()?.ifEmpty { null }, activeBigram)
        }
        val tail = arrayOfNulls<String>(digits.length + 1)
        tail[digits.length] = ""
        for (index in digits.length - 1 downTo 0) {
            for ((letters, code) in SYLLABLES_BY_CODE_LENGTH) {
                if (!digits.startsWith(code, index)) continue
                val rest = tail[index + code.length] ?: continue
                tail[index] = if (rest.isEmpty()) letters else letters + PreeditText.SEPARATOR + rest
                break
            }
        }
        return tail[0].orEmpty()
    }

    /** 音节表按码长从长到短排好，拆数字时先试长音节；拼不出候选的音节不参与。 */
    private val SYLLABLES_BY_CODE_LENGTH: List<Pair<String, String>> = ACTIVE_SYLLABLES
        .mapNotNull { syllable -> CODES[syllable]?.takeIf { it.isNotEmpty() }?.let { syllable to it } }
        .sortedWith(compareByDescending<Pair<String, String>> { it.second.length }.thenBy { it.first })

    /** 按数字码索引的有效音节列表，供 Viterbi 音节解码快速查表。 */
    private val SYLLABLES_BY_CODE: Map<String, List<String>> = ACTIVE_SYLLABLES
        .mapNotNull { syllable -> CODES[syllable]?.takeIf { it.isNotEmpty() }?.let { it to syllable } }
        .groupBy({ it.first }, { it.second })

    private val MAX_CODE_LEN: Int = ACTIVE_CODE_SET.maxOfOrNull { it.length } ?: 6

    /** 从 [SyllableBigram] 汇总出的音节一元频次先验（仅在首次使用 bigram 排序时惰性计算一次）。 */
    private val SYLLABLE_UNIGRAM: Map<String, Double> by lazy {
        if (!SyllableBigram.available) return@lazy emptyMap()
        val totals = HashMap<String, Double>(ACTIVE_SYLLABLES.size * 2)
        for (syl in ACTIVE_SYLLABLES) {
            var sum = SyllableBigram.transition(null, syl) * 2.0
            for (prev in ACTIVE_SYLLABLES) {
                sum += SyllableBigram.transition(prev, syl)
            }
            totals[syl] = sum
        }
        totals
    }

    /**
     * 当前位置可以放的读音，按整体切分匹配度排序。
     *
     * 数字串 [rest] 在这个位置能切出来的音节全部列出：切完剩下的数字还要能继续解成音节，
     * 末尾还没打完的音节按前缀算。用户手打的分词符是硬边界，读法只在第一个分词符之前那一段里切。
     *
     * 排序优先级：整段切分所需音节数更少者在前，同音节数下能完整切完的优先于带未打完尾巴的，
     * 再按当前读音占用位数从长到短；传入 [topReading]/[prevSyllable]/[bigram] 时，同档内按
     * `Rime 首选读音 > SyllableBigram.transition(prev, cand) > 一元音节频次 > 字母序` 排序，
     * 不传时保持字母序兼容旧行为。
     *
     * [fuzzy] 是开启的模糊音规则：打出来的数字对上某个音的近音读法时，把那个音本来的读音也列出来，
     * 标记成 [Reading.near] 按同一整体匹配度接在打准的读音后面。点它就把近音读法钉进切分，等于按近音查词。
     */
    fun readings(
        rest: String,
        fuzzy: Set<String> = emptySet(),
        prevSyllable: String? = null,
        bigram: SyllableBigram? = null,
        topReading: String? = null,
    ): List<Reading> {
        val digits = rest.substringBefore(PreeditText.SEPARATOR)
        if (digits.isEmpty()) return emptyList()
        val dp = computeTailDP(digits)
        val useSemanticOrder = bigram != null || prevSyllable != null || !topReading.isNullOrBlank()
        val activeBigram = when {
            bigram != null -> bigram.takeIf { it.available }
            prevSyllable != null || !topReading.isNullOrBlank() -> SyllableBigram.takeIf { it.available }
            else -> null
        }
        val normalizedPrev = prevSyllable?.trim()?.lowercase()?.ifEmpty { null }
        val normalizedTop = topReading?.trim()?.lowercase()?.ifEmpty { null }
        val order = if (!useSemanticOrder) {
            dp.comparator()
        } else {
            dp.semanticComparator(
                topReading = normalizedTop,
                prevSyllable = normalizedPrev,
                bigram = activeBigram,
            )
        }
        val exact = ACTIVE_SYLLABLES
            .asSequence()
            .mapNotNull { letters ->
                val codeOf = CODES[letters] ?: return@mapNotNull null
                if (codeOf.isEmpty() || !digits.startsWith(codeOf) || !dp.reachable(codeOf.length)) {
                    return@mapNotNull null
                }
                Reading(letters, codeOf.length)
            }
            .sortedWith(order)
            .toList()
        if (fuzzy.isEmpty()) return exact
        val seen = exact.mapTo(HashSet()) { it.letters }
        val near = nearReadings(digits, fuzzy, dp)
            .sortedWith(order)
            .filter { seen.add(it.letters) }
        return exact + near
    }

    /** 供外部及测试查询某音节在语料中的一元频次先验分（bigram 不可用时为 0.0）。 */
    fun syllableUnigramScore(syllable: String): Double = SYLLABLE_UNIGRAM[syllable] ?: 0.0

    private fun spellDigitsWithBigram(
        digits: String,
        prevSyllable: String?,
        bigram: SyllableBigram,
    ): String {
        val n = digits.length
        // 状态：pos -> (lastSyllable -> (segments, score, path))
        data class State(val segments: Int, val score: Double, val path: List<String>)

        val layers = Array(n + 1) { HashMap<String, State>() }
        layers[0][prevSyllable.orEmpty()] = State(0, 0.0, emptyList())
        for (pos in 0 until n) {
            val current = layers[pos]
            if (current.isEmpty()) continue
            val maxLen = minOf(MAX_CODE_LEN, n - pos)
            for (len in 1..maxLen) {
                val sub = digits.substring(pos, pos + len)
                val candidates = SYLLABLES_BY_CODE[sub] ?: continue
                val nextLayer = layers[pos + len]
                for ((prevKey, state) in current) {
                    val prev = prevKey.ifEmpty { null }
                    val nextSeg = state.segments + 1
                    for (syl in candidates) {
                        val trans = bigram.transition(prev, syl)
                        val uni = (SYLLABLE_UNIGRAM[syl] ?: 0.0) * 0.002
                        val nextScore = state.score + trans + uni
                        val existing = nextLayer[syl]
                        val better = existing == null ||
                            nextSeg < existing.segments ||
                            (nextSeg == existing.segments && nextScore > existing.score)
                        if (better) {
                            nextLayer[syl] = State(nextSeg, nextScore, state.path + syl)
                        }
                    }
                }
            }
        }
        val finals = layers[n]
        if (finals.isEmpty()) return ""
        val best = finals.values.minWithOrNull(
            compareBy<State> { it.segments }
                .thenByDescending { it.score }
                .thenBy { it.path.joinToString(PreeditText.SEPARATOR) },
        ) ?: return ""
        return best.path.joinToString(PreeditText.SEPARATOR)
    }

    /** 近音读法：数字串对上了某个音的近音写法时，列出那个音本身。 */
    private fun nearReadings(rest: String, fuzzy: Set<String>, dp: TailDP): List<Reading> {
        if (fuzzy.isEmpty()) return emptyList()
        val table = nearTable(fuzzy)
        if (table.isEmpty()) return emptyList()
        return table.filter { rest.startsWith(it.typed) && dp.reachable(it.typed.length) }
            .map { Reading(it.letters, it.typed.length, near = true) }
    }

    /** 一个音节的近音写法：写出来是 [letters]，用户实际按的数字是 [typed]。 */
    private data class Near(val letters: String, val typed: String)

    /** 按开启的规则算好的近音表，随规则组合缓存。 */
    private val nearCache = HashMap<Set<String>, List<Near>>()

    private fun nearTable(fuzzy: Set<String>): List<Near> {
        val key = FuzzyPinyinRules.normalize(fuzzy)
        if (key.isEmpty()) return emptyList()
        synchronized(nearCache) {
            nearCache[key]?.let { return it }
            val built = ACTIVE_SYLLABLES.flatMap { letters ->
                FuzzyReadings.alternatives(letters, key).mapNotNull { typed ->
                    val digits = code(typed)
                    if (digits.isEmpty()) null else Near(letters, digits)
                }
            }
            nearCache[key] = built
            return built
        }
    }

    private const val UNREACHABLE = Int.MAX_VALUE

    /**
     * 每个后缀的最少切分音节数与是否带未打完的尾巴；从后往前推，避免重复递归。
     *
     * 不可达位置记为 [UNREACHABLE]，末尾半个音节也算能接（标记为 unfinished）。
     */
    private class TailDP(val segments: IntArray, val unfinished: BooleanArray) {
        fun reachable(index: Int): Boolean = segments[index] < UNREACHABLE

        fun comparator(): Comparator<Reading> = compareBy(
            { segments[it.digits] },
            { unfinished[it.digits] },
            { -it.digits },
            { it.letters },
        )

        fun semanticComparator(
            topReading: String?,
            prevSyllable: String?,
            bigram: SyllableBigram?,
        ): Comparator<Reading> = compareBy(
            { segments[it.digits] },
            { unfinished[it.digits] },
            { -it.digits },
            { if (topReading != null && it.letters == topReading) 0 else 1 },
            { -(bigram?.transition(prevSyllable, it.letters) ?: 0.0) },
            { -(if (bigram != null) SYLLABLE_UNIGRAM[it.letters] ?: 0.0 else 0.0) },
            { it.letters },
        )
    }

    private fun computeTailDP(rest: String): TailDP {
        val n = rest.length
        val segments = IntArray(n + 1) { UNREACHABLE }
        val unfinished = BooleanArray(n + 1)
        segments[n] = 0
        for (index in n - 1 downTo 0) {
            var bestSeg = UNREACHABLE
            var bestUnf = true
            for (digits in ACTIVE_CODE_SET) {
                val next = index + digits.length
                if (next <= n && rest.startsWith(digits, index) && segments[next] < UNREACHABLE) {
                    val seg = segments[next] + 1
                    val unf = unfinished[next]
                    if (seg < bestSeg || (seg == bestSeg && !unf && bestUnf)) {
                        bestSeg = seg
                        bestUnf = unf
                    }
                }
            }
            if (rest.substring(index) in DIGIT_PREFIXES && 1 < bestSeg) {
                bestSeg = 1
                bestUnf = true
            }
            segments[index] = bestSeg
            unfinished[index] = bestUnf
        }
        return TailDP(segments, unfinished)
    }

    /** 所有有效音节数字码的非空前缀，用来判断末尾是不是打了一半的音节。 */
    private val DIGIT_PREFIXES: Set<String> = ACTIVE_CODE_SET
        .flatMap { digits -> (1 until digits.length).map { digits.substring(0, it) } }
        .toHashSet()
}
