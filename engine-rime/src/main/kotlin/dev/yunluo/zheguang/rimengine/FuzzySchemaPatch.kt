// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import dev.yunluo.zheguang.core.FuzzySchema
import dev.yunluo.zheguang.core.GrammarPatch
import java.io.File

/**
 * 统一把模糊音开关与可选语法模型写进各中文方案的 `<schema>.custom.yaml` 补丁。
 *
 * 补丁放在 user 目录，随包方案保持原样；内容没变就不写，避免白白触发部署。
 */
internal object FuzzySchemaPatch {

    /** 既支持模糊音又支持可选语法模型的方案：26 键全拼与三个双拼。 */
    private val FUZZY_SCHEMAS = listOf(
        "zheguang_pinyin",
        "zheguang_flypy",
        "zheguang_ziranma",
        "zheguang_microsoft",
    )

    /** 仅支持可选语法模型补丁的中文方案（九键模糊音在应用层读音选择器处理，注音/笔画不写模糊音）。 */
    private val GRAMMAR_ONLY_SCHEMAS = listOf(
        "zheguang_t9",
        "zheguang_zhuyin",
        "zheguang_stroke",
    )

    /**
     * 按 [ids]、[grammar] 与 [contextualSuggestions] 同步补丁，有任意文件变化返回 true。
     */
    fun sync(
        userDir: File,
        sharedDir: File,
        ids: Set<String>,
        grammar: GrammarPatch? = null,
        contextualSuggestions: Boolean = false,
    ): Boolean {
        var changed = false
        for (schema in FUZZY_SCHEMAS) {
            if (write(userDir, sharedDir, schema, ids, grammar, contextualSuggestions)) changed = true
        }
        for (schema in GRAMMAR_ONLY_SCHEMAS) {
            val schemaContextual = contextualSuggestions && schema != "zheguang_stroke"
            if (write(userDir, sharedDir, schema, emptySet(), grammar, schemaContextual)) changed = true
        }
        return changed
    }

    /** 写一个方案的补丁；均未启用时删掉补丁文件。返回是否有文件变化。 */
    private fun write(
        userDir: File,
        sharedDir: File,
        schema: String,
        ids: Set<String>,
        grammar: GrammarPatch?,
        contextualSuggestions: Boolean,
    ): Boolean {
        val rules = FuzzySchema.algebraRules(ids)
        val file = File(userDir, schema + FuzzySchema.PATCH_SUFFIX)
        val schemaFile = File(sharedDir, "$schema.schema.yaml")
        // 读不到原规则（方案结构变了）就不写模糊音段，避免把方案的拼写规则整段顶掉
        val base = if (rules.isNotEmpty() && schemaFile.isFile) {
            FuzzySchema.parseAlgebra(schemaFile.readText())
        } else {
            emptyList()
        }
        val content = FuzzySchema.patch(base, rules, grammar, contextualSuggestions)
        if (content == null) {
            if (file.isFile && file.delete()) return true
            return false
        }
        if (!file.isFile || file.readText() != content) {
            file.writeText(content)
            return true
        }
        return false
    }
}
