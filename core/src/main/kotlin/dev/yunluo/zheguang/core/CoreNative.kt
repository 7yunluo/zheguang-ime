// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.lang.ref.PhantomReference
import java.lang.ref.ReferenceQueue
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream

/**
 * 共享 C++20 排序与记忆核心（`libzheguang_core_jni`）的统一 JNI 入口。
 *
 * - Android 端通过 `System.loadLibrary("zheguang_core_jni")` 从 APK 内的 NDK 动态库加载；
 * - JVM 单测通过系统属性 `zheguang.core.jni.path` 加载宿主机构建的 `.so`/`.dylib`/`.dll`，
 *   保证 `:core:test` 与 `:engine:test` 真实执行与桌面端同一份 C++20 代码。
 */
object CoreNative {

    private val loaded = AtomicBoolean(false)
    private val charReadingsLoaded = AtomicBoolean(false)
    private val refQueue = ReferenceQueue<Any>()
    private val activeRefs: MutableSet<NativeCleanerRef> =
        Collections.newSetFromMap(ConcurrentHashMap<NativeCleanerRef, Boolean>())

    @Volatile
    private var keepAliveSink: Int = 0

    /**
     * 兼容 Android API 26+（minSdk 26，低于 API 28 的 Reference.reachabilityFence）与 JVM 21 的可达性栅栏：
     * 在 JNI 调用返回后的 finally 块中强制保持宿主对象可达，防止并发 GC 提前回收底层 C++ 句柄。
     */
    fun keepAlive(ref: Any) {
        keepAliveSink = System.identityHashCode(ref)
    }

    /** 兼容 Android API 26+ 与 JVM 21 的原生句柄回收引用（不依赖 API 33 才提供的 Cleaner）。 */
    private class NativeCleanerRef(
        referent: Any,
        private val handle: Long,
        private val destroyFn: (Long) -> Unit,
    ) : PhantomReference<Any>(referent, refQueue) {
        private val freed = AtomicBoolean(false)

        fun clean() {
            if (freed.compareAndSet(false, true) && handle != 0L) {
                destroyFn(handle)
            }
        }
    }

    /** 登记一个由 GC 自动释放的原生 C++ 对象句柄。 */
    fun registerCleaner(owner: Any, handle: Long, destroyFn: (Long) -> Unit): () -> Unit {
        drainCleaners()
        val ref = NativeCleanerRef(owner, handle, destroyFn)
        activeRefs.add(ref)
        return {
            activeRefs.remove(ref)
            ref.clear()
            ref.clean()
        }
    }

    private fun drainCleaners() {
        while (true) {
            val polled = refQueue.poll() as? NativeCleanerRef ?: break
            activeRefs.remove(polled)
            polled.clear()
            polled.clean()
        }
    }

    /** 确保原生库已加载，并把 `:core` 内置的繁简表喂给 C++ `HanVariant::instance()`。 */
    fun ensureLoaded() {
        if (loaded.get()) return
        synchronized(this) {
            if (loaded.get()) return
            val explicitPath = System.getProperty("zheguang.core.jni.path")?.trim().orEmpty()
            if (explicitPath.isNotEmpty()) {
                System.load(explicitPath)
            } else {
                System.loadLibrary("zheguang_core_jni")
            }
            // Android JNI 侧仅需要繁→简（toSimplified）归一化，跳过 422KB 的 han_s2t.tsv.gz 解压与常驻内存
            val t2s = readGzipResource("/han_t2s.tsv.gz")
            if (t2s.isNotEmpty()) {
                nativeInitHanVariant(t2s, ByteArray(0))
            }
            loaded.set(true)
        }
    }

    /**
     * 按需加载轻量级单字读音表给 C++ `ContextualRegret::isPlausibleCodeForWord`，
     * 使 Android 端在不常驻完整大词表的情况下也能拦截和清洗码词错配脏条目。
     */
    fun ensureCharReadingsLoaded() {
        ensureLoaded()
        if (charReadingsLoaded.get()) return
        synchronized(this) {
            if (charReadingsLoaded.get()) return
            val raw = readGzipResource("/hanzi_readings.tsv.gz")
            if (raw.isNotEmpty()) {
                val stripped = stripTonesToPlainTsv(raw.toString(Charsets.UTF_8))
                if (stripped.isNotEmpty()) {
                    nativeInitRegretCharReadings(stripped.toByteArray(Charsets.UTF_8))
                }
            }
            charReadingsLoaded.set(true)
        }
    }

    private fun stripTonesToPlainTsv(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (line in raw.lineSequence()) {
            val tab = line.indexOf('\t')
            if (tab != 1 || tab + 1 >= line.length) continue
            val ch = line[0]
            if (ch !in '\u4E00'..'\u9FFF') continue
            val rhsStart = sb.length
            sb.append(ch).append('\t')
            var wroteAny = false
            for (i in tab + 1 until line.length) {
                val mapped = when (val c = line[i]) {
                    'ā', 'á', 'ǎ', 'à' -> 'a'
                    'ē', 'é', 'ě', 'è' -> 'e'
                    'ī', 'í', 'ǐ', 'ì' -> 'i'
                    'ō', 'ó', 'ǒ', 'ò' -> 'o'
                    'ū', 'ú', 'ǔ', 'ù' -> 'u'
                    'ǖ', 'ǘ', 'ǚ', 'ǜ', 'ü' -> 'v'
                    'ń', 'ň', 'ǹ' -> 'n'
                    'ḿ' -> 'm'
                    ',' -> ','
                    in 'a'..'z' -> c
                    in 'A'..'Z' -> c.lowercaseChar()
                    else -> '\u0000'
                }
                if (mapped != '\u0000') {
                    sb.append(mapped)
                    if (mapped != ',') wroteAny = true
                }
            }
            if (wroteAny) {
                sb.append('\n')
            } else {
                sb.setLength(rhsStart)
            }
        }
        return sb.toString()
    }

    private fun readGzipResource(path: String): ByteArray {
        val stream = CoreNative::class.java.getResourceAsStream(path) ?: return ByteArray(0)
        return stream.use { raw ->
            GZIPInputStream(raw).use { gz -> gz.readBytes() }
        }
    }

    /** 供 `ContextualRegret.rerank` 调用的 JVM 回调（在调用线程同步执行）。 */
    fun interface RegretSwapCallback {
        fun canSwapTop1(top: String, challenger: String, spread: Double): Boolean
    }

    /** 供 `CandidateReranker` 调用的 ONNX/测试打分回调（在调用线程同步执行）。 */
    fun interface ScoreCallback {
        fun score(context: String, texts: Array<String>): FloatArray?
    }

    /** 供 `CandidateReranker` 调用的搭配补词回调（在调用线程同步执行）。 */
    fun interface CompletionCallback {
        fun complete(maxCompletions: Int, collocationOnly: Boolean): Array<String>
    }

    /** `evaluateCandidateGateEx` 返回的门控决策快照（由 JNI 直接构造）。 */
    class NativeGateDecision(
        val shouldCallModel: Boolean,
        val lockTopSlot: Boolean,
        val allowCompletions: Boolean,
        val eligibleIndices: IntArray,
        val trustedTop: Boolean,
        val pinnedTop: Boolean,
        val hasTrustedExactHit: Boolean,
        val reason: String,
        val hardLockTop: Boolean,
        val collocationOnlyCompletions: Boolean,
        val allowLatticeChallenge: Boolean,
        val crossReadingEnabled: Boolean,
    )

    /** `rerankCandidatesWithGateEx` 返回的完整结果与 trace（由 JNI 直接构造）。 */
    class NativeRerankResult(
        val orderedTexts: Array<String>,
        val orderedOrigIndices: IntArray,
        val eligibleCount: Int,
        val trustedTop: Boolean,
        val pinnedTop: Boolean,
        val modelCalled: Boolean,
        val modelResult: String,
        val winnerSourceOrdinal: Int,
        val hasWinnerSource: Boolean,
        val winnerOriginalRank: Int,
        val modelUs: Long,
        val totalUs: Long,
        val trustedTopChanged: Boolean,
        val untrustedOverTrusted: Boolean,
        val pinnedChanged: Boolean,
        val correctedPromoted: Boolean,
    )

    // ---------- CandidateEvidence 标志位（与 zheguang_core_jni.cpp 严格一致） ----------
    const val EV_FLAG_COVERS_WHOLE_INPUT = 1 shl 0
    const val EV_FLAG_CORRECTED = 1 shl 1
    const val EV_FLAG_TRUSTED_DICT_HIT = 1 shl 2
    const val EV_FLAG_USER_PINNED = 1 shl 3
    const val EV_FLAG_USER_LEARNED = 1 shl 4
    const val EV_FLAG_COMPLETION = 1 shl 5
    const val EV_FLAG_FUZZY_MATCHED = 1 shl 6
    const val EV_FLAG_CTX_COMPOUND_READING_MATCH = 1 shl 7

    // ---------- HanVariant / ContextualRegret 读音表 ----------
    @JvmStatic
    external fun nativeInitHanVariant(t2sBytes: ByteArray, s2tBytes: ByteArray): Boolean

    @JvmStatic
    external fun nativeInitRegretCharReadings(tsvBytes: ByteArray): Boolean

    // ---------- UserPriorityOrder / shape 数学 ----------
    @JvmStatic
    external fun nativeCanClaimTopSlot(
        count: Int,
        recentAt: Long,
        score: Double,
        inSystemCandidates: Boolean,
        incompletePrefix: Boolean,
    ): Boolean

    @JvmStatic
    external fun nativeSystemPriorScore(systemWeight: Long, systemRank: Int): Double

    @JvmStatic
    external fun nativeCanDominateIncompletePrefixTopSlot(
        candSystemWeight: Long,
        candSystemRank: Int,
        candCount: Int,
        topSystemWeight: Long,
        topCount: Int,
    ): Boolean

    @JvmStatic
    external fun nativeCombinedPersonalUtility(
        systemWeight: Long,
        systemRank: Int,
        personalCount: Int,
        recentAt: Long,
        personalScore: Double,
        incompletePrefix: Boolean,
    ): Double

    @JvmStatic
    external fun nativePermanentLearnedBoost(count: Int): Double

    @JvmStatic
    external fun nativeWarmBonusScore(lastUsedSec: Long, nowSec: Long): Double

    @JvmStatic
    external fun nativePersonalPriorityScore(count: Int, lastUsedSec: Long, nowSec: Long): Double

    // ---------- CandidateOrder ----------
    @JvmStatic
    external fun nativePromoteToSecondSlot(
        candidates: Array<String>,
        softPriority: Array<String>,
    ): Array<String>

    @JvmStatic
    external fun nativeRankWithLearnedBoost(
        candidates: Array<String>,
        candidateWeights: LongArray?,
        learnedWords: Array<String>,
        learnedCounts: IntArray,
        learnedRecentAts: LongArray,
        learnedScores: DoubleArray,
        incompletePrefix: Boolean,
    ): Array<String>

    // ---------- BackspaceDemote & BackspaceDemoteTracker ----------
    @JvmStatic
    external fun nativeDemoteCandidates(
        candidates: Array<String>,
        demoted: Array<String>,
        attachedFlags: BooleanArray?,
        pinnedSecond: String?,
    ): IntArray?

    @JvmStatic
    external fun nativeTrackerCreate(): Long

    @JvmStatic
    external fun nativeTrackerDestroy(handle: Long)

    @JvmStatic
    external fun nativeTrackerOnTopCommit(handle: Long, word: String, trailing: String)

    @JvmStatic
    external fun nativeTrackerOnCommitWithRollback(
        handle: Long,
        word: String,
        code: String,
        context: String,
        wasTopCandidate: Boolean,
        trailing: String,
        nowMs: Long,
    )

    @JvmStatic
    external fun nativeTrackerConsumeReplaceEvent(
        handle: Long,
        chosenWord: String,
        code: String,
        context: String,
        nowMs: Long,
    ): Array<String>?

    @JvmStatic
    external fun nativeTrackerAppendTrailing(handle: Long, text: String)

    @JvmStatic
    external fun nativeTrackerOnNonTopCommit(handle: Long)

    @JvmStatic
    external fun nativeTrackerOnComposingInput(handle: Long)

    @JvmStatic
    external fun nativeTrackerClearPending(handle: Long)

    @JvmStatic
    external fun nativeTrackerOnBackspaceDeleted(handle: Long, deletedText: String, nowMs: Long): Int

    @JvmStatic
    external fun nativeTrackerOnBackspaceChars(handle: Long, count: Int, nowMs: Long): Int

    @JvmStatic
    external fun nativeTrackerOnBackspaceWholeWord(handle: Long, nowMs: Long): Int

    @JvmStatic
    external fun nativeTrackerSetApplied(handle: Long, applied: Boolean)

    @JvmStatic
    external fun nativeTrackerActiveDemoted(handle: Long): Array<String>

    @JvmStatic
    external fun nativeTrackerReset(handle: Long)

    // ---------- ContextualRegret ----------
    @JvmStatic
    external fun nativeRegretCreate(): Long

    @JvmStatic
    external fun nativeRegretDestroy(handle: Long)

    @JvmStatic
    external fun nativeRegretParseFromText(handle: Long, text: String, nowSec: Long)

    @JvmStatic
    external fun nativeRegretToText(handle: Long, nowSec: Long): String

    @JvmStatic
    external fun nativeRegretClear(handle: Long)

    @JvmStatic
    external fun nativeRegretSize(handle: Long): Int

    @JvmStatic
    external fun nativeRegretRemoveWord(handle: Long, word: String): Boolean

    @JvmStatic
    external fun nativeRegretRecordBackspaceReplace(
        handle: Long,
        context: String,
        code: String,
        wrongWord: String,
        rightWord: String,
        nowSec: Long,
    )

    @JvmStatic
    external fun nativeRegretRecordSkipTop1(
        handle: Long,
        context: String,
        code: String,
        skippedTop1: String,
        chosenWord: String,
        nowSec: Long,
    )

    @JvmStatic
    external fun nativeRegretRecordIntentionalPick(
        handle: Long,
        context: String,
        code: String,
        word: String,
        nowSec: Long,
    )

    @JvmStatic
    external fun nativeRegretNetDelta(
        handle: Long,
        context: String,
        code: String,
        word: String,
        nowSec: Long,
    ): Float

    @JvmStatic
    external fun nativeRegretBuildExtraBoosts(
        handle: Long,
        context: String,
        code: String,
        candidates: Array<String>,
        nowSec: Long,
    ): FloatArray

    @JvmStatic
    external fun nativeRegretRerank(
        handle: Long,
        context: String,
        code: String,
        candidates: Array<String>,
        nowSec: Long,
        eligibleFlags: BooleanArray?,
        swapCallback: RegretSwapCallback?,
    ): Array<String>

    // ---------- AppWords ----------
    @JvmStatic
    external fun nativeAppWordsCreate(preserveRawAppId: Boolean): Long

    @JvmStatic
    external fun nativeAppWordsDestroy(handle: Long)

    @JvmStatic
    external fun nativeAppWordsParseFromText(handle: Long, text: String, nowSec: Long)

    @JvmStatic
    external fun nativeAppWordsToText(handle: Long, nowSec: Long): String

    @JvmStatic
    external fun nativeAppWordsRecord(
        handle: Long,
        appId: String,
        word: String,
        code: String,
        nowSec: Long,
        initialsCode: String,
    )

    @JvmStatic
    external fun nativeAppWordsDecrement(
        handle: Long,
        appId: String,
        word: String,
        amount: Double,
        nowSec: Long,
    ): Boolean

    @JvmStatic
    external fun nativeAppWordsRemoveWord(handle: Long, word: String): Boolean

    @JvmStatic
    external fun nativeAppWordsTop(
        handle: Long,
        appId: String,
        limit: Int,
        minCount: Int,
        nowSec: Long,
    ): Array<String>

    @JvmStatic
    external fun nativeAppWordsLookupByCode(
        handle: Long,
        appId: String,
        code: String,
        limit: Int,
        minCount: Double,
        minLift: Double,
        nowSec: Long,
        outCounts: DoubleArray,
        outLifts: DoubleArray,
        outBoosts: FloatArray,
    ): Array<String>

    @JvmStatic
    external fun nativeAppWordsBoostFor(
        handle: Long,
        appId: String,
        word: String,
        nowSec: Long,
        minCount: Double,
        minLift: Double,
    ): Float

    // ---------- CandidateGate & CandidateReranker ----------
    @JvmStatic
    external fun nativeNormalizeSpelling(spelling: String): String

    @JvmStatic
    external fun nativeCleanRawCode(
        rawInput: String,
        inputKindOrdinal: Int,
        schemaId: String,
    ): String

    @JvmStatic
    external fun nativeCoversWholeInput(
        candidateText: String,
        spelling: String,
        rawInput: String,
        inputKindOrdinal: Int,
        schemaId: String,
        corrected: Boolean,
        correctedConsumedKeys: Int,
        correctedSourceCode: String,
        fuzzyIds: Array<String>,
        allowAbbreviation: Boolean,
    ): Boolean

    @JvmStatic
    external fun nativeIsTrustedDictionaryHit(
        text: String,
        coversWholeInput: Boolean,
        corrected: Boolean,
        completion: Boolean,
        dictExists: Boolean,
        dictWeight: Long,
    ): Boolean

    @JvmStatic
    external fun nativeIsEligibleText(text: String, protectedWords: Array<String>): Boolean

    @JvmStatic
    external fun nativeEvaluateCandidateGate(
        texts: Array<String>,
        spellings: Array<String>,
        origIndices: IntArray,
        sourceOrdinals: IntArray,
        flags: IntArray,
        dictWeights: LongArray,
        learnedCounts: IntArray,
        editCosts: FloatArray,
        readingWeights: LongArray,
        maxWordWeights: LongArray,
        context: String,
        expectedReading: String,
        protectedWords: Array<String>,
        inVocabCandidateFlags: BooleanArray?,
        maxPool: Int,
        tieredMode: Boolean,
        rawInput: String,
        inputKindOrdinal: Int,
        schemaId: String,
        fuzzyIds: Array<String>,
        allowCrossReading: Boolean,
        allowZeroContextNBest: Boolean,
        allowLatticeOverTrusted: Boolean,
        allowAbbreviation: Boolean,
    ): NativeGateDecision

    @JvmStatic
    external fun nativeFilterAmbientBoosts(
        texts: Array<String>,
        spellings: Array<String>,
        origIndices: IntArray,
        sourceOrdinals: IntArray,
        flags: IntArray,
        dictWeights: LongArray,
        learnedCounts: IntArray,
        editCosts: FloatArray,
        readingWeights: LongArray,
        maxWordWeights: LongArray,
        rawKeys: Array<String>,
        rawVals: FloatArray,
        context: String,
        completeInput: Boolean,
        topIsStopWord: Boolean,
    ): FloatArray

    @JvmStatic
    external fun nativeRerankWithRegret(
        regretHandle: Long,
        texts: Array<String>,
        spellings: Array<String>,
        origIndices: IntArray,
        sourceOrdinals: IntArray,
        flags: IntArray,
        dictWeights: LongArray,
        learnedCounts: IntArray,
        editCosts: FloatArray,
        readingWeights: LongArray,
        maxWordWeights: LongArray,
        context: String,
        code: String,
        completeInput: Boolean,
        nowSec: Long,
    ): IntArray?

    @JvmStatic
    external fun nativeRerankCandidatesWithGate(
        texts: Array<String>,
        spellings: Array<String>,
        origIndices: IntArray,
        sourceOrdinals: IntArray,
        flags: IntArray,
        dictWeights: LongArray,
        learnedCounts: IntArray,
        editCosts: FloatArray,
        readingWeights: LongArray,
        maxWordWeights: LongArray,
        context: String,
        expectedReading: String,
        modeOrdinal: Int,
        protectedWords: Array<String>,
        inVocabCandidateFlags: BooleanArray?,
        dictSnippet: String,
        rawInput: String,
        inputKindOrdinal: Int,
        schemaId: String,
        fuzzyIds: Array<String>,
        allowCrossReading: Boolean,
        allowZeroContextNBest: Boolean,
        allowLatticeOverTrusted: Boolean,
        allowAbbreviation: Boolean,
        allowCompletions: Boolean,
        extraBoostKeys: Array<String>,
        extraBoostVals: FloatArray,
        regretBoostKeys: Array<String>,
        regretBoostVals: FloatArray,
        scoreCallback: ScoreCallback?,
        completionCallback: CompletionCallback?,
    ): NativeRerankResult
}
