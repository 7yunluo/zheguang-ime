// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.math.roundToInt

/**
 * 按键落点在键内的相对位置。
 *
 * @param x 从键左缘到右缘，0..[SCALE]
 * @param y 从键上缘到下缘，0..[SCALE]
 */
data class TouchPoint(val x: Int, val y: Int) {
    companion object {
        /** 坐标的满刻度。 */
        const val SCALE = 100

        /** 把 0..1 的相对位置量化成落点。 */
        fun of(fx: Float, fy: Float): TouchPoint = TouchPoint(quantize(fx), quantize(fy))

        private fun quantize(value: Float): Int =
            (value.coerceIn(0f, 1f) * SCALE).roundToInt().coerceIn(0, SCALE)
    }
}

/**
 * 一次改错：按了 [typed]，退格删掉，再按 [intended]。
 */
data class KeyPair(val typed: String, val intended: String) : Comparable<KeyPair> {
    override fun compareTo(other: KeyPair): Int {
        val c = typed.compareTo(other.typed)
        return if (c != 0) c else intended.compareTo(other.intended)
    }
}

/** 一个键所有落点相对键中心的平均偏移，单位是键宽 / 键高的比例。 */
data class TouchOffset(val dx: Float, val dy: Float, val samples: Int)

/** 单日按设备统计的复合键（允许同名但 deviceId 不同的设备共存）。 */
data class DeviceKey(
    val name: String,
    val deviceId: String = "",
) : Comparable<DeviceKey> {
    override fun compareTo(other: DeviceKey): Int {
        val c = name.compareTo(other.name)
        return if (c != 0) c else deviceId.compareTo(other.deviceId)
    }
}

/**
 * 单台设备在一天（或一段时间）内的输入统计。
 *
 * @param committed 上屏字数，不计空白
 * @param keystrokes 按键次数
 * @param typingMs 有效打字时长
 * @param deletes 退格次数
 * @param commits 上屏次数
 */
data class DeviceTypingStats(
    val committed: Int = 0,
    val keystrokes: Int = 0,
    val typingMs: Long = 0L,
    val deletes: Int = 0,
    val commits: Int = 0,
    val deviceId: String = "",
) {
    /** 没有任何有效输入记录。 */
    val isEmpty: Boolean
        get() = committed <= 0 && keystrokes <= 0 && typingMs <= 0L && deletes <= 0 && commits <= 0

    /** 每分钟输入字数，时长太短时记 0。 */
    val charsPerMinute: Int
        get() = if (typingMs < TypingStats.MIN_SPEED_MS || committed <= 0) {
            0
        } else {
            (committed * 60_000.0 / typingMs).roundToInt()
        }

    /** 平均每次上屏的字数，保留一位小数。 */
    val charsPerCommit: Float
        get() = if (commits <= 0) 0f else (committed * 10f / commits).roundToInt() / 10f

    /** 退格占全部按键的比例。 */
    val deleteRatio: Float
        get() = if (keystrokes <= 0) 0f else deletes.toFloat() / keystrokes

    /** 累加两份设备统计。 */
    fun plus(other: DeviceTypingStats): DeviceTypingStats = DeviceTypingStats(
        committed = committed + other.committed,
        keystrokes = keystrokes + other.keystrokes,
        typingMs = typingMs + other.typingMs,
        deletes = deletes + other.deletes,
        commits = commits + other.commits,
        deviceId = sanitizeDeviceId(other.deviceId).ifEmpty { sanitizeDeviceId(deviceId) },
    )

    /** 归一化非负值。 */
    fun canonical(): DeviceTypingStats = DeviceTypingStats(
        committed = committed.coerceAtLeast(0),
        keystrokes = keystrokes.coerceAtLeast(0),
        typingMs = typingMs.coerceAtLeast(0L),
        deletes = deletes.coerceAtLeast(0),
        commits = commits.coerceAtLeast(0),
        deviceId = sanitizeDeviceId(deviceId),
    )
}

/**
 * 单台设备在选定日、近 7 天、近 30 天与全部历史里的统计汇总。
 *
 * @param device 设备名称
 * @param selectedDay 选定日期当天的输入统计
 * @param recent7Days 以选定日为终点的近 7 天统计合计
 * @param recent30Days 以今天为终点的近 30 天统计合计
 * @param total 全部历史统计合计
 * @param activeDays 有输入记录的天数
 * @param lastActiveDate 最近一次有输入记录的日期（yyyy-MM-dd）
 * @param lastActiveDay 最近一次有输入记录那一天的统计
 * @param deviceId 设备稳定 ID（旧记录为空串）
 */
data class DeviceStatsSummary(
    val device: String,
    val selectedDay: DeviceTypingStats = DeviceTypingStats(),
    val recent7Days: DeviceTypingStats = DeviceTypingStats(),
    val recent30Days: DeviceTypingStats = DeviceTypingStats(),
    val total: DeviceTypingStats = DeviceTypingStats(),
    val activeDays: Int = 0,
    val lastActiveDate: String = "",
    val lastActiveDay: DeviceTypingStats = DeviceTypingStats(),
    val deviceId: String = "",
) {
    /** 该设备最近的打字速度（优先取选中日 → 近 7 天 → 最近活跃日 → 近 30 天 → 累计）。 */
    val recentCharsPerMinute: Int
        get() = when {
            selectedDay.charsPerMinute > 0 -> selectedDay.charsPerMinute
            recent7Days.charsPerMinute > 0 -> recent7Days.charsPerMinute
            lastActiveDay.charsPerMinute > 0 -> lastActiveDay.charsPerMinute
            recent30Days.charsPerMinute > 0 -> recent30Days.charsPerMinute
            else -> total.charsPerMinute
        }
}

/**
 * 一天的输入统计。
 *
 * @param date 日期，格式 yyyy-MM-dd
 * @param committed 上屏字数，不计空白
 * @param keystrokes 按键次数
 * @param typingMs 有效打字时长，相邻按键间隔超过 [IDLE_GAP_MS] 的部分不计
 * @param keyCounts 各键的按下次数，键名取键面标签，单个字母统一大写
 * @param wordCounts 上屏词频
 * @param deletes 退格次数，长按连删每删一下算一次
 * @param commits 上屏次数
 * @param touches 各键最近的按键落点
 * @param typos 改错次数，按「按错的键 → 改成的键」计
 * @param devices 各设备当天的输入统计，键为设备名称
 */
data class TypingStats(
    val date: String = "",
    val committed: Int = 0,
    val keystrokes: Int = 0,
    val typingMs: Long = 0L,
    val keyCounts: Map<String, Int> = emptyMap(),
    val wordCounts: Map<String, Int> = emptyMap(),
    val deletes: Int = 0,
    val commits: Int = 0,
    val touches: Map<String, List<TouchPoint>> = emptyMap(),
    val typos: Map<KeyPair, Int> = emptyMap(),
    val devices: Map<DeviceKey, DeviceTypingStats> = emptyMap(),
) {

    /** 没有任何输入记录。 */
    val isEmpty: Boolean
        get() = committed == 0 && keystrokes == 0 && keyCounts.isEmpty() && wordCounts.isEmpty()

    /** 没有任何可同步的字段。 */
    val isBlankForSync: Boolean
        get() = committed == 0 &&
            keystrokes == 0 &&
            typingMs == 0L &&
            deletes == 0 &&
            commits == 0 &&
            keyCounts.isEmpty() &&
            wordCounts.isEmpty() &&
            touches.isEmpty() &&
            typos.isEmpty() &&
            devices.isEmpty()

    /** 每分钟输入字数，时长太短时记 0。 */
    val charsPerMinute: Int
        get() = if (typingMs < MIN_SPEED_MS) 0 else (committed * 60_000.0 / typingMs).roundToInt()

    /** 平均每次上屏的字数，保留一位小数。 */
    val charsPerCommit: Float
        get() = if (commits <= 0) 0f else (committed * 10f / commits).roundToInt() / 10f

    /** 退格占全部按键的比例。 */
    val deleteRatio: Float
        get() = if (keystrokes <= 0) 0f else deletes.toFloat() / keystrokes

    /** 最常按下的键，从多到少。 */
    fun topKeys(limit: Int = DISPLAY_KEYS): List<Pair<String, Int>> = topCounts(keyCounts, limit)

    /** 输入最多的词，从多到少。 */
    fun topWords(limit: Int = DISPLAY_WORDS): List<Pair<String, Int>> = topCounts(wordCounts, limit)

    /** 最常见的改错，从多到少。 */
    fun topTypos(limit: Int = DISPLAY_TYPOS): List<Pair<KeyPair, Int>> =
        topCountsBy(typos, limit) { "${it.typed}\u0000${it.intended}" }

    /** 某个键落点的平均偏移，没有落点时返回 null。 */
    fun touchOffset(label: String): TouchOffset? = offsetOf(touches[label].orEmpty())

    /** 所有键落点合在一起的平均偏移。 */
    fun overallTouchOffset(): TouchOffset? = offsetOf(touches.values.flatten())

    /** 累加两份统计。 */
    fun plus(other: TypingStats): TypingStats = TypingStats(
        date = date.ifEmpty { other.date },
        committed = committed + other.committed,
        keystrokes = keystrokes + other.keystrokes,
        typingMs = typingMs + other.typingMs,
        keyCounts = mergeCounts(keyCounts, other.keyCounts),
        wordCounts = mergeCounts(wordCounts, other.wordCounts),
        deletes = deletes + other.deletes,
        commits = commits + other.commits,
        touches = mergeTouches(touches, other.touches),
        typos = mergeCounts(typos, other.typos),
        devices = mergeDevices(devices, other.devices),
    )

    /** 若当前记录尚未绑定设备，把这份统计的总量记到 [deviceName]（及可选 [deviceId]）名下。 */
    fun withDevice(deviceName: String, deviceId: String = ""): TypingStats {
        val clean = sanitizeDeviceName(deviceName)
        if (clean.isEmpty() || devices.isNotEmpty()) return this
        val own = DeviceTypingStats(
            committed = committed,
            keystrokes = keystrokes,
            typingMs = typingMs,
            deletes = deletes,
            commits = commits,
            deviceId = sanitizeDeviceId(deviceId),
        ).canonical()
        return if (own.isEmpty) this else copy(devices = mapOf(DeviceKey(clean, own.deviceId) to own))
    }

    /** 只留计数最高的若干键、词与改错，每键只留最近的落点，用于落盘前限制文件大小。 */
    fun trimmed(
        maxKeys: Int = STORE_KEYS,
        maxWords: Int = STORE_WORDS,
        maxTouches: Int = STORE_TOUCHES_PER_KEY,
        maxTypos: Int = STORE_TYPOS,
    ): TypingStats = copy(
        keyCounts = topCounts(keyCounts, maxKeys).toMap(),
        wordCounts = topCounts(wordCounts, maxWords).toMap(),
        touches = touches.mapValues { (_, points) -> points.takeLast(maxTouches) }
            .filterValues { it.isNotEmpty() },
        typos = topCountsBy(typos, maxTypos) { "${it.typed}\u0000${it.intended}" }.toMap(),
        devices = normalizeDeviceMap(devices),
    )

    /** 裁剪并按确定顺序排列所有映射，保证同一份统计序列化和哈希永远一致。 */
    fun canonical(): TypingStats {
        val t = trimmed()
        return t.copy(
            keyCounts = t.keyCounts.filterValues { it > 0 }.toSortedMap(),
            wordCounts = t.wordCounts.filterValues { it > 0 }.toSortedMap(),
            touches = t.touches.filterValues { it.isNotEmpty() }.toSortedMap(),
            typos = t.typos.filterValues { it > 0 }.toSortedMap(),
            devices = t.devices.filter { (k, v) -> k.name.isNotEmpty() && !v.isEmpty }.toSortedMap(),
        )
    }

    companion object {
        /** 有效时长不足这个值时不给出速度。 */
        const val MIN_SPEED_MS = 5_000L

        /** 相邻两次按键超过这个间隔按空闲处理。 */
        const val IDLE_GAP_MS = 2_000L

        /** 单日落盘保留的键数量上限。 */
        const val STORE_KEYS = 120

        /** 单日落盘保留的词数量上限。 */
        const val STORE_WORDS = 300

        /** 单日每个键保留的落点数量上限。 */
        const val STORE_TOUCHES_PER_KEY = 60

        /** 单日落盘保留的改错种类上限。 */
        const val STORE_TYPOS = 60

        /** 热力图可用的键数量上限。 */
        const val DISPLAY_KEYS = 120

        /** 词云展示的词数量上限。 */
        const val DISPLAY_WORDS = 36

        /** 改错列表展示的条数上限。 */
        const val DISPLAY_TYPOS = 10

        /** 计入词频的词长上限。 */
        const val MAX_WORD_LENGTH = 12

        /** 把多天的统计合成一份，日期取最后一天。 */
        fun sum(days: List<TypingStats>): TypingStats =
            days.fold(TypingStats()) { acc, day -> acc.plus(day) }.copy(date = days.lastOrNull()?.date.orEmpty())

        /**
         * 汇总多天统计里的各设备数据。
         *
         * 带有相同稳定 `deviceId` 的记录（即便曾改过设备名）会自动归并成同一台设备，展示名优先取本机当前名或最近活跃日的名字；
         * 无 `deviceId` 的旧记录若名字与某台带 ID 的设备一致也会一并归入该设备。
         * 按选定日字数 → 近 7 天字数 → 累计字数降序排列。
         */
        fun summarizeDevices(
            days: List<TypingStats>,
            selectedDate: String,
            todayDate: String = selectedDate,
            currentDeviceId: String = "",
            currentDeviceName: String = "",
        ): List<DeviceStatsSummary> {
            val cleanCurId = sanitizeDeviceId(currentDeviceId)
            val cleanCurName = sanitizeDeviceName(currentDeviceName)
            val sortedDays = days.sortedBy { it.date }

            // 仅当某个设备名只对应唯一一个非空 deviceId 时，才把升级前无 ID 的旧记录归并过去，避免同名多设备时误归并。
            val candidatesByName = LinkedHashMap<String, LinkedHashSet<String>>()
            if (cleanCurId.isNotEmpty() && cleanCurName.isNotEmpty()) {
                candidatesByName.getOrPut(cleanCurName) { LinkedHashSet() }.add(cleanCurId)
            }
            for (day in sortedDays) {
                for ((devKey, d) in day.devices) {
                    val clean = sanitizeDeviceName(devKey.name)
                    val id = sanitizeDeviceId(d.deviceId).ifEmpty { sanitizeDeviceId(devKey.deviceId) }
                    if (clean.isNotEmpty() && id.isNotEmpty() && !d.isEmpty) {
                        candidatesByName.getOrPut(clean) { LinkedHashSet() }.add(id)
                    }
                }
            }
            val nameToId = LinkedHashMap<String, String>()
            for ((name, ids) in candidatesByName) {
                if (ids.size == 1) {
                    nameToId[name] = ids.first()
                }
            }

            class Acc(
                var displayName: String,
                var deviceId: String,
                var selectedDay: DeviceTypingStats = DeviceTypingStats(),
                var recent7: DeviceTypingStats = DeviceTypingStats(),
                var recent30: DeviceTypingStats = DeviceTypingStats(),
                var total: DeviceTypingStats = DeviceTypingStats(),
                var activeDays: Int = 0,
                var lastActiveDate: String = "",
                var lastActiveDay: DeviceTypingStats = DeviceTypingStats(),
            )

            val selectedLocal = runCatching { java.time.LocalDate.parse(selectedDate) }.getOrNull()
            val todayLocal = runCatching { java.time.LocalDate.parse(todayDate) }.getOrNull() ?: selectedLocal
            val weekEnd = if (selectedLocal != null && todayLocal != null && selectedLocal < todayLocal.minusDays(6)) {
                selectedLocal
            } else {
                todayLocal
            }
            val weekStart = weekEnd?.minusDays(6)
            val monthStart = todayLocal?.minusDays(29)

            val groups = LinkedHashMap<String, Acc>()
            for (day in sortedDays) {
                val parsedDate = runCatching { java.time.LocalDate.parse(day.date) }.getOrNull()
                val inWeek = parsedDate != null && weekStart != null && !parsedDate.isBefore(weekStart) && !parsedDate.isAfter(weekEnd)
                val inMonth = parsedDate != null && monthStart != null && !parsedDate.isBefore(monthStart) && !parsedDate.isAfter(todayLocal)
                // 同一天里如果因旧数据同时存在同组的多条，先按组合并再计一次 activeDays
                val dayByGroup = LinkedHashMap<String, Pair<String, DeviceTypingStats>>()
                for ((devKey, raw) in day.devices) {
                    val clean = sanitizeDeviceName(devKey.name)
                    val d = raw.canonical()
                    if (clean.isEmpty() || d.isEmpty) continue
                    val rawId = d.deviceId.ifEmpty { sanitizeDeviceId(devKey.deviceId) }
                    val id = rawId.ifEmpty { nameToId[clean].orEmpty() }
                    val key = if (id.isNotEmpty()) "id:$id" else "name:$clean"
                    val prev = dayByGroup[key]
                    dayByGroup[key] = if (prev == null) {
                        clean to d.copy(deviceId = id)
                    } else {
                        clean to prev.second.plus(d.copy(deviceId = id))
                    }
                }
                for ((key, pair) in dayByGroup) {
                    val (clean, d) = pair
                    val acc = groups.getOrPut(key) { Acc(displayName = clean, deviceId = d.deviceId) }
                    if (acc.deviceId.isEmpty() && d.deviceId.isNotEmpty()) {
                        acc.deviceId = d.deviceId
                    }
                    acc.total = acc.total.plus(d)
                    acc.activeDays++
                    if (day.date >= acc.lastActiveDate) {
                        acc.lastActiveDate = day.date
                        acc.lastActiveDay = d
                        acc.displayName = clean
                    }
                    if (day.date == selectedDate) {
                        acc.selectedDay = acc.selectedDay.plus(d)
                    }
                    if (inWeek) {
                        acc.recent7 = acc.recent7.plus(d)
                    }
                    if (inMonth) {
                        acc.recent30 = acc.recent30.plus(d)
                    }
                }
            }
            if (groups.isEmpty()) return emptyList()

            return groups.values.map { acc ->
                val resolvedName = if (cleanCurId.isNotEmpty() && acc.deviceId == cleanCurId && cleanCurName.isNotEmpty()) {
                    cleanCurName
                } else {
                    acc.displayName
                }
                DeviceStatsSummary(
                    device = resolvedName,
                    selectedDay = acc.selectedDay,
                    recent7Days = acc.recent7,
                    recent30Days = acc.recent30,
                    total = acc.total,
                    activeDays = acc.activeDays,
                    lastActiveDate = acc.lastActiveDate,
                    lastActiveDay = acc.lastActiveDay,
                    deviceId = acc.deviceId,
                )
            }.sortedWith(
                compareByDescending<DeviceStatsSummary> { it.selectedDay.committed }
                    .thenByDescending { it.recent7Days.committed }
                    .thenByDescending { it.total.committed }
                    .thenBy { it.device }
                    .thenBy { it.deviceId },
            )
        }
    }
}

internal fun sanitizeDeviceName(raw: String): String =
    raw.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()

internal fun sanitizeDeviceId(raw: String): String =
    raw.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim().take(48).trim()

/** 规整单天按设备表：清理空名/空值，保留同名但不同 deviceId 的设备与无 ID 旧记录，只归并相同非空 deviceId 或相同无 ID 名条目。 */
internal fun normalizeDeviceMap(
    source: Map<DeviceKey, DeviceTypingStats>,
    preferLaterName: Boolean = false,
): Map<DeviceKey, DeviceTypingStats> {
    if (source.isEmpty()) return emptyMap()
    val byIdentity = LinkedHashMap<String, Pair<String, DeviceTypingStats>>(source.size)
    for ((rawKey, rawStats) in source) {
        val clean = sanitizeDeviceName(rawKey.name)
        var c = rawStats.canonical()
        if (c.deviceId.isEmpty()) {
            val keyId = sanitizeDeviceId(rawKey.deviceId)
            if (keyId.isNotEmpty()) c = c.copy(deviceId = keyId)
        }
        if (clean.isEmpty() || c.isEmpty) continue
        val idKey = if (c.deviceId.isNotEmpty()) "id:${c.deviceId}" else "name:$clean"
        val prev = byIdentity[idKey]
        byIdentity[idKey] = if (prev == null) {
            clean to c
        } else {
            val keepName = when {
                preferLaterName -> clean
                prev.second.committed > c.committed -> prev.first
                else -> clean
            }
            keepName to prev.second.plus(c)
        }
    }

    val out = LinkedHashMap<DeviceKey, DeviceTypingStats>(byIdentity.size)
    for ((name, stats) in byIdentity.values) {
        val key = DeviceKey(name, stats.deviceId)
        out[key] = out[key]?.plus(stats) ?: stats
    }
    return out
}

/** 把两张按设备统计表相加，同非空 deviceId 的条目会折叠到较新的设备名（来自 [b]）下，同名不同 deviceId 及无 ID 记录保持独立。 */
internal fun mergeDevices(
    a: Map<DeviceKey, DeviceTypingStats>,
    b: Map<DeviceKey, DeviceTypingStats>,
): Map<DeviceKey, DeviceTypingStats> {
    if (b.isEmpty()) return normalizeDeviceMap(a)
    if (a.isEmpty()) return normalizeDeviceMap(b)
    val byIdentity = LinkedHashMap<String, Pair<String, DeviceTypingStats>>(a.size + b.size)
    for (src in listOf(a, b)) {
        for ((rawKey, rawStats) in src) {
            val clean = sanitizeDeviceName(rawKey.name)
            var c = rawStats.canonical()
            if (c.deviceId.isEmpty()) {
                val keyId = sanitizeDeviceId(rawKey.deviceId)
                if (keyId.isNotEmpty()) c = c.copy(deviceId = keyId)
            }
            if (clean.isEmpty() || c.isEmpty) continue
            val idKey = if (c.deviceId.isNotEmpty()) "id:${c.deviceId}" else "name:$clean"
            val prev = byIdentity[idKey]
            byIdentity[idKey] = if (prev == null) {
                clean to c
            } else {
                clean to prev.second.plus(c)
            }
        }
    }
    val out = LinkedHashMap<DeviceKey, DeviceTypingStats>(byIdentity.size)
    for ((name, stats) in byIdentity.values) {
        val key = DeviceKey(name, stats.deviceId)
        out[key] = out[key]?.plus(stats) ?: stats
    }
    return out
}

/** 按次数从多到少排序计数表，次数相同时按键名排序。 */
internal fun topCounts(counts: Map<String, Int>, limit: Int): List<Pair<String, Int>> =
    topCountsBy(counts, limit) { it }

/** 按次数从多到少排序计数表，次数相同时按 [order] 排序。 */
internal fun <K> topCountsBy(counts: Map<K, Int>, limit: Int, order: (K) -> String): List<Pair<K, Int>> {
    if (limit <= 0) return emptyList()
    return counts.entries
        .sortedWith(compareByDescending<Map.Entry<K, Int>> { it.value }.thenBy { order(it.key) })
        .take(limit)
        .map { it.key to it.value }
}

/** 把两张计数表按名字相加。 */
internal fun <K> mergeCounts(a: Map<K, Int>, b: Map<K, Int>): Map<K, Int> {
    if (b.isEmpty()) return a
    if (a.isEmpty()) return b
    val merged = LinkedHashMap<K, Int>(a.size + b.size)
    merged.putAll(a)
    for ((name, count) in b) merged[name] = (merged[name] ?: 0) + count
    return merged
}

/** 两份落点按键拼接，后一份排在后面。 */
internal fun mergeTouches(
    a: Map<String, List<TouchPoint>>,
    b: Map<String, List<TouchPoint>>,
): Map<String, List<TouchPoint>> {
    if (b.isEmpty()) return a
    if (a.isEmpty()) return b
    val merged = LinkedHashMap<String, List<TouchPoint>>(a.size + b.size)
    merged.putAll(a)
    for ((label, points) in b) merged[label] = merged[label].orEmpty() + points
    return merged
}

private fun offsetOf(points: List<TouchPoint>): TouchOffset? {
    if (points.isEmpty()) return null
    val half = TouchPoint.SCALE / 2f
    var sx = 0f
    var sy = 0f
    for (point in points) {
        sx += point.x - half
        sy += point.y - half
    }
    return TouchOffset(sx / points.size / TouchPoint.SCALE, sy / points.size / TouchPoint.SCALE, points.size)
}
