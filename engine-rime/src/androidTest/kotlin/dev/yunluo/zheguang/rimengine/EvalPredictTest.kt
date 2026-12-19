// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yunluo.zheguang.engine.BarCandidates
import dev.yunluo.zheguang.engine.CandidateGate
import dev.yunluo.zheguang.engine.CandidateReranker
import dev.yunluo.zheguang.engine.GuessInputKind
import dev.yunluo.zheguang.engine.RerankMode
import dev.yunluo.zheguang.handwriting.SentenceGuessEngine
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 联想评测的入口：两件事一次跑完。
 *
 * 1. rime 侧录制（`PRED` 事件）：把每条探针的上一条上屏词真的提交一次，取 predictor 的预测段；
 * 2. 上文调序（`EVAL` 事件，config 为 `reorder_before` / `reorder_after`）：打目标词的码取候选，
 *    比较内置重排模型结合前词打分前后的目标词名次。
 */
@RunWith(AndroidJUnit4::class)
class EvalPredictTest {

    @Test
    fun replay() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val modeArg = InstrumentationRegistry.getArguments().getString("rerankMode")
        val mode = modeArg?.let { RerankMode.of(it) } ?: RerankMode.CURRENT_MSIME
        val cases = readCases(instrumentation)
        check(cases.isNotEmpty()) { "夹具没读到：$FIXTURE" }
        if (mode != RerankMode.BASELINE_RIME && mode != RerankMode.MSIME_OFF) {
            SentenceGuessEngine.warmupRanking(instrumentation.targetContext)
        }
        println("EVALINFO cases=${cases.size} rerankMode=${mode.id}")
        val engine = RimeEngine.createOrNull(instrumentation.targetContext)
            ?: error("engine null: ${RimeEngine.lastFailure}")
        check(engine.switchSchema("zheguang_pinyin"))
        engine.setPredictionEnabled(true)
        val predicts = ArrayList<String>(cases.size)
        val reorders = ArrayList<String>(cases.size * 2)
        val stats = EvalStats()
        try {
            for (case in cases) {
                val predict = recordPrediction(engine, case)
                println(predict)
                predicts.add(predict)
                for (event in recordReorder(engine, case, mode, modeArg != null, stats)) {
                    println(event)
                    reorders.add(event)
                }
            }
        } finally {
            engine.close()
        }
        println("EVALTRACE mode=${mode.id} model_calls=${stats.modelCalls} reorders=${stats.reorders} trusted_top_changed=${stats.trustedTopChanged} pinned_changed=${stats.pinnedChanged} corrected_promoted=${stats.correctedPromoted} total_ms=${stats.totalMs}")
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
    private fun recordReorder(
        engine: RimeEngine,
        case: Case,
        mode: RerankMode,
        useEvidencePath: Boolean,
        stats: EvalStats,
    ): List<String> {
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
        val reading = assembled.firstOrNull()?.let { spellingOf(engine, it) }.orEmpty()
        val reordered = if (useEvidencePath) {
            val evidences = CandidateGate.buildEvidences(
                words = assembled,
                rawInput = code,
                inputKind = GuessInputKind.FULL_PINYIN,
                rawRecordOf = engine::lastCandidateRecordOf,
                spellingOf = { spellingOf(engine, it) },
                dictionary = engine.sentenceLexicon,
            )
            val result = CandidateReranker.rankWithEvidence(
                evidences = evidences,
                context = case.lastWord,
                reading = reading,
                mode = mode,
                dictionary = engine.sentenceLexicon,
                score = SentenceGuessEngine::rank,
            )
            if (result.trace.modelCalled) stats.modelCalls++
            if (result.trace.modelResult == "promoted" || result.trace.modelResult == "reordered") {
                stats.reorders++
            }
            if (result.trace.trustedTopChanged) stats.trustedTopChanged++
            if (result.trace.pinnedChanged) stats.pinnedChanged++
            if (result.trace.correctedPromoted) stats.correctedPromoted++
            stats.totalMs += result.trace.modelMs
            result.words
        } else {
            CandidateReranker.rank(
                assembled, case.lastWord, emptySet(), reading, { spellingOf(engine, it) },
                dictionary = engine.sentenceLexicon, score = SentenceGuessEngine::rank,
            )
        }
        val after = reordered.indexOf(case.target) + 1
        return listOf(
            "EVAL\t${case.id}\treorder_before\t${if (before == 0) -1 else before}\t-",
            "EVAL\t${case.id}\treorder_after\t${if (after == 0) -1 else after}\t-",
        )
    }

    private class EvalStats(
        var modelCalls: Int = 0,
        var reorders: Int = 0,
        var trustedTopChanged: Int = 0,
        var pinnedChanged: Int = 0,
        var correctedPromoted: Int = 0,
        var totalMs: Double = 0.0,
    )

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
