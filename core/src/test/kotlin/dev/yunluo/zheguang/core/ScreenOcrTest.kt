// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScreenOcrTest {

    @Test
    fun `unquoteLine restores YAML quoted symbols and digits`() {
        assertEquals("1", OcrDictParser.unquoteLine("'1'"))
        assertEquals("@", OcrDictParser.unquoteLine("'@'"))
        assertEquals("'", OcrDictParser.unquoteLine("''''"))
        assertEquals("中", OcrDictParser.unquoteLine("中"))
        assertEquals(" ", OcrDictParser.unquoteLine(" "))
    }

    @Test
    fun `ctc decode preserves English spaces digits and CJK`() {
        val dict = listOf("<blank>", "H", "i", " ", "1", "中")
        val numClasses = dict.size
        // timeSteps: H, H, blank, i, space, 1, 中
        val seq = intArrayOf(1, 1, 0, 2, 3, 4, 5)
        val probs = FloatArray(seq.size * numClasses)
        seq.forEachIndexed { t, cls ->
            probs[t * numClasses + cls] = 0.9f
        }
        val (text, score) = CtcDecoder.decode(probs, seq.size, numClasses, dict)
        assertEquals("Hi 1中", text)
        assertTrue(score > 0.85f)
    }

    @Test
    fun `dbnet postprocess extracts and unclips text box`() {
        val w = 64
        val h = 64
        val map = FloatArray(w * h)
        for (y in 20..28) {
            for (x in 10..50) {
                map[y * w + x] = 0.9f
            }
        }
        val boxes = DbNetPostProcess.extractBoxes(
            probMap = map,
            mapWidth = w,
            mapHeight = h,
            srcWidth = 640,
            srcHeight = 640,
        )
        assertEquals(1, boxes.size)
        val box = boxes[0]
        // 映射到 640x640 (10x) 且有 unclip 扩张
        assertTrue(box.left < 100)
        assertTrue(box.right > 500)
        assertTrue(box.top < 200)
        assertTrue(box.bottom > 280)
    }

    @Test
    fun `layout grouper merges wrapped paragraph lines but separates columns`() {
        val lines = listOf(
            OcrLine(OcrRect(40, 100, 420, 132), "This is the first", 0.95f),
            OcrLine(OcrRect(40, 140, 380, 172), "line of a paragraph.", 0.95f),
            OcrLine(OcrRect(520, 100, 700, 132), "Cancel", 0.95f),
            OcrLine(OcrRect(40, 300, 300, 332), "今天天气", 0.95f),
            OcrLine(OcrRect(40, 340, 260, 372), "真不错啊", 0.95f),
        )
        val blocks = OcrLayoutGrouper.groupLines(lines)
        assertEquals(3, blocks.size)
        assertEquals("This is the first line of a paragraph.", blocks[0].text)
        assertEquals(2, blocks[0].lineCount)
        assertEquals("Cancel", blocks[1].text)
        assertEquals("今天天气真不错啊", blocks[2].text)
    }

    @Test
    fun `layout grouper joins same-row close fragments`() {
        val lines = listOf(
            OcrLine(OcrRect(40, 50, 150, 80), "Hello", 0.9f),
            OcrLine(OcrRect(162, 50, 280, 80), "World", 0.9f),
        )
        val blocks = OcrLayoutGrouper.groupLines(lines)
        assertEquals(1, blocks.size)
        assertEquals("Hello World", blocks[0].text)
    }

    @Test
    fun `layout grouper merges vertical manga columns right-to-left per bubble`() {
        val lines = listOf(
            // 右侧气泡：两列竖排，从右到左应读作「今日はいい天気ですね！」
            OcrLine(OcrRect(420, 100, 460, 290), "今日はいい", 0.96f, isVertical = true),
            OcrLine(OcrRect(370, 100, 410, 310), "天気ですね！", 0.96f, isVertical = true),
            // 左侧独立气泡：两列竖排，距离右侧气泡很远，不能混在一起
            OcrLine(OcrRect(120, 140, 160, 250), "本当？", 0.92f, isVertical = true),
            OcrLine(OcrRect(70, 140, 110, 270), "すごい！", 0.95f, isVertical = true),
        )
        val blocks = OcrLayoutGrouper.groupLines(lines)
        assertEquals(2, blocks.size)
        assertEquals("今日はいい天気ですね！", blocks[0].text)
        assertTrue(blocks[0].isVertical)
        assertEquals(2, blocks[0].lineCount)
        assertEquals("本当？すごい！", blocks[1].text)
        assertTrue(blocks[1].isVertical)
    }

    @Test
    fun `extractDetBoxes estimates PCA orientation for tilted lines`() {
        val w = 128
        val h = 128
        val map = FloatArray(w * h)
        // 画一条斜率约为 -30 度的倾斜文字条
        for (x in 20..100) {
            val cy = (80 - (x - 20) * 0.577f).toInt()
            for (dy in -3..3) {
                val y = cy + dy
                if (y in 0 until h) map[y * w + x] = 0.9f
            }
        }
        val detBoxes = DbNetPostProcess.extractDetBoxes(map, w, h, w, h)
        assertEquals(1, detBoxes.size)
        val b = detBoxes[0]
        assertFalse(b.isVertical)
        assertTrue(abs(b.angleDeg - (-30f)) < 6f)
        assertTrue(b.majorLength > b.minorLength * 2.5f)
    }

    @Test
    fun `slot layout separates diagonally overlapping manga bubbles without collision`() {
        val upperRight = OcrSlotLayout.SlotInput(
            base = OcrSlotRect(200f, 30f, 380f, 310f),
            isVertical = true,
        )
        val lowerLeft = OcrSlotLayout.SlotInput(
            base = OcrSlotRect(95f, 175f, 245f, 445f),
            isVertical = true,
        )
        val gap = 12f
        val resolved = OcrSlotLayout.resolveSlots(
            inputs = listOf(upperRight, lowerLeft),
            bounds = OcrSlotRect(0f, 0f, 500f, 500f),
            minVerticalWidth = 100f,
            gap = gap,
            minWidthFloor = 50f,
            minHeightFloor = 40f,
        )
        assertEquals(2, resolved.size)
        val rUpper = resolved[0]
        val rLower = resolved[1]
        // 两者按水平方向退让后应保持 >= gap 的间距，互不遮挡
        assertTrue(rLower.right + gap <= rUpper.left + 0.5f)
        assertTrue(rUpper.width >= 100f && rLower.width >= 80f)
    }

    @Test
    fun `slot layout widens narrow vertical bubble into free side without hitting neighbor`() {
        val narrowRight = OcrSlotLayout.SlotInput(
            base = OcrSlotRect(300f, 40f, 330f, 220f),
            isVertical = true,
        )
        val neighborOnRight = OcrSlotLayout.SlotInput(
            base = OcrSlotRect(342f, 40f, 460f, 220f),
            isVertical = true,
        )
        val gap = 10f
        val resolved = OcrSlotLayout.resolveSlots(
            inputs = listOf(narrowRight, neighborOnRight),
            bounds = OcrSlotRect(0f, 0f, 500f, 300f),
            minVerticalWidth = 90f,
            gap = gap,
            minWidthFloor = 24f,
            minHeightFloor = 24f,
        )
        val rNarrow = resolved[0]
        val rNeighbor = resolved[1]
        assertTrue(rNarrow.right + gap <= rNeighbor.left + 0.5f)
        assertTrue(rNarrow.width >= 80f)
    }

    @Test
    fun `merged vertical cloud bubble preserves fontSizeHint and subBoxes`() {
        val cols = listOf(
            OcrRect(900, 100, 950, 380),
            OcrRect(840, 100, 890, 380),
            OcrRect(780, 100, 830, 380),
        )
        val merged = OcrLine(
            box = OcrRect(780, 100, 950, 380),
            text = "やっぱりシスコンじゃない",
            score = 0.96f,
            isVertical = true,
            fontSizeHint = 50f,
            subBoxes = cols,
        )
        val blocks = OcrLayoutGrouper.groupLines(listOf(merged))
        assertEquals(1, blocks.size)
        assertEquals(50f, blocks[0].avgLineHeight, 0.01f)
        assertEquals(3, blocks[0].lineBoxes.size)
        assertTrue(blocks[0].isVertical)
    }

    @Test
    fun `cloud ocr provider respects edition configuration`() {
        val provider = CloudOcrProvider.of(null)
        if (EditionConfig.IS_SELF_EDITION) {
            assertEquals(CloudOcrProvider.BUILTIN, provider)
            assertEquals(CloudOcrProvider.BUILTIN, CloudOcrProvider.DEFAULT)
            assertTrue(provider.isBuiltIn)
            assertTrue(provider.autoModel)
            assertTrue(provider.builtInUrl().startsWith("http"))
        } else {
            assertEquals(CloudOcrProvider.CUSTOM, provider)
            assertEquals(CloudOcrProvider.CUSTOM, CloudOcrProvider.DEFAULT)
            assertFalse(CloudOcrProvider.BUILTIN.isAvailable)
            assertEquals("", CloudOcrProvider.BUILTIN.builtInUrl())
            assertEquals(listOf(CloudOcrProvider.CUSTOM), CloudOcrProvider.available)
        }
        assertEquals("", CloudOcrProvider.CUSTOM.builtInUrl())
        assertEquals(CloudOcrProvider.CUSTOM, CloudOcrProvider.of("custom"))
    }
}
