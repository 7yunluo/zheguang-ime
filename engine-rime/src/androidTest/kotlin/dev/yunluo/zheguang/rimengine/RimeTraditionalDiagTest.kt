// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yunluo.zheguang.engine.CandidateOrder
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 验证 `simplifier@traditional` 能把候选与联想转成繁体。 */
@RunWith(AndroidJUnit4::class)
class RimeTraditionalDiagTest {

    private fun engine(): RimeEngine {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = RimeEngine.createOrNull(context) ?: error("engine null：${RimeEngine.lastFailure}")
        assertTrue("应能切到全拼方案", engine.switchSchema("zheguang_pinyin"))
        return engine
    }

    @Test
    fun traditionalCandidates() {
        val engine = engine()
        engine.setEmojiEnabled(false)
        engine.setTraditionalEnabled(false)

        val simplified = engine.setInput("shu")
        println("TRAD[shu, off] ${simplified.take(12)}")
        assertTrue("简体模式应出「书」：$simplified", simplified.contains("书"))

        engine.setTraditionalEnabled(true)
        val traditional = engine.setInput("shu")
        println("TRAD[shu, on] ${traditional.take(12)}")
        assertTrue("繁体模式应出「書」：$traditional", traditional.contains("書"))
        assertTrue("候选注释里的拼写提示应保留", engine.spellingOf("書").isNotEmpty())

        val phrase = engine.setInput("toufa")
        println("TRAD[toufa, on] ${phrase.take(12)}")
        assertTrue("词组应按 STPhrases 转成「頭髮」：$phrase", phrase.contains("頭髮"))

        val probe = engine.probe("shu")
        println("TRAD[probe shu, on] ${probe.take(12)}")
        assertTrue("纠错 probe 会话也应出繁体：$probe", probe.contains("書"))

        engine.setTraditionalEnabled(false)
        val back = engine.setInput("shu")
        assertTrue("关掉后应回到简体：$back", back.contains("书"))
    }

    @Test
    fun emojiStillWorksInTraditionalMode() {
        val engine = engine()
        engine.setEmojiEnabled(true)
        engine.setTraditionalEnabled(true)
        val list = engine.setInput("shu")
        println("TRAD[shu, emoji+trad] ${list.take(12)}")
        assertTrue("繁体模式下仍应有「書」：$list", list.contains("書"))
        assertTrue("繁体模式下 emoji 候选仍应存在：$list", list.any { CandidateOrder.isEmoji(it) })
    }

    @Test
    fun predictionsUseTraditional() {
        val engine = engine()
        engine.setEmojiEnabled(false)
        engine.setPredictionEnabled(true)
        engine.setTraditionalEnabled(true)

        engine.setInput("zhongguo")
        val candidates = engine.candidates("zhongguo")
        println("TRAD[zhongguo candidates] ${candidates.take(12)}")
        engine.selectCandidate("中國", "zhongguo")
        val predictions = engine.predictions()
        println("TRAD[predict after 中國] n=${predictions.size} $predictions")
        assertTrue("上屏「中國」后应有联想候选：$predictions", predictions.isNotEmpty())
        assertFalse("联想候选不应再出现简体「国」：$predictions", predictions.any { it.contains("国") })
    }
}
