// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KeyboardMetricsTest {

    private val density = 3f
    private val layout = KeyboardLayouts.qwerty()

    private fun metrics(
        widthDp: Int,
        posture: DevicePosture,
        fold: FoldGeometry? = null,
    ): KeyboardMetrics =
        KeyboardMetricsCalculator.compute(
            layout = layout,
            widthPx = (widthDp * density).toInt(),
            heightPx = (280 * density).toInt(),
            density = density,
            posture = posture,
            fold = fold,
        )

    @Test
    fun `compact posture keeps single block`() {
        val result = metrics(411, DevicePosture.COMPACT)
        assertEquals(0f, result.splitGap)
        assertEquals(41, result.keys.size)
    }

    @Test
    fun `expanded wide screen splits with minimum gap`() {
        val result = metrics(700, DevicePosture.EXPANDED_FLAT)
        assertEquals(56f * density, result.splitGap)
        assertTrue(result.isSplit)
    }

    @Test
    fun `hinge width drives split gap`() {
        val result = metrics(
            widthDp = 700,
            posture = DevicePosture.EXPANDED_FLAT,
            fold = FoldGeometry(hingeWidthPx = 40, hingeCenterXPx = 700f * density / 2f),
        )
        assertEquals(40f + 24f * density, result.splitGap)
    }

    @Test
    fun `keys never overlap horizontally inside a row`() {
        val result = metrics(700, DevicePosture.EXPANDED_FLAT)
        result.keys.groupBy { it.top }.values.forEach { row ->
            row.sortedBy { it.left }.zipWithNext().forEach { (a, b) ->
                assertTrue(b.left >= a.right - 0.5f, "keys overlap: ${a.spec.label} / ${b.spec.label}")
            }
        }
    }

    @Test
    fun `english letters show lowercase until shift`() {
        fun labels(shifts: Boolean) = KeyboardLayouts.qwerty(shifted = shifts, chinese = false)
            .rows.flatten()
            .filter { it.action == KeyAction.TEXT }
            .map { it.label }

        assertTrue(labels(false).contains("q"))
        assertTrue(!labels(false).contains("Q"))
        assertTrue(labels(true).contains("Q"))
        assertTrue(!labels(true).contains("q"))
    }

    @Test
    fun `chinese letters keep uppercase labels`() {
        val labels = KeyboardLayouts.qwerty(shifted = false, chinese = true)
            .rows.flatten()
            .filter { it.action == KeyAction.TEXT }
            .map { it.label }
        assertTrue(labels.contains("Q"))
        assertTrue(!labels.contains("q"))
    }

    @Test
    fun `split asdf row matches the first row key width`() {
        val result = metrics(800, DevicePosture.EXPANDED_FLAT)
        val tops = result.keys.map { it.top }.distinct().sorted()
        val firstRow = result.keys.filter { it.top == tops[1] }.sortedBy { it.left }
        val secondRow = result.keys.filter { it.top == tops[2] }.sortedBy { it.left }
        val q = firstRow.first { it.spec.text.equals("q", true) }
        val a = secondRow.first { it.spec.text.equals("a", true) }
        assertEquals(q.width, a.width, 0.5f)
        // 满行贴外侧，短行靠中缝对齐，所以 G 和下一行的 V 内边缘一致
        val center = result.splitCenterPx
        val g = secondRow.filter { it.spec.text.equals("g", true) && it.right <= center }.maxByOrNull { it.right }!!
        val thirdRow = result.keys.filter { it.top == tops[3] }.sortedBy { it.left }
        val v = thirdRow.filter { it.right <= center }.maxByOrNull { it.right }!!
        assertEquals(g.right, v.right, 1.5f)
    }

    @Test
    fun `bottom row reaches the right edge`() {
        val width = 411 * density
        val result = metrics(411, DevicePosture.COMPACT)
        val bottomTop = result.keys.maxOf { it.top }
        val bottom = result.keys.filter { it.top == bottomTop }.sortedBy { it.left }
        assertEquals(7, bottom.size)
        assertTrue(bottom.first().left <= 4.01f * density)
        assertTrue(bottom.last().right >= width - 4.01f * density)
    }

    @Test
    fun `shift row reaches the right edge`() {
        val width = 411 * density
        val result = metrics(411, DevicePosture.COMPACT)
        val tops = result.keys.map { it.top }.distinct().sorted()
        val shiftTop = tops[tops.size - 2]
        val row = result.keys.filter { it.top == shiftTop }.sortedBy { it.left }
        assertTrue(row.last().right >= width - 4.01f * density)
    }

    @Test
    fun `compact layout keeps single g and v keys`() {
        val result = metrics(411, DevicePosture.COMPACT)
        listOf("g", "v").forEach { letter ->
            assertEquals(1, result.keys.count { it.spec.text.equals(letter, ignoreCase = true) })
        }
    }

    @Test
    fun `split keeps z x c v on the left`() {
        val result = metrics(700, DevicePosture.EXPANDED_FLAT)
        val center = 700f * density / 2f
        val v = result.keys.single {
            it.spec.text.equals("v", ignoreCase = true) && it.right <= center
        }
        val row = result.keys.filter { it.top == v.top }.sortedBy { it.left }
        assertEquals(KeyAction.SHIFT, row.first().spec.action)
        assertEquals(KeyAction.BACKSPACE, row.last().spec.action)
        assertEquals(listOf("z", "x", "c", "v"), row.map { it.spec.text.lowercase() }.slice(1..4))
    }

    @Test
    fun `split duplicates g and v on both halves`() {
        val result = metrics(700, DevicePosture.EXPANDED_FLAT)
        val center = 700f * density / 2f
        val inner = 28f * density
        assertEquals(44, result.keys.size)
        listOf("g", "v").forEach { letter ->
            val keys = result.keys.filter { it.spec.text.equals(letter, ignoreCase = true) }
            assertEquals(2, keys.size, "expected two $letter keys")
            val leftKey = keys.single { it.right <= center }
            val rightKey = keys.single { it.left >= center }
            // 复制键都在各自半区内，离中缝的距离左右相等
            assertTrue(leftKey.right <= center - inner + 0.5f, "$letter left key crosses the hinge")
            assertTrue(rightKey.left >= center + inner - 0.5f, "$letter right key crosses the hinge")
            assertEquals(center - leftKey.right, rightKey.left - center, 1.5f)
            assertEquals(leftKey.top, rightKey.top)
        }
    }

    @Test
    fun `split keeps duplicates when toolbar is hidden`() {
        val result = KeyboardMetricsCalculator.compute(
            layout = KeyboardLayouts.qwerty(showToolbar = false),
            widthPx = (700 * density).toInt(),
            heightPx = (280 * density).toInt(),
            density = density,
            posture = DevicePosture.EXPANDED_FLAT,
        )
        assertEquals(38, result.keys.size)
        listOf("g", "v").forEach { letter ->
            assertEquals(2, result.keys.count { it.spec.text.equals(letter, ignoreCase = true) })
        }
    }

    @Test
    fun `split leaves an empty corridor around hinge center`() {
        val center = 700f * density / 2f
        val result = metrics(700, DevicePosture.EXPANDED_FLAT, FoldGeometry(hingeWidthPx = 40, hingeCenterXPx = center))
        val half = result.splitGap / 2f
        result.keys.filterNot { it.spec.isTool }.forEach { key ->
            val clear = key.right <= center - half + 0.5f || key.left >= center + half - 0.5f
            assertTrue(clear, "key ${key.spec.label} intrudes into hinge corridor")
        }
    }

    @Test
    fun `nine key layout keeps side columns narrow and grid lined up`() {
        val result = KeyboardMetricsCalculator.compute(
            layout = KeyboardLayouts.nineKey(),
            widthPx = (411 * density).toInt(),
            heightPx = (280 * density).toInt(),
            density = density,
            posture = DevicePosture.COMPACT,
        )
        val t9 = result.keys.single { it.spec.label == "ABC" }
        val slots = result.keys.filter { it.spec.action == KeyAction.QUICK_PUNCT }
        assertEquals(3, slots.size)
        val side = slots.first()
        val space = result.keys.single { it.spec.action == KeyAction.SPACE }
        val bottom = result.keys.single { it.spec.label == "符" }
        assertEquals(KeyAction.SEGMENT, result.keys.single { it.spec.label == "分词" }.spec.action)
        assertEquals(KeyAction.RETRY, result.keys.single { it.spec.label == "重输" }.spec.action)
        assertTrue(side.width < t9.width * 0.8f)
        // 底行左右对称：符与发送同宽，123 与中英同宽，空格比数字键宽三成
        val send = result.keys.single { it.spec.action == KeyAction.SEND }
        val numpad = result.keys.single { it.spec.label == "123" }
        val language = result.keys.single { it.spec.action == KeyAction.LANGUAGE }
        assertEquals(bottom.left, side.left, 0.5f)
        assertEquals(bottom.width, side.width, 0.5f)
        assertEquals(bottom.width, send.width, 0.5f)
        assertEquals(numpad.width, language.width, 0.5f)
        assertEquals(t9.width * 1.3f, space.width, 1.5f)
        assertEquals(result.splitGap, 0f)
        val row = result.keys.filter { it.top == space.top }.sortedBy { it.left }
        row.zipWithNext().forEach { (a, b) -> assertTrue(b.left >= a.right - 0.5f) }
        val leftEdge = row.first().left
        val rightEdge = row.last().right
        val width = 411f * density
        assertEquals(leftEdge, width - rightEdge, 1.5f)
    }

    @Test
    fun `nine split declares four key columns per half`() {
        listOf(
            KeyboardLayouts.nineKey(showToolbar = false, split = NineSplit(numbersLeft = true)),
            KeyboardLayouts.stroke(showToolbar = false, split = NineSplit(numbersLeft = false)),
        ).forEach { spec ->
            assertEquals(4, spec.rows.size)
            assertEquals(List(4) { true }, spec.rowSplits)
            assertEquals(List(4) { 4 }, spec.rowSplitAfter)
            assertTrue(spec.rows.all { it.size == 8 })
            assertEquals(KeyAction.SPLIT_SWAP, spec.gapKey?.action)
            // 数字半边是 DIGIT（上屏纯数字），九格半边仍是 TEXT（T9 编码）
            // 1–9 与 0 共十个纯数字键
            assertEquals(10, spec.rows.sumOf { row -> row.count { it.action == KeyAction.DIGIT } })
        }
    }

    @Test
    fun `nine split keeps numbers and grid on their own halves`() {
        fun splitMetrics(numbersLeft: Boolean): KeyboardMetrics = KeyboardMetricsCalculator.compute(
            layout = KeyboardLayouts.nineKey(showToolbar = false, split = NineSplit(numbersLeft)),
            widthPx = (700 * density).toInt(),
            heightPx = (300 * density).toInt(),
            density = density,
            posture = DevicePosture.EXPANDED_FLAT,
        )
        // 数字半边的键是 DIGIT（直接上屏纯数字）；九格的字母键是 TEXT + 数字编码，别混进来
        val digits = setOf("1", "2", "3", "4", "5", "6", "7", "8", "9")
        fun KeyboardMetrics.digitKeys() = keys.filter {
            it.spec.action == KeyAction.DIGIT && it.spec.text in digits
        }

        val numbersLeft = splitMetrics(numbersLeft = true)
        assertTrue(numbersLeft.isSplit)
        assertTrue(numbersLeft.digitKeys().isNotEmpty())
        assertTrue(numbersLeft.digitKeys().all { it.right <= numbersLeft.splitCenterPx })
        // 数字半边的左列是数学符号条，九格半边的左列就是九格本身
        val slotsLeft = numbersLeft.keys.filter { it.spec.action == KeyAction.QUICK_PUNCT }
        assertEquals(4, slotsLeft.size)
        assertTrue(slotsLeft.all { it.right <= numbersLeft.splitCenterPx })
        val digitsRight = numbersLeft.keys.filter { it.spec.action == KeyAction.SEGMENT }
        assertTrue(digitsRight.isNotEmpty())
        assertTrue(digitsRight.all { it.left >= numbersLeft.splitCenterPx })

        val numbersRight = splitMetrics(numbersLeft = false)
        assertTrue(numbersRight.digitKeys().all { it.left >= numbersRight.splitCenterPx })
        val slotsRight = numbersRight.keys.filter { it.spec.action == KeyAction.QUICK_PUNCT }
        assertTrue(slotsRight.all { it.left >= numbersRight.splitCenterPx })

        // 满行两半各自贴外侧：数字列贴左缘、九格右列贴右缘
        val leftRow = slotsLeft.minOf { it.top }
        val rowKeys = numbersLeft.keys.filter { it.top == leftRow }.sortedBy { it.left }
        assertEquals(4f * density, rowKeys.first().left, 1.5f)
        assertEquals(700f * density - 4f * density, rowKeys.last().right, 1.5f)
        // 两半键宽一致（同一 halfUnit）
        val digitWidth = numbersLeft.digitKeys().first().width
        val t9Width = numbersLeft.keys.single { it.spec.label == "ABC" }.width
        assertEquals(t9Width, digitWidth, 0.5f)
    }

    @Test
    fun `nine split centers the swap key in the hinge`() {
        val result = KeyboardMetricsCalculator.compute(
            layout = KeyboardLayouts.nineKey(showToolbar = true, split = NineSplit(numbersLeft = true)),
            widthPx = (700 * density).toInt(),
            heightPx = (300 * density).toInt(),
            density = density,
            posture = DevicePosture.EXPANDED_FLAT,
        )
        val swap = result.keys.single { it.spec.action == KeyAction.SPLIT_SWAP }
        assertEquals(result.splitCenterPx, (swap.left + swap.right) / 2f, 0.5f)
        assertTrue(swap.width <= result.splitGap)
        // 落在键区里，不压到工具条
        val content = result.keys.filter { it.spec.action != KeyAction.SPLIT_SWAP }
        assertTrue(swap.top >= content.minOf { it.top })
        assertTrue(swap.bottom <= content.maxOf { it.bottom })
    }

    @Test
    fun `nine split has no swap key when not split`() {
        val result = KeyboardMetricsCalculator.compute(
            layout = KeyboardLayouts.nineKey(showToolbar = false, split = NineSplit(numbersLeft = true)),
            widthPx = (411 * density).toInt(),
            heightPx = (300 * density).toInt(),
            density = density,
            posture = DevicePosture.COMPACT,
        )
        assertEquals(0f, result.splitGap)
        assertTrue(result.keys.none { it.spec.action == KeyAction.SPLIT_SWAP })
    }

    @Test
    fun `nine split keeps the same keyboard height`() {
        listOf(false, true).forEach { toolbar ->
            val plain = KeyboardLayouts.nineKey(showToolbar = toolbar)
            val split = KeyboardLayouts.nineKey(showToolbar = toolbar, split = NineSplit(numbersLeft = true))
            assertEquals(
                KeyboardMetricsCalculator.contentHeightPx(plain, 53f, density),
                KeyboardMetricsCalculator.contentHeightPx(split, 53f, density),
            )
        }
    }

    @Test
    fun `toolbar and candidate bar keep first key row at same top`() {
        val standbyLayout = KeyboardLayouts.qwerty(showToolbar = true)
        val composingLayout = KeyboardLayouts.qwerty(showToolbar = false)
        val standbyHeight = KeyboardMetricsCalculator.contentHeightPx(standbyLayout, 53f, density, 0f)
        val composingHeight = KeyboardMetricsCalculator.contentHeightPx(composingLayout, 53f, density, KeyboardMetricsCalculator.CANDIDATE_BAR_DP)
        assertEquals(standbyHeight, composingHeight)

        val standby = KeyboardMetricsCalculator.compute(
            layout = standbyLayout,
            widthPx = (411 * density).toInt(),
            heightPx = standbyHeight,
            density = density,
            posture = DevicePosture.COMPACT,
        )
        val composing = KeyboardMetricsCalculator.compute(
            layout = composingLayout,
            widthPx = (411 * density).toInt(),
            heightPx = composingHeight,
            density = density,
            posture = DevicePosture.COMPACT,
            topBarPx = (KeyboardMetricsCalculator.CANDIDATE_BAR_DP * density).toInt(),
        )
        // 工具条和候选栏两种状态下，第一行按键离顶部的高度必须一致
        val standbyTop = (
            KeyboardMetricsCalculator.ROW_GAP_DP +
                KeyboardMetricsCalculator.TOOLBAR_HEIGHT_DP +
                KeyboardMetricsCalculator.TOP_BLOCK_GAP_DP
            ) * density
        val composingTop = (
            KeyboardMetricsCalculator.CANDIDATE_BAR_DP +
                KeyboardMetricsCalculator.TOP_BLOCK_GAP_DP
            ) * density
        assertEquals(standbyTop, composingTop, 0.01f)
        assertEquals(standbyTop, standby.keys.filterNot { it.spec.isTool }.minOf { it.top })
        assertEquals(composingTop, composing.keys.minOf { it.top })
        // 工具条离下方按键比普通行间距更紧
        assertTrue(
            standby.keys.filterNot { it.spec.isTool }.minOf { it.top } -
                standby.keys.first { it.spec.isTool }.bottom <
                KeyboardMetricsCalculator.ROW_GAP_DP * density,
        )
        assertEquals(standby.totalHeight, composing.totalHeight)
    }

    @Test
    fun `nine key keeps configured key height`() {
        val standbyLayout = KeyboardLayouts.nineKey(showToolbar = true)
        val composingLayout = KeyboardLayouts.nineKey(showToolbar = false)
        val standbyHeight = KeyboardMetricsCalculator.contentHeightPx(standbyLayout, 53f, density, 0f)
        val composingHeight = KeyboardMetricsCalculator.contentHeightPx(composingLayout, 53f, density, KeyboardMetricsCalculator.CANDIDATE_BAR_DP)

        val standby = KeyboardMetricsCalculator.compute(
            layout = standbyLayout,
            widthPx = (411 * density).toInt(),
            heightPx = standbyHeight,
            density = density,
            posture = DevicePosture.COMPACT,
        )
        val composing = KeyboardMetricsCalculator.compute(
            layout = composingLayout,
            widthPx = (411 * density).toInt(),
            heightPx = composingHeight,
            density = density,
            posture = DevicePosture.COMPACT,
            topBarPx = (KeyboardMetricsCalculator.CANDIDATE_BAR_DP * density).toInt(),
        )
        assertEquals(53f * density, standby.keys.first { it.spec.text == "2" }.height)
        assertEquals(53f * density, composing.keys.first { it.spec.text == "2" }.height)
        assertEquals(standby.totalHeight, composing.totalHeight)
    }

    @Test
    fun `hit test finds the key under a point`() {
        val result = metrics(411, DevicePosture.COMPACT)
        val key = result.keys.first()
        assertEquals(key, result.hitTest(key.left + 1f, key.top + 1f))
    }

    @Test
    fun `hit test splits the gap between neighboring keys`() {
        val result = metrics(411, DevicePosture.COMPACT)
        val row = result.keys.groupBy { it.top }.values
            .first { keys -> keys.count { it.spec.action == KeyAction.TEXT } >= 2 }
            .sortedBy { it.left }
        val left = row[0]
        val right = row[1]
        val y = (left.top + left.bottom) / 2f
        val middle = (left.right + right.left) / 2f
        assertEquals(left, result.hitTest(middle - 0.5f, y))
        assertEquals(right, result.hitTest(middle + 0.5f, y))
        assertTrue(result.hitTest(middle, y) == left || result.hitTest(middle, y) == right)
    }

    @Test
    fun `hit test covers every horizontal gap in a row`() {
        val result = metrics(411, DevicePosture.COMPACT)
        result.keys.groupBy { it.top }.values.forEach { row ->
            val keys = row.sortedBy { it.left }
            val y = (keys.first().top + keys.first().bottom) / 2f
            var x = keys.first().left
            while (x < keys.last().right) {
                assertTrue(result.hitTest(x, y) != null, "dead gap at $x")
                x += 1f
            }
        }
    }

    @Test
    fun `hit test covers the gap between rows`() {
        val result = metrics(411, DevicePosture.COMPACT)
        val rows = result.keys.groupBy { it.top }.values
            .filter { keys -> keys.any { it.spec.action == KeyAction.TEXT } }
            .sortedBy { it.first().top }
        val (upper, lower) = rows.zipWithNext().first { (top, bottom) ->
            bottom.first().top - top.first().bottom > 1f
        }
        val upperKey = upper.sortedBy { it.left }.first()
        val y = (upperKey.bottom + lower.first().top) / 2f
        val x = (upperKey.left + upperKey.right) / 2f
        assertTrue(result.hitTest(x, y) != null)
    }

    @Test
    fun `hit test keeps the split hinge gap empty`() {
        val result = metrics(700, DevicePosture.EXPANDED_FLAT)
        val key = result.keys.first { it.spec.action == KeyAction.TEXT }
        val y = (key.top + key.bottom) / 2f
        assertNull(result.hitTest(result.splitCenterPx, y))
    }

    @Test
    fun `split scale shrinks both halves by the same amount`() {
        val baseRows = rowEdges(splitMetrics())
        val tunedRows = rowEdges(splitMetrics(scale = 0.7f))
        assertEquals(baseRows.size, tunedRows.size)
        assertTrue(baseRows.isNotEmpty())
        baseRows.zip(tunedRows).forEach { (before, after) ->
            // 缩小后每半的可用宽度变小，左右两半缩得一样多
            val leftBefore = before.leftInner - before.leftOuter
            val leftAfter = after.leftInner - after.leftOuter
            val rightBefore = before.rightOuter - before.rightInner
            val rightAfter = after.rightOuter - after.rightInner
            assertTrue(leftAfter < leftBefore - 1f, "left half did not shrink: $leftBefore -> $leftAfter")
            assertTrue(rightAfter < rightBefore - 1f, "right half did not shrink: $rightBefore -> $rightAfter")
            assertEquals(leftBefore - leftAfter, rightBefore - rightAfter, 1.5f)
        }
        // 缩小后左右两半的外侧留白依然相等
        val width = 700f * density
        tunedRows.forEach { row ->
            assertEquals(row.leftOuter, width - row.rightOuter, 0.5f)
        }
    }

    @Test
    fun `split scale keeps all rows aligned inside each scaled half`() {
        val baseRows = rowEdges(splitMetrics())
        val tunedRows = rowEdges(splitMetrics(scale = 0.7f))
        assertEquals(4, baseRows.size)
        assertEquals(4, tunedRows.size)

        // 外侧边界（第1、3、4行贴外侧）不随 splitScale 移动
        assertEquals(baseRows[0].leftOuter, tunedRows[0].leftOuter, 0.5f)
        assertEquals(baseRows[2].leftOuter, tunedRows[2].leftOuter, 0.5f)
        assertEquals(baseRows[3].leftOuter, tunedRows[3].leftOuter, 0.5f)
        assertEquals(baseRows[0].rightOuter, tunedRows[0].rightOuter, 0.5f)
        assertEquals(baseRows[2].rightOuter, tunedRows[2].rightOuter, 0.5f)
        assertEquals(baseRows[3].rightOuter, tunedRows[3].rightOuter, 0.5f)

        // 内侧边界（第2、3、4行贴缩窄后的半区内侧）落在同一条垂直线上，不回贴中缝
        val expectedLeftInner = tunedRows[2].leftInner
        val expectedRightInner = tunedRows[2].rightInner
        assertTrue(expectedLeftInner < baseRows[2].leftInner - 20f)
        assertTrue(expectedRightInner > baseRows[2].rightInner + 20f)
        assertEquals(expectedLeftInner, tunedRows[1].leftInner, 1f)
        assertEquals(expectedLeftInner, tunedRows[3].leftInner, 1f)
        assertEquals(expectedRightInner, tunedRows[1].rightInner, 1f)
        assertEquals(expectedRightInner, tunedRows[3].rightInner, 1f)
    }

    @Test
    fun `nine split scale keeps content and bottom rows aligned`() {
        val nineLayout = KeyboardLayouts.nineKey(showToolbar = false, split = NineSplit(numbersLeft = true))
        val base = KeyboardMetricsCalculator.compute(
            layout = nineLayout,
            widthPx = (700 * density).toInt(),
            heightPx = (280 * density).toInt(),
            density = density,
            posture = DevicePosture.EXPANDED_FLAT,
            splitTuning = SplitTuning(scale = 1f),
        )
        val tuned = KeyboardMetricsCalculator.compute(
            layout = nineLayout,
            widthPx = (700 * density).toInt(),
            heightPx = (280 * density).toInt(),
            density = density,
            posture = DevicePosture.EXPANDED_FLAT,
            splitTuning = SplitTuning(scale = 0.7f),
        )
        val baseRows = rowEdges(base)
        val tunedRows = rowEdges(tuned)
        assertEquals(4, tunedRows.size)
        tunedRows.forEachIndexed { index, row ->
            assertEquals(baseRows[index].leftOuter, row.leftOuter, 0.5f)
            assertEquals(baseRows[index].rightOuter, row.rightOuter, 0.5f)
            assertEquals(tunedRows[0].leftInner, row.leftInner, 1f)
            assertEquals(tunedRows[0].rightInner, row.rightInner, 1f)
        }
    }

    @Test
    fun `split margin insets both outer edges by the same amount`() {
        val margin = 12f * density
        val baseRows = rowEdges(splitMetrics())
        val tunedRows = rowEdges(splitMetrics(marginPx = margin))
        assertEquals(baseRows.size, tunedRows.size)
        baseRows.zip(tunedRows).forEach { (before, after) ->
            // 边距加大后两侧外侧都往里收，左右收得一样多
            val leftInset = after.leftOuter - before.leftOuter
            val rightInset = before.rightOuter - after.rightOuter
            assertTrue(leftInset > 1f, "left inset $leftInset")
            assertEquals(leftInset, rightInset, 1.5f)
        }
        // 两半外侧留白相等，都和屏幕边缘差同一个 margin 加内缩。
        val width = 700f * density
        tunedRows.forEach { row ->
            assertEquals(row.leftOuter, width - row.rightOuter, 0.5f)
        }
    }

    @Test
    fun `split tuning widens the gap`() {
        val tuned = KeyboardMetricsCalculator.compute(
            layout = layout,
            widthPx = (700 * density).toInt(),
            heightPx = (280 * density).toInt(),
            density = density,
            posture = DevicePosture.EXPANDED_FLAT,
            splitTuning = SplitTuning(gapPx = 200f),
        )
        assertEquals(200f, tuned.splitGap)
        assertTrue(leftHalfRightEdge(tuned) <= tuned.splitCenterPx - 100f + 1f, "left ${leftHalfRightEdge(tuned)}")
    }

    private fun splitMetrics(
        scale: Float = 1f,
        marginPx: Float = 0f,
        gapPx: Float? = null,
    ): KeyboardMetrics = KeyboardMetricsCalculator.compute(
        layout = layout,
        widthPx = (700 * density).toInt(),
        heightPx = (280 * density).toInt(),
        density = density,
        posture = DevicePosture.EXPANDED_FLAT,
        splitTuning = SplitTuning(gapPx = gapPx, scale = scale, marginPx = marginPx),
    )

    /** 一个分体行里左右两块的边界。 */
    private data class RowEdges(
        val leftOuter: Float,
        val leftInner: Float,
        val rightInner: Float,
        val rightOuter: Float,
    )

    /** 取出所有左右都有键、且都让开中缝的行，按行给出两块边界；工具条等跨中缝的整行不参与。 */
    private fun rowEdges(result: KeyboardMetrics): List<RowEdges> {
        val center = result.splitCenterPx
        val half = result.splitGap / 2f
        val from = center - half + 1f
        val to = center + half - 1f
        return result.keys.groupBy { it.top }.values.mapNotNull { row ->
            if (row.any { it.right > from && it.left < to }) return@mapNotNull null
            val left = row.filter { it.right <= from }
            val right = row.filter { it.left >= to }
            if (left.isEmpty() || right.isEmpty()) return@mapNotNull null
            RowEdges(
                leftOuter = left.minOf { it.left },
                leftInner = left.maxOf { it.right },
                rightInner = right.minOf { it.left },
                rightOuter = right.maxOf { it.right },
            )
        }
    }

    /** 分体左半最右侧的键右边界。 */
    private fun leftHalfRightEdge(result: KeyboardMetrics): Float =
        result.keys.filter { it.right <= result.splitCenterPx - result.splitGap / 2f + 1f }.maxOf { it.right }

    @Test
    fun `single block layout reports not split`() {
        val result = metrics(411, DevicePosture.COMPACT)
        assertTrue(!result.isSplit)
        assertEquals(0f, result.splitCenterPx)
    }

    @Test
    fun `split tuning with zero gap keeps split layout`() {
        val result = splitMetrics(gapPx = 0f)
        assertEquals(0f, result.splitGap)
        assertTrue(result.isSplit)
        assertTrue(result.splitCenterPx > 0f)
        // 两半仍在中线两侧各排一份，复制键一个在左一个在右
        val center = result.splitCenterPx
        assertTrue(result.keys.any { it.spec.text.equals("g", true) && it.right <= center + 0.5f })
        assertTrue(result.keys.any { it.spec.text.equals("g", true) && it.left >= center - 0.5f })
    }

    @Test
    fun `shifting a zero gap split keeps the split flag`() {
        val result = splitMetrics(gapPx = 0f)
        val dx = 12f
        val shifted = result.shifted(dx)
        assertTrue(shifted.isSplit)
        assertEquals(result.splitCenterPx + dx, shifted.splitCenterPx, 0.01f)
    }

    @Test
    fun `narrowed keyboard shifts the key area inside the full width`() {
        val narrow = KeyboardMetricsCalculator.compute(
            layout = layout,
            widthPx = (400 * density).toInt(),
            heightPx = (280 * density).toInt(),
            density = density,
            posture = DevicePosture.COMPACT,
        )
        val left = (100f * density)
        val shifted = narrow.shifted(left)
        assertEquals(narrow.keys.size, shifted.keys.size)
        narrow.keys.zip(shifted.keys).forEach { (before, after) ->
            assertEquals(before.left + left, after.left, 0.01f)
            assertEquals(before.right + left, after.right, 0.01f)
        }
        assertEquals(0f, shifted.splitCenterPx)
    }

    @Test
    fun `按键间距改的是同一行相邻键的空隙且不出界`() {
        listOf(1f, 6f).forEach { gapDp ->
            listOf(360 to DevicePosture.COMPACT, 700 to DevicePosture.EXPANDED_FLAT).forEach { (widthDp, posture) ->
                val widthPx = (widthDp * density).toInt()
                val result = KeyboardMetricsCalculator.compute(
                    layout = layout,
                    widthPx = widthPx,
                    heightPx = (280 * density).toInt(),
                    density = density,
                    posture = posture,
                    keyGapDp = gapDp,
                )
                val firstRow = result.keys.filter { it.spec.label == "Q" || it.spec.label == "W" }.sortedBy { it.left }
                assertEquals(gapDp * density, firstRow[1].left - firstRow[0].right, 0.5f)
                result.keys.forEach { key ->
                    assertTrue(key.left >= -0.5f && key.right <= widthPx + 0.5f, "out of bounds: ${key.spec.label}")
                    assertTrue(key.right - key.left > 20f * density, "too narrow: ${key.spec.label}")
                }
            }
        }
    }
}
