// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 一条模糊音规则：[from] 与 [to] 互为同音写法，[initial] 为真表示声母，否则是韵母。
 */
data class FuzzyPinyinRule(
    val id: String,
    val from: String,
    val to: String,
    val initial: Boolean,
) {
    /** 设置页里的标题，如「z ↔ zh」：短的写前面，一样长按规则表顺序。 */
    val title: String
        get() = if (to.length < from.length) "$to ↔ $from" else "$from ↔ $to"
}

/**
 * 模糊音规则表，每条可在设置里单独开关。
 *
 * 覆盖常用声母组（`zh/z`、`ch/c`、`sh/s`、`n/l`、`f/h`、`f/hu`、`r/l` 共 7 组）
 * 与韵母组（`an/ang`、`en/eng`、`in/ing`、`ian/iang`、`uan/uang`、`v/u` 共 6 组）。
 */
object FuzzyPinyinRules {

    val ALL: List<FuzzyPinyinRule> = listOf(
        FuzzyPinyinRule("zh_z", "zh", "z", true),
        FuzzyPinyinRule("ch_c", "ch", "c", true),
        FuzzyPinyinRule("sh_s", "sh", "s", true),
        FuzzyPinyinRule("n_l", "n", "l", true),
        FuzzyPinyinRule("f_h", "f", "h", true),
        FuzzyPinyinRule("f_hu", "f", "hu", true),
        FuzzyPinyinRule("r_l", "r", "l", true),
        FuzzyPinyinRule("ang_an", "ang", "an", false),
        FuzzyPinyinRule("eng_en", "eng", "en", false),
        FuzzyPinyinRule("ing_in", "ing", "in", false),
        FuzzyPinyinRule("iang_ian", "iang", "ian", false),
        FuzzyPinyinRule("uang_uan", "uang", "uan", false),
        FuzzyPinyinRule("v_u", "v", "u", false),
    )

    /** 声母规则。 */
    val INITIALS: List<FuzzyPinyinRule> = ALL.filter { it.initial }

    /** 韵母规则。 */
    val FINALS: List<FuzzyPinyinRule> = ALL.filter { !it.initial }

    /** 没存过设置时的默认规则：一组都不勾，跟 CyIME 一样由用户自己挑。 */
    val DEFAULT_IDS: Set<String> = emptySet()

    fun byId(id: String): FuzzyPinyinRule? = ALL.firstOrNull { it.id == id }

    /** 按规则表顺序整理 id 集合，未知 id 丢掉。 */
    fun normalize(ids: Set<String>): Set<String> =
        ALL.filter { it.id in ids }.mapTo(LinkedHashSet()) { it.id }
}
