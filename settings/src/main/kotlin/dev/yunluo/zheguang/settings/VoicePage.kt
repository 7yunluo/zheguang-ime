package dev.yunluo.zheguang.settings

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.yunluo.zheguang.core.OnlineAsrModelTemplates
import dev.yunluo.zheguang.core.OnlineAsrPreset
import dev.yunluo.zheguang.core.OnlineAsrRequestFormat
import dev.yunluo.zheguang.core.SpeechPunctuationMode
import dev.yunluo.zheguang.core.VoiceCorrectionRules
import dev.yunluo.zheguang.core.VoicePolishPreset
import dev.yunluo.zheguang.core.VoicePolishProvider
import dev.yunluo.zheguang.speech.OnlineAsrClient
import dev.yunluo.zheguang.speech.OnlineAsrConfig
import dev.yunluo.zheguang.speech.SpeechEngineMode
import dev.yunluo.zheguang.speech.SpeechModelCatalog
import dev.yunluo.zheguang.speech.SpeechModelDownloadManager
import dev.yunluo.zheguang.speech.SpeechModelSpec
import dev.yunluo.zheguang.speech.VoiceContactsReader
import dev.yunluo.zheguang.speech.VoicePolishClient
import dev.yunluo.zheguang.speech.VoicePolishConfig
import android.os.Handler
import android.os.Looper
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
import top.yukonga.miuix.kmp.icon.extended.Tune
import top.yukonga.miuix.kmp.icon.extended.VolumeUp
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal fun voiceSummary(context: Context, state: SettingsUiState): String {
    val mode = SpeechEngineMode.of(state.voiceEngineMode)
    val modelTag = if (mode == SpeechEngineMode.ONLINE_API) {
        val preset = OnlineAsrPreset.of(state.voiceOnlineProvider)
        if (ZgSettings.isVoiceOnlineConfigured(context)) {
            "在线 API（${preset.label}）"
        } else {
            "在线 API（未配置）"
        }
    } else {
        val runnable = SpeechModelCatalog.resolveRunnableMode(context, mode)
        if (runnable != null) runnable.label else "未下载模型"
    }
    val spaceTag = if (state.voiceSpaceLongPress) " · 长按空格说话" else ""
    val polishTag = if (state.voicePolishEnabled) " · AI 润色" else ""
    return "$modelTag$spaceTag$polishTag"
}

@Composable
internal fun VoicePage(
    model: SettingsModel,
    onToast: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = model.state

    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var hasContactsPermission by remember {
        mutableStateOf(VoiceContactsReader.hasPermission(context))
    }
    var contactNameCount by remember { mutableIntStateOf(0) }
    LaunchedEffect(hasContactsPermission) {
        contactNameCount = if (hasContactsPermission) {
            withContext(Dispatchers.IO) { VoiceContactsReader.readContactNames(context).size }
        } else {
            0
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasMicPermission = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO,
                ) == PackageManager.PERMISSION_GRANTED
                hasContactsPermission = VoiceContactsReader.hasPermission(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasMicPermission = granted
        if (!granted) onToast("需要麦克风权限才能语音输入")
    }
    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasContactsPermission = granted
        if (!granted) onToast("未授权通讯录权限，仅使用个人词库人名")
    }

    val downloadState by SpeechModelDownloadManager.state.collectAsState()
    val modelRevision = downloadState.revision
    val downloadingId = downloadState.downloadingId
    val downloadProgress = downloadState.progress
    val downloadStatus = downloadState.statusText
    LaunchedEffect(downloadState.messageSeq) {
        val msg = downloadState.message
        if (!msg.isNullOrEmpty()) {
            onToast(msg)
            SpeechModelDownloadManager.clearMessage(downloadState.messageSeq)
        }
    }
    var deleteTarget by remember { mutableStateOf<SpeechModelSpec?>(null) }
    var showRulesDialog by remember { mutableStateOf(false) }
    var showOnlineAdvanced by remember { mutableStateOf(false) }
    var testingConnection by remember { mutableStateOf(false) }
    var lastTestMessage by remember { mutableStateOf<String?>(null) }
    var lastTestError by remember { mutableStateOf<String?>(null) }
    var onlineEditField by remember { mutableStateOf<OnlineEditField?>(null) }
    var polishEditField by remember { mutableStateOf<PolishEditField?>(null) }
    var testingPolish by remember { mutableStateOf(false) }
    var lastPolishTestMessage by remember { mutableStateOf<String?>(null) }

    val selectedMode = SpeechEngineMode.of(state.voiceEngineMode)
    val isOnlineMode = selectedMode == SpeechEngineMode.ONLINE_API
    val offlineMode = SpeechEngineMode.of(state.voiceOfflineEngineMode)

    SettingsGroup(title = "交互入口") {
        GlassSwitchPreference(
            title = "长按空格语音输入",
            summary = "在任意键盘长按空格说话，松手出字（与长按空格移光标互斥）",
            startAction = { SettingIcon(MiuixIcons.VolumeUp) },
            checked = state.voiceSpaceLongPress,
            onCheckedChange = model::setVoiceSpaceLongPress,
        )
        GroupDivider()
        BasicComponent(
            title = "麦克风权限",
            summary = if (hasMicPermission) "已授权" else "未授权，点击申请录音权限",
            startAction = { SettingIcon(MiuixIcons.Info) },
            onClick = {
                if (!hasMicPermission) {
                    permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            },
        )
        GroupDivider()
        BasicComponent(
            title = "联系人名字优先",
            summary = if (hasContactsPermission) {
                if (contactNameCount > 0) "已读取 $contactNameCount 位联系人（优先用于语音纠错与热词）" else "已授权（暂无可用中文联系人名字）"
            } else {
                "未授权，点击读取通讯录并优先识别联系人名字"
            },
            startAction = { SettingIcon(MiuixIcons.Info) },
            onClick = {
                if (!hasContactsPermission) {
                    contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                }
            },
        )
        GroupDivider()
        val ruleCount = remember(state.voiceCorrectionRules) {
            VoiceCorrectionRules.parse(state.voiceCorrectionRules).size
        }
        ArrowPreference(
            title = "自定义纠错词表",
            summary = if (ruleCount > 0) "已配置 $ruleCount 条替换规则" else "填写「错词 -> 正词」，优先替换人名/专有词",
            startAction = { SettingIcon(MiuixIcons.Edit) },
            onClick = { showRulesDialog = true },
        )
        GroupDivider()
        val punctModes = SpeechPunctuationMode.entries
        val selectedPunctMode = SpeechPunctuationMode.fromKey(state.voicePunctuationMode)
        OverlayDropdownPreference(
            items = punctModes.map { it.label },
            selectedIndex = punctModes.indexOf(selectedPunctMode).coerceAtLeast(0),
            title = "语音标点",
            summary = selectedPunctMode.summary,
            startAction = { SettingIcon(MiuixIcons.Tune) },
            onSelectedIndexChange = { idx ->
                model.setVoicePunctuationMode(punctModes[idx].key)
            },
        )
    }

    SettingsGroup(title = "识别模式") {
        SegmentedPills(
            options = listOf("离线识别", "在线识别"),
            selectedIndex = if (isOnlineMode) 1 else 0,
            onSelect = { index ->
                if (index == 1) {
                    model.setVoiceEngineMode(SpeechEngineMode.ONLINE_API.code)
                } else {
                    model.setVoiceEngineMode(offlineMode.code)
                }
            },
            fill = true,
            onCard = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }

    if (isOnlineMode) {
        val onlinePreset = OnlineAsrPreset.of(state.voiceOnlineProvider)
        val onlineFormat = OnlineAsrRequestFormat.of(state.voiceOnlineFormat)
        val onlineConfig = remember(
            state.voiceOnlineProvider,
            state.voiceOnlineUrl,
            state.voiceOnlineApiKey,
            state.voiceOnlineModel,
            state.voiceOnlineFormat,
            state.voiceOnlineJsonBody,
            state.voiceOnlineResponsePath,
            state.voiceOnlinePrompt,
        ) {
            OnlineAsrConfig(
                providerId = state.voiceOnlineProvider,
                url = state.voiceOnlineUrl,
                apiKey = state.voiceOnlineApiKey,
                model = state.voiceOnlineModel,
                format = onlineFormat,
                jsonBodyTemplate = state.voiceOnlineJsonBody,
                responsePath = state.voiceOnlineResponsePath,
                prompt = state.voiceOnlinePrompt,
            )
        }
        val currentSig = remember(onlineConfig) { onlineConfig.signature() }
        val isOnlineVerified = onlineConfig.isConfigured() && state.voiceOnlineVerifiedSig == currentSig
        val matchedTemplate = remember(state.voiceOnlineModel, state.voiceOnlineUrl) {
            OnlineAsrModelTemplates.match(state.voiceOnlineModel, state.voiceOnlineUrl)
        }
        val hasTemplateMismatch = matchedTemplate != null && matchedTemplate.isClearlyMismatched(
            currentFormat = onlineFormat,
            currentJsonBody = state.voiceOnlineJsonBody,
            currentResponsePath = state.voiceOnlineResponsePath,
        )

        SettingsGroup(title = "在线语音 API") {
            val presets = OnlineAsrPreset.entries
            OverlayDropdownPreference(
                items = presets.map { it.label },
                selectedIndex = presets.indexOf(onlinePreset).coerceAtLeast(0),
                title = "服务商预设",
                summary = onlinePreset.label,
                startAction = { SettingIcon(MiuixIcons.Tune) },
                onSelectedIndexChange = { idx ->
                    lastTestError = null
                    lastTestMessage = null
                    model.selectVoiceOnlinePreset(presets[idx])
                },
            )
            GroupDivider()
            ArrowPreference(
                title = "API Key",
                summary = maskApiKey(state.voiceOnlineApiKey, onlinePreset.requiresApiKey),
                startAction = { SettingIcon(MiuixIcons.Edit) },
                onClick = { onlineEditField = OnlineEditField.API_KEY },
            )
            GroupDivider()
            BasicComponent(
                title = "检测连接",
                summary = when {
                    testingConnection -> "正在发送测试语音…"
                    isOnlineVerified -> lastTestMessage ?: "已通过检测，在线语音可用"
                    lastTestError != null -> "检测失败：$lastTestError"
                    onlineConfig.isConfigured() -> "点击发送示例语音验证接口与密钥（可选，配置完整即可直接使用）"
                    else -> "请先填写完整的接口地址、模型与 API Key"
                },
                startAction = { SettingIcon(MiuixIcons.Info) },
                onClick = {
                    if (testingConnection) return@BasicComponent
                    testingConnection = true
                    lastTestError = null
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            OnlineAsrClient.testConnection(onlineConfig)
                        }
                        testingConnection = false
                        if (result.success) {
                            lastTestMessage = result.message
                            lastTestError = null
                            model.setVoiceOnlineVerifiedSig(currentSig)
                            onToast(result.message)
                        } else {
                            lastTestMessage = null
                            lastTestError = result.message
                            if (state.voiceOnlineVerifiedSig == currentSig) {
                                model.setVoiceOnlineVerifiedSig("")
                            }
                            onToast("检测失败：${result.message}")
                        }
                    }
                },
            )
            if (hasTemplateMismatch) {
                GroupDivider()
                BasicComponent(
                    title = "套用推荐模板（${matchedTemplate.label}）",
                    summary = "当前请求格式、模板或解析路径与模型/接口不匹配，点击一键同步",
                    startAction = { SettingIcon(MiuixIcons.Tune) },
                    onClick = {
                        lastTestError = null
                        lastTestMessage = null
                        model.applyVoiceOnlineTemplateMatch(matchedTemplate)
                        onToast("已套用「${matchedTemplate.label}」模板")
                    },
                )
            }
            GroupDivider()
            GlassSwitchPreference(
                title = "展开接口高级参数",
                summary = "自定义请求地址、模型名称、请求格式、JSON 模板与解析路径",
                startAction = { SettingIcon(MiuixIcons.Tune) },
                checked = showOnlineAdvanced,
                onCheckedChange = { showOnlineAdvanced = it },
            )
            if (showOnlineAdvanced) {
                GroupDivider()
                ArrowPreference(
                    title = "请求地址 (URL)",
                    summary = state.voiceOnlineUrl.ifBlank { "未填写" },
                    startAction = { SettingIcon(MiuixIcons.Edit) },
                    onClick = { onlineEditField = OnlineEditField.URL },
                )
                GroupDivider()
                ArrowPreference(
                    title = "模型名称 (Model)",
                    summary = when {
                        state.voiceOnlineModel.isBlank() -> "未填写（保存后按型号自动匹配模板）"
                        matchedTemplate != null -> "${state.voiceOnlineModel} · ${matchedTemplate.label}"
                        else -> state.voiceOnlineModel
                    },
                    startAction = { SettingIcon(MiuixIcons.Edit) },
                    onClick = { onlineEditField = OnlineEditField.MODEL },
                )
                GroupDivider()
                val formats = OnlineAsrRequestFormat.entries
                OverlayDropdownPreference(
                    items = formats.map { it.label },
                    selectedIndex = formats.indexOf(onlineFormat).coerceAtLeast(0),
                    title = "请求格式",
                    summary = onlineFormat.label,
                    startAction = { SettingIcon(MiuixIcons.Tune) },
                    onSelectedIndexChange = { idx ->
                        lastTestError = null
                        lastTestMessage = null
                        model.setVoiceOnlineFormat(formats[idx].code)
                    },
                )
                if (onlineFormat == OnlineAsrRequestFormat.JSON) {
                    GroupDivider()
                    ArrowPreference(
                        title = "JSON 请求体模板",
                        summary = state.voiceOnlineJsonBody.ifBlank { "未填写" },
                        startAction = { SettingIcon(MiuixIcons.Edit) },
                        onClick = { onlineEditField = OnlineEditField.JSON_BODY },
                    )
                }
                GroupDivider()
                ArrowPreference(
                    title = "响应文本路径 (JSON Path)",
                    summary = state.voiceOnlineResponsePath.ifBlank { "留空则直接取整段响应" },
                    startAction = { SettingIcon(MiuixIcons.Edit) },
                    onClick = { onlineEditField = OnlineEditField.RESPONSE_PATH },
                )
                GroupDivider()
                ArrowPreference(
                    title = "识别提示词 (可选)",
                    summary = state.voiceOnlinePrompt.ifBlank { "可填写常用人名、术语或标点风格提示" },
                    startAction = { SettingIcon(MiuixIcons.Edit) },
                    onClick = { onlineEditField = OnlineEditField.PROMPT },
                )
            }
        }
    } else {
        val hasXasrStreaming = remember(modelRevision) {
            SpeechModelCatalog.isModelReady(context, SpeechModelCatalog.MODEL_XASR_STREAMING)
        }
        val hasOfflineModel = remember(modelRevision) {
            SpeechModelCatalog.isModelReady(context, SpeechModelCatalog.MODEL_XASR) ||
                SpeechModelCatalog.isModelReady(context, SpeechModelCatalog.MODEL_SENSEVOICE)
        }
        val hasDpdf = remember(modelRevision) {
            SpeechModelCatalog.isModelReady(context, SpeechModelCatalog.MODEL_DPDFNET2)
        }

        SettingsGroup(title = "离线语音模型", hint = "点击已下载的模型即可切换使用") {
            SpeechModelCatalog.all.forEachIndexed { index, spec ->
                if (index > 0) GroupDivider()
                val ready = remember(modelRevision) { SpeechModelCatalog.isModelReady(context, spec.id) }
                val isDownloading = downloadingId == spec.id
                val modelMode = modelEngineModeOf(spec.id)
                val isSelected = modelMode != null && ready && offlineMode == modelMode

                Column(modifier = Modifier.fillMaxWidth()) {
                    BasicComponent(
                        title = spec.name,
                        summary = when {
                            isDownloading -> downloadStatus.ifEmpty { "正在准备下载…" }
                            modelMode == null && ready -> "${spec.sizeLabel} · 已下载（降噪自动生效）"
                            isSelected -> "${spec.sizeLabel} · 当前使用"
                            ready -> "${spec.sizeLabel} · 已下载，点击切换使用"
                            else -> "${spec.sizeLabel} · ${spec.description}"
                        },
                        startAction = {
                            if (modelMode != null && ready) {
                                Box(
                                    modifier = Modifier.size(22.dp),
                                    contentAlignment = androidx.compose.ui.Alignment.Center,
                                ) {
                                    if (isSelected) {
                                        Icon(
                                            imageVector = MiuixIcons.Ok,
                                            contentDescription = "已选中",
                                            tint = MiuixTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                            } else {
                                SettingIcon(if (ready) MiuixIcons.Tune else MiuixIcons.Download)
                            }
                        },
                        endActions = {
                            if (ready && !isDownloading) {
                                IconButton(onClick = { deleteTarget = spec }) {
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
                                isDownloading -> {
                                    SpeechModelDownloadManager.cancel()
                                }
                                ready && modelMode != null -> {
                                    model.setVoiceEngineMode(modelMode.code)
                                }
                                ready -> {
                                    deleteTarget = spec
                                }
                                downloadingId != null -> {
                                    onToast("正在下载另一个模型，请稍候")
                                }
                                else -> {
                                    SpeechModelDownloadManager.startDownload(context, spec) {
                                        if (modelMode != null &&
                                            SpeechModelCatalog.resolveRunnableMode(context, offlineMode) == null
                                        ) {
                                            Handler(Looper.getMainLooper()).post {
                                                model.setVoiceEngineMode(modelMode.code)
                                            }
                                        }
                                    }
                                }
                            }
                        },
                    )
                    if (isDownloading) {
                        LinearProgressIndicator(
                            progress = downloadProgress,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                        )
                    }
                }
            }
        }

        SettingsGroup(title = "离线识别增强") {
            if (hasXasrStreaming && hasOfflineModel) {
                GlassSwitchPreference(
                    title = "双模型精校",
                    summary = "说话时 X-ASR 流式实时出字，停顿或松手后由离线模型二次精校定稿",
                    startAction = { SettingIcon(MiuixIcons.Tune) },
                    checked = offlineMode == SpeechEngineMode.TWO_PASS,
                    onCheckedChange = { enabled ->
                        model.setVoiceEngineMode(
                            if (enabled) SpeechEngineMode.TWO_PASS.code else SpeechEngineMode.XASR_STREAMING.code,
                        )
                    },
                )
                GroupDivider()
            }
            GlassSwitchPreference(
                title = "环境语音降噪",
                summary = if (hasDpdf) {
                    "识别与端点检测前先降噪（当前使用已下载的 DPDFNet 2）"
                } else {
                    "识别与端点检测前先滤除周围噪声（当前使用内置轻量 GTCRN）"
                },
                startAction = { SettingIcon(MiuixIcons.Tune) },
                checked = state.voiceDenoiseEnabled,
                onCheckedChange = model::setVoiceDenoiseEnabled,
            )
        }
    }

    val polishProvider = VoicePolishProvider.of(state.voicePolishProvider)
    val polishPreset = VoicePolishPreset.of(state.voicePolishPreset)
    val polishConfig = remember(
        state.voicePolishEnabled,
        polishProvider,
        state.voicePolishApiKey,
        state.voicePolishUrl,
        state.voicePolishModel,
        polishPreset,
        state.voicePolishCustomPrompt,
    ) {
        VoicePolishConfig(
            enabled = state.voicePolishEnabled,
            provider = polishProvider,
            apiKey = state.voicePolishApiKey,
            baseUrl = state.voicePolishUrl,
            model = state.voicePolishModel,
            preset = polishPreset,
            customPrompt = state.voicePolishCustomPrompt,
        )
    }

    SettingsGroup(
        title = "AI 语音润色",
        hint = "语音识别定稿后，用大模型去除口头禅、补全标点并纠正口误与改口；实时流式出字不受影响，断网或超时会自动保留本机识别结果。",
    ) {
        GlassSwitchPreference(
            title = "启用 AI 语音润色",
            summary = if (state.voicePolishEnabled) {
                "${polishProvider.label} · ${polishPreset.label}"
            } else {
                "关闭（仅使用本机纠错词表与语言模型）"
            },
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.voicePolishEnabled,
            onCheckedChange = model::setVoicePolishEnabled,
        )
        if (state.voicePolishEnabled) {
            GroupDivider()
            val polishProviders = VoicePolishProvider.entries
            OverlayDropdownPreference(
                items = polishProviders.map { it.label },
                selectedIndex = polishProviders.indexOf(polishProvider).coerceAtLeast(0),
                title = "润色服务商",
                summary = polishProvider.label,
                startAction = { SettingIcon(MiuixIcons.Tune) },
                onSelectedIndexChange = { idx ->
                    lastPolishTestMessage = null
                    model.selectVoicePolishProvider(polishProviders[idx])
                },
            )
            GroupDivider()
            ArrowPreference(
                title = "API 密钥",
                summary = maskApiKey(state.voicePolishApiKey, required = polishProvider.requiresApiKey),
                startAction = { SettingIcon(MiuixIcons.Edit) },
                onClick = { polishEditField = PolishEditField.API_KEY },
            )
            GroupDivider()
            ArrowPreference(
                title = "接口地址 (Base URL)",
                summary = state.voicePolishUrl.ifBlank { polishProvider.defaultUrl },
                startAction = { SettingIcon(MiuixIcons.Edit) },
                onClick = { polishEditField = PolishEditField.BASE_URL },
            )
            GroupDivider()
            ArrowPreference(
                title = "模型名称 (Model)",
                summary = state.voicePolishModel.ifBlank { polishProvider.defaultModel },
                startAction = { SettingIcon(MiuixIcons.Edit) },
                onClick = { polishEditField = PolishEditField.MODEL },
            )
            GroupDivider()
            val polishPresets = VoicePolishPreset.entries
            OverlayDropdownPreference(
                items = polishPresets.map { it.label },
                selectedIndex = polishPresets.indexOf(polishPreset).coerceAtLeast(0),
                title = "润色风格",
                summary = polishPreset.summary,
                startAction = { SettingIcon(MiuixIcons.Tune) },
                onSelectedIndexChange = { idx ->
                    lastPolishTestMessage = null
                    model.setVoicePolishPreset(polishPresets[idx].id)
                },
            )
            if (polishPreset == VoicePolishPreset.CUSTOM) {
                GroupDivider()
                val customPreview = state.voicePolishCustomPrompt.trim()
                ArrowPreference(
                    title = "自定义提示词",
                    summary = if (customPreview.isNotEmpty()) {
                        customPreview.lineSequence().first().take(40)
                    } else {
                        "未填写（将自动使用「精炼整理」提示词）"
                    },
                    startAction = { SettingIcon(MiuixIcons.Edit) },
                    onClick = { polishEditField = PolishEditField.CUSTOM_PROMPT },
                )
            }
            GroupDivider()
            BasicComponent(
                title = "测试润色接口",
                summary = when {
                    testingPolish -> "正在请求润色测试…"
                    lastPolishTestMessage != null -> lastPolishTestMessage
                    else -> "发送一段含口头禅的测试句，验证连接与模型响应"
                },
                startAction = { SettingIcon(MiuixIcons.Info) },
                onClick = {
                    if (testingPolish) return@BasicComponent
                    testingPolish = true
                    lastPolishTestMessage = null
                    scope.launch {
                        val res = withContext(Dispatchers.IO) {
                            VoicePolishClient.testConnection(polishConfig)
                        }
                        testingPolish = false
                        lastPolishTestMessage = res.message
                        onToast(res.message)
                    }
                },
            )
        }
    }


    if (showRulesDialog) {
        var draft by remember(state.voiceCorrectionRules) { mutableStateOf(state.voiceCorrectionRules) }
        CenteredDialog(
            show = true,
            title = "自定义语音纠错词表",
            summary = "每行一条，格式：错词 -> 正词（支持 ->、= 或空格分隔）",
            onDismissRequest = { showRulesDialog = false },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                TextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = "例如：章伟 -> 张伟",
                    useLabelAsPlaceholder = true,
                    singleLine = false,
                    minLines = 5,
                    maxLines = 10,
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
                            .clickable { showRulesDialog = false }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "保存",
                        color = MiuixTheme.colorScheme.primary,
                        style = MiuixTheme.textStyles.button,
                        modifier = Modifier
                            .clickable {
                                model.setVoiceCorrectionRules(draft)
                                showRulesDialog = false
                                onToast("已保存纠错词表")
                            }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }

    onlineEditField?.let { field ->
        val initial = when (field) {
            OnlineEditField.API_KEY -> state.voiceOnlineApiKey
            OnlineEditField.URL -> state.voiceOnlineUrl
            OnlineEditField.MODEL -> state.voiceOnlineModel
            OnlineEditField.JSON_BODY -> state.voiceOnlineJsonBody
            OnlineEditField.RESPONSE_PATH -> state.voiceOnlineResponsePath
            OnlineEditField.PROMPT -> state.voiceOnlinePrompt
        }
        var draft by remember(field, initial) { mutableStateOf(initial) }
        CenteredDialog(
            show = true,
            title = field.title,
            summary = field.summary,
            onDismissRequest = { onlineEditField = null },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                TextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = field.hint,
                    useLabelAsPlaceholder = true,
                    singleLine = !field.multiline,
                    minLines = if (field.multiline) 4 else 1,
                    maxLines = if (field.multiline) 8 else 2,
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
                            .clickable { onlineEditField = null }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "保存",
                        color = MiuixTheme.colorScheme.primary,
                        style = MiuixTheme.textStyles.button,
                        modifier = Modifier
                            .clickable {
                                val trimmed = if (field == OnlineEditField.JSON_BODY || field == OnlineEditField.PROMPT) {
                                    draft
                                } else {
                                    draft.trim()
                                }
                                when (field) {
                                    OnlineEditField.API_KEY -> model.setVoiceOnlineApiKey(trimmed)
                                    OnlineEditField.URL -> {
                                        val matched = model.setVoiceOnlineUrl(trimmed)
                                        if (matched != null) {
                                            onToast("已按接口自动匹配「${matched.label}」模板")
                                        }
                                    }
                                    OnlineEditField.MODEL -> {
                                        val matched = model.setVoiceOnlineModel(trimmed)
                                        if (matched != null) {
                                            onToast("已按模型自动匹配「${matched.label}」模板")
                                        }
                                    }
                                    OnlineEditField.JSON_BODY -> model.setVoiceOnlineJsonBody(trimmed)
                                    OnlineEditField.RESPONSE_PATH -> model.setVoiceOnlineResponsePath(trimmed)
                                    OnlineEditField.PROMPT -> model.setVoiceOnlinePrompt(trimmed)
                                }
                                if (field != OnlineEditField.PROMPT) {
                                    lastTestError = null
                                    lastTestMessage = null
                                }
                                onlineEditField = null
                            }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }

    deleteTarget?.let { spec ->
        ConfirmDialog(
            title = "删除「${spec.name}」",
            summary = "会移除本机已下载的 ${spec.sizeLabel} 模型文件，之后可随时重新下载。",
            confirm = "删除",
            onDismiss = { deleteTarget = null },
            onConfirm = {
                SpeechModelCatalog.deleteModel(context, spec.id)
                deleteTarget = null
                SpeechModelDownloadManager.notifyModelDeleted()
            },
        )
    }

    polishEditField?.let { field ->
        val initial = when (field) {
            PolishEditField.API_KEY -> state.voicePolishApiKey
            PolishEditField.BASE_URL -> state.voicePolishUrl.ifBlank { polishProvider.defaultUrl }
            PolishEditField.MODEL -> state.voicePolishModel.ifBlank { polishProvider.defaultModel }
            PolishEditField.CUSTOM_PROMPT -> state.voicePolishCustomPrompt
        }
        var draft by remember(field, initial) { mutableStateOf(initial) }
        CenteredDialog(
            show = true,
            title = field.title,
            summary = field.summary,
            onDismissRequest = { polishEditField = null },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                TextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = field.hint,
                    useLabelAsPlaceholder = true,
                    singleLine = !field.multiline,
                    minLines = if (field.multiline) 5 else 1,
                    maxLines = if (field.multiline) 10 else 2,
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
                            .clickable { polishEditField = null }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "保存",
                        color = MiuixTheme.colorScheme.primary,
                        style = MiuixTheme.textStyles.button,
                        modifier = Modifier
                            .clickable {
                                val value = if (field.multiline) draft else draft.trim()
                                when (field) {
                                    PolishEditField.API_KEY -> model.setVoicePolishApiKey(value)
                                    PolishEditField.BASE_URL -> model.setVoicePolishUrl(value)
                                    PolishEditField.MODEL -> model.setVoicePolishModel(value)
                                    PolishEditField.CUSTOM_PROMPT -> model.setVoicePolishCustomPrompt(value)
                                }
                                lastPolishTestMessage = null
                                polishEditField = null
                            }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

private enum class PolishEditField(
    val title: String,
    val summary: String,
    val hint: String,
    val multiline: Boolean = false,
) {
    API_KEY(
        title = "润色接口 API 密钥",
        summary = "仅保存在本机配置中，按服务商分开存储",
        hint = "sk-...",
    ),
    BASE_URL(
        title = "接口地址 (Base URL)",
        summary = "OpenAI 兼容接口根地址（自动拼接 /chat/completions，也可直接填完整地址）",
        hint = "https://api.openai.com/v1",
    ),
    MODEL(
        title = "模型名称 (Model)",
        summary = "服务端要求传递的模型 ID",
        hint = "gpt-4o-mini / deepseek-chat / qwen-flash",
    ),
    CUSTOM_PROMPT(
        title = "自定义润色提示词",
        summary = "作为 System Prompt 发送给大模型；待校对文本会包裹在 <asr_text> 标签中",
        hint = "例如：仅去除口吃和补标点，不要改写措辞，只输出最终文本。",
        multiline = true,
    ),
}

private enum class OnlineEditField(
    val title: String,
    val summary: String,
    val hint: String,
    val multiline: Boolean = false,
) {
    API_KEY(
        title = "API Key",
        summary = "仅保存在本机配置中，用于 Authorization: Bearer 请求头",
        hint = "sk-...",
    ),
    URL(
        title = "请求地址 (URL)",
        summary = "完整的 HTTP/HTTPS POST 接口地址",
        hint = "https://api.openai.com/v1/audio/transcriptions",
    ),
    MODEL(
        title = "模型名称 (Model)",
        summary = "服务端要求传递的模型标识，保存后将按型号自动匹配请求模板",
        hint = "gpt-4o-mini-transcribe / qwen-audio-3.0-asr-flash",
    ),
    JSON_BODY(
        title = "JSON 请求体模板",
        summary = "支持占位符：{{model}}、{{audio_base64}}、{{language}}、{{prompt}}",
        hint = """{"model":"{{model}}","audio":"{{audio_base64}}"}""",
        multiline = true,
    ),
    RESPONSE_PATH(
        title = "响应文本路径 (JSON Path)",
        summary = "从返回 JSON 中提取文字的路径，如 text 或 choices[0].message.content",
        hint = "text",
    ),
    PROMPT(
        title = "识别提示词 (可选)",
        summary = "传递给支持 prompt 参数的接口，辅助专有名词与标点",
        hint = "常用人名或术语",
        multiline = true,
    ),
}

private fun modelEngineModeOf(modelId: String): SpeechEngineMode? = when (modelId) {
    SpeechModelCatalog.MODEL_XASR_STREAMING -> SpeechEngineMode.XASR_STREAMING
    SpeechModelCatalog.MODEL_XASR -> SpeechEngineMode.XASR
    SpeechModelCatalog.MODEL_SENSEVOICE -> SpeechEngineMode.SENSEVOICE
    else -> null
}

private fun maskApiKey(key: String, required: Boolean): String {
    val trimmed = key.trim()
    if (trimmed.isEmpty()) {
        return if (required) "未填写，点击输入密钥" else "未填写（本地接口如无需鉴权可留空）"
    }
    if (trimmed.length <= 8) return "已填写（${trimmed.length} 位）"
    return "${trimmed.take(4)}••••${trimmed.takeLast(4)}"
}
