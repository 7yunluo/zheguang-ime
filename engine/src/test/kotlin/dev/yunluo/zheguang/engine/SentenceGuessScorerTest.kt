// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.BertVocab
import kotlin.math.ln
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SentenceGuessScorerTest {

    @Test
    fun simultaneousHomophoneAndNeighborCorrectionsRespectProtectedWords() {
        val request = SentenceGuessRequest(
            candidate = "起是我想明廷出去玩",
            rawInput = "qiuiwoxlmktkiuquwj",
            inputKind = GuessInputKind.DOUBLE_PINYIN,
        )
        val words = mapOf(
            "qi shi" to listOf(GuessSyllableWord("其实", 244945)),
            "qi shi wo" to listOf(GuessSyllableWord("其实我", 5506)),
            "ming tian" to listOf(GuessSyllableWord("明天", 46000)),
        )
        fun propose(req: SentenceGuessRequest) = SentenceGuessScorer.proposeKeyboardLattice(
            request = req,
            wordsForSyllables = { words[it].orEmpty() },
            topCharsForSyllable = { emptyList() },
            wordExists = { it == "明廷" || it == "出去玩" },
            wordWeight = { if (it == "明廷") 122L else 0L },
        )
        val results = propose(request)
        assertTrue(results.size <= 28)
        assertTrue(results.any { it.text == "其实我想明天出去玩" && it.edits == 3 && it.totalKeyCost <= 0.6 })
        val protected = propose(request.copy(protectedWords = setOf("起是")))
        assertTrue(protected.isNotEmpty() && protected.all { it.text.startsWith("起是") })
        assertTrue(SentenceGuessScorer.keystrokeCost(
            "hang", listOf("hang", "xing"), listOf("xing"), GuessInputKind.FULL_PINYIN,
        ) > 0.0)
    }

    private val mockReadings: Map<Char, List<String>> = mapOf(
        '我' to listOf("wo"),
        '的' to listOf("de", "di"),
        '电' to listOf("dian"),
        '脑' to listOf("nao"),
        '花' to listOf("hua"),
        '坏' to listOf("huai"),
        '了' to listOf("le", "liao"),
        '今' to listOf("jin"),
        '天' to listOf("tian"),
        '新' to listOf("xin"),
        '心' to listOf("xin"),
        '情' to listOf("qing"),
        '很' to listOf("hen"),
        '好' to listOf("hao"),
        '苹' to listOf("ping"),
        '果' to listOf("guo"),
        '手' to listOf("shou"),
        '机' to listOf("ji"),
        '华' to listOf("hua"),
        '为' to listOf("wei"),
        '吃' to listOf("chi"),
        '五' to listOf("wu"),
        '午' to listOf("wu"),
        '饭' to listOf("fan"),
        '知' to listOf("zhi"),
        '道' to listOf("dao"),
        '资' to listOf("zi"),
        '老' to listOf("lao"),
        '师' to listOf("shi"),
        '恼' to listOf("nao"),
        '明' to listOf("ming"),
        '听' to listOf("ting"),
        '日' to listOf("ri"),
        '方' to listOf("fang"),
        '舟' to listOf("zhou"),
        '最' to listOf("zui"),
        '玩' to listOf("wan"),
        '挑' to listOf("tiao"),
        '起' to listOf("qi"),
        '气' to listOf("qi"),
        '不' to listOf("bu"),
        '咋' to listOf("za"),
        '地' to listOf("di", "de"),
        '觉' to listOf("jue", "jiao"),
    )

    private fun readings(ch: Char): List<String> = mockReadings[ch].orEmpty()

    private fun keepPosition(ch: Char): PositionLogits =
        PositionLogits(origLogProb = ln(0.95).toFloat(), topK = listOf(TokenChoice(ch, ln(0.95).toFloat())))

    private fun suggestPosition(
        origProb: Double,
        altChar: Char,
        altProb: Double,
    ): PositionLogits = PositionLogits(
        origLogProb = ln(origProb).toFloat(),
        topK = listOf(TokenChoice(altChar, ln(altProb).toFloat())),
    )

    @Test
    fun `shouldTrigger requires at least 2 syllables and respects input kind`() {
        assertFalse(SentenceGuessScorer.shouldTrigger("wo", "我", GuessInputKind.FULL_PINYIN))
        assertTrue(SentenceGuessScorer.shouldTrigger("nihao", "你好", GuessInputKind.FULL_PINYIN))
        assertFalse(SentenceGuessScorer.shouldTrigger("a", "啊", GuessInputKind.FULL_PINYIN))

        // Double pinyin requires >= 4 keys (2 syllables)
        assertFalse(SentenceGuessScorer.shouldTrigger("ni", "你好", GuessInputKind.DOUBLE_PINYIN))
        assertTrue(SentenceGuessScorer.shouldTrigger("nihk", "你好", GuessInputKind.DOUBLE_PINYIN))

        // 9-key requires >= 2 digits
        assertFalse(SentenceGuessScorer.shouldTrigger("6", "你好", GuessInputKind.NINE_KEY))
        assertTrue(SentenceGuessScorer.shouldTrigger("64", "你好", GuessInputKind.NINE_KEY))

        // Overly long candidate rejected
        val longCand = "我".repeat(50)
        assertFalse(SentenceGuessScorer.shouldTrigger("wo".repeat(50), longCand, GuessInputKind.FULL_PINYIN))
    }

    @Test
    fun `extractTrailingContext stops at sentence boundary`() {
        assertEquals("我想说", SentenceGuessScorer.extractTrailingContext("上句结束。我想说", 16))
        assertEquals("第二行", SentenceGuessScorer.extractTrailingContext("第一行\n第二行", 16))
        assertEquals("四五六", SentenceGuessScorer.extractTrailingContext("一二三四五六", 3))
    }

    @Test
    fun `stripToneMarks removes pinyin tone diacritics`() {
        assertEquals("huai", SentenceGuessScorer.stripToneMarks("huài"))
        assertEquals("lv", SentenceGuessScorer.stripToneMarks("lǜ"))
        assertEquals("nv", SentenceGuessScorer.stripToneMarks("nǚ"))
        assertEquals("zhong", SentenceGuessScorer.stripToneMarks("zhōng"))
    }

    @Test
    fun `keystrokeCost ranks homophone fuzzy omission and unrelated properly`() {
        val homophone = SentenceGuessScorer.syllablePairCost("xin", "xin", GuessInputKind.FULL_PINYIN)
        val fuzzy = SentenceGuessScorer.syllablePairCost("zhi", "zi", GuessInputKind.FULL_PINYIN)
        val omission = SentenceGuessScorer.syllablePairCost("hua", "huai", GuessInputKind.FULL_PINYIN)
        val unrelated = SentenceGuessScorer.syllablePairCost("ping", "hua", GuessInputKind.FULL_PINYIN)

        assertEquals(0.0, homophone, 1e-6)
        assertTrue(fuzzy in 0.2..0.5, "fuzzy=$fuzzy")
        assertTrue(omission in 0.7..1.0, "omission=$omission")
        assertTrue(unrelated >= 4.0, "unrelated=$unrelated")

        // Double pinyin: Xiaohe "tian"(tm) vs "ting"(tk) shares initial 't', 'm' and 'k' are neighbors
        val dpNeighbor = SentenceGuessScorer.syllablePairCost(
            "tian",
            "ting",
            GuessInputKind.DOUBLE_PINYIN,
            DoublePinyinScheme.XIAOHE,
        )
        assertTrue(dpNeighbor < 0.7, "dpNeighbor=$dpNeighbor")

        // Double pinyin strict neighbor check: qi vs di and tiao(tn) vs jiao(jn) are NOT neighbors
        val dpFarQiDi = SentenceGuessScorer.syllablePairCost(
            "qi",
            "di",
            GuessInputKind.DOUBLE_PINYIN,
            DoublePinyinScheme.XIAOHE,
        )
        val dpFarTiaoJiao = SentenceGuessScorer.syllablePairCost(
            "tiao",
            "jiao",
            GuessInputKind.DOUBLE_PINYIN,
            DoublePinyinScheme.XIAOHE,
        )
        assertTrue(dpFarQiDi >= 2.2, "dpFarQiDi=$dpFarQiDi")
        assertTrue(dpFarTiaoJiao >= 2.2, "dpFarTiaoJiao=$dpFarTiaoJiao")
    }

    @Test
    fun `score corrects omission typo in full sentence`() {
        // "我的电脑花了" -> "我的电脑坏了" (hua -> huai omission, high LM gain)
        val req = SentenceGuessRequest(
            candidate = "我的电脑花了",
            rawInput = "wodediannaohuale",
            reading = "wo de dian nao hua le",
            inputKind = GuessInputKind.FULL_PINYIN,
        )
        val positions = listOf(
            keepPosition('我'),
            keepPosition('的'),
            keepPosition('电'),
            keepPosition('脑'),
            suggestPosition(origProb = 0.01, altChar = '坏', altProb = 0.92),
            keepPosition('了'),
        )
        val res = SentenceGuessScorer.score(req, positions, readingsProvider = ::readings)
        assertNotNull(res)
        assertEquals("我的电脑坏了", res.text)
        assertEquals(1, res.edits)
    }

    @Test
    fun `score corrects homophone typo in phrase`() {
        // "今天新情很好" -> "今天心情很好"
        val req = SentenceGuessRequest(
            candidate = "今天新情很好",
            rawInput = "jintianxinqinghenhao",
            reading = "jin tian xin qing hen hao",
            inputKind = GuessInputKind.FULL_PINYIN,
        )
        val positions = listOf(
            keepPosition('今'),
            keepPosition('天'),
            suggestPosition(origProb = 0.02, altChar = '心', altProb = 0.90),
            keepPosition('情'),
            keepPosition('很'),
            keepPosition('好'),
        )
        val res = SentenceGuessScorer.score(req, positions, readingsProvider = ::readings)
        assertNotNull(res)
        assertEquals("今天心情很好", res.text)
        assertEquals(1, res.edits)
    }

    @Test
    fun `score rejects unrelated semantic substitution despite high LM gain`() {
        // "苹果手机" should NOT be rewritten to "华为手机" because ping->hua & guo->wei have high keystroke cost
        val req = SentenceGuessRequest(
            candidate = "苹果手机",
            rawInput = "pingguoshouji",
            reading = "ping guo shou ji",
            inputKind = GuessInputKind.FULL_PINYIN,
        )
        val positions = listOf(
            suggestPosition(origProb = 0.02, altChar = '华', altProb = 0.85),
            suggestPosition(origProb = 0.02, altChar = '为', altProb = 0.85),
            keepPosition('手'),
            keepPosition('机'),
        )
        val res = SentenceGuessScorer.score(req, positions, readingsProvider = ::readings)
        assertNull(res)
    }

    @Test
    fun `score respects protected user words`() {
        val req = SentenceGuessRequest(
            candidate = "今天新情很好",
            rawInput = "jintianxinqinghenhao",
            reading = "jin tian xin qing hen hao",
            protectedWords = setOf("今天新情很好"),
        )
        val positions = listOf(
            keepPosition('今'),
            keepPosition('天'),
            suggestPosition(origProb = 0.01, altChar = '心', altProb = 0.95),
            keepPosition('情'),
            keepPosition('很'),
            keepPosition('好'),
        )
        assertNull(SentenceGuessScorer.score(req, positions, readingsProvider = ::readings))
    }

    @Test
    fun `score protects known 3-char dictionary proper nouns like 明日方舟`() {
        val dict = setOf("明日方舟", "好玩", "天气", "挑起")
        val req = SentenceGuessRequest(
            candidate = "明日方舟好玩",
            rawInput = "mkrifhvzhcwj",
            reading = "ming ri fang zhou hao wan",
            inputKind = GuessInputKind.DOUBLE_PINYIN,
            doublePinyinScheme = DoublePinyinScheme.XIAOHE,
        )
        val positions = listOf(
            keepPosition('明'),
            keepPosition('日'),
            keepPosition('方'),
            suggestPosition(origProb = 0.01, altChar = '最', altProb = 0.90),
            keepPosition('好'),
            keepPosition('玩'),
        )
        assertNull(
            SentenceGuessScorer.score(
                req,
                positions,
                readingsProvider = ::readings,
                wordExists = { it in dict },
            ),
        )
    }

    @Test
    fun `scoreSpans corrects coupled 2-char double-pinyin typo 今天挑起不咋地 to 今天天气不咋地`() {
        val dict = setOf("今天", "天气", "挑起")
        val req = SentenceGuessRequest(
            candidate = "今天挑起不咋地",
            rawInput = "jbtmtnqibuzadi",
            reading = "jin tian tiao qi bu za di",
            inputKind = GuessInputKind.DOUBLE_PINYIN,
            doublePinyinScheme = DoublePinyinScheme.XIAOHE,
        )
        val span = SpanLogits(
            startIndex = 2,
            first = PositionLogits(
                origLogProb = ln(1e-5).toFloat(),
                topK = listOf(
                    TokenChoice('天', ln(0.012).toFloat()),
                    TokenChoice('觉', ln(0.014).toFloat()),
                ),
            ),
            second = PositionLogits(
                origLogProb = ln(1e-5).toFloat(),
                topK = listOf(
                    TokenChoice('得', ln(0.75).toFloat()),
                    TokenChoice('气', ln(0.018).toFloat()),
                ),
            ),
        )
        val res = SentenceGuessScorer.scoreSpans(
            req,
            listOf(span),
            readingsProvider = ::readings,
            wordExists = { it in dict },
        )
        assertNotNull(res)
        assertEquals("今天天气不咋地", res.text)
        assertEquals(2, res.edits)
    }

    @Test
    fun `encodeInput and extractPositionTopK work end to end on synthetic logits`() {
        val lines = ArrayList<String>(BertVocab.MIN_TOKENS)
        lines.add("[PAD]")
        lines.add("[UNK]")
        lines.add("[CLS]")
        lines.add("[SEP]")
        lines.add("电")
        lines.add("脑")
        lines.add("花")
        lines.add("坏")
        while (lines.size < BertVocab.MIN_TOKENS) {
            lines.add("tok_${lines.size}")
        }
        val vocab = BertVocab.fromLines(lines)!!
        val encoded = SentenceGuessScorer.encodeInput(vocab, "花", "电脑")
        assertEquals(1 + 2, encoded.candidateOffset)
        assertEquals(vocab.clsId.toLong(), encoded.inputIds.first())
        assertEquals(vocab.sepId.toLong(), encoded.inputIds.last())

        val logits = FloatArray(vocab.size) { -5.0f }
        logits[6] = 0.5f // '花'
        logits[7] = 6.0f // '坏'
        val pos = SentenceGuessScorer.extractPositionTopK(logits, origTokenId = 6, vocab = vocab, topK = 4)
        assertTrue(pos.topK.isNotEmpty())
        assertEquals('坏', pos.topK[0].char)
        assertTrue(pos.topK[0].logProb > pos.origLogProb + 4.0f)
    }

    @Test
    fun `BarCandidates withGuess places guess at slot 2 and deduplicates`() {
        val base = listOf("我的电脑花了", "我的电脑", "我的电脑坏了", "我的")
        val updated = BarCandidates.withGuess(base, "我的电脑坏了")
        assertEquals(listOf("我的电脑花了", "我的电脑坏了", "我的电脑", "我的"), updated)

        // Same as slot 1 -> unchanged
        assertEquals(base, BarCandidates.withGuess(base, "我的电脑花了"))

        // Empty base -> unchanged
        assertEquals(emptyList(), BarCandidates.withGuess(emptyList(), "我的电脑坏了"))
    }

    @Test
    fun `proposeHomophoneLexicon and selectBestReranked correct modern words like 外卖`() {
        val readingsMap = mapOf(
            '点' to listOf("dian"),
            '个' to listOf("ge"),
            '外' to listOf("wai"),
            '买' to listOf("mai"),
            '卖' to listOf("mai"),
        )
        val topBySyl = mapOf("mai" to listOf('卖', '买'))
        val dict = setOf("外卖", "奶茶")
        val req = SentenceGuessRequest(
            candidate = "点个外买",
            rawInput = "diangewaimai",
            reading = "dian ge wai mai",
            inputKind = GuessInputKind.FULL_PINYIN,
        )
        val proposals = SentenceGuessScorer.proposeHomophoneLexicon(
            request = req,
            topCharsForSyllable = { topBySyl[it].orEmpty() },
            readingsProvider = { readingsMap[it].orEmpty() },
            wordExists = { it in dict },
        )
        assertTrue(proposals.any { it.text == "点个外卖" && it.edits == 1 && it.totalKeyCost == 0.0 })

        val rProps = listOf(
            GuessProposal("点个外卖", totalKeyCost = 0.0, edits = 1, lexAdj = 0.85),
            GuessProposal("点个外脉", totalKeyCost = 0.0, edits = 1, lexAdj = 0.0),
        )
        val picked = SentenceGuessScorer.selectBestReranked(
            req,
            rProps,
            floatArrayOf(-4.20f, -2.50f, -4.10f),
        )
        assertNotNull(picked)
        assertEquals("点个外卖", picked.text)

        val rejected = SentenceGuessScorer.selectBestReranked(
            req,
            rProps,
            floatArrayOf(-2.50f, -2.45f, -3.50f),
        )
        assertNull(rejected)
    }

    @Test
    fun `proposeKeyboardLattice recovers double-pinyin neighbor typos like 我想明廷出去玩 and 今天许晴很好`() {
        val readingsMap = mapOf(
            '我' to listOf("wo"),
            '想' to listOf("xiang"),
            '明' to listOf("ming"),
            '廷' to listOf("ting"),
            '天' to listOf("tian"),
            '出' to listOf("chu"),
            '去' to listOf("qu"),
            '玩' to listOf("wan"),
            '今' to listOf("jin"),
            '许' to listOf("xu"),
            '晴' to listOf("qing"),
            '很' to listOf("hen"),
            '好' to listOf("hao"),
            '匿' to listOf("ni"),
            '名' to listOf("ming"),
            '听' to listOf("ting"),
            '吗' to listOf("ma"),
        )
        val sylWords = mapOf(
            "ming tian" to listOf(GuessSyllableWord("明天", 50_000L)),
            "xin qing" to listOf(GuessSyllableWord("心情", 20_000L)),
        )
        val topChars = mapOf("ni" to listOf('你', '泥'))
        val dict = setOf("明廷", "明天", "出去", "匿名", "许晴", "心情", "今天", "很好")

        val reqA = SentenceGuessRequest(
            candidate = "我想明廷出去玩",
            rawInput = "woxlmktkiuquwj",
            inputKind = GuessInputKind.DOUBLE_PINYIN,
            doublePinyinScheme = DoublePinyinScheme.XIAOHE,
        )
        val propsA = SentenceGuessScorer.proposeKeyboardLattice(
            request = reqA,
            wordsForSyllables = { sylWords[it].orEmpty() },
            topCharsForSyllable = { topChars[it].orEmpty() },
            readingsProvider = { readingsMap[it].orEmpty() },
            wordExists = { it in dict },
        )
        assertTrue(propsA.any { it.text == "我想明天出去玩" && it.edits == 1 && it.totalKeyCost <= 0.60 })

        // Raw double-pinyin key neighbor xv -> xb (许晴 -> 心情)
        val reqB = SentenceGuessRequest(
            candidate = "今天许晴很好",
            rawInput = "jbtmxvqkhfhc",
            inputKind = GuessInputKind.DOUBLE_PINYIN,
            doublePinyinScheme = DoublePinyinScheme.XIAOHE,
        )
        val propsB = SentenceGuessScorer.proposeKeyboardLattice(
            request = reqB,
            wordsForSyllables = { sylWords[it].orEmpty() },
            topCharsForSyllable = { topChars[it].orEmpty() },
            readingsProvider = { readingsMap[it].orEmpty() },
            wordExists = { it in dict },
        )
        assertTrue(propsB.any { it.text == "今天心情很好" && it.edits == 2 && it.totalKeyCost <= 0.60 })

        // Viterbi boundary-shift repair: 匿名听出去玩吗 -> 你明天出去玩吗
        val reqC = SentenceGuessRequest(
            candidate = "匿名听出去玩吗",
            rawInput = "nimktkiuquwjma",
            inputKind = GuessInputKind.DOUBLE_PINYIN,
            doublePinyinScheme = DoublePinyinScheme.XIAOHE,
        )
        val propsC = SentenceGuessScorer.proposeKeyboardLattice(
            request = reqC,
            wordsForSyllables = { sylWords[it].orEmpty() },
            topCharsForSyllable = { topChars[it].orEmpty() },
            readingsProvider = { readingsMap[it].orEmpty() },
            wordExists = { it in dict },
        )
        assertTrue(propsC.any { it.text == "你明天出去玩吗" && it.edits == 3 && it.totalKeyCost <= 0.60 })
        assertTrue(propsC.all { it.source == CandidateSource.KEYBOARD_LATTICE })
    }

    @Test
    fun `提案来源标记、终审拒绝原因与 GuessTrace 格式正确`() {
        val dict = setOf("外卖", "今天", "心情", "很好", "今天心情很好")
        val req = SentenceGuessRequest(
            candidate = "今天新情很好",
            rawInput = "jintianxinqinghenhao",
            reading = "jin tian xin qing hen hao",
            inputKind = GuessInputKind.FULL_PINYIN,
        )
        val p1 = SentenceGuessScorer.proposePass1(
            request = req,
            positions = listOf(
                keepPosition('今'),
                keepPosition('天'),
                suggestPosition(0.02, '心', 0.90),
                keepPosition('情'),
                keepPosition('很'),
                keepPosition('好'),
            ),
            readingsProvider = ::readings,
            wordExists = { it in dict },
        )
        assertTrue(p1.isNotEmpty() && p1.all { it.source == CandidateSource.MACBERT })
        assertTrue(p1.any { it.text == "今天心情很好" && it.trustedDictionaryHit })

        val homReq = SentenceGuessRequest(
            candidate = "点个外买",
            rawInput = "diangewaimai",
            reading = "dian ge wai mai",
            inputKind = GuessInputKind.FULL_PINYIN,
        )
        val hProps = SentenceGuessScorer.proposeHomophoneLexicon(
            request = homReq,
            topCharsForSyllable = { if (it == "mai") listOf('卖', '买') else emptyList() },
            readingsProvider = {
                mapOf('点' to listOf("dian"), '个' to listOf("ge"), '外' to listOf("wai"), '买' to listOf("mai"), '卖' to listOf("mai"))[it].orEmpty()
            },
            wordExists = { it in dict },
        )
        assertTrue(hProps.isNotEmpty() && hProps.all { it.source == CandidateSource.HOMOPHONE_LEXICON })

        val emptySel = SentenceGuessScorer.selectBestRerankedDetailed(homReq, emptyList(), floatArrayOf(-3.0f))
        assertEquals("empty_proposals", emptySel.rejectedReason)

        val lowDelta = SentenceGuessScorer.selectBestRerankedDetailed(
            homReq,
            listOf(GuessProposal("点个外卖", 0.0, 1, 0.85, source = CandidateSource.HOMOPHONE_LEXICON)),
            floatArrayOf(-3.0f, -2.8f),
        )
        assertNull(lowDelta.result)
        assertEquals("below_min_delta", lowDelta.rejectedReason)

        val lowThresh = SentenceGuessScorer.selectBestRerankedDetailed(
            homReq,
            listOf(GuessProposal("点个外卖", 0.5, 1, 0.0, source = CandidateSource.MACBERT)),
            floatArrayOf(-3.0f, -2.2f), // delta = 0.8 * 4 = 3.2 >= 2.5, final = 3.2 - 1.05 = 2.15 < 2.8
        )
        assertNull(lowThresh.result)
        assertEquals("below_threshold", lowThresh.rejectedReason)

        val accepted = SentenceGuessScorer.selectBestRerankedDetailed(
            homReq,
            listOf(GuessProposal("点个外卖", 0.0, 1, 0.85, source = CandidateSource.HOMOPHONE_LEXICON)),
            floatArrayOf(-4.2f, -2.5f),
        )
        assertNotNull(accepted.result)
        assertEquals("accepted", accepted.rejectedReason)

        val trace = GuessTrace(
            guessInput = "diangewaimai",
            baseCandidate = "点个外买",
            proposalCount = 1,
            proposalSources = mapOf(CandidateSource.HOMOPHONE_LEXICON to 1),
            rerankerUsed = true,
            rerankerBestDelta = accepted.bestDelta,
            keyCost = 0.0,
            edits = 1,
            accepted = true,
            rejectedReason = "accepted",
            latencyMs = 1.25,
        ).toTraceString()
        assertTrue(trace.contains("guess_input=diangewaimai"))
        assertTrue(trace.contains("proposal_sources=homophone_lexicon:1"))
        assertTrue(trace.contains("reranker_used=true"))
        assertTrue(trace.contains("accepted=true"))
    }
}
