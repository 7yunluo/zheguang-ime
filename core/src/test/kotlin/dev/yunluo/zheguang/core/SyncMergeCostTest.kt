// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import com.sun.management.ThreadMXBean
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * 词库同步的内存开销守卫。
 *
 * 拿 2026-11-15 那次用户崩溃的老写法当对照：老写法每条词要过四五份对象与列表，
 * 6.8 万条词在 256MB 堆上直接 OutOfMemoryError。这里只比相对开销，绝对值随 JVM 变。
 */
class SyncMergeCostTest {

    private val mx = ManagementFactory.getThreadMXBean() as ThreadMXBean

    private fun entries(count: Int, offset: Int = 0) = List(count) { index ->
        val id = index + offset
        UserWordEntry("测试词$id", "ce shi ci", 1 + id % 7)
    }

    private fun snapshot(entries: List<UserWordEntry>) = SyncSnapshot(base = entries.take(2_000), learned = entries.drop(2_000))

    /** 改造前的实现，按 0.14.3-dev.101 的写法原样搬来。 */
    private fun oldMerge(base: SyncSnapshot, local: SyncSnapshot, remote: SyncSnapshot): SyncSnapshot {
        fun canonicalEntries(entries: Iterable<UserWordEntry>): List<UserWordEntry> =
            UserWords.merge(entries).sortedWith(compareBy({ it.pinyin }, { it.word }))

        fun canonical(s: SyncSnapshot) = SyncSnapshot(
            base = canonicalEntries(s.base),
            learned = canonicalEntries(s.learned),
            dictionaries = s.dictionaries.map { it.copy(entries = canonicalEntries(it.entries)) },
        )

        fun mergeCount(b: Int?, l: Int?, r: Int?): Int? {
            if (l == r) return l
            if (l == b) return r
            if (r == b) return l
            if (l == null && r == null) return null
            if (l == null) return r
            if (r == null) return l
            if (b == null) return maxOf(l, r)
            return (b.toLong() + (l - b).coerceAtLeast(0) + (r - b).coerceAtLeast(0))
                .coerceIn(1, UserWords.MAX_COUNT.toLong()).toInt()
        }

        fun index(list: Iterable<UserWordEntry>): Map<String, UserWordEntry> =
            canonicalEntries(list).associateBy { "${it.word}\t${it.pinyin}" }

        fun mergeEntries(b: Iterable<UserWordEntry>, l: Iterable<UserWordEntry>, r: Iterable<UserWordEntry>): List<UserWordEntry> {
            val previous = index(b)
            val left = index(l)
            val right = index(r)
            val keys = LinkedHashSet<String>()
            keys.addAll(previous.keys)
            keys.addAll(left.keys)
            keys.addAll(right.keys)
            val merged = ArrayList<UserWordEntry>(keys.size)
            for (key in keys) {
                val pb = previous[key]
                val pl = left[key]
                val pr = right[key]
                val count = mergeCount(pb?.count, pl?.count, pr?.count) ?: continue
                val word = pl?.word ?: pr?.word ?: pb?.word ?: continue
                val pinyin = pl?.pinyin ?: pr?.pinyin ?: pb?.pinyin ?: continue
                merged.add(UserWordEntry(word, pinyin, count))
            }
            return canonicalEntries(merged)
        }

        val previous = canonical(base)
        val left = canonical(local)
        val right = canonical(remote)
        return SyncSnapshot(
            base = mergeEntries(previous.base, left.base, right.base),
            learned = mergeEntries(previous.learned, left.learned, right.learned),
            dictionaries = emptyList(),
        ).let { s -> SyncSnapshot(canonicalEntries(s.base), canonicalEntries(s.learned)) }
    }

    private fun allocatedBytes(block: () -> Unit): Long {
        val before = mx.currentThreadAllocatedBytes
        block()
        return mx.currentThreadAllocatedBytes - before
    }

    private fun report(label: String, perRunBytes: Long, count: Int) {
        val kb = perRunBytes / 1024.0
        val perEntry = perRunBytes / count.toDouble()
        println(
            "PROBE %-10s 每次合并 %d 条：分配 %.1f MB（每条 %.0f B），按 68678 条推算 %.0f MB"
                .format(label, count, kb / 1024, perEntry, perEntry * 68_678 / 1024 / 1024),
        )
    }

    @Test
    fun 新写法比老写法省一大截内存() {
        val count = 10_000
        val base = snapshot(entries(count))
        val local = snapshot(entries(count))
        val remote = snapshot(entries(count))

        // 预热，别把 JIT 与类加载算进去
        oldMerge(base, local, remote)
        SyncMerge.merge(base, local, remote)

        report("老实现", allocatedBytes { oldMerge(base, local, remote) }, count)
        report("新实现", allocatedBytes { SyncMerge.merge(base, local, remote) }, count)

        // 真实路径里每次同步还要给 remote / local / merged 各算一次指纹
        val merged = SyncMerge.merge(base, local, remote)
        report("指纹", allocatedBytes { SyncBundle.fingerprint(merged) }, count)
        report("打包", allocatedBytes { SyncBundle.toBytes(merged) }, count)

        // 常驻峰值要减掉「三份输入本来就在堆里」的底噪
        fun peakLiveMb(block: () -> Unit): Double {
            val runtime = Runtime.getRuntime()
            val peak = java.util.concurrent.atomic.AtomicLong()
            val sampling = java.util.concurrent.atomic.AtomicBoolean(true)
            val thread = Thread {
                while (sampling.get()) {
                    val used = runtime.totalMemory() - runtime.freeMemory()
                    if (used > peak.get()) peak.set(used)
                }
            }
            thread.isDaemon = true
            System.gc()
            thread.start()
            block()
            sampling.set(false)
            thread.join(200)
            System.gc()
            return peak.get() / 1024.0 / 1024
        }
        val floor = peakLiveMb { }
        println("PROBE 底噪 %.0f MB".format(floor))
        println("PROBE 老实现常驻峰值 +%.0f MB".format(peakLiveMb { oldMerge(base, local, remote) } - floor))
        println("PROBE 新实现常驻峰值 +%.0f MB".format(peakLiveMb { SyncMerge.merge(base, local, remote) } - floor))
        println("PROBE 指纹常驻峰值 +%.0f MB".format(peakLiveMb { SyncBundle.fingerprint(merged) } - floor))
        println("PROBE 打包常驻峰值 +%.0f MB".format(peakLiveMb { SyncBundle.toBytes(merged) } - floor))

        val oldBytes = allocatedBytes { oldMerge(base, local, remote) }
        val newBytes = allocatedBytes { SyncMerge.merge(base, local, remote) }
        assertTrue(
            newBytes * 2 < oldBytes,
            "新写法分配 ${newBytes / 1024}KB，老写法 ${oldBytes / 1024}KB，没有省下一半以上",
        )
    }
}
