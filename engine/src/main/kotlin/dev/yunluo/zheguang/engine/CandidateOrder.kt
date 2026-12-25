// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.HanVariant
import dev.yunluo.zheguang.core.UserPriorityOrder
import java.io.InputStream
import kotlin.math.abs
import kotlin.math.ln

/**
 * 候选排序：常用字组成的候选排前面，含生僻字/繁体异体的排后面。
 *
 * 集合外的字（标点、字母、emoji）不算生僻，按原样处理。
 */
object CandidateOrder {

    /** 一条参与候选栏个人排序的自动学习/导入用户词。 */
    data class LearnedCandidate(
        val word: String,
        val count: Int,
        val recentAt: Long = 0L,
        val score: Double = 0.0,
    )

    private const val RESOURCE = "/common_chars.txt"

    private const val VARIATION_SELECTOR = 0xFE0F
    private const val ZERO_WIDTH_JOINER = 0x200D
    private const val KEYCAP = 0x20E3

    /** 汉字基本区区间。 */
    private const val CJK_MIN = 0x4E00
    private const val CJK_MAX = 0x9FFF

    /** 汉字扩展区 A 区间。 */
    private const val CJK_EXT_A_MIN = 0x3400
    private const val CJK_EXT_A_MAX = 0x4DBF

    /** 汉字扩展区 B 及以后的区间，字都在 BMP 之外。 */
    private const val CJK_EXT_B_MIN = 0x20000
    private const val CJK_EXT_B_MAX = 0x3FFFF

    /** 英格兰 / 苏格兰 / 威尔士那三面旗用 tag 字符写字，落在 U+E0020–U+E007F。 */
    private const val TAG_MIN = 0xE0020
    private const val TAG_MAX = 0xE007F

    /** 从资源里读常用字集合，读不到时返回空集（等于不排序）。 */
    fun loadCommonChars(): Set<Char> {
        val stream: InputStream = CandidateOrder::class.java.getResourceAsStream(RESOURCE) ?: return emptySet()
        return stream.use { input ->
            input.bufferedReader(Charsets.UTF_8).readText().trim().toCollection(HashSet())
        }
    }

    /** 从资源里读常用字位表（免装箱查表），读不到时返回 null。 */
    fun loadCommonCharTable(): BooleanArray? {
        val stream: InputStream = CandidateOrder::class.java.getResourceAsStream(RESOURCE) ?: return null
        val text = stream.use { it.bufferedReader(Charsets.UTF_8).readText().trim() }
        if (text.isEmpty()) return null
        return BooleanArray(65536).apply {
            for (i in 0 until text.length) this[text[i].code] = true
        }
    }

    /**
     * 把候选分成「全是常用字（或用户词库词）」和「含生僻字」两段，各自保持原顺序。
     *
     * @param common 常用字集合，空集时原样返回
     * @param userWords 用户词集合，命中时一律视为常用词不后置。词库存的是简体，
     *   繁体模式下候选是繁体，比对前要把候选归一，否则用户词会被当成生僻词后置
     */
    fun partition(
        candidates: List<String>,
        common: Set<Char>,
        userWords: Set<String> = emptySet(),
    ): List<String> {
        if (common.isEmpty() || candidates.size < 2) return candidates
        return partitionWith(candidates, userWords) { word -> isCommon(word, common) }
    }

    /** 常用字位表版本，免去每次查字符的 `Char` 装箱。 */
    fun partition(
        candidates: List<String>,
        common: BooleanArray?,
        userWords: Set<String> = emptySet(),
    ): List<String> {
        if (common == null || candidates.size < 2) return candidates
        return partitionWith(candidates, userWords) { word -> isCommon(word, common) }
    }

    private inline fun partitionWith(
        candidates: List<String>,
        userWords: Set<String>,
        commonCheck: (String) -> Boolean,
    ): List<String> {
        val commonList = ArrayList<String>(candidates.size)
        val rareList = ArrayList<String>()
        for (word in candidates) {
            if (isUserWord(word, userWords) || commonCheck(word)) {
                commonList.add(word)
            } else {
                rareList.add(word)
            }
        }
        if (rareList.isEmpty()) return candidates
        commonList.addAll(rareList)
        return commonList
    }

    /**
     * 把用户词按给定顺序提到最前并去重；候选里没有的词也会补进来。
     */
    fun promote(
        candidates: List<String>,
        priority: List<String>,
    ): List<String> {
        if (priority.isEmpty()) return candidates
        val seen = HashSet<String>(candidates.size + priority.size)
        return buildList(candidates.size + priority.size) {
            for (word in priority) if (seen.add(word)) add(word)
            for (word in candidates) if (seen.add(word)) add(word)
        }
    }

    /**
     * 把软置顶候选（如当前应用专属词）温和提到第 2 位起并去重，严格保护第 1 位首选不被劫持。
     */
    fun promoteToSecondSlot(
        candidates: List<String>,
        softPriority: List<String>,
    ): List<String> {
        if (softPriority.isEmpty() || candidates.size < 2) return candidates
        val top = candidates.first()
        val seen = HashSet<String>(candidates.size + softPriority.size)
        seen.add(top)
        val toInsert = ArrayList<String>(softPriority.size)
        for (word in softPriority) {
            if (word.isNotEmpty() && seen.add(word)) toInsert.add(word)
        }
        if (toInsert.isEmpty()) return candidates
        return buildList(candidates.size + toInsert.size) {
            add(top)
            addAll(toInsert)
            for (i in 1 until candidates.size) {
                val word = candidates[i]
                if (seen.add(word)) add(word)
            }
        }
    }

    /**
     * 按个人使用记录调整候选顺序，采用防单次劫持与首位肌肉记忆保护的平滑对数几率排序。
     *
     * - 30 分钟近期热槽降级为第 2 位热槽，绝不凭近期时间戳压过长期更强的第 1 位首选；
     * - 完整编码下，真实个人词（`count >= 2`、强得分 `score >= 2.5`、或词典外自造新词）可竞争第 1 位；
     *   系统已有词仅有 1 次选中时不抢占系统首选，平滑落第 2 位；
     * - 不完整前缀（[incompletePrefix] 为真，如 3 键双拼 `uih`）严格保护高频系统首选：
     *   禁止通过热槽、余温或词典外 OOV 快车道劫持第 1 位，且低次 OOV 词按效用排在常见系统词之后；
     * - 传入 [systemWeightOf]（或不完整前缀回退位次先验）时按 [UserPriorityOrder.combinedUtility] 统一竞争。
     */
    fun rankWithLearnedBoost(
        candidates: List<String>,
        learned: List<LearnedCandidate>,
        systemWeightOf: ((String) -> Long)? = null,
        incompletePrefix: Boolean = false,
    ): List<String> {
        if (learned.isEmpty()) return candidates

        fun effectiveScore(item: LearnedCandidate): Double =
            if (item.score > 0.0) item.score else ln(1.0 + item.count.coerceAtLeast(0).toDouble())

        val learnedByWord = LinkedHashMap<String, LearnedCandidate>(learned.size)
        val learnedOrder = HashMap<String, Int>(learned.size)
        for ((index, item) in learned.withIndex()) {
            if (item.word.isEmpty()) continue
            val eff = effectiveScore(item)
            val previous = learnedByWord[item.word]
            if (previous == null) {
                learnedByWord[item.word] = item.copy(score = eff)
                learnedOrder[item.word] = index
            } else {
                val mergedCount = maxOf(previous.count, item.count)
                val mergedRecent = maxOf(previous.recentAt, item.recentAt)
                val mergedScore = maxOf(previous.score, eff)
                if (mergedCount != previous.count || mergedRecent != previous.recentAt ||
                    mergedScore != previous.score
                ) {
                    learnedByWord[item.word] = LearnedCandidate(item.word, mergedCount, mergedRecent, mergedScore)
                }
            }
        }
        if (learnedByWord.isEmpty()) return candidates

        // 主序严格按长期个人强度（score -> count），recentAt 仅作同分次序与第 2 位热槽，不再字典序抢占首位
        val comparator = Comparator<LearnedCandidate> { a, b ->
            if (abs(a.score - b.score) > 1e-9) return@Comparator b.score.compareTo(a.score)
            if (a.count != b.count) return@Comparator b.count.compareTo(a.count)
            if (a.recentAt != b.recentAt) return@Comparator b.recentAt.compareTo(a.recentAt)
            (learnedOrder[a.word] ?: Int.MAX_VALUE).compareTo(learnedOrder[b.word] ?: Int.MAX_VALUE)
        }

        val boostedWords = learnedByWord.values.sortedWith(comparator)
        if (candidates.isEmpty()) {
            return applyHotSlotSecond(boostedWords).map { it.word }
        }

        val candidateSet = candidates.toHashSet()
        val systemTop = candidates.first()

        if (systemWeightOf != null || incompletePrefix) {
            return rankWithSmoothLogOdds(
                candidates = candidates,
                candidateSet = candidateSet,
                boostedWords = boostedWords,
                learnedByWord = learnedByWord,
                systemWeightOf = systemWeightOf ?: { 0L },
                incompletePrefix = incompletePrefix,
            )
        }

        val topEligible = ArrayList<LearnedCandidate>(boostedWords.size)
        val guardedOneOffs = ArrayList<LearnedCandidate>()
        for (item in boostedWords) {
            val inSystem = item.word in candidateSet
            val canTop = item.word == systemTop || UserPriorityOrder.canClaimTopSlot(
                count = item.count,
                recentAt = item.recentAt,
                score = item.score,
                inSystemCandidates = inSystem,
                incompletePrefix = false,
            )
            if (canTop) {
                topEligible.add(item)
            } else {
                guardedOneOffs.add(item)
            }
        }

        val result = ArrayList<String>(candidates.size + boostedWords.size)
        val seen = HashSet<String>(candidates.size + boostedWords.size)
        val slot1Word: String
        val remainingEligible: List<LearnedCandidate>
        if (topEligible.isNotEmpty()) {
            slot1Word = topEligible[0].word
            remainingEligible = topEligible.subList(1, topEligible.size)
        } else {
            slot1Word = systemTop
            remainingEligible = emptyList()
        }
        if (seen.add(slot1Word)) result.add(slot1Word)

        // 第 2 位热槽：除第 1 位外，30 分钟内刚学过的词按最近时间紧随第 1 位之后
        val hotSlot2 = ArrayList<LearnedCandidate>()
        val restEligible = ArrayList<LearnedCandidate>(remainingEligible.size)
        val restGuarded = ArrayList<LearnedCandidate>(guardedOneOffs.size)
        for (item in remainingEligible) {
            if (item.recentAt > 0L) hotSlot2.add(item) else restEligible.add(item)
        }
        for (item in guardedOneOffs) {
            if (item.recentAt > 0L) hotSlot2.add(item) else restGuarded.add(item)
        }
        hotSlot2.sortByDescending { it.recentAt }
        for (item in hotSlot2) if (seen.add(item.word)) result.add(item.word)
        for (item in restEligible) if (seen.add(item.word)) result.add(item.word)
        for (item in restGuarded) if (seen.add(item.word)) result.add(item.word)
        for (word in candidates) if (seen.add(word)) result.add(word)
        return result
    }

    private fun applyHotSlotSecond(sorted: List<LearnedCandidate>): List<LearnedCandidate> {
        if (sorted.size < 2) return sorted
        val recentTail = ArrayList<LearnedCandidate>()
        val restTail = ArrayList<LearnedCandidate>(sorted.size - 1)
        for (i in 1 until sorted.size) {
            val item = sorted[i]
            if (item.recentAt > 0L) recentTail.add(item) else restTail.add(item)
        }
        if (recentTail.isEmpty()) return sorted
        recentTail.sortByDescending { it.recentAt }
        return ArrayList<LearnedCandidate>(sorted.size).apply {
            add(sorted[0])
            addAll(recentTail)
            addAll(restTail)
        }
    }

    private fun rankWithSmoothLogOdds(
        candidates: List<String>,
        candidateSet: Set<String>,
        boostedWords: List<LearnedCandidate>,
        learnedByWord: Map<String, LearnedCandidate>,
        systemWeightOf: (String) -> Long,
        incompletePrefix: Boolean,
    ): List<String> {
        val rankOf = HashMap<String, Int>(candidates.size)
        for (i in candidates.indices) {
            rankOf.putIfAbsent(candidates[i], i)
        }
        val systemTop = candidates.first()
        val oovLearned = boostedWords.filter { it.word !in candidateSet }
        val inSystemLearned = boostedWords.filter { it.word in candidateSet }

        val topLearned = learnedByWord[systemTop]
        val topWeight = systemWeightOf(systemTop)
        val topUtility = UserPriorityOrder.combinedUtility(
            systemWeight = topWeight,
            systemRank = 0,
            personalCount = topLearned?.count ?: 0,
            recentAt = 0L,
            personalScore = topLearned?.score ?: 0.0,
            incompletePrefix = incompletePrefix,
        )

        val aboveTop = ArrayList<Pair<LearnedCandidate, Double>>()
        val recentSlot2 = ArrayList<LearnedCandidate>()
        val belowTop = ArrayList<Pair<LearnedCandidate, Double>>()

        for (item in inSystemLearned) {
            if (item.word == systemTop) continue
            val rank = rankOf[item.word] ?: candidates.size
            val itemWeight = systemWeightOf(item.word)
            val util = UserPriorityOrder.combinedUtility(
                systemWeight = itemWeight,
                systemRank = rank,
                personalCount = item.count,
                recentAt = 0L,
                personalScore = item.score,
                incompletePrefix = incompletePrefix,
            )
            val canTop = UserPriorityOrder.canClaimTopSlot(
                count = item.count,
                recentAt = item.recentAt,
                score = item.score,
                inSystemCandidates = true,
                incompletePrefix = incompletePrefix,
            ) && (
                !incompletePrefix || UserPriorityOrder.canDominateIncompletePrefixTopSlot(
                    candSystemWeight = itemWeight,
                    candSystemRank = rank,
                    candCount = item.count,
                    topSystemWeight = topWeight,
                    topCount = topLearned?.count ?: 0,
                )
            )
            if (canTop && util > topUtility) {
                aboveTop.add(item to util)
            } else if (item.recentAt > 0L) {
                recentSlot2.add(item)
            } else {
                belowTop.add(item to util)
            }
        }
        aboveTop.sortByDescending { it.second }

        val result = ArrayList<String>(candidates.size + oovLearned.size)
        val seen = HashSet<String>(candidates.size + oovLearned.size)

        if (!incompletePrefix) {
            val remainingAbove = ArrayList<Pair<LearnedCandidate, Double>>()
            if (oovLearned.isNotEmpty() && aboveTop.isEmpty()) {
                val topOov = oovLearned[0]
                if (seen.add(topOov.word)) result.add(topOov.word)
                val otherOov = ArrayList<LearnedCandidate>()
                for (i in 1 until oovLearned.size) {
                    val item = oovLearned[i]
                    if (item.recentAt > 0L) recentSlot2.add(item) else otherOov.add(item)
                }
                recentSlot2.sortByDescending { it.recentAt }
                for (item in recentSlot2) if (seen.add(item.word)) result.add(item.word)
                for (item in otherOov) if (seen.add(item.word)) result.add(item.word)
                if (seen.add(systemTop)) result.add(systemTop)
            } else if (aboveTop.isNotEmpty()) {
                if (seen.add(aboveTop[0].first.word)) result.add(aboveTop[0].first.word)
                for (i in 1 until aboveTop.size) {
                    val pair = aboveTop[i]
                    if (pair.first.recentAt > 0L) recentSlot2.add(pair.first) else remainingAbove.add(pair)
                }
                val nonRecentOov = ArrayList<LearnedCandidate>()
                for (item in oovLearned) {
                    if (item.recentAt > 0L) recentSlot2.add(item) else nonRecentOov.add(item)
                }
                recentSlot2.sortByDescending { it.recentAt }
                for (item in recentSlot2) if (seen.add(item.word)) result.add(item.word)
                for (item in nonRecentOov) if (seen.add(item.word)) result.add(item.word)
                for ((item, _) in remainingAbove) if (seen.add(item.word)) result.add(item.word)
                if (seen.add(systemTop)) result.add(systemTop)
            } else {
                if (seen.add(systemTop)) result.add(systemTop)
                recentSlot2.sortByDescending { it.recentAt }
                for (item in recentSlot2) if (seen.add(item.word)) result.add(item.word)
            }
            belowTop.sortByDescending { it.second }
            for ((item, _) in belowTop) if (seen.add(item.word)) result.add(item.word)
            for (word in candidates) if (seen.add(word)) result.add(word)
            return result
        }

        // 不完整前缀（如 uih）：
        // 1) 首位严格保护（仅压倒性长期次数胜者可超越 systemTop，OOV 与热槽绝不抢首位）；
        // 2) 第 2 位保留系统内热槽词（OOV 词不享有不完整前缀热槽）；
        // 3) 其余学习词（含 OOV 词如「是会」）与未学习系统候选（如「是很」「事后」）按平滑效用公平归并。
        val remainingAbove = ArrayList<Pair<LearnedCandidate, Double>>()
        if (aboveTop.isNotEmpty()) {
            if (seen.add(aboveTop[0].first.word)) result.add(aboveTop[0].first.word)
            for (i in 1 until aboveTop.size) {
                val pair = aboveTop[i]
                if (pair.first.recentAt > 0L) recentSlot2.add(pair.first) else remainingAbove.add(pair)
            }
            recentSlot2.sortByDescending { it.recentAt }
            for (item in recentSlot2) if (seen.add(item.word)) result.add(item.word)
            for ((item, _) in remainingAbove) if (seen.add(item.word)) result.add(item.word)
            if (seen.add(systemTop)) result.add(systemTop)
        } else {
            if (seen.add(systemTop)) result.add(systemTop)
            recentSlot2.sortByDescending { it.recentAt }
            for (item in recentSlot2) if (seen.add(item.word)) result.add(item.word)
        }

        val tailLearned = ArrayList<Pair<String, Double>>(belowTop.size + oovLearned.size)
        for ((item, util) in belowTop) {
            if (item.word !in seen) tailLearned.add(item.word to util)
        }
        for (item in oovLearned) {
            if (item.word !in seen) {
                val util = UserPriorityOrder.combinedUtility(
                    systemWeight = 0L,
                    systemRank = -1,
                    personalCount = item.count,
                    recentAt = 0L,
                    personalScore = item.score,
                    incompletePrefix = true,
                )
                tailLearned.add(item.word to util)
            }
        }
        tailLearned.sortByDescending { it.second }

        val tailSystem = ArrayList<Pair<String, Double>>(candidates.size)
        for (i in candidates.indices) {
            val word = candidates[i]
            if (word in seen || word in learnedByWord) continue
            val sysUtil = UserPriorityOrder.combinedUtility(
                systemWeight = systemWeightOf(word),
                systemRank = i,
                personalCount = 0,
                incompletePrefix = true,
            )
            tailSystem.add(word to sysUtil)
        }

        var li = 0
        var si = 0
        while (li < tailLearned.size && si < tailSystem.size) {
            if (tailLearned[li].second >= tailSystem[si].second) {
                val w = tailLearned[li++].first
                if (seen.add(w)) result.add(w)
            } else {
                val w = tailSystem[si++].first
                if (seen.add(w)) result.add(w)
            }
        }
        while (li < tailLearned.size) {
            val w = tailLearned[li++].first
            if (seen.add(w)) result.add(w)
        }
        while (si < tailSystem.size) {
            val w = tailSystem[si++].first
            if (seen.add(w)) result.add(w)
        }
        for (word in candidates) if (seen.add(word)) result.add(word)
        return result
    }

    /** 是不是用户词库里的词；集合为空时直接放过，免得白归一。 */
    internal fun isUserWord(word: String, userWords: Set<String>): Boolean {
        if (userWords.isEmpty()) return false
        return word in userWords || HanVariant.toSimplified(word) in userWords
    }

    private fun isCommon(word: String, common: Set<Char>): Boolean {
        if (word.isEmpty()) return true
        // 按码点遍历：扩展区汉字是代理对，按 Char 判区间会漏掉
        var index = 0
        while (index < word.length) {
            val codePoint = word.codePointAt(index)
            // 非汉字（标点、字母、emoji）不参与生僻判断
            if (isHan(codePoint) && !isCommonChar(codePoint, common)) return false
            index += Character.charCount(codePoint)
        }
        return true
    }

    internal fun isCommon(word: String, common: BooleanArray): Boolean {
        if (word.isEmpty()) return true
        var index = 0
        while (index < word.length) {
            val codePoint = word.codePointAt(index)
            if (isHan(codePoint) && (codePoint > CJK_MAX || !common[codePoint])) return false
            index += Character.charCount(codePoint)
        }
        return true
    }

    /** 这个词里有没有汉字（含扩展区）。 */
    fun hasHan(word: String): Boolean {
        var index = 0
        while (index < word.length) {
            val codePoint = word.codePointAt(index)
            if (isHan(codePoint)) return true
            index += Character.charCount(codePoint)
        }
        return false
    }

    /** 汉字：基本区、扩展区 A、扩展区 B 及以后。 */
    private fun isHan(codePoint: Int): Boolean = when (codePoint) {
        in CJK_MIN..CJK_MAX -> true
        in CJK_EXT_A_MIN..CJK_EXT_A_MAX -> true
        in CJK_EXT_B_MIN..CJK_EXT_B_MAX -> true
        else -> false
    }

    /** 常用字集合只收 BMP 的字，扩展区汉字一律当生僻。 */
    private fun isCommonChar(codePoint: Int, common: Set<Char>): Boolean =
        codePoint <= CJK_MAX && codePoint.toChar() in common

    /**
     * 候选整条都由表情与符号区的字组成。
     *
     * 不能只看「有没有大于 0x1F000 的码点」——CJK 扩展区的生僻字（𬬸 这类）也在那之上；
     * 带变体选择符的写法（㊙️ ©️ ™️ 这类）在 BMP 里没有固定区间，认选择符最省事；
     * 旗子还可能是「黑旗 + tag 字符」拼出来的，tag 字符要当修饰符放过；
     * 数字、`#`、`*` 只有拼成键帽（带 U+20E3）时才算表情。
     */
    fun isEmoji(word: String): Boolean {
        if (word.isEmpty()) return false
        // 第一趟只看汉字、变体选择符与键帽：有汉字一定不是表情，见到就退出
        var index = 0
        var hasVariation = false
        var hasKeycap = false
        while (index < word.length) {
            val codePoint = word.codePointAt(index)
            when {
                codePoint in CJK_MIN..CJK_MAX -> return false
                codePoint == VARIATION_SELECTOR -> hasVariation = true
                codePoint == KEYCAP -> hasKeycap = true
            }
            index += Character.charCount(codePoint)
        }
        // 带变体选择符的一定是表情写法
        if (hasVariation) return true
        var sawEmoji = false
        index = 0
        while (index < word.length) {
            val codePoint = word.codePointAt(index)
            when {
                codePoint == ZERO_WIDTH_JOINER || codePoint == KEYCAP -> Unit
                codePoint in TAG_MIN..TAG_MAX -> Unit
                codePoint in 0x1F000..0x1FAFF || codePoint in 0x2190..0x2BFF -> sawEmoji = true
                // ㊙ ㊗ © ® ™ ‼ ⁉ ℹ 〰 〽
                codePoint == 0x00A9 || codePoint == 0x00AE || codePoint == 0x203C ||
                    codePoint == 0x2049 || codePoint == 0x2122 || codePoint == 0x2139 ||
                    codePoint == 0x3030 || codePoint == 0x303D || codePoint == 0x3297 ||
                    codePoint == 0x3299 -> sawEmoji = true
                // 键帽里的基数符号（1️⃣ 的 1、#️⃣ 的 #）
                hasKeycap && (codePoint in 0x30..0x39 || codePoint == 0x23 || codePoint == 0x2A) -> Unit
                else -> return false
            }
            index += Character.charCount(codePoint)
        }
        return sawEmoji
    }

    /**
     * 把表情候选从候选表里摘出来，记下它挂在哪个词后面。
     *
     * rime 的 `simplifier` 会把表情紧跟在对应词后面输出（`书 📖 📚 数 术 树 🌳`），
     * 排序和长度裁剪一动手就会散开，所以先摘出来、排完再挂回去。
     *
     * @return 去掉表情的候选表，以及「词 -> 它的表情」
     */
    fun splitEmoji(candidates: List<String>): Pair<List<String>, Map<String, String>> {
        var words: ArrayList<String>? = null
        var emojiByWord: HashMap<String, String>? = null
        for (i in candidates.indices) {
            val word = candidates[i]
            if (!isEmoji(word)) {
                words?.add(word)
                continue
            }
            if (words == null) {
                words = ArrayList<String>(candidates.size).apply {
                    for (j in 0 until i) add(candidates[j])
                }
            }
            // 表情永远跟在它那个词后面；前面没有词就丢掉，不能让它顶到第一位
            val anchor = words.lastOrNull() ?: continue
            val map = emojiByWord ?: HashMap<String, String>().also { emojiByWord = it }
            map.putIfAbsent(anchor, word)
        }
        return (words ?: candidates) to (emojiByWord ?: emptyMap())
    }

    /** 排序裁剪之后把表情放回对应词后面，整栏只留第一个。 */
    fun attachEmoji(ordered: List<String>, emojiByWord: Map<String, String>): List<String> {
        if (emojiByWord.isEmpty()) return ordered
        var attached = false
        val result = ArrayList<String>(ordered.size + 1)
        for (word in ordered) {
            result.add(word)
            if (attached) continue
            val emoji = emojiByWord[word] ?: continue
            result.add(emoji)
            attached = true
        }
        return result
    }

    /**
     * 按谓词把候选拆成命中与未命中两段，紧跟在词后的表情随原词一起归组，
     * 避免九键确认音节过滤时把表情从它所属词后面拆散。
     */
    fun partitionKeepingEmoji(
        candidates: List<String>,
        predicate: (String) -> Boolean,
    ): List<String> {
        if (candidates.size < 2) return candidates
        val hit = ArrayList<String>(candidates.size)
        val miss = ArrayList<String>()
        var lastHit = false
        var hasAnchor = false
        for (item in candidates) {
            if (isEmoji(item)) {
                if (hasAnchor && lastHit) hit.add(item) else miss.add(item)
                continue
            }
            lastHit = predicate(item)
            hasAnchor = true
            if (lastHit) hit.add(item) else miss.add(item)
        }
        if (hit.isEmpty() || miss.isEmpty()) return candidates
        hit.addAll(miss)
        return hit
    }

    /**
     * 找出候选中表情 [emoji] 所挂靠的原词，供部分选字按原词换算消耗的输入键数。
     *
     * 优先在展示列表 [candidates] 中 [emoji] 之前寻找与 [emojiByWord] 映射一致的最近词面；
     * 若未提供映射或已被重排，回退到 [emoji] 之前最近的非表情、非忽略项候选词。
     */
    fun emojiAnchorOf(
        candidates: List<String>,
        emoji: String,
        emojiByWord: Map<String, String> = emptyMap(),
        ignored: Set<String> = emptySet(),
    ): String? {
        if (!isEmoji(emoji)) return null
        val emojiIndex = candidates.indexOf(emoji)
        if (emojiIndex > 0) {
            if (emojiByWord.isNotEmpty()) {
                for (i in emojiIndex - 1 downTo 0) {
                    val word = candidates[i]
                    if (word in ignored || isEmoji(word)) continue
                    if (emojiByWord[word] == emoji) return word
                }
            }
            for (i in emojiIndex - 1 downTo 0) {
                val word = candidates[i]
                if (word in ignored || isEmoji(word)) continue
                return word
            }
        }
        if (emojiByWord.isNotEmpty()) {
            for ((word, mapped) in emojiByWord) {
                if (mapped == emoji) return word
            }
        }
        return null
    }
}
