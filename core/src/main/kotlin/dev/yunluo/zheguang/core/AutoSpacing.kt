// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 中英文 / 中文与数字混排自动空格的决策结果。
 *
 * @param text 加上自动空格后的最终上屏文本
 * @param leadingSpaceAdded 是否在开头自动补了空格
 * @param trailingSpaceAdded 是否在末尾自动补了空格（光标后紧邻异脚本字符时）
 * @param internalSpacesAdded 是否在本次上屏文本内部补了空格及补空格数量（如 `写Python` → `写 Python`）
 */
data class AutoSpaceResult(
    val text: String,
    val leadingSpaceAdded: Boolean = false,
    val trailingSpaceAdded: Boolean = false,
    val internalSpacesAdded: Int = 0,
) {
    /** 此次上屏是否补了任何自动空格。 */
    val anySpaceAdded: Boolean
        get() = leadingSpaceAdded || trailingSpaceAdded || internalSpacesAdded > 0
}

/**
 * 盘古之白（中英 / 中文与数字自动空格）纯策略引擎。
 *
 * - 在汉字与 ASCII 字母/数字之间自动插入 1 个半角空格（如 `我用 GitHub 写了 3 个 PR`）；
 * - 自动避开标点、单位（`100%`、`3℃`、`90°`、`￥100`）与中文序数惯用语（`第1个`、`第3天`、`初1`、`周3`）；
 * - 密码、URL、邮箱、代码/终端、纯数字场景自动禁用；
 * - 返回是否补了空格的元数据，供 [RollbackStack] 实现单键退格撤回自动空格。
 */
object AutoSpacing {

    /** 紧跟在数字后面时不插空格的单位符号。 */
    private val ATTACHED_UNITS: Set<Char> = setOf('%', '％', '℃', '℉', '°', '‰', '‱', '′', '″')

    /** 紧跟在数字前面时不插空格的货币/编号前缀。 */
    private val PREFIX_SYMBOLS: Set<Char> = setOf('￥', '¥', '$', '＄', '€', '£', '№')

    /** 后面紧接数字时不插空格的中文序数/星期前缀字。 */
    private val ORDINAL_PREFIXES: Set<Char> = setOf('第', '初', '周', '大', '高', '小')

    /** 紧跟「第N」等序数后的常见量词/单位字，不插空格（如 `第1个`、`第3天`、`第2次`）。 */
    private val ORDINAL_SUFFIXES: Set<Char> = setOf(
        '个', '天', '次', '名', '章', '节', '页', '步', '位', '条', '种', '集', '季', '期',
        '排', '行', '列', '题', '版', '代', '层', '楼', '号', '届', '年', '月', '日', '周',
        '回', '遍', '轮', '场', '局', '关', '级', '等', '组', '队', '班', '部', '篇', '卷',
        '人', '名', '套', '件', '批', '项', '款', '点', '分', '秒',
    )

    /**
     * 计算把 [inserting] 上屏到 `[beforeCursor] | [afterCursor]` 之间时的自动空格结果。
     *
     * 依次处理前边界（[beforeCursor] 与 [inserting] 开头）、[inserting] 内部中英/数字交界
     * （如 `写Python` → `写 Python`）以及后边界（[inserting] 结尾与 [afterCursor] 开头）。
     */
    fun plan(
        beforeCursor: String,
        inserting: String,
        afterCursor: String = "",
        enabled: Boolean = true,
        sceneDisabled: Boolean = false,
    ): AutoSpaceResult {
        if (!enabled || sceneDisabled || inserting.isEmpty()) {
            return AutoSpaceResult(text = inserting)
        }
        val context = StringBuilder(beforeCursor.length + inserting.length + 8).append(beforeCursor)
        val out = StringBuilder(inserting.length + 8)
        var leadingSpaceAdded = false
        var internalSpacesAdded = 0

        for (index in inserting.indices) {
            val ch = inserting[index]
            if (context.isNotEmpty() && needsBoundarySpace(context.toString(), ch.toString())) {
                if (index == 0) {
                    leadingSpaceAdded = true
                } else {
                    internalSpacesAdded++
                }
                context.append(' ')
                out.append(' ')
            }
            context.append(ch)
            out.append(ch)
        }

        val trailingSpaceAdded = afterCursor.isNotEmpty() &&
            needsBoundarySpace(context.toString(), afterCursor)
        if (trailingSpaceAdded) {
            out.append(' ')
        }

        return AutoSpaceResult(
            text = out.toString(),
            leadingSpaceAdded = leadingSpaceAdded,
            trailingSpaceAdded = trailingSpaceAdded,
            internalSpacesAdded = internalSpacesAdded,
        )
    }

    /**
     * 规范化一整段已存在文本里的中英/数字间距（适合预览与离线测试）。
     */
    fun formatText(text: String, enabled: Boolean = true): String {
        if (!enabled || text.length < 2) return text
        return plan(beforeCursor = "", inserting = text, afterCursor = "", enabled = true).text
    }

    /**
     * 判断 [left] 末尾与 [right] 开头之间是否需要自动补一个空格。
     */
    fun needsBoundarySpace(left: String, right: String): Boolean {
        if (left.isEmpty() || right.isEmpty()) return false
        val l = left.last()
        val r = right.first()
        if (l.isWhitespace() || r.isWhitespace()) return false
        if (l in PREFIX_SYMBOLS || r in ATTACHED_UNITS) return false

        val lHan = isHan(l)
        val rHan = isHan(r)
        val lAlnum = isAsciiAlnum(l)
        val rAlnum = isAsciiAlnum(r)

        // 汉字 + 字母/数字
        if (lHan && rAlnum) {
            // URL 或文件路径内部不拆开（如 https://example.com/文档2026、C:\文档\报告1）
            if (isInsideUrlOrPathToken(left)) return false
            // 序数/星期惯用语不加空格：第1、初1、周3、星期5
            if (r in '0'..'9' && isOrdinalPrefix(left)) return false
            // 中文日期/时间内部连写不加空格：2026年12月25日、3点15分、1时30分
            if (r in '0'..'9' && isDateTimeConnector(left)) return false
            return true
        }

        // 字母/数字 + 汉字
        if (lAlnum && rHan) {
            // 紧跟「第1」「初2」「周3」后的量词不加空格：第1个、第3天
            if (l in '0'..'9' && r in ORDINAL_SUFFIXES && endsWithOrdinalNumber(left)) return false
            // 单位直连：3年 / 5月 / 12日 / 100元 / 50块 / 3点 / 10分 / 5秒（仅当数字直接贴着单个常用时间货币单位时）
            if (l in '0'..'9' && r in COMPACT_DIGIT_HAN_UNITS && !precededByAsciiLetter(left)) return false
            return true
        }

        return false
    }

    /** 数字后面习惯直接连写不留空格的中文时间/货币/温度量词（如 2026年、12月、25日、3点、50元）。 */
    private val COMPACT_DIGIT_HAN_UNITS: Set<Char> = setOf(
        '年', '月', '日', '号', '时', '分', '秒', '点', '元', '块', '角', '毛', '度', '斤', '两', '克', '米', '岁',
    )

    /** 中文日期/时间中连接前后两段数字的汉字（如 `2026年12月25日`、`3点15分`、`1时30分`）。 */
    private val DATE_TIME_CONNECTORS: Set<Char> = setOf('年', '月', '点', '时', '分')

    private fun isDateTimeConnector(left: String): Boolean {
        if (left.length < 2) return false
        return left.last() in DATE_TIME_CONNECTORS && left[left.length - 2] in '0'..'9'
    }

    private fun isOrdinalPrefix(left: String): Boolean {
        if (left.isEmpty()) return false
        if (left.endsWith("星期")) return true
        val ch = left.last()
        if (ch !in ORDINAL_PREFIXES) return false
        // 「大/高/小」只在单独成年级称谓或前无汉字时抑制，避免误伤「大小3个」
        if (ch == '大' || ch == '高' || ch == '小') {
            return left.length == 1 || !isHan(left[left.length - 2])
        }
        return true
    }

    private fun endsWithOrdinalNumber(left: String): Boolean {
        var i = left.length
        while (i > 0 && left[i - 1] in '0'..'9') i--
        if (i == left.length || i == 0) return false
        val beforeDigits = left.substring(0, i)
        return isOrdinalPrefix(beforeDigits)
    }

    private fun precededByAsciiLetter(left: String): Boolean {
        var i = left.length
        while (i > 0 && left[i - 1] in '0'..'9') i--
        return i > 0 && (left[i - 1] in 'a'..'z' || left[i - 1] in 'A'..'Z')
    }

    private fun isInsideUrlOrPathToken(left: String): Boolean {
        var start = left.length
        while (start > 0 && !left[start - 1].isWhitespace()) start--
        if (start >= left.length) return false
        val token = left.substring(start)
        if ("://" in token) return true
        val lower = token.lowercase()
        if (lower.startsWith("www.") || lower.startsWith("mailto:")) return true
        if (token.startsWith("/") || token.startsWith("~/") ||
            token.startsWith("./") || token.startsWith("../") ||
            token.startsWith(".\\") || token.startsWith("..\\")
        ) {
            return true
        }
        return token.length >= 3 && token[0].isLetter() && token[1] == ':' && (token[2] == '\\' || token[2] == '/')
    }

    private fun isHan(ch: Char): Boolean =
        ch in '\u4E00'..'\u9FFF' || ch in '\u3400'..'\u4DBF' || ch in '\uF900'..'\uFAFF'

    private fun isAsciiAlnum(ch: Char): Boolean =
        ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9'
}
