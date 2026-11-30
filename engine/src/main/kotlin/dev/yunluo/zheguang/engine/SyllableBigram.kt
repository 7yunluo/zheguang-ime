// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.Syllables


/**
 * 音节转移打分：给一串音节按语料统计的 bigram 打分。
 *
 * 资源 `syllable_bigram.bin` 由 `dict/build_syllable_bigram.py` 从 LCCC 语料生成：
 * 422×422（420 个音节 + 句首 + 句尾），每格是 ln(次数+1) 的定点值。
 */
object SyllableBigram {

    private const val RESOURCE = "/syllable_bigram.bin"
    private const val MAGIC = "SGBG"

    private val data: ByteArray? = SyllableBigram::class.java.getResourceAsStream(RESOURCE)?.use { it.readBytes() }

    private val size: Int
    private val scale: Int
    private val index: Map<String, Int>
    private val start: Int
    private val end: Int

    init {
        val bytes = data
        val fileSize = if (bytes != null && bytes.size >= 8 && String(bytes, 0, 4, Charsets.US_ASCII) == MAGIC) {
            (bytes[4].toInt() and 0xff) or ((bytes[5].toInt() and 0xff) shl 8)
        } else {
            0
        }
        val syllables = Syllables.ALL
        if (fileSize != syllables.size + 2) {
            // 音节表与资源版本对不上时整块停用，避免读到别的音节的格子
            size = 0
            scale = 1
            index = emptyMap()
            start = 0
            end = 0
        } else {
            size = fileSize
            scale = (bytes!![6].toInt() and 0xff) or ((bytes[7].toInt() and 0xff) shl 8)
            index = syllables.withIndex().associate { (number, syllable) -> syllable to number }
            start = syllables.size
            end = syllables.size + 1
        }
    }

    /** 资源是否加载成功；失败时所有打分是 0。 */
    val available: Boolean get() = size > 0

    /** 一个音节接在 [previous] 后面的分数；[previous] 为空表示句首。 */
    fun transition(previous: String?, next: String): Double {
        if (size == 0) return 0.0
        val from = previous?.let { index[it] } ?: start
        val to = index[next] ?: return 0.0
        if (from >= size || to >= size) return 0.0
        return cell(from, to)
    }

    /** 整串音节的分数，含句首与句尾。 */
    fun score(syllables: List<String>): Double {
        if (size == 0 || syllables.isEmpty()) return 0.0
        var total = 0.0
        var previous = start
        for (syllable in syllables) {
            val current = index[syllable] ?: continue
            total += cell(previous, current)
            previous = current
        }
        total += cell(previous, end)
        return total
    }

    private fun cell(row: Int, column: Int): Double =
        (data!![8 + row * size + column].toInt() and 0xff) / scale.toDouble()
}
