// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import kotlin.test.Test
import kotlin.test.assertEquals

class SyllablePickTest {

    @Test
    fun `全拼与双拼切分音节`() {
        assertEquals(listOf("jb", "tm"), SyllablePick.syllables("jb'tm", true, '\''))
        assertEquals(listOf("jb", "tm"), SyllablePick.syllables("jbtm", true, '\''))
        assertEquals(listOf("ni", "hao"), SyllablePick.syllables("nihao", false, '\''))
        assertEquals(listOf("h", "mian"), SyllablePick.syllables("hmian", false, '\''))
        assertEquals(listOf("zh", "dao"), SyllablePick.syllables("zhdao", false, '\''))
    }

    @Test
    fun `全拼候选按键消耗对齐简拼完整音节与模糊音`() {
        // 简拼 + 全拼：hmian 选「后面」（hou mian）必须整串吃光，不能留下 an
        assertEquals(5, SyllablePick.consumedFullPinyinKeys("hmian", listOf("hou", "mian")))
        assertEquals(5, SyllablePick.consumedFullPinyinKeys("hmianni", listOf("hou", "mian")))
        // 全拼 + 简拼 + 后续音节：houmnihao 选「后面」只吃 houm（4 键），留下 nihao
        assertEquals(4, SyllablePick.consumedFullPinyinKeys("houmnihao", listOf("hou", "mian")))
        // 双字母声母简拼
        assertEquals(5, SyllablePick.consumedFullPinyinKeys("zhdao", listOf("zhi", "dao")))
        assertEquals(4, SyllablePick.consumedFullPinyinKeys("woshnihao", listOf("wo", "shi")))
        assertEquals(3, SyllablePick.consumedFullPinyinKeys("wsh", listOf("wo", "shi")))
        assertEquals(3, SyllablePick.consumedFullPinyinKeys("shh", listOf("shi", "hou")))
        // zhni 选「之后」（zhi hou）按 z + h 吃 2 键，留下 ni；选「知」吃 zh（2 键）；选「最」吃 z（1 键）
        assertEquals(2, SyllablePick.consumedFullPinyinKeys("zhni", listOf("zhi", "hou")))
        assertEquals(2, SyllablePick.consumedFullPinyinKeys("zhni", listOf("zhi")))
        assertEquals(1, SyllablePick.consumedFullPinyinKeys("zhni", listOf("zui")))
        // zhao 选「只好」（zhi hao）按 z + hao 吃 4 键
        assertEquals(4, SyllablePick.consumedFullPinyinKeys("zhao", listOf("zhi", "hao")))
        // 串尾前缀补全与超长补全候选
        assertEquals(3, SyllablePick.consumedFullPinyinKeys("hmi", listOf("hou", "mian")))
        assertEquals(7, SyllablePick.consumedFullPinyinKeys("jintian", listOf("jin", "tian", "tian", "qi")))
        // 手动分词符
        assertEquals(5, SyllablePick.consumedFullPinyinKeys("h'mian", listOf("hou", "mian")))
        assertEquals(3, SyllablePick.consumedFullPinyinKeys("xi'a'ren", listOf("xi", "an")))
        // 单字边界按候选读音消耗
        assertEquals(3, SyllablePick.consumedFullPinyinKeys("fangan", listOf("fan")))
        assertEquals(4, SyllablePick.consumedFullPinyinKeys("fangan", listOf("fang")))
        // 模糊音：第 2 个音节走模糊音也要按实际按键数吃
        assertEquals(
            4,
            SyllablePick.consumedFullPinyinKeys("wosini", listOf("wo", "shi"), fuzzyIds = setOf("sh_s")),
        )
        assertEquals(
            5,
            SyllablePick.consumedFullPinyinKeys("sishini", listOf("shi", "shi"), fuzzyIds = setOf("sh_s")),
        )
        assertEquals(
            3,
            SyllablePick.consumedFullPinyinKeys("sni", listOf("shi", "ni"), fuzzyIds = setOf("sh_s")),
        )
        // 对不上的读音返回 0，交由调用方回落
        assertEquals(0, SyllablePick.consumedFullPinyinKeys("nihao", listOf("bu", "hao")))
        // j/q/x/y 后的 ü 用 v 打时，部分选字能吃满整个音节
        assertEquals(3, SyllablePick.consumedFullPinyinKeys("xvesheng", listOf("xue")))
        assertEquals(2, SyllablePick.consumedFullPinyinKeys("jvxing", listOf("ju")))
        assertEquals(4, SyllablePick.consumedFullPinyinKeys("yvanwang", listOf("yuan")))
        assertEquals(3, SyllablePick.consumedFullPinyinKeys("qvnzi", listOf("qun")))
    }

    @Test
    fun `去掉若干键时跳过手动分词符`() {
        assertEquals("hao", SyllablePick.dropKeys("ni'hao", 2, '\''))
        assertEquals("", SyllablePick.dropKeys("ni'hao", 5, '\''))
        assertEquals("5468426", SyllablePick.dropKeys("34'4265468426", 5, '\''))
        assertEquals("ni'hao", SyllablePick.dropKeys("ni'hao", 0, '\''))
    }
}
