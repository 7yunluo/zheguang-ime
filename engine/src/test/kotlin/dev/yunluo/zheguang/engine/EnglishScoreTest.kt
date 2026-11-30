// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EnglishScoreTest {

    private val frequencies = mapOf("you" to 900, "your" to 300, "yoga" to 10, "yellow" to 100)

    private fun fuse(
        bigram: List<Pair<String, Float>> = emptyList(),
        learned: List<Pair<String, Int>> = emptyList(),
        limit: Int = EnglishScore.DEFAULT_LIMIT,
    ) = EnglishScore.fuse(
        bigram = bigram,
        learned = learned,
        frequency = { frequencies[it] ?: 0 },
        topFrequency = 900,
        limit = limit,
    )

    @Test
    fun bigramBeatsUnigramAlone() {
        // 词对分数 0.55 权重，压得住「词频更高但语料没接在这里」的词
        val ranked = fuse(bigram = listOf("your" to -1f), learned = emptyList())
        assertTrue(ranked.isNotEmpty())
        assertEquals("your", ranked.first())
    }

    @Test
    fun higherBigramProbabilityComesFirst() {
        val ranked = fuse(bigram = listOf("yoga" to -8f, "you" to -0.5f))
        assertEquals(listOf("you", "yoga"), ranked)
    }

    @Test
    fun learnedWordsJoinAndCanTakeTheLead() {
        val ranked = fuse(bigram = listOf("you" to -0.5f), learned = listOf("yellow" to 9))
        assertTrue("yellow" in ranked, "本机学到三次以上的词对应该进候选：$ranked")
    }

    @Test
    fun missingSourcesDoNotWipeTheList() {
        assertEquals(emptyList(), fuse())
        assertEquals(listOf("you"), fuse(bigram = listOf("you" to 0f)))
    }

    @Test
    fun scoresAreNormalisedIntoUnitRange() {
        assertEquals(1f, EnglishScore.bigramScore(0f), 0.001f)
        assertEquals(0f, EnglishScore.bigramScore(EnglishBigram.LOG_MIN), 0.001f)
        assertEquals(1f, EnglishScore.unigramScore(900, 900), 0.001f)
        assertEquals(0f, EnglishScore.unigramScore(0, 900), 0.001f)
        assertEquals(1f, EnglishScore.learnedScore(9), 0.001f)
        assertEquals(0f, EnglishScore.learnedScore(0), 0.001f)
    }

    @Test
    fun limitIsRespected() {
        val bigram = listOf("you" to -0.1f, "your" to -0.2f, "yoga" to -0.3f, "yellow" to -0.4f)
        assertEquals(3, fuse(bigram = bigram, limit = 3).size)
    }
}
