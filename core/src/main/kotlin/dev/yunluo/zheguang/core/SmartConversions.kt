// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** 农历日期结构。 */
data class LunarDate(
    val lunarYear: Int,
    val lunarMonth: Int,
    val lunarDay: Int,
    val isLeapMonth: Boolean,
    val ganZhiYear: String,
    val zodiac: String,
    val monthText: String,
    val dayText: String,
) {
    /** 常见简短展示，如 `丙午年冬月十七` 或 `乙巳年闰六月初一`。 */
    val shortDisplay: String get() = "${ganZhiYear}年${monthText}${dayText}"

    /** 带生肖展示，如 `丙午(马)年冬月十七`。 */
    val fullDisplay: String get() = "${ganZhiYear}(${zodiac})年${monthText}${dayText}"
}

/**
 * 候选栏内联智能转换引擎（纯 Kotlin JVM，零本地/Lua 依赖）：
 *
 * 1. 动态日期 / 时间 / 星期 / 相对日期（今天/明天/后天/昨天/前天/周一..周日）/ 精准农历（1900–2100 算法表）；
 * 2. 人民币金额大写（`500rmb` → `伍佰元整`、`1234.5rmb` → `壹仟贰佰叁拾肆元伍角`）；
 * 3. 常用单位换算（长度、温度、重量、存储容量：`100km` → `62.14 mi`、`180cm` → `1.8 m`、`37.5c` → `99.5 ℉`、`100f` → `37.8 ℃`）；
 * 4. 进制转换（`0xff` → `255`、`0b101010` → `42`、`255hex` → `0xFF`、`42bin` → `0b101010`）。
 */
object SmartConversions {

    private val DATE_DASH: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)
    private val DATE_SLASH: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy/MM/dd", Locale.US)
    private val TIME_HM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US)
    private val TIME_HMS: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US)
    private val DATETIME_HM: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)

    private val RMB_REGEX = Regex("""^(\d{1,12}(?:\.\d{1,2})?)rmb=?$""", RegexOption.IGNORE_CASE)
    private val UNIT_REGEX = Regex("""^(-?\d+(?:\.\d+)?)\s*(km/h|kmh|mph|km|mi|cm|mm|m|ft|in|kg|lb|g|oz|tb|gb|mb|c|℃|f|℉|jin|斤)=?$""", RegexOption.IGNORE_CASE)
    private val HEX_LITERAL_REGEX = Regex("""^0x([0-9a-f]{1,15})=?$""", RegexOption.IGNORE_CASE)
    private val BIN_LITERAL_REGEX = Regex("""^0b([01]{1,52})=?$""", RegexOption.IGNORE_CASE)
    private val TO_HEX_REGEX = Regex("""^(\d{1,15})hex=?$""", RegexOption.IGNORE_CASE)
    private val TO_BIN_REGEX = Regex("""^(\d{1,12})bin=?$""", RegexOption.IGNORE_CASE)

    /** 星期映射（中文全称、简称、英文）。 */
    private fun weekdayLabels(dow: DayOfWeek): Triple<String, String, String> = when (dow) {
        DayOfWeek.MONDAY -> Triple("星期一", "周一", "Monday")
        DayOfWeek.TUESDAY -> Triple("星期二", "周二", "Tuesday")
        DayOfWeek.WEDNESDAY -> Triple("星期三", "周三", "Wednesday")
        DayOfWeek.THURSDAY -> Triple("星期四", "周四", "Thursday")
        DayOfWeek.FRIDAY -> Triple("星期五", "周五", "Friday")
        DayOfWeek.SATURDAY -> Triple("星期六", "周六", "Saturday")
        DayOfWeek.SUNDAY -> Triple("星期日", "周日", "Sunday")
    }

    /**
     * 组字阶段触发的智能转换候选（供接在 `BarCandidates` 2/3 号位，不抢占第 1 位正常候选）。
     *
     * 同时识别原始输入码（如 `rq`、`sj`、`jintian`、`nl`、`500rmb`、`100km`、`0xff`）
     * 以及前几条中文候选词（如 `日期`、`时间`、`今天`、`明天`、`周一`、`农历`），
     * 因此天然兼容全拼、双拼、九键与手写。
     */
    fun forComposing(
        input: String,
        topCandidates: List<String> = emptyList(),
        now: LocalDateTime = LocalDateTime.now(),
    ): List<String> {
        val clean = input.trim().replace("'", "")
        if (clean.isEmpty() && topCandidates.isEmpty()) return emptyList()

        val results = LinkedHashSet<String>(4)
        if (clean.isNotEmpty()) {
            matchDirectToken(clean, now, results)
            matchKeyword(clean.lowercase(Locale.ROOT), now, results)
        }
        for (candidate in topCandidates.take(6)) {
            matchKeyword(candidate.trim(), now, results)
            if (results.size >= 4) break
        }
        return results.toList()
    }

    /**
     * 光标前直接键入（无组字，例如数字页、英文或实体键盘打出 `500rmb`、`180cm=`、`0xff`、`37.5c`）时的智能转换候选。
     */
    fun forBeforeCursor(
        beforeCursor: String,
        now: LocalDateTime = LocalDateTime.now(),
    ): List<String> {
        val trimmed = beforeCursor.trimEnd()
        if (trimmed.isEmpty()) return emptyList()
        var start = trimmed.length
        while (start > 0) {
            val ch = trimmed[start - 1]
            if (ch.isWhitespace() || ch in "，。！？；：、（）【】《》\"'()[]{}") break
            start--
        }
        val token = trimmed.substring(start)
        if (token.isEmpty()) return emptyList()
        val results = LinkedHashSet<String>(4)
        matchDirectToken(token, now, results)
        return results.toList()
    }

    private fun matchKeyword(key: String, now: LocalDateTime, out: MutableSet<String>) {
        val date = now.toLocalDate()
        when (key) {
            "rq", "riqi", "date", "日期" -> {
                out += cnDate(date)
                out += date.format(DATE_DASH)
                out += date.format(DATE_SLASH)
            }
            "sj", "shijian", "time", "时间" -> {
                out += now.format(TIME_HM)
                out += now.format(TIME_HMS)
                out += now.format(DATETIME_HM)
            }
            "xq", "xingqi", "zhouji", "week", "星期", "周几" -> {
                val (full, short, en) = weekdayLabels(date.dayOfWeek)
                out += full
                out += short
                out += en
            }
            "jintian", "today", "今天" -> {
                val (full, _, _) = weekdayLabels(date.dayOfWeek)
                out += "${cnDate(date)} $full"
                out += date.format(DATE_DASH)
            }
            "mingtian", "tomorrow", "明天" -> {
                val target = date.plusDays(1)
                val (full, _, _) = weekdayLabels(target.dayOfWeek)
                out += "${cnDate(target)} $full"
                out += target.format(DATE_DASH)
            }
            "houtian", "后天" -> {
                val target = date.plusDays(2)
                val (full, _, _) = weekdayLabels(target.dayOfWeek)
                out += "${cnDate(target)} $full"
                out += target.format(DATE_DASH)
            }
            "zuotian", "yesterday", "昨天" -> {
                val target = date.minusDays(1)
                val (full, _, _) = weekdayLabels(target.dayOfWeek)
                out += "${cnDate(target)} $full"
                out += target.format(DATE_DASH)
            }
            "qiantian", "前天" -> {
                val target = date.minusDays(2)
                val (full, _, _) = weekdayLabels(target.dayOfWeek)
                out += "${cnDate(target)} $full"
                out += target.format(DATE_DASH)
            }
            "nl", "nongli", "yinli", "lunar", "农历", "阴历" -> {
                toLunar(date)?.let { lunar ->
                    out += lunar.shortDisplay
                    out += lunar.fullDisplay
                }
            }
            else -> {
                targetWeekdayOf(key)?.let { dow ->
                    val target = resolveUpcomingWeekday(date, dow)
                    val (_, short, _) = weekdayLabels(dow)
                    out += "${target.monthValue}月${target.dayOfMonth}日 $short"
                    out += target.format(DATE_DASH)
                }
            }
        }
    }

    private fun targetWeekdayOf(key: String): DayOfWeek? = when (key) {
        "zhouyi", "xingqiyi", "周一", "星期一" -> DayOfWeek.MONDAY
        "zhouer", "xingqier", "周二", "星期二" -> DayOfWeek.TUESDAY
        "zhousan", "xingqisan", "周三", "星期三" -> DayOfWeek.WEDNESDAY
        "zhousi", "xingqisi", "周四", "星期四" -> DayOfWeek.THURSDAY
        "zhouwu", "xingqiwu", "周五", "星期五" -> DayOfWeek.FRIDAY
        "zhouliu", "xingqiliu", "周六", "星期六" -> DayOfWeek.SATURDAY
        "zhouri", "zhoutian", "xingqiri", "xingqitian", "周日", "周天", "星期日", "星期天" -> DayOfWeek.SUNDAY
        else -> null
    }

    /** 定位本周或即将到来的该星期几（当天匹配则返回当天，否则取最近的未来日期）。 */
    private fun resolveUpcomingWeekday(today: LocalDate, target: DayOfWeek): LocalDate {
        val diff = (target.value - today.dayOfWeek.value + 7) % 7
        return today.plusDays(diff.toLong())
    }

    private fun cnDate(date: LocalDate): String = "${date.year}年${date.monthValue}月${date.dayOfMonth}日"

    private fun matchDirectToken(token: String, @Suppress("UNUSED_PARAMETER") now: LocalDateTime, out: MutableSet<String>) {
        // 1. 人民币金额大写（500rmb / 1234.5rmb）
        RMB_REGEX.matchEntire(token)?.let { m ->
            toRmbUppercase(m.groupValues[1])?.let { out += it }
            return
        }

        // 2. 十六进制字面量 → 十进制（0xff → 255）
        HEX_LITERAL_REGEX.matchEntire(token)?.let { m ->
            val value = m.groupValues[1].toLongOrNull(16) ?: return
            out += value.toString()
            if (value in 0..0xFFFF) {
                out += "0b${value.toString(2)}"
            }
            return
        }

        // 3. 二进制字面量 → 十进制 / 十六进制（0b101010 → 42, 0x2A）
        BIN_LITERAL_REGEX.matchEntire(token)?.let { m ->
            val value = m.groupValues[1].toLongOrNull(2) ?: return
            out += value.toString()
            out += "0x${value.toString(16).uppercase(Locale.ROOT)}"
            return
        }

        // 4. 十进制转十六进制（255hex → 0xFF）
        TO_HEX_REGEX.matchEntire(token)?.let { m ->
            val value = m.groupValues[1].toLongOrNull() ?: return
            out += "0x${value.toString(16).uppercase(Locale.ROOT)}"
            return
        }

        // 5. 十进制转二进制（42bin → 0b101010）
        TO_BIN_REGEX.matchEntire(token)?.let { m ->
            val value = m.groupValues[1].toLongOrNull() ?: return
            out += "0b${value.toString(2)}"
            return
        }

        // 6. 单位换算（100km, 180cm, 37.5c, 100f 等）
        UNIT_REGEX.matchEntire(token)?.let { m ->
            val value = m.groupValues[1].toDoubleOrNull() ?: return
            val unit = m.groupValues[2].lowercase(Locale.ROOT)
            convertUnit(value, unit).forEach { out += it }
        }
    }

    /**
     * 人民币金融大写转换（支持最多 12 位整数 + 2 位小数）。
     *
     * 示例：`500` → `伍佰元整`、`1234.5` → `壹仟贰佰叁拾肆元伍角`、`100.05` → `壹佰元零伍分`。
     */
    fun toRmbUppercase(rawAmount: String): String? {
        val amount = runCatching { BigDecimal(rawAmount.trim()) }.getOrNull() ?: return null
        if (amount < BigDecimal.ZERO) return null
        val scaled = amount.setScale(2, RoundingMode.HALF_UP)
        val totalCents = scaled.movePointRight(2).longValueExact()
        if (totalCents == 0L) return "零元整"

        val yuan = totalCents / 100L
        val jiao = ((totalCents / 10L) % 10L).toInt()
        val fen = (totalCents % 10L).toInt()

        val sb = StringBuilder()
        if (yuan > 0L) {
            sb.append(formatChineseInteger(yuan)).append('元')
        }
        when {
            jiao == 0 && fen == 0 -> sb.append('整')
            jiao == 0 && fen > 0 -> {
                if (yuan > 0L) sb.append('零')
                sb.append(RMB_DIGITS[fen]).append('分')
            }
            jiao > 0 && fen == 0 -> {
                sb.append(RMB_DIGITS[jiao]).append('角')
            }
            else -> {
                sb.append(RMB_DIGITS[jiao]).append('角').append(RMB_DIGITS[fen]).append('分')
            }
        }
        return sb.toString()
    }

    private val RMB_DIGITS = charArrayOf('零', '壹', '贰', '叁', '肆', '伍', '陆', '柒', '捌', '玖')
    private val RMB_SMALL_UNITS = arrayOf("", "拾", "佰", "仟")
    private val RMB_BIG_UNITS = arrayOf("", "万", "亿")

    private fun formatChineseInteger(value: Long): String {
        if (value == 0L) return "零"
        val groups = ArrayList<Int>(3)
        var rem = value
        while (rem > 0L) {
            groups += (rem % 10000L).toInt()
            rem /= 10000L
        }
        val sb = StringBuilder()
        var needZeroBeforeNextGroup = false
        for (g in groups.lastIndex downTo 0) {
            val section = groups[g]
            if (section == 0) {
                if (sb.isNotEmpty()) needZeroBeforeNextGroup = true
                continue
            }
            if (needZeroBeforeNextGroup || (sb.isNotEmpty() && section < 1000)) {
                sb.append('零')
            }
            needZeroBeforeNextGroup = false
            appendFourDigits(sb, section)
            sb.append(RMB_BIG_UNITS[g])
        }
        return sb.toString()
    }

    private fun appendFourDigits(sb: StringBuilder, section: Int) {
        val d3 = (section / 1000) % 10
        val d2 = (section / 100) % 10
        val d1 = (section / 10) % 10
        val d0 = section % 10
        val digits = intArrayOf(d3, d2, d1, d0)
        var pendingZero = false
        var started = false
        for (i in 0..3) {
            val d = digits[i]
            if (d == 0) {
                if (started) pendingZero = true
            } else {
                if (pendingZero) {
                    sb.append('零')
                    pendingZero = false
                }
                sb.append(RMB_DIGITS[d]).append(RMB_SMALL_UNITS[3 - i])
                started = true
            }
        }
    }

    /** 常用物理/存储单位换算。 */
    fun convertUnit(value: Double, unit: String): List<String> = when (unit.lowercase(Locale.ROOT)) {
        "mph" -> listOf("${fmt(value * 1.609344, 2)} km/h")
        "km/h", "kmh" -> listOf("${fmt(value * 0.621371, 2)} mph")
        "km" -> listOf("${fmt(value * 0.621371, 2)} mi", "${fmt(value * 1000.0, 2)} m")
        "mi" -> listOf("${fmt(value * 1.609344, 2)} km")
        "cm" -> listOf("${fmt(value / 100.0, 2)} m", "${fmt(value / 2.54, 2)} in")
        "mm" -> listOf("${fmt(value / 10.0, 2)} cm", "${fmt(value / 25.4, 2)} in")
        "m" -> listOf("${fmt(value * 3.28084, 2)} ft", "${fmt(value * 100.0, 2)} cm")
        "ft" -> listOf("${fmt(value * 0.3048, 2)} m", "${fmt(value * 30.48, 1)} cm")
        "in" -> listOf("${fmt(value * 2.54, 2)} cm")
        "c", "℃" -> listOf("${fmt(value * 9.0 / 5.0 + 32.0, 1)} ℉")
        "f", "℉" -> listOf("${fmt((value - 32.0) * 5.0 / 9.0, 1)} ℃")
        "kg" -> listOf("${fmt(value * 2.20462, 2)} lb", "${fmt(value * 2.0, 2)} 斤")
        "lb" -> listOf("${fmt(value * 0.453592, 2)} kg")
        "jin", "斤" -> listOf("${fmt(value * 0.5, 2)} kg", "${fmt(value * 500.0, 1)} g")
        "g" -> listOf("${fmt(value / 1000.0, 3)} kg", "${fmt(value / 28.3495, 2)} oz")
        "oz" -> listOf("${fmt(value * 28.3495, 2)} g")
        "tb" -> listOf("${fmt(value * 1024.0, 2)} GB")
        "gb" -> listOf("${fmt(value * 1024.0, 2)} MB")
        "mb" -> listOf("${fmt(value / 1024.0, 2)} GB", "${fmt(value * 1024.0, 0)} KB")
        else -> emptyList()
    }

    private fun fmt(value: Double, scale: Int): String {
        if (!value.isFinite()) return ""
        return BigDecimal.valueOf(value)
            .setScale(scale, RoundingMode.HALF_UP)
            .stripTrailingZeros()
            .toPlainString()
    }

    // =========================================================================
    // 精准农历算法（1900–2100，基准日 1900-01-31 = 庚子年正月初一）
    // =========================================================================

    private val LUNAR_BASE_DATE: LocalDate = LocalDate.of(1900, 1, 31)
    private val HEAVENLY_STEMS = arrayOf("甲", "乙", "丙", "丁", "戊", "己", "庚", "辛", "壬", "癸")
    private val EARTHLY_BRANCHES = arrayOf("子", "丑", "寅", "卯", "辰", "巳", "午", "未", "申", "酉", "戌", "亥")
    private val ZODIACS = arrayOf("鼠", "牛", "虎", "兔", "龙", "蛇", "马", "羊", "猴", "鸡", "狗", "猪")
    private val LUNAR_MONTHS = arrayOf(
        "正月", "二月", "三月", "四月", "五月", "六月",
        "七月", "八月", "九月", "十月", "冬月", "腊月",
    )
    private val LUNAR_DAYS = arrayOf(
        "初一", "初二", "初三", "初四", "初五", "初六", "初七", "初八", "初九", "初十",
        "十一", "十二", "十三", "十四", "十五", "十六", "十七", "十八", "十九", "二十",
        "廿一", "廿二", "廿三", "廿四", "廿五", "廿六", "廿七", "廿八", "廿九", "三十",
    )

    /**
     * 1900–2100 年农历压缩表（每项 20 位）：
     * - bit 0..3：闰月月份（1..12，0 表示无闰月）
     * - bit 4..15：12 个常规月大小（bit 15 为正月、bit 4 为腊月；1=30 天，0=29 天）
     * - bit 16：闰月大小（1=30 天，0=29 天）
     */
    private val LUNAR_INFO: IntArray = intArrayOf(
        0x04bd8, 0x04ae0, 0x0a570, 0x054d5, 0x0d260, 0x0d950, 0x16554, 0x056a0, 0x09ad0, 0x055d2, // 1900-1909
        0x04ae0, 0x0a5b6, 0x0a4d0, 0x0d250, 0x1d255, 0x0b540, 0x0d6a0, 0x0ada2, 0x095b0, 0x14977, // 1910-1919
        0x04970, 0x0a4b0, 0x0b4b5, 0x06a50, 0x06d40, 0x1ab54, 0x02b60, 0x09570, 0x052f2, 0x04970, // 1920-1929
        0x06566, 0x0d4a0, 0x0ea50, 0x06e95, 0x05ad0, 0x02b60, 0x186e3, 0x092e0, 0x1c8d7, 0x0c950, // 1930-1939
        0x0d4a0, 0x1d8a6, 0x0b550, 0x056a0, 0x1a5b4, 0x025d0, 0x092d0, 0x0d2b2, 0x0a950, 0x0b557, // 1940-1949
        0x06ca0, 0x0b550, 0x15355, 0x04da0, 0x0a5b0, 0x14573, 0x052b0, 0x0a9a8, 0x0e950, 0x06aa0, // 1950-1959
        0x0aea6, 0x0ab50, 0x04b60, 0x0aae4, 0x0a570, 0x05260, 0x0f263, 0x0d950, 0x05b57, 0x056a0, // 1960-1969
        0x096d0, 0x04dd5, 0x04ad0, 0x0a4d0, 0x0d4d4, 0x0d250, 0x0d558, 0x0b540, 0x0b6a0, 0x195a6, // 1970-1979
        0x095b0, 0x049b0, 0x0a974, 0x0a4b0, 0x0b27a, 0x06a50, 0x06d40, 0x0af46, 0x0ab60, 0x09570, // 1980-1989
        0x04af5, 0x04970, 0x064b0, 0x074a3, 0x0ea50, 0x06b58, 0x055c0, 0x0ab60, 0x096d5, 0x092e0, // 1990-1999
        0x0c960, 0x0d954, 0x0d4a0, 0x0da50, 0x07552, 0x056a0, 0x0abb7, 0x025d0, 0x092d0, 0x0cab5, // 2000-2009
        0x0a950, 0x0b4a0, 0x0baa4, 0x0ad50, 0x055d9, 0x04ba0, 0x0a5b0, 0x15176, 0x052b0, 0x0a930, // 2010-2019
        0x07954, 0x06aa0, 0x0ad50, 0x05b52, 0x04b60, 0x0a6e6, 0x0a4e0, 0x0d260, 0x0ea65, 0x0d530, // 2020-2029
        0x05aa0, 0x076a3, 0x096d0, 0x04afb, 0x04ad0, 0x0a4d0, 0x1d0b6, 0x0d250, 0x0d520, 0x0dd45, // 2030-2039
        0x0b5a0, 0x056d0, 0x055b2, 0x049b0, 0x0a577, 0x0a4b0, 0x0aa50, 0x1b255, 0x06d20, 0x0ada0, // 2040-2049
        0x14b63, 0x09370, 0x049f8, 0x04970, 0x064b0, 0x168a6, 0x0ea50, 0x06b20, 0x1a6c4, 0x0aae0, // 2050-2059
        0x0a2e0, 0x0d2e3, 0x0c960, 0x0d557, 0x0d4a0, 0x0da50, 0x05d55, 0x056a0, 0x0a6d0, 0x055d4, // 2060-2069
        0x052d0, 0x0a9b8, 0x0a950, 0x0b4a0, 0x0b6a6, 0x0ad50, 0x055a0, 0x0aba4, 0x0a5b0, 0x052b0, // 2070-2079
        0x0b273, 0x06930, 0x07337, 0x06aa0, 0x0ad50, 0x14b55, 0x04b60, 0x0a570, 0x054e4, 0x0d160, // 2080-2089
        0x0e968, 0x0d520, 0x0daa0, 0x16aa6, 0x056d0, 0x04ae0, 0x0a9d4, 0x0a2d0, 0x0d150, 0x0f252, // 2090-2099
        0x0d520, // 2100
    )

    /** 公历转农历（支持 1900-01-31 至 2100-12-31，越界返回 null）。 */
    fun toLunar(date: LocalDate): LunarDate? {
        if (date.isBefore(LUNAR_BASE_DATE) || date.year > 2100) return null
        var offset = ChronoUnit.DAYS.between(LUNAR_BASE_DATE, date).toInt()
        var year = 1900
        while (year <= 2100) {
            val daysInYear = lunarYearDays(year)
            if (offset < daysInYear) break
            offset -= daysInYear
            year++
        }
        if (year > 2100) return null

        val leapMonth = leapMonthOf(year)
        var isLeap = false
        var month = 1
        while (month <= 12) {
            val daysInMonth = if (isLeap) leapMonthDays(year) else lunarMonthDays(year, month)
            if (offset < daysInMonth) break
            offset -= daysInMonth
            if (leapMonth > 0 && month == leapMonth && !isLeap) {
                isLeap = true
            } else {
                if (isLeap) isLeap = false
                month++
            }
        }
        val day = offset + 1
        val stem = HEAVENLY_STEMS[(year - 4).mod(10)]
        val branch = EARTHLY_BRANCHES[(year - 4).mod(12)]
        val zodiac = ZODIACS[(year - 4).mod(12)]
        val monthText = (if (isLeap) "闰" else "") + LUNAR_MONTHS[(month - 1).coerceIn(0, 11)]
        val dayText = LUNAR_DAYS[(day - 1).coerceIn(0, 29)]
        return LunarDate(
            lunarYear = year,
            lunarMonth = month,
            lunarDay = day,
            isLeapMonth = isLeap,
            ganZhiYear = "$stem$branch",
            zodiac = zodiac,
            monthText = monthText,
            dayText = dayText,
        )
    }

    private fun leapMonthOf(year: Int): Int = LUNAR_INFO[year - 1900] and 0xF

    private fun leapMonthDays(year: Int): Int =
        if (leapMonthOf(year) == 0) 0 else if ((LUNAR_INFO[year - 1900] and 0x10000) != 0) 30 else 29

    private fun lunarMonthDays(year: Int, month: Int): Int =
        if ((LUNAR_INFO[year - 1900] and (0x10000 shr month)) != 0) 30 else 29

    private fun lunarYearDays(year: Int): Int {
        var sum = 348
        var mask = 0x8000
        val info = LUNAR_INFO[year - 1900]
        while (mask > 0x0008) {
            if ((info and mask) != 0) sum++
            mask = mask shr 1
        }
        return sum + leapMonthDays(year)
    }
}
