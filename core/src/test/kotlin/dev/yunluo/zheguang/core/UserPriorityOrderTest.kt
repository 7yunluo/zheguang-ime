// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UserPriorityOrderTest {

    private val none = emptyMap<String, Long>()

    @Test
    fun `次数多的排在前面`() {
        val entries = listOf(UserWordEntry("常打的", "chang da de", 12), UserWordEntry("少打的", "chang da de", 3))
        assertEquals(
            listOf("常打的", "少打的"),
            UserPriorityOrder.order(entries, none, now = 1_000_000L).map { it.word },
        )
    }

    @Test
    fun `刚学过的一次词能压过学了两三次的老词`() {
        val entries = listOf(UserWordEntry("老词", "chang da de", 3), UserWordEntry("新词", "chang da de", 1))
        val learnedAt = mapOf("新词" to 1_000_000L)
        assertEquals(
            listOf("新词", "老词"),
            UserPriorityOrder.order(entries, learnedAt, now = 1_000_000L).map { it.word },
        )
    }

    @Test
    fun `次数拉开以后近期加成压不住`() {
        val entries = listOf(UserWordEntry("偶尔用", "chang da de", 1), UserWordEntry("常打的", "chang da de", 10))
        val learnedAt = mapOf("偶尔用" to 1_000_000L)
        assertEquals(
            listOf("常打的", "偶尔用"),
            UserPriorityOrder.order(entries, learnedAt, now = 1_000_000L).map { it.word },
        )
    }

    @Test
    fun `过了窗口就不再算刚学过`() {
        val entries = listOf(UserWordEntry("老词", "chang da de", 3), UserWordEntry("旧新词", "chang da de", 1))
        val learnedAt = mapOf("旧新词" to 0L)
        val now = UserPriorityOrder.RECENT_WINDOW_MS + 1
        assertEquals(
            listOf("老词", "旧新词"),
            UserPriorityOrder.order(entries, learnedAt, now).map { it.word },
        )
    }

    @Test
    fun `分数一样时保持输入顺序`() {
        val entries = listOf(UserWordEntry("甲", "jia", 2), UserWordEntry("乙", "yi", 2))
        assertEquals(
            listOf("甲", "乙"),
            UserPriorityOrder.order(entries, none, now = 0L).map { it.word },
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
            UserPriorityOrder.order(entries, none, now = 0L, exactWords = setOf("嫩", "恁")).map { it.word },
        )

        val tied = listOf(
            UserWordEntry("事", "shi", 52),
            UserWordEntry("死", "si", 52),
        )
        assertEquals(
            listOf("死", "事"),
            UserPriorityOrder.order(tied, none, now = 0L, exactWords = setOf("死")).map { it.word },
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
    fun `五分钟指数半衰期让临时加成平滑退回稳态频次`() {
        val entries = listOf(UserWordEntry("老词", "chang da de", 3), UserWordEntry("新词", "chang da de", 1))
        val learnedAt = mapOf("新词" to 1_000_000L)
        // 刚学完（0 秒）：1 + 2.5 = 3.5 > 3.0，新词暂时领先
        assertEquals(
            listOf("新词", "老词"),
            UserPriorityOrder.order(entries, learnedAt, now = 1_000_000L).map { it.word },
        )
        // 过一个半衰期（5 分钟）：1 + 1.25 = 2.25 < 3.0，稳态高频老词恢复首位
        assertEquals(
            listOf("老词", "新词"),
            UserPriorityOrder.order(entries, learnedAt, now = 1_000_000L + 5 * 60_000L).map { it.word },
        )
    }
}
