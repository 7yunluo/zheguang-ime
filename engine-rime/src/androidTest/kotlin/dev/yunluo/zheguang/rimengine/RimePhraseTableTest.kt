// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** 自定义短语表能不能不建会话就生成好：词库页导入完在后台重建走的就是这条路。 */
@RunWith(AndroidJUnit4::class)
class RimePhraseTableTest {

    @Test
    fun 各方案的码型与用户词典名字() {
        val entry = RimePhraseTable.parse("李织烟\tli zhi yan\t9\n").single()
        // 26 键：紧凑码、分隔符码、首字母简拼三份
        val full = RimePhraseTable.rows("zheguang_pinyin", listOf(entry)).map { it.code }
        assertTrue("$full", full.containsAll(listOf("lizhiyan", "li'zhi'yan", "lzy")))
        // 双拼：每个音节一个键
        val xiaohe = RimePhraseTable.rows("zheguang_flypy", listOf(entry)).map { it.code }
        assertEquals(1, xiaohe.size)
        // 九键：数字码、字母码、撇号码，外加确认一部分音节后的混合码
        val nine = RimePhraseTable.rows("zheguang_t9", listOf(entry)).map { it.code }
        assertEquals(5, nine.size)
        // 撇号码按字母拼：音节选择器确认过读法的音节发字母，没定的才发数字
        assertTrue("$nine", nine.contains("li'zhi'yan"))
        assertTrue("$nine", nine.contains("li'944926"))
        assertTrue("$nine", nine.contains("li'zhi'926"))
        // 每个方案都配了自己的用户词典名
        assertEquals(RimePhraseTable.SCHEMAS.toSet(), RimePhraseTable.USER_DICTS.keys)
        assertEquals(RimePhraseTable.USER_DICTS.size, RimePhraseTable.USER_DICTS.values.toSet().size)
    }

    @Test
    fun 读不成拼音的中文词不写进词典() {
        assertNull("编码切不开的中文词要丢掉", RimePhraseTable.entry("晢珖", "zheguanqq", 1))
        assertNotNull(RimePhraseTable.entry("晢珖", "zhe guang", 1))
        // 带字母的词（中英混输）照原样当编码用
        assertNotNull(RimePhraseTable.entry("hello", "hello", 1))
    }

    @Test
    fun 后台单独建表并幂等() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val install = RimeAssets.install(context)
        val file = File(install.userDataDir, "custom_phrase.txt")
        val text = "晢珖输入法\tzhe guang shu ru fa\t9\n"
        try {
            assertTrue(RimePhraseTable.build(context, "zheguang_pinyin", text))
            assertTrue(file.readText().contains("晢珖输入法"))
            // 同一份词库再建一次直接跳过
            assertFalse(RimePhraseTable.build(context, "zheguang_pinyin", text))
        } finally {
            file.delete()
            File(install.userDataDir, "${file.name}.hash").delete()
        }
    }

    @Test
    fun 旧格式的表会按新格式重写() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val install = RimeAssets.install(context)
        val file = File(install.userDataDir, "custom_phrase_ziranma.txt")
        val hash = File(install.userDataDir, "${file.name}.hash")
        val text = "晢珖输入法\tzhe guang shu ru fa\t9\n"
        try {
            // 模拟升级前留下的表：内容在、签名是旧格式
            file.writeText(text)
            hash.writeText("3:old-stamp")
            assertTrue("旧格式签名不该被认成最新", RimePhraseTable.build(context, "zheguang_ziranma", text))
            assertTrue(hash.readText().startsWith("6:"))
        } finally {
            file.delete()
            hash.delete()
        }
    }

    @Test
    fun 签名一致时不去生成词库文本() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val install = RimeAssets.install(context)
        val file = File(install.userDataDir, "custom_phrase_flypy.txt")
        val text = "晢珖输入法\tzhe guang shu ru fa\t9\n"
        var calls = 0
        try {
            assertTrue(RimePhraseTable.build(context, "zheguang_flypy", "v1") { calls++; text })
            assertEquals(1, calls)
            // 同一个指纹再建一次直接按签名跳过，连文本都不拼
            assertFalse(RimePhraseTable.build(context, "zheguang_flypy", "v1") { calls++; text })
            assertEquals(1, calls)
            // 指纹变了才重写
            assertTrue(RimePhraseTable.build(context, "zheguang_flypy", "v2") { calls++; text })
            assertEquals(2, calls)
        } finally {
            file.delete()
            File(install.userDataDir, "${file.name}.hash").delete()
        }
    }

    @Test
    fun 静态短语表过滤单字以免下载词库生僻单字抢首位() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val install = RimeAssets.install(context)
        val file = File(install.userDataDir, "custom_phrase_flypy.txt")
        val text = "鲌\tba\t168\n𬶋\tju\t88\n晢珖输入法\tzhe guang shu ru fa\t9\n"
        try {
            assertTrue(RimePhraseTable.build(context, "zheguang_flypy", text))
            val content = file.readText()
            assertFalse("BMP 单字不应写入 custom_phrase", content.contains("鲌\t"))
            assertFalse("扩展区单字不应写入 custom_phrase", content.contains("𬶋\t"))
            assertTrue("多字词应正常写入 custom_phrase", content.contains("晢珖输入法\t"))
        } finally {
            file.delete()
            File(install.userDataDir, "${file.name}.hash").delete()
        }
    }

    @Test
    fun 盘上的表换掉后会话会重新载入() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val install = RimeAssets.install(context)
        val engine = RimeEngine.createOrNull(context) ?: error("engine null：${RimeEngine.lastFailure}")
        try {
            check(engine.switchSchema("zheguang_pinyin"))
            engine.setCustomPhrases("李织烟\tli zhi yan\t1\n")
            assertTrue(engine.candidates("lizhiyan").contains("李织烟"))

            // 模拟词库页在后台把表重建好了：盘上换了一份，本实例没参与
            val text = "李织烟\tli zhi yan\t1\n晢珖输入法\tzhe guang shu ru fa\t9\n"
            RimePhraseTable.build(context, "zheguang_pinyin", text)
            engine.setCustomPhrases(text)
            assertTrue(engine.candidates("zheguangshurufa").contains("晢珖输入法"))
        } finally {
            engine.close()
            // 表里留着的词会污染后面测用户词典的用例
            val file = File(install.userDataDir, "custom_phrase.txt")
            file.delete()
            File(install.userDataDir, "${file.name}.hash").delete()
        }
    }
}
