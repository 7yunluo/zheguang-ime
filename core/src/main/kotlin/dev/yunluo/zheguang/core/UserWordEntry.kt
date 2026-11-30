// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.BufferedReader
import java.io.Closeable
import java.io.File
import java.util.PriorityQueue

/** 一条用户词。拼音按音节以空格分隔。 */
data class UserWordEntry(
    val word: String,
    val pinyin: String,
    val count: Int = 1,
)

/** 用户词文本的解析、合并与格式化。 */
object UserWords {

    /** 单条词频上限。 */
    const val MAX_COUNT = 9_999_999

    /** 统一拼音写法：小写、ü 转 v、音节间单个空格。 */
    fun normalizePinyin(raw: String): String {
        val builder = StringBuilder(raw.length)
        for (char in raw.trim().lowercase()) {
            when {
                char in 'a'..'z' -> builder.append(char)
                char == 'ü' -> builder.append('v')
                char == '\'' -> builder.append(' ')
                char.isWhitespace() -> {
                    if (builder.isNotEmpty() && builder.last() != ' ') builder.append(' ')
                }
            }
        }
        return builder.toString().trim()
    }

    /** 解析 `词<TAB>拼音<TAB>次数`。 */
    fun parse(text: String): List<UserWordEntry> =
        parseTsvSequence(text.lineSequence())

    /** 从字符流解析 `词<TAB>拼音<TAB>次数`，不把整份文件先读成一根大字符串。 */
    fun parse(reader: BufferedReader): List<UserWordEntry> =
        parseTsvSequence(reader.lineSequence())

    /** 按内容自动识别讯飞词库、Rime 词典、THUOCL CSV、`词<TAB>拼音` 或本应用的词表格式。 */
    fun parseAuto(text: String): List<UserWordEntry> {
        val stripped = text.removePrefix("\uFEFF")
        if (XunfeiParser.looksLike(stripped)) {
            return merge(XunfeiParser.parse(stripped.lineSequence().toList()).toEntries())
        }
        val hasEllipsis = stripped.lineSequence().any { it.trim() == "..." }
        return parseAutoSequence(stripped.lineSequence(), hasEllipsis)
    }

    /** 从文件按内容自动识别并解析词库，大文件时避免整份读入单根字符串。 */
    fun parseAuto(file: File): List<UserWordEntry> {
        // 本应用落盘的词库文件本身已规整、去重且按 (拼音, 词面) 排序，直读免建几十万条 LinkedHashMap
        tryReadSortedTsv(file)?.let { return it }
        val head = file.bufferedReader(Charsets.UTF_8).use { reader ->
            val lines = ArrayList<String>(256)
            while (lines.size < 256) {
                val line = reader.readLine() ?: break
                lines.add(if (lines.isEmpty()) line.removePrefix("\uFEFF") else line)
            }
            lines
        }
        if (head.isEmpty()) return emptyList()
        if (XunfeiParser.looksLike(head)) {
            return merge(XunfeiParser.parse(file.readLines()).toEntries())
        }
        val hasEllipsis = file.bufferedReader(Charsets.UTF_8).use { reader ->
            reader.lineSequence().any { it.trim() == "..." }
        }
        return file.bufferedReader(Charsets.UTF_8).use { reader ->
            val lines = reader.lineSequence().mapIndexed { index, line ->
                if (index == 0) line.removePrefix("\uFEFF") else line
            }
            parseAutoSequence(lines, hasEllipsis)
        }
    }

    /**
     * 流式提取词库文件里的所有词面，用于构建词表集合或快速查存在性。
     *
     * 规范三列 TSV 直接逐行切出第一列，不建 `UserWordEntry` 与去重 Map；
     * 遇到旧格式、CSV、讯飞词库或含繁体字时自动回退 [parseAuto]。
     */
    fun forEachWord(file: File, emit: (String) -> Unit) {
        if (!file.isFile) return
        if (isSortedCanonicalTsv(file)) {
            file.bufferedReader(Charsets.UTF_8).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) continue
                    val tab = line.indexOf('\t')
                    if (tab > 0) emit(line.substring(0, tab))
                }
            }
            return
        }
        for (entry in parseAuto(file)) emit(entry.word)
    }

    /**
     * 按 `(拼音, 词面)` 顺序流式多路归并多份词库文件，同一词与拼音保留较大词频。
     *
     * 规范有序 TSV 文件只开一个流式游标，全程占用 O(文件数) 内存，不把几十万条同时拉进堆；
     * 若某份文件不是规范有序 TSV（历史旧文件或其它格式），只对那一份单独解析排序后接入同一归并流。
     */
    fun mergeSortedFiles(
        files: List<File>,
        extraSorted: List<UserWordEntry> = emptyList(),
        emit: (word: String, pinyin: String, count: Int) -> Unit,
    ) {
        val existing = files.filter { it.isFile && it.length() > 0L }
        if (existing.isEmpty() && extraSorted.isEmpty()) return
        // 单份规范有序文件且无额外词条时直接流式扫描，连优先队列都不建
        if (existing.size == 1 && extraSorted.isEmpty() && isSortedCanonicalTsv(existing[0])) {
            streamCanonicalTsv(existing[0], emit)
            return
        }
        val cursors = ArrayList<EntryCursor>(existing.size + if (extraSorted.isEmpty()) 0 else 1)
        try {
            if (extraSorted.isNotEmpty()) {
                val cursor = ListCursor(extraSorted.iterator())
                if (cursor.advance()) cursors.add(cursor)
            }
            for (file in existing) {
                val cursor: EntryCursor = if (isSortedCanonicalTsv(file)) {
                    FileCursor(file.bufferedReader(Charsets.UTF_8))
                } else {
                    val sorted = parseAuto(file).sortedWith(compareBy({ it.pinyin }, { it.word }))
                    ListCursor(sorted.iterator())
                }
                if (cursor.advance()) cursors.add(cursor) else cursor.close()
            }
            if (cursors.isEmpty()) return
            val queue = PriorityQueue<EntryCursor>(cursors.size)
            for (cursor in cursors) queue.add(cursor)
            while (queue.isNotEmpty()) {
                val head = queue.poll()!!
                val word = head.word
                val pinyin = head.pinyin
                var maxCount = head.count
                if (head.advance()) queue.add(head) else head.close()
                while (queue.isNotEmpty()) {
                    val peek = queue.peek()!!
                    if (peek.pinyin != pinyin || peek.word != word) break
                    val same = queue.poll()!!
                    if (same.count > maxCount) maxCount = same.count
                    if (same.advance()) queue.add(same) else same.close()
                }
                emit(word, pinyin, maxCount)
            }
        } finally {
            for (cursor in cursors) runCatching { cursor.close() }
        }
    }

    /**
     * 检查文件是否严格为本应用落盘的规范有序三列 TSV（简体词面、规范拼音、合法词频、按 `(拼音, 词面)` 严格递增）。
     *
     * 仅扫描不保留对象，用于决定能否走 O(1) 内存的流式快路径。
     */
    fun isSortedCanonicalTsv(file: File): Boolean {
        if (!file.isFile) return false
        var prevWord: String? = null
        var prevPinyin: String? = null
        file.bufferedReader(Charsets.UTF_8).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) continue
                val firstTab = line.indexOf('\t')
                if (firstTab <= 0) return false
                val secondTab = line.indexOf('\t', firstTab + 1)
                if (secondTab <= firstTab + 1) return false
                if (line.indexOf('\t', secondTab + 1) >= 0) return false
                val word = line.substring(0, firstTab)
                if (!isCanonicalWord(word)) return false
                val pinyin = line.substring(firstTab + 1, secondTab)
                if (!isCanonicalPinyin(pinyin)) return false
                val count = parsePositiveCount(line, secondTab + 1, line.length)
                if (count !in 1..MAX_COUNT) return false
                if (prevPinyin != null) {
                    val cmp = prevPinyin.compareTo(pinyin)
                    if (cmp > 0 || (cmp == 0 && prevWord!! >= word)) return false
                }
                prevWord = word
                prevPinyin = pinyin
            }
        }
        return true
    }

    /** 单趟读取规范有序 TSV，不建 LinkedHashMap；若格式不符返回 null 回退通用解析。 */
    private fun tryReadSortedTsv(file: File): List<UserWordEntry>? {
        if (!file.isFile) return emptyList()
        if (file.length() == 0L) return emptyList()
        val result = ArrayList<UserWordEntry>((file.length() / 28L).toInt().coerceIn(16, 500_000))
        var prevWord: String? = null
        var prevPinyin: String? = null
        file.bufferedReader(Charsets.UTF_8).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) continue
                val firstTab = line.indexOf('\t')
                if (firstTab <= 0) return null
                val secondTab = line.indexOf('\t', firstTab + 1)
                if (secondTab <= firstTab + 1) return null
                if (line.indexOf('\t', secondTab + 1) >= 0) return null
                val word = line.substring(0, firstTab)
                if (!isCanonicalWord(word)) return null
                val pinyin = line.substring(firstTab + 1, secondTab)
                if (!isCanonicalPinyin(pinyin)) return null
                val count = parsePositiveCount(line, secondTab + 1, line.length)
                if (count !in 1..MAX_COUNT) return null
                if (prevPinyin != null) {
                    val cmp = prevPinyin.compareTo(pinyin)
                    if (cmp > 0 || (cmp == 0 && prevWord!! >= word)) return null
                }
                prevWord = word
                prevPinyin = pinyin
                result.add(UserWordEntry(word, pinyin, count))
            }
        }
        return result
    }

    private fun streamCanonicalTsv(file: File, emit: (word: String, pinyin: String, count: Int) -> Unit) {
        file.bufferedReader(Charsets.UTF_8).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) continue
                val firstTab = line.indexOf('\t')
                val secondTab = line.indexOf('\t', firstTab + 1)
                if (firstTab <= 0 || secondTab <= firstTab + 1) continue
                val count = parsePositiveCount(line, secondTab + 1, line.length)
                if (count !in 1..MAX_COUNT) continue
                emit(line.substring(0, firstTab), line.substring(firstTab + 1, secondTab), count)
            }
        }
    }

    private fun isCanonicalWord(word: String): Boolean {
        if (word.isEmpty()) return false
        val first = word[0]
        if (first == '\uFEFF' || first == '#' || first.isWhitespace() || word[word.length - 1].isWhitespace()) {
            return false
        }
        if (word == "..." || word.startsWith("---")) return false
        return HanVariant.toSimplified(word) == word
    }

    private fun isCanonicalPinyin(pinyin: String): Boolean {
        if (pinyin.isEmpty()) return false
        var prevSpace = true
        for (i in pinyin.indices) {
            val c = pinyin[i]
            if (c in 'a'..'z') {
                prevSpace = false
            } else if (c == ' ' && !prevSpace) {
                prevSpace = true
            } else {
                return false
            }
        }
        return !prevSpace
    }

    private fun parsePositiveCount(text: String, start: Int, end: Int): Int {
        if (start >= end || end - start > 9) return -1
        var value = 0
        for (i in start until end) {
            val d = text[i] - '0'
            if (d !in 0..9) return -1
            value = value * 10 + d
        }
        return value
    }

    private sealed class EntryCursor : Comparable<EntryCursor>, Closeable {
        var word: String = ""
            protected set
        var pinyin: String = ""
            protected set
        var count: Int = 0
            protected set

        abstract fun advance(): Boolean

        override fun compareTo(other: EntryCursor): Int {
            val cmp = pinyin.compareTo(other.pinyin)
            return if (cmp != 0) cmp else word.compareTo(other.word)
        }
    }

    private class FileCursor(private val reader: BufferedReader) : EntryCursor() {
        override fun advance(): Boolean {
            while (true) {
                val line = reader.readLine() ?: return false
                if (line.isEmpty()) continue
                val firstTab = line.indexOf('\t')
                val secondTab = line.indexOf('\t', firstTab + 1)
                if (firstTab <= 0 || secondTab <= firstTab + 1) continue
                val parsed = parsePositiveCount(line, secondTab + 1, line.length)
                if (parsed !in 1..MAX_COUNT) continue
                word = line.substring(0, firstTab)
                pinyin = line.substring(firstTab + 1, secondTab)
                count = parsed
                return true
            }
        }

        override fun close() = reader.close()
    }

    private class ListCursor(private val iterator: Iterator<UserWordEntry>) : EntryCursor() {
        override fun advance(): Boolean {
            if (!iterator.hasNext()) return false
            val next = iterator.next()
            word = next.word
            pinyin = next.pinyin
            count = next.count
            return true
        }

        override fun close() = Unit
    }

    /** 合并词条，同一词与拼音保留较大词频。 */
    fun merge(entries: Iterable<UserWordEntry>): List<UserWordEntry> {
        val merged = LinkedHashMap<String, UserWordEntry>()
        for (entry in entries) {
            mergeEntry(entry, merged)
        }
        return merged.values.toList()
    }

    /**
     * 合并用的键「词\t拼音」，拼音不合法或词面为空时返回 null。
     *
     * 词面统一换成简体：简繁共用一套词库，繁体模式下学到的词也按简体存，
     * 显示时再由 `HanVariant.toTraditional` 转回去。同步合并几万条时只要这个键，不建词条对象。
     */
    fun canonicalKey(entry: UserWordEntry): String? = normalize(entry) { word, pinyin -> "$word\t$pinyin" }

    /** 规整后的词条副本；拼音不合法时返回 null。 */
    private fun canonicalCopy(entry: UserWordEntry): UserWordEntry? =
        normalize(entry) { word, pinyin -> UserWordEntry(word, pinyin, entry.count.coerceIn(1, MAX_COUNT)) }

    private fun mergeEntry(entry: UserWordEntry, merged: LinkedHashMap<String, UserWordEntry>) {
        normalize(entry) { word, pinyin ->
            val key = "$word\t$pinyin"
            val count = entry.count.coerceIn(1, MAX_COUNT)
            val old = merged[key]
            if (old == null) {
                merged[key] = UserWordEntry(word, pinyin, count)
            } else if (count > old.count) {
                merged[key] = old.copy(count = count)
            }
        }
    }

    private fun mergeFields(rawWord: String, rawPinyin: String, rawCount: Int, merged: LinkedHashMap<String, UserWordEntry>) {
        val word = HanVariant.toSimplified(rawWord.trim())
        if (word.isEmpty()) return
        val pinyin = normalizePinyin(rawPinyin)
        if (pinyin.isEmpty()) return
        if (pinyin.any { it != ' ' && it !in 'a'..'z' }) return
        val key = "$word\t$pinyin"
        val count = rawCount.coerceIn(1, MAX_COUNT)
        val old = merged[key]
        if (old == null) {
            merged[key] = UserWordEntry(word, pinyin, count)
        } else if (count > old.count) {
            merged[key] = old.copy(count = count)
        }
    }

    /** 词面换简体、拼音规整；规整不了就返回 null。 */
    private inline fun <T> normalize(entry: UserWordEntry, block: (String, String) -> T): T? {
        val word = HanVariant.toSimplified(entry.word.trim())
        if (word.isEmpty()) return null
        val pinyin = normalizePinyin(entry.pinyin)
        if (pinyin.isEmpty()) return null
        if (pinyin.any { it != ' ' && it !in 'a'..'z' }) return null
        return block(word, pinyin)
    }

    /** 输出 `词<TAB>拼音<TAB>次数`。 */
    fun format(entries: Iterable<UserWordEntry>): String = buildString { writeTo(this, entries) }

    /**
     * 按「拼音、词面」顺序逐条写出 `词<TAB>拼音<TAB>次数`，同一词与拼音只写词频最大的那条。
     *
     * 同步与指纹都走这里：几万条词时不要先拼成一根大字符串，直接往目标里写。
     */
    fun writeTo(out: Appendable, entries: Iterable<UserWordEntry>): Int {
        val clean = ArrayList<UserWordEntry>()
        for (entry in entries) {
            clean.add(canonicalCopy(entry) ?: continue)
        }
        // 同一词与拼音排在一起，词频大的在前，写的时候跳过后面重复的
        clean.sortWith(compareBy({ it.pinyin }, { it.word }, { -it.count }))
        var lastWord: String? = null
        var lastPinyin: String? = null
        var written = 0
        for (entry in clean) {
            if (entry.word == lastWord && entry.pinyin == lastPinyin) continue
            out.append(entry.word).append('\t').append(entry.pinyin).append('\t').append(entry.count.toString())
                .append('\n')
            lastWord = entry.word
            lastPinyin = entry.pinyin
            written++
        }
        return written
    }

    private fun parseTsvSequence(lines: Sequence<String>): List<UserWordEntry> {
        val merged = LinkedHashMap<String, UserWordEntry>()
        for (line in lines) {
            parseTsvLineInto(line, merged)
        }
        return merged.values.toList()
    }

    private fun parseAutoSequence(lines: Sequence<String>, hasEllipsis: Boolean): List<UserWordEntry> {
        val iterator = lines.iterator()
        if (hasEllipsis) {
            while (iterator.hasNext()) {
                if (iterator.next().trim() == "...") break
            }
        }
        var firstContent: String? = null
        while (iterator.hasNext()) {
            val line = iterator.next()
            if (isAutoSkipped(line, hasEllipsis)) continue
            firstContent = line
            break
        }
        val first = firstContent ?: return emptyList()
        if (looksCsv(first)) {
            val csvLines = ArrayList<String>()
            csvLines.add(first)
            while (iterator.hasNext()) {
                val line = iterator.next()
                if (!isAutoSkipped(line, hasEllipsis)) csvLines.add(line)
            }
            return merge(parseCsv(csvLines))
        }
        val merged = LinkedHashMap<String, UserWordEntry>()
        parseTsvLineInto(first, merged)
        while (iterator.hasNext()) {
            val line = iterator.next()
            if (!isAutoSkipped(line, hasEllipsis)) parseTsvLineInto(line, merged)
        }
        return merged.values.toList()
    }

    private fun isAutoSkipped(line: String, hasEllipsis: Boolean): Boolean {
        if (line.isBlank()) return true
        val trimmed = line.trim()
        if (trimmed.startsWith("#")) return true
        if (!hasEllipsis && (trimmed.startsWith("---") || (trimmed.contains(':') && !trimmed.contains('\t')))) {
            return true
        }
        return false
    }

    private fun looksCsv(firstLine: String): Boolean {
        val first = firstLine.trim()
        if (first.startsWith("simp_word,") || first.startsWith("word,pinyin") ||
            first.startsWith("词,")
        ) {
            return true
        }
        val fields = first.split(',')
        if (fields.size < 2) return false
        val second = fields[1].trim()
        return when (fields.size) {
            2 -> isPinyin(second)
            3 -> isPinyin(second) || isPinyin(fields[0].trim())
            else -> fields[2].trim().toIntOrNull() != null
        }
    }

    private fun parseCsv(lines: List<String>): List<UserWordEntry> {
        val result = ArrayList<UserWordEntry>(lines.size)
        for (line in lines) {
            val fields = line.split(',').map { it.trim() }
            if (fields.isEmpty()) continue
            if (fields[0] in setOf("simp_word", "word", "词")) continue
            val word: String
            val pinyin: String
            val count: Int
            when {
                fields.size >= 4 -> {
                    word = fields[0]
                    count = fields[2].toIntOrNull() ?: continue
                    pinyin = fields[3]
                }
                fields.size == 3 -> {
                    count = fields[2].toIntOrNull() ?: continue
                    if (isPinyin(fields[1])) {
                        word = fields[0]
                        pinyin = fields[1]
                    } else {
                        pinyin = fields[0]
                        word = fields[1]
                    }
                }
                fields.size == 2 -> {
                    word = fields[0]
                    pinyin = fields[1]
                    count = 1
                }
                else -> continue
            }
            if (word.isEmpty() || pinyin.isEmpty()) continue
            result.add(UserWordEntry(word, pinyin, count))
        }
        return result
    }

    private fun parseTsvLineInto(line: String, merged: LinkedHashMap<String, UserWordEntry>) {
        val firstTab = line.indexOf('\t')
        if (firstTab < 0) return
        val secondTab = line.indexOf('\t', firstTab + 1)
        val first = line.substring(0, firstTab).trim()
        val second = (if (secondTab < 0) line.substring(firstTab + 1) else line.substring(firstTab + 1, secondTab)).trim()
        val count = if (secondTab >= 0) {
            val thirdTab = line.indexOf('\t', secondTab + 1)
            val rawCount = if (thirdTab < 0) line.substring(secondTab + 1) else line.substring(secondTab + 1, thirdTab)
            rawCount.trim().toIntOrNull()
        } else {
            null
        }
        val firstPinyin = isPinyin(first)
        val secondPinyin = isPinyin(second)
        val word: String
        val pinyin: String
        when {
            count != null -> {
                if (firstPinyin && !secondPinyin) {
                    pinyin = first
                    word = second
                } else {
                    word = first
                    pinyin = second
                }
            }
            firstPinyin && !secondPinyin -> {
                pinyin = first
                word = second
            }
            secondPinyin && !firstPinyin -> {
                word = first
                pinyin = second
            }
            else -> return
        }
        if (word.isEmpty() || !isPinyin(pinyin)) return
        mergeFields(word, pinyin, count ?: 1, merged)
    }

    private fun isPinyin(text: String): Boolean =
        text.isNotEmpty() && text.all { it == ' ' || it == '\'' || it in 'a'..'z' || it == 'ü' }
}
