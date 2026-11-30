// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 用户词（手动词 + 学习词）写进 rime 用户词典后，不重建表也能出候选、能删、能复活。 */
@RunWith(AndroidJUnit4::class)
class RimeUserWordsTest {

    private var engine: RimeEngine? = null
    private lateinit var userDir: File

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        userDir = File(RimeAssets.root(context), "user")
        clean()
        engine = RimeEngine.createOrNull(context) ?: error("engine null：${RimeEngine.lastFailure}")
    }

    @After
    fun tearDown() {
        engine?.close()
        engine = null
        clean()
    }

    /** 把这条测试写出来的用户词典与水位删掉，别留给别的手工测试。 */
    private fun clean() {
        userDir.listFiles { file -> file.name.startsWith("user_words") }
            ?.forEach { it.deleteRecursively() }
        // 静态短语表里也可能有同名词，这里只测用户词典，先把它清掉
        userDir.listFiles { file -> file.name.startsWith("custom_phrase") }
            ?.forEach { it.delete() }
    }

    @Test
    fun 推一条用户词就能出候选且落盘() {
        val engine = engine ?: error("engine null")
        assertTrue(engine.switchSchema("zheguang_pinyin"))
        assertEquals("userdb 通道应可写", 1, engine.prepareUserWords())
        val entry = RimePhraseTable.entry("李织烟", "li zhi yan", 20)
        assertNotNull(entry)
        assertTrue("应写入若干条码", engine.syncUserWords(listOf(entry!!)) > 0)

        engine.reset()
        assertTrue("推完立刻能出词", engine.candidates("lizhiyan").contains("李织烟"))

        // 重建会话证明写在 leveldb 里，不是内存里的残留
        assertTrue(engine.reloadSessions())
        assertTrue("换会话后仍在", engine.candidates("lizhiyan").contains("李织烟"))

        // 没有变化的第二次同步不写库
        assertEquals("没变化不该再写", 0, engine.syncUserWords(listOf(entry)))
    }

    @Test
    fun 删掉一条用户词后候选消失再推可以复活() {
        val engine = engine ?: error("engine null")
        assertTrue(engine.switchSchema("zheguang_pinyin"))
        val entry = RimePhraseTable.entry("李织烟", "li zhi yan", 20)!!
        engine.syncUserWords(listOf(entry))
        engine.reset()
        assertTrue(engine.candidates("lizhiyan").contains("李织烟"))

        // 词从用户词库消失：这条同步写删除标记
        assertTrue(engine.syncUserWords(emptyList()) > 0)
        engine.reset()
        assertFalse("删掉后不该再有", engine.candidates("lizhiyan").contains("李织烟"))

        engine.syncUserWords(listOf(entry))
        engine.reset()
        assertTrue("再推能复活", engine.candidates("lizhiyan").contains("李织烟"))
    }

    @Test
    fun 删掉一条用户词后其他候选不变() {
        val engine = engine ?: error("engine null")
        assertTrue(engine.switchSchema("zheguang_pinyin"))
        val entry = RimePhraseTable.entry("李织烟", "li zhi yan", 20)!!
        engine.syncUserWords(listOf(entry))
        engine.reset()
        val before = engine.candidates("lizhiyan")
        assertTrue("推完该出词", before.contains("李织烟"))

        assertTrue(engine.deleteCandidate("李织烟", listOf("lizhiyan")))
        val after = engine.candidates("lizhiyan")
        assertFalse("删掉后不该再有", after.contains("李织烟"))
        // 删一条用户词只该少那一条：重放搅乱组字会让长词整批退化
        val expected = before.filterNot { it == "李织烟" }
        assertEquals("其他候选的顺序和内容都该保持不变", expected, after.take(expected.size))
    }

    @Test
    fun 用户词典里的词排在词库候选前面() {
        val engine = engine ?: error("engine null")
        assertTrue(engine.switchSchema("zheguang_pinyin"))
        val entry = RimePhraseTable.entry("李织烟", "li zhi yan", 20)!!
        engine.syncUserWords(listOf(entry))
        engine.reset()
        assertEquals(
            "用户词典的词要压过词库候选排第一条",
            "李织烟",
            engine.candidates("lizhiyan").firstOrNull(),
        )
    }

    @Test
    fun 次数多的用户词排在前面() {
        val engine = engine ?: error("engine null")
        assertTrue(engine.switchSchema("zheguang_pinyin"))
        // 同一编码两条用户词，次数差一个数量级：权重该按次数算出来
        val few = RimePhraseTable.entry("李织烟", "li zhi yan", 2)!!
        val many = RimePhraseTable.entry("离之言", "li zhi yan", 30)!!
        assertTrue(engine.syncUserWords(listOf(few, many)) > 0)
        engine.reset()
        val list = engine.candidates("lizhiyan")
        val manyAt = list.indexOf("离之言")
        val fewAt = list.indexOf("李织烟")
        assertTrue("两条用户词都该出现：$list", manyAt >= 0 && fewAt >= 0)
        assertTrue("次数多的应排在前面：$list", manyAt < fewAt)
    }

    @Test
    fun 没有用户词典的方案返回不可用() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val install = RimeAssets.install(context)
        val entry = RimePhraseTable.entry("李织烟", "li zhi yan", 1)!!
        assertEquals(
            "日语没有用户词典，算「该方案没有这条通道」不是失败",
            RimeUserWords.NOT_APPLICABLE,
            RimeUserWords.sync(install.userDataDir, "jaroomaji", listOf(entry)),
        )
    }

    @Test
    fun 学到的单字进入整句解码且不伤常用词() {
        val engine = engine ?: error("engine null")
        val miao = RimePhraseTable.entry("喵", "miao", 3)!!
        for ((schema, sentenceCode, expected) in listOf(
            Triple("zheguang_pinyin", "bushimiao", "不是喵"),
            Triple("zheguang_flypy", "buuimn", "不是喵"),
            Triple("zheguang_t9", "287446426", "不是喵"),
        )) {
            assertTrue(engine.switchSchema(schema))
            engine.reset()
            val cold = engine.candidates(sentenceCode)
            assertFalse("$schema 冷启动前不该先出 $expected：$cold", cold.firstOrNull() == expected)

            assertTrue("$schema 即时写入应成功", engine.upsertUserWord(miao) > 0)
            engine.reset()
            val warm = engine.candidates(sentenceCode)
            println("SENTENCE[$schema $sentenceCode] ${warm.take(8)}")
            assertEquals("$schema 学完「喵」后应首条组出 $expected：$warm", expected, warm.firstOrNull())

            // 词典已有常用词「疫苗 / 一秒」不该被「一喵」盖掉
            val yiMiaoCode = when (schema) {
                "zheguang_flypy" -> "yimn"
                "zheguang_t9" -> "946426"
                else -> "yimiao"
            }
            engine.reset()
            val yiMiao = engine.candidates(yiMiaoCode)
            if (schema == "zheguang_pinyin") {
                assertEquals("疫苗", yiMiao.firstOrNull())
            }
            val miaoAt = yiMiao.indexOf("一喵")
            assertTrue(
                "$schema 一秒应排在一喵前面或不出「一喵」：${yiMiao.take(12)}",
                miaoAt < 0 || yiMiao.indexOf("一秒") in 0 until miaoAt,
            )

            // 忘掉「喵」之后整句应回落，且下一轮方案从干净状态起测
            assertTrue(engine.deleteUserWords("喵", listOf(miao)) > 0)
            engine.reset()
            assertFalse("$schema 删掉后不应再首条出 $expected", engine.candidates(sentenceCode).firstOrNull() == expected)
        }
    }

    @Test
    fun 学到的词进入长句解码且不拦截其他整句() {
        val engine = engine ?: error("engine null")
        assertTrue(engine.switchSchema("zheguang_pinyin"))
        val name = RimePhraseTable.entry("李织烟", "li zhi yan", 5)!!
        assertTrue(engine.syncUserWords(listOf(name)) > 0)
        engine.reset()

        val sentence = engine.candidates("woburenshilizhiyan")
        println("LONG_SENTENCE[zheguang_pinyin] ${sentence.take(8)}")
        assertTrue("长句应组出「我不认识李织烟」：$sentence", sentence.contains("我不认识李织烟"))

        // 整码命中用户词时，备选整句仍应照常生成，不能再出现 user_phrase 吞整句
        val exact = engine.candidates("lizhiyan")
        assertEquals("李织烟", exact.firstOrNull())
        assertTrue("整码时备选整句仍应保留：${exact.take(8)}", exact.size > 1)
    }

    @Test
    fun 无版本头旧水位升级时会重种并消除衰减倒挂() {
        val engine = engine ?: error("engine null")
        assertTrue(engine.switchSchema("zheguang_flypy"))
        assertEquals(1, engine.prepareUserWords())

        // 模拟老版 UpdateEntry 同步：高次词先写入，后续数百个不同词把 tick 往前推，最后写入低次词，
        // 使得「不对(204)」衰减到低于「部队(2)」，「秒(71)」衰减到低于「妙(6)」
        assertTrue(
            RimeNative.nativeUpdateUserWords(
                RimeUserWords.SCRIPT_USER_DICT,
                arrayOf("bu dui", "miao"),
                arrayOf("不对", "秒"),
                intArrayOf(18, 18),
            ) > 0,
        )
        val fillerCodes = Array(500) { "a" }
        val fillerWords = Array(500) { "占$it" }
        val fillerCounts = IntArray(500) { 1 }
        assertTrue(
            RimeNative.nativeUpdateUserWords(
                RimeUserWords.SCRIPT_USER_DICT,
                fillerCodes,
                fillerWords,
                fillerCounts,
            ) > 0,
        )
        assertTrue(
            RimeNative.nativeUpdateUserWords(
                RimeUserWords.SCRIPT_USER_DICT,
                arrayOf("bu dui", "miao", "miao"),
                arrayOf("部队", "妙", "喵"),
                intArrayOf(2, 6, 18),
            ) > 0,
        )

        // 写出老版本（无 # rime-user-words v2 头）的 .tsv 水位，次数与目标一致
        File(userDir, "${RimeUserWords.SCRIPT_USER_DICT}.tsv").writeText(
            "bu dui\t不对\t204\n" +
                "bu dui\t部队\t2\n" +
                "miao\t喵\t134\n" +
                "miao\t妙\t6\n" +
                "miao\t秒\t71\n",
        )
        engine.reset()
        val before = engine.candidates("budvmn")
        println("BEFORE_RESEED[budvmn] ${before.take(6)}")
        assertTrue("重种前应能复现衰减倒挂：$before", before.firstOrNull() == "部队喵")

        val entries = listOf(
            RimePhraseTable.entry("不对", "bu dui", 204)!!,
            RimePhraseTable.entry("部队", "bu dui", 2)!!,
            RimePhraseTable.entry("喵", "miao", 134)!!,
            RimePhraseTable.entry("妙", "miao", 6)!!,
            RimePhraseTable.entry("秒", "miao", 71)!!,
        )
        assertTrue("无版本头水位应触发全量重种", engine.syncUserWords(entries) > 0)
        engine.reset()
        val after = engine.candidates("budvmn")
        println("AFTER_RESEED[budvmn] ${after.take(6)}")
        assertEquals("重种后「不对喵」应排第一：${after.take(6)}", "不对喵", after.firstOrNull())

        // 已带版本头的第二次 sync 不该重复整批重种
        assertEquals("第二次不应再写入", 0, engine.syncUserWords(entries))
    }
}
