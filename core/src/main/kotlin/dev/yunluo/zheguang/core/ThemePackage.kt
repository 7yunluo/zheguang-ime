// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** 主题文件读不出来或者不合法。 */
class ThemePackageException(message: String) : IOException(message)

/**
 * 键盘主题文件（`.77ime`）：一个 zip，里面是设置清单、用到的素材与一张预览图。
 */
object ThemePackage {

    /** 主题文件的扩展名。 */
    const val EXTENSION = "77ime"

    /** 当前写出的格式版本。 */
    const val FORMAT_VERSION = 1

    /** 整个文件解压后的大小上限。 */
    const val MAX_TOTAL_BYTES = 96L shl 20

    /** 包里的条目数上限。 */
    private const val MAX_ENTRIES = 4096

    /** 素材条目数上限。 */
    private const val MAX_ASSETS = 512

    /** 素材分类，每类对应一个存放目录。 */
    enum class AssetKind(val folder: String) {
        BACKGROUND("background"),
        KEY_STICKER("key_stickers"),
        FONT("fonts"),
        EFFECT_STICKER("effect_stickers"),
    }

    /** 主题里的一个素材文件。 */
    class Asset(val kind: AssetKind, val name: String, val bytes: ByteArray)

    /**
     * 主题文件的全部内容。
     *
     * @param settings 设置键到带类型前缀的值
     * @param preview 预览图 PNG，可以没有
     */
    class Contents(
        val name: String,
        val settings: Map<String, String>,
        val assets: List<Asset> = emptyList(),
        val preview: ByteArray? = null,
    )

    private const val MANIFEST = "manifest.properties"
    private const val PREVIEW = "preview.png"
    private const val ASSET_ROOT = "assets/"
    private const val KEY_FORMAT = "zheguang.format"
    private const val KEY_NAME = "zheguang.name"
    private const val SETTING_PREFIX = "setting."
    private val SAFE_NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")

    /** 文件名能不能原样落盘：只许字母数字和 `._-`，挡掉路径穿越。 */
    fun isSafeName(name: String): Boolean = SAFE_NAME.matches(name) && ".." !in name

    /** 写出主题文件。 */
    fun write(out: OutputStream, contents: Contents) {
        ZipOutputStream(out).use { zip ->
            val manifest = Properties()
            manifest.setProperty(KEY_FORMAT, FORMAT_VERSION.toString())
            manifest.setProperty(KEY_NAME, contents.name)
            contents.settings.toSortedMap().forEach { (key, value) -> manifest.setProperty(SETTING_PREFIX + key, value) }
            zip.putNextEntry(ZipEntry(MANIFEST))
            val writer = OutputStreamWriter(zip, Charsets.UTF_8)
            manifest.store(writer, null)
            writer.flush()
            zip.closeEntry()
            contents.preview?.let { bytes ->
                zip.putNextEntry(ZipEntry(PREVIEW))
                zip.write(bytes)
                zip.closeEntry()
            }
            contents.assets
                .filter { isSafeName(it.name) }
                .distinctBy { it.kind to it.name }
                .forEach { asset ->
                    zip.putNextEntry(ZipEntry(ASSET_ROOT + asset.kind.folder + "/" + asset.name))
                    zip.write(asset.bytes)
                    zip.closeEntry()
                }
        }
    }

    /**
     * 读主题文件。
     *
     * @param includeAssets false 时只读清单与预览图，列预设时用
     */
    fun read(input: InputStream, includeAssets: Boolean = true): Contents {
        var manifest: Properties? = null
        var preview: ByteArray? = null
        val assets = ArrayList<Asset>()
        var total = 0L
        var entries = 0
        try {
            ZipInputStream(input).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entries++
                    if (entries > MAX_ENTRIES) throw ThemePackageException("主题文件里条目太多")
                    if (entry.isDirectory) continue
                    val path = entry.name
                    when {
                        path == MANIFEST -> {
                            val bytes = readLimited(zip, MAX_TOTAL_BYTES - total)
                            total += bytes.size
                            manifest = Properties().apply {
                                load(InputStreamReader(bytes.inputStream(), Charsets.UTF_8))
                            }
                        }

                        path == PREVIEW -> {
                            val bytes = readLimited(zip, MAX_TOTAL_BYTES - total)
                            total += bytes.size
                            preview = bytes
                        }

                        includeAssets && path.startsWith(ASSET_ROOT) -> {
                            val parts = path.removePrefix(ASSET_ROOT).split("/")
                            val kind = AssetKind.entries.firstOrNull { it.folder == parts.firstOrNull() }
                            val name = parts.getOrNull(1)
                            if (parts.size != 2 || kind == null || name == null || !isSafeName(name)) continue
                            if (assets.size >= MAX_ASSETS) throw ThemePackageException("主题文件里素材太多")
                            val bytes = readLimited(zip, MAX_TOTAL_BYTES - total)
                            total += bytes.size
                            assets += Asset(kind, name, bytes)
                        }
                    }
                    if (!includeAssets && manifest != null && preview != null) break
                }
            }
        } catch (e: ThemePackageException) {
            throw e
        } catch (e: Exception) {
            throw ThemePackageException("不是有效的主题文件")
        }
        val properties = manifest ?: throw ThemePackageException("不是有效的主题文件")
        val format = properties.getProperty(KEY_FORMAT)?.toIntOrNull()
            ?: throw ThemePackageException("不是有效的主题文件")
        if (format > FORMAT_VERSION) throw ThemePackageException("这个主题文件来自更新的版本")
        val settings = properties.stringPropertyNames()
            .filter { it.startsWith(SETTING_PREFIX) }
            .associate { it.removePrefix(SETTING_PREFIX) to properties.getProperty(it) }
        return Contents(
            name = properties.getProperty(KEY_NAME).orEmpty().ifBlank { "未命名主题" },
            settings = settings,
            assets = assets,
            preview = preview,
        )
    }

    /** 读当前条目，超过剩余额度就当文件不合法。 */
    private fun readLimited(input: InputStream, limit: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var read = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            read += count
            if (read > limit) throw ThemePackageException("主题文件太大了")
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }
}
