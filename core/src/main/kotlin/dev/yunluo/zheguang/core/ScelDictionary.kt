// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/** 搜狗细胞词库（`.scel`）解析出来的内容。 */
data class ScelDictionary(
    val name: String,
    val type: String,
    val description: String,
    val entries: List<ScelEntry>,
) {

    /** 转成词库文本：`词<TAB>音节 音节<TAB>次数`。 */
    fun toDictionaryText(weight: Int = 1): String = buildString {
        for (entry in entries) {
            if (entry.word.isEmpty() || entry.syllables.isEmpty()) continue
            append(entry.word).append('\t')
                .append(entry.syllables.joinToString(" ")).append('\t')
                .append(weight).append('\n')
        }
    }
}

/** 一条词：词面与它的音节。 */
data class ScelEntry(val word: String, val syllables: List<String>)

/**
 * 搜狗细胞词库解析。
 *
 * 文件布局固定：12 字节文件头、0x130 起的名称/类型/描述（UTF-16LE）、0x1540 起的拼音表、
 * 0x2628 起的词条区；词条里的拼音是拼音表的下标。
 */
object ScelParser {

    /** 文件头：`40 15 00 00` + 两字节应用标识 + `53 01 01 00 00 00`；QQ 的 `.qcel` 只有中间两字节不同。 */
    private val MAGIC_HEAD = listOf(0x40, 0x15, 0x00, 0x00)

    private val MAGIC_TAIL = listOf(0x53, 0x01, 0x01, 0x00, 0x00, 0x00)
    private val PINYIN_MAGIC = listOf(0x9D, 0x01, 0x00, 0x00)

    private const val OFFSET_NAME = 0x130
    private const val OFFSET_TYPE = 0x338
    private const val OFFSET_DESCRIPTION = 0x540
    private const val OFFSET_PINYIN = 0x1540
    private const val OFFSET_WORDS = 0x2628

    /** 最多解析多少条词，防止异常文件把内存吃满。 */
    private const val MAX_ENTRIES = 400_000

    /** 解析一份 `.scel`；结构不符时返回 null。 */
    fun parseOrNull(bytes: ByteArray): ScelDictionary? = runCatching { parse(bytes) }.getOrNull()

    /** 解析一份 `.scel`；文件头不对或结构性错误时抛 [IllegalArgumentException]。 */
    fun parse(bytes: ByteArray): ScelDictionary {        require(bytes.size > OFFSET_WORDS) { "文件太小，不是细胞词库" }
        require(MAGIC_HEAD.indices.all { bytes[it].toInt() and 0xff == MAGIC_HEAD[it] }) { "文件头不对，不是细胞词库" }
        require(MAGIC_TAIL.indices.all { bytes[6 + it].toInt() and 0xff == MAGIC_TAIL[it] }) { "文件头不对，不是细胞词库" }
        require(PINYIN_MAGIC.indices.all { bytes[OFFSET_PINYIN + it].toInt() and 0xff == PINYIN_MAGIC[it] }) {
            "拼音表偏移不对"
        }

        val pinyins = readPinyinTable(bytes)
        val entries = readEntries(bytes, pinyins)
        return ScelDictionary(
            name = readText(bytes, OFFSET_NAME, OFFSET_TYPE),
            type = readText(bytes, OFFSET_TYPE, OFFSET_DESCRIPTION),
            description = readText(bytes, OFFSET_DESCRIPTION, OFFSET_PINYIN),
            entries = entries,
        )
    }

    /** 拼音表：下标到音节。 */
    private fun readPinyinTable(bytes: ByteArray): Map<Int, String> {
        val table = HashMap<Int, String>()
        var offset = OFFSET_PINYIN + PINYIN_MAGIC.size
        while (offset + 4 <= OFFSET_WORDS) {
            val index = readU16(bytes, offset)
            val length = readU16(bytes, offset + 2)
            offset += 4
            if (length <= 0 || offset + length > OFFSET_WORDS) break
            table[index] = readUtf16(bytes, offset, length)
            offset += length
        }
        return table
    }

    /** 词条区：同音词一组，组里每个词共用同一串音节。 */
    private fun readEntries(bytes: ByteArray, pinyins: Map<Int, String>): List<ScelEntry> {
        val entries = ArrayList<ScelEntry>()
        var offset = OFFSET_WORDS
        while (offset + 4 <= bytes.size && entries.size < MAX_ENTRIES) {
            val same = readU16(bytes, offset)
            val pinyinBytes = readU16(bytes, offset + 2)
            offset += 4
            if (pinyinBytes % 2 != 0 || offset + pinyinBytes > bytes.size) break
            val syllables = ArrayList<String>(pinyinBytes / 2)
            for (index in 0 until pinyinBytes / 2) {
                val key = readU16(bytes, offset + index * 2)
                // 表外序号是拉丁字母（QQ 词库里 `阿卡塔riv外观` 这种）
                val syllable = pinyins[key] ?: latinOf(key, pinyins.size)
                if (syllable != null) syllables.add(syllable)
            }
            offset += pinyinBytes

            for (index in 0 until same) {
                if (offset + 2 > bytes.size || entries.size >= MAX_ENTRIES) break
                val wordBytes = readU16(bytes, offset)
                offset += 2
                if (wordBytes <= 0 || offset + wordBytes > bytes.size) break
                val word = readUtf16(bytes, offset, wordBytes)
                offset += wordBytes
                if (offset + 2 > bytes.size) break
                val extensionBytes = readU16(bytes, offset)
                offset += 2
                if (extensionBytes > 0) {
                    if (offset + extensionBytes > bytes.size) break
                    offset += extensionBytes
                }
                if (word.isNotEmpty() && syllables.isNotEmpty()) {
                    entries.add(ScelEntry(word, syllables.toList()))
                }
            }
        }
        return entries
    }

    /** 表外序号回退成单个拉丁字母。 */
    private fun latinOf(key: Int, tableSize: Int): String? {
        val letter = key - tableSize + 'a'.code
        return if (letter in 'a'.code..'z'.code) letter.toChar().toString() else null
    }

    /** 区间里的 UTF-16LE 文本，遇到 0x0000 结束。 */
    private fun readText(bytes: ByteArray, from: Int, to: Int): String {
        val end = minOf(to, bytes.size)
        if (from >= end) return ""
        return readUtf16(bytes, from, end - from)
    }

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

    private fun readU16(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8)
}
