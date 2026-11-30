// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 九键数字方案：字母码与数字码并存，菜单里能按音节读法（字母）查。
 */
@RunWith(AndroidJUnit4::class)
class RimeNineKeyBoundaryTest {

    @Test
    fun lettersAndDigitsShareTheSameSyllables() {
        val engine = createEngine()
        try {
            // 纯数字手感不变
            val digits = engine.candidates("64426")
            println("T9[64426] ${digits.take(8)}")
            assertEquals("你好", digits.first())

            // 已确认音节发字母：xi 和 zi 必须走出不同候选
            engine.reset()
            val xi = engine.candidates("xi'26")
            println("T9[xi'26] ${xi.take(8)}")
            engine.reset()
            val zi = engine.candidates("zi'26")
            println("T9[zi'26] ${zi.take(8)}")
            assertTrue(xi.isNotEmpty() && zi.isNotEmpty())
            assertNotEquals(xi.first(), zi.first())

            // 长句的语法模型照旧：整串数字一次出「你好今天」
            engine.reset()
            val sentence = engine.candidates("644265468426")
            println("T9[644265468426] ${sentence.take(3)}")
            assertEquals("你好今天", sentence.first())

            // 同码音节 an / ao 也要给不同候选
            engine.reset()
            val an = engine.candidates("an")
            engine.reset()
            val ao = engine.candidates("ao")
            assertNotEquals(an.first(), ao.first())

            // 全确认之后直接发字母：xi'an 能出西安
            engine.reset()
            val split = engine.candidates("xi'an")
            println("T9[xi'an] ${split.take(8)}")
            assertTrue("西安" in split.take(8))
            engine.reset()
            val joined = engine.candidates("xian")
            assertTrue("西安" !in joined.take(8))
        } finally {
            engine.close()
        }
    }

    /** 逐键耗时：数字串、字母段、长句各量一遍。 */
    @Test
    fun keyLatency() {
        val engine = createEngine()
        try {
            for (input in listOf("6", "64", "64426", "xi'26", "644265468426", "xi'5426'8426")) {
                engine.reset()
                engine.candidates(input)
                val start = android.os.SystemClock.elapsedRealtime()
                repeat(20) { index ->
                    engine.reset()
                    engine.candidates(input)
                }
                val per = (android.os.SystemClock.elapsedRealtime() - start) / 20.0
                println("T9LAT[$input] ${"%.1f".format(per)}ms")
            }
        } finally {
            engine.close()
        }
    }

    private fun createEngine(): RimeEngine =
        RimeEngine.createOrNull(InstrumentationRegistry.getInstrumentation().targetContext)
            ?.also { check(it.switchSchema("zheguang_t9")) }
            ?: error("engine null: ${RimeEngine.lastFailure}")
}
