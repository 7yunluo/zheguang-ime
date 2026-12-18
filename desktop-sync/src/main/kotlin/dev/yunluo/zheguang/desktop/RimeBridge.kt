// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.desktop

import dev.yunluo.zheguang.core.RimeUserDb
import dev.yunluo.zheguang.core.SyncMerge
import dev.yunluo.zheguang.core.UserDictRepository
import dev.yunluo.zheguang.core.UserWordEntry
import java.io.File

/**
 * 桌面端 rime 与用户词库之间的来回。
 *
 * 读 rime 自己的 userdb 把学到的词收进用户词库，反过来再把用户词库写成 rime 的文本表。
 */
object RimeBridge {

    /** 写进 `user/` 的自定义短语表。 */
    const val PHRASE_FILE = "custom_phrase.txt"

    /** 写进 `user/` 的用户词表。 */
    const val USER_WORDS_FILE = "zheguang_synced.txt"

    /** 写进 `user/` 的快捷短语表。 */
    const val QUICK_PHRASE_FILE = "quick_phrase.txt"

    /** rime 自己学词的默认用户词典目录名。 */
    private const val USER_DB_SUFFIX = ".userdb"

    private val DB_FILE_SUFFIXES = setOf("ldb", "sst", "log")

    /** rime 部署出来的 userdb 目录。 */
    fun userDbDirs(): List<File> {
        val root = Paths.userDir().toFile()
        if (!root.isDirectory) return emptyList()
        return root.listFiles()
            .orEmpty()
            .filter { it.isDirectory && it.name.endsWith(USER_DB_SUFFIX) }
            .sortedBy { it.name }
    }

    /** 把 rime 学到的词并进学习词层；返回新增条数，同一词取较大的次数。 */
    fun importFromRime(repo: UserDictRepository, out: (String) -> Unit): Int {
        val dirs = userDbDirs()
        if (dirs.isEmpty()) {
            out("没有找到 rime 用户词典目录：${Paths.userDir()}/zheguang_user$USER_DB_SUFFIX")
            return 0
        }
        val entries = ArrayList<dev.yunluo.zheguang.core.UserWordEntry>()
        for (dir in dirs) {
            val files = dir.walkTopDown()
                .filter { it.isFile && it.extension.lowercase() in DB_FILE_SUFFIXES }
                .sortedBy { it.name }
                .mapNotNull { file ->
                    runCatching { RimeUserDb.File(file.name, file.readBytes()) }.getOrNull()
                }
                .toList()
            if (files.isEmpty()) continue
            entries.addAll(RimeUserDb.entries(files))
        }
        if (entries.isEmpty()) {
            out("rime 用户词典里没有可导入的中文词")
            return 0
        }
        val currentLearned = repo.learnedEntries().sortedWith(compareBy({ it.pinyin }, { it.word }))
        val merged = SyncMerge.mergeEntries(
            base = emptyList(),
            local = currentLearned,
            remote = entries,
        )
        if (merged == currentLearned) {
            out("rime 用户词典里的词都已收录（${entries.size} 条）")
            return 0
        }
        repo.saveLearnedEntries(merged)
        val added = (merged.size - currentLearned.size).coerceAtLeast(0)
        out("rime 用户词典并入学习词 ${merged.size} 条（新增 $added 条）")
        return added
    }

    /**
     * 过滤导出到 Rime 表的词条：
     * - `custom_phrase` 不导出单字，避免导入/学习词库里的生僻单字抢占主词库首选；
     * - `zheguang_synced` 仅保留多字词与显式手动添加的单字，自动学习单字与导入词库单字不导出抢位。
     */
    internal fun filterExportEntries(
        entries: List<UserWordEntry>,
        manualEntries: List<UserWordEntry>,
    ): Pair<List<UserWordEntry>, List<UserWordEntry>> {
        val manualKeys = HashSet<String>(manualEntries.size * 2)
        for (entry in manualEntries) {
            manualKeys.add("${entry.word.trim()}\t${entry.pinyin.trim()}")
        }
        val phraseEntries = ArrayList<UserWordEntry>(entries.size)
        val userEntries = ArrayList<UserWordEntry>(entries.size)
        for (entry in entries) {
            val trimmed = entry.word.trim()
            val single = trimmed.codePointCount(0, trimmed.length) <= 1
            if (!single) {
                phraseEntries.add(entry)
                userEntries.add(entry)
            } else if ("$trimmed\t${entry.pinyin.trim()}" in manualKeys) {
                userEntries.add(entry)
            }
        }
        return phraseEntries to userEntries
    }

    /** 生成 rime 侧的文本表；返回写的行数。 */
    fun export(repo: UserDictRepository, out: (String) -> Unit): Int {
        val entries = repo.userEntries()
        val (phraseEntries, userEntries) = filterExportEntries(entries, repo.baseEntries())
        val phraseResolved = RimeTables.resolve(phraseEntries)
        val userResolved = RimeTables.resolve(userEntries)
        if (entries.isEmpty() && !java.nio.file.Files.isRegularFile(Paths.userDir().resolve(QUICK_PHRASE_FILE))) {
            out("用户词库里没有能写进 rime 表的词")
            return 0
        }
        Paths.ensureDir(Paths.userDir())
        // 快捷短语并进自定义短语表：这一槽位是实测能生效的那条路
        val quickRows = quickPhraseRows()
        val phraseRows = RimeTables.phraseRows(phraseResolved.words) + quickRows
        val userRows = RimeTables.userRows(userResolved.words)
        Paths.writeText(
            Paths.userDir().resolve(PHRASE_FILE),
            RimeTables.text("custom_phrase", phraseRows),
        )
        Paths.writeText(
            Paths.userDir().resolve(USER_WORDS_FILE),
            RimeTables.text("zheguang_synced", userRows),
        )
        out(
            "已写 ${Paths.userDir().resolve(PHRASE_FILE)}（${phraseRows.size} 行，其中快捷短语 ${quickRows.size} 行）与 " +
                "${Paths.userDir().resolve(USER_WORDS_FILE)}（${userRows.size} 行）",
        )
        if (userResolved.skipped > 0) out("有 ${userResolved.skipped} 条推不出拼音，已跳过")
        return phraseRows.size + userRows.size
    }

    /** 读回快捷短语表里的行，并进自定义短语表。 */
    private fun quickPhraseRows(): List<RimeRow> {
        val file = Paths.userDir().resolve(QUICK_PHRASE_FILE)
        if (!java.nio.file.Files.isRegularFile(file)) return emptyList()
        return java.nio.file.Files.readAllLines(file, Charsets.UTF_8).mapNotNull { line ->
            if (line.isBlank() || line.startsWith("#")) return@mapNotNull null
            val fields = line.split('\t')
            if (fields.size < 3) return@mapNotNull null
            val weight = fields[2].trim().toIntOrNull() ?: return@mapNotNull null
            RimeRow(fields[0], fields[1], weight)
        }
    }

    /** 在 Windows 上优先找同目录或 Program Files\ZheGuang 下的 zheguang-cli.exe。 */
    internal fun resolveCliPath(cliPath: String): String {
        if (!Paths.isWindows) return cliPath
        if (cliPath.contains('/') || cliPath.contains('\\')) return cliPath
        val names = if (cliPath.endsWith(".exe", ignoreCase = true)) {
            listOf(cliPath)
        } else {
            listOf("$cliPath.exe", cliPath)
        }
        val searchDirs = ArrayList<java.nio.file.Path>()
        ProcessHandle.current().info().command().orElse(null)?.let { cmd ->
            java.nio.file.Path.of(cmd).parent?.let { searchDirs.add(it) }
        }
        System.getenv("ProgramFiles")?.takeIf { it.isNotBlank() }?.let { pf ->
            searchDirs.add(java.nio.file.Path.of(pf, "ZheGuang"))
        }
        for (dir in searchDirs) {
            for (name in names) {
                val candidate = dir.resolve(name)
                if (java.nio.file.Files.isRegularFile(candidate)) {
                    return candidate.toString()
                }
            }
        }
        return cliPath
    }

    /** 让 rime 重新部署；找不到命令行时打印提示跳过。 */
    fun deploy(cliPath: String, out: (String) -> Unit): Boolean {
        val resolvedCli = resolveCliPath(cliPath)
        val result = runCatching {
            ProcessBuilder(resolvedCli, "deploy")
                .redirectErrorStream(true)
                .start()
                .also { process -> process.inputStream.copyTo(System.out) }
                .waitFor()
        }
        val code = result.getOrNull()
        return when {
            code == null || code != 0 -> {
                out("没跑成 `$resolvedCli deploy`（${result.exceptionOrNull()?.message ?: "退出码 $code"}），稍后手动部署一次")
                false
            }
            else -> {
                out("已调用 `$resolvedCli deploy`")
                true
            }
        }
    }

    /** 读一份 yaml，读不到时返回 null。 */
    fun readShared(name: String): String? {
        val file = Paths.sharedDir().resolve(name)
        if (!java.nio.file.Files.isRegularFile(file)) return null
        return runCatching { java.nio.file.Files.readString(file, Charsets.UTF_8) }.getOrNull()
    }

    /** 写一份补丁文件；内容为 null 时删掉它。 */
    fun writePatch(name: String, content: String?) {
        val file = Paths.userDir().resolve(name)
        if (content == null) {
            java.nio.file.Files.deleteIfExists(file)
            return
        }
        Paths.ensureDir(Paths.userDir())
        Paths.writeText(file, content)
    }
}
