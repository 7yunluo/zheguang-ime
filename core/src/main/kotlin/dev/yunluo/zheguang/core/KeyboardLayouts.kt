// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 九格式键盘（九键 / 笔画）的分体形态。
 *
 * @param numbersLeft 数字键盘那一半在左，否则在右；中缝里的切换键点一下互换
 */
data class NineSplit(val numbersLeft: Boolean)

/** 内置键盘布局。 */
object KeyboardLayouts {

    private val splitDuplicateKeys = setOf('g', 'v')

    /** 数字页左右两侧窄列的宽度，与九键两侧列保持一致。 */
    private const val COLUMN_WEIGHT = 0.8f

    /** 数字页数字键的宽度，与九键数字键保持一致。 */
    private const val DIGIT_WEIGHT = 1.1334f

    /** 九键式键盘左右两侧列的宽度。 */
    private const val SIDE_WEIGHT = 0.8f

    /** 九键式键盘中间主键的宽度。 */
    private const val T9_WEIGHT = 1.1334f

    /** 九键式键盘一整行的宽度单位数（左列 0.8 + 三个主键 + 右列 0.8）。 */
    private const val PAD_UNIT = 5f

    /** 九格式键盘分体时每一半的键数（数字键盘 / 九格都是四列），也是整行的宽度单位数。 */
    private const val SPLIT_HALF_KEYS = 4f

    /** 注音键盘一整行的宽度单位数（大千第一行 11 键）。 */
    private const val ZHUYIN_UNIT = 11f

    /** 手写键盘一整行的宽度单位数，与 26 键编辑区的出厂单位一致。 */
    private const val HANDWRITING_UNIT = 10f

    /** 手写区高度的默认权重，与 26 键四行内容等高。 */
    const val HANDWRITING_AREA_WEIGHT = 3f

    /** 手写区右侧退格列 / 符号条列的宽度。 */
    private const val HANDWRITING_SIDE_WEIGHT = 1.5f

    /** 画布三行的高度比例：最上面那一行带退格，中间两行带符号条。 */
    private const val HANDWRITING_TOP_ROW_WEIGHT = 0.7f
    private const val HANDWRITING_MIDDLE_ROW_WEIGHT = 1.4f
    private const val HANDWRITING_BOTTOM_ROW_WEIGHT = 0.9f

    /** 手写区高度的下限权重，再小就写不下字了。 */
    private const val MIN_HANDWRITING_AREA_WEIGHT = 1.5f

    /** 手写键盘底行（编辑区）固定高度，不跟着键盘高度调节变化。 */
    const val HANDWRITING_EDIT_ROW_DP = 42f

    private fun letters(
        source: String,
        punctuation: Map<Char, String>,
        shifted: Boolean = false,
        splitDuplicates: Set<Char> = emptySet(),
        uppercaseLabel: Boolean = true,
        swipe: QuickPunctuation.Swipe = QuickPunctuation.Swipe.UP,
        labelOf: ((Char) -> String)? = null,
    ): List<KeySpec> =
        source.map { ch ->
            val text = if (shifted) ch.uppercaseChar().toString() else ch.toString()
            val hint = punctuation[ch].orEmpty()
            KeySpec(
                KeyAction.TEXT,
                labelOf?.invoke(ch) ?: if (uppercaseLabel) text.uppercase() else text,
                text,
                hint,
                swipeUp = if (swipe == QuickPunctuation.Swipe.UP) hint else "",
                swipeDown = if (swipe == QuickPunctuation.Swipe.DOWN) hint else "",
                splitDuplicate = ch in splitDuplicates,
            )
        }

    /** 工具条那一行：两端固定，中间按用户定制的入口摆。 */
    private fun toolRow(tools: List<String>, appIcon: Boolean): List<KeySpec> =
        ToolBarShortcuts.keySpecs(tools, appIcon)

    /**
     * 编辑区底行：按排布把每个槽位翻译成一个键。
     *
     * 合并键（[EditRowToken.SYMBOLS_NUMPAD]、[EditRowToken.COMMA_PERIOD]）的上滑 / 下滑
     * 跟随快捷标点方向，关掉快捷标点时按上滑算。
     */
    private fun editRowKeys(
        row: EditRowLayout,
        chinese: Boolean,
        japanese: Boolean,
        englishWordMode: Boolean,
        languageLabel: String?,
        languageCode: String,
        swipe: QuickPunctuation.Swipe,
        enterAction: EnterAction = EnterAction.RETURN,
    ): List<KeySpec> {
        val preset = row.preset
        val flickUp = swipe != QuickPunctuation.Swipe.DOWN
        val commaLabel = when {
            japanese -> "、"
            chinese -> "，"
            else -> ","
        }
        val periodLabel = if (japanese || chinese) "。" else "."
        val dictionaryBadge = !chinese && !japanese
        val keys = ArrayList<KeySpec>(preset.slots)
        for (slot in 0 until preset.slots) {
            val weight = row.weights.getOrElse(slot) { 1f }
            val token = EditRow.tokenAt(row, slot)
            keys += when {
                slot == preset.spaceSlot -> KeySpec(KeyAction.SPACE, "空格", " ", weight = weight)
                // 发送键跟随宿主输入框语义（回车/搜索/发送/下一项/完成/前往）
                slot == preset.sendSlot ->
                    KeySpec(KeyAction.SEND, enterAction.label, weight = weight, icon = enterAction.icon)
                else -> tokenKey(
                    token ?: EditRowToken.SYMBOLS,
                    weight,
                    commaLabel,
                    periodLabel,
                    dictionaryBadge,
                    englishWordMode,
                    flickUp,
                    languageLabel,
                    languageCode,
                    chinese,
                    japanese,
                )
            }
        }
        return keys
    }

    /**
     * 编辑区的权重按 [unitWidth] 等比换算。
     *
     * 各键盘的行宽单位不一样（九键 5、注音 11、26 键 10），编辑区出厂权重是按预设的 unit
     * 算的；不换算的话权重和小于 unitWidth，整行会被居中缩进、左右各留一块空白。
     */
    private fun EditRowLayout.filling(unitWidth: Float): EditRowLayout {
        val factor = unitWidth / preset.unit
        return if (factor == 1f) this else copy(weights = weights.map { it * factor })
    }

    /** 单个可换位功能对应的键。 */
    private fun tokenKey(
        token: EditRowToken,
        weight: Float,
        commaLabel: String,
        periodLabel: String,
        dictionaryBadge: Boolean,
        englishWordMode: Boolean,
        flickUp: Boolean,
        languageLabel: String?,
        languageCode: String,
        chinese: Boolean,
        japanese: Boolean,
    ): KeySpec = when (token) {
        EditRowToken.SYMBOLS -> KeySpec(KeyAction.SYMBOLS, "符", weight = weight)
        EditRowToken.NUMPAD -> KeySpec(KeyAction.NUMPAD, "123", weight = weight)
        EditRowToken.COMMA -> KeySpec(
            KeyAction.COMMA,
            commaLabel,
            weight = weight,
            badgeIcon = if (dictionaryBadge) KeyIcon.DICTIONARY else null,
            badgeActive = dictionaryBadge && englishWordMode,
        )
        EditRowToken.PERIOD -> KeySpec(KeyAction.PERIOD, periodLabel, weight = weight)
        EditRowToken.LANGUAGE -> KeySpec(
            KeyAction.LANGUAGE,
            languageLabel ?: when {
                japanese -> "日"
                chinese -> "中"
                else -> "EN"
            },
            weight = weight,
            badgeIcon = KeyIcon.LANGUAGE,
            languageCode = languageCode,
        )
        EditRowToken.SYMBOLS_NUMPAD -> KeySpec(
            KeyAction.NUMPAD,
            "123",
            weight = weight,
            hint = "符",
            swipeUpAction = if (flickUp) KeyAction.SYMBOLS else null,
            swipeDownAction = if (flickUp) null else KeyAction.SYMBOLS,
        )
        EditRowToken.COMMA_PERIOD -> KeySpec(
            KeyAction.COMMA,
            commaLabel,
            weight = weight,
            hint = periodLabel,
            swipeUp = if (flickUp) periodLabel else "",
            swipeDown = if (flickUp) "" else periodLabel,
            badgeIcon = if (dictionaryBadge) KeyIcon.DICTIONARY else null,
            badgeActive = dictionaryBadge && englishWordMode,
        )
    }

    /** 26 键 QWERTY。 */
    fun qwerty(
        shifted: Boolean = false,
        chinese: Boolean = true,
        caps: Boolean = false,
        showToolbar: Boolean = true,
        typing: Boolean = false,
        punctuation: Map<Char, String> = QuickPunctuation.defaults,
        punctuationSwipe: QuickPunctuation.Swipe = QuickPunctuation.Swipe.UP,
        englishWordMode: Boolean = false,
        japanese: Boolean = false,
        languageLabel: String? = null,
        languageCode: String = "",
        editRow: EditRowLayout = EditRow.default(EditRowPreset.CLASSIC),
        shiftSeparator: Boolean = true,
        tools: List<String> = ToolBarShortcuts.defaults,
        toolbarAppIcon: Boolean = true,
        enterAction: EnterAction = EnterAction.RETURN,
    ): KeyboardSpec {
        val shiftIcon = if (caps) KeyIcon.CAPS else KeyIcon.SHIFT
        // 关掉分词键后，分词改挂到 Shift 的上下滑，方向跟随快捷标点（关掉快捷标点时按上滑）
        val shiftFlick = chinese && !shiftSeparator
        val flickUp = punctuationSwipe != QuickPunctuation.Swipe.DOWN
        // 中文组字过程中首键换成「分词」
        val leadingKey = if (chinese && typing && shiftSeparator) {
            KeySpec(KeyAction.SEPARATOR, "分词", weight = 1.5f)
        } else {
            KeySpec(
                KeyAction.SHIFT,
                "⇧",
                weight = 1.5f,
                icon = shiftIcon,
                active = shifted,
                hint = if (shiftFlick) "分词" else "",
                swipeUpAction = if (shiftFlick && flickUp) KeyAction.SEPARATOR else null,
                swipeDownAction = if (shiftFlick && !flickUp) KeyAction.SEPARATOR else null,
            )
        }
        val homeRow = letters(
            "asdfghjkl",
            punctuation,
            shifted,
            splitDuplicateKeys,
            uppercaseLabel = chinese || shifted,
            swipe = punctuationSwipe,
        ).toMutableList()
        if (japanese) {
            homeRow += KeySpec(KeyAction.TEXT, "ー", "ー")
        }
        return KeyboardSpec(
            rows = listOfNotNull(
                if (showToolbar) toolRow(tools, toolbarAppIcon) else null,
                letters("qwertyuiop", punctuation, shifted, uppercaseLabel = chinese || shifted, swipe = punctuationSwipe),
                homeRow,
                listOf(leadingKey) + letters(
                    "zxcvbnm",
                    punctuation,
                    shifted,
                    splitDuplicateKeys,
                    uppercaseLabel = chinese || shifted,
                    swipe = punctuationSwipe,
                ) + listOf(
                    KeySpec(KeyAction.BACKSPACE, "⌫", weight = 1.5f, icon = KeyIcon.BACKSPACE),
                ),
                editRowKeys(
                    editRow,
                    chinese,
                    japanese,
                    englishWordMode,
                    languageLabel,
                    languageCode,
                    punctuationSwipe,
                    enterAction,
                ),
            ),
            rowWeights = if (showToolbar) listOf(0.55f, 1f, 1f, 1f, 1f) else listOf(1f, 1f, 1f, 1f),
            rowSplits = if (showToolbar) listOf(false, true, true, true, true) else listOf(true, true, true, true),
            rowSplitAfter = if (showToolbar) {
                listOf(0, 5, 5, 5, editRow.preset.spaceSlot)
            } else {
                listOf(5, 5, 5, editRow.preset.spaceSlot)
            },
            unitWidth = 10f,
        )
    }

    /**
     * 九键式键盘：左列给快捷标点条占位、中间九格、右列三个功能键、底行按编辑区排布。
     *
     * 九键与笔画共用这一个架子，键宽、行高、皮肤与外观配置才都通用。
     */
    private fun ninePad(
        showToolbar: Boolean,
        tools: List<String>,
        toolbarAppIcon: Boolean,
        editRow: EditRowLayout,
        languageLabel: String?,
        languageCode: String,
        cells: List<KeySpec>,
        rowRight: List<KeySpec>,
        swipe: QuickPunctuation.Swipe = QuickPunctuation.Swipe.UP,
    ): KeyboardSpec {
        require(cells.size == 9 && rowRight.size == 3) { "九格键盘要有 9 个主键与 3 个右侧键" }
        // 左列由可滚动的快捷标点条盖住，这里只占位
        fun punctSlot(): KeySpec = KeySpec(KeyAction.QUICK_PUNCT, "", weight = SIDE_WEIGHT)
        return KeyboardSpec(
            rows = listOfNotNull(
                if (showToolbar) toolRow(tools, toolbarAppIcon) else null,
                listOf(punctSlot(), cells[0], cells[1], cells[2], rowRight[0]),
                listOf(punctSlot(), cells[3], cells[4], cells[5], rowRight[1]),
                listOf(punctSlot(), cells[6], cells[7], cells[8], rowRight[2]),
                // 底行按编辑区排布铺，出厂五个键左右对称
                editRowKeys(
                    editRow.filling(PAD_UNIT),
                    chinese = true,
                    japanese = false,
                    englishWordMode = false,
                    languageLabel = languageLabel,
                    languageCode = languageCode,
                    swipe = swipe,
                ),
            ),
            rowWeights = if (showToolbar) listOf(0.55f, 1f, 1f, 1f, 1f) else listOf(1f, 1f, 1f, 1f),
            rowSplits = List(if (showToolbar) 5 else 4) { false },
            unitWidth = PAD_UNIT,
        )
    }

    /**
     * 九格式键盘的分体形态：一半是数字键盘、一半是九格（[NineSplit.numbersLeft] 决定数字在哪边），
     * 中缝里那颗键点一下左右互换。
     *
     * 两半都是四列四行、键宽一致；数字半边的左列由数学符号条盖住（与数字页同一份 `numpad_symbols`）。
     * 底行固定是两半各四个键（数字半边 ⌫ 0 回车、九格半边 符 空格 语言 回车），不吃编辑区自定义。
     */
    private fun nineSplitPad(
        split: NineSplit,
        cells: List<KeySpec>,
        rowRight: List<KeySpec>,
        showToolbar: Boolean,
        tools: List<String>,
        toolbarAppIcon: Boolean,
        languageLabel: String?,
        languageCode: String,
    ): KeyboardSpec {
        require(cells.size == 9 && rowRight.size == 3) { "九格键盘要有 9 个主键与 3 个右侧键" }
        fun even(spec: KeySpec): KeySpec = spec.copy(weight = 1f)
        fun punctSlot(): KeySpec = KeySpec(KeyAction.QUICK_PUNCT, "", weight = 1f)
        // 数字半边的数字直接上屏，不进组字（九键的九格键帽才是 T9 编码）
        fun digit(text: String): KeySpec = KeySpec(KeyAction.DIGIT, text, text, weight = 1f)
        val grid = (0 until 3).map { index ->
            listOf(
                even(cells[index * 3]),
                even(cells[index * 3 + 1]),
                even(cells[index * 3 + 2]),
                even(rowRight[index]),
            )
        }
        val numbers = listOf(
            listOf(punctSlot(), digit("1"), digit("2"), digit("3")),
            listOf(punctSlot(), digit("4"), digit("5"), digit("6")),
            listOf(punctSlot(), digit("7"), digit("8"), digit("9")),
            listOf(
                punctSlot(),
                KeySpec(KeyAction.BACKSPACE, "⌫", weight = 1f, icon = KeyIcon.BACKSPACE),
                digit("0"),
                KeySpec(KeyAction.SEND, "回车", weight = 1f, icon = KeyIcon.RETURN),
            ),
        )
        val language = tokenKey(
            EditRowToken.LANGUAGE,
            weight = 1f,
            commaLabel = "，",
            periodLabel = "。",
            dictionaryBadge = false,
            englishWordMode = false,
            flickUp = true,
            languageLabel = languageLabel,
            languageCode = languageCode,
            chinese = true,
            japanese = false,
        )
        val editBottom = listOf(
            KeySpec(KeyAction.SYMBOLS, "符", weight = 1f),
            KeySpec(KeyAction.SPACE, "空格", " ", weight = 1f),
            language,
            KeySpec(KeyAction.SEND, "回车", weight = 1f, icon = KeyIcon.RETURN),
        )
        val content = if (split.numbersLeft) {
            List(3) { index -> numbers[index] + grid[index] }
        } else {
            List(3) { index -> grid[index] + numbers[index] }
        }
        val bottom = if (split.numbersLeft) {
            numbers[3] + editBottom
        } else {
            editBottom + numbers[3]
        }
        val rows = listOfNotNull(
            if (showToolbar) toolRow(tools, toolbarAppIcon) else null,
            content[0],
            content[1],
            content[2],
            bottom,
        )
        val toolbarRow = if (showToolbar) 1 else 0
        return KeyboardSpec(
            rows = rows,
            rowWeights = List(rows.size) { index -> if (showToolbar && index == 0) 0.55f else 1f },
            rowSplits = List(rows.size) { it >= toolbarRow },
            rowSplitAfter = List(rows.size) { if (it >= toolbarRow) SPLIT_HALF_KEYS.toInt() else 0 },
            unitWidth = SPLIT_HALF_KEYS,
            gapKey = KeySpec(KeyAction.SPLIT_SWAP, "⇄", weight = 1f),
        )
    }

    /** 九键 T9 布局。 */
    fun nineKey(
        chinese: Boolean = true,
        showToolbar: Boolean = true,
        languageLabel: String? = null,
        languageCode: String = "",
        editRow: EditRowLayout = EditRow.default(EditRowPreset.NINE),
        tools: List<String> = ToolBarShortcuts.defaults,
        toolbarAppIcon: Boolean = true,
        split: NineSplit? = null,
    ): KeyboardSpec {
        // 九键的字母键长按弹出这个键的全部字母（ABC / PQRS …）
        fun t9(label: String, digit: String): KeySpec = KeySpec(
            KeyAction.TEXT,
            label,
            digit,
            hint = digit,
            weight = T9_WEIGHT,
            longPressOptions = label.map { it.toString() },
        )
        val cells = listOf(
            KeySpec(KeyAction.SEGMENT, "分词", hint = "1", weight = T9_WEIGHT),
            t9("ABC", "2"),
            t9("DEF", "3"),
            t9("GHI", "4"),
            t9("JKL", "5"),
            t9("MNO", "6"),
            t9("PQRS", "7"),
            t9("TUV", "8"),
            t9("WXYZ", "9"),
        )
        val rowRight = listOf(
            KeySpec(KeyAction.BACKSPACE, "⌫", weight = SIDE_WEIGHT, icon = KeyIcon.BACKSPACE),
            KeySpec(KeyAction.RETRY, "重输", weight = SIDE_WEIGHT),
            KeySpec(KeyAction.TEXT, "0", "0", weight = SIDE_WEIGHT),
        )
        if (split != null) {
            return nineSplitPad(
                split = split,
                cells = cells,
                rowRight = rowRight,
                showToolbar = showToolbar,
                tools = tools,
                toolbarAppIcon = toolbarAppIcon,
                languageLabel = languageLabel,
                languageCode = languageCode,
            )
        }
        return ninePad(
            showToolbar = showToolbar,
            tools = tools,
            toolbarAppIcon = toolbarAppIcon,
            editRow = editRow,
            languageLabel = languageLabel,
            languageCode = languageCode,
            cells = cells,
            rowRight = rowRight,
        )
    }

    /**
     * 笔画键盘：与九键同一套排布，左列为快捷标点条，中间九格为五笔画、通配、分词与冒号分号，
     * 右列为退格、重输与数字 `0`。
     */
    fun stroke(
        showToolbar: Boolean = true,
        languageLabel: String? = null,
        languageCode: String = "",
        editRow: EditRowLayout = EditRow.default(EditRowPreset.NINE),
        punctuationSwipe: QuickPunctuation.Swipe = QuickPunctuation.Swipe.UP,
        tools: List<String> = ToolBarShortcuts.defaults,
        toolbarAppIcon: Boolean = true,
        split: NineSplit? = null,
    ): KeyboardSpec {
        // 每格再挂一个数字：键面角标显示，上下滑或长按都能上屏（与快捷标点同一套手势）
        fun onDigit(spec: KeySpec, digit: Char): KeySpec {
            val text = digit.toString()
            val up = punctuationSwipe != QuickPunctuation.Swipe.DOWN
            return spec.copy(
                hint = text,
                swipeUp = if (punctuationSwipe == QuickPunctuation.Swipe.OFF || !up) "" else text,
                swipeDown = if (punctuationSwipe == QuickPunctuation.Swipe.DOWN) text else "",
                longPressOptions = listOf(text),
            )
        }
        fun strokeKey(label: String, code: Char, digit: Char): KeySpec = onDigit(
            KeySpec(
                KeyAction.TEXT,
                label,
                code.toString(),
                weight = T9_WEIGHT,
                icon = StrokeKeys.iconOf(code),
            ),
            digit,
        )
        val keys = StrokeKeys.keys
        val cells = listOf(
            strokeKey(keys[0].first, keys[0].second, '1'),
            strokeKey(keys[1].first, keys[1].second, '2'),
            strokeKey(keys[2].first, keys[2].second, '3'),
            strokeKey(keys[3].first, keys[3].second, '4'),
            strokeKey(keys[4].first, keys[4].second, '5'),
            onDigit(
                KeySpec(KeyAction.TEXT, "通配", StrokeKeys.WILDCARD.toString(), weight = T9_WEIGHT),
                '6',
            ),
            onDigit(KeySpec(KeyAction.SEPARATOR, "分词", weight = T9_WEIGHT), '7'),
            onDigit(KeySpec(KeyAction.TEXT, "：", "：", weight = T9_WEIGHT), '8'),
            onDigit(KeySpec(KeyAction.TEXT, "；", "；", weight = T9_WEIGHT), '9'),
        )
        val rowRight = listOf(
            KeySpec(KeyAction.BACKSPACE, "⌫", weight = SIDE_WEIGHT, icon = KeyIcon.BACKSPACE),
            KeySpec(KeyAction.RETRY, "重输", weight = SIDE_WEIGHT),
            KeySpec(KeyAction.TEXT, "0", "0", weight = SIDE_WEIGHT),
        )
        if (split != null) {
            return nineSplitPad(
                split = split,
                cells = cells,
                rowRight = rowRight,
                showToolbar = showToolbar,
                tools = tools,
                toolbarAppIcon = toolbarAppIcon,
                languageLabel = languageLabel,
                languageCode = languageCode,
            )
        }
        return ninePad(
            showToolbar = showToolbar,
            tools = tools,
            toolbarAppIcon = toolbarAppIcon,
            editRow = editRow,
            languageLabel = languageLabel,
            languageCode = languageCode,
            cells = cells,
            rowRight = rowRight,
            swipe = punctuationSwipe,
        )
    }


    /** 注音键盘：大千式四行注音符号，退格在第四行末尾，底行用 26 键那套编辑区排布。 */
    fun zhuyin(
        showToolbar: Boolean = true,
        languageLabel: String? = null,
        languageCode: String = "",
        editRow: EditRowLayout = EditRow.default(EditRowPreset.CLASSIC),
        tools: List<String> = ToolBarShortcuts.defaults,
        toolbarAppIcon: Boolean = true,
    ): KeyboardSpec {
        fun symbolKey(symbol: String): KeySpec {
            val code = ZhuyinKeys.codeOf(symbol) ?: ' '
            return KeySpec(KeyAction.TEXT, symbol, code.toString())
        }
        val symbolRows = ZhuyinKeys.rows.map { row -> row.map(::symbolKey) }
        // 大千的删除键落在第四行末尾，正好补成 11 键与第一行对齐
        val rows = symbolRows.dropLast(1) +
            listOf(symbolRows.last() + KeySpec(KeyAction.BACKSPACE, "⌫", weight = 1f, icon = KeyIcon.BACKSPACE))
        return KeyboardSpec(
            rows = listOfNotNull(
                if (showToolbar) toolRow(tools, toolbarAppIcon) else null,
                *rows.toTypedArray(),
                editRowKeys(
                    editRow.filling(ZHUYIN_UNIT),
                    chinese = true,
                    japanese = false,
                    englishWordMode = false,
                    languageLabel = languageLabel,
                    languageCode = languageCode,
                    swipe = QuickPunctuation.Swipe.UP,
                ),
            ),
            rowWeights = List(rows.size + if (showToolbar) 2 else 1) { if (it == 0 && showToolbar) 0.55f else 1f },
            rowSplits = List(rows.size + if (showToolbar) 2 else 1) { false },
            unitWidth = ZHUYIN_UNIT,
        )
    }

    /** 仓颉键盘：26 键排列，键帽是字根，行首固定是分词键（仓颉没有大写字母）。 */
    fun cangjie(
        showToolbar: Boolean = true,
        punctuation: Map<Char, String> = QuickPunctuation.defaults,
        punctuationSwipe: QuickPunctuation.Swipe = QuickPunctuation.Swipe.UP,
        languageLabel: String? = null,
        languageCode: String = "",
        editRow: EditRowLayout = EditRow.default(EditRowPreset.CLASSIC),
        tools: List<String> = ToolBarShortcuts.defaults,
        toolbarAppIcon: Boolean = true,
    ): KeyboardSpec {
        val separator = KeySpec(KeyAction.SEPARATOR, "分词", weight = 1.5f)
        val rootLabel: (Char) -> String = { CangjieRoots.rootOf(it) }
        return KeyboardSpec(
            rows = listOfNotNull(
                if (showToolbar) toolRow(tools, toolbarAppIcon) else null,
                letters(
                    "qwertyuiop",
                    punctuation,
                    uppercaseLabel = false,
                    swipe = punctuationSwipe,
                    labelOf = rootLabel,
                ),
                letters(
                    "asdfghjkl",
                    punctuation,
                    uppercaseLabel = false,
                    swipe = punctuationSwipe,
                    labelOf = rootLabel,
                ),
                listOf(separator) + letters(
                    "zxcvbnm",
                    punctuation,
                    uppercaseLabel = false,
                    swipe = punctuationSwipe,
                    labelOf = rootLabel,
                ) + listOf(
                    KeySpec(KeyAction.BACKSPACE, "⌫", weight = 1.5f, icon = KeyIcon.BACKSPACE),
                ),
                editRowKeys(
                    editRow,
                    chinese = true,
                    japanese = false,
                    englishWordMode = false,
                    languageLabel = languageLabel,
                    languageCode = languageCode,
                    swipe = punctuationSwipe,
                ),
            ),
            rowWeights = if (showToolbar) listOf(0.55f, 1f, 1f, 1f, 1f) else listOf(1f, 1f, 1f, 1f),
            rowSplits = if (showToolbar) listOf(false, true, true, true, true) else listOf(true, true, true, true),
            rowSplitAfter = if (showToolbar) {
                listOf(0, 5, 5, 5, editRow.preset.spaceSlot)
            } else {
                listOf(5, 5, 5, editRow.preset.spaceSlot)
            },
            unitWidth = 10f,
        )
    }

    /**
     * 数字页：九宫格数字 + 左侧常用符号。
     *
     * [showToolbar] 为假时省掉工具条那一行，把那一行让给候选栏。
     */
    fun numberPad(
        showToolbar: Boolean = true,
        tools: List<String> = ToolBarShortcuts.defaults,
        toolbarAppIcon: Boolean = true,
        enterAction: EnterAction = EnterAction.RETURN,
    ): KeyboardSpec = KeyboardSpec(
        rows = listOfNotNull(
            if (showToolbar) toolRow(tools, toolbarAppIcon) else null,
            // 左列由可滚动的符号条盖住，这里只占位
            listOf(
                KeySpec(KeyAction.QUICK_PUNCT, "", weight = COLUMN_WEIGHT),
                KeySpec(KeyAction.TEXT, "1", "1", weight = DIGIT_WEIGHT),
                KeySpec(KeyAction.TEXT, "2", "2", weight = DIGIT_WEIGHT),
                KeySpec(KeyAction.TEXT, "3", "3", weight = DIGIT_WEIGHT),
                KeySpec(KeyAction.BACKSPACE, "⌫", weight = COLUMN_WEIGHT, icon = KeyIcon.BACKSPACE),
            ),
            listOf(
                KeySpec(KeyAction.QUICK_PUNCT, "", weight = COLUMN_WEIGHT),
                KeySpec(KeyAction.TEXT, "4", "4", weight = DIGIT_WEIGHT),
                KeySpec(KeyAction.TEXT, "5", "5", weight = DIGIT_WEIGHT),
                KeySpec(KeyAction.TEXT, "6", "6", weight = DIGIT_WEIGHT),
                KeySpec(KeyAction.TEXT, ".", ".", weight = COLUMN_WEIGHT),
            ),
            listOf(
                KeySpec(KeyAction.QUICK_PUNCT, "", weight = COLUMN_WEIGHT),
                KeySpec(KeyAction.TEXT, "7", "7", weight = DIGIT_WEIGHT),
                KeySpec(KeyAction.TEXT, "8", "8", weight = DIGIT_WEIGHT),
                KeySpec(KeyAction.TEXT, "9", "9", weight = DIGIT_WEIGHT),
                KeySpec(KeyAction.TEXT, "@", "@", weight = COLUMN_WEIGHT),
            ),
            // 底行同样五列权重，0 正好落在中间数字列上
            listOf(
                KeySpec(KeyAction.SYMBOLS, "符", weight = COLUMN_WEIGHT),
                KeySpec(KeyAction.NUMPAD, "返回", weight = DIGIT_WEIGHT),
                KeySpec(KeyAction.TEXT, "0", "0", weight = DIGIT_WEIGHT),
                KeySpec(KeyAction.SPACE, "空格", " ", weight = DIGIT_WEIGHT),
                KeySpec(KeyAction.SEND, enterAction.label, weight = COLUMN_WEIGHT, icon = enterAction.icon),
            ),
        ),
        rowWeights = if (showToolbar) listOf(0.55f, 1f, 1f, 1f, 1f) else listOf(1f, 1f, 1f, 1f),
        rowSplits = if (showToolbar) List(5) { false } else List(4) { false },
        unitWidth = 5f,
    )

    /**
     * 手写键盘：左边一整块 [KeyAction.HANDWRITING] 占位区盖手写视图，右列上面是退格、下面是符号条占位，
     * 底行用九键那套五键编辑区，键盘总高与九键一致。
     *
     * 画布占三行、退格占第一行的右列、符号条占后两行的右列。底行高度固定，
     * 调节键盘高度时只有画布跟着变。
     */
    fun handwriting(
        showToolbar: Boolean = true,
        areaWeight: Float = HANDWRITING_AREA_WEIGHT,
        languageLabel: String? = null,
        languageCode: String = "",
        editRow: EditRowLayout = EditRow.default(EditRowPreset.NINE),
        tools: List<String> = ToolBarShortcuts.defaults,
        toolbarAppIcon: Boolean = true,
    ): KeyboardSpec {
        fun pad(): KeySpec = KeySpec(
            KeyAction.HANDWRITING,
            "",
            weight = HANDWRITING_UNIT - HANDWRITING_SIDE_WEIGHT,
        )
        fun side(spec: KeySpec): KeySpec = spec.copy(weight = HANDWRITING_SIDE_WEIGHT)
        // 画布的三行按固定比例分高度，比例乘 areaWeight / 3 之后总和仍是 areaWeight
        val scale = areaWeight.coerceAtLeast(MIN_HANDWRITING_AREA_WEIGHT) / HANDWRITING_AREA_WEIGHT
        val rows = listOfNotNull(
            if (showToolbar) toolRow(tools, toolbarAppIcon) else null,
            listOf(pad(), side(KeySpec(KeyAction.BACKSPACE, "⌫", icon = KeyIcon.BACKSPACE))),
            listOf(pad(), side(KeySpec(KeyAction.QUICK_PUNCT, ""))),
            listOf(pad(), side(KeySpec(KeyAction.QUICK_PUNCT, ""))),
            editRowKeys(
                editRow.filling(HANDWRITING_UNIT),
                chinese = true,
                japanese = false,
                englishWordMode = false,
                languageLabel = languageLabel,
                languageCode = languageCode,
                swipe = QuickPunctuation.Swipe.UP,
            ),
        )
        return KeyboardSpec(
            rows = rows,
            rowWeights = listOfNotNull(
                if (showToolbar) 0.55f else null,
                HANDWRITING_TOP_ROW_WEIGHT * scale,
                HANDWRITING_MIDDLE_ROW_WEIGHT * scale,
                HANDWRITING_BOTTOM_ROW_WEIGHT * scale,
                1f,
            ),
            rowFixedDp = listOfNotNull(
                if (showToolbar) 0f else null,
                0f,
                0f,
                0f,
                HANDWRITING_EDIT_ROW_DP,
            ),
            rowSplits = List(rows.size) { false },
            unitWidth = HANDWRITING_UNIT,
        )
    }

    /**
     * 精简两行语音键盘：左侧放 123 / 符号 / 逗号 / 句号，中间跨两行放语音键占位区，
     * 右侧放退格与回车。只占两行内容高度。
     */
    fun voice(
        showToolbar: Boolean = true,
        tools: List<String> = ToolBarShortcuts.defaults,
        toolbarAppIcon: Boolean = true,
    ): KeyboardSpec {
        val sideColWeight = 1.3f
        val centerWeight = 4.8f
        val rightWeight = 2.6f
        fun voicePad(): KeySpec = KeySpec(
            KeyAction.VOICE_PAD,
            "按住说话",
            weight = centerWeight,
            icon = KeyIcon.MIC,
        )
        val rows = listOfNotNull(
            if (showToolbar) toolRow(tools, toolbarAppIcon) else null,
            listOf(
                KeySpec(KeyAction.NUMPAD, "123", weight = sideColWeight),
                KeySpec(KeyAction.SYMBOLS, "符", weight = sideColWeight),
                voicePad(),
                KeySpec(KeyAction.BACKSPACE, "⌫", weight = rightWeight, icon = KeyIcon.BACKSPACE),
            ),
            listOf(
                KeySpec(KeyAction.COMMA, "，", "，", weight = sideColWeight),
                KeySpec(KeyAction.PERIOD, "。", "。", weight = sideColWeight),
                voicePad(),
                KeySpec(KeyAction.SEND, "回车", weight = rightWeight, icon = KeyIcon.RETURN),
            ),
        )
        return KeyboardSpec(
            rows = rows,
            rowWeights = listOfNotNull(
                if (showToolbar) 0.55f else null,
                1f,
                1f,
            ),
            rowSplits = List(rows.size) { false },
            unitWidth = 10f,
        )
    }

    /** 标点页。 */
    fun punctuation(
        tools: List<String> = ToolBarShortcuts.defaults,
        toolbarAppIcon: Boolean = true,
    ): KeyboardSpec = KeyboardSpec(
        rows = listOf(
            toolRow(tools, toolbarAppIcon),
            listOf(
                KeySpec(KeyAction.SYMBOLS, "常用", weight = 1.4f),
                KeySpec(KeyAction.TEXT, "\\", "\\"),
                KeySpec(KeyAction.TEXT, "¿", "¿"),
                KeySpec(KeyAction.TEXT, "$", "$"),
                KeySpec(KeyAction.TEXT, "=", "="),
            ),
            listOf(
                KeySpec(KeyAction.TEXT, "中文", "，", weight = 1.4f),
                KeySpec(KeyAction.TEXT, ">", ">"),
                KeySpec(KeyAction.TEXT, "<", "<"),
                KeySpec(KeyAction.TEXT, "©", "©"),
                KeySpec(KeyAction.TEXT, "(", "("),
            ),
            listOf(
                KeySpec(KeyAction.TEXT, "英文", ",", weight = 1.4f),
                KeySpec(KeyAction.TEXT, "[", "["),
                KeySpec(KeyAction.TEXT, "]", "]"),
                KeySpec(KeyAction.TEXT, ".", "."),
                KeySpec(KeyAction.TEXT, "`", "`"),
            ),
            listOf(
                KeySpec(KeyAction.TEXT, "网络", "@", weight = 1.4f),
                KeySpec(KeyAction.TEXT, "+", "+"),
                KeySpec(KeyAction.TEXT, "|", "|"),
                KeySpec(KeyAction.TEXT, "【", "【"),
                KeySpec(KeyAction.TEXT, "&", "&"),
            ),
            listOf(
                KeySpec(KeyAction.SYMBOLS, "返回", weight = 1.2f),
                KeySpec(KeyAction.SPACE, "空格", " ", weight = 2.4f),
                KeySpec(KeyAction.SEND, "回车", weight = 1.2f, icon = KeyIcon.RETURN),
            ),
        ),
        rowWeights = listOf(0.55f, 1f, 1f, 1f, 1f, 0.9f),
        rowSplits = listOf(false, false, false, false, false, false),
        unitWidth = 4.6f,
    )

    /** 数字与符号页。 */
    fun symbols(
        chinese: Boolean = true,
        languageLabel: String? = null,
        languageCode: String = "",
        tools: List<String> = ToolBarShortcuts.defaults,
        toolbarAppIcon: Boolean = true,
    ): KeyboardSpec = KeyboardSpec(
        rows = listOf(
            toolRow(tools, toolbarAppIcon),
            listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0").map { KeySpec(KeyAction.TEXT, it, it) },
            listOf("@", "#", "$", "%", "&", "-", "+", "(", ")", "/").map { KeySpec(KeyAction.TEXT, it, it) },
            listOf("*", "\"", "'", ":", ";", "!", "?", "=").map { KeySpec(KeyAction.TEXT, it, it) },
            listOf(
                KeySpec(
                    KeyAction.LANGUAGE,
                    languageLabel ?: if (chinese) "中" else "EN",
                    weight = 1.4f,
                    badgeIcon = KeyIcon.LANGUAGE,
                    languageCode = languageCode,
                ),
                KeySpec(KeyAction.SYMBOLS, "ABC", weight = 1.4f),
                KeySpec(KeyAction.SPACE, "空格", " ", weight = 3f),
                KeySpec(KeyAction.BACKSPACE, "⌫", weight = 1.4f, icon = KeyIcon.BACKSPACE),
                KeySpec(KeyAction.SEND, "回车", weight = 1.6f, icon = KeyIcon.RETURN),
            ),
        ),
        rowWeights = listOf(0.55f, 1f, 1f, 1f, 1f),
        rowSplits = listOf(false, true, true, true, true),
    )
}
