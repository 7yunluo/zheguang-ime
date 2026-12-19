// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AtomicFile
import android.util.Log
import dev.yunluo.zheguang.core.ClipboardSync
import dev.yunluo.zheguang.core.SyncClipboardEntry
import dev.yunluo.zheguang.core.SyncClipboardState
import dev.yunluo.zheguang.core.SyncClipboardTombstone
import dev.yunluo.zheguang.settings.ZgSettings
import dev.yunluo.zheguang.settings.sync.ClipboardLiveMode
import dev.yunluo.zheguang.settings.sync.ClipboardPullResult
import dev.yunluo.zheguang.settings.sync.SyncLaunch
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject

/** 一条剪贴板记录。 */
data class ClipEntry(
    val key: String,
    val text: String?,
    val uri: Uri?,
    val mime: String,
    val time: Long,
    val fromCloud: Boolean = false,
    val device: String = "",
    val deviceId: String = "",
) {
    val isImage: Boolean get() = uri != null && mime.startsWith("image/")
    val isText: Boolean get() = text != null
    internal val syncHash by lazy { text?.let(ClipboardSync::keyHash) }
}

/** 监听系统剪贴板并保存最近记录，文字记录落盘保存，开启剪贴板同步后跨设备收发。 */
class ClipboardRepository(context: Context, private val scope: CoroutineScope) {

    private val appContext = context.applicationContext
    private val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private val handledPrefs = context.getSharedPreferences(HANDLED_PREFS, Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val entries = ArrayList<ClipEntry>()

    /** 删掉过的记录：key → 删除时刻，用来挡住同一次复制的回填。 */
    private val deletedAt = HashMap<String, Long>()
    private val syncDeleted = LinkedHashMap<String, Long>()
    private val historyFile = AtomicFile(File(File(context.filesDir, HISTORY_DIR), HISTORY_FILE))
    private val syncStateFile = AtomicFile(File(File(context.filesDir, HISTORY_DIR), SYNC_STATE_FILE))
    private val fileLock = Any()
    private var version = 0L
    private var writtenVersion = 0L
    private var syncStateVersion = 0L
    private var writtenSyncStateVersion = 0L

    private var syncTargetKey = ""
    private var syncEtag: String? = null
    private var lastRemoteState: SyncClipboardState? = null
    private var clearedBefore = 0L
    private var pendingPush = false
    private var syncMutationVersion = 0L
    private var lastObservedStamp = -1L
    private var lastObservedKeys: List<String> = emptyList()

    private val pushLock = Any()
    private var pushJob: Job? = null
    private val liveLock = Any()
    private var liveJob: Job? = null
    @Volatile
    private var liveActive = false
    @Volatile
    private var waitingCloudPoll = false
    private val pulling = AtomicBoolean(false)
    @Volatile
    private var lastPullElapsed = 0L

    private val listener = ClipboardManager.OnPrimaryClipChangedListener {
        capture()
    }

    var onChange: (() -> Unit)? = null
    private val changeListeners = CopyOnWriteArrayList<() -> Unit>()

    fun addChangeListener(listener: () -> Unit) {
        if (listener !in changeListeners) changeListeners += listener
    }

    fun removeChangeListener(listener: () -> Unit) {
        changeListeners.remove(listener)
    }

    /**
     * 剪贴板出现新文本时的回调，带复制时间，在主线程调用。
     *
     * 与面板刷新用的 [onChange] 分开存，面板拿走 onChange 也不影响工具栏的粘贴提示。
     */
    var onNewText: ((String, Long) -> Unit)? = null

    /**
     * 从其他设备拉到新的云端剪贴板文本时的回调，带远端复制时间，在主线程调用。
     */
    var onNewCloudText: ((String, Long) -> Unit)? = null

    /**
     * 剪贴板里出现敏感文本（带 `EXTRA_IS_SENSITIVE` 的复制，验证码这类）时的回调，在主线程调用。
     *
     * 这类内容只供一次性快速粘贴提示，不入历史、不落盘、不上云。
     */
    var onSensitiveText: ((String, Long) -> Unit)? = null

    /** 界面只读已发布的快照，输入时不会等后台合并或反复复制整份列表。 */
    @Volatile
    var items: List<ClipEntry> = emptyList()
        private set

    private fun publishHistoryLocked() {
        items = java.util.Collections.unmodifiableList(ArrayList(entries))
    }

    // 建立输入服务时先还原历史。采集和同步都等同一份结果，避免旧文件覆盖新复制。
    private val initialLoad = scope.launch(start = CoroutineStart.LAZY) {
        synchronized(entries) {
            entries.addAll(loadHistory())
            loadSyncState()
            trimToLimit()
            publishHistoryLocked()
        }
        if (items.isNotEmpty()) notifyChanged()
    }

    /** 开始监听剪贴板变化。 */
    fun start() {
        initialLoad.start()
        clipboard.addPrimaryClipChangedListener(listener)
    }

    fun stop() {
        clipboard.removePrimaryClipChangedListener(listener)
    }

    /** 这次复制（文本 + 复制时间）是否已经提示、粘贴或收起过。 */
    fun isHandled(text: String, stamp: Long): Boolean {
        val handledStamp = handledPrefs.getLong(KEY_STAMP, 0L)
        if (stamp > 0L && handledStamp > 0L) return stamp <= handledStamp
        return handledPrefs.getString(KEY_TEXT, null) == text
    }

    /** 记下这次复制已处理，输入法重启后也不再提示。 */
    fun markHandled(text: String, stamp: Long) {
        handledPrefs.edit()
            .putString(KEY_TEXT, text)
            .putLong(KEY_STAMP, maxOf(stamp, handledPrefs.getLong(KEY_STAMP, 0L)))
            .apply()
    }

    /** 这条云端同步来的剪贴板是否已经提示、粘贴或收起过。 */
    fun isCloudHandled(text: String, stamp: Long): Boolean {
        val token = cloudToken(text, stamp)
        val saved = handledPrefs.getString(KEY_CLOUD_ITEMS, "").orEmpty()
        if (saved.isEmpty()) return false
        return token in saved.lineSequence()
    }

    /** 记下这条云端记录已处理，避免重复弹窗（不受设备间时钟误差影响）。 */
    fun markCloudHandled(text: String, stamp: Long) {
        val token = cloudToken(text, stamp)
        val existing = handledPrefs.getString(KEY_CLOUD_ITEMS, "").orEmpty()
            .lineSequence()
            .filter { it.isNotBlank() && it != token }
            .take(CLOUD_HANDLED_KEEP - 1)
            .toList()
        val updated = (listOf(token) + existing).joinToString("\n")
        handledPrefs.edit()
            .putString(KEY_CLOUD_ITEMS, updated)
            .apply()
    }

    private fun cloudToken(text: String, stamp: Long): String =
        "${ClipboardSync.keyHash(text)}:$stamp"

    /** 当前剪贴板的复制时间，读不到时为 0。 */
    fun currentStamp(): Long =
        runCatching { clipboard.primaryClipDescription?.timestamp }.getOrNull() ?: 0L

    /** 当前系统剪贴板里第一条的文本，读不到时为 null。 */
    fun currentText(): String? = runCatching {
        clipboard.primaryClip?.getItemAt(0)?.text?.toString()
    }.getOrNull()

    /** 在后台读取当前剪贴板并更新最近记录。 */
    fun capture() {
        scope.launch {
            initialLoad.join()
            readClipboard()
        }
    }

    /**
     * 键盘打开期间维持低流量实时同步：
     * - 云端同步：长轮询（无更新 204 零正文流量，有更新立刻唤醒）；
     * - 局域网 / Wi-Fi WebDAV：1.5 秒条件 GET（304 零正文流量）；
     * - 蜂窝移动网络下的公网 WebDAV：只在刚打开键盘时拉一次，挂起等 Wi-Fi 恢复，不走蜂窝轮询。
     */
    fun startLiveSync() {
        liveActive = true
        launchLiveLoop(skipInitialPull = false)
    }

    private fun launchLiveLoop(skipInitialPull: Boolean) {
        if (!liveActive) return
        synchronized(liveLock) {
            if (!liveActive || liveJob?.isActive == true) return
            liveJob = scope.launch {
                initialLoad.join()
                if (SyncLaunch.clipboardLiveMode(appContext) != ClipboardLiveMode.NONE) {
                    runLiveSyncLoop(skipInitialPull)
                }
            }
        }
    }

    /** 键盘收起或服务销毁时立刻停掉实时连接，不耗电也不耗后台流量。 */
    fun stopLiveSync() {
        liveActive = false
        synchronized(liveLock) {
            liveJob?.cancel()
            liveJob = null
        }
    }

    /**
     * 打开键盘或点开剪贴板面板时，从云端/WebDAV 拉取最近记录并合并。
     *
     * @param force 为 true 时跳过节流（点开剪贴板面板时用）
     */
    fun syncFromCloud(force: Boolean = false) {
        val nowElapsed = SystemClock.elapsedRealtime()
        if (!force && lastPullElapsed > 0L && nowElapsed - lastPullElapsed < PULL_MIN_INTERVAL_MS) {
            return
        }
        scope.launch {
            initialLoad.join()
            if (!SyncLaunch.isClipboardSyncEnabled(appContext)) return@launch
            if (!pulling.compareAndSet(false, true)) return@launch
            try {
                pullFromCloudInternal()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "pull clipboard failed", e)
            } finally {
                lastPullElapsed = SystemClock.elapsedRealtime()
                pulling.set(false)
            }
        }
    }

    /** 清空本应用保存的剪贴板历史（本地清空，不删除其他设备云端历史）。 */
    fun clearHistory() {
        val now = System.currentTimeMillis()
        val currentClip = runCatching { clipboard.primaryClip }.getOrNull()
        val currentClipStamp = runCatching { currentClip?.description?.timestamp }.getOrDefault(0L) ?: 0L
        val currentKeys = buildList {
            if (currentClip != null) {
                for (index in 0 until currentClip.itemCount) {
                    val item = currentClip.getItemAt(index)
                    val text = runCatching { item.text?.toString() ?: item.htmlText }.getOrNull()
                    val uri = runCatching { item.uri }.getOrNull()
                    val key = text ?: uri?.toString()
                    if (!key.isNullOrEmpty()) add(key)
                }
            }
        }
        scope.launch {
            initialLoad.join()
            synchronized(entries) {
                val latestEntryTime = entries.maxOfOrNull { it.time } ?: 0L
                clearedBefore = maxOf(clearedBefore, maxOf(now, latestEntryTime))
                entries.clear()
                publishHistoryLocked()
                deletedAt.clear()
                // 记住当前系统剪贴板里的条目，后续开关键盘的兜底 capture() 不把同一次复制读回来；用户再次复制时照常入库
                for (key in currentKeys) {
                    if (deletedAt.size >= DELETED_KEEP) break
                    deletedAt[key] = maxOf(now, currentClipStamp)
                }
                lastObservedStamp = currentClipStamp
                lastObservedKeys = currentKeys
            }
            persist()
            persistSyncState()
            notifyChanged()
        }
    }

    /** 删掉一条记录；删的就是当前剪贴板内容时，同一次复制不再读回来，云端记录也会带上删除墓碑。 */
    fun deleteEntry(entry: ClipEntry) {
        val now = System.currentTimeMillis()
        scope.launch {
            initialLoad.join()
            var pushedChange = false
            synchronized(entries) {
                entries.removeAll { it.key == entry.key }
                publishHistoryLocked()
                // 按删除时刻判断，之后用户再复制同一段文字照常入库
                if (deletedAt.size >= DELETED_KEEP) deletedAt.clear()
                deletedAt[entry.key] = now
                entry.text?.let { text ->
                    if (text.isNotEmpty() && text.length <= MAX_PERSIST_CHARS) {
                        val hash = ClipboardSync.keyHash(text)
                        val markAt = maxOf(now, entry.time)
                        val prev = syncDeleted[hash]
                        if (prev == null || markAt > prev) syncDeleted[hash] = markAt
                        pruneSyncDeletedLocked(now)
                        pendingPush = true
                        syncMutationVersion++
                        pushedChange = true
                    }
                }
            }
            persist()
            if (pushedChange) persistSyncState()
            notifyChanged()
            if (pushedChange) schedulePush(immediate = false)
        }
    }

    /** 读剪贴板，只在后台线程执行。 */
    private fun readClipboard() {
        val clip = runCatching { clipboard.primaryClip }.getOrNull() ?: return
        if (clip.itemCount == 0) return
        // 敏感内容（验证码这类）不入库、不上云，只报一次性快速粘贴提示
        val sensitive = runCatching {
            clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true
        }.getOrDefault(false)
        if (sensitive) {
            promptSensitive(clip)
            return
        }
        val stamp = runCatching { clip.description.timestamp }.getOrDefault(0L)
        val parsedItems = ArrayList<ClipItemData>(clip.itemCount)
        for (index in 0 until clip.itemCount) {
            val item = clip.getItemAt(index)
            val text = runCatching { item.text?.toString() ?: item.htmlText }.getOrNull()
            val uri = runCatching { item.uri }.getOrNull()
            if (text.isNullOrEmpty() && uri == null) continue
            val mime = clip.description.getMimeType(index).takeIf { it.isNotEmpty() }
                ?: if (uri != null) "image/*" else "text/plain"
            val key = text ?: uri.toString()
            parsedItems.add(ClipItemData(key, text, uri, mime))
        }
        if (parsedItems.isEmpty()) return
        val currentKeys = parsedItems.map { it.key }
        val myDevice = SyncLaunch.syncDeviceId(appContext)
        val now = System.currentTimeMillis()
        var changed = false
        var textChanged = false
        var pushText = false
        var newest: String? = null
        synchronized(entries) {
            // 系统剪贴板与上次观测一致：不重复入库、不刷新时间戳、不重推云端，只把提示交给上层判重
            if (stamp == lastObservedStamp && currentKeys == lastObservedKeys) {
                val text = parsedItems.firstNotNullOfOrNull { item ->
                    val removedAt = deletedAt[item.key]
                    item.text?.takeIf { removedAt == null || stamp > removedAt }
                }
                if (text != null) mainHandler.post { onNewText?.invoke(text, stamp) }
                return
            }
            lastObservedStamp = stamp
            lastObservedKeys = currentKeys
            for (item in parsedItems) {
                // 删掉的记录不在同一次复制里再读回来
                val removedAt = deletedAt[item.key]
                if (removedAt != null && (stamp <= 0L || stamp <= removedAt)) continue
                val existing = entries.indexOfFirst { it.key == item.key }
                if (existing >= 0) {
                    val prev = entries[existing]
                    // 进程重启后首次兜底读取：本地已有相同记录且系统剪贴板时间戳不比它新（或读不到时间戳且已位于队首）时，视为同一次复制
                    if (!prev.fromCloud && (
                            (stamp > 0L && stamp <= prev.time) ||
                                (stamp <= 0L && existing == 0)
                            )
                    ) {
                        if (newest == null && item.text != null && !isHandled(item.text, stamp)) {
                            newest = item.text
                        }
                        continue
                    }
                    entries.removeAt(existing)
                }
                entries.add(
                    0,
                    ClipEntry(
                        key = item.key,
                        text = item.text,
                        uri = item.uri,
                        mime = item.mime,
                        time = if (stamp > 0L) stamp else now,
                        fromCloud = false,
                        device = myDevice,
                    ),
                )
                if (item.text != null) {
                    if (newest == null) newest = item.text
                    if (item.text.length <= MAX_PERSIST_CHARS) textChanged = true
                }
                changed = true
            }
            if (textChanged && SyncLaunch.isClipboardSyncEnabled(appContext)) {
                pendingPush = true
                syncMutationVersion++
                pushText = true
            }
            val previousSize = entries.size
            trimToLimit()
            if (entries.size != previousSize) changed = true
            if (changed) publishHistoryLocked()
        }
        if (!changed) {
            newest?.let { text -> mainHandler.post { onNewText?.invoke(text, stamp) } }
            return
        }
        persist()
        if (pushText) {
            persistSyncState()
            schedulePush(immediate = false)
        }
        newest?.let { text -> mainHandler.post { onNewText?.invoke(text, stamp) } }
        notifyChanged()
    }

    /**
     * 敏感内容只报一次性快速粘贴提示：不写历史、不写 prefs、不上云。
     *
     * 同一次复制要不要再提示由上层按 `stamp` 判（它只在真的摆上候选栏时才记），
     * 这里每次都照报，键盘没开的那一次才不会白丢。
     */
    private fun promptSensitive(clip: ClipData) {
        val stamp = runCatching { clip.description.timestamp }.getOrDefault(0L)
        val text = runCatching { clip.getItemAt(0).text?.toString() }.getOrNull()
        if (text.isNullOrBlank()) {
            ZgTrace.on("clipboard") { "敏感剪贴板没有文本，跳过" }
            return
        }
        ZgTrace.on("clipboard") { "读到敏感剪贴板 '${text.take(4)}…' 共 ${text.length} 字" }
        mainHandler.post { onSensitiveText?.invoke(text, stamp) }
    }

    private data class ClipItemData(
        val key: String,
        val text: String?,
        val uri: Uri?,
        val mime: String,
    )

    private suspend fun runLiveSyncLoop(skipInitialPull: Boolean = false) {
        var backoffMs = LIVE_ERROR_MIN_MS
        // 刚打开键盘时先尽快检查一次，拿不到再进等待
        if (!skipInitialPull &&
            (SystemClock.elapsedRealtime() - lastPullElapsed >= PULL_MIN_INTERVAL_MS || lastPullElapsed == 0L)
        ) {
            if (pulling.compareAndSet(false, true)) {
                try {
                    pullFromCloudInternal()
                    lastPullElapsed = SystemClock.elapsedRealtime()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "initial live pull failed", e)
                } finally {
                    pulling.set(false)
                }
            }
        }
        while (kotlinx.coroutines.currentCoroutineContext().isActive && liveActive) {
            val mode = SyncLaunch.clipboardLiveMode(appContext)
            when (mode) {
                ClipboardLiveMode.NONE -> return
                ClipboardLiveMode.CLOUD_LONG_POLL -> {
                    val knownEtag = currentKnownEtag()
                    try {
                        waitingCloudPoll = true
                        val waited = SyncLaunch.waitClipboard(appContext, knownEtag, CLOUD_WAIT_TIMEOUT_SEC)
                        waitingCloudPoll = false
                        backoffMs = LIVE_ERROR_MIN_MS
                        if (waited != null) {
                            applyPullResult(waited)
                            lastPullElapsed = SystemClock.elapsedRealtime()
                        }
                        delay(100L)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "cloud long poll failed", e)
                        delay(backoffMs)
                        backoffMs = (backoffMs * 2).coerceAtMost(LIVE_ERROR_MAX_MS)
                    } finally {
                        waitingCloudPoll = false
                    }
                }
                ClipboardLiveMode.WEBDAV_LOCAL -> {
                    delay(WEBDAV_LOCAL_POLL_MS)
                    if (pulling.compareAndSet(false, true)) {
                        try {
                            pullFromCloudInternal()
                            lastPullElapsed = SystemClock.elapsedRealtime()
                            backoffMs = LIVE_ERROR_MIN_MS
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "webdav live poll failed", e)
                            delay(backoffMs)
                            backoffMs = (backoffMs * 2).coerceAtMost(LIVE_ERROR_MAX_MS)
                        } finally {
                            pulling.set(false)
                        }
                    }
                }
                ClipboardLiveMode.WEBDAV_REMOTE -> {
                    // 公网 WebDAV 只在 Wi-Fi 等不计费网络下持续轮询，蜂窝网零轮询等系统切回 Wi-Fi
                    if (!isUnmeteredNetwork()) {
                        awaitUnmeteredNetwork()
                        continue
                    }
                    delay(WEBDAV_REMOTE_WIFI_POLL_MS)
                    if (pulling.compareAndSet(false, true)) {
                        try {
                            pullFromCloudInternal()
                            lastPullElapsed = SystemClock.elapsedRealtime()
                            backoffMs = LIVE_ERROR_MIN_MS
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "webdav wifi poll failed", e)
                            delay(backoffMs)
                            backoffMs = (backoffMs * 2).coerceAtMost(LIVE_ERROR_MAX_MS)
                        } finally {
                            pulling.set(false)
                        }
                    }
                }
            }
        }
    }

    private fun isUnmeteredNetwork(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private suspend fun awaitUnmeteredNetwork() {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm == null) {
            delay(LIVE_ERROR_MAX_MS)
            return
        }
        if (isUnmeteredNetwork()) return
        var callback: ConnectivityManager.NetworkCallback? = null
        try {
            suspendCancellableCoroutine { cont ->
                val request = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                    .build()
                val cb = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        if (cont.isActive) cont.resume(Unit)
                    }

                    override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                        if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) && cont.isActive) {
                            cont.resume(Unit)
                        }
                    }
                }
                callback = cb
                val registered = runCatching {
                    cm.registerNetworkCallback(request, cb)
                    true
                }.getOrDefault(false)
                if (!registered && cont.isActive) {
                    cont.resume(Unit)
                }
            }
        } finally {
            callback?.let { cb -> runCatching { cm.unregisterNetworkCallback(cb) } }
        }
    }

    private fun currentKnownEtag(): String? {
        val currentTarget = SyncLaunch.clipboardTargetKey(appContext)
        return synchronized(entries) {
            if (syncTargetKey != currentTarget) {
                syncEtag = null
                lastRemoteState = null
                syncTargetKey = currentTarget
            }
            syncEtag
        }
    }

    private suspend fun pullFromCloudInternal() {
        val knownEtag = currentKnownEtag()
        val pulled = SyncLaunch.pullClipboard(appContext, knownEtag) ?: return
        applyPullResult(pulled)
    }

    private fun applyPullResult(pulled: ClipboardPullResult) {
        val myDevice = SyncLaunch.syncDeviceId(appContext)
        var historyChanged = false
        var syncStateChanged = false
        var flushPush = false
        var newestCloud: Pair<String, Long>? = null

        synchronized(entries) {
            if (syncTargetKey != pulled.targetKey) {
                syncTargetKey = pulled.targetKey
                lastRemoteState = null
                syncStateChanged = true
            }
            if (pulled.etag != syncEtag) {
                syncEtag = pulled.etag
                syncStateChanged = true
            }
            val remote = pulled.remote
            if (!pulled.notModified && remote != null) {
                lastRemoteState = remote
                for (tombstone in remote.deleted) {
                    val prev = syncDeleted[tombstone.keyHash]
                    if (prev == null || tombstone.deletedAt > prev) {
                        syncDeleted[tombstone.keyHash] = tombstone.deletedAt
                        syncStateChanged = true
                    }
                }
                pruneSyncDeletedLocked(System.currentTimeMillis())

                // 删掉已被其他设备删除的云端条目
                if (syncDeleted.isNotEmpty()) {
                    historyChanged = entries.removeAll { entry ->
                        entry.fromCloud && entry.text != null &&
                            entry.time <= (syncDeleted[entry.syncHash] ?: 0L)
                    }
                }

                // 每次只接收其他设备最新的一条，避免一次拉入大量历史记录
                val item = remote.entries
                    .asSequence()
                    .filter { it.device.isNotBlank() && it.device != myDevice }
                    .maxByOrNull { it.time }
                if (item != null &&
                    item.text.isNotEmpty() &&
                    item.text.length <= MAX_PERSIST_CHARS &&
                    item.time > clearedBefore
                ) {
                    val hash = ClipboardSync.keyHash(item.text)
                    val deletedMark = syncDeleted[hash]
                    if (deletedMark == null || item.time > deletedMark) {
                        val displayDevice = item.displayDevice
                        val existing = entries.indexOfFirst { it.key == item.text }
                        if (existing >= 0) {
                            val current = entries[existing]
                            if (current.fromCloud || item.time > current.time) {
                                if (item.time > current.time) {
                                    entries[existing] = ClipEntry(
                                        key = item.text,
                                        text = item.text,
                                        uri = null,
                                        mime = item.mime,
                                        time = item.time,
                                        fromCloud = true,
                                        device = displayDevice,
                                        deviceId = item.device,
                                    )
                                    historyChanged = true
                                }
                            }
                        } else {
                            entries.add(
                                ClipEntry(
                                    key = item.text,
                                    text = item.text,
                                    uri = null,
                                    mime = item.mime,
                                    time = item.time,
                                    fromCloud = true,
                                    device = displayDevice,
                                    deviceId = item.device,
                                ),
                            )
                            historyChanged = true
                        }
                        if (displayDevice.isNotBlank()) {
                            ZgSettings.setSyncClipboardLastDevice(appContext, displayDevice)
                            ZgSettings.setSyncClipboardLastAt(appContext, item.time)
                        }
                        // 只对本次远端最新一条且尚未提示过的记录触发云端建议，不翻本地历史旧账
                        if (!isCloudHandled(item.text, item.time)) {
                            val currentTop = entries.maxByOrNull { it.time }
                            if (currentTop == null || item.time >= currentTop.time) {
                                newestCloud = item.text to item.time
                            }
                        }
                    }
                }
                if (historyChanged) {
                    entries.sortByDescending { it.time }
                    trimToLimit()
                    publishHistoryLocked()
                }
            }
            flushPush = pendingPush
        }

        if (historyChanged) {
            persist()
            notifyChanged()
        }
        if (syncStateChanged) {
            persistSyncState()
        }
        newestCloud?.let { (text, stamp) ->
            mainHandler.post { onNewCloudText?.invoke(text, stamp) }
        }
        if (flushPush) {
            schedulePush(immediate = true)
        }
    }

    private fun schedulePush(immediate: Boolean) {
        synchronized(pushLock) {
            pushJob?.cancel()
            pushJob = scope.launch {
                initialLoad.join()
                if (!SyncLaunch.isClipboardSyncEnabled(appContext)) return@launch
                if (!immediate) delay(PUSH_DEBOUNCE_MS)
                try {
                    pushNowInternal()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "push clipboard failed", e)
                }
            }
        }
    }

    private suspend fun pushNowInternal() {
        val localEntries: List<SyncClipboardEntry>
        val localDeleted: List<SyncClipboardTombstone>
        val cachedRemote: SyncClipboardState?
        val startMutation: Long
        val myDevice = SyncLaunch.syncDeviceId(appContext)
        val myDeviceName = SyncLaunch.syncDeviceName(appContext)
        val currentTarget = SyncLaunch.clipboardTargetKey(appContext)
        synchronized(entries) {
            if (syncTargetKey != currentTarget) {
                syncTargetKey = currentTarget
                syncEtag = null
                lastRemoteState = null
            }
            localEntries = entries
                .asSequence()
                .filter { it.text != null && it.text.length <= MAX_PERSIST_CHARS && it.time > 0L }
                .take(ClipboardSync.MAX_ENTRIES)
                .map { entry ->
                    SyncClipboardEntry(
                        text = entry.text!!,
                        mime = entry.mime,
                        time = entry.time,
                        device = if (entry.fromCloud) entry.deviceId.ifBlank { entry.device.ifBlank { myDevice } } else myDevice,
                        deviceName = if (entry.fromCloud) entry.device else myDeviceName,
                    )
                }
                .toList()
            localDeleted = syncDeleted.entries.map { SyncClipboardTombstone(it.key, it.value) }
            cachedRemote = lastRemoteState
            startMutation = syncMutationVersion
        }
        // 本机要传云端前先断开正在挂起的长轮询，免得服务端把自己刚传上去的密文又推回来
        val pausedLive = liveActive && waitingCloudPoll
        if (pausedLive) {
            synchronized(liveLock) {
                if (waitingCloudPoll) {
                    liveJob?.cancel()
                    liveJob = null
                }
            }
        }
        try {
            val pushed = SyncLaunch.pushClipboard(appContext, localEntries, localDeleted, cachedRemote) ?: return
            synchronized(entries) {
                syncTargetKey = pushed.targetKey
                syncEtag = pushed.etag
                lastRemoteState = pushed.state
                if (syncMutationVersion == startMutation) {
                    pendingPush = false
                }
            }
            persistSyncState()
        } finally {
            if (pausedLive && liveActive) {
                launchLiveLoop(skipInitialPull = true)
            }
        }
    }

    private fun pruneSyncDeletedLocked(now: Long) {
        val minKeep = now - ClipboardSync.TOMBSTONE_TTL_MS
        val valid = syncDeleted.entries
            .asSequence()
            .filter { it.value >= minKeep }
            .sortedByDescending { it.value }
            .take(ClipboardSync.MAX_TOMBSTONES)
            .toList()
        syncDeleted.clear()
        for (item in valid) {
            syncDeleted[item.key] = item.value
        }
    }

    /** 按设置里的条数上限裁掉最旧的记录，调用方持有 [entries] 的锁或还在构造中。 */
    private fun trimToLimit() {
        val limit = ZgSettings.clipboardHistoryLimit(appContext)
        while (entries.size > limit) entries.removeAt(entries.size - 1)
    }

    /** 把当前文字记录排进后台写盘；图片的授权只在当次有效，不落盘。 */
    private fun persist() {
        val snapshot: List<ClipEntry>
        val stamp: Long
        synchronized(entries) {
            snapshot = entries.filter { it.text != null && it.text.length <= MAX_PERSIST_CHARS }
            stamp = ++version
        }
        scope.launch {
            synchronized(fileLock) {
                // 后到的快照已经写过了，就不再用旧的覆盖
                if (stamp < writtenVersion) return@launch
                writtenVersion = stamp
                writeHistory(snapshot)
            }
        }
    }

    private fun persistSyncState() {
        val target: String
        val etag: String?
        val cleared: Long
        val pending: Boolean
        val deletedList: List<SyncClipboardTombstone>
        val stamp: Long
        synchronized(entries) {
            target = syncTargetKey
            etag = syncEtag
            cleared = clearedBefore
            pending = pendingPush
            deletedList = syncDeleted.entries.map { SyncClipboardTombstone(it.key, it.value) }
            stamp = ++syncStateVersion
        }
        scope.launch {
            synchronized(fileLock) {
                if (stamp < writtenSyncStateVersion) return@launch
                writtenSyncStateVersion = stamp
                writeSyncState(target, etag, cleared, pending, deletedList)
            }
        }
    }

    private fun writeHistory(list: List<ClipEntry>) {
        val array = JSONArray()
        list.forEach { entry ->
            array.put(
                JSONObject()
                    .put("text", entry.text)
                    .put("mime", entry.mime)
                    .put("time", entry.time)
                    .put("fromCloud", entry.fromCloud)
                    .put("device", entry.device)
                    .put("deviceId", entry.deviceId),
            )
        }
        writeAtomicJson(historyFile, array.toString(), "write clipboard history failed")
    }

    private fun writeSyncState(
        targetKey: String,
        etag: String?,
        clearedBefore: Long,
        pendingPush: Boolean,
        deleted: List<SyncClipboardTombstone>,
    ) {
        val deletedArray = JSONArray()
        deleted.forEach { item ->
            deletedArray.put(
                JSONObject()
                    .put("hash", item.keyHash)
                    .put("at", item.deletedAt),
            )
        }
        val root = JSONObject()
            .put("targetKey", targetKey)
            .put("etag", etag.orEmpty())
            .put("clearedBefore", clearedBefore)
            .put("pendingPush", pendingPush)
            .put("deleted", deletedArray)
        writeAtomicJson(syncStateFile, root.toString(), "write clipboard sync state failed")
    }

    private fun writeAtomicJson(target: AtomicFile, text: String, errorLog: String) {
        target.baseFile.parentFile?.mkdirs()
        var out: java.io.FileOutputStream? = null
        try {
            out = target.startWrite()
            out.write(text.toByteArray(Charsets.UTF_8))
            target.finishWrite(out)
        } catch (error: Exception) {
            out?.let { target.failWrite(it) }
            Log.w(TAG, errorLog, error)
        }
    }

    /** 读出上次保存的文字记录，文件不存在或损坏时当作空。 */
    private fun loadHistory(): List<ClipEntry> {
        if (!historyFile.baseFile.exists()) return emptyList()
        return runCatching {
            val array = JSONArray(String(historyFile.readFully(), Charsets.UTF_8))
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val text = item.optString("text").takeIf { it.isNotEmpty() } ?: continue
                    add(
                        ClipEntry(
                            key = text,
                            text = text,
                            uri = null,
                            mime = item.optString("mime").ifEmpty { "text/plain" },
                            time = item.optLong("time"),
                            fromCloud = item.optBoolean("fromCloud", false),
                            device = item.optString("device", ""),
                            deviceId = item.optString("deviceId", ""),
                        ),
                    )
                }
            }
        }.onFailure { Log.w(TAG, "read clipboard history failed", it) }
            .getOrDefault(emptyList())
    }

    private fun loadSyncState() {
        if (!syncStateFile.baseFile.exists()) return
        runCatching {
            val root = JSONObject(String(syncStateFile.readFully(), Charsets.UTF_8))
            syncTargetKey = root.optString("targetKey", "")
            syncEtag = root.optString("etag", "").takeIf { it.isNotEmpty() }
            clearedBefore = root.optLong("clearedBefore", 0L)
            pendingPush = root.optBoolean("pendingPush", false)
            val array = root.optJSONArray("deleted") ?: return@runCatching
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val hash = item.optString("hash")
                val at = item.optLong("at")
                if (hash.isNotBlank() && at > 0L) {
                    syncDeleted[hash] = at
                }
            }
            pruneSyncDeletedLocked(System.currentTimeMillis())
        }.onFailure { Log.w(TAG, "read clipboard sync state failed", it) }
    }

    /** 回主线程通知界面刷新。 */
    private fun notifyChanged() {
        mainHandler.post {
            onChange?.invoke()
            for (cb in changeListeners) cb()
        }
    }

    private companion object {
        const val TAG = "ClipboardRepository"
        const val MAX_PERSIST_CHARS = ClipboardSync.MAX_TEXT_CHARS
        const val PUSH_DEBOUNCE_MS = 300L
        const val PULL_MIN_INTERVAL_MS = 2_000L
        const val CLOUD_WAIT_TIMEOUT_SEC = 30
        const val WEBDAV_LOCAL_POLL_MS = 1_500L
        const val WEBDAV_REMOTE_WIFI_POLL_MS = 4_000L
        const val LIVE_ERROR_MIN_MS = 2_000L
        const val LIVE_ERROR_MAX_MS = 30_000L
        const val CLOUD_HANDLED_KEEP = 128

        /** 记住多少条删掉的记录，再多就整批作废。 */
        const val DELETED_KEEP = 64
        const val HISTORY_DIR = "clipboard"
        const val HISTORY_FILE = "history.json"
        const val SYNC_STATE_FILE = "sync_state.json"
        const val HANDLED_PREFS = "zheguang_clipboard"
        const val KEY_TEXT = "handled_text"
        const val KEY_STAMP = "handled_stamp"
        const val KEY_CLOUD_ITEMS = "handled_cloud_items"
    }
}
