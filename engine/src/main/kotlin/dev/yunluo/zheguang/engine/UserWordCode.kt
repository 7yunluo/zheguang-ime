// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.FuzzyPinyinRules
import dev.yunluo.zheguang.core.FuzzyReadings
import dev.yunluo.zheguang.core.Syllables


/**
 * 用户词拼音到各输入方案编码的换算。
 *
 * rime 自定义短语表与服务层候选置顶共用这一份，两边按同一个编码命中同一批词。
 */
object UserWordCode {

    /** 全拼：音节直接拼起来。 */
    fun full(pinyin: String): String = full(syllables(pinyin))

    /** 全拼：音节直接拼起来。 */
    fun full(syllables: List<String>): String = syllables.joinToString("")

    /** 全拼置顶码：整串音节码，以及（允许时）末音节单声母码。 */
    fun fullCodes(pinyin: String, allowTrailingInitial: Boolean = true): List<String> =
        fullCodes(syllables(pinyin), allowTrailingInitial)

    /** 全拼置顶码：整串音节码，以及（允许时）末音节单声母码。 */
    fun fullCodes(syllables: List<String>, allowTrailingInitial: Boolean = true): List<String> {
        val joined = full(syllables)
        if (joined.isEmpty()) return emptyList()
        if (!allowTrailingInitial || syllables.size < 2 || !validSyllables(syllables)) return listOf(joined)
        val initial = Syllables.initialOf(syllables.last())
        if (initial.isEmpty()) return listOf(joined)
        val prefix = syllables.dropLast(1).joinToString("")
        val result = ArrayList<String>(3)
        result.add(joined)
        val head = initial[0]
        val mayFormSyllable = head == 'n' || head == 'g' || head == 'r'
        val first = prefix + head
        if (first != joined && (!mayFormSyllable || !Correction.strictSplits(first))) {
            result.add(first)
        }
        if (initial.length > 1) {
            val whole = prefix + initial
            if (whole != joined && whole != first) {
                result.add(whole)
            }
        }
        return result
    }

    /** 双拼：按方案把音节序列编成双拼串。 */
    fun double(pinyin: String, scheme: DoublePinyinScheme): String = double(syllables(pinyin), scheme)

    /** 双拼：按方案把音节序列编成双拼串。 */
    fun double(syllables: List<String>, scheme: DoublePinyinScheme): String =
        DoublePinyin.encode(syllables, scheme)

    /** 双拼置顶码：整串双拼码，以及（允许时）末音节单声母码。 */
    fun doubleCodes(
        pinyin: String,
        scheme: DoublePinyinScheme,
        allowTrailingInitial: Boolean = true,
    ): List<String> = doubleCodes(syllables(pinyin), scheme, allowTrailingInitial)

    /** 双拼置顶码：整串双拼码，以及（允许时）末音节单声母码。 */
    fun doubleCodes(
        syllables: List<String>,
        scheme: DoublePinyinScheme,
        allowTrailingInitial: Boolean = true,
    ): List<String> {
        val code = double(syllables, scheme)
        if (code.isEmpty()) return emptyList()
        if (!allowTrailingInitial || syllables.size < 2 || code.length != syllables.size * 2 || !validSyllables(syllables)) {
            return listOf(code)
        }
        return listOf(code, code.dropLast(1))
    }

    /** 九键数字码；有音节映射不到数字时返回空串。 */
    fun nineDigits(pinyin: String): String = nineDigits(syllables(pinyin))

    /** 九键数字码；有音节映射不到数字时返回空串。 */
    fun nineDigits(syllables: List<String>): String {
        val builder = StringBuilder(syllables.size * 2)
        for (syllable in syllables) {
            val code = NineKeySyllables.code(syllable)
            if (code.isEmpty()) return ""
            builder.append(code)
        }
        return builder.toString()
    }

    /** 音节是不是都能读成拼音；含切不开的串（英文、乱码）时返回 false。 */
    fun validSyllables(syllables: List<String>): Boolean =
        syllables.isNotEmpty() && syllables.all { it in syllableSet }

    /**
     * 九键输入串换成一串数字。
     *
     * 已确认的音节是字母、还没定的部分是数字，两种混排都按数字码对齐；解不出时返回 null。
     */
    fun digitsOfNineInput(input: String): String? {
        val builder = StringBuilder(input.length)
        for (group in input.split(PreeditText.SEPARATOR)) {
            if (group.isEmpty()) continue
            if (group.all { it in '0'..'9' }) {
                builder.append(group)
            } else {
                val code = nineDigits(group)
                if (code.isEmpty()) return null
                builder.append(code)
            }
        }
        return builder.toString().ifEmpty { null }
    }

    /** 按音节切分拼音：有空格时按空格切，没有空格时按音节表切，切不开时整串当一个音节。 */
    fun syllables(pinyin: String): List<String> {
        val normalized = pinyin.trim().lowercase()
        if (normalized.isEmpty()) return emptyList()
        if (' ' in normalized) {
            return normalized.split(' ').filter { it.isNotEmpty() }.map { Syllables.canonicalFullPinyinSyllable(it) }
        }
        val seg = segmenter.segment(normalized) ?: return listOf(Syllables.canonicalFullPinyinSyllable(normalized))
        return seg.map { Syllables.canonicalFullPinyinSyllable(it) }
    }

    /**
     * 模糊音开启时，把输入编码展开成「原编码 + 近音等价编码」列表（原编码排第一位，去重）。
     *
     * 用于用户词置顶查桶，避免只命中精确编码的用户词把高频近音用户词顶到后面。
     */
    fun fuzzyPriorityCodes(
        code: String,
        fullPinyin: Boolean,
        scheme: DoublePinyinScheme,
        fuzzyIds: Set<String>,
    ): List<String> {
        val lookupCode = if (fullPinyin) Syllables.canonicalFullPinyin(code) else code
        if (lookupCode.isEmpty()) return emptyList()
        val active = FuzzyPinyinRules.normalize(fuzzyIds)
        if (active.isEmpty()) return listOf(lookupCode)
        val out = LinkedHashSet<String>()
        out.add(lookupCode)
        if (fullPinyin) {
            expandFullFuzzyCodes(lookupCode, active, out)
        } else {
            expandDoubleFuzzyCodes(lookupCode, scheme, active, out)
        }
        return out.toList()
    }

    private fun expandFullFuzzyCodes(
        code: String,
        active: Set<String>,
        out: LinkedHashSet<String>,
    ) {
        val segmentations = segmenter.segmentAll(code, limit = 4)
        if (segmentations.isNotEmpty()) {
            for (seg in segmentations) {
                if (seg.syllables.size > MAX_FUZZY_SYLLABLES) continue
                val parts = seg.syllables.map { syllable -> fuzzySyllableVariants(syllable, active) }
                combineVariants(parts, out)
            }
            return
        }
        val split = segmenter.split(code)
        if (split.syllables.isEmpty() || split.syllables.size > MAX_FUZZY_SYLLABLES || split.rest.length > 2) return
        val parts = ArrayList<List<String>>(split.syllables.size + 1)
        for (syllable in split.syllables) {
            parts.add(fuzzySyllableVariants(syllable, active))
        }
        parts.add(initialVariants(split.rest, active, doublePinyin = false))
        combineVariants(parts, out)
    }

    private fun expandDoubleFuzzyCodes(
        code: String,
        scheme: DoublePinyinScheme,
        active: Set<String>,
        out: LinkedHashSet<String>,
    ) {
        val pairs = code.length / 2
        val hasTail = code.length % 2 == 1
        if (pairs == 0 || pairs > MAX_FUZZY_SYLLABLES) return
        val parts = ArrayList<List<String>>(pairs + if (hasTail) 1 else 0)
        for (index in 0 until pairs) {
            val pair = code.substring(index * 2, index * 2 + 2)
            val variants = LinkedHashSet<String>()
            variants.add(pair)
            for (syllable in DoublePinyin.syllablesOf(pair, scheme)) {
                for (alt in FuzzyReadings.alternatives(syllable, active)) {
                    if (alt !in syllableSet) continue
                    val encoded = DoublePinyin.encodeSyllable(alt, scheme)
                    if (encoded.length == 2) variants.add(encoded)
                }
            }
            parts.add(variants.toList())
        }
        if (hasTail) {
            parts.add(initialVariants(code.substring(code.length - 1), active, doublePinyin = true))
        }
        combineVariants(parts, out)
    }

    private fun fuzzySyllableVariants(syllable: String, active: Set<String>): List<String> {
        val variants = LinkedHashSet<String>()
        variants.add(syllable)
        for (alt in FuzzyReadings.alternatives(syllable, active)) {
            if (alt in syllableSet) variants.add(alt)
        }
        return variants.toList()
    }

    private fun initialVariants(initial: String, active: Set<String>, doublePinyin: Boolean): List<String> {
        val pairs = if (doublePinyin) DOUBLE_INITIAL_PAIRS else FULL_INITIAL_PAIRS
        val variants = LinkedHashSet<String>()
        variants.add(initial)
        for ((ruleId, left, right) in pairs) {
            if (ruleId !in active) continue
            if (initial == left) variants.add(right)
            if (initial == right) variants.add(left)
        }
        return variants.toList()
    }

    private fun combineVariants(parts: List<List<String>>, out: LinkedHashSet<String>) {
        var acc = listOf("")
        for (variants in parts) {
            if (acc.size * variants.size > MAX_FUZZY_CODES) {
                val keep = variants.first()
                acc = acc.map { it + keep }
                continue
            }
            val next = ArrayList<String>(acc.size * variants.size)
            for (prefix in acc) {
                for (part in variants) {
                    next.add(prefix + part)
                }
            }
            acc = next
        }
        for (item in acc) {
            if (out.size >= MAX_FUZZY_CODES) break
            out.add(item)
        }
    }

    private const val MAX_FUZZY_SYLLABLES = 6
    private const val MAX_FUZZY_CODES = 64

    private data class InitialPair(val ruleId: String, val left: String, val right: String)

    private val FULL_INITIAL_PAIRS = listOf(
        InitialPair("zh_z", "zh", "z"),
        InitialPair("ch_c", "ch", "c"),
        InitialPair("sh_s", "sh", "s"),
        InitialPair("n_l", "n", "l"),
        InitialPair("f_h", "f", "h"),
        InitialPair("f_hu", "f", "h"),
        InitialPair("r_l", "r", "l"),
    )

    private val DOUBLE_INITIAL_PAIRS = listOf(
        InitialPair("zh_z", "v", "z"),
        InitialPair("ch_c", "i", "c"),
        InitialPair("sh_s", "u", "s"),
        InitialPair("n_l", "n", "l"),
        InitialPair("f_h", "f", "h"),
        InitialPair("f_hu", "f", "h"),
        InitialPair("r_l", "r", "l"),
    )

    private val segmenter = PinyinSegmenter.FULL_PINYIN

    /** [Syllables.ALL] 的查表版，判音节合法用。 */
    private val syllableSet: Set<String> = Syllables.ALL.toHashSet()
}
