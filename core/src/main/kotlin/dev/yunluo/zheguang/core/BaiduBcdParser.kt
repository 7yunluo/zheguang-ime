// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-FileCopyrightText: imewlconverter contributors
// SPDX-License-Identifier: GPL-3.0-or-later

// 格式与算法移植自 imewlconverter（GPL-3.0，https://github.com/studyzy/imewlconverter）

package dev.yunluo.zheguang.core

/**
 * 百度输入法的分类词库（`.bcd` 与 `.bdict` 是同一种格式）。
 *
 * 魔数 `biptbdsw`，0x350 起是记录区：`i16 字数 / 2 字节未知 / 每字 1 字节声母下标与 1 字节韵母下标 / UTF-16 词面`。
 */
object BaiduBcdParser {

    private val MAGIC = "biptbdsw".toByteArray(Charsets.US_ASCII)

    /** 词条区起点。 */
    private const val BODY_BASE = 0x350

    /** 头部里记的词条区结束偏移；旧版写 0。 */
    private const val END_FIELD = 0x60

    /** 头部里记的词条区长度；结束偏移为 0 时用它算。 */
    private const val LENGTH_FIELD = 0x44

    /** 一条记录最多的字数。 */
    private const val MAX_WORD = 64

    /** 最多解析多少条词。 */
    private const val MAX_ENTRIES = 400_000

    private val INITIALS = listOf(
        "c", "d", "b", "f", "g", "h", "ch", "j", "k", "l",
        "m", "n", "", "p", "q", "r", "s", "t", "sh", "zh",
        "w", "x", "y", "z",
    )

    private val FINALS = listOf(
        "uang", "iang", "iong", "ang", "eng", "ian", "iao", "ing", "ong", "uai",
        "uan", "ai", "an", "ao", "ei", "en", "er", "ua", "ie", "in",
        "iu", "ou", "ia", "ue", "ui", "un", "uo", "a", "e", "i",
        "o", "u", "v",
    )

    /** 解析一份 `.bcd`；不是这种文件时返回 null。 */
    fun parseOrNull(bytes: ByteArray): List<UserWordEntry>? {
        if (bytes.size < BODY_BASE || !bytes.startsWith(MAGIC)) return null
        // 尾部可能残留几十字节示例数据，边界优先用头部记的位置；.bcd 两者都写 0，退回文件长度
        val declared = readI32(bytes, END_FIELD)
        val byLength = readI32(bytes, LENGTH_FIELD).let { if (it > 0) BODY_BASE + it else -1 }
        val end = when {
            declared > BODY_BASE && declared <= bytes.size -> declared
            byLength > BODY_BASE && byLength <= bytes.size -> byLength
            else -> bytes.size
        }
        val entries = ArrayList<UserWordEntry>()
        var pos = BODY_BASE
        while (pos + 4 <= end) {
            if (entries.size >= MAX_ENTRIES) break
            val length = readI16(bytes, pos)
            pos += 4
            if (length !in 1..MAX_WORD) break
            if (pos + length * 4 > end) break
            val syllables = ArrayList<String>(length)
            for (index in 0 until length) {
                val initial = bytes[pos].toInt() and 0xff
                val final = bytes[pos + 1].toInt() and 0xff
                pos += 2
                syllables.add(if (initial < INITIALS.size && final < FINALS.size) INITIALS[initial] + FINALS[final] else "")
            }
            val word = buildString(length) {
                for (index in 0 until length) append(readU16(bytes, pos + index * 2).toChar())
            }
            pos += length * 2
            if (word.isEmpty()) continue
            val pinyin = syllables.filter { it.isNotEmpty() }
            if (pinyin.size != word.length) continue
            entries.add(UserWordEntry(word, pinyin.joinToString(" "), 1))
        }
        return entries.ifEmpty { null }
    }

    private fun readU16(bytes: ByteArray, offset: Int): Int {
        if (offset < 0 || offset + 1 >= bytes.size) return 0
        return (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8)
    }

    private fun readI32(bytes: ByteArray, offset: Int): Int =
        readU16(bytes, offset) or (readU16(bytes, offset + 2) shl 16)

    private fun readI16(bytes: ByteArray, offset: Int): Int {
        val value = readU16(bytes, offset)
        return if (value and 0x8000 != 0) value - 0x10000 else value
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean {
        if (size < prefix.size) return false
        return prefix.indices.all { this[it] == prefix[it] }
    }
}
