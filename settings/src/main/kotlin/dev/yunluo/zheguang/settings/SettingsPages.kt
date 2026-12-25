// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import dev.yunluo.zheguang.core.KeyboardLook
import dev.yunluo.zheguang.core.KeyboardFonts
import dev.yunluo.zheguang.settings.sync.SyncController
import dev.yunluo.zheguang.settings.update.UpdateChannel
import dev.yunluo.zheguang.settings.update.UpdateState
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Background
import top.yukonga.miuix.kmp.icon.extended.Download
import top.yukonga.miuix.kmp.icon.extended.Edit
import top.yukonga.miuix.kmp.icon.extended.File
import top.yukonga.miuix.kmp.icon.extended.Image
import top.yukonga.miuix.kmp.icon.extended.Info
import top.yukonga.miuix.kmp.icon.extended.Layers
import top.yukonga.miuix.kmp.icon.extended.Notes
import top.yukonga.miuix.kmp.icon.extended.Phone
import top.yukonga.miuix.kmp.icon.extended.Photos
import top.yukonga.miuix.kmp.icon.extended.Theme
import top.yukonga.miuix.kmp.icon.extended.Translate
import top.yukonga.miuix.kmp.shader.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.icon.extended.Tune
import dev.yunluo.zheguang.core.CursorMoveMode
import top.yukonga.miuix.kmp.icon.extended.VolumeUp
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SliderPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 页面所属的首页分类：双栏左栏据此高亮。 */
private fun rootCategoryOf(page: SettingsPage?): SettingsPage? = when (page) {
    SettingsPage.KEYBOARD, SettingsPage.MULTILINGUAL, SettingsPage.PUNCTUATION,
    SettingsPage.BACKSPACE -> SettingsPage.KEYBOARD
    SettingsPage.FUZZY, SettingsPage.GRAMMAR_MODEL, SettingsPage.CORRECTION, SettingsPage.SENTENCE_GUESS,
    SettingsPage.QUICK_PHRASE,
    SettingsPage.HANDWRITING, SettingsPage.VOICE, SettingsPage.TRANSLATE -> SettingsPage.INPUT
    SettingsPage.DICTIONARY_USER, SettingsPage.DICTIONARY_DOWNLOAD,
    SettingsPage.DICTIONARY_SOGOU, SettingsPage.DICTIONARY_DETAIL,
    SettingsPage.DICTIONARY_BLOCKED -> SettingsPage.DICTIONARY
    else -> page
}

/** 设置首页：分类入口。[selected] 是右栏正在显示的页面，用来高亮它所属的分类。 */
@Composable
internal fun RootPage(
    model: SettingsModel,
    dictionary: DictionarySummary,
    version: String,
    updateState: UpdateState,
    updateChannel: UpdateChannel,
    onOpen: (SettingsPage) -> Unit,
    onLiquidGlassChange: (Boolean) -> Unit,
    onUpdateNoticeChange: (Boolean) -> Unit,
    onUpdateChannelChange: (UpdateChannel) -> Unit,
    onUpdateAction: () -> Unit,
    onExportLogs: () -> Unit,
    onShowLicenses: () -> Unit,
    selected: SettingsPage? = null,
) {
    val context = LocalContext.current
    val state = model.activeState()
    val syncState by SyncController.state.collectAsState()
    val tabActive = LocalTabActive.current
    val syncSummary = remember(context, syncState, tabActive) { SyncController.summary(context) }
    val category = rootCategoryOf(selected)
    val focusManager = LocalFocusManager.current
    var searchExpanded by remember { mutableStateOf(false) }
    // 点页面别处收起搜索并放掉光标：搜索框自己会把落在它身上的点击吃掉
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {
                    if (searchExpanded) {
                        searchExpanded = false
                        focusManager.clearFocus()
                    }
                },
            ),
    ) {
        SettingsSearchBar(
            expanded = searchExpanded,
            onExpandedChange = { searchExpanded = it },
            onOpen = onOpen,
        )
        SettingsGroup(title = "输入") {
            ArrowPreference(
                title = "键盘",
                summary = keyboardSummary(state),
                startAction = {
                    SettingIcon(ImageVector.vectorResource(dev.yunluo.zheguang.imeview.R.drawable.ic_tool_keyboard))
                },
                onClick = { onOpen(SettingsPage.KEYBOARD) },
                holdDownState = category == SettingsPage.KEYBOARD,
            )
            GroupDivider()
            ArrowPreference(
                title = "输入",
                summary = smartInputSummary(state),
                startAction = { SettingIcon(MiuixIcons.Tune) },
                onClick = { onOpen(SettingsPage.INPUT) },
                holdDownState = category == SettingsPage.INPUT,
            )
            GroupDivider()
            ArrowPreference(
                title = "词库",
                summary = dictionarySummary(dictionary),
                startAction = { SettingIcon(MiuixIcons.File) },
                onClick = { onOpen(SettingsPage.DICTIONARY) },
                holdDownState = category == SettingsPage.DICTIONARY,
            )
        }

        SettingsGroup(title = "个性化") {
            ArrowPreference(
                title = "音效与震动",
                summary = feedbackSummary(state),
                startAction = { SettingIcon(MiuixIcons.VolumeUp) },
                onClick = { onOpen(SettingsPage.FEEDBACK) },
                holdDownState = category == SettingsPage.FEEDBACK,
            )
            GroupDivider()
            val glassSupported = remember { isRuntimeShaderSupported() }
            GlassSwitchPreference(
                title = "液态玻璃",
                summary = if (glassSupported) null else "当前设备不支持",
                startAction = { SettingIcon(MiuixIcons.Theme) },
                checked = glassSupported && state.liquidGlassEnabled,
                onCheckedChange = onLiquidGlassChange,
                enabled = glassSupported,
            )
        }

        OtherSettingsGroup(
            version = version,
            updateState = updateState,
            channel = updateChannel,
            syncSummary = syncSummary,
            syncSelected = selected == SettingsPage.SYNC,
            updateNoticeEnabled = state.updateNoticeEnabled,
            onOpenSync = { onOpen(SettingsPage.SYNC) },
            onChannelChange = onUpdateChannelChange,
            onUpdateAction = onUpdateAction,
            onUpdateNoticeChange = onUpdateNoticeChange,
            onExportLogs = onExportLogs,
            onShowLicenses = onShowLicenses,
        )
    }
}

/** 移动光标入口的摘要：一句话说清这种方式怎么用。 */
internal fun cursorMoveSummary(mode: CursorMoveMode): String = when (mode) {
    CursorMoveMode.SPACE -> "长按空格后左右拖动"
    CursorMoveMode.SWIPE -> "在键盘上左右滑动"
    CursorMoveMode.TWO_FINGER -> "双指在键盘区左右滑动"
    CursorMoveMode.OFF -> "不用键盘移光标"
}

/** 分类页按卡片加载，屏幕外的分组滚到附近时再创建控件和读取摘要。 */
@Composable
internal fun CategoryList(
    page: SettingsPage,
    model: SettingsModel,
    scroll: LazyListState,
    top: Dp,
    bottom: Dp,
    imeShiftPx: () -> Int,
    onOpen: (SettingsPage) -> Unit,
) {
    val state = model.activeState()
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = scroll,
        contentPadding = PaddingValues(top = top),
    ) {
        when (page) {
            SettingsPage.INPUT -> inputGroups(model, state, onOpen)
            SettingsPage.KEYBOARD -> keyboardGroups(model, state, onOpen)
            else -> error("Unsupported settings category $page")
        }
        item { Spacer(Modifier.height(bottom).imeShiftExtra(imeShiftPx)) }
    }
}

private fun LazyListScope.group(
    title: String,
    hint: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    item { SettingsGroup(title, hint, content) }
}

/** 智能输入、快捷短语、手写与语音、联想与剪贴板。 */
private fun LazyListScope.inputGroups(
    model: SettingsModel,
    state: SettingsUiState,
    onOpen: (SettingsPage) -> Unit,
) {
    group(title = "智能输入") {
        val context = LocalContext.current
        val grammarDownloadState by GrammarModelDownloadManager.state.collectAsState()
        val grammarText by produceState(
            initialValue = "",
            context,
            state.grammarModel,
            grammarDownloadState.revision,
        ) {
            value = withContext(Dispatchers.IO) { grammarModelSummary(context, state) }
        }
        val guessDownloadState by GuessModelDownloadManager.state.collectAsState()
        val guessText by produceState(
            initialValue = "",
            context,
            state.sentenceGuessEnabled,
            guessDownloadState.revision,
        ) {
            value = withContext(Dispatchers.IO) { sentenceGuessSummary(context, state) }
        }
        ArrowPreference(
            title = "智能纠错",
            summary = correctionSummary(state),
            startAction = { SettingIcon(MiuixIcons.Tune) },
            onClick = { onOpen(SettingsPage.CORRECTION) },
        )
        GroupDivider()
        ArrowPreference(
            title = "智能预测",
            summary = guessText.ifEmpty { null },
            startAction = { SettingIcon(BrainOutlineIcon) },
            onClick = { onOpen(SettingsPage.SENTENCE_GUESS) },
        )
        GroupDivider()
        ArrowPreference(
            title = "模糊音",
            summary = fuzzyPinyinSummary(state),
            startAction = { SettingIcon(MiuixIcons.Tune) },
            onClick = { onOpen(SettingsPage.FUZZY) },
        )
        GroupDivider()
        ArrowPreference(
            title = "语言模型",
            summary = grammarText.ifEmpty { null },
            startAction = { SettingIcon(MiuixIcons.Download) },
            onClick = { onOpen(SettingsPage.GRAMMAR_MODEL) },
        )
        GroupDivider()
        GlassSwitchPreference(
            title = "Emoji 候选",
            summary = "在候选词中显示适合的 emoji",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.emojiSpellEnabled,
            onCheckedChange = model::setEmojiSpellEnabled,
        )
        GroupDivider()
        GlassSwitchPreference(
            title = "简拼输入",
            summary = "允许只输入声母匹配词组，全拼默认开启、双拼默认关闭",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.activePinyinAbbrevEnabled,
            onCheckedChange = model::setActivePinyinAbbrevEnabled,
        )
        GroupDivider()
        GlassSwitchPreference(
            title = "中英混输",
            summary = "拼音里直接出英文单词",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.mixedInputEnabled,
            onCheckedChange = model::setMixedInputEnabled,
        )
        GroupDivider()
        GlassSwitchPreference(
            title = "中英数字自动空格",
            summary = "中文模式下在中英文或数字之间自动插入半角空格，按退格可撤回",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.panguAutoSpaceEnabled,
            onCheckedChange = model::setPanguAutoSpaceEnabled,
        )
        GroupDivider()
        GlassSwitchPreference(
            title = "生僻字候选",
            summary = "候选最后补上这个音节的生僻字",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.rareCharsEnabled,
            onCheckedChange = model::setRareCharsEnabled,
        )
        GroupDivider()
        GlassSwitchPreference(
            title = "算式计算",
            summary = "数字页打算式，候选栏直接出结果",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.formulaCalcEnabled,
            onCheckedChange = model::setFormulaCalcEnabled,
        )
        GroupDivider()
        GlassSwitchPreference(
            title = "邮箱后缀补全",
            summary = "检测到「@」时自动给出常用邮箱后缀",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.emailSuffixEnabled,
            onCheckedChange = model::setEmailSuffixEnabled,
        )
    }

    group(title = "快捷输入") {
        ArrowPreference(
            title = "快捷短语",
            summary = quickPhraseSummary(state.quickPhrases),
            startAction = { SettingIcon(MiuixIcons.Notes) },
            onClick = { onOpen(SettingsPage.QUICK_PHRASE) },
        )
    }

    group(title = "手写与语音") {
        val context = LocalContext.current
        // 语音与翻译摘要需要检查本地模型文件与原生库，放到 IO 线程并按相关字段缓存，避免本页切开关时卡主线程
        val voiceText by produceState(
            initialValue = "",
            context,
            state.voiceEngineMode,
            state.voiceOnlineProvider,
            state.voiceOnlineUrl,
            state.voiceOnlineApiKey,
            state.voiceOnlineModel,
            state.voiceOnlineFormat,
            state.voiceOnlineJsonBody,
            state.voiceOnlineVerifiedSig,
            state.voiceSpaceLongPress,
        ) {
            value = withContext(Dispatchers.IO) { voiceSummary(context, state) }
        }
        val translateText by produceState(
            initialValue = "",
            context,
            state.translateEngineMode,
            state.translateOnlineProvider,
        ) {
            value = withContext(Dispatchers.IO) { translateSummary(context, state) }
        }
        ArrowPreference(
            title = "手写",
            summary = handwritingSummary(state),
            startAction = { SettingIcon(MiuixIcons.Edit) },
            onClick = { onOpen(SettingsPage.HANDWRITING) },
        )
        GroupDivider()
        ArrowPreference(
            title = "语音输入",
            summary = voiceText.ifEmpty { null },
            startAction = { SettingIcon(MiuixIcons.VolumeUp) },
            onClick = { onOpen(SettingsPage.VOICE) },
        )
        GroupDivider()
        ArrowPreference(
            title = "即时翻译",
            summary = translateText.ifEmpty { null },
            startAction = { SettingIcon(MiuixIcons.Translate) },
            onClick = { onOpen(SettingsPage.TRANSLATE) },
        )
    }

    group(title = "联想") {
        GlassSwitchPreference(
            title = "中文联想",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.chinesePredictionEnabled,
            onCheckedChange = model::setChinesePredictionEnabled,
        )
        GroupDivider()
        GlassSwitchPreference(
            title = "英文联想",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.englishPredictionEnabled,
            onCheckedChange = model::setEnglishPredictionEnabled,
        )
        GroupDivider()
        GlassSwitchPreference(
            title = "空格选择联想词",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.predictionSpaceEnabled,
            onCheckedChange = model::setPredictionSpaceEnabled,
        )
    }

    group(title = "剪贴板") {
        val limits = ZgSettings.CLIPBOARD_HISTORY_LIMIT_OPTIONS
        val selected = limits.indexOf(state.clipboardHistoryLimit).coerceAtLeast(0)
        OverlayDropdownPreference(
            items = limits.map { "$it 条" },
            selectedIndex = selected,
            title = "历史保留条数",
            summary = "${limits[selected]} 条",
            startAction = { SettingIcon(MiuixIcons.Notes) },
            onSelectedIndexChange = { index -> limits.getOrNull(index)?.let(model::setClipboardHistoryLimit) },
        )
    }
}

/** 键盘：语言、布局与方案、按键、标点与实体键盘。 */
private fun LazyListScope.keyboardGroups(
    model: SettingsModel,
    state: SettingsUiState,
    onOpen: (SettingsPage) -> Unit,
) {
    group(title = "语言") {
        ArrowPreference(
            title = "多语言",
            summary = LanguageOptions.summary(state.enabledLanguages),
            startAction = { SettingIcon(MiuixIcons.Translate) },
            onClick = { onOpen(SettingsPage.MULTILINGUAL) },
        )
    }

    group(title = "输入方式", hint = "左右滑动切换键盘") {
        InputLayoutPicker(
            selectedIndex = selectedLayoutIndex(state.inputLayout),
            state = state,
            modifier = Modifier.padding(top = 4.dp),
            onSelected = model::applyLayoutChoice,
        )
        // 双拼只在 26 键拼音上有意义
        if (state.inputLayout == ZgSettingsKeys.LAYOUT_QWERTY) {
            GroupDivider()
            OverlayDropdownPreference(
                items = InputModeOptions.schemes,
                selectedIndex = InputModeOptions.schemeIndex(state.doublePinyin),
                title = "双拼方案",
                summary = InputModeOptions.schemeLabel(state.doublePinyin),
                startAction = { SettingIcon(MiuixIcons.Tune) },
                onSelectedIndexChange = { index ->
                    model.setDoublePinyin(InputModeOptions.schemeAt(index))
                    if (index != 0) model.setInputLayout("qwerty")
                },
            )
        }
    }

    group(title = "按键") {
        OverlayDropdownPreference(
            items = CursorMoveMode.options.map { it.label },
            selectedIndex = CursorMoveMode.indexOf(state.cursorMoveMode),
            title = "移动光标",
            summary = cursorMoveSummary(state.cursorMoveMode),
            startAction = { SettingIcon(MiuixIcons.Tune) },
            onSelectedIndexChange = { index -> model.setCursorMoveMode(CursorMoveMode.at(index)) },
        )
        GroupDivider()
        GlassSwitchPreference(
            title = "长按空格语音输入",
            summary = "按住任意键盘空格说话（开启后移动光标自动切换为键盘滑动，两者互斥）",
            startAction = { SettingIcon(MiuixIcons.VolumeUp) },
            checked = state.voiceSpaceLongPress,
            onCheckedChange = model::setVoiceSpaceLongPress,
        )
        GroupDivider()
        ArrowPreference(
            title = "退格",
            summary = backspaceSummary(state),
            startAction = { SettingIcon(MiuixIcons.Tune) },
            onClick = { onOpen(SettingsPage.BACKSPACE) },
        )
        // 分词键只在 26 键上有位置可换
        if (state.inputLayout == ZgSettingsKeys.LAYOUT_QWERTY) {
            GroupDivider()
            GlassSwitchPreference(
                title = "Shift 键分词",
                summary = "组字时把 Shift 换成「分词」；关掉后改成在 Shift 上滑动分词",
                startAction = { SettingIcon(MiuixIcons.Tune) },
                checked = state.shiftSeparatorEnabled,
                onCheckedChange = model::setShiftSeparatorEnabled,
            )
        }
        GroupDivider()
        GlassSwitchPreference(
            title = "首字母大写",
            summary = "英文输入句首时自动大写首字母",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.englishAutoCapitalize,
            onCheckedChange = model::setEnglishAutoCapitalize,
        )
    }

    group(title = "标点") {
        ArrowPreference(
            title = "快捷标点",
            summary = punctuationSummary(state),
            startAction = { SettingIcon(MiuixIcons.Tune) },
            onClick = { onOpen(SettingsPage.PUNCTUATION) },
        )
    }

    group(title = "实体键盘") {
        GlassSwitchPreference(
            title = "只显示候选栏",
            summary = "接上实体键盘时收起屏幕键盘，只留一条桌面式候选栏",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.hardwareKeyboardBarEnabled,
            onCheckedChange = model::setHardwareKeyboardBarEnabled,
        )
        GroupDivider()
        GlassSwitchPreference(
            title = "候选栏跟随光标",
            summary = "候选栏浮在正在输入的文字旁边，不占应用底部空间",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.hardwareKeyboardBarFloating,
            onCheckedChange = model::setHardwareKeyboardBarFloating,
            enabled = state.hardwareKeyboardBarEnabled,
        )
    }

    group(title = "当前状态") {
        val detail = when {
            state.inputLanguage == ZgSettings.LANGUAGE_JAPANESE -> "日语 · 全键罗马音"
            state.inputLanguage == ZgSettings.LANGUAGE_CANTONESE -> "粵語 · 粵拼全键"
            state.inputLayout in SHAPE_LAYOUTS -> "字形输入"
            state.inputLayout == ZgSettingsKeys.LAYOUT_HANDWRITING -> "手写识别"
            state.inputLayout == ZgSettingsKeys.LAYOUT_VOICE -> "语音键盘"
            state.inputLayout == ZgSettingsKeys.LAYOUT_NINE -> "九键拼音"
            state.doublePinyin == "none" -> "全拼"
            else -> "双拼 · ${InputModeOptions.schemeLabel(state.doublePinyin)}"
        }
        BasicComponent(
            title = "正在使用",
            summary = when (state.inputLanguage) {
                ZgSettings.LANGUAGE_JAPANESE -> "日语 · 全键罗马音"
                ZgSettings.LANGUAGE_CANTONESE -> "粵語 · 粵拼全键"
                else -> "${InputModeOptions.layoutLabel(state.inputLayout)} · $detail"
            },
            startAction = { SettingIcon(MiuixIcons.Info) },
        )
    }
}

/** 按键音效与震动。 */
@Composable
internal fun FeedbackPage(model: SettingsModel) {
    val state = model.state
    SettingsGroup(title = "音效") {
        GlassSwitchPreference(
            title = "按键音效",
            startAction = { SettingIcon(MiuixIcons.VolumeUp) },
            checked = state.soundEnabled,
            onCheckedChange = model::setSoundEnabled,
        )
    }

    SettingsGroup(title = "震动") {
        GlassSwitchPreference(
            title = "震动反馈",
            startAction = { SettingIcon(MiuixIcons.Phone) },
            checked = state.hapticEnabled,
            onCheckedChange = model::setHapticEnabled,
        )
        GroupDivider()
        GlassSwitchPreference(
            title = "跟随系统震动强度",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.hapticFollowSystem,
            onCheckedChange = model::setHapticFollowSystem,
            enabled = state.hapticEnabled,
        )
        GroupDivider()
        CommitOnReleaseSlider(
            title = "震动强度",
            value = state.hapticStrength,
            onCommit = model::setHapticStrength,
            startAction = { SettingIcon(MiuixIcons.Tune) },
            valueText = { v -> if (state.hapticFollowSystem) "系统" else "${(v * 100).toInt()}%" },
            valueRange = 0f..1f,
            enabled = state.hapticEnabled && !state.hapticFollowSystem,
        )
    }
}

/** 版本与开源许可见 [OtherSettingsGroup]。 */
