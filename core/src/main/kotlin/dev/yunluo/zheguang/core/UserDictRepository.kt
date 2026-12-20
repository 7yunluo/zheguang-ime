// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.File
import java.io.IOException
import java.io.Writer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 用户词库与词库的存储。
 *
 * 用户词库是自己的词：手动词在 `user_words.txt`、自动学习词在 `learned.txt`，
 * 从 rime userdb 导入的词也算用户词库，但按份存在 `dicts/<id>.txt` 里（清单 `dicts.tsv`，来源 `user`）。
 * 下载与词表导入的整份词表是「词库」，同样在 `dicts/` 下，来源 `download` / `import`。
 */
class UserDictRepository(private val root: File) {

    /** 一份下载或导入的词库。 */
    data class Dictionary(
        val id: String,
        val title: String,
        val summary: String,
        val license: String,
        val source: String,
        val enabled: Boolean,
        val count: Int,
        val bytes: Long,
    )

    /** 新建词库时要写的信息。 */
    data class DictionaryMeta(
        val id: String,
        val title: String,
        val summary: String,
        val license: String,
        val source: String = SOURCE_DOWNLOAD,
    )

    /** 词库来源：在线下载。 */
    companion object {
        const val SOURCE_DOWNLOAD = "download"

        /** 词库来源：从文件导入的词表。 */
        const val SOURCE_IMPORT = "import"

        /** 词库来源：从 rime userdb 导入的用户词库，优先级高于下载的词库。 */
        const val SOURCE_USER = "user"

        /** 词面归一成简体的标记文件，写过就不再跑迁移。 */
        private const val HAN_MARKER = "han_variants.v1"

        /** 重建学习词库时写的备份文件名。 */
        private const val LEARNED_BACKUP = "learned-backup.txt"

        /** 按词库目录共享的写锁，同一个目录的所有实例互斥。 */
        private val rootLocks = ConcurrentHashMap<String, ReentrantLock>()

        /** 按词库目录共享的仓库实例，避免 IME 服务、设置页与同步各自常驻一份大缓存。 */
        private val sharedInstances = ConcurrentHashMap<String, UserDictRepository>()

        /** 返回 [root] 对应的进程级共享实例。 */
        fun shared(root: File): UserDictRepository {
            val key = runCatching { root.canonicalPath }.getOrElse { root.absolutePath }
            return sharedInstances.computeIfAbsent(key) { UserDictRepository(root) }
        }

        private fun lockFor(root: File): ReentrantLock {
            val key = runCatching { root.canonicalPath }.getOrElse { root.absolutePath }
            return rootLocks.computeIfAbsent(key) { ReentrantLock() }
        }
    }

    /** 词库统计，给设置页显示用。 */
    data class Summary(
        val manual: Int = 0,
        val learned: Int = 0,
        val imported: Int = 0,
        val importedWords: Int = 0,
        val dictionaries: Int = 0,
        val enabledDictionaries: Int = 0,
        val dictionaryWords: Int = 0,
    ) {
        /** 用户自己添的和学会的条数。 */
        val userCount: Int get() = manual + learned

        /** 连导入的用户词库一起算的条数；几份导入之间有同词时会略多。 */
        val userTotal: Int get() = userCount + importedWords
    }

    private val baseFile = File(root, "user_words.txt")

    /** 自动学习到的词与手动词分开存，学一个词不会触发 rime 自定义短语重建。 */
    private val learnedFile = File(root, "learned.txt")

    /** 近期学过字词的最近使用时间（`词\tUnix秒`），独立旁路落盘不影响云同步格式。 */
    private val recentFile = File(root, "learned_recent.tsv")
    private val dictsDir = File(root, "dicts")
    private val manifestFile = File(root, "dicts.tsv")

    /** 旧版把下载词库放在 downloads/ 与 downloads.tsv，第一次打开时搬过来。 */
    private val legacyDir = File(root, "downloads")
    private val legacyManifest = File(root, "downloads.tsv")

    /** 本实例所在目录的写锁。 */
    private val writeLock = lockFor(root)

    init {
        writeLock.withLock {
            migrateLegacy()
            migrateHanVariants()
        }
    }

    /* ---------------- 用户词库 ---------------- */

    /**
     * 用户词库：手动词、学习词与导入的用户词库。
     *
     * 同一词的次数相加，所以导入时带进来的次数是起始值，之后学到的次数直接累上去。
     * 导入那几十万条只在导入词库变化时读一遍，学词只让「自己的词」这一小段重新叠加。
     */
    fun userEntries(): List<UserWordEntry> {
        val key = version() + learnedStamp() + revision
        synchronized(userEntriesLock) {
            if (key == cachedUserEntriesKey) return cachedUserEntries
        }
        val imports = importedEntries()
        val own = ownEntries()
        val entries = when {
            own.isEmpty() -> imports
            imports.isEmpty() -> own
            else -> {
                // 只把较小的「自己的词」放进 Map，不为几十万条导入词常驻几十 MB 哈希索引
                val ownMap = LinkedHashMap<String, UserWordEntry>((own.size / 0.75f).toInt().coerceAtLeast(16) + 1)
                for (entry in own) {
                    ownMap["${entry.word}\t${entry.pinyin}"] = entry
                }
                val merged = ArrayList<UserWordEntry>(imports.size + own.size)
                for (entry in imports) {
                    val extra = ownMap.remove("${entry.word}\t${entry.pinyin}")
                    if (extra == null) {
                        merged.add(entry)
                    } else {
                        val total = (entry.count.toLong() + extra.count).coerceAtMost(UserWords.MAX_COUNT.toLong())
                        merged.add(entry.copy(count = total.toInt()))
                    }
                }
                merged.addAll(ownMap.values)
                merged
            }
        }
        synchronized(userEntriesLock) {
            cachedUserEntriesKey = key
            cachedUserEntries = entries
        }
        return entries
    }

    /** 手动词加学习词：用户自己添的和学会的，不含导入的用户词库。 */
    fun ownEntries(): List<UserWordEntry> = UserWords.merge(baseEntries() + learnedEntries())

    /** 手动词 + 学习词；[includeLearned] 为假时只给手动词（写 rime 用户词典用的那一份）。 */
    fun ownEntries(includeLearned: Boolean): List<UserWordEntry> =
        if (includeLearned) ownEntries() else UserWords.merge(baseEntries())

    /** 手动词表。 */
    fun baseEntries(): List<UserWordEntry> = readEntries(baseFile)

    /** 仅来自手动词表（`user_words.txt`）的键集合（`词\t拼音`），不含导入词库与自动学习。 */
    fun manualKeys(): Set<String> {
        val base = baseEntries()
        if (base.isEmpty()) return emptySet()
        val keys = HashSet<String>((base.size / 0.75f).toInt().coerceAtLeast(16) + 1)
        for (entry in base) {
            keys.add("${entry.word}\t${entry.pinyin}")
        }
        return keys
    }

    /** 读取持久化的最近使用时间（Unix 秒），自动清理超过 90 天的陈旧记录并在行数过多时压缩。 */
    fun readLastUsedSec(nowSec: Long = System.currentTimeMillis() / 1000L): Map<String, Long> = writeLock.withLock {
        if (!recentFile.isFile) return@withLock emptyMap()
        val result = HashMap<String, Long>()
        var rawLines = 0
        recentFile.forEachLine(Charsets.UTF_8) { line ->
            rawLines++
            if (line.isEmpty() || line[0] == '#') return@forEachLine
            val tab = line.indexOf('\t')
            if (tab <= 0 || tab + 1 >= line.length) return@forEachLine
            val word = line.substring(0, tab)
            val ts = line.substring(tab + 1).trim().toLongOrNull() ?: return@forEachLine
            if (ts <= 0L) return@forEachLine
            if (nowSec > 0L && nowSec - ts > UserPriorityOrder.WARM_MAX_AGE_SEC) return@forEachLine
            val prev = result[word]
            if (prev == null || ts > prev) result[word] = ts
        }
        if (rawLines >= 2000) {
            writeRecentMapLocked(result)
        }
        result
    }

    /** 追加记录某字/词的最近使用时间（Unix 秒）。 */
    fun recordLastUsed(word: String, unixSec: Long = System.currentTimeMillis() / 1000L) {
        val target = HanVariant.toSimplified(word)
        if (target.isEmpty() || unixSec <= 0L) return
        writeLock.withLock {
            recentFile.parentFile?.mkdirs()
            recentFile.appendText("$target\t$unixSec\n", Charsets.UTF_8)
        }
    }

    private fun removeRecentLocked(word: String) {
        if (!recentFile.isFile) return
        val kept = HashMap<String, Long>()
        var changed = false
        recentFile.forEachLine(Charsets.UTF_8) { line ->
            val tab = line.indexOf('\t')
            if (tab <= 0 || tab + 1 >= line.length) return@forEachLine
            val w = line.substring(0, tab)
            if (w == word) {
                changed = true
                return@forEachLine
            }
            val ts = line.substring(tab + 1).trim().toLongOrNull() ?: return@forEachLine
            if (ts > 0L) {
                val prev = kept[w]
                if (prev == null || ts > prev) kept[w] = ts
            }
        }
        if (changed) writeRecentMapLocked(kept)
    }

    private fun writeRecentMapLocked(map: Map<String, Long>) {
        val sb = StringBuilder(map.size * 18)
        for ((w, ts) in map) {
            sb.append(w).append('\t').append(ts).append('\n')
        }
        writeAtomically(recentFile, sb.toString())
    }

    /** 自动学习到的词。 */
    fun learnedEntries(): List<UserWordEntry> = readEntries(learnedFile)

    /**
     * 仅来源于自动学习（`learned.txt`）、未出现在手动词表或导入用户词库中的键集合（`词\t拼音`）。
     *
     * 内存规模严格受限于学习词条数，即使导入几十万条外部用户词库也不会产生大集合分配。
     */
    fun autoLearnedOnlyKeys(): Set<String> {
        val learned = learnedEntries()
        if (learned.isEmpty()) return emptySet()
        val keys = HashSet<String>((learned.size / 0.75f).toInt().coerceAtLeast(16) + 1)
        for (entry in learned) {
            keys.add("${entry.word}\t${entry.pinyin}")
        }
        for (entry in baseEntries()) {
            keys.remove("${entry.word}\t${entry.pinyin}")
        }
        if (keys.isEmpty()) return emptySet()
        for (entry in importedEntries()) {
            keys.remove("${entry.word}\t${entry.pinyin}")
            if (keys.isEmpty()) break
        }
        return keys
    }

    /** 用户词库导出文本：手动词、学习词与导入的用户词库都在里面。 */
    fun userText(): String = UserWords.format(userEntries())

    /** 覆盖写入手动词表。 */
    fun saveBase(entries: List<UserWordEntry>) {
        writeLock.withLock { writeAtomically(baseFile, UserWords.format(entries)) }
    }

    /** 添加或累加一条手动词。 */
    fun add(word: String, pinyin: String, count: Int = 1) {
        appendTo(baseFile, word, pinyin, count)
    }

    /** 记一个学到的词，词频累加。 */
    fun learn(word: String, pinyin: String, count: Int = 1) {
        appendTo(learnedFile, word, pinyin, count)
    }

    /** 组句准入只看本人累计次数，导入词库的初始权重另计。 */
    fun learnAndGetEntry(word: String, pinyin: String): UserWordEntry? =
        appendTo(learnedFile, word, pinyin, 1)

    /** 修改一条手动词。 */
    fun update(
        oldWord: String,
        oldPinyin: String,
        word: String,
        pinyin: String,
        count: Int,
    ) {
        val normalized = UserWords.normalizePinyin(oldPinyin)
        val target = HanVariant.toSimplified(oldWord)
        writeLock.withLock {
            // 学习词改成手动词：先从学习词里摘掉，避免两处都留一份
            saveLearned(learnedEntries().filterNot { it.word == target && it.pinyin == normalized })
            val updated = baseEntries().filterNot {
                it.word == target && it.pinyin == normalized
            }.toMutableList()
            updated.add(UserWordEntry(word, pinyin, count))
            saveBase(updated)
        }
    }

    /** 删除一条用户词，手动词与学习词都删。 */
    fun delete(word: String, pinyin: String) {
        val normalized = UserWords.normalizePinyin(pinyin)
        val target = HanVariant.toSimplified(word)
        writeLock.withLock {
            saveBase(baseEntries().filterNot { it.word == target && it.pinyin == normalized })
            val learned = learnedEntries()
            if (learned.any { it.word == target && it.pinyin == normalized }) {
                saveLearned(learned.filterNot { it.word == target && it.pinyin == normalized })
            }
        }
    }

    /** 删词的结果：动过哪几层，以及删掉了哪些词库里的条目。 */
    data class DeleteResult(
        val manual: Boolean = false,
        val learned: Boolean = false,
        val dictionaryTitles: List<String> = emptyList(),
    ) {
        /** 有没有真的删掉东西。 */
        val deleted: Boolean get() = manual || learned || dictionaryTitles.isNotEmpty()
    }

    /**
     * 从手动词、学习词与全部词库里删掉这个词。
     *
     * 给长按候选删除用：用户看不出词条来自哪一层，就一起删；
     */
    fun deleteWordEverywhere(word: String): DeleteResult {
        val target = HanVariant.toSimplified(word)
        writeLock.withLock {
            var manual = false
            var learned = false
            val titles = ArrayList<String>()
            val base = baseEntries()
            if (base.any { it.word == target }) {
                saveBase(base.filterNot { it.word == target })
                manual = true
            }
            val learnedWords = learnedEntries()
            if (learnedWords.any { it.word == target }) {
                saveLearned(learnedWords.filterNot { it.word == target })
                learned = true
            }
            removeRecentLocked(target)
            // 流式扫描每份词库是否含这个词，命中的那份才整份读出重写，避免为了删一个词把几十万条全拉进堆
            for (dictionary in dictionaries()) {
                if (!fileContainsWord(dictionaryFile(dictionary.id), target)) continue
                val entries = readDictionary(dictionary.id)
                if (entries.none { it.word == target }) continue
                writeEntries(dictionary.id, entries.filterNot { it.word == target })
                titles.add(dictionary.title)
            }
            if (manual || learned) UserDictSync.changed()
            if (titles.isNotEmpty()) UserDictSync.request()
            return DeleteResult(manual, learned, titles)
        }
    }

    /** 清空手动词表。 */
    fun clearBase() {
        writeLock.withLock {
            if (baseFile.exists()) baseFile.delete()
            revision++
            baseRevision++
            shardHashCache.remove("base")
        }
        // 手动词只在用户词典里，改完通知观察者，下次空闲推删除标记
        UserDictSync.changed()
    }

    /** 清空学习词表。 */
    fun clearLearned() {
        writeLock.withLock {
            if (learnedFile.exists()) learnedFile.delete()
            revision++
            learnedRevision++
            shardHashCache.remove("learned")
        }
        // 学习词不进静态表，只要清掉 rime 自己的用户词典
        UserDictSync.requestLearnedReset()
    }

    /** 覆盖写入学习词表，不动手动词与导入词库。 */
    fun saveLearnedEntries(entries: List<UserWordEntry>) {
        writeLock.withLock {
            saveLearned(entries)
        }
    }

    /**
     * 重建学习词库：先把学习词备份成一份词表，再清掉 rime 侧的学习词镜像并整份重推。
     *
     * 返回备份文件；没有学习词时返回 null，重建照做。
     */
    fun rebuildLearned(): File? {
        val backup = writeLock.withLock {
            val entries = learnedEntries()
            if (entries.isEmpty()) {
                null
            } else {
                val file = File(root, LEARNED_BACKUP)
                writeAtomically(file, UserWords.format(entries))
                file
            }
        }
        UserDictSync.requestLearnedRebuild()
        return backup
    }

    /** 批量导入到手动词表，replace 为 true 时覆盖；返回导入的条数。 */
    fun importEntries(entries: List<UserWordEntry>, replace: Boolean): Int {
        val incoming = UserWords.merge(entries)
        if (incoming.isEmpty()) throw IllegalArgumentException("没有可导入的词条")
        return writeLock.withLock {
            val target = if (replace) incoming else UserWords.merge(baseEntries() + incoming)
            saveBase(target)
            incoming.size
        }
    }

    /** 按文本导入到手动词表，replace 为 true 时覆盖。 */
    fun importText(text: String, replace: Boolean): Int =
        importEntries(UserWords.parseAuto(text), replace)

    /* ---------------- 词库 ---------------- */

    /** 全部已安装的词库，下载的与导入的都在这里。 */
    fun dictionaries(): List<Dictionary> {
        if (!manifestFile.isFile) return emptyList()
        val result = ArrayList<Dictionary>()
        manifestFile.readLines().forEach { line ->
            if (line.isBlank()) return@forEach
            val fields = line.split('\t')
            if (fields.size < 7) return@forEach
            val id = fields[0]
            if (!dictionaryFile(id).isFile) return@forEach
            // 旧清单只有七列，没有来源
            val source = if (fields.size >= 8) fields[4] else SOURCE_DOWNLOAD
            val offset = if (fields.size >= 8) 1 else 0
            result.add(
                Dictionary(
                    id = id,
                    title = fields[1],
                    summary = fields[2],
                    license = fields[3],
                    source = source,
                    enabled = fields[4 + offset] == "1",
                    count = fields[5 + offset].toIntOrNull() ?: 0,
                    bytes = fields[6 + offset].toLongOrNull() ?: 0L,
                ),
            )
        }
        return result
    }

    /** 读取一份词库的词条。 */
    fun dictionaryEntries(id: String): List<UserWordEntry> = readDictionary(id)

    /** 用户词库里的导入份（rime userdb 导入的那几份），属于用户词库，不跟下载词库混。 */
    fun importedDictionaries(): List<Dictionary> = dictionaries().filter { it.source == SOURCE_USER }

    /** 词表类词库：下载的与导入的词表。 */
    fun wordlistDictionaries(): List<Dictionary> = dictionaries().filter { it.source != SOURCE_USER }

    /**
     * 导入的用户词库的词条，加起来就是用户词库里的导入那一层。
     *
     * 按导入目录自己的指纹缓存：学词、改手动词都不让它重读，几十万条才不会每次弹键盘都解一遍。
     */
    fun importedEntries(): List<UserWordEntry> = importsContent()

    /** 这条词出现在哪几份导入的用户词库里（只算启用中的）。 */
    fun importedDictionaryIdsOf(word: String, pinyin: String): List<String> {
        val targetWord = HanVariant.toSimplified(word.trim())
        val targetPinyin = UserWords.normalizePinyin(pinyin)
        if (targetWord.isEmpty() || targetPinyin.isEmpty()) return emptyList()
        val ids = ArrayList<String>(1)
        for (dictionary in importedDictionaries()) {
            if (!dictionary.enabled) continue
            if (readDictionary(dictionary.id).any { it.word == targetWord && it.pinyin == targetPinyin }) {
                ids.add(dictionary.id)
            }
        }
        return ids
    }

    /** 改导入的用户词库里的某一条：出现在几份里就写回几份，返回改了几份。 */
    fun updateImportedEntry(
        oldWord: String,
        oldPinyin: String,
        word: String,
        pinyin: String,
        count: Int,
    ): Int {
        val ids = importedDictionaryIdsOf(oldWord, oldPinyin)
        for (id in ids) updateDictionaryEntry(id, oldWord, oldPinyin, word, pinyin, count)
        return ids.size
    }

    private fun importsContent(): List<UserWordEntry> {
        val key = importsStamp() + dictsRevision
        synchronized(importsLock) {
            if (key == cachedImportsKey) return cachedImports
        }
        val files = importedDictionaries().filter { it.enabled }.map { dictionaryFile(it.id) }
        val entries = when (files.size) {
            0 -> emptyList()
            1 -> readDictionaryFile(files[0])
            else -> {
                val merged = ArrayList<UserWordEntry>()
                UserWords.mergeSortedFiles(files) { word, pinyin, count ->
                    merged.add(UserWordEntry(word, pinyin, count))
                }
                merged
            }
        }
        synchronized(importsLock) {
            cachedImportsKey = key
            cachedImports = entries
        }
        return entries
    }

    /** 把一份 userdb 装进用户词库：按份存，标题用导入时的文件名。 */
    fun importUserWords(meta: DictionaryMeta, entries: List<UserWordEntry>): Dictionary {
        val parsed = UserWords.merge(entries)
        if (parsed.isEmpty()) throw IllegalArgumentException("没有可导入的词条")
        return install(meta.copy(source = SOURCE_USER), parsed)
    }

    /** 一份词库的文本（三列 TSV）。 */
    fun dictionaryText(id: String): String {
        val file = dictionaryFile(id)
        return if (file.isFile) file.readText() else ""
    }

    /** 安装或更新一份词库：下载与导入都走这里。 */
    fun installDictionary(meta: DictionaryMeta, text: String): Dictionary {
        val parsed = UserWords.parseAuto(text)
        if (parsed.isEmpty()) throw IllegalArgumentException("词库内容为空")
        return install(meta, parsed)
    }

    /** 安装或更新一份词库：词条已经解析好时直接落盘。 */
    fun installEntries(meta: DictionaryMeta, entries: List<UserWordEntry>): Dictionary {
        val parsed = UserWords.merge(entries)
        if (parsed.isEmpty()) throw IllegalArgumentException("词库内容为空")
        return install(meta, parsed)
    }

    /** 词条已经规整过，直接排序落盘，不再把整份内容拼成文本再解析一遍。 */
    private fun install(meta: DictionaryMeta, entries: List<UserWordEntry>): Dictionary =
        writeLock.withLock {
            dictsDir.mkdirs()
            val file = dictionaryFile(meta.id)
            writeEntries(file, entries)
            val dictionary = Dictionary(
                id = meta.id,
                title = meta.title,
                summary = meta.summary,
                license = meta.license,
                source = meta.source,
                enabled = true,
                count = entries.size,
                bytes = file.length(),
            )
            saveManifest(dictionaries().filterNot { it.id == meta.id } + dictionary)
            dictionary
        }

    /** 改一份词库里的一条词：词面、拼音、词频都能改。 */
    fun updateDictionaryEntry(
        id: String,
        oldWord: String,
        oldPinyin: String,
        word: String,
        pinyin: String,
        count: Int,
    ) {
        val normalized = UserWords.normalizePinyin(oldPinyin)
        val target = HanVariant.toSimplified(oldWord)
        writeLock.withLock {
            if (!dictionaryFile(id).isFile) return
            val updated = LinkedHashMap<String, UserWordEntry>()
            for (entry in readDictionary(id)) {
                if (entry.word == target && entry.pinyin == normalized) continue
                updated["${entry.word}\t${entry.pinyin}"] = entry
            }
            // 手工改词面也要归一，繁体写法在这里换成简体再写回
            val next = UserWords.merge(listOf(UserWordEntry(word, pinyin, count))).firstOrNull()
            if (next != null) {
                updated["${next.word}\t${next.pinyin}"] = next
            }
            writeEntries(id, updated.values.toList())
        }
    }

    /** 删一份词库里的一条词。 */
    fun removeDictionaryEntry(id: String, word: String, pinyin: String) {
        val normalized = UserWords.normalizePinyin(pinyin)
        val target = HanVariant.toSimplified(word)
        writeLock.withLock {
            if (!dictionaryFile(id).isFile) return
            writeEntries(id, readDictionary(id).filterNot { it.word == target && it.pinyin == normalized })
        }
    }

    /** 删除一份词库。 */
    fun removeDictionary(id: String) {
        writeLock.withLock {
            dictionaryFile(id).delete()
            shardHashCache.remove("dict:$id")
            saveManifest(dictionaries().filterNot { it.id == id })
            revision++
            dictsRevision++
            UserDictSync.request()
        }
    }

    /** 启用或停用一份词库。 */
    fun setDictionaryEnabled(id: String, enabled: Boolean) {
        writeLock.withLock {
            saveManifest(dictionaries().map { if (it.id == id) it.copy(enabled = enabled) else it })
        }
    }

    /** 统计：用户词库与词库各自多少条。 */
    fun summary(): Summary {
        val all = dictionaries()
        val base = baseEntries()
        val baseKeys = base.mapTo(HashSet<String>()) { "${it.word}\t${it.pinyin}" }
        val learned = learnedEntries().count { "${it.word}\t${it.pinyin}" !in baseKeys }
        val imported = all.filter { it.source == SOURCE_USER }
        val wordlists = all.filter { it.source != SOURCE_USER }
        return Summary(
            manual = base.size,
            learned = learned,
            imported = imported.size,
            importedWords = imported.filter { it.enabled }.sumOf { it.count },
            dictionaries = wordlists.size,
            enabledDictionaries = wordlists.count { it.enabled },
            dictionaryWords = wordlists.filter { it.enabled }.sumOf { it.count },
        )
    }

    /* ---------------- 同步与备份 ---------------- */

    /** 同步/备份用的用户词库快照：手动词、学习词与导入的用户词库。 */
    fun syncSnapshot(): SyncSnapshot = writeLock.withLock {
        val entryOrder = compareBy<UserWordEntry>({ it.pinyin }, { it.word })
        // parse / parseAuto 已经做过简体归一、非法项剔除与合并，这里只按 SyncSnapshot.canonical 的顺序排一遍
        SyncSnapshot(
            base = baseEntries().sortedWith(entryOrder),
            learned = learnedEntries().sortedWith(entryOrder),
            dictionaries = importedDictionaries()
                .sortedBy { it.id }
                .distinctBy { it.id }
                .map { dictionary ->
                    SyncDictionary(
                        id = dictionary.id,
                        title = dictionary.title,
                        summary = dictionary.summary,
                        license = dictionary.license,
                        enabled = dictionary.enabled,
                        entries = readDictionary(dictionary.id).sortedWith(entryOrder),
                    )
                },
        )
    }

    /**
     * 生成分片同步清单。
     *
     * 按各分片文件自身的时间戳、长度与写入代次缓存哈希；学词只重算 `learned.txt`，
     * 不会去重读手动词与几十万条导入用户词库。
     */
    fun syncManifest(meta: SyncBundle.Meta = SyncBundle.Meta()): SyncManifest = writeLock.withLock {
        val entryOrder = compareBy<UserWordEntry>({ it.pinyin }, { it.word })
        val baseHash = cachedOrComputeHash("base", baseFile, baseRevision) {
            baseEntries().sortedWith(entryOrder)
        }
        val learnedHash = cachedOrComputeHash("learned", learnedFile, learnedRevision) {
            learnedEntries().sortedWith(entryOrder)
        }
        val dicts = importedDictionaries()
            .sortedBy { it.id }
            .distinctBy { it.id }
            .map { dictionary ->
                val file = dictionaryFile(dictionary.id)
                val entriesHash = cachedOrComputeHash("dict:${dictionary.id}", file, dictsRevision) {
                    readDictionary(dictionary.id).sortedWith(entryOrder)
                }
                SyncDictManifest(
                    id = dictionary.id,
                    title = dictionary.title,
                    summary = dictionary.summary,
                    license = dictionary.license,
                    enabled = dictionary.enabled,
                    entriesHash = entriesHash,
                )
            }
        SyncManifest(
            baseHash = baseHash,
            learnedHash = learnedHash,
            dictionaries = dicts,
            meta = meta,
        )
    }

    /** 按分片 id 读取本地单个分片的规整词条（只读被请求的那一份）。 */
    fun readSyncShard(shardId: String): List<UserWordEntry> = writeLock.withLock {
        val entryOrder = compareBy<UserWordEntry>({ it.pinyin }, { it.word })
        when (shardId) {
            SyncShards.BASE_SHARD_ID -> baseEntries().sortedWith(entryOrder)
            SyncShards.LEARNED_SHARD_ID -> learnedEntries().sortedWith(entryOrder)
            else -> {
                val target = importedDictionaries().firstOrNull { SyncShards.dictShardId(it.id) == shardId }
                    ?: return@withLock emptyList()
                readDictionary(target.id).sortedWith(entryOrder)
            }
        }
    }

    /**
     * 按分片增量落盘：未变化的分片与词库清单不重写，只有词库层变了才触发静态短语表重建。
     */
    fun applySyncDelta(delta: SyncShards.SyncLocalDelta) {
        if (!delta.hasChanges) return
        val entryOrder = compareBy<UserWordEntry>({ it.pinyin }, { it.word })
        var manualOrLearnedChanged = false
        var dictsChanged = false
        writeLock.withLock {
            if (delta.newBase != null) {
                val canonical = SyncSnapshot.canonicalEntries(delta.newBase)
                writeAtomically(baseFile, notify = false) { UserWords.writeTo(it, canonical) }
                shardHashCache["base"] =
                    shardStamp(baseFile, baseRevision) to SyncShards.canonicalEntriesHash(canonical)
                manualOrLearnedChanged = true
            }
            if (delta.newLearned != null) {
                val canonical = SyncSnapshot.canonicalEntries(delta.newLearned)
                writeAtomically(learnedFile, notify = false) { UserWords.writeTo(it, canonical) }
                shardHashCache["learned"] =
                    shardStamp(learnedFile, learnedRevision) to SyncShards.canonicalEntriesHash(canonical)
                manualOrLearnedChanged = true
            }
            if (delta.dictionariesChanged) {
                dictsChanged = true
                val existingUserDicts = importedDictionaries().associateBy { it.id }
                val wanted = delta.dictionaries.mapTo(HashSet()) { it.id }
                for (id in existingUserDicts.keys) {
                    if (id !in wanted) {
                        dictionaryFile(id).delete()
                        shardHashCache.remove("dict:$id")
                    }
                }
                // 下载/导入的词表保持原样，只更新用户词库那几份
                val others = dictionaries().filter { it.source != SOURCE_USER }
                val otherIds = others.mapTo(HashSet()) { it.id }
                val installed = ArrayList<Dictionary>(delta.dictionaries.size)
                dictsDir.mkdirs()
                for (dictMeta in delta.dictionaries) {
                    require(dictMeta.id.isNotBlank() && dictMeta.id.none { it == '/' || it == '\\' || it == '\t' || it == '\n' }) {
                        "同步包里的词库 id 不合法"
                    }
                    require(dictMeta.id !in otherIds) {
                        "同步包里的词库与本地词库 id 冲突：${dictMeta.id}"
                    }
                    val file = dictionaryFile(dictMeta.id)
                    val updatedEntries = delta.updatedDictionaries[dictMeta.id]
                    val count: Int
                    if (updatedEntries != null || !file.isFile) {
                        val entries = UserWords.merge(updatedEntries.orEmpty()).sortedWith(entryOrder)
                        writeAtomically(file, notify = false) { writer ->
                            for (entry in entries) {
                                writer.write(entry.word)
                                writer.write("\t")
                                writer.write(entry.pinyin)
                                writer.write("\t")
                                writer.write(entry.count.toString())
                                writer.write("\n")
                            }
                        }
                        shardHashCache["dict:${dictMeta.id}"] =
                            shardStamp(file, dictsRevision) to SyncShards.canonicalEntriesHash(entries)
                        count = entries.size
                    } else {
                        count = existingUserDicts[dictMeta.id]?.count ?: readDictionary(dictMeta.id).size
                    }
                    installed.add(
                        Dictionary(
                            id = dictMeta.id,
                            title = dictMeta.title,
                            summary = dictMeta.summary,
                            license = dictMeta.license,
                            source = SOURCE_USER,
                            enabled = dictMeta.enabled,
                            count = count,
                            bytes = file.length(),
                        ),
                    )
                }
                writeAtomically(manifestFile, notify = false) {
                    for (item in others + installed) {
                        it.write(item.id)
                        it.write("\t")
                        it.write(item.title.replace('\t', ' '))
                        it.write("\t")
                        it.write(item.summary.replace('\t', ' '))
                        it.write("\t")
                        it.write(item.license.replace('\t', ' '))
                        it.write("\t")
                        it.write(item.source)
                        it.write("\t")
                        it.write(if (item.enabled) "1" else "0")
                        it.write("\t")
                        it.write(item.count.toString())
                        it.write("\t")
                        it.write(item.bytes.toString())
                        it.write("\n")
                    }
                }
            }
        }
        // 等锁外再通知：词库变了才重建静态短语表，手动词与学习词变了只走观察者
        if (dictsChanged) {
            UserDictSync.request()
        } else if (manualOrLearnedChanged) {
            UserDictSync.changed()
        }
    }

    /**
     * 用快照替换用户词库层。
     *
     * 下载与导入的整份词表不动，只覆盖有变化的手动词、学习词与导入的用户词库；
     * 快照里没有的导入用户词库会被删掉，这样另一台设备上的删除也能同步过来。
     */
    fun restoreSyncSnapshot(snapshot: SyncSnapshot) {
        val next = snapshot.canonical()
        val currentManifest = syncManifest()
        val nextManifest = SyncShards.manifestOf(next)
        val currentDicts = currentManifest.dictionaries.associateBy { it.id }
        val updatedDicts = LinkedHashMap<String, List<UserWordEntry>>()
        for (dict in next.dictionaries) {
            val nextHash = nextManifest.dictionaries.first { it.id == dict.id }.entriesHash
            if (currentDicts[dict.id]?.entriesHash != nextHash || !dictionaryFile(dict.id).isFile) {
                updatedDicts[dict.id] = dict.entries
            }
        }
        val delta = SyncShards.SyncLocalDelta(
            newBase = if (nextManifest.baseHash != currentManifest.baseHash || (next.base.isNotEmpty() && !baseFile.isFile)) next.base else null,
            newLearned = if (nextManifest.learnedHash != currentManifest.learnedHash || (next.learned.isNotEmpty() && !learnedFile.isFile)) next.learned else null,
            updatedDictionaries = updatedDicts,
            dictionaries = nextManifest.dictionaries,
            dictionariesChanged = nextManifest.dictionaries != currentManifest.dictionaries || updatedDicts.isNotEmpty(),
        )
        applySyncDelta(delta)
    }

    /* ---------------- 喂给引擎 ---------------- */

    /** 静态层的词条：导入的用户词库加启用中的词库；手动词与学习词走 rime 用户词典，不在这一层。 */
    fun staticEntries(): List<UserWordEntry> {
        val result = ArrayList<UserWordEntry>()
        forEachStaticEntry { word, pinyin, count -> result.add(UserWordEntry(word, pinyin, count)) }
        return result
    }

    /** 把静态层（启用中的导入词库与下载词表）的词面直接收进 [dest]，不在内存里常驻十几万条完整词条。 */
    fun addStaticWordsTo(dest: MutableCollection<String>) {
        for (entry in importedEntries()) dest.add(entry.word)
        for (dictionary in dictionaries()) {
            if (!dictionary.enabled || dictionary.source == SOURCE_USER) continue
            UserWords.forEachWord(dictionaryFile(dictionary.id)) { dest.add(it) }
        }
    }

    /**
     * 流式遍历静态层词条（启用中的导入用户词库 + 启用中的词表），按 `(拼音, 词面)` 去重合并并保留较大词频。
     *
     * 写 rime 静态短语表走这里，不把几十万条整份拼成一根巨型字符串常驻堆内存。
     */
    fun forEachStaticEntry(emit: (word: String, pinyin: String, count: Int) -> Unit) {
        val files = dictionaries().filter { it.enabled }.map { dictionaryFile(it.id) }
        UserWords.mergeSortedFiles(files, emit = emit)
    }

    /**
     * 流式遍历全量词条（手动词 + 学习词 + 静态层），用户词典通道不可用时降级写短语表用。
     *
     * 保持与 [userEntries] 相同的叠加语义：手动词/学习词与导入用户词库同词频相加，再与下载词表取较大词频。
     */
    fun forEachFullEntry(emit: (word: String, pinyin: String, count: Int) -> Unit) {
        val own = ownEntries()
        val enabledFiles = dictionaries().filter { it.enabled }.map { dictionaryFile(it.id) }
        if (own.isEmpty()) {
            UserWords.mergeSortedFiles(enabledFiles, emit = emit)
            return
        }
        val extra = ArrayList<UserWordEntry>(own.size)
        val imported = importedEntries()
        if (imported.isEmpty()) {
            extra.addAll(own)
        } else {
            // 只为较小的 own 建 Map，扫描导入层把命中项的词频相加后一起参与多路归并
            val ownMap = LinkedHashMap<String, UserWordEntry>((own.size / 0.75f).toInt().coerceAtLeast(16) + 1)
            for (entry in own) ownMap["${entry.word}\t${entry.pinyin}"] = entry
            for (entry in imported) {
                val mine = ownMap.remove("${entry.word}\t${entry.pinyin}") ?: continue
                val total = (entry.count.toLong() + mine.count).coerceAtMost(UserWords.MAX_COUNT.toLong())
                extra.add(mine.copy(count = total.toInt()))
            }
            extra.addAll(ownMap.values)
        }
        extra.sortWith(compareBy({ it.pinyin }, { it.word }))
        UserWords.mergeSortedFiles(enabledFiles, extraSorted = extra, emit = emit)
    }

    /** 推给 rime 静态短语表的文本；按需格式化，不再把十几兆大字符串常驻内存。 */
    fun staticText(): String = buildString {
        forEachStaticEntry { word, pinyin, count ->
            append(word).append('\t').append(pinyin).append('\t').append(count).append('\n')
        }
    }

    /** 静态层的版本：只看导入的用户词库与词库清单，学词、改手动词都不改变它。 */
    fun staticVersion(): String = buildString {
        // 清单读内容算指纹：只改启停时文件长短不变，光看时间戳认不出来
        append("manifest=").append(manifestFile.length()).append(':')
        if (manifestFile.isFile) append(manifestFile.readText().hashCode())
        append('|')
        dictsDir.listFiles()?.sortedBy { it.name }?.forEach { appendVersion(this, it) }
    }

    /** 手动词与学习词的版本，用户词典通道按它判断要不要重推。 */
    fun ownStamp(): String = buildString {
        appendVersion(this, baseFile)
        appendVersion(this, learnedFile)
    }

    /** 整份词库文本：手动词、学习词加启用中的词库，用户词典通道不可用时降级用。 */
    fun fullText(): String = buildString {
        forEachFullEntry { word, pinyin, count ->
            append(word).append('\t').append(pinyin).append('\t').append(count).append('\n')
        }
    }

    /** 推给 rime 的整份内容版本。 */
    fun version(): String = buildString {
        appendVersion(this, baseFile)
        appendVersion(this, manifestFile)
        dictsDir.listFiles()?.sortedBy { it.name }?.forEach { appendVersion(this, it) }
    }

    /* ---------------- 内部 ---------------- */

    private val importsLock = Any()
    private var cachedImportsKey: String? = null
    private var cachedImports: List<UserWordEntry> = emptyList()

    /** 用户词库那层的读取缓存；文件或写入代次变了才重新解析。 */
    private val userEntriesLock = Any()
    private var cachedUserEntriesKey: String? = null
    private var cachedUserEntries: List<UserWordEntry> = emptyList()

    /** 本实例写过的次数，文件时间戳同毫秒时也能让缓存失效。 */
    @Volatile
    private var revision: Int = 0

    @Volatile
    private var baseRevision: Int = 0

    @Volatile
    private var learnedRevision: Int = 0

    /** 只数词库那里的写：学词不该让导入词库跟着重读。 */
    @Volatile
    private var dictsRevision: Int = 0

    /** 分片哈希缓存：键是分片名，值是 `文件版本戳 → SHA-256`。 */
    private val shardHashCache = ConcurrentHashMap<String, Pair<String, String>>()

    private fun fileContainsWord(file: File, target: String): Boolean {
        if (!file.isFile) return false
        var found = false
        UserWords.forEachWord(file) { word ->
            if (!found && word == target) found = true
        }
        return found
    }

    private fun readDictionaryFile(file: File): List<UserWordEntry> =
        if (file.isFile) UserWords.parseAuto(file) else emptyList()

    private fun learnedStamp(): String = buildString { appendVersion(this, learnedFile) }

    /** 这份文件属于词库（清单或某份词库）时就该让导入词条缓存失效。 */
    private fun touchesDicts(file: File): Boolean =
        file == manifestFile || file.parentFile == dictsDir

    /** 只要导入的用户词库那份指纹：清单加词库目录。 */
    private fun importsStamp(): String = buildString {
        appendVersion(this, manifestFile)
        dictsDir.listFiles()?.sortedBy { it.name }?.forEach { appendVersion(this, it) }
    }

    private fun appendTo(file: File, word: String, pinyin: String, count: Int): UserWordEntry? =
        writeLock.withLock {
            // 词面在 merge 里已经归一成简体并做过合法性检查，落盘用归一后的那个，
            // 否则同一个词换个字形写进来会在文件里留下两行
            val entry = UserWords.merge(listOf(UserWordEntry(word, pinyin, count))).firstOrNull()
                ?: return@withLock null
            val current = readEntries(file).toMutableList()
            val key = "${entry.word}\t${UserWords.normalizePinyin(entry.pinyin)}"
            val index = current.indexOfFirst { "${it.word}\t${it.pinyin}" == key }
            if (index >= 0) {
                val old = current[index]
                val total = (old.count.toLong() + count).coerceIn(1, UserWords.MAX_COUNT.toLong())
                current[index] = old.copy(count = total.toInt())
            } else {
                current.add(entry)
            }
            writeAtomically(file, UserWords.format(current))
            if (index >= 0) current[index] else entry
        }

    private fun saveLearned(entries: List<UserWordEntry>) {
        writeAtomically(learnedFile, UserWords.format(entries))
    }

    private fun readEntries(file: File): List<UserWordEntry> =
        if (file.isFile) file.bufferedReader(Charsets.UTF_8).use(UserWords::parse) else emptyList()

    private fun readDictionary(id: String): List<UserWordEntry> {
        val file = dictionaryFile(id)
        return if (file.isFile) UserWords.parseAuto(file) else emptyList()
    }

    private fun dictionaryFile(id: String): File = File(dictsDir, "$id.txt")

    /** 写回一份词库，顺带把清单里的条数与字节更新掉。 */
    private fun writeEntries(id: String, entries: List<UserWordEntry>) {
        val file = dictionaryFile(id)
        writeAtomically(file, UserWords.format(entries))
        saveManifest(
            dictionaries().map {
                if (it.id == id) it.copy(count = entries.size, bytes = file.length()) else it
            },
        )
    }

    private fun saveManifest(dictionaries: List<Dictionary>) {
        val text = buildString {
            for (item in dictionaries) {
                append(item.id).append('\t')
                append(item.title.replace('\t', ' ')).append('\t')
                append(item.summary.replace('\t', ' ')).append('\t')
                append(item.license.replace('\t', ' ')).append('\t')
                append(item.source).append('\t')
                append(if (item.enabled) "1" else "0").append('\t')
                append(item.count).append('\t')
                append(item.bytes).append('\n')
            }
        }
        writeAtomically(manifestFile, text)
    }

    /** 把旧版的 downloads/ 目录与清单搬到 dicts/。 */
    private fun migrateLegacy() {        if (!legacyDir.isDirectory) return
        if (!dictsDir.exists() && !legacyDir.renameTo(dictsDir)) {
            legacyDir.copyRecursively(dictsDir, overwrite = true)
            legacyDir.deleteRecursively()
        }
        if (!legacyManifest.isFile) return
        if (!manifestFile.exists()) {
            if (!legacyManifest.renameTo(manifestFile)) {
                runCatching { manifestFile.writeText(legacyManifest.readText(), Charsets.UTF_8) }
                legacyManifest.delete()
            }
        } else {
            legacyManifest.delete()
        }
    }

    /**
     * 旧版把繁体写法原样存进词库，这里一次性把词面归成简体，简繁从此共用一套。
     *
     * 只重写真的含繁体写法的文件：文件没动过，喂给引擎的签名也就不变，不会白重建一遍短语表。
     */
    private fun migrateHanVariants() {
        val marker = File(root, HAN_MARKER)
        if (marker.isFile) return
        rewriteSimplified(baseFile, UserWords::parse)
        rewriteSimplified(learnedFile, UserWords::parse)
        val touched = ArrayList<String>()
        for (dictionary in dictionaries()) {
            if (rewriteSimplified(dictionaryFile(dictionary.id), UserWords::parseAuto)) {
                touched.add(dictionary.id)
            }
        }
        // 词库改过就把清单里的字节数一次更新掉，不用每份都重写一遍
        if (touched.isNotEmpty()) {
            val ids = touched.toHashSet()
            saveManifest(
                dictionaries().map {
                    if (it.id in ids) it.copy(bytes = dictionaryFile(it.id).length()) else it
                },
            )
        }
        runCatching {
            marker.parentFile?.mkdirs()
            marker.writeText("1", Charsets.UTF_8)
        }
    }

    /** 词面里还有繁体写法时按归一后的内容整份重写，返回有没有动过文件。 */
    private fun rewriteSimplified(file: File, parse: (String) -> List<UserWordEntry>): Boolean {
        if (!file.isFile) return false
        val text = file.readText()
        val changed = text.lineSequence().any { line ->
            val word = line.split('\t').firstOrNull()?.trim().orEmpty()
            word.isNotEmpty() && HanVariant.toSimplified(word) != word
        }
        if (!changed) return false
        writeAtomically(file, UserWords.format(parse(text)))
        return true
    }

    private fun appendVersion(builder: StringBuilder, file: File) {
        builder.append(file.name).append('=')
            .append(file.lastModified()).append(':').append(file.length()).append('|')
    }

    private fun shardStamp(file: File, generation: Int): String =
        if (!file.isFile) "missing:$generation" else "${file.lastModified()}:${file.length()}:$generation"

    private inline fun cachedOrComputeHash(
        key: String,
        file: File,
        generation: Int,
        loadCanonical: () -> List<UserWordEntry>,
    ): String {
        if (!file.isFile) return SyncShards.EMPTY_HASH
        val stamp = shardStamp(file, generation)
        val cached = shardHashCache[key]
        if (cached != null && cached.first == stamp) return cached.second
        val hash = SyncShards.canonicalFileHashOrNull(file) ?: SyncShards.canonicalEntriesHash(loadCanonical())
        shardHashCache[key] = stamp to hash
        return hash
    }

    private fun writeAtomically(file: File, text: String) = writeAtomically(file) { it.write(text) }

    /** 写一份词库文件；词条已经合并过，这里只按拼音排序。 */
    private fun writeEntries(file: File, entries: List<UserWordEntry>) {
        val sorted = entries.sortedWith(compareBy({ it.pinyin }, { it.word }))
        writeAtomically(file) { writer ->
            for (entry in sorted) {
                writer.write(entry.word)
                writer.write("\t")
                writer.write(entry.pinyin)
                writer.write("\t")
                writer.write(entry.count.toString())
                writer.write("\n")
            }
        }
    }

    private fun writeAtomically(
        file: File,
        notify: Boolean = true,
        write: (Writer) -> Unit,
    ) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "${file.name}.${System.nanoTime()}.tmp")
        try {
            temp.bufferedWriter(Charsets.UTF_8).use(write)
            if (!temp.renameTo(file)) {
                temp.copyTo(file, overwrite = true)
                temp.delete()
            }
            revision++
            when {
                file == baseFile -> baseRevision++
                file == learnedFile -> learnedRevision++
                touchesDicts(file) -> dictsRevision++
            }
        } catch (error: Throwable) {
            temp.delete()
            throw if (error is IOException) error else IOException("写入词库失败", error)
        }
        // 词库变了要重建静态短语表；手动词与学习词只走用户词典通道
        if (notify) {
            if (touchesDicts(file)) UserDictSync.request() else UserDictSync.changed()
        }
    }
}
