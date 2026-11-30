// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.desktop

import dev.yunluo.zheguang.core.TypingStatsRepository
import dev.yunluo.zheguang.core.UserDictRepository

/** 目录、配置、词库与同步状态的装配。 */
object Workspace {

    /** 建出全部目录。 */
    fun ensureLayout() {
        listOf(
            Paths.home(),
            Paths.sharedDir(),
            Paths.userDir(),
            Paths.dataDir(),
            Paths.userDictRoot(),
            Paths.typingStatsRoot(),
            Paths.syncDir(),
            Paths.configDir(),
        ).forEach { Paths.ensureDir(it) }
    }

    /** 用户词库仓库，落在 `data/userdict`。 */
    fun repository(): UserDictRepository {
        Paths.ensureDir(Paths.userDictRoot())
        return UserDictRepository(Paths.userDictRoot().toFile())
    }

    /** 输入统计仓库，落在 `data/typing_stats`。 */
    fun statsRepository(): TypingStatsRepository {
        Paths.ensureDir(Paths.typingStatsRoot())
        return TypingStatsRepository(Paths.typingStatsRoot().toFile())
    }

    /** 读 `sync.conf`。 */
    fun config(): SyncConfig = SyncConfig.load(Paths.syncConfigFile())

    /** 读同步状态。 */
    internal fun state(): SyncStateStore = SyncStateStore(Paths.syncStateFile()).load()

    /** 同步包里记的设备名。 */
    fun deviceName(): String {
        val user = System.getProperty("user.name").orEmpty()
        val host = runCatching { java.net.InetAddress.getLocalHost().hostName }.getOrNull().orEmpty()
        return listOf(user, host).filter { it.isNotBlank() }.joinToString("@").ifBlank { "desktop" }
    }
}
