// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings.diagnostics

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yunluo.zheguang.core.DiagnosticLog
import java.util.zip.ZipFile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 导出应用日志打出来的压缩包。 */
@RunWith(AndroidJUnit4::class)
class LogExportTest {

    @After
    fun tearDown() {
        DiagnosticLog.clear()
        DiagnosticLog.enabled = false
    }

    @Test
    fun 压缩包里带着报告设置与日志() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        DiagnosticLog.enabled = true
        DiagnosticLog.note("ZgTrace", "key", "测试记录一行")

        val result = LogExport.build(context)
        assertTrue("打包失败：$result", result is LogExportResult.Ok)
        val file = (result as LogExportResult.Ok).file
        assertTrue(file.isFile)
        assertTrue(file.length() > 0)
        val entries = ZipFile(file).use { zip -> zip.entries().toList().map { it.name } }
        listOf("报告.txt", "设置.txt", "诊断记录.txt", "logcat.txt", "部署产物.txt").forEach { name ->
            assertTrue("缺 $name", entries.contains(name))
        }
        val notes = ZipFile(file).use { zip -> zip.getInputStream(zip.getEntry("诊断记录.txt")).readBytes().decodeToString() }
        assertTrue(notes.contains("测试记录一行"))
        val settings = ZipFile(file).use { zip -> zip.getInputStream(zip.getEntry("设置.txt")).readBytes().decodeToString() }
        assertTrue(settings.contains("zheguang_settings"))
        assertFalse("密码不该写进报告", settings.contains("sync_password = "))
        assertFalse("账号与地址不该写进报告", settings.contains("sync_cloud_url = http"))
    }

    @Test
    fun 构建版默认就记录诊断() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue("测试包应当算构建版", Diagnostics.isDevBuild(context))
        DiagnosticLog.enabled = false
        Diagnostics.install(context)
        assertTrue("构建版不需要开关就在记", DiagnosticLog.enabled)
    }

    @Test
    fun 没有诊断记录时写一句说明() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        DiagnosticLog.enabled = false
        DiagnosticLog.clear()

        val file = (LogExport.build(context) as LogExportResult.Ok).file
        val notes = ZipFile(file).use { zip -> zip.getInputStream(zip.getEntry("诊断记录.txt")).readBytes().decodeToString() }
        assertTrue(notes.contains("诊断记录"))
    }
}
