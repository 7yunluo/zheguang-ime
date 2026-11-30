// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-FileCopyrightText: imewlconverter contributors
// SPDX-License-Identifier: GPL-3.0-or-later

// 格式与算法移植自 imewlconverter（GPL-3.0，https://github.com/studyzy/imewlconverter）

package dev.yunluo.zheguang.core

import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * QQ 拼音的分类词库（`.qpyd`）。
 *
 * 0x38 起是 zlib 压缩块，头部同时给出压缩长度、解压后长度与词条数。解压出来是
 * `10 字节索引 + 数据池`：索引是 `u8 拼音字节数 / u8 词字节数 / f32 标记 / i32 拼音偏移`，
 * 拼音 UTF-8 用 `'` 分隔，词面 UTF-16LE 紧跟在拼音后面。
 */
object QqQpydParser {

    /** 头部里 zlib 数据偏移。 */
    private const val DATA_OFFSET_FIELD = 0x38

    /** 头部里 zlib 数据长度。 */
    private const val DATA_LENGTH_FIELD = 0x3C

    /** 头部里解压后长度。 */
    private const val PLAIN_LENGTH_FIELD = 0x40

    /** 头部里词条数。 */
    private const val COUNT_FIELD = 0x44

    /** 索引一条的字节数。 */
    private const val INDEX_SIZE = 10

    /** 解压后最多接受这么多字节。 */
    private const val MAX_PLAIN = 128 * 1024 * 1024

    /** 最多解析多少条词。 */
    private const val MAX_ENTRIES = 400_000

    /** 解析一份 `.qpyd`；不是这种文件时返回 null。 */
    fun parseOrNull(bytes: ByteArray): List<UserWordEntry>? {
        if (bytes.size < 0x4C) return null
        val dataOffset = readI32(bytes, DATA_OFFSET_FIELD)
        val dataLength = readI32(bytes, DATA_LENGTH_FIELD)
        val plainLength = readI32(bytes, PLAIN_LENGTH_FIELD)
        val count = readI32(bytes, COUNT_FIELD)
        if (dataOffset < 0x4C || dataLength <= 0 || dataOffset + dataLength != bytes.size) return null
        if (plainLength !in INDEX_SIZE..MAX_PLAIN || count !in 1..MAX_ENTRIES) return null
        // zlib 帧头固定以 0x78 开头
        if (bytes[dataOffset].toInt() and 0xff != 0x78) return null

        val plain = inflate(bytes, dataOffset, dataLength, plainLength) ?: return null
        val entries = ArrayList<UserWordEntry>(minOf(count, 4096))
        var index = 0
        var dataStart = -1
        while (entries.size < count && index + INDEX_SIZE <= plainLength) {
            if (dataStart >= 0 && index >= dataStart) break
            val pinyinLength = plain[index].toInt() and 0xff
            val wordLength = plain[index + 1].toInt() and 0xff
            val pinyinOffset = readI32(plain, index + 6)
            if (dataStart < 0) dataStart = pinyinOffset
            index += INDEX_SIZE
            if (pinyinOffset < INDEX_SIZE || pinyinOffset + pinyinLength + wordLength > plainLength) continue
            val syllables = String(plain, pinyinOffset, pinyinLength, Charsets.UTF_8)
                .split('\'')
                .filter { it.isNotEmpty() }
            val word = String(plain, pinyinOffset + pinyinLength, wordLength, Charsets.UTF_16LE)
            if (word.isEmpty()) continue
            val pinyin = when {
                syllables.size == word.length -> syllables.joinToString(" ")
                else -> PinyinLexicon.pinyin(word)
            } ?: continue
            entries.add(UserWordEntry(word, pinyin, 1))
        }
        return entries.ifEmpty { null }
    }

    /** 按头部声明的长度解压。 */
    private fun inflate(bytes: ByteArray, offset: Int, length: Int, plainLength: Int): ByteArray? {
        val inflater = Inflater()
        try {
            inflater.setInput(bytes, offset, length)
            val output = ByteArray(plainLength)
            var written = 0
            while (written < plainLength && !inflater.finished()) {
                val count = inflater.inflate(output, written, plainLength - written)
                if (count == 0) {
                    // 需要更多输入或字典，说明数据不完整
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                }
                written += count
            }
            return if (written >= plainLength) output else null
        } catch (_: DataFormatException) {
            return null
        } finally {
            inflater.end()
        }
    }

    private fun readI32(bytes: ByteArray, offset: Int): Int {
        if (offset < 0 || offset + 3 >= bytes.size) return 0
        return (bytes[offset].toInt() and 0xff) or
            ((bytes[offset + 1].toInt() and 0xff) shl 8) or
            ((bytes[offset + 2].toInt() and 0xff) shl 16) or
            ((bytes[offset + 3].toInt() and 0xff) shl 24)
    }
}
