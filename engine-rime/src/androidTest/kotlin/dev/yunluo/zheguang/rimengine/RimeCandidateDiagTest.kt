// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith

/** 打印各种输入的候选，排查排序问题用。 */
@RunWith(AndroidJUnit4::class)
class RimeCandidateDiagTest {

    @Test
    fun printCandidates() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = RimeEngine.createOrNull(context) ?: error("engine null")
        engine.switchSchema("zheguang_pinyin")
        val inputs = listOf(
            "n", "b", "w", "s", "zh", "sh",
            "ni", "bu", "buh", "nih", "niha", "nihao",
            "zhong", "zhongg", "zhongguo", "nh", "ns",
            "jintiantianqihenhao", "woyaochifan", "pingfangqianmi", "shenme", "renmindaihu",
        )
        for (input in inputs) {
            val list = engine.candidates(input)
            println("DIAG[$input] count=${list.size} first=${list.take(12)} mid=${list.drop(20).take(10)}")
        }
        println("== 小鹤双拼 ==")
        engine.switchSchema("zheguang_flypy")
        for ((label, input) in listOf(
            "n" to "n", "o" to "o", "l" to "l", "k" to "k", "ni" to "ni", "nh" to "nh", "nihao" to "nihc",
            "zhongguo" to "vsgo", "buh" to "buh", "niha" to "nihx",
        )) {
            println("DIAG2[$label] first=${engine.candidates(input).take(12)}")
        }
        engine.switchSchema("zheguang_pinyin")
        println("DIAG done")
    }
}
