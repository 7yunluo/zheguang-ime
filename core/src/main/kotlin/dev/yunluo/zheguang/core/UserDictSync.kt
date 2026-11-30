// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/**
 * 词库改完之后通知正在跑的实现方。
 *
 * 词库（导入 / 下载的那几份）变了要重建 rime 的静态短语表，走 [request]；
 * 手动词与学习词走 rime 用户词典，改一条只写一条记录，走 [changed] 通知观察者就够。
 */
object UserDictSync {

    /** 重建方，`UserDictRepository` 写完词库就调 [request]。 */
    interface Handler {

        /** 词库有变化；实现方自己合并连着的多次请求。 */
        fun request()

        /** 词库有变化，重建完成后回调；旧实现不保证完成顺序，不执行回调。 */
        fun request(onDone: (() -> Unit)?) {
            request()
        }
    }

    /** 清空学过的词时，实现方把 rime 自己的用户词典也删掉。 */
    interface LearnedReset {

        /** 删掉 rime 的用户词典并让运行中的引擎重建会话。 */
        fun clearLearnedUserDb()
    }

    /** 重建 rime 侧的学习词镜像：删掉旧库，再让引擎把学习词整份重推一遍。 */
    interface LearnedRebuild {

        /** 清掉 rime 侧的学习词库并整份重推。 */
        fun rebuildLearnedUserDb()
    }

    @Volatile
    private var learnedReset: LearnedReset? = null

    @Volatile
    private var learnedRebuild: LearnedRebuild? = null

    /** 装上清空实现，`:app` 的入口装一次就够。 */
    fun installLearnedReset(value: LearnedReset) {
        learnedReset = value
    }

    /** 装上重建实现，`:app` 的入口装一次就够。 */
    fun installLearnedRebuild(value: LearnedRebuild) {
        learnedRebuild = value
    }

    /** 清空学过的词；没装实现时什么都不做。 */
    fun requestLearnedReset() {
        learnedReset?.clearLearnedUserDb()
    }

    /** 重建 rime 侧的学习词镜像；没装实现时什么都不做。 */
    fun requestLearnedRebuild() {
        learnedRebuild?.rebuildLearnedUserDb()
    }

    @Volatile
    private var handler: Handler? = null

    /** 装上实现，`:app` 的入口装一次就够。 */
    fun install(value: Handler) {
        handler = value
    }

    /** 词库文件有变化时通知正在运行的输入法服务。 */
    interface Observer {
        fun onChanged()
    }

    @Volatile
    private var observer: Observer? = null

    /** 装上变更观察者；传 null 表示服务已销毁。 */
    fun installObserver(value: Observer?) {
        observer = value
    }

    /** 重建进度：短语表正在生成时置 true，设置页据此显示「正在重建」。 */
    interface RebuildListener {
        fun onRebuildChanged(running: Boolean)
    }

    private val rebuildListeners = java.util.concurrent.CopyOnWriteArrayList<RebuildListener>()

    @Volatile
    private var rebuildRunning = false

    /** 现在有没有在重建短语表。 */
    val rebuilding: Boolean get() = rebuildRunning

    /** 订阅重建进度；订阅时立刻回调一次当前状态。 */
    fun watchRebuild(listener: RebuildListener) {
        rebuildListeners.add(listener)
        listener.onRebuildChanged(rebuildRunning)
    }

    /** 退订，页面销毁时调。 */
    fun unwatchRebuild(listener: RebuildListener) {
        rebuildListeners.remove(listener)
    }

    /** 重建开始与结束时各调一次；状态没变不重复通知。 */
    fun notifyRebuild(running: Boolean) {
        if (rebuildRunning == running) return
        rebuildRunning = running
        for (listener in rebuildListeners) {
            runCatching { listener.onRebuildChanged(running) }
        }
    }

    /** 词库有变化；没装实现时什么都不做。 */
    fun request(onDone: (() -> Unit)? = null) {
        val target = handler
        if (target != null) {
            target.request(onDone)
        }
        observer?.onChanged()
    }

    /** 手动词或学习词有变化：只通知观察者，静态短语表不用重建。 */
    fun changed() {
        observer?.onChanged()
    }
}
