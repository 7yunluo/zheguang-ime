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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.yunluo.zheguang.core.SentenceGuessModels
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

/** 「智能预测」大脑描线矢量图标（24×24，与桌面端及输入栏气泡统一）。 */
internal val BrainOutlineIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "BrainOutline",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            // 中缝
            moveTo(12.0f, 5.5f)
            lineTo(12.0f, 18.2f)
            // 左半球
            moveTo(12.0f, 5.5f)
            curveTo(12.0f, 3.3f, 9.0f, 2.5f, 7.2f, 4.0f)
            curveTo(5.8f, 4.0f, 4.5f, 5.3f, 4.8f, 7.0f)
            curveTo(3.0f, 7.7f, 2.4f, 10.2f, 3.8f, 12.0f)
            curveTo(2.5f, 13.7f, 3.3f, 16.5f, 5.4f, 17.0f)
            curveTo(5.6f, 19.3f, 8.0f, 20.6f, 10.2f, 19.8f)
            curveTo(11.2f, 19.5f, 12.0f, 18.8f, 12.0f, 18.0f)
            // 右半球
            moveTo(12.0f, 5.5f)
            curveTo(12.0f, 3.3f, 15.0f, 2.5f, 16.8f, 4.0f)
            curveTo(18.2f, 4.0f, 19.5f, 5.3f, 19.2f, 7.0f)
            curveTo(21.0f, 7.7f, 21.6f, 10.2f, 20.2f, 12.0f)
            curveTo(21.5f, 13.7f, 20.7f, 16.5f, 18.6f, 17.0f)
            curveTo(18.4f, 19.3f, 16.0f, 20.6f, 13.8f, 19.8f)
            curveTo(12.8f, 19.5f, 12.0f, 18.8f, 12.0f, 18.0f)
            // 脑沟回描线
            moveTo(12.0f, 9.2f)
            curveTo(10.2f, 9.2f, 9.0f, 8.2f, 8.4f, 6.8f)
            moveTo(6.2f, 12.5f)
            curveTo(7.8f, 12.5f, 9.0f, 13.5f, 9.2f, 15.2f)
            moveTo(12.0f, 9.2f)
            curveTo(13.8f, 9.2f, 15.0f, 8.2f, 15.6f, 6.8f)
            moveTo(17.8f, 12.5f)
            curveTo(16.2f, 12.5f, 15.0f, 13.5f, 14.8f, 15.2f)
        }
    }.build()
}

/** 输入页里「智能预测」入口的一行摘要；需在 IO 线程调用。 */
internal fun sentenceGuessSummary(context: Context, state: SettingsUiState): String {
    val installed = GuessModelCatalog.isInstalled(context)
    return when {
        state.sentenceGuessEnabled && installed -> "已开启 · 本地离线预测"
        state.sentenceGuessEnabled -> "已开启 · 需先下载模型"
        installed -> "已关闭 · 预测模型已就绪"
        else -> "已关闭 · 可下载约 99 MB 预测模型"
    }
}

/** 「智能预测」设置页：独立总开关与端侧双模型下载管理。 */
@Composable
internal fun GuessModelPage(
    model: SettingsModel,
    onToast: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = model.state
    val downloadState by GuessModelDownloadManager.state.collectAsState()
    val revision = downloadState.revision

    LaunchedEffect(downloadState.messageSeq) {
        val msg = downloadState.message
        if (!msg.isNullOrEmpty()) {
            onToast(msg)
            GuessModelDownloadManager.clearMessage(downloadState.messageSeq)
        }
    }

    val installedBytes by produceState(initialValue = 0L, context, revision) {
        value = withContext(Dispatchers.IO) { GuessModelCatalog.installedBytes(context) }
    }
    val partialBytes by produceState(initialValue = 0L, context, revision) {
        value = withContext(Dispatchers.IO) { GuessModelCatalog.partialBytes(context) }
    }
    val modelReady = installedBytes > 0L
    val isDownloading = downloadState.downloading
    var showDeleteDialog by remember { mutableStateOf(false) }

    SettingsGroup(
        title = "智能预测",
        hint = "在内置候选重排的基础上，停顿时额外提供整句预测",
    ) {
        GlassSwitchPreference(
            title = "启用智能预测",
            summary = if (modelReady) {
                "输入 ≥2 个音节停顿后，在右上角悬浮气泡（外接键盘在二号位）给出预测整句"
            } else {
                "需先下载下方预测模型（约 99 MB）"
            },
            startAction = { SettingIcon(BrainOutlineIcon) },
            checked = state.sentenceGuessEnabled,
            onCheckedChange = { enabled ->
                if (enabled && !modelReady) {
                    onToast("请先下载端侧预测模型后再开启")
                    if (!isDownloading) {
                        GuessModelDownloadManager.startDownload(context) {
                            Handler(Looper.getMainLooper()).post {
                                model.setSentenceGuessEnabled(true)
                                ZgSettings.bumpSentenceGuessModelRevision(context)
                            }
                        }
                    }
                } else {
                    model.setSentenceGuessEnabled(enabled)
                }
            },
        )
    }

    SettingsGroup(
        title = "离线模型",
        hint = "全程端侧离线运行，不上传任何输入内容 · ${SentenceGuessModels.MODEL_LICENSE}",
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            val installedLabel = if (installedBytes > 0L) {
                GuessModelCatalog.formatSizeMb(installedBytes)
            } else {
                GuessModelCatalog.SIZE_LABEL
            }
            BasicComponent(
                title = GuessModelCatalog.MODEL_NAME,
                summary = when {
                    isDownloading -> downloadState.statusText.ifEmpty { "正在准备下载…" }
                    modelReady -> "$installedLabel · 预测模型已就绪（本地离线推理）"
                    partialBytes > 0L ->
                        "已缓存 ${GuessModelCatalog.formatSizeMb(partialBytes)} / ${GuessModelCatalog.SIZE_LABEL} · 点击继续下载"
                    else -> "${GuessModelCatalog.SIZE_LABEL} · ${GuessModelCatalog.MODEL_DESCRIPTION}"
                },
                startAction = {
                    if (modelReady) {
                        Box(
                            modifier = Modifier.size(22.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = MiuixIcons.Ok,
                                contentDescription = "已下载",
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    } else {
                        SettingIcon(MiuixIcons.Download)
                    }
                },
                endActions = {
                    if ((modelReady || partialBytes > 0L) && !isDownloading) {
                        IconButton(onClick = { showDeleteDialog = true }) {
                            Icon(
                                imageVector = MiuixIcons.Delete,
                                contentDescription = "删除模型",
                                tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                },
                onClick = {
                    when {
                        isDownloading -> GuessModelDownloadManager.cancel()
                        modelReady -> onToast("预测模型已就绪，打开上方开关即可使用")
                        else -> {
                            GuessModelDownloadManager.startDownload(context) {
                                Handler(Looper.getMainLooper()).post {
                                    model.setSentenceGuessEnabled(true)
                                    ZgSettings.bumpSentenceGuessModelRevision(context)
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

    SettingsGroup(title = "说明") {
        BasicComponent(title = "与「智能纠错」相互独立，可自由搭配开关，弥补全拼撞车、双拼/九键误触与同音错别字。")
        GroupDivider()
        BasicComponent(title = "屏幕键盘模式出现在预编辑气泡同一行的最右侧；外接实体键盘与桌面端出现在候选二号位。")
        GroupDivider()
        BasicComponent(title = "推理运行在独立进程，输入停顿约 0.2 秒后异步计算，不拖慢正常打字，空闲自动释放内存。")
    }

    if (showDeleteDialog) {
        val label = if (modelReady) {
            "将删除已下载的 ${GuessModelCatalog.formatSizeMb(installedBytes)} 模型文件，并关闭「智能预测」。"
        } else {
            "将清理已缓存的 ${GuessModelCatalog.formatSizeMb(partialBytes)} 未完成下载文件。"
        }
        ConfirmDialog(
            title = "删除「智能预测」模型",
            summary = label,
            confirm = "删除",
            onDismiss = { showDeleteDialog = false },
            onConfirm = {
                showDeleteDialog = false
                scope.launch {
                    withContext(Dispatchers.IO) {
                        GuessModelCatalog.delete(context)
                    }
                    model.setSentenceGuessEnabled(false)
                    ZgSettings.bumpSentenceGuessModelRevision(context)
                    GuessModelDownloadManager.notifyModelChanged()
                    onToast("已删除「智能预测」模型")
                }
            },
        )
    }
}
