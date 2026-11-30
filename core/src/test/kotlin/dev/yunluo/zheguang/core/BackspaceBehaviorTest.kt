// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BackspaceBehaviorTest {

    @Test
    fun `没滑够一个单位不算删除`() {
        assertEquals(0, BackspaceSwipe.units(-20f, thresholdPx = 48f, stepPx = 30f))
        assertEquals(0, BackspaceSwipe.units(0f, thresholdPx = 48f, stepPx = 30f))
    }

    @Test
    fun `滑过阈值就删一个单位，之后按步长累加`() {
        assertEquals(1, BackspaceSwipe.units(-48f, thresholdPx = 48f, stepPx = 30f))
        assertEquals(2, BackspaceSwipe.units(-78f, thresholdPx = 48f, stepPx = 30f))
        assertEquals(3, BackspaceSwipe.units(-110f, thresholdPx = 48f, stepPx = 30f))
    }

    @Test
    fun `滑得再远也不会超过上限`() {
        assertEquals(BackspaceSwipe.MAX_UNITS, BackspaceSwipe.units(-100_000f, thresholdPx = 48f, stepPx = 30f))
    }

    @Test
    fun `步长为零时不删`() {
        assertEquals(0, BackspaceSwipe.units(-500f, thresholdPx = 48f, stepPx = 0f))
    }

    @Test
    fun `连删速度夹在设定范围内`() {
        assertEquals(BackspaceSpeed.MIN_INTERVAL_MS, BackspaceSpeed.clamp(1))
        assertEquals(BackspaceSpeed.MAX_INTERVAL_MS, BackspaceSpeed.clamp(9999))
        assertEquals(BackspaceSpeed.DEFAULT_INTERVAL_MS, BackspaceSpeed.clamp(BackspaceSpeed.DEFAULT_INTERVAL_MS))
    }

    @Test
    fun `每秒字数与间隔能互相换算`() {
        assertEquals(10f, BackspaceSpeed.charsPerSecond(100))
        assertEquals(100, BackspaceSpeed.intervalOf(10f))
    }

    @Test
    fun `刚上屏的那个字在光标前才接管退格`() {
        assertTrue(BackspaceRecall.takesOver("今天一直", "直"))
        assertTrue(BackspaceRecall.takesOver("一直", "直"))
        assertFalse(BackspaceRecall.takesOver("今天一直好", "直"))
        assertFalse(BackspaceRecall.takesOver("", "直"))
        assertFalse(BackspaceRecall.takesOver(null, "直"))
        assertFalse(BackspaceRecall.takesOver("一直", ""))
    }

    @Test
    fun `逐字重出候选按字配音节，最后一个字排在前面`() {
        val steps = BackspaceRecall.steps("今天", listOf("jin", "tian")) { it.uppercase() }
        assertEquals(listOf(BackspaceRecall.Step("天", "TIAN"), BackspaceRecall.Step("今", "JIN")), steps)
    }

    @Test
    fun `字数与音节数对不上就不重出`() {
        assertEquals(emptyList(), BackspaceRecall.steps("今天", listOf("jin")) { it })
        assertEquals(emptyList(), BackspaceRecall.steps("", emptyList()) { it })
    }

    @Test
    fun `有音节编不出码就整批不重出`() {
        assertEquals(emptyList(), BackspaceRecall.steps("今天", listOf("jin", "tian")) { if (it == "jin") "" else it })
    }

    @Test
    fun `左滑快速删除抵扣按下已删的一下`() {
        // 非 deferred：按下已删 1 个，刚过阈值（-48f）不再重复删，再滑满一步才补删 1 个
        assertEquals(0, BackspaceSwipe.extraUnits(-48f, thresholdPx = 48f, stepPx = 30f, alreadyDeleted = 1))
        assertEquals(1, BackspaceSwipe.extraUnits(-78f, thresholdPx = 48f, stepPx = 30f, alreadyDeleted = 1))
        assertEquals(2, BackspaceSwipe.extraUnits(-110f, thresholdPx = 48f, stepPx = 30f, alreadyDeleted = 1))

        // deferred：按下未删，刚过阈值就删第 1 个
        assertEquals(1, BackspaceSwipe.extraUnits(-48f, thresholdPx = 48f, stepPx = 30f, alreadyDeleted = 0))
        assertEquals(2, BackspaceSwipe.extraUnits(-78f, thresholdPx = 48f, stepPx = 30f, alreadyDeleted = 0))
    }

    @Test
    fun `首次连删延时不早于系统长按且重排不提前触发`() {
        assertEquals(500L, BackspaceSpeed.repeatDelayMs(400L))
        assertEquals(500L, BackspaceSpeed.repeatDelayMs(500L))
        assertEquals(1000L, BackspaceSpeed.repeatDelayMs(1000L))

        assertEquals(
            320L,
            BackspaceSpeed.restoreRepeatDelayMs(
                fired = false,
                downAtMs = 1000L,
                nowMs = 1180L,
                initialDelayMs = 500L,
                repeatIntervalMs = 90L,
            ),
        )
        assertEquals(
            0L,
            BackspaceSpeed.restoreRepeatDelayMs(
                fired = false,
                downAtMs = 1000L,
                nowMs = 1600L,
                initialDelayMs = 500L,
                repeatIntervalMs = 90L,
            ),
        )
        assertEquals(
            90L,
            BackspaceSpeed.restoreRepeatDelayMs(
                fired = true,
                downAtMs = 1000L,
                nowMs = 1600L,
                initialDelayMs = 500L,
                repeatIntervalMs = 90L,
            ),
        )
        assertEquals(
            BackspaceSpeed.MIN_RESTORE_INTERVAL_MS,
            BackspaceSpeed.restoreRepeatDelayMs(
                fired = true,
                downAtMs = 1000L,
                nowMs = 1600L,
                initialDelayMs = 500L,
                repeatIntervalMs = 1L,
            ),
        )
    }

    @Test
    fun `长文本超过32字窗口时删除最后一个字仍能准确确认`() {
        // 31 个旧字 + 「你好」= 33 个字符；不对称窗口为 32 + 1 = 33
        val prefix31 = (0 until 31).joinToString("") { ('a' + (it % 26)).toString() }
        val before = prefix31 + "你好"
        val after = (prefix31 + "你").takeLast(32)
        assertFalse(BackspaceDeleteCheck.needsCaretCheck(before, count = 1, afterWindow = 32))
        assertEquals(
            DeleteVerifyResult.DELETED,
            BackspaceDeleteCheck.verify(before, after, count = 1, afterWindow = 32),
        )
        // 32/33/34 边界：刚好 32 字未饱和与 34 字饱和
        val text32 = prefix31 + "好"
        assertFalse(BackspaceDeleteCheck.needsCaretCheck(text32, count = 1, afterWindow = 32))
        assertEquals(
            DeleteVerifyResult.DELETED,
            BackspaceDeleteCheck.verify(text32, prefix31, count = 1, afterWindow = 32),
        )
        val text34 = prefix31 + "好你他"
        assertFalse(BackspaceDeleteCheck.needsCaretCheck(text34, count = 1, afterWindow = 32))
        assertEquals(
            DeleteVerifyResult.DELETED,
            BackspaceDeleteCheck.verify(text34, (prefix31 + "好你").takeLast(32), count = 1, afterWindow = 32),
        )
    }

    @Test
    fun `一长串相同字符与emoji依赖光标位置或判为未知而不误补删`() {
        val same33 = "哈".repeat(33)
        val same32 = "哈".repeat(32)
        assertTrue(BackspaceDeleteCheck.needsCaretCheck(same33, count = 1, afterWindow = 32))
        assertEquals(
            DeleteVerifyResult.DELETED,
            BackspaceDeleteCheck.verify(same33, same32, count = 1, afterWindow = 32, caretBefore = 33, caretAfter = 32),
        )
        assertEquals(
            DeleteVerifyResult.UNCHANGED,
            BackspaceDeleteCheck.verify(same33, same32, count = 1, afterWindow = 32, caretBefore = 33, caretAfter = 33),
        )
        assertEquals(
            DeleteVerifyResult.UNKNOWN,
            BackspaceDeleteCheck.verify(same33, same32, count = 1, afterWindow = 32),
        )

        val emoji17 = "😀".repeat(17)
        val emoji16 = "😀".repeat(16)
        assertTrue(BackspaceDeleteCheck.needsCaretCheck(emoji17, count = 2, afterWindow = 32))
        assertEquals(
            DeleteVerifyResult.DELETED,
            BackspaceDeleteCheck.verify(emoji17, emoji16, count = 2, afterWindow = 32, caretBefore = 34, caretAfter = 32),
        )
        assertEquals(
            DeleteVerifyResult.UNKNOWN,
            BackspaceDeleteCheck.verify(emoji17, emoji16, count = 2, afterWindow = 32),
        )
    }

    @Test
    fun `编辑器忽略删除或读不到回读结果时按三态区分`() {
        val before = "今天天气真好"
        assertEquals(
            DeleteVerifyResult.UNCHANGED,
            BackspaceDeleteCheck.verify(before, before, count = 1, afterWindow = 32),
        )
        assertEquals(
            DeleteVerifyResult.UNKNOWN,
            BackspaceDeleteCheck.verify(before, after = null, count = 1, afterWindow = 32),
        )
    }
}
