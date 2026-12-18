// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.annotation.SuppressLint
import android.content.Context
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.yunluo.zheguang.core.KeyIcon
import dev.yunluo.zheguang.core.ToolBarShortcuts
import dev.yunluo.zheguang.imeview.KeyIconRes
import dev.yunluo.zheguang.imeview.KeyboardSkin

/** 工具菜单：圆形入口，窄屏一行四个、宽屏一行六个。 */
@SuppressLint("ViewConstructor")
class ToolMenuView(
    context: Context,
    skin: KeyboardSkin,
    traditional: Boolean,
    doublePinyin: Boolean,
    /** 开启双拼时的方案短名，圆内显示它的第一个字；关闭时为空。 */
    doublePinyinScheme: String,
    dark: Boolean,
    instantTranslate: Boolean,
    screenFloating: Boolean,
    keyboardHandwriting: Boolean = false,
    glideTyping: Boolean = false,
    oneHanded: Boolean = false,
    private val callback: Callback,
) : LinearLayout(context) {

    /** 工具菜单回调。 */
    interface Callback {

        /** 点击工具条目，坐标为入口圆心的窗口坐标。 */
        fun onItem(id: String, centerX: Int, centerY: Int)
    }

    private val toolState = ToolBarShortcuts.State(
        traditional = traditional,
        doublePinyin = doublePinyin,
        doublePinyinScheme = doublePinyinScheme,
        dark = dark,
    )

    private val items = listOf(
        PanelEntryGrid.Entry("tool_keyboard_settings", "键盘调节", KeyIconRes.of(KeyIcon.TUNE)),
        PanelEntryGrid.Entry("tool_language", "更多语言", KeyIconRes.of(KeyIcon.LANGUAGE)),
        PanelEntryGrid.Entry(
            "tool_instant_translate",
            "即时翻译",
            KeyIconRes.of(KeyIcon.INSTANT_TRANSLATE),
            selected = instantTranslate,
        ),
        PanelEntryGrid.Entry(
            "tool_screen_translate",
            "识屏翻译",
            KeyIconRes.of(KeyIcon.SCREEN_TRANSLATE),
            selected = screenFloating,
        ),
        PanelEntryGrid.Entry(
            ToolBarShortcuts.TRADITIONAL,
            "简繁切换",
            selected = traditional,
            circleText = ToolBarShortcuts.cellLabelOf(ToolBarShortcuts.TRADITIONAL, toolState),
        ),
        PanelEntryGrid.Entry(
            ToolBarShortcuts.DOUBLE_PINYIN,
            "双拼切换",
            selected = doublePinyin,
            circleText = ToolBarShortcuts.cellLabelOf(ToolBarShortcuts.DOUBLE_PINYIN, toolState),
        ),
        PanelEntryGrid.Entry("tool_quick_phrase", "快捷短语", KeyIconRes.of(KeyIcon.PHRASE)),
        PanelEntryGrid.Entry("tool_toolbar", "定制工具栏", dev.yunluo.zheguang.imeview.R.drawable.ic_dashboard),
        PanelEntryGrid.Entry(
            ToolBarShortcuts.NIGHT,
            ToolBarShortcuts.labelOf(ToolBarShortcuts.NIGHT, toolState),
            KeyIconRes.of(ToolBarShortcuts.iconOf(ToolBarShortcuts.NIGHT, toolState)),
            selected = dark,
        ),
        PanelEntryGrid.Entry("tool_sound", "音效与震动", KeyIconRes.of(KeyIcon.SOUND)),
        PanelEntryGrid.Entry(
            "tool_handwriting",
            "键盘手写",
            KeyIconRes.of(KeyIcon.HANDWRITING),
            selected = keyboardHandwriting,
        ),
        PanelEntryGrid.Entry("tool_voice", "语音键盘", KeyIconRes.of(KeyIcon.MIC)),
        PanelEntryGrid.Entry(
            "tool_glide",
            "滑行输入",
            dev.yunluo.zheguang.imeview.R.drawable.ic_swipe,
            selected = glideTyping,
        ),
        PanelEntryGrid.Entry(
            "tool_one_handed",
            "单手模式",
            KeyIconRes.of(KeyIcon.ONE_HANDED),
            selected = oneHanded,
        ),
        PanelEntryGrid.Entry("tool_floating", "悬浮键盘", KeyIconRes.of(KeyIcon.FLOATING)),
        PanelEntryGrid.Entry("tool_app_settings", "输入法设置", KeyIconRes.of(KeyIcon.SETTINGS)),
    )

    init {
        orientation = VERTICAL
        val grid = PanelEntryGrid(context, skin).apply {
            onEntryClick = { entry, centerX, centerY -> callback.onItem(entry.id, centerX, centerY) }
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
