// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BarCandidatesTest {

    @Test
    fun `超长候选挪到后面而不是删掉`() {
        val raw = listOf("你好", "你好吗", "你的", "你")
        val nine = BarCandidates.assemble(raw, "64426", fullPinyin = false, nineDigits = true, chinese = true)
        assertTrue(nine.contains("你好吗"))
        val full = BarCandidates.assemble(raw, "nihao", fullPinyin = true, nineDigits = false, chinese = true)
        assertEquals(listOf("你好", "你的", "你", "你好吗"), full)
    }

    @Test
    fun `加读候选不改变第一档的顺序`() {
        val head = List(BarCandidates.SORT_WINDOW) { "我".repeat(1 + it % 3) + it }
        val tail = listOf("我我我我我我")
        val onePage = BarCandidates.assemble(head, "x", fullPinyin = false, nineDigits = true, chinese = true)
        val morePages = BarCandidates.assemble(head + tail, "x", fullPinyin = false, nineDigits = true, chinese = true)
        assertEquals(onePage, morePages.take(head.size))
        assertEquals("我我我我我我", morePages.last())
    }

    @Test
    fun `裁剪后剩余条数只数不超长的词`() {
        val raw = listOf("我也不知道", "我觉得", "我发现", "我", "握")
        assertEquals(2, BarCandidates.shapedCount(raw, "wo", fullPinyin = true, nineDigits = false, chinese = true))
        assertEquals(5, BarCandidates.shapedCount(raw, "96", fullPinyin = false, nineDigits = true, chinese = true))
        assertEquals(5, BarCandidates.shapedCount(raw, "wo", fullPinyin = true, nineDigits = false, chinese = false))
    }

    @Test
    fun `非中文原样返回`() {
        val raw = listOf("hello", "hell")
        assertTrue(BarCandidates.assemble(raw, "hel", fullPinyin = false, nineDigits = false, chinese = false) === raw)
    }

    @Test
    fun `置顶的用户词不受更长候选影响`() {
        // 裁剪后不足三条会退回原表，长候选「你好吗」仍在，但用户词要排到它前面
        val raw = listOf("你好吗", "你好", "你")
        val result = BarCandidates.assemble(
            raw,
            "nihao",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            priorityWords = listOf("你好"),
        )
        assertEquals("你好", result.first())
        assertEquals(listOf("你好", "你好吗", "你"), result)
    }

    @Test
    fun `引擎候选里没有的用户词也会被注入`() {
        val raw = listOf("你", "尼")
        val result = BarCandidates.assemble(
            raw,
            "ni",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            priorityWords = listOf("泥"),
        )
        assertEquals(listOf("泥", "你", "尼"), result)
    }

    @Test
    fun `置顶词的表情仍紧跟在它后面`() {
        val raw = listOf("你好", "👋", "你")
        val result = BarCandidates.assemble(
            raw,
            "nihao",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            priorityWords = listOf("你好"),
        )
        assertEquals(listOf("你好", "👋", "你"), result)
    }

    @Test
    fun `没有置顶词时顺序与原来一致`() {
        val raw = listOf("你好", "你", "尼")
        val base = BarCandidates.assemble(raw, "nihao", fullPinyin = true, nineDigits = false, chinese = true)
        val same = BarCandidates.assemble(
            raw,
            "nihao",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            priorityWords = emptyList(),
        )
        assertEquals(base, same)
    }

    @Test
    fun `候选拼装让用户学习词优先于系统词典，高次数词排在低次数词之前`() {
        val raw = listOf("首选", "次选", "第三", "低频学习", "高频学习")
        val once = BarCandidates.assemble(
            raw,
            "x",
            fullPinyin = false,
            nineDigits = true,
            chinese = true,
            learnedCandidates = listOf(CandidateOrder.LearnedCandidate("低频学习", 1)),
        )
        val both = BarCandidates.assemble(
            raw,
            "x",
            fullPinyin = false,
            nineDigits = true,
            chinese = true,
            learnedCandidates = listOf(
                CandidateOrder.LearnedCandidate("低频学习", 1),
                CandidateOrder.LearnedCandidate("高频学习", 10),
            ),
        )

        // 偶发 1 次非近期历史选中不劫持系统首位，落第 2 位；>=2 次真实个人词稳进首位
        assertEquals("首选", once[0])
        assertEquals("低频学习", once[1])
        assertEquals("高频学习", both[0])
        assertEquals("低频学习", both[1])
        assertEquals("首选", both[2])
    }

    @Test
    fun `混词不受生僻字后置影响`() {
        // 「哆」不在常用字表里，混词不能被挪到候选末尾
        val raw = listOf("哆啦A梦", "我们", "我")
        val result = BarCandidates.assemble(
            raw,
            "duolaameng",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            mixed = MixedContext(),
        )
        assertEquals(listOf("我们", "哆啦A梦", "我"), result)
    }

    @Test
    fun `短英文不占中文整词首位但精确词排在长补全之前且不被流放到末尾`() {
        val raw = listOf("soy", "soybean", "所以", "所有", "索引")
        val result = BarCandidates.assemble(
            raw,
            "soy",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            mixed = MixedContext(pinyinValid = false),
        )
        assertEquals(listOf("所以", "soy", "soybean", "所有", "索引"), result)
    }

    @Test
    fun `长英文在拼音拼不出时置顶`() {
        val raw = listOf("hello", "喝", "和")
        val result = BarCandidates.assemble(
            raw,
            "hello",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            mixed = MixedContext(pinyinValid = false),
        )
        assertEquals(listOf("hello", "喝", "和"), result)
    }

    @Test
    fun `明显不是拼音的长英文置顶`() {
        val raw = listOf("Windows", "我", "为")
        val result = BarCandidates.assemble(
            raw,
            "windows",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            mixed = MixedContext(pinyinValid = false),
        )
        assertEquals(listOf("Windows", "我", "为"), result)
    }

    @Test
    fun `整串是合法拼音时英文候选整批不出`() {
        val raw = listOf("women", "我们", "我")
        val result = BarCandidates.assemble(
            raw,
            "women",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            mixed = MixedContext(pinyinValid = true),
        )
        assertEquals(listOf("我们", "我"), result)
    }

    @Test
    fun `同长度的拉丁候选不参与长度裁剪`() {
        val raw = listOf("wo", "我", "我们")
        val result = BarCandidates.assemble(
            raw,
            "wo",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            mixed = MixedContext(pinyinValid = false),
        )
        assertTrue(result.contains("wo"))
    }

    @Test
    fun `拉丁候选不让裁剪后的条数达标`() {
        val raw = listOf("hello", "help", "我也不知道", "我")
        assertEquals(1, BarCandidates.shapedCount(raw, "he", fullPinyin = true, nineDigits = false, chinese = true))
        assertEquals(2, BarCandidates.shapedCount(raw, "he", fullPinyin = true, nineDigits = false, chinese = false))
    }

    @Test
    fun `拉丁候选的表情仍挂在它后面`() {
        val raw = listOf("哆啦A梦", "🤖", "我们", "我")
        val result = BarCandidates.assemble(
            raw,
            "duolaameng",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            mixed = MixedContext(),
        )
        assertEquals(listOf("我们", "哆啦A梦", "🤖", "我"), result)
    }

    @Test
    fun `置顶的用户词仍排在最前`() {
        val raw = listOf("hello", "和乐", "和")
        val result = BarCandidates.assemble(
            raw,
            "hello",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            priorityWords = listOf("和乐"),
            mixed = MixedContext(pinyinValid = false),
        )
        assertEquals(listOf("和乐", "hello", "和"), result)
    }

    @Test
    fun `生僻字接在最后且不与已有候选重复`() {
        val raw = listOf("一", "以", "已")
        val rare = listOf("佾", "笫", "一")
        val result = BarCandidates.assemble(
            raw,
            "yi",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            rareChars = rare,
        )
        assertEquals(listOf("一", "以", "已", "佾", "笫"), result)
        // 不开时一个字都不多
        val plain = BarCandidates.assemble(raw, "yi", fullPinyin = true, nineDigits = false, chinese = true)
        assertEquals(raw, plain)
    }

    @Test
    fun `屏蔽词只摘掉那一条`() {
        val raw = listOf("为什么", "为什么这样", "为", "位")
        val plain = BarCandidates.assemble(raw, "weishenme", fullPinyin = true, nineDigits = false, chinese = true)
        val result = BarCandidates.assemble(
            raw,
            "weishenme",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            blocked = setOf("为什么"),
        )
        // 只少那一条，其余候选一个不少、相对顺序也不变
        assertEquals(plain.filterNot { it == "为什么" }, result)
    }

    @Test
    fun `屏蔽词的表情跟着一起消失`() {
        val raw = listOf("书", "📖", "数", "术")
        val result = BarCandidates.assemble(
            raw,
            "shu",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            blocked = setOf("书"),
        )
        assertEquals(listOf("数", "术"), result)
    }

    @Test
    fun `置顶注入的屏蔽词也挡得住`() {
        val raw = listOf("你好", "你")
        val result = BarCandidates.assemble(
            raw,
            "nihao",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            priorityWords = listOf("你好"),
            blocked = setOf("你好"),
        )
        assertEquals(listOf("你"), result)
    }

    @Test
    fun `快捷短语摆在最前且不与同名候选重复`() {
        val raw = listOf("你好", "你的")
        val result = BarCandidates.assemble(
            raw,
            "nihao",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            phrases = listOf("你好呀"),
        )
        assertEquals(listOf("你好呀", "你好", "你的"), result)
        val same = BarCandidates.assemble(
            raw,
            "nihao",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            phrases = listOf("你好"),
        )
        assertEquals(listOf("你好", "你的"), same)
    }

    @Test
    fun `符号候选摆在第二位`() {
        val raw = listOf("做", "左", "作")
        val result = BarCandidates.assemble(
            raw,
            "zuo",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            symbol = "←",
        )
        assertEquals(listOf("做", "←", "左", "作"), result)
    }

    @Test
    fun `没有别的候选时符号排在第一位`() {
        val result = BarCandidates.assemble(
            emptyList(),
            "sigma",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            symbol = "σ",
        )
        assertEquals(listOf("σ"), result)
    }

    @Test
    fun `符号已经在候选里时不重复`() {
        val raw = listOf("做", "←")
        val result = BarCandidates.assemble(
            raw,
            "zuo",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            symbol = "←",
        )
        assertEquals(1, result.count { it == "←" })
    }

    @Test
    fun `多音节输入完整保留原生多字词、单字与后置超长补全`() {
        val multi = (1..20).map { "你" + "好吗呢吧啊呀啦哦哈嘛呵哇天国人大小上下中"[it - 1] }
        val chars = "你尼泥逆腻拟妮倪霓匿溺昵".map { it.toString() }
        val over = (1..8).map { "你好" + "吗呢吧啊呀啦哦哈"[it - 1] }
        val result = BarCandidates.assemble(
            raw = multi + chars + over,
            input = "nihao",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
        )
        assertEquals(multi + chars + over, result)
    }

    @Test
    fun `用户词库与学习词及原生多字词均完整保留`() {
        val multi = (1..15).map { "你" + "好吗呢吧啊呀啦哦哈嘛呵哇天国人"[it - 1] }
        val userSet = setOf(multi[13], multi[14])
        val result = BarCandidates.assemble(
            raw = multi,
            input = "nihao",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            userWords = userSet,
        )
        assertEquals(multi, result)
    }

    @Test
    fun `单音节输入不截断单字数量，方便翻页找字`() {
        val singles = ("一以已意义移艺易议益异亿遗疑仪译依亦医宜乙抑翼逸毅邑役疫椅忆蚁夷怡诣颐弈屹熠漪衣" +
            "揖壹伊姨胰倚矣尾艾刈翌翊驿轶").map { it.toString() }.distinct()
        assertTrue(singles.size > 40)
        val result = BarCandidates.assemble(
            raw = singles,
            input = "yi",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
        )
        assertEquals(singles.size, result.size)
        assertTrue(singles.last() in result)
    }

    @Test
    fun `九键完整保留所有多字词与单字`() {
        val chars = "你尼泥逆腻拟妮倪霓匿溺昵好吗呢吧啊呀啦哦哈嘛呵哇天国人大小上".map { it.toString() }
        val multi = chars.map { "你$it" }
        val result = BarCandidates.assemble(
            raw = multi + chars,
            input = "64426",
            fullPinyin = true,
            nineDigits = true,
            chinese = true,
        )
        assertEquals(multi + chars, result)
    }

    @Test
    fun `含非常用字的组句默认不被生僻字后置推后或裁掉`() {
        // 复现用户词「晢珖」参与组句拼出「晢珖输入」：不在常用字表也不在 userWords 整串集合里
        val prefixes = listOf(
            "折光", "遮光", "这股", "鹧鸪", "折股", "这幅",
            "折服", "浙大", "折断", "遮挡", "折返", "哲理", "折磨",
        )
        val singles = listOf("这", "着", "者", "折")
        val raw = listOf("晢珖输入", "折光输入法") + prefixes + singles
        val result = BarCandidates.assemble(
            raw = raw,
            input = "zheguangshuru",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            userWords = setOf("晢珖", "晢珖输入法"),
        )
        assertEquals("晢珖输入", result.first())
        assertEquals("折光", result[1])
        assertTrue("折光输入法" in result)
    }

    @Test
    fun `显式开启生僻字后置时先裁剪再后置，不丢掉原本排在前面的非常用字组句`() {
        val prefixes = listOf(
            "折光", "遮光", "这股", "鹧鸪", "折股", "这幅",
            "折服", "浙大", "折断", "遮挡", "折返", "哲理", "折磨",
        )
        val raw = listOf("晢珖输入") + prefixes + listOf("这", "着")
        val result = BarCandidates.assemble(
            raw = raw,
            input = "zheguangshuru",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            userWords = setOf("晢珖"),
            partitionRare = true,
        )
        assertTrue("晢珖输入" in result)
        assertEquals("晢珖输入", result.last())
    }

    @Test
    fun `双拼简拼开关控制长度裁剪与有效条数`() {
        val raw = listOf("稍等一下", "稍等一下子", "稍等", "稍", "烧")

        // 默认关闭双拼简拼：4 字简拼候选「稍等一下」按 2 字上限视为超长候选挪到后面
        val offRes = BarCandidates.assemble(
            raw = raw,
            input = "udyx",
            fullPinyin = false,
            nineDigits = false,
            chinese = true,
            doublePinyinScheme = DoublePinyinScheme.XIAOHE,
        )
        assertEquals(listOf("稍等", "稍", "烧", "稍等一下", "稍等一下子"), offRes)
        assertEquals(
            3,
            BarCandidates.shapedCount(
                raw = raw,
                input = "udyx",
                fullPinyin = false,
                nineDigits = false,
                chinese = true,
                doublePinyinScheme = DoublePinyinScheme.XIAOHE,
            ),
        )

        // 开启双拼简拼：4 字简拼「稍等一下」保留在首位，5 字超长补全仍后置
        val onRes = BarCandidates.assemble(
            raw = raw,
            input = "udyx",
            fullPinyin = false,
            nineDigits = false,
            chinese = true,
            doublePinyinScheme = DoublePinyinScheme.XIAOHE,
            allowDoublePinyinAbbrev = true,
        )
        assertEquals("稍等一下", onRes.first())
        assertEquals("稍等一下子", onRes.last())
        assertEquals(
            4,
            BarCandidates.shapedCount(
                raw = raw,
                input = "udyx",
                fullPinyin = false,
                nineDigits = false,
                chinese = true,
                doublePinyinScheme = DoublePinyinScheme.XIAOHE,
                allowDoublePinyinAbbrev = true,
            ),
        )
    }
}
