// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.desktop

import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.StandardOpenOption

/**
 * 同步用的互斥锁，占住 `data/sync/lock`。
 *
 * 输入法插件的自动同步、设置界面的手动同步与命令行可能同时跑，抢不到锁的那一个直接退出，
 * 免得两边一起改基线与分片。
 */
internal class SyncLock private constructor(
    private val channel: FileChannel,
    private val lock: FileLock,
) : AutoCloseable {

    override fun close() {
        runCatching { lock.release() }
        runCatching { channel.close() }
    }

    companion object {

        /** 抢锁；别人已经在跑时返回 null。 */
        fun acquire(lockName: String = "lock"): SyncLock? {
            val dir = Paths.ensureDir(Paths.syncDir())
            val channel = FileChannel.open(dir.resolve(lockName), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
            val lock = try {
                channel.tryLock()
            } catch (_: OverlappingFileLockException) {
                null
            } catch (_: java.io.IOException) {
                null
            }
            if (lock == null) {
                runCatching { channel.close() }
                return null
            }
            return SyncLock(channel, lock)
        }

        /** 带短暂等待的抢锁，防止同一时刻双线程读写丢更新。 */
        fun acquireBlocking(lockName: String = "lock", timeoutMs: Long = 5_000L): SyncLock? {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (true) {
                acquire(lockName)?.let { return it }
                if (System.currentTimeMillis() >= deadline) return null
                Thread.sleep(30L)
            }
        }
    }
}
