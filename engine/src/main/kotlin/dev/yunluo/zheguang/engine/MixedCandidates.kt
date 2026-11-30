// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.Syllables


/**
 * 中英混输的摆放参数。
 *
 * @param pinyinValid 整串输入能不能切成合法拼音；九键不看这一项
 * @param learnedWords 本机自学习的英文词集合（精确词面）
 */
class MixedContext(
    val pinyinValid: Boolean = true,
    val learnedWords: Set<String> = emptySet(),
)

/**
 * 中英混输：把含字母的候选（英文词与中英混词）从中文候选里摘出来摆回中文候选里。
 *
 * 有中文候选时英文不占首位：短英文靠后，长英文排在第一条中文之后；
 * 整串是合法拼音时纯英文整批不要，混词保留；输入超过四个键且完全不像拼音时长英文可以置顶，
 * 其余情况只有中文候选与混词都为空时英文才允许置顶。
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

    /** 纯英文候选的词面长度上限：不超过它的让到排序窗口之后。 */
    const val SHORT_ENGLISH_LETTERS = 4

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
     * 把拉丁候选插回中文候选里。
     *
     * @param chinese 已排好序的中文候选
     * @param latin 拉丁候选，保持引擎顺序
     * @param input 当前组字串
     * @param nineDigits 九键数字方案：按读得通拼音摆，没有补全，英文前排只放一条
     * @param sortWindow 中文排序窗口，让位的候选接在它后面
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
        val pinyinLike = context.pinyinValid || looksLikePinyin(input)
        // 整串是合法拼音时不查静态纯英文（但放行用户自学习的整码长词/含大写词）；像拼音时按长度筛补全，完全不像时全放
        val visibleLatin = when {
            nineDigits || !pinyinLike -> latin
            context.pinyinValid -> latin.filter {
                hasHan(it) || isLearnedAllowedOnPinyin(it, input, context.learnedWords)
            }
            else -> latin.filter {
                hasHan(it) || shouldShowEnglish(it, input, it in context.learnedWords)
            }
        }
        if (visibleLatin.isEmpty()) return chinese
        val mixed = ArrayList<String>(visibleLatin.size)
        val english = ArrayList<String>(visibleLatin.size)
        val completions = ArrayList<String>()
        for (word in visibleLatin) {
            when {
                hasHan(word) -> mixed.add(word)
                // 九键只有整码命中，输入是数字，比不出补全
                !nineDigits && isCompletion(word, input) -> completions.add(word)
                else -> english.add(word)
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
            val placed = insertAt(head, NINE_ENGLISH_SLOT, english.take(NINE_ENGLISH_LIMIT))
            return append(placed, english.drop(NINE_ENGLISH_LIMIT) + leftover)
        }
        // 输入超过四个键且完全不像拼音时，长英文可以置顶
        if (!pinyinLike && keys > SHORT_ENGLISH_LETTERS) {
            val lead = english.filterNot { isShortEnglish(it) } +
                allowed.filterNot { isShortEnglish(it) }
            if (lead.isNotEmpty()) {
                val short = english.filter { isShortEnglish(it) } +
                    allowed.filter { isShortEnglish(it) }
                return append(insertAt(chinese, 0, lead + mixed), short + leftover)
            }
        }
        // 读不成完整拼音且中文候选一个都没有时英文才允许置顶
        if (chinese.isEmpty() && mixed.isEmpty()) {
            return append(insertAt(chinese, 0, english + allowed), leftover)
        }
        // 短英文与短补全让到排序窗口之后，长英文与长补全接在混词后面；
        // 合法拼音下放行的含大写自学习词（如 API / iOS）也跟在前排，避免被推到 32 名之后
        val front = ArrayList<String>(english.size + allowed.size)
        val late = ArrayList<String>(english.size + allowed.size)
        for (word in english + allowed) {
            val promoteShortLearned = word in context.learnedWords &&
                isExactEnglish(word, input) && word.any { it in 'A'..'Z' }
            if (isShortEnglish(word) && !promoteShortLearned) late.add(word) else front.add(word)
        }
        var placed = insertAt(chinese, MIXED_SLOT, mixed)
        placed = insertAt(placed, MIXED_SLOT + mixed.size, front)
        return append(insertAt(placed, minOf(placed.size, sortWindow), late), leftover)
    }

    /** 纯英文候选：有字母、没有汉字。 */
    private fun isPureEnglish(word: String): Boolean = isLatin(word) && !hasHan(word)

    /** 纯英文候选是不是整码匹配：编码与整串输入一致，大小写、撇号与分隔符不影响。 */
    private fun isExactEnglish(word: String, input: String): Boolean =
        isPureEnglish(word) && MixedWordCodes.englishCode(word) == inputCode(input)

    /** 纯英文候选的词面是否不超过 [SHORT_ENGLISH_LETTERS] 个字母。 */
    private fun isShortEnglish(word: String): Boolean =
        MixedWordCodes.englishCode(word).length <= SHORT_ENGLISH_LETTERS

    /** 输入像不像拼音：整串能切满，或前面能切成音节、只剩一个字母没切；单个声母也算。 */
    private fun looksLikePinyin(input: String): Boolean {
        val code = inputCode(input)
        if (code.isEmpty()) return false
        if (code.length <= 2 && code in Syllables.INITIALS) return true
        val split = PinyinSegmenter.FULL_PINYIN.split(code)
        return split.syllables.isNotEmpty() && split.rest.length <= 1
    }

    /** 整串是合法拼音时，只放行用户自学习的整码长词（>4 字母）或含大写的整码词（如 API / iOS / ZheGuang）。 */
    private fun isLearnedAllowedOnPinyin(word: String, input: String, learnedWords: Set<String>): Boolean {
        if (learnedWords.isEmpty() || word !in learnedWords) return false
        if (!isExactEnglish(word, input)) return false
        return !isShortEnglish(word) || word.any { it in 'A'..'Z' }
    }

    /** 像拼音时，英文候选的字母数要和输入一致；长词只放高匹配的前缀补全（自学习词输入满 4 键即放行前缀补全）。 */
    private fun shouldShowEnglish(word: String, input: String, learned: Boolean = false): Boolean {
        val code = MixedWordCodes.englishCode(word)
        val prefix = inputCode(input)
        val length = prefix.length
        if (length == 0) return true
        val diff = code.length - length
        if (diff == 0) return true
        if (learned && length >= 4 && code.startsWith(prefix)) return true
        return length >= 4 && code.startsWith(prefix) && diff in 1..2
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
