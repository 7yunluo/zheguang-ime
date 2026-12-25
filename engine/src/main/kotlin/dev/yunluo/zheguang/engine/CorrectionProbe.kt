// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

/** 一轮纠错探测的结果。 */
data class CorrectionResult(
    /** 查到候选的变体与它的候选。 */
    val variants: List<Pair<InputVariant, List<String>>> = emptyList(),
    /** 其中属于错字纠正（不含模糊音）的变体编码。 */
    val typoInputs: Set<String> = emptySet(),
    /** 最可信的那个错字纠正读音，空表示没有。 */
    val reading: String = "",
)

/**
 * 纠错探测：先模糊音、再错字纠正，按可信度一个一个向引擎查，可以分几段查完。
 *
 * 错字纠正比已命中强候选罚分超出 [spread] 的单条变体会跳过，但不再误截断后续更低罚分的高词频变体；
 * 可通过 [isStrongHit] 防止弱单字兜底锁死探测窗口、遮蔽后续更优的纠错结果。
 */
class CorrectionProbe(
    private val fuzzy: List<InputVariant>,
    private val typo: List<InputVariant>,
    private val spread: Double,
    private val isStrongHit: ((List<String>) -> Boolean)? = null,
) {
    private val variants = ArrayList<Pair<InputVariant, List<String>>>()
    private val typoInputs = HashSet<String>()
    private var reading = ""
    private var readingStrong = false
    private var fuzzyIndex = 0
    private var typoIndex = 0
    private var best = Double.NaN

    /** 是否已经查完。 */
    val done: Boolean
        get() = fuzzyIndex >= fuzzy.size && typoIndex >= typo.size

    /** 查下一个变体；已经查完时返回 false。 */
    fun step(probe: (String) -> List<String>): Boolean {
        if (fuzzyIndex < fuzzy.size) {
            val variant = fuzzy[fuzzyIndex++]
            val list = probe(variant.input)
            if (list.isNotEmpty()) variants.add(variant to list)
            return true
        }
        if (typoIndex >= typo.size) return false
        val variant = typo[typoIndex++]
        if (!best.isNaN() && variant.penalty > best + spread) {
            // 仅跳过当前超阈变体，避免权重优先排序下误截断后面更低罚分的变体
            return true
        }
        val list = probe(variant.input)
        if (list.isEmpty()) return true
        val strong = isStrongHit?.invoke(list) ?: true
        if (strong) {
            if (best.isNaN() || variant.penalty < best) {
                best = variant.penalty
                reading = variant.input
                readingStrong = true
            }
        } else if (reading.isEmpty() && !readingStrong) {
            reading = variant.input
        }
        variants.add(variant to list)
        typoInputs.add(variant.input)
        return true
    }

    /** 到目前为止的结果。 */
    fun snapshot(): CorrectionResult = CorrectionResult(variants.toList(), typoInputs.toSet(), reading)
}
