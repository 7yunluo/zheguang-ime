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
    fun `近期刚选中的字词排在历史高次数之前，窗口外回落到永久累计次数`() {
        val entries = listOf(
            UserWordEntry("玲", "ling", 662),
            UserWordEntry("灵", "ling", 66),
            UserWordEntry("泠", "ling", 3),
        )
        val now = 100_000L
        assertEquals(
            listOf("泠", "玲", "灵"),
            UserPriorityOrder.order(entries, learnedAt = mapOf("泠" to now - 5_000L), now = now).map { it.word },
        )
        // 超出 30 分钟热窗口后，14 天半衰期余温让「泠」稳在「玲(662)」后、「灵(66)/领(26)」前；90 天后才回落
        val nowSec = 1_800_000_000L
        val entriesWithMid = listOf(
            UserWordEntry("玲", "ling", 662),
            UserWordEntry("灵", "ling", 66),
            UserWordEntry("领", "ling", 26),
            UserWordEntry("泠", "ling", 3),
        )
        assertEquals(
            listOf("玲", "泠", "灵", "领"),
            UserPriorityOrder.order(
                entriesWithMid,
                lastUsedSec = mapOf("泠" to nowSec - 86_400L),
                nowSec = nowSec,
            ).map { it.word },
        )
        assertEquals(
            listOf("玲", "灵", "泠", "领"),
            UserPriorityOrder.order(
                entriesWithMid,
                lastUsedSec = mapOf("泠" to nowSec - 14L * 86_400L),
                nowSec = nowSec,
            ).map { it.word },
        )
        assertEquals(
            listOf("玲", "灵", "领", "泠"),
            UserPriorityOrder.order(
                entriesWithMid,
                lastUsedSec = mapOf("泠" to nowSec - 100L * 86_400L),
                nowSec = nowSec,
            ).map { it.word },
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
    fun `自动学习多字词与单字都参与永久个人排序，单字仍由首位保护不强置顶`() {
        assertTrue(
            UserPriorityOrder.shouldApplyPersonalBoost(
                UserWordEntry("少见词", "shao jian ci", 1),
                isManual = false,
            ),
        )
        assertTrue(
            UserPriorityOrder.shouldApplyPersonalBoost(
                UserWordEntry("喵", "miao", 99),
                isManual = false,
            ),
        )
        assertFalse(
            UserPriorityOrder.shouldApplyPersonalBoost(
                UserWordEntry("喵", "miao", 0),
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
    fun `复合调频准入规则对单字与多字词一视同仁`() {
        // 自动学习单字达到门槛或短时连选同样允许写入 Rime 强权重层（不再单字锁首）
        assertFalse(
            UserPriorityOrder.shouldPromote(
                UserWordEntry("喵", "miao", 1),
                isManual = false,
                inSystemDict = true,
                recentBurst = false,
            ),
        )
        assertTrue(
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
