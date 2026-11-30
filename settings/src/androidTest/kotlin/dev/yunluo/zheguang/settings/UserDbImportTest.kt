// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.luben.zstd.ZstdInputStream
import com.github.luben.zstd.ZstdOutputStream
import dev.yunluo.zheguang.core.UserDictRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/** rime userdb 的导入：zstd 解压能起来，每份文件单独成一份用户词库。 */
@RunWith(AndroidJUnit4::class)
class UserDbImportTest {

    @Test
    fun zstd解压可用() {
        val decoded = ZstdInputStream(ByteArrayInputStream(ZSTD_PAYLOAD)).use { it.readBytes() }
        assertEquals("折光输入法 userdb 备份包 zstd 解压测试", String(decoded, Charsets.UTF_8))
    }

    @Test
    fun userdb导出成单独的用户词库() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = UserDictStore.repository(context)
        val file = writeUserDb(context, "rime_frost.userdb.txt")
        try {
            val imported = importDictionary(context, Uri.fromFile(file))
            assertTrue(imported is DictionaryImport.UserWords)
            val dictionary = imported.dictionary
            assertEquals("rime_frost", dictionary.title)
            assertEquals(UserDictRepository.SOURCE_USER, dictionary.source)
            // 纯英文词条被跳过，词频按 c= 取
            assertEquals(2, dictionary.count)
            val entry = repository.dictionaryEntries(dictionary.id).first { it.word == "阿里云" }
            assertEquals("a li yun", entry.pinyin)
            assertEquals(130, entry.count)
            assertEquals(listOf(dictionary.id), repository.importedDictionaries().map { it.id })
            assertTrue(repository.baseEntries().isEmpty())
            assertTrue(repository.wordlistDictionaries().isEmpty())
        } finally {
            repository.dictionaries().forEach { repository.removeDictionary(it.id) }
            file.delete()
        }
    }

    @Test
    fun 每份userdb单独成库() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = UserDictStore.repository(context)
        val first = writeUserDb(context, "rime_frost.userdb.txt")
        val second = writeUserDb(context, "rime_ice.userdb.txt")
        try {
            importDictionary(context, Uri.fromFile(first))
            importDictionary(context, Uri.fromFile(second))
            val titles = repository.importedDictionaries().map { it.title }.sorted()
            assertEquals(listOf("rime_frost", "rime_ice"), titles)
        } finally {
            repository.dictionaries().forEach { repository.removeDictionary(it.id) }
            first.delete()
            second.delete()
        }
    }

    @Test
    fun tarzst备份包导入() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = UserDictStore.repository(context)
        val file = File(context.cacheDir, "rime_frost.userdb.tar.zst")
        ZstdOutputStream(file.outputStream().buffered()).use { it.write(tarPayload()) }
        try {
            val imported = importDictionary(context, Uri.fromFile(file))
            assertTrue(imported is DictionaryImport.UserWords)
            assertEquals("rime_frost", imported.dictionary.title)
            assertEquals(2, imported.dictionary.count)
        } finally {
            repository.dictionaries().forEach { repository.removeDictionary(it.id) }
            file.delete()
        }
    }

    @Test
    fun `写日志排在表文件前面也按删除处理`() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = UserDictStore.repository(context)
        val file = File(context.cacheDir, "rime_frost.userdb.tar")
        // 包里的成员顺序跟着目录读写顺序走，写日志完全可能排在表文件前面
        file.writeBytes(
            tarEntry("rime_frost.userdb/000089.log", walDelete(levelKey("a", "啊"))) +
                tarEntry(
                    "rime_frost.userdb/000050.ldb",
                    ldbTable(
                        levelKey("a", "啊") to "c=3 d=1 t=905887",
                        levelKey("ni hao", "你好") to "c=5 d=1 t=905887",
                    ),
                ) +
                ByteArray(1024),
        )
        try {
            val imported = importDictionary(context, Uri.fromFile(file))
            assertTrue(imported is DictionaryImport.UserWords)
            val words = repository.dictionaryEntries(imported.dictionary.id).map { it.word }
            assertEquals(listOf("你好"), words)
        } finally {
            repository.dictionaries().forEach { repository.removeDictionary(it.id) }
            file.delete()
        }
    }

    /** 一份最小可用的 userdb 导出文本。 */
    private fun writeUserDb(context: Context, name: String): File =
        File(context.cacheDir, name).apply { writeText(USERDB_TEXT, Charsets.UTF_8) }

    /** 打包成 tar：一个 `rime_frost.userdb/` 目录，里面一份导出文本。 */
    private fun tarPayload(): ByteArray =
        tarEntry("rime_frost.userdb/rime_frost.userdb.txt", USERDB_TEXT.toByteArray(Charsets.UTF_8)) +
            ByteArray(1024)

    /** leveldb 的键：`编码<TAB>词` 后跟一个时间戳字节。 */
    private fun levelKey(code: String, word: String): ByteArray =
        code.toByteArray(Charsets.UTF_8) + '\t'.code.toByte() + word.toByteArray(Charsets.UTF_8) + byteArrayOf(0)

    /** 一条删除记录的写日志；校验和字段不参与解析。 */
    private fun walDelete(key: ByteArray): ByteArray {
        val payload = ByteArrayOutputStream()
        payload.write(ByteArray(8))
        payload.write(byteArrayOf(1, 0, 0, 0))
        payload.write(0)
        payload.write(key.size)
        payload.write(key)
        val bytes = payload.toByteArray()
        return ByteArrayOutputStream().apply {
            write(ByteArray(4))
            write(bytes.size and 0xFF)
            write((bytes.size ushr 8) and 0xFF)
            write(1)
            write(bytes)
        }.toByteArray()
    }

    @Test
    fun `九键方案的备份也能导入`() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = UserDictStore.repository(context)
        val file = File(context.cacheDir, "zheguang_t9.userdb.tar")
        // 九键方案的 userdb 键是数字码
        file.writeBytes(
            tarEntry(
                "zheguang_t9.userdb/000050.ldb",
                ldbTable(levelKey("9426", "西安") to "c=7 d=1 t=905887"),
            ) + ByteArray(1024),
        )
        try {
            val imported = importDictionary(context, Uri.fromFile(file))
            assertTrue(imported is DictionaryImport.UserWords)
            assertEquals("zheguang_t9", imported.dictionary.title)
            val entry = repository.dictionaryEntries(imported.dictionary.id).single()
            assertEquals("西安", entry.word)
            assertEquals("xi an", entry.pinyin)
        } finally {
            repository.dictionaries().forEach { repository.removeDictionary(it.id) }
            file.delete()
        }
    }

    /** 一份最小 leveldb 表文件；内容格式见 `core` 的 `RimeUserDbTest`。 */
    private fun ldbTable(vararg entries: Pair<ByteArray, String>): ByteArray {
        val data = ldbBlock(entries.map { it.first to it.second.toByteArray(Charsets.UTF_8) })
        val out = ByteArrayOutputStream()
        out.write(data)
        out.write(0)
        out.write(ByteArray(4))
        val indexOffset = out.size()
        val index = ldbBlock(listOf(entries.last().first to varint(0) + varint(data.size)))
        out.write(index)
        out.write(0)
        out.write(ByteArray(4))
        val footer = ByteArrayOutputStream()
        footer.write(varint(0))
        footer.write(varint(0))
        footer.write(varint(indexOffset))
        footer.write(varint(index.size))
        while (footer.size() < 40) footer.write(0)
        footer.write(
            byteArrayOf(0x57, 0xfb.toByte(), 0x80.toByte(), 0x8b.toByte(), 0x24, 0x75, 0x47, 0xdb.toByte()),
        )
        out.write(footer.toByteArray())
        return out.toByteArray()
    }

    /** 前缀压缩的块，尾部一个重启点。 */
    private fun ldbBlock(entries: List<Pair<ByteArray, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        for ((key, value) in entries) {
            out.write(varint(0))
            out.write(varint(key.size))
            out.write(varint(value.size))
            out.write(key)
            out.write(value)
        }
        out.write(fixed32(0))
        out.write(fixed32(1))
        return out.toByteArray()
    }

    private fun varint(value: Int): ByteArray {
        val out = ByteArrayOutputStream()
        var left = value
        while (left >= 0x80) {
            out.write((left and 0x7F) or 0x80)
            left = left ushr 7
        }
        out.write(left)
        return out.toByteArray()
    }

    private fun fixed32(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 24) and 0xFF).toByte(),
    )

    /** 一个 ustar 文件项：512 字节头 + 内容 + 补齐。 */
    private fun tarEntry(name: String, content: ByteArray): ByteArray {
        val header = ByteArray(512)
        name.toByteArray(Charsets.UTF_8).copyInto(header)
        octal(header, 100, 8, 0b110100100) // 0644
        octal(header, 108, 8, 0)
        octal(header, 116, 8, 0)
        octal(header, 124, 12, content.size.toLong())
        octal(header, 136, 12, 0)
        header[156] = '0'.code.toByte()
        "ustar\u000000".toByteArray(Charsets.US_ASCII).copyInto(header, 257)
        for (index in 148 until 156) header[index] = ' '.code.toByte()
        octal(header, 148, 7, header.sumOf { it.toInt() and 0xff }.toLong())
        val padding = (512 - content.size % 512) % 512
        return header + content + ByteArray(padding)
    }

    /** 往头的指定位置写八进制数字，末尾留一个 NUL。 */
    private fun octal(header: ByteArray, offset: Int, length: Int, value: Long) {
        val text = value.toString(8).padStart(length - 1, '0')
        text.toByteArray(Charsets.US_ASCII).copyInto(header, offset)
        header[offset + length - 1] = 0
    }

    companion object {

        /** 服务端导出文本的形状：注释头 + `编码<TAB>词<TAB>数值串`。 */
        private val USERDB_TEXT = """
            # Rime user dictionary
            #@/db_name	rime_frost
            #@/db_type	userdb
            a 	啊	c=2817 d=30.2245 t=905887
            a li yun 	阿里云	c=130 d=8.27844 t=905887
            QAQ 	QAQ	c=3 d=1 t=905887
        """.trimIndent() + "\n"

        /** `printf '折光输入法 userdb 备份包 zstd 解压测试' | zstd` 的结果。 */
        private val ZSTD_PAYLOAD = byteArrayOf(
            0x28, 0xb5.toByte(), 0x2f, 0xfd.toByte(), 0x04, 0x58,
            0x91.toByte(), 0x01, 0x00, 0xe6.toByte(), 0x8a.toByte(), 0x98.toByte(),
            0xe5.toByte(), 0x85.toByte(), 0x89.toByte(), 0xe8.toByte(), 0xbe.toByte(), 0x93.toByte(),
            0xe5.toByte(), 0x85.toByte(), 0xa5.toByte(), 0xe6.toByte(), 0xb3.toByte(), 0x95.toByte(),
            0x20, 0x75, 0x73, 0x65, 0x72, 0x64,
            0x62, 0x20, 0xe5.toByte(), 0xa4.toByte(), 0x87.toByte(), 0xe4.toByte(),
            0xbb.toByte(), 0xbd.toByte(), 0xe5.toByte(), 0x8c.toByte(), 0x85.toByte(), 0x20,
            0x7a, 0x73, 0x74, 0x64, 0x20, 0xe8.toByte(),
            0xa7.toByte(), 0xa3.toByte(), 0xe5.toByte(), 0x8e.toByte(), 0x8b.toByte(), 0xe6.toByte(),
            0xb5.toByte(), 0x8b.toByte(), 0xe8.toByte(), 0xaf.toByte(), 0x95.toByte(), 0xd6.toByte(),
            0x61, 0xd3.toByte(), 0xb6.toByte(),
        )
    }
}
