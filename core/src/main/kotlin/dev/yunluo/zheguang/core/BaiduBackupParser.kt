// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-FileCopyrightText: imewlconverter contributors
// SPDX-License-Identifier: GPL-3.0-or-later

// 格式与算法移植自 imewlconverter（GPL-3.0，https://github.com/studyzy/imewlconverter）

package dev.yunluo.zheguang.core

/**
 * 百度拼音（手机与 Mac 版）备份文件解析。
 *
 * 正文逐行存放自定义 base64 文本，每行解出来是一行 UTF-16LE 明文；`<cnword>` 之后是中文词条，
 * 行格式 `词(拼音|拼音) 次数 …`，遇到 `<enword>` / `<sysusrword>` 结束。
 */
object BaiduBackupParser {

    /** 每行还原时用的异或掩码。 */
    private const val MASK = 0x2D382324

    /** 自定义 base64 字母表。 */
    private const val ALPHABET = "qogjOuCRNkfil5p4SQ3LAmxGKZTdesvB6z_YPahMI9t80rJyHW1DEwFbc7nUVX2-"

    /** 字母表反查表，不是表里的字节记 -1。 */
    private val DECODE: IntArray = IntArray(256) { -1 }.also { table ->
        ALPHABET.forEachIndexed { index, char -> table[char.code] = index }
    }

    /** 词条行的 `词(拼音)` 部分。 */
    private val ENTRY = Regex("([^(]+)\\(([^)]+)\\)")

    /** 最多解析多少条词。 */
    private const val MAX_ENTRIES = 400_000

    /** 文件是否像百度拼音备份：UTF-16LE BOM 加 `<cnword>` 段。 */
    fun looksLike(bytes: ByteArray): Boolean = parseOrNull(bytes) != null

    /** 解析一份备份；结构不符时返回 null。 */
    fun parseOrNull(bytes: ByteArray): List<UserWordEntry>? {
        if (bytes.size < 16) return null
        if (bytes[0] != 0xFF.toByte() || bytes[1] != 0xFE.toByte()) return null
        val entries = ArrayList<UserWordEntry>()
        var inWords = false
        var found = false
        for (raw in readLines(bytes)) {
            val line = raw.trim()
            when (line) {
                "<cnword>" -> {
                    inWords = true
                    found = true
                }
                "<enword>", "<sysusrword>" -> if (inWords) return entries.ifEmpty { null }
            }
            if (!inWords) continue
            if (entries.size >= MAX_ENTRIES) break
            val match = ENTRY.find(line) ?: continue
            val word = match.groupValues[1].trim()
            if (word.isEmpty()) continue
            val syllables = match.groupValues[2].split('|').map { it.trim() }.filter { it.isNotEmpty() }
            if (syllables.isEmpty()) continue
            val count = line.split(' ').getOrNull(1)?.toIntOrNull()?.coerceIn(1, UserWords.MAX_COUNT) ?: 1
            entries.add(UserWordEntry(word, syllables.joinToString(" "), count))
        }
        return if (found) entries.ifEmpty { null } else null
    }

    /** 逐行解出明文。 */
    private fun readLines(bytes: ByteArray): Sequence<String> = sequence {
        var pos = 2
        while (pos + 1 < bytes.size) {
            val start = pos
            while (pos + 1 < bytes.size) {
                if (bytes[pos] == 0x0A.toByte() && bytes[pos + 1] == 0.toByte()) break
                pos += 2
            }
            val end = pos
            pos += 2
            if (end <= start) continue
            val line = decodeLine(bytes, start, end) ?: continue
            yield(line)
        }
    }

    /** 还原一行：反查字母表、拆 base64、异或掩码、循环左移三位。 */
    private fun decodeLine(bytes: ByteArray, start: Int, end: Int): String? {
        val length = end - start
        if (length < 2 || length % 4 != 2) return null
        val remainder = (bytes[end - 2].toInt() and 0xff) - 'A'.code
        if (remainder !in 0..2 || bytes[end - 1] != 0.toByte()) return null

        val mapped = ByteArray(length - 2)
        for (index in mapped.indices) {
            val value = DECODE[bytes[start + index].toInt() and 0xff]
            if (value < 0) return null
            mapped[index] = value.toByte()
        }

        val plain = ByteArray(mapped.size / 4 * 3)
        for (index in 0 until mapped.size / 4) {
            val high = mapped[index * 4 + 3].toInt() and 0xff
            plain[index * 3] = ((mapped[index * 4].toInt() and 0xff) or ((high and 0b110000) shl 2)).toByte()
            plain[index * 3 + 1] = ((mapped[index * 4 + 1].toInt() and 0xff) or ((high and 0b1100) shl 4)).toByte()
            plain[index * 3 + 2] = ((mapped[index * 4 + 2].toInt() and 0xff) or ((high and 0b11) shl 6)).toByte()
        }

        var size = plain.size
        if (remainder > 0) {
            repeat(3 - remainder) {
                if (size == 0 || plain[size - 1] != 0.toByte()) return null
                size -= 1
            }
        }

        var offset = 0
        while (offset < size) {
            val chunk = minOf(4, size - offset)
            var value = 0
            for (index in 0 until chunk) value = value or ((plain[offset + index].toInt() and 0xff) shl (8 * index))
            value = MASK xor value
            // 末尾不足四个字节的块只异或不旋转
            if (chunk == 4) value = (value shl 3) or (value ushr 29)
            for (index in 0 until chunk) plain[offset + index] = ((value ushr (8 * index)) and 0xff).toByte()
            offset += 4
        }

        val builder = StringBuilder(size / 2)
        var index = 0
        while (index + 1 < size) {
            builder.append((((plain[index].toInt() and 0xff) or ((plain[index + 1].toInt() and 0xff) shl 8))).toChar())
            index += 2
        }
        return builder.toString()
    }
}
