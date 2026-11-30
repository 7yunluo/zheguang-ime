// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DictionarySnifferTest {

    @Test
    fun readsBareWordList() {
        val file = DictionarySniffer.sniff("你好\tni hao\t5\n世界\tshi jie\t3\n".toByteArray(), "词表.txt")
        assertEquals("词表", file?.format)
        assertEquals(true, file?.asUserWords)
        assertEquals(2, file?.entries?.size)
    }

    @Test
    fun readsVariantText() {
        val text = "'ni'hao 你好 12\n'shi'jie 世界 3\n'jian'pan 键盘 1\n"
        val file = DictionarySniffer.sniff(text.toByteArray(), "搜狗拼音.txt")
        assertEquals("词库文本", file?.format)
        assertEquals(3, file?.entries?.size)
        assertEquals("你好", file?.entries?.first()?.word)
        assertEquals(12, file?.entries?.first()?.count)
    }

    @Test
    fun decodesGbkText() {
        val bytes = "你好\tni hao\t5\n世界\tshi jie\t3\n".toByteArray(charset("GBK"))
        val file = DictionarySniffer.sniff(bytes, "gbk.txt")
        assertEquals(2, file?.entries?.size)
    }

    @Test
    fun decodesUtf16WithBom() {
        val body = "你好\tni hao\t5\n世界\tshi jie\t3\n".toByteArray(Charsets.UTF_16LE)
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + body
        val file = DictionarySniffer.sniff(bytes, "utf16.txt")
        assertEquals(2, file?.entries?.size)
    }

    @Test
    fun readsRimeUserDbText() {
        val text = "# Rime user dictionary\nciyu\t词组\tc=2 d=1.0 t=100\n"
        val file = DictionarySniffer.sniff(text.toByteArray(), "user.txt")
        assertEquals("rime 用户词", file?.format)
        assertEquals(1, file?.entries?.size)
    }

    @Test
    fun rejectsGarbage() {
        val bytes = ByteArray(4096) { (it * 7 + 13).toByte() }
        assertNull(DictionarySniffer.sniff(bytes, "garbage.bin"))
        assertNull(DictionarySniffer.sniff(ByteArray(0), "empty.bin"))
    }
}
