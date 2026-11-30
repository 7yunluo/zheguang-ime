// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import android.content.res.AssetManager
import dev.yunluo.zheguang.engine.NineKeySyllables

/**
 * 评测夹具：`eval/fixtures/t9_cases.tsv`（`id / text / pinyin / keys / split`）。
 *
 * 26 键回放（全拼 / 小鹤双拼）用这份；九键回放 `EvalReplayTest` 自带读取，因为要多算几组分段对照。
 */
internal object EvalFixtures {

    /** 一条用例；编码按方案现算。 */
    internal class Case(val id: String, val text: String, val syllables: List<String>) {
        /** 九键数字码，音节边界用 `'` 隔开。 */
        val nineKeys: String get() = syllables.map { NineKeySyllables.code(it) }.joinToString("'")

        /** 第一个音节的九键数字码。 */
        val nineFirstKeys: String get() = NineKeySyllables.code(syllables.first())

        /** 全拼码。 */
        val fullPinyin: String get() = syllables.joinToString("")

        /** 第一个音节的全拼码。 */
        val firstPinyin: String get() = syllables.first()
    }

    fun read(assets: AssetManager): List<Case> {
        val lines = assets.open("t9_cases.tsv").bufferedReader().use { it.readLines() }
        val cases = ArrayList<Case>(lines.size)
        for (line in lines) {
            if (line.isBlank() || line.startsWith("#")) continue
            val fields = line.split('\t')
            if (fields.size < 4 || fields[0] == "id") continue
            val syllables = fields[2].trim().split(' ').filter { it.isNotEmpty() }
            if (syllables.isEmpty() || syllables.any { NineKeySyllables.code(it).isEmpty() }) continue
            cases.add(Case(fields[0], fields[1].trim(), syllables))
        }
        return cases
    }

    /** 目标文本在候选里的名次（从 1 起），不在候选里返回 -1。 */
    fun rankOf(candidates: List<String>, target: String): Int {
        val index = candidates.indexOf(target)
        return if (index < 0) -1 else index + 1
    }

    /** 一行事件。 */
    fun event(id: String, stage: String, rank: Int): String = "EVAL\t$id\t$stage\t$rank\t-"
}
