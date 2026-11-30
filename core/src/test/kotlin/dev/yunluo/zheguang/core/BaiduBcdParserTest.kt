// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BaiduBcdParserTest {

    /** 拼一份最小 `.bcd`：词条区在 0x350，每字一对声母 / 韵母下标。 */
    private fun buildBcd(entries: List<Pair<String, List<Pair<Int, Int>>>>): ByteArray {
        val body = ByteArray(0x350 + entries.size * 64 + 64)
        "biptbdsw".forEachIndexed { index, char -> body[index] = char.code.toByte() }
        var pos = 0x350
        for ((word, codes) in entries) {
            body[pos] = codes.size.toByte()
            body[pos + 1] = 0
            pos += 4
            for ((initial, final) in codes) {
                body[pos] = initial.toByte()
                body[pos + 1] = final.toByte()
                pos += 2
            }
            for (char in word) {
                body[pos] = char.code.toByte()
                body[pos + 1] = (char.code shr 8).toByte()
                pos += 2
            }
        }
        // 头部记词条区长度（旧版头部没有 0x60 的结束偏移）
        val length = pos - 0x350
        for (index in 0 until 4) body[0x44 + index] = (length ushr (8 * index)).toByte()
        return body.copyOf(pos)
    }

    /** 改掉头部里某个 u32。 */
    private fun ByteArray.patchU32(at: Int, value: Int): ByteArray = copyOf().also { bytes ->
        for (index in 0 until 4) bytes[at + index] = (value ushr (8 * index)).toByte()
    }

    @Test
    fun parsesBcd() {
        // n=11 i=29 / h=5 ao=13 / sh=18 j=7 ie=18
        val bytes = buildBcd(
            listOf(
                "你好" to listOf(11 to 29, 5 to 13),
                "世界" to listOf(18 to 29, 7 to 18),
            ),
        )
        val entries = BaiduBcdParser.parseOrNull(bytes)
        assertEquals(2, entries?.size)
        assertEquals("你好", entries?.get(0)?.word)
        assertEquals("ni hao", entries?.get(0)?.pinyin)
        assertEquals("世界", entries?.get(1)?.word)
        assertEquals("shi jie", entries?.get(1)?.pinyin)
    }

    @Test
    fun stopsAtDeclaredEnd() {
        val bytes = buildBcd(
            listOf(
                "你好" to listOf(11 to 29, 5 to 13),
                "世界" to listOf(18 to 29, 7 to 18),
            ),
        )
        // 只盖到第一条记录（4 + 4 * 2 字节）
        val entries = BaiduBcdParser.parseOrNull(bytes.patchU32(0x60, 0x350 + 12))
        assertEquals(1, entries?.size)
        assertEquals("你好", entries?.get(0)?.word)
    }

    @Test
    fun rejectsOtherFiles() {
        assertNull(BaiduBcdParser.parseOrNull(ByteArray(0x400)))
        assertNull(BaiduBcdParser.parseOrNull("你好\tni hao\t1\n".toByteArray()))
    }
}
