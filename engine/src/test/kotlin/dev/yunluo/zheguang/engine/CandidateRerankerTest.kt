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

    @Test
    fun `COORDINATED_V2 沉降明显不通顺的整句碎片到前缀词之后并保留合理次选与表情绑定`() {
        val list = listOf(
            ev("想和人贴贴", "xiang'he'ren'tie'tie", 0, CandidateSource.RIME_LATTICE),
            ev("想喝人贴贴", "xiang'he'ren'tie'tie", 1, CandidateSource.RIME_LATTICE),
            ev("祥和人贴贴", "xiang'he'ren'tie'tie", 2, CandidateSource.RIME_LATTICE),
            ev("相合人贴贴", "xiang'he'ren'tie'tie", 3, CandidateSource.RIME_LATTICE),
            ev("想和", "xiang'he", 4, CandidateSource.RIME_DICTIONARY, covers = false, trusted = true, weight = 1123),
            ev("祥和", "xiang'he", 5, CandidateSource.RIME_DICTIONARY, covers = false, trusted = true, weight = 1013),
            ev("想喝", "xiang'he", 6, CandidateSource.RIME_DICTIONARY, covers = false, trusted = true, weight = 439),
        )
        // 想和人贴贴=-3.6(-18.0), 想喝人贴贴=-3.85(-19.25, gap=1.25 保留), 祥和人贴贴=-5.2(-26.0, gap=8.0 沉降), 相合人贴贴=-4.9(-24.5, gap=6.5 沉降)
        val res = CandidateReranker.rankWithEvidence(
            evidences = list,
            context = "",
            reading = "xiang'he'ren'tie'tie",
            mode = RerankMode.COORDINATED_V2,
            allowZeroContextRerank = true,
            score = { _, _ -> floatArrayOf(-3.6f, -3.85f, -5.2f, -4.9f) },
        )
        assertEquals(
            listOf("想和人贴贴", "想喝人贴贴", "想和", "祥和", "想喝", "相合人贴贴", "祥和人贴贴"),
            res.words,
        )

        // 长句小幅差异（15 字 gap=4.35, avgGap=0.29 如「浮现 vs 复现」）不应被误沉降
        val longSubtle = listOf(
            ev("帮我浮现一下这个界面闪退的问题", "bang'wo'fu'xian'yi'xia'zhe'ge'jie'mian'shan'tui'de'wen'ti", 0),
            ev("帮我复现一下这个界面闪退的问题", "bang'wo'fu'xian'yi'xia'zhe'ge'jie'mian'shan'tui'de'wen'ti", 1),
            ev("帮我", "bang'wo", 2, CandidateSource.RIME_DICTIONARY, covers = false, trusted = true, weight = 5000),
        )
        val longRes = CandidateReranker.rankWithEvidence(
            evidences = longSubtle,
            context = "",
            reading = "bang'wo'fu'xian'yi'xia'zhe'ge'jie'mian'shan'tui'de'wen'ti",
            mode = RerankMode.COORDINATED_V2,
            allowZeroContextRerank = true,
            score = { _, _ -> floatArrayOf(-3.77f, -4.06f) },
        )
        assertEquals("帮我浮现一下这个界面闪退的问题", longRes.words[0])
        assertEquals("帮我复现一下这个界面闪退的问题", longRes.words[1])
    }

    @Test
    fun `COORDINATED_V2 按字均困惑度降幅放行真实长句纠错并拦截轻微误纠`() {
        // 轻微误纠（数据库连接池 -> 连接处，13 字 avgDiff=0.42 < 0.48）：拦截抢首位并沉降到前缀之后
        val falseTypo = listOf(
            ev("数据库连接池偶尔会出现卡顿", "shu'ju'ku'lian'jie'chi'ou'er'hui'chu'xian'ka'dun", 0),
            ev(
                "数据库连接处偶尔会出现卡顿",
                "shu'ju'ku'lian'jie'chu'ou'er'hui'chu'xian'ka'dun",
                1,
                CandidateSource.RIME_CORRECTED,
                corrected = true,
            ),
            ev("数据库", "shu'ju'ku", 2, CandidateSource.RIME_DICTIONARY, covers = false, trusted = true, weight = 5000),
        )
        val blocked = CandidateReranker.rankWithEvidence(
            evidences = falseTypo,
            context = "",
            reading = "shu'ju'ku'lian'jie'chi'ou'er'hui'chu'xian'ka'dun",
            mode = RerankMode.COORDINATED_V2,
            allowCrossReading = true,
            allowZeroContextRerank = true,
            score = { _, _ -> floatArrayOf(-4.14f, -3.72f) },
        )
        assertEquals("数据库连接池偶尔会出现卡顿", blocked.words[0])
        assertEquals("数据库", blocked.words[1])

        // 真实错字（谢谢你的帮足 -> 谢谢你的帮助，6 字 avgDiff=1.92 >= 0.48）：允许晋升首位
        val realTypo = listOf(
            ev("谢谢你的帮足", "xie'xie'ni'de'bang'zu", 0),
            ev(
                "谢谢你的帮助",
                "xie'xie'ni'de'bang'zhu",
                1,
                CandidateSource.RIME_CORRECTED,
                corrected = true,
            ),
            ev("谢谢你", "xie'xie'ni", 2, CandidateSource.RIME_DICTIONARY, covers = false, trusted = true, weight = 5000),
        )
        val promoted = CandidateReranker.rankWithEvidence(
            evidences = realTypo,
            context = "",
            reading = "xie'xie'ni'de'bang'zu",
            mode = RerankMode.COORDINATED_V2,
            allowCrossReading = true,
            allowZeroContextRerank = true,
            score = { _, _ -> floatArrayOf(-4.53f, -2.61f) },
        )
        assertEquals("谢谢你的帮助", promoted.words[0])
    }

    @Test
    fun `COORDINATED_V2 保护合法 A不AB 首位免遭纠错劫持与零上下文倒挂并沉降长句单字噪声`() {
        // 1) 精确读音 A不AB（凑不凑单）不被非词典纠错（都不错但）劫持，且误纠沉降到前缀后
        val cou = listOf(
            ev("凑不凑单", "cou'bu'cou'dan", 0),
            ev("都不错但", "dou'bu'cuo'dan", 1, CandidateSource.RIME_CORRECTED, corrected = true),
            ev("凑", "cou", 2, CandidateSource.RIME_DICTIONARY, covers = false, trusted = true, weight = 1000),
        )
        val couRes = CandidateReranker.rankWithEvidence(
            evidences = cou,
            context = "",
            reading = "cou'bu'cou'dan",
            mode = RerankMode.COORDINATED_V2,
            dictionary = dictionary,
            allowCrossReading = true,
            allowZeroContextRerank = true,
            score = { _, _ -> floatArrayOf(-6.16f, -4.40f) },
        )
        assertEquals("凑不凑单", couRes.words[0])
        assertEquals("凑", couRes.words[1])

        // 2) 结构精修产出的有效 A不AB（开不开始）不被零上下文 N-best 翻回「开不开是」
        val kai = listOf(
            ev("开不开始", "kai'bu'kai'shi", 0),
            ev("开不开是", "kai'bu'kai'shi", 1),
            ev("开不开", "kai'bu'kai", 2, CandidateSource.RIME_DICTIONARY, covers = false, trusted = true, weight = 1000),
        )
        val kaiRes = CandidateReranker.rankWithEvidence(
            evidences = kai,
            context = "",
            reading = "kai'bu'kai'shi",
            mode = RerankMode.COORDINATED_V2,
            dictionary = dictionary,
            allowZeroContextRerank = true,
            score = { _, _ -> floatArrayOf(-5.28f, -4.89f) },
        )
        assertEquals("开不开始", kaiRes.words[0])

        // 3) 长句单字不通顺噪声（9 字 gap=4.90, avgGap=0.54 如 一会吧文件发我一下）被沉降到前缀词之后
        val longNoise = listOf(
            ev("一会把文件发我一下", "yi'hui'ba'wen'jian'fa'wo'yi'xia", 0),
            ev("一会吧文件发我一下", "yi'hui'ba'wen'jian'fa'wo'yi'xia", 1),
            ev("一会", "yi'hui", 2, CandidateSource.RIME_DICTIONARY, covers = false, trusted = true, weight = 5000),
        )
        val longRes = CandidateReranker.rankWithEvidence(
            evidences = longNoise,
            context = "",
            reading = "yi'hui'ba'wen'jian'fa'wo'yi'xia",
            mode = RerankMode.COORDINATED_V2,
            allowZeroContextRerank = true,
            score = { _, _ -> floatArrayOf(-4.20f, -4.75f) },
        )
        assertEquals("一会把文件发我一下", longRes.words[0])
        assertEquals("一会", longRes.words[1])
    }

    @Test
    fun `COORDINATED_V2 非空上文与禁补词下仍保护合法正反问首位并沉降碰撞和残尾噪声`() {
        // 1) 非空上文 + allowCompletions=false（模拟精修句首词场景）：dictionary 仍传入，
        //    既阻止补词又不致盲 hasPolarStructure，保住「取不取消」首位并把「去不去小 / 去不去笑」沉降到前缀后
        val qu = listOf(
            ev("取不取消", "qu'bu'qu'xiao", 0),
            ev("去不去小", "qu'bu'qu'xiao", 1),
            ev("去不去笑", "qu'bu'qu'xiao", 2),
            ev("去不去", "qu'bu'qu", 3, CandidateSource.RIME_DICTIONARY, covers = false, trusted = true, weight = 383),
            ev("去", "qu", 4, CandidateSource.RIME_DICTIONARY, covers = false, trusted = true, weight = 50000),
        )
        val quRes = CandidateReranker.rankWithEvidence(
            evidences = qu,
            context = "到底",
            reading = "qu'bu'qu'xiao",
            mode = RerankMode.COORDINATED_V2,
            dictionary = dictionary,
            allowZeroContextRerank = true,
            allowCompletions = false,
            score = { _, choices ->
                assertEquals(listOf("取不取消", "去不去小", "去不去笑"), choices)
                floatArrayOf(-3.884f, -3.648f, -4.487f)
            },
        )
        assertEquals("取不取消", quRes.words[0])
        assertEquals("去不去", quRes.words[1])
        assertEquals("去", quRes.words[2])

        // 2) 非空上文：开不开始 沉降 开不开是 / 开不开时；免不免费 沉降 面部免费 / 棉布免费；
        //    希不希望 沉降 西部希望；退不退货 沉降 退步退货
        val kai = listOf(
            ev("开不开始", "kai'bu'kai'shi", 0),
            ev("开不开是", "kai'bu'kai'shi", 1),
            ev("开不开时", "kai'bu'kai'shi", 2),
            ev("开不开", "kai'bu'kai", 3, CandidateSource.RIME_DICTIONARY, covers = false, trusted = true, weight = 183),
        )
        val kaiRes = CandidateReranker.rankWithEvidence(
            evidences = kai,
            context = "到底",
            reading = "kai'bu'kai'shi",
            mode = RerankMode.COORDINATED_V2,
            dictionary = dictionary,
            allowCompletions = false,
            score = { _, _ -> floatArrayOf(-3.760f, -3.694f, -4.028f) },
        )
        assertEquals("开不开始", kaiRes.words[0])
        assertEquals("开不开", kaiRes.words[1])

        val mian = listOf(
            ev("免不免费", "mian'bu'mian'fei", 0),
            ev("面部免费", "mian'bu'mian'fei", 1),
            ev("棉布免费", "mian'bu'mian'fei", 2),
            ev("面部", "mian'bu", 3, CandidateSource.RIME_DICTIONARY, covers = false, trusted = true, weight = 2430),
        )
        val mianRes = CandidateReranker.rankWithEvidence(
            evidences = mian,
            context = "这个",
            reading = "mian'bu'mian'fei",
            mode = RerankMode.COORDINATED_V2,
            dictionary = dictionary,
            allowCompletions = false,
            score = { _, _ -> floatArrayOf(-5.820f, -5.172f, -6.686f) },
        )
        assertEquals("免不免费", mianRes.words[0])
        assertEquals("面部", mianRes.words[1])

        val tui = listOf(
            ev("退不退货", "tui'bu'tui'huo", 0),
            ev("退步退货", "tui'bu'tui'huo", 1),
            ev("腿部", "tui'bu", 2, CandidateSource.RIME_DICTIONARY, covers = false, trusted = true, weight = 1000),
        )
        val tuiRes = CandidateReranker.rankWithEvidence(
            evidences = tui,
            context = "这个",
            reading = "tui'bu'tui'huo",
            mode = RerankMode.COORDINATED_V2,
            dictionary = dictionary,
            allowCompletions = false,
            score = { _, _ -> floatArrayOf(-6.066f, -6.573f) },
        )
        assertEquals("退不退货", tuiRes.words[0])
        assertEquals("腿部", tuiRes.words[1])

        // 3) 合法例外仍放行：
        //    3a) 含同一合法正反问的长句备选（他参不参与 vs 她参不参与）在上下文下仍正常重排
        val longPolar = listOf(
            ev("我不知道他参不参与", "wo'bu'zhi'dao'ta'can'bu'can'yu", 0),
            ev("我不知道她参不参与", "wo'bu'zhi'dao'ta'can'bu'can'yu", 1),
            ev("我不知道", "wo'bu'zhi'dao", 2, CandidateSource.RIME_DICTIONARY, covers = false, trusted = true, weight = 5000),
        )
        val longPolarRes = CandidateReranker.rankWithEvidence(
            evidences = longPolar,
            context = "小红说",
            reading = "wo'bu'zhi'dao'ta'can'bu'can'yu",
            mode = RerankMode.COORDINATED_V2,
            dictionary = dictionary,
            allowCompletions = false,
            score = { _, _ -> floatArrayOf(-4.5f, -3.5f) },
        )
        assertEquals("我不知道她参不参与", longPolarRes.words[0])

        //    3b) 强显式退格纠偏（explicitRegretBoosts >= 1.5）允许翻转正反问首位，而普通环境增益 extraBoosts 不可破坏
        val ambientBlocked = CandidateReranker.rankWithEvidence(
            evidences = mian,
            context = "这个",
            reading = "mian'bu'mian'fei",
            mode = RerankMode.COORDINATED_V2,
            dictionary = dictionary,
            allowCompletions = false,
            extraBoosts = mapOf("面部免费" to 2.5f),
            score = { _, _ -> floatArrayOf(-5.820f, -5.172f, -6.686f) },
        )
        assertEquals("免不免费", ambientBlocked.words[0])

        val regretAllowed = CandidateReranker.rankWithEvidence(
            evidences = mian,
            context = "这个",
            reading = "mian'bu'mian'fei",
            mode = RerankMode.COORDINATED_V2,
            dictionary = dictionary,
            allowCompletions = false,
            explicitRegretBoosts = mapOf("面部免费" to 2.2f, "免不免费" to -2.2f),
            score = { _, _ -> floatArrayOf(-5.820f, -5.172f, -6.686f) },
        )
        assertEquals("面部免费", regretAllowed.words[0])

        // 4) allowCompletions=false 确实阻止补词调用
        val compSuppressed = CandidateReranker.rankWithEvidence(
            evidences = listOf(ev("和错", "he'cuo", 0, CandidateSource.RIME_LATTICE, trusted = false)),
            context = "咖啡会不会",
            reading = "he'cuo",
            mode = RerankMode.COORDINATED_V1,
            dictionary = dictionary,
            allowCompletions = false,
            score = { _, choices ->
                error("should not score when allowCompletions=false and only 1 native candidate: $choices")
            },
        )
        assertEquals(listOf("和错"), compSuppressed.words)
        assertFalse(compSuppressed.trace.modelCalled)

        // 5) 可能补语正反问 A不A得B 保护并沉降误用「的」的碎片
        val potential = listOf(
            ev("做不做得完", "zuo'bu'zuo'de'wan", 0),
            ev("做不做的完", "zuo'bu'zuo'de'wan", 1),
            ev("做不做", "zuo'bu'zuo", 2, CandidateSource.RIME_DICTIONARY, covers = false, trusted = true, weight = 486),
        )
        val potRes = CandidateReranker.rankWithEvidence(
            evidences = potential,
            context = "今天",
            reading = "zuo'bu'zuo'de'wan",
            mode = RerankMode.COORDINATED_V2,
            dictionary = dictionary,
            allowCompletions = false,
            score = { _, _ -> floatArrayOf(-4.2f, -3.9f) },
        )
        assertEquals("做不做得完", potRes.words[0])
        assertEquals("做不做", potRes.words[1])
    }

    companion object {
        private val dictionary by lazy {
            File("../engine-rime/src/main/assets/rime/zheguang_pinyin_26.dict.yaml")
                .useLines { SentenceLexicon.read(it) }
        }
    }
}
