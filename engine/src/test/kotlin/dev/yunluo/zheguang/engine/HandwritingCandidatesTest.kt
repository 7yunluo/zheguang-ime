// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HandwritingCandidatesTest {

    @Test
    fun `candidates come out by score without duplicates`() {
        val raw = listOf(
            HandwritingCandidate("是", 0.4f),
            HandwritingCandidate("时", 0.7f),
            HandwritingCandidate("是", 0.3f),
            HandwritingCandidate("", 0.9f),
            HandwritingCandidate("事", 0.5f),
        )
        // 是 的概率在首选的 50% 以内，且常用度远高于时/事，重排后它排第一
        assertEquals(listOf("是", "时", "事"), HandwritingCandidates.assemble(raw))
    }

    @Test
    fun `common characters win among close candidates`() {
        // 曰 的概率更高，但 日 常用得多，重排后 日 要排第一
        val raw = listOf(HandwritingCandidate("曰", 0.56f), HandwritingCandidate("日", 0.40f))
        assertEquals("日", HandwritingCandidates.assemble(raw).first())
        // 概率差一倍以上时不动：模型很确定的结果不能被常用度顶掉
        val clear = listOf(HandwritingCandidate("曰", 0.9f), HandwritingCandidate("日", 0.05f))
        assertEquals("曰", HandwritingCandidates.assemble(clear).first())
    }

    @Test
    fun `limit is respected and never collapses to empty`() {
        val raw = (0 until 20).map { HandwritingCandidate("字$it", 1f - it * 0.01f) }
        assertEquals(HandwritingCandidates.MAX_CANDIDATES, HandwritingCandidates.assemble(raw).size)
        assertEquals(1, HandwritingCandidates.assemble(raw, limit = 0).size)
        assertEquals(3, HandwritingCandidates.assemble(raw, limit = 3).size)
    }

    @Test
    fun `no candidates stay empty`() {
        assertTrue(HandwritingCandidates.assemble(emptyList()).isEmpty())
        assertTrue(HandwritingCandidates.assemble(listOf(HandwritingCandidate(" ", 0.9f))).isEmpty())
    }

    @Test
    fun `fused candidates discount the other stroke orders`() {
        val original = listOf(HandwritingCandidate("十", 0.30f), HandwritingCandidate("干", 0.25f))
        val reversed = listOf(HandwritingCandidate("千", 0.40f), HandwritingCandidate("十", 0.10f))
        val fused = HandwritingCandidates.fuse(listOf(original, reversed))
        // 千 0.40 打六折只有 0.24，压不过原序的 0.30
        assertEquals("十", fused.first().text)
        val thousand = fused.first { it.text == "千" }.score
        assertTrue(kotlin.math.abs(thousand - 0.24f) < 1e-4f, "千 的分数应打折，实际 $thousand")
    }

    @Test
    fun `another stroke order wins when it is much more confident`() {
        val original = listOf(HandwritingCandidate("十", 0.30f))
        val reversed = listOf(HandwritingCandidate("千", 0.95f))
        assertEquals("千", HandwritingCandidates.fuse(listOf(original, reversed)).first().text)
    }

    @Test
    fun `rare candidate never displaces the model head`() {
        val model = listOf(
            HandwritingCandidate("你", 0.14f),
            HandwritingCandidate("泳", 0.10f),
            HandwritingCandidate("绿", 0.07f),
            HandwritingCandidate("偷", 0.03f),
        )
        // 异体字「伱」的模板和「你」几乎一样，分数换算后能到 0.4——但它只能排在模型前三之后
        val merged = HandwritingCandidates.rank(model + HandwritingCandidate("伱", 0.4f, rare = true))
        assertEquals("你", merged.first().text)
        assertEquals(3, merged.indexOfFirst { it.text == "伱" }, "生僻字只能排在模型前三之后：${merged.map { it.text }}")
        // 分数按新序抄模型那串降序分，后面的重排与切分判据才不会被搅乱
        assertTrue(merged.zipWithNext().all { (a, b) -> a.score >= b.score })
    }

    @Test
    fun `rare candidate weaker than the model head stays after it`() {
        val model = listOf(
            HandwritingCandidate("是", 0.9f),
            HandwritingCandidate("时", 0.8f),
            HandwritingCandidate("事", 0.7f),
            HandwritingCandidate("十", 0.6f),
        )
        val merged = HandwritingCandidates.rank(model + HandwritingCandidate("犇", 0.2f, rare = true))
        assertEquals(listOf("是", "时", "事", "犇", "十"), merged.map { it.text })
    }

    @Test
    fun `fuse of nothing stays empty`() {
        assertTrue(HandwritingCandidates.fuse(emptyList()).isEmpty())
        assertTrue(HandwritingCandidates.fuse(listOf(emptyList())).isEmpty())
    }
}
