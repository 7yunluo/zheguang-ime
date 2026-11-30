// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.desktop

import java.nio.file.Files
import java.nio.file.Path

/** 同步状态：上次同步时间、结果与基线对应的远端。 */
internal class SyncStateStore(private val file: Path) {

    /** 上次同步成功的时间。 */
    var lastAt: Long = 0L
        private set

    /** 上次同步的结果说明。 */
    var lastResult: String = ""
        private set

    /** 基线对应的远端标识；换了目录或账号时基线作废。 */
    var baseTarget: String = ""
        private set

    /** 上次云端自动清单的组合指纹（mergedHash|auto.sha256），用于跳过未变化清单下载。 */
    var lastRemoteHash: String = ""
        private set

    /** 读状态文件；内容按 UTF-8 的 `key=value` 行读，中文结果说明不会乱码。 */
    fun load(): SyncStateStore {
        if (!Files.isRegularFile(file)) return this
        runCatching {
            val values = HashMap<String, String>()
            Files.readAllLines(file, Charsets.UTF_8).forEach { line ->
                val index = line.indexOf('=')
                if (index > 0) values[line.take(index).trim()] = line.substring(index + 1)
            }
            lastAt = values["lastAt"]?.toLongOrNull() ?: 0L
            lastResult = values["lastResult"].orEmpty()
            baseTarget = values["baseTarget"].orEmpty()
            lastRemoteHash = values["lastRemoteHash"].orEmpty()
        }
        return this
    }

    /** 记一次同步结果。 */
    fun record(target: String, at: Long, result: String, remoteHash: String = "") {
        baseTarget = target
        lastAt = at
        lastResult = result
        lastRemoteHash = remoteHash
        save()
    }

    /** 换远端时清空基线信息。 */
    fun reset(target: String) {
        baseTarget = target
        lastAt = 0L
        lastResult = ""
        lastRemoteHash = ""
        save()
    }

    /** 写状态文件。 */
    private fun save() {
        val text = buildString {
            appendLine("lastAt=$lastAt")
            appendLine("lastResult=${lastResult.replace('\n', ' ')}")
            appendLine("baseTarget=$baseTarget")
            appendLine("lastRemoteHash=$lastRemoteHash")
        }
        Paths.writeText(file, text, "rw-------")
    }
}
