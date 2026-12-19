// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yunluo.zheguang.core.ModelContext
import dev.yunluo.zheguang.handwriting.SentenceGuessEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 随包真实 `lm_step.ort` + `rerank-vocab.json` + `rerank-model.json` 端侧验证。 */
@RunWith(AndroidJUnit4::class)
class RerankerRealModelTest {

    @Test
    fun scoresValidContextsAndRejectsOov() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        SentenceGuessEngine.warmupRanking(context)
        val words = listOf("实施", "事实", "试试")
        val contexts = listOf(
            "",
            "我们要认真地尊重",
            "才讨论了实验结果我们现在应该尊重",
            "进展大家一致认为在汇报之前一定要认真核对数据确保每一个结论都符合",
            "非常好我们去了海边的咖啡店一边看着远处的海浪一边讨论新版本的设计方案大家最后一致同意在正式发布前先把测试做好认真核对并且始终尊重",
        )
        for (rawCtx in contexts) {
            val ctx = ModelContext.extractForReranker(editorContext = rawCtx, recentChinese = null)
            val scores = SentenceGuessEngine.rank(ctx, words)
            assertNotNull("Expected finite scores for ctxLen=${ctx.length}", scores)
            assertEquals(words.size, scores!!.size)
            assertTrue("Non-finite score for ctxLen=${ctx.length}", scores.all { it.isFinite() })
        }
        val oovScores = SentenceGuessEngine.rank("这是", listOf("𠀀", "与", "于"))
        assertNull("Expected null on OOV candidate", oovScores)

        // KV Cache 路径稳定性与递增/回退/换句校验
        val incContexts = listOf(
            "才讨论了实验结果我们现在应该尊重",
            "才讨论了实验结果我们现在应该尊重并且认真",
            "进展大家一致认为在汇报之前一定要认真核对数据确保每一个结论都符合",
            "非常好我们去了海边的咖啡店一边看着远处的海浪一边讨论新版本的设计方案大家最后一致同意在正式发布前先把测试做好认真核对并且始终尊重",
            "进展大家一致认为在汇报之前一定要认真核对数据确保每一个结论都符合",
            "今天晚上打算和朋友去吃火锅顺便看电影",
        )
        for (ctx in incContexts) {
            val multi = SentenceGuessEngine.rank(ctx, words)
            assertNotNull("Expected multi scores for len=${ctx.length}", multi)
            assertTrue(multi!!.all { it.isFinite() })
            val single = SentenceGuessEngine.rank(ctx, listOf("是", "时", "事", "十"))
            assertNotNull("Expected 1-char scores for len=${ctx.length}", single)
            assertEquals(4, single!!.size)
            assertTrue(single.all { it.isFinite() })
        }
    }
}
