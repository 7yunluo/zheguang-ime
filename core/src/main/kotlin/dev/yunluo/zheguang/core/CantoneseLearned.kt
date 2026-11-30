// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 粤拼按输入码记下选过的词：同一串码再打一遍时，选过的词排在引擎候选前面。
 *
 * 格式与淘汰规则沿用 [JapaneseLearned]（`码<TAB>词<TAB>次数`），只是单独一份文件。
 */
object CantoneseLearned {

    /** 解析 `码<TAB>词<TAB>次数`，坏行跳过。 */
    fun parse(text: String): Map<String, List<JapaneseLearned.Entry>> = JapaneseLearned.parse(text)

    /** 编回文本。 */
    fun encode(entries: Map<String, List<JapaneseLearned.Entry>>): String =
        JapaneseLearned.encode(entries)

    /** 记一次：这个码下把它挪到最前，次数加一。 */
    fun add(
        entries: Map<String, List<JapaneseLearned.Entry>>,
        code: String,
        word: String,
    ): Map<String, List<JapaneseLearned.Entry>> = JapaneseLearned.add(entries, code, word)

    /** 这个码下学着过的词，最近选的在前。 */
    fun wordsFor(entries: Map<String, List<JapaneseLearned.Entry>>, code: String): List<String> =
        JapaneseLearned.wordsFor(entries, code)
}
