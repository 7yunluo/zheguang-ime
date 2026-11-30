// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HanVariantTest {

    @Test
    fun `繁体转简体按字归一`() {
        assertEquals("学", HanVariant.toSimplified("學"))
        assertEquals("电脑", HanVariant.toSimplified("電腦"))
        assertEquals("台湾", HanVariant.toSimplified("臺灣"))
    }

    @Test
    fun `繁体转简体按词归一`() {
        // 按字转会把 瞭解 拆成 了解 的两半，靠词表才对
        assertEquals("了解", HanVariant.toSimplified("瞭解"))
        assertEquals("一目了然", HanVariant.toSimplified("一目瞭然"))
        // 乾隆 不能被按字转成 干隆
        assertEquals("乾隆", HanVariant.toSimplified("乾隆"))
    }

    @Test
    fun `简体转繁体按词归一`() {
        assertEquals("學", HanVariant.toTraditional("学"))
        assertEquals("頭髮", HanVariant.toTraditional("头发"))
        assertEquals("乾淨", HanVariant.toTraditional("干净"))
        assertEquals("電腦", HanVariant.toTraditional("电脑"))
        // 皇后 不能转成 皇後
        assertEquals("皇后", HanVariant.toTraditional("皇后"))
        assertEquals("乾隆", HanVariant.toTraditional("乾隆"))
    }

    @Test
    fun `非汉字原样留下`() {
        assertEquals("", HanVariant.toSimplified(""))
        assertEquals("abc", HanVariant.toSimplified("abc"))
        assertEquals("abc", HanVariant.toTraditional("abc"))
        assertEquals("123，。", HanVariant.toSimplified("123，。"))
    }

    @Test
    fun `已经是对应字形时不改内容`() {
        assertEquals("电脑", HanVariant.toSimplified("电脑"))
        assertEquals("學", HanVariant.toTraditional("學"))
    }

    @Test
    fun `来回转换能回到原来的写法`() {
        val words = listOf("电脑", "头发", "里面", "干净", "以后", "台湾", "了解")
        for (word in words) {
            val traditional = HanVariant.toTraditional(word)
            assertEquals(word, HanVariant.toSimplified(traditional), word)
        }
    }

    @Test
    fun `字表读到了`() {
        assertTrue(HanVariant.traditionalAvailable)
    }
}
