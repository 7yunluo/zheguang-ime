// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yunluo.zheguang.core.FuzzyPinyinRules
import dev.yunluo.zheguang.core.Syllables
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 模糊音只多给读音，打准的字不能被大范围挤下去。
 *
 * 每个音节在关/开模糊音下各打一遍，量两件事：首选变了多少个、打准的字掉出前三条的多少个。
 *
 * 引擎的 `fuzz` 只降权 log 0.5，压不住词频差大的近音词（`si` 的 `是` 542k 对 `死` 29k），
 * 所以「打准的排前面」由服务侧 `exactFirst()` 按拼写排序兜底，这条测试只当引擎侧的回归门槛：
 * 掉出前三条的比例涨上去（词库或规则改坏了）就该停下来看。
 */
@RunWith(AndroidJUnit4::class)
class FuzzyExactFirstTest {

    @Test
    fun typedReadingStaysInTopThree() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val ids = FuzzyPinyinRules.ALL.mapTo(LinkedHashSet()) { it.id }
        val syllables = Syllables.ALL.filterNot { it == "m" || it == "n" }
        val off = firstCandidates(context, emptySet(), syllables)
        val on = candidates(context, ids, syllables)
        // 把补丁清掉，别留给后面的测试和装在机器上的 App
        RimeEngine.createOrNull(context)?.close()

        val checked = syllables.filter { off[it] != null && on[it].orEmpty().isNotEmpty() }
        val lost = checked.filter { syllable ->
            val base = off.getValue(syllable)
            val rank = on[syllable].orEmpty().indexOf(base)
            rank < 0 || rank >= TOP_N
        }
        val moved = checked.count { off.getValue(it) != on.getValue(it).firstOrNull() }
        println(
            "模糊音对照：${checked.size} 个音节里首选变了 $moved 个，" +
                "打准的字掉出前 $TOP_N 的 ${lost.size} 个：${lost.take(10).map { "$it ${off[it]}" }}",
        )
        assertTrue(
            "打准的字被挤出前 $TOP_N 的太多（${lost.size}/${checked.size}）：" +
                lost.map { "$it ${off[it]}→${on[it]}" },
            lost.size * 10 <= checked.size,
        )
    }

    @Test
    fun doublePinyinFuzzyReachesCodedSpellings() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // 小鹤里 si 是「死」的键，开了 s/sh 之后「是」(ui) 也该出来
        val withFuzzy = flypyCandidates(context, setOf("sh_s"))
        val without = flypyCandidates(context, emptySet())
        RimeEngine.createOrNull(context)?.close()
        println("双拼 si 关=$without 开=$withFuzzy")
        assertTrue("关着模糊音不该用近音读法出「是」：$without", !without.contains("是"))
        assertTrue("双拼方案没吃到模糊音：$withFuzzy", withFuzzy.contains("是"))
    }

    private fun flypyCandidates(context: Context, ids: Set<String>): List<String> {
        val engine = RimeEngine.createOrNull(context, japanese = false, fuzzyIds = ids) ?: error("引擎建不起来")
        return try {
            engine.selectSchema("zheguang_flypy")
            engine.candidates("si", 10)
        } finally {
            engine.close()
        }
    }

    /** 关掉模糊音时每个音节的首选。 */
    private fun firstCandidates(
        context: Context,
        ids: Set<String>,
        syllables: List<String>,
    ): Map<String, String?> =
        candidates(context, ids, syllables).mapValues { (_, list) -> list.firstOrNull() }

    /** 某个模糊音开关下每个音节的前几条候选。 */
    private fun candidates(
        context: Context,
        ids: Set<String>,
        syllables: List<String>,
    ): Map<String, List<String>> {
        val engine = RimeEngine.createOrNull(context, japanese = false, fuzzyIds = ids) ?: error("引擎建不起来")
        return try {
            engine.selectSchema("zheguang_pinyin")
            syllables.associateWith { syllable -> engine.candidates(syllable, TOP_N) }
        } finally {
            engine.close()
        }
    }

    private companion object {
        /** 打准的字至少要在前几条里。 */
        const val TOP_N = 3
    }
}
