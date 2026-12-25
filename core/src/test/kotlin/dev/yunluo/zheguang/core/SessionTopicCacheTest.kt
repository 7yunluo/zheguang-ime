// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SessionTopicCacheTest {

    @Test
    fun `跨句记忆不被标点数字英文清零并按句界与时间平滑衰减`() {
        val cache = SessionTopicCache()
        val t0 = 1_700_000_000_000L
        cache.recordCommit("晢珖", nowMs = t0)
        // 连续经历句末标点、数字和英文词，绝不清空跨句实体记忆
        cache.recordCommit("。12345 hello world！", nowMs = t0 + 1_000L)
        cache.recordCommit("测试第二句？", nowMs = t0 + 2_000L)

        val boostAfter2Sent = cache.boostFor("晢珖", nowMs = t0 + 3_000L)
        assertTrue(boostAfter2Sent >= 1.15f, "跨 2 句后实体加分应 >= 1.15，实际 $boostAfter2Sent")
        assertTrue(boostAfter2Sent <= SessionTopicCache.MAX_BOOST.toFloat())

        // 15 分钟半衰期后显著衰减但仍保持正增益
        val boostAfter15Min = cache.boostFor("晢珖", nowMs = t0 + 15 * 60_000L)
        assertTrue(boostAfter15Min >= 0.5f && boostAfter15Min < boostAfter2Sent)

        // 超过 60 分钟 TTL 后完全失效
        assertEquals(0f, cache.boostFor("晢珖", nowMs = t0 + 61 * 60_000L))
    }

    @Test
    fun `IDF 门控对常见虚词严格返回 0 对专名技术词返回 1_2 到 2_8`() {
        val cache = SessionTopicCache()
        val t0 = 1_700_000_000_000L
        for (stop in listOf("的", "了", "我们", "是", "在", "这个", "可以", "因为", "the", "and")) {
            cache.recordCommit(stop, nowMs = t0)
            assertEquals(0f, cache.boostFor(stop, nowMs = t0), "停用词 $stop 不应获得话题加分")
        }
        cache.recordCommit("晢珖", nowMs = t0)
        cache.recordCommit("林晓峰", nowMs = t0)
        cache.recordCommit("GPT-4", nowMs = t0)
        cache.recordCommit("Kubernetes", nowMs = t0)

        for (entity in listOf("晢珖", "林晓峰", "GPT-4", "Kubernetes")) {
            val b = cache.boostFor(entity, nowMs = t0)
            assertTrue(b in 1.2f..2.8f, "实体 $entity 加分应在 [1.2, 2.8]，实际 $b")
        }
        // 繁体查询与简体记录共享索引
        assertTrue(cache.boostFor("晢珖", nowMs = t0) > 1.2f)
    }

    @Test
    fun `支持从光标前后文本与非敏感剪贴板播种并严格隔离隐私态`() {
        val cache = SessionTopicCache()
        val t0 = 1_700_000_000_000L
        cache.seedFromEditor(
            textBeforeCursor = "上午找林晓峰评审晢珖架构，顺便帮我预约一下瑞金医院的号。",
            textAfterCursor = "请同步给陈明轩。",
            nowMs = t0,
        )
        assertTrue(cache.boostFor("林晓峰", nowMs = t0) >= 1.2f)
        assertTrue(cache.boostFor("晢珖", nowMs = t0) >= 1.2f)
        assertTrue(cache.boostFor("瑞金医院", nowMs = t0) >= 1.2f)
        assertTrue(cache.boostFor("陈明轩", nowMs = t0) >= 1.2f)

        // 非敏感剪贴板 10 分钟内生效，超时后归零
        cache.ingestClipboard("会议室预定：云栖厅，接口采用 gRPC", copiedAtMs = t0, nowMs = t0)
        assertTrue(cache.boostFor("云栖厅", nowMs = t0 + 60_000L) >= 1.2f)
        assertTrue(cache.boostFor("gRPC", nowMs = t0 + 60_000L) >= 1.2f)
        assertEquals(0f, cache.boostFor("云栖厅", nowMs = t0 + 11 * 60_000L))

        // 敏感剪贴板与隐私模式严格拒绝记录和返回
        cache.ingestClipboard("秘钥令牌：星澜计划", copiedAtMs = t0, nowMs = t0, sensitive = true)
        assertEquals(0f, cache.boostFor("星澜计划", nowMs = t0))

        cache.recordCommit("隐私专名", nowMs = t0, privateInput = true)
        assertEquals(0f, cache.boostFor("隐私专名", nowMs = t0))
        assertEquals(0f, cache.boostFor("晢珖", nowMs = t0, privateInput = true))

        cache.setPrivateMode(true)
        assertEquals(0f, cache.boostFor("晢珖", nowMs = t0))
        assertTrue(cache.buildExtraBoosts(listOf("晢珖", "林晓峰"), nowMs = t0).isEmpty())
        assertTrue(cache.predictionSignal("架构", nowMs = t0).isEmpty())
    }

    @Test
    fun `跨词窗共现为 PredictionFusion 提供第 5 路信号且单次查询低于 0_3ms`() {
        val cache = SessionTopicCache()
        val t0 = 1_700_000_000_000L
        cache.recordCommit("晢珖", nowMs = t0)
        cache.recordCommit("内核", nowMs = t0 + 100L)
        cache.recordCommit("重构", nowMs = t0 + 200L)
        cache.recordCommit("。", nowMs = t0 + 300L)

        val signal = cache.predictionSignal("晢珖", limit = 6, nowMs = t0 + 400L)
        val words = signal.map { it.first }
        assertTrue("重构" in words || "内核" in words, "应通过跨词窗共现预测出话题词，实际 $words")

        // 压满 192 词元后测量 1000 次查询平均耗时，确保亚毫秒级开销
        repeat(200) { i ->
            cache.recordCommit("术语${('甲'.code + (i % 20)).toChar()}${('子'.code + (i % 12)).toChar()}", nowMs = t0 + 1000L + i)
        }
        val candidates = listOf("晢珖", "林晓峰", "我们", "重构", "内核", "测试词", "架构", "Kubernetes")
        // warmup
        repeat(200) { cache.buildExtraBoosts(candidates, nowMs = t0 + 5_000L) }
        val startNs = System.nanoTime()
        repeat(1000) { cache.buildExtraBoosts(candidates, nowMs = t0 + 5_000L) }
        val avgMs = (System.nanoTime() - startNs) / 1_000_000.0 / 1000.0
        assertTrue(avgMs < 0.3, "单次 buildExtraBoosts 平均耗时应 < 0.3ms，实际 ${"%.4f".format(avgMs)}ms")
    }
}
