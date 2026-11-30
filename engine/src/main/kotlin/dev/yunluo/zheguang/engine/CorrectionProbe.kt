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
 * 错字纠正比第一条查到候选的变体多出 [spread] 罚分的就不再查。
 */
class CorrectionProbe(
    private val fuzzy: List<InputVariant>,
    private val typo: List<InputVariant>,
    private val spread: Double,
) {
    private val variants = ArrayList<Pair<InputVariant, List<String>>>()
    private val typoInputs = HashSet<String>()
    private var reading = ""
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
            typoIndex = typo.size
            return true
        }
        val list = probe(variant.input)
        if (list.isEmpty()) return true
        if (best.isNaN()) {
            best = variant.penalty
            reading = variant.input
        }
        variants.add(variant to list)
        typoInputs.add(variant.input)
        return true
    }

    /** 到目前为止的结果。 */
    fun snapshot(): CorrectionResult = CorrectionResult(variants.toList(), typoInputs.toSet(), reading)
}
