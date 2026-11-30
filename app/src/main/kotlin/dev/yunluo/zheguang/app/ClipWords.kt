// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.icu.text.BreakIterator
import java.util.Locale

/**
 * 剪贴板文字拆出的一段。
 *
 * @param text 这一段的文字
 * @param gap 原文这一段前面有空白
 */
data class ClipPiece(val text: String, val gap: Boolean)

/** 拆分选词用的分词与拼回。 */
internal object ClipWords {

    /** 把整段文字按词切开，空白不单独成段，只记在下一段前面。 */
    fun split(text: String, maxPieces: Int = MAX_PIECES): List<ClipPiece> {
        val pieces = segments(text)
        return if (pieces.size <= maxPieces) pieces else merge(pieces, maxPieces)
    }

    /** 把选中的段按原文顺序拼成一段文字，原文有空白的地方补一个空格。 */
    fun join(pieces: List<ClipPiece>, picked: Collection<Int>): String = buildString {
        picked.sorted().forEach { index ->
            val piece = pieces.getOrNull(index) ?: return@forEach
            if (piece.gap && isNotEmpty()) append(' ')
            append(piece.text)
        }
    }

    private fun segments(text: String): List<ClipPiece> {
        val iterator = BreakIterator.getWordInstance(Locale.getDefault())
        iterator.setText(text)
        val pieces = ArrayList<ClipPiece>()
        var gap = false
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            val piece = text.substring(start, end)
            if (piece.isBlank()) {
                gap = true
            } else {
                pieces += ClipPiece(piece, gap && pieces.isNotEmpty())
                gap = false
            }
            start = end
            end = iterator.next()
        }
        return pieces
    }

    /** 段数太多时按份数合并相邻段，文字一个不丢。 */
    private fun merge(pieces: List<ClipPiece>, maxPieces: Int): List<ClipPiece> {
        val size = (pieces.size + maxPieces - 1) / maxPieces
        return pieces.chunked(size).map { chunk ->
            val text = buildString {
                chunk.forEachIndexed { index, piece ->
                    if (index > 0 && piece.gap) append(' ')
                    append(piece.text)
                }
            }
            ClipPiece(text, chunk.first().gap)
        }
    }

    /** 一次最多铺出多少个词格。 */
    const val MAX_PIECES = 240
}
