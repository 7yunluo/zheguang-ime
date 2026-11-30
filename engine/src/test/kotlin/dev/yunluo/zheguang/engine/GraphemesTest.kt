// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import kotlin.test.Test
import kotlin.test.assertEquals

class GraphemesTest {

    @Test
    fun `普通字符一个算一个`() {
        assertEquals(0, Graphemes.lastClusterLength(""))
        assertEquals(1, Graphemes.lastClusterLength("a"))
        assertEquals(1, Graphemes.lastClusterLength("水"))
        assertEquals(1, Graphemes.lastClusterLength("你好"))
    }

    @Test
    fun `表情按整簇算长度`() {
        // 🤔 是代理对
        assertEquals(2, Graphemes.lastClusterLength("🤔"))
        assertEquals(2, Graphemes.lastClusterLength("好🤔"))
        // ❤️ 带变体选择符
        assertEquals(2, Graphemes.lastClusterLength("❤️"))
        // 1️⃣ 数字 + 变体选择符 + 键帽
        assertEquals(3, Graphemes.lastClusterLength("1️⃣"))
        // 👍🏽 带肤色修饰
        assertEquals(4, Graphemes.lastClusterLength("👍🏽"))
        // 🇺🇸 两个区域指示符
        assertEquals(4, Graphemes.lastClusterLength("🇺🇸"))
        // 👨‍👩‍👧 三个表情用 ZWJ 串起来
        assertEquals(8, Graphemes.lastClusterLength("👨‍👩‍👧"))
        // ❤️‍🔥 心带变体选择符，再用 ZWJ 接上火
        assertEquals(5, Graphemes.lastClusterLength("❤️‍🔥"))
        // 👩‍❤️‍👨 心带变体选择符夹在 ZWJ 串中间
        assertEquals(8, Graphemes.lastClusterLength("👩‍❤️‍👨"))
        // 🚶‍♀️‍➡️ 每级都带变体选择符的 ZWJ 串
        assertEquals(8, Graphemes.lastClusterLength("🚶‍♀️‍➡️"))
        // 🏴󠁧󠁢󠁥󠁮󠁧󠁿 底色 + 一串 tag 字符（英格兰旗帜）
        assertEquals(14, Graphemes.lastClusterLength("🏴󠁧󠁢󠁥󠁮󠁧󠁿"))
    }

    @Test
    fun `只退最后一个字素簇`() {
        assertEquals(1, Graphemes.lastClusterLength("示例水"))
        assertEquals(2, Graphemes.lastClusterLength("示例🤔"))
        assertEquals(5, Graphemes.lastClusterLength("示例❤️‍🔥"))
        assertEquals(14, Graphemes.lastClusterLength("示例🏴󠁧󠁢󠁥󠁮󠁧󠁿"))
    }

    @Test
    fun `连删时中文按字算`() {
        assertEquals(1, Graphemes.deleteCharsForUnits("你好", 1))
        assertEquals(2, Graphemes.deleteCharsForUnits("你好", 2))
        assertEquals(2, Graphemes.deleteCharsForUnits("你好", 9))
        assertEquals(0, Graphemes.deleteCharsForUnits("", 3))
        // 表情整簇算一个字
        assertEquals(5, Graphemes.deleteCharsForUnits("示例❤️‍🔥", 1))
    }

    @Test
    fun `连删时英文按整词算`() {
        assertEquals(5, Graphemes.deleteCharsForUnits("hello", 1))
        // 词前面那个空格一起吃
        assertEquals(6, Graphemes.deleteCharsForUnits("hello world", 1))
        assertEquals(11, Graphemes.deleteCharsForUnits("hello world", 2))
        // 标点单独算一个单位，逐字删
        assertEquals(6, Graphemes.deleteCharsForUnits("hello, world", 1))
        assertEquals(7, Graphemes.deleteCharsForUnits("hello, world", 2))
    }

    @Test
    fun `连删时超长词不会一次删光`() {
        val long = "a".repeat(100)
        assertEquals(Graphemes.MAX_WORD_CHARS, Graphemes.deleteCharsForUnits(long, 1))
    }
}
