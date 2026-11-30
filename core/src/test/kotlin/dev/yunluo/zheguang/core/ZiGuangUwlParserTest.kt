// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ZiGuangUwlParserTest {

    /** 拼一份最小 `.uwl`：一段 1024 字节，词条区从段头之后开始。 */
    private fun buildUwl(samples: List<Pair<String, List<Pair<Int, Int>>>>): ByteArray {
        val bytes = ByteArray(0xC00 + 1024)
        bytes[0x02] = 0x09
        fun putI32(at: Int, value: Int) {
            for (index in 0 until 4) bytes[at + index] = (value ushr (8 * index)).toByte()
        }
        putI32(0x44, samples.size)
        putI32(0x48, 1)

        var pos = 0xC00 + 16
        for ((word, codes) in samples) {
            val wordBytes = word.toByteArray(Charsets.UTF_16LE)
            val syllables = codes.size
            val first = (wordBytes.size + 1) or ((syllables and 1) shl 7)
            val second = syllables shr 1
            bytes[pos] = first.toByte()
            bytes[pos + 1] = second.toByte()
            bytes[pos + 2] = 0x01
            bytes[pos + 3] = 0x00
            pos += 4
            for ((initial, final) in codes) {
                bytes[pos] = ((initial and 0x1F) or ((final and 0x07) shl 5)).toByte()
                bytes[pos + 1] = (final shr 3).toByte()
                pos += 2
            }
            wordBytes.copyInto(bytes, pos)
            pos += wordBytes.size
        }
        putI32(0xC00 + 12, pos - (0xC00 + 16))
        return bytes
    }

    @Test
    fun parsesUwl() {
        // n=12 i=11 / h=7 ao=5
        val bytes = buildUwl(
            listOf(
                "你好" to listOf(12 to 11, 7 to 5),
                "爱建股份" to listOf(0 to 2, 8 to 13, 6 to 24, 5 to 8),
            ),
        )
        val entries = ZiGuangUwlParser.parseOrNull(bytes)
        assertEquals(2, entries?.size)
        assertEquals("你好", entries?.get(0)?.word)
        assertEquals("ni hao", entries?.get(0)?.pinyin)
        assertEquals("爱建股份", entries?.get(1)?.word)
        assertEquals("ai jian gu fen", entries?.get(1)?.pinyin)
    }

    @Test
    fun rejectsOtherFiles() {
        assertNull(ZiGuangUwlParser.parseOrNull(ByteArray(0x1000)))
        assertNull(ZiGuangUwlParser.parseOrNull("你好\tni hao\t1\n".toByteArray()))
    }
}
