// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith

/** 临时排查：整份词库当自定义短语时，单音节输入出来的长短语到底带什么编码、哪一段进来的。 */
@RunWith(AndroidJUnit4::class)
class TempPhraseDiag4Test {

    private fun engine(): RimeEngine {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = RimeEngine.createOrNull(context) ?: error("engine null: ${RimeEngine.lastFailure}")
        engine.switchSchema("zheguang_pinyin")
        return engine
    }

    @Test
    fun whereDoLongCandidatesComeFrom() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val lines = context.assets.open("rime/zheguang_pinyin.dict.yaml").bufferedReader().readLines()
        val rows = lines.dropWhile { it.trim() != "..." }.drop(1).mapNotNull { line ->
            val f = line.split('\t')
            if (f.size < 3) null else "${f[0]}\t${f[1]}\t${f[2]}"
        }
        val engine = engine()
        for ((tag, slice) in listOf("all" to rows, "tail" to rows.drop(30000), "head30k" to rows.take(30000))) {
            engine.setCustomPhrases(slice.joinToString("\n"))
            engine.reset()
            val all = engine.candidatesAll("wo")
            val long = all.filter { it.length > 1 }
            Log.i("DIAG", "DIAG[$tag] n=${all.size} longInRaw=${long.size} head=${all.take(6)}")
            engine.reset()
            engine.candidatesAll("wo")
            val probe = all.take(3).filter { it.length > 1 }
            Log.i("DIAG", "DIAG[$tag] spelling ${probe.map { "$it=${engine.spellingOf(it)}" }}")
            // 这些长短语在它们的完整编码下是不是正常候选
            val first = probe.firstOrNull()
            if (first != null) {
                engine.reset()
                val full = engine.candidatesAll("women")
                Log.i("DIAG", "DIAG[$tag] '$first' in candidatesAll(women)=${full.contains(first)} rank=${full.indexOf(first)}")
            }
        }
        engine.setCustomPhrases("")
        engine.close()
    }
}
