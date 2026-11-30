// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-FileCopyrightText: imewlconverter contributors
// SPDX-License-Identifier: GPL-3.0-or-later

// 格式与算法移植自 imewlconverter（GPL-3.0，https://github.com/studyzy/imewlconverter）

package dev.yunluo.zheguang.core

/** 搜狗输入法用户词库备份（`.bin`）解析出来的内容。 */
data class SogouUserDict(val entries: List<SogouBackupEntry>) {

    /** 转成用户词条；只保留音节数与字数一致的中文词。 */
    fun toEntries(): List<UserWordEntry> = entries.mapNotNull { entry ->
        if (entry.word.isEmpty() || entry.syllables.isEmpty()) return@mapNotNull null
        if (!entry.word.all { it in '一'..'鿿' }) return@mapNotNull null
        if (entry.syllables.size != entry.word.length) return@mapNotNull null
        UserWordEntry(entry.word, entry.syllables.joinToString(" "), entry.count)
    }

    /** 转成词库文本：`词<TAB>音节 音节<TAB>次数`。 */
    fun toDictionaryText(): String = buildString {
        for (entry in entries) {
            if (entry.word.isEmpty() || entry.syllables.isEmpty()) continue
            append(entry.word).append('\t')
                .append(entry.syllables.joinToString(" ")).append('\t')
                .append(entry.count).append('\n')
        }
    }
}

/** 一条词：词面、音节与使用次数。 */
data class SogouBackupEntry(val word: String, val syllables: List<String>, val count: Int)

/**
 * 搜狗输入法用户词库备份解析。
 *
 * 老格式（`SGxx` 之前的 cell dict）在键表/属性表/数据区之间走偏移链，词面按 16 位旋转加异或
 * 加密；新格式（`SGPU`）是平铺的索引 + 记录。两种格式的拼音都存音节下标。
 */
object SogouBackupParser {

    /** 新格式的文件头。 */
    private const val MAGIC_SGPU = 0x55504753

    /** 最多解析多少条词，防止异常文件把内存吃满。 */
    private const val MAX_ENTRIES = 400_000

    /** 老格式的哈希桶数。 */
    private const val HASH_BUCKETS = 500

    /** 单个哈希桶最多接受的槽位数。 */
    private const val MAX_BUCKET_SLOTS = 100_000

    /** 老格式键表最多接受的条目数。 */
    private const val MAX_KEYS = 64

    /** 键表每条的字段数上限。 */
    private const val MAX_FIELDS = 32

    /** 文件是否像搜狗词库备份；能完整解析出词条才算。 */
    fun looksLike(bytes: ByteArray): Boolean = parseOrNull(bytes)?.entries?.isNotEmpty() == true

    /** 解析一份备份；结构不符时返回 null。 */
    fun parseOrNull(bytes: ByteArray): SogouUserDict? = runCatching { parse(bytes) }.getOrNull()

    /** 解析一份备份；结构不符时抛 [IllegalArgumentException]。 */
    fun parse(bytes: ByteArray): SogouUserDict {
        val cursor = Cursor(bytes)
        val magic = header(bytes)
        return if (magic == MAGIC_SGPU) parseNew(cursor) else parseOld(cursor)
    }

    /** 文件头里的第一个 u32。 */
    private fun header(bytes: ByteArray): Int {
        require(bytes.size > 0x60) { "文件太小，不是搜狗词库备份" }
        return Cursor(bytes).u32()
    }

    /** 新格式 `SGPU`：索引表存记录偏移，记录里是词频、音节下标与 UTF-16 词面。 */
    private fun parseNew(cursor: Cursor): SogouUserDict {
        val bytes = cursor.bytes
        cursor.seek(0x38)
        val indexBegin = cursor.u32()
        cursor.u32()
        val wordCount = cursor.u32()
        val dictBegin = cursor.u32()
        cursor.u32()
        cursor.u32()
        require(wordCount in 0..MAX_ENTRIES) { "词条数不对" }
        require(indexBegin >= 0 && dictBegin >= 0) { "索引偏移不对" }

        val entries = ArrayList<SogouBackupEntry>(minOf(wordCount, 4096))
        for (i in 0 until wordCount) {
            cursor.seek(indexBegin + 4 * i)
            val index = cursor.u32()
            cursor.seek(index + dictBegin)
            val count = cursor.u16()
            cursor.seek(cursor.pos + 2)
            cursor.seek(cursor.pos + 5)
            val syllables = readSyllables(cursor)
            cursor.seek(cursor.pos + 2)
            val length = cursor.u16()
            if (length <= 0 || cursor.pos + length > bytes.size) continue
            val word = readUtf16(bytes, cursor.pos, length)
            cursor.seek(cursor.pos + length)
            entries.add(SogouBackupEntry(word, syllables, count))
        }
        return SogouUserDict(entries)
    }

    /** 老格式：键表 → 属性表 → 数据区，逐层按偏移链走。 */
    private fun parseOld(cursor: Cursor): SogouUserDict {
        val bytes = cursor.bytes
        val size = bytes.size
        cursor.seek(4)
        val headerEnd = cursor.u32()
        val keyCount = cursor.u32()
        val attrCount = cursor.u32()
        val intCount = cursor.u32()
        require(keyCount in 1..MAX_KEYS && attrCount in 1..MAX_KEYS) { "键表/属性表条目数不对" }
        require(intCount in 0..MAX_KEYS) { "整数表条目数不对" }
        cursor.seek(20)

        val keys = ArrayList<KeyItem>(keyCount)
        for (index in 0 until keyCount) {
            val typeDef = cursor.u16()
            require(typeDef < 100) { "键类型不对" }
            val fieldCount = cursor.u16()
            require(fieldCount in 1..MAX_FIELDS) { "键表字段数越界" }
            val dataTypes = IntArray(fieldCount) { cursor.u16() }
            keys.add(
                KeyItem(
                    typeDef = typeDef,
                    dataTypes = dataTypes,
                    attrIndex = cursor.i32(),
                    pinyinDataIndex = cursor.i32(),
                    dataIndex = cursor.i32(),
                ),
            )
            cursor.u32()
        }
        val attributes = ArrayList<AttrItem>(attrCount)
        for (index in 0 until attrCount) {
            attributes.add(AttrItem(count = cursor.i32(), a2 = cursor.u32(), dataId = cursor.i32(), b2 = cursor.u32()))
        }
        val ints = IntArray(intCount) { cursor.u32() }
        require(cursor.pos == headerEnd + 8) { "键表偏移不对" }

        val tableSize = 12 * (attributes.size + ints.size + keys.size) + 24
        cursor.seek(cursor.pos + 8)
        val dataSize = cursor.u32()
        require(dataSize + tableSize + headerEnd + 8 == size - 80) { "数据长度不对" }

        val indexCount = cursor.u32()
        val attrItemCount = cursor.u32()
        val dataCount = cursor.u32()
        val indexItems = readItems(cursor, indexCount)
        val attrItems = readItems(cursor, attrItemCount)
        val dataItems = readItems(cursor, dataCount)
        val base = cursor.pos
        require(headerEnd + 8 + tableSize == base) { "头部长度不对" }
        require(indexItems.isNotEmpty() && attrItems.isNotEmpty() && dataItems.isNotEmpty()) { "区表为空" }

        val key = keys[0]
        require(key.attrIndex in attributes.indices) { "键表的属性下标越界" }
        require(key.attrIndex in attrItems.indices) { "键表的属性区下标越界" }
        require(key.pinyinDataIndex in dataItems.indices) { "键表的拼音区下标越界" }
        val attr = attributes[key.attrIndex]
        require(attr.dataId in dataItems.indices) { "属性表的数据区下标越界" }
        require(attr.count in 0..key.dataTypes.size) { "属性表的字段数越界" }
        val slotSize = slotSize(key, attr)
        val attrSize = attributeSize(key, attr)
        val attrBase = base + attrItems[key.attrIndex].offset
        val indexBase = base + indexItems[0].offset
        val pinyinBase = base + dataItems[key.pinyinDataIndex].offset
        val wordBase = base + dataItems[attr.dataId].offset

        cursor.seek(size - 0x4C + 56)
        val salt2 = cursor.u32()
        val salt3 = cursor.u32()

        val entries = ArrayList<SogouBackupEntry>()
        var storeEnd = base + indexItems[0].offset - 8 * HASH_BUCKETS
        if (storeEnd < 0) return SogouUserDict(emptyList())
        for (bucket in 0 until HASH_BUCKETS) {
            if (entries.size >= MAX_ENTRIES) break
            cursor.seek(storeEnd)
            if (cursor.pos + 8 > size) break
            val bucketOffset = cursor.i32()
            val bucketCount = cursor.i32().coerceIn(0, MAX_BUCKET_SLOTS)
            storeEnd = cursor.pos
            for (slot in 0 until bucketCount) {
                if (entries.size >= MAX_ENTRIES) break
                val slotPos = indexBase + bucketOffset + slot * slotSize
                if (slotPos < 0 || slotPos + slotSize > size) break
                cursor.seek(slotPos)
                val pinyinOffset = cursor.u32()
                cursor.seek(slotPos + slotSize - 4)
                var offset = cursor.i32()
                var guard = 0
                while (offset >= 0 && guard++ < MAX_ENTRIES) {
                    val entryPos = attrBase + offset
                    if (entryPos < 0 || entryPos + attrSize > size) break
                    cursor.seek(entryPos)
                    val wordOffset = cursor.i32()
                    val count = cursor.u16()
                    cursor.seek(cursor.pos + 2)
                    cursor.seek(cursor.pos + 4)
                    val salt1 = cursor.u16()
                    val next = readNext(cursor, entryPos, attrSize)
                    cursor.seek(pinyinBase + pinyinOffset)
                    val syllables = readSyllables(cursor)
                    val word = readEncryptedWord(cursor, wordBase + wordOffset, salt1, salt2, salt3, size)
                    if (word.isNotEmpty()) entries.add(SogouBackupEntry(word, syllables, count))
                    if (next < 0) break
                    offset = next
                }
            }
        }
        return SogouUserDict(entries)
    }

    /** 属性区一条记录里指向下一条的偏移。 */
    private fun readNext(cursor: Cursor, entryPos: Int, attrSize: Int): Int {
        val pos = cursor.pos
        cursor.seek(entryPos + attrSize - 4)
        val next = cursor.i32()
        cursor.seek(pos)
        return next
    }

    /** 拼音记录：`u16 字节长度` 加若干音节下标。 */
    private fun readSyllables(cursor: Cursor): List<String> {
        val length = cursor.u16() / 2
        val syllables = ArrayList<String>(length)
        for (index in 0 until length) {
            if (cursor.pos + 2 > cursor.bytes.size) break
            val key = cursor.u16()
            if (key < SYLLABLES.size) syllables.add(SYLLABLES[key])
        }
        return syllables
    }

    /** 词面记录：每字一个 16 位值，按位旋转后异或。 */
    private fun readEncryptedWord(
        cursor: Cursor,
        offset: Int,
        salt1: Int,
        salt2: Int,
        salt3: Int,
        size: Int,
    ): String {
        if (offset < 0 || offset + 2 > size) return ""
        cursor.seek(offset)
        val length = cursor.u16() / 2
        val xorKey = (((salt1 + salt2) shl 2) + ((salt1 + salt3) shl 2)) and 0xFFFF
        val shift = salt2 % 8
        val builder = StringBuilder(length)
        for (index in 0 until length) {
            if (cursor.pos + 2 > size) break
            val value = cursor.u16()
            val rotated = if (shift == 0) value else (((value ushr shift) or (value shl (16 - shift))) and 0xFFFF)
            builder.append((rotated xor xorKey).toChar())
        }
        return builder.toString()
    }

    /** 键表一条。 */
    private class KeyItem(
        val typeDef: Int,
        val dataTypes: IntArray,
        val attrIndex: Int,
        val pinyinDataIndex: Int,
        val dataIndex: Int,
    )

    /** 属性表一条。 */
    private class AttrItem(val count: Int, val a2: Int, val dataId: Int, val b2: Int)

    /** 区表一条：相对数据区基址的偏移与容量。 */
    private class RegionItem(val offset: Int, val dataSize: Int, val usedSize: Int)

    private fun readItems(cursor: Cursor, count: Int): List<RegionItem> {
        require(count in 0..MAX_KEYS) { "区表条目数不对" }
        return List(count) { RegionItem(offset = cursor.u32(), dataSize = cursor.i32(), usedSize = cursor.i32()) }
    }

    /** 索引槽的字节数。 */
    private fun slotSize(key: KeyItem, attr: AttrItem): Int {
        val masked = key.typeDef and 0xFFFFFF8F.toInt()
        var size = (key.typeDef shr 2) and 4
        val plain = key.dataTypes.size - attr.count
        for (index in 0 until plain) {
            if (index > 0 || masked != 4) size += fieldSize(key.dataTypes[index])
        }
        if ((key.typeDef and 0x60) > 0) size += 4
        return size + 4
    }

    /** 属性记录的字节数。 */
    private fun attributeSize(key: KeyItem, attr: AttrItem): Int {
        var size = 0
        for (index in (key.dataTypes.size - attr.count) until key.dataTypes.size) {
            size += fieldSize(key.dataTypes[index])
        }
        if ((key.typeDef and 0x40) == 0) size += 4
        return size
    }

    /** 字段类型对应的字节数；表外类型说明文件坏了。 */
    private fun fieldSize(type: Int): Int {
        require(type in DATA_TYPE_SIZES.indices) { "字段类型越界" }
        return DATA_TYPE_SIZES[type]
    }

    /** 字段类型到字节数。 */
    private val DATA_TYPE_SIZES = intArrayOf(4, 1, 1, 2, 1, 2, 2, 4, 4, 8, 4, 4, 4, 0, 0, 0)

    /** 音节下标表：前 413 项是普通话音节，后面是英文用的单字母、数字与分隔符。 */
    internal val SYLLABLES: List<String> =
        Syllables.INDEXED + ('a'..'z').map { it.toString() } + (0..9).map { it.toString() } + "#"

    /** 小端游标。 */
    private class Cursor(val bytes: ByteArray) {
        var pos = 0

        fun seek(position: Int) {
            pos = position.coerceIn(0, bytes.size)
        }

        fun u16(): Int {
            if (pos + 2 > bytes.size) return 0
            val value = (bytes[pos].toInt() and 0xff) or ((bytes[pos + 1].toInt() and 0xff) shl 8)
            pos += 2
            return value
        }

        fun i32(): Int = u32()

        fun u32(): Int {
            if (pos + 4 > bytes.size) return 0
            val value = (bytes[pos].toInt() and 0xff) or
                ((bytes[pos + 1].toInt() and 0xff) shl 8) or
                ((bytes[pos + 2].toInt() and 0xff) shl 16) or
                ((bytes[pos + 3].toInt() and 0xff) shl 24)
            pos += 4
            return value
        }
    }

    /** 区间里的 UTF-16LE 文本。 */
    private fun readUtf16(bytes: ByteArray, offset: Int, length: Int): String {
        val builder = StringBuilder(length / 2)
        var index = offset
        val end = minOf(offset + length, bytes.size)
        while (index + 1 < end) {
            val value = (bytes[index].toInt() and 0xff) or ((bytes[index + 1].toInt() and 0xff) shl 8)
            builder.append(value.toChar())
            index += 2
        }
        return builder.toString()
    }
}
