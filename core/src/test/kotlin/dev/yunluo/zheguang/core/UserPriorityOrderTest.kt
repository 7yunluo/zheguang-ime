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
        // 自动学习单字：即便次数很高也不直接篡改单字首选（“调词不调字”）
        assertFalse(
            UserPriorityOrder.shouldPromote(
                UserWordEntry("喵", "miao", 15),
                isManual = false,
                inSystemDict = true,
                recentBurst = true,
            ),
        )
        // 手动单字：允许置顶
        assertTrue(
            UserPriorityOrder.shouldPromote(
                UserWordEntry("喵", "miao", 1),
                isManual = true,
                inSystemDict = true,
            ),
        )
        // 词典外自造新词：首次组词立即置顶
        assertTrue(
            UserPriorityOrder.shouldPromote(
                UserWordEntry("晢珖", "zhe guang", 1),
                isManual = false,
                inSystemDict = false,
            ),
        )
        // 系统词库已有多字词：单次误选不置顶，满 3 次或短时连选 2 次才置顶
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

    @Test
    fun `单字模式严格按输入次数降序，同次精确读音和最近选中优先`() {
        val entries = listOf(
            UserWordEntry("少", "shao", 2),
            UserWordEntry("多", "duo", 5),
            UserWordEntry("近", "jin", 2),
            UserWordEntry("糊", "hu", 3),
            UserWordEntry("精", "jing", 3),
        )
        val learnedAt = mapOf(
            "少" to 100L,
            "多" to 10L,
            "近" to 500L,
            "糊" to 900L,
            "精" to 50L,
        )
        assertEquals(
            listOf("多", "精", "糊", "近", "少"),
            UserPriorityOrder.orderSingleChars(entries, learnedAt, exactWords = setOf("多", "精", "少", "近"))
                .map { it.word },
        )
    }
}
