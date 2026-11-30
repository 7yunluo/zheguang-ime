// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yunluo.zheguang.engine.BarCandidates
import dev.yunluo.zheguang.engine.CandidateLength
import org.junit.Test
import org.junit.runner.RunWith

/** 临时排查：阈值、耗时，以及长度裁剪到底裁掉多少。 */
@RunWith(AndroidJUnit4::class)
class TempPhraseDiag2Test {

    private fun engine(): RimeEngine {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = RimeEngine.createOrNull(context) ?: error("engine null: ${RimeEngine.lastFailure}")
        engine.switchSchema("zheguang_pinyin")
        return engine
    }

    @Test
    fun thresholdAndCost() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val lines = context.assets.open("rime/zheguang_pinyin.dict.yaml").bufferedReader().readLines()
        val rows = lines.dropWhile { it.trim() != "..." }.drop(1).mapNotNull { line ->
            val f = line.split('\t')
            if (f.size < 3) null else "${f[0]}\t${f[1]}\t${f[2]}"
        }
        Log.i("DIAG", "DIAG[rows] ${rows.size}")
        val engine = engine()
        for (limit in listOf(0, 500, 2000, 8000, 30000, rows.size)) {
            engine.setCustomPhrases(rows.take(limit).joinToString("\n"))
            engine.reset()
            val bar = engine.candidates("wo")
            engine.reset()
            val all = engine.candidatesAll("wo")
            val expected = CandidateLength.fullPinyin("wo")
            val filteredBar = CandidateLength.filter(bar, expected)
            val filteredAll = CandidateLength.filter(all, expected)
            val shapedBar = BarCandidates.assemble(bar, "wo", true, false, true)
            val shapedAll = BarCandidates.assemble(all, "wo", true, false, true)
            Log.i(
                "DIAG",
                "DIAG[limit=$limit] raw=${all.size} keepBar=${filteredBar.size} keepAll=${filteredAll.size} " +
                    "bar=${shapedBar.size}${shapedBar.take(6)} panel=${shapedAll.size}${shapedAll.take(6)}",
            )
        }
        // 耗时：候选栏 32 条 vs 全量
        engine.setCustomPhrases(rows.joinToString("\n"))
        var t32 = 0L
        var tAll = 0L
        repeat(5) {
            engine.reset(); engine.candidates("wo")
            var s = SystemClock.elapsedRealtime()
            engine.candidates("wo")
            t32 += SystemClock.elapsedRealtime() - s
            engine.reset(); engine.candidates("wo")
            s = SystemClock.elapsedRealtime()
            engine.candidatesAll("wo")
            tAll += SystemClock.elapsedRealtime() - s
        }
        Log.i("DIAG", "DIAG[cost] bar32=${t32 / 5}ms all=${tAll / 5}ms")
        engine.close()
    }
}
