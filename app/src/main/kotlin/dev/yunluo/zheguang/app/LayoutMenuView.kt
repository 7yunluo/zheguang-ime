// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.annotation.SuppressLint
import android.content.Context
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.yunluo.zheguang.imeview.KeyboardSkin

/** 键盘布局选择面板。 */
@SuppressLint("ViewConstructor")
class LayoutMenuView(
    context: Context,
    skin: KeyboardSkin,
    private val current: LayoutChoice,
    private val splitEnabled: Boolean,
    /** 悬浮键盘不参与分体，隐藏分离键盘入口。 */
    private val allowSplit: Boolean = true,
    private val onSelect: (LayoutChoice) -> Unit,
    private val onSplitChange: (Boolean) -> Unit,
) : LinearLayout(context) {

    /** 可选键盘布局。 */
    enum class LayoutChoice { QWERTY, NINE, STROKE, CANGJIE, ZHUYIN, HANDWRITING, VOICE, ENGLISH, JAPANESE, CANTONESE }

    private val items = listOfNotNull(
        PanelEntryGrid.Entry("split", "分离键盘", R.drawable.ic_tool_split, splitEnabled)
            .takeIf { allowSplit },
        PanelEntryGrid.Entry(
            LayoutChoice.NINE.name,
            "9键拼音",
            R.drawable.ic_tool_dialpad,
            current == LayoutChoice.NINE,
        ),
        PanelEntryGrid.Entry(
            LayoutChoice.QWERTY.name,
            "26键拼音",
            R.drawable.ic_tool_keyboard,
            current == LayoutChoice.QWERTY,
        ),
        PanelEntryGrid.Entry(
            LayoutChoice.STROKE.name,
            "笔画",
            R.drawable.ic_tool_dialpad,
            current == LayoutChoice.STROKE,
        ),
        PanelEntryGrid.Entry(
            LayoutChoice.CANGJIE.name,
            "仓颉",
            R.drawable.ic_tool_keyboard,
            current == LayoutChoice.CANGJIE,
        ),
        PanelEntryGrid.Entry(
            LayoutChoice.ZHUYIN.name,
            "注音",
            R.drawable.ic_tool_dialpad,
            current == LayoutChoice.ZHUYIN,
        ),
        PanelEntryGrid.Entry(
            LayoutChoice.HANDWRITING.name,
            "手写",
            R.drawable.ic_tool_draw,
            current == LayoutChoice.HANDWRITING,
        ),
        PanelEntryGrid.Entry(
            LayoutChoice.VOICE.name,
            "语音键盘",
            R.drawable.ic_tool_mic,
            current == LayoutChoice.VOICE,
        ),
        PanelEntryGrid.Entry(
            LayoutChoice.ENGLISH.name,
            "英文全键",
            R.drawable.ic_tool_keyboard,
            current == LayoutChoice.ENGLISH,
        ),
        PanelEntryGrid.Entry(
            LayoutChoice.JAPANESE.name,
            "日语全键",
            R.drawable.ic_tool_keyboard,
            current == LayoutChoice.JAPANESE,
        ),
        PanelEntryGrid.Entry(
            LayoutChoice.CANTONESE.name,
            "粵拼全键",
            R.drawable.ic_tool_keyboard,
            current == LayoutChoice.CANTONESE,
        ),
    )

    init {
        orientation = VERTICAL
        val grid = PanelEntryGrid(context, skin).apply {
            onEntryClick = { entry, _, _ ->
                if (entry.id == "split") {
                    onSplitChange(!splitEnabled)
                } else {
                    LayoutChoice.entries.firstOrNull { it.name == entry.id }?.let(onSelect)
                }
            }
            submit(items)
        }
        addView(
            ScrollView(context).apply {
                isFillViewport = true
                addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )
    }
}
