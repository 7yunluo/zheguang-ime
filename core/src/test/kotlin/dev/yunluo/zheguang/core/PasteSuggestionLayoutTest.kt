// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PasteSuggestionLayoutTest {

    @Test
    fun `single pill layout centers chip and hides full paste when showFullPaste is false`() {
        val layout = assertNotNull(
            PasteSuggestionLayout.compute(
                totalWidth = 350f,
                desiredPrimaryWidth = 180f,
                minPrimaryWidth = 64f,
                showFullPaste = false,
                fullPasteWidth = 72f,
                actionGap = 6f,
                sideMargin = 4f,
                crossEdge = 16f,
                crossHitWidth = 32f,
                crossGap = 4f,
            ),
        )

        assertNull(layout.fullPasteSpan)
        assertNull(layout.fullPasteHitSpan)
        assertEquals(85f, layout.primarySpan.left, 0.01f)
        assertEquals(265f, layout.primarySpan.right, 0.01f)
        assertEquals(318f, layout.crossHitLeft, 0.01f)
        assertEquals(334f, layout.crossCenterX, 0.01f)

        assertEquals(PasteSuggestionTarget.PRIMARY_PASTE, layout.hitTest(20f))
        assertEquals(PasteSuggestionTarget.PRIMARY_PASTE, layout.hitTest(175f))
        assertEquals(PasteSuggestionTarget.PRIMARY_PASTE, layout.hitTest(317.9f))
        assertEquals(PasteSuggestionTarget.DISMISS, layout.hitTest(318f))
        assertEquals(PasteSuggestionTarget.DISMISS, layout.hitTest(345f))
    }

    @Test
    fun `360dp phone layout places full paste on the right of extracted phone pill without overlap`() {
        // 360dp 屏幕扣除候选栏左右内边距（6dp + 4dp）后可用宽度 350dp
        val layout = assertNotNull(
            PasteSuggestionLayout.compute(
                totalWidth = 350f,
                desiredPrimaryWidth = 177f,
                minPrimaryWidth = 64f,
                showFullPaste = true,
                fullPasteWidth = 72f,
                actionGap = 6f,
                sideMargin = 4f,
                crossEdge = 16f,
                crossHitWidth = 32f,
                crossGap = 4f,
                primaryTouchSlack = 12f,
                fullPasteRightTouchSlack = 8f,
            ),
        )

        val fullSpan = assertNotNull(layout.fullPasteSpan)
        assertEquals(177f, layout.primarySpan.width, 0.01f)
        assertEquals(72f, fullSpan.width, 0.01f)
        assertEquals(6f, fullSpan.left - layout.primarySpan.right, 0.01f)
        assertTrue(fullSpan.right <= layout.crossHitLeft - 4f + 0.01f)
        assertTrue(layout.primarySpan.left >= 4f)

        // 命中区路由：主胶囊 / 完整粘贴 / 收起叉各自精准命中且间隙无缝切分
        assertEquals(PasteSuggestionTarget.PRIMARY_PASTE, layout.hitTest(layout.primarySpan.centerX))
        assertEquals(PasteSuggestionTarget.FULL_PASTE, layout.hitTest(fullSpan.centerX))
        assertEquals(PasteSuggestionTarget.DISMISS, layout.hitTest(layout.crossCenterX))

        val seamX = (layout.primarySpan.right + fullSpan.left) / 2f
        assertEquals(PasteSuggestionTarget.PRIMARY_PASTE, layout.hitTest(seamX - 0.1f))
        assertEquals(PasteSuggestionTarget.FULL_PASTE, layout.hitTest(seamX))
    }

    @Test
    fun `narrow screen and long URL preserve full paste width while shrinking primary pill`() {
        // 窄屏单手键盘（260dp）+ 超长 URL 胶囊（期望 320dp）
        val layout = assertNotNull(
            PasteSuggestionLayout.compute(
                totalWidth = 260f,
                desiredPrimaryWidth = 320f,
                minPrimaryWidth = 64f,
                showFullPaste = true,
                fullPasteWidth = 72f,
                actionGap = 6f,
                sideMargin = 4f,
                crossEdge = 16f,
                crossHitWidth = 32f,
                crossGap = 4f,
                primaryTouchSlack = 12f,
                fullPasteRightTouchSlack = 8f,
            ),
        )

        val fullSpan = assertNotNull(layout.fullPasteSpan)
        // 「完整粘贴」按钮始终完整保留 72dp，绝不被裁切或挤出屏幕
        assertEquals(72f, fullSpan.width, 0.01f)
        assertEquals(4f, layout.primarySpan.left, 0.01f)
        assertEquals(layout.crossHitLeft - 4f, fullSpan.right, 0.01f)
        assertEquals(142f, layout.primarySpan.width, 0.01f)
        assertTrue(layout.primarySpan.right + 6f <= fullSpan.left + 0.01f)

        // 紧贴布局下，「完整粘贴」与收起叉之间无死区且严格在 crossHitLeft 处切分
        assertEquals(PasteSuggestionTarget.PRIMARY_PASTE, layout.hitTest(layout.primarySpan.centerX))
        assertEquals(PasteSuggestionTarget.FULL_PASTE, layout.hitTest(fullSpan.centerX))
        assertEquals(PasteSuggestionTarget.FULL_PASTE, layout.hitTest(layout.crossHitLeft - 0.1f))
        assertEquals(PasteSuggestionTarget.DISMISS, layout.hitTest(layout.crossHitLeft))
    }

    @Test
    fun `wide tablet layout centers pair together and ignores taps in far empty margins`() {
        val layout = assertNotNull(
            PasteSuggestionLayout.compute(
                totalWidth = 600f,
                desiredPrimaryWidth = 176f,
                minPrimaryWidth = 64f,
                showFullPaste = true,
                fullPasteWidth = 72f,
                actionGap = 6f,
                sideMargin = 4f,
                crossEdge = 16f,
                crossHitWidth = 32f,
                crossGap = 4f,
                primaryTouchSlack = 12f,
                fullPasteRightTouchSlack = 8f,
            ),
        )

        val fullSpan = assertNotNull(layout.fullPasteSpan)
        // 组合总宽 254dp，居中起于 173dp
        assertEquals(173f, layout.primarySpan.left, 0.01f)
        assertEquals(427f, fullSpan.right, 0.01f)
        assertEquals(PasteSuggestionTarget.NONE, layout.hitTest(20f))
        assertEquals(PasteSuggestionTarget.PRIMARY_PASTE, layout.hitTest(260f))
        assertEquals(PasteSuggestionTarget.FULL_PASTE, layout.hitTest(390f))
        assertEquals(PasteSuggestionTarget.NONE, layout.hitTest(500f))
        assertEquals(PasteSuggestionTarget.DISMISS, layout.hitTest(584f))
    }

    @Test
    fun `returns null for non-positive width`() {
        assertNull(
            PasteSuggestionLayout.compute(
                totalWidth = 0f,
                desiredPrimaryWidth = 100f,
                minPrimaryWidth = 64f,
                showFullPaste = true,
                fullPasteWidth = 72f,
                actionGap = 6f,
                sideMargin = 4f,
                crossEdge = 16f,
                crossHitWidth = 32f,
                crossGap = 4f,
            ),
        )
    }
}
