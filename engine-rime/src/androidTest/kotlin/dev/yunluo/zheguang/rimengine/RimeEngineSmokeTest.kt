// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yunluo.zheguang.engine.DoublePinyin
import dev.yunluo.zheguang.engine.DoublePinyinScheme
import android.util.Log
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** librime JNI 冒烟测试。 */
@RunWith(AndroidJUnit4::class)
class RimeEngineSmokeTest {

    @Test
    fun nihaoProducesNiHao() {
        val engine = pinyin()
        val candidates = engine.candidates("nihao")
        println("deploy=${engine.deployMillis}ms schema=${engine.schemaList()} candidates=$candidates")
        assertTrue("nihao 的候选应包含 你好，实际：$candidates", candidates.contains("你好"))
        assertEquals("你好", engine.commitComposition())
    }

    @Test
    fun switchingAndResumingKeepsFirstInput() {
        val engine = engine()
        val targets = listOf(
            "zheguang_pinyin" to "nihao",
            "zheguang_t9" to "64426",
            "zheguang_zhuyin" to "sucl",
            "zheguang_flypy" to "nihc",
        )
        repeat(2) {
            for ((schema, code) in targets) {
                assertTrue(schema, engine.switchSchema(schema))
                assertTrue(schema, engine.candidates(code.take(1)).isNotEmpty())
                assertTrue(schema, engine.switchSchema(schema))
                assertTrue(schema, "你好" in engine.candidates(code))
                assertEquals(schema, "你好", engine.commitComposition())
                engine.reset()
            }
        }
        pinyin()
    }

    @Test
    fun probeKeepsMainComposition() {
        val engine = pinyin()
        val main = engine.candidates("nihao")
        assertEquals("你好", main.first())

        val probed = engine.probe("zhongguo")
        println("probe zhongguo -> $probed")
        assertTrue("probe 应返回候选，实际：$probed", probed.isNotEmpty())
        engine.releaseIdleProbe()
        assertTrue(engine.probe("zhongguo").isNotEmpty())

        assertEquals("你好", engine.candidates("nihao").first())
        assertEquals("你好", engine.commitComposition())
    }

    @Test
    fun customPhrasesDoNotMatchFirstSyllable() {
        val engine = pinyin()
        val word = "折光首音节词"
        assertTrue(
            "应写入自定义短语",
            engine.setCustomPhrases("$word\tzhe guang shou yin jie ci\t10"),
        )
        val first = engine.candidatesAll("zhe")
        engine.reset()
        val separated = engine.candidates("zhe'guang'shou'yin'jie'ci")
        engine.reset()
        println("custom phrase first syllable -> ${first.take(5)} separated -> ${separated.take(3)}")
        assertTrue("首音节不应命中整个自定义短语，实际：${first.take(5)}", !first.contains(word))
        assertTrue("手动分词的输入应命中自定义短语，实际：$separated", separated.contains(word))
    }

    @Test
    fun customPhraseAbbrevDoesNotHijackSyllable() {
        val engine = pinyin()
        assertTrue(
            "应写入自定义短语",
            engine.setCustomPhrases("大鹅\tda e\t10\n折光测试词\tzhe guang ce shi ci\t10"),
        )
        val de = engine.candidatesAll("de")
        engine.reset()
        val abbrev = engine.candidatesAll("zgcsc")
        engine.reset()
        println("custom abbrev de -> ${de.take(5)} zgcsc -> ${abbrev.take(3)}")
        assertEquals("的", de.firstOrNull())
        assertTrue("拼不成音节的简拼仍应命中，实际：${abbrev.take(3)}", abbrev.contains("折光测试词"))
    }

    @Test
    fun dictionaryWordsTellWordsFromSentences() {
        val engine = pinyin()
        while (engine.isDictionaryWord("你好") == null) Thread.sleep(20)
        assertEquals(true, engine.isDictionaryWord("今天"))
        assertEquals(true, engine.isDictionaryWord("我"))
        // rime 拼出来的整句不是词
        assertEquals(false, engine.isDictionaryWord("进提案吗"))
    }

    @Test
    fun customPhrasesAreSearchable() {
        val engine = pinyin()
        val word = "折光自造词"
        assertTrue(
            "应写入自定义短语",
            engine.setCustomPhrases("$word\tzhe guang zi zao ci\t10"),
        )
        val candidates = engine.candidates("zheguangzizaoci")
        println("custom phrase -> $candidates")
        assertTrue("自定义短语应出现在候选里，实际：$candidates", candidates.contains(word))
    }

    @Test
    fun userWordsDoNotMatchFirstSyllable() {
        val engine = pinyin()
        val word = "折光用户词典词"
        val entry = RimePhraseTable.entry(word, "zhe guang yong hu ci dian ci", 20)
        assertNotNull("应能换算成音节码", entry)
        assertTrue("应写入用户词典", engine.syncUserWords(listOf(entry!!)) > 0)
        engine.reset()
        val first = engine.candidatesAll("zhe")
        engine.reset()
        val full = engine.candidates("zheguangyonghucidianci")
        engine.reset()
        println("user words first syllable -> ${first.take(5)} full -> ${full.take(3)}")
        assertTrue("首音节不该命中整条用户词，实际：${first.take(5)}", !first.contains(word))
        assertTrue("整串编码应命中用户词，实际：$full", full.contains(word))
        // 收尾记删除标记，别把词留给别的用例
        engine.syncUserWords(emptyList())
        engine.reset()
    }

    @Test
    fun customPhrasesFollowDoublePinyinScheme() {
        val engine = engine()
        assertTrue("应能切到小鹤双拼方案", engine.switchSchema("zheguang_flypy"))
        val word = "折光双拼词"
        assertTrue(
            "应写入自定义短语",
            engine.setCustomPhrases("$word\tzhe guang shuang pin ci\t10"),
        )
        val code = DoublePinyin.encode(
            listOf("zhe", "guang", "shuang", "pin", "ci"),
            DoublePinyinScheme.XIAOHE,
        )
        val candidates = engine.candidates(code)
        println("flypy custom phrase $code -> $candidates")
        assertTrue("双拼下自定义短语应出现，实际：$candidates", candidates.contains(word))
        pinyin()
    }

    /** 五个中文方案必须都在；日语是按需铺的，见 jaroomajiProducesCandidates。 */
    @Test
    fun schemaListHasFiveSchemas() {
        val engine = engine()
        val ids = engine.schemaList().map { it.id }.toSet()
        assertTrue(
            "缺少中文方案，实际：$ids",
            ids.containsAll(
                setOf(
                    "zheguang_pinyin",
                    "zheguang_flypy",
                    "zheguang_ziranma",
                    "zheguang_microsoft",
                    "zheguang_t9",
                ),
            ),
        )
    }

    /** 九键数字方案：数字串直接交给 rime，切分与选词由语法模型决定。 */
    @Test
    fun t9SchemaResolvesDigits() {
        val engine = engine()
        assertTrue("应能切到九键方案", engine.switchSchema("zheguang_t9"))
        for (code in listOf("96", "6442", "64426", "743663", "2268", "934946", "644265468426", "64426546864")) {
            val candidates = engine.setInput(code)
            val spelling = engine.spellingOf(candidates.firstOrNull().orEmpty())
            Log.i("T9Probe", "t9 $code -> spelling='$spelling' ${candidates.take(10)}")
            println("t9 $code -> spelling='$spelling' ${candidates.take(10)}")
        }
        val nihao = engine.setInput("64426")
        assertTrue("64426 应出「你好」，实际：$nihao", nihao.contains("你好"))
        // 「微信」只在新词库里有，用它确认设备上部署的是新词库
        val weixin = engine.setInput("934946")
        assertTrue("934946 应出「微信」，说明新词库已部署，实际：$weixin", weixin.contains("微信"))
        engine.reset()
        pinyin()
    }

    /** 数字方案的逐键耗时：每敲一位都要重建整棵候选图。 */
    @Test
    fun t9KeystrokeLatency() {
        val engine = engine()
        assertTrue("应能切到九键方案", engine.switchSchema("zheguang_t9"))
        val code = "644265468426"
        var prefix = ""
        var worst = 0L
        for (char in code) {
            prefix += char
            val started = System.nanoTime()
            val candidates = engine.candidates(prefix)
            val elapsed = (System.nanoTime() - started) / 1_000_000
            worst = maxOf(worst, elapsed)
            Log.i("T9Probe", "latency '$prefix' ${elapsed}ms n=${candidates.size} top=${candidates.take(3)}")
        }
        engine.reset()
        Log.i("T9Probe", "latency worst=${worst}ms")
        assertTrue("单次按键不应超过 300ms，实际最慢 ${worst}ms", worst <= 300)
        pinyin()
    }

    /** 26 键全拼的长句与半截音节的候选，用来对比加不加语法模型。 */
    @Test
    fun pinyinSentenceProbe() {
        val engine = pinyin()
        for (code in listOf(
            "shui", "l", "nih", "niha", "nihao", "nihaoma", "jintiantianqihenhao",
            "woyaochifan", "zhongguorenmin", "mingtianqukan", "zhegedongxihenhao",
        )) {
            val candidates = engine.setInput(code)
            Log.i("T9Probe", "pinyin $code -> ${candidates.take(6)}")
        }
        engine.reset()
    }

    /**
     * 日语方案应能出假名/汉字候选。
     *
     * 日语资源是按需铺的，而这个进程可能先被别的用例按「不要日语」部署过——
     * librime 的方案列表在同一个进程里不会刷新，那种情况下这里直接跳过。
     */
    @Test
    fun jaroomajiProducesCandidates() {
        val engine = engine()
        if (engine.schemaList().none { it.id == "jaroomaji" }) {
            println("jaroomaji 未部署（本进程按需铺资源后未刷新方案列表），跳过")
            return
        }
        assertTrue("应能切到 jaroomaji 方案", engine.switchSchema("jaroomaji"))
        val candidates = engine.candidates("kanji")
        println("jaroomaji kanji -> $candidates")
        assertTrue("日语候选应包含汉字，实际：$candidates", candidates.any { it.contains("漢字") })
        engine.reset()
        pinyin()
    }

    /**
     * 粤拼方案：粤语词库按需铺，本进程没铺上时跳过。
     */
    @Test
    fun jyutpingProducesCantonese() {
        val engine = engine()
        if (engine.schemaList().none { it.id == "zheguang_jyutping" }) {
            println("zheguang_jyutping 未部署（本进程按需铺资源后未刷新方案列表），跳过")
            return
        }
        assertTrue("应能切到粤拼方案", engine.switchSchema("zheguang_jyutping"))
        val candidates = engine.candidates("neihou")
        engine.reset()
        println("jyutping neihou -> ${candidates.take(5)}")
        assertTrue("粤拼应出「你好」，实际：${candidates.take(5)}", candidates.contains("你好"))

        // 词库是繁体，简繁开关关着时由方案里的 t2s 转成简体
        val mgoi = engine.candidates("mgoi")
        engine.reset()
        println("jyutping mgoi -> ${mgoi.take(5)}")
        assertTrue("粤拼应出「唔该」，实际：${mgoi.take(5)}", mgoi.contains("唔该"))

        engine.setTraditionalEnabled(true)
        val traditional = engine.candidates("mgoi")
        engine.reset()
        engine.setTraditionalEnabled(false)
        println("jyutping mgoi (traditional) -> ${traditional.take(5)}")
        assertTrue("繁体下应出「唔該」，实际：${traditional.take(5)}", traditional.contains("唔該"))
        pinyin()
    }

    /**
     * 日语的古形假名与大写强制片假名。
     *
     * 大写的罗马音在 jaroomaji 里是另一套码，引擎不能把它压平（压平就只剩平假名）。
     */
    @Test
    fun jaroomajiKeepsArchaicKanaAndCase() {
        val engine = engine()
        if (engine.schemaList().none { it.id == "jaroomaji" }) {
            println("jaroomaji 未部署（本进程按需铺资源后未刷新方案列表），跳过")
            return
        }
        assertTrue("应能切到 jaroomaji 方案", engine.switchSchema("jaroomaji"))
        val archaic = engine.candidates("wyi")
        engine.reset()
        println("jaroomaji wyi -> $archaic")
        assertTrue("wyi 应出 ゐ，实际：$archaic", archaic.contains("ゐ"))
        assertTrue("wyi 应出 ヰ，实际：$archaic", archaic.contains("ヰ"))

        val marks = engine.candidates("kurikaesi")
        engine.reset()
        println("jaroomaji kurikaesi -> $marks")
        assertTrue("くりかえし 应出 ゝ，实际：$marks", marks.contains("ゝ"))

        // ゐ・ゑ 除了标准读音 wyi・wye，wi・we 也要出，排在 うぃ・ウィ 之后
        val alias = engine.candidates("wi")
        engine.reset()
        println("jaroomaji wi -> $alias")
        assertTrue("wi 应出 ゐ，实际：$alias", alias.contains("ゐ"))
        assertTrue("wi 应出 ヰ，实际：$alias", alias.contains("ヰ"))
        assertEquals("うぃ 仍应排第一，实际：$alias", "うぃ", alias.firstOrNull())

        val katakana = engine.candidates("KANJI")
        engine.reset()
        println("jaroomaji KANJI -> $katakana")
        assertTrue("大写罗马音应出片假名，实际：$katakana", katakana.contains("カンジ"))
        assertTrue(
            "大写罗马音不该出平假名，实际：$katakana",
            katakana.none { word -> word.any { it in 'ぁ'..'ゖ' } },
        )
        pinyin()
    }

    /** 切回全拼，其他用例共用同一个引擎。 */
    private fun pinyin(): RimeEngine {
        val engine = engine()
        assertTrue("应能切到全拼方案", engine.switchSchema("zheguang_pinyin"))
        return engine
    }

    /** 同一进程只能建立一次引擎，各用例共用实例。 */
    private fun engine(): RimeEngine {
        shared?.let { return it }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // 冒烟要覆盖日语与粤拼方案，可选包是按需铺的，这里显式要上
        val created = RimeEngine.createOrNull(context, japanese = true, cantonese = true)
        assertNotNull("RimeEngine 未能加载或部署", created)
        val engine = created!!
        shared = engine
        return engine
    }

    private companion object {
        private var shared: RimeEngine? = null

        /** 跑完关掉共享引擎：用户词表按名字复用，留着不关后面的用例会读到已经载入的旧表。 */
        @JvmStatic
        @AfterClass
        fun closeShared() {
            shared?.close()
            shared = null
        }
    }
}
