// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import kotlin.test.Test
import kotlin.test.assertTrue

class SyllableBigramTest {

    @Test
    fun `资源随包可用`() {
        assertTrue(SyllableBigram.available)
    }

    @Test
    fun `常见搭配比生硬搭配分高`() {
        assertTrue(SyllableBigram.transition("shen", "me") > SyllableBigram.transition("shen", "ma"))
        assertTrue(SyllableBigram.transition("ni", "hao") > SyllableBigram.transition("ni", "he"))
    }

    @Test
    fun `整串按句首句尾计分`() {
        assertTrue(SyllableBigram.score(listOf("ni", "hao")) > SyllableBigram.score(listOf("ni", "he")))
    }
}
