// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ContextualRegretTest {

    @Test
    fun `单次退格替换立刻翻转首选并支持 TSV 持久化`() {
        val regret = ContextualRegret.empty()
        val t0 = 1_700_000_000L

        regret.recordBackspaceReplace(
            context = "正在调试",
            code = "zheguang",
            wrongWord = "遮光",
            rightWord = "晢珖",
            nowSec = t0,
        )

        val wrongDelta = regret.netDelta("正在调试", "zheguang", "遮光", nowSec = t0)
        val rightDelta = regret.netDelta("正在调试", "zheguang", "晢珖", nowSec = t0)
        assertTrue(wrongDelta <= -2.0f, "错误词应受到强悔恨惩罚，实际 $wrongDelta")
        assertTrue(rightDelta >= 2.0f, "正确词应获得强奖励，实际 $rightDelta")

        // 同码重排立即把「晢珖」顶到首位
        val reranked = regret.rerank("正在调试", "zheguang", listOf("遮光", "折光", "晢珖"), nowSec = t0)
        assertEquals("晢珖", reranked.first())

        // 即使换了上下文，全局编码混淆记忆依然立即生效
        val otherCtx = regret.rerank("准备发布", "zheguang", listOf("遮光", "折光", "晢珖"), nowSec = t0)
        assertEquals("晢珖", otherCtx.first())

        // 无关编码 OOD 零污染
        assertEquals(0f, regret.netDelta("正在调试", "nihao", "你好", nowSec = t0))
        assertTrue(regret.buildExtraBoosts("正在调试", "nihao", listOf("你好", "拟好"), nowSec = t0).isEmpty())

        // TSV 持久化后跨会话保持记忆
        val restored = ContextualRegret.parse(regret.toText(t0), nowSec = t0 + 3600L)
        val afterRestart = restored.rerank("正在调试", "zheguang", listOf("遮光", "折光", "晢珖"), nowSec = t0 + 3600L)
        assertEquals("晢珖", afterRestart.first())
    }

    @Test
    fun `跳过首位仅提供温和局部上下文偏好且全局为零，主动选择曾惩罚词立即清零悔恨`() {
        val regret = ContextualRegret.empty()
        val t0 = 1_700_000_000L

        regret.recordSkipTop1("明天", "shishi", skippedTop1 = "事实", chosenWord = "试试", nowSec = t0)
        // 仅写入局部 ctx2 温和偏好（+0.35 / -0.10），全局与跨上下文严格为 0，单次点选次选不翻转首位
        assertTrue(regret.netDelta("明天", "shishi", "试试", nowSec = t0) in 0.30f..0.40f)
        assertTrue(regret.netDelta("明天", "shishi", "事实", nowSec = t0) in -0.15f..-0.05f)
        assertEquals(0f, regret.netDelta("", "shishi", "试试", nowSec = t0))
        assertEquals(0f, regret.netDelta("昨天", "shishi", "试试", nowSec = t0))
        assertEquals(
            listOf("事实", "试试"),
            regret.rerank("明天", "shishi", listOf("事实", "试试"), nowSec = t0),
        )
        assertEquals(
            listOf("事实", "试试"),
            regret.rerank("", "shishi", listOf("事实", "试试"), nowSec = t0),
        )

        // 空上下文调用 recordSkipTop1 不产生任何全局记录
        regret.recordSkipTop1("", "uih", skippedTop1 = "时候", chosenWord = "适合", nowSec = t0)
        assertEquals(0f, regret.netDelta("", "uih", "适合", nowSec = t0))
        assertEquals(0f, regret.netDelta("", "uih", "时候", nowSec = t0))

        // 先退格惩罚「遮光」，随后用户主动点选「遮光」→ 立刻原谅，悔恨清零
        regret.recordBackspaceReplace("窗户", "zheguang", wrongWord = "遮光", rightWord = "晢珖", nowSec = t0)
        assertTrue(regret.netDelta("窗户", "zheguang", "遮光", nowSec = t0) < -2.0f)

        regret.recordIntentionalPick("窗户", "zheguang", "遮光", nowSec = t0 + 10L)
        assertEquals(0f, regret.netDelta("窗户", "zheguang", "遮光", nowSec = t0 + 10L))
    }

    @Test
    fun `21 天半衰期衰减与容量上限淘汰`() {
        val regret = ContextualRegret.empty()
        val t0 = 1_700_000_000L
        regret.recordBackspaceReplace("我们", "shishi", "事实", "实施", nowSec = t0)
        val day0 = regret.netDelta("我们", "shishi", "实施", nowSec = t0)
        val day21 = regret.netDelta("我们", "shishi", "实施", nowSec = t0 + 21L * 24L * 3600L)
        val day95 = regret.netDelta("我们", "shishi", "实施", nowSec = t0 + 95L * 24L * 3600L)
        assertTrue(day21 in (day0 * 0.45f)..(day0 * 0.55f), "21 天后应约衰减一半：day0=$day0 day21=$day21")
        assertEquals(0f, day95, "超过 90 天后应归零")

        // 超过 MAX_ENTRIES 自动淘汰低权重旧项，绝不越界
        val crowded = ContextualRegret.empty()
        repeat(ContextualRegret.MAX_ENTRIES + 60) { i ->
            crowded.recordSkipTop1("上文", "code$i", "错$i", "对$i", nowSec = t0 + i)
        }
        assertTrue(crowded.size() <= ContextualRegret.MAX_ENTRIES)
    }
}
