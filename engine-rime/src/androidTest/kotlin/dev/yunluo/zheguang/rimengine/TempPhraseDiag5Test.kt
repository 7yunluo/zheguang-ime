// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith

/** 临时排查：反复灌同一份大词库，看单音节输入会不会突然出长短语。 */
@RunWith(AndroidJUnit4::class)
class TempPhraseDiag5Test {

    private fun engine(): RimeEngine {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = RimeEngine.createOrNull(context) ?: error("engine null: ${RimeEngine.lastFailure}")
        engine.switchSchema("zheguang_pinyin")
        return engine
    }

    @Test
    fun repeatImport() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val lines = context.assets.open("rime/zheguang_pinyin.dict.yaml").bufferedReader().readLines()
        val rows = lines.dropWhile { it.trim() != "..." }.drop(1).mapNotNull { line ->
            val f = line.split('\t')
            if (f.size < 3) null else "${f[0]}\t${f[1]}\t${f[2]}"
        }
        val text = rows.joinToString("\n")
        repeat(4) { round ->
            val engine = engine()
            engine.setCustomPhrases(text)
            for (input in listOf("w", "wo", "ni", "shi")) {
                engine.reset()
                val all = engine.candidatesAll(input)
                val long = all.filter { it.length > 1 }
                Log.i("DIAG", "DIAG[round=$round $input] n=${all.size} long=${long.size} head=${all.take(5)}")
            }
            engine.close()
        }
    }
}
