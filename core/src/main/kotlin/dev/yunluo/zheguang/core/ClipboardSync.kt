// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** 云端/WebDAV 同步的一条剪贴板文本记录。 */
data class SyncClipboardEntry(
    val text: String,
    val mime: String = "text/plain",
    val time: Long,
    val device: String,
    val deviceName: String = "",
) {
    /** 展示用的设备名称，优先取用户命名的设备名，回落到设备标识。 */
    val displayDevice: String
        get() = deviceName.trim().ifEmpty { device.trim() }
}

/** 已删除记录的墓碑，用来避免删掉的云端条目在其他设备重现。 */
data class SyncClipboardTombstone(
    val keyHash: String,
    val deletedAt: Long,
)

/** 远端剪贴板同步状态：最近条目与删除墓碑。 */
data class SyncClipboardState(
    val entries: List<SyncClipboardEntry> = emptyList(),
    val deleted: List<SyncClipboardTombstone> = emptyList(),
)

/**
 * 跨设备剪贴板同步的纯函数编解码与合并逻辑。
 *
 * 远端只保留最新 [MAX_ENTRIES]（1）条非空纯文本记录作为跨设备跳板，格式为 GZIP 压缩的制表符分隔文本。
 */
object ClipboardSync {

    /** 云端/WebDAV 最多保留的剪贴板条数。 */
    const val MAX_ENTRIES = 1

    /** 最多保留多少条删除墓碑。 */
    const val MAX_TOMBSTONES = 30

    /** 单条剪贴板文本上限，与本地落盘上限对齐。 */
    const val MAX_TEXT_CHARS = 20_000

    /** 墓碑保留时长（7 天）。 */
    const val TOMBSTONE_TTL_MS = 7L * 24 * 3600 * 1000

    /** 解压后的最大字节保护，防止畸形包占满内存。 */
    const val MAX_PAYLOAD_BYTES = 1024 * 1024

    /** WebDAV 上的剪贴板同步文件名。 */
    const val FILE_NAME = "clipboard.zgclip"

    /** 云端服务里的剪贴板对象 id 与槽位。 */
    const val CLOUD_ID = "clipboard"
    const val CLOUD_SLOT = "clipboard"

    private const val HEADER = "ZGC1\t1"
    private const val KIND_ENTRY = "E"
    private const val KIND_DELETED = "D"

    /** 文本内容的稳定哈希，用来做跨设备删除墓碑。 */
    fun keyHash(text: String): String =
        SyncCrypto.sha256Hex(text.toByteArray(Charsets.UTF_8))

    /** 编码成 GZIP 压缩包字节流。 */
    fun encode(state: SyncClipboardState): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { gzip ->
            OutputStreamWriter(gzip, Charsets.UTF_8).use { writer ->
                writer.write(HEADER)
                writer.write("\n")
                for (entry in state.entries) {
                    if (entry.text.isEmpty() || entry.text.length > MAX_TEXT_CHARS) continue
                    writer.write(KIND_ENTRY)
                    writer.write("\t")
                    writer.write(entry.time.toString())
                    writer.write("\t")
                    writer.write(escape(entry.device))
                    writer.write("\t")
                    writer.write(escape(entry.mime.ifBlank { "text/plain" }))
                    writer.write("\t")
                    writer.write(escape(entry.text))
                    if (entry.deviceName.isNotBlank()) {
                        writer.write("\t")
                        writer.write(escape(entry.deviceName.trim()))
                    }
                    writer.write("\n")
                }
                for (tombstone in state.deleted) {
                    if (tombstone.keyHash.isBlank()) continue
                    writer.write(KIND_DELETED)
                    writer.write("\t")
                    writer.write(tombstone.deletedAt.toString())
                    writer.write("\t")
                    writer.write(escape(tombstone.keyHash))
                    writer.write("\n")
                }
            }
        }
        return out.toByteArray()
    }

    /** 从 GZIP 压缩包解码剪贴板同步状态；格式不合法时抛 [IllegalArgumentException]。 */
    fun decode(bytes: ByteArray): SyncClipboardState {
        if (bytes.isEmpty()) throw IllegalArgumentException("剪贴板同步包为空")
        val raw = try {
            GZIPInputStream(ByteArrayInputStream(bytes)).use { gzip ->
                readLimited(gzip, MAX_PAYLOAD_BYTES)
            }
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: Exception) {
            throw IllegalArgumentException("剪贴板同步包损坏", e)
        }
        val lines = InputStreamReader(ByteArrayInputStream(raw), Charsets.UTF_8).readLines()
        val header = lines.firstOrNull() ?: throw IllegalArgumentException("剪贴板同步包缺少文件头")
        if (header != HEADER) throw IllegalArgumentException("剪贴板同步包版本不支持：$header")
        val entries = ArrayList<SyncClipboardEntry>()
        val deleted = ArrayList<SyncClipboardTombstone>()
        for (index in 1 until lines.size) {
            val line = lines[index]
            if (line.isEmpty()) continue
            val parts = line.split('\t')
            when (parts[0]) {
                KIND_ENTRY -> {
                    if (parts.size < 5) continue
                    val time = parts[1].toLongOrNull() ?: continue
                    val device = unescape(parts[2])
                    val mime = unescape(parts[3]).ifBlank { "text/plain" }
                    val text = unescape(parts[4])
                    val deviceName = if (parts.size >= 6) unescape(parts[5]).trim() else ""
                    if (text.isEmpty() || text.length > MAX_TEXT_CHARS || time <= 0L) continue
                    entries.add(SyncClipboardEntry(text = text, mime = mime, time = time, device = device, deviceName = deviceName))
                }
                KIND_DELETED -> {
                    if (parts.size < 3) continue
                    val deletedAt = parts[1].toLongOrNull() ?: continue
                    val hash = unescape(parts[2])
                    if (hash.isNotBlank() && deletedAt > 0L) {
                        deleted.add(SyncClipboardTombstone(keyHash = hash, deletedAt = deletedAt))
                    }
                }
            }
        }
        return SyncClipboardState(entries = entries, deleted = deleted)
    }

    /**
     * 合并本机待推送记录、本机删除墓碑与远端状态，按时间倒序保留最近 [MAX_ENTRIES] 条。
     *
     * 相同文本只保留时间戳最新的一条；若该文本已被删除且复制时间不晚于删除时间，则过滤掉。
     */
    fun merge(
        localEntries: List<SyncClipboardEntry>,
        localDeleted: List<SyncClipboardTombstone>,
        remote: SyncClipboardState?,
        now: Long = System.currentTimeMillis(),
    ): SyncClipboardState {
        val deletedMap = HashMap<String, Long>()
        fun recordDeleted(item: SyncClipboardTombstone) {
            if (item.keyHash.isBlank() || item.deletedAt <= 0L) return
            val previous = deletedMap[item.keyHash]
            if (previous == null || item.deletedAt > previous) {
                deletedMap[item.keyHash] = item.deletedAt
            }
        }
        remote?.deleted?.forEach(::recordDeleted)
        localDeleted.forEach(::recordDeleted)

        val byHash = HashMap<String, SyncClipboardEntry>()
        fun recordEntry(entry: SyncClipboardEntry) {
            if (entry.text.isEmpty() || entry.text.length > MAX_TEXT_CHARS || entry.time <= 0L) return
            val hash = keyHash(entry.text)
            val removedAt = deletedMap[hash]
            if (removedAt != null && entry.time <= removedAt) return
            val existing = byHash[hash]
            if (existing == null || entry.time > existing.time ||
                (entry.time == existing.time && entry.device > existing.device)
            ) {
                byHash[hash] = entry
            }
        }
        remote?.entries?.forEach(::recordEntry)
        localEntries.forEach(::recordEntry)

        val mergedEntries = byHash.values
            .sortedWith(compareByDescending<SyncClipboardEntry> { it.time }.thenBy { keyHash(it.text) })
            .take(MAX_ENTRIES)

        val minKeepAt = now - TOMBSTONE_TTL_MS
        val mergedDeleted = deletedMap.entries
            .asSequence()
            .filter { it.value >= minKeepAt }
            .map { SyncClipboardTombstone(keyHash = it.key, deletedAt = it.value) }
            .sortedWith(compareByDescending<SyncClipboardTombstone> { it.deletedAt }.thenBy { it.keyHash })
            .take(MAX_TOMBSTONES)
            .toList()

        return SyncClipboardState(entries = mergedEntries, deleted = mergedDeleted)
    }

    /** 比较两份同步状态的内容是否一致（忽略顺序差异时先规范化后再比）。 */
    fun sameContent(a: SyncClipboardState?, b: SyncClipboardState): Boolean =
        a != null && a == b

    private fun readLimited(stream: GZIPInputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        var total = 0
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            total += count
            if (total > limit) throw IllegalArgumentException("剪贴板同步包太大")
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    private fun escape(value: String): String = buildString(value.length) {
        for (char in value) {
            when (char) {
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(char)
            }
        }
    }

    private fun unescape(value: String): String = buildString(value.length) {
        var index = 0
        while (index < value.length) {
            val char = value[index]
            if (char == '\\' && index + 1 < value.length) {
                when (val next = value[index + 1]) {
                    'n' -> append('\n')
                    'r' -> append('\r')
                    't' -> append('\t')
                    '\\' -> append('\\')
                    else -> append(next)
                }
                index += 2
            } else {
                append(char)
                index++
            }
        }
    }
}
