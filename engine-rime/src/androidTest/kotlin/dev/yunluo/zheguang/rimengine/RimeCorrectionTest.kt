// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yunluo.zheguang.core.CorrectionStrength
import dev.yunluo.zheguang.core.UserDictRepository
import dev.yunluo.zheguang.engine.Correction
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** 内核音节图智能纠错（02-smart-correction.patch）真机/模拟器测试。 */
@RunWith(AndroidJUnit4::class)
class RimeCorrectionTest {

    @Test
    fun cleanInputsKeepExactTopCandidate() {
        val engine = pinyin()
        val cases = listOf(
            "shangh",
            "fangf",
            "jintianh",
            "dianhuaa",
            "geiwohuigedianhuaa",
            "hh",
            "xx",
            "nihaobzd",
            "wobzdle",
            "womenyqqchifan",
            "ga",
            "ni",
            "zhongguo",
        )
        for (input in cases) {
            engine.setCorrectionConfig("", "", "")
            engine.reset()
            val cleanTop = engine.candidates(input, 8).firstOrNull()

            engine.setCorrectionConfig(DEFAULT_NEIGHBORS, "nteo", CorrectionStrength.CAREFUL.id)
            engine.reset()
            val corrTop = engine.candidates(input, 8).firstOrNull()
            assertEquals("无错输入 $input 的首位不应被纠错改坏", cleanTop, corrTop)
        }
    }

    @Test
    fun fullPinyinTypoRecall() {
        val engine = pinyin()
        engine.setCorrectionConfig(DEFAULT_NEIGHBORS, "nteo", CorrectionStrength.CAREFUL.id)

        val expectTop1 = mapOf(
            "nihap" to "你好",
            "zhonggup" to "中国",
            "jintain" to "今天",
            "shenem" to "什么",
            "zhonng" to "中",
            "chengong" to "成功",
        )
        for ((typed, expected) in expectTop1) {
            engine.reset()
            val list = engine.candidates(typed, 16)
            assertEquals("$typed 应纠正出 $expected", expected, list.firstOrNull())
            assertTrue("$typed 命中词应进入 nativeCorrectedWords", expected in engine.nativeCorrectedWords())
            assertEquals("$typed 消费键数应等于输入长度", typed.length, engine.correctedConsumedKeys(expected))
            assertFalse("$typed 的拼写提示不得夹带 \\x02 元数据", engine.spellingOf(expected).contains('\u0002'))
        }

        // woomen 在有合法读法时默认放进前三；yijin（一斤 vs 已经）进前二
        engine.reset()
        assertTrue("woomen 应在前三出 我们", "我们" in engine.candidates("woomen", 8).take(3))
        engine.reset()
        assertTrue("yijin 应在前二出 已经", "已经" in engine.candidates("yijin", 8).take(2))
        // 长句多处纠错 + 散落声母恢复
        engine.reset()
        val longClause = engine.candidates("kewojuedezhebzhebg", 16)
        assertTrue("长句应救回含 真正 的句子，实际：$longClause", longClause.any { "真正" in it })
    }

    @Test
    fun neverStrengthNeverOverridesTypedTopWord() {
        val engine = pinyin()
        for (input in listOf("yijin", "woomen", "fandu")) {
            engine.setCorrectionConfig("", "", "")
            engine.reset()
            val cleanTop = engine.candidates(input, 8).firstOrNull()

            engine.setCorrectionConfig(DEFAULT_NEIGHBORS, "nteo", CorrectionStrength.NEVER.id)
            engine.reset()
            val neverTop = engine.candidates(input, 8).firstOrNull()
            assertEquals("never 档下 $input 首位不应被纠错抢走", cleanTop, neverTop)
        }
    }

    @Test
    fun doublePinyinCorrectsOnlyUnreadablePairs() {
        val engine = pinyin()
        check(engine.switchSchema("zheguang_flypy"))
        val unreadableNeighbors = Correction.encodeNeighbors(Correction.defaultNeighbors, unreadableOnly = true)
        engine.setCorrectionConfig(unreadableNeighbors, "n", CorrectionStrength.CAREFUL.id)

        // 合法双拼读音不被干扰
        engine.reset()
        assertEquals("你好", engine.candidates("nihc", 8).firstOrNull())

        // 小鹤双拼中国 vsgo 末尾 o 按偏成 p -> vsgp（gp = gie，不合法双拼对），应救回 中国
        engine.reset()
        val recovered = engine.candidates("vsgp", 8)
        assertTrue("双拼邻键纠错应救回 中国，实际：$recovered", "中国" in recovered)
    }

    @Test
    fun realUserDictDailyUsage() {
        val argDir = InstrumentationRegistry.getArguments().getString("userdictDir")?.trim().orEmpty()
        Assume.assumeFalse("未传入 userdictDir，跳过真实词库实测", argDir.isEmpty())

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dictDir = File(argDir).takeIf { it.isDirectory && it.canRead() }
            ?: File(context.filesDir, "userdict")
        assertTrue("真实词库目录不可用：${dictDir.absolutePath}", dictDir.isDirectory && dictDir.canRead())

        val repo = UserDictRepository(dictDir)
        val summary = repo.summary()
        val ownRaw = repo.ownEntries()
        val ownEntries = ownRaw.mapNotNull { RimePhraseTable.entry(it.word, it.pinyin, it.count) }
        assertTrue("真实词库应包含导入或学习词条：$summary", summary.userTotal > 0 || ownEntries.isNotEmpty())

        val engine = RimeEngine.createOrNull(context) ?: error("engine null: ${RimeEngine.lastFailure}")
        val userDir = File(RimeAssets.root(context), "user")
        fun logLine(msg: String) {
            println("USERDICT_EVAL $msg")
            Log.i("ZheGuangCorrTest", msg)
        }

        try {
            val staticVersion = repo.staticVersion()
            val pinyinPhraseBuilt = RimePhraseTable.buildStreaming(context, "zheguang_pinyin", staticVersion) { emit ->
                repo.forEachStaticEntry(emit)
            }
            val flypyPhraseBuilt = RimePhraseTable.buildStreaming(context, "zheguang_flypy", staticVersion) { emit ->
                repo.forEachStaticEntry(emit)
            }
            engine.reloadSessions()

            check(engine.switchSchema("zheguang_pinyin"))
            val pinyinUserWritten = engine.syncUserWords(ownEntries, refresh = true)
            check(engine.switchSchema("zheguang_flypy"))
            val flypyUserWritten = engine.syncUserWords(ownEntries, refresh = true)
            check(engine.switchSchema("zheguang_pinyin"))

            logLine(
                "summary manual=${summary.manual} learned=${summary.learned} " +
                    "importedWords=${summary.importedWords} dicts=${summary.dictionaries} " +
                    "ownEntries=${ownEntries.size} phraseBuilt=($pinyinPhraseBuilt,$flypyPhraseBuilt) " +
                    "userWordsWritten=($pinyinUserWritten,$flypyUserWritten)",
            )

            val cleanCases = listOf(
                "shangh",
                "fangf",
                "jintianh",
                "dianhuaa",
                "geiwohuigedianhuaa",
                "nihaobzd",
                "wobzdle",
                "womenyqqchifan",
                "nizaigansm",
                "zhegezmban",
                "hh",
                "xx",
                "zhongguo",
            )
            for (input in cleanCases) {
                engine.setCorrectionConfig("", "", "")
                engine.reset()
                val cleanList = engine.candidates(input, 5)
                val cleanTop = cleanList.firstOrNull()

                engine.setCorrectionConfig(DEFAULT_NEIGHBORS, "nteo", CorrectionStrength.CAREFUL.id)
                engine.reset()
                val corrList = engine.candidates(input, 5)
                val corrTop = corrList.firstOrNull()
                logLine("clean $input: off=$cleanTop careful=$corrTop top5=${corrList.take(5)}")
                assertEquals("真实词库下无错输入 $input 的首位不应被纠错改坏", cleanTop, corrTop)
            }

            engine.setCorrectionConfig(DEFAULT_NEIGHBORS, "nteo", CorrectionStrength.CAREFUL.id)
            val typoTargets = listOf(
                "nihap" to "你好",
                "zhonggup" to "中国",
                "jintain" to "今天",
                "shenem" to "什么",
                "zhonng" to "中",
                "chengong" to "成功",
                "woomen" to "我们",
                "yijin" to "已经",
            )
            for ((typed, expected) in typoTargets) {
                engine.reset()
                val list = engine.candidates(typed, 8)
                logLine("typo $typed (careful): top5=${list.take(5)}")
                if (typed == "woomen") {
                    assertTrue("真实词库下 woomen 应在前三出 我们，实际：$list", expected in list.take(3))
                } else if (typed == "yijin") {
                    assertTrue("真实词库下 yijin 应在前二出 已经，实际：$list", expected in list.take(2))
                } else {
                    assertEquals("真实词库下 $typed 应纠正出 $expected，实际：$list", expected, list.firstOrNull())
                }
            }
            engine.reset()
            val longClause = engine.candidates("kewojuedezhebzhebg", 16)
            logLine("typo kewojuedezhebzhebg (careful): top5=${longClause.take(5)}")
            assertTrue("真实词库下长句应救回含 真正 的句子，实际：$longClause", longClause.any { "真正" in it })

            val ladderInputs = listOf("yijin", "woomen", "fandu", "chengong", "jintiam")
            for (input in ladderInputs) {
                val perLevel = CorrectionStrength.entries.joinToString(" ") { strength ->
                    engine.setCorrectionConfig(DEFAULT_NEIGHBORS, "nteo", strength.id)
                    engine.reset()
                    val top = engine.candidates(input, 5)
                    "${strength.id}=${top.firstOrNull()}(${top.take(3).joinToString(",")})"
                }
                logLine("ladder $input: $perLevel")
            }

            check(engine.switchSchema("zheguang_flypy"))
            val unreadableNeighbors = Correction.encodeNeighbors(Correction.defaultNeighbors, unreadableOnly = true)
            engine.setCorrectionConfig(unreadableNeighbors, "n", CorrectionStrength.CAREFUL.id)
            engine.reset()
            val flypyNihc = engine.candidates("nihc", 8)
            engine.reset()
            val flypyVsgo = engine.candidates("vsgo", 8)
            engine.reset()
            val flypyVsgp = engine.candidates("vsgp", 8)
            logLine("flypy nihc=${flypyNihc.take(5)} vsgo=${flypyVsgo.take(5)} vsgp=${flypyVsgp.take(5)}")
            assertEquals("你好", flypyNihc.firstOrNull())
            assertEquals("中国", flypyVsgo.firstOrNull())
            assertTrue("真实词库下小鹤双拼 vsgp 应救回 中国，实际：$flypyVsgp", "中国" in flypyVsgp)
        } finally {
            engine.close()
            cached?.close()
            cached = null
            userDir.listFiles()
                ?.filter {
                    it.name.startsWith("user_words") || it.name.startsWith("custom_phrase")
                }
                ?.forEach { it.deleteRecursively() }
        }
    }

    companion object {
        private val DEFAULT_NEIGHBORS = Correction.encodeNeighbors(Correction.defaultNeighbors)

        @Volatile
        private var cached: RimeEngine? = null

        private fun pinyin(): RimeEngine {
            cached?.let {
                it.switchSchema("zheguang_pinyin")
                it.setCorrectionConfig("", "", "")
                it.reset()
                return it
            }
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val engine = RimeEngine.createOrNull(context) ?: error("engine null: ${RimeEngine.lastFailure}")
            check(engine.switchSchema("zheguang_pinyin"))
            cached = engine
            return engine
        }

        @AfterClass
        @JvmStatic
        fun tearDown() {
            cached?.close()
            cached = null
        }
    }
}
