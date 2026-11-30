// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 快速打符号：打出来的编码或候选正好是某个符号的名字时，候选里补上那个符号。
 *
 * 资源 `symbol_names.tsv` 每行 `名字<TAB>符号`，`#` 开头是注释。名字全是英文字母的
 * 按编码整串比对（`sigma`、`left`、`degree`），其余按候选词面比对（`左箭头`、`无穷`）。
 */
object SymbolNames {

    /** 英文名字最长多少个字母，比这串输入还长就不可能是名字。 */
    const val MAX_NAME_LENGTH: Int = 16

    /** 汉字名字在候选里往前看几条。 */
    const val LOOKAHEAD: Int = 6

    private const val RESOURCE = "/symbol_names.tsv"

    /** 英文名与汉字名各一份「名字 → 符号」。 */
    private class Table(val latin: Map<String, String>, val han: Map<String, String>)

    private val table: Table by lazy { load() }

    /** 表里全部英文名，供测试与查表用。 */
    val latinNames: Set<String> get() = table.latin.keys

    /** 表里全部汉字名，供测试与查表用。 */
    val hanNames: Set<String> get() = table.han.keys

    /** 名字对应的符号，英文名与汉字名都查，查不到返回 null。 */
    fun symbolOf(name: String): String? = table.latin[name] ?: table.han[name]

    /**
     * 编码整串就是一个英文符号名时返回它的符号；先按原样查（`Sigma` → `Σ`），再按小写查。
     */
    fun forInput(input: String): String? {
        if (input.isEmpty() || input.length > MAX_NAME_LENGTH) return null
        table.latin[input]?.let { return it }
        if (input.any { it in 'A'..'Z' }) table.latin[input.lowercase()]?.let { return it }
        return null
    }

    /** 候选最前面几条里有符号名时返回那个符号，按候选顺序取第一条命中的。 */
    fun forCandidates(candidates: List<String>): String? {
        if (candidates.isEmpty()) return null
        for (index in 0 until minOf(LOOKAHEAD, candidates.size)) {
            table.han[candidates[index]]?.let { return it }
        }
        return null
    }

    /** 先按编码、再按候选取符号；两样都没有就返回 null。 */
    fun match(input: String, candidates: List<String>): String? =
        forInput(input) ?: forCandidates(candidates)

    private fun load(): Table {
        val latin = LinkedHashMap<String, String>()
        val han = LinkedHashMap<String, String>()
        val stream = SymbolNames::class.java.getResourceAsStream(RESOURCE)
            ?: return Table(latin, han)
        stream.bufferedReader(Charsets.UTF_8).useLines { lines ->
            for (line in lines) {
                if (line.isEmpty() || line.startsWith("#")) continue
                val tab = line.indexOf('\t')
                if (tab <= 0) continue
                val name = line.substring(0, tab).trim()
                val symbol = line.substring(tab + 1).trim()
                if (name.isEmpty() || symbol.isEmpty()) continue
                if (name.all { it in 'a'..'z' || it in 'A'..'Z' }) {
                    latin.getOrPut(name) { symbol }
                } else {
                    han.getOrPut(name) { symbol }
                }
            }
        }
        return Table(latin, han)
    }
}
