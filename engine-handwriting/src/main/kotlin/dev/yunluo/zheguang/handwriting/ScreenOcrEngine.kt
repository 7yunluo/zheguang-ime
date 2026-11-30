// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.handwriting

import android.content.Context
import android.graphics.Bitmap
import android.os.DeadObjectException
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import dev.yunluo.zheguang.core.OcrBlock
import dev.yunluo.zheguang.core.OcrLayoutGrouper
import dev.yunluo.zheguang.core.OcrLine
import dev.yunluo.zheguang.core.OcrRect
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 屏幕 OCR 客户端（运行在主进程，复用 `:inference` 进程里的 PP-OCRv5 Det+Rec）。
 *
 * 图像通过临时文件 FD 零膨胀传递，绕开 AIDL 1MB Binder 事务限制。
 */
/**
 * 云端 OCR 模型与引擎元数据解析器：
 * 并行预热并缓存 `/health` 与 `/models`，避免把 OCR 模型名写死在 APK 里；
 * 服务端更换检测/识别模型时，客户端无需重新发版。
 */
private object CloudOcrModelResolver {

    private const val TTL_MS = 300_000L
    private const val PROBE_TIMEOUT_MS = 4_000

    class Entry(val model: String?, val engines: String, val at: Long)

    private val cache = ConcurrentHashMap<String, Entry>()

    fun cached(baseUrl: String): Entry? = cache[baseUrl]?.takeIf {
        SystemClock.elapsedRealtime() - it.at < TTL_MS
    }

    fun resolve(baseUrl: String): Entry? {
        val normalized = baseUrl.trim().trimEnd('/')
        if (normalized.isEmpty()) return null
        cached(normalized)?.let { return it }

        val transport = resolveDirectHttpBase(normalized)
        val healthJson = fetchJson("$transport/health")
        val explicitModel = healthJson?.optString("model")?.takeIf { it.isNotBlank() }
            ?: fetchFirstModel("$transport/models")
            ?: fetchFirstModel("$transport/v1/models")
        val engines = buildString {
            val arr = healthJson?.optJSONArray("engines")
            if (arr != null && arr.length() > 0) {
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i).trim()
                    if (v.isNotEmpty()) {
                        if (isNotEmpty()) append('+')
                        append(v)
                    }
                }
            } else {
                val e = healthJson?.optString("engine")?.trim().orEmpty()
                if (e.isNotEmpty()) append(e)
            }
        }
        val entry = Entry(explicitModel, engines, SystemClock.elapsedRealtime())
        if (explicitModel != null || engines.isNotEmpty()) {
            cache[normalized] = entry
        }
        return entry
    }

    private fun fetchFirstModel(url: String): String? {
        val obj = fetchJson(url) ?: return null
        val list = obj.optJSONArray("data") ?: obj.optJSONArray("models") ?: return null
        val first = list.optJSONObject(0) ?: return null
        return first.optString("id").takeIf { it.isNotBlank() }
            ?: first.optString("name").takeIf { it.isNotBlank() }
    }

    /** 纯 HTTP 的 FRP TCP 通道直接解析成 IP 建连，避免 Host 头触发国内机房未备案域名的 302 阻断页。 */
    fun resolveDirectHttpBase(baseUrl: String): String = runCatching {
        val uri = URI(baseUrl)
        val host = uri.host ?: return baseUrl
        if (!uri.scheme.equals("http", ignoreCase = true) || !host.contains(".frp.", ignoreCase = true)) {
            return baseUrl
        }
        val ip = InetAddress.getByName(host)?.hostAddress ?: return baseUrl
        val formattedHost = if (ip.contains(':')) "[$ip]" else ip
        val portPart = if (uri.port > 0) ":${uri.port}" else ""
        val pathPart = uri.rawPath?.trimEnd('/').orEmpty()
        "http://$formattedHost$portPart$pathPart"
    }.getOrDefault(baseUrl)

    private fun fetchJson(url: String): JSONObject? = runCatching {
        val conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            connectTimeout = PROBE_TIMEOUT_MS
            readTimeout = PROBE_TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
        }
        try {
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            JSONObject(body)
        } finally {
            conn.disconnect()
        }
    }.getOrNull()
}

object ScreenOcrEngine {

    private const val TAG = "ZgScreenTranslate"
    private const val CONNECT_TIMEOUT_MS = 3_000L
    private const val RECOGNIZE_TIMEOUT_MS = 12_000L
    private const val CLOUD_CONNECT_TIMEOUT_MS = 3_500
    private const val CLOUD_READ_TIMEOUT_MS = 15_000

    private val cloudProbePool = Executors.newCachedThreadPool { r ->
        Thread(r, "zheguang-cloud-ocr-probe").apply { isDaemon = true }
    }

    /** 并行预热云端 OCR `/health` / `/models`，动态获取后端当前模型而不阻塞识屏流程。 */
    fun prewarmCloud(cloudEndpointUrl: String?) {
        val endpoint = cloudEndpointUrl?.trim()?.trimEnd('/')
        if (endpoint.isNullOrEmpty() || (!endpoint.startsWith("http://") && !endpoint.startsWith("https://"))) {
            return
        }
        if (CloudOcrModelResolver.cached(endpoint) != null) return
        cloudProbePool.execute {
            CloudOcrModelResolver.resolve(endpoint)?.let { info ->
                Log.d(TAG, "cloud-ocr probe model=${info.model ?: "-"} engines=${info.engines.ifEmpty { "-" }}")
            }
        }
    }

    fun isAvailable(context: Context): Boolean {
        if (!HandwritingEngine.supportedAbi()) return false
        val app = context.applicationContext
        return HandwritingAssets.assetBytes(app, HandwritingAssets.PPOCR_DET_ASSET) > 0L &&
            HandwritingAssets.assetBytes(app, HandwritingAssets.PPOCR_MODEL_ASSET) > 0L
    }

    suspend fun warmup(context: Context): Boolean {
        if (!isAvailable(context)) return false
        return withContext(Dispatchers.IO) {
            val target = HandwritingEngine.connectService(context, CONNECT_TIMEOUT_MS) ?: return@withContext false
            runCatching { target.warmupScreenOcr() }.getOrDefault(false)
        }
    }

    suspend fun recognizeLines(
        context: Context,
        bitmap: Bitmap,
        cloudEndpointUrl: String? = null,
        cloudMode: String = "auto",
    ): List<OcrLine> {
        if (bitmap.isRecycled) return emptyList()
        val endpoint = cloudEndpointUrl?.trim()?.trimEnd('/')
        if (!endpoint.isNullOrEmpty() && (endpoint.startsWith("http://") || endpoint.startsWith("https://"))) {
            val cloudLines = withContext(Dispatchers.IO) {
                recognizeLinesCloud(bitmap, endpoint, cloudMode)
            }
            if (cloudLines != null) return cloudLines
        }
        if (!isAvailable(context)) return emptyList()
        val app = context.applicationContext
        return withContext(Dispatchers.IO) {
            val target = HandwritingEngine.connectService(app, CONNECT_TIMEOUT_MS) ?: return@withContext emptyList()
            val pfd = writeBitmapToFd(app, bitmap) ?: return@withContext emptyList()
            try {
                val raw = withTimeoutOrNull(RECOGNIZE_TIMEOUT_MS) {
                    callRemote(target, pfd)
                } ?: return@withContext emptyList()
                parseLines(raw)
            } finally {
                runCatching { pfd.close() }
            }
        }
    }

    suspend fun recognizeBlocks(
        context: Context,
        bitmap: Bitmap,
        cloudEndpointUrl: String? = null,
    ): List<OcrBlock> {
        val lines = recognizeLines(context, bitmap, cloudEndpointUrl)
        return OcrLayoutGrouper.groupLines(lines)
    }

    /**
     * 针对用户手动框选的局部区域做高倍率放大识别，再将坐标映射回整张原图坐标系。
     * 小字或复杂漫画角落单独框选后放大到 ~960px，检出与识别率会明显高于整图缩放。
     */
    suspend fun recognizeRegionBlocks(
        context: Context,
        fullBitmap: Bitmap,
        region: OcrRect,
        cloudEndpointUrl: String? = null,
    ): List<OcrBlock> {
        if (fullBitmap.isRecycled) return emptyList()
        if (cloudEndpointUrl.isNullOrBlank() && !isAvailable(context)) return emptyList()
        val clamped = region.clamped(fullBitmap.width, fullBitmap.height)
        if (clamped.width < 12 || clamped.height < 12) return emptyList()

        val rawCrop = Bitmap.createBitmap(fullBitmap, clamped.left, clamped.top, clamped.width, clamped.height)
        val maxSide = max(rawCrop.width, rawCrop.height)
        val useCloud = !cloudEndpointUrl.isNullOrBlank()
        val upScale = when {
            useCloud && maxSide >= 180 -> 1f
            useCloud -> min(1.5f, 360f / maxSide.toFloat())
            maxSide < 960 -> min(2.5f, 960f / maxSide.toFloat())
            else -> 1f
        }
        val feed = if (upScale > 1.05f) {
            val upW = (rawCrop.width * upScale).roundToInt().coerceAtLeast(32)
            val upH = (rawCrop.height * upScale).roundToInt().coerceAtLeast(32)
            Bitmap.createScaledBitmap(rawCrop, upW, upH, true).also { rawCrop.recycle() }
        } else {
            rawCrop
        }
        val blocks = try {
            val lines = recognizeLines(context, feed, cloudEndpointUrl, cloudMode = if (useCloud) "region" else "auto")
            OcrLayoutGrouper.groupLines(lines)
        } finally {
            feed.recycle()
        }
        if (blocks.isEmpty()) return emptyList()
        return blocks.map { b ->
            fun mapRect(r: OcrRect): OcrRect = OcrRect(
                left = clamped.left + (r.left / upScale).roundToInt(),
                top = clamped.top + (r.top / upScale).roundToInt(),
                right = clamped.left + (r.right / upScale).roundToInt(),
                bottom = clamped.top + (r.bottom / upScale).roundToInt(),
            ).clamped(fullBitmap.width, fullBitmap.height)
            b.copy(
                box = mapRect(b.box),
                avgLineHeight = b.avgLineHeight / upScale,
                lineBoxes = b.lineBoxes.map(::mapRect),
            )
        }
    }

    private fun callRemote(
        target: IHandwritingService,
        pfd: ParcelFileDescriptor,
    ): Array<String>? = try {
        target.recognizeScreen(pfd)
    } catch (_: DeadObjectException) {
        HandwritingEngine.dropServiceConnection()
        null
    } catch (_: Throwable) {
        null
    }

    private fun writeBitmapToFd(context: Context, bitmap: Bitmap): ParcelFileDescriptor? {
        val argb = if (bitmap.config == Bitmap.Config.ARGB_8888) {
            bitmap
        } else {
            bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        }
        val tempFile = File.createTempFile("zg_ocr_", ".raw", context.cacheDir)
        return try {
            val w = argb.width
            val h = argb.height
            val buf = ByteBuffer.allocate(w * h * 4)
            argb.copyPixelsToBuffer(buf)
            tempFile.outputStream().buffered().use { out ->
                val data = DataOutputStream(out)
                data.writeInt(w)
                data.writeInt(h)
                data.write(buf.array())
                data.flush()
            }
            ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY)
        } catch (_: Throwable) {
            null
        } finally {
            if (argb !== bitmap) argb.recycle()
            tempFile.delete()
        }
    }

    private fun parseLines(raw: Array<String>): List<OcrLine> {
        if (raw.size < 7) return emptyList()
        val out = ArrayList<OcrLine>(raw.size / 7)
        var i = 0
        while (i + 6 < raw.size) {
            val left = raw[i].toIntOrNull()
            val top = raw[i + 1].toIntOrNull()
            val right = raw[i + 2].toIntOrNull()
            val bottom = raw[i + 3].toIntOrNull()
            val score = raw[i + 4].toFloatOrNull() ?: 0f
            val isVertical = raw[i + 5] == "1"
            val text = raw[i + 6]
            if (left != null && top != null && right != null && bottom != null && text.isNotBlank()) {
                out += OcrLine(OcrRect(left, top, right, bottom), text, score, isVertical = isVertical)
            }
            i += 7
        }
        return out
    }

    /** 将截图压缩后提交至自建云端 OCR（POST /ocr），失败返回 null 供回退本机 OCR。 */
    private fun recognizeLinesCloud(bitmap: Bitmap, baseUrl: String, mode: String = "auto"): List<OcrLine>? {
        val origW = bitmap.width
        val origH = bitmap.height
        val maxSide = max(origW, origH)
        val scale = if (maxSide > 1920) 1920f / maxSide.toFloat() else 1f
        val scaled = if (scale < 0.999f) {
            Bitmap.createScaledBitmap(
                bitmap,
                (origW * scale).roundToInt().coerceAtLeast(1),
                (origH * scale).roundToInt().coerceAtLeast(1),
                true,
            )
        } else {
            bitmap
        }
        val jpegBytes = try {
            ByteArrayOutputStream().use { bos ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 90, bos)
                bos.toByteArray()
            }
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }

        val boundary = "----ZgOcrBoundary${System.currentTimeMillis()}"
        var conn: HttpURLConnection? = null
        return try {
            val transportBase = CloudOcrModelResolver.resolveDirectHttpBase(baseUrl)
            val url = URI("$transportBase/ocr").toURL()
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                instanceFollowRedirects = false
                doInput = true
                doOutput = true
                useCaches = false
                connectTimeout = CLOUD_CONNECT_TIMEOUT_MS
                readTimeout = CLOUD_READ_TIMEOUT_MS
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            }
            DataOutputStream(conn.outputStream).use { out ->
                val resolvedModel = CloudOcrModelResolver.cached(baseUrl)?.model
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"mode\"\r\n\r\n")
                out.writeBytes(mode)
                if (!resolvedModel.isNullOrBlank()) {
                    out.writeBytes("\r\n--$boundary\r\n")
                    out.writeBytes("Content-Disposition: form-data; name=\"model\"\r\n\r\n")
                    out.writeBytes(resolvedModel)
                }
                out.writeBytes("\r\n--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"image\"; filename=\"screen.jpg\"\r\n")
                out.writeBytes("Content-Type: image/jpeg\r\n\r\n")
                out.write(jpegBytes)
                out.writeBytes("\r\n--$boundary--\r\n")
                out.flush()
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                Log.w(TAG, "cloud-ocr http=$code fallback local")
                return null
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(body)
            val engine = json.optString("engine", "cloud")
            val elapsedMs = json.optInt("elapsed_ms", -1)
            val arr = json.optJSONArray("lines") ?: return null
            val outLines = ArrayList<OcrLine>(arr.length())
            for (idx in 0 until arr.length()) {
                val item = arr.optJSONObject(idx) ?: continue
                val text = item.optString("text").trim()
                if (text.isEmpty()) continue
                val left = (item.optDouble("left") / scale).roundToInt().coerceIn(0, origW)
                val top = (item.optDouble("top") / scale).roundToInt().coerceIn(0, origH)
                val right = (item.optDouble("right") / scale).roundToInt().coerceIn(left + 1, origW)
                val bottom = (item.optDouble("bottom") / scale).roundToInt().coerceIn(top + 1, origH)
                val score = item.optDouble("score", 0.9).toFloat()
                val isVertical = item.optBoolean("is_vertical", false)
                val fontSizeHint = (item.optDouble("font_size", 0.0) / scale).toFloat().coerceAtLeast(0f)
                val subArr = item.optJSONArray("sub_boxes")
                val subBoxes = if (subArr != null && subArr.length() > 0) {
                    val list = ArrayList<OcrRect>(subArr.length())
                    for (si in 0 until subArr.length()) {
                        val sb = subArr.optJSONArray(si) ?: continue
                        if (sb.length() < 4) continue
                        val sl = (sb.optDouble(0) / scale).roundToInt().coerceIn(0, origW)
                        val st = (sb.optDouble(1) / scale).roundToInt().coerceIn(0, origH)
                        val sr = (sb.optDouble(2) / scale).roundToInt().coerceIn(sl + 1, origW)
                        val sbBot = (sb.optDouble(3) / scale).roundToInt().coerceIn(st + 1, origH)
                        list += OcrRect(sl, st, sr, sbBot)
                    }
                    list
                } else {
                    emptyList()
                }
                outLines += OcrLine(
                    box = OcrRect(left, top, right, bottom),
                    text = text,
                    score = score,
                    isVertical = isVertical,
                    fontSizeHint = fontSizeHint,
                    subBoxes = subBoxes,
                )
            }
            Log.i(TAG, "cloud-ocr ok engine=$engine elapsed=${elapsedMs}ms jpeg=${jpegBytes.size / 1024}KB lines=${outLines.size}")
            outLines
        } catch (t: Throwable) {
            Log.w(TAG, "cloud-ocr err=${t.message} fallback local")
            null
        } finally {
            conn?.disconnect()
        }
    }
}
