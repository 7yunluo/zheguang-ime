// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.KeyAction
import dev.yunluo.zheguang.core.KeyRect
import dev.yunluo.zheguang.core.Syllables
import kotlin.math.abs
import kotlin.math.hypot

/** 纠错产生的编码变体；[penalty] 越小越可信。 */
data class InputVariant(val input: String, val penalty: Double)

/** 纠错种类，设置里按种类分开开关。 */
enum class TypoKind { NEIGHBOR, TRANSPOSITION, EXTRA, OMISSION }

/** 智能纠错：相邻键、顺序、多键、漏键的编码变体，以及多路候选的合并。 */
object Correction {

    /** 最长的音节有几位。 */
    private val longestSyllable: Int = Syllables.FULL_PINYIN_ALL.maxOf { it.length }

    private val syllableSet: Set<String> = Syllables.FULL_PINYIN_ALL.toSet()

    /** 音节表的全部前缀，用来认「还没打完的那半个音节」。 */
    private val syllablePrefixes: Set<String> = buildSet {
        for (syllable in Syllables.FULL_PINYIN_ALL) {
            for (length in 1 until syllable.length) add(syllable.substring(0, length))
        }
    }

    /** 音节交界处会合法重复的字母。 */
    private val BOUNDARY_DOUBLES: Set<Char> = setOf('n', 'g', 'r')

    /** 顺序纠错的罚分。 */
    private const val TRANSPOSITION_PENALTY = 1.5

    /** 变体每比最少音节的那条多一个音节加的罚分。 */
    private const val EXTRA_SYLLABLE_PENALTY = 0.4

    private val LETTERS: Set<Char> = ('a'..'z').toSet()

    /** 词库里不存在的叹词/鼻音音节，纠错严格切分时不认它们。 */
    private val NON_STRICT_SYLLABLES: Set<String> = setOf("m", "n", "ng", "hm")

    /** 纠错严格切分认的音节集合（排除 m / n / ng / hm，单字母只留 a / e / o）。 */
    private val strictSyllableSet: Set<String> = syllableSet - NON_STRICT_SYLLABLES

    private val strictSegmenter: PinyinSegmenter = PinyinSegmenter(strictSyllableSet)

    /** 漏键纠错的罚分。 */
    private const val OMISSION_PENALTY = 2.4

    /** 洞键里隔开「缺字母」左右两段的字符，音节里不会出现。 */
    private const val HOLE = '\u0001'

    /** 音节挖掉一个位置后的「左 \u0001 右」→ 那个位置能补的字母。 */
    private val holeFills: Map<String, String> = buildHoleFills()

    private val rows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
    private val rowOffsets = listOf(0.0, 0.25, 0.75)

    /** 字母到相邻键的映射。 */
    private val neighbors: Map<Char, List<Char>> = buildNeighbors()

    /** 26 键标准排布的相邻键表，拿不到实测键位时用它兜底。 */
    val defaultNeighbors: Map<Char, List<Char>> get() = neighbors

    /** 整个输入能否切成合法音节。 */
    fun splits(input: String): Boolean = splitSyllables(input) != null

    /**
     * 整串输入能否切成词库里真实存在的全拼音节（排除 m / n / ng / hm）。
     *
     * n、m、ng、hm 虽然在音节表里，但词库里没有，光看切得开会把 wonm / nge / hma 当成合法读法，纠错据此判断更准。
     */
    fun strictSplits(input: String): Boolean {
        if (input.isEmpty()) return false
        return strictSegmenter.split(input).rest.isEmpty()
    }

    /** 按音节边界切分输入，切不开时返回 null。 */
    fun splitSyllables(input: String): List<String>? {
        if (input.isEmpty()) return null
        val split = PinyinSegmenter.FULL_PINYIN.split(input)
        return if (split.rest.isEmpty()) split.syllables else null
    }

    /**
     * 输入只够一个音节：整串切得出一个音节，或是短到一个音节装得下的拼法。
     *
     * 单音节的邻键变体几乎必然读成另一个合法音节（`zi` 的邻居全都有字），
     * 收益低而噪声最大，纠错据此不做邻键替换；顺序、多键、漏键照旧。
     */
    fun singleSyllable(input: String): Boolean {
        if (input.isEmpty() || input.any { it !in 'a'..'z' }) return false
        val split = PinyinSegmenter.FULL_PINYIN.split(input)
        if (split.rest.isEmpty()) return split.syllables.size <= 1
        // 切不开时：只读出一个音节、剩下最多一个字母（zhongg），或者是某个音节的前半截（zh）
        if (split.syllables.isEmpty()) return split.rest in syllablePrefixes
        return split.syllables.size == 1 && split.rest.length <= 1
    }

    /**
     * 相邻键变体：把某个字母换成它附近按键上的字母，靠后的位置优先。
     *
     * [neighbors] 传实测键位算出来的表（[neighborsOf]），不传就用 26 键标准排布。
     */
    fun adjacentVariants(
        input: String,
        limit: Int = 6,
        neighbors: Map<Char, List<Char>> = Correction.neighbors,
        isValid: (String) -> Boolean = { strictSplits(it) },
    ): List<InputVariant> {
        if (input.length < 2 || input.any { it !in 'a'..'z' }) return emptyList()
        val result = ArrayList<InputVariant>(limit)
        val seen = HashSet<String>()
        for (index in input.indices.reversed()) {
            val original = input[index]
            var rank = 0
            for (alternate in neighbors[original].orEmpty()) {
                val text = input.substring(0, index) + alternate + input.substring(index + 1)
                if (!seen.add(text)) continue
                if (!isValid(text)) continue
                result.add(InputVariant(text, 1.8 + 0.2 * rank))
                if (result.size >= limit) return result
                rank++
            }
        }
        return result
    }

    /**
     * 按实测键位算相邻键表。
     *
     * 距离按键宽键高归一化，取 0.01–1.3 内最近的 6 个；26 个字母键凑不齐时返回空表。
     */
    fun neighborsOf(keys: List<KeyRect>): Map<Char, List<Char>> {
        val letters = keys.mapNotNull { rect ->
            if (rect.spec.action != KeyAction.TEXT || rect.spec.text.length != 1) return@mapNotNull null
            val char = rect.spec.text[0].lowercaseChar()
            if (char !in 'a'..'z' || rect.width <= 0f || rect.height <= 0f) return@mapNotNull null
            char to rect
        // 分体时双 G、双 V 两个半区各有一个，取先出现的那个
        }.distinctBy { it.first }
        if (letters.map { it.first }.toSet() != LETTERS) return emptyMap()
        return letters.associate { (char, origin) ->
            val centerX = (origin.left + origin.right) / 2f
            val centerY = (origin.top + origin.bottom) / 2f
            val near = letters.asSequence()
                .filter { it.first != char }
                .map { (other, rect) ->
                    val dx = ((rect.left + rect.right) / 2f - centerX) /
                        ((origin.width + rect.width) / 2f)
                    val dy = ((rect.top + rect.bottom) / 2f - centerY) /
                        ((origin.height + rect.height) / 2f)
                    other to hypot(dx, dy)
                }
                .filter { (_, value) -> value in 0.01f..1.3f }
                .sortedWith(compareBy({ (_, value) -> value }, { (other, _) -> other }))
                .take(6)
                .map { (other, _) -> other }
                .toList()
            char to near
        }
    }

    /**
     * 顺序纠错：相邻两个字母打反，如 shenem → shenme。
     *
     * 靠后的位置优先，最后那一下打错才最可能是这个原因。
     */
    fun transpositionVariants(
        input: String,
        limit: Int = 4,
        isValid: (String) -> Boolean = { strictSplits(it) },
    ): List<InputVariant> {
        if (input.length < 3 || input.any { it !in 'a'..'z' }) return emptyList()
        val result = ArrayList<InputVariant>(limit)
        val seen = HashSet<String>()
        for (index in input.length - 2 downTo 0) {
            if (input[index] == input[index + 1]) continue
            val text = input.substring(0, index) +
                input[index + 1] + input[index] +
                input.substring(index + 2)
            if (!seen.add(text) || !isValid(text)) continue
            result.add(InputVariant(text, TRANSPOSITION_PENALTY))
            if (result.size >= limit) return result
        }
        return result
    }

    /**
     * 多键纠错：音节里多按了一下，如 woomen → women、zhonng → zhong、haio → hao。
     *
     * 只删「像多按的那一个」：它和左右相邻字母相同或相邻；
     * 末尾字母只删同键连按（避免把正在打的新声母如 shangh、fangf 当成多按）。
     */
    fun extraVariants(
        input: String,
        limit: Int = 4,
        neighbors: Map<Char, List<Char>> = Correction.neighbors,
        isValid: (String) -> Boolean = { strictSplits(it) },
    ): List<InputVariant> {
        if (input.length < 3 || input.any { it !in 'a'..'z' }) return emptyList()
        val result = ArrayList<InputVariant>(limit)
        val seen = HashSet<String>()
        for (index in input.length - 1 downTo 1) {
            val extra = input[index]
            val before = input[index - 1]
            val after = input.getOrNull(index + 1)
            val doubled = extra == before || (after != null && extra == after)
            // 末尾只允许删同键连按（如 haoo），绝不把刚敲下的新音节声母当成邻键误触删掉
            if (index == input.length - 1 && extra != before) continue
            val nearBefore = extra in neighbors[before].orEmpty()
            val nearAfter = after != null && extra in neighbors[after].orEmpty()
            if (!doubled && !nearBefore && !nearAfter) continue
            // 同一个键连着按三下时，删哪一个都一样，只留最靠后的一次
            if (extra == before && after == extra) continue
            val text = input.removeRange(index, index + 1)
            if (!seen.add(text) || !isValid(text)) continue
            result.add(InputVariant(text, if (doubled) 1.7 else 2.0))
            if (result.size >= limit) return result
        }
        return result
    }

    /**
     * 漏键纠错：少打一个字母，如 womn → women、chengong → chenggong、xueshen → xuesheng。
     *
     * 两档候选：先把「某段补一个字母正好是完整音节」的收进来，再补上「任意位置插一个字母能读通」的。
     * 叠键漏打（音节交界处少打一个字母）与词尾漏 g 都是第一档的特例，不用单独写规则。
     * [weightOf] 给出读音在词库里的词频，用来决定最后留哪 [limit] 条。
     */
    /**
     * 漏键纠错：少打一个字母，如 womn → women、chengong → chenggong、xueshen → xuesheng。
     *
     * 走「音节挖一个洞」的反查表：把输入按位置和左右两段拼成洞键，直接得到该处能补的字母，
     * 前后两段各自由前后缀可达表判定能不能切干净。叠键漏打、词尾漏 g、跨音节补字母都是同一条规则。
     * [weightOf] 给出读音在词库里的词频，用来决定最后留哪 [limit] 条。
     */
    fun omissionVariants(
        input: String,
        limit: Int = 6,
        weightOf: (String) -> Int = { 0 },
    ): List<InputVariant> {
        if (input.length < 2 || input.any { it !in 'a'..'z' }) return emptyList()
        val index = SplitIndex(input)
        val result = ArrayList<InputVariant>()
        // 洞两边越满，说明补出来的音节越完整（`hu_a_n` 比单补一个 `a` 靠谱），先收这些
        val fillness = ArrayList<Int>()
        val seen = HashSet<String>(limit * 8)
        for (position in input.length downTo 0) {
            val chunkStart = (position - longestSyllable + 1).coerceAtLeast(0)
            for (start in chunkStart..position) {
                if (!index.prefixOk[start]) continue
                val chunkEnd = minOf(input.length, position + longestSyllable - 1)
                for (end in chunkEnd downTo position) {
                    if (end < input.length && !index.suffixOk[end]) continue
                    val hole = input.substring(start, position) + HOLE + input.substring(position, end)
                    val letters = holeFills[hole] ?: continue
                    for (letter in letters) {
                        val text = input.substring(0, position) + letter + input.substring(position)
                        if (!seen.add(text)) continue
                        result.add(InputVariant(text, OMISSION_PENALTY))
                        fillness.add(position - start + end - position)
                    }
                }
            }
        }
        if (result.size <= limit) return result
        val weights = result.map { weightOf(it.input) }
        return result.indices
            .sortedWith(
                compareByDescending<Int> { weights[it] }.thenByDescending { fillness[it] },
            )
            .take(limit)
            .map { result[it] }
    }

    /**
     * 一次切分搜索的前后缀可达表，漏键候选就地校验，不必整串重新切一遍。
     *
     * 一次纠错要试几百个「插一个字母」，每个都整串重切是几十毫秒的量级；
     * 这里有 [prefix] / [suffix] 两张布尔表，判断一个插入只需要看它两边的音节能不能各切各的。
     */
    private class SplitIndex(private val input: String) {
        private val n: Int = input.length
        val prefixOk = BooleanArray(n + 1)
        val suffixOk = BooleanArray(n + 1)

        init {
            prefixOk[0] = true
            for (start in 0 until n) {
                if (!prefixOk[start]) continue
                for (length in 1..minOf(longestSyllable, n - start)) {
                    if (strict(start, start + length)) prefixOk[start + length] = true
                }
            }
            suffixOk[n] = true
            for (start in n - 1 downTo 0) {
                for (length in 1..minOf(longestSyllable, n - start)) {
                    if (strict(start, start + length) && suffixOk[start + length]) {
                        suffixOk[start] = true
                        break
                    }
                }
            }
        }

        /** input[start, end) 是一个严格意义上的音节。 */
        private fun strict(start: Int, end: Int): Boolean =
            input.substring(start, end) in strictSyllableSet
    }

    /**
     * 按开启的种类汇总纠错变体，按可信度排好取前 [limit] 条。
     *
     * 每种最多出 [perKind] 条；[syllableCount] 给出变体的音节数，音节多的变体排后。
     * [weightOf] 给出变体读音在词库里的词频：有词频的排前面、词频高的更靠前，其余按罚分排。
     * 少了这一步，「凑巧拼得通」的邻键变体会把真打对的那个读音挤出探测名额。
     */
    fun typoVariants(
        input: String,
        kinds: Set<TypoKind>,
        limit: Int = 6,
        perKind: Int = 4,
        neighbors: Map<Char, List<Char>> = Correction.neighbors,
        isValid: (String) -> Boolean = { strictSplits(it) },
        syllableCount: (String) -> Int = { splitSyllables(it)?.size ?: it.length },
        weightOf: (String) -> Int = { 0 },
    ): List<InputVariant> {
        if (kinds.isEmpty()) return emptyList()
        val collected = ArrayList<InputVariant>()
        if (TypoKind.NEIGHBOR in kinds) {
            collected += adjacentVariants(input, perKind, neighbors, isValid)
        }
        if (TypoKind.TRANSPOSITION in kinds) {
            collected += transpositionVariants(input, perKind, isValid)
        }
        if (TypoKind.EXTRA in kinds) {
            collected += extraVariants(input, perKind, neighbors, isValid)
        }
        if (TypoKind.OMISSION in kinds) {
            collected += omissionVariants(input, perKind, weightOf)
        }
        val unique = collected.distinctBy { it.input }
        if (unique.isEmpty()) return unique
        val counts = unique.map { syllableCount(it.input) }
        val fewest = counts.min()
        val adjusted = unique.mapIndexed { index, variant ->
            variant.copy(penalty = variant.penalty + EXTRA_SYLLABLE_PENALTY * (counts[index] - fewest))
        }
        val weights = adjusted.map { weightOf(it.input) }
        return adjusted.indices
            .sortedWith(
                compareBy<Int> { if (weights[it] > 0) 0 else 1 }
                    .thenByDescending { weights[it] }
                    .thenBy { adjusted[it].penalty },
            )
            .take(limit)
            .map { adjusted[it] }
    }

    /** 把变体里吃掉的键数换算回原输入的键数，切在改动中间时整段改动都算吃掉。 */
    fun mapConsumed(original: String, variant: String, consumed: Int): Int {
        if (consumed <= 0) return 0
        if (consumed >= variant.length) return original.length
        val shorter = minOf(original.length, variant.length)
        var prefix = 0
        while (prefix < shorter && original[prefix] == variant[prefix]) prefix++
        var suffix = 0
        while (suffix < shorter - prefix &&
            original[original.length - 1 - suffix] == variant[variant.length - 1 - suffix]
        ) {
            suffix++
        }
        return when {
            // 变体是删掉了多按的键时，切在删除点上要连多按的那一下一起吃掉
            consumed >= variant.length - suffix -> consumed + original.length - variant.length
            consumed <= prefix -> consumed
            else -> original.length - suffix
        }.coerceIn(0, original.length)
    }

    /**
     * 有像多按了一下的重复字母。
     *
     * 排除：2 字母短串（如 hh/xx）、音节交界处的 n/g/r、以及句尾单独成字元音的语气词（如 dianhuaa/haoo）。
     */
    fun hasSuspiciousRepeat(input: String): Boolean {
        if (input.length < 3) return false
        for (index in 1 until input.length) {
            val ch = input[index]
            if (ch != input[index - 1] || ch in BOUNDARY_DOUBLES) continue
            if (index == input.length - 1 && (ch == 'a' || ch == 'o' || ch == 'e')) continue
            return true
        }
        return false
    }

    /** 把相邻键映射编成给 librime 属性 `zg_neighbors` 使用的串（`|` 分隔，避开微软双拼的 `;`）。 */
    fun encodeNeighbors(neighbors: Map<Char, List<Char>>, unreadableOnly: Boolean = false): String {
        if (neighbors.isEmpty()) return ""
        return buildString {
            if (unreadableOnly) append("~|")
            var first = true
            for ((key, near) in neighbors.toSortedMap()) {
                if (near.isEmpty()) continue
                if (!first) append('|')
                first = false
                append(key).append(':')
                for (c in near.take(6)) append(c)
            }
        }
    }

    /**
     * 合并原始候选与变体候选。
     *
     * 原始候选按 [basePenalty] 打折后按位次衰减；变体候选按自身 [InputVariant.penalty] 打折，
     * 因此原输入不成立时纠错结果会排到前面，读得通时原输入的第一条永远是第一位。
     */
    fun merge(
        base: List<String>,
        basePenalty: Double,
        variants: List<Pair<InputVariant, List<String>>>,
        // 合并后保留多少条；跟 rime 方案的 page_size 对齐，太小会把候选砍成个位数
        limit: Int = 300,
    ): List<String> {
        val scores = LinkedHashMap<String, Double>()
        fun add(word: String, score: Double) {
            if (word.isEmpty()) return
            val old = scores[word]
            if (old == null || score > old) scores[word] = score
        }
        base.forEachIndexed { index, word -> add(word, 1.0 / (1.0 + basePenalty) / (1.0 + index)) }
        for ((variant, list) in variants) {
            list.forEachIndexed { index, word ->
                add(word, 1.0 / (1.0 + variant.penalty) / (1.0 + index))
            }
        }
        return scores.entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { it.key }
    }

    private data class Position(val char: Char, val row: Int, val x: Double)

    /**
     * 把音节表里每个三字母以上的音节删掉任一字母，建成「漏键 → 完整音节」的反查表。
     *
     * 删在音节末尾的排在前面：少打一下多半是这一下没按到。
     */
    /**
     * 把音节表里每个音节逐位挖掉一个字母，记下「左边 \u0001 右边 → 能补的字母」。
     *
     * 单字母音节只认 a / e / o，与 [strictSplits] 的口径一致。
     */
    private fun buildHoleFills(): Map<String, String> {
        val result = HashMap<String, StringBuilder>(2048)
        for (syllable in strictSyllableSet) {
            for (index in syllable.indices) {
                val key = syllable.substring(0, index) + HOLE + syllable.substring(index + 1)
                val letters = result.getOrPut(key) { StringBuilder(2) }
                if (letters.indexOf(syllable[index].toString()) < 0) letters.append(syllable[index])
            }
        }
        return result.mapValues { (_, letters) -> letters.toString() }
    }

    private fun buildNeighbors(): Map<Char, List<Char>> {
        val positions = ArrayList<Position>()
        for (row in rows.indices) {
            rows[row].forEachIndexed { index, char ->
                positions.add(Position(char, row, index + rowOffsets[row]))
            }
        }
        return positions.associate { origin ->
            val near = positions
                .filter { it.char != origin.char }
                .map { it to distance(origin, it) }
                .filter { (_, value) -> value <= 1.2 }
                .sortedBy { (_, value) -> value }
                .map { (position, _) -> position.char }
            origin.char to near
        }
    }

    private fun distance(a: Position, b: Position): Double {
        val rowGap = abs(a.row - b.row).toDouble()
        return hypot(rowGap, abs(a.x - b.x))
    }
}
