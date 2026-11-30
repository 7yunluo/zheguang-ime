// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CompactWordSetTest {

    @Test
    fun `基础包含增量添加与删除重加语义一致`() {
        val set = CompactWordSet.fromMutableList(mutableListOf("中国", "晢珖", "中国", "", "输入法"))
        assertEquals(3, set.size)
        assertTrue("晢珖" in set)
        assertTrue("中国" in set)
        assertFalse("没有" in set)

        // 添加已存在的返回 false，新词返回 true
        assertFalse(set.add("晢珖"))
        assertTrue(set.add("新词"))
        assertEquals(4, set.size)
        assertTrue("新词" in set)

        // 删除底表词与增量词
        assertTrue(set.remove("晢珖"))
        assertFalse("晢珖" in set)
        assertEquals(3, set.size)
        assertFalse(set.remove("晢珖"))

        // 删后重加
        assertTrue(set.add("晢珖"))
        assertTrue("晢珖" in set)
        assertEquals(4, set.size)

        assertTrue(set.remove("新词"))
        assertEquals(setOf("中国", "晢珖", "输入法"), set.toSet())
    }
}
