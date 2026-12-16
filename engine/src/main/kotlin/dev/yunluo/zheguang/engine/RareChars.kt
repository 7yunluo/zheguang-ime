// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import dev.yunluo.zheguang.core.Syllables
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * 生僻字候选表：按音节查随包主词库之外的汉字或读音。
 *
 * 资源 `rare_chars.tsv.gz` 由 `dict/build_rare_chars.py` 生成，每行 `音节<TAB>汉字…`，
 * 剔除主词库同音节已收录的单字，桶内按笔画数从少到多排。开启开关后这些字整段接在候选末尾，不参与前面的排序。
 */
object RareChars {

    private const val RESOURCE = "/rare_chars.tsv.gz"

    private val validSyllables: Set<String> = Syllables.FULL_PINYIN_ALL.toSet()

    /** 仅存在于生僻字表、不在常规音节表里的非常用音节（不改 Syllables.ALL，避免与 syllable_bigram.bin 维度失配）。 */
    private val rareExtraSyllables: Set<String> = setOf("bong", "din", "hng", "len", "nia", "nun", "wong")

    /** 是否属于生僻字表专属的非常用音节。 */
    fun isExtraSyllable(syllable: String): Boolean = syllable.lowercase() in rareExtraSyllables

    private val loadLock = Any()

    @Volatile
    private var loadedTable: Map<String, String>? = null

    /** 表是否已经在内存里就绪（未就绪时主线程可先跳过、异步预热，避免首键同步解压 gzip）。 */
    val isLoaded: Boolean get() = loadedTable != null

    private fun table(): Map<String, String> {
        loadedTable?.let { return it }
        return synchronized(loadLock) {
            loadedTable ?: load().also { loadedTable = it }
        }
    }

    /** 表读到了没有；读不到时开关等于不生效。 */
    val available: Boolean get() = table().isNotEmpty()

    /** 启动预热：把整张表读进内存。 */
    fun warm() {
        table()
    }

    /** 某个音节的生僻字，按笔画数从少到多；表里没有这个音节时为空。 */
    fun charsOf(syllable: String): List<String> =
        extractChars(table()[Syllables.canonicalFullPinyinSyllable(syllable.lowercase())])

    /** 表已就绪时返回生僻字列表，未就绪时返回 null（不阻塞调用线程解压资源）。 */
    fun charsOfIfLoaded(syllable: String): List<String>? {
        val current = loadedTable ?: return null
        return extractChars(current[Syllables.canonicalFullPinyinSyllable(syllable.lowercase())])
    }

    private fun extractChars(chars: String?): List<String> {
        if (chars == null) return emptyList()
        val result = ArrayList<String>(chars.length)
        var index = 0
        while (index < chars.length) {
            val codePoint = chars.codePointAt(index)
            result.add(String(Character.toChars(codePoint)))
            index += Character.charCount(codePoint)
        }
        return result
    }

    /**
     * 编码只有一个完整音节时返回它；多音节、没打完的音、九键还留着数字时返回 null。
     *
     * @param doublePinyin 双拼方案下按每两键一个音节解；全拼与九键的已确认音节按字母解
     */
    fun singleSyllable(
        input: String,
        doublePinyin: Boolean,
        scheme: DoublePinyinScheme,
        separator: Char,
    ): String? {
        if (input.isEmpty()) return null
        // 九键里还没确定的音节是数字，读不出生僻字
        if (input.any { it in '0'..'9' }) return null
        if (!doublePinyin) {
            val trimmed = input.lowercase().trim()
            if (trimmed in rareExtraSyllables) return trimmed
            val only = SyllablePick.syllables(input, doublePinyin = false, separator).singleOrNull()?.lowercase()
            return only?.takeIf { it in validSyllables || it in rareExtraSyllables }
        }
        val decoding = DoublePinyin.decode(input, scheme, limit = 1).firstOrNull() ?: return null
        if (decoding.partial) return null
        return decoding.syllables.singleOrNull()?.takeIf { it in validSyllables }
    }

    private fun load(): Map<String, String> {
        val stream: InputStream = RareChars::class.java.getResourceAsStream(RESOURCE) ?: return emptyMap()
        val table = HashMap<String, String>(512)
        GZIPInputStream(stream.buffered()).use { gzip ->
            gzip.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                if (line.isEmpty() || line[0] == '#') return@forEachLine
                val tab = line.indexOf('\t')
                if (tab <= 0 || tab == line.lastIndex) return@forEachLine
                table[line.substring(0, tab)] = line.substring(tab + 1)
            }
        }
        return table
    }
}
