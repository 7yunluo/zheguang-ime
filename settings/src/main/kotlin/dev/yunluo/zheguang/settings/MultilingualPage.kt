// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import android.widget.Toast
import dev.yunluo.zheguang.core.RimeLanguagePack
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Info
import top.yukonga.miuix.kmp.icon.extended.Tune
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference

/** 多语言页的语言名称与顺序。 */
internal object LanguageOptions {
    val codes = ZgSettings.SUPPORTED_LANGUAGES

    fun label(code: String): String = when (code) {
        ZgSettings.LANGUAGE_ENGLISH -> "English"
        ZgSettings.LANGUAGE_JAPANESE -> "日本語"
        ZgSettings.LANGUAGE_CANTONESE -> "粵語"
        else -> "中文"
    }

    fun enabledCodes(enabled: Set<String>): List<String> = codes.filter { it in enabled }

    fun summary(enabled: Set<String>): String =
        enabledCodes(enabled).joinToString("、") { label(it) }
}

/** 语言键的循环方式选项。 */
internal object LanguageSwitchOptions {
    val labels = listOf("所有语言循环", "两种语言循环")

    fun indexOf(mode: String): Int =
        if (mode == ZgSettings.LANGUAGE_SWITCH_PAIR) 1 else 0

    fun modeAt(index: Int): String =
        if (index == 1) ZgSettings.LANGUAGE_SWITCH_PAIR else ZgSettings.LANGUAGE_SWITCH_ALL
}

/** 多语言管理：启用语言并选择当前语言。 */
@Composable
internal fun MultilingualPage(model: SettingsModel) {
    val state = model.state
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val progress by LanguagePackDownloads.progress.collectAsState()

    fun withLanguage(code: String, apply: () -> Unit) {
        if (LanguagePackDownloads.available(context, code)) {
            apply()
            return
        }
        scope.launch {
            if (LanguagePackDownloads.ensure(context, code)) {
                model.reload()
                apply()
            } else {
                Toast.makeText(context, "语言包下载失败，请检查网络和存储空间后重试", Toast.LENGTH_LONG).show()
            }
        }
    }
    SettingsGroup(title = "已启用语言") {
        LanguageOptions.codes.forEachIndexed { index, code ->
            if (index > 0) GroupDivider()
            val pack = RimeLanguagePack.forCode(code)
            val percent = progress[code]
            val summary = when {
                percent != null -> "正在下载语言包 $percent%"
                pack == null -> null
                pack.available(context.filesDir) -> "已下载，可离线使用"
                else -> "首次启用时下载，约占 ${(pack.size + 999_999) / 1_000_000} MB 空间"
            }
            GlassSwitchPreference(
                summary = summary,
                title = LanguageOptions.label(code),
                startAction = { SettingIcon(MiuixIcons.Tune) },
                checked = code in state.enabledLanguages,
                enabled = percent == null && (state.enabledLanguages.size > 1 || code !in state.enabledLanguages),
                onCheckedChange = { enable ->
                    if (enable) withLanguage(code) { model.setLanguageEnabled(code, true) }
                    else model.setLanguageEnabled(code, false)
                },
            )
        }
    }

    val enabledCodes = LanguageOptions.enabledCodes(state.enabledLanguages)
    val pair = state.languagePair
    SettingsGroup(title = "当前语言") {
        OverlayDropdownPreference(
            items = enabledCodes.map(LanguageOptions::label),
            selectedIndex = enabledCodes.indexOf(state.inputLanguage).coerceAtLeast(0),
            title = "当前语言",
            startAction = { SettingIcon(MiuixIcons.Info) },
            onSelectedIndexChange = { index ->
                enabledCodes.getOrNull(index)?.let { code ->
                    withLanguage(code) { model.setInputLanguage(code) }
                }
            },
        )
    }

    SettingsGroup(title = "切换方式") {
        OverlayDropdownPreference(
            items = LanguageSwitchOptions.labels,
            selectedIndex = LanguageSwitchOptions.indexOf(state.languageSwitchMode),
            title = "语言键切换",
            summary = LanguageSwitchOptions.labels[LanguageSwitchOptions.indexOf(state.languageSwitchMode)],
            startAction = { SettingIcon(MiuixIcons.Tune) },
            onSelectedIndexChange = { index -> model.setLanguageSwitchMode(LanguageSwitchOptions.modeAt(index)) },
        )
        if (state.languageSwitchMode == ZgSettings.LANGUAGE_SWITCH_PAIR && enabledCodes.size >= 2) {
            GroupDivider()
            OverlayDropdownPreference(
                items = enabledCodes.map(LanguageOptions::label),
                selectedIndex = enabledCodes.indexOf(pair.getOrNull(0) ?: enabledCodes.first()).coerceAtLeast(0),
                title = "第一种语言",
                startAction = { SettingIcon(MiuixIcons.Info) },
                onSelectedIndexChange = { index ->
                    enabledCodes.getOrNull(index)?.let { model.setLanguagePairSlot(0, it) }
                },
            )
            GroupDivider()
            OverlayDropdownPreference(
                items = enabledCodes.map(LanguageOptions::label),
                selectedIndex = enabledCodes.indexOf(pair.getOrNull(1) ?: enabledCodes.last()).coerceAtLeast(0),
                title = "第二种语言",
                startAction = { SettingIcon(MiuixIcons.Info) },
                onSelectedIndexChange = { index ->
                    enabledCodes.getOrNull(index)?.let { model.setLanguagePairSlot(1, it) }
                },
            )
        }
    }

    if (state.languageSwitchMode == ZgSettings.LANGUAGE_SWITCH_PAIR && enabledCodes.size < 2) {
        SettingsGroup(title = "提示") {
            BasicComponent(
                title = "双语言循环需要两种语言",
                startAction = { SettingIcon(MiuixIcons.Info) },
            )
        }
    }
}
