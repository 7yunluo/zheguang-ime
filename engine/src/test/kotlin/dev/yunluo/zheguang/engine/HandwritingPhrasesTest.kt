// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HandwritingPhrasesTest {

    private fun c(text: String, score: Float) = HandwritingCandidate(text, score)

    @Test
    fun `single segment keeps its own candidates`() {
        val phrases = HandwritingPhrases.assemble(
            listOf(listOf(c("你", 0.6f), c("泥", 0.3f))),
        )
        assertEquals(listOf("你", "泥"), phrases)
    }

    @Test
    fun `two segments combine into phrases ordered by joint score`() {
        val phrases = HandwritingPhrases.assemble(
            listOf(
                listOf(c("你", 0.6f), c("泥", 0.05f)),
                listOf(c("好", 0.8f), c("号", 0.1f)),
            ),
        )
        assertEquals("你好", phrases.first())
        assertTrue(phrases.contains("你号"))
        assertTrue(phrases.contains("泥好"))
        assertEquals(4, phrases.size)
    }

    @Test
    fun `one segment without candidates drops the whole phrase`() {
        assertTrue(
            HandwritingPhrases.assemble(
                listOf(listOf(c("你", 0.6f)), emptyList()),
            ).isEmpty(),
        )
        assertTrue(HandwritingPhrases.assemble(emptyList()).isEmpty())
    }

    @Test
    fun `phrases are capped and deduplicated`() {
        val segments = (0 until 4).map { index ->
            listOf(c("字$index", 0.5f), c("之$index", 0.4f), c("子$index", 0.3f))
        }
        val phrases = HandwritingPhrases.assemble(segments, limit = 5)
        assertEquals(5, phrases.size)
        assertEquals(phrases.distinct().size, phrases.size)
        // 四段都是首选时就是最高分那条
        assertEquals("字0字1字2字3", phrases.first())
    }

    @Test
    fun `zero score candidates do not become NaN ordering`() {
        val phrases = HandwritingPhrases.assemble(
            listOf(listOf(c("你", 0f), c("泥", 0f)), listOf(c("好", 0f))),
        )
        assertEquals(2, phrases.size)
    }

    @Test
    fun `dictionary word coherence boosts valid words over slightly higher raw characters`() {
        val phrases = HandwritingPhrases.assemble(
            listOf(
                listOf(c("申", 0.48f), c("中", 0.42f)),
                listOf(c("国", 0.80f)),
            ),
        )
        assertEquals("中国", phrases.first())
    }
}
