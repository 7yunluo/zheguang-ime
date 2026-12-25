// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 把模糊音开关拼成 rime 方案的拼写规则与补丁正文。
 *
 * 规则写成 librime 的 `fuzz` 运算符：近音拼写每个音节降权 log 0.5，打准的读法仍排在前面。
 */
object FuzzySchema {

    /** 补丁文件名后缀：写进 user 目录，随包方案本身不动。 */
    const val PATCH_SUFFIX = ".custom.yaml"

    /**
     * 一条开关对应的拼写派生：两个方向都写，声母按开头、韵母按结尾。
     *
     * `z` / `c` / `s` 的反向规则用 `([^h])` 防止把已经带 h 的写法再改一次；
     * `an` / `ang` 排除 `i`、`u` 开头，`ian` / `uan` 各有自己一组。
     */
    fun rulesOf(id: String): List<String> = when (id) {
        "zh_z" -> listOf("derive/^zh/z/", "derive/^z([^h])/zh\$1/")
        "ch_c" -> listOf("derive/^ch/c/", "derive/^c([^h])/ch\$1/")
        "sh_s" -> listOf("derive/^sh/s/", "derive/^s([^h])/sh\$1/")
        "n_l" -> listOf("derive/^n/l/", "derive/^l/n/")
        "f_h" -> listOf("derive/^f/h/", "derive/^h/f/")
        "f_hu" -> listOf(
            "derive/^f(a|an|ang|o)\$/hu\$1/",
            "derive/^hu(a|an|ang|o)\$/f\$1/",
            "derive/^fei\$/hui/",
            "derive/^hui\$/fei/",
            "derive/^fen\$/hun/",
            "derive/^hun\$/fen/",
            "derive/^fu\$/hu/",
            "derive/^hu\$/fu/",
        )
        "r_l" -> listOf("derive/^r/l/", "derive/^l/r/")
        "ang_an" -> listOf("derive/(^|[^iu])ang\$/\$1an/", "derive/(^|[^iu])an\$/\$1ang/")
        "eng_en" -> listOf("derive/eng\$/en/", "derive/en\$/eng/")
        "ing_in" -> listOf("derive/ing\$/in/", "derive/in\$/ing/")
        "iang_ian" -> listOf("derive/iang\$/ian/", "derive/ian\$/iang/")
        "uang_uan" -> listOf("derive/uang\$/uan/", "derive/uan\$/uang/")
        "v_u" -> listOf(
            "derive/^([nl])v(e?)\$/\$1u\$2/",
            "derive/^([nl])u(e?)\$/\$1v\$2/",
        )
        else -> emptyList()
    }

    /**
     * 已开启的开关对应的派生，写成 librime 的 `fuzz` 运算符；按规则表顺序。
     *
     * `fuzz` 与 `derive` 一样两个方向都出字，只是近音拼写每个音节降权 log 0.5，打准的读法仍排前面。
     */
    fun algebraRules(ids: Set<String>): List<String> =
        FuzzyPinyinRules.normalize(ids)
            .flatMap { id -> rulesOf(id) }
            .map { rule -> rule.replaceFirst("derive/", "fuzz/") }

    /** 把一条 `derive/…/…/` 规则拆成匹配与替换两段；别的运算符返回 null。 */
    fun ruleParts(rule: String): Pair<String, String>? {
        val parts = rule.split('/')
        if (parts.size < 3 || parts[1].isEmpty()) return null
        if (parts[0] != "derive" && parts[0] != "fuzz") return null
        return parts[1] to parts[2]
    }

    /** 从方案正文取出 `speller/algebra` 的规则列表。 */
    fun parseAlgebra(schemaText: String): List<String> {
        val rules = mutableListOf<String>()
        var inAlgebra = false
        for (raw in schemaText.lineSequence()) {
            if (!inAlgebra) {
                if (raw.trimEnd() == "  algebra:") inAlgebra = true
                continue
            }
            if (raw.isBlank()) continue
            val indent = raw.length - raw.trimStart().length
            if (indent < 4) break
            val item = raw.trimStart()
            if (item.startsWith("- ")) rules.add(item.removePrefix("- ").trim())
        }
        return rules
    }

    /**
     * 生成方案补丁正文：[rules] 插在原列表开头的 erase 规则之后，随包方案里原有的规则原样保留。
     *
     * 没有规则时返回 null，调用方据此删掉补丁文件。
     */
    fun patch(base: List<String>, rules: List<String>): String? =
        patch(base = base, rules = rules, grammar = null)

    /**
     * 生成统一方案补丁正文：同时支持模糊音（`speller/algebra`）、可选语法模型（`grammar` 段）
     *
     * 两者都未启用时返回 null，调用方据此删掉补丁文件。
     */
    fun patch(
        base: List<String>,
        rules: List<String>,
        grammar: GrammarPatch? = null,
    ): String? {
        val hasFuzzy = rules.isNotEmpty() && base.isNotEmpty()
        if (!hasFuzzy && grammar == null) return null
        return buildString {
            appendLine(
                if (grammar == null) {
                    "# 模糊音补丁：由设置生成，改动后需要重新部署"
                } else {
                    "# 方案补丁：由设置生成，改动后需要重新部署"
                },
            )
            appendLine("patch:")
            if (hasFuzzy) {
                val insertAt = base.indexOfFirst { !it.startsWith("erase/") }.let { if (it < 0) base.size else it }
                val merged = base.toMutableList().apply { addAll(insertAt, rules) }
                appendLine("  speller/algebra:")
                for (rule in merged) appendLine("    - $rule")
            }
            if (grammar != null) {
                appendLine("  grammar/language: ${grammar.language}")
                appendLine("  grammar/collocation_max_length: ${grammar.collocationMaxLength}")
                appendLine("  grammar/collocation_min_length: ${grammar.collocationMinLength}")
                appendLine("  grammar/collocation_penalty: ${grammar.collocationPenalty}")
                appendLine("  grammar/non_collocation_penalty: ${grammar.nonCollocationPenalty}")
                appendLine("  grammar/weak_collocation_penalty: ${grammar.weakCollocationPenalty}")
                appendLine("  grammar/rear_penalty: ${grammar.rearPenalty}")
            }
        }
    }
}
