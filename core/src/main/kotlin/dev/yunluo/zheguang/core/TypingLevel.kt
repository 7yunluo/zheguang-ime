// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 输入等级：累计上屏字数就是经验值，等级越高离下一级越远。
 *
 * @param title 等级名
 */
enum class TypingLevel(val title: String) {
    GLIMMER("拾光"),
    FIRST_STROKE("初笔"),
    FIRST_MARK("落笔"),
    SENTENCE("成句"),
    PARAGRAPH("成段"),
    PASSAGE("成篇"),
    PROSE("行文"),
    BRUSH("挥毫"),
    CLOUD("行云"),
    STREAM("流水"),
    DRAGON("龙蛇"),
    SWIFT("倚马"),
    FLUENT("得心"),
    INSIGHT("触类"),
    UNISON("心手"),
    MASTER("炉火"),
    BLADE("游刃"),
    OBLIVIOUS("相忘"),
    BLOOM("妙笔"),
    TRANSCEND("出神"),
    PEARL("珠玑"),
    GUST("惊风"),
    SPRING("泉涌"),
    ONE_STROKE("一挥"),
    INK_CHAPTER("落墨"),
    FREEHAND("点画"),
    SPIRIT("有神"),
    PAPER_CLOUD("生云"),
    WRIST_WIND("生风"),
    SMOKE("云烟"),
    MOONRIVER("千川"),
    GALAXY("星河"),
    FLOWLIGHT("流光"),
    VENUS("长庚"),
    DAWNSTAR("启明"),
    MOONLIGHT("月华"),
    BRIGHTMOON("皎月"),
    SKYLIGHT("天光"),
    STARDUST("星屑"),
    MILKYWAY("云汉"),
    SILVERRIVER("银河"),
    REFRACT("折光"),
    GLOW("凝晖"),
    CLEARGLOW("清辉"),
    ZHEGUANG("晢珖"),
    SHAPELESS("忘形"),
    SELFLESS("无我"),
    VOID("空明"),
    ALL("万象"),
    ENDLESS("无垠"),
    ;

    /** 等级数字，从 1 开始。 */
    val number: Int
        get() = ordinal + 1

    /** 升到这一级需要的累计字数。 */
    val startChars: Int
        get() = charsFor(number)

    /** 下一级，满级返回 null。 */
    val next: TypingLevel?
        get() = entries.getOrNull(ordinal + 1)

    companion object {
        /** 等级门槛的系数：第 n 级要 (n - 1)² × 这个数颗字。 */
        const val LEVEL_CHARS = 800

        /** 满级。 */
        val highest: TypingLevel
            get() = entries.last()

        /** 升到第 [number] 级需要的累计字数，第一级是 0。 */
        fun charsFor(number: Int): Int {
            if (number <= 1) return 0
            val step = (number - 1).toLong()
            return (step * step * LEVEL_CHARS).toInt()
        }

        /** 累计字数所在的等级与进度。 */
        fun of(chars: Int): TypingLevelProgress {
            val total = chars.coerceAtLeast(0)
            val level = entries.last { total >= it.startChars }
            val next = level.next
                ?: return TypingLevelProgress(level, total, total - level.startChars, 0, 0, null)
            val span = next.startChars - level.startChars
            val into = total - level.startChars
            return TypingLevelProgress(level, total, into, span, span - into, next)
        }
    }
}

/**
 * 输入等级的进度。
 *
 * @param level 当前等级
 * @param chars 累计上屏字数，也是经验值
 * @param intoLevel 这一级已经攒下的经验
 * @param span 这一级升满需要的经验，满级时为 0
 * @param toNext 还差多少字升级，满级时为 0
 * @param next 下一级，满级时为 null
 */
data class TypingLevelProgress(
    val level: TypingLevel,
    val chars: Int,
    val intoLevel: Int,
    val span: Int,
    val toNext: Int,
    val next: TypingLevel?,
) {
    /** 是否为最高等级。 */
    val isMax: Boolean
        get() = next == null

    /** 当前等级内的进度，0..1，满级恒为 1。 */
    val progress: Float
        get() = if (span <= 0) 1f else (intoLevel.toFloat() / span).coerceIn(0f, 1f)
}
