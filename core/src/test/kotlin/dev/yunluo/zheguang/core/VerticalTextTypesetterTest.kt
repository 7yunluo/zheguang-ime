// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VerticalTextTypesetterTest {

    @Test
    fun `vertical rendering enabled for CJK on vertical blocks and disabled for English`() {
        assertTrue(VerticalTextTypesetter.shouldRenderVertical("大家回去干活吧！", isVerticalBlock = true))
        assertTrue(VerticalTextTypesetter.shouldRenderVertical("10次了！API正常", isVerticalBlock = true))
        assertFalse(VerticalTextTypesetter.shouldRenderVertical("Let us go back to work!", isVerticalBlock = true))
        assertFalse(VerticalTextTypesetter.shouldRenderVertical("大家回去干活吧！", isVerticalBlock = false))
    }

    @Test
    fun `tokenize handles CJK corner punct, brackets, 2-digit tate-chu-yoko and latin runs`() {
        val tokens = VerticalTextTypesetter.tokenize("他说：「已经10次了，API…」")
        assertEquals(
            listOf(
                VerticalTextTypesetter.TokenKind.UPRIGHT, // 他
                VerticalTextTypesetter.TokenKind.UPRIGHT, // 说
                VerticalTextTypesetter.TokenKind.ROTATE_90, // ：
                VerticalTextTypesetter.TokenKind.ROTATE_90, // 「
                VerticalTextTypesetter.TokenKind.UPRIGHT, // 已
                VerticalTextTypesetter.TokenKind.UPRIGHT, // 经
                VerticalTextTypesetter.TokenKind.TATE_CHU_YOKO, // 10
                VerticalTextTypesetter.TokenKind.UPRIGHT, // 次
                VerticalTextTypesetter.TokenKind.UPRIGHT, // 了
                VerticalTextTypesetter.TokenKind.CORNER_PUNCT, // ，
                VerticalTextTypesetter.TokenKind.SIDEWAYS_RUN, // API
                VerticalTextTypesetter.TokenKind.ROTATE_90, // …
                VerticalTextTypesetter.TokenKind.ROTATE_90, // 」
            ),
            tokens.map { it.kind },
        )
        assertEquals("10", tokens[6].text)
        assertEquals("API", tokens[10].text)
    }

    @Test
    fun `layout flows top-to-bottom per column and columns right-to-left`() {
        val plan = VerticalTextTypesetter.layout(
            text = "从右到左第一列测试文本",
            targetSizePx = 20f,
            minSizePx = 10f,
            maxWidthPx = 120f,
            maxHeightPx = 110f,
            measureRunWidth = { s, size -> s.length * size * 0.6f },
        )
        assertTrue(plan.columns.size >= 2)
        // 第 0 列偏移为 0（最右列），后续列逐列递增（向左移动）
        assertEquals(0f, plan.columns[0].offsetFromRightPx, 0.01f)
        assertTrue(plan.columns[1].offsetFromRightPx > plan.columns[0].offsetFromRightPx)
        assertEquals("从", plan.columns[0].glyphs.first().token.text)
        // 第一列内字符从上到下 y 递增
        val col0 = plan.columns[0].glyphs
        for (i in 1 until col0.size) {
            assertTrue(col0[i].yTopPx > col0[i - 1].yTopPx)
        }
        // 缩放并自适应高度上限
        assertTrue(plan.totalWidthPx <= 121f)
        assertTrue(plan.totalHeightPx <= 111f)
    }

    @Test
    fun `layout respects explicit newline and places block centered inside origRect`() {
        val plan = VerticalTextTypesetter.layout(
            text = "第一行\n第二行",
            targetSizePx = 20f,
            minSizePx = 10f,
            maxWidthPx = 200f,
            maxHeightPx = 200f,
            measureRunWidth = { s, size -> s.length * size * 0.6f },
        )
        assertEquals(2, plan.columns.size)
        assertEquals("第", plan.columns[0].glyphs[0].token.text)
        assertEquals("第", plan.columns[1].glyphs[0].token.text)

        val placement = VerticalTextTypesetter.placeInSlot(
            plan = plan,
            origRect = OcrSlotRect(100f, 100f, 260f, 300f),
            slotRect = OcrSlotRect(90f, 90f, 270f, 310f),
        )
        assertTrue(placement.left >= 90f && placement.right <= 270f)
        assertTrue(placement.top >= 90f && placement.bottom <= 310f)
        // 水平居于 origRect 中心 (180)
        assertEquals(180f, (placement.left + placement.right) * 0.5f, 1f)
    }
}
