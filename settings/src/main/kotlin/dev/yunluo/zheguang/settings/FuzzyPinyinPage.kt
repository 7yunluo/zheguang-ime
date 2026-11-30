// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import androidx.compose.runtime.Composable
import dev.yunluo.zheguang.core.FuzzyPinyinRule
import dev.yunluo.zheguang.core.FuzzyPinyinRules
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Tune

/** 模糊音入口的摘要：总开关状态与开启的规则条数。 */
internal fun fuzzyPinyinSummary(state: SettingsUiState): String = when {
    !state.fuzzyPinyinEnabled -> "已关闭"
    else -> "已开启 ${state.fuzzyPinyinRules.size} / ${FuzzyPinyinRules.ALL.size} 项"
}

/** 模糊音：总开关与逐条规则的独立开关。 */
@Composable
internal fun FuzzyPinyinPage(model: SettingsModel) {
    val state = model.state
    SettingsGroup(title = "模糊音") {
        GlassSwitchPreference(
            title = "启用模糊音",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.fuzzyPinyinEnabled,
            onCheckedChange = model::setFuzzyPinyinEnabled,
        )
    }

    FuzzyRuleGroup("声母", FuzzyPinyinRules.INITIALS, state, model)
    FuzzyRuleGroup("韵母", FuzzyPinyinRules.FINALS, state, model)
}

/** 一组模糊音规则，每条一个开关；总开关关掉时整组变灰。 */
@Composable
private fun FuzzyRuleGroup(
    title: String,
    rules: List<FuzzyPinyinRule>,
    state: SettingsUiState,
    model: SettingsModel,
) {
    SettingsGroup(title = title) {
        rules.forEachIndexed { index, rule ->
            if (index > 0) GroupDivider()
            GlassSwitchPreference(
                title = rule.title,
                checked = rule.id in state.fuzzyPinyinRules,
                onCheckedChange = { enabled -> model.setFuzzyRuleEnabled(rule.id, enabled) },
                enabled = state.fuzzyPinyinEnabled,
            )
        }
    }
}
