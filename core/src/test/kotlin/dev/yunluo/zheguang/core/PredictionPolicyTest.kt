// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PredictionPolicyTest {

    @Test
    fun `整词上屏只接下一个词`() {
        assertTrue(PredictionPolicy.endsWithWholeWord("吃饭"))
        assertTrue(PredictionPolicy.endsWithWholeWord("一起吃饭了"))
        assertFalse(PredictionPolicy.endsWithWholeWord("好"))
        assertFalse(PredictionPolicy.endsWithWholeWord("吃饭，"))
        assertFalse(PredictionPolicy.endsWithWholeWord(""))
    }
}
