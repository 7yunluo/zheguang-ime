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
    fun restSpelling(rest: String, spellings: List<String>, fixedCount: Int = 0): String {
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
        return best + PreeditText.SEPARATOR + spellDigits(leftover).ifEmpty { leftover }
    }

    /**
     * 一串数字拆成音节字母，给候选拼写没覆盖到的尾巴用。
     *
     * 每个位置优先取最长的音节；整串切不成音节时返回空串，调用方退回数字。
     */
    fun spellDigits(digits: String): String {
        if (digits.isEmpty()) return ""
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

    /**
     * 当前位置可以放的读音，按整体切分匹配度排序。
     *
     * 数字串 [rest] 在这个位置能切出来的音节全部列出：切完剩下的数字还要能继续解成音节，
     * 末尾还没打完的音节按前缀算。用户手打的分词符是硬边界，读法只在第一个分词符之前那一段里切。
     *
     * 排序优先级：整段切分所需音节数更少者在前，同音节数下能完整切完的优先于带未打完尾巴的，
     * 再按当前读音占用位数从长到短、最后按字母序（如 `9826` 时 `xuan/yuan/zuan` 排在 `wu/xu/yu/zu` 前）。
     *
     * [fuzzy] 是开启的模糊音规则：打出来的数字对上某个音的近音读法时，把那个音本来的读音也列出来，
     * 标记成 [Reading.near] 按同一整体匹配度接在打准的读音后面。点它就把近音读法钉进切分，等于按近音查词。
     */
    fun readings(rest: String, fuzzy: Set<String> = emptySet()): List<Reading> {
        val digits = rest.substringBefore(PreeditText.SEPARATOR)
        if (digits.isEmpty()) return emptyList()
        val dp = computeTailDP(digits)
        val order = dp.comparator()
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
