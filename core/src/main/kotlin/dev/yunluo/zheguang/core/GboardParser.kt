// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-FileCopyrightText: imewlconverter contributors
// SPDX-License-Identifier: GPL-3.0-or-later

// 格式与算法移植自 imewlconverter（GPL-3.0，https://github.com/studyzy/imewlconverter）

package dev.yunluo.zheguang.core

/**
 * Gboard 的二进制用户词典（`user_dict_3_3`）。
 *
 * 文件里是四个块：`DA-TRIE` 存一棵双数组 trie（节点 8 字节：`i32 base` + `i32 check`），
 * 路径字节靠 `check` 上溯到根还原；两张 `FixedPhraseTable`（第一张是索引，第二张是词条行，
 * 每行 `u32 key 节点 / u32 词面节点 / u32 标志与词频 / u16 修改日`）与一张 `P-TABLE` 槽表。
 * 词面节点指向 UTF-8 词面，键节点指向 PUA 三字节一组编码的拼音。
 */
object GboardParser {

    private val MAGIC = byteArrayOf(0x96.toByte(), 0xA4.toByte(), 0xCB.toByte(), 0xA7.toByte())

    private val DA_TRIE = "DA-TRIE\u0000".toByteArray(Charsets.US_ASCII)

    private val PHRASE_TABLE = "FixedPhraseTable".toByteArray(Charsets.US_ASCII)

    private val P_TABLE = "P-TABLE\u0000".toByteArray(Charsets.US_ASCII)

    /** 词条表里「词面自索引」行的标志位。 */
    private const val FLAG_VALUE = 0x08

    /** 带拼音与词频的正式词条。 */
    private const val FLAG_KEY = 0x40

    /** trie 根节点号。 */
    private const val ROOT = 1

    /** 还原一条路径最多上溯这么多步。 */
    private const val MAX_STEPS = 4096

    /** 最多解析多少条词。 */
    private const val MAX_ENTRIES = 400_000

    /** 拼音码的前导字节。 */
    private const val PUA_LEAD = 0xEE

    /** 韵母位等于它表示「只标声母」的缩写，不算读音。 */
    private const val ABBREVIATION = 0x80

    private val INITIALS: Map<Int, String> = mapOf(
        0x81 to "", 0x82 to "b", 0x83 to "c", 0x84 to "ch", 0x85 to "d", 0x86 to "f",
        0x87 to "g", 0x88 to "h", 0x89 to "j", 0x8A to "k", 0x8B to "l", 0x8C to "m",
        0x8D to "n", 0x8E to "p", 0x8F to "q", 0x90 to "r", 0x91 to "s", 0x92 to "sh",
        0x93 to "t", 0x94 to "w", 0x95 to "x", 0x96 to "y", 0x97 to "z", 0x98 to "zh",
    )

    private val FINALS: Map<Int, String> = mapOf(
        0x82 to "ang", 0x83 to "ei", 0x85 to "ai", 0x86 to "in", 0x87 to "iu",
        0x88 to "ong", 0x89 to "ao", 0x8A to "an", 0x8B to "uai", 0x8C to "en",
        0x8D to "iong", 0x8E to "uan", 0x8F to "ia", 0x90 to "ing", 0x91 to "ie",
        0x92 to "er", 0x93 to "iao", 0x94 to "ian", 0x96 to "eng", 0x97 to "iang",
        0x98 to "ui", 0x9A to "uang", 0x9B to "a", 0x9C to "e", 0x9D to "i",
        0x9E to "o", 0x9F to "uo", 0xA0 to "un", 0xA1 to "u", 0xA2 to "v",
        0xA3 to "ve", 0xA4 to "ou", 0xA5 to "ua",
    )

    /** 解析一份 Gboard 词典；不是这种文件时返回 null。 */
    fun parseOrNull(bytes: ByteArray): List<UserWordEntry>? {
        if (bytes.size < 0x400 || !bytes.startsWith(MAGIC)) return null
        val trieAt = indexOf(bytes, DA_TRIE)
        if (trieAt < 0) return null
        val rowsAt = indexOf(bytes, PHRASE_TABLE)
        if (rowsAt < 0) return null
        if (indexOf(bytes, P_TABLE) < 0) return null
        val wordsAt = indexOf(bytes, PHRASE_TABLE, rowsAt + 1)
        if (wordsAt < 0) return null

        val structure = trieAt + 16
        val nodeCount = readI32(bytes, structure + 12)
        val nodeBase = structure + 536
        if (nodeCount !in 2..1_000_000 || nodeBase + nodeCount * 8 > bytes.size) return null
        val rowCount = readI32(bytes, wordsAt + 20)
        val rowSize = readI32(bytes, wordsAt + 24)
        val rowBase = wordsAt + 28
        if (rowCount !in 1..MAX_ENTRIES || rowSize < 14) return null
        if (rowBase + rowCount * rowSize > bytes.size) return null

        val words = LinkedHashMap<String, Pair<String, Int>>()
        for (index in 0 until rowCount) {
            val offset = rowBase + index * rowSize
            val keyNode = readI32(bytes, offset)
            val valNode = readI32(bytes, offset + 4)
            val flags = (bytes[offset + 11].toInt() and 0xff)
            if (flags and FLAG_VALUE != 0) continue
            val valPath = triePath(bytes, nodeBase, nodeCount, valNode) ?: continue
            val word = decodeText(valPath)
            if (word.isEmpty()) continue
            var pinyin = words[word]?.first.orEmpty()
            var rank = words[word]?.second ?: 0
            if (flags and FLAG_KEY != 0) {
                val keyPath = triePath(bytes, nodeBase, nodeCount, keyNode)
                if (keyPath != null) {
                    val decoded = decodePinyin(keyPath)
                    if (decoded.isNotEmpty()) pinyin = decoded
                }
                val frequency = readI32(bytes, offset + 8) and 0xFFFFFF
                if (frequency > rank) rank = frequency
            }
            words[word] = pinyin to rank
        }

        val entries = words.mapNotNull { (word, value) ->
            val (pinyin, rank) = value
            val code = when {
                pinyin.isNotEmpty() -> pinyin
                else -> PinyinLexicon.pinyin(word) ?: return@mapNotNull null
            }
            UserWordEntry(word, code, rank.coerceAtLeast(1))
        }
        return entries.ifEmpty { null }
    }

    /** 沿 check 指针上溯到根，反向得到路径字节。 */
    private fun triePath(bytes: ByteArray, nodeBase: Int, nodeCount: Int, target: Int): ByteArray? {
        if (target <= 0 || target >= nodeCount) return null
        val out = ArrayList<Int>()
        var node = target
        var steps = 0
        while (steps++ < MAX_STEPS) {
            if (node == ROOT) {
                val path = ByteArray(out.size)
                for (index in out.indices) path[index] = out[out.size - 1 - index].toByte()
                return path
            }
            if (node <= 0 || node >= nodeCount) return null
            val parent = readI32(bytes, nodeBase + node * 8 + 4)
            if (parent <= 0 || parent >= nodeCount) return null
            val parentBase = readI32(bytes, nodeBase + parent * 8)
            val char = node - parentBase
            if (char < 0 || char > 255) return null
            out.add(char)
            node = parent
        }
        return null
    }

    /** 键路径解成音节：`0xEE` + 声母码 + 韵母码，三字节一个音节。 */
    private fun decodePinyin(path: ByteArray): String {
        val syllables = ArrayList<String>()
        var index = 0
        while (index < path.size) {
            val lead = path[index].toInt() and 0xff
            if (lead == 0) break
            if (lead < 0x80) {
                index += 1
                continue
            }
            if (lead != PUA_LEAD || index + 2 >= path.size) break
            val initial = INITIALS[path[index + 1].toInt() and 0xff] ?: break
            val finalIndex = path[index + 2].toInt() and 0xff
            if (finalIndex == ABBREVIATION) {
                index += 3
                continue
            }
            val final = FINALS[finalIndex] ?: break
            syllables.add(initial + final)
            index += 3
        }
        return syllables.joinToString(" ")
    }

    /** 词面路径解成文本。 */
    private fun decodeText(path: ByteArray): String {
        var length = path.size
        if (length > 0 && path[length - 1] == 0.toByte()) length -= 1
        return String(path, 0, length, Charsets.UTF_8).trim()
    }

    private fun indexOf(bytes: ByteArray, needle: ByteArray, from: Int = 0): Int {
        if (needle.isEmpty()) return -1
        outer@ for (start in from..bytes.size - needle.size) {
            for (index in needle.indices) {
                if (bytes[start + index] != needle[index]) continue@outer
            }
            return start
        }
        return -1
    }

    private fun readI32(bytes: ByteArray, offset: Int): Int {
        if (offset < 0 || offset + 3 >= bytes.size) return 0
        return (bytes[offset].toInt() and 0xff) or
            ((bytes[offset + 1].toInt() and 0xff) shl 8) or
            ((bytes[offset + 2].toInt() and 0xff) shl 16) or
            ((bytes[offset + 3].toInt() and 0xff) shl 24)
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean {
        if (size < prefix.size) return false
        return prefix.indices.all { this[it] == prefix[it] }
    }
}
