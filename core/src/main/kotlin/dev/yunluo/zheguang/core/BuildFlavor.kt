// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/** 包的版本形态：正式版还是构建版。诊断记录与导出日志入口只给构建版，正式版一点数据都不收。 */
object BuildFlavor {

    /** 版本名里构建版带的后缀前缀。 */
    const val DEV_SUFFIX = "-dev."

    /**
     * 是不是构建版：本机调试包，或者版本名带 `-dev.` 的构建版。
     *
     * @param debuggable 包本身是不是可调试（debug 装出来的）
     * @param versionName 装着的版本名
     */
    fun isDev(debuggable: Boolean, versionName: String): Boolean =
        debuggable || versionName.contains(DEV_SUFFIX)
}
