// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yunluo.zheguang.core.CorrectionStrength
import dev.yunluo.zheguang.engine.BarCandidates
import dev.yunluo.zheguang.engine.Correction
import dev.yunluo.zheguang.engine.DoublePinyin
import dev.yunluo.zheguang.engine.DoublePinyinScheme
import dev.yunluo.zheguang.engine.GuessInputKind
import dev.yunluo.zheguang.engine.SentenceRanking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SentenceRankingTest {
    @Test
    fun longSentencesAndNeighborKeys() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = RimeEngine.createOrNull(context) ?: error(RimeEngine.lastFailure.toString())
        try {
            engine.warmDictionaryWords()
            val deadline = android.os.SystemClock.elapsedRealtime() + 20_000
            while (engine.sentenceLexicon == null && android.os.SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(25)
            }
            val dictionary = checkNotNull(engine.sentenceLexicon)
            val cases = listOf(
                "qi shi wo xiang ming tian chu qu wan" to "其实我想明天出去玩",
                "wo lai shi shi kan" to "我来试试看",
                "wo xiang lai shi shi kan" to "我想来试试看",
                "zhu yao hai shi kan zi ji ba" to "主要还是看自己吧",
                "zai gei wo yi ba" to "再给我一把",
            )
            val schemes = mapOf(
                "zheguang_flypy" to DoublePinyinScheme.XIAOHE,
                "zheguang_ziranma" to DoublePinyinScheme.ZIRANMA,
                "zheguang_microsoft" to DoublePinyinScheme.MICROSOFT,
                "zheguang_pinyin" to null,
            )
            for ((schema, scheme) in schemes) {
                assertTrue(engine.switchSchema(schema))
                val dp = scheme != null
                if (dp) engine.setCorrectionConfig(Correction.encodeNeighbors(Correction.defaultNeighbors, unreadableOnly = true), "n", "careful")
                else engine.setCorrectionConfig("", "", "")
                fun checkInput(code: String, target: String, typo: Boolean = false) {
                    engine.reset()
                    val raw = engine.candidates(code, 40)
                    val bar = BarCandidates.assemble(raw, code, !dp, false, true)
                    val reading = engine.spellingOf(bar.first())
                    val result = SentenceRanking.refine(
                        bar, code, reading, dictionary,
                        if (dp) GuessInputKind.DOUBLE_PINYIN else GuessInputKind.FULL_PINYIN,
                        scheme ?: DoublePinyinScheme.XIAOHE, CorrectionStrength.CAREFUL,
                    )
                    val visible = result?.candidates ?: bar
                    assertEquals("$schema $code reading=$reading raw=" + raw.take(3), target, visible.first())
                    if (typo) {
                        assertTrue(visible.contains(bar.first()))
                        assertEquals(code.replace("mktk", "mktm"), result?.correctedCode)
                        assertTrue(result!!.reading.contains("ming'tian"))
                    }
                }
                for ((reading, expected) in cases) {
                    val code = if (scheme == null) reading.replace(" ", "") else DoublePinyin.encode(reading.split(' '), scheme)
                    checkInput(code, expected)
                }
                if (scheme == DoublePinyinScheme.XIAOHE) {
                    checkInput("qiuiwoxlmktkiuquwj", "其实我想明天出去玩", typo = true)
                    checkInput("qiuiwoxlmktkiuquwjyixx", "其实我想明天出去玩一下", typo = true)
                    checkInput("mktkdeliui", "明廷的历史")
                }
            }
        } finally {
            engine.close()
        }
    }
}
