// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class ChineseAssociationTest {

    @Test
    fun `整词和后缀都能接出后继词`() {
        val association = ChineseAssociation.empty()
        association.record("中国政府", "采购")
        association.record("政府", "部门")
        assertEquals(listOf("采购"), association.candidates("中国政府"))
        assertEquals(listOf("部门", "采购"), association.candidates("政府"))
    }

    @Test
    fun `后缀键让多字词组回退命中`() {
        val association = ChineseAssociation.empty()
        association.record("中国政府", "采购")
        // 「中国政府」没记过，但它的 4 字后缀「国政府」/2 字后缀「政府」有记录
        assertEquals(listOf("采购"), association.candidates("中国政府"))
    }

    @Test
    fun `一次记录只计一次`() {
        val association = ChineseAssociation.empty()
        association.record("你好", "世界")
        assertEquals(1, association.observations("你好"))
        assertEquals(listOf("世界" to 1), association.candidateScores("你好"))
    }

    @Test
    fun `上下文和上一个词重复时只记一次`() {
        val association = ChineseAssociation.empty()
        association.recordAll("中国政府", "政府", "采购")
        assertEquals(1, association.observations("政府"))
        assertEquals(1, association.observations("中国政府"))
    }

    @Test
    fun `没有上文时不产生词对`() {
        val association = ChineseAssociation.empty()
        association.record("今天", "天气")
        assertFalse(association.recordAll(null, null, "你好"))
        assertEquals(listOf("天气"), association.candidates("今天"))
        assertEquals(0, association.observations("你好"))
    }

    @Test
    fun `超长词不记录`() {
        val association = ChineseAssociation.empty()
        association.record("你好", "中".repeat(TypingStats.MAX_WORD_LENGTH + 1))
        assertEquals(0, association.observations("你好"))
    }

    @Test
    fun `落盘后能读回来`() {
        val association = ChineseAssociation.empty()
        association.record("谢谢", "你")
        val restored = ChineseAssociation.parse(association.toText())
        assertEquals(listOf("你"), restored.candidates("谢谢"))
    }

    @Test
    fun `级联后缀回退在精确上文词少时补入短后缀高频词`() {
        val association = ChineseAssociation.empty()
        association.record("中国政府", "采购")
        repeat(4) { association.record("政府", "部门") }
        repeat(2) { association.record("政府", "补贴") }

        val cascaded = association.cascadingScores("中国政府", limit = 6).map { it.first }
        // 精确整词命中排第一，同时由 2 字后缀「政府」补齐更多关联候选
        assertEquals("采购", cascaded.first())
        kotlin.test.assertTrue("部门" in cascaded && "补贴" in cascaded)
    }

    @Test
    fun `支持中英跨语种词对、skip-gram 与原子回滚`() {
        val association = ChineseAssociation.empty()
        val nowMs = System.currentTimeMillis()
        kotlin.test.assertTrue(association.recordAll(null, "提交", "PR", prevPrev = "准备", nowMs = nowMs))
        kotlin.test.assertTrue(association.recordAll(null, "用", "Rust", prevPrev = "我们", nowMs = nowMs))
        kotlin.test.assertTrue(association.recordAll(null, "VSCode", "插件", nowMs = nowMs))

        assertEquals(listOf("PR"), association.candidates("提交"))
        assertEquals(listOf("Rust"), association.candidates("用"))
        assertEquals(listOf("插件"), association.candidates("VSCode"))

        val withSkip = association.cascadingScores("一下", limit = 6, nowMs = nowMs, prevPrev = "准备").map { it.first }
        kotlin.test.assertTrue("PR" in withSkip)

        association.decrement(null, "提交", "PR", nowSec = nowMs / 1000L)
        kotlin.test.assertTrue(association.candidates("提交").isEmpty())
    }

    @Test
    fun `支持中文单字叠词个人记忆且可跨重启恢复`() {
        val association = ChineseAssociation.empty()
        association.record("谢", "谢")
        association.record("看", "看")
        assertEquals(listOf("谢"), association.candidates("谢"))
        assertEquals(listOf("看"), association.candidates("看"))

        val restored = ChineseAssociation.parse(association.toText())
        assertEquals(listOf("谢"), restored.candidates("谢"))
        assertEquals(listOf("看"), restored.candidates("看"))
    }
}
