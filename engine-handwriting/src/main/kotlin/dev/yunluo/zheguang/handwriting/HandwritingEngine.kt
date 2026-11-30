package dev.yunluo.zheguang.handwriting

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.DeadObjectException
import android.os.IBinder
import android.os.RemoteException
import android.os.SystemClock
import dev.yunluo.zheguang.core.HandwritingEngineMode
import dev.yunluo.zheguang.core.InkStroke
import dev.yunluo.zheguang.engine.HandwritingCandidate
import dev.yunluo.zheguang.engine.HandwritingRecognizer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 主进程侧的手写识别入口，支持在双模融合、PP-OCRv5 与 OchwPro 之间切换。
 *
 * 模型缺失、ABI 不支持、推理进程没起来或已死掉时一律当成「不可用」，
 * [recognize] 返回空表，绝不把异常抛给输入法。
 */
object HandwritingEngine : HandwritingRecognizer {

    /** ARM64 才有随包的 onnxruntime。 */
    private const val ARM64_ABI = "arm64-v8a"

    private const val CONNECT_TIMEOUT_MS = 2_000L
    private const val RECOGNIZE_TIMEOUT_MS = 4_000L
    private const val WARMUP_THROTTLE_MS = 5_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectLock = Any()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var remote: IHandwritingService? = null

    @Volatile
    private var connection: ServiceConnection? = null

    @Volatile
    private var connectLatch: CountDownLatch? = null

    @Volatile
    private var lastWarmupAtMs = 0L

    @Volatile
    private var lastWarmupMode: HandwritingEngineMode? = null

    @Volatile
    private var cachedHasAssets: Boolean? = null

    /** 仅预拉起 `:inference` 进程但不加载模型（几乎不占额外内存，消除首次冷启动拉进程延迟）。 */
    fun prebind(context: Context) {
        appContext = context.applicationContext
        if (!supportedAbi()) return
        if (remote?.asBinder()?.isBinderAlive == true) return
        scope.launch {
            connect(CONNECT_TIMEOUT_MS)
        }
    }

    /** 后台连上推理进程并按 [mode] 异步预热所需模型；同模式在节流窗口内不重复触发。 */
    fun warmup(
        context: Context,
        mode: HandwritingEngineMode = HandwritingEngineMode.DEFAULT,
    ) {
        appContext = context.applicationContext
        if (!supportedAbi()) return
        val now = SystemClock.elapsedRealtime()
        if (lastWarmupMode == mode && now - lastWarmupAtMs < WARMUP_THROTTLE_MS) return
        lastWarmupAtMs = now
        lastWarmupMode = mode
        scope.launch {
            val target = connect(CONNECT_TIMEOUT_MS) ?: return@launch
            runCatching { target.warmupMode(mode.code) }
        }
    }

    override fun isAvailable(): Boolean {
        val context = appContext ?: return false
        if (!supportedAbi()) return false
        // 不在调用线程跑同步 Binder 查询，避免推理进程忙时把输入法主线程拖卡
        return cachedHasAssets ?: (modelBytes(context) > 0L).also { cachedHasAssets = it }
    }

    override suspend fun recognize(strokes: List<InkStroke>, topK: Int): List<HandwritingCandidate> =
        recognize(strokes, topK, HandwritingEngineMode.DEFAULT)

    /** 按指定的 [mode] 识别一段笔迹。 */
    suspend fun recognize(
        strokes: List<InkStroke>,
        topK: Int = HandwritingRecognizer.DEFAULT_TOP_K,
        mode: HandwritingEngineMode = HandwritingEngineMode.DEFAULT,
    ): List<HandwritingCandidate> {
        if (!supportedAbi()) return emptyList()
        val flat = flatten(strokes)
        if (flat.counts.isEmpty()) return emptyList()
        return withContext(Dispatchers.IO) {
            val target = connect(CONNECT_TIMEOUT_MS) ?: return@withContext emptyList()
            val raw = withTimeoutOrNull(RECOGNIZE_TIMEOUT_MS) {
                withContext(Dispatchers.IO) {
                    callRecognize(target, flat, topK.coerceAtLeast(1), mode.code)
                }
            } ?: return@withContext emptyList()
            parse(raw)
        }
    }

    /** 把这一笔收成 [word] 的用户模板；推理进程不可用或模型没加载时返回 false。 */
    suspend fun learn(strokes: List<InkStroke>, word: String): Boolean {
        if (!supportedAbi() || word.isEmpty()) return false
        val flat = flatten(strokes)
        if (flat.counts.isEmpty()) return false
        return withContext(Dispatchers.IO) {
            val target = connect(CONNECT_TIMEOUT_MS) ?: return@withContext false
            if (!modelLoaded(target)) return@withContext false
            runCatching { target.learn(flat.xs, flat.ys, flat.counts, word) }.getOrDefault(false)
        }
    }

    /** 删掉某个字的用户模板；[word] 为空表示全清。 */
    suspend fun forget(word: String): Boolean {
        if (!supportedAbi()) return false
        return withContext(Dispatchers.IO) {
            val target = connect(CONNECT_TIMEOUT_MS) ?: return@withContext false
            if (!modelLoaded(target)) return@withContext false
            runCatching { target.forget(word) }.getOrDefault(false)
        }
    }

    /** 当前设备能不能装随包的 onnxruntime。 */
    fun supportedAbi(): Boolean = Build.SUPPORTED_ABIS.any { it == ARM64_ABI }

    /** 内置模型资产的总大小，给设置页显示用；读不到给 0。 */
    fun modelBytes(context: Context): Long {
        val app = context.applicationContext
        return HandwritingAssets.assetBytes(app, HandwritingAssets.MODEL_ASSET) +
            HandwritingAssets.assetBytes(app, HandwritingAssets.PPOCR_MODEL_ASSET)
    }

    /** 解绑并让推理进程释放模型。 */
    fun release() {
        remote?.let { target -> runCatching { target.unloadModel() } }
        dropConnection()
    }

    private fun callRecognize(
        target: IHandwritingService,
        flat: Flattened,
        topK: Int,
        mode: String,
    ): Array<String>? = try {
        target.recognize(flat.xs, flat.ys, flat.counts, topK, mode)
    } catch (e: DeadObjectException) {
        dropConnection()
        null
    } catch (e: RemoteException) {
        null
    } catch (e: Throwable) {
        null
    }

    /** 连上推理进程；连不上返回 null。 */
    internal fun connectService(context: Context, timeoutMs: Long = CONNECT_TIMEOUT_MS): IHandwritingService? {
        appContext = context.applicationContext
        return connect(timeoutMs)
    }

    internal fun dropServiceConnection() = dropConnection()

    private fun connect(timeoutMs: Long): IHandwritingService? {
        remote?.let { return it }
        val latch = synchronized(connectLock) {
            remote?.let { return it }
            connectLatch ?: startBind()
        } ?: return null
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) return null
        return remote
    }

    private fun startBind(): CountDownLatch? {
        val context = appContext ?: return null
        connection?.let { stale -> runCatching { context.unbindService(stale) } }
        connection = null
        val latch = CountDownLatch(1)
        connectLatch = latch
        val attached = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                remote = binder?.let { IHandwritingService.Stub.asInterface(it) }
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                dropConnection()
            }

            override fun onBindingDied(name: ComponentName?) {
                dropConnection()
            }

            override fun onNullBinding(name: ComponentName?) {
                latch.countDown()
            }
        }
        val bound = runCatching {
            context.bindService(
                Intent(context, HandwritingService::class.java),
                attached,
                Context.BIND_AUTO_CREATE,
            )
        }.getOrDefault(false)
        if (!bound) {
            connectLatch = null
            return null
        }
        connection = attached
        return latch
    }

    /** 丢掉当前绑定，下次调用重新连；模型状态以推理进程自报的为准。 */
    private fun dropConnection() {
        synchronized(connectLock) {
            val context = appContext
            val stale = connection
            connection = null
            connectLatch = null
            remote = null
            if (context != null && stale != null) runCatching { context.unbindService(stale) }
        }
    }

    private fun modelLoaded(target: IHandwritingService?): Boolean {
        if (target == null) return false
        return try {
            target.isModelLoaded()
        } catch (e: DeadObjectException) {
            dropConnection()
            false
        } catch (e: RemoteException) {
            false
        } catch (e: Throwable) {
            false
        }
    }

    /** 推理进程每个候选返回三个串：「字/词、分数、标记」。 */
    private fun parse(raw: Array<String>): List<HandwritingCandidate> {
        if (raw.size < 3) return emptyList()
        val candidates = ArrayList<HandwritingCandidate>(raw.size / 3)
        var index = 0
        while (index + 2 < raw.size) {
            val text = raw[index]
            val score = raw[index + 1].toFloatOrNull() ?: 0f
            val rare = raw[index + 2] == "1"
            val learned = raw[index + 2] == "2"
            if (!text.isNullOrBlank() && text.length <= 8 && !text.contains('.')) {
                candidates += HandwritingCandidate(text, score, rare, learned)
            }
            index += 3
        }
        return candidates
    }

    private fun flatten(strokes: List<InkStroke>): Flattened {
        val usable = strokes.filter { !it.isEmpty }
        val total = usable.sumOf { it.points.size }
        if (total == 0) return Flattened(FloatArray(0), FloatArray(0), IntArray(0))
        val xs = FloatArray(total)
        val ys = FloatArray(total)
        val counts = IntArray(usable.size)
        var cursor = 0
        for ((index, stroke) in usable.withIndex()) {
            counts[index] = stroke.points.size
            for (point in stroke.points) {
                xs[cursor] = point.x
                ys[cursor] = point.y
                cursor++
            }
        }
        return Flattened(xs, ys, counts)
    }

    /** 摊平以后的笔迹，与 AIDL 参数一一对应。 */
    private class Flattened(val xs: FloatArray, val ys: FloatArray, val counts: IntArray)
}
