// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** 只从固定版本取词库，方案配置和许可随 APK 分发。 */
enum class RimeLanguagePack(val code: String, val files: List<Dictionary>) {
    JAPANESE(
        "ja",
        listOf(
            Dictionary(
                "jaroomaji.jmdict.dict.yaml", 18121195L,
                "168050698c8e992f293928a439a98293657d75b40b2728811a2ab11edd617675",
            ),
            Dictionary(
                "jaroomaji.inflection.dict.yaml", 11842589L,
                "78f0fb15064b23247e81909618f6856b351fea9830bfa0dc6487bc088c81ebd8",
            ),
            Dictionary(
                "jaroomaji.kanjidic2.dict.yaml", 685848L,
                "6433cd8c4706f285e18e7b59b0e375e905a31f98001135ce8cb8d6a2c0afaf30",
            ),
        ),
    ),
    CANTONESE(
        "yue",
        listOf(
            Dictionary(
                "zheguang_jyutping.dict.yaml", 8006589L,
                "53b4b432d9523717498100ed36563195dd68d81196a291d0158f623ab38cace8",
            ),
            Dictionary(
                "essay-cantonese.txt", 3416812L,
                "d08836175f598219f43c2f2f9e12e12711212dbefe08d57b2eddb7a9d9f22a5d",
            ),
            Dictionary(
                "predict_yue.db", 485312L,
                "facccfdd2a7aaed1b9e0359e66b87fac40c6e0e2f933bd712442c1033f620e3d",
            ),
        ),
    );

    class Dictionary(val name: String, val size: Long, val sha256: String) {
        fun present(dir: File): Boolean = File(dir, name).let { it.isFile && it.length() == size }

        /** 先落同目录临时文件，校验通过才能替换。失败时其他完整文件可供下次续用。 */
        fun save(dir: File, stream: InputStream, progress: (Long) -> Unit) {
            dir.mkdirs()
            val temp = File.createTempFile(name, ".part", dir)
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                var count = 0L
                val buffer = ByteArray(64 * 1024)
                temp.outputStream().use { out ->
                    while (true) {
                        val length = stream.read(buffer)
                        if (length < 0) break
                        count += length
                        if (count > size) throw IOException("词库文件过大")
                        digest.update(buffer, 0, length)
                        out.write(buffer, 0, length)
                        progress(count)
                    }
                }
                if (count != size || digest.digest().toHexString() != sha256) throw IOException("词库校验失败")
                moveReplace(temp, File(dir, name))
            } finally {
                temp.delete()
            }
        }
    }

    val assetDir: String get() = "rime-$code"
    val size: Long = files.sumOf { it.size }

    fun storage(filesDir: File) = File(filesDir, "language-packs/$REVISION/$code")
    fun complete(dir: File) = files.all { it.present(dir) }

    fun available(filesDir: File): Boolean =
        complete(storage(filesDir)) || complete(File(filesDir, "rime/shared"))

    /** 旧版已解出的词库也能跨重部署复用。相同分区用硬链接，避免两份大词典。 */
    fun copyDictionaries(from: File, to: File) {
        to.mkdirs()
        for (file in files) {
            if (file.present(to)) continue
            val source = File(from, file.name)
            if (!file.present(from)) throw IOException("缺少词库 ${file.name}")
            val target = File(to, file.name)
            val temp = File(to, "${file.name}.install")
            temp.delete()
            try {
                try {
                    Files.createLink(temp.toPath(), source.toPath())
                } catch (_: IOException) {
                    source.copyTo(temp, overwrite = true)
                }
                moveReplace(temp, target)
            } finally {
                temp.delete()
            }
        }
    }

    companion object {
        const val REVISION = "897d3f9af6570557a77d70789abeb79dc71d78a9"

        fun forCode(code: String) = entries.firstOrNull { it.code == code }

        private fun moveReplace(source: File, target: File) {
            try {
                Files.move(
                    source.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (_: FileAlreadyExistsException) {
                Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }
}
