// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.Syllables
import kotlin.math.ln
import kotlin.math.min

/** 双拼方案。 */
enum class DoublePinyinScheme(val label: String) {
    XIAOHE("小鹤"),
    ZIRANMA("自然码"),
    MICROSOFT("微软"),
}

/** 双拼编码与解码。 */
object DoublePinyin {

    /** 一种双拼解码结果。 */
    data class Decoding(
        val syllables: List<String>,
        val score: Double,
        val partial: Boolean = false,
    )

    private val INITIAL_KEYS: Map<String, String> = mapOf(
        "zh" to "v",
        "ch" to "i",
        "sh" to "u",
    )

    /** 双拼码只用 ASCII 键，查表按两键定长索引。 */
    private const val CODE_SIDE = 128
    private const val CODE_TABLE_SIZE = CODE_SIDE * CODE_SIDE

    private val XIAOHE_FINALS: Map<String, String> = mapOf(
        "a" to "a", "o" to "o", "e" to "e",
        "ai" to "d", "ei" to "w", "ao" to "c", "ou" to "z",
        "an" to "j", "en" to "f", "ang" to "h", "eng" to "g", "er" to "r",
        "i" to "i", "ia" to "x", "ie" to "p", "iao" to "n", "iu" to "q",
        "ian" to "m", "in" to "b", "iang" to "l", "ing" to "k", "iong" to "s",
        "u" to "u", "ua" to "x", "uo" to "o", "uai" to "k", "ui" to "v",
        "uan" to "r", "un" to "y", "uang" to "l", "ong" to "s",
        "v" to "v", "ue" to "t", "ve" to "t",
    )

    private val ZIRANMA_FINALS: Map<String, String> = mapOf(
        "a" to "a", "o" to "o", "e" to "e",
        "ai" to "l", "ei" to "z", "ao" to "k", "ou" to "b",
        "an" to "j", "en" to "f", "ang" to "h", "eng" to "g", "er" to "r",
        "i" to "i", "ia" to "w", "ie" to "x", "iao" to "c", "iu" to "q",
        "ian" to "m", "in" to "n", "iang" to "d", "ing" to "y", "iong" to "s",
        "u" to "u", "ua" to "w", "uo" to "o", "uai" to "y", "ui" to "v",
        "uan" to "r", "un" to "p", "uang" to "d", "ong" to "s",
        "v" to "v", "ue" to "t", "ve" to "t",
    )

    private val MICROSOFT_FINALS: Map<String, String> = mapOf(
        "a" to "a", "o" to "o", "e" to "e",
        "ai" to "l", "ei" to "z", "ao" to "k", "ou" to "b",
        "an" to "j", "en" to "f", "ang" to "h", "eng" to "g", "er" to "r",
        "i" to "i", "ia" to "w", "ie" to "x", "iao" to "c", "iu" to "q",
        "ian" to "m", "in" to "n", "iang" to "d", "ing" to ";", "iong" to "s",
        "u" to "u", "ua" to "w", "uo" to "o", "uai" to "y", "ui" to "v",
        "uan" to "r", "un" to "p", "uang" to "d", "ong" to "s",
        "v" to "y", "ue" to "t", "ve" to "t",
    )

    private fun finalsOf(scheme: DoublePinyinScheme): Map<String, String> = when (scheme) {
        DoublePinyinScheme.XIAOHE -> XIAOHE_FINALS
        DoublePinyinScheme.ZIRANMA -> ZIRANMA_FINALS
        DoublePinyinScheme.MICROSOFT -> MICROSOFT_FINALS
    }

    /** 把一个音节编成双拼码。 */
    fun encodeSyllable(syllable: String, scheme: DoublePinyinScheme): String {
        val (initial, final) = Syllables.split(syllable)
        val finals = finalsOf(scheme)
        val finalKey = finals[final]
        if (initial.isNotEmpty()) {
            val initialKey = INITIAL_KEYS[initial] ?: initial
            return initialKey + (finalKey ?: final)
        }
        if (scheme == DoublePinyinScheme.MICROSOFT) {
            return "o" + (finalKey ?: final)
        }
        return when {
            final.length == 1 -> final + final
            final.length == 2 -> final
            else -> final.first() + (finalKey ?: final.drop(1))
        }
    }

    /** 把音节序列编成双拼串。 */
    fun encode(syllables: List<String>, scheme: DoublePinyinScheme): String =
        syllables.joinToString("") { encodeSyllable(it, scheme) }

    /**
     * 方案里 `derive/^([jqxy])u$/$1v/` 那条派生出来的写法对应的码，居 ju 也认 jv。
     *
     * 三个方案的 schema 都有这条规则，编码只用 u 的写法，解码要把 v 的写法一起收。
     */
    private fun derivedCode(syllable: String, scheme: DoublePinyinScheme): String? {
        if (syllable.length != 2 || syllable[0] !in "jqxy" || syllable[1] != 'u') return null
        return encodeSyllable(syllable[0] + "v", scheme)
    }

    /** 建好的反查表：双拼码到音节。 */
    private val codeMaps: Map<DoublePinyinScheme, Map<String, List<String>>> by lazy {
        DoublePinyinScheme.entries.associateWith { scheme ->
            val grouped = LinkedHashMap<String, MutableList<String>>()
            for (syllable in Syllables.ALL) {
                val code = encodeSyllable(syllable, scheme)
                if (code.length == 2) grouped.getOrPut(code) { mutableListOf() }.add(syllable)
                val derived = derivedCode(syllable, scheme)
                if (derived != null && derived.length == 2 && derived != code) {
                    val list = grouped.getOrPut(derived) { mutableListOf() }
                    if (syllable !in list) list.add(syllable)
                }
            }
            grouped
        }
    }

    /** 一个两键双拼码对应的全拼音节列表。 */
    fun syllablesOf(code: String, scheme: DoublePinyinScheme): List<String> =
        codeMaps.getValue(scheme)[code.lowercase()].orEmpty()

    /** 两键字符拼成的定长查表，命中表示该双拼码合法；判合法性时不用建字符串。 */
    private val codeTables: Map<DoublePinyinScheme, BooleanArray> by lazy {
        DoublePinyinScheme.entries.associateWith { scheme ->
            val table = BooleanArray(CODE_TABLE_SIZE)
            for (code in codeMaps.getValue(scheme).keys) {
                if (code.length != 2) continue
                val first = code[0].code
                val second = code[1].code
                if (first < CODE_SIDE && second < CODE_SIDE) {
                    table[first * CODE_SIDE + second] = true
                }
            }
            table
        }
    }

    /**
     * 输入能否被完整切成合法的双拼码。
     *
     * 只做可达性判断，不建候选列表、不排序、不拼字符串。
     */
    fun isValid(input: String, scheme: DoublePinyinScheme): Boolean {
        if (input.isEmpty()) return false
        val table = codeTables.getValue(scheme)
        val allowSemicolon = scheme == DoublePinyinScheme.MICROSOFT
        val codes = CharArray(input.length)
        var length = 0
        for (char in input) {
            val lower = char.lowercaseChar()
            if (lower in 'a'..'z' || (allowSemicolon && lower == ';')) {
                codes[length++] = lower
            }
        }
        if (length < 2 || length % 2 != 0) return false
        val reachable = BooleanArray(length + 1)
        reachable[0] = true
        var index = 0
        while (index + 1 < length) {
            if (reachable[index]) {
                val first = codes[index].code
                val second = codes[index + 1].code
                if (first < CODE_SIDE && second < CODE_SIDE && table[first * CODE_SIDE + second]) {
                    if (index + 2 == length) return true
                    reachable[index + 2] = true
                }
            }
            index++
        }
        return false
    }

    /** 把双拼串解成若干候选音节序列。 */
    fun decode(
        input: String,
        scheme: DoublePinyinScheme,
        limit: Int = 16,
        weights: Map<String, Double> = emptyMap(),
    ): List<Decoding> {
        val normalized = input.lowercase().filter { it in 'a'..'z' || (scheme == DoublePinyinScheme.MICROSOFT && it == ';') }
        if (normalized.isEmpty() || limit <= 0) return emptyList()
        val byCode = codeMaps.getValue(scheme)
        val best = Array(normalized.length + 1) { mutableListOf<Decoding>() }
        best[0].add(Decoding(emptyList(), 0.0))
        for (index in 0 until normalized.length) {
            prune(best[index], limit * 4)
            if (best[index].isEmpty()) continue
            val remaining = normalized.length - index
            if (remaining >= 2) {
                val code = normalized.substring(index, index + 2)
                for (syllable in byCode[code].orEmpty()) {
                    val score = syllableScore(syllable, weights)
                    for (base in best[index]) {
                        best[index + 2].add(Decoding(base.syllables + syllable, base.score + score))
                    }
                }
            }
            if (remaining == 1) {
                val head = normalized[index]
                for ((fullCode, syllableList) in byCode) {
                    if (!fullCode.startsWith(head)) continue
                    for (syllable in syllableList) {
                        val score = syllableScore(syllable, weights) - 2.0
                        for (base in best[index]) {
                            best[index + 1].add(Decoding(base.syllables + syllable, base.score + score, true))
                        }
                    }
                }
            }
        }
        prune(best[normalized.length], limit)
        return best[normalized.length]
    }

    /**
     * 这串双拼码能不能读下去：解得出音节序列就算能读，末音节只打了一半也算。
     *
     * 纠错据此判断「打歪了没有」，一个键都解不出才算打歪。
     */
    fun reads(input: String, scheme: DoublePinyinScheme): Boolean =
        decode(input, scheme, limit = 16).isNotEmpty()

    /** 解出的音节的分数；解不出时返回 null。 */
    fun syllableCount(input: String, scheme: DoublePinyinScheme): Int? =
        decode(input, scheme, limit = 1).firstOrNull()?.syllables?.size

    private fun syllableScore(syllable: String, weights: Map<String, Double>): Double =
        ln((weights[syllable] ?: 0.0) + 1.0) - 10.0

    private fun prune(list: MutableList<Decoding>, limit: Int) {
        if (list.size <= limit) return
        list.sortWith(
            compareByDescending<Decoding> { it.score }
                .thenBy { it.syllables.size }
                .thenBy { it.partial },
        )
        val seen = HashSet<String>()
        val kept = ArrayList<Decoding>(limit)
        for (item in list) {
            if (seen.add(item.syllables.joinToString(" "))) {
                kept.add(item)
                if (kept.size == limit) break
            }
        }
        list.clear()
        list.addAll(kept)
    }
}
