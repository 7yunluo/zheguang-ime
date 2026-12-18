// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.CorrectionStrength
import dev.yunluo.zheguang.core.UserPriorityOrder
import dev.yunluo.zheguang.core.UserWordEntry
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SentenceRankingTest {
    @Test
    fun completionNeedsContextMatchingReadingAndClearLead() {
        val words = listOf("和错")
        fun rank(context: String, allow: Boolean, gain: Float) = CandidateReranker.rank(
            words, context, emptySet(), "he'cuo", { "he'cuo" }, dictionary,
            allowed = { allow || it != "喝错" },
        ) { _, choices ->
            assertTrue(choices.size <= 8)
            FloatArray(choices.size) { if (choices[it] == "喝错") -6f + gain else -6f }
        }
        assertEquals(listOf("喝错", "和错"), rank("咖啡会不会", true, 3f))
        assertEquals(words, rank("咖啡会不会", true, 0.2f))
        assertEquals(words, rank("咖啡会不会", false, 3f))
        assertEquals(words, rank("", true, 3f))
    }

    @Test
    fun matchingAssociationCanSupplyAnEntireMissingPhrase() {
        val words = listOf("前夕", "千禧")
        val ranked = CandidateReranker.rank(
            words, "易烊", emptySet(), "qian'xi", { "qian'xi" }, dictionary,
        ) { _, choices ->
            FloatArray(choices.size) { if (choices[it] == "千玺") -1f else -5f }
        }
        assertEquals(listOf("千玺", "前夕", "千禧"), ranked)
    }

    @Test
    fun rankingUsesOneBatchForAlternativesAndKeepsEmojiWithItsWord() {
        val words = listOf("与", "于", "雨", "🌧", "鱼", "语", "玉", "遇")
        var batches = 0
        val ranked = CandidateReranker.rank(words, "这是火星", setOf("玉"), "yu", { "yu" }) { _, choices ->
            batches++
            assertEquals(listOf("与", "于", "雨", "鱼", "语"), choices)
            floatArrayOf(-1f, -7f, -3f, -6f, -1.2f)
        }
        assertEquals(1, batches)
        assertEquals(listOf("与", "语", "雨", "🌧", "于", "鱼", "玉", "遇"), ranked)
    }

    @Test
    fun rankingKeepsPinnedWordsAndMovesOnlyMatchingReadings() {
        val words = listOf("实施", "事实", "试试", "实事", "诗史", "是")
        val reading = "shi shi"
        fun rank(pinned: Set<String>, scores: FloatArray?) = CandidateReranker.rank(
            words, "我来", pinned, reading, { if (it == "诗史") "other" else reading },
        ) { context, choices ->
            assertEquals("我来", context)
            assertEquals(listOf("实施", "事实", "试试", "实事"), choices)
            scores
        }
        val scores = floatArrayOf(-5.8f, -7.4f, -2.6f, -6f)
        assertEquals(listOf("试试", "实施", "事实", "实事", "诗史", "是"), rank(emptySet(), scores))
        assertEquals(words, rank(setOf("实施"), scores))
        val emoji = CandidateReranker.rank(
            listOf("马", "🐴", "吗"), "你好吗", emptySet(), "ma", { "ma" },
        ) { _, _ -> floatArrayOf(-5f, -1f) }
        assertEquals(listOf("吗", "马", "🐴"), emoji)
        assertEquals(words, rank(emptySet(), floatArrayOf(-3f, -2.8f, -2.6f, -2.5f)))
        assertEquals(words, rank(emptySet(), null))
        assertEquals(words, rank(emptySet(), floatArrayOf(Float.NaN, 1f, 2f, 3f)))
    }

    private val scheme = DoublePinyinScheme.XIAOHE

    private fun refine(
        first: String,
        reading: String,
        strength: CorrectionStrength = CorrectionStrength.CAREFUL,
        protected: Set<String> = emptySet(),
        blocked: Set<String> = emptySet(),
        code: String = DoublePinyin.encode(reading.split(' '), scheme),
    ) = SentenceRanking.refine(
        listOf(first, "我"), code, reading, dictionary, GuessInputKind.DOUBLE_PINYIN,
        scheme, strength, protectedWords = protected, blocked = blocked,
    )

    @Test
    fun neighborCorrectionAndOriginalRemainSelectable() {
        val original = "其实我想明廷出去玩"
        val reading = "qi shi wo xiang ming ting chu qu wan"
        val result = checkNotNull(refine(original, reading, code = "qiuiwoxlmktkiuquwj"))
        assertEquals(listOf("其实我想明天出去玩", original, "我"), result.candidates)
        assertEquals("qiuiwoxlmktmiuquwj", result.correctedCode)
        assertEquals("qi'shi'wo'xiang'ming'tian'chu'qu'wan", result.reading)
        assertNull(refine(original, reading, CorrectionStrength.NEVER))
        assertNull(refine(original, reading, protected = setOf("明廷")))
        assertNull(refine(original, reading, blocked = setOf("其实我想明天出去玩")))
        assertNull(refine(original, reading, code = "qiuiwoxlmktkiuquw"))
        assertNull(refine("明廷的历史", "ming ting de li shi"))
        assertEquals("其实我想明天出去玩一下", refine(original + "一下", reading + " yi xia")?.word)
    }

    @Test
    fun endingRespectsMeasureWordAndWorksAcrossKeyboards() {
        val reading = "zhu yao hai shi kan zi ji ba"
        val syllables = reading.split(' ')
        for (kind in listOf(GuessInputKind.FULL_PINYIN, GuessInputKind.NINE_KEY, GuessInputKind.DOUBLE_PINYIN)) {
            for (layout in DoublePinyinScheme.entries) {
                val input = when (kind) {
                    GuessInputKind.FULL_PINYIN -> UserWordCode.full(syllables)
                    GuessInputKind.NINE_KEY -> UserWordCode.nineDigits(syllables)
                    else -> DoublePinyin.encode(syllables, layout)
                }
                val result = SentenceRanking.refine(
                    listOf("主要还是看自己把"), input, reading, dictionary, kind, layout, CorrectionStrength.NEVER,
                )
                assertEquals("主要还是看自己吧", result?.word)
            }
        }
        assertNull(refine("再给我一把", "zai gei wo yi ba"))
        assertNull(refine("我来试试看", "wo lai shi shi kan"))
        assertNull(refine("我想来试试看", "wo xiang lai shi shi kan"))
    }

    @Test
    fun importedFragmentsDoNotLockTheSentence() {
        val trusted = (1..80).map { "无关词$it" }.toSet() + "李织烟"
        val protected = SentenceRanking.protectedWords("主要还是看自己把", trusted, dictionary)
        assertTrue(protected.isEmpty())
        assertEquals("主要还是看自己吧",
            refine("主要还是看自己把", "zhu yao hai shi kan zi ji ba", protected = protected)?.word)
        assertEquals(setOf("李织烟"), SentenceRanking.protectedWords("我不认识李织烟", trusted, dictionary))
        assertNull(refine("主要还是看自己把", "zhu yao hai shi kan zi ji ba", protected = setOf("自己把")))
    }

    @Test
    fun predictionCanRepairBothEndsUsingBundledDictionary() {
        val prediction = File("../engine-rime/src/main/assets/rime/zheguang_pinyin_26.dict.yaml")
            .useLines { SentenceLexicon.read(it, prediction = true) }
        val examples = listOf(
            Triple("qiuiwoxlmktkiuquwj", "起是我想明廷出去玩", "其实我想明天出去玩"),
            Triple("wolduiuikj", "我来是是看", "我来试试看"),
            Triple("woxllduiuikj", "我向来是是看", "我想来试试看"),
            Triple("vuychduikjzijiba", "主要还是看自己把", "主要还是看自己吧"),
        )
        for ((code, original, expected) in examples) {
            val proposals = SentenceGuessScorer.proposeKeyboardLattice(
                request = SentenceGuessRequest(original, code, inputKind = GuessInputKind.DOUBLE_PINYIN),
                wordsForSyllables = prediction::homophones,
                topCharsForSyllable = prediction::topChars,
                wordExists = prediction.words::contains,
                wordWeight = prediction::weightOf,
            )
            assertTrue(proposals.take(26).any { it.text == expected }, "$original → $expected: " + proposals.map { it.text })
        }
    }

    @Test
    fun oneOffFragmentDoesNotOverrideCompleteWord() {
        val weak = UserWordEntry("我来试是", "wo lai shi shi", 1)
        assertTrue(!UserPriorityOrder.canCompose(weak, manual = false))
        assertTrue(UserPriorityOrder.canCompose(weak, manual = true))
        assertTrue(UserPriorityOrder.canCompose(weak.copy(count = 3), manual = false))
        val restored = SentenceRanking.preferCompleteEnding(
            listOf(weak.word, "我来试试", "我来"), dictionary, weak.pinyin,
        ) { weak.pinyin }
        assertEquals(listOf("我来试试", weak.word, "我来"), restored)
    }

    companion object {
        private val dictionary by lazy {
            File("../engine-rime/src/main/assets/rime/zheguang_pinyin_26.dict.yaml")
                .useLines { SentenceLexicon.read(it) }
        }
    }
}
