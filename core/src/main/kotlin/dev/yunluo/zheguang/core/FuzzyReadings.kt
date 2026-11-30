// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 一条拼音读音在模糊音下的近音写法，供九键左栏列出相近读音。
 *
 * 与写进方案的 `fuzz` 规则同一份表：声母各组先换，再对换完的读音套韵母各组，
 * 所以一个音节可以同时换声母和韵母。
 */
object FuzzyReadings {

    /** 每条规则的两条替换：匹配正则与替换串。 */
    private val PATTERNS: Map<String, List<Pair<Regex, String>>> = FuzzyPinyinRules.ALL.associate { rule ->
        rule.id to FuzzySchema.rulesOf(rule.id).mapNotNull { FuzzySchema.ruleParts(it) }
            .map { (pattern, replacement) -> Regex(pattern) to replacement }
    }

    /** [reading] 在 [ids] 这些规则下的近音写法，不含原读音。 */
    fun alternatives(reading: String, ids: Set<String>): Set<String> {
        val active = FuzzyPinyinRules.normalize(ids).mapNotNull { FuzzyPinyinRules.byId(it) }
        if (active.isEmpty() || reading.isEmpty()) return emptySet()
        val starts = buildList {
            add(reading)
            for (rule in active) if (rule.initial) addAll(spellings(reading, rule.id))
        }
        val out = LinkedHashSet(starts)
        for (start in starts) {
            for (rule in active) if (!rule.initial) out.addAll(spellings(start, rule.id))
        }
        out.remove(reading)
        return out
    }

    /**
     * 两条拼写是不是同一个或相近的读音：按音节逐位比，每一位相同或互为近音就算。
     *
     * [separator] 是音节之间的分隔符；两边音节数不一样时判不出来，当作不相近。
     */
    fun spellingsRelated(a: String, b: String, ids: Set<String>, separator: Char = '\''): Boolean {
        if (a == b) return true
        if (a.isEmpty() || b.isEmpty()) return false
        val left = a.split(separator)
        val right = b.split(separator)
        if (left.size != right.size) return false
        return left.indices.all { index ->
            left[index] == right[index] ||
                right[index] in alternatives(left[index], ids) ||
                left[index] in alternatives(right[index], ids)
        }
    }

    /** 一条读音套上某个规则组之后所有变了的写法。 */
    private fun spellings(reading: String, id: String): List<String> =
        PATTERNS[id].orEmpty().mapNotNull { (pattern, replacement) ->
            reading.replaceFirst(pattern, replacement).takeIf { it != reading }
        }
}
