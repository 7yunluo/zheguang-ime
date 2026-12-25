// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * 语音识别热词构建、X-ASR BPE 词表/热词格式化，以及离线整句分段规划的纯函数集合。
 *
 * 与桌面端 `desktop-speech` 保持 1:1 语义一致，便于双端共享算法并直接做 JVM 单元测试。
 */
object VoiceHotwords {

    const val SAMPLE_RATE = 16_000
    const val RECENT_INCLUDE_WINDOW_SEC = 14L * 24L * 3600L

    private const val SP_PREFIX = "\u2581"

    private val COMMON_HAN_FUNCTION_CHARS = setOf(
        '我', '你', '他', '她', '它', '咱', '这', '那', '谁', '哪', '啥', '么',
        '的', '了', '着', '过', '是', '在', '有', '不', '没',
        '也', '都', '很', '太', '就', '还', '要', '会', '能',
        '把', '被', '给', '让', '和', '跟', '与', '或',
        '吗', '呢', '吧', '啊', '呀', '哦', '嘛', '啦', '哈', '诶', '哎',
        '上', '中', '下', '里', '来', '去', '好', '个', '些',
    )

    private val HOTWORD_NOISE_FUNCTION_CHARS = setOf(
        '我', '你', '他', '她', '它', '咱', '这', '那', '谁', '哪', '啥', '么',
        '的', '了', '着', '过', '是', '在', '有', '不', '没',
        '也', '都', '很', '太', '就', '还', '要', '会', '能',
        '把', '被', '给', '让', '和', '跟', '与', '或',
        '吗', '呢', '吧', '啊', '呀', '哦', '嘛', '啦', '哈', '诶', '哎',
        '个', '些',
    )

    fun isTwoCharColloquialFragment(word: String): Boolean =
        word.length == 2 && (word[0] in HOTWORD_NOISE_FUNCTION_CHARS || word[1] in HOTWORD_NOISE_FUNCTION_CHARS)

    internal val COMMON_ENGLISH_STOPWORDS = setOf(
        "the", "and", "for", "that", "this", "with", "what", "from", "have", "are",
        "was", "were", "you", "your", "not", "but", "can", "all", "one", "two",
        "out", "has", "had", "his", "her", "its", "our", "who", "how", "why",
        "when", "where", "will", "would", "could", "should", "just", "like", "about",
        "into", "over", "after", "more", "some", "very", "only", "then", "than",
        "them", "they", "their", "there", "these", "those", "here", "been", "being",
        "does", "did", "doing", "yes", "yeah", "okay", "ok", "now", "new", "see",
        "get", "got", "make", "know", "take", "good", "time", "well", "also", "back",
        "even", "want", "give", "most", "really", "still", "much", "many", "such",
        "each", "other", "which", "any", "too", "let", "say", "way", "use", "used",
        "to", "of", "in", "it", "is", "be", "as", "at", "so", "we", "he", "by",
        "or", "on", "do", "if", "me", "my", "up", "an", "go", "no", "us", "am",
    )

    private fun isHan(c: Char): Boolean = c in '\u4E00'..'\u9FFF'

    fun isValidHotwordHan(word: String): Boolean =
        word.length in 2..6 && word.all(::isHan)

    fun isValidHotwordAscii(word: String): Boolean =
        word.length in 2..24 && word.all { it in 'a'..'z' || it in 'A'..'Z' }

    private fun hasAnyAsciiUpper(word: String): Boolean = word.any { it in 'A'..'Z' }

    private fun isSingleRepeatedAsciiChar(word: String): Boolean {
        if (word.length < 2) return false
        val first = word[0].lowercaseChar()
        for (i in 1 until word.length) {
            if (word[i].lowercaseChar() != first) return false
        }
        return true
    }

    /**
     * 判断 3~6 字中文短语是否可完全拆解为「标准词 + 常见虚词/代词」（如「我之前」「问题不大」「可以呀」）。
     * 用于过滤批量学习/导入词里的口语废词，避免挤占宝贵的 ASR 热词名额。
     */
    fun isDecomposableCommonHanPhrase(
        word: String,
        isStandardWord: (String) -> Boolean,
    ): Boolean {
        val n = word.length
        if (n !in 3..6) return false
        val dp = BooleanArray(n + 1)
        dp[0] = true
        for (i in 0 until n) {
            if (!dp[i]) continue
            if (word[i] in COMMON_HAN_FUNCTION_CHARS) {
                dp[i + 1] = true
            }
            for (end in (i + 2)..n) {
                if (isStandardWord(word.substring(i, end))) {
                    dp[end] = true
                }
            }
        }
        return dp[n]
    }

    /** 计算 ASR 热词的频次 + 14 天半衰期余温分（容忍轻微未来时钟偏差；与输入法首位保护解耦）。 */
    fun personalScore(count: Int, lastUsedSec: Long, nowSec: Long): Double {
        val effectiveNow = if (lastUsedSec > 0L && nowSec > 0L &&
            lastUsedSec > nowSec && lastUsedSec - nowSec <= 3600L
        ) {
            lastUsedSec
        } else {
            nowSec
        }
        val base = ln(1.0 + count.coerceAtLeast(0).toDouble())
        if (lastUsedSec <= 0L || effectiveNow <= 0L) return base
        val age = effectiveNow - lastUsedSec
        if (age < 0L || age > UserPriorityOrder.WARM_MAX_AGE_SEC) return base
        return base + 4.0 * Math.pow(0.5, age.toDouble() / (14.0 * 24.0 * 3600.0))
    }

    /** 从自学习英文词表筛选高价值英文热词（排除停用词与无意义双字母噪声，按词频 + 近期排位排序）。 */
    fun rankEnglishHotwords(
        entries: List<EnglishLearned.Entry>,
        maxCount: Int = 24,
    ): List<String> {
        if (entries.isEmpty() || maxCount <= 0) return emptyList()
        data class Scored(val word: String, val count: Int, val rank: Int, val score: Double)
        val bestByLower = LinkedHashMap<String, Scored>()
        for (idx in entries.indices) {
            val e = entries[idx]
            if (!isValidHotwordAscii(e.word)) continue
            val lower = e.word.lowercase(Locale.ROOT)
            if (lower in COMMON_ENGLISH_STOPWORDS) continue
            val distinctiveCase = hasAnyAsciiUpper(e.word)
            if (e.word.length == 2 && !distinctiveCase) continue
            if (isSingleRepeatedAsciiChar(e.word) && !distinctiveCase) continue
            if (e.count < 2 && !(idx < 15 && distinctiveCase && e.word.length >= 3)) continue

            val recency = 2.5 * exp(-idx.toDouble() / 25.0)
            val caseBonus = if (distinctiveCase) 0.6 else 0.0
            val score = ln(1.0 + e.count.toDouble()) + recency + caseBonus

            val prev = bestByLower[lower]
            if (prev == null) {
                bestByLower[lower] = Scored(e.word, e.count, idx, score)
            } else if (e.count > prev.count || (e.count == prev.count && idx < prev.rank)) {
                bestByLower[lower] = Scored(
                    word = e.word,
                    count = e.count,
                    rank = minOf(prev.rank, idx),
                    score = maxOf(prev.score, score),
                )
            }
        }
        return bestByLower.values
            .sortedWith(
                Comparator { a, b ->
                    if (abs(a.score - b.score) > 1e-9) b.score.compareTo(a.score)
                    else if (a.count != b.count) b.count.compareTo(a.count)
                    else a.rank.compareTo(b.rank)
                },
            )
            .take(maxCount)
            .map { it.word }
    }

    /**
     * 从近期剪贴板文本中提取高价值会话级专有词（2~6 字非常见汉字词 + 有辨识度的英文/技术标识符），
     * 用于临时置顶语音热词与纠错目标，让刚复制的人名/仓库名/术语立刻听得准。
     */
    fun extractClipboardHotwords(
        clipboardTexts: List<String>,
        maxCount: Int = 12,
        isStandardWord: ((String) -> Boolean)? = { w ->
            AssociationTable.containsWord(w) || PinyinLexicon.hasWord(w)
        },
    ): List<String> {
        if (clipboardTexts.isEmpty() || maxCount <= 0) return emptyList()
        val out = ArrayList<String>(maxCount)
        val seen = HashSet<String>(maxCount * 2)
        val hanRun = Regex("[\\u4E00-\\u9FFF]+")
        val asciiSeg = Regex("(?<![A-Za-z0-9_./:-])[A-Za-z][A-Za-z0-9]{1,23}(?![A-Za-z0-9_./:-])")
        val urlStrip = Regex("https?://\\S+|www\\.\\S+|[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}", RegexOption.IGNORE_CASE)

        fun tryAddHan(w: String): Boolean {
            if (out.size >= maxCount || w.length !in 2..6) return false
            if (isTwoCharColloquialFragment(w)) return false
            if (isStandardWord != null &&
                (isStandardWord(w) || isDecomposableCommonHanPhrase(w, isStandardWord))
            ) {
                return false
            }
            if (seen.add(w)) {
                out.add(w)
                return true
            }
            return false
        }

        for (raw in clipboardTexts) {
            if (out.size >= maxCount) break
            val cleaned = urlStrip.replace(raw, " ").take(400)
            for (m in hanRun.findAll(cleaned)) {
                if (out.size >= maxCount) break
                val run = m.value
                if (run.length < 2) continue
                if (isStandardWord != null &&
                    run.length in 2..6 &&
                    (isStandardWord(run) || isDecomposableCommonHanPhrase(run, isStandardWord))
                ) {
                    continue
                }
                // 用标准词与常见虚词遮罩整段汉字，从长句中剥离出连续 2~6 字专有词（如「请联系晢珖或看」->「晢珖」）
                val n = run.length
                val known = BooleanArray(n)
                for (i in 0 until n) {
                    if (run[i] in COMMON_HAN_FUNCTION_CHARS) known[i] = true
                }
                if (isStandardWord != null) {
                    for (i in 0 until n) {
                        val maxLen = minOf(4, n - i)
                        for (len in maxLen downTo 2) {
                            if (isStandardWord(run.substring(i, i + len))) {
                                for (k in i until i + len) known[k] = true
                                break
                            }
                        }
                    }
                }
                var extractedAny = false
                var pos = 0
                while (pos < n && out.size < maxCount) {
                    if (known[pos]) {
                        pos++
                        continue
                    }
                    var end = pos + 1
                    while (end < n && !known[end]) end++
                    val spanLen = end - pos
                    if (spanLen in 2..6 && tryAddHan(run.substring(pos, end))) {
                        extractedAny = true
                    }
                    pos = end
                }
                // 独立 2~4 字人名/专名（如「张小龙」中「小龙」恰好在词典内）若无更长残片，则保留整串
                if (!extractedAny && run.length in 2..4) {
                    tryAddHan(run)
                }
            }
            for (m in asciiSeg.findAll(cleaned)) {
                if (out.size >= maxCount) break
                val w = m.value
                if (!isValidHotwordAscii(w)) continue
                val lower = w.lowercase(Locale.ROOT)
                if (lower in COMMON_ENGLISH_STOPWORDS) continue
                val hasUpper = hasAnyAsciiUpper(w)
                val hasMixedCase = hasUpper && w.any { it in 'a'..'z' }
                val isAcronym = w.length in 2..8 && w.all { it in 'A'..'Z' }
                if (!hasMixedCase && !isAcronym) continue
                if (isSingleRepeatedAsciiChar(w)) continue
                if (seen.add(w)) out.add(w)
            }
        }
        return out
    }

    /**
     * 为 Whisper / OpenAI 兼容在线语音接口构建自然语言 prompt 提示（注入个人高频热词与光标前上文）。
     * 若用户已手动填写 prompt 且非空，则原样保留（偏短时在末尾温和补充未提及的头部热词）。
     */
    fun buildOnlineAsrPrompt(
        hotwords: List<String>,
        leftContext: String = "",
        userPrompt: String = "",
        maxTerms: Int = 20,
    ): String {
        val custom = userPrompt.trim()
        val picked = LinkedHashSet<String>()
        for (w in hotwords) {
            val t = w.trim()
            if (t.isNotEmpty() && !custom.contains(t) && picked.add(t) && picked.size >= maxTerms) break
        }
        val ctxTail = leftContext.trim().takeLast(48)
        if (custom.isNotEmpty()) {
            if (picked.isEmpty() || custom.length >= 160) return custom
            val extra = picked.take(8).joinToString("、")
            return "$custom。常用词：$extra".take(220)
        }
        if (picked.isEmpty() && ctxTail.isEmpty()) return ""
        val parts = ArrayList<String>(2)
        if (picked.isNotEmpty()) {
            parts.add("常用词：${picked.joinToString("、")}")
        }
        if (ctxTail.isNotEmpty()) {
            parts.add("上文：$ctxTail")
        }
        return parts.joinToString("。").take(220)
    }

    /**
     * 按「通讯录人名 > 手动词 > 剪贴板会话词 > 当前应用常用词 > 快捷短语 > 近期+高频自学习词 > 导入用户词」
     * 顺序构建中英混合热词列表。
     * 批量学习/导入词过滤标准词与可拆解口语短语，并把高价值英文词交错编排进前部与列表内。
     */
    fun buildHotwordsList(
        contactNames: List<String> = emptyList(),
        manualEntries: List<UserWordEntry> = emptyList(),
        quickPhrases: List<String> = emptyList(),
        learnedEntries: List<UserWordEntry> = emptyList(),
        importedEntries: List<UserWordEntry> = emptyList(),
        lastUsedSec: Map<String, Long> = emptyMap(),
        englishEntries: List<EnglishLearned.Entry> = emptyList(),
        nowSec: Long = System.currentTimeMillis() / 1000L,
        maxWords: Int = 200,
        isStandardWord: ((String) -> Boolean)? = { w ->
            AssociationTable.containsWord(w) || PinyinLexicon.hasWord(w)
        },
        clipboardWords: List<String> = emptyList(),
        appWords: List<String> = emptyList(),
    ): List<String> {
        if (maxWords <= 0) return emptyList()
        val hanWords = ArrayList<String>(minOf(maxWords, 256))
        val sessionEngWords = ArrayList<String>(12)
        val seen = HashSet<String>(minOf(maxWords * 2, 512))

        fun addExplicitHan(word: String) {
            val w = word.trim()
            if (hanWords.size < maxWords && isValidHotwordHan(w) && seen.add(w)) {
                hanWords.add(w)
            }
        }

        fun addSessionWord(word: String, filterStd: Boolean) {
            val w = word.trim()
            if (isValidHotwordHan(w)) {
                if (filterStd) {
                    if (isTwoCharColloquialFragment(w)) return
                    if (isStandardWord != null &&
                        (isStandardWord(w) || isDecomposableCommonHanPhrase(w, isStandardWord))
                    ) {
                        return
                    }
                }
                if (hanWords.size < maxWords && seen.add(w)) hanWords.add(w)
            } else if (isValidHotwordAscii(w)) {
                val lower = w.lowercase(Locale.ROOT)
                if (lower !in COMMON_ENGLISH_STOPWORDS && seen.add(w)) {
                    sessionEngWords.add(w)
                }
            }
        }

        fun addBulkHan(entries: List<UserWordEntry>, isLearned: Boolean) {
            if (hanWords.size >= maxWords || entries.isEmpty()) return
            // 先按词面取最大次数并算个人分，避免重复词条干扰排序
            val bestByWord = HashMap<String, Pair<Int, Double>>()
            for (e in entries) {
                val w = e.word.trim()
                if (!isValidHotwordHan(w)) continue
                val ts = lastUsedSec[w] ?: 0L
                val recent = ts > 0L && nowSec > 0L && (nowSec - ts) in -3600L..RECENT_INCLUDE_WINDOW_SEC
                if (isLearned && e.count < 3 && !(recent && e.count >= 1)) continue
                val score = personalScore(e.count, ts, nowSec)
                val prev = bestByWord[w]
                if (prev == null || score > prev.second || (abs(score - prev.second) <= 1e-9 && e.count > prev.first)) {
                    bestByWord[w] = e.count to score
                }
            }
            val ranked = bestByWord.entries.sortedWith(
                Comparator { a, b ->
                    if (abs(a.value.second - b.value.second) > 1e-9) b.value.second.compareTo(a.value.second)
                    else b.value.first.compareTo(a.value.first)
                },
            )
            for ((word, _) in ranked) {
                if (hanWords.size >= maxWords) break
                if (isTwoCharColloquialFragment(word)) continue
                if (isStandardWord != null &&
                    (isStandardWord(word) || isDecomposableCommonHanPhrase(word, isStandardWord))
                ) {
                    continue
                }
                if (seen.add(word)) hanWords.add(word)
            }
        }

        // 1. 通讯录人名
        for (name in contactNames) addExplicitHan(name)

        // 2. 手动词（按个人分降序）
        manualEntries
            .sortedWith(
                Comparator { a, b ->
                    val sa = personalScore(a.count, lastUsedSec[a.word] ?: 0L, nowSec)
                    val sb = personalScore(b.count, lastUsedSec[b.word] ?: 0L, nowSec)
                    if (abs(sa - sb) > 1e-9) sb.compareTo(sa) else b.count.compareTo(a.count)
                },
            )
            .forEach { addExplicitHan(it.word) }

        // 2b. 近期剪贴板会话热词（最多 12 个）
        clipboardWords.take(12).forEach { addSessionWord(it, filterStd = false) }

        // 2c. 当前前台应用常用词（最多 16 个，过滤常见停用词与可拆短语）
        appWords.take(16).forEach { addSessionWord(it, filterStd = true) }

        // 3. 快捷短语
        for (p in quickPhrases) addExplicitHan(p)

        // 4. 自学习历史词（按词频 + 14 天余温）
        addBulkHan(learnedEntries, isLearned = true)

        // 5. 导入用户词库（按词频 + 余温，排在自学习之后）
        addBulkHan(importedEntries, isLearned = false)

        // 6. 自学习英文专有词（合并剪贴板/应用会话英文词）
        val maxEnglish = when {
            hanWords.isEmpty() -> maxWords
            maxWords >= 8 -> minOf(24, maxWords / 4)
            else -> 0
        }
        val rankedEng = rankEnglishHotwords(englishEntries, maxEnglish).filter { seen.add(it) }
        val engWords = (sessionEngWords + rankedEng).take(maxEnglish)
        if (hanWords.isEmpty() && engWords.isEmpty()) return emptyList()

        // 交错编排：前 9 中文 + 前 3 英文，保证紧凑窗口与 200 词列表兼顾中英专有词
        val result = ArrayList<String>(minOf(maxWords, hanWords.size + engWords.size))
        val headHan = minOf(9, hanWords.size)
        val headEng = minOf(3, engWords.size)
        val tailEngBudget = minOf(engWords.size - headEng, (maxWords - headHan - headEng).coerceAtLeast(0))
        val maxTotalHan = (maxWords - headEng - tailEngBudget).coerceAtLeast(0)

        for (i in 0 until headHan) {
            if (result.size >= maxWords) break
            result.add(hanWords[i])
        }
        for (i in 0 until headEng) {
            if (result.size >= maxWords) break
            result.add(engWords[i])
        }
        for (i in headHan until minOf(hanWords.size, maxTotalHan)) {
            if (result.size >= maxWords) break
            result.add(hanWords[i])
        }
        for (i in headEng until engWords.size) {
            if (result.size >= maxWords) break
            result.add(engWords[i])
        }
        for (i in maxOf(headHan, maxTotalHan) until hanWords.size) {
            if (result.size >= maxWords) break
            result.add(hanWords[i])
        }
        return result
    }

    /** 判断 tokens.txt 中的汉字是否全部以 SentencePiece 词首形式（`▁字`）存在（X-ASR 特征）。 */
    fun cjkSpelledAsWords(validTokens: Set<String>): Boolean {
        var spelled = false
        for (tok in validTokens) {
            if (tok.length == 1 && isHan(tok[0])) return false
            if (!spelled && tok.length == 2 && tok[0] == '\u2581' && isHan(tok[1])) {
                spelled = true
            }
        }
        return spelled
    }

    /**
     * 生成与 MSIME 对齐的 ssentencepiece `bpe.vocab` 行列表：所有 token 均分 0.0，
     * 不再写入会压死所有正常词条的 `<unk>\t0.0`。
     */
    fun prepareBpeVocabLines(tokenLines: Sequence<String>): List<String> {
        val out = ArrayList<String>(8192)
        val seen = HashSet<String>(8192)
        for (raw in tokenLines) {
            val piece = raw.substringBefore(' ').trim()
            if (piece.isNotEmpty() && seen.add(piece)) {
                out.add("$piece\t0.0")
            }
        }
        return out
    }

    /** 判断纯 ASCII 英文词能否被 SentencePiece 词表（`▁` + 词面）完整切分编码。 */
    fun canEncodeBpeAsciiWord(word: String, validTokens: Set<String>): Boolean {
        if (!isValidHotwordAscii(word) || validTokens.isEmpty()) return false
        val piece = SP_PREFIX + word
        val n = piece.length
        val dp = BooleanArray(n + 1)
        dp[0] = true
        for (i in 0 until n) {
            if (!dp[i]) continue
            for (end in (i + 1)..n) {
                if (piece.substring(i, end) in validTokens) {
                    dp[end] = true
                }
            }
        }
        return dp[n]
    }

    data class PreparedTransducerHotwords(
        val hotwords: String,
        val modelingUnit: String,
        val count: Int,
    )

    /**
     * 为 sherpa-onnx Transducer 的 per-stream 热词接口构建换行分隔的热词字符串。
     * X-ASR（`▁字` 词表）下将汉字逐字加空格并保留可编码的英文词，丢弃含 OOV 字的词条。
     */
    fun prepareTransducerHotwords(
        validTokens: Set<String>,
        rawWords: Sequence<String>,
        maxWords: Int = 200,
    ): PreparedTransducerHotwords {
        if (validTokens.isEmpty() || maxWords <= 0) {
            return PreparedTransducerHotwords("", "cjkchar", 0)
        }
        val spacedCjk = cjkSpelledAsWords(validTokens)
        val modelingUnit = if (spacedCjk) "bpe" else "cjkchar"
        val sb = StringBuilder()
        var kept = 0
        for (raw in rawWords) {
            if (kept >= maxWords) break
            val word = raw.trim()
            if (isValidHotwordHan(word)) {
                val usable = if (spacedCjk) {
                    word.all { ch -> "$SP_PREFIX$ch" in validTokens }
                } else {
                    word.all { ch -> ch.toString() in validTokens }
                }
                if (!usable) continue
                if (spacedCjk) {
                    for (i in word.indices) {
                        if (i > 0) sb.append(' ')
                        sb.append(word[i])
                    }
                } else {
                    sb.append(word)
                }
                sb.append('\n')
                kept++
            } else if (spacedCjk && canEncodeBpeAsciiWord(word, validTokens)) {
                sb.append(word).append('\n')
                kept++
            }
        }
        return PreparedTransducerHotwords(sb.toString(), modelingUnit, kept)
    }

    /** 16 kHz 单声道音频的半开区间 `[begin, end)`。 */
    data class AudioSpan(val begin: Int, val end: Int)

    /**
     * 从 Silero VAD 报出的段起点向左回溯至多 3 秒，按 10ms 帧能量 +12 dB 找回轻声起音
     * 并额外预留 0.30s 前摇，同时钳制到 `earliest` 防止与上一段重叠（对齐 MSIME 与桌面端）。
     */
    fun localVadSegmentStart(
        audio: FloatArray,
        vadStart: Int,
        earliest: Int,
    ): Int {
        val onsetFrame = SAMPLE_RATE / 100        // 160 (10ms)
        val onsetLookback = SAMPLE_RATE * 3       // 48000 (3.0s)
        val onsetGap = SAMPLE_RATE / 4            // 4000 (0.25s)
        val onsetPreRoll = SAMPLE_RATE * 3 / 10   // 4800 (0.30s)
        val onsetRise = 4.0f                      // +12 dB
        val onsetFloor = 1e-5f

        if (audio.isEmpty()) return vadStart
        val lower = maxOf(earliest, 0, vadStart - onsetLookback)
        if (lower >= vadStart || vadStart > audio.size) return vadStart

        fun frameRms(at: Int): Float {
            var energy = 0.0
            for (i in at until at + onsetFrame) {
                val s = audio[i].toDouble()
                energy += s * s
            }
            return sqrt(energy / onsetFrame.toDouble()).toFloat()
        }

        val frameCount = audio.size / onsetFrame
        var noiseFloor = onsetFloor
        if (frameCount > 0) {
            val levels = FloatArray(frameCount) { idx -> frameRms(idx * onsetFrame) }
            levels.sort()
            noiseFloor = maxOf(noiseFloor, levels[frameCount / 10])
        }
        val speech = noiseFloor * onsetRise
        var onset = vadStart
        var gap = 0
        var at = vadStart - onsetFrame
        while (at >= lower) {
            if (frameRms(at) > speech) {
                onset = at
                gap = 0
            } else {
                gap += onsetFrame
                if (gap > onsetGap) break
            }
            at -= onsetFrame
        }
        return maxOf(lower, onset - onsetPreRoll)
    }

    /** 在 `[searchBegin, searchEnd]` 区间内查找能量最低的 100ms 停顿谷底中点，避免长连续语音从音节中间硬切。 */
    private fun findMinEnergyValley(audio: FloatArray, searchBegin: Int, searchEnd: Int): Int {
        val win = SAMPLE_RATE / 10   // 1600 (100ms)
        val hop = SAMPLE_RATE / 50   // 320 (20ms)
        val lo = searchBegin.coerceIn(0, audio.size)
        val hi = searchEnd.coerceIn(lo, audio.size)
        if (hi - lo <= win) return hi
        var bestEnergy = Double.POSITIVE_INFINITY
        var bestMid = hi
        var pos = lo
        while (pos + win <= hi) {
            var energy = 0.0
            for (i in pos until pos + win) {
                val s = audio[i].toDouble()
                energy += s * s
            }
            if (energy < bestEnergy) {
                bestEnergy = energy
                bestMid = pos + win / 2
            }
            pos += hop
        }
        return bestMid
    }

    private fun appendSplitByValley(
        audio: FloatArray,
        begin: Int,
        end: Int,
        maxSpanSamples: Int,
        out: MutableList<AudioSpan>,
    ) {
        if (end <= begin) return
        if (maxSpanSamples <= 0 || (end - begin) <= maxSpanSamples) {
            out.add(AudioSpan(begin, end))
            return
        }
        val valleyWindow = SAMPLE_RATE * 4
        var cur = begin
        while (end - cur > maxSpanSamples) {
            val limit = cur + maxSpanSamples
            val minAdvance = cur + maxOf(SAMPLE_RATE, maxSpanSamples / 2)
            val searchLo = maxOf(minAdvance, limit - valleyWindow)
            var splitAt = findMinEnergyValley(audio, searchLo, limit)
            if (splitAt <= cur || splitAt > limit) splitAt = limit
            out.add(AudioSpan(cur, splitAt))
            cur = splitAt
        }
        if (end > cur) {
            out.add(AudioSpan(cur, end))
        }
    }

    /**
     * 把整句话完成后的 Silero VAD 片段合并为尽可能长的连续离线精校区间（单段不超过 `maxSpanSamples`），
     * 让句中停顿不再把整句切碎；对超过上限的连续语音自动寻找尾段 4s 内的最低能量谷底切分，
     * 同时对每段起点做起音回溯并保证互不重叠。
     */
    fun planOfflineDecodeSpans(
        audio: FloatArray,
        vadSegments: List<AudioSpan>,
        maxSpanSamples: Int,
    ): List<AudioSpan> {
        if (audio.isEmpty() || vadSegments.isEmpty()) return emptyList()
        val total = audio.size

        // 先合并间距 <= 100ms 的紧邻段（Silero VAD max_speech_duration 硬切产物），再按能量谷底切分
        val contiguousGap = SAMPLE_RATE / 10
        val blocks = ArrayList<AudioSpan>(vadSegments.size)
        for (raw in vadSegments) {
            val segStart = raw.begin.coerceIn(0, total)
            val segEnd = raw.end.coerceIn(segStart, total)
            if (segEnd <= segStart) continue
            if (blocks.isNotEmpty() && segStart - blocks.last().end <= contiguousGap) {
                blocks[blocks.lastIndex] = blocks.last().copy(end = maxOf(blocks.last().end, segEnd))
            } else {
                blocks.add(AudioSpan(segStart, segEnd))
            }
        }

        val merged = ArrayList<AudioSpan>(blocks.size)
        var prevSpanEnd = 0
        for (blk in blocks) {
            if (merged.isNotEmpty() &&
                (maxSpanSamples <= 0 || (blk.end - merged.last().begin) <= maxSpanSamples)
            ) {
                merged[merged.lastIndex] = merged.last().copy(end = blk.end)
                prevSpanEnd = blk.end
                continue
            }
            val onsetBegin = localVadSegmentStart(audio, blk.begin, prevSpanEnd)
            appendSplitByValley(audio, onsetBegin, blk.end, maxSpanSamples, merged)
            prevSpanEnd = blk.end
        }
        return merged
    }
}
