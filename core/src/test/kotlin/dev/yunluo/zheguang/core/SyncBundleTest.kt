// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SyncBundleTest {

    private fun entry(word: String, pinyin: String, count: Int = 1) = UserWordEntry(word, pinyin, count)

    private fun sample() = SyncSnapshot(
        base = listOf(entry("晢珖", "zhe guang", 2), entry("输入法", "shu ru fa", 1)),
        learned = listOf(entry("键盘", "jian pan", 3)),
        dictionaries = listOf(
            SyncDictionary("user-词库", "我的词库", "从 rime 导入", "本地文件", true, listOf(entry("词一", "ci yi", 5))),
        ),
    )

    @Test
    fun `快照与元信息能原样读回来`() {
        val bytes = SyncBundle.toBytes(sample(), SyncBundle.Meta(createdAt = 123, device = "测试机", name = "备份一"))
        val contents = SyncBundle.read(ByteArrayInputStream(bytes))
        assertEquals("备份一", contents.meta.name)
        assertEquals("测试机", contents.meta.device)
        assertEquals(123, contents.meta.createdAt)
        assertEquals(sample().canonical(), contents.snapshot)
    }

    @Test
    fun `指纹只跟内容有关`() {
        val first = SyncBundle.fingerprint(sample())
        val second = SyncBundle.fingerprint(sample().let { it.copy(base = it.base.reversed()) })
        assertEquals(first, second)
        assertFalse(first == SyncBundle.fingerprint(sample().copy(base = emptyList())))
    }

    @Test
    fun `损坏的包读不出来`() {
        assertFailsWith<SyncBundleException> {
            SyncBundle.read(ByteArrayInputStream("not a zip".toByteArray()))
        }
    }

    @Test
    fun `路径穿越的条目会被忽略`() {
        val out = ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("manifest.properties"))
            zip.write("zheguang.sync.format=1\n".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry("user_words.txt"))
            zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry("learned.txt"))
            zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry("dicts.tsv"))
            zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry("dicts/../evil.txt"))
            zip.write("坏\thuai\t1\n".toByteArray())
            zip.closeEntry()
        }
        val contents = SyncBundle.read(ByteArrayInputStream(out.toByteArray()))
        assertTrue(contents.snapshot.dictionaries.isEmpty())
    }


    @Test
    fun `缺少必要文件的包直接拒绝`() {
        val out = ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("manifest.properties"))
            zip.write("zheguang.sync.format=1\n".toByteArray())
            zip.closeEntry()
        }
        assertFailsWith<SyncBundleException> {
            SyncBundle.read(ByteArrayInputStream(out.toByteArray()))
        }
    }

    @Test
    fun `空快照读写不会变成脏数据`() {
        val bytes = SyncBundle.toBytes(SyncSnapshot())
        val contents = SyncBundle.read(ByteArrayInputStream(bytes))
        assertTrue(contents.snapshot.isEmpty())
    }

    @Test
    fun `未规范化的快照打包读回与指纹一致`() {
        val uncanonical = SyncSnapshot(
            base = listOf(
                entry("输入法", "shu ru fa", 1),
                entry("電腦", "dian nao", 2),
                entry("电脑", "dian nao", 5),
                entry("晢珖", "zhe guang", 2),
            ),
            learned = listOf(entry("键盘", "jian pan", 3), entry("键盘", "jian pan", 1)),
            dictionaries = listOf(
                SyncDictionary("b", "词库B", "", "", true, listOf(entry("词二", "ci er", 4))),
                SyncDictionary("a", "词库A", "", "", true, listOf(entry("词一", "ci yi", 5), entry("詞一", "ci yi", 2))),
                SyncDictionary("a", "重复A", "", "", false, listOf(entry("忽略", "hu lve", 9))),
            ),
        )
        val canonical = uncanonical.canonical()
        assertEquals(SyncBundle.fingerprint(canonical), SyncBundle.fingerprint(uncanonical))
        val contents = SyncBundle.read(ByteArrayInputStream(SyncBundle.toBytes(uncanonical)))
        assertEquals(canonical, contents.snapshot)
    }
}
