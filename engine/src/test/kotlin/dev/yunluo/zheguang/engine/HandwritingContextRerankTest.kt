// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.InkPoint
import dev.yunluo.zheguang.core.InkStroke
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HandwritingContextRerankTest {

    private data class ConfusableCase(
        val leftContext: String,
        val expected: String,
        val rawCandidates: List<HandwritingCandidate>,
    )

    @Test
    fun `上下文重排在形近易混字集上显著提升 Top-1 准确率超过 25 个百分点`() {
        // 构造真实手写常见形近字（视觉概率首选略偏错字，正确答案处于 0.25..0.48 视觉置信区间）
        val cases = listOf(
            ConfusableCase("自", "己", listOf(HandwritingCandidate("已", 0.56f), HandwritingCandidate("己", 0.34f), HandwritingCandidate("巳", 0.20f))),
            ConfusableCase("我已", "经", listOf(HandwritingCandidate("轻", 0.55f), HandwritingCandidate("经", 0.35f))),
            ConfusableCase("周末", "末", listOf(HandwritingCandidate("未", 0.52f), HandwritingCandidate("末", 0.36f))),
            ConfusableCase("年", "末", listOf(HandwritingCandidate("未", 0.54f), HandwritingCandidate("末", 0.35f))),
            ConfusableCase("将", "来", listOf(HandwritingCandidate("米", 0.55f), HandwritingCandidate("来", 0.36f))),
            ConfusableCase("未", "来", listOf(HandwritingCandidate("米", 0.54f), HandwritingCandidate("来", 0.35f))),
            ConfusableCase("天气真", "热", listOf(HandwritingCandidate("熟", 0.55f), HandwritingCandidate("热", 0.34f))),
            ConfusableCase("非常", "熟", listOf(HandwritingCandidate("热", 0.54f), HandwritingCandidate("熟", 0.35f))),
            ConfusableCase("太阳", "太", listOf(HandwritingCandidate("大", 0.52f), HandwritingCandidate("太", 0.35f))),
            ConfusableCase("子", "曰", listOf(HandwritingCandidate("日", 0.56f), HandwritingCandidate("曰", 0.36f))),
            ConfusableCase("生", "日", listOf(HandwritingCandidate("曰", 0.56f), HandwritingCandidate("日", 0.35f))),
            ConfusableCase("博", "士", listOf(HandwritingCandidate("土", 0.54f), HandwritingCandidate("士", 0.35f))),
            ConfusableCase("泥", "土", listOf(HandwritingCandidate("士", 0.55f), HandwritingCandidate("土", 0.34f))),
            ConfusableCase("人工智", "能", listOf(HandwritingCandidate("熊", 0.55f), HandwritingCandidate("能", 0.34f))),
            ConfusableCase("输", "入", listOf(HandwritingCandidate("人", 0.56f), HandwritingCandidate("入", 0.36f))),
            ConfusableCase("进", "入", listOf(HandwritingCandidate("人", 0.55f), HandwritingCandidate("入", 0.35f))),
            ConfusableCase("美", "玉", listOf(HandwritingCandidate("王", 0.56f), HandwritingCandidate("玉", 0.35f))),
            ConfusableCase("若", "干", listOf(HandwritingCandidate("千", 0.54f), HandwritingCandidate("干", 0.35f))),
            ConfusableCase("书", "本", listOf(HandwritingCandidate("木", 0.54f), HandwritingCandidate("本", 0.34f))),
            ConfusableCase("树", "木", listOf(HandwritingCandidate("本", 0.54f), HandwritingCandidate("木", 0.35f))),
            ConfusableCase("5", "G", listOf(HandwritingCandidate("6", 0.52f), HandwritingCandidate("G", 0.36f))),
            ConfusableCase("1", "0", listOf(HandwritingCandidate("口", 0.56f), HandwritingCandidate("0", 0.34f))),
            ConfusableCase("这", "一", listOf(HandwritingCandidate("1", 0.54f), HandwritingCandidate("一", 0.36f))),
            ConfusableCase("请找张", "骁", listOf(HandwritingCandidate("晓", 0.56f), HandwritingCandidate("骁", 0.34f))),
        )

        // 模拟端侧 LM（仅对上下文语义匹配的目标给更高对数概率）+ 个人词对/人名词库
        val targetByCtx = cases.associate { it.leftContext to it.expected }
        val lmScorer: (String, List<String>) -> FloatArray = { ctx, cands ->
            FloatArray(cands.size) { idx ->
                val expected = targetByCtx.entries.firstOrNull { ctx.endsWith(it.key) }?.value
                if (cands[idx] == expected) -0.8f else -4.5f
            }
        }
        val personalBigram: (String, String) -> Int = { prev, next ->
            if ((prev == "张" || prev == "找张") && next == "骁") 8 else 0
        }
        val personalWordWeight: (String) -> Int = { word ->
            when (word) {
                "张骁" -> 50
                "5G" -> 80
                else -> 0
            }
        }

        var baselineHits = 0
        var contextHits = 0
        for (c in cases) {
            val baseTop = HandwritingCandidates.assemble(c.rawCandidates).firstOrNull()
            if (baseTop == c.expected) baselineHits++

            val ctx = HandwritingContext(
                leftContext = c.leftContext,
                personalBigram = personalBigram,
                personalWordWeight = personalWordWeight,
                lmScorer = lmScorer,
                inLmVocab = { s -> s != "骁" }, // 刻意把「骁」设为 OOV，验证不连累 LM 批量打分且个人搭配照常生效
            )
            val ctxTop = HandwritingCandidates.assembleWithContext(c.rawCandidates, ctx).firstOrNull()
            if (ctxTop == c.expected) contextHits++
        }

        val baseAcc = baselineHits.toDouble() / cases.size
        val ctxAcc = contextHits.toDouble() / cases.size
        val lift = ctxAcc - baseAcc
        assertTrue(
            lift >= 0.40,
            "上下文重排应显著提升形近字 Top-1（基线=$baselineHits/${cases.size}=${"%.1f".format(baseAcc * 100)}%, " +
                "上下文=$contextHits/${cases.size}=${"%.1f".format(ctxAcc * 100)}%, lift=${"%.1f".format(lift * 100)}pp）",
        )
        assertTrue(ctxAcc >= 0.90, "上下文重排后 Top-1 准确率应 >= 90%，实际 ${"%.1f".format(ctxAcc * 100)}%")
    }

    @Test
    fun `OOV 生僻候选不会导致整批 LM 打分失效`() {
        val raw = listOf(
            HandwritingCandidate("珖", 0.40f), // OOV 汉字
            HandwritingCandidate("熟", 0.55f),
            HandwritingCandidate("热", 0.38f),
        )
        var lmCalledWith: List<String>? = null
        val ctx = HandwritingContext(
            leftContext = "天气真",
            inLmVocab = { s -> !s.contains('珖') },
            lmScorer = { _, batch ->
                lmCalledWith = batch
                FloatArray(batch.size) { if (batch[it] == "热") -0.6f else -5.0f }
            },
        )
        val ranked = HandwritingCandidates.assembleWithContext(raw, ctx)
        assertEquals(listOf("熟", "热"), lmCalledWith)
        assertEquals("热", ranked.first())
    }

    @Test
    fun `assembleScored 保留真实组合对数分并融合左侧上文与个人词库`() {
        val segments = listOf(
            listOf(HandwritingCandidate("折", 0.55f), HandwritingCandidate("晢", 0.36f)),
            listOf(HandwritingCandidate("光", 0.55f), HandwritingCandidate("珖", 0.36f)),
        )
        val ctx = HandwritingContext(
            leftContext = "我喜欢用",
            personalWordWeight = { w -> if (w == "晢珖") 200 else 0 },
            personalBigram = { prev, next -> if (prev == "晢" && next == "珖") 30 else 0 },
        )
        val scored = HandwritingPhrases.assembleScored(segments, ctx)
        assertEquals("晢珖", scored.first().text)
        assertTrue(scored[0].score > scored[1].score)
    }

    @Test
    fun `HandwritingChain Beam-K Viterbi 结合上下文偏好合理切分`() = runBlocking {
        // 4 笔带明显停顿在 1..2 与 2..3，视觉分接近时由上下文词库搭配决定切分（人工 + 智能）
        fun stroke(x0: Float, x1: Float, t0: Long, t1: Long) =
            InkStroke(listOf(InkPoint(x0, 10f, t0), InkPoint(x1, 50f, t1)))

        val strokes = listOf(
            stroke(0f, 10f, 0L, 100L),
            stroke(12f, 20f, 150L, 250L),
            stroke(22f, 30f, 900L, 1000L),
            stroke(32f, 40f, 1050L, 1150L),
        )
        val ctx = HandwritingContext(
            leftContext = "人工",
            lmScorer = { _, cands ->
                FloatArray(cands.size) { if (cands[it] == "智能") -0.5f else -6.0f }
            },
        )
        val chain = HandwritingChain()
        val segs = chain.segment(
            strokes = strokes,
            pauseMs = 500L,
            mergedScore = 0.15f,
            predict = { sub ->
                when (sub.size) {
                    2 -> if (sub.first().startTimeMs == 0L) {
                        listOf(HandwritingCandidate("知", 0.55f), HandwritingCandidate("智", 0.50f))
                    } else {
                        listOf(HandwritingCandidate("熊", 0.55f), HandwritingCandidate("能", 0.50f))
                    }
                    else -> listOf(HandwritingCandidate("甲", 0.25f))
                }
            },
            context = ctx,
        )
        assertEquals(2, segs.size)
        val assembled = HandwritingPhrases.assemble(segs.map { it.candidates }, ctx)
        assertEquals("智能", assembled.first())
    }
}
