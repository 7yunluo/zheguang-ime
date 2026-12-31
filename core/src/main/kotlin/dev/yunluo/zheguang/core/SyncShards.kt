package dev.yunluo.zheguang.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** 清单里的一份导入用户词库描述，只带元数据与词条分片哈希。 */
data class SyncDictManifest(
    val id: String,
    val title: String,
    val summary: String,
    val license: String,
    val enabled: Boolean,
    val entriesHash: String = SyncShards.EMPTY_HASH,
) {

    /** 只比元数据，不看词条哈希。 */
    fun metaEquals(other: SyncDictManifest?): Boolean =
        other != null &&
            title == other.title &&
            summary == other.summary &&
            license == other.license &&
            enabled == other.enabled
}

/** 清单里按月分片的输入统计描述。 */
data class SyncStatsManifest(
    val month: String,
    val hash: String = SyncShards.EMPTY_HASH,
)

/**
 * 自动同步的分片清单：手动词、学习词、各份导入词库与按月输入统计各自记一份内容哈希。
 *
 * 同步时先比对清单，只有哈希变了的分片才下载、合并、上传和落盘。
 */
data class SyncManifest(
    val baseHash: String = SyncShards.EMPTY_HASH,
    val learnedHash: String = SyncShards.EMPTY_HASH,
    val dictionaries: List<SyncDictManifest> = emptyList(),
    val meta: SyncBundle.Meta = SyncBundle.Meta(),
    val statsMonths: List<SyncStatsManifest> = emptyList(),
    val pairsZhHash: String = SyncShards.EMPTY_HASH,
    val enLearnedHash: String = SyncShards.EMPTY_HASH,
    val recentHash: String = SyncShards.EMPTY_HASH,
    val blockedHash: String = SyncShards.EMPTY_HASH,
    val quickPhrasesHash: String = SyncShards.EMPTY_HASH,
) {

    /** 没有任何词条、输入统计与个人智能分片。 */
    fun isEmpty(): Boolean =
        baseHash == SyncShards.EMPTY_HASH &&
            learnedHash == SyncShards.EMPTY_HASH &&
            dictionaries.all { it.entriesHash == SyncShards.EMPTY_HASH } &&
            statsMonths.all { it.hash == SyncShards.EMPTY_HASH } &&
            pairsZhHash == SyncShards.EMPTY_HASH &&
            enLearnedHash == SyncShards.EMPTY_HASH &&
            recentHash == SyncShards.EMPTY_HASH &&
            blockedHash == SyncShards.EMPTY_HASH &&
            quickPhrasesHash == SyncShards.EMPTY_HASH

    /** 分片哈希、词库元数据与统计分片哈希完全一致（忽略时间戳与设备名）。 */
    fun contentEquals(other: SyncManifest?): Boolean =
        other != null &&
            baseHash == other.baseHash &&
            learnedHash == other.learnedHash &&
            dictionaries == other.dictionaries &&
            statsMonths == other.statsMonths &&
            pairsZhHash == other.pairsZhHash &&
            enLearnedHash == other.enLearnedHash &&
            recentHash == other.recentHash &&
            blockedHash == other.blockedHash &&
            quickPhrasesHash == other.quickPhrasesHash

    /** 按分片 id 取对应的可选个人智能分片哈希。 */
    fun intelHash(shardId: String): String = when (shardId) {
        SyncShards.PAIRS_ZH_SHARD_ID -> pairsZhHash
        SyncShards.EN_LEARNED_SHARD_ID -> enLearnedHash
        SyncShards.RECENT_SHARD_ID -> recentHash
        SyncShards.BLOCKED_SHARD_ID -> blockedHash
        SyncShards.QUICK_PHRASES_SHARD_ID -> quickPhrasesHash
        else -> SyncShards.EMPTY_HASH
    }

    /** 整份清单的稳定指纹。 */
    fun fingerprint(): String = SyncShards.fingerprint(this)
}

/**
 * 分片级增量同步：编解码单个分片与清单，并按分片哈希驱动三路合并。
 */
object SyncShards {

    /** 分片清单包格式版本（1 是旧版整包，2 是分片清单包）。 */
    const val FORMAT_VERSION = 2

    /** 单个分片文件的扩展名。 */
    const val SHARD_EXTENSION = "zgshard"

    /** 手动词分片 id。 */
    const val BASE_SHARD_ID = "auto-base"

    /** 学习词分片 id。 */
    const val LEARNED_SHARD_ID = "auto-learned"

    /** 导入用户词库分片 id 前缀。 */
    const val DICT_SHARD_PREFIX = "auto-dict-"

    /** 按月输入统计分片 id 前缀。 */
    const val STATS_SHARD_PREFIX = "auto-stats-"

    /** 中文词对分片 id（v2.1 可选加密分片）。 */
    const val PAIRS_ZH_SHARD_ID = "auto-pairs-zh"

    /** 英文学习词分片 id（v2.1 可选加密分片，保留大小写）。 */
    const val EN_LEARNED_SHARD_ID = "auto-en-learned"

    /** 近期热词时间戳分片 id（v2.1 可选加密分片）。 */
    const val RECENT_SHARD_ID = "auto-recent"

    /** 屏蔽词集合分片 id（v2.1 可选加密分片）。 */
    const val BLOCKED_SHARD_ID = "auto-blocked"

    /** 快捷短语集合分片 id（v2.1 可选加密分片）。 */
    const val QUICK_PHRASES_SHARD_ID = "auto-quick-phrases"

    /** v2.1 全部个人智能分片 id（严格排除 app_words 与完整剪贴板历史以保护隐私）。 */
    val INTEL_SHARD_IDS: List<String> = listOf(
        PAIRS_ZH_SHARD_ID,
        EN_LEARNED_SHARD_ID,
        RECENT_SHARD_ID,
        BLOCKED_SHARD_ID,
        QUICK_PHRASES_SHARD_ID,
    )

    /** 空词表的 SHA-256。 */
    const val EMPTY_HASH = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

    private const val MANIFEST = "manifest.properties"
    private const val DICTS_MANIFEST = "dicts.tsv"
    private const val STATS_MANIFEST = "stats.tsv"
    private const val KEY_FORMAT = "zheguang.sync.format"
    private const val KEY_CREATED = "zheguang.sync.createdAt"
    private const val KEY_DEVICE = "zheguang.sync.device"
    private const val KEY_NAME = "zheguang.sync.name"
    private const val KEY_BASE_HASH = "zheguang.sync.baseHash"
    private const val KEY_LEARNED_HASH = "zheguang.sync.learnedHash"
    private const val KEY_PAIRS_ZH_HASH = "zheguang.sync.pairsZhHash"
    private const val KEY_EN_LEARNED_HASH = "zheguang.sync.enLearnedHash"
    private const val KEY_RECENT_HASH = "zheguang.sync.recentHash"
    private const val KEY_BLOCKED_HASH = "zheguang.sync.blockedHash"
    private const val KEY_QUICK_PHRASES_HASH = "zheguang.sync.quickPhrasesHash"
    private const val MAX_DICTIONARIES = 256
    private val SAFE_ID = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N}._-]{0,127}")

    /** 读远端或本地基线入口包的结果：兼容新版分片清单与旧版 v1 整包。 */
    sealed interface AutoReadResult {
        val manifest: SyncManifest

        /** 新版分片清单包，分片正文按需单独拉取。 */
        data class Sharded(override val manifest: SyncManifest) : AutoReadResult

        /** 旧版 v1 完整包，分片内容已经在包里，直接复用并在本轮升级为分片存储。 */
        data class LegacyFull(
            val contents: SyncBundle.Contents,
            override val manifest: SyncManifest,
        ) : AutoReadResult
    }

    /** 本地词库与统计只需按分片落盘的增量变更；为 null 的部分代表未变化，不重写文件。 */
    data class SyncLocalDelta(
        val newBase: List<UserWordEntry>? = null,
        val newLearned: List<UserWordEntry>? = null,
        val updatedDictionaries: Map<String, List<UserWordEntry>> = emptyMap(),
        val dictionaries: List<SyncDictManifest> = emptyList(),
        val dictionariesChanged: Boolean = false,
        val updatedStatsMonths: Map<String, List<TypingStats>> = emptyMap(),
        val newPairsZh: List<WordPairEntry>? = null,
        val newEnLearned: List<EnglishLearnedEntry>? = null,
        val newRecent: List<RecentWordEntry>? = null,
        val newBlocked: List<String>? = null,
        val newQuickPhrases: List<QuickPhrase>? = null,
    ) {
        /** 本地是否有任何分片或词库元数据需要写盘。 */
        val hasChanges: Boolean
            get() = newBase != null ||
                newLearned != null ||
                dictionariesChanged ||
                updatedStatsMonths.isNotEmpty() ||
                newPairsZh != null ||
                newEnLearned != null ||
                newRecent != null ||
                newBlocked != null ||
                newQuickPhrases != null
    }

    /** 一次分片增量对账的完整计划。 */
    data class ReconcilePlan(
        val mergedManifest: SyncManifest,
        val mergedHash: String,
        val shardsToUpload: Map<String, List<UserWordEntry>>,
        val remoteShardsToDelete: Set<String>,
        val needManifestUpload: Boolean,
        val localDelta: SyncLocalDelta,
        val baseShardsToSave: Map<String, List<UserWordEntry>>,
        val baseShardsToDelete: Set<String>,
        val needBaseManifestSave: Boolean,
        val downloadedShards: Int,
        val uploadedShards: Int,
        val skippedShards: Int,
        val statsShardsToUpload: Map<String, List<TypingStats>> = emptyMap(),
        val baseStatsShardsToSave: Map<String, List<TypingStats>> = emptyMap(),
        val localShardsRead: Map<String, List<UserWordEntry>> = emptyMap(),
        val localStatsShardsRead: Map<String, List<TypingStats>> = emptyMap(),
        val intelShardsToUpload: Map<String, String> = emptyMap(),
        val baseIntelShardsToSave: Map<String, String> = emptyMap(),
        val localIntelShardsRead: Map<String, String> = emptyMap(),
    )

    /** 把导入词库 id 映射成安全分片 id（只含字母、数字与横线，兼容云端与 WebDAV）。 */
    fun dictShardId(dictId: String): String =
        DICT_SHARD_PREFIX + SyncCrypto.sha256Hex(dictId.toByteArray(Charsets.UTF_8)).take(24)

    /** 按月输入统计的分片 id（`auto-stats-yyyy-MM`）。 */
    fun statsShardId(month: String): String = "$STATS_SHARD_PREFIX$month"

    /** 是否是按月输入统计的分片 id。 */
    fun isStatsShardId(shardId: String): Boolean = shardId.startsWith(STATS_SHARD_PREFIX)

    /** 是否是 v2.1 个人智能分片 id。 */
    fun isIntelShardId(shardId: String): Boolean = shardId in INTEL_SHARD_IDS

    /** 统一 Android（`word_pairs/zh.tsv`）与桌面端（`word_pairs_zh.tsv`）相对文件名到规范分片 id。 */
    fun normalizePairsZhRelativePath(path: String): String? {
        val norm = path.trim().replace('\\', '/').removePrefix("./").removePrefix("/")
        return when (norm) {
            "word_pairs_zh.tsv",
            "word_pairs/zh.tsv",
            "userdict/word_pairs_zh.tsv",
            "userdict/word_pairs/zh.tsv",
            -> PAIRS_ZH_SHARD_ID
            else -> null
        }
    }

    /** 分片在 WebDAV 或本地目录里的文件名。 */
    fun shardFileName(shardId: String): String = "$shardId.$SHARD_EXTENSION"

    /** 所有非空分片在远端或基线里应该存在的分片 id 集合。 */
    fun activeShardIds(manifest: SyncManifest): Set<String> {
        val ids = LinkedHashSet<String>()
        if (manifest.baseHash != EMPTY_HASH) ids.add(BASE_SHARD_ID)
        if (manifest.learnedHash != EMPTY_HASH) ids.add(LEARNED_SHARD_ID)
        for (dict in manifest.dictionaries) {
            if (dict.entriesHash != EMPTY_HASH) ids.add(dictShardId(dict.id))
        }
        for (stat in manifest.statsMonths) {
            if (stat.hash != EMPTY_HASH) ids.add(statsShardId(stat.month))
        }
        for (shardId in INTEL_SHARD_IDS) {
            if (manifest.intelHash(shardId) != EMPTY_HASH) ids.add(shardId)
        }
        return ids
    }

    /** 计算任意词条集合的规整后分片哈希。 */
    fun entriesHash(entries: Iterable<UserWordEntry>): String =
        canonicalEntriesHash(SyncSnapshot.canonicalEntries(entries))

    /** 词条已经按 canonical 合并并排好序时，直接流式算 SHA-256，不建大字符串。 */
    fun canonicalEntriesHash(entries: List<UserWordEntry>): String {
        if (entries.isEmpty()) return EMPTY_HASH
        val digest = MessageDigest.getInstance("SHA-256")
        val sink = object : OutputStream() {
            override fun write(byte: Int) = digest.update(byte.toByte())
            override fun write(bytes: ByteArray, offset: Int, length: Int) = digest.update(bytes, offset, length)
        }
        sink.writer(Charsets.UTF_8).use { writer ->
            UserWords.writeTo(writer, entries)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * 对已经是规范有序 TSV 的词库文件直接流式计算分片 SHA-256，
     * 不把几十万条读成 `List<UserWordEntry>` 再排序拷贝，若文件非规范有序格式则返回 null。
     */
    fun canonicalFileHashOrNull(file: File): String? {
        if (!file.isFile) return EMPTY_HASH
        if (file.length() == 0L) return EMPTY_HASH
        if (!UserWords.isSortedCanonicalTsv(file)) return null
        val digest = MessageDigest.getInstance("SHA-256")
        val sink = object : OutputStream() {
            override fun write(byte: Int) = digest.update(byte.toByte())
            override fun write(bytes: ByteArray, offset: Int, length: Int) = digest.update(bytes, offset, length)
        }
        var count = 0
        sink.writer(Charsets.UTF_8).use { writer ->
            UserWords.mergeSortedFiles(listOf(file)) { word, pinyin, freq ->
                writer.write(word)
                writer.write('\t'.code)
                writer.write(pinyin)
                writer.write('\t'.code)
                writer.write(freq.toString())
                writer.write('\n'.code)
                count++
            }
        }
        return if (count == 0) EMPTY_HASH else digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** 计算任意一个月输入统计的规整后分片哈希。 */
    fun statsShardHash(days: Iterable<TypingStats>): String {
        val canonical = SyncSnapshot.canonicalStats(days)
        if (canonical.isEmpty()) return EMPTY_HASH
        val digest = MessageDigest.getInstance("SHA-256")
        val sink = object : OutputStream() {
            override fun write(byte: Int) = digest.update(byte.toByte())
            override fun write(bytes: ByteArray, offset: Int, length: Int) = digest.update(bytes, offset, length)
        }
        sink.writer(Charsets.UTF_8).use { writer ->
            TypingStatsSync.writeDaysTo(writer, canonical)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** 把一个月的输入统计编码成 GZIP 压缩字节流。 */
    fun encodeStatsShard(days: Iterable<TypingStats>): ByteArray {
        val canonical = SyncSnapshot.canonicalStats(days)
        val out = ByteArrayOutputStream()
        val limited = CountingSink(out, SyncBundle.MAX_TOTAL_BYTES)
        GZIPOutputStream(limited).use { gzip ->
            OutputStreamWriter(gzip, Charsets.UTF_8).use { writer ->
                TypingStatsSync.writeDaysTo(writer, canonical)
            }
        }
        return out.toByteArray()
    }

    /** 解码单个月份的输入统计 GZIP 分片。 */
    fun decodeStatsShard(bytes: ByteArray): List<TypingStats> {
        if (bytes.isEmpty()) return emptyList()
        val raw = try {
            GZIPInputStream(ByteArrayInputStream(bytes)).use { gzip ->
                readLimited(gzip, SyncBundle.MAX_TOTAL_BYTES)
            }
        } catch (e: SyncBundleException) {
            throw e
        } catch (e: Exception) {
            throw SyncBundleException("输入统计分片损坏")
        }
        return ByteArrayInputStream(raw).bufferedReader(Charsets.UTF_8).use(TypingStatsSync::readDays)
    }

    /** 从完整快照生成分片清单。 */
    fun manifestOf(snapshot: SyncSnapshot, meta: SyncBundle.Meta = SyncBundle.Meta()): SyncManifest {
        val canonical = snapshot.canonical()
        val statsMonths = canonical.typingStats
            .groupBy { it.date.substring(0, 7) }
            .entries
            .sortedBy { it.key }
            .mapNotNull { (month, days) ->
                val hash = statsShardHash(days)
                if (hash == EMPTY_HASH) null else SyncStatsManifest(month = month, hash = hash)
            }
        return SyncManifest(
            baseHash = canonicalEntriesHash(canonical.base),
            learnedHash = canonicalEntriesHash(canonical.learned),
            dictionaries = canonical.dictionaries.map { dict ->
                SyncDictManifest(
                    id = dict.id,
                    title = dict.title,
                    summary = dict.summary,
                    license = dict.license,
                    enabled = dict.enabled,
                    entriesHash = canonicalEntriesHash(dict.entries),
                )
            },
            meta = meta,
            statsMonths = statsMonths,
        )
    }

    /** 清单的稳定指纹：只对各分片哈希与词库元数据做 SHA-256。 */
    fun fingerprint(manifest: SyncManifest): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val sink = object : OutputStream() {
            override fun write(byte: Int) = digest.update(byte.toByte())
            override fun write(bytes: ByteArray, offset: Int, length: Int) = digest.update(bytes, offset, length)
        }
        val writer = sink.writer(Charsets.UTF_8)
        writer.write("base\t")
        writer.write(manifest.baseHash)
        writer.write("\nlearned\t")
        writer.write(manifest.learnedHash)
        writer.write("\ndicts\n")
        val dictionaries = manifest.dictionaries.sortedBy { it.id }.distinctBy { it.id }
        for (dict in dictionaries) {
            writer.write(dict.id)
            writer.write("\t")
            writer.write(dict.title)
            writer.write("\t")
            writer.write(dict.summary)
            writer.write("\t")
            writer.write(dict.license)
            writer.write("\t")
            writer.write(if (dict.enabled) "1" else "0")
            writer.write("\t")
            writer.write(dict.entriesHash)
            writer.write("\n")
        }
        val statsMonths = manifest.statsMonths.sortedBy { it.month }.distinctBy { it.month }
        if (statsMonths.isNotEmpty()) {
            writer.write("stats\n")
            for (stat in statsMonths) {
                writer.write(stat.month)
                writer.write("\t")
                writer.write(stat.hash)
                writer.write("\n")
            }
        }
        val intelRows = listOf(
            "pairs_zh" to manifest.pairsZhHash,
            "en_learned" to manifest.enLearnedHash,
            "recent" to manifest.recentHash,
            "blocked" to manifest.blockedHash,
            "quick_phrases" to manifest.quickPhrasesHash,
        )
        if (intelRows.any { it.second != EMPTY_HASH }) {
            writer.write("intel\n")
            for ((k, h) in intelRows) {
                if (h != EMPTY_HASH) {
                    writer.write(k)
                    writer.write("\t")
                    writer.write(h)
                    writer.write("\n")
                }
            }
        }
        writer.flush()
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /* ---------------- v2.1 个人智能分片规范编解码与哈希 ---------------- */

    private fun sha256Utf8(text: String): String {
        if (text.isEmpty()) return EMPTY_HASH
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(text.toByteArray(Charsets.UTF_8))
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun canonicalWordPairs(entries: Iterable<WordPairEntry>): List<WordPairEntry> {
        val map = HashMap<Pair<String, String>, Int>()
        for (entry in entries) {
            val prev = entry.prev.trim()
            val next = entry.next.trim()
            if (prev.isEmpty() || next.isEmpty() || prev == next) continue
            if ('\t' in prev || '\n' in prev || '\r' in prev) continue
            if ('\t' in next || '\n' in next || '\r' in next) continue
            val count = entry.count.coerceIn(1, UserWords.MAX_COUNT)
            val key = prev to next
            val old = map[key]
            if (old == null || count > old) map[key] = count
        }
        return map.entries
            .map { (k, c) -> WordPairEntry(k.first, k.second, c) }
            .sortedWith(compareBy({ it.prev }, { it.next }))
    }

    fun parseWordPairs(raw: String): List<WordPairEntry> {
        if (raw.isEmpty()) return emptyList()
        val list = ArrayList<WordPairEntry>()
        for (rawLine in raw.lineSequence()) {
            val line = rawLine.removeSuffix("\r")
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith('#')) continue
            val parts = line.split('\t')
            if (parts.size < 3) continue
            val count = parts[2].trim().toIntOrNull() ?: continue
            if (count <= 0) continue
            list.add(WordPairEntry(parts[0], parts[1], count))
        }
        return canonicalWordPairs(list)
    }

    fun formatWordPairs(entries: Iterable<WordPairEntry>): String {
        val canonical = canonicalWordPairs(entries)
        if (canonical.isEmpty()) return ""
        return buildString(canonical.size * 16) {
            for (e in canonical) {
                append(e.prev).append('\t').append(e.next).append('\t').append(e.count).append('\n')
            }
        }
    }

    fun wordPairsHash(entries: Iterable<WordPairEntry>): String = sha256Utf8(formatWordPairs(entries))

    fun canonicalEnglishLearned(entries: Iterable<EnglishLearnedEntry>): List<EnglishLearnedEntry> {
        val map = HashMap<String, Int>()
        for (entry in entries) {
            val word = entry.word.trim()
            if (word.isEmpty() || '\t' in word || '\n' in word || '\r' in word) continue
            val count = entry.count.coerceIn(1, UserWords.MAX_COUNT)
            val old = map[word]
            if (old == null || count > old) map[word] = count
        }
        return map.entries
            .map { (w, c) -> EnglishLearnedEntry(w, c) }
            .sortedBy { it.word }
    }

    fun parseEnglishLearned(raw: String): List<EnglishLearnedEntry> {
        if (raw.isEmpty()) return emptyList()
        val list = ArrayList<EnglishLearnedEntry>()
        for (rawLine in raw.lineSequence()) {
            val line = rawLine.removeSuffix("\r")
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith('#')) continue
            val tab = line.indexOf('\t')
            if (tab <= 0) continue
            val count = line.substring(tab + 1).trim().toIntOrNull() ?: continue
            if (count <= 0) continue
            list.add(EnglishLearnedEntry(line.substring(0, tab), count))
        }
        return canonicalEnglishLearned(list)
    }

    fun formatEnglishLearned(entries: Iterable<EnglishLearnedEntry>): String {
        val canonical = canonicalEnglishLearned(entries)
        if (canonical.isEmpty()) return ""
        return buildString(canonical.size * 14) {
            for (e in canonical) {
                append(e.word).append('\t').append(e.count).append('\n')
            }
        }
    }

    fun englishLearnedHash(entries: Iterable<EnglishLearnedEntry>): String =
        sha256Utf8(formatEnglishLearned(entries))

    fun canonicalRecentWords(entries: Iterable<RecentWordEntry>): List<RecentWordEntry> {
        val map = HashMap<String, Long>()
        for (entry in entries) {
            val word = entry.word.trim()
            if (word.isEmpty() || '\t' in word || '\n' in word || '\r' in word) continue
            if (entry.lastUsedSec <= 0L) continue
            val old = map[word]
            if (old == null || entry.lastUsedSec > old) map[word] = entry.lastUsedSec
        }
        return map.entries
            .map { (w, ts) -> RecentWordEntry(w, ts) }
            .sortedBy { it.word }
    }

    fun parseRecentWords(raw: String): List<RecentWordEntry> {
        if (raw.isEmpty()) return emptyList()
        val list = ArrayList<RecentWordEntry>()
        for (rawLine in raw.lineSequence()) {
            val line = rawLine.removeSuffix("\r")
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith('#')) continue
            val tab = line.indexOf('\t')
            if (tab <= 0) continue
            val ts = line.substring(tab + 1).trim().toLongOrNull() ?: continue
            if (ts <= 0L) continue
            list.add(RecentWordEntry(line.substring(0, tab), ts))
        }
        return canonicalRecentWords(list)
    }

    fun formatRecentWords(entries: Iterable<RecentWordEntry>): String {
        val canonical = canonicalRecentWords(entries)
        if (canonical.isEmpty()) return ""
        return buildString(canonical.size * 18) {
            for (e in canonical) {
                append(e.word).append('\t').append(e.lastUsedSec).append('\n')
            }
        }
    }

    fun recentWordsHash(entries: Iterable<RecentWordEntry>): String =
        sha256Utf8(formatRecentWords(entries))

    fun canonicalBlockedWords(words: Iterable<String>): List<String> {
        val set = HashSet<String>()
        for (w in words) {
            val trimmed = w.trim()
            if (trimmed.isEmpty() || ',' in trimmed || '\t' in trimmed || '\n' in trimmed || '\r' in trimmed) continue
            set.add(trimmed)
        }
        return set.sorted()
    }

    fun parseBlockedWords(raw: String): List<String> =
        if (raw.isEmpty()) emptyList() else canonicalBlockedWords(raw.lineSequence().map { it.removeSuffix("\r") }.asIterable())

    fun parseBlockedWordsCsv(csv: String): List<String> =
        if (csv.isEmpty()) emptyList() else canonicalBlockedWords(csv.split(','))

    fun formatBlockedWords(words: Iterable<String>): String {
        val canonical = canonicalBlockedWords(words)
        if (canonical.isEmpty()) return ""
        return buildString(canonical.size * 10) {
            for (w in canonical) {
                append(w).append('\n')
            }
        }
    }

    fun blockedWordsHash(words: Iterable<String>): String = sha256Utf8(formatBlockedWords(words))

    fun canonicalQuickPhrases(items: Iterable<QuickPhrase>): List<QuickPhrase> {
        val seen = HashSet<Pair<String, String>>()
        val out = ArrayList<QuickPhrase>()
        for (item in items) {
            val text = QuickPhrases.cleanText(item.text)
            if (text.isEmpty()) continue
            val title = QuickPhrases.cleanTitle(item.title)
            if (seen.add(title to text)) {
                out.add(QuickPhrase(title, text))
            }
        }
        out.sortWith(compareBy({ it.title }, { it.text }))
        return out
    }

    fun formatQuickPhrases(items: Iterable<QuickPhrase>): String {
        val canonical = canonicalQuickPhrases(items)
        if (canonical.isEmpty()) return ""
        val encoded = QuickPhrases.encode(canonical)
        return if (encoded.isEmpty()) "" else "$encoded\n"
    }

    fun quickPhrasesHash(items: Iterable<QuickPhrase>): String = sha256Utf8(formatQuickPhrases(items))

    fun canonicalIntelText(shardId: String, rawUtf8: String): String = when (shardId) {
        PAIRS_ZH_SHARD_ID -> formatWordPairs(parseWordPairs(rawUtf8))
        EN_LEARNED_SHARD_ID -> formatEnglishLearned(parseEnglishLearned(rawUtf8))
        RECENT_SHARD_ID -> formatRecentWords(parseRecentWords(rawUtf8))
        BLOCKED_SHARD_ID -> formatBlockedWords(parseBlockedWords(rawUtf8))
        QUICK_PHRASES_SHARD_ID -> formatQuickPhrases(QuickPhrases.decode(rawUtf8))
        else -> ""
    }

    fun intelShardHash(shardId: String, rawUtf8: String): String =
        sha256Utf8(canonicalIntelText(shardId, rawUtf8))

    /** 把规整 UTF-8 个人智能分片编码成 GZIP 压缩字节流。 */
    fun encodeIntelShard(canonicalUtf8: String): ByteArray {
        val out = ByteArrayOutputStream()
        val limited = CountingSink(out, SyncBundle.MAX_TOTAL_BYTES)
        GZIPOutputStream(limited).use { gzip ->
            gzip.write(canonicalUtf8.toByteArray(Charsets.UTF_8))
        }
        return out.toByteArray()
    }

    /** 解码个人智能 GZIP 分片并返回规整 UTF-8 文本。 */
    fun decodeIntelShard(shardId: String, bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val raw = try {
            GZIPInputStream(ByteArrayInputStream(bytes)).use { gzip ->
                readLimited(gzip, SyncBundle.MAX_TOTAL_BYTES)
            }
        } catch (e: SyncBundleException) {
            throw e
        } catch (e: Exception) {
            throw SyncBundleException("个人智能分片损坏")
        }
        return canonicalIntelText(shardId, raw.toString(Charsets.UTF_8))
    }

    /** 把单个分片编码成 GZIP 压缩字节流。 */
    fun encodeShard(entries: Iterable<UserWordEntry>): ByteArray =
        encodeCanonicalShard(SyncSnapshot.canonicalEntries(entries))

    /** 把已规整排序的分片编码成 GZIP 压缩字节流。 */
    fun encodeCanonicalShard(entries: List<UserWordEntry>): ByteArray {
        val out = ByteArrayOutputStream()
        val limited = CountingSink(out, SyncBundle.MAX_TOTAL_BYTES)
        GZIPOutputStream(limited).use { gzip ->
            OutputStreamWriter(gzip, Charsets.UTF_8).use { writer ->
                UserWords.writeTo(writer, entries)
            }
        }
        return out.toByteArray()
    }

    /** 解码单个 GZIP 分片，返回按拼音和词面排好序的词条。 */
    fun decodeShard(bytes: ByteArray): List<UserWordEntry> {
        if (bytes.isEmpty()) return emptyList()
        val raw = try {
            GZIPInputStream(ByteArrayInputStream(bytes)).use { gzip ->
                readLimited(gzip, SyncBundle.MAX_TOTAL_BYTES)
            }
        } catch (e: SyncBundleException) {
            throw e
        } catch (e: Exception) {
            throw SyncBundleException("同步分片损坏")
        }
        return ByteArrayInputStream(raw).bufferedReader(Charsets.UTF_8).use(UserWords::parse)
            .sortedWith(compareBy({ it.pinyin }, { it.word }))
    }

    /** 把分片清单打成轻量 zip 包（`manifest.properties` + `dicts.tsv`）。 */
    fun encodeManifest(manifest: SyncManifest, meta: SyncBundle.Meta = manifest.meta): ByteArray {
        val dictionaries = manifest.dictionaries.sortedBy { it.id }.distinctBy { it.id }
        if (dictionaries.size > MAX_DICTIONARIES) throw SyncBundleException("词库太多，装不进同步清单")
        for (dict in dictionaries) {
            if (!SAFE_ID.matches(dict.id)) throw SyncBundleException("词库 id 不合法：${dict.id}")
        }
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            val props = Properties()
            props.setProperty(KEY_FORMAT, FORMAT_VERSION.toString())
            props.setProperty(KEY_CREATED, meta.createdAt.toString())
            props.setProperty(KEY_DEVICE, meta.device)
            props.setProperty(KEY_NAME, meta.name)
            props.setProperty(KEY_BASE_HASH, manifest.baseHash)
            props.setProperty(KEY_LEARNED_HASH, manifest.learnedHash)
            if (manifest.pairsZhHash != EMPTY_HASH) {
                props.setProperty(KEY_PAIRS_ZH_HASH, manifest.pairsZhHash)
            }
            if (manifest.enLearnedHash != EMPTY_HASH) {
                props.setProperty(KEY_EN_LEARNED_HASH, manifest.enLearnedHash)
            }
            if (manifest.recentHash != EMPTY_HASH) {
                props.setProperty(KEY_RECENT_HASH, manifest.recentHash)
            }
            if (manifest.blockedHash != EMPTY_HASH) {
                props.setProperty(KEY_BLOCKED_HASH, manifest.blockedHash)
            }
            if (manifest.quickPhrasesHash != EMPTY_HASH) {
                props.setProperty(KEY_QUICK_PHRASES_HASH, manifest.quickPhrasesHash)
            }
            zip.putNextEntry(ZipEntry(MANIFEST))
            val writer = OutputStreamWriter(zip, Charsets.UTF_8)
            props.store(writer, null)
            writer.flush()
            zip.closeEntry()

            zip.putNextEntry(ZipEntry(DICTS_MANIFEST))
            val dictsWriter = OutputStreamWriter(zip, Charsets.UTF_8)
            for (dict in dictionaries) {
                dictsWriter.append(dict.id).append('\t')
                dictsWriter.append(dict.title.replace('\t', ' ').replace('\n', ' ')).append('\t')
                dictsWriter.append(dict.summary.replace('\t', ' ').replace('\n', ' ')).append('\t')
                dictsWriter.append(dict.license.replace('\t', ' ').replace('\n', ' ')).append('\t')
                dictsWriter.append(if (dict.enabled) "1" else "0").append('\t')
                dictsWriter.append(dict.entriesHash).append('\n')
            }
            dictsWriter.flush()
            zip.closeEntry()

            val statsMonths = manifest.statsMonths.sortedBy { it.month }.distinctBy { it.month }
            if (statsMonths.isNotEmpty()) {
                zip.putNextEntry(ZipEntry(STATS_MANIFEST))
                val statsWriter = OutputStreamWriter(zip, Charsets.UTF_8)
                for (stat in statsMonths) {
                    statsWriter.append(stat.month).append('\t').append(stat.hash).append('\n')
                }
                statsWriter.flush()
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /** 读远端或基线入口包，同时兼容 v2 分片清单与 v1 完整同步包。 */
    fun readAuto(bytes: ByteArray): AutoReadResult = readAuto(ByteArrayInputStream(bytes))

    /** 读远端或基线入口包流。 */
    fun readAuto(input: InputStream): AutoReadResult {
        val raw = readLimited(input, SyncBundle.MAX_TOTAL_BYTES)
        var properties: Properties? = null
        var dictsManifest: String? = null
        var statsManifest: String? = null
        try {
            ZipInputStream(ByteArrayInputStream(raw)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    when (entry.name) {
                        MANIFEST -> {
                            val bytes = readLimited(zip, 64 * 1024)
                            properties = Properties().apply {
                                load(InputStreamReader(ByteArrayInputStream(bytes), Charsets.UTF_8))
                            }
                        }
                        DICTS_MANIFEST -> {
                            val bytes = readLimited(zip, 1024 * 1024)
                            dictsManifest = bytes.toString(Charsets.UTF_8)
                        }
                        STATS_MANIFEST -> {
                            val bytes = readLimited(zip, 1024 * 1024)
                            statsManifest = bytes.toString(Charsets.UTF_8)
                        }
                    }
                }
            }
        } catch (e: SyncBundleException) {
            throw e
        } catch (e: Exception) {
            throw SyncBundleException("不是有效的同步包")
        }
        val props = properties ?: throw SyncBundleException("不是有效的同步包")
        val format = props.getProperty(KEY_FORMAT)?.toIntOrNull()
            ?: throw SyncBundleException("不是有效的同步包")
        if (format > FORMAT_VERSION) throw SyncBundleException("这个同步包来自更新的版本")
        if (format == SyncBundle.FORMAT_VERSION) {
            val contents = SyncBundle.read(ByteArrayInputStream(raw))
            return AutoReadResult.LegacyFull(
                contents = contents,
                manifest = manifestOf(contents.snapshot, contents.meta),
            )
        }
        val baseHash = props.getProperty(KEY_BASE_HASH)?.takeIf { it.isNotBlank() }
            ?: throw SyncBundleException("同步清单缺少 baseHash")
        val learnedHash = props.getProperty(KEY_LEARNED_HASH)?.takeIf { it.isNotBlank() }
            ?: throw SyncBundleException("同步清单缺少 learnedHash")
        val rawDicts = dictsManifest ?: throw SyncBundleException("同步清单缺少词库表")
        val dictionaries = ArrayList<SyncDictManifest>()
        rawDicts.lineSequence().forEach { line ->
            if (line.isBlank()) return@forEach
            val fields = line.split('\t')
            if (fields.size < 6) throw SyncBundleException("词库清单格式不对")
            val id = fields[0]
            if (!SAFE_ID.matches(id)) throw SyncBundleException("词库 id 不合法")
            if (dictionaries.size >= MAX_DICTIONARIES) throw SyncBundleException("同步清单里词库太多")
            dictionaries.add(
                SyncDictManifest(
                    id = id,
                    title = fields[1],
                    summary = fields[2],
                    license = fields[3],
                    enabled = fields[4] == "1",
                    entriesHash = fields[5].ifBlank { EMPTY_HASH },
                ),
            )
        }
        val statsMonths = ArrayList<SyncStatsManifest>()
        statsManifest?.lineSequence()?.forEach { line ->
            if (line.isBlank()) return@forEach
            val fields = line.split('\t')
            if (fields.size < 2) throw SyncBundleException("输入统计清单格式不对")
            val month = fields[0]
            if (!TypingStatsRepository.MONTH_REGEX.matches(month)) throw SyncBundleException("输入统计月份不合法")
            statsMonths.add(SyncStatsManifest(month = month, hash = fields[1].ifBlank { EMPTY_HASH }))
        }
        val meta = SyncBundle.Meta(
            createdAt = props.getProperty(KEY_CREATED)?.toLongOrNull() ?: 0L,
            device = props.getProperty(KEY_DEVICE).orEmpty(),
            name = props.getProperty(KEY_NAME).orEmpty(),
        )
        return AutoReadResult.Sharded(
            SyncManifest(
                baseHash = baseHash,
                learnedHash = learnedHash,
                dictionaries = dictionaries.sortedBy { it.id }.distinctBy { it.id },
                meta = meta,
                statsMonths = statsMonths.sortedBy { it.month }.distinctBy { it.month },
                pairsZhHash = props.getProperty(KEY_PAIRS_ZH_HASH)?.trim()?.takeIf { it.isNotEmpty() } ?: EMPTY_HASH,
                enLearnedHash = props.getProperty(KEY_EN_LEARNED_HASH)?.trim()?.takeIf { it.isNotEmpty() } ?: EMPTY_HASH,
                recentHash = props.getProperty(KEY_RECENT_HASH)?.trim()?.takeIf { it.isNotEmpty() } ?: EMPTY_HASH,
                blockedHash = props.getProperty(KEY_BLOCKED_HASH)?.trim()?.takeIf { it.isNotEmpty() } ?: EMPTY_HASH,
                quickPhrasesHash = props.getProperty(KEY_QUICK_PHRASES_HASH)?.trim()?.takeIf { it.isNotEmpty() } ?: EMPTY_HASH,
            ),
        )
    }

    /**
     * 按分片哈希对账基线、本机与远端。
     *
     * - 未变化的分片不拉取、不合并、不上传、不写盘；
     * - 只有单侧改动的分片直接采用改动侧，不拉取未改动侧，也不读基线分片；
     * - 只有两侧同时改了同一个分片时才拉取远端分片并读基线分片做三路合并。
     *
     * @param existingRemoteShardIds 远端已知存在的分片 id（可选）；若传入且缺少某个非空分片会自动补传
     */
    fun reconcile(
        baseManifest: SyncManifest?,
        localManifest: SyncManifest,
        remoteAuto: AutoReadResult?,
        meta: SyncBundle.Meta = localManifest.meta,
        existingRemoteShardIds: Set<String>? = null,
        loadBaseShard: (shardId: String) -> List<UserWordEntry>?,
        loadLocalShard: (shardId: String) -> List<UserWordEntry>,
        fetchRemoteShard: (shardId: String) -> List<UserWordEntry>?,
        loadBaseStatsShard: (shardId: String) -> List<TypingStats>? = { null },
        loadLocalStatsShard: (month: String) -> List<TypingStats> = { emptyList() },
        fetchRemoteStatsShard: (shardId: String) -> List<TypingStats>? = { null },
        loadBaseIntelShard: ((shardId: String) -> String?)? = null,
        loadLocalIntelShard: ((shardId: String) -> String)? = null,
        fetchRemoteIntelShard: ((shardId: String) -> String?)? = null,
    ): ReconcilePlan {
        // 未传入远端个人智能分片读取回调时，视为当前端尚未接入 v2.1 智能分片：
        // 仅透传保留远端哈希，不拉取、不上传、不删除，避免报错或误删桌面端数据。
        val intelSyncEnabled = fetchRemoteIntelShard != null
        val shardsToUpload = LinkedHashMap<String, List<UserWordEntry>>()
        val statsShardsToUpload = LinkedHashMap<String, List<TypingStats>>()
        val intelShardsToUpload = LinkedHashMap<String, String>()
        val remoteShardsToDelete = LinkedHashSet<String>()
        val baseShardsToSave = LinkedHashMap<String, List<UserWordEntry>>()
        val baseStatsShardsToSave = LinkedHashMap<String, List<TypingStats>>()
        val baseIntelShardsToSave = LinkedHashMap<String, String>()
        val baseShardsToDelete = LinkedHashSet<String>()
        val updatedDictionaries = LinkedHashMap<String, List<UserWordEntry>>()
        val updatedStatsMonths = LinkedHashMap<String, List<TypingStats>>()
        val updatedIntelShards = LinkedHashMap<String, String>()
        val localShardsRead = LinkedHashMap<String, List<UserWordEntry>>()
        val localStatsShardsRead = LinkedHashMap<String, List<TypingStats>>()
        val localIntelShardsRead = LinkedHashMap<String, String>()
        fun readLocalShard(shardId: String): List<UserWordEntry> =
            localShardsRead.getOrPut(shardId) { loadLocalShard(shardId) }
        fun readLocalStatsShard(month: String): List<TypingStats> =
            localStatsShardsRead.getOrPut(statsShardId(month)) { loadLocalStatsShard(month) }
        fun readLocalIntelShard(shardId: String): String =
            localIntelShardsRead.getOrPut(shardId) {
                canonicalIntelText(shardId, loadLocalIntelShard?.invoke(shardId).orEmpty())
            }
        var downloaded = 0
        var uploaded = 0
        var skipped = 0

        // 远端还没有自动同步包：把本地非空分片推上去，同时建好本地基线
        if (remoteAuto == null) {
            val needUpload = !localManifest.isEmpty()
            if (needUpload) {
                if (localManifest.baseHash != EMPTY_HASH) {
                    val entries = readLocalShard(BASE_SHARD_ID)
                    shardsToUpload[BASE_SHARD_ID] = entries
                    if (baseManifest?.baseHash != localManifest.baseHash) {
                        baseShardsToSave[BASE_SHARD_ID] = entries
                    }
                    uploaded++
                } else {
                    skipped++
                }
                if (localManifest.learnedHash != EMPTY_HASH) {
                    val entries = readLocalShard(LEARNED_SHARD_ID)
                    shardsToUpload[LEARNED_SHARD_ID] = entries
                    if (baseManifest?.learnedHash != localManifest.learnedHash) {
                        baseShardsToSave[LEARNED_SHARD_ID] = entries
                    }
                    uploaded++
                } else {
                    skipped++
                }
                val baseDicts = baseManifest?.dictionaries.orEmpty().associateBy { it.id }
                for (dict in localManifest.dictionaries) {
                    val shardId = dictShardId(dict.id)
                    if (dict.entriesHash != EMPTY_HASH) {
                        val entries = readLocalShard(shardId)
                        shardsToUpload[shardId] = entries
                        if (baseDicts[dict.id]?.entriesHash != dict.entriesHash) {
                            baseShardsToSave[shardId] = entries
                        }
                        uploaded++
                    } else {
                        skipped++
                    }
                }
                val baseStats = baseManifest?.statsMonths.orEmpty().associateBy { it.month }
                for (stat in localManifest.statsMonths) {
                    val shardId = statsShardId(stat.month)
                    if (stat.hash != EMPTY_HASH) {
                        val days = readLocalStatsShard(stat.month)
                        statsShardsToUpload[shardId] = days
                        if (baseStats[stat.month]?.hash != stat.hash) {
                            baseStatsShardsToSave[shardId] = days
                        }
                        uploaded++
                    } else {
                        skipped++
                    }
                }
                if (intelSyncEnabled) {
                    for (shardId in INTEL_SHARD_IDS) {
                        val lHash = localManifest.intelHash(shardId)
                        if (lHash != EMPTY_HASH) {
                            val text = readLocalIntelShard(shardId)
                            intelShardsToUpload[shardId] = text
                            if (baseManifest?.intelHash(shardId) != lHash) {
                                baseIntelShardsToSave[shardId] = text
                            }
                            uploaded++
                        }
                    }
                }
            }
            val merged = localManifest.copy(meta = meta)
            val mergedHash = merged.fingerprint()
            return ReconcilePlan(
                mergedManifest = merged,
                mergedHash = mergedHash,
                shardsToUpload = shardsToUpload,
                remoteShardsToDelete = emptySet(),
                needManifestUpload = needUpload,
                localDelta = SyncLocalDelta(dictionaries = merged.dictionaries),
                baseShardsToSave = baseShardsToSave,
                baseShardsToDelete = baseShardsToDelete,
                needBaseManifestSave = !merged.contentEquals(baseManifest),
                downloadedShards = 0,
                uploadedShards = uploaded,
                skippedShards = skipped,
                statsShardsToUpload = statsShardsToUpload,
                baseStatsShardsToSave = baseStatsShardsToSave,
                localShardsRead = localShardsRead,
                localStatsShardsRead = localStatsShardsRead,
                intelShardsToUpload = intelShardsToUpload,
                baseIntelShardsToSave = baseIntelShardsToSave,
                localIntelShardsRead = localIntelShardsRead,
            )
        }

        val remoteManifest = remoteAuto.manifest
        val legacySnapshot = (remoteAuto as? AutoReadResult.LegacyFull)?.contents?.snapshot
        val legacyDicts = legacySnapshot?.dictionaries?.associateBy { it.id }.orEmpty()
        // 远端还是 v1 整包时，独立分片文件还不存在，升级到 v2 清单前要把所有非空分片补齐
        val remoteIsLegacy = remoteAuto is AutoReadResult.LegacyFull

        fun remoteMissingOnServer(shardId: String, hash: String): Boolean {
            if (hash == EMPTY_HASH) return false
            if (remoteIsLegacy) return true
            return existingRemoteShardIds != null && shardId !in existingRemoteShardIds
        }

        fun getRemoteEntries(shardId: String, dictId: String? = null): List<UserWordEntry> {
            if (legacySnapshot != null) {
                return when (shardId) {
                    BASE_SHARD_ID -> legacySnapshot.base
                    LEARNED_SHARD_ID -> legacySnapshot.learned
                    else -> dictId?.let { legacyDicts[it]?.entries }.orEmpty()
                }
            }
            downloaded++
            return fetchRemoteShard(shardId)
                ?: throw SyncBundleException("远端缺少词库分片：$shardId")
        }

        class ShardOutcome(
            val mergedHash: String,
            val newLocalEntries: List<UserWordEntry>?,
        )

        /**
         * 远端分片内容是否就是清单里记的那一版。
         *
         * 分片和清单是分开写的：上一轮传了分片、清单没传上去，或者别的设备正传到一半，
         * 读到的就是「新分片 + 旧清单」。拿它按旧清单的基线做三路合并，本机已经并进去的增量会再加一遍。
         */
        fun remoteEntriesTrusted(entries: List<UserWordEntry>, rHash: String): Boolean =
            remoteIsLegacy || canonicalEntriesHash(entries) == rHash

        fun reconcileShard(
            shardId: String,
            bHash: String?,
            lHash: String,
            rHash: String,
            dictId: String? = null,
        ): ShardOutcome {
            // 1. 本机与远端哈希一致：内容完全相同，不用拉取也不用合并
            if (lHash == rHash) {
                val forceUpload = remoteMissingOnServer(shardId, lHash)
                val needBaseSave = bHash != lHash
                if (lHash == EMPTY_HASH) {
                    if (needBaseSave) baseShardsToDelete.add(shardId)
                    skipped++
                } else if (forceUpload || needBaseSave) {
                    val entries = readLocalShard(shardId)
                    if (forceUpload) {
                        shardsToUpload[shardId] = entries
                        uploaded++
                    } else {
                        skipped++
                    }
                    if (needBaseSave) baseShardsToSave[shardId] = entries
                } else {
                    skipped++
                }
                return ShardOutcome(mergedHash = lHash, newLocalEntries = null)
            }

            // 2. 远端与基线一致（或无基线但远端为空）：只有本机改过，合并结果就是本机
            if (rHash == bHash || (bHash == null && rHash == EMPTY_HASH)) {
                if (lHash == EMPTY_HASH) {
                    if (rHash != EMPTY_HASH && !remoteIsLegacy) remoteShardsToDelete.add(shardId)
                    baseShardsToDelete.add(shardId)
                    skipped++
                } else {
                    val entries = readLocalShard(shardId)
                    shardsToUpload[shardId] = entries
                    baseShardsToSave[shardId] = entries
                    uploaded++
                }
                return ShardOutcome(mergedHash = lHash, newLocalEntries = null)
            }

            // 3. 本机与基线一致（或无基线但本机为空）：只有远端改过，合并结果就是远端
            var prefetchedRemote: List<UserWordEntry>? = null
            if (lHash == bHash || (bHash == null && lHash == EMPTY_HASH)) {
                val entries = if (rHash == EMPTY_HASH) {
                    skipped++
                    emptyList()
                } else {
                    getRemoteEntries(shardId, dictId)
                }
                if (remoteEntriesTrusted(entries, rHash)) {
                    if (rHash == EMPTY_HASH) {
                        baseShardsToDelete.add(shardId)
                    } else {
                        baseShardsToSave[shardId] = entries
                        if (remoteMissingOnServer(shardId, rHash)) {
                            shardsToUpload[shardId] = entries
                            uploaded++
                        }
                    }
                    return ShardOutcome(mergedHash = rHash, newLocalEntries = entries)
                }
                // 远端分片和清单对不上（上一轮只传了一半，或别的设备正传到一半）：按不知道基线合并
                prefetchedRemote = entries
            }

            // 4. 两侧都改过同一个分片：只对这个分片做三路合并
            val lEntries = if (lHash == EMPTY_HASH) emptyList() else readLocalShard(shardId)
            val rEntries = prefetchedRemote
                ?: if (rHash == EMPTY_HASH) emptyList() else getRemoteEntries(shardId, dictId)
            val remoteTrusted = prefetchedRemote == null && remoteEntriesTrusted(rEntries, rHash)
            val loadedBase = if (!remoteTrusted || bHash == null || bHash == EMPTY_HASH) {
                null
            } else {
                loadBaseShard(shardId)
            }
            val missingBaseFile = bHash != null && bHash != EMPTY_HASH && loadedBase == null
            val bEntries = loadedBase.orEmpty()
            val mergedEntries = SyncMerge.mergeEntries(bEntries, lEntries, rEntries)
            val mHash = canonicalEntriesHash(mergedEntries)
            if (mHash == EMPTY_HASH) {
                if (rHash != EMPTY_HASH && !remoteIsLegacy) remoteShardsToDelete.add(shardId)
                if (bHash != EMPTY_HASH) baseShardsToDelete.add(shardId)
            } else {
                if (mHash != rHash || !remoteTrusted || remoteMissingOnServer(shardId, mHash)) {
                    shardsToUpload[shardId] = mergedEntries
                    uploaded++
                }
                if (mHash != bHash || missingBaseFile) {
                    baseShardsToSave[shardId] = mergedEntries
                }
            }
            return ShardOutcome(
                mergedHash = mHash,
                newLocalEntries = if (mHash != lHash) mergedEntries else null,
            )
        }

        val baseOutcome = reconcileShard(
            shardId = BASE_SHARD_ID,
            bHash = baseManifest?.baseHash,
            lHash = localManifest.baseHash,
            rHash = remoteManifest.baseHash,
        )
        val learnedOutcome = reconcileShard(
            shardId = LEARNED_SHARD_ID,
            bHash = baseManifest?.learnedHash,
            lHash = localManifest.learnedHash,
            rHash = remoteManifest.learnedHash,
        )

        val baseDicts = baseManifest?.dictionaries.orEmpty().associateBy { it.id }
        val localDicts = localManifest.dictionaries.associateBy { it.id }
        val remoteDicts = remoteManifest.dictionaries.associateBy { it.id }
        val allIds = LinkedHashSet<String>().apply {
            addAll(baseDicts.keys)
            addAll(localDicts.keys)
            addAll(remoteDicts.keys)
        }
        val mergedDicts = ArrayList<SyncDictManifest>(allIds.size)
        for (id in allIds) {
            val b = baseDicts[id]
            val l = localDicts[id]
            val r = remoteDicts[id]
            val shardId = dictShardId(id)
            when {
                l != null && r != null -> {
                    val outcome = reconcileShard(
                        shardId = shardId,
                        bHash = b?.entriesHash,
                        lHash = l.entriesHash,
                        rHash = r.entriesHash,
                        dictId = id,
                    )
                    if (outcome.newLocalEntries != null) {
                        updatedDictionaries[id] = outcome.newLocalEntries
                    }
                    val template = when {
                        l.metaEquals(b) && !r.metaEquals(b) -> r
                        else -> l
                    }
                    val enabled = mergeEnabled(b?.enabled, l.enabled, r.enabled)
                    mergedDicts.add(
                        template.copy(
                            enabled = enabled,
                            entriesHash = outcome.mergedHash,
                        ),
                    )
                }

                l != null -> {
                    // 只有本地有：与基线完全相同说明远端删了它
                    if (b != null && l.metaEquals(b) && l.entriesHash == b.entriesHash) {
                        baseShardsToDelete.add(shardId)
                        skipped++
                        continue
                    }
                    mergedDicts.add(l)
                    if (l.entriesHash == EMPTY_HASH) {
                        if (b != null && b.entriesHash != EMPTY_HASH) baseShardsToDelete.add(shardId)
                        skipped++
                    } else {
                        val entries = readLocalShard(shardId)
                        shardsToUpload[shardId] = entries
                        uploaded++
                        if (b?.entriesHash != l.entriesHash) {
                            baseShardsToSave[shardId] = entries
                        }
                    }
                }

                r != null -> {
                    // 只有远端有：与基线完全相同说明本地删了它
                    if (b != null && r.metaEquals(b) && r.entriesHash == b.entriesHash) {
                        if (r.entriesHash != EMPTY_HASH && !remoteIsLegacy) {
                            remoteShardsToDelete.add(shardId)
                        }
                        baseShardsToDelete.add(shardId)
                        skipped++
                        continue
                    }
                    val entries = if (r.entriesHash == EMPTY_HASH) {
                        skipped++
                        emptyList()
                    } else {
                        getRemoteEntries(shardId, id)
                    }
                    // 分片与清单对不上时以分片原文为准，并把清单改成它的真实哈希重新传一次
                    val actualHash = if (remoteEntriesTrusted(entries, r.entriesHash)) {
                        r.entriesHash
                    } else {
                        canonicalEntriesHash(entries)
                    }
                    mergedDicts.add(r.copy(entriesHash = actualHash))
                    updatedDictionaries[id] = entries
                    if (actualHash == EMPTY_HASH) {
                        baseShardsToDelete.add(shardId)
                    } else {
                        baseShardsToSave[shardId] = entries
                        if (actualHash != r.entriesHash || remoteMissingOnServer(shardId, actualHash)) {
                            shardsToUpload[shardId] = entries
                            uploaded++
                        }
                    }
                }

                b != null -> {
                    baseShardsToDelete.add(shardId)
                }
            }
        }

        val sortedMergedDicts = mergedDicts.sortedBy { it.id }.distinctBy { it.id }
        val sortedLocalDicts = localManifest.dictionaries.sortedBy { it.id }.distinctBy { it.id }
        val dictionariesChanged = sortedMergedDicts != sortedLocalDicts || updatedDictionaries.isNotEmpty()

        val baseStatsMap = baseManifest?.statsMonths.orEmpty().associateBy { it.month }
        val localStatsMap = localManifest.statsMonths.associateBy { it.month }
        val remoteStatsMap = remoteManifest.statsMonths.associateBy { it.month }
        val allMonths = LinkedHashSet<String>()
        allMonths.addAll(baseStatsMap.keys)
        allMonths.addAll(localStatsMap.keys)
        allMonths.addAll(remoteStatsMap.keys)

        fun getRemoteStats(shardId: String, month: String): List<TypingStats> {
            if (legacySnapshot != null) {
                val prefix = "$month-"
                return legacySnapshot.typingStats.filter { it.date.startsWith(prefix) }
            }
            downloaded++
            return fetchRemoteStatsShard(shardId)
                ?: throw SyncBundleException("远端缺少输入统计分片：$shardId")
        }

        /** 同 [remoteEntriesTrusted]：远端统计分片是否就是清单里记的那一版。 */
        fun remoteStatsTrusted(days: List<TypingStats>, rHash: String): Boolean =
            remoteIsLegacy || statsShardHash(days) == rHash

        /**
         * 两侧都改过某个月（或远端分片不可信）时的合并。
         *
         * 统计是累加量，基线不可信时绝不能按「基线 + 两侧增量」相加：
         * - 整个基线都没有（第一次连这个目标、换了云端 / WebDAV / 账号 / 路径、退出重登）；
         * - 清单里记着这个月的基线，基线分片却读不出来；
         * - 远端分片和清单对不上。
         * 这三种都按 [TypingStatsSync.mergeDay] 的 unknownBase 逐项取大。
         * 基线在、只是这个月 / 这一天是新的，两侧各打各的，照旧相加。
         */
        fun mergeStatsMonth(
            month: String,
            shardId: String,
            bHash: String?,
            lHash: String,
            rHash: String,
            prefetchedRemote: List<TypingStats>?,
        ): String {
            val remoteDays = prefetchedRemote
                ?: if (rHash == EMPTY_HASH) emptyList() else getRemoteStats(shardId, month)
            val localDays = if (lHash == EMPTY_HASH) emptyList() else readLocalStatsShard(month)
            val remoteTrusted = prefetchedRemote == null && remoteStatsTrusted(remoteDays, rHash)
            var unknownBase = baseManifest == null || !remoteTrusted
            val baseDays = if (!unknownBase && bHash != null && bHash != EMPTY_HASH) {
                loadBaseStatsShard(shardId) ?: run {
                    unknownBase = true
                    emptyList()
                }
            } else {
                emptyList()
            }
            val merged = TypingStatsSync.mergeMonth(baseDays, localDays, remoteDays, unknownBase)
            val mHash = statsShardHash(merged)
            if (mHash != lHash) {
                updatedStatsMonths[month] = merged
            }
            if (mHash == EMPTY_HASH) {
                if (rHash != EMPTY_HASH && !remoteIsLegacy) remoteShardsToDelete.add(shardId)
                if (bHash != null) baseShardsToDelete.add(shardId)
            } else {
                if (mHash != rHash || !remoteTrusted || remoteMissingOnServer(shardId, mHash)) {
                    statsShardsToUpload[shardId] = merged
                    uploaded++
                }
                if (mHash != bHash || unknownBase) {
                    baseStatsShardsToSave[shardId] = merged
                }
            }
            return mHash
        }

        val mergedStatsMonths = ArrayList<SyncStatsManifest>()
        for (month in allMonths.sorted()) {
            val shardId = statsShardId(month)
            val bHash = baseStatsMap[month]?.hash
            val lHash = localStatsMap[month]?.hash ?: EMPTY_HASH
            val rHash = remoteStatsMap[month]?.hash ?: EMPTY_HASH
            val mergedHash = when {
                lHash == rHash -> {
                    val forceUpload = remoteMissingOnServer(shardId, lHash)
                    val needBaseSave = bHash != lHash
                    if (lHash == EMPTY_HASH) {
                        if (needBaseSave) baseShardsToDelete.add(shardId)
                        skipped++
                    } else if (forceUpload || needBaseSave) {
                        val days = readLocalStatsShard(month)
                        if (forceUpload) {
                            statsShardsToUpload[shardId] = days
                            uploaded++
                        } else {
                            skipped++
                        }
                        if (needBaseSave) baseStatsShardsToSave[shardId] = days
                    } else {
                        skipped++
                    }
                    lHash
                }

                rHash == bHash || (bHash == null && rHash == EMPTY_HASH) -> {
                    if (lHash == EMPTY_HASH) {
                        if (rHash != EMPTY_HASH && !remoteIsLegacy) remoteShardsToDelete.add(shardId)
                        baseShardsToDelete.add(shardId)
                        skipped++
                    } else {
                        val days = readLocalStatsShard(month)
                        statsShardsToUpload[shardId] = days
                        baseStatsShardsToSave[shardId] = days
                        uploaded++
                    }
                    lHash
                }

                lHash == bHash || (bHash == null && lHash == EMPTY_HASH) -> {
                    val days = if (rHash == EMPTY_HASH) {
                        skipped++
                        emptyList()
                    } else {
                        getRemoteStats(shardId, month)
                    }
                    if (remoteStatsTrusted(days, rHash)) {
                        updatedStatsMonths[month] = days
                        if (rHash == EMPTY_HASH) {
                            baseShardsToDelete.add(shardId)
                        } else {
                            baseStatsShardsToSave[shardId] = days
                            if (remoteMissingOnServer(shardId, rHash)) {
                                statsShardsToUpload[shardId] = days
                                uploaded++
                            }
                        }
                        rHash
                    } else {
                        // 远端分片和清单对不上：不能信这一版对应的基线，按不知道基线合并
                        mergeStatsMonth(month, shardId, bHash, lHash, rHash, prefetchedRemote = days)
                    }
                }

                else -> mergeStatsMonth(month, shardId, bHash, lHash, rHash, prefetchedRemote = null)
            }
            if (mergedHash != EMPTY_HASH) {
                mergedStatsMonths.add(SyncStatsManifest(month = month, hash = mergedHash))
            }
        }

        fun reconcileIntelShard(
            shardId: String,
            bHash: String?,
            lHash: String,
            rHash: String,
        ): String {
            if (!intelSyncEnabled) {
                return rHash
            }
            if ((bHash ?: EMPTY_HASH) == EMPTY_HASH && lHash == EMPTY_HASH && rHash == EMPTY_HASH) {
                return EMPTY_HASH
            }
            fun remoteIntelTrusted(text: String, expectedHash: String): Boolean =
                remoteIsLegacy || intelShardHash(shardId, text) == expectedHash

            if (lHash == rHash) {
                val forceUpload = remoteMissingOnServer(shardId, lHash)
                val needBaseSave = bHash != lHash
                if (lHash == EMPTY_HASH) {
                    if (needBaseSave) baseShardsToDelete.add(shardId)
                    skipped++
                } else if (forceUpload || needBaseSave) {
                    val text = readLocalIntelShard(shardId)
                    if (forceUpload) {
                        intelShardsToUpload[shardId] = text
                        uploaded++
                    } else {
                        skipped++
                    }
                    if (needBaseSave) baseIntelShardsToSave[shardId] = text
                } else {
                    skipped++
                }
                return lHash
            }

            if (rHash == bHash || (bHash == null && rHash == EMPTY_HASH)) {
                if (lHash == EMPTY_HASH) {
                    if (rHash != EMPTY_HASH && !remoteIsLegacy) remoteShardsToDelete.add(shardId)
                    baseShardsToDelete.add(shardId)
                    skipped++
                } else {
                    val text = readLocalIntelShard(shardId)
                    intelShardsToUpload[shardId] = text
                    baseIntelShardsToSave[shardId] = text
                    uploaded++
                }
                return lHash
            }

            var prefetchedRemote: String? = null
            if (lHash == bHash || (bHash == null && lHash == EMPTY_HASH)) {
                val raw = if (rHash == EMPTY_HASH) {
                    skipped++
                    ""
                } else {
                    downloaded++
                    fetchRemoteIntelShard(shardId)
                        ?: throw SyncBundleException("远端缺少个人智能分片：$shardId")
                }
                val canonicalRemote = canonicalIntelText(shardId, raw)
                if (remoteIntelTrusted(canonicalRemote, rHash)) {
                    if (rHash == EMPTY_HASH) {
                        baseShardsToDelete.add(shardId)
                    } else {
                        baseIntelShardsToSave[shardId] = canonicalRemote
                        if (remoteMissingOnServer(shardId, rHash)) {
                            intelShardsToUpload[shardId] = canonicalRemote
                            uploaded++
                        }
                    }
                    updatedIntelShards[shardId] = canonicalRemote
                    return rHash
                }
                prefetchedRemote = canonicalRemote
            }

            val lText = if (lHash == EMPTY_HASH) "" else readLocalIntelShard(shardId)
            val rText = prefetchedRemote ?: if (rHash == EMPTY_HASH) {
                ""
            } else {
                downloaded++
                val raw = fetchRemoteIntelShard(shardId)
                    ?: throw SyncBundleException("远端缺少个人智能分片：$shardId")
                canonicalIntelText(shardId, raw)
            }
            val remoteTrusted = prefetchedRemote == null && remoteIntelTrusted(rText, rHash)
            val loadedBase = if (!remoteTrusted || bHash == null || bHash == EMPTY_HASH) {
                null
            } else {
                loadBaseIntelShard?.invoke(shardId)
            }
            val missingBaseFile = bHash != null && bHash != EMPTY_HASH && loadedBase == null
            val bText = loadedBase.orEmpty()
            val mergedText = SyncMerge.mergeIntelShardText(shardId, bText, lText, rText)
            val mHash = intelShardHash(shardId, mergedText)
            if (mHash == EMPTY_HASH) {
                if (rHash != EMPTY_HASH && !remoteIsLegacy) remoteShardsToDelete.add(shardId)
                if (bHash != EMPTY_HASH) baseShardsToDelete.add(shardId)
            } else {
                if (mHash != rHash || !remoteTrusted || remoteMissingOnServer(shardId, mHash)) {
                    intelShardsToUpload[shardId] = mergedText
                    uploaded++
                }
                if (mHash != bHash || missingBaseFile) {
                    baseIntelShardsToSave[shardId] = mergedText
                }
            }
            if (mHash != lHash) {
                updatedIntelShards[shardId] = mergedText
            }
            return mHash
        }

        val mergedIntelHashes = LinkedHashMap<String, String>()
        for (shardId in INTEL_SHARD_IDS) {
            mergedIntelHashes[shardId] = reconcileIntelShard(
                shardId = shardId,
                bHash = baseManifest?.intelHash(shardId),
                lHash = localManifest.intelHash(shardId),
                rHash = remoteManifest.intelHash(shardId),
            )
        }

        val mergedManifest = SyncManifest(
            baseHash = baseOutcome.mergedHash,
            learnedHash = learnedOutcome.mergedHash,
            dictionaries = sortedMergedDicts,
            meta = meta,
            statsMonths = mergedStatsMonths,
            pairsZhHash = mergedIntelHashes[PAIRS_ZH_SHARD_ID] ?: EMPTY_HASH,
            enLearnedHash = mergedIntelHashes[EN_LEARNED_SHARD_ID] ?: EMPTY_HASH,
            recentHash = mergedIntelHashes[RECENT_SHARD_ID] ?: EMPTY_HASH,
            blockedHash = mergedIntelHashes[BLOCKED_SHARD_ID] ?: EMPTY_HASH,
            quickPhrasesHash = mergedIntelHashes[QUICK_PHRASES_SHARD_ID] ?: EMPTY_HASH,
        )
        val mergedHash = mergedManifest.fingerprint()
        val needManifestUpload = remoteIsLegacy ||
            !mergedManifest.contentEquals(remoteManifest) ||
            shardsToUpload.isNotEmpty() ||
            statsShardsToUpload.isNotEmpty() ||
            intelShardsToUpload.isNotEmpty() ||
            remoteShardsToDelete.isNotEmpty()
        val needBaseManifestSave = !mergedManifest.contentEquals(baseManifest) ||
            baseShardsToSave.isNotEmpty() ||
            baseStatsShardsToSave.isNotEmpty() ||
            baseIntelShardsToSave.isNotEmpty() ||
            baseShardsToDelete.isNotEmpty()

        return ReconcilePlan(
            mergedManifest = mergedManifest,
            mergedHash = mergedHash,
            shardsToUpload = shardsToUpload,
            remoteShardsToDelete = remoteShardsToDelete,
            needManifestUpload = needManifestUpload,
            localDelta = SyncLocalDelta(
                newBase = baseOutcome.newLocalEntries,
                newLearned = learnedOutcome.newLocalEntries,
                updatedDictionaries = updatedDictionaries,
                dictionaries = sortedMergedDicts,
                dictionariesChanged = dictionariesChanged,
                updatedStatsMonths = updatedStatsMonths,
                newPairsZh = updatedIntelShards[PAIRS_ZH_SHARD_ID]?.let(::parseWordPairs),
                newEnLearned = updatedIntelShards[EN_LEARNED_SHARD_ID]?.let(::parseEnglishLearned),
                newRecent = updatedIntelShards[RECENT_SHARD_ID]?.let(::parseRecentWords),
                newBlocked = updatedIntelShards[BLOCKED_SHARD_ID]?.let(::parseBlockedWords),
                newQuickPhrases = updatedIntelShards[QUICK_PHRASES_SHARD_ID]?.let {
                    canonicalQuickPhrases(QuickPhrases.decode(it))
                },
            ),
            baseShardsToSave = baseShardsToSave,
            baseShardsToDelete = baseShardsToDelete,
            needBaseManifestSave = needBaseManifestSave,
            downloadedShards = downloaded,
            uploadedShards = uploaded,
            skippedShards = skipped,
            statsShardsToUpload = statsShardsToUpload,
            baseStatsShardsToSave = baseStatsShardsToSave,
            localShardsRead = localShardsRead,
            localStatsShardsRead = localStatsShardsRead,
            intelShardsToUpload = intelShardsToUpload,
            baseIntelShardsToSave = baseIntelShardsToSave,
            localIntelShardsRead = localIntelShardsRead,
        )
    }

    private fun mergeEnabled(base: Boolean?, local: Boolean, remote: Boolean): Boolean = when {
        local == remote -> local
        local == base -> remote
        remote == base -> local
        else -> local
    }

    private class CountingSink(
        private val out: OutputStream,
        private val limit: Long,
    ) : OutputStream() {

        private var total = 0L

        override fun write(byte: Int) {
            count(1)
            out.write(byte)
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            count(length)
            out.write(bytes, offset, length)
        }

        override fun flush() = out.flush()

        override fun close() = out.close()

        private fun count(length: Int) {
            total += length
            if (total > limit) throw SyncBundleException("同步分片太大了")
        }
    }

    private fun readLimited(input: InputStream, limit: Long): ByteArray {
        if (limit <= 0) throw SyncBundleException("同步分片太大了")
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var read = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            read += count
            if (read > limit) throw SyncBundleException("同步分片太大了")
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }
}
