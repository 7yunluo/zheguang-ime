// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core


/**
 * 注音的声调：把声调键解析成每个音节的声调，再按声调给候选分前后。
 *
 * 方案 `zheguang_zhuyin` 的 `derive` 只让声调键能被方案接受，rime 的词库不分声调，
 * 所以声调过滤在这一层做：读音带声调的字表在 [HanziReadings]，逐字比对。
 */
object ZhuyinTones {

    /** 声调键的键码 → 声调号（一聲不打声调键，轻聲是 ˙）。 */
    private val TONE_BY_CODE = mapOf('6' to 2, '3' to 3, '4' to 4, '7' to 5)

    /** 只由声母、介音、韵母加声调组成：一个音节的符号串最多三段。 */
    private const val INITIALS = "ㄅㄆㄇㄈㄉㄊㄋㄌㄍㄎㄏㄐㄑㄒㄓㄔㄕㄖㄗㄘㄙ"
    private const val MEDIALS = "ㄧㄨㄩ"
    private const val FINALS = "ㄚㄛㄜㄝㄞㄟㄠㄡㄢㄣㄤㄥㄦ"

    /** 拼音声母。 */
    private val PINYIN_INITIALS = mapOf(
        "b" to "ㄅ", "p" to "ㄆ", "m" to "ㄇ", "f" to "ㄈ",
        "d" to "ㄉ", "t" to "ㄊ", "n" to "ㄋ", "l" to "ㄌ",
        "g" to "ㄍ", "k" to "ㄎ", "h" to "ㄏ",
        "j" to "ㄐ", "q" to "ㄑ", "x" to "ㄒ",
        "zh" to "ㄓ", "ch" to "ㄔ", "sh" to "ㄕ", "r" to "ㄖ",
        "z" to "ㄗ", "c" to "ㄘ", "s" to "ㄙ",
    )

    /** 只写声母的舌尖音节：zhi chi shi ri zi ci si。 */
    private val APICAL_INITIALS = setOf("zh", "ch", "sh", "r", "z", "c", "s")

    /** ㄐ ㄑ ㄒ 后面写 u 的韵母其实是 ü。 */
    private val JQX_INITIALS = setOf("j", "q", "x")

    /** 拼音韵母（ü 统一写 v）→ 注音符号。 */
    private val PINYIN_FINALS = mapOf(
        "a" to "ㄚ", "o" to "ㄛ", "e" to "ㄜ",
        "ai" to "ㄞ", "ei" to "ㄟ", "ao" to "ㄠ", "ou" to "ㄡ",
        "an" to "ㄢ", "en" to "ㄣ", "ang" to "ㄤ", "eng" to "ㄥ", "er" to "ㄦ",
        "i" to "ㄧ", "ia" to "ㄧㄚ", "io" to "ㄧㄛ", "ie" to "ㄧㄝ",
        "iao" to "ㄧㄠ", "iou" to "ㄧㄡ", "iu" to "ㄧㄡ",
        "ian" to "ㄧㄢ", "in" to "ㄧㄣ", "iang" to "ㄧㄤ", "ing" to "ㄧㄥ",
        "iong" to "ㄩㄥ",
        "u" to "ㄨ", "ua" to "ㄨㄚ", "uo" to "ㄨㄛ", "uai" to "ㄨㄞ",
        "uei" to "ㄨㄟ", "ui" to "ㄨㄟ", "uan" to "ㄨㄢ",
        "uen" to "ㄨㄣ", "un" to "ㄨㄣ", "uang" to "ㄨㄤ",
        "ueng" to "ㄨㄥ", "ong" to "ㄨㄥ",
        "v" to "ㄩ", "ve" to "ㄩㄝ", "ue" to "ㄩㄝ", "van" to "ㄩㄢ", "vn" to "ㄩㄣ",
    )

    /** 带调字母 → 不带调字母与声调号（轻声的字母本身不带调，按 5 算）。 */
    private val MARKED: Map<Char, Pair<Char, Int>> = buildMap {
        fun mark(chars: String, base: Char) {
            chars.forEachIndexed { index, char -> put(char, base to index + 1) }
        }
        mark("āáǎà", 'a')
        mark("ēéěè", 'e')
        mark("īíǐì", 'i')
        mark("ōóǒò", 'o')
        mark("ūúǔù", 'u')
        mark("ǖǘǚǜ", 'v')
        mark("ńňǹ", 'n')
        mark("ḿ", 'm')
        put('ü', 'v' to 0)
    }

    /** 能完整打出来的音节，只有这些位置才敢判声调。 */
    private val WHOLE_SYLLABLES: Set<String> by lazy {
        (Syllables.BASE + Syllables.EXTRA).mapNotNull { symbolsOf(it) }.toSet()
    }

    /** 一个打了声调的音节：注音符号串与声调（没打声调是 null）。 */
    data class Syllable(val symbols: String, val tone: Int?)

    /**
     * 按声调给候选重新分段：声调对得上的按原序排在前面，对不上的整段挪到后面。
     *
     * 拼不出音节、读音表里没有这个字、字数与音节数对不上都算「判不出来」，留在原位不动。
     * 一条声调都没打时原样返回。
     */
    fun rank(candidates: List<String>, input: CharSequence): List<String> {
        val syllables = parse(input) ?: return candidates
        if (syllables.none { it.tone != null }) return candidates
        val matched = ArrayList<String>(candidates.size)
        val rest = ArrayList<String>()
        for (word in candidates) {
            if (matches(word, syllables) == false) rest.add(word) else matched.add(word)
        }
        if (rest.isEmpty()) return candidates
        return matched + rest
    }

    /** 一个音节，连同它占掉的输入键数（分隔符不算键，与 `SyllablePick.dropKeys` 一致）。 */
    data class Span(val symbols: String, val tone: Int?, val keys: Int)

    /** 解析注音输入串，同时给出每个音节吃掉的键数；符号切不出音节时返回 null。 */
    fun spans(input: CharSequence): List<Span>? {
        val result = ArrayList<Span>()
        val pending = StringBuilder()
        for (code in input) {
            // 空格打出来的分隔符就是一聲：这一段到此结束，声调记 1
            if (code == ZhuyinKeys.SEPARATOR) {
                if (pending.isEmpty()) continue
                appendSegment(pending, FIRST_TONE, 0, result) || return null
                pending.setLength(0)
                continue
            }
            val tone = TONE_BY_CODE[code]
            if (tone == null) {
                pending.append(ZhuyinKeys.symbolOf(code))
                continue
            }
            if (pending.isEmpty()) continue
            if (!appendSegment(pending, tone, 1, result)) return null
            pending.setLength(0)
        }
        if (pending.isNotEmpty() && !appendSegment(pending, null, 0, result)) return null
        return result.ifEmpty { null }
    }

    /** 解析注音输入串；符号切不出音节时返回 null，多出来的声调键直接忽略。 */
    fun parse(input: CharSequence): List<Syllable>? =
        spans(input)?.map { Syllable(it.symbols, it.tone) }

    /**
     * 候选吃掉的输入键数：一个音节一个字，候选有几个字就吃掉前几个音节的键。
     *
     * 不是汉字、输入切不出音节、字数多过音节数都判不出来，返回 null。
     */
    fun consumedKeys(candidate: CharSequence, input: CharSequence): Int? {
        val chars = candidate.count { it in '一'..'鿿' }
        if (chars <= 0) return null
        val spans = spans(input) ?: return null
        if (chars > spans.size) return null
        return spans.take(chars).sumOf { it.keys }
    }

    /** 不带调的拼音音节 → 注音符号；不是常规音节时返回 null。 */
    fun symbolsOf(pinyin: String): String? {
        var body = pinyin.lowercase().replace('ü', 'v')
        if (body.isEmpty()) return null
        body = when {
            body.startsWith("yu") -> "v" + body.substring(2)
            body.startsWith("yi") -> "i" + body.substring(2)
            body.startsWith("y") -> "i" + body.substring(1)
            body == "wu" -> "u"
            body.startsWith("w") -> "u" + body.substring(1)
            else -> body
        }
        val initial = PINYIN_INITIALS.keys
            .filter { body.length > it.length && body.startsWith(it) }
            .maxByOrNull { it.length }
        val initialSymbol = initial?.let { PINYIN_INITIALS[it] }.orEmpty()
        val final = if (initial == null) body else body.substring(initial.length)
        // zhi chi shi ri zi ci si 只写声母
        if (initial != null && initial in APICAL_INITIALS && final == "i") return initialSymbol
        val fixed = if (initial != null && initial in JQX_INITIALS && final.startsWith("u")) {
            "v" + final.substring(1)
        } else {
            final
        }
        val finalSymbol = PINYIN_FINALS[fixed] ?: return null
        return initialSymbol + finalSymbol
    }

    /** 带调读音拆成（不带调音节, 声调号）；带调符号以外的字符会拆不出来。 */
    fun splitReading(reading: String): Pair<String, Int>? {
        if (reading.isEmpty()) return null
        val base = StringBuilder(reading.length)
        var tone = 0
        for (char in reading) {
            val marked = MARKED[char]
            when {
                marked != null -> {
                    base.append(marked.first)
                    if (marked.second != 0) tone = marked.second
                }
                char in 'a'..'z' -> base.append(char)
                else -> return null
            }
        }
        if (base.isEmpty()) return null
        return base.toString() to if (tone == 0) NEUTRAL_TONE else tone
    }

    /** 一段符号拆成若干音节，声调与尾随的声调键记在这一段的最后一个音节上。 */
    private fun appendSegment(
        symbols: CharSequence,
        tone: Int?,
        toneKeys: Int,
        out: MutableList<Span>,
    ): Boolean {
        val parts = segment(symbols)
        for ((index, part) in parts.withIndex()) {
            val last = index == parts.lastIndex
            out.add(Span(part, if (last) tone else null, part.length + if (last) toneKeys else 0))
        }
        return parts.isNotEmpty()
    }

    /** 按声母 / 介音 / 韵母切开一段符号；切不动时返回空表。 */
    private fun segment(symbols: CharSequence): List<String> {
        val result = ArrayList<String>(symbols.length)
        var index = 0
        while (index < symbols.length) {
            val start = index
            if (symbols[index] in INITIALS) index++
            if (index < symbols.length && symbols[index] in MEDIALS) index++
            if (index < symbols.length && symbols[index] in FINALS) index++
            if (index == start) return emptyList()
            result.add(symbols.substring(start, index))
        }
        return result
    }

    /** true 声调对得上，false 对不上，null 判不出来。 */
    private fun matches(word: String, syllables: List<Syllable>): Boolean? {
        if (word.isEmpty() || word.length > syllables.size) return null
        var judged = false
        for (index in word.indices) {
            val syllable = syllables[index]
            val tone = syllable.tone ?: continue
            val symbols = syllable.symbols
            if (symbols !in WHOLE_SYLLABLES) continue
            val ok = toneMatches(word[index], symbols, tone) ?: continue
            judged = true
            if (!ok) return false
        }
        return if (judged) true else null
    }

    /** 这个字在这个音节上有没有这个声调的读音；读音表里没有这个字时返回 null。 */
    private fun toneMatches(char: Char, symbols: String, tone: Int): Boolean? {
        val readings = HanziReadings.readingsOf(char)
        if (readings.isEmpty()) return null
        var sameSyllable = false
        for (reading in readings) {
            val (base, readingTone) = splitReading(reading) ?: continue
            if (symbolsOf(base) != symbols) continue
            sameSyllable = true
            if (readingTone == tone) return true
        }
        return if (sameSyllable) false else null
    }

    /** 轻声的声调号。 */
    private const val NEUTRAL_TONE = 5

    /** 一聲的声调号：空格上屏的那个分隔符就是一聲。 */
    private const val FIRST_TONE = 1
}
