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

    /** 全拼简拼设置键名与默认值（默认开启）。 */
    const val KEY_FULL_PINYIN_ABBREV = "full_pinyin_abbrev"
    const val DEFAULT_FULL_PINYIN_ABBREV = true

    /** 双拼简拼设置键名与默认值（默认关闭）。 */
    const val KEY_DOUBLE_PINYIN_ABBREV = "double_pinyin_abbrev"
    const val DEFAULT_DOUBLE_PINYIN_ABBREV = false

    /** 双拼单键简拼规则：插在双拼 `xlit` 之后，按双拼首键（含 zh→v / ch→i / sh→u）取单键简拼。 */
    const val DOUBLE_PINYIN_ABBREV_RULE = "abbrev/^([a-z]).+$/\$1/"

    /** 方案简拼补丁方式：保持随包方案默认、关闭（剔除 `abbrev/`）、或追加双拼单键简拼。 */
    enum class AbbrevPatch {
        /** 与随包方案默认一致，不改动 `abbrev/` 规则。 */
        KEEP,

        /** 剔除 `speller/algebra` 中的全部 `abbrev/` 规则（用于关闭全拼简拼）。 */
        STRIP,

        /** 在 `xlit/` 规则之后追加双拼单键简拼规则（用于开启双拼简拼）。 */
        APPEND_DOUBLE_PINYIN,
    }

    /** 按是否为双拼返回对应的默认简拼开关状态（全拼默认开启、双拼默认关闭）。 */
    fun defaultAbbrevFor(doublePinyin: Boolean): Boolean =
        if (doublePinyin) DEFAULT_DOUBLE_PINYIN_ABBREV else DEFAULT_FULL_PINYIN_ABBREV

    /** 判定某个方案在当前开关下需要哪种简拼补丁动作。 */
    fun abbrevPatchFor(
        schema: String,
        fullPinyinAbbrev: Boolean = DEFAULT_FULL_PINYIN_ABBREV,
        doublePinyinAbbrev: Boolean = DEFAULT_DOUBLE_PINYIN_ABBREV,
    ): AbbrevPatch = when (schema) {
        "zheguang_pinyin" -> if (fullPinyinAbbrev) AbbrevPatch.KEEP else AbbrevPatch.STRIP
        "zheguang_flypy", "zheguang_ziranma", "zheguang_microsoft" ->
            if (doublePinyinAbbrev) AbbrevPatch.APPEND_DOUBLE_PINYIN else AbbrevPatch.KEEP
        else -> AbbrevPatch.KEEP
    }

    /** 计算方案补丁签名：包含模糊音、可选语法模型及全拼/双拼简拼状态，用于判断是否需要重新部署。 */
    fun patchSignature(
        ids: Set<String>,
        grammar: GrammarPatch? = null,
        fullPinyinAbbrev: Boolean = DEFAULT_FULL_PINYIN_ABBREV,
        doublePinyinAbbrev: Boolean = DEFAULT_DOUBLE_PINYIN_ABBREV,
    ): String {
        val normalizedFuzzy = FuzzyPinyinRules.normalize(ids).joinToString(",")
        val grammarSig = grammar?.let {
            "${it.language}:${it.collocationMaxLength}:${it.collocationMinLength}:" +
                "${it.collocationPenalty}:${it.nonCollocationPenalty}:" +
                "${it.weakCollocationPenalty}:${it.rearPenalty}"
        }.orEmpty()
        return "v1|fuzzy=$normalizedFuzzy|grammar=$grammarSig|" +
            "full_abbrev=${if (fullPinyinAbbrev) 1 else 0}|" +
            "double_abbrev=${if (doublePinyinAbbrev) 1 else 0}"
    }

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
        patch(base = base, rules = rules, grammar = null, abbrev = AbbrevPatch.KEEP)

    /**
     * 按方案名与全拼/双拼简拼开关生成统一方案补丁正文。
     *
     * 当模糊音、简拼与语法模型均与随包方案默认一致时返回 null，调用方据此删掉补丁文件。
     */
    fun patchForSchema(
        schema: String,
        base: List<String>,
        rules: List<String>,
        grammar: GrammarPatch? = null,
        fullPinyinAbbrev: Boolean = DEFAULT_FULL_PINYIN_ABBREV,
        doublePinyinAbbrev: Boolean = DEFAULT_DOUBLE_PINYIN_ABBREV,
    ): String? = patch(
        base = base,
        rules = rules,
        grammar = grammar,
        abbrev = abbrevPatchFor(schema, fullPinyinAbbrev, doublePinyinAbbrev),
    )

    /**
     * 生成统一方案补丁正文：同时支持模糊音（`speller/algebra`）、简拼开关调整与可选语法模型（`grammar` 段）。
     *
     * 均未改动且与随包默认一致时返回 null，调用方据此删掉补丁文件。
     */
    fun patch(
        base: List<String>,
        rules: List<String>,
        grammar: GrammarPatch? = null,
        abbrev: AbbrevPatch = AbbrevPatch.KEEP,
    ): String? {
        val mergedAlgebra = applyAlgebraPatch(base, rules, abbrev)
        if (mergedAlgebra == null && grammar == null) return null
        return buildString {
            appendLine(
                if (grammar == null && abbrev == AbbrevPatch.KEEP) {
                    "# 模糊音补丁：由设置生成，改动后需要重新部署"
                } else {
                    "# 方案补丁：由设置生成，改动后需要重新部署"
                },
            )
            appendLine("patch:")
            if (mergedAlgebra != null) {
                appendLine("  speller/algebra:")
                for (rule in mergedAlgebra) appendLine("    - $rule")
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

    /** 把模糊音规则与简拼开关应用到原 `speller/algebra`；结果与 [base] 完全一致时返回 null。 */
    internal fun applyAlgebraPatch(
        base: List<String>,
        rules: List<String>,
        abbrev: AbbrevPatch = AbbrevPatch.KEEP,
    ): List<String>? {
        if (base.isEmpty()) return null
        val merged = base.toMutableList()
        if (rules.isNotEmpty()) {
            val insertAt = merged.indexOfFirst { !it.startsWith("erase/") }.let { if (it < 0) merged.size else it }
            merged.addAll(insertAt, rules)
        }
        when (abbrev) {
            AbbrevPatch.KEEP -> Unit
            AbbrevPatch.STRIP -> merged.removeAll { it.startsWith("abbrev/") }
            AbbrevPatch.APPEND_DOUBLE_PINYIN -> {
                if (DOUBLE_PINYIN_ABBREV_RULE !in merged) {
                    val xlitIndex = merged.indexOfLast { it.startsWith("xlit/") }
                    val insertAt = if (xlitIndex >= 0) xlitIndex + 1 else merged.size
                    merged.add(insertAt, DOUBLE_PINYIN_ABBREV_RULE)
                }
            }
        }
        return if (merged == base) null else merged
    }
}
