// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 离线语音口语顺滑与自我纠正结果。
 *
 * [repaired] 为 true 时 UI 可提供一键撤销/还原原文提示。
 */
data class VoiceDisfluencyResult(
    val text: String,
    val repaired: Boolean,
    val removedFillers: Int = 0,
    val collapsedStutters: Int = 0,
    val selfRepairs: Int = 0,
)

/**
 * 端侧离线口语顺滑器（零网络、亚毫秒级，与桌面端 `voice_disfluency_clean.cpp` 1:1 对齐）：
 * 1) 句首/停顿边界犹豫填充词移除（`嗯/呃/额/那个/就是说/然后呢`），严保实义用法（`那个人/那个方案/就是它`）与句尾语气词；
 * 2) 结巴重复折叠（`我想我想去 -> 我想去`、`这个这个 -> 这个`），严保 AA / AABB / ABAB 合法叠词；
 * 3) 保守的口语自我纠正状态机（`明天，不对，后天三点半 -> 后天三点半`、`买三个，不是，五个 -> 买五个`、
 *    `发给张三，改成李四 -> 发给李四`），按槽位类型与长度门控，绝不误伤 `不是我的错/不对劲` 等正常语句。
 */
object VoiceDisfluencyClean {

    private val LEADING_FILLER_REGEX = Regex(
        "^(?:嗯+|呃+|额+|啊+|就是那个|呃那个|嗯那个|其实呢|那个|就是说|然后呢)[，,、\\s]+",
    )

    private val MID_FILLER_REGEX = Regex(
        "([，,、；;：:])[\\s]*(?:嗯+|呃+|额+|就是那个|呃那个|嗯那个|其实呢|那个|就是说|然后呢)[\\s]*([，,、；;：:])",
    )

    private val SPACE_FILLER_REGEX = Regex(
        "\\s+(?:嗯+|呃+|额+|就是那个|其实呢|那个|就是说|然后呢)\\s+",
    )

    private val DUP_PAUSE_PUNCT = Regex("([，,、])[，,、]+")

    private val STUTTER_SINGLE_CHARS = setOf(
        '我', '你', '他', '她', '它', '这', '那', '就', '是', '在', '有', '不',
        '要', '想', '说', '把', '给', '会', '能', '也', '都', '很', '太', '还',
    )

    private val PROTECTED_AA = setOf(
        "慢慢", "看看", "好好", "试试", "天天", "刚刚", "往往", "常常", "小小", "大大",
        "早早", "悄悄", "轻轻", "多多", "少少", "高高", "低低", "远远", "近近", "静静",
        "紧紧", "稳稳", "顺顺", "乖乖", "棒棒", "美美", "甜甜", "暖暖", "满满", "空空",
        "重重", "层层", "步步", "次次", "年年", "月月", "日日", "时时", "处处", "人人",
        "家家", "个个", "件件", "条条", "句句", "字字", "点点", "滴滴", "偷偷", "偏偏",
        "仅仅", "渐渐", "纷纷", "默默", "念念", "妈妈", "爸爸", "哥哥", "姐姐", "弟弟",
        "妹妹", "爷爷", "奶奶", "叔叔", "阿姨", "宝宝", "狗狗", "猫猫", "星星", "泡泡",
        "谢谢", "拜拜", "哈哈", "呵呵", "嘿嘿", "嘻嘻", "啦啦", "稍微",
    )

    private val PROTECTED_ABAB = setOf(
        "商量", "讨论", "研究", "考虑", "休息", "打听", "收拾", "活动", "放松", "了解",
        "锻炼", "热闹", "开心", "高兴", "轻松", "舒服", "暖和", "凉快", "干净", "清楚",
        "明白", "学习", "练习", "检查", "测试", "体验", "感受", "整理", "处理", "准备",
        "联系", "沟通", "帮忙", "打扮", "折腾", "介绍", "琢磨", "溜达", "散步", "逛逛",
        "参考", "对照", "核对", "确认", "思考", "反思", "冷静", "调整", "适应", "配合",
        "演示", "示范", "比划", "商议", "切磋", "交流", "汇报", "复盘", "总结", "回顾",
    )

    // 停顿包裹的否定回撤标记（左右都必须有停顿标点或空白，天然免疫「不是我的错」「不对劲」）
    private val PAUSE_RETRACT_MARKERS = listOf(
        "不对不对", "不是不是", "说错了", "打错了", "搞错了",
        "呃不对", "啊不是", "哦不对", "哦不是", "不对", "不是", "错了",
    )

    // 显式改写标记（左侧必须有停顿标点或空白，右侧可有可无停顿）
    private val EXPLICIT_REPLACE_MARKERS = listOf(
        "我是说", "应该是", "改成", "换成",
    )

    private val TIME_DAY_WORDS = listOf(
        "大后天", "大前天", "今天", "明天", "后天", "昨天", "前天",
        "下周一", "下周二", "下周三", "下周四", "下周五", "下周六", "下周日", "下周天",
        "本周一", "本周二", "本周三", "本周四", "本周五", "本周六", "本周日", "本周天",
        "周一", "周二", "周三", "周四", "周五", "周六", "周日", "周天",
        "星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日", "星期天",
        "礼拜一", "礼拜二", "礼拜三", "礼拜四", "礼拜五", "礼拜六", "礼拜日", "礼拜天",
        "今早", "今晚", "明早", "明晚", "凌晨", "早上", "早晨", "上午", "中午", "下午", "傍晚", "晚上",
    )

    private val CLOCK_REGEX = Regex(
        "^(?:\\d{1,2}:\\d{2}|(?:\\d{1,2}|[一二两三四五六七八九十]{1,3})点(?:\\d{1,2}分?|[零一二三四五六七八九十]{1,3}分?|半|整)?)",
    )

    private val DATE_REGEX = Regex(
        "^(?:\\d{1,2}|[一二三四五六七八九十]{1,2})月(?:\\d{1,2}|[一二三四五六七八九十]{1,3})[日号]",
    )

    private val QUANTITY_REGEX = Regex(
        "^(?:\\d+(?:\\.\\d+)?%?|[一二两三四五六七八九十百千万亿]+)(?:分钟|小时|公里|公斤|毫升|厘米|毫米|千米|[个人位名次遍天年月日号岁秒元块米斤件条张本页家款台辆度折倍份杯盒瓶箱包])",
    )

    private val BARE_NUMBER_REGEX = Regex(
        "^(?:\\d+(?:\\.\\d+)?%?|[一二两三四五六七八九十百千万亿]+)",
    )

    private val ENTITY_INTRO_CHARS = setOf(
        '给', '找', '叫', '把', '去', '到', '用', '发', '买', '选', '看', '在',
        '跟', '和', '向', '对', '约', '问', '带', '送', '寄', '改', '换', '写',
        '是', '成', '为', '让', '请',
    )

    private enum class SlotType {
        DATE,
        DAY,
        CLOCK,
        QUANTITY,
        NUMBER,
        NONE,
    }

    private data class SlotMatch(val type: SlotType, val text: String)

    fun clean(
        text: String,
        enableFillers: Boolean = true,
        enableStutters: Boolean = true,
        enableSelfRepair: Boolean = true,
    ): VoiceDisfluencyResult {
        if (text.isEmpty()) return VoiceDisfluencyResult(text, repaired = false)
        var cur = text
        var removedFillers = 0
        var collapsedStutters = 0
        var selfRepairs = 0

        if (enableFillers) {
            val (next, cnt) = removeFillers(cur)
            cur = next
            removedFillers = cnt
        }
        if (enableStutters) {
            val (next, cnt) = collapseStutters(cur)
            cur = next
            collapsedStutters = cnt
        }
        if (enableSelfRepair) {
            val (next, cnt) = applySelfRepairs(cur)
            cur = next
            selfRepairs = cnt
        }
        // 二次清理自我纠正后可能暴露在句首的填充词或多余停顿标点
        if (enableFillers && selfRepairs > 0) {
            val (next, cnt) = removeFillers(cur)
            cur = next
            removedFillers += cnt
        }

        cur = cleanupPunctuation(cur)
        if (cur.isBlank()) {
            return VoiceDisfluencyResult(text, repaired = false)
        }
        val changed = cur != text
        return VoiceDisfluencyResult(
            text = cur,
            repaired = changed,
            removedFillers = if (changed) removedFillers else 0,
            collapsedStutters = if (changed) collapsedStutters else 0,
            selfRepairs = if (changed) selfRepairs else 0,
        )
    }

    private fun removeFillers(input: String): Pair<String, Int> {
        var cur = input
        var removed = 0

        // 1. 句首连续填充词（至少保留后续内容，不把纯 "嗯。" 清空）
        while (true) {
            val m = LEADING_FILLER_REGEX.find(cur) ?: break
            val rest = cur.substring(m.range.last + 1)
            if (rest.isBlank() || rest.all(::isPauseOrEndPunct)) break
            cur = rest
            removed++
        }

        // 2. 句中停顿包裹的填充词："今天，嗯，天气不错" -> "今天，天气不错"
        while (true) {
            val m = MID_FILLER_REGEX.find(cur) ?: break
            val keepPunct = m.groupValues[1]
            cur = cur.substring(0, m.range.first) + keepPunct + cur.substring(m.range.last + 1)
            removed++
        }

        // 3. 空白包裹的口语填充词："明天 那个 开会" -> "明天 开会"（汉字间拼紧）
        while (true) {
            val m = SPACE_FILLER_REGEX.find(cur) ?: break
            val leftChar = cur.getOrNull(m.range.first - 1)
            val rightChar = cur.getOrNull(m.range.last + 1)
            val sep = if (leftChar != null && rightChar != null && isHan(leftChar) && isHan(rightChar)) "" else " "
            cur = cur.substring(0, m.range.first) + sep + cur.substring(m.range.last + 1)
            removed++
        }

        return cur to removed
    }

    private fun collapseStutters(input: String): Pair<String, Int> {
        var cur = input
        var collapsed = 0

        // 1. 2~4 字短语紧邻重复（允许中间有逗号/顿号/空白），保护 ABAB 合法叠词
        var changed = true
        var guard = 0
        while (changed && guard < 8) {
            changed = false
            guard++
            var i = 0
            val sb = StringBuilder(cur.length)
            while (i < cur.length) {
                var matched = false
                if (isHan(cur[i])) {
                    for (len in 4 downTo 2) {
                        if (i + len > cur.length) continue
                        val phrase = cur.substring(i, i + len)
                        if (!phrase.all(::isHan)) continue
                        if (len == 2 && phrase in PROTECTED_ABAB) continue
                        if (len == 2 && phrase[0] == phrase[1]) continue

                        var sepEnd = i + len
                        while (sepEnd < cur.length && (cur[sepEnd] == '，' || cur[sepEnd] == ',' || cur[sepEnd] == '、' || cur[sepEnd].isWhitespace())) {
                            sepEnd++
                        }
                        if (sepEnd + len <= cur.length && cur.regionMatches(sepEnd, phrase, 0, len)) {
                            // 避开 AABB 保护（如 2 字被截成叠字）
                            val hasSep = sepEnd > i + len
                            if (!hasSep && len == 2 && phrase[0] == phrase[1]) continue
                            sb.append(phrase)
                            var end = sepEnd + len
                            // 吞掉连续 3 次以上重复
                            while (true) {
                                var nextSep = end
                                while (nextSep < cur.length && (cur[nextSep] == '，' || cur[nextSep] == ',' || cur[nextSep] == '、' || cur[nextSep].isWhitespace())) {
                                    nextSep++
                                }
                                if (nextSep + len <= cur.length && cur.regionMatches(nextSep, phrase, 0, len)) {
                                    end = nextSep + len
                                } else {
                                    break
                                }
                            }
                            i = end
                            collapsed++
                            changed = true
                            matched = true
                            break
                        }
                    }
                }
                if (!matched) {
                    sb.append(cur[i])
                    i++
                }
            }
            cur = sb.toString()
        }

        // 2. 高频口吃单字连读折叠（我我我觉得 -> 我觉得；这，这，这个 -> 这个），严格保护 AA / AABB 叠词
        val sb = StringBuilder(cur.length)
        var i = 0
        while (i < cur.length) {
            val ch = cur[i]
            if (ch in STUTTER_SINGLE_CHARS) {
                val pair = "$ch$ch"
                if (pair !in PROTECTED_AA) {
                    var end = i + 1
                    var repeats = 1
                    while (end < cur.length) {
                        var sep = end
                        while (sep < cur.length && (cur[sep] == '，' || cur[sep] == ',' || cur[sep] == '、' || cur[sep].isWhitespace())) {
                            sep++
                        }
                        if (sep < cur.length && cur[sep] == ch) {
                            end = sep + 1
                            repeats++
                        } else {
                            break
                        }
                    }
                    // 检查后续是否构成 AABB（如 高高兴兴 / 往往复复）
                    val isAabb = repeats == 2 && end + 1 < cur.length &&
                        isHan(cur[end]) && cur[end] == cur[end + 1]
                    if (repeats >= 2 && !isAabb) {
                        sb.append(ch)
                        i = end
                        collapsed++
                        continue
                    }
                }
            }
            sb.append(ch)
            i++
        }
        return sb.toString() to collapsed
    }

    private fun applySelfRepairs(input: String): Pair<String, Int> {
        var cur = input
        var repairs = 0
        for (pass in 0 until 3) {
            val repaired = applyOneSelfRepair(cur) ?: break
            cur = repaired
            repairs++
        }
        return cur to repairs
    }

    private fun applyOneSelfRepair(text: String): String? {
        // 寻找最早出现的合法纠错标记
        var bestPos = Int.MAX_VALUE
        var bestMarker = ""
        var bestExplicit = false
        var bestAfterStart = -1

        for (marker in PAUSE_RETRACT_MARKERS) {
            var search = 0
            while (search < text.length) {
                val idx = text.indexOf(marker, search)
                if (idx < 0) break
                search = idx + 1
                if (idx == 0 || !isPauseSep(text[idx - 1])) continue
                val afterIdx = idx + marker.length
                if (afterIdx >= text.length || !isPauseSep(text[afterIdx])) continue
                var rightStart = afterIdx
                while (rightStart < text.length && isPauseSep(text[rightStart])) rightStart++
                if (rightStart >= text.length) continue
                if (idx < bestPos) {
                    bestPos = idx
                    bestMarker = marker
                    bestExplicit = false
                    bestAfterStart = rightStart
                }
                break
            }
        }

        for (marker in EXPLICIT_REPLACE_MARKERS) {
            var search = 0
            while (search < text.length) {
                val idx = text.indexOf(marker, search)
                if (idx < 0) break
                search = idx + 1
                if (idx == 0 || !isPauseSep(text[idx - 1])) continue
                var rightStart = idx + marker.length
                while (rightStart < text.length && isPauseSep(text[rightStart])) rightStart++
                if (rightStart >= text.length) continue
                if (idx < bestPos) {
                    bestPos = idx
                    bestMarker = marker
                    bestExplicit = true
                    bestAfterStart = rightStart
                }
                break
            }
        }

        if (bestMarker.isEmpty() || bestAfterStart < 0) return null

        // 剥离标记左侧连续的停顿符
        var leftEnd = bestPos
        while (leftEnd > 0 && isPauseSep(text[leftEnd - 1])) leftEnd--
        if (leftEnd == 0) return null

        val left = text.substring(0, leftEnd)
        val right = text.substring(bestAfterStart)
        if (right.isBlank()) return null

        // 策略 1：槽位类型匹配（日期 / 星期天次 / 时刻 / 数量+量词 / 纯数字）
        val rightHeadSlot = matchHeadSlot(right)
        if (rightHeadSlot != null) {
            // 1a. left 尾部正好是同类型槽位："明天，不对，后天三点半" -> "后天三点半"；"买三个，不是，五个" -> "买五个"
            val leftTailSlot = findTailSlot(left, rightHeadSlot.type)
            if (leftTailSlot != null) {
                return left.substring(0, leftTailSlot.first) + right
            }
            // 1b. left 尾句内含同类型槽位且 right 就是该槽位（如 "明天开会，改成后天" -> "后天开会"）
            val rightPure = right.trimEnd { isSentenceEndPunct(it) }
            val rightTrailPunct = right.substring(rightPure.length)
            if (rightPure == rightHeadSlot.text) {
                val innerSlot = findLastSlotInClause(left, rightHeadSlot.type)
                if (innerSlot != null) {
                    return left.substring(0, innerSlot.first) + rightPure +
                        left.substring(innerSlot.second) + rightTrailPunct
                }
            }
            // 1c. 若 right 复述了 left 尾部相同后缀（如 "明天开会，我是说后天开会"）
            val leftClauseStart = lastClauseStart(left)
            val leftClause = left.substring(leftClauseStart)
            val innerSlot = findLastSlotInClause(leftClause, rightHeadSlot.type)
            if (innerSlot != null) {
                val leftAfterSlot = leftClause.substring(innerSlot.second)
                val rightAfterSlot = right.substring(rightHeadSlot.text.length)
                if (leftAfterSlot.isNotEmpty() && rightAfterSlot.startsWith(leftAfterSlot)) {
                    return left.substring(0, leftClauseStart + innerSlot.first) + right
                }
            }
        }

        // 策略 2：共享前导动宾词（如 "用微信，不对，用飞书发给他" -> "用飞书发给他"）
        val sharedPrefixRepair = trySharedPrefixRepair(left, right)
        if (sharedPrefixRepair != null) return sharedPrefixRepair

        // 策略 3：显式「改成/换成/我是说/应该是」+ 短实体等长替换（如 "发给张三，改成李四" -> "发给李四"）
        if (bestExplicit) {
            val rightCore = extractLeadingHanToken(right)
            if (rightCore.length in 2..4) {
                val leftClauseStart = lastClauseStart(left)
                val leftClause = left.substring(leftClauseStart)
                if (leftClause.length >= rightCore.length) {
                    val replaceStart = left.length - rightCore.length
                    val beforeReplace = left.getOrNull(replaceStart - 1)
                    val targetTail = left.substring(replaceStart)
                    val validEntityTail = targetTail.all(::isHan) && targetTail != rightCore &&
                        (replaceStart == leftClauseStart || (beforeReplace != null && beforeReplace in ENTITY_INTRO_CHARS))
                    if (validEntityTail) {
                        return left.substring(0, replaceStart) + right
                    }
                }
            }
        }

        return null
    }

    private fun trySharedPrefixRepair(left: String, right: String): String? {
        val clauseStart = lastClauseStart(left)
        val leftClause = left.substring(clauseStart)
        if (leftClause.length < 2 || right.length < 2) return null
        // 寻找 leftClause 尾部 2..5 字片段，其首字与 right 首字相同且为引导动词/介词
        val maxSpan = minOf(5, leftClause.length)
        for (span in 2..maxSpan) {
            val startInClause = leftClause.length - span
            val firstCh = leftClause[startInClause]
            if (firstCh !in ENTITY_INTRO_CHARS) continue
            if (right[0] != firstCh) continue
            val tail = leftClause.substring(startInClause)
            if (!tail.all(::isHan)) continue
            val rightLead = extractLeadingHanToken(right)
            if (rightLead.length in 2..6 && rightLead != tail) {
                return left.substring(0, clauseStart + startInClause) + right
            }
        }
        return null
    }

    private fun matchHeadSlot(s: String): SlotMatch? {
        DATE_REGEX.find(s)?.let { return SlotMatch(SlotType.DATE, it.value) }
        CLOCK_REGEX.find(s)?.let { return SlotMatch(SlotType.CLOCK, it.value) }
        for (w in TIME_DAY_WORDS) {
            if (s.startsWith(w)) return SlotMatch(SlotType.DAY, w)
        }
        QUANTITY_REGEX.find(s)?.let { return SlotMatch(SlotType.QUANTITY, it.value) }
        BARE_NUMBER_REGEX.find(s)?.let { return SlotMatch(SlotType.NUMBER, it.value) }
        return null
    }

    private fun findTailSlot(left: String, type: SlotType): Pair<Int, Int>? {
        val clauseStart = lastClauseStart(left)
        val slot = findLastSlotInClause(left.substring(clauseStart), type) ?: return null
        return if (clauseStart + slot.second == left.length) {
            (clauseStart + slot.first) to left.length
        } else {
            null
        }
    }

    private fun findLastSlotInClause(clause: String, type: SlotType): Pair<Int, Int>? {
        var best: Pair<Int, Int>? = null
        for (i in clause.indices) {
            val sub = clause.substring(i)
            val m = matchHeadSlot(sub) ?: continue
            val compatible = m.type == type ||
                (type == SlotType.NUMBER && m.type == SlotType.QUANTITY) ||
                (type == SlotType.QUANTITY && m.type == SlotType.NUMBER)
            if (compatible) {
                val end = i + m.text.length
                if (best == null || end > best.second || (end == best.second && i < best.first)) {
                    best = i to end
                }
            }
        }
        return best
    }

    private fun lastClauseStart(s: String): Int {
        var i = s.length
        while (i > 0) {
            val ch = s[i - 1]
            if (ch in "，,。？！?!；;：:\n") return i
            i--
        }
        return 0
    }

    private fun extractLeadingHanToken(s: String): String {
        var end = 0
        while (end < s.length && isHan(s[end])) end++
        return s.substring(0, end)
    }

    private fun cleanupPunctuation(text: String): String {
        var cur = DUP_PAUSE_PUNCT.replace(text, "$1").trim()
        while (cur.isNotEmpty() && (cur[0] == '，' || cur[0] == ',' || cur[0] == '、')) {
            cur = cur.substring(1).trimStart()
        }
        return cur
    }

    private fun isPauseSep(c: Char): Boolean =
        c == '，' || c == ',' || c == '、' || c.isWhitespace()

    private fun isSentenceEndPunct(c: Char): Boolean =
        c in "。？！.?!；;"

    private fun isPauseOrEndPunct(c: Char): Boolean =
        c in "，,、。？！.?!；;：:" || c.isWhitespace()

    private fun isHan(c: Char): Boolean = c in '\u4E00'..'\u9FFF'
}
