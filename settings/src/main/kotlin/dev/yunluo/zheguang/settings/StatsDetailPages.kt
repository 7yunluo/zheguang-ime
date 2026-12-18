// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.runtime.State
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.yunluo.zheguang.core.DeviceStatsSummary
import dev.yunluo.zheguang.core.DeviceTypingStats
import dev.yunluo.zheguang.core.KeyPair
import dev.yunluo.zheguang.core.KeyboardLayouts
import dev.yunluo.zheguang.core.KeyboardSpec
import dev.yunluo.zheguang.core.TouchOffset
import dev.yunluo.zheguang.core.TouchPoint
import dev.yunluo.zheguang.core.TypingSpeedTier
import dev.yunluo.zheguang.core.TypingStats
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.ChevronBackward
import top.yukonga.miuix.kmp.icon.extended.ChevronForward
import top.yukonga.miuix.kmp.icon.extended.Delete
import top.yukonga.miuix.kmp.icon.extended.Edit
import top.yukonga.miuix.kmp.icon.extended.Notes
import top.yukonga.miuix.kmp.icon.extended.Timer
import top.yukonga.miuix.kmp.icon.extended.Tune
import top.yukonga.miuix.kmp.theme.MiuixTheme

// ───────────────────────────── 今日输入 ─────────────────────────────

/**
 * 「今日输入」二级页：按天回看速度档位、字数、时长、按键与退格。
 *
 * @param refresh 变化时重读统计文件
 * @param twoPane 宽度足够时排成左右两栏
 */
@Composable
internal fun StatsTodayPage(refresh: Int, twoPane: Boolean = false) {
    val context = LocalContext.current
    val today = remember(refresh) { LocalDate.parse(TypingStatsStore.today()) }
    var selectedText by rememberSaveable { mutableStateOf(today.toString()) }
    val selected = LocalDate.parse(selectedText)
    var calendarOpen by rememberSaveable { mutableStateOf(false) }
    var monthText by rememberSaveable { mutableStateOf(YearMonth.from(selected).toString()) }
    val month = YearMonth.parse(monthText)

    val scope = rememberCoroutineScope()
    var localRefresh by remember { mutableIntStateOf(0) }
    var pendingDeleteDevice by remember { mutableStateOf<DeviceStatsSummary?>(null) }

    var recorded by remember { mutableStateOf<List<LocalDate>>(emptyList()) }
    var day by remember { mutableStateOf<TypingStats?>(null) }
    var week by remember { mutableStateOf<List<TypingStats>>(emptyList()) }
    var monthCommitted by remember { mutableStateOf<Map<LocalDate, Int>>(emptyMap()) }
    var deviceSummaries by remember { mutableStateOf<List<DeviceStatsSummary>>(emptyList()) }
    val currentDeviceName = remember(context, refresh, localRefresh) { ZgSettings.deviceName(context) }
    val currentDeviceId = remember(context, refresh, localRefresh) { ZgSettings.deviceId(context) }

    LaunchedEffect(refresh, localRefresh) {
        recorded = withContext(Dispatchers.IO) {
            TypingStatsStore.repository(context).dates().mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }
        }
    }
    // 近 7 天窗口的终点：选中日落在最近 7 天里时窗口钉在今天，更早的日期才让窗口跟着挪
    val weekEnd = if (selected < today.minusDays(6)) selected else today
    LaunchedEffect(selectedText, weekEnd, refresh, localRefresh) {
        val repository = TypingStatsStore.repository(context)
        val (loadedWeek, loadedDay, loadedDevices) = withContext(Dispatchers.IO) {
            val days = (6 downTo 0).map { weekEnd.minusDays(it.toLong()) }
            Triple(
                days.map { repository.read(it.toString()) },
                repository.read(selectedText),
                repository.summarizeDevices(
                    selectedDate = selectedText,
                    todayDate = today.toString(),
                    currentDeviceId = currentDeviceId,
                    currentDeviceName = currentDeviceName,
                ),
            )
        }
        week = loadedWeek
        day = loadedDay
        deviceSummaries = loadedDevices
    }
    LaunchedEffect(monthText, refresh, recorded) {
        val repository = TypingStatsStore.repository(context)
        monthCommitted = withContext(Dispatchers.IO) {
            recorded.filter { YearMonth.from(it) == month }
                .associateWith { repository.read(it.toString()).committed }
        }
    }

    fun select(date: LocalDate) {
        selectedText = date.toString()
        monthText = YearMonth.from(date).toString()
    }

    val previous = recorded.lastOrNull { it < selected }
    val next = recorded.firstOrNull { it > selected && it <= today } ?: today.takeIf { selected < it }

    val calendar: @Composable () -> Unit = {
        MonthCalendar(
            month = month,
            today = today,
            selected = selected,
            committed = monthCommitted,
            earliest = recorded.firstOrNull() ?: today,
            onMonth = { monthText = it.toString() },
            onSelect = {
                select(it)
                if (!twoPane) calendarOpen = false
            },
        )
    }
    // 窄屏月历收在日期条里点开；宽屏常驻在日期卡片里
    val dateBlock: @Composable () -> Unit = {
        SettingsCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            DateBar(
                date = selected,
                today = today,
                expanded = calendarOpen,
                onPrevious = previous?.let { { select(it) } },
                onNext = next?.let { { select(it) } },
                onToggle = if (twoPane) null else ({ calendarOpen = !calendarOpen }),
            )
            if (twoPane) {
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                calendar()
            } else {
                AnimatedVisibility(
                    visible = calendarOpen,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    Column {
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        calendar()
                    }
                }
            }
        }
    }
    val stats = day ?: TypingStats()
    val speedBlock: @Composable () -> Unit = {
        SettingsGroup(title = "输入速度") {
            SpeedCard(stats = stats, dateKey = selectedText, sceneHeight = if (twoPane) 96.dp else 124.dp)
        }
    }
    val weekBlock: @Composable () -> Unit = {
        SettingsGroup(title = "近 7 天") {
            WeekBars(
                days = week,
                selected = selected,
                today = today,
                onSelect = { select(it) },
                chartHeight = if (twoPane) 104.dp else 132.dp,
            )
        }
    }
    val metricBlock: @Composable () -> Unit = {
        DayMetrics(stats = stats, dateKey = selectedText)
    }
    val devicesBlock: @Composable () -> Unit = {
        if (deviceSummaries.size > 1) {
            DeviceStatsSection(
                summaries = deviceSummaries,
                currentDeviceId = currentDeviceId,
                currentDeviceName = currentDeviceName,
                onRequestDelete = { target -> pendingDeleteDevice = target },
            )
        }
    }

    if (twoPane) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val threeColumns = maxWidth >= THREE_COLUMN_MIN_WIDTH
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(TWO_PANE_GAP),
                verticalAlignment = Alignment.Top,
            ) {
                if (threeColumns) {
                    Column(modifier = Modifier.weight(1f)) {
                        SmallTitle(text = "日历")
                        dateBlock()
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        speedBlock()
                        weekBlock()
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        metricBlock()
                        devicesBlock()
                    }
                } else {
                    Column(modifier = Modifier.weight(1f)) {
                        SmallTitle(text = "日历")
                        dateBlock()
                        speedBlock()
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        metricBlock()
                        weekBlock()
                        devicesBlock()
                    }
                }
            }
        }
    } else {
        dateBlock()
        speedBlock()
        metricBlock()
        weekBlock()
        devicesBlock()
    }
    StatsFootnote("速度只算按键之间的有效时长，停手超过 2 秒的部分不计")

    val deleteTarget = pendingDeleteDevice
    if (deleteTarget != null) {
        CenteredDialog(
            show = true,
            title = "删除设备统计",
            summary = "确认移除设备「${deleteTarget.device}」（累计 ${deleteTarget.total.committed} 字）的分设备统计记录？仅删除该设备在统计列表中的记录，不影响你的总输入字数与输入等级。",
            onDismissRequest = { pendingDeleteDevice = null },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(text = "取消", onClick = { pendingDeleteDevice = null })
                TextButton(
                    text = "删除",
                    colors = ButtonDefaults.textButtonColors(
                        color = MiuixTheme.colorScheme.errorContainer,
                        textColor = MiuixTheme.colorScheme.onErrorContainer,
                    ),
                    onClick = {
                        pendingDeleteDevice = null
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                TypingStatsStore.repository(context).deleteDevice(
                                    deviceName = deleteTarget.device,
                                    deviceId = deleteTarget.deviceId,
                                )
                            }
                            localRefresh++
                            Toast.makeText(context, "已删除设备「${deleteTarget.device}」的统计记录", Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            }
        }
    }
}

private fun deviceSummaryKey(item: DeviceStatsSummary): String =
    if (item.deviceId.isNotEmpty()) "id:${item.deviceId}" else "name:${item.device}"

private fun isCurrentDeviceSummary(
    item: DeviceStatsSummary,
    currentDeviceId: String,
    currentDeviceName: String,
): Boolean = if (currentDeviceId.isNotEmpty()) {
    item.deviceId == currentDeviceId
} else {
    item.device == currentDeviceName
}

/**
 * 「按设备统计」分组：仅在用户有 ≥ 2 台设备的数据时显示。
 *
 * 列出每台设备最近的打字速度、当天/近 7 天/累计打字数量，点选任意设备可展开看该设备的完整明细，非本机设备支持删除。
 */
@Composable
private fun DeviceStatsSection(
    summaries: List<DeviceStatsSummary>,
    currentDeviceId: String,
    currentDeviceName: String,
    onRequestDelete: (DeviceStatsSummary) -> Unit,
) {
    var selectedDevice by rememberSaveable { mutableStateOf("") }
    val activeDevice = remember(summaries, selectedDevice, currentDeviceId, currentDeviceName) {
        summaries.firstOrNull { deviceSummaryKey(it) == selectedDevice }
            ?: summaries.firstOrNull { isCurrentDeviceSummary(it, currentDeviceId, currentDeviceName) }
            ?: summaries.first()
    }
    val maxTotalCommitted = remember(summaries) {
        summaries.maxOfOrNull { it.total.committed }?.coerceAtLeast(1) ?: 1
    }
    val primary = MiuixTheme.colorScheme.primary

    SettingsGroup(title = "按设备统计") {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            summaries.forEachIndexed { index, item ->
                if (index > 0) {
                    HorizontalDivider()
                }
                val itemKey = deviceSummaryKey(item)
                val activeKey = deviceSummaryKey(activeDevice)
                val isSelected = itemKey == activeKey
                val isCurrentDevice = isCurrentDeviceSummary(item, currentDeviceId, currentDeviceName)
                val speed = item.recentCharsPerMinute
                val tier = TypingSpeedTier.of(speed)
                val ratio = (item.total.committed.toFloat() / maxTotalCommitted).coerceIn(0f, 1f)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (isSelected) {
                                primary.copy(alpha = 0.08f)
                            } else {
                                Color.Transparent
                            },
                        )
                        .clickable { selectedDevice = itemKey }
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = item.device,
                                style = MiuixTheme.textStyles.body1,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isSelected) primary else MiuixTheme.colorScheme.onBackground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (isCurrentDevice) {
                                Spacer(modifier = Modifier.width(6.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(primary.copy(alpha = 0.14f))
                                        .padding(horizontal = 7.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        text = "本机",
                                        style = MiuixTheme.textStyles.footnote2,
                                        fontWeight = FontWeight.SemiBold,
                                        color = primary,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (speed > 0) "$speed 字/分 · ${tier.title}" else "暂无速度",
                            style = MiuixTheme.textStyles.footnote1,
                            fontWeight = FontWeight.SemiBold,
                            color = if (speed > 0) primary else MiuixTheme.colorScheme.onBackgroundVariant,
                            maxLines = 1,
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(MiuixTheme.colorScheme.surfaceContainerHighest),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(ratio.coerceAtLeast(0.04f))
                                .clip(RoundedCornerShape(3.dp))
                                .background(primary),
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "当天 ${item.selectedDay.committed} 字 · 近 7 天 ${item.recent7Days.committed} 字",
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onBackgroundVariant,
                        )
                        Text(
                            text = "累计 ${item.total.committed} 字",
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onBackgroundVariant,
                        )
                    }
                }
            }
        }
        GroupDivider()
        val activeIsCurrent = isCurrentDeviceSummary(activeDevice, currentDeviceId, currentDeviceName)
        DeviceDetailBlock(
            summary = activeDevice,
            canDelete = !activeIsCurrent,
            onDelete = { onRequestDelete(activeDevice) },
        )
    }
}

@Composable
private fun DeviceDetailBlock(
    summary: DeviceStatsSummary,
    canDelete: Boolean,
    onDelete: () -> Unit,
) {
    val speed = summary.recentCharsPerMinute
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "${summary.device} · 详情",
                style = MiuixTheme.textStyles.body2,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (canDelete) {
                Spacer(modifier = Modifier.width(8.dp))
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(MiuixTheme.colorScheme.errorContainer.copy(alpha = 0.72f))
                        .clickable(onClick = onDelete)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = MiuixIcons.Delete,
                        contentDescription = "删除设备统计",
                        tint = MiuixTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "删除",
                        style = MiuixTheme.textStyles.footnote1,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onErrorContainer,
                    )
                }
            }
        }
        DeviceDetailLine(
            label = "打字速度",
            value = if (speed > 0) "$speed 字/分" else "暂未计算",
        )
        DeviceDetailLine(label = "当天", value = deviceDayValue(summary.selectedDay))
        DeviceDetailLine(label = "近 7 天", value = deviceDayValue(summary.recent7Days))
        DeviceDetailLine(label = "近 30 天", value = deviceDayValue(summary.recent30Days))
    }
}

/** 一段时间的「字数 · 速度」写法，算不出速度时只写字数。 */
private fun deviceDayValue(day: DeviceTypingStats): String =
    if (day.charsPerMinute > 0) {
        "${day.committed} 字 · ${day.charsPerMinute} 字/分"
    } else {
        "${day.committed} 字"
    }

@Composable
private fun DeviceDetailLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
            maxLines = 1,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            style = MiuixTheme.textStyles.footnote1,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onBackground,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

/** 日期条：前后翻到有记录的日子，点中间展开月历。 */
@Composable
private fun DateBar(
    date: LocalDate,
    today: LocalDate,
    expanded: Boolean,
    onPrevious: (() -> Unit)?,
    onNext: (() -> Unit)?,
    onToggle: (() -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(DATE_BAR_HEIGHT)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StepButton(MiuixIcons.ChevronBackward, "前一天有记录的日子", onPrevious)
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .clip(RoundedCornerShape(12.dp))
                .then(if (onToggle != null) Modifier.clickable(onClick = onToggle) else Modifier),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "${date.monthValue}月${date.dayOfMonth}日 ${weekdayName(date.dayOfWeek)}",
                    style = MiuixTheme.textStyles.body1,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onBackground,
                )
                if (onToggle != null) {
                    Icon(
                        imageVector = MiuixIcons.ChevronForward,
                        contentDescription = if (expanded) "收起月历" else "展开月历",
                        modifier = Modifier.padding(start = 4.dp).size(14.dp).rotate(if (expanded) -90f else 90f),
                        tint = MiuixTheme.colorScheme.onBackgroundVariant,
                    )
                }
            }
            Text(
                text = relativeDay(date, today),
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onBackgroundVariant,
            )
        }
        StepButton(MiuixIcons.ChevronForward, "后一天有记录的日子", onNext)
    }
}

@Composable
private fun StepButton(icon: ImageVector, description: String, onClick: (() -> Unit)?) {
    IconButton(
        onClick = { onClick?.invoke() },
        enabled = onClick != null,
        modifier = Modifier.alpha(if (onClick != null) 1f else 0.3f),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            modifier = Modifier.size(20.dp),
            tint = MiuixTheme.colorScheme.onBackground,
        )
    }
}

/** 月历：有记录的日子按当天字数上色，点一下跳过去。 */
@Composable
private fun MonthCalendar(
    month: YearMonth,
    today: LocalDate,
    selected: LocalDate,
    committed: Map<LocalDate, Int>,
    earliest: LocalDate,
    onMonth: (YearMonth) -> Unit,
    onSelect: (LocalDate) -> Unit,
) {
    val base = MiuixTheme.colorScheme.surfaceContainerHighest
    val hot = MiuixTheme.colorScheme.primary
    val max = committed.values.maxOrNull() ?: 0
    val canPrevious = month > YearMonth.from(earliest)
    val canNext = month < YearMonth.from(today)
    Column(modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().height(44.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StepButton(MiuixIcons.ChevronBackward, "上个月", if (canPrevious) ({ onMonth(month.minusMonths(1)) }) else null)
            Text(
                text = "${month.year}年${month.monthValue}月",
                style = MiuixTheme.textStyles.body2,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
            StepButton(MiuixIcons.ChevronForward, "下个月", if (canNext) ({ onMonth(month.plusMonths(1)) }) else null)
        }
        Row(modifier = Modifier.fillMaxWidth()) {
            for (dow in DayOfWeek.entries) {
                Text(
                    text = weekdayShort(dow),
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onBackgroundVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f).padding(vertical = 4.dp),
                )
            }
        }
        // 周一开头，1 号前面补空格
        val lead = month.atDay(1).dayOfWeek.value - 1
        val cells = lead + month.lengthOfMonth()
        val rows = (cells + 6) / 7
        for (row in 0 until rows) {
            Row(modifier = Modifier.fillMaxWidth()) {
                for (col in 0 until 7) {
                    val dayNumber = row * 7 + col - lead + 1
                    Box(modifier = Modifier.weight(1f).aspectRatio(1f), contentAlignment = Alignment.Center) {
                        if (dayNumber in 1..month.lengthOfMonth()) {
                            val date = month.atDay(dayNumber)
                            CalendarDay(
                                date = date,
                                count = committed[date],
                                max = max,
                                isToday = date == today,
                                isSelected = date == selected,
                                enabled = date == today || committed.containsKey(date),
                                base = base,
                                hot = hot,
                                onClick = { onSelect(date) },
                            )
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "颜色越深当天输入越多，有记录的日子才能点",
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

@Composable
private fun CalendarDay(
    date: LocalDate,
    count: Int?,
    max: Int,
    isToday: Boolean,
    isSelected: Boolean,
    enabled: Boolean,
    base: Color,
    hot: Color,
    onClick: () -> Unit,
) {
    val ratio = if (count == null || max <= 0) 0f else (count.toFloat() / max).coerceIn(0f, 1f)
    // 有记录的日子只做浅色深浅，选中日用实心主色，两者一眼分得开
    val fill = when {
        isSelected -> hot
        count != null -> lerp(base, hot, 0.08f + 0.27f * ratio)
        else -> Color.Transparent
    }
    val textColor = when {
        isSelected -> MiuixTheme.colorScheme.onPrimary
        enabled -> MiuixTheme.colorScheme.onBackground
        else -> MiuixTheme.colorScheme.onBackgroundVariant.copy(alpha = 0.5f)
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(3.dp)
            .clip(CircleShape)
            .background(fill)
            .then(
                if (isToday && !isSelected) Modifier.border(1.5.dp, hot, CircleShape) else Modifier,
            )
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = date.dayOfMonth.toString(),
            fontSize = 13.sp,
            maxLines = 1,
            fontWeight = if (isSelected || isToday) FontWeight.Bold else FontWeight.Normal,
            color = textColor,
        )
    }
}

/** 速度卡：一束光按档位的节奏横穿画面，下面是速度数字与档位。 */
@Composable
private fun SpeedCard(stats: TypingStats, dateKey: String, sceneHeight: Dp) {
    val speed = stats.charsPerMinute
    val tier = TypingSpeedTier.of(speed)
    val hasSpeed = speed > 0
    Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
        SpeedScene(
            tier = tier,
            moving = hasSpeed,
            modifier = Modifier
                .fillMaxWidth()
                .height(sceneHeight)
                .clip(RoundedCornerShape(14.dp)),
        )
        Spacer(modifier = Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    CountUpText(
                        value = speed.toFloat(),
                        key = dateKey,
                        format = { it.roundToInt().toString() },
                        fontSize = 34.sp,
                    )
                    Text(
                        text = "字/分",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onBackgroundVariant,
                        modifier = Modifier.padding(start = 4.dp, bottom = 7.dp),
                    )
                }
                Text(
                    text = when {
                        stats.isEmpty -> "这天没有输入记录"
                        !hasSpeed -> "打字时间太短，还算不出速度"
                        tier.next != null -> "再快 ${tier.next!!.minCharsPerMinute - speed} 字/分升到「${tier.next!!.title}」"
                        else -> "已经是最高一档"
                    },
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onBackgroundVariant,
                )
            }
            if (hasSpeed) TierBadge(tier)
        }
    }
}

/** 档位徽章。 */
@Composable
private fun TierBadge(tier: TypingSpeedTier) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.14f))
            .padding(horizontal = 14.dp, vertical = 6.dp),
    ) {
        Text(
            text = tier.title,
            style = MiuixTheme.textStyles.body2,
            fontWeight = FontWeight.Bold,
            color = MiuixTheme.colorScheme.primary,
        )
    }
}

/** 各档位的动画参数：穿过画面的时长、光尾长度、背景星点拉成的流线长度。 */
private class TierMotion(val crossMs: Int, val trailDp: Float, val streakDp: Float, val beams: Int)

private fun motionOf(tier: TypingSpeedTier): TierMotion = when (tier) {
    TypingSpeedTier.GLIMMER -> TierMotion(9_000, 14f, 0f, 1)
    TypingSpeedTier.FIREFLY -> TierMotion(6_000, 36f, 0f, 1)
    TypingSpeedTier.BREEZE -> TierMotion(3_800, 64f, 6f, 1)
    TypingSpeedTier.LIGHTNING -> TierMotion(2_400, 96f, 14f, 2)
    TypingSpeedTier.LIGHTSPEED -> TierMotion(1_400, 140f, 26f, 3)
}

/** 速度动画：星点背景 + 地面虚线 + 一束带光尾的光，越快光尾越长、穿过越快。 */
@Composable
private fun SpeedScene(tier: TypingSpeedTier, moving: Boolean, modifier: Modifier = Modifier) {
    val primary = MiuixTheme.colorScheme.primary
    val ink = MiuixTheme.colorScheme.onBackgroundVariant
    val motion = motionOf(tier)
    val active = moving && LocalTabActive.current
    // 静止或离屏时不建循环动画，避免空转帧回调
    val progress = if (active) {
        key(tier) {
            val transition = rememberInfiniteTransition(label = "speedScene")
            transition.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(motion.crossMs, easing = LinearEasing), RepeatMode.Restart),
                label = "speedProgress",
            )
        }
    } else {
        null
    }
    SpeedCanvas(motion, progress, primary, ink, modifier)
}

@Composable
private fun SpeedCanvas(
    motion: TierMotion,
    progress: State<Float>?,
    primary: Color,
    ink: Color,
    modifier: Modifier,
) {
    val stars = remember { sceneStars() }
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val t = progress?.value ?: 0.5f
        drawRect(
            Brush.verticalGradient(
                listOf(primary.copy(alpha = 0.16f), primary.copy(alpha = 0.03f)),
            ),
        )
        // 星点往左漂，快档拉成流线
        val streak = motion.streakDp.dp.toPx()
        for (star in stars) {
            val drift = if (progress == null) 0f else t * w * star.depth
            var x = (star.x * w - drift) % w
            if (x < 0f) x += w
            val y = star.y * h * 0.7f
            val alpha = 0.18f + 0.35f * star.depth
            if (streak > 0f) {
                drawLine(
                    color = ink.copy(alpha = alpha),
                    start = Offset(x, y),
                    end = Offset(x + streak * star.depth, y),
                    strokeWidth = 1.2.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            } else {
                drawCircle(ink.copy(alpha = alpha), radius = (0.8f + 1.2f * star.depth).dp.toPx(), center = Offset(x, y))
            }
        }
        // 地面虚线跟着往左走
        val groundY = h * 0.8f
        val dash = 10.dp.toPx()
        val gap = 8.dp.toPx()
        drawLine(
            color = ink.copy(alpha = 0.28f),
            start = Offset(0f, groundY),
            end = Offset(w, groundY),
            strokeWidth = 1.5.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, gap), phase = t * (dash + gap) * 12f),
        )
        // 光束：光尾渐隐 + 光晕 + 光核
        val head = 6.dp.toPx()
        val trail = motion.trailDp.dp.toPx()
        val span = w + trail + head * 4f
        val x = if (progress == null) w / 2f else -head * 2f + t * span
        val baseY = h * 0.52f
        val spacing = 12.dp.toPx()
        for (beam in 0 until motion.beams) {
            val offset = (beam - (motion.beams - 1) / 2f) * spacing
            val y = baseY + offset
            val scale = if (beam == (motion.beams - 1) / 2 || motion.beams == 1) 1f else 0.6f
            val bx = x - abs(offset) * 1.4f
            if (trail > 0f) {
                drawLine(
                    brush = Brush.horizontalGradient(
                        listOf(primary.copy(alpha = 0f), primary.copy(alpha = 0.75f * scale)),
                        startX = bx - trail * scale,
                        endX = bx,
                    ),
                    start = Offset(bx - trail * scale, y),
                    end = Offset(bx, y),
                    strokeWidth = head * 1.5f * scale,
                    cap = StrokeCap.Round,
                )
            }
            drawCircle(primary.copy(alpha = 0.22f * scale), radius = head * 2.4f * scale, center = Offset(bx, y))
            drawCircle(primary.copy(alpha = if (progress == null) 0.45f else 1f), radius = head * scale, center = Offset(bx, y))
            drawCircle(Color.White.copy(alpha = 0.7f * scale), radius = head * 0.4f * scale, center = Offset(bx, y))
        }
    }
}

private class SceneStar(val x: Float, val y: Float, val depth: Float)

/** 固定种子的星点，位置每次进页都一样。 */
private fun sceneStars(): List<SceneStar> {
    var seed = 0x2F6E2B1
    fun next(): Float {
        seed = seed * 1103515245 + 12345
        return ((seed ushr 8) and 0xFFFF) / 65535f
    }
    return List(22) { SceneStar(next(), next(), 0.25f + 0.75f * next()) }
}

/** 当天的各项数字：字数、时长两张小卡，按键、退格、平均上屏三行。 */
@Composable
private fun DayMetrics(stats: TypingStats, dateKey: String) {
    SmallTitle(text = "当天数据")
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MetricTile(
            icon = MiuixIcons.Notes,
            label = "输入字数",
            value = stats.committed.toFloat(),
            dateKey = dateKey,
            unit = "字",
            modifier = Modifier.weight(1f),
        )
        val (time, unit, digits) = durationParts(stats.typingMs)
        MetricTile(
            icon = MiuixIcons.Timer,
            label = "输入时长",
            value = time,
            dateKey = dateKey,
            unit = unit,
            digits = digits,
            modifier = Modifier.weight(1f),
        )
    }
    SettingsCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        MetricRow(
            icon = MiuixIcons.Tune,
            label = "按键次数",
            value = stats.keystrokes.toFloat(),
            dateKey = dateKey,
            unit = "次",
        )
        GroupDivider()
        MetricRow(
            icon = MiuixIcons.Delete,
            label = "退格次数",
            value = stats.deletes.toFloat(),
            dateKey = dateKey,
            unit = "次",
            note = if (stats.keystrokes > 0) "占按键 ${(stats.deleteRatio * 100).roundToInt()}%" else null,
        )
        GroupDivider()
        MetricRow(
            icon = MiuixIcons.Edit,
            label = "平均每次上屏",
            value = stats.charsPerCommit,
            dateKey = dateKey,
            unit = "字",
            digits = 1,
            note = if (stats.commits > 0) "共上屏 ${stats.commits} 次" else "这天还没有上屏次数的记录",
            missing = stats.commits <= 0,
        )
    }
    SettingsGroup(title = "当天常用词") {
        DayWords(stats.topWords(DAY_WORDS))
    }
}

/** 当天输入最多的词，按次数排成一排标签。 */
@Composable
private fun DayWords(words: List<Pair<String, Int>>) {
    if (words.isEmpty()) {
        Text(
            text = "这天没有记录输入词",
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
            modifier = Modifier.padding(16.dp),
        )
        return
    }
    val primary = MiuixTheme.colorScheme.primary
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        words.forEachIndexed { index, (word, count) ->
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(primary.copy(alpha = if (index == 0) 0.18f else 0.09f))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = word,
                    style = MiuixTheme.textStyles.footnote1,
                    fontWeight = if (index == 0) FontWeight.Bold else FontWeight.Normal,
                    color = MiuixTheme.colorScheme.onBackground,
                    maxLines = 1,
                )
                Text(
                    text = " $count",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onBackgroundVariant,
                )
            }
        }
    }
}

/** 半宽小卡：图标、标签、大数字。 */
@Composable
private fun MetricTile(
    icon: ImageVector,
    label: String,
    value: Float,
    dateKey: String,
    unit: String,
    modifier: Modifier = Modifier,
    digits: Int = 0,
) {
    SettingsCard(modifier = modifier) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MiuixTheme.colorScheme.primary,
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = label,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onBackgroundVariant,
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                CountUpText(value = value, key = dateKey, format = { formatNumber(it, digits) }, fontSize = 26.sp)
                Text(
                    text = unit,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onBackgroundVariant,
                    modifier = Modifier.padding(start = 3.dp, bottom = 5.dp),
                )
            }
        }
    }
}

/** 整宽一行：图标、标签与备注、右侧数字。 */
@Composable
private fun MetricRow(
    icon: ImageVector,
    label: String,
    value: Float,
    dateKey: String,
    unit: String,
    digits: Int = 0,
    note: String? = null,
    missing: Boolean = false,
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingIcon(icon)
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MiuixTheme.textStyles.body1,
                color = MiuixTheme.colorScheme.onBackground,
            )
            if (note != null) {
                Text(
                    text = note,
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onBackgroundVariant,
                )
            }
        }
        CountUpText(
            value = value,
            key = dateKey,
            format = { if (missing) "—" else formatNumber(it, digits) },
            fontSize = 22.sp,
        )
        if (!missing) Text(
            text = unit,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
            modifier = Modifier.padding(start = 3.dp, top = 6.dp),
        )
    }
}

/** 近 7 天字数柱状图，点柱子跳到那天。 */
@Composable
private fun WeekBars(
    days: List<TypingStats>,
    selected: LocalDate,
    today: LocalDate,
    onSelect: (LocalDate) -> Unit,
    chartHeight: Dp,
) {
    val primary = MiuixTheme.colorScheme.primary
    val track = MiuixTheme.colorScheme.surfaceContainerHighest
    val max = days.maxOfOrNull { it.committed } ?: 0
    val total = days.sumOf { it.committed }
    Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().height(chartHeight),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            for (stats in days) {
                val date = runCatching { LocalDate.parse(stats.date) }.getOrNull() ?: continue
                val isSelected = date == selected
                val ratio = if (max <= 0) 0f else stats.committed.toFloat() / max
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(8.dp))
                        .then(if (!stats.isEmpty || date == today) Modifier.clickable { onSelect(date) } else Modifier),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Bottom,
                ) {
                    // 只给选中那天标数字
                    Text(
                        text = if (isSelected) stats.committed.toString() else "",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onBackground,
                        maxLines = 1,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.62f)
                            .weight(1f, fill = false)
                            .fillMaxHeight(ratio.coerceAtLeast(0.02f))
                            .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                            .background(
                                when {
                                    stats.isEmpty -> track
                                    isSelected -> primary
                                    else -> primary.copy(alpha = 0.35f)
                                },
                            ),
                    )
                }
            }
        }
        HorizontalDivider(modifier = Modifier.padding(bottom = 6.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (stats in days) {
                val date = runCatching { LocalDate.parse(stats.date) }.getOrNull() ?: continue
                Text(
                    text = if (date == today) "今天" else weekdayName(date.dayOfWeek),
                    fontSize = 11.sp,
                    fontWeight = if (date == selected) FontWeight.Bold else FontWeight.Normal,
                    color = if (date == selected) {
                        MiuixTheme.colorScheme.onBackground
                    } else {
                        MiuixTheme.colorScheme.onBackgroundVariant
                    },
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                )
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = "7 天共输入 $total 字，日均 ${(total / 7f).roundToInt()} 字",
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
        )
    }
}

// ───────────────────────────── 输入分析 ─────────────────────────────

/** 统计二级页可选的时间范围，输入分析与输入词可视化共用。 */
private enum class StatsRange(val title: String, val days: Long) {
    TODAY("今天", 1),
    WEEK("近 7 天", 7),
    MONTH("近 30 天", 30),
}

/**
 * 「输入分析」二级页：按键热力图、按键落点、常见改错。
 *
 * @param refresh 变化时重读统计文件
 * @param twoPane 宽度足够时排成左右两栏
 */
@Composable
internal fun StatsAnalysisPage(model: SettingsModel, refresh: Int, twoPane: Boolean = false) {
    val context = LocalContext.current
    var rangeIndex by rememberSaveable { mutableIntStateOf(0) }
    val range = StatsRange.entries[rangeIndex]
    var stats by remember { mutableStateOf(TypingStats()) }
    var selectedKey by rememberSaveable { mutableStateOf<String?>(null) }
    val nine = model.state.inputLayout == "nine"
    val spec = remember(nine) {
        if (nine) {
            KeyboardLayouts.nineKey(chinese = true, showToolbar = false)
        } else {
            KeyboardLayouts.qwerty(chinese = true, showToolbar = false)
        }
    }

    LaunchedEffect(rangeIndex, refresh) {
        stats = loadRangeStats(context, range.days)
    }

    fun toggle(name: String) {
        selectedKey = if (selectedKey == name) null else name
    }

    val tabs: @Composable () -> Unit = {
        SegmentedPills(
            options = StatsRange.entries.map { it.title },
            selectedIndex = rangeIndex,
            onSelect = { rangeIndex = it },
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            fill = !twoPane,
        )
    }
    val heatmap: @Composable () -> Unit = {
        SettingsGroup(title = "按键热力图") {
            Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                KeyboardHeatmap(
                    spec = spec,
                    stats = stats,
                    keyHeight = 34.dp,
                    selected = selectedKey,
                    onKeyClick = ::toggle,
                )
                Spacer(modifier = Modifier.height(12.dp))
                HeatLegend(keystrokes = stats.keystrokes)
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = keyInfo(stats, selectedKey),
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onBackground,
                )
            }
        }
    }
    val touches: @Composable () -> Unit = {
        SettingsGroup(title = "按键落点") {
            TouchMapCard(spec = spec, stats = stats, selected = selectedKey, onSelect = ::toggle)
        }
    }
    val typos: @Composable () -> Unit = {
        SettingsGroup(title = "常见改错") {
            TypoList(stats.topTypos())
        }
    }
    val ranking: @Composable () -> Unit = {
        SettingsGroup(title = "按键排行") {
            KeyRanking(stats.topKeys(RANKING_KEYS), stats.keystrokes, selectedKey, ::toggle)
        }
    }

    tabs()
    if (twoPane) {
        // 两张键盘图并排对照，下面一行是改错与排行
        for (pair in listOf(heatmap to touches, typos to ranking)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(TWO_PANE_GAP),
                verticalAlignment = Alignment.Top,
            ) {
                Column(modifier = Modifier.weight(1f)) { pair.first() }
                Column(modifier = Modifier.weight(1f)) { pair.second() }
            }
        }
    } else {
        heatmap()
        touches()
        typos()
        ranking()
    }
    StatsFootnote("点热力图或落点图上的键只看这个键，再点一次取消")
}

/** 热力图下方的说明：选中键的次数与名次，没选时列出最常按的键。 */
private fun keyInfo(stats: TypingStats, selected: String?): String {
    if (stats.keystrokes <= 0) return "这段时间没有按键记录"
    if (selected == null) {
        val top = stats.topKeys(3)
        return "最常按：" + top.joinToString("、") { (name, count) -> "$name $count 次" }
    }
    val count = stats.keyCounts[selected] ?: 0
    if (count <= 0) return "$selected：这段时间没按过"
    val rank = stats.topKeys().indexOfFirst { it.first == selected } + 1
    val share = count * 100f / stats.keystrokes
    val shareText = if (share < 1f) "不到 1%" else "${share.roundToInt()}%"
    return "$selected：$count 次，占全部按键 $shareText" + if (rank > 0) "，排第 $rank" else ""
}

/** 落点图：键盘轮廓上画出每次按键在键内的位置。 */
@Composable
private fun TouchMapCard(
    spec: KeyboardSpec,
    stats: TypingStats,
    selected: String?,
    onSelect: (String) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
        // 没有落点时也画出键盘轮廓，和旁边的热力图对齐
        TouchMap(spec = spec, touches = stats.touches, selected = selected, onSelect = onSelect)
        Spacer(modifier = Modifier.height(12.dp))
        if (stats.touches.isEmpty()) {
            Text(
                text = "还没有落点记录",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onBackground,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "字母键和九键数字键按下的位置会记在这里",
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onBackgroundVariant,
            )
            return@Column
        }
        val offset = if (selected != null) stats.touchOffset(selected) else stats.overallTouchOffset()
        Text(
            text = when {
                offset == null -> "$selected：这段时间没有落点记录"
                selected != null -> "$selected：${offsetText(offset)}（${offset.samples} 次）"
                else -> "整体：${offsetText(offset)}（共 ${offset.samples} 个落点）"
            },
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onBackground,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = "每个点是一次按下的位置，十字是平均落点；每个键只留最近的落点",
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
        )
    }
}

/** 落点偏移的文字描述，偏移不到键宽 3% 的方向算居中。 */
private fun offsetText(offset: TouchOffset): String {
    fun part(value: Float, negative: String, positive: String): String? {
        val percent = (abs(value) * 100).roundToInt()
        if (percent < 3) return null
        return "偏${if (value < 0) negative else positive} $percent%"
    }
    val parts = listOfNotNull(part(offset.dx, "左", "右"), part(offset.dy, "上", "下"))
    return if (parts.isEmpty()) "落点很居中" else "落点" + parts.joinToString("、")
}

@Composable
private fun TouchMap(
    spec: KeyboardSpec,
    touches: Map<String, List<TouchPoint>>,
    selected: String?,
    onSelect: (String) -> Unit,
) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val keyColor = MiuixTheme.colorScheme.surfaceContainerHighest
    val dotColor = MiuixTheme.colorScheme.primary
    val labelColor = MiuixTheme.colorScheme.onBackgroundVariant
    val markColor = MiuixTheme.colorScheme.onBackground
    val rows = remember(spec) { spec.rows.map { row -> row.filter { it.label.isNotEmpty() } }.filter { it.isNotEmpty() } }
    val rowHeight = 34.dp
    val gap = 4.dp
    val height = rowHeight * rows.size + gap * (rows.size - 1).coerceAtLeast(0)
    BoxWithConstraints(modifier = Modifier.fillMaxWidth().height(height)) {
        val widthPx = with(density) { maxWidth.toPx() }
        val rowPx = with(density) { rowHeight.toPx() }
        val gapPx = with(density) { gap.toPx() }
        // 与热力图同样按行等分宽度，键位一一对应
        val cells = remember(rows, widthPx) {
            buildList {
                rows.forEachIndexed { r, row ->
                    val total = row.sumOf { it.weight.toDouble() }.toFloat()
                    val usable = widthPx - gapPx * (row.size - 1)
                    var x = 0f
                    val top = r * (rowPx + gapPx)
                    for (key in row) {
                        val w = usable * key.weight / total
                        add(TouchCell(statsKeyName(key), keyDisplay(key), Rect(x, top, x + w, top + rowPx)))
                        x += w + gapPx
                    }
                }
            }
        }
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(height)
                .pointerInput(cells) {
                    detectTapGestures { tap ->
                        cells.firstOrNull { it.rect.contains(tap) }?.let { onSelect(it.name) }
                    }
                },
        ) {
            val corner = CornerRadius(7.dp.toPx())
            val dot = 2.2.dp.toPx()
            val labelStyle = TextStyle(fontSize = 10.sp, color = labelColor.copy(alpha = 0.55f))
            for (cell in cells) {
                val isSelected = cell.name == selected
                drawRoundRect(
                    color = if (isSelected) dotColor.copy(alpha = 0.12f) else keyColor,
                    topLeft = cell.rect.topLeft,
                    size = cell.rect.size,
                    cornerRadius = corner,
                )
                if (isSelected) {
                    drawRoundRect(
                        color = dotColor,
                        topLeft = cell.rect.topLeft,
                        size = cell.rect.size,
                        cornerRadius = corner,
                        style = Stroke(width = 1.5.dp.toPx()),
                    )
                }
                val layout = measurer.measure(cell.display, labelStyle)
                drawText(
                    layout,
                    topLeft = Offset(
                        cell.rect.center.x - layout.size.width / 2f,
                        cell.rect.top + 2.dp.toPx(),
                    ),
                )
            }
            for (cell in cells) {
                val points = touches[cell.name] ?: continue
                val alpha = when {
                    selected == null -> 0.5f
                    cell.name == selected -> 0.9f
                    else -> 0.1f
                }
                for (point in points) {
                    drawCircle(
                        color = dotColor.copy(alpha = alpha),
                        radius = dot,
                        center = Offset(
                            cell.rect.left + cell.rect.width * point.x / TouchPoint.SCALE,
                            cell.rect.top + cell.rect.height * point.y / TouchPoint.SCALE,
                        ),
                    )
                }
                // 选中键标出平均落点
                if (cell.name == selected) {
                    val half = TouchPoint.SCALE / 2f
                    val ax = points.sumOf { it.x - half.toDouble() }.toFloat() / points.size + half
                    val ay = points.sumOf { it.y - half.toDouble() }.toFloat() / points.size + half
                    val center = Offset(
                        cell.rect.left + cell.rect.width * ax / TouchPoint.SCALE,
                        cell.rect.top + cell.rect.height * ay / TouchPoint.SCALE,
                    )
                    val arm = 5.dp.toPx()
                    val stroke = 1.5.dp.toPx()
                    drawLine(markColor, center - Offset(arm, 0f), center + Offset(arm, 0f), stroke)
                    drawLine(markColor, center - Offset(0f, arm), center + Offset(0f, arm), stroke)
                }
            }
        }
    }
}

private class TouchCell(val name: String, val display: String, val rect: Rect)

/** 按键排行：次数最多的若干键，条长按第一名的次数比例。 */
@Composable
private fun KeyRanking(keys: List<Pair<String, Int>>, total: Int, selected: String?, onSelect: (String) -> Unit) {
    CountRanking(
        items = keys,
        selected = selected,
        onSelect = onSelect,
        labelWidth = 52.dp,
        emptyText = "这段时间没有按键记录",
        footerText = "前 ${keys.size} 个键占全部按键 ${(keys.sumOf { it.second } * 100f / total.coerceAtLeast(1)).roundToInt()}%",
    )
}

/** 高频词排行：次数最多的若干词，条长按第一名的次数比例。 */
@Composable
private fun WordRanking(
    words: List<Pair<String, Int>>,
    total: Int,
    distinctCount: Int,
    selected: String?,
    onSelect: (String) -> Unit,
) {
    CountRanking(
        items = words,
        selected = selected,
        onSelect = onSelect,
        labelWidth = 96.dp,
        emptyText = "这段时间没有输入词记录",
        footerText = "前 ${words.size} 个词占全部词频 ${(words.sumOf { it.second } * 100f / total.coerceAtLeast(1)).roundToInt()}%（共 $distinctCount 个词）",
    )
}

/** 次数排行列表：按键排行与高频词排行共用。 */
@Composable
private fun CountRanking(
    items: List<Pair<String, Int>>,
    selected: String?,
    onSelect: (String) -> Unit,
    labelWidth: Dp,
    emptyText: String,
    footerText: String,
) {
    val primary = MiuixTheme.colorScheme.primary
    val track = MiuixTheme.colorScheme.surfaceContainerHighest
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        if (items.isEmpty()) {
            Text(
                text = emptyText,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onBackgroundVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            return@Column
        }
        val max = items.first().second.coerceAtLeast(1)
        items.forEachIndexed { index, (name, count) ->
            val isSelected = name == selected
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelect(name) }
                    .background(if (isSelected) primary.copy(alpha = 0.08f) else Color.Transparent)
                    .padding(horizontal = 16.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = (index + 1).toString(),
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onBackgroundVariant,
                    modifier = Modifier.width(28.dp),
                )
                Text(
                    text = name,
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(labelWidth).padding(end = 8.dp),
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(8.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(track),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(count.toFloat() / max)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (selected == null || isSelected) primary else primary.copy(alpha = 0.35f)),
                    )
                }
                Text(
                    text = count.toString(),
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onBackground,
                    textAlign = TextAlign.End,
                    modifier = Modifier.width(56.dp),
                )
            }
        }
        Text(
            text = footerText,
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        )
    }
}

/** 常见改错列表：按错的键 → 改成的键，次数从多到少。 */
@Composable
private fun TypoList(typos: List<Pair<KeyPair, Int>>) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        if (typos.isEmpty()) {
            Text(
                text = "还没有改错记录",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onBackgroundVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(modifier = Modifier.width(28.dp))
                TypoHeader("按错", Modifier.weight(1f))
                Spacer(modifier = Modifier.width(24.dp))
                TypoHeader("改成", Modifier.weight(1f))
                TypoHeader("次数", Modifier.width(56.dp), TextAlign.End)
            }
            val max = typos.first().second
            typos.forEachIndexed { index, (pair, count) ->
                TypoRow(index + 1, pair, count, max)
            }
        }
        Text(
            text = "按一个字母键、退格删掉、再按另一个键，记一次改错",
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        )
    }
}

@Composable
private fun TypoHeader(text: String, modifier: Modifier, align: TextAlign = TextAlign.Center) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.footnote2,
        color = MiuixTheme.colorScheme.onBackgroundVariant,
        textAlign = align,
        modifier = modifier,
    )
}

@Composable
private fun TypoRow(rank: Int, pair: KeyPair, count: Int, max: Int) {
    val error = MiuixTheme.colorScheme.error
    val primary = MiuixTheme.colorScheme.primary
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = rank.toString(),
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
            modifier = Modifier.width(28.dp),
        )
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) { KeyCap(pair.typed, error) }
        Text(
            text = "→",
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.width(24.dp),
        )
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) { KeyCap(pair.intended, primary) }
        Column(modifier = Modifier.width(56.dp), horizontalAlignment = Alignment.End) {
            Text(
                text = count.toString(),
                style = MiuixTheme.textStyles.body2,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.onBackground,
            )
            Box(
                modifier = Modifier
                    .padding(top = 3.dp)
                    .width((40f * count / max.coerceAtLeast(1)).coerceAtLeast(3f).dp)
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(primary.copy(alpha = 0.5f)),
            )
        }
    }
}

/** 一颗小键帽。 */
@Composable
private fun KeyCap(label: String, tint: Color) {
    Box(
        modifier = Modifier
            .widthIn(min = 40.dp)
            .height(34.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(tint.copy(alpha = 0.13f))
            .border(1.dp, tint.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            color = tint,
            maxLines = 1,
        )
    }
}

// ───────────────────────────── 输入词可视化 ─────────────────────────────

/**
 * 「输入词可视化」二级页：按今天、近 7 天、近 30 天查看词云与高频词排行。
 *
 * @param refresh 变化时重读统计文件
 * @param twoPane 宽度足够时排成左右两栏
 */
@Composable
internal fun StatsWordsPage(refresh: Int, twoPane: Boolean = false) {
    val context = LocalContext.current
    var rangeIndex by rememberSaveable { mutableIntStateOf(0) }
    val range = StatsRange.entries[rangeIndex]
    var stats by remember { mutableStateOf(TypingStats()) }
    var selectedWord by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(rangeIndex, refresh) {
        stats = loadRangeStats(context, range.days)
    }

    fun toggle(word: String) {
        selectedWord = if (selectedWord == word) null else word
    }

    val totalWordCount = remember(stats.wordCounts) { stats.wordCounts.values.sum() }
    val tabs: @Composable () -> Unit = {
        SegmentedPills(
            options = StatsRange.entries.map { it.title },
            selectedIndex = rangeIndex,
            onSelect = { rangeIndex = it },
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            fill = !twoPane,
        )
    }
    val cloudCard: @Composable () -> Unit = {
        SettingsGroup(
            title = "词云",
            hint = if (stats.wordCounts.isEmpty()) null else "${stats.wordCounts.size} 个词 · $totalWordCount 次",
        ) {
            WordCloudCard(
                stats = stats,
                selected = selectedWord,
                onWordClick = ::toggle,
                footerText = wordInfo(stats, totalWordCount, selectedWord),
                emptyText = "这段时间没有输入词记录",
            )
        }
    }
    val rankingCard: @Composable () -> Unit = {
        SettingsGroup(title = "高频词排行") {
            WordRanking(
                words = stats.topWords(RANKING_WORDS),
                total = totalWordCount,
                distinctCount = stats.wordCounts.size,
                selected = selectedWord,
                onSelect = ::toggle,
            )
        }
    }

    tabs()
    if (twoPane) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(TWO_PANE_GAP),
            verticalAlignment = Alignment.Top,
        ) {
            Column(modifier = Modifier.weight(1f)) { cloudCard() }
            Column(modifier = Modifier.weight(1f)) { rankingCard() }
        }
    } else {
        cloudCard()
        rankingCard()
    }
    StatsFootnote("只统计选词上屏的词；点词云或排行里的词只看这个词，再点一次取消")
}

/** 词云下方的说明：选中词的次数与名次，没选时列出最常输入的词。 */
private fun wordInfo(stats: TypingStats, totalWords: Int, selected: String?): String {
    if (stats.wordCounts.isEmpty() || totalWords <= 0) return "这段时间没有输入词记录"
    if (selected == null) {
        val top = stats.topWords(3)
        return "最常输入：" + top.joinToString("、") { (word, count) -> "$word $count 次" }
    }
    val count = stats.wordCounts[selected] ?: 0
    if (count <= 0) return "「$selected」：这段时间没输入过"
    val rank = stats.topWords(stats.wordCounts.size).indexOfFirst { it.first == selected } + 1
    val share = count * 100f / totalWords
    val shareText = if (share < 1f) "不到 1%" else "${share.roundToInt()}%"
    return "「$selected」：$count 次，占全部词频 $shareText" + if (rank > 0) "，排第 $rank" else ""
}

// ───────────────────────────── 共用 ─────────────────────────────

/** 读取并累加最近 [days] 天（含今天）的输入统计。 */
private suspend fun loadRangeStats(context: Context, days: Long): TypingStats {
    val repository = TypingStatsStore.repository(context)
    return withContext(Dispatchers.IO) {
        val today = LocalDate.parse(TypingStatsStore.today())
        val start = today.minusDays(days - 1)
        val matched = repository.dates()
            .mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }
            .filter { it in start..today }
            .map { repository.read(it.toString()) }
        TypingStats.sum(matched)
    }
}

/** 数字从 0 滚到目标值；[key] 变了从 0 重滚，同一天数据更新时从当前值接着滚。 */
@Composable
private fun CountUpText(
    value: Float,
    key: Any,
    format: (Float) -> String,
    fontSize: androidx.compose.ui.unit.TextUnit,
) {
    val anim = remember { Animatable(0f) }
    val lastKey = remember { mutableStateOf<Any?>(null) }
    LaunchedEffect(key, value) {
        if (lastKey.value != key) {
            anim.snapTo(0f)
            lastKey.value = key
        }
        anim.animateTo(value, tween(durationMillis = 900, easing = FastOutSlowInEasing))
    }
    Text(
        text = format(anim.value),
        fontSize = fontSize,
        fontWeight = FontWeight.Bold,
        color = MiuixTheme.colorScheme.onBackground,
        maxLines = 1,
    )
}

/** 页尾说明。 */
@Composable
private fun StatsFootnote(text: String) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.footnote2,
        color = MiuixTheme.colorScheme.onBackgroundVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 14.dp),
    )
}

/** 时长拆成数值、单位与小数位：不到 1 分钟用秒，不到 1 小时用分钟，再长用小时。 */
private fun durationParts(ms: Long): Triple<Float, String, Int> = when {
    ms < 60_000L -> Triple(ms / 1000f, "秒", 0)
    ms < 3_600_000L -> Triple(ms / 60_000f, "分钟", 1)
    else -> Triple(ms / 3_600_000f, "小时", 1)
}

private fun formatNumber(value: Float, digits: Int): String =
    if (digits <= 0) value.roundToInt().toString() else String.format(java.util.Locale.US, "%.${digits}f", value)

private fun weekdayName(day: DayOfWeek): String = "周" + weekdayShort(day)

private fun weekdayShort(day: DayOfWeek): String = when (day) {
    DayOfWeek.MONDAY -> "一"
    DayOfWeek.TUESDAY -> "二"
    DayOfWeek.WEDNESDAY -> "三"
    DayOfWeek.THURSDAY -> "四"
    DayOfWeek.FRIDAY -> "五"
    DayOfWeek.SATURDAY -> "六"
    DayOfWeek.SUNDAY -> "日"
}

private fun relativeDay(date: LocalDate, today: LocalDate): String {
    val days = ChronoUnit.DAYS.between(date, today)
    return when {
        days == 0L -> "今天"
        days == 1L -> "昨天"
        days in 2..30 -> "$days 天前"
        date.year != today.year -> "${date.year}年"
        else -> "$days 天前"
    }
}

private fun lerp(a: Color, b: Color, t: Float): Color = androidx.compose.ui.graphics.lerp(a, b, t)

/** 日期条高度。 */
private val DATE_BAR_HEIGHT = 64.dp

/** 页面宽度达到这条线时「每日详情」排成三栏。 */
private val THREE_COLUMN_MIN_WIDTH = 840.dp

/** 按键排行列出的键数。 */
private const val RANKING_KEYS = 10

/** 高频词排行列出的词数。 */
private const val RANKING_WORDS = 15

/** 「当天常用词」列出的词数。 */
private const val DAY_WORDS = 8
