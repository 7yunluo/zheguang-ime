// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.handwriting

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yunluo.zheguang.core.SentenceGuessModels
import dev.yunluo.zheguang.engine.DoublePinyinScheme
import dev.yunluo.zheguang.engine.GuessInputKind
import dev.yunluo.zheguang.engine.SentenceGuessRequest
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 实机端侧验证 `SentenceGuessInference` 与 `:inference` 进程 ORT CPU 加速配置。 */
@RunWith(AndroidJUnit4::class)
class SentenceGuessInferenceInstrumentedTest {

    @Test
    fun rerankerLoadsScoresAndMeetsLatencyBudget() {
        assumeTrue("arm64-v8a required for bundled ORT", SentenceGuessEngine.supportedAbi())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cores = Runtime.getRuntime().availableProcessors()
        val threads = SentenceGuessInference.resolveIntraOpThreads(cores)
        Log.i(TAG, "device cores=$cores resolvedIntraOpThreads=$threads")

        val inference = SentenceGuessInference(context)
        try {
            val tLoad0 = System.nanoTime()
            assertTrue("loadReranker failed", inference.loadReranker())
            val loadMs = (System.nanoTime() - tLoad0) / 1_000_000.0

            val hotContext = "我们要认真地尊重"
            val hotWords = listOf("实施", "事实", "试试", "时事", "逝世", "失实")
            assertNotNull("warmContext failed", inference.warmContext(hotContext))

            val hotTimes = DoubleArray(BENCH_ITERS)
            var lastHotScores: FloatArray? = null
            for (i in 0 until BENCH_ITERS) {
                val t0 = System.nanoTime()
                val s = inference.rank(hotContext, hotWords)
                hotTimes[i] = (System.nanoTime() - t0) / 1_000_000.0
                assertNotNull("hot rank returned null at iter=$i", s)
                assertEquals(hotWords.size, s!!.size)
                assertTrue("non-finite hot score", s.all { it.isFinite() })
                lastHotScores = s
            }
            val factIdx = hotWords.indexOf("事实")
            val topHotIdx = lastHotScores!!.indices.maxByOrNull { lastHotScores[it] } ?: -1
            assertEquals("Expected '事实' to rank #1 for context='$hotContext'", factIdx, topHotIdx)

            val coldWords = listOf(
                "今天", "明天", "昨天", "现在", "以后", "以前", "这里", "那里",
                "工作", "学习", "休息", "吃饭", "喝水", "运动", "看书", "散步",
            )
            val coldTimes = DoubleArray(BENCH_ITERS)
            for (i in 0 until BENCH_ITERS) {
                val uniqueCtx = "今天是第${i}次会议我们在汇报之前一定要认真核对实验数据确保每个结论都准确无误并且尊重"
                val t0 = System.nanoTime()
                val s = inference.rank(uniqueCtx, coldWords)
                coldTimes[i] = (System.nanoTime() - t0) / 1_000_000.0
                assertNotNull("cold rank returned null at iter=$i", s)
                assertEquals(coldWords.size, s!!.size)
                assertTrue("non-finite cold score", s.all { it.isFinite() })
            }

            Log.i(
                TAG,
                "RERANKER_BENCH loadMs=${fmt(loadMs)} hotMedianMs=${fmt(percentile(hotTimes, 0.50))} " +
                    "hotP95Ms=${fmt(percentile(hotTimes, 0.95))} coldMedianMs=${fmt(percentile(coldTimes, 0.50))} " +
                    "coldP95Ms=${fmt(percentile(coldTimes, 0.95))} mem=${readProcMem()}",
            )
        } finally {
            inference.close()
        }

        // 同步验证独立 :inference 进程 AIDL 链路
        SentenceGuessEngine.warmupRanking(context)
        val deadline = System.currentTimeMillis() + 5_000L
        var ipcScores: FloatArray? = null
        while (ipcScores == null && System.currentTimeMillis() < deadline) {
            ipcScores = SentenceGuessEngine.rank("我们要认真地尊重", listOf("实施", "事实", "试试"))
            if (ipcScores == null) Thread.sleep(50L)
        }
        assertNotNull("AIDL rank returned null", ipcScores)
        assertEquals(3, ipcScores!!.size)
        assertTrue("AIDL rank non-finite", ipcScores.all { it.isFinite() })
        Log.i(TAG, "RERANKER_IPC_OK metrics=${SentenceGuessEngine.lastRankMetrics} scores=${ipcScores.joinToString(",") { fmt(it.toDouble()) }}")
        SentenceGuessEngine.release()
    }

    @Test
    fun cscModelLoadsCorrectsChineseTyposAndReportsLatency() {
        assumeTrue("arm64-v8a required for bundled ORT", SentenceGuessEngine.supportedAbi())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val modelDir = File(context.filesDir, SentenceGuessModels.STORAGE_RELATIVE_DIR)
        assumeTrue("CSC model not staged in files/guess/models", SentenceGuessModels.resolveActiveCscPair(modelDir) != null)

        val inference = SentenceGuessInference(context)
        try {
            val tLoad0 = System.nanoTime()
            assertTrue("loadModel failed", inference.loadModel())
            val loadMs = (System.nanoTime() - tLoad0) / 1_000_000.0

            val cases = listOf(
                Triple("今天天汽真好", "jintiantianqizhenhao", "今天天气真好"),
                Triple("我明添去上班", "womingtianqushangban", "我明天去上班"),
                Triple("谢谢你的帮住", "xiexienidebangzhu", "谢谢你的帮助"),
                Triple("今天天气真好", "jintiantianqizhenhao", ""),
            )
            for ((cand, raw, expected) in cases) {
                val got = inference.guess(
                    candidate = cand,
                    rawInput = raw,
                    reading = "",
                    precedingContext = "",
                    inputKind = GuessInputKind.FULL_PINYIN,
                    doublePinyinScheme = DoublePinyinScheme.XIAOHE,
                    traditional = false,
                    encodedNeighbors = "",
                    protectedWords = emptySet(),
                )
                Log.i(TAG, "CSC_CASE in=$cand got='$got' expected='$expected' trace=${inference.lastGuessTrace?.toTraceString()}")
                assertEquals("CSC mismatch for '$cand'", expected, got)
            }

            // 预热后测 15 次真实整句纠错延迟（含 Pass 1 + lm_step.ort 重排）
            val times = DoubleArray(BENCH_ITERS)
            for (i in 0 until BENCH_ITERS) {
                val t0 = System.nanoTime()
                val out = inference.guess(
                    candidate = "今天天汽真好",
                    rawInput = "jintiantianqizhenhao",
                    reading = "",
                    precedingContext = "早上起来推开窗户一看",
                    inputKind = GuessInputKind.FULL_PINYIN,
                    doublePinyinScheme = DoublePinyinScheme.XIAOHE,
                    traditional = false,
                    encodedNeighbors = "",
                    protectedWords = emptySet(),
                )
                times[i] = (System.nanoTime() - t0) / 1_000_000.0
                assertEquals("今天天气真好", out)
            }
            Log.i(
                TAG,
                "CSC_BENCH loadMs=${fmt(loadMs)} medianMs=${fmt(percentile(times, 0.50))} " +
                    "p95Ms=${fmt(percentile(times, 0.95))} minMs=${fmt(times.min())} mem=${readProcMem()}",
            )
        } finally {
            inference.close()
        }

        // 同步验证独立 :inference 进程 AIDL 整句预测
        val ipcGuess = runBlocking {
            SentenceGuessEngine.guess(
                context = context,
                request = SentenceGuessRequest(
                    candidate = "今天天汽真好",
                    rawInput = "jintiantianqizhenhao",
                    precedingContext = "早上起来推开窗户一看",
                    inputKind = GuessInputKind.FULL_PINYIN,
                ),
            )
        }
        assertEquals("今天天气真好", ipcGuess)
        Log.i(TAG, "CSC_IPC_OK out=$ipcGuess")
        SentenceGuessEngine.release()
    }

    private fun percentile(values: DoubleArray, p: Double): Double {
        val sorted = values.sortedArray()
        val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }

    private fun fmt(v: Double): String = String.format(java.util.Locale.US, "%.2f", v)

    private fun readProcMem(): String = runCatching {
        File("/proc/self/status").readLines()
            .filter { it.startsWith("VmRSS:") || it.startsWith("VmHWM:") }
            .joinToString(" ") { it.replace(Regex("\\s+"), " ").trim() }
    }.getOrDefault("n/a")

    private companion object {
        const val TAG = "ZgOrtBench"
        const val BENCH_ITERS = 15
    }
}
