// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ScelDictionaryTest {

    /** 拼一份最小可解析的 `.scel`：固定偏移处放名称、拼音表与词条。 */
    private fun buildScel(
        name: String,
        type: String,
        description: String,
        pinyin: List<String>,
        words: List<Pair<String, List<Int>>>,
    ): ByteArray {
        val size = 0x3000
        val bytes = ByteArray(size)
        val magic = listOf(0x40, 0x15, 0x00, 0x00, 0x44, 0x43, 0x53, 0x01, 0x01, 0x00, 0x00, 0x00)
        magic.forEachIndexed { index, value -> bytes[index] = value.toByte() }
        writeUtf16(bytes, 0x130, name)
        writeUtf16(bytes, 0x338, type)
        writeUtf16(bytes, 0x540, description)

        var offset = 0x1540
        listOf(0x9D, 0x01, 0x00, 0x00).forEach { bytes[offset++] = it.toByte() }
        pinyin.forEachIndexed { index, syllable ->
            writeU16(bytes, offset, index)
            writeUtf16(bytes, offset + 4, syllable)
            writeU16(bytes, offset + 2, (syllable.length + 1) * 2)
            offset += 4 + (syllable.length + 1) * 2
        }

        var wordOffset = 0x2628
        for ((word, keys) in words) {
            writeU16(bytes, wordOffset, 1)
            writeU16(bytes, wordOffset + 2, keys.size * 2)
            wordOffset += 4
            keys.forEach { key ->
                writeU16(bytes, wordOffset, key)
                wordOffset += 2
            }
            writeU16(bytes, wordOffset, (word.length + 1) * 2)
            writeUtf16(bytes, wordOffset + 2, word)
            wordOffset += 2 + (word.length + 1) * 2
            writeU16(bytes, wordOffset, 0)
            wordOffset += 2
        }
        return bytes
    }

    private fun writeU16(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value and 0xff).toByte()
        bytes[offset + 1] = ((value shr 8) and 0xff).toByte()
    }

    private fun writeUtf16(bytes: ByteArray, offset: Int, text: String) {
        var index = offset
        for (char in text) {
            writeU16(bytes, index, char.code)
            index += 2
        }
        writeU16(bytes, index, 0)
    }

    @Test
    fun 解析名称拼音表与词条() {
        val bytes = buildScel(
            name = "测试词库",
            type = "其他",
            description = "只有几条",
            pinyin = listOf("a", "bai", "she", "guai"),
            words = listOf(
                "阿柏蛇" to listOf(0, 1, 2),
                "阿柏怪" to listOf(0, 1, 3),
            ),
        )
        val dictionary = ScelParser.parse(bytes)
        assertEquals("测试词库", dictionary.name)
        assertEquals("其他", dictionary.type)
        assertEquals("只有几条", dictionary.description)
        assertEquals(listOf("阿柏蛇", "阿柏怪"), dictionary.entries.map { it.word })
        assertEquals(listOf("a", "bai", "she"), dictionary.entries.first().syllables)
    }

    @Test
    fun 转成词库文本是三列() {
        val bytes = buildScel("名", "类", "述", listOf("ni", "hao"), listOf("你好" to listOf(0, 1)))
        val text = ScelParser.parse(bytes).toDictionaryText(weight = 5)
        assertEquals("你好\tni hao\t5\n", text)
    }

    @Test
    fun 文件头不对时拒绝解析() {
        val junk = ByteArray(0x3000)
        assertTrue(runCatching { ScelParser.parse(junk) }.exceptionOrNull() is IllegalArgumentException)
    }
}
