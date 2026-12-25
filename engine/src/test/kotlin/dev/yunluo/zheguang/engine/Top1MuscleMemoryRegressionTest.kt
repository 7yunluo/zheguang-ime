// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.AppWords
import dev.yunluo.zheguang.core.ContextualRegret
import dev.yunluo.zheguang.core.SessionTopicCache
import dev.yunluo.zheguang.core.UserPriorityOrder
import dev.yunluo.zheguang.core.UserWordEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 回归测试：覆盖小鹤双拼 `ui'h`（`1时候 2适合 3是很 4事后` vs 历史回归 `1适合 2时候 3是会`）
 * 及其背后的 5 项叠加根因（30 分钟热槽、非对称学习 + OOV 盲目置顶、14 天过强余温、
 * `recordSkipTop1` 全局翻转、`SessionTopicCache`/`AppWords` 停用词不对称与强置顶），
 * 同时验证 1-Shot 退格纠错免疫与同音上下文话题召回完整保留。
 */
class Top1MuscleMemoryRegressionTest {

    private val uihRaw = listOf("时候", "适合", "是很", "事后", "十号")
    private val uihWeights = mapOf(
        "时候" to 74_737L,
        "适合" to 41_978L,
        "是很" to 5_997L,
        "事后" to 5_516L,
        "十号" to 4_200L,
        "是会" to 0L,
    )

    @Test
    fun `RC1 30 分钟热槽降级至第 2 位，打完 uihe 适合后 uih 及常见 3 键前缀首位绝不翻转`() {
        val now = 1_000_000L
        val nowSec = 1_800_000_000L

        // uih: 时候(cnt=1000) vs 适合(cnt=10, 刚打过 5 秒前)
        val uihAssembled = BarCandidates.assemble(
            raw = uihRaw,
            input = "uih",
            fullPinyin = false,
            nineDigits = false,
            chinese = true,
            learnedCandidates = listOf(
                CandidateOrder.LearnedCandidate(
                    "时候",
                    count = 1000,
                    recentAt = 0L,
                    score = UserPriorityOrder.personalScore(1000),
                ),
                CandidateOrder.LearnedCandidate(
                    "适合",
                    count = 10,
                    recentAt = now - 5_000L,
                    score = UserPriorityOrder.personalScore(10, nowSec - 5L, nowSec),
                ),
            ),
            doublePinyinScheme = DoublePinyinScheme.XIAOHE,
            systemWeightOf = { uihWeights[it] ?: 0L },
        )
        assertEquals("时候", uihAssembled[0])
        assertEquals("适合", uihAssembled[1])

        // 覆盖更多高频 3 键双拼前缀（yig/ybw/dju/mwy/ufm）：刚打过低频次选词后首位全部零翻转
        data class PrefixPair(val code: String, val w1: String, val freq1: Long, val w2: String, val freq2: Long)
        val pairs = listOf(
            PrefixPair("yig", "一个", 752_000L, "一共", 13_000L),
            PrefixPair("ybw", "因为", 487_000L, "引文", 511L),
            PrefixPair("dju", "但是", 563_000L, "诞生", 11_000L),
            PrefixPair("mwy", "没有", 424_000L, "美元", 31_000L),
            PrefixPair("ufm", "什么", 142_000L, "审美", 11_000L),
        )
        for (p in pairs) {
            val weights = mapOf(p.w1 to p.freq1, p.w2 to p.freq2, "占位" to 2_000L)
            val assembled = BarCandidates.assemble(
                raw = listOf(p.w1, p.w2, "占位"),
                input = p.code,
                fullPinyin = false,
                nineDigits = false,
                chinese = true,
                learnedCandidates = listOf(
                    CandidateOrder.LearnedCandidate(p.w1, count = 1000, recentAt = 0L),
                    CandidateOrder.LearnedCandidate(
                        p.w2,
                        count = 10,
                        recentAt = now - 3_000L,
                        score = UserPriorityOrder.personalScore(10, nowSec - 3L, nowSec),
                    ),
                ),
                doublePinyinScheme = DoublePinyinScheme.XIAOHE,
                systemWeightOf = { weights[it] ?: 0L },
            )
            assertEquals(p.w1, assembled[0], "${p.code} 首位肌肉记忆被热槽劫持: $assembled")
            assertEquals(p.w2, assembled[1], "${p.code} 近期选词应留在第 2 位热槽: $assembled")
        }
    }

    @Test
    fun `RC2 非对称学习检测共享前缀桶，且低次 OOV 是会绝不插在是很与事后之前`() {
        // 1. 仅存在「适合 (shi he)」时，按小鹤完整码 uihz 或全拼完整码 shihou 确认「时候 (shi hou)」也能检测到共享前缀桶竞争词
        val dpIndex = UserPriorityIndex.build(
            entries = listOf(UserWordEntry("适合", "shi he", 2)),
            codesOf = { entry -> UserWordCode.doubleCodes(entry.pinyin, DoublePinyinScheme.XIAOHE, allowTrailingInitial = true) },
        )
        val shihouDpCodes = UserWordCode.doubleCodes("shi hou", DoublePinyinScheme.XIAOHE, allowTrailingInitial = true)
        assertEquals(listOf("uihz", "uih"), shihouDpCodes)
        assertTrue(dpIndex.hasCompetingWord(shihouDpCodes, currentWord = "时候", prefixWordLength = 2))
        assertFalse(dpIndex.hasCompetingWord(listOf("uihz"), currentWord = "时候", prefixWordLength = 2))

        val fpIndex = UserPriorityIndex.build(
            entries = listOf(UserWordEntry("适合", "shi he", 2)),
            codesOf = { entry -> UserWordCode.fullCodes(entry.pinyin, allowTrailingInitial = true) },
        )
        val shihouFpCodes = UserWordCode.fullCodes("shi hou", allowTrailingInitial = true)
        assertTrue(fpIndex.hasCompetingWord(shihouFpCodes, currentWord = "时候", prefixWordLength = 2))

        // 2. 即使旧用户库里「时候 count=0」、「适合 count=2」、OOV「是会 count=2」，uih 仍保持 1时候 2适合 3是很 4事后 5是会
        val assembled = BarCandidates.assemble(
            raw = uihRaw,
            input = "uih",
            fullPinyin = false,
            nineDigits = false,
            chinese = true,
            learnedCandidates = listOf(
                CandidateOrder.LearnedCandidate("适合", count = 2, recentAt = 0L),
                CandidateOrder.LearnedCandidate("是会", count = 2, recentAt = 0L),
            ),
            doublePinyinScheme = DoublePinyinScheme.XIAOHE,
            systemWeightOf = { uihWeights[it] ?: 0L },
        )
        assertEquals(listOf("时候", "适合", "是很", "事后", "十号", "是会"), assembled)

        // 3. 在完整 4 键码 uihv（shi hui）下，OOV 自造词「是会」依然立即置顶，不误伤完整码造词体验
        val fullCodeAssembled = BarCandidates.assemble(
            raw = listOf("市徽", "石块"),
            input = "uihv",
            fullPinyin = false,
            nineDigits = false,
            chinese = true,
            learnedCandidates = listOf(
                CandidateOrder.LearnedCandidate("是会", count = 2, recentAt = 0L),
            ),
            doublePinyinScheme = DoublePinyinScheme.XIAOHE,
            systemWeightOf = { if (it == "市徽") 1200L else if (it == "石块") 900L else 0L },
        )
        assertEquals("是会", fullCodeAssembled[0])
    }

    @Test
    fun `RC3 重启后 40 倍词频差距绝不因余温倒挂，复现场景保持 1时候 2适合 3是很 4事后`() {
        val nowSec = 1_800_000_000L
        val assembled = BarCandidates.assemble(
            raw = uihRaw,
            input = "uih",
            fullPinyin = false,
            nineDigits = false,
            chinese = true,
            learnedCandidates = listOf(
                CandidateOrder.LearnedCandidate(
                    "时候",
                    count = 3978,
                    recentAt = 0L,
                    score = UserPriorityOrder.personalScore(3978),
                ),
                CandidateOrder.LearnedCandidate(
                    "适合",
                    count = 99,
                    recentAt = 0L,
                    score = UserPriorityOrder.personalScore(99, nowSec - 3600L, nowSec),
                ),
                CandidateOrder.LearnedCandidate(
                    "是会",
                    count = 3,
                    recentAt = 0L,
                    score = UserPriorityOrder.personalScore(3, nowSec - 3600L, nowSec),
                ),
            ),
            doublePinyinScheme = DoublePinyinScheme.XIAOHE,
            systemWeightOf = { uihWeights[it] ?: 0L },
        )
        assertEquals("时候", assembled[0])
        assertEquals("适合", assembled[1])
        assertEquals("是很", assembled[2])
        assertEquals("事后", assembled[3])
        assertTrue(assembled.indexOf("是会") > assembled.indexOf("事后"))
    }

    @Test
    fun `RC4 跳过首位不全局劫持且不完整前缀禁止悔恨重排，同时 1-Shot 退格纠错完整保留`() {
        val regret = ContextualRegret.empty()
        val t0 = 1_800_000_000L

        // 1. 单次正常点选次选不引发全局首位翻转（空上下文 & 跨上下文均保持原序）
        regret.recordSkipTop1("", "uih", skippedTop1 = "时候", chosenWord = "适合", nowSec = t0)
        regret.recordSkipTop1("非常", "uihe", skippedTop1 = "时候", chosenWord = "适合", nowSec = t0)
        assertEquals(0f, regret.netDelta("", "uih", "适合", nowSec = t0))
        assertEquals(0f, regret.netDelta("", "uihe", "适合", nowSec = t0))

        // 2. 不完整前缀（coversWholeInput=false）即便存在悔恨记录也绝不重排
        regret.recordBackspaceReplace("", "uih", wrongWord = "时候", rightWord = "适合", nowSec = t0)
        val uihEvs = listOf(
            CandidateEvidence("时候", "shi'hou", 0, CandidateSource.RIME_DICTIONARY, coversWholeInput = false, trustedDictionaryHit = true, dictionaryWeight = 74_737L),
            CandidateEvidence("适合", "shi'he", 1, CandidateSource.RIME_DICTIONARY, coversWholeInput = false, trustedDictionaryHit = true, dictionaryWeight = 41_978L),
        )
        val uihAfter = CandidateGate.rerankWithRegret(
            regret = regret,
            evidences = uihEvs,
            context = "",
            code = "uih",
            completeInput = false,
            nowSec = t0,
        )
        assertEquals(listOf("时候", "适合"), uihAfter.map { it.text })

        // 3. 完整编码下，1-Shot 退格替换立刻生效（含同音与跨读音，净差 >= 1.5）
        regret.recordBackspaceReplace("正在调试", "zheguang", wrongWord = "遮光", rightWord = "晢珖", nowSec = t0)
        val zheguangEvs = listOf(
            CandidateEvidence("遮光", "zhe'guang", 0, CandidateSource.RIME_DICTIONARY, coversWholeInput = true, trustedDictionaryHit = true, dictionaryWeight = 3000L),
            CandidateEvidence("折光", "zhe'guang", 1, CandidateSource.RIME_DICTIONARY, coversWholeInput = true, trustedDictionaryHit = true, dictionaryWeight = 2800L),
            CandidateEvidence("晢珖", "zhe'guang", 2, CandidateSource.USER_LEARNED, coversWholeInput = true, userLearned = true),
        )
        assertEquals(
            "晢珖",
            CandidateGate.rerankWithRegret(regret, zheguangEvs, "正在调试", "zheguang", completeInput = true, nowSec = t0).first().text,
        )
        assertEquals(
            "晢珖",
            CandidateGate.rerankWithRegret(regret, zheguangEvs, "", "zheguang", completeInput = true, nowSec = t0).first().text,
        )
        assertEquals(
            "晢珖",
            CandidateGate.rerankWithRegret(regret, zheguangEvs, "准备发布", "zheguang", completeInput = true, nowSec = t0).first().text,
        )

        // 4. 跨读音完整编码：普通温和 skip 不允许跨读音换首位，显式退格替换 (>= 1.5) 允许换首位
        regret.recordSkipTop1("确认", "qianming", skippedTop1 = "前面", chosenWord = "签名", nowSec = t0)
        val qmEvs = listOf(
            CandidateEvidence("前面", "qian'mian", 0, CandidateSource.RIME_DICTIONARY, coversWholeInput = true, trustedDictionaryHit = true, dictionaryWeight = 30_000L),
            CandidateEvidence("签名", "qian'ming", 1, CandidateSource.RIME_DICTIONARY, coversWholeInput = true, trustedDictionaryHit = true, dictionaryWeight = 8_000L),
        )
        assertEquals(
            "前面",
            CandidateGate.rerankWithRegret(regret, qmEvs, "确认", "qianming", completeInput = true, nowSec = t0).first().text,
        )
        regret.recordBackspaceReplace("确认", "qianming", wrongWord = "前面", rightWord = "签名", nowSec = t0 + 1)
        assertEquals(
            "签名",
            CandidateGate.rerankWithRegret(regret, qmEvs, "确认", "qianming", completeInput = true, nowSec = t0 + 1).first().text,
        )
    }

    @Test
    fun `RC5 SessionTopicCache 停用词不对称与 AppWords 软路由不劫持首位，同时保留同音话题召回`() {
        val nowMs = 1_800_000_000_000L
        val nowSec = nowMs / 1000L
        val cache = SessionTopicCache()
        val appWords = AppWords.empty()

        // 刚连续打过「适合」「引文」「晢珖」「林晓峰」并断句
        cache.recordCommit("适合，适合。引文，引文。上午找林晓峰评审晢珖架构。", nowMs = nowMs)
        repeat(4) { appWords.recordWithCode("com.tencent.mm", "适合", "shihe", nowSec = nowSec) }
        repeat(4) { appWords.recordWithCode("com.tencent.mm", "林晓峰", "linxiaofeng", nowSec = nowSec) }

        // 1. 不完整前缀 uih：AppWords 软路由与 SessionTopicCache 全部拦截，绝不把「适合」顶到第 1 位
        val uihAssembled = BarCandidates.assemble(
            raw = uihRaw,
            input = "uih",
            fullPinyin = false,
            nineDigits = false,
            chinese = true,
            softPriorityWords = listOf("适合"),
            doublePinyinScheme = DoublePinyinScheme.XIAOHE,
            systemWeightOf = { uihWeights[it] ?: 0L },
        )
        assertEquals("时候", uihAssembled[0])

        val uihEvs = listOf(
            CandidateEvidence("时候", "shi'hou", 0, CandidateSource.RIME_DICTIONARY, coversWholeInput = false, trustedDictionaryHit = true, dictionaryWeight = 74_737L),
            CandidateEvidence("适合", "shi'he", 1, CandidateSource.RIME_DICTIONARY, coversWholeInput = false, trustedDictionaryHit = true, dictionaryWeight = 41_978L),
        )
        val uihRawBoosts = cache.buildExtraBoosts(listOf("时候", "适合"), nowMs = nowMs + 1000L)
        assertTrue(
            CandidateGate.filterAmbientBoosts(
                evidences = uihEvs,
                rawBoosts = uihRawBoosts,
                context = "",
                completeInput = false,
                topIsStopWord = cache.idfWeight("时候") <= 0.0,
            ).isEmpty(),
        )

        // 2. 空上下文下，停用词首位「因为」与不同读音「引文」即使完整覆盖也拦截环境加分
        val ybwEvs = listOf(
            CandidateEvidence("因为", "yin'wei", 0, CandidateSource.RIME_DICTIONARY, coversWholeInput = true, trustedDictionaryHit = true, dictionaryWeight = 487_000L),
            CandidateEvidence("引文", "yin'wen", 1, CandidateSource.RIME_DICTIONARY, coversWholeInput = true, trustedDictionaryHit = true, dictionaryWeight = 511L),
        )
        val ybwBoosts = cache.buildExtraBoosts(listOf("因为", "引文"), nowMs = nowMs + 1000L)
        assertTrue(ybwBoosts["引文"] != null && ybwBoosts["因为"] == null)
        assertTrue(
            CandidateGate.filterAmbientBoosts(
                evidences = ybwEvs,
                rawBoosts = ybwBoosts,
                context = "",
                completeInput = true,
                topIsStopWord = cache.idfWeight("因为") <= 0.0,
            ).isEmpty(),
        )

        // 3. 完整编码下，AppWords 软提升仅把「林晓峰」提到第 2 位，不硬置顶第 1 位
        val wxAssembled = BarCandidates.assemble(
            raw = listOf("林小风", "林晓风", "林晓峰"),
            input = "linxiaofeng",
            fullPinyin = true,
            nineDigits = false,
            chinese = true,
            softPriorityWords = listOf("林晓峰"),
        )
        assertEquals(listOf("林小风", "林晓峰", "林晓风"), wxAssembled)

        // 4. 同读音实体话题召回完整保留：空上下文下「林晓峰」「晢珖」通过同音门控并在重排中胜出
        val lxfEvs = listOf(
            CandidateEvidence("林小风", "lin'xiao'feng", 0, CandidateSource.RIME_DICTIONARY, coversWholeInput = true, trustedDictionaryHit = true, dictionaryWeight = 500L),
            CandidateEvidence("林晓峰", "lin'xiao'feng", 1, CandidateSource.RIME_DICTIONARY, coversWholeInput = true, trustedDictionaryHit = true, dictionaryWeight = 400L),
        )
        val lxfBoosts = cache.buildExtraBoosts(listOf("林小风", "林晓峰"), nowMs = nowMs + 1000L)
        val filteredLxf = CandidateGate.filterAmbientBoosts(
            evidences = lxfEvs,
            rawBoosts = lxfBoosts,
            context = "",
            completeInput = true,
            topIsStopWord = cache.idfWeight("林小风") <= 0.0,
        )
        assertTrue((filteredLxf["林晓峰"] ?: 0f) >= 1.2f)
        val rerankedLxf = CandidateReranker.rankWithEvidence(
            evidences = lxfEvs,
            context = "下午找",
            reading = "lin'xiao'feng",
            mode = RerankMode.COORDINATED_V2,
            extraBoosts = filteredLxf,
            score = { _, _ -> floatArrayOf(-3.0f, -3.0f) },
        )
        assertEquals("林晓峰", rerankedLxf.words.first())
    }
}
