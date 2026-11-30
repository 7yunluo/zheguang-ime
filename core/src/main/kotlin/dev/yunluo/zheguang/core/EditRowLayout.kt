// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.util.Locale

/**
 * 编辑区底行上可以自由换位的功能。
 *
 * 合并项（[SYMBOLS_NUMPAD]、[COMMA_PERIOD]）单击走主功能，上滑或下滑走副功能。
 */
enum class EditRowToken(val code: String, val label: String) {
    /** 符页。 */
    SYMBOLS("symbols", "符"),

    /** 数字页。 */
    NUMPAD("numpad", "123"),

    /** 逗号。 */
    COMMA("comma", "，"),

    /** 句号。 */
    PERIOD("period", "。"),

    /** 语言键。 */
    LANGUAGE("language", "语言"),

    /** 单击开数字页，上滑或下滑开符页。 */
    SYMBOLS_NUMPAD("symbols_numpad", "123/符"),

    /** 单击打逗号，上滑或下滑打句号。 */
    COMMA_PERIOD("comma_period", "，/。"),
    ;

    /** 存储值转功能，认不出的返回 null。 */
    companion object {
        fun of(code: String): EditRowToken? = entries.firstOrNull { it.code == code }
    }
}

/**
 * 编辑区底行的形状：几个槽位、空格与回车固定在哪、可换位的功能与出厂宽度。
 *
 * @param code 存储值
 * @param label 设置页展示用
 * @param slots 槽位数
 * @param spaceSlot 空格所在槽位，固定在正中间
 * @param sendSlot 回车键所在槽位，固定在最右
 * @param tokens 可换位的功能，按出厂顺序
 * @param weights 各槽位的出厂宽度权重，左右对称且合计等于 [unit]
 * @param unit 整行的宽度单位数，与键盘布局的 `unitWidth` 一致
 */
enum class EditRowPreset(
    val code: String,
    val label: String,
    val slots: Int,
    val spaceSlot: Int,
    val sendSlot: Int,
    val tokens: List<EditRowToken>,
    val weights: List<Float>,
    val unit: Float,
) {
    /** 26 键：符、123、逗号、空格、句号、语言、回车。 */
    CLASSIC(
        "classic",
        "经典 · 7 键",
        7,
        3,
        6,
        listOf(EditRowToken.SYMBOLS, EditRowToken.NUMPAD, EditRowToken.COMMA, EditRowToken.PERIOD, EditRowToken.LANGUAGE),
        listOf(1.275f, 1.375f, 1f, 2.7f, 1f, 1.375f, 1.275f),
        10f,
    ),

    /** 26 键：123/符、逗号/句号、空格、语言、回车。 */
    COMPACT(
        "compact",
        "合并 · 5 键",
        5,
        2,
        4,
        listOf(EditRowToken.SYMBOLS_NUMPAD, EditRowToken.COMMA_PERIOD, EditRowToken.LANGUAGE),
        listOf(1.8f, 2f, 2.4f, 2f, 1.8f),
        10f,
    ),

    /** 九键：符、123、空格、语言、回车，没有逗号句号。 */
    NINE(
        "nine",
        "九键 · 5 键",
        5,
        2,
        4,
        listOf(EditRowToken.SYMBOLS, EditRowToken.NUMPAD, EditRowToken.LANGUAGE),
        listOf(0.8f, 0.9632f, 1.4736f, 0.9632f, 0.8f),
        5f,
    ),
    ;

    /** 存储值转预设，认不出的返回 null。 */
    companion object {
        fun of(code: String): EditRowPreset? = entries.firstOrNull { it.code == code }
    }
}

/**
 * 编辑区底行的一套排布。
 *
 * @param preset 行的形状
 * @param order 可换位功能，按槽位从左到右排列（不含空格与回车）
 * @param weights 每个槽位的宽度权重，左右对称且合计等于 [EditRowPreset.unit]
 */
data class EditRowLayout(
    val preset: EditRowPreset,
    val order: List<EditRowToken>,
    val weights: List<Float>,
)

/** 编辑区底行的顺序与宽度换算，全是纯函数。 */
object EditRow {

    /** 可换位键最窄占整行的比例。 */
    const val MIN_TOKEN_RATIO = 0.06f

    /** 可换位键最宽占整行的比例。 */
    const val MAX_TOKEN_RATIO = 0.40f

    /** 空格最窄占整行的比例。 */
    const val MIN_SPACE_RATIO = 0.20f

    /** 空格最宽占整行的比例。 */
    const val MAX_SPACE_RATIO = 0.50f

    /** 26 键可选的两套预设。 */
    val QWERTY_PRESETS: List<EditRowPreset> = listOf(EditRowPreset.CLASSIC, EditRowPreset.COMPACT)

    /** 某个键盘布局能选的预设，第一项是它的主预设。 */
    fun presetsOf(kind: KeyboardLayoutKind): List<EditRowPreset> =
        if (kind == KeyboardLayoutKind.NINE) listOf(EditRowPreset.NINE) else QWERTY_PRESETS

    /** 这套预设属于哪个键盘布局。 */
    fun kindOf(preset: EditRowPreset): KeyboardLayoutKind =
        if (preset == EditRowPreset.NINE) KeyboardLayoutKind.NINE else KeyboardLayoutKind.QWERTY

    /** 存的预设在这个布局下用哪一套：不是它的预设就回落主预设。 */
    fun resolvePreset(kind: KeyboardLayoutKind, stored: EditRowPreset): EditRowPreset {
        val presets = presetsOf(kind)
        return if (stored in presets) stored else presets.first()
    }

    /** 出厂排布。 */
    fun default(preset: EditRowPreset): EditRowLayout =
        EditRowLayout(preset, preset.tokens, preset.weights)

    /** 可换位的槽位，从左到右。 */
    fun movableSlots(preset: EditRowPreset): List<Int> =
        (0 until preset.slots).filter { it != preset.spaceSlot && it != preset.sendSlot }

    /** 空格与回车固定，不能换位置。 */
    fun isFixedSlot(preset: EditRowPreset, slot: Int): Boolean =
        slot == preset.spaceSlot || slot == preset.sendSlot

    /** 槽位上的功能，固定槽位返回 null。 */
    fun tokenAt(layout: EditRowLayout, slot: Int): EditRowToken? {
        val index = movableSlots(layout.preset).indexOf(slot)
        return if (index < 0) null else layout.order.getOrNull(index)
    }

    /** 和某个槽位左右对称的那一颗。 */
    fun mirrorSlot(preset: EditRowPreset, slot: Int): Int = preset.slots - 1 - slot

    /** 可以单独调宽的宽度项：一对左右键，或正中那一个空格。 */
    fun widthItems(preset: EditRowPreset): List<List<Int>> {
        val items = ArrayList<List<Int>>(preset.slots / 2 + 1)
        for (slot in 0 until preset.slots) {
            val mirror = mirrorSlot(preset, slot)
            when {
                slot < mirror -> items += listOf(slot, mirror)
                slot == mirror -> items += listOf(slot)
            }
        }
        return items
    }

    /** 某个槽位占整行的比例。 */
    fun ratioOf(layout: EditRowLayout, slot: Int): Float =
        layout.weights.getOrElse(slot) { 0f } / layout.preset.unit

    /** 某个槽位宽度的上下限，单位是整行的比例。 */
    fun ratioRange(preset: EditRowPreset, slot: Int): ClosedFloatingPointRange<Float> =
        if (slot == preset.spaceSlot) {
            MIN_SPACE_RATIO..MAX_SPACE_RATIO
        } else {
            MIN_TOKEN_RATIO..MAX_TOKEN_RATIO
        }

    /** 某个槽位实际能调到多宽：其余各项都压到最窄之后剩下的宽度。 */
    fun maxRatio(preset: EditRowPreset, slot: Int): Float {
        val items = widthItems(preset)
        val index = items.indexOfFirst { slot in it }
        if (index < 0) return MIN_TOKEN_RATIO
        val restMin = items.filterIndexed { item, _ -> item != index }
            .sumOf { item -> ratioRange(preset, item.first()).start.toDouble() * item.size }
        val count = items[index].size
        val feasible = ((1.0 - restMin) / count).toFloat()
        val cap = ratioRange(preset, slot).endInclusive
        return feasible.coerceAtMost(cap)
    }

    /** 滑块能拖的范围。 */
    fun sliderRange(preset: EditRowPreset, slot: Int): ClosedFloatingPointRange<Float> {
        val range = ratioRange(preset, slot)
        return range.start..maxRatio(preset, slot)
    }

    /** 把一对左右键（或空格）调到指定比例，其余按比例分担，对称与整行宽度都保持。 */
    fun withRatio(layout: EditRowLayout, slot: Int, ratio: Float): EditRowLayout {
        val preset = layout.preset
        val items = widthItems(preset)
        val index = items.indexOfFirst { slot in it }
        if (index < 0) return layout
        val range = sliderRange(preset, slot)
        val values = FloatArray(items.size) { layout.weights.getOrElse(items[it][0]) { 1f } }
        values[index] = ratio.coerceIn(range.start, range.endInclusive) * preset.unit
        return layout.copy(weights = expand(preset, items, fit(preset, items, values, index)))
    }

    /** 两个可换位槽位互换功能；有固定槽位或同一个槽位时不动。 */
    fun swap(layout: EditRowLayout, a: Int, b: Int): EditRowLayout {
        val slots = movableSlots(layout.preset)
        val first = slots.indexOf(a)
        val second = slots.indexOf(b)
        if (first < 0 || second < 0 || first == second) return layout
        if (first >= layout.order.size || second >= layout.order.size) return layout
        val order = layout.order.toMutableList()
        val value = order[first]
        order[first] = order[second]
        order[second] = value
        return layout.copy(order = order)
    }

    /** 顺序存成 `comma,numpad,…`。 */
    fun encodeOrder(order: List<EditRowToken>): String = order.joinToString(",") { it.code }

    /** 读回顺序；不是这套预设的那几个功能时回落出厂顺序。 */
    fun decodeOrder(preset: EditRowPreset, raw: String): List<EditRowToken> {
        if (raw.isEmpty()) return preset.tokens
        val tokens = raw.split(",").mapNotNull { EditRowToken.of(it.trim()) }
        if (tokens.size != preset.tokens.size) return preset.tokens
        return if (tokens.toSet() == preset.tokens.toSet()) tokens else preset.tokens
    }

    /** 宽度存成一组数字。 */
    fun encodeWeights(weights: List<Float>): String =
        weights.joinToString(",") { String.format(Locale.US, "%.4f", it) }

    /** 读回宽度；没存过或不合法时用出厂值，读出来一律归一。 */
    fun decodeWeights(preset: EditRowPreset, raw: String): List<Float> {
        val parsed = if (raw.isEmpty()) {
            emptyList()
        } else {
            raw.split(",").mapNotNull { it.trim().toFloatOrNull() }
        }
        return normalize(preset, parsed)
    }

    /** 一套排布整体读回。 */
    fun read(preset: EditRowPreset, orderText: String, weightsText: String): EditRowLayout =
        EditRowLayout(preset, decodeOrder(preset, orderText), decodeWeights(preset, weightsText))

    /** 把一组宽度整成左右对称、夹到范围内、合计等于整行。 */
    fun normalize(preset: EditRowPreset, raw: List<Float>): List<Float> {
        val usable = raw.size == preset.slots && raw.all { it.isFinite() && it > 0f }
        val source = if (usable) raw else preset.weights
        val items = widthItems(preset)
        val values = FloatArray(items.size) { index ->
            val slots = items[index]
            (slots.sumOf { source[it].toDouble() } / slots.size).toFloat()
        }
        return expand(preset, items, fit(preset, items, values, pinned = -1))
    }

    /** 逐项把宽度凑到整行：先按比例缩放，撞到上下限的项钉住再分剩下的。 */
    private fun fit(
        preset: EditRowPreset,
        items: List<List<Int>>,
        values: FloatArray,
        pinned: Int,
    ): FloatArray {
        val unit = preset.unit
        val lows = FloatArray(values.size) { items[it].first().let { slot -> ratioRange(preset, slot).start * unit } }
        val highs = FloatArray(values.size) {
            items[it].first().let { slot -> ratioRange(preset, slot).endInclusive * unit }
        }
        val counts = FloatArray(values.size) { items[it].size.toFloat() }
        val out = FloatArray(values.size) { values[it].coerceIn(lows[it], highs[it]) }
        val locked = BooleanArray(values.size) { it == pinned }
        repeat(8) {
            var lockedTotal = 0.0
            var freeTotal = 0.0
            for (index in out.indices) {
                val contribution = out[index].toDouble() * counts[index]
                if (locked[index]) lockedTotal += contribution else freeTotal += contribution
            }
            if (freeTotal <= 0.0) return out
            val scale = ((unit - lockedTotal) / freeTotal).toFloat()
            var changed = false
            for (index in out.indices) {
                if (locked[index]) continue
                val next = out[index] * scale
                val clamped = next.coerceIn(lows[index], highs[index])
                if (clamped != next) {
                    out[index] = clamped
                    locked[index] = true
                    changed = true
                } else {
                    out[index] = next
                }
            }
            if (!changed) return out
        }
        return out
    }

    /** 把每一项的宽度摊回每个槽位，一对左右键取同一个值。 */
    private fun expand(preset: EditRowPreset, items: List<List<Int>>, values: FloatArray): List<Float> {
        val weights = FloatArray(preset.slots) { 1f }
        items.forEachIndexed { index, slots ->
            slots.forEach { weights[it] = values[index] }
        }
        return weights.toList()
    }
}
