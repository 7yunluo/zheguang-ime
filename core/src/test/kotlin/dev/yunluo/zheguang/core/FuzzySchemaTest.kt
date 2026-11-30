// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FuzzySchemaTest {

    @Test
    fun initialRulesCoverBothDirections() {
        assertEquals(
            listOf("derive/^zh/z/", "derive/^z([^h])/zh\$1/"),
            FuzzySchema.rulesOf("zh_z"),
        )
        assertEquals(listOf("derive/^n/l/", "derive/^l/n/"), FuzzySchema.rulesOf("n_l"))
    }

    @Test
    fun finalRulesCoverBothDirections() {
        assertEquals(
            listOf("derive/(^|[^iu])ang\$/\$1an/", "derive/(^|[^iu])an\$/\$1ang/"),
            FuzzySchema.rulesOf("ang_an"),
        )
        assertEquals(listOf("derive/eng\$/en/", "derive/en\$/eng/"), FuzzySchema.rulesOf("eng_en"))
    }

    @Test
    fun everyRuleIdHasRules() {
        for (rule in FuzzyPinyinRules.ALL) {
            assertTrue(FuzzySchema.rulesOf(rule.id).isNotEmpty(), rule.id)
        }
    }

    @Test
    fun algebraRulesUseFuzzOperatorInTableOrder() {
        val rules = FuzzySchema.algebraRules(setOf("eng_en", "zh_z"))
        assertEquals(
            listOf(
                "fuzz/^zh/z/",
                "fuzz/^z([^h])/zh\$1/",
                "fuzz/eng\$/en/",
                "fuzz/en\$/eng/",
            ),
            rules,
        )
        assertTrue(FuzzySchema.algebraRules(emptySet()).isEmpty())
    }

    @Test
    fun rulePartsSplitPatternAndReplacement() {
        assertEquals("^z([^h])" to "zh\$1", FuzzySchema.ruleParts("derive/^z([^h])/zh\$1/"))
        assertNull(FuzzySchema.ruleParts("erase/^xx\$/"))
    }

    @Test
    fun parseAlgebraReadsItemsAndStopsAtNextSection() {
        val schema = """
            speller:
              alphabet: abc
              algebra:
                - erase/^xx$/
                # 注释不算规则
                - erase/^n$/
                - abbrev/^([a-z]).+$/${'$'}1/
            # 语法模型
            grammar:
              language: zh-hans-t-word
        """.trimIndent()
        assertEquals(
            listOf("erase/^xx$/", "erase/^n$/", "abbrev/^([a-z]).+$/${'$'}1/"),
            FuzzySchema.parseAlgebra(schema),
        )
    }

    @Test
    fun patchKeepsEraseRulesFirstAndBaseOrder() {
        val base = listOf("erase/^xx$/", "erase/^n$/", "abbrev/^([a-z]).+$/${'$'}1/")
        val patch = FuzzySchema.patch(base, listOf("fuzz/^zh/z/")) ?: error("patch null")
        assertEquals(
            listOf(
                "# 模糊音补丁：由设置生成，改动后需要重新部署",
                "patch:",
                "  speller/algebra:",
                "    - erase/^xx$/",
                "    - erase/^n$/",
                "    - fuzz/^zh/z/",
                "    - abbrev/^([a-z]).+$/${'$'}1/",
            ),
            patch.trimEnd().lines(),
        )
        assertNull(FuzzySchema.patch(base, emptyList()))
    }
}
