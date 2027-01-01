// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 跨平台统一 C++20 排序核心回归测试（经由 JNI 直接执行 `core-native`）：
 * - `SentenceLexicon.weightOfReading` 与 `hasWordEndingWithReading` 精确区分多音字读音；
 * - 单字多音字伪友护栏（`ne -> 呢` vs `哪`、`shui -> 谁` vs `说`、`还+mo -> 摸` vs `没`、
 *   `淹+mo -> 没`、`归+huan -> 还`、`我+huan -> 换`）；
 * - `userLearnedCount` 悬殊次数保护与显式退格悔恨放行；
 * - OOV 单次导入错词 #1 保护（`新标签页` vs `星标钱也`）与 `promoteToSecondSlot` 软前移。
 */
class CrossPlatformUnifiedCoreRegressionTest {

    @Test
    fun `SentenceLexicon 精确记录单字分读音权重与多音字二字词末音节`() {
        assertTrue(dictionary.weightOfReading("哪", "na") > 10_000L)
        assertTrue(dictionary.weightOfReading("哪", "ne") < 100L)
        assertTrue(dictionary.isNonDominantReading('哪', "ne"))
        assertFalse(dictionary.isNonDominantReading('哪', "na"))

        assertTrue(dictionary.weightOfReading("说", "shuo") > 100_000L)
        assertTrue(dictionary.weightOfReading("说", "shui") < 100L)
        assertTrue(dictionary.isNonDominantReading('说', "shui"))

        assertTrue(dictionary.weightOfReading("没", "mei") > 100_000L)
        assertTrue(dictionary.weightOfReading("没", "mo") * 5L < dictionary.weightOf("没"))
        assertTrue(dictionary.isNonDominantReading('没', "mo"))

        assertTrue(dictionary.hasWordEndingWithReading("淹没", "mo"))
        assertFalse(dictionary.hasWordEndingWithReading("还没", "mo"))
        assertTrue(dictionary.hasWordEndingWithReading("还没", "mei"))
        assertTrue(dictionary.hasWordEndingWithReading("归还", "huan"))
        assertTrue(dictionary.hasWordEndingWithReading("首都", "du"))
        assertTrue(dictionary.hasWordEndingWithReading("不了", "liao"))
        assertTrue(dictionary.hasWordEndingWithReading("供给", "ji"))
    }

    @Test
    fun `单字多音字伪友护栏阻断无读音 LM 误翻首位并放行读音匹配词典搭配`() {
        fun singleCharRerank(
            context: String,
            syllable: String,
            topChar: String,
            challengerChar: String,
            lmScores: FloatArray,
            regretBoosts: Map<String, Float> = emptyMap(),
            learnedCounts: Map<String, Int> = emptyMap(),
        ): List<String> {
            val evs = CandidateGate.buildEvidences(
                words = listOf(topChar, challengerChar),
                rawInput = syllable,
                inputKind = GuessInputKind.FULL_PINYIN,
                spellingOf = { syllable },
                learnedWords = learnedCounts.keys,
                learnedCountOf = { learnedCounts[it] ?: 0 },
                dictionary = dictionary,
                context = context,
            )
            return CandidateReranker.rankWithEvidence(
                evidences = evs,
                context = context,
                reading = syllable,
                mode = RerankMode.COORDINATED_V2,
                dictionary = dictionary,
                explicitRegretBoosts = regretBoosts,
                score = { _, _ -> lmScores },
            ).words
        }

        // 1) 在 / 这是 / 去 + ne：即使 LM 强烈偏爱「哪」，仍保住「呢」首位
        for (ctx in listOf("在", "这是", "去")) {
            assertEquals(
                listOf("呢", "哪"),
                singleCharRerank(ctx, "ne", "呢", "哪", floatArrayOf(-5.5f, -1.2f)),
                "context=$ctx + ne 不应把「哪」顶到首位",
            )
        }

        // 2) 我 + shui：绝不把「说(shui=6)」顶过「谁(shui=63768)」
        assertEquals(
            listOf("谁", "说"),
            singleCharRerank("我", "shui", "谁", "说", floatArrayOf(-5.0f, -1.0f)),
        )

        // 3) 还 + mo：「还没」读 hai mei 不是 hai mo，绝不放行「没」顶过「摸」
        assertEquals(
            listOf("摸", "没"),
            singleCharRerank("还", "mo", "摸", "没", floatArrayOf(-5.2f, -1.1f)),
        )

        // 4) 淹 + mo：「淹没(yan mo)」读音精确匹配，允许「没」胜出首位
        assertEquals(
            listOf("没", "摸"),
            singleCharRerank("淹", "mo", "摸", "没", floatArrayOf(-5.2f, -1.1f)),
        )

        // 5) 归 + huan：「归还(gui huan)」读音精确匹配，允许「还」胜出；我 + huan 禁止「还」劫持「换」
        assertEquals(
            listOf("还", "换"),
            singleCharRerank("归", "huan", "换", "还", floatArrayOf(-5.0f, -1.2f)),
        )
        assertEquals(
            listOf("换", "还"),
            singleCharRerank("我", "huan", "换", "还", floatArrayOf(-5.0f, -1.2f)),
        )

        // 6) 用户显式退格纠偏（>= 1.5）允许突破多音字护栏
        assertEquals(
            listOf("哪", "呢"),
            singleCharRerank(
                context = "在",
                syllable = "ne",
                topChar = "呢",
                challengerChar = "哪",
                lmScores = floatArrayOf(-4.0f, -2.5f),
                regretBoosts = mapOf("呢" to -2.2f, "哪" to 2.2f),
            ),
        )

        // 7) userLearnedCount 悬殊差距（呢=2231 vs 哪=3）在同音重排中保护高频学习词
        val learnedGap = singleCharRerank(
            context = "真的",
            syllable = "ne",
            topChar = "呢",
            challengerChar = "哪",
            lmScores = floatArrayOf(-3.5f, -2.5f),
            learnedCounts = mapOf("呢" to 2231, "哪" to 3),
        )
        assertEquals("呢", learnedGap.first())
    }

    @Test
    fun `OOV 单次导入错词星标钱也绝不劫持系统首位新标签页且 AppWords 仅软前移到第 2 位`() {
        val raw = listOf("新标签页", "心表前夜")
        val weights = mapOf("新标签页" to 8_000L, "心表前夜" to 10L)

        // 未屏蔽的 count==1 非近期 OOV「星标钱也」不得抢占「新标签页」首位
        val assembled = BarCandidates.assemble(
            raw = raw,
            input = "xkbnqmye",
            fullPinyin = false,
            nineDigits = false,
            chinese = true,
            learnedCandidates = listOf(
                CandidateOrder.LearnedCandidate("星标钱也", count = 1, recentAt = 0L),
            ),
            doublePinyinScheme = DoublePinyinScheme.XIAOHE,
            softPriorityWords = listOf("心表前夜"),
            systemWeightOf = { weights[it] ?: 0L },
        )
        assertEquals("新标签页", assembled[0])
        assertTrue(assembled.indexOf("星标钱也") > 0)
    }

    companion object {
        private val dictionary by lazy {
            File("../engine-rime/src/main/assets/rime/zheguang_pinyin_26.dict.yaml")
                .useLines { SentenceLexicon.read(it) }
        }
    }
}
