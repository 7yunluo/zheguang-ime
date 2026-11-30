// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals

class CorrectionStrengthTest {

    @Test
    fun defaultIsCareful() {
        assertEquals(CorrectionStrength.CAREFUL, CorrectionStrength.DEFAULT)
    }

    @Test
    fun resolvesByIdAndFallsBackToDefault() {
        for (item in CorrectionStrength.entries) {
            assertEquals(item, CorrectionStrength.of(item.id))
        }
        assertEquals(CorrectionStrength.DEFAULT, CorrectionStrength.of(null))
        assertEquals(CorrectionStrength.DEFAULT, CorrectionStrength.of(""))
        assertEquals(CorrectionStrength.DEFAULT, CorrectionStrength.of("unknown"))
    }
}
