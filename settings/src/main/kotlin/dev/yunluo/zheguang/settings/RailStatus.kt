// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.CellSignalStrengthLte
import android.telephony.CellSignalStrengthNr
import android.telephony.TelephonyManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.util.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.yunluo.zheguang.settings.liquid.NAVIGATION_RAIL_WIDTH
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.DateFormat

/** 侧栏顶部那一圈状态：时间、电量、网络与信号。 */
internal data class RailStatus(
    val time: String = "",
    val batteryPercent: Int = -1,
    val charging: Boolean = false,
    /** 0 没连上，1–4 为档位（读不到按 4 算）。 */
    val wifiLevel: Int = 0,
    /** 0 没有蜂窝网络，1–4 为档位（读不到按 4 算）。 */
    val cellularLevel: Int = 0,
    /** 移动数据的制式（4G / 5G），读不到就是 null。 */
    val cellularGeneration: String? = null,
)

/** 侧栏状态条第一条（时间）距屏幕顶的距离与那一行的行高，小标题顶栏照它对齐。 */
internal val RAIL_STATUS_TOP = 14.dp
internal val RAIL_STATUS_LINE = 18.dp

/** 状态条这一条的高度，大标题顶栏从它下面开始排。 */
internal val RAIL_STATUS_BAND = RAIL_STATUS_TOP + RAIL_STATUS_LINE + 8.dp

/** 侧栏状态占用的总高度，侧栏往上顶时不会压到它。 */
internal val RAIL_STATUS_HEIGHT = RAIL_STATUS_BAND + 50.dp

/** 图标按素材的 120 × 120 画布缩到这个尺寸。 */
private val GAUGE_SIZE = 50.dp

/** 横向并排在时间左侧时的圆环尺寸与间距。 */
private val HORIZONTAL_GAUGE_SIZE = 32.dp
private val HORIZONTAL_GAP = 8.dp

/**
 * 近方形屏幕用的状态条：时间在上，下面一个三合一图标——外圈是电量，
 * 中间是 Wi-Fi，底部四个点是蜂窝信号；竖屏二级菜单里圆环改排到时间左侧。
 *
 * 图形取自 status-trio 的 `status-menubar.svg`（坐标与线宽都按它的 120 画布换算），
 * 系统状态栏在 `SettingsScreen` 里被隐藏，这些信息只能自己画。
 */
@Composable
internal fun RailStatusCluster(
    topInset: Dp = 0.dp,
    horizontal: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val status = rememberRailStatus()
    Box(
        modifier = modifier
            .width(NAVIGATION_RAIL_WIDTH)
            .padding(top = RAIL_STATUS_TOP + topInset),
    ) {
        StatusGauge(status, horizontal = horizontal)
    }
}

/** 三合一图标：电量环 + Wi-Fi + 蜂窝信号点。 */
@Composable
private fun StatusGauge(status: RailStatus, horizontal: Boolean) {
    val tint = MiuixTheme.colorScheme.onBackground
    val critical = status.batteryPercent in 0..19
    val ringColor = when {
        critical -> CRITICAL_COLOR
        status.charging -> CHARGING_COLOR
        else -> tint
    }
    // 跟撤销/重做水滴一致的 Q 弹弹簧参数，只在绘制阶段读进度
    val progressState = animateFloatAsState(
        targetValue = if (horizontal) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.52f, stiffness = 420f),
        label = "railGaugeHorizontal",
    )
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val timeStyle = remember(tint, density) {
        TextStyle(
            fontSize = with(density) { (TIME_FONT_SIZE / BOX * GAUGE_SIZE.toPx()).toSp() },
            fontWeight = FontWeight.SemiBold,
            color = tint,
        )
    }
    val valueStyle = remember(tint, density) {
        TextStyle(
            fontSize = with(density) { (VALUE_FONT_SIZE / BOX * GAUGE_SIZE.toPx()).toSp() },
            fontWeight = FontWeight.Bold,
            color = tint,
        )
    }
    val generationStyle = remember(tint, density) {
        TextStyle(
            fontSize = with(density) { (GENERATION_FONT_SIZE / BOX * GAUGE_SIZE.toPx()).toSp() },
            fontWeight = FontWeight.Bold,
            color = tint,
        )
    }
    val timeLayout = remember(status.time, timeStyle) {
        measurer.measure(text = status.time, style = timeStyle, softWrap = false)
    }
    Canvas(modifier = Modifier.fillMaxWidth().height(RAIL_STATUS_LINE)) {
        val t = progressState.value
        val fullGaugePx = GAUGE_SIZE.toPx()
        val horizontalGaugePx = HORIZONTAL_GAUGE_SIZE.toPx()
        val linePx = RAIL_STATUS_LINE.toPx()

        val timeX = (size.width - timeLayout.size.width) / 2f

        val verticalGaugeLeft = (size.width - fullGaugePx) / 2f
        val horizontalGaugeLeft = timeX - HORIZONTAL_GAP.toPx() - horizontalGaugePx
        val gaugeLeft = lerp(verticalGaugeLeft, horizontalGaugeLeft, t)

        val verticalGaugeTop = linePx + 8.dp.toPx()
        val horizontalGaugeTop = (linePx - horizontalGaugePx) / 2f
        val gaugeTop = lerp(verticalGaugeTop, horizontalGaugeTop, t)

        val gaugePx = lerp(fullGaugePx, horizontalGaugePx, t).coerceAtLeast(1f)

        drawText(
            textLayoutResult = timeLayout,
            topLeft = Offset(
                x = timeX,
                y = (linePx - timeLayout.size.height) / 2f,
            ),
        )
        translate(left = gaugeLeft, top = gaugeTop) {
            scale(scale = gaugePx / fullGaugePx, pivot = Offset.Zero) {
                drawGauge(status, fullGaugePx, ringColor, tint, measurer, valueStyle, generationStyle)
            }
        }
    }
}

/** 圆环本体：电量环 + 网络图形 + 底部信号。 */
private fun DrawScope.drawGauge(
    status: RailStatus,
    gaugePx: Float,
    ringColor: Color,
    tint: Color,
    measurer: TextMeasurer,
    valueStyle: TextStyle,
    generationStyle: TextStyle,
) {
    val scale = gaugePx / BOX
    run {
        drawBatteryRing(status, ringColor, tint, scale)
        // 走 Wi-Fi 时中间是 Wi-Fi、底部四点是蜂窝档位；
        // 只走移动数据时中间换成信号柱、底部写制式（跟 iPhone Duo 一样）
        val cellularActive = status.wifiLevel == 0 && status.cellularLevel > 0
        when {
            status.wifiLevel > 0 -> drawWifi(status.wifiLevel, tint, scale)
            cellularActive -> drawCellular(status.cellularLevel, tint, scale)
        }
        if (cellularActive && status.cellularGeneration != null) {
            drawGeneration(measurer, status.cellularGeneration, generationStyle, scale)
        } else {
            drawLevelDots(status.cellularLevel, tint, scale)
        }
        if (status.charging) {
            drawBolt(tint, scale)
        } else if (status.batteryPercent >= 0) {
            drawBatteryValue(measurer, status.batteryPercent, valueStyle, scale)
        }
    }
}

/** 电量环：上下各留一个缺口，上面的缺口放数字或闪电，下面的缺口放信号点。 */
private fun DrawScope.drawBatteryRing(
    status: RailStatus,
    ringColor: Color,
    tint: Color,
    scale: Float,
) {
    val stroke = RING_STROKE * scale
    val radius = RING_RADIUS * scale
    val center = Offset(RING_CENTER_X * scale, RING_CENTER_Y * scale)
    val gap = if (status.charging) BOLT_GAP_DEGREES else VALUE_GAP_DEGREES
    val firstEnd = RING_START + (RING_SWEEP - gap) / 2f
    val secondStart = RING_START + (RING_SWEEP + gap) / 2f
    val arcStyle = Stroke(width = stroke, cap = StrokeCap.Round)

    drawRingArc(center, radius, RING_START, firstEnd - RING_START, tint.copy(alpha = TRACK_ALPHA), arcStyle)
    drawRingArc(center, radius, secondStart, RING_START + RING_SWEEP - secondStart, tint.copy(alpha = TRACK_ALPHA), arcStyle)

    val percent = status.batteryPercent
    if (percent <= 0) return
    val firstEndFraction = (firstEnd - RING_START) / RING_SWEEP * 100f
    val secondStartFraction = (secondStart - RING_START) / RING_SWEEP * 100f
    if (percent <= firstEndFraction) {
        drawRingArc(center, radius, RING_START, RING_SWEEP * percent / 100f, ringColor, arcStyle)
    } else {
        drawRingArc(center, radius, RING_START, firstEnd - RING_START, ringColor, arcStyle)
        val filledAfterGap = (percent - secondStartFraction).coerceAtLeast(0f)
        if (filledAfterGap > 0f) {
            drawRingArc(center, radius, secondStart, RING_SWEEP * filledAfterGap / 100f, ringColor, arcStyle)
        }
    }
}

private fun DrawScope.drawRingArc(
    center: Offset,
    radius: Float,
    startAngle: Float,
    sweepAngle: Float,
    color: Color,
    style: Stroke,
) {
    if (sweepAngle <= 0f) return
    drawArc(
        color = color,
        startAngle = startAngle,
        sweepAngle = sweepAngle,
        useCenter = false,
        topLeft = Offset(center.x - radius, center.y - radius),
        size = androidx.compose.ui.geometry.Size(radius * 2f, radius * 2f),
        style = style,
    )
}

/** Wi-Fi：三道弧加一个点，档位决定亮几道。 */
private fun DrawScope.drawWifi(level: Int, tint: Color, scale: Float) {
    val stroke = WIFI_STROKE * scale
    val style = Stroke(width = stroke, cap = StrokeCap.Round)
    val lit = when {
        level <= 1 -> 1
        level == 2 -> 2
        else -> 3
    }
    // 档位不够的弧画淡一档，连着的那些用 Wi-Fi 的蓝色
    drawWifiArc(WIFI_OUTER, lit >= 3, tint, style, scale)
    drawWifiArc(WIFI_INNER, lit >= 2, tint, style, scale)
    drawPath(wifiDotPath(scale), color = tint.copy(alpha = if (lit >= 1) 1f else MUTED_ALPHA))
}

private fun DrawScope.drawWifiArc(
    arc: FloatArray,
    lit: Boolean,
    tint: Color,
    style: Stroke,
    scale: Float,
) {
    val center = Offset(arc[0] * scale, arc[1] * scale)
    val radius = arc[2] * scale
    val color = tint.copy(alpha = if (lit) 1f else MUTED_ALPHA)
    drawRingArc(center, radius, arc[3], arc[4], color, style)
}

/** 只走移动数据时圈里的四根信号柱，档位决定亮几根。 */
private fun DrawScope.drawCellular(level: Int, tint: Color, scale: Float) {
    CELLULAR_BARS.forEachIndexed { index, bar ->
        val width = bar[2] * scale
        drawRoundRect(
            color = tint.copy(alpha = if (index < level) 1f else MUTED_ALPHA),
            topLeft = Offset(bar[0] * scale, bar[1] * scale),
            size = Size(width, (CELLULAR_BASELINE - bar[1]) * scale),
            cornerRadius = CornerRadius(width / 2f, width / 2f),
        )
    }
}

/** 只走移动数据时圈底写 4G / 5G。 */
private fun DrawScope.drawGeneration(
    measurer: TextMeasurer,
    generation: String,
    style: TextStyle,
    scale: Float,
) {
    val layout = measurer.measure(text = generation, style = style, softWrap = false)
    drawText(
        textLayoutResult = layout,
        topLeft = Offset(
            x = GENERATION_CENTER_X * scale - layout.size.width / 2f,
            y = GENERATION_BASELINE * scale - layout.firstBaseline,
        ),
    )
}

/** 底部四个点：亮起的个数就是蜂窝信号档位。 */
private fun DrawScope.drawLevelDots(level: Int, tint: Color, scale: Float) {
    LEVEL_DOTS.forEachIndexed { index, dot ->
        drawCircle(
            color = tint.copy(alpha = if (index < level) 1f else MUTED_ALPHA),
            radius = dot[2] * scale,
            center = Offset(dot[0] * scale, dot[1] * scale),
        )
    }
}

/** 充电时圈里换成闪电。 */
private fun DrawScope.drawBolt(tint: Color, scale: Float) {
    val path = Path().apply {
        moveTo(62.1f * scale, 2.2f * scale)
        quadraticBezierTo(62.8f * scale, 2.5f * scale, 62.6f * scale, 3.3f * scale)
        lineTo(61.2f * scale, 7.8f * scale)
        lineTo(65.9f * scale, 7.8f * scale)
        quadraticBezierTo(66.9f * scale, 7.8f * scale, 67.3f * scale, 8.6f * scale)
        quadraticBezierTo(67.6f * scale, 9.3f * scale, 67f * scale, 10f * scale)
        lineTo(57f * scale, 21.3f * scale)
        quadraticBezierTo(56.4f * scale, 22f * scale, 55.6f * scale, 21.6f * scale)
        quadraticBezierTo(55f * scale, 21.3f * scale, 55.3f * scale, 20.5f * scale)
        lineTo(57.4f * scale, 14.1f * scale)
        lineTo(52.9f * scale, 14.1f * scale)
        quadraticBezierTo(52f * scale, 14.1f * scale, 51.6f * scale, 13.3f * scale)
        quadraticBezierTo(51.3f * scale, 12.6f * scale, 51.9f * scale, 12f * scale)
        lineTo(61.1f * scale, 2.7f * scale)
        quadraticBezierTo(61.6f * scale, 2.1f * scale, 62.1f * scale, 2.2f * scale)
        close()
    }
    drawPath(path, color = tint)
}

/** 圈顶的电量数字。 */
private fun DrawScope.drawBatteryValue(
    measurer: TextMeasurer,
    percent: Int,
    style: TextStyle,
    scale: Float,
) {
    val layout = measurer.measure(text = percent.toString(), style = style, softWrap = false)
    drawText(
        textLayoutResult = layout,
        topLeft = Offset(
            x = VALUE_CENTER_X * scale - layout.size.width / 2f,
            y = VALUE_BASELINE * scale - layout.firstBaseline,
        ),
    )
}

/** Wi-Fi 中间那个圆点，坐标照抄素材里的路径。 */
private fun wifiDotPath(scale: Float): Path = Path().apply {
    moveTo(59.5f * scale, 69.9f * scale)
    cubicTo(61f * scale, 69.9f * scale, 65.2f * scale, 70.8f * scale, 66.5f * scale, 73f * scale)
    cubicTo(66.7f * scale, 73.8f * scale, 66.7f * scale, 74.3f * scale, 66.5f * scale, 75f * scale)
    cubicTo(63.8f * scale, 78.8f * scale, 61.15f * scale, 80.95f * scale, 59.5f * scale, 80.95f * scale)
    cubicTo(57.85f * scale, 80.95f * scale, 55.2f * scale, 78.8f * scale, 52.5f * scale, 75f * scale)
    cubicTo(52.3f * scale, 74.3f * scale, 52.3f * scale, 73.8f * scale, 52.5f * scale, 73f * scale)
    cubicTo(53.8f * scale, 70.8f * scale, 58f * scale, 69.9f * scale, 59.5f * scale, 69.9f * scale)
    close()
}

/** 素材的画布边长。 */
private const val BOX = 120f

/** 电量环：圆心、半径、线宽与扫过的角度（底部留口的大弧）。 */
private const val RING_CENTER_X = 59.5f
private const val RING_CENTER_Y = 61.49f
private const val RING_RADIUS = 51.5f
private const val RING_STROKE = 8f
private const val RING_START = 148.7f
private const val RING_SWEEP = 242.7f

/** 顶上留的缺口：放数字时 64、放闪电时 50（按弧长换算成角度）。 */
private const val VALUE_GAP_DEGREES = 71.2f
private const val BOLT_GAP_DEGREES = 55.6f

/** 时间的字号（按素材的 120 画布换算）。 */
private const val TIME_FONT_SIZE = 34f

/** 电量数字的位置与字号。 */
private const val VALUE_CENTER_X = 59.5f
private const val VALUE_BASELINE = 24f
private const val VALUE_FONT_SIZE = 32f

/** Wi-Fi 两道弧：圆心 x、圆心 y、半径、起始角、扫过角。 */
private val WIFI_OUTER = floatArrayOf(59.5f, 78.3f, 31f, 227.4f, 85.2f)
private val WIFI_INNER = floatArrayOf(59.5f, 78.89f, 18.5f, 227.5f, 85f)
private const val WIFI_STROKE = 7f

/** 信号柱：左端 x、顶端 y、宽度；底边统一在 [CELLULAR_BASELINE]。 */
private val CELLULAR_BARS = listOf(
    floatArrayOf(39.5f, 67f, 7f),
    floatArrayOf(50.5f, 62f, 7f),
    floatArrayOf(61.5f, 57f, 7f),
    floatArrayOf(72.5f, 52f, 7f),
)
private const val CELLULAR_BASELINE = 78f

/** 制式文字的位置与字号。 */
private const val GENERATION_CENTER_X = 59.5f
private const val GENERATION_BASELINE = 108f
private const val GENERATION_FONT_SIZE = 22f

/** 四个信号点：圆心 x、圆心 y、半径。 */
private val LEVEL_DOTS = listOf(
    floatArrayOf(33f, 104.2f, 5.5f),
    floatArrayOf(50.5f, 111.2f, 5.5f),
    floatArrayOf(68.5f, 111.7f, 5.5f),
    floatArrayOf(86f, 105.8f, 5.5f),
)

/** 信号点一共几档。 */
private const val LEVEL_STEPS = 4

/** 合理的 dBm 取值范围，之外的值当作读不到。 */
private val DBM_RANGE = -140..-30

/** 连上了但读不到档位时按满格画。 */
private const val UNKNOWN_LEVEL = LEVEL_STEPS

/** 没亮起来那一档的透明度。 */
private const val MUTED_ALPHA = 0.3f

/** 电量环空缺部分的透明度。 */
private const val TRACK_ALPHA = 0.22f

/** 充电与低电量时电量环的颜色。 */
private val CHARGING_COLOR = Color(0xFF34C759)
private val CRITICAL_COLOR = Color(0xFFFF453A)


/** 时间、电量与网络状态，跟着系统变化刷新。 */
@Composable
private fun rememberRailStatus(): RailStatus {
    val context = LocalContext.current
    val timeFormat = remember {
        DateFormat.getTimeInstance(DateFormat.SHORT).also { it.isLenient = true }
    }
    var time by remember { mutableStateOf(timeFormat.format(System.currentTimeMillis())) }
    var battery by remember { mutableStateOf(BatteryReading()) }
    var wifiLevel by remember { mutableIntStateOf(0) }
    var cellularLevel by remember { mutableIntStateOf(0) }
    var generation by remember { mutableStateOf<String?>(null) }

    // 秒针不必跟着跳，每半分钟对一次表
    LaunchedEffect(timeFormat) {
        while (true) {
            time = timeFormat.format(System.currentTimeMillis())
            delay(20_000)
        }
    }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context?, intent: Intent?) {
                battery = readBattery(intent)
            }
        }
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        battery = readBattery(context.registerReceiver(receiver, filter))
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }

    // Wi-Fi 与蜂窝各盯一条，连上 Wi-Fi 时移动信号的档位照样能读到
    DisposableEffect(context) {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        if (manager == null) return@DisposableEffect onDispose { }
        val mainHandler = Handler(Looper.getMainLooper())
        val wifiCallback = transportCallback(
            levelOf = { capabilities -> readWifiLevel(context, capabilities) },
            onLevel = { wifiLevel = it },
        )
        val cellularCallback = transportCallback(
            levelOf = { capabilities -> readCellularLevel(context, capabilities) },
            onLevel = { level ->
                cellularLevel = level
                generation = if (level > 0) readGeneration(context) else null
            },
        )
        val wifiRequest = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        val cellularRequest = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .build()
        runCatching {
            manager.registerNetworkCallback(wifiRequest, wifiCallback, mainHandler)
            manager.registerNetworkCallback(cellularRequest, cellularCallback, mainHandler)
        }
        onDispose {
            runCatching { manager.unregisterNetworkCallback(wifiCallback) }
            runCatching { manager.unregisterNetworkCallback(cellularCallback) }
        }
    }

    return RailStatus(
        time = time,
        batteryPercent = battery.percent,
        charging = battery.charging,
        wifiLevel = wifiLevel,
        cellularLevel = cellularLevel,
        cellularGeneration = generation,
    )
}

/** 电量读数，-1 表示读不到。 */
private data class BatteryReading(val percent: Int = -1, val charging: Boolean = false)

private fun readBattery(intent: Intent?): BatteryReading {
    if (intent == null) return BatteryReading()
    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 0)
    if (level < 0 || scale <= 0) return BatteryReading()
    val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
    val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
        status == BatteryManager.BATTERY_STATUS_FULL
    return BatteryReading(
        percent = (level * 100 / scale).coerceIn(0, 100),
        charging = charging,
    )
}

/** 移动数据的制式；没有权限或读不到时返回 null。 */
private fun readGeneration(context: Context): String? = runCatching {
    val telephony = context.getSystemService(TelephonyManager::class.java) ?: return null
    val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        telephony.dataNetworkType
    } else {
        @Suppress("DEPRECATION")
        telephony.networkType
    }
    when (type) {
        TelephonyManager.NETWORK_TYPE_NR -> "5G"
        TelephonyManager.NETWORK_TYPE_LTE,
        TelephonyManager.NETWORK_TYPE_IWLAN,
        -> "4G"
        TelephonyManager.NETWORK_TYPE_HSPAP,
        TelephonyManager.NETWORK_TYPE_HSDPA,
        TelephonyManager.NETWORK_TYPE_HSUPA,
        TelephonyManager.NETWORK_TYPE_UMTS,
        TelephonyManager.NETWORK_TYPE_EVDO_0,
        TelephonyManager.NETWORK_TYPE_EVDO_A,
        TelephonyManager.NETWORK_TYPE_EVDO_B,
        -> "3G"
        TelephonyManager.NETWORK_TYPE_EDGE,
        TelephonyManager.NETWORK_TYPE_GPRS,
        TelephonyManager.NETWORK_TYPE_GSM,
        TelephonyManager.NETWORK_TYPE_CDMA,
        TelephonyManager.NETWORK_TYPE_1xRTT,
        -> "2G"
        else -> null
    }
}.getOrNull()

/** 某类网络的回调：连上就现取一次档位，断了归零。 */
private fun transportCallback(
    levelOf: (NetworkCapabilities) -> Int?,
    onLevel: (Int) -> Unit,
): ConnectivityManager.NetworkCallback = object : ConnectivityManager.NetworkCallback() {
    override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
        onLevel(levelOf(capabilities) ?: UNKNOWN_LEVEL)
    }

    override fun onLost(network: Network) {
        onLevel(0)
    }
}

/** Wi-Fi 的信号档位 1–4，读不到返回 null。 */
private fun readWifiLevel(context: Context, capabilities: NetworkCapabilities): Int? = runCatching {
    val capRssi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        capabilities.signalStrength.takeIf { it in -126..-1 }
    } else {
        null
    }
    @Suppress("DEPRECATION")
    val rssi = capRssi
        ?: context.getSystemService(WifiManager::class.java)?.connectionInfo?.rssi?.takeIf { it in -126..-1 }
        ?: return null
    // calculateSignalLevel 给的是 0..3，换成 1..4 档
    @Suppress("DEPRECATION")
    WifiManager.calculateSignalLevel(rssi, LEVEL_STEPS) + 1
}.getOrNull()

/** 蜂窝的信号档位 0–4，读不到返回 null。 */
private fun readCellularLevel(context: Context, capabilities: NetworkCapabilities): Int? {
    // 4G/5G 的 dBm 是 RSRP，门限比 2G/3G 的 RSSI 低 ~15dB；优先从 TelephonyManager 区分制式
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val primary = runCatching {
            context.getSystemService(TelephonyManager::class.java)
                ?.signalStrength
                ?.cellSignalStrengths
                ?.firstOrNull { it.dbm in DBM_RANGE }
        }.getOrNull()
        if (primary != null) {
            return when (primary) {
                is CellSignalStrengthLte, is CellSignalStrengthNr -> rsrpToLevel(primary.dbm)
                else -> dbmToLevel(primary.dbm)
            }
        }
        val dbm = capabilities.signalStrength
        if (dbm in DBM_RANGE) return dbmToLevel(dbm)
    }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
    return runCatching {
        context.getSystemService(TelephonyManager::class.java)?.signalStrength?.level
    }.getOrNull()?.coerceIn(0, LEVEL_STEPS)
}

/** 2G/3G RSSI（dBm）换成四档。 */
private fun dbmToLevel(dbm: Int): Int = when {
    dbm >= -85 -> 4
    dbm >= -95 -> 3
    dbm >= -105 -> 2
    else -> 1
}

/** 4G/5G RSRP（dBm）换成四档，对齐系统状态栏门限。 */
private fun rsrpToLevel(dbm: Int): Int = when {
    dbm >= -100 -> 4
    dbm >= -110 -> 3
    dbm >= -118 -> 2
    else -> 1
}
