// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yunluo.zheguang.engine.NineKeySyllables
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 诊断：自定义短语（造词）与 rime 用户词典能不能让「打过的人名」下次出来。
 *
 * 结果用 `USERDICT[` 打到 stdout。
 */
@RunWith(AndroidJUnit4::class)
class RimeUserPhraseDiagTest {

    private fun engine(schema: String): RimeEngine {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = RimeEngine.createOrNull(context) ?: error("engine null：${RimeEngine.lastFailure}")
        check(engine.switchSchema(schema))
        return engine
    }

    @Test
    fun customPhraseShowsUp() {
        for ((schema, code) in listOf("zheguang_pinyin" to "lizhiyan", "zheguang_flypy" to "liviyj")) {
            val engine = engine(schema)
            println("USERDICT[$schema before] ${engine.candidates(code).take(8)}")
            engine.reset()
            engine.setCustomPhrases("李织烟\tli zhi yan\t1\n")
            println("USERDICT[$schema after] ${engine.candidates(code).take(8)}")
            engine.reset()
            engine.close()
        }
    }

    @Test
    fun nineKeyCustomPhraseShowsUp() {
        val digits = listOf("li", "zhi", "yan").joinToString("") { NineKeySyllables.code(it) }
        assertEquals("54944926", digits)
        val engine = engine("zheguang_t9")
        engine.reset()
        engine.setCustomPhrases("李织烟\tli zhi yan\t1\n")
        // 数字码（全数字输入）与两种字母码（逐音节确认后发字母）都要排在第一条
        for (code in listOf(digits, "li'zhi'yan", "lizhiyan")) {
            val all = engine.candidatesAll(code)
            println("USERDICT[zheguang_t9 $code] rank=${all.indexOf("李织烟")} ${all.take(8)}")
            assertEquals("$code 应首条命中自定义短语：${all.take(8)}", "李织烟", all.firstOrNull())
            engine.reset()
        }
        engine.close()
    }

    @Test
    fun rimeLearnsPartialPicks() {
        for ((schema, pieces) in listOf(
            "zheguang_pinyin" to listOf("李" to "li", "织" to "zhi", "烟" to "yan"),
            "zheguang_flypy" to listOf("王" to "wh", "坤" to "ky", "源" to "yr"),
            "zheguang_t9" to listOf("赵" to "9426", "坤" to "586", "源" to "9826"),
        )) {
            val engine = engine(schema)
            val code = pieces.joinToString("") { it.second }
            val word = pieces.joinToString("") { it.first }
            val before = engine.candidates(code)
            println("USERDICT[$schema learn before] ${before.take(8)}")
            engine.reset()
            // 服务层的部分选字：每段先在独立组字里出过候选，最后整串重放给 rime
            for ((_, input) in pieces) engine.candidates(input)
            engine.reset()
            val ok = engine.commitPieces(pieces)
            val after = engine.candidates(code)
            println("USERDICT[$schema learn after ok=$ok] ${after.take(8)}")
            engine.reset()
            engine.close()
            assertTrue("$schema 重放应成功", ok)
            assertEquals("$schema 造的词应排第一：$after", word, after.firstOrNull())
        }
    }
}
