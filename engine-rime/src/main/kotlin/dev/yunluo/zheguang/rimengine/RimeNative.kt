// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.rimengine

/** librime JNI 接口。 */
internal object RimeNative {

    private var loadAttempted = false
    private var loaded = false

    /** 加载 libzheguang_rime.so，失败时返回 false。 */
    @Synchronized
    fun ensureLoaded(): Boolean {
        if (loadAttempted) return loaded
        loadAttempted = true
        loaded = try {
            System.loadLibrary("zheguang_rime")
            true
        } catch (_: Throwable) {
            false
        }
        return loaded
    }

    external fun nativeSetup(userDataDir: String, sharedDataDir: String): Boolean

    /** 释放 librime 服务与组件缓存（用于彻底卸载已 mmap 的大型语法模型，释放虚拟映射与磁盘块）。 */
    external fun nativeFinalize()

    /** 给大型只读 `.gram` 映射施加 MADV_RANDOM，抑制随机查表时的顺序预读放大。 */
    external fun nativeOptimizeGrammarMapping(): Int

    /**
     * 裁剪大型 `.gram` 的进程页表映射（MADV_DONTNEED），[evictCache] 为真时附加 MADV_PAGEOUT；
     * [minRssMb] 大于 0 时仅在当前 RSS 超过阈值才裁剪。返回估算释放的 KB。
     */
    external fun nativeTrimGrammarMemory(evictCache: Boolean, minRssMb: Int): Long

    external fun nativeDeploy(fullCheck: Boolean): Boolean

    external fun nativeCreateSession(): Long

    external fun nativeDestroySession(sessionId: Long)

    external fun nativeSelectSchema(sessionId: Long, schemaId: String): Boolean

    external fun nativeSchemaList(): Array<String>?

    external fun nativeProcessKey(sessionId: Long, keycode: Int, mask: Int): Boolean

    external fun nativeProcessKeys(sessionId: Long, keys: IntArray, mask: Int): Boolean

    /** 取候选；[limit] 为 0 取全量，正数取前 [limit] 条。 */
    external fun nativeGetContext(sessionId: Long, limit: Int): Array<String>?

    external fun nativeGetCommit(sessionId: Long): String?

    /** rime 会话里当前的输入串；取不到时返回 null。 */
    external fun nativeGetInput(sessionId: Long): String?

    external fun nativeSetOption(sessionId: Long, name: String, value: Boolean)

    external fun nativeSetProperty(sessionId: Long, name: String, value: String)

    external fun nativeSelectCandidate(sessionId: Long, index: Int): Boolean

    external fun nativeDeleteCandidate(sessionId: Long, index: Int): Boolean

    external fun nativeCommitComposition(sessionId: Long): Boolean

    external fun nativeClearComposition(sessionId: Long)

    /** 把文件页交给内核预读；返回请求读入的 KB，失败返回 -1。 */
    external fun nativePrefetchFile(path: String): Long

    /** 打开（没有就创建）指定名字的 userdb 用户词典；返回 1 可用、0 只读、-1 通道不可用、-2 参数错。 */
    external fun nativePrepareUserWords(dictName: String): Int

    /**
     * 批量写用户词典，[codes] 是与静态短语表同一份码型（紧凑码），[commits] 为正表示计数增量、为负表示删除标记。
     * 返回写入条数，-1 通道不可用，-2 参数错。
     */
    external fun nativeUpdateUserWords(
        dictName: String,
        codes: Array<String>,
        words: Array<String>,
        commits: IntArray,
    ): Int

    /**
     * 批量直接写入用户词典的次数与目标权重（不逐条推高 tick，避免大批量同步把旧词衰减归零）。
     * [commits] 为负表示删除标记；返回写入条数，-1 通道不可用，-2 参数错。
     */
    external fun nativeSeedUserWords(
        dictName: String,
        codes: Array<String>,
        words: Array<String>,
        commits: IntArray,
        dees: DoubleArray,
    ): Int

    /** 删一条用户词；返回 1 成功、0 失败、-1 通道不可用。 */
    external fun nativeDeleteUserWord(dictName: String, code: String, word: String): Int
}
