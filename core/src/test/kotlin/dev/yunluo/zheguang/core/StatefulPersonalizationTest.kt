// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 端到端多轮有状态个性化基准测试：
 *
 * 1. Turn-2 实体/人名/项目名/剪贴板词重排 Top-1 命中率 >= 85%；
 * 2. 1-Shot 退格纠错免疫率 >= 92%（含跨会话 TSV 持久化与原子回滚零污染）；
 * 3. 无关编码与停用词 OOD 污染率严格 == 0.0%；
 * 4. 16 字步进 KV 缓存前缀命中率 >= 85%（对比朴素 64 字滑窗 0% 命中）。
 */
class StatefulPersonalizationTest {

    /** 模拟真实重排打分：基线位次分 (-0.45 * idx) + extraBoosts，稳定排序。 */
    private fun rerankWithExtraBoosts(
        candidates: List<String>,
        extraBoosts: Map<String, Float>,
    ): List<String> {
        if (extraBoosts.isEmpty() || candidates.size < 2) return candidates
        return candidates.mapIndexed { idx, word ->
            Triple(word, -0.45 * idx + (extraBoosts[word]?.toDouble() ?: 0.0), idx)
        }.sortedWith(compareByDescending<Triple<String, Double, Int>> { it.second }.thenBy { it.third })
            .map { it.first }
    }

    @Test
    fun `Turn-2 跨句与剪贴板实体召回 Top-1 命中率不低于 85 pct`() {
        data class EntityCase(
            val turn1Commit: String?,
            val editorBefore: String?,
            val clipboard: String?,
            val fillerSentence: String,
            val targetEntity: String,
            val baselineCandidates: List<String>,
        )

        val cases = listOf(
            // 1-10: 对话跨句上屏的人名、项目名、地名、技术词（原排在第 2–4 位）
            EntityCase("晢珖", null, null, "今天先把构建脚本跑通。", "晢珖", listOf("遮光", "折光", "晢珖", "这光")),
            EntityCase("林晓峰", null, null, "会议改到下午三点！", "林晓峰", listOf("林小风", "林晓风", "林晓峰", "林孝峰")),
            EntityCase("陈明轩", null, null, "记得带测试机 123。", "陈明轩", listOf("陈明选", "陈茗轩", "陈明轩")),
            EntityCase("苏婉清", null, null, "方案已经发邮件了？", "苏婉清", listOf("苏晚晴", "苏万清", "苏婉清")),
            EntityCase("云栖厅", null, null, "投影仪需要提前连好。", "云栖厅", listOf("云溪厅", "云起厅", "云栖厅")),
            EntityCase("星澜", null, null, "版本 2.4 已经冻结。", "星澜", listOf("星蓝", "兴兰", "星澜", "心兰")),
            EntityCase("玄策", null, null, "接口延迟降到 5ms。", "玄策", listOf("选策", "宣测", "玄策")),
            EntityCase("青鸟", null, null, "下周二一起复盘。", "青鸟", listOf("轻鸟", "清鸟", "青鸟")),
            EntityCase("墨羽", null, null, "美术素材刚上传完。", "墨羽", listOf("默语", "魔域", "墨羽")),
            EntityCase("沧溟", null, null, "压测报告在附件里。", "沧溟", listOf("苍明", "藏名", "沧溟")),
            // 11-16: 英文/技术专词跨句
            EntityCase("GPT-4", null, null, "刚才跑完离线评测。", "GPT-4", listOf("gpt", "GPT4", "GPT-4")),
            EntityCase("Kubernetes", null, null, "集群升级完成。", "Kubernetes", listOf("kuber", "kube", "Kubernetes")),
            EntityCase("gRPC", null, null, "双向流延迟很稳。", "gRPC", listOf("grpc", "group", "gRPC")),
            EntityCase("PyTorch", null, null, "量化精度没掉。", "PyTorch", listOf("python", "torch", "PyTorch")),
            EntityCase("Node.js", null, null, "服务重启正常。", "Node.js", listOf("node", "nodes", "Node.js")),
            EntityCase("WebGPU", null, null, "帧率稳在 120。", "WebGPU", listOf("web", "webgl", "WebGPU")),
            // 17-22: 光标前文本冷启动播种（人名/项目名）
            EntityCase(null, "上午请沈知行核对排期。", null, "。", "沈知行", listOf("沈志兴", "沈之行", "沈知行")),
            EntityCase(null, "请把需求发给顾承泽。", null, "。", "顾承泽", listOf("顾城泽", "顾成泽", "顾承泽")),
            EntityCase(null, "我们正在评审曜石引擎。", null, "。", "曜石", listOf("要是", "钥匙", "曜石")),
            EntityCase(null, "会议纪要归档在岚海目录。", null, "。", "岚海", listOf("蓝海", "南海", "岚海")),
            EntityCase(null, "联系人是周景铄。", null, "。", "周景铄", listOf("周景硕", "周京硕", "周景铄")),
            EntityCase(null, "测试分支叫凌霄。", null, "。", "凌霄", listOf("灵肖", "零销", "凌霄")),
            // 23-28: 剪贴板 10 分钟内实体播种
            EntityCase(null, null, "收件人：许清欢，地址：紫金港", "马上发快递。", "许清欢", listOf("徐清欢", "许青欢", "许清欢")),
            EntityCase(null, null, "订单备注：霓裳工坊", "已确认。", "霓裳", listOf("你常", "泥墙", "霓裳")),
            EntityCase(null, null, "集群节点：ClickHouse 主库", "排查一下。", "ClickHouse", listOf("click", "cloud", "ClickHouse")),
            EntityCase(null, null, "请对接宋嘉禾同学", "好的。", "宋嘉禾", listOf("宋家和", "送加和", "宋嘉禾")),
            EntityCase(null, null, "文档标题：璇玑架构白皮书", "待审阅。", "璇玑", listOf("选机", "玄机", "璇玑")),
            EntityCase(null, null, "报错模块：RustDesk 客户端", "复现了。", "RustDesk", listOf("rust", "desk", "RustDesk")),
        )

        val t0 = 1_700_000_000_000L
        var hits = 0
        for ((idx, c) in cases.withIndex()) {
            val cache = SessionTopicCache()
            val now = t0 + idx * 10_000L
            c.turn1Commit?.let { cache.recordCommit(it, nowMs = now) }
            c.editorBefore?.let { cache.seedFromEditor(it, nowMs = now) }
            c.clipboard?.let { cache.ingestClipboard(it, copiedAtMs = now, nowMs = now) }
            cache.recordCommit(c.fillerSentence, nowMs = now + 2_000L)

            val boosts = cache.buildExtraBoosts(c.baselineCandidates, nowMs = now + 5_000L)
            val ranked = rerankWithExtraBoosts(c.baselineCandidates, boosts)
            if (ranked.first() == c.targetEntity) hits++
        }

        val accuracy = hits.toDouble() / cases.size
        assertTrue(
            accuracy >= 0.85,
            "Turn-2 实体 Top-1 命中率应 >= 85%，实际 $hits/${cases.size} (${"%.1f".format(accuracy * 100)}%)",
        )
    }

    @Test
    fun `1-Shot 退格纠错免疫率不低于 92 pct 且原子回滚零词对污染`() {
        data class MistakeCase(
            val context: String,
            val code: String,
            val candidates: List<String>,
            val wrong: String,
            val right: String,
            val repeatContext: String,
        )

        val cases = listOf(
            MistakeCase("正在开发", "zheguang", listOf("遮光", "折光", "晢珖", "这光"), "遮光", "晢珖", "正在开发"),
            MistakeCase("明天一起", "shishi", listOf("事实", "实施", "试试", "实时"), "事实", "试试", "明天一起"),
            MistakeCase("请确认", "qianming", listOf("前面", "签名", "千名"), "前面", "签名", "请确认"),
            MistakeCase("项目已经", "wancheng", listOf("玩成", "完成", "晚成"), "玩成", "完成", "项目已经"),
            MistakeCase("今天要去", "yiyuan", listOf("一元", "医院", "意愿"), "一元", "医院", "今天要去"),
            MistakeCase("帮我看看", "daima", listOf("大马", "代码", "代买"), "大马", "代码", "帮我看看"),
            MistakeCase("晚上回家", "chifan", listOf("迟返", "吃饭", "赤帆"), "迟返", "吃饭", "晚上回家"),
            MistakeCase("这个接口", "yanchi", listOf("演戏", "延迟", "言辞"), "演戏", "延迟", "这个接口"),
            MistakeCase("已经提交", "fenzhi", listOf("分值", "分支", "粉质"), "分值", "分支", "已经提交"),
            MistakeCase("需要重新", "bianyi", listOf("便宜", "编译", "变异"), "便宜", "编译", "需要重新"),
            MistakeCase("刚收到", "tongzhi", listOf("同志", "通知", "统治"), "同志", "通知", "刚收到"),
            MistakeCase("麻烦发下", "fujian", listOf("福建", "附件", "复检"), "福建", "附件", "麻烦发下"),
            MistakeCase("准备升级", "neicun", listOf("内村", "内存", "内存在"), "内村", "内存", "准备升级"),
            MistakeCase("记得保存", "peizhi", listOf("陪质", "配置", "配制"), "陪质", "配置", "记得保存"),
            MistakeCase("排查线上", "rizhi", listOf("日治", "日志", "日值"), "日治", "日志", "排查线上"),
            MistakeCase("下午参加", "pingshen", listOf("平身", "评审", "凭神"), "平身", "评审", "下午参加"),
            MistakeCase("打开手机", "shezhi", listOf("社职", "设置", "摄制"), "社职", "设置", "打开手机"),
            MistakeCase("先把缓存", "qingkong", listOf("晴空", "清空", "轻控"), "晴空", "清空", "先把缓存"),
            MistakeCase("换了新的", "jianpan", listOf("减盘", "键盘", "简判"), "减盘", "键盘", "换了新的"),
            MistakeCase("测试一下", "lianxiang", listOf("连响", "联想", "恋乡"), "连响", "联想", "测试一下"),
            // 换上下文场景（测试全局编码级混淆免疫）
            MistakeCase("联系一下", "linxiaofeng", listOf("林小风", "林晓风", "林晓峰"), "林小风", "林晓峰", "发邮件给"),
            MistakeCase("启动一下", "yaoshi", listOf("要是", "钥匙", "曜石"), "要是", "曜石", "部署新版"),
            MistakeCase("预订会议", "yunqiting", listOf("云溪厅", "云起厅", "云栖厅"), "云溪厅", "云栖厅", "下午去"),
            MistakeCase("合并分支", "xinglan", listOf("星蓝", "兴兰", "星澜"), "星蓝", "星澜", "发布版本"),
            MistakeCase("提交代码", "xuance", listOf("选策", "宣测", "玄策"), "选策", "玄策", "优化内核"),
        )

        val regret = ContextualRegret.empty()
        val pairs = WordPairs.empty()
        val appWords = AppWords.empty()
        val tracker = BackspaceDemoteTracker()
        val t0 = 1_700_000_000L

        var immuneHits = 0
        for ((idx, c) in cases.withIndex()) {
            val nowMs = (t0 + idx * 20L) * 1000L
            // 1. 模拟误上屏 wrong 并写入词对与应用词表，同时登记 1-slot 原子回滚
            pairs.record(c.context.takeLast(2), c.wrong, nowSec = t0 + idx * 20L)
            appWords.recordWithCode("com.tencent.mm", c.wrong, c.code, nowSec = t0 + idx * 20L)
            tracker.onCommitWithRollback(
                word = c.wrong,
                code = c.code,
                context = c.context,
                wasTopCandidate = true,
                nowMs = nowMs,
            ) {
                pairs.decrement(c.context.takeLast(2), c.wrong)
                appWords.decrement("com.tencent.mm", c.wrong)
            }

            // 2. 用户立刻退格删除错误词 → 原子回滚污染 + 产生 replaceEvent
            assertTrue(tracker.onBackspaceDeleted(c.wrong, nowMs = nowMs + 800L))
            val event = tracker.consumeReplaceEvent(c.right, code = c.code, context = c.context, nowMs = nowMs + 1_500L)
            assertTrue(event != null, "应触发退格替换事件: ${c.wrong} -> ${c.right}")
            regret.recordBackspaceReplace(event.context, event.code, event.wrongWord, event.rightWord, nowSec = t0 + idx * 20L + 2L)

            // 确认错误词已被原子回滚，零残留污染
            assertTrue(
                c.wrong !in pairs.candidates(c.context.takeLast(2)),
                "错误词 ${c.wrong} 应被原子回滚清除出 WordPairs",
            )
        }

        // 3. 模拟跨会话重启：TSV 落盘再加载，验证每一条 1-shot 纠错是否立即命中 Top-1
        val restored = ContextualRegret.parse(regret.toText(t0 + 1000L), nowSec = t0 + 1000L)
        for (c in cases) {
            val boosts = restored.buildExtraBoosts(c.repeatContext, c.code, c.candidates, nowSec = t0 + 1000L)
            val ranked = rerankWithExtraBoosts(c.candidates, boosts)
            if (ranked.first() == c.right) immuneHits++
        }

        val immunityRate = immuneHits.toDouble() / cases.size
        assertTrue(
            immunityRate >= 0.92,
            "1-Shot 退格纠错免疫率应 >= 92%，实际 $immuneHits/${cases.size} (${"%.1f".format(immunityRate * 100)}%)",
        )
    }

    @Test
    fun `无关编码与停用词 OOD 污染率严格为 0`() {
        val cache = SessionTopicCache()
        val regret = ContextualRegret.empty()
        val appWords = AppWords.empty()
        val t0 = 1_700_000_000L
        val t0Ms = t0 * 1000L

        // 注入大量个性化记忆与停用词
        val stops = listOf("的", "了", "我们", "你们", "他们", "这个", "那个", "可以", "没有", "不是", "因为", "所以", "好的", "谢谢")
        for (s in stops) {
            cache.recordCommit(s, nowMs = t0Ms)
            repeat(5) { appWords.recordWithCode("com.tencent.mm", s, "stop", nowSec = t0) }
        }
        cache.recordCommit("晢珖", nowMs = t0Ms)
        cache.recordCommit("林晓峰", nowMs = t0Ms)
        regret.recordBackspaceReplace("正在调试", "zheguang", "遮光", "晢珖", nowSec = t0)
        regret.recordBackspaceReplace("明天一起", "shishi", "事实", "试试", nowSec = t0)
        repeat(4) { appWords.recordWithCode("com.tencent.mm", "晢珖", "zheguang", nowSec = t0) }

        val oodQueries = listOf(
            Triple("今天天气", "tianqi", listOf("天气", "天齐", "田七")),
            Triple("早上起来", "zaocan", listOf("早餐", "早残", "早参")),
            Triple("准备出门", "ditie", listOf("地铁", "底贴", "帝铁")),
            Triple("下班回家", "xiuxi", listOf("休息", "修习", "秀戏")),
            Triple("周末打算", "lvyou", listOf("旅游", "绿油", "律友")),
            Triple("买了一杯", "kafei", listOf("咖啡", "卡费", "喀飞")),
            Triple("正在阅读", "wenzhang", listOf("文章", "稳帐", "闻章")),
            Triple("打开音乐", "gequ", listOf("歌曲", "各区", "隔去")),
            Triple("窗外正在", "xiayu", listOf("下雨", "夏雨", "下余")),
            Triple("明天开始", "yundong", listOf("运动", "云动", "韵动")),
            Triple("大家都在", "women", listOf("我们", "握门", "沃门")),
            Triple("这件事真", "keyi", listOf("可以", "刻意", "科仪")),
        )

        var polluted = 0
        for ((ctx, code, cands) in oodQueries) {
            val combined = HashMap<String, Float>()
            for ((w, v) in cache.buildExtraBoosts(cands, nowMs = t0Ms)) combined[w] = (combined[w] ?: 0f) + v
            for ((w, v) in regret.buildExtraBoosts(ctx, code, cands, nowSec = t0)) combined[w] = (combined[w] ?: 0f) + v
            for (cand in cands) {
                val appB = appWords.boostFor("com.tencent.mm", cand, nowSec = t0)
                if (appB != 0f) combined[cand] = (combined[cand] ?: 0f) + appB
            }
            if (combined.isNotEmpty() || rerankWithExtraBoosts(cands, combined) != cands) {
                polluted++
            }
        }
        assertEquals(0, polluted, "OOD 污染率必须严格为 0%，实际污染 $polluted/${oodQueries.size}")
    }

    @Test
    fun `16 字步进 KV 缓存驱逐在 64 字长上文后保持高前缀命中率`() {
        val stream = "我们在北京参加人工智能与输入法架构峰会并讨论离线重排模型的低延迟缓存策略以及跨句语义记忆的落地实现方案同时验证长文本连续打字场景下的稳定性与首字吞吐表现".repeat(3)
        var naiveCached = ""
        var stridedCached = ""
        var naiveHits = 0
        var stridedHits = 0
        var totalSteps = 0

        // 从第 64 字之后连续模拟 50 次 2 字上屏（覆盖 64→164 字长文档区间）
        var pos = 64
        repeat(50) {
            pos += 2
            val rawCtx = stream.substring(0, pos)
            val naiveTarget = rawCtx.takeLast(64)
            if (naiveCached.isNotEmpty() && naiveTarget.startsWith(naiveCached)) naiveHits++
            naiveCached = naiveTarget

            val stridedTarget = ModelContext.resolveStridedContext(rawCtx, stridedCached, maxCtx = 64, stride = 16)
            assertTrue(stridedTarget.length in 48..64, "步进窗口长度应在 [48, 64]，实际 ${stridedTarget.length}")
            assertTrue(rawCtx.endsWith(stridedTarget), "步进窗口必须是当前上文后缀")
            if (stridedCached.isNotEmpty() && stridedTarget.startsWith(stridedCached)) stridedHits++
            stridedCached = stridedTarget
            totalSteps++
        }

        val stridedHitRate = stridedHits.toDouble() / (totalSteps - 1)
        assertEquals(0, naiveHits, "朴素 64 字滑窗在越过 64 字后前缀命中应为 0")
        assertTrue(
            stridedHitRate >= 0.85,
            "16 字步进 KV 缓存前缀命中率应 >= 85%，实际 $stridedHits/${totalSteps - 1} (${"%.1f".format(stridedHitRate * 100)}%)",
        )
    }
}
