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
    fun `exposes visible undo pill for QuickClear and expires after pill TTL`() {
        val stack = RollbackStack(pillTtlMs = 6_000L)
        stack.push(RollbackAction.QuickClear(beforeCursor = "前面的字", afterCursor = "后面的字", createdAtMs = 1_000L))

        assertEquals("撤销清空", stack.activePillLabel(nowMs = 2_500L))
        // 超过 6 秒自动隐藏胶囊
        assertNull(stack.activePillLabel(nowMs = 7_500L))

        // 有效期内点击撤销胶囊恢复全部光标前后文字
        val popped = assertNotNull(stack.popForUndoPill(nowMs = 3_000L))
        assertEquals("前面的字", popped.second.insertBeforeCursor)
        assertEquals("后面的字", popped.second.insertAfterCursor)
        assertTrue(stack.isEmpty)
    }

    @Test
    fun `coalesces burst FastDelete actions into a single undo step`() {
        val stack = RollbackStack()
        stack.push(RollbackAction.FastDelete(deletedText = "界", createdAtMs = 1_000L))
        stack.push(RollbackAction.FastDelete(deletedText = "世", createdAtMs = 1_300L))
        stack.push(RollbackAction.FastDelete(deletedText = "好", createdAtMs = 1_600L))
        assertEquals(1, stack.size)

        val popped = assertNotNull(stack.popForUndoPill(nowMs = 2_000L))
        assertEquals("好世界", popped.second.insertBeforeCursor)
    }

    @Test
    fun `supports 1-tap Backspace rollback for SentenceGuess AutoSpace DoubleSpace AutoPunct and Glide`() {
        val stack = RollbackStack()

        // 1. 猜你想打误触：单次退格删掉整句并还原原编码
        stack.push(RollbackAction.SentenceGuessCommit(committedText = "明天去开会", originalComposing = "mingtianqukaihui", createdAtMs = 1_000L))
        assertEquals("撤销预测", stack.activePillLabel(1_200L))
        val guess = assertNotNull(stack.popForBackspace(1_500L))
        assertEquals(5, guess.second.deleteBefore)
        assertEquals("mingtianqukaihui", guess.second.restoreComposing)

        // 2. 自动空格：只撤回自动空格，保留词本身
        stack.push(RollbackAction.AutoSpace(committedWord = "GitHub", leadingSpaceAdded = true, createdAtMs = 2_000L))
        assertNull(stack.activePillLabel(2_100L)) // 轻量动作不抢占候选栏胶囊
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
        assertEquals("撤销滑行", stack.activePillLabel(6_100L))
        val glide = assertNotNull(stack.popForBackspace(6_300L))
        assertEquals(6, glide.second.deleteBefore)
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
}
