// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CandidateRerankerTest {

    private fun ev(
        text: String,
        spelling: String,
        index: Int,
        source: CandidateSource = CandidateSource.RIME_LATTICE,
        covers: Boolean = true,
        corrected: Boolean = false,
        trusted: Boolean = false,
        weight: Long = 0L,
        pinned: Boolean = false,
        learned: Boolean = false,
    ) = CandidateEvidence(
        text = text,
        spelling = spelling,
        originalIndex = index,
        source = source,
        coversWholeInput = covers,
        corrected = corrected,
        trustedDictionaryHit = trusted,
        dictionaryWeight = weight,
        userPinned = pinned,
        userLearned = learned,
        completion = false,
    )

    @Test
    fun `BASELINE_RIME 与 MSIME_OFF 跳过模型并保持原序`() {
        val list = listOf(
            ev("实施", "shi'shi", 0, CandidateSource.RIME_LATTICE),
            ev("试试", "shi'shi", 1, CandidateSource.RIME_LATTICE),
        )
        for (mode in listOf(RerankMode.BASELINE_RIME, RerankMode.MSIME_OFF)) {
            var called = false
            val res = CandidateReranker.rankWithEvidence(
                evidences = list,
                context = "我来",
                reading = "shi'shi",
                mode = mode,
                score = { _, _ -> called = true; floatArrayOf(-5f, -1f) },
            )
            assertFalse(called)
            assertEquals(listOf("实施", "试试"), res.words)
            assertEquals("skipped", res.trace.modelResult)
            assertFalse(res.trace.modelCalled)
        }
    }

    @Test
    fun `COORDINATED_V1 保护可信词典首位并允许重排后续同音项`() {
        val list = listOf(
            ev("实施", "shi'shi", 0, CandidateSource.RIME_DICTIONARY, trusted = true, weight = 24082),
            ev("事实", "shi'shi", 1, CandidateSource.RIME_DICTIONARY, trusted = true, weight = 24913),
            ev("试试", "shi'shi", 2, CandidateSource.RIME_DICTIONARY, trusted = true, weight = 9424),
        )
        val res = CandidateReranker.rankWithEvidence(
            evidences = list,
            context = "我们要尊重",
            reading = "shi'shi",
            mode = RerankMode.COORDINATED_V1,
            score = { _, choices ->
                assertEquals(listOf("实施", "事实", "试试"), choices)
                floatArrayOf(-5f, -4f, -1f)
            },
        )
        assertEquals(listOf("实施", "试试", "事实"), res.words)
        assertTrue(res.trace.trustedTop)
        assertFalse(res.trace.trustedTopChanged)
        assertEquals("reordered", res.trace.modelResult)
        assertTrue(res.trace.toTraceString().contains("rerank_kind=composition"))
        assertTrue(res.trace.toTraceString().contains("trusted_top=true"))
        assertTrue(res.trace.toTraceString().contains("model_result=reordered"))
    }

    @Test
    fun `COORDINATED_V1 在无可信精确命中时允许补词且上限不超过 2 条`() {
        val list = listOf(
            ev("和错", "he'cuo", 0, CandidateSource.RIME_LATTICE, trusted = false),
        )
        val res = CandidateReranker.rankWithEvidence(
            evidences = list,
            context = "咖啡会不会",
            reading = "he'cuo",
            mode = RerankMode.COORDINATED_V1,
            dictionary = dictionary,
            score = { _, choices ->
                assertTrue(choices.size in 2..3, "expected 1 native + <=2 completions, got $choices")
                FloatArray(choices.size) { if (choices[it] == "喝错") -2f else -6f }
            },
        )
        assertEquals("喝错", res.words.first())
        assertEquals(CandidateSource.ASSOCIATION_COMPLETION, res.evidences.first().source)
        assertTrue(res.evidences.first().completion)
        assertEquals("promoted", res.trace.modelResult)
    }

    @Test
    fun `表情与其锚词证据在换位后保持绑定`() {
        val list = listOf(
            ev("马", "ma", 0, CandidateSource.RIME_LATTICE, trusted = false),
            ev("🐴", "", 1, CandidateSource.RIME_LATTICE, covers = false),
            ev("吗", "ma", 2, CandidateSource.RIME_LATTICE, trusted = false),
        )
        val res = CandidateReranker.rankWithEvidence(
            evidences = list,
            context = "你好吗",
            reading = "ma",
            mode = RerankMode.COORDINATED_V1,
            score = { _, _ -> floatArrayOf(-5f, -1f) },
        )
        assertEquals(listOf("吗", "马", "🐴"), res.words)
        assertEquals(listOf("吗", "马", "🐴"), res.evidences.map { it.text })
    }

    @Test
    fun `同分竞争时按学习词大于词库权重大于原始下标稳定排序`() {
        // 规则 10：两个挑战者均大幅击败 slot 0 且彼此 gain 相等（distance 分别为 1 和 2，补偿 penalty=0.25）
        // pos=0, length=2, penalty=0.25:
        //   i=1 gain = (s1 - s0)*2 - 0.25
        //   i=2 gain = (s2 - s0)*2 - 0.50
        // 令 s0 = -5.0, s1 = -2.0 -> gain1 = 5.75; s2 = -1.875 -> gain2 = 5.75（差值 0 <= 1e-4f）
        val learnedWins = listOf(
            ev("实施", "shi'shi", 0, CandidateSource.RIME_LATTICE, weight = 100),
            ev("试试", "shi'shi", 1, CandidateSource.RIME_LATTICE, weight = 99999, learned = false),
            ev("事实", "shi'shi", 2, CandidateSource.USER_LEARNED, weight = 10, learned = true),
        )
        val resLearned = CandidateReranker.rankWithEvidence(
            evidences = learnedWins,
            context = "我们看",
            reading = "shi'shi",
            mode = RerankMode.COORDINATED_V1,
            score = { _, _ -> floatArrayOf(-5.0f, -2.0f, -1.875f) },
        )
        assertEquals("事实", resLearned.words.first())

        val weightWins = listOf(
            ev("实施", "shi'shi", 0, CandidateSource.RIME_LATTICE, weight = 100),
            ev("试试", "shi'shi", 1, CandidateSource.RIME_LATTICE, weight = 500),
            ev("事实", "shi'shi", 2, CandidateSource.RIME_LATTICE, weight = 9000),
        )
        val resWeight = CandidateReranker.rankWithEvidence(
            evidences = weightWins,
            context = "我们看",
            reading = "shi'shi",
            mode = RerankMode.COORDINATED_V1,
            score = { _, _ -> floatArrayOf(-5.0f, -2.0f, -1.875f) },
        )
        assertEquals("事实", resWeight.words.first())

        val indexWins = listOf(
            ev("实施", "shi'shi", 0, CandidateSource.RIME_LATTICE, weight = 100),
            ev("试试", "shi'shi", 1, CandidateSource.RIME_LATTICE, weight = 500),
            ev("事实", "shi'shi", 2, CandidateSource.RIME_LATTICE, weight = 500),
        )
        val resIndex = CandidateReranker.rankWithEvidence(
            evidences = indexWins,
            context = "我们看",
            reading = "shi'shi",
            mode = RerankMode.COORDINATED_V1,
            score = { _, _ -> floatArrayOf(-5.0f, -2.0f, -1.875f) },
        )
        assertEquals("试试", resIndex.words.first())
    }

    @Test
    fun `纠错候选在有可信精确命中时不可抢占首位`() {
        val list = listOf(
            ev("你豪", "ni'hao", 0, CandidateSource.RIME_LATTICE, trusted = false),
            ev("泥好", "ni'hao", 1, CandidateSource.RIME_CORRECTED, corrected = true, trusted = false),
            ev("你好", "ni'hao", 2, CandidateSource.RIME_DICTIONARY, trusted = true, weight = 7014),
        )
        val res = CandidateReranker.rankWithEvidence(
            evidences = list,
            context = "我来",
            reading = "ni'hao",
            mode = RerankMode.COORDINATED_V1,
            score = { _, _ -> floatArrayOf(-5f, -0.5f, -4.5f) },
        )
        assertEquals("你豪", res.words.first())
        assertFalse(res.trace.correctedPromoted)
    }

    @Test
    fun `COORDINATED_V2 硬锁唯一可信命中与受保护长词`() {
        val uniqueTrusted = listOf(
            ev("明日方舟", "ming'ri'fang'zhou", 0, CandidateSource.RIME_DICTIONARY, trusted = true, weight = 50000),
            ev("明日方周", "ming'ri'fang'zhou", 1, CandidateSource.RIME_LATTICE, trusted = false, weight = 0),
            ev("明曰方舟", "ming'ri'fang'zhou", 2, CandidateSource.RIME_LATTICE, trusted = false, weight = 0),
        )
        val res = CandidateReranker.rankWithEvidence(
            evidences = uniqueTrusted,
            context = "我很喜欢",
            reading = "ming'ri'fang'zhou",
            mode = RerankMode.COORDINATED_V2,
            score = { _, _ -> floatArrayOf(-5.0f, -0.5f, -4.0f) },
        )
        assertEquals("明日方舟", res.words.first())
        assertFalse(res.trace.trustedTopChanged)
        assertFalse(res.trace.untrustedOverTrusted)
    }

    @Test
    fun `COORDINATED_V2 放行同音词典词消歧并阻断非可信与纠错抢首位`() {
        val homophones = listOf(
            ev("事实", "shi'shi", 0, CandidateSource.RIME_DICTIONARY, trusted = true, weight = 24913),
            ev("实施", "shi'shi", 1, CandidateSource.RIME_DICTIONARY, trusted = true, weight = 24082),
            ev("试试", "shi'shi", 2, CandidateSource.RIME_DICTIONARY, trusted = true, weight = 9424),
        )
        // 2 字上下文：强语义优势克服温和词频先验，允许换首选
        val res2 = CandidateReranker.rankWithEvidence(
            evidences = homophones,
            context = "我来",
            reading = "shi'shi",
            mode = RerankMode.COORDINATED_V2,
            score = { _, _ -> floatArrayOf(-5.0f, -5.5f, -2.0f) },
        )
        assertEquals("试试", res2.words.first())
        assertTrue(res2.trace.trustedTopChanged)
        assertFalse(res2.trace.untrustedOverTrusted)

        // 1 字噪声上下文：门槛提高到 1.05 + priorPenalty，小分差不乱换首选
        // gain = (s2 - s0)*2 - 0.25*2 - ln((24923)/(9434))*0.12 = 0.70*2 - 0.50 - 0.116 = 0.784 < 1.05
        val res1 = CandidateReranker.rankWithEvidence(
            evidences = homophones,
            context = "我",
            reading = "shi'shi",
            mode = RerankMode.COORDINATED_V2,
            score = { _, _ -> floatArrayOf(-3.0f, -3.5f, -2.3f) },
        )
        assertEquals("事实", res1.words.first())
        assertFalse(res1.trace.trustedTopChanged)

        // 混入非可信词典词和纠错词：即使模型分极高也不能抢占可信首选
        val mixed = listOf(
            ev("你好", "ni'hao", 0, CandidateSource.RIME_DICTIONARY, trusted = true, weight = 7014),
            ev("你豪", "ni'hao", 1, CandidateSource.RIME_CORRECTED, corrected = true, trusted = false),
            ev("泥好", "ni'hao", 2, CandidateSource.RIME_LATTICE, trusted = false),
            ev("拟好", "ni'hao", 3, CandidateSource.RIME_DICTIONARY, trusted = true, weight = 1000),
        )
        val resMixed = CandidateReranker.rankWithEvidence(
            evidences = mixed,
            context = "今天",
            reading = "ni'hao",
            mode = RerankMode.COORDINATED_V2,
            score = { _, _ -> floatArrayOf(-4.0f, -0.5f, -0.5f, -4.5f) },
        )
        assertEquals("你好", resMixed.words.first())
        assertFalse(resMixed.trace.untrustedOverTrusted)
        assertFalse(resMixed.trace.correctedPromoted)
    }

    @Test
    fun `COORDINATED_V2 应用词频先验与学习词双向保护`() {
        // 相同模型分差 (0.65 * 2 - 0.25 = 1.05)：
        // 无学习词时高频首选 (50000 vs 100) 的先验罚分 ~0.48 会阻止翻盘
        val highFreqTop = listOf(
            ev("实施", "shi'shi", 0, CandidateSource.RIME_DICTIONARY, trusted = true, weight = 50000),
            ev("试试", "shi'shi", 1, CandidateSource.RIME_DICTIONARY, trusted = true, weight = 100),
        )
        val keepTop = CandidateReranker.rankWithEvidence(
            evidences = highFreqTop,
            context = "我们来",
            reading = "shi'shi",
            mode = RerankMode.COORDINATED_V2,
            score = { _, _ -> floatArrayOf(-4.0f, -3.35f) },
        )
        assertEquals("实施", keepTop.words.first())

        // 当挑战者同分但标为 userLearned=true 时，先验 + 0.25 学习词顺风让挑战者刚好越过阈值或保护首位
        val learnedTop = listOf(
            ev("实施", "shi'shi", 0, CandidateSource.USER_LEARNED, trusted = true, weight = 500, learned = true),
            ev("试试", "shi'shi", 1, CandidateSource.RIME_DICTIONARY, trusted = true, weight = 500),
        )
        // gain = 0.55*2 - 0.25 - 0.35 = 0.50 < 0.65 -> 首位学习词受保护
        val resLearnedTop = CandidateReranker.rankWithEvidence(
            evidences = learnedTop,
            context = "我们来",
            reading = "shi'shi",
            mode = RerankMode.COORDINATED_V2,
            score = { _, _ -> floatArrayOf(-4.0f, -3.45f) },
        )
        assertEquals("实施", resLearnedTop.words.first())

        // 对等词频下，若挑战者为 userLearned=true：gain = 0.35*2 - 0.25 + 0.25 = 0.70 > 0.65 -> 晋升！
        val learnedChal = listOf(
            ev("实施", "shi'shi", 0, CandidateSource.RIME_DICTIONARY, trusted = true, weight = 500),
            ev("试试", "shi'shi", 1, CandidateSource.USER_LEARNED, trusted = true, weight = 500, learned = true),
        )
        val resLearnedChal = CandidateReranker.rankWithEvidence(
            evidences = learnedChal,
            context = "我们来",
            reading = "shi'shi",
            mode = RerankMode.COORDINATED_V2,
            score = { _, _ -> floatArrayOf(-4.0f, -3.65f) },
        )
        assertEquals("试试", resLearnedChal.words.first())
    }

    @Test
    fun `COORDINATED_V2 在有可信词典命中时允许高置信搭配补词而拦截低分补词`() {
        val list = listOf(
            ev("前夕", "qian'xi", 0, CandidateSource.RIME_DICTIONARY, trusted = true, weight = 3533),
        )
        // 严格门槛：scores[best] >= -5.5 && (best - orig) * len > 2.8
        val promoted = CandidateReranker.rankWithEvidence(
            evidences = list,
            context = "易烊",
            reading = "qian'xi",
            mode = RerankMode.COORDINATED_V2,
            dictionary = dictionary,
            score = { _, choices ->
                assertTrue(choices.size >= 2, "expected collocation completion, got $choices")
                FloatArray(choices.size) { if (choices[it] == "千玺") -2.0f else -5.0f }
            },
        )
        assertEquals("千玺", promoted.words.first())
        assertTrue(promoted.evidences.first().completion)
        assertFalse(promoted.trace.untrustedOverTrusted)

        // 低于 -5.5 绝对分门槛 -> 不晋升
        val blocked = CandidateReranker.rankWithEvidence(
            evidences = list,
            context = "易烊",
            reading = "qian'xi",
            mode = RerankMode.COORDINATED_V2,
            dictionary = dictionary,
            score = { _, choices ->
                FloatArray(choices.size) { if (choices[it] == "千玺") -6.0f else -9.0f }
            },
        )
        assertEquals("前夕", blocked.words.first())
    }

    @Test
    fun `COORDINATED_V2 不把已前移到次选位的用户学习词顶下去`() {
        val list = listOf(
            ev("与八股", "yu'ba'gu", 0, CandidateSource.RIME_LATTICE, trusted = false, weight = 0),
            ev("鱼八股", "yu'ba'gu", 1, CandidateSource.USER_LEARNED, trusted = false, weight = 0, learned = true),
            ev("余八股", "yu'ba'gu", 2, CandidateSource.RIME_LATTICE, trusted = false, weight = 0),
        )
        val result = CandidateReranker.rankWithEvidence(
            evidences = list,
            context = "我今天看了",
            reading = "yu'ba'gu",
            mode = RerankMode.COORDINATED_V2,
            score = { _, _ -> floatArrayOf(-3.0f, -9.0f, -3.2f) },
        )
        assertEquals("与八股", result.words[0])
        assertEquals("鱼八股", result.words[1])
    }

    companion object {
        private val dictionary by lazy {
            File("../engine-rime/src/main/assets/rime/zheguang_pinyin_26.dict.yaml")
                .useLines { SentenceLexicon.read(it) }
        }
    }
}
