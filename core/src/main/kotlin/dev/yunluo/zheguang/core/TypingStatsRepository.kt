// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.File
import java.io.IOException

/** 每日输入统计的文件存储，一天一个文件。 */
class TypingStatsRepository(private val root: File) {

    /** 读取某一天的统计，没有记录时返回空统计。 */
    fun read(date: String): TypingStats {
        val file = fileOf(date)
        if (!file.isFile) return TypingStats(date = date)
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return TypingStats(date = date)
        return parse(date, text)
    }

    /** 把一份增量累加进它自己那天；若传入 [device]，会把增量（以及该天尚未归属设备的本地存量）记到该设备名下。 */
    fun merge(delta: TypingStats, device: String = "", deviceId: String = "") {
        if (delta.isEmpty || delta.date.isEmpty()) return
        locked {
            val cleanDevice = sanitizeDeviceName(device)
            val cleanId = sanitizeDeviceId(deviceId)
            val taggedDelta = if (cleanDevice.isNotEmpty()) delta.withDevice(cleanDevice, cleanId) else delta
            val current = read(delta.date)
            val taggedCurrent = if (cleanDevice.isNotEmpty() && current.devices.isEmpty()) {
                current.withDevice(cleanDevice, cleanId)
            } else {
                current
            }
            val merged = taggedCurrent.plus(taggedDelta).trimmed()
            writeAtomically(fileOf(delta.date), format(merged))
        }
    }

    private fun anyOtherDeviceIdHasName(allDates: List<String>, name: String, excludedId: String): Boolean {
        if (name.isEmpty() || excludedId.isEmpty()) return false
        for (date in allDates) {
            val stats = read(date)
            for ((k, v) in stats.devices) {
                val rowId = sanitizeDeviceId(v.deviceId).ifEmpty { sanitizeDeviceId(k.deviceId) }
                if (k.name == name && rowId.isNotEmpty() && rowId != excludedId) {
                    return true
                }
            }
        }
        return false
    }

    /**
     * 设备改名后，把本地历史统计文件里本设备（按 [deviceId] 精确匹配；仅当无同名其它设备 ID 时附带迁移旧无 ID 记录）
     * 的数据迁移并合并到新设备名 [newName] 下，避免误改同名其它设备。
     */
    fun renameDevice(oldName: String, newName: String, deviceId: String = ""): Unit = locked {
        val from = sanitizeDeviceName(oldName)
        val to = sanitizeDeviceName(newName)
        val cleanId = sanitizeDeviceId(deviceId)
        if (to.isEmpty() || (from.isEmpty() && cleanId.isEmpty()) || (from == to && cleanId.isEmpty())) return@locked
        val allDates = dates()
        val otherIdSharesOldName = anyOtherDeviceIdHasName(allDates, from, cleanId)
        for (date in allDates) {
            val stats = read(date)
            if (stats.devices.isEmpty()) continue
            var touched = false
            val nextDevices = LinkedHashMap<DeviceKey, DeviceTypingStats>(stats.devices.size)
            for ((k, v) in stats.devices) {
                val rowName = sanitizeDeviceName(k.name)
                val rowId = sanitizeDeviceId(v.deviceId).ifEmpty { sanitizeDeviceId(k.deviceId) }
                val shouldRename = if (cleanId.isNotEmpty()) {
                    if (rowId.isNotEmpty()) {
                        rowId == cleanId
                    } else {
                        from.isNotEmpty() && rowName == from && !otherIdSharesOldName
                    }
                } else {
                    rowId.isEmpty() && from.isNotEmpty() && rowName == from
                }
                val nextName = if (shouldRename) to else rowName
                val nextId = if (shouldRename && cleanId.isNotEmpty()) cleanId else rowId
                if (shouldRename && (rowName != nextName || rowId != nextId)) {
                    touched = true
                }
                val stamped = v.copy(deviceId = nextId)
                if (nextName.isNotEmpty() && !stamped.isEmpty) {
                    val nextKey = DeviceKey(nextName, nextId)
                    nextDevices[nextKey] = nextDevices[nextKey]?.plus(stamped) ?: stamped
                }
            }
            if (!touched) continue
            writeAtomically(fileOf(date), format(stats.copy(devices = normalizeDeviceMap(nextDevices, preferLaterName = true)).trimmed()))
        }
    }

    /**
     * 同步前确保本地所有归属本机稳定 [deviceId] 的历史记录都使用最新设备名 [deviceName]，
     * 绝不修改其它 deviceId 或无 deviceId 的记录。
     */
    fun syncOwnDeviceName(deviceId: String, deviceName: String): Boolean = locked {
        val cleanId = sanitizeDeviceId(deviceId)
        val cleanName = sanitizeDeviceName(deviceName)
        if (cleanId.isEmpty() || cleanName.isEmpty()) return@locked false
        var anyModified = false
        for (date in dates()) {
            val stats = read(date)
            if (stats.devices.isEmpty()) continue
            var touched = false
            val nextDevices = LinkedHashMap<DeviceKey, DeviceTypingStats>(stats.devices.size)
            for ((k, v) in stats.devices) {
                val rowName = sanitizeDeviceName(k.name)
                val rowId = sanitizeDeviceId(v.deviceId).ifEmpty { sanitizeDeviceId(k.deviceId) }
                val nextName = if (rowId == cleanId) {
                    if (rowName != cleanName) touched = true
                    cleanName
                } else {
                    rowName
                }
                val stamped = v.copy(deviceId = rowId)
                if (nextName.isNotEmpty() && !stamped.isEmpty) {
                    val nextKey = DeviceKey(nextName, rowId)
                    nextDevices[nextKey] = nextDevices[nextKey]?.plus(stamped) ?: stamped
                }
            }
            if (!touched) continue
            anyModified = true
            writeAtomically(fileOf(date), format(stats.copy(devices = normalizeDeviceMap(nextDevices, preferLaterName = true)).trimmed()))
        }
        anyModified
    }

    /**
     * 从本地历史统计中删除指定设备的分设备统计记录；保留天级总量与输入等级。
     *
     * 传入非空 [deviceId] 时仅删除该 ID 的记录（若无其它设备 ID 共用同名，同时清理已归并到它的旧无 ID 记录），
     * 绝不会连带删除同名但不同 [deviceId] 的其它设备；传入空 [deviceId] 时仅删除无 ID 且同名的旧记录。
     */
    fun deleteDevice(deviceName: String, deviceId: String = ""): Boolean = locked {
        val targetName = sanitizeDeviceName(deviceName)
        val targetId = sanitizeDeviceId(deviceId)
        if (targetName.isEmpty() && targetId.isEmpty()) return@locked false
        val allDates = dates()
        val otherIdSharesTargetName = anyOtherDeviceIdHasName(allDates, targetName, targetId)
        var anyModified = false
        for (date in allDates) {
            val stats = read(date)
            if (stats.devices.isEmpty()) continue
            val nextDevices = LinkedHashMap<DeviceKey, DeviceTypingStats>(stats.devices.size)
            var removedHere = false
            for ((k, v) in stats.devices) {
                val rowName = sanitizeDeviceName(k.name)
                val rowId = sanitizeDeviceId(v.deviceId).ifEmpty { sanitizeDeviceId(k.deviceId) }
                val shouldDelete = if (targetId.isNotEmpty()) {
                    if (rowId.isNotEmpty()) {
                        rowId == targetId
                    } else {
                        targetName.isNotEmpty() && rowName == targetName && !otherIdSharesTargetName
                    }
                } else {
                    rowId.isEmpty() && targetName.isNotEmpty() && rowName == targetName
                }
                if (shouldDelete) {
                    removedHere = true
                } else {
                    val kept = v.copy(deviceId = rowId)
                    if (rowName.isNotEmpty() && !kept.isEmpty) {
                        val key = DeviceKey(rowName, rowId)
                        nextDevices[key] = nextDevices[key]?.plus(kept) ?: kept
                    }
                }
            }
            if (!removedHere) continue
            anyModified = true
            writeAtomically(fileOf(date), format(stats.copy(devices = nextDevices).trimmed()))
        }
        anyModified
    }

    /** 汇总本地全部历史里的按设备统计。 */
    fun summarizeDevices(
        selectedDate: String,
        todayDate: String = selectedDate,
        currentDeviceId: String = "",
        currentDeviceName: String = "",
    ): List<DeviceStatsSummary> = TypingStats.summarizeDevices(
        readAll(),
        selectedDate = selectedDate,
        todayDate = todayDate,
        currentDeviceId = currentDeviceId,
        currentDeviceName = currentDeviceName,
    )

    /**
     * 在进程级写锁里执行 [block]。
     *
     * 输入法的 [merge] 是「读当天文件 → 加增量 → 写回」，同步的 [applyMonth] 是整月覆盖，
     * 两边各拿各的仓库实例写同一批文件；不串起来的话，同步刚写下的合并结果会被输入法用旧文件 + 增量盖掉，
     * 而基线已经记成了合并结果，下一轮就把远端那份增量当成「本机删了」永久丢掉。
     */
    fun <T> locked(block: () -> T): T = synchronized(WRITE_LOCK, block)

    /** 所有日期的上屏字数合计，只读每个文件的第一行。 */
    fun totalCommitted(): Int = locked {
        var total = 0
        for (file in root.listFiles().orEmpty()) {
            if (!file.isFile || !file.name.endsWith(".txt")) continue
            val first = runCatching {
                file.bufferedReader(Charsets.UTF_8).use { it.readLine() }
            }.getOrNull() ?: continue
            if (!first.startsWith(COMMITTED_PREFIX)) continue
            total += first.removePrefix(COMMITTED_PREFIX).trim().toIntOrNull() ?: 0
        }
        total
    }

    /** 清空所有统计文件。 */
    fun clear(): Unit = locked {
        root.listFiles()?.forEach { it.delete() }
    }

    /** 有记录的日期，从早到晚。 */
    fun dates(): List<String> =
        root.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".txt") }
            ?.map { it.name.removeSuffix(".txt") }
            ?.filter { DATE_REGEX.matches(it) }
            ?.sorted()
            .orEmpty()

    /** 有记录的月份（yyyy-MM），从早到晚。 */
    fun months(): List<String> =
        dates().map { it.substring(0, 7) }.distinct()

    /** 读取某个月的全部有效统计，按日期升序并规整。 */
    fun readMonth(month: String): List<TypingStats> = locked {
        if (!MONTH_REGEX.matches(month)) return@locked emptyList()
        val prefix = "$month-"
        dates()
            .filter { it.startsWith(prefix) }
            .map { read(it).canonical() }
            .filter { !it.isBlankForSync }
    }

    /** 用远端或合并后的结果覆盖某个月的统计文件（会删掉该月里多出来的旧日期文件）。 */
    fun applyMonth(month: String, days: List<TypingStats>): Unit = locked {
        if (!MONTH_REGEX.matches(month)) return@locked
        val prefix = "$month-"
        val validDays = days
            .filter { it.date.startsWith(prefix) && DATE_REGEX.matches(it.date) && !it.isBlankForSync }
            .map { it.canonical() }
        val keepDates = validDays.mapTo(HashSet()) { it.date }
        for (existingDate in dates()) {
            if (existingDate.startsWith(prefix) && existingDate !in keepDates) {
                fileOf(existingDate).delete()
            }
        }
        for (day in validDays) {
            writeAtomically(fileOf(day.date), format(day))
        }
    }

    /** 读取全部日期的有效统计，按日期升序并规整。 */
    fun readAll(): List<TypingStats> = locked {
        dates().map { read(it).canonical() }.filter { !it.isBlankForSync }
    }

    /** 用完整统计列表覆盖本地全部日期（用于恢复手动备份）。 */
    fun replaceAll(days: List<TypingStats>): Unit = locked {
        val validDays = days
            .filter { DATE_REGEX.matches(it.date) && !it.isBlankForSync }
            .map { it.canonical() }
        val keepDates = validDays.mapTo(HashSet()) { it.date }
        for (existingDate in dates()) {
            if (existingDate !in keepDates) {
                fileOf(existingDate).delete()
            }
        }
        for (day in validDays) {
            writeAtomically(fileOf(day.date), format(day))
        }
    }

    /** 生成各月份输入统计的同步分片清单。 */
    fun syncStatsManifest(): List<SyncStatsManifest> = locked {
        months().mapNotNull { month ->
            val days = readMonth(month)
            if (days.isEmpty()) return@mapNotNull null
            val hash = SyncShards.statsShardHash(days)
            if (hash == SyncShards.EMPTY_HASH) null else SyncStatsManifest(month = month, hash = hash)
        }
    }

    private fun fileOf(date: String): File = File(root, "$date.txt")

    private fun writeAtomically(file: File, text: String) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "${file.name}.tmp")
        try {
            temp.writeText(text, Charsets.UTF_8)
            if (!temp.renameTo(file)) {
                temp.copyTo(file, overwrite = true)
                temp.delete()
            }
        } catch (error: Throwable) {
            temp.delete()
            throw if (error is IOException) error else IOException("写入输入统计失败", error)
        }
    }

    companion object {
        /** 同一进程里所有实例共用的写锁，见 [locked]。 */
        private val WRITE_LOCK = Any()

        /** 日期文件名格式：yyyy-MM-dd。 */
        val DATE_REGEX = Regex("\\d{4}-\\d{2}-\\d{2}")

        /** 月份分片格式：yyyy-MM。 */
        val MONTH_REGEX = Regex("\\d{4}-\\d{2}")

        /** 落盘时上屏字数那一行的前缀。 */
        private const val COMMITTED_PREFIX = "committed\t"

        /** 把文本解析成一天的统计。 */
        fun parse(date: String, text: String): TypingStats {
            var committed = 0
            var keystrokes = 0
            var typingMs = 0L
            var deletes = 0
            var commits = 0
            val keys = LinkedHashMap<String, Int>()
            val words = LinkedHashMap<String, Int>()
            val touches = LinkedHashMap<String, List<TouchPoint>>()
            val typos = LinkedHashMap<KeyPair, Int>()
            val devices = LinkedHashMap<DeviceKey, DeviceTypingStats>()
            for (line in text.lineSequence()) {
                if (line.isBlank()) continue
                val fields = line.split('\t')
                when (fields.firstOrNull()) {
                    "committed" -> committed = fields.getOrNull(1)?.toIntOrNull() ?: committed
                    "keystrokes" -> keystrokes = fields.getOrNull(1)?.toIntOrNull() ?: keystrokes
                    "typingMs" -> typingMs = fields.getOrNull(1)?.toLongOrNull() ?: typingMs
                    "deletes" -> deletes = fields.getOrNull(1)?.toIntOrNull() ?: deletes
                    "commits" -> commits = fields.getOrNull(1)?.toIntOrNull() ?: commits
                    "touch" -> {
                        val name = fields.getOrNull(1).orEmpty()
                        val points = fields.getOrNull(2).orEmpty().split(' ').mapNotNull(::parseTouch)
                        if (name.isNotEmpty() && points.isNotEmpty()) touches[name] = points
                    }

                    "typo" -> {
                        val typed = fields.getOrNull(1).orEmpty()
                        val intended = fields.getOrNull(2).orEmpty()
                        val count = fields.getOrNull(3)?.toIntOrNull() ?: 0
                        if (typed.isNotEmpty() && intended.isNotEmpty() && count > 0) typos[KeyPair(typed, intended)] = count
                    }
                    "key" -> {
                        val name = fields.getOrNull(1).orEmpty()
                        val count = fields.getOrNull(2)?.toIntOrNull() ?: 0
                        if (name.isNotEmpty() && count > 0) keys[name] = count
                    }

                    "word" -> {
                        val word = fields.getOrNull(1).orEmpty()
                        val count = fields.getOrNull(2)?.toIntOrNull() ?: 0
                        if (word.isNotEmpty() && count > 0) words[word] = count
                    }

                    "device" -> {
                        val name = sanitizeDeviceName(fields.getOrNull(1).orEmpty())
                        val devStats = DeviceTypingStats(
                            committed = fields.getOrNull(2)?.toIntOrNull() ?: 0,
                            keystrokes = fields.getOrNull(3)?.toIntOrNull() ?: 0,
                            typingMs = fields.getOrNull(4)?.toLongOrNull() ?: 0L,
                            deletes = fields.getOrNull(5)?.toIntOrNull() ?: 0,
                            commits = fields.getOrNull(6)?.toIntOrNull() ?: 0,
                            deviceId = sanitizeDeviceId(fields.getOrNull(7).orEmpty()),
                        ).canonical()
                        if (name.isNotEmpty() && !devStats.isEmpty) {
                            val key = DeviceKey(name, devStats.deviceId)
                            devices[key] = devices[key]?.plus(devStats) ?: devStats
                        }
                    }
                }
            }
            return TypingStats(date, committed, keystrokes, typingMs, keys, words, deletes, commits, touches, typos, devices)
        }

        private fun parseTouch(text: String): TouchPoint? {
            val comma = text.indexOf(',')
            if (comma <= 0) return null
            val x = text.substring(0, comma).toIntOrNull() ?: return null
            val y = text.substring(comma + 1).toIntOrNull() ?: return null
            if (x !in 0..TouchPoint.SCALE || y !in 0..TouchPoint.SCALE) return null
            return TouchPoint(x, y)
        }

        /** 把一天的统计按确定顺序序列化成磁盘文本。 */
        fun format(stats: TypingStats): String = buildString {
            val canonical = stats.canonical()
            append(COMMITTED_PREFIX).append(canonical.committed).append('\n')
            append("keystrokes\t").append(canonical.keystrokes).append('\n')
            append("typingMs\t").append(canonical.typingMs).append('\n')
            append("deletes\t").append(canonical.deletes).append('\n')
            append("commits\t").append(canonical.commits).append('\n')
            for ((name, count) in canonical.keyCounts) {
                append("key\t").append(name.replace('\t', ' ')).append('\t').append(count).append('\n')
            }
            for ((word, count) in canonical.wordCounts) {
                append("word\t").append(word.replace('\t', ' ')).append('\t').append(count).append('\n')
            }
            for ((name, points) in canonical.touches) {
                if (points.isEmpty()) continue
                append("touch\t").append(name.replace('\t', ' ')).append('\t')
                points.joinTo(this, separator = " ") { "${it.x},${it.y}" }
                append('\n')
            }
            for ((pair, count) in canonical.typos) {
                append("typo\t").append(pair.typed.replace('\t', ' ')).append('\t')
                    .append(pair.intended.replace('\t', ' ')).append('\t').append(count).append('\n')
            }
            for ((device, d) in canonical.devices) {
                val clean = sanitizeDeviceName(device.name)
                if (clean.isEmpty() || d.isEmpty) continue
                append("device\t").append(clean)
                    .append('\t').append(d.committed)
                    .append('\t').append(d.keystrokes)
                    .append('\t').append(d.typingMs)
                    .append('\t').append(d.deletes)
                    .append('\t').append(d.commits)
                val cleanId = sanitizeDeviceId(d.deviceId).ifEmpty { sanitizeDeviceId(device.deviceId) }
                if (cleanId.isNotEmpty()) {
                    append('\t').append(cleanId)
                }
                append('\n')
            }
        }
    }
}
