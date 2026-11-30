// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MixedWordCodesTest {

    private val mixed = MixedWordCodes.parseMixed(
        """
        # 词<TAB>块 块<TAB>块类型
        哆啦A梦	duo la a meng	pplp
        B站	b zhan	lp
        卡拉OK	ka la ok	ppl
        打call	da call	pl
        4S店	si s dian	plp
        """.trimIndent() + "\n",
    )

    private val english = MixedWordCodes.parseEnglish(
        """
        # 词<TAB>权重
        hello	752
        iPhone	404
        AI	476
        """.trimIndent() + "\n",
    )

    private fun entry(list: List<MixedWordCodes.Entry>, text: String): MixedWordCodes.Entry =
        list.first { it.text == text }

    @Test
    fun parsesBothFormats() {
        assertEquals(5, mixed.size)
        assertEquals(3, english.size)
        assertEquals("哆啦A梦", mixed.first().text)
        assertEquals(MixedWordCodes.MIXED_WEIGHT, mixed.first().weight)
        assertEquals(752, entry(english, "hello").weight)
    }

    @Test
    fun fullCodesJoinEveryBlock() {
        assertEquals("duolaameng", MixedWordCodes.code(entry(mixed, "哆啦A梦"), MixedWordCodes.Scheme.FULL))
        assertEquals("bzhan", MixedWordCodes.code(entry(mixed, "B站"), MixedWordCodes.Scheme.FULL))
        assertEquals("dacall", MixedWordCodes.code(entry(mixed, "打call"), MixedWordCodes.Scheme.FULL))
        assertEquals("sisdian", MixedWordCodes.code(entry(mixed, "4S店"), MixedWordCodes.Scheme.FULL))
        assertEquals("iphone", MixedWordCodes.code(entry(english, "iPhone"), MixedWordCodes.Scheme.FULL))
    }

    @Test
    fun doubleCodesEncodeOnlyPinyinBlocks() {
        assertEquals("dolaamg", MixedWordCodes.code(entry(mixed, "哆啦A梦"), MixedWordCodes.Scheme.XIAOHE))
        assertEquals("bvj", MixedWordCodes.code(entry(mixed, "B站"), MixedWordCodes.Scheme.XIAOHE))
        // 拉丁字母段原样留下，不能丢进双拼编码
        assertEquals("dacall", MixedWordCodes.code(entry(mixed, "打call"), MixedWordCodes.Scheme.XIAOHE))
        assertEquals("hello", MixedWordCodes.code(entry(english, "hello"), MixedWordCodes.Scheme.XIAOHE))
        for (scheme in listOf(
            MixedWordCodes.Scheme.XIAOHE,
            MixedWordCodes.Scheme.ZIRANMA,
            MixedWordCodes.Scheme.MICROSOFT,
        )) {
            val code = MixedWordCodes.code(entry(mixed, "卡拉OK"), scheme).orEmpty()
            assertTrue(code.startsWith("kala") && code.endsWith("ok"), "$scheme：$code")
        }
    }

    @Test
    fun nineCodesAreDigits() {
        assertEquals("29426", MixedWordCodes.code(entry(mixed, "B站"), MixedWordCodes.Scheme.NINE))
        assertEquals("43556", MixedWordCodes.code(entry(english, "hello"), MixedWordCodes.Scheme.NINE))
        assertEquals(
            "duolaameng".map { digitOf(it) }.joinToString(""),
            MixedWordCodes.code(entry(mixed, "哆啦A梦"), MixedWordCodes.Scheme.NINE),
        )
    }

    @Test
    fun nineSkipsShortEnglish() {
        // 两字母的英文词不出九键码，省得撞上中文音节
        assertNull(MixedWordCodes.code(entry(english, "AI"), MixedWordCodes.Scheme.NINE))
        assertTrue(MixedWordCodes.code(entry(english, "AI"), MixedWordCodes.Scheme.FULL) == "ai")
    }

    @Test
    fun skipsBrokenMixedLines() {
        val entries = MixedWordCodes.parseMixed(
            """
            坏行
            类型对不上	duo la	ppp
            """.trimIndent() + "\n",
        )
        assertTrue(entries.isEmpty())
    }

    @Test
    fun completionRowsUseTopWeightedWordsPerPrefix() {
        val entries = MixedWordCodes.parseEnglish(
            """
            help	781
            hello	752
            hell	735
            held	609
            helicopter	542
            """.trimIndent() + "\n",
        )
        val rows = MixedWordCodes.rows(entries, MixedWordCodes.Scheme.FULL)
        val completions = MixedWordCodes.completionRows(rows)
        // 打 hel 时只出权重最高的三条，held / helicopter 不挤占补全位
        assertEquals(
            setOf("help", "hello", "hell"),
            completions.filter { it.code == "hel" }.map { it.text }.toSet(),
        )
        // 整码行原样保留：打完整词一定有候选
        for (word in listOf("help", "hello", "hell", "held", "helicopter")) {
            assertTrue(rows.any { it.text == word && it.code == word }, word)
        }
    }

    @Test
    fun completionRowsOnlyComeFromEnglish() {
        val entries = MixedWordCodes.parseMixed("哆啦A梦\tduo la a meng\tpplp\n") +
            MixedWordCodes.parseEnglish(
                """
                duozza	899
                duozzb	898
                duozzc	897
                duozzd	896
                ok	500
                """.trimIndent() + "\n",
            )
        val rows = MixedWordCodes.rows(entries, MixedWordCodes.Scheme.FULL)
        val completions = MixedWordCodes.completionRows(rows)
        assertTrue(completions.none { it.text == "哆啦A梦" }, "混词不该有补全行")
        // 编码不到三个键的词没有补全前缀
        assertTrue(completions.none { it.text == "ok" })
        assertEquals(
            setOf("duozza", "duozzb", "duozzc"),
            completions.filter { it.code == "duoz" }.map { it.text }.toSet(),
        )
    }

    @Test
    fun completionRowsNeverDropTheWholeWord() {
        // 高频词在自己的前缀里排不进前三时，也必须还能按整码打出来
        val entries = MixedWordCodes.parseEnglish(
            """
            that	940
            thank	789
            than	771
            thanks	750
            """.trimIndent() + "\n",
        )
        val rows = MixedWordCodes.rows(entries, MixedWordCodes.Scheme.FULL)
        assertTrue(MixedWordCodes.completionRows(rows).none { it.code == "thanks" })
        assertTrue(rows.any { it.text == "thanks" && it.code == "thanks" })
    }

    private fun digitOf(char: Char): Char = when (char) {
        in 'a'..'c' -> '2'
        in 'd'..'f' -> '3'
        in 'g'..'i' -> '4'
        in 'j'..'l' -> '5'
        in 'm'..'o' -> '6'
        in 'p'..'s' -> '7'
        in 't'..'v' -> '8'
        else -> '9'
    }
}
