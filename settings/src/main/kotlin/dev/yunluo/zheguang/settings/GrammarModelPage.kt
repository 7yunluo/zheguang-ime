// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.yunluo.zheguang.core.GrammarModelId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Delete
import top.yukonga.miuix.kmp.icon.extended.Download
import top.yukonga.miuix.kmp.icon.extended.Ok
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 输入页里「语言模型」入口的一行摘要；需在 IO 线程调用。 */
internal fun grammarModelSummary(context: Context, state: SettingsUiState): String {
    val selected = GrammarModelId.of(state.grammarModel)
    if (selected == GrammarModelId.WANXIANG_LTS &&
        GrammarModelCatalog.isInstalled(context, GrammarModelId.WANXIANG_LTS)
    ) {
        val size = GrammarModelCatalog.formatSizeMb(
            GrammarModelCatalog.installedBytes(context, GrammarModelId.WANXIANG_LTS),
        )
        return "万象 LTS 大模型（$size）"
    }
    return "白霜 · 墨奇（内置 7 MB）"
}

/** 语言模型管理页：切换内置模型与可选下载的万象 LTS 大模型。 */
@Composable
internal fun GrammarModelPage(
    model: SettingsModel,
    onToast: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = model.state
    val downloadState by GrammarModelDownloadManager.state.collectAsState()
    val revision = downloadState.revision
    val downloadingId = downloadState.downloadingId

    LaunchedEffect(downloadState.messageSeq) {
        val msg = downloadState.message
        if (!msg.isNullOrEmpty()) {
            onToast(msg)
            GrammarModelDownloadManager.clearMessage(downloadState.messageSeq)
        }
    }

    val spec = GrammarModelCatalog.wanxiangLts
    val installedBytes by produceState(initialValue = 0L, context, revision) {
        value = withContext(Dispatchers.IO) {
            GrammarModelCatalog.installedBytes(context, spec.id)
        }
    }
    val partialBytes by produceState(initialValue = 0L, context, revision) {
        value = withContext(Dispatchers.IO) {
            GrammarModelCatalog.partialBytes(context, spec.id)
        }
    }
    val wanxiangReady = installedBytes > 0L
    val selectedId = GrammarModelId.of(state.grammarModel)
    val effectiveId = if (selectedId == GrammarModelId.WANXIANG_LTS && wanxiangReady) {
        GrammarModelId.WANXIANG_LTS
    } else {
        GrammarModelId.BUILTIN
    }
    val isDownloading = downloadingId == spec.id.code
    var showDeleteDialog by remember { mutableStateOf(false) }

    SettingsGroup(
        title = "中文语法模型",
        hint = "点击已就绪的模型即可切换使用",
    ) {
        BasicComponent(
            title = "白霜 · 墨奇（内置）",
            summary = if (effectiveId == GrammarModelId.BUILTIN) {
                "7 MB · 当前使用"
            } else {
                "7 MB · 随包内置，点击切换使用"
            },
            startAction = {
                Box(
                    modifier = Modifier.size(22.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (effectiveId == GrammarModelId.BUILTIN) {
                        Icon(
                            imageVector = MiuixIcons.Ok,
                            contentDescription = "已选中",
                            tint = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            },
            onClick = {
                if (effectiveId != GrammarModelId.BUILTIN) {
                    model.setGrammarModel(GrammarModelId.BUILTIN.code)
                    onToast("已切换为内置墨奇模型")
                }
            },
        )
        GroupDivider()
        Column(modifier = Modifier.fillMaxWidth()) {
            val installedLabel = if (installedBytes > 0L) {
                GrammarModelCatalog.formatSizeMb(installedBytes)
            } else {
                spec.sizeLabel
            }
            BasicComponent(
                title = spec.name,
                summary = when {
                    isDownloading -> downloadState.statusText.ifEmpty { "正在准备下载…" }
                    wanxiangReady && effectiveId == GrammarModelId.WANXIANG_LTS ->
                        "$installedLabel · 当前使用"
                    wanxiangReady ->
                        "$installedLabel · 已下载，点击切换使用"
                    partialBytes > 0L ->
                        "已缓存 ${GrammarModelCatalog.formatSizeMb(partialBytes)} / ${spec.sizeLabel} · 点击继续下载"
                    else ->
                        "${spec.sizeLabel} · ${spec.description}"
                },
                startAction = {
                    if (wanxiangReady) {
                        Box(
                            modifier = Modifier.size(22.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (effectiveId == GrammarModelId.WANXIANG_LTS) {
                                Icon(
                                    imageVector = MiuixIcons.Ok,
                                    contentDescription = "已选中",
                                    tint = MiuixTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    } else {
                        SettingIcon(MiuixIcons.Download)
                    }
                },
                endActions = {
                    if ((wanxiangReady || partialBytes > 0L) && !isDownloading) {
                        IconButton(onClick = { showDeleteDialog = true }) {
                            Icon(
                                imageVector = MiuixIcons.Delete,
                                contentDescription = "删除 ${spec.name}",
                                tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                },
                onClick = {
                    when {
                        isDownloading -> GrammarModelDownloadManager.cancel()
                        wanxiangReady -> {
                            if (effectiveId != GrammarModelId.WANXIANG_LTS) {
                                model.setGrammarModel(GrammarModelId.WANXIANG_LTS.code)
                                onToast("已切换为 ${spec.name}")
                            }
                        }
                        else -> {
                            GrammarModelDownloadManager.startDownload(context, spec) {
                                Handler(Looper.getMainLooper()).post {
                                    model.setGrammarModel(spec.id.code)
                                    ZgSettings.bumpGrammarModelRevision(context)
                                }
                            }
                        }
                    }
                },
            )
            if (isDownloading) {
                LinearProgressIndicator(
                    progress = downloadState.progress,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                )
            }
        }
    }

    if (showDeleteDialog) {
        val label = if (wanxiangReady) {
            "将删除已下载的 ${GrammarModelCatalog.formatSizeMb(installedBytes)} 模型文件并切回内置墨奇模型。"
        } else {
            "将清理已缓存的 ${GrammarModelCatalog.formatSizeMb(partialBytes)} 未完成下载文件。"
        }
        ConfirmDialog(
            title = "删除「${spec.name}」",
            summary = label,
            confirm = "删除",
            onDismiss = { showDeleteDialog = false },
            onConfirm = {
                showDeleteDialog = false
                scope.launch {
                    withContext(Dispatchers.IO) {
                        GrammarModelCatalog.delete(context, spec.id)
                    }
                    if (GrammarModelId.of(model.state.grammarModel) == spec.id) {
                        model.setGrammarModel(GrammarModelId.BUILTIN.code)
                    }
                    ZgSettings.bumpGrammarModelRevision(context)
                    GrammarModelDownloadManager.notifyModelChanged()
                    onToast("已删除 ${spec.name}")
                }
            },
        )
    }
}
