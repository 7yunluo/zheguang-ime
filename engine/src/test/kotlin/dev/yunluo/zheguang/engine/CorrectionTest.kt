// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.KeyAction
import dev.yunluo.zheguang.core.KeyRect
import dev.yunluo.zheguang.core.KeySpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CorrectionTest {

    @Test
    fun splitsFullSyllables() {
        assertEquals(listOf("ni", "hao"), Correction.splitSyllables("nihao"))
        assertEquals(listOf("zhong", "guo"), Correction.splitSyllables("zhongguo"))
        assertTrue(Correction.splits("xian"))
    }

    @Test
    fun rejectsBrokenInput() {
        assertFalse(Correction.splits("nihap"))
        assertEquals(null, Correction.splitSyllables(""))
    }

    @Test
    fun splitsBacktrackPastLongerSyllable() {
        assertEquals(listOf("di", "er"), Correction.splitSyllables("dier"))
        assertEquals(listOf("xin", "guan"), Correction.splitSyllables("xinguan"))
        assertEquals(listOf("jian", "guan"), Correction.splitSyllables("jianguan"))
        assertEquals(listOf("wen", "guan"), Correction.splitSyllables("wenguan"))
        assertEquals(listOf("guan", "guo"), Correction.splitSyllables("guanguo"))
        assertEquals(listOf("xi", "er"), Correction.splitSyllables("xier"))
    }

    @Test
    fun splitsSingleSyllableAndLetter() {
        assertEquals(listOf("xian"), Correction.splitSyllables("xian"))
        assertEquals(listOf("a"), Correction.splitSyllables("a"))
        assertTrue(Correction.splits("xinguan"))
    }

    @Test
    fun strictSplitsRejectsOneLetterSyllables() {
        assertTrue(Correction.splits("wonm"))
        assertFalse(Correction.strictSplits("wonm"))
        assertFalse(Correction.strictSplits("hm"))
        assertFalse(Correction.strictSplits("ng"))
        assertFalse(Correction.strictSplits("nge"))
        assertFalse(Correction.strictSplits("hma"))
        assertTrue(Correction.strictSplits("nihao"))
        assertTrue(Correction.strictSplits("a"))
        assertTrue(Correction.strictSplits("wo"))
    }

    @Test
    fun adjacentKeyVariants() {
        val variants = Correction.adjacentVariants("nihap").map { it.input }
        assertTrue(variants.contains("nihao"))
    }

    @Test
    fun adjacentVariantsStayValid() {
        for (variant in Correction.adjacentVariants("woxihuan")) {
            assertTrue(Correction.splits(variant.input), variant.input)
        }
    }

    @Test
    fun mergeKeepsBaseFirstWhenBaseValid() {
        val merged = Correction.merge(
            base = listOf("你好", "拟好"),
            basePenalty = 0.0,
            variants = listOf(InputVariant("nihao", 1.0) to listOf("尼好")),
        )
        assertEquals(listOf("你好", "拟好", "尼好"), merged)
    }

    @Test
    fun mergePromotesCorrectionWhenBaseBroken() {
        val merged = Correction.merge(
            base = listOf("泥哈"),
            basePenalty = 2.4,
            variants = listOf(InputVariant("nihao", 1.8) to listOf("你好")),
        )
        assertEquals("你好", merged.first())
    }

    @Test
    fun mergeDropsDuplicates() {
        val merged = Correction.merge(
            base = listOf("你好"),
            basePenalty = 0.0,
            variants = listOf(InputVariant("nihao", 1.0) to listOf("你好", "拟好")),
        )
        assertEquals(listOf("你好", "拟好"), merged)
    }

    @Test
    fun transpositionVariantsSwapNeighbours() {
        val variants = Correction.transpositionVariants("shenem").map { it.input }
        assertTrue(variants.contains("shenme"), variants.toString())
    }

    @Test
    fun transpositionVariantsStayValid() {
        for (variant in Correction.transpositionVariants("woxihuan")) {
            assertTrue(Correction.splits(variant.input), variant.input)
        }
    }

    @Test
    fun extraVariantsDropTheExtraPress() {
        assertTrue(Correction.extraVariants("woomen").map { it.input }.contains("women"))
        assertTrue(Correction.extraVariants("zhonng").map { it.input }.contains("zhong"))
        // 音节内部误触左邻或右邻键（如 haio -> hao、zhopng -> zhong）
        assertTrue(Correction.extraVariants("haio").map { it.input }.contains("hao"))
        assertTrue(Correction.extraVariants("zhopng").map { it.input }.contains("zhong"))
    }

    @Test
    fun extraVariantsNeverDropTrailingNewInitial() {
        // 末尾正在输入下一个音节的声母时（恰好是前一字母的邻键），绝不能当成多按删掉
        assertTrue(Correction.extraVariants("shangh").none { it.input == "shang" })
        assertTrue(Correction.extraVariants("fangf").none { it.input == "fang" })
        assertTrue(Correction.extraVariants("jintianh").none { it.input == "jintian" })
    }

    @Test
    fun extraVariantsIgnoreUnlikelyLetters() {
        // r 离 n 太远，不该被当成多按的那一下
        assertTrue(Correction.extraVariants("zhonrg").map { it.input }.none { it == "zhong" })
    }

    @Test
    fun omissionVariantsFillTheMissingLetter() {
        assertTrue(Correction.omissionVariants("womn").map { it.input }.contains("women"))
        assertTrue(Correction.omissionVariants("woxihun").map { it.input }.contains("woxihuan"))
    }

    @Test
    fun omissionVariantsStayValid() {
        for (variant in Correction.omissionVariants("woxihun")) {
            assertTrue(Correction.splits(variant.input), variant.input)
        }
    }

    @Test
    fun typoVariantsFollowEnabledKinds() {
        assertTrue(Correction.typoVariants("womn", kinds = emptySet()).isEmpty())
        assertTrue(
            Correction.typoVariants("womn", kinds = setOf(TypoKind.OMISSION))
                .map { it.input }
                .contains("women"),
        )
        assertTrue(
            Correction.typoVariants("womn", kinds = setOf(TypoKind.TRANSPOSITION)).isEmpty(),
        )
    }

    @Test
    fun typoVariantsCoverAllKinds() {
        val kinds = setOf(TypoKind.NEIGHBOR, TypoKind.TRANSPOSITION, TypoKind.EXTRA, TypoKind.OMISSION)
        assertTrue(Correction.typoVariants("shenem", kinds, limit = 6).map { it.input }.contains("shenme"))
        assertTrue(Correction.typoVariants("woomen", kinds, limit = 6).map { it.input }.contains("women"))
        assertTrue(Correction.typoVariants("womn", kinds, limit = 6).map { it.input }.contains("women"))
        assertTrue(Correction.typoVariants("nihap", kinds, limit = 6).map { it.input }.contains("nihao"))
    }

    /**
     * 夹具回放：`typo_cases.tsv` 每行「打错的串 \t 种类 \t 想打的完整拼音」。
     *
     * 改纠错规则先跑这一条，缺一条就是退步。
     */
    @Test
    fun typoFixtureCases() {
        val cases = javaClass.getResourceAsStream("/typo_cases.tsv")
            ?.bufferedReader()
            ?.readLines()
            .orEmpty()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { it.split('\t') }
        assertTrue(cases.size >= 10, "夹具条数 ${cases.size}")
        for ((typed, kind, expected) in cases) {
            val variants = Correction.typoVariants(typed, setOf(TypoKind.valueOf(kind.uppercase())))
            assertTrue(
                variants.any { it.input == expected },
                "$typed（$kind）没纠出 $expected，实际 ${variants.map { it.input }}",
            )
        }
    }

    @Test
    fun repeatedLetterMarksExtraPress() {
        assertTrue(Correction.hasSuspiciousRepeat("woomen"))
        assertTrue(Correction.hasSuspiciousRepeat("shhi"))
        assertFalse(Correction.hasSuspiciousRepeat("women"))
        assertFalse(Correction.hasSuspiciousRepeat("n"))
        // 音节交界处的 nn / gg 是正常拼写
        assertFalse(Correction.hasSuspiciousRepeat("jinnian"))
        assertFalse(Correction.hasSuspiciousRepeat("zhongguo"))
        // 句尾语气词（啊/哦/嗯等）与 2 字母叠音简拼（哈哈/谢谢/试试/妈妈）不算误触
        assertFalse(Correction.hasSuspiciousRepeat("dianhuaa"))
        assertFalse(Correction.hasSuspiciousRepeat("haoo"))
        assertFalse(Correction.hasSuspiciousRepeat("meimee"))
        assertFalse(Correction.hasSuspiciousRepeat("hh"))
        assertFalse(Correction.hasSuspiciousRepeat("xx"))
        assertFalse(Correction.hasSuspiciousRepeat("mm"))
        assertFalse(Correction.hasSuspiciousRepeat("ss"))
    }

    @Test
    fun encodeNeighborsFormatsWithPipeAndPrefix() {
        assertEquals("", Correction.encodeNeighbors(emptyMap()))
        val encoded = Correction.encodeNeighbors(mapOf('b' to listOf('v', 'n'), 'a' to listOf('s', 'q')))
        assertEquals("a:sq|b:vn", encoded)
        assertEquals("~|a:sq|b:vn", Correction.encodeNeighbors(mapOf('b' to listOf('v', 'n'), 'a' to listOf('s', 'q')), unreadableOnly = true))
    }

    @Test
    fun typoVariantsSortByCredibility() {        val variants = Correction.typoVariants(
            "woomen",
            kinds = setOf(TypoKind.NEIGHBOR, TypoKind.EXTRA, TypoKind.OMISSION),
            limit = 6,
        )
        assertEquals(variants.sortedBy { it.penalty }, variants)
    }

    @Test
    fun neighborsOfUsesMeasuredGeometry() {
        val neighbors = Correction.neighborsOf(qwertyRects())
        assertEquals(26, neighbors.size)
        assertTrue(neighbors.getValue('q').containsAll(listOf('w', 'a')), neighbors.getValue('q').toString())
        assertTrue(neighbors.getValue('h').containsAll(listOf('j', 'g', 'y')), neighbors.getValue('h').toString())
        assertTrue(neighbors.values.all { it.size in 1..6 })
        assertTrue(Correction.neighborsOf(emptyList()).isEmpty())
    }

    @Test
    fun adjacentVariantsUseMeasuredGeometry() {
        val neighbors = Correction.neighborsOf(qwertyRects())
        val variants = Correction.adjacentVariants("nihap", neighbors = neighbors).map { it.input }
        assertTrue(variants.contains("nihao"))
    }

    @Test
    fun typoVariantsPreferTranspositionAndFewerSyllables() {
        val all = TypoKind.values().toSet()
        val expected = mapOf(
            "nihoa" to "nihao",
            "jintain" to "jintian",
            "shenem" to "shenme",
            "hoa" to "hao",
            "suho" to "shuo",
            "wneti" to "wenti",
            "xiexei" to "xiexie",
            "dianhau" to "dianhua",
            "haoed" to "haode",
            "kyei" to "keyi",
        )
        for ((typed, meant) in expected) {
            val top = Correction.typoVariants(typed, all).firstOrNull()?.input
            assertEquals(meant, top, "$typed 的首选纠错")
        }
    }

    @Test
    fun mapConsumedFollowsTheEdit() {
        // 切点在改动之前：原样
        assertEquals(3, Correction.mapConsumed("jintain", "jintian", 3))
        // 切点在改动之后：按长度差平移
        assertEquals(4, Correction.mapConsumed("shneme", "shenme", 4))
        assertEquals(3, Correction.mapConsumed("woomen", "women", 2))
        assertEquals(2, Correction.mapConsumed("womn", "women", 2))
        // 整串吃完
        assertEquals(6, Correction.mapConsumed("shneme", "shenme", 6))
        assertEquals(4, Correction.mapConsumed("womn", "women", 5))
        // 切在改动中间：整段改动都算吃掉
        assertEquals(4, Correction.mapConsumed("abxyef", "abyxef", 3))
        assertEquals(0, Correction.mapConsumed("wom", "women", 0))
    }

    /** 标准 26 键的键位矩形，用来当实测几何喂给 [Correction.neighborsOf]。 */
    private fun qwertyRects(): List<KeyRect> {
        val rows = listOf("qwertyuiop" to 0f, "asdfghjkl" to 0.25f, "zxcvbnm" to 0.75f)
        return rows.flatMapIndexed { row, (letters, offset) ->
            letters.mapIndexed { column, char ->
                val left = column + offset
                KeyRect(
                    spec = KeySpec(action = KeyAction.TEXT, label = char.toString(), text = char.toString()),
                    left = left,
                    top = row.toFloat(),
                    right = left + 1f,
                    bottom = row + 1f,
                )
            }
        }
    }

    @Test
    fun singleSyllableCoversHalfTypedOnes() {
        // 一个完整音节，或某个音节还没打完的前半截
        assertTrue(Correction.singleSyllable("ni"))
        assertTrue(Correction.singleSyllable("zi"))
        assertTrue(Correction.singleSyllable("zhuang"))
        assertTrue(Correction.singleSyllable("zh"))
        assertTrue(Correction.singleSyllable("zhu"))
        // 两个音节以上照常纠错
        assertFalse(Correction.singleSyllable("women"))
        assertFalse(Correction.singleSyllable("womn"))
        assertFalse(Correction.singleSyllable("jintiam"))
        // 短到装得下一个音节的错拼也算单音节，不再试邻键（其余三种照旧）
        assertTrue(Correction.singleSyllable("zhongg"))
        // 切不开时按长度判；zhung 会被切成 zhu + ng，算两个音节
        assertFalse(Correction.singleSyllable("zhung"))
        assertFalse(Correction.singleSyllable(""))
    }

    /**
     * 漏键回归夹具：`typo_omission_cases.tsv` 每行「打错的串 \t 想打的读音 \t 词频」，词频用来建排序表。
     *
     * 通用漏键（任意位置插一个字母）必须把它救回来并排进前三条。
     */
    @Test
    fun omissionFixtureCases() {
        val rows = javaClass.getResourceAsStream("/typo_omission_cases.tsv")
            ?.bufferedReader()
            ?.readLines()
            .orEmpty()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { it.split('\t') }
        assertTrue(rows.size >= 40, "夹具条数 ${rows.size}")
        val weights = CodeWeights.of(rows.map { it[1] to it[2].toInt() }.asSequence())
        val kinds = setOf(TypoKind.NEIGHBOR, TypoKind.TRANSPOSITION, TypoKind.EXTRA, TypoKind.OMISSION)
        val missed = ArrayList<String>()
        for ((typed, meant) in rows.map { it[0] to it[1] }) {
            val variants = Correction.typoVariants(
                typed, kinds, limit = 10, perKind = 6,
                weightOf = { weights.weightOf(it) },
            )
            val rank = variants.indexOfFirst { it.input == meant }
            if (rank !in 0..2) missed.add("$typed → $meant 名次 ${rank + 1} ${variants.map { it.input }}")
        }
        assertTrue(missed.isEmpty(), "漏键救不回来：\n" + missed.joinToString("\n"))
    }

    @Test
    fun omissionPrefersTheWordInDictionary() {
        // 同一个「漏一个字母」的输入，词库里有的读音要排在凑巧也读得通的前面
        val weights = CodeWeights.of(sequenceOf("women" to 474118, "woben" to 4470))
        val variants = Correction.omissionVariants("woen", limit = 6, weightOf = { weights.weightOf(it) })
        assertEquals("women", variants.first().input)
    }
}
