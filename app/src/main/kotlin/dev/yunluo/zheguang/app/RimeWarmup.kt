// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.content.Context
import dev.yunluo.zheguang.core.AssociationTable
import dev.yunluo.zheguang.core.ContinuationTable
import dev.yunluo.zheguang.core.HanVariant
import dev.yunluo.zheguang.core.PredictionFusion
import dev.yunluo.zheguang.core.StartupWarmup
import dev.yunluo.zheguang.core.WarmupRunner
import dev.yunluo.zheguang.core.WarmupState
import dev.yunluo.zheguang.engine.EnglishDictionary
import dev.yunluo.zheguang.engine.RareChars
import dev.yunluo.zheguang.rimengine.EngineProgress
import dev.yunluo.zheguang.rimengine.RimeEngine
import dev.yunluo.zheguang.settings.SettingsWarmup
import dev.yunluo.zheguang.settings.ZgSettings
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 输入法资源预热：引导页一出现就开始跑，把第一次弹出键盘要付的账提前付掉。
 *
 * 顺序是准备界面组件 → 铺配置 → librime 部署 → 建会话 → 按当前方案取一次候选 → 预热联想 → 英文词表。
 * 跑完把引擎留在 RimeBoot 的进程级缓存里，输入法服务随后直接复用。
 */
object RimeWarmup : WarmupRunner {

    /** 阶段名，下标就是这一步之前的已完成阶段数。 */
    private val STAGES = listOf("settings", "assets", "deploy", "session", "smoke", "predict", "english")

    private val listeners = CopyOnWriteArrayList<(WarmupState) -> Unit>()

    private val running = AtomicBoolean(false)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var state = WarmupState(totalSteps = STAGES.size)

    override val snapshot: WarmupState get() = state

    /** 装上实现并记下 application context；:app 的入口 Activity 调。 */
    fun install(context: Context) {
        appContext = context.applicationContext
        StartupWarmup.install(this)
        UserDictPhraseBuilder.install(context)
    }

    override fun start() {
        if (state.finished) return
        if (!running.compareAndSet(false, true)) return
        val context = appContext
        if (context == null) {
            running.set(false)
            return
        }
        Thread({ run(context) }, "zheguang-warmup").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    override fun retry() {
        if (running.get()) return
        state = WarmupState(totalSteps = STAGES.size)
        notifyListeners()
        start()
    }

    override fun observe(listener: (WarmupState) -> Unit): () -> Unit {
        listeners += listener
        listener(state)
        return { listeners.remove(listener) }
    }

    private fun run(context: Context) {
        var engine: RimeEngine? = null
        try {
            publish("准备界面组件", STAGES.indexOf("settings"))
            runCatching { SettingsWarmup.warm(context) }
            engine = RimeBoot.create(context, optionalJapanese(context), optionalCantonese(context))
            if (engine == null) {
                fail(RimeEngine.lastFailure ?: "输入引擎初始化失败")
                return
            }
            publish("预热候选", STAGES.indexOf("smoke"))
            val (schema, sample) = smokeTarget(context)
            engine.selectSchema(schema)
            engine.setEmojiEnabled(ZgSettings.emojiSpellEnabled(context))
            engine.setPredictionEnabled(ZgSettings.chinesePredictionEnabled(context))
            engine.setTraditionalEnabled(ZgSettings.traditionalEnabled(context))
            engine.setLearningEnabled(ZgSettings.learnUserInput(context))
            // 取一次候选，把词库表、简繁、联想与中英混输那几张表都逼进内存
            engine.candidates(sample)
            if (ZgSettings.mixedInputEnabled(context)) engine.candidates("hello")
            publish("预热联想", STAGES.indexOf("predict"))
            warmPrediction(engine, context, sample)
            // 生僻字表只在开关打开时用得上，先读好免得打第一个单音节时解一遍 gzip
            if (ZgSettings.rareCharsEnabled(context)) runCatching { RareChars.warm() }
            publish("准备英文词表", STAGES.indexOf("english"))
            runCatching { EnglishDictionary.shared }
            // 记下这个版本已经预热过：下次点图标不再跳预热页
            runCatching { ZgSettings.setLastWarmedVersion(context, BuildConfig.VERSION_CODE) }
            publish("就绪", STAGES.size, finished = true)
        } catch (error: Throwable) {
            fail("加载失败：${error.javaClass.simpleName}")
        } finally {
            // 引擎留在 RimeBoot 的进程级缓存里，输入法服务随后直接复用
            running.set(false)
        }
    }

    /**
     * 预热联想：两张联想底表读进内存，再真跑一遍「上屏 → 取联想 → 融合」。
     *
     * 不这么做的话，用户第一次上屏要在打字线程上解 gzip（实测 389ms）；
     * 冒烟那次提交临时关掉学习，别往用户词典里塞一个假词。
     */
    private fun warmPrediction(engine: RimeEngine, context: Context, sample: String) {
        // 连续表与静态表都是进程级资源，静态表是并行的常驻一路
        runCatching { ContinuationTable.warm() }
        runCatching { AssociationTable.warm() }
        // 繁简互转表：繁→简词库读写要用，简→繁只在开着繁体模式时读
        runCatching { HanVariant.warm() }
        if (ZgSettings.traditionalEnabled(context)) runCatching { HanVariant.warmTraditional() }
        val learning = ZgSettings.learnUserInput(context)
        runCatching {
            engine.setLearningEnabled(false)
            val first = engine.candidates(sample).firstOrNull()
            if (first != null) {
                engine.selectCandidate(first, sample)
                PredictionFusion.merge(
                    contexts = listOf(first),
                    rime = engine.predictions(),
                    personal = null,
                    wholeWord = first.length >= 2,
                )
                engine.reset()
            }
        }
        runCatching { engine.setLearningEnabled(learning) }
    }

    /** 谁来建引擎都会走这里，加载条按事件推进。 */
    internal fun onEngineProgress(progress: EngineProgress) {
        if (state.finished) return
        report(progress)
    }

    /** 拷贝是唯一有真实百分比的段，其余按阶段推进。 */
    private fun report(progress: EngineProgress) {
        if (progress.stage == RimeEngine.STAGE_ASSETS && progress.total > 0) {
            publish(
                label = "拷贝随包配置 ${progress.done}/${progress.total}",
                doneSteps = 0,
                subProgress = progress.done.toFloat() / progress.total,
            )
            return
        }
        val index = STAGES.indexOf(progress.stage)
        if (index >= 0) publish(labelOf(progress.stage), index)
    }

    /** 语言列表里有没有勾日语；日语方案的文件是按需铺的。 */
    private fun optionalJapanese(context: Context): Boolean =
        ZgSettings.enabledLanguages(context).contains(ZgSettings.LANGUAGE_JAPANESE)

    /** 语言列表里有没有勾粤语；粤拼方案的文件是按需铺的。 */
    private fun optionalCantonese(context: Context): Boolean =
        ZgSettings.enabledLanguages(context).contains(ZgSettings.LANGUAGE_CANTONESE)

    /** 冒烟用哪个方案、打什么：九键喂数字，粤拼喂一个粤语音节，其余喂一个音节。 */
    private fun smokeTarget(context: Context): Pair<String, String> {
        val schema = RimeBoot.schema(context)
        val sample = when (schema) {
            "zheguang_t9" -> "64"
            "zheguang_jyutping" -> "nei"
            else -> "ni"
        }
        return schema to sample
    }

    private fun labelOf(stage: String): String = when (stage) {
        RimeEngine.STAGE_ASSETS -> "拷贝随包配置"
        RimeEngine.STAGE_DEPLOY -> "部署词库"
        RimeEngine.STAGE_SESSION -> "建立输入会话"
        "settings" -> "准备界面组件"
        "smoke" -> "预热候选"
        "predict" -> "预热联想"
        "english" -> "准备英文词表"
        else -> "准备中"
    }

    private fun publish(
        label: String,
        doneSteps: Int,
        finished: Boolean = false,
        subProgress: Float? = null,
    ) {
        // 跑完之后输入法服务可能还会再建一次引擎，晚到的进度不许把「已完成」翻回去
        if (state.finished && !finished) return
        // 首次部署失败会整个重来一遍，进度只往前不往回跳
        val done = maxOf(doneSteps, state.doneSteps)
        state = state.copy(
            label = label,
            doneSteps = done,
            finished = finished,
            subProgress = subProgress,
        )
        ZgTrace.on("warmup") { "阶段 $done/${STAGES.size} $label${if (finished) " 完成" else ""}" }
        notifyListeners()
    }

    private fun fail(message: String) {
        state = state.copy(failure = message)
        notifyListeners()
    }

    private fun notifyListeners() {
        val snapshot = state
        listeners.forEach { listener -> runCatching { listener(snapshot) } }
    }
}
