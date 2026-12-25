// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TranslateCoreTest {

    @Test
    fun `默认翻译引擎模式随构建配置切换`() {
        val expectedDefault = if (EditionConfig.IS_SELF_EDITION) {
            TranslateEngineMode.ONLINE
        } else {
            TranslateEngineMode.OFFLINE
        }
        assertEquals(expectedDefault, TranslateEngineMode.DEFAULT)
        assertEquals(expectedDefault, TranslateEngineMode.of(null))
        assertEquals(expectedDefault, TranslateEngineMode.of("unknown"))
        assertEquals(TranslateEngineMode.OFFLINE, TranslateEngineMode.of("offline"))
        assertEquals(TranslateEngineMode.ONLINE, TranslateEngineMode.of("online"))
    }

    @Test
    fun `语种自动检测区分中日韩及主要文字`() {
        assertEquals("zh", TranslateHelper.detectLanguageCode("今天天气不错"))
        assertEquals("en", TranslateHelper.detectLanguageCode("Hello world"))
        assertEquals("ja", TranslateHelper.detectLanguageCode("こんにちは世界"))
        assertEquals("ko", TranslateHelper.detectLanguageCode("안녕하세요"))
        assertEquals("ru", TranslateHelper.detectLanguageCode("Привет мир"))
        assertEquals("uk", TranslateHelper.detectLanguageCode("Привіт світ"))
        assertEquals("ar", TranslateHelper.detectLanguageCode("مرحبا بالعالم"))
        assertEquals("th", TranslateHelper.detectLanguageCode("สวัสดีชาวโลก"))
        assertEquals("vi", TranslateHelper.detectLanguageCode("Xin chào thế giới"))
        assertEquals("hi", TranslateHelper.detectLanguageCode("नमस्ते दुनिया"))
        assertEquals("zh", TranslateHelper.detectLanguageCode("我上B站看了"))
    }

    @Test
    fun `自动检测模式下按母语互译并支持同脚本归并`() {
        val zhDir = TranslateHelper.resolveDirection(
            text = "你好",
            source = TranslateLanguage.AUTO,
            target = TranslateLanguage.EN,
            nativeLang = TranslateLanguage.ZH,
        )
        assertEquals(TranslateDirection(TranslateLanguage.ZH, TranslateLanguage.EN), zhDir)

        val enDir = TranslateHelper.resolveDirection(
            text = "Hello",
            source = TranslateLanguage.AUTO,
            target = TranslateLanguage.EN,
            nativeLang = TranslateLanguage.ZH,
        )
        assertEquals(TranslateDirection(TranslateLanguage.EN, TranslateLanguage.ZH), enDir)

        val frDir = TranslateHelper.resolveDirection(
            text = "Bonjour",
            source = TranslateLanguage.AUTO,
            target = TranslateLanguage.FR,
            nativeLang = TranslateLanguage.ZH,
        )
        assertEquals(TranslateDirection(TranslateLanguage.FR, TranslateLanguage.ZH), frDir)

        // 目标设为简体中文且母语是简体中文时，打中文仍会互译到英文
        val sameTarget = TranslateHelper.resolveDirection(
            text = "你好",
            source = TranslateLanguage.AUTO,
            target = TranslateLanguage.ZH,
            nativeLang = TranslateLanguage.ZH,
        )
        assertEquals(TranslateDirection(TranslateLanguage.ZH, TranslateLanguage.EN), sameTarget)

        // 自动 ⇄ 日 时：打中文或英文都译成日文，打日文才反译回中文
        assertEquals(
            TranslateDirection(TranslateLanguage.EN, TranslateLanguage.JA),
            TranslateHelper.resolveDirection("hello", TranslateLanguage.AUTO, TranslateLanguage.JA, TranslateLanguage.ZH),
        )
        assertEquals(
            TranslateDirection(TranslateLanguage.JA, TranslateLanguage.ZH),
            TranslateHelper.resolveDirection("こんにちは", TranslateLanguage.AUTO, TranslateLanguage.JA, TranslateLanguage.ZH),
        )
    }

    @Test
    fun `指定源与目标相同时返回空方向`() {
        assertNull(
            TranslateHelper.resolveDirection(
                text = "Hello",
                source = TranslateLanguage.EN,
                target = TranslateLanguage.EN,
            ),
        )
    }

    @Test
    fun `离线方向支持判定与英文中转拆解`() {
        assertEquals(58, TranslateLanguage.targetOptions.size)
        assertTrue(TranslateHelper.isOfflinePairSupported(TranslateLanguage.AUTO, TranslateLanguage.EN))
        assertTrue(TranslateHelper.isOfflinePairSupported(TranslateLanguage.ZH, TranslateLanguage.EN))
        assertTrue(TranslateHelper.isOfflinePairSupported(TranslateLanguage.AUTO, TranslateLanguage.JA))
        assertTrue(TranslateHelper.isOfflinePairSupported(TranslateLanguage.ZH, TranslateLanguage.KO))
        assertFalse(TranslateHelper.isOfflinePairSupported(TranslateLanguage.ZH, TranslateLanguage.ZH))

        // 中英直译 1 段，自动互译 2 段
        assertEquals(2, TranslateHelper.requiredOfflineDirections(TranslateLanguage.AUTO, TranslateLanguage.EN).size)
        assertEquals(
            listOf(TranslateDirection(TranslateLanguage.ZH, TranslateLanguage.EN)),
            TranslateHelper.requiredOfflineDirections(TranslateLanguage.ZH, TranslateLanguage.EN),
        )

        // 中->日经英文中转：[zh->en, en->ja]
        assertEquals(
            listOf(
                TranslateDirection(TranslateLanguage.ZH, TranslateLanguage.EN),
                TranslateDirection(TranslateLanguage.EN, TranslateLanguage.JA),
            ),
            TranslateHelper.requiredOfflineDirections(TranslateLanguage.ZH, TranslateLanguage.JA),
        )

        // 自动<->日互译需要 4 个单向模型（zh->en, en->ja, ja->en, en->zh）
        assertEquals(
            listOf(
                TranslateDirection(TranslateLanguage.ZH, TranslateLanguage.EN),
                TranslateDirection(TranslateLanguage.EN, TranslateLanguage.JA),
                TranslateDirection(TranslateLanguage.JA, TranslateLanguage.EN),
                TranslateDirection(TranslateLanguage.EN, TranslateLanguage.ZH),
            ),
            TranslateHelper.requiredOfflineDirections(TranslateLanguage.AUTO, TranslateLanguage.JA),
        )
    }

    @Test
    fun `清理大模型译文外壳`() {
        assertEquals("Hello world", TranslateHelper.cleanLlmOutput("```text\n译文：\"Hello world\"\n```"))
        assertEquals("她说 \"hi\"", TranslateHelper.cleanLlmOutput("她说 \"hi\""))
        assertEquals("Good morning", TranslateHelper.cleanLlmOutput("Translation: 「Good morning」"))
        assertEquals("```json\n{\"a\": \"hello\"}\n```", TranslateHelper.cleanLlmOutput("```json\n{\"a\": \"hello\"}\n```", source = "```json\n{\"a\": \"你好\"}\n```"))
        assertEquals("\"Hello\"", TranslateHelper.cleanLlmOutput("\"Hello\"", source = "\"你好\""))
    }

    @Test
    fun `纯结构化不可译文本直接跳过`() {
        assertTrue(TranslateHelper.shouldSkipTranslation("https://github.com/Cyletix/CyIME"))
        assertTrue(TranslateHelper.shouldSkipTranslation("user@example.com"))
        assertTrue(TranslateHelper.shouldSkipTranslation("@alice_dev"))
        assertTrue(TranslateHelper.shouldSkipTranslation("/etc/nginx/nginx.conf"))
        assertTrue(TranslateHelper.shouldSkipTranslation("2026-11-17 03:00"))
        assertTrue(TranslateHelper.shouldSkipTranslation("`git status`"))
        assertTrue(TranslateHelper.shouldSkipTranslation("user_profile_id"))
        assertFalse(TranslateHelper.shouldSkipTranslation("请访问 https://example.com 查看"))
        assertFalse(TranslateHelper.shouldSkipTranslation("{\"msg\": \"你好\"}"))
        assertFalse(TranslateHelper.shouldSkipTranslation("你好世界"))
    }

    @Test
    fun `翻译默认模式与内置服务商随构建配置切换`() {
        if (EditionConfig.IS_SELF_EDITION) {
            assertEquals(TranslateEngineMode.ONLINE, TranslateEngineMode.DEFAULT)
            assertTrue(OnlineTranslateProvider.BUILTIN.isAvailable)
            assertTrue(OnlineTranslateProvider.BUILTIN.isBuiltIn)
            assertEquals(OnlineTranslateProvider.BUILTIN, OnlineTranslateProvider.DEFAULT)
            assertEquals(OnlineTranslateProvider.BUILTIN, OnlineTranslateProvider.available.first())
            assertTrue(OnlineTranslateProvider.BUILTIN.autoModel)
            assertEquals("", OnlineTranslateProvider.BUILTIN.defaultModel)
            assertTrue(OnlineTranslateProvider.BUILTIN.builtInApiKey().startsWith("sk-"))
        } else {
            assertEquals(TranslateEngineMode.OFFLINE, TranslateEngineMode.DEFAULT)
            assertFalse(OnlineTranslateProvider.BUILTIN.isAvailable)
            assertFalse(OnlineTranslateProvider.BUILTIN.isBuiltIn)
            assertEquals(OnlineTranslateProvider.OPENAI, OnlineTranslateProvider.DEFAULT)
            assertEquals(OnlineTranslateProvider.OPENAI, OnlineTranslateProvider.available.first())
            assertEquals("", OnlineTranslateProvider.BUILTIN.builtInApiKey())
        }
        assertEquals("", OnlineTranslateProvider.OPENAI.builtInApiKey())
        assertEquals(OnlineTranslateProvider.DEFAULT, OnlineTranslateProvider.of("unknown_provider"))
    }

    @Test
    fun `译文残留汉字会被判出来并兜底清理`() {
        assertTrue(TranslateHelper.hasResidualHan("and the 老板娘 was", TranslateLanguage.EN))
        assertFalse(TranslateHelper.hasResidualHan("and the lady was", TranslateLanguage.EN))
        assertFalse(TranslateHelper.hasResidualHan("老板娘", TranslateLanguage.ZH))
        assertFalse(TranslateHelper.hasResidualHan("老板娘", TranslateLanguage.JA))

        assertEquals(
            "m, the lady was smiling",
            TranslateHelper.unwrapHanGlosses("m, the 老板娘 (the lady) was smiling"),
        )
        assertEquals("m, the lady", TranslateHelper.unwrapHanGlosses("m, the 老板娘（the lady）"))
        assertEquals("hello world", TranslateHelper.unwrapHanGlosses("hello 老板娘 world"))
        // 汉字删掉后孤零零的冠词一起去掉，句子还成立（人名没得译时只能删）
        assertEquals(
            "was flipping pancakes",
            TranslateHelper.unwrapHanGlosses("the 老板娘 was flipping pancakes"),
        )
        // 「老板娘 (the lady)」这种并排写法只留括号里的译文，重复冠词去一个
        assertEquals(
            "the lady was smiling",
            TranslateHelper.unwrapHanGlosses("the 老板娘 (the lady) was smiling"),
        )
        assertEquals(
            listOf("老板娘", "这平淡琐碎"),
            TranslateHelper.residualHanWords("the 老板娘 was, 这平淡琐碎 daily"),
        )
    }

    @Test
    fun `剔除模型漏出的思考段与残留标签`() {
        // 完整思考段
        assertEquals("早上好", TranslateHelper.stripReasoning("<think\n想一下这句\n</think>早上好"))
        assertEquals("早上好", TranslateHelper.stripReasoning("早上好<thinking>嗯</thinking>"))
        // 只剩闭合标签、后面还有译文：标签前面那段当推理丢掉
        assertEquals("早上好", TranslateHelper.stripReasoning("用户说的是问候</think>早上好"))
        // 只剩闭合标签、后面没有内容：只去掉标签
        assertEquals("早上好", TranslateHelper.stripReasoning("早上好</think>"))
        // 没闭合的思考段整段丢掉（含标签断在半截、一个字都还没吐的情况）
        assertEquals("", TranslateHelper.stripReasoning("<think>\n还在想"))
        assertEquals("", TranslateHelper.stripReasoning("<think\n还在想"))
        assertEquals("早上好", TranslateHelper.stripReasoning("早上好<thi"))
        assertEquals("你好", TranslateHelper.stripReasoning("你好"))
        // 原文里普通的尖括号不动
        assertEquals("a<b 且 c>d", TranslateHelper.stripReasoning("a<b 且 c>d"))
        // cleanLlmOutput 也顺带走这一道
        assertEquals("早上好", TranslateHelper.cleanLlmOutput("译文：<think>嗯</think>早上好"))
        assertEquals("Hello", TranslateHelper.cleanPartialLlmOutput("<think>想一下</think>译文：Hello"))
        assertEquals("Hello", TranslateHelper.cleanPartialLlmOutput("```text\nHello"))
        assertEquals("", TranslateHelper.cleanPartialLlmOutput("```text"))
    }

    @Test
    fun `错误信息遮蔽密钥`() {
        val masked = TranslateHelper.maskSecrets("invalid key sk-1234567890abcdef and my-secret-token", "my-secret-token")
        assertFalse(masked.contains("sk-1234567890abcdef"))
        assertFalse(masked.contains("my-secret-token"))
        assertTrue(masked.contains("sk-***"))
        assertTrue(masked.contains("***"))
    }

    @Test
    fun `流式循环检测能截断无限重复尾巴且不误伤正常文本`() {
        assertEquals(512, TranslateHelper.estimateMaxTokens(20))
        assertEquals(2656, TranslateHelper.estimateMaxTokens(1200))
        assertEquals(4096, TranslateHelper.estimateMaxTokens(5000))

        // 正常翻译、漫画短叠词与省略号不触发截断
        assertEquals(null, TranslateHelper.trimRepetitionLoop("[0] 画面共有中\n[1] ええっ……本当に大丈夫なの！？ハハハ"))
        assertEquals(null, TranslateHelper.trimRepetitionLoop("それはドキドキするよね、本当にドキドキする！"))

        // 短句/长句连续循环（含半截断在循环中间的场景）触发截断，且保留前面的正常块
        val head = "[0] 画面共有中\n[1] これはテストです。\n"
        val loopedSentence = "エアコンを、音ゲーのために、先、装わなかった。"
        val looped = head + loopedSentence.repeat(4) + "エアコンを、"
        val trimmed = TranslateHelper.trimRepetitionLoop(looped)
        assertTrue(trimmed != null)
        assertTrue(trimmed!!.startsWith(head))
        assertTrue(trimmed.length < looped.length - loopedSentence.length * 2)

        // 单字符/超短 token 无限循环
        val charLoop = "你好，世界！" + "の".repeat(60)
        val trimmedChars = TranslateHelper.trimRepetitionLoop(charLoop)
        assertEquals("你好，世界！の", trimmedChars)

        // 原文自身含有的长分隔线不被误判
        val divider = "=".repeat(60)
        assertEquals(null, TranslateHelper.trimRepetitionLoop("标题\n$divider", source = "Title\n$divider"))
    }

    @Test
    fun `按文字系统频次判定语种避免单字夹杂误判，并保护内嵌链接代码与占位符`() {
        // 中文里偶夹 1 个假名「の」仍判中文；真正日文句判日文
        assertEquals("zh", TranslateHelper.detectLanguageCode("我的の手机坏了"))
        assertEquals("ja", TranslateHelper.detectLanguageCode("日本語のテスト"))
        assertEquals("ja", TranslateHelper.detectLanguageCode("行く"))
        assertEquals("ko", TranslateHelper.detectLanguageCode("안녕하세요 반갑습니다"))

        val src = "请看 https://example.com/a?x=1 发给 user@test.com 并执行 `git status`，通知 @alice_dev，进度 %d%% 模板 \${user_name} 和 {id}"
        val masked = TranslateHelper.maskNonTranslatable(src)
        assertEquals(7, masked.placeholders.size)
        assertFalse(masked.masked.contains("https://example.com"))
        assertFalse(masked.masked.contains("user@test.com"))
        assertFalse(masked.masked.contains("`git status`"))

        // 模拟 NMT 译文对哨兵偶发大小写或加空格的变化，依然无损还原
        val simulatedMt = "Please see zxq0x send to ZXQ 1 X and run ZXQ2X, notify ZXQ3X, progress ZXQ4X% template ZXQ5X and ZXQ6X"
        val restored = TranslateHelper.restoreNonTranslatable(simulatedMt, masked.placeholders)
        assertTrue(restored.contains("https://example.com/a?x=1"))
        assertTrue(restored.contains("user@test.com"))
        assertTrue(restored.contains("`git status`"))
        assertTrue(restored.contains("@alice_dev"))
        assertTrue(restored.contains("%d"))
        assertTrue(restored.contains("\${user_name}"))
        assertTrue(restored.contains("{id}"))
    }
}
