// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SceneClassifierTest {

    @Test
    fun `准确识别全部 8 大场景与通用场景`() {
        // 1. CHAT
        val chat = SceneClassifier.classify(packageOrAppId = "com.tencent.mm")
        assertEquals(InputScene.CHAT, chat.scene)
        assertFalse(chat.preferAscii)
        assertTrue(chat.allowChinesePrediction)
        assertTrue(chat.allowEmojiAttach)
        assertTrue(chat.colloquialWeight > 1.0f)

        // 2. CODE_TERMINAL (Android Termux & Desktop exe & window title)
        val termux = SceneClassifier.classify(packageOrAppId = "com.termux")
        assertEquals(InputScene.CODE_TERMINAL, termux.scene)
        assertTrue(termux.preferAscii)
        assertTrue(termux.preferHalfPunct)
        assertFalse(termux.allowChinesePrediction)
        assertEquals(
            InputScene.CODE_TERMINAL,
            SceneClassifier.detectScene(packageOrAppId = "C:\\Program Files\\Microsoft VS Code\\Code.exe"),
        )
        assertEquals(
            InputScene.CODE_TERMINAL,
            SceneClassifier.detectScene(packageOrAppId = "unknown.app", windowTitle = "PredictionFusion.kt - Visual Studio Code"),
        )

        // 3. SEARCH
        val search = SceneClassifier.classify(
            packageOrAppId = "com.tencent.mm",
            inputType = SceneClassifier.TYPE_CLASS_TEXT,
            imeOptions = SceneClassifier.IME_ACTION_SEARCH,
        )
        assertEquals(InputScene.SEARCH, search.scene)
        assertFalse(search.allowEmojiAttach)

        // 4. URL_BROWSER
        val url = SceneClassifier.classify(
            packageOrAppId = "com.android.chrome",
            inputType = SceneClassifier.TYPE_CLASS_TEXT or SceneClassifier.TYPE_TEXT_VARIATION_URI,
        )
        assertEquals(InputScene.URL_BROWSER, url.scene)
        assertTrue(url.preferAscii)

        // 5. EMAIL
        val email = SceneClassifier.classify(
            inputType = SceneClassifier.TYPE_CLASS_TEXT or SceneClassifier.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
        )
        assertEquals(InputScene.EMAIL, email.scene)
        assertTrue(email.preferAscii)
        assertTrue(email.formalWeight > 1.0f)

        // 6. DOCS_NOTES
        val docs = SceneClassifier.classify(packageOrAppId = "md.obsidian")
        assertEquals(InputScene.DOCS_NOTES, docs.scene)
        assertFalse(docs.preferAscii)
        assertTrue(docs.formalWeight > 1.1f)
        assertFalse(docs.allowEmojiAttach)
        assertEquals(InputScene.DOCS_NOTES, SceneClassifier.detectScene(packageOrAppId = "notepad.exe"))

        // 7. SOCIAL
        val social = SceneClassifier.classify(packageOrAppId = "com.xingin.xhs")
        assertEquals(InputScene.SOCIAL, social.scene)
        assertTrue(social.allowEmojiAttach)

        // 8. NUMERIC_FORM
        val numeric = SceneClassifier.classify(inputType = SceneClassifier.TYPE_CLASS_NUMBER)
        assertEquals(InputScene.NUMERIC_FORM, numeric.scene)
        assertTrue(numeric.preferAscii)
        assertFalse(numeric.allowChinesePrediction)

        // GENERAL
        assertEquals(InputScene.GENERAL, SceneClassifier.detectScene(packageOrAppId = "com.example.custom"))
    }

    @Test
    fun `密码框与无痕标志严格开启 suppressLearning 并关闭中文联想`() {
        val pwd = SceneClassifier.classify(
            packageOrAppId = "com.tencent.mm",
            inputType = SceneClassifier.TYPE_CLASS_TEXT or SceneClassifier.TYPE_TEXT_VARIATION_PASSWORD,
        )
        assertTrue(pwd.suppressLearning)
        assertFalse(pwd.allowChinesePrediction)

        val incognito = SceneClassifier.classify(
            packageOrAppId = "com.tencent.mm",
            inputType = SceneClassifier.TYPE_CLASS_TEXT,
            imeOptions = SceneClassifier.IME_FLAG_NO_PERSONALIZED_LEARNING,
        )
        assertTrue(incognito.suppressLearning)
        assertFalse(incognito.allowChinesePrediction)
    }

    @Test
    fun `normalizeAppId 正确清理路径与后缀`() {
        assertEquals("windowsterminal", SceneClassifier.normalizeAppId("C:\\Users\\a\\WindowsTerminal.EXE"))
        assertEquals("xcode", SceneClassifier.normalizeAppId("/Applications/Xcode.app"))
        assertEquals("com.tencent.mm", SceneClassifier.normalizeAppId("  com.tencent.mm  "))
    }
}
