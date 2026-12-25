// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EnglishFluencyAndEmojiTest {

    @Test
    fun `auto-capitalizes sentence starts while ignoring common abbreviations`() {
        assertTrue(EnglishFluency.shouldAutoCapitalize("", AutoCapMode.SENTENCES))
        assertTrue(EnglishFluency.shouldAutoCapitalize("Hello world. ", AutoCapMode.SENTENCES))
        assertTrue(EnglishFluency.shouldAutoCapitalize("Really? ", AutoCapMode.SENTENCES))
        assertTrue(EnglishFluency.shouldAutoCapitalize("Nice! ", AutoCapMode.SENTENCES))
        assertTrue(EnglishFluency.shouldAutoCapitalize("Line 1\n", AutoCapMode.SENTENCES))

        // 常见缩写后不误触发句首大写
        assertFalse(EnglishFluency.shouldAutoCapitalize("Mr. ", AutoCapMode.SENTENCES))
        assertFalse(EnglishFluency.shouldAutoCapitalize("Dr. ", AutoCapMode.SENTENCES))
        assertFalse(EnglishFluency.shouldAutoCapitalize("e.g. ", AutoCapMode.SENTENCES))
        assertFalse(EnglishFluency.shouldAutoCapitalize("i.e. ", AutoCapMode.SENTENCES))
        assertFalse(EnglishFluency.shouldAutoCapitalize("Wait... ", AutoCapMode.SENTENCES))
        assertFalse(EnglishFluency.shouldAutoCapitalize("Hello ", AutoCapMode.SENTENCES))

        assertTrue(EnglishFluency.shouldAutoCapitalize("hello ", AutoCapMode.WORDS))
        assertFalse(EnglishFluency.shouldAutoCapitalize("hel", AutoCapMode.WORDS))
        assertTrue(EnglishFluency.shouldAutoCapitalize("abc", AutoCapMode.CHARACTERS))
        assertFalse(EnglishFluency.shouldAutoCapitalize("", AutoCapMode.NONE))
    }

    @Test
    fun `english auto-capitalize defaults off and gates all auto-cap modes cleanly`() {
        assertEquals("english_auto_capitalize", EnglishFluency.KEY_ENGLISH_AUTO_CAPITALIZE)
        assertFalse(EnglishFluency.DEFAULT_ENGLISH_AUTO_CAPITALIZE)

        val plainField = FieldInputPolicy.resolve(
            inputType = FieldInputPolicy.TYPE_CLASS_TEXT,
            imeOptions = 0,
            packageName = "com.example.chat",
            userLanguage = "en",
        )
        val sentencesField = FieldInputPolicy.resolve(
            inputType = FieldInputPolicy.TYPE_CLASS_TEXT or FieldInputPolicy.TYPE_TEXT_FLAG_CAP_SENTENCES,
            imeOptions = 0,
            packageName = "com.example.chat",
            userLanguage = "en",
        )
        val wordsField = FieldInputPolicy.resolve(
            inputType = FieldInputPolicy.TYPE_CLASS_TEXT or FieldInputPolicy.TYPE_TEXT_FLAG_CAP_WORDS,
            imeOptions = 0,
            packageName = "com.example.chat",
            userLanguage = "en",
        )
        val charsField = FieldInputPolicy.resolve(
            inputType = FieldInputPolicy.TYPE_CLASS_TEXT or FieldInputPolicy.TYPE_TEXT_FLAG_CAP_CHARACTERS,
            imeOptions = 0,
            packageName = "com.example.chat",
            userLanguage = "en",
        )

        // 默认（关闭）与显式 OFF：无论空输入框、句首还是 EditorInfo 指定大写模式，都不自动大写
        assertFalse(EnglishFluency.shouldAutoCapitalizeEnglish(beforeCursor = "", fieldDecision = plainField))
        assertFalse(EnglishFluency.shouldAutoCapitalizeEnglish(beforeCursor = "", fieldDecision = plainField, enabled = false))
        assertFalse(EnglishFluency.shouldAutoCapitalizeEnglish(beforeCursor = "Hello. ", fieldDecision = sentencesField, enabled = false))
        assertFalse(EnglishFluency.shouldAutoCapitalizeEnglish(beforeCursor = "hello ", fieldDecision = wordsField, enabled = false))
        assertFalse(EnglishFluency.shouldAutoCapitalizeEnglish(beforeCursor = "abc", fieldDecision = charsField, enabled = false))
        assertFalse(EnglishFluency.shouldAutoCapitalize("", AutoCapMode.SENTENCES, enabled = false))
        assertFalse(EnglishFluency.shouldAutoCapitalize("abc", AutoCapMode.CHARACTERS, enabled = false))

        // 开启后：不可读连接（null）不误触发，真正空串与句首/词首/全大写正常触发
        assertFalse(EnglishFluency.shouldAutoCapitalizeEnglish(beforeCursor = null, fieldDecision = plainField, enabled = true))
        assertFalse(EnglishFluency.shouldAutoCapitalizeEnglish(beforeCursor = null, fieldDecision = charsField, enabled = true))
        assertTrue(EnglishFluency.shouldAutoCapitalizeEnglish(beforeCursor = "", fieldDecision = plainField, enabled = true))
        assertTrue(EnglishFluency.shouldAutoCapitalizeEnglish(beforeCursor = "Hello. ", fieldDecision = plainField, enabled = true))
        assertTrue(EnglishFluency.shouldAutoCapitalizeEnglish(beforeCursor = "Line 1\n", fieldDecision = plainField, enabled = true))
        assertTrue(EnglishFluency.shouldAutoCapitalizeEnglish(beforeCursor = "hello ", fieldDecision = wordsField, enabled = true))
        assertTrue(EnglishFluency.shouldAutoCapitalizeEnglish(beforeCursor = "abc", fieldDecision = charsField, enabled = true))

        // 开启后仍保留缩写豁免
        assertFalse(EnglishFluency.shouldAutoCapitalizeEnglish(beforeCursor = "Mr. ", fieldDecision = sentencesField, enabled = true))
        assertFalse(EnglishFluency.shouldAutoCapitalizeEnglish(beforeCursor = "Dr. ", fieldDecision = sentencesField, enabled = true))
        assertFalse(EnglishFluency.shouldAutoCapitalizeEnglish(beforeCursor = "e.g. ", fieldDecision = sentencesField, enabled = true))

        // 开启后对密码 / URL / 邮箱 / 终端代码框依然自动禁用
        val passwordField = FieldInputPolicy.resolve(
            inputType = FieldInputPolicy.TYPE_CLASS_TEXT or FieldInputPolicy.TYPE_TEXT_VARIATION_PASSWORD,
            imeOptions = 0,
            packageName = "com.example.login",
            userLanguage = "en",
        )
        val urlField = FieldInputPolicy.resolve(
            inputType = FieldInputPolicy.TYPE_CLASS_TEXT or FieldInputPolicy.TYPE_TEXT_VARIATION_URI,
            imeOptions = 0,
            packageName = "com.android.chrome",
            userLanguage = "en",
        )
        val emailField = FieldInputPolicy.resolve(
            inputType = FieldInputPolicy.TYPE_CLASS_TEXT or FieldInputPolicy.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            imeOptions = 0,
            packageName = "com.example.mail",
            userLanguage = "en",
        )
        val terminalField = FieldInputPolicy.resolve(
            inputType = FieldInputPolicy.TYPE_CLASS_TEXT,
            imeOptions = 0,
            packageName = "com.termux",
            userLanguage = "en",
        )
        assertFalse(EnglishFluency.shouldAutoCapitalizeEnglish(beforeCursor = "", fieldDecision = passwordField, enabled = true))
        assertFalse(EnglishFluency.shouldAutoCapitalizeEnglish(beforeCursor = "", fieldDecision = urlField, enabled = true))
        assertFalse(EnglishFluency.shouldAutoCapitalizeEnglish(beforeCursor = "", fieldDecision = emailField, enabled = true))
        assertFalse(EnglishFluency.shouldAutoCapitalizeEnglish(beforeCursor = "", fieldDecision = terminalField, enabled = true))
        assertFalse(EnglishFluency.shouldAutoCapitalizeEnglish(beforeCursor = "", fieldDecision = plainField, enabled = true, privateInput = true))
    }

    @Test
    fun `converts double space within 500ms to period with rollback metadata`() {
        val hit = assertNotNull(
            EnglishFluency.tryDoubleSpacePeriod(
                beforeCursor = "hello ",
                elapsedSincePrevSpaceMs = 240L,
                nowMs = 10_000L,
            ),
        )
        assertEquals(1, hit.deleteBefore)
        assertEquals(". ", hit.insertText)
        assertEquals("  ", hit.rollback.originalSpaces)

        // 超出 500ms 窗口不转换
        assertNull(EnglishFluency.tryDoubleSpacePeriod("hello ", elapsedSincePrevSpaceMs = 600L, nowMs = 10_600L))
        // 已有句末标点或连续空格时不误转
        assertNull(EnglishFluency.tryDoubleSpacePeriod("hello. ", elapsedSincePrevSpaceMs = 200L, nowMs = 10_200L))
        assertNull(EnglishFluency.tryDoubleSpacePeriod("hello  ", elapsedSincePrevSpaceMs = 200L, nowMs = 10_200L))
    }

    @Test
    fun `promotes standalone I and unambiguous contractions without hijacking real words`() {
        assertEquals(listOf("I", "i"), EnglishFluency.enhanceCandidates("i", listOf("i")))
        assertEquals(listOf("don't", "dont"), EnglishFluency.enhanceCandidates("dont", listOf("dont")))
        assertEquals(listOf("I'm", "im"), EnglishFluency.enhanceCandidates("im", listOf("im")))
        assertEquals(listOf("Can't", "Cant"), EnglishFluency.enhanceCandidates("Cant", listOf("Cant")))

        // 歧义词 well / ill / were / its 保留原词在首位，带撇号缩写排第 2 位
        assertEquals(listOf("well", "we'll", "welcome"), EnglishFluency.enhanceCandidates("well", listOf("well", "welcome")))
        assertEquals(listOf("its", "it's", "itself"), EnglishFluency.enhanceCandidates("its", listOf("its", "itself")))
        assertEquals(listOf("ill", "I'll"), EnglishFluency.enhanceCandidates("ill", listOf("ill")))
    }

    @Test
    fun `searches bilingual CN EN Pinyin emojis kaomoji and generates skin-tone variants`() {
        assertTrue(KaomojiCatalog.categories.size >= 8)
        assertTrue(KaomojiCatalog.search("开心").isNotEmpty())
        assertTrue(KaomojiCatalog.search("happy").isNotEmpty())
        assertTrue(KaomojiCatalog.search("哭哭").any { it.contains("╥") })
        assertTrue(KaomojiCatalog.search("shrug").any { it.contains("ツ") })

        val happy = EmojiSearch.search("happy", includeKaomoji = true, limit = 12)
        assertTrue(happy.any { it == "😀" || it == "😄" || it == "😊" })
        assertTrue(happy.any { it.contains("◕") || it.contains("≧") || it.contains("˃") })

        val fire = EmojiSearch.search("fire", includeKaomoji = false)
        assertTrue("🔥" in fire)

        val cnSearch = EmojiSearch.search("开心", includeKaomoji = true)
        assertTrue(cnSearch.isNotEmpty())

        val pySearch = EmojiSearch.search("kaixin", includeKaomoji = true)
        assertTrue(pySearch.isNotEmpty())

        val enInline = EmojiSearch.forEnglishWord("love")
        assertTrue("❤️" in enInline)
        assertTrue("🔥" in EmojiSearch.forEnglishWord("fire"))

        val thumbsVariants = EmojiSearch.skinToneVariants("👍")
        assertEquals(6, thumbsVariants.size)
        assertEquals("👍", thumbsVariants.first())
        assertTrue(EmojiSearch.skinToneVariants("🔥").isEmpty())
    }
}
