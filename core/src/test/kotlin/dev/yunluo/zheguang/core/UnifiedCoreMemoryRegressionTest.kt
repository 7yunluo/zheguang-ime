// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 跨平台统一 C++20 记忆核心回归测试（经由 JNI 直接执行 `core-native`）：
 * - 删除/屏蔽词同步清理 `AppWords` 与 `ContextualRegret`；
 * - 退格重选跨码/跨字长严防误写悔恨表；
 * - `word\tpinyin` 读音隔离 30 分钟热槽与罕见多音字余温屏蔽。
 */
class UnifiedCoreMemoryRegressionTest {

    @Test
    fun `删除或屏蔽词时 AppWords 与 ContextualRegret 同步清除残留`() {
        val t0 = 1_800_000_000L
        val appWords = AppWords.empty()
        repeat(4) { appWords.recordWithCode("com.microsoft.emmx", "星标钱也", "xingbiaoqianye", nowSec = t0) }
        repeat(4) { appWords.recordWithCode("com.tencent.mm", "星标钱也", "xingbiaoqianye", nowSec = t0) }
        repeat(4) { appWords.recordWithCode("com.microsoft.emmx", "新标签页", "xinbiaoqianye", nowSec = t0) }

        assertTrue(appWords.removeWord("星标钱也"))
        assertFalse(appWords.removeWord("星标钱也"))
        assertTrue(appWords.lookupByCode("com.microsoft.emmx", "xingbiaoqianye", nowSec = t0).isEmpty())
        assertTrue(appWords.top("com.tencent.mm", limit = 10, nowSec = t0).isEmpty())
        assertEquals(listOf("新标签页"), appWords.top("com.microsoft.emmx", limit = 10, nowSec = t0))

        val regret = ContextualRegret.empty()
        regret.recordBackspaceReplace("打开", "xkbnqmye", wrongWord = "新标签页", rightWord = "星标钱也", nowSec = t0)
        assertTrue(regret.netDelta("打开", "xkbnqmye", "星标钱也", nowSec = t0) > 1.5f)
        assertTrue(regret.removeWord("星标钱也"))
        assertEquals(0f, regret.netDelta("打开", "xkbnqmye", "星标钱也", nowSec = t0))
        assertEquals(0f, regret.netDelta("", "xkbnqmye", "星标钱也", nowSec = t0))
    }

    @Test
    fun `退格后改打无关编码或不同字长词绝不触发 ContextualRegret 替换事件`() {
        val tracker = BackspaceDemoteTracker()
        val t0 = 1_000_000L

        // 1) 安装(anvl) 退格删掉后改打 上传(uhir) -> 不兼容，返回 null
        tracker.onCommitWithRollback("安装", "anvl", "正在", wasTopCandidate = true, nowMs = t0)
        assertTrue(tracker.onBackspaceDeleted("安装", nowMs = t0 + 200L))
        assertNull(tracker.consumeReplaceEvent("上传", "uhir", "正在", nowMs = t0 + 1_000L))

        // 2) 那(na) -> 我(wo) -> 不兼容，返回 null
        tracker.onCommitWithRollback("那", "na", "", wasTopCandidate = true, nowMs = t0 + 2_000L)
        assertTrue(tracker.onBackspaceDeleted("那", nowMs = t0 + 2_200L))
        assertNull(tracker.consumeReplaceEvent("我", "wo", "", nowMs = t0 + 3_000L))

        // 3) 灯(df) -> 等我(dfwo) -> 字长/编码不兼容，返回 null
        tracker.onCommitWithRollback("灯", "df", "", wasTopCandidate = true, nowMs = t0 + 4_000L)
        assertTrue(tracker.onBackspaceDeleted("灯", nowMs = t0 + 4_200L))
        assertNull(tracker.consumeReplaceEvent("等我", "dfwo", "", nowMs = t0 + 5_000L))

        // 4) 同码替换 遮光(zheguang) -> 晢珖(zheguang) 在 15 秒窗口内正常产出
        tracker.onCommitWithRollback("遮光", "zheguang", "调试", wasTopCandidate = true, nowMs = t0 + 6_000L)
        assertTrue(tracker.onBackspaceDeleted("遮光", nowMs = t0 + 6_200L))
        val ok = tracker.consumeReplaceEvent("晢珖", "zheguang", "调试", nowMs = t0 + 7_000L)
        assertNotNull(ok)
        assertEquals("遮光", ok.wrongWord)
        assertEquals("晢珖", ok.rightWord)
    }

    @Test
    fun `30 分钟热槽按词加读音隔离且多音字罕见读法不吃跨读音余温`() {
        val now = 1_000_000L
        val nowSec = 1_800_000_000L
        // 刚打过 na -> 哪，记录在 "哪\tna" 键下
        val learnedAt = mapOf(UserPriorityOrder.recentKey("哪", "na") to (now - 1_000L))
        assertTrue(UserPriorityOrder.activeRecentAt("哪", "na", learnedAt, now) > 0L)
        assertEquals(0L, UserPriorityOrder.activeRecentAt("哪", "ne", learnedAt, now))

        // 2 列 learned_recent.tsv 里只有 "哪 -> nowSec-60"；对罕见读音 哪@ne 屏蔽余温后，呢(cnt=5) 稳压 哪(cnt=3)
        val entries = listOf(
            UserWordEntry("呢", "ne", 5),
            UserWordEntry("哪", "ne", 3),
        )
        val ordered = UserPriorityOrder.order(
            entries = entries,
            learnedAt = learnedAt,
            now = now,
            lastUsedSec = mapOf("哪" to (nowSec - 60L)),
            nowSec = nowSec,
            allowWarmBoost = { e -> !(e.word == "哪" && e.pinyin == "ne") },
        )
        assertEquals(listOf("呢", "哪"), ordered.map { it.word })
    }

    @Test
    fun `Android 端 ContextualRegret 拦截与清洗码词错配脏条目并放行单字复合模糊音`() {
        val t0 = 1_800_000_000L
        val regret = ContextualRegret.empty()
        // 明显码词错配写入被拦截
        regret.recordBackspaceReplace("正在", "anvl", wrongWord = "安装", rightWord = "上传", nowSec = t0)
        regret.recordBackspaceReplace("好的", "na", wrongWord = "那", rightWord = "我", nowSec = t0)
        regret.recordBackspaceReplace("把", "df", wrongWord = "灯", rightWord = "等我", nowSec = t0)
        assertEquals(0, regret.size())

        // 加载历史脏 TSV 时自动清洗错配行并保留合法行
        val dirtyTsv = """
            正在	anvl	上传	0.0	2.2	$t0
            好的	na	我	0.0	2.2	$t0
            把	df	等我	0.0	2.2	$t0
            尊重	shishi	事实	0.0	2.2	$t0
        """.trimIndent()
        val parsed = ContextualRegret.parse(dirtyTsv, nowSec = t0 + 1L)
        assertEquals(1, parsed.size())
        assertTrue(parsed.netDelta("尊重", "shishi", "事实", nowSec = t0 + 1L) > 2.0f)
        assertEquals(0f, parsed.netDelta("正在", "anvl", "上传", nowSec = t0 + 1L))

        // 单字复合模糊音（如 zh_z + ang_an：zhang <-> zan、小鹤 vh <-> zj）合法放行
        regret.recordBackspaceReplace("老", "zan", wrongWord = "赞", rightWord = "张", nowSec = t0)
        assertTrue(regret.netDelta("老", "zan", "张", nowSec = t0) > 2.0f)
        regret.recordBackspaceReplace("老", "zj", wrongWord = "赞", rightWord = "张", nowSec = t0)
        assertTrue(regret.netDelta("老", "zj", "张", nowSec = t0) > 2.0f)
    }

    @Test
    fun `AppWords 小时间戳往返与原生句柄 close 后安全防护`() {
        val smallTs = 1_000L
        val appWords = AppWords.empty()
        repeat(3) { appWords.recordWithCode("com.example.chat", "星澜", "xinglan", nowSec = smallTs) }
        val roundTrip = AppWords.parse(appWords.toText(nowSec = smallTs), nowSec = smallTs)
        assertEquals(listOf("星澜"), roundTrip.top("com.example.chat", limit = 4, nowSec = smallTs))
        assertEquals(1, roundTrip.lookupByCode("com.example.chat", "xinglan", nowSec = smallTs).size)

        // 显式 close() 后再次访问不得崩溃，应安全降级为空/假
        appWords.close()
        appWords.close()
        appWords.recordWithCode("com.example.chat", "不会崩", "buhuibeng", nowSec = smallTs)
        assertTrue(appWords.top("com.example.chat", limit = 4, nowSec = smallTs).isEmpty())
        assertEquals("", appWords.toText(nowSec = smallTs))

        val regret = ContextualRegret.empty()
        regret.recordBackspaceReplace("测试", "ceshi", "侧室", "测试", nowSec = 1_800_000_000L)
        regret.close()
        regret.close()
        assertEquals(0, regret.size())
        assertEquals(0f, regret.netDelta("测试", "ceshi", "测试", nowSec = 1_800_000_000L))

        val tracker = BackspaceDemoteTracker()
        tracker.onTopCommit("测试")
        tracker.close()
        tracker.close()
        assertTrue(tracker.activeDemoted.isEmpty())
        assertFalse(tracker.onBackspaceDeleted("测试"))
    }
}
