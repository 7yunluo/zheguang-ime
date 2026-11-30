// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class JidianMbParserTest {

    /** 拼一份最小 `.mb`：词条区在 0x1B620，一条 `编码长度 / 词面字节数 / 标志 / 编码 / 词面`。 */
    private fun buildMb(samples: List<Triple<String, String, Int>>): ByteArray {
        val head = "Freeime Dictionary".toByteArray(Charsets.US_ASCII)
        val bytes = ByteArray(0x1B620 + samples.size * 64)
        head.copyInto(bytes, 0)
        var pos = 0x1B620
        for ((word, code, flag) in samples) {
            val codeBytes = code.toByteArray(Charsets.US_ASCII)
            val wordBytes = word.toByteArray(Charsets.UTF_16LE)
            bytes[pos] = codeBytes.size.toByte()
            bytes[pos + 1] = wordBytes.size.toByte()
            bytes[pos + 2] = flag.toByte()
            pos += 3
            codeBytes.copyInto(bytes, pos)
            pos += codeBytes.size
            wordBytes.copyInto(bytes, pos)
            pos += wordBytes.size
        }
        return bytes.copyOf(pos)
    }

    @Test
    fun parsesMb() {
        val entries = JidianMbParser.parseOrNull(
            buildMb(
                listOf(
                    Triple("你好", "nihao", 0),
                    Triple("世界", "shijie", 0),
                ),
            ),
        )
        assertEquals(2, entries?.size)
        assertEquals("你好", entries?.get(0)?.word)
        assertEquals("ni hao", entries?.get(0)?.pinyin)
        assertEquals("世界", entries?.get(1)?.word)
        assertEquals("shi jie", entries?.get(1)?.pinyin)
    }

    @Test
    fun fallsBackToLexiconForShapeCodes() {
        // 五笔码切不出音节，按词面反查
        val entries = JidianMbParser.parseOrNull(buildMb(listOf(Triple("你好", "wqiy", 0))))
        assertEquals("ni hao", entries?.get(0)?.pinyin)
    }

    @Test
    fun rejectsOtherFiles() {
        assertNull(JidianMbParser.parseOrNull(ByteArray(0x1B700)))
        assertNull(JidianMbParser.parseOrNull("你好\tni hao\t1\n".toByteArray()))
    }
}
