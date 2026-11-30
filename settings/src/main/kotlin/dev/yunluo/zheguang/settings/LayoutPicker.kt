// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.viewinterop.AndroidView
import dev.yunluo.zheguang.core.AppearanceScope
import dev.yunluo.zheguang.core.EditRowPreset
import dev.yunluo.zheguang.core.KeyboardEffectConfig
import dev.yunluo.zheguang.core.KeyboardLayoutKind
import dev.yunluo.zheguang.core.KeyboardLayouts
import dev.yunluo.zheguang.core.KeyboardMetricsCalculator
import dev.yunluo.zheguang.core.KeyboardSpec
import dev.yunluo.zheguang.core.KeyboardThemeMode
import dev.yunluo.zheguang.core.QuickPunctuation
import dev.yunluo.zheguang.imeview.KeyboardPreviewView
import dev.yunluo.zheguang.imeview.KeyboardSkin
import kotlin.math.absoluteValue
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Ok
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 横向选择里的一页：一种输入方式。
 *
 * @param layout `input_layout` 取值
 */
internal data class LayoutChoice(
    val layout: String,
    val title: String,
    val caption: String,
)

/** 这一页沿用哪一套外观配置：只有九键有自己的，其余都是 26 键那套。 */
internal val LayoutChoice.kind: KeyboardLayoutKind
    get() = if (layout == ZgSettingsKeys.LAYOUT_NINE) KeyboardLayoutKind.NINE else KeyboardLayoutKind.QWERTY

/** 预览下面那一行方案的高度：上下间距 + 一行文字。 */
private val CHOICE_ROW_HEIGHT = 68.dp

/** 左右露出的相邻页宽度，提示这一排还能左右滑。 */
private val PREVIEW_PEEK = 52.dp

/** 页与页之间的间隔。 */
private val PREVIEW_PAGE_SPACING = 16.dp

/** 整排离卡片左右各留的距离。 */
private val PREVIEW_SIDE_INSET = 6.dp

/** 露在两侧的相邻页淡到多淡。 */
private const val PEEK_ALPHA = 0.75f

/** 横向选择的输入方式表，顺序即页面顺序。 */
internal val LAYOUT_CHOICES: List<LayoutChoice> = listOf(
    LayoutChoice(ZgSettingsKeys.LAYOUT_QWERTY, "26 键", "全拼 / 双拼"),
    LayoutChoice(ZgSettingsKeys.LAYOUT_NINE, "9 键 T9", "九宫格拼音"),
    LayoutChoice(ZgSettingsKeys.LAYOUT_STROKE, "笔画", "九宫格"),
    LayoutChoice(ZgSettingsKeys.LAYOUT_CANGJIE, "仓颉", "26 键字根"),
    LayoutChoice(ZgSettingsKeys.LAYOUT_ZHUYIN, "注音", "大千键位"),
    LayoutChoice(ZgSettingsKeys.LAYOUT_HANDWRITING, "手写", "手写板"),
    LayoutChoice(ZgSettingsKeys.LAYOUT_VOICE, "语音", "按住说话"),
)

/** 当前设置对应第几页；认不出来按第一页算。 */
internal fun selectedLayoutIndex(layout: String): Int =
    LAYOUT_CHOICES.indexOfFirst { it.layout == layout }.coerceAtLeast(0)

/** 选中某一页。 */
internal fun SettingsModel.applyLayoutChoice(index: Int) {
    LAYOUT_CHOICES.getOrNull(index)?.let { setInputLayout(it.layout) }
}

/**
 * 输入方式的横向选择：一页一种键盘，上面是真键盘预览，下面那一行点一下选中。
 *
 * 左右滑动只换页，不动设置——划线、点预览都算浏览，只有点下面那一行才真的换键盘。
 */
@Composable
internal fun InputLayoutPicker(
    selectedIndex: Int,
    modifier: Modifier = Modifier,
    onSelected: (Int) -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val dark = KeyboardPalettes.isDark(context)
    val mode = if (dark) KeyboardThemeMode.DARK else KeyboardThemeMode.LIGHT
    // 预览与真机同一个朝向与深浅色，外观也按这个配置取
    val orientation = remember(context) { defaultPreviewOrientation(context) }
    val realWidthPx = remember(context) { context.resources.displayMetrics.widthPixels }
    val keyHeightDp = remember(context) { ZgSettings.keyHeightDp(context) }
    val specs = remember(context, mode, orientation) {
        LAYOUT_CHOICES.map { layoutChoiceSpec(context, it, showToolbar = true) }
    }
    // 背景图不参与选择页预览，按键配色、圆角、字体仍按各自配置走
    val skins = remember(context, dark, mode, orientation) {
        LAYOUT_CHOICES.map { choice ->
            val scope = AppearanceScope(choice.kind, orientation, mode)
            KeyboardLookSkins.skin(
                context = context,
                dark = dark,
                backgroundImage = null,
                look = ZgSettings.keyboardLook(context, scope),
                boardAlpha = ZgSettings.keyboardAlpha(context, scope),
                cornerRadiusDp = ZgSettings.keyCornerRadius(context, scope),
                boardCornerRadiusDp = ZgSettings.keyboardCornerRadius(context, scope),
                orientation = orientation,
            )
        }
    }
    val effects = remember(context, mode, orientation) {
        LAYOUT_CHOICES.map { ZgSettings.effectConfig(context, AppearanceScope(it.kind, orientation, mode)) }
    }
    val keyGaps = remember(context, mode, orientation) {
        LAYOUT_CHOICES.map { ZgSettings.keyGapDp(context, AppearanceScope(it.kind, orientation, mode)) }
    }
    // 九键与笔画的左列是标点条的占位键，预览里照真机铺上同一份标点
    val marks = remember(context) {
        LAYOUT_CHOICES.map { choice ->
            when (choice.layout) {
                ZgSettingsKeys.LAYOUT_NINE,
                ZgSettingsKeys.LAYOUT_STROKE,
                -> QuickPunctuation.resolveNine(ZgSettings.ninePunctuation(context))

                else -> emptyList()
            }
        }
    }

    val pager = rememberPagerState(
        initialPage = selectedIndex.coerceIn(LAYOUT_CHOICES.indices),
        pageCount = { LAYOUT_CHOICES.size },
    )
    // 设置从别处变了（例如选双拼方案后切回 26 键），把页跟过去
    LaunchedEffect(selectedIndex) {
        if (!pager.isScrollInProgress && pager.currentPage != selectedIndex) {
            pager.animateScrollToPage(selectedIndex.coerceIn(LAYOUT_CHOICES.indices))
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        // 键盘按真机宽度排版再等比缩进这一页，高度跟着缩；页宽要让出左右露出的那一条
        val pageWidth = (maxWidth - (PREVIEW_PEEK + PREVIEW_SIDE_INSET) * 2 - PREVIEW_PAGE_SPACING)
            .coerceAtLeast(1.dp)
        val scale = if (realWidthPx > 0) with(density) { pageWidth.toPx() } / realWidthPx else 1f
        val heights = remember(specs, scale, keyHeightDp, density.density) {
            specs.map {
                (KeyboardMetricsCalculator.contentHeightPx(it, keyHeightDp, density.density) * scale /
                    density.density).dp + CHOICE_ROW_HEIGHT
            }
        }
        val pageHeight by animateDpAsState(
            targetValue = heights[pager.currentPage.coerceIn(heights.indices)],
            label = "layoutPreviewHeight",
        )
        HorizontalPager(
            state = pager,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = PREVIEW_SIDE_INSET)
                .height(pageHeight)
                // 露出的相邻页只画在卡片里，不往卡片外冒
                .clipToBounds(),
            // 两边留出相邻页的一条边，看得出还能左右滑
            contentPadding = PaddingValues(horizontal = PREVIEW_PEEK),
            pageSpacing = PREVIEW_PAGE_SPACING,
        ) { page ->
            // 露在两侧的相邻页淡一点，在绘制阶段读滑动进度，避免翻页时每帧重组所有键盘预览
            Box(
                modifier = Modifier.graphicsLayer {
                    val offset = ((pager.currentPage - page) + pager.currentPageOffsetFraction).absoluteValue
                    alpha = lerp(PEEK_ALPHA, 1f, (1f - offset).coerceIn(0f, 1f))
                },
            ) {
                LayoutChoicePage(
                    choice = LAYOUT_CHOICES[page],
                    spec = specs[page],
                    skin = skins[page],
                    effect = effects[page],
                    marks = marks[page],
                    keyGapDp = keyGaps[page],
                    keyHeightDp = keyHeightDp,
                    realWidthPx = realWidthPx,
                    selected = page == selectedIndex,
                    index = page,
                    count = LAYOUT_CHOICES.size,
                    onSelect = { onSelected(page) },
                )
            }
        }
    }
}

/** 一页的内容：真键盘预览 + 带勾选的方案行 + 页码。 */
@Composable
private fun LayoutChoicePage(
    choice: LayoutChoice,
    spec: KeyboardSpec,
    skin: KeyboardSkin,
    effect: KeyboardEffectConfig,
    marks: List<String>,
    keyGapDp: Float,
    keyHeightDp: Float,
    realWidthPx: Int,
    selected: Boolean,
    index: Int,
    count: Int,
    onSelect: () -> Unit,
) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(12.dp)
    // 每页自己一块底板，左右露出去的那一条才看得出是「下一页」
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(MiuixTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f))
            .padding(top = 8.dp),
    ) {
        AndroidView(
            factory = { KeyboardPreviewView(it) },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp)
                .clip(shape),
            update = { view ->
                view.bind(
                    layout = spec,
                    skin = skin,
                    effectConfig = effect,
                    realWidthPx = realWidthPx,
                    keyHeightDp = keyHeightDp,
                    stickerProvider = { name -> KeyboardLookSkins.sticker(context, name) },
                    punctMarks = marks,
                    keyGapDp = keyGapDp,
                )
            },
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(50))
                    .background(
                        if (selected) {
                            MiuixTheme.colorScheme.primary.copy(alpha = 0.16f)
                        } else {
                            MiuixTheme.colorScheme.onBackground.copy(alpha = 0.05f)
                        },
                    )
                    .clickable(onClick = onSelect)
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 勾选位固定占着，滑动时方案名不会左右跳
                Box(modifier = Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                    if (selected) {
                        Icon(
                            imageVector = MiuixIcons.Ok,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MiuixTheme.colorScheme.primary,
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = choice.title,
                    fontSize = 15.sp,
                    color = MiuixTheme.colorScheme.onBackground,
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = choice.caption,
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onBackgroundVariant,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .border(1.5.dp, MiuixTheme.colorScheme.outline, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "${index + 1}/$count",
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onBackgroundVariant,
                )
            }
        }
    }
}

/** 某一页的键盘布局声明，与真机这个输入方式同一份。 */
private fun layoutChoiceSpec(
    context: android.content.Context,
    choice: LayoutChoice,
    showToolbar: Boolean,
): KeyboardSpec {
    val tools = ZgSettings.toolBarTools(context)
    val appIcon = ZgSettings.toolbarAppIcon(context)
    return when (choice.layout) {
        ZgSettingsKeys.LAYOUT_NINE,
        ZgSettingsKeys.LAYOUT_QWERTY,
        -> previewLayoutSpec(context, choice.kind, showToolbar)
        ZgSettingsKeys.LAYOUT_STROKE -> KeyboardLayouts.stroke(
            showToolbar = showToolbar,
            editRow = ZgSettings.editRowLayout(context, EditRowPreset.NINE),
            punctuationSwipe = ZgSettings.quickPunctuationSwipe(context),
            tools = tools,
            toolbarAppIcon = appIcon,
        )
        ZgSettingsKeys.LAYOUT_CANGJIE -> KeyboardLayouts.cangjie(
            showToolbar = showToolbar,
            punctuation = QuickPunctuation.resolve(ZgSettings.quickPunctuation(context)),
            punctuationSwipe = ZgSettings.quickPunctuationSwipe(context),
            editRow = ZgSettings.editRowLayout(context, EditRowPreset.CLASSIC),
            tools = tools,
            toolbarAppIcon = appIcon,
        )
        ZgSettingsKeys.LAYOUT_ZHUYIN -> KeyboardLayouts.zhuyin(
            showToolbar = showToolbar,
            editRow = ZgSettings.editRowLayout(context, EditRowPreset.CLASSIC),
            tools = tools,
            toolbarAppIcon = appIcon,
        )
        ZgSettingsKeys.LAYOUT_HANDWRITING -> KeyboardLayouts.handwriting(
            showToolbar = showToolbar,
            editRow = ZgSettings.editRowLayout(context, EditRowPreset.NINE),
            tools = tools,
            toolbarAppIcon = appIcon,
        )
        ZgSettingsKeys.LAYOUT_VOICE -> KeyboardLayouts.voice(
            showToolbar = showToolbar,
            tools = tools,
            toolbarAppIcon = appIcon,
        )
        else -> previewLayoutSpec(context, KeyboardLayoutKind.QWERTY, showToolbar)
    }
}
