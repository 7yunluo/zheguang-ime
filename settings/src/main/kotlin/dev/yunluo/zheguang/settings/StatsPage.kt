// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.yunluo.zheguang.core.KeyboardLayouts
import dev.yunluo.zheguang.core.KeyboardSpec
import dev.yunluo.zheguang.core.KeySpec
import dev.yunluo.zheguang.core.TypingLevel
import dev.yunluo.zheguang.core.TypingLevelProgress
import dev.yunluo.zheguang.core.TypingStats
import dev.yunluo.zheguang.settings.liquid.iosIndicatorSpecular
import dev.yunluo.zheguang.settings.liquid.isInDarkTheme
import dev.yunluo.zheguang.settings.liquid.lens
import dev.yunluo.zheguang.settings.liquid.rememberGravityRotatedHighlight
import dev.yunluo.zheguang.settings.liquid.rememberTiltState
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.VerticalDivider
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.ChevronForward
import top.yukonga.miuix.kmp.icon.extended.Contacts
import top.yukonga.miuix.kmp.icon.extended.Edit
import top.yukonga.miuix.kmp.icon.extended.Notes
import top.yukonga.miuix.kmp.icon.extended.Stopwatch
import top.yukonga.miuix.kmp.icon.extended.Tune
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 首页：输入等级、今日输入速度与字数、按键热力图、输入词可视化。
 *
 * @param refresh 变化时重新读一次统计文件
 * @param twoPane 宽度足够时排成左右两栏
 * @param onOpen 打开统计的二级页
 */
@Composable
internal fun StatsPage(
    model: SettingsModel,
    refresh: Int,
    twoPane: Boolean = false,
    onOpen: (SettingsPage) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = model.activeState()
    val syncState by dev.yunluo.zheguang.settings.sync.SyncController.state.collectAsState()
    var stats by remember { mutableStateOf(TypingStats()) }
    var totalChars by remember { mutableStateOf(0) }
    var deviceCount by remember { mutableIntStateOf(0) }
    var localRefresh by remember { mutableIntStateOf(0) }

    val defaultDeviceName = remember(context) { ZgSettings.defaultDeviceName(context) }
    var deviceName by remember(refresh, localRefresh) { mutableStateOf(ZgSettings.deviceName(context)) }
    var customDeviceName by remember(refresh, localRefresh) { mutableStateOf(ZgSettings.rawCustomDeviceName(context)) }
    var avatarStamp by remember(refresh, localRefresh) { mutableLongStateOf(ZgSettings.userAvatarUpdatedAt(context)) }
    var avatarBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var showAvatarMenu by remember { mutableStateOf(false) }

    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val saved = withContext(Dispatchers.IO) { saveUserAvatar(context, uri) }
            if (saved) {
                val now = System.currentTimeMillis()
                ZgSettings.setUserAvatarUpdatedAt(context, now)
                avatarStamp = now
                Toast.makeText(context, "头像已更新", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "读取头像图片失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    LaunchedEffect(avatarStamp) {
        avatarBitmap = withContext(Dispatchers.IO) {
            loadUserAvatarBitmap(context, avatarStamp)
        }
    }

    LaunchedEffect(refresh, localRefresh, (syncState as? dev.yunluo.zheguang.settings.sync.SyncState.Success)?.at) {
        val repository = TypingStatsStore.repository(context)
        val today = TypingStatsStore.today()
        val curDeviceId = ZgSettings.deviceId(context)
        val curDeviceName = ZgSettings.deviceName(context)
        val (loadedDay, loadedTotal, loadedDevices) = withContext(Dispatchers.IO) {
            Triple(
                repository.read(today),
                repository.totalCommitted(),
                repository.summarizeDevices(
                    selectedDate = today,
                    todayDate = today,
                    currentDeviceId = curDeviceId,
                    currentDeviceName = curDeviceName,
                ).size,
            )
        }
        stats = loadedDay
        totalChars = loadedTotal
        deviceCount = loadedDevices
    }

    DeviceProfileCard(
        deviceName = deviceName,
        defaultDeviceName = defaultDeviceName,
        hasCustomName = customDeviceName.isNotBlank(),
        deviceCount = deviceCount,
        avatarBitmap = avatarBitmap,
        onAvatarClick = {
            if (avatarBitmap != null) {
                showAvatarMenu = true
            } else {
                avatarPicker.launch("image/*")
            }
        },
        onRenameClick = { showRenameDialog = true },
    )

    TypingLevelCard(progress = TypingLevel.of(totalChars), todayChars = stats.committed)

    val todayCard: @Composable () -> Unit = {
        StatsEntryGroup(title = "今日输入", onClick = { onOpen(SettingsPage.STATS_TODAY) }) {
            TodayRecordSwitch(state.typingTodayEnabled, model::setTypingTodayEnabled)
            if (state.typingTodayEnabled) {
                GroupDivider()
                if (stats.isEmpty) EmptyStats() else TodaySummary(stats)
            }
            if (deviceCount > 1) {
                GroupDivider()
                DeviceStatsEntryRow(deviceCount = deviceCount)
            }
        }
    }
    val analysisCard: @Composable () -> Unit = {
        StatsEntryGroup(title = "输入分析", onClick = { onOpen(SettingsPage.STATS_ANALYSIS) }) {
            AnalysisRecordSwitch(state.typingAnalysisEnabled, model::setTypingAnalysisEnabled)
            if (state.typingAnalysisEnabled) {
                GroupDivider()
                // 字形输入的键是字形不是字母，26 键热力图上看不出来，干脆不画
                if (state.inputLayout !in SHAPE_LAYOUTS) {
                    KeyHeatmapCard(stats, state.inputLayout == ZgSettingsKeys.LAYOUT_NINE)
                }
            }
        }
    }
    val wordsCard: @Composable () -> Unit = {
        TypingWordsGroup(
            enabled = state.typingWordsEnabled,
            onEnabledChange = model::setTypingWordsEnabled,
            stats = stats,
            onOpen = { onOpen(SettingsPage.STATS_WORDS) },
        )
    }

    if (twoPane) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(TWO_PANE_GAP),
            verticalAlignment = Alignment.Top,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                todayCard()
                analysisCard()
            }
            Column(modifier = Modifier.weight(1f)) {
                wordsCard()
            }
        }
    } else {
        todayCard()
        analysisCard()
        wordsCard()
    }

    if (showRenameDialog) {
        DeviceNameDialog(
            currentName = deviceName,
            defaultName = defaultDeviceName,
            onDismiss = { showRenameDialog = false },
            onConfirm = { newInput ->
                showRenameDialog = false
                val oldEffective = ZgSettings.deviceName(context)
                ZgSettings.setDeviceName(context, newInput)
                val newEffective = ZgSettings.deviceName(context)
                deviceName = newEffective
                customDeviceName = ZgSettings.rawCustomDeviceName(context)
                if (oldEffective != newEffective) {
                    val curDeviceId = ZgSettings.deviceId(context)
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            TypingStatsStore.repository(context).renameDevice(oldEffective, newEffective, curDeviceId)
                        }
                        localRefresh++
                        Toast.makeText(context, "设备名称已设为「$newEffective」", Toast.LENGTH_SHORT).show()
                    }
                }
            },
        )
    }

    if (showAvatarMenu) {
        AvatarActionDialog(
            onDismiss = { showAvatarMenu = false },
            onPickNew = {
                showAvatarMenu = false
                avatarPicker.launch("image/*")
            },
            onReset = {
                showAvatarMenu = false
                scope.launch {
                    withContext(Dispatchers.IO) {
                        runCatching { ZgSettings.userAvatarFile(context).delete() }
                    }
                    ZgSettings.setUserAvatarUpdatedAt(context, 0L)
                    avatarStamp = 0L
                    Toast.makeText(context, "已恢复默认头像", Toast.LENGTH_SHORT).show()
                }
            },
        )
    }
}

/** 首页「输入统计」标题下一行的用户头像与本机设备名卡片。 */
@Composable
private fun DeviceProfileCard(
    deviceName: String,
    defaultDeviceName: String,
    hasCustomName: Boolean,
    deviceCount: Int,
    avatarBitmap: ImageBitmap?,
    onAvatarClick: () -> Unit,
    onRenameClick: () -> Unit,
) {
    val primary = MiuixTheme.colorScheme.primary
    SettingsCard(
        onClick = onRenameClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.size(52.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(CircleShape)
                        .background(
                            if (avatarBitmap != null) {
                                MiuixTheme.colorScheme.surfaceContainerHighest
                            } else {
                                primary.copy(alpha = 0.14f)
                            },
                        )
                        .border(1.dp, primary.copy(alpha = 0.25f), CircleShape)
                        .clickable(onClick = onAvatarClick),
                    contentAlignment = Alignment.Center,
                ) {
                    if (avatarBitmap != null) {
                        Image(
                            bitmap = avatarBitmap,
                            contentDescription = "用户头像",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(
                            imageVector = MiuixIcons.Contacts,
                            contentDescription = "设置头像",
                            modifier = Modifier.size(26.dp),
                            tint = primary,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(primary)
                        .clickable(onClick = onAvatarClick),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = MiuixIcons.Edit,
                        contentDescription = "更换头像图片",
                        modifier = Modifier.size(11.dp),
                        tint = MiuixTheme.colorScheme.onPrimary,
                    )
                }
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = deviceName,
                        style = MiuixTheme.textStyles.title3,
                        fontWeight = FontWeight.Bold,
                        color = MiuixTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = MiuixIcons.Edit,
                        contentDescription = "修改设备名称",
                        modifier = Modifier.size(15.dp),
                        tint = primary,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(primary.copy(alpha = 0.14f))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = "当前设备",
                            style = MiuixTheme.textStyles.footnote2,
                            fontWeight = FontWeight.SemiBold,
                            color = primary,
                            maxLines = 1,
                        )
                    }
                }
                val detail = buildString {
                    if (hasCustomName && defaultDeviceName != deviceName) {
                        append("型号 ").append(defaultDeviceName)
                    }
                    if (deviceCount > 1) {
                        if (isNotEmpty()) append(" · ")
                        append("已汇集 ").append(deviceCount).append(" 台设备输入")
                    }
                }
                if (detail.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = detail,
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onBackgroundVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** 「今日输入」卡片底部的多设备统计入口提示（仅在有多台设备数据时出现）。 */
@Composable
private fun DeviceStatsEntryRow(deviceCount: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "按设备统计",
            style = MiuixTheme.textStyles.body2,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onBackground,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "共 $deviceCount 台设备",
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.primary,
        )
        Spacer(modifier = Modifier.width(4.dp))
        Icon(
            imageVector = MiuixIcons.ChevronForward,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = MiuixTheme.colorScheme.onBackgroundVariant,
        )
    }
}

@Composable
private fun DeviceNameDialog(
    currentName: String,
    defaultName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var value by remember { mutableStateOf(currentName) }
    CenteredDialog(
        show = true,
        title = "为当前设备命名",
        summary = "命名后可在多端同步、剪贴板同步与按设备输入统计中区分不同设备。默认读取设备型号「$defaultName」。",
        onDismissRequest = onDismiss,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            TextField(
                value = value,
                onValueChange = { value = it.take(48) },
                modifier = Modifier.fillMaxWidth(),
                label = defaultName,
                useLabelAsPlaceholder = true,
                singleLine = true,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    text = "恢复默认",
                    onClick = { onConfirm(defaultName) },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(text = "取消", onClick = onDismiss)
                    TextButton(
                        text = "保存",
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        onClick = { onConfirm(value.trim().ifBlank { defaultName }) },
                    )
                }
            }
        }
    }
}

@Composable
private fun AvatarActionDialog(
    onDismiss: () -> Unit,
    onPickNew: () -> Unit,
    onReset: () -> Unit,
) {
    CenteredDialog(
        show = true,
        title = "设置用户头像",
        summary = "选择一张图片作为头像，或恢复默认头像。",
        onDismissRequest = onDismiss,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                text = "恢复默认",
                onClick = onReset,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(text = "取消", onClick = onDismiss)
                TextButton(
                    text = "选择图片",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = onPickNew,
                )
            }
        }
    }
}

private const val AVATAR_MAX_PX = 256

private fun loadUserAvatarBitmap(context: android.content.Context, stamp: Long): ImageBitmap? {
    if (stamp <= 0L) return null
    val file = ZgSettings.userAvatarFile(context)
    if (!file.isFile) return null
    return runCatching {
        BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
    }.getOrNull()
}

private fun saveUserAvatar(context: android.content.Context, uri: Uri): Boolean = runCatching {
    val raw = decodeAvatarBitmap(context, uri) ?: return false
    val side = min(raw.width, raw.height).coerceAtLeast(1)
    val cropX = (raw.width - side) / 2
    val cropY = (raw.height - side) / 2
    val square = Bitmap.createBitmap(raw, cropX, cropY, side, side)
    if (square !== raw) raw.recycle()
    val scaled = if (side != AVATAR_MAX_PX) {
        Bitmap.createScaledBitmap(square, AVATAR_MAX_PX, AVATAR_MAX_PX, true).also {
            if (it !== square) square.recycle()
        }
    } else {
        square
    }
    try {
        val outFile = ZgSettings.userAvatarFile(context)
        outFile.parentFile?.mkdirs()
        FileOutputStream(outFile).use { out ->
            scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    } finally {
        scaled.recycle()
    }
    true
}.getOrDefault(false)

private fun decodeAvatarBitmap(context: android.content.Context, uri: Uri): Bitmap? {
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
        val source = android.graphics.ImageDecoder.createSource(context.contentResolver, uri)
        return android.graphics.ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            val w = info.size.width.coerceAtLeast(1)
            val h = info.size.height.coerceAtLeast(1)
            val minSide = min(w, h)
            if (minSide > AVATAR_MAX_PX * 2) {
                val scale = (AVATAR_MAX_PX * 2).toFloat() / minSide
                decoder.setTargetSize(
                    (w * scale).roundToInt().coerceAtLeast(1),
                    (h * scale).roundToInt().coerceAtLeast(1),
                )
            }
        }
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { stream ->
        BitmapFactory.decodeStream(stream, null, bounds)
    }
    var sampleSize = 1
    val minSide = min(bounds.outWidth, bounds.outHeight)
    while (minSide / (sampleSize * 2) >= AVATAR_MAX_PX * 2) {
        sampleSize *= 2
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    return context.contentResolver.openInputStream(uri)?.use { stream ->
        BitmapFactory.decodeStream(stream, null, opts)
    }
}

/** 能点进详情页的分组，整张卡片都能点。 */
@Composable
private fun StatsEntryGroup(
    title: String,
    onClick: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    SmallTitle(text = title)
    SettingsCard(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        content = content,
    )
}

/** 「输入等级」分组：等级徽章、这一级的进度与累计经验。 */
@Composable
private fun TypingLevelCard(progress: TypingLevelProgress, todayChars: Int) {
    SmallTitle(text = "输入等级")
    SettingsCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LevelBadge(number = progress.level.number)
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = progress.level.title,
                        style = MiuixTheme.textStyles.title3,
                        fontWeight = FontWeight.Bold,
                        color = MiuixTheme.colorScheme.onBackground,
                        maxLines = 1,
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Lv.${progress.level.number}",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onBackgroundVariant,
                        modifier = Modifier.padding(bottom = 2.dp),
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = "累计 ${charsText(progress.chars)}",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onBackgroundVariant,
                        modifier = Modifier.padding(bottom = 2.dp),
                        maxLines = 1,
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LevelProgressBar(
                        progress = progress.progress,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = levelNumbers(progress),
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onBackgroundVariant,
                        maxLines = 1,
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = levelHint(progress),
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onBackgroundVariant,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                    )
                    if (todayChars > 0) {
                        Text(
                            text = "今日 +${charsText(todayChars)}",
                            style = MiuixTheme.textStyles.footnote2,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.primary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/** 等级徽章：渐变圆底，中间是等级数字；打开液态玻璃时换成半透明的玻璃球。 */
@Composable
private fun LevelBadge(number: Int) {
    val primary = MiuixTheme.colorScheme.primary
    if (LocalLiquidGlass.current) {
        GlassBadge(number = number)
        return
    }
    Box(
        modifier = Modifier
            .size(58.dp)
            .clip(CircleShape)
            .background(Brush.linearGradient(listOf(primary, primary.copy(alpha = 0.55f)))),
        contentAlignment = Alignment.Center,
    ) {
        BadgeNumber(
            number = number,
            ink = MiuixTheme.colorScheme.onPrimary,
            inkSoft = MiuixTheme.colorScheme.onPrimary.copy(alpha = 0.72f),
        )
    }
}

/** 玻璃球徽章：半透明底色透出卡片并做圆球折射与重力反射高光，数字用主题强调色。 */
@Composable
private fun GlassBadge(number: Int) {
    val isDark = isInDarkTheme()
    val primary = MiuixTheme.colorScheme.primary
    val surfaceColor = MiuixTheme.colorScheme.surfaceContainer
    val backdrop = rememberLayerBackdrop()
    val tilt = rememberTiltState(active = isRuntimeShaderSupported())
    val dynamicHighlight = rememberGravityRotatedHighlight(
        base = iosIndicatorSpecular,
        extraDegrees = -45f,
        tiltState = tilt,
    )
    Box(
        modifier = Modifier.size(58.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .matchParentSize()
                .clearAndSetSemantics {}
                .alpha(0f)
                .layerBackdrop(backdrop)
                .drawBehind { drawRect(surfaceColor) },
        )
        Box(
            Modifier
                .matchParentSize()
                .dropShadow(
                    shape = CircleShape,
                    shadow = Shadow(
                        radius = 8.dp,
                        color = Color.Black,
                        alpha = if (isDark) 0.18f else 0.08f,
                    ),
                )
                .drawBackdrop(
                    backdrop = backdrop,
                    shape = { CircleShape },
                    effects = {
                        downscaleFactor = 2
                        blur(4.dp.toPx(), 4.dp.toPx())
                        lens(
                            refractionHeight = 14.dp.toPx(),
                            refractionAmount = 16.dp.toPx(),
                            depthEffect = true,
                        )
                    },
                    highlight = { dynamicHighlight.value },
                    onDrawSurface = {
                        drawRect(
                            Brush.verticalGradient(
                                listOf(
                                    primary.copy(alpha = GLASS_BADGE_ALPHA),
                                    primary.copy(alpha = GLASS_BADGE_ALPHA * 0.3f),
                                ),
                            ),
                        )
                    },
                ),
        )
        BadgeNumber(
            number = number,
            ink = primary,
            inkSoft = primary.copy(alpha = 0.62f),
        )
    }
}

/** 玻璃徽章顶部底色的不透明度，越淡越透、数字也越清楚。 */
private const val GLASS_BADGE_ALPHA = 0.24f

/** 徽章里的「LV」与等级数字。 */
@Composable
private fun BadgeNumber(number: Int, ink: Color, inkSoft: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = "LV",
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            color = inkSoft,
        )
        Text(
            text = number.toString(),
            style = MiuixTheme.textStyles.title2,
            fontWeight = FontWeight.Bold,
            color = ink,
            maxLines = 1,
        )
    }
}

/** 这一级的进度条，长度是离下一级还差多少。 */
@Composable
private fun LevelProgressBar(progress: Float, modifier: Modifier = Modifier) {
    val primary = MiuixTheme.colorScheme.primary
    val trackColor = MiuixTheme.colorScheme.surfaceContainerHighest
    val animatedState = animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 640, easing = FastOutSlowInEasing),
        label = "typingLevelProgress",
    )
    val fillBrush = remember(primary) {
        Brush.horizontalGradient(listOf(primary.copy(alpha = 0.62f), primary))
    }
    Box(
        modifier = modifier
            .height(8.dp)
            .clip(RoundedCornerShape(4.dp))
            .drawBehind {
                drawRect(trackColor)
                val fillW = size.width * animatedState.value
                if (fillW > 0f) {
                    val radius = CornerRadius(size.height / 2f, size.height / 2f)
                    drawRoundRect(
                        brush = fillBrush,
                        size = Size(fillW, size.height),
                        cornerRadius = radius,
                    )
                }
            },
    )
}

/** 升级提示，满级时换成一句收尾。 */
private fun levelHint(progress: TypingLevelProgress): String {
    val next = progress.next ?: return "已是最高等级，经验照常累计"
    return "再打 ${charsText(progress.toNext)}升到「${next.title}」"
}

/** 进度条旁边的经验读法：这一级攒了多少 / 这一级要多少，满级时分母是无穷。 */
private fun levelNumbers(progress: TypingLevelProgress): String =
    if (progress.isMax) "${progress.chars} / ∞" else "${progress.intoLevel} / ${progress.span}"

/** 字数带单位，过万缩成「1.2 万字」。 */
private fun charsText(chars: Int): String {
    if (chars < 10_000) return "$chars 字"
    val wan = chars / 10_000f
    if (wan >= 100f) return "${wan.roundToInt()} 万字"
    val tenths = (wan * 10f).roundToInt()
    return if (tenths % 10 == 0) "${tenths / 10} 万字" else "${tenths / 10}.${tenths % 10} 万字"
}

/** 「今日输入」卡片顶部的记录开关，关掉后卡片收起。 */
@Composable
private fun TodayRecordSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    GlassSwitchPreference(
        title = "记录今日输入",
        startAction = { SettingIcon(MiuixIcons.Stopwatch) },
        checked = checked,
        onCheckedChange = onCheckedChange,
    )
}

/** 「输入分析」卡片顶部的记录开关，关掉后卡片收起。 */
@Composable
private fun AnalysisRecordSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    GlassSwitchPreference(
        title = "记录输入分析",
        startAction = { SettingIcon(MiuixIcons.Tune) },
        checked = checked,
        onCheckedChange = onCheckedChange,
    )
}

/** 「输入词可视化」分组：记录开关与词云，点卡片进入详情页。 */
@Composable
private fun TypingWordsGroup(
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    stats: TypingStats,
    onOpen: () -> Unit,
) {
    StatsEntryGroup(title = "输入词可视化", onClick = onOpen) {
        GlassSwitchPreference(
            title = "记录输入词",
            startAction = { SettingIcon(MiuixIcons.Notes) },
            checked = enabled,
            onCheckedChange = onEnabledChange,
        )
        if (enabled) {
            GroupDivider()
            WordCloudCard(stats)
        }
    }
}

/** 没有输入记录时的占位。 */
@Composable
private fun EmptyStats() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = MiuixIcons.Stopwatch,
            contentDescription = null,
            modifier = Modifier.size(34.dp),
            tint = MiuixTheme.colorScheme.onBackgroundVariant,
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = "今天还没有输入记录",
            style = MiuixTheme.textStyles.body1,
            color = MiuixTheme.colorScheme.onBackground,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "用晢珖打几个字，这里就会有数据",
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** 输入速度与输入字数。 */
@Composable
private fun TodaySummary(stats: TypingStats) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatCell(
            icon = MiuixIcons.Stopwatch,
            label = "输入速度",
            value = stats.charsPerMinute.toString(),
            unit = "字/分",
            modifier = Modifier.weight(1f),
        )
        VerticalDivider(
            modifier = Modifier.height(38.dp),
        )
        StatCell(
            icon = MiuixIcons.Notes,
            label = "输入字数",
            value = stats.committed.toString(),
            unit = "字",
            modifier = Modifier
                .weight(1f)
                .padding(start = 16.dp),
        )
    }
}

/** 一格大数字。 */
@Composable
private fun StatCell(
    icon: ImageVector,
    label: String,
    value: String,
    unit: String,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(24.dp),
            tint = MiuixTheme.colorScheme.primary,
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = value,
                    style = MiuixTheme.textStyles.title2,
                    fontWeight = FontWeight.Bold,
                    color = MiuixTheme.colorScheme.onBackground,
                )
                Spacer(modifier = Modifier.width(3.dp))
                Text(
                    text = unit,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onBackgroundVariant,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
            Text(
                text = label,
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onBackgroundVariant,
            )
        }
    }
}

/** 按键热力图与图例。 */
@Composable
private fun KeyHeatmapCard(stats: TypingStats, nine: Boolean) {
    val spec = remember(nine) {
        if (nine) {
            KeyboardLayouts.nineKey(chinese = true, showToolbar = false)
        } else {
            KeyboardLayouts.qwerty(chinese = true, showToolbar = false)
        }
    }
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp)) {
        KeyboardHeatmap(spec = spec, stats = stats)
        Spacer(modifier = Modifier.height(14.dp))
        HeatLegend(keystrokes = stats.keystrokes)
    }
}

/**
 * 按当前布局的形状铺一张热度图，按得多的键颜色更深。
 *
 * @param selected 选中键的统计名，选中时描边
 * @param onKeyClick 点键回调，参数是键的统计名；为 null 时键不可点
 */
@Composable
internal fun KeyboardHeatmap(
    spec: KeyboardSpec,
    stats: TypingStats,
    keyHeight: Dp = 26.dp,
    selected: String? = null,
    onKeyClick: ((String) -> Unit)? = null,
) {
    val base = MiuixTheme.colorScheme.surfaceContainerHighest
    val hot = MiuixTheme.colorScheme.primary
    // 只按这张布局上真的画出来的键取最大值，其他页面的按键不影响深浅
    val max = remember(spec, stats.keyCounts) {
        spec.rows.flatten().mapNotNull { stats.keyCounts[statsKeyName(it)] }.maxOrNull() ?: 0
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (row in spec.rows) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                // 九键左列的标点占位键不参与统计，也不占位置
                for (key in row.filter { it.label.isNotEmpty() }) {
                    val name = statsKeyName(key)
                    HeatKey(
                        key = key,
                        count = stats.keyCounts[name] ?: 0,
                        max = max,
                        base = base,
                        hot = hot,
                        height = keyHeight,
                        selected = name == selected,
                        onClick = onKeyClick?.let { click -> { click(name) } },
                        modifier = Modifier.weight(key.weight),
                    )
                }
            }
        }
    }
}

/** 一个格子。 */
@Composable
private fun HeatKey(
    key: KeySpec,
    count: Int,
    max: Int,
    base: Color,
    hot: Color,
    height: Dp,
    selected: Boolean,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    // 九键左列的标点占位键不参与统计，键面也不画
    if (key.label.isEmpty()) {
        Spacer(modifier = modifier.height(height))
        return
    }
    val ratio = if (max <= 0 || count <= 0) 0f else (count.toFloat() / max).coerceIn(0f, 1f)
    // 略微抬高低频段，按得少的键也能看出深浅，高频段仍拉得开
    val shade = ratio.pow(0.75f)
    val shape = RoundedCornerShape(7.dp)
    Box(
        modifier = modifier
            .height(height)
            .clip(shape)
            .background(lerp(base, hot, shade * 0.9f))
            .then(
                if (selected) {
                    Modifier.border(2.dp, MiuixTheme.colorScheme.onBackground, shape)
                } else {
                    Modifier
                },
            )
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = keyDisplay(key),
            fontSize = if (height >= 32.dp) 12.sp else 10.sp,
            fontWeight = if (shade > 0.5f) FontWeight.Bold else FontWeight.Normal,
            color = if (shade > 0.55f) {
                MiuixTheme.colorScheme.onPrimary
            } else {
                MiuixTheme.colorScheme.onSurfaceContainer
            },
            maxLines = 1,
        )
    }
}

/** 键在统计文件里的名字，与输入法落盘时的归一化一致。 */
internal fun statsKeyName(key: KeySpec): String = key.label.uppercase()

/** 键面上显示的短标签，九键的 ABC / WXYZ 显示成数字。 */
internal fun keyDisplay(key: KeySpec): String =
    if (key.text.length == 1 && key.text[0].isDigit()) key.text else key.label

/** 图例：颜色深浅与击键总数。 */
@Composable
internal fun HeatLegend(keystrokes: Int) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "少",
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
        )
        Box(
            modifier = Modifier
                .padding(horizontal = 6.dp)
                .width(48.dp)
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            MiuixTheme.colorScheme.surfaceContainerHighest,
                            MiuixTheme.colorScheme.primary,
                        ),
                    ),
                ),
        )
        Text(
            text = "多",
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
        )
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = "共 $keystrokes 次按键",
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
        )
    }
}

/**
 * 输入最多的词按螺旋碰撞排布成词云：高频词居中放大，周围自然聚拢成饱满的随机云团。
 *
 * @param selected 选中词，选中时描底突出、其余词变淡
 * @param onWordClick 点词回调；为 null 时词不可点，点击透传给外层卡片
 * @param footerText 底部说明；为 null 时展示默认双侧提示
 */
@Composable
internal fun WordCloudCard(
    stats: TypingStats,
    limit: Int = TypingStats.DISPLAY_WORDS,
    selected: String? = null,
    onWordClick: ((String) -> Unit)? = null,
    footerText: String? = null,
    emptyText: String = "多打几个词，这里会拼出你的输入画像",
) {
    val words = remember(stats.wordCounts, limit) { stats.topWords(limit) }
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp)) {
        if (words.isEmpty()) {
            Text(
                text = emptyText,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onBackgroundVariant,
            )
            return@Column
        }

        val maxCount = words.first().second
        val minCount = words.last().second
        val seed = remember(words) {
            words.fold(0x34A9B1) { acc, (w, c) -> acc * 31 + w.hashCode() * 7 + c }
        }
        val angles = remember(words, seed) {
            FloatArray(words.size) { index -> wordAngle(index, seed) }
        }

        WordCloudLayout(
            angles = angles,
            seed = seed,
            modifier = Modifier.fillMaxWidth(),
        ) {
            words.forEachIndexed { index, (word, count) ->
                val weight = wordWeight(
                    count = count,
                    minCount = minCount,
                    maxCount = maxCount,
                    index = index,
                    total = words.size,
                )
                WordBlob(
                    word = word,
                    weight = weight,
                    selected = word == selected,
                    dimmed = selected != null && word != selected,
                    onClick = onWordClick?.let { click -> { click(word) } },
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        if (footerText != null) {
            Text(
                text = footerText,
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onBackground,
            )
        } else {
            val top = words.first()
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "词频越高字号越大",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onBackgroundVariant,
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = "最常输入：${top.first}（${top.second} 次）",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onBackgroundVariant,
                )
            }
        }
    }
}

/** 计算单个词在 0..1 之间的归一化权重，兼顾最大最小跨度与同频排序梯度。 */
private fun wordWeight(
    count: Int,
    minCount: Int,
    maxCount: Int,
    index: Int,
    total: Int,
): Float {
    if (total <= 1) return 1f
    val rankFactor = 1f - index.toFloat() / (total - 1).coerceAtLeast(1)
    if (maxCount <= minCount) {
        return (0.22f + 0.58f * rankFactor).coerceIn(0f, 1f)
    }
    val rangeRatio = ((count - minCount).toFloat() / (maxCount - minCount).toFloat()).coerceIn(0f, 1f)
    val maxRatio = (count.toFloat() / maxCount.toFloat()).coerceIn(0f, 1f)
    val freqWeight = 0.68f * rangeRatio.pow(0.62f) + 0.32f * maxRatio.pow(0.62f)
    return (freqWeight * 0.86f + rankFactor * 0.14f).coerceIn(0f, 1f)
}

/** 给词分配轻微倾角：中心第一高频词保持水平，其余词带自然微倾且不杂乱。 */
private fun wordAngle(index: Int, seed: Int): Float {
    if (index == 0) return 0f
    val presets = floatArrayOf(0f, -5f, 4f, 0f, -3f, 5.5f, 0f, 3.5f, -4.5f, 2.5f, 0f, -2.5f)
    val hash = (index * 73 + (seed ushr 4)).ushr(1)
    return presets[hash % presets.size]
}

/** 词云里的一个词，字号、字重与颜色均随词频权重变化。 */
@Composable
private fun WordBlob(
    word: String,
    weight: Float,
    selected: Boolean = false,
    dimmed: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val primary = MiuixTheme.colorScheme.primary
    val midTone = lerp(MiuixTheme.colorScheme.onBackgroundVariant, MiuixTheme.colorScheme.onBackground, 0.45f)
    val baseColor = if (weight >= 0.5f) {
        lerp(midTone, primary, ((weight - 0.15f) / 0.85f).coerceIn(0f, 1f))
    } else {
        lerp(MiuixTheme.colorScheme.onBackgroundVariant, primary, 0.25f + weight * 0.9f)
    }
    val color = when {
        selected -> primary
        dimmed -> baseColor.copy(alpha = 0.32f)
        else -> baseColor
    }
    Text(
        text = word,
        fontSize = (12f + 20f * weight).sp,
        fontWeight = when {
            weight >= 0.72f -> FontWeight.Bold
            weight >= 0.38f -> FontWeight.SemiBold
            else -> FontWeight.Normal
        },
        color = color,
        maxLines = 1,
        modifier = Modifier
            .drawBehind {
                if (selected) {
                    val padX = 4.dp.toPx()
                    val padY = 1.dp.toPx()
                    drawRoundRect(
                        color = primary.copy(alpha = 0.14f),
                        topLeft = Offset(-padX, -padY),
                        size = Size(size.width + padX * 2f, size.height + padY * 2f),
                        cornerRadius = CornerRadius(6.dp.toPx()),
                    )
                }
            }
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    )
}

private data class PlacedWordBox(
    val cx: Float,
    val cy: Float,
    val halfCollideW: Float,
    val halfCollideH: Float,
    val halfBoundW: Float,
    val halfBoundH: Float,
)

/**
 * 中心向外阿基米德椭圆螺旋词云布局：
 * - 按词频从大到小依次从中心向外寻找不重叠的最近点
 * - 黄金角起步 + 低频谐波轮廓调制，让外轮廓呈现自然的随机云团且不会拉成细长条或畸形
 */
/** 词云摆放结果缓存，键由宽度、间距、种子与各词尺寸组成。 */
private class WordCloudPlacementCache {
    var key: Long = Long.MIN_VALUE
    var placed: List<PlacedWordBox> = emptyList()
}

@Composable
private fun WordCloudLayout(
    angles: FloatArray,
    seed: Int,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val gapPx = with(density) { 6.dp.toPx() }
    val verticalPadPx = with(density) { 8.dp.toPx() }
    val spiralStepPx = with(density) { 2.2.dp.toPx() }
    val placementCache = remember { WordCloudPlacementCache() }

    Layout(
        content = content,
        modifier = modifier,
    ) { measurables, constraints ->
        if (measurables.isEmpty()) {
            return@Layout layout(constraints.minWidth, 0) {}
        }

        val maxWidth = if (constraints.hasBoundedWidth && constraints.maxWidth > 0) {
            constraints.maxWidth
        } else {
            with(density) { 320.dp.roundToPx() }
        }
        val maxHalfWidth = maxWidth / 2f

        val placeables = ArrayList<Placeable>(measurables.size)
        for (measurable in measurables) {
            placeables.add(measurable.measure(Constraints()))
        }

        val p1 = (seed and 0xFF) * (2f * PI.toFloat() / 256f)
        val p2 = ((seed ushr 8) and 0xFF) * (2f * PI.toFloat() / 256f)
        val p3 = ((seed ushr 16) and 0xFF) * (2f * PI.toFloat() / 256f)

        // 平滑谐波包络（0.76..1.24），产生随机云团轮廓同时防止尖角或畸形延伸
        fun contourScale(theta: Float): Float =
            1f + 0.12f * cos(2f * theta + p1) + 0.08f * sin(3f * theta + p2) + 0.04f * cos(5f * theta + p3)

        val aspect = 1.42f
        val placeKey = run {
            var h = 31L * maxWidth + gapPx.toLong()
            h = h * 31 + seed
            for (i in placeables.indices) {
                h = h * 31 + placeables[i].width
                h = h * 31 + placeables[i].height
                h = h * 31 + angles.getOrElse(i) { 0f }.toLong()
            }
            h
        }
        // 摆放结果按尺寸缓存，重新测量时直接复用
        val placed: List<PlacedWordBox> = if (placementCache.key == placeKey &&
            placementCache.placed.size == placeables.size
        ) {
            placementCache.placed
        } else {
            val list = ArrayList<PlacedWordBox>(placeables.size)

            for (index in placeables.indices) {
                val placeable = placeables[index]
                val angleDeg = angles.getOrElse(index) { 0f }
                val rad = abs(angleDeg) * (PI.toFloat() / 180f)
                val cosA = cos(rad)
                val sinA = sin(rad)

                val w = placeable.width.toFloat()
                val h = placeable.height.toFloat()
                // 字形实际视觉区域比 Text 行高略紧，收紧碰撞盒让词与词之间聚拢得更自然
                val tightW = w * 0.94f
                val tightH = h * 0.76f
                val halfCollideW = (tightW * cosA + tightH * sinA + gapPx) / 2f
                val halfCollideH = (tightW * sinA + tightH * cosA + gapPx) / 2f
                val halfBoundW = (w * cosA + h * sinA) / 2f
                val halfBoundH = (w * sinA + h * cosA) / 2f

                fun overlapsAny(cx: Float, cy: Float): Boolean {
                    for (other in list) {
                        if (abs(cx - other.cx) < halfCollideW + other.halfCollideW &&
                            abs(cy - other.cy) < halfCollideH + other.halfCollideH
                        ) {
                            return true
                        }
                    }
                    return false
                }

                if (index == 0) {
                    list.add(
                        PlacedWordBox(
                            cx = 0f,
                            cy = 0f,
                            halfCollideW = halfCollideW,
                            halfCollideH = halfCollideH,
                            halfBoundW = halfBoundW,
                            halfBoundH = halfBoundH,
                        ),
                    )
                    continue
                }

                // 黄金角（≈137.5°）递增起始相位，让不同词均匀向四周散开而非挤向同一侧
                val startTheta = index * 2.3999632f + p1
                val dTheta = 0.30f
                var bestCx = 0f
                var bestCy = 0f
                var bestScore = Float.POSITIVE_INFINITY
                var foundCount = 0

                for (step in 1..2400) {
                    val theta = startTheta + step * dTheta
                    val radius = spiralStepPx * (step * dTheta)
                    val shape = contourScale(theta)
                    val cx = radius * aspect * shape * cos(theta)
                    val cy = radius * shape * sin(theta)

                    if (halfBoundW < maxHalfWidth && (cx - halfBoundW < -maxHalfWidth || cx + halfBoundW > maxHalfWidth)) {
                        continue
                    }
                    if (!overlapsAny(cx, cy)) {
                        // 按椭圆归一化距离评分，挑离核心最紧凑且符合随机包络的位置
                        val normX = cx / (aspect * shape)
                        val normY = cy / shape
                        val score = normX * normX + normY * normY
                        if (score < bestScore) {
                            bestScore = score
                            bestCx = cx
                            bestCy = cy
                        }
                        foundCount++
                        if (foundCount >= 14) break
                    }
                }

                list.add(
                    PlacedWordBox(
                        cx = bestCx,
                        cy = bestCy,
                        halfCollideW = halfCollideW,
                        halfCollideH = halfCollideH,
                        halfBoundW = halfBoundW,
                        halfBoundH = halfBoundH,
                    ),
                )
            }
            placementCache.key = placeKey
            placementCache.placed = list
            list
        }

        var minX = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (box in placed) {
            minX = min(minX, box.cx - box.halfBoundW)
            maxX = max(maxX, box.cx + box.halfBoundW)
            minY = min(minY, box.cy - box.halfBoundH)
            maxY = max(maxY, box.cy + box.halfBoundH)
        }

        val cloudCenterX = (minX + maxX) / 2f
        val cloudHeight = (maxY - minY).coerceAtLeast(0f)
        val layoutHeight = (cloudHeight + verticalPadPx * 2f).roundToInt().coerceAtLeast(0)

        layout(maxWidth, layoutHeight) {
            for (index in placeables.indices) {
                val placeable = placeables[index]
                val box = placed[index]
                val angleDeg = angles.getOrElse(index) { 0f }
                val centerX = (maxWidth / 2f + (box.cx - cloudCenterX))
                    .coerceIn(box.halfBoundW, (maxWidth - box.halfBoundW).coerceAtLeast(box.halfBoundW))
                val centerY = verticalPadPx + (box.cy - minY)
                placeable.placeWithLayer(
                    x = (centerX - placeable.width / 2f).roundToInt(),
                    y = (centerY - placeable.height / 2f).roundToInt(),
                ) {
                    rotationZ = angleDeg
                }
            }
        }
    }
}
