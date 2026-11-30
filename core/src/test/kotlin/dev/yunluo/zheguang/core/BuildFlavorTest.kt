// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 构建版判定：正式版必须判成 false，否则会带上诊断记录与导出入口。 */
class BuildFlavorTest {

    @Test
    fun 正式版不算构建版() {
        assertFalse(BuildFlavor.isDev(debuggable = false, versionName = "0.14.3"))
        assertFalse(BuildFlavor.isDev(debuggable = false, versionName = "0.15.0"))
        assertFalse(BuildFlavor.isDev(debuggable = false, versionName = ""))
    }

    @Test
    fun 版本名带dev后缀算构建版() {
        assertTrue(BuildFlavor.isDev(debuggable = false, versionName = "0.14.3-dev.101"))
        assertTrue(BuildFlavor.isDev(debuggable = false, versionName = "0.15.0-dev.1"))
    }

    @Test
    fun 调试包装出来的算构建版() {
        assertTrue(BuildFlavor.isDev(debuggable = true, versionName = "0.14.3"))
    }
}
