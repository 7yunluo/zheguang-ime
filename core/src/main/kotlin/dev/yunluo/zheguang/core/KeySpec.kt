// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/** 键面图标，具体图形由视图层映射。 */
enum class KeyIcon {
    GRID, LAYOUT, SPLIT, EMOJI, EDIT, CUT, DIALPAD, HIDE,
    SHIFT, CAPS, BACKSPACE, RETURN, SEND, SEARCH, NEXT, DONE, GO,
    LOCK, LOCK_OPEN, BACK, MIC, LANGUAGE, SPACE,
    DICTIONARY, DICTIONARY_OPEN,
    TUNE, TRANSLATE, INSTANT_TRANSLATE, SCREEN_TRANSLATE, PHRASE, NIGHT, LIGHT, SOUND, HANDWRITING, FLOATING, ONE_HANDED, SETTINGS,

    /** 应用自己的封面图标，工具条最左边那颗用。 */
    APP,

    /** 笔画键盘五画矢量键帽图标（横、竖、撇、点、折 ㇜）。 */
    STROKE_H,
    STROKE_S,
    STROKE_P,
    STROKE_N,
    STROKE_Z,
}

/** 是否为五笔画矢量键帽图标。 */
val KeyIcon.isStroke: Boolean
    get() = this == KeyIcon.STROKE_H ||
        this == KeyIcon.STROKE_S ||
        this == KeyIcon.STROKE_P ||
        this == KeyIcon.STROKE_N ||
        this == KeyIcon.STROKE_Z

/** 按键动作类型。 */
enum class KeyAction {
    TEXT,
    SHIFT,
    BACKSPACE,
    ENTER,
    SPACE,
    LANGUAGE,
    SYMBOLS,
    COMMA,
    PERIOD,
    TOOL_LAYOUT,
    TOOL_SPLIT,
    NUMPAD,
    HIDE,
    SEND,
    SEGMENT,
    SEPARATOR,
    RETRY,
    QUICK_PUNCT,
    /** 候选区工具栏上的可定制入口，具体是哪一个看 [KeySpec.toolId]。 */
    TOOL_SHORTCUT,
    /** 手写画板的占位区，实际笔迹由盖在上面的手写视图绘制与接收触摸。 */
    HANDWRITING,
    /** 语音键盘中间的语音键占位区，实际绘制与按住说话由盖在上面的语音键视图负责。 */
    VOICE_PAD,
    /** 九格式键盘分体时中缝里那颗键：点一下左右半边互换。 */
    SPLIT_SWAP,
    /** 数字键盘半边的数字键：直接上屏这个数字，不进组字（九键的九格键帽才是编码）。 */
    DIGIT,
}

/**
 * 一个按键的声明。
 *
 * @param action 按下后触发的动作
 * @param label 键面主标签
 * @param text 文本键实际提交的字符
 * @param hint 键面右上角的副标签
 * @param weight 在整行中的宽度权重
 * @param isTool 是否属于工具条（只画图标，不画键底）
 * @param swipeUp 上滑提交的文本
 * @param swipeDown 下滑提交的文本
 * @param swipeUpAction 上滑触发的动作，代替提交文本
 * @param swipeDownAction 下滑触发的动作
 * @param icon 键面图标
 * @param active 是否处于激活态（如 Shift）
 * @param badgeIcon 键面顶部的小角标图标
 * @param badgeActive 角标是否处于点亮态
 * @param noticeDot 键面右上角有没有提示红点
 * @param languageCode 语言键当前语言的代码
 * @param splitDuplicate 分体时是否在另一半内侧复制一份
 * @param longPressOptions 长按气泡里逐格列出的可选项（九键的 ABC、笔画键上的数字）
 * @param toolId 工具栏入口的标识，见 [ToolBarShortcuts]
 */
data class KeySpec(
    val action: KeyAction,
    val label: String,
    val text: String = "",
    val hint: String = "",
    val weight: Float = 1f,
    val isTool: Boolean = false,
    val swipeUp: String = "",
    val swipeDown: String = "",
    val swipeUpAction: KeyAction? = null,
    val swipeDownAction: KeyAction? = null,
    val icon: KeyIcon? = null,
    val active: Boolean = false,
    val badgeIcon: KeyIcon? = null,
    val badgeActive: Boolean = false,
    val noticeDot: Boolean = false,
    val languageCode: String = "",
    val splitDuplicate: Boolean = false,
    val longPressOptions: List<String> = emptyList(),
    val toolId: String = "",
    /** 工具栏中间位置的自定义图标槽位，见 [ToolBarShortcuts.slotId]；图标跟位置走，不跟工具走。 */
    val iconSlot: String = "",
)

/** 按键上的滑动手势方向。 */
enum class KeyFlick { UP, DOWN }

/**
 * 一套键盘的结构。
 *
 * @param rows 每行的按键
 * @param rowWeights 每行的高度权重，缺省时每行等分
 * @param rowFixedDp 每行的固定高度（dp），大于 0 的行不随键高变化，缺省时所有行都随键高
 * @param rowSplits 每行是否参与分体，缺省时每行都分
 * @param rowSplitAfter 每行分体时左半包含的键数，0 表示按行宽自动切分
 * @param unitWidth 一行按多少个等宽单位排布
 * @param gapKey 分体时落在中缝正中的那颗键，不分体时不存在
 */
data class KeyboardSpec(
    val rows: List<List<KeySpec>>,
    val rowWeights: List<Float> = emptyList(),
    val rowFixedDp: List<Float> = emptyList(),
    val rowSplits: List<Boolean> = emptyList(),
    val rowSplitAfter: List<Int> = emptyList(),
    val unitWidth: Float = 10f,
    val gapKey: KeySpec? = null,
)

/** 给工具条最左边那颗「工具」键加上更新提示红点。 */
fun KeyboardSpec.withToolNoticeDot(show: Boolean = true): KeyboardSpec {
    if (!show) return this
    return copy(
        rows = rows.map { row ->
            row.map { key -> if (key.action == KeyAction.TOOL_LAYOUT) key.copy(noticeDot = true) else key }
        },
    )
}

/** 给处于开启状态的工具栏快捷入口标上激活态。 */
fun KeyboardSpec.withActiveTools(activeToolIds: Set<String>): KeyboardSpec {
    if (activeToolIds.isEmpty()) return this
    return copy(
        rows = rows.map { row ->
            row.map { key ->
                if (key.action == KeyAction.TOOL_SHORTCUT && key.toolId in activeToolIds) {
                    key.copy(active = true)
                } else {
                    key
                }
            }
        },
    )
}

/** 按当前工具状态更新工具栏动态入口的图标与文字（简/繁、全/双拼方案、日/夜）。 */
fun KeyboardSpec.withToolState(state: ToolBarShortcuts.State): KeyboardSpec = copy(
    rows = rows.map { row ->
        row.map { key ->
            if (key.action == KeyAction.TOOL_SHORTCUT) {
                key.copy(
                    icon = ToolBarShortcuts.iconOf(key.toolId, state),
                    label = ToolBarShortcuts.cellLabelOf(key.toolId, state),
                )
            } else {
                key
            }
        }
    },
)

/** 按宿主输入框语义（[EnterAction]）更新右下角发送/回车键的图标与文案。 */
fun KeyboardSpec.withEnterAction(action: EnterAction): KeyboardSpec {
    if (action == EnterAction.RETURN) return this
    return copy(
        rows = rows.map { row ->
            row.map { key ->
                if (key.action == KeyAction.SEND || key.action == KeyAction.ENTER) {
                    key.copy(label = action.label, icon = action.icon)
                } else {
                    key
                }
            }
        },
    )
}

