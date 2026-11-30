// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.yunluo.zheguang.core.CloudOcrProvider
import dev.yunluo.zheguang.core.OnlineTranslateProvider
import dev.yunluo.zheguang.core.TranslateEngineMode
import dev.yunluo.zheguang.core.TranslateHelper
import dev.yunluo.zheguang.core.TranslateLanguage
import dev.yunluo.zheguang.translate.OfflineTranslatorNative
import dev.yunluo.zheguang.translate.OnlineTranslateClient
import dev.yunluo.zheguang.translate.OnlineTranslateConfig
import dev.yunluo.zheguang.translate.TranslateModelCatalog
import dev.yunluo.zheguang.translate.TranslateModelDownloadManager
import dev.yunluo.zheguang.translate.TranslateModelSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Delete
import top.yukonga.miuix.kmp.icon.extended.Download
import top.yukonga.miuix.kmp.icon.extended.Edit
import top.yukonga.miuix.kmp.icon.extended.Info
import top.yukonga.miuix.kmp.icon.extended.Ok
import top.yukonga.miuix.kmp.icon.extended.Translate
import top.yukonga.miuix.kmp.icon.extended.Tune
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal fun translateSummary(context: Context, state: SettingsUiState): String {
    val mode = TranslateEngineMode.of(state.translateEngineMode)
    if (mode == TranslateEngineMode.ONLINE) {
        val provider = OnlineTranslateProvider.of(state.translateOnlineProvider)
        return "在线翻译（${provider.label}）"
    }
    if (!OfflineTranslatorNative.load()) return "离线翻译（当前架构不支持）"
    val readyPartners = TranslateLanguage.offlinePartners.filter {
        TranslateModelCatalog.isPartnerInstalled(context, it)
    }
    if (readyPartners.isNotEmpty()) {
        val preview = readyPartners.take(4).joinToString("/") { it.chip }
        val tail = if (readyPartners.size > 4) " 等${readyPartners.size}语" else ""
        return "离线翻译 · 已就绪 $preview$tail"
    }
    val installedCount = TranslateModelCatalog.installedCount(context)
    return if (installedCount == 0) {
        "离线翻译 · 未下载模型"
    } else {
        "离线翻译 · 已下载 $installedCount 个单向包"
    }
}

private data class DeletePartnerTarget(
    val language: TranslateLanguage,
    val specs: List<TranslateModelSpec>,
    val sizeLabel: String,
)

@Composable
internal fun TranslatePage(
    model: SettingsModel,
    onToast: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = model.state

    val downloadState by TranslateModelDownloadManager.state.collectAsState()
    val modelRevision = downloadState.revision
    val downloadingId = downloadState.downloadingId
    val downloadProgress = downloadState.progress
    val downloadStatus = downloadState.statusText
    LaunchedEffect(downloadState.messageSeq) {
        val msg = downloadState.message
        if (!msg.isNullOrEmpty()) {
            onToast(msg)
            TranslateModelDownloadManager.clearMessage(downloadState.messageSeq)
        }
    }

    val engineMode = TranslateEngineMode.of(state.translateEngineMode)
    val isOnline = engineMode == TranslateEngineMode.ONLINE
    val offlineSupported = remember { OfflineTranslatorNative.load() }

    var deleteTarget by remember { mutableStateOf<DeletePartnerTarget?>(null) }
    var showAllOfflineLanguages by remember { mutableStateOf(false) }
    var editField by remember { mutableStateOf<TranslateEditField?>(null) }
    var testingConnection by remember { mutableStateOf(false) }
    var lastTestResult by remember { mutableStateOf<String?>(null) }

    SettingsGroup(
        title = "翻译方式",
        hint = "打开键盘工具栏或工具菜单里的「即时翻译」后，键盘上方会出现翻译栏，停手即自动将译文写入目标输入框。",
    ) {
        SegmentedPills(
            options = listOf("离线翻译", "在线翻译"),
            selectedIndex = if (isOnline) 1 else 0,
            onSelect = { idx ->
                val target = if (idx == 1) TranslateEngineMode.ONLINE else TranslateEngineMode.OFFLINE
                model.setTranslateEngineMode(target.code)
            },
            fill = true,
            onCard = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        )
        if (isOnline) {
            GroupDivider()
            GlassSwitchPreference(
                title = "断网时自动回退离线翻译",
                summary = if (offlineSupported) "在线接口连不上且已下载对应方向模型时自动切换离线" else "当前设备架构不支持离线模型",
                startAction = { SettingIcon(MiuixIcons.Translate) },
                checked = offlineSupported && state.translateFallbackOffline,
                onCheckedChange = model::setTranslateFallbackOffline,
                enabled = offlineSupported,
            )
        }
    }

    SettingsGroup(title = "语言设置") {
        val sourceList = TranslateLanguage.sourceOptions
        val selectedSource = TranslateLanguage.sourceOf(state.translateSourceLang)
        OverlayDropdownPreference(
            items = sourceList.map { it.label },
            selectedIndex = sourceList.indexOf(selectedSource).coerceAtLeast(0),
            title = "原文语言",
            summary = if (selectedSource == TranslateLanguage.AUTO) {
                "自动检测（打中文译成目标语言，打外文译回中文）"
            } else {
                selectedSource.label
            },
            startAction = { SettingIcon(MiuixIcons.Translate) },
            onSelectedIndexChange = { idx ->
                sourceList.getOrNull(idx)?.let { model.setTranslateSourceLang(it.code) }
            },
        )
        GroupDivider()
        val targetList = TranslateLanguage.targetOptions
        val selectedTarget = TranslateLanguage.targetOf(state.translateTargetLang)
        OverlayDropdownPreference(
            items = targetList.map { it.label },
            selectedIndex = targetList.indexOf(selectedTarget).coerceAtLeast(0),
            title = "目标语言",
            summary = selectedTarget.label,
            startAction = { SettingIcon(MiuixIcons.Tune) },
            onSelectedIndexChange = { idx ->
                targetList.getOrNull(idx)?.let { model.setTranslateTargetLang(it.code) }
            },
        )
    }

    if (isOnline) {
        val provider = OnlineTranslateProvider.of(state.translateOnlineProvider)
        val onlineConfig = remember(
            provider,
            state.translateOnlineApiKey,
            state.translateOnlineUrl,
            state.translateOnlineModel,
            state.translateItsAppId,
            state.translateItsSecret,
        ) {
            OnlineTranslateConfig(
                provider = provider,
                apiKey = state.translateOnlineApiKey,
                baseUrl = state.translateOnlineUrl,
                model = state.translateOnlineModel,
                itsAppId = state.translateItsAppId,
                itsSecret = state.translateItsSecret,
            )
        }

        SettingsGroup(title = "在线翻译接口") {
            val providers = OnlineTranslateProvider.available
            OverlayDropdownPreference(
                items = providers.map { it.label },
                selectedIndex = providers.indexOf(provider).coerceAtLeast(0),
                title = "服务商预设",
                summary = provider.label,
                startAction = { SettingIcon(MiuixIcons.Tune) },
                onSelectedIndexChange = { idx ->
                    lastTestResult = null
                    model.selectTranslateOnlineProvider(providers[idx])
                },
            )
            GroupDivider()
            if (provider == OnlineTranslateProvider.IFLYTEK_ITS) {
                ArrowPreference(
                    title = "APPID",
                    summary = state.translateItsAppId.ifBlank { "未填写，点击输入讯飞 APPID" },
                    startAction = { SettingIcon(MiuixIcons.Edit) },
                    onClick = { editField = TranslateEditField.ITS_APP_ID },
                )
                GroupDivider()
                ArrowPreference(
                    title = "APIKey",
                    summary = maskSecret(state.translateOnlineApiKey, required = true),
                    startAction = { SettingIcon(MiuixIcons.Edit) },
                    onClick = { editField = TranslateEditField.API_KEY },
                )
                GroupDivider()
                ArrowPreference(
                    title = "APISecret",
                    summary = maskSecret(state.translateItsSecret, required = true),
                    startAction = { SettingIcon(MiuixIcons.Edit) },
                    onClick = { editField = TranslateEditField.ITS_SECRET },
                )
            } else if (!provider.isBuiltIn) {
                ArrowPreference(
                    title = "API 密钥",
                    summary = maskSecret(state.translateOnlineApiKey, required = provider.requiresApiKey),
                    startAction = { SettingIcon(MiuixIcons.Edit) },
                    onClick = { editField = TranslateEditField.API_KEY },
                )
                if (provider != OnlineTranslateProvider.SPARK_X2) {
                    GroupDivider()
                    ArrowPreference(
                        title = "接口地址 (Base URL)",
                        summary = state.translateOnlineUrl.ifBlank { provider.defaultUrl },
                        startAction = { SettingIcon(MiuixIcons.Edit) },
                        onClick = { editField = TranslateEditField.BASE_URL },
                    )
                    GroupDivider()
                    ArrowPreference(
                        title = "模型名称 (Model)",
                        summary = state.translateOnlineModel.ifBlank { provider.defaultModel },
                        startAction = { SettingIcon(MiuixIcons.Edit) },
                        onClick = { editField = TranslateEditField.MODEL },
                    )
                }
            }
            // 内置服务商接口不给可编辑项，上面那条分隔线直接接「测试接口」
            if (!provider.isBuiltIn) GroupDivider()
            BasicComponent(
                title = "测试接口",
                summary = when {
                    testingConnection -> "正在请求翻译测试…"
                    lastTestResult != null -> lastTestResult
                    else -> "发送「你好」验证接口与密钥是否可用"
                },
                startAction = { SettingIcon(MiuixIcons.Info) },
                onClick = {
                    if (testingConnection) return@BasicComponent
                    testingConnection = true
                    lastTestResult = null
                    scope.launch {
                        val res = withContext(Dispatchers.IO) {
                            OnlineTranslateClient.testConnection(onlineConfig)
                        }
                        testingConnection = false
                        lastTestResult = res.message
                        onToast(res.message)
                    }
                },
            )
        }
    }

    SettingsGroup(
        title = "识屏识别",
        hint = "默认仅使用本机离线 OCR，截图不会离开手机；开启云端接口后可上传压缩截图到自建服务换取更高精度的漫画竖排/小字识别。",
    ) {
        GlassSwitchPreference(
            title = "识屏优先使用云端高精度 OCR",
            summary = if (state.screenOcrUseCloud) "已启用（连不上时自动回落本机 OCR）" else "仅在本机识别（更省流量、不上传截图）",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.screenOcrUseCloud,
            onCheckedChange = model::setScreenOcrUseCloud,
        )
        if (state.screenOcrUseCloud) {
            val ocrProvider = CloudOcrProvider.of(state.screenOcrProvider)
            val ocrProviders = CloudOcrProvider.available
            if (ocrProviders.size > 1) {
                GroupDivider()
                OverlayDropdownPreference(
                    items = ocrProviders.map { it.label },
                    selectedIndex = ocrProviders.indexOf(ocrProvider).coerceAtLeast(0),
                    title = "服务预设",
                    summary = ocrProvider.label,
                    startAction = { SettingIcon(MiuixIcons.Tune) },
                    onSelectedIndexChange = { idx ->
                        model.selectScreenOcrProvider(ocrProviders[idx])
                    },
                )
            }
            if (!ocrProvider.isBuiltIn) {
                GroupDivider()
                ArrowPreference(
                    title = "云端 OCR 接口地址",
                    summary = state.screenOcrCloudUrl.ifBlank { "未填写，点击输入服务根地址" },
                    startAction = { SettingIcon(MiuixIcons.Edit) },
                    onClick = { editField = TranslateEditField.SCREEN_OCR_URL },
                )
            }
        }
    }

    SettingsGroup(
        title = "离线翻译模型",
        hint = if (offlineSupported) {
            "端侧使用 Mozilla Firefox 本地模型（支持 ${TranslateLanguage.offlinePartners.size} 种语言与英文双向直译，非英语语种间自动经英文中转），下载后可完全断网使用。"
        } else {
            "当前设备 CPU 架构不支持离线翻译引擎（仅支持 arm64-v8a / x86_64），请切换为在线翻译。"
        },
    ) {
        val selectedSource = TranslateLanguage.sourceOf(state.translateSourceLang)
        val selectedTarget = TranslateLanguage.targetOf(state.translateTargetLang)
        val requiredSpecs = remember(modelRevision, selectedSource, selectedTarget) {
            TranslateModelCatalog.specsFor(
                TranslateHelper.requiredOfflineDirections(selectedSource, selectedTarget),
            )
        }
        val missingForCurrent = remember(modelRevision, requiredSpecs) {
            requiredSpecs.filterNot { TranslateModelCatalog.isInstalled(context, it) }
        }
        var hasPrefixRows = false
        if (offlineSupported && missingForCurrent.isNotEmpty() && downloadingId == null) {
            val totalMb = TranslateModelCatalog.formatSizeMb(missingForCurrent.sumOf { it.totalBytes })
            val desc = if (selectedSource == TranslateLanguage.AUTO) {
                "补齐 ${selectedTarget.label}↔简体中文 所需的 ${missingForCurrent.size} 个包（$totalMb）"
            } else {
                "补齐 ${selectedSource.label}→${selectedTarget.label} 所需的 ${missingForCurrent.size} 个包（$totalMb）"
            }
            BasicComponent(
                title = "一键下载当前语对离线模型",
                summary = desc,
                startAction = { SettingIcon(MiuixIcons.Download) },
                onClick = {
                    TranslateModelDownloadManager.startDownloadBatch(context, missingForCurrent)
                },
            )
            hasPrefixRows = true
        }

        val visiblePartners = remember(modelRevision, showAllOfflineLanguages, selectedSource, selectedTarget) {
            TranslateLanguage.offlinePartners.filter { lang ->
                if (showAllOfflineLanguages) return@filter true
                lang.popular ||
                    lang == selectedSource ||
                    lang == selectedTarget ||
                    TranslateModelCatalog.partnerSpecs(lang).any { TranslateModelCatalog.isInstalled(context, it) }
            }
        }

        visiblePartners.forEachIndexed { index, lang ->
            if (index > 0 || hasPrefixRows) GroupDivider()
            val pair = remember(lang) { TranslateModelCatalog.partnerSpecs(lang) }
            val installedCount = remember(modelRevision, pair) {
                pair.count { TranslateModelCatalog.isInstalled(context, it) }
            }
            val ready = pair.isNotEmpty() && installedCount == pair.size
            val partial = installedCount in 1 until pair.size
            val isDownloadingThisLang = downloadingId != null && pair.any { it.id == downloadingId }
            val totalBytes = remember(pair) { pair.sumOf { it.totalBytes } }
            val sizeLabel = remember(totalBytes) { TranslateModelCatalog.formatSizeMb(totalBytes) }
            val installedSizeLabel = remember(modelRevision, pair) {
                TranslateModelCatalog.formatSizeMb(pair.sumOf { TranslateModelCatalog.installedBytes(context, it) })
            }
            val missingInPair = remember(modelRevision, pair) {
                pair.filterNot { TranslateModelCatalog.isInstalled(context, it) }
            }

            Column(modifier = Modifier.fillMaxWidth()) {
                BasicComponent(
                    title = "${lang.label} ↔ 英文",
                    summary = when {
                        !offlineSupported -> "$sizeLabel · 当前架构不支持"
                        isDownloadingThisLang -> downloadStatus.ifEmpty { "正在准备下载…" }
                        ready -> "$sizeLabel · 双向已就绪"
                        partial -> "已下载 $installedCount/${pair.size} 个单向包，点击补齐"
                        else -> "$sizeLabel · 点击下载双向模型"
                    },
                    startAction = {
                        SettingIcon(if (ready) MiuixIcons.Ok else MiuixIcons.Download)
                    },
                    endActions = {
                        if ((ready || partial) && !isDownloadingThisLang) {
                            IconButton(
                                onClick = {
                                    deleteTarget = DeletePartnerTarget(
                                        language = lang,
                                        specs = pair.filter { TranslateModelCatalog.isInstalled(context, it) },
                                        sizeLabel = installedSizeLabel,
                                    )
                                },
                            ) {
                                Icon(
                                    imageVector = MiuixIcons.Delete,
                                    contentDescription = "删除 ${lang.label} 离线模型",
                                    tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    },
                    onClick = {
                        if (!offlineSupported) {
                            onToast("当前设备不支持离线翻译模型")
                            return@BasicComponent
                        }
                        when {
                            isDownloadingThisLang -> TranslateModelDownloadManager.cancel()
                            ready -> deleteTarget = DeletePartnerTarget(
                                language = lang,
                                specs = pair,
                                sizeLabel = sizeLabel,
                            )
                            downloadingId != null -> onToast("正在下载另一个模型，请稍候")
                            else -> TranslateModelDownloadManager.startDownloadBatch(context, missingInPair)
                        }
                    },
                )
                if (isDownloadingThisLang) {
                    LinearProgressIndicator(
                        progress = downloadProgress,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                    )
                }
            }
        }

        val totalPartners = TranslateLanguage.offlinePartners.size
        if (totalPartners > visiblePartners.size || showAllOfflineLanguages) {
            GroupDivider()
            BasicComponent(
                title = if (showAllOfflineLanguages) "收起非常用语言" else "展开全部 $totalPartners 种离线语言",
                summary = if (showAllOfflineLanguages) {
                    "仅显示常用语种与已下载语种"
                } else {
                    "还有 ${totalPartners - visiblePartners.size} 种欧洲/亚洲/中东小语种可按需下载"
                },
                startAction = { SettingIcon(MiuixIcons.Translate) },
                onClick = { showAllOfflineLanguages = !showAllOfflineLanguages },
            )
        }
    }

    editField?.let { field ->
        val initial = when (field) {
            TranslateEditField.API_KEY -> state.translateOnlineApiKey
            TranslateEditField.BASE_URL -> state.translateOnlineUrl
            TranslateEditField.MODEL -> state.translateOnlineModel
            TranslateEditField.ITS_APP_ID -> state.translateItsAppId
            TranslateEditField.ITS_SECRET -> state.translateItsSecret
            TranslateEditField.SCREEN_OCR_URL -> state.screenOcrCloudUrl
        }
        var draft by remember(field, initial) { mutableStateOf(initial) }
        CenteredDialog(
            show = true,
            title = field.title,
            summary = field.summary,
            onDismissRequest = { editField = null },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                TextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = field.hint,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Text(
                        text = "取消",
                        color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                        style = MiuixTheme.textStyles.button,
                        modifier = Modifier
                            .clickable { editField = null }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "保存",
                        color = MiuixTheme.colorScheme.primary,
                        style = MiuixTheme.textStyles.button,
                        modifier = Modifier
                            .clickable {
                                val trimmed = draft.trim()
                                when (field) {
                                    TranslateEditField.API_KEY -> model.setTranslateOnlineApiKey(trimmed)
                                    TranslateEditField.BASE_URL -> model.setTranslateOnlineUrl(trimmed)
                                    TranslateEditField.MODEL -> model.setTranslateOnlineModel(trimmed)
                                    TranslateEditField.ITS_APP_ID -> model.setTranslateItsAppId(trimmed)
                                    TranslateEditField.ITS_SECRET -> model.setTranslateItsSecret(trimmed)
                                    TranslateEditField.SCREEN_OCR_URL -> model.setScreenOcrCloudUrl(trimmed)
                                }
                                lastTestResult = null
                                editField = null
                            }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }

    deleteTarget?.let { target ->
        ConfirmDialog(
            title = "删除「${target.language.label} ↔ 英文」",
            summary = "会移除本机已下载的 ${target.sizeLabel} 离线翻译模型文件，之后可随时重新下载。",
            confirm = "删除",
            onDismiss = { deleteTarget = null },
            onConfirm = {
                target.specs.forEach { TranslateModelCatalog.deleteModel(context, it) }
                deleteTarget = null
                TranslateModelDownloadManager.notifyModelDeleted()
            },
        )
    }
}

private enum class TranslateEditField(
    val title: String,
    val summary: String,
    val hint: String,
) {
    API_KEY(
        title = "API 密钥",
        summary = "仅保存在本机设置中，用于在线翻译接口鉴权",
        hint = "sk-...",
    ),
    BASE_URL(
        title = "接口地址 (Base URL)",
        summary = "OpenAI 兼容接口根地址，到 /v1 为止",
        hint = "https://api.openai.com/v1",
    ),
    MODEL(
        title = "模型名称 (Model)",
        summary = "服务商要求的模型标识",
        hint = "gpt-4o-mini",
    ),
    ITS_APP_ID(
        title = "讯飞 APPID",
        summary = "讯飞开放平台机器翻译应用的 APPID",
        hint = "APPID",
    ),
    ITS_SECRET(
        title = "讯飞 APISecret",
        summary = "讯飞开放平台机器翻译应用的 APISecret",
        hint = "APISecret",
    ),
    SCREEN_OCR_URL(
        title = "云端 OCR 接口地址",
        summary = "自建 OCR 服务根地址（提供 POST /ocr）",
        hint = "http://127.0.0.1:8091",
    ),
}

private fun maskSecret(value: String, required: Boolean): String {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) {
        return if (required) "未填写，点击输入" else "未填写（无需鉴权的本地接口可留空）"
    }
    if (trimmed.length <= 8) return "已填写（${trimmed.length} 位）"
    return "${trimmed.take(4)}••••${trimmed.takeLast(4)}"
}
