// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FieldInputPolicyTest {

    @Test
    fun `switches transiently to numpad on number phone and datetime fields`() {
        for (cls in listOf(
            FieldInputPolicy.TYPE_CLASS_NUMBER,
            FieldInputPolicy.TYPE_CLASS_PHONE,
            FieldInputPolicy.TYPE_CLASS_DATETIME,
        )) {
            val d = FieldInputPolicy.resolve(
                inputType = cls,
                imeOptions = FieldInputPolicy.IME_ACTION_DONE,
                packageName = "com.bank.app",
                userLanguage = "zh",
            )
            assertEquals(FieldPageOverride.NUMBER_PAD, d.pageOverride)
            assertEquals(TransientLanguage.ENGLISH, d.transientLanguage)
            assertEquals("en", d.effectiveLanguage)
            assertEquals(EnterAction.DONE, d.enterAction)
            assertTrue(d.disableAutoSpace)
            assertTrue(d.disableAdaptiveHitTest)
        }
    }

    @Test
    fun `switches transiently to English on password URL and email without clobbering user language`() {
        val password = FieldInputPolicy.resolve(
            inputType = FieldInputPolicy.TYPE_CLASS_TEXT or FieldInputPolicy.TYPE_TEXT_VARIATION_PASSWORD,
            imeOptions = FieldInputPolicy.IME_ACTION_GO,
            packageName = "com.example.login",
            userLanguage = "zh",
        )
        assertEquals(TransientLanguage.ENGLISH, password.transientLanguage)
        assertEquals("en", password.effectiveLanguage)
        assertEquals(EnterAction.GO, password.enterAction)
        assertTrue(password.isPrivate)
        assertTrue(password.disableLearning)
        assertTrue(password.disableAutoSpace)
        assertTrue(password.disableAdaptiveHitTest)
        assertEquals(AutoCapMode.NONE, password.autoCapMode)

        val uri = FieldInputPolicy.resolve(
            inputType = FieldInputPolicy.TYPE_CLASS_TEXT or FieldInputPolicy.TYPE_TEXT_VARIATION_URI,
            imeOptions = FieldInputPolicy.IME_ACTION_SEARCH,
            packageName = "com.android.chrome",
            userLanguage = "zh",
        )
        assertEquals(TransientLanguage.ENGLISH, uri.transientLanguage)
        assertEquals("en", uri.effectiveLanguage)
        assertEquals(EnterAction.SEARCH, uri.enterAction)
        assertTrue(uri.isUrlOrEmail)
        assertTrue(uri.disableAdaptiveHitTest)
        assertFalse(uri.isPrivate)

        val email = FieldInputPolicy.resolve(
            inputType = FieldInputPolicy.TYPE_CLASS_TEXT or FieldInputPolicy.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            imeOptions = FieldInputPolicy.IME_ACTION_NEXT,
            packageName = "com.android.chrome",
            userLanguage = "zh",
        )
        assertEquals(TransientLanguage.ENGLISH, email.transientLanguage)
        assertEquals(EnterAction.NEXT, email.enterAction)
        assertTrue(email.isUrlOrEmail)

        // 切回普通微信聊天输入框：立刻恢复用户自己的中文语言
        val chat = FieldInputPolicy.resolve(
            inputType = FieldInputPolicy.TYPE_CLASS_TEXT or FieldInputPolicy.TYPE_TEXT_FLAG_CAP_SENTENCES,
            imeOptions = FieldInputPolicy.IME_ACTION_SEND,
            packageName = "com.tencent.mm",
            userLanguage = "zh",
        )
        assertEquals(TransientLanguage.NONE, chat.transientLanguage)
        assertEquals("zh", chat.effectiveLanguage)
        assertEquals(EnterAction.SEND, chat.enterAction)
        assertEquals(AutoCapMode.SENTENCES, chat.autoCapMode)
        assertFalse(chat.disableAutoSpace)
        assertFalse(chat.disableAdaptiveHitTest)
    }

    @Test
    fun `detects terminal and code editors and respects per-app language memory`() {
        val termux = FieldInputPolicy.resolve(
            inputType = FieldInputPolicy.TYPE_CLASS_TEXT,
            imeOptions = 0,
            packageName = "com.termux",
            userLanguage = "zh",
        )
        assertTrue(termux.isCodeOrTerminal)
        assertEquals("en", termux.effectiveLanguage)
        assertTrue(termux.disableAutoSpace)
        assertTrue(termux.disableAdaptiveHitTest)

        // 记住用户在该应用手动切换的语言
        val memory = AppLanguageMemory(maxApps = 3)
        memory.remember("com.tencent.mm", "zh")
        memory.remember("com.github.android", "en")
        val restored = AppLanguageMemory.decode(memory.encode(), maxApps = 3)
        assertEquals("en", restored.get("com.github.android"))
        assertEquals("zh", restored.get("com.tencent.mm"))

        val githubDecision = FieldInputPolicy.resolve(
            inputType = FieldInputPolicy.TYPE_CLASS_TEXT,
            imeOptions = FieldInputPolicy.IME_ACTION_SEND,
            packageName = "com.github.android",
            userLanguage = "zh",
            rememberedAppLanguage = restored.get("com.github.android"),
        )
        assertEquals("en", githubDecision.effectiveLanguage)

        // LRU 上限淘汰最久未用的应用
        restored.remember("a.app", "zh")
        restored.remember("b.app", "en")
        assertEquals(3, restored.size())
        assertNull(restored.get("com.tencent.mm"))
    }

    @Test
    fun `respects NO_ENTER_ACTION flag and applies EnterAction icons to KeyboardLayouts`() {
        val noEnter = FieldInputPolicy.resolveEnterAction(
            imeOptions = FieldInputPolicy.IME_ACTION_SEARCH or FieldInputPolicy.IME_FLAG_NO_ENTER_ACTION,
        )
        assertEquals(EnterAction.RETURN, noEnter)

        val searchLayout = KeyboardLayouts.qwerty(enterAction = EnterAction.SEARCH)
        val sendKey = searchLayout.rows.last().first { it.action == KeyAction.SEND }
        assertEquals(KeyIcon.SEARCH, sendKey.icon)
        assertEquals("搜索", sendKey.label)

        val doneNumPad = KeyboardLayouts.numberPad().withEnterAction(EnterAction.DONE)
        val numSend = doneNumPad.rows.last().first { it.action == KeyAction.SEND }
        assertEquals(KeyIcon.DONE, numSend.icon)
        assertEquals("完成", numSend.label)
    }
}
