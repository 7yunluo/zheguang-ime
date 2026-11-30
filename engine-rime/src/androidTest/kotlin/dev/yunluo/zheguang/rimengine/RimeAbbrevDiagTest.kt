// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yunluo.zheguang.engine.DoublePinyin
import dev.yunluo.zheguang.engine.DoublePinyinScheme
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 诊断：双拼简拼为什么出不来（`<方案>_abbrev` 那组 top1 只有 0–0.5%）。
 *
 * 对每条用例打印全拼码 / 简拼码 / 候选条数 / 前几条 / 目标名次，用 `ABBREV[` 打到 stdout。
 */
@RunWith(AndroidJUnit4::class)
class RimeAbbrevDiagTest {

    @Test
    fun flypyAbbrev() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cases = EvalFixtures.read(InstrumentationRegistry.getInstrumentation().context.assets)
        // 覆盖单音节、双音节、三四音节的各取几条
        val picked = cases.filter { it.syllables.size in 1..4 }.take(12)
        for (schema in listOf("zheguang_pinyin", "zheguang_flypy")) {
            val engine = RimeEngine.createOrNull(context) ?: error("engine null: ${RimeEngine.lastFailure}")
            check(engine.switchSchema(schema))
            try {
                for (case in picked) {
                    val full = if (schema == "zheguang_flypy") {
                        DoublePinyin.encode(case.syllables, DoublePinyinScheme.XIAOHE)
                    } else {
                        case.fullPinyin
                    }
                    val abbrev = case.syllables.joinToString("") { syllable ->
                        if (schema == "zheguang_flypy") {
                            DoublePinyin.encode(listOf(syllable), DoublePinyinScheme.XIAOHE).take(1)
                        } else {
                            syllable.take(1)
                        }
                    }
                    // 简拼按音节插分隔符：双拼里 n+h 会先被当成 nang，插 ' 才能切成两个音节
                    val separated = case.syllables.joinToString("'") { syllable ->
                        if (schema == "zheguang_flypy") {
                            DoublePinyin.encode(listOf(syllable), DoublePinyinScheme.XIAOHE).take(1)
                        } else {
                            syllable.take(1)
                        }
                    }
                    val fullList = engine.candidates(full)
                    engine.reset()
                    val abbrevList = engine.candidates(abbrev)
                    engine.reset()
                    val separatedList = engine.candidates(separated)
                    println(
                        "ABBREV[$schema ${case.id} ${case.text}] full=$full(${fullList.size}," +
                            "rank=${EvalFixtures.rankOf(fullList, case.text)}) " +
                            "abbrev=$abbrev(${abbrevList.size}," +
                            "rank=${EvalFixtures.rankOf(abbrevList, case.text)}) " +
                            "sep=$separated(${separatedList.size}," +
                            "rank=${EvalFixtures.rankOf(separatedList, case.text)}) top=${separatedList.take(6)}",
                    )
                    engine.reset()
                }
            } finally {
                engine.close()
            }
        }
    }
}
