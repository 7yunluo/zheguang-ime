// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 诊断记录的环形缓冲。 */
class DiagnosticLogTest {

    @BeforeTest
    fun setUp() {
        DiagnosticLog.clear()
        DiagnosticLog.enabled = true
    }

    @AfterTest
    fun tearDown() {
        DiagnosticLog.clear()
        DiagnosticLog.enabled = false
    }

    @Test
    fun 关闭时一条都不记() {
        DiagnosticLog.enabled = false
        DiagnosticLog.note("ZgTrace", "key", "a")
        assertTrue(DiagnosticLog.recent().isEmpty())
    }

    @Test
    fun 记下的行带日期与标签() {
        DiagnosticLog.note("ZgTrace", "key", "a")
        val line = DiagnosticLog.recent().single()
        assertTrue(line.contains("[ZgTrace]"))
        assertTrue(line.endsWith("key a"))
    }

    @Test
    fun 超过容量只留最新的() {
        repeat(DiagnosticLog.CAPACITY + 5) { index -> DiagnosticLog.note("t", "n", "$index") }
        val lines = DiagnosticLog.recent()
        assertEquals(DiagnosticLog.CAPACITY, lines.size)
        assertTrue(lines.first().endsWith("n 5"))
        assertTrue(lines.last().endsWith("n ${DiagnosticLog.CAPACITY + 4}"))
    }

    @Test
    fun 取最近若干行() {
        repeat(10) { index -> DiagnosticLog.note("t", "n", "$index") }
        assertEquals(3, DiagnosticLog.recent(3).size)
        assertTrue(DiagnosticLog.recent(3).last().endsWith("n 9"))
    }
}
