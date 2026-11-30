// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 验证长按删除自造词时走的用户词库通道：推一条词能出候选，删掉就不出。 */
@RunWith(AndroidJUnit4::class)
class UserWordDeleteSmokeTest {

    @Test
    fun deletingAMadeUpWordDropsItFromCandidates() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = RimeEngine.createOrNull(context) ?: error("engine null：${RimeEngine.lastFailure}")
        try {
            engine.setEmojiEnabled(false)
            engine.setTraditionalEnabled(false)
            engine.setLearningEnabled(true)
            assertTrue("应能切到 zheguang_pinyin", engine.switchSchema("zheguang_pinyin"))
            // 「词测」不在词库里：按生产路径写进用户词库通道，rime 才会给出这条候选
            val entry = RimePhraseTable.Entry("词测", listOf("ci", "ce"), 3)
            assertTrue("推用户词应成功", engine.syncUserWords(listOf(entry)) > 0)
            engine.reset()
            val learned = engine.candidatesAll("cice")
            assertTrue("推入后应有 词测：${learned.take(12)}", learned.contains("词测"))

            assertTrue("删除应写进删除标记", engine.deleteUserWords("词测", listOf(entry)) > 0)
            engine.reset()
            val after = engine.candidatesAll("cice")
            assertFalse("删除后不该再有 词测：${after.take(12)}", after.contains("词测"))
        } finally {
            engine.close()
        }
    }
}
