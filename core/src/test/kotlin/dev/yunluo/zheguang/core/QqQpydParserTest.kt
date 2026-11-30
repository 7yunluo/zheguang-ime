// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class QqQpydParserTest {

    /** 拼一份最小 `.qpyd`：10 字节索引 + 数据池，整块 zlib 压缩后接在 0x4C。 */
    private fun buildQpyd(samples: List<Pair<String, String>>): ByteArray {
        val total = ByteArrayOutputStream()
        var offset = samples.size * 10
        for ((word, pinyin) in samples) {
            total.write(pinyin.toByteArray(Charsets.UTF_8))
            total.write(word.toByteArray(Charsets.UTF_16LE))
            offset += pinyin.toByteArray(Charsets.UTF_8).size + word.toByteArray(Charsets.UTF_16LE).size
        }
        val pool = total.toByteArray()

        val index = ByteArrayOutputStream()
        var cursor = samples.size * 10
        for ((word, pinyin) in samples) {
            val code = pinyin.toByteArray(Charsets.UTF_8)
            val text = word.toByteArray(Charsets.UTF_16LE)
            index.write(code.size)
            index.write(text.size)
            index.write(ByteArray(4))
            for (i in 0 until 4) index.write((cursor ushr (8 * i)) and 0xff)
            cursor += code.size + text.size
        }
        val plain = index.toByteArray() + pool

        val deflater = Deflater()
        deflater.setInput(plain)
        deflater.finish()
        val compressed = ByteArray(plain.size * 2 + 64)
        val compressedSize = deflater.deflate(compressed)
        deflater.end()

        val dataOffset = 0x4C
        val out = ByteArray(dataOffset + compressedSize)
        compressed.copyInto(out, dataOffset, 0, compressedSize)
        fun putU32(at: Int, value: Int) {
            for (i in 0 until 4) out[at + i] = (value ushr (8 * i)).toByte()
        }
        putU32(0x38, dataOffset)
        putU32(0x3C, compressedSize)
        putU32(0x40, plain.size)
        putU32(0x44, samples.size)
        return out
    }

    @Test
    fun parsesQpyd() {
        val bytes = buildQpyd(listOf("你好" to "ni'hao", "世界" to "shi'jie"))
        val entries = QqQpydParser.parseOrNull(bytes)
        assertEquals(2, entries?.size)
        assertEquals("你好", entries?.get(0)?.word)
        assertEquals("ni hao", entries?.get(0)?.pinyin)
        assertEquals("世界", entries?.get(1)?.word)
    }

    @Test
    fun rejectsOtherFiles() {
        assertNull(QqQpydParser.parseOrNull(ByteArray(128)))
        assertNull(QqQpydParser.parseOrNull("你好\tni hao\t1\n".toByteArray()))
    }
}
