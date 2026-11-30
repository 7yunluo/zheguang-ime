// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.annotation.SuppressLint
import android.content.Context
import android.widget.LinearLayout
import android.widget.ScrollView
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

    private val items = listOf(
        PanelEntryGrid.Entry("tool_keyboard_settings", "键盘调节", R.drawable.ic_tool_tune),
        PanelEntryGrid.Entry("tool_language", "更多语言", R.drawable.ic_tool_language),
        PanelEntryGrid.Entry(
            "tool_instant_translate",
            "即时翻译",
            R.drawable.ic_tool_instant_translate,
            selected = instantTranslate,
        ),
        PanelEntryGrid.Entry(
            "tool_screen_translate",
            "识屏翻译",
            R.drawable.ic_tool_screen_translate,
            selected = screenFloating,
        ),
        PanelEntryGrid.Entry(
            "tool_traditional",
            "简繁切换",
            selected = traditional,
            circleText = if (traditional) "繁" else "简",
        ),
        PanelEntryGrid.Entry(
            "tool_double_pinyin",
            "双拼切换",
            selected = doublePinyin,
            circleText = if (doublePinyin) doublePinyinScheme.take(1) else "全",
        ),
        PanelEntryGrid.Entry("tool_quick_phrase", "快捷短语", R.drawable.ic_tool_quick_phrase),
        PanelEntryGrid.Entry("tool_toolbar", "定制工具栏", R.drawable.ic_tool_dashboard_customize),
        PanelEntryGrid.Entry(
            "tool_night",
            if (dark) "浅色模式" else "深色模式",
            if (dark) R.drawable.ic_tool_light_mode else R.drawable.ic_tool_dark_mode,
            selected = dark,
        ),
        PanelEntryGrid.Entry("tool_sound", "音效与震动", R.drawable.ic_tool_volume_up),
        PanelEntryGrid.Entry(
            "tool_handwriting",
            "键盘手写",
            R.drawable.ic_tool_draw,
            selected = keyboardHandwriting,
        ),
        PanelEntryGrid.Entry("tool_voice", "语音键盘", R.drawable.ic_tool_mic),
        PanelEntryGrid.Entry(
            "tool_glide",
            "滑行输入",
            R.drawable.ic_tool_swipe,
            selected = glideTyping,
        ),
        PanelEntryGrid.Entry(
            "tool_one_handed",
            "单手模式",
            R.drawable.ic_tool_one_handed,
            selected = oneHanded,
        ),
        PanelEntryGrid.Entry("tool_floating", "悬浮键盘", R.drawable.ic_tool_floating),
        PanelEntryGrid.Entry("tool_app_settings", "输入法设置", R.drawable.ic_tool_settings),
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
