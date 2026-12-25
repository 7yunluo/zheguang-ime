// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MixedCandidatesTest {

    private val chinese = listOf("和乐", "喝了", "合", "河")

    @Test
    fun `含字母的候选才算拉丁`() {
        assertTrue(MixedCandidates.isLatin("hello"))
        assertTrue(MixedCandidates.isLatin("iPhone"))
        assertTrue(MixedCandidates.isLatin("哆啦A梦"))
        assertTrue(MixedCandidates.isLatin("B站"))
        assertTrue(MixedCandidates.isLatin("4S店"))
        assertFalse(MixedCandidates.isLatin("我们"))
        assertFalse(MixedCandidates.isLatin("📖"))
        assertFalse(MixedCandidates.isLatin("（1）"))
    }

    @Test
    fun `有汉字的才算混词`() {
        assertTrue(MixedCandidates.hasHan("哆啦A梦"))
        assertTrue(MixedCandidates.hasHan("4S店"))
        assertFalse(MixedCandidates.hasHan("iPhone"))
        assertFalse(MixedCandidates.hasHan(""))
    }

    @Test
    fun `编码比输入长的纯英文才是补全`() {
        assertTrue(MixedCandidates.isCompletion("hello", "hel"))
        assertTrue(MixedCandidates.isCompletion("Hello", "hel"))
        assertTrue(MixedCandidates.isCompletion("women's", "women"))
        assertFalse(MixedCandidates.isCompletion("hello", "hello"))
        // 大小写与撇号不影响整码判定
        assertFalse(MixedCandidates.isCompletion("iPhone", "iphone"))
        assertFalse(MixedCandidates.isCompletion("don't", "dont"))
        // 混词不是补全
        assertFalse(MixedCandidates.isCompletion("哆啦A梦", "duola"))
        // 分隔符不算编码
        assertTrue(MixedCandidates.isCompletion("hello", "he'l"))
    }

    @Test
    fun `摘拉丁候选时中文保持原顺序`() {
        val (words, latin) = MixedCandidates.split(listOf("和乐", "hello", "喝了", "哆啦A梦", "合"))
        assertEquals(listOf("和乐", "喝了", "合"), words)
        assertEquals(listOf("hello", "哆啦A梦"), latin)
    }

    @Test
    fun `拼音拼不出时长英文置顶、短英文靠后`() {
        val result = MixedCandidates.place(
            chinese,
            latin = listOf("hello", "help"),
            input = "hello",
            nineDigits = false,
            context = MixedContext(pinyinValid = false),
        )
        // hello 超过四个键且不是拼音，直接置顶；help 是四字母补全，靠后
        assertEquals(listOf("hello", "和乐", "喝了", "合", "河", "help"), result)
    }

    @Test
    fun `拼音拼不出时混词也排在英文后`() {
        val result = MixedCandidates.place(
            chinese,
            latin = listOf("hello", "哆啦A梦"),
            input = "hello",
            nineDigits = false,
            context = MixedContext(pinyinValid = false),
        )
        assertEquals(listOf("hello", "哆啦A梦", "和乐", "喝了", "合", "河"), result)
    }

    @Test
    fun `读不成拼音时精确短英文排第二位且永远压过前缀补全`() {
        val latin = listOf("hello", "help", "helm", "helmet", "hell")
        val result = MixedCandidates.place(
            chinese,
            latin,
            input = "hell",
            nineDigits = false,
            context = MixedContext(pinyinValid = false),
        )
        // 精确词 hell 排在前缀补全 hello/help/helm 之前，绝不流放到末尾；helmet 超出补全上限接在最后
        assertEquals(
            listOf("和乐", "hell", "hello", "help", "helm", "喝了", "合", "河", "helmet"),
            result,
        )
    }

    @Test
    fun `读不成拼音时补全不占首位`() {
        val result = MixedCandidates.place(
            chinese,
            latin = listOf("help", "hello"),
            input = "hel",
            nineDigits = false,
            context = MixedContext(pinyinValid = false),
        )
        // 三个键的输入只留同长度英文，help/hello 都不出现
        assertEquals(listOf("和乐", "喝了", "合", "河"), result)
    }

    @Test
    fun `不是拼音时放心出长英文补全`() {
        val result = MixedCandidates.place(
            emptyList(),
            latin = listOf("window", "windows", "windowing"),
            input = "windo",
            nineDigits = false,
            context = MixedContext(pinyinValid = false),
        )
        assertEquals(listOf("window", "windows", "windowing"), result)
    }

    @Test
    fun `像拼音时英文补全按长度和前缀筛`() {
        val result = MixedCandidates.place(
            emptyList(),
            latin = listOf("kalaok", "Karaoke"),
            input = "kalao",
            nineDigits = false,
            context = MixedContext(pinyinValid = false),
        )
        // kalaok 是前缀长补全；Karaoke 不是前缀
        assertEquals(listOf("kalaok"), result)
    }

    @Test
    fun `四字母整码英文排在长补全之前且留在第二位`() {
        val result = MixedCandidates.place(
            chinese,
            latin = listOf("hell", "hello"),
            input = "hell",
            nineDigits = false,
            context = MixedContext(pinyinValid = false),
        )
        assertEquals(listOf("和乐", "hell", "hello", "喝了", "合", "河"), result)
    }

    @Test
    fun `三字母整码英文留在第二位且长补全被过滤`() {
        val result = MixedCandidates.place(
            listOf("木马", "木门", "牧民"),
            latin = listOf("mum", "mummy", "Mumbai"),
            input = "mum",
            nineDigits = false,
            context = MixedContext(pinyinValid = false),
        )
        // mummy/Mumbai 在像拼音的 3 键输入下不出现，精确词 mum 留在第二位
        assertEquals(listOf("木马", "mum", "木门", "牧民"), result)
    }

    @Test
    fun `打一半的拼音不先出英文补全`() {
        val result = MixedCandidates.place(
            listOf("我们", "我", "窝"),
            latin = listOf("woman", "women"),
            input = "wom",
            nineDigits = false,
            context = MixedContext(pinyinValid = false),
        )
        assertEquals(listOf("我们", "我", "窝"), result)
    }

    @Test
    fun `单个声母也按拼音筛英文`() {
        val result = MixedCandidates.place(
            listOf("是", "上"),
            latin = listOf("she", "ship"),
            input = "sh",
            nineDigits = false,
            context = MixedContext(pinyinValid = false),
        )
        assertEquals(listOf("是", "上"), result)
    }

    @Test
    fun `没有中文候选时不合长度的补全也不出现`() {
        val result = MixedCandidates.place(
            emptyList(),
            latin = listOf("help", "hello"),
            input = "hel",
            nineDigits = false,
            context = MixedContext(pinyinValid = false),
        )
        assertEquals(emptyList(), result)
    }

    @Test
    fun `两字母整码英文留在第二位，两键补全仍接在最后`() {
        val result = MixedCandidates.place(
            chinese,
            latin = listOf("hi", "him", "his"),
            input = "hi",
            nineDigits = false,
            context = MixedContext(pinyinValid = false),
        )
        assertEquals(listOf("和乐", "hi", "喝了", "合", "河", "him", "his"), result)
    }

    @Test
    fun `不像拼音时长英文置顶混词第二位`() {
        val result = MixedCandidates.place(
            chinese,
            latin = listOf("hellos", "哆啦A梦"),
            input = "hellos",
            nineDigits = false,
            context = MixedContext(pinyinValid = false),
        )
        assertEquals(listOf("hellos", "哆啦A梦", "和乐", "喝了", "合", "河"), result)
    }

    @Test
    fun `整串是合法拼音时短英文不出`() {
        val window = List(BarCandidates.SORT_WINDOW) { "很$it" }
        val result = MixedCandidates.place(
            window,
            latin = listOf("hen", "HEN"),
            input = "hen",
            nineDigits = false,
            context = MixedContext(pinyinValid = true),
        )
        assertEquals(window, result)
    }

    @Test
    fun `像拼音但不算合法拼音时长补全排第二位`() {
        val window = List(BarCandidates.SORT_WINDOW) { "卡$it" }
        val result = MixedCandidates.place(
            window,
            latin = listOf("kalaok", "Karaoke"),
            input = "kalao",
            nineDigits = false,
            context = MixedContext(pinyinValid = false),
        )
        assertEquals(1, result.indexOf("kalaok"))
        // Karaoke 不是前缀，不出现
        assertEquals(-1, result.indexOf("Karaoke"))
    }

    @Test
    fun `整串是合法拼音时纯英文整批不出`() {
        val result = MixedCandidates.place(
            chinese,
            latin = listOf("women", "women's", "哆啦A梦"),
            input = "women",
            nineDigits = false,
            context = MixedContext(pinyinValid = true),
        )
        assertEquals(listOf("和乐", "哆啦A梦", "喝了", "合", "河"), result)
    }

    @Test
    fun `合法拼音没有中文候选时也不出英文`() {
        val result = MixedCandidates.place(
            emptyList(),
            latin = listOf("women"),
            input = "women",
            nineDigits = false,
            context = MixedContext(pinyinValid = true),
        )
        assertEquals(emptyList(), result)
    }

    @Test
    fun `中文候选不够填满目标位置时接在后面`() {
        val result = MixedCandidates.place(
            listOf("和"),
            latin = listOf("hi"),
            input = "hi",
            nineDigits = false,
            context = MixedContext(pinyinValid = false),
        )
        assertEquals(listOf("和", "hi"), result)
        val mixedFirst = MixedCandidates.place(
            emptyList(),
            latin = listOf("哆啦A梦", "hello"),
            input = "duolaameng",
            nineDigits = false,
            context = MixedContext(pinyinValid = true),
        )
        assertEquals(listOf("哆啦A梦"), mixedFirst)
    }

    @Test
    fun `三字母整码英文不抢中文首位但排在长补全之前`() {
        val result = MixedCandidates.place(
            listOf("所以", "所有", "索引"),
            latin = listOf("soy", "soybean"),
            input = "soy",
            nineDigits = false,
            context = MixedContext(pinyinValid = false),
        )
        assertEquals(listOf("所以", "soy", "soybean", "所有", "索引"), result)
    }

    @Test
    fun `五字母整码英文在拼音拼不出时置顶`() {
        val result = MixedCandidates.place(
            listOf("我们", "我"),
            latin = listOf("hello"),
            input = "hello",
            nineDigits = false,
            context = MixedContext(pinyinValid = false),
        )
        assertEquals(listOf("hello", "我们", "我"), result)
    }

    @Test
    fun `没有中文候选时短英文也能置顶`() {
        val result = MixedCandidates.place(
            emptyList(),
            latin = listOf("soy", "soybean"),
            input = "soy",
            nineDigits = false,
            context = MixedContext(pinyinValid = false),
        )
        assertEquals(listOf("soy", "soybean"), result)
    }

    @Test
    fun `九键不看输入能不能读成拼音`() {
        val result = MixedCandidates.place(
            chinese,
            latin = listOf("hello", "哆啦A梦", "hellos"),
            input = "43556",
            nineDigits = true,
            context = MixedContext(pinyinValid = false),
        )
        // 前排只留一条英文，其余接在最后
        assertEquals(listOf("和乐", "哆啦A梦", "喝了", "hello", "合", "河", "hellos"), result)
    }

    @Test
    fun `九键不补全`() {
        val result = MixedCandidates.place(
            chinese,
            latin = listOf("hello", "hellos"),
            input = "43556",
            nineDigits = true,
            context = MixedContext(pinyinValid = true),
        )
        assertEquals(listOf("和乐", "喝了", "合", "hello", "河", "hellos"), result)
    }

    @Test
    fun `九键的短码英文也进前排`() {
        val result = MixedCandidates.place(
            chinese,
            latin = listOf("gun"),
            input = "486",
            nineDigits = true,
            context = MixedContext(pinyinValid = true),
        )
        assertEquals(listOf("和乐", "喝了", "合", "gun", "河"), result)
    }

    @Test
    fun `没有拉丁候选时原样返回`() {
        val result = MixedCandidates.place(chinese, emptyList(), "he", nineDigits = false)
        assertEquals(chinese, result)
    }

    @Test
    fun `自学习长英文与含大写英文在合法拼音下也进第二位且不抢中文首位`() {
        val result = MixedCandidates.place(
            listOf("折光", "这光"),
            latin = listOf("ZheGuang", "zheguang"),
            input = "zheguang",
            nineDigits = false,
            context = MixedContext(pinyinValid = true, learnedWords = setOf("ZheGuang")),
        )
        assertEquals(listOf("折光", "ZheGuang", "这光"), result)

        val apiResult = MixedCandidates.place(
            listOf("阿批", "阿皮"),
            latin = listOf("API"),
            input = "api",
            nineDigits = false,
            context = MixedContext(pinyinValid = true, learnedWords = setOf("API")),
        )
        assertEquals(listOf("阿批", "API", "阿皮"), apiResult)

        // 小写短词在合法拼音下仍然不出，避免污染正常中文打字
        val shortLower = MixedCandidates.place(
            listOf("那么", "那末"),
            latin = listOf("name"),
            input = "name",
            nineDigits = false,
            context = MixedContext(pinyinValid = true, learnedWords = setOf("name")),
        )
        assertEquals(listOf("那么", "那末"), shortLower)
    }

    @Test
    fun `BarCandidates 合并自学习英文并保留大小写去重`() {
        val result = BarCandidates.assemble(
            raw = listOf("安提", "antigravity", "看go"),
            input = "antigravity",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            mixed = MixedContext(pinyinValid = false),
            learnedEnglish = listOf("Antigravity"),
        )
        assertEquals("Antigravity", result.first())
        assertFalse("antigravity" in result)
        assertTrue("看go" in result)
    }
}
