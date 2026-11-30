// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yunluo.zheguang.engine.BarCandidates
import org.junit.Test
import org.junit.runner.RunWith

/** 临时排查：单条高词频的自定义短语会不会顶到单音节输入的第一条。 */
@RunWith(AndroidJUnit4::class)
class TempPhraseDiag3Test {

    private fun engine(): RimeEngine {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = RimeEngine.createOrNull(context) ?: error("engine null: ${RimeEngine.lastFailure}")
        engine.switchSchema("zheguang_pinyin")
        return engine
    }

    @Test
    fun singleHighCountPhrase() {
        val engine = engine()
        val text = buildString {
            append("我也不知道\two ye bu zhi dao\t900000\n")
            append("我觉得\two jue de\t900000\n")
            append("我发现\two fa xian\t900000\n")
        }
        engine.setCustomPhrases(text)
        for (input in listOf("w", "wo", "wo'", "woyebuzhidao", "wobuzhidao", "wybzd")) {
            engine.reset()
            val all = engine.candidatesAll(input)
            Log.i("DIAG", "DIAG[$input] n=${all.size} ${all.take(6)}")
        }
        val shaped = BarCandidates.assemble(engine.candidatesAll("wo"), "wo", true, false, true)
        Log.i("DIAG", "DIAG[shaped wo] ${shaped.size} ${shaped.take(8)}")
        engine.reset()
        engine.candidatesAll("wo")
        Log.i("DIAG", "DIAG[spelling] 我觉得=${engine.spellingOf("我觉得")} 我也不知道=${engine.spellingOf("我也不知道")}")
        engine.setCustomPhrases("")
        engine.close()
    }
}
