// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RimeUserDbExportTest {

    @Test
    fun `导出成 userdb 备份文本`() {
        val text = RimeUserDbExport.build(
            listOf(UserWordEntry("阿里云", "a li yun", 130)),
            timestampSeconds = 1_700_000_000,
        )
        assertTrue(text.startsWith("# Rime user dictionary\n"))
        assertTrue(text.contains("\n#@/db_name zheguang_user.userdb\n#@/db_type userdb\n"))
        assertTrue(text.contains("aliyun\t阿里云\tc=130 d=1.0 t=1700000000\n"))
    }

    @Test
    fun `导出的文本能被 userdb 导入读回来`() {
        val entries = listOf(
            UserWordEntry("阿里云", "a li yun", 130),
            UserWordEntry("内卷", "nei juan", 9),
        )
        val restored = RimeUserDb.parseText(RimeUserDbExport.build(entries, timestampSeconds = 1))
        assertEquals(setOf("阿里云" to 130, "内卷" to 9), restored.map { it.word to it.count }.toSet())
    }
}
