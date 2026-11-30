// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import java.util.Locale

/** 日语罗马音到假名的转换。 */
object JapaneseRomaji {

    private val table: Map<String, String> = buildMap {
        fun put(vararg pairs: Pair<String, String>) {
            pairs.forEach { (romaji, kana) -> put(romaji, kana) }
        }

        put(
            "a" to "あ", "i" to "い", "u" to "う", "e" to "え", "o" to "お",
            "ka" to "か", "ki" to "き", "ku" to "く", "ke" to "け", "ko" to "こ",
            "sa" to "さ", "shi" to "し", "si" to "し", "su" to "す", "se" to "せ", "so" to "そ",
            "ta" to "た", "chi" to "ち", "ti" to "ち", "tsu" to "つ", "tu" to "つ",
            "te" to "て", "to" to "と",
            "na" to "な", "ni" to "に", "nu" to "ぬ", "ne" to "ね", "no" to "の",
            "ha" to "は", "hi" to "ひ", "fu" to "ふ", "hu" to "ふ", "he" to "へ", "ho" to "ほ",
            "ma" to "ま", "mi" to "み", "mu" to "む", "me" to "め", "mo" to "も",
            "ya" to "や", "yu" to "ゆ", "yo" to "よ",
            "ra" to "ら", "ri" to "り", "ru" to "る", "re" to "れ", "ro" to "ろ",
            "wa" to "わ", "wo" to "を", "wi" to "うぃ", "we" to "うぇ",
            // 古形假名：ゐ / ゑ（片假名由 toKatakana 转出）
            "wyi" to "ゐ", "wye" to "ゑ",
            "ga" to "が", "gi" to "ぎ", "gu" to "ぐ", "ge" to "げ", "go" to "ご",
            "za" to "ざ", "ji" to "じ", "zi" to "じ", "zu" to "ず", "ze" to "ぜ", "zo" to "ぞ",
            "da" to "だ", "di" to "ぢ", "du" to "づ", "dzu" to "づ", "dji" to "ぢ", "de" to "で", "do" to "ど",
            "ba" to "ば", "bi" to "び", "bu" to "ぶ", "be" to "べ", "bo" to "ぼ",
            "pa" to "ぱ", "pi" to "ぴ", "pu" to "ぷ", "pe" to "ぺ", "po" to "ぽ",
            "va" to "ゔぁ", "vi" to "ゔぃ", "vu" to "ゔ", "ve" to "ゔぇ", "vo" to "ゔぉ",
        )
        put(
            "kya" to "きゃ", "kyu" to "きゅ", "kyo" to "きょ",
            "gya" to "ぎゃ", "gyu" to "ぎゅ", "gyo" to "ぎょ",
            "sha" to "しゃ", "shu" to "しゅ", "sho" to "しょ",
            "sya" to "しゃ", "syu" to "しゅ", "syo" to "しょ",
            "she" to "しぇ", "je" to "じぇ",
            "ja" to "じゃ", "ju" to "じゅ", "jo" to "じょ",
            "jya" to "じゃ", "jyu" to "じゅ", "jyo" to "じょ",
            "cha" to "ちゃ", "chu" to "ちゅ", "cho" to "ちょ",
            "cya" to "ちゃ", "cyu" to "ちゅ", "cyo" to "ちょ",
            "che" to "ちぇ",
            "tcha" to "っちゃ", "tchu" to "っちゅ", "tcho" to "っちょ",
            "nya" to "にゃ", "nyu" to "にゅ", "nyo" to "にょ",
            "hya" to "ひゃ", "hyu" to "ひゅ", "hyo" to "ひょ",
            "bya" to "びゃ", "byu" to "びゅ", "byo" to "びょ",
            "pya" to "ぴゃ", "pyu" to "ぴゅ", "pyo" to "ぴょ",
            "mya" to "みゃ", "myu" to "みゅ", "myo" to "みょ",
            "rya" to "りゃ", "ryu" to "りゅ", "ryo" to "りょ",
            "fa" to "ふぁ", "fi" to "ふぃ", "fe" to "ふぇ", "fo" to "ふぉ",
            "tsa" to "つぁ", "tsi" to "つぃ", "tse" to "つぇ", "tso" to "つぉ",
            "kwa" to "くぁ", "kwi" to "くぃ", "kwe" to "くぇ", "kwo" to "くぉ",
            "gwa" to "ぐぁ", "swa" to "すぁ", "zwa" to "ずぁ",
        )
        put(
            "xa" to "ぁ", "xi" to "ぃ", "xu" to "ぅ", "xe" to "ぇ", "xo" to "ぉ",
            "xya" to "ゃ", "xyu" to "ゅ", "xyo" to "ょ",
            "xtu" to "っ", "xtsu" to "っ", "ltu" to "っ", "ltsu" to "っ",
            "xwa" to "ゎ", "lwa" to "ゎ",
            "xka" to "ゕ", "lka" to "ゕ", "xke" to "ゖ", "lke" to "ゖ",
            "l" to "ー",
            "-" to "ー",
        )
    }

    private const val MAX_KEY_LENGTH = 4

    /** 把罗马音转成平假名，未完成的尾部保留原样。 */
    fun toKana(input: String): String {
        val text = input.lowercase(Locale.ROOT)
        val output = StringBuilder(text.length)
        var index = 0
        while (index < text.length) {
            val char = text[index]
            if (char == '\'') {
                index++
                continue
            }
            // 促音：连续两个相同辅音（n 除外）
            if (index + 1 < text.length && char == text[index + 1] &&
                char in "bcdfghjklmpqrstvwxyz" && char != 'n'
            ) {
                output.append('っ')
                index++
                continue
            }
            // 拨音：n 后面不是元音或 y 时单独成ん
            if (char == 'n') {
                val next = text.getOrNull(index + 1)
                if (next == null) {
                    output.append('ん')
                    index++
                    continue
                }
                if (next == '\'') {
                    output.append('ん')
                    index += 2
                    continue
                }
                if (next == 'n') {
                    // 末尾或后接辅音的 nn 只算一个拨音；konnichiwa 这种后接元音的 nn 留给下一个 n
                    val afterNext = text.getOrNull(index + 2)
                    output.append('ん')
                    index += if (afterNext == null || afterNext !in "aiueoy") 2 else 1
                    continue
                }
                if (next !in "aiueoy") {
                    output.append('ん')
                    index++
                    continue
                }
            }
            var matched = false
            val maxLength = minOf(MAX_KEY_LENGTH, text.length - index)
            for (length in maxLength downTo 1) {
                val kana = table[text.substring(index, index + length)]
                if (kana != null) {
                    output.append(kana)
                    index += length
                    matched = true
                    break
                }
            }
            if (!matched) {
                output.append(char)
                index++
            }
        }
        return output.toString()
    }

    /** 把平假名转成片假名。 */
    fun toKatakana(kana: String): String = buildString(kana.length) {
        for (char in kana) {
            append(if (char in 'ぁ'..'ゖ') (char.code + 0x60).toChar() else char)
        }
    }

    /** 把片假名转成平假名，片假名的重复记号一并换成平假名的。 */
    fun toHiragana(kana: String): String = buildString(kana.length) {
        for (char in kana) {
            append(
                when {
                    char in 'ァ'..'ヶ' -> (char.code - 0x60).toChar()
                    char == 'ヽ' -> 'ゝ'
                    char == 'ヾ' -> 'ゞ'
                    else -> char
                },
            )
        }
    }

    /** 输入里有大写字母：按住 Shift 打的罗马音，整串走强制片假名。 */
    fun forcingKatakana(input: String): Boolean = input.any { it in 'A'..'Z' }

    /** 转成假名；强制片假名的输入转成片假名。 */
    fun kanaOf(input: String): String {
        val kana = toKana(input)
        return if (forcingKatakana(input)) toKatakana(kana) else kana
    }

    /** 取当前罗马音的假名候选，未完成的尾部不参与候选。 */
    fun candidates(input: String): List<String> {
        val complete = toKana(input).dropLastWhile { it in 'a'..'z' }
        if (complete.isEmpty()) return emptyList()
        // 中间还有认不出的字母时不出假名候选，交给引擎按自己的读法出
        if (complete.any { it in 'a'..'z' }) return emptyList()
        // 强制片假名时只给片假名
        if (forcingKatakana(input)) return listOf(toKatakana(complete))
        return listOf(complete, toKatakana(complete)).distinct()
    }

    /** 按词条读音计算消耗后剩余的罗马音；读音没有完整覆盖输入时返回 null。 */
    fun remainingInput(readings: List<String>, input: String): String? {
        val full = toKana(input)
        if (full.isEmpty()) return null
        val reading = readings
            .map(::toHiragana)
            .filter { it.length < full.length && full.startsWith(it) }
            .maxByOrNull { it.length }
            ?: return null
        for (end in input.length - 1 downTo 1) {
            if (toKana(input.substring(0, end)) == reading) {
                return input.substring(end)
            }
        }
        return null
    }

    /** 删除末尾一个假名对应的罗马音，返回剩余的罗马音。 */
    fun dropLastKana(input: String): String {
        if (input.isEmpty()) return input
        val full = toKana(input)
        if (full.isEmpty()) return input.dropLast(1)
        for (end in input.length - 1 downTo 0) {
            if (toKana(input.substring(0, end)).length < full.length) {
                return input.substring(0, end)
            }
        }
        return ""
    }
}
