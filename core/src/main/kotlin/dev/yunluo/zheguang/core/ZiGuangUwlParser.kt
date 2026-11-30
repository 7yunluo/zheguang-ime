// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-FileCopyrightText: imewlconverter contributors
// SPDX-License-Identifier: GPL-3.0-or-later

// 格式与算法移植自 imewlconverter（GPL-3.0，https://github.com/studyzy/imewlconverter）

package dev.yunluo.zheguang.core

import java.nio.charset.Charset

/**
 * 华宇紫光拼音的词库（`.uwl`）。
 *
 * 0x44 是词条总数、0x48 是段数，0xC00 起每个段固定 1024 字节；段头 16 字节里第 4 个字段是本段
 * 词条区字节数。每条词条 `b1 / b2 / u16 权重 / 每音节 2 字节 / 词面`：`b1` 的低 7 位是词面字节数
 * 加一、最高位拼进音节数的奇偶，`b2` 的低 4 位是音节数的一半减一；词面编码由 0x02 字节决定
 * （0x09 是 UTF-16LE，其余按 GB18030）。
 */
object ZiGuangUwlParser {

    /** 段区起点。 */
    private const val SEGMENT_BASE = 0xC00

    /** 每段的字节数。 */
    private const val SEGMENT_SIZE = 1024

    /** 段头里本段词条区字节数的位置。 */
    private const val SEGMENT_LENGTH_OFFSET = 12

    private const val COUNT_FIELD = 0x44

    private const val SEGMENT_COUNT_FIELD = 0x48

    private const val ENCODING_FIELD = 0x02

    /** 词面按 UTF-16LE 存的标志值。 */
    private const val ENCODING_UTF16 = 0x09

    private const val MAX_ENTRIES = 400_000

    private const val MAX_SEGMENTS = 4096

    private val INITIALS = listOf(
        "", "b", "c", "ch", "d", "f", "g", "h", "j", "k",
        "l", "m", "n", "p", "q", "r", "s", "sh", "t", "w",
        "x", "y", "z", "zh",
    )

    private val FINALS = listOf(
        "", "a", "ai", "an", "ang", "ao", "e", "ei", "en", "eng",
        "er", "i", "ia", "ian", "iang", "iao", "ie", "in", "ing", "iong",
        "iu", "o", "ong", "ou", "u", "ua", "uai", "uan", "uang", "ue",
        "ui", "un", "uo", "v",
    )

    /** 解析一份 `.uwl`；不是这种文件时返回 null。 */
    fun parseOrNull(bytes: ByteArray): List<UserWordEntry>? {
        if (bytes.size < SEGMENT_BASE + SEGMENT_SIZE) return null
        val count = readI32(bytes, COUNT_FIELD)
        val segments = readI32(bytes, SEGMENT_COUNT_FIELD)
        if (count !in 1..MAX_ENTRIES || segments !in 1..MAX_SEGMENTS) return null
        if (SEGMENT_BASE + segments * SEGMENT_SIZE > bytes.size) return null

        val charset = if (bytes[ENCODING_FIELD].toInt() and 0xff == ENCODING_UTF16) {
            Charsets.UTF_16LE
        } else {
            runCatching { Charset.forName("GB18030") }.getOrElse { Charsets.UTF_16LE }
        }

        val entries = ArrayList<UserWordEntry>(minOf(count, 4096))
        for (segment in 0 until segments) {
            if (entries.size >= MAX_ENTRIES) break
            val start = SEGMENT_BASE + segment * SEGMENT_SIZE
            val end = start + SEGMENT_SIZE
            val bodyLength = readI32(bytes, start + SEGMENT_LENGTH_OFFSET)
            if (bodyLength <= 0) continue
            var pos = start + 16
            var read = 0
            while (read < bodyLength && pos + 4 <= end) {
                val first = bytes[pos].toInt() and 0xff
                val second = bytes[pos + 1].toInt() and 0xff
                val syllables = (second and 0x0F) * 2 + (first shr 7)
                val wordLength = (first and 0x7F) - 1
                if (wordLength < 0) break
                val recordLength = 4 + wordLength + syllables * 2
                if (pos + recordLength > end) break
                val rank = readU16At(bytes, pos + 2)
                var cursor = pos + 4
                val pinyin = ArrayList<String>(syllables)
                for (index in 0 until syllables) {
                    val initialByte = bytes[cursor].toInt() and 0xff
                    val finalByte = bytes[cursor + 1].toInt() and 0xff
                    cursor += 2
                    val initial = initialByte and 0x1F
                    val final = (initialByte shr 5) + (finalByte shl 3)
                    pinyin.add(
                        if (initial < INITIALS.size && final < FINALS.size) {
                            INITIALS[initial] + FINALS[final]
                        } else {
                            ""
                        },
                    )
                }
                val word = String(bytes, cursor, wordLength, charset).trim()
                pos += recordLength
                read += recordLength
                if (word.isEmpty()) continue
                val code = when {
                    pinyin.size == word.length && pinyin.all { it.isNotEmpty() } -> pinyin.joinToString(" ")
                    else -> PinyinLexicon.pinyin(word)
                } ?: continue
                entries.add(UserWordEntry(word, code, rank.coerceIn(1, UserWords.MAX_COUNT)))
            }
        }
        return entries.ifEmpty { null }
    }

    private fun readU16At(bytes: ByteArray, offset: Int): Int {
        if (offset < 0 || offset + 1 >= bytes.size) return 1
        return (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8)
    }

    private fun readI32(bytes: ByteArray, offset: Int): Int {
        if (offset < 0 || offset + 3 >= bytes.size) return 0
        return (bytes[offset].toInt() and 0xff) or
            ((bytes[offset + 1].toInt() and 0xff) shl 8) or
            ((bytes[offset + 2].toInt() and 0xff) shl 16) or
            ((bytes[offset + 3].toInt() and 0xff) shl 24)
    }
}
