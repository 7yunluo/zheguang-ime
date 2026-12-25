// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.HanVariant

/**
 * 候选栏与候选面板的最终拼装。
 *
 * 服务层与评测回放共用这一份，量到的顺序才和用户看到的一致。
 */
object BarCandidates {

    /** 长度裁剪后至少留几条才算裁剪可信，少于它就用引擎原表。 */
    const val MIN_SHAPED = 3

    /** 混输候选只在这一档内按位置摆放，之后的候选保持原序。 */
    const val SORT_WINDOW = 32

    /** 常用字位表 lazy 加载一次，生僻字后置用。 */
    private val commonChars: BooleanArray? by lazy { CandidateOrder.loadCommonCharTable() }

    /** 后台预热常用字位表，避免首键在主线程读资源。 */
    fun warm() {
        commonChars
    }

    /**
     * 把引擎给的原始候选拼成最终列表。
     *
     * @param raw 引擎原始候选（含表情候选）
     * @param input 当前组字串
     * @param fullPinyin 26 键全拼或九键：按全拼音节数算长度
     * @param nineDigits 九键数字方案：没有确定切分，长度交给 rime
     * @param chinese 中文模式；非中文直接原样返回
     * @param userWords 用户词集合，命中时不当生僻词后置
     * @param priorityWords 需要强置顶的手动用户词，按优先级排好
     * @param softPriorityWords 需要温和前移至第 2 位起的应用专属词（仅在完整编码下生效，绝不劫持第 1 位）
     * @param learnedCandidates 自动学习词，按平滑对数几率参与排序
     * @param systemWeightOf 系统词典词频查询函数，非空时启用平滑对数几率竞争
     * @param incompletePrefix 是否为不完整前缀（如双拼 3 键 `uih`）；为 null 时按 [isIncompletePrefix] 自动判定
     * @param mixed 中英混输的摆放参数；为 null 时拉丁候选整批不要
     * @param rareChars 生僻字候选，整段接在最后，已有的候选不重复
     * @param blocked 长按删掉的词，只摘掉这几条，其他候选顺序不变
     * @param phrases 打出来的编码正好是快捷短语的名字，这几条摆在最前
     * @param syllables 音节数由调用方给定（粤拼这类非拼音方案），大于 0 时不再按拼音算
     * @param partitionRare 是否把常用字表外的候选挪到末尾；默认关闭，与电脑端 pipeline.cpp 对齐
     * @param symbol 快速打符号命中的符号，摆在第二位，首选还是引擎自己的第一条
     * @param guess 「猜你想打」产出的整句候选（桌面/硬件键盘模式摆在第二位；若与首选相同则不插入）
     */
    fun assemble(
        raw: List<String>,
        input: String,
        fullPinyin: Boolean,
        nineDigits: Boolean,
        chinese: Boolean,
        userWords: Set<String> = emptySet(),
        priorityWords: List<String> = emptyList(),
        mixed: MixedContext? = null,
        rareChars: List<String> = emptyList(),
        blocked: Set<String> = emptySet(),
        phrases: List<String> = emptyList(),
        syllables: Int = 0,
        partitionRare: Boolean = false,
        symbol: String? = null,
        learnedEnglish: List<String> = emptyList(),
        guess: String? = null,
        learnedCandidates: List<CandidateOrder.LearnedCandidate> = emptyList(),
        doublePinyinScheme: DoublePinyinScheme? = null,
        allowDoublePinyinAbbrev: Boolean = false,
        softPriorityWords: List<String> = emptyList(),
        systemWeightOf: ((String) -> Long)? = null,
        incompletePrefix: Boolean? = null,
    ): List<String> {
        if (!chinese) return raw
        // 表情挂在它那个词后面，裁剪与生僻字后置只针对词，排完再挂回去
        val (allWords, emojiByWord) = CandidateOrder.splitEmoji(raw)
        val words = if (mixed == null) allWords.filterNot { MixedCandidates.isLatin(it) } else allWords
        // 拉丁候选不参与长度裁剪与生僻字后置，单独摘出来按输入摆位置
        val (texts, rawLatin) = MixedCandidates.split(words)
        val latin = if (mixed != null && learnedEnglish.isNotEmpty()) {
            mergeLearnedLatin(learnedEnglish, rawLatin)
        } else {
            rawLatin
        }
        val effectiveMixed = when {
            mixed == null -> null
            learnedEnglish.isEmpty() -> mixed
            else -> mixed.copy(learnedWords = mixed.learnedWords + learnedEnglish)
        }
        val effectiveScheme = doublePinyinScheme
            ?: mixed?.takeIf { it.inputKind == GuessInputKind.DOUBLE_PINYIN }?.doublePinyinScheme
        val shaped = shape(texts, input, fullPinyin, nineDigits, syllables, effectiveScheme, allowDoublePinyinAbbrev)
        val filtered = withoutBlocked(shaped, blocked)
        // 生僻字后置默认不做（对齐电脑端 pipeline.cpp）：rime 的权重排序已经把生僻字排在后面，
        // 再按常用字表重切会把含生僻字的用户词拼出的整句推到末尾
        val partitioned = if (partitionRare) {
            CandidateOrder.partition(filtered, commonChars, userWords)
        } else {
            filtered
        }
        val ordered = MixedCandidates.place(
            partitioned,
            latin,
            input,
            nineDigits,
            effectiveMixed ?: MixedContext(),
            SORT_WINDOW,
        )
        val effectiveIncompletePrefix = incompletePrefix ?: isIncompletePrefix(
            input = input,
            fullPinyin = fullPinyin,
            nineDigits = nineDigits,
            syllables = syllables,
            doublePinyinScheme = effectiveScheme,
        )
        val learnedRanked = CandidateOrder.rankWithLearnedBoost(
            candidates = ordered,
            learned = learnedCandidates,
            systemWeightOf = systemWeightOf,
            incompletePrefix = effectiveIncompletePrefix,
        )
        val softPromoted = if (effectiveIncompletePrefix || softPriorityWords.isEmpty()) {
            learnedRanked
        } else {
            CandidateOrder.promoteToSecondSlot(learnedRanked, softPriorityWords)
        }
        val promoted = CandidateOrder.promote(softPromoted, priorityWords)
        val kept = withoutBlocked(promoted, blocked)
        val result = CandidateOrder.attachEmoji(appendRare(kept, rareChars), emojiByWord)
        return withGuess(withSymbol(withPhrases(result, phrases), symbol), guess)
    }

    /** 判断当前输入编码是否为不完整前缀（如小鹤 3 键 `uih`、全拼半截声母 `shih`）。 */
    fun isIncompletePrefix(
        input: String,
        fullPinyin: Boolean,
        nineDigits: Boolean,
        syllables: Int = 0,
        doublePinyinScheme: DoublePinyinScheme? = null,
    ): Boolean {
        if (nineDigits || syllables > 0 || input.isEmpty()) return false
        val normalized = input.trim().lowercase()
        if (normalized.isEmpty()) return false
        val parts = normalized.split(PreeditText.SEPARATOR).filter { it.isNotEmpty() }
        if (parts.isEmpty()) return false
        if (fullPinyin) {
            return parts.any { part ->
                val clean = part.filter { it in 'a'..'z' }
                clean.isNotEmpty() && !Correction.strictSplits(clean)
            }
        }
        val allowSemi = doublePinyinScheme == null || doublePinyinScheme == DoublePinyinScheme.MICROSOFT
        return parts.any { part ->
            val clean = part.filter { it in 'a'..'z' || (allowSemi && it == ';') }
            if (clean.isEmpty()) return@any false
            if (clean.length % 2 != 0) return@any true
            if (doublePinyinScheme != null) {
                DoublePinyin.decode(clean, doublePinyinScheme, limit = 1).none { !it.partial }
            } else {
                false
            }
        }
    }

    /** 把自学习英文词并到拉丁候选最前，纯英文按小写编码去重并保留学过的大小写，中英混词不动。 */
    private fun mergeLearnedLatin(learned: List<String>, rawLatin: List<String>): List<String> {
        val result = ArrayList<String>(learned.size + rawLatin.size)
        val seenCodes = HashSet<String>(learned.size)
        for (word in learned) {
            val code = MixedWordCodes.englishCode(word)
            if (code.isNotEmpty() && seenCodes.add(code)) {
                result.add(word)
            }
        }
        for (word in rawLatin) {
            if (!MixedCandidates.hasHan(word)) {
                val code = MixedWordCodes.englishCode(word)
                if (code.isNotEmpty() && code in seenCodes) continue
            }
            result.add(word)
        }
        return result
    }

    /** 符号摆在第二位：第一位永远是引擎自己的首选，已经在候选里就不动它。 */
    private fun withSymbol(ordered: List<String>, symbol: String?): List<String> {
        if (symbol == null || symbol in ordered) return ordered
        val at = minOf(1, ordered.size)
        val result = ArrayList<String>(ordered.size + 1)
        result.addAll(ordered.subList(0, at))
        result.add(symbol)
        result.addAll(ordered.subList(at, ordered.size))
        return result
    }

    /** 「猜你想打」摆在第二位：第一位保留引擎原首选；若猜测词已排在后面，则挪至第二位去重。 */
    fun withGuess(ordered: List<String>, guess: String?): List<String> {
        if (guess.isNullOrEmpty() || ordered.isEmpty()) return ordered
        if (ordered.first() == guess) return ordered
        val result = ArrayList<String>(ordered.size + 1)
        result.add(ordered[0])
        result.add(guess)
        for (index in 1 until ordered.size) {
            val item = ordered[index]
            if (item != guess) result.add(item)
        }
        return result
    }

    /** 快捷短语摆最前：后面同名的候选让位，免得同一条看到两遍。 */
    private fun withPhrases(ordered: List<String>, phrases: List<String>): List<String> {
        if (phrases.isEmpty()) return ordered
        val shown = phrases.toHashSet()
        return phrases + ordered.filterNot { it in shown }
    }

    /** 去掉长按删掉的词：置顶之后再滤，用户词注入进来的那几条也挡得住。 */
    private fun withoutBlocked(ordered: List<String>, blocked: Set<String>): List<String> {
        if (blocked.isEmpty()) return ordered
        return ordered.filterNot { it in blocked || HanVariant.toSimplified(it) in blocked }
    }

    /** 生僻字接在最后：已经出现过的候选不再重复，顺序沿用交给它的顺序。 */
    private fun appendRare(ordered: List<String>, rareChars: List<String>): List<String> {
        if (rareChars.isEmpty()) return ordered
        val seen = ordered.toHashSet()
        val result = ArrayList<String>(ordered.size + rareChars.size)
        result.addAll(ordered)
        for (word in rareChars) {
            if (seen.add(word)) result.add(word)
        }
        return result
    }

    /** 候选栏这一档裁剪后至少要留几条，不够就该往后多读引擎候选。 */
    const val FILL_TARGET = 8

    /**
     * 长度裁剪后还剩几条中文候选（不含表情与拉丁候选）；九键或算不出音节数时就是原表条数。
     *
     * 服务按它判断当前这一档是否被超长候选占满。
     */
    fun shapedCount(
        raw: List<String>,
        input: String,
        fullPinyin: Boolean,
        nineDigits: Boolean,
        chinese: Boolean,
        syllables: Int = 0,
        doublePinyinScheme: DoublePinyinScheme? = null,
        allowDoublePinyinAbbrev: Boolean = false,
    ): Int {
        val expected = if (!chinese || nineDigits) {
            0
        } else {
            expectedLength(input, fullPinyin, syllables, doublePinyinScheme, allowDoublePinyinAbbrev)
        }
        var count = 0
        for (word in raw) {
            if (CandidateOrder.isEmoji(word) || MixedCandidates.isLatin(word)) continue
            if (expected <= 0 || CandidateLength.matches(word, expected)) count++
        }
        return count
    }

    private fun expectedRange(
        input: String,
        fullPinyin: Boolean,
        syllables: Int,
        doublePinyinScheme: DoublePinyinScheme? = null,
        allowDoublePinyinAbbrev: Boolean = false,
    ): IntRange =
        if (syllables > 0) {
            syllables..syllables
        } else if (fullPinyin) {
            CandidateLength.fullPinyinRange(input)
        } else {
            CandidateLength.doublePinyinRange(input, doublePinyinScheme, allowDoublePinyinAbbrev)
        }

    private fun expectedLength(
        input: String,
        fullPinyin: Boolean,
        syllables: Int,
        doublePinyinScheme: DoublePinyinScheme? = null,
        allowDoublePinyinAbbrev: Boolean = false,
    ): Int = expectedRange(input, fullPinyin, syllables, doublePinyinScheme, allowDoublePinyinAbbrev).last

    /**
     * 按气泡里的音节数给候选分长短：不超长的在前，超长的整体挪到后面。
     *
     * 不删除任何候选；当不超长候选仅 1–2 条时：
     * - 若超长补全溢出（≥2 条），依然把不超长候选全部护在前面，避免等长词被补全淹没；
     * - 若仅 1 条超长候选，仍把精确等长候选提到超长候选之前，短字保留相对位置。
     */
    private fun shape(
        words: List<String>,
        input: String,
        fullPinyin: Boolean,
        nineDigits: Boolean,
        syllables: Int,
        doublePinyinScheme: DoublePinyinScheme? = null,
        allowDoublePinyinAbbrev: Boolean = false,
    ): List<String> {
        if (nineDigits) return words
        val range = expectedRange(input, fullPinyin, syllables, doublePinyinScheme, allowDoublePinyinAbbrev)
        val expectedMax = range.last
        if (expectedMax <= 0) return words
        val inside = ArrayList<String>(words.size)
        val over = ArrayList<String>()
        for (word in words) {
            if (CandidateLength.matches(word, expectedMax)) inside.add(word) else over.add(word)
        }
        if (over.isEmpty() || inside.isEmpty()) return words
        if (inside.size >= MIN_SHAPED || over.size >= 2) {
            inside.addAll(over)
            return inside
        }
        // inside.size in 1..2 && over.size == 1：把精确等长候选提到超长候选之前，不改变其余相对顺序
        val exactIndices = ArrayList<Int>(inside.size)
        for (i in words.indices) {
            val han = CandidateLength.hanCount(words[i])
            if (han in range) exactIndices.add(i)
        }
        if (exactIndices.isEmpty()) return words
        val promoted = HashSet<Int>(exactIndices.size)
        val result = ArrayList<String>(words.size)
        for (idx in exactIndices) {
            promoted.add(idx)
            result.add(words[idx])
        }
        for (i in words.indices) {
            if (i !in promoted) result.add(words[i])
        }
        return result
    }
}
