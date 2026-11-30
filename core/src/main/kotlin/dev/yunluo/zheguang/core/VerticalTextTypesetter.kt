// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.math.max
import kotlin.math.min

/**
 * 识屏翻译竖排排版引擎（纯 JVM）：
 * 面向日漫/港漫竖排气泡，按「列内从上到下、列间从右到左」排布译文。
 */
object VerticalTextTypesetter {

    enum class TokenKind {
        UPRIGHT,
        CORNER_PUNCT,
        ROTATE_90,
        TATE_CHU_YOKO,
        SIDEWAYS_RUN,
        SPACE,
        LINE_BREAK,
    }

    data class VerticalToken(
        val text: String,
        val kind: TokenKind,
    )

    data class PositionedGlyph(
        val token: VerticalToken,
        val yTopPx: Float,
        val advancePx: Float,
    )

    data class VerticalColumnPlan(
        val offsetFromRightPx: Float,
        val heightPx: Float,
        val glyphs: List<PositionedGlyph>,
    )

    data class VerticalLayoutPlan(
        val textSizePx: Float,
        val colWidthPx: Float,
        val colStepPx: Float,
        val totalWidthPx: Float,
        val totalHeightPx: Float,
        val columns: List<VerticalColumnPlan>,
    )

    data class VerticalPlacement(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) {
        val width: Float get() = (right - left).coerceAtLeast(0f)
        val height: Float get() = (bottom - top).coerceAtLeast(0f)
    }

    /** 仅当原文字块为竖排、且译文以中日韩文字为主（而非大段拉丁字母）时采用竖排渲染。 */
    fun shouldRenderVertical(text: String, isVerticalBlock: Boolean): Boolean {
        if (!isVerticalBlock) return false
        val counts = ScreenTranslateFilter.countScripts(text)
        val cjk = counts.han + counts.kana
        if (cjk == 0) return false
        return !(counts.latin > cjk && counts.latin >= 4)
    }

    internal fun tokenize(rawText: String): List<VerticalToken> {
        val text = rawText.trim()
        if (text.isEmpty()) return emptyList()

        val tokens = ArrayList<VerticalToken>(text.length)
        var i = 0
        var prevWasSpace = false

        fun isAsciiTokenChar(cp: Int): Boolean =
            cp in 'A'.code..'Z'.code ||
                cp in 'a'.code..'z'.code ||
                cp in '0'.code..'9'.code ||
                cp == '/'.code ||
                cp == '-'.code ||
                cp == '_'.code ||
                cp == '%'.code

        fun hasAdjacentCjk(posAfter: Int): Boolean {
            if (tokens.isNotEmpty()) {
                val k = tokens.last().kind
                if (k == TokenKind.UPRIGHT || k == TokenKind.ROTATE_90 || k == TokenKind.CORNER_PUNCT) return true
            }
            if (posAfter < text.length) {
                val nextCp = Character.codePointAt(text, posAfter)
                if (!isAsciiTokenChar(nextCp) && !Character.isWhitespace(nextCp)) return true
            }
            return false
        }

        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            val charLen = Character.charCount(cp)

            if (cp == '\r'.code) {
                i += charLen
                continue
            }
            if (cp == '\n'.code) {
                if (tokens.isNotEmpty() && tokens.last().kind != TokenKind.LINE_BREAK) {
                    tokens += VerticalToken("\n", TokenKind.LINE_BREAK)
                }
                prevWasSpace = false
                i += charLen
                continue
            }
            if (Character.isWhitespace(cp)) {
                if (!prevWasSpace && tokens.isNotEmpty() && tokens.last().kind != TokenKind.LINE_BREAK) {
                    tokens += VerticalToken(" ", TokenKind.SPACE)
                    prevWasSpace = true
                }
                i += charLen
                continue
            }
            prevWasSpace = false

            // 省略号（如 "..." 或 "……"）：三个点转为 "…" 旋转 90°
            if (cp == '.'.code && i + 2 < text.length && text[i + 1] == '.' && text[i + 2] == '.') {
                tokens += VerticalToken("…", TokenKind.ROTATE_90)
                i += 3
                continue
            }

            // 双标点纵中横（如 "！？" / "？！" / "!!" / "??" / "!?"）
            if (isExclaimOrQuestion(cp) && i + charLen < text.length) {
                val nextCp = Character.codePointAt(text, i + charLen)
                if (isExclaimOrQuestion(nextCp)) {
                    val pair = normalizedPairPunct(cp, nextCp)
                    tokens += VerticalToken(pair, TokenKind.TATE_CHU_YOKO)
                    i += charLen + Character.charCount(nextCp)
                    continue
                }
            }

            // ASCII 连续数字/英文词段（如 "10", "3.14", "API", "CT/51"）
            if (isAsciiWordStart(cp)) {
                var end = i + charLen
                var segmentLen = 1
                while (end < text.length) {
                    val ncp = Character.codePointAt(text, end)
                    val nlen = Character.charCount(ncp)
                    val allowDot = ncp == '.'.code &&
                        end + nlen < text.length &&
                        Character.codePointAt(text, end + nlen) in '0'.code..'9'.code
                    if (isAsciiTokenChar(ncp) || allowDot) {
                        end += nlen
                        segmentLen++
                        // 超长编号遇到分隔符断开，避免单列溢高
                        if (segmentLen >= 6 && (ncp == '/'.code || ncp == '-'.code)) break
                    } else {
                        break
                    }
                }
                val run = text.substring(i, end)
                when {
                    run.length == 1 ->
                        tokens += VerticalToken(run, TokenKind.UPRIGHT)
                    run.length == 2 && run.all { it in '0'..'9' } ->
                        tokens += VerticalToken(run, TokenKind.TATE_CHU_YOKO)
                    else ->
                        tokens += VerticalToken(run, TokenKind.SIDEWAYS_RUN)
                }
                i = end
                continue
            }

            val chStr = text.substring(i, i + charLen)
            val kind = when {
                isCornerPunct(cp) -> TokenKind.CORNER_PUNCT
                (cp == ','.code || cp == '.'.code) && hasAdjacentCjk(i + charLen) -> TokenKind.CORNER_PUNCT
                isRotate90Punct(cp) -> TokenKind.ROTATE_90
                else -> TokenKind.UPRIGHT
            }
            val emittedText = when {
                cp == '!'.code -> "！"
                cp == '?'.code -> "？"
                cp == ','.code && kind == TokenKind.CORNER_PUNCT -> "，"
                cp == '.'.code && kind == TokenKind.CORNER_PUNCT -> "。"
                else -> chStr
            }
            tokens += VerticalToken(emittedText, kind)
            i += charLen
        }

        while (tokens.isNotEmpty() && tokens.last().kind == TokenKind.SPACE) {
            tokens.removeAt(tokens.lastIndex)
        }
        return tokens
    }

    private fun isAsciiWordStart(cp: Int): Boolean =
        cp in 'A'.code..'Z'.code || cp in 'a'.code..'z'.code || cp in '0'.code..'9'.code

    private fun isExclaimOrQuestion(cp: Int): Boolean =
        cp == '！'.code || cp == '？'.code || cp == '!'.code || cp == '?'.code

    private fun normalizedPairPunct(cp1: Int, cp2: Int): String {
        fun norm(cp: Int): Char = when (cp) {
            '！'.code, '!'.code -> '!'
            else -> '?'
        }
        return "${norm(cp1)}${norm(cp2)}"
    }

    private fun isCornerPunct(cp: Int): Boolean =
        cp == '，'.code || cp == '、'.code || cp == '。'.code

    private fun isRotate90Punct(cp: Int): Boolean = when (cp) {
        '—'.code, '―'.code, '–'.code, '-'.code,
        '~'.code, '～'.code, '〜'.code,
        '…'.code, '‥'.code,
        'ー'.code, 'ｰ'.code,
        '（'.code, '）'.code, '('.code, ')'.code,
        '「'.code, '」'.code, '『'.code, '』'.code,
        '【'.code, '】'.code, '〈'.code, '〉'.code,
        '《'.code, '》'.code, '〔'.code, '〕'.code,
        '〖'.code, '〗'.code, '［'.code, '］'.code,
        '['.code, ']'.code, '｛'.code, '｝'.code, '{'.code, '}'.code,
        '：'.code, ':'.code, '；'.code, ';'.code -> true
        else -> false
    }

    private fun isLineStartForbidden(token: VerticalToken): Boolean = when (token.kind) {
        TokenKind.CORNER_PUNCT -> true
        TokenKind.TATE_CHU_YOKO -> token.text.all { it == '!' || it == '?' }
        TokenKind.UPRIGHT -> token.text == "！" || token.text == "？"
        TokenKind.ROTATE_90 -> token.text in CLOSE_OR_CONTINUATION_ROTATED
        else -> false
    }

    private val CLOSE_OR_CONTINUATION_ROTATED = setOf(
        "）", ")", "」", "』", "】", "〉", "》", "〕", "〗", "］", "]", "｝", "}",
        "：", ":", "；", ";", "ー", "ｰ", "…", "‥",
    )

    /**
     * 从 `targetSizePx` 起逐步尝试缩放字号，直到全部竖列能放进 `maxWidthPx x maxHeightPx`
     * （或在达到 `minSizePx` 时保留最小可读字号）。
     */
    fun layout(
        text: String,
        targetSizePx: Float,
        minSizePx: Float,
        maxWidthPx: Float,
        maxHeightPx: Float,
        measureRunWidth: (String, Float) -> Float,
    ): VerticalLayoutPlan {
        val tokens = tokenize(text)
        val availW = max(12f, maxWidthPx)
        val availH = max(16f, maxHeightPx)
        val floor = max(4f, minSizePx)
        val startSize = max(floor, targetSizePx)
        val softFloor = max(floor, startSize * 0.72f)

        var size = startSize
        var plan = buildPlanForSize(tokens, size, availH, measureRunWidth)

        fun fits(p: VerticalLayoutPlan): Boolean =
            p.totalWidthPx <= availW + 1f && p.totalHeightPx <= availH + 1f

        while (size > softFloor + 0.3f && !fits(plan)) {
            size = (size * 0.90f).coerceAtLeast(softFloor)
            plan = buildPlanForSize(tokens, size, availH, measureRunWidth)
        }
        while (size > floor + 0.3f && !fits(plan)) {
            size = (size * 0.90f).coerceAtLeast(floor)
            plan = buildPlanForSize(tokens, size, availH, measureRunWidth)
        }
        return plan
    }

    private fun buildPlanForSize(
        tokens: List<VerticalToken>,
        sizePx: Float,
        availH: Float,
        measureRunWidth: (String, Float) -> Float,
    ): VerticalLayoutPlan {
        val colWidth = sizePx * 1.12f
        val colGap = max(1f, sizePx * 0.16f)
        val colStep = colWidth + colGap

        if (tokens.isEmpty()) {
            return VerticalLayoutPlan(
                textSizePx = sizePx,
                colWidthPx = colWidth,
                colStepPx = colStep,
                totalWidthPx = colWidth,
                totalHeightPx = sizePx,
                columns = emptyList(),
            )
        }

        fun advanceOf(tok: VerticalToken): Float = when (tok.kind) {
            TokenKind.UPRIGHT -> sizePx * 1.04f
            TokenKind.CORNER_PUNCT -> sizePx * 0.72f
            TokenKind.TATE_CHU_YOKO -> sizePx * 1.04f
            TokenKind.ROTATE_90 -> {
                val measured = measureRunWidth(tok.text, sizePx)
                max(sizePx * 0.86f, measured + sizePx * 0.10f)
            }
            TokenKind.SIDEWAYS_RUN -> measureRunWidth(tok.text, sizePx) + sizePx * 0.14f
            TokenKind.SPACE -> sizePx * 0.42f
            TokenKind.LINE_BREAK -> 0f
        }

        val cols = ArrayList<MutableList<PositionedGlyph>>()
        var curCol = ArrayList<PositionedGlyph>()
        var y = 0f

        fun flushCol() {
            if (curCol.isNotEmpty()) {
                cols += curCol
                curCol = ArrayList()
            }
            y = 0f
        }

        for (tok in tokens) {
            if (tok.kind == TokenKind.LINE_BREAK) {
                if (curCol.isNotEmpty()) flushCol()
                continue
            }
            if (tok.kind == TokenKind.SPACE && curCol.isEmpty()) {
                continue
            }
            val adv = advanceOf(tok)
            // 列满换行；避头标点优先在末字后轻微压进列尾，避免单独落到下一列开头
            val hangAllowance = if (isLineStartForbidden(tok)) sizePx * 0.35f else 0f
            if (curCol.isNotEmpty() && y + adv > availH + hangAllowance) {
                flushCol()
                if (tok.kind == TokenKind.SPACE) continue
            }
            curCol += PositionedGlyph(tok, y, adv)
            y += adv
        }
        if (curCol.isNotEmpty()) cols += curCol

        var maxColH = 0f
        val builtCols = ArrayList<VerticalColumnPlan>(cols.size)
        for (cIdx in cols.indices) {
            val glyphs = cols[cIdx]
            val colH = glyphs.lastOrNull()?.let { it.yTopPx + it.advancePx } ?: 0f
            maxColH = max(maxColH, colH)
            builtCols += VerticalColumnPlan(
                offsetFromRightPx = cIdx * colStep,
                heightPx = colH,
                glyphs = glyphs,
            )
        }
        val totalW = if (builtCols.isEmpty()) colWidth else (builtCols.size - 1) * colStep + colWidth
        return VerticalLayoutPlan(
            textSizePx = sizePx,
            colWidthPx = colWidth,
            colStepPx = colStep,
            totalWidthPx = totalW,
            totalHeightPx = max(sizePx, maxColH),
            columns = builtCols,
        )
    }

    /**
     * 把竖排块（优先居中在原气泡区域 `origRect` 内）安置进无碰撞槽位 `slotRect`。
     */
    fun placeInSlot(
        plan: VerticalLayoutPlan,
        origRect: OcrSlotRect,
        slotRect: OcrSlotRect,
    ): VerticalPlacement {
        val w = plan.totalWidthPx
        val h = plan.totalHeightPx
        val maxLeft = (slotRect.right - w).coerceAtLeast(slotRect.left)
        val left = (origRect.centerX - w * 0.5f).coerceIn(slotRect.left, maxLeft)
        val right = min(slotRect.right, left + w).coerceAtLeast(left + w)

        val maxTop = (slotRect.bottom - h).coerceAtLeast(slotRect.top)
        val top = (origRect.centerY - h * 0.5f).coerceIn(slotRect.top, maxTop)
        val bottom = min(slotRect.bottom, top + h).coerceAtLeast(top + h)
        return VerticalPlacement(left = left, top = top, right = right, bottom = bottom)
    }
}
