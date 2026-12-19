// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yunluo.zheguang.engine.BarCandidates
import dev.yunluo.zheguang.engine.CandidateGate
import dev.yunluo.zheguang.engine.CandidateReranker
import dev.yunluo.zheguang.engine.GuessInputKind
import dev.yunluo.zheguang.engine.MixedContext
import dev.yunluo.zheguang.engine.NineKeySyllables
import dev.yunluo.zheguang.engine.RerankMode
import dev.yunluo.zheguang.handwriting.SentenceGuessEngine
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 九键候选质量回放：读 `eval/fixtures/t9_cases.tsv`，逐条打分并打 `EVAL` 事件。
 *
 * 打分口径（一行一个 `EVAL<TAB>id<TAB>stage<TAB>rank<TAB>候选|候选|…`）：
 * - `immediate_chars`：只打第一个音节时的候选里，目标首字的名次（边打边看的单字）
 * - `immediate_clauses`：整串数字的候选里，整句目标的名次（边打边看的词句）
 * - `settled_chars` / `settled_clauses`：同样两处，停一下再重取一次（停顿后重排）
 *
 * 候选走 `BarCandidates.assemble()`，和服务层同一套装配，否则量到的顺序和用户看到的不是一回事。
 */
@RunWith(AndroidJUnit4::class)
class EvalReplayTest {


    @Test
    fun replay() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val modeArg = InstrumentationRegistry.getArguments().getString("rerankMode")
        val mode = modeArg?.let { RerankMode.of(it) }
        if (mode != null && mode != RerankMode.BASELINE_RIME && mode != RerankMode.MSIME_OFF) {
            SentenceGuessEngine.warmupRanking(context)
        }
        val engine = RimeEngine.createOrNull(context) ?: error("engine null: ${RimeEngine.lastFailure}")
        check(engine.switchSchema("zheguang_t9"))
        val cases = readCases()
        println("EVALINFO cases=${cases.size} rerankMode=${mode?.id ?: "default"}")
        val events = ArrayList<String>(cases.size * 4)
        val stats = EvalStats()
        try {
            for (case in cases) emit(engine, case, mode, stats, events)
        } finally {
            engine.close()
        }
        if (mode != null) {
            println("EVALTRACE mode=${mode.id} model_calls=${stats.modelCalls} reorders=${stats.reorders} trusted_top_changed=${stats.trustedTopChanged} pinned_changed=${stats.pinnedChanged} corrected_promoted=${stats.correctedPromoted} total_ms=${stats.totalMs}")
        }
        writeEvents(events)
    }

    private fun emit(
        engine: RimeEngine,
        case: Case,
        mode: RerankMode?,
        stats: EvalStats,
        events: MutableList<String>,
    ) {
        val firstKeys = case.keys.take(case.firstSyllableDigits)
        val firstChar = case.text.take(1)

        val immediateChars = rankOf(engine, firstKeys, firstChar, CANDIDATE_LIMIT, mode, stats)
        val immediateClauses = rankOf(engine, case.keys, case.text, CANDIDATE_LIMIT, mode, stats)
        // 放宽到候选面板的条数：命中却没有进第一档，是排序问题；仍然没有，是召回问题
        val wideChars = rankOf(engine, firstKeys, firstChar, WIDE_LIMIT, mode, stats)
        val wideClauses = rankOf(engine, case.keys, case.text, WIDE_LIMIT, mode, stats)
        // 按夹具给的音节边界加分词符：命中就说明缺的是切分，而不是引擎给不出
        val segmentedClauses = rankOf(engine, case.segmentedKeys, case.text, CANDIDATE_LIMIT, mode, stats)
        // 停顿后重排：同一串输入再取一次
        SystemClock.sleep(PAUSE_MS)
        val settledChars = rankOf(engine, firstKeys, firstChar, CANDIDATE_LIMIT, mode, stats)
        val settledClauses = rankOf(engine, case.keys, case.text, CANDIDATE_LIMIT, mode, stats)

        for (stage in listOf(
            "immediate_chars" to immediateChars,
            "immediate_clauses" to immediateClauses,
            "wide_chars" to wideChars,
            "wide_clauses" to wideClauses,
            "segmented_clauses" to segmentedClauses,
            "settled_chars" to settledChars,
            "settled_clauses" to settledClauses,
        )) {
            val line = event(case.id, stage.first, stage.second)
            println(line)
            events.add(line)
        }
    }

    /** 事件也落一份文件，AGP 会把 additional_test_output 收进结果目录，门禁直接读它。 */
    private fun writeEvents(events: List<String>) {
        val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        val file = java.io.File(dir, EVENTS_FILE)
        file.parentFile?.mkdirs()
        file.writeText(events.joinToString("\n", postfix = "\n"))
        println("EVALINFO written=${file.absolutePath}")
    }

    /** 目标文本在候选里的名次（从 1 起），不在候选里返回 -1。 */
    private fun rankOf(
        engine: RimeEngine,
        keys: String,
        target: String,
        limit: Int,
        mode: RerankMode?,
        stats: EvalStats,
    ): Int {
        engine.reset()
        val raw = engine.candidates(keys, limit)
        val assembled = BarCandidates.assemble(
            raw = raw,
            input = keys,
            fullPinyin = false,
            nineDigits = true,
            chinese = true,
            // 九键按读得通拼音摆拉丁候选，也不出补全，与服务层一致
            mixed = MixedContext(pinyinValid = true),
        )
        val ordered = if (mode != null) {
            val evidences = CandidateGate.buildEvidences(
                words = assembled,
                rawInput = keys,
                inputKind = GuessInputKind.NINE_KEY,
                rawRecordOf = engine::lastCandidateRecordOf,
                spellingOf = { CandidateGate.normalizeSpelling(engine.spellingOf(it)) },
                dictionary = engine.sentenceLexicon,
            )
            val reading = evidences.firstOrNull { it.spelling.isNotEmpty() }?.spelling.orEmpty()
            val res = CandidateReranker.rankWithEvidence(
                evidences = evidences,
                context = "",
                reading = reading,
                mode = mode,
                dictionary = engine.sentenceLexicon,
                score = SentenceGuessEngine::rank,
            )
            if (res.trace.modelCalled) stats.modelCalls++
            if (res.trace.modelResult == "promoted" || res.trace.modelResult == "reordered") stats.reorders++
            if (res.trace.trustedTopChanged) stats.trustedTopChanged++
            if (res.trace.pinnedChanged) stats.pinnedChanged++
            if (res.trace.correctedPromoted) stats.correctedPromoted++
            stats.totalMs += res.trace.modelMs
            res.words
        } else {
            assembled
        }
        val index = ordered.indexOf(target)
        return if (index < 0) -1 else index + 1
    }

    private class EvalStats(
        var modelCalls: Int = 0,
        var reorders: Int = 0,
        var trustedTopChanged: Int = 0,
        var pinnedChanged: Int = 0,
        var correctedPromoted: Int = 0,
        var totalMs: Double = 0.0,
    )

    private fun event(id: String, stage: String, rank: Int): String =
        "EVAL\t$id\t$stage\t$rank\t$SHOWN"

    /** 一个夹具用例。 */
    private class Case(
        val id: String,
        val text: String,
        val keys: String,
        val segmentedKeys: String,
        val firstSyllableDigits: Int,
    )

    /** 读夹具；`firstSyllableDigits` 由第一个音节换算的数字位数得到。 */
    private fun readCases(): List<Case> {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val lines = assets.open("t9_cases.tsv").bufferedReader().use { it.readLines() }
        val cases = ArrayList<Case>(lines.size)
        for (line in lines) {
            if (line.isBlank() || line.startsWith("#")) continue
            val fields = line.split('\t')
            if (fields.size < 4 || fields[0] == "id") continue
            val syllables = fields[2].trim().split(' ').filter { it.isNotEmpty() }
            val codes = syllables.map { NineKeySyllables.code(it) }
            if (codes.any { it.isEmpty() }) continue
            cases.add(
                Case(
                    id = fields[0],
                    text = fields[1].trim(),
                    keys = fields[3].trim(),
                    segmentedKeys = codes.joinToString("'"),
                    firstSyllableDigits = codes.first().length,
                )
            )
        }
        return cases
    }

    private companion object {
        /** 与服务层第一次取候选的条数一致。 */
        const val CANDIDATE_LIMIT = 32

        /** 宽窗口请求的条数，实际被 schema 的 page_size（120）封顶，即候选面板的上限。 */
        const val WIDE_LIMIT = 300

        /** 模拟停顿的时长。 */
        const val PAUSE_MS = 400L

        /** 事件里的候选列；打全量太吵，这里只标记已量过。 */
        const val SHOWN = "-"

        /** 事件文件名，门禁脚本按这个名字收。 */
        const val EVENTS_FILE = "replay.tsv"
    }
}
