// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** 同步包读不出来或者不合法。 */
class SyncBundleException(message: String) : IOException(message)

/**
 * 用户词库同步包（`.zgsync`）：一个 zip，里面是手动词、学习词、导入的用户词库与一份清单。
 *
 * 云端上传前会再把整个 zip 加密一层，所以这里的文件内容按明文写。
 */
object SyncBundle {

    /** 文件扩展名。 */
    const val EXTENSION = "zgsync"

    /** 当前写出的格式版本。 */
    const val FORMAT_VERSION = 1

    /** 解压后的总大小上限。 */
    const val MAX_TOTAL_BYTES = 64L shl 20

    /** 包里的条目数上限。 */
    private const val MAX_ENTRIES = 1024

    /** 单份导入词库的条目上限，挡住异常包。 */
    private const val MAX_DICTIONARIES = 256

    private const val MANIFEST = "manifest.properties"
    private const val USER_WORDS = "user_words.txt"
    private const val LEARNED = "learned.txt"
    private const val DICTS_MANIFEST = "dicts.tsv"
    private const val DICTS_ROOT = "dicts/"
    private const val TYPING_STATS = "typing_stats.txt"
    private const val KEY_FORMAT = "zheguang.sync.format"
    private const val KEY_CREATED = "zheguang.sync.createdAt"
    private const val KEY_DEVICE = "zheguang.sync.device"
    private const val KEY_NAME = "zheguang.sync.name"
    private val SAFE_ID = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N}._-]{0,127}")

    /** 包里带的时间、设备与备份名。 */
    data class Meta(
        val createdAt: Long = System.currentTimeMillis(),
        val device: String = "",
        val name: String = "",
    )

    /** 读出的一份包。 */
    data class Contents(
        val snapshot: SyncSnapshot,
        val meta: Meta,
    )

    /** 把快照写成同步包。 */
    fun write(out: OutputStream, snapshot: SyncSnapshot, meta: Meta = Meta()) {
        val dictionaries = snapshot.dictionaries.sortedBy { it.id }.distinctBy { it.id }
        if (dictionaries.size > MAX_DICTIONARIES) throw SyncBundleException("词库太多，装不进同步包")
        for (dictionary in dictionaries) {
            if (!SAFE_ID.matches(dictionary.id)) throw SyncBundleException("词库 id 不合法：${dictionary.id}")
        }
        val statsDays = SyncSnapshot.canonicalStats(snapshot.typingStats)
        val extraEntries = if (statsDays.isNotEmpty()) 1 else 0
        if (4 + dictionaries.size + extraEntries > MAX_ENTRIES) throw SyncBundleException("同步包条目太多")
        val manifestText = dictsManifest(dictionaries)
        val body = CountingSink(out, MAX_TOTAL_BYTES)
        ZipOutputStream(body).use { zip ->
            val manifest = Properties()
            manifest.setProperty(KEY_FORMAT, FORMAT_VERSION.toString())
            manifest.setProperty(KEY_CREATED, meta.createdAt.toString())
            manifest.setProperty(KEY_DEVICE, meta.device)
            manifest.setProperty(KEY_NAME, meta.name)
            zip.putNextEntry(ZipEntry(MANIFEST))
            val manifestWriter = OutputStreamWriter(zip, Charsets.UTF_8)
            manifest.store(manifestWriter, null)
            manifestWriter.flush()
            zip.closeEntry()

            // 词表逐条写进 zip，别先拼成几兆的大字符串（几万条词时峰值都在那上面）
            putText(zip, USER_WORDS) { UserWords.writeTo(it, snapshot.base) }
            putText(zip, LEARNED) { UserWords.writeTo(it, snapshot.learned) }
            putText(zip, DICTS_MANIFEST) { it.append(manifestText) }
            for (dictionary in dictionaries) {
                putText(zip, "$DICTS_ROOT${dictionary.id}.txt") { UserWords.writeTo(it, dictionary.entries) }
            }
            if (statsDays.isNotEmpty()) {
                putText(zip, TYPING_STATS) { TypingStatsSync.writeDaysTo(it, statsDays) }
            }
        }
    }

    /** 词库清单：一份词库一行。 */
    private fun dictsManifest(dictionaries: List<SyncDictionary>): String = buildString {
        for (dictionary in dictionaries) {
            append(dictionary.id).append('\t')
            append(dictionary.title.replace('\t', ' ').replace('\n', ' ')).append('\t')
            append(dictionary.summary.replace('\t', ' ').replace('\n', ' ')).append('\t')
            append(dictionary.license.replace('\t', ' ').replace('\n', ' ')).append('\t')
            append(if (dictionary.enabled) "1" else "0").append('\n')
        }
    }

    /** 写一个文本条目：一边写一边数，超过上限立刻抛。 */
    private inline fun putText(zip: ZipOutputStream, name: String, block: (Appendable) -> Unit) {
        zip.putNextEntry(ZipEntry(name))
        val writer = OutputStreamWriter(zip, Charsets.UTF_8)
        block(writer)
        writer.flush()
        zip.closeEntry()
    }

    /** 数着字节转发的流，超过上限就抛，免得同步包大得没边。 */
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
            if (total > limit) throw SyncBundleException("同步包太大了")
        }
    }

    /** 写成字节数组，方便直接上传。 */
    fun toBytes(snapshot: SyncSnapshot, meta: Meta = Meta()): ByteArray =
        ByteArrayOutputStream().also { write(it, snapshot, meta) }.toByteArray()

    /** 从同步包读回快照。 */
    fun read(input: InputStream): Contents {
        var manifest: Properties? = null
        var userWordsBytes: ByteArray? = null
        var learnedBytes: ByteArray? = null
        var dictsManifest: String? = null
        var typingStatsBytes: ByteArray? = null
        val dictBytes = HashMap<String, ByteArray>()
        var total = 0L
        var entries = 0
        try {
            ZipInputStream(input).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entries++
                    if (entries > MAX_ENTRIES) throw SyncBundleException("同步包条目太多")
                    if (entry.isDirectory) continue
                    val path = entry.name
                    when {
                        path == MANIFEST -> {
                            val bytes = readLimited(zip, MAX_TOTAL_BYTES - total)
                            total += bytes.size
                            manifest = Properties().apply {
                                load(InputStreamReader(ByteArrayInputStream(bytes), Charsets.UTF_8))
                            }
                        }

                        path == USER_WORDS -> {
                            val bytes = readLimited(zip, MAX_TOTAL_BYTES - total)
                            total += bytes.size
                            userWordsBytes = bytes
                        }

                        path == LEARNED -> {
                            val bytes = readLimited(zip, MAX_TOTAL_BYTES - total)
                            total += bytes.size
                            learnedBytes = bytes
                        }

                        path == DICTS_MANIFEST -> {
                            val bytes = readLimited(zip, MAX_TOTAL_BYTES - total)
                            total += bytes.size
                            dictsManifest = bytes.toString(Charsets.UTF_8)
                        }

                        path == TYPING_STATS -> {
                            val bytes = readLimited(zip, MAX_TOTAL_BYTES - total)
                            total += bytes.size
                            typingStatsBytes = bytes
                        }

                        path.startsWith(DICTS_ROOT) && path.endsWith(".txt") -> {
                            val id = path.removePrefix(DICTS_ROOT).removeSuffix(".txt")
                            if (!SAFE_ID.matches(id) || "/" in id) continue
                            if (dictBytes.size >= MAX_DICTIONARIES) throw SyncBundleException("同步包里词库太多")
                            val bytes = readLimited(zip, MAX_TOTAL_BYTES - total)
                            total += bytes.size
                            dictBytes[id] = bytes
                        }
                    }
                }
            }
        } catch (e: SyncBundleException) {
            throw e
        } catch (e: Exception) {
            throw SyncBundleException("不是有效的同步包")
        }
        val rawBase = userWordsBytes ?: throw SyncBundleException("同步包缺少必要文件")
        val rawLearned = learnedBytes ?: throw SyncBundleException("同步包缺少必要文件")
        val rawManifest = dictsManifest ?: throw SyncBundleException("同步包缺少必要文件")
        userWordsBytes = null
        learnedBytes = null
        dictsManifest = null
        val properties = manifest ?: throw SyncBundleException("不是有效的同步包")
        val format = properties.getProperty(KEY_FORMAT)?.toIntOrNull()
            ?: throw SyncBundleException("不是有效的同步包")
        if (format > FORMAT_VERSION) throw SyncBundleException("这个同步包来自更新的版本")
        val dictionaries = ArrayList<SyncDictionary>()
        rawManifest.lineSequence().forEach { line ->
            if (line.isBlank()) return@forEach
            val fields = line.split('\t')
            if (fields.size < 5) throw SyncBundleException("词库清单格式不对")
            val id = fields[0]
            if (!SAFE_ID.matches(id)) throw SyncBundleException("词库 id 不合法")
            val bytes = dictBytes.remove(id) ?: throw SyncBundleException("同步包缺少词库文件")
            dictionaries.add(
                SyncDictionary(
                    id = id,
                    title = fields[1],
                    summary = fields[2],
                    license = fields[3],
                    enabled = fields[4] == "1",
                    entries = parseSorted(bytes),
                ),
            )
        }
        dictBytes.clear()
        val typingStats = typingStatsBytes?.let { bytes ->
            typingStatsBytes = null
            ByteArrayInputStream(bytes).bufferedReader(Charsets.UTF_8).use(TypingStatsSync::readDays)
        }.orEmpty()
        return Contents(
            snapshot = SyncSnapshot(
                base = parseSorted(rawBase),
                learned = parseSorted(rawLearned),
                dictionaries = dictionaries.sortedBy { it.id }.distinctBy { it.id },
                typingStats = typingStats,
            ),
            meta = Meta(
                createdAt = properties.getProperty(KEY_CREATED)?.toLongOrNull() ?: 0L,
                device = properties.getProperty(KEY_DEVICE).orEmpty(),
                name = properties.getProperty(KEY_NAME).orEmpty(),
            ),
        )
    }

    private fun parseSorted(bytes: ByteArray): List<UserWordEntry> =
        ByteArrayInputStream(bytes).bufferedReader(Charsets.UTF_8).use { UserWords.parse(it) }
            .sortedWith(compareBy({ it.pinyin }, { it.word }))

    /** 快照的稳定指纹，用来判断本地或远端有没有变；逐条喂进 SHA-256，不建整串文本。 */
    fun fingerprint(snapshot: SyncSnapshot): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val sink = object : OutputStream() {
            override fun write(byte: Int) = digest.update(byte.toByte())
            override fun write(bytes: ByteArray, offset: Int, length: Int) = digest.update(bytes, offset, length)
        }
        val writer = sink.writer(Charsets.UTF_8)
        writer.write("base\n")
        UserWords.writeTo(writer, snapshot.base)
        writer.write("learned\n")
        UserWords.writeTo(writer, snapshot.learned)
        writer.write("dicts\n")
        val dictionaries = snapshot.dictionaries.sortedBy { it.id }.distinctBy { it.id }
        for (dictionary in dictionaries) {
            writer.write(dictionary.id)
            writer.write("\t")
            writer.write(dictionary.title)
            writer.write("\t")
            writer.write(dictionary.summary)
            writer.write("\t")
            writer.write(dictionary.license)
            writer.write("\t")
            writer.write(if (dictionary.enabled) "1" else "0")
            writer.write("\n")
            UserWords.writeTo(writer, dictionary.entries)
        }
        val statsDays = SyncSnapshot.canonicalStats(snapshot.typingStats)
        if (statsDays.isNotEmpty()) {
            writer.write("stats\n")
            TypingStatsSync.writeDaysTo(writer, statsDays)
        }
        writer.flush()
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun readLimited(input: InputStream, limit: Long): ByteArray {
        if (limit <= 0) throw SyncBundleException("同步包太大了")
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var read = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            read += count
            if (read > limit) throw SyncBundleException("同步包太大了")
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }
}
