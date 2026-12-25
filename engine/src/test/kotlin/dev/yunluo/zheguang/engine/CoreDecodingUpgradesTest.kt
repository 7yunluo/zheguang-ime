// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.AnalyzedGlideTrail
import dev.yunluo.zheguang.core.DevicePosture
import dev.yunluo.zheguang.core.GlideKey
import dev.yunluo.zheguang.core.GlidePoint
import dev.yunluo.zheguang.core.GlideTrail
import dev.yunluo.zheguang.core.KeyAction
import dev.yunluo.zheguang.core.KeyRect
import dev.yunluo.zheguang.core.KeySpec
import dev.yunluo.zheguang.core.KeyboardLayouts
import dev.yunluo.zheguang.core.KeyboardMetricsCalculator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 覆盖核心解码、重排、中英混输、九键、纠错、个人排序、英文拼写与滑行 8 大升级的回归与收益验证。
 */
class CoreDecodingUpgradesTest {

    // -------------------------------------------------------------------------
    // Upgrade 1: Unlock Cross-Reading Neural Reranking
    // -------------------------------------------------------------------------

    @Test
    fun `upgrade1 coversWholeInput supports abbreviation, fuzzy, T9, and double-pinyin abbrev`() {
        // 全拼简拼：smsh 同时覆盖 4 字「什么时候」与 3 字「什么事」，但不覆盖超长补全
        assertTrue(
            CandidateGate.coversWholeInput(
                "什么时候", "shen'me'shi'hou", "smsh",
                GuessInputKind.FULL_PINYIN, allowAbbreviation = true,
            ),
        )
        assertTrue(
            CandidateGate.coversWholeInput(
                "什么事", "shen'me'shi", "smsh",
                GuessInputKind.FULL_PINYIN, allowAbbreviation = true,
            ),
        )
        assertFalse(
            CandidateGate.coversWholeInput(
                "什么事", "shen'me'shi", "sm",
                GuessInputKind.FULL_PINYIN, allowAbbreviation = true,
            ),
        )
        // 模糊音等价覆盖：zh_z / f_hu / v_u
        assertTrue(
            CandidateGate.coversWholeInput(
                "知道", "zhi'dao", "zidao",
                GuessInputKind.FULL_PINYIN, fuzzyIds = setOf("zh_z"),
            ),
        )
        assertTrue(
            CandidateGate.coversWholeInput(
                "花朵", "hua'duo", "faduo",
                GuessInputKind.FULL_PINYIN, fuzzyIds = setOf("f_hu"),
            ),
        )
        assertTrue(
            CandidateGate.coversWholeInput(
                "绿色", "lv'se", "luse",
                GuessInputKind.FULL_PINYIN, fuzzyIds = setOf("v_u"),
            ),
        )
        // 双拼简拼覆盖：小鹤 udyx -> 稍等一下（ui'dg'yi'xx）
        assertTrue(
            CandidateGate.coversWholeInput(
                "稍等一下", "shao'deng'yi'xia", "udyx",
                GuessInputKind.DOUBLE_PINYIN, DoublePinyinScheme.XIAOHE, allowAbbreviation = true,
            ),
        )
    }

    @Test
    fun `upgrade1 T9 cross-reading candidates compete through neural reranker`() {
        val evidences = CandidateGate.buildEvidences(
            words = listOf("在吗", "在哪"),
            rawInput = "92462",
            inputKind = GuessInputKind.NINE_KEY,
            spellingOf = { if (it == "在吗") "zai'ma" else "zai'na" },
            dictionary = null,
        ).mapIndexed { i, ev ->
            ev.copy(
                source = CandidateSource.RIME_DICTIONARY,
                trustedDictionaryHit = true,
                dictionaryWeight = if (i == 0) 8000L else 6000L,
            )
        }
        val result = CandidateReranker.rankWithEvidence(
            evidences = evidences,
            context = "你现在",
            reading = "zai'ma",
            mode = RerankMode.COORDINATED_V2,
            rawInput = "92462",
            inputKind = GuessInputKind.NINE_KEY,
            score = { _, batch ->
                assertEquals(listOf("在吗", "在哪"), batch)
                floatArrayOf(-5.2f, -1.8f)
            },
        )
        assertEquals("在哪", result.words.first())
        assertTrue(result.trace.modelCalled)
    }

    @Test
    fun `upgrade1 fuzzy and abbreviation cross-reading candidates compete through neural reranker`() {
        // 模糊音：输入 zidao，候选「自导」(zi'dao) vs「知道」(zhi'dao)
        val fuzzyEvs = listOf(
            CandidateEvidence("自导", "zi'dao", 0, CandidateSource.RIME_DICTIONARY, true, false, true, 1200L),
            CandidateEvidence("知道", "zhi'dao", 1, CandidateSource.RIME_DICTIONARY, true, false, true, 90000L, fuzzyMatched = true),
        )
        val fuzzyRes = CandidateReranker.rankWithEvidence(
            evidences = fuzzyEvs,
            context = "我都",
            reading = "zi'dao",
            mode = RerankMode.COORDINATED_V2,
            rawInput = "zidao",
            fuzzyIds = setOf("zh_z"),
            score = { _, batch ->
                assertEquals(listOf("自导", "知道"), batch)
                floatArrayOf(-5.5f, -1.5f)
            },
        )
        assertEquals("知道", fuzzyRes.words.first())

        // 简拼：输入 zgr，候选「资格认」(zi'ge'ren) vs「中国人」(zhong'guo'ren)
        val abbrevEvs = listOf(
            CandidateEvidence("资格认", "zi'ge'ren", 0, CandidateSource.RIME_LATTICE, true, false, false, 0L),
            CandidateEvidence("中国人", "zhong'guo'ren", 1, CandidateSource.RIME_DICTIONARY, true, false, true, 50000L),
        )
        val abbrevRes = CandidateReranker.rankWithEvidence(
            evidences = abbrevEvs,
            context = "我是",
            reading = "zi'ge'ren",
            mode = RerankMode.COORDINATED_V2,
            rawInput = "zgr",
            allowAbbreviation = true,
            score = { _, batch ->
                assertEquals(listOf("资格认", "中国人"), batch)
                floatArrayOf(-5.0f, -1.2f)
            },
        )
        assertEquals("中国人", abbrevRes.words.first())

        // 关闭简拼时，简拼跨读音候选不再进入重排竞争池
        val abbrevOffRes = CandidateReranker.rankWithEvidence(
            evidences = abbrevEvs,
            context = "我是",
            reading = "zi'ge'ren",
            mode = RerankMode.COORDINATED_V2,
            rawInput = "zgr",
            allowAbbreviation = false,
            score = { _, _ -> floatArrayOf(-5.0f, -1.2f) },
        )
        assertEquals("资格认", abbrevOffRes.words.first())
        assertFalse(abbrevOffRes.trace.modelCalled)
    }

    @Test
    fun `upgrade1 extraBoosts, scored editCost challenge, lattice over 3+ dict word, and zero-context N-best`() {
        // 1. extraBoosts 注入（SessionTopicCache / ContextualRegret / AppWords）
        val topicEvs = listOf(
            CandidateEvidence("事实", "shi'shi", 0, CandidateSource.RIME_DICTIONARY, true, false, true, 24000L),
            CandidateEvidence("实施", "shi'shi", 1, CandidateSource.RIME_DICTIONARY, true, false, true, 24000L),
        )
        val boosted = CandidateReranker.rankWithEvidence(
            evidences = topicEvs,
            context = "方案",
            reading = "shi'shi",
            mode = RerankMode.COORDINATED_V2,
            extraBoosts = mapOf("实施" to 1.8f),
            score = { _, _ -> floatArrayOf(-3.0f, -3.0f) },
        )
        assertEquals("实施", boosted.words.first())

        // 2. 高置信多词 RIME_LATTICE 句子在 gain > 2.2 时击败语境错误的 3+ 字词典词，但绝不撼动 protectedWords / userPinned
        val latticeEvs = listOf(
            CandidateEvidence("一方面", "yi'fang'mian", 0, CandidateSource.RIME_DICTIONARY, true, false, true, 2000L),
            CandidateEvidence("易放面", "yi'fang'mian", 1, CandidateSource.RIME_LATTICE, true, false, false, 0L),
        )
        val latticeWins = CandidateReranker.rankWithEvidence(
            evidences = latticeEvs,
            context = "这个锅很",
            reading = "yi'fang'mian",
            mode = RerankMode.COORDINATED_V2,
            score = { _, _ -> floatArrayOf(-5.2f, -2.5f) }, // gain = 2.7*3 - 0.25 = 7.85 > 2.2
        )
        assertEquals("易放面", latticeWins.words.first())

        val latticeBlockedSmallGain = CandidateReranker.rankWithEvidence(
            evidences = latticeEvs,
            context = "这个锅很",
            reading = "yi'fang'mian",
            mode = RerankMode.COORDINATED_V2,
            score = { _, _ -> floatArrayOf(-3.5f, -2.9f) }, // gain = 0.6*3 - 0.25 = 1.55 <= 2.2
        )
        assertEquals("一方面", latticeBlockedSmallGain.words.first())

        val protectedBlocked = CandidateReranker.rankWithEvidence(
            evidences = latticeEvs,
            context = "这个锅很",
            reading = "yi'fang'mian",
            mode = RerankMode.COORDINATED_V2,
            protectedWords = setOf("一方面"),
            score = { _, _ -> floatArrayOf(-5.2f, -1.0f) },
        )
        assertEquals("一方面", protectedBlocked.words.first())

        // 3. 携带显式 editCost 的纠错/滑行候选跨读音竞争
        val editEvs = listOf(
            CandidateEvidence("你号", "ni'hao", 0, CandidateSource.RIME_DICTIONARY, true, false, true, 400L),
            CandidateEvidence("你好", "ni'hao", 1, CandidateSource.RIME_CORRECTED, true, true, false, 0L, editCost = 0.8f),
        )
        val editWins = CandidateReranker.rankWithEvidence(
            evidences = editEvs,
            context = "见面说",
            reading = "ni'hao",
            mode = RerankMode.COORDINATED_V2,
            allowCrossReading = true,
            score = { _, _ -> floatArrayOf(-5.5f, -1.2f) },
        )
        assertEquals("你好", editWins.words.first())

        // 4. allowZeroContextRerank 解锁句首无上文长句 N-best（len >= 4）
        val nbest = listOf(
            CandidateEvidence("今天天企很好", "jin'tian'tian'qi'hen'hao", 0, CandidateSource.RIME_LATTICE, true),
            CandidateEvidence("今天天气很好", "jin'tian'tian'qi'hen'hao", 1, CandidateSource.RIME_LATTICE, true),
            CandidateEvidence("今天天汽很好", "jin'tian'tian'qi'hen'hao", 2, CandidateSource.RIME_LATTICE, true),
        )
        val nbestRes = CandidateReranker.rankWithEvidence(
            evidences = nbest,
            context = "",
            reading = "jin'tian'tian'qi'hen'hao",
            mode = RerankMode.COORDINATED_V2,
            allowZeroContextRerank = true,
            score = { _, _ -> floatArrayOf(-3.2f, -2.9f, -4.5f) }, // gain = 0.3*6 - 0.35 = 1.45 > 1.1
        )
        assertEquals("今天天气很好", nbestRes.words.first())
    }

    // -------------------------------------------------------------------------
    // Upgrade 2 (+ #26): 简拼 Digraph Collapse, Length-Shaping, & DP Abbrev
    // -------------------------------------------------------------------------

    @Test
    fun `upgrade2 fullPinyinMax prevents digraph collapse banishment on smsh, zsh, chg, shz, zhc`() {
        assertEquals(4, CandidateLength.fullPinyinMax("smsh"))
        assertEquals(3..4, CandidateLength.fullPinyinRange("smsh"))
        assertEquals(3, CandidateLength.fullPinyinMax("zsh"))
        assertEquals(3, CandidateLength.fullPinyinMax("chg"))
        assertEquals(3, CandidateLength.fullPinyinMax("shz"))
        assertEquals(3, CandidateLength.fullPinyinMax("zhc"))
        assertEquals(2, CandidateLength.fullPinyinMax("sh"))
        // 完整拼音和半截前缀不被误放宽
        assertEquals(2, CandidateLength.fullPinyinMax("nihao"))
        assertEquals(2, CandidateLength.fullPinyinMax("zhongguo"))
        assertEquals(1, CandidateLength.fullPinyinMax("zhon"))

        // smsh 保留 4 字「什么时候」与 3 字「什么事」在前排，5 字超长词后置
        val smshRaw = listOf("什么时候", "什么时候回来", "什么事", "什么", "什")
        val smshAssembled = BarCandidates.assemble(smshRaw, "smsh", fullPinyin = true, nineDigits = false, chinese = true)
        assertEquals("什么时候", smshAssembled[0])
        assertEquals("什么事", smshAssembled[1])
        assertEquals("什么时候回来", smshAssembled.last())
    }

    @Test
    fun `upgrade2 BarCandidates shape keeps exact-length ahead of completion overflow even when inside size is 1 or 2`() {
        // inside.size == 1, over.size == 3（补全溢出）：精确等长词「今天天气」必须冲到首位！
        val raw1 = listOf("今天天气真不错", "今天天气怎么样", "今天天气太好了", "今天天气")
        val res1 = BarCandidates.assemble(raw1, "jintiantianqi", fullPinyin = true, nineDigits = false, chinese = true)
        assertEquals("今天天气", res1.first())

        // inside.size == 2, over.size == 2：「你好」「你」全部留在超长补全之前
        val raw2 = listOf("你好吗", "你好啊", "你好", "你")
        val res2 = BarCandidates.assemble(raw2, "nihao", fullPinyin = true, nineDigits = false, chinese = true)
        assertEquals(listOf("你好", "你", "你好吗", "你好啊"), res2)
    }

    @Test
    fun `upgrade2 doublePinyinMax preserves 3-5 char DP abbrev hits without affecting full DP`() {
        // 默认关闭双拼简拼时，保持标准 (keys + 1) / 2 = 2
        assertEquals(2, CandidateLength.doublePinyinMax("udyx", DoublePinyinScheme.XIAOHE))
        assertEquals(2, CandidateLength.doublePinyinMax("utjk", DoublePinyinScheme.XIAOHE))
        // 开启双拼简拼后，非完整双拼简拼 udyx (稍等一下) / utjk (身体健康) 允许到 4 字，不再被 (4+1)/2=2 裁掉
        assertEquals(4, CandidateLength.doublePinyinMax("udyx", DoublePinyinScheme.XIAOHE, allowDoublePinyinAbbrev = true))
        assertEquals(4, CandidateLength.doublePinyinMax("utjk", DoublePinyinScheme.XIAOHE, allowDoublePinyinAbbrev = true))
        // 标准完整双拼 nihc (你好) 即使开启双拼简拼仍严格保持 2 字上限
        assertEquals(2, CandidateLength.doublePinyinMax("nihc", DoublePinyinScheme.XIAOHE, allowDoublePinyinAbbrev = true))

        val dpAbbrevRaw = listOf("稍等一下", "稍等一下子", "稍等", "稍")
        val dpOffRes = BarCandidates.assemble(
            raw = dpAbbrevRaw,
            input = "udyx",
            fullPinyin = false,
            nineDigits = false,
            chinese = true,
            doublePinyinScheme = DoublePinyinScheme.XIAOHE,
            allowDoublePinyinAbbrev = false,
        )
        assertEquals(listOf("稍等", "稍", "稍等一下", "稍等一下子"), dpOffRes)

        val dpRes = BarCandidates.assemble(
            raw = dpAbbrevRaw,
            input = "udyx",
            fullPinyin = false,
            nineDigits = false,
            chinese = true,
            doublePinyinScheme = DoublePinyinScheme.XIAOHE,
            allowDoublePinyinAbbrev = true,
        )
        assertEquals("稍等一下", dpRes.first())
        assertEquals("稍等一下子", dpRes.last())
    }

    // -------------------------------------------------------------------------
    // Upgrade 3: Probabilistic CN/EN Mixed Engine
    // -------------------------------------------------------------------------

    @Test
    fun `upgrade3 short tech English words are never banished to rank 33 and beat completions`() {
        val thirtyFiveCn = List(35) { "中词$it" }
        for (word in listOf("code", "file", "test", "git", "app", "bug", "pdf", "llm", "json", "wifi", "http")) {
            val comp = "${word}s"
            // 1) 无中文整词命中时，精确英文词直接上第 1 位，绝不让补全词抢前
            val noWholeHit = MixedCandidates.place(
                chinese = thirtyFiveCn,
                latin = listOf(comp, word),
                input = word,
                nineDigits = false,
                context = MixedContext(pinyinValid = false, hasWholeDictHit = false),
            )
            assertEquals(word, noWholeHit.first(), "$word 在无整词中文命中时应占首位，实际前3=${noWholeHit.take(3)}")

            // 2) 有中文整词命中时，精确英文稳居第 2 位（绝不落到第 33–34 位），且精确词排在补全词之前
            val withWholeHit = MixedCandidates.place(
                chinese = thirtyFiveCn,
                latin = listOf(comp, word),
                input = word,
                nineDigits = false,
                context = MixedContext(pinyinValid = false, hasWholeDictHit = true),
            )
            val idxWord = withWholeHit.indexOf(word)
            val idxComp = withWholeHit.indexOf(comp)
            assertTrue(idxWord in 0..2, "$word 应在前 3 位而非被流放，实际排名 ${idxWord + 1}")
            assertTrue(idxComp < 0 || idxWord < idxComp, "$word($idxWord) 必须排在补全 $comp($idxComp) 之前")
        }
    }

    @Test
    fun `upgrade3 pinyin-colliding tech words surface at slot 2-3 without stealing slot 1 from high-freq CN`() {
        val colliding = listOf("cache", "data", "demo", "time", "line", "mode", "page", "api", "gemini", "cuda", "share", "menu")
        for (word in colliding) {
            val placed = MixedCandidates.place(
                chinese = listOf("高频中文", "次选中文", "第三中文"),
                latin = listOf(word),
                input = word,
                nineDigits = false,
                context = MixedContext(pinyinValid = true, hasWholeDictHit = true, cnDictWeight = 40_000L),
            )
            assertEquals("高频中文", placed[0], "$word 不应抢占高频中文首位")
            assertEquals(word, placed[1], "$word 在合法拼音下应稳定露出于第 2 位")
        }

        // 次级撞码英文词（date/case/base/like/take）稳居第 3 位，既保证 Top-5 召回又保护中文前 2 位
        for (word in listOf("date", "case", "base", "like", "take")) {
            val placed = MixedCandidates.place(
                chinese = listOf("高频中文", "次选中文", "第三中文"),
                latin = listOf(word),
                input = word,
                nineDigits = false,
                context = MixedContext(pinyinValid = true, hasWholeDictHit = true, cnDictWeight = 40_000L),
            )
            assertEquals("高频中文", placed[0], "$word 不应抢占中文首位")
            assertEquals("次选中文", placed[1], "$word 不应抢占中文次位")
            assertEquals(word, placed[2], "$word 应在合法拼音下露出于第 3 位")
        }

        // 高频日常中文词「爱」「他」在纯中文场景保住首位，但英文场景下英文可升首位
        val aiNormal = MixedCandidates.place(
            chinese = listOf("爱", "哀"),
            latin = listOf("AI"),
            input = "ai",
            nineDigits = false,
            context = MixedContext(pinyinValid = true, hasWholeDictHit = true, cnDictWeight = 50_000L),
        )
        assertEquals(listOf("爱", "AI", "哀"), aiNormal)

        val aiIde = MixedCandidates.place(
            chinese = listOf("爱", "哀"),
            latin = listOf("AI"),
            input = "ai",
            nineDigits = false,
            context = MixedContext(
                pinyinValid = true,
                hasWholeDictHit = true,
                cnDictWeight = 50_000L,
                englishSceneBonus = 3.0,
            ),
        )
        assertEquals("AI", aiIde.first())

        // 双拼模式下 looksLikePinyin 区分双拼合法串，且 code/push/node 在双拼撞码下正常露出
        assertFalse(MixedCandidates.looksLikePinyin("wifi", GuessInputKind.DOUBLE_PINYIN, DoublePinyinScheme.XIAOHE))
        assertTrue(MixedCandidates.looksLikePinyin("code", GuessInputKind.DOUBLE_PINYIN, DoublePinyinScheme.XIAOHE))
        val dpCode = MixedCandidates.place(
            chinese = listOf("错的", "措的"),
            latin = listOf("code", "codes"),
            input = "code",
            nineDigits = false,
            context = MixedContext(
                pinyinValid = true,
                inputKind = GuessInputKind.DOUBLE_PINYIN,
                doublePinyinScheme = DoublePinyinScheme.XIAOHE,
                hasWholeDictHit = true,
            ),
        )
        assertEquals("错的", dpCode[0])
        assertEquals("code", dpCode[1])
    }

    @Test
    fun `upgrade3 camelCase acronym, numeronym, alphanumeric tech tokens, and 4-col cn_en weight`() {
        assertEquals("k8s", MixedWordCodes.englishCode("k8s"))
        assertEquals("gpt4o", MixedWordCodes.englishCode("GPT4o"))
        assertEquals("5g", MixedWordCodes.englishCode("5G"))
        assertEquals("nodejs", MixedWordCodes.englishCode("Node.js"))
        assertEquals("cpp", MixedWordCodes.englishCode("C++"))
        assertTrue(MixedWordCodes.isAlnumTechToken("k8s"))
        assertTrue(MixedWordCodes.isAlnumTechToken("MP4"))
        assertFalse(MixedWordCodes.isAlnumTechToken("hello"))

        assertEquals("gh", MixedWordCodes.camelAcronym("GitHub"))
        assertEquals("ts", MixedWordCodes.camelAcronym("TypeScript"))
        assertEquals("gubi", MixedWordCodes.camelAcronym("getUserById"))
        assertEquals("rv", MixedWordCodes.camelAcronym("RecyclerView"))

        val vocab = listOf("GitHub", "TypeScript", "JavaScript", "Kubernetes", "RecyclerView", "getUserById")
        assertEquals("GitHub", MixedCandidates.matchCamelOrAcronym("gh", vocab).first())
        assertEquals("TypeScript", MixedCandidates.matchCamelOrAcronym("ts", vocab).first())
        assertEquals("Kubernetes", MixedCandidates.matchCamelOrAcronym("k8s", vocab).first())
        assertEquals("getUserById", MixedCandidates.matchCamelOrAcronym("gubi", vocab).first())
        assertEquals("RecyclerView", MixedCandidates.matchCamelOrAcronym("rv", vocab).first())

        // 兼容 4 列可选权重的 cn_en.txt
        val parsed = MixedWordCodes.parseMixed("哆啦A梦\tduo la a meng\tpplp\t888\nB站\tb zhan\tlp\n")
        assertEquals(888, parsed[0].weight)
        assertEquals(MixedWordCodes.MIXED_WEIGHT, parsed[1].weight)
    }

    // -------------------------------------------------------------------------
    // Upgrade 4: T9 SyllableBigram Ordering
    // -------------------------------------------------------------------------

    @Test
    fun `upgrade4 T9 readings and spellDigits use Rime top-1, SyllableBigram, and unigram frequency`() {
        assertTrue(SyllableBigram.available, "syllable_bigram.bin 应随测试资源加载")

        // 默认无参数保持字母序（mi 在 ni 前）；开启 bigram 后按高频优先（ni 压过 mi）
        assertEquals("mi", NineKeySyllables.readings("64").first().letters)
        assertEquals("ni", NineKeySyllables.readings("64", bigram = SyllableBigram).first().letters)

        // Rime topReading 最高优先级：9426 上把 zhao 置顶
        assertEquals("zhao", NineKeySyllables.readings("9426", topReading = "zhao").first().letters)

        // 上文 prevSyllable 影响转移排序：62 (ma/na) 与 64426 (ni'hao vs 字母序 mi'gan)
        assertEquals("ni'hao", NineKeySyllables.spellDigits("64426", bigram = SyllableBigram))
        val zaiNext = NineKeySyllables.readings("62", prevSyllable = "zai", bigram = SyllableBigram)
        assertTrue(zaiNext.first().letters in setOf("ma", "na"), "zai 后 62 应优先常用音节: $zaiNext")
    }

    // -------------------------------------------------------------------------
    // Upgrade 5: Shadow-Free Typo Correction + Double Pinyin Support
    // -------------------------------------------------------------------------

    @Test
    fun `upgrade5 full-position scoring recovers early typos on long words without truncation`() {
        // 错键位于 8–11 字母长词第 0 位（kintian->jintian, xhongguo->zhongguo）
        val weights = mapOf("jintian" to 420_000, "zhongguo" to 380_000)
        val jt = Correction.adjacentVariants("kintian", limit = 4, weightOf = { weights[it] ?: 0 })
        assertEquals("jintian", jt.firstOrNull()?.input, "长词首字母错键不应被右向截断丢弃: $jt")

        val zg = Correction.adjacentVariants("xhongguo", limit = 4, weightOf = { weights[it] ?: 0 })
        assertEquals("zhongguo", zg.firstOrNull()?.input, "xhongguo 首字母错键应命中 zhongguo: $zg")
    }

    @Test
    fun `upgrade5 doublePinyinTypoVariants supports Xiaohe, Ziranma, and Microsoft including semicolon`() {
        val all = TypoKind.entries.toSet()

        // 小鹤双拼：转置 inhc/nhic -> nihc，叠击多按 nnihc -> nihc，邻键 nihv -> nihc，奇数漏键 nhc -> nihc
        assertTrue("nihc" in Correction.doublePinyinTypoVariants("inhc", DoublePinyinScheme.XIAOHE, all).map { it.input })
        assertTrue("nihc" in Correction.doublePinyinTypoVariants("nhic", DoublePinyinScheme.XIAOHE, all).map { it.input })
        assertEquals("nihc", Correction.doublePinyinTypoVariants("nnihc", DoublePinyinScheme.XIAOHE, all).firstOrNull()?.input)
        assertTrue("nihc" in Correction.doublePinyinTypoVariants("nihv", DoublePinyinScheme.XIAOHE, all).map { it.input })
        assertTrue(
            "nihc" in Correction.doublePinyinTypoVariants(
                "nhc", DoublePinyinScheme.XIAOHE, setOf(TypoKind.OMISSION),
                weightOf = { if (it == "nihc") 200_000 else 0 },
            ).map { it.input },
        )

        // 自然码双拼：nnihk -> nihk
        assertEquals("nihk", Correction.doublePinyinTypoVariants("nnihk", DoublePinyinScheme.ZIRANMA, all).firstOrNull()?.input)

        // 微软双拼（含 `;`）：m;;tm -> m;tm（叠击折叠），mltm -> m;tm（l ↔ ; 邻键恢复）
        assertTrue(';' in Correction.defaultNeighborsFor(DoublePinyinScheme.MICROSOFT))
        assertEquals(
            "m;tm",
            Correction.doublePinyinTypoVariants("m;;tm", DoublePinyinScheme.MICROSOFT, all).firstOrNull()?.input,
        )
        assertTrue(
            "m;tm" in Correction.doublePinyinTypoVariants(
                "mltm", DoublePinyinScheme.MICROSOFT, setOf(TypoKind.NEIGHBOR),
                weightOf = { if (it == "m;tm") 150_000 else 0 },
            ).map { it.input },
        )
    }

    @Test
    fun `upgrade5 weighted Correction merge and shadow-free CorrectionProbe`() {
        val merged = Correction.merge(
            base = listOf("泥哈"),
            basePenalty = 2.4,
            variants = listOf(
                InputVariant("nihao_weak", 1.7) to listOf("拟耗"),
                InputVariant("nihao", 1.8) to listOf("你好"),
            ),
            wordWeight = { if (it == "你好") 50_000L else 10L },
            isDictWord = { it == "你好" },
        )
        assertEquals("你好", merged.first())

        // CorrectionProbe 不因前面非单调高罚分项错误截断后续低罚分变体，且弱命中不锁死强命中
        val probe = CorrectionProbe(
            fuzzy = emptyList(),
            typo = listOf(
                InputVariant("weak", 1.6),
                InputVariant("omit_hi", 2.4),
                InputVariant("strong", 1.7),
            ),
            spread = 0.4,
            isStrongHit = { it.firstOrNull()?.length?.let { len -> len >= 2 } == true },
        )
        while (!probe.done) {
            probe.step { key ->
                when (key) {
                    "weak" -> listOf("单")
                    "omit_hi" -> listOf("漏键词")
                    "strong" -> listOf("你好")
                    else -> emptyList()
                }
            }
        }
        val snap = probe.snapshot()
        assertEquals("strong", snap.reading)
        assertTrue("strong" in snap.typoInputs)
        assertTrue(Correction.shouldRunFallbackProbe("单", baseValid = true, baseTopWeight = 50L, inputLength = 5))
        assertFalse(Correction.shouldRunFallbackProbe("你好", baseValid = true, baseTopWeight = 50_000L, inputLength = 5))
    }

    // -------------------------------------------------------------------------
    // Upgrade 6: Smooth Log-Odds Personal + System Ranking
    // -------------------------------------------------------------------------

    @Test
    fun `upgrade6 smooth log-odds protects slot 1 from 1-count accidental pick while letting real personal words win`() {
        val candidates = listOf("高频词", "次选", "偶发词")
        val weights = mapOf("高频词" to 80_000L, "次选" to 5_000L, "偶发词" to 100L)

        // 1 次非近期偶发误选落第 2 位，绝不劫持高频系统词
        val accidental = CandidateOrder.rankWithLearnedBoost(
            candidates,
            listOf(CandidateOrder.LearnedCandidate("偶发词", count = 1, recentAt = 0L)),
            systemWeightOf = { weights[it] ?: 0L },
        )
        assertEquals("高频词", accidental[0])
        assertEquals("偶发词", accidental[1])

        // 近期热窗口内选中的低次词落第 2 位热槽，保护高频系统首位不被劫持
        val recent = CandidateOrder.rankWithLearnedBoost(
            candidates,
            listOf(CandidateOrder.LearnedCandidate("偶发词", count = 1, recentAt = 1_000L)),
            systemWeightOf = { weights[it] ?: 0L },
        )
        assertEquals("高频词", recent[0])
        assertEquals("偶发词", recent[1])

        // 高频真实个人词（count >= 5）压过系统首选进入首位
        val frequent = CandidateOrder.rankWithLearnedBoost(
            candidates,
            listOf(CandidateOrder.LearnedCandidate("偶发词", count = 12, recentAt = 0L)),
            systemWeightOf = { weights[it] ?: 0L },
        )
        assertEquals("偶发词", frequent[0])
    }

    // -------------------------------------------------------------------------
    // Upgrade 7: English SymSpell Edit-1 Recovery, Contractions & Dynamic Score
    // -------------------------------------------------------------------------

    @Test
    fun `upgrade7 EnglishDictionary recovers edit-1 typos fast and expands contractions`() {
        val dict = EnglishDictionary.shared
        // 触发惰性 SymSpell 索引构建后验证查询延迟与召回
        dict.suggestTypos("teh", limit = 3)

        val typoCases = listOf(
            "teh" to "the",
            "recieve" to "receive",
            "definately" to "definitely",
            "becuase" to "because",
            "helol" to "hello",
            "wprld" to "world",
            "tomorow" to "tomorrow",
            "helllo" to "hello",
        )
        val startNs = System.nanoTime()
        for ((typed, expected) in typoCases) {
            val cands = dict.candidates(typed, limit = 5)
            assertEquals(expected, cands.firstOrNull(), "$typed 应首推 $expected，实际 $cands")
        }
        val avgMs = (System.nanoTime() - startNs) / 1_000_000.0 / typoCases.size
        assertTrue(avgMs < 5.0, "SymSpell 平均查询耗时应极低，实际 ${avgMs}ms")

        // helo 同时是邻键 help (o↔p) 与漏叠字 hello 的 edit-1 错拼，两者均应压过冷僻精确词 helo 排在前二
        val heloCands = dict.candidates("helo", limit = 5)
        assertTrue("hello" in heloCands.take(2) && "help" in heloCands.take(2), "helo 前二应含 help 与 hello: $heloCands")

        val contractionCases = listOf(
            "dont" to "don't",
            "im" to "I'm",
            "cant" to "can't",
            "wont" to "won't",
            "youre" to "you're",
            "thats" to "that's",
            "didnt" to "didn't",
            "doesnt" to "doesn't",
            "isnt" to "isn't",
            "ive" to "I've",
            "ill" to "I'll",
            "weve" to "we've",
            "theyre" to "they're",
            "id" to "I'd",
            "i" to "I",
        )
        for ((typed, expected) in contractionCases) {
            assertEquals(expected, dict.candidates(typed, limit = 5).firstOrNull(), "$typed -> $expected")
        }
        // its 同时保留精确实词 its 与缩写 it's 在前两位
        assertTrue("it's" in dict.candidates("its", limit = 5).take(2))
    }

    @Test
    fun `upgrade7 EnglishScore scales learnedWeight dynamically and integrates trigram`() {
        assertEquals(0.15f, EnglishScore.learnedWeight(1), 0.001f)
        assertTrue(EnglishScore.learnedWeight(5) > EnglishScore.learnedWeight(2))
        assertTrue(EnglishScore.learnedWeight(30) > 0.40f)
        assertTrue(EnglishScore.learnedWeight(500) <= 0.45f)

        val fused = EnglishScore.fuse(
            bigram = listOf("good" to -1.5f, "great" to -1.5f),
            learned = emptyList(),
            frequency = { 500 },
            topFrequency = 1000,
            trigram = listOf("great" to -0.3f),
        )
        assertEquals("great", fused.first())
    }

    // -------------------------------------------------------------------------
    // Upgrade 8: Glide DTW, Short Trails, 3-4 Syllable Phrase, MS Semicolon, UserWordCode Fuzzy
    // -------------------------------------------------------------------------

    private val qwertyKeys: List<GlideKey> by lazy {
        val metrics = KeyboardMetricsCalculator.compute(
            layout = KeyboardLayouts.qwerty(showToolbar = false),
            widthPx = 1080,
            heightPx = 840,
            density = 3f,
            posture = DevicePosture.COMPACT,
        )
        GlideTrail.letterKeys(metrics)
    }

    private fun trailFor(keys: List<GlideKey>, sequence: String, jitterPx: Float = 2f): AnalyzedGlideTrail {
        val collapsed = EnglishGlideDecoder.collapseRepeats(sequence)
        val byChar = keys.associateBy { it.code }
        val waypoints = collapsed.map { byChar.getValue(it) }
        val points = ArrayList<GlidePoint>()
        var time = 100L
        for (i in 0 until waypoints.lastIndex) {
            val a = waypoints[i]
            val b = waypoints[i + 1]
            val steps = 10
            for (s in 0 until steps) {
                val t = s.toFloat() / steps
                val offset = kotlin.math.sin(Math.PI * t).toFloat() * jitterPx
                points.add(
                    GlidePoint(
                        x = a.centerX + (b.centerX - a.centerX) * t + offset,
                        y = a.centerY + (b.centerY - a.centerY) * t - offset * 0.5f,
                        timeMs = time,
                    ),
                )
                time += 12L
            }
        }
        val last = waypoints.last()
        points.add(GlidePoint(last.centerX, last.centerY, time))
        return assertNotNull(GlideTrail.analyze(points, keys))
    }

    @Test
    fun `upgrade8 EnglishGlideDecoder DTW handles repeated letters and contractions`() {
        val dict = EnglishDictionary.shared
        for (word in listOf("remember", "tomorrow", "banana")) {
            val trail = trailFor(qwertyKeys, word, jitterPx = 3f)
            val cands = EnglishGlideDecoder.decode(trail, dict)
            assertTrue(word in cands.take(2), "DTW 应准确解码重复字母词 $word，实际: $cands")
        }
        val dontTrail = trailFor(qwertyKeys, "dont", jitterPx = 3f)
        val dontCands = EnglishGlideDecoder.decode(dontTrail, dict)
        assertTrue("don't" in dontCands.take(2), "滑行 dont 应命中 don't，实际: $dontCands")
    }

    @Test
    fun `upgrade8 PinyinGlideDecoder 3-4 syllable phrase bonus and Microsoft semicolon glide`() {
        val weights = mapOf(
            "weishenme" to 320_000,
            "meiguanxi" to 260_000,
            "buhaoyisi" to 210_000,
        )
        val wsmTrail = trailFor(qwertyKeys, "weishenme", jitterPx = 2f)
        val wsmVariants = PinyinGlideDecoder.decode(wsmTrail, weightOf = { weights[it] ?: 0 })
        assertEquals("weishenme", wsmVariants.firstOrNull()?.input, "三音节词 weishenme 应排第一: $wsmVariants")

        val mgxTrail = trailFor(qwertyKeys, "meiguanxi", jitterPx = 2f)
        val mgxVariants = PinyinGlideDecoder.decode(mgxTrail, weightOf = { weights[it] ?: 0 })
        assertTrue("meiguanxi" in mgxVariants.take(2).map { it.input }, "三音节词 meiguanxi 应在前二: $mgxVariants")

        // 构造含 `;` 键的微软双拼键位，验证 GlideTrail.letterKeys 与 DoublePinyinGlideDecoder 完整支持 `m;tm`（明天）
        val baseMetrics = KeyboardMetricsCalculator.compute(
            layout = KeyboardLayouts.qwerty(showToolbar = false),
            widthPx = 1080,
            heightPx = 840,
            density = 3f,
            posture = DevicePosture.COMPACT,
        )
        val lRect = baseMetrics.keys.first { it.spec.text.equals("l", ignoreCase = true) }
        val semiRect = KeyRect(
            spec = KeySpec(KeyAction.TEXT, ";", ";"),
            left = lRect.right,
            top = lRect.top,
            right = lRect.right + lRect.width,
            bottom = lRect.bottom,
        )
        val msMetrics = baseMetrics.copy(keys = baseMetrics.keys + semiRect)
        val msKeys = GlideTrail.letterKeys(msMetrics)
        assertTrue(msKeys.any { it.code == ';' }, "微软双拼 letterKeys 应包含分号键")

        val msTrail = trailFor(msKeys, "m;tm", jitterPx = 2f)
        val msVariants = DoublePinyinGlideDecoder.decode(
            msTrail,
            DoublePinyinScheme.MICROSOFT,
            weightOf = { if (it == "mingtian") 400_000 else 0 },
        )
        assertEquals("m;tm", msVariants.firstOrNull()?.input, "微软双拼滑行 m;tm 应排第一: $msVariants")
    }

    @Test
    fun `upgrade8 UserWordCode fuzzyPriorityCodes supports 4 to 6 syllable phrases and f_hu or v_u`() {
        // 4 音节成语：suishisuidi (sh_s) 展开多音节模糊码
        val fourSyl = UserWordCode.fuzzyPriorityCodes(
            code = "suishisuidi",
            fullPinyin = true,
            scheme = DoublePinyinScheme.XIAOHE,
            fuzzyIds = setOf("sh_s"),
        )
        assertTrue("shuishisuidi" in fourSyl || "suisisuidi" in fourSyl, "4 音节应展开模糊置顶码: $fourSyl")

        // 5 音节短语也支持展开（之前 MAX_FUZZY_SYLLABLES = 3 会静默放弃）
        val fiveSyl = UserWordCode.fuzzyPriorityCodes(
            code = "shishizaizai",
            fullPinyin = true,
            scheme = DoublePinyinScheme.XIAOHE,
            fuzzyIds = setOf("sh_s"),
        )
        assertTrue(fiveSyl.size > 1, "4–6 音节模糊置顶码不应被截断: $fiveSyl")

        // f_hu 与 v_u 模糊置顶码
        val fHu = UserWordCode.fuzzyPriorityCodes("hua", fullPinyin = true, DoublePinyinScheme.XIAOHE, setOf("f_hu"))
        assertTrue("fa" in fHu, "hua 在 f_hu 下应展开 fa: $fHu")
        val vU = UserWordCode.fuzzyPriorityCodes("luse", fullPinyin = true, DoublePinyinScheme.XIAOHE, setOf("v_u"))
        assertTrue("lvse" in vU, "luse 在 v_u 下应展开 lvse: $vU")
    }
}
