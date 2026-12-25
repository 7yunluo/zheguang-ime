// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import dev.yunluo.zheguang.core.FuzzySchema
import dev.yunluo.zheguang.core.GrammarPatch
import java.io.File

/**
 * 统一把模糊音开关、全拼/双拼简拼开关与可选语法模型写进各中文方案的 `<schema>.custom.yaml` 补丁。
 *
 * 补丁放在 user 目录，随包方案保持原样；内容没变就不写，避免白白触发部署。
 */
internal object FuzzySchemaPatch {

    /** 记录上次同步的补丁配置签名（模糊音 + 语法模型 + 全拼/双拼简拼）。 */
    private const val SIGNATURE_FILE = ".schema_patch_sig"

    /** 既支持模糊音与简拼补丁、又支持可选语法模型的方案：26 键全拼与三个双拼。 */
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
     * 按 [ids]、[grammar]、[fullPinyinAbbrev] 与 [doublePinyinAbbrev] 同步补丁，
     * 有任意补丁文件或配置签名变化返回 true。
     */
    fun sync(
        userDir: File,
        sharedDir: File,
        ids: Set<String>,
        grammar: GrammarPatch? = null,
        fullPinyinAbbrev: Boolean = FuzzySchema.DEFAULT_FULL_PINYIN_ABBREV,
        doublePinyinAbbrev: Boolean = FuzzySchema.DEFAULT_DOUBLE_PINYIN_ABBREV,
    ): Boolean {
        var changed = false
        for (schema in FUZZY_SCHEMAS) {
            val abbrev = FuzzySchema.abbrevPatchFor(schema, fullPinyinAbbrev, doublePinyinAbbrev)
            if (write(userDir, sharedDir, schema, ids, grammar, abbrev)) changed = true
        }
        for (schema in GRAMMAR_ONLY_SCHEMAS) {
            if (write(userDir, sharedDir, schema, emptySet(), grammar, FuzzySchema.AbbrevPatch.KEEP)) changed = true
        }
        val signature = FuzzySchema.patchSignature(ids, grammar, fullPinyinAbbrev, doublePinyinAbbrev)
        val sigFile = File(userDir, SIGNATURE_FILE)
        val previousSig = if (sigFile.isFile) runCatching { sigFile.readText() }.getOrNull() else null
        if (previousSig != signature) {
            runCatching { sigFile.writeText(signature) }
            // 仅当之前已有不同签名或实际补丁文件有改动时强制部署，避免旧目录默认配置首次补写签名时白部署
            if (previousSig != null) changed = true
        }
        return changed
    }

    /** 写一个方案的补丁；均未启用且与默认一致时删掉补丁文件。返回是否有文件变化。 */
    private fun write(
        userDir: File,
        sharedDir: File,
        schema: String,
        ids: Set<String>,
        grammar: GrammarPatch?,
        abbrev: FuzzySchema.AbbrevPatch,
    ): Boolean {
        val rules = FuzzySchema.algebraRules(ids)
        val file = File(userDir, schema + FuzzySchema.PATCH_SUFFIX)
        val schemaFile = File(sharedDir, "$schema.schema.yaml")
        val needsAlgebra = rules.isNotEmpty() || abbrev != FuzzySchema.AbbrevPatch.KEEP
        // 读不到原规则（方案结构变了）就不写 algebra 段，避免把方案的拼写规则整段顶掉
        val base = if (needsAlgebra && schemaFile.isFile) {
            FuzzySchema.parseAlgebra(schemaFile.readText())
        } else {
            emptyList()
        }
        val content = FuzzySchema.patch(base, rules, grammar, abbrev)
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
