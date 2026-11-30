// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import android.os.StatFs
import dev.yunluo.zheguang.core.GrammarHeader
import dev.yunluo.zheguang.core.GrammarModelId
import dev.yunluo.zheguang.core.GrammarModels
import java.io.File
import java.util.Locale

/** 可选下载语法模型的元信息。 */
data class GrammarModelSpec(
    val id: GrammarModelId,
    val name: String,
    val description: String,
    val sizeLabel: String,
    val license: String,
    val approxBytes: Long,
    val requiredFreeBytes: Long,
    /** 全新下载的镜像顺序（优先国内直连镜像）。 */
    val urls: List<String>,
    /** 断点续传的镜像顺序（优先支持 HTTP Range 的镜像）。 */
    val rangeUrls: List<String>,
)

/** 可选下载中文语法模型目录、本地校验与存储管理。 */
object GrammarModelCatalog {

    private const val WANXIANG_CNB =
        "https://cnb.cool/amzxyz/rime-wanxiang/-/releases/download/model/wanxiang-lts-zh-hans.gram"
    private const val WANXIANG_GITHUB =
        "https://github.com/amzxyz/rime-wanxiang-data/releases/download/LTS/wanxiang-lts-zh-hans.gram"
    private const val WANXIANG_GH_PROXY = "https://gh-proxy.com/$WANXIANG_GITHUB"

    val wanxiangLts = GrammarModelSpec(
        id = GrammarModelId.WANXIANG_LTS,
        name = "万象 LTS 大模型",
        description = "6370 万条多字搭配，显著提升长句与九键整句准确率",
        sizeLabel = "约 373 MB",
        license = "CC BY 4.0 · amzxyz/rime-wanxiang-data",
        approxBytes = GrammarModels.WANXIANG_APPROX_BYTES,
        requiredFreeBytes = GrammarModels.WANXIANG_REQUIRED_FREE_BYTES,
        urls = listOf(WANXIANG_CNB, WANXIANG_GH_PROXY, WANXIANG_GITHUB),
        rangeUrls = listOf(WANXIANG_GH_PROXY, WANXIANG_GITHUB, WANXIANG_CNB),
    )

    val downloadables: List<GrammarModelSpec> = listOf(wanxiangLts)

    fun find(id: GrammarModelId): GrammarModelSpec? = downloadables.firstOrNull { it.id == id }

    /** 独立于 `files/rime/` 的持久化目录，避免词库升级或 RimeAssets 重置误删已下载大模型。 */
    fun rootDir(context: Context): File = File(context.filesDir, GrammarModels.STORAGE_RELATIVE_DIR)

    fun modelFile(context: Context, id: GrammarModelId): File? {
        val fileName = GrammarModels.fileNameOf(id) ?: return null
        return File(rootDir(context), fileName)
    }

    fun partFile(context: Context, id: GrammarModelId): File? {
        val fileName = GrammarModels.fileNameOf(id) ?: return null
        return File(rootDir(context), "$fileName.part")
    }

    /** 校验 `.gram` 文件头与双数组尺寸边界（兼容上游 LTS 原地滚动更新，且拦截错误页与截断文件）。 */
    fun isValidFile(file: File): Boolean {
        if (!file.isFile) return false
        val size = file.length()
        if (size < GrammarModels.WANXIANG_MIN_BYTES) return false
        val header = ByteArray(GrammarHeader.HEADER_BYTES)
        val read = runCatching {
            file.inputStream().use { input ->
                var offset = 0
                while (offset < header.size) {
                    val n = input.read(header, offset, header.size - offset)
                    if (n <= 0) break
                    offset += n
                }
                offset
            }
        }.getOrDefault(0)
        return read == header.size && GrammarHeader.isValid(header, size)
    }

    /** 返回已下载且校验通过的模型文件，不可用时返回 null。 */
    fun installedFile(context: Context, id: GrammarModelId): File? {
        val file = modelFile(context, id) ?: return null
        return file.takeIf { isValidFile(it) }
    }

    fun isInstalled(context: Context, id: GrammarModelId): Boolean =
        id == GrammarModelId.BUILTIN || installedFile(context, id) != null

    fun installedBytes(context: Context, id: GrammarModelId): Long =
        installedFile(context, id)?.length() ?: 0L

    fun partialBytes(context: Context, id: GrammarModelId): Long =
        partFile(context, id)?.takeIf { it.isFile }?.length() ?: 0L

    /** 当前应用私有存储所在分区的可用空间（字节）。 */
    fun availableStorageBytes(context: Context): Long = runCatching {
        StatFs(context.filesDir.absolutePath).availableBytes
    }.getOrDefault(Long.MAX_VALUE)

    /** 删除已下载的模型及断点续传残留。 */
    fun delete(context: Context, id: GrammarModelId) {
        modelFile(context, id)?.delete()
        partFile(context, id)?.delete()
    }

    fun formatSizeMb(bytes: Long): String {
        if (bytes <= 0L) return "0 MB"
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 100.0) {
            String.format(Locale.US, "%.0f MB", mb)
        } else {
            String.format(Locale.US, "%.1f MB", mb)
        }
    }
}
