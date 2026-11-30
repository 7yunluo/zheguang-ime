// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class JapaneseLearnedTest {

    @Test
    fun `记下的词排在最前`() {
        val table = JapaneseLearned.add(emptyMap(), "kanji", "漢字")
        assertEquals(listOf("漢字"), JapaneseLearned.wordsFor(table, "kanji"))
        assertEquals(emptyList(), JapaneseLearned.wordsFor(table, "kana"))

        val other = JapaneseLearned.add(table, "kanji", "幹事")
        assertEquals(listOf("幹事", "漢字"), JapaneseLearned.wordsFor(other, "kanji"))
    }

    @Test
    fun `再记一次只是挪到最前并加一次数`() {
        var table = JapaneseLearned.add(emptyMap(), "kanji", "漢字")
        table = JapaneseLearned.add(table, "kanji", "幹事")
        table = JapaneseLearned.add(table, "kanji", "漢字")
        assertEquals(listOf("漢字", "幹事"), JapaneseLearned.wordsFor(table, "kanji"))
        assertEquals(2, table.getValue("kanji").first().count)
    }

    @Test
    fun `一个读音最多留几条`() {
        var table: Map<String, List<JapaneseLearned.Entry>> = emptyMap()
        for (index in 1..JapaneseLearned.MAX_PER_CODE + 3) {
            table = JapaneseLearned.add(table, "a", "語$index")
        }
        val words = JapaneseLearned.wordsFor(table, "a")
        assertEquals(JapaneseLearned.MAX_PER_CODE, words.size)
        assertEquals("語${JapaneseLearned.MAX_PER_CODE + 3}", words.first())
    }

    @Test
    fun `文本来回`() {
        var table = JapaneseLearned.add(emptyMap(), "kanji", "漢字")
        table = JapaneseLearned.add(table, "kana", "かな")
        val text = JapaneseLearned.encode(table)
        assertTrue(text.contains("kanji\t漢字\t1\n"), text)
        assertTrue(text.contains("kana\tかな\t1\n"), text)
        assertEquals(table, JapaneseLearned.parse(text))
    }

    @Test
    fun `坏行跳过`() {
        val table = JapaneseLearned.parse(
            """
            |kanji	漢字	3
            |没次数	語
            |
            |	空编码	1
            |kana
            |kanji	漢字	坏次数
            """.trimMargin(),
        )
        assertEquals(listOf("漢字"), JapaneseLearned.wordsFor(table, "kanji"))
        assertEquals(listOf("語"), JapaneseLearned.wordsFor(table, "没次数"))
        assertEquals(3, table.getValue("kanji").first().count)
        assertEquals(1, table.getValue("没次数").first().count)
        assertTrue(JapaneseLearned.wordsFor(table, "kana").isEmpty())
    }

    @Test
    fun `超量时按次数淘汰`() {
        val many = LinkedHashMap<String, List<JapaneseLearned.Entry>>()
        for (index in 1..JapaneseLearned.MAX_ENTRIES + 50) {
            many["code$index"] = listOf(JapaneseLearned.Entry("語$index", if (index == 1) 9 else 1))
        }
        val trimmed = JapaneseLearned.add(many, "fresh", "新しい")
        assertEquals(JapaneseLearned.MAX_ENTRIES, trimmed.values.sumOf { it.size })
        assertTrue(trimmed.containsKey("code1"), "次数高的条目应留下")
        assertTrue(trimmed.containsKey("fresh"), "刚记下的条目应留下")
    }
}
