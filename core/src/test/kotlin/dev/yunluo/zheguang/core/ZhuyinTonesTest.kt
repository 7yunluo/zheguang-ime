// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ZhuyinTonesTest {

    @Test
    fun parseKeepsToneOnTheSyllableItFollows() {
        // 大千键位：s=ㄋ u=ㄧ c=ㄏ l=ㄠ 3=ˇ 6=ˊ 4=ˋ 7=˙
        assertEquals(listOf(ZhuyinTones.Syllable("ㄋㄧ", null)), ZhuyinTones.parse("su"))
        assertEquals(listOf(ZhuyinTones.Syllable("ㄋㄧ", 3)), ZhuyinTones.parse("su3"))
        assertEquals(listOf(ZhuyinTones.Syllable("ㄋㄧ", 2)), ZhuyinTones.parse("su6"))
        assertEquals(
            listOf(ZhuyinTones.Syllable("ㄋㄧ", 3), ZhuyinTones.Syllable("ㄏㄠ", 3)),
            ZhuyinTones.parse("su3cl3"),
        )
        // 声调只打在最后一个音节上，前面的音节就没有声调
        assertEquals(
            listOf(ZhuyinTones.Syllable("ㄋㄧ", null), ZhuyinTones.Syllable("ㄏㄠ", 3)),
            ZhuyinTones.parse("sucl3"),
        )
        assertEquals(
            listOf(ZhuyinTones.Syllable("ㄋㄧ", 1), ZhuyinTones.Syllable("ㄏㄠ", null)),
            ZhuyinTones.parse("su'cl"),
        )
        // 空格打出来的分隔符就是一聲
        assertEquals(
            listOf(ZhuyinTones.Syllable("ㄋㄧ", 1), ZhuyinTones.Syllable("ㄏㄠ", 1)),
            ZhuyinTones.parse("su'cl'"),
        )
    }

    @Test
    fun spansCountTheKeysEachSyllableEats() {
        // 大千键位：s=ㄋ u=ㄧ c=ㄏ l=ㄠ 3=ˇ；声调键算按过的键
        assertEquals(
            listOf(ZhuyinTones.Span("ㄋㄧ", null, 2), ZhuyinTones.Span("ㄏㄠ", 3, 3)),
            ZhuyinTones.spans("sucl3"),
        )
        // 空格打出的一声只标声调，不算按键
        assertEquals(
            listOf(ZhuyinTones.Span("ㄋㄧ", 1, 2), ZhuyinTones.Span("ㄏㄠ", null, 2)),
            ZhuyinTones.spans("su'cl"),
        )
        assertNull(ZhuyinTones.spans("3"))
    }

    @Test
    fun consumedKeysFollowTheSyllablesTheCandidateCovers() {
        // su3=ㄋㄧˇ cl3=ㄏㄠˇ：单字候选只吃掉第一个音节
        assertEquals(3, ZhuyinTones.consumedKeys("你", "su3cl3"))
        assertEquals(6, ZhuyinTones.consumedKeys("你好", "su3cl3"))
        // 不打声调时按实际按下的键算
        assertEquals(2, ZhuyinTones.consumedKeys("你", "sucl"))
        assertEquals(2, ZhuyinTones.consumedKeys("你", "su'cl"))
        // 字数多过音节数、候选不是汉字、输入切不出音节都判不出来
        assertNull(ZhuyinTones.consumedKeys("你好嗎", "su3cl3"))
        assertNull(ZhuyinTones.consumedKeys("hello", "su3"))
        assertNull(ZhuyinTones.consumedKeys("你", "3"))
    }

    @Test
    fun parseRejectsCodesWithoutSyllable() {
        // 连着两个声调、或者一上来就是声调，都不是能解析的输入
        assertNull(ZhuyinTones.parse("36"))
        assertNull(ZhuyinTones.parse("3"))
    }

    @Test
    fun syllableSymbolsFollowBopomofo() {
        assertEquals("ㄋㄧ", ZhuyinTones.symbolsOf("ni"))
        assertEquals("ㄏㄠ", ZhuyinTones.symbolsOf("hao"))
        assertEquals("ㄓ", ZhuyinTones.symbolsOf("zhi"))
        assertEquals("ㄙ", ZhuyinTones.symbolsOf("si"))
        assertEquals("ㄐㄩ", ZhuyinTones.symbolsOf("ju"))
        assertEquals("ㄌㄩㄝ", ZhuyinTones.symbolsOf("lüe"))
        assertEquals("ㄧㄥ", ZhuyinTones.symbolsOf("ying"))
        assertEquals("ㄨㄥ", ZhuyinTones.symbolsOf("weng"))
        assertEquals("ㄩㄥ", ZhuyinTones.symbolsOf("yong"))
        assertEquals("ㄦ", ZhuyinTones.symbolsOf("er"))
        assertNull(ZhuyinTones.symbolsOf("hm"))
    }

    @Test
    fun readingSplitsIntoBaseAndTone() {
        assertEquals("ni" to 3, ZhuyinTones.splitReading("nǐ"))
        assertEquals("hao" to 2, ZhuyinTones.splitReading("háo"))
        assertEquals("lv" to 4, ZhuyinTones.splitReading("lǜ"))
        // 不带调符号的是轻声
        assertEquals("de" to 5, ZhuyinTones.splitReading("de"))
        assertNull(ZhuyinTones.splitReading(""))
    }

    @Test
    fun rankPutsMatchingToneFirst() {
        val all = listOf("你", "泥", "逆", "拟")
        // 你 nǐ / 泥 ní,nì,nǐ / 逆 nì / 拟 nǐ
        assertEquals(listOf("泥", "你", "逆", "拟"), ZhuyinTones.rank(all, "su6"))
        assertEquals(listOf("你", "泥", "拟", "逆"), ZhuyinTones.rank(all, "su3"))
        assertEquals(listOf("泥", "逆", "你", "拟"), ZhuyinTones.rank(all, "su4"))
        // 没打声调时一条都不动
        assertEquals(all, ZhuyinTones.rank(all, "su"))
    }

    @Test
    fun rankTreatsSeparatorAsFirstTone() {
        val all = listOf("他", "塔", "塌")
        // 他 tā / 塔 tǎ / 塌 tā：空格打出的一声把塔挪到后面
        assertEquals(listOf("他", "塌", "塔"), ZhuyinTones.rank(all, "w8'"))
    }

    @Test
    fun rankKeepsCandidatesItCannotJudge() {
        val all = listOf("你好", "泥好", "你好吗")
        // 你只有 nǐ，打第二声时对不上；字数多过音节数的候选判不出来，原样留着
        assertEquals(listOf("泥好", "你好吗", "你好"), ZhuyinTones.rank(all, "su6cl3"))
    }

    @Test
    fun rankComparesPrefixCandidatesByFirstSyllables() {
        val all = listOf("你", "泥")
        // 只打了一个字的部分候选，按第一音节比：泥 ní 对得上，你 nǐ 挪到后面
        assertEquals(listOf("泥", "你"), ZhuyinTones.rank(all, "su6cl3"))
    }
}
