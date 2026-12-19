// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yunluo.zheguang.core.FuzzyPinyinRules
import dev.yunluo.zheguang.engine.BarCandidates
import dev.yunluo.zheguang.engine.CandidateGate
import dev.yunluo.zheguang.engine.CandidateReranker
import dev.yunluo.zheguang.engine.Correction
import dev.yunluo.zheguang.engine.DoublePinyin
import dev.yunluo.zheguang.engine.DoublePinyinScheme
import dev.yunluo.zheguang.engine.GuessInputKind
import dev.yunluo.zheguang.engine.MixedContext
import dev.yunluo.zheguang.engine.RerankMode
import dev.yunluo.zheguang.handwriting.SentenceGuessEngine
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 26 键候选质量回放：同一份夹具，四个方案各跑一遍。
 *
 * 事件分组：每个方案三组 `<方案>_chars` / `<方案>_clauses` / `<方案>_abbrev`
 * （单字、整句、只打首字母的简拼）。候选走 `BarCandidates.assemble()`，与服务层同一套装配。
 */
@RunWith(AndroidJUnit4::class)
class EvalReplayPinyinTest {

    /** 回放用的模糊音规则：传 `-e fuzzy 1` 时开全套，和服务层生产口径一致。 */
    private fun evalFuzzyIds(): Set<String> =
        if (InstrumentationRegistry.getArguments().getString("fuzzy") == "1") {
            FuzzyPinyinRules.ALL.mapTo(LinkedHashSet()) { it.id }
        } else {
            emptySet()
        }

    @Test
    fun replay() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val modeArg = InstrumentationRegistry.getArguments().getString("rerankMode")
        val mode = modeArg?.let { RerankMode.of(it) }
        if (mode != null && mode != RerankMode.BASELINE_RIME && mode != RerankMode.MSIME_OFF) {
            SentenceGuessEngine.warmupRanking(context)
        }
        val cases = EvalFixtures.read(InstrumentationRegistry.getInstrumentation().context.assets)
        val events = ArrayList<String>(cases.size * 4)
        val stats = EvalStats()
        for (schema in SCHEMAS) {
            val engine = RimeEngine.createOrNull(context, fuzzyIds = evalFuzzyIds())
                ?: error("engine null: ${RimeEngine.lastFailure}")
            check(engine.switchSchema(schema.first))
            try {
                for (case in cases) emit(engine, schema.second, case, mode, stats, events)
            } finally {
                engine.close()
            }
        }
        if (mode != null) {
            println("EVALTRACE mode=${mode.id} model_calls=${stats.modelCalls} reorders=${stats.reorders} trusted_top_changed=${stats.trustedTopChanged} pinned_changed=${stats.pinnedChanged} corrected_promoted=${stats.correctedPromoted} total_ms=${stats.totalMs}")
        }
        writeEvents(events)
    }

    private fun emit(
        engine: RimeEngine,
        prefix: String,
        case: EvalFixtures.Case,
        mode: RerankMode?,
        stats: EvalStats,
        events: MutableList<String>,
    ) {
        val scheme = SCHEME_BY_PREFIX[prefix]
        val code = encode(case.syllables, scheme)
        val firstCode = encode(listOf(case.syllables.first()), scheme)
        val abbrev = case.syllables.joinToString("") { encode(listOf(it), scheme).take(1) }
        val chars = rankOf(engine, firstCode, prefix, case.text.take(1), mode, stats)
        val clauses = rankOf(engine, code, prefix, case.text, mode, stats)
        val abbreviated = rankOf(engine, abbrev, prefix, case.text, mode, stats)
        for (stage in listOf(
            "${prefix}_chars" to chars,
            "${prefix}_clauses" to clauses,
            "${prefix}_abbrev" to abbreviated,
        )) {
            val line = EvalFixtures.event(case.id, stage.first, stage.second)
            println(line)
            events.add(line)
        }
    }

    /** 音节到该方案的编码；全拼直接用字母。 */
    private fun encode(syllables: List<String>, scheme: DoublePinyinScheme?): String =
        if (scheme == null) syllables.joinToString("") else DoublePinyin.encode(syllables, scheme)

    private fun rankOf(
        engine: RimeEngine,
        code: String,
        prefix: String,
        target: String,
        mode: RerankMode?,
        stats: EvalStats,
    ): Int {
        engine.reset()
        val scheme = SCHEME_BY_PREFIX[prefix]
        val raw = engine.candidates(code, CANDIDATE_LIMIT)
        val assembled = BarCandidates.assemble(
            raw = raw,
            input = code,
            // 双拼按两键一音节数（服务层 fullPinyinInput() 对 FULL/NINE 才是 true）
            fullPinyin = scheme == null,
            nineDigits = false,
            chinese = true,
            mixed = mixedContext(code, prefix),
        )
        val ordered = if (mode != null) {
            val evidences = CandidateGate.buildEvidences(
                words = assembled,
                rawInput = code,
                inputKind = if (scheme == null) GuessInputKind.FULL_PINYIN else GuessInputKind.DOUBLE_PINYIN,
                doublePinyinScheme = scheme ?: DoublePinyinScheme.XIAOHE,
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
        return EvalFixtures.rankOf(ordered, target)
    }

    private class EvalStats(
        var modelCalls: Int = 0,
        var reorders: Int = 0,
        var trustedTopChanged: Int = 0,
        var pinnedChanged: Int = 0,
        var correctedPromoted: Int = 0,
        var totalMs: Double = 0.0,
    )

    /** 服务层同样的摆放参数：输入能不能读成拼音。 */
    private fun mixedContext(code: String, prefix: String): MixedContext {
        val scheme = SCHEME_BY_PREFIX[prefix]
        val valid = if (scheme == null) {
            Correction.strictSplits(code)
        } else {
            DoublePinyin.decode(code, scheme, limit = 1).any { !it.partial }
        }
        return MixedContext(valid)
    }

    /** 事件也落一份文件，AGP 会把 additional_test_output 收进结果目录。 */
    private fun writeEvents(events: List<String>) {
        val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        val file = java.io.File(dir, EVENTS_FILE)
        file.parentFile?.mkdirs()
        file.writeText(events.joinToString("\n", postfix = "\n"))
        println("EVALINFO written=${file.absolutePath}")
    }

    private companion object {
        const val FLYPY = "flypy"

        /** 与服务层候选栏第一档一致。 */
        const val CANDIDATE_LIMIT = 32

        const val EVENTS_FILE = "replay-pinyin.tsv"

        /** 方案 id 与事件前缀。 */
        val SCHEMAS = listOf(
            "zheguang_pinyin" to "pinyin",
            "zheguang_flypy" to FLYPY,
            "zheguang_ziranma" to "ziranma",
            "zheguang_microsoft" to "microsoft",
        )

        /** 事件前缀到双拼方案；全拼为 null。 */
        val SCHEME_BY_PREFIX = mapOf(
            "pinyin" to null,
            FLYPY to DoublePinyinScheme.XIAOHE,
            "ziranma" to DoublePinyinScheme.ZIRANMA,
            "microsoft" to DoublePinyinScheme.MICROSOFT,
        )
    }
}
