// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EditRowLayoutTest {

    private fun assertSymmetric(layout: EditRowLayout) {
        val preset = layout.preset
        for (slot in 0 until preset.slots) {
            assertEquals(
                layout.weights[slot],
                layout.weights[EditRow.mirrorSlot(preset, slot)],
                "槽位 $slot 与它对面那颗宽度不一样",
            )
        }
    }

    private fun assertFillsRow(layout: EditRowLayout) {
        val sum = layout.weights.sum()
        assertTrue(abs(sum - layout.preset.unit) < 1e-3f, "整行合计 $sum 不等于 ${layout.preset.unit}")
    }

    @Test
    fun `出厂排布左右对称并铺满整行`() {
        EditRowPreset.entries.forEach { preset ->
            val layout = EditRow.default(preset)
            assertEquals(preset.slots, layout.weights.size)
            assertEquals(preset.slots - 2, layout.order.size)
            assertSymmetric(layout)
            assertFillsRow(layout)
        }
    }

    @Test
    fun `空格在正中发送在最右`() {
        EditRowPreset.entries.forEach { preset ->
            assertEquals(preset.slots / 2, preset.spaceSlot)
            assertEquals(preset.slots - 1, preset.sendSlot)
            val layout = EditRow.default(preset)
            assertEquals(null, EditRow.tokenAt(layout, preset.spaceSlot))
            assertEquals(null, EditRow.tokenAt(layout, preset.sendSlot))
            assertTrue(EditRow.isFixedSlot(preset, preset.spaceSlot))
            assertTrue(EditRow.isFixedSlot(preset, preset.sendSlot))
        }
    }

    @Test
    fun `经典底行与从前的键位一一对应`() {
        val row = KeyboardLayouts.qwerty(showToolbar = false).rows.last()
        assertEquals(
            listOf(
                KeyAction.SYMBOLS,
                KeyAction.NUMPAD,
                KeyAction.COMMA,
                KeyAction.SPACE,
                KeyAction.PERIOD,
                KeyAction.LANGUAGE,
                KeyAction.SEND,
            ),
            row.map { it.action },
        )
    }

    @Test
    fun `合并底行只有五个键且上滑副功能跟着方向走`() {
        val up = KeyboardLayouts.qwerty(
            showToolbar = false,
            punctuationSwipe = QuickPunctuation.Swipe.UP,
            editRow = EditRow.default(EditRowPreset.COMPACT),
        ).rows.last()
        assertEquals(5, up.size)
        assertEquals(
            listOf(KeyAction.NUMPAD, KeyAction.COMMA, KeyAction.SPACE, KeyAction.LANGUAGE, KeyAction.SEND),
            up.map { it.action },
        )
        // 123 键上滑开符页，逗号键上滑打句号
        assertEquals(KeyAction.SYMBOLS, up[0].swipeUpAction)
        assertEquals(null, up[0].swipeDownAction)
        assertEquals("。", up[1].swipeUp)
        assertEquals("", up[1].swipeDown)

        val down = KeyboardLayouts.qwerty(
            showToolbar = false,
            punctuationSwipe = QuickPunctuation.Swipe.DOWN,
            editRow = EditRow.default(EditRowPreset.COMPACT),
        ).rows.last()
        assertEquals(null, down[0].swipeUpAction)
        assertEquals(KeyAction.SYMBOLS, down[0].swipeDownAction)
        assertEquals("", down[1].swipeUp)
        assertEquals("。", down[1].swipeDown)
    }

    @Test
    fun `快捷标点关掉后合并键照样能滑`() {
        val row = KeyboardLayouts.qwerty(
            showToolbar = false,
            punctuationSwipe = QuickPunctuation.Swipe.OFF,
            editRow = EditRow.default(EditRowPreset.COMPACT),
        ).rows.last()
        assertEquals(KeyAction.SYMBOLS, row[0].swipeUpAction)
        assertEquals("。", row[1].swipeUp)
        // 字母键的快捷标点关掉就是真的没有
        val letter = KeyboardLayouts.qwerty(showToolbar = false, punctuationSwipe = QuickPunctuation.Swipe.OFF)
            .rows[1].first()
        assertEquals("", letter.swipeUp)
    }

    @Test
    fun `九键底行按九键预设铺`() {
        val row = KeyboardLayouts.nineKey(showToolbar = false).rows.last()
        assertEquals(
            listOf(KeyAction.SYMBOLS, KeyAction.NUMPAD, KeyAction.SPACE, KeyAction.LANGUAGE, KeyAction.SEND),
            row.map { it.action },
        )
        assertEquals(listOf(0.8f, 0.9632f, 1.4736f, 0.9632f, 0.8f), row.map { it.weight })
    }

    @Test
    fun `换位只动可换位的两颗`() {
        val preset = EditRowPreset.CLASSIC
        val layout = EditRow.default(preset)
        val swapped = EditRow.swap(layout, 0, 5)
        assertEquals(
            listOf(
                EditRowToken.LANGUAGE,
                EditRowToken.NUMPAD,
                EditRowToken.COMMA,
                EditRowToken.PERIOD,
                EditRowToken.SYMBOLS,
            ),
            swapped.order,
        )
        // 空格与发送不能换
        assertEquals(layout, EditRow.swap(layout, 3, 0))
        assertEquals(layout, EditRow.swap(layout, 6, 0))
        assertEquals(layout, EditRow.swap(layout, 1, 1))
        // 宽度跟着槽位走，不跟着功能走
        assertEquals(layout.weights, swapped.weights)
    }

    @Test
    fun `调宽保持对称并铺满整行`() {
        EditRowPreset.entries.forEach { preset ->
            val slots = EditRow.movableSlots(preset)
            // 一次只调一对，其余按比例让位，改完这一行照样对称铺满
            for (slot in slots) {
                val target = EditRow.maxRatio(preset, slot)
                assertTrue(target > EditRow.MIN_TOKEN_RATIO)
                val layout = EditRow.withRatio(EditRow.default(preset), slot, target)
                assertSymmetric(layout)
                assertFillsRow(layout)
                assertTrue(
                    abs(EditRow.ratioOf(layout, slot) - target) < 1e-3f,
                    "调到最宽后没落下：${EditRow.ratioOf(layout, slot)} != $target",
                )
                // 压到最窄也照样铺满
                val thin = EditRow.withRatio(EditRow.default(preset), slot, 0f)
                assertSymmetric(thin)
                assertFillsRow(thin)
                assertTrue(abs(EditRow.ratioOf(thin, slot) - EditRow.MIN_TOKEN_RATIO) < 1e-3f)
            }
            val space = EditRow.withRatio(EditRow.default(preset), preset.spaceSlot, 0.45f)
            assertSymmetric(space)
            assertFillsRow(space)
            assertTrue(abs(EditRow.ratioOf(space, preset.spaceSlot) - 0.45f) < 1e-3f)
        }
    }

    @Test
    fun `调宽超出范围时夹住且其余键不塌`() {
        val preset = EditRowPreset.CLASSIC
        val wide = EditRow.withRatio(EditRow.default(preset), 0, 0.9f)
        assertFillsRow(wide)
        assertTrue(EditRow.ratioOf(wide, 0) <= EditRow.maxRatio(preset, 0) + 1e-3f)
        val narrow = EditRow.withRatio(EditRow.default(preset), 0, 0.001f)
        assertFillsRow(narrow)
        assertTrue(EditRow.ratioOf(narrow, 0) >= EditRow.MIN_TOKEN_RATIO - 1e-3f)
        // 空格压到最窄也不会低于下限
        val thin = EditRow.withRatio(EditRow.default(preset), 3, 0.01f)
        assertFillsRow(thin)
        assertTrue(EditRow.ratioOf(thin, 3) >= EditRow.MIN_SPACE_RATIO - 1e-3f)
        // 每一颗都不会被挤成负宽度
        EditRow.default(preset).let { layout ->
            for (slot in 0 until preset.slots) {
                assertTrue(EditRow.ratioOf(thin, slot) >= EditRow.MIN_TOKEN_RATIO - 1e-3f)
            }
        }
    }

    @Test
    fun `存盘读回原样`() {
        val preset = EditRowPreset.COMPACT
        val layout = EditRow.withRatio(
            EditRow.swap(EditRow.default(preset), 0, 3),
            1,
            0.33f,
        )
        val back = EditRow.read(
            preset,
            EditRow.encodeOrder(layout.order),
            EditRow.encodeWeights(layout.weights),
        )
        assertEquals(layout.order, back.order)
        layout.weights.forEachIndexed { index, weight ->
            assertTrue(abs(weight - back.weights[index]) < 1e-3f)
        }
    }

    @Test
    fun `坏数据回落出厂`() {
        val preset = EditRowPreset.CLASSIC
        assertEquals(preset.tokens, EditRow.decodeOrder(preset, "符号,numpad,乱写"))
        assertEquals(preset.tokens, EditRow.decodeOrder(preset, "numpad,comma,numpad,period,language"))
        val fallback = EditRow.decodeWeights(preset, "1,2")
        assertEquals(preset.weights, fallback)
        // 顺序对了但功能重复也算坏数据
        assertEquals(preset.tokens, EditRow.decodeOrder(preset, "numpad,numpad,comma,period,language"))
    }

    @Test
    fun `预设与键盘布局对得上`() {
        assertEquals(listOf(EditRowPreset.CLASSIC, EditRowPreset.COMPACT), EditRow.presetsOf(KeyboardLayoutKind.QWERTY))
        assertEquals(listOf(EditRowPreset.NINE), EditRow.presetsOf(KeyboardLayoutKind.NINE))
        assertEquals(KeyboardLayoutKind.NINE, EditRow.kindOf(EditRowPreset.NINE))
        assertEquals(KeyboardLayoutKind.QWERTY, EditRow.kindOf(EditRowPreset.COMPACT))
    }

    @Test
    fun `改过顺序的底行在分体下仍然从空格切开`() {
        val preset = EditRowPreset.CLASSIC
        val layout = EditRow.swap(EditRow.default(preset), 0, 5)
        val spec = KeyboardLayouts.qwerty(showToolbar = false, editRow = layout)
        val metrics = KeyboardMetricsCalculator.compute(
            layout = spec,
            widthPx = 2400,
            heightPx = 1400,
            density = 2f,
            posture = DevicePosture.EXPANDED_FLAT,
            splitTuning = SplitTuning(gapPx = 120f),
        )
        val spaces = metrics.keys.filter { it.spec.action == KeyAction.SPACE }
        assertEquals(2, spaces.size)
        val center = metrics.splitCenterPx
        assertTrue(abs(spaces[0].right - (center - 60f)) < 1f, "左半空格没有贴住中缝")
        assertTrue(abs(spaces[1].left - (center + 60f)) < 1f, "右半空格没有贴住中缝")
        // 中缝两侧最外那颗（语言与发送）宽度一致
        val bottomTop = metrics.keys.maxOf { it.top }
        val bottom = metrics.keys.filter { abs(it.top - bottomTop) < 1f }
        val leftmost = bottom.minByOrNull { it.left }!!
        val rightmost = bottom.maxByOrNull { it.right }!!
        assertEquals(KeyAction.LANGUAGE, leftmost.spec.action)
        assertEquals(KeyAction.SEND, rightmost.spec.action)
        assertTrue(abs(leftmost.width - rightmost.width) < 1f, "左右最外两颗宽度不一致")
    }

    @Test
    fun `笔画底行跟随九键编辑区顺序与宽度调节`() {
        val customized = EditRow.withRatio(
            EditRow.swap(EditRow.default(EditRowPreset.NINE), 0, 3),
            EditRowPreset.NINE.spaceSlot,
            0.40f,
        )
        val nineRow = KeyboardLayouts.nineKey(showToolbar = false, editRow = customized).rows.last()
        val strokeRow = KeyboardLayouts.stroke(showToolbar = false, editRow = customized).rows.last()
        assertEquals(nineRow.map { it.action }, strokeRow.map { it.action })
        assertEquals(nineRow.map { it.weight }, strokeRow.map { it.weight })
        assertEquals(
            listOf(KeyAction.LANGUAGE, KeyAction.NUMPAD, KeyAction.SPACE, KeyAction.SYMBOLS, KeyAction.SEND),
            strokeRow.map { it.action },
        )
    }
}
