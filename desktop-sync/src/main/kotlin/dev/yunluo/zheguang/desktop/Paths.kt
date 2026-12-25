// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.desktop

import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** 桌面端目录约定，与 `linux/src/core/paths.h` 保持一致。 */
object Paths {

    val isWindows: Boolean =
        System.getProperty("os.name", "").startsWith("Windows", ignoreCase = true)

    private fun env(name: String): String? = System.getenv(name)?.takeIf { it.isNotBlank() }

    /** 用户主目录。 */
    private fun userHome(): Path = Path.of(env("HOME") ?: System.getProperty("user.home"))

    internal fun resolveHome(
        windows: Boolean,
        envLookup: (String) -> String?,
        userHomePath: Path,
    ): Path {
        envLookup("ZHEGUANG_HOME")?.takeIf { it.isNotBlank() }?.let {
            return Path.of(it).toAbsolutePath()
        }
        return if (windows) {
            envLookup("APPDATA")?.takeIf { it.isNotBlank() }?.let { Path.of(it).resolve("ZheGuang") }
                ?: userHomePath.resolve("AppData").resolve("Roaming").resolve("ZheGuang")
        } else {
            Path.of(envLookup("XDG_DATA_HOME")?.takeIf { it.isNotBlank() } ?: userHomePath.resolve(".local/share").toString())
                .resolve("zheguang")
        }
    }

    internal fun resolveConfigDir(
        windows: Boolean,
        envLookup: (String) -> String?,
        homePath: Path,
        userHomePath: Path,
    ): Path =
        if (windows) {
            homePath.resolve("config")
        } else {
            Path.of(envLookup("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() } ?: userHomePath.resolve(".config").toString())
                .resolve("zheguang")
        }

    /** 数据根目录：$ZHEGUANG_HOME > %APPDATA%\ZheGuang (Windows) / $XDG_DATA_HOME/zheguang (Linux)。 */
    fun home(): Path = resolveHome(isWindows, ::env, userHome())

    /** rime 随包资源。 */
    fun sharedDir(): Path = home().resolve("shared")

    /** rime 用户目录。 */
    fun userDir(): Path = home().resolve("user")

    /** 应用数据根目录。 */
    fun dataDir(): Path = home().resolve("data")

    /** 配置根目录：<home>\config (Windows) / $XDG_CONFIG_HOME/zheguang (Linux)。 */
    fun configDir(): Path = resolveConfigDir(isWindows, ::env, home(), userHome())

    /** 同步配置文件。 */
    fun syncConfigFile(): Path = configDir().resolve("sync.conf")

    /** 输入法主配置文件（含 `blocked_words` 等开关）。 */
    fun settingsFile(): Path = configDir().resolve("settings.conf")

    /** 快捷短语文件（`phrases.tsv`）。 */
    fun quickPhrasesFile(): Path = configDir().resolve("phrases.tsv")

    /** 用户词库（手动词、学习词、导入的用户词库）的存放目录。 */
    fun userDictRoot(): Path = dataDir().resolve("userdict")

    /** 中文词对文件（桌面端标准路径 `<userdict>/word_pairs_zh.tsv`）。 */
    fun wordPairsZhFile(): Path = userDictRoot().resolve("word_pairs_zh.tsv")

    /** 英文学习词文件（`<userdict>/english_learned.tsv`）。 */
    fun englishLearnedFile(): Path = userDictRoot().resolve("english_learned.tsv")

    /** 近期使用热词时间戳文件（`<userdict>/learned_recent.tsv`）。 */
    fun learnedRecentFile(): Path = userDictRoot().resolve("learned_recent.tsv")

    /** 兼容桌面端 `word_pairs_zh.tsv` 与 Android `word_pairs/zh.tsv` 读取路径。 */
    fun resolveWordPairsZhReadPath(userDictRoot: Path, dataDir: Path): Path {
        val desktop = userDictRoot.resolve("word_pairs_zh.tsv")
        if (Files.isRegularFile(desktop)) return desktop
        val androidInUd = userDictRoot.resolve("word_pairs").resolve("zh.tsv")
        if (Files.isRegularFile(androidInUd)) return androidInUd
        val androidInData = dataDir.resolve("word_pairs").resolve("zh.tsv")
        if (Files.isRegularFile(androidInData)) return androidInData
        return desktop
    }

    /** 输入统计的存放目录（与 linux/src/core/paths.cpp 的 typingStatsDir 对齐）。 */
    fun typingStatsRoot(): Path = dataDir().resolve("typing_stats")

    /** 持久化本机设备 ID 文件（与桌面输入法及设置端共用 `<home>/data/device_id.txt`）。 */
    fun deviceIdFile(): Path = dataDir().resolve("device_id.txt")

    /** 读取或生成持久化本机设备 ID，与 `clipboard.properties` 保持一致。 */
    fun persistentDeviceId(): String {
        val file = deviceIdFile()
        if (Files.isRegularFile(file)) {
            val existing = runCatching { Files.readString(file, Charsets.UTF_8) }.getOrDefault("")
                .replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim().take(48).trim()
            if (existing.isNotEmpty()) return existing
        }
        val clipFile = clipboardStateFile()
        if (Files.isRegularFile(clipFile)) {
            val found = runCatching {
                Files.readAllLines(clipFile, Charsets.UTF_8)
                    .mapNotNull { line ->
                        val idx = line.indexOf('=')
                        if (idx > 0 && line.take(idx).trim() == "device_id") {
                            line.substring(idx + 1).replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim().take(48).trim()
                        } else {
                            null
                        }
                    }
                    .firstOrNull { it.isNotEmpty() }
            }.getOrNull()
            if (!found.isNullOrEmpty()) {
                runCatching { writeText(file, "$found\n") }
                return found
            }
        }
        val prefix = if (isWindows) "win-" else "linux-"
        val generated = prefix + java.util.UUID.randomUUID().toString().take(8)
        runCatching { writeText(file, "$generated\n") }
        return generated
    }

    /** 同步状态与基线。 */
    fun syncDir(): Path = dataDir().resolve("sync")

    /** 上次同步完的基线清单包。 */
    fun baseBundle(): Path = syncDir().resolve("base.zgsync")

    /** 基线分片目录。 */
    fun shardsDir(): Path = syncDir().resolve("shards")

    /** 单个基线分片文件。 */
    fun shardFile(shardId: String): Path =
        shardsDir().resolve(dev.yunluo.zheguang.core.SyncShards.shardFileName(shardId))

    /** 同步状态文件。 */
    fun syncStateFile(): Path = syncDir().resolve("state.properties")

    /** 剪贴板同步状态文件。 */
    fun clipboardStateFile(): Path = syncDir().resolve("clipboard.properties")

    /** 本机最新 1 条待上传剪贴板缓存。 */
    fun clipboardLocalFile(): Path = syncDir().resolve("clipboard_local.zgclip")

    /** 最近一次从远端拉取/合并的剪贴板完整状态（保留条目与删除墓碑）。 */
    fun clipboardRemoteFile(): Path = syncDir().resolve("clipboard_remote.zgclip")

    /** 词库自动同步缓存的云端登录凭证（与 state.properties 分开写，避免误触成功时间戳）。 */
    fun cloudSessionFile(): Path = syncDir().resolve("cloud_session.properties")

    /** 逐级建目录，已存在不算错。 */
    fun ensureDir(path: Path): Path {
        Files.createDirectories(path)
        return path
    }

    /** 整份写文件，父目录自动建；[mode] 给了就设成该权限（例如 0600）。 */
    fun writeText(file: Path, text: String, mode: String? = null) {
        file.parent?.let { Files.createDirectories(it) }
        val temp = Files.createTempFile(file.parent, file.fileName.toString(), ".tmp")
        Files.writeString(temp, text, Charsets.UTF_8)
        if (mode != null) runCatching { setMode(temp, mode) }
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
    }

    /** 改文件权限（NTFS 等非 POSIX 文件系统自动跳过）。 */
    fun setMode(file: Path, mode: String) {
        if (!file.fileSystem.supportedFileAttributeViews().contains("posix")) return
        val permissions = java.nio.file.attribute.PosixFilePermissions.fromString(mode)
        Files.setPosixFilePermissions(file, permissions)
    }
}
