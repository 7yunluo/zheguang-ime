// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.desktop

import dev.yunluo.zheguang.core.EnglishLearnedEntry
import dev.yunluo.zheguang.core.QuickPhrase
import dev.yunluo.zheguang.core.QuickPhrases
import dev.yunluo.zheguang.core.RecentWordEntry
import dev.yunluo.zheguang.core.SyncManifest
import dev.yunluo.zheguang.core.SyncShards
import dev.yunluo.zheguang.core.WordPairEntry
import java.nio.file.Files
import java.nio.file.Path

/**
 * 桌面端 Sync v2.1 个人智能数据本地仓库。
 *
 * 读写：
 * - `word_pairs_zh.tsv`（兼容 Android `word_pairs/zh.tsv`）
 * - `english_learned.tsv`（保留精确大小写与词频）
 * - `learned_recent.tsv`（近期字词秒级时间戳）
 * - `settings.conf` 中的 `blocked_words=...`（无损保留其余配置行）
 * - `phrases.tsv`（快捷短语）
 *
 * 隐私边界：`app_words`、`app_modes.tsv` 与完整剪贴板历史始终仅留在本机。
 */
internal class PersonalIntelRepository(
    private val userDictRoot: Path,
    private val dataDir: Path,
    private val configDir: Path,
) {

    fun readPairsZh(): List<WordPairEntry> {
        val file = Paths.resolveWordPairsZhReadPath(userDictRoot, dataDir)
        if (!Files.isRegularFile(file)) return emptyList()
        return runCatching { SyncShards.parseWordPairs(Files.readString(file, Charsets.UTF_8)) }
            .getOrDefault(emptyList())
    }

    fun writePairsZh(entries: List<WordPairEntry>) {
        Paths.writeText(userDictRoot.resolve("word_pairs_zh.tsv"), SyncShards.formatWordPairs(entries))
    }

    fun readEnLearned(): List<EnglishLearnedEntry> {
        val file = userDictRoot.resolve("english_learned.tsv")
        if (!Files.isRegularFile(file)) return emptyList()
        return runCatching { SyncShards.parseEnglishLearned(Files.readString(file, Charsets.UTF_8)) }
            .getOrDefault(emptyList())
    }

    fun writeEnLearned(entries: List<EnglishLearnedEntry>) {
        Paths.writeText(userDictRoot.resolve("english_learned.tsv"), SyncShards.formatEnglishLearned(entries))
    }

    fun readRecent(): List<RecentWordEntry> {
        val file = userDictRoot.resolve("learned_recent.tsv")
        if (!Files.isRegularFile(file)) return emptyList()
        return runCatching { SyncShards.parseRecentWords(Files.readString(file, Charsets.UTF_8)) }
            .getOrDefault(emptyList())
    }

    fun writeRecent(entries: List<RecentWordEntry>) {
        Paths.writeText(userDictRoot.resolve("learned_recent.tsv"), SyncShards.formatRecentWords(entries))
    }

    fun readBlocked(): List<String> {
        val file = configDir.resolve("settings.conf")
        if (!Files.isRegularFile(file)) return emptyList()
        val raw = runCatching { Files.readString(file, Charsets.UTF_8) }.getOrDefault("")
        for (line in raw.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith('#')) continue
            val eq = trimmed.indexOf('=')
            if (eq > 0 && trimmed.substring(0, eq).trim() == "blocked_words") {
                return SyncShards.parseBlockedWordsCsv(trimmed.substring(eq + 1))
            }
        }
        return emptyList()
    }

    fun writeBlocked(words: List<String>) {
        val file = configDir.resolve("settings.conf")
        val canonical = SyncShards.canonicalBlockedWords(words)
        val csv = canonical.joinToString(",")
        val existing = if (Files.isRegularFile(file)) {
            runCatching { Files.readString(file, Charsets.UTF_8) }.getOrDefault("")
        } else {
            ""
        }
        val lines = ArrayList<String>()
        var replaced = false
        for (line in existing.lineSequence()) {
            val trimmed = line.trim()
            val eq = trimmed.indexOf('=')
            if (trimmed.isNotEmpty() && !trimmed.startsWith('#') && eq > 0 &&
                trimmed.substring(0, eq).trim() == "blocked_words"
            ) {
                if (!replaced) {
                    lines.add("blocked_words=$csv")
                    replaced = true
                }
                continue
            }
            lines.add(line)
        }
        if (!replaced && csv.isNotEmpty()) {
            lines.add("blocked_words=$csv")
        }
        if (lines.isEmpty() && existing.isEmpty()) return
        val out = lines.joinToString("\n") + "\n"
        Paths.writeText(file, out)
    }

    fun readQuickPhrases(): List<QuickPhrase> {
        val file = configDir.resolve("phrases.tsv")
        if (!Files.isRegularFile(file)) return emptyList()
        return runCatching {
            SyncShards.canonicalQuickPhrases(QuickPhrases.decode(Files.readString(file, Charsets.UTF_8)))
        }.getOrDefault(emptyList())
    }

    fun writeQuickPhrases(items: List<QuickPhrase>) {
        Paths.writeText(configDir.resolve("phrases.tsv"), SyncShards.formatQuickPhrases(items))
    }

    fun withManifestHashes(manifest: SyncManifest): SyncManifest = manifest.copy(
        pairsZhHash = SyncShards.wordPairsHash(readPairsZh()),
        enLearnedHash = SyncShards.englishLearnedHash(readEnLearned()),
        recentHash = SyncShards.recentWordsHash(readRecent()),
        blockedHash = SyncShards.blockedWordsHash(readBlocked()),
        quickPhrasesHash = SyncShards.quickPhrasesHash(readQuickPhrases()),
    )

    fun readSyncShardText(shardId: String): String = when (shardId) {
        SyncShards.PAIRS_ZH_SHARD_ID -> SyncShards.formatWordPairs(readPairsZh())
        SyncShards.EN_LEARNED_SHARD_ID -> SyncShards.formatEnglishLearned(readEnLearned())
        SyncShards.RECENT_SHARD_ID -> SyncShards.formatRecentWords(readRecent())
        SyncShards.BLOCKED_SHARD_ID -> SyncShards.formatBlockedWords(readBlocked())
        SyncShards.QUICK_PHRASES_SHARD_ID -> SyncShards.formatQuickPhrases(readQuickPhrases())
        else -> ""
    }

    /** 将增量变更写入本机；若快捷短语有更新则返回 true。 */
    fun applySyncDelta(delta: SyncShards.SyncLocalDelta): Boolean {
        delta.newPairsZh?.let(::writePairsZh)
        delta.newEnLearned?.let(::writeEnLearned)
        delta.newRecent?.let(::writeRecent)
        delta.newBlocked?.let(::writeBlocked)
        val phrases = delta.newQuickPhrases
        if (phrases != null) {
            writeQuickPhrases(phrases)
            return true
        }
        return false
    }
}
