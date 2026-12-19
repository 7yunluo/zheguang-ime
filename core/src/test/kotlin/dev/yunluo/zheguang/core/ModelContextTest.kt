// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ModelContextTest {
    @Test
    fun `支持 0 8 16 32 64 字窗口并在句末标点截断与转简体`() {
        val fixture = File("../eval/fixtures/context_cases.tsv")
        assertTrue(fixture.isFile, "Missing fixture: ${fixture.absolutePath}")
        var checked = 0
        for (line in fixture.readLines(Charsets.UTF_8)) {
            if (line.isBlank() || line.startsWith("#") || line.startsWith("id\t")) continue
            val fields = line.split('\t')
            if (fields.size < 8) continue
            val id = fields[0]
            val editor = fields[1].replace("\\n", "\n")
            val recent = fields[2].replace("\\n", "\n")
            val picked = fields[3].replace("\\n", "\n")
            val isPrivate = fields[4] == "1"
            val noPersonal = fields[5] == "1"
            val maxChars = fields[6].toInt()
            val expected = fields[7]
            val actual = ModelContext.extractForReranker(
                editorContext = editor,
                recentChinese = recent,
                pickedText = picked,
                privateInput = isPrivate,
                noPersonalizedLearning = noPersonal,
                maxChars = maxChars,
            )
            assertEquals(expected, actual, "case=$id")
            checked++
        }
        assertTrue(checked >= 15, "Expected >= 15 context cases, got $checked")
    }

    @Test
    fun `过滤未知字符并保留最大长度上限`() {
        val longCtx = "一二三四五六七八九十".repeat(8)
        val trimmed = ModelContext.extractForReranker(
            editorContext = longCtx,
            recentChinese = null,
            maxChars = 64,
        )
        assertEquals(64, trimmed.length)
        assertEquals(longCtx.takeLast(64), trimmed)

        val filtered = ModelContext.extractForReranker(
            editorContext = "我们要甲乙丙尊重",
            recentChinese = null,
            isKnownChar = { it != '甲' && it != '乙' && it != '丙' },
        )
        assertEquals("我们要尊重", filtered)
    }

    @Test
    fun `extractRawTail 在句末标点截断并保留原始字符`() {
        assertEquals("我們要尊重", ModelContext.extractRawTail("上一句。我們要尊重", maxChars = 64))
        assertEquals("", ModelContext.extractRawTail("结束。", maxChars = 64))
        assertEquals("我想说", ModelContext.extractRawTail("Hello!我想说", maxChars = 64))
    }
}
