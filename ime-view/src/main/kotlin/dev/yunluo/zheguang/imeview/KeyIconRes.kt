// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.imeview

import androidx.annotation.DrawableRes
import dev.yunluo.zheguang.core.KeyIcon

/** 键面图标到图形的映射，键盘与输入法里的工具面板共用。 */
object KeyIconRes {

    /** 取图标对应的矢量图，没有对应图形时返回 0。 */
    @DrawableRes
    fun of(icon: KeyIcon?): Int = when (icon) {
        KeyIcon.GRID -> R.drawable.ic_tool_grid
        KeyIcon.LAYOUT -> R.drawable.ic_tool_keyboard
        KeyIcon.SPLIT -> R.drawable.ic_tool_split
        KeyIcon.EMOJI -> R.drawable.ic_tool_emoji
        KeyIcon.EDIT -> R.drawable.ic_tool_edit
        KeyIcon.CUT -> R.drawable.ic_tool_cut
        KeyIcon.DIALPAD -> R.drawable.ic_tool_dialpad
        KeyIcon.HIDE -> R.drawable.ic_tool_hide
        KeyIcon.SHIFT -> R.drawable.ic_shift
        KeyIcon.CAPS -> R.drawable.ic_caps
        KeyIcon.BACKSPACE -> R.drawable.ic_backspace
        KeyIcon.RETURN -> R.drawable.ic_return
        KeyIcon.SEND -> R.drawable.ic_send
        KeyIcon.SEARCH -> R.drawable.ic_search
        KeyIcon.NEXT -> R.drawable.ic_next
        KeyIcon.DONE -> R.drawable.ic_done
        KeyIcon.GO -> R.drawable.ic_go
        KeyIcon.LOCK -> R.drawable.ic_lock
        KeyIcon.LOCK_OPEN -> R.drawable.ic_lock_open
        KeyIcon.BACK -> R.drawable.ic_back
        KeyIcon.MIC -> R.drawable.ic_mic
        KeyIcon.LANGUAGE -> R.drawable.ic_language
        KeyIcon.DICTIONARY -> R.drawable.ic_dictionary
        KeyIcon.DICTIONARY_OPEN -> R.drawable.ic_dictionary_open
        KeyIcon.TUNE -> R.drawable.ic_tune
        KeyIcon.TRANSLATE -> R.drawable.ic_tool_translate
        KeyIcon.INSTANT_TRANSLATE -> R.drawable.ic_tool_instant_translate
        KeyIcon.SCREEN_TRANSLATE -> R.drawable.ic_tool_screen_translate
        KeyIcon.PHRASE -> R.drawable.ic_tool_quick_phrase
        KeyIcon.NIGHT -> R.drawable.ic_dark
        KeyIcon.LIGHT -> R.drawable.ic_light
        KeyIcon.SOUND -> R.drawable.ic_volume
        KeyIcon.HANDWRITING -> R.drawable.ic_draw
        KeyIcon.FLOATING -> R.drawable.ic_tool_floating
        KeyIcon.ONE_HANDED -> R.drawable.ic_tool_one_handed
        KeyIcon.SETTINGS -> R.drawable.ic_tool_settings
        KeyIcon.APP -> R.drawable.ic_zheguang_icon
        KeyIcon.STROKE_H,
        KeyIcon.STROKE_S,
        KeyIcon.STROKE_P,
        KeyIcon.STROKE_N,
        KeyIcon.STROKE_Z,
        KeyIcon.SPACE,
        null,
        -> 0
    }
}
