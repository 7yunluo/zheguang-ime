// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.math.max

/**
 * 按键外观的分组，用于设置页里的快速选择。
 */
enum class KeyGroup(val label: String) {
    /** 输入键盘：26 键字母、九键字母组与数字键。 */
    ALPHA("输入键盘"),

    /** 编辑区：Shift、符号、123、空格、标点、退格、回车等。 */
    EDIT("编辑区"),
}

/**
 * 设置页里展示的一个可定制键位。
 *
 * @param id 与运行时键位一一对应的稳定标识
 * @param label 展示用标签
 * @param group 所属分组
 */
data class KeyAppearanceKey(
    val id: String,
    val label: String,
    val group: KeyGroup,
)

/**
 * 单个键位的外观覆盖：边框、底色与背景贴图。
 *
 * 颜色为 0 表示跟随皮肤；贴图文件名为空表示没有贴图。
 *
 * @param borderColor 边框颜色
 * @param borderAlpha 边框不透明度
 * @param borderWidthDp 边框粗细
 * @param fillColor 键底颜色
 * @param fillAlpha 键底不透明度
 * @param stickerFile 贴图文件名
 * @param stickerScale 贴图宽度相对键面短边的比例
 * @param stickerRotation 贴图旋转角度
 * @param stickerAlpha 贴图不透明度
 * @param stickerCenterX 贴图中心相对键宽的位置
 * @param stickerCenterY 贴图中心相对键高的位置
 */
data class KeyAppearance(
    val borderColor: Int = 0,
    val borderAlpha: Float = DEFAULT_ALPHA,
    val borderWidthDp: Float = DEFAULT_BORDER_WIDTH_DP,
    val fillColor: Int = 0,
    val fillAlpha: Float = DEFAULT_ALPHA,
    val stickerFile: String = "",
    val stickerScale: Float = DEFAULT_STICKER_SCALE,
    val stickerRotation: Float = 0f,
    val stickerAlpha: Float = DEFAULT_ALPHA,
    val stickerCenterX: Float = DEFAULT_STICKER_CENTER,
    val stickerCenterY: Float = DEFAULT_STICKER_CENTER,
) {
    /** 这颗键有自己的边框：设了颜色或改过粗细、不透明度。 */
    val hasBorder: Boolean get() = borderOverridden

    /** 设了边框色或改过边框粗细、不透明度。 */
    val borderOverridden: Boolean
        get() = borderColor != 0 || borderWidthDp != DEFAULT_BORDER_WIDTH_DP || borderAlpha != DEFAULT_ALPHA

    /** 这颗键有自己的键底样式。 */
    val hasFill: Boolean get() = fillOverridden

    /** 设了键底色或改过不透明度。 */
    val fillOverridden: Boolean get() = fillColor != 0 || fillAlpha != DEFAULT_ALPHA

    /** 这颗键有自己的贴图。 */
    val hasSticker: Boolean get() = stickerFile.isNotEmpty()

    /** 改过贴图的任一参数。 */
    val stickerOverridden: Boolean
        get() = stickerFile.isNotEmpty() || stickerScale != DEFAULT_STICKER_SCALE ||
            stickerRotation != 0f || stickerAlpha != DEFAULT_ALPHA ||
            stickerCenterX != DEFAULT_STICKER_CENTER || stickerCenterY != DEFAULT_STICKER_CENTER

    /** 所有字段都是默认值，可以从表里删掉。 */
    val isEmpty: Boolean get() = !borderOverridden && !fillOverridden && !stickerOverridden

    /** 只改边框，其它项保持不变。 */
    fun withBorder(color: Int = borderColor, alpha: Float = borderAlpha, widthDp: Float = borderWidthDp) =
        copy(borderColor = color, borderAlpha = alpha, borderWidthDp = widthDp)

    /** 只改底色。 */
    fun withFill(color: Int = fillColor, alpha: Float = fillAlpha) =
        copy(fillColor = color, fillAlpha = alpha)

    /** 只改贴图。 */
    fun withSticker(
        file: String = stickerFile,
        scale: Float = stickerScale,
        rotation: Float = stickerRotation,
        alpha: Float = stickerAlpha,
        centerX: Float = stickerCenterX,
        centerY: Float = stickerCenterY,
    ) = copy(
        stickerFile = file,
        stickerScale = scale,
        stickerRotation = rotation,
        stickerAlpha = alpha,
        stickerCenterX = centerX,
        stickerCenterY = centerY,
    )

    companion object {

        /** 边框粗细的默认值，等于跟随全局。 */
        const val DEFAULT_BORDER_WIDTH_DP = 1f

        /** 各类不透明度的默认值。 */
        const val DEFAULT_ALPHA = 1f

        /** 贴图宽度占键宽比例的默认值。 */
        const val DEFAULT_STICKER_SCALE = 0.62f

        /** 贴图中心位置的默认值。 */
        const val DEFAULT_STICKER_CENTER = 0.5f
    }
}

/**
 * 键盘背景图：铺在整块键盘面下面的图片。
 *
 * 基准尺寸按 cover 铺满键盘面，实际尺寸 = 基准 × [scale]；
 * 图片中心 = 键盘面中心 + ([offsetX] × 面宽, [offsetY] × 面高)，并裁在键盘面圆角里。
 *
 * @param fileName 存下来的文件名，空串表示没设背景图
 * @param scale 相对基准尺寸的缩放
 * @param offsetX 相对键盘面宽度的水平平移
 * @param offsetY 相对键盘面高度的垂直平移
 * @param alpha 不透明度
 * @param darken 压暗程度，往图上盖一层黑，0 为不压暗
 * @param blur 高斯模糊程度，按图片宽度的比例算半径，0 为不模糊
 */
data class KeyboardBackgroundImage(
    val fileName: String = "",
    val scale: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val alpha: Float = 1f,
    val darken: Float = 0f,
    val blur: Float = 0f,
) {
    val enabled: Boolean get() = fileName.isNotEmpty()

    /** 模糊半径（图片自身的像素），按图片宽度取比例，跟显示尺寸无关。 */
    fun blurRadiusPx(imageWidth: Float): Float =
        blur.coerceIn(0f, 1f) * BLUR_RADIUS_RATIO * imageWidth.coerceAtLeast(0f)

    /**
     * 收进「图片始终盖满键盘」的范围：大小不小于铺满，偏移不让图片边缘进到键盘面里。
     *
     * @param imageWidth 图片原始宽
     * @param imageHeight 图片原始高
     * @param boardWidth 键盘面宽
     * @param boardHeight 键盘面高
     */
    fun coveringBoard(
        imageWidth: Float,
        imageHeight: Float,
        boardWidth: Float,
        boardHeight: Float,
    ): KeyboardBackgroundImage {
        if (imageWidth <= 0f || imageHeight <= 0f || boardWidth <= 0f || boardHeight <= 0f) return this
        val fitScale = scale.coerceAtLeast(1f)
        val cover = max(boardWidth / imageWidth, boardHeight / imageHeight)
        val shownWidth = imageWidth * cover * fitScale
        val shownHeight = imageHeight * cover * fitScale
        val maxX = ((shownWidth - boardWidth) / 2f / boardWidth).coerceAtLeast(0f)
        val maxY = ((shownHeight - boardHeight) / 2f / boardHeight).coerceAtLeast(0f)
        return copy(
            scale = fitScale,
            offsetX = offsetX.coerceIn(-maxX, maxX),
            offsetY = offsetY.coerceIn(-maxY, maxY),
        )
    }

    /**
     * 键盘面上的一块矩形落在原图里的归一化区域，供按区域取背景色用。
     *
     * @return [左, 上, 右, 下]，0..1；尺寸有一个为 0 时返回整张图
     */
    fun visibleRegion(
        imageWidth: Float,
        imageHeight: Float,
        faceWidth: Float,
        faceHeight: Float,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
    ): FloatArray {
        if (imageWidth <= 0f || imageHeight <= 0f || faceWidth <= 0f || faceHeight <= 0f) {
            return floatArrayOf(0f, 0f, 1f, 1f)
        }
        val fit = coveringBoard(imageWidth, imageHeight, faceWidth, faceHeight)
        val cover = max(faceWidth / imageWidth, faceHeight / imageHeight)
        val shownWidth = imageWidth * cover * fit.scale
        val shownHeight = imageHeight * cover * fit.scale
        val originX = faceWidth / 2f + fit.offsetX * faceWidth - shownWidth / 2f
        val originY = faceHeight / 2f + fit.offsetY * faceHeight - shownHeight / 2f
        return floatArrayOf(
            ((left - originX) / shownWidth).coerceIn(0f, 1f),
            ((top - originY) / shownHeight).coerceIn(0f, 1f),
            ((right - originX) / shownWidth).coerceIn(0f, 1f),
            ((bottom - originY) / shownHeight).coerceIn(0f, 1f),
        )
    }

    companion object {

        /** 模糊拉满时半径占图片宽度的比例。 */
        const val BLUR_RADIUS_RATIO = 0.06f
    }
}

/** 键盘的横竖屏朝向，背景图按它分开设置。 */
enum class KeyboardOrientation(val label: String) {
    /** 竖屏。 */
    PORTRAIT("竖屏"),

    /** 横屏。 */
    LANDSCAPE("横屏");

    companion object {
        /** 按是否横屏取朝向。 */
        fun of(landscape: Boolean): KeyboardOrientation =
            if (landscape) LANDSCAPE else PORTRAIT
    }
}

/**
 * 横竖屏各自的一套背景图设置。
 *
 * @param portrait 竖屏背景
 * @param landscape 横屏背景
 */
data class KeyboardBackgrounds(
    val portrait: KeyboardBackgroundImage = KeyboardBackgroundImage(),
    val landscape: KeyboardBackgroundImage = KeyboardBackgroundImage(),
) {
    /** 取某个朝向的背景。 */
    operator fun get(orientation: KeyboardOrientation): KeyboardBackgroundImage = when (orientation) {
        KeyboardOrientation.PORTRAIT -> portrait
        KeyboardOrientation.LANDSCAPE -> landscape
    }

    /** 换掉某个朝向的背景。 */
    fun with(orientation: KeyboardOrientation, value: KeyboardBackgroundImage): KeyboardBackgrounds =
        when (orientation) {
            KeyboardOrientation.PORTRAIT -> copy(portrait = value)
            KeyboardOrientation.LANDSCAPE -> copy(landscape = value)
        }
}

/**
 * 整套外观设置：背景图、全局按键样式、逐键覆盖与字体。
 *
 * @param backgrounds 横竖屏各自的背景图
 * @param keyFillColor 全局键底颜色，0 表示跟随皮肤
 * @param keyFillAlpha 全局键底不透明度
 * @param keyBorderColor 全局边框颜色，0 表示跟随皮肤
 * @param keyBorderAlpha 全局边框不透明度
 * @param keyBorderWidthDp 全局边框粗细
 * @param keyShadowEnabled 是否绘制按键底部的阴影，对所有按键生效
 * @param keyAppearances 逐键覆盖，键是 [KeyStyleIds.of] 的结果
 * @param fontFamily 字体族名，见 [KeyboardFonts]
 * @param fontFile 导入的字体文件名，空串表示用系统字体
 * @param fontScale 字号缩放，1f 为基准
 * @param candidatePillAlpha 候选气泡的不透明度，1f 为实心，选中那颗比普通候选更实一档
 * @param candidatePillColor 候选气泡的颜色，0 表示按主题强调色与候选文字色自动取
 * @param candidateTextScale 候选字的字号缩放，在 [fontScale] 之外再乘一次
 * @param fontColor 键盘文字颜色，0 表示按背景明暗自动取黑或白
 * @param toolbarBgColor 工具栏背景颜色，0 表示跟随皮肤配色
 * @param toolbarBgAlpha 工具栏背景颜色的不透明度
 * @param toolbarBgImage 工具栏背景图片文件名，空串表示没有背景图
 * @param toolbarBgImageAlpha 工具栏背景图片的不透明度
 * @param toolbarBgImageScale 工具栏背景图片的缩放，1f 为恰好盖满工具栏
 * @param toolbarBgImageOffsetX 工具栏背景图片的水平偏移，相对工具栏宽度的比例
 * @param toolbarBgImageOffsetY 工具栏背景图片的垂直偏移，相对工具栏高度的比例
 * @param toolbarIconCornerRatio 工具栏图标圆角比例，1f 为圆形，0f 为方形
 * @param toolbarIconScale 工具栏图标大小缩放，1f 为基准
 * @param toolbarIconBorderColor 工具栏图标边框颜色，0 表示跟随皮肤配色
 * @param toolbarIconBorderWidthDp 工具栏图标边框粗细
 * @param toolbarIcons 工具栏各图标的自选图片文件名，键是 [ToolBarShortcuts.idOf]
 */
data class KeyboardLook(
    val backgrounds: KeyboardBackgrounds = KeyboardBackgrounds(),
    val keyFillColor: Int = 0,
    val keyFillAlpha: Float = 1f,
    val keyBorderColor: Int = 0,
    val keyBorderAlpha: Float = 1f,
    val keyBorderWidthDp: Float = 1f,
    val keyShadowEnabled: Boolean = true,
    val keyAppearances: Map<String, KeyAppearance> = emptyMap(),
    val fontFamily: String = KeyboardFonts.DEFAULT,
    val fontFile: String = "",
    val fontScale: Float = 1f,
    val candidatePillAlpha: Float = 1f,
    val candidatePillColor: Int = 0,
    val candidateTextScale: Float = 1f,
    val fontColor: Int = 0,
    val toolbarBgColor: Int = 0,
    val toolbarBgAlpha: Float = 1f,
    val toolbarBgImage: String = "",
    val toolbarBgImageAlpha: Float = 1f,
    val toolbarBgImageScale: Float = 1f,
    val toolbarBgImageOffsetX: Float = 0f,
    val toolbarBgImageOffsetY: Float = 0f,
    val toolbarIconCornerRatio: Float = 1f,
    val toolbarIconScale: Float = 1f,
    val toolbarIconBorderColor: Int = 0,
    val toolbarIconBorderWidthDp: Float = 1f,
    val toolbarIcons: Map<String, String> = emptyMap(),
)

/**
 * 键位标识：运行时的键、设置页的选键、逐键外观表都用这一套 id。
 */
object KeyStyleIds {

    private const val TEXT_PREFIX = "TEXT:"
    private const val T9_PREFIX = "T9:"
    private const val STROKE_PREFIX = "STROKE:"

    /** 九键与数字页左列的符号条、九键音节选择器、笔画左列部首栏共用的键面样式。 */
    const val QUICK_PUNCT = "QUICK_PUNCT"

    /** 单键的定制 id。 */
    fun of(spec: KeySpec): String = when (spec.action) {
        KeyAction.TEXT, KeyAction.DIGIT -> when {
            spec.action == KeyAction.TEXT && isStrokeKey(spec) -> STROKE_PREFIX + textIdOf(spec)
            spec.action == KeyAction.TEXT && isNineKeyLetter(spec) -> T9_PREFIX + spec.text
            else -> TEXT_PREFIX + textIdOf(spec)
        }
        KeyAction.SEPARATOR -> KeyAction.SHIFT.name
        else -> spec.action.name
    }

    /** 某个布局里可定制的键 id，按出现顺序去重。 */
    fun idsIn(layout: KeyboardSpec): List<String> {
        val ids = LinkedHashSet<String>()
        for (row in layout.rows) {
            for (spec in row) {
                if (spec.isTool || spec.action == KeyAction.HANDWRITING || spec.action == KeyAction.VOICE_PAD) continue
                ids += of(spec)
            }
        }
        return ids.toList()
    }

    /** id 属于快速选择里的哪一组。 */
    fun groupOf(id: String): KeyGroup = when {
        id.startsWith(STROKE_PREFIX) -> KeyGroup.ALPHA
        id.startsWith(T9_PREFIX) -> KeyGroup.ALPHA
        id.startsWith(TEXT_PREFIX) -> {
            val key = id.removePrefix(TEXT_PREFIX)
            if (key.length == 1 && (key[0].isLetterOrDigit())) KeyGroup.ALPHA else KeyGroup.EDIT
        }
        else -> KeyGroup.EDIT
    }

    /** 文本键的 id 部分：优先用提交的文本，没有就用标签。 */
    private fun textIdOf(spec: KeySpec): String =
        spec.text.ifEmpty { spec.label }.lowercase()

    /** 笔画键盘的五画键与通配键：独立命名空间，避免与 26 键字母 `TEXT:h/s/p/n/z` 串样式。 */
    private fun isStrokeKey(spec: KeySpec): Boolean =
        spec.icon?.isStroke == true ||
            (spec.text == StrokeKeys.WILDCARD.toString() && spec.label == "通配")

    /** 九键的字母组键：多字母标签、提交的是数字。 */
    private fun isNineKeyLetter(spec: KeySpec): Boolean =
        spec.label.length > 1 && spec.text.isNotEmpty() &&
            spec.label.all { it in 'a'..'z' || it in 'A'..'Z' } &&
            spec.text.all { it in '0'..'9' }

    /** 按 QWERTY 三行排好的字母键。 */
    val letterRows: List<List<KeyAppearanceKey>> = listOf(
        letterRow("qwertyuiop"),
        letterRow("asdfghjkl"),
        letterRow("zxcvbnm"),
    )

    /** 26 个字母键。 */
    val letters: List<KeyAppearanceKey> = letterRows.flatten()

    /** 编辑区的功能键。 */
    val editKeys: List<KeyAppearanceKey> = listOf(
        editKey(KeyAction.SHIFT, "Shift"),
        editKey(KeyAction.SYMBOLS, "符号"),
        editKey(KeyAction.NUMPAD, "123"),
        editKey(KeyAction.SPACE, "空格"),
        editKey(KeyAction.COMMA, "，"),
        editKey(KeyAction.PERIOD, "。"),
        editKey(KeyAction.BACKSPACE, "退格"),
        editKey(KeyAction.ENTER, "回车"),
        editKey(KeyAction.LANGUAGE, "中/英"),
        editKey(KeyAction.SEND, "回车"),
        KeyAppearanceKey(QUICK_PUNCT, "左侧符号条", KeyGroup.EDIT),
    )

    /** 全部可以单独定制的键位，按分组顺序。 */
    val all: List<KeyAppearanceKey> = letters + editKeys

    /** 全部 id。 */
    val allIds: List<String> = all.map { it.id }

    /** 按分组取 id。 */
    fun idsOf(group: KeyGroup): List<String> = all.filter { it.group == group }.map { it.id }

    private fun editKey(action: KeyAction, label: String) =
        KeyAppearanceKey(action.name, label, KeyGroup.EDIT)

    private fun letterRow(source: String): List<KeyAppearanceKey> = source.map { letter ->
        KeyAppearanceKey(TEXT_PREFIX + letter, letter.toString().uppercase(), KeyGroup.ALPHA)
    }
}

/**
 * 逐键外观表的存盘格式：一行一个键，字段用 `|` 分隔。
 */
object KeyAppearanceCodec {

    fun encode(values: Map<String, KeyAppearance>): String = values.entries
        .filter { it.value.isEmpty.not() }
        .joinToString("\n") { (id, value) ->
            listOf(
                id,
                colorText(value.borderColor),
                value.borderAlpha.toString(),
                value.borderWidthDp.toString(),
                colorText(value.fillColor),
                value.fillAlpha.toString(),
                value.stickerFile,
                value.stickerScale.toString(),
                value.stickerRotation.toString(),
                value.stickerAlpha.toString(),
                value.stickerCenterX.toString(),
                value.stickerCenterY.toString(),
            ).joinToString("|")
        }

    fun decode(text: String): Map<String, KeyAppearance> {
        if (text.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, KeyAppearance>()
        text.split("\n").forEach { line ->
            if (line.isEmpty()) return@forEach
            val parts = line.split("|")
            if (parts.size < 6) return@forEach
            val id = parts[0]
            if (id.isEmpty()) return@forEach
            val appearance = KeyAppearance(
                borderColor = parseColor(parts[1]),
                borderAlpha = parts[2].toFloatOrNull() ?: KeyAppearance.DEFAULT_ALPHA,
                borderWidthDp = parts[3].toFloatOrNull() ?: KeyAppearance.DEFAULT_BORDER_WIDTH_DP,
                fillColor = parseColor(parts[4]),
                fillAlpha = parts[5].toFloatOrNull() ?: KeyAppearance.DEFAULT_ALPHA,
                stickerFile = parts.getOrNull(6).orEmpty(),
                stickerScale = parts.getOrNull(7)?.toFloatOrNull() ?: KeyAppearance.DEFAULT_STICKER_SCALE,
                stickerRotation = parts.getOrNull(8)?.toFloatOrNull() ?: 0f,
                stickerAlpha = parts.getOrNull(9)?.toFloatOrNull() ?: KeyAppearance.DEFAULT_ALPHA,
                stickerCenterX = parts.getOrNull(10)?.toFloatOrNull() ?: KeyAppearance.DEFAULT_STICKER_CENTER,
                stickerCenterY = parts.getOrNull(11)?.toFloatOrNull() ?: KeyAppearance.DEFAULT_STICKER_CENTER,
            )
            if (!appearance.isEmpty) result[id] = appearance
        }
        return result
    }

    private fun colorText(color: Int): String =
        if (color == 0) "0" else color.toLong().and(0xFFFFFFFFL).toString(16)

    private fun parseColor(text: String): Int = text.toLongOrNull(16)?.toInt() ?: 0
}

/**
 * 工具栏逐图标自定义图片表的存盘格式：一行一项，字段用 `|` 分隔。
 */
object ToolbarIconCodec {

    fun encode(values: Map<String, String>): String = values.entries
        .filter { it.key.isNotEmpty() && it.value.isNotEmpty() }
        .joinToString("\n") { (id, file) -> "$id|$file" }

    fun decode(text: String): Map<String, String> {
        if (text.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        text.split("\n").forEach { line ->
            val split = line.indexOf('|')
            if (split <= 0 || split == line.lastIndex) return@forEach
            val id = line.substring(0, split).trim()
            val file = line.substring(split + 1).trim()
            if (id.isNotEmpty() && file.isNotEmpty()) result[id] = file
        }
        return result
    }
}

/**
 * 键盘字体族表。
 */
object KeyboardFonts {

    /** 系统默认字体。 */
    const val DEFAULT = "system"

    /** 从文件导入的字体，文件存放在字体目录下。 */
    const val CUSTOM = "custom"

    /** 可选的字体族，顺序即设置页里的展示顺序。 */
    val families: List<Pair<String, String>> = listOf(
        DEFAULT to "系统默认",
        "sans-serif-medium" to "中黑",
        "sans-serif-light" to "细体",
        "sans-serif-condensed" to "窄体",
        "serif" to "衬线",
        "monospace" to "等宽",
    )

    /** 名字能不能识别，识别不了按默认处理。 */
    fun normalize(family: String): String =
        if (family == CUSTOM || families.any { it.first == family }) family else DEFAULT

    /** 展示名。 */
    fun labelOf(family: String): String = families.firstOrNull { it.first == family }?.second
        ?: if (family == CUSTOM) "自选字体" else families.first().second
}
