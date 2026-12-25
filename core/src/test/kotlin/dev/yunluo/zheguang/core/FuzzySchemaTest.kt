// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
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

    @Test
    fun abbrevKeysAndDefaultsMatchContract() {
        assertEquals("full_pinyin_abbrev", FuzzySchema.KEY_FULL_PINYIN_ABBREV)
        assertTrue(FuzzySchema.DEFAULT_FULL_PINYIN_ABBREV)
        assertEquals("double_pinyin_abbrev", FuzzySchema.KEY_DOUBLE_PINYIN_ABBREV)
        assertFalse(FuzzySchema.DEFAULT_DOUBLE_PINYIN_ABBREV)
        assertTrue(FuzzySchema.defaultAbbrevFor(doublePinyin = false))
        assertFalse(FuzzySchema.defaultAbbrevFor(doublePinyin = true))
    }

    @Test
    fun fullPinyinAbbrevToggleStripsAndRestoresCleanDefault() {
        val base = listOf(
            "erase/^xx\$/",
            "erase/^n\$/",
            "erase/^m\$/",
            "derive/^([jqxy])u/\$1v/",
            "abbrev/^([a-z]).+\$/\$1/",
            "abbrev/^([zcs]h).+\$/\$1/",
        )
        // 默认开启：不产生补丁（首次安装零重部署）
        assertNull(
            FuzzySchema.patchForSchema(
                schema = "zheguang_pinyin",
                base = base,
                rules = emptyList(),
                fullPinyinAbbrev = true,
                doublePinyinAbbrev = false,
            ),
        )
        // 关闭全拼简拼：从 speller/algebra 中剔除全部 abbrev/ 规则
        val stripped = assertNotNull(
            FuzzySchema.patchForSchema(
                schema = "zheguang_pinyin",
                base = base,
                rules = emptyList(),
                fullPinyinAbbrev = false,
                doublePinyinAbbrev = false,
            ),
        )
        val lines = stripped.trimEnd().lines()
        assertTrue(lines.none { it.trim().startsWith("- abbrev/") }, "关闭全拼简拼后不应残留 abbrev/ 规则: $stripped")
        assertTrue("    - erase/^xx\$/" in lines)
        assertTrue("    - derive/^([jqxy])u/\$1v/" in lines)

        // 同时开启模糊音与关闭全拼简拼：保留 fuzz 规则且不带 abbrev
        val fuzzyAndStripped = assertNotNull(
            FuzzySchema.patchForSchema(
                schema = "zheguang_pinyin",
                base = base,
                rules = listOf("fuzz/^zh/z/"),
                fullPinyinAbbrev = false,
                doublePinyinAbbrev = false,
            ),
        )
        assertTrue("    - fuzz/^zh/z/" in fuzzyAndStripped.lines())
        assertFalse(fuzzyAndStripped.contains("abbrev/"))

        // 重新切回默认开启：恢复为 null（删除补丁）
        assertNull(
            FuzzySchema.patchForSchema(
                schema = "zheguang_pinyin",
                base = base,
                rules = emptyList(),
                fullPinyinAbbrev = true,
                doublePinyinAbbrev = false,
            ),
        )
    }

    @Test
    fun doublePinyinAbbrevToggleInjectsAfterXlitAndRestoresCleanDefault() {
        val base = listOf(
            "erase/^xx\$/",
            "erase/^n\$/",
            "erase/^m\$/",
            "derive/^([jqxy])u\$/\$1v/",
            "xform/^zh/V/",
            "xlit/ABCDEFGHIJKLMNOPQRSTUVWXYZ/abcdefghijklmnopqrstuvwxyz/",
        )
        for (schema in listOf("zheguang_flypy", "zheguang_ziranma", "zheguang_microsoft")) {
            // 默认关闭：不产生补丁（首次安装零重部署）
            assertNull(
                FuzzySchema.patchForSchema(
                    schema = schema,
                    base = base,
                    rules = emptyList(),
                    fullPinyinAbbrev = true,
                    doublePinyinAbbrev = false,
                ),
                schema,
            )
            // 开启双拼简拼：紧跟在 xlit 后追加 - abbrev/^([a-z]).+$/$1/
            val enabled = assertNotNull(
                FuzzySchema.patchForSchema(
                    schema = schema,
                    base = base,
                    rules = emptyList(),
                    fullPinyinAbbrev = true,
                    doublePinyinAbbrev = true,
                ),
                schema,
            )
            val lines = enabled.trimEnd().lines()
            val xlitIdx = lines.indexOf("    - xlit/ABCDEFGHIJKLMNOPQRSTUVWXYZ/abcdefghijklmnopqrstuvwxyz/")
            assertTrue(xlitIdx >= 0, "$schema 缺少 xlit 行: $enabled")
            assertEquals("    - ${FuzzySchema.DOUBLE_PINYIN_ABBREV_RULE}", lines[xlitIdx + 1], schema)

            // 切回关闭：恢复为 null（删除补丁）
            assertNull(
                FuzzySchema.patchForSchema(
                    schema = schema,
                    base = base,
                    rules = emptyList(),
                    fullPinyinAbbrev = true,
                    doublePinyinAbbrev = false,
                ),
                schema,
            )
        }
    }

    @Test
    fun shippedBaseSchemasKeepFullPinyinAbbrevAndOmitDoublePinyinAbbrev() {
        val assetsDir = listOf(
            File("engine-rime/src/main/assets/rime"),
            File("../engine-rime/src/main/assets/rime"),
        ).firstOrNull { it.isDirectory } ?: return

        val pinyinAlgebra = FuzzySchema.parseAlgebra(File(assetsDir, "zheguang_pinyin.schema.yaml").readText())
        assertTrue(pinyinAlgebra.any { it == "abbrev/^([a-z]).+\$/\$1/" })
        assertTrue(pinyinAlgebra.any { it == "abbrev/^([zcs]h).+\$/\$1/" })

        for (schema in listOf("zheguang_flypy", "zheguang_ziranma", "zheguang_microsoft")) {
            val algebra = FuzzySchema.parseAlgebra(File(assetsDir, "$schema.schema.yaml").readText())
            assertTrue(algebra.isNotEmpty(), schema)
            assertTrue(algebra.none { it.startsWith("abbrev/") }, "$schema 基础方案不应硬编码 abbrev/: $algebra")
            assertTrue(algebra.last().startsWith("xlit/"), "$schema 基础方案末尾应为 xlit: ${algebra.last()}")
        }
    }

    @Test
    fun patchSignatureReflectsAbbrevAndFuzzyToggles() {
        val defSig = FuzzySchema.patchSignature(emptySet())
        val fullOffSig = FuzzySchema.patchSignature(emptySet(), fullPinyinAbbrev = false, doublePinyinAbbrev = false)
        val dpOnSig = FuzzySchema.patchSignature(emptySet(), fullPinyinAbbrev = true, doublePinyinAbbrev = true)
        val bothSig = FuzzySchema.patchSignature(emptySet(), fullPinyinAbbrev = false, doublePinyinAbbrev = true)

        assertNotEquals(defSig, fullOffSig)
        assertNotEquals(defSig, dpOnSig)
        assertNotEquals(fullOffSig, dpOnSig)
        assertNotEquals(dpOnSig, bothSig)
        assertEquals(
            FuzzySchema.patchSignature(setOf("zh_z", "eng_en"), fullPinyinAbbrev = true, doublePinyinAbbrev = true),
            FuzzySchema.patchSignature(setOf("eng_en", "zh_z"), fullPinyinAbbrev = true, doublePinyinAbbrev = true),
        )
        assertEquals(
            defSig,
            FuzzySchema.patchSignature(emptySet(), fullPinyinAbbrev = true, doublePinyinAbbrev = false),
        )
    }
}
