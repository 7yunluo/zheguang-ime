// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.yunluo.zheguang.core.CorrectionStrength
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Tune

/** 智能纠错入口的摘要：总开关状态、强度与开启的种类条数。 */
internal fun correctionSummary(state: SettingsUiState): String {
    if (!state.correctionEnabled) return "已关闭"
    val kinds = listOf(
        state.correctionNeighborEnabled,
        state.correctionTranspositionEnabled,
        state.correctionExtraEnabled,
        state.correctionOmissionEnabled,
    )
    return "${state.correctionStrength.label} · ${kinds.count { it }}/${kinds.size} 种"
}

private fun strengthHint(strength: CorrectionStrength): String = when (strength) {
    CorrectionStrength.NEVER -> "打对的拼音永远排第一，纠错词只放在后面"
    CorrectionStrength.CAREFUL -> "默认推荐：几乎不改坏正常输入，只对极高频错词提至首位"
    CorrectionStrength.STANDARD -> "平衡纠错与原拼写，常见错词可排第一"
    CorrectionStrength.EAGER -> "更积极地把纠错词提到第一，偶发误伤生僻词"
}

/** 智能纠错：总开关、纠错强度与逐种纠错的独立开关。 */
@Composable
internal fun CorrectionPage(model: SettingsModel) {
    val state = model.state
    SettingsGroup(title = "智能纠错") {
        GlassSwitchPreference(
            title = "启用智能纠错",
            summary = "纠正打错的拼音",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.correctionEnabled,
            onCheckedChange = model::setCorrectionEnabled,
        )
    }

    if (state.correctionEnabled) {
        val strengths = CorrectionStrength.entries
        val selectedIndex = strengths.indexOf(state.correctionStrength).coerceAtLeast(0)
        SettingsGroup(
            title = "纠错强度",
            hint = strengthHint(state.correctionStrength),
        ) {
            SegmentedPills(
                options = strengths.map { it.label },
                selectedIndex = selectedIndex,
                onSelect = { idx -> model.setCorrectionStrength(strengths[idx]) },
                fill = true,
                onCard = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    }

    SettingsGroup(title = "纠错种类") {
        GlassSwitchPreference(
            title = "邻键纠错",
            summary = "纠正按偏到旁边的键",
            checked = state.correctionNeighborEnabled,
            onCheckedChange = model::setCorrectionNeighborEnabled,
            enabled = state.correctionEnabled,
        )
        GroupDivider()
        GlassSwitchPreference(
            title = "顺序纠错",
            summary = "纠正相邻两个字母打反",
            checked = state.correctionTranspositionEnabled,
            onCheckedChange = model::setCorrectionTranspositionEnabled,
            enabled = state.correctionEnabled,
        )
        GroupDivider()
        GlassSwitchPreference(
            title = "多键纠错",
            summary = "纠正多打出一个字母",
            checked = state.correctionExtraEnabled,
            onCheckedChange = model::setCorrectionExtraEnabled,
            enabled = state.correctionEnabled,
        )
        GroupDivider()
        GlassSwitchPreference(
            title = "漏键纠错",
            summary = "纠正少打一个字母",
            checked = state.correctionOmissionEnabled,
            onCheckedChange = model::setCorrectionOmissionEnabled,
            enabled = state.correctionEnabled,
        )
    }

    SettingsGroup(title = "适用范围") {
        CorrectionInfoRow("全拼四种都纠，双拼仅对拼不通的键位做邻键纠错，九键不纠。")
        GroupDivider()
        CorrectionInfoRow("多键纠错在有合法读法时不抢第一位，不会吞掉句尾语气词与正在打的声母。")
        GroupDivider()
        CorrectionInfoRow("单个音节不抢占原读音；通用漏键在输入略微停顿后补查。")
    }
}

/** 一页里的纯说明行，不可点。 */
@Composable
private fun CorrectionInfoRow(text: String) {
    BasicComponent(title = text)
}
