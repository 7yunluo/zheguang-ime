// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThemePackageTest {

    private fun pack(contents: ThemePackage.Contents): ByteArray =
        ByteArrayOutputStream().also { ThemePackage.write(it, contents) }.toByteArray()

    /** 一个只带清单与一堆空素材条目的包。 */
    private fun packWithEntries(prefix: String, count: Int, name: (Int) -> String): ByteArray =
        ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("manifest.properties"))
                zip.write("zheguang.format=1\nzheguang.name=x\n".toByteArray())
                zip.closeEntry()
                for (index in 0 until count) {
                    zip.putNextEntry(ZipEntry(prefix + name(index)))
                    zip.closeEntry()
                }
            }
        }.toByteArray()

    @Test
    fun `设置、素材与预览图能原样读回来`() {
        val source = ThemePackage.Contents(
            name = "粉色泡泡",
            settings = mapOf(
                "key_corner_radius" to "f:14.0",
                "key_appearances" to "s:SHIFT|fff44336|1.0|2.5\nSPACE|0|1.0|1.0",
                "effects_enabled" to "b:true",
            ),
            assets = listOf(
                ThemePackage.Asset(ThemePackage.AssetKind.BACKGROUND, "background_1.jpg", byteArrayOf(1, 2, 3)),
                ThemePackage.Asset(ThemePackage.AssetKind.FONT, "font_2.ttf", byteArrayOf(9)),
            ),
            preview = byteArrayOf(7, 7),
        )
        val read = ThemePackage.read(ByteArrayInputStream(pack(source)))
        assertEquals("粉色泡泡", read.name)
        assertEquals(source.settings, read.settings)
        assertEquals(2, read.assets.size)
        assertContentEquals(byteArrayOf(1, 2, 3), read.assets.first { it.kind == ThemePackage.AssetKind.BACKGROUND }.bytes)
        assertContentEquals(byteArrayOf(7, 7), read.preview)
    }

    @Test
    fun `只读清单时不带素材`() {
        val source = ThemePackage.Contents(
            name = "a",
            settings = emptyMap(),
            assets = listOf(ThemePackage.Asset(ThemePackage.AssetKind.KEY_STICKER, "key_1.png", byteArrayOf(1))),
        )
        val read = ThemePackage.read(ByteArrayInputStream(pack(source)), includeAssets = false)
        assertTrue(read.assets.isEmpty())
        assertNull(read.preview)
    }

    @Test
    fun `路径穿越的素材被跳过`() {
        val bytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("manifest.properties"))
                zip.write("zheguang.format=1\nzheguang.name=x\n".toByteArray())
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("assets/fonts/../../evil.so"))
                zip.write(byteArrayOf(1))
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("assets/unknown/a.png"))
                zip.write(byteArrayOf(1))
                zip.closeEntry()
            }
        }.toByteArray()
        assertTrue(ThemePackage.read(ByteArrayInputStream(bytes)).assets.isEmpty())
        assertTrue(!ThemePackage.isSafeName("../a"))
        assertTrue(!ThemePackage.isSafeName("a/b"))
        assertTrue(ThemePackage.isSafeName("key_1794322903288.jpg"))
    }

    @Test
    fun `条目太多时报错`() {
        val bytes = packWithEntries("assets/junk/", 4_100) { index -> index.toString() }
        val error = assertFailsWith<ThemePackageException> { ThemePackage.read(ByteArrayInputStream(bytes)) }
        assertEquals("主题文件里条目太多", error.message)
    }

    @Test
    fun `素材太多时报错`() {
        val bytes = packWithEntries("assets/fonts/", 600) { index -> "font_$index.ttf" }
        val error = assertFailsWith<ThemePackageException> { ThemePackage.read(ByteArrayInputStream(bytes)) }
        assertEquals("主题文件里素材太多", error.message)
    }

    @Test
    fun `不是主题文件或者版本更新时报错`() {        assertFailsWith<ThemePackageException> {
            ThemePackage.read(ByteArrayInputStream("hello".toByteArray()))
        }
        val newer = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("manifest.properties"))
                zip.write("zheguang.format=99\n".toByteArray())
                zip.closeEntry()
            }
        }.toByteArray()
        val error = assertFailsWith<ThemePackageException> { ThemePackage.read(ByteArrayInputStream(newer)) }
        assertEquals("这个主题文件来自更新的版本", error.message)
    }
}
