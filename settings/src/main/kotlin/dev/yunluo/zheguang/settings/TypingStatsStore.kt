// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import dev.yunluo.zheguang.core.TypingStatsRepository
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 设置页读取的输入统计目录，与输入法写入的是同一个。 */
internal object TypingStatsStore {

    fun repository(context: Context): TypingStatsRepository =
        TypingStatsRepository(File(context.filesDir, "typing_stats"))

    /** 今天的日期，格式与输入法落盘时一致。 */
    fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
}
