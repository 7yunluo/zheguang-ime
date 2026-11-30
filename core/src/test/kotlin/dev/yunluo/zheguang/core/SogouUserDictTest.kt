// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SogouUserDictTest {

    /** 一条样例词：词面、音节与次数。 */
    private data class Sample(val word: String, val syllables: List<String>, val count: Int)

    /** 老格式里的两个盐值（存在文件尾部）与每条记录的盐值。 */
    private val salt2 = 12345
    private val salt3 = 6789
    private val salt1 = 7

    /**
     * 拼一份最小可解析的老格式备份。
     *
     * 布局：键表 / 属性表 / 整数表之后是三个区表（索引、属性、数据两段），数据区里
     * 500 个哈希桶、索引槽、属性记录、拼音记录、词记录依次排开，词条按属性记录的链走。
     */
    private fun buildBackup(samples: List<Sample>): ByteArray {
        val buf = ByteArray(32 * 1024)
        var pos = 0

        fun u16(value: Int) {
            buf[pos] = value.toByte()
            buf[pos + 1] = (value shr 8).toByte()
            pos += 2
        }

        fun u32(value: Int) {
            for (index in 0 until 4) buf[pos + index] = (value shr (8 * index)).toByte()
            pos += 4
        }

        fun patchU32(at: Int, value: Int) {
            for (index in 0 until 4) buf[at + index] = (value shr (8 * index)).toByte()
        }

        fun syllableIndex(syllable: String): Int =
            SogouBackupParser.SYLLABLES.indexOf(syllable).also { require(it >= 0) { "未知音节 $syllable" } }

        u32(0x12345678)
        u32(72)
        u32(1)
        u32(1)
        u32(2)
        u16(2)
        u16(8)
        listOf(10, 0, 6, 6, 7, 6, 6, 6).forEach { u16(it) }
        u32(0)
        u32(0)
        u32(-1)
        u32(10000)
        u32(7)
        u32(0)
        u32(1)
        u32(10000)
        u32(100000)
        u32(100000)
        u32(0)
        u32(0)
        u32(0)
        u32(1)
        u32(1)
        u32(2)

        val indexItemPos = pos
        pos += 12
        val attrItemPos = pos
        pos += 12
        val pinyinItemPos = pos
        pos += 12
        val wordItemPos = pos
        pos += 12
        val base = pos

        u32(0)
        u32(samples.size)
        pos += 8 * 499
        val indexStore = pos
        val slotPos = pos
        pos += 8 * samples.size
        val recordPos = pos
        pos += 22 * samples.size
        val pinyinPos = pos
        val pinyinOffsets = samples.map { sample ->
            val offset = pos - pinyinPos
            u16(sample.syllables.size * 2)
            sample.syllables.forEach { u16(syllableIndex(it)) }
            offset
        }
        val wordPos = pos
        val xorKey = (((salt1 + salt2) shl 2) + ((salt1 + salt3) shl 2)) and 0xffff
        val shift = salt2 % 8
        val wordOffsets = samples.map { sample ->
            val offset = pos - wordPos
            u16(sample.word.length * 2)
            for (char in sample.word) {
                val plain = (char.code xor xorKey) and 0xffff
                val encoded = if (shift == 0) plain else ((plain shl shift) or (plain ushr (16 - shift))) and 0xffff
                u16(encoded)
            }
            offset
        }
        val tailPos = pos
        u32(salt2)
        u32(salt3)
        pos += 12

        patchU32(indexItemPos, 4000)
        patchU32(indexItemPos + 4, pos - indexStore)
        patchU32(indexItemPos + 8, pos - indexStore)
        patchU32(attrItemPos, recordPos - base)
        patchU32(attrItemPos + 4, 22 * samples.size)
        patchU32(attrItemPos + 8, 22 * samples.size)
        patchU32(pinyinItemPos, pinyinPos - base)
        patchU32(pinyinItemPos + 4, wordPos - pinyinPos)
        patchU32(pinyinItemPos + 8, wordPos - pinyinPos)
        patchU32(wordItemPos, wordPos - base)
        patchU32(wordItemPos + 4, tailPos - wordPos)
        patchU32(wordItemPos + 8, tailPos - wordPos)
        samples.indices.forEach { index ->
            patchU32(slotPos + 8 * index, pinyinOffsets[index])
            patchU32(slotPos + 8 * index + 4, index * 22)
        }
        samples.forEachIndexed { index, sample ->
            val at = recordPos + index * 22
            patchU32(at, wordOffsets[index])
            buf[at + 4] = sample.count.toByte()
            buf[at + 5] = (sample.count shr 8).toByte()
            buf[at + 12] = salt1.toByte()
            buf[at + 13] = (salt1 shr 8).toByte()
            patchU32(at + 14, -1)
            patchU32(at + 18, -1)
        }
        patchU32(0x58, pos - 232)
        return buf.copyOf(pos)
    }

    /** 拼一份最小可解析的新格式（`SGPU`）备份。 */
    private fun buildSgpu(samples: List<Sample>): ByteArray {
        val indexBegin = 0x60
        val dictBegin = indexBegin + 4 * samples.size
        val body = ByteArray(16 * 1024)
        var pos = 0
        val offsets = ArrayList<Int>()
        fun u16(value: Int) {
            body[pos] = value.toByte()
            body[pos + 1] = (value shr 8).toByte()
            pos += 2
        }
        for (sample in samples) {
            offsets.add(pos)
            u16(sample.count)
            pos += 2
            pos += 5
            u16(sample.syllables.size * 2)
            sample.syllables.forEach { u16(SogouBackupParser.SYLLABLES.indexOf(it)) }
            pos += 2
            u16(sample.word.length * 2)
            for (char in sample.word) {
                u16(char.code)
            }
        }
        val head = ByteArray(dictBegin)
        fun putU32(at: Int, value: Int) {
            for (index in 0 until 4) head[at + index] = (value ushr (8 * index)).toByte()
        }
        putU32(0, 0x55504753)
        putU32(0x38, indexBegin)
        putU32(0x3c, 4 * samples.size)
        putU32(0x40, samples.size)
        putU32(0x44, dictBegin)
        putU32(0x48, pos)
        putU32(0x4c, pos)
        offsets.forEachIndexed { index, offset -> putU32(indexBegin + 4 * index, offset) }
        return head + body.copyOf(pos)
    }

    @Test
    fun readsOldFormatBackup() {
        val dict = SogouBackupParser.parse(
            buildBackup(
                listOf(
                    Sample("你好", listOf("ni", "hao"), 5),
                    Sample("世界", listOf("shi", "jie"), 3),
                ),
            ),
        )
        assertEquals(2, dict.entries.size)
        assertEquals("你好", dict.entries[0].word)
        assertEquals(listOf("ni", "hao"), dict.entries[0].syllables)
        assertEquals(5, dict.entries[0].count)
        assertEquals("世界", dict.entries[1].word)
        assertEquals(3, dict.entries[1].count)
    }

    @Test
    fun readsNewFormatBackup() {
        val dict = SogouBackupParser.parse(
            buildSgpu(
                listOf(
                    Sample("我们", listOf("wo", "men"), 12),
                    Sample("键盘", listOf("jian", "pan"), 1),
                ),
            ),
        )
        assertEquals(2, dict.entries.size)
        assertEquals("我们", dict.entries[0].word)
        assertEquals(listOf("wo", "men"), dict.entries[0].syllables)
        assertEquals(12, dict.entries[0].count)
        assertEquals("键盘", dict.entries[1].word)
    }

    @Test
    fun convertsToUserWords() {
        val dict = SogouBackupParser.parse(
            buildBackup(
                listOf(
                    Sample("你好", listOf("ni", "hao"), 5),
                    Sample("abc", listOf("a", "b", "c"), 1),
                    Sample("世界", listOf("shi"), 1),
                ),
            ),
        )
        val entries = dict.toEntries()
        assertEquals(1, entries.size)
        assertEquals("你好", entries[0].word)
        assertEquals("ni hao", entries[0].pinyin)
        assertEquals(5, entries[0].count)
    }

    @Test
    fun recognisesOnlyBackups() {
        assertTrue(
            SogouBackupParser.looksLike(
                buildBackup(listOf(Sample("你好", listOf("ni", "hao"), 1))),
            ),
        )
        assertFalse(SogouBackupParser.looksLike(ByteArray(4096)))
        assertFalse(SogouBackupParser.looksLike("你好\tni hao\t1\n".toByteArray()))
    }

    /** 改掉某个 u32 字段，模拟损坏的备份。 */
    private fun ByteArray.patchU32(at: Int, value: Int): ByteArray = copyOf().also { bytes ->
        for (index in 0 until 4) bytes[at + index] = (value ushr (8 * index)).toByte()
    }

    /** 改掉某个 u16 字段。 */
    private fun ByteArray.patchU16(at: Int, value: Int): ByteArray = copyOf().also { bytes ->
        bytes[at] = value.toByte()
        bytes[at + 1] = (value shr 8).toByte()
    }

    @Test
    fun rejectsBrokenIndexes() {
        val sample = buildBackup(listOf(Sample("你好", listOf("ni", "hao"), 1)))
        // 键表的属性下标指向不存在的条目
        assertFailsWith<IllegalArgumentException> { SogouBackupParser.parse(sample.patchU32(0x28, 99)) }
        // 属性表的字段数超过键表的字段数
        assertFailsWith<IllegalArgumentException> { SogouBackupParser.parse(sample.patchU32(0x38, 99)) }
        // 字段类型不在类型表里
        assertFailsWith<IllegalArgumentException> { SogouBackupParser.parse(sample.patchU16(0x18, 999)) }
        // 拼音区下标越界
        assertFailsWith<IllegalArgumentException> { SogouBackupParser.parse(sample.patchU32(0x2c, 99)) }
        // 数据区下标越界
        assertFailsWith<IllegalArgumentException> { SogouBackupParser.parse(sample.patchU32(0x40, 99)) }
        // 改坏之后嗅探要能兜住，不能把异常抛给导入入口
        assertNull(SogouBackupParser.parseOrNull(sample.patchU32(0x28, 99)))
    }
}
