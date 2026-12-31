// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import dev.yunluo.zheguang.core.KeyAction
import dev.yunluo.zheguang.core.KeyStyleIds
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AppearancePreviewSyncTest {

    @Test
    fun `active preview layout follows user switched layout and language`() {
        val context = FakePrefsContext(InMemorySharedPreferences())

        val nineSpec = activePreviewLayoutSpec(
            context = context,
            inputLayout = ZgSettingsKeys.LAYOUT_NINE,
            inputLanguage = ZgSettings.LANGUAGE_CHINESE,
            showToolbar = true,
        )
        assertTrue(nineSpec.rows.flatten().any { it.label == "ABC" && it.text == "2" })

        val strokeSpec = activePreviewLayoutSpec(
            context = context,
            inputLayout = ZgSettingsKeys.LAYOUT_STROKE,
            inputLanguage = ZgSettings.LANGUAGE_CHINESE,
            showToolbar = true,
        )
        assertTrue(strokeSpec.rows.flatten().any { it.text == "h" && it.label == "一" })

        val cangjieSpec = activePreviewLayoutSpec(
            context = context,
            inputLayout = ZgSettingsKeys.LAYOUT_CANGJIE,
            inputLanguage = ZgSettings.LANGUAGE_CHINESE,
            showToolbar = true,
        )
        assertTrue(cangjieSpec.rows.flatten().any { it.label == "手" && it.text == "q" })

        val zhuyinSpec = activePreviewLayoutSpec(
            context = context,
            inputLayout = ZgSettingsKeys.LAYOUT_ZHUYIN,
            inputLanguage = ZgSettings.LANGUAGE_CHINESE,
            showToolbar = true,
        )
        assertTrue(zhuyinSpec.rows.flatten().any { it.label == "ㄅ" })

        val handwritingSpec = activePreviewLayoutSpec(
            context = context,
            inputLayout = ZgSettingsKeys.LAYOUT_HANDWRITING,
            inputLanguage = ZgSettings.LANGUAGE_CHINESE,
            showToolbar = true,
        )
        assertTrue(handwritingSpec.rows.flatten().any { it.action == KeyAction.HANDWRITING })
        assertFalse(KeyAction.HANDWRITING.name in KeyStyleIds.idsIn(handwritingSpec))

        val voiceSpec = activePreviewLayoutSpec(
            context = context,
            inputLayout = ZgSettingsKeys.LAYOUT_VOICE,
            inputLanguage = ZgSettings.LANGUAGE_CHINESE,
            showToolbar = true,
        )
        assertTrue(voiceSpec.rows.flatten().any { it.action == KeyAction.VOICE_PAD })
        assertFalse(KeyAction.VOICE_PAD.name in KeyStyleIds.idsIn(voiceSpec))

        // 非中文时九键/笔画均按实际键盘回落为 26 键并显示对应语言键面
        val englishFromNine = activePreviewLayoutSpec(
            context = context,
            inputLayout = ZgSettingsKeys.LAYOUT_NINE,
            inputLanguage = ZgSettings.LANGUAGE_ENGLISH,
            showToolbar = true,
        )
        assertTrue(englishFromNine.rows.flatten().any { it.text == "q" })
        assertTrue(englishFromNine.rows.flatten().any { it.action == KeyAction.COMMA && it.label == "," })

        val japaneseSpec = activePreviewLayoutSpec(
            context = context,
            inputLayout = ZgSettingsKeys.LAYOUT_NINE,
            inputLanguage = ZgSettings.LANGUAGE_JAPANESE,
            showToolbar = true,
        )
        assertTrue(japaneseSpec.rows.flatten().any { it.action == KeyAction.COMMA && it.label == "、" })

        val cantoneseSpec = activePreviewLayoutSpec(
            context = context,
            inputLayout = ZgSettingsKeys.LAYOUT_NINE,
            inputLanguage = ZgSettings.LANGUAGE_CANTONESE,
            showToolbar = true,
        )
        assertTrue(cantoneseSpec.rows.flatten().any { it.action == KeyAction.LANGUAGE && it.label == "粤" })
        assertEquals(ZgSettings.LANGUAGE_CANTONESE, cantoneseSpec.rows.flatten().first { it.action == KeyAction.LANGUAGE }.languageCode)
    }

    @Test
    fun `external preference tracking covers IME live keyboard switches`() {
        assertTrue(SettingsModel.tracksExternalPreference(ZgSettingsKeys.INPUT_LAYOUT))
        assertTrue(SettingsModel.tracksExternalPreference(ZgSettingsKeys.INPUT_LANGUAGE))
        assertTrue(SettingsModel.tracksExternalPreference(ZgSettingsKeys.DOUBLE_PINYIN))
        assertTrue(SettingsModel.tracksExternalPreference(ZgSettingsKeys.THEME_MODE))
        assertTrue(SettingsModel.tracksExternalPreference(ZgSettingsKeys.TOOLBAR_TOOLS))
        assertTrue(SettingsModel.tracksExternalPreference(ZgSettingsKeys.KEY_HEIGHT_DP))
        assertTrue(SettingsModel.tracksExternalPreference("${ZgSettingsKeys.KEY_HEIGHT_DP}@compact-p"))
        assertFalse(SettingsModel.tracksExternalPreference(ZgSettingsKeys.KEYBOARD_ALPHA))
        assertFalse(SettingsModel.tracksExternalPreference(ZgSettingsKeys.KEY_CORNER_RADIUS))
    }

    private class FakePrefsContext(
        private val prefs: SharedPreferences,
    ) : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            data[key] as? MutableSet<String> ?: defValues

        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = key != null && data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val staged = LinkedHashMap<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = value
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = values?.toMutableSet()
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = value
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = value
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = value
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = value
            }

            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = null
            }

            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) data.clear()
                staged.forEach { (k, v) ->
                    if (v == null) data.remove(k) else data[k] = v
                }
            }
        }
    }
}
