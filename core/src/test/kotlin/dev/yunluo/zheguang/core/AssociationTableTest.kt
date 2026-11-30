// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AssociationTableTest {

    @Test
    fun `资源随包可用`() {
        assertTrue(AssociationTable.available)
    }

    @Test
    fun `整词命中与后缀回退`() {
        assertEquals("你", AssociationTable.candidates("谢谢").first())
        // 「中国政府」整词命中词表
        assertEquals("采购", AssociationTable.candidates("中国政府").first())
        // 字符表用 3 字上下文（「天在」），跨词也能接
        assertEquals("上班", AssociationTable.candidates("我昨天在").first())
    }

    @Test
    fun `查不到时返回空表`() {
        assertTrue(AssociationTable.candidates("").isEmpty())
        assertTrue(AssociationTable.candidates("zzzz").isEmpty())
    }
}
