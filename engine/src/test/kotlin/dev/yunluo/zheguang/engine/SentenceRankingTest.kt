// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.CorrectionStrength
import dev.yunluo.zheguang.core.UserPriorityOrder
import dev.yunluo.zheguang.core.UserWordEntry
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SentenceRankingTest {
    @Test
    fun completionNeedsContextMatchingReadingAndClearLead() {
        val words = listOf("和错")
        fun rank(context: String, allow: Boolean, gain: Float) = CandidateReranker.rank(
            words, context, emptySet(), "he'cuo", { "he'cuo" }, dictionary,
            allowed = { allow || it != "喝错" },
        ) { _, choices ->
            assertTrue(choices.size <= 8)
            FloatArray(choices.size) { if (choices[it] == "喝错") -6f + gain else -6f }
        }
        assertEquals(listOf("喝错", "和错"), rank("咖啡会不会", true, 3f))
        assertEquals(words, rank("咖啡会不会", true, 0.2f))
        assertEquals(words, rank("咖啡会不会", false, 3f))
        assertEquals(words, rank("", true, 3f))
    }

    @Test
    fun matchingAssociationCanSupplyAnEntireMissingPhrase() {
        val words = listOf("前夕", "千禧")
        val ranked = CandidateReranker.rank(
            words, "易烊", emptySet(), "qian'xi", { "qian'xi" }, dictionary,
        ) { _, choices ->
            FloatArray(choices.size) { if (choices[it] == "千玺") -1f else -5f }
        }
        assertEquals(listOf("千玺", "前夕", "千禧"), ranked)
    }

    @Test
    fun rankingUsesOneBatchForAlternativesAndKeepsEmojiWithItsWord() {
        val words = listOf("与", "于", "雨", "🌧", "鱼", "语", "玉", "遇")
        var batches = 0
        val ranked = CandidateReranker.rank(words, "这是火星", setOf("玉"), "yu", { "yu" }) { _, choices ->
            batches++
            assertEquals(listOf("与", "于", "雨", "鱼", "语"), choices)
            floatArrayOf(-1f, -7f, -3f, -6f, -1.2f)
        }
        assertEquals(1, batches)
        assertEquals(listOf("与", "语", "雨", "🌧", "于", "鱼", "玉", "遇"), ranked)
    }

    @Test
    fun rankingKeepsPinnedWordsAndMovesOnlyMatchingReadings() {
        val words = listOf("实施", "事实", "试试", "实事", "诗史", "是")
        val reading = "shi shi"
        fun rank(pinned: Set<String>, scores: FloatArray?) = CandidateReranker.rank(
            words, "我来", pinned, reading, { if (it == "诗史") "other" else reading },
        ) { context, choices ->
            assertEquals("我来", context)
            assertEquals(listOf("实施", "事实", "试试", "实事"), choices)
            scores
        }
        val scores = floatArrayOf(-5.8f, -7.4f, -2.6f, -6f)
        assertEquals(listOf("试试", "实施", "事实", "实事", "诗史", "是"), rank(emptySet(), scores))
        assertEquals(words, rank(setOf("实施"), scores))
        val emoji = CandidateReranker.rank(
            listOf("马", "🐴", "吗"), "你好吗", emptySet(), "ma", { "ma" },
        ) { _, _ -> floatArrayOf(-5f, -1f) }
        assertEquals(listOf("吗", "马", "🐴"), emoji)
        assertEquals(words, rank(emptySet(), floatArrayOf(-3f, -2.8f, -2.6f, -2.5f)))
        assertEquals(words, rank(emptySet(), null))
        assertEquals(words, rank(emptySet(), floatArrayOf(Float.NaN, 1f, 2f, 3f)))
    }

    private val scheme = DoublePinyinScheme.XIAOHE

    private fun refine(
        first: String,
        reading: String,
        strength: CorrectionStrength = CorrectionStrength.CAREFUL,
        protected: Set<String> = emptySet(),
        blocked: Set<String> = emptySet(),
        code: String = DoublePinyin.encode(reading.split(' '), scheme),
    ) = SentenceRanking.refine(
        listOf(first, "我"), code, reading, dictionary, GuessInputKind.DOUBLE_PINYIN,
        scheme, strength, protectedWords = protected, blocked = blocked,
    )

    @Test
    fun neighborCorrectionAndOriginalRemainSelectable() {
        val original = "其实我想明廷出去玩"
        val reading = "qi shi wo xiang ming ting chu qu wan"
        val result = checkNotNull(refine(original, reading, code = "qiuiwoxlmktkiuquwj"))
        assertEquals(listOf("其实我想明天出去玩", original, "我"), result.candidates)
        assertEquals("qiuiwoxlmktmiuquwj", result.correctedCode)
        assertEquals("qi'shi'wo'xiang'ming'tian'chu'qu'wan", result.reading)
        assertNull(refine(original, reading, CorrectionStrength.NEVER))
        assertNull(refine(original, reading, protected = setOf("明廷")))
        assertNull(refine(original, reading, blocked = setOf("其实我想明天出去玩")))
        assertNull(refine(original, reading, code = "qiuiwoxlmktkiuquw"))
        assertNull(refine("明廷的历史", "ming ting de li shi"))
        assertEquals("其实我想明天出去玩一下", refine(original + "一下", reading + " yi xia")?.word)
    }

    @Test
    fun endingRespectsMeasureWordAndWorksAcrossKeyboards() {
        val reading = "zhu yao hai shi kan zi ji ba"
        val syllables = reading.split(' ')
        for (kind in listOf(GuessInputKind.FULL_PINYIN, GuessInputKind.NINE_KEY, GuessInputKind.DOUBLE_PINYIN)) {
            for (layout in DoublePinyinScheme.entries) {
                val input = when (kind) {
                    GuessInputKind.FULL_PINYIN -> UserWordCode.full(syllables)
                    GuessInputKind.NINE_KEY -> UserWordCode.nineDigits(syllables)
                    else -> DoublePinyin.encode(syllables, layout)
                }
                val result = SentenceRanking.refine(
                    listOf("主要还是看自己把"), input, reading, dictionary, kind, layout, CorrectionStrength.NEVER,
                )
                assertEquals("主要还是看自己吧", result?.word)
            }
        }
        assertNull(refine("再给我一把", "zai gei wo yi ba"))
        assertNull(refine("我来试试看", "wo lai shi shi kan"))
        assertNull(refine("我想来试试看", "wo xiang lai shi shi kan"))
    }

    @Test
    fun importedFragmentsDoNotLockTheSentence() {
        val trusted = (1..80).map { "无关词$it" }.toSet() + "李织烟"
        val protected = SentenceRanking.protectedWords("主要还是看自己把", trusted, dictionary)
        assertTrue(protected.isEmpty())
        assertEquals("主要还是看自己吧",
            refine("主要还是看自己把", "zhu yao hai shi kan zi ji ba", protected = protected)?.word)
        assertEquals(setOf("李织烟"), SentenceRanking.protectedWords("我不认识李织烟", trusted, dictionary))
        assertNull(refine("主要还是看自己把", "zhu yao hai shi kan zi ji ba", protected = setOf("自己把")))
    }

    @Test
    fun predictionCanRepairBothEndsUsingBundledDictionary() {
        val prediction = File("../engine-rime/src/main/assets/rime/zheguang_pinyin_26.dict.yaml")
            .useLines { SentenceLexicon.read(it, prediction = true) }
        val examples = listOf(
            Triple("qiuiwoxlmktkiuquwj", "起是我想明廷出去玩", "其实我想明天出去玩"),
            Triple("wolduiuikj", "我来是是看", "我来试试看"),
            Triple("woxllduiuikj", "我向来是是看", "我想来试试看"),
            Triple("vuychduikjzijiba", "主要还是看自己把", "主要还是看自己吧"),
        )
        for ((code, original, expected) in examples) {
            val proposals = SentenceGuessScorer.proposeKeyboardLattice(
                request = SentenceGuessRequest(original, code, inputKind = GuessInputKind.DOUBLE_PINYIN),
                wordsForSyllables = prediction::homophones,
                topCharsForSyllable = prediction::topChars,
                wordExists = prediction.words::contains,
                wordWeight = prediction::weightOf,
            )
            assertTrue(proposals.take(26).any { it.text == expected }, "$original → $expected: " + proposals.map { it.text })
        }
    }

    @Test
    fun oneOffFragmentDoesNotOverrideCompleteWord() {
        val weak = UserWordEntry("我来试是", "wo lai shi shi", 1)
        assertTrue(!UserPriorityOrder.canCompose(weak, manual = false))
        assertTrue(UserPriorityOrder.canCompose(weak, manual = true))
        assertTrue(UserPriorityOrder.canCompose(weak.copy(count = 3), manual = false))
        val restored = SentenceRanking.preferCompleteEnding(
            listOf(weak.word, "我来试试", "我来"), dictionary, weak.pinyin,
        ) { weak.pinyin }
        assertEquals(listOf("我来试试", weak.word, "我来"), restored)
    }

    @Test
    fun lmRefinementRepairsStructuralAndLongSentencePatterns() {
        // 1) A不AB 结构模式：惨不参与 -> 参不参与（全拼与小鹤双拼均生效）
        val canFull = SentenceRanking.refineWithLm(
            candidates = listOf("惨不参与", "餐补参与", "残部参与", "餐补"),
            input = "canbucanyu",
            reading = "can'bu'can'yu",
            dictionary = dictionary,
            kind = GuessInputKind.FULL_PINYIN,
            scheme = scheme,
            spellingOf = { if (it.length == 4) "can'bu'can'yu" else "can'bu" },
        ) { _, batch, _ ->
            FloatArray(batch.size) { i ->
                when (batch[i]) {
                    "参不参与" -> -5.15f
                    "惨不参与" -> -6.05f
                    else -> -7.0f
                }
            }
        }
        assertEquals("参不参与", canFull?.word)
        assertEquals("参不参与", canFull?.candidates?.first())

        val canFlypy = SentenceRanking.refineWithLm(
            candidates = listOf("惨不参与", "餐补"),
            input = "cjbucjyu",
            reading = "can'bu'can'yu",
            dictionary = dictionary,
            kind = GuessInputKind.DOUBLE_PINYIN,
            scheme = DoublePinyinScheme.XIAOHE,
        ) { _, batch, _ ->
            FloatArray(batch.size) { i -> if (batch[i] == "参不参与") -5.15f else -6.10f }
        }
        assertEquals("参不参与", canFlypy?.word)

        // 2) 想喝人贴贴 -> 想和人贴贴（2 字同音词替换）
        val tie = SentenceRanking.refineWithLm(
            candidates = listOf("想喝人贴贴", "想喝认贴贴", "想和"),
            input = "xlherftptp",
            reading = "xiang'he'ren'tie'tie",
            dictionary = dictionary,
            kind = GuessInputKind.DOUBLE_PINYIN,
            scheme = DoublePinyinScheme.XIAOHE,
        ) { _, batch, _ ->
            FloatArray(batch.size) { i ->
                when (batch[i]) {
                    "想和人贴贴" -> -3.6f
                    "想喝人贴贴" -> -4.3f
                    else -> -6.5f
                }
            }
        }
        assertEquals("想和人贴贴", tie?.word)

        // 3) 深层同音词（第 7 位「有雨」）：明天天气预报说由于 -> 明天天气预报说有雨
        val rain = SentenceRanking.refineWithLm(
            candidates = listOf("明天天气预报说由于", "明天"),
            input = "mingtiantianqiyubaoshuoyouyu",
            reading = "ming'tian'tian'qi'yu'bao'shuo'you'yu",
            dictionary = dictionary,
            kind = GuessInputKind.FULL_PINYIN,
            scheme = scheme,
        ) { _, batch, _ ->
            // 前缀链给尾字「于」高惊奇度以触发热点深查，真实句「有雨」给显著更高总分
            FloatArray(batch.size) { i ->
                val t = batch[i]
                when {
                    t == "明天天气预报说有雨" -> -3.2f
                    t == "明天天气预报说由于" -> -4.2f
                    t.length < 9 && t.endsWith("由") -> -3.3f
                    t.length < 9 -> -3.0f
                    else -> -4.5f
                }
            }
        }
        assertEquals("明天天气预报说有雨", rain?.word)

        // 4) 极高惊奇度 4 字跨界 2+2 重切分：大堡礁本 -> 打包脚本
        val script = SentenceRanking.refineWithLm(
            candidates = listOf("大堡礁本里漏掉了资源文件的拷贝", "大堡礁"),
            input = "dabaojiaobenliloudiaoleziyuanwenjiandekaobei",
            reading = "da'bao'jiao'ben'li'lou'diao'le'zi'yuan'wen'jian'de'kao'bei",
            dictionary = dictionary,
            kind = GuessInputKind.FULL_PINYIN,
            scheme = scheme,
        ) { _, batch, _ ->
            FloatArray(batch.size) { i ->
                val t = batch[i]
                when {
                    t.startsWith("打包脚本") -> -4.5f
                    t == "大" -> -4.0f
                    t == "大堡" -> -7.5f // lp[1] = -11.0 <= -8.5 触发 2+2 跨界重切
                    t.startsWith("大堡礁本") && t.length == 15 -> -5.5f
                    else -> -5.8f
                }
            }
        }
        assertEquals("打包脚本里漏掉了资源文件的拷贝", script?.word)
    }

    @Test
    fun lmRefinementProtectsPolyphonesSolidWordsAndEdgeCases() {
        // 1) 多音字假朋友拦截：du zai lu shang le 下的「堵在路上了」严禁被误改成「都在路上了」（都在读 dou zai）
        val polyphone = SentenceRanking.refineWithLm(
            candidates = listOf("堵在路上了", "堵在路上", "堵在"),
            input = "duzailushangle",
            reading = "du'zai'lu'shang'le",
            dictionary = dictionary,
            kind = GuessInputKind.FULL_PINYIN,
            scheme = scheme,
        ) { _, batch, _ ->
            // 即使模型对「都在路上了」给出极高分，也根本不应该生成该假朋友提案
            assertTrue("都在路上了" !in batch, "polyphone trap should never be proposed: $batch")
            FloatArray(batch.size) { i -> if (batch[i] == "都在路上了") -1.0f else -4.5f }
        }
        assertNull(polyphone)

        // 2) 稳固 3 字词典词保护：冰美式不被拆成「冰没事」
        val coffee = SentenceRanking.refineWithLm(
            candidates = listOf("帮我顺便买一杯冰美式谢谢", "帮我"),
            input = "bangwoshunbianmaiyibeibingmeishixiexie",
            reading = "bang'wo'shun'bian'mai'yi'bei'bing'mei'shi'xie'xie",
            dictionary = dictionary,
            kind = GuessInputKind.FULL_PINYIN,
            scheme = scheme,
        ) { _, batch, _ ->
            assertTrue("帮我顺便买一杯冰没事谢谢" !in batch, "solid 3-char word 冰美式 should be locked")
            FloatArray(batch.size) { -4.0f }
        }
        assertNull(coffee)

        // 3) 边界条件：空列表、不足 4 字、读音不匹配、目标被屏蔽均安全返回 null
        assertNull(
            SentenceRanking.refineWithLm(
                emptyList(), "canbucanyu", "can'bu'can'yu", dictionary,
                GuessInputKind.FULL_PINYIN, scheme,
            ) { _, b, _ -> FloatArray(b.size) { -3f } },
        )
        assertNull(
            SentenceRanking.refineWithLm(
                listOf("参不参"), "canbucan", "can'bu'can", dictionary,
                GuessInputKind.FULL_PINYIN, scheme,
            ) { _, b, _ -> FloatArray(b.size) { -3f } },
        )
        assertNull(
            SentenceRanking.refineWithLm(
                listOf("惨不参与"), "canbucanyu", "can'bu'can'yu", dictionary,
                GuessInputKind.FULL_PINYIN, scheme,
                blocked = setOf("参不参与"),
            ) { _, b, _ -> FloatArray(b.size) { i -> if (b[i] == "参不参与") -2f else -6f } },
        )
    }

    @Test
    fun lmRefinementRepairsBuCollisionsPotentialComplementResegAndNeverPoisonsCacheOnFailure() {
        // 1) 推理失败（模型未就绪 / 超时返回 null）绝不能向缓存写入 initStr 导致后续永久失效
        var calls = 0
        val failed = SentenceRanking.refineWithLm(
            candidates = listOf("面部免费", "面部"),
            input = "mianbumianfei",
            reading = "mian'bu'mian'fei",
            dictionary = dictionary,
            kind = GuessInputKind.FULL_PINYIN,
            scheme = scheme,
        ) { _, _, _ ->
            calls++
            null
        }
        assertNull(failed)
        assertEquals(1, calls)
        val recovered = SentenceRanking.refineWithLm(
            candidates = listOf("面部免费", "面部"),
            input = "mianbumianfei",
            reading = "mian'bu'mian'fei",
            dictionary = dictionary,
            kind = GuessInputKind.FULL_PINYIN,
            scheme = scheme,
        ) { _, batch, _ ->
            calls++
            // 即使书面 LM 给「面部免费」高出 0.68，X部+AB 结构偏置校正仍让「免不免费」胜出
            FloatArray(batch.size) { i ->
                when (batch[i]) {
                    "面部免费" -> -5.535f
                    "免不免费" -> -5.705f
                    else -> -7.5f
                }
            }
        }
        assertEquals("免不免费", recovered?.word)
        assertTrue(calls >= 2)

        // 2) A不A + 孤字（开不开是 -> 开不开始）与 A不AB 词尾保护（退不退货 不被 退不退或 砸碎）
        val kai = SentenceRanking.refineWithLm(
            candidates = listOf("开不开是", "开不开"),
            input = "kaibukaishi",
            reading = "kai'bu'kai'shi",
            dictionary = dictionary,
            kind = GuessInputKind.FULL_PINYIN,
            scheme = scheme,
        ) { _, batch, _ ->
            FloatArray(batch.size) { i ->
                when (batch[i]) {
                    "开不开是" -> -4.89f
                    "开不开始" -> -5.28f
                    else -> -7.5f
                }
            }
        }
        assertEquals("开不开始", kai?.word)

        val tui = SentenceRanking.refineWithLm(
            candidates = listOf("退不退货", "腿部"),
            input = "tuibutuihuo",
            reading = "tui'bu'tui'huo",
            dictionary = dictionary,
            kind = GuessInputKind.FULL_PINYIN,
            scheme = scheme,
        ) { _, batch, _ ->
            assertTrue("退不退或" !in batch, "A不AB word tail must not be broken by bare char: $batch")
            FloatArray(batch.size) { i -> if (batch[i] == "退不退或") -4.0f else -5.7f }
        }
        assertNull(tui)

        // 3) 真实书面词「内部内容」即使触发 X部 规则也因 LM 大幅排斥「内不内容」而受保护
        val neibu = SentenceRanking.refineWithLm(
            candidates = listOf("内部内容", "内部"),
            input = "neibuneirong",
            reading = "nei'bu'nei'rong",
            dictionary = dictionary,
            kind = GuessInputKind.FULL_PINYIN,
            scheme = scheme,
        ) { _, batch, _ ->
            FloatArray(batch.size) { i ->
                when (batch[i]) {
                    "内部内容" -> -4.15f
                    "内不内容" -> -6.48f
                    else -> -7.5f
                }
            }
        }
        assertNull(neibu)

        // 4) 可能补语正反问 A不A得B：你自己做不做的玩 -> 你自己做不做得完
        val potential = SentenceRanking.refineWithLm(
            candidates = listOf("你自己做不做的玩", "你自己"),
            input = "nizijizuobuzuodewan",
            reading = "ni'zi'ji'zuo'bu'zuo'de'wan",
            dictionary = dictionary,
            kind = GuessInputKind.FULL_PINYIN,
            scheme = scheme,
        ) { _, batch, _ ->
            FloatArray(batch.size) { i ->
                when (batch[i]) {
                    "你自己做不做得完" -> -3.85f
                    "你自己做不做的玩" -> -4.01f
                    else -> -5.5f
                }
            }
        }
        assertEquals("你自己做不做得完", potential?.word)

        // 5) 1+3 跨边界重切分：你要不要显示一下再决定 -> 你要不要先试一下再决定
        val reseg13 = SentenceRanking.refineWithLm(
            candidates = listOf("你要不要显示一下再决定", "你要不"),
            input = "niyaobuyaoxianshiyixiazaijueding",
            reading = "ni'yao'bu'yao'xian'shi'yi'xia'zai'jue'ding",
            dictionary = dictionary,
            kind = GuessInputKind.FULL_PINYIN,
            scheme = scheme,
        ) { _, batch, _ ->
            FloatArray(batch.size) { i ->
                val t = batch[i]
                when {
                    t == "你要不要先试一下再决定" -> -3.39f
                    t == "你要不要显" -> -5.0f // lp[4] 触发严重崩塌 <= -8.5
                    t.length < 11 && t == "你要不要" -> -3.5f
                    t.length < 11 -> -3.8f
                    t == "你要不要显示一下再决定" -> -3.71f
                    else -> -5.5f
                }
            }
        }
        assertEquals("你要不要先试一下再决定", reseg13?.word)

        // 6) 总耗时预算耗尽时提前中止且不污染缓存
        var now = 100L
        var budgetCalls = 0
        val timedOut = SentenceRanking.refineWithLm(
            candidates = listOf("西部希望", "西部"),
            input = "xibuxiwang",
            reading = "xi'bu'xi'wang",
            dictionary = dictionary,
            kind = GuessInputKind.FULL_PINYIN,
            scheme = scheme,
            totalBudgetMs = 20L,
            clockMs = { now },
        ) { _, batch, _ ->
            budgetCalls++
            now += 30L
            null
        }
        assertNull(timedOut)
        assertEquals(1, budgetCalls)
        val afterTimeout = SentenceRanking.refineWithLm(
            candidates = listOf("西部希望", "西部"),
            input = "xibuxiwang",
            reading = "xi'bu'xi'wang",
            dictionary = dictionary,
            kind = GuessInputKind.FULL_PINYIN,
            scheme = scheme,
            totalBudgetMs = 100L,
            clockMs = { now },
        ) { _, batch, _ ->
            FloatArray(batch.size) { i ->
                when (batch[i]) {
                    "西部希望" -> -5.06f
                    "希不希望" -> -5.54f
                    else -> -7.5f
                }
            }
        }
        assertEquals("希不希望", afterTimeout?.word)

        // 7) 4 字词边界孤字救援：完全不同(w=3708)+顺(lp=-10.22) -> 完全+不通+通顺，同时保护合法 完全不同意
        val tongShun = SentenceRanking.refineWithLm(
            candidates = listOf("这些候选完全不同顺", "这些候选完全不通顺", "这些"),
            input = "zhexiehouxuanwanquanbutongshun",
            reading = "zhe'xie'hou'xuan'wan'quan'bu'tong'shun",
            dictionary = dictionary,
            kind = GuessInputKind.FULL_PINYIN,
            scheme = scheme,
            spellingOf = { if (it.length == 9) "zhe'xie'hou'xuan'wan'quan'bu'tong'shun" else "zhe'xie" },
        ) { _, batch, _ ->
            // 复现真实 lm_step.ort 的 BOS 缓存逐字分：pos 8「顺」lp=-10.22，总分差仅 +0.474
            val prefAvg = mapOf(
                "这" to -5.315f,
                "这些" to -4.182f,
                "这些候" to -6.293f,
                "这些候选" to -4.766f,
                "这些候选完" to -5.627f,
                "这些候选完全" to -5.119f,
                "这些候选完全不" to -4.592f,
                "这些候选完全不同" to -4.250f,
                "这些候选完全不同顺" to -4.9134f, // tot = -44.221, lp[8] = -10.22
                "这些候选完全不通顺" to -4.8608f, // tot = -43.747, delta = +0.474
            )
            FloatArray(batch.size) { i -> prefAvg[batch[i]] ?: -6.5f }
        }
        assertEquals("这些候选完全不通顺", tongShun?.word)

        // 负对照：合法句「这些候选完全不同意」中「意」属于词典词「同意」，不触发孤字救援
        val tongYi = SentenceRanking.refineWithLm(
            candidates = listOf("这些候选完全不同意", "这些"),
            input = "zhexiehouxuanwanquanbutongyi",
            reading = "zhe'xie'hou'xuan'wan'quan'bu'tong'yi",
            dictionary = dictionary,
            kind = GuessInputKind.FULL_PINYIN,
            scheme = scheme,
        ) { _, batch, _ ->
            FloatArray(batch.size) { i ->
                if (batch[i] == "这些候选完全不同意") -3.8f else -4.0f
            }
        }
        assertNull(tongYi)

        // 8) A不A得B 当 chars[i] != chars[i + 2] 时同时尝试 chars[i]（做不作的完 -> 做不做得完）
        val mismatchPotential = SentenceRanking.refineWithLm(
            candidates = listOf("你自己做不作的完", "你自己"),
            input = "nizijizuobuzuodewan",
            reading = "ni'zi'ji'zuo'bu'zuo'de'wan",
            dictionary = dictionary,
            kind = GuessInputKind.FULL_PINYIN,
            scheme = scheme,
        ) { _, batch, _ ->
            FloatArray(batch.size) { i ->
                when (batch[i]) {
                    "你自己做不做得完" -> -3.85f
                    "你自己做不作的完" -> -4.20f
                    else -> -5.5f
                }
            }
        }
        assertEquals("你自己做不做得完", mismatchPotential?.word)

        // 9) 非空上文下异字 X部+AB（ctx=这个 面部免费 -> 免不免费，delta=-3.17）胜出，而同字真词 内部内容 保持不动
        val mianCtx = SentenceRanking.refineWithLm(
            candidates = listOf("面部免费", "面部"),
            input = "mmbummfw",
            reading = "mian'bu'mian'fei",
            dictionary = dictionary,
            kind = GuessInputKind.DOUBLE_PINYIN,
            scheme = DoublePinyinScheme.XIAOHE,
            context = "这个",
        ) { _, batch, _ ->
            FloatArray(batch.size) { i ->
                when (batch[i]) {
                    "面部免费" -> -5.200f
                    "免不免费" -> -5.993f // delta = -3.17
                    else -> -7.5f
                }
            }
        }
        assertEquals("免不免费", mianCtx?.word)

        val neibuCtx = SentenceRanking.refineWithLm(
            candidates = listOf("内部内容", "内部"),
            input = "neibuneirong",
            reading = "nei'bu'nei'rong",
            dictionary = dictionary,
            kind = GuessInputKind.FULL_PINYIN,
            scheme = scheme,
            context = "这个",
        ) { _, batch, _ ->
            FloatArray(batch.size) { i ->
                when (batch[i]) {
                    "内部内容" -> -4.24f
                    "内不内容" -> -6.91f // delta = -10.68
                    else -> -7.5f
                }
            }
        }
        assertNull(neibuCtx)
    }

    companion object {
        private val dictionary by lazy {
            File("../engine-rime/src/main/assets/rime/zheguang_pinyin_26.dict.yaml")
                .useLines { SentenceLexicon.read(it) }
        }
    }
}
