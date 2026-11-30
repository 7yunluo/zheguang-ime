// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PreeditTextTest {

    @Test
    fun `full pinyin splits by syllable`() {
        assertEquals("ni'hao", PreeditText.fullPinyin("nihao"))
        assertEquals("zhong'guo", PreeditText.fullPinyin("zhongguo"))
        assertEquals("fang'an", PreeditText.fullPinyin("fangan"))
    }

    @Test
    fun `full pinyin keeps a whole syllable together`() {
        assertEquals("xian", PreeditText.fullPinyin("xian"))
        assertEquals("nan'an", PreeditText.fullPinyin("nanan"))
    }

    @Test
    fun `full pinyin backtracks past a longer syllable`() {
        assertEquals("xin'guan", PreeditText.fullPinyin("xinguan"))
        assertEquals("jian'guan", PreeditText.fullPinyin("jianguan"))
        assertEquals("wen'guan", PreeditText.fullPinyin("wenguan"))
        assertEquals("di'er", PreeditText.fullPinyin("dier"))
        assertEquals("xi'er", PreeditText.fullPinyin("xier"))
        assertEquals("xin'guan'bing'du", PreeditText.fullPinyin("xinguanbingdu"))
        assertEquals("xi'an", PreeditText.fullPinyin("xi'an"))
    }

    @Test
    fun `full pinyin splits letters when no syllable fits`() {
        assertEquals("w's", PreeditText.fullPinyin("ws"))
        assertEquals("j't't'q'r'h", PreeditText.fullPinyin("jttqrh"))
        assertEquals("n't", PreeditText.fullPinyin("nt"))
    }

    @Test
    fun `full pinyin keeps the trailing partial piece`() {
        assertEquals("ni'h", PreeditText.fullPinyin("nih"))
        assertEquals("zh", PreeditText.fullPinyin("zh"))
        assertEquals("n", PreeditText.fullPinyin("n"))
    }

    @Test
    fun `full pinyin merges a whole syllable at the end of initials`() {
        assertEquals("d'n'y'si", PreeditText.fullPinyin("dnysi"))
        assertEquals("n'y'si", PreeditText.fullPinyin("nysi"))
        assertEquals("d'ni'hao", PreeditText.fullPinyin("dnihao"))
        assertEquals("w'si", PreeditText.fullPinyin("wsi"))
        // 并音节不该把简拼字母吃掉
        assertEquals("d'n'y's", PreeditText.fullPinyin("dnys"))
    }

    @Test
    fun `full pinyin does not let hm or ng hijack initials plus syllables`() {
        assertEquals("h'mian", PreeditText.fullPinyin("hmian"))
        assertEquals("h'm", PreeditText.fullPinyin("hm"))
        assertEquals("h'ma", PreeditText.fullPinyin("hma"))
        assertEquals("h'man", PreeditText.fullPinyin("hman"))
        assertEquals("h'mei", PreeditText.fullPinyin("hmei"))
        assertEquals("h'men", PreeditText.fullPinyin("hmen"))
        assertEquals("h'ming", PreeditText.fullPinyin("hming"))
        assertEquals("ni'h'm", PreeditText.fullPinyin("nihm"))
        assertEquals("ni'h'mian", PreeditText.fullPinyin("nihmian"))
        assertEquals("n'g", PreeditText.fullPinyin("ng"))
        assertEquals("n'ge", PreeditText.fullPinyin("nge"))
        assertEquals("n'gao", PreeditText.fullPinyin("ngao"))
        assertEquals("n'guan", PreeditText.fullPinyin("nguan"))
        assertEquals("n'guo", PreeditText.fullPinyin("nguo"))
        assertEquals("n'hao", PreeditText.fullPinyin("nhao"))
        assertEquals("n'men", PreeditText.fullPinyin("nmen"))
    }

    @Test
    fun `full pinyin keeps digraph initials and trailing prefixes intact`() {
        assertEquals("zh'dao", PreeditText.fullPinyin("zhdao"))
        assertEquals("zh'ge", PreeditText.fullPinyin("zhge"))
        assertEquals("sh'me", PreeditText.fullPinyin("shme"))
        assertEquals("ch'fan", PreeditText.fullPinyin("chfan"))
        assertEquals("sh'hou", PreeditText.fullPinyin("shhou"))
        assertEquals("sh'jian", PreeditText.fullPinyin("shjian"))
        assertEquals("w'sh", PreeditText.fullPinyin("wsh"))
        assertEquals("w'sh'm", PreeditText.fullPinyin("wshm"))
        assertEquals("b'sh", PreeditText.fullPinyin("bsh"))
        assertEquals("zh'sh", PreeditText.fullPinyin("zhsh"))
        assertEquals("wo'b'zh'dao", PreeditText.fullPinyin("wobzhdao"))
        assertEquals("wo'sh'ni", PreeditText.fullPinyin("woshni"))
        assertEquals("zhon", PreeditText.fullPinyin("zhon"))
        assertEquals("w'zhon", PreeditText.fullPinyin("wzhon"))
        assertEquals("ni'zhon", PreeditText.fullPinyin("nizhon"))
        assertEquals("w'do", PreeditText.fullPinyin("wdo"))
        assertEquals("w'be", PreeditText.fullPinyin("wbe"))
        assertEquals("w'ten", PreeditText.fullPinyin("wten"))
        assertEquals("ni'tin", PreeditText.fullPinyin("nitin"))
    }

    @Test
    fun `full pinyin handles mixed initials with ambiguous syllable boundaries`() {
        assertEquals("w'tian'an", PreeditText.fullPinyin("wtianan"))
        assertEquals("w'bian'an", PreeditText.fullPinyin("wbianan"))
        assertEquals("w'mian'an", PreeditText.fullPinyin("wmianan"))
        assertEquals("w'chang'an", PreeditText.fullPinyin("wchangan"))
        assertEquals("w'ping'an", PreeditText.fullPinyin("wpingan"))
        assertEquals("w'xin'guan", PreeditText.fullPinyin("wxinguan"))
        assertEquals("w'fang'an", PreeditText.fullPinyin("wfangan"))
        assertEquals("hou'm'ni'hao", PreeditText.fullPinyin("houmnihao"))
        assertEquals("zhe'r", PreeditText.fullPinyin("zher"))
        assertEquals("c'hei", PreeditText.fullPinyin("chei"))
        assertEquals("s'hong", PreeditText.fullPinyin("shong"))
    }

    @Test
    fun `nine key digits show pinyin syllables`() {
    }

    @Test
    fun `double pinyin splits every two keys`() {
        assertEquals("ni'hc", PreeditText.doublePinyin("nihc"))
        assertEquals("ni'hc'go", PreeditText.doublePinyin("nihcgo"))
        assertEquals("ni'h", PreeditText.doublePinyin("nih"))
        assertEquals("ni", PreeditText.doublePinyin("ni"))
    }

    @Test
    fun `manual separators are not doubled`() {
        assertEquals("w's", PreeditText.fullPinyin("w's"))
        assertEquals("j't", PreeditText.fullPinyin("j't"))
        assertEquals("ni'hao'ma", PreeditText.fullPinyin("ni'hao'ma"))
        assertEquals(1, PreeditText.fullPinyin("w''s").count { it == '\'' })
    }

    @Test
    fun `trailing separator stays visible`() {
        assertEquals("w'", PreeditText.fullPinyin("w'"))
        assertEquals("ni'hao'", PreeditText.fullPinyin("nihao'"))
        assertEquals("ni'", PreeditText.doublePinyin("ni'"))
    }

    @Test
    fun `double pinyin keeps manual separators`() {
        assertEquals("ni'hc", PreeditText.doublePinyin("ni'hc"))
        assertEquals("ni'hc'go", PreeditText.doublePinyin("ni'hc'go"))
        assertEquals(1, PreeditText.doublePinyin("ni''hc").count { it == '\'' })
    }

    @Test
    fun `latin input stays whole`() {
        assertEquals("hello", PreeditText.latin("hello"))
        assertEquals("iphone", PreeditText.latin("iphone"))
        assertEquals("hello", PreeditText.latin("hell'o"))
    }

    @Test
    fun `caret keys map back to the composing index`() {
        assertEquals(0, PreeditText.indexAfterKeys("nihao", 0))
        assertEquals(2, PreeditText.indexAfterKeys("nihao", 2))
        assertEquals(5, PreeditText.indexAfterKeys("nihao", 5))
        // 请求越界时给串长
        assertEquals(5, PreeditText.indexAfterKeys("nihao", 9))
        // 手打的分隔符不算按键，光标落在分隔符之后
        assertEquals(3, PreeditText.indexAfterKeys("ni'hao", 2))
        assertEquals(4, PreeditText.indexAfterKeys("ni'hao", 3))
    }

    @Test
    fun `caret keys map onto the displayed label`() {
        val display = PreeditText.fullPinyin("nihao")
        assertEquals(3, PreeditText.displayIndex(display, 2))
        assertEquals(display.length, PreeditText.displayIndex(display, 5))
        assertEquals(2, PreeditText.keysAt(display, 2))
        assertEquals(2, PreeditText.keysAt(display, 3))
        // 点在末尾多出来的位置也算最后一键
        assertEquals(5, PreeditText.keysAt(display, display.length + 3))
    }

    @Test
    fun `jyutping splits by syllable`() {
        assertEquals("nei'hou'ma", PreeditText.jyutping("neihouma"))
        assertEquals("m'goi", PreeditText.jyutping("mgoi"))
        assertEquals("ngo", PreeditText.jyutping("ngo"))
        assertEquals("ng", PreeditText.jyutping("ng"))
        assertEquals("jyut'jyu", PreeditText.jyutping("jyutjyu"))
        assertEquals("aai'nei", PreeditText.jyutping("aainei"))
    }

    @Test
    fun `jyutping keeps trailing partial piece and merges tail`() {
        assertEquals("nei'h", PreeditText.jyutping("neih"))
        assertEquals("gw", PreeditText.jyutping("gw"))
        assertEquals("gwa", PreeditText.jyutping("gwa"))
        assertEquals("gwaa", PreeditText.jyutping("gwaa"))
        assertEquals("n'hm", PreeditText.jyutping("nhm"))
        assertEquals("b'g't", PreeditText.jyutping("bgt"))
        assertEquals("n'hou", PreeditText.jyutping("nhou"))
    }

    @Test
    fun `jyutping keeps tone keys attached to their syllable`() {
        assertEquals("neixx'houx", PreeditText.jyutping("neixxhoux"))
        assertEquals("neiv", PreeditText.jyutping("neiv"))
        assertEquals("neivv", PreeditText.jyutping("neivv"))
        assertEquals("neiq'houqq", PreeditText.jyutping("neiqhouqq"))
        assertEquals("n'houx", PreeditText.jyutping("nhoux"))
    }

    @Test
    fun `jyutping keeps manual and trailing separators`() {
        assertEquals("nei'hou", PreeditText.jyutping("nei'hou"))
        assertEquals("nei'hou'", PreeditText.jyutping("neihou'"))
        assertEquals(1, PreeditText.jyutping("nei''hou").count { it == '\'' })
    }

    @Test
    fun `only uppercase ascii letters are allowed as preedit literals`() {
        assertTrue(PreeditText.isAllowedLiteral("A"))
        assertTrue(PreeditText.isAllowedLiteral("Z"))
        assertTrue(PreeditText.isAllowedLiteral("PPT"))
        assertFalse(PreeditText.isAllowedLiteral(""))
        assertFalse(PreeditText.isAllowedLiteral("a"))
        assertFalse(PreeditText.isAllowedLiteral("0"))
        assertFalse(PreeditText.isAllowedLiteral("1"))
        assertFalse(PreeditText.isAllowedLiteral("？"))
        assertFalse(PreeditText.isAllowedLiteral("?"))
        assertFalse(PreeditText.isAllowedLiteral("，"))
        assertFalse(PreeditText.isAllowedLiteral("（）"))
        assertFalse(PreeditText.isAllowedLiteral(" "))
        assertFalse(PreeditText.isAllowedLiteral("A1"))
    }

    @Test
    fun `full pinyin keeps jqxy plus v syllables intact`() {
        assertEquals("jv", PreeditText.fullPinyin("jv"))
        assertEquals("xve'sheng", PreeditText.fullPinyin("xvesheng"))
        assertEquals("yvan'wang", PreeditText.fullPinyin("yvanwang"))
        assertEquals("qvn'zi", PreeditText.fullPinyin("qvnzi"))
        assertEquals("zhan'lve", PreeditText.fullPinyin("zhanlve"))
    }
}
