// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * rime 的 userdb（用户词典）读取。
 *
 * 两种备份都认：导出文本一行 `编码<TAB>词<TAB>c=次数 d=权重 t=时间`，
 * 备份包是 leveldb 目录（`*.ldb` 表文件与 `*.log` 写日志），键是 `编码<TAB>词` 后跟时间戳，
 * 值是同一段 `c=… d=… t=…`。目录名与里面的方案名不作要求，词条一律按全拼编码取。
 */
object RimeUserDb {

    /** userdb 目录里的一个文件。 */
    class File(val name: String, val bytes: ByteArray)

    /** userdb 里一条记录的原始状态：条目键、次数、衰减权重与写入时的 tick。 */
    class State(val code: String, val word: String, val commits: Int, val dee: Double, val tick: Int)

    /** 值里 `c=` 的次数；负数表示 rime 记下的删除标记。 */
    private val COUNT = Regex("""c=(-?\d+)""")

    /** 值里 `d=` 的衰减权重，rime 排序时按它排。 */
    private val DEE = Regex("""d=(-?[\d.]+(?:[eE][-+]?\d+)?)""")

    /** 值里 `t=` 的写入时间戳。 */
    private val TICK = Regex("""t=(\d+)""")

    /** 全局 tick 的 meta 键。 */
    private val TICK_KEY = "/tick".toByteArray()

    /** 文本是否像 userdb 导出：开头有 `# Rime user dictionary` 或 `#@/db_name`。 */
    fun looksLikeText(text: String): Boolean = text.removePrefix("﻿")
        .lineSequence()
        .take(8)
        .any { line ->
            val trimmed = line.trim()
            trimmed.startsWith("# Rime user dictionary") || trimmed.startsWith("#@/db_name")
        }

    /** 解析导出文本。 */
    fun parseText(text: String): List<UserWordEntry> {
        val result = ArrayList<UserWordEntry>()
        for (line in text.removePrefix("﻿").lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val fields = line.split('\t')
            if (fields.size < 2) continue
            val code = fields[0].trim()
            val word = fields[1].trim()
            if (code.isEmpty() || word.isEmpty()) continue
            if (isAsciiOnly(word)) continue
            // 九键方案的备份里编码是数字串，先还原成拼音再入库
            val pinyin = pinyinOf(code, word) ?: continue
            val count = countOf(fields.getOrNull(2) ?: "")
            if (count <= 0) continue
            result.add(UserWordEntry(word, pinyin, count))
        }
        return UserWords.merge(result)
    }

    /**
     * 逐份文件读进来、边读边合并的累加器。
     *
     * 备份包里的 `.ldb` 读完就能丢掉，不用让整个包的内容同时留在内存里。
     */
    class Reader {

        private val merged = LinkedHashMap<String, UserWordEntry>()

        /** 读一份 `.ldb` / `.sst` / `.log`，按包的顺序并进合并结果；同名键取词频大的那个。 */
        fun add(file: File) {
            for (item in items(file)) {
                val entry = entryOf(item) ?: continue
                val key = "${entry.word}\t${entry.pinyin}"
                // 删除标记：写日志里的删除记录，或表文件里的负数次数
                if (item.deleted || entry.count <= 0) {
                    merged.remove(key)
                    continue
                }
                val old = merged[key]
                if (old == null || entry.count > old.count) merged[key] = entry
            }
        }

        /** 合并好的词条。 */
        fun entries(): List<UserWordEntry> = UserWords.merge(merged.values)
    }

    /** 从备份包的 leveldb 文件取词条；同名键取词频大的那个。 */
    fun entries(files: List<File>): List<UserWordEntry> {
        val reader = Reader()
        for (file in files) reader.add(file)
        return reader.entries()
    }

    /** 读每条记录的次数、衰减权重与写入 tick；同名键按文件顺序取后写的那条。 */
    fun states(files: List<File>): List<State> {
        val merged = LinkedHashMap<String, State>()
        for (file in files) {
            for (item in items(file)) {
                val state = stateOf(item) ?: continue
                val key = "${state.code}\t${state.word}"
                if (item.deleted || state.commits < 0) merged.remove(key) else merged[key] = state
            }
        }
        return merged.values.toList()
    }

    /** 读 userdb 的全局 tick（meta 键 `/tick`）；读不到时为 null。 */
    fun tick(files: List<File>): Int? {
        var value: Int? = null
        for (file in files) {
            for (item in items(file)) {
                if (!item.key.contentEquals(TICK_KEY)) continue
                value = if (item.deleted) null else String(item.value, Charsets.UTF_8).trim().toIntOrNull()
            }
        }
        return value
    }

    /** 一份 userdb 文件里的全部记录。 */
    private fun items(file: File): List<LevelDbFile.Item> = when {
        file.name.endsWith(".ldb", ignoreCase = true) ||
            file.name.endsWith(".sst", ignoreCase = true) -> LevelDbFile.table(file.bytes)
        file.name.endsWith(".log", ignoreCase = true) -> LevelDbFile.log(file.bytes)
        else -> emptyList()
    }

    /** 一条 leveldb 记录转成状态；meta 键与残缺键返回 null。 */
    private fun stateOf(item: LevelDbFile.Item): State? {
        val key = item.key
        if (key.isEmpty() || key[0] == '/'.code.toByte()) return null
        val tab = key.indexOf('\t'.code.toByte())
        if (tab <= 0) return null
        val code = String(key, 0, tab, Charsets.UTF_8).trim()
        var end = tab + 1
        while (end < key.size && (key[end].toInt() and 0xff) >= 0x20) end++
        if (code.isEmpty() || end == tab + 1) return null
        val word = String(key, tab + 1, end - tab - 1, Charsets.UTF_8).trim()
        if (word.isEmpty()) return null
        val text = String(item.value, Charsets.UTF_8)
        return State(
            code = code,
            word = word,
            commits = COUNT.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0,
            dee = DEE.find(text)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: 0.0,
            tick = TICK.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0,
        )
    }

    /** 一条 leveldb 键值转成词条。 */
    private fun entryOf(item: LevelDbFile.Item): UserWordEntry? {
        val key = item.key
        if (key.isEmpty() || key[0] == '/'.code.toByte()) return null
        val tab = key.indexOf('\t'.code.toByte())
        if (tab <= 0) return null
        val code = String(key, 0, tab, Charsets.UTF_8).trim()
        if (code.isEmpty()) return null
        // 键是「编码<TAB>词」再跟一段二进制时间戳
        var end = tab + 1
        while (end < key.size && (key[end].toInt() and 0xff) >= 0x20) end++
        if (end == tab + 1) return null
        val word = String(key, tab + 1, end - tab - 1, Charsets.UTF_8).trim()
        if (word.isEmpty() || isAsciiOnly(word)) return null
        val pinyin = pinyinOf(code, word) ?: return null
        return UserWordEntry(word, pinyin, countOf(item.value))
    }

    /** 备份里的编码：全拼方案直接就是拼音，九键方案是数字串，要按音节表还原。 */
    private fun pinyinOf(code: String, word: String): String? =
        if (NineKeyDigits.isDigits(code)) NineKeyDigits.toPinyin(code, word) else code

    /** 纯英文词条是逐字母敲出来的，不是中文词，跳过。 */
    private fun isAsciiOnly(word: String): Boolean = word.all { it.code < 0x80 }

    /** 值里 `c=` 的次数；给不出时按一次算。 */
    private fun countOf(value: ByteArray): Int =
        countOf(if (value.isEmpty()) "" else String(value, Charsets.UTF_8))

    /** 次数字段的解析：直接写次数或 `c=12 d=0.5 t=99`。 */
    private fun countOf(field: String): Int {
        val text = field.trim()
        if (text.isEmpty()) return 1
        text.toIntOrNull()?.let { return it }
        return COUNT.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
    }
}
