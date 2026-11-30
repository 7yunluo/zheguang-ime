// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Typeface
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.input.pointer.positionChanged
import kotlin.math.PI
import kotlin.math.abs
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.yunluo.zheguang.core.KeyGroup
import dev.yunluo.zheguang.core.KeyStyleIds
import dev.yunluo.zheguang.core.KeyboardFonts
import java.io.File
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import android.graphics.Color as AndroidColor

/** 边框与键底可以挑的颜色，0 表示跟随皮肤配色。 */
internal val appearanceColorPresets: List<Int> = listOf(
    0xFFFFFFFF.toInt(),
    0xFF1B1B1F.toInt(),
    0xFFF44336.toInt(),
    0xFFFF9800.toInt(),
    0xFFFFEB3B.toInt(),
    0xFF4CAF50.toInt(),
    0xFF00BCD4.toInt(),
    0xFF2196F3.toInt(),
    0xFF7827E6.toInt(),
    0xFFE91E63.toInt(),
    0xFF8BC34A.toInt(),
    0xFF9E9E9E.toInt(),
)

/** 特效页自选颜色用的预设：去掉一格浅绿，加上自选正好排两行。 */
internal val effectColorPresets: List<Int> = appearanceColorPresets - 0xFF8BC34A.toInt()

/** 展开取色器时的起始颜色。 */
private const val CUSTOM_COLOR_FALLBACK = 0xFF4C8DFF.toInt()

/** 键盘字体在 Compose 里的映射，导入的字体优先。 */
@Composable
internal fun rememberKeyboardFontFamily(family: String, fileName: String): FontFamily {
    val context = LocalContext.current
    return remember(family, fileName) {
        val file = if (fileName.isEmpty()) null else File(ZgSettings.fontDir(context), fileName)
        when {
            file != null && file.isFile -> runCatching {
                FontFamily(Typeface.createFromFile(file))
            }.getOrDefault(FontFamily.Default)
            family == KeyboardFonts.DEFAULT -> FontFamily.Default
            else -> runCatching {
                FontFamily(Typeface.create(family, Typeface.NORMAL))
            }.getOrDefault(FontFamily.Default)
        }
    }
}

/**
 * 颜色行：「自动」圆点、预设色圆点与一个自定义圆点。
 *
 * 点自定义圆点在下面展开内联取色器，拖动中不写设置，抬手才回调。
 *
 * @param showFollow 是否显示表示「跟随皮肤」的自动圆点
 * @param onLive 取色器拖动中的颜色，给预览实时跟随用
 * @param contentInset 左右让出的距离，嵌在别的卡片里时传 0 好跟上一行对齐
 * @param presets 这一行里列出的预设色
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AppearanceColorRow(
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    showFollow: Boolean = true,
    enabled: Boolean = true,
    onLive: ((Int) -> Unit)? = null,
    contentInset: Dp = 16.dp,
    presets: List<Int> = appearanceColorPresets,
) {
    val customSelected = selected != 0 && selected !in presets
    var expanded by rememberSaveable { mutableStateOf(false) }
    var hsv by remember(customSelected, selected) {
        mutableStateOf(hsvOf(if (customSelected) selected else CUSTOM_COLOR_FALLBACK))
    }
    val current = argbOf(hsv)

    Column(modifier = modifier.fillMaxWidth()) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = contentInset, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            maxItemsInEachRow = 7,
        ) {
            if (showFollow) {
                SwatchDot(
                    selected = selected == 0,
                    enabled = enabled,
                    fill = Brush.linearGradient(
                        listOf(MiuixTheme.colorScheme.surfaceContainer, MiuixTheme.colorScheme.surfaceContainer),
                    ),
                    onClick = {
                        expanded = false
                        onSelect(0)
                    },
                ) {
                    Text(
                        text = "自动",
                        fontSize = 10.sp,
                        color = MiuixTheme.colorScheme.onBackgroundVariant,
                    )
                }
            }
            presets.forEach { color ->
                SwatchDot(
                    selected = selected == color,
                    enabled = enabled,
                    fill = Brush.linearGradient(listOf(Color(color), Color(color))),
                    onClick = {
                        expanded = false
                        onSelect(color)
                    },
                )
            }
            SwatchDot(
                selected = customSelected,
                enabled = enabled,
                fill = Brush.sweepGradient(hueStops()),
                onClick = { expanded = !expanded },
            ) {
                if (customSelected) {
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(Color(current))
                            .border(1.dp, Color.White.copy(alpha = 0.7f), CircleShape),
                    )
                }
            }
        }
        if (expanded && enabled) {
            HsvPicker(
                hsv = hsv,
                onChange = {
                    hsv = it
                    onLive?.invoke(argbOf(it))
                },
                onCommit = { onSelect(argbOf(hsv)) },
                contentInset = contentInset,
            )
        }
    }
}

/** 一个颜色圆点，选中时套一圈主题色。 */
@Composable
private fun SwatchDot(
    selected: Boolean,
    enabled: Boolean,
    fill: Brush,
    onClick: () -> Unit,
    content: @Composable () -> Unit = {},
) {
    val ring = MiuixTheme.colorScheme.primary
    Box(
        modifier = Modifier
            .size(34.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(CircleShape)
            .background(fill)
            .then(
                if (selected) {
                    Modifier.border(2.5.dp, ring, CircleShape)
                } else {
                    Modifier.border(1.dp, MiuixTheme.colorScheme.outline, CircleShape)
                },
            )
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/** 内联取色器：色相、饱和度、亮度三条渐变滑条加当前色样。 */
@Composable
private fun HsvPicker(
    hsv: FloatArray,
    onChange: (FloatArray) -> Unit,
    onCommit: () -> Unit,
    contentInset: Dp = 16.dp,
) {
    val hue = hsv[0]
    val saturation = hsv[1]
    val value = hsv[2]
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = contentInset, end = contentInset, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(Color(argbOf(hsv)))
                    .border(1.dp, MiuixTheme.colorScheme.outline, RoundedCornerShape(11.dp)),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = hexOf(argbOf(hsv)),
                fontSize = 13.sp,
                fontFamily = FontFamily.Monospace,
                color = MiuixTheme.colorScheme.onSurface,
            )
        }
        PickerSlider(
            label = "色相",
            colors = hueStops(),
            fraction = (hue / 360f).coerceIn(0f, 1f),
            onFractionChange = { fraction ->
                onChange(
                    floatArrayOf(
                        fraction * 360f,
                        saturation.coerceAtLeast(0.02f),
                        value.coerceAtLeast(0.02f),
                    ),
                )
            },
            onCommit = onCommit,
        )
        PickerSlider(
            label = "饱和度",
            colors = listOf(
                Color(argbOf(hue, 0f, value)),
                Color(argbOf(hue, 1f, value)),
            ),
            fraction = saturation,
            onFractionChange = { fraction -> onChange(floatArrayOf(hue, fraction, value)) },
            onCommit = onCommit,
        )
        PickerSlider(
            label = "亮度",
            colors = listOf(
                Color.Transparent,
                Color(argbOf(hue, saturation, 1f)),
            ),
            fraction = value,
            onFractionChange = { fraction -> onChange(floatArrayOf(hue, saturation, fraction)) },
            onCommit = onCommit,
        )
    }
}

/** 一条渐变滑条，拖动中只改本地值，抬手才提交。 */
@Composable
private fun PickerSlider(
    label: String,
    colors: List<Color>,
    fraction: Float,
    onFractionChange: (Float) -> Unit,
    onCommit: () -> Unit,
) {
    // 手势协程启动后不会重启，回调必须每次现读，否则拖动会把别的分量写回旧值
    val currentOnFractionChange by rememberUpdatedState(onFractionChange)
    val currentOnCommit by rememberUpdatedState(onCommit)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
            modifier = Modifier.width(44.dp),
        )
        Canvas(
            modifier = Modifier
                .weight(1f)
                .height(26.dp)
                .clip(RoundedCornerShape(50))
                .background(Color(0xFF202024))
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val width = size.width.toFloat().coerceAtLeast(1f)
                        fun fractionOf(x: Float) = (x / width).coerceIn(0f, 1f)
                        var dragValue = fractionOf(down.position.x)
                        currentOnFractionChange(dragValue)
                        down.consume()
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            dragValue = fractionOf(change.position.x)
                            currentOnFractionChange(dragValue)
                            change.consume()
                        }
                        currentOnCommit()
                    }
                },
        ) {
            drawRoundRect(
                brush = Brush.horizontalGradient(colors),
                cornerRadius = CornerRadius(size.height / 2f),
            )
            val radius = size.height / 2.4f
            val centerX = (size.width - size.height) * fraction.coerceIn(0f, 1f) + size.height / 2f
            val center = Offset(centerX, size.height / 2f)
            drawCircle(color = Color.White, radius = radius, center = center, style = Stroke(width = 3f))
        }
    }
}

/** 快速选择：全选、反选、输入键盘、编辑区、清空，都按当前预览布局的键位算。 */
@Composable
internal fun QuickSelectBar(
    layoutIds: List<String>,
    selected: Set<String>,
    onSelect: (Set<String>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val alphaIds = remember(layoutIds) {
        layoutIds.filter { KeyStyleIds.groupOf(it) == KeyGroup.ALPHA }
    }
    val editIds = remember(layoutIds) {
        layoutIds.filter { KeyStyleIds.groupOf(it) == KeyGroup.EDIT }
    }
    // 一行放不下就换行，窄屏上不再横向滚
    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        SelectChip(label = "全选") { onSelect(layoutIds.toSet()) }
        SelectChip(label = "反选") { onSelect(layoutIds.filterNot { it in selected }.toSet()) }
        SelectChip(label = KeyGroup.ALPHA.label) { onSelect(selected + alphaIds) }
        SelectChip(label = KeyGroup.EDIT.label) { onSelect(selected + editIds) }
        SelectChip(label = "清空", muted = true, enabled = selected.isNotEmpty()) {
            onSelect(emptySet())
        }
    }
}

/** 快速选择条上的一个胶囊按钮。 */
@Composable
private fun SelectChip(
    label: String,
    muted: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val primary = MiuixTheme.colorScheme.primary
    val tint = if (muted) MiuixTheme.colorScheme.onBackgroundVariant else primary
    Box(
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.4f)
            .clip(CircleShape)
            .background(tint.copy(alpha = 0.12f))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = tint,
        )
    }
}

/**
 * 把相册挑出来的图片存进指定目录，返回存下来的文件。
 *
 * [maxPx] 是长边上限；有透明通道存 PNG，否则存 JPEG。
 */
internal fun saveAppearanceImage(
    context: Context,
    uri: Uri,
    dir: File,
    prefix: String,
    maxPx: Int,
): File? {
    if (!dir.exists() && !dir.mkdirs()) return null
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    runCatching { resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    val bitmap = runCatching { decodeAppearanceBitmap(context, uri, bounds, maxPx) }.getOrNull()
        ?: return null
    val scaled = scaleAppearanceBitmap(bitmap, maxPx)
    val hasAlpha = scaled.hasAlpha()
    val file = File(dir, "${prefix}_${System.currentTimeMillis()}." + if (hasAlpha) "png" else "jpg")
    val format = if (hasAlpha) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
    val written = runCatching {
        file.outputStream().use { out -> scaled.compress(format, if (hasAlpha) 100 else 92, out) }
    }.getOrDefault(false)
    if (scaled !== bitmap) bitmap.recycle()
    if (!written) {
        file.delete()
        return null
    }
    return file
}

/** 按长边上限解码，API 28 起用 ImageDecoder 顺带处理 EXIF 旋转。 */
private fun decodeAppearanceBitmap(
    context: Context,
    uri: Uri,
    bounds: BitmapFactory.Options,
    maxPx: Int,
): Bitmap? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            // info.size 已经含 EXIF 旋转，按它算目标尺寸才不会把竖拍照片拉扁
            val target = targetSize(info.size.width, info.size.height, maxPx)
            if (target.first != info.size.width || target.second != info.size.height) {
                decoder.setTargetSize(target.first, target.second)
            }
        }
    }
    val options = BitmapFactory.Options().apply {
        inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, maxPx)
    }
    val decoded = context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, options)
    } ?: return null
    return applyExifRotation(context, uri, decoded)
}

/** 老系统的 BitmapFactory 不读 EXIF，照片侧着时自己转正。 */
@Suppress("DEPRECATION")
private fun applyExifRotation(context: Context, uri: Uri, bitmap: Bitmap): Bitmap {
    val orientation = runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            ExifInterface(stream).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }
    }.getOrNull() ?: return bitmap
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> {
            matrix.postRotate(90f)
            matrix.postScale(-1f, 1f)
        }

        ExifInterface.ORIENTATION_TRANSVERSE -> {
            matrix.postRotate(270f)
            matrix.postScale(-1f, 1f)
        }

        else -> return bitmap
    }
    val rotated = runCatching {
        Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }.getOrNull() ?: return bitmap
    if (rotated !== bitmap) bitmap.recycle()
    return rotated
}

/** 等比缩到长边不超过 [maxPx] 的目标尺寸。 */
private fun targetSize(width: Int, height: Int, maxPx: Int): Pair<Int, Int> {
    val longest = maxOf(width, height)
    if (longest <= maxPx || longest <= 0) return width.coerceAtLeast(1) to height.coerceAtLeast(1)
    val ratio = maxPx.toFloat() / longest
    return (width * ratio).toInt().coerceAtLeast(1) to (height * ratio).toInt().coerceAtLeast(1)
}

/** 二次幂的采样率，避免解出原尺寸位图。 */
private fun sampleSize(width: Int, height: Int, maxPx: Int): Int {
    var sample = 1
    var longest = maxOf(width, height)
    while (longest / 2 >= maxPx) {
        sample *= 2
        longest /= 2
    }
    return sample
}

/** 等比缩到最长边 [maxPx] 以内，本来就够小就原样返回。 */
private fun scaleAppearanceBitmap(bitmap: Bitmap, maxPx: Int): Bitmap {
    val longest = maxOf(bitmap.width, bitmap.height)
    if (longest <= maxPx || longest <= 0) return bitmap
    val ratio = maxPx.toFloat() / longest
    val width = (bitmap.width * ratio).toInt().coerceAtLeast(1)
    val height = (bitmap.height * ratio).toInt().coerceAtLeast(1)
    return Bitmap.createScaledBitmap(bitmap, width, height, true)
}

/** 把选中的字体文件拷进字体目录并校验，返回文件名；不是字体就提示并返回 null。 */
internal fun importFontFile(context: Context, uri: Uri): String? {
    val dir = ZgSettings.fontDir(context)
    val file = File(dir, "font_${System.currentTimeMillis()}.${fontExtension(context, uri)}")
    val copied = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
            true
        } ?: false
    }.getOrDefault(false)
    if (!copied) {
        file.delete()
        return null
    }
    val loaded = runCatching { Typeface.createFromFile(file) }.getOrNull() != null
    if (!loaded) {
        file.delete()
        Toast.makeText(context, "不是有效的字体文件", Toast.LENGTH_SHORT).show()
        return null
    }
    // 新字体已经能用，之前导入的字体文件不再被引用，顺手清掉
    dir.listFiles()?.forEach { stale ->
        if (stale.name != file.name && stale.name.startsWith("font_")) stale.delete()
    }
    return file.name
}

/** 字体文件的扩展名，认不出来按 ttf 存。 */
private fun fontExtension(context: Context, uri: Uri): String {
    val name = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull().orEmpty()
    val extension = name.substringAfterLast('.', "").lowercase()
    return if (extension in setOf("ttf", "otf", "ttc")) extension else "ttf"
}

/** 色相环上的七个采样点。 */
private fun hueStops(): List<Color> = (0..6).map { step ->
    Color(argbOf((step * 60f) % 360f, 1f, 1f))
}

/** 颜色转 HSV。 */
private fun hsvOf(color: Int): FloatArray = FloatArray(3).also { AndroidColor.colorToHSV(color, it) }

/** HSV 转颜色。 */
private fun argbOf(hsv: FloatArray): Int = argbOf(hsv[0], hsv[1], hsv[2])

/** HSV 转不透明颜色。 */
private fun argbOf(hue: Float, saturation: Float, value: Float): Int = AndroidColor.HSVToColor(
    floatArrayOf(
        hue.coerceIn(0f, 360f),
        saturation.coerceIn(0f, 1f),
        value.coerceIn(0f, 1f),
    ),
)

/** 颜色的 #RRGGBB 文本。 */
private fun hexOf(color: Int): String = "#%06X".format(color and 0xFFFFFF)

/** 按半 dp 取值的长度显示文字。 */
internal fun halfDpText(value: Float): String {
    val halves = Math.round(value * 2f)
    return if (halves % 2 == 0) "${halves / 2} dp" else "${halves / 2}.5 dp"
}

/**
 * 预览上的手势：点按、单指拖动、双指缩放与旋转。
 *
 * @param onTap 没有拖动就抬手时的落点
 * @param onStart 拖动开始时按下的位置
 * @param onTransform 每一帧的平移、缩放倍数、旋转角度与手势层尺寸
 * @param onEnd 拖动结束
 */
internal fun Modifier.previewGestures(
    key: Any?,
    onTap: (Offset) -> Unit,
    onStart: (Offset) -> Unit,
    onTransform: (pan: Offset, zoom: Float, rotation: Float, area: IntSize) -> Unit,
    onEnd: () -> Unit,
    onMove: (Offset) -> Unit = {},
    onPress: ((Offset) -> Unit)? = null,
): Modifier = pointerInput(key) {
    val slop = viewConfiguration.touchSlop
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        onPress?.invoke(down.position)
        var moving = false
        var multiTouch = false
        var panSum = Offset.Zero
        var zoomSum = 1f
        var rotationSum = 0f
        while (true) {
            val event = awaitPointerEvent()
            if (event.changes.none { it.pressed }) break
            if (event.changes.count { it.pressed } > 1) multiTouch = true
            val zoom = event.calculateZoom()
            val rotation = event.calculateRotation()
            val pan = event.calculatePan()
            if (!moving) {
                panSum += pan
                zoomSum *= zoom
                rotationSum += rotation
                val span = event.calculateCentroidSize(useCurrent = false)
                val zoomMotion = abs(1f - zoomSum) * span
                val rotationMotion = abs(rotationSum * PI.toFloat() * span / 180f)
                if (panSum.getDistance() > slop || zoomMotion > slop || rotationMotion > slop) {
                    moving = true
                    onStart(down.position)
                }
            }
            if (moving) {
                if (pan != Offset.Zero || zoom != 1f || rotation != 0f) onTransform(pan, zoom, rotation, size)
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            }
            val centroid = event.calculateCentroid(useCurrent = true)
            if (centroid != Offset.Unspecified) onMove(centroid)
        }
        if (moving) onEnd() else if (!multiTouch) onTap(down.position)
    }
}
