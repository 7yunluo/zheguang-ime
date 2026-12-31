// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.yunluo.zheguang.core.EditRow
import dev.yunluo.zheguang.core.EditRowLayout
import dev.yunluo.zheguang.core.KeyboardLayoutKind
import kotlin.math.abs
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Tune
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 外观页「按键」里的编辑区自定义：换预设、拖动换位、左右对称调宽。
 *
 * @param kind 当前编辑的键盘布局，26 键有两套预设，九键只有一套
 */
@Composable
internal fun EditRowGroup(model: SettingsModel, draft: LookDraft, kind: KeyboardLayoutKind) {
    val presets = EditRow.presetsOf(kind)
    val activePreset = EditRow.resolvePreset(kind, model.state.editRowPreset)
    val stored = model.editRow(kind)
    // 拖动中的临时排布只叠在这一段与预览上，抬手才写进设置
    val shown = draft.editRow?.takeIf { it.preset == stored.preset } ?: stored
    val preset = stored.preset
    val items = EditRow.widthItems(preset)

    // 每次改动都从存下来的那份算起，临时草稿只用来画预览、不参与累加
    fun commit(layout: EditRowLayout) {
        draft.liveEditRow(null)
        model.setEditRow(layout)
    }

    SettingsGroup(title = "编辑区", hint = "空格与回车固定在原位") {
        if (presets.size > 1) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                SegmentedPills(
                    options = presets.map { it.label },
                    selectedIndex = presets.indexOf(activePreset).coerceAtLeast(0),
                    onSelect = { index -> presets.getOrNull(index)?.let(model::setEditRowPreset) },
                    fill = true,
                    onCard = true,
                )
            }
            GroupDivider()
        } else {
            Text(
                text = "九键与笔画的底行固定五颗键，只换位置和宽度",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onBackgroundVariant,
            )
        }
        Text(
            text = "按住按键拖动更换位置",
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
        )
        EditRowBar(
            layout = shown,
            // 手势闭包会活很久，这里每次都从模型取当下的排布，别用组合时抓到的旧值
            onSwap = { from, to -> commit(EditRow.swap(model.editRow(kind), from, to)) },
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        )
        GroupDivider()
        items.forEachIndexed { index, item ->
            val slot = item.first()
            val left = slotLabel(shown, item.first())
            val right = if (item.size > 1) slotLabel(shown, item.last()) else null
            CommitOnReleaseSlider(
                title = if (right != null) "$left ↔ $right" else left,
                value = EditRow.ratioOf(shown, slot),
                valueRange = EditRow.sliderRange(preset, slot),
                onLiveChange = { ratio ->
                    draft.liveEditRow(EditRow.withRatio(model.editRow(kind), slot, ratio))
                },
                onCommit = { ratio -> commit(EditRow.withRatio(model.editRow(kind), slot, ratio)) },
                valueText = { "${((it * 1000f).roundToInt() / 10f)}%" },
                startAction = { SettingIcon(MiuixIcons.Tune) },
            )
            if (index != items.lastIndex) GroupDivider()
        }
        GroupDivider()
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { commit(EditRow.default(preset)) }
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Text(
                text = "恢复出厂位置与宽度",
                fontSize = 14.sp,
                color = MiuixTheme.colorScheme.primary,
            )
        }
    }
}

/** 槽位上的名字：可换位的功能用功能名，固定槽位用它自己的名字。 */
private fun slotLabel(layout: EditRowLayout, slot: Int): String {
    EditRow.tokenAt(layout, slot)?.let { return it.label }
    return if (slot == layout.preset.spaceSlot) "空格" else "回车"
}

/**
 * 编辑区底行的预览：按住可换位的键左右拖，松手在另一颗可换位的键上就互换。
 */
@Composable
private fun EditRowBar(
    layout: EditRowLayout,
    onSwap: (Int, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val preset = layout.preset
    val touchSlop = LocalViewConfiguration.current.touchSlop
    var dragging by remember(preset) { mutableIntStateOf(-1) }
    var dragX by remember(preset) { mutableFloatStateOf(0f) }
    var hover by remember(preset) { mutableIntStateOf(-1) }
    val bounds = remember(preset) {
        mutableStateListOf<Rect>().apply { repeat(preset.slots) { add(Rect.Zero) } }
    }
    val shape = RoundedCornerShape(10.dp)
    val scheme = MiuixTheme.colorScheme
    // pointerInput 的协程不会随重组重建，回调要用最新那份
    val swap = rememberUpdatedState(onSwap)

    /** 手指落在哪个槽位。 */
    fun slotAt(position: Offset): Int =
        bounds.indexOfFirst { it != Rect.Zero && it.contains(position) }

    /** 拖动中的键落在哪个槽位上，槽位位置取抬手前那份快照。 */
    fun landedSlot(slots: List<Rect>, from: Int, offsetX: Float): Int {
        val rect = slots.getOrNull(from)?.takeIf { it != Rect.Zero } ?: return -1
        val center = Offset((rect.left + rect.right) / 2f + offsetX, (rect.top + rect.bottom) / 2f)
        return slots.indexOfFirst { it != Rect.Zero && it.contains(center) }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(56.dp)
            // 手势挂在整行上：被拖的键自己会跟着手指平移，挂在键上量到的坐标会跟着往回飘
            .pointerInput(preset) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val from = slotAt(down.position)
                    if (from < 0 || EditRow.isFixedSlot(preset, from)) return@awaitEachGesture
                    var offset = 0f
                    var active = false
                    // 槽位位置按按下那一刻算，被拖的键自己挪动不会反过来改变落点
                    var slots = emptyList<Rect>()
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        // 抬起那一帧的位置也算数，正好压在某颗键上松手不能丢
                        offset = change.position.x - down.position.x
                        val lift = !change.pressed
                        if (!active) {
                            if (lift) break
                            // 竖直方向的滑动留给页面滚动，只有横向拖动才算换位
                            val dy = change.position.y - down.position.y
                            if (abs(dy) > touchSlop && abs(dy) >= abs(offset)) return@awaitEachGesture
                            if (abs(offset) < touchSlop) continue
                            active = true
                            slots = bounds.toList()
                            dragging = from
                        }
                        dragX = offset
                        // 落在空格/发送或行外时保住上一个能换的键，高亮与松手结果始终一致
                        val under = landedSlot(slots, from, offset)
                        val next = when {
                            under == from -> -1
                            under >= 0 && !EditRow.isFixedSlot(preset, under) -> under
                            else -> hover
                        }
                        if (hover != next) hover = next
                        if (lift) break
                        change.consume()
                    }
                    if (active) {
                        // 松手认的就是高亮那一颗
                        val target = hover
                        dragging = -1
                        dragX = 0f
                        hover = -1
                        if (target >= 0 && target != from) swap.value(from, target)
                    }
                }
            },
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (slot in 0 until preset.slots) {
            val fixed = EditRow.isFixedSlot(preset, slot)
            val active = dragging == slot
            val target = dragging >= 0 && hover == slot && !fixed && hover != dragging
            val weight = layout.weights.getOrElse(slot) { 1f }.coerceAtLeast(0.1f)
            val tint = if (fixed) scheme.onBackgroundVariant else scheme.primary
            val background = when {
                active -> tint.copy(alpha = 0.28f)
                target -> tint.copy(alpha = 0.22f)
                fixed -> scheme.onBackgroundVariant.copy(alpha = 0.06f)
                else -> tint.copy(alpha = 0.10f)
            }
            Box(
                modifier = Modifier
                    .weight(weight)
                    .fillMaxHeight()
                    .zIndex(if (active) 1f else 0f)
                    .onGloballyPositioned { coordinates ->
                        val next = coordinates.boundsInParent()
                        if (bounds[slot] != next) bounds[slot] = next
                    }
                    .graphicsLayer { translationX = if (active) dragX else 0f }
                    .background(background, shape)
                    .border(
                        width = if (target) 2.dp else 1.dp,
                        color = if (target) tint else tint.copy(alpha = 0.18f),
                        shape = shape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = slotLabel(layout, slot),
                    fontSize = 12.sp,
                    color = if (fixed) scheme.onBackgroundVariant else tint,
                )
            }
        }
    }
}
