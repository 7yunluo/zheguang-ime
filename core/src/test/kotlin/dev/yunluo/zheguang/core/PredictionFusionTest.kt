// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PredictionFusionTest {

    /** 只对指定上文有记录的自学习夹具。 */
    private class FakePersonal(private val rows: Map<String, Map<String, Int>>) : PredictionFusion.Personal {
        override fun observations(context: String): Int = rows[context]?.values?.sum() ?: 0

        override fun candidateScores(context: String): List<Pair<String, Int>> =
            rows[context]?.map { it.key to it.value } ?: emptyList()
    }

    /** 关掉连续表与静态表，只看自学习与 rime；评测里也是这么分路的。 */
    private val onlyPersonal = PredictionFusion.Config(
        useContinuation = false,
        useStatic = false,
        limit = 4,
    )

    @Test
    fun `按次序取第一个查得到词的上文`() {
        val personal = FakePersonal(mapOf("第二路" to mapOf("目标" to 3)))
        val merged = PredictionFusion.merge(
            contexts = listOf("第一路", "第二路"),
            rime = emptyList(),
            personal = personal,
            wholeWord = true,
            config = onlyPersonal,
        )
        assertEquals(listOf("目标"), merged)
    }

    @Test
    fun `并成一路时几路上文都参与`() {
        val personal = FakePersonal(
            mapOf(
                "第一路" to mapOf("甲" to 3),
                "第二路" to mapOf("乙" to 1),
            ),
        )
        val merged = PredictionFusion.merge(
            contexts = listOf("第一路", "第二路"),
            rime = emptyList(),
            personal = personal,
            wholeWord = true,
            config = PredictionFusion.Config(useContinuation = false, useStatic = false, allContexts = true, limit = 4),
        )
        assertEquals(setOf("甲", "乙"), merged.toSet())
    }

    @Test
    fun `rime 与自学习同时支撑的词排在只被一路支撑的前面`() {
        val personal = FakePersonal(mapOf("上文" to mapOf("乙" to 1, "甲" to 2)))
        val merged = PredictionFusion.merge(
            contexts = listOf("上文"),
            rime = listOf("乙"),
            personal = personal,
            wholeWord = true,
            config = onlyPersonal,
        )
        // 甲只靠自学习 0.6；乙 自学习 0.3 + rime 0.8
        assertEquals("乙", merged.first())
    }

    @Test
    fun `没有上文时只按 rime 原序`() {
        val merged = PredictionFusion.merge(
            contexts = emptyList(),
            rime = listOf("一", "二", "三"),
            personal = null,
            wholeWord = true,
            config = onlyPersonal,
        )
        assertEquals(listOf("一", "二", "三"), merged)
    }

    @Test
    fun `旧口径只看第一个上文`() {
        val personal = FakePersonal(
            mapOf(
                "第一路" to mapOf("甲" to 1),
                "第二路" to mapOf("乙" to 5),
            ),
        )
        val merged = PredictionFusion.merge(
            contexts = listOf("第一路", "第二路"),
            rime = emptyList(),
            personal = personal,
            wholeWord = true,
            config = PredictionFusion.Config(
                useContinuation = false,
                useStatic = false,
                maxFusion = true,
                allContexts = true,
                limit = 4,
            ),
        )
        assertEquals(listOf("甲"), merged)
    }

    @Test
    fun `超过条数上限时截断`() {
        val merged = PredictionFusion.merge(
            contexts = emptyList(),
            rime = listOf("一", "二", "三"),
            personal = null,
            wholeWord = true,
            config = PredictionFusion.Config(useContinuation = false, useStatic = false, limit = 2),
        )
        assertEquals(2, merged.size)
        assertTrue(merged.containsAll(listOf("一", "二")))
    }

    @Test
    fun `跨句话题缓存作为熵自适应第 5 路信号融入预测`() {
        val topic = SessionTopicCache()
        val t0 = System.currentTimeMillis() - 1_000L
        topic.recordCommit("晢珖", nowMs = t0)
        topic.recordCommit("架构", nowMs = t0 + 100L)
        topic.recordCommit("评审", nowMs = t0 + 200L)

        val result = PredictionFusion.mergeDetailed(
            contexts = listOf("晢珖"),
            rime = emptyList(),
            personal = null,
            wholeWord = true,
            config = PredictionFusion.Config(useContinuation = false, useStatic = false, useRime = false, limit = 6),
            topicCache = topic,
        )
        assertTrue(result.topicCacheCount > 0)
        assertTrue(result.candidates.any { it.word == "架构" || it.word == "评审" })
    }

    @Test
    fun `笔画逐字模式个人连打与点击联想词跨重启稳居联想前排`() {
        // 模拟用户连打人名「张→伟」两次并点击过一次联想词，随后序列化重启恢复
        val assoc = ChineseAssociation.empty()
        val nowMs = System.currentTimeMillis()
        repeat(2) { assoc.recordAll("张", "张", "伟", nowMs = nowMs) }
        val restoredAssoc = ChineseAssociation.parse(assoc.toText())

        val fb = PredictionFeedback.empty()
        fb.recordShown("张", listOf("三", "伟", "总"), nowSec = nowMs / 1000L)
        fb.recordClick("张", "伟", nowSec = nowMs / 1000L)
        val restoredFb = PredictionFeedback.parse(fb.toText(nowMs / 1000L), nowSec = nowMs / 1000L)

        val personal = object : PredictionFusion.Personal {
            override fun observations(context: String): Int = restoredAssoc.observations(context)
            override fun candidateScores(context: String): List<Pair<String, Int>> = restoredAssoc.candidateScores(context)
            override fun cascadingScores(context: String, limit: Int): List<Pair<String, Double>> =
                restoredAssoc.cascadingScores(context, limit)
        }
        val strokeConfig = PredictionFusion.Config(
            personalWeight = 1.65,
            confidenceEvents = 2,
            personalSingleCharScale = 0.90,
            allowSingleCharPersonalSuffix = true,
        )
        val merged = PredictionFusion.merge(
            contexts = listOf("我是张", "张"),
            rime = emptyList(),
            personal = personal,
            wholeWord = false,
            adjust = { w -> restoredFb.multiplier("张", w, nowSec = nowMs / 1000L).coerceAtLeast(0.25) },
            config = strokeConfig,
        )
        assertTrue(merged.take(3).contains("伟"), "笔画模式重启后「张→伟」应稳居联想前 3：$merged")
    }
}
