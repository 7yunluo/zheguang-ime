// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class BackspaceDemoteTest {

    @Test
    fun `首位词退格重打后临时往后挪一位`() {
        val tracker = BackspaceDemoteTracker()
        val raw = listOf("事实", "实施", "试试", "实时")
        tracker.onTopCommit("事实")
        assertTrue(tracker.onBackspaceDeleted("实"))
        assertTrue(tracker.onBackspaceDeleted("事"))
        assertEquals(listOf("事实"), tracker.activeDemoted)

        tracker.onComposingInput()
        assertEquals(listOf("实施", "事实", "试试", "实时"), tracker.apply(raw))

        // 正常选定替换词后临时后移失效，下次重打恢复原顺序
        tracker.onTopCommit("实施")
        tracker.onComposingInput()
        assertEquals(emptyList(), tracker.activeDemoted)
        assertEquals(raw, tracker.apply(raw))
    }

    @Test
    fun `选了非首位词再退格不触发后移`() {
        val tracker = BackspaceDemoteTracker()
        val raw = listOf("事实", "实施", "试试")
        tracker.onNonTopCommit()
        assertFalse(tracker.onBackspaceDeleted("试"))
        assertFalse(tracker.onBackspaceDeleted("试"))
        assertEquals(emptyList(), tracker.activeDemoted)
        assertEquals(raw, tracker.apply(raw))
    }

    @Test
    fun `连续选错新首位并立刻退格时接着往后顺延不会来回横跳`() {
        val tracker = BackspaceDemoteTracker()
        val raw = listOf("事实", "实施", "试试", "实时")

        // 第一次选错首位「事实」
        tracker.onTopCommit("事实")
        tracker.onBackspaceDeleted("实")
        tracker.onBackspaceDeleted("事")
        tracker.onComposingInput()
        assertEquals(listOf("实施", "事实", "试试", "实时"), tracker.apply(raw))

        // 第二次又不小心按空格把新首位「实施」上屏了，立刻退格
        tracker.onTopCommit("实施")
        tracker.onBackspaceDeleted("施")
        tracker.onBackspaceDeleted("实")
        tracker.onComposingInput()
        assertEquals(listOf("试试", "事实", "实施", "实时"), tracker.apply(raw))

        // 终于选定「试试」后全部恢复
        tracker.onTopCommit("试试")
        tracker.onComposingInput()
        assertEquals(raw, tracker.apply(raw))
    }

    @Test
    fun `退格后改打别的词不会把旧词串到新词的后移链里`() {
        val tracker = BackspaceDemoteTracker()
        tracker.onTopCommit("事实")
        tracker.onBackspaceDeleted("实")
        tracker.onBackspaceDeleted("事")

        // 改打「你好」，「事实」不在这个候选列表里
        tracker.onComposingInput()
        val other = listOf("你好", "拟好", "泥好")
        assertEquals(other, tracker.apply(other))
        tracker.onTopCommit("你好")

        // 立刻退格「你好」，只后移「你好」，不带上旧的「事实」
        tracker.onBackspaceDeleted("好")
        tracker.onBackspaceDeleted("你")
        assertEquals(listOf("你好"), tracker.activeDemoted)
    }

    @Test
    fun `只删掉最后一个字时临时后移那个字，删完整个词后切换为后移整个词`() {
        val tracker = BackspaceDemoteTracker()
        tracker.onTopCommit("你是")

        // 只删掉末尾「是」
        assertTrue(tracker.onBackspaceDeleted("是"))
        assertEquals(listOf("是"), tracker.activeDemoted)
        assertEquals(listOf("时", "是", "事"), tracker.apply(listOf("是", "时", "事")))

        // 继续删掉「你」，整词删除完成
        assertTrue(tracker.onBackspaceDeleted("你"))
        assertEquals(listOf("你是"), tracker.activeDemoted)
        // 重出候选里可以靠 extraDemoted 把当前回放的单字「你」后移
        assertEquals(
            listOf("拟", "你", "泥"),
            tracker.apply(listOf("你", "拟", "泥"), extraDemoted = "你"),
        )
        // 取消回放从头重打 nishi：前缀 ni 不受影响，整词 nishi 后移「你是」
        tracker.onComposingInput()
        assertEquals(listOf("你", "拟", "泥"), tracker.apply(listOf("你", "拟", "泥")))
        assertEquals(listOf("逆势", "你是", "拟似"), tracker.apply(listOf("你是", "逆势", "拟似")))
    }

    @Test
    fun `末尾带着标点或英文空格时先删完尾巴才算删到词本身`() {
        val tracker = BackspaceDemoteTracker()
        tracker.onTopCommit("事实", trailing = "，")
        // 只删掉逗号，还没碰到「事实」
        assertFalse(tracker.onBackspaceDeleted("，"))
        assertEquals(emptyList(), tracker.activeDemoted)

        // 再删掉「实」「事」才触发后移
        assertTrue(tracker.onBackspaceDeleted("实"))
        assertTrue(tracker.onBackspaceDeleted("事"))
        assertEquals(listOf("事实"), tracker.activeDemoted)

        // 只删逗号后改打句号：不会误触发后移
        val onlyPunct = BackspaceDemoteTracker()
        onlyPunct.onTopCommit("事实")
        onlyPunct.appendTrailing("，")
        assertFalse(onlyPunct.onBackspaceDeleted("，"))
        onlyPunct.onNonTopCommit()
        assertEquals(emptyList(), onlyPunct.activeDemoted)
    }

    @Test
    fun `左滑连删一次删掉整词或连带前字都能触发后移`() {
        val exact = BackspaceDemoteTracker()
        exact.onTopCommit("事实")
        assertTrue(exact.onBackspaceDeleted("事实"))
        assertEquals(listOf("事实"), exact.activeDemoted)

        val wider = BackspaceDemoteTracker()
        wider.onTopCommit("事实")
        assertTrue(wider.onBackspaceDeleted("这是事实"))
        assertEquals(listOf("事实"), wider.activeDemoted)
    }

    @Test
    fun `删完整个词后再多按一次退格仍保留后移状态`() {
        val tracker = BackspaceDemoteTracker()
        tracker.onTopCommit("事实")
        assertTrue(tracker.onBackspaceDeleted("实"))
        assertTrue(tracker.onBackspaceDeleted("事"))
        // 多删掉前面一个「的」
        assertFalse(tracker.onBackspaceDeleted("的"))
        assertEquals(listOf("事实"), tracker.activeDemoted)
    }

    @Test
    fun `挪走光标删了别处的字时不误触发后移`() {
        val tracker = BackspaceDemoteTracker()
        tracker.onTopCommit("事实")
        assertFalse(tracker.onBackspaceDeleted("我"))
        assertEquals(emptyList(), tracker.activeDemoted)
        // 监听已作废，后面即使删到「实」也不再接上
        assertFalse(tracker.onBackspaceDeleted("实"))
        assertEquals(emptyList(), tracker.activeDemoted)
    }

    @Test
    fun `挂在首位词后面的表情跟着原词一起后移不会顶到首位`() {
        val raw = listOf("书", "📖", "数", "术")
        val result = BackspaceDemote.demote(
            candidates = raw,
            demoted = listOf("书"),
            isAttached = { it == "📖" },
        )
        assertTrue(result.applied)
        assertEquals(listOf("数", "书", "📖", "术"), result.items)
    }

    @Test
    fun `挂在第二位词后面的表情跟着第二位一起顶到首位`() {
        val raw = listOf("不", "树", "🌳", "书")
        val result = BackspaceDemote.demote(
            candidates = raw,
            demoted = listOf("不"),
            isAttached = { it == "🌳" },
        )
        assertTrue(result.applied)
        assertEquals(listOf("树", "🌳", "不", "书"), result.items)
    }

    @Test
    fun `快速打符号固定在第二位不会被顶到首位`() {
        val raw = listOf("做", "←", "坐", "作")
        val result = BackspaceDemote.demote(
            candidates = raw,
            demoted = listOf("做"),
            pinnedSecond = "←",
        )
        assertTrue(result.applied)
        assertEquals(listOf("坐", "←", "做", "作"), result.items)

        // 只剩一个词加一个符号时不动，不能把符号顶到首位
        val onlyOneWord = listOf("做", "←")
        val unchanged = BackspaceDemote.demote(
            candidates = onlyOneWord,
            demoted = listOf("做"),
            pinnedSecond = "←",
        )
        assertFalse(unchanged.applied)
        assertSame(onlyOneWord, unchanged.items)
    }

    @Test
    fun `退格词不在首位或没有可替补候选时原样返回`() {
        val notFirst = listOf("你好", "事实", "泥好")
        val r1 = BackspaceDemote.demote(notFirst, listOf("事实"))
        assertFalse(r1.applied)
        assertSame(notFirst, r1.items)

        val single = listOf("事实")
        val r2 = BackspaceDemote.demote(single, listOf("事实"))
        assertFalse(r2.applied)
        assertSame(single, r2.items)

        val allDemoted = listOf("事实", "实施")
        val r3 = BackspaceDemote.demote(allDemoted, listOf("事实", "实施"))
        assertFalse(r3.applied)
        assertSame(allDemoted, r3.items)
    }

    @Test
    fun `无周围文本时按字符数扣减与整词删除都能触发后移`() {
        val byChars = BackspaceDemoteTracker()
        byChars.onTopCommit("事实", trailing = " ")
        assertFalse(byChars.onBackspaceChars(1))
        assertTrue(byChars.onBackspaceChars(1))
        assertEquals(listOf("实"), byChars.activeDemoted)
        assertTrue(byChars.onBackspaceChars(1))
        assertEquals(listOf("事实"), byChars.activeDemoted)

        // 含扩展区代理对的生僻字按码点扣，不会撕成半个
        val surrogate = "\uD86D\uDF38"
        val ext = BackspaceDemoteTracker()
        ext.onTopCommit(surrogate)
        assertTrue(ext.onBackspaceChars(1))
        assertEquals(listOf(surrogate), ext.activeDemoted)

        val whole = BackspaceDemoteTracker()
        whole.onTopCommit("事实", trailing = "，")
        assertTrue(whole.onBackspaceWholeWord())
        assertEquals(listOf("事实"), whole.activeDemoted)
    }

    @Test
    fun `reset 清空全部临时状态，preview 不改变内部链式状态`() {
        val tracker = BackspaceDemoteTracker()
        tracker.onTopCommit("事实")
        tracker.onBackspaceDeleted("事实")
        assertEquals(listOf("实施", "事实"), tracker.preview(listOf("事实", "实施")))
        // preview 没有把 appliedInComposition 标成 true，直接上屏新词不会串旧链
        tracker.onTopCommit("实施")
        tracker.onBackspaceDeleted("实施")
        assertEquals(listOf("实施"), tracker.activeDemoted)

        tracker.reset()
        assertEquals(emptyList(), tracker.activeDemoted)
    }

    @Test
    fun `多字首位词退格后不会把单字前缀顶到首位`() {
        val raw = listOf("笑答", "小", "笑", "😄", "消", "效")
        val unchanged = BackspaceDemote.demote(
            candidates = raw,
            demoted = listOf("笑答"),
            isAttached = { it == "😄" },
        )
        assertFalse(unchanged.applied)
        assertSame(raw, unchanged.items)

        // 有等长词时先顺延到等长词；等长词都退完后不再顺延到单字
        val withPeer = listOf("笑答", "小大", "小", "笑")
        val step1 = BackspaceDemote.demote(withPeer, listOf("笑答"))
        assertTrue(step1.applied)
        assertEquals(listOf("小大", "笑答", "小", "笑"), step1.items)

        val step2 = BackspaceDemote.demote(withPeer, listOf("笑答", "小大"))
        assertFalse(step2.applied)
        assertSame(withPeer, step2.items)

        // 不跨过单字前缀区把末尾英文回退项拉到首位
        val trailingLatin = listOf("小的", "小", "笑", "xnda")
        val latinUnchanged = BackspaceDemote.demote(trailingLatin, listOf("小的"))
        assertFalse(latinUnchanged.applied)
        assertSame(trailingLatin, latinUnchanged.items)

        // 紧邻首位的中英混输英文词仍可替补首位
        val mixedEnglish = listOf("阿婆", "app", "阿", "啊")
        val englishPromoted = BackspaceDemote.demote(mixedEnglish, listOf("阿婆"))
        assertTrue(englishPromoted.applied)
        assertEquals(listOf("app", "阿婆", "阿", "啊"), englishPromoted.items)

        // 单字首位不被多字补全词替补
        val singleWithCompletion = listOf("小", "小学")
        val completionUnchanged = BackspaceDemote.demote(singleWithCompletion, listOf("小"))
        assertFalse(completionUnchanged.applied)
        assertSame(singleWithCompletion, completionUnchanged.items)
    }

    @Test
    fun `原子 1 槽位学习回滚在 5 秒内退格触发且只执行一次并产出替换事件`() {
        val tracker = BackspaceDemoteTracker()
        var rollbackCount = 0
        val t0 = 1_700_000_000_000L
        tracker.onCommitWithRollback(
            word = "遮光",
            code = "zheguang",
            context = "调试",
            wasTopCandidate = true,
            nowMs = t0,
        ) { rollbackCount++ }

        assertTrue(tracker.onBackspaceDeleted("光", nowMs = t0 + 500L))
        assertEquals(0, rollbackCount)
        assertTrue(tracker.onBackspaceDeleted("遮", nowMs = t0 + 900L))
        assertEquals(1, rollbackCount)

        // 重选正确词产出 ReplaceEvent
        val replace = tracker.consumeReplaceEvent("晢珖", code = "zheguang", context = "调试", nowMs = t0 + 2_000L)
        assertEquals(BackspaceDemoteTracker.ReplaceEvent("调试", "zheguang", "遮光", "晢珖"), replace)
        // 事件一次性消费，不会重复触发
        assertEquals(null, tracker.consumeReplaceEvent("晢珖", code = "zheguang", nowMs = t0 + 2_500L))

        // 超过 5 秒窗口后退格不再触发误学习回滚
        var lateRollback = 0
        tracker.onCommitWithRollback(
            word = "事实",
            code = "shishi",
            context = "明天",
            wasTopCandidate = true,
            nowMs = t0 + 10_000L,
        ) { lateRollback++ }
        assertTrue(tracker.onBackspaceDeleted("事实", nowMs = t0 + 20_000L))
        assertEquals(0, lateRollback)
    }
}
