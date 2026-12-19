// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UserPriorityOrderTest {

    @Test
    fun `次数多的排在前面`() {
        val entries = listOf(UserWordEntry("常打的", "chang da de", 12), UserWordEntry("少打的", "chang da de", 3))
        assertEquals(
            listOf("常打的", "少打的"),
            UserPriorityOrder.order(entries).map { it.word },
        )
    }

    @Test
    fun `永久排序不因最近选中过而改变`() {
        val entries = listOf(UserWordEntry("老词", "chang da de", 3), UserWordEntry("新词", "chang da de", 1))
        assertEquals(
            listOf("老词", "新词"),
            UserPriorityOrder.order(entries).map { it.word },
        )
    }

    @Test
    fun `累计次数永久有效`() {
        val entries = listOf(UserWordEntry("偶尔用", "chang da de", 1), UserWordEntry("常打的", "chang da de", 10))
        assertEquals(
            listOf("常打的", "偶尔用"),
            UserPriorityOrder.order(entries).map { it.word },
        )
    }

    @Test
    fun `个人加分随次数增加但逐渐饱和`() {
        val entries = listOf(UserWordEntry("老词", "chang da de", 3), UserWordEntry("旧新词", "chang da de", 1))
        assertEquals(
            listOf("老词", "旧新词"),
            UserPriorityOrder.order(entries).map { it.word },
        )
        assertTrue(UserPriorityOrder.permanentBoost(1) > 0.0)
        assertTrue(UserPriorityOrder.permanentBoost(2) > UserPriorityOrder.permanentBoost(1))
        assertTrue(UserPriorityOrder.permanentBoost(20) < UserPriorityOrder.LEARNED_BOOST_MAX)
    }

    @Test
    fun `多字自动学习词参与永久加分，自动学习单字继续保护首选`() {
        assertTrue(
            UserPriorityOrder.shouldApplyPersonalBoost(
                UserWordEntry("少见词", "shao jian ci", 1),
                isManual = false,
            ),
        )
        assertFalse(
            UserPriorityOrder.shouldApplyPersonalBoost(
                UserWordEntry("喵", "miao", 99),
                isManual = false,
            ),
        )
        assertTrue(
            UserPriorityOrder.shouldApplyPersonalBoost(
                UserWordEntry("喵", "miao", 1),
                isManual = true,
            ),
        )
    }

    @Test
    fun `分数一样时保持输入顺序`() {
        val entries = listOf(UserWordEntry("甲", "jia", 2), UserWordEntry("乙", "yi", 2))
        assertEquals(
            listOf("甲", "乙"),
            UserPriorityOrder.order(entries).map { it.word },
        )
    }

    @Test
    fun `模糊音并入置顶时次数多者居首且同分精确音优先`() {
        val entries = listOf(
            UserWordEntry("嫩", "nen", 500),
            UserWordEntry("恁", "nen", 4),
            UserWordEntry("能", "neng", 621),
        )
        assertEquals(
            listOf("能", "嫩", "恁"),
            UserPriorityOrder.order(entries, exactWords = setOf("嫩", "恁")).map { it.word },
        )

        val tied = listOf(
            UserWordEntry("事", "shi", 52),
            UserWordEntry("死", "si", 52),
        )
        assertEquals(
            listOf("死", "事"),
            UserPriorityOrder.order(tied, exactWords = setOf("死")).map { it.word },
        )
    }

    @Test
    fun `复合调频准入规则保护单字首槽且渐进提升词内多字词`() {
        assertFalse(
            UserPriorityOrder.shouldPromote(
                UserWordEntry("喵", "miao", 15),
                isManual = false,
                inSystemDict = true,
                recentBurst = true,
            ),
        )
        assertTrue(
            UserPriorityOrder.shouldPromote(
                UserWordEntry("喵", "miao", 1),
                isManual = true,
                inSystemDict = true,
            ),
        )
        assertTrue(
            UserPriorityOrder.shouldPromote(
                UserWordEntry("晢珖", "zhe guang", 1),
                isManual = false,
                inSystemDict = false,
            ),
        )
        assertFalse(
            UserPriorityOrder.shouldPromote(
                UserWordEntry("时常", "shi chang", 1),
                isManual = false,
                inSystemDict = true,
                recentBurst = false,
            ),
        )
        assertTrue(
            UserPriorityOrder.shouldPromote(
                UserWordEntry("时常", "shi chang", 2),
                isManual = false,
                inSystemDict = true,
                recentBurst = true,
            ),
        )
        assertTrue(
            UserPriorityOrder.shouldPromote(
                UserWordEntry("时常", "shi chang", 3),
                isManual = false,
                inSystemDict = true,
                recentBurst = false,
            ),
        )
    }
}
