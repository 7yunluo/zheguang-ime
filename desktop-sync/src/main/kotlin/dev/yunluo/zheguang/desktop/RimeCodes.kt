// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.desktop

import dev.yunluo.zheguang.core.Syllables
import kotlin.math.min

/**
 * 词条拼音到 rime 编码的换算：音节切分、全拼码、双拼码。
 *
 * 双拼韵母表取自 `engine/DoublePinyin.kt`（`:engine` 是 Android 侧依赖，这里复刻一份）。
 */
object RimeCodes {

    /** 双拼方案。 */
    enum class Scheme { XIAOHE, ZIRANMA, MICROSOFT }

    private val syllableSet: Set<String> = Syllables.ALL.toHashSet()
    private val maxSyllableLength: Int = Syllables.ALL.maxOfOrNull { it.length } ?: 0
    private const val SEPARATOR = '\''
    private val singleLetterSyllables = setOf("a", "e", "o")

    private val INITIAL_KEYS: Map<String, String> = mapOf(
        "zh" to "v",
        "ch" to "i",
        "sh" to "u",
    )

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

    /** 按音节切分拼音：有空格时按空格切，没有空格时按音节表切，切不开时整串当一个音节。 */
    fun syllables(pinyin: String): List<String> {
        val normalized = pinyin.trim().lowercase()
        if (normalized.isEmpty()) return emptyList()
        if (' ' in normalized) return normalized.split(' ').filter { it.isNotEmpty() }
        return split(normalized) ?: listOf(normalized)
    }

    /** 音节是不是都在音节表里。 */
    fun validSyllables(syllables: List<String>): Boolean =
        syllables.isNotEmpty() && syllables.all { it in syllableSet }

    /** 全拼码：音节直接拼起来。 */
    fun full(syllables: List<String>): String = syllables.joinToString("")

    /** 分隔码：音节之间插分隔符。 */
    fun separated(syllables: List<String>): String = syllables.joinToString(SEPARATOR.toString())

    /** 首字母简拼。 */
    fun abbreviation(syllables: List<String>): String =
        syllables.joinToString("") { it.take(1) }

    /** 整个输入能否切成合法音节，且每个音节都不止一个字母。 */
    fun strictSplits(input: String): Boolean {
        val syllables = split(input) ?: return false
        return syllables.all { it.length > 1 || it in singleLetterSyllables }
    }

    /** 双拼码。 */
    fun double(syllables: List<String>, scheme: Scheme): String =
        syllables.joinToString("") { encodeSyllable(it, scheme) }

    /** 一个音节的双拼码。 */
    fun encodeSyllable(syllable: String, scheme: Scheme): String {
        val (initial, final) = Syllables.split(syllable)
        val finals = finalsOf(scheme)
        val finalKey = finals[final]
        if (initial.isNotEmpty()) {
            val initialKey = INITIAL_KEYS[initial] ?: initial
            return initialKey + (finalKey ?: final)
        }
        if (scheme == Scheme.MICROSOFT) return "o" + (finalKey ?: final)
        return when {
            final.length == 1 -> final + final
            final.length == 2 -> final
            else -> final.first() + (finalKey ?: final.drop(1))
        }
    }

    private fun finalsOf(scheme: Scheme): Map<String, String> = when (scheme) {
        Scheme.XIAOHE -> XIAOHE_FINALS
        Scheme.ZIRANMA -> ZIRANMA_FINALS
        Scheme.MICROSOFT -> MICROSOFT_FINALS
    }

    /** 整个串能切满时返回音节表，切不满返回 null。 */
    private fun split(input: String): List<String>? {
        if (input.isEmpty()) return null
        val reachable = BooleanArray(input.length + 1)
        reachable[0] = true
        for (index in input.indices) {
            if (!reachable[index]) continue
            for (length in 1..min(maxSyllableLength, input.length - index)) {
                if (input.substring(index, index + length) in syllableSet) reachable[index + length] = true
            }
        }
        if (!reachable[input.length]) return null
        // 同样切得开时优先取长音节
        val take = IntArray(input.length + 1)
        val can = BooleanArray(input.length + 1)
        can[input.length] = true
        for (index in input.length - 1 downTo 0) {
            for (length in min(maxSyllableLength, input.length - index) downTo 1) {
                if (!can[index + length]) continue
                if (input.substring(index, index + length) !in syllableSet) continue
                can[index] = true
                take[index] = length
                break
            }
        }
        val result = ArrayList<String>(4)
        var index = 0
        while (take[index] != 0) {
            val length = take[index]
            result.add(input.substring(index, index + length))
            index += length
        }
        return result
    }
}
