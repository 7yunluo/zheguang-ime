// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class XunfeiDictionaryTest {

    private val text = """
        ###注释部分，请勿修改###
        #此文本文件为讯飞输入法用户词库导出所生成
        #版本信息:30001004
        ###以下为正文内容###
        重庆 0
        银行 1
        折光 0
        hello 0
        i安 0
        ###结尾###
    """.trimIndent()

    @Test
    fun 解析正文与类型() {
        assertTrue(XunfeiParser.looksLike(text))
        val dictionary = XunfeiParser.parse(text)
        assertEquals(listOf("重庆", "银行", "折光", "hello", "i安"), dictionary.entries.map { it.word })
        assertEquals(listOf(0, 1, 0, 0, 0), dictionary.entries.map { it.type })
    }

    @Test
    fun 转成词库文本时跳过混合词条() {
        val lines = XunfeiParser.parse(text).toDictionaryText(count = 3).trimEnd('\n').lineSequence().toList()
        assertEquals("重庆\tchong qing\t3", lines[0])
        assertEquals("银行\tyin hang\t3", lines[1])
        assertEquals("折光\tzhe guang\t3", lines[2])
        assertEquals("hello\thello\t3", lines[3])
        assertEquals(4, lines.size)
    }

    @Test
    fun 从压缩包取用户词库() {
        val buffer = ByteArrayOutputStream()
        ZipOutputStream(buffer).use { zip ->
            zip.putNextEntry(ZipEntry("user_dict.txt"))
            zip.write(text.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        val extracted = XunfeiParser.textFromZip(buffer.toByteArray())
        assertNotNull(extracted)
        assertEquals(5, XunfeiParser.parse(extracted).entries.size)
    }

    @Test
    fun 类型非法时按其它处理() {
        val entries = XunfeiParser.parse("重庆 2\n银行 0\n").entries
        assertEquals(2, entries.size)
        assertEquals(0, entries.first().type)
        assertEquals("chong qing", XunfeiParser.parse("重庆 2\n").toEntries().single().pinyin)
    }

    @Test
    fun 用户词库文本自动识别讯飞格式() {
        val entries = UserWords.parseAuto(text)
        assertEquals(4, entries.size)
        assertEquals("chong qing", entries.first { it.word == "重庆" }.pinyin)
        assertEquals("hello", entries.first { it.word == "hello" }.pinyin)
    }

    @Test
    fun 装进我的词库后读音正确() {        val repository = UserDictRepository(Files.createTempDirectory("xunfei").toFile())
        val dictionary = repository.installDictionary(
            UserDictRepository.DictionaryMeta(
                id = "import-xunfei",
                title = "讯飞",
                summary = "讯飞输入法用户词库",
                license = "本地文件",
                source = UserDictRepository.SOURCE_IMPORT,
            ),
            text,
        )
        assertEquals(4, dictionary.count)
        assertEquals(
            "chong qing",
            repository.dictionaryEntries("import-xunfei").first { it.word == "重庆" }.pinyin,
        )
    }

    @Test
    fun 判断格式只看前面几百行() {
        val junk = (1..1_000).joinToString("\n") { "###$it" }
        assertFalse(XunfeiParser.looksLike(junk))
        val late = (1..200).joinToString("\n") { "#注释 $it" } + "\n###以下为正文内容###\n重庆 0"
        assertTrue(XunfeiParser.looksLike(late))
    }
}
