// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yunluo.zheguang.engine.BarCandidates
import dev.yunluo.zheguang.engine.MixedCandidates
import dev.yunluo.zheguang.engine.MixedContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 验证中英混输表：整码英文、补全候选、中英混词与九键数字码。 */
@RunWith(AndroidJUnit4::class)
class MixedInputSmokeTest {

    /**
     * 建一个引擎、切到 [schema] 跑 [block]，跑完一定关掉。
     *
     * 不能留着不关：rime 的用户词表在进程里按名字复用，旧会话没关时新会话会接着用
     * 已经载入的旧表。
     */
    private fun withEngine(schema: String, block: (RimeEngine) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = RimeEngine.createOrNull(context)
            ?: error("engine null：${RimeEngine.lastFailure}")
        try {
            engine.setEmojiEnabled(false)
            engine.setTraditionalEnabled(false)
            engine.setLearningEnabled(false)
            assertTrue("应能切到 $schema", engine.switchSchema(schema))
            block(engine)
        } finally {
            engine.close()
        }
    }

    /** 候选里属于补全的那些：纯英文且编码与输入不一致。 */
    private fun completions(candidates: List<String>, input: String): List<String> =
        candidates.filter { MixedCandidates.isCompletion(it, input) }

    @Test
    fun englishExactAndCompletion() = withEngine("zheguang_pinyin") { engine ->
        val exact = engine.candidatesAll("hello")
        println("MIXED[hello] ${exact.take(12)}")
        assertTrue("整码英文应出 hello：$exact", exact.contains("hello"))
        assertEquals("整码命中的注脚应为空", "", engine.spellingOf("hello"))

        val partial = engine.candidatesAll("hel")
        println("MIXED[hel] ${partial.take(12)}")
        val early = completions(partial, "hel").take(3)
        assertTrue("hel 的补全要留住权重最高的 help 与 hello：$early", early.containsAll(listOf("help", "hello")))
        assertFalse(
            "权重低的补全不该占补全位：$early",
            early.any { it in setOf("held", "Helen", "helicopter", "helper") },
        )
    }

    @Test
    fun partialPinyinKeepsChineseFirst() = withEngine("zheguang_pinyin") { engine ->
        for (input in listOf("hel", "wom", "mum")) {
            val raw = engine.candidatesAll(input)
            val assembled = BarCandidates.assemble(
                raw = raw,
                input = input,
                fullPinyin = true,
                nineDigits = false,
                chinese = true,
                mixed = MixedContext(pinyinValid = false),
            )
            println("MIXED[$input assembled] ${assembled.take(12)}")
            assertFalse(
                "补全不能占首位：${assembled.take(12)}",
                MixedCandidates.isLatin(assembled.first()),
            )
        }
    }

    @Test
    fun longPrefixEnglishCompletes() = withEngine("zheguang_pinyin") { engine ->
        val raw = engine.candidatesAll("windo")
        val assembled = BarCandidates.assemble(
            raw = raw,
            input = "windo",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            mixed = MixedContext(pinyinValid = false),
        )
        println("MIXED[windo assembled] ${assembled.take(12)}")
        assertTrue("windo 应补出 Windows：${assembled.take(12)}", assembled.contains("Windows"))
    }

    @Test
    fun exactWordsSurviveCompletionTrimming() = withEngine("zheguang_pinyin") { engine ->
        // 这些词在自己的前缀里排不进前三条，也必须还能按整码打出来
        for (word in listOf("thanks", "word", "apple", "Google", "then")) {
            val list = engine.candidatesAll(word)
            assertTrue("$word 的整码命中丢了：${list.take(12)}", list.contains(word))
        }
        // 长词照样能补全
        val google = engine.candidatesAll("googl")
        println("MIXED[googl] ${google.take(12)}")
        assertTrue("googl 应补全出 Google：${google.take(12)}", google.contains("Google"))
    }

    @Test
    fun mixedWords() = withEngine("zheguang_pinyin") { engine ->
        val dr = engine.candidatesAll("duolaameng")
        println("MIXED[duolaameng] ${dr.take(12)}")
        assertTrue("duolaameng 应出 哆啦A梦：$dr", dr.contains("哆啦A梦"))

        val bzhan = engine.candidatesAll("bzhan")
        println("MIXED[bzhan] ${bzhan.take(12)}")
        assertTrue("bzhan 应出 B站：$bzhan", bzhan.contains("B站"))
    }

    @Test
    fun doublePinyinMixedWord() = withEngine("zheguang_flypy") { engine ->
        val dr = engine.candidatesAll("dolaamg")
        println("MIXED[flypy dolaamg] ${dr.take(12)}")
        assertTrue("小鹤 dolaamg 应出 哆啦A梦：$dr", dr.contains("哆啦A梦"))

        val bzhan = engine.candidatesAll("bvj")
        println("MIXED[flypy bvj] ${bzhan.take(12)}")
        assertTrue("小鹤 bvj 应出 B站：$bzhan", bzhan.contains("B站"))
    }

    @Test
    fun nineKeyEnglish() = withEngine("zheguang_t9") { engine ->
        val list = engine.candidatesAll("43556")
        println("MIXED[t9 43556] ${list.take(12)}")
        assertTrue("九键 43556 应出 hello：$list", list.contains("hello"))

        // 九键只出整码命中，短数字码不该带出英文补全
        val short = engine.candidatesAll("435")
        println("MIXED[t9 435] ${short.take(12)}")
        assertFalse("九键不该出 hellos 这种补全：$short", short.contains("hellos"))
        assertFalse("九键 435 不该出 hello：$short", short.contains("hello"))
    }
}
