// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.imeview

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ReplacementSpan
import dev.yunluo.zheguang.core.KeyIcon
import dev.yunluo.zheguang.core.StrokeKeys
import kotlin.math.roundToInt

/**
 * 笔画键盘五画统一矢量绘制器（横 一 / 竖 丨 / 撇 丿 / 点 丶 / 折 ㇜）。
 *
 * 采用统一 24×24 光学归一化坐标系与圆润等粗笔触绘制：
 * - 彻底解决不同系统字体 / 用户导入 TTF 字体下 `丶` 过小、`㇜` 缺字出豆腐块（□）等问题；
 * - 5 号键折笔严格绘制标准手机笔画输入法的撇折 `㇜`（起笔偏中上斜向左下撇出、左下角锐折水平向右）；
 * - 键帽（[KeyboardView]）、按键弹出气泡、预编辑胶囊（[StrokeGlyphSpan]）与外接候选条共用同一套几何，视觉 100% 一致。
 */
object StrokeGlyphRenderer {

    private const val VIEWBOX = 24f
    private const val BASE_STROKE_WIDTH = 2.45f

    /** 复用画笔，UI 线程单线程调用。 */
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    /** 五画预构建路径（24×24 坐标系，光学重心严格对齐 `(12, 12)`）。 */
    private val pathH: Path = Path().apply {
        // 横（一）：水平等长居中
        moveTo(3.5f, 12.0f)
        lineTo(20.5f, 12.0f)
    }

    private val pathS: Path = Path().apply {
        // 竖（丨）：垂直等长居中
        moveTo(12.0f, 3.5f)
        lineTo(12.0f, 20.5f)
    }

    private val pathP: Path = Path().apply {
        // 撇（丿）：右上向左下流畅弧撇
        moveTo(16.2f, 4.0f)
        quadTo(14.6f, 13.6f, 7.2f, 20.0f)
    }

    private val pathN: Path = Path().apply {
        // 点（丶）：饱满清晰的右下斜顿点，绝不缩成微粒
        moveTo(8.8f, 7.0f)
        quadTo(12.2f, 10.6f, 15.6f, 16.8f)
    }

    private val pathZ: Path = Path().apply {
        // 折（㇜ / ㄥ）：自偏中上起笔轻弧向左下撇出，至左下角锐折水平向右，视觉重心严格对齐 (12, 12)
        moveTo(12.5f, 4.8f)
        quadTo(9.6f, 12.4f, 5.7f, 19.0f)
        lineTo(18.3f, 18.8f)
    }

    private val glyphProbePaint = Paint()

    /** 是否属于可矢量绘制的五笔画显示字符（不含康熙部首 U+2F04、U+31D5 与「乙」）。 */
    fun isStrokeSymbol(ch: Char): Boolean = when (ch) {
        '一', '丨', '丿', '丶', StrokeKeys.DEFAULT_HZ_CHAR, StrokeKeys.FALLBACK_HZ_CHAR -> true
        else -> false
    }

    /** 将 [KeyIcon] 映射到对应的五笔画编码字符；不是五笔画图标时返回 null。 */
    fun codeOfIcon(icon: KeyIcon?): Char? = when (icon) {
        KeyIcon.STROKE_H -> 'h'
        KeyIcon.STROKE_S -> 's'
        KeyIcon.STROKE_P -> 'p'
        KeyIcon.STROKE_N -> 'n'
        KeyIcon.STROKE_Z -> 'z'
        else -> null
    }

    /** 将笔画显示字符或编码字符归一到 `h/s/p/n/z`；无法识别返回 null。 */
    fun normalizeCode(strokeOrCode: Char): Char? = when (strokeOrCode) {
        'h', 'H', '一' -> 'h'
        's', 'S', '丨' -> 's'
        'p', 'P', '丿' -> 'p'
        'n', 'N', '丶' -> 'n'
        'z', 'Z', StrokeKeys.DEFAULT_HZ_CHAR, StrokeKeys.FALLBACK_HZ_CHAR -> 'z'
        else -> null
    }

    /** 按 [KeyIcon] 绘制五笔画矢量图形；不是笔画图标时返回 false。 */
    fun drawIcon(
        canvas: Canvas,
        icon: KeyIcon?,
        cx: Float,
        cy: Float,
        sizePx: Float,
        color: Int,
        strokeScale: Float = 1f,
    ): Boolean {
        val code = codeOfIcon(icon) ?: return false
        return drawStroke(canvas, code, cx, cy, sizePx, color, strokeScale)
    }

    /**
     * 在以 `(cx, cy)` 为中心、边长 [sizePx] 的正方形框内绘制指定笔画矢量。
     *
     * @param strokeOrCode 笔画编码（`h/s/p/n/z`）或标准笔画符号（`一/丨/丿/丶/㇜/ㄥ`）
     * @param strokeScale 描边粗细微调系数（默认 1f）
     */
    fun drawStroke(
        canvas: Canvas,
        strokeOrCode: Char,
        cx: Float,
        cy: Float,
        sizePx: Float,
        color: Int,
        strokeScale: Float = 1f,
    ): Boolean {
        if (sizePx <= 0f) return false
        val path = when (normalizeCode(strokeOrCode)) {
            'h' -> pathH
            's' -> pathS
            'p' -> pathP
            'n' -> pathN
            'z' -> pathZ
            else -> return false
        }
        val scale = sizePx / VIEWBOX
        strokePaint.color = color
        strokePaint.strokeWidth = BASE_STROKE_WIDTH * strokeScale.coerceIn(0.6f, 1.6f)
        canvas.save()
        canvas.translate(cx - sizePx / 2f, cy - sizePx / 2f)
        canvas.scale(scale, scale)
        canvas.drawPath(path, strokePaint)
        canvas.restore()
        return true
    }

    /**
     * 探测当前字体链路是否能稳定渲染标准折笔 `㇜`（U+31DC）；
     * 支持时返回 `㇜`，缺失时自动降级为视觉一致的 `ㄥ`（U+3125），绝不返回 U+2F04 / 「乙」 / U+31D5 / U+200CB。
     */
    fun resolveHzChar(paint: Paint = glyphProbePaint): Char {
        val supported = runCatching {
            paint.hasGlyph(StrokeKeys.DEFAULT_HZ_CHAR.toString())
        }.getOrDefault(true)
        return if (supported) StrokeKeys.DEFAULT_HZ_CHAR else StrokeKeys.FALLBACK_HZ_CHAR
    }

    /**
     * 将笔画编码转为可安全交给宿主 App 输入框的纯 Unicode 文本（经 `hasGlyph` 兜底，0 豆腐块）。
     */
    fun safeHostText(codes: CharSequence, paint: Paint = glyphProbePaint): String =
        StrokeKeys.display(codes, resolveHzChar(paint))

    /**
     * 将笔画预编辑文本中的五笔画符号包装为 [StrokeGlyphSpan]：
     * - 笔画符号（一/丨/丿/丶/㇜/ㄥ）走统一矢量 Path 绘制，无视自选字体缺字、100% 与键帽一致；
     * - 已选定汉字与分隔符保持正常字体渲染；
     * - 返回值的 `toString()` 仍为原始标准 Unicode 串。
     */
    fun formatPreedit(text: CharSequence): CharSequence {
        if (text.isEmpty()) return text
        var hasStroke = false
        for (index in text.indices) {
            if (isStrokeSymbol(text[index])) {
                hasStroke = true
                break
            }
        }
        if (!hasStroke) return text
        val spannable = SpannableString(text)
        for (index in text.indices) {
            val ch = text[index]
            if (isStrokeSymbol(ch)) {
                spannable.setSpan(
                    StrokeGlyphSpan(ch),
                    index,
                    index + 1,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        }
        return spannable
    }
}

/**
 * 预编辑气泡 / 面板顶栏专用的矢量笔画 Span。
 *
 * 绘制时动态读取传入 `paint` 的字号与文字颜色，切换深浅色主题、自定义文字色或字号缩放时无需重建 Span。
 */
class StrokeGlyphSpan(
    private val strokeChar: Char,
    private val strokeScale: Float = 0.96f,
) : ReplacementSpan() {

    private val fmCache = Paint.FontMetrics()

    override fun getSize(
        paint: Paint,
        text: CharSequence,
        start: Int,
        end: Int,
        fm: Paint.FontMetricsInt?,
    ): Int {
        if (fm != null) {
            paint.getFontMetricsInt(fm)
        }
        return (paint.textSize * ADVANCE_RATIO).roundToInt().coerceAtLeast(1)
    }

    override fun draw(
        canvas: Canvas,
        text: CharSequence,
        start: Int,
        end: Int,
        x: Float,
        top: Int,
        y: Int,
        bottom: Int,
        paint: Paint,
    ) {
        val advance = paint.textSize * ADVANCE_RATIO
        paint.getFontMetrics(fmCache)
        val centerY = y + (fmCache.ascent + fmCache.descent) / 2f
        StrokeGlyphRenderer.drawStroke(
            canvas = canvas,
            strokeOrCode = strokeChar,
            cx = x + advance / 2f,
            cy = centerY,
            sizePx = paint.textSize * GLYPH_RATIO,
            color = paint.color,
            strokeScale = strokeScale,
        )
    }

    private companion object {
        /** 单个矢量笔画占据的横向步进宽度比例，与常规汉字等宽对齐。 */
        const val ADVANCE_RATIO = 0.98f

        /** 矢量绘制框占字号的比例，与部首汉字视觉等高。 */
        const val GLYPH_RATIO = 0.90f
    }
}
