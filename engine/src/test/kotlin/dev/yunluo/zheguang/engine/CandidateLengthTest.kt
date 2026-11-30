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
