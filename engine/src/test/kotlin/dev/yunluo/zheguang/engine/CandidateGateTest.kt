// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.BertVocab
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CandidateGateTest {

    @Test
    fun `coversWholeInput 精确覆盖全拼、三大双拼和九键`() {
        // 全拼完整与前缀
        assertTrue(CandidateGate.coversWholeInput("你好", "ni hao", "nihao", GuessInputKind.FULL_PINYIN))
        assertTrue(CandidateGate.coversWholeInput("你好", "ni'hao", "ni'hao", GuessInputKind.FULL_PINYIN))
        assertFalse(CandidateGate.coversWholeInput("你", "ni", "nihao", GuessInputKind.FULL_PINYIN))
        assertFalse(CandidateGate.coversWholeInput("你好吗", "ni hao ma", "nihao", GuessInputKind.FULL_PINYIN))
        assertFalse(CandidateGate.coversWholeInput("你好", "ni", "nihao", GuessInputKind.FULL_PINYIN))

        // 小鹤双拼
        assertTrue(
            CandidateGate.coversWholeInput(
                "你好", "ni hao", "nihc", GuessInputKind.DOUBLE_PINYIN, DoublePinyinScheme.XIAOHE,
            ),
        )
        assertFalse(
            CandidateGate.coversWholeInput(
                "你", "ni", "nihc", GuessInputKind.DOUBLE_PINYIN, DoublePinyinScheme.XIAOHE,
            ),
        )

        // 自然码双拼
        val zrmCode = DoublePinyin.encode(listOf("ming", "tian"), DoublePinyinScheme.ZIRANMA)
        assertTrue(
            CandidateGate.coversWholeInput(
                "明天", "ming tian", zrmCode, GuessInputKind.DOUBLE_PINYIN, DoublePinyinScheme.ZIRANMA,
            ),
        )

        // 微软双拼（含分号 ; 表示 ing）
        val msCode = DoublePinyin.encode(listOf("ming", "tian"), DoublePinyinScheme.MICROSOFT)
        assertTrue(msCode.contains(';'))
        assertTrue(
            CandidateGate.coversWholeInput(
                "明天", "ming tian", msCode, GuessInputKind.DOUBLE_PINYIN, DoublePinyinScheme.MICROSOFT,
            ),
        )
        assertFalse(
            CandidateGate.coversWholeInput(
                "明", "ming", msCode, GuessInputKind.DOUBLE_PINYIN, DoublePinyinScheme.MICROSOFT,
            ),
        )

        // 九键
        assertTrue(CandidateGate.coversWholeInput("你好", "ni hao", "64426", GuessInputKind.NINE_KEY))
        assertFalse(CandidateGate.coversWholeInput("你", "ni", "64426", GuessInputKind.NINE_KEY))

        // 纠错后编码长度变化：consumedKeys 精确匹配 raw 长度则算完整覆盖
        assertTrue(
            CandidateGate.coversWholeInput(
                candidateText = "你好",
                spelling = "ni hao",
                rawInput = "nihaoo",
                inputKind = GuessInputKind.FULL_PINYIN,
                corrected = true,
                correctedConsumedKeys = 6,
            ),
        )
        assertFalse(
            CandidateGate.coversWholeInput(
                candidateText = "你",
                spelling = "ni",
                rawInput = "nihaoo",
                inputKind = GuessInputKind.FULL_PINYIN,
                corrected = true,
                correctedConsumedKeys = 2,
            ),
        )
    }

    @Test
    fun `isTrustedDictionaryHit 拒绝纠错、前缀与补词`() {
        assertTrue(CandidateGate.isTrustedDictionaryHit("实施", true, false, false, true, 100))
        assertFalse(CandidateGate.isTrustedDictionaryHit("实施", false, false, false, true, 100))
        assertFalse(CandidateGate.isTrustedDictionaryHit("实施", true, true, false, true, 100))
        assertFalse(CandidateGate.isTrustedDictionaryHit("实施", true, false, true, true, 100))
        assertFalse(CandidateGate.isTrustedDictionaryHit("实施", true, false, false, false, 0))
    }

    @Test
    fun `BMP 词表外字符被显式拒绝`() {
        val inVocab: (Char) -> Boolean = { it != '囧' }
        assertFalse(CandidateGate.isEligibleText("囧", inVocab = inVocab))
        assertTrue(CandidateGate.isEligibleText("与", inVocab = inVocab))

        val oovTop = listOf(
            CandidateEvidence("囧", "jiong", 0, CandidateSource.RIME_LATTICE, true, false, false, 0L, false, false, false),
            CandidateEvidence("迥", "jiong", 1, CandidateSource.RIME_LATTICE, true, false, false, 0L, false, false, false),
        )
        val topDecision = CandidateGate.shouldRerank(oovTop, "他很", "jiong", inVocab = inVocab)
        assertFalse(topDecision.shouldCallModel)
        assertEquals("top_ineligible", topDecision.reason)

        val oovSecondary = listOf(
            CandidateEvidence("迥", "jiong", 0, CandidateSource.RIME_LATTICE, true, false, false, 0L, false, false, false),
            CandidateEvidence("囧", "jiong", 1, CandidateSource.RIME_LATTICE, true, false, false, 0L, false, false, false),
            CandidateEvidence("炯", "jiong", 2, CandidateSource.RIME_LATTICE, true, false, false, 0L, false, false, false),
        )
        val secDecision = CandidateGate.shouldRerank(oovSecondary, "眼神", "jiong", inVocab = inVocab)
        assertTrue(secDecision.shouldCallModel)
        assertEquals(listOf(0, 2), secDecision.eligibleIndices)
    }

    @Test
    fun `跨平台共享门控夹具全部符合预期`() {
        val fixture = File("../eval/fixtures/candidate_gate_cases.tsv")
        assertTrue(fixture.isFile, "Missing fixture: ${fixture.absolutePath}")
        var checked = 0
        for (line in fixture.readLines(Charsets.UTF_8)) {
            if (line.isBlank() || line.startsWith("#") || line.startsWith("id\t")) continue
            val fields = line.split('\t')
            assertTrue(fields.size >= 10, "Invalid fixture line: $line")
            val id = fields[0]
            val context = fields[1]
            val reading = fields[2]
            val evidences = parseEvidences(fields[3])
            val scoresSpec = fields[4]
            val expectCalled = fields[5].toBoolean()
            val expectLockTop = fields[6].toBoolean()
            val expectAllowComp = fields[7].toBoolean()
            val expectOrder = fields[8].split('|')
            val expectResult = fields[9]

            val inVocab: (Char) -> Boolean = { BertVocab.isCommonHan(it) }
            val decision = CandidateGate.shouldRerank(
                evidences = evidences,
                context = context,
                expectedReading = reading,
                protectedWords = setOf("我的地址"),
                inVocab = inVocab,
            )
            assertEquals(expectLockTop, decision.lockTopSlot, "$id lockTopSlot")
            assertEquals(expectAllowComp, decision.allowCompletions, "$id allowCompletions")

            var called = false
            val res = CandidateReranker.rankWithEvidence(
                evidences = evidences,
                context = context,
                reading = reading,
                mode = RerankMode.COORDINATED_V1,
                dictionary = null,
                protectedWords = setOf("我的地址"),
                inVocab = inVocab,
                score = { _, batch ->
                    called = true
                    when (scoresSpec) {
                        "null" -> null
                        "mismatch" -> FloatArray(batch.size + 1) { -1f }
                        "nan" -> FloatArray(batch.size) { Float.NaN }
                        "" -> error("$id should not call model")
                        else -> scoresSpec.split(',').map { it.toFloat() }.toFloatArray()
                    }
                },
            )
            assertEquals(expectCalled, called, "$id modelCalled")
            assertEquals(expectCalled, res.trace.modelCalled, "$id trace.modelCalled")
            assertEquals(expectOrder, res.words, "$id order")
            assertEquals(expectResult, res.trace.modelResult, "$id result")
            checked++
        }
        assertTrue(checked >= 15, "Expected >= 15 gate cases, got $checked")
    }

    private fun parseEvidences(spec: String): List<CandidateEvidence> =
        spec.split('|').mapIndexed { idx, entry ->
            val p = entry.split(',')
            val source = when (p[2]) {
                "rime_dictionary" -> CandidateSource.RIME_DICTIONARY
                "rime_lattice" -> CandidateSource.RIME_LATTICE
                "rime_corrected" -> CandidateSource.RIME_CORRECTED
                "user_pinned" -> CandidateSource.USER_PINNED
                "user_learned" -> CandidateSource.USER_LEARNED
                "quick_phrase" -> CandidateSource.QUICK_PHRASE
                "association_completion" -> CandidateSource.ASSOCIATION_COMPLETION
                else -> CandidateSource.RIME_LATTICE
            }
            CandidateEvidence(
                text = p[0],
                spelling = p[1],
                originalIndex = idx,
                source = source,
                coversWholeInput = p[3] == "1",
                corrected = p[4] == "1",
                trustedDictionaryHit = p[5] == "1",
                dictionaryWeight = p[6].toLong(),
                userPinned = p[7] == "1",
                userLearned = p[8] == "1",
                completion = source == CandidateSource.ASSOCIATION_COMPLETION,
            )
        }
}
