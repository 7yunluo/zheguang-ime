// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import android.content.Intent
import android.widget.ProgressBar
import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.core.util.Consumer
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.yunluo.zheguang.core.KeyboardProfile
import dev.yunluo.zheguang.settings.update.UpdateChannel
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.TextButton
import dev.yunluo.zheguang.core.UserDictRepository
import dev.yunluo.zheguang.core.UserDictSync
import dev.yunluo.zheguang.settings.diagnostics.LogExportDialog
import dev.yunluo.zheguang.settings.liquid.LocalDeviceTilt
import dev.yunluo.zheguang.settings.liquid.NAVIGATION_BAR_THICKNESS
import dev.yunluo.zheguang.settings.liquid.NAVIGATION_RAIL_END_MARGIN
import dev.yunluo.zheguang.settings.liquid.NAVIGATION_RAIL_HEIGHT
import dev.yunluo.zheguang.settings.liquid.NAVIGATION_RAIL_WIDTH
import dev.yunluo.zheguang.settings.update.AppUpdater
import dev.yunluo.zheguang.settings.update.UpdateState
import android.content.SharedPreferences
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Redo
import top.yukonga.miuix.kmp.icon.extended.Undo
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.sensor.rememberDeviceTilt
import top.yukonga.miuix.kmp.shader.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 设置页入口。 */
@Composable
internal fun SettingsScreen(initialPage: SettingsPage? = null, appearanceRequest: Int = 0) {
    val context = LocalContext.current
    val model = remember(context) { SettingsModel(context) }
    // 按键几何按折叠形态分开存，形态变了要重读一遍；首次进入刚 load 过，跳过首轮重读
    val configuration = LocalConfiguration.current
    val initialConfigHandled = remember(model) { booleanArrayOf(false) }
    LaunchedEffect(configuration.screenWidthDp, configuration.orientation) {
        if (initialConfigHandled[0]) {
            model.reload()
        } else {
            initialConfigHandled[0] = true
        }
    }
    // 仅订阅影响整页主题与液态玻璃的四个字段，避免切换任意无关设置时整页重组
    val themeMode by remember(model) { derivedStateOf { model.state.themeMode } }
    val source by remember(model) { derivedStateOf { model.state.keyboardColorSource } }
    val customSeed by remember(model) { derivedStateOf { model.state.keyboardSeedColor } }
    val liquidGlassEnabled by remember(model) { derivedStateOf { model.state.liquidGlassEnabled } }
    val dark = when (themeMode) {
        ZgSettings.THEME_DARK -> true
        ZgSettings.THEME_LIGHT -> false
        else -> isSystemInDarkTheme()
    }
    // 跟随时把外观页的编辑目标切到当前深浅色；背景图的压暗值也跟着重读
    LaunchedEffect(dark) { model.syncRuntimeTheme(dark) }
    // 设置页配色跟键盘配色同源：跟随系统主题色时取壁纸色，自选时用挑的那个种子色
    val seed = if (source == ZgSettings.COLOR_SOURCE_CUSTOM) {
        customSeed
    } else {
        // 系统取色要读 7 个资源色再算 LCH，只在配色来源或明暗变化时重算
        remember(source, dark) { KeyboardPalettes.systemSeed(context) }
    }
    val colors = remember(source, seed, dark) {
        settingsColors(settingsScheme(source, seed, dark))
    }

    MiuixTheme(colors = colors) {
        SystemBarAppearance(dark)
        val shaderSupported = remember { isRuntimeShaderSupported() }
        val liquidGlass = liquidGlassEnabled && shaderSupported
        // 整页共享一个重力倾角传感器，液态玻璃关闭时不注册监听
        val deviceTilt = if (liquidGlass) rememberDeviceTilt() else null
        CompositionLocalProvider(
            LocalLiquidGlass provides liquidGlass,
            LocalDeviceTilt provides deviceTilt,
        ) {
            SettingsContent(model, initialPage, appearanceRequest)
        }
    }
}

@Composable
internal fun SystemBarAppearance(dark: Boolean) {
    val view = LocalView.current
    val activity = remember(view) { view.context.findActivity() }
    SideEffect {
        val window = activity?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
}

/** 二级页标题：词库详情用那份词库的名字。 */
private fun pageTitle(
    page: SettingsPage,
    dictionary: UserDictRepository.Dictionary?,
): String = if (page == SettingsPage.DICTIONARY_DETAIL && dictionary != null) {
    dictionary.title
} else {
    page.title
}

/** 打开二级页时的初始栈，多语言从键盘页进入。 */
private fun initialSettingsStack(page: SettingsPage?): List<SettingsPage> = when (page) {
    null -> emptyList()
    SettingsPage.MULTILINGUAL -> listOf(SettingsPage.KEYBOARD, SettingsPage.MULTILINGUAL)
    SettingsPage.VOICE -> listOf(SettingsPage.INPUT, SettingsPage.VOICE)
    SettingsPage.TRANSLATE -> listOf(SettingsPage.INPUT, SettingsPage.TRANSLATE)
    SettingsPage.QUICK_PHRASE -> listOf(SettingsPage.INPUT, SettingsPage.QUICK_PHRASE)
    else -> listOf(page)
}

/** 从启动 intent 读出要打开的二级页。 */
private fun pageFromIntent(intent: Intent?): SettingsPage? =
    when (intent?.getStringExtra(SettingsIntents.EXTRA_PAGE)) {
        SettingsIntents.PAGE_MULTILINGUAL -> SettingsPage.MULTILINGUAL
        SettingsIntents.PAGE_FEEDBACK -> SettingsPage.FEEDBACK
        SettingsIntents.PAGE_QUICK_PHRASE -> SettingsPage.QUICK_PHRASE
        SettingsIntents.PAGE_VOICE -> SettingsPage.VOICE
        SettingsIntents.PAGE_TRANSLATE -> SettingsPage.TRANSLATE
        else -> null
    }

@Composable
private fun SettingsContent(
    model: SettingsModel,
    initialPage: SettingsPage? = null,
    appearanceRequest: Int = 0,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable {
        mutableStateOf(if (initialPage != null) SettingsTab.SETTINGS else SettingsTab.HOME)
    }
    var stack by remember {
        mutableStateOf(initialSettingsStack(initialPage))
    }
    // 导入主题后跳到外观页，并重读别处改过的设置
    LaunchedEffect(appearanceRequest) {
        if (appearanceRequest > 0) {
            model.reload()
            stack = emptyList()
            tab = SettingsTab.APPEARANCE
        }
    }
    var statsRefresh by remember { mutableIntStateOf(0) }
    var dictionary by remember { mutableStateOf(DictionarySummary()) }
    var dictionaryVersion by remember { mutableIntStateOf(0) }
    // 词库详情页看的是哪一份；标题也用它
    var dictionaryDetail by remember { mutableStateOf<UserDictRepository.Dictionary?>(null) }
    var showLicenses by remember { mutableStateOf(false) }
    // 导出应用日志的说明弹窗
    var showLogExport by remember { mutableStateOf(false) }
    // 切换到构建版通道时的尝鲜提示弹窗
    var showBuildChannelNotice by remember { mutableStateOf(false) }
    val version = remember(context) { appVersion(context) }
    val glass = LocalLiquidGlass.current
    // 捕获层先铺一层不透明底色，页面转场时的透明像素不会把黑色糊进模糊里；
    // 关闭液态玻璃时不建整屏捕获层，顶栏改用纯色底板与细分隔线，省掉每帧整屏离屏拷贝与高斯模糊
    val pageBackground = MiuixTheme.colorScheme.background
    val backdrop = if (glass) {
        rememberLayerBackdrop {
            drawRect(pageBackground)
            drawContent()
        }
    } else {
        null
    }
    val glassBackdrop = backdrop
    // 外观页与特效页的改动都记进撤销栈，停手一小会儿才记一版；用 Channel 节流，不触发页面重组
    LaunchedEffect(Unit) {
        // 外观页与特效页各记一条撤销链
        // 全量快照放到后台，别占着首帧的主线程
        withContext(Dispatchers.Default) {
            AppearanceHistory.look.reset(context)
            AppearanceHistory.effects.reset(context)
        }
        val dirty = Channel<Unit>(Channel.CONFLATED)
        val prefs = ZgSettings.sharedPreferences(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key != null && AppearanceHistory.tracks(key)) dirty.trySend(Unit)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        try {
            dirty.receiveAsFlow().collectLatest {
                delay(400)
                // 两边各记各的，内容没变的那条自己会跳过
                // 拷贝整份 prefs 再比对，拖滑块时每次停手都要做一遍，放后台
                withContext(Dispatchers.Default) {
                    AppearanceHistory.look.commit(context)
                    AppearanceHistory.effects.commit(context)
                }
            }
        } finally {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
            dirty.close()
        }
    }
    // 当前这一页用的那条链
    val history = if (tab == SettingsTab.APPEARANCE) AppearanceHistory.look else AppearanceHistory.effects
    val undoAppearance = {
        if (history.undo(context)) model.reload()
    }
    val redoAppearance = {
        if (history.redo(context)) model.reload()
    }
    // 宽屏（平板/折叠屏展开态）、横屏或近方形屏幕（如 √2:1 折叠屏外屏）时，把导航栏移到屏幕右侧
    val configuration = LocalConfiguration.current
    val screenW = configuration.screenWidthDp.coerceAtLeast(1)
    val screenH = configuration.screenHeightDp.coerceAtLeast(1)
    // 近方形判定按整块显示屏的长短边算：screenHeightDp 是窗口可用高度，三键导航栏占掉的高度会让 16:9 竖屏误判成近方形
    val aspectRatio = remember(configuration.orientation, screenW, screenH) {
        screenAspectRatio(context)
            ?: (maxOf(screenW, screenH).toFloat() / minOf(screenW, screenH).toFloat())
    }
    // √2:1 这类近方形屏幕：侧栏 + 隐藏系统栏，状态信息改画到侧栏最上面
    val railStatus = aspectRatio <= 1.65f
    val useSideBar = screenW >= KeyboardProfile.WIDE_WIDTH_DP.toInt() ||
        configuration.orientation == Configuration.ORIENTATION_LANDSCAPE ||
        railStatus
    val layoutDirection = LocalLayoutDirection.current
    val density = LocalDensity.current
    // 键盘动画期间 IME inset 逐帧变化，只让布局/绘制阶段读取它，避免整页每帧重组
    val imeInsets = WindowInsets.ime
    val imeBottomPx = remember(imeInsets, density) { derivedStateOf { imeInsets.getBottom(density) } }
    // MIUI/HyperOS 在软键盘弹出与收起的 WindowInsetsAnimation 过程中会临时注入错误的 displayCutout 边距（如 140px），
    // 动画结束后又归零；标题、内容区与侧栏都读系统栏 inset，所以全部改读键盘收起时才更新的稳定值。
    val imeHidden by remember { derivedStateOf { imeBottomPx.value == 0 } }
    val imeOpen = rememberImeTargetVisible() || !imeHidden
    val insetResetKey = Triple(configuration.orientation, screenW, screenH)
    val systemBars = WindowInsets.systemBars
    val statusBars = WindowInsets.statusBars
    val displayCutout = WindowInsets.displayCutout
    // 近方形屏幕是全屏的：系统栏与挖孔全都不留白，页面真正顶到屏幕边；
    // 挖孔只由侧栏状态条按矩形躲（见 railCutoutBottomPx）
    val noInsets = WindowInsets(0, 0, 0, 0)
    val systemLive = remember(systemBars, displayCutout, railStatus) {
        if (railStatus) noInsets else systemBars.union(displayCutout)
    }
    val topBarLive = remember(statusBars, displayCutout, railStatus) {
        if (railStatus) noInsets else statusBars.union(displayCutout)
    }
    val stableSystemInsets = rememberStableInsets(systemLive, imeOpen, insetResetKey)
    val stableTopBarInsets = rememberStableInsets(topBarLive, imeOpen, insetResetKey)
    val endInset = stableSystemInsets
        .only(WindowInsetsSides.End)
        .asPaddingValues()
        .calculateEndPadding(layoutDirection)
    val railEndInset = endInset
    // 卡片自身带 12dp 右外边距，减去 2dp 后卡片右缘到侧栏左缘刚好 10dp，与侧栏右缘到屏幕边 10dp 完全一致
    val sideBarClearance = (railEndInset + NAVIGATION_RAIL_END_MARGIN + NAVIGATION_RAIL_WIDTH - 2.dp)
        .coerceAtLeast(0.dp)
    // 扣掉右侧导航栏占位后内容还够宽就排左右双栏
    val contentWidth = (screenW.dp - if (useSideBar) sideBarClearance else 0.dp).coerceAtLeast(0.dp)
    val twoPane = isTwoPane(contentWidth)

    // 底栏浮在内容上方，滚动到底部时要留出底栏总高度，避免内容被底栏遮挡
    val barInset = stableSystemInsets
        .only(WindowInsetsSides.Bottom)
        .asPaddingValues()
        .calculateBottomPadding()
    val bottomBarMargin = if (barInset != 0.dp) 8.dp + barInset else 36.dp
    // 键盘遮挡高度与「键盘是否可见」都只在布局阶段或状态翻转时读取
    val imeShiftPx = remember(density, barInset) {
        derivedStateOf {
            (imeBottomPx.value - with(density) { barInset.roundToPx() }).coerceAtLeast(0)
        }
    }
    val imeVisible by remember(density, barInset) {
        derivedStateOf {
            imeBottomPx.value > with(density) { barInset.roundToPx() + 24.dp.roundToPx() }
        }
    }
    val previewFocusRequester = remember { FocusRequester() }
    var previewInputBuffer by remember { mutableStateOf("") }
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val hostView = LocalView.current

    // 状态条那块的挖孔躲让：挡住就往挖孔下面躲。系统栏一收，有的 ROM 就不再报挖孔，
    // 所以把读到的最大值留着；没有挖孔的设备读到的永远是 0，布局一点不动
    var cutoutDodgePx by remember(insetResetKey) { mutableIntStateOf(0) }
    // 转屏后窗口度量要晚一两帧才更新，等一会儿再量一次
    LaunchedEffect(hostView, insetResetKey) {
        repeat(3) { withFrameNanos { } }
        cutoutDodgePx = railCutoutBottomPx(hostView, density)
    }
    val railCutoutInset = with(density) { cutoutDodgePx.toDp() }

    // 侧栏状态条要读移动数据制式（4G / 5G），第一次进这个形态时问一次权限
    val phoneStateLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }
    LaunchedEffect(railStatus) {
        if (!railStatus) return@LaunchedEffect
        val activity = context.findActivity() ?: return@LaunchedEffect
        val granted = activity.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) phoneStateLauncher.launch(Manifest.permission.READ_PHONE_STATE)
    }

    // 近方形屏幕整页全屏：藏掉系统状态栏与导航栏，时间与网络改由侧栏顶部自己画
    LaunchedEffect(railStatus) {
        val window = hostView.context.findActivity()?.window ?: return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(window, hostView)
        if (railStatus) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    fun toggleKeyboardPreview() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        if (imeVisible) {
            keyboardController?.hide()
            imm?.hideSoftInputFromWindow(hostView.windowToken, 0)
            focusManager.clearFocus()
        } else {
            previewFocusRequester.requestFocus()
            keyboardController?.show()
            hostView.post {
                imm?.showSoftInput(hostView, 0)
            }
        }
    }

    LaunchedEffect(dictionaryVersion) {
        dictionary = withContext(Dispatchers.IO) {
            val summary = UserDictStore.repository(context).summary()
            DictionarySummary(
                userCount = summary.userCount,
                userTotal = summary.userTotal,
                learned = summary.learned,
                imported = summary.imported,
                importedWords = summary.importedWords,
                dictionaries = summary.dictionaries,
                enabledDictionaries = summary.enabledDictionaries,
                dictionaryWords = summary.dictionaryWords,
            )
        }
    }

    // 回到设置页时重读一次统计与设置，输入法可能刚在别的应用里写过（统计、工具条的夜间模式）
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        var resumedOnce = false
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (resumedOnce) {
                    statsRefresh++
                    model.reload()
                } else {
                    resumedOnce = true
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun toast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    // 应用内更新：打开设置就查一次（自动检查按 6 小时节流），查到新版本弹窗
    var updateChannel by remember { mutableStateOf(AppUpdater.channel(context)) }
    var updateDialog by remember { mutableStateOf(false) }
    val updateState by AppUpdater.state.collectAsState()
    LaunchedEffect(Unit) { AppUpdater.checkIfDue(context) }
    LaunchedEffect(updateState) {
        if (AppUpdater.pendingPrompt(context) != null) updateDialog = true
    }
    fun installUpdate(file: File) {
        if (!AppUpdater.install(context, file)) toast("请允许晢珖安装应用，回来后再点一次「安装」")
    }
    // 检查更新那一行与弹窗共用同一套动作，按当前状态决定做什么
    val updateAction: () -> Unit = {
        when (val state = updateState) {
            UpdateState.Checking -> Unit
            is UpdateState.Available -> updateDialog = true
            is UpdateState.Downloading -> AppUpdater.cancelDownload()
            is UpdateState.Ready -> installUpdate(state.file)
            is UpdateState.Failed -> state.release?.let { AppUpdater.download(context, it) } ?: AppUpdater.check(context)
            else -> AppUpdater.check(context)
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { importDictionary(context, uri) }
            }
            result.onSuccess { imported ->
                dictionaryVersion++
                when (imported) {
                    is DictionaryImport.Installed -> toast(
                        "已导入 ${imported.dictionary.count} 条词，存成词库「${imported.dictionary.title}」",
                    )
                    is DictionaryImport.UserWords -> toast(
                        "已导入 ${imported.dictionary.count} 条词进用户词库「${imported.dictionary.title}」",
                    )
                }
            }.onFailure { error ->
                toast(error.message ?: "导入失败")
            }
        }
    }

    val current = stack.lastOrNull()
    // 撤销 / 重做只在外观页和特效页的首屏出现
    val showHistory = current == null && (tab == SettingsTab.APPEARANCE || tab == SettingsTab.EFFECTS)
    // 双栏时设置页左右分栏：栈空也停在分类列表上，右栏默认显示输入页
    val twoPaneSettings = twoPane && tab == SettingsTab.SETTINGS
    val detailStack = if (stack.isEmpty()) listOf(SettingsPage.INPUT) else stack
    // 返回上一页；双栏时右栏默认的「输入」页不算历史，弹到它就回到分类首页
    fun goBack() {
        val popped = stack.dropLast(1)
        stack = if (twoPaneSettings && popped == listOf(SettingsPage.INPUT)) emptyList() else popped
    }
    // 键盘「更多语言」等入口每次都用新 intent 打开，singleTop 复用 Activity 时靠新 intent 重新落页
    val host = remember(context) { context.findActivity() as? ComponentActivity }
    DisposableEffect(host) {
        val listener = object : Consumer<Intent> {
            override fun accept(value: Intent) {
                val page = pageFromIntent(value) ?: return
                tab = SettingsTab.SETTINGS
                stack = initialSettingsStack(page)
            }
        }
        host?.addOnNewIntentListener(listener)
        onDispose { host?.removeOnNewIntentListener(listener) }
    }
    // 双栏时右栏一直有内容，返回键只在右栏还能回退时才拦
    BackHandler(enabled = if (twoPaneSettings) stack.size > 1 else current != null) {
        goBack()
    }

    /** 切底栏标签时回到该页首页。 */
    fun selectTab(next: SettingsTab) {
        if (next == tab && stack.isEmpty()) {
            if (next == SettingsTab.HOME) statsRefresh++
            return
        }
        tab = next
        stack = emptyList()
        if (next == SettingsTab.HOME) statsRefresh++
    }

    fun openFromSettings(page: SettingsPage, singlePane: Boolean) {
        when (page) {
            SettingsPage.STATS_TODAY, SettingsPage.STATS_ANALYSIS, SettingsPage.STATS_WORDS -> {
                tab = SettingsTab.HOME
                stack = listOf(page)
            }

            else -> stack = if (singlePane) stack + page else listOf(page)
        }
    }

    // 进过的标签页列表，用来决定组合哪几页
    var visitedTabs by remember { mutableStateOf(listOf(tab)) }
    LaunchedEffect(tab) {
        if (tab !in visitedTabs) visitedTabs = visitedTabs + tab
    }
    // 其余标签页紧跟着补齐：第一次打开设置页后不久就把四页都备好，切过去不再等组合
    // 每次打开都先盖加载页，四页备好再掀开
    var preparingPages by remember { mutableStateOf(true) }
    // 备好之前内容透明，备完淡入
    val contentAlphaState = animateFloatAsState(
        targetValue = if (preparingPages) 0f else 1f,
        animationSpec = tween(durationMillis = CONTENT_FADE_MS),
        label = "settingsContent",
    )
    LaunchedEffect(Unit) {
        val startedAt = SystemClock.uptimeMillis()
        // 分帧逐个补齐其余标签页，低端机上避免单帧塞进四个页面的组合与测量导致加载动画卡死
        for (entry in SettingsTab.entries) {
            if (entry !in visitedTabs) {
                visitedTabs = visitedTabs + entry
                withFrameNanos { }
            }
        }
        // 等最后一页的透明预画落下去
        withFrameNanos { }
        // 加载页至少露这么久，备得太快也别一闪而过
        val shown = SystemClock.uptimeMillis() - startedAt
        if (shown < MIN_COVER_MS) delay(MIN_COVER_MS - shown)
        preparingPages = false
    }

    val titleCollapse = remember { TitleCollapse() }
    // 双栏设置页左栏列表单独记滚动，顶栏取两栏里滚得多的那个
    val listCollapse = remember { TitleCollapse() }
    LaunchedEffect(tab, current) {
        titleCollapse.reset()
        listCollapse.reset()
    }

    // 分左右栏（或横屏上下不够高）时，撤销 / 重做落到内容区左下角；否则照旧浮在侧栏上下
    val railDropletsFit = configuration.screenHeightDp.dp >=
        NAVIGATION_RAIL_HEIGHT + 8.dp + NAVIGATION_RAIL_WIDTH +
        (HISTORY_BUTTON_SIZE + 8.dp) * 2 + 24.dp

    // 外观页与特效页改用一行小标题，把高度让给内容
    val compactTitle = current == null &&
        (tab == SettingsTab.APPEARANCE || tab == SettingsTab.EFFECTS)

    // 旋转后宿主尺寸会变，但 graphicsLayer 里读普通属性不会触发重算，所以记成状态
    var hostSize by remember { mutableStateOf(IntSize.Zero) }
    // 侧栏收起时状态条没处摆，圈改成横排贴到时间左侧（横竖屏同一套）
    val horizontalRailStatus = railStatus && current != null && !twoPaneSettings

    Box(modifier = Modifier.fillMaxSize().onSizeChanged { hostSize = it }) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        contentWindowInsets = stableSystemInsets,
        topBar = {
            // 双栏时顶栏通栏模糊，左半边大标题，右半边放右栏二级页的返回键与页名；
            // 其他标签的二级页整页铺开，用普通的返回键顶栏
            val barEndPadding = when {
                horizontalRailStatus -> maxOf(sideBarClearance, railEndInset + NAVIGATION_RAIL_END_MARGIN + 84.dp)
                useSideBar -> sideBarClearance
                else -> 0.dp
            }
            // 近方形屏幕的系统栏是藏掉的，标题行统一让到自绘状态条下面，横竖屏同一个顶距；
            // 挖孔（横屏时落在右上）只由状态条自己躲，不推标题行
            val headerTop = if (railStatus) RAIL_STATUS_TOP + 10.dp else 0.dp
            if (compactTitle) {
                CompactTitleBar(
                    insets = stableTopBarInsets,
                    title = tab.title,
                    backdrop = backdrop,
                    contentEndPadding = barEndPadding,
                )
            } else if (twoPane && (twoPaneSettings || current == null)) {
                CollapsibleTopBar(
                    insets = stableTopBarInsets,
                    title = tab.title,
                    collapse = titleCollapse,
                    extraCollapse = if (twoPaneSettings) listCollapse else null,
                    backdrop = backdrop,
                    split = true,
                    topPadding = headerTop,
                    contentEndPadding = barEndPadding,
                    detail = detailStack.takeIf { twoPaneSettings && it.size > 1 }?.last()?.let { page ->
                        {
                            BackButton(onClick = { goBack() }, backdrop = glassBackdrop)
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = pageTitle(page, dictionaryDetail),
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold,
                                color = MiuixTheme.colorScheme.onBackground,
                                maxLines = 1,
                            )
                        }
                    },
                )
            } else if (current == null) {
                CollapsibleTopBar(
                    insets = stableTopBarInsets,
                    title = tab.title,
                    collapse = titleCollapse,
                    backdrop = backdrop,
                    topPadding = headerTop,
                    contentEndPadding = barEndPadding,
                )
            } else {
                CollapsibleTopBar(
                    insets = stableTopBarInsets,
                    title = pageTitle(current, dictionaryDetail),
                    collapse = titleCollapse,
                    backdrop = backdrop,
                    navigationIcon = { BackButton(onClick = { goBack() }, backdrop = glassBackdrop) },
                    topPadding = headerTop,
                    contentEndPadding = barEndPadding,
                )
            }
        },
        containerColor = MiuixTheme.colorScheme.background,
    ) { padding ->
        // 顶部留白交给各页自己加：二级页的内容要能滚到模糊顶栏底下
        val topInset = padding.calculateTopPadding()
    @Composable
    fun TabPageBody(entry: SettingsTab, page: SettingsPage?) {
        val isRootPage = page == null
        val baseBottomSpacer = if (!isRootPage || useSideBar) {
            24.dp + barInset
        } else {
            bottomBarMargin + NAVIGATION_BAR_THICKNESS + 16.dp
        }
        val pageBottomSpacer = baseBottomSpacer
        val endClearance = if (useSideBar) Modifier.padding(end = sideBarClearance) else Modifier
        if (entry == SettingsTab.EFFECTS) {
            EffectsPage(
                model = model,
                bottomSpacer = pageBottomSpacer,
                modifier = Modifier
                    .padding(top = if (twoPane) 0.dp else topInset)
                    .then(endClearance),
                imeVisible = imeVisible,
                imeShiftPx = { imeShiftPx.value },
                twoPane = twoPane,
                paneTop = topInset,
            )
        } else if (entry == SettingsTab.APPEARANCE && page == null) {
            // 外观首页自己管滚动，预览才能在软键盘收起时置顶常驻
            AppearanceTabPage(
                model = model,
                bottomSpacer = pageBottomSpacer,
                modifier = Modifier
                    .padding(top = if (twoPane) 0.dp else topInset)
                    .then(endClearance),
                imeVisible = imeVisible,
                imeShiftPx = { imeShiftPx.value },
                twoPane = twoPane,
                paneTop = topInset,
            )
        } else if (twoPane && entry == SettingsTab.SETTINGS) {
            // 左栏分类列表，右栏分类内容，两边各自滚动，都能滚到模糊顶栏底下
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .then(endClearance),
                horizontalArrangement = Arrangement.spacedBy(TWO_PANE_GAP),
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .nestedScroll(listCollapse.connection)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Spacer(modifier = Modifier.height(topInset + 8.dp))
                    RootPage(
                        model = model,
                        dictionary = dictionary,
                        version = version,
                        updateState = updateState,
                        updateChannel = updateChannel,
                        onOpen = { openFromSettings(it, singlePane = false) },
                        onLiquidGlassChange = model::setLiquidGlassEnabled,
                        onUpdateNoticeChange = model::setUpdateNoticeEnabled,
                        onUpdateChannelChange = { channel ->
                            if (channel == UpdateChannel.BUILD && updateChannel != UpdateChannel.BUILD) {
                                showBuildChannelNotice = true
                            }
                            updateChannel = channel
                            AppUpdater.setChannel(context, channel)
                        },
                        onUpdateAction = updateAction,
                        onExportLogs = { showLogExport = true },
                        onShowLicenses = { showLicenses = true },
                        selected = detailStack.first(),
                    )
                    Spacer(
                        modifier = Modifier
                            .height(pageBottomSpacer)
                            .imeShiftExtra { imeShiftPx.value },
                    )
                }
                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    AnimatedContent(
                        targetState = detailStack.last(),
                        modifier = Modifier.fillMaxSize(),
                        transitionSpec = { detailTransition() },
                        label = "settingsDetail",
                    ) { detail ->
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .nestedScroll(titleCollapse.connection)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            Spacer(modifier = Modifier.height(topInset + 8.dp))
                            SettingsPageContent(
                                page = detail,
                                model = model,
                                dictionary = dictionary,
                                dictionaryVersion = dictionaryVersion,
                                dictionaryDetail = dictionaryDetail,
                                onOpen = { stack = detailStack + it },
                                onOpenDictionary = {
                                    dictionaryDetail = it
                                    stack = detailStack + SettingsPage.DICTIONARY_DETAIL
                                },
                                onImport = { importLauncher.launch(DICTIONARY_IMPORT_TYPES) },
                                onDictionaryChanged = { dictionaryVersion++ },
                                onToast = { toast(it) },
                            )
                            Spacer(
                                modifier = Modifier
                                    .height(pageBottomSpacer)
                                    .imeShiftExtra { imeShiftPx.value },
                            )
                        }
                    }
                }
            }
        } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (useSideBar && isRootPage) {
                        Modifier.padding(end = sideBarClearance)
                    } else {
                        Modifier
                    },
                )
                .nestedScroll(titleCollapse.connection)
                .verticalScroll(rememberScrollState()),
        ) {
            Spacer(modifier = Modifier.height(topInset + 8.dp))

            when (entry) {
                SettingsTab.HOME -> when (page) {
                    null -> StatsPage(
                        model = model,
                        refresh = statsRefresh,
                        twoPane = twoPane,
                        onOpen = { stack = stack + it },
                    )

                    SettingsPage.STATS_ANALYSIS -> StatsAnalysisPage(model, statsRefresh, twoPane = twoPane)

                    SettingsPage.STATS_WORDS -> StatsWordsPage(statsRefresh, twoPane = twoPane)

                    else -> StatsTodayPage(statsRefresh, twoPane = twoPane)
                }

                SettingsTab.APPEARANCE -> Unit

                SettingsTab.EFFECTS -> Unit

                SettingsTab.SETTINGS -> if (page == null) {
                    RootPage(
                        model = model,
                        dictionary = dictionary,
                        version = version,
                        updateState = updateState,
                        updateChannel = updateChannel,
                        onOpen = { openFromSettings(it, singlePane = true) },
                        onLiquidGlassChange = model::setLiquidGlassEnabled,
                        onUpdateNoticeChange = model::setUpdateNoticeEnabled,
                        onUpdateChannelChange = { channel ->
                            if (channel == UpdateChannel.BUILD && updateChannel != UpdateChannel.BUILD) {
                                showBuildChannelNotice = true
                            }
                            updateChannel = channel
                            AppUpdater.setChannel(context, channel)
                        },
                        onUpdateAction = updateAction,
                        onExportLogs = { showLogExport = true },
                        onShowLicenses = { showLicenses = true },
                    )
                } else {
                    SettingsPageContent(
                        page = page,
                        model = model,
                        dictionary = dictionary,
                        dictionaryVersion = dictionaryVersion,
                        dictionaryDetail = dictionaryDetail,
                        onOpen = { stack = stack + it },
                        onOpenDictionary = {
                            dictionaryDetail = it
                            stack = stack + SettingsPage.DICTIONARY_DETAIL
                        },
                        onImport = { importLauncher.launch(DICTIONARY_IMPORT_TYPES) },
                        onDictionaryChanged = { dictionaryVersion++ },
                        onToast = { toast(it) },
                    )
                }
            }

            // 滚动过程中内容从底栏底下穿过以显现液态玻璃效果，滚到底时留足高度让末项位于底栏上方
            Spacer(
                modifier = Modifier
                    .height(pageBottomSpacer)
                    .imeShiftExtra { imeShiftPx.value },
            )
        }
        }
    }

        Box(modifier = Modifier.fillMaxSize()) {
            // 隐形输入宿主：放在屏幕中心（避开状态栏区域），支持在任意页面点独立圆形键盘按钮直接呼出软键盘测试特效
            BasicTextField(
                value = previewInputBuffer,
                onValueChange = { previewInputBuffer = it.takeLast(64) },
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(1.dp)
                    .alpha(0f)
                    .focusRequester(previewFocusRequester),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(pageBackground)
                    .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier)
                    .padding(
                        start = padding.calculateStartPadding(layoutDirection),
                        end = padding.calculateEndPadding(layoutDirection),
                        bottom = padding.calculateBottomPadding(),
                    ),
            ) {
                // 进过的标签页都留在组合里，切回来只重新摆上屏幕，不重建页面
                // 备好之前先把内容藏起来，背景播放的准备工作不会被看见
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = contentAlphaState.value },
                ) {
                    visitedTabs.forEach { entry ->
                        key(entry) {
                            TabSlot(active = entry == tab) {
                                // 双栏设置页的右栏自己换页，整页不跟着二级页切换，左栏列表才不会跟着滑
                                val pageTarget = if (entry == tab && !(twoPane && entry == SettingsTab.SETTINGS)) {
                                    current
                                } else {
                                    null
                                }
                                AnimatedContent(
                                    // 只有当前标签的那一页跟着二级页切换；其余固定停在首页
                                    targetState = pageTarget,
                                    modifier = Modifier.fillMaxSize(),
                                    transitionSpec = { pageTransition() },
                                    label = "settingsPage",
                                ) { page ->
                                    TabPageBody(entry, page)
                                }
                            }
                        }
                    }
                }
            }

            // 短语表在后重建时，从内容顶部浮出一个气泡，不挡住任何操作
            RebuildBubble(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = topInset + 10.dp),
            )

            // 开源许可清单要挂在 Scaffold 内容里，Scaffold 的 MiuixPopupHost 才渲染得出这个对话框
            if (showLicenses) {
                LicenseDialog(onDismiss = { showLicenses = false })
            }

            // 导出诊断日志：打包要读 logcat，弹窗里忙住，打完直接起系统分享
            if (showLogExport) {
                LogExportDialog(onDismiss = { showLogExport = false }, notify = ::toast)
            }

            if (showBuildChannelNotice) {
                CenteredDialog(
                    show = true,
                    title = "已切换到${UpdateChannel.BUILD.label}",
                    summary = "${UpdateChannel.BUILD.label}可能包含不稳定的改动，仅供尝鲜使用。",
                    onDismissRequest = { showBuildChannelNotice = false },
                ) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(
                            text = "知道了",
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            onClick = { showBuildChannelNotice = false },
                        )
                    }
                }
            }

            // 有可用更新时的弹窗，下载、取消、安装都在里面
            if (updateDialog) {
                UpdateDialog(
                    state = updateState,
                    version = version,
                    channel = updateChannel,
                    onIgnore = { release ->
                        AppUpdater.ignore(context, release)
                        updateDialog = false
                    },
                    onDownload = { release -> AppUpdater.download(context, release) },
                    onCancelDownload = { AppUpdater.cancelDownload() },
                    onInstall = { file ->
                        updateDialog = false
                        installUpdate(file)
                    },
                    onRetry = { release -> AppUpdater.download(context, release) },
                    onDismiss = { updateDialog = false },
                )
            }
        }
    }

        // 底栏 / 侧栏与撤销重做按钮放 Scaffold 外层，压在顶栏模糊层之上，避免横屏时被顶栏遮住
        // 二级菜单隐藏底栏/侧栏；双栏时设置页左栏就是列表，导航栏留着
        AnimatedVisibility(
            visible = current == null || twoPaneSettings,
            enter = fadeIn(animationSpec = tween(durationMillis = 200)),
            exit = fadeOut(animationSpec = tween(durationMillis = 160)),
            modifier = Modifier
                .align(if (useSideBar) Alignment.CenterEnd else Alignment.BottomCenter)
                .then(
                    if (useSideBar) {
                        Modifier.graphicsLayer {
                            // 仅当软键盘上边缘触及侧栏底部时才将侧栏平滑上推，且顶部始终不越过状态栏下缘
                            val hostHeightPx = hostSize.height.toFloat().coerceAtLeast(1f)
                            val railTotalPx = (NAVIGATION_RAIL_HEIGHT + 8.dp + NAVIGATION_RAIL_WIDTH).toPx()
                            val naturalTop = (hostHeightPx - railTotalPx) / 2f
                            val maxBottom = hostHeightPx - imeBottomPx.value.toFloat() - 8.dp.toPx()
                            // 侧栏顶部要让开状态栏；近方形屏幕的状态条是自绘的，按它占的高度让，
                            // 上面还浮着重做时把那个圆钮也算进去
                            // 撤销 / 重做已经挪到内容区左下角时，侧栏不用再给它俩留位置
                            val dropletsInRail = showHistory && railDropletsFit && !twoPane
                            val dropletGap = if (dropletsInRail) HISTORY_BUTTON_SIZE + 8.dp else 0.dp
                            val minTop = if (railStatus) {
                                (RAIL_STATUS_HEIGHT + railCutoutInset + 12.dp + dropletGap).toPx()
                            } else {
                                4.dp.toPx()
                            }
                            // 顶栏让出来的位置也别把侧栏推到底下，屏幕放不下时优先留在屏内
                            val topLimit = minTop.coerceAtMost(hostHeightPx - railTotalPx - 8.dp.toPx())
                            val desiredTop = naturalTop
                                .coerceAtMost(maxBottom - railTotalPx)
                                .coerceAtLeast(topLimit)
                            translationY = desiredTop - naturalTop
                        }
                    } else {
                        // 键盘弹出时底栏跟着上移，位移在布局阶段读取，避免每帧重组
                        Modifier.offset { IntOffset(0, -imeShiftPx.value) }
                    },
                ),
        ) {
            Box {
                SettingsBottomBar(
                    selected = tab,
                    onSelect = { selectTab(it) },
                    // 关掉液态玻璃时不接捕获层，底栏与键盘按钮改用不透明底色
                    backdrop = glassBackdrop,
                    vertical = useSideBar,
                    endInset = railEndInset,
                    keyboardActive = imeVisible,
                    onToggleKeyboard = ::toggleKeyboardPreview,
                )
                // 撤销 / 重做浮在侧栏顶上（窄屏时浮在底栏上方右侧），进出场像水滴一样涨出来
                if (useSideBar && railDropletsFit && !twoPane) {
                    // 重做浮在侧栏上方
                    HistoryDroplet(
                        visible = showHistory,
                        icon = MiuixIcons.Redo,
                        label = "重做",
                        enabled = { history.canRedo },
                        onClick = redoAppearance,
                        backdrop = glassBackdrop,
                        growDown = false,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(end = NAVIGATION_RAIL_END_MARGIN + railEndInset)
                            .offset(y = -(HISTORY_BUTTON_SIZE + 8.dp)),
                    )
                    // 撤销浮在侧栏底部键盘按钮下面；侧栏整体居中，所以从中线往下量
                    HistoryDroplet(
                        visible = showHistory,
                        icon = MiuixIcons.Undo,
                        label = "撤销",
                        enabled = { history.canUndo },
                        onClick = undoAppearance,
                        backdrop = glassBackdrop,
                        growDown = true,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = NAVIGATION_RAIL_END_MARGIN + railEndInset)
                            .offset(
                                y = (NAVIGATION_RAIL_HEIGHT + 8.dp + NAVIGATION_RAIL_WIDTH) / 2 +
                                    8.dp + HISTORY_BUTTON_SIZE / 2,
                            ),
                    )
                } else if (!useSideBar && !twoPane) {
                    HistoryButtonsRow(
                        visible = showHistory,
                        history = history,
                        onUndo = undoAppearance,
                        onRedo = redoAppearance,
                        backdrop = glassBackdrop,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(end = 16.dp)
                            .offset(y = -(HISTORY_BUTTON_SIZE + 10.dp)),
                    )
                }
            }
        }

        // 分左右栏（或侧栏上下放不下两颗水滴）时，摆到内容区左下角
        if (twoPane || (useSideBar && !railDropletsFit)) {
            HistoryButtonsRow(
                visible = showHistory,
                history = history,
                onUndo = undoAppearance,
                onRedo = redoAppearance,
                backdrop = glassBackdrop,
                // 落在内容区的左下角，横屏时那块是空的
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 16.dp, bottom = 12.dp),
            )
        }

        // 近方形屏幕把系统状态栏藏了，时间与网络状态画在侧栏最上面；放最外层才不会被顶栏盖住
        if (railStatus) {
            RailStatusCluster(
                topInset = railCutoutInset,
                horizontal = horizontalRailStatus,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = NAVIGATION_RAIL_END_MARGIN + railEndInset),
            )
        }

        // 其余标签页备好之前整页盖住，备好直接掀开
        AnimatedVisibility(
            visible = preparingPages,
            exit = fadeOut(animationSpec = tween(durationMillis = COVER_FADE_MS)),
            modifier = Modifier.fillMaxSize(),
        ) {
            LoadingCover()
        }
    }
}

/** 短语表正在后台重建时的置顶气泡：左边转圈，右边一行说明。 */
@Composable
private fun RebuildBubble(modifier: Modifier = Modifier) {
    var rebuilding by remember { mutableStateOf(UserDictSync.rebuilding) }
    val listener = remember {
        object : UserDictSync.RebuildListener {
            override fun onRebuildChanged(running: Boolean) {
                rebuilding = running
            }
        }
    }
    DisposableEffect(listener) {
        UserDictSync.watchRebuild(listener)
        onDispose { UserDictSync.unwatchRebuild(listener) }
    }
    AnimatedVisibility(
        visible = rebuilding,
        enter = fadeIn(animationSpec = tween(durationMillis = 160)) +
            slideInVertically(animationSpec = tween(durationMillis = 160)) { -it / 2 },
        exit = fadeOut(animationSpec = tween(durationMillis = 140)),
        modifier = modifier,
    ) {
        val accent = MiuixTheme.colorScheme.primary
        Row(
            modifier = Modifier
                .background(MiuixTheme.colorScheme.surfaceVariant, RoundedCornerShape(50))
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AndroidView(
                factory = { ctx ->
                    ProgressBar(ctx, null, android.R.attr.progressBarStyle).apply {
                        indeterminateTintList = android.content.res.ColorStateList.valueOf(accent.toArgb())
                    }
                },
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "正在重建词库…",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onBackgroundVariant,
            )
        }
    }
}

/** 设置页还在准备其余标签页时盖住整页，中间转圈并显示「加载中」。 */
@Composable
private fun LoadingCover(modifier: Modifier = Modifier) {
    val accent = MiuixTheme.colorScheme.primary
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MiuixTheme.colorScheme.background),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            AndroidView(
                factory = { ctx ->
                    ProgressBar(ctx, null, android.R.attr.progressBarStyle).apply {
                        indeterminateTintList = android.content.res.ColorStateList.valueOf(accent.toArgb())
                    }
                },
                modifier = Modifier.size(64.dp),
            )
            Spacer(modifier = Modifier.height(18.dp))
            Text(
                text = "加载中",
                fontSize = 18.sp,
                color = MiuixTheme.colorScheme.onBackground,
            )
        }
    }
}

/** 顶栏大标题的折叠进度：跟着页面已滚动的距离走，只观察滚动、不吃掉滚动。 */
@Stable
private class TitleCollapse {
    /** 当前页从顶部往下滚过的距离。 */
    private var scrolledPx by mutableFloatStateOf(0f)

    /** 0 为展开，1 为完全收起。 */
    fun fraction(rangePx: Float): Float = (scrolledPx / rangePx).coerceIn(0f, 1f)

    fun reset() {
        scrolledPx = 0f
    }

    val connection = object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (consumed.y != 0f) scrolledPx = (scrolledPx - consumed.y).coerceAtLeast(0f)
            return Offset.Zero
        }
    }
}

/**
 * 挡在侧栏状态条上面的挖孔底边（px），没有挖孔或读不到时是 0。
 *
 * 挖孔从窗口度量里读：窗口自己的 `WindowInsets` 一旦收起系统栏就不再带它了。
 */
private fun railCutoutBottomPx(view: android.view.View, density: androidx.compose.ui.unit.Density): Int {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return 0
    val metrics = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        view.context.getSystemService(android.view.WindowManager::class.java)?.currentWindowMetrics
    } else {
        null
    }
    val cutout = metrics?.windowInsets?.displayCutout ?: view.rootWindowInsets?.displayCutout ?: return 0
    val windowWidth = metrics?.bounds?.width() ?: view.width
    val rects = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        cutout.boundingRects.toList()
    } else {
        listOfNotNull(cutout.boundingRectTop)
    }
    val anchorLeft = windowWidth - with(density) {
        (NAVIGATION_RAIL_END_MARGIN + NAVIGATION_RAIL_WIDTH).roundToPx()
    }
    val anchorBottom = with(density) { RAIL_STATUS_HEIGHT.roundToPx() }
    return rects.filter { it.left < windowWidth && it.right > anchorLeft && it.top < anchorBottom }
        .maxOfOrNull { it.bottom } ?: 0
}

/** 顶栏：只留状态栏下面一行小标题，内容紧接着往下排。 */
@Composable
private fun CompactTitleBar(
    insets: WindowInsets,
    title: String,
    backdrop: LayerBackdrop?,
    modifier: Modifier = Modifier,
    contentEndPadding: Dp = 0.dp,
) {
    val background = MiuixTheme.colorScheme.background
    Box(modifier = modifier.fillMaxWidth()) {
        if (backdrop != null) {
            Box(modifier = Modifier.matchParentSize().blurFadeBackground(backdrop, background))
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (backdrop != null) Modifier else Modifier.background(background))
                .windowInsetsPadding(insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                // 顶部留白与行高跟侧栏状态条的时间那行一致，两边字才对得齐；
                // 高度交给行高撑开，硬压高度会把字的底部裁掉
                .padding(top = RAIL_STATUS_TOP, start = 26.dp, end = 24.dp + contentEndPadding),
            verticalAlignment = Alignment.Top,
        ) {
            Text(
                text = title,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = MiuixTheme.colorScheme.onBackground,
                maxLines = 1,
            )
        }
    }
}

/** 顶栏：页面在顶部时居左显示大标题，往下滚时标题随内容同步缩小，收起后底边出现分隔线。 */
@Composable
private fun CollapsibleTopBar(
    insets: WindowInsets,
    title: String,
    collapse: TitleCollapse,
    modifier: Modifier = Modifier,
    backdrop: LayerBackdrop? = null,
    navigationIcon: (@Composable () -> Unit)? = null,
    extraCollapse: TitleCollapse? = null,
    split: Boolean = false,
    detail: (@Composable RowScope.() -> Unit)? = null,
    topPadding: Dp = 0.dp,
    contentEndPadding: Dp = 0.dp,
) {
    // 双栏时标题只占一行小字，把高度让给内容
    val expandedHeight = if (split) 52.dp else 66.dp
    val fraction: (Float) -> Float = { range ->
        maxOf(collapse.fraction(range), extraCollapse?.fraction(range) ?: 0f)
    }
    val background = MiuixTheme.colorScheme.background
    val dividerColor = MiuixTheme.colorScheme.dividerLine
    // 高度固定，缩放与分隔线都只在绘制阶段按滚动进度算，不引起重组与重排
    Box(modifier = modifier.fillMaxWidth()) {
        // 模糊底板单独一层垫在标题后面，渐隐遮罩不影响标题文字；铺满整宽避免右侧状态区穿透
        if (backdrop != null) {
            Box(modifier = Modifier.matchParentSize().blurFadeBackground(backdrop, background))
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (backdrop != null) Modifier else Modifier.background(background))
                .drawWithContent {
                    drawContent()
                    val alpha = if (backdrop != null) 0f else fraction(COLLAPSE_RANGE.toPx())
                    if (alpha > 0f) {
                        val stroke = 0.6.dp.toPx()
                        drawLine(
                            color = dividerColor.copy(alpha = dividerColor.alpha * alpha),
                            start = Offset(0f, size.height - stroke / 2f),
                            end = Offset(size.width, size.height - stroke / 2f),
                            strokeWidth = stroke,
                        )
                    }
                }
                .windowInsetsPadding(insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(top = topPadding)
                .height(expandedHeight)
                .padding(
                    start = when {
                        split -> 0.dp
                        navigationIcon != null -> 12.dp
                        else -> 26.dp
                    },
                    end = (if (split) 0.dp else 24.dp) + contentEndPadding,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (navigationIcon != null) {
                navigationIcon()
                Spacer(modifier = Modifier.width(10.dp))
            }
            Text(
                text = title,
                fontSize = 34.sp,
                fontWeight = FontWeight.Bold,
                color = MiuixTheme.colorScheme.onBackground,
                maxLines = 1,
                modifier = Modifier
                    .then(if (split) Modifier.weight(1f).padding(start = 26.dp) else Modifier)
                    .graphicsLayer {
                        if (split) return@graphicsLayer
                        val progress = fraction(COLLAPSE_RANGE.toPx())
                        val scale = lerp(1f, COLLAPSED_TITLE_SP / 34f, progress)
                        scaleX = scale
                        scaleY = scale
                        transformOrigin = TransformOrigin(0f, 0.5f)
                    },
            )
            // 双栏时右半边对齐右栏，放右栏页面的返回键与页名
            if (split) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = TWO_PANE_GAP / 2 + 12.dp, end = 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    detail?.invoke(this)
                }
            }
        }
    }
}

/** 顶栏底板：模糊底下滚过的内容并铺一层半透明底色，下缘渐隐到清晰内容。 */
private fun Modifier.blurFadeBackground(backdrop: LayerBackdrop, background: Color): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        drawRect(
            brush = Brush.verticalGradient(
                0f to Color.Black,
                BLUR_SOLID_UNTIL to Color.Black,
                1f to Color.Transparent,
            ),
            blendMode = BlendMode.DstIn,
        )
    }
    .drawBackdrop(
        backdrop = backdrop,
        shape = { RectangleShape },
        effects = {
            downscaleFactor = 2
            blur(16.dp.toPx(), 16.dp.toPx())
        },
        onDrawSurface = { drawRect(background.copy(alpha = 0.8f)) },
    )

/** 顶栏模糊底板保持实心的比例，往下渐隐。 */
private const val BLUR_SOLID_UNTIL = 0.8f

/** 后台补组合其余标签页时两页之间的间隔。 */
private const val PRELOAD_GAP_MS = 0L

/** 备好之后内容淡入的时长。 */
private const val CONTENT_FADE_MS = 200

/** 加载页至少显示的时长。 */
private const val MIN_COVER_MS = 260L

/** 加载页掀开、内容淡入的时长。 */
private const val COVER_FADE_MS = 200

/** 大标题收起后的字号。 */
private const val COLLAPSED_TITLE_SP = 26f

/** 大标题缩到小标题所需的滚动距离。 */
private val COLLAPSE_RANGE = 56.dp

/** 同一标签内进出二级页：横向滑入淡入，回首页反过来。 */
private fun AnimatedContentTransitionScope<SettingsPage?>.pageTransition(): ContentTransform {
    val from = initialState
    val to = targetState
    val forward = when {
        from == null -> true
        to == null -> false
        else -> to.ordinal > from.ordinal
    }
    val enter = slideInHorizontally(animationSpec = tween(durationMillis = 320)) { width ->
        if (forward) width / 4 else -width / 4
    } + fadeIn(animationSpec = tween(durationMillis = 220))
    val exit = slideOutHorizontally(animationSpec = tween(durationMillis = 320)) { width ->
        if (forward) -width / 12 else width / 12
    } + fadeOut(animationSpec = tween(durationMillis = 220))
    return (enter togetherWith exit).using(SizeTransform(clip = false))
}

/**
 * 常驻标签页容器：不显示的页照样留在组合里，切回来只重新摆上屏幕。
 *
 * 每一页在还没显示时先透明地画一帧，把首帧的绘制开销也提前付掉。
 */
@Composable
private fun TabSlot(active: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    // 这一页是否已经透明地画过一帧
    var painted by remember { mutableStateOf(false) }
    val warmup = !active && !painted
    LaunchedEffect(warmup) {
        if (!warmup) return@LaunchedEffect
        withFrameNanos { painted = true }
    }
    Layout(
        content = { CompositionLocalProvider(LocalTabActive provides active) { content() } },
        modifier = modifier,
    ) { measurables, constraints ->
        // 隐藏页完成首帧预画后跳过测量与摆放，避免窗口/键盘动画时四个标签页一起重测
        if (!active && !warmup) {
            return@Layout layout(constraints.maxWidth, constraints.maxHeight) {}
        }
        val placeables = measurables.map { it.measure(constraints) }
        layout(constraints.maxWidth, constraints.maxHeight) {
            if (active) {
                placeables.forEach { it.placeRelative(0, 0) }
            } else {
                placeables.forEach { it.placeWithLayer(0, 0) { alpha = 0f } }
            }
        }
    }
}

/** 双栏右栏换页：按页面顺序前后横向滑动。 */
private fun AnimatedContentTransitionScope<SettingsPage>.detailTransition(): ContentTransform {
    val forward = targetState.ordinal > initialState.ordinal
    val enter = slideInHorizontally(animationSpec = tween(durationMillis = 320)) { width ->
        if (forward) width / 4 else -width / 4
    } + fadeIn(animationSpec = tween(durationMillis = 220))
    val exit = slideOutHorizontally(animationSpec = tween(durationMillis = 320)) { width ->
        if (forward) -width / 12 else width / 12
    } + fadeOut(animationSpec = tween(durationMillis = 160))
    return (enter togetherWith exit).using(SizeTransform(clip = false))
}

/** 词库导入可接受的文件类型。 */
private val DICTIONARY_IMPORT_TYPES = arrayOf(
    "text/*",
    "application/octet-stream",
    "application/x-yaml",
    "application/yaml",
    "application/zip",
    "application/x-zip",
    "application/x-zip-compressed",
    "application/x-tar",
    "application/zstd",
    "application/x-zstd",
)

/** 设置分类下的二级页内容，单栏整页与双栏右栏共用。 */
@Composable
private fun SettingsPageContent(
    page: SettingsPage,
    model: SettingsModel,
    dictionary: DictionarySummary,
    /** 词库版本号：导入、下载、增删词库后变，二级页据此重读。 */
    dictionaryVersion: Int,
    dictionaryDetail: UserDictRepository.Dictionary?,
    onOpen: (SettingsPage) -> Unit,
    onOpenDictionary: (UserDictRepository.Dictionary) -> Unit,
    onImport: () -> Unit,
    onDictionaryChanged: () -> Unit,
    onToast: (String) -> Unit,
) {
    when (page) {
        SettingsPage.INPUT -> InputPage(model = model, onOpen = onOpen)

        SettingsPage.KEYBOARD -> KeyboardPage(model = model, onOpen = onOpen)

        SettingsPage.MULTILINGUAL -> MultilingualPage(model)

        SettingsPage.PUNCTUATION -> PunctuationPage(model)

        SettingsPage.FUZZY -> FuzzyPinyinPage(model)

        SettingsPage.GRAMMAR_MODEL -> GrammarModelPage(model = model, onToast = onToast)

        SettingsPage.CORRECTION -> CorrectionPage(model)

        SettingsPage.SENTENCE_GUESS -> GuessModelPage(model = model, onToast = onToast)

        SettingsPage.BACKSPACE -> BackspacePage(model)

        SettingsPage.HANDWRITING -> HandwritingPage(model = model)

        SettingsPage.VOICE -> VoicePage(model = model, onToast = onToast)

        SettingsPage.TRANSLATE -> TranslatePage(model = model, onToast = onToast)

        SettingsPage.QUICK_PHRASE -> QuickPhrasePage(model)

        SettingsPage.DICTIONARY -> DictionaryPage(
            model = model,
            refresh = dictionaryVersion,
            onChanged = onDictionaryChanged,
            onOpenUser = { onOpen(SettingsPage.DICTIONARY_USER) },
            onOpenBlocked = { onOpen(SettingsPage.DICTIONARY_BLOCKED) },
            onOpenDictionary = onOpenDictionary,
            onImport = onImport,
            onDownload = { onOpen(SettingsPage.DICTIONARY_DOWNLOAD) },
        )

        SettingsPage.DICTIONARY_USER -> DictionaryUserPage(
            onChanged = onDictionaryChanged,
            onOpenDictionary = onOpenDictionary,
        )

        SettingsPage.DICTIONARY_DETAIL -> DictionaryDetailPage(
            dictionary = dictionaryDetail,
            onChanged = onDictionaryChanged,
        )

        SettingsPage.DICTIONARY_BLOCKED -> BlockedWordsPage()

        SettingsPage.DICTIONARY_DOWNLOAD -> DictionaryDownloadPage(
            onChanged = onDictionaryChanged,
            onOpenSogou = { onOpen(SettingsPage.DICTIONARY_SOGOU) },
            onOpenGrammarModel = { onOpen(SettingsPage.GRAMMAR_MODEL) },
        )

        SettingsPage.DICTIONARY_SOGOU -> SogouDictionaryPage(onChanged = onDictionaryChanged)

        SettingsPage.FEEDBACK -> FeedbackPage(model)

        SettingsPage.SYNC -> SyncPage(
            onToast = onToast,
            onChanged = onDictionaryChanged,
        )

        // 统计的二级页挂在首页标签下，不走设置分类
        SettingsPage.STATS_TODAY, SettingsPage.STATS_ANALYSIS, SettingsPage.STATS_WORDS -> Unit
    }
}

/** 开源许可：条目名用上游原名，一格一个。 */
private val LICENSE_ENTRIES: List<Pair<String, String>> = listOf(
    // rime 与原生依赖
    "librime" to "BSD 3-Clause",
    "librime-octagram" to "BSD 3-Clause",
    "macbert4csc-base-chinese" to "Apache 2.0",
    "librime-predict" to "BSD 3-Clause",
    "boost" to "Boost Software License 1.0",
    "glog" to "BSD 3-Clause",
    "leveldb" to "BSD 3-Clause",
    "snappy" to "BSD 3-Clause",
    "marisa-trie" to "BSD 2-Clause / LGPL 2.1+",
    "yaml-cpp" to "MIT License",
    "opencc" to "Apache License 2.0",
    // 方案、码表与语料
    "rime-ice" to "GPL-3.0",
    "rime-frost" to "GPL-3.0",
    "rime-cantonese" to "CC BY 4.0",
    "OpenStreetMap" to "ODbL 1.0",
    "rime-wanxiang-data (RIME-LMDG)" to "CC BY 4.0",
    "rime-cangjie" to "LGPL-3.0",
    "Cangjie5" to "MIT License",
    "rime-stroke" to "LGPL-3.0",
    "rime-bopomofo" to "LGPL-3.0",
    "jaroomaji" to "Apache License 2.0",
    "LCCC" to "MIT License",
    "JMdict" to "CC BY-SA 4.0",
    "KANJIDIC2" to "CC BY-SA 4.0",
    "Unihan" to "Unicode License V3",
    "pinyin-data" to "MIT License",
    "jieba" to "MIT License",
    "FrequencyWords" to "CC BY-SA 4.0",
    "Tatoeba" to "CC BY 2.0 FR",
    "imewlconverter" to "GPL-3.0",
    "Make Me a Hanzi" to "Arphic Public License",
    "animCJK" to "Arphic Public License",
    "cjkvi-ids" to "GPL-2.0",
    // 手写
    "ochwpro" to "MIT License",
    "PaddleOCR (PP-OCRv5)" to "Apache License 2.0",
    "CyIME" to "GPL-3.0",
    // 语音
    "k2-fsa/sherpa-onnx" to "Apache License 2.0",
    "onnxruntime" to "MIT License",
    "Silero VAD" to "MIT License",
    "GTCRN" to "MIT License",
    "DPDFNet" to "MIT License",
    "SenseVoice" to "MIT License",
    "X-ASR" to "Apache License 2.0",
    // 框架与库
    "Kotlin" to "Apache License 2.0",
    "kotlinx.coroutines" to "Apache License 2.0",
    "AndroidX" to "Apache License 2.0",
    "Jetpack Compose" to "Apache License 2.0",
    "Miuix" to "Apache License 2.0",
    "okhttp" to "Apache License 2.0",
    "okio" to "Apache License 2.0",
    "exp4j" to "Apache License 2.0",
    "commons-compress" to "Apache License 2.0",
    "zstd-jni" to "BSD 2-Clause",
    "zstd" to "BSD 3-Clause",
)

@Composable
private fun LicenseDialog(onDismiss: () -> Unit) {
    CenteredDialog(
        show = true,
        title = "开源许可",
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 360.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            LICENSE_ENTRIES.forEachIndexed { index, (name, license) ->
                if (index > 0) HorizontalDivider()
                LicenseRow(name = name, license = license)
            }
        }
    }
}

@Composable
private fun LicenseRow(name: String, license: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
    ) {
        Text(text = name, style = MiuixTheme.textStyles.body1)
        Text(
            text = license,
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
        )
    }
}

/**
 * 键盘遮挡的额外底部留白。高度只在布局阶段读取，键盘动画期间不触发重组。
 */
internal fun Modifier.imeShiftExtra(imeShiftPx: () -> Int): Modifier = layout { measurable, constraints ->
    val extra = imeShiftPx().coerceAtLeast(0)
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height + extra) {
        placeable.place(0, 0)
    }
}

/** 整块显示屏的长短边之比（含系统栏区域），读不到时返回 null。 */
private fun screenAspectRatio(context: Context): Float? {
    val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return null
    val (widthPx, heightPx) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val bounds = windowManager.maximumWindowMetrics.bounds
        bounds.width() to bounds.height()
    } else {
        @Suppress("DEPRECATION")
        val metrics = DisplayMetrics()
        windowManager.defaultDisplay.getRealMetrics(metrics)
        metrics.widthPixels to metrics.heightPixels
    }
    if (widthPx <= 0 || heightPx <= 0) return null
    return maxOf(widthPx, heightPx).toFloat() / minOf(widthPx, heightPx).toFloat()
}

private fun appVersion(context: Context): String = runCatching {
    val manager = context.packageManager
    val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        manager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
    } else {
        @Suppress("DEPRECATION")
        manager.getPackageInfo(context.packageName, 0)
    }
    info.versionName ?: "未知"
}.getOrDefault("未知")
