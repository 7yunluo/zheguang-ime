// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CandidateOrderTest {

    private val common = setOf('你', '好', '的', '我', '天', '气')

    @Test
    fun `生僻字候选排到最后但用户词库词不后置`() {
        val input = listOf("你", "擬", "张彧", "好", "齯", "的")
        assertEquals(
            listOf("你", "张彧", "好", "的", "擬", "齯"),
            CandidateOrder.partition(input, common, setOf("张彧")),
        )
    }

    @Test
    fun `繁体候选也能认出用户词库里的简体的词`() {
        val input = listOf("擬", "電腦", "你")
        // 词库统一存简体、候选在繁体模式下是繁体，比对前要归一，否则用户词会被当生僻后置
        assertEquals(
            listOf("電腦", "你", "擬"),
            CandidateOrder.partition(input, common, setOf("电脑")),
        )
    }

    @Test
    fun `全是常用字时保持原顺序`() {
        val input = listOf("你好", "我", "的")
        assertTrue(CandidateOrder.partition(input, common) === input)
    }

    @Test
    fun `标点和字母不算生僻`() {
        val input = listOf("擬", "ok", "，", "你")
        assertEquals(listOf("ok", "，", "你", "擬"), CandidateOrder.partition(input, common))
    }

    @Test
    fun `空集合时原样返回`() {
        val input = listOf("你", "擬")
        assertTrue(CandidateOrder.partition(input, emptySet()) === input)
    }

    @Test
    fun `扩展区生僻字和 BMP 生僻字一样排到后面`() {
        val common = setOf('送', '松', '宋', '颂')
        // 𪨊 是扩展 B 的代理对，㐀 是扩展 A 的字，都不在常用字表里
        val input = listOf("送", "𪨊", "松", "㐀", "宋", "颂")
        assertEquals(
            listOf("送", "松", "宋", "颂", "𪨊", "㐀"),
            CandidateOrder.partition(input, common),
        )
    }

    @Test
    fun `扩展区生僻字连在一起也整体后置`() {
        val input = listOf("送", "𪨊𪨊", "松")
        assertEquals(
            listOf("送", "松", "𪨊𪨊"),
            CandidateOrder.partition(input, setOf('送', '松')),
        )
    }

    @Test
    fun `随包常用字表能读到且含常用字`() {
        val chars = CandidateOrder.loadCommonChars()
        assertTrue(chars.size > 2000, "常用字表应有几千字，实际 ${chars.size}")
        assertTrue('的' in chars)
        assertTrue('你' in chars)
        assertTrue('書' in chars && '國' in chars && '頭' in chars && '髮' in chars, "简繁切换后繁体候选也应按常用字排序")
    }

    @Test
    fun `emoji 认表情也认符号，但不认汉字和扩展区生僻字`() {
        assertTrue(CandidateOrder.isEmoji("📖"))
        assertTrue(CandidateOrder.isEmoji("❤️"))
        assertTrue(CandidateOrder.isEmoji("🇺🇸"))
        assertTrue(CandidateOrder.isEmoji("1️⃣"))
        assertFalse(CandidateOrder.isEmoji("书"))
        assertFalse(CandidateOrder.isEmoji("𬬸"))
        assertFalse(CandidateOrder.isEmoji("書📖"))
        assertFalse(CandidateOrder.isEmoji(""))
    }

    @Test
    fun `拆表情时挂在它前面那个词上`() {
        val (words, emojiByWord) = CandidateOrder.splitEmoji(
            listOf("书", "📖", "📚", "数", "术", "树", "🌳"),
        )
        assertEquals(listOf("书", "数", "术", "树"), words)
        assertEquals(mapOf("书" to "📖", "树" to "🌳"), emojiByWord)
    }

    @Test
    fun `开头就是表情时直接丢掉`() {
        val (words, emojiByWord) = CandidateOrder.splitEmoji(listOf("🔥", "火"))
        assertEquals(listOf("火"), words)
        assertTrue(emojiByWord.isEmpty())
    }

    @Test
    fun `挂回去时排序换了位置也跟着自己的词`() {
        val ordered = listOf("面包", "绵薄", "面", "免")
        val emojiByWord = mapOf("绵薄" to "🥖", "面包" to "🍞")
        // 长的排前面时「面」跟着走，但整栏只留第一个表情
        assertEquals(listOf("面包", "🍞", "绵薄", "面", "免"), CandidateOrder.attachEmoji(ordered, emojiByWord))
    }

    @Test
    fun `表情的词被裁掉时表情一起消失`() {
        val ordered = listOf("面包", "绵薄")
        val emojiByWord = mapOf("树" to "🌳")
        assertEquals(ordered, CandidateOrder.attachEmoji(ordered, emojiByWord))
    }

    @Test
    fun `BMP 里的表情符号也认得出来`() {
        assertTrue(CandidateOrder.isEmoji("㊙️"))
        assertTrue(CandidateOrder.isEmoji("㊗️"))
        assertTrue(CandidateOrder.isEmoji("™️"))
        assertTrue(CandidateOrder.isEmoji("♀"))
        assertTrue(CandidateOrder.isEmoji("♥"))
    }

    @Test
    fun `单键输入时表情不会跑到第一位`() {
        // rime 打 m 的真实候选片段：秘 后面跟着 ㊙️，㊙️ 带变体选择符、两个码点
        val raw = listOf("吗", "没", "马", "🐴", "🐎", "迷", "秘", "㊙️", "模")
        val (words, emojiByWord) = CandidateOrder.splitEmoji(raw)
        assertEquals(listOf("吗", "没", "马", "迷", "秘", "模"), words)
        val ordered = CandidateOrder.partition(words, emptySet())
        val result = CandidateOrder.attachEmoji(ordered, emojiByWord)
        assertEquals("吗", result.first())
        assertEquals(listOf("马", "🐴"), result.subList(2, 4))
        assertFalse(result.any { it == "㊙️" })
    }

    @Test
    fun `tag 字符拼出来的旗子也算表情`() {
        val england = "\uD83C\uDFF4\uDB40\uDC67\uDB40\uDC62\uDB40\uDC65\uDB40\uDC6E\uDB40\uDC67\uDB40\uDC7F"
        assertTrue(CandidateOrder.isEmoji(england))
        assertTrue(CandidateOrder.isEmoji("\uD83C\uDFF4"))
        // 有词可挂时挂在词后面，不会因为七个码点被排到最前面
        val (words, emojiByWord) = CandidateOrder.splitEmoji(listOf("英格兰", england, "苏格兰"))
        assertEquals(listOf("英格兰", "苏格兰"), words)
        assertEquals(england, emojiByWord["英格兰"])
    }

    @Test
    fun `用户词按给定顺序提到最前并去重`() {
        val input = listOf("你", "你好", "拟", "泥")
        assertEquals(
            listOf("泥", "你好", "你", "拟"),
            CandidateOrder.promote(input, listOf("泥", "你好")),
        )
    }

    @Test
    fun `候选里没有的用户词也会补进来`() {
        val input = listOf("你", "拟")
        assertEquals(listOf("泥", "你", "拟"), CandidateOrder.promote(input, listOf("泥")))
    }

    @Test
    fun `没有置顶词时原样返回`() {
        val input = listOf("你", "拟")
        assertTrue(CandidateOrder.promote(input, emptyList()) === input)
    }

    @Test
    fun `用户词优先于系统词典可进入首位，多条按累计次数降序`() {
        val input = listOf("首选", "次选", "第三", "第四", "第五", "学习词") +
            (1..30).map { "普通$it" } + listOf("靠后词")
        val once = CandidateOrder.rankWithLearnedBoost(
            input,
            listOf(CandidateOrder.LearnedCandidate("靠后词", 1)),
        )
        val multi = CandidateOrder.rankWithLearnedBoost(
            input,
            listOf(
                CandidateOrder.LearnedCandidate("靠后词", 1),
                CandidateOrder.LearnedCandidate("学习词", 10),
            ),
        )

        // 仅 1 次非近期偶发选中不劫持系统首位，平滑落到第 2 位；多次选中稳定进入首位
        assertEquals("首选", once[0])
        assertEquals("靠后词", once[1])
        assertEquals("学习词", multi[0])
        assertEquals("靠后词", multi[1])
        assertEquals("首选", multi[2])
    }

    @Test
    fun `系统首选本身也在用户词中时按用户使用次数公平竞争首位`() {
        val wuw = CandidateOrder.rankWithLearnedBoost(
            listOf("无畏", "无误", "呜呜"),
            listOf(
                CandidateOrder.LearnedCandidate("呜呜", 3427),
                CandidateOrder.LearnedCandidate("无畏", 4),
            ),
        )
        assertEquals(listOf("呜呜", "无畏", "无误"), wuw)

        val keepFirst = CandidateOrder.rankWithLearnedBoost(
            listOf("学习词", "次选", "第三"),
            listOf(CandidateOrder.LearnedCandidate("学习词", 1)),
        )
        assertEquals(listOf("学习词", "次选", "第三"), keepFirst)
    }

    @Test
    fun `候选里没有的新学词即使原候选很长也直接补到首位`() {
        val longRaw = listOf("与八股", "与八") + (1..40).map { "单$it" }
        // 非近期且 count==1 的偶发导入 OOV 词不劫持非空系统首位（降落次选位）
        val oneOff = CandidateOrder.rankWithLearnedBoost(
            longRaw,
            listOf(CandidateOrder.LearnedCandidate("鱼八股", 1)),
        )
        assertEquals("与八股", oneOff[0])
        assertEquals("鱼八股", oneOff[1])

        // 近期刚学（recentAt>0）或重复确认（count>=2）的 OOV 新学词直接补到首位
        val recent = CandidateOrder.rankWithLearnedBoost(
            longRaw,
            listOf(CandidateOrder.LearnedCandidate("鱼八股", 1, recentAt = 1_000L)),
        )
        assertEquals("鱼八股", recent[0])
        assertEquals("与八股", recent[1])
        assertEquals("与八", recent[2])
    }

    @Test
    fun `近期刚选中的低次数单字降级为第 2 位热槽，不抢占历史高次数首位`() {
        val result = CandidateOrder.rankWithLearnedBoost(
            listOf("领", "灵", "玲", "泠"),
            listOf(
                CandidateOrder.LearnedCandidate("玲", 662, recentAt = 0L),
                CandidateOrder.LearnedCandidate("灵", 66, recentAt = 0L),
                CandidateOrder.LearnedCandidate("泠", 3, recentAt = 1000L),
            ),
        )
        assertEquals(listOf("玲", "泠", "灵", "领"), result)
    }

    @Test
    fun `软置顶候选仅前移到第 2 位起，绝不劫持第 1 位首选`() {
        val input = listOf("时候", "是很", "事后", "适合")
        assertEquals(
            listOf("时候", "适合", "是很", "事后"),
            CandidateOrder.promoteToSecondSlot(input, listOf("适合")),
        )
        assertEquals(
            input,
            CandidateOrder.promoteToSecondSlot(input, listOf("时候")),
        )
    }

    @Test
    fun `退出热窗口后按对数词频加余温分排序，高频用户单字居首`() {
        val result = CandidateOrder.rankWithLearnedBoost(
            listOf("领", "灵", "玲", "泠"),
            listOf(
                CandidateOrder.LearnedCandidate("玲", 662, recentAt = 0L, score = 6.50),
                CandidateOrder.LearnedCandidate("灵", 66, recentAt = 0L, score = 4.20),
                CandidateOrder.LearnedCandidate("泠", 3, recentAt = 0L, score = 5.10),
            ),
        )
        assertEquals(listOf("玲", "泠", "灵", "领"), result)
    }

    @Test
    fun `emoji 挂靠原词可正确反查，即使中间插入符号或同表情对应不同词长`() {
        val bar = listOf("输在哪", "是在哪", "书在哪", "输在", "数载", "书", "📖", "数")
        val emojiByWord = mapOf("书" to "📖")
        assertEquals("书", CandidateOrder.emojiAnchorOf(bar, "📖", emojiByWord))

        // 同一个表情同时对应多字词和单字时，按实际展示位置前最近的映射词反查
        val multi = listOf("书本在哪", "书本", "📖", "书", "数")
        val multiMap = mapOf("书本" to "📖", "书" to "📖")
        assertEquals("书本", CandidateOrder.emojiAnchorOf(multi, "📖", multiMap))

        // 首位词与它的表情之间插了符号候选时跳过忽略项仍能定位原词
        val withSymbol = listOf("书", "←", "📖", "数")
        assertEquals("书", CandidateOrder.emojiAnchorOf(withSymbol, "📖", emojiByWord, setOf("←")))
    }

    @Test
    fun `按读音过滤候选时表情紧跟原词一起归组`() {
        val raw = listOf("输在哪", "书", "📖", "数", "术")
        val partitioned = CandidateOrder.partitionKeepingEmoji(raw) { it == "书" || it == "数" }
        assertEquals(listOf("书", "📖", "数", "输在哪", "术"), partitioned)
    }
}
