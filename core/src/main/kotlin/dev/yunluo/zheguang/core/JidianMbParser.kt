// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-FileCopyrightText: imewlconverter contributors
// SPDX-License-Identifier: GPL-3.0-or-later

// 格式与算法移植自 imewlconverter（GPL-3.0，https://github.com/studyzy/imewlconverter）

package dev.yunluo.zheguang.core

/**
 * 极点五笔的自造词文件（`.mb`，魔数 `Freeime Dictionary`）。
 *
 * 0x23 起是码类型（UTF-16LE 的「拼音」或「五笔」），0x1B620 起是词条区，一条记录
 * `u8 编码字节数 / u8 词面字节数 / u8 标志 / 编码 / UTF-16LE 词面`；标志 0x32 的词面是
 * 「简(繁)」形式，取首字。
 */
object JidianMbParser {

    private val MAGIC = "Freeime Dictionary".toByteArray(Charsets.US_ASCII)

    /** 词条区起点。 */
    private const val PHRASE_BASE = 0x1B620

    /** 词面是「简(繁)」形式的标志。 */
    private const val FLAG_SIMPLIFIED = 0x32

    private const val MAX_ENTRIES = 400_000

    /** 一个音节最多这么多字母。 */
    private const val MAX_SYLLABLE = 6

    private val SYLLABLES: Set<String> = Syllables.ALL.toHashSet()

    /** 解析一份 `.mb`；不是这种文件时返回 null。 */
    fun parseOrNull(bytes: ByteArray): List<UserWordEntry>? {
        if (bytes.size < PHRASE_BASE + 3 || !bytes.startsWith(MAGIC)) return null
        val entries = ArrayList<UserWordEntry>()
        var pos = PHRASE_BASE
        while (pos + 3 <= bytes.size && entries.size < MAX_ENTRIES) {
            val codeLength = bytes[pos].toInt() and 0xff
            val wordLength = bytes[pos + 1].toInt() and 0xff
            val flag = bytes[pos + 2].toInt() and 0xff
            pos += 3
            if (codeLength == 0 || wordLength == 0) break
            if (pos + codeLength + wordLength > bytes.size) break
            val code = String(bytes, pos, codeLength, Charsets.US_ASCII)
            pos += codeLength
            var word = String(bytes, pos, wordLength, Charsets.UTF_16LE)
            pos += wordLength
            if (flag == FLAG_SIMPLIFIED && word.isNotEmpty()) word = word.substring(0, 1)
            if (word.isEmpty()) continue
            val pinyin = splitPinyin(code)?.joinToString(" ") ?: PinyinLexicon.pinyin(word) ?: continue
            entries.add(UserWordEntry(word, pinyin, 1))
        }
        return entries.ifEmpty { null }
    }

    /** 把连写的拼音码按最长音节切开；切不动说明是形码（五笔），返回 null。 */
    private fun splitPinyin(code: String): List<String>? {
        if (code.isEmpty()) return null
        if (code.any { it !in 'a'..'z' }) return null
        val syllables = ArrayList<String>(code.length / 2)
        var index = 0
        while (index < code.length) {
            var matched: String? = null
            for (length in minOf(MAX_SYLLABLE, code.length - index) downTo 1) {
                val candidate = code.substring(index, index + length)
                if (candidate in SYLLABLES) {
                    matched = candidate
                    break
                }
            }
            if (matched == null) return null
            syllables.add(matched)
            index += matched.length
        }
        return syllables
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean {
        if (size < prefix.size) return false
        return prefix.indices.all { this[it] == prefix[it] }
    }
}
