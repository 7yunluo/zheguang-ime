// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

/** 输入引擎：把一串编码换成候选词。 */
interface InputEngine {
    fun candidates(input: String): List<String>

    /** 取前 [limit] 条候选；候选栏滑到末尾抬档位时用，引擎不支持就照旧返回整份。 */
    fun candidates(input: String, limit: Int): List<String> = candidates(input)

    fun reset()

    /** 查询任意编码的候选，不改变主组字状态，供纠错变体使用。 */
    fun probe(input: String): List<String> = candidates(input)

    /** 记录用户选中的候选词，供词频学习使用。 */
    fun selectCandidate(word: String, input: String) = Unit

    /** 导出用户词频，格式为 `词<TAB>拼音<TAB>次数`。 */
    fun exportUserWords(): String = ""

    /** 导入用户词频，格式为 `词<TAB>拼音<TAB>次数`。 */
    fun importUserWords(text: String) = Unit
}
