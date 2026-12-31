// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.content.Context
import dev.yunluo.zheguang.core.UserDictSync
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 学习词在 rime 侧的镜像：清空时删掉用户词典，重建时连水位一起删掉再整份重推。
 */
internal object RimeLearnedReset : UserDictSync.LearnedReset, UserDictSync.LearnedRebuild {

    /** 脚本翻译器按词库名存的那份选词学习库。 */
    private const val LEARNED_DB = "zheguang_pinyin_26.userdb"

    /** 手动词与学习词的镜像文件名前缀：`user_words*.userdb` 与它的水位 `.tsv`。 */
    private const val USER_WORDS_PREFIX = "user_words"

    @Volatile
    private var context: Context? = null

    @Volatile
    private var service: WeakReference<ZheGuangImeService>? = null

    private val running = AtomicBoolean(false)

    /** 装上实现；入口 Activity 与输入法服务各装一次，装同一个对象没副作用。 */
    fun install(context: Context) {
        this.context = context.applicationContext
        UserDictSync.installLearnedReset(this)
        UserDictSync.installLearnedRebuild(this)
    }

    fun attach(service: ZheGuangImeService) {
        this.service = WeakReference(service)
    }

    fun detach(service: ZheGuangImeService) {
        if (this.service?.get() === service) this.service = null
    }

    override fun clearLearnedUserDb() {
        val context = context ?: return
        if (!running.compareAndSet(false, true)) return
        Thread({
            try {
                // 只删 rime 自己的学习库，用户词（手动词与学习词）那份 user_words_*.userdb 要留着
                File(File(context.filesDir, "rime/user"), LEARNED_DB).deleteRecursively()
                // 自学习的英文单词表一并清空
                File(context.filesDir, "english_learned.tsv").delete()
                val liveService = service?.get()
                if (liveService != null) {
                    liveService.clearEnglishLearnedInMemory()
                    // 服务存活时由服务先停延迟写盘任务、清内存与会话上下文，并在 pairFlushMutex 内原子删盘，杜绝写盘复活竞态
                    liveService.clearLearnedMemoryAndFiles()
                    liveService.reloadRimeSessions()
                } else {
                    File(context.filesDir, "word_pairs/stroke_history.tsv").delete()
                    File(context.filesDir, "word_pairs/shape_learned.tsv").delete()
                    File(context.filesDir, "word_pairs/zh.tsv").delete()
                    File(context.filesDir, "prediction_feedback/zh.tsv").delete()
                    File(context.filesDir, "app_words/zh.tsv").delete()
                }
            } finally {
                running.set(false)
            }
        }, "zheguang-learned-reset").start()
    }

    override fun rebuildLearnedUserDb() {
        val context = context ?: return
        if (!running.compareAndSet(false, true)) return
        Thread({
            try {
                // 用户词镜像连水位一起删：重推时才会整份写回，不会按旧水位只补差异
                val userDir = File(context.filesDir, "rime/user")
                userDir.listFiles { file -> file.name.startsWith(USER_WORDS_PREFIX) }
                    ?.forEach { it.deleteRecursively() }
                File(userDir, LEARNED_DB).deleteRecursively()
                service?.get()?.rebuildRimeUserWords()
            } finally {
                running.set(false)
            }
        }, "zheguang-learned-rebuild").start()
    }
}
