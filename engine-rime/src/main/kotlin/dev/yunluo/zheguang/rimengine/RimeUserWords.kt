// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

import android.util.Log
import dev.yunluo.zheguang.core.RimeUserDb
import dev.yunluo.zheguang.core.UserWordWeight
import dev.yunluo.zheguang.engine.UserWordCode
import java.io.File

/**
 * 手动词与学习词写进 rime 用户词典（userdb）。
 *
 * 每次同步按「次数算出的目标权重」补齐：只有权重不够的码才落一条 leveldb 记录，
 * 删词写删除标记，既不重建短语表也不重建会话，下一个键就能出词。
 */
internal object RimeUserWords {

    private const val TAG = "ZheGuangRime"

    /** 一次事务写多少条；拆小批次，避免单次持原生锁过久卡住首键输入。 */
    private const val BATCH = 256

    /** 定时保鲜时检查次数是否衰减；低于此数的词不做额外保鲜重写。 */
    private const val FRESH_MIN_COUNT = 3

    /** 当前方案没有用户词典通道（日语等）：调用方跳过就好，不算失败。 */
    const val NOT_APPLICABLE = -2

    /** 同步期间用户恢复打字/呼出键盘而主动让出：已保存已完成批次的进度，待下次空闲续跑。 */
    const val YIELDED = -3

    /** 供 script_translator 整句解码读取的用户词典（按全拼音节空格分隔）。 */
    const val SCRIPT_USER_DICT = "user_words_script"

    /** 水位文件头：区分老版 UpdateEntry 写出的旧 userdb（tick 衰减错位），升级后强制重刷一遍。 */
    private const val STAMP_HEADER = "# rime-user-words v2"

    /** 整句组词词典水位头：v3 起排除自动学习系统词与单字，升级时顺带扫描 userdb 残留并彻底写入删除标记。 */
    private const val SCRIPT_STAMP_HEADER = "# rime-user-words v3"

    private fun stampHeaderOf(dict: String): String =
        if (dict == SCRIPT_USER_DICT) SCRIPT_STAMP_HEADER else STAMP_HEADER

    /** 水位文件内容：[seeded] 为假说明 userdb 还是老版写入方式，需要整份重种。 */
    private class Stamp(val seeded: Boolean, val counts: Map<String, Int>)

    /** 一条要写进 userdb 的改动：[count] 为正表示写入次数与目标 dee，-1 是删除标记。 */
    private class Change(val key: String, val count: Int, val dee: Double, val target: Int?)

    /**
     * 把 [entries] 同步进当前方案的 userdb 与组句共用的 [SCRIPT_USER_DICT]；返回写入条数。
     *
     * [refresh] 为真时把所有权重已经衰减的词都补一遍（定时保鲜）；为假时只动次数变了的词，
     * 免得学一个词就顺手重写一大批、把 tick 推上去反而加速别人的衰减。
     * 0 表示没有变化，-1 表示通道坏了要回落静态短语表，-2 表示这个方案没有这条通道。
     */
    fun sync(
        userDataDir: File,
        schema: String,
        entries: List<RimePhraseTable.Entry>,
        refresh: Boolean = false,
        shouldYield: () -> Boolean = { false },
        scriptEntries: List<RimePhraseTable.Entry> = entries,
    ): Int {
        val dict = RimePhraseTable.USER_DICTS[schema] ?: return NOT_APPLICABLE
        if (shouldYield()) return YIELDED
        val written = syncDict(userDataDir, dict, desiredCounts(schema, entries), refresh, shouldYield)
        if (written == YIELDED) return YIELDED
        if (written < 0) return -1
        if (shouldYield()) return YIELDED
        val scriptWritten = syncDict(userDataDir, SCRIPT_USER_DICT, desiredScriptCounts(scriptEntries), refresh, shouldYield)
        if (scriptWritten == YIELDED) return YIELDED
        return written + scriptWritten.coerceAtLeast(0)
    }

    /** 即时补写单条用户词进当前方案 userdb（仅 [pinToTop] 为真时）与 [SCRIPT_USER_DICT]。 */
    fun upsert(
        userDataDir: File,
        schema: String,
        entry: RimePhraseTable.Entry,
        pinToTop: Boolean = true,
        compose: Boolean = true,
    ): Int {
        val dict = RimePhraseTable.USER_DICTS[schema] ?: return NOT_APPLICABLE
        val list = listOf(entry)
        val written = if (pinToTop) upsertDict(userDataDir, dict, desiredCounts(schema, list)) else 0
        val scriptWritten = if (compose) upsertDict(userDataDir, SCRIPT_USER_DICT, desiredScriptCounts(list)) else 0
        return written.coerceAtLeast(0) + scriptWritten.coerceAtLeast(0)
    }

    /** 按字/词删掉它在当前方案 userdb 与 [SCRIPT_USER_DICT] 里的全部编码。 */
    fun deleteEntries(
        userDataDir: File,
        schema: String,
        word: String,
        entries: List<RimePhraseTable.Entry>,
    ): Int {
        val dict = RimePhraseTable.USER_DICTS[schema] ?: return 0
        if (word.isEmpty()) return 0
        var removed = 0
        val codes = LinkedHashSet<String>()
        for (row in RimePhraseTable.rows(schema, entries)) {
            if (row.word == word && row.code.isNotEmpty()) codes.add(row.code)
        }
        for (code in codes) {
            if (deleteFromDict(userDataDir, dict, code, word)) removed++
        }
        val scriptCodes = LinkedHashSet<String>()
        for (entry in entries) {
            if (entry.word == word) scriptCodeOf(entry)?.let(scriptCodes::add)
        }
        for (code in scriptCodes) {
            if (deleteFromDict(userDataDir, SCRIPT_USER_DICT, code, word)) removed++
        }
        return removed
    }

    private fun syncDict(
        userDataDir: File,
        dict: String,
        desired: Map<String, Int>,
        refresh: Boolean,
        shouldYield: () -> Boolean,
    ): Int {
        if (shouldYield()) return YIELDED
        val stampFile = File(userDataDir, "$dict.tsv")
        val dbDir = File(userDataDir, "$dict.userdb")
        // 词典目录被删过时水位不作数，按「全部新增」整份重推
        val live = dbDir.isDirectory
        val header = stampHeaderOf(dict)
        val stamp = if (live) readStamp(stampFile, header) else Stamp(seeded = false, counts = emptyMap())
        val pushed = stamp.counts
        val forceSeed = !stamp.seeded
        if (shouldYield()) return YIELDED
        val needDbScan = live && (refresh || (dict == SCRIPT_USER_DICT && forceSeed))
        val db = if (needDbScan) readDb(dbDir) else null
        if (shouldYield()) return YIELDED
        val changes = ArrayList<Change>()
        // 先记删除标记再写留下的词：同一批里按顺序落到 leveldb；升级清理 user_words_script 时一并清掉 db 中残留的旧系统词
        val staleKeys = LinkedHashSet<String>(pushed.keys)
        if (db != null && dict == SCRIPT_USER_DICT && forceSeed) {
            for ((k, state) in db.entries) {
                if (state.commits >= 0) staleKeys.add(k)
            }
        }
        staleKeys.removeAll(desired.keys)
        for (key in staleKeys.sorted()) {
            changes.add(Change(key, -1, 0.0, null))
        }
        for ((key, count) in desired) {
            val target = UserWordWeight.targetDee(count)
            val pushedCount = pushed[key]
            val changed = when {
                forceSeed -> true
                pushedCount != count -> true
                !refresh || db == null -> false
                count < FRESH_MIN_COUNT -> false
                else -> {
                    val current = db.entries[key]
                    current == null || UserWordWeight.deltaFor(target, current.dee, db.tick - current.tick) > 0
                }
            }
            if (changed) changes.add(Change(key, count, target, count))
        }
        val working = HashMap(pushed)
        if (changes.isEmpty()) {
            if (!stampFile.isFile || forceSeed) writeStamp(stampFile, working, seeded = true, header = header)
            return 0
        }
        var written = 0
        var index = 0
        while (index < changes.size) {
            if (shouldYield()) {
                if (written > 0) writeStamp(stampFile, working, seeded = stamp.seeded, header = header)
                return YIELDED
            }
            val end = minOf(index + BATCH, changes.size)
            val slice = changes.subList(index, end)
            val result = RimeNative.nativeSeedUserWords(
                dict,
                Array(slice.size) { codeOf(slice[it].key) },
                Array(slice.size) { wordOf(slice[it].key) },
                IntArray(slice.size) { slice[it].count },
                DoubleArray(slice.size) { slice[it].dee },
            )
            if (result < 0) {
                // 这一批没落盘：保留旧的 seeded 标记，等全量重写完再落新版本头
                writeStamp(stampFile, working, seeded = stamp.seeded, header = header)
                Log.w(TAG, "用户词典 $dict 写入失败 $result")
                return -1
            }
            written += result
            for (change in slice) {
                val target = change.target
                if (target == null) working.remove(change.key) else working[change.key] = target
            }
            index = end
        }
        writeStamp(stampFile, working, seeded = true, header = header)
        return written
    }

    private fun upsertDict(
        userDataDir: File,
        dict: String,
        desired: Map<String, Int>,
    ): Int {
        if (desired.isEmpty()) return 0
        val stampFile = File(userDataDir, "$dict.tsv")
        val dbDir = File(userDataDir, "$dict.userdb")
        val header = stampHeaderOf(dict)
        val stamp = if (dbDir.isDirectory) readStamp(stampFile, header) else Stamp(seeded = false, counts = emptyMap())
        val pushed = stamp.counts
        val changes = ArrayList<Change>(desired.size)
        for ((key, count) in desired) {
            val oldCount = pushed[key]
            if (stamp.seeded && oldCount != null && oldCount >= count) continue
            changes.add(Change(key, count, UserWordWeight.targetDee(count), count))
        }
        if (changes.isEmpty()) return 0
        val result = RimeNative.nativeSeedUserWords(
            dict,
            Array(changes.size) { codeOf(changes[it].key) },
            Array(changes.size) { wordOf(changes[it].key) },
            IntArray(changes.size) { changes[it].count },
            DoubleArray(changes.size) { changes[it].dee },
        )
        if (result < 0) {
            Log.w(TAG, "用户词典 $dict 即时写入失败 $result")
            return -1
        }
        val working = HashMap(pushed)
        for (change in changes) {
            change.target?.let { working[change.key] = it }
        }
        // 即时补写只动当前条目，未经过全量 sync 重种前保留原 seeded 状态
        writeStamp(stampFile, working, seeded = stamp.seeded && dbDir.isDirectory, header = header)
        return result
    }

    /** 删一条词：写删除标记并把它从水位里摘掉。 */
    fun delete(userDataDir: File, schema: String, code: String, word: String): Boolean {
        val dict = RimePhraseTable.USER_DICTS[schema] ?: return false
        return deleteFromDict(userDataDir, dict, code, word)
    }

    private fun deleteFromDict(userDataDir: File, dict: String, code: String, word: String): Boolean {
        if (code.isEmpty() || word.isEmpty()) return false
        if (RimeNative.nativeDeleteUserWord(dict, code, word) != 1) return false
        val stampFile = File(userDataDir, "$dict.tsv")
        val header = stampHeaderOf(dict)
        val stamp = readStamp(stampFile, header)
        val key = keyOf(code, word)
        if (stamp.counts.containsKey(key)) {
            writeStamp(stampFile, stamp.counts - key, seeded = stamp.seeded, header = header)
        }
        return true
    }

    /** 供 script_translator 查的全拼空格码：只收纯中文且音节合法的词条。 */
    private fun desiredScriptCounts(entries: List<RimePhraseTable.Entry>): Map<String, Int> {
        val result = HashMap<String, Int>(entries.size)
        for (entry in entries) {
            val code = scriptCodeOf(entry) ?: continue
            val key = keyOf(code, entry.word)
            val count = entry.count.coerceAtLeast(1)
            val old = result[key]
            if (old == null || old < count) result[key] = count
        }
        return result
    }

    private fun scriptCodeOf(entry: RimePhraseTable.Entry): String? {
        if (entry.word.any { it.code < 0x80 }) return null
        if (!UserWordCode.validSyllables(entry.syllables)) return null
        return entry.syllables.joinToString(" ")
    }

    /** 这个方案要不要写用户词典里的那些码：键为「码 + TAB + 词」，值是词的使用次数。 */
    private fun desiredCounts(
        schema: String,
        entries: List<RimePhraseTable.Entry>,
    ): Map<String, Int> {
        val result = HashMap<String, Int>(entries.size * 2)
        for (row in RimePhraseTable.rows(schema, entries)) {
            if (row.code.isEmpty()) continue
            val key = keyOf(row.code, row.word)
            val count = row.count.coerceAtLeast(1)
            val old = result[key]
            if (old == null || old < count) result[key] = count
        }
        return result
    }

    /** 当前 userdb 里的权重与全局 tick。 */
    private class DbState(
        val entries: Map<String, RimeUserDb.State> = emptyMap(),
        val tick: Int = 0,
    )

    /** 读 userdb 每条记录的权重与全局 tick；文件按名字排序（leveldb 的编号递增）。 */
    private fun readDb(dir: File): DbState {
        val files = dir.listFiles()?.sortedBy { it.name }?.mapNotNull { file ->
            runCatching { RimeUserDb.File(file.name, file.readBytes()) }.getOrNull()
        }.orEmpty()
        val entries = RimeUserDb.states(files).associateBy { keyOf(it.code, it.word) }
        return DbState(entries, RimeUserDb.tick(files) ?: 0)
    }

    private fun keyOf(code: String, word: String): String = "$code\t$word"

    private fun codeOf(key: String): String = key.substringBefore('\t')

    private fun wordOf(key: String): String = key.substringAfter('\t')

    /** 读水位：首行有 [header] 表示已由 SetEntry 重种过，其余行是 `码<TAB>词<TAB>次数`。 */
    private fun readStamp(file: File, header: String = STAMP_HEADER): Stamp {
        if (!file.isFile) return Stamp(seeded = false, counts = emptyMap())
        val result = HashMap<String, Int>()
        var seeded = false
        runCatching {
            var first = true
            file.forEachLine { line ->
                if (first) {
                    first = false
                    if (line == header) {
                        seeded = true
                        return@forEachLine
                    }
                }
                if (line.startsWith("#")) return@forEachLine
                val at = line.lastIndexOf('\t')
                if (at <= 0) return@forEachLine
                val count = line.substring(at + 1).toIntOrNull() ?: return@forEachLine
                result[line.substring(0, at)] = count
            }
        }.onFailure { Log.w(TAG, "读用户词水位失败：$file", it) }
        return Stamp(seeded = seeded, counts = result)
    }

    private fun writeStamp(
        file: File,
        counts: Map<String, Int>,
        seeded: Boolean,
        header: String = STAMP_HEADER,
    ) {
        val text = buildString {
            if (seeded) append(header).append('\n')
            for (key in counts.keys.sorted()) {
                append(key).append('\t').append(counts.getValue(key)).append('\n')
            }
        }
        RimePhraseTable.writeText(file, text)
    }
}
