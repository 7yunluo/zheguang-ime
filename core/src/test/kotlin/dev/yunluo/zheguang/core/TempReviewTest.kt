// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test

class TempReviewTest {
    @Test
    fun probe() {
        val words = listOf(
            "银行", "重庆", "行业", "长大", "睡觉", "重新", "会计", "晢珖", "输入法",
            "参数", "音乐", "快乐", "银行家", "音乐家", "长大成人", "大行其道", "行家里手",
            "重重", "重要", "重庆人", "行长", "成长", "长短", "很少", "还有", "归还",
            "得到", "觉得", "睡觉了", "会计学", "会议", "会计算", "了如指掌",
        )
        for (word in words) println("PROBE $word => ${PinyinLexicon.pinyin(word)}")
    }
}
