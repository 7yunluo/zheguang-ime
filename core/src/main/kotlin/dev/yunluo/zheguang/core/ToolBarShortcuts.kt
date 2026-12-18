// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 候选区工具栏（键盘最上面那一行）上能摆的入口。
 *
 * 两端固定是「工具」与「收起」，中间最多 [MAX_TOOLS] 个，摆哪几个、什么顺序由用户定。
 */
object ToolBarShortcuts {

    /** 中间最多摆几个入口。 */
    const val MAX_TOOLS = 5

    /** 存进设置的前缀：带前缀时即使一个都没有也算「用户自己清空了」。 */
    const val PREFIX = "v1:"

    /** 简繁切换入口标识，键面随状态显示「简」或「繁」。 */
    const val TRADITIONAL = "tool_traditional"

    /** 双拼切换入口标识，键面随状态显示「全」或当前双拼方案首字。 */
    const val DOUBLE_PINYIN = "tool_double_pinyin"

    /** 深浅色那种跟状态走的入口，图标与名称由当前主题决定。 */
    const val NIGHT = "tool_night"

    /** 工具栏动态入口的当前状态，用来让快捷工具栏、定制面板与工具菜单显示一致。 */
    data class State(
        val traditional: Boolean = false,
        val doublePinyin: Boolean = false,
        /** 开启双拼时的方案短名，取第一个字显示；为空时退回「双」。 */
        val doublePinyinScheme: String = "",
        val dark: Boolean = false,
    )

    /** 工具栏左端固定的「工具」入口标识。 */
    const val MENU = "tool_menu"

    /** 工具栏右端固定的「收起」入口标识。 */
    const val HIDE = "tool_hide"

    /** 把左端「工具」从默认七七头像切换成内置网格图标的特殊值。 */
    const val BUILTIN_GRID = "builtin:grid"

    /** 一个可摆进工具栏的入口。 */
    data class Shortcut(
        val id: String,
        val label: String,
        /** 键面图标，为空时键面画 [cellLabel]。 */
        val icon: KeyIcon? = null,
        /** 键面上没图标时显示的短标签。 */
        val cellLabel: String = label,
    )

    /** 全部可选入口，顺序就是定制面板里网格的顺序。 */
    val all: List<Shortcut> = listOf(
        Shortcut("tool_emoji", "表情", KeyIcon.EMOJI),
        Shortcut("tool_text_edit", "文字编辑", KeyIcon.EDIT),
        Shortcut("tool_clipboard", "剪贴板", KeyIcon.CUT),
        Shortcut("tool_keyboard_layout", "键盘布局", KeyIcon.LAYOUT),
        Shortcut("tool_keyboard_settings", "键盘调节", KeyIcon.TUNE, "调节"),
        Shortcut("tool_language", "更多语言", KeyIcon.LANGUAGE, "语言"),
        Shortcut("tool_instant_translate", "即时翻译", KeyIcon.INSTANT_TRANSLATE, "翻译"),
        Shortcut("tool_screen_translate", "识屏翻译", KeyIcon.SCREEN_TRANSLATE, "识屏"),
        Shortcut(TRADITIONAL, "简繁切换", null, "简"),
        Shortcut(DOUBLE_PINYIN, "双拼切换", null, "全"),
        Shortcut("tool_quick_phrase", "快捷短语", KeyIcon.PHRASE, "短语"),
        Shortcut(NIGHT, "深浅色", KeyIcon.NIGHT, "深浅"),
        Shortcut("tool_sound", "音效与震动", KeyIcon.SOUND, "音效"),
        Shortcut("tool_handwriting", "键盘手写", KeyIcon.HANDWRITING, "手写"),
        Shortcut("tool_voice", "语音键盘", KeyIcon.MIC, "语音"),
        Shortcut("tool_floating", "悬浮键盘", KeyIcon.FLOATING, "悬浮"),
        Shortcut("tool_one_handed", "单手模式", KeyIcon.ONE_HANDED, "单手"),
        Shortcut("tool_app_settings", "输入法设置", KeyIcon.SETTINGS, "设置"),
    )

    /** 出厂摆的四个。 */
    val defaults: List<String> = listOf("tool_emoji", "tool_text_edit", "tool_clipboard", "tool_keyboard_layout")

    fun find(id: String): Shortcut? = all.firstOrNull { it.id == id }

    fun labelOf(id: String): String = find(id)?.label ?: id

    /** 解析某入口在当前 [state] 下的菜单名称。 */
    fun labelOf(id: String, state: State): String = when (id) {
        NIGHT -> if (state.dark) "浅色模式" else "深色模式"
        else -> labelOf(id)
    }

    /** 解析某入口在当前 [state] 下键面应显示的图标（为空时画 [cellLabelOf]）。 */
    fun iconOf(id: String, state: State = State()): KeyIcon? = when (id) {
        NIGHT -> if (state.dark) KeyIcon.LIGHT else KeyIcon.NIGHT
        else -> find(id)?.icon
    }

    /** 解析某入口在当前 [state] 下键面应显示的短文字（无图标时画这个）。 */
    fun cellLabelOf(id: String, state: State = State()): String = when (id) {
        TRADITIONAL -> if (state.traditional) "繁" else "简"
        DOUBLE_PINYIN -> if (state.doublePinyin) state.doublePinyinScheme.take(1).ifEmpty { "双" } else "全"
        else -> find(id)?.cellLabel ?: id
    }

    /**
     * 设置里的字符串还原成入口列表。
     *
     * 空串表示还没设过、用出厂那四个；认不出的 id 丢掉，最多留 [MAX_TOOLS] 个。
     */
    fun decode(raw: String): List<String> {
        val text = raw.trim()
        if (text.isEmpty()) return defaults
        val body = text.removePrefix(PREFIX)
        return body.split(',').map { it.trim() }.filter { find(it) != null }.distinct().take(MAX_TOOLS)
    }

    fun encode(ids: List<String>): String = PREFIX + normalize(ids).joinToString(",")

    /** 往末尾加一个，重复或已经摆满时原样返回。 */
    fun add(ids: List<String>, id: String): List<String> {
        val current = normalize(ids)
        if (find(id) == null || id in current || current.size >= MAX_TOOLS) return current
        return current + id
    }

    fun remove(ids: List<String>, id: String): List<String> = normalize(ids).filterNot { it == id }

    /** 把第 [from] 个挪到第 [to] 个（交换位置），越界时原样返回。 */
    fun move(ids: List<String>, from: Int, to: Int): List<String> {
        val current = normalize(ids)
        if (from !in current.indices || to !in current.indices || from == to) return current
        val next = current.toMutableList()
        val item = next.removeAt(from)
        next.add(to, item)
        return next
    }

    /** 丢认不出的 id、去重并截到上限。 */
    fun normalize(ids: List<String>): List<String> =
        ids.filter { find(it) != null }.distinct().take(MAX_TOOLS)

    /**
     * 工具栏那一行的键：两端是「工具」与「收起」，中间按 [ids] 摆。
     *
     * [appIcon] 为真时最左边那颗默认画应用封面图标，为假时退回格子图标。
     */
    fun keySpecs(ids: List<String>, appIcon: Boolean = true): List<KeySpec> = buildList {
        val menuIcon = if (appIcon) KeyIcon.APP else KeyIcon.GRID
        add(KeySpec(KeyAction.TOOL_LAYOUT, "工具", icon = menuIcon, isTool = true, toolId = MENU))
        normalize(ids).forEachIndexed { index, id ->
            val shortcut = find(id) ?: return@forEachIndexed
            add(
                KeySpec(
                    KeyAction.TOOL_SHORTCUT,
                    shortcut.cellLabel,
                    icon = shortcut.icon,
                    isTool = true,
                    toolId = shortcut.id,
                    iconSlot = slotId(index),
                ),
            )
        }
        add(KeySpec(KeyAction.HIDE, "收起", icon = KeyIcon.HIDE, isTool = true, toolId = HIDE))
    }

    /** 工具栏中间第 [index] 个位置（从 0 起）的自定义图标槽位，图标固定在位置上，换工具不丢。 */
    fun slotId(index: Int): String = "slot_${index + 1}"

    /** 工具栏按键对应的自定义图标标识：中间走位置槽位，两端走固定标识。 */
    fun idOf(spec: KeySpec): String = when {
        spec.iconSlot.isNotEmpty() -> spec.iconSlot
        spec.action == KeyAction.TOOL_LAYOUT -> MENU
        spec.action == KeyAction.HIDE -> HIDE
        else -> ""
    }

    /**
     * 外观页里可自定义图标的全部位置：工具、中间按当前摆放的各位置、收起。
     * 中间位置的 id 是槽位，名字与默认图标取自当前摆在那里的工具。
     */
    fun customizableEntries(activeIds: List<String> = defaults): List<Shortcut> = buildList {
        add(Shortcut(MENU, "工具", KeyIcon.APP, "工具"))
        normalize(activeIds).mapNotNull(::find).forEachIndexed { index, shortcut ->
            add(shortcut.copy(id = slotId(index)))
        }
        add(Shortcut(HIDE, "收起", KeyIcon.HIDE, "收起"))
    }
}
