// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NineKeySyllablesTest {

    @Test
    fun syllableCodesFollowKeypad() {
        assertEquals("96", NineKeySyllables.code("wo"))
        assertEquals("64", NineKeySyllables.code("ni"))
        assertEquals("9426", NineKeySyllables.code("xiao"))
        assertEquals("94", NineKeySyllables.code("xi"))
        assertEquals("7426", NineKeySyllables.code("shan"))
        assertEquals("", NineKeySyllables.code("n1"))
    }

    @Test
    fun fixedSyllablesConsumeTheirDigits() {
        assertEquals(0, NineKeySyllables.digitCount(emptyList()))
        assertEquals(2, NineKeySyllables.digitCount(listOf(NineKeySyllables.Reading("ni", 2))))
        assertEquals(
            7,
            NineKeySyllables.digitCount(
                listOf(
                    NineKeySyllables.Reading("ni", 2),
                    NineKeySyllables.Reading("hao", 3),
                    NineKeySyllables.Reading("ma", 2),
                ),
            ),
        )
    }

    @Test
    fun restSpellingPrefersACandidateThatCoversEveryDigit() {
        val spellings = listOf("ni'hao", "ni'hao'shi'jie")
        assertEquals(
            "ni'hao'shi'jie",
            NineKeySyllables.restSpelling("64426744543", spellings),
        )
    }

    @Test
    fun restSpellingSpellsTheTailTheCandidateDidNotCover() {
        // 候选拼写只有 ni'hao 时，后面的数字自己按音节表拆出来，不能把尾巴吞掉
        assertEquals(
            "ni'hao'shi'jie",
            NineKeySyllables.restSpelling("64426744543", listOf("ni'hao")),
        )
        assertEquals("shi'jie", NineKeySyllables.spellDigits("744543"))
        // 拆不成音节时返回空串，交给调用方退回数字
        assertEquals("", NineKeySyllables.spellDigits("4426"))
    }

    @Test
    fun restSpellingShowsTheTypedPrefixOfAnUnfinishedSyllable() {
        assertEquals(
            "ni'hao'shi'j",
            NineKeySyllables.restSpelling(
                "644267445",
                listOf("ni'hao'shi'jian"),
            ),
        )
    }

    @Test
    fun restSpellingWithoutASpellingFallsBackToDigits() {
        assertEquals("64426", NineKeySyllables.restSpelling("64426", emptyList()))
        // 拼写对不上时同样退回数字，手打的分隔符跟着留下
        assertEquals("44'26", NineKeySyllables.restSpelling("44'26", listOf("ni'hao")))
    }

    @Test
    fun restSpellingSkipsAlreadyFixedSyllables() {
        assertEquals(
            "shi'jie",
            NineKeySyllables.restSpelling(
                "744543",
                listOf("ni'hao", "ni'hao'shi'jie"),
                fixedCount = 2,
            ),
        )
    }

    @Test
    fun readingsPreferWholeInputMatchBeforeShorterCuts() {
        val yuan = NineKeySyllables.readings("9826")
        assertEquals(
            listOf("xuan", "yuan", "zuan", "wu", "xu", "yu", "zu"),
            yuan.map { it.letters },
        )
        // 带后续音节时同样把能整体接出更少音节的读法排在前面
        val yuanShen = NineKeySyllables.readings("98267436")
        assertEquals(
            listOf("xuan", "yuan", "zuan", "wu", "xu", "yu", "zu"),
            yuanShen.map { it.letters },
        )
        val xiao = NineKeySyllables.readings("9426")
        assertEquals(
            listOf("xian", "xiao", "zhan", "zhao", "xia", "zha", "xi", "yi", "zi"),
            xiao.map { it.letters },
        )
        assertEquals(4, xiao.first { it.letters == "xiao" }.digits)
    }

    @Test
    fun wholeSegmentationBeatsLongerGreedyPrefixWithWorseTail() {
        // 9686649453 (wo'tong'yi'le)：wo 2+4+2+2 共 4 音节，you 3+1+2+2+2 需要 5 音节
        assertEquals(
            listOf("wo", "yo", "you", "zou"),
            NineKeySyllables.readings("9686649453").map { it.letters },
        )
        // 9426486 (xiao'guo)：xiao+guo 完整 2 音节，xiang+86 末尾带未打完的 86
        val xiaoGuo = NineKeySyllables.readings("9426486").map { it.letters }
        assertEquals(listOf("xian", "xiao", "zhan", "zhao"), xiaoGuo.take(4))
        assertTrue(xiaoGuo.indexOf("xiao") < xiaoGuo.indexOf("xiang"))
    }

    @Test
    fun everySyllableOnTheDigitsIsOffered() {
        // 434 只有 gei / hei 两个完整音节，加上短音节 ge / he；不靠候选拼写也要列全，整段匹配在前
        assertEquals(
            listOf("gei", "hei", "ge", "he"),
            NineKeySyllables.readings("434").map { it.letters },
        )
    }

    @Test
    fun syllablesWithoutAnySpellingInTheDictionaryAreNotOffered() {
        // lue / nue / ng / hm 在运行词库里一个拼法都没有（词库写的是 lve / nve），点了候选整栏会空
        assertEquals(listOf("jue", "lve", "ju", "ku", "lu", "lv"), NineKeySyllables.readings("583").map { it.letters })
        assertEquals(listOf("nve", "mu", "nu", "nv", "ou", "o"), NineKeySyllables.readings("683").map { it.letters })
        assertEquals(listOf("mi", "ni", "o"), NineKeySyllables.readings("64").map { it.letters })
    }

    @Test
    fun aSingleKeyOnlyOffersTheSyllableItCanCut() {
        // 一个键只按一下时，只有本身就是完整音节的 a 能选；b / c 还要再按一个键
        assertEquals(listOf("a"), NineKeySyllables.readings("2").map { it.letters })
        assertTrue(NineKeySyllables.readings("4").isEmpty())
        assertTrue(NineKeySyllables.readings("5").isEmpty())
        assertTrue(NineKeySyllables.readings("46").isEmpty())
    }

    @Test
    fun readingsStopAtTheTypedSeparator() {
        // 用户按分词键定下 xi|an，选择器不能给出跨过分词符的 xian
        assertEquals(
            listOf("xi", "yi", "zi"),
            NineKeySyllables.readings("94'26").map { it.letters },
        )
    }

    @Test
    fun readingsListCutsThatDecodeToTheEnd() {
        val letters = NineKeySyllables.readings("9426").map { it.letters }
        // 四位数一音节，两位数切一刀后剩下的两位还得能解成音节
        assertTrue("xiao" in letters)
        assertTrue("xi" in letters)
        assertTrue("zha" in letters)
        // 「zhuang」是六位数，放不进四位
        assertFalse("zhuang" in letters)
        // 「sh」切完剩 3 位「426」，解不出音节
        assertFalse("sh" in letters)
    }

    @Test
    fun alreadyFixedDigitsAreNotOffered() {
        val letters = NineKeySyllables.readings("26").map { it.letters }
        assertTrue("an" in letters)
        assertFalse("xiao" in letters)
    }

    @Test
    fun emptyRestHasNoReadings() {
        assertTrue(NineKeySyllables.readings("").isEmpty())
        assertTrue(NineKeySyllables.readings("4").isEmpty())
    }

    @Test
    fun halfTypedTailStillOffersCuts() {
        // 末尾 9 还没打完，整串切不出音节，只要求前缀对得上
        val letters = NineKeySyllables.readings("949").map { it.letters }
        assertTrue("xi" in letters)
    }

    @Test
    fun erasedReadingsAreNotOffered() {
        // t9 方案 erase 掉了 m / n，这两个读音点了拼不出候选
        val letters = NineKeySyllables.readings("626").map { it.letters }
        assertFalse("m" in letters)
        assertFalse("n" in letters)
        assertTrue("man" in letters)
        assertTrue("ma" in letters)
        assertTrue("nan" in letters)
    }

    @Test
    fun erasedSyllablesStayOutOfTheFallbackList() {
        // 66 既是 mo 也是 no，n 被 erase 掉，只留 mo
        val letters = NineKeySyllables.readings("66").map { it.letters }
        assertFalse("n" in letters)
        assertFalse("no" in letters)
        assertTrue("mo" in letters)
    }

    @Test
    fun fuzzyRulesOfferTheNearReadingWithItsRealLetters() {
        // 打的是 nan 的数字，开了 n/l 之后「蓝」也能在这里选
        val readings = NineKeySyllables.readings("626", fuzzy = setOf("n_l"))
        val lan = readings.firstOrNull { it.letters == "lan" } ?: error("没列出 lan：${readings.map { it.letters }}")
        assertTrue(lan.near)
        assertEquals(3, lan.digits)
        assertFalse(readings.first { it.letters == "nan" }.near)
    }

    @Test
    fun nearReadingsComeAfterTheExactOnes() {
        val readings = NineKeySyllables.readings("626", fuzzy = setOf("n_l"))
        val firstNear = readings.indexOfFirst { it.near }
        assertTrue(firstNear > 0, "打准的读音要排在近音前面：${readings.map { it.letters }}")
        assertTrue(readings.drop(firstNear).all { it.near })
        assertTrue("lan" in readings.drop(firstNear).map { it.letters })
        // 近音之间同样按整体匹配度排（3 位的 lan / lao 在 2 位的 la 前）
        val nearLetters = readings.drop(firstNear).map { it.letters }
        assertEquals(listOf("lan", "lao", "la"), nearLetters)
    }

    @Test
    fun nearReadingConsumesTheDigitsThatWereTyped() {
        // 「lan」自己的数字码是 526，但用户按的是 626（nan），所以它吃掉 3 键
        val lan = NineKeySyllables.readings("626", fuzzy = setOf("n_l"))
            .first { it.letters == "lan" }
        assertEquals(3, lan.digits)
    }

    @Test
    fun halfTypedNearSoundIsNotOffered() {
        // 近音写法的数字还没按全时先不列，免得记的键数超过已经打出来的数字
        val letters = NineKeySyllables.readings("62", fuzzy = setOf("n_l")).map { it.letters }
        assertFalse("lan" in letters)
    }

    @Test
    fun noFuzzyRulesAddNoNearReadings() {
        val readings = NineKeySyllables.readings("626", fuzzy = emptySet())
        assertTrue(readings.none { it.near })
    }
}
