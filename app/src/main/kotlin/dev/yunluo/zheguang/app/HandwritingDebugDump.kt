// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.content.Context
import dev.yunluo.zheguang.core.InkStroke
import java.io.File

/**
 * 手写调试用的笔迹落盘：debug 包才写，用来把真机上的笔迹拿出来离线复算。
 *
 * 文件在 `filesDir/handwriting-debug.tsv`，每次识别追加一段：
 * `#IN <笔数>` 然后每行 `x<TAB>y<TAB>时间<TAB>笔序号`，再一行 `#OUT 候选…`。
 */
internal object HandwritingDebugDump {

    private const val FILE = "handwriting-debug.tsv"
    private const val MAX_BYTES = 256 * 1024

    fun dump(context: Context, strokes: List<InkStroke>, candidates: List<String>) {
        if (!BuildConfig.TRACE) return
        runCatching {
            val file = File(context.filesDir, FILE)
            if (file.length() > MAX_BYTES) file.delete()
            file.appendText(buildString {
                append("#IN ").append(strokes.size).append('\n')
                strokes.forEachIndexed { index, stroke ->
                    for (point in stroke.points) {
                        append(point.x).append('\t')
                            .append(point.y).append('\t')
                            .append(point.timeMs).append('\t')
                            .append(index).append('\n')
                    }
                }
                append("#OUT ").append(candidates.joinToString(" ")).append('\n')
            })
        }
    }

    /** 清空调试文件，交给 [dump] 重新累积。 */
    fun clear(context: Context) {
        runCatching { File(context.filesDir, FILE).delete() }
    }
}
