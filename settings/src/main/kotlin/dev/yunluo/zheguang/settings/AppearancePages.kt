// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import dev.yunluo.zheguang.core.AppearanceCopyPart
import dev.yunluo.zheguang.core.AppearanceScope
import dev.yunluo.zheguang.core.KeyboardLayoutKind
import dev.yunluo.zheguang.core.ThemePackage
import java.io.File
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.extended.Import
import top.yukonga.miuix.kmp.icon.extended.Undo
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.icon.extended.Share
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import dev.yunluo.zheguang.imeview.CandidateStripView
import dev.yunluo.zheguang.imeview.KeyIconRes
import dev.yunluo.zheguang.core.ColorContrast
import dev.yunluo.zheguang.core.KeyAppearance
import dev.yunluo.zheguang.core.KeyIcon
import dev.yunluo.zheguang.core.KeyStyleIds
import dev.yunluo.zheguang.core.KeyboardBackgroundImage
import dev.yunluo.zheguang.core.KeyboardFonts
import dev.yunluo.zheguang.core.KeyboardLook
import dev.yunluo.zheguang.core.KeyboardMetricsCalculator
import dev.yunluo.zheguang.core.KeyboardOrientation
import dev.yunluo.zheguang.core.KeyboardThemeMode
import dev.yunluo.zheguang.core.ToolBarShortcuts
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Background
import top.yukonga.miuix.kmp.icon.extended.Delete
import top.yukonga.miuix.kmp.icon.extended.Image
import top.yukonga.miuix.kmp.icon.extended.Layers
import top.yukonga.miuix.kmp.icon.extended.Ok
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.icon.extended.Theme
import top.yukonga.miuix.kmp.icon.extended.Tune
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 外观页的分段，切换只换下面的控件，预览一直在顶部。 */
internal enum class AppearanceSection(val label: String) {
    PRESET("预设"),
    GENERAL("整体"),
    BACKGROUND("背景"),
    KEYS("按键"),
    TOOLBAR("工具栏"),
    STICKER("贴图"),
    FONT("文字"),
}

/**
 * 键盘外观页：所有外观设置都在这一页完成。
 *
 * 顶部是真键盘预览与分段切换，软键盘收起时常驻顶部，呼出时并进滚动区；
 * 预览上的手势跟着分段走：背景分段拖动背景图，按键分段点键选中，贴图分段拖动、缩放、旋转贴图。
 *
 * @param twoPane 宽屏时左栏常驻预览、右栏滚动设置项
 * @param paneTop 双栏时两栏顶部让出的状态栏高度
 */
@Composable
internal fun AppearanceTabPage(
    model: SettingsModel,
    modifier: Modifier = Modifier,
    bottomSpacer: Dp = 24.dp,
    imeVisible: Boolean = false,
    imeShiftPx: () -> Int = { 0 },
    twoPane: Boolean = false,
    paneTop: Dp = 0.dp,
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val state = model.activeState()
    var section by rememberSaveable { mutableStateOf(AppearanceSection.PRESET) }
    // 正在编辑哪一套外观配置：输入法布局固定，朝向与深浅色各一套
    val appearanceScope = model.activeAppearanceScope()
    val layout = appearanceScope.layout
    val orientation = appearanceScope.orientation
    val mode = appearanceScope.mode

    val selectedState = remember(layout, state.inputLayout, state.inputLanguage) { mutableStateOf<Set<String>>(emptySet()) }
    var selected by selectedState
    var perKey by rememberSaveable { mutableStateOf(false) }
    val draft = rememberLookDraft()
    val handle = remember { PreviewHandle() }
    val pickSpec = remember(
        layout,
        state.inputLayout,
        state.inputLanguage,
        state.editRowPreset,
        state.editRowClassic,
        state.editRowCompact,
        state.editRowNine,
        state.toolBarTools,
        state.toolbarAppIcon,
    ) {
        activePreviewLayoutSpec(
            context = context,
            inputLayout = state.inputLayout,
            inputLanguage = state.inputLanguage,
            showToolbar = true,
        )
    }
    val layoutIds = remember(pickSpec) { KeyStyleIds.idsIn(pickSpec) }
    // 分段内容的滚动位置；试打字时要把输入框顶到键盘上方
    val contentScroll = rememberScrollState()

    // 换分段、换布局、换朝向或换深浅色时丢掉没提交的预览改动
    LaunchedEffect(section, layout, state.inputLayout, state.inputLanguage, orientation, mode) { draft.clear() }
    // 设备真的转了向，预览跟着换到当前朝向
    LaunchedEffect(configuration.orientation) {
        val scope = model.appearanceScope
        model.setAppearanceScope(AppearanceScope(scope.layout, defaultPreviewOrientation(context), scope.mode))
    }

    val toggleKey: (String) -> Unit = { id ->
        val current = selectedState.value
        selectedState.value = if (id in current) current - id else current + id
    }

    @Composable
    fun Header(previewMaxHeight: Dp?, previewLayoutWidth: Dp? = null) {
        val picking = section == AppearanceSection.STICKER || (section == AppearanceSection.KEYS && perKey)
        val scope = appearanceScope
        val headerLayout = scope.layout
        val headerOrientation = scope.orientation
        val headerMode = scope.mode
        val headerLayoutIds = layoutIds
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            KeyboardLivePreview(
                state = state,
                layout = headerLayout,
                orientation = headerOrientation,
                mode = headerMode,
                draft = draft,
                selectedKeyIds = if (picking) selected else emptySet(),
                onKeyPicked = if (section == AppearanceSection.KEYS && perKey) toggleKey else null,
                handle = handle,
                maxHeight = previewMaxHeight,
                layoutWidth = previewLayoutWidth,
                candidateRow = { width -> CandidateSampleStrip(model, draft, width) },
                overlay = {
                    when (section) {
                        AppearanceSection.BACKGROUND -> BackgroundGestureLayer(model, draft, headerOrientation)
                        AppearanceSection.TOOLBAR -> ToolbarBackgroundGestureLayer(model, draft)
                        AppearanceSection.STICKER -> StickerGestureLayer(model, draft, handle, selectedState, toggleKey)
                        else -> Unit
                    }
                },
            )
            // 输入法布局只读，朝向与深浅色各占一个胶囊；选键时快速选择另起一行
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PreviewToolSwitches(
                    orientation = headerOrientation,
                    onOrientation = { model.setAppearanceScope(AppearanceScope(headerLayout, it, headerMode)) },
                    mode = headerMode,
                    onThemeMode = { model.setAppearanceScope(AppearanceScope(headerLayout, headerOrientation, it)) },
                )
                if (picking) {
                    QuickSelectBar(
                        layoutIds = headerLayoutIds,
                        selected = selected,
                        onSelect = { selected = it },
                    )
                }
            }
            SectionTabs(selected = section, onSelect = { section = it })
        }
    }

    // 当前分段要改的控件，加上页尾的试打框
    @Composable
    fun SectionContent() {
        when (section) {
            AppearanceSection.PRESET -> PresetSection(model, handle, appearanceScope)
            AppearanceSection.GENERAL -> GeneralSection(model)
            AppearanceSection.BACKGROUND -> BackgroundSection(model, draft, orientation)
            AppearanceSection.KEYS -> KeySection(
                model = model,
                draft = draft,
                perKey = perKey,
                onPerKey = { perKey = it },
                selected = selected,
                layoutIds = layoutIds,
            )
            AppearanceSection.TOOLBAR -> ToolbarSection(model, draft)
            AppearanceSection.STICKER -> StickerSection(model, draft, selected, layoutIds)
            AppearanceSection.FONT -> FontSection(model, draft)
        }
        KeyboardTestGroup(contentScroll, imeVisible)
        Spacer(modifier = Modifier.height(bottomSpacer))
    }

    // 预览头在键盘弹出时要从滚动区外移到滚动区顶部；用 movableContentOf 保持同一个预览实例，
    // 否则 KeyboardLivePreview 会重建，预览框和滑块会闪一下。
    val latestHeader = rememberUpdatedState<@Composable () -> Unit> { Header(null) }
    val movingHeader = remember { movableContentOf { latestHeader.value() } }

    if (twoPane) {
        Row(
            modifier = modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(TWO_PANE_GAP),
        ) {
            // 左栏只放预览与分段：图形要一直画着，也要一直能接受手势，所以不进滚动区；键盘按栏宽排版，在栏里居中
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(top = paneTop + 8.dp, bottom = 8.dp),
                contentAlignment = if (imeVisible) Alignment.TopCenter else Alignment.Center,
            ) {
                val previewMaxHeight = (maxHeight - HEADER_CHROME_HEIGHT)
                    .coerceIn(TWO_PANE_PREVIEW_MIN_HEIGHT, TWO_PANE_PREVIEW_MAX_HEIGHT)
                Header(previewMaxHeight, previewLayoutWidth = maxWidth - PREVIEW_SIDE_PADDING * 2)
            }
            // 滚动视口随键盘缩，试打框才能滚到键盘上方
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .imePadding()
                    .verticalScroll(contentScroll),
            ) {
                Spacer(modifier = Modifier.height(paneTop + 8.dp))
                SectionContent()
            }
        }
    } else {
        Column(modifier = modifier.fillMaxSize()) {
            if (!imeVisible) movingHeader()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .imePadding()
                    .verticalScroll(contentScroll),
            ) {
                if (imeVisible) movingHeader()
                SectionContent()
            }
        }
    }
}

/** 预览下面的分段切换。 */
@Composable
private fun SectionTabs(selected: AppearanceSection, onSelect: (AppearanceSection) -> Unit) {
    SegmentedPills(
        options = AppearanceSection.entries.map { it.label },
        selectedIndex = selected.ordinal,
        onSelect = { onSelect(AppearanceSection.entries[it]) },
        fill = true,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 6.dp),
    )
}

/** 主题预设列表的两个分类。 */
private enum class PresetTab(val label: String) {
    BUILTIN("基础预设"),
    MINE("我的预设"),
}

/**
 * 预设：基础预设与我的预设一键换上，点一下「当前主题」存成新预设，也可以导入、导出 `.77ime` 主题文件。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PresetSection(model: SettingsModel, handle: PreviewHandle, appearance: AppearanceScope) {
    val context = LocalContext.current
    val state = model.activeState()
    val tabActive = LocalTabActive.current
    val scope = rememberCoroutineScope()
    // 预设增删后加一，让列表重新读一遍目录
    var tick by remember { mutableIntStateOf(0) }
    var tab by rememberSaveable { mutableStateOf(PresetTab.BUILTIN) }
    var activeKey by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var showSaveDialog by remember { mutableStateOf(false) }
    // 等系统文件选择器返回时要导出的东西：用户预设文件、基础预设，或者双空表示当前外观
    var pendingExportFile by remember { mutableStateOf<File?>(null) }
    var pendingExportBuiltin by remember { mutableStateOf<BuiltinPresets.Preset?>(null) }
    var showCopy by rememberSaveable { mutableStateOf(false) }
    // 点卡片只选中，动作在缩略图下面那行里选
    var selectedKey by rememberSaveable { mutableStateOf<String?>(null) }
    // 刚导入的主题包，选完要换上哪几套再落盘
    var pendingImport by remember { mutableStateOf<ThemePackage.Contents?>(null) }
    // 两个还原动作都要再确认一次
    var confirmResetScope by remember { mutableStateOf(false) }
    var confirmResetAll by remember { mutableStateOf(false) }
    val presets by produceState<List<ThemePresets.Preset>?>(null, tabActive, tick, ThemePresets.revision) {
        if (!tabActive && value == null) return@produceState
        value = withContext(Dispatchers.IO) { ThemePresets.list(context) }
    }

    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    fun run(work: suspend () -> String?) {
        if (busy) return
        busy = true
        scope.launch {
            val message = runCatching { work() }.getOrElse { it.message ?: "出错了" }
            busy = false
            message?.let(::toast)
        }
    }

    fun applyPreset(preset: ThemePresets.Preset) = run {
        withContext(Dispatchers.IO) { ThemePresets.apply(context, ThemePresets.read(preset.file)) }
        model.reload()
        val key = "file:${preset.file.absolutePath}"
        activeKey = key
        selectedKey = key
        "已换上「${preset.name}」"
    }

    fun applyBuiltinPreset(preset: BuiltinPresets.Preset) = run {
        withContext(Dispatchers.IO) { ThemePresets.apply(context, BuiltinPresets.toContents(preset)) }
        model.reload()
        val key = "builtin:${preset.id}"
        activeKey = key
        selectedKey = key
        "已换上「${preset.name}」"
    }

    fun overwritePreset(preset: ThemePresets.Preset) {
        val snapshot = handle.snapshot()
        run {
            withContext(Dispatchers.IO) {
                ThemePresets.overwrite(preset.file, ThemePresets.capture(context, preset.name, snapshot))
            }
            activeKey = "file:${preset.file.absolutePath}"
            tick++
            "已覆盖保存「${preset.name}」"
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        run {
            // 先读进来校验一遍，挑完要哪几套配置再存预设、再换上
            val contents = withContext(Dispatchers.IO) { ThemePresets.readFrom(context, uri) }
            pendingImport = contents
            null
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val sourceFile = pendingExportFile
        val sourceBuiltin = pendingExportBuiltin
        pendingExportFile = null
        pendingExportBuiltin = null
        if (uri == null) return@rememberLauncherForActivityResult
        // 导出当前外观时现在就截预览图，截图只能在主线程
        val snapshot = if (sourceFile == null && sourceBuiltin == null) handle.snapshot() else null
        run {
            withContext(Dispatchers.IO) {
                val contents = when {
                    sourceFile != null -> ThemePresets.read(sourceFile)
                    sourceBuiltin != null -> ThemeScopeImport.withPreview(context, BuiltinPresets.toContents(sourceBuiltin))
                    else -> ThemePresets.capture(context, "我的晢珖主题", snapshot)
                }
                ThemePresets.exportTo(context, uri, contents)
            }
            "已导出，可以发给别人用了"
        }
    }

    // 当前主题卡片用和保存预设同一套缩略图；只在外观页在前台且外观键真的变了时在后台重画，避免拖慢其它页面
    val appearanceKey = state.appearanceRenderKey()
    val currentThumb by produceState<ImageBitmap?>(null, tabActive, handle, appearance, appearanceKey) {
        if (!tabActive) return@produceState
        withFrameNanos { }
        value = withContext(Dispatchers.Default) {
            handle.snapshot(PRESET_CARD_THUMB_PX)?.asImageBitmap()
        }
    }

    if (showSaveDialog) {
        SavePresetDialog(
            suggestedName = "我的主题 ${(presets?.size ?: 0) + 1}",
            onDismiss = { showSaveDialog = false },
            onConfirm = { inputName ->
                showSaveDialog = false
                val name = inputName.trim().ifEmpty { "我的主题 ${(presets?.size ?: 0) + 1}" }
                val snapshot = handle.snapshot()
                run {
                    val file = withContext(Dispatchers.IO) {
                        ThemePresets.save(context, ThemePresets.capture(context, name, snapshot))
                    }
                    val key = "file:${file.absolutePath}"
                    activeKey = key
                    selectedKey = key
                    tab = PresetTab.MINE
                    tick++
                    "已存为「$name」"
                }
            },
        )
    }

    // 导入后先让人挑要换上哪几套配置
    pendingImport?.let { contents ->
        ThemeScopesDialog(
            contents = contents,
            onDismiss = { pendingImport = null },
            onConfirm = { scopes ->
                pendingImport = null
                run {
                    withContext(Dispatchers.IO) {
                        ThemePresets.save(context, ThemeScopeImport.withPreview(context, contents))
                        ThemeScopeImport.applySelection(context, contents, scopes)
                    }
                    model.reload()
                    tab = PresetTab.MINE
                    tick++
                    activeKey = null
                    "已换上「${contents.name}」的 ${scopes.size} 套配置"
                }
            },
        )
    }

    SettingsGroup(title = "主题预设") {
        val list = presets
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SegmentedPills(
                options = PresetTab.entries.map { it.label },
                selectedIndex = tab.ordinal,
                onSelect = {
                    tab = PresetTab.entries[it]
                    selectedKey = null
                },
                fill = true,
            )
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                // 一行固定两张卡，宽度按可用宽度平分
                val cardWidth = ((maxWidth - PRESET_CARD_GAP * 2) / 2).coerceAtLeast(88.dp)
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(PRESET_CARD_GAP),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CurrentThemeCard(
                            image = currentThumb,
                            width = cardWidth,
                            onClick = { if (!busy) showSaveDialog = true },
                        )
                        when (tab) {
                            PresetTab.BUILTIN -> {
                                BuiltinPresets.all.forEach { builtin ->
                                    val key = "builtin:${builtin.id}"
                                    BuiltinPresetCard(
                                        preset = builtin,
                                        active = key == activeKey,
                                        selected = key == selectedKey,
                                        width = cardWidth,
                                        onClick = { selectedKey = if (selectedKey == key) null else key },
                                        onApply = { applyBuiltinPreset(builtin) },
                                        onExport = {
                                            pendingExportFile = null
                                            pendingExportBuiltin = builtin
                                            exportLauncher.launch(ThemePresets.fileNameOf(builtin.name))
                                        },
                                    )
                                }
                            }
                            PresetTab.MINE -> {
                                list.orEmpty().forEach { preset ->
                                    val key = "file:${preset.file.absolutePath}"
                                    PresetCard(
                                        preset = preset,
                                        active = key == activeKey,
                                        selected = key == selectedKey,
                                        width = cardWidth,
                                        onClick = { selectedKey = if (selectedKey == key) null else key },
                                        onApply = { applyPreset(preset) },
                                        onOverwrite = { overwritePreset(preset) },
                                        onExport = {
                                            pendingExportBuiltin = null
                                            pendingExportFile = preset.file
                                            exportLauncher.launch(ThemePresets.fileNameOf(preset.name))
                                        },
                                        onDelete = {
                                            preset.file.delete()
                                            ThemePresets.touch()
                                            if (activeKey == key) activeKey = null
                                            if (selectedKey == key) selectedKey = null
                                            tick++
                                            toast("已删除「${preset.name}」")
                                        },
                                    )
                                }
                            }
                        }
                    }
                    if (tab == PresetTab.MINE) {
                        if (list == null) {
                            Text(
                                text = "正在读取…",
                                fontSize = 13.sp,
                                color = MiuixTheme.colorScheme.onBackgroundVariant,
                            )
                        } else if (list.isEmpty()) {
                            Text(
                                text = "还没有保存的主题预设。点一下「当前主题」上的加号即可存一份，以后点一下就能换回来",
                                fontSize = 13.sp,
                                color = MiuixTheme.colorScheme.onBackgroundVariant,
                            )
                        }
                    }
                }
            }
        }
    }

    SettingsGroup(title = "复制给其他键盘") {
        ArrowPreference(
            title = "复制「${appearance.label}」的外观",
            startAction = { SettingIcon(MiuixIcons.Layers) },
            onClick = { showCopy = true },
        )
    }

    if (showCopy) {
        CopyAppearanceDialog(
            scope = appearance,
            onDismiss = { showCopy = false },
            onConfirm = { parts, targets ->
                showCopy = false
                run {
                    withContext(Dispatchers.IO) {
                        targets.forEach { target ->
                            ZgSettings.copyAppearance(context, appearance, target, parts)
                        }
                    }
                    model.reload()
                    "已复制到${targets.joinToString("、") { it.label }}"
                }
            },
        )
    }

    SettingsGroup(title = "分享") {
        ArrowPreference(
            title = "导入主题文件",
            startAction = { SettingIcon(MiuixIcons.Import) },
            onClick = { importLauncher.launch(arrayOf("*/*")) },
        )
        GroupDivider()
        ArrowPreference(
            title = "导出当前外观",
            startAction = { SettingIcon(MiuixIcons.Share) },
            onClick = {
                pendingExportFile = null
                pendingExportBuiltin = null
                exportLauncher.launch(ThemePresets.fileNameOf("我的晢珖主题"))
            },
        )
        GroupDivider()
        ArrowPreference(
            title = "还原当前键盘为默认",
            startAction = { SettingIcon(MiuixIcons.Undo) },
            onClick = { confirmResetScope = true },
        )
        GroupDivider()
        ArrowPreference(
            title = "还原所有键盘为默认",
            titleColor = BasicComponentDefaults.titleColor(color = MiuixTheme.colorScheme.error),
            startAction = { SettingIcon(MiuixIcons.Refresh, tint = MiuixTheme.colorScheme.error) },
            onClick = { confirmResetAll = true },
        )
    }

    if (confirmResetScope) {
        // 主主题那套还原后，其余没单独设置过的键盘也会跟着回到默认
        val isMain = ZgSettings.appearanceMainScope(context) == appearance
        ResetConfirmDialog(
            title = "还原当前键盘为默认？",
            summary = if (isMain) {
                "「${appearance.label}」是主主题，还原后其余没单独设置过的键盘也会回到默认。存好的主题预设不受影响。"
            } else {
                "「${appearance.label}」会回到默认，之后跟着主主题一起变。存好的主题预设不受影响。"
            },
            onDismiss = { confirmResetScope = false },
            onConfirm = {
                confirmResetScope = false
                run {
                    withContext(Dispatchers.IO) { ZgSettings.resetAppearanceScope(context, appearance) }
                    model.reload()
                    tick++
                    activeKey = null
                    "已还原「${appearance.label}」"
                }
            },
        )
    }

    if (confirmResetAll) {
        ResetConfirmDialog(
            title = "还原所有键盘为默认？",
            summary = "八套配置与主题配色都会回到默认，用到的素材文件不会删；存好的主题预设不受影响。",
            onDismiss = { confirmResetAll = false },
            onConfirm = {
                confirmResetAll = false
                run {
                    withContext(Dispatchers.IO) { ThemePresets.resetToDefault(context) }
                    model.reload()
                    tick++
                    activeKey = null
                    "已还原所有键盘为默认"
                }
            },
        )
    }
}

/** 还原类操作前的确认框。 */
@Composable
private fun ResetConfirmDialog(
    title: String,
    summary: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    CenteredDialog(
        show = true,
        title = title,
        summary = summary,
        onDismissRequest = onDismiss,
    ) {
        Row(
            horizontalArrangement = Arrangement.End,
            modifier = Modifier.fillMaxWidth(),
        ) {
            TextButton(text = "取消", onClick = onDismiss)
            Spacer(modifier = Modifier.width(8.dp))
            TextButton(
                text = "还原",
                colors = ButtonDefaults.textButtonColorsPrimary(),
                onClick = onConfirm,
            )
        }
    }
}

/** 保存当前外观为预设的起名对话框。 */
@Composable
private fun SavePresetDialog(
    suggestedName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    CenteredDialog(
        show = true,
        title = "保存当前外观",
        summary = "保存后可在「我的预设」中随时换回或导出。",
        onDismissRequest = onDismiss,
    ) {
        TextField(
            value = name,
            onValueChange = { name = it.take(PRESET_NAME_MAX) },
            modifier = Modifier.fillMaxWidth(),
            label = "给这套外观起个名字（默认：$suggestedName）",
            useLabelAsPlaceholder = true,
            singleLine = true,
        )
        Spacer(modifier = Modifier.height(14.dp))
        Row(
            horizontalArrangement = Arrangement.End,
            modifier = Modifier.fillMaxWidth(),
        ) {
            TextButton(text = "取消", onClick = onDismiss)
            Spacer(modifier = Modifier.width(8.dp))
            TextButton(
                text = "保存",
                colors = ButtonDefaults.textButtonColorsPrimary(),
                onClick = { onConfirm(name) },
            )
        }
    }
}

/** 当前主题卡片：缩略图压暗并叠一个加号，点一下即可起名并存为预设。 */
@Composable
private fun CurrentThemeCard(image: ImageBitmap?, width: Dp, onClick: () -> Unit) {
    val outerShape = RoundedCornerShape(16.dp)
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .width(width)
            .clip(outerShape)
            .clickable { onClick() }
            .padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(PRESET_THUMB_RATIO)
                .clip(shape)
                .background(MiuixTheme.colorScheme.surfaceContainer)
                .border(
                    width = 2.5.dp,
                    color = MiuixTheme.colorScheme.primary,
                    shape = shape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (image != null) {
                Image(
                    bitmap = image,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(shape),
                )
            } else {
                Text(text = "Aa", fontSize = 18.sp, color = MiuixTheme.colorScheme.onBackgroundVariant)
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.42f)),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.size(28.dp)) {
                    val stroke = 2.5.dp.toPx()
                    val half = size.minDimension / 2f
                    drawLine(
                        color = Color.White,
                        start = Offset(half, 0f),
                        end = Offset(half, size.height),
                        strokeWidth = stroke,
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = Color.White,
                        start = Offset(0f, half),
                        end = Offset(size.width, half),
                        strokeWidth = stroke,
                        cap = StrokeCap.Round,
                    )
                }
            }
        }
        Text(
            text = "保存当前主题",
            fontSize = 13.sp,
            color = MiuixTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
        )
    }
}

/** 预设卡片缩略图缓存：切外观分段回来直接复用，不必重画 8 套基础预设。 */
private val presetThumbnailCache = LruCache<String, ImageBitmap>(24)

/**
 * 创意工坊基础预设卡片：缩略图按需在后台画一次并缓存，点一下选中后出现「应用 / 导出」。
 */
@Composable
private fun BuiltinPresetCard(
    preset: BuiltinPresets.Preset,
    active: Boolean,
    selected: Boolean,
    width: Dp,
    onClick: () -> Unit,
    onApply: () -> Unit,
    onExport: () -> Unit,
) {
    val context = LocalContext.current
    val tabActive = LocalTabActive.current
    val cacheKey = "builtin:${preset.id}"
    val thumbnail by produceState<ImageBitmap?>(presetThumbnailCache.get(cacheKey), tabActive, cacheKey) {
        if (value != null || !tabActive) return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching {
                ThemeScopeImport.previewBitmap(
                    context = context,
                    contents = BuiltinPresets.toContents(preset),
                    widthPx = PRESET_CARD_THUMB_PX,
                )?.asImageBitmap()
            }.getOrNull()
        }?.also { presetThumbnailCache.put(cacheKey, it) }
    }
    PresetCardShell(
        image = thumbnail,
        name = preset.name,
        active = active,
        selected = selected,
        width = width,
        onClick = onClick,
    ) {
        PresetAction("应用", primary = true, onClick = onApply)
        PresetAction("导出", primary = false, onClick = onExport)
    }
}

/**
 * 一个用户保存的预设：缩略图加名字，点一下只是选中，选中的缩略图下面多出「应用 / 覆盖 / 导出 / 删除」。
 *
 * @param active 这一套是不是已经换上去了
 * @param selected 是不是刚点中的那张卡
 */
@Composable
private fun PresetCard(
    preset: ThemePresets.Preset,
    active: Boolean,
    selected: Boolean,
    width: Dp,
    onClick: () -> Unit,
    onApply: () -> Unit,
    onOverwrite: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val tabActive = LocalTabActive.current
    val cacheKey = "file:${preset.file.absolutePath}@${preset.file.lastModified()}"
    val thumbnail by produceState<ImageBitmap?>(presetThumbnailCache.get(cacheKey), tabActive, cacheKey) {
        if (value != null || !tabActive) return@produceState
        val bytes = preset.preview
        value = if (bytes != null) {
            withContext(Dispatchers.IO) { runCatching { decodePreviewBitmap(bytes)?.asImageBitmap() }.getOrNull() }
        } else {
            // 老主题文件没带预览图：按它自己的配置现画一张
            withContext(Dispatchers.IO) {
                runCatching {
                    ThemePresets.read(preset.file).let {
                        ThemeScopeImport.previewBitmap(context, it, widthPx = PRESET_CARD_THUMB_PX)
                    }?.asImageBitmap()
                }.getOrNull()
            }
        }?.also { presetThumbnailCache.put(cacheKey, it) }
    }
    PresetCardShell(
        image = thumbnail,
        name = preset.name,
        active = active,
        selected = selected,
        width = width,
        onClick = onClick,
    ) {
        PresetAction("应用", primary = true, onClick = onApply)
        PresetAction("覆盖", primary = false, onClick = onOverwrite)
        PresetAction("导出", primary = false, onClick = onExport)
        PresetAction("删除", primary = false, onClick = onDelete)
    }
}

/** 预设卡片共用的缩略图、标题与选中后的操作行。 */
@Composable
private fun PresetCardShell(
    image: ImageBitmap?,
    name: String,
    active: Boolean,
    selected: Boolean,
    width: Dp,
    onClick: () -> Unit,
    actions: @Composable RowScope.() -> Unit,
) {
    val outerShape = RoundedCornerShape(16.dp)
    val thumbShape = RoundedCornerShape(12.dp)
    val primary = MiuixTheme.colorScheme.primary
    Column(
        modifier = Modifier
            .width(width)
            .clip(outerShape)
            .then(
                if (selected) {
                    Modifier
                        .background(primary.copy(alpha = 0.08f), outerShape)
                        .border(width = 2.dp, color = primary, shape = outerShape)
                } else {
                    Modifier
                },
            )
            .clickable { onClick() }
            .padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(PRESET_THUMB_RATIO)
                .clip(thumbShape)
                .background(MiuixTheme.colorScheme.surfaceContainer)
                .border(
                    width = if (!selected && active) 2.dp else 1.dp,
                    color = if (!selected && active) primary else MiuixTheme.colorScheme.outline,
                    shape = thumbShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (image != null) {
                Image(
                    bitmap = image,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(thumbShape),
                )
            } else {
                Text(text = "Aa", fontSize = 18.sp, color = MiuixTheme.colorScheme.onBackgroundVariant)
            }
        }
        Text(
            text = name,
            fontSize = 13.sp,
            maxLines = 1,
            color = when {
                selected -> primary
                active -> primary
                else -> MiuixTheme.colorScheme.onSurface
            },
            modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
        )
        if (selected) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                actions()
            }
        }
    }
}

/** 预设卡片下面那排气泡小动作之一，等分整行宽度以对齐卡片左右边框。 */
@Composable
private fun RowScope.PresetAction(label: String, primary: Boolean, onClick: () -> Unit) {
    val background = if (primary) {
        MiuixTheme.colorScheme.primary
    } else {
        MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    }
    val textColor = if (primary) {
        MiuixTheme.colorScheme.onPrimary
    } else {
        MiuixTheme.colorScheme.onSurface.copy(alpha = 0.8f)
    }
    Text(
        text = label,
        fontSize = 11.sp,
        maxLines = 1,
        textAlign = TextAlign.Center,
        color = textColor,
        modifier = Modifier
            .weight(1f)
            .clip(CircleShape)
            .background(background)
            .clickable { onClick() }
            .padding(vertical = 5.dp),
    )
}

/** 预设卡片区里的一句说明。 */
/**
 * 复制外观对话框：勾选要复制的分段与目标配置，各有「全选」。
 *
 * @param scope 当前正在编辑的那一套配置，复制它的内容
 * @param onConfirm 选中的分段与目标配置
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CopyAppearanceDialog(
    scope: AppearanceScope,
    onDismiss: () -> Unit,
    onConfirm: (Set<AppearanceCopyPart>, List<AppearanceScope>) -> Unit,
) {
    val targets = remember(scope) { AppearanceScope.all.filter { it != scope } }
    // 按「朝向 × 深浅色」分组，目标默认全不选，避免一打开就误覆盖
    val targetGroups = remember(targets) {
        KeyboardOrientation.entries.flatMap { orientation ->
            KeyboardThemeMode.entries.map { mode ->
                CopyTargetGroup(
                    orientation = orientation,
                    mode = mode,
                    scopes = targets.filter { it.orientation == orientation && it.mode == mode },
                )
            }
        }.filter { it.scopes.isNotEmpty() }
    }
    // 选中项存名字：枚举与 AppearanceScope 都不能直接进 rememberSaveable
    var pickedParts by remember { mutableStateOf(AppearanceCopyPart.entries.map { it.name }.toSet()) }
    var pickedTargets by remember { mutableStateOf(emptySet<String>()) }
    val parts = AppearanceCopyPart.entries.filter { it.name in pickedParts }
    val toScopes = targets.filter { it.code in pickedTargets }

    Dialog(onDismissRequest = onDismiss) {
        SettingsCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "复制外观",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Text(
                    text = "把「${scope.label}」这一套复制过去，目标那套原来的设置会被覆盖",
                    fontSize = 11.sp,
                    color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                )
                CopyChoiceTitle(
                    title = "复制什么",
                    allPicked = parts.size == AppearanceCopyPart.entries.size,
                    onToggleAll = {
                        pickedParts = if (parts.size == AppearanceCopyPart.entries.size) {
                            emptySet()
                        } else {
                            AppearanceCopyPart.entries.map { it.name }.toSet()
                        }
                    },
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AppearanceCopyPart.entries.forEach { part ->
                        CopyChoiceChip(
                            label = part.label,
                            selected = part in parts,
                            onClick = {
                                pickedParts = if (part in parts) {
                                    pickedParts - part.name
                                } else {
                                    pickedParts + part.name
                                }
                            },
                        )
                    }
                }
                CopyChoiceTitle(
                    title = "复制到",
                    allPicked = toScopes.size == targets.size,
                    onToggleAll = {
                        pickedTargets = if (toScopes.size == targets.size) {
                            emptySet()
                        } else {
                            targets.map { it.code }.toSet()
                        }
                    },
                )
                targetGroups.forEach { group ->
                    CopyTargetSection(title = "${group.orientation.label} · ${group.mode.label}")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        group.scopes.forEach { target ->
                            CopyChoiceChip(
                                label = target.layout.label,
                                selected = target in toScopes,
                                onClick = {
                                    pickedTargets = if (target in toScopes) {
                                        pickedTargets - target.code
                                    } else {
                                        pickedTargets + target.code
                                    }
                                },
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(text = "取消", onClick = onDismiss)
                    TextButton(
                        text = "复制",
                        enabled = parts.isNotEmpty() && toScopes.isNotEmpty(),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        onClick = { onConfirm(parts.toSet(), toScopes) },
                    )
                }
            }
        }
    }
}

/** 复制目标按朝向和深浅色分在一组。 */
private data class CopyTargetGroup(
    val orientation: KeyboardOrientation,
    val mode: KeyboardThemeMode,
    val scopes: List<AppearanceScope>,
)

/** 复制目标分组标题。 */
@Composable
private fun CopyTargetSection(title: String) {
    Text(
        text = title,
        fontSize = 11.sp,
        color = MiuixTheme.colorScheme.onBackgroundVariant.copy(alpha = 0.75f),
        modifier = Modifier.padding(top = 2.dp),
    )
}

/** 一行小标题，右边是「全选 / 全不选」。 */
@Composable
private fun CopyChoiceTitle(title: String, allPicked: Boolean, onToggleAll: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
        )
        Text(
            text = if (allPicked) "全不选" else "全选",
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.primary,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onToggleAll)
                .padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/** 复制对话框里的一格多选胶囊。 */
@Composable
private fun CopyChoiceChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val primary = MiuixTheme.colorScheme.primary
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) primary.copy(alpha = 0.14f) else MiuixTheme.colorScheme.surfaceContainer)
            .border(
                width = if (selected) 1.5.dp else 0.5.dp,
                color = if (selected) primary else MiuixTheme.colorScheme.outline.copy(alpha = 0.35f),
                shape = RoundedCornerShape(16.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) primary else MiuixTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun PresetHint(text: String) {
    Text(
        text = text,
        fontSize = 13.sp,
        color = MiuixTheme.colorScheme.onBackgroundVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
    )
}

/** 整体：主题与配色、按键气泡。 */
@Composable
private fun GeneralSection(model: SettingsModel) {
    val state = model.activeState()
    SettingsGroup(title = "主题与配色") {
        OverlayDropdownPreference(
            items = ThemeOptions.labels,
            selectedIndex = ThemeOptions.indexOf(state.themeMode),
            title = "外观模式",
            summary = ThemeOptions.labelOf(state.themeMode),
            startAction = { SettingIcon(MiuixIcons.Theme) },
            onSelectedIndexChange = { index -> model.setThemeMode(ThemeOptions.modeAt(index)) },
        )
        GroupDivider()
        OverlayDropdownPreference(
            items = ColorSourceOptions.labels,
            selectedIndex = ColorSourceOptions.indexOf(state.keyboardColorSource),
            title = "配色来源",
            summary = ColorSourceOptions.labelOf(state.keyboardColorSource),
            startAction = { SettingIcon(MiuixIcons.Background) },
            onSelectedIndexChange = { index ->
                model.setKeyboardColorSource(ColorSourceOptions.sourceAt(index))
            },
        )
        if (state.keyboardColorSource == ZgSettings.COLOR_SOURCE_CUSTOM) {
            GroupDivider()
            PaletteSeedGrid(
                selected = state.keyboardSeedColor,
                onSelect = model::setKeyboardSeedColor,
            )
        }
    }

    SettingsGroup(title = "键盘") {
        GlassSwitchPreference(
            title = "按键气泡",
            startAction = { SettingIcon(MiuixIcons.Tune) },
            checked = state.keyPreviewEnabled,
            onCheckedChange = model::setKeyPreviewEnabled,
        )
    }
}

/** 背景：底板的圆角与底色，当前朝向背景图的选图、大小与透明度；图片位置在预览上拖。 */
@Composable
private fun BackgroundSection(
    model: SettingsModel,
    draft: LookDraft,
    orientation: KeyboardOrientation,
) {
    val context = LocalContext.current
    val state = model.activeState()
    val background = state.keyBackgroundImages[orientation]
    val latestOrientation = rememberUpdatedState(orientation)
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }

    fun preview(value: KeyboardBackgroundImage) {
        draft.live { it.copy(look = it.look.copy(backgrounds = it.look.backgrounds.with(orientation, value))) }
    }

    val pickImage = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        importing = true
        scope.launch {
            val file = withContext(Dispatchers.IO) {
                saveAppearanceImage(
                    context = context,
                    uri = uri,
                    dir = ZgSettings.keyBackgroundImageDir(context),
                    prefix = "background",
                    maxPx = BACKGROUND_SAVE_PX,
                )
            }
            importing = false
            if (file == null) {
                Toast.makeText(context, "这张图读不出来", Toast.LENGTH_SHORT).show()
                return@launch
            }
            // 旧图还可能被另一个朝向或旧设置用着，换图后只删没人引用的
            val target = latestOrientation.value
            val previous = model.state.keyBackgroundImages[target].fileName
            model.setKeyBackgroundImageFile(target, file.name)
            ZgSettings.deleteBackgroundImageIfUnused(context, previous)
            KeyboardLookSkins.clearBackgroundImage()
        }
    }

    SettingsGroup(title = "底板") {
        CommitOnReleaseSlider(
            title = "背景圆角",
            value = state.keyboardCornerRadius,
            onLiveChange = { radius -> draft.live { it.copy(boardCornerRadiusDp = radius) } },
            onCommit = {
                model.setKeyboardCornerRadius(it)
                draft.clear()
            },
            startAction = { SettingIcon(MiuixIcons.Tune) },
            valueText = { "${it.toInt()} dp" },
            valueRange = 0f..32f,
            steps = 31,
        )
        GroupDivider()
        CommitOnReleaseSlider(
            title = "底色不透明度",
            value = state.keyboardAlpha,
            onLiveChange = { alpha -> draft.live { it.copy(boardAlpha = alpha) } },
            onCommit = {
                model.setKeyboardAlpha(it)
                draft.clear()
            },
            startAction = { SettingIcon(MiuixIcons.Layers) },
            valueText = { "${(it * 100).toInt()}%" },
            valueRange = 0.2f..1f,
        )
    }

    SettingsGroup(title = "背景图 · ${orientation.label}") {
        ArrowPreference(
            title = if (background.enabled) "更换背景图" else "从相册选择",
            startAction = { SettingIcon(MiuixIcons.Image) },
            onClick = {
                pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
        )
        if (background.enabled) {
            GroupDivider()
            ArrowPreference(
                title = "移除背景图",
                startAction = { SettingIcon(MiuixIcons.Delete) },
                onClick = {
                    val previous = background.fileName
                    model.clearKeyBackgroundImage(orientation)
                    ZgSettings.deleteBackgroundImageIfUnused(context, previous)
                    KeyboardLookSkins.clearBackgroundImage()
                },
            )
        }
    }

    if (background.enabled) {
        SettingsGroup(title = "背景图调整 · ${orientation.label}", hint = "在预览图上拖动位置 · 双指缩放") {
            CommitOnReleaseSlider(
                title = "大小",
                value = background.scale,
                onLiveChange = { preview(background.copy(scale = it)) },
                onCommit = {
                    model.updateKeyBackgroundImage(orientation, scale = it)
                    draft.clear()
                },
                startAction = { SettingIcon(MiuixIcons.Tune) },
                valueText = { "${(it * 100).toInt()}%" },
                valueRange = ZgSettings.MIN_BACKGROUND_IMAGE_SCALE..ZgSettings.MAX_BACKGROUND_IMAGE_SCALE,
            )
            GroupDivider()
            CommitOnReleaseSlider(
                title = "图片不透明度",
                value = background.alpha,
                onLiveChange = { preview(background.copy(alpha = it)) },
                onCommit = {
                    model.updateKeyBackgroundImage(orientation, alpha = it)
                    draft.clear()
                },
                startAction = { SettingIcon(MiuixIcons.Layers) },
                valueText = { "${(it * 100).toInt()}%" },
                valueRange = 0f..1f,
            )
            GroupDivider()
            CommitOnReleaseSlider(
                title = "图片暗色",
                value = background.darken,
                onLiveChange = { preview(background.copy(darken = it)) },
                onCommit = {
                    model.updateKeyBackgroundImage(orientation, darken = it)
                    draft.clear()
                },
                startAction = { SettingIcon(MiuixIcons.Layers) },
                valueText = { "${(it * 100).toInt()}%" },
                valueRange = 0f..1f,
            )
            GroupDivider()
            CommitOnReleaseSlider(
                title = "图片模糊",
                value = background.blur,
                onLiveChange = { preview(background.copy(blur = it)) },
                onCommit = {
                    model.updateKeyBackgroundImage(orientation, blur = it)
                    draft.clear()
                },
                startAction = { SettingIcon(MiuixIcons.Tune) },
                valueText = { "${(it * 100).toInt()}%" },
                valueRange = 0f..1f,
            )
            GroupDivider()
            ArrowPreference(
                title = "重置",
                startAction = { SettingIcon(MiuixIcons.Refresh) },
                onClick = {
                    model.updateKeyBackgroundImage(
                        orientation,
                        scale = 1f,
                        offsetX = 0f,
                        offsetY = 0f,
                        alpha = 1f,
                        darken = ZgSettings.defaultBackgroundDarken(context, model.appearanceScope),
                        blur = 0f,
                    )
                },
            )
        }
    }
}

/** 预览上拖动、捏合当前朝向的背景图，抬手才写设置。 */
@Composable
private fun BoxScope.BackgroundGestureLayer(
    model: SettingsModel,
    draft: LookDraft,
    orientation: KeyboardOrientation,
) {
    if (!model.state.keyBackgroundImages[orientation].enabled) return
    val context = LocalContext.current
    val fileName = model.state.keyBackgroundImages[orientation].fileName
    val mode = model.appearanceScope.mode
    // 图片原始尺寸，用来把拖动收在图片盖满键盘的范围里；预览已经解过一次，这里走缓存
    val imageSize = remember(fileName) {
        KeyboardLookSkins.background(context, fileName)?.let { it.intrinsicWidth to it.intrinsicHeight }
    }
    // 换朝向、换图或换深浅色后必须重置手势状态，否则抬手会写回上一套背景
    val gesture = remember(orientation, fileName, mode) { mutableStateOf<KeyboardBackgroundImage?>(null) }
    Box(
        modifier = Modifier
            .matchParentSize()
            .previewGestures(
                key = Triple(orientation, fileName, mode),
                onTap = {},
                onStart = { gesture.value = model.state.keyBackgroundImages[orientation] },
                onTransform = { pan, zoom, _, area ->
                    val current = gesture.value ?: return@previewGestures
                    val next = current.copy(
                        scale = (current.scale * zoom).coerceIn(
                            ZgSettings.MIN_BACKGROUND_IMAGE_SCALE,
                            ZgSettings.MAX_BACKGROUND_IMAGE_SCALE,
                        ),
                        offsetX = (current.offsetX + pan.x / area.width.coerceAtLeast(1))
                            .coerceIn(-MAX_OFFSET, MAX_OFFSET),
                        offsetY = (current.offsetY + pan.y / area.height.coerceAtLeast(1))
                            .coerceIn(-MAX_OFFSET, MAX_OFFSET),
                    ).let { moved ->
                        val (imageWidth, imageHeight) = imageSize ?: return@let moved
                        moved.coveringBoard(
                            imageWidth = imageWidth.toFloat(),
                            imageHeight = imageHeight.toFloat(),
                            boardWidth = area.width.toFloat(),
                            boardHeight = area.height.toFloat(),
                        )
                    }
                    gesture.value = next
                    draft.live { it.copy(look = it.look.copy(backgrounds = it.look.backgrounds.with(orientation, next))) }
                },
                onEnd = {
                    gesture.value?.let { value ->
                        model.updateKeyBackgroundImage(
                            orientation,
                            scale = value.scale,
                            offsetX = value.offsetX,
                            offsetY = value.offsetY,
                        )
                    }
                    gesture.value = null
                    draft.clear()
                },
            ),
    )
}

/**
 * 按键：键底与边框。作用范围可以是全部按键，也可以是在预览里点选的几个键。
 */
@Composable
private fun KeySection(
    model: SettingsModel,
    draft: LookDraft,
    perKey: Boolean,
    onPerKey: (Boolean) -> Unit,
    selected: Set<String>,
    layoutIds: List<String>,
) {
    val state = model.activeState()
    val ordered = layoutIds.filter { it in selected }
    val customized = state.keyAppearances.filterValues { it.hasBorder || it.hasFill }.keys
    val borderSample = if (perKey) {
        ordered.firstNotNullOfOrNull { state.keyAppearances[it]?.takeIf { look -> look.hasBorder } }
    } else {
        null
    }
    val fillSample = if (perKey) {
        ordered.firstNotNullOfOrNull { state.keyAppearances[it]?.takeIf { look -> look.hasFill } }
    } else {
        null
    }
    val enabled = !perKey || selected.isNotEmpty()

    fun liveGlobal(change: (KeyboardLook) -> KeyboardLook) {
        draft.live { it.copy(look = change(it.look)) }
    }

    fun liveKeys(change: (KeyAppearance) -> KeyAppearance) {
        val ids = selected
        draft.live { it.withKeys(ids, change) }
    }

    fun commitKeys(change: (KeyAppearance) -> KeyAppearance) {
        model.updateKeyAppearances(selected, change)
        draft.clear()
    }

    SettingsGroup(title = "形状与间距") {
        CommitOnReleaseSlider(
            title = "按键圆角",
            value = state.keyCornerRadius,
            onLiveChange = { radius -> draft.live { it.copy(cornerRadiusDp = radius) } },
            onCommit = {
                model.setKeyCornerRadius(it)
                draft.clear()
            },
            startAction = { SettingIcon(MiuixIcons.Tune) },
            valueText = { "${it.toInt()} dp" },
            valueRange = 0f..32f,
            steps = 31,
        )
        GroupDivider()
        CommitOnReleaseSlider(
            title = "左右间距",
            value = state.keyGapDp,
            onLiveChange = { gap -> draft.live { it.copy(keyGapDp = (gap * 2f).roundToInt() / 2f) } },
            onCommit = {
                model.setKeyGapDp(it)
                draft.clear()
            },
            startAction = { SettingIcon(MiuixIcons.Tune) },
            valueText = { halfDpText(it) },
            valueRange = ZgSettings.MIN_KEY_GAP_DP..ZgSettings.MAX_KEY_GAP_DP,
            steps = ((ZgSettings.MAX_KEY_GAP_DP - ZgSettings.MIN_KEY_GAP_DP) * 2f).toInt() - 1,
        )
        GroupDivider()
        GlassSwitchPreference(
            title = "按键阴影",
            summary = "全部按键",
            startAction = { SettingIcon(MiuixIcons.Layers) },
            checked = state.keyShadowEnabled,
            onCheckedChange = model::setKeyShadowEnabled,
        )
    }

    SettingsGroup(title = "候选栏") {
        CommitOnReleaseSlider(
            title = "候选气泡不透明度",
            value = state.candidatePillAlpha,
            onLiveChange = { alpha -> draft.live { it.copy(look = it.look.copy(candidatePillAlpha = alpha)) } },
            onCommit = {
                model.setCandidatePillAlpha(it)
                draft.clear()
            },
            startAction = { SettingIcon(MiuixIcons.Layers) },
            valueText = { "${(it * 100).toInt()}%" },
            valueRange = 0f..1f,
        )
        GroupDivider()
        Text(
            text = "候选气泡颜色",
            modifier = Modifier.padding(start = 16.dp, top = 14.dp),
            fontSize = 14.sp,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
        )
        AppearanceColorRow(
            selected = state.candidatePillColor,
            onLive = { color -> draft.live { it.copy(look = it.look.copy(candidatePillColor = color)) } },
            onSelect = { color ->
                model.setCandidatePillColor(color)
                draft.clear()
            },
        )
    }

    SettingsGroup(title = "改哪些键") {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            SegmentedPills(
                options = listOf("全部按键", "只改选中的键"),
                selectedIndex = if (perKey) 1 else 0,
                onSelect = { onPerKey(it == 1) },
                fill = true,
                onCard = true,
            )
        }
    }

    SettingsGroup(title = "键底") {
        AppearanceColorRow(
            selected = if (perKey) fillSample?.fillColor ?: state.keyFillColor else state.keyFillColor,
            enabled = enabled,
            onLive = { color ->
                if (perKey) liveKeys { it.withFill(color = color) } else liveGlobal { it.copy(keyFillColor = color) }
            },
            onSelect = { color ->
                if (perKey) {
                    commitKeys { it.withFill(color = color) }
                } else {
                    model.setKeyFillColor(color)
                    draft.clear()
                }
            },
        )
        GroupDivider()
        CommitOnReleaseSlider(
            title = "键底不透明度",
            value = fillSample?.fillAlpha ?: state.keyFillAlpha,
            enabled = enabled,
            onLiveChange = { alpha ->
                if (perKey) liveKeys { it.withFill(alpha = alpha) } else liveGlobal { it.copy(keyFillAlpha = alpha) }
            },
            onCommit = { alpha ->
                if (perKey) {
                    commitKeys { it.withFill(alpha = alpha) }
                } else {
                    model.setKeyFillAlpha(alpha)
                    draft.clear()
                }
            },
            startAction = { SettingIcon(MiuixIcons.Layers) },
            valueText = { "${(it * 100).toInt()}%" },
            valueRange = 0f..1f,
        )
    }

    SettingsGroup(title = "边框") {
        AppearanceColorRow(
            selected = if (perKey) borderSample?.borderColor ?: state.keyBorderColor else state.keyBorderColor,
            enabled = enabled,
            onLive = { color ->
                if (perKey) {
                    liveKeys { it.withBorder(color = color) }
                } else {
                    liveGlobal { it.copy(keyBorderColor = color) }
                }
            },
            onSelect = { color ->
                if (perKey) {
                    commitKeys { it.withBorder(color = color) }
                } else {
                    model.setKeyBorderColor(color)
                    draft.clear()
                }
            },
        )
        GroupDivider()
        CommitOnReleaseSlider(
            title = "边框粗细",
            value = borderSample?.borderWidthDp ?: state.keyBorderWidthDp,
            enabled = enabled,
            onLiveChange = { width ->
                if (perKey) {
                    liveKeys { it.withBorder(widthDp = width) }
                } else {
                    liveGlobal { it.copy(keyBorderWidthDp = width) }
                }
            },
            onCommit = { width ->
                if (perKey) {
                    commitKeys { it.withBorder(widthDp = width) }
                } else {
                    model.setKeyBorderWidthDp(width)
                    draft.clear()
                }
            },
            startAction = { SettingIcon(MiuixIcons.Tune) },
            valueText = { halfDpText(it) },
            valueRange = 0f..ZgSettings.MAX_KEY_BORDER_WIDTH_DP,
            steps = 11,
        )
        GroupDivider()
        CommitOnReleaseSlider(
            title = "边框不透明度",
            value = borderSample?.borderAlpha ?: state.keyBorderAlpha,
            enabled = enabled,
            onLiveChange = { alpha ->
                if (perKey) {
                    liveKeys { it.withBorder(alpha = alpha) }
                } else {
                    liveGlobal { it.copy(keyBorderAlpha = alpha) }
                }
            },
            onCommit = { alpha ->
                if (perKey) {
                    commitKeys { it.withBorder(alpha = alpha) }
                } else {
                    model.setKeyBorderAlpha(alpha)
                    draft.clear()
                }
            },
            startAction = { SettingIcon(MiuixIcons.Layers) },
            valueText = { "${(it * 100).toInt()}%" },
            valueRange = 0f..1f,
        )
    }

    // 编辑区这一行与逐键配色无关，跟改哪些键的开关也不联动
    EditRowGroup(model = model, draft = draft, kind = model.appearanceScope.layout)

    if (perKey || customized.isNotEmpty()) {
        SettingsGroup(title = "恢复") {
            ArrowPreference(
                title = if (perKey) "选中的键回到统一样式" else "所有键回到统一样式",
                startAction = { SettingIcon(MiuixIcons.Refresh) },
                onClick = {
                    val ids = if (perKey) selected else customized
                    model.updateKeyAppearances(ids) { it.withoutStyle() }
                },
            )
        }
    }
}

/**
 * 工具栏：自定义工具栏的每个图标图片、图标形状（从圆到方）、大小（从大到小）、边框颜色与粗细，以及工具栏背景颜色与图片。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolbarSection(
    model: SettingsModel,
    draft: LookDraft,
) {
    val context = LocalContext.current
    val state = model.activeState()
    val scope = rememberCoroutineScope()
    var pendingIconId by remember { mutableStateOf<String?>(null) }
    var showAllIcons by rememberSaveable { mutableStateOf(false) }

    val activeToolIds = remember(state) { ZgSettings.toolBarTools(context) }
    val allEntries = remember(activeToolIds) { ToolBarShortcuts.customizableEntries(activeToolIds) }
    val primaryCount = remember(activeToolIds) { activeToolIds.size + 2 }
    val visibleEntries = if (showAllIcons) allEntries else allEntries.take(primaryCount)

    fun liveToolbar(change: (KeyboardLook) -> KeyboardLook) {
        draft.live { it.copy(look = change(it.look)) }
    }

    val pickIconImage = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        val targetId = pendingIconId
        pendingIconId = null
        if (uri == null || targetId == null) return@rememberLauncherForActivityResult
        scope.launch {
            val file = withContext(Dispatchers.IO) {
                saveAppearanceImage(
                    context = context,
                    uri = uri,
                    dir = ZgSettings.keyStickerImageDir(context),
                    prefix = "toolbar_icon",
                    maxPx = KEY_STICKER_SAVE_PX,
                )
            }
            if (file == null) {
                Toast.makeText(context, "这张图读不出来", Toast.LENGTH_SHORT).show()
                return@launch
            }
            model.setToolbarIconImage(targetId, file.name)
        }
    }

    val pickBgImage = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val file = withContext(Dispatchers.IO) {
                saveAppearanceImage(
                    context = context,
                    uri = uri,
                    dir = ZgSettings.keyBackgroundImageDir(context),
                    prefix = "toolbar_bg",
                    maxPx = BACKGROUND_SAVE_PX,
                )
            }
            if (file == null) {
                Toast.makeText(context, "这张图读不出来", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val previous = model.state.toolbarBgImage
            model.setToolbarBgImage(file.name)
            ZgSettings.deleteBackgroundImageIfUnused(context, previous)
            KeyboardLookSkins.clearBackgroundImage()
        }
    }

    val menuIconValue = state.toolbarIcons[ToolBarShortcuts.MENU].orEmpty()
    val menuUsingGrid = menuIconValue == ToolBarShortcuts.BUILTIN_GRID

    SettingsGroup(title = "工具栏图标", hint = "点图标上传图片自定义，点右上角 × 恢复默认（左一默认为七七头像）") {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            visibleEntries.forEach { shortcut ->
                val customFile = state.toolbarIcons[shortcut.id].orEmpty()
                ToolbarIconCell(
                    shortcut = shortcut,
                    customFile = customFile,
                    cornerRatio = state.toolbarIconCornerRatio,
                    borderColor = state.toolbarIconBorderColor,
                    borderWidthDp = state.toolbarIconBorderWidthDp,
                    onClick = {
                        pendingIconId = shortcut.id
                        pickIconImage.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        )
                    },
                    onClear = if (customFile.isNotEmpty()) {
                        { model.clearToolbarIconImage(shortcut.id) }
                    } else {
                        null
                    },
                )
            }
        }
        GroupDivider()
        ArrowPreference(
            title = if (menuUsingGrid) "「工具」图标恢复为七七头像" else "「工具」图标改用经典网格图标",
            summary = when {
                menuUsingGrid -> "当前：经典网格图标"
                menuIconValue.isNotEmpty() -> "当前：自选图片"
                else -> "当前：七七头像（默认）"
            },
            startAction = { SettingIcon(MiuixIcons.Image) },
            onClick = {
                if (menuUsingGrid) {
                    model.clearToolbarIconImage(ToolBarShortcuts.MENU)
                } else {
                    model.setToolbarIconImage(ToolBarShortcuts.MENU, ToolBarShortcuts.BUILTIN_GRID)
                }
            },
        )
        if (allEntries.size > primaryCount) {
            GroupDivider()
            ArrowPreference(
                title = if (showAllIcons) "收起其余工具栏入口图标" else "展开全部工具栏入口图标（${allEntries.size} 个）",
                startAction = { SettingIcon(MiuixIcons.Layers) },
                onClick = { showAllIcons = !showAllIcons },
            )
        }
    }

    SettingsGroup(title = "图标样式") {
        CommitOnReleaseSlider(
            title = "图标形状（从方到圆）",
            value = state.toolbarIconCornerRatio,
            onLiveChange = { ratio -> liveToolbar { it.copy(toolbarIconCornerRatio = ratio) } },
            onCommit = {
                model.setToolbarIconCornerRatio(it)
                draft.clear()
            },
            startAction = { SettingIcon(MiuixIcons.Tune) },
            valueText = {
                when {
                    it >= 0.98f -> "圆形"
                    it <= 0.02f -> "方形"
                    else -> "${(it * 100).roundToInt()}%"
                }
            },
            valueRange = 0f..1f,
        )
        GroupDivider()
        CommitOnReleaseSlider(
            title = "图标大小",
            value = state.toolbarIconScale,
            onLiveChange = { scale -> liveToolbar { it.copy(toolbarIconScale = scale) } },
            onCommit = {
                model.setToolbarIconScale(it)
                draft.clear()
            },
            startAction = { SettingIcon(MiuixIcons.Tune) },
            valueText = { "${(it * 100).roundToInt()}%" },
            valueRange = ZgSettings.MIN_TOOLBAR_ICON_SCALE..ZgSettings.MAX_TOOLBAR_ICON_SCALE,
        )
        GroupDivider()
        CommitOnReleaseSlider(
            title = "边框粗细",
            value = state.toolbarIconBorderWidthDp,
            onLiveChange = { width ->
                val rounded = (width * 2f).roundToInt() / 2f
                liveToolbar { it.copy(toolbarIconBorderWidthDp = rounded) }
            },
            onCommit = {
                model.setToolbarIconBorderWidthDp(it)
                draft.clear()
            },
            startAction = { SettingIcon(MiuixIcons.Tune) },
            valueText = { halfDpText(it) },
            valueRange = 0f..ZgSettings.MAX_TOOLBAR_ICON_BORDER_WIDTH_DP,
            steps = (ZgSettings.MAX_TOOLBAR_ICON_BORDER_WIDTH_DP * 2f).toInt() - 1,
        )
        GroupDivider()
        Text(
            text = "边框颜色",
            modifier = Modifier.padding(start = 16.dp, top = 14.dp),
            fontSize = 14.sp,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
        )
        AppearanceColorRow(
            selected = state.toolbarIconBorderColor,
            onLive = { color -> liveToolbar { it.copy(toolbarIconBorderColor = color) } },
            onSelect = { color ->
                model.setToolbarIconBorderColor(color)
                draft.clear()
            },
        )
    }

    SettingsGroup(title = "工具栏背景") {
        Text(
            text = "背景颜色",
            modifier = Modifier.padding(start = 16.dp, top = 14.dp),
            fontSize = 14.sp,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
        )
        AppearanceColorRow(
            selected = state.toolbarBgColor,
            onLive = { color -> liveToolbar { it.copy(toolbarBgColor = color) } },
            onSelect = { color ->
                model.setToolbarBgColor(color)
                draft.clear()
            },
        )
        if (state.toolbarBgColor != 0) {
            GroupDivider()
            CommitOnReleaseSlider(
                title = "背景颜色不透明度",
                value = state.toolbarBgAlpha,
                onLiveChange = { alpha -> liveToolbar { it.copy(toolbarBgAlpha = alpha) } },
                onCommit = {
                    model.setToolbarBgAlpha(it)
                    draft.clear()
                },
                startAction = { SettingIcon(MiuixIcons.Layers) },
                valueText = { "${(it * 100).roundToInt()}%" },
                valueRange = 0f..1f,
            )
        }
        GroupDivider()
        ArrowPreference(
            title = if (state.toolbarBgImage.isNotEmpty()) "更换工具栏背景图" else "上传工具栏背景图",
            startAction = { SettingIcon(MiuixIcons.Image) },
            onClick = {
                pickBgImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
        )
        if (state.toolbarBgImage.isNotEmpty()) {
            GroupDivider()
            ArrowPreference(
                title = "移除工具栏背景图",
                startAction = { SettingIcon(MiuixIcons.Delete) },
                onClick = {
                    val previous = state.toolbarBgImage
                    model.setToolbarBgImage("")
                    ZgSettings.deleteBackgroundImageIfUnused(context, previous)
                    KeyboardLookSkins.clearBackgroundImage()
                },
            )
        }
    }

    if (state.toolbarBgImage.isNotEmpty()) {
        SettingsGroup(title = "工具栏背景图调整", hint = "在预览图上拖动位置 · 双指缩放") {
            CommitOnReleaseSlider(
                title = "大小",
                value = state.toolbarBgImageScale,
                onLiveChange = { scale -> liveToolbar { it.copy(toolbarBgImageScale = scale) } },
                onCommit = {
                    model.updateToolbarBgImage(scale = it)
                    draft.clear()
                },
                startAction = { SettingIcon(MiuixIcons.Tune) },
                valueText = { "${(it * 100).roundToInt()}%" },
                valueRange = ZgSettings.MIN_BACKGROUND_IMAGE_SCALE..ZgSettings.MAX_BACKGROUND_IMAGE_SCALE,
            )
            GroupDivider()
            CommitOnReleaseSlider(
                title = "图片不透明度",
                value = state.toolbarBgImageAlpha,
                onLiveChange = { alpha -> liveToolbar { it.copy(toolbarBgImageAlpha = alpha) } },
                onCommit = {
                    model.setToolbarBgImageAlpha(it)
                    draft.clear()
                },
                startAction = { SettingIcon(MiuixIcons.Layers) },
                valueText = { "${(it * 100).roundToInt()}%" },
                valueRange = 0f..1f,
            )
            GroupDivider()
            ArrowPreference(
                title = "重置位置与大小",
                startAction = { SettingIcon(MiuixIcons.Refresh) },
                onClick = {
                    model.resetToolbarBgImage()
                    draft.clear()
                },
            )
        }
    }

    val toolbarCustomized = state.toolbarBgColor != 0 ||
        state.toolbarBgImage.isNotEmpty() ||
        state.toolbarIconCornerRatio != ZgSettings.DEFAULT_TOOLBAR_ICON_CORNER_RATIO ||
        state.toolbarIconScale != ZgSettings.DEFAULT_TOOLBAR_ICON_SCALE ||
        state.toolbarIconBorderColor != 0 ||
        state.toolbarIconBorderWidthDp != ZgSettings.DEFAULT_TOOLBAR_ICON_BORDER_WIDTH_DP ||
        state.toolbarIcons.isNotEmpty()

    if (toolbarCustomized) {
        SettingsGroup(title = "恢复") {
            ArrowPreference(
                title = "恢复工具栏默认外观",
                startAction = { SettingIcon(MiuixIcons.Refresh) },
                onClick = {
                    model.resetToolbarAppearance()
                    draft.clear()
                },
            )
        }
    }
}

/** 预览上拖动、捏合工具栏背景图，抬手写回设置。 */
@Composable
private fun BoxScope.ToolbarBackgroundGestureLayer(
    model: SettingsModel,
    draft: LookDraft,
) {
    val fileName = model.state.toolbarBgImage
    if (fileName.isEmpty()) return
    val context = LocalContext.current
    val scope = model.appearanceScope
    val imageSize = remember(fileName) {
        KeyboardLookSkins.background(context, fileName)?.let { it.intrinsicWidth to it.intrinsicHeight }
    }
    val gesture = remember(scope, fileName) { mutableStateOf<KeyboardBackgroundImage?>(null) }
    Box(
        modifier = Modifier
            .matchParentSize()
            .previewGestures(
                key = scope to fileName,
                onTap = {},
                onStart = {
                    gesture.value = KeyboardBackgroundImage(
                        fileName = fileName,
                        scale = model.state.toolbarBgImageScale,
                        offsetX = model.state.toolbarBgImageOffsetX,
                        offsetY = model.state.toolbarBgImageOffsetY,
                        alpha = model.state.toolbarBgImageAlpha,
                    )
                },
                onTransform = { pan, zoom, _, area ->
                    val current = gesture.value ?: return@previewGestures
                    val barWidth = area.width.toFloat().coerceAtLeast(1f)
                    val barHeight = (area.height * 0.16f).coerceAtLeast(1f)
                    val next = current.copy(
                        scale = (current.scale * zoom).coerceIn(
                            ZgSettings.MIN_BACKGROUND_IMAGE_SCALE,
                            ZgSettings.MAX_BACKGROUND_IMAGE_SCALE,
                        ),
                        offsetX = (current.offsetX + pan.x / barWidth)
                            .coerceIn(-ZgSettings.MAX_TOOLBAR_BG_IMAGE_OFFSET, ZgSettings.MAX_TOOLBAR_BG_IMAGE_OFFSET),
                        offsetY = (current.offsetY + pan.y / barHeight)
                            .coerceIn(-ZgSettings.MAX_TOOLBAR_BG_IMAGE_OFFSET, ZgSettings.MAX_TOOLBAR_BG_IMAGE_OFFSET),
                    ).let { moved ->
                        val (imageWidth, imageHeight) = imageSize ?: return@let moved
                        moved.coveringBoard(
                            imageWidth = imageWidth.toFloat(),
                            imageHeight = imageHeight.toFloat(),
                            boardWidth = barWidth,
                            boardHeight = barHeight,
                        )
                    }
                    gesture.value = next
                    draft.live {
                        it.copy(
                            look = it.look.copy(
                                toolbarBgImageScale = next.scale,
                                toolbarBgImageOffsetX = next.offsetX,
                                toolbarBgImageOffsetY = next.offsetY,
                            ),
                        )
                    }
                },
                onEnd = {
                    gesture.value?.let { value ->
                        model.updateToolbarBgImage(
                            scale = value.scale,
                            offsetX = value.offsetX,
                            offsetY = value.offsetY,
                        )
                    }
                    gesture.value = null
                    draft.clear()
                },
            ),
    )
}

/** 工具栏图标设置里的一格：展示当前图标或上传的图片，点一下上传替换，右上角 × 恢复默认。 */
@Composable
private fun ToolbarIconCell(
    shortcut: ToolBarShortcuts.Shortcut,
    customFile: String,
    cornerRatio: Float,
    borderColor: Int,
    borderWidthDp: Float,
    onClick: () -> Unit,
    onClear: (() -> Unit)?,
) {
    val forceGrid = customFile == ToolBarShortcuts.BUILTIN_GRID
    val hasCustomImage = customFile.isNotEmpty() && !forceGrid
    val thumbnail = if (hasCustomImage) rememberStickerThumbnail(customFile) else null
    val boxSize = 48.dp
    val shape = RoundedCornerShape((24f * cornerRatio.coerceIn(0f, 1f)).dp)
    val strokeColor = if (borderColor != 0) Color(borderColor) else MiuixTheme.colorScheme.outline
    val strokeWidth = borderWidthDp.coerceIn(0.5f, 4f).dp

    val isBuiltinAppIcon = thumbnail == null && !forceGrid && shortcut.icon == KeyIcon.APP
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.width(60.dp),
    ) {
        Box(modifier = Modifier.size(boxSize)) {
            Box(
                modifier = if (isBuiltinAppIcon) {
                    Modifier
                        .fillMaxSize()
                        .clickable { onClick() }
                } else {
                    Modifier
                        .fillMaxSize()
                        .clip(shape)
                        .background(MiuixTheme.colorScheme.surfaceContainer, shape)
                        .border(strokeWidth, strokeColor, shape)
                        .clickable { onClick() }
                },
                contentAlignment = Alignment.Center,
            ) {
                when {
                    thumbnail != null -> {
                        Image(
                            bitmap = thumbnail,
                            contentDescription = shortcut.label,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(shape),
                        )
                    }
                    !forceGrid && shortcut.icon == KeyIcon.APP -> {
                        val res = KeyIconRes.of(KeyIcon.APP)
                        if (res != 0) {
                            Image(
                                painter = painterResource(res),
                                contentDescription = shortcut.label,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                    else -> {
                        val icon = if (forceGrid) KeyIcon.GRID else shortcut.icon
                        val res = KeyIconRes.of(icon)
                        if (res != 0) {
                            Image(
                                painter = painterResource(res),
                                contentDescription = shortcut.label,
                                colorFilter = ColorFilter.tint(MiuixTheme.colorScheme.onSurface),
                                modifier = Modifier.size(22.dp),
                            )
                        } else {
                            Text(
                                text = shortcut.cellLabel,
                                fontSize = if (shortcut.cellLabel.length == 1) 18.sp else 12.sp,
                                color = MiuixTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
            if (onClear != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 5.dp, y = (-5).dp)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.72f))
                        .clickable { onClear() },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = "×", fontSize = 11.sp, color = Color.White)
                }
            }
        }
        Text(
            text = shortcut.cellLabel,
            fontSize = 11.sp,
            maxLines = 1,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/** 贴图：图库与微调，位置在预览上直接拖。 */
@Composable
private fun StickerSection(
    model: SettingsModel,
    draft: LookDraft,
    selected: Set<String>,
    layoutIds: List<String>,
) {
    val context = LocalContext.current
    val state = model.activeState()
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }
    // 图库文件增删后加一，让列表重新扫一遍目录
    var galleryTick by remember { mutableIntStateOf(0) }
    val ordered = layoutIds.filter { it in selected }
    val hasSticker = ordered.any { state.keyAppearances[it]?.hasSticker == true }
    val stickerSample = ordered.firstNotNullOfOrNull {
        state.keyAppearances[it]?.takeIf { look -> look.hasSticker }
    }
    val gallery = remember(state.keyAppearances, galleryTick) {
        val referenced = state.keyAppearances.values.map { it.stickerFile }.filter { it.isNotEmpty() }
        val stored = ZgSettings.keyStickerImageDir(context)
            .listFiles()
            ?.map { it.name }
            ?.filterNot { it.startsWith("toolbar_icon_") }
            .orEmpty()
        (referenced + stored).distinct().sorted()
    }

    fun preview(change: (KeyAppearance) -> KeyAppearance) {
        val ids = selected
        draft.live { it.withKeys(ids, change) }
    }

    val pickImage = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        importing = true
        scope.launch {
            val file = withContext(Dispatchers.IO) {
                saveAppearanceImage(
                    context = context,
                    uri = uri,
                    dir = ZgSettings.keyStickerImageDir(context),
                    prefix = "key",
                    maxPx = KEY_STICKER_SAVE_PX,
                )
            }
            importing = false
            galleryTick++
            if (file == null) {
                Toast.makeText(context, "这张图读不出来", Toast.LENGTH_SHORT).show()
                return@launch
            }
            if (selected.isNotEmpty()) model.setKeySticker(selected, file.name)
        }
    }

    SettingsGroup(title = "图库") {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StickerAddCell(importing = importing) {
                pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            gallery.forEach { name ->
                StickerThumb(
                    name = name,
                    applied = stickerSample?.stickerFile == name,
                    onPick = {
                        if (selected.isEmpty()) {
                            Toast.makeText(context, "先在上面点选要贴图的键", Toast.LENGTH_SHORT).show()
                        } else {
                            model.setKeySticker(selected, name)
                        }
                    },
                    onDelete = {
                        model.clearKeySticker(state.keyAppearances.filterValues { it.stickerFile == name }.keys)
                        ZgSettings.deleteToolbarIconImageIfUnused(context, name)
                        galleryTick++
                    },
                )
            }
        }
    }

    SettingsGroup(title = "微调", hint = "在预览图上拖动贴图 · 双指缩放旋转") {
        CommitOnReleaseSlider(
            title = "大小",
            value = stickerSample?.stickerScale ?: KeyAppearance.DEFAULT_STICKER_SCALE,
            enabled = hasSticker,
            onLiveChange = { scale -> preview { it.withSticker(scale = scale) } },
            onCommit = { scale ->
                model.updateStickerTransform(selected, scale = scale)
                draft.clear()
            },
            startAction = { SettingIcon(MiuixIcons.Tune) },
            valueText = { "${(it * 100).toInt()}%" },
            valueRange = MIN_STICKER_SCALE..MAX_STICKER_SCALE,
        )
        GroupDivider()
        CommitOnReleaseSlider(
            title = "旋转",
            value = stickerSample?.stickerRotation ?: 0f,
            enabled = hasSticker,
            onLiveChange = { rotation -> preview { it.withSticker(rotation = rotation) } },
            onCommit = { rotation ->
                model.updateStickerTransform(selected, rotation = rotation)
                draft.clear()
            },
            startAction = { SettingIcon(MiuixIcons.Tune) },
            valueText = { "${it.toInt()}°" },
            valueRange = -180f..180f,
        )
        GroupDivider()
        CommitOnReleaseSlider(
            title = "不透明度",
            value = stickerSample?.stickerAlpha ?: 1f,
            enabled = hasSticker,
            onLiveChange = { alpha -> preview { it.withSticker(alpha = alpha) } },
            onCommit = { alpha ->
                model.updateStickerTransform(selected, alpha = alpha)
                draft.clear()
            },
            startAction = { SettingIcon(MiuixIcons.Layers) },
            valueText = { "${(it * 100).toInt()}%" },
            valueRange = 0f..1f,
        )
        GroupDivider()
        ArrowPreference(
            title = "摆正",
            startAction = { SettingIcon(MiuixIcons.Refresh) },
            onClick = {
                if (hasSticker) {
                    model.updateStickerTransform(
                        selected,
                        scale = KeyAppearance.DEFAULT_STICKER_SCALE,
                        rotation = 0f,
                        centerX = KeyAppearance.DEFAULT_STICKER_CENTER,
                        centerY = KeyAppearance.DEFAULT_STICKER_CENTER,
                    )
                }
            },
        )
        GroupDivider()
        ArrowPreference(
            title = "撕掉选中键的贴图",
            startAction = { SettingIcon(MiuixIcons.Delete) },
            onClick = { model.clearKeySticker(selected) },
        )
    }
}

/** 预览上的贴纸手势：点键选中，拖动挪位置，双指缩放与旋转，抬手才写设置。 */
@Composable
private fun BoxScope.StickerGestureLayer(
    model: SettingsModel,
    draft: LookDraft,
    handle: PreviewHandle,
    selectedState: MutableState<Set<String>>,
    onToggle: (String) -> Unit,
) {
    val gesture = remember { mutableStateOf<StickerGesture?>(null) }
    val loupe = remember { mutableStateOf<StickerLoupeFocus?>(null) }
    // 放大窗每帧只换位置，不再重建位图，所以这里也只用一次状态承载
    fun focusAt(id: String?, gesture: StickerGesture?, fallback: Offset) {
        loupe.value = stickerLoupeFocus(handle, model.state.keyAppearances, id, gesture, fallback, loupe.value)
    }
    Box(
        modifier = Modifier
            .matchParentSize()
            .previewGestures(
                key = selectedState,
                onTap = { position ->
                    loupe.value = null
                    handle.keyIdAt(position)?.let(onToggle)
                },
                onPress = { position ->
                    val id = handle.keyIdAt(position)
                    val hasSticker = id != null && id in selectedState.value &&
                        model.state.keyAppearances[id]?.hasSticker == true
                    if (hasSticker) focusAt(id, null, position)
                },
                onStart = { position ->
                    val started = startStickerGesture(
                        position = position,
                        handle = handle,
                        selected = selectedState,
                        appearances = model.state.keyAppearances,
                    )
                    gesture.value = started
                    if (started == null) loupe.value = null else focusAt(started.referenceId, started, position)
                },
                onTransform = { pan, zoom, rotation, _ ->
                    val current = gesture.value ?: return@previewGestures
                    val next = current.plus(pan, zoom, rotation)
                    gesture.value = next
                    draft.live { it.withKeys(next.targets, next::applyTo) }
                    focusAt(next.referenceId, next, loupe.value?.center ?: Offset.Zero)
                },
                onMove = {
                    val current = gesture.value ?: return@previewGestures
                    focusAt(current.referenceId, current, loupe.value?.center ?: Offset.Zero)
                },
                onEnd = {
                    gesture.value?.let { value -> model.updateKeyAppearances(value.targets, value::applyTo) }
                    gesture.value = null
                    loupe.value = null
                    draft.clear()
                },
            ),
    ) {
        StickerLoupe(handle = handle, focus = loupe)
    }
}

/** 放大窗看的位置（预览视图坐标）；`tick` 每帧加一，贴纸原地缩放旋转时也能重画。 */
private data class StickerLoupeFocus(val center: Offset, val tick: Int)

/** 换一张放大窗的新位置，刷新计数跟着加一。 */
private fun stickerLoupeFocus(
    handle: PreviewHandle,
    appearances: Map<String, KeyAppearance>,
    id: String?,
    gesture: StickerGesture?,
    fallback: Offset,
    previous: StickerLoupeFocus?,
): StickerLoupeFocus = StickerLoupeFocus(
    center = id?.let { stickerFocus(handle, appearances, it, gesture) } ?: fallback,
    tick = (previous?.tick ?: 0) + 1,
)

/** 按住的贴纸放大窗：把预览按放大倍率直接画到小窗里，位置在手指上方。 */
@Composable
private fun BoxScope.StickerLoupe(handle: PreviewHandle, focus: MutableState<StickerLoupeFocus?>) {
    val current = focus.value ?: return
    val density = LocalDensity.current
    val sizeDp = 116.dp
    val sizePx = with(density) { sizeDp.roundToPx() }
    val gapPx = with(density) { 48.dp.roundToPx() }
    val shape = RoundedCornerShape(18.dp)
    // 用 Popup 画在预览框外，手指挡不住；始终放在触点上方
    Popup(
        alignment = Alignment.TopStart,
        offset = IntOffset(
            (current.center.x - sizePx / 2f).roundToInt(),
            (current.center.y - sizePx - gapPx).roundToInt(),
        ),
        properties = PopupProperties(
            focusable = false,
            clippingEnabled = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .size(sizeDp)
                .clip(shape)
                .background(MiuixTheme.colorScheme.surfaceContainerHighest)
                .border(1.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.4f), shape)
                .drawBehind { drawStickerLoupe(handle, focus) },
        )
    }
}

/** 贴图放大窗的放大倍数。 */
private const val LOUPE_ZOOM = 3.6f

/**
 * 把预览按放大倍率画进放大窗。
 *
 * 直接让预览在放大窗的画布上重画，不经过位图：没有每帧的位图分配与纹理上传，
 * 文字与边框也按放大后的倍率现画，不会糊。
 */
private fun DrawScope.drawStickerLoupe(handle: PreviewHandle, focus: MutableState<StickerLoupeFocus?>) {
    val target = focus.value ?: return
    val view = handle.view ?: return
    if (view.width <= 0 || view.height <= 0) return
    val canvas = drawContext.canvas.nativeCanvas
    canvas.save()
    canvas.clipRect(0f, 0f, size.width, size.height)
    canvas.translate(size.width / 2f - target.center.x * LOUPE_ZOOM, size.height / 2f - target.center.y * LOUPE_ZOOM)
    canvas.scale(LOUPE_ZOOM, LOUPE_ZOOM)
    runCatching { view.draw(canvas) }
    canvas.restore()
}

/** 文字：字号与字体。 */
@Composable
private fun FontSection(model: SettingsModel, draft: LookDraft) {
    val context = LocalContext.current
    val state = model.activeState()
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }

    val pickFont = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        importing = true
        scope.launch {
            val saved = withContext(Dispatchers.IO) { importFontFile(context, uri) }
            importing = false
            if (saved != null) {
                model.setKeyboardFontFile(saved)
                model.setKeyboardFontFamily(KeyboardFonts.CUSTOM)
            }
        }
    }

    SettingsGroup(title = "字号") {
        CommitOnReleaseSlider(
            title = "键盘字号",
            value = state.keyboardFontScale,
            onLiveChange = { scale -> draft.live { it.copy(look = it.look.copy(fontScale = scale)) } },
            onCommit = {
                model.setKeyboardFontScale(it)
                draft.clear()
            },
            startAction = { SettingIcon(MiuixIcons.Tune) },
            valueText = { "${(it * 100).toInt()}%" },
            valueRange = ZgSettings.MIN_KEYBOARD_FONT_SCALE..ZgSettings.MAX_KEYBOARD_FONT_SCALE,
            steps = 15,
        )
        GroupDivider()
        CommitOnReleaseSlider(
            title = "候选字大小",
            summary = "最高不超过候选气泡",
            value = state.candidateTextScale,
            onLiveChange = { scale -> draft.live { it.copy(look = it.look.copy(candidateTextScale = scale)) } },
            onCommit = {
                model.setCandidateTextScale(it)
                draft.clear()
            },
            startAction = { SettingIcon(MiuixIcons.Tune) },
            valueText = { "${(it * 100).toInt()}%" },
            valueRange = ZgSettings.MIN_CANDIDATE_TEXT_SCALE..ZgSettings.MAX_CANDIDATE_TEXT_SCALE,
            steps = 19,
        )
    }

    SettingsGroup(title = "字体") {
        KeyboardFonts.families.forEachIndexed { index, (id, label) ->
            if (index > 0) GroupDivider()
            FontChoiceRow(
                sample = FONT_SAMPLE,
                title = label,
                selected = state.keyboardFontFamily == id,
                fontFamily = rememberKeyboardFontFamily(id, ""),
                onClick = { model.setKeyboardFontFamily(id) },
            )
        }
        GroupDivider()
        FontChoiceRow(
            sample = FONT_SAMPLE,
            title = "导入字体文件",
            selected = state.keyboardFontFamily == KeyboardFonts.CUSTOM,
            fontFamily = rememberKeyboardFontFamily(KeyboardFonts.CUSTOM, state.keyboardFontFile),
            onClick = { pickFont.launch(arrayOf("font/*", "application/octet-stream", "*/*")) },
        )
        if (state.keyboardFontFile.isNotEmpty()) {
            GroupDivider()
            ArrowPreference(
                title = "移除已导入字体",
                    startAction = { SettingIcon(MiuixIcons.Delete) },
                onClick = {
                    ZgSettings.keyboardFontFileOrNull(context)?.delete()
                    model.setKeyboardFontFile("")
                    model.setKeyboardFontFamily(KeyboardFonts.DEFAULT)
                },
            )
        }
    }

    SettingsGroup(title = "文字颜色") {
        AppearanceColorRow(
            selected = state.keyboardFontColor,
            onLive = { color -> draft.live { it.copy(look = it.look.copy(fontColor = color)) } },
            onSelect = { color ->
                model.setKeyboardFontColor(color)
                draft.clear()
            },
        )
        PreviewCaption(
            text = "自动：按键与候选字按背景明暗取黑或白",
            modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp),
        )
    }
}

/** 键盘上面那一行候选栏小样：气泡不透明度、气泡颜色、候选字大小与文字颜色的效果都画在这里。 */
@Composable
private fun CandidateSampleStrip(model: SettingsModel, draft: LookDraft, width: Dp) {
    val context = LocalContext.current
    val state = model.activeState()
    val scope = model.activeAppearanceScope()
    val dark = scope.mode == KeyboardThemeMode.DARK
    val strip = remember { CandidateStripView(context) }
    val appearanceKey = state.appearanceRenderKey()
    val tokens = remember(state.keyboardColorSource, state.keyboardSeedColor, dark) {
        KeyboardPalettes.tokens(context, dark)
    }
    val baseLook = remember(appearanceKey, scope) {
        PreviewLook(
            look = ZgSettings.keyboardLook(context, scope),
            boardAlpha = ZgSettings.keyboardAlpha(context, scope),
            cornerRadiusDp = ZgSettings.keyCornerRadius(context, scope),
            boardCornerRadiusDp = ZgSettings.keyboardCornerRadius(context, scope),
            keyGapDp = ZgSettings.keyGapDp(context, scope),
        )
    }
    // 拖动中的值也照到小样上，抬手写进设置前就能看到效果
    val shown = draft.edit?.invoke(baseLook) ?: baseLook
    val skin = remember(tokens, shown, dark, scope) {
        KeyboardLookSkins.skin(
            context = context,
            dark = dark,
            backgroundImage = null,
            look = shown.look,
            boardAlpha = shown.boardAlpha,
            cornerRadiusDp = shown.cornerRadiusDp,
            boardCornerRadiusDp = shown.boardCornerRadiusDp,
            orientation = scope.orientation,
            tokens = tokens,
        )
    }
    // 小样没有底栏，气泡直接落在页面底色上，字色按它挑黑白
    val backdropColor = MiuixTheme.colorScheme.background.toArgb()
    AndroidView(
        modifier = Modifier
            .width(width)
            .height(SAMPLE_STRIP_HEIGHT),
        factory = { strip },
        update = { view ->
            view.setBackdrop(backdropColor)
            view.setCornerRadiusDp(skin.cornerRadiusDp)
            view.setFont(skin.typeface(), skin.fontScale)
            view.setCandidateScale((skin.candidateTextScale * SAMPLE_TEXT_SCALE).coerceIn(0.6f, 1.6f))
            view.setPillAlpha(skin.candidatePillAlpha)
            view.setPillColor(skin.candidatePillColor)
            view.setColors(skin.candidateText, skin.candidateHighlight, skin.candidateText)
            view.setCandidates(SAMPLE_CANDIDATES, selected = 0)
        },
    )
}

/** 小样里的一排候选词。 */
private val SAMPLE_CANDIDATES = listOf("你好", "拟好", "尼奥", "你")

/** 小样的高度，比真机那条矮一截，跟缩放过后的预览键盘成比例。 */
private val SAMPLE_STRIP_HEIGHT = 32.dp

/** 小样的候选字相对真机再缩一档。 */
private const val SAMPLE_TEXT_SCALE = 0.75f

/** 页尾的试打字输入框。 */
@Composable
private fun KeyboardTestGroup(scroll: ScrollState, imeVisible: Boolean) {
    var sample by rememberSaveable { mutableStateOf("") }
    var focused by remember { mutableStateOf(false) }
    // 视口已随键盘缩（imePadding）；键盘动画期间可滚范围逐帧变大，跟着滚到底
    LaunchedEffect(focused, imeVisible) {
        if (!focused || !imeVisible) return@LaunchedEffect
        snapshotFlow { scroll.maxValue }.collect { scroll.scrollTo(scroll.maxValue) }
    }
    SettingsGroup(title = "键盘测试") {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
        ) {
            TextField(
                value = sample,
                onValueChange = { sample = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { focused = it.isFocused },
                label = "在这里打字试试",
                useLabelAsPlaceholder = true,
                minLines = 3,
                maxLines = 5,
            )
        }
    }
}

/** 清掉单独改过的键底与边框，贴图保留。 */
private fun KeyAppearance.withoutStyle(): KeyAppearance = copy(
    borderColor = 0,
    borderAlpha = KeyAppearance.DEFAULT_ALPHA,
    borderWidthDp = KeyAppearance.DEFAULT_BORDER_WIDTH_DP,
    fillColor = 0,
    fillAlpha = KeyAppearance.DEFAULT_ALPHA,
)

/** 当前贴纸中心在预览视图里的位置；有拖动时按拖动后的中心算。 */
private fun stickerFocus(
    handle: PreviewHandle,
    appearances: Map<String, KeyAppearance>,
    id: String,
    gesture: StickerGesture? = null,
): Offset? {
    val bounds = handle.keyBounds(id) ?: return null
    val base = appearances[id] ?: KeyAppearance()
    val look = gesture?.applyTo(base) ?: base
    return Offset(
        bounds.left + bounds.width() * look.stickerCenterX,
        bounds.top + bounds.height() * look.stickerCenterY,
    )
}

/** 进行中的贴图拖动：作用的键、参考键尺寸与累计的平移、缩放、旋转。 */
private data class StickerGesture(
    val targets: Set<String>,
    val referenceId: String,
    val keyWidth: Float,
    val keyHeight: Float,
    val dx: Float = 0f,
    val dy: Float = 0f,
    val zoom: Float = 1f,
    val rotation: Float = 0f,
) {
    /** 叠上一帧的变化。 */
    fun plus(pan: Offset, zoom: Float, rotation: Float) = copy(
        dx = dx + pan.x / keyWidth,
        dy = dy + pan.y / keyHeight,
        zoom = this.zoom * zoom,
        rotation = this.rotation + rotation,
    )

    /** 把累计的变化套到一个键的贴图上。 */
    fun applyTo(appearance: KeyAppearance): KeyAppearance = appearance.withSticker(
        centerX = (appearance.stickerCenterX + dx).coerceIn(0f, 1f),
        centerY = (appearance.stickerCenterY + dy).coerceIn(0f, 1f),
        scale = (appearance.stickerScale * zoom).coerceIn(MIN_STICKER_SCALE, MAX_STICKER_SCALE),
        rotation = wrapDegrees(appearance.stickerRotation + rotation),
    )
}

/**
 * 开始拖动贴图：按在没选中的键上就改成只选它，作用对象是所选键里有贴图的那些。
 */
private fun startStickerGesture(
    position: Offset,
    handle: PreviewHandle,
    selected: androidx.compose.runtime.MutableState<Set<String>>,
    appearances: Map<String, KeyAppearance>,
): StickerGesture? {
    val touched = handle.keyIdAt(position)
    if (touched != null && touched !in selected.value) selected.value = setOf(touched)
    val targets = selected.value.filter { appearances[it]?.hasSticker == true }.toSet()
    if (targets.isEmpty()) return null
    val reference = touched?.takeIf { it in targets } ?: targets.first()
    val bounds = handle.keyBounds(reference) ?: return null
    return StickerGesture(
        targets = targets,
        referenceId = reference,
        keyWidth = bounds.width().coerceAtLeast(1f),
        keyHeight = bounds.height().coerceAtLeast(1f),
    )
}

/** 角度折回 -180..180。 */
private fun wrapDegrees(value: Float): Float {
    var degrees = value % 360f
    if (degrees > 180f) degrees -= 360f
    if (degrees < -180f) degrees += 360f
    return degrees
}

/** 给一组键套上同一个改动，规则与 [SettingsModel.updateKeyAppearances] 一致。 */
private fun PreviewLook.withKeys(
    ids: Collection<String>,
    change: (KeyAppearance) -> KeyAppearance,
): PreviewLook {
    if (ids.isEmpty()) return this
    val updated = LinkedHashMap(look.keyAppearances)
    ids.forEach { id ->
        val next = change(updated[id] ?: KeyAppearance())
        if (next.isEmpty) updated.remove(id) else updated[id] = next
    }
    return copy(look = look.copy(keyAppearances = updated))
}

/** 预设卡片之间的横向间距。 */
private val PRESET_CARD_GAP = 12.dp

/** 预设名字的长度上限。 */
private const val PRESET_NAME_MAX = 24

/** 左栏里预览之外的工具行、提示与分段条占的高度。 */
private val HEADER_CHROME_HEIGHT = 140.dp

/** 双栏时左栏预览的高度范围。 */
private val TWO_PANE_PREVIEW_MIN_HEIGHT = 120.dp
private val TWO_PANE_PREVIEW_MAX_HEIGHT = 320.dp

/** 预览框左右的留白，和预览自带的边距一致。 */
private val PREVIEW_SIDE_PADDING = 12.dp

/** 背景图偏移的上限。 */
private const val MAX_OFFSET = ZgSettings.MAX_BACKGROUND_IMAGE_OFFSET

/** 图库里的一张贴图，右上角的叉删掉它。 */
@Composable
private fun StickerThumb(
    name: String,
    applied: Boolean,
    onPick: () -> Unit,
    onDelete: () -> Unit,
) {
    val thumbnail = rememberStickerThumbnail(name)
    val outline = if (applied) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.outline
    val outlineWidth = if (applied) 2.dp else 1.dp
    Box(modifier = Modifier.size(56.dp)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(14.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer)
                .border(outlineWidth, outline, RoundedCornerShape(14.dp))
                .clickable { onPick() },
            contentAlignment = Alignment.Center,
        ) {
            if (thumbnail != null) {
                Image(
                    bitmap = thumbnail,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(14.dp)),
                )
            } else {
                Text(
                    text = "…",
                    fontSize = 14.sp,
                    color = MiuixTheme.colorScheme.onBackgroundVariant,
                )
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset(x = 6.dp, y = (-6).dp)
                .size(20.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.72f))
                .clickable { onDelete() },
            contentAlignment = Alignment.Center,
        ) {
            Text(text = "×", fontSize = 12.sp, color = Color.White)
        }
    }
}

/** 图库末尾的「＋」格，点它从相册导入贴图。 */
@Composable
private fun StickerAddCell(importing: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(56.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(MiuixTheme.colorScheme.surfaceContainer)
            .border(1.dp, MiuixTheme.colorScheme.outline, RoundedCornerShape(14.dp))
            .clickable(enabled = !importing) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = if (importing) "…" else "＋",
            fontSize = 20.sp,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
        )
    }
}

/** 贴图缩略图，在 IO 线程解码。 */
@Composable
private fun rememberStickerThumbnail(name: String): ImageBitmap? {
    val context = LocalContext.current
    val file = remember(name) { ZgSettings.keyStickerImageFile(context, name) }
    val bitmap by produceState<ImageBitmap?>(null, name, file?.lastModified()) {
        value = if (file == null) {
            null
        } else {
            withContext(Dispatchers.IO) {
                runCatching {
                    val options = BitmapFactory.Options().apply { inSampleSize = THUMBNAIL_SAMPLE }
                    BitmapFactory.decodeFile(file.absolutePath, options)?.asImageBitmap()
                }.getOrNull()
            }
        }
    }
    return bitmap
}

/** 字体列表里的一行，样例文字用这个字体自己画出来。 */
@Composable
private fun FontChoiceRow(
    sample: String,
    title: String,
    selected: Boolean,
    fontFamily: FontFamily,
    onClick: () -> Unit,
    summary: String? = null,
) {
    val primary = MiuixTheme.colorScheme.primary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = sample,
                fontSize = 17.sp,
                fontFamily = fontFamily,
                color = if (selected) primary else MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = if (summary != null) "$title · $summary" else title,
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onBackgroundVariant,
                maxLines = 1,
            )
        }
        if (selected) {
            Icon(
                imageVector = MiuixIcons.Ok,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = primary,
            )
        }
    }
}

/** 背景图与贴图保存时的长边上限。 */
private const val BACKGROUND_SAVE_PX = 2560
private const val KEY_STICKER_SAVE_PX = 512

/** 贴图大小的范围。 */
private const val MIN_STICKER_SCALE = 0.2f
private const val MAX_STICKER_SCALE = 2f

/** 缩略图解码的采样率。 */
private const val THUMBNAIL_SAMPLE = 4

/** 字体列表里的样例文字。 */
private const val FONT_SAMPLE = "晢珖输入法 Aa 123"
