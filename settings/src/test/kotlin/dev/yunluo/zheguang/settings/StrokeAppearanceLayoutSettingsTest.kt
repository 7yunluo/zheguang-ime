// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import dev.yunluo.zheguang.core.EditRow
import dev.yunluo.zheguang.core.EditRowPreset
import dev.yunluo.zheguang.core.KeyboardLayoutKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class StrokeAppearanceLayoutSettingsTest {

    @Test
    fun `stroke layout shares nine-key appearance and edit row in Chinese`() {
        val prefs = InMemorySharedPreferences()
        val context = FakePrefsContext(prefs)

        ZgSettings.setInputLanguage(context, ZgSettings.LANGUAGE_CHINESE)
        ZgSettings.setInputLayout(context, ZgSettingsKeys.LAYOUT_STROKE)
        assertEquals(KeyboardLayoutKind.NINE, ZgSettings.appearanceLayout(context))
        assertEquals(
            EditRowPreset.NINE,
            EditRow.resolvePreset(ZgSettings.appearanceLayout(context), ZgSettings.editRowPreset(context)),
        )

        // 切去英文/日语/粤语时临时回落 26 键，不套九键外观与编辑区
        for (lang in listOf(ZgSettings.LANGUAGE_ENGLISH, ZgSettings.LANGUAGE_JAPANESE, ZgSettings.LANGUAGE_CANTONESE)) {
            ZgSettings.setInputLanguage(context, lang)
            assertEquals(KeyboardLayoutKind.QWERTY, ZgSettings.appearanceLayout(context))
        }

        // 切回中文继续沿用九键外观与编辑区
        ZgSettings.setInputLanguage(context, ZgSettings.LANGUAGE_CHINESE)
        assertEquals(KeyboardLayoutKind.NINE, ZgSettings.appearanceLayout(context))
    }

    @Test
    fun `layout picker maps stroke choice to nine-key appearance kind`() {
        val strokeChoice = LAYOUT_CHOICES.first { it.layout == ZgSettingsKeys.LAYOUT_STROKE }
        val nineChoice = LAYOUT_CHOICES.first { it.layout == ZgSettingsKeys.LAYOUT_NINE }
        val qwertyChoice = LAYOUT_CHOICES.first { it.layout == ZgSettingsKeys.LAYOUT_QWERTY }
        val cangjieChoice = LAYOUT_CHOICES.first { it.layout == ZgSettingsKeys.LAYOUT_CANGJIE }

        assertEquals(KeyboardLayoutKind.NINE, strokeChoice.kind)
        assertEquals(KeyboardLayoutKind.NINE, nineChoice.kind)
        assertEquals(KeyboardLayoutKind.QWERTY, qwertyChoice.kind)
        assertEquals(KeyboardLayoutKind.QWERTY, cangjieChoice.kind)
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
