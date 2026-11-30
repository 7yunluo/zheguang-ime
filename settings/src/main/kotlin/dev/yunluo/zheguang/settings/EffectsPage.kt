// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import dev.yunluo.zheguang.core.BoardColorEffect
import dev.yunluo.zheguang.core.BoardEffectInstance
import dev.yunluo.zheguang.core.EffectColorMode
import dev.yunluo.zheguang.core.EffectColorPreset
import dev.yunluo.zheguang.core.EffectColorPresets
import dev.yunluo.zheguang.core.EffectMath
import dev.yunluo.zheguang.core.EffectSticker
import dev.yunluo.zheguang.core.EffectStickerPresets
import dev.yunluo.zheguang.core.KeyColorEffect
import dev.yunluo.zheguang.core.KeyEffectInstance
import dev.yunluo.zheguang.core.KeyMotionEffect
import dev.yunluo.zheguang.core.KeyMotionState
import dev.yunluo.zheguang.core.KeyboardEffectConfig
import dev.yunluo.zheguang.core.KeyboardEffectController
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 首页「特效」条目的当前值摘要。
 */
internal fun effectsSummary(state: SettingsUiState): String {
    if (!state.effectsEnabled) return "已关闭"
    val parts = buildList {
        val board = BoardColorEffect.fromId(state.boardColorEffect)
        val key = KeyColorEffect.fromId(state.keyColorEffect)
        val motion = KeyMotionEffect.fromId(state.keyMotionEffect)
        if (board != BoardColorEffect.NONE) add("背景:${board.title}")
        if (key != KeyColorEffect.NONE) add("按键:${key.title}")
        if (motion != KeyMotionEffect.NONE) add("动作:${motion.title}")
    }
    return if (parts.isEmpty()) "已开启 · 点击定制键盘与按键动画" else parts.joinToString(" · ")
}

/**
 * 颜色调节面板当前针对的目标类别。
 */
private enum class ColorTarget(val label: String) {
    BOARD("键盘颜色效果"),
    KEY("按键颜色效果"),
}

/**
 * 键盘特效设置页（参考 Samsung Keys Cafe「Style your own keyboard」）。
 *
 * 包含：
 * 1. 顶部总开关与实时动画预览窗口（自动每 720ms 模拟按键 + 支持手指直接点击触发，右侧配彩色调色按钮）
 * 2. 键盘颜色效果（背景特效 + 颜色调节）
 * 3. 按键颜色效果（键面特效 + 颜色调节）
 * 4. 按键动作效果（按压物理弹簧动画）
 */
@Composable
internal fun EffectsPage(
    model: SettingsModel,
    bottomSpacer: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
    imeVisible: Boolean = false,
    /** 键盘遮挡的额外底部留白高度（px），在布局阶段读取。 */
    imeShiftPx: () -> Int = { 0 },
    /** 宽屏改用左右双栏：左侧常驻总开关与实时预览，右侧只滚特效卡片。 */
    twoPane: Boolean = false,
    /** 双栏时两栏顶部让出的状态栏高度。 */
    paneTop: androidx.compose.ui.unit.Dp = 0.dp,
) {
    val context = LocalContext.current
    val state = model.activeState()
    // 跟随系统时读 Compose 的配置状态，夜间模式切换才能让整页重组
    val dark = when (state.themeMode) {
        ZgSettings.THEME_DARK -> true
        ZgSettings.THEME_LIGHT -> false
        else -> isSystemInDarkTheme()
    }
    val tokens = remember(
        state.themeMode,
        state.keyboardColorSource,
        state.keyboardSeedColor,
        dark,
    ) {
        KeyboardPalettes.tokens(context, dark)
    }

    val effectConfig = remember(
        state.effectsEnabled,
        state.boardColorEffect,
        state.boardEffectColorMode,
        state.boardEffectColorPreset,
        state.boardEffectCustomColors,
        state.boardEffectScale,
        state.keyColorEffect,
        state.keyEffectColorMode,
        state.keyEffectColorPreset,
        state.keyEffectCustomColors,
        state.keyMotionEffect,
        state.keyMotionIntensity,
        state.keyStickerEmojis,
        state.keyStickerImageNames,
        state.keyStickerScale,
    ) {
        KeyboardEffectConfig(
            enabled = state.effectsEnabled,
            boardEffect = BoardColorEffect.fromId(state.boardColorEffect),
            boardColorMode = state.boardEffectColorMode,
            boardColorPreset = state.boardEffectColorPreset,
            boardCustomColors = state.boardEffectCustomColors,
            boardEffectScale = state.boardEffectScale,
            keyEffect = KeyColorEffect.fromId(state.keyColorEffect),
            keyColorMode = state.keyEffectColorMode,
            keyColorPreset = state.keyEffectColorPreset,
            keyCustomColors = state.keyEffectCustomColors,
            motionIntensity = state.keyMotionIntensity,
            motionEffect = KeyMotionEffect.fromId(state.keyMotionEffect),
            stickerEmojis = state.keyStickerEmojis,
            stickerImages = ZgSettings.stickerImagePaths(context, state.keyStickerImageNames),
            stickerScale = state.keyStickerScale,
        )
    }

    // 滑块拖动期间只改这两个本地值，预览跟着变，抬手才落盘
    var liveMotionIntensity by remember(state.keyMotionIntensity) {
        mutableFloatStateOf(state.keyMotionIntensity)
    }
    var liveBoardScale by remember(state.boardEffectScale) {
        mutableFloatStateOf(state.boardEffectScale)
    }
    var liveStickerScale by remember(state.keyStickerScale) {
        mutableFloatStateOf(state.keyStickerScale)
    }
    val previewConfig = remember(effectConfig, liveMotionIntensity, liveBoardScale, liveStickerScale) {
        effectConfig.copy(
            motionIntensity = liveMotionIntensity,
            boardEffectScale = liveBoardScale,
            stickerScale = liveStickerScale,
        )
    }

    var activeColorTarget by remember { mutableStateOf(ColorTarget.BOARD) }

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // 缩略图网格共用一份时钟：隐藏标签页或列表滚动时暂停推进，静止时按约 30fps 驱动，避免十几张画布随滑动每帧重绘
    val tabActive = LocalTabActive.current
    val demoClock = remember { mutableLongStateOf(0L) }
    LaunchedEffect(tabActive, listState) {
        if (!tabActive || !ValueAnimator.areAnimatorsEnabled()) return@LaunchedEffect
        snapshotFlow { listState.isScrollInProgress }
            .collectLatest { scrolling ->
                if (scrolling) return@collectLatest
                var lastEmitMs = 0L
                while (isActive) {
                    withFrameMillis { frameMs ->
                        if (lastEmitMs == 0L) {
                            lastEmitMs = frameMs
                        } else {
                            val elapsed = frameMs - lastEmitMs
                            if (elapsed >= EFFECT_THUMB_FRAME_MS) {
                                demoClock.longValue += elapsed.coerceAtMost(100L)
                                lastEmitMs = frameMs
                            }
                        }
                    }
                }
            }
    }
    // 「键盘颜色效果」标题在滚动区里的位置，彩虹按钮点一下滚到它；软键盘呼出时前面还有预览头部
    val motionRowCount = (KeyMotionEffect.entries.size + EFFECT_CARD_GRID_COLUMNS - 1) / EFFECT_CARD_GRID_COLUMNS
    val boardHeaderIndex = (if (imeVisible && !twoPane) 1 else 0) + 1 + motionRowCount + 1

    // 双栏时左栏自己滚动，切类别时滚到底露出常驻的调色条
    val leftPaneScroll = rememberScrollState()

    /** 分类标题上的调色胶囊是否高亮：看当前调的是哪一类。 */
    fun colorButtonExpanded(target: ColorTarget): Boolean = activeColorTarget == target

    /** 点分类标题的调色胶囊：调色条就在标题下面，这里只切换高亮。 */
    fun showColorTarget(target: ColorTarget) {
        activeColorTarget = target
        if (twoPane) {
            scope.launch { leftPaneScroll.animateScrollTo(leftPaneScroll.maxValue) }
        }
    }

    val previewFillAlpha = remember(state.keyFillAlpha, state.inputLayout, state.themeMode) {
        ZgSettings.keyFillAlpha(context)
    }
    val previewCornerRadiusDp = remember(state.keyCornerRadius, state.inputLayout, state.themeMode) {
        ZgSettings.keyCornerRadius(context)
    }
    val previewKeyShadowEnabled = remember(state.keyShadowEnabled, state.inputLayout, state.themeMode) {
        ZgSettings.keyShadowEnabled(context)
    }

    @Composable
    fun PreviewHeaderSection(showColorButton: Boolean) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
        ) {
            Spacer(modifier = Modifier.height(6.dp))
            EffectMasterSwitchBar(
                enabled = state.effectsEnabled,
                onEnabledChange = model::setEffectsEnabled,
            )
            Spacer(modifier = Modifier.height(14.dp))
            LiveEffectPreviewHeader(
                config = previewConfig,
                boardBgColor = tokens.keyboardBackground,
                // 键底不透明度跟随外观里的「键底不透明度」，真键盘半透明时预览也一致
                keyBgColor = EffectMath.withAlpha(tokens.keyBackground, previewFillAlpha),
                keyPressedColor = tokens.keyPressed,
                keyStrokeColor = tokens.keyStroke,
                keyTextColor = tokens.keyText,
                themePrimaryColor = tokens.candidateHighlight,
                // 预览画的是真机上正在用的那套外观，不跟着外观页切过的配置走
                cornerRadiusDp = previewCornerRadiusDp,
                keyShadowEnabled = previewKeyShadowEnabled,
                colorPanelExpanded = false,
                onToggleColorPanel = {
                    activeColorTarget = ColorTarget.BOARD
                    scope.launch { listState.animateScrollToItem(boardHeaderIndex) }
                },
                showColorButton = showColorButton,
            )
            Spacer(modifier = Modifier.height(8.dp))
        }
    }

    // 三大类特效的调色板只跟配置与主题色有关，提到列表外只算一次
    val boardPaletteColors = remember(
        state.boardEffectColorMode,
        state.boardEffectColorPreset,
        state.boardEffectCustomColors,
        tokens.candidateHighlight,
    ) {
        effectConfig.resolveBoardColors(tokens.candidateHighlight)
    }
    val keyPaletteColors = remember(
        state.keyEffectColorMode,
        state.keyEffectColorPreset,
        state.keyEffectCustomColors,
        tokens.candidateHighlight,
    ) {
        effectConfig.resolveKeyColors(tokens.candidateHighlight)
    }

    /**
     * 下方滚动区：三大类特效网格卡片，每类标题下面各带一条内联调色条。
     *
     * 按行拆成 LazyColumn 条目，只组合可见的 2–3 行（6–9 张卡），切页与滚动时不再整组一次性创建或动画。
     */
    @Composable
    fun EffectList(listModifier: Modifier, topPadding: androidx.compose.ui.unit.Dp = 0.dp) {
        val keyBgColor = Color(tokens.keyBackground)
        val boardBgColor = Color(tokens.keyboardBackground)
        val keyTextColor = Color(tokens.keyText)
        val selectedMotion = KeyMotionEffect.fromId(state.keyMotionEffect)
        val selectedBoard = BoardColorEffect.fromId(state.boardColorEffect)
        val selectedKey = KeyColorEffect.fromId(state.keyColorEffect)
        BoxWithConstraints(modifier = listModifier) {
            val columns = if (twoPane) {
                ((maxWidth - EFFECT_CARD_GRID_PADDING * 2) / EFFECT_CARD_MIN_WIDTH).toInt()
                    .coerceIn(EFFECT_CARD_GRID_COLUMNS, EFFECT_CARD_GRID_MAX_COLUMNS)
            } else {
                EFFECT_CARD_GRID_COLUMNS
            }
            val motionRows = remember(columns) { KeyMotionEffect.entries.chunked(columns) }
            val boardRows = remember(columns) { BoardColorEffect.entries.chunked(columns) }
            val keyRows = remember(columns) { KeyColorEffect.entries.chunked(columns) }
            CompositionLocalProvider(LocalEffectDemoClock provides demoClock) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    // 顶部留白用 contentPadding：双栏时第一张卡片从顶栏下方开始，滚动时仍能滑到模糊层底下
                    contentPadding = PaddingValues(top = topPadding, bottom = bottomSpacer),
                ) {
                    // 软键盘呼出时预览头部并入滚动区；双栏时它固定在左栏，列表里不再重复
                    if (imeVisible && !twoPane) {
                        item(key = "previewHeader") { PreviewHeaderSection(showColorButton = true) }
                    }
                    // 1. 按键动作效果 (Press / Motion Effect)
                    item(key = "motionHeader") {
                        EffectSectionHeader(
                            title = "按键动作效果",
                            subtitle = selectedMotion.title,
                        )
                    }
                    items(
                        items = motionRows,
                        key = { row -> "motion_row_${row.first().id}" },
                    ) { rowItems ->
                        EffectCardRow(
                            rowItems = rowItems,
                            columns = columns,
                            bottomSpacing = if (rowItems !== motionRows.last()) 12.dp else 0.dp,
                        ) { effect ->
                            val isSelected = state.effectsEnabled && selectedMotion == effect
                            EffectOptionCard(
                                title = effect.title,
                                selected = isSelected,
                                boardBgColor = boardBgColor,
                                onClick = {
                                    if (!state.effectsEnabled && effect != KeyMotionEffect.NONE) {
                                        model.setEffectsEnabled(true)
                                    }
                                    model.setKeyMotionEffect(effect.id)
                                },
                            ) {
                                MotionEffectMiniPreview(
                                    effect = effect,
                                    keyBgColor = keyBgColor,
                                    boardBgColor = boardBgColor,
                                    keyTextColor = keyTextColor,
                                )
                            }
                        }
                    }

                    item(key = "motionIntensity") {
                        EffectLevelSliderCard(
                            title = "运动程度",
                            value = liveMotionIntensity,
                            valueRange = KeyboardEffectConfig.MIN_MOTION_INTENSITY..KeyboardEffectConfig.MAX_MOTION_INTENSITY,
                            enabled = state.effectsEnabled && selectedMotion != KeyMotionEffect.NONE,
                            onValueChange = { liveMotionIntensity = it },
                            onCommit = {
                                model.setKeyMotionIntensity(it)
                                liveMotionIntensity = it
                            },
                        )
                    }

                    item(key = "boardHeader") {
                        Column {
                            Spacer(modifier = Modifier.height(12.dp))
                            // 2. 键盘颜色效果 (Background / Board Color Effect)
                            EffectSectionHeaderWithColorButton(
                                title = "键盘颜色效果",
                                subtitle = selectedBoard.title,
                                paletteColors = boardPaletteColors,
                                expanded = colorButtonExpanded(ColorTarget.BOARD),
                                onColorClick = { showColorTarget(ColorTarget.BOARD) },
                            )
                            // 双栏时调色条在左栏，这里不重复一套
                            if (!twoPane) {
                                InlineEffectColorBar(
                                    mode = state.boardEffectColorMode,
                                    presetId = state.boardEffectColorPreset,
                                    customColors = state.boardEffectCustomColors,
                                    themePrimary = tokens.candidateHighlight,
                                    onModeChange = model::setBoardEffectColorMode,
                                    onPresetChange = {
                                        model.setBoardEffectColorMode(EffectColorMode.PRESET)
                                        model.setBoardEffectColorPreset(it)
                                    },
                                    onCustomColorsChange = {
                                        model.setBoardEffectColorMode(EffectColorMode.CUSTOM)
                                        model.setBoardEffectCustomColors(it)
                                    },
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                        }
                    }
                    items(
                        items = boardRows,
                        key = { row -> "board_row_${row.first().id}" },
                    ) { rowItems ->
                        EffectCardRow(
                            rowItems = rowItems,
                            columns = columns,
                            bottomSpacing = if (rowItems !== boardRows.last()) 12.dp else 0.dp,
                        ) { effect ->
                            val isSelected = state.effectsEnabled && selectedBoard == effect
                            EffectOptionCard(
                                title = effect.title,
                                selected = isSelected,
                                boardBgColor = boardBgColor,
                                onClick = {
                                    if (!state.effectsEnabled && effect != BoardColorEffect.NONE) {
                                        model.setEffectsEnabled(true)
                                    }
                                    model.setBoardColorEffect(effect.id)
                                },
                            ) {
                                BoardColorEffectMiniPreview(
                                    effect = effect,
                                    paletteColors = boardPaletteColors,
                                    keyBgColor = keyBgColor,
                                    boardBgColor = boardBgColor,
                                    keyTextColor = keyTextColor,
                                )
                            }
                        }
                    }

                    item(key = "boardScale") {
                        EffectLevelSliderCard(
                            title = "效果大小",
                            value = liveBoardScale,
                            valueRange = KeyboardEffectConfig.MIN_BOARD_EFFECT_SCALE..KeyboardEffectConfig.MAX_BOARD_EFFECT_SCALE,
                            enabled = state.effectsEnabled && selectedBoard != BoardColorEffect.NONE,
                            onValueChange = { liveBoardScale = it },
                            onCommit = {
                                model.setBoardEffectScale(it)
                                liveBoardScale = it
                            },
                        )
                    }

                    item(key = "keyHeader") {
                        Column {
                            Spacer(modifier = Modifier.height(12.dp))
                            // 3. 按键颜色效果 (Key Color Effect)
                            EffectSectionHeaderWithColorButton(
                                title = "按键颜色效果",
                                subtitle = selectedKey.title,
                                paletteColors = keyPaletteColors,
                                expanded = colorButtonExpanded(ColorTarget.KEY),
                                onColorClick = { showColorTarget(ColorTarget.KEY) },
                            )
                            // 双栏时调色条在左栏，这里不重复一套
                            if (!twoPane) {
                                InlineEffectColorBar(
                                    mode = state.keyEffectColorMode,
                                    presetId = state.keyEffectColorPreset,
                                    customColors = state.keyEffectCustomColors,
                                    themePrimary = tokens.candidateHighlight,
                                    onModeChange = model::setKeyEffectColorMode,
                                    onPresetChange = {
                                        model.setKeyEffectColorMode(EffectColorMode.PRESET)
                                        model.setKeyEffectColorPreset(it)
                                    },
                                    onCustomColorsChange = {
                                        model.setKeyEffectColorMode(EffectColorMode.CUSTOM)
                                        model.setKeyEffectCustomColors(it)
                                    },
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                        }
                    }
                    items(
                        items = keyRows,
                        key = { row -> "key_row_${row.first().id}" },
                    ) { rowItems ->
                        EffectCardRow(
                            rowItems = rowItems,
                            columns = columns,
                            bottomSpacing = if (rowItems !== keyRows.last()) 12.dp else 0.dp,
                        ) { effect ->
                            val isSelected = state.effectsEnabled && selectedKey == effect
                            EffectOptionCard(
                                title = effect.title,
                                selected = isSelected,
                                boardBgColor = boardBgColor,
                                onClick = {
                                    if (!state.effectsEnabled && effect != KeyColorEffect.NONE) {
                                        model.setEffectsEnabled(true)
                                    }
                                    model.setKeyColorEffect(effect.id)
                                },
                            ) {
                                KeyColorEffectMiniPreview(
                                    effect = effect,
                                    paletteColors = keyPaletteColors,
                                    keyBgColor = keyBgColor,
                                    boardBgColor = boardBgColor,
                                    keyTextColor = keyTextColor,
                                )
                            }
                        }
                    }

                    // 贴图效果专用：大小滑块 + 贴图池选择器，只有选了「趣味贴图」才出现
                    if (selectedKey == KeyColorEffect.STICKER) {
                        item(key = "stickerScale") {
                            EffectLevelSliderCard(
                                title = "贴图大小",
                                value = liveStickerScale,
                                valueRange = KeyboardEffectConfig.MIN_STICKER_SCALE..KeyboardEffectConfig.MAX_STICKER_SCALE,
                                enabled = state.effectsEnabled,
                                onValueChange = { liveStickerScale = it },
                                onCommit = {
                                    model.setKeyStickerScale(it)
                                    liveStickerScale = it
                                },
                            )
                        }
                        item(key = "stickerPicker") {
                            KeyStickerPickerCard(state = state, model = model)
                        }
                    }

                    // 末尾留白：滚动视口已用 imePadding 随键盘缩
                    item(key = "tailSpacer") {
                        Spacer(modifier = Modifier.height(28.dp))
                    }
                }
            }
        }
    }

    Column(
        modifier = modifier.fillMaxSize(),
    ) {
        if (twoPane) {
            // 宽屏双栏：左侧常驻总开关与实时预览，右侧单独滚特效卡片
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                horizontalArrangement = Arrangement.spacedBy(TWO_PANE_GAP),
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(top = paneTop + 8.dp)
                        .verticalScroll(leftPaneScroll),
                ) {
                    PreviewHeaderSection(showColorButton = false)
                    Spacer(modifier = Modifier.height(12.dp))
                    // 双栏时两套调色板常驻左侧，不用点彩虹按钮弹出
                    SettingsCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            // 顶部切换：键盘颜色效果 vs 按键颜色效果
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MiuixTheme.colorScheme.background)
                                    .padding(3.dp),
                            ) {
                                ColorTarget.entries.forEach { item ->
                                    val selected = activeColorTarget == item
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(if (selected) MiuixTheme.colorScheme.primary else Color.Transparent)
                                            .clickable { activeColorTarget = item }
                                            .padding(vertical = 7.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = item.label,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = if (selected) Color.White else MiuixTheme.colorScheme.onSurface,
                                        )
                                    }
                                }
                            }

                            if (activeColorTarget == ColorTarget.BOARD) {
                                InlineEffectColorBar(
                                    mode = state.boardEffectColorMode,
                                    presetId = state.boardEffectColorPreset,
                                    customColors = state.boardEffectCustomColors,
                                    themePrimary = tokens.candidateHighlight,
                                    onModeChange = model::setBoardEffectColorMode,
                                    onPresetChange = {
                                        model.setBoardEffectColorMode(EffectColorMode.PRESET)
                                        model.setBoardEffectColorPreset(it)
                                    },
                                    onCustomColorsChange = {
                                        model.setBoardEffectColorMode(EffectColorMode.CUSTOM)
                                        model.setBoardEffectCustomColors(it)
                                    },
                                )
                            } else {
                                InlineEffectColorBar(
                                    mode = state.keyEffectColorMode,
                                    presetId = state.keyEffectColorPreset,
                                    customColors = state.keyEffectCustomColors,
                                    themePrimary = tokens.candidateHighlight,
                                    onModeChange = model::setKeyEffectColorMode,
                                    onPresetChange = {
                                        model.setKeyEffectColorMode(EffectColorMode.PRESET)
                                        model.setKeyEffectColorPreset(it)
                                    },
                                    onCustomColorsChange = {
                                        model.setKeyEffectColorMode(EffectColorMode.CUSTOM)
                                        model.setKeyEffectCustomColors(it)
                                    },
                                )
                            }
                        }
                    }
                }
                EffectList(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .imePadding(),
                    topPadding = paneTop + 8.dp,
                )
            }
        } else {
            if (!imeVisible) {
                PreviewHeaderSection(showColorButton = true)
            }
            EffectList(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .imePadding(),
            )
        }
    }
}

/**
 * 顶部总开关胶囊条（还原 Keys Cafe 的 On/Off 开关横条风格）。
 */
@Composable
private fun EffectMasterSwitchBar(
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
) {
    val primary = MiuixTheme.colorScheme.primary
    val containerColor = if (enabled) {
        primary.copy(alpha = 0.16f)
    } else {
        MiuixTheme.colorScheme.surfaceContainer
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(26.dp))
            .background(containerColor)
            .clickable { onEnabledChange(!enabled) }
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = if (enabled) "开启" else "关闭",
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) primary else MiuixTheme.colorScheme.onSurface,
        )
        GlassSwitch(
            checked = enabled,
            onCheckedChange = onEnabledChange,
            surfaceColor = containerColor.compositeOver(MiuixTheme.colorScheme.background),
        )
    }
}

/**
 * 顶部实时动画预览窗口 + 右侧彩色调色圆钮（还原截图布局）。
 *
 * 自动每 720ms 模拟按压一次中央「A」键，同时支持用户手指直接点击触发。
 */
@Composable
private fun LiveEffectPreviewHeader(
    config: KeyboardEffectConfig,
    boardBgColor: Int,
    keyBgColor: Int,
    keyPressedColor: Int,
    keyStrokeColor: Int,
    keyTextColor: Int,
    themePrimaryColor: Int,
    cornerRadiusDp: Float,
    keyShadowEnabled: Boolean = true,
    colorPanelExpanded: Boolean,
    onToggleColorPanel: () -> Unit,
    showColorButton: Boolean = true,
) {
    val density = LocalDensity.current.density
    val controller = remember { KeyboardEffectController() }
    val renderer = remember { PreviewNativeEffectRenderer() }
    var frameTick by remember { mutableLongStateOf(0L) }
    var autoPressed by remember { mutableStateOf(false) }
    var autoStepIndex by remember { mutableIntStateOf(0) }
    // 每次触发按键动画时自增，用来唤醒逐帧推进循环
    var animTrigger by remember { mutableIntStateOf(0) }

    // 同步最新配置到控制器
    controller.config = config
    if (!config.enabled) {
        controller.clear()
    }

    // 主题色随时会换，自动演示循环里要读最新值而不是启动时捕获的那份
    val latestThemePrimary by rememberUpdatedState(themePrimaryColor)

    // 标签页不在屏上时不跑演示：隐藏页还留在组合里，循环照转只是白耗电与主线程
    val tabActive = LocalTabActive.current

    // 周期性自动触发按键动画（参考 Keys Cafe 的 700ms IntervalExecutor）
    LaunchedEffect(
        tabActive,
        config.enabled,
        config.boardEffect,
        config.keyEffect,
        config.motionEffect,
        config.boardColorMode,
        config.boardColorPreset,
        config.boardCustomColors,
        config.keyColorMode,
        config.keyColorPreset,
        config.keyCustomColors,
    ) {
        if (!config.enabled || !tabActive) {
            autoPressed = false
            return@LaunchedEffect
        }
        val offsets = arrayOf(
            0f to 0f,
            0.35f to -0.25f,
            -0.35f to 0.25f,
            0.28f to 0.30f,
            -0.28f to -0.28f,
        )
        while (isActive) {
            val (rx, ry) = offsets[autoStepIndex % offsets.size]
            autoStepIndex++
            val bw = 220f * density
            val bh = 128f * density
            val kw = PREVIEW_KEY_DP * density
            val kh = PREVIEW_KEY_DP * density
            val cx = bw * 0.5f
            val cy = bh * 0.5f
            val tx = cx + rx * kw * 0.4f
            val ty = cy + ry * kh * 0.4f
            autoPressed = true
            controller.onKeyDown(
                keyId = PREVIEW_KEY_ID,
                keyCenterX = cx,
                keyCenterY = cy,
                touchX = tx,
                touchY = ty,
                keyWidth = kw,
                keyHeight = kh,
                themePrimary = latestThemePrimary,
                nowMs = SystemClock.uptimeMillis(),
            )
            animTrigger++
            delay(130L)
            autoPressed = false
            controller.onKeyUp(PREVIEW_KEY_ID)
            delay(620L)
        }
    }

    // 逐帧推进特效：跟着屏幕刷新率走（不固定步长，否则高刷上会看出跳帧），没有动画在跑就退出循环
    LaunchedEffect(config.enabled, animTrigger, tabActive) {
        if (!config.enabled || !tabActive) return@LaunchedEffect
        while (isActive) {
            var animating = false
            withFrameMillis { frameMs ->
                animating = controller.step(SystemClock.uptimeMillis())
                frameTick = frameMs
            }
            if (!animating) break
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        // 中央迷你键盘预览框
        Box(
            modifier = Modifier
                .width(228.dp)
                .height(132.dp)
                .shadow(
                    elevation = 8.dp,
                    shape = RoundedCornerShape(18.dp),
                    ambientColor = Color.Black.copy(alpha = 0.18f),
                    spotColor = Color.Black.copy(alpha = 0.22f),
                )
                .clip(RoundedCornerShape(18.dp))
                .pointerInput(themePrimaryColor) {
                    detectTapGestures(
                        onPress = { offset ->
                            val bw = size.width.toFloat()
                            val bh = size.height.toFloat()
                            val kw = PREVIEW_KEY_DP * density
                            val kh = PREVIEW_KEY_DP * density
                            val cx = bw * 0.5f
                            val cy = bh * 0.5f
                            autoPressed = true
                            controller.onKeyDown(
                                keyId = PREVIEW_KEY_ID,
                                keyCenterX = cx,
                                keyCenterY = cy,
                                touchX = offset.x,
                                touchY = offset.y,
                                keyWidth = kw,
                                keyHeight = kh,
                                themePrimary = themePrimaryColor,
                                nowMs = SystemClock.uptimeMillis(),
                            )
                            animTrigger++
                            frameTick = SystemClock.uptimeMillis()
                            tryAwaitRelease()
                            autoPressed = false
                            controller.onKeyUp(PREVIEW_KEY_ID)
                            frameTick = SystemClock.uptimeMillis()
                        },
                    )
                },
        ) {
            ComposeCanvas(modifier = Modifier.fillMaxSize()) {
                // 读取 frameTick 触发每帧重绘
                val unusedTick = frameTick
                val nowMs = SystemClock.uptimeMillis()
                val bw = size.width
                val bh = size.height
                val boardCorner = 18f * density
                val keySize = PREVIEW_KEY_DP * density
                val keyLeft = (bw - keySize) * 0.5f
                val keyTop = (bh - keySize) * 0.5f
                val keyCorner = (cornerRadiusDp * density).coerceIn(6f * density, 20f * density)

                drawIntoCanvas { composeCanvas ->
                    val canvas = composeCanvas.nativeCanvas
                    renderer.drawPreview(
                        canvas = canvas,
                        controller = controller,
                        boardWidth = bw,
                        boardHeight = bh,
                        boardCornerPx = boardCorner,
                        boardBgColor = boardBgColor or (0xFF shl 24),
                        keyLeft = keyLeft,
                        keyTop = keyTop,
                        keyRight = keyLeft + keySize,
                        keyBottom = keyTop + keySize,
                        keyCornerPx = keyCorner,
                        keyBgColor = keyBgColor,
                        keyPressedColor = keyPressedColor,
                        keyStrokeColor = keyStrokeColor,
                        keyTextColor = keyTextColor,
                        keyShadowEnabled = keyShadowEnabled,
                        pressed = autoPressed,
                        density = density,
                        nowMs = nowMs + (unusedTick and 0L),
                        // 预览里的键比真键盘大，特效按同样倍数放大才和真键盘上的观感一致
                        boardEffectScale = config.boardEffectScale * (PREVIEW_KEY_DP / IME_KEY_DP),
                        stickerScale = config.stickerScale,
                    )
                }
            }
        }

        // 右侧彩虹调色圆钮（与截图位置一致）；双栏时调色板常驻左栏，不需要它
        if (showColorButton) RainbowColorCircleButton(
            selected = colorPanelExpanded,
            onClick = onToggleColorPanel,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 8.dp, end = 8.dp),
        )
    }
}

/**
 * 截图右上角同款彩虹渐变圆形调色按钮。
 */
@Composable
private fun RainbowColorCircleButton(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val rainbowColors = remember {
        listOf(
            Color(0xFFFF5252),
            Color(0xFFFFAB40),
            Color(0xFFFFEB3B),
            Color(0xFF69F0AE),
            Color(0xFF40C4FF),
            Color(0xFF7C4DFF),
            Color(0xFFFF4081),
            Color(0xFFFF5252),
        )
    }
    Box(
        modifier = modifier
            .size(36.dp)
            .shadow(4.dp, CircleShape)
            .clip(CircleShape)
            .background(Brush.sweepGradient(rainbowColors))
            .border(
                width = if (selected) 2.5.dp else 1.5.dp,
                color = if (selected) MiuixTheme.colorScheme.primary else Color.White.copy(alpha = 0.85f),
                shape = CircleShape,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        // 内部柔光高光，增强球体质感
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.42f),
                            Color.Transparent,
                        ),
                        radius = 40f,
                    ),
                ),
        )
    }
}

/**
 * 分类标题行。
 */
@Composable
private fun EffectSectionHeader(
    title: String,
    subtitle: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = MiuixTheme.colorScheme.onSurface,
        )
        Text(
            text = subtitle,
            fontSize = 13.sp,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
        )
    }
}

/**
 * 带调色预览胶囊的分类标题行（供键盘颜色效果与按键颜色效果使用）。
 *
 * `expanded` 为真时胶囊高亮，表示调色面板正展开在该类别上。
 */
@Composable
private fun EffectSectionHeaderWithColorButton(
    title: String,
    subtitle: String,
    paletteColors: IntArray,
    expanded: Boolean,
    onColorClick: () -> Unit,
) {
    val primary = MiuixTheme.colorScheme.primary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Text(
                text = "· $subtitle",
                fontSize = 13.sp,
                color = MiuixTheme.colorScheme.onBackgroundVariant,
            )
        }
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(14.dp))
                .background(
                    if (expanded) {
                        primary.copy(alpha = 0.14f)
                    } else {
                        MiuixTheme.colorScheme.surfaceContainer
                    },
                )
                .then(
                    if (expanded) {
                        Modifier.border(1.5.dp, primary, RoundedCornerShape(14.dp))
                    } else {
                        Modifier
                    },
                )
                .clickable(onClick = onColorClick)
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            for (i in 0 until minOf(4, paletteColors.size)) {
                Box(
                    modifier = Modifier
                        .size(11.dp)
                        .clip(CircleShape)
                        .background(Color(paletteColors[i])),
                )
            }
            Spacer(modifier = Modifier.width(2.dp))
            Text(
                text = "调色",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = primary,
            )
        }
    }
}

/**
 * 内联快捷调色条：第一行是「跟随主题 / 自选 / 当前预设 / 全部预设」。
 *
 * 12 套预设默认收起，只露当前选中的那一套，展开后按三列等宽铺开。
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun InlineEffectColorBar(
    mode: String,
    presetId: String,
    customColors: List<Int>,
    themePrimary: Int,
    onModeChange: (String) -> Unit,
    onPresetChange: (String) -> Unit,
    onCustomColorsChange: (List<Int>) -> Unit,
) {
    var presetsExpanded by rememberSaveable { mutableStateOf(false) }
    val currentPreset = EffectColorPresets.byId(presetId)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // 这一行放不下就折到下一行，不横向裁掉「全部预设」按钮
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ColorModeChip(
                label = "跟随主题",
                colors = EffectColorPresets.buildMonochromaticPalette(themePrimary),
                selected = mode == EffectColorMode.THEME,
                onClick = { onModeChange(EffectColorMode.THEME) },
            )
            ColorModeChip(
                label = "自选",
                colors = EffectColorPresets.customPalette(customColors, themePrimary),
                selected = mode == EffectColorMode.CUSTOM,
                onClick = { onModeChange(EffectColorMode.CUSTOM) },
            )
            // 收起时只露当前选中的那套预设，点它就切回预设模式
            ColorModeChip(
                label = currentPreset.name,
                colors = currentPreset.colors,
                selected = mode == EffectColorMode.PRESET,
                onClick = { onPresetChange(currentPreset.id) },
            )
            ColorModeChip(
                label = if (presetsExpanded) "收起预设" else "全部预设",
                colors = currentPreset.colors,
                selected = presetsExpanded,
                showColors = false,
                onClick = { presetsExpanded = !presetsExpanded },
            )
        }

        // 展开后的 12 套预设：三列等宽，每行都对得齐
        AnimatedVisibility(
            visible = presetsExpanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                EffectColorPresets.presets.chunked(3).forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        row.forEach { preset ->
                            PresetChip(
                                name = preset.name,
                                colors = preset.colors,
                                selected = mode == EffectColorMode.PRESET && presetId == preset.id,
                                onClick = { onPresetChange(preset.id) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        repeat(3 - row.size) { Spacer(modifier = Modifier.weight(1f)) }
                    }
                }
            }
        }

        // 选中「自选」时展开自选颜色编辑
        AnimatedVisibility(
            visible = mode == EffectColorMode.CUSTOM,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            CustomPaletteEditor(
                colors = customColors,
                onColorsChange = onCustomColorsChange,
            )
        }
    }
}

@Composable
private fun ColorModeChip(
    label: String,
    colors: IntArray,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showColors: Boolean = true,
) {
    val primary = MiuixTheme.colorScheme.primary
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(
                if (selected) primary.copy(alpha = 0.14f) else MiuixTheme.colorScheme.surfaceContainer,
            )
            .border(
                width = if (selected) 1.5.dp else 0.5.dp,
                color = if (selected) primary else MiuixTheme.colorScheme.outline.copy(alpha = 0.35f),
                shape = RoundedCornerShape(18.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        // 四色迷你圆环/色带
        if (showColors) {
            Row(horizontalArrangement = Arrangement.spacedBy((-3).dp)) {
                for (i in 0 until minOf(4, colors.size)) {
                    Box(
                        modifier = Modifier
                            .size(13.dp)
                            .clip(CircleShape)
                            .background(Color(colors[i]))
                            .border(0.8.dp, Color.White.copy(alpha = 0.7f), CircleShape),
                    )
                }
            }
        }
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) primary else MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

/**
 * 展开后的一格预设：四色圆点在上、名字在下，等宽时各行都对得齐。
 */
@Composable
private fun PresetChip(
    name: String,
    colors: IntArray,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val primary = MiuixTheme.colorScheme.primary
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(
                if (selected) primary.copy(alpha = 0.14f) else MiuixTheme.colorScheme.surfaceContainer,
            )
            .border(
                width = if (selected) 1.5.dp else 0.5.dp,
                color = if (selected) primary else MiuixTheme.colorScheme.outline.copy(alpha = 0.35f),
                shape = RoundedCornerShape(14.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy((-3).dp)) {
            for (i in 0 until minOf(4, colors.size)) {
                Box(
                    modifier = Modifier
                        .size(13.dp)
                        .clip(CircleShape)
                        .background(Color(colors[i]))
                        .border(0.8.dp, Color.White.copy(alpha = 0.7f), CircleShape),
                )
            }
        }
        Text(
            text = name,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) primary else MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

/**
 * 自选颜色编辑：最多四种颜色，点色块选中，再用与外观页同一个颜色行改它。
 */
@Composable
private fun CustomPaletteEditor(
    colors: List<Int>,
    onColorsChange: (List<Int>) -> Unit,
) {
    val committed = colors.ifEmpty { listOf(EffectColorPresets.DEFAULT_BOARD_CUSTOM_COLOR) }
    // 拖动期间只在本地预览，停顿后才写设置
    var pending by remember(colors) { mutableStateOf(committed) }
    var selectedIndex by remember { mutableIntStateOf(0) }
    val index = selectedIndex.coerceIn(0, pending.lastIndex)
    val current = pending[index]
    LaunchedEffect(pending) {
        if (pending != committed) {
            delay(120L)
            onColorsChange(pending)
        }
    }
    fun replaceCurrent(color: Int) {
        pending = pending.toMutableList().also { it[index] = color or (0xFF shl 24) }
    }
    val outline = MiuixTheme.colorScheme.onBackgroundVariant

    SettingsCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 2.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "自选颜色，最多 ${EffectColorPresets.MAX_CUSTOM_COLORS} 种",
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onBackgroundVariant,
                )
                if (pending.size > 1) {
                    Text(
                        text = "去掉这个颜色",
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                pending = pending.filterIndexed { i, _ -> i != index }
                                selectedIndex = (index - 1).coerceAtLeast(0)
                            }
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }
            }
            // 已选的颜色，选中的那个描粗边；没满四种时末尾是「＋」
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                pending.forEachIndexed { i, c ->
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color(c))
                            .border(
                                width = if (i == index) 2.5.dp else 1.dp,
                                color = if (i == index) MiuixTheme.colorScheme.onSurface else Color.White.copy(alpha = 0.6f),
                                shape = CircleShape,
                            )
                            .clickable { selectedIndex = i },
                    )
                }
                if (pending.size < EffectColorPresets.MAX_CUSTOM_COLORS) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .border(1.dp, outline.copy(alpha = 0.6f), CircleShape)
                            .clickable {
                                pending = pending + shiftHue(current, 60f)
                                selectedIndex = pending.lastIndex
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(text = "＋", fontSize = 16.sp, color = outline)
                    }
                }
            }
            // 改当前选中的那个颜色：沿用外观页的预设圆点与内联取色器，左右不留白好跟上一行对齐
            AppearanceColorRow(
                selected = current,
                showFollow = false,
                onSelect = { replaceCurrent(it) },
                contentInset = 0.dp,
                presets = effectColorPresets,
            )
        }
    }
}

/** 把颜色的色相转一个角度，新加的颜色和上一个错开。 */
private fun shiftHue(color: Int, degrees: Float): Int {
    val out = FloatArray(3)
    android.graphics.Color.colorToHSV(color, out)
    out[0] = (out[0] + degrees) % 360f
    return android.graphics.Color.HSVToColor(out)
}

/**
 * 特效幅度类滑块卡片（运动程度 / 效果大小）：拖动期间只改本地值，抬手才落盘。
 */
@Composable
private fun EffectLevelSliderCard(
    title: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
    onCommit: (Float) -> Unit,
    summary: String = "",
) {
    val primary = MiuixTheme.colorScheme.primary
    SettingsCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.5f),
                )
                Text(
                    text = "${(value * 100f).roundToInt()}%",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = primary.copy(alpha = if (enabled) 1f else 0.4f),
                )
            }
            if (summary.isNotEmpty()) {
                Text(
                    text = summary,
                    fontSize = 11.sp,
                    color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Slider(
                value = value,
                onValueChange = onValueChange,
                onValueChangeFinished = { onCommit(value) },
                valueRange = valueRange,
                enabled = enabled,
                colors = themeSliderColors(),
            )
        }
    }
}

/**
 * 趣味贴图的贴图池：预设 emoji 多选 + 从相册导入的自选图片。
 */
@Composable
private fun KeyStickerPickerCard(
    state: SettingsUiState,
    model: SettingsModel,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val primary = MiuixTheme.colorScheme.primary
    val imageNames = state.keyStickerImageNames
    var importing by remember { mutableStateOf(false) }
    var showEmojiInput by remember { mutableStateOf(false) }

    if (showEmojiInput) {
        StickerEmojiInputDialog(
            onDismiss = { showEmojiInput = false },
            onConfirm = { value ->
                model.addKeyStickerEmoji(value)
                showEmojiInput = false
            },
        )
    }

    val pickImages = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(MAX_STICKER_PICK),
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        importing = true
        scope.launch {
            val names = withContext(Dispatchers.IO) { saveStickerImages(context, uris) }
            importing = false
            model.addKeyStickerImages(names)
        }
    }

    SettingsCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "贴图库",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Text(
                    text = "共 ${state.keyStickerEmojis.size + imageNames.size} 张",
                    fontSize = 12.sp,
                    color = primary,
                )
            }
            Spacer(modifier = Modifier.height(10.dp))

            // 预设 emoji 两行，第三行开头是「＋」，点开可以输入任意 emoji
            val customEmojis = state.keyStickerEmojis.filter { it !in EffectStickerPresets.emojis }
            StickerEmojiGrid(
                emojis = EffectStickerPresets.emojis,
                selected = state.keyStickerEmojis,
                onToggle = model::toggleKeyStickerEmoji,
            )
            StickerEmojiGrid(
                emojis = customEmojis,
                selected = state.keyStickerEmojis,
                onToggle = model::toggleKeyStickerEmoji,
                leading = {
                    StickerAddTile(onClick = { showEmojiInput = true }, modifier = Modifier.weight(1f))
                },
            )

            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "自选贴图",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Text(
                    text = if (importing) "正在导入…" else "$MAX_STICKER_PICK 张以内",
                    fontSize = 11.sp,
                    color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                imageNames.forEach { name ->
                    val bitmap = rememberStickerThumbnail(ZgSettings.stickerDir(context), name)
                    val shape = RoundedCornerShape(12.dp)
                    Box(modifier = Modifier.size(60.dp)) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(shape)
                                .background(MiuixTheme.colorScheme.surfaceContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (bitmap != null) {
                                Image(
                                    bitmap = bitmap,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(shape),
                                )
                            } else {
                                Text(text = "?", fontSize = 18.sp)
                            }
                        }
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .offset(x = 5.dp, y = (-5).dp)
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.72f))
                                .clickable { model.removeKeyStickerImage(name) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(text = "×", fontSize = 12.sp, color = Color.White)
                        }
                    }
                }
                // 添加按钮
                Box(
                    modifier = Modifier
                        .size(60.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(primary.copy(alpha = 0.12f))
                        .border(1.dp, primary.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                        .clickable(enabled = !importing) {
                            pickImages.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = "＋", fontSize = 22.sp, fontWeight = FontWeight.Medium, color = primary)
                }
            }
        }
    }
}

/**
 * 自选贴图缩略图的进程内缓存，滚出视口再滚回来不必重新解码。
 */
private val stickerThumbCache = HashMap<String, ImageBitmap?>()

/**
 * 取一张自选贴图的缩略图：命中缓存直接给，否则在 IO 线程采样解码。
 *
 * 缓存键带上文件长度与修改时间——主题预设（.77ime）会按文件名整份替换贴图，
 * 只按路径缓存会显示上一套主题的小图。
 */
@Composable
private fun rememberStickerThumbnail(dir: File, name: String): ImageBitmap? {
    val file = remember(dir, name) { File(dir, name) }
    val cacheKey = remember(dir, name, file.length(), file.lastModified()) {
        "${file.absolutePath}|${file.length()}|${file.lastModified()}"
    }
    var thumb by remember(cacheKey) { mutableStateOf(stickerThumbCache[cacheKey]) }
    LaunchedEffect(cacheKey) {
        if (thumb != null) return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) { decodeStickerThumbnail(file.absolutePath) }
        if (loaded != null && stickerThumbCache.size < STICKER_THUMB_CACHE_MAX) {
            stickerThumbCache[cacheKey] = loaded
        }
        thumb = loaded
    }
    return thumb
}

/** 按最长边 [STICKER_THUMB_PX] 采样解码贴图缩略图。 */
private fun decodeStickerThumbnail(path: String): ImageBitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    var sample = 1
    while (bounds.outWidth / sample > STICKER_THUMB_PX || bounds.outHeight / sample > STICKER_THUMB_PX) {
        sample *= 2
    }
    BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
}.getOrNull()

/**
 * 贴图库里的一排 emoji 格子，最多 [STICKER_EMOJI_COLUMNS] 列；[leading] 占第一行第一格。
 */
@Composable
private fun StickerEmojiGrid(
    emojis: List<String>,
    selected: List<String>,
    onToggle: (String) -> Unit,
    leading: (@Composable RowScope.() -> Unit)? = null,
) {
    // 第一格让给 leading 时，其余 emoji 一行少放一个
    val slots = remember(emojis, leading != null) {
        val tokens = (if (leading != null) listOf<String?>(null) else emptyList()) + emojis
        tokens.chunked(STICKER_EMOJI_COLUMNS)
    }
    slots.forEach { row ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            row.forEach { emoji ->
                if (emoji == null) {
                    leading?.invoke(this)
                } else {
                    StickerEmojiTile(
                        emoji = emoji,
                        selected = emoji in selected,
                        onClick = { onToggle(emoji) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            // 补齐最后一行，格子才不会被撑大
            repeat(STICKER_EMOJI_COLUMNS - row.size) {
                Spacer(modifier = Modifier.weight(1f))
            }
        }
    }
}

/** 贴图库里的单个 emoji 格子。 */
@Composable
private fun StickerEmojiTile(
    emoji: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val primary = MiuixTheme.colorScheme.primary
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(shape)
            .background(
                if (selected) {
                    primary.copy(alpha = 0.18f)
                } else {
                    MiuixTheme.colorScheme.surfaceContainer
                },
            )
            .then(
                if (selected) {
                    Modifier.border(1.6.dp, primary, shape)
                } else {
                    Modifier
                },
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = emoji, fontSize = 19.sp)
    }
}

/** 贴图库里的「＋」格子，点开输入任意 emoji。 */
@Composable
private fun StickerAddTile(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val primary = MiuixTheme.colorScheme.primary
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(shape)
            .background(primary.copy(alpha = 0.10f))
            .border(1.dp, primary.copy(alpha = 0.45f), shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = "＋", fontSize = 20.sp, fontWeight = FontWeight.Medium, color = primary)
    }
}

/** 输入任意 emoji 的小弹窗，确认后进贴图池。 */
@Composable
private fun StickerEmojiInputDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val primary = MiuixTheme.colorScheme.primary
    var text by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onDismiss) {
        SettingsCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "加一个 emoji",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Text(
                    text = "输入任意 emoji，确认后进贴图池",
                    fontSize = 11.sp,
                    color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MiuixTheme.colorScheme.surfaceContainer)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    BasicTextField(
                        value = text,
                        onValueChange = { value ->
                            text = value.filterNot { it == '\n' || it == '\r' }.take(STICKER_EMOJI_MAX_LENGTH)
                        },
                        singleLine = true,
                        textStyle = TextStyle(
                            fontSize = 22.sp,
                            color = MiuixTheme.colorScheme.onSurface,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "取消",
                        modifier = Modifier
                            .clickable(onClick = onDismiss)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        fontSize = 14.sp,
                        color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                    )
                    Text(
                        text = "确定",
                        modifier = Modifier
                            .clickable { onConfirm(text) }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = primary,
                    )
                }
            }
        }
    }
}

/**
 * 把相册挑出来的图片压到 [STICKER_SAVE_PX] 以内存进贴图目录，返回存下来的文件名。
 */
private fun saveStickerImages(context: Context, uris: List<Uri>): List<String> {
    val dir = ZgSettings.stickerDir(context)
    if (!dir.exists() && !dir.mkdirs()) return emptyList()
    val saved = ArrayList<String>(uris.size)
    val stamp = System.currentTimeMillis()
    uris.forEachIndexed { index, uri ->
        val bitmap = runCatching {
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
        }.getOrNull() ?: return@forEachIndexed
        val scaled = scaleSticker(bitmap, STICKER_SAVE_PX)
        val name = "sticker_${stamp}_$index.png"
        val written = runCatching {
            File(dir, name).outputStream().use { out ->
                scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }.getOrDefault(false)
        if (scaled !== bitmap) bitmap.recycle()
        if (written) saved.add(name)
    }
    return saved
}

/** 等比缩到最长边 [maxPx] 以内，本来就够小就原样返回。 */
private fun scaleSticker(bitmap: Bitmap, maxPx: Int): Bitmap {
    val longest = maxOf(bitmap.width, bitmap.height)
    if (longest <= maxPx || longest <= 0) return bitmap
    val ratio = maxPx.toFloat() / longest
    val width = (bitmap.width * ratio).toInt().coerceAtLeast(1)
    val height = (bitmap.height * ratio).toInt().coerceAtLeast(1)
    return Bitmap.createScaledBitmap(bitmap, width, height, true)
}

/** 特效网格每行卡片数。 */
private const val EFFECT_CARD_GRID_COLUMNS = 3

/** 宽屏下特效网格最多排几列。 */
private const val EFFECT_CARD_GRID_MAX_COLUMNS = 5

/** 特效网格左右留白。 */
private val EFFECT_CARD_GRID_PADDING = 12.dp

/** 宽屏下每张特效卡片的最小宽度。 */
private val EFFECT_CARD_MIN_WIDTH = 130.dp

/** 特效缩略图共享时钟的刷新间隔（约 30fps），兼顾流畅度与低端机 GPU/CPU 负担。 */
private const val EFFECT_THUMB_FRAME_MS = 32L

/** 缩略图共享时钟（毫秒）：滚动和离屏时停表，避免每张卡片各自起 InfiniteTransition。 */
private val LocalEffectDemoClock = compositionLocalOf<LongState?> { null }

/** 虚线参考框的画笔效果，提到顶层避免每帧重分配。 */
private val MOTION_DASH_EFFECT = PathEffect.dashPathEffect(floatArrayOf(6f, 4f))

/** 单行特效卡片，直接作为 LazyColumn 条目参与按行虚拟化。 */
@Composable
private fun <T> EffectCardRow(
    rowItems: List<T>,
    columns: Int,
    bottomSpacing: androidx.compose.ui.unit.Dp,
    cardContent: @Composable (T) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = EFFECT_CARD_GRID_PADDING)
            .padding(bottom = bottomSpacing),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        for (i in 0 until columns) {
            Box(modifier = Modifier.weight(1f)) {
                if (i < rowItems.size) {
                    cardContent(rowItems[i])
                }
            }
        }
    }
}

/**
 * 单个特效选项卡片：圆角方卡 + 选中描边 + 右上角圆形对勾角标（还原截图样式）。
 */
@Composable
private fun EffectOptionCard(
    title: String,
    selected: Boolean,
    boardBgColor: Color,
    onClick: () -> Unit,
    previewContent: @Composable () -> Unit,
) {
    val primary = MiuixTheme.colorScheme.primary
    val cardShape = RoundedCornerShape(14.dp)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(0.95f),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 4.dp, end = 4.dp)
                .shadow(
                    elevation = if (selected) 4.dp else 1.5.dp,
                    shape = cardShape,
                    ambientColor = Color.Black.copy(alpha = 0.12f),
                    spotColor = Color.Black.copy(alpha = 0.16f),
                )
                .clip(cardShape)
                .background(boardBgColor.copy(alpha = 0.92f))
                .then(
                    if (selected) {
                        Modifier.border(2.2.dp, primary, cardShape)
                    } else {
                        Modifier.border(
                            0.8.dp,
                            MiuixTheme.colorScheme.outline.copy(alpha = 0.22f),
                            cardShape,
                        )
                    },
                )
                .clickable(onClick = onClick)
                .padding(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                previewContent()
            }
            Text(
                text = title,
                fontSize = 11.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) primary else MiuixTheme.colorScheme.onSurface.copy(alpha = 0.82f),
            )
        }

        // 右上角蓝色/主色圆形对勾角标（与截图一致）
        if (selected) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(primary)
                    .border(1.8.dp, Color.White, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                ComposeCanvas(modifier = Modifier.size(11.dp)) {
                    val w = size.width
                    val h = size.height
                    drawLine(
                        color = Color.White,
                        start = Offset(w * 0.16f, h * 0.54f),
                        end = Offset(w * 0.43f, h * 0.80f),
                        strokeWidth = 2.2.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = Color.White,
                        start = Offset(w * 0.43f, h * 0.80f),
                        end = Offset(w * 0.86f, h * 0.22f),
                        strokeWidth = 2.2.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }
            }
        }
    }
}

/**
 * 按键动作效果卡片缩略图：循环演示真实弹簧的按下与回弹。
 */
@Composable
private fun MotionEffectMiniPreview(
    effect: KeyMotionEffect,
    keyBgColor: Color,
    boardBgColor: Color,
    keyTextColor: Color,
) {
    val animationsOn = ValueAnimator.areAnimatorsEnabled()
    val poses = remember(effect) { motionDemoPoses(effect) }
    // 一轮只播到弹簧停稳，再停一小会儿
    val playMs = poses.size * MOTION_DEMO_FRAME_MS
    val cycleMs = playMs + MOTION_DEMO_GAP_MS
    val demoClock = if (animationsOn && effect != KeyMotionEffect.NONE) LocalEffectDemoClock.current else null
    val keyBgArgb = keyBgColor.toArgb()
    val keyTextArgb = keyTextColor.toArgb()
    val labelColor = remember(keyBgColor, boardBgColor, keyTextColor) {
        legibleLabelColor(keyBgColor.toArgb(), boardBgColor.toArgb(), keyTextColor.toArgb())
    }
    // 逐帧重绘时复用的画笔与矩形
    val paint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
    }
    val r = remember { RectF() }
    val shadowR = remember { RectF() }
    ComposeCanvas(modifier = Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val baseSize = minOf(w, h) * 0.62f
        val cx = w * 0.5f
        val cy = h * 0.5f
        val corner = baseSize * 0.20f

        // 原始键位参考虚影框（让跃起/偏移/缩放对比一目了然，参考截图第 2、3 格）
        if (effect != KeyMotionEffect.NONE) {
            drawRoundRect(
                color = keyTextColor.copy(alpha = 0.08f),
                topLeft = Offset(cx - baseSize * 0.5f, cy - baseSize * 0.5f),
                size = androidx.compose.ui.geometry.Size(baseSize, baseSize),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(corner, corner),
                style = Stroke(
                    width = 1.dp.toPx(),
                    pathEffect = MOTION_DASH_EFFECT,
                ),
            )
        }

        val demoMs = if (demoClock != null) {
            (demoClock.longValue % cycleMs).coerceAtMost(playMs)
        } else {
            MOTION_DEMO_PRESS_MS / 2
        }
        val pose = poses[(demoMs / MOTION_DEMO_FRAME_MS).toInt().coerceIn(0, poses.lastIndex)]

        drawIntoCanvas { composeCanvas ->
            val canvas = composeCanvas.nativeCanvas
            val s = canvas.save()
            canvas.translate(cx + pose.dxDp * density, cy + pose.dyDp * density)
            if (pose.rotDeg != 0f) canvas.rotate(pose.rotDeg)
            canvas.scale(pose.scale, pose.scale)

            val half = baseSize * 0.5f
            r.set(-half, -half, half, half)
            shadowR.set(-half, -half + 2.5f, half, half + 2.5f)
            paint.style = Paint.Style.FILL
            paint.color = 0x22000000
            canvas.drawRoundRect(shadowR, corner, corner, paint)

            paint.color = keyBgArgb
            canvas.drawRoundRect(r, corner, corner, paint)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.5f
            paint.color = (keyTextArgb and 0x00FFFFFF) or (0x22 shl 24)
            canvas.drawRoundRect(r, corner, corner, paint)

            paint.style = Paint.Style.FILL
            paint.color = labelColor
            paint.textSize = baseSize * 0.42f
            val fm = paint.fontMetrics
            canvas.drawText("A", 0f, -(fm.ascent + fm.descent) * 0.5f, paint)
            canvas.restoreToCount(s)
        }
    }
}

/** 缩略图弹簧演示的一帧姿态。 */
private data class MotionDemoPose(
    val scale: Float,
    val dxDp: Float,
    val dyDp: Float,
    val rotDeg: Float,
)

/** 用实盘的弹簧状态机采样一次按下到回弹的姿态序列。 */
private fun motionDemoPoses(effect: KeyMotionEffect): List<MotionDemoPose> {
    val identity = MotionDemoPose(1f, 0f, 0f, 0f)
    if (effect == KeyMotionEffect.NONE) return listOf(identity)
    val state = KeyMotionState("thumb")
    state.onPress(effect, relX = 0.35f, relY = 0.25f, intensity = 1f)
    val poses = ArrayList<MotionDemoPose>((MOTION_DEMO_TAIL_MS / MOTION_DEMO_FRAME_MS).toInt() + 2)
    var tMs = 0L
    var released = false
    while (tMs <= MOTION_DEMO_TAIL_MS) {
        if (!released && tMs >= MOTION_DEMO_PRESS_MS) {
            state.onRelease()
            released = true
        }
        poses.add(
            MotionDemoPose(
                scale = state.scale.value,
                dxDp = state.translationXDp.value,
                dyDp = state.translationYDp.value,
                rotDeg = state.rotationDeg.value,
            ),
        )
        state.step(MOTION_DEMO_FRAME_MS / 1000f)
        tMs += MOTION_DEMO_FRAME_MS
    }
    // 去掉弹簧停稳之后的静止帧
    var last = poses.lastIndex
    while (last > 0 && poses[last].isAtRest()) last--
    val trimmed = poses.subList(0, last + 1).toMutableList()
    trimmed.add(identity)
    return trimmed
}

/** 姿态与静止位置差得看不出来。 */
private fun MotionDemoPose.isAtRest(): Boolean =
    abs(scale - 1f) < 0.004f && abs(dxDp) < 0.15f && abs(dyDp) < 0.15f && abs(rotDeg) < 0.3f

/** 键面叠在底板上的对比度不够时，文字退回黑或白。 */
private fun legibleLabelColor(plateArgb: Int, boardArgb: Int, preferred: Int): Int {
    val plateLum = Color(plateArgb).compositeOver(Color(boardArgb)).luminance()
    val preferredLum = Color(preferred).luminance()
    val ratio = (maxOf(plateLum, preferredLum) + 0.05f) / (minOf(plateLum, preferredLum) + 0.05f)
    if (ratio >= 3f) return preferred
    return if (plateLum > 0.5f) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
}

/** 缩略图循环演示播完到下一轮开始之间的停顿。 */
private const val DEMO_GAP_MS = 480L

/** 按键动作缩略图的按下时长、采样总时长、帧间隔与循环停顿。 */
private const val MOTION_DEMO_PRESS_MS = 130L
private const val MOTION_DEMO_TAIL_MS = 1400L
private const val MOTION_DEMO_FRAME_MS = 16L
private const val MOTION_DEMO_GAP_MS = 420L

private class BoardDemoCache {
    var cx: Float = Float.NaN
    var cy: Float = Float.NaN
    var effect: BoardColorEffect = BoardColorEffect.NONE
    var colors: IntArray? = null
    var instances: List<BoardEffectInstance> = emptyList()

    fun get(effect: BoardColorEffect, cx: Float, cy: Float, colors: IntArray): List<BoardEffectInstance> {
        if (this.effect == effect && this.cx == cx && this.cy == cy && this.colors === colors && instances.isNotEmpty()) {
            return instances
        }
        this.effect = effect
        this.cx = cx
        this.cy = cy
        this.colors = colors
        instances = listOf(
            BoardEffectInstance(
                effect = effect,
                startTimeMs = 0L,
                originX = cx,
                originY = cy,
                colors = colors,
                seed = 1,
            ),
        )
        return instances
    }
}

/**
 * 键盘颜色效果卡片缩略图：在迷你背景上循环播放背景特效 + 中央 A 键。
 */
@Composable
private fun BoardColorEffectMiniPreview(
    effect: BoardColorEffect,
    paletteColors: IntArray,
    keyBgColor: Color,
    boardBgColor: Color,
    keyTextColor: Color,
) {
    val density = LocalDensity.current.density
    val renderer = remember { PreviewNativeEffectRenderer() }
    val animationsOn = ValueAnimator.areAnimatorsEnabled()
    val cycleMs = effect.durationMs + DEMO_GAP_MS
    val demoClock = if (animationsOn && effect != BoardColorEffect.NONE) LocalEffectDemoClock.current else null
    val boardRect = remember { RectF() }
    val demoCache = remember { BoardDemoCache() }
    val miniKeyBg = remember(effect, keyBgColor) {
        if (effect == BoardColorEffect.NONE) {
            keyBgColor.toArgb()
        } else {
            EffectMath.withAlpha(keyBgColor.toArgb(), BOARD_DEMO_KEY_ALPHA)
        }
    }
    val keyTextArgb = keyTextColor.toArgb()
    val labelColor = remember(miniKeyBg, boardBgColor, keyTextArgb) {
        legibleLabelColor(miniKeyBg, boardBgColor.toArgb(), keyTextArgb)
    }
    ComposeCanvas(modifier = Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val keySize = minOf(w, h) * 0.46f
        val cx = w * 0.5f
        val cy = h * 0.5f
        val corner = keySize * 0.20f

        drawIntoCanvas { composeCanvas ->
            val canvas = composeCanvas.nativeCanvas
            if (effect != BoardColorEffect.NONE) {
                val demoNow = if (demoClock != null) {
                    (demoClock.longValue % cycleMs).coerceAtMost(effect.durationMs)
                } else {
                    (effect.durationMs * 0.38f).toLong()
                }
                renderer.drawBoardEffects(
                    canvas = canvas,
                    instances = demoCache.get(effect, cx, cy, paletteColors),
                    boardRect = boardRect.apply { set(0f, 0f, w, h) },
                    cornerRadiusPx = 10f * density,
                    density = density * 0.72f,
                    nowMs = demoNow,
                )
            }
            renderer.drawMiniKey(
                canvas = canvas,
                cx = cx,
                cy = cy,
                keySize = keySize,
                corner = corner,
                // 按键半透明，底下的背景特效才看得出来；「无」保留正常键面做对照
                keyBgColor = miniKeyBg,
                keyTextColor = keyTextArgb,
                labelColor = labelColor,
            )
        }
    }
}

/**
 * 按键颜色效果卡片缩略图：在中央 A 键内部循环播放按键颜色特效。
 */
@Composable
private fun KeyColorEffectMiniPreview(
    effect: KeyColorEffect,
    paletteColors: IntArray,
    keyBgColor: Color,
    boardBgColor: Color,
    keyTextColor: Color,
) {
    val density = LocalDensity.current.density
    val renderer = remember { PreviewNativeEffectRenderer() }
    val animationsOn = ValueAnimator.areAnimatorsEnabled()
    val cycleMs = effect.durationMs + DEMO_GAP_MS
    val demoClock = if (animationsOn && effect != KeyColorEffect.NONE) LocalEffectDemoClock.current else null
    val keyRect = remember { RectF() }
    val keyBgArgb = keyBgColor.toArgb()
    val keyTextArgb = keyTextColor.toArgb()
    val labelColor = remember(keyBgArgb, boardBgColor, keyTextArgb) {
        legibleLabelColor(keyBgArgb, boardBgColor.toArgb(), keyTextArgb)
    }
    val instances = remember(effect, paletteColors) {
        if (effect == KeyColorEffect.NONE) {
            emptyList()
        } else {
            listOf(
                KeyEffectInstance(
                    effect = effect,
                    keyId = PREVIEW_KEY_ID,
                    startTimeMs = 0L,
                    relX = 0.15f,
                    relY = -0.12f,
                    colors = paletteColors,
                    seed = 0,
                    sticker = if (effect == KeyColorEffect.STICKER) {
                        EffectSticker(emoji = EffectStickerPresets.defaultSelection.first())
                    } else {
                        null
                    },
                ),
            )
        }
    }
    ComposeCanvas(modifier = Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val keySize = minOf(w, h) * 0.62f
        val cx = w * 0.5f
        val cy = h * 0.5f
        val corner = keySize * 0.20f
        keyRect.set(cx - keySize * 0.5f, cy - keySize * 0.5f, cx + keySize * 0.5f, cy + keySize * 0.5f)

        drawIntoCanvas { composeCanvas ->
            val canvas = composeCanvas.nativeCanvas
            renderer.drawMiniKeyBackground(
                canvas = canvas,
                keyRect = keyRect,
                corner = corner,
                keyBgColor = keyBgArgb,
                keyTextColor = keyTextArgb,
            )
            if (instances.isNotEmpty()) {
                val demoNow = if (demoClock != null) {
                    (demoClock.longValue % cycleMs).coerceAtMost(effect.durationMs)
                } else {
                    (effect.durationMs * 0.34f).toLong()
                }
                renderer.drawKeyEffects(
                    canvas = canvas,
                    instances = instances,
                    keyId = PREVIEW_KEY_ID,
                    keyRect = keyRect,
                    cornerRadiusPx = corner,
                    density = density * 0.75f,
                    nowMs = demoNow,
                )
            }
            renderer.drawMiniKeyLabel(
                canvas = canvas,
                cx = cx,
                cy = cy,
                keySize = keySize,
                labelColor = labelColor,
            )
        }
    }
}

private const val PREVIEW_KEY_ID = "preview_A"

/** 键盘颜色效果缩略图里按键的不透明度，背景特效要能透出按键看到。 */
private const val BOARD_DEMO_KEY_ALPHA = 0.5f

/** 贴图库一行放几个 emoji。 */
private const val STICKER_EMOJI_COLUMNS = 8

/** 一次最多挑几张自选贴图。 */
private const val MAX_STICKER_PICK = 9

/** 自选贴图落盘时的最长边像素。 */
private const val STICKER_SAVE_PX = 512

/** 自定义 emoji 的最大输入长度（组合 emoji 会占多个码元）。 */
private const val STICKER_EMOJI_MAX_LENGTH = 16

/** 预览键面阴影的下移量与字母字号。 */
private const val SHADOW_OFFSET_DP = 2.5f
private const val LABEL_SP = 30f

/** 预览里中央键的边长，以及真键盘上键的大致边长，特效在这两者之间按比例放大。 */
private const val PREVIEW_KEY_DP = 74f
private const val IME_KEY_DP = 38f

/** 自选贴图缩略图（贴图库那张 60dp 的格子）的最长边像素。 */
private const val STICKER_THUMB_PX = 192

/** 缩略图缓存最多存几张。 */
private const val STICKER_THUMB_CACHE_MAX = 32

/**
 * 预览窗口与缩略图专用的原生 Canvas 渲染器，与 `:ime-view` 的 `KeyboardEffectRenderer` 保持完全一致的视觉算法。
 */
private class PreviewNativeEffectRenderer {
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val boardRect = RectF()
    private val keyRect = RectF()
    /** 静止的键面（阴影 + 底色 + 描边 + 字母）缓存成位图，逐帧只贴图。 */
    private var keyLayerBitmap: Bitmap? = null
    private var keyLayerWidth = -1
    private var keyLayerHeight = -1
    private var keyLayerPad = -1
    private var keyLayerCorner = -1
    private var keyLayerBgColor = 0
    private var keyLayerDrawShadow = false
    private var keyLayerShadowOffset = -1
    private var labelBitmap: Bitmap? = null
    private var labelSizeInt = -1
    private var labelColorCached = 0
    /** 板背景裁剪路径只在几何变化时重建。 */
    private var clipLeft = Float.NaN
    private var clipTop = Float.NaN
    private var clipRight = Float.NaN
    private var clipBottom = Float.NaN
    private var clipCornerInt = -1
    private val tempRect = RectF()
    private val clipPath = Path()
    private val keyClipPath = Path()
    private val shaderMatrix = Matrix()

    // 径向光晕按颜色缓存，绘制时只改本地矩阵与画笔透明度
    private val glowShaderCache = HashMap<Long, RadialGradient>()

    private fun glowShader(color: Int, innerStop: Float): RadialGradient {
        val solid = color or (0xFF shl 24)
        val cacheKey = (solid.toLong() shl 10) or (innerStop * 100f).toInt().toLong()
        return glowShaderCache.getOrPut(cacheKey) {
            RadialGradient(
                0f,
                0f,
                1f,
                intArrayOf(solid, solid and 0x00FFFFFF),
                floatArrayOf(innerStop, 1f),
                Shader.TileMode.CLAMP,
            )
        }
    }

    /** 把单位半径的光晕贴到 (cx, cy)、半径 r 处并设置画笔透明度。 */    private fun applyGlow(shader: RadialGradient, cx: Float, cy: Float, r: Float, alpha: Float) {
        shaderMatrix.reset()
        shaderMatrix.setScale(r, r)
        shaderMatrix.postTranslate(cx, cy)
        shader.setLocalMatrix(shaderMatrix)
        fillPaint.shader = shader
        fillPaint.alpha = (alpha * 255f).toInt().coerceIn(0, 255)
    }

    // 自选贴图按路径缓存，预览窗口与缩略图共用
    private val stickerBitmapCache = HashMap<String, Bitmap?>()

    /** 自选贴图的位图，首次用到时按最长边 256px 采样解码。 */
    private fun stickerBitmap(path: String): Bitmap? = stickerBitmapCache.getOrPut(path) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            while (bounds.outWidth / sample > 256 || bounds.outHeight / sample > 256) {
                sample *= 2
            }
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull()
    }

    // 双色扩散光晕按颜色缓存
    private val spreadShaderCache = HashMap<Long, RadialGradient>()

    private fun spreadShader(inner: Int, outer: Int): RadialGradient {
        val innerSolid = inner or (0xFF shl 24)
        val outerSolid = outer or (0xFF shl 24)
        val cacheKey = (innerSolid.toLong() shl 32) or (outerSolid.toLong() and 0xFFFFFFFFL)
        return spreadShaderCache.getOrPut(cacheKey) {
            RadialGradient(
                0f,
                0f,
                1f,
                intArrayOf(
                    innerSolid,
                    (outerSolid and 0x00FFFFFF) or (0xAA shl 24),
                    outerSolid and 0x00FFFFFF,
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
    }

    fun drawPreview(
        canvas: Canvas,
        controller: KeyboardEffectController,
        boardWidth: Float,
        boardHeight: Float,
        boardCornerPx: Float,
        boardBgColor: Int,
        keyLeft: Float,
        keyTop: Float,
        keyRight: Float,
        keyBottom: Float,
        keyCornerPx: Float,
        keyBgColor: Int,
        keyPressedColor: Int,
        keyStrokeColor: Int,
        keyTextColor: Int,
        pressed: Boolean,
        density: Float,
        nowMs: Long,
        keyShadowEnabled: Boolean = true,
        boardEffectScale: Float = 1f,
        stickerScale: Float = 1f,
    ) {
        boardRect.set(0f, 0f, boardWidth, boardHeight)
        bgPaint.color = boardBgColor
        canvas.drawRoundRect(boardRect, boardCornerPx, boardCornerPx, bgPaint)

        // 1. 键盘背景颜色特效
        drawBoardEffects(
            canvas = canvas,
            instances = controller.activeBoardEffects,
            boardRect = boardRect,
            cornerRadiusPx = boardCornerPx,
            density = density,
            nowMs = nowMs,
            scale = boardEffectScale,
        )

        // 2. 按键动作物理弹簧变换
        val cx = (keyLeft + keyRight) * 0.5f
        val cy = (keyTop + keyBottom) * 0.5f
        val motion = controller.motionState(PREVIEW_KEY_ID)
        val save = canvas.save()
        if (motion != null && !motion.isIdentity) {
            canvas.translate(
                motion.translationXDp.value * density,
                motion.translationYDp.value * density,
            )
            if (abs(motion.rotationDeg.value) > 0.01f) {
                canvas.rotate(motion.rotationDeg.value, cx, cy)
            }
            canvas.scale(motion.scale.value, motion.scale.value, cx, cy)
        }

        // 键底全透明时不画投影，和真键盘一致
        val drawShadow = keyShadowEnabled && (keyBgColor ushr 24) != 0
        // 3. 键面：阴影 / 底色 / 描边 / 字母都是静止的，贴一张缓存位图
        val padPx = (SHADOW_OFFSET_DP * density + 2f * density).toInt()
        val layer = keyLayer(
            widthPx = (keyRight - keyLeft).toInt(),
            heightPx = (keyBottom - keyTop).toInt(),
            padPx = padPx,
            cornerPx = keyCornerPx,
            keyBgColor = keyBgColor,
            drawShadow = drawShadow,
            shadowOffsetPx = SHADOW_OFFSET_DP * density,
        )
        keyRect.set(keyLeft, keyTop, keyRight, keyBottom)
        if (layer != null) {
            tempRect.set(keyLeft - padPx, keyTop - padPx, keyRight + padPx, keyBottom + padPx)
            canvas.drawBitmap(layer, null, tempRect, null)
        } else {
            if (drawShadow) {
                shadowPaint.color = 0x24000000
                tempRect.set(
                    keyLeft,
                    keyTop + SHADOW_OFFSET_DP * density,
                    keyRight,
                    keyBottom + SHADOW_OFFSET_DP * density,
                )
                canvas.drawRoundRect(tempRect, keyCornerPx, keyCornerPx, shadowPaint)
            }
            keyPaint.color = keyBgColor
            canvas.drawRoundRect(keyRect, keyCornerPx, keyCornerPx, keyPaint)
        }

        if (pressed) {
            keyPaint.color = EffectMath.withAlpha(keyPressedColor or (0xFF shl 24), 0.55f)
            canvas.drawRoundRect(keyRect, keyCornerPx, keyCornerPx, keyPaint)
        }

        // 4. 按键颜色特效（画在键面之上、文字之下）
        drawKeyEffects(
            canvas = canvas,
            instances = controller.activeKeyEffects,
            keyId = PREVIEW_KEY_ID,
            keyRect = keyRect,
            cornerRadiusPx = keyCornerPx,
            density = density,
            nowMs = nowMs,
            stickerScale = stickerScale,
        )

        // 5. 按键描边与字母「A」（写在特效之上，跟改动前的层级一致）
        keyRect.set(keyLeft, keyTop, keyRight, keyBottom)
        borderPaint.color = if ((keyStrokeColor ushr 24) > 0) keyStrokeColor else 0x22000000
        borderPaint.strokeWidth = 1f * density
        canvas.drawRoundRect(keyRect, keyCornerPx, keyCornerPx, borderPaint)

        val label = labelLayer(LABEL_SP * density, legibleLabelColor(keyBgColor, boardBgColor, keyTextColor))
        if (label != null) {
            val halfW = label.width * 0.5f
            val halfH = label.height * 0.5f
            tempRect.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
            canvas.drawBitmap(label, null, tempRect, null)
        } else {
            textPaint.color = legibleLabelColor(keyBgColor, boardBgColor, keyTextColor)
            textPaint.textSize = LABEL_SP * density
            val fm = textPaint.fontMetrics
            canvas.drawText("A", cx, cy - (fm.ascent + fm.descent) * 0.5f, textPaint)
        }

        canvas.restoreToCount(save)
    }

    /**
     * 静止键面（阴影 + 底色 + 描边 + 字母）的位图，签名一致就复用。
     * 逐帧动画时省掉两次圆角矩形 + 一次描边 + 一次字形绘制。
     */
    private fun keyLayer(
        widthPx: Int,
        heightPx: Int,
        padPx: Int,
        cornerPx: Float,
        keyBgColor: Int,
        drawShadow: Boolean,
        shadowOffsetPx: Float,
    ): Bitmap? {
        val cornerInt = cornerPx.toInt()
        val shadowInt = shadowOffsetPx.toInt()
        if (keyLayerBitmap != null &&
            keyLayerWidth == widthPx &&
            keyLayerHeight == heightPx &&
            keyLayerPad == padPx &&
            keyLayerCorner == cornerInt &&
            keyLayerBgColor == keyBgColor &&
            keyLayerDrawShadow == drawShadow &&
            keyLayerShadowOffset == shadowInt
        ) {
            return keyLayerBitmap
        }
        if (widthPx <= 0 || heightPx <= 0) return null

        val bitmap = Bitmap.createBitmap(widthPx + padPx * 2, heightPx + padPx * 2, Bitmap.Config.ARGB_8888)
        val layerCanvas = Canvas(bitmap)
        val rect = RectF(
            padPx.toFloat(),
            padPx.toFloat(),
            (padPx + widthPx).toFloat(),
            (padPx + heightPx).toFloat(),
        )
        if (drawShadow) {
            shadowPaint.color = 0x24000000
            tempRect.set(rect.left, rect.top + shadowOffsetPx, rect.right, rect.bottom + shadowOffsetPx)
            layerCanvas.drawRoundRect(tempRect, cornerPx, cornerPx, shadowPaint)
        }

        keyPaint.color = keyBgColor
        layerCanvas.drawRoundRect(rect, cornerPx, cornerPx, keyPaint)

        if (keyLayerBitmap !== bitmap) keyLayerBitmap?.recycle()
        keyLayerBitmap = bitmap
        keyLayerWidth = widthPx
        keyLayerHeight = heightPx
        keyLayerPad = padPx
        keyLayerCorner = cornerInt
        keyLayerBgColor = keyBgColor
        keyLayerDrawShadow = drawShadow
        keyLayerShadowOffset = shadowInt
        return bitmap
    }

    /** 字母「A」预渲染成小位图，逐帧只贴图，省掉字形绘制。 */
    private fun labelLayer(sizePx: Float, color: Int): Bitmap? {
        val sizeInt = sizePx.toInt()
        if (labelBitmap != null && labelSizeInt == sizeInt && labelColorCached == color) return labelBitmap
        val side = (sizePx * 1.8f).toInt()
        if (side <= 0) return null
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val layerCanvas = Canvas(bitmap)
        textPaint.color = color
        textPaint.textSize = sizePx
        val fm = textPaint.fontMetrics
        layerCanvas.drawText("A", side * 0.5f, side * 0.5f - (fm.ascent + fm.descent) * 0.5f, textPaint)
        if (labelBitmap !== bitmap) labelBitmap?.recycle()
        labelBitmap = bitmap
        labelSizeInt = sizeInt
        labelColorCached = color
        return bitmap
    }

    fun drawMiniKey(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        keySize: Float,
        corner: Float,
        keyBgColor: Int,
        keyTextColor: Int,
        labelColor: Int,
    ) {
        val half = keySize * 0.5f
        keyRect.set(cx - half, cy - half, cx + half, cy + half)
        drawMiniKeyBackground(canvas, keyRect, corner, keyBgColor, keyTextColor)
        drawMiniKeyLabel(canvas, cx, cy, keySize, labelColor)
    }

    fun drawMiniKeyBackground(
        canvas: Canvas,
        keyRect: RectF,
        corner: Float,
        keyBgColor: Int,
        keyTextColor: Int,
    ) {
        shadowPaint.color = 0x20000000
        tempRect.set(keyRect.left, keyRect.top + 2f, keyRect.right, keyRect.bottom + 2f)
        canvas.drawRoundRect(tempRect, corner, corner, shadowPaint)

        keyPaint.color = keyBgColor
        canvas.drawRoundRect(keyRect, corner, corner, keyPaint)

        borderPaint.color = (keyTextColor and 0x00FFFFFF) or (0x20 shl 24)
        borderPaint.strokeWidth = 1.2f
        canvas.drawRoundRect(keyRect, corner, corner, borderPaint)
    }

    fun drawMiniKeyLabel(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        keySize: Float,
        labelColor: Int,
    ) {
        textPaint.color = labelColor
        textPaint.textSize = keySize * 0.42f
        val fm = textPaint.fontMetrics
        canvas.drawText("A", cx, cy - (fm.ascent + fm.descent) * 0.5f, textPaint)
    }

    fun drawBoardEffects(
        canvas: Canvas,
        instances: List<BoardEffectInstance>,
        boardRect: RectF,
        cornerRadiusPx: Float,
        density: Float,
        nowMs: Long,
        scale: Float = 1f,
    ) {
        if (instances.isEmpty()) return
        val sizeScale = scale.coerceIn(0.05f, 3f)
        val saveCount = canvas.save()
        val cornerInt = cornerRadiusPx.toInt()
        if (boardRect.left != clipLeft ||
            boardRect.top != clipTop ||
            boardRect.right != clipRight ||
            boardRect.bottom != clipBottom ||
            cornerInt != clipCornerInt
        ) {
            clipPath.reset()
            clipPath.addRoundRect(boardRect, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW)
            clipLeft = boardRect.left
            clipTop = boardRect.top
            clipRight = boardRect.right
            clipBottom = boardRect.bottom
            clipCornerInt = cornerInt
        }
        canvas.clipPath(clipPath)
        for (i in instances.indices) {
            val ins = instances[i]
            val p = ins.progress(nowMs)
            if (p >= 1f) continue
            when (ins.effect) {
                BoardColorEffect.NONE -> Unit
                BoardColorEffect.RIPPLE_RING -> {
                    val c1 = ins.colors[ins.seed.mod(ins.colors.size)]
                    val c2 = ins.colors[(ins.seed + 1).mod(ins.colors.size)]
                    val t1 = EffectMath.easeOutCubic(p)
                    strokePaint.shader = null
                    strokePaint.strokeWidth = (12f * (1f - t1) + 1.5f) * density * sizeScale
                    strokePaint.color = EffectMath.withAlpha(c1, (1f - p) * 0.75f)
                    canvas.drawCircle(ins.originX, ins.originY, (10f + 95f * t1) * density * sizeScale, strokePaint)
                    if (p > 0.08f) {
                        val p2 = ((p - 0.08f) / 0.92f).coerceIn(0f, 1f)
                        val t2 = EffectMath.easeOutCubic(p2)
                        strokePaint.strokeWidth = (9f * (1f - t2) + 1.2f) * density * sizeScale
                        strokePaint.color = EffectMath.withAlpha(c2, (1f - p2) * 0.60f)
                        canvas.drawCircle(ins.originX, ins.originY, (6f + 72f * t2) * density * sizeScale, strokePaint)
                    }
                }

                BoardColorEffect.BLOB_SPREAD -> {
                    val ease = EffectMath.easeOutCubic(p)
                    val fade = (1f - p).coerceIn(0f, 1f)
                    fillPaint.color = 0xFFFFFFFF.toInt()
                    for (j in 0 until 3) {
                        val deg = ins.seed * 47f + j * 120f + sin((p * PI * 2.0 + j).toFloat()) * 22f
                        val rad = EffectMath.degToRad(deg)
                        val dist = ease * 58f * density * sizeScale
                        val cx = ins.originX + cos(rad) * dist
                        val cy = ins.originY + sin(rad) * dist
                        val r = (22f + 26f * sin((p * PI).toFloat())) * density * sizeScale
                        val color = ins.colors[(ins.seed + j).mod(ins.colors.size)]
                        applyGlow(glowShader(color, 0.15f), cx, cy, r, fade * 0.72f)
                        canvas.drawCircle(cx, cy, r, fillPaint)
                    }
                    fillPaint.shader = null
                }

                BoardColorEffect.SPARK, BoardColorEffect.SPARK_SPIN -> {
                    val spin = ins.effect == BoardColorEffect.SPARK_SPIN
                    val ease = EffectMath.easeOutCubic(p)
                    val fade = (1f - p * p).coerceIn(0f, 1f)
                    val env = sin((p * PI).toFloat()).coerceAtLeast(0.15f)
                    fillPaint.shader = null
                    for (j in 0 until 5) {
                        val deg = ins.seed * 33f + j * 72f + if (spin) ease * 150f else 0f
                        val rad = EffectMath.degToRad(deg)
                        val dist = (14f + ease * 62f) * density * sizeScale
                        val cx = ins.originX + cos(rad) * dist
                        val cy = ins.originY + sin(rad) * dist
                        val half = (7.5f * env + 2f * (1f - p)) * density * sizeScale
                        fillPaint.color = EffectMath.withAlpha(ins.colors[(ins.seed + j).mod(ins.colors.size)], fade * 0.88f)
                        val s = canvas.save()
                        canvas.translate(cx, cy)
                        if (spin) {
                            canvas.rotate(deg + p * 320f)
                        } else {
                            canvas.rotate(deg + 45f)
                            val fx = cos((p * PI * 2.5).toFloat()).coerceIn(-1f, 1f)
                            canvas.scale(if (abs(fx) < 0.2f) 0.2f else fx, 1f)
                        }
                        tempRect.set(-half, -half, half, half)
                        canvas.drawRoundRect(tempRect, half * 0.38f, half * 0.38f, fillPaint)
                        canvas.restoreToCount(s)
                    }
                }

                BoardColorEffect.FIRE_CRACKER -> {
                    val ease = EffectMath.easeOutCubic(p)
                    val fade = (1f - p).coerceIn(0f, 1f)
                    val grav = p * p * 12f * density * sizeScale
                    strokePaint.shader = null
                    fillPaint.shader = null
                    for (j in 0 until 12) {
                        val deg = j * 30f + (ins.seed % 7) * 5f
                        val rad = EffectMath.degToRad(deg)
                        val maxD = (if (j % 2 == 0) 68f else 48f) * sizeScale
                        val headD = ease * maxD * density
                        val tailD = ease * maxD * (0.35f + 0.55f * p) * density
                        val x1 = ins.originX + cos(rad) * tailD
                        val y1 = ins.originY + sin(rad) * tailD + grav * 0.6f
                        val x2 = ins.originX + cos(rad) * headD
                        val y2 = ins.originY + sin(rad) * headD + grav
                        val color = ins.colors[(ins.seed + j).mod(ins.colors.size)]
                        strokePaint.strokeWidth = (2.8f * (1f - p * 0.45f)) * density * sizeScale
                        strokePaint.color = EffectMath.withAlpha(color, fade * 0.88f)
                        canvas.drawLine(x1, y1, x2, y2, strokePaint)
                        fillPaint.color = EffectMath.withAlpha(color, fade * 0.92f)
                        canvas.drawCircle(x2, y2, (2.4f * (1f - p * 0.35f)) * density * sizeScale, fillPaint)
                    }
                }

                BoardColorEffect.PAINT_GUN -> {
                    val pop = (p / 0.22f).coerceIn(0f, 1f)
                    val spread = EffectMath.easeOutCubic(pop)
                    val fade = if (p < 0.45f) 1f else ((1f - p) / 0.55f).coerceIn(0f, 1f)
                    fillPaint.shader = null
                    for (j in 0 until 9) {
                        val hash = (ins.seed * 31 + j * 97) and 0x7FFFFFFF
                        val deg = j * 40f + (hash % 25) - 12f
                        val rad = EffectMath.degToRad(deg)
                        val dist = (26f + (hash % 36)) * density * sizeScale * spread
                        val dropR = (4.5f + (hash % 6)) * (1f - p * 0.25f) * density * sizeScale
                        val cx = ins.originX + cos(rad) * dist
                        val cy = ins.originY + sin(rad) * dist
                        val color = ins.colors[(ins.seed + j).mod(ins.colors.size)]
                        fillPaint.color = EffectMath.withAlpha(color, fade * 0.82f)
                        canvas.drawCircle(cx, cy, dropR, fillPaint)
                    }
                }

                BoardColorEffect.BLOB -> {
                    val fade = sin((p * PI).toFloat()).coerceIn(0f, 1f)
                    fillPaint.color = 0xFFFFFFFF.toInt()
                    for (j in 0 until 4) {
                        val rad = EffectMath.degToRad(ins.seed * 53f + j * 90f + p * 75f)
                        val orbit = (16f + 26f * p) * density * sizeScale
                        val cx = ins.originX + cos(rad) * orbit
                        val cy = ins.originY + sin(rad) * orbit * 0.75f
                        val r = (40f + 12f * j) * density * sizeScale
                        val color = ins.colors[(ins.seed + j).mod(ins.colors.size)]
                        applyGlow(glowShader(color, 0.1f), cx, cy, r, fade * 0.58f)
                        canvas.drawCircle(cx, cy, r, fillPaint)
                    }
                    fillPaint.shader = null
                }

                BoardColorEffect.OUTLINE -> {
                    val fade = (1f - p).coerceIn(0f, 1f)
                    val c0 = EffectMath.withAlpha(ins.colors[0], fade * 0.95f)
                    val c1 = EffectMath.withAlpha(ins.colors[1.mod(ins.colors.size)], fade * 0.95f)
                    val c2 = EffectMath.withAlpha(ins.colors[2.mod(ins.colors.size)], fade * 0.22f)
                    val c3 = EffectMath.withAlpha(ins.colors[3.mod(ins.colors.size)], fade * 0.95f)
                    val sweep = SweepGradient(
                        boardRect.centerX(),
                        boardRect.centerY(),
                        intArrayOf(c0, c1, c2, c3, c0),
                        null,
                    )
                    shaderMatrix.reset()
                    shaderMatrix.postRotate(p * 360f + ins.seed * 45f, boardRect.centerX(), boardRect.centerY())
                    sweep.setLocalMatrix(shaderMatrix)
                    val inset = 2.5f * density * sizeScale
                    tempRect.set(boardRect.left + inset, boardRect.top + inset, boardRect.right - inset, boardRect.bottom - inset)
                    val r = (cornerRadiusPx - inset).coerceAtLeast(4f * density)
                    glowPaint.shader = sweep
                    glowPaint.strokeWidth = 7f * density * sizeScale
                    glowPaint.alpha = (fade * 110).toInt().coerceIn(0, 255)
                    canvas.drawRoundRect(tempRect, r, r, glowPaint)
                    strokePaint.shader = sweep
                    strokePaint.strokeWidth = 2.8f * density * sizeScale
                    strokePaint.alpha = (fade * 250).toInt().coerceIn(0, 255)
                    canvas.drawRoundRect(tempRect, r, r, strokePaint)
                }
            }
        }
        fillPaint.shader = null
        fillPaint.alpha = 255
        strokePaint.shader = null
        strokePaint.alpha = 255
        glowPaint.shader = null
        glowPaint.alpha = 255
        canvas.restoreToCount(saveCount)
    }

    fun drawKeyEffects(
        canvas: Canvas,
        instances: List<KeyEffectInstance>,
        keyId: String,
        keyRect: RectF,
        cornerRadiusPx: Float,
        density: Float,
        nowMs: Long,
        stickerScale: Float = 1f,
    ) {
        if (instances.isEmpty()) return
        val saveCount = canvas.save()
        // 用独立的 Path：clipPath 是 drawBoardEffects 按签名缓存的整板裁剪，借用它会让背景特效下一帧被裁成键面大小
        keyClipPath.reset()
        keyClipPath.addRoundRect(keyRect, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW)
        canvas.clipPath(keyClipPath)
        for (i in instances.indices) {
            val ins = instances[i]
            if (ins.keyId != keyId) continue
            val p = ins.progress(nowMs)
            if (p >= 1f) continue
            val touchX = keyRect.centerX() + ins.relX * keyRect.width() * 0.32f
            val touchY = keyRect.centerY() + ins.relY * keyRect.height() * 0.32f
            when (ins.effect) {
                KeyColorEffect.NONE -> Unit
                KeyColorEffect.COLOR_FLASH -> {
                    val color = ins.colors[ins.seed.mod(ins.colors.size)]
                    val alpha = (1f - EffectMath.decelerate(p)) * 0.76f
                    fillPaint.shader = null
                    fillPaint.color = EffectMath.withAlpha(color, alpha)
                    canvas.drawRoundRect(keyRect, cornerRadiusPx, cornerRadiusPx, fillPaint)
                }

                KeyColorEffect.SPARK_SPIN -> {
                    val fade = (1f - p).coerceIn(0f, 1f)
                    fillPaint.shader = null
                    fillPaint.color = EffectMath.withAlpha(ins.colors[ins.seed.mod(ins.colors.size)], fade * 0.32f)
                    canvas.drawRoundRect(keyRect, cornerRadiusPx, cornerRadiusPx, fillPaint)
                    val maxR = minOf(keyRect.width(), keyRect.height()) * 0.40f
                    val ease = EffectMath.easeOutCubic(p)
                    for (j in 0 until 3) {
                        val deg = ins.seed * 40f + j * 120f + ease * 140f
                        val rad = EffectMath.degToRad(deg)
                        val cx = touchX + cos(rad) * ease * maxR
                        val cy = touchY + sin(rad) * ease * maxR
                        val half = (4.8f * (1f - p * 0.45f)) * density
                        fillPaint.color = EffectMath.withAlpha(ins.colors[(ins.seed + j + 1).mod(ins.colors.size)], fade * 0.90f)
                        val s = canvas.save()
                        canvas.translate(cx, cy)
                        canvas.rotate(deg + p * 260f)
                        tempRect.set(-half, -half, half, half)
                        canvas.drawRoundRect(tempRect, half * 0.35f, half * 0.35f, fillPaint)
                        canvas.restoreToCount(s)
                    }
                }

                KeyColorEffect.BLOB -> {
                    val fade = (1f - p * p).coerceIn(0f, 1f)
                    val baseR = maxOf(keyRect.width(), keyRect.height()) * 0.56f
                    fillPaint.color = 0xFFFFFFFF.toInt()
                    for (j in 0 until 3) {
                        val rad = EffectMath.degToRad(ins.seed * 60f + j * 120f + p * 110f)
                        val drift = 9f * density * sin((p * PI).toFloat())
                        val cx = touchX + cos(rad) * drift
                        val cy = touchY + sin(rad) * drift
                        val color = ins.colors[(ins.seed + j).mod(ins.colors.size)]
                        applyGlow(glowShader(color, 0.1f), cx, cy, baseR, fade * 0.65f)
                        canvas.drawCircle(cx, cy, baseR, fillPaint)
                    }
                    fillPaint.shader = null
                }

                KeyColorEffect.BLOB_SPREAD -> {
                    val c1 = ins.colors[ins.seed.mod(ins.colors.size)]
                    val c2 = ins.colors[(ins.seed + 1).mod(ins.colors.size)]
                    val maxR = hypot(keyRect.width().toDouble(), keyRect.height().toDouble()).toFloat() * 0.85f
                    val r = (maxR * EffectMath.easeOutCubic(p)).coerceAtLeast(4f)
                    val fade = (1f - p).coerceIn(0f, 1f)
                    fillPaint.color = 0xFFFFFFFF.toInt()
                    applyGlow(spreadShader(c1, c2), touchX, touchY, r, fade * 0.78f)
                    canvas.drawCircle(touchX, touchY, r, fillPaint)
                    fillPaint.shader = null
                }

                KeyColorEffect.OUTLINE -> {
                    val fade = (1f - p).coerceIn(0f, 1f)
                    val c0 = EffectMath.withAlpha(ins.colors[0], fade * 0.95f)
                    val c1 = EffectMath.withAlpha(ins.colors[1.mod(ins.colors.size)], fade * 0.95f)
                    val c2 = EffectMath.withAlpha(ins.colors[2.mod(ins.colors.size)], fade * 0.25f)
                    val c3 = EffectMath.withAlpha(ins.colors[3.mod(ins.colors.size)], fade * 0.95f)
                    val sweep = SweepGradient(
                        keyRect.centerX(),
                        keyRect.centerY(),
                        intArrayOf(c0, c1, c2, c3, c0),
                        null,
                    )
                    shaderMatrix.reset()
                    shaderMatrix.postRotate(p * 360f + ins.seed * 50f, keyRect.centerX(), keyRect.centerY())
                    sweep.setLocalMatrix(shaderMatrix)
                    val inset = 1.5f * density
                    tempRect.set(keyRect.left + inset, keyRect.top + inset, keyRect.right - inset, keyRect.bottom - inset)
                    val r = (cornerRadiusPx - inset).coerceAtLeast(2f * density)
                    glowPaint.shader = sweep
                    glowPaint.strokeWidth = 5.5f * density
                    glowPaint.alpha = (fade * 120).toInt().coerceIn(0, 255)
                    canvas.drawRoundRect(tempRect, r, r, glowPaint)
                    strokePaint.shader = sweep
                    strokePaint.strokeWidth = 2.4f * density
                    strokePaint.alpha = (fade * 250).toInt().coerceIn(0, 255)
                    canvas.drawRoundRect(tempRect, r, r, strokePaint)
                }

                KeyColorEffect.STICKER -> {
                    val sticker = ins.sticker
                    if (sticker != null && !sticker.isEmpty()) {
                        val pop = if (p < 0.18f) {
                            0.55f + 0.55f * (p / 0.18f)
                        } else {
                            1.10f - 0.14f * ((p - 0.18f) / 0.82f)
                        }
                        val fade = if (p < 0.62f) 1f else ((1f - p) / 0.38f).coerceIn(0f, 1f)
                        val tiltDeg = EffectMath.tiltDeg(ins.seed, 18f)
                        val base = minOf(keyRect.width(), keyRect.height()) * 0.66f *
                            stickerScale.coerceIn(0.1f, 2.5f)
                        val size = base * pop
                        val glowColor = ins.colors[ins.seed.mod(ins.colors.size)]
                        applyGlow(glowShader(glowColor, 0f), touchX, touchY, size * 0.62f, fade * 0.45f)
                        canvas.drawCircle(touchX, touchY, size * 0.62f, fillPaint)
                        fillPaint.shader = null
                        fillPaint.alpha = 255

                        val save = canvas.save()
                        canvas.translate(touchX, touchY)
                        canvas.rotate(tiltDeg)
                        val emoji = sticker.emoji
                        val path = sticker.imagePath
                        if (!emoji.isNullOrEmpty()) {
                            textPaint.color = 0xFFFFFFFF.toInt()
                            textPaint.alpha = (fade * 255f).toInt().coerceIn(0, 255)
                            textPaint.textSize = size
                            val fm = textPaint.fontMetrics
                            canvas.drawText(emoji, 0f, -(fm.ascent + fm.descent) * 0.5f, textPaint)
                            textPaint.alpha = 255
                        } else if (!path.isNullOrEmpty()) {
                            val bitmap = stickerBitmap(path)
                            if (bitmap != null && bitmap.height > 0) {
                                val aspect = bitmap.width.toFloat() / bitmap.height.toFloat()
                                val halfW = if (aspect >= 1f) size * 0.5f else size * 0.5f * aspect
                                val halfH = if (aspect >= 1f) size * 0.5f / aspect else size * 0.5f
                                tempRect.set(-halfW, -halfH, halfW, halfH)
                                keyPaint.alpha = (fade * 255f).toInt().coerceIn(0, 255)
                                canvas.drawBitmap(bitmap, null, tempRect, keyPaint)
                                keyPaint.alpha = 255
                            }
                        }
                        canvas.restoreToCount(save)
                    }
                }
            }
        }
        fillPaint.shader = null
        fillPaint.alpha = 255
        strokePaint.shader = null
        strokePaint.alpha = 255
        glowPaint.shader = null
        glowPaint.alpha = 255
        canvas.restoreToCount(saveCount)
    }
}
