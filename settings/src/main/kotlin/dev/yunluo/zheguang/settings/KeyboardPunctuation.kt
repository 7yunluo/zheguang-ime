// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntRect
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import dev.yunluo.zheguang.core.KeyAction
import dev.yunluo.zheguang.core.KeyboardLayouts
import dev.yunluo.zheguang.core.QuickPunctuation
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Delete
import top.yukonga.miuix.kmp.icon.extended.ChevronForward
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.icon.extended.Tune
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 常用标点，点一下就能填进去。 */
private val COMMON_PUNCTUATION = listOf("，", "。", "？", "！", "、", "…", "：", "；")

/** 数字页左列常用的数学符号，点一下就能填进去。 */
private val MATH_SYMBOLS = listOf("+", "-", "×", "÷", "=", "%", "(", ")")

/** 正在编辑的目标：26 键的某个字母键、九键标点条的第几项、数字页符号条的第几项，或者这两条新加的一项。 */
private sealed interface EditTarget {
    data class Key(val key: Char) : EditTarget
    data class Slot(val index: Int) : EditTarget
    data object NewSlot : EditTarget
    data class NumpadSlot(val index: Int) : EditTarget
    data object NewNumpadSlot : EditTarget
}

/** 输入页「快捷标点」入口的摘要：26 键触发方式与标点自动补全状态。 */
internal fun punctuationSummary(state: SettingsUiState): String {
    val swipe = when (state.quickPunctuationSwipe) {
        QuickPunctuation.Swipe.UP -> "26 键上滑"
        QuickPunctuation.Swipe.DOWN -> "26 键下滑"
        QuickPunctuation.Swipe.OFF -> "26 键快捷标点已关闭"
    }
    val pair = if (state.autoPairPunctuation) "成对符号补全" else "符号不补全"
    return "$swipe · $pair"
}

/** 快捷标点页：26 键字母键的滑动标点、九键左侧标点条与数字页左侧符号条。 */
@Composable
internal fun PunctuationPage(model: SettingsModel) {
    val state = model.state
    var editing by remember { mutableStateOf<EditTarget?>(null) }
    var anchor by remember { mutableStateOf(IntRect.Zero) }
    val density = LocalDensity.current
    val rootView = LocalView.current
    // 键盘弹出时那一块会被输入法盖住，输入框不能放到它下面
    val imeBottom = WindowInsets.ime.getBottom(density)
    val imeTop = if (imeBottom > 0) rootView.height - imeBottom else 0

    SettingsGroup(title = "标点自动补全") {
        GlassSwitchPreference(
            title = "成对符号自动补全",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.autoPairPunctuation,
            onCheckedChange = model::setAutoPairPunctuation,
        )
    }

    QuickPunctuationGroup(
        state = state,
        editingKey = (editing as? EditTarget.Key)?.key,
        onSwipeChange = model::setQuickPunctuationSwipe,
        onFlickRatioChange = model::setQuickPunctuationFlickRatio,
        onEditKey = { key, bounds ->
            anchor = bounds
            editing = EditTarget.Key(key)
        },
        onReset = model::resetQuickPunctuation,
    )

    SymbolStripGroup(
        title = "9 键 · 左侧标点条",
        entries = state.ninePunctuation,
        defaults = QuickPunctuation.nineDefaults,
        visibleCells = VISIBLE_CELLS,
        editingSlot = (editing as? EditTarget.Slot)?.index,
        onEditSlot = { index, bounds ->
            anchor = bounds
            editing = EditTarget.Slot(index)
        },
        onAdd = { bounds ->
            anchor = bounds
            editing = EditTarget.NewSlot
        },
        onMove = model::moveNinePunctuation,
        onRemove = model::removeNinePunctuation,
        onReset = model::resetNinePunctuation,
    )

    SymbolStripGroup(
        title = "123 页 · 左侧符号条",
        entries = state.numpadSymbols,
        defaults = QuickPunctuation.numpadDefaults,
        visibleCells = VISIBLE_CELLS,
        editingSlot = (editing as? EditTarget.NumpadSlot)?.index,
        onEditSlot = { index, bounds ->
            anchor = bounds
            editing = EditTarget.NumpadSlot(index)
        },
        onAdd = { bounds ->
            anchor = bounds
            editing = EditTarget.NewNumpadSlot
        },
        onMove = model::moveNumpadSymbol,
        onRemove = model::removeNumpadSymbol,
        onReset = model::resetNumpadSymbols,
    )

    Text(
        text = "这里填的是中文标点，英文键盘下会自动换成对应的半角符号；数字页左侧的符号原样上屏，不做转换。",
        style = MiuixTheme.textStyles.body2,
        color = MiuixTheme.colorScheme.onBackgroundVariant,
        modifier = Modifier.padding(horizontal = 28.dp, vertical = 12.dp),
    )

    val target = editing ?: return
    val swipe = swipeLabel(state.quickPunctuationSwipe)
    when (target) {
        is EditTarget.Key -> {
            val factory = QuickPunctuation.defaults[target.key].orEmpty()
            MarkEditor(
                target = target,
                title = "${target.key.uppercaseChar()} 键 · ${swipe}输入",
                subtitle = if (factory.isEmpty()) "出厂没有标点" else "出厂是「$factory」",
                initial = state.quickPunctuation[target.key].orEmpty(),
                anchor = anchor,
                imeTop = imeTop,
                allowEmpty = true,
                onDismiss = { editing = null },
                onConfirm = { value ->
                    model.setQuickPunctuation(target.key, value)
                    editing = null
                },
            )
        }

        is EditTarget.Slot -> MarkEditor(
            target = target,
            title = "标点条 · 第 ${target.index + 1} 项",
            subtitle = null,
            initial = state.ninePunctuation.getOrNull(target.index).orEmpty(),
            anchor = anchor,
            imeTop = imeTop,
            allowEmpty = false,
            onDismiss = { editing = null },
            onConfirm = { value ->
                model.setNinePunctuation(target.index, value)
                editing = null
            },
        )

        EditTarget.NewSlot -> MarkEditor(
            target = target,
            title = "标点条 · 新加一项",
            subtitle = null,
            initial = "",
            anchor = anchor,
            imeTop = imeTop,
            allowEmpty = false,
            onDismiss = { editing = null },
            onConfirm = { value ->
                model.addNinePunctuation(value)
                editing = null
            },
        )

        is EditTarget.NumpadSlot -> MarkEditor(
            target = target,
            title = "符号条 · 第 ${target.index + 1} 项",
            subtitle = null,
            initial = state.numpadSymbols.getOrNull(target.index).orEmpty(),
            anchor = anchor,
            imeTop = imeTop,
            allowEmpty = false,
            suggestions = MATH_SYMBOLS,
            onDismiss = { editing = null },
            onConfirm = { value ->
                model.setNumpadSymbol(target.index, value)
                editing = null
            },
        )

        EditTarget.NewNumpadSlot -> MarkEditor(
            target = target,
            title = "符号条 · 新加一项",
            subtitle = null,
            initial = "",
            anchor = anchor,
            imeTop = imeTop,
            allowEmpty = false,
            suggestions = MATH_SYMBOLS,
            onDismiss = { editing = null },
            onConfirm = { value ->
                model.addNumpadSymbol(value)
                editing = null
            },
        )
    }
}

/** 快捷标点触发方式的选项。 */
private val SWIPE_OPTIONS = listOf(QuickPunctuation.Swipe.UP, QuickPunctuation.Swipe.DOWN, QuickPunctuation.Swipe.OFF)

/** 触发方式的显示文字。 */
private fun swipeLabel(swipe: QuickPunctuation.Swipe): String = when (swipe) {
    QuickPunctuation.Swipe.UP -> "上滑"
    QuickPunctuation.Swipe.DOWN -> "下滑"
    QuickPunctuation.Swipe.OFF -> "关闭"
}

/** 触发距离滑条的档位：75%–150% 键高，每档 5%。 */
private const val FLICK_RATIO_STEPS = 14

/** 26 键字母键的滑动标点：触发方式、触发距离与每个键的标点。 */
@Composable
private fun QuickPunctuationGroup(
    state: SettingsUiState,
    editingKey: Char?,
    onSwipeChange: (QuickPunctuation.Swipe) -> Unit,
    onFlickRatioChange: (Float) -> Unit,
    onEditKey: (Char, IntRect) -> Unit,
    onReset: () -> Unit,
) {
    val bounds = remember { mutableStateMapOf<Char, IntRect>() }
    val swipe = state.quickPunctuationSwipe
    val changed = QuickPunctuation.keys.count { state.quickPunctuation[it].orEmpty() != QuickPunctuation.defaults[it] }
    val ratioChanged = state.quickPunctuationFlickRatio != QuickPunctuation.FLICK_RATIO_DEFAULT
    // 拖动中的值只喂给示意图，抬手才写回设置
    var liveRatio by remember(state.quickPunctuationFlickRatio) {
        mutableFloatStateOf(state.quickPunctuationFlickRatio)
    }
    SettingsGroup(title = "26 键 · 字母键") {
        OverlayDropdownPreference(
            items = SWIPE_OPTIONS.map(::swipeLabel),
            selectedIndex = SWIPE_OPTIONS.indexOf(swipe),
            title = "快捷标点",
            summary = swipeLabel(swipe),
            startAction = { SettingIcon(MiuixIcons.Tune) },
            onSelectedIndexChange = { index -> onSwipeChange(SWIPE_OPTIONS[index]) },
        )
        if (swipe == QuickPunctuation.Swipe.OFF) return@SettingsGroup
        GroupDivider()
        CommitOnReleaseSlider(
            title = "触发距离",
            value = state.quickPunctuationFlickRatio,
            onCommit = onFlickRatioChange,
            startAction = { SettingIcon(MiuixIcons.Tune) },
            valueText = { value -> "${(value * 100).toInt()}% 键高" },
            valueRange = QuickPunctuation.FLICK_RATIO_MIN..QuickPunctuation.FLICK_RATIO_MAX,
            steps = FLICK_RATIO_STEPS,
            onLiveChange = { liveRatio = it },
        )
        GroupDivider()
        SwipeReachPreview(
            ratio = liveRatio,
            up = swipe == QuickPunctuation.Swipe.UP,
            mark = state.quickPunctuation['q'].orEmpty(),
        )
        GroupDivider()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 12.dp),
        ) {
            val spec = remember { KeyboardLayouts.qwerty(chinese = true, showToolbar = false) }
            // 只摆有字母键的三行，底行跟标点无关
            val rows = remember(spec) {
                spec.rows.filter { row -> row.any { it.action == KeyAction.TEXT && it.text.singleOrNull() in QuickPunctuation.keys } }
            }
            rows.forEachIndexed { index, row ->
                if (index > 0) Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    // 短行两边按真键盘那样各留半格
                    val inset = (spec.unitWidth - row.sumOf { it.weight.toDouble() }.toFloat()) / 2f
                    if (inset > 0.01f) Spacer(modifier = Modifier.weight(inset))
                    row.forEach { key ->
                        val letter = key.text.singleOrNull()
                            ?.takeIf { key.action == KeyAction.TEXT && it in QuickPunctuation.keys }
                        PreviewKey(
                            label = key.label,
                            weight = key.weight,
                            mark = letter?.let { state.quickPunctuation[it].orEmpty() }.orEmpty(),
                            markAtBottom = swipe == QuickPunctuation.Swipe.DOWN,
                            editable = letter != null,
                            highlighted = letter != null && letter == editingKey,
                            onBounds = { rect -> if (letter != null) bounds[letter] = rect },
                            onClick = { if (letter != null) onEditKey(letter, bounds[letter] ?: IntRect.Zero) },
                        )
                    }
                    if (inset > 0.01f) Spacer(modifier = Modifier.weight(inset))
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
        }
        GroupDivider()
        ArrowPreference(
            title = "恢复默认",
            startAction = { SettingIcon(MiuixIcons.Refresh) },
            enabled = changed > 0 || ratioChanged,
            onClick = onReset,
        )
    }
}

/** 触发距离的示意图：从按键中心往触发方向画一条虚线，虚线那里就是触发位置。 */
@Composable
private fun SwipeReachPreview(ratio: Float, up: Boolean, mark: String) {
    val colors = MiuixTheme.colorScheme
    val density = LocalDensity.current
    val keyHeight = 42.dp
    val keyWidth = 62.dp
    // 从按键中心算起的触发距离
    val reach = keyHeight * ratio
    val labelHeight = 26.dp
    val areaHeight = keyHeight / 2 + reach + labelHeight
    val anchor = if (up) Alignment.BottomCenter else Alignment.TopCenter
    val sign = if (up) -1f else 1f
    val strokeWidth = with(density) { 1.5.dp.toPx() }
    val head = with(density) { 4.dp.toPx() }
    val dash = remember(density) {
        with(density) { PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx())) }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp)
            .height(areaHeight),
        contentAlignment = anchor,
    ) {
        // 按键本体
        Box(
            modifier = Modifier
                .align(anchor)
                .size(width = keyWidth, height = keyHeight)
                .clip(RoundedCornerShape(9.dp))
                .background(colors.onBackgroundVariant.copy(alpha = 0.16f))
                .border(1.dp, colors.onBackgroundVariant.copy(alpha = 0.35f), RoundedCornerShape(9.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "Q",
                style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium),
                color = colors.onSurface,
            )
            if (mark.isNotEmpty()) {
                Text(
                    text = mark,
                    style = TextStyle(fontSize = 11.sp),
                    color = colors.primary,
                    modifier = if (up) {
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(end = 5.dp, top = 2.dp)
                    } else {
                        Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 5.dp, bottom = 2.dp)
                    },
                )
            }
        }
        // 从按键中心伸到触发位置的滑动方向
        Canvas(
            modifier = Modifier
                .align(anchor)
                .offset(y = keyHeight / 2 * sign)
                .size(width = 24.dp, height = reach),
        ) {
            val cx = size.width / 2f
            val start = if (up) size.height else 0f
            val tip = if (up) 0f else size.height
            val base = if (up) head * 2 else size.height - head * 2
            drawLine(
                color = colors.primary.copy(alpha = 0.7f),
                start = Offset(cx, start),
                end = Offset(cx, base),
                strokeWidth = strokeWidth,
                pathEffect = dash,
            )
            val headPath = Path().apply {
                moveTo(cx - head, base)
                lineTo(cx + head, base)
                lineTo(cx, tip)
                close()
            }
            drawPath(headPath, colors.primary.copy(alpha = 0.7f))
        }
        // 触发位置的虚线
        Canvas(
            modifier = Modifier
                .align(anchor)
                .offset(y = (keyHeight / 2 + reach) * sign)
                .fillMaxWidth(0.72f)
                .height(2.dp),
        ) {
            val y = size.height / 2f
            drawLine(
                color = colors.primary,
                start = Offset(0f, y),
                end = Offset(size.width, y),
                strokeWidth = strokeWidth,
                pathEffect = dash,
            )
        }
        Text(
            text = "触发位置",
            style = TextStyle(fontSize = 12.sp),
            color = colors.primary,
            modifier = Modifier
                .align(anchor)
                .offset(y = (keyHeight / 2 + reach + 6.dp) * sign),
        )
    }
}

/** 左侧符号条（九键标点条 / 数字页左列）：逐项修改、调整顺序、增删。 */
@Composable
private fun SymbolStripGroup(
    title: String,
    entries: List<String>,
    defaults: List<String>,
    visibleCells: Int,
    editingSlot: Int?,
    onEditSlot: (Int, IntRect) -> Unit,
    onAdd: (IntRect) -> Unit,
    onMove: (Int, Int) -> Unit,
    onRemove: (Int) -> Unit,
    onReset: () -> Unit,
) {
    val itemBounds = remember { mutableStateMapOf<Int, IntRect>() }
    var addBounds by remember { mutableStateOf(IntRect.Zero) }
    val full = entries.size >= QuickPunctuation.STRIP_MAX_ITEMS
    val isDefault = entries == defaults
    SettingsGroup(title = title) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
        ) {
            entries.forEachIndexed { index, mark ->
                if (index > 0) Spacer(modifier = Modifier.height(6.dp))
                NineItemRow(
                    index = index,
                    mark = mark,
                    visible = index < visibleCells,
                    highlighted = index == editingSlot,
                    canMoveUp = index > 0,
                    canMoveDown = index < entries.lastIndex,
                    canRemove = entries.size > 1,
                    onBounds = { itemBounds[index] = it },
                    onEdit = { onEditSlot(index, itemBounds[index] ?: IntRect.Zero) },
                    onMoveUp = { onMove(index, index - 1) },
                    onMoveDown = { onMove(index, index + 1) },
                    onRemove = { onRemove(index) },
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            val outline = MiuixTheme.colorScheme.onBackgroundVariant.copy(alpha = if (full) 0.15f else 0.3f)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .border(1.dp, outline, RoundedCornerShape(10.dp))
                    .onGloballyPositioned { addBounds = it.boundsInWindow().roundToIntRect() }
                    .clickable(enabled = !full) { onAdd(addBounds) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (full) "最多 ${QuickPunctuation.STRIP_MAX_ITEMS} 项，已经加满" else "＋ 添加一项",
                    style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                    color = if (full) MiuixTheme.colorScheme.onBackgroundVariant else MiuixTheme.colorScheme.primary,
                )
            }
        }
        GroupDivider()
        ArrowPreference(
            title = "恢复默认",
            startAction = { SettingIcon(MiuixIcons.Refresh) },
            enabled = !isDefault,
            onClick = onReset,
        )
    }
}

/** 标点条里的一项：序号、标点，以及上移、下移、删除。 */
@Composable
private fun NineItemRow(
    index: Int,
    mark: String,
    visible: Boolean,
    highlighted: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    canRemove: Boolean,
    onBounds: (IntRect) -> Unit,
    onEdit: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = "${index + 1}",
            style = TextStyle(fontSize = 13.sp),
            color = if (visible) colors.primary else colors.onBackgroundVariant,
            modifier = Modifier.width(22.dp),
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(42.dp)
                .clip(shape)
                .background(colors.onBackgroundVariant.copy(alpha = 0.12f))
                .border(if (highlighted) 2.dp else 0.dp, if (highlighted) colors.primary else Color.Transparent, shape)
                .onGloballyPositioned { onBounds(it.boundsInWindow().roundToIntRect()) }
                .clickable(onClick = onEdit)
                .padding(horizontal = 14.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                text = mark.ifEmpty { "空" },
                style = TextStyle(fontSize = 17.sp),
                color = if (mark.isEmpty()) colors.onBackgroundVariant else colors.onSurface,
            )
        }
        RowIconButton(MiuixIcons.ChevronForward, "上移", enabled = canMoveUp, rotation = -90f, onClick = onMoveUp)
        RowIconButton(MiuixIcons.ChevronForward, "下移", enabled = canMoveDown, rotation = 90f, onClick = onMoveDown)
        RowIconButton(MiuixIcons.Delete, "删除", enabled = canRemove, tint = colors.error, onClick = onRemove)
    }
}

/** 列表项右侧的小图标按钮。 */
@Composable
private fun RowIconButton(
    icon: ImageVector,
    description: String,
    enabled: Boolean,
    tint: Color = MiuixTheme.colorScheme.onSurface,
    rotation: Float = 0f,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = if (enabled) tint else MiuixTheme.colorScheme.onBackgroundVariant.copy(alpha = 0.35f),
            modifier = Modifier
                .size(20.dp)
                .rotate(rotation),
        )
    }
}

/** 键盘预览里的一个键。 */
@Composable
private fun RowScope.PreviewKey(
    label: String,
    weight: Float,
    mark: String,
    markAtBottom: Boolean,
    editable: Boolean,
    highlighted: Boolean,
    onBounds: (IntRect) -> Unit,
    onClick: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier = Modifier
            .weight(weight)
            .height(44.dp)
            .clip(shape)
            .background(colors.onBackgroundVariant.copy(alpha = if (editable) 0.16f else 0.06f))
            .border(
                if (highlighted) 2.dp else 1.dp,
                when {
                    highlighted -> colors.primary
                    editable -> colors.onBackgroundVariant.copy(alpha = 0.35f)
                    else -> colors.onBackgroundVariant.copy(alpha = 0.14f)
                },
                shape,
            )
            .onGloballyPositioned { onBounds(it.boundsInWindow().roundToIntRect()) }
            .clickable(enabled = editable, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium),
            color = if (editable) colors.onSurface else colors.onSurfaceVariantSummary,
        )
        if (mark.isNotEmpty()) {
            Text(
                text = mark,
                style = TextStyle(fontSize = 11.sp),
                color = colors.primary,
                modifier = if (markAtBottom) {
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 5.dp, bottom = 2.dp)
                } else {
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(end = 5.dp, top = 2.dp)
                },
            )
        }
    }
}

/**
 * 贴在按键上的标点输入框。
 *
 * @param allowEmpty 能不能存成空；标点条的项不许空，要去掉就删除
 */
@Composable
private fun MarkEditor(
    target: EditTarget,
    title: String,
    subtitle: String?,
    initial: String,
    anchor: IntRect,
    imeTop: Int,
    allowEmpty: Boolean,
    suggestions: List<String> = COMMON_PUNCTUATION,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val density = LocalDensity.current.density
    // 打开时整段选中，直接输入就替换掉原来的标点
    var value by remember(target) { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val focus = remember { FocusRequester() }
    val canSave = allowEmpty || value.text.isNotEmpty()

    fun fill(text: String) {
        value = TextFieldValue(text, TextRange(text.length))
    }

    Popup(
        popupPositionProvider = remember(anchor, density, imeTop) {
            KeyAnchorPositionProvider(anchor, density, imeTop)
        },
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        Column(
            modifier = Modifier
                .width(264.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(colors.surface)
                .padding(14.dp),
        ) {
            Text(
                text = title,
                style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium),
                color = colors.onSurface,
            )
            if (subtitle != null) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MiuixTheme.textStyles.body2,
                    color = colors.onBackgroundVariant,
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            TextField(
                value = value,
                onValueChange = { next ->
                    val normalized = QuickPunctuation.normalize(next.text)
                    value = if (normalized == next.text) next else TextFieldValue(normalized, TextRange(normalized.length))
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus),
                insideMargin = DpSize(12.dp, 8.dp),
                cornerRadius = 10.dp,
                singleLine = true,
                textStyle = MiuixTheme.textStyles.title3,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (canSave) onConfirm(value.text) }),
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                suggestions.forEach { mark ->
                    val selected = value.text == mark
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(32.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) colors.primary else colors.surfaceVariant)
                            .clickable { fill(mark) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = mark,
                            style = TextStyle(fontSize = 14.sp),
                            color = if (selected) colors.onPrimary else colors.onSurface,
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (allowEmpty) {
                    EditorAction(text = "清空", filled = false, enabled = value.text.isNotEmpty()) { fill("") }
                }
                Spacer(modifier = Modifier.weight(1f))
                EditorAction(text = "取消", filled = false, onClick = onDismiss)
                EditorAction(text = "保存", filled = true, enabled = canSave) { onConfirm(value.text) }
            }
        }
    }

    LaunchedEffect(target) { focus.requestFocus() }
}

@Composable
private fun EditorAction(text: String, filled: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    Box(
        modifier = Modifier
            .height(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (filled) colors.primary.copy(alpha = if (enabled) 1f else 0.4f) else colors.surfaceVariant)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
            color = when {
                filled -> colors.onPrimary
                enabled -> colors.onSurface
                else -> colors.onBackgroundVariant
            },
        )
    }
}

/** 符号条一屏显示的项数，九键与数字页一致，与 NinePunctStripView.DEFAULT_VISIBLE_CELLS 相同。 */
private const val VISIBLE_CELLS = 4

/** 输入框贴在按键上方，上面放不下就翻到下面，最低不超过输入法顶边。 */
private class KeyAnchorPositionProvider(
    private val anchor: IntRect,
    private val density: Float,
    private val imeTop: Int,
) : PopupPositionProvider {

    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val gap = (8 * density).toInt()
        val visibleBottom = if (imeTop > 0) imeTop else windowSize.height
        val maxLeft = (windowSize.width - popupContentSize.width - gap).coerceAtLeast(gap)
        val left = (anchor.left + anchor.width / 2 - popupContentSize.width / 2).coerceIn(gap, maxLeft)
        val maxTop = (visibleBottom - popupContentSize.height - gap).coerceAtLeast(gap)
        val above = anchor.top - popupContentSize.height - gap
        val top = if (above >= gap) above.coerceAtMost(maxTop) else anchor.bottom + gap
        return IntOffset(left, top.coerceIn(gap, maxTop))
    }
}
