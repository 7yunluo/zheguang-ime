// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import dev.yunluo.zheguang.settings.update.UpdateChannel
import dev.yunluo.zheguang.settings.update.UpdateRelease
import dev.yunluo.zheguang.settings.update.UpdateState
import androidx.compose.ui.platform.LocalContext
import dev.yunluo.zheguang.settings.diagnostics.Diagnostics
import java.io.File
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.CloudFill
import top.yukonga.miuix.kmp.icon.extended.File
import top.yukonga.miuix.kmp.icon.extended.Info
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.icon.extended.Tune
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 「其他」分组：更新通道、检查更新、版本号与开源许可；构建版另有导出应用日志。 */
@Composable
internal fun OtherSettingsGroup(
    version: String,
    updateState: UpdateState,
    channel: UpdateChannel,
    syncSummary: String,
    syncSelected: Boolean = false,
    updateNoticeEnabled: Boolean,
    onOpenSync: () -> Unit,
    onChannelChange: (UpdateChannel) -> Unit,
    onUpdateAction: () -> Unit,
    onUpdateNoticeChange: (Boolean) -> Unit,
    onExportLogs: () -> Unit,
    onShowLicenses: () -> Unit,
) {
    val context = LocalContext.current
    // 是不是构建版在一次组合里问一次就够，别每次重组都去读包信息
    val devBuild = remember(context) { Diagnostics.isDevBuild(context) }
    SettingsGroup(title = "其他") {
        ArrowPreference(
            title = "同步",
            summary = syncSummary,
            startAction = { SettingIcon(MiuixIcons.CloudFill) },
            onClick = onOpenSync,
            holdDownState = syncSelected,
        )
        GroupDivider()
        OverlayDropdownPreference(
            items = UpdateChannel.entries.map { it.label },
            selectedIndex = channel.ordinal,
            title = "更新通道",
            summary = channel.summary,
            startAction = { SettingIcon(MiuixIcons.Tune) },
            onSelectedIndexChange = { index -> onChannelChange(UpdateChannel.entries[index]) },
        )
        GroupDivider()
        ArrowPreference(
            title = "检查更新",
            summary = updateSummary(version, updateState),
            startAction = { SettingIcon(MiuixIcons.Refresh) },
            endActions = { updateBadge(updateState)?.let { ValueText(it) } },
            onClick = onUpdateAction,
        )
        GroupDivider()
        GlassSwitchPreference(
            title = "更新提示",
            summary = "在键盘工具栏图标上显示小红点，弹出键盘时快速检查更新",
            startAction = { SettingIcon(MiuixIcons.Info) },
            checked = updateNoticeEnabled,
            onCheckedChange = onUpdateNoticeChange,
        )
        GroupDivider()
        BasicComponent(
            title = "版本",
            startAction = { SettingIcon(MiuixIcons.Info) },
            endActions = { ValueText(version) },
        )
        // 诊断日志开关与导出应用日志只在构建版里出现，正式版不给用户看
        if (devBuild) {
            var logEnabled by remember(context) { mutableStateOf(Diagnostics.isLogEnabled(context)) }
            GroupDivider()
            GlassSwitchPreference(
                title = "记录诊断日志",
                summary = "默认关闭，仅在需要导出日志排查问题时开启",
                startAction = { SettingIcon(MiuixIcons.Info) },
                checked = logEnabled,
                onCheckedChange = { enabled ->
                    logEnabled = enabled
                    Diagnostics.setLogEnabled(context, enabled)
                },
            )
            GroupDivider()
            ArrowPreference(
                title = "导出应用日志",
                summary = "把设备信息、设置、诊断记录与崩溃堆栈打成压缩包",
                startAction = { SettingIcon(MiuixIcons.File) },
                onClick = onExportLogs,
            )
        }
        GroupDivider()
        ArrowPreference(
            title = "开源许可",
            startAction = { SettingIcon(MiuixIcons.File) },
            onClick = onShowLicenses,
        )
    }
}

/** 检查更新那一行的说明，跟着当前状态变。 */
private fun updateSummary(version: String, state: UpdateState): String = when (state) {
    UpdateState.Idle -> "现在是 $version，点一下检查最新版本"
    UpdateState.Checking -> "正在检查…"
    is UpdateState.UpToDate -> state.latest?.let { "已是最新，服务器上是 $it" } ?: "这个通道上还没有发布过版本"
    is UpdateState.Available -> if (state.release.isIncremental) {
        "${state.release.versionName} 增量包 ${sizeText(state.release.downloadSizeBytes)}，点一下更新"
    } else {
        "${state.release.versionName} ${sizeText(state.release.sizeBytes)}，点一下更新"
    }
    is UpdateState.Downloading -> if (state.incremental) {
        "正在下载增量包 ${state.release.versionName}：${downloadPercent(state)}"
    } else {
        "正在下载 ${state.release.versionName}：${downloadPercent(state)}"
    }
    is UpdateState.Patching -> "正在合成 ${state.release.versionName} 安装包：${patchingPercent(state)}"
    is UpdateState.Ready -> "${state.release.versionName} 已就绪，点一下安装"
    is UpdateState.Failed -> "${state.message}，点一下重试"
}

/** 检查更新那一行右侧的短状态。 */
private fun updateBadge(state: UpdateState): String? = when (state) {
    UpdateState.Idle -> null
    UpdateState.Checking -> "检查中"
    is UpdateState.UpToDate -> "已是最新"
    is UpdateState.Available -> "新版本"
    is UpdateState.Downloading -> downloadPercent(state)
    is UpdateState.Patching -> "合成中"
    is UpdateState.Ready -> "可安装"
    is UpdateState.Failed -> "失败"
}

/** 更新说明最多显示这么多字。 */
private const val NOTES_MAX_CHARS = 2000

private fun downloadPercent(state: UpdateState.Downloading): String =
    if (state.total > 0) "${(state.downloaded * 100 / state.total).coerceIn(0, 100)}%" else "下载中"

private fun patchingPercent(state: UpdateState.Patching): String =
    if (state.total > 0) "${(state.written * 100 / state.total).coerceIn(0, 100)}%" else "合成中"

private fun sizeText(bytes: Long): String = when {
    bytes <= 0 -> "大小未知"
    bytes >= 1024L * 1024 * 1024 -> "%.1f GB".format(bytes / (1024.0 * 1024 * 1024))
    bytes >= 1024L * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    else -> "%.0f KB".format(bytes / 1024.0)
}

/**
 * 有可用更新时的弹窗：忽略、下载、安装都在这里，下载中显示进度。
 *
 * 只在状态属于某一次发布时显示；[onDismiss] 关掉弹窗但不改动状态，条目上还留着这一版。
 */
@Composable
internal fun UpdateDialog(
    state: UpdateState,
    version: String,
    channel: UpdateChannel,
    onIgnore: (UpdateRelease) -> Unit,
    onDownload: (UpdateRelease) -> Unit,
    onCancelDownload: () -> Unit,
    onInstall: (File) -> Unit,
    onRetry: (UpdateRelease) -> Unit,
    onDismiss: () -> Unit,
) {
    val release = when (state) {
        is UpdateState.Available -> state.release
        is UpdateState.Downloading -> state.release
        is UpdateState.Patching -> state.release
        is UpdateState.Ready -> state.release
        is UpdateState.Failed -> state.release
        else -> null
    } ?: return

    val context = LocalContext.current

    Dialog(onDismissRequest = onDismiss) {
        SettingsCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "发现新版本 ${release.versionName}",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                val sizeSummary = if (release.isIncremental) {
                    "增量更新 ${sizeText(release.downloadSizeBytes)}（原包 ${sizeText(release.sizeBytes)}）"
                } else {
                    sizeText(release.sizeBytes)
                }
                Text(
                    text = "现在是 $version · ${channel.label} · $sizeSummary",
                    fontSize = 11.sp,
                    color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                )
                Text(
                    text = release.notes.take(NOTES_MAX_CHARS).ifBlank { "这一版没有写更新说明" },
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onBackgroundVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 200.dp)
                        .verticalScroll(rememberScrollState()),
                )
                if (state is UpdateState.Downloading) {
                    DownloadProgress(state)
                }
                if (state is UpdateState.Patching) {
                    PatchingProgress(state)
                }
                if (state is UpdateState.Failed) {
                    Text(
                        text = state.message,
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.error,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    when (state) {
                        is UpdateState.Downloading -> {
                            TextButton(text = "取消下载", onClick = onCancelDownload)
                        }

                        is UpdateState.Patching -> {
                            TextButton(text = "取消", onClick = onCancelDownload)
                        }

                        is UpdateState.Ready -> {
                            TextButton(text = "稍后", onClick = onDismiss)
                            TextButton(
                                text = "安装",
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                onClick = { onInstall(state.file) },
                            )
                        }

                        is UpdateState.Failed -> {
                            TextButton(text = "关闭", onClick = onDismiss)
                            val openUrl = state.openUrl
                            if (!openUrl.isNullOrBlank()) {
                                TextButton(
                                    text = "前往 Releases",
                                    colors = ButtonDefaults.textButtonColorsPrimary(),
                                    onClick = {
                                        runCatching {
                                            context.startActivity(
                                                Intent(Intent.ACTION_VIEW, Uri.parse(openUrl))
                                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                            )
                                        }
                                        onDismiss()
                                    },
                                )
                            } else {
                                TextButton(
                                    text = "重试",
                                    colors = ButtonDefaults.textButtonColorsPrimary(),
                                    onClick = { onRetry(release) },
                                )
                            }
                        }

                        else -> {
                            TextButton(text = "忽略", onClick = { onIgnore(release) })
                            TextButton(
                                text = "下载",
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                onClick = { onDownload(release) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 下载进度：一条细进度条加已下载/总量。 */
@Composable
private fun DownloadProgress(state: UpdateState.Downloading) {
    val fraction = if (state.total > 0) {
        (state.downloaded.toFloat() / state.total).coerceIn(0f, 1f)
    } else {
        0f
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.12f), RoundedCornerShape(2.dp)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(4.dp)
                    .background(MiuixTheme.colorScheme.primary, RoundedCornerShape(2.dp)),
            )
        }
        Text(
            text = if (state.incremental) {
                "正在下载增量包 ${sizeText(state.downloaded)} / ${sizeText(state.total)}"
            } else {
                "正在下载 ${sizeText(state.downloaded)} / ${sizeText(state.total)}"
            },
            fontSize = 11.sp,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
        )
    }
}

/** 增量合成进度：从本机安装包与补丁还原目标 APK。 */
@Composable
private fun PatchingProgress(state: UpdateState.Patching) {
    val fraction = if (state.total > 0) {
        (state.written.toFloat() / state.total).coerceIn(0f, 1f)
    } else {
        0f
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.12f), RoundedCornerShape(2.dp)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(4.dp)
                    .background(MiuixTheme.colorScheme.primary, RoundedCornerShape(2.dp)),
            )
        }
        Text(
            text = "正在合成安装包 ${sizeText(state.written)} / ${sizeText(state.total)}",
            fontSize = 11.sp,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
        )
    }
}
