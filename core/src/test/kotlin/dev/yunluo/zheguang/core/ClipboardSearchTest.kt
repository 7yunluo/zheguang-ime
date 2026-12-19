// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ClipboardSearchTest {

    private data class FakeClip(
        val id: Int,
        val text: String,
        val device: String = "",
    )

    @Test
    fun blankQueryReturnsAllInOriginalOrder() {
        val items = listOf(
            FakeClip(1, "第一条"),
            FakeClip(2, "第二条"),
        )
        val result = ClipboardSearch.search(items, "   ", { it.text }, { it.device })
        assertEquals(listOf(1, 2), result.map { it.item.id })
        assertTrue(result.all { it.matchRanges.isEmpty() })
    }

    @Test
    fun multiTokenCaseInsensitiveAndMatchWithPhrasePriority() {
        val items = listOf(
            FakeClip(1, "GitHub access token for CI"),
            FakeClip(2, "token generated on github.com"),
            FakeClip(3, "unrelated text"),
            FakeClip(4, "my github token is ready"),
        )
        val result = ClipboardSearch.search(items, "GitHub   TOKEN", { it.text }, { it.device })
        // id=4 包含完整短语 "github token" 不存在（中间多空格规范为原查询？注意原查询为 "GitHub   TOKEN"）
        val resultSingleSpace = ClipboardSearch.search(items, "GitHub token", { it.text }, { it.device })
        assertEquals(listOf(4, 1, 2), resultSingleSpace.map { it.item.id })
        assertEquals(0, resultSingleSpace[0].tier)
        assertEquals(1, resultSingleSpace[1].tier)
        assertEquals(1, resultSingleSpace[2].tier)
        assertEquals(listOf(1, 2, 4), result.map { it.item.id })
    }

    @Test
    fun matchesChineseAndDeviceName() {
        val items = listOf(
            FakeClip(1, "明天下午三点开会", device = "ThinkPad X1"),
            FakeClip(2, "会议纪要链接 https://example.com", device = "Pixel 9"),
            FakeClip(3, "快递单号 SF123456", device = "MacBook Pro"),
        )
        val cn = ClipboardSearch.search(items, "下午 开会", { it.text }, { it.device })
        assertEquals(listOf(1), cn.map { it.item.id })
        assertEquals(
            listOf(ClipboardMatchRange(2, 4), ClipboardMatchRange(6, 8)),
            cn[0].matchRanges,
        )

        val byDevice = ClipboardSearch.search(items, "macbook sf123", { it.text }, { it.device })
        assertEquals(listOf(3), byDevice.map { it.item.id })
        assertEquals(2, byDevice[0].tier)
        assertEquals(listOf(ClipboardMatchRange(5, 10)), byDevice[0].matchRanges)
    }

    @Test
    fun rankedItemsPreservesOrderAndOriginalTextWithoutComputingHighlights() {
        val clips = listOf(
            FakeClip(1, "Today", "Work PC"),
            FakeClip(2, "Work notes for TODAY"),
            FakeClip(3, "Work Today"),
            FakeClip(4, "WORK today and tomorrow"),
        )
        val ranked = ClipboardSearch.rankedItems(clips, " WORK today ", { it.text.lowercase() }, { it.device })
        assertEquals(listOf(3, 4, 2, 1), ranked.map { it.id })
        assertEquals("Work Today", ranked.first().text)
        val blank = ClipboardSearch.rankedItems(clips, " ", { error("blank query") }, { error("blank query") })
        assertEquals(clips, blank)
    }

    @Test
    fun overlappingHighlightRangesAreMerged() {
        val ranges = ClipboardSearch.findHighlightRanges(
            textLower = "abcdefg",
            tokensLower = listOf("abc", "bcd", "fg"),
        )
        assertEquals(
            listOf(ClipboardMatchRange(0, 4), ClipboardMatchRange(5, 7)),
            ranges,
        )
    }
}
