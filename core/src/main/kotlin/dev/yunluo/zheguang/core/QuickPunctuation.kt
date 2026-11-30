// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/** 26 键字母键上滑或下滑弹出的快捷标点。 */
object QuickPunctuation {

    /** 快捷标点的触发方式。 */
    enum class Swipe(val code: String) {
        UP("up"),
        DOWN("down"),
        OFF("off"),
        ;

        companion object {
            /** 按存储值找触发方式，认不出的当上滑。 */
            fun of(code: String?): Swipe = entries.firstOrNull { it.code == code } ?: UP
        }
    }

    /** 可以配置的字母键，按键盘行排列。 */
    val rows: List<String> = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")

    /** 单个键最多几个字符，表情也按一个字符算。 */
    const val MAX_LENGTH = 3

    /** 上滑 / 下滑要靠竖直滑动多远才触发，单位是一个键高。 */
    const val FLICK_RATIO_DEFAULT = 1f

    /** 触发距离的可调范围。 */
    const val FLICK_RATIO_MIN = 0.75f
    const val FLICK_RATIO_MAX = 1.5f

    /** 把存下来的触发距离夹到可调范围，坏值回落出厂值。 */
    fun flickRatio(raw: Float): Float =
        if (raw.isNaN()) FLICK_RATIO_DEFAULT else raw.coerceIn(FLICK_RATIO_MIN, FLICK_RATIO_MAX)

    private val digits = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
    private val homeSymbols = listOf("~", "!", "@", "%", "‘", "“", "”", "’", "?")
    private val bottomSymbols = listOf("(", ")", "-", "_", ":", ";", "/")

    /** 出厂默认值。 */
    val defaults: Map<Char, String> = buildMap {
        rows[0].forEachIndexed { index, key -> put(key, digits[index]) }
        rows[1].forEachIndexed { index, key -> put(key, homeSymbols[index]) }
        rows[2].forEachIndexed { index, key -> put(key, bottomSymbols[index]) }
    }

    /** 可配置的键位集合。 */
    val keys: Set<Char> = defaults.keys

    /** 去掉换行，并按字符截到允许的长度，不会切开表情的代理对。 */
    fun normalize(value: String): String {
        val single = value.replace("\n", "").replace("\r", "")
        if (single.codePointCount(0, single.length) <= MAX_LENGTH) return single
        return single.substring(0, single.offsetByCodePoints(0, MAX_LENGTH))
    }

    /**
     * 解析存储的文本，每行一个 `键=标点`。
     *
     * 未知的键与空值行会被忽略，空标点表示这个键上滑不弹任何东西。
     */
    fun parse(raw: String): Map<Char, String> {
        if (raw.isEmpty()) return emptyMap()
        val values = LinkedHashMap<Char, String>()
        raw.split("\n").forEach { line ->
            val key = line.substringBefore('=').trim()
            if (key.length != 1) return@forEach
            val name = key[0].lowercaseChar()
            if (name !in keys) return@forEach
            values[name] = normalize(line.substringAfter('=', ""))
        }
        return values
    }

    /** 写回存储文本。 */
    fun encode(values: Map<Char, String>): String =
        values.entries
            .filter { it.key in keys }
            .joinToString("\n") { "${it.key}=${normalize(it.value)}" }

    /** 默认值叠加自定义值，得到每个键实际使用的标点。 */
    fun resolve(raw: String): Map<Char, String> = defaults + parse(raw)

    /** 九键左侧快捷标点条的出厂列表。 */
    val nineDefaults: List<String> = listOf("，", "。", "？", "！", "、", "…")

    /** 数字页左侧符号条的出厂列表：数学常用符号。 */
    val numpadDefaults: List<String> = listOf("+", "-", "×", "÷", "=", "%", "(", ")", "≠", "≈", "≤", "≥")

    /** 一条符号条（九键标点条 / 数字页左列）最多几项。 */
    const val STRIP_MAX_ITEMS = 12

    /** 空项在存储文本里的占位，读回时还原成空串。 */
    private const val STRIP_BLANK_SLOT = "␀"

    /** 解析一条符号条，一行一个符号，占位行还原成空项。 */
    fun parseStrip(raw: String): List<String> {
        if (raw.isEmpty()) return emptyList()
        return raw.split("\n")
            .map { normalize(it) }
            .filter { it.isNotEmpty() }
            .take(STRIP_MAX_ITEMS)
            .map { if (it == STRIP_BLANK_SLOT) "" else it }
    }

    /** 写回一条符号条，空项写成占位行，和「没配过」的空串区分开。 */
    fun encodeStrip(values: List<String>): String =
        values.map { normalize(it).ifEmpty { STRIP_BLANK_SLOT } }
            .take(STRIP_MAX_ITEMS)
            .joinToString("\n")

    /** 符号条实际显示的内容，没配过时用 [defaults]。 */
    fun resolveStrip(raw: String, defaults: List<String>): List<String> =
        parseStrip(raw).ifEmpty { defaults }

    /** 九键标点条实际显示的内容，没配过时用出厂列表。 */
    fun resolveNine(raw: String): List<String> = resolveStrip(raw, nineDefaults)

    /** 数字页左列实际显示的内容，没配过时用数学常用符号。 */
    fun resolveNumpad(raw: String): List<String> = resolveStrip(raw, numpadDefaults)

    /** 改符号条的一项，下标越界返回 null。 */
    fun editStripItem(entries: List<String>, index: Int, value: String): List<String>? {
        if (index !in entries.indices) return null
        return entries.toMutableList().also { it[index] = normalize(value) }
    }

    /** 在符号条末尾加一项，空值或已加满返回 null。 */
    fun appendStripItem(entries: List<String>, value: String): List<String>? {
        val mark = normalize(value)
        if (mark.isEmpty() || entries.size >= STRIP_MAX_ITEMS) return null
        return entries + mark
    }

    /** 把符号条第 [from] 项挪到第 [to] 项，下标越界或没动返回 null。 */
    fun moveStripItem(entries: List<String>, from: Int, to: Int): List<String>? {
        if (from !in entries.indices || to !in entries.indices || from == to) return null
        return entries.toMutableList().also { it.add(to, it.removeAt(from)) }
    }

    /** 删掉符号条的一项，只剩一项时返回 null。 */
    fun removeStripItem(entries: List<String>, index: Int): List<String>? {
        if (index !in entries.indices || entries.size <= 1) return null
        return entries.filterIndexed { position, _ -> position != index }
    }
}
