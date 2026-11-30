// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.desktop

import dev.yunluo.zheguang.core.DictionarySniffer
import dev.yunluo.zheguang.core.FuzzyPinyinRules
import dev.yunluo.zheguang.core.FuzzySchema
import dev.yunluo.zheguang.core.PinyinLexicon
import dev.yunluo.zheguang.core.QuickPhrases
import dev.yunluo.zheguang.core.SyncCrypto
import dev.yunluo.zheguang.core.SyncShards
import dev.yunluo.zheguang.core.UserDictRepository
import dev.yunluo.zheguang.core.UserWordEntry
import dev.yunluo.zheguang.core.UserWords
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64

/** 各条命令的实现。 */
object Cli {

    /** 桌面端会写到 user 目录的四个拼音方案。 */
    private val SCHEMAS = listOf(
        "zheguang_pinyin",
        "zheguang_flypy",
        "zheguang_ziranma",
        "zheguang_microsoft",
    )

    /** 快捷短语在表里的权重，压过普通用户词。 */
    private const val QUICK_PHRASE_WEIGHT = 100

    private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    /** 命令行用法。 */
    fun usage(): String = """
        用法：zheguang-sync <命令> [参数]

          init                    建目录并写默认配置
          import <文件...>         识别并导入外部词库 / 用户词库
          export [文件]            导出用户词库为 词<TAB>拼音<TAB>次数
          rime-import             把 rime 自己学的词并入用户词库
          rime-export             生成 rime 的 custom_phrase.txt 与 zheguang_synced.txt
          fuzzy <组id...|off>      生成模糊音补丁（默认四个拼音方案都写）
          quick-phrase [文件]      把快捷短语转成 rime 表（不给文件时读 stdin）
          config [键=值...]        查看或修改同步配置（密码写进去但不会回显）
          cloud-login [--user 账号] 登录云端同步账号并保存凭据（密码读 ZHEGUANG_SYNC_PASSWORD 或配置）
          cloud-register [--user 账号] 注册云端同步账号并登录
          cloud-logout            退出云端同步账号（保留云端备份）
          webdav-test             测试 WebDAV 连接与目录访问
          sync [--no-deploy]      三路合并同步词库和输入统计
          clipboard-push [-]      把系统剪贴板（或 stdin）推到云端/WebDAV
          clipboard-pull          从云端/WebDAV 拉取最新 1 条写入系统剪贴板
          clipboard-watch         常驻实时监听剪贴板收发（fcitx5 插件调用）
          status                  打印目录、词库条数与上次同步

        配置键：mode(none/webdav/cloud) auto clipboard cloud_url cloud_user cloud_password
               webdav_url webdav_user webdav_path webdav_password timeout_seconds cli_path

        目录：${Paths.home()}（可用 ZHEGUANG_HOME 改）
        配置：${Paths.syncConfigFile()}
    """.trimIndent()

    /* ---------------- init ---------------- */

    /** 建目录、写默认配置。 */
    fun init(out: (String) -> Unit): Int {
        Workspace.ensureLayout()
        val file = Paths.syncConfigFile()
        if (Files.isRegularFile(file)) {
            out("配置文件已存在，保留原样：$file")
        } else {
            SyncConfig.write(file, SyncConfig())
            out("已写默认配置：$file")
        }
        out("home   : ${Paths.home()}")
        out("shared : ${Paths.sharedDir()}")
        out("user   : ${Paths.userDir()}")
        out("data   : ${Paths.dataDir()}")
        out("配置里填好 mode / 服务器 / 账号以后就能 sync")
        return 0
    }

    /* ---------------- import ---------------- */

    /** 识别并导入外部词库。 */
    fun importFiles(args: List<String>, out: (String) -> Unit): Int {
        if (args.isEmpty()) throw IOException("要给至少一个文件")
        val repo = Workspace.repository()
        var failed = 0
        for (path in args) {
            val file = File(path)
            if (!file.isFile) {
                out("$path：文件不存在，跳过")
                failed++
                continue
            }
            val bytes = file.readBytes()
            val sniffed = DictionarySniffer.sniff(bytes, file.name)
            if (sniffed == null) {
                // 只有词、没有拼音的词表（THUOCL 那种 CSV）`:core` 收不了，这里用拼音表补
                val derived = pinyinLessEntries(bytes)
                if (derived.entries.isEmpty()) {
                    out("${file.name}：认不出格式，跳过")
                    failed++
                    continue
                }
                val added = repo.importEntries(derived.entries, replace = false)
                out("${file.name}：无拼音词表，${derived.entries.size} 条并入用户词库（手动词 ${added} 条）")
                if (derived.skipped > 0) out("${file.name}：${derived.skipped} 条推不出拼音，已跳过")
                continue
            }
            if (sniffed.entries.isEmpty()) {
                out("${file.name}：${sniffed.format}，里面没有可用的词条，跳过")
                failed++
                continue
            }
            if (sniffed.asUserWords) {
                val added = repo.importEntries(sniffed.entries, replace = false)
                out("${file.name}：${sniffed.format}，${sniffed.entries.size} 条并入用户词库（手动词 ${added} 条）")
            } else {
                val dictionary = repo.installEntries(dictionaryMeta(file), sniffed.entries)
                out("${file.name}：${sniffed.format}，作为词库 ${dictionary.id} 安装 ${dictionary.count} 条")
            }
        }
        return if (failed > 0) 1 else 0
    }

    /** 无拼音词表的兜底解析结果。 */
    private class DerivedWords(val entries: List<UserWordEntry>, val skipped: Int)

    /** 每行第一列当词，拼音按 `:core` 的拼音表推；推不出的跳过并计数。 */
    private fun pinyinLessEntries(bytes: ByteArray): DerivedWords {
        val text = runCatching { bytes.toString(Charsets.UTF_8) }.getOrNull()
            ?: return DerivedWords(emptyList(), 0)
        if (text.contains('�')) return DerivedWords(emptyList(), 0)
        val entries = ArrayList<UserWordEntry>()
        var skipped = 0
        for (line in text.removePrefix("﻿").lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val word = trimmed.split('\t', ',').firstOrNull()?.trim().orEmpty()
            // 只收中文词，英文与表头行不要
            if (word.isEmpty() || word.none { it.code >= 0x80 }) continue
            val pinyin = PinyinLexicon.pinyin(word)
            if (pinyin == null) {
                skipped++
                continue
            }
            entries.add(UserWordEntry(word, pinyin, 1))
        }
        return DerivedWords(UserWords.merge(entries), skipped)
    }

    /** 词库 id 与标题：文件名去掉后缀，非法字符换成横线。 */
    private fun dictionaryMeta(file: File): UserDictRepository.DictionaryMeta {
        val title = file.nameWithoutExtension.ifBlank { "imported" }
        val id = title
            .map { char -> if (char.isLetterOrDigit() || char in "._-") char else '-' }
            .joinToString("")
            .trim('-')
            .ifBlank { "imported" }
            .take(64)
        return UserDictRepository.DictionaryMeta(
            id = id,
            title = title,
            summary = "桌面端导入：${file.name}",
            license = "",
            source = UserDictRepository.SOURCE_IMPORT,
        )
    }

    /* ---------------- export ---------------- */

    /** 导出整份用户词库。 */
    fun export(args: List<String>, out: (String) -> Unit): Int {
        val text = Workspace.repository().userText()
        val target = args.firstOrNull()
        if (target == null) {
            print(text)
            return 0
        }
        val file = Path.of(target)
        Paths.writeText(file, text)
        out("已导出 ${text.lineSequence().count { it.isNotBlank() }} 条到 $file")
        return 0
    }

    /* ---------------- rime ---------------- */

    /** 把 rime 学到的词并进用户词库。 */
    fun rimeImport(out: (String) -> Unit): Int {
        RimeBridge.importFromRime(Workspace.repository(), out)
        return 0
    }

    /** 生成 rime 侧的两张表。 */
    fun rimeExport(out: (String) -> Unit): Int {
        RimeBridge.export(Workspace.repository(), out)
        return 0
    }

    /* ---------------- fuzzy ---------------- */

    /** 生成模糊音补丁。 */
    fun fuzzy(args: List<String>, out: (String) -> Unit): Int {
        if (args.isEmpty()) throw IOException("用法：fuzzy <组id...|off>，组 id 见 ${validFuzzyIds().joinToString(", ")}")
        if (args.size == 1 && args[0].equals("off", ignoreCase = true)) {
            for (schema in SCHEMAS) {
                val file = Paths.userDir().resolve("$schema${FuzzySchema.PATCH_SUFFIX}")
                if (Files.deleteIfExists(file)) out("已删掉 $file")
            }
            out("模糊音补丁已全部清掉")
            return 0
        }
        val unknown = args.filter { FuzzyPinyinRules.byId(it) == null }
        if (unknown.isNotEmpty()) {
            throw IOException("不认识的组 id：${unknown.joinToString(", ")}；可用：${validFuzzyIds().joinToString(", ")}")
        }
        val rules = FuzzySchema.algebraRules(args.toSet())
        if (rules.isEmpty()) throw IOException("没有生成任何规则")
        var written = 0
        for (schema in SCHEMAS) {
            val baseText = RimeBridge.readShared("$schema.schema.yaml")
            if (baseText == null) {
                out("找不到 ${Paths.sharedDir().resolve("$schema.schema.yaml")}，跳过 $schema")
                continue
            }
            val patch = FuzzySchema.patch(FuzzySchema.parseAlgebra(baseText), rules)
            RimeBridge.writePatch("$schema${FuzzySchema.PATCH_SUFFIX}", patch)
            written++
            out("已写 ${Paths.userDir().resolve("$schema${FuzzySchema.PATCH_SUFFIX}")}（${rules.size} 条规则）")
        }
        if (written > 0) out("改完记得重新部署一次 rime（zheguang-cli deploy）")
        return if (written > 0) 0 else 1
    }

    private fun validFuzzyIds(): List<String> = FuzzyPinyinRules.ALL.map { it.id }

    /* ---------------- quick-phrase ---------------- */

    /** 快捷短语转成 rime 表。 */
    fun quickPhrase(args: List<String>, out: (String) -> Unit): Int {
        val source = args.firstOrNull()
        val text = if (source == null) {
            System.`in`.readBytes().toString(Charsets.UTF_8)
        } else {
            val file = File(source)
            if (!file.isFile) throw IOException("$source 不存在")
            file.readText()
        }
        val phrases = QuickPhrases.decode(text)
        if (phrases.isEmpty()) {
            out("没有读到短语（格式是每条一行，「名称<TAB>内容」）")
            return 1
        }
        val words = ArrayList<ResolvedWord>()
        val rawRows = ArrayList<RimeRow>()
        var multiline = 0
        var noPinyin = 0
        for (phrase in phrases) {
            // rime 的文本表一行一条，内容带换行的短语写不进去
            if (phrase.text.contains('\n')) {
                multiline++
                continue
            }
            val word = RimeTables.cleanWord(phrase.text) ?: continue
            // 码取「名称」的拼音（打名称出内容），名称空着才退回内容自己的拼音
            val codeSource = phrase.title.ifBlank { word }
            val cleanCode = RimeTables.cleanWord(codeSource) ?: codeSource
            val syllables = RimeTables.syllablesOf(cleanCode)
            if (syllables != null) {
                words.add(ResolvedWord(word, syllables, QUICK_PHRASE_WEIGHT))
            } else if (phrase.title.isNotBlank() && cleanCode.all { it in 'a'..'z' || it in 'A'..'Z' }) {
                rawRows.add(RimeRow(word, cleanCode.lowercase(), QUICK_PHRASE_WEIGHT))
            } else {
                noPinyin++
            }
        }
        if (words.isEmpty() && rawRows.isEmpty()) {
            out("这些短语都推不出拼音，没有写表")
            return 1
        }
        val rows = RimeTables.userRows(words) + rawRows
        Paths.ensureDir(Paths.userDir())
        val file = Paths.userDir().resolve(RimeBridge.QUICK_PHRASE_FILE)
        // 表头里的 db 名不带 .txt
        Paths.writeText(file, RimeTables.text(RimeBridge.QUICK_PHRASE_FILE.removeSuffix(".txt"), rows))
        out("已写 $file（${rows.size} 行）")
        if (multiline > 0) out("有 $multiline 条短语带换行，rime 表装不下，已跳过")
        if (noPinyin > 0) out("有 $noPinyin 条短语推不出拼音，已跳过")
        out("这些短语也会并进 ${RimeBridge.PHRASE_FILE}，下次 rime-export 就带上")
        return 0
    }

    /* ---------------- config ---------------- */

    /** 查看或修改同步配置；密码只写不读。 */
    fun config(args: List<String>, out: (String) -> Unit): Int {
        Workspace.ensureLayout()
        val file = Paths.syncConfigFile()
        var current = SyncConfig.load(file)
        var changed = false
        for (arg in args) {
            val eq = arg.indexOf('=')
            if (eq <= 0) {
                out("跳过不识别的参数：$arg（要写成 键=值）")
                continue
            }
            val key = arg.take(eq).trim()
            val value = arg.substring(eq + 1).trim()
            current = when (key) {
                "mode" -> current.copy(mode = SyncMode.of(value))
                "cloud_url" -> current.copy(cloudUrl = value)
                "cloud_user" -> current.copy(cloudUser = value)
                "cloud_password" -> current.copy(cloudPassword = value)
                "webdav_url" -> current.copy(webdavUrl = value)
                "webdav_user" -> current.copy(webdavUser = value)
                "webdav_path" -> current.copy(webdavPath = value)
                "webdav_password" -> current.copy(webdavPassword = value)
                "timeout_seconds" -> current.copy(
                    timeoutSeconds = value.toIntOrNull() ?: current.timeoutSeconds,
                )
                "auto" -> current.copy(autoSync = value.trim().lowercase() in setOf("true", "1", "yes", "on"))
                "clipboard" -> current.copy(clipboardSync = value.trim().lowercase() in setOf("true", "1", "yes", "on"))
                "cli_path" -> current.copy(cliPath = value)
                else -> {
                    out("未知键：$key")
                    continue
                }
            }
            changed = true
        }
        if (changed) {
            SyncConfig.write(file, current)
            out("已写入 $file")
        }
        out("配置：$file")
        out("  模式      : ${current.mode.name.lowercase()}")
        out("  自动同步  : ${if (current.autoSync) "空闲时开" else "关"}")
        out("  同步剪贴板: ${if (current.clipboardSync) "开" else "关"}")
        out("  云端      : ${current.cloudUrl}（账号 ${current.cloudUser.ifBlank { "未填" }}，密码 ${masked(current.cloudPassword)}）")
        out("  WebDAV    : ${current.webdavUrl.ifBlank { "未填" }}（账号 ${current.webdavUser.ifBlank { "未填" }}，目录 ${current.webdavPath}，密码 ${masked(current.webdavPassword)}）")
        out("  超时      : ${current.timeoutSeconds} 秒")
        out("  rime 命令行: ${current.cliPath}")
        return 0
    }

    private fun masked(secret: String): String = if (secret.isBlank()) "未填" else "已设置"

    /* ---------------- cloud auth & webdav test ---------------- */

    private const val CLOUD_PASSWORD_MIN = 8

    private fun parseUserFlag(args: List<String>): String? {
        var i = 0
        while (i < args.size) {
            if (args[i] == "--user" && i + 1 < args.size) {
                return args[i + 1]
            }
            if (args[i].startsWith("--user=")) {
                return args[i].substringAfter("=")
            }
            i++
        }
        return args.firstOrNull { !it.startsWith("-") }
    }

    private fun validateCloudAccount(username: String, password: String) {
        val trimmed = username.trim()
        if (trimmed.isEmpty()) throw IOException("账号不能为空")
        if (trimmed.length > 64) throw IOException("账号太长")
        if (password.length < CLOUD_PASSWORD_MIN) throw IOException("密码至少 $CLOUD_PASSWORD_MIN 位")
    }

    /** 登录云端同步账号并保存会话与配置；账号不存在时不自动注册（与移动端一致）。 */
    fun cloudLogin(args: List<String>, out: (String) -> Unit): Int {
        Workspace.ensureLayout()
        return cloudLoginAt(
            configFile = Paths.syncConfigFile(),
            sessionFile = Paths.cloudSessionFile(),
            userArg = parseUserFlag(args),
            passwordOverride = System.getenv("ZHEGUANG_SYNC_PASSWORD")?.takeIf { it.isNotEmpty() },
            out = out,
        )
    }

    internal fun cloudLoginAt(
        configFile: Path,
        sessionFile: Path,
        userArg: String?,
        passwordOverride: String?,
        out: (String) -> Unit,
    ): Int {
        val current = SyncConfig.load(configFile)
        val name = (userArg ?: current.cloudUser).trim()
        val password = passwordOverride ?: current.cloudPassword
        validateCloudAccount(name, password)

        val cloudUrl = current.cloudUrl.trim().ifBlank { SyncConfig.DEFAULT_CLOUD_URL }
        if (cloudUrl.isBlank()) {
            throw IOException("未配置云端服务器地址，请先运行 zheguang-sync config cloud_url=<服务器地址>")
        }
        val client = CloudClient(cloudUrl, current.timeoutSeconds)
        val saltText = client.prelogin(name) ?: throw IOException("这个账号还没注册过")
        val salt = runCatching { Base64.getDecoder().decode(saltText) }
            .getOrElse { throw IOException("账号派生盐损坏") }
        val keys = SyncCrypto.deriveKeys(password, salt)
        val token = client.login(name, keys.authKey)

        val updated = current.copy(
            mode = SyncMode.CLOUD,
            cloudUrl = cloudUrl,
            cloudUser = name,
            cloudPassword = password,
        )
        SyncConfig.write(configFile, updated)
        val sessionText = buildString {
            appendLine("target=${updated.targetKey()}")
            appendLine("salt=$saltText")
            appendLine("token=$token")
        }
        Paths.writeText(sessionFile, sessionText, "rw-------")
        out("登录成功，账号 $name")
        return 0
    }

    /** 注册云端同步账号并保存会话与配置（与移动端一致）。 */
    fun cloudRegister(args: List<String>, out: (String) -> Unit): Int {
        Workspace.ensureLayout()
        return cloudRegisterAt(
            configFile = Paths.syncConfigFile(),
            sessionFile = Paths.cloudSessionFile(),
            userArg = parseUserFlag(args),
            passwordOverride = System.getenv("ZHEGUANG_SYNC_PASSWORD")?.takeIf { it.isNotEmpty() },
            out = out,
        )
    }

    internal fun cloudRegisterAt(
        configFile: Path,
        sessionFile: Path,
        userArg: String?,
        passwordOverride: String?,
        out: (String) -> Unit,
    ): Int {
        val current = SyncConfig.load(configFile)
        val name = (userArg ?: current.cloudUser).trim()
        val password = passwordOverride ?: current.cloudPassword
        validateCloudAccount(name, password)

        val cloudUrl = current.cloudUrl.trim().ifBlank { SyncConfig.DEFAULT_CLOUD_URL }
        if (cloudUrl.isBlank()) {
            throw IOException("未配置云端服务器地址，请先运行 zheguang-sync config cloud_url=<服务器地址>")
        }
        val client = CloudClient(cloudUrl, current.timeoutSeconds)
        val salt = SyncCrypto.newSalt()
        val saltText = Base64.getEncoder().encodeToString(salt)
        val keys = SyncCrypto.deriveKeys(password, salt)
        val token = client.register(name, saltText, keys.authKey)

        val updated = current.copy(
            mode = SyncMode.CLOUD,
            cloudUrl = cloudUrl,
            cloudUser = name,
            cloudPassword = password,
        )
        SyncConfig.write(configFile, updated)
        val sessionText = buildString {
            appendLine("target=${updated.targetKey()}")
            appendLine("salt=$saltText")
            appendLine("token=$token")
        }
        Paths.writeText(sessionFile, sessionText, "rw-------")
        out("注册成功，已登录 $name")
        return 0
    }

    /** 退出云端同步账号；清空密码、会话与基线，保留云端已有备份。 */
    fun cloudLogout(out: (String) -> Unit): Int {
        Workspace.ensureLayout()
        return cloudLogoutAt(
            configFile = Paths.syncConfigFile(),
            sessionFile = Paths.cloudSessionFile(),
            stateFile = Paths.syncStateFile(),
            baseBundle = Paths.baseBundle(),
            shardsDir = Paths.shardsDir(),
            out = out,
        )
    }

    internal fun cloudLogoutAt(
        configFile: Path,
        sessionFile: Path,
        stateFile: Path,
        baseBundle: Path,
        shardsDir: Path,
        out: (String) -> Unit,
    ): Int {
        val current = SyncConfig.load(configFile)
        SyncConfig.write(configFile, current.copy(cloudPassword = ""))
        Files.deleteIfExists(sessionFile)
        Files.deleteIfExists(baseBundle)
        val shards = shardsDir.toFile()
        if (shards.exists()) shards.deleteRecursively()
        SyncStateStore(stateFile).load().reset("")
        out("已退出云端账号，已有备份不会被删除")
        return 0
    }

    /** 测试 WebDAV 连通性与目录列表（与移动端一致）。 */
    fun webdavTest(out: (String) -> Unit): Int {
        return webdavTestAt(
            configFile = Paths.syncConfigFile(),
            passwordOverride = System.getenv("ZHEGUANG_SYNC_PASSWORD")?.takeIf { it.isNotEmpty() },
            out = out,
        )
    }

    internal fun webdavTestAt(
        configFile: Path,
        passwordOverride: String?,
        out: (String) -> Unit,
    ): Int {
        val cfg = SyncConfig.load(configFile)
        val url = cfg.webdavUrl.trim()
        val user = cfg.webdavUser.trim()
        val password = passwordOverride ?: cfg.webdavPassword
        if (url.isEmpty() || user.isEmpty() || password.isEmpty()) {
            throw IOException("先填服务器、用户名和密码")
        }
        val client = WebDavClient(
            baseUrl = url,
            username = user,
            password = password,
            rootPath = cfg.webdavPath,
            timeoutSeconds = cfg.timeoutSeconds,
        )
        client.ensureRoot()
        val entries = client.list("")
        out("连接成功，目录里有 ${entries.size} 项")
        return 0
    }

    /* ---------------- sync ---------------- */

    /** 三路合并同步；`--no-deploy` 时只写词表，部署交给调用方（输入法插件）。 */
    fun sync(args: List<String>, out: (String) -> Unit): Int {
        val deploy = "--no-deploy" !in args
        val lock = SyncLock.acquire()
        if (lock == null) {
            out("另一个同步正在跑，这一轮跳过")
            return 1
        }
        val repo = Workspace.repository()
        val statsRepo = Workspace.statsRepository()
        return lock.use {
            SyncService(Workspace.config(), repo, statsRepo, Workspace.state(), out, deploy).run()
        }
    }

    /* ---------------- clipboard ---------------- */

    /** 上传系统剪贴板（传 `-` 时从 stdin 读，避免再起一次读取子进程）。 */
    fun clipboardPush(args: List<String>, out: (String) -> Unit): Int {
        val text = if ("-" in args) {
            System.`in`.readBytes().toString(Charsets.UTF_8)
        } else {
            null
        }
        val lock = SyncLock.acquire("clipboard.lock") ?: return 0
        return lock.use {
            ClipboardSyncService(Workspace.config(), out).push(text)
        }
    }

    /** 拉取远端最新 1 条其他设备复制的记录并写入系统剪贴板。 */
    fun clipboardPull(out: (String) -> Unit): Int {
        val lock = SyncLock.acquire("clipboard.lock") ?: return 0
        return lock.use {
            ClipboardSyncService(Workspace.config(), out).pull()
        }
    }

    /** 常驻实时同步剪贴板：云端走长轮询，WebDAV 走条件 304 轮询，stdin 收 PUSH 信号。 */
    fun clipboardWatch(out: (String) -> Unit): Int =
        ClipboardSyncService(Workspace.config(), out).watch()

    /* ---------------- status ---------------- */

    /** 打印目录、词库条数、同步状态。 */
    fun status(out: (String) -> Unit): Int {
        val repo = Workspace.repository()
        val statsRepo = Workspace.statsRepository()
        val summary = repo.summary()
        val config = Workspace.config()
        val state = Workspace.state()
        out("home   : ${Paths.home()}")
        out("shared : ${Paths.sharedDir()}")
        out("user   : ${Paths.userDir()}")
        out("data   : ${Paths.dataDir()}")
        out("配置   : ${Paths.syncConfigFile()}")
        out("手动词 ${summary.manual} 条、学习词 ${summary.learned} 条")
        out("导入的用户词库 ${summary.imported} 份 / ${summary.importedWords} 条")
        out("词库 ${summary.dictionaries} 份（启用 ${summary.enabledDictionaries}）/ ${summary.dictionaryWords} 条")
        out("用户词库合计 ${repo.userEntries().size} 条")
        out("输入统计 ${statsRepo.dates().size} 天 / 累计 ${statsRepo.totalCommitted()} 字")
        out("同步模式 ${config.mode.name.lowercase()}" + if (config.mode == SyncMode.NONE) "" else "（${config.url}）")
        if (state.lastAt > 0) {
            out("上次同步 ${formatTime(state.lastAt)}：${state.lastResult}")
        } else {
            out("上次同步 还没有同步过")
        }
        val base = Paths.baseBundle()
        if (Files.isRegularFile(base)) {
            val fingerprint = runCatching {
                Files.newInputStream(base).use(SyncShards::readAuto).manifest.fingerprint()
            }.getOrNull()
            out("基线   : $base" + (fingerprint?.let { "（${it.take(12)}）" } ?: "（读不出来）"))
        } else {
            out("基线   : 还没有（还没同步过）")
        }
        out("rime 表：${tableSummary()}")
        return 0
    }

    /** rime 表文件的行数摘要。 */
    private fun tableSummary(): String {
        val names = listOf(
            RimeBridge.PHRASE_FILE,
            RimeBridge.USER_WORDS_FILE,
            RimeBridge.QUICK_PHRASE_FILE,
        )
        return names.joinToString("、") { name ->
            val file = Paths.userDir().resolve(name)
            if (Files.isRegularFile(file)) {
                val rows = Files.readAllLines(file, Charsets.UTF_8)
                    .count { it.isNotBlank() && !it.startsWith("#") }
                "$name $rows 行"
            } else {
                "$name 没有"
            }
        }
    }

    private fun formatTime(millis: Long): String =
        Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(TIME)
}
