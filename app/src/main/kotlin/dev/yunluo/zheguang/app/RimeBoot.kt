// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.content.Context
import dev.yunluo.zheguang.core.GrammarModelId
import dev.yunluo.zheguang.core.GrammarModels
import dev.yunluo.zheguang.rimengine.ExternalGrammar
import dev.yunluo.zheguang.rimengine.RimeEngine
import dev.yunluo.zheguang.settings.GrammarModelCatalog
import dev.yunluo.zheguang.settings.LanguagePackDownloads
import dev.yunluo.zheguang.settings.ZgSettings
import dev.yunluo.zheguang.settings.ZgSettingsKeys

/**
 * 进程级建引擎入口。
 *
 * 引导页预热与输入法服务都从这里进，谁先到谁干活：后到的那个等到锁就只剩热路径。
 * 进度统一播给引导页的加载条，所以谁在部署都能看到阶段。
 */
internal object RimeBoot {

    /** 进程级引擎缓存里记的语法模型快照：模型 id 或文件本身变了都要重造并卸载旧 mmap。 */
    private data class GrammarKey(
        val id: GrammarModelId,
        val path: String,
        val length: Long,
        val modified: Long,
    )

    /** 进程级引擎缓存：引导预热建好的会话直接留给输入法服务复用。 */
    private val cacheLock = Any()
    private var cachedEngine: RimeEngine? = null
    private var cachedJapanese = false
    private var cachedCantonese = false
    private var cachedFuzzy: Set<String> = emptySet()
    private var cachedFullPinyinAbbrev = ZgSettings.DEFAULT_FULL_PINYIN_ABBREV
    private var cachedDoublePinyinAbbrev = ZgSettings.DEFAULT_DOUBLE_PINYIN_ABBREV
    private var cachedGrammar: GrammarKey? = null

    /** 只有预热先到时才跑样例。交给服务后，预热页不能再改主会话的方案、组字和学习开关。 */
    fun warmIfNeeded(context: Context, smoke: (RimeEngine) -> Unit): Boolean = synchronized(cacheLock) {
        if (cachedEngine?.isSessionAlive == true) return true
        val languages = ZgSettings.enabledLanguages(context).filter { LanguagePackDownloads.available(context, it) }
        val engine = create(
            context,
            japanese = ZgSettings.LANGUAGE_JAPANESE in languages,
            cantonese = ZgSettings.LANGUAGE_CANTONESE in languages,
        ) ?: return false
        try {
            smoke(engine)
        } finally {
            engine.reset()
            engine.setLearningEnabled(ZgSettings.learnUserInput(context))
        }
        true
    }

    /** [japanese] / [cantonese] 为真时顺带铺对应的可选方案包，默认只铺中文与英文。 */
    fun create(
        context: Context,
        japanese: Boolean,
        cantonese: Boolean = false,
        fuzzyIds: Set<String> = fuzzyIds(context),
        fullPinyinAbbrev: Boolean = ZgSettings.fullPinyinAbbrevEnabled(context),
        doublePinyinAbbrev: Boolean = ZgSettings.doublePinyinAbbrevEnabled(context),
    ): RimeEngine? = synchronized(cacheLock) {
        val (grammarKey, externalGrammar) = resolveGrammar(context)
        cachedEngine
            ?.takeIf {
                it.isSessionAlive &&
                    cachedJapanese == japanese &&
                    cachedCantonese == cantonese &&
                    cachedFuzzy == fuzzyIds &&
                    cachedFullPinyinAbbrev == fullPinyinAbbrev &&
                    cachedDoublePinyinAbbrev == doublePinyinAbbrev &&
                    cachedGrammar == grammarKey
            }
            ?.let { return it }
        val previous = cachedEngine
        val needRuntimeReset = previous?.hasExternalGrammar == true && cachedGrammar != grammarKey
        previous?.close()
        cachedEngine = null
        cachedGrammar = null
        if (needRuntimeReset) {
            RimeEngine.resetRuntime()
        }
        val engine = RimeEngine.createOrNull(
            context = context,
            japanese = japanese,
            cantonese = cantonese,
            fuzzyIds = fuzzyIds,
            grammar = externalGrammar,
            fullPinyinAbbrev = fullPinyinAbbrev,
            doublePinyinAbbrev = doublePinyinAbbrev,
        ) { progress ->
            RimeWarmup.onEngineProgress(progress)
        }
        if (engine != null) {
            cachedEngine = engine
            cachedJapanese = japanese
            cachedCantonese = cantonese
            cachedFuzzy = fuzzyIds
            cachedFullPinyinAbbrev = fullPinyinAbbrev
            cachedDoublePinyinAbbrev = doublePinyinAbbrev
            cachedGrammar = grammarKey
        }
        engine
    }

    /**
     * 丢掉一个进程级引擎；配置变化或服务要重造时用。
     *
     * [resetRuntime] 为真且旧引擎挂了外置大型语法模型时，调 `RimeEngine.resetRuntime()`
     * 彻底卸载 `OctagramComponent` 的 mmap 映射，确保立即释放虚拟内存与已删除文件的磁盘块。
     */
    fun discard(engine: RimeEngine?, resetRuntime: Boolean = false) {
        val hadExternal = engine?.hasExternalGrammar == true
        synchronized(cacheLock) {
            if (cachedEngine === engine) {
                cachedEngine = null
                cachedJapanese = false
                cachedCantonese = false
                cachedFuzzy = emptySet()
                cachedFullPinyinAbbrev = ZgSettings.DEFAULT_FULL_PINYIN_ABBREV
                cachedDoublePinyinAbbrev = ZgSettings.DEFAULT_DOUBLE_PINYIN_ABBREV
                cachedGrammar = null
            }
            engine?.close()
            if (resetRuntime && hadExternal) {
                RimeEngine.resetRuntime()
            }
        }
    }

    /** 当前设置对应的 rime 方案名；可选方案没铺下来时仍按拼音方案走。 */
    fun schema(context: Context): String = when {
        ZgSettings.inputLanguage(context) == ZgSettings.LANGUAGE_JAPANESE &&
            LanguagePackDownloads.available(context, ZgSettings.LANGUAGE_JAPANESE) &&
            ZgSettings.enabledLanguages(context).contains(ZgSettings.LANGUAGE_JAPANESE) -> "jaroomaji"
        ZgSettings.inputLanguage(context) == ZgSettings.LANGUAGE_CANTONESE &&
            LanguagePackDownloads.available(context, ZgSettings.LANGUAGE_CANTONESE) &&
            ZgSettings.enabledLanguages(context).contains(ZgSettings.LANGUAGE_CANTONESE) -> "zheguang_jyutping"
        ZgSettings.inputLayout(context) == ZgSettingsKeys.LAYOUT_NINE -> "zheguang_t9"
        ZgSettings.inputLayout(context) == ZgSettingsKeys.LAYOUT_STROKE -> "zheguang_stroke"
        ZgSettings.inputLayout(context) == ZgSettingsKeys.LAYOUT_CANGJIE -> "zheguang_cangjie"
        ZgSettings.inputLayout(context) == ZgSettingsKeys.LAYOUT_ZHUYIN -> "zheguang_zhuyin"
        ZgSettings.doublePinyin(context) == "xiaohe" -> "zheguang_flypy"
        ZgSettings.doublePinyin(context) == "ziranma" -> "zheguang_ziranma"
        ZgSettings.doublePinyin(context) == "microsoft" -> "zheguang_microsoft"
        else -> "zheguang_pinyin"
    }

    /** 要写进方案补丁的模糊音开关：总开关关着时为空。 */
    fun fuzzyIds(context: Context): Set<String> =
        if (ZgSettings.fuzzyPinyinEnabled(context)) ZgSettings.fuzzyPinyinRules(context) else emptySet()

    /** 要写进方案补丁的全拼/双拼简拼开关快照。 */
    fun abbrevConfig(context: Context): Pair<Boolean, Boolean> =
        ZgSettings.fullPinyinAbbrevEnabled(context) to ZgSettings.doublePinyinAbbrevEnabled(context)

    /** 用于判断语法模型设置或文件状态是否变化的轻量签名。 */
    fun grammarSignature(context: Context): String =
        "${ZgSettings.grammarModel(context)}:${ZgSettings.grammarModelRevision(context)}"

    /** 解析当前生效的外置语法模型；未选或文件不合法时安全回落内置模型。 */
    private fun resolveGrammar(context: Context): Pair<GrammarKey, ExternalGrammar?> {
        val selected = GrammarModelId.of(ZgSettings.grammarModel(context))
        val patch = GrammarModels.patchOf(selected)
        val file = if (patch != null) GrammarModelCatalog.installedFile(context, selected) else null
        if (patch == null || file == null) {
            return GrammarKey(GrammarModelId.BUILTIN, "", 0L, 0L) to null
        }
        val key = GrammarKey(selected, file.absolutePath, file.length(), file.lastModified())
        return key to ExternalGrammar(patch, file)
    }
}
