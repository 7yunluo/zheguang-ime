// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RimeUserDbTest {

    @Test
    fun `解析 userdb 导出文本`() {
        val entries = RimeUserDb.parseText(
            """
                # Rime user dictionary
                #@/db_name	rime_frost
                #@/tick	905887
                A 	A	c=9 d=0.980581 t=905887
                a 	啊	c=2817 d=30.2245 t=905887
                a li yun 	阿里云	c=130 d=8.27844 t=905887
                zuo zhi qian 	做之前	c=2 d=0.532592 t=905887
            """.trimIndent(),
        )
        assertEquals(3, entries.size)
        assertEquals(UserWordEntry("啊", "a", 2817), entries.first { it.word == "啊" })
        assertEquals(UserWordEntry("阿里云", "a li yun", 130), entries.first { it.word == "阿里云" })
    }

    @Test
    fun `只有两列的导出文本按一次算`() {
        val entries = RimeUserDb.parseText("ni hao 	你好\n")
        assertEquals(listOf(UserWordEntry("你好", "ni hao", 1)), entries)
    }

    @Test
    fun `识别导出文本`() {
        assertTrue(RimeUserDb.looksLikeText("#@/db_name\trime_frost\n#@/db_type\tuserdb\n"))
        assertTrue(RimeUserDb.looksLikeText("# Rime user dictionary\na \t啊\tc=2 d=1 t=1\n"))
        assertFalse(RimeUserDb.looksLikeText("折光\tzhe guang\t7\n"))
    }

    @Test
    fun `读 leveldb 表文件`() {
        val bytes = table(
            listOf(
                key("a", "啊", 1) to "c=2817 d=30.2245 t=905887",
                key("a li yun", "阿里云", 2) to "c=130 d=8.27844 t=905887",
                key("/db_name", "") to "rime_frost",
            ),
        )
        val entries = RimeUserDb.entries(listOf(RimeUserDb.File("460822.ldb", bytes)))
        assertEquals(2, entries.size)
        assertEquals(UserWordEntry("啊", "a", 2817), entries.first { it.word == "啊" })
        assertEquals(UserWordEntry("阿里云", "a li yun", 130), entries.first { it.word == "阿里云" })
    }

    @Test
    fun `同名键取词频大的`() {
        val old = table(listOf(key("a", "啊", 1) to "c=3 d=1 t=1"))
        val fresh = table(listOf(key("a", "啊", 9) to "c=40 d=1 t=9"))
        val entries = RimeUserDb.entries(
            listOf(RimeUserDb.File("1.ldb", old), RimeUserDb.File("2.ldb", fresh)),
        )
        assertEquals(listOf(UserWordEntry("啊", "a", 40)), entries)
    }

    @Test
    fun `表文件里的删除标记不算词条`() {
        val old = table(listOf(key("a", "啊", 1) to "c=3 d=1 t=1"))
        val tombstone = table(listOf(key("a", "啊", 9) to "c=-1 d=1 t=9"))
        val entries = RimeUserDb.entries(
            listOf(RimeUserDb.File("1.ldb", old), RimeUserDb.File("2.ldb", tombstone)),
        )
        assertTrue(entries.isEmpty())
        assertTrue(RimeUserDb.parseText("a \t啊\tc=-1 d=1 t=9\n").isEmpty())
    }

    @Test
    fun `九键方案的备份按数字码还原拼音`() {
        val bytes = table(listOf(key("9426", "西安", 1) to "c=7 d=1 t=1"))
        val entries = RimeUserDb.entries(listOf(RimeUserDb.File("460822.ldb", bytes)))
        assertEquals(listOf(UserWordEntry("西安", "xi an", 7)), entries)
        // 导出文本里的数字码同样还原
        assertEquals(listOf(UserWordEntry("西安", "xi an", 7)), RimeUserDb.parseText("9426 \t西安\tc=7 d=1 t=1\n"))
    }

    @Test
    fun `读每条记录的次数与衰减权重`() {
        val bytes = table(
            listOf(
                key("a", "啊", 1) to "c=2817 d=30.2245 t=905887",
                key("a li yun", "阿里云", 2) to "c=130 d=8.27844 t=905887",
                "/tick".toByteArray() to "905887",
            ),
        )
        val states = RimeUserDb.states(listOf(RimeUserDb.File("460822.ldb", bytes)))
        assertEquals(2, states.size)
        val a = states.first { it.word == "啊" }
        assertEquals("a", a.code)
        assertEquals(2817, a.commits)
        assertEquals(30.2245, a.dee, 1e-9)
        assertEquals(905887, a.tick)
    }

    @Test
    fun `读全局 tick 取最后写入的那份`() {
        val old = log(batch(puts = listOf("/tick".toByteArray() to "50")))
        val fresh = log(batch(puts = listOf("/tick".toByteArray() to "120")))
        assertEquals(
            120,
            RimeUserDb.tick(listOf(RimeUserDb.File("1.log", old), RimeUserDb.File("2.log", fresh))),
        )
        assertNull(RimeUserDb.tick(emptyList()))
    }

    @Test
    fun `读 leveldb 写日志`() {
        val bytes = log(
            batch(
                puts = listOf(key("ni hao", "你好", 1) to "c=5 d=1 t=9"),
                deletes = listOf(key("b", "不", 2)),
            ),
        )
        val items = LevelDbFile.log(bytes)
        assertEquals(2, items.size)
        assertEquals("c=5 d=1 t=9", String(items[0].value))
        assertTrue(items[1].deleted)
        val entries = RimeUserDb.entries(listOf(RimeUserDb.File("460830.log", bytes)))
        assertEquals(listOf(UserWordEntry("你好", "ni hao", 5)), entries)
    }

    @Test
    fun `snappy 块`() {
        // 先放一段原文，再按「复制」标签重复，覆盖重叠复制的还原
        val compressed = byteArrayOf(
            12, // 解压后 12 字节
            (2 shl 2).toByte(), 'a'.code.toByte(), 'b'.code.toByte(), 'c'.code.toByte(),
            (8 shl 2 or 2).toByte(), 3, 0,
        )
        assertContentEquals("abcabcabcabc".toByteArray(), LevelDbFile.snappy(compressed))
    }

    @Test
    fun `压缩的块也能读`() {
        val bytes = table(
            listOf(key("a", "啊", 1) to "c=2817 d=1 t=1"),
            compress = true,
        )
        val entries = RimeUserDb.entries(listOf(RimeUserDb.File("460822.ldb", bytes)))
        assertEquals(listOf(UserWordEntry("啊", "a", 2817)), entries)
    }

    @Test
    fun `坏数据不抛异常`() {
        assertNull(LevelDbFile.snappy(byteArrayOf(9, 0)))
        assertTrue(LevelDbFile.table(byteArrayOf(1, 2, 3)).isEmpty())
        assertTrue(LevelDbFile.log(byteArrayOf(1, 2, 3)).isEmpty())
    }

    @Test
    fun `从 tar 包里取 userdb`() {
        val archive = tar(
            "rime_frost.userdb/" to ByteArray(0),
            "rime_frost.userdb/460822.ldb" to table(
                listOf(key("a", "啊", 1) to "c=2817 d=1 t=1"),
            ),
            "rime_frost.userdb/460830.log" to log(
                batch(puts = listOf(key("ni hao", "你好", 2) to "c=5 d=1 t=9")),
            ),
        )
        val members = TarArchive.members(ByteArrayInputStream(archive))
        val files = members
            .filter { it.name.endsWith(".ldb") || it.name.endsWith(".log") }
            .map { RimeUserDb.File(it.name, it.bytes) }
        assertEquals(2, files.size)
        val entries = RimeUserDb.entries(files)
        assertEquals(2, entries.size)
        assertEquals(UserWordEntry("啊", "a", 2817), entries.first { it.word == "啊" })
        assertEquals(UserWordEntry("你好", "ni hao", 5), entries.first { it.word == "你好" })
    }

    @Test
    fun `pax 扩展头里的长名`() {
        val long = "rime_frost.userdb/" + "长".repeat(60) + ".userdb.txt"
        val pax = paxRecord("path", long)
        val archive = member("PaxHeader/x", pax, 'x') +
            member("rime_frost.userdb/short.txt", "hi".toByteArray()) +
            ByteArray(1024)
        assertEquals(long, TarArchive.members(ByteArrayInputStream(archive)).single().name)
    }

    @Test
    fun `GNU 二进制长度`() {
        val content = "ni hao \t你好\n".toByteArray()
        val header = memberHeader("x.userdb.txt", 0)
        // size 字段换成 GNU 的二进制写法：首字节 0x80 + 大端数值
        header[124] = 0x80.toByte()
        var value = content.size.toLong()
        for (index in 135 downTo 125) {
            header[index] = (value and 0xff).toByte()
            value = value shr 8
        }
        val archive = header + content + ByteArray((512 - content.size % 512) % 512) + ByteArray(1024)
        val members = TarArchive.members(ByteArrayInputStream(archive))
        assertEquals("x.userdb.txt", members.single().name)
        assertContentEquals(content, members.single().bytes)
    }

    @Test
    fun `不需要的成员直接跳过`() {
        val archive = tar(
            "rime_frost.userdb/CURRENT" to "MANIFEST-000001\n".toByteArray(),
            "rime_frost.userdb/460822.ldb" to table(listOf(key("a", "啊", 1) to "c=2817 d=1 t=1")),
        )
        val kept = ArrayList<String>()
        TarArchive.forEachMember(
            ByteArrayInputStream(archive),
            keep = { it.endsWith(".ldb") },
        ) { kept += it.name }
        assertEquals(listOf("rime_frost.userdb/460822.ldb"), kept)
    }

    @Test
    fun `识别 tar 包`() {
        val archive = tar("a.txt" to "hi".toByteArray())
        assertTrue(TarArchive.looksLike(archive.copyOf(512)))
        val junk = ByteArray(512).also { "折光\tzhe guang\n".toByteArray().copyInto(it) }
        assertFalse(TarArchive.looksLike(junk))
    }

    @Test
    fun `单个成员过大时整包报错`() {
        val archive = memberHeader("big.ldb", 300L * 1024 * 1024)
        assertFailsWith<IllegalStateException> { TarArchive.members(ByteArrayInputStream(archive)) }
    }

    @Test
    fun `超过旧上限的大成员能读进来`() {
        // 70MB 是早先的整包上限，真机上长期使用的备份会超过它
        val bytes = ByteArray(70 * 1024 * 1024) { (it % 251).toByte() }
        val members = TarArchive.members(ByteArrayInputStream(tar("big.ldb" to bytes)))
        assertEquals(1, members.size)
        assertEquals(bytes.size, members.single().bytes.size)
    }

    @Test
    fun `长文件名过长时整包报错`() {
        val archive = memberHeader("long-name", 70_000, type = 'L')
        assertFailsWith<IllegalStateException> { TarArchive.members(ByteArrayInputStream(archive)) }
    }

    @Test
    fun `pax 扩展头里的长度`() {
        val content = "ni hao \t你好\n".toByteArray()
        // 头部写 0 长度，真实长度由 pax 的 size 记录给出
        val archive = member("PaxHeader/x", paxRecord("size", content.size.toString()), 'x') +
            memberHeader("x.userdb.txt", 0) +
            content + ByteArray((512 - content.size % 512) % 512) +
            ByteArray(1024)
        assertContentEquals(content, TarArchive.members(ByteArrayInputStream(archive)).single().bytes)
    }

    @Test
    fun `头部被截断时报错`() {
        val archive = memberHeader("a.ldb", 0).copyOf(300)
        assertFailsWith<IllegalStateException> { TarArchive.members(ByteArrayInputStream(archive)) }
    }

    @Test
    fun `截断的包报错而不是收下零字节成员`() {
        val archive = memberHeader("a.ldb", 100)
        assertFailsWith<IllegalStateException> { TarArchive.members(ByteArrayInputStream(archive)) }
    }

    @Test
    fun `块尾重启点数为负时不死循环`() {
        // 块尾四字节 FE FF FF FF 解出重启点数 -2，游标读到块尾后不再前进
        val body = byteArrayOf(0, 7, 0, 1, 2, 3, 0xFE.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
        val bytes = rawTable(indexOffset = varint(0), indexSize = varint(body.size), data = body)
        assertTrue(within(2_000) { LevelDbFile.table(bytes) }.isEmpty())
    }

    @Test
    fun `索引指向越界的块时不抛异常`() {
        val bytes = rawTable(
            indexOffset = varint(Int.MAX_VALUE),
            indexSize = varint(Int.MAX_VALUE),
            data = ByteArray(0),
        )
        assertTrue(within(2_000) { LevelDbFile.table(bytes) }.isEmpty())
    }

    @Test
    fun `分片的写日志能拼起来`() {
        val payload = batch(puts = listOf(key("a", "啊", 1) to "c=2817 d=1 t=1"))
        val out = ByteArrayOutputStream()
        val parts = listOf(
            payload.copyOfRange(0, 5) to 2,
            payload.copyOfRange(5, 10) to 3,
            payload.copyOfRange(10, payload.size) to 4,
        )
        for ((part, type) in parts) {
            out.write(ByteArray(4))
            out.write(part.size and 0xff)
            out.write((part.size ushr 8) and 0xff)
            out.write(type)
            out.write(part)
        }
        val entries = RimeUserDb.entries(listOf(RimeUserDb.File("a.log", out.toByteArray())))
        assertEquals(listOf(UserWordEntry("啊", "a", 2817)), entries)
    }

    @Test
    fun `声明的解压长度过大时放弃 snappy 块`() {
        assertNull(LevelDbFile.snappy(varint(Int.MAX_VALUE) + byteArrayOf(0)))
    }

    /* ---------------- 测试数据 ---------------- */

    /** leveldb 的键：`编码<TAB>词` 后跟时间戳。 */
    private fun key(code: String, word: String, tick: Int = 0): ByteArray =
        code.toByteArray() + '\t'.code.toByte() + word.toByteArray() + varint(tick)

    /** 一份单块的表文件。 */
    private fun table(
        entries: List<Pair<ByteArray, String>>,
        compress: Boolean = false,
    ): ByteArray {
        val data = block(entries.map { it.first to it.second.toByteArray() })
        val stored = if (compress) snappyLiteral(data) else data
        val out = ByteArrayOutputStream()
        out.write(stored)
        out.write(if (compress) 1 else 0)
        out.write(ByteArray(4))
        val indexOffset = out.size()
        val handle = varint(0) + varint(stored.size)
        val index = block(listOf(entries.last().first to handle))
        out.write(index)
        out.write(0)
        out.write(ByteArray(4))
        val footer = ByteArrayOutputStream()
        footer.write(varint(0))
        footer.write(varint(0))
        footer.write(varint(indexOffset))
        footer.write(varint(index.size))
        while (footer.size() < 40) footer.write(0)
        footer.write(byteArrayOf(0x57, 0xfb.toByte(), 0x80.toByte(), 0x8b.toByte(), 0x24, 0x75, 0x47, 0xdb.toByte()))
        out.write(footer.toByteArray())
        return out.toByteArray()
    }

    /** 前缀压缩的块，尾部一个重启点。 */
    private fun block(entries: List<Pair<ByteArray, ByteArray>>): ByteArray {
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

    /** 一条写日志记录，只有一个 32KB 块时够用。 */
    private fun log(vararg batches: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (batch in batches) {
            out.write(ByteArray(4))
            out.write(batch.size and 0xff)
            out.write((batch.size ushr 8) and 0xff)
            out.write(1)
            out.write(batch)
        }
        return out.toByteArray()
    }

    /** 一段批量写。 */
    private fun batch(
        puts: List<Pair<ByteArray, String>>,
        deletes: List<ByteArray> = emptyList(),
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(ByteArray(8))
        out.write(fixed32(puts.size + deletes.size))
        for ((key, value) in puts) {
            val bytes = value.toByteArray()
            out.write(1)
            out.write(varint(key.size))
            out.write(key)
            out.write(varint(bytes.size))
            out.write(bytes)
        }
        for (key in deletes) {
            out.write(0)
            out.write(varint(key.size))
            out.write(key)
        }
        return out.toByteArray()
    }

    /** 在后台线程上跑，超时没返回就判失败。 */
    private fun <T> within(millis: Long, body: () -> T): T {
        val result = AtomicReference<T>()
        val failure = AtomicReference<Throwable>()
        val worker = Thread {
            try {
                result.set(body())
            } catch (error: Throwable) {
                failure.set(error)
            }
        }
        worker.isDaemon = true
        worker.start()
        worker.join(millis)
        assertFalse(worker.isAlive, "解析在 ${millis}ms 内没有返回")
        failure.get()?.let { throw it }
        return result.get()
    }

    /** 一个 tar 包。 */
    /** 一个成员：头 + 内容 + 补齐。 */
    private fun member(name: String, bytes: ByteArray, type: Char = '0'): ByteArray =
        memberHeader(name, bytes.size.toLong(), type) + bytes +
            ByteArray((512 - bytes.size % 512) % 512)

    /** 一条 pax 记录：`<长度> key=value\n`，长度把自身也数进去。 */
    private fun paxRecord(key: String, value: String): ByteArray {
        val body = " $key=$value\n".toByteArray(Charsets.UTF_8)
        var length = body.size + 1
        while (true) {
            val total = length.toString().length + body.size
            if (total == length) break
            length = total
        }
        return length.toString().toByteArray(Charsets.US_ASCII) + body
    }

    private fun tar(vararg members: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        for ((name, bytes) in members) {
            out.write(memberHeader(name, bytes.size.toLong()))
            out.write(bytes)
            repeat((512 - bytes.size % 512) % 512) { out.write(0) }
        }
        out.write(ByteArray(1024))
        return out.toByteArray()
    }

    /** 一个成员头；后面不带内容。 */
    private fun memberHeader(name: String, size: Long, type: Char = '0'): ByteArray {
        val header = ByteArray(512)
        name.toByteArray().copyInto(header, 0)
        "0000644".toByteArray().copyInto(header, 100)
        "0000000".toByteArray().copyInto(header, 108)
        "0000000".toByteArray().copyInto(header, 116)
        "%011o".format(size).toByteArray().copyInto(header, 124)
        "%011o".format(0).toByteArray().copyInto(header, 136)
        header[156] = type.code.toByte()
        "ustar".toByteArray().copyInto(header, 257)
        "00".toByteArray().copyInto(header, 263)
        var sum = 0L
        for (index in header.indices) {
            sum += if (index in 148 until 156) ' '.code.toLong() else (header[index].toInt() and 0xff).toLong()
        }
        "%06o".format(sum).toByteArray().copyInto(header, 148)
        header[154] = 0
        header[155] = ' '.code.toByte()
        return header
    }

    /** 一份表文件：一块内容（压缩方式 0）加指向它的索引与 footer。 */    private fun rawTable(indexOffset: ByteArray, indexSize: ByteArray, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(data)
        out.write(0)
        out.write(ByteArray(4))
        val footer = ByteArrayOutputStream()
        footer.write(varint(0))
        footer.write(varint(0))
        footer.write(indexOffset)
        footer.write(indexSize)
        while (footer.size() < 40) footer.write(0)
        footer.write(byteArrayOf(0x57, 0xfb.toByte(), 0x80.toByte(), 0x8b.toByte(), 0x24, 0x75, 0x47, 0xdb.toByte()))
        out.write(footer.toByteArray())
        return out.toByteArray()
    }

    /** 只用字面量编码的 snappy，够测读的一侧。 */
    private fun snappyLiteral(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(varint(data.size))
        var position = 0
        while (position < data.size) {
            val run = minOf(60, data.size - position)
            out.write((run - 1) shl 2)
            out.write(data, position, run)
            position += run
        }
        return out.toByteArray()
    }

    private fun varint(value: Int): ByteArray {
        val out = ByteArrayOutputStream()
        var left = value
        while (true) {
            val part = left and 0x7f
            left = left ushr 7
            if (left == 0) {
                out.write(part)
                return out.toByteArray()
            }
            out.write(part or 0x80)
        }
    }

    private fun fixed32(value: Int): ByteArray = byteArrayOf(
        value.toByte(),
        (value ushr 8).toByte(),
        (value ushr 16).toByte(),
        (value ushr 24).toByte(),
    )
}
