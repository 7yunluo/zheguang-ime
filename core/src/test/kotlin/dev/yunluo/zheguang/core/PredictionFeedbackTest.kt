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
    fun `摆够次数没人点的词平滑降权但不永久硬杀归零`() {
        val feedback = PredictionFeedback.empty()
        val now = 1_700_000_000L
        repeat(PredictionFeedback.MIN_SHOWN_TO_DEMOTE) {
            feedback.recordShown("早上", listOf("起来"), nowSec = now)
        }
        val mult = feedback.multiplier("早上", "起来", nowSec = now)
        assertTrue(mult < 0.5, "高曝光未点击应显著降权，实际 $mult")
        assertTrue(mult >= PredictionFeedback.MIN_MULTIPLIER, "绝不应硬杀至 0，应不低于软底限，实际 $mult")
    }

    @Test
    fun `少量未点击曝光平滑略微降权且远高于软底限`() {
        val feedback = PredictionFeedback.empty()
        val now = 1_700_000_000L
        feedback.recordShown("早上", listOf("起来"), nowSec = now)
        val mult = feedback.multiplier("早上", "起来", nowSec = now)
        assertTrue(mult in 0.75..0.99, "1 次曝光平滑轻微降权，实际 $mult")
    }

    @Test
    fun `点过的词按贝叶斯平滑点击率加分`() {
        val feedback = PredictionFeedback.empty()
        val now = 1_700_000_000L
        repeat(4) { feedback.recordShown("早上", listOf("好"), nowSec = now) }
        feedback.recordClick("早上", "好", nowSec = now)
        val multiplier = feedback.multiplier("早上", "好", nowSec = now)
        assertTrue(multiplier > 1.0, "点过应该加分，实际 $multiplier")
    }

    @Test
    fun `只看自己那个上文`() {
        val feedback = PredictionFeedback.empty()
        val now = 1_700_000_000L
        repeat(PredictionFeedback.MIN_SHOWN_TO_DEMOTE) {
            feedback.recordShown("晚上", listOf("好"), nowSec = now)
        }
        assertTrue(feedback.multiplier("晚上", "好", nowSec = now) < 0.5)
        assertEquals(1.0, feedback.multiplier("早上", "好", nowSec = now))
    }

    @Test
    fun `时间衰减让陈旧未点击惩罚逐步恢复`() {
        val feedback = PredictionFeedback.empty()
        val t0 = 1_700_000_000L
        repeat(PredictionFeedback.MIN_SHOWN_TO_DEMOTE) {
            feedback.recordShown("早上", listOf("起来"), nowSec = t0)
        }
        val immediate = feedback.multiplier("早上", "起来", nowSec = t0)
        val after60Days = feedback.multiplier("早上", "起来", nowSec = t0 + 60L * 86_400L)
        assertTrue(after60Days > immediate + 0.2, "60 天后惩罚应显著衰减恢复：$immediate -> $after60Days")
    }

    @Test
    fun `统计能报出曝光与点击`() {
        val feedback = PredictionFeedback.empty()
        feedback.recordShown("早上", listOf("好", "起来"))
        feedback.recordClick("早上", "好")
        assertEquals(2 to 1, feedback.stats("早上"))
    }

    @Test
    fun `落盘与读回一致且兼容旧四列格式`() {
        val now = 1_700_000_000L
        val feedback = PredictionFeedback.empty()
        feedback.recordShown("早上", listOf("好", "起来"), nowSec = now)
        feedback.recordClick("早上", "好", nowSec = now)
        val restored = PredictionFeedback.parse(feedback.toText(now), nowSec = now)
        assertEquals(feedback.multiplier("早上", "好", now), restored.multiplier("早上", "好", now), 1e-3)

        val legacy = PredictionFeedback.parse("早上\t好\t4\t1\n", nowSec = now)
        assertTrue(legacy.multiplier("早上", "好", now) > 1.0)
    }

    @Test
    fun `每行最多留固定条数，先踢没点过的`() {
        val feedback = PredictionFeedback.empty()
        val now = 1_700_000_000L
        val words = (1..PredictionFeedback.MAX_WORDS_PER_CONTEXT + 4).map { "词$it" }
        feedback.recordClick("上文", "词1", nowSec = now)
        feedback.recordShown("上文", words, nowSec = now)
        val kept = PredictionFeedback.parse(feedback.toText(now), nowSec = now)
        assertEquals(
            PredictionFeedback.MAX_WORDS_PER_CONTEXT,
            kept.toText(now).trim().lines().size,
        )
        assertTrue(kept.multiplier("上文", "词1", now) > 1.0)
    }

    @Test
    fun `clickedWords 与 decrementClick 和 clear 闭环生效`() {
        val now = 1_700_000_000L
        val feedback = PredictionFeedback.empty()
        feedback.recordShown("中", listOf("国", "文", "午"), nowSec = now)
        repeat(3) { feedback.recordClick("中", "文", nowSec = now) }
        feedback.recordClick("中", "午", nowSec = now)

        val clicked = feedback.clickedWords("中", limit = 5, nowSec = now)
        assertEquals(listOf("文", "午"), clicked.map { it.first })

        // 撤销一次误点「午」后从点击列表移除
        assertTrue(feedback.decrementClick("中", "午", nowSec = now))
        assertEquals(listOf("文"), feedback.clickedWords("中", limit = 5, nowSec = now).map { it.first })

        // 重启序列化往返保留点击记录，clear 后彻底清空
        val restored = PredictionFeedback.parse(feedback.toText(now), nowSec = now)
        assertEquals(listOf("文"), restored.clickedWords("中", limit = 5, nowSec = now).map { it.first })
        restored.clear()
        assertTrue(restored.isEmpty())
    }
}
