// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MicrosoftDictionaryTest {

    @Test
    fun parsesDctxXml() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <ns1:Dictionary xmlns:ns1="http://www.microsoft.com/ime/dctx"><ns1:DictionaryHeader>
            <ns1:ShortName>测试</ns1:ShortName></ns1:DictionaryHeader>
            <ns1:DictionaryEntry>
            <ns1:InputString>ni3 hao3</ns1:InputString>
            <ns1:OutputString>你好</ns1:OutputString>
            <ns1:Exist>1</ns1:Exist>
            </ns1:DictionaryEntry>
            <ns1:DictionaryEntry>
            <ns1:InputString>shi4 jie4</ns1:InputString>
            <ns1:OutputString>世界</ns1:OutputString>
            <ns1:Exist>1</ns1:Exist>
            </ns1:DictionaryEntry>
            </ns1:Dictionary>
        """.trimIndent()
        val entries = MsDctxParser.parseOrNull(xml)
        assertEquals(2, entries?.size)
        assertEquals("你好", entries?.get(0)?.word)
        assertEquals("ni hao", entries?.get(0)?.pinyin)
        assertEquals("世界", entries?.get(1)?.word)
        assertNull(MsDctxParser.parseOrNull("你好\tni hao\t1"))
    }

    /** 拼一份最小的 `mschxudp`：两条短语，编码用 `'` 分隔。 */
    private fun buildUdl(samples: List<Pair<String, String>>): ByteArray {
        val buf = ByteArray(4096)
        var pos = 0
        fun putU32(value: Int) {
            for (index in 0 until 4) buf[pos + index] = (value ushr (8 * index)).toByte()
            pos += 4
        }
        fun patchU32(at: Int, value: Int) {
            for (index in 0 until 4) buf[at + index] = (value ushr (8 * index)).toByte()
        }
        fun patchU16(at: Int, value: Int) {
            buf[at] = value.toByte()
            buf[at + 1] = (value shr 8).toByte()
        }

        "mschxudp".forEach { buf[pos++] = it.code.toByte() }
        pos = 0x10
        putU32(0x40)
        putU32(0)
        putU32(0)
        putU32(samples.size)
        val phraseStart = 0x40 + 4 * samples.size
        patchU32(0x14, phraseStart)
        pos = 0x40
        val body = ByteArray(4096)
        var cursor = 0
        val offsets = samples.map { (code, word) ->
            val offset = cursor
            for (index in 0 until 4) body[cursor + index] = if (index == 0 || index == 2) 0x10 else 0
            cursor += 4
            val codeBytes = code.toByteArray(Charsets.UTF_16LE)
            patchU16At(body, cursor, 16 + codeBytes.size + 2)
            cursor += 2
            body[cursor++] = 1
            body[cursor++] = 0x06
            cursor += 8
            codeBytes.copyInto(body, cursor)
            cursor += codeBytes.size
            cursor += 2
            word.toByteArray(Charsets.UTF_16LE).copyInto(body, cursor)
            cursor += word.length * 2
            cursor += 2
            offset
        }
        offsets.forEachIndexed { index, offset -> patchU32(0x40 + 4 * index, offset) }
        body.copyInto(buf, phraseStart, 0, cursor)
        patchU32(0x18, phraseStart + cursor)
        return buf.copyOf(phraseStart + cursor)
    }

    private fun patchU16At(bytes: ByteArray, at: Int, value: Int) {
        bytes[at] = value.toByte()
        bytes[at + 1] = (value shr 8).toByte()
    }

    @Test
    fun parsesUserDefinedPhrase() {
        val bytes = buildUdl(listOf("ni'hao" to "你好", "shi'jie" to "世界"))
        val entries = MsUdlParser.parseOrNull(bytes)
        assertEquals(2, entries?.size)
        assertEquals("你好", entries?.get(0)?.word)
        assertEquals("ni hao", entries?.get(0)?.pinyin)
        assertEquals("世界", entries?.get(1)?.word)
        assertNull(MsUdlParser.parseOrNull(ByteArray(128)))
    }

    /** 拼一份最小的自学习词库：记录从 0x2400 起，每字一个音节下标。 */
    private fun buildSelfStudy(samples: List<Pair<String, List<String>>>): ByteArray {
        val buf = ByteArray(0x2400 + samples.size * 60)
        val magic = intArrayOf(0x55, 0xAA, 0x88, 0x81, 0x02, 0x00, 0x60, 0x00, 0x55, 0xAA, 0x55, 0xAA)
        magic.forEachIndexed { index, value -> buf[index] = value.toByte() }
        for (index in 0 until 4) buf[12 + index] = ((samples.size ushr (8 * index)) and 0xff).toByte()
        samples.forEachIndexed { index, (word, syllables) ->
            val start = 0x2400 + index * 60
            buf[start + 10] = word.length.toByte()
            word.forEachIndexed { offset, char ->
                buf[start + 12 + offset * 2] = char.code.toByte()
                buf[start + 12 + offset * 2 + 1] = (char.code shr 8).toByte()
            }
            syllables.forEachIndexed { offset, syllable ->
                val id = Syllables.INDEXED.indexOf(syllable)
                require(id >= 0) { "未知音节 $syllable" }
                val at = start + 12 + word.length * 2 + offset * 2
                buf[at] = id.toByte()
                buf[at + 1] = (id shr 8).toByte()
            }
        }
        return buf
    }

    @Test
    fun parsesSelfStudy() {
        val bytes = buildSelfStudy(
            listOf(
                "深蓝词库" to listOf("shen", "lan", "ci", "ku"),
                "曾举国" to listOf("zeng", "ju", "guo"),
            ),
        )
        val entries = MsSelfStudyParser.parseOrNull(bytes)
        assertEquals(2, entries?.size)
        assertEquals("深蓝词库", entries?.get(0)?.word)
        assertEquals("shen lan ci ku", entries?.get(0)?.pinyin)
        assertEquals("曾举国", entries?.get(1)?.word)
        assertNull(MsSelfStudyParser.parseOrNull(ByteArray(0x2400)))
    }
}
