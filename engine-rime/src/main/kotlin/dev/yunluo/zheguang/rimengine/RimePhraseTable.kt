// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import android.content.Context
import dev.yunluo.zheguang.engine.Correction
import dev.yunluo.zheguang.engine.DoublePinyinScheme
import dev.yunluo.zheguang.engine.PreeditText
import dev.yunluo.zheguang.engine.UserWordCode
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * rime 自定义短语表的生成与写盘。
 *
 * 只碰文件、不建会话：词库页导入完就能在后台把表建好，省得打字时才建。
 * 码型由 [rows] 一处生成，静态短语表与用户词典（userdb）共用。
 */
object RimePhraseTable {

    /** 一条自定义短语。 */
    class Entry(val word: String, val syllables: List<String>, val count: Int)

    /** 表里的一行：编码、词、次数；静态短语表与用户词典共用这一份码型。 */
    class Row(val code: String, val word: String, val count: Int)

    /** 生成格式版本，改了表的写法就抬它，旧表会按新格式重写。 */
    private const val FORMAT = 6

    /** 各方案自己的自定义短语表。 */
    private val FILES = mapOf(
        "zheguang_pinyin" to "custom_phrase.txt",
        "zheguang_flypy" to "custom_phrase_flypy.txt",
        "zheguang_ziranma" to "custom_phrase_ziranma.txt",
        "zheguang_microsoft" to "custom_phrase_microsoft.txt",
        "zheguang_t9" to "custom_phrase_t9.txt",
    )

    /** 各方案自己的用户词典（userdb）；手动词与学习词按它落盘。 */
    val USER_DICTS: Map<String, String> = mapOf(
        "zheguang_pinyin" to "user_words",
        "zheguang_flypy" to "user_words_flypy",
        "zheguang_ziranma" to "user_words_ziranma",
        "zheguang_microsoft" to "user_words_microsoft",
        "zheguang_t9" to "user_words_t9",
    )

    /** 需要生成短语表的方案；日语没有自定义短语表。 */
    val SCHEMAS: List<String> = FILES.keys.toList()

    /** 这个方案有没有自定义短语表；日语没有，调用方据此省掉拼整份词库文本。 */
    fun supports(schema: String): Boolean = FILES.containsKey(schema)

    /** 方案对应的自定义短语表文件名；没有自定义短语表时为 null。 */
    internal fun fileName(schema: String): String? = FILES[schema]

    /** 同一份表可能被引擎和后台词库同步同时写，写入串行化。 */
    private val writeLock = Any()
    private val tempSeq = AtomicLong()

    /** 在表写入锁内执行一段需要和写表互斥的逻辑（例如切方案时载入表）。 */
    internal fun <T> withWriteLock(block: () -> T): T = synchronized(writeLock) { block() }

    /**
     * 用应用私有的 rime 目录把 [schema] 这一份表建好；盘上已经是最新时返回 false。
     *
     * [stamp] 是词库那边给的内容指纹，[source] 只在真要重写表时才拿来出文本。
     */
    fun build(context: Context, schema: String, stamp: String, source: () -> String): Boolean {
        val userDataDir = RimeAssets.install(context).userDataDir
        return build(userDataDir, schema, signature(stamp), source)
    }

    /** 流式建表：签名对得上时不调 [produce]，真要写盘时边消费词条边直接写入文件。 */
    fun buildStreaming(
        context: Context,
        schema: String,
        stamp: String,
        produce: (emit: (word: String, pinyin: String, count: Int) -> Unit) -> Unit,
    ): Boolean {
        val userDataDir = RimeAssets.install(context).userDataDir
        return buildStreaming(userDataDir, schema, signature(stamp), produce)
    }

    /** 流式建表；签名对得上时连 [produce] 都不调。 */
    fun buildStreaming(
        userDataDir: File,
        schema: String,
        signature: String,
        produce: (emit: (word: String, pinyin: String, count: Int) -> Unit) -> Unit,
    ): Boolean {
        if (!FILES.containsKey(schema)) return false
        if (synchronized(writeLock) { upToDate(userDataDir, schema, signature) }) return false
        return writeStreaming(userDataDir, schema, signature, produce)
    }

    /** 按词库文本建表，给还在按文本比对的调用点用。 */
    fun build(context: Context, schema: String, text: String): Boolean =
        build(context, schema, textStamp(text)) { text }

    /** 先比签名再解析：签名对得上时连 [source] 都不调。 */
    fun build(
        userDataDir: File,
        schema: String,
        signature: String,
        source: () -> String,
    ): Boolean {
        if (!FILES.containsKey(schema)) return false
        if (synchronized(writeLock) { upToDate(userDataDir, schema, signature) }) return false
        return writeStreaming(userDataDir, schema, signature) { emit ->
            forEachLine(source(), emit)
        }
    }

    /** 一次解析词库文本，把 [schemas] 的表都建好；返回实际写入的方案。 */
    fun buildAll(context: Context, schemas: Collection<String>, text: String): List<String> {
        val targets = schemas.filter { FILES.containsKey(it) }
        if (targets.isEmpty()) return emptyList()
        val userDataDir = RimeAssets.install(context).userDataDir
        val stamp = signature(textStamp(text))
        val stale = synchronized(writeLock) {
            targets.filterNot { upToDate(userDataDir, it, stamp) }
        }
        if (stale.isEmpty()) return emptyList()
        return stale.mapNotNull { schema ->
            val wrote = writeStreaming(userDataDir, schema, stamp) { emit ->
                forEachLine(text, emit)
            }
            if (wrote) schema else null
        }
    }

    /** 盘上这份表的签名：格式版本加内容指纹，写在 `<表文件>.hash` 里。 */
    fun signature(stamp: String): String = "$FORMAT:$stamp"

    /** 词库文本的指纹，给按文本比对的调用点用。 */
    fun textStamp(text: String): String = "text:${text.length}:${text.hashCode()}"

    /** 盘上这份表是不是这个签名、这个方案的：是就不用再生成，也不用为了生成去解析词库。 */
    fun upToDate(userDataDir: File, schema: String, signature: String): Boolean {
        val file = FILES[schema] ?: return false
        val table = File(userDataDir, file)
        if (!table.isFile || table.length() == 0L) return false
        val stamp = File(userDataDir, "$file.hash")
        if (!stamp.isFile) return false
        return runCatching { stamp.readText() == signature }.getOrDefault(false)
    }

    /** 表文件在不在盘上。 */
    fun present(userDataDir: File, schema: String): Boolean {
        val file = FILES[schema] ?: return false
        return File(userDataDir, file).isFile
    }

    /** 盘上这份表写入时的签名；没有表或没有签名时返回 null。 */
    fun stampOf(userDataDir: File, schema: String): String? {
        val file = FILES[schema] ?: return null
        if (!File(userDataDir, file).isFile) return null
        val stamp = File(userDataDir, "$file.hash")
        if (!stamp.isFile) return null
        return runCatching { stamp.readText() }.getOrNull()
    }

    /** 流式扫描 `词<TAB>拼音<TAB>次数` 文本的每一行。 */
    fun forEachLine(text: String, emit: (word: String, pinyin: String, count: Int) -> Unit) {
        var start = 0
        val length = text.length
        while (start < length) {
            var end = text.indexOf('\n', start)
            if (end < 0) end = length
            val lineEnd = if (end > start && text[end - 1] == '\r') end - 1 else end
            val tab1 = text.indexOf('\t', start)
            if (tab1 in (start + 1) until lineEnd) {
                val tab2 = text.indexOf('\t', tab1 + 1)
                if (tab2 in (tab1 + 1) until lineEnd) {
                    val tab3 = text.indexOf('\t', tab2 + 1)
                    val countEnd = if (tab3 in (tab2 + 1) until lineEnd) tab3 else lineEnd
                    val count = text.substring(tab2 + 1, countEnd).trim().toIntOrNull()
                    if (count != null) {
                        emit(text.substring(start, tab1), text.substring(tab1 + 1, tab2), count)
                    }
                }
            }
            start = end + 1
        }
    }

    /** 解析 `词<TAB>拼音<TAB>次数`。 */
    fun parse(text: String): List<Entry> {
        val result = ArrayList<Entry>()
        forEachLine(text) { word, pinyin, count ->
            entry(word, pinyin, count)?.let(result::add)
        }
        return result
    }

    /** 一条用户词；词、拼音或次数不合适时返回 null。 */
    fun entry(word: String, pinyin: String, count: Int): Entry? {
        if (word.isBlank() || count <= 0) return null
        val text = word.trim()
        val syllables = UserWordCode.syllables(pinyin)
        if (syllables.isEmpty()) return null
        // 中文词配了读不成拼音的编码就丢掉；带字母的词（中英混输）照原样当编码用
        if (!text.any { it.code < 0x80 } && !UserWordCode.validSyllables(syllables)) return null
        return Entry(text, syllables, count)
    }

    /** 按方案生成编码行；码要与方案 speller 逐字一致，写错不报错、只是永远查不到。 */
    fun rows(schema: String, entries: List<Entry>): List<Row> {
        val factor = when (schema) {
            "zheguang_t9" -> 4
            "zheguang_flypy", "zheguang_ziranma", "zheguang_microsoft" -> 1
            else -> 2
        }
        val rows = ArrayList<Row>(entries.size * factor)
        for (entry in entries) {
            forEachRow(schema, entry) { code, word, count ->
                rows.add(Row(code, word, count))
            }
        }
        return rows
    }

    /** 按方案为单条词流式产出编码行，避免大词库构造几十万条 [Row] 与整份大字符串。 */
    fun forEachRow(
        schema: String,
        entry: Entry,
        emit: (code: String, word: String, count: Int) -> Unit,
    ) {
        when (schema) {
            "zheguang_flypy" -> emit(UserWordCode.double(entry.syllables, DoublePinyinScheme.XIAOHE), entry.word, entry.count)
            "zheguang_ziranma" -> emit(UserWordCode.double(entry.syllables, DoublePinyinScheme.ZIRANMA), entry.word, entry.count)
            "zheguang_microsoft" -> emit(UserWordCode.double(entry.syllables, DoublePinyinScheme.MICROSOFT), entry.word, entry.count)
            "zheguang_t9" -> emitNineRows(entry, emit)
            else -> emitFullRows(entry, emit)
        }
    }

    /** 生成并写盘；表已经是最新的返回 false。构造内容与写临时文件放在写锁外，避免挡住切方案。 */
    fun write(
        userDataDir: File,
        schema: String,
        entries: List<Entry>,
        signature: String,
    ): Boolean = writeEntries(userDataDir, schema, signature) { emitEntry ->
        for (entry in entries) emitEntry(entry)
    }

    /**
     * 流式生成并写盘；消费 [produce] 逐条吐出的词条直接写入临时文件，
     * 全程只占几十 KB 缓冲，不再先展开几十万条 [Row] 或拼成几十 MB 大字符串。
     */
    fun writeStreaming(
        userDataDir: File,
        schema: String,
        signature: String,
        produce: (emit: (word: String, pinyin: String, count: Int) -> Unit) -> Unit,
    ): Boolean = writeEntries(userDataDir, schema, signature) { emitEntry ->
        produce { word, pinyin, count ->
            entry(word, pinyin, count)?.let(emitEntry)
        }
    }

    private fun writeEntries(
        userDataDir: File,
        schema: String,
        signature: String,
        forEachEntry: ((Entry) -> Unit) -> Unit,
    ): Boolean {
        val file = FILES[schema] ?: return false
        if (synchronized(writeLock) { upToDate(userDataDir, schema, signature) }) return false
        val target = File(userDataDir, file)
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, "${target.name}.${tempSeq.incrementAndGet()}.tmp")
        try {
            temp.bufferedWriter(Charsets.UTF_8, 64 * 1024).use { writer ->
                writer.write("# Rime table\n#@/db_name ")
                writer.write(file)
                writer.write("\n#@/db_type tabledb\n")
                forEachEntry { entry ->
                    // 静态自定义短语表（initial_quality=5.0）不放单字，避免下载/导入词库里的生僻单字压过主词库首选
                    if (entry.word.codePointCount(0, entry.word.length) <= 1) return@forEachEntry
                    forEachRow(schema, entry) { code, word, count ->
                        writer.write(word)
                        writer.write('\t'.code)
                        writer.write(code)
                        writer.write('\t'.code)
                        writer.write(count.toString())
                        writer.write('\n'.code)
                    }
                }
            }
            return synchronized(writeLock) {
                if (upToDate(userDataDir, schema, signature)) {
                    temp.delete()
                    false
                } else {
                    installTemp(temp, target)
                    writeStamp(File(userDataDir, "$file.hash"), signature)
                    true
                }
            }
        } catch (error: Throwable) {
            temp.delete()
            throw error
        }
    }

    private fun emitFullRows(
        entry: Entry,
        emit: (code: String, word: String, count: Int) -> Unit,
    ) {
        val joined = UserWordCode.full(entry.syllables)
        emit(joined, entry.word, entry.count)
        if (entry.syllables.size > 1) {
            // 分隔符分音节的编码，给手动分词的输入用
            emit(entry.syllables.joinToString(PreeditText.SEPARATOR), entry.word, entry.count)
            val abbrev = entry.syllables.joinToString("") { it.take(1) }
            // 首字母简拼本身拼得成音节（大鹅 → de）时不写
            if (abbrev.length >= 2 && abbrev != joined && !Correction.strictSplits(abbrev)) {
                emit(abbrev, entry.word, entry.count)
            }
        }
    }

    /**
     * 九键的编码：数字码是主路径，另补字母码与「字母段'数字段」的混合码。
     *
     * 数字码吃全数字输入；字母码吃读法全部确认过的输入；混合码吃音节选择器只确认了一部分的输入
     * （确认前 k 个音节后，`engineInput()` 发的是 `ni'426` 这种串，表里没有这一行就查不到词）。
     */
    private fun emitNineRows(
        entry: Entry,
        emit: (code: String, word: String, count: Int) -> Unit,
    ) {
        val digits = UserWordCode.nineDigits(entry.syllables)
        if (digits.isEmpty()) return
        emit(digits, entry.word, entry.count)
        emit(entry.syllables.joinToString(""), entry.word, entry.count)
        if (entry.syllables.size > 1) {
            emit(entry.syllables.joinToString("'"), entry.word, entry.count)
            val letters = StringBuilder()
            for (confirmed in 1 until entry.syllables.size) {
                letters.append(entry.syllables[confirmed - 1]).append(PreeditText.SEPARATOR)
                val rest = UserWordCode.nineDigits(entry.syllables.drop(confirmed))
                emit(letters.toString() + rest, entry.word, entry.count)
            }
        }
    }

    private fun writeFile(userDataDir: File, name: String, content: String): Boolean {
        writeText(File(userDataDir, name), content)
        return true
    }

    /** 先写临时文件再换名，别让人读到半份内容。 */
    internal fun writeText(file: File, text: String) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "${file.name}.${tempSeq.incrementAndGet()}.tmp")
        temp.writeText(text, Charsets.UTF_8)
        installTemp(temp, file)
    }

    private fun installTemp(temp: File, target: File) {
        if (!temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
    }

    /** 签名与表文件同一把写锁内落盘，避免内容和 hash 对不上。 */
    private fun writeStamp(stamp: File, signature: String) = writeText(stamp, signature)
}
