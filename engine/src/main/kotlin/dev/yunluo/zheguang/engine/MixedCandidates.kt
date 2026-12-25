// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.Syllables
import kotlin.math.ln


/**
 * 中英混输的摆放参数（概率化中英竞争模型）。
 *
 * @param pinyinValid 整串输入能不能切成当前输入方案的合法拼音；九键不看这一项
 * @param learnedWords 本机自学习的英文词集合（精确词面）
 * @param inputKind 当前输入方案（全拼/双拼/九键），决定 [MixedCandidates.looksLikePinyin] 的判定规则
 * @param doublePinyinScheme 双拼方案（小鹤/自然码/微软）
 * @param hasWholeDictHit 中文候选首条是否为 Rime 整词词典命中（false 表示仅简拼或拆字拼凑）
 * @param cnDictWeight 中文首选的词典权重（>0 时参与概率化中英似然对比）
 * @param englishSceneBonus 当前宿主场景英文倾向加分（如 IDE/终端/地址栏为正，纯中文聊天为 0）
 * @param englishWeightOf 可选的英文词典权重查询器，用于精准比较英文与中文似然
 */
data class MixedContext(
    val pinyinValid: Boolean = true,
    val learnedWords: Set<String> = emptySet(),
    val inputKind: GuessInputKind = GuessInputKind.FULL_PINYIN,
    val doublePinyinScheme: DoublePinyinScheme = DoublePinyinScheme.XIAOHE,
    val hasWholeDictHit: Boolean = true,
    val cnDictWeight: Long = 0L,
    val englishSceneBonus: Double = 0.0,
    val englishWeightOf: ((String) -> Int)? = null,
)

/**
 * 中英混输：基于概率化中英似然竞争把含字母的候选（英文词、技术缩写与中英混词）合理摆回中文候选栏。
 *
 * - 彻底取消 4 字母短英文流放到 32 位以后的规则，精确英文永远排在前缀补全之前；
 * - 无中文整词命中或英文似然胜过中文时，精确英文/技术词可进入第 1 位；
 * - 合法拼音/双拼撞码的高价值英文技术词（如 `cache`/`data`/`demo`/`time`/`api`/`cuda`/`code`/`push`/`node`）
 *   保留在第 2–3 位，既不 0% 召回也不抢占高频中文词首位。
 */
object MixedCandidates {

    /** 混词在中文候选里的目标下标。 */
    const val MIXED_SLOT = 1

    /** 九键整码英文的目标下标。 */
    const val NINE_ENGLISH_SLOT = 3

    /** 补全候选一次最多放几条。 */
    const val COMPLETION_LIMIT = 3

    /** 九键前排最多放几条整码英文：数字码撞上英文时能撞出十几条，全放前排会把中文挤下去。 */
    const val NINE_ENGLISH_LIMIT = 1

    /** 输入至少这么多个键才放补全候选。 */
    const val COMPLETION_MIN_KEYS = 3

    /** 保留常量以兼容外部引用；短英文不再被流放到排序窗口之后。 */
    const val SHORT_ENGLISH_LETTERS = 4

    /**
     * 在合法全拼/双拼下依然允许露出（排在第 2–3 位、无整词命中或英文场景可占第 1 位）的高价值技术/日常英文词。
     *
     * 严格排除 `women`、`hen`、`name`、`he`、`me`、`she`、`we`、`ai`（小写）等极高频日常拼音词，避免污染纯中文打字。
     */
    private val HIGH_VALUE_COLLIDING_ENGLISH: Set<String> = hashSetOf(
        // 全拼高频撞码技术/产品词
        "api", "cache", "cuda", "data", "demo", "gemini", "line", "menu", "mode", "page",
        "share", "time", "linux", "mac", "mail", "make", "main", "meta", "mini", "mock",
        "nano", "note", "open", "ping", "pipe", "plan", "port", "repo", "rest", "root",
        "rule", "safe", "saas", "save", "scan", "send", "show", "side", "sign", "site",
        "size", "skip", "slot", "snap", "sort", "span", "spec", "sudo", "sync", "task",
        "team", "tech", "temp", "term", "text", "todo", "tool", "type", "unit", "unix",
        "user", "uuid", "vim", "vlog", "vue", "wait", "warn", "wasm", "wave", "wiki",
        "word", "work", "yaml", "yarn", "zero", "zone", "zoom",
        // 双拼常见撞码 & 短技术词（code/push/node/home/copy/link/bash/file/test/git/app/bug/pdf/llm/json/wifi/http）
        "code", "file", "test", "git", "app", "bug", "pdf", "llm", "json", "wifi",
        "http", "https", "html", "css", "push", "node", "home", "copy", "link", "bash",
        "java", "rust", "ruby", "perl", "chat", "chip", "clip", "conf", "core", "cron",
        "curl", "dart", "dash", "diff", "disk", "dist", "docs", "drag", "drop", "dump",
        "echo", "edge", "edit", "enum", "eval", "exec", "exit", "fail", "fast", "feed",
        "find", "flag", "flow", "font", "fork", "form", "func", "grep", "grid", "grpc",
        "gzip", "hack", "hash", "head", "heap", "help", "hook", "host", "icon", "info",
        "init", "item", "join", "kill", "kube", "lang", "lazy", "leak", "list", "live",
        "load", "lock", "logs", "loop", "mask", "mesh", "mime", "move", "mqtt", "next",
        "null", "pack", "pair", "pass", "path", "peer", "pick", "play", "plot", "plug",
        "poll", "pool", "post", "prev", "proc", "prod", "pull", "pure", "quit", "rank",
        "rate", "read", "rect", "redo", "refs", "ring", "role", "rows", "seek", "self",
        "soft", "spin", "stat", "step", "stop", "stub", "swap", "tags", "tail", "tick",
        "tier", "tile", "tips", "tree", "trim", "true", "tune", "undo", "util", "vars",
        "view", "void", "wake", "web", "wire", "wrap", "zip",
        // 缩写/协议/格式/硬件/AI 术语
        "ios", "gpt", "sdk", "ide", "cli", "cpu", "gpu", "npu", "tpu", "ssd", "hdd",
        "ram", "rom", "dns", "cdn", "tcp", "udp", "tls", "ssh", "ssl", "sql", "jwt",
        "orm", "mvc", "dom", "svg", "png", "jpg", "gif", "mp3", "mp4", "apk", "ipa",
        "exe", "dmg", "deb", "rpm", "iso", "csv", "tsv", "xml", "yml", "ini", "env",
        "url", "usb", "vpn", "ocr", "asr", "tts", "rag", "mcp", "vlm", "moe", "sft",
        "ppo", "dpo", "k8s", "5g", "4g", "3d", "4k", "8k", "onnx", "vllm", "qwen",
        "llama", "lora", "rlhf", "triton", "claude", "openai", "github", "gitlab",
        "docker", "nginx", "redis", "kafka", "mysql", "mongo", "react", "swift",
        "kotlin", "scala", "cmake", "gradle", "maven", "cargo", "pnpm", "deno",
        "vite", "nuxt", "astro", "figma", "slack", "notion", "vscode", "cursor",
        "python", "golang", "ubuntu", "debian", "chrome", "safari", "iphone", "ipad",
        "macos", "android", "flutter", "pytorch", "deepseek", "chatgpt", "copilot", "ollama",
        "cpp", "csharp", "nodejs", "utf8", "gpt4", "gpt4o", "rtx", "h5", "b2b", "a4", "ps5", "m4",
    )

    /**
     * 次级常见撞码英文词（在合法全拼/双拼下露出于第 3 位，位于中文前 2 位之后，
     * 绝不干扰高频纯中文前 2 候选，且严格排除 `women`/`hen`/`name`/`he`/`me`/`she`/`we`/`men`）。
     */
    private val SECONDARY_COLLIDING_ENGLISH: Set<String> = hashSetOf(
        "date", "case", "base", "like", "take", "sale", "same", "game", "late", "gate",
        "face", "pace", "race", "beta", "byte", "char", "pane", "area", "auto", "call",
        "card", "cost", "dark", "deep", "done", "dual", "else", "fact", "fake", "fine",
        "flat", "full", "gain", "goal", "good", "half", "high", "hint", "hold", "hour",
        "idea", "idle", "just", "keep", "kind", "last", "lead", "left", "less", "life",
        "long", "look", "mark", "math", "mean", "meet", "mind", "miss", "more", "most",
        "near", "need", "none", "norm", "once", "only", "over", "part", "past", "peak",
        "plus", "real", "rich", "rise", "risk", "room", "seat", "seed", "sell", "ship",
        "shop", "slow", "some", "soon", "spot", "star", "stay", "suit", "sure", "talk",
        "tell", "this", "that", "then", "tiny", "tone", "tour", "town", "trip", "turn",
        "very", "vote", "walk", "wall", "want", "warm", "weak", "week", "west", "what",
        "when", "wide", "wild", "will", "wind", "wise", "wish", "with", "year", "your",
    )

    /** 常见数字缩写（numeronym）映射表，供 [matchCamelOrAcronym] 展开。 */
    private val NUMERONYM_TARGETS: Map<String, List<String>> = mapOf(
        "k8s" to listOf("Kubernetes", "k8s"),
        "i18n" to listOf("internationalization", "i18n"),
        "l10n" to listOf("localization", "l10n"),
        "a11y" to listOf("accessibility", "a11y"),
        "o11y" to listOf("observability", "o11y"),
        "w3c" to listOf("W3C"),
    )

    /** 常见全大写首字母缩写词（仅用于给予合理大小写加分，不含日常拼音词）。 */
    private val KNOWN_UPPERCASE_ACRONYMS: Set<String> = hashSetOf(
        "AI", "UI", "UX", "API", "SDK", "IDE", "CLI", "CPU", "GPU", "NPU", "TPU",
        "RAM", "ROM", "SSD", "HDD", "DNS", "CDN", "TCP", "UDP", "TLS", "SSH", "SSL",
        "SQL", "JWT", "ORM", "MVC", "DOM", "SVG", "PNG", "JPG", "GIF", "PDF", "LLM",
        "JSON", "HTTP", "HTTPS", "HTML", "CSS", "XML", "YAML", "URL", "USB", "VPN",
        "OCR", "ASR", "TTS", "RAG", "MCP", "VLM", "MOE", "SFT", "PPO", "DPO", "ONNX",
        "GPT", "IOS", "APK", "EXE", "CSV", "TSV", "PR", "QA", "CI", "CD", "OK", "RTX", "UTF8", "B2B",
    )

    /** 含 ASCII 字母的候选：纯英文词与中英混词都算。 */
    fun isLatin(word: String): Boolean = word.any { it in 'a'..'z' || it in 'A'..'Z' }

    /** 候选里有没有汉字：有汉字的是中英混词，其余含字母的都算英文。 */
    fun hasHan(word: String): Boolean = CandidateOrder.hasHan(word)

    /** 候选是不是补全：纯英文候选的编码与当前输入不一致。 */
    fun isCompletion(word: String, input: String): Boolean =
        isPureEnglish(word) && !isExactEnglish(word, input)

    /** 把拉丁候选从候选表里摘出来，中文候选保持原顺序。 */
    fun split(candidates: List<String>): Pair<List<String>, List<String>> {
        val words = ArrayList<String>(candidates.size)
        val latin = ArrayList<String>()
        for (word in candidates) {
            if (isLatin(word)) latin.add(word) else words.add(word)
        }
        return words to latin
    }

    /**
     * 驼峰 / 首字母缩写 / 数字技术缩写子序列匹配：
     * 支持 `gh`→`GitHub`、`ts`→`TypeScript`、`rv`→`RecyclerView`、`gubi`→`getUserById`、`k8s`→`Kubernetes`。
     */
    fun matchCamelOrAcronym(
        query: String,
        vocabulary: Collection<String>,
        limit: Int = 4,
    ): List<String> {
        val q = inputCode(query)
        if (q.length < 2 || limit <= 0) return emptyList()
        val scored = ArrayList<Pair<String, Int>>()
        val seen = HashSet<String>()
        val numeronyms = NUMERONYM_TARGETS[q].orEmpty()
        for (word in vocabulary) {
            if (word.length < 2 || hasHan(word) || !isLatin(word)) continue
            val code = MixedWordCodes.englishCode(word)
            if (code == q) {
                if (seen.add(word)) scored.add(word to 120)
                continue
            }
            if (numeronyms.any { it.equals(word, ignoreCase = true) }) {
                if (seen.add(word)) scored.add(word to 110)
                continue
            }
            val acronym = MixedWordCodes.camelAcronym(word)
            if (acronym.length >= 2) {
                if (acronym == q) {
                    if (seen.add(word)) scored.add(word to 100)
                    continue
                }
                if (acronym.startsWith(q) && q.length >= 2) {
                    val score = 85 - (acronym.length - q.length) * 5
                    if (seen.add(word)) scored.add(word to score)
                    continue
                }
            }
            if (isCamelSubsequence(q, word)) {
                if (seen.add(word)) scored.add(word to 70)
            }
        }
        return scored
            .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first.length }.thenBy { it.first })
            .take(limit)
            .map { it.first }
    }

    /**
     * 把拉丁候选按概率化中英似然插回中文候选里。
     *
     * @param chinese 已排好序的中文候选
     * @param latin 拉丁候选，保持引擎顺序
     * @param input 当前组字串
     * @param nineDigits 九键数字方案：按读得通拼音摆，没有补全，英文前排只放一条
     * @param sortWindow 中文排序窗口，保留参数以兼容旧调用方
     */
    fun place(
        chinese: List<String>,
        latin: List<String>,
        input: String,
        nineDigits: Boolean,
        context: MixedContext = MixedContext(),
        sortWindow: Int = BarCandidates.SORT_WINDOW,
    ): List<String> {
        if (latin.isEmpty()) return chinese
        val pinyinLike = context.pinyinValid ||
            looksLikePinyin(input, context.inputKind, context.doublePinyinScheme)
        val visibleLatin = when {
            nineDigits || !pinyinLike -> latin
            context.pinyinValid -> latin.filter {
                hasHan(it) || isAllowedOnValidPinyin(it, input, context)
            }
            else -> latin.filter {
                hasHan(it) || shouldShowEnglish(it, input, context)
            }
        }
        if (visibleLatin.isEmpty()) return chinese
        val mixed = ArrayList<String>(visibleLatin.size)
        val exactEnglish = ArrayList<String>(visibleLatin.size)
        val completions = ArrayList<String>()
        for (word in visibleLatin) {
            when {
                hasHan(word) -> mixed.add(word)
                // 九键只有整码命中，输入是数字，比不出补全
                !nineDigits && isCompletion(word, input) -> completions.add(word)
                else -> exactEnglish.add(word)
            }
        }
        val keys = input.count { it != PreeditText.SEPARATOR[0] && !it.isWhitespace() }
        val allowsCompletion = !nineDigits && keys >= COMPLETION_MIN_KEYS
        val allowed = if (allowsCompletion) completions.take(COMPLETION_LIMIT) else emptyList()
        // 放不进前排的补全接在最后，不能把引擎给的候选丢掉
        val leftover = if (allowed.size == completions.size) emptyList() else completions.drop(allowed.size)
        if (nineDigits) {
            // 九键只出整码命中：混词占第 2 位、英文占第 4 位，多出来的接在最后
            val head = insertAt(chinese, MIXED_SLOT, mixed)
            val placed = insertAt(head, NINE_ENGLISH_SLOT, exactEnglish.take(NINE_ENGLISH_LIMIT))
            return append(placed, exactEnglish.drop(NINE_ENGLISH_LIMIT) + leftover)
        }
        // 中文候选与混词都为空时英文直接置顶（精确英文在前，补全在后）
        if (chinese.isEmpty() && mixed.isEmpty()) {
            return append(exactEnglish + allowed, leftover)
        }

        // 精确英文按似然排序，确保精确词永远排在前缀补全前（如 code > codes、file > files、test > tests）
        val rankedExact = if (exactEnglish.size > 1) {
            exactEnglish.sortedByDescending { englishLikelihood(it, input, pinyinLike, context, exact = true) }
        } else {
            exactEnglish
        }
        val leadCandidate = rankedExact.firstOrNull() ?: allowed.firstOrNull()
        val cnScore = chineseLikelihood(chinese, pinyinLike, keys, context)
        val enScore = if (leadCandidate != null) {
            englishLikelihood(leadCandidate, input, pinyinLike, context, exact = rankedExact.isNotEmpty())
        } else {
            Double.NEGATIVE_INFINITY
        }

        // 判断英文能否竞争第 1 位：
        // 1) 非拼音长词（keys >= 5 且 !pinyinLike，如 hello/windows）延续置顶；
        // 2) Rime 无整词词典命中（!hasWholeDictHit）且存在精确英文词且似然占优；
        // 3) 英文概率似然明确高于中文似然（如英文场景 / 字母数字技术词 / 明显非拼音高价值词）。
        val promoteLongNonPinyin = !pinyinLike && keys > SHORT_ENGLISH_LETTERS &&
            (rankedExact.any { MixedWordCodes.englishCode(it).length > SHORT_ENGLISH_LETTERS } ||
                allowed.any { MixedWordCodes.englishCode(it).length > SHORT_ENGLISH_LETTERS })
        val promoteByLikelihood = rankedExact.isNotEmpty() && enScore > cnScore

        if (promoteLongNonPinyin && !promoteByLikelihood) {
            val lead = rankedExact.filterNot { isShortEnglish(it) } +
                allowed.filterNot { isShortEnglish(it) }
            if (lead.isNotEmpty()) {
                val tailEn = rankedExact.filter { isShortEnglish(it) } +
                    allowed.filter { isShortEnglish(it) }
                return append(insertAt(chinese, 0, lead + mixed), tailEn + leftover)
            }
        }
        if (promoteByLikelihood) {
            val codePrefix = inputCode(input)
            val prefixComp = allowed.filter { MixedWordCodes.englishCode(it).startsWith(codePrefix) }
            val nonPrefixComp = allowed.filterNot { MixedWordCodes.englishCode(it).startsWith(codePrefix) }
            val lead = if (rankedExact.isNotEmpty()) {
                val extraComp = if (!pinyinLike && !context.hasWholeDictHit) prefixComp.take(1) else emptyList()
                rankedExact + extraComp
            } else {
                prefixComp.take(1).ifEmpty { allowed.take(1) }
            }
            val remainingPrefixComp = prefixComp.filterNot { it in lead }
            val topBlock = lead + mixed
            var placed = insertAt(chinese, 0, topBlock)
            if (remainingPrefixComp.isNotEmpty()) {
                placed = insertAt(placed, minOf(topBlock.size + 1, placed.size), remainingPrefixComp)
            }
            return append(placed, nonPrefixComp + leftover)
        }

        // 中文占第 1 位时：混词占第 2 位，核心精确英文紧随其后（第 2–3 位）；
        // 次级撞码英文词放在第 3 位（前 2 条中文之后），既保证 Top-5 召回又 100% 保护中文前 2 候选！
        val isSecondaryOnly = context.pinyinValid && context.hasWholeDictHit &&
            rankedExact.isNotEmpty() && rankedExact.all { isSecondaryCollidingOnly(it, context) }
        val front = ArrayList<String>(rankedExact.size + allowed.size)
        front.addAll(rankedExact)
        front.addAll(allowed)
        var placed = insertAt(chinese, MIXED_SLOT, mixed)
        val targetSlot = if (isSecondaryOnly && mixed.isEmpty()) minOf(2, placed.size) else MIXED_SLOT + mixed.size
        placed = insertAt(placed, targetSlot, front)
        return append(placed, leftover)
    }

    /** 输入像不像当前方案下的拼音：支持全拼与三大双拼。 */
    fun looksLikePinyin(
        input: String,
        inputKind: GuessInputKind = GuessInputKind.FULL_PINYIN,
        doublePinyinScheme: DoublePinyinScheme = DoublePinyinScheme.XIAOHE,
    ): Boolean {
        val code = inputCode(input)
        if (code.isEmpty()) return false
        if (code.any { it in '0'..'9' }) return false
        return when (inputKind) {
            GuessInputKind.DOUBLE_PINYIN -> looksLikeDoublePinyin(code, doublePinyinScheme)
            else -> {
                if (code.length <= 2 && code in Syllables.INITIALS) return true
                val split = PinyinSegmenter.FULL_PINYIN.split(code)
                split.syllables.isNotEmpty() && split.rest.length <= 1
            }
        }
    }

    /** 英文似然分：词频先验 + 精确匹配加分 + 大小写/技术词特征 + 场景加分 + 非拼音加分。 */
    fun englishLikelihood(
        word: String,
        input: String,
        pinyinLike: Boolean,
        context: MixedContext,
        exact: Boolean = isExactEnglish(word, input),
    ): Double {
        val code = MixedWordCodes.englishCode(word)
        val weight = context.englishWeightOf?.invoke(word) ?: 0
        val weightPrior = when {
            weight > 0 -> ln(1.0 + weight.toDouble()) * 0.55
            code in HIGH_VALUE_COLLIDING_ENGLISH || word in KNOWN_UPPERCASE_ACRONYMS -> 2.35
            code.length >= 5 -> 2.0
            code.length in 3..4 -> 1.75
            else -> 1.15
        }
        val exactBonus = if (exact) 2.2 else 0.0
        val caseBonus = when {
            isMixedCaseWord(word) -> 0.85
            word in KNOWN_UPPERCASE_ACRONYMS -> 0.75
            else -> 0.0
        }
        val alnumBonus = if (MixedWordCodes.isAlnumTechToken(word)) 1.6 else 0.0
        val learnedBonus = if (word in context.learnedWords) 1.5 else 0.0
        val nonPinyinBonus = when {
            !pinyinLike -> 2.4
            !context.pinyinValid -> 1.0
            else -> 0.0
        }
        val lengthBonus = if (!pinyinLike && code.length >= 5) 0.9 else 0.0
        return weightPrior + exactBonus + caseBonus + alnumBonus + learnedBonus +
            nonPinyinBonus + lengthBonus + context.englishSceneBonus
    }

    /** 中文似然分：基于是否命中整词词典、词典权重与拼音形态，防止短英文无故抢占高频中文首位。 */
    fun chineseLikelihood(
        chinese: List<String>,
        pinyinLike: Boolean,
        keys: Int,
        context: MixedContext,
    ): Double {
        if (chinese.isEmpty()) return 0.0
        if (!context.hasWholeDictHit) {
            return when {
                context.pinyinValid && context.cnDictWeight > 0L ->
                    2.6 + ln(1.0 + context.cnDictWeight.toDouble()) * 0.25
                context.pinyinValid -> 3.6
                else -> 1.6
            }
        }
        if (context.cnDictWeight > 0L) {
            val base = if (pinyinLike) 2.4 else 1.8
            return base + ln(1.0 + context.cnDictWeight.toDouble()) * 0.50
        }
        return when {
            // 合法拼音且有中文整词命中时保护中文首位，仅在英文场景加分或高置信非拼音特征下让位
            context.pinyinValid -> 7.6
            pinyinLike -> 6.4
            keys > SHORT_ENGLISH_LETTERS -> 5.6
            else -> 7.4
        }
    }

    private fun looksLikeDoublePinyin(code: String, scheme: DoublePinyinScheme): Boolean {
        val pairs = code.length / 2
        if (pairs == 0) return code.length == 1 && code[0] in 'a'..'z'
        for (i in 0 until pairs) {
            val pair = code.substring(i * 2, i * 2 + 2)
            if (DoublePinyin.syllablesOf(pair, scheme).isEmpty()) return false
        }
        return true
    }

    /** 纯英文候选：有字母、没有汉字。 */
    private fun isPureEnglish(word: String): Boolean = isLatin(word) && !hasHan(word)

    /** 纯英文候选是不是整码匹配：编码与整串输入一致，大小写、撇号与分隔符不影响。 */
    private fun isExactEnglish(word: String, input: String): Boolean =
        isPureEnglish(word) && MixedWordCodes.englishCode(word) == inputCode(input)

    /** 纯英文候选的词面是否不超过 [SHORT_ENGLISH_LETTERS] 个字母。 */
    private fun isShortEnglish(word: String): Boolean =
        MixedWordCodes.englishCode(word).length <= SHORT_ENGLISH_LETTERS

    /** 是否含大小写混排（如 `iPhone`、`iOS`、`GitHub`、`TypeScript`、`ZheGuang`）。 */
    private fun isMixedCaseWord(word: String): Boolean {
        var hasUpper = false
        var hasLower = false
        for (ch in word) {
            if (ch in 'A'..'Z') hasUpper = true
            if (ch in 'a'..'z') hasLower = true
            if (hasUpper && hasLower) return true
        }
        return false
    }

    private fun isSecondaryCollidingOnly(word: String, context: MixedContext): Boolean {
        val code = MixedWordCodes.englishCode(word)
        if (code !in SECONDARY_COLLIDING_ENGLISH) return false
        if (code in HIGH_VALUE_COLLIDING_ENGLISH || isMixedCaseWord(word) || word in KNOWN_UPPERCASE_ACRONYMS) return false
        if (word in context.learnedWords) return false
        return true
    }

    /**
     * 整串是合法拼音（全拼或双拼）时决定哪些精确英文允许参与中英竞争（通常排在第 2–3 位）：
     * - 高价值技术/日常撞码词（如 `cache`/`data`/`demo`/`time`/`line`/`mode`/`page`/`api`/`cuda`/`share`/`menu`/`code`/`push`/`node`）；
     * - 次级常见撞码英文词（`date`/`case`/`base`/`like`/`take` 等，排在第 3 位不扰前 2 中文）；
     * - 字母数字技术词（如 `k8s`/`5G`/`GPT4`）；
     * - 品牌/驼峰混排大小写词（如 `iOS`/`GitHub`/`TypeScript`）或已知全大写技术缩写（`AI`/`API`/`SQL`）；
     * - 无整词中文词典命中（`!hasWholeDictHit`）或高英文场景（`englishSceneBonus >= 1.5`）；
     * - 用户自学习长词或含大写自学习词。
     */
    private fun isAllowedOnValidPinyin(word: String, input: String, context: MixedContext): Boolean {
        if (!isExactEnglish(word, input)) return false
        val code = MixedWordCodes.englishCode(word)
        if (code.length < 2) return false
        if (MixedWordCodes.isAlnumTechToken(word)) return true
        if (code in HIGH_VALUE_COLLIDING_ENGLISH || code in SECONDARY_COLLIDING_ENGLISH) return true
        if (isMixedCaseWord(word) || word in KNOWN_UPPERCASE_ACRONYMS) return true
        if (!context.hasWholeDictHit && code.length >= 3) return true
        if (context.englishSceneBonus >= 1.5 && code.length >= 2) return true
        return isLearnedAllowedOnPinyin(word, input, context.learnedWords)
    }

    /** 整串是合法拼音时，放行用户自学习的整码长词（>4 字母）或含大写的整码词（如 API / iOS / ZheGuang）。 */
    private fun isLearnedAllowedOnPinyin(word: String, input: String, learnedWords: Set<String>): Boolean {
        if (learnedWords.isEmpty() || word !in learnedWords) return false
        if (!isExactEnglish(word, input)) return false
        return !isShortEnglish(word) || word.any { it in 'A'..'Z' }
    }

    /** 像拼音但非合法全拼时，整码英文一律放行；长词只放高匹配的前缀补全（自学习词输入满 4 键即放行前缀补全）。 */
    private fun shouldShowEnglish(word: String, input: String, context: MixedContext): Boolean {
        val code = MixedWordCodes.englishCode(word)
        val prefix = inputCode(input)
        val length = prefix.length
        if (length == 0) return true
        val diff = code.length - length
        if (diff == 0) return code == prefix
        val learned = word in context.learnedWords
        if (learned && length >= 4 && code.startsWith(prefix)) return true
        if (context.englishSceneBonus >= 1.5 && length >= 3 && code.startsWith(prefix) && diff in 1..3) return true
        return length >= 4 && code.startsWith(prefix) && diff in 1..2
    }

    /** 驼峰子序列匹配：要求 query 每个字符顺序命中词中的大写边界或段首字母。 */
    private fun isCamelSubsequence(query: String, word: String): Boolean {
        val acronym = MixedWordCodes.camelAcronym(word)
        if (acronym.length < query.length || query.length < 2) return false
        var qi = 0
        for (ai in acronym.indices) {
            if (acronym[ai] == query[qi]) {
                qi++
                if (qi == query.length) return true
            }
        }
        return false
    }

    /** 输入的编码部分：去掉分隔符与空白，转小写。 */
    private fun inputCode(input: String): String = buildString(input.length) {
        for (char in input.lowercase()) {
            if (char in 'a'..'z' || char in '0'..'9') append(char)
        }
    }

    /** 接在候选表末尾。 */
    private fun append(candidates: List<String>, items: List<String>): List<String> =
        if (items.isEmpty()) candidates else candidates + items

    /** 在下标处插入一组候选；下标越过表尾时接在中文后面。 */
    private fun insertAt(candidates: List<String>, index: Int, items: List<String>): List<String> {
        if (items.isEmpty()) return candidates
        val at = index.coerceIn(0, candidates.size)
        val result = ArrayList<String>(candidates.size + items.size)
        result.addAll(candidates.subList(0, at))
        result.addAll(items)
        result.addAll(candidates.subList(at, candidates.size))
        return result
    }
}
