// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import android.content.Context
import android.os.SystemClock
import android.util.Log
import dev.yunluo.zheguang.core.FuzzySchema
import dev.yunluo.zheguang.core.GrammarHeader
import dev.yunluo.zheguang.core.GrammarModels
import dev.yunluo.zheguang.core.GrammarPatch
import dev.yunluo.zheguang.core.RimeLanguagePack
import dev.yunluo.zheguang.core.StrokeKeys
import dev.yunluo.zheguang.core.Syllables
import dev.yunluo.zheguang.engine.Correction
import dev.yunluo.zheguang.engine.DoublePinyinScheme
import dev.yunluo.zheguang.engine.InputEngine
import dev.yunluo.zheguang.engine.PreeditText
import dev.yunluo.zheguang.engine.RawCandidateRecord
import dev.yunluo.zheguang.engine.UserWordCode
import dev.yunluo.zheguang.engine.SentenceLexicon
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean

/** 建引擎过程中的一个进度点；[total] 为 0 表示这一段没有细分进度。 */
data class EngineProgress(val stage: String, val done: Int = 0, val total: Int = 0)

/** 可选下载的外置语法模型：补丁参数与持久化 `.gram` 文件路径。 */
data class ExternalGrammar(val patch: GrammarPatch, val file: File)

/** 基于 librime 的输入引擎。 */
class RimeEngine private constructor(
    private val userDataDir: File,
    private val sharedDataDir: File,
    /** 这次铺了哪些可选方案包，部署完整性按它判。 */
    private val optionalPacks: List<RimeAssets.Pack> = emptyList(),
    /** 当前启用的外置语法模型名（如 `wanxiang-lts-zh-hans`），null 表示使用随包内置模型。 */
    private val externalGrammarLanguage: String? = null,
) : InputEngine, AutoCloseable {

    /** 方案信息。 */
    data class Schema(val id: String, val name: String)

    /**
     * 一次读取的候选：上屏文本，以及各自消耗的编码（拼写提示，九键数字串按它换算位数）。
     */
    private class CandidateList(
        val texts: List<String>,
        val spellings: List<String>,
        val correctedConsumed: IntArray = IntArray(texts.size) { -1 },
    ) {

        /** 词 → 下标：按词查拼写与拼写查词都走它，逐条 indexOf 在几百条候选上是平方级。 */
        val byText: Map<String, Int> by lazy {
            val map = HashMap<String, Int>(texts.size * 2)
            for (index in texts.indices) if (texts[index] !in map) map[texts[index]] = index
            map
        }
    }

    /** 通配符展开后合并出的一档候选，以及上屏时重放用的「词 → 真实编码」。 */
    private class WildcardRead(val read: CandidateList, val source: Map<String, String>)

    @Volatile
    private var session: Long = 0

    @Volatile
    private var closed: Boolean = false

    @Volatile
    private var lastRead: CandidateList = EMPTY_CANDIDATES

    /** 纠错变体结果的缓存，键里带上方案与三个开关状态；满了先丢最久没用的。 */
    private val probeCache = LinkedHashMap<String, CandidateList>(PROBE_CACHE_SIZE, 0.75f, true)

    /** 通配符那一组展开码的合并结果，键里同样带方案与开关状态；满了先丢最久没用的。 */
    private val wildcardCache = LinkedHashMap<String, WildcardRead>(WILDCARD_CACHE_SIZE, 0.75f, true)

    /** 供纠错变体查询使用的独立会话，与主组字互不影响。 */
    private var probeSession: Long = 0

    /** 探针会话里还留着上一次喂进去的编码。 */
    private var probeDirty = false

    /** 笔画通配符输入展开出来的「词 → 真正喂给 rime 的码」，上屏时按它重放。 */
    private var wildcardSource: Map<String, String> = emptyMap()

    /** 在后台一次读入，按键线程只查已完成的索引。 */
    @Volatile
    var sentenceLexicon: SentenceLexicon? = null
        private set

    @Volatile
    private var currentSchema: String = ""

    /** 短语表的文本、解析结果、方案与写入顺序都归这把锁管。 */
    private val tableLock = Any()

    /** 用户词典（userdb）与水位文件的读写串行锁；与主引擎锁分离，避免后台同步卡住按键取候选。 */
    private val userWordsLock = Any()

    /** 防止多个线程并发重复预读同一方案文件。 */
    private val prefetching = AtomicBoolean(false)

    /** 是否要 rime 出 emoji 候选。 */
    @Volatile
    private var emojiEnabled: Boolean = false

    /** 是否要 rime 出联想候选。 */
    @Volatile
    private var predictionEnabled: Boolean = false

    /** 是否要把候选转成繁体。 */
    @Volatile
    private var traditionalEnabled: Boolean = false

    /** 上屏时是否让 rime 把选中的词写进用户词典。 */
    private var learningEnabled: Boolean = true

    /** 运行时同步给 librime 的纠错配置属性（空 neighbors 表示关闭内核纠错）。 */
    @Volatile
    private var correctionNeighborsProp: String = ""
    @Volatile
    private var correctionFlagsProp: String = ""
    @Volatile
    private var correctionLeadProp: String = ""

    /** 最近一次取回的联想候选。 */
    @Volatile
    private var lastPredictions: List<String> = emptyList()

    /** 上一次上屏是否经过 rime 提交；没经过时 rime 的联想还锚在上一个词上。 */
    @Volatile
    private var lastCommitViaRime: Boolean = true

    /** 首次部署耗时，毫秒；未部署时为 0。 */
    var deployMillis: Long = 0
        private set

    init {
        check(RimeNative.nativeSetup(userDataDir.absolutePath, sharedDataDir.absolutePath)) {
            "rime setup failed"
        }
    }

    /**
     * 执行部署并创建会话，失败时返回 false。
     *
     * [onStage] 依次收到 `STAGE_DEPLOY` / `STAGE_SESSION`，预热页按它显示进度。
     */
    fun initialize(fullCheck: Boolean, onProgress: ((EngineProgress) -> Unit)? = null): Boolean {
        onProgress?.invoke(EngineProgress(STAGE_DEPLOY))
        val start = SystemClock.elapsedRealtime()
        // 部署产物齐全、这次也没有新配置时跳过部署
        val deployed = if (!fullCheck && RimeAssets.hasDeployment(userDataDir, sharedDataDir, optionalPacks)) {
            true
        } else {
            // 部署后核一遍产物，缺东西就整份重新部署
            var ok = RimeNative.nativeDeploy(fullCheck) &&
                RimeAssets.hasDeployment(userDataDir, sharedDataDir, optionalPacks)
            if (!ok && !fullCheck) {
                Log.w(TAG, "部署后仍有方案没产物，改全量部署")
                ok = RimeNative.nativeDeploy(true) &&
                    RimeAssets.hasDeployment(userDataDir, sharedDataDir, optionalPacks)
            }
            ok
        }
        deployMillis = SystemClock.elapsedRealtime() - start
        Log.i(TAG, "librime deploy full=$fullCheck ok=$deployed ${deployMillis}ms")
        if (!deployed) return false
        onProgress?.invoke(EngineProgress(STAGE_SESSION))
        session = RimeNative.nativeCreateSession()
        return session != 0L && schemaList().isNotEmpty()
    }

    /**
     * 在后台把当前方案的词库、语法模型与自定义短语表跑热。
     *
     * 走独立的探测会话，不碰用户的组字；translator 与词典按方案共享，主会话跟着受益。
     */
    fun warmUp() {
        if (session == 0L || currentSchema.isEmpty()) return
        prefetchSchema(currentSchema)
        probe("a")
    }

    /** 是否正在使用外置大型语法模型。 */
    val hasExternalGrammar: Boolean get() = externalGrammarLanguage != null

    /** 主会话当前是否存活；重载失败或关闭后为假，上层可据此触发自愈重建。 */
    val isSessionAlive: Boolean get() = !closed && session != 0L

    /**
     * 裁剪外置大型 `.gram` 的进程页表映射（MADV_DONTNEED），防止长时段打字后 PSS 持续膨胀被系统杀进程。
     *
     * 使用内置小模型时直接空返回；不拿引擎锁，可在后台线程随时调用。
     */
    fun trimGrammarMemory(evictCache: Boolean = false, minRssMb: Int = 0): Long {
        if (externalGrammarLanguage == null) return 0L
        return RimeNative.nativeTrimGrammarMemory(evictCache, minRssMb)
    }

    /** 预读当前方案要用的文件，返回请求读入的 KB。 */
    fun prefetchCurrentSchema(): Long = prefetchSchema(currentSchema)

    /**
     * 把某个方案的词库表、prism、语法/联想与用户词典数据读入内核页缓存。
     *
     * 只做页缓存预读，不把文件复制进应用堆，也不碰任何会话锁；返回读入的 KB。
     */
    private fun prefetchSchema(id: String): Long {
        val schema = id.ifEmpty { return 0L }
        if (!prefetching.compareAndSet(false, true)) return 0L
        try {
            val build = File(userDataDir, "build")
            val table = when (schema) {
                "zheguang_t9", "zheguang_zhuyin" -> "zheguang_pinyin_26.table.bin"
                "zheguang_pinyin", "zheguang_flypy", "zheguang_ziranma", "zheguang_microsoft" ->
                    "zheguang_pinyin_26.table.bin"
                // 笔画与仓颉各有一张单字码表
                "zheguang_stroke", "zheguang_cangjie" -> "$schema.table.bin"
                "jaroomaji" -> "jaroomaji.table.bin"
                // 粤拼有自己的词库表
                "zheguang_jyutping" -> "zheguang_jyutping.table.bin"
                else -> null
            }
            val files = ArrayList<File>(16)
            // 按首键命中顺序排列：先热 prism / 主码表 / 随包小语法模型（大型外置 .gram 严禁顺序预读，交给 mmap 按需缺页）
            files.add(File(build, "$schema.prism.bin"))
            table?.let { files.add(File(build, it)) }
            if (externalGrammarLanguage == null) {
                files.add(File(sharedDataDir, "zh-moqi.gram"))
            }
            // 当前方案的用户词典与组句共享用户词典（leveldb SSTable / log）
            val userDict = RimePhraseTable.USER_DICTS[schema]
            if (userDict != null) {
                addUserDbFiles(files, File(userDataDir, "$userDict.userdb"))
                addUserDbFiles(files, File(userDataDir, "${RimeUserWords.SCRIPT_USER_DICT}.userdb"))
            }
            // 自定义短语与中英混输表
            RimePhraseTable.fileName(schema)?.let { files.add(File(userDataDir, it)) }
            for (mixed in RimeMixedTable.filesFor(schema)) {
                files.add(File(userDataDir, mixed))
            }
            // OpenCC 滤镜（开启时首键就会读）
            if (emojiEnabled) {
                files.add(File(sharedDataDir, "opencc/emoji.txt"))
            }
            if (traditionalEnabled) {
                files.add(File(sharedDataDir, "opencc/STCharacters.ocd2"))
                files.add(File(sharedDataDir, "opencc/STPhrases.ocd2"))
            }
            // 联想模型（在 sharedDataDir；上屏后才用，放在最后）
            if (predictionEnabled) {
                files.add(File(sharedDataDir, "predict.db"))
            }
            val seen = HashSet<String>(files.size * 2)
            var requested = 0L
            for (file in files) {
                val path = file.absolutePath
                if (!seen.add(path) || !file.isFile) continue
                val kb = RimeNative.nativePrefetchFile(path)
                if (kb > 0) requested += kb
            }
            return requested
        } finally {
            prefetching.set(false)
        }
    }

    /** 收集 leveldb 目录里的表与日志文件（用于页缓存预读）。 */
    private fun addUserDbFiles(out: MutableList<File>, dir: File) {
        if (!dir.isDirectory) return
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (!child.isFile) continue
            val name = child.name
            if (name.endsWith(".ldb") || name.endsWith(".log") || name.startsWith("MANIFEST-")) {
                out.add(child)
            }
        }
    }

    /** 切换方案。 */
    @Synchronized
    fun selectSchema(id: String): Boolean {
        if (session == 0L) return false
        val startedAt = SystemClock.elapsedRealtime()
        val switched = RimeNative.nativeSelectSchema(session, id)
        if (switched) {
            lastRead = EMPTY_CANDIDATES
            lastPredictions = emptyList()
            currentSchema = id
            clearProbeCaches()
            // 选方案时 rime 已经把这份自定义短语表载入会话，记住盘上的签名，别在推送词库时白重建一次会话
            loadedPhraseSignature = RimePhraseTable.stampOf(userDataDir, id)
            // 会话换了，emoji、联想与简繁开关要重新推一次
            RimeNative.nativeSetOption(session, EMOJI_OPTION, emojiEnabled)
            RimeNative.nativeSetOption(session, PREDICTION_OPTION, predictionEnabled)
            applyTraditionalOption(session, traditionalEnabled)
            applyCorrectionProperties(session)
            // 外置大型语法模型刚完成 mmap 时立即声明随机访问，抑制内核 128–512KB 顺序预读放大
            if (externalGrammarLanguage != null) {
                RimeNative.nativeOptimizeGrammarMapping()
            }
        }
        Log.i(TAG, "select schema $id ok=$switched ${SystemClock.elapsedRealtime() - startedAt}ms")
        return switched
    }

    /** 这个方案的自定义短语表还没按当前词库生成到盘上：切方案先秒切，空闲时再补表。 */
    fun needsPhraseTableSync(id: String): Boolean {
        if (!RimePhraseTable.supports(id)) return false
        val stamp = phraseStamp ?: return false
        return !RimePhraseTable.upToDate(userDataDir, id, RimePhraseTable.signature(stamp))
    }

    /** 切换主会话方案，并按新方案重建纠错用的独立会话。 */
    fun switchSchema(id: String): Boolean {
        val current = synchronized(this) {
            when {
                closed -> 0
                session != 0L && id == currentSchema -> 1
                else -> 2
            }
        }
        if (current == 0) return false
        if (current == 1) return true
        // 预读会真实遍历整份词表，交给服务在切换成功后按时间间隔执行。
        // 不在这里现解词库写短语表、也不等 tableLock：盘上已有最新表时 selectSchema 直接载入，
        // 还没生成过时先切方案让用户立刻能打字，短语表交给空闲同步补齐
        return RimePhraseTable.withWriteLock {
            synchronized(this) {
                if (closed) {
                    false
                } else if (session != 0L && id == currentSchema) {
                    true
                } else {
                    if (session == 0L) {
                        session = RimeNative.nativeCreateSession()
                        if (session == 0L) {
                            Log.w(TAG, "switch schema $id: nativeCreateSession returned 0")
                            return@synchronized false
                        }
                    } else {
                        RimeNative.nativeClearComposition(session)
                    }
                    if (!selectSchema(id)) {
                        false
                    } else {
                        destroyProbeSession()
                        true
                    }
                }
            }
        }
    }

    /** 当前已部署的方案列表。 */
    @Synchronized
    fun schemaList(): List<Schema> =
        RimeNative.nativeSchemaList().orEmpty().mapNotNull { item ->
            val fields = item.split('\t', limit = 2)
            if (fields.isEmpty() || fields[0].isEmpty()) {
                null
            } else {
                Schema(fields[0], fields.getOrElse(1) { fields[0] })
            }
        }

    /** 设置一个 Rime 开关。 */
    @Synchronized
    fun setOption(name: String, value: Boolean) {
        if (session == 0L) return
        RimeNative.nativeSetOption(session, name, value)
        clearProbeCaches()
    }

    /**
     * 开关 emoji 候选（方案里的 `simplifier@emoji`）。
     *
     * 开关状态是跟着会话走的，切方案要重新推一次，所以记在字段里。
     */
    @Synchronized
    fun setEmojiEnabled(enabled: Boolean) {
        if (emojiEnabled == enabled && session != 0L) return
        emojiEnabled = enabled
        clearProbeCaches()
        if (session == 0L) return
        RimeNative.nativeSetOption(session, EMOJI_OPTION, enabled)
    }

    /**
     * 开关联想候选（方案里的 `prediction` 与 predictor 插件）。
     *
     * 和 emoji 一样跟着会话走，切方案、重建会话都要重新推。
     */
    @Synchronized
    fun setPredictionEnabled(enabled: Boolean) {
        if (predictionEnabled == enabled && session != 0L) return
        predictionEnabled = enabled
        clearProbeCaches()
        if (session == 0L) return
        RimeNative.nativeSetOption(session, PREDICTION_OPTION, enabled)
        if (!enabled) clearPredictionsLocked()
    }

    /**
     * 开关简繁转换。
     *
     * 状态跟着会话走，切方案、重建会话都要重新推。
     */
    @Synchronized
    fun setTraditionalEnabled(enabled: Boolean) {
        if (traditionalEnabled == enabled && session != 0L) return
        traditionalEnabled = enabled
        clearProbeCaches()
        if (session == 0L) return
        applyTraditionalOption(session, enabled)
        if (probeSession != 0L) {
            applyTraditionalOption(probeSession, enabled)
        }
    }

    /** 简繁选项按方案不同：粤拼用 `simplify`（打开即简体），其余方案用 `traditional`（打开即繁体）。 */
    private fun applyTraditionalOption(sessionId: Long, traditional: Boolean) {
        if (sessionId == 0L) return
        if (currentSchema == CANTONESE_SCHEMA_ID) {
            RimeNative.nativeSetOption(sessionId, SIMPLIFY_OPTION, !traditional)
        } else {
            RimeNative.nativeSetOption(sessionId, TRADITIONAL_OPTION, traditional)
        }
    }

    /** 同步内核智能纠错属性（零写文件、零重部署）；有变更时作废当前组字以按新配置重算。 */
    @Synchronized
    fun setCorrectionConfig(neighbors: String, flags: String, lead: String) {
        if (neighbors == correctionNeighborsProp &&
            flags == correctionFlagsProp &&
            lead == correctionLeadProp
        ) {
            return
        }
        correctionNeighborsProp = neighbors
        correctionFlagsProp = flags
        correctionLeadProp = lead
        clearProbeCaches()
        if (session == 0L) return
        applyCorrectionProperties(session)
        if (rimeInput().isNotEmpty()) {
            RimeNative.nativeClearComposition(session)
        }
    }

    private fun applyCorrectionProperties(sessionId: Long) {
        if (sessionId == 0L) return
        RimeNative.nativeSetProperty(sessionId, PROP_ZG_NEIGHBORS, correctionNeighborsProp)
        RimeNative.nativeSetProperty(sessionId, PROP_ZG_TYPO_FLAGS, correctionFlagsProp)
        RimeNative.nativeSetProperty(sessionId, PROP_ZG_TYPO_LEAD, correctionLeadProp)
    }

    /** 最近一次取回的候选里，如果是内核纠错产出的候选，返回它在原输入中吃掉的按键数，否则返回 -1。 */
    fun correctedConsumedKeys(word: String): Int {
        val read = lastRead
        val index = read.byText[word] ?: return -1
        return read.correctedConsumed.getOrElse(index) { -1 }
    }

    /** 最近一次取回的候选中所有由内核纠错产出的词。 */
    fun nativeCorrectedWords(): Set<String> {
        val read = lastRead
        if (read.texts.isEmpty()) return emptySet()
        return buildSet {
            for (index in read.texts.indices) {
                if (read.correctedConsumed[index] > 0) add(read.texts[index])
            }
        }
    }

    /** 取回候选及其原始证据记录（文本、拼写、原始下标与纠错消费键数），不改变现有 `candidates()` 行为。 */
    fun candidateRecords(input: String, limit: Int = BAR_CANDIDATE_LIMIT): List<RawCandidateRecord> {
        candidatesWithin(input, limit)
        return lastCandidateRecords()
    }

    /** 最近一次候选读取的原始证据记录列表。 */
    fun lastCandidateRecords(): List<RawCandidateRecord> {
        val read = lastRead
        if (read.texts.isEmpty()) return emptyList()
        return List(read.texts.size) { index ->
            RawCandidateRecord(
                text = read.texts[index],
                spelling = read.spellings.getOrElse(index) { "" },
                originalIndex = index,
                correctedConsumedKeys = read.correctedConsumed.getOrElse(index) { -1 },
            )
        }
    }

    /** 按候选文本 O(1) 查询最近一次读取的原始证据记录。 */
    fun lastCandidateRecordOf(word: String): RawCandidateRecord? {
        val read = lastRead
        val index = read.byText[word] ?: return null
        return RawCandidateRecord(
            text = word,
            spelling = read.spellings.getOrElse(index) { "" },
            originalIndex = index,
            correctedConsumedKeys = read.correctedConsumed.getOrElse(index) { -1 },
        )
    }

    /**
     * 开关 rime 的选词学习（`<dict>.userdb`）。
     *
     * 关掉后上屏只清组字，不经过 rime 的提交路径，用户词典不再追加新词。
     */
    @Synchronized
    fun setLearningEnabled(enabled: Boolean) {
        learningEnabled = enabled
    }

    /**
     * 上屏后由 predictor 在空组字里放的那一段预测候选；组字中返回空。
     */
    @Synchronized
    fun predictions(): List<String> {
        if (session == 0L || rimeInput().isNotEmpty()) return emptyList()
        // 上次上屏没经过 rime 提交，联想还锚在旧词上，与刚上屏的词无关
        if (!lastCommitViaRime) {
            lastPredictions = emptyList()
            return emptyList()
        }
        lastPredictions = readContext(session).texts
        return lastPredictions
    }

    /** 选中一条联想候选并提交，返回提交的文本。 */
    @Synchronized
    fun selectPrediction(word: String): String? {
        if (session == 0L) return null
        val index = lastPredictions.indexOfFirst { it == word }
        if (index < 0) return null
        if (!RimeNative.nativeSelectCandidate(session, index)) return null
        val committed = commitSelected()
        lastPredictions = emptyList()
        lastCommitViaRime = true
        return committed
    }

    /** 清掉会话里残留的预测段，候选栏收起联想时用。 */
    fun clearPredictions() = lockedQuickly("clearPredictions") { clearPredictionsLocked() }

    private fun clearPredictionsLocked() {
        lastPredictions = emptyList()
        if (session == 0L || rimeInput().isNotEmpty()) return
        RimeNative.nativeClearComposition(session)
    }

    /** 提交当前组字并取回上屏文本。 */
    @Synchronized
    fun commitComposition(): String? {
        if (session == 0L) return null
        // 组字为空时上下文里只剩联想段，提交它等于让用户凭空多打一个词
        if (rimeInput().isEmpty()) return null
        if (!RimeNative.nativeCommitComposition(session)) return null
        lastCommitViaRime = true
        return takeCommit()
    }

    /** 取走会话里攒着的上屏文本，没有时返回 null。 */
    private fun takeCommit(): String? = RimeNative.nativeGetCommit(session)

    /**
     * 选中后确保这次选择已经上屏，返回上屏文本。
     *
     * 方案里的 `express_editor` 打开了 `_auto_commit`，`select_candidate` 在组字填满时
     * 自己就提交了；这时再调 `commit_composition` 会把 predict 刚生成的联想段一起提交掉，
     * 等于替用户多上屏一个词。所以先看有没有上屏文本，没有才自己提交。
     */
    private fun commitSelected(): String? {
        // 上屏会写用户词典、改变后续候选顺序，变体缓存到这里作废
        clearProbeCaches()
        takeCommit()?.let { return it }
        if (!RimeNative.nativeCommitComposition(session)) return null
        return takeCommit()
    }

    override fun candidates(input: String): List<String> = candidatesWithin(input, BAR_CANDIDATE_LIMIT)

    /** 候选栏按档取候选，滑到末尾时把档位抬大再读一次。 */
    override fun candidates(input: String, limit: Int): List<String> = candidatesWithin(input, limit)

    /** 取全部候选，供候选面板使用（候选栏只要前面一部分）。 */
    fun candidatesAll(input: String): List<String> = candidatesWithin(input, 0)

    /**
     * 编码交给内核前的写法：日语方案的大小写有含义（大写是强制片假名），别压平。
     */
    private fun rimeInputText(input: String): String {
        val text = input.trim()
        return if (currentSchema == JAPANESE_SCHEMA_ID) text else text.lowercase()
    }

    private fun candidatesWithin(input: String, limit: Int): List<String> {
        val text = rimeInputText(input)
        if (text.isEmpty()) {
            reset()
            return emptyList()
        }
        if (closed || session == 0L) return emptyList()
        // 通配符 rime 不认，展开成具体编码分别取候选后再合并
        if (text.contains(StrokeKeys.WILDCARD)) return wildcardCandidates(text, limit).texts
        synchronized(this) {
            if (closed || session == 0L) return emptyList()
            wildcardSource = emptyMap()
            advanceInput(text)
            // 推进完再核一次：真的对不上就按整串重放，别把残缺的候选端上去
            val actual = rimeInput()
            val read = if (!sameInput(text, actual)) replay(text, limit) else readContext(session, limit)
            lastRead = read
            // 九键只有点选了读音才会送纯字母。单个已确认音节优先单音节候选，
            // 避免 xian 又拆回 xi'an。保留 lastRead 的原始顺序供选词和查拼写。
            if (currentSchema == "zheguang_t9" && text.first() in 'a'..'z' && text in Syllables.ALL) {
                val exact = ArrayList<String>()
                val others = ArrayList<String>()
                for (index in read.texts.indices) {
                    val word = read.texts[index]
                    val spelling = read.spellings[index].trim()
                    if (spelling == text || (spelling.isEmpty() && word.codePointCount(0, word.length) == 1)) {
                        exact.add(word)
                    } else {
                        others.add(word)
                    }
                }
                if (exact.isNotEmpty() && others.isNotEmpty()) return exact + others
            }
            return read.texts
        }
    }

    /**
     * 笔画通配符：把编码展开成若干个真实编码，各取一档候选后按名次轮流合并。
     *
     * 走独立的探针会话，不动主会话的组字；上屏时再按 [wildcardSource] 里的真实编码重放一次。
     * 同一组展开码只探一次，合并结果按方案与开关状态缓存到 [wildcardCache]。
     */
    private fun wildcardCandidates(input: String, limit: Int): CandidateList = synchronized(this) {
        val cacheKey = probeKey(input) + SEPARATOR_KEY + limit
        wildcardCache[cacheKey]?.let { cached ->
            wildcardSource = cached.source
            lastRead = cached.read
            return cached.read
        }
        val codes = StrokeKeys.expandWildcards(input, WILDCARD_VARIANTS)
        if (codes.isEmpty()) {
            lastRead = EMPTY_CANDIDATES
            return EMPTY_CANDIDATES
        }
        // 面板要全部候选时（limit = 0）每个展开码也取全量，别固顶在候选栏那一档
        val perCode = codes.map { probeList(it, if (limit > 0) limit else 0) }
        val source = LinkedHashMap<String, String>()
        for ((index, code) in codes.withIndex()) {
            for (word in perCode[index].texts) source.putIfAbsent(word, code)
        }
        val merged = ArrayList<String>(source.size)
        val seen = HashSet<String>(source.size)
        val window = if (limit > 0) limit else Int.MAX_VALUE
        var rank = 0
        while (merged.size < window) {
            var added = false
            for (read in perCode) {
                val word = read.texts.getOrNull(rank) ?: continue
                if (!seen.add(word)) continue
                merged += word
                added = true
                if (merged.size >= window) break
            }
            if (!added && perCode.all { rank >= it.texts.size }) break
            rank++
            if (rank > WILDCARD_VARIANTS * 40) break
        }
        wildcardSource = source
        val read = CandidateList(merged, List(merged.size) { "" })
        rememberWildcard(cacheKey, WildcardRead(read, source))
        lastRead = read
        read
    }

    /** 结束组字：清掉会话里的组字，下一次取候选一定从头重放。 */
    fun endComposition() = lockedQuickly("endComposition") {
        if (session == 0L) return@lockedQuickly
        RimeNative.nativeClearComposition(session)
        lastRead = EMPTY_CANDIDATES
        wildcardSource = emptyMap()
        clearProbeCaches()
    }

    /**
     * 主线程随手会调的清状态入口统一走这里。
     *
     * 等锁超过 [SLOW_LOCK_MS] 记一条日志：说明又有耗时的活在持锁路径上跑，按键会跟着卡。
     */
    private inline fun <T> lockedQuickly(name: String, block: () -> T): T {
        val startedAt = SystemClock.elapsedRealtime()
        return synchronized(this) {
            val waited = SystemClock.elapsedRealtime() - startedAt
            if (waited >= SLOW_LOCK_MS) Log.w(TAG, "$name 等了引擎锁 ${waited}ms")
            block()
        }
    }

    /** 清空组字后按整串重放一遍，返回重放后的候选。 */
    private fun replay(text: String, limit: Int): CandidateList {
        RimeNative.nativeClearComposition(session)
        RimeNative.nativeProcessKeys(session, keyCodes(text, 0), 0)
        val read = readContext(session, limit)
        lastRead = read
        return read
    }

    /** rime 会话里当前的输入串；没有会话时是空串。 */
    private fun rimeInput(): String = RimeNative.nativeGetInput(session).orEmpty()

    /** rime 记的输入串是否已经等于要喂的串：只放过末尾那个刚按、rime 还没收下的分词键。 */
    private fun sameInput(text: String, actual: String): Boolean =
        text == actual || text == actual + SYLLABLE_SEPARATOR

    /** 把组字推进到 [text]：以 rime 自己的输入为准，能续写只发新增的键。 */
    private fun advanceInput(text: String) {
        val previous = rimeInput()
        if (sameInput(text, previous)) return
        when {
            text.startsWith(previous) ->
                RimeNative.nativeProcessKeys(session, keyCodes(text, previous.length), 0)
            // 只删掉了最后一个字符时发退格，不用清空重喂整串
            previous.length == text.length + 1 && previous.startsWith(text) ->
                RimeNative.nativeProcessKey(session, KEY_BACKSPACE, 0)
            else -> {
                RimeNative.nativeClearComposition(session)
                RimeNative.nativeProcessKeys(session, keyCodes(text, 0), 0)
            }
        }
    }

    /** 清空组字后重新喂整串编码，返回重建后的候选。 */
    fun setInput(input: String): List<String> {
        val text = input.trim().lowercase()
        synchronized(this) {
            if (session == 0L) return emptyList()
            RimeNative.nativeClearComposition(session)
            if (text.isEmpty()) return emptyList()
            val read = replay(text, 0)
            lastRead = read
            return read.texts
        }
    }

    /** 最近一次取回的候选里，某个候选消耗的编码；取不到时返回空串。 */
    fun spellingOf(word: String): String {
        val read = lastRead
        val index = read.byText[word] ?: return ""
        return read.spellings[index]
    }

    /** 读取会话的候选；[limit] 为 0 取全量，正数取前几条。 */
    private fun readContext(sessionId: Long, limit: Int = 0): CandidateList {
        val raw = RimeNative.nativeGetContext(sessionId, limit)
        if (raw.isNullOrEmpty()) return EMPTY_CANDIDATES
        val texts = ArrayList<String>(raw.size)
        val spellings = ArrayList<String>(raw.size)
        val consumedKeys = IntArray(raw.size)
        for (item in raw) {
            if (item.isEmpty()) continue
            val separator = item.indexOf(SPELLING_SEPARATOR)
            val text: String
            val rawComment: String
            when {
                separator < 0 -> {
                    text = item
                    rawComment = ""
                }
                separator == item.length - 1 -> {
                    text = item.substring(0, separator)
                    rawComment = ""
                }
                else -> {
                    text = item.substring(0, separator)
                    rawComment = item.substring(separator + 1)
                }
            }
            val corrMark = rawComment.indexOf(CORRECTION_SEPARATOR)
            val spelling: String
            val consumed: Int
            if (corrMark < 0) {
                spelling = rawComment
                consumed = -1
            } else {
                spelling = rawComment.substring(0, corrMark)
                consumed = rawComment.substring(corrMark + 1).toIntOrNull() ?: -1
            }
            texts.add(text)
            spellings.add(spelling)
            consumedKeys[texts.lastIndex] = consumed
        }
        return CandidateList(texts, spellings, consumedKeys)
    }

    override fun reset() = lockedQuickly("reset") {
        if (session != 0L) {
            RimeNative.nativeClearComposition(session)
        }
        lastPredictions = emptyList()
        wildcardSource = emptyMap()
        wildcardCache.clear()
        // 组字被清掉说明这次没有经过 rime 提交，联想不能用上一个词当锚点
        lastCommitViaRime = false
    }

    /** 服务层把文字直接交给编辑器、没经过 rime 提交时调用。 */
    fun invalidatePredictions() {
        lastCommitViaRime = false
        lastPredictions = emptyList()
    }

    /**
     * 换输入框、发送消息或标点断句后清空主会话的上屏历史。
     */
    fun clearContextHistory() = lockedQuickly("clearContextHistory") {
        if (session == 0L) return@lockedQuickly
        RimeNative.nativeClearComposition(session)
        // librime 的 CommitHistory::Push 收到无修饰 XK_Return 时会清空 commit_history；
        // 组字为空时所有 processor 均不拦截，随后再清一次组字确保不留预测段。
        RimeNative.nativeProcessKey(session, KEY_RETURN, 0)
        RimeNative.nativeClearComposition(session)
        lastPredictions = emptyList()
        lastCommitViaRime = false
    }

    /** 用独立会话查询任意编码，主会话的组字与选词状态不受影响。 */
    override fun probe(input: String): List<String> = probeList(input).texts

    /** 用独立会话取某个编码的全部候选，供单字模式这类要一整屏的地方用。 */
    fun probeAll(input: String): List<String> = probeList(input, 0).texts

    /** 用独立会话取某个编码的全部候选及其拼写提示，供单字模式按实际读音匹配学习词频。 */
    fun probeAllWithSpellings(input: String): List<Pair<String, String>> {
        val list = probeList(input, 0)
        return list.texts.indices.map { index -> list.texts[index] to list.spellings[index] }
    }

    /** 某个编码的探测候选里，[word] 的拼写提示；取不到时返回空串。 */
    fun probeSpellingOf(input: String, word: String): String {
        val list = probeList(input)
        val index = list.texts.indexOf(word)
        return if (index < 0) "" else list.spellings[index]
    }

    private fun probeList(input: String, limit: Int = PROBE_CANDIDATE_LIMIT): CandidateList {
        val text = input.trim().lowercase()
        if (text.isEmpty() || session == 0L) return EMPTY_CANDIDATES
        synchronized(this) {
            val key = probeKey(text) + SEPARATOR_KEY + limit
            probeCache[key]?.let { return it }
            if (probeSession == 0L) {
                probeSession = RimeNative.nativeCreateSession()
                probeDirty = false
                if (probeSession != 0L && currentSchema.isNotEmpty()) {
                    RimeNative.nativeSelectSchema(probeSession, currentSchema)
                    applyTraditionalOption(probeSession, traditionalEnabled)
                }
            }
            if (probeSession == 0L) return EMPTY_CANDIDATES
            // 上一次探完已经把组字清干净，没有残留编码时不用再清一遍
            if (probeDirty) {
                RimeNative.nativeClearComposition(probeSession)
                probeDirty = false
            }
            RimeNative.nativeProcessKeys(probeSession, keyCodes(text, 0), 0)
            probeDirty = true
            val result = readContext(probeSession, limit)
            RimeNative.nativeClearComposition(probeSession)
            probeDirty = false
            rememberProbe(key, result)
            return result
        }
    }

    /** [word] 是不是现成的词：单字、随包词库里的词；词表还没读好、繁体输出或粤拼时为 null。 */
    fun isDictionaryWord(word: String): Boolean? {
        if (word.length <= 1) return true
        // 词表是普通话音表，繁体模式与粤拼下都对不上
        if (traditionalEnabled || currentSchema == CANTONESE_SCHEMA_ID) return null
        sentenceLexicon?.let { return word in it.words }
        loadDictionaryWords()
        return null
    }

    /** [code] 这个读音（无分隔）在词库里的最高词频，没读好或没有这个读音时是 0。 */
    fun codeWeight(code: String): Int {
        sentenceLexicon?.let { return it.codeWeights.weightOf(code) }
        loadDictionaryWords()
        return 0
    }

    /** 后台预热随包词表与读音词频表，可在引擎就绪后错峰调用。 */
    fun warmDictionaryWords() {
        if (sentenceLexicon != null) return
        loadDictionaryWords()
    }

    /** 在后台 IO 线程确保词表已就绪（复用进程级缓存，严禁在主线程调用）。 */
    fun ensureSentenceLexicon(): SentenceLexicon? {
        sentenceLexicon?.let { return it }
        val file = File(sharedDataDir, DICTIONARY_FILE)
        if (!file.isFile) return null
        val key = DictionaryKey.of(file)
        synchronized(DICTIONARY_LOCK) {
            DICTIONARY_CACHE[key]?.let {
                sentenceLexicon = it
                return it
            }
        }
        return runCatching {
            val lexicon = file.bufferedReader().useLines { SentenceLexicon.read(it) }
            synchronized(DICTIONARY_LOCK) {
                DICTIONARY_CACHE.clear()
                DICTIONARY_CACHE[key] = lexicon
            }
            sentenceLexicon = lexicon
            lexicon
        }.getOrNull()
    }

    /** 首次判词时在后台读随包词库；进程内同一份文件只单趟解析一次。 */
    private fun loadDictionaryWords() {
        val file = File(sharedDataDir, DICTIONARY_FILE)
        val key = DictionaryKey.of(file)
        synchronized(DICTIONARY_LOCK) {
            DICTIONARY_CACHE[key]?.let {
                sentenceLexicon = it
                return
            }
            if (dictionaryLoading) return
            dictionaryLoading = true
        }
        Thread({
            // 读词表是纯后台活，别和主线程抢核
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            val started = SystemClock.elapsedRealtime()
            try {
                val lexicon = file.bufferedReader().useLines { SentenceLexicon.read(it) }
                synchronized(DICTIONARY_LOCK) {
                    DICTIONARY_CACHE.clear()
                    DICTIONARY_CACHE[key] = lexicon
                }
                sentenceLexicon = lexicon
                Log.i(TAG, "dictionary words ${lexicon.words.size} in ${SystemClock.elapsedRealtime() - started}ms")
            } catch (error: Exception) {
                // 读失败不缓存，下次判词再试
                Log.w(TAG, "读词表失败：$file", error)
            } finally {
                synchronized(DICTIONARY_LOCK) { dictionaryLoading = false }
            }
        }, "zg-dictionary-words").start()
    }

    /** 记一条变体结果，超出容量先淘汰最久没用过的。 */
    private fun rememberProbe(key: String, value: CandidateList) {
        if (probeCache.size >= PROBE_CACHE_SIZE && !probeCache.containsKey(key)) {
            val oldest = probeCache.keys.firstOrNull()
            if (oldest != null) probeCache.remove(oldest)
        }
        probeCache[key] = value
    }

    /** 记一条通配符合并结果，超出容量先淘汰最久没用过的。 */
    private fun rememberWildcard(key: String, value: WildcardRead) {
        if (wildcardCache.size >= WILDCARD_CACHE_SIZE && !wildcardCache.containsKey(key)) {
            val oldest = wildcardCache.keys.firstOrNull()
            if (oldest != null) wildcardCache.remove(oldest)
        }
        wildcardCache[key] = value
    }

    /** 探针与通配符两份取候选的缓存一起作废。 */
    private fun clearProbeCaches() {
        probeCache.clear()
        wildcardCache.clear()
    }

    /** 变体缓存的键：方案、三个开关位与变体串。 */
    private fun probeKey(input: String): String = buildString(input.length + 8) {
        append(currentSchema)
        append(if (emojiEnabled) '1' else '0')
        append(if (predictionEnabled) '1' else '0')
        append(if (traditionalEnabled) '1' else '0')
        append(SEPARATOR_KEY)
        append(input)
    }

    override fun selectCandidate(word: String, input: String) {
        synchronized(this) {
            if (session == 0L) return
            // 关闭学习时只清组字：rime 在提交时会把这个词写进用户词典
            if (!learningEnabled) {
                RimeNative.nativeClearComposition(session)
                takeCommit()
                lastRead = EMPTY_CANDIDATES
                lastCommitViaRime = false
                return
            }
            // 通配符输入的候选来自展开后的编码，上屏前先按那个真码把组字重放出来
            wildcardSource[word]?.let { code ->
                RimeNative.nativeClearComposition(session)
                replay(code, 0)
            }
            var index = lastRead.byText[word] ?: -1
            // 候选面板可能拿着比上次读取更长的列表，找不到才回会话里现取
            if (index < 0) index = readContext(session).texts.indexOf(word)
            if (index < 0) {
                // 纠错变体给的词不在 rime 的候选里，清掉组字，别让残留状态挡住下一次联想
                RimeNative.nativeClearComposition(session)
                takeCommit()
                lastRead = EMPTY_CANDIDATES
                lastCommitViaRime = false
                return
            }
            // express_editor 的 _auto_commit 会让 select_candidate 自己就提交了，
            // 返回值不代表有没有上屏（粤拼方案就返回 false），以上屏文本为准
            RimeNative.nativeSelectCandidate(session, index)
            val committed = commitSelected()
            lastRead = EMPTY_CANDIDATES
            lastCommitViaRime = committed != null
        }
    }

    /**
     * 从 rime 的用户词典里删掉 [word]：按 [codes] 逐个重放编码，找到候选后交给 librime 记删除标记。
     *
     * 只对用户词典里有的词有效，词典本身的词删不掉；返回是否至少删掉一次。
     */
    @Synchronized
    fun deleteCandidate(word: String, codes: List<String>): Boolean {
        if (session == 0L || word.isEmpty()) return false
        var deleted = false
        try {
            for (code in codes) {
                val text = code.trim().lowercase()
                if (text.isEmpty()) continue
                val read = if (!sameInput(text, rimeInput())) replay(text, 0) else readContext(session)
                val index = read.texts.indexOf(word)
                if (index < 0) continue
                if (RimeNative.nativeDeleteCandidate(session, index)) deleted = true
                lastRead = EMPTY_CANDIDATES
            }
        } finally {
            // 每删一次 rime 都会重塑未确认的组字；收口清干净，别让下一次取候选读到残局
            endComposition()
        }
        return deleted
    }

    /**
     * 分几段选完一串编码后，在 rime 里按同样的分段重放一遍并提交，让 rime 造词。
     *
     * 部分选字是服务层自己做的（删掉已消耗的键再重喂剩余编码），rime 每次只看到最后一段，
     * 用户词典里只会记下单字，下次整串输入还是原来的候选。这里把整串编码重新喂进去，
     * 依次 `select_candidate` 每一段（rime 自己的部分选字：选中后 `Forward` 到剩余编码），
     * 最后一段选完由 `express_editor` 自动提交，`Memory::OnCommit` 会把各段合成一个新词
     * 写进 `<dict>.userdb`，下次输入同样的编码立刻能出这个词。
     *
     * [pieces] 是按顺序的「上屏文本 to 这段消耗的编码」。任何一段在候选里找不到就放弃，
     * 返回 false，组字清空，不会误提交。
     */
    @Synchronized
    fun commitPieces(pieces: List<Pair<String, String>>): Boolean {
        // 重放的唯一目的就是让 rime 造词，关掉学习时没必要走一遍
        if (!learningEnabled) return false
        if (session == 0L || pieces.isEmpty()) return false
        val full = pieces.joinToString("") { it.second }.trim().lowercase()
        if (full.isEmpty()) return false
        RimeNative.nativeClearComposition(session)
        takeCommit()
        RimeNative.nativeProcessKeys(session, keyCodes(full, 0), 0)
        lastRead = EMPTY_CANDIDATES
        var committed = false
        for ((index, piece) in pieces.withIndex()) {
            val texts = readContext(session).texts
            val at = texts.indexOf(piece.first)
            if (at < 0 || !RimeNative.nativeSelectCandidate(session, at)) {
                Log.i(TAG, "造词重放失败：第 $index 段 '${piece.first}' 不在候选里 ${texts.take(8)}")
                break
            }
            if (index == pieces.lastIndex) {
                // 最后一段正好吃完编码时 express_editor 会自己提交；没提交说明分段对不上，放弃
                committed = takeCommit() != null
            }
        }
        if (!committed) RimeNative.nativeClearComposition(session)
        clearProbeCaches()
        lastRead = EMPTY_CANDIDATES
        lastCommitViaRime = committed
        return committed
    }

    /**
     * 先打开当前方案的用户词典（userdb）；1 可写、0 只读、负数不可用。
     *
     * 打不开时服务要回落到静态短语表，所以每次同步前先问一句。
     */
    @Synchronized
    fun prepareUserWords(): Int {
        if (session == 0L) return -1
        val dict = RimePhraseTable.USER_DICTS[currentSchema] ?: return -1
        return RimeNative.nativePrepareUserWords(dict)
    }

    /**
     * 把手动词与学习词同步进当前方案的用户词典，不重建表也不重建会话。
     *
     * 只写次数变了的码；返回写入条数，0 表示没变化，-1 表示通道坏了要回落静态短语表，
     * -2 表示当前方案没有这条通道（日语、会话没建好），[USER_WORDS_YIELDED] 表示因用户恢复输入主动让出。
     *
     * 文件扫描与 leveldb 读写只持 [userWordsLock]，绝不长时间占用引擎主锁，避免后台同步挡住按键取候选。
     */
    fun syncUserWords(
        entries: List<RimePhraseTable.Entry>,
        refresh: Boolean = false,
        shouldYield: () -> Boolean = { false },
        scriptEntries: List<RimePhraseTable.Entry> = entries,
    ): Int {
        val schema = synchronized(this) {
            if (session == 0L) "" else currentSchema
        }
        if (schema.isEmpty()) return RimeUserWords.NOT_APPLICABLE
        val startedAt = SystemClock.elapsedRealtime()
        val written = synchronized(userWordsLock) {
            RimeUserWords.sync(userDataDir, schema, entries, refresh, shouldYield, scriptEntries)
        }
        if (written == RimeUserWords.YIELDED) {
            synchronized(this) { clearProbeCaches() }
            return written
        }
        if (written < 0) return written
        if (written > 0) {
            Log.i(TAG, "user words $schema $written 条 ${SystemClock.elapsedRealtime() - startedAt}ms")
            synchronized(this) {
                clearProbeCaches()
                // 仅在主会话没有正在组字时清理状态，避免后台同步打断用户输入
                if (session != 0L && rimeInput().isEmpty()) {
                    RimeNative.nativeClearComposition(session)
                    lastRead = EMPTY_CANDIDATES
                    wildcardSource = emptyMap()
                }
            }
        }
        return written
    }

    /** 即时补写一条刚学到的用户词进当前方案 userdb（当 [pinToTop] 为真时）与组句用户词典。 */
    fun upsertUserWord(
        entry: RimePhraseTable.Entry,
        pinToTop: Boolean = true,
        compose: Boolean = true,
    ): Int {
        val schema = synchronized(this) {
            if (session == 0L) "" else currentSchema
        }
        if (schema.isEmpty()) return RimeUserWords.NOT_APPLICABLE
        val written = synchronized(userWordsLock) {
            RimeUserWords.upsert(userDataDir, schema, entry, pinToTop, compose)
        }
        if (written > 0) {
            synchronized(this) { clearProbeCaches() }
        }
        return written
    }

    /** 从当前方案的用户词典里删掉一条词：写删除标记，不用重建表。 */
    fun deleteUserWord(code: String, word: String): Boolean {
        val schema = synchronized(this) {
            if (session == 0L) "" else currentSchema
        }
        if (schema.isEmpty()) return false
        val removed = synchronized(userWordsLock) {
            RimeUserWords.delete(userDataDir, schema, code.trim(), word.trim())
        }
        if (removed) {
            endComposition()
        }
        return removed
    }

    /**
     * 从当前方案的用户词典里删掉这条词的全部编码；返回写了几个删除标记。
     *
     * 码按 [RimePhraseTable.rows] 生成，和写入时同一份码型。
     */
    fun deleteUserWords(word: String, entries: List<RimePhraseTable.Entry>): Int {
        val schema = synchronized(this) {
            if (session == 0L || word.isEmpty()) "" else currentSchema
        }
        if (schema.isEmpty()) return 0
        val removed = synchronized(userWordsLock) {
            RimeUserWords.deleteEntries(userDataDir, schema, word, entries)
        }
        if (removed > 0) {
            endComposition()
        }
        return removed
    }

    /**
     * 流式写入当前方案的自定义短语表并重建会话；内容未变化时返回 false。
     *
     * 只生成当前方案那一份：四份一起生成要多花几倍时间，而会话只会加载当前方案的。
     * [stamp] 是词库给的静态层指纹，[produce] 只在真要重写表时才被调用，写完即释放、不在引擎里常驻词条副本。
     */
    fun setCustomPhrasesStreaming(
        stamp: String,
        produce: (emit: (word: String, pinyin: String, count: Int) -> Unit) -> Unit,
    ): Boolean = synchronized(tableLock) {
        val schema = currentSchema
        // 日语这类没有短语表的方案：连词库文件都不要扫
        if (!RimePhraseTable.supports(schema)) return@synchronized false
        val signature = RimePhraseTable.signature(stamp)
        // 同一份词库、盘上表和会话里都是这一份时才跳过
        if (stamp == phraseStamp && schema == phraseSchema && loadedPhraseSignature == signature &&
            RimePhraseTable.upToDate(userDataDir, schema, signature)
        ) {
            return@synchronized false
        }
        if (stamp != phraseStamp) {
            phraseStamp = stamp
            phraseSchema = null
        }
        // 生成与写临时文件都放在 writeLock 之外，避免切方案时被大词库生成写盘挡住；重载会话再锁住文件
        val wrote = writePhraseTable(schema, signature, produce)
        RimePhraseTable.withWriteLock {
            synchronized(this) {
                if (currentSchema != schema) {
                    false
                } else if (!wrote && loadedPhraseSignature == signature) {
                    // 表可能是别处（词库页导入后在后台建好的）写的，会话里的还是旧的，要重新载入
                    false
                } else if (closed || session == 0L) {
                    false
                } else {
                    val reloaded = reloadSessionsLocked()
                    if (reloaded) {
                        loadedPhraseSignature = RimePhraseTable.stampOf(userDataDir, schema) ?: signature
                    }
                    reloaded
                }
            }
        }
    }

    /**
     * 写入当前方案的自定义短语表并重建会话；内容未变化时返回 false。
     *
     * [stamp] 是词库给的静态层指纹，[source] 只在真要重写表时才拿来出文本。
     */
    fun setCustomPhrases(stamp: String, source: () -> String): Boolean =
        setCustomPhrasesStreaming(stamp) { emit ->
            RimePhraseTable.forEachLine(source(), emit)
        }

    /** 按词库文本写入自定义短语表，给还在传文本的调用点用。 */
    fun setCustomPhrases(text: String): Boolean =
        setCustomPhrases(RimePhraseTable.textStamp(text)) { text }

    /** 流式生成并写入某个方案的自定义短语表；内容没变时返回 false。 */
    private fun writePhraseTable(
        schema: String,
        signature: String,
        produce: (emit: (word: String, pinyin: String, count: Int) -> Unit) -> Unit,
    ): Boolean {
        if (!RimePhraseTable.supports(schema)) return false
        // 盘上这份表已经是最新：既不扫词库也不重写，冷启动这两秒就省了
        if (RimePhraseTable.upToDate(userDataDir, schema, signature)) {
            phraseSchema = schema
            return false
        }
        val startedAt = SystemClock.elapsedRealtime()
        val wrote = RimePhraseTable.writeStreaming(userDataDir, schema, signature, produce)
        phraseSchema = schema
        Log.i(TAG, "phrase table $schema ${if (wrote) "写入" else "无变化"} ${SystemClock.elapsedRealtime() - startedAt}ms")
        return wrote
    }

    /** 这个会话里已经载入过的短语表签名；盘上那份不一样就得重新载入。 */
    @Volatile
    private var loadedPhraseSignature: String? = null

    /** 最近一次推过来的静态层指纹，切方案后按它判断要不要补表。 */
    @Volatile
    private var phraseStamp: String? = null

    /** 已经按 [phraseStamp] 生成过表的方案。 */
    private var phraseSchema: String? = null

    /** 重建主会话，让自定义短语重新载入。 */
    @Synchronized
    fun reloadSessions(): Boolean = reloadSessionsLocked()

    private fun reloadSessionsLocked(): Boolean {
        if (closed) return false
        destroyProbeSession()
        if (session != 0L) {
            RimeNative.nativeDestroySession(session)
            session = 0
        }
        val created = RimeNative.nativeCreateSession()
        lastRead = EMPTY_CANDIDATES
        lastPredictions = emptyList()
        clearProbeCaches()
        if (created == 0L) {
            Log.w(TAG, "reloadSessions: nativeCreateSession returned 0")
            return false
        }
        if (currentSchema.isNotEmpty()) {
            if (!RimeNative.nativeSelectSchema(created, currentSchema)) {
                Log.w(TAG, "reloadSessions: nativeSelectSchema($currentSchema) failed")
                RimeNative.nativeDestroySession(created)
                return false
            }
            // 新会话的开关与纠错属性回到方案里的默认值，把当前设置再推一次
            RimeNative.nativeSetOption(created, EMOJI_OPTION, emojiEnabled)
            RimeNative.nativeSetOption(created, PREDICTION_OPTION, predictionEnabled)
            applyTraditionalOption(created, traditionalEnabled)
            applyCorrectionProperties(created)
            if (externalGrammarLanguage != null) {
                RimeNative.nativeOptimizeGrammarMapping()
            }
        }
        session = created
        return true
    }

    /** 建立引擎；任一环节失败时返回 null。 */
    companion object {
        private const val TAG = "ZheGuangRime"

        /** 清状态类调用等引擎锁超过这个时长就记一条日志。 */
        private const val SLOW_LOCK_MS = 50L

        /** 方案里 emoji 那个 `simplifier` 的开关名。 */
        private const val EMOJI_OPTION = "emoji"

        /** 方案里 predictor 插件的开关名。 */
        private const val PREDICTION_OPTION = "prediction"

        /** 方案里简繁转换 simplifier 的开关名。 */
        private const val TRADITIONAL_OPTION = "traditional"

        /** 粤拼方案的简繁选项：打开即简体。 */
        private const val SIMPLIFY_OPTION = "simplify"

        /** 候选文本与拼写提示之间的分隔符，JNI 侧写入。 */
        private const val SPELLING_SEPARATOR = '\u0001'

        /** 变体缓存里分隔前缀与变体串的字符。 */
        private const val SEPARATOR_KEY = '\u0002'

        /** 候选栏一次取几条候选；候选面板要全量时走 candidatesAll。 */
        const val BAR_CANDIDATE_LIMIT = 32

        /** [syncUserWords] 因用户恢复输入而主动让出时的返回值。 */
        const val USER_WORDS_YIELDED = RimeUserWords.YIELDED

        /** 建引擎的第一段：把随包配置铺到私有目录。 */
        const val STAGE_ASSETS = "assets"

        /** 建引擎的第二段：librime 部署。 */
        const val STAGE_DEPLOY = "deploy"

        /** 建引擎的第三段：建会话并加载首个方案。 */
        const val STAGE_SESSION = "session"

        /** 判断现成的词用的随包词库。 */
        private const val DICTIONARY_FILE = "zheguang_pinyin_26.dict.yaml"
        private val DICTIONARY_LOCK = Any()

        /** 进程级词表缓存：同一份词库只解析一次。 */
        private val DICTIONARY_CACHE = HashMap<DictionaryKey, SentenceLexicon>()

        /** 有没有正在读词表的线程。 */
        private var dictionaryLoading = false

        /** 词库文件的签名，路径、大小或修改时间变了就重新解析。 */
        private data class DictionaryKey(val path: String, val length: Long, val modified: Long) {
            companion object {
                fun of(file: File) = DictionaryKey(file.absolutePath, file.length(), file.lastModified())
            }
        }

        /** 纠错变体查询只取前几条，够合并排序用。 */
        private const val PROBE_CANDIDATE_LIMIT = 8

        /** 音节分隔符；rime 的 input 与我们的组字串可能带它，比较前先抹掉。 */
        private const val SYLLABLE_SEPARATOR = "'"
        private const val CORRECTION_SEPARATOR = '\u0002'
        private const val PROP_ZG_NEIGHBORS = "zg_neighbors"
        private const val PROP_ZG_TYPO_FLAGS = "zg_typo_flags"
        private const val PROP_ZG_TYPO_LEAD = "zg_typo_lead"

        /** 笔画通配符最多展开成几个编码（两个通配符 25 个，三个就只取前 25 个）。 */
        private const val WILDCARD_VARIANTS = 25

        /** 变体缓存最多记多少条。 */
        private const val PROBE_CACHE_SIZE = 64

        /** 通配符合并结果的缓存最多记几个输入串。 */
        private const val WILDCARD_CACHE_SIZE = 8

        /** BackSpace 的 keysym。 */
        private const val KEY_BACKSPACE = 0xff08

        /** Return 的 keysym：空组字下喂给 librime 用于清空 `commit_history`。 */
        private const val KEY_RETURN = 0xff0d

        /** 日语方案在会话里的 id；只有这个方案的大写编码有含义（强制片假名）。 */
        private const val JAPANESE_SCHEMA_ID = "jaroomaji"

        /** 粤拼方案在会话里的 id；这个方案的简繁走 `simplify` 选项。 */
        private const val CANTONESE_SCHEMA_ID = "zheguang_jyutping"

        /** 读不到候选时的占位。 */
        private val EMPTY_CANDIDATES = CandidateList(emptyList(), emptyList())

        /** 最近一次初始化失败的原因，供上层显示与排查。 */
        @Volatile
        var lastFailure: String? = null
            private set

        /**
         * 建立引擎。第一次失败时清掉随包副本与部署产物再全量重试一次，
         * 两次都失败才返回 null。
         *
         * [fuzzyIds] 是模糊音规则，全拼与双拼方案共用。
         * [grammar] 为可选外置语法模型；文件缺失或校验不通过时自动回落到随包内置模型。
         * [onStage] 依次播报 `STAGE_ASSETS` / `STAGE_DEPLOY` / `STAGE_SESSION`。
         */
        @JvmStatic
        @JvmOverloads
        fun createOrNull(
            context: Context,
            japanese: Boolean = false,
            cantonese: Boolean = false,
            fuzzyIds: Set<String> = emptySet(),
            grammar: ExternalGrammar? = null,
            fullPinyinAbbrev: Boolean = FuzzySchema.DEFAULT_FULL_PINYIN_ABBREV,
            doublePinyinAbbrev: Boolean = FuzzySchema.DEFAULT_DOUBLE_PINYIN_ABBREV,
            onProgress: ((EngineProgress) -> Unit)? = null,
        ): RimeEngine? {
            if (!RimeNative.ensureLoaded()) {
                return failWith("libzheguang_rime.so 未加载")
            }
            // 引导页的预热与输入法服务可能同时要建引擎，串行掉，后到的那个走热路径
            synchronized(CREATE_LOCK) {
                val application = context.applicationContext
                attempt(
                    application,
                    fullCheck = false,
                    japanese,
                    cantonese,
                    fuzzyIds,
                    grammar,
                    fullPinyinAbbrev,
                    doublePinyinAbbrev,
                    onProgress,
                )?.let { return it }
                Log.w(TAG, "rime 首次初始化失败（$lastFailure），清空配置后重试")
                RimeAssets.reset(application, keepUserData = true)
                return attempt(
                    application,
                    fullCheck = true,
                    japanese,
                    cantonese,
                    fuzzyIds,
                    grammar,
                    fullPinyinAbbrev,
                    doublePinyinAbbrev,
                    onProgress,
                )
            }
        }

        /**
         * 释放 librime 服务级运行时与组件缓存（仅在全部会话已关闭、且切换/删除大型语法模型时调用）。
         *
         * `OctagramComponent` 会把加载过的 `GramDb` 按语言名常驻缓存到进程结束，
         * 不调一次 finalize 会导致已停用/已删除的 373MB `.gram` 继续占着 mmap 与磁盘块。
         */
        @JvmStatic
        fun resetRuntime() {
            if (!RimeNative.ensureLoaded()) return
            synchronized(CREATE_LOCK) {
                RimeNative.nativeFinalize()
            }
        }

        /** 建引擎的进程级锁。 */
        private val CREATE_LOCK = Any()

        private fun attempt(
            context: Context,
            fullCheck: Boolean,
            japanese: Boolean,
            cantonese: Boolean,
            fuzzyIds: Set<String>,
            grammar: ExternalGrammar?,
            fullPinyinAbbrev: Boolean,
            doublePinyinAbbrev: Boolean,
            onProgress: ((EngineProgress) -> Unit)? = null,
        ): RimeEngine? = try {
            val install = RimeAssets.install(context, japanese, cantonese) { done, total ->
                onProgress?.invoke(EngineProgress(STAGE_ASSETS, done, total))
            }
            // 外置语法模型校验并通过软链挂到 user 目录（零拷贝、不随 RimeAssets.reset 被删）
            val activePatch = syncExternalGrammarLink(install.userDataDir, grammar)
            // 模糊音、简拼与可选语法模型统一写进方案补丁；补丁变了要重新部署才能生效
            val patchChanged = FuzzySchemaPatch.sync(
                install.userDataDir,
                install.sharedDataDir,
                fuzzyIds,
                activePatch,
                fullPinyinAbbrev = fullPinyinAbbrev,
                doublePinyinAbbrev = doublePinyinAbbrev,
            )
            // 中英混输的表要赶在建会话之前写好
            RimeMixedTable.sync(install.userDataDir, install.sharedDataDir, context.assets)
            val engine = RimeEngine(
                install.userDataDir,
                install.sharedDataDir,
                install.packs,
                externalGrammarLanguage = activePatch?.language,
            )
            if (engine.initialize(fullCheck || install.fresh || patchChanged, onProgress)) {
                lastFailure = null
                engine
            } else {
                engine.close()
                failWith("部署或建会话失败")
            }
        } catch (error: Throwable) {
            failWith("引擎初始化异常：${error.javaClass.simpleName} ${error.message.orEmpty()}")
        }

        /**
         * 校验外置 `.gram` 并维护 `user/<language>.gram` 符号链接；
         * 校验失败或建链失败时自动回落到随包内置模型，绝不阻断输入法启动。
         */
        private fun syncExternalGrammarLink(userDir: File, grammar: ExternalGrammar?): GrammarPatch? {
            val defaultLink = File(userDir, GrammarModels.WANXIANG_FILE_NAME).toPath()
            if (grammar == null) {
                runCatching { Files.deleteIfExists(defaultLink) }
                return null
            }
            if (!isValidGramFile(grammar.file)) {
                Log.w(TAG, "外置语法模型不可用或校验失败，回落内置模型：${grammar.file.absolutePath}")
                runCatching { Files.deleteIfExists(defaultLink) }
                return null
            }
            val linkPath = File(userDir, "${grammar.patch.language}.gram").toPath()
            val targetPath = grammar.file.toPath()
            val linked = runCatching {
                val existingTarget = if (Files.isSymbolicLink(linkPath)) {
                    runCatching { Files.readSymbolicLink(linkPath) }.getOrNull()
                } else {
                    null
                }
                if (existingTarget != targetPath) {
                    Files.deleteIfExists(linkPath)
                    Files.createSymbolicLink(linkPath, targetPath)
                }
                true
            }.onFailure {
                Log.w(TAG, "建立外置语法模型符号链接失败，回落内置模型", it)
            }.getOrDefault(false)
            return if (linked) grammar.patch else null
        }

        private fun isValidGramFile(file: File): Boolean {
            if (!file.isFile) return false
            val size = file.length()
            if (size < GrammarHeader.HEADER_BYTES.toLong()) return false
            val header = ByteArray(GrammarHeader.HEADER_BYTES)
            val read = runCatching {
                file.inputStream().use { input ->
                    var offset = 0
                    while (offset < header.size) {
                        val n = input.read(header, offset, header.size - offset)
                        if (n <= 0) break
                        offset += n
                    }
                    offset
                }
            }.getOrDefault(0)
            return read == header.size && GrammarHeader.isValid(header, size)
        }

        private fun failWith(message: String): RimeEngine? {
            lastFailure = message
            Log.w(TAG, "rime engine unavailable: $message")
            return null
        }

    }

    override fun close() {
        synchronized(tableLock) {
            synchronized(this) {
                closed = true
                destroyProbeSession()
                if (session != 0L) {
                    RimeNative.nativeDestroySession(session)
                    session = 0
                }
                clearProbeCaches()
            }
        }
    }

    /** 销毁探针会话，下一次查询按当前方案重建。 */
    /** 仅释放纠错探针，不碰主会话、已读候选和已选的通配符编码。 */
    @Synchronized
    fun releaseIdleProbe() {
        destroyProbeSession()
        clearProbeCaches()
    }

    private fun destroyProbeSession() {
        if (probeSession != 0L) {
            RimeNative.nativeDestroySession(probeSession)
            probeSession = 0
        }
        probeDirty = false
    }

    /** 把 [text] 从 [from] 开始的字符转成 keysym 数组，一次跨 JNI 喂完。 */
    private fun keyCodes(text: String, from: Int): IntArray {        val codes = IntArray(text.length - from)
        for (index in from until text.length) {
            codes[index - from] = keysym(text[index])
        }
        return codes
    }

    private fun keysym(char: Char): Int = when (char) {
        '\b' -> KEY_BACKSPACE
        '\n', '\r' -> 0xff0d
        '\'' -> 0x27
        else -> char.code
    }
}

/** 把随包 rime 配置复制到应用私有目录。 */
internal object RimeAssets {

    /** 随包配置的版本；内容变了就抬一号，下次启动整批重拷。 */
    internal const val VERSION = 105
    private const val TAG = "ZheGuangRime"

    /** 完整性检查要看的文件，缺一个就认为这份副本不可用。 */
    private val CRITICAL_FILES = listOf(
        "default.yaml",
        "essay.txt",
        "zh-moqi.gram",
        "predict.db",
        "opencc/s2t.json",
        "opencc/STCharacters.ocd2",
        "opencc/STPhrases.ocd2",
        "mixed/en.txt",
        "mixed/cn_en.txt",
        "zheguang_pinyin.schema.yaml",
        "zheguang_pinyin_26.dict.yaml",
        "zheguang_t9.schema.yaml",
        "zheguang_flypy.schema.yaml",
        "zheguang_ziranma.schema.yaml",
        "zheguang_microsoft.schema.yaml",
        "zheguang_stroke.schema.yaml",
        "zheguang_stroke.dict.yaml",
        "zheguang_cangjie.schema.yaml",
        "zheguang_cangjie.dict.yaml",
        "zheguang_zhuyin.schema.yaml",
    )

    /** 按需铺开的可选方案包：assets 目录、方案文件名、方案 id。 */
    internal data class Pack(
        val language: RimeLanguagePack,
        val schemaFile: String,
        val schemaId: String,
    )

    /** 日语方案的文件，勾了日语键盘才铺。 */
    internal val JAPANESE_PACK = Pack(RimeLanguagePack.JAPANESE, "jaroomaji.schema.yaml", "jaroomaji")

    /** 粤拼方案的文件，勾了粤语键盘才铺。 */
    internal val CANTONESE_PACK = Pack(RimeLanguagePack.CANTONESE, "zheguang_jyutping.schema.yaml", "zheguang_jyutping")

    /** 这次要铺的可选包。 */
    internal fun packsOf(japanese: Boolean, cantonese: Boolean): List<Pack> = buildList {
        if (japanese) add(JAPANESE_PACK)
        if (cantonese) add(CANTONESE_PACK)
    }

    data class InstallResult(
        val userDataDir: File,
        val sharedDataDir: File,
        val fresh: Boolean,
        /** 这次铺下来的可选方案包，部署完整性与开关推送按它判。 */
        val packs: List<Pack> = emptyList(),
    )

    /** rime 数据根目录。 */
    fun root(context: Context): File = File(context.filesDir, "rime")

    /** 清掉随包副本与部署产物，下一次 install 会全量重来。 */
    @Synchronized
    fun reset(context: Context, keepUserData: Boolean = false) {
        val root = root(context)
        if (keepUserData) preserveLanguages(context, File(root, "shared"))
        File(root, "shared").deleteRecursively()
        File(root, "shared.staging").deleteRecursively()
        File(root, "shared.old").deleteRecursively()
        // 失败重部署只重建派生产物，保留学习词典与用户短语。
        File(root, if (keepUserData) "user/build" else "user").deleteRecursively()
        File(root, ".shared_version").delete()
    }

    /**
     * 把随包 rime 配置铺到应用私有目录。
     *
     * 先拷到 `shared.staging` 并校验文件齐全，再整体换掉 `shared`；拷贝或校验失败时
     * 保留上一份可用副本，宁可跑旧配置也不让引擎起不来。
     */
    @Synchronized
    fun install(
        context: Context,
        japanese: Boolean = false,
        cantonese: Boolean = false,
        onProgress: ((Int, Int) -> Unit)? = null,
    ): InstallResult {
        val root = root(context)
        val shared = File(root, "shared")
        val user = File(root, "user")
        val stamp = File(root, ".shared_version")
        user.mkdirs()
        File(root, "logs").mkdirs()
        val wanted = packsOf(japanese, cantonese)
        val upToDate = stamp.isFile && stamp.readText() == VERSION.toString()
        if (upToDate && isComplete(shared)) {
            // 可选包按需铺：这份副本里还没有就补一份
            val missing = wanted.filterNot { packReady(shared, it) }
            val copied = missing.map { pack -> installPack(context, pack, shared) }.any { it }
            val deployed = ALL_PACKS.filter { packReady(shared, it) }
            val relisted = writeSchemaList(context, shared, deployed)
            if (!copied && !relisted) return InstallResult(user, shared, false, deployed)
            // 方案列表换了，删掉部署快照逼一次重新部署
            File(user, "build/default.yaml").delete()
            return InstallResult(user, shared, true, deployed)
        }
        val staging = File(root, "shared.staging")
        staging.deleteRecursively()
        val copied = runCatching {
            copyAssetDir(context, "rime", staging, onProgress)
            check(isComplete(staging)) { "随包配置不完整" }
        }.onFailure { Log.w(TAG, "拷贝 rime 配置失败，沿用上一份", it) }.isSuccess
        if (!copied) {
            staging.deleteRecursively()
            return InstallResult(user, shared, false)
        }
        val old = File(root, "shared.old")
        old.deleteRecursively()
        val already = ALL_PACKS.filter { packReady(shared, it) }
        preserveLanguages(context, shared)
        for (pack in (wanted + already).distinct()) installPack(context, pack, staging)
        if (shared.exists() && !shared.renameTo(old)) {
            shared.deleteRecursively()
        }
        if (!staging.renameTo(shared)) {
            shared.deleteRecursively()
            copyAssetDir(context, "rime", shared)
        }
        old.deleteRecursively()
        val deployed = ALL_PACKS.filter { packReady(shared, it) }
        writeSchemaList(context, shared, deployed)
        // 随包配置换过，整份部署产物删掉重新部署
        File(user, "build").deleteRecursively()
        stamp.writeText(VERSION.toString())
        Log.i(TAG, "rime 配置已更新到 ${shared.absolutePath}")
        return InstallResult(user, shared, true, deployed)
    }

    /** 每个方案部署出来的词库表与 prism 是否都在，用来判断「已经部署过」。 */
    fun hasDeployment(userDataDir: File, sharedDataDir: File, packs: List<Pack>): Boolean {
        val build = File(userDataDir, "build")
        // 方案列表快照不在说明随包配置换过还没重新部署
        if (!File(build, "default.yaml").isFile) return false
        val tables = DEPLOYED_TABLES.all { File(build, "$it.table.bin").let { file -> file.isFile && file.length() > 0L } }
        val prisms = DEPLOYED_PRISMS.all { File(build, "$it.prism.bin").let { file -> file.isFile && file.length() > 0L } }
        if (!tables || !prisms) return false
        // 这次要的可选包必须真的部署出表；没要的包留着文件也不影响
        for (pack in packs) {
            // 包文件都不在说明这次没铺下来（资源被清过或拷失败），别拿它卡住整个引擎
            if (!File(sharedDataDir, pack.schemaFile).isFile) continue
            val table = File(build, "${pack.schemaId}.table.bin")
            val prism = File(build, "${pack.schemaId}.prism.bin")
            if (!table.isFile || table.length() == 0L) return false
            if (!prism.isFile || prism.length() == 0L) return false
        }
        return true
    }

    /** 中文只共用一份厚词典表；笔画与仓颉各有自己的单字码表。 */
    private val DEPLOYED_TABLES = listOf(
        "zheguang_pinyin_26",
        "zheguang_stroke",
        "zheguang_cangjie",
    )

    /** 每个方案各有一份 prism。 */
    private val DEPLOYED_PRISMS = listOf(
        "zheguang_pinyin",
        "zheguang_flypy",
        "zheguang_ziranma",
        "zheguang_microsoft",
        "zheguang_t9",
        "zheguang_zhuyin",
        // 笔画与仓颉各有自己的 prism，缺了同样要判部署不完整
        "zheguang_stroke",
        "zheguang_cangjie",
    )

    /** 全部可选方案包，用来判断副本与部署产物的完整性。 */
    private val ALL_PACKS = listOf(JAPANESE_PACK, CANTONESE_PACK)

    private fun packReady(sharedDataDir: File, pack: Pack): Boolean =
        File(sharedDataDir, pack.schemaFile).isFile && pack.language.complete(sharedDataDir)

    private fun preserveLanguages(context: Context, shared: File) {
        for (pack in ALL_PACKS) {
            if (!packReady(shared, pack)) continue
            runCatching { pack.language.copyDictionaries(shared, pack.language.storage(context.filesDir)) }
                .onFailure { Log.w(TAG, "保留旧词库失败 ${pack.schemaId}", it) }
        }
    }

    private fun installPack(context: Context, pack: Pack, shared: File): Boolean = runCatching {
        copyAssetDir(context, pack.language.assetDir, shared)
        if (!pack.language.complete(shared)) {
            pack.language.copyDictionaries(pack.language.storage(context.filesDir), shared)
        }
        check(packReady(shared, pack))
        true
    }.onFailure { Log.w(TAG, "安装语言包失败 ${pack.schemaId}", it) }.getOrDefault(false)

    /**
     * 按实际铺下来的可选包重写方案列表：主配置的 `schema_list` 加上各包的方案。
     *
     * 每个包自带的 `default.yaml` 只列自己那一个方案，两个包都铺时会互相覆盖，
     * 所以列表统一在这里生成。返回内容是否有变化。
     */
    private fun writeSchemaList(context: Context, shared: File, packs: List<Pack>): Boolean {
        val base = runCatching {
            context.assets.open("rime/default.yaml").bufferedReader().use { it.readText() }
        }.getOrNull() ?: return false
        val extra = packs.joinToString("") { "  - schema: ${it.schemaId}\n" }
        val text = if (extra.isEmpty()) base else base.replaceFirst("menu:", extra + "\nmenu:")
        val target = File(shared, "default.yaml")
        if (target.isFile && runCatching { target.readText() }.getOrNull() == text) return false
        return runCatching {
            target.writeText(text)
            true
        }.onFailure { Log.w(TAG, "写方案列表失败", it) }.getOrDefault(false)
    }

    /** 关键文件是否都在且非空。 */
    private fun isComplete(dir: File): Boolean =
        CRITICAL_FILES.all { name -> File(dir, name).let { it.isFile && it.length() > 0L } }

    private fun collectAssets(context: Context, path: String, files: MutableList<String>) {
        val children = context.assets.list(path).orEmpty()
        if (children.isEmpty()) files.add(path)
        else for (child in children) collectAssets(context, "$path/$child", files)
    }

    private fun copyAssetDir(
        context: Context,
        assetPath: String,
        target: File,
        onProgress: ((Int, Int) -> Unit)? = null,
    ) {
        // 枚举一次即得到进度分母，整批文件共用一块读写缓冲。
        val files = ArrayList<String>()
        collectAssets(context, assetPath, files)
        val buffer = ByteArray(64 * 1024)
        for ((index, path) in files.withIndex()) {
            if (assetPath != "rime" && path == "$assetPath/default.yaml") continue
            copyAsset(context, path, File(target, path.removePrefix("$assetPath/")), buffer)
            onProgress?.invoke(index + 1, files.size)
        }
    }

    private fun copyAsset(context: Context, path: String, target: File, buffer: ByteArray) {
        target.parentFile?.mkdirs()
        context.assets.open(path).use { input ->
            target.outputStream().use { output ->
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
            }
        }
    }
}
