// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SmartConversionsTest {

    // 2026-12-25 星期五 08:55:12
    private val fixedNow: LocalDateTime = LocalDateTime.of(2026, 12, 25, 8, 55, 12)

    @Test
    fun `generates dynamic date time weekday and relative date candidates`() {
        val rq = SmartConversions.forComposing("rq", now = fixedNow)
        assertTrue("2026年12月25日" in rq)
        assertTrue("2026-12-25" in rq)

        val sj = SmartConversions.forComposing("sj", now = fixedNow)
        assertTrue("08:55" in sj)
        assertTrue("08:55:12" in sj)

        val xq = SmartConversions.forComposing("xq", now = fixedNow)
        assertTrue("星期五" in xq)
        assertTrue("周五" in xq)

        val today = SmartConversions.forComposing("jintian", now = fixedNow)
        assertTrue("2026年12月25日 星期五" in today)

        val tomorrow = SmartConversions.forComposing("", topCandidates = listOf("明天"), now = fixedNow)
        assertTrue("2026年12月26日 星期六" in tomorrow)
        assertTrue("2026-12-26" in tomorrow)

        val dayAfter = SmartConversions.forComposing("", topCandidates = listOf("后天"), now = fixedNow)
        assertTrue("2026-12-27" in dayAfter)

        val yesterday = SmartConversions.forComposing("", topCandidates = listOf("昨天"), now = fixedNow)
        assertTrue("2026-12-24" in yesterday)

        // 2026-12-25 是周五，下个周一是 2026-12-28
        val monday = SmartConversions.forComposing("zhouyi", now = fixedNow)
        assertTrue("12月28日 周一" in monday)
        assertTrue("2026-12-28" in monday)
    }

    @Test
    fun `computes accurate Chinese lunar calendar dates across regular and leap years`() {
        // 多组公历↔农历已知权威基准日校验（含春节初一与闰月）
        val cases = listOf(
            LocalDate.of(2020, 1, 25) to "庚子年正月初一",
            LocalDate.of(2023, 1, 22) to "癸卯年正月初一",
            LocalDate.of(2023, 3, 22) to "癸卯年闰二月初一",
            LocalDate.of(2024, 2, 10) to "甲辰年正月初一",
            LocalDate.of(2025, 1, 29) to "乙巳年正月初一",
            LocalDate.of(2025, 7, 25) to "乙巳年闰六月初一",
            LocalDate.of(2026, 2, 17) to "丙午年正月初一",
            LocalDate.of(2026, 12, 25) to "丙午年冬月十七",
        )
        for ((solar, expected) in cases) {
            val lunar = assertNotNull(SmartConversions.toLunar(solar), "lunar missing for $solar")
            assertEquals(expected, lunar.shortDisplay, "Mismatch for $solar")
        }

        val nl = SmartConversions.forComposing("nl", now = fixedNow)
        assertTrue("丙午年冬月十七" in nl)
    }

    @Test
    fun `converts RMB amounts into financial uppercase accurately`() {
        assertEquals("伍佰元整", SmartConversions.toRmbUppercase("500"))
        assertEquals("壹仟贰佰叁拾肆元伍角", SmartConversions.toRmbUppercase("1234.5"))
        assertEquals("壹仟贰佰叁拾肆元伍角陆分", SmartConversions.toRmbUppercase("1234.56"))
        assertEquals("壹佰元零伍分", SmartConversions.toRmbUppercase("100.05"))
        assertEquals("伍角", SmartConversions.toRmbUppercase("0.5"))
        assertEquals("零元整", SmartConversions.toRmbUppercase("0"))
        assertEquals("壹仟零伍元整", SmartConversions.toRmbUppercase("1005"))
        assertEquals("壹亿元整", SmartConversions.toRmbUppercase("100000000"))

        assertEquals(listOf("伍佰元整"), SmartConversions.forComposing("500rmb", now = fixedNow))
        assertEquals(listOf("壹仟贰佰叁拾肆元伍角"), SmartConversions.forBeforeCursor("合计 1234.5rmb", now = fixedNow))
    }

    @Test
    fun `converts units and hex or binary numbers cleanly`() {
        assertTrue("62.14 mi" in SmartConversions.forComposing("100km", now = fixedNow))
        assertTrue("96.56 km/h" in SmartConversions.forComposing("60mph", now = fixedNow))
        assertTrue("62.14 mph" in SmartConversions.forComposing("100km/h", now = fixedNow))
        assertTrue("1.8 m" in SmartConversions.forComposing("180cm", now = fixedNow))
        assertTrue("99.5 ℉" in SmartConversions.forComposing("37.5c", now = fixedNow))
        assertTrue("37.8 ℃" in SmartConversions.forComposing("100f", now = fixedNow))
        assertTrue("255" in SmartConversions.forComposing("0xff", now = fixedNow))
        assertTrue("42" in SmartConversions.forComposing("0b101010", now = fixedNow))
        assertEquals(listOf("0xFF"), SmartConversions.forComposing("255hex", now = fixedNow))
        assertEquals(listOf("0b101010"), SmartConversions.forComposing("42bin", now = fixedNow))
        assertTrue("1.8 m" in SmartConversions.forBeforeCursor("身高 180cm=", now = fixedNow))
    }

    @Test
    fun `FormulaCalc previewAnywhere works on QWERTY and ignores dates or hyphenated phones`() {
        assertEquals("384", FormulaCalc.previewAnywhere("128*3="))
        assertEquals("=20", FormulaCalc.previewAnywhere("200*10%"))
        assertEquals("384", FormulaCalc.previewAnywhere("128*3=", requireExplicitEquals = true))
        assertNull(FormulaCalc.previewAnywhere("128*3", requireExplicitEquals = true))
        // 普通日期与带横线手机号在未敲等号时不误弹计算结果
        assertNull(FormulaCalc.previewAnywhere("2026-12-25"))
        assertNull(FormulaCalc.previewAnywhere("138-1234-5678"))
        // 明确敲了等号时照常求值
        assertEquals("1989", FormulaCalc.previewAnywhere("2026-12-25="))
    }
}
