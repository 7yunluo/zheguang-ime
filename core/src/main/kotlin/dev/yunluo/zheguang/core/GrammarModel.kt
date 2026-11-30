// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/** 中文语法模型选项。 */
enum class GrammarModelId(val code: String) {
    /** 随包内置白霜墨奇模型（zh-moqi.gram，7 MB）。 */
    BUILTIN("builtin"),

    /** 可选下载的万象 LTS 简体语法大模型（wanxiang-lts-zh-hans.gram，约 373 MB）。 */
    WANXIANG_LTS("wanxiang_lts"),
    ;

    companion object {
        val DEFAULT: GrammarModelId = BUILTIN

        fun of(code: String?): GrammarModelId = entries.firstOrNull { it.code == code } ?: DEFAULT
    }
}

/** 写进方案 `<schema>.custom.yaml` 的语法模型参数。 */
data class GrammarPatch(
    val language: String,
    val collocationMaxLength: Int,
    val collocationMinLength: Int,
    val collocationPenalty: Int,
    val nonCollocationPenalty: Int,
    val weakCollocationPenalty: Int,
    val rearPenalty: Int,
)

/** 语法模型常量与默认参数。 */
object GrammarModels {

    /** 独立于 `files/rime/` 的持久化目录，避免 RimeAssets 升级或重置删掉用户下载的大模型。 */
    const val STORAGE_RELATIVE_DIR = "grammar/models"

    /** 随包内置语法模型名。 */
    const val BUILTIN_LANGUAGE = "zh-moqi"

    /** 万象 LTS 语法模型名与文件名。 */
    const val WANXIANG_LANGUAGE = "wanxiang-lts-zh-hans"
    const val WANXIANG_FILE_NAME = "wanxiang-lts-zh-hans.gram"

    /** 上游 LTS 会原地滚动更新，不用脆弱的硬编码哈希，改用最小体积 + 二进制头结构校验。 */
    const val WANXIANG_MIN_BYTES = 50L * 1024 * 1024
    const val WANXIANG_APPROX_BYTES = 390_786_092L
    const val WANXIANG_REQUIRED_FREE_BYTES = 450L * 1024 * 1024

    /**
     * 万象 LTS 搭配晢珖厚词库的实测参数：
     * `collocation_max_length = 5` 与 `6` 在 203 句夹具上得分完全持平，
     * 同时把每条候选边的 Darts 双数组遍历轮次减少 20%。
     */
    val WANXIANG_PATCH = GrammarPatch(
        language = WANXIANG_LANGUAGE,
        collocationMaxLength = 5,
        collocationMinLength = 2,
        collocationPenalty = -14,
        nonCollocationPenalty = -6,
        weakCollocationPenalty = -100,
        rearPenalty = -18,
    )

    fun patchOf(id: GrammarModelId): GrammarPatch? = when (id) {
        GrammarModelId.BUILTIN -> null
        GrammarModelId.WANXIANG_LTS -> WANXIANG_PATCH
    }

    fun fileNameOf(id: GrammarModelId): String? = when (id) {
        GrammarModelId.BUILTIN -> null
        GrammarModelId.WANXIANG_LTS -> WANXIANG_FILE_NAME
    }
}

/**
 * 校验 librime-octagram `.gram` 文件头（44 字节 MappedFile 元数据 + Darts 双数组边界）。
 *
 * 格式布局（小端）：
 * - `[0..31]`  format 字符串，必须以 `"Rime::Grammar/"` 开头
 * - `[32..35]` uint32 db_checksum
 * - `[36..39]` uint32 double_array_size（4 字节 Unit 个数）
 * - `[40..43]` int32  double_array 相对偏移（相对字节位置 40）
 */
object GrammarHeader {

    const val HEADER_BYTES = 44
    private const val FORMAT_PREFIX = "Rime::Grammar/"

    fun isValid(header: ByteArray, fileSize: Long): Boolean {
        if (header.size < HEADER_BYTES || fileSize < HEADER_BYTES.toLong()) return false
        var nul = 0
        while (nul < 32 && header[nul].toInt() != 0) nul++
        val format = String(header, 0, nul, Charsets.US_ASCII)
        if (!format.startsWith(FORMAT_PREFIX)) return false
        val arraySize = readUInt32LE(header, 36)
        if (arraySize <= 0L) return false
        val arrayOffset = readInt32LE(header, 40).toLong()
        val arrayStart = 40L + arrayOffset
        if (arrayStart < HEADER_BYTES.toLong() || arrayStart >= fileSize) return false
        val arrayBytes = arraySize * 4L
        if (arrayBytes <= 0L || arrayBytes > fileSize - arrayStart) return false
        return true
    }

    private fun readInt32LE(buf: ByteArray, offset: Int): Int =
        (buf[offset].toInt() and 0xFF) or
            ((buf[offset + 1].toInt() and 0xFF) shl 8) or
            ((buf[offset + 2].toInt() and 0xFF) shl 16) or
            ((buf[offset + 3].toInt() and 0xFF) shl 24)

    private fun readUInt32LE(buf: ByteArray, offset: Int): Long =
        readInt32LE(buf, offset).toLong() and 0xFFFFFFFFL
}
