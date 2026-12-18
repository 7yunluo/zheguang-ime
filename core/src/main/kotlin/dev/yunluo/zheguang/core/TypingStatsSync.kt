package dev.yunluo.zheguang.core

import java.io.BufferedReader

/**
 * 输入统计的序列化与三路合并。
 *
 * 按天对齐、按月分片：单侧改动直接采用改动侧，两侧都改过同一天时按基线增量相加。
 */
object TypingStatsSync {

    private const val DATE_PREFIX = "date\t"

    /** 把多天统计写成自定界文本，供分片与整包复用。 */
    fun writeDaysTo(out: Appendable, days: Iterable<TypingStats>) {
        val sorted = days
            .filter { TypingStatsRepository.DATE_REGEX.matches(it.date) && !it.isBlankForSync }
            .map { it.canonical() }
            .sortedBy { it.date }
        for (day in sorted) {
            out.append(DATE_PREFIX).append(day.date).append('\n')
            out.append(TypingStatsRepository.format(day))
        }
    }

    /** 从自定界文本读回多天统计，按日期升序并规整。 */
    fun readDays(reader: BufferedReader): List<TypingStats> {
        val result = ArrayList<TypingStats>()
        var currentDate: String? = null
        val buffer = StringBuilder()

        fun flush() {
            val date = currentDate ?: return
            if (!TypingStatsRepository.DATE_REGEX.matches(date)) return
            val parsed = TypingStatsRepository.parse(date, buffer.toString())
            if (!parsed.isBlankForSync) {
                result.add(parsed.canonical())
            }
        }

        while (true) {
            val line = reader.readLine() ?: break
            if (line.startsWith(DATE_PREFIX)) {
                flush()
                currentDate = line.removePrefix(DATE_PREFIX).trim()
                buffer.setLength(0)
            } else if (currentDate != null) {
                buffer.append(line).append('\n')
            }
        }
        flush()
        return result.sortedBy { it.date }.distinctBy { it.date }
    }

    /**
     * 三路合并单天统计；返回 null 表示该天应被删除。
     *
     * [unknownBase] 为 true 表示「根本不知道上次同步完是什么样」——换了同步目标 / 退出重登清掉了基线、
     * 基线分片读不出来、远端分片和它的清单对不上。这时两侧很可能是同一份计数的新旧两个版本
     * （本机的统计本来就是从另一个目标同步来的），相加会把同一批字算两遍，只能逐项取大。
     * 为 false 且 [base] 为 null 是「基线在、但这一天是新的」，两侧各打各的，照旧相加。
     */
    fun mergeDay(
        base: TypingStats?,
        local: TypingStats?,
        remote: TypingStats?,
        unknownBase: Boolean = false,
    ): TypingStats? = mergeDayWithPreferredNames(base, local, remote, unknownBase, null)

    private fun mergeDayWithPreferredNames(
        base: TypingStats?,
        local: TypingStats?,
        remote: TypingStats?,
        unknownBase: Boolean,
        preferredNames: Map<String, String>?,
    ): TypingStats? {
        val b = if (unknownBase) null else base?.takeUnless { it.isBlankForSync }?.canonical()
        val l = local?.takeUnless { it.isBlankForSync }?.canonical()
        val r = remote?.takeUnless { it.isBlankForSync }?.canonical()

        if (l == r) return l
        if (l == b) return r
        if (r == b) return l
        if (l == null && r == null) return null
        if (l == null) return r
        if (r == null) return l

        if (unknownBase) return maxDay(l, r, preferredNames)

        val date = l.date.ifEmpty { r.date }.ifEmpty { b?.date.orEmpty() }
        return TypingStats(
            date = date,
            committed = mergeInt(b?.committed, l.committed, r.committed),
            keystrokes = mergeInt(b?.keystrokes, l.keystrokes, r.keystrokes),
            typingMs = mergeLong(b?.typingMs, l.typingMs, r.typingMs),
            keyCounts = mergeCountMap(b?.keyCounts.orEmpty(), l.keyCounts, r.keyCounts),
            wordCounts = mergeCountMap(b?.wordCounts.orEmpty(), l.wordCounts, r.wordCounts),
            deletes = mergeInt(b?.deletes, l.deletes, r.deletes),
            commits = mergeInt(b?.commits, l.commits, r.commits),
            touches = mergeTouchMap(b?.touches.orEmpty(), l.touches, r.touches),
            typos = mergeCountMap(b?.typos.orEmpty(), l.typos, r.typos),
            devices = mergeDeviceMap(b?.devices.orEmpty(), l.devices, r.devices, preferredNames),
        ).canonical().takeUnless { it.isBlankForSync }
    }

    private fun collectLatestNamesById(
        sortedDates: List<String>,
        lMap: Map<String, TypingStats>,
        rMap: Map<String, TypingStats>,
    ): Map<String, String> {
        val latest = LinkedHashMap<String, String>()
        for (date in sortedDates) {
            val lById = LinkedHashMap<String, Pair<String, Int>>()
            lMap[date]?.devices?.forEach { (k, raw) ->
                val clean = sanitizeDeviceName(k.name)
                val id = sanitizeDeviceId(raw.deviceId).ifEmpty { sanitizeDeviceId(k.deviceId) }
                if (clean.isNotEmpty() && id.isNotEmpty() && !raw.isEmpty) {
                    val prev = lById[id]
                    if (prev == null || raw.committed >= prev.second) {
                        lById[id] = clean to raw.committed
                    }
                }
            }
            val rById = LinkedHashMap<String, Pair<String, Int>>()
            rMap[date]?.devices?.forEach { (k, raw) ->
                val clean = sanitizeDeviceName(k.name)
                val id = sanitizeDeviceId(raw.deviceId).ifEmpty { sanitizeDeviceId(k.deviceId) }
                if (clean.isNotEmpty() && id.isNotEmpty() && !raw.isEmpty) {
                    val prev = rById[id]
                    if (prev == null || raw.committed >= prev.second) {
                        rById[id] = clean to raw.committed
                    }
                }
            }
            val ids = LinkedHashSet<String>(lById.size + rById.size)
            ids.addAll(lById.keys)
            ids.addAll(rById.keys)
            for (id in ids) {
                val lv = lById[id]
                val rv = rById[id]
                when {
                    lv != null && rv == null -> latest[id] = lv.first
                    lv == null && rv != null -> latest[id] = rv.first
                    lv != null && rv != null -> when {
                        lv.first == rv.first -> latest[id] = lv.first
                        rv.second > lv.second -> latest[id] = rv.first
                        lv.second > rv.second -> latest[id] = lv.first
                    }
                }
            }
        }
        return latest
    }

    /** 三路合并整月（或任意多天列表），按日期升序；[unknownBase] 见 [mergeDay]。 */
    fun mergeMonth(
        base: List<TypingStats>,
        local: List<TypingStats>,
        remote: List<TypingStats>,
        unknownBase: Boolean = false,
    ): List<TypingStats> {
        val bMap = base.associateBy { it.date }
        val lMap = local.associateBy { it.date }
        val rMap = remote.associateBy { it.date }
        val dates = LinkedHashSet<String>()
        dates.addAll(bMap.keys)
        dates.addAll(lMap.keys)
        dates.addAll(rMap.keys)
        if (dates.isEmpty()) return emptyList()
        val sortedDates = dates.sorted()
        val preferredNames = collectLatestNamesById(sortedDates, lMap, rMap)
        val merged = ArrayList<TypingStats>(sortedDates.size)
        for (date in sortedDates) {
            val day = mergeDayWithPreferredNames(bMap[date], lMap[date], rMap[date], unknownBase, preferredNames) ?: continue
            merged.add(day)
        }
        return merged
    }

    /** 不知道基线时的合并：次数逐项取大，触点取点多的一侧（一样多取本机）。 */
    private fun maxDay(
        l: TypingStats,
        r: TypingStats,
        preferredNames: Map<String, String>?,
    ): TypingStats? = TypingStats(
        date = l.date.ifEmpty { r.date },
        committed = maxOf(l.committed, r.committed),
        keystrokes = maxOf(l.keystrokes, r.keystrokes),
        typingMs = maxOf(l.typingMs, r.typingMs),
        keyCounts = maxCountMap(l.keyCounts, r.keyCounts),
        wordCounts = maxCountMap(l.wordCounts, r.wordCounts),
        deletes = maxOf(l.deletes, r.deletes),
        commits = maxOf(l.commits, r.commits),
        touches = maxTouchMap(l.touches, r.touches),
        typos = maxCountMap(l.typos, r.typos),
        devices = maxDeviceMap(l.devices, r.devices, preferredNames),
    ).canonical().takeUnless { it.isBlankForSync }

    private data class NamedDevice(val name: String, val stats: DeviceTypingStats)

    private data class DeviceCounterSig(
        val committed: Int,
        val keystrokes: Int,
        val typingMs: Long,
        val deletes: Int,
        val commits: Int,
    )

    private fun counterSigOf(s: DeviceTypingStats): DeviceCounterSig =
        DeviceCounterSig(s.committed, s.keystrokes, s.typingMs, s.deletes, s.commits)

    private fun indexDevicesByIdentity(
        vararg maps: Map<DeviceKey, DeviceTypingStats>,
    ): List<Map<String, NamedDevice>> {
        // 仅当某个设备名只对应唯一一个非空 deviceId 时，才把升级前无 ID 的旧记录对齐过去，避免同名多设备时误归并。
        val idsByName = LinkedHashMap<String, LinkedHashSet<String>>()
        for (m in maps) {
            for ((rawKey, raw) in m) {
                val clean = sanitizeDeviceName(rawKey.name)
                val id = sanitizeDeviceId(raw.deviceId).ifEmpty { sanitizeDeviceId(rawKey.deviceId) }
                if (clean.isNotEmpty() && id.isNotEmpty() && !raw.isEmpty) {
                    idsByName.getOrPut(clean) { LinkedHashSet() }.add(id)
                }
            }
        }
        val nameToId = LinkedHashMap<String, String>()
        for ((name, ids) in idsByName) {
            if (ids.size == 1) {
                nameToId[name] = ids.first()
            }
        }
        return maps.map { m ->
            val out = LinkedHashMap<String, NamedDevice>(m.size)
            for ((rawKey, raw) in m) {
                val clean = sanitizeDeviceName(rawKey.name)
                var c = raw.canonical()
                if (c.deviceId.isEmpty()) {
                    val keyId = sanitizeDeviceId(rawKey.deviceId)
                    if (keyId.isNotEmpty()) c = c.copy(deviceId = keyId)
                }
                if (clean.isEmpty() || c.isEmpty) continue
                val id = c.deviceId.ifEmpty { nameToId[clean].orEmpty() }
                val key = if (id.isNotEmpty()) "id:$id" else "name:$clean"
                val entry = NamedDevice(clean, c.copy(deviceId = id))
                val prev = out[key]
                out[key] = if (prev == null) {
                    entry
                } else {
                    val keepName = if (prev.stats.committed > entry.stats.committed) prev.name else entry.name
                    NamedDevice(keepName, prev.stats.plus(entry.stats))
                }
            }
            out
        }
    }

    private fun findUpgradedLegacyDuplicates(
        withIdSide: Map<String, NamedDevice>,
        legacySide: Map<String, NamedDevice>,
    ): Set<String> {
        val idBySig = HashMap<DeviceCounterSig, Int>()
        for ((k, v) in withIdSide) {
            if (k.startsWith("id:") && !legacySide.containsKey(k) && v.stats.committed > 0) {
                val sig = counterSigOf(v.stats)
                idBySig[sig] = (idBySig[sig] ?: 0) + 1
            }
        }
        val legacyBySig = HashMap<DeviceCounterSig, ArrayList<String>>()
        for ((k, v) in legacySide) {
            if (k.startsWith("name:") && !withIdSide.containsKey(k) && v.stats.committed > 0) {
                legacyBySig.getOrPut(counterSigOf(v.stats)) { ArrayList() }.add(k)
            }
        }
        val skip = HashSet<String>()
        for ((sig, keys) in legacyBySig) {
            if (keys.size == 1 && idBySig[sig] == 1) {
                skip.add(keys.first())
            }
        }
        return skip
    }

    private fun maxDeviceMap(
        local: Map<DeviceKey, DeviceTypingStats>,
        remote: Map<DeviceKey, DeviceTypingStats>,
        preferredNames: Map<String, String>?,
    ): Map<DeviceKey, DeviceTypingStats> {
        if (remote.isEmpty()) return normalizeDeviceMap(local)
        if (local.isEmpty()) return normalizeDeviceMap(remote)
        val (lIdx, rIdx) = indexDevicesByIdentity(local, remote)
        val skipRemoteLegacy = findUpgradedLegacyDuplicates(lIdx, rIdx)
        val skipLocalLegacy = findUpgradedLegacyDuplicates(rIdx, lIdx)

        val keys = LinkedHashSet<String>(lIdx.size + rIdx.size)
        keys.addAll(lIdx.keys)
        keys.addAll(rIdx.keys)
        val merged = LinkedHashMap<DeviceKey, DeviceTypingStats>(keys.size)
        for (key in keys) {
            val l = if (key in skipLocalLegacy) null else lIdx[key]
            val r = if (key in skipRemoteLegacy) null else rIdx[key]
            val chosen = when {
                l == null -> r
                r == null -> l
                else -> {
                    val id = l.stats.deviceId.ifEmpty { r.stats.deviceId }
                    val pref = preferredNames?.get(id)
                    val name = when {
                        l.name == r.name -> l.name
                        r.stats.committed > l.stats.committed -> r.name
                        l.stats.committed > r.stats.committed -> l.name
                        pref == r.name -> r.name
                        pref == l.name -> l.name
                        else -> l.name
                    }
                    NamedDevice(
                        name = name,
                        stats = DeviceTypingStats(
                            committed = maxOf(l.stats.committed, r.stats.committed),
                            keystrokes = maxOf(l.stats.keystrokes, r.stats.keystrokes),
                            typingMs = maxOf(l.stats.typingMs, r.stats.typingMs),
                            deletes = maxOf(l.stats.deletes, r.stats.deletes),
                            commits = maxOf(l.stats.commits, r.stats.commits),
                            deviceId = id,
                        ).canonical(),
                    )
                }
            }
            if (chosen != null && !chosen.stats.isEmpty) {
                val devKey = DeviceKey(chosen.name, chosen.stats.deviceId)
                merged[devKey] = merged[devKey]?.plus(chosen.stats) ?: chosen.stats
            }
        }
        return normalizeDeviceMap(merged)
    }

    private fun mergeDeviceMap(
        base: Map<DeviceKey, DeviceTypingStats>,
        local: Map<DeviceKey, DeviceTypingStats>,
        remote: Map<DeviceKey, DeviceTypingStats>,
        preferredNames: Map<String, String>?,
    ): Map<DeviceKey, DeviceTypingStats> {
        val (bIdx, lIdx, rIdx) = indexDevicesByIdentity(base, local, remote)
        val keys = LinkedHashSet<String>(bIdx.size + lIdx.size + rIdx.size)
        keys.addAll(bIdx.keys)
        keys.addAll(lIdx.keys)
        keys.addAll(rIdx.keys)
        if (keys.isEmpty()) return emptyMap()
        val merged = LinkedHashMap<DeviceKey, DeviceTypingStats>(keys.size)
        for (key in keys) {
            val b = bIdx[key]
            val l = lIdx[key]
            val r = rIdx[key]
            val chosen = when {
                l == null && r == null -> null
                l == r -> l
                l == b -> r
                r == b -> l
                l == null -> r
                r == null -> l
                else -> {
                    val id = l.stats.deviceId.ifEmpty { r.stats.deviceId }.ifEmpty { b?.stats?.deviceId.orEmpty() }
                    val pref = preferredNames?.get(id)
                    val name = when {
                        l.name == r.name -> l.name
                        b != null && l.name != b.name && r.name == b.name -> l.name
                        b != null && r.name != b.name && l.name == b.name -> r.name
                        r.stats.committed > l.stats.committed -> r.name
                        l.stats.committed > r.stats.committed -> l.name
                        pref == r.name -> r.name
                        else -> l.name
                    }
                    NamedDevice(
                        name = name,
                        stats = DeviceTypingStats(
                            committed = mergeInt(b?.stats?.committed, l.stats.committed, r.stats.committed),
                            keystrokes = mergeInt(b?.stats?.keystrokes, l.stats.keystrokes, r.stats.keystrokes),
                            typingMs = mergeLong(b?.stats?.typingMs, l.stats.typingMs, r.stats.typingMs),
                            deletes = mergeInt(b?.stats?.deletes, l.stats.deletes, r.stats.deletes),
                            commits = mergeInt(b?.stats?.commits, l.stats.commits, r.stats.commits),
                            deviceId = id,
                        ).canonical(),
                    )
                }
            }
            if (chosen != null && !chosen.stats.isEmpty) {
                val devKey = DeviceKey(chosen.name, chosen.stats.deviceId)
                merged[devKey] = merged[devKey]?.plus(chosen.stats) ?: chosen.stats
            }
        }
        return normalizeDeviceMap(merged)
    }

    private fun <K> maxCountMap(local: Map<K, Int>, remote: Map<K, Int>): Map<K, Int> {
        if (remote.isEmpty()) return local
        if (local.isEmpty()) return remote
        val merged = LinkedHashMap<K, Int>(local.size + remote.size)
        merged.putAll(local)
        for ((key, count) in remote) {
            val current = merged[key]
            if (current == null || count > current) merged[key] = count
        }
        return merged
    }

    private fun maxTouchMap(
        local: Map<String, List<TouchPoint>>,
        remote: Map<String, List<TouchPoint>>,
    ): Map<String, List<TouchPoint>> {
        if (remote.isEmpty()) return local
        if (local.isEmpty()) return remote
        val merged = LinkedHashMap<String, List<TouchPoint>>(local.size + remote.size)
        merged.putAll(local)
        for ((key, points) in remote) {
            val current = merged[key]
            if (current == null || points.size > current.size) merged[key] = points
        }
        return merged
    }

    /** 三路合并全部日期。 */
    fun mergeAll(
        base: List<TypingStats>,
        local: List<TypingStats>,
        remote: List<TypingStats>,
    ): List<TypingStats> = mergeMonth(base, local, remote)

    private fun mergeInt(base: Int?, local: Int, remote: Int): Int {
        if (base == null) return (local.toLong() + remote.toLong()).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        if (local == remote) return local
        if (local == base) return remote
        if (remote == base) return local
        val total = base.toLong() +
            (local - base).coerceAtLeast(0) +
            (remote - base).coerceAtLeast(0)
        return total.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }

    private fun mergeLong(base: Long?, local: Long, remote: Long): Long {
        if (base == null) return (local + remote).coerceAtLeast(0L)
        if (local == remote) return local
        if (local == base) return remote
        if (remote == base) return local
        return (base + (local - base).coerceAtLeast(0L) + (remote - base).coerceAtLeast(0L)).coerceAtLeast(0L)
    }

    private fun <K> mergeCountMap(
        base: Map<K, Int>,
        local: Map<K, Int>,
        remote: Map<K, Int>,
    ): Map<K, Int> {
        val keys = LinkedHashSet<K>(base.size + local.size + remote.size)
        keys.addAll(base.keys)
        keys.addAll(local.keys)
        keys.addAll(remote.keys)
        if (keys.isEmpty()) return emptyMap()
        val merged = LinkedHashMap<K, Int>(keys.size)
        for (key in keys) {
            val b = base[key]
            val l = local[key]
            val r = remote[key]
            val count = when {
                l == null && r == null -> null
                b == null && l != null && r != null ->
                    (l.toLong() + r.toLong()).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
                l == r -> l
                l == b -> r
                r == b -> l
                l == null -> r
                r == null -> l
                b == null -> (l.toLong() + r.toLong()).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
                else -> (b.toLong() + (l - b).coerceAtLeast(0) + (r - b).coerceAtLeast(0))
                    .coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
            }
            if (count != null && count > 0) {
                merged[key] = count
            }
        }
        return merged
    }

    private fun mergeTouchMap(
        base: Map<String, List<TouchPoint>>,
        local: Map<String, List<TouchPoint>>,
        remote: Map<String, List<TouchPoint>>,
    ): Map<String, List<TouchPoint>> {
        val keys = LinkedHashSet<String>(base.size + local.size + remote.size)
        keys.addAll(base.keys)
        keys.addAll(local.keys)
        keys.addAll(remote.keys)
        if (keys.isEmpty()) return emptyMap()
        val merged = LinkedHashMap<String, List<TouchPoint>>(keys.size)
        for (key in keys) {
            val b = base[key].orEmpty()
            val l = local[key].orEmpty()
            val r = remote[key].orEmpty()
            val points = when {
                l == r -> l
                l == b -> r
                r == b -> l
                b.isEmpty() -> (l + r).takeLast(TypingStats.STORE_TOUCHES_PER_KEY)
                r.size >= b.size && r.subList(0, b.size) == b ->
                    (l + r.drop(b.size)).takeLast(TypingStats.STORE_TOUCHES_PER_KEY)
                else -> (l + r).takeLast(TypingStats.STORE_TOUCHES_PER_KEY)
            }
            if (points.isNotEmpty()) {
                merged[key] = points
            }
        }
        return merged
    }
}
