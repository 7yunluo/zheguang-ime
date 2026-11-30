// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GboardParserTest {

    /**
     * 拼一份最小 Gboard 词典：一条词，`DA-TRIE` 里放两条链（词面 UTF-8 与拼音 PUA），
     * 词条行指向两条链的末端。
     */
    private fun buildGboard(word: String, pinyin: ByteArray, rank: Int): ByteArray {
        val nodeCount = 512
        val bases = IntArray(nodeCount)
        val checks = IntArray(nodeCount)
        var free = 300

        fun addChain(path: ByteArray): Int {
            var node = 1
            for (byte in path) {
                val char = byte.toInt() and 0xff
                val child = if (node == 1) 10 + char else free++
                if (node == 1) bases[1] = 10 else bases[node] = child - char
                checks[child] = node
                node = child
            }
            return node
        }

        val valNode = addChain(word.toByteArray(Charsets.UTF_8))
        val keyNode = addChain(pinyin)

        val out = ByteArray(0x2000)
        var pos = 0
        fun put(bytes: ByteArray) {
            bytes.copyInto(out, pos)
            pos += bytes.size
        }
        fun putU32(value: Int) {
            for (index in 0 until 4) out[pos + index] = (value ushr (8 * index)).toByte()
            pos += 4
        }
        fun patchU32(at: Int, value: Int) {
            for (index in 0 until 4) out[at + index] = (value ushr (8 * index)).toByte()
        }

        out[0] = 0x96.toByte()
        out[1] = 0xA4.toByte()
        out[2] = 0xCB.toByte()
        out[3] = 0xA7.toByte()
        pos = 0x60
        put("DA-TRIE\u0000".toByteArray(Charsets.US_ASCII))
        putU32(0)
        putU32(0)
        val structure = pos
        putU32(0)
        putU32(0)
        putU32(1)
        putU32(nodeCount)
        pos = structure + 536
        for (index in 0 until nodeCount) {
            patchU32(pos + index * 8, bases[index])
            patchU32(pos + index * 8 + 4, checks[index])
        }
        pos = structure + 536 + nodeCount * 8

        put("FixedPhraseTable".toByteArray(Charsets.US_ASCII))
        putU32(0)
        putU32(1)
        putU32(6)
        pos += 6

        val pTable = pos
        put("P-TABLE\u0000".toByteArray(Charsets.US_ASCII))
        putU32(0)
        putU32(0)
        putU32(0)
        val slotCountAt = pTable + 20
        patchU32(slotCountAt, 1)
        patchU32(slotCountAt + 4, pTable + 28)

        pos = slotCountAt + 8
        put("FixedPhraseTable".toByteArray(Charsets.US_ASCII))
        putU32(0)
        putU32(1)
        putU32(14)
        val rows = pos
        patchU32(rows, keyNode)
        patchU32(rows + 4, valNode)
        patchU32(rows + 8, (0xC0 shl 24) or rank)
        out[rows + 12] = 0
        out[rows + 13] = 0
        pos = rows + 14
        return out.copyOf(pos)
    }

    @Test
    fun parsesGboardDict() {
        // ni = 0x8D 0x9D，hao = 0x88 0x89
        val pinyin = byteArrayOf(0xEE.toByte(), 0x8D.toByte(), 0x9D.toByte(), 0xEE.toByte(), 0x88.toByte(), 0x89.toByte())
        val entries = GboardParser.parseOrNull(buildGboard("你好", pinyin, 3))
        assertEquals(1, entries?.size)
        assertEquals("你好", entries?.get(0)?.word)
        assertEquals("ni hao", entries?.get(0)?.pinyin)
        assertEquals(3, entries?.get(0)?.count)
    }

    @Test
    fun rejectsOtherFiles() {
        assertNull(GboardParser.parseOrNull(ByteArray(0x800)))
        assertNull(GboardParser.parseOrNull("你好\tni hao\t1\n".toByteArray()))
    }
}
