// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yunluo.zheguang.engine.BarCandidates
import dev.yunluo.zheguang.engine.CandidateLength
import org.junit.Test
import org.junit.runner.RunWith

/** 临时排查：自定义短语（导入词库）会不会让单音节输入出长短语。 */
@RunWith(AndroidJUnit4::class)
class TempPhraseDiagTest {

    private fun engine(): RimeEngine {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = RimeEngine.createOrNull(context) ?: error("engine null: ${RimeEngine.lastFailure}")
        engine.switchSchema("zheguang_pinyin")
        return engine
    }

    private fun dump(engine: RimeEngine, tag: String) {
        for (input in listOf("w", "wo")) {
            engine.reset()
            val bar = engine.candidates(input)
            engine.reset()
            val all = engine.candidatesAll(input)
            val expected = CandidateLength.fullPinyin(input)
            val shaped = BarCandidates.assemble(bar, input, true, false, true)
            val shapedAll = BarCandidates.assemble(all, input, true, false, true)
            Log.i("DIAG", "DIAG[$tag $input] syl=$expected raw=${all.size} shapedBar=${shaped.size}${shaped.take(10)}")
            Log.i("DIAG", "DIAG[$tag $input] shapedAll=${shapedAll.size}${shapedAll.take(10)}")
            if (shaped.size != shapedAll.size) {
                Log.i("DIAG", "DIAG[$tag $input] MISMATCH bar=${shaped.take(12)} panel=${shapedAll.take(12)}")
            }
        }
    }

    @Test
    fun importedPhrasesOnSingleSyllable() {
        // 场景一：导入词库里的词组，拼音是全拼
        val full = buildString {
            append("我不知道\two bu zhi dao\t300\n")
            append("我觉得\two jue de\t300\n")
            append("我发现\two fa xian\t300\n")
            append("我们\two men\t300\n")
            append("我的\two de\t300\n")
            append("折光输入法\tzhe guang shu ru fa\t300\n")
        }
        // 场景二：拼音被截成首音节
        val short = buildString {
            append("我也不知道\two\t300\n")
            append("我觉得\two\t300\n")
            append("我发现\two\t300\n")
        }
        // 场景三：整份词库当自定义短语（词库页「导入」的极端情形）
        var engine = engine()
        dump(engine, "baseline")
        engine.setCustomPhrases(full)
        dump(engine, "fullPinyin")
        engine.setCustomPhrases(short)
        dump(engine, "shortCode")
        engine.close()

        engine = engine()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val lines = context.assets.open("rime/zheguang_pinyin.dict.yaml").bufferedReader().readLines()
        val rows = lines.dropWhile { it.trim() != "..." }.drop(1).mapNotNull { line ->
            val f = line.split('\t')
            if (f.size < 3) null else "${f[0]}\t${f[1]}\t${f[2]}"
        }
        Log.i("DIAG", "DIAG[dictRows] ${rows.size}")
        engine.setCustomPhrases(rows.joinToString("\n"))
        dump(engine, "wholeDict")
        engine.close()
    }
}
