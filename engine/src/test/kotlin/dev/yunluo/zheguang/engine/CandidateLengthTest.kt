// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import kotlin.test.Test
import kotlin.test.assertEquals

class CandidateLengthTest {

    @Test
    fun fullPinyinCountsEverySyllable() {
        assertEquals(1, CandidateLength.fullPinyin("n"))
        assertEquals(1, CandidateLength.fullPinyin("ni"))
        assertEquals(1, CandidateLength.fullPinyin("sh"))
        assertEquals(1, CandidateLength.fullPinyin("zh"))
        assertEquals(2, CandidateLength.fullPinyin("nh"))
        assertEquals(2, CandidateLength.fullPinyin("nih"))
        assertEquals(2, CandidateLength.fullPinyin("niha"))
        assertEquals(2, CandidateLength.fullPinyin("nihao"))
        assertEquals(2, CandidateLength.fullPinyin("zhongg"))
        assertEquals(2, CandidateLength.fullPinyin("zhongguo"))
        assertEquals(4, CandidateLength.fullPinyin("jintiantianq"))
        assertEquals(4, CandidateLength.fullPinyin("jintiantianqi"))
        assertEquals(2, CandidateLength.fullPinyin("hmian"))
        assertEquals(2, CandidateLength.fullPinyin("hm"))
        assertEquals(3, CandidateLength.fullPinyin("nihm"))
        assertEquals(2, CandidateLength.fullPinyin("nge"))
        assertEquals(2, CandidateLength.fullPinyin("zhdao"))
        assertEquals(2, CandidateLength.fullPinyin("wsh"))
        assertEquals(3, CandidateLength.fullPinyin("wshm"))
        assertEquals(2, CandidateLength.fullPinyin("wzhon"))
    }

    @Test
    fun manualSeparatorCountsEachGroup() {
        assertEquals(2, CandidateLength.fullPinyin("w's"))
        assertEquals(2, CandidateLength.fullPinyin("j't"))
        assertEquals(2, CandidateLength.fullPinyin("ni'h"))
        assertEquals(2, CandidateLength.fullPinyin("ni'hao"))
    }

    @Test
    fun doublePinyinCountsKeyPairs() {
        assertEquals(1, CandidateLength.doublePinyin("n"))
        assertEquals(1, CandidateLength.doublePinyin("nh"))
        assertEquals(2, CandidateLength.doublePinyin("nih"))
        assertEquals(2, CandidateLength.doublePinyin("nihc"))
        assertEquals(2, CandidateLength.doublePinyin("ni'h"))
    }

    @Test
    fun doublePinyinMaxAndRangeHonorAbbrevToggle() {
        // 默认关闭双拼简拼：非完整双拼串也严格按 (keys + 1) / 2 上限裁剪
        assertEquals(2, CandidateLength.doublePinyinMax("udyx", DoublePinyinScheme.XIAOHE))
        assertEquals(2..2, CandidateLength.doublePinyinRange("udyx", DoublePinyinScheme.XIAOHE))
        assertEquals(2, CandidateLength.doublePinyinMax("utjk", DoublePinyinScheme.XIAOHE))
        assertEquals(2, CandidateLength.doublePinyinMax("udyx", DoublePinyinScheme.ZIRANMA))
        assertEquals(2, CandidateLength.doublePinyinMax("udyx", DoublePinyinScheme.MICROSOFT))

        // 开启双拼简拼：非完整双拼串放宽到按键数，完整双拼串仍保持标准上限
        assertEquals(4, CandidateLength.doublePinyinMax("udyx", DoublePinyinScheme.XIAOHE, allowDoublePinyinAbbrev = true))
        assertEquals(2..4, CandidateLength.doublePinyinRange("udyx", DoublePinyinScheme.XIAOHE, allowDoublePinyinAbbrev = true))
        assertEquals(4, CandidateLength.doublePinyinMax("utjk", DoublePinyinScheme.XIAOHE, allowDoublePinyinAbbrev = true))
        assertEquals(2, CandidateLength.doublePinyinMax("nihc", DoublePinyinScheme.XIAOHE, allowDoublePinyinAbbrev = true))
        assertEquals(2, CandidateLength.doublePinyinMax("m;tm", DoublePinyinScheme.MICROSOFT, allowDoublePinyinAbbrev = true))
    }

    @Test
    fun filterCapsCandidatesAtInputLength() {
        val candidates = listOf("你", "你好", "你们", "你好吗", "hello", "，", "A股")
        assertEquals(
            listOf("你", "hello", "，", "A股"),
            CandidateLength.filter(candidates, 1),
        )
        assertEquals(
            listOf("你", "你好", "你们", "hello", "，", "A股"),
            CandidateLength.filter(candidates, 2),
        )
        assertEquals(candidates, CandidateLength.filter(candidates, 3))
    }

    @Test
    fun filterDropsCandidatesLongerThanInput() {
        val candidates = listOf("今天天气很好", "今天天气", "今天", "进")
        assertEquals(
            listOf("今天天气", "今天", "进"),
            CandidateLength.filter(candidates, 4),
        )
        assertEquals(
            listOf("今天", "进"),
            CandidateLength.filter(candidates, 3),
        )
    }
}
