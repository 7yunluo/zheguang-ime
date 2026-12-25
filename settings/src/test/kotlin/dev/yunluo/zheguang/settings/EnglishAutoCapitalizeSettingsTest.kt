// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EnglishAutoCapitalizeSettingsTest {

    @Test
    fun `english auto-capitalize preference defaults to false and persists changes`() {
        assertEquals("english_auto_capitalize", ZgSettingsKeys.ENGLISH_AUTO_CAPITALIZE)
        assertFalse(ZgSettings.DEFAULT_ENGLISH_AUTO_CAPITALIZE)

        val prefs = InMemorySharedPreferences()
        val context = FakePrefsContext(prefs)

        assertFalse(ZgSettings.englishAutoCapitalize(context))

        ZgSettings.setEnglishAutoCapitalize(context, true)
        assertTrue(ZgSettings.englishAutoCapitalize(context))
        assertEquals(true, prefs.all[ZgSettingsKeys.ENGLISH_AUTO_CAPITALIZE])

        ZgSettings.setEnglishAutoCapitalize(context, false)
        assertFalse(ZgSettings.englishAutoCapitalize(context))
        assertEquals(false, prefs.all[ZgSettingsKeys.ENGLISH_AUTO_CAPITALIZE])
    }

    @Test
    fun `settings search indexes 首字母大写 under 键盘 按键`() {
        val exact = SettingsSearch.search("首字母大写")
        assertTrue(
            exact.any {
                it.page == SettingsPage.KEYBOARD &&
                    it.group == "按键" &&
                    it.title == "首字母大写" &&
                    it.description == "英文输入句首时自动大写首字母"
            },
            "Expected 首字母大写 entry in 键盘 › 按键, got: $exact",
        )

        val byKeyword = SettingsSearch.search("自动大写")
        assertTrue(byKeyword.any { it.title == "首字母大写" })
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
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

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
