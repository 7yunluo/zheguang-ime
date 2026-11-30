// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UserWordsTest {

    @Test
    fun `解析本应用词表`() {
        val entries = UserWords.parse("晢珖\tzhe guang\t7\n\n# 注释\n测试\tce shi\t3\n")
        assertEquals(2, entries.size)
        assertEquals("晢珖", entries[0].word)
        assertEquals("zhe guang", entries[0].pinyin)
        assertEquals(7, entries[0].count)
    }

    @Test
    fun `繁体写法解析成简体并与简体条目合并`() {
        val entries = UserWords.parse("電腦\tdian nao\t2\n电脑\tdian nao\t5\n")
        assertEquals(1, entries.size)
        assertEquals("电脑", entries[0].word)
        assertEquals(5, entries[0].count)
    }

    @Test
    fun `解析 THUOCL CSV`() {
        val text = """
            simp_word,trad_word,freq,pinyin
            字符串,字符串,395499,zi fu chuan
            初始化,初始化,372767,chu shi hua
        """.trimIndent()
        val entries = UserWords.parseAuto(text)
        assertEquals(2, entries.size)
        assertEquals("字符串", entries[0].word)
        assertEquals("zi fu chuan", entries[0].pinyin)
        assertEquals(395499, entries[0].count)
    }

    @Test
    fun `解析两列 TSV`() {
        val text = "一万个名字\tyi wan ge ming zi\n晢珖\tzhe guang\n"
        val entries = UserWords.parseAuto(text)
        assertEquals(2, entries.size)
        assertEquals(1, entries[0].count)
    }

    @Test
    fun `解析 rime 词典正文`() {
        val text = """
            # Rime dictionary
            ---
            name: demo
            version: "1"
            ...
            晢珖	zhe guang	100
            测试	ce shi	20
        """.trimIndent()
        val entries = UserWords.parseAuto(text)
        assertEquals(2, entries.size)
        assertEquals(100, entries[0].count)
    }

    @Test
    fun `同一词条保留较大词频`() {
        val entries = UserWords.merge(
            listOf(
                UserWordEntry("晢珖", "zhe guang", 1),
                UserWordEntry("晢珖", "zhe guang", 9),
                UserWordEntry("晢珖", "zhe guang", 3),
            ),
        )
        assertEquals(1, entries.size)
        assertEquals(9, entries.single().count)
    }

    @Test
    fun `拼音归一化保留音节边界`() {
        assertEquals("xi an", UserWords.normalizePinyin(" Xi  An "))
        assertEquals("nv", UserWords.normalizePinyin("nü"))
        assertTrue(UserWords.parse("词\t zi  fu \t1").single().pinyin == "zi fu")
    }

    @Test
    fun `解析三列 CSV`() {
        val entries = UserWords.parseAuto("词,拼音,词频\n晢珖,zhe guang,9\n")
        assertEquals("晢珖", entries.single().word)
        assertEquals(9, entries.single().count)
    }

    @Test
    fun `解析三列英文词条按词在前解析`() {
        val entries = UserWords.parse("hello\the luo\t3\n")
        assertEquals("hello", entries.single().word)
        assertEquals("he luo", entries.single().pinyin)
    }

    @Test
    fun `词条 name 写入后可重新读出`() {
        val source = listOf(UserWordEntry("name", "na me", 1))
        val restored = UserWords.parse(UserWords.format(source))
        assertEquals(1, restored.size)
        assertEquals("name", restored.single().word)
        assertEquals("na me", restored.single().pinyin)
        assertEquals(1, restored.single().count)
    }

    @Test
    fun `格式化后可重新解析`() {
        val source = listOf(
            UserWordEntry("晢珖", "zhe guang", 5),
            UserWordEntry("输入法", "shu ru fa", 2),
        )
        val restored = UserWords.parse(UserWords.format(source))
        assertEquals(source.size, restored.size)
        assertEquals(source.map { it.word }.toSet(), restored.map { it.word }.toSet())
    }

    @Test
    fun `流式读取词表与字符串解析等价`() {
        val text = "\uFEFF# 注释\n\n電腦\tdian nao\t2\n电脑\tdian nao\t5\n晢珖\tzhe guang\t7\n"
        val fromString = UserWords.parse(text)
        val fromReader = text.reader().buffered().use(UserWords::parse)
        assertEquals(fromString, fromReader)
    }

    @Test
    fun `从文件流式自动解析与字符串解析等价`() {
        val dir = Files.createTempDirectory("userwords-file").toFile()
        try {
            val rimeFile = dir.resolve("rime.txt")
            val rimeText = "# Rime\n---\nname: demo\n...\n晢珖\tzhe guang\t10\n電腦\tdian nao\t3\n"
            rimeFile.writeText(rimeText, Charsets.UTF_8)
            assertEquals(UserWords.parseAuto(rimeText), UserWords.parseAuto(rimeFile))

            val xunfeiFile = dir.resolve("xunfei.txt")
            val xunfeiText = "pinyin=zhe'guang\nword=晢珖\nfrequence=8\npinyin=ce'shi\nword=测试\n"
            xunfeiFile.writeText(xunfeiText, Charsets.UTF_8)
            assertEquals(UserWords.parseAuto(xunfeiText), UserWords.parseAuto(xunfeiFile))
        } finally {
            dir.deleteRecursively()
        }
    }
}
