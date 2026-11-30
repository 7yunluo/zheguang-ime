// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.SearchBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 设置页顶部的搜索框：输入时直接在框下列出命中的设置项，点一条就跳到它所在的页面。
 *
 * @param expanded 搜索框是否展开（展开时弹键盘并列结果），收起时清掉搜索词
 * @param onExpandedChange 展开状态变化；点页面别处要由调用方收起
 * @param onOpen 打开命中的设置项所在的页面
 */
@Composable
internal fun SettingsSearchBar(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onOpen: (SettingsPage) -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by remember { mutableStateOf("") }
    val hits = remember(query) { SettingsSearch.search(query, SettingsSearch.MAX_RESULTS) }
    val suggestions = remember(query) {
        if (query.isBlank() || hits.isNotEmpty()) {
            emptyList()
        } else {
            SettingsSearch.suggestions(query, SettingsSearch.MAX_SUGGESTIONS)
        }
    }
    // 收起时把搜索词清掉，下次点开是干净的
    LaunchedEffect(expanded) {
        if (!expanded) query = ""
    }

    fun open(entry: SettingsEntry) {
        onExpandedChange(false)
        entry.page?.let(onOpen)
    }

    SearchBar(
        inputField = {
            GlassSearchField(
                query = query,
                onQueryChange = { query = it },
                label = "搜索设置项…",
                expanded = expanded,
                onExpandedChange = onExpandedChange,
            )
        },
        expanded = expanded,
        onExpandedChange = onExpandedChange,
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp),
    ) {
        if (hits.isNotEmpty()) {
            SettingsCard(modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                hits.forEachIndexed { index, entry ->
                    if (index > 0) GroupDivider()
                    SettingsEntryRow(entry = entry, onClick = { open(entry) })
                }
            }
        } else if (suggestions.isNotEmpty()) {
            Text(
                text = "你要找的是不是——",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onBackgroundVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 2.dp),
            )
            SettingsCard(modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                suggestions.forEachIndexed { index, entry ->
                    if (index > 0) GroupDivider()
                    SettingsEntryRow(entry = entry, onClick = { open(entry) })
                }
            }
        } else if (query.isNotBlank()) {
            Text(
                text = "没找到相关的设置，换个说法试试",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onBackgroundVariant.copy(alpha = 0.7f),
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
            )
        }
    }
}

/** 一条搜索结果：标题加「所在页 › 分组」。 */
@Composable
private fun SettingsEntryRow(entry: SettingsEntry, onClick: () -> Unit) {
    ArrowPreference(
        title = entry.title,
        summary = entry.path(),
        onClick = onClick,
    )
}
