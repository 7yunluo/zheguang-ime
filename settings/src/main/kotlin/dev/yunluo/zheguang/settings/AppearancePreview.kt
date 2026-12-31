// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Stable
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Dp
import dev.yunluo.zheguang.core.AppearanceScope
import dev.yunluo.zheguang.core.KeyboardLayoutKind
import dev.yunluo.zheguang.core.KeyboardLook
import dev.yunluo.zheguang.core.KeyboardMetricsCalculator
import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.Drawable
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.yunluo.zheguang.core.EditRow
import dev.yunluo.zheguang.core.EditRowLayout
import dev.yunluo.zheguang.core.EditRowPreset
import dev.yunluo.zheguang.core.KeyboardEffectConfig
import dev.yunluo.zheguang.core.KeyboardLayouts
import dev.yunluo.zheguang.core.KeyboardOrientation
import dev.yunluo.zheguang.core.KeyboardProfile
import dev.yunluo.zheguang.core.KeyboardSpec
import dev.yunluo.zheguang.core.KeyboardThemeMode
import dev.yunluo.zheguang.core.QuickPunctuation
import dev.yunluo.zheguang.imeview.KeyboardPreviewView
import dev.yunluo.zheguang.imeview.NavigationBarInsets
import dev.yunluo.zheguang.imeview.KeyboardSkin
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import dev.yunluo.zheguang.settings.liquid.LiquidGlassPillBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 按当前屏幕方向挑一个预览朝向。 */
internal fun defaultPreviewOrientation(context: Context): KeyboardOrientation =
    KeyboardOrientation.of(context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)

/**
 * 预览用的键盘布局声明，跟输入法里同一份。
 *
 * @param editRow 拖动调整中的临时编辑区排布，为空时按设置里的值
 */
internal fun previewLayoutSpec(
    context: android.content.Context,
    kind: KeyboardLayoutKind,
    showToolbar: Boolean,
    editRow: EditRowLayout? = null,
): KeyboardSpec = when (kind) {
    KeyboardLayoutKind.NINE -> KeyboardLayouts.nineKey(
        chinese = true,
        showToolbar = showToolbar,
        editRow = editRow ?: ZgSettings.editRowLayout(context, EditRowPreset.NINE),
        tools = ZgSettings.toolBarTools(context),
        toolbarAppIcon = ZgSettings.toolbarAppIcon(context),
    )
    KeyboardLayoutKind.QWERTY -> KeyboardLayouts.qwerty(
        chinese = true,
        showToolbar = showToolbar,
        punctuation = QuickPunctuation.resolve(ZgSettings.quickPunctuation(context)),
        punctuationSwipe = ZgSettings.quickPunctuationSwipe(context),
        editRow = editRow ?: ZgSettings.editRowLayout(
            context,
            EditRow.resolvePreset(KeyboardLayoutKind.QWERTY, ZgSettings.editRowPreset(context)),
        ),
        shiftSeparator = ZgSettings.shiftSeparatorEnabled(context),
        tools = ZgSettings.toolBarTools(context),
        toolbarAppIcon = ZgSettings.toolbarAppIcon(context),
    )
}

/**
 * 按用户当前实际切换的键盘（输入布局 + 语言）生成预览布局声明，跟输入法里同一份。
 *
 * @param editRow 拖动调整中的临时编辑区排布，为空或预设不匹配时按设置里的值
 */
internal fun activePreviewLayoutSpec(
    context: android.content.Context,
    inputLayout: String,
    inputLanguage: String,
    showToolbar: Boolean,
    editRow: EditRowLayout? = null,
): KeyboardSpec {
    val tools = ZgSettings.toolBarTools(context)
    val appIcon = ZgSettings.toolbarAppIcon(context)
    val punctuation = QuickPunctuation.resolve(ZgSettings.quickPunctuation(context))
    val punctuationSwipe = ZgSettings.quickPunctuationSwipe(context)
    val shiftSeparator = ZgSettings.shiftSeparatorEnabled(context)
    val nineEditRow = editRow?.takeIf { it.preset == EditRowPreset.NINE }
        ?: ZgSettings.editRowLayout(context, EditRowPreset.NINE)
    val qwertyEditRow = editRow?.takeIf { it.preset != EditRowPreset.NINE }
        ?: ZgSettings.editRowLayout(
            context,
            EditRow.resolvePreset(KeyboardLayoutKind.QWERTY, ZgSettings.editRowPreset(context)),
        )
    if (inputLanguage != ZgSettings.LANGUAGE_CHINESE) {
        val japanese = inputLanguage == ZgSettings.LANGUAGE_JAPANESE
        val cantonese = inputLanguage == ZgSettings.LANGUAGE_CANTONESE
        return KeyboardLayouts.qwerty(
            chinese = cantonese,
            showToolbar = showToolbar,
            punctuation = punctuation,
            punctuationSwipe = punctuationSwipe,
            japanese = japanese,
            languageLabel = if (cantonese) "粤" else null,
            languageCode = inputLanguage,
            editRow = qwertyEditRow,
            shiftSeparator = if (japanese) false else shiftSeparator,
            tools = tools,
            toolbarAppIcon = appIcon,
        )
    }
    return when (inputLayout) {
        ZgSettingsKeys.LAYOUT_NINE -> KeyboardLayouts.nineKey(
            chinese = true,
            showToolbar = showToolbar,
            languageCode = inputLanguage,
            editRow = nineEditRow,
            tools = tools,
            toolbarAppIcon = appIcon,
        )
        ZgSettingsKeys.LAYOUT_STROKE -> KeyboardLayouts.stroke(
            showToolbar = showToolbar,
            languageCode = inputLanguage,
            editRow = nineEditRow,
            punctuationSwipe = punctuationSwipe,
            tools = tools,
            toolbarAppIcon = appIcon,
        )
        ZgSettingsKeys.LAYOUT_CANGJIE -> KeyboardLayouts.cangjie(
            showToolbar = showToolbar,
            punctuation = punctuation,
            punctuationSwipe = punctuationSwipe,
            languageCode = inputLanguage,
            editRow = qwertyEditRow,
            tools = tools,
            toolbarAppIcon = appIcon,
        )
        ZgSettingsKeys.LAYOUT_ZHUYIN -> KeyboardLayouts.zhuyin(
            showToolbar = showToolbar,
            languageCode = inputLanguage,
            editRow = qwertyEditRow,
            tools = tools,
            toolbarAppIcon = appIcon,
        )
        ZgSettingsKeys.LAYOUT_HANDWRITING -> KeyboardLayouts.handwriting(
            showToolbar = showToolbar,
            languageCode = inputLanguage,
            editRow = nineEditRow,
            tools = tools,
            toolbarAppIcon = appIcon,
        )
        ZgSettingsKeys.LAYOUT_VOICE -> KeyboardLayouts.voice(
            showToolbar = showToolbar,
            tools = tools,
            toolbarAppIcon = appIcon,
        )
        else -> KeyboardLayouts.qwerty(
            chinese = true,
            showToolbar = showToolbar,
            punctuation = punctuation,
            punctuationSwipe = punctuationSwipe,
            languageCode = inputLanguage,
            editRow = qwertyEditRow,
            shiftSeparator = shiftSeparator,
            tools = tools,
            toolbarAppIcon = appIcon,
        )
    }
}

/** 预览用的外观：设置里的整套外观，加上底色不透明度、两种圆角与按键间距。 */
internal data class PreviewLook(
    val look: KeyboardLook,
    val boardAlpha: Float,
    val cornerRadiusDp: Float,
    val boardCornerRadiusDp: Float,
    val keyGapDp: Float,
)

/** 拖动中的临时外观：只叠在预览上，抬手写进设置后清掉。 */
@Stable
internal class LookDraft {
    var edit: ((PreviewLook) -> PreviewLook)? by mutableStateOf(null)
        private set

    /** 拖动中的临时编辑区排布，跑在键盘预览上。 */
    var editRow: EditRowLayout? by mutableStateOf(null)
        private set

    /** 换上一份临时改动，预览立刻按它重画。 */
    fun live(change: (PreviewLook) -> PreviewLook) {
        edit = change
    }

    /** 换一份临时编辑区排布。 */
    fun liveEditRow(layout: EditRowLayout?) {
        editRow = layout
    }

    /** 丢掉临时改动，回到设置里的值。 */
    fun clear() {
        edit = null
        editRow = null
    }
}

/** 页面级的外观草稿。 */
@Composable
internal fun rememberLookDraft(): LookDraft = remember { LookDraft() }

/** 预览视图的句柄，手势层用它把触点换成键位。 */
internal class PreviewHandle {
    internal var view: KeyboardPreviewView? = null

    /** 按给定像素尺寸画一张同外观的键盘截图，由预览在每次重建时挂上。 */
    @Volatile
    internal var thumbnail: ((widthPx: Int, heightPx: Int) -> Bitmap?)? = null

    /** 触点下的可定制键位。 */
    fun keyIdAt(position: Offset): String? = view?.keyIdAt(position.x, position.y)

    /** 键位在预览里的矩形。 */
    fun keyBounds(styleId: String): RectF? = view?.keyBounds(styleId)

    /**
     * 把预览当前的样子截成卡片框那个比例的缩略图。
     *
     * 不复用页面上那把预览，而是按卡片的宽高比临时排一把同外观的键盘再截，键高按「内容正好铺满整张卡」
     * 反算，所以缩略图里整把键盘都在、四边贴满，既不裁键也不留白。
     */
    fun snapshot(widthPx: Int = PRESET_THUMB_PX): Bitmap? = runCatching {
        val render = thumbnail ?: return null
        val width = widthPx.coerceAtLeast(1)
        val height = (width / PRESET_THUMB_RATIO).roundToInt().coerceAtLeast(1)
        render(width, height)
    }.getOrNull()
}

/** 预设缩略图的宽高比，卡片与截图两边用同一个值。 */
internal const val PRESET_THUMB_RATIO = 1.6f

/** 预设缩略图的像素宽度，存进主题文件前会再按长边收紧。 */
internal const val PRESET_THUMB_PX = 960

/** 预设卡片列表展示用的缩略图宽度（卡片本身约 160dp 宽，省掉 4 倍像素渲染与内存开销）。 */
internal const val PRESET_CARD_THUMB_PX = 480

/**
 * 按给定像素尺寸临时排一把预览键盘并截成图。
 *
 * @param keyGapDp 同一行相邻按键的左右间距
 */
internal fun renderPreviewThumbnail(
    context: Context,
    spec: KeyboardSpec,
    skin: KeyboardSkin,
    effectConfig: KeyboardEffectConfig,
    widthPx: Int,
    heightPx: Int,
    stickerProvider: (String) -> Drawable?,
    punctMarks: List<String>,
    keyGapDp: Float,
): Bitmap? = runCatching {
    val density = context.resources.displayMetrics.density
    // 键高按「键盘内容高度正好等于缩略图高度」反算：contentHeightPx 对键高是线性的
    val rows = spec.rows.size
    val weights = if (spec.rowWeights.size == rows) spec.rowWeights else List(rows) { 1f }
    val hasToolbar = spec.rows.firstOrNull()?.takeIf { it.isNotEmpty() }?.all { it.isTool } == true
    val contentWeight = (if (hasToolbar) weights.drop(1) else weights).sum().coerceAtLeast(0.01f)
    val basePx = KeyboardMetricsCalculator.contentHeightPx(spec, 0f, density)
    val keyHeightDp = ((heightPx - basePx) / (contentWeight * density)).coerceAtLeast(1f)
    val view = KeyboardPreviewView(context)
    view.bind(
        layout = spec,
        skin = skin,
        effectConfig = effectConfig,
        realWidthPx = widthPx,
        keyHeightDp = keyHeightDp,
        stickerProvider = stickerProvider,
        punctMarks = punctMarks,
        bottomInsetPx = 0,
        keyGapDp = keyGapDp,
    )
    view.measure(
        View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
    )
    view.layout(0, 0, widthPx, heightPx)
    val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
    view.draw(Canvas(bitmap))
    bitmap
}.getOrNull()

/**
 * 设置页里的键盘预览：按真实键盘尺寸排版后整体缩小，字体、贴图、边框都与输入法一致。
 *
 * @param state 用来在设置变化时重建皮肤
 * @param layout 预览的键盘布局
 * @param orientation 预览按哪个朝向排版，决定背景图与框的宽高比
 * @param mode 预览按浅色还是深色画
 * @param draft 拖动中的临时外观
 * @param selectedKeyIds 选键模式里高亮的键
 * @param onKeyPicked 非空时进入选键模式，点键只回调键位 id
 * @param handle 交给手势层换算坐标
 * @param overlay 叠在键盘上的手势层
 * @param maxHeight 预览框的高度上限，null 时按屏幕高度算
 * @param layoutWidth 预览可用的最大宽度，null 时用容器宽度
 * @param candidateRow 键盘上面那一行，用来放候选栏小样，宽度跟键盘一致
 */
@Composable
internal fun KeyboardLivePreview(
    state: SettingsUiState,
    layout: KeyboardLayoutKind,
    orientation: KeyboardOrientation,
    mode: KeyboardThemeMode,
    modifier: Modifier = Modifier,
    showToolbar: Boolean = true,
    draft: LookDraft? = null,
    selectedKeyIds: Set<String> = emptySet(),
    onKeyPicked: ((String) -> Unit)? = null,
    handle: PreviewHandle? = null,
    maxHeight: Dp? = null,
    layoutWidth: Dp? = null,
    candidateRow: (@Composable (Dp) -> Unit)? = null,
    overlay: @Composable BoxScope.() -> Unit = {},
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    // 用物理屏幕尺寸算预览，不能用 LocalConfiguration：软键盘 adjustResize 时窗口高度会缩，
    // 预览框会跟着变矮，看起来就是呼出键盘时闪一下。
    val displayMetrics = context.resources.displayMetrics
    val screenWidthDp = (displayMetrics.widthPixels / density.density).roundToInt()
    val screenHeightDp = (displayMetrics.heightPixels / density.density).roundToInt()
    // 真实键盘宽度：输入法占满屏幕宽，预览按对应朝向的屏幕宽度排版再缩小
    val previewWidthDp = remember(configuration.orientation, orientation, screenWidthDp, screenHeightDp) {
        val shortSide = minOf(screenWidthDp, screenHeightDp)
        val longSide = maxOf(screenWidthDp, screenHeightDp)
        if (orientation == KeyboardOrientation.LANDSCAPE) longSide else shortSide
    }
    val realWidthPx = remember(previewWidthDp, density) {
        with(density) { previewWidthDp.dp.roundToPx() }
    }
    val spec = remember(
        previewWidthDp,
        layout,
        state.inputLayout,
        state.inputLanguage,
        showToolbar,
        state.quickPunctuation,
        state.quickPunctuationSwipe,
        state.shiftSeparatorEnabled,
        state.editRowPreset,
        state.editRowClassic,
        state.editRowCompact,
        state.editRowNine,
        state.toolBarTools,
        state.toolbarAppIcon,
        draft?.editRow,
    ) {
        activePreviewLayoutSpec(
            context = context,
            inputLayout = state.inputLayout,
            inputLanguage = state.inputLanguage,
            showToolbar = showToolbar,
            editRow = draft?.editRow,
        )
    }
    // 九键、笔画与手写带标点条占位键，预览里照真机铺上同一份标点
    val punctMarks = remember(state.inputLayout, state.inputLanguage, layout, state.ninePunctuation) {
        val hasPunctStrip = state.inputLanguage == ZgSettings.LANGUAGE_CHINESE && (
            state.inputLayout == ZgSettingsKeys.LAYOUT_NINE ||
                state.inputLayout == ZgSettingsKeys.LAYOUT_STROKE ||
                state.inputLayout == ZgSettingsKeys.LAYOUT_HANDWRITING
            )
        if (hasPunctStrip) {
            QuickPunctuation.resolveNine(ZgSettings.ninePunctuation(context))
        } else {
            emptyList()
        }
    }
    // 背景图解码放到 IO 线程，组合里只等结果
    val backgroundName = state.keyBackgroundImages[orientation].fileName
    val storedBackground by produceState<Drawable?>(null, backgroundName) {
        // 换朝向时先清掉上一张，等新图解码完再上屏
        value = null
        value = withContext(Dispatchers.IO) { KeyboardLookSkins.background(context, backgroundName) }
    }
    val toolbarBgName = state.toolbarBgImage
    val storedToolbarBackground by produceState<Drawable?>(null, toolbarBgName) {
        value = null
        value = withContext(Dispatchers.IO) { KeyboardLookSkins.background(context, toolbarBgName) }
    }
    val dark = mode == KeyboardThemeMode.DARK
    // 预览永远按「这行布局 + 这个朝向 + 这个深浅色」那一套配置取外观
    val scope = remember(layout, orientation, mode) { AppearanceScope(layout, orientation, mode) }
    val appearanceKey = state.appearanceRenderKey()
    val effectKey = state.effectRenderKey()
    val tokens = remember(state.keyboardColorSource, state.keyboardSeedColor, dark) {
        KeyboardPalettes.tokens(context, dark)
    }
    val baseLook = remember(appearanceKey, scope) {
        PreviewLook(
            look = ZgSettings.keyboardLook(context, scope),
            boardAlpha = ZgSettings.keyboardAlpha(context, scope),
            cornerRadiusDp = ZgSettings.keyCornerRadius(context, scope),
            boardCornerRadiusDp = ZgSettings.keyboardCornerRadius(context, scope),
            keyGapDp = ZgSettings.keyGapDp(context, scope),
        )
    }
    val edit = draft?.edit
    val shownLook = if (edit != null) edit(baseLook) else baseLook
    val skin = remember(tokens, shownLook, storedBackground, storedToolbarBackground, dark, orientation) {
        KeyboardLookSkins.skin(
            context = context,
            dark = dark,
            backgroundImage = storedBackground,
            look = shownLook.look,
            boardAlpha = shownLook.boardAlpha,
            cornerRadiusDp = shownLook.cornerRadiusDp,
            boardCornerRadiusDp = shownLook.boardCornerRadiusDp,
            orientation = orientation,
            tokens = tokens,
            toolbarBackgroundImage = storedToolbarBackground,
        )
    }
    val effectConfig = remember(effectKey, scope) { ZgSettings.effectConfig(context, scope) }
    val previewWindow = LocalView.current
    val reportedNavPx = remember(previewWindow) { NavigationBarInsets.reported(previewWindow) }
    // 预览跟真机一样让出导航栏那一段，横屏导航条在侧边不用留
    val bottomInsetPx = remember(context, orientation, reportedNavPx) {
        if (orientation == KeyboardOrientation.LANDSCAPE) {
            0
        } else {
            NavigationBarInsets.bottomInsetPx(context, reportedNavPx)
        }
    }
    // 只用于预览的键高按模拟形态取，横屏预览才跟键盘实际高度一致
    val previewProfile = remember(previewWidthDp, orientation) {
        KeyboardProfile.key(
            widthDp = previewWidthDp.toFloat(),
            landscape = orientation == KeyboardOrientation.LANDSCAPE,
        )
    }
    val previewKeyHeightDp = remember(state.keyHeightDp, previewProfile) {
        ZgSettings.keyHeightDp(context, previewProfile)
    }
    // 预览框按「26 键 + 工具条」的比例定下来，换分段、换布局都不改框的大小
    val frameHeightPx = remember(previewWidthDp, previewKeyHeightDp, bottomInsetPx, density) {
        val reference = previewLayoutSpec(context, KeyboardLayoutKind.QWERTY, showToolbar = true)
        KeyboardMetricsCalculator.contentHeightPx(reference, previewKeyHeightDp, density.density) + bottomInsetPx
    }
    val previewView = remember { mutableStateOf<KeyboardPreviewView?>(null) }
    // 预览框高度：外面给了上限就用它，否则按屏幕高度算
    val heightCap = maxHeight
        ?: minOf(screenHeightDp.dp * PREVIEW_HEIGHT_FRACTION, PREVIEW_MAX_HEIGHT)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        // 高度封顶，宽度按真实键盘比例跟着缩；键盘在框里按「适应边框」等比放进去
        val availableWidth = layoutWidth?.let { minOf(maxWidth, it) } ?: maxWidth
        val aspect = realWidthPx.toFloat() / frameHeightPx.coerceAtLeast(1)
        val frameWidth = minOf(availableWidth, heightCap * aspect)
        // 上边保持直角，键盘自己的背景圆角才露得出来；底边与真键盘一样贴底，只做外框圆角
        val frameShape = RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            candidateRow?.invoke(frameWidth)
            Box(
                modifier = Modifier
                    .width(frameWidth)
                    .height(frameWidth / aspect)
                    .shadow(
                        elevation = 6.dp,
                        shape = frameShape,
                        ambientColor = Color.Black.copy(alpha = 0.16f),
                        spotColor = Color.Black.copy(alpha = 0.2f),
                    )
                    .clip(frameShape)
                    // 框底当作键盘下面的应用内容，底色透明度与背景圆角才看得出来
                    .background(MiuixTheme.colorScheme.surfaceContainerHighest),
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = {
                        KeyboardPreviewView(it).also { view ->
                            previewView.value = view
                            handle?.view = view
                        }
                    },
                    update = { view ->
                        handle?.view = view
                        handle?.thumbnail = { widthPx, heightPx ->
                            renderPreviewThumbnail(
                                context = context,
                                spec = spec,
                                skin = skin,
                                effectConfig = effectConfig,
                                widthPx = widthPx,
                                heightPx = heightPx,
                                stickerProvider = { name -> KeyboardLookSkins.sticker(context, name) },
                                punctMarks = punctMarks,
                                keyGapDp = shownLook.keyGapDp,
                            )
                        }
                        view.onKeyPicked = onKeyPicked
                        view.selectedKeyIds = selectedKeyIds
                        view.bind(
                            layout = spec,
                            skin = skin,
                            effectConfig = effectConfig,
                            realWidthPx = realWidthPx,
                            keyHeightDp = previewKeyHeightDp,
                            stickerProvider = { name: String -> KeyboardLookSkins.sticker(context, name) },
                            punctMarks = punctMarks,
                            bottomInsetPx = bottomInsetPx,
                            keyGapDp = shownLook.keyGapDp,
                        )
                    },
                )
                overlay()
                // 选键模式：点按交给 Compose 手势层
                if (onKeyPicked != null) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .pointerInput(onKeyPicked) {
                                detectTapGestures { offset ->
                                    previewView.value?.keyIdAt(offset.x, offset.y)?.let(onKeyPicked)
                                }
                            },
                    )
                }
            }
        }
    }
}

/** 预览下面的一行操作提示。 */
@Composable
internal fun PreviewCaption(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        fontSize = 12.sp,
        color = MiuixTheme.colorScheme.onBackgroundVariant,
        modifier = modifier.padding(top = 6.dp),
    )
}

/** 竖屏 / 横屏的胶囊切换。 */
@Composable
internal fun PreviewOrientationSwitch(
    selected: KeyboardOrientation,
    onSelect: (KeyboardOrientation) -> Unit,
    modifier: Modifier = Modifier,
) {
    SegmentedPills(
        options = KeyboardOrientation.entries.map { it.label },
        selectedIndex = selected.ordinal,
        onSelect = { onSelect(KeyboardOrientation.entries[it]) },
        modifier = modifier,
    )
}

/** 浅色 / 深色的胶囊切换。 */
@Composable
internal fun PreviewThemeModeSwitch(
    selected: KeyboardThemeMode,
    onSelect: (KeyboardThemeMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    SegmentedPills(
        options = KeyboardThemeMode.entries.map { it.label },
        selectedIndex = selected.ordinal,
        onSelect = { onSelect(KeyboardThemeMode.entries[it]) },
        modifier = modifier,
    )
}

/** 预览下面的两个切换：横竖屏、深浅色。 */
@Composable
internal fun PreviewToolSwitches(
    orientation: KeyboardOrientation,
    onOrientation: (KeyboardOrientation) -> Unit,
    mode: KeyboardThemeMode,
    onThemeMode: (KeyboardThemeMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PreviewOrientationSwitch(selected = orientation, onSelect = onOrientation)
        PreviewThemeModeSwitch(selected = mode, onSelect = onThemeMode)
    }
}

/**
 * 一组胶囊分段按钮，直接复用底栏与侧栏的滑动轨道、阻尼拖动、按压高光与液态玻璃透镜。
 *
 * @param fill 为 true 时各段等分整行宽度
 * @param onCard 为 true 时落在设置卡片内部，轨道改用更深一档的容器色以区分卡片底色
 */
@Composable
internal fun SegmentedPills(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    fill: Boolean = false,
    onCard: Boolean = false,
) {
    val glass = LocalLiquidGlass.current
    val surfaceColor = if (onCard) {
        if (glass) {
            lerp(MiuixTheme.colorScheme.background, MiuixTheme.colorScheme.surfaceContainer, GLASS_CARD_ALPHA)
        } else {
            MiuixTheme.colorScheme.surfaceContainer
        }
    } else {
        MiuixTheme.colorScheme.background
    }
    val barTint = if (onCard) MiuixTheme.colorScheme.surfaceContainerHigh else MiuixTheme.colorScheme.surfaceContainer
    val pressedScale = when {
        !fill || options.size >= 4 -> 78f / 56f
        options.size == 3 -> 1.24f
        else -> 1.16f
    }
    LiquidGlassPillBar(
        count = options.size,
        selectedIndex = selectedIndex,
        onSelect = onSelect,
        backdrop = null,
        isBlurActive = glass,
        modifier = modifier,
        fill = fill,
        barTint = barTint,
        localSurfaceColor = surfaceColor,
        pressedScale = pressedScale,
        barPadding = 4.dp,
        elevated = false,
    ) { index ->
        Text(
            text = options[index],
            fontSize = if (fill && options.size < 7) 13.sp else 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(
                horizontal = if (fill) (if (options.size >= 7) 2.dp else 4.dp) else 14.dp,
                vertical = if (fill) 6.dp else 4.dp,
            ),
        )
    }
}

/** 预览最多占屏幕高度的比例。 */
private const val PREVIEW_HEIGHT_FRACTION = 0.22f

/** 预览的高度上限。 */
private val PREVIEW_MAX_HEIGHT = 200.dp
