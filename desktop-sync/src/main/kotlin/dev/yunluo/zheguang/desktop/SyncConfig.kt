// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.desktop

import dev.yunluo.zheguang.core.EditionConfig
import java.nio.file.Files
import java.nio.file.Path

/** 同步模式。 */
enum class SyncMode {
    NONE,
    WEBDAV,
    CLOUD,
    ;

    companion object {
        /** 认不出的写法按关闭处理。 */
        fun of(value: String): SyncMode = when (value.trim().lowercase()) {
            "webdav" -> WEBDAV
            "cloud" -> CLOUD
            else -> NONE
        }
    }
}

/**
 * 同步配置（`sync.conf`，`key=value`，0600）。
 *
 * 密码可以直接写在文件里，也可以用环境变量 `ZHEGUANG_SYNC_PASSWORD` 传，后者优先。
 */
data class SyncConfig(
    val mode: SyncMode = SyncMode.NONE,
    val autoSync: Boolean = true,
    val clipboardSync: Boolean = false,
    val webdavUrl: String = "",
    val webdavUser: String = "",
    val webdavPath: String = DEFAULT_WEBDAV_PATH,
    val webdavPassword: String = "",
    val cloudUrl: String = DEFAULT_CLOUD_URL,
    val cloudUser: String = "",
    val cloudPassword: String = "",
    val timeoutSeconds: Int = DEFAULT_TIMEOUT_SECONDS,
    val cliPath: String = DEFAULT_CLI,
) {

    /** 实际用的密码。 */
    val password: String
        get() = when (mode) {
            SyncMode.WEBDAV -> envPassword() ?: webdavPassword
            SyncMode.CLOUD -> envPassword() ?: cloudPassword
            SyncMode.NONE -> ""
        }

    /** 账号名。 */
    val user: String
        get() = if (mode == SyncMode.WEBDAV) webdavUser else cloudUser

    /** 服务器地址。 */
    val url: String
        get() = if (mode == SyncMode.WEBDAV) webdavUrl else cloudUrl

    /** 换目录 / 换账号时旧基线不能再拿来合并新远端。 */
    fun targetKey(): String = when (mode) {
        SyncMode.NONE -> ""
        SyncMode.WEBDAV -> "webdav|${webdavUrl.trimEnd('/')}|${webdavPath.trim('/')}|$webdavUser"
        SyncMode.CLOUD -> "cloud|${cloudUrl.trimEnd('/')}|$cloudUser"
    }

    companion object {
        /** 云端默认入口（开源版为空串，自用版由编译期注入）。 */
        val DEFAULT_CLOUD_URL: String get() = EditionConfig.CLOUD_SYNC_URL

        /** WebDAV 默认子目录。 */
        const val DEFAULT_WEBDAV_PATH = "zheguang"

        /** 默认超时秒数。 */
        const val DEFAULT_TIMEOUT_SECONDS = 60

        /** 默认找的 rime 命令行。 */
        val DEFAULT_CLI: String = if (Paths.isWindows) "zheguang-cli.exe" else "zheguang-cli"

        private const val ENV_PASSWORD = "ZHEGUANG_SYNC_PASSWORD"

        private fun envPassword(): String? =
            System.getenv(ENV_PASSWORD)?.takeIf { it.isNotBlank() }

        /** 认不出的写法用兜底值。 */
        private fun toBool(value: String?, fallback: Boolean): Boolean = when (value?.trim()?.lowercase()) {
            "true", "1", "yes", "on" -> true
            "false", "0", "no", "off" -> false
            else -> fallback
        }

        /** 读配置；文件不存在时给默认值。 */
        fun load(file: Path): SyncConfig {
            if (!Files.isRegularFile(file)) return SyncConfig()
            val values = HashMap<String, String>()
            Files.readAllLines(file, Charsets.UTF_8).forEach { line ->
                val trimmed = line.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach
                val index = trimmed.indexOf('=')
                if (index <= 0) return@forEach
                values[trimmed.take(index).trim()] = trimmed.substring(index + 1).trim()
            }
            val defaults = SyncConfig()
            return SyncConfig(
                mode = SyncMode.of(values["mode"] ?: ""),
                autoSync = toBool(values["auto"], defaults.autoSync),
                clipboardSync = toBool(values["clipboard"], defaults.clipboardSync),
                webdavUrl = values["webdav_url"] ?: defaults.webdavUrl,
                webdavUser = values["webdav_user"] ?: defaults.webdavUser,
                webdavPath = values["webdav_path"] ?: defaults.webdavPath,
                webdavPassword = values["webdav_password"] ?: defaults.webdavPassword,
                cloudUrl = values["cloud_url"] ?: defaults.cloudUrl,
                cloudUser = values["cloud_user"] ?: defaults.cloudUser,
                cloudPassword = values["cloud_password"] ?: defaults.cloudPassword,
                timeoutSeconds = values["timeout_seconds"]?.toIntOrNull() ?: defaults.timeoutSeconds,
                cliPath = values["cli_path"]?.takeIf { it.isNotBlank() } ?: defaults.cliPath,
            )
        }

        /** 写配置并设成 0600。 */
        fun write(file: Path, config: SyncConfig) {
            val text = buildString {
                appendLine("# 晢珖桌面端同步配置，0600")
                appendLine("# 同步模式：none / webdav / cloud")
                appendLine("mode=${config.mode.name.lowercase()}")
                appendLine("# 空闲时自动同步（输入法插件在没打字的时候跑）")
                appendLine("auto=${if (config.autoSync) "true" else "false"}")
                appendLine("# 跨设备同步剪贴板")
                appendLine("clipboard=${if (config.clipboardSync) "true" else "false"}")
                appendLine("# WebDAV 服务器地址、账号与子目录")
                appendLine("webdav_url=${config.webdavUrl}")
                appendLine("webdav_user=${config.webdavUser}")
                appendLine("webdav_path=${config.webdavPath}")
                appendLine("webdav_password=${config.webdavPassword}")
                appendLine("# 云端同步服务地址与账号")
                appendLine("cloud_url=${config.cloudUrl}")
                appendLine("cloud_user=${config.cloudUser}")
                appendLine("cloud_password=${config.cloudPassword}")
                appendLine("# 单次同步的网络超时秒数")
                appendLine("timeout_seconds=${config.timeoutSeconds}")
                appendLine("# rime 命令行，同步完用它部署")
                appendLine("cli_path=${config.cliPath}")
            }
            Paths.writeText(file, text, "rw-------")
        }
    }
}
