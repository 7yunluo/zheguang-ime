// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.yunluo.zheguang.core.KeyboardEffectConfig
import dev.yunluo.zheguang.core.KeyboardLayouts
import dev.yunluo.zheguang.core.QuickPunctuation
import dev.yunluo.zheguang.core.StartupWarmup
import dev.yunluo.zheguang.core.WarmupState
import dev.yunluo.zheguang.imeview.KeyboardPreviewView
import dev.yunluo.zheguang.settings.liquid.LocalDeviceTilt
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.blur.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.blur.sensor.rememberDeviceTilt
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.ChevronForward
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 引导页的页面顺序。 */
internal enum class OnboardingStep { ENABLE, LAYOUT, LOADING }

/** 26 键。 */
private const val LAYOUT_QWERTY = "qwerty"

/** 9 键。 */
private const val LAYOUT_NINE = "nine"

/** 双拼方案下标与 prefs 取值的对应，与设置页共用一张表。 */
private val SCHEMES = listOf("none", "xiaohe", "ziranma", "microsoft")

/** 第一步轮询系统状态的时间间隔。 */
private const val STEP_POLL_MS = 500L

/** 键盘预览的高度，键盘按宽度等比缩进这个框里。 */
private val PREVIEW_HEIGHT = 200.dp

/** 引导页入口。 */
@Composable
internal fun OnboardingScreen(onFinish: () -> Unit, warmupOnly: Boolean = false) {
    val context = LocalContext.current
    val dark = when (ZgSettings.themeMode(context)) {
        ZgSettings.THEME_DARK -> true
        ZgSettings.THEME_LIGHT -> false
        else -> isSystemInDarkTheme()
    }
    val source = ZgSettings.keyboardColorSource(context)
    val seed = if (source == ZgSettings.COLOR_SOURCE_CUSTOM) {
        ZgSettings.keyboardSeedColor(context)
    } else {
        remember(source, dark) { KeyboardPalettes.systemSeed(context) }
    }
    val colors = remember(source, seed, dark) { settingsColors(settingsScheme(source, seed, dark)) }
    MiuixTheme(colors = colors) {
        SystemBarAppearance(dark)
        val liquidGlass = remember(context) {
            ZgSettings.liquidGlassEnabled(context) && isRuntimeShaderSupported()
        }
        // 整页共享一个重力倾角传感器，液态玻璃关闭时不注册监听
        val deviceTilt = if (liquidGlass) rememberDeviceTilt() else null
        CompositionLocalProvider(
            LocalLiquidGlass provides liquidGlass,
            LocalDeviceTilt provides deviceTilt,
        ) {
            OnboardingContent(onFinish, warmupOnly)
        }
    }
}

@Composable
private fun OnboardingContent(onFinish: () -> Unit, warmupOnly: Boolean = false) {
    val context = LocalContext.current
    // 更新后的预热页直接停在加载那一步，不重走启用与选布局
    var step by rememberSaveable {
        mutableStateOf(if (warmupOnly) OnboardingStep.LOADING else OnboardingStep.ENABLE)
    }
    var layout by rememberSaveable {
        mutableStateOf(if (ZgSettings.inputLayout(context) == LAYOUT_NINE) LAYOUT_NINE else LAYOUT_QWERTY)
    }
    var schemeIndex by rememberSaveable {
        mutableStateOf(SCHEMES.indexOf(ZgSettings.doublePinyin(context)).coerceAtLeast(0))
    }
    // 用户有没有真的点过布局选项：没点过就不该把现有布局（可能是手写 / 笔画 / 注音）改掉
    var layoutTouched by rememberSaveable { mutableStateOf(false) }
    var enabled by remember { mutableStateOf(ImeSetup.isEnabled(context)) }
    var current by remember { mutableStateOf(ImeSetup.isCurrent(context)) }
    val warm = rememberWarmup()

    // 系统选择输入法的弹窗不算生命周期切换，回不到 ON_RESUME，所以这一步直接轮询
    LaunchedEffect(step) {
        if (step != OnboardingStep.ENABLE) return@LaunchedEffect
        while (true) {
            enabled = ImeSetup.isEnabled(context)
            current = ImeSetup.isCurrent(context)
            delay(STEP_POLL_MS)
        }
    }
    // 资源加载完就离开加载页
    LaunchedEffect(warm.finished, step) {
        if (warm.finished && step == OnboardingStep.LOADING) {
            delay(400)
            onFinish()
        }
    }

    // 返回键退回上一步，第一步再按才退出
    BackHandler(enabled = !warmupOnly && step != OnboardingStep.ENABLE) {
        step = when (step) {
            OnboardingStep.LOADING -> OnboardingStep.LAYOUT
            else -> OnboardingStep.ENABLE
        }
    }

    fun writeInputMode() {
        // 没点过布局就不写：重跑引导页（换过输入法又点图标会回来）会把笔画 / 仓颉 / 注音 / 手写的
        // 偏好冲成 26 键，而引导页只有 26 键与 9 键两项，冲掉就选不回来
        if (!layoutTouched) return
        if (layout == LAYOUT_NINE) {
            // 九键不动双拼方案：切回 26 键仍是用户上次选的那套
            ZgSettings.setInputLayout(context, LAYOUT_NINE)
        } else {
            ZgSettings.setInputLayout(context, LAYOUT_QWERTY)
            ZgSettings.setDoublePinyin(context, SCHEMES[schemeIndex])
        }
        // 日语会把输入方式强制成全拼，这里固定回中文，两个键才真的生效
        ZgSettings.setInputLanguage(context, ZgSettings.LANGUAGE_CHINESE)
    }

    fun start() {
        writeInputMode()
        ZgSettings.setOnboardingDone(context, true)
        if (warm.finished) onFinish() else step = OnboardingStep.LOADING
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (warmupOnly) {
            // 更新后的预热页只有一段，不摆三步圆点免得让人以为还要走流程
            Spacer(
                modifier = Modifier.windowInsetsPadding(
                    WindowInsets.statusBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top),
                ),
            )
        } else {
            StepDots(
                step = step,
                modifier = Modifier.windowInsetsPadding(
                    WindowInsets.statusBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top),
                ),
            )
        }
        AnimatedContent(
            targetState = step,
            transitionSpec = { stepTransition() },
            label = "onboarding-step",
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) { page ->
            Column(modifier = Modifier.fillMaxSize()) {
                StepTitle(step = page)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    when (page) {
                        OnboardingStep.ENABLE -> EnableStep(
                            enabled = enabled,
                            current = current,
                            modifier = Modifier.fillMaxSize(),
                        )

                        OnboardingStep.LAYOUT -> LayoutStep(
                            layout = layout,
                            schemeIndex = schemeIndex,
                            onLayout = {
                                layout = it
                                layoutTouched = true
                            },
                            onScheme = {
                                schemeIndex = it
                                layoutTouched = true
                            },
                            modifier = Modifier.fillMaxSize(),
                        )

                        OnboardingStep.LOADING -> LoadingStep(
                            warm = warm,
                            warmupOnly = warmupOnly,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
        if (warmupOnly) {
            // 预热页没有下一步，加载条已经说了在干什么
            return@Column
        }
        Footer(
            step = step,
            warm = warm,
            // 两件事都做完才让往下走
            canContinue = step != OnboardingStep.ENABLE || (enabled && current),
            onPrimary = {
                when (step) {
                    OnboardingStep.ENABLE -> step = OnboardingStep.LAYOUT
                    OnboardingStep.LAYOUT -> start()
                    OnboardingStep.LOADING -> Unit
                }
            },
            onRetry = { StartupWarmup.runner?.retry() },
            onSkip = {
                ZgSettings.setOnboardingDone(context, true)
                onFinish()
            },
        )
    }
}

/** 顶部的三步圆点，翻页时不动。 */
@Composable
private fun StepDots(step: OnboardingStep, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 24.dp, top = 28.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        OnboardingStep.entries.forEach { item ->
            val active = item.ordinal <= step.ordinal
            Box(
                modifier = Modifier
                    .size(width = if (item == step) 18.dp else 6.dp, height = 6.dp)
                    .background(
                        color = if (active) {
                            MiuixTheme.colorScheme.primary
                        } else {
                            MiuixTheme.colorScheme.surfaceContainerHighest
                        },
                        shape = CircleShape,
                    ),
            )
        }
    }
}

/** 每一页的标题与说明，跟着内容一起转场。 */
@Composable
private fun StepTitle(step: OnboardingStep) {
    val (title, subtitle) = when (step) {
        OnboardingStep.ENABLE -> "启用晢珖输入法" to "系统不允许应用自己启用输入法，需要你在系统设置里勾一下。"
        OnboardingStep.LAYOUT -> "挑一种顺手的键盘" to ""
        OnboardingStep.LOADING -> "正在加载输入法资源" to "加载完就能直接打字，第一次弹出键盘不用再等。"
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 24.dp, top = 14.dp),
    ) {
        Text(text = title, fontSize = 30.sp, fontWeight = FontWeight.Bold)
        if (subtitle.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = subtitle,
                fontSize = 14.sp,
                color = MiuixTheme.colorScheme.onBackgroundVariant,
            )
        }
    }
}

/** 三步之间的转场：往后推进从左进右出，回退反过来。 */
private fun AnimatedContentTransitionScope<OnboardingStep>.stepTransition(): ContentTransform {
    val forward = targetState.ordinal > initialState.ordinal
    val enter = slideInHorizontally(animationSpec = tween(durationMillis = 320)) { width ->
        if (forward) width / 4 else -width / 4
    } + fadeIn(animationSpec = tween(durationMillis = 220))
    val exit = slideOutHorizontally(animationSpec = tween(durationMillis = 320)) { width ->
        if (forward) -width / 12 else width / 12
    } + fadeOut(animationSpec = tween(durationMillis = 160))
    return (enter togetherWith exit).using(SizeTransform(clip = false))
}

/** 第一步：两件事，每件一行，右边直接给入口。 */
@Composable
private fun EnableStep(enabled: Boolean, current: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Column(
        modifier = modifier.padding(top = 8.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        SettingsCard(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
        ) {
            SetupRow(
                index = "1",
                title = "启用输入法",
                // 系统把 ACTION_INPUT_METHOD_SETTINGS 落在「语言与输入法」，勾选在它下面的「输入法管理」里
                state = if (enabled) "已启用" else "未启用 · 在「输入法管理」里勾选",
                done = enabled,
                action = "去启用",
                onAction = { ImeSetup.openSystemSettings(context) },
            )
        }
        // 两张卡片之间的向下箭头：转 90° 复用现成的 chevron
        Icon(
            imageVector = MiuixIcons.ChevronForward,
            contentDescription = null,
            tint = MiuixTheme.colorScheme.onBackgroundVariant,
            modifier = Modifier
                .padding(vertical = 10.dp)
                .size(20.dp)
                .rotate(90f),
        )
        SettingsCard(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
        ) {
            SetupRow(
                index = "2",
                title = "设置当前输入法",
                state = if (current) "晢珖输入法" else "还不是晢珖",
                done = current,
                action = "去设置",
                onAction = { ImeSetup.showPicker(context) },
            )
        }
    }
}

/** 一项设置：序号、名称、当前状态，右边是入口或「已完成」。 */
@Composable
private fun SetupRow(
    index: String,
    title: String,
    state: String,
    done: Boolean,
    action: String,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .background(
                    color = if (done) {
                        MiuixTheme.colorScheme.primary
                    } else {
                        MiuixTheme.colorScheme.surfaceContainerHighest
                    },
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = index,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = if (done) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onBackgroundVariant,
            )
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, fontSize = 18.sp, fontWeight = FontWeight.Medium)
            Spacer(modifier = Modifier.height(5.dp))
            Text(
                text = state,
                fontSize = 14.sp,
                color = if (done) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onBackgroundVariant,
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        if (done) {
            Text(
                text = "已完成",
                fontSize = 15.sp,
                color = MiuixTheme.colorScheme.primary,
            )
        } else {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.12f))
                    .clickable(onClick = onAction)
                    .padding(horizontal = 16.dp, vertical = 9.dp),
            ) {
                Text(
                    text = action,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.primary,
                )
            }
        }
    }
}

/** 第二步：选输入方式，并给一份真键盘预览。 */
@Composable
private fun LayoutStep(
    layout: String,
    schemeIndex: Int,
    onLayout: (String) -> Unit,
    onScheme: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val nine = layout == LAYOUT_NINE
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(top = 20.dp, bottom = 12.dp),
    ) {
        SegmentedPills(
            options = listOf("26 键", "9 键"),
            selectedIndex = if (nine) 1 else 0,
            onSelect = { onLayout(if (it == 1) LAYOUT_NINE else LAYOUT_QWERTY) },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            fill = true,
        )
        if (!nine) {
            Spacer(modifier = Modifier.height(14.dp))
            SmallTitle(text = "双拼")
            SegmentedPills(
                options = InputModeOptions.schemes,
                selectedIndex = schemeIndex,
                onSelect = onScheme,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                fill = true,
            )
        }
        Spacer(modifier = Modifier.height(18.dp))
        KeyboardSample(
            layout = layout,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .height(PREVIEW_HEIGHT),
        )
    }
}

/** 第三步：资源还没加载完时单独一页等它。 */
@Composable
private fun LoadingStep(warm: WarmupState, warmupOnly: Boolean = false, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        SettingsCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp)) {
                Text(
                    text = warm.failure ?: (warm.label.ifEmpty { "正在准备词库与引擎…" }),
                    fontSize = 15.sp,
                    color = if (warm.failure != null) {
                        MiuixTheme.colorScheme.error
                    } else {
                        MiuixTheme.colorScheme.onBackground
                    },
                )
                Spacer(modifier = Modifier.height(12.dp))
                ProgressBar(warm)
            }
        }
        // 更新后的预热页只在失败时给一句提示，正常加载不写说明文字
        if (warm.failure != null || !warmupOnly) {
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = if (warm.failure != null) {
                    "可以点下面的重试再来一次。"
                } else {
                    "第一次加载要铺开词库与模型，之后每次弹键盘都是秒开。"
                },
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onBackgroundVariant,
            )
        }
        if (warm.failure != null) {
            Spacer(modifier = Modifier.height(8.dp))
            TextButton(
                text = "重试",
                colors = ButtonDefaults.textButtonColorsPrimary(),
                onClick = { StartupWarmup.runner?.retry() },
            )
        }
    }
}

/** 底部的加载条：还没加载完就一直挂在按钮上面。 */
@Composable
private fun WarmupStrip(warm: WarmupState, onRetry: () -> Unit) {
    Column(modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp)) {
        Text(
            text = warm.failure ?: "正在加载输入法资源 · ${warm.label.ifEmpty { "准备中" }}",
            fontSize = 12.sp,
            color = if (warm.failure != null) {
                MiuixTheme.colorScheme.error
            } else {
                MiuixTheme.colorScheme.onBackgroundVariant
            },
        )
        Spacer(modifier = Modifier.height(6.dp))
        if (warm.failure != null) {
            TextButton(
                text = "重试",
                colors = ButtonDefaults.textButtonColorsPrimary(),
                onClick = onRetry,
            )
        } else {
            ProgressBar(warm)
        }
    }
}

@Composable
private fun ProgressBar(warm: WarmupState) {
    val progress = warm.progress
    val detail = when {
        progress != null -> "${(progress * 100).toInt()}%"
        warm.totalSteps > 0 -> "${warm.doneSteps}/${warm.totalSteps}"
        else -> ""
    }
    if (detail.isNotEmpty()) {
        Text(
            text = detail,
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
        )
        Spacer(modifier = Modifier.height(6.dp))
    }
    LinearProgressIndicator(progress = progress ?: 0f, modifier = Modifier.fillMaxWidth())
}

/** 底部按钮区：主按钮 + 跳过 + 加载条。 */
@Composable
private fun Footer(
    step: OnboardingStep,
    warm: WarmupState,
    canContinue: Boolean,
    onPrimary: () -> Unit,
    onRetry: () -> Unit,
    onSkip: () -> Unit,
) {
    val label = when (step) {
        OnboardingStep.ENABLE -> "下一步"
        OnboardingStep.LAYOUT -> "开始使用"
        OnboardingStep.LOADING -> "正在准备…"
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(
                WindowInsets.navigationBars.only(WindowInsetsSides.Bottom),
            )
            .padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 20.dp),
    ) {
        if (!warm.finished && step != OnboardingStep.LOADING) {
            WarmupStrip(warm = warm, onRetry = onRetry)
        }
        TextButton(
            text = label,
            enabled = step != OnboardingStep.LOADING && canContinue,
            colors = ButtonDefaults.textButtonColorsPrimary(),
            modifier = Modifier.fillMaxWidth(),
            onClick = onPrimary,
        )
        // 加载页只在出错时给出口，别把用户锁在这一页
        if (step != OnboardingStep.LOADING || warm.failure != null) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = if (step == OnboardingStep.LOADING) "先跳过，稍后再加载" else "跳过引导，直接进设置",
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onBackgroundVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onSkip)
                    .padding(vertical = 10.dp),
            )
        }
    }
}

/** 一行状态：左边名称，右边当前值。 */
@Composable
private fun StatusRow(name: String, value: String, ok: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = name, fontSize = 14.sp, color = MiuixTheme.colorScheme.onBackground)
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = value,
            fontSize = 14.sp,
            color = if (ok) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onBackgroundVariant,
        )
    }
}

/** 真键盘预览：按真实尺寸排版后整体缩到这一行宽。 */
@Composable
private fun KeyboardSample(layout: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val density = LocalDensity.current
    // 跟随系统时读 Compose 的配置状态，夜间模式切换才能让样例键面重建
    val dark = when (ZgSettings.themeMode(context)) {
        ZgSettings.THEME_DARK -> true
        ZgSettings.THEME_LIGHT -> false
        else -> isSystemInDarkTheme()
    }
    val nine = layout == LAYOUT_NINE
    val spec = remember(nine) {
        if (nine) {
            KeyboardLayouts.nineKey(chinese = true, showToolbar = false)
        } else {
            // 引导页的样例键面不要上滑标点，看起来太花
            KeyboardLayouts.qwerty(
                showToolbar = false,
                punctuation = emptyMap(),
                punctuationSwipe = QuickPunctuation.Swipe.OFF,
            )
        }
    }
    // 背景图不参与预览：用户可能设过一张，引导页还没必要显示
    val skin = remember(dark) { KeyboardLookSkins.skin(context, dark, backgroundImage = null) }
    val effect = remember { KeyboardEffectConfig() }
    val keyHeightDp = remember { ZgSettings.keyHeightDp(context) }
    val keyGapDp = remember { ZgSettings.keyGapDp(context) }
    val marks = remember(nine) {
        if (nine) QuickPunctuation.resolveNine(ZgSettings.ninePunctuation(context)) else emptyList()
    }
    val realWidthPx = remember(context) { context.resources.displayMetrics.widthPixels }
    AndroidView(
        factory = { KeyboardPreviewView(it) },
        modifier = modifier,
        update = { view ->
            view.bind(
                layout = spec,
                skin = skin,
                effectConfig = effect,
                realWidthPx = realWidthPx,
                keyHeightDp = keyHeightDp,
                stickerProvider = { null },
                punctMarks = marks,
                keyGapDp = keyGapDp,
            )
        },
    )
}

/** 订阅进程级预热进度；没装实现时当成已加载完。 */
@Composable
private fun rememberWarmup(): WarmupState {
    val runner = StartupWarmup.runner
    var state by remember(runner) { mutableStateOf(StartupWarmup.snapshot()) }
    DisposableEffect(runner) {
        if (runner == null) return@DisposableEffect onDispose { }
        runner.start()
        val off = runner.observe { state = it }
        onDispose { off() }
    }
    return state
}
