// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.yunluo.zheguang.core.QuickPhrase
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Delete
import top.yukonga.miuix.kmp.icon.extended.Tune
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 输入页上「快捷短语」那一行的摘要。 */
internal fun quickPhraseSummary(phrases: List<QuickPhrase>): String =
    if (phrases.isEmpty()) "还没有短语" else "${phrases.size} 条"

/** 快捷短语页：一条一行，点开改内容，左侧把手长按拖动调顺序。 */
@Composable
internal fun QuickPhrasePage(model: SettingsModel) {
    val phrases = model.state.quickPhrases
    // 正在编辑的下标，[NEW_PHRASE] 表示新建
    var editing by remember { mutableStateOf<Int?>(null) }
    // 等着确认删除的下标
    var deleting by remember { mutableStateOf<Int?>(null) }
    // 正在拖动的那条，以及它相对落点的位移
    var dragFrom by remember { mutableStateOf<Int?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    // 每条的实际高度，抬手时按它算落到第几条
    val rowHeights = remember { mutableStateMapOf<Int, Int>() }
    val gapPx = with(LocalDensity.current) { ROW_GAP.toPx() }
    // 手势协程不随重组重启，落点要按最新的条数算
    val phraseCount by rememberUpdatedState(phrases.size)

    SettingsGroup(title = "打名字出内容") {
        GlassSwitchPreference(
            title = "输入名称出短语内容",
            summary = "打出名称的拼音，内容直接排进候选栏最前面；名称填汉字或英文字母",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = model.state.quickPhraseTyping,
            onCheckedChange = model::setQuickPhraseTyping,
        )
    }

    SettingsGroup(title = "快捷短语") {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
        ) {
            if (phrases.isEmpty()) {
                Text(
                    text = "还没有短语，添加一条试试",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onBackgroundVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 18.dp),
                )
            }
            phrases.forEachIndexed { index, phrase ->
                if (index > 0) Spacer(modifier = Modifier.height(ROW_GAP))
                PhraseRow(
                    phrase = phrase,
                    dragging = dragFrom == index,
                    dragOffset = if (dragFrom == index) dragOffset else 0f,
                    onMeasured = { rowHeights[index] = it },
                    onEdit = { editing = index },
                    onRemove = { deleting = index },
                    handleModifier = Modifier.pointerInput(index) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                dragFrom = index
                                dragOffset = 0f
                            },
                            onDrag = { change, amount ->
                                change.consume()
                                dragOffset += amount.y
                            },
                            onDragEnd = {
                                val from = dragFrom
                                if (from != null && dragOffset != 0f) {
                                    val to = dropIndex(from, dragOffset, rowHeights, gapPx, phraseCount)
                                    if (to != from) model.moveQuickPhrase(from, to)
                                }
                                dragFrom = null
                                dragOffset = 0f
                            },
                            onDragCancel = {
                                dragFrom = null
                                dragOffset = 0f
                            },
                        )
                    },
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            val outline = MiuixTheme.colorScheme.onBackgroundVariant.copy(alpha = 0.3f)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .border(1.dp, outline, RoundedCornerShape(10.dp))
                    .clickable { editing = NEW_PHRASE },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "＋ 添加一条短语",
                    style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                    color = MiuixTheme.colorScheme.primary,
                )
            }
        }
    }

    val target = editing
    if (target != null) {
        val initial = phrases.getOrNull(target)
        PhraseEditorDialog(
            title = if (initial == null) "添加快捷短语" else "编辑快捷短语",
            initial = initial,
            onDismiss = { editing = null },
            onSave = { name, text ->
                if (initial == null) model.addQuickPhrase(name, text) else model.updateQuickPhrase(target, name, text)
                editing = null
            },
        )
    }
    val removeIndex = deleting
    if (removeIndex != null) {
        val phrase = phrases.getOrNull(removeIndex)
        CenteredDialog(
            show = true,
            title = "删除这条快捷短语？",
            summary = phrase?.label.orEmpty(),
            onDismissRequest = { deleting = null },
        ) {
            Row(
                horizontalArrangement = Arrangement.End,
                modifier = Modifier.fillMaxWidth(),
            ) {
                PhraseAction("取消") { deleting = null }
                Spacer(modifier = Modifier.width(16.dp))
                PhraseAction("删除", color = MiuixTheme.colorScheme.error) {
                    model.removeQuickPhrase(removeIndex)
                    deleting = null
                }
            }
        }
    }
}

/** 新建短语用的下标。 */
private const val NEW_PHRASE = -1

/** 卡片之间的竖直间距。 */
private val ROW_GAP = 6.dp

/**
 * 拖了 [offset] 之后落到第几条：跨过相邻那条的一半高度就算越过它。
 *
 * [heights] 是每条实际量到的高度，条目高低不一样时按各自高度累计。
 */
private fun dropIndex(
    from: Int,
    offset: Float,
    heights: Map<Int, Int>,
    gapPx: Float,
    count: Int,
): Int {
    var index = from
    var remaining = offset
    if (offset > 0) {
        while (index < count - 1) {
            val slot = (heights[index] ?: 0) + gapPx
            if (slot <= 0f || remaining < slot / 2f) break
            remaining -= slot
            index++
        }
    } else {
        while (index > 0) {
            val slot = (heights[index - 1] ?: 0) + gapPx
            if (slot <= 0f || -remaining < slot / 2f) break
            remaining += slot
            index--
        }
    }
    return index
}

/** 一条短语：左侧拖动把手，中间名称与内容预览，右侧删除。 */
@Composable
private fun PhraseRow(
    phrase: QuickPhrase,
    dragging: Boolean,
    dragOffset: Float,
    onMeasured: (Int) -> Unit,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
    handleModifier: Modifier,
) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .zIndex(if (dragging) 1f else 0f)
            .graphicsLayer {
                translationY = dragOffset
                if (dragging) {
                    scaleX = 1.02f
                    scaleY = 1.02f
                    shadowElevation = 8.dp.toPx()
                    shape = RoundedCornerShape(10.dp)
                }
            }
            .onGloballyPositioned { onMeasured(it.size.height) },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        DragHandle(modifier = handleModifier)
        Column(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 46.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.onBackgroundVariant.copy(alpha = 0.12f))
                .clickable(onClick = onEdit)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = phrase.label,
                style = TextStyle(fontSize = 15.sp),
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // 有名称时把内容压成一行做预览
            if (phrase.title.isNotBlank()) {
                Text(
                    text = phrase.text.replace('\n', ' '),
                    style = MiuixTheme.textStyles.body2,
                    color = colors.onBackgroundVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        PhraseIconButton(MiuixIcons.Delete, "删除", true, tint = colors.error, onClick = onRemove)
    }
}

/** 拖动把手：三条横线，长按后上下拖动换位。 */
@Composable
private fun DragHandle(modifier: Modifier = Modifier) {
    val color = MiuixTheme.colorScheme.onBackgroundVariant
    Box(
        modifier = modifier
            .size(40.dp)
            .clip(RoundedCornerShape(10.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(16.dp)) {
            val stroke = 1.6.dp.toPx()
            for (index in 1..3) {
                val y = size.height * index / 4f
                drawLine(
                    color = color,
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}

/** 列表右侧的小图标按钮。 */
@Composable
private fun PhraseIconButton(
    icon: ImageVector,
    description: String,
    enabled: Boolean,
    tint: Color = MiuixTheme.colorScheme.onSurface,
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
            modifier = Modifier.size(20.dp),
        )
    }
}

/** 名称与内容的编辑框，内容允许换行。 */
@Composable
private fun PhraseEditorDialog(
    title: String,
    initial: QuickPhrase?,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit,
) {
    var name by remember { mutableStateOf(initial?.title.orEmpty()) }
    var text by remember { mutableStateOf(initial?.text.orEmpty()) }
    val canSave = text.isNotBlank()

    CenteredDialog(
        show = true,
        title = title,
        summary = "点「快捷短语」上屏的就是这里的内容，名称只在列表里显示。",
        onDismissRequest = onDismiss,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            PhraseField(
                label = "名称",
                value = name,
                placeholder = "可留空",
                singleLine = true,
                onValueChange = { name = it },
            )
            Spacer(modifier = Modifier.height(8.dp))
            PhraseField(
                label = "内容",
                value = text,
                placeholder = "要上屏的文字，可以换行",
                singleLine = false,
                onValueChange = { text = it },
            )
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                horizontalArrangement = Arrangement.End,
                modifier = Modifier.fillMaxWidth(),
            ) {
                PhraseAction("取消", onClick = onDismiss)
                Spacer(modifier = Modifier.width(16.dp))
                PhraseAction("保存") { if (canSave) onSave(name, text) }
            }
        }
    }
}

@Composable
private fun PhraseField(
    label: String,
    value: String,
    placeholder: String,
    singleLine: Boolean,
    onValueChange: (String) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    Text(
        text = label,
        style = MiuixTheme.textStyles.body2,
        color = colors.onBackgroundVariant,
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .heightIn(min = if (singleLine) 40.dp else 96.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colors.surfaceVariant)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        if (value.isEmpty()) {
            Text(
                text = placeholder,
                style = TextStyle(fontSize = 16.sp),
                color = colors.onBackgroundVariant.copy(alpha = 0.6f),
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            textStyle = TextStyle(fontSize = 16.sp, color = colors.onSurface),
            cursorBrush = SolidColor(colors.primary),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun PhraseAction(
    text: String,
    color: Color = MiuixTheme.colorScheme.primary,
    onClick: () -> Unit,
) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.body2,
        color = color,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
    )
}
