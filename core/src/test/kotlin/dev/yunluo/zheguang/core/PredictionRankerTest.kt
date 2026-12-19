// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import dev.yunluo.zheguang.core.PredictionRanker.Candidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PredictionRankerTest {
    @Test
    fun `联想固定首选且同一次推理能把第九位的词提到首屏`() {
        val words = listOf("证", "吗", "我", "工资", "钱", "啊", "了", "吧", "奖金")
        val candidates = words.map { Candidate(it, 1.0) }
        val ranked = PredictionRanker.rerankNextWords("等我领了", candidates) { context, batch ->
            assertEquals("等我领了", context)
            assertEquals(words, batch)
            floatArrayOf(-10f, -6f, -6f, -1f, -3f, -7f, -8f, -9f, -2f)
        }
        assertEquals(listOf("证", "工资", "奖金", "钱", "吗", "我", "啊", "了", "吧"), ranked.map { it.word })
    }

    @Test
    fun `模型需要更大分差才能超过融合权重高的词`() {
        val candidates = PredictionFusion.mergeScored(
            contexts = emptyList(),
            rime = listOf("工资", "奖金", "钱"),
            personal = null,
            wholeWord = true,
        )
        val ranked = PredictionRanker.rerankNextWords("等我领了", candidates) { _, _ ->
            floatArrayOf(-4f, -3f, -2f)
        }
        assertSame(candidates, ranked)
    }

    @Test
    fun `只有首屏外的顺序变化时跳过刷新`() {
        val candidates = listOf("一", "二", "三", "四", "五", "六", "七").map { Candidate(it, 1.0) }
        val ranked = PredictionRanker.rerankNextWords("上文", candidates) { _, _ ->
            floatArrayOf(-1f, -2f, -3f, -4f, -5f, -9f, -6f)
        }
        assertSame(candidates, ranked)
    }

    @Test
    fun `联想批次同时限制词数和总字数，批次外的词保持原位`() {
        for ((word, limit) in listOf("词" to 16, "长词组" to 10)) {
            val candidates = List(20) { Candidate(word, 1.0) }
            val ranked = PredictionRanker.rerankNextWords("上文", candidates) { _, batch ->
                assertEquals(limit, batch.size)
                FloatArray(limit) { it.toFloat() }
            }
            assertSame(candidates[limit - 1], ranked[1])
            assertSame(candidates[limit], ranked[limit])
        }
    }

    @Test
    fun `联想缺上文或候选不足时跳过打分，超时异常和微小分差沿用原序`() {
        val words = listOf("好的", "啊", "吧").map { Candidate(it, 1.0) }
        assertEquals(words, PredictionRanker.rerankNextWords("", words) { _, _ -> error("缺上文") })
        assertEquals(words.take(2), PredictionRanker.rerankNextWords("我", words.take(2)) { _, _ -> error("仅两个词") })
        for (scores in listOf(null, floatArrayOf(1f), floatArrayOf(0f, 0f, Float.NaN), floatArrayOf(0f, 0f, 0.3f))) {
            assertSame(words, PredictionRanker.rerankNextWords("我", words) { _, _ -> scores })
        }
    }

    private fun signal(weight: Double, vararg entries: Pair<String, Double>) =
        PredictionRanker.Signal(weight, entries.toList())

    @Test
    fun `两路都支撑的词排在单路高分之前`() {
        val ranked = PredictionRanker.rank(
            listOf(
                signal(1.0, "甲" to 1.0, "乙" to 0.5),
                signal(0.8, "乙" to 1.0, "丙" to 0.5),
            ),
            3,
        )
        // 乙：0.8 + 0.5 = 1.3，甲：1.0，丙：0.4
        assertEquals(listOf("乙", "甲", "丙"), ranked)
    }

    @Test
    fun `多路叠加能压过单路的最高分`() {
        val ranked = PredictionRanker.rank(
            listOf(
                signal(1.0, "甲" to 1.0),
                signal(0.8, "乙" to 1.0),
                signal(2.0, "乙" to 0.9),
            ),
            2,
        )
        assertEquals("乙", ranked.first())
    }

    @Test
    fun `单路时保持路内顺序`() {
        val ranked = PredictionRanker.rank(
            listOf(signal(1.0, "一" to 3.0, "二" to 2.0, "三" to 1.0)),
            8,
        )
        assertEquals(listOf("一", "二", "三"), ranked)
    }

    @Test
    fun `原始分的量纲不影响结果`() {
        val small = PredictionRanker.rank(listOf(signal(1.0, "一" to 0.001, "二" to 0.002)), 2)
        val large = PredictionRanker.rank(listOf(signal(1.0, "一" to 10.0, "二" to 20.0)), 2)
        assertEquals(small, large)
        assertEquals(listOf("二", "一"), small)
    }

    @Test
    fun `空信号与零权重被忽略`() {
        val ranked = PredictionRanker.rank(
            listOf(
                PredictionRanker.Signal(1.0, emptyList()),
                signal(0.0, "甲" to 1.0),
                signal(1.0, "乙" to 1.0),
            ),
            8,
        )
        assertEquals(listOf("乙"), ranked)
    }

    @Test
    fun `重词只出现一次`() {
        val ranked = PredictionRanker.rank(
            listOf(signal(1.0, "甲" to 1.0), signal(1.0, "甲" to 1.0)),
            8,
        )
        assertEquals(listOf("甲"), ranked)
    }

    @Test
    fun `超过上限时截断`() {
        val ranked = PredictionRanker.rank(
            listOf(signal(1.0, "一" to 3.0, "二" to 2.0, "三" to 1.0)),
            2,
        )
        assertEquals(2, ranked.size)
        assertTrue(ranked.containsAll(listOf("一", "二")))
    }

    @Test
    fun `mergeDetailed 统计各路来源并标记个人学习词软保护`() {
        val personal = object : PredictionFusion.Personal {
            override fun observations(context: String): Int = if (context == "我们") 5 else 0
            override fun candidateScores(context: String): List<Pair<String, Int>> =
                if (context == "我们") listOf("去吃" to 4, "回家" to 1) else emptyList()
        }
        val res = PredictionFusion.mergeDetailed(
            contexts = listOf("我们"),
            rime = listOf("明天", "一起"),
            personal = personal,
            wholeWord = true,
            config = PredictionFusion.Config(useContinuation = false, useStatic = false),
        )
        assertEquals(2, res.sourceCounts[PredictionSource.PERSONAL])
        assertEquals(2, res.sourceCounts[PredictionSource.RIME])
        val personalCand = res.candidates.first { it.word == "去吃" }
        assertTrue(personalCand.personalBoosted)
        assertTrue(PredictionSource.PERSONAL in personalCand.sources)
    }

    @Test
    fun `rerankNextWordsDetailed 拒绝非汉字并支持软保护和显式换首选门槛`() {
        val mixed = listOf(
            Candidate("好的", 1.0),
            Candidate("hello", 1.0),
            Candidate("明天", 1.0),
        )
        var called = false
        val skipped = PredictionRanker.rerankNextWordsDetailed("我们", mixed) { _, _ ->
            called = true
            floatArrayOf(-5f, -1f, -1f)
        }
        assertTrue(!called && !skipped.modelCalled && skipped.modelResult == "skipped")

        // 软保护：个人学习词获得 +0.25 奖励，抵御小幅模型劣势
        val softProtect = listOf(
            Candidate("默认", 1.0),
            Candidate("常打", 1.0, setOf(PredictionSource.PERSONAL), personalBoosted = true),
            Candidate("普通", 1.0),
        )
        val softRes = PredictionRanker.rerankNextWordsDetailed("我们来聊聊", softProtect) { _, _ ->
            // 普通仅比常打高 0.4 -> 加权后 0.4*0.4 = 0.16 < 0.25 保护奖励，常打仍排在普通前面
            floatArrayOf(-1.0f, -2.0f, -1.6f)
        }
        assertEquals(listOf("默认", "常打", "普通"), softRes.candidates.map { it.word })

        // allowTopSwap = true 且显式传 3.5 / 0.8 时，分差未达 3.5 -> 不换首选
        val noSwap = PredictionRanker.rerankNextWordsDetailed(
            context = "我们来聊聊",
            candidates = listOf(Candidate("默认", 1.0), Candidate("更好", 1.0), Candidate("其次", 1.0)),
            allowTopSwap = true,
            topSwapMinModelDelta = 3.5f,
            topSwapCombinedDelta = 0.8,
        ) { _, _ -> floatArrayOf(-4.0f, -1.0f, -3.5f) }
        assertTrue(!noSwap.topSwapped)
        assertEquals("默认", noSwap.candidates.first().word)

        // allowTopSwap = true 且默认 swap_d22 (2.2 / 0.5) 下，3.0 模型分差与 1.2 综合分差可换首选
        val swappedDefault = PredictionRanker.rerankNextWordsDetailed(
            context = "我们来聊聊",
            candidates = listOf(Candidate("默认", 1.0), Candidate("更好", 1.0), Candidate("其次", 1.0)),
            allowTopSwap = true,
        ) { _, _ -> floatArrayOf(-4.0f, -1.0f, -3.5f) }
        assertTrue(swappedDefault.topSwapped)
        assertEquals("promoted", swappedDefault.modelResult)
        assertEquals("更好", swappedDefault.candidates.first().word)

        // allowTopSwap = true 且分差未达默认 2.2 -> 不换首选
        val noSwapDefault = PredictionRanker.rerankNextWordsDetailed(
            context = "我们来聊聊",
            candidates = listOf(Candidate("默认", 1.0), Candidate("更好", 1.0), Candidate("其次", 1.0)),
            allowTopSwap = true,
        ) { _, _ -> floatArrayOf(-3.0f, -1.0f, -2.5f) }
        assertTrue(!noSwapDefault.topSwapped)
        assertEquals("默认", noSwapDefault.candidates.first().word)

        // 首选带个人学习保护时，即使模型分差远超阈值也不换首选
        val personalProtected = PredictionRanker.rerankNextWordsDetailed(
            context = "我们来聊聊",
            candidates = listOf(
                Candidate("常打", 1.0, setOf(PredictionSource.PERSONAL), personalBoosted = true),
                Candidate("更好", 1.0),
                Candidate("其次", 1.0),
            ),
            allowTopSwap = true,
        ) { _, _ -> floatArrayOf(-6.0f, -0.5f, -5.0f) }
        assertTrue(!personalProtected.topSwapped)
        assertEquals("常打", personalProtected.candidates.first().word)

        // allowTopSwap = true 且分差 > 3.5 且综合领先 > 0.8 -> 换首选
        val swapped = PredictionRanker.rerankNextWordsDetailed(
            context = "我们来聊聊",
            candidates = listOf(Candidate("默认", 1.0), Candidate("更好", 1.0), Candidate("其次", 1.0)),
            allowTopSwap = true,
            topSwapMinModelDelta = 3.5f,
            topSwapCombinedDelta = 0.8,
        ) { _, _ -> floatArrayOf(-5.5f, -1.0f, -4.5f) }
        assertTrue(swapped.topSwapped)
        assertEquals("promoted", swapped.modelResult)
        assertEquals("更好", swapped.candidates.first().word)
    }
}
