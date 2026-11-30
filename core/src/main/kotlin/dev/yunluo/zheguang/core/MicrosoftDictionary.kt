// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-FileCopyrightText: imewlconverter contributors
// SPDX-License-Identifier: GPL-3.0-or-later

// 格式与算法移植自 imewlconverter（GPL-3.0，https://github.com/studyzy/imewlconverter）

package dev.yunluo.zheguang.core

/**
 * 微软拼音导出的 `.dctx` 词库。
 *
 * 正文是 XML，词条是 `DictionaryEntry` 里的 `InputString`（带声调数字的拼音）与 `OutputString`。
 */
object MsDctxParser {

    /** 判定标记：命名空间一出现就是这种文件。 */
    private const val MARKER = "microsoft.com/ime/dctx"

    private const val TAG = "(?:[\\w.-]+:)?"

    private val ENTRY = Regex("<$TAG(DictionaryEntry)>(.*?)</$TAG\\1>", RegexOption.DOT_MATCHES_ALL)

    private val INPUT = Regex("<$TAG(InputString)>(.*?)</$TAG\\1>", RegexOption.DOT_MATCHES_ALL)

    private val OUTPUT = Regex("<$TAG(OutputString)>(.*?)</$TAG\\1>", RegexOption.DOT_MATCHES_ALL)

    /** 声调数字。 */
    private val TONE = Regex("[1-5]")

    /** 最多解析多少条词。 */
    private const val MAX_ENTRIES = 400_000

    /** 解析一份 `.dctx`；不是这种文件时返回 null。 */
    fun parseOrNull(text: String): List<UserWordEntry>? {
        if (!text.contains(MARKER)) return null
        val entries = ArrayList<UserWordEntry>()
        for (match in ENTRY.findAll(text)) {
            if (entries.size >= MAX_ENTRIES) break
            val body = match.groupValues[2]
            val input = INPUT.find(body)?.groupValues?.get(2) ?: continue
            val output = OUTPUT.find(body)?.groupValues?.get(2) ?: continue
            val word = unescape(output).trim()
            if (word.isEmpty()) continue
            val syllables = TONE.replace(unescape(input), " ")
                .split(' ', '\'', '\t')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            val pinyin = when {
                syllables.size == word.length && syllables.all { it in SYLLABLES } -> syllables.joinToString(" ")
                else -> PinyinLexicon.pinyin(word)
            } ?: continue
            entries.add(UserWordEntry(word, pinyin, 1))
        }
        return entries.ifEmpty { null }
    }

    /** 解 XML 实体。 */
    private fun unescape(text: String): String = buildString(text.length) {
        var index = 0
        while (index < text.length) {
            val char = text[index]
            if (char != '&') {
                append(char)
                index += 1
                continue
            }
            val end = text.indexOf(';', index)
            if (end < 0) {
                append(char)
                index += 1
                continue
            }
            val entity = text.substring(index + 1, end)
            val decoded = when {
                entity == "amp" -> "&"
                entity == "lt" -> "<"
                entity == "gt" -> ">"
                entity == "quot" -> "\""
                entity == "apos" -> "'"
                entity.startsWith("#x") -> entity.drop(2).toIntOrNull(16)?.let { code -> code.toChar().toString() }
                entity.startsWith("#") -> entity.drop(1).toIntOrNull()?.let { code -> code.toChar().toString() }
                else -> null
            }
            if (decoded == null) {
                append(char)
                index += 1
            } else {
                append(decoded)
                index = end + 1
            }
        }
    }
}

/**
 * Win10 / Win11 微软拼音与五笔的用户自定义短语（`UserDefinedPhrase.dat`，魔数 `mschxudp`）。
 *
 * 头部给出偏移表与记录区的位置，一条短语一条记录：`u32 魔数` / `u16 词区偏移` / `u8 候选序号` /
 * `u8 0x06` / `i64 时间戳`，之后是编码（拼音用的 `'` 分隔，五笔是一串字母）与词面。
 */
object MsUdlParser {

    private val MAGIC = "mschxudp".toByteArray(Charsets.US_ASCII)

    private const val RECORD_MAGIC = 0x00100010

    /** 记录头：魔数 4 + 词区偏移 2 + 候选序号 1 + 固定 0x06 + 时间戳 8。 */
    private const val RECORD_HEADER = 16

    /** 最多解析多少条词。 */
    private const val MAX_ENTRIES = 400_000

    /** 解析一份 `mschxudp`；不是这种文件时返回 null。 */
    fun parseOrNull(bytes: ByteArray): List<UserWordEntry>? {
        if (bytes.size < 0x40 || !bytes.startsWith(MAGIC)) return null
        val offsetStart = readI32(bytes, 0x10)
        val phraseStart = readI32(bytes, 0x14)
        val phraseEnd = readI32(bytes, 0x18)
        val count = readI32(bytes, 0x1C)
        if (count !in 0..MAX_ENTRIES) return null
        if (offsetStart < 0x40 || phraseStart < offsetStart + 4 * count) return null
        if (phraseEnd < phraseStart || phraseEnd > bytes.size) return null

        val offsets = IntArray(count + 1)
        for (index in 0 until count) offsets[index] = readI32(bytes, offsetStart + 4 * index)
        offsets[count] = phraseEnd - phraseStart

        val entries = ArrayList<UserWordEntry>(count)
        for (index in 0 until count) {
            val start = phraseStart + offsets[index]
            val next = phraseStart + offsets[index + 1]
            if (start < 0 || next > bytes.size || next - start < RECORD_HEADER + 4) continue
            if (readI32(bytes, start) != RECORD_MAGIC) continue
            val wordOffset = readU16(bytes, start + 4)
            val codeLength = wordOffset - RECORD_HEADER - 2
            if (codeLength <= 0 || start + RECORD_HEADER + codeLength + 2 > bytes.size) continue
            val code = readUtf16(bytes, start + RECORD_HEADER, codeLength)
            val wordStart = start + RECORD_HEADER + codeLength + 2
            val wordLength = next - wordStart - 2
            if (wordLength <= 0) continue
            val word = readUtf16(bytes, wordStart, wordLength)
            if (word.isEmpty()) continue
            val segments = code.split('\'').filter { it.isNotEmpty() }
            val pinyin = when {
                segments.size == word.length && segments.all { it in SYLLABLES } -> segments.joinToString(" ")
                else -> PinyinLexicon.pinyin(word)
            } ?: continue
            val candidate = readU8(bytes, start + 6).coerceAtLeast(1)
            entries.add(UserWordEntry(word, pinyin, candidate))
        }
        return entries.ifEmpty { null }
    }

    private fun readU8(bytes: ByteArray, offset: Int): Int =
        if (offset in bytes.indices) bytes[offset].toInt() and 0xff else 0

    private fun readU16(bytes: ByteArray, offset: Int): Int =
        readU8(bytes, offset) or (readU8(bytes, offset + 1) shl 8)

    private fun readI32(bytes: ByteArray, offset: Int): Int =
        readU8(bytes, offset) or (readU8(bytes, offset + 1) shl 8) or
            (readU8(bytes, offset + 2) shl 16) or (readU8(bytes, offset + 3) shl 24)

    private fun readUtf16(bytes: ByteArray, offset: Int, length: Int): String {
        val builder = StringBuilder(length / 2)
        var index = offset
        val end = minOf(offset + length, bytes.size)
        while (index + 1 < end) {
            val value = readU16(bytes, index)
            if (value == 0) break
            builder.append(value.toChar())
            index += 2
        }
        return builder.toString()
    }
}

/**
 * Win10 / Win11 微软拼音的自学习词库（`ChsPinyinUDL.dat`，魔数 `55 AA 88 81`）。
 *
 * 0x2400 起是定长 60 字节的记录：`+10` 是词长，`+12` 是 UTF-16 词面，之后每字一个 u16 音节下标。
 */
object MsSelfStudyParser {

    private val MAGIC = byteArrayOf(
        0x55, 0xAA.toByte(), 0x88.toByte(), 0x81.toByte(),
        0x02, 0x00, 0x60, 0x00,
        0x55, 0xAA.toByte(), 0x55, 0xAA.toByte(),
    )

    /** 词条区起点。 */
    private const val WORD_BASE = 0x2400

    /** 一条记录的字节数。 */
    private const val ENTRY_SIZE = 60

    /** 一条记录最多容纳的字数。 */
    private const val MAX_WORD = 12

    /** 最多解析多少条词。 */
    private const val MAX_ENTRIES = 400_000

    /** 解析一份自学习词库；不是这种文件时返回 null。 */
    fun parseOrNull(bytes: ByteArray): List<UserWordEntry>? {
        if (bytes.size < WORD_BASE || !bytes.startsWith(MAGIC)) return null
        val count = readI32(bytes, 12)
        if (count !in 0..MAX_ENTRIES) return null

        val entries = ArrayList<UserWordEntry>(minOf(count, 4096))
        for (index in 0 until count) {
            val start = WORD_BASE + index * ENTRY_SIZE
            if (start + ENTRY_SIZE > bytes.size) break
            val length = bytes[start + 10].toInt() and 0xff
            if (length <= 0 || length > MAX_WORD) continue
            val wordStart = start + 12
            if (wordStart + length * 2 > bytes.size) break
            val word = buildString(length) {
                for (offset in 0 until length) {
                    val value = readU16(bytes, wordStart + offset * 2)
                    append(value.toChar())
                }
            }
            if (word.isEmpty()) continue
            val syllables = ArrayList<String>(length)
            for (offset in 0 until length) {
                val at = wordStart + length * 2 + offset * 2
                if (at + 1 >= bytes.size) break
                val id = readU16(bytes, at)
                if (id < Syllables.INDEXED.size) syllables.add(Syllables.INDEXED[id])
            }
            val pinyin = when {
                syllables.size == word.length -> syllables.joinToString(" ")
                else -> PinyinLexicon.pinyin(word)
            } ?: continue
            entries.add(UserWordEntry(word, pinyin, 1))
        }
        return entries.ifEmpty { null }
    }

    private fun readU16(bytes: ByteArray, offset: Int): Int {
        if (offset < 0 || offset + 1 >= bytes.size) return 0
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

/** 合法音节集合，判断一段编码到底是不是拼音。 */
private val SYLLABLES: Set<String> = Syllables.INDEXED.toHashSet()

private fun ByteArray.startsWith(prefix: ByteArray): Boolean {
    if (size < prefix.size) return false
    return prefix.indices.all { this[it] == prefix[it] }
}
