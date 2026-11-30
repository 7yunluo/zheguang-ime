// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PredictionFeedbackTest {

    @Test
    fun `没记录过的词不受影响`() {
        assertEquals(1.0, PredictionFeedback.empty().multiplier("早上", "好"))
    }

    @Test
    fun `摆够次数没人点的词降到 0`() {
        val feedback = PredictionFeedback.empty()
        repeat(PredictionFeedback.MIN_SHOWN_TO_DEMOTE) { feedback.recordShown("早上", listOf("起来")) }
        assertEquals(0.0, feedback.multiplier("早上", "起来"))
    }

    @Test
    fun `没摆够次数还是 1`() {
        val feedback = PredictionFeedback.empty()
        repeat(PredictionFeedback.MIN_SHOWN_TO_DEMOTE - 1) { feedback.recordShown("早上", listOf("起来")) }
        assertEquals(1.0, feedback.multiplier("早上", "起来"))
    }

    @Test
    fun `点过的词加分`() {
        val feedback = PredictionFeedback.empty()
        repeat(4) { feedback.recordShown("早上", listOf("好")) }
        feedback.recordClick("早上", "好")
        val multiplier = feedback.multiplier("早上", "好")
        assertTrue(multiplier > 1.0, "点过应该加分，实际 $multiplier")
    }

    @Test
    fun `只看自己那个上文`() {
        val feedback = PredictionFeedback.empty()
        repeat(PredictionFeedback.MIN_SHOWN_TO_DEMOTE) { feedback.recordShown("晚上", listOf("好")) }
        assertEquals(0.0, feedback.multiplier("晚上", "好"))
        assertEquals(1.0, feedback.multiplier("早上", "好"))
    }

    @Test
    fun `统计能报出曝光与点击`() {
        val feedback = PredictionFeedback.empty()
        feedback.recordShown("早上", listOf("好", "起来"))
        feedback.recordClick("早上", "好")
        assertEquals(2 to 1, feedback.stats("早上"))
    }

    @Test
    fun `落盘与读回一致`() {
        val feedback = PredictionFeedback.empty()
        feedback.recordShown("早上", listOf("好", "起来"))
        feedback.recordClick("早上", "好")
        val restored = PredictionFeedback.parse(feedback.toText())
        assertEquals(feedback.toText(), restored.toText())
        assertEquals(feedback.multiplier("早上", "好"), restored.multiplier("早上", "好"))
    }

    @Test
    fun `每行最多留固定条数，先踢没点过的`() {
        val feedback = PredictionFeedback.empty()
        val words = (1..PredictionFeedback.MAX_WORDS_PER_CONTEXT + 4).map { "词$it" }
        // 先点过一条，再摆一大批：裁剪时点过的那条必须留下
        feedback.recordClick("上文", "词1")
        feedback.recordShown("上文", words)
        val kept = PredictionFeedback.parse(feedback.toText())
        assertEquals(
            PredictionFeedback.MAX_WORDS_PER_CONTEXT,
            kept.toText().trim().lines().size,
        )
        // 点过的那个一定还在
        assertTrue(kept.multiplier("上文", "词1") > 1.0)
    }
}
