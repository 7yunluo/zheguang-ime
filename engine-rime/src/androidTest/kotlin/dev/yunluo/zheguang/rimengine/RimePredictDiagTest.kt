// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yunluo.zheguang.engine.CandidateOrder
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 验证 predict.db 与 predictor 插件：上屏一个词之后能取到下一词的联想候选。
 *
 * 结果用 `PREDICT[` 打到 stdout，跑法：
 * `./gradlew :engine-rime:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=dev.yunluo.zheguang.rimengine.RimePredictDiagTest`
 */
@RunWith(AndroidJUnit4::class)
class RimePredictDiagTest {

    private fun engine(): RimeEngine {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = RimeEngine.createOrNull(context) ?: error("engine null：${RimeEngine.lastFailure}")
        assertTrue("应能切到全拼方案", engine.switchSchema("zheguang_pinyin"))
        return engine
    }

    /** 组字上屏，让 rime 拿到这次提交。 */
    private fun commit(engine: RimeEngine, input: String, word: String) {
        val candidates = engine.candidates(input)
        println("PREDICT[candidates $input] ${candidates.take(8)}")
        engine.selectCandidate(word, input)
    }

    @Test
    fun predictionsFollowCommit() {
        val engine = engine()
        engine.setPredictionEnabled(true)
        commit(engine, "zhongguo", "中国")

        val predictions = engine.predictions()
        println("PREDICT[中国] n=${predictions.size} $predictions")
        assertTrue("上屏「中国」后应有联想候选：$predictions", predictions.isNotEmpty())
        // 表情由 simplifier@emoji 补在前面那个词后面，服务侧会把它们摘掉
        println("PREDICT[中国] emoji=${predictions.filter { CandidateOrder.isEmoji(it) }}")

        // 选一条联想词，模拟服务里的「空格上屏第一条」
        val first = predictions.first()
        val committed = engine.selectPrediction(first)
        println("PREDICT[select '$first'] '$committed'")
        assertTrue("联想上屏的文本应与候选一致：$committed vs $first", committed == first)
        assertNotNull("联想上屏后应还能接着联想", engine.predictions())
    }

    @Test
    fun switchingOffClearsPredictions() {
        val engine = engine()
        engine.setPredictionEnabled(true)
        commit(engine, "women", "我们")
        assertTrue("开关打开时应有联想", engine.predictions().isNotEmpty())

        engine.setPredictionEnabled(false)
        val off = engine.predictions()
        println("PREDICT[off] $off")
        assertTrue("关掉开关后不该有联想：$off", off.isEmpty())
    }
}
