// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RimeDictExportTest {

    @Test
    fun `导出成 rime 词库带 YAML 头与紧凑拼音`() {
        val text = RimeDictExport.build(
            listOf(
                UserWordEntry("晢珖输入法", "zhe guang shu ru fa", 12),
                UserWordEntry("阿里云", "a li yun", 130),
            ),
        )
        assertTrue(text.startsWith("# Rime dictionary\n---\n"))
        assertTrue(text.contains("\nname: zheguang_user\n"))
        assertTrue(text.contains("\ncolumns:\n  - text\n  - code\n  - weight\n...\n"))
        assertTrue(text.contains("晢珖输入法\tzheguangshurufa\t12\n"))
        assertTrue(text.contains("阿里云\taliyun\t130\n"))
    }

    @Test
    fun `正文同一词只留一条`() {
        val text = RimeDictExport.build(
            listOf(
                UserWordEntry("阿里云", "a li yun", 130),
                UserWordEntry("阿里云", "a li yun", 9),
            ),
        )
        assertEquals(1, text.lines().count { it.startsWith("阿里云\t") })
        assertTrue(text.contains("阿里云\taliyun\t130\n"))
    }
}
