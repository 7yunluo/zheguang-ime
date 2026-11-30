// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import dev.yunluo.zheguang.core.UserDictRepository
import java.io.File

/** 设置页使用的用户词库目录。 */
internal object UserDictStore {

    /** 用户词库根目录（进程内共享实例，避免设置页、同步与输入法服务各持一份缓存）。 */
    fun repository(context: Context): UserDictRepository =
        UserDictRepository.shared(File(context.filesDir, "userdict"))
}
