// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 笔画键盘左侧常用偏旁部首条目。
 *
 * @param glyph 展示字形（如 `氵`、`亻`、`木`）
 * @param code GB 规范笔顺编码（`h/s/p/n/z`）
 * @param variants 常见容错笔顺变体编码，与主码合并供引擎做多变体前缀联合检索
 */
data class StrokeRadical(
    val glyph: String,
    val code: String,
    val variants: List<String> = emptyList(),
) {
    /** 全部有效笔顺码（规范主码在前，去重）。 */
    val allCodes: List<String> = buildList(1 + variants.size) {
        add(code)
        for (variant in variants) {
            if (variant.isNotEmpty() && variant != code && variant !in this) {
                add(variant)
            }
        }
    }
}

/**
 * 笔画键盘智能部首/偏旁快捷表（Top 36 高频现代通用偏旁，按常用汉字覆盖与使用频次排序）。
 *
 * 空闲态直接展示最高频偏旁；输入 1+ 画后按前缀动态筛选更长偏旁，点一下即可补全该部首完整笔画序列。
 */
object StrokeRadicals {

    /** 设置页预览图里左侧部首栏显示的默认前三项。 */
    val PREVIEW_MARKS: List<String> = listOf("亻", "氵", "木")

    /** Top 36 常用偏旁部首表。 */
    val all: List<StrokeRadical> = listOf(
        StrokeRadical("亻", "ps"),
        StrokeRadical("氵", "nnh", listOf("nnn")),
        StrokeRadical("木", "hspn"),
        StrokeRadical("口", "szh"),
        StrokeRadical("艹", "hss", listOf("hshs", "shhs")),
        StrokeRadical("扌", "hsh", listOf("hzh")),
        StrokeRadical("讠", "nz"),
        StrokeRadical("女", "zph"),
        StrokeRadical("日", "szhh"),
        StrokeRadical("月", "pzhh"),
        StrokeRadical("土", "hsh"),
        StrokeRadical("纟", "zzh", listOf("zzz")),
        StrokeRadical("宀", "nnz"),
        StrokeRadical("辶", "nzn", listOf("nzzn")),
        StrokeRadical("阝", "zs", listOf("zzs")),
        StrokeRadical("钅", "phhhz"),
        StrokeRadical("禾", "phspn"),
        StrokeRadical("心", "nznn", listOf("znnn", "nnzn")),
        StrokeRadical("火", "nppn", listOf("npnp", "pnpn")),
        StrokeRadical("石", "hpszh"),
        StrokeRadical("竹", "phnphn"),
        StrokeRadical("虫", "szhshn"),
        StrokeRadical("目", "szhhh"),
        StrokeRadical("贝", "szpn"),
        StrokeRadical("门", "nsz", listOf("snz")),
        StrokeRadical("广", "nhp"),
        StrokeRadical("疒", "nhpnh", listOf("nhpnn")),
        StrokeRadical("礻", "nzsn", listOf("nhpsn")),
        StrokeRadical("衤", "nzspn", listOf("nhpspn")),
        StrokeRadical("走", "hshshpn"),
        StrokeRadical("足", "szhshsh", listOf("szhshpn", "szhshzh")),
        StrokeRadical("王", "hhsh"),
        StrokeRadical("忄", "nns", listOf("nsn", "snn")),
        StrokeRadical("冫", "nh", listOf("nn")),
        StrokeRadical("厂", "hp"),
        StrokeRadical("力", "zp", listOf("pz")),
    )

    private val byGlyph: Map<String, StrokeRadical> = all.associateBy { it.glyph }

    /** 按部首字形查找条目，不在内置表里时返回 null。 */
    fun findByGlyph(glyph: String): StrokeRadical? = byGlyph[glyph]

    /**
     * 按当前已输入的笔画前缀筛选候选偏旁部首：
     * - [composing] 为空时按高频顺序返回前 [maxResults] 个常用偏旁；
     * - [composing] 非空时返回所有「某有效码以当前前缀开头且严格更长」的偏旁（支持通配符 `*`），
     *   规范主码命中的排在变体命中的前面，各段内保持高频序。
     */
    fun radicalsForPrefix(composing: String, maxResults: Int = 16): List<StrokeRadical> {
        if (maxResults <= 0) return emptyList()
        val prefix = composing.trim().lowercase()
        if (prefix.isEmpty()) return all.take(maxResults)
        if (prefix.any { it !in StrokeKeys.INPUT }) return emptyList()

        val primaryHits = ArrayList<StrokeRadical>()
        val variantHits = ArrayList<StrokeRadical>()
        for (radical in all) {
            if (matchesStrictlyLonger(radical.code, prefix)) {
                primaryHits += radical
            } else if (radical.variants.any { matchesStrictlyLonger(it, prefix) }) {
                variantHits += radical
            }
        }
        val merged = ArrayList<StrokeRadical>(minOf(primaryHits.size + variantHits.size, maxResults))
        for (item in primaryHits) {
            if (merged.size >= maxResults) return merged
            merged += item
        }
        for (item in variantHits) {
            if (merged.size >= maxResults) return merged
            merged += item
        }
        return merged
    }

    /** 检查候选部首编码 [candidateCode] 是否以 [prefix]（可含 `*` 通配符）开头且严格更长。 */
    internal fun matchesStrictlyLonger(candidateCode: String, prefix: String): Boolean {
        if (candidateCode.length <= prefix.length) return false
        for (index in prefix.indices) {
            val expected = prefix[index]
            if (expected != StrokeKeys.WILDCARD && candidateCode[index] != expected) {
                return false
            }
        }
        return true
    }

    /** 检查 [candidateCode] 是否以 [prefix]（可含 `*` 通配符）开头（允许等长）。 */
    internal fun matchesPrefix(candidateCode: String, prefix: String): Boolean {
        if (candidateCode.length < prefix.length) return false
        for (index in prefix.indices) {
            val expected = prefix[index]
            if (expected != StrokeKeys.WILDCARD && candidateCode[index] != expected) {
                return false
            }
        }
        return true
    }
}

/**
 * 笔画组字过程中的单步操作记录，用于精确展示（部首+后续笔画）与退格一步撤销。
 *
 * @param previousCode 本步之前的完整编码
 * @param code 本步之后的完整编码
 * @param strokeChar 若本步为单画输入，记录输入字符（`h` / `s` / `p` / `n` / `z` / `*`）；部首步为 `'\u0000'`
 * @param radical 若本步为点击部首输入，记录部首对象；单画步为 null
 * @param replacesPrefix 若为 true，说明本步以“前缀补全”语义吸收了此前的全部输入（如 `n` → `氵(nnh)`）
 */
data class StrokeStep(
    val previousCode: String,
    val code: String,
    val strokeChar: Char = '\u0000',
    val radical: StrokeRadical? = null,
    val replacesPrefix: Boolean = false,
)

/**
 * 笔画组字步进状态机（纯 Kotlin，支持单画追加、部首一键输入/前缀补全、一步退格撤销与多变体查询切片）。
 *
 * 示例：
 * - 空闲点 `氵(nnh)` → `code="nnh"`, `displayText()="氵"`, 退格 1 次 → `code=""`；
 * - 先打 `n` 再点 `氵(nnh)` → 前缀补全为 `code="nnh"`, `displayText()="氵"`, 退格 1 次 → 精确退回 `code="n"`, `displayText()="丶"`；
 * - 点 `氵(nnh)` 后再打 `h` → `code="nnhh"`, `displayText()="氵一"`, `activeRadicalCodes=["nnh","nnn"]`, `suffixAfterRadical="h"`。
 */
class StrokeCompositionState {

    private val steps = ArrayList<StrokeStep>()

    /** 当前完整规范编码串（如 `"nnhh"`）。 */
    val code: String
        get() = steps.lastOrNull()?.code.orEmpty()

    /** 是否为空。 */
    val isEmpty: Boolean
        get() = steps.isEmpty()

    /** 当前步数。 */
    val stepCount: Int
        get() = steps.size

    /** 只读步骤快照，供测试与调试观测。 */
    fun stepsSnapshot(): List<StrokeStep> = steps.toList()

    /**
     * 当前生效的起始部首条目；当开头是由点击部首产生（含前缀补全）时返回该部首，否则为 null。
     */
    val activeRadical: StrokeRadical?
        get() {
            val base = activeStartIndex()
            return steps.getOrNull(base)?.radical
        }

    /**
     * 当前生效起始部首的全部有效笔顺码（规范主码 + 容错变体码），供引擎多变体前缀联合检索；
     * 若当前组字未通过点击部首起始，返回空列表。
     */
    val activeRadicalCodes: List<String>
        get() = activeRadical?.allCodes.orEmpty()

    /**
     * 紧跟在 [activeRadical] 之后的后续编码切片；无起始部首时返回完整 [code]。
     */
    val suffixAfterRadical: String
        get() {
            val base = activeStartIndex()
            val head = steps.getOrNull(base) ?: return ""
            if (head.radical == null) return code
            val full = code
            val headLen = head.code.length
            return if (full.length >= headLen) full.substring(headLen) else ""
        }

    /**
     * 返回引擎可直接检索的编码列表：若存在多变体起始部首则展开为每个变体码拼接后续编码，否则返回 `[code]`（空输入时返回空表）。
     */
    fun queryCodes(): List<String> {
        val current = code
        if (current.isEmpty()) return emptyList()
        val radicalCodes = activeRadicalCodes
        if (radicalCodes.size <= 1) return listOf(current)
        val suffix = suffixAfterRadical
        return radicalCodes.map { it + suffix }.distinct()
    }

    /** 追加单个笔画码或通配符（`h` / `s` / `p` / `n` / `z` / `*`）；非法字符忽略并返回 false。 */
    fun appendStroke(ch: Char): Boolean {
        val lower = ch.lowercaseChar()
        if (lower !in StrokeKeys.INPUT) return false
        val prev = code
        steps += StrokeStep(
            previousCode = prev,
            code = prev + lower,
            strokeChar = lower,
            radical = null,
            replacesPrefix = false,
        )
        return true
    }

    /**
     * 应用点击部首：
     * - 若当前非空编码恰好是该部首某有效码的严格前缀，按**前缀补全**语义将编码推进至该部首主码（不重复拼接），
     *   按一次退格即可精确退回补全前的前缀；
     * - 否则（空闲态或续接次级部件）直接追加该部首主码，按一次退格即整块撤销该部首。
     */
    fun applyRadical(radical: StrokeRadical): String {
        val prev = code
        val completesPrefix = prev.isNotEmpty() && radical.allCodes.any {
            StrokeRadicals.matchesStrictlyLonger(it, prev)
        }
        val nextCode = if (completesPrefix) radical.code else prev + radical.code
        steps += StrokeStep(
            previousCode = prev,
            code = nextCode,
            strokeChar = '\u0000',
            radical = radical,
            replacesPrefix = completesPrefix,
        )
        return nextCode
    }

    /**
     * 退格一步：弹出栈顶步进记录（单画删 1 画，部首一键撤回整个部首或退回补全前的前缀）。
     *
     * @return 若实际撤销了一步返回 true，已为空时返回 false
     */
    fun backspace(): Boolean {
        if (steps.isEmpty()) return false
        steps.removeAt(steps.lastIndex)
        return true
    }

    /** 清空全部笔画与部首状态。 */
    fun clear() {
        steps.clear()
    }

    /**
     * 从纯编码串重置状态（如分词退回上一段已选字的编码时同步状态机）。
     */
    fun resetFromRawCode(rawCode: CharSequence) {
        steps.clear()
        for (ch in rawCode) {
            appendStroke(ch)
        }
    }

    /**
     * 生成展示给 Preedit 气泡 / 面板顶栏的文本：
     * 部首步显示部首字形（如 `氵`），单画步通过 [StrokeKeys.display] 转为标准笔画（`一丨丿丶㇜`）。
     */
    fun displayText(hzChar: Char = StrokeKeys.DEFAULT_HZ_CHAR): String {
        if (steps.isEmpty()) return ""
        val start = activeStartIndex()
        val builder = StringBuilder(steps.size)
        for (index in start until steps.size) {
            val step = steps[index]
            if (step.radical != null) {
                builder.append(step.radical.glyph)
            } else {
                builder.append(StrokeKeys.display(step.strokeChar, hzChar))
            }
        }
        return builder.toString()
    }

    /** 找到最后一个发生前缀补全的步骤下标；若无则返回 0。 */
    private fun activeStartIndex(): Int {
        for (index in steps.lastIndex downTo 0) {
            if (steps[index].replacesPrefix) return index
        }
        return 0
    }
}
