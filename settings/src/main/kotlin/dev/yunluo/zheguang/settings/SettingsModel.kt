// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import dev.yunluo.zheguang.core.AppearanceScope
import dev.yunluo.zheguang.core.CorrectionStrength
import dev.yunluo.zheguang.core.CursorMoveMode
import dev.yunluo.zheguang.core.EditRow
import dev.yunluo.zheguang.core.EditRowLayout
import dev.yunluo.zheguang.core.EditRowPreset
import dev.yunluo.zheguang.core.KeyAppearance
import dev.yunluo.zheguang.core.KeyboardBackgrounds
import dev.yunluo.zheguang.core.KeyboardFonts
import dev.yunluo.zheguang.core.KeyboardLayoutKind
import dev.yunluo.zheguang.core.KeyboardOrientation
import dev.yunluo.zheguang.core.KeyboardThemeMode
import dev.yunluo.zheguang.core.QuickPhrase
import dev.yunluo.zheguang.core.QuickPhrases
import dev.yunluo.zheguang.core.QuickPunctuation
import java.io.File
import kotlin.math.roundToInt

/** 设置页当前值。 */
@Immutable
internal data class SettingsUiState(
    val themeMode: String,
    val keyboardAlpha: Float,
    val keyCornerRadius: Float,
    val keyboardCornerRadius: Float,
    val keyGapDp: Float,
    val keyPreviewEnabled: Boolean,
    val keyboardColorSource: String,
    val keyboardSeedColor: Int,
    val soundEnabled: Boolean,
    val hapticEnabled: Boolean,
    val hapticFollowSystem: Boolean,
    val hapticStrength: Float,
    val keyHeightDp: Float,
    val inputLayout: String,
    val doublePinyin: String,
    val inputLanguage: String,
    val enabledLanguages: Set<String>,
    val languageSwitchMode: String,
    val languagePair: List<String>,
    val correctionEnabled: Boolean,
    val correctionStrength: CorrectionStrength,
    val correctionNeighborEnabled: Boolean,
    val correctionTranspositionEnabled: Boolean,
    val correctionExtraEnabled: Boolean,
    val correctionOmissionEnabled: Boolean,
    val fuzzyPinyinEnabled: Boolean,
    val fuzzyPinyinRules: Set<String>,
    val fullPinyinAbbrevEnabled: Boolean,
    val doublePinyinAbbrevEnabled: Boolean,
    val grammarModel: String,
    val sentenceGuessEnabled: Boolean,
    val emojiSpellEnabled: Boolean,
    val mixedInputEnabled: Boolean,
    val panguAutoSpaceEnabled: Boolean,
    val rareCharsEnabled: Boolean,
    val shiftSeparatorEnabled: Boolean,
    val englishAutoCapitalize: Boolean,
    val cursorMoveMode: CursorMoveMode,
    val voiceSpaceLongPress: Boolean,
    val voiceEngineMode: String,
    val voiceOfflineEngineMode: String,
    val voiceDenoiseEnabled: Boolean,
    val voicePunctuationMode: String,
    val voiceCorrectionRules: String,
    val voiceOnlineProvider: String,
    val voiceOnlineApiKey: String,
    val voiceOnlineUrl: String,
    val voiceOnlineModel: String,
    val voiceOnlineFormat: String,
    val voiceOnlineJsonBody: String,
    val voiceOnlineResponsePath: String,
    val voiceOnlinePrompt: String,
    val voiceOnlineVerifiedSig: String,
    val voicePolishEnabled: Boolean,
    val voicePolishProvider: String,
    val voicePolishApiKey: String,
    val voicePolishUrl: String,
    val voicePolishModel: String,
    val voicePolishPreset: String,
    val voicePolishCustomPrompt: String,
    val translateEngineMode: String,
    val translateFallbackOffline: Boolean,
    val translateSourceLang: String,
    val translateTargetLang: String,
    val translateOnlineProvider: String,
    val translateOnlineApiKey: String,
    val translateOnlineUrl: String,
    val translateOnlineModel: String,
    val translateItsAppId: String,
    val translateItsSecret: String,
    val screenOcrUseCloud: Boolean,
    val screenOcrProvider: String,
    val screenOcrCloudUrl: String,
    val formulaCalcEnabled: Boolean,
    val emailSuffixEnabled: Boolean,
    val backspaceRepeatIntervalMs: Int,
    val backspaceContinuousDelete: Boolean,
    val backspaceClearPreedit: Boolean,
    val backspaceFastDelete: Boolean,
    val quickClearInputEnabled: Boolean,
    val backspaceRecallCandidates: Boolean,
    val handwritingPauseMs: Int,
    val handwritingReadings: Boolean,
    val handwritingLivePreview: Boolean,
    val handwritingFullKeyboard: Boolean,
    val handwritingOverlapWrite: Boolean,
    val handwritingEngineMode: String,
    val keyboardHandwriting: Boolean,
    val chinesePredictionEnabled: Boolean,
    val englishPredictionEnabled: Boolean,
    val predictionSpaceEnabled: Boolean,
    val hardwareKeyboardBarEnabled: Boolean,
    val hardwareKeyboardBarFloating: Boolean,
    val learnUserInput: Boolean,
    val typingWordsEnabled: Boolean,
    val typingTodayEnabled: Boolean,
    val liquidGlassEnabled: Boolean,
    val toolBarTools: List<String>,
    val toolbarAppIcon: Boolean,
    val updateNoticeEnabled: Boolean,
    val clipboardHistoryLimit: Int,
    val typingAnalysisEnabled: Boolean,
    val quickPunctuation: Map<Char, String>,
    val quickPunctuationSwipe: QuickPunctuation.Swipe,
    val quickPunctuationFlickRatio: Float,
    val autoPairPunctuation: Boolean,
    val ninePunctuation: List<String>,
    val numpadSymbols: List<String>,
    val quickPhrases: List<QuickPhrase>,
    val quickPhraseTyping: Boolean,
    val editRowPreset: EditRowPreset,
    val editRowClassic: EditRowLayout,
    val editRowCompact: EditRowLayout,
    val editRowNine: EditRowLayout,
    val effectsEnabled: Boolean,
    val boardColorEffect: String,
    val boardEffectColorMode: String,
    val boardEffectColorPreset: String,
    val boardEffectCustomColors: List<Int>,
    val keyColorEffect: String,
    val keyEffectColorMode: String,
    val keyEffectColorPreset: String,
    val keyEffectCustomColors: List<Int>,
    val keyMotionEffect: String,
    val keyMotionIntensity: Float,
    val boardEffectScale: Float,
    val keyStickerEmojis: List<String>,
    val keyStickerImageNames: List<String>,
    val keyStickerScale: Float,
    val keyFillColor: Int,
    val keyFillAlpha: Float,
    val keyBorderColor: Int,
    val keyBorderAlpha: Float,
    val keyBorderWidthDp: Float,
    val keyShadowEnabled: Boolean,
    val keyAppearances: Map<String, KeyAppearance>,
    val keyBackgroundImages: KeyboardBackgrounds,
    val keyboardFontFamily: String,
    val keyboardFontFile: String,
    val keyboardFontScale: Float,
    val candidatePillAlpha: Float,
    val candidatePillColor: Int,
    val candidateTextScale: Float,
    val keyboardFontColor: Int,
    val toolbarBgColor: Int,
    val toolbarBgAlpha: Float,
    val toolbarBgImage: String,
    val toolbarBgImageAlpha: Float,
    val toolbarBgImageScale: Float,
    val toolbarBgImageOffsetX: Float,
    val toolbarBgImageOffsetY: Float,
    val toolbarIconCornerRatio: Float,
    val toolbarIconScale: Float,
    val toolbarIconBorderColor: Int,
    val toolbarIconBorderWidthDp: Float,
    val toolbarIcons: Map<String, String>,
) {
    /** 当前中文输入方式是否为双拼（26 键下选了小鹤 / 自然码 / 微软）。 */
    val isDoublePinyinActive: Boolean
        get() = inputLayout == ZgSettingsKeys.LAYOUT_QWERTY &&
            doublePinyin in ZgSettings.DOUBLE_PINYIN_SCHEMES

    /** 当前中文输入方式对应的简拼开关状态。 */
    val activePinyinAbbrevEnabled: Boolean
        get() = if (isDoublePinyinActive) doublePinyinAbbrevEnabled else fullPinyinAbbrevEnabled

    /** 仅包含影响键盘外观渲染的字段，用来隔离无关设置变更对预览与缩略图的重建。 */
    fun appearanceRenderKey(): Any = listOf(
        themeMode,
        keyboardColorSource,
        keyboardSeedColor,
        keyboardAlpha,
        keyCornerRadius,
        keyboardCornerRadius,
        keyGapDp,
        keyHeightDp,
        keyFillColor,
        keyFillAlpha,
        keyBorderColor,
        keyBorderAlpha,
        keyBorderWidthDp,
        keyShadowEnabled,
        keyAppearances,
        keyBackgroundImages,
        keyboardFontFamily,
        keyboardFontFile,
        keyboardFontScale,
        candidatePillAlpha,
        candidatePillColor,
        candidateTextScale,
        keyboardFontColor,
        toolbarBgColor,
        toolbarBgAlpha,
        toolbarBgImage,
        toolbarBgImageAlpha,
        toolbarBgImageScale,
        toolbarBgImageOffsetX,
        toolbarBgImageOffsetY,
        toolbarIconCornerRatio,
        toolbarIconScale,
        toolbarIconBorderColor,
        toolbarIconBorderWidthDp,
        toolbarIcons,
        toolBarTools,
        toolbarAppIcon,
        inputLayout,
        inputLanguage,
        editRowPreset,
        editRowClassic,
        editRowCompact,
        editRowNine,
        quickPunctuation,
        quickPunctuationSwipe,
        ninePunctuation,
        shiftSeparatorEnabled,
    )

    /** 仅包含影响键盘特效配置的字段。 */
    fun effectRenderKey(): Any = listOf(
        effectsEnabled,
        boardColorEffect,
        boardEffectColorMode,
        boardEffectColorPreset,
        boardEffectCustomColors,
        boardEffectScale,
        keyColorEffect,
        keyEffectColorMode,
        keyEffectColorPreset,
        keyEffectCustomColors,
        keyMotionEffect,
        keyMotionIntensity,
        keyStickerEmojis,
        keyStickerImageNames,
        keyStickerScale,
    )
}

/** 读取并保存设置项。 */
@Stable
internal class SettingsModel(context: Context) {

    private val appContext = context.applicationContext

    // 必须先于 state 初始化：load() 要按这套配置读外观
    private var scopeState by mutableStateOf(ZgSettings.appearanceScope(appContext))

    /** 外观页正在编辑哪一套配置：键盘布局 × 朝向 × 深浅色。 */
    val appearanceScope: AppearanceScope get() = scopeState

    /** 当前的主主题，没设过返回 null。 */
    val appearanceMainScope: AppearanceScope? get() = ZgSettings.appearanceMainScope(appContext)

    /** 特效读写的那一套：主主题，没设过时是当前这套。 */
    private val effectsScope: AppearanceScope get() = ZgSettings.effectsEditScope(appContext)

    var state by mutableStateOf(load())
        private set

    /** 换一套外观配置来编辑，外观相关的值跟着重读。 */
    fun setAppearanceScope(scope: AppearanceScope) {
        if (scope == scopeState) return
        scopeState = scope
        state = load()
    }

    /** 系统或全局深浅色变了，跟随系统时把编辑目标切到对应版本。 */
    fun syncRuntimeTheme(dark: Boolean) {
        ZgSettings.themeMode(appContext).let { mode ->
            if (mode != ZgSettings.THEME_SYSTEM) {
                reloadBackgrounds()
                return
            }
        }
        val mode = KeyboardThemeMode.ofDark(dark)
        if (scopeState.mode == mode) {
            reloadBackgrounds()
        } else {
            scopeState = scopeState.copy(mode = mode)
            state = load()
        }
    }

    private fun load() = SettingsUiState(
        themeMode = ZgSettings.themeMode(appContext),
        keyboardAlpha = ZgSettings.keyboardAlpha(appContext, appearanceScope),
        keyCornerRadius = ZgSettings.keyCornerRadius(appContext, appearanceScope),
        keyboardCornerRadius = ZgSettings.keyboardCornerRadius(appContext, appearanceScope),
        keyGapDp = ZgSettings.keyGapDp(appContext, appearanceScope),
        keyPreviewEnabled = ZgSettings.keyPreviewEnabled(appContext, appearanceScope),
        keyboardColorSource = ZgSettings.keyboardColorSource(appContext),
        keyboardSeedColor = ZgSettings.keyboardSeedColor(appContext),
        soundEnabled = ZgSettings.soundEnabled(appContext),
        hapticEnabled = ZgSettings.hapticEnabled(appContext),
        hapticFollowSystem = ZgSettings.hapticFollowSystem(appContext),
        hapticStrength = ZgSettings.hapticStrength(appContext),
        keyHeightDp = ZgSettings.keyHeightDp(appContext),
        inputLayout = ZgSettings.inputLayout(appContext),
        doublePinyin = ZgSettings.doublePinyin(appContext),
        inputLanguage = ZgSettings.inputLanguage(appContext),
        enabledLanguages = ZgSettings.enabledLanguages(appContext),
        languageSwitchMode = ZgSettings.languageSwitchMode(appContext),
        languagePair = ZgSettings.languagePair(appContext),
        correctionEnabled = ZgSettings.correctionEnabled(appContext),
        correctionStrength = ZgSettings.correctionStrength(appContext),
        correctionNeighborEnabled = ZgSettings.correctionNeighborEnabled(appContext),
        correctionTranspositionEnabled = ZgSettings.correctionTranspositionEnabled(appContext),
        correctionExtraEnabled = ZgSettings.correctionExtraEnabled(appContext),
        correctionOmissionEnabled = ZgSettings.correctionOmissionEnabled(appContext),
        fuzzyPinyinEnabled = ZgSettings.fuzzyPinyinEnabled(appContext),
        fuzzyPinyinRules = ZgSettings.fuzzyPinyinRules(appContext),
        fullPinyinAbbrevEnabled = ZgSettings.fullPinyinAbbrevEnabled(appContext),
        doublePinyinAbbrevEnabled = ZgSettings.doublePinyinAbbrevEnabled(appContext),
        grammarModel = ZgSettings.grammarModel(appContext),
        sentenceGuessEnabled = ZgSettings.sentenceGuessEnabled(appContext),
        emojiSpellEnabled = ZgSettings.emojiSpellEnabled(appContext),
        mixedInputEnabled = ZgSettings.mixedInputEnabled(appContext),
        panguAutoSpaceEnabled = ZgSettings.panguAutoSpaceEnabled(appContext),
        rareCharsEnabled = ZgSettings.rareCharsEnabled(appContext),
        shiftSeparatorEnabled = ZgSettings.shiftSeparatorEnabled(appContext),
        englishAutoCapitalize = ZgSettings.englishAutoCapitalize(appContext),
        cursorMoveMode = ZgSettings.cursorMoveMode(appContext),
        voiceSpaceLongPress = ZgSettings.voiceSpaceLongPress(appContext),
        voiceEngineMode = ZgSettings.voiceEngineMode(appContext),
        voiceOfflineEngineMode = ZgSettings.voiceOfflineEngineMode(appContext),
        voiceDenoiseEnabled = ZgSettings.voiceDenoiseEnabled(appContext),
        voicePunctuationMode = ZgSettings.voicePunctuationMode(appContext),
        voiceCorrectionRules = ZgSettings.voiceCorrectionRules(appContext),
        voiceOnlineProvider = ZgSettings.voiceOnlineProvider(appContext),
        voiceOnlineApiKey = ZgSettings.voiceOnlineApiKey(appContext),
        voiceOnlineUrl = ZgSettings.voiceOnlineUrl(appContext),
        voiceOnlineModel = ZgSettings.voiceOnlineModel(appContext),
        voiceOnlineFormat = ZgSettings.voiceOnlineFormat(appContext),
        voiceOnlineJsonBody = ZgSettings.voiceOnlineJsonBody(appContext),
        voiceOnlineResponsePath = ZgSettings.voiceOnlineResponsePath(appContext),
        voiceOnlinePrompt = ZgSettings.voiceOnlinePrompt(appContext),
        voiceOnlineVerifiedSig = ZgSettings.voiceOnlineVerifiedSig(appContext),
        voicePolishEnabled = ZgSettings.voicePolishEnabled(appContext),
        voicePolishProvider = ZgSettings.voicePolishProvider(appContext),
        voicePolishApiKey = ZgSettings.voicePolishApiKey(appContext),
        voicePolishUrl = ZgSettings.voicePolishUrl(appContext),
        voicePolishModel = ZgSettings.voicePolishModel(appContext),
        voicePolishPreset = ZgSettings.voicePolishPreset(appContext),
        voicePolishCustomPrompt = ZgSettings.voicePolishCustomPrompt(appContext),
        translateEngineMode = ZgSettings.translateEngineMode(appContext),
        translateFallbackOffline = ZgSettings.translateFallbackOffline(appContext),
        translateSourceLang = ZgSettings.translateSourceLang(appContext),
        translateTargetLang = ZgSettings.translateTargetLang(appContext),
        translateOnlineProvider = ZgSettings.translateOnlineProvider(appContext),
        translateOnlineApiKey = ZgSettings.translateOnlineApiKey(appContext),
        translateOnlineUrl = ZgSettings.translateOnlineUrl(appContext),
        translateOnlineModel = ZgSettings.translateOnlineModel(appContext),
        translateItsAppId = ZgSettings.translateItsAppId(appContext),
        translateItsSecret = ZgSettings.translateItsSecret(appContext),
        screenOcrUseCloud = ZgSettings.screenOcrUseCloud(appContext),
        screenOcrProvider = ZgSettings.screenOcrProvider(appContext),
        screenOcrCloudUrl = ZgSettings.screenOcrCloudUrl(appContext),
        formulaCalcEnabled = ZgSettings.formulaCalcEnabled(appContext),
        emailSuffixEnabled = ZgSettings.emailSuffixEnabled(appContext),
        backspaceRepeatIntervalMs = ZgSettings.backspaceRepeatIntervalMs(appContext),
        backspaceContinuousDelete = ZgSettings.backspaceContinuousDelete(appContext),
        backspaceClearPreedit = ZgSettings.backspaceClearPreedit(appContext),
        backspaceFastDelete = ZgSettings.backspaceFastDelete(appContext),
        quickClearInputEnabled = ZgSettings.quickClearInputEnabled(appContext),
        backspaceRecallCandidates = ZgSettings.backspaceRecallCandidates(appContext),
        handwritingPauseMs = ZgSettings.handwritingPauseMs(appContext),
        handwritingReadings = ZgSettings.handwritingReadings(appContext),
        handwritingLivePreview = ZgSettings.handwritingLivePreview(appContext),
        handwritingFullKeyboard = ZgSettings.handwritingFullKeyboard(appContext),
        handwritingOverlapWrite = ZgSettings.handwritingOverlapWrite(appContext),
        handwritingEngineMode = ZgSettings.handwritingEngineMode(appContext),
        keyboardHandwriting = ZgSettings.keyboardHandwriting(appContext),
        chinesePredictionEnabled = ZgSettings.chinesePredictionEnabled(appContext),
        englishPredictionEnabled = ZgSettings.englishPredictionEnabled(appContext),
        predictionSpaceEnabled = ZgSettings.predictionSpaceEnabled(appContext),
        hardwareKeyboardBarEnabled = ZgSettings.hardwareKeyboardBarEnabled(appContext),
        hardwareKeyboardBarFloating = ZgSettings.hardwareKeyboardBarFloating(appContext),
        learnUserInput = ZgSettings.learnUserInput(appContext),
        typingWordsEnabled = ZgSettings.typingWordsEnabled(appContext),
        typingTodayEnabled = ZgSettings.typingTodayEnabled(appContext),
        liquidGlassEnabled = ZgSettings.liquidGlassEnabled(appContext),
        toolBarTools = ZgSettings.toolBarTools(appContext),
        toolbarAppIcon = ZgSettings.toolbarAppIcon(appContext),
        updateNoticeEnabled = ZgSettings.updateNoticeEnabled(appContext),
        clipboardHistoryLimit = ZgSettings.clipboardHistoryLimit(appContext),
        typingAnalysisEnabled = ZgSettings.typingAnalysisEnabled(appContext),
        quickPunctuation = QuickPunctuation.resolve(ZgSettings.quickPunctuation(appContext)),
        quickPunctuationSwipe = ZgSettings.quickPunctuationSwipe(appContext),
        quickPunctuationFlickRatio = ZgSettings.quickPunctuationFlickRatio(appContext),
        autoPairPunctuation = ZgSettings.autoPairPunctuation(appContext),
        ninePunctuation = QuickPunctuation.resolveNine(ZgSettings.ninePunctuation(appContext)),
        numpadSymbols = QuickPunctuation.resolveNumpad(ZgSettings.numpadSymbols(appContext)),
        quickPhrases = ZgSettings.quickPhrases(appContext),
        quickPhraseTyping = ZgSettings.quickPhraseTypingEnabled(appContext),
        editRowPreset = ZgSettings.editRowPreset(appContext),
        editRowClassic = ZgSettings.editRowLayout(appContext, EditRowPreset.CLASSIC),
        editRowCompact = ZgSettings.editRowLayout(appContext, EditRowPreset.COMPACT),
        editRowNine = ZgSettings.editRowLayout(appContext, EditRowPreset.NINE),
        effectsEnabled = ZgSettings.effectsEnabled(appContext, effectsScope),
        boardColorEffect = ZgSettings.boardColorEffect(appContext, effectsScope),
        boardEffectColorMode = ZgSettings.boardEffectColorMode(appContext, effectsScope),
        boardEffectColorPreset = ZgSettings.boardEffectColorPreset(appContext, effectsScope),
        boardEffectCustomColors = ZgSettings.boardEffectCustomColors(appContext, effectsScope),
        keyColorEffect = ZgSettings.keyColorEffect(appContext, effectsScope),
        keyEffectColorMode = ZgSettings.keyEffectColorMode(appContext, effectsScope),
        keyEffectColorPreset = ZgSettings.keyEffectColorPreset(appContext, effectsScope),
        keyEffectCustomColors = ZgSettings.keyEffectCustomColors(appContext, effectsScope),
        keyMotionEffect = ZgSettings.keyMotionEffect(appContext, effectsScope),
        keyMotionIntensity = ZgSettings.keyMotionIntensity(appContext, effectsScope),
        boardEffectScale = ZgSettings.boardEffectScale(appContext, effectsScope),
        keyStickerEmojis = ZgSettings.keyStickerEmojis(appContext, effectsScope),
        keyStickerImageNames = ZgSettings.keyStickerImageNames(appContext, effectsScope),
        keyStickerScale = ZgSettings.keyStickerScale(appContext, effectsScope),
        keyFillColor = ZgSettings.keyFillColor(appContext, appearanceScope),
        keyFillAlpha = ZgSettings.keyFillAlpha(appContext, appearanceScope),
        keyBorderColor = ZgSettings.keyBorderColor(appContext, appearanceScope),
        keyBorderAlpha = ZgSettings.keyBorderAlpha(appContext, appearanceScope),
        keyBorderWidthDp = ZgSettings.keyBorderWidthDp(appContext, appearanceScope),
        keyShadowEnabled = ZgSettings.keyShadowEnabled(appContext, appearanceScope),
        keyAppearances = ZgSettings.keyAppearances(appContext, appearanceScope),
        keyBackgroundImages = ZgSettings.keyboardBackgrounds(appContext, appearanceScope),
        keyboardFontFamily = ZgSettings.keyboardFontFamily(appContext, appearanceScope),
        keyboardFontFile = ZgSettings.keyboardFontFile(appContext, appearanceScope),
        keyboardFontScale = ZgSettings.keyboardFontScale(appContext, appearanceScope),
        candidatePillAlpha = ZgSettings.candidatePillAlpha(appContext, appearanceScope),
        candidatePillColor = ZgSettings.candidatePillColor(appContext, appearanceScope),
        candidateTextScale = ZgSettings.candidateTextScale(appContext, appearanceScope),
        keyboardFontColor = ZgSettings.keyboardFontColor(appContext, appearanceScope),
        toolbarBgColor = ZgSettings.toolbarBgColor(appContext, appearanceScope),
        toolbarBgAlpha = ZgSettings.toolbarBgAlpha(appContext, appearanceScope),
        toolbarBgImage = ZgSettings.toolbarBgImage(appContext, appearanceScope),
        toolbarBgImageAlpha = ZgSettings.toolbarBgImageAlpha(appContext, appearanceScope),
        toolbarBgImageScale = ZgSettings.toolbarBgImageScale(appContext, appearanceScope),
        toolbarBgImageOffsetX = ZgSettings.toolbarBgImageOffsetX(appContext, appearanceScope),
        toolbarBgImageOffsetY = ZgSettings.toolbarBgImageOffsetY(appContext, appearanceScope),
        toolbarIconCornerRatio = ZgSettings.toolbarIconCornerRatio(appContext, appearanceScope),
        toolbarIconScale = ZgSettings.toolbarIconScale(appContext, appearanceScope),
        toolbarIconBorderColor = ZgSettings.toolbarIconBorderColor(appContext, appearanceScope),
        toolbarIconBorderWidthDp = ZgSettings.toolbarIconBorderWidthDp(appContext, appearanceScope),
        toolbarIcons = ZgSettings.toolbarIcons(appContext, appearanceScope),
    )

    /** 重新读取全部设置项。 */
    fun reload() {
        // 输入布局或深浅主题可能是在输入法工具条里换的，外观页跟着当前实际键盘走
        val nextThemeMode = ZgSettings.themeMode(appContext)
        val nextMode = if (nextThemeMode != state.themeMode) {
            KeyboardThemeMode.ofDark(KeyboardPalettes.isDark(appContext))
        } else {
            scopeState.mode
        }
        val nextScope = scopeState.copy(
            layout = ZgSettings.appearanceLayout(appContext),
            mode = nextMode,
        )
        if (nextScope != scopeState) scopeState = nextScope
        val next = load()
        if (next != state) state = next
    }

    /** 语言变化会临时改变实际键盘布局，外观页的布局也要跟着换。 */
    private fun syncAppearanceLayout() {
        val layout = ZgSettings.appearanceLayout(appContext)
        if (layout != scopeState.layout) {
            scopeState = scopeState.copy(layout = layout)
            state = load()
        }
    }

    /** 只重读背景图设置：深浅主题各有一份压暗值，切主题要跟着换。 */
    fun reloadBackgrounds() {
        val next = ZgSettings.keyboardBackgrounds(appContext, appearanceScope)
        if (next != state.keyBackgroundImages) {
            state = state.copy(keyBackgroundImages = next)
        }
    }

    fun setThemeMode(value: String) {
        ZgSettings.setThemeMode(appContext, value)
        scopeState = scopeState.copy(mode = KeyboardThemeMode.ofDark(KeyboardPalettes.isDark(appContext)))
        state = load()
    }

    fun setKeyboardAlpha(value: Float) {
        state = state.copy(keyboardAlpha = value)
        ZgSettings.setKeyboardAlpha(appContext, value, appearanceScope)
    }

    fun setKeyCornerRadius(value: Float) {
        val rounded = value.roundToInt().toFloat()
        ZgSettings.setKeyCornerRadius(appContext, rounded, appearanceScope)
        state = state.copy(
            keyCornerRadius = rounded,
            keyboardCornerRadius = ZgSettings.keyboardCornerRadius(appContext, appearanceScope),
        )
    }

    /** 键盘整块背景与面板的圆角。 */
    fun setKeyboardCornerRadius(value: Float) {
        val rounded = value.roundToInt().toFloat()
        state = state.copy(keyboardCornerRadius = rounded)
        ZgSettings.setKeyboardCornerRadius(appContext, rounded, appearanceScope)
    }

    /** 某个键盘布局现在用的编辑区排布。 */
    fun editRow(kind: KeyboardLayoutKind): EditRowLayout = when (kind) {
        KeyboardLayoutKind.NINE -> state.editRowNine
        KeyboardLayoutKind.QWERTY -> if (
            EditRow.resolvePreset(KeyboardLayoutKind.QWERTY, state.editRowPreset) == EditRowPreset.COMPACT
        ) {
            state.editRowCompact
        } else {
            state.editRowClassic
        }
    }

    /** 26 键的编辑区换一套预设，九键只有一套。 */
    fun setEditRowPreset(value: EditRowPreset) {
        if (value == state.editRowPreset) return
        state = state.copy(editRowPreset = value)
        ZgSettings.setEditRowPreset(appContext, value)
    }

    /** 写回某套预设的编辑区顺序与宽度。 */
    fun setEditRow(layout: EditRowLayout) {
        state = when (layout.preset) {
            EditRowPreset.CLASSIC -> state.copy(editRowClassic = layout)
            EditRowPreset.COMPACT -> state.copy(editRowCompact = layout)
            EditRowPreset.NINE -> state.copy(editRowNine = layout)
        }
        ZgSettings.setEditRowLayout(appContext, layout)
    }

    /** 同一行相邻按键的左右间距，按半 dp 取整。 */
    fun setKeyGapDp(value: Float) {
        val rounded = (value * 2f).roundToInt() / 2f
        state = state.copy(keyGapDp = rounded)
        ZgSettings.setKeyGapDp(appContext, rounded, appearanceScope)
    }

    /** 全局按键底色；0 表示跟随皮肤配色。 */
    fun setKeyFillColor(value: Int) {
        state = state.copy(keyFillColor = value)
        ZgSettings.setKeyFillColor(appContext, value, appearanceScope)
    }

    fun setKeyFillAlpha(value: Float) {
        state = state.copy(keyFillAlpha = value)
        ZgSettings.setKeyFillAlpha(appContext, value, appearanceScope)
    }

    fun setKeyBorderColor(value: Int) {
        state = state.copy(keyBorderColor = value)
        ZgSettings.setKeyBorderColor(appContext, value, appearanceScope)
    }

    fun setKeyBorderAlpha(value: Float) {
        state = state.copy(keyBorderAlpha = value)
        ZgSettings.setKeyBorderAlpha(appContext, value, appearanceScope)
    }

    fun setKeyBorderWidthDp(value: Float) {
        state = state.copy(keyBorderWidthDp = value)
        ZgSettings.setKeyBorderWidthDp(appContext, value, appearanceScope)
    }

    fun setKeyShadowEnabled(value: Boolean) {
        state = state.copy(keyShadowEnabled = value)
        ZgSettings.setKeyShadowEnabled(appContext, value, appearanceScope)
    }

    /** 给一组键位改外观，[transform] 在原值基础上改。 */
    fun updateKeyAppearances(ids: Collection<String>, transform: (KeyAppearance) -> KeyAppearance) {
        if (ids.isEmpty()) return
        val updated = LinkedHashMap(state.keyAppearances)
        ids.forEach { id ->
            val next = transform(updated[id] ?: KeyAppearance())
            if (next.isEmpty) updated.remove(id) else updated[id] = next
        }
        persistKeyAppearances(updated)
    }

    /** 把一组键位的外观清回跟随皮肤。 */
    fun resetKeyAppearances(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val updated = LinkedHashMap(state.keyAppearances)
        ids.forEach { updated.remove(it) }
        persistKeyAppearances(updated)
    }

    /** 只给一组键位换贴图，位置参数沿用各自原来的。 */
    fun setKeySticker(ids: Collection<String>, fileName: String) {
        updateKeyAppearances(ids) { it.withSticker(file = fileName) }
    }

    /** 清掉一组键位的贴图，边框与底色保持不动。 */
    fun clearKeySticker(ids: Collection<String>) {
        updateKeyAppearances(ids) { it.withSticker(file = "") }
    }

    /** 贴图位置、大小、旋转、透明度一次改完。 */
    fun updateStickerTransform(
        ids: Collection<String>,
        scale: Float = Float.NaN,
        rotation: Float = Float.NaN,
        alpha: Float = Float.NaN,
        centerX: Float = Float.NaN,
        centerY: Float = Float.NaN,
    ) {
        updateKeyAppearances(ids) { current ->
            current.withSticker(
                scale = if (scale.isNaN()) current.stickerScale else scale,
                rotation = if (rotation.isNaN()) current.stickerRotation else rotation,
                alpha = if (alpha.isNaN()) current.stickerAlpha else alpha,
                centerX = if (centerX.isNaN()) current.stickerCenterX else centerX,
                centerY = if (centerY.isNaN()) current.stickerCenterY else centerY,
            )
        }
    }

    private fun persistKeyAppearances(value: Map<String, KeyAppearance>) {
        state = state.copy(keyAppearances = value)
        ZgSettings.setKeyAppearances(appContext, value, appearanceScope)
    }

    /** 某个朝向的键盘背景图位置、大小与透明度，文件名不变时只动这些参数。 */
    fun updateKeyBackgroundImage(
        orientation: KeyboardOrientation,
        scale: Float = Float.NaN,
        offsetX: Float = Float.NaN,
        offsetY: Float = Float.NaN,
        alpha: Float = Float.NaN,
        darken: Float = Float.NaN,
        blur: Float = Float.NaN,
    ) {
        val current = state.keyBackgroundImages[orientation]
        val next = current.copy(
            scale = if (scale.isNaN()) current.scale else scale,
            offsetX = if (offsetX.isNaN()) current.offsetX else offsetX,
            offsetY = if (offsetY.isNaN()) current.offsetY else offsetY,
            alpha = if (alpha.isNaN()) current.alpha else alpha,
            darken = if (darken.isNaN()) current.darken else darken,
            blur = if (blur.isNaN()) current.blur else blur,
        )
        state = state.copy(keyBackgroundImages = state.keyBackgroundImages.with(orientation, next))
        ZgSettings.setKeyboardBackgroundImage(appContext, appearanceScope.copy(orientation = orientation), next)
    }

    /** 换掉某个朝向的键盘背景图，其它参数保留。 */
    fun setKeyBackgroundImageFile(orientation: KeyboardOrientation, fileName: String) {
        val next = state.keyBackgroundImages[orientation].copy(fileName = fileName)
        state = state.copy(keyBackgroundImages = state.keyBackgroundImages.with(orientation, next))
        ZgSettings.setKeyboardBackgroundImage(appContext, appearanceScope.copy(orientation = orientation), next)
    }

    /** 清掉某个朝向的键盘背景图。 */
    fun clearKeyBackgroundImage(orientation: KeyboardOrientation) {
        setKeyBackgroundImageFile(orientation, "")
    }

    fun setKeyboardFontFamily(value: String) {
        val normalized = KeyboardFonts.normalize(value)
        state = state.copy(keyboardFontFamily = normalized)
        ZgSettings.setKeyboardFontFamily(appContext, normalized, appearanceScope)
    }

    fun setKeyboardFontFile(value: String) {
        state = state.copy(keyboardFontFile = value)
        ZgSettings.setKeyboardFontFile(appContext, value, appearanceScope)
    }

    fun setKeyboardFontScale(value: Float) {
        state = state.copy(keyboardFontScale = value)
        ZgSettings.setKeyboardFontScale(appContext, value, appearanceScope)
    }

    fun setCandidatePillAlpha(value: Float) {
        state = state.copy(candidatePillAlpha = value)
        ZgSettings.setCandidatePillAlpha(appContext, value, appearanceScope)
    }

    /** 候选气泡颜色；0 表示自动。 */
    fun setCandidatePillColor(value: Int) {
        state = state.copy(candidatePillColor = value)
        ZgSettings.setCandidatePillColor(appContext, value, appearanceScope)
    }

    fun setCandidateTextScale(value: Float) {
        state = state.copy(candidateTextScale = value)
        ZgSettings.setCandidateTextScale(appContext, value, appearanceScope)
    }

    /** 键盘文字颜色；0 表示按背景明暗自动取黑或白。 */
    fun setKeyboardFontColor(value: Int) {
        state = state.copy(keyboardFontColor = value)
        ZgSettings.setKeyboardFontColor(appContext, value, appearanceScope)
    }

    /** 工具栏背景颜色；0 表示跟随配色设置。 */
    fun setToolbarBgColor(value: Int) {
        state = state.copy(toolbarBgColor = value)
        ZgSettings.setToolbarBgColor(appContext, value, appearanceScope)
    }

    fun setToolbarBgAlpha(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        state = state.copy(toolbarBgAlpha = clamped)
        ZgSettings.setToolbarBgAlpha(appContext, clamped, appearanceScope)
    }

    fun setToolbarBgImage(fileName: String) {
        state = state.copy(
            toolbarBgImage = fileName,
            toolbarBgImageScale = ZgSettings.DEFAULT_TOOLBAR_BG_IMAGE_SCALE,
            toolbarBgImageOffsetX = 0f,
            toolbarBgImageOffsetY = 0f,
        )
        ZgSettings.setToolbarBgImage(appContext, fileName, appearanceScope)
        ZgSettings.setToolbarBgImageScale(appContext, ZgSettings.DEFAULT_TOOLBAR_BG_IMAGE_SCALE, appearanceScope)
        ZgSettings.setToolbarBgImageOffsetX(appContext, 0f, appearanceScope)
        ZgSettings.setToolbarBgImageOffsetY(appContext, 0f, appearanceScope)
    }

    fun setToolbarBgImageAlpha(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        state = state.copy(toolbarBgImageAlpha = clamped)
        ZgSettings.setToolbarBgImageAlpha(appContext, clamped, appearanceScope)
    }

    fun updateToolbarBgImage(
        scale: Float = state.toolbarBgImageScale,
        offsetX: Float = state.toolbarBgImageOffsetX,
        offsetY: Float = state.toolbarBgImageOffsetY,
        alpha: Float = state.toolbarBgImageAlpha,
    ) {
        val clampedScale = scale.coerceIn(ZgSettings.MIN_BACKGROUND_IMAGE_SCALE, ZgSettings.MAX_BACKGROUND_IMAGE_SCALE)
        val clampedOffsetX = offsetX.coerceIn(-ZgSettings.MAX_TOOLBAR_BG_IMAGE_OFFSET, ZgSettings.MAX_TOOLBAR_BG_IMAGE_OFFSET)
        val clampedOffsetY = offsetY.coerceIn(-ZgSettings.MAX_TOOLBAR_BG_IMAGE_OFFSET, ZgSettings.MAX_TOOLBAR_BG_IMAGE_OFFSET)
        val clampedAlpha = alpha.coerceIn(0f, 1f)
        state = state.copy(
            toolbarBgImageScale = clampedScale,
            toolbarBgImageOffsetX = clampedOffsetX,
            toolbarBgImageOffsetY = clampedOffsetY,
            toolbarBgImageAlpha = clampedAlpha,
        )
        ZgSettings.setToolbarBgImageScale(appContext, clampedScale, appearanceScope)
        ZgSettings.setToolbarBgImageOffsetX(appContext, clampedOffsetX, appearanceScope)
        ZgSettings.setToolbarBgImageOffsetY(appContext, clampedOffsetY, appearanceScope)
        ZgSettings.setToolbarBgImageAlpha(appContext, clampedAlpha, appearanceScope)
    }

    fun resetToolbarBgImage() {
        updateToolbarBgImage(
            scale = ZgSettings.DEFAULT_TOOLBAR_BG_IMAGE_SCALE,
            offsetX = 0f,
            offsetY = 0f,
            alpha = ZgSettings.DEFAULT_TOOLBAR_BG_IMAGE_ALPHA,
        )
    }

    fun setToolbarIconCornerRatio(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        state = state.copy(toolbarIconCornerRatio = clamped)
        ZgSettings.setToolbarIconCornerRatio(appContext, clamped, appearanceScope)
    }

    fun setToolbarIconScale(value: Float) {
        val clamped = value.coerceIn(ZgSettings.MIN_TOOLBAR_ICON_SCALE, ZgSettings.MAX_TOOLBAR_ICON_SCALE)
        state = state.copy(toolbarIconScale = clamped)
        ZgSettings.setToolbarIconScale(appContext, clamped, appearanceScope)
    }

    fun setToolbarIconBorderColor(value: Int) {
        state = state.copy(toolbarIconBorderColor = value)
        ZgSettings.setToolbarIconBorderColor(appContext, value, appearanceScope)
    }

    fun setToolbarIconBorderWidthDp(value: Float) {
        val rounded = ((value * 2f).roundToInt() / 2f).coerceIn(0f, ZgSettings.MAX_TOOLBAR_ICON_BORDER_WIDTH_DP)
        state = state.copy(toolbarIconBorderWidthDp = rounded)
        ZgSettings.setToolbarIconBorderWidthDp(appContext, rounded, appearanceScope)
    }

    fun setToolbarIconImage(toolId: String, fileName: String) {
        if (toolId.isEmpty()) return
        val previous = state.toolbarIcons[toolId].orEmpty()
        val updated = LinkedHashMap(state.toolbarIcons)
        if (fileName.isEmpty()) updated.remove(toolId) else updated[toolId] = fileName
        state = state.copy(toolbarIcons = updated)
        ZgSettings.setToolbarIcons(appContext, updated, appearanceScope)
        if (previous.isNotEmpty() && previous != fileName) {
            ZgSettings.deleteToolbarIconImageIfUnused(appContext, previous)
        }
    }

    fun clearToolbarIconImage(toolId: String) {
        setToolbarIconImage(toolId, "")
    }

    fun resetToolbarAppearance() {
        val oldBg = state.toolbarBgImage
        val oldIcons = state.toolbarIcons.values.toList()
        state = state.copy(
            toolbarBgColor = 0,
            toolbarBgAlpha = ZgSettings.DEFAULT_TOOLBAR_BG_ALPHA,
            toolbarBgImage = "",
            toolbarBgImageAlpha = ZgSettings.DEFAULT_TOOLBAR_BG_IMAGE_ALPHA,
            toolbarBgImageScale = ZgSettings.DEFAULT_TOOLBAR_BG_IMAGE_SCALE,
            toolbarBgImageOffsetX = 0f,
            toolbarBgImageOffsetY = 0f,
            toolbarIconCornerRatio = ZgSettings.DEFAULT_TOOLBAR_ICON_CORNER_RATIO,
            toolbarIconScale = ZgSettings.DEFAULT_TOOLBAR_ICON_SCALE,
            toolbarIconBorderColor = 0,
            toolbarIconBorderWidthDp = ZgSettings.DEFAULT_TOOLBAR_ICON_BORDER_WIDTH_DP,
            toolbarIcons = emptyMap(),
        )
        ZgSettings.setToolbarBgColor(appContext, 0, appearanceScope)
        ZgSettings.setToolbarBgAlpha(appContext, ZgSettings.DEFAULT_TOOLBAR_BG_ALPHA, appearanceScope)
        ZgSettings.setToolbarBgImage(appContext, "", appearanceScope)
        ZgSettings.setToolbarBgImageAlpha(appContext, ZgSettings.DEFAULT_TOOLBAR_BG_IMAGE_ALPHA, appearanceScope)
        ZgSettings.setToolbarBgImageScale(appContext, ZgSettings.DEFAULT_TOOLBAR_BG_IMAGE_SCALE, appearanceScope)
        ZgSettings.setToolbarBgImageOffsetX(appContext, 0f, appearanceScope)
        ZgSettings.setToolbarBgImageOffsetY(appContext, 0f, appearanceScope)
        ZgSettings.setToolbarIconCornerRatio(appContext, ZgSettings.DEFAULT_TOOLBAR_ICON_CORNER_RATIO, appearanceScope)
        ZgSettings.setToolbarIconScale(appContext, ZgSettings.DEFAULT_TOOLBAR_ICON_SCALE, appearanceScope)
        ZgSettings.setToolbarIconBorderColor(appContext, 0, appearanceScope)
        ZgSettings.setToolbarIconBorderWidthDp(appContext, ZgSettings.DEFAULT_TOOLBAR_ICON_BORDER_WIDTH_DP, appearanceScope)
        ZgSettings.setToolbarIcons(appContext, emptyMap(), appearanceScope)
        if (oldBg.isNotEmpty()) ZgSettings.deleteBackgroundImageIfUnused(appContext, oldBg)
        oldIcons.forEach { ZgSettings.deleteToolbarIconImageIfUnused(appContext, it) }
        KeyboardLookSkins.clearBackgroundImage()
    }

    fun setKeyPreviewEnabled(value: Boolean) {
        state = state.copy(keyPreviewEnabled = value)
        ZgSettings.setKeyPreviewEnabled(appContext, value, appearanceScope)
    }

    fun setKeyboardColorSource(value: String) {
        state = state.copy(keyboardColorSource = value)
        ZgSettings.setKeyboardColorSource(appContext, value)
    }

    fun setKeyboardSeedColor(value: Int) {
        state = state.copy(keyboardSeedColor = value)
        ZgSettings.setKeyboardSeedColor(appContext, value)
    }

    fun setSoundEnabled(value: Boolean) {
        state = state.copy(soundEnabled = value)
        ZgSettings.setSoundEnabled(appContext, value)
    }

    fun setHapticEnabled(value: Boolean) {
        state = state.copy(hapticEnabled = value)
        ZgSettings.setHapticEnabled(appContext, value)
    }

    fun setHapticFollowSystem(value: Boolean) {
        state = state.copy(hapticFollowSystem = value)
        ZgSettings.setHapticFollowSystem(appContext, value)
    }

    fun setHapticStrength(value: Float) {
        state = state.copy(hapticStrength = value)
        ZgSettings.setHapticStrength(appContext, value)
    }

    fun setInputLayout(value: String) {
        ZgSettings.setInputLayout(appContext, value)
        // 输入方式页的选项都是中文键盘；若当前停在非中文且中文已启用，切布局时一并切回中文，与键盘菜单一致
        if (ZgSettings.inputLanguage(appContext) != ZgSettings.LANGUAGE_CHINESE &&
            ZgSettings.LANGUAGE_CHINESE in ZgSettings.enabledLanguages(appContext)
        ) {
            ZgSettings.setInputLanguage(appContext, ZgSettings.LANGUAGE_CHINESE)
        }
        scopeState = scopeState.copy(layout = ZgSettings.appearanceLayout(appContext))
        state = load()
    }

    fun setDoublePinyin(value: String) {
        state = state.copy(doublePinyin = value)
        ZgSettings.setDoublePinyin(appContext, value)
    }

    /** 启用或停用一种键盘语言，至少保留一种。 */
    fun setLanguageEnabled(code: String, enabled: Boolean) {
        if (code !in ZgSettings.SUPPORTED_LANGUAGES) return
        val next = if (enabled) state.enabledLanguages + code else state.enabledLanguages - code
        if (next.isEmpty()) return
        val ordered = ZgSettings.SUPPORTED_LANGUAGES.filter { it in next }
        ZgSettings.setEnabledLanguages(appContext, ordered.toSet())
        val language = if (state.inputLanguage in ordered) state.inputLanguage else ordered.first()
        if (language != state.inputLanguage) ZgSettings.setInputLanguage(appContext, language)
        val pair = ZgSettings.languagePair(appContext)
        ZgSettings.setLanguagePair(appContext, pair)
        state = state.copy(
            enabledLanguages = ordered.toSet(),
            inputLanguage = language,
            languagePair = pair,
        )
        syncAppearanceLayout()
    }

    fun setInputLanguage(code: String) {
        if (code !in state.enabledLanguages) return
        ZgSettings.setInputLanguage(appContext, code)
        state = state.copy(inputLanguage = code)
        syncAppearanceLayout()
    }

    /** 改语言键的切换方式。 */
    fun setLanguageSwitchMode(mode: String) {
        ZgSettings.setLanguageSwitchMode(appContext, mode)
        state = state.copy(languageSwitchMode = ZgSettings.languageSwitchMode(appContext))
    }

    /** 改双语言循环里的第 [index] 种语言。 */
    fun setLanguagePairSlot(index: Int, code: String) {
        if (state.enabledLanguages.size < 2) return
        if (index !in 0..1 || code !in state.enabledLanguages) return
        val pair = state.languagePair.toMutableList()
        while (pair.size < 2) {
            val fallback = ZgSettings.SUPPORTED_LANGUAGES.first { it in state.enabledLanguages && it !in pair }
            pair += fallback
        }
        val old = pair[index]
        if (old == code) return
        val other = 1 - index
        if (pair[other] == code) pair[other] = old
        pair[index] = code
        ZgSettings.setLanguagePair(appContext, pair)
        state = state.copy(languagePair = ZgSettings.languagePair(appContext))
    }

    fun setCorrectionEnabled(value: Boolean) {
        state = state.copy(correctionEnabled = value)
        ZgSettings.setCorrectionEnabled(appContext, value)
    }

    fun setCorrectionStrength(value: CorrectionStrength) {
        state = state.copy(correctionStrength = value)
        ZgSettings.setCorrectionStrength(appContext, value)
    }

    fun setCorrectionNeighborEnabled(value: Boolean) {
        state = state.copy(correctionNeighborEnabled = value)
        ZgSettings.setCorrectionNeighborEnabled(appContext, value)
    }

    fun setCorrectionTranspositionEnabled(value: Boolean) {
        state = state.copy(correctionTranspositionEnabled = value)
        ZgSettings.setCorrectionTranspositionEnabled(appContext, value)
    }

    fun setCorrectionExtraEnabled(value: Boolean) {
        state = state.copy(correctionExtraEnabled = value)
        ZgSettings.setCorrectionExtraEnabled(appContext, value)
    }

    fun setCorrectionOmissionEnabled(value: Boolean) {
        state = state.copy(correctionOmissionEnabled = value)
        ZgSettings.setCorrectionOmissionEnabled(appContext, value)
    }

    fun setFuzzyPinyinEnabled(value: Boolean) {
        state = state.copy(fuzzyPinyinEnabled = value)
        ZgSettings.setFuzzyPinyinEnabled(appContext, value)
    }

    /** 单独开关一条模糊音规则。 */
    fun setFuzzyRuleEnabled(id: String, enabled: Boolean) {
        val rules = if (enabled) state.fuzzyPinyinRules + id else state.fuzzyPinyinRules - id
        ZgSettings.setFuzzyPinyinRules(appContext, rules)
        state = state.copy(fuzzyPinyinRules = ZgSettings.fuzzyPinyinRules(appContext))
    }

    fun setFullPinyinAbbrevEnabled(value: Boolean) {
        state = state.copy(fullPinyinAbbrevEnabled = value)
        ZgSettings.setFullPinyinAbbrevEnabled(appContext, value)
    }

    fun setDoublePinyinAbbrevEnabled(value: Boolean) {
        state = state.copy(doublePinyinAbbrevEnabled = value)
        ZgSettings.setDoublePinyinAbbrevEnabled(appContext, value)
    }

    /** 按当前方案（全拼 / 双拼）切换对应的简拼开关。 */
    fun setActivePinyinAbbrevEnabled(value: Boolean) {
        if (state.isDoublePinyinActive) {
            setDoublePinyinAbbrevEnabled(value)
        } else {
            setFullPinyinAbbrevEnabled(value)
        }
    }

    fun setGrammarModel(value: String) {
        ZgSettings.setGrammarModel(appContext, value)
        state = state.copy(grammarModel = ZgSettings.grammarModel(appContext))
    }

    fun setSentenceGuessEnabled(value: Boolean) {
        state = state.copy(sentenceGuessEnabled = value)
        ZgSettings.setSentenceGuessEnabled(appContext, value)
    }

    fun setEmojiSpellEnabled(value: Boolean) {
        state = state.copy(emojiSpellEnabled = value)
        ZgSettings.setEmojiSpellEnabled(appContext, value)
    }

    fun setMixedInputEnabled(value: Boolean) {
        state = state.copy(mixedInputEnabled = value)
        ZgSettings.setMixedInputEnabled(appContext, value)
    }

    fun setPanguAutoSpaceEnabled(value: Boolean) {
        state = state.copy(panguAutoSpaceEnabled = value)
        ZgSettings.setPanguAutoSpaceEnabled(appContext, value)
    }

    fun setRareCharsEnabled(value: Boolean) {
        state = state.copy(rareCharsEnabled = value)
        ZgSettings.setRareCharsEnabled(appContext, value)
    }

    private fun syncSwipeMutualExclusionState() {
        state = state.copy(
            keyboardHandwriting = ZgSettings.keyboardHandwriting(appContext),
            quickPunctuationSwipe = ZgSettings.quickPunctuationSwipe(appContext),
            cursorMoveMode = ZgSettings.cursorMoveMode(appContext),
            voiceSpaceLongPress = ZgSettings.voiceSpaceLongPress(appContext),
            backspaceClearPreedit = ZgSettings.backspaceClearPreedit(appContext),
            backspaceFastDelete = ZgSettings.backspaceFastDelete(appContext),
            quickClearInputEnabled = ZgSettings.quickClearInputEnabled(appContext),
            shiftSeparatorEnabled = ZgSettings.shiftSeparatorEnabled(appContext),
        )
    }

    fun setShiftSeparatorEnabled(value: Boolean) {
        ZgSettings.setShiftSeparatorEnabled(appContext, value)
        syncSwipeMutualExclusionState()
    }

    fun setEnglishAutoCapitalize(value: Boolean) {
        state = state.copy(englishAutoCapitalize = value)
        ZgSettings.setEnglishAutoCapitalize(appContext, value)
    }

    fun setCursorMoveMode(value: CursorMoveMode) {
        ZgSettings.setCursorMoveMode(appContext, value)
        syncSwipeMutualExclusionState()
    }

    fun setVoiceSpaceLongPress(value: Boolean) {
        ZgSettings.setVoiceSpaceLongPress(appContext, value)
        syncSwipeMutualExclusionState()
    }

    fun setVoiceEngineMode(value: String) {
        ZgSettings.setVoiceEngineMode(appContext, value)
        state = state.copy(
            voiceEngineMode = ZgSettings.voiceEngineMode(appContext),
            voiceOfflineEngineMode = ZgSettings.voiceOfflineEngineMode(appContext),
        )
    }

    fun setVoiceDenoiseEnabled(value: Boolean) {
        state = state.copy(voiceDenoiseEnabled = value)
        ZgSettings.setVoiceDenoiseEnabled(appContext, value)
    }

    fun setVoicePunctuationMode(value: String) {
        val normalized = dev.yunluo.zheguang.core.SpeechPunctuationMode.fromKey(value).key
        state = state.copy(voicePunctuationMode = normalized)
        ZgSettings.setVoicePunctuationMode(appContext, normalized)
    }

    fun setVoiceCorrectionRules(value: String) {
        state = state.copy(voiceCorrectionRules = value)
        ZgSettings.setVoiceCorrectionRules(appContext, value)
    }

    fun selectVoiceOnlinePreset(preset: dev.yunluo.zheguang.core.OnlineAsrPreset) {
        ZgSettings.setVoiceOnlineProvider(appContext, preset.id)
        if (preset != dev.yunluo.zheguang.core.OnlineAsrPreset.CUSTOM) {
            ZgSettings.setVoiceOnlineUrl(appContext, preset.defaultUrl)
            ZgSettings.setVoiceOnlineModel(appContext, preset.defaultModel)
            ZgSettings.setVoiceOnlineFormat(appContext, preset.defaultFormat.code)
            ZgSettings.setVoiceOnlineJsonBody(appContext, preset.defaultJsonBody)
            ZgSettings.setVoiceOnlineResponsePath(appContext, preset.defaultResponsePath)
        } else if (state.voiceOnlineJsonBody.isBlank()) {
            ZgSettings.setVoiceOnlineJsonBody(appContext, preset.defaultJsonBody)
        }
        state = state.copy(
            voiceOnlineProvider = ZgSettings.voiceOnlineProvider(appContext),
            voiceOnlineUrl = ZgSettings.voiceOnlineUrl(appContext),
            voiceOnlineModel = ZgSettings.voiceOnlineModel(appContext),
            voiceOnlineFormat = ZgSettings.voiceOnlineFormat(appContext),
            voiceOnlineJsonBody = ZgSettings.voiceOnlineJsonBody(appContext),
            voiceOnlineResponsePath = ZgSettings.voiceOnlineResponsePath(appContext),
        )
    }

    fun setVoiceOnlineApiKey(value: String) {
        state = state.copy(voiceOnlineApiKey = value)
        ZgSettings.setVoiceOnlineApiKey(appContext, value)
    }

    fun setVoiceOnlineUrl(value: String): dev.yunluo.zheguang.core.OnlineAsrTemplateMatch? {
        state = state.copy(voiceOnlineUrl = value)
        ZgSettings.setVoiceOnlineUrl(appContext, value)
        val matched = dev.yunluo.zheguang.core.OnlineAsrModelTemplates.match(
            model = state.voiceOnlineModel,
            url = value,
        ) ?: return null
        return if (applyVoiceOnlineTemplateMatch(matched, allowUrlUpdate = false, allowModelUpdate = true)) {
            matched
        } else {
            null
        }
    }

    fun setVoiceOnlineModel(value: String): dev.yunluo.zheguang.core.OnlineAsrTemplateMatch? {
        state = state.copy(voiceOnlineModel = value)
        ZgSettings.setVoiceOnlineModel(appContext, value)
        val matched = dev.yunluo.zheguang.core.OnlineAsrModelTemplates.match(
            model = value,
            url = state.voiceOnlineUrl,
        ) ?: return null
        return if (applyVoiceOnlineTemplateMatch(matched, allowUrlUpdate = true, allowModelUpdate = false)) {
            matched
        } else {
            null
        }
    }

    fun applyVoiceOnlineTemplateMatch(
        match: dev.yunluo.zheguang.core.OnlineAsrTemplateMatch,
        allowUrlUpdate: Boolean = false,
        allowModelUpdate: Boolean = false,
    ): Boolean {
        var changed = false
        val nextFormat = match.format.code
        if (state.voiceOnlineFormat != nextFormat) {
            ZgSettings.setVoiceOnlineFormat(appContext, nextFormat)
            changed = true
        }
        if (match.format == dev.yunluo.zheguang.core.OnlineAsrRequestFormat.JSON &&
            match.jsonBodyTemplate.isNotBlank() &&
            state.voiceOnlineJsonBody.trim() != match.jsonBodyTemplate.trim()
        ) {
            ZgSettings.setVoiceOnlineJsonBody(appContext, match.jsonBodyTemplate)
            changed = true
        }
        if (state.voiceOnlineResponsePath.trim() != match.responsePath.trim()) {
            ZgSettings.setVoiceOnlineResponsePath(appContext, match.responsePath)
            changed = true
        }
        val suggestedUrl = match.suggestedUrl
        if (allowUrlUpdate && suggestedUrl != null) {
            val curUrl = state.voiceOnlineUrl.trim()
            val shouldReplace = curUrl.isEmpty() ||
                (match.replacePresetDefaultUrl &&
                    dev.yunluo.zheguang.core.OnlineAsrModelTemplates.isPresetDefaultUrl(curUrl) &&
                    curUrl != suggestedUrl)
            if (shouldReplace) {
                ZgSettings.setVoiceOnlineUrl(appContext, suggestedUrl)
                changed = true
            }
        }
        val suggestedModel = match.suggestedModel
        if (allowModelUpdate && suggestedModel != null) {
            val curModel = state.voiceOnlineModel.trim()
            val shouldReplace = curModel.isEmpty() ||
                (match.replacePresetDefaultModel &&
                    dev.yunluo.zheguang.core.OnlineAsrModelTemplates.isPresetDefaultModel(curModel) &&
                    curModel != suggestedModel)
            if (shouldReplace) {
                ZgSettings.setVoiceOnlineModel(appContext, suggestedModel)
                changed = true
            }
        }
        if (changed) {
            state = state.copy(
                voiceOnlineUrl = ZgSettings.voiceOnlineUrl(appContext),
                voiceOnlineModel = ZgSettings.voiceOnlineModel(appContext),
                voiceOnlineFormat = ZgSettings.voiceOnlineFormat(appContext),
                voiceOnlineJsonBody = ZgSettings.voiceOnlineJsonBody(appContext),
                voiceOnlineResponsePath = ZgSettings.voiceOnlineResponsePath(appContext),
            )
        }
        return changed
    }

    fun setVoiceOnlineFormat(value: String) {
        state = state.copy(voiceOnlineFormat = value)
        ZgSettings.setVoiceOnlineFormat(appContext, value)
    }

    fun setVoiceOnlineJsonBody(value: String) {
        state = state.copy(voiceOnlineJsonBody = value)
        ZgSettings.setVoiceOnlineJsonBody(appContext, value)
    }

    fun setVoiceOnlineResponsePath(value: String) {
        state = state.copy(voiceOnlineResponsePath = value)
        ZgSettings.setVoiceOnlineResponsePath(appContext, value)
    }

    fun setVoiceOnlinePrompt(value: String) {
        state = state.copy(voiceOnlinePrompt = value)
        ZgSettings.setVoiceOnlinePrompt(appContext, value)
    }

    fun setVoiceOnlineVerifiedSig(value: String) {
        state = state.copy(voiceOnlineVerifiedSig = value)
        ZgSettings.setVoiceOnlineVerifiedSig(appContext, value)
    }

    fun setVoicePolishEnabled(value: Boolean) {
        state = state.copy(voicePolishEnabled = value)
        ZgSettings.setVoicePolishEnabled(appContext, value)
    }

    fun selectVoicePolishProvider(provider: dev.yunluo.zheguang.core.VoicePolishProvider) {
        ZgSettings.setVoicePolishProvider(appContext, provider.id)
        if (provider != dev.yunluo.zheguang.core.VoicePolishProvider.CUSTOM) {
            ZgSettings.setVoicePolishUrl(appContext, provider.defaultUrl)
            ZgSettings.setVoicePolishModel(appContext, provider.defaultModel)
        }
        state = state.copy(
            voicePolishProvider = ZgSettings.voicePolishProvider(appContext),
            voicePolishApiKey = ZgSettings.voicePolishApiKey(appContext, provider.id),
            voicePolishUrl = ZgSettings.voicePolishUrl(appContext),
            voicePolishModel = ZgSettings.voicePolishModel(appContext),
        )
    }

    fun setVoicePolishApiKey(value: String) {
        state = state.copy(voicePolishApiKey = value)
        ZgSettings.setVoicePolishApiKey(appContext, state.voicePolishProvider, value)
    }

    fun setVoicePolishUrl(value: String) {
        state = state.copy(voicePolishUrl = value)
        ZgSettings.setVoicePolishUrl(appContext, value)
    }

    fun setVoicePolishModel(value: String) {
        state = state.copy(voicePolishModel = value)
        ZgSettings.setVoicePolishModel(appContext, value)
    }

    fun setVoicePolishPreset(value: String) {
        ZgSettings.setVoicePolishPreset(appContext, value)
        state = state.copy(voicePolishPreset = ZgSettings.voicePolishPreset(appContext))
    }

    fun setVoicePolishCustomPrompt(value: String) {
        state = state.copy(voicePolishCustomPrompt = value)
        ZgSettings.setVoicePolishCustomPrompt(appContext, value)
    }

    fun setTranslateEngineMode(value: String) {
        state = state.copy(translateEngineMode = value)
        ZgSettings.setTranslateEngineMode(appContext, value)
    }

    fun setTranslateFallbackOffline(value: Boolean) {
        state = state.copy(translateFallbackOffline = value)
        ZgSettings.setTranslateFallbackOffline(appContext, value)
    }

    fun setScreenOcrUseCloud(value: Boolean) {
        state = state.copy(screenOcrUseCloud = value)
        ZgSettings.setScreenOcrUseCloud(appContext, value)
    }

    fun selectScreenOcrProvider(provider: dev.yunluo.zheguang.core.CloudOcrProvider) {
        ZgSettings.setScreenOcrProvider(appContext, provider.id)
        state = state.copy(screenOcrProvider = provider.id)
    }

    fun setScreenOcrCloudUrl(value: String) {
        state = state.copy(screenOcrCloudUrl = value)
        ZgSettings.setScreenOcrCloudUrl(appContext, value)
    }

    fun setTranslateSourceLang(value: String) {
        state = state.copy(translateSourceLang = value)
        ZgSettings.setTranslateSourceLang(appContext, value)
    }

    fun setTranslateTargetLang(value: String) {
        state = state.copy(translateTargetLang = value)
        ZgSettings.setTranslateTargetLang(appContext, value)
    }

    fun selectTranslateOnlineProvider(provider: dev.yunluo.zheguang.core.OnlineTranslateProvider) {
        ZgSettings.setTranslateOnlineProvider(appContext, provider.id)
        if (provider != dev.yunluo.zheguang.core.OnlineTranslateProvider.CUSTOM) {
            ZgSettings.setTranslateOnlineUrl(appContext, provider.defaultUrl)
            ZgSettings.setTranslateOnlineModel(appContext, provider.defaultModel)
        }
        state = state.copy(
            translateOnlineProvider = ZgSettings.translateOnlineProvider(appContext),
            translateOnlineApiKey = ZgSettings.translateOnlineApiKey(appContext, provider.id),
            translateOnlineUrl = ZgSettings.translateOnlineUrl(appContext),
            translateOnlineModel = ZgSettings.translateOnlineModel(appContext),
        )
    }

    fun setTranslateOnlineApiKey(value: String) {
        state = state.copy(translateOnlineApiKey = value)
        ZgSettings.setTranslateOnlineApiKey(appContext, state.translateOnlineProvider, value)
    }

    fun setTranslateOnlineUrl(value: String) {
        state = state.copy(translateOnlineUrl = value)
        ZgSettings.setTranslateOnlineUrl(appContext, value)
    }

    fun setTranslateOnlineModel(value: String) {
        state = state.copy(translateOnlineModel = value)
        ZgSettings.setTranslateOnlineModel(appContext, value)
    }

    fun setTranslateItsAppId(value: String) {
        state = state.copy(translateItsAppId = value)
        ZgSettings.setTranslateItsAppId(appContext, value)
    }

    fun setTranslateItsSecret(value: String) {
        state = state.copy(translateItsSecret = value)
        ZgSettings.setTranslateItsSecret(appContext, value)
    }

    fun setFormulaCalcEnabled(value: Boolean) {
        state = state.copy(formulaCalcEnabled = value)
        ZgSettings.setFormulaCalcEnabled(appContext, value)
    }

    fun setEmailSuffixEnabled(value: Boolean) {
        state = state.copy(emailSuffixEnabled = value)
        ZgSettings.setEmailSuffixEnabled(appContext, value)
    }

    fun setBackspaceRepeatIntervalMs(value: Int) {
        ZgSettings.setBackspaceRepeatIntervalMs(appContext, value)
        state = state.copy(backspaceRepeatIntervalMs = ZgSettings.backspaceRepeatIntervalMs(appContext))
    }

    fun setBackspaceContinuousDelete(value: Boolean) {
        state = state.copy(backspaceContinuousDelete = value)
        ZgSettings.setBackspaceContinuousDelete(appContext, value)
    }

    fun setBackspaceClearPreedit(value: Boolean) {
        ZgSettings.setBackspaceClearPreedit(appContext, value)
        syncSwipeMutualExclusionState()
    }

    fun setBackspaceFastDelete(value: Boolean) {
        ZgSettings.setBackspaceFastDelete(appContext, value)
        syncSwipeMutualExclusionState()
    }

    fun setQuickClearInputEnabled(value: Boolean) {
        ZgSettings.setQuickClearInputEnabled(appContext, value)
        syncSwipeMutualExclusionState()
    }

    fun setBackspaceRecallCandidates(value: Boolean) {
        state = state.copy(backspaceRecallCandidates = value)
        ZgSettings.setBackspaceRecallCandidates(appContext, value)
    }

    fun setHandwritingPauseMs(value: Int) {
        ZgSettings.setHandwritingPauseMs(appContext, value)
        state = state.copy(handwritingPauseMs = ZgSettings.handwritingPauseMs(appContext))
    }

    fun setHandwritingReadings(value: Boolean) {
        state = state.copy(handwritingReadings = value)
        ZgSettings.setHandwritingReadings(appContext, value)
    }

    fun setHandwritingLivePreview(value: Boolean) {
        state = state.copy(handwritingLivePreview = value)
        ZgSettings.setHandwritingLivePreview(appContext, value)
    }

    fun setHandwritingFullKeyboard(value: Boolean) {
        state = state.copy(handwritingFullKeyboard = value)
        ZgSettings.setHandwritingFullKeyboard(appContext, value)
    }

    fun setHandwritingOverlapWrite(value: Boolean) {
        state = state.copy(handwritingOverlapWrite = value)
        ZgSettings.setHandwritingOverlapWrite(appContext, value)
    }

    fun setHandwritingEngineMode(value: String) {
        state = state.copy(handwritingEngineMode = value)
        ZgSettings.setHandwritingEngineMode(appContext, value)
    }

    fun setKeyboardHandwriting(value: Boolean) {
        ZgSettings.setKeyboardHandwriting(appContext, value)
        syncSwipeMutualExclusionState()
    }

    fun setChinesePredictionEnabled(value: Boolean) {
        state = state.copy(chinesePredictionEnabled = value)
        ZgSettings.setChinesePredictionEnabled(appContext, value)
    }

    fun setEnglishPredictionEnabled(value: Boolean) {
        state = state.copy(englishPredictionEnabled = value)
        ZgSettings.setEnglishPredictionEnabled(appContext, value)
    }

    fun setPredictionSpaceEnabled(value: Boolean) {
        state = state.copy(predictionSpaceEnabled = value)
        ZgSettings.setPredictionSpaceEnabled(appContext, value)
    }

    fun setHardwareKeyboardBarEnabled(value: Boolean) {
        state = state.copy(hardwareKeyboardBarEnabled = value)
        ZgSettings.setHardwareKeyboardBarEnabled(appContext, value)
    }

    fun setHardwareKeyboardBarFloating(value: Boolean) {
        state = state.copy(hardwareKeyboardBarFloating = value)
        ZgSettings.setHardwareKeyboardBarFloating(appContext, value)
    }

    fun setLearnUserInput(value: Boolean) {
        state = state.copy(learnUserInput = value)
        ZgSettings.setLearnUserInput(appContext, value)
    }

    fun setTypingWordsEnabled(value: Boolean) {
        state = state.copy(typingWordsEnabled = value)
        ZgSettings.setTypingWordsEnabled(appContext, value)
    }

    fun setClipboardHistoryLimit(value: Int) {
        state = state.copy(clipboardHistoryLimit = value)
        ZgSettings.setClipboardHistoryLimit(appContext, value)
    }

    fun setLiquidGlassEnabled(value: Boolean) {
        state = state.copy(liquidGlassEnabled = value)
        ZgSettings.setLiquidGlassEnabled(appContext, value)
    }

    fun setUpdateNoticeEnabled(value: Boolean) {
        state = state.copy(updateNoticeEnabled = value)
        ZgSettings.setUpdateNoticeEnabled(appContext, value)
    }

    fun setTypingTodayEnabled(value: Boolean) {
        state = state.copy(typingTodayEnabled = value)
        ZgSettings.setTypingTodayEnabled(appContext, value)
    }

    fun setTypingAnalysisEnabled(value: Boolean) {
        state = state.copy(typingAnalysisEnabled = value)
        ZgSettings.setTypingAnalysisEnabled(appContext, value)
    }

    /** 26 键快捷标点是上滑、下滑还是关闭。 */
    fun setQuickPunctuationSwipe(value: QuickPunctuation.Swipe) {
        ZgSettings.setQuickPunctuationSwipe(appContext, value)
        syncSwipeMutualExclusionState()
    }

    /** 26 键快捷标点的触发距离，单位是一个键高。 */
    fun setQuickPunctuationFlickRatio(value: Float) {
        val ratio = QuickPunctuation.flickRatio(value)
        state = state.copy(quickPunctuationFlickRatio = ratio)
        ZgSettings.setQuickPunctuationFlickRatio(appContext, ratio)
    }

    /** 标点自动补全开关。 */
    fun setAutoPairPunctuation(value: Boolean) {
        state = state.copy(autoPairPunctuation = value)
        ZgSettings.setAutoPairPunctuation(appContext, value)
    }

    /** 改一个字母键滑动弹出的标点，空串表示不弹出。 */
    fun setQuickPunctuation(key: Char, value: String) {
        val updated = state.quickPunctuation + (key to QuickPunctuation.normalize(value))
        state = state.copy(quickPunctuation = updated)
        ZgSettings.setQuickPunctuation(appContext, QuickPunctuation.encode(updated))
    }

    /** 快捷标点整组恢复出厂：每个键的标点与触发距离。 */
    fun resetQuickPunctuation() {
        state = state.copy(
            quickPunctuation = QuickPunctuation.defaults,
            quickPunctuationFlickRatio = QuickPunctuation.FLICK_RATIO_DEFAULT,
        )
        ZgSettings.setQuickPunctuation(appContext, "")
        ZgSettings.setQuickPunctuationFlickRatio(appContext, QuickPunctuation.FLICK_RATIO_DEFAULT)
    }

    /** 改九键标点条里的一项。 */
    fun setNinePunctuation(index: Int, value: String) {
        editStrip(state.ninePunctuation, index, value)?.let(::persistNine)
    }

    /** 在九键标点条末尾加一项，空值或已满时不加。 */
    fun addNinePunctuation(value: String) {
        appendStrip(state.ninePunctuation, value)?.let(::persistNine)
    }

    /** 把九键标点条第 [from] 项挪到第 [to] 项。 */
    fun moveNinePunctuation(from: Int, to: Int) {
        reorderStrip(state.ninePunctuation, from, to)?.let(::persistNine)
    }

    /** 删掉九键标点条的一项，最后一项不许删。 */
    fun removeNinePunctuation(index: Int) {
        removeStripItem(state.ninePunctuation, index)?.let(::persistNine)
    }

    /** 改数字页左侧符号条里的一项。 */
    fun setNumpadSymbol(index: Int, value: String) {
        editStrip(state.numpadSymbols, index, value)?.let(::persistNumpad)
    }

    /** 在数字页左侧符号条末尾加一项，空值或已满时不加。 */
    fun addNumpadSymbol(value: String) {
        appendStrip(state.numpadSymbols, value)?.let(::persistNumpad)
    }

    /** 把数字页左侧符号条第 [from] 项挪到第 [to] 项。 */
    fun moveNumpadSymbol(from: Int, to: Int) {
        reorderStrip(state.numpadSymbols, from, to)?.let(::persistNumpad)
    }

    /** 删掉数字页左侧符号条的一项，最后一项不许删。 */
    fun removeNumpadSymbol(index: Int) {
        removeStripItem(state.numpadSymbols, index)?.let(::persistNumpad)
    }

    /** 改一条符号条的一项，下标越界返回 null。 */
    private fun editStrip(entries: List<String>, index: Int, value: String): List<String>? =
        QuickPunctuation.editStripItem(entries, index, value)

    /** 在符号条末尾加一项，空值或已满返回 null。 */
    private fun appendStrip(entries: List<String>, value: String): List<String>? =
        QuickPunctuation.appendStripItem(entries, value)

    /** 把符号条第 [from] 项挪到第 [to] 项。 */
    private fun reorderStrip(entries: List<String>, from: Int, to: Int): List<String>? =
        QuickPunctuation.moveStripItem(entries, from, to)

    /** 删掉符号条的一项，只剩一项时返回 null。 */
    private fun removeStripItem(entries: List<String>, index: Int): List<String>? =
        QuickPunctuation.removeStripItem(entries, index)

    /** 存盘后按键盘的读法回填状态，空项与下标跟键盘保持一致。 */
    private fun persistNine(values: List<String>) {
        val encoded = QuickPunctuation.encodeStrip(values)
        ZgSettings.setNinePunctuation(appContext, encoded)
        state = state.copy(ninePunctuation = QuickPunctuation.resolveNine(encoded))
    }

    fun resetNinePunctuation() {
        state = state.copy(ninePunctuation = QuickPunctuation.nineDefaults)
        ZgSettings.setNinePunctuation(appContext, "")
    }

    /** 存盘后按键盘的读法回填状态，数字页左列同理。 */
    private fun persistNumpad(values: List<String>) {
        val encoded = QuickPunctuation.encodeStrip(values)
        ZgSettings.setNumpadSymbols(appContext, encoded)
        state = state.copy(numpadSymbols = QuickPunctuation.resolveNumpad(encoded))
    }

    fun resetNumpadSymbols() {
        state = state.copy(numpadSymbols = QuickPunctuation.numpadDefaults)
        ZgSettings.setNumpadSymbols(appContext, "")
    }

    /** 新增一条快捷短语，内容为空或已加满时不动。 */
    fun addQuickPhrase(title: String, text: String) {
        persistPhrases(QuickPhrases.add(state.quickPhrases, title, text) ?: return)
    }

    /** 改第 [index] 条快捷短语。 */
    fun updateQuickPhrase(index: Int, title: String, text: String) {
        persistPhrases(QuickPhrases.update(state.quickPhrases, index, title, text) ?: return)
    }

    /** 删掉第 [index] 条快捷短语。 */
    fun removeQuickPhrase(index: Int) {
        persistPhrases(QuickPhrases.remove(state.quickPhrases, index) ?: return)
    }

    /** 把第 [from] 条快捷短语挪到第 [to] 条。 */
    fun moveQuickPhrase(from: Int, to: Int) {
        persistPhrases(QuickPhrases.move(state.quickPhrases, from, to) ?: return)
    }

    /** 存盘后回填状态。 */
    private fun persistPhrases(items: List<QuickPhrase>) {
        ZgSettings.setQuickPhrases(appContext, items)
        state = state.copy(quickPhrases = items)
    }

    /** 打短语名字就出内容。 */
    fun setQuickPhraseTyping(value: Boolean) {
        ZgSettings.setQuickPhraseTypingEnabled(appContext, value)
        state = state.copy(quickPhraseTyping = value)
    }

    fun setEffectsEnabled(value: Boolean) {
        state = state.copy(effectsEnabled = value)
        ZgSettings.setEffectsEnabled(appContext, value)
    }

    fun setBoardColorEffect(value: String) {
        state = state.copy(boardColorEffect = value)
        ZgSettings.setBoardColorEffect(appContext, value)
    }

    fun setBoardEffectColorMode(value: String) {
        state = state.copy(boardEffectColorMode = value)
        ZgSettings.setBoardEffectColorMode(appContext, value)
    }

    fun setBoardEffectColorPreset(value: String) {
        state = state.copy(boardEffectColorPreset = value)
        ZgSettings.setBoardEffectColorPreset(appContext, value)
    }

    fun setBoardEffectCustomColors(value: List<Int>) {
        state = state.copy(boardEffectCustomColors = value)
        ZgSettings.setBoardEffectCustomColors(appContext, value)
    }

    fun setKeyColorEffect(value: String) {
        state = state.copy(keyColorEffect = value)
        ZgSettings.setKeyColorEffect(appContext, value)
    }

    fun setKeyEffectColorMode(value: String) {
        state = state.copy(keyEffectColorMode = value)
        ZgSettings.setKeyEffectColorMode(appContext, value)
    }

    fun setKeyEffectColorPreset(value: String) {
        state = state.copy(keyEffectColorPreset = value)
        ZgSettings.setKeyEffectColorPreset(appContext, value)
    }

    fun setKeyEffectCustomColors(value: List<Int>) {
        state = state.copy(keyEffectCustomColors = value)
        ZgSettings.setKeyEffectCustomColors(appContext, value)
    }

    fun setKeyMotionEffect(value: String) {
        state = state.copy(keyMotionEffect = value)
        ZgSettings.setKeyMotionEffect(appContext, value)
    }

    fun setKeyMotionIntensity(value: Float) {
        state = state.copy(keyMotionIntensity = value)
        ZgSettings.setKeyMotionIntensity(appContext, value)
    }

    fun setBoardEffectScale(value: Float) {
        state = state.copy(boardEffectScale = value)
        ZgSettings.setBoardEffectScale(appContext, value)
    }

    /** 开关一张预设 emoji 是否进贴图池。 */
    fun toggleKeyStickerEmoji(emoji: String) {
        val current = state.keyStickerEmojis
        val updated = if (emoji in current) current - emoji else current + emoji
        state = state.copy(keyStickerEmojis = updated)
        ZgSettings.setKeyStickerEmojis(appContext, updated)
    }

    fun setKeyStickerScale(value: Float) {
        state = state.copy(keyStickerScale = value)
        ZgSettings.setKeyStickerScale(appContext, value)
    }

    /** 把输入的任意 emoji 加进贴图池（已经在池里就只保留一份）。 */
    fun addKeyStickerEmoji(emoji: String) {
        val trimmed = emoji.trim()
        if (trimmed.isEmpty() || trimmed.contains('\n')) return
        val current = state.keyStickerEmojis
        if (trimmed in current) return
        val updated = current + trimmed
        state = state.copy(keyStickerEmojis = updated)
        ZgSettings.setKeyStickerEmojis(appContext, updated)
    }

    fun addKeyStickerImages(names: List<String>) {
        if (names.isEmpty()) return
        val updated = (state.keyStickerImageNames + names).distinct()
        state = state.copy(keyStickerImageNames = updated)
        ZgSettings.setKeyStickerImageNames(appContext, updated)
    }

    fun removeKeyStickerImage(name: String) {
        val updated = state.keyStickerImageNames - name
        state = state.copy(keyStickerImageNames = updated)
        ZgSettings.setKeyStickerImageNames(appContext, updated)
        File(ZgSettings.stickerDir(appContext), name).delete()
    }

    companion object {
        private val EXTERNAL_SYNC_KEYS = setOf(
            ZgSettingsKeys.INPUT_LAYOUT,
            ZgSettingsKeys.INPUT_LANGUAGE,
            ZgSettingsKeys.DOUBLE_PINYIN,
            ZgSettingsKeys.ENABLED_LANGUAGES,
            ZgSettingsKeys.THEME_MODE,
            ZgSettingsKeys.TOOLBAR_TOOLS,
            ZgSettingsKeys.KEYBOARD_HANDWRITING,
            ZgSettingsKeys.VOICE_CORRECTION_RULES,
            ZgSettingsKeys.TRANSLATE_ENGINE_MODE,
            ZgSettingsKeys.TRANSLATE_SOURCE_LANG,
            ZgSettingsKeys.TRANSLATE_TARGET_LANG,
        )

        /** 输入法服务在同进程内可能直接改写的设置键，变化时设置页需立即重读同步。 */
        fun tracksExternalPreference(key: String): Boolean =
            key in EXTERNAL_SYNC_KEYS ||
                key == ZgSettingsKeys.KEY_HEIGHT_DP ||
                key.startsWith("${ZgSettingsKeys.KEY_HEIGHT_DP}@")
    }
}

private class CachedValue<T>(var value: T)

/**
 * 仅在当前标签页处于前台时订阅 [SettingsModel.state]：
 * 后台常驻的其它标签页在切出去后不再订阅快照更新，避免改一项设置导致四个标签页一起重组。
 */
@Composable
internal fun SettingsModel.activeState(): SettingsUiState {
    val active = LocalTabActive.current
    val cached = remember(this) { CachedValue(Snapshot.withoutReadObservation { state }) }
    if (active) {
        cached.value = state
    }
    return cached.value
}

/** 仅在当前标签页处于前台时订阅 [SettingsModel.appearanceScope]。 */
@Composable
internal fun SettingsModel.activeAppearanceScope(): AppearanceScope {
    val active = LocalTabActive.current
    val cached = remember(this) { CachedValue(Snapshot.withoutReadObservation { appearanceScope }) }
    if (active) {
        cached.value = appearanceScope
    }
    return cached.value
}
