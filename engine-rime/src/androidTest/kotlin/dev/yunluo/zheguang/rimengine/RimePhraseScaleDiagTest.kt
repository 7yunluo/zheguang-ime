// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 诊断：自定义短语表变大时，同步与候选查询各要多久。
 *
 * 结果用 `PHRASES[` 打到 stdout。
 */
@RunWith(AndroidJUnit4::class)
class RimePhraseScaleDiagTest {

    private val queries = listOf("nihao", "zhongguo", "wo", "shang", "xian")

    @Test
    fun measureSyncAndQuery() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val rows = loadRows(context)
        println("PHRASES[source] ${rows.size}")
        for (limit in listOf(0, 10_000, 50_000, rows.size)) {
            val engine = RimeEngine.createOrNull(context) ?: error("engine null: ${RimeEngine.lastFailure}")
            check(engine.switchSchema("zheguang_pinyin"))
            val baseline = measureQuery(engine)

            val text = phraseText(rows, limit)
            var start = SystemClock.elapsedRealtime()
            val changed = engine.setCustomPhrases(text)
            val syncMs = SystemClock.elapsedRealtime() - start
            val after = measureQuery(engine)

            // 多学会一个词：内容和上次只差一行，代价却是整表重建
            start = SystemClock.elapsedRealtime()
            engine.setCustomPhrases(text + "折光输入法\tzhe guang shu ru fa\t1\n")
            val learnMs = SystemClock.elapsedRealtime() - start

            println(
                "PHRASES[limit=$limit] changed=$changed sync=${syncMs}ms learn=${learnMs}ms " +
                    "query=${baseline}ms→${after}ms",
            )
            engine.close()
        }
    }

    /** 候选查询的平均耗时（引擎已就绪、组字清空后逐条取候选）。 */
    private fun measureQuery(engine: RimeEngine): Long {
        var total = 0L
        var count = 0
        repeat(3) {
            for (query in queries) {
                engine.reset()
                val start = SystemClock.elapsedRealtime()
                engine.candidates(query)
                total += SystemClock.elapsedRealtime() - start
                count++
            }
        }
        return total / count
    }

    /** 预编译的拼音词表，取 `词<TAB>拼音(空格分音节)<TAB>词频` 三列。 */
    private fun loadRows(context: android.content.Context): List<Pair<String, String>> {
        val lines = context.assets.open("rime/zheguang_pinyin.dict.yaml")
            .bufferedReader().readLines()
        val body = lines.dropWhile { it.trim() != "..." }.drop(1)
        return body.mapNotNull { line ->
            val fields = line.split('\t')
            if (fields.size < 3) return@mapNotNull null
            val word = fields[0].trim()
            val pinyin = fields[1].trim()
            if (word.isEmpty() || pinyin.isEmpty()) null else word to pinyin
        }
    }

    private fun phraseText(rows: List<Pair<String, String>>, limit: Int): String {
        val builder = StringBuilder()
        for (row in rows.take(limit)) {
            builder.append(row.first).append('\t').append(row.second).append('\t').append(1).append('\n')
        }
        return builder.toString()
    }
}
