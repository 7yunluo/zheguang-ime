// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals

class ContextReorderTest {

    private val spellings = mapOf(
        "是" to "shi",
        "事" to "shi",
        "市" to "shi",
        "吃饭" to "chi fan",
        "迟到" to "chi dao",
        "词" to "ci",
    )

    private fun reorder(
        candidates: List<String>,
        evidence: Map<String, Double> = emptyMap(),
    ): List<String> = ContextReorder.reorder(
        candidates,
        { spellings[it].orEmpty() },
        { evidence[it] ?: 0.0 },
    )

    @Test
    fun `同读音组里有上文证据的提到组内最前`() {
        val ordered = reorder(listOf("是", "事", "市", "词"), mapOf("市" to 0.6))
        assertEquals(listOf("市", "是", "事", "词"), ordered)
    }

    @Test
    fun `没有证据时顺序原样不动`() {
        val candidates = listOf("是", "事", "市", "词")
        assertEquals(candidates, reorder(candidates))
    }

    @Test
    fun `第一候选换了同读音的词时读音不变`() {
        val candidates = listOf("是", "事", "市")
        val ordered = reorder(candidates, mapOf("市" to 1.0))
        assertEquals("市", ordered.first())
        assertEquals(spellings["是"], spellings[ordered.first()])
        assertEquals(candidates.size, ordered.size)
        assertEquals(candidates.toSet(), ordered.toSet())
    }

    @Test
    fun `证据分高的排在同组更前`() {
        val ordered = reorder(listOf("是", "事", "市"), mapOf("市" to 0.2, "事" to 0.9))
        assertEquals(listOf("事", "市", "是"), ordered)
    }

    @Test
    fun `不同读音的候选不会互相挪动`() {
        val ordered = reorder(listOf("是", "吃饭", "词"), mapOf("词" to 1.0))
        // 词 自成一组的唯一成员，组内没有可换的位置
        assertEquals(listOf("是", "吃饭", "词"), ordered)
    }

    @Test
    fun `取不到读音的候选原地不动`() {
        val ordered = ContextReorder.reorder(
            listOf("是", "生僻", "事"),
            { spellings[it].orEmpty() },
            { if (it == "生僻") 1.0 else 0.0 },
        )
        assertEquals(listOf("是", "生僻", "事"), ordered)
    }

    @Test
    fun `组内没有重复时整表原样返回`() {
        val candidates = listOf("是", "吃饭", "词")
        assertEquals(candidates, reorder(candidates, mapOf("吃饭" to 1.0)))
    }

    @Test
    fun `跨读音同字数整词在强上文预测下前移且不越过置顶词`() {
        val localSpellings = mapOf(
            "专词" to "fa zhi",
            "负责" to "fu ze",
            "发自" to "fa zi",
            "发展" to "fa zhan",
            "发" to "fa",
        )
        val ordered = ContextReorder.reorderWithWholeWordBoost(
            candidates = listOf("专词", "负责", "发自", "发展", "发"),
            expectedSyllables = 2,
            pinned = setOf("专词"),
            spellingOf = { localSpellings[it].orEmpty() },
            evidence = { if (it == "发展") 0.35 else 0.0 },
        )
        assertEquals(listOf("专词", "发展", "负责", "发自", "发"), ordered)
    }
}
