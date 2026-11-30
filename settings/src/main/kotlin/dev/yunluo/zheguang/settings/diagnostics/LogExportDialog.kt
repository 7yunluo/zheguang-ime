// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings.diagnostics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dev.yunluo.zheguang.settings.CenteredDialog
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 导出应用日志的说明弹窗：打包读 logcat 要一会儿，所以点了先忙住，打完直接起系统分享。
 *
 * @param notify 打包或分享结束后要提示的那句话
 */
@Composable
internal fun LogExportDialog(onDismiss: () -> Unit, notify: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    CenteredDialog(
        show = true,
        title = "导出应用日志",
        summary = "把设备信息、设置项、诊断记录、崩溃堆栈与最近的 logcat 打成一个压缩包。",
        onDismissRequest = { if (!busy) onDismiss() },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "压缩包里没有词库文件，设置里的密码、令牌与服务器地址都隐藏了；诊断记录与 logcat " +
                    "可能带少量打过字的字词。导出后选一个应用发出去就行。",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onBackgroundVariant,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(text = "取消", enabled = !busy, onClick = onDismiss)
                TextButton(
                    text = if (busy) "打包中…" else "打包并分享",
                    enabled = !busy,
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = {
                        busy = true
                        scope.launch {
                            val result = withContext(Dispatchers.IO) { LogExport.build(context) }
                            busy = false
                            when (result) {
                                is LogExportResult.Ok -> {
                                    onDismiss()
                                    LogExport.share(context, result.file)?.let(notify)
                                }

                                is LogExportResult.Failed -> notify("导出失败：${result.message}")
                            }
                        }
                    },
                )
            }
        }
    }
}
