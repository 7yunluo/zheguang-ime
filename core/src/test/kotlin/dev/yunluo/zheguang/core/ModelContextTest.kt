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

    @Test
    fun `保留句内逗号顿号同时支持右侧上下文提取与步进 KV 缓存窗口对齐`() {
        // 句内逗号与顿号不被清空，避免「明天不，去北京」失去语义停顿
        assertEquals(
            "明天不，去北京",
            ModelContext.extractForReranker(editorContext = "上一句。明天不，去北京", recentChinese = null),
        )
        assertEquals(
            "苹果、香蕉和梨",
            ModelContext.extractForReranker(editorContext = "苹果、香蕉和梨", recentChinese = null),
        )
        // 右侧上下文：最多 4 字简体汉字，遇标点或隐私立即截断
        assertEquals("吃饭了", ModelContext.extractRightContext("吃飯了，快走", maxChars = 4))
        assertEquals("天气真好", ModelContext.extractRightContext("天气真好啊今天", maxChars = 4))
        assertEquals("", ModelContext.extractRightContext("，明天去", maxChars = 4))
        assertEquals("", ModelContext.extractRightContext("吃饭了", privateInput = true))

        // 16 字步进 KV-Cache 窗口对齐：未超 64 字原地延伸，超出后一次性淘汰 16 字锚定 48 字
        val base = "甲乙丙丁戊己庚辛壬癸子丑寅卯辰巳午未申酉戌亥春夏秋冬东西南北风花雪月山川湖海天地人和礼义廉耻忠孝节勇日月星辰云雨雷电金木水火土石草木"
        val first = ModelContext.resolveStridedContext(base.substring(0, 64), null, maxCtx = 64, stride = 16)
        assertEquals(48, first.length)
        val next2 = ModelContext.resolveStridedContext(base.substring(0, 66), first, maxCtx = 64, stride = 16)
        assertEquals(50, next2.length)
        assertTrue(next2.startsWith(first), "增量 2 字应复用已有 48 字 KV 前缀")
    }
}
