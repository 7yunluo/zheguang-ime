// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RollbackActionTest {

    @Test
    fun `supports 1-tap Backspace rollback for SentenceGuess AutoSpace DoubleSpace AutoPunct and Glide`() {
        val stack = RollbackStack()

        // 1. 猜你想打误触：单次退格删掉整句并还原原编码
        stack.push(RollbackAction.SentenceGuessCommit(committedText = "明天去开会", originalComposing = "mingtianqukaihui", createdAtMs = 1_000L))
        val guess = assertNotNull(stack.popForBackspace(1_500L))
        assertEquals(5, guess.second.deleteBefore)
        assertEquals("mingtianqukaihui", guess.second.restoreComposing)

        // 2. 自动空格：只撤回自动空格，保留词本身
        stack.push(RollbackAction.AutoSpace(committedWord = "GitHub", leadingSpaceAdded = true, createdAtMs = 2_000L))
        val space = assertNotNull(stack.popForBackspace(2_200L))
        assertEquals(7, space.second.deleteBefore)
        assertEquals("GitHub", space.second.insertBeforeCursor)

        // 3. 英文双击空格句号：退格还原为两个空格
        stack.push(RollbackAction.DoubleSpacePeriod(createdAtMs = 3_000L))
        val dbl = assertNotNull(stack.popForBackspace(3_300L))
        assertEquals(2, dbl.second.deleteBefore)
        assertEquals("  ", dbl.second.insertBeforeCursor)

        // 4. 自动配对标点：成对删除左右两半
        stack.push(RollbackAction.AutoPunct(committedText = "（）", originalText = "（", autoPairedClose = '）', createdAtMs = 4_000L))
        val pair = assertNotNull(stack.popForBackspace(4_200L))
        assertEquals(1, pair.second.deleteBefore)
        assertEquals(1, pair.second.deleteAfter)

        // 5. 半角标点改写：单次退格回退成全角原标点
        stack.push(RollbackAction.AutoPunct(committedText = ".", originalText = "。", createdAtMs = 5_000L))
        val punct = assertNotNull(stack.popForBackspace(5_200L))
        assertEquals(1, punct.second.deleteBefore)
        assertEquals("。", punct.second.insertBeforeCursor)

        // 6. 滑行上屏整词撤回（含前导空格）
        stack.push(RollbackAction.GlideCommit(committedText = "hello", leadingSpace = true, createdAtMs = 6_000L))
        val glide = assertNotNull(stack.popForBackspace(6_300L))
        assertEquals(6, glide.second.deleteBefore)
        assertTrue(stack.isEmpty)
    }

    @Test
    fun `expires stale actions beyond Backspace TTL`() {
        val stack = RollbackStack(backspaceTtlMs = 10_000L)
        stack.push(RollbackAction.GlideCommit(committedText = "hello", leadingSpace = false, createdAtMs = 1_000L))

        assertNull(stack.popForBackspace(nowMs = 12_000L))
        assertTrue(stack.isEmpty)
    }

    @Test
    fun `respects max depth and clears cleanly`() {
        val stack = RollbackStack(maxDepth = 3)
        repeat(5) { idx ->
            stack.push(RollbackAction.GlideCommit("w$idx", createdAtMs = idx * 1_000L))
        }
        assertEquals(3, stack.size)
        stack.clear()
        assertTrue(stack.isEmpty)
    }

    @Test
    fun `rolls back internal and cursor-before-trailing Pangu auto spaces cleanly`() {
        val stack = RollbackStack()

        // 1. 内部混排自动空格：写Python -> 写 Python，单次退格撤回为 写Python
        stack.push(
            RollbackAction.AutoSpace(
                committedWord = "写Python",
                leadingSpaceAdded = false,
                trailingSpaceAdded = false,
                internalSpacesAdded = 1,
                createdAtMs = 1_000L,
            ),
        )
        val internal = assertNotNull(stack.popForBackspace(1_200L))
        assertEquals(8, internal.second.deleteBefore)
        assertEquals(0, internal.second.deleteAfter)
        assertEquals("写Python", internal.second.insertBeforeCursor)

        // 2. 句中单字符直出：你好|世界 + 1 -> 你好 1| 世界，单次退格同时撤回光标前后的两个自动空格
        stack.push(
            RollbackAction.AutoSpace(
                committedWord = "1",
                leadingSpaceAdded = true,
                trailingSpaceAdded = true,
                trailingSpaceAfterCursor = true,
                createdAtMs = 2_000L,
            ),
        )
        val midChar = assertNotNull(stack.popForBackspace(2_200L))
        assertEquals(2, midChar.second.deleteBefore)
        assertEquals(1, midChar.second.deleteAfter)
        assertEquals("1", midChar.second.insertBeforeCursor)

        // 3. 滑行输入含前导与尾随空格
        stack.push(
            RollbackAction.GlideCommit(
                committedText = "hello",
                leadingSpace = true,
                trailingSpace = true,
                createdAtMs = 3_000L,
            ),
        )
        val glide = assertNotNull(stack.popForBackspace(3_200L))
        assertEquals(7, glide.second.deleteBefore)
    }
}
