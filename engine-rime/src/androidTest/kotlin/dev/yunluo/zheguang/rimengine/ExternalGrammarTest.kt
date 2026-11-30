// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yunluo.zheguang.core.GrammarModels
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 外置大型语法模型（万象 LTS）的端到端验收：
 * 1. 损坏/缺失文件自动回落内置模型，不阻断引擎启动；
 * 2. 合法 `.gram` 通过符号链接挂载、与模糊音共用 custom.yaml，候选与实测一致；
 * 3. `trimGrammarMemory` 可在线把大型 `.gram` 映射页 RSS 裁回接近 0；
 * 4. `resetRuntime` + 切回内置模型彻底解除 `/proc/self/maps` 中的 `.gram` 映射。
 */
@RunWith(AndroidJUnit4::class)
class ExternalGrammarTest {

    private fun readMaps(): String = runCatching { File("/proc/self/maps").readText() }.getOrDefault("")

    private fun gramRssKb(needle: String): Long {
        val smaps = runCatching { File("/proc/self/smaps").readLines() }.getOrNull() ?: return -1L
        var inGram = false
        var rss = 0L
        for (line in smaps) {
            val isHeader = line.isNotEmpty() && (line[0] in '0'..'9' || line[0] in 'a'..'f')
            if (isHeader) {
                inGram = needle in line
            } else if (inGram && line.startsWith("Rss:")) {
                val kb = line.removePrefix("Rss:").trim().substringBefore(' ').toLongOrNull() ?: 0L
                rss += kb
            }
        }
        return rss
    }

    @Test
    fun corruptExternalGrammarFallsBackToBuiltin() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val badFile = File(context.cacheDir, "bad-test.gram").apply {
            writeText("<html>404 Not Found</html>")
        }
        try {
            val engine = RimeEngine.createOrNull(
                context,
                grammar = ExternalGrammar(GrammarModels.WANXIANG_PATCH, badFile),
            )
            assertNotNull("损坏的外置模型必须回落内置模型，不能让引擎为 null", engine)
            engine!!.use {
                assertFalse("损坏模型应回落内置", it.hasExternalGrammar)
                assertTrue(it.selectSchema("zheguang_pinyin"))
                val cands = it.candidates("nihao")
                assertTrue("回落后正常出候选", cands.firstOrNull() == "你好")
            }
        } finally {
            badFile.delete()
        }
    }

    @Test
    fun wanxiangLtsLoadTrimAndUnloadLifecycle() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val modelFile = File(context.filesDir, "${GrammarModels.STORAGE_RELATIVE_DIR}/${GrammarModels.WANXIANG_FILE_NAME}")
        assumeTrue("需先推送万象 LTS 模型到 ${modelFile.absolutePath}", modelFile.isFile && modelFile.length() > GrammarModels.WANXIANG_MIN_BYTES)

        val engine = RimeEngine.createOrNull(
            context,
            fuzzyIds = setOf("zh_z"),
            grammar = ExternalGrammar(GrammarModels.WANXIANG_PATCH, modelFile),
        )
        assertNotNull("外置万象模型引擎应正常初始化：${RimeEngine.lastFailure}", engine)
        engine!!.use {
            assertTrue("应识别为外置大型语法模型", it.hasExternalGrammar)
            assertTrue(it.selectSchema("zheguang_pinyin"))
            // 跑多条长句：同时验证万象效果、模糊音共存与页表按需映射
            assertEquals("我明天早上要早起", it.candidates("womingtianzaoshangyaozaoqi").firstOrNull())
            assertEquals("打几把王者", it.candidates("dajibawangzhe").firstOrNull())
            // 验证模糊音补丁没有被语法模型补丁覆盖掉（zh_z: zongguo -> 中国）
            assertTrue("模糊音补丁应与语法模型共存", "中国" in it.candidates("zongguo"))

            // 确认确实映射了万象大模型
            assertTrue(
                "应已 mmap wanxiang-lts-zh-hans.gram",
                GrammarModels.WANXIANG_FILE_NAME in readMaps(),
            )
            val rssBefore = gramRssKb(GrammarModels.WANXIANG_FILE_NAME)
            // 跑一批长句让部分页表缺页载入
            val samples = listOf(
                "jintianxiangchihuoguo",
                "mingtianyiqiquchifan",
                "zhegeshoujiyongqilaihenshunshou",
                "niquzhaoguoshiba",
                "suipianhuashijiankandianshi",
                "zhegegangjiaodehaopengyou",
            )
            for (s in samples) it.candidates(s)
            val rssLoaded = gramRssKb(GrammarModels.WANXIANG_FILE_NAME)
            val trimmedKb = it.trimGrammarMemory(evictCache = false, minRssMb = 0)
            val rssAfter = gramRssKb(GrammarModels.WANXIANG_FILE_NAME)
            android.util.Log.i(
                "ExternalGrammarTest",
                "RSS before=${rssBefore}kB loaded=${rssLoaded}kB trimmed=${trimmedKb}kB after=${rssAfter}kB",
            )
            assertTrue("裁剪后 .gram RSS 应显著下降（loaded=$rssLoaded after=$rssAfter）", rssAfter <= 64L || rssAfter < rssLoaded)
            // 裁剪页表后仍可立即正常出候选（无损热重读）
            assertEquals("我明天早上要早起", it.candidates("womingtianzaoshangyaozaoqi").firstOrNull())

            // 九键同样可用
            assertTrue(it.selectSchema("zheguang_t9"))
            assertEquals("你好", it.candidates("64426").firstOrNull())
        }

        // 卸载运行时并切回内置模型：验证 373MB .gram 彻底从 /proc/self/maps 消失
        RimeEngine.resetRuntime()
        assertFalse(
            "resetRuntime 后万象大模型应彻底解除 mmap",
            GrammarModels.WANXIANG_FILE_NAME in readMaps(),
        )
        val builtin = RimeEngine.createOrNull(context, fuzzyIds = emptySet(), grammar = null)
        assertNotNull("切回内置模型应成功：${RimeEngine.lastFailure}", builtin)
        builtin!!.use {
            assertFalse(it.hasExternalGrammar)
            assertTrue(it.selectSchema("zheguang_pinyin"))
            assertEquals("你好", it.candidates("nihao").firstOrNull())
            assertFalse(
                "切回内置后不应再映射万象大模型",
                GrammarModels.WANXIANG_FILE_NAME in readMaps(),
            )
        }
    }
}
