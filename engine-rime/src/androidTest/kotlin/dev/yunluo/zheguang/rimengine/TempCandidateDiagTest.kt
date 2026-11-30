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

/** 临时排查：单音节输入到底出了什么候选，联想又是什么。 */
@RunWith(AndroidJUnit4::class)
class TempCandidateDiagTest {

    private fun engine(): RimeEngine {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = RimeEngine.createOrNull(context) ?: error("engine null: ${RimeEngine.lastFailure}")
        engine.switchSchema("zheguang_pinyin")
        return engine
    }

    @Test
    fun singleSyllable() {
        val engine = engine()
        for (input in listOf("w", "wo", "wo'", "n", "niha", "woa")) {
            val bar = engine.candidates(input)
            val all = engine.candidatesAll(input)
            val expected = CandidateLength.fullPinyin(input)
            val shapedBar = BarCandidates.assemble(bar, input, true, false, true)
            val shapedAll = BarCandidates.assemble(all, input, true, false, true)
            Log.i("DIAG", "DIAG[$input] syllables=$expected raw=${all.size} rawHead=${all.take(10)}")
            Log.i("DIAG", "DIAG[$input] bar(${bar.size})${bar.take(10)}")
            Log.i("DIAG", "DIAG[$input] shapedBar(${shapedBar.size})${shapedBar.take(10)}")
            Log.i("DIAG", "DIAG[$input] shapedAll(${shapedAll.size})${shapedAll.take(10)}")
        }
    }

    @Test
    fun predictionsAfterSingleChar() {
        val engine = engine()
        engine.setPredictionEnabled(true)
        val cands = engine.candidates("wo")
        Log.i("DIAG", "DIAG[wo-candidates] ${cands.take(12)}")
        engine.selectCandidate("我", "wo")
        val p = engine.predictions()
        Log.i("DIAG", "DIAG[predict 我] n=${p.size} $p")
        engine.clearPredictions()
        engine.candidates("zhongguo")
        engine.selectCandidate("中国", "zhongguo")
        val p2 = engine.predictions()
        Log.i("DIAG", "DIAG[predict 中国] n=${p2.size} $p2")
    }
}
