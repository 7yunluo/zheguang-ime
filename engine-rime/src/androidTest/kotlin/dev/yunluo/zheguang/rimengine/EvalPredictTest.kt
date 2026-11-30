// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yunluo.zheguang.core.ContextReorder
import dev.yunluo.zheguang.engine.BarCandidates
import java.io.File
import java.util.zip.GZIPInputStream
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 联想评测的入口：两件事一次跑完。
 *
 * 1. rime 侧录制（`PRED` 事件）：把每条探针的上一条上屏词真的提交一次，取 predictor 的预测段；
 * 2. 上文调序（`EVAL` 事件，config 为 `reorder_before` / `reorder_after`）：打目标词的码取候选，
 *    看 `ContextReorder` 在有本机词对证据时能不能把目标词往上挪。证据用 `personal_pairs.tsv.gz`
 *    这份代理词对（LCCC 训练段统计），与服务侧 `ChineseAssociation` 的口径一致。
 */
@RunWith(AndroidJUnit4::class)
class EvalPredictTest {

    @Test
    fun replay() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val cases = readCases(instrumentation)
        check(cases.isNotEmpty()) { "夹具没读到：$FIXTURE" }
        val pairs = readPairs(instrumentation, cases.mapTo(HashSet()) { it.lastWord })
        println("EVALINFO cases=${cases.size} pairs=${pairs.size}")
        val engine = RimeEngine.createOrNull(instrumentation.targetContext)
            ?: error("engine null: ${RimeEngine.lastFailure}")
        check(engine.switchSchema("zheguang_pinyin"))
        engine.setPredictionEnabled(true)
        val predicts = ArrayList<String>(cases.size)
        val reorders = ArrayList<String>(cases.size * 2)
        try {
            for (case in cases) {
                val predict = recordPrediction(engine, case)
                println(predict)
                predicts.add(predict)
                for (event in recordReorder(engine, case, pairs)) {
                    println(event)
                    reorders.add(event)
                }
            }
        } finally {
            engine.close()
        }
        writeEvents(PRED_EVENTS_FILE, predicts)
        writeEvents(REORDER_EVENTS_FILE, reorders)
    }

    /** 提交上文词一次，再取 predictor 放的预测段。 */
    private fun recordPrediction(engine: RimeEngine, case: Case): String {
        engine.reset()
        val code = case.syllables.joinToString("")
        val candidates = engine.candidates(code, CONTEXT_LIMIT)
        if (case.lastWord !in candidates) return "PRED\t${case.id}\tmiss\t-"
        engine.selectCandidate(case.lastWord, code)
        val predictions = engine.predictions()
        return "PRED\t${case.id}\tok\t" + predictions.joinToString("|").ifEmpty { "-" }
    }

    /** 打目标词的码取候选，比较调序前后目标词的名次。 */
    private fun recordReorder(engine: RimeEngine, case: Case, pairs: Map<String, Map<String, Int>>): List<String> {
        engine.reset()
        val code = case.targetSyllables.joinToString("")
        val raw = engine.candidates(code, CANDIDATE_LIMIT)
        val assembled = BarCandidates.assemble(
            raw = raw,
            input = code,
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
        )
        val before = assembled.indexOf(case.target) + 1
        val context = pairs[case.lastWord].orEmpty()
        val total = context.values.sum()
        val reordered = if (total <= 0) {
            assembled
        } else {
            ContextReorder.reorder(assembled, { word -> spellingOf(engine, word) }) { word ->
                (context[word] ?: 0).toDouble() / total
            }
        }
        val after = reordered.indexOf(case.target) + 1
        return listOf(
            "EVAL\t${case.id}\treorder_before\t${if (before == 0) -1 else before}\t-",
            "EVAL\t${case.id}\treorder_after\t${if (after == 0) -1 else after}\t-",
        )
    }

    /** 引擎给这条候选的读音，规整成小写、音节用单引号隔开；取不到返回空串。 */
    private fun spellingOf(engine: RimeEngine, word: String): String {
        val builder = StringBuilder()
        for (char in engine.spellingOf(word).lowercase()) {
            val mapped = if (char == ' ' || char == '\'') SEPARATOR else char
            if (mapped !in 'a'..'z' && mapped != SEPARATOR) continue
            if (mapped == SEPARATOR && (builder.isEmpty() || builder.last() == SEPARATOR)) continue
            builder.append(mapped)
        }
        while (builder.isNotEmpty() && builder.last() == SEPARATOR) builder.setLength(builder.length - 1)
        return builder.toString()
    }

    private fun readCases(instrumentation: android.app.Instrumentation): List<Case> {
        val text = instrumentation.context.assets.open(FIXTURE).bufferedReader().use { it.readText() }
        val cases = ArrayList<Case>()
        for (line in text.lineSequence()) {
            if (line.isBlank() || line.startsWith("#")) continue
            val fields = line.split('\t')
            if (fields.size < 7 || fields[0] == "id") continue
            val syllables = fields[3].trim().split(' ').filter { it.isNotEmpty() }
            val targetSyllables = fields[6].trim().split(' ').filter { it.isNotEmpty() }
            if (syllables.isEmpty() || targetSyllables.isEmpty()) continue
            cases.add(Case(fields[0], fields[2].trim(), syllables, fields[4].trim(), targetSyllables))
        }
        return cases
    }

    /** 只留上文词出现在探针里的那些词对，别把 20 万条整份读进测试进程。 */
    private fun readPairs(
        instrumentation: android.app.Instrumentation,
        lastWords: Set<String>,
    ): Map<String, Map<String, Int>> {
        val pairs = HashMap<String, HashMap<String, Int>>()
        // 打包时 aapt 会把 .gz 解压、去掉后缀存进 assets，所以两种名字都试，按魔数决定解不解压
        val assets = instrumentation.context.assets
        val name = if (assets.list("").orEmpty().contains(PAIRS_FIXTURE)) PAIRS_FIXTURE else PAIRS_FIXTURE_GZ
        val raw = assets.open(name).buffered()
        raw.mark(2)
        val gzipped = raw.read() == 0x1f && raw.read() == 0x8b
        raw.reset()
        val stream = if (gzipped) GZIPInputStream(raw) else raw
        stream.bufferedReader().useLines { lines ->
            for (line in lines) {
                val fields = line.split('\t')
                if (fields.size < 3) continue
                if (fields[0] !in lastWords) continue
                val count = fields[2].toIntOrNull() ?: continue
                pairs.getOrPut(fields[0]) { HashMap() }[fields[1]] = count
            }
        }
        return pairs
    }

    /** 事件落在被测应用的 filesDir 下，跑完用 `run-as` 取；再往 additional_test_output 放一份。 */
    private fun writeEvents(name: String, events: List<String>) {
        val text = events.joinToString("\n", postfix = "\n")
        val app = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "$EVENTS_DIR/$name")
        app.parentFile?.mkdirs()
        app.writeText(text)
        println("EVALINFO written=${app.absolutePath}")
        val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        val file = File(dir, name)
        file.parentFile?.mkdirs()
        file.writeText(text)
    }

    private class Case(
        val id: String,
        val lastWord: String,
        val syllables: List<String>,
        val target: String,
        val targetSyllables: List<String>,
    )

    private companion object {
        const val FIXTURE = "prediction_cases.tsv"
        const val PAIRS_FIXTURE = "personal_pairs.tsv"
        const val PAIRS_FIXTURE_GZ = "personal_pairs.tsv.gz"

        /** 录制时读多少条候选来找上文词。 */
        const val CONTEXT_LIMIT = 60

        /** 调序那一段读多少条候选，与服务层候选栏第一档一致。 */
        const val CANDIDATE_LIMIT = 32

        const val PRED_EVENTS_FILE = "predict-rime.tsv"
        const val REORDER_EVENTS_FILE = "candidates.tsv"

        /** 事件目录，`run-as` 从这里取。 */
        const val EVENTS_DIR = "eval"

        const val SEPARATOR = '\''
    }
}
