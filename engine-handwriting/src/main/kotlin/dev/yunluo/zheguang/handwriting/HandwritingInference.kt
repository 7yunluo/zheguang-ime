package dev.yunluo.zheguang.handwriting

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.min
import dev.yunluo.zheguang.core.CtcDecoder
import dev.yunluo.zheguang.core.DbNetPostProcess
import dev.yunluo.zheguang.core.HandwritingEngineMode
import dev.yunluo.zheguang.core.HandwritingInk
import dev.yunluo.zheguang.core.InkPoint
import dev.yunluo.zheguang.core.InkStroke
import dev.yunluo.zheguang.core.OcrDetBox
import dev.yunluo.zheguang.core.OcrDictParser
import dev.yunluo.zheguang.core.OcrLine
import dev.yunluo.zheguang.core.OcrRect
import dev.yunluo.zheguang.engine.HandwritingCandidate
import dev.yunluo.zheguang.engine.HandwritingFeatures
import dev.yunluo.zheguang.engine.HandwritingPhrases
import dev.yunluo.zheguang.engine.HandwritingSegmenter
import dev.yunluo.zheguang.engine.RareHandwritingTemplates
import dev.yunluo.zheguang.engine.UserHandwritingTemplates
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt
import org.json.JSONObject

/** 手写模型资产的位置与落地文件。 */
internal object HandwritingAssets {

    /** 模型资产在 assets 里的目录。 */
    const val DIR = "handwriting"

    /** OchwPro 轨迹模型资产路径。 */
    const val MODEL_ASSET = "$DIR/ochwpro.onnx"

    /** OchwPro 字表资产路径。 */
    const val INDEX_ASSET = "$DIR/char_index.json"

    /** PP-OCRv5 图像识别模型资产路径。 */
    const val PPOCR_MODEL_ASSET = "$DIR/ppocrv5_rec.onnx"

    /** PP-OCRv5 文本检测模型资产路径（用于识屏翻译）。 */
    const val PPOCR_DET_ASSET = "$DIR/ppocrv5_det.onnx"

    /** PP-OCRv5 字典资产路径。 */
    const val PPOCR_DICT_ASSET = "$DIR/ppocrv5_dict.txt"

    /** 生僻字模板数据路径。 */
    const val RARE_BIN_ASSET = "$DIR/rare_templates.bin"

    /** 生僻字模板元信息路径。 */
    const val RARE_META_ASSET = "$DIR/rare_templates.json"

    private const val MODEL_FILE = "ochwpro.onnx"
    private const val STAMP_FILE = "ochwpro.stamp"
    private const val PPOCR_MODEL_FILE = "ppocrv5_rec.onnx"
    private const val PPOCR_STAMP_FILE = "ppocrv5_rec.stamp"
    private const val PPOCR_DET_FILE = "ppocrv5_det.onnx"
    private const val PPOCR_DET_STAMP_FILE = "ppocrv5_det.stamp"

    /** OchwPro 模型在 filesDir 里的副本；已解出且大小对得上就直接复用。 */
    fun modelFile(context: Context): File? =
        ensureCopiedModel(context, MODEL_ASSET, MODEL_FILE, STAMP_FILE)

    /** PP-OCRv5 模型在 filesDir 里的副本；已解出且大小对得上就直接复用。 */
    fun ppOcrModelFile(context: Context): File? =
        ensureCopiedModel(context, PPOCR_MODEL_ASSET, PPOCR_MODEL_FILE, PPOCR_STAMP_FILE)

    /** PP-OCRv5 检测模型在 filesDir 里的副本；已解出且大小对得上就直接复用。 */
    fun ppOcrDetFile(context: Context): File? =
        ensureCopiedModel(context, PPOCR_DET_ASSET, PPOCR_DET_FILE, PPOCR_DET_STAMP_FILE)

    private fun ensureCopiedModel(
        context: Context,
        assetPath: String,
        targetName: String,
        stampName: String,
    ): File? {
        val dir = File(context.filesDir, DIR)
        if (!dir.isDirectory && !dir.mkdirs()) return null
        val target = File(dir, targetName)
        val stamp = File(dir, stampName)
        val recorded = runCatching { stamp.readText().trim().toLong() }.getOrNull() ?: -1L
        if (target.isFile && recorded > 0L && target.length() == recorded) return target
        val copied = copyAsset(context, assetPath, target) ?: return null
        runCatching { stamp.writeText(copied.toString()) }
        return target
    }

    /** 读 OchwPro 字表，[JSONObject] 里 `chars` 数组的顺序就是模型的类序号。 */
    fun readIndex(context: Context): List<String> {
        val text = context.assets.open(INDEX_ASSET).use { it.readBytes().decodeToString() }
        val array = JSONObject(text).optJSONArray("chars") ?: return emptyList()
        return List(array.length()) { index -> array.optString(index, "") }
    }

    /** 读 PP-OCRv5 字符表：第 0 项固定是 CTC blank，后面按行对应类序号 1..N（还原 YAML 引号）。 */
    fun readPpOcrDict(context: Context): List<String> = runCatching {
        val lines = context.assets.open(PPOCR_DICT_ASSET).use {
            it.readBytes().decodeToString().lines()
        }
        OcrDictParser.parseDictLines(lines)
    }.getOrDefault(emptyList())

    /** 资产的解压后大小，读不到时给 0。 */
    fun assetBytes(context: Context, asset: String): Long = runCatching {
        context.assets.openFd(asset).use { it.length }
    }.recoverCatching {
        context.assets.open(asset).use { stream ->
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                total += read
            }
            total
        }
    }.getOrDefault(0L)

    private fun copyAsset(context: Context, asset: String, target: File): Long? = runCatching {
        val temp = File(target.parentFile, "${target.name}.tmp")
        var total = 0L
        context.assets.open(asset).use { input ->
            temp.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    total += read
                }
            }
        }
        if (!temp.renameTo(target)) {
            temp.delete()
            return@runCatching null
        }
        total
    }.getOrNull()
}

/**
 * 推理进程里的手写识别：同时管理 OchwPro（轨迹）与 PP-OCRv5（图像 CTC）两套会话。
 *
 * 所有失败都收敛成「没有候选」，不向上抛异常。
 */
internal class HandwritingInference(private val context: Context) {

    private var environment: OrtEnvironment? = null
    private var session: OrtSession? = null
    private var classes: List<String> = emptyList()
    private var dataInput: String = ""
    private var maskInput: String? = null
    private var outputName: String = ""

    private var ppOcrSession: OrtSession? = null
    private var ppOcrClasses: List<String> = emptyList()
    private var ppOcrInput: String = "x"

    private var ppOcrDetSession: OrtSession? = null
    private var ppOcrDetInput: String = "x"

    /** 生僻字模板：模型字表外的字靠它补召回，读不到时是 null。 */
    private var rareTemplates: RareHandwritingTemplates? = null

    /** 用户点选学到的模板：同一个字下次写得更像就优先出它。 */
    private var userTemplates: UserHandwritingTemplates? = null

    /** 用户模板配的那份模型。 */
    private var userTemplateSha: String = ""

    private data class PpOcrOutput(
        val singleChars: List<Pair<String, Float>>,
        val multiPhrases: List<Pair<String, Float>>,
        val aspectRatio: Float = 1f,
    )

    @Synchronized
    fun isModelLoaded(): Boolean = session != null || ppOcrSession != null || ppOcrDetSession != null

    /** 预热屏幕 OCR 所需的检测与识别模型（不释放已有手写轨迹会话）。 */
    @Synchronized
    fun loadForScreenOcr(): Boolean = try {
        val env = environment ?: OrtEnvironment.getEnvironment().also { environment = it }
        if (ppOcrDetSession == null) openPpOcrDet(env)
        if (ppOcrSession == null) openPpOcr(env)
        ppOcrDetSession != null && ppOcrSession != null
    } catch (_: Throwable) {
        false
    }

    /** 加载模型；已经加载过直接返回 true。 */
    @Synchronized
    fun loadModel(): Boolean = loadForMode(HandwritingEngineMode.DEFAULT.code)

    /** 按指定引擎模式按需加载对应模型，并释放当前模式不需要的模型会话以节省内存。 */
    @Synchronized
    fun loadForMode(mode: String = HandwritingEngineMode.DEFAULT.code): Boolean {
        val engineMode = HandwritingEngineMode.of(mode)
        val needOchw = engineMode == HandwritingEngineMode.OCHWPRO ||
            engineMode == HandwritingEngineMode.FUSION
        val needPpOcr = engineMode == HandwritingEngineMode.PPOCRV5 ||
            engineMode == HandwritingEngineMode.FUSION

        return try {
            val env = environment ?: OrtEnvironment.getEnvironment().also { environment = it }
            if (!needOchw && session != null) {
                runCatching { session?.close() }
                session = null
                classes = emptyList()
                dataInput = ""
                maskInput = null
                outputName = ""
            }
            if (!needPpOcr && ppOcrSession != null) {
                runCatching { ppOcrSession?.close() }
                ppOcrSession = null
                ppOcrClasses = emptyList()
                ppOcrInput = "x"
            }
            if (needOchw && session == null) openOchw(env)
            if (needPpOcr && ppOcrSession == null) openPpOcr(env)
            when (engineMode) {
                HandwritingEngineMode.OCHWPRO -> session != null
                HandwritingEngineMode.PPOCRV5 -> ppOcrSession != null
                HandwritingEngineMode.FUSION -> session != null || ppOcrSession != null
            }
        } catch (e: Throwable) {
            release()
            false
        }
    }

    @Synchronized
    fun unloadModel() {
        release()
    }

    /**
     * 跑一次识别。
     *
     * [xs] / [ys] 是扁平坐标，[counts] 是每一笔的点数，[mode] 是引擎模式代号；
     * 返回交替的「字/词, 概率, 标记」。
     */
    @Synchronized
    fun recognize(
        xs: FloatArray,
        ys: FloatArray,
        counts: IntArray,
        topK: Int,
        mode: String = HandwritingEngineMode.DEFAULT.code,
    ): Array<String> {
        if (!loadForMode(mode)) return emptyArray()
        val env = environment ?: return emptyArray()
        val strokes = strokesOf(xs, ys, counts)
        if (strokes.isEmpty()) return emptyArray()
        val limit = topK.coerceIn(1, MAX_TOP_K)
        val engineMode = HandwritingEngineMode.of(mode)
        return try {
            when (engineMode) {
                HandwritingEngineMode.OCHWPRO -> recognizeOchwOnly(env, strokes, limit)
                HandwritingEngineMode.PPOCRV5 -> recognizePpOcrOnly(env, strokes, limit)
                HandwritingEngineMode.FUSION -> recognizeFusion(env, strokes, limit)
            }
        } catch (e: Throwable) {
            emptyArray()
        }
    }

    private fun recognizeOchwOnly(
        env: OrtEnvironment,
        strokes: List<InkStroke>,
        limit: Int,
    ): Array<String> {
        val current = session ?: return recognizePpOcrOnly(env, strokes, limit)
        val logits = runModel(env, current, strokes) ?: return emptyArray()
        val normal = encodeCandidates(topCandidatePairs(logits, limit))
        val learned = learnedMatches(logits)
        val rare = rareMatches(logits)
        return normal +
            learned.flatMap { (text, score) -> listOf(text, score.toString(), "2") } +
            rare.flatMap { (text, score) -> listOf(text, score.toString(), "1") }
    }

    private fun recognizePpOcrOnly(
        env: OrtEnvironment,
        strokes: List<InkStroke>,
        limit: Int,
    ): Array<String> {
        val ppOcr = runPpOcr(env, strokes, limit)
        if (ppOcr == null) {
            val current = session ?: return emptyArray()
            val logits = runModel(env, current, strokes) ?: return emptyArray()
            return encodeCandidates(topCandidatePairs(logits, limit))
        }
        val combined = ArrayList<Pair<String, Float>>(limit)
        val seen = HashSet<String>()
        for (item in ppOcr.multiPhrases) {
            if (seen.add(item.first)) combined += item
            if (combined.size >= limit) break
        }
        for (item in ppOcr.singleChars) {
            if (seen.add(item.first)) combined += item
            if (combined.size >= limit) break
        }
        return encodeCandidates(combined)
    }

    private fun recognizeFusion(
        env: OrtEnvironment,
        strokes: List<InkStroke>,
        limit: Int,
    ): Array<String> {
        val currentOchw = session
        val logits = if (currentOchw != null) runModel(env, currentOchw, strokes) else null
        val ochwPairs = if (logits != null) topCandidatePairs(logits, MAX_TOP_K) else emptyList()
        val ppOcr = runPpOcr(env, strokes, MAX_TOP_K)

        if (ochwPairs.isEmpty() && ppOcr == null) return emptyArray()
        if (ppOcr == null && logits != null) {
            val normal = encodeCandidates(ochwPairs.take(limit))
            val learned = learnedMatches(logits)
            val rare = rareMatches(logits)
            return normal +
                learned.flatMap { (text, score) -> listOf(text, score.toString(), "2") } +
                rare.flatMap { (text, score) -> listOf(text, score.toString(), "1") }
        }
        if (ochwPairs.isEmpty() && ppOcr != null) {
            return recognizePpOcrOnly(env, strokes, limit)
        }

        val ppSingle = ppOcr?.singleChars.orEmpty()
        val ppMulti = ppOcr?.multiPhrases.orEmpty()
        val aspectRatio = ppOcr?.aspectRatio ?: 1f

        // 温度校准对数几率融合：消除 OchwPro（尖锐 softmax）与 PP-OCRv5（CTC 步峰概率）尺度失配，
        // 双模一致命中时额外给予共识加成，避免一方高估吞掉另一方。
        val ochwMap = LinkedHashMap<String, Float>(ochwPairs.size * 2)
        for ((text, score) in ochwPairs) ochwMap[text] = score
        val ppMap = LinkedHashMap<String, Float>(ppSingle.size * 2)
        for ((text, score) in ppSingle) ppMap[text] = score

        val allKeys = LinkedHashSet<String>(ochwMap.size + ppMap.size)
        allKeys.addAll(ochwMap.keys)
        allKeys.addAll(ppMap.keys)

        val mergedScores = LinkedHashMap<String, Float>(allKeys.size * 2)
        for (text in allKeys) {
            val o = ochwMap[text]
            val p = ppMap[text]
            val fused = when {
                o != null && p != null ->
                    (OCHW_CAL_WEIGHT * calibratedProb(o, OCHW_TEMP) +
                        PPOCR_CAL_WEIGHT * calibratedProb(p, PPOCR_TEMP)) * CONSENSUS_BOOST
                o != null -> OCHW_CAL_WEIGHT * calibratedProb(o, OCHW_TEMP)
                p != null -> PPOCR_CAL_WEIGHT * calibratedProb(p, PPOCR_TEMP)
                else -> 0f
            }
            if (fused > 0f) mergedScores[text] = fused
        }
        val maxScore = mergedScores.values.maxOrNull()?.coerceAtLeast(1e-4f) ?: 1f
        val fusedSingles = mergedScores.entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { (text, score) -> text to (score / maxScore).coerceIn(1e-4f, 1f) }

        val ochwHead = ochwPairs.firstOrNull()?.second ?: 0f
        val ppMultiHead = ppMulti.firstOrNull()?.second ?: 0f
        val promoteMulti = ppMulti.isNotEmpty() && (
            ochwHead < MULTI_CHAR_OCHW_CEILING ||
                (ppMultiHead >= MULTI_CHAR_PPOCR_PROMOTE_SCORE && aspectRatio >= MULTI_CHAR_PROMOTE_ASPECT)
            )
        val finalNormal = if (promoteMulti) {
            val list = ArrayList<Pair<String, Float>>(limit)
            val seen = HashSet<String>()
            for (item in ppMulti.take(4)) {
                if (seen.add(item.first)) list += item
            }
            for (item in fusedSingles) {
                if (seen.add(item.first)) list += item
                if (list.size >= limit) break
            }
            list
        } else {
            fusedSingles
        }

        val normal = encodeCandidates(finalNormal)
        val learned = if (logits != null) learnedMatches(logits) else emptyList()
        val rare = if (logits != null) rareMatches(logits) else emptyList()
        return normal +
            learned.flatMap { (text, score) -> listOf(text, score.toString(), "2") } +
            rare.flatMap { (text, score) -> listOf(text, score.toString(), "1") }
    }

    /** 建会话：把资产拷到 filesDir、读字表、按会话自报的名字找输入输出。 */
    private fun open() {
        val env = OrtEnvironment.getEnvironment()
        environment = env
        openOchw(env)
        openPpOcr(env)
    }

    private fun openOchw(env: OrtEnvironment) = runCatching {
        val modelFile = HandwritingAssets.modelFile(context) ?: error("model asset missing")
        val index = HandwritingAssets.readIndex(context)
        if (index.isEmpty()) error("char index empty")
        val created = OrtSession.SessionOptions().use { options ->
            options.setCPUArenaAllocator(false)
            options.setIntraOpNumThreads(INTRA_OP_THREADS)
            options.addConfigEntry("session.intra_op.allow_spinning", "0")
            options.addConfigEntry("session.inter_op.allow_spinning", "0")
            env.createSession(modelFile.absolutePath, options)
        }
        val inputs = created.inputNames
        val mask = inputs.firstOrNull { it.contains("mask", ignoreCase = true) }
        val data = inputs.firstOrNull { it != mask } ?: run {
            created.close()
            error("model has no data input")
        }
        val output = created.outputNames.firstOrNull() ?: run {
            created.close()
            error("model has no output")
        }
        session = created
        val sha = sha256(modelFile)
        loadRareTemplates(modelFile, sha)
        loadUserTemplates(sha)
        classes = index
        dataInput = data
        maskInput = mask
        outputName = output
    }

    private fun openPpOcr(env: OrtEnvironment) = runCatching {
        val modelFile = HandwritingAssets.ppOcrModelFile(context) ?: return@runCatching
        val dict = HandwritingAssets.readPpOcrDict(context)
        if (dict.size <= 1) return@runCatching
        val created = OrtSession.SessionOptions().use { options ->
            options.setCPUArenaAllocator(false)
            options.setIntraOpNumThreads(INTRA_OP_THREADS)
            options.addConfigEntry("session.intra_op.allow_spinning", "0")
            options.addConfigEntry("session.inter_op.allow_spinning", "0")
            env.createSession(modelFile.absolutePath, options)
        }
        val inputName = created.inputNames.firstOrNull() ?: run {
            created.close()
            return@runCatching
        }
        ppOcrSession = created
        ppOcrClasses = dict
        ppOcrInput = inputName
    }

    private fun openPpOcrDet(env: OrtEnvironment) = runCatching {
        val modelFile = HandwritingAssets.ppOcrDetFile(context) ?: return@runCatching
        val created = OrtSession.SessionOptions().use { options ->
            options.setCPUArenaAllocator(false)
            options.setIntraOpNumThreads(INTRA_OP_THREADS)
            options.addConfigEntry("session.intra_op.allow_spinning", "0")
            options.addConfigEntry("session.inter_op.allow_spinning", "0")
            env.createSession(modelFile.absolutePath, options)
        }
        val inputName = created.inputNames.firstOrNull() ?: run {
            created.close()
            return@runCatching
        }
        ppOcrDetSession = created
        ppOcrDetInput = inputName
    }

    private fun release() {
        runCatching { session?.close() }
        runCatching { ppOcrSession?.close() }
        runCatching { ppOcrDetSession?.close() }
        session = null
        ppOcrSession = null
        ppOcrDetSession = null
        classes = emptyList()
        ppOcrClasses = emptyList()
        dataInput = ""
        maskInput = null
        outputName = ""
        ppOcrDetInput = "x"
    }

    /** 识别整张截图中的所有水平文本行，返回原图坐标系下的 [OcrLine] 列表。 */
    @Synchronized
    fun recognizeScreen(bitmap: Bitmap): List<OcrLine> {
        if (!loadForScreenOcr()) return emptyList()
        val env = environment ?: return emptyList()
        val detSession = ppOcrDetSession ?: return emptyList()
        val recSession = ppOcrSession ?: return emptyList()
        val dict = ppOcrClasses
        if (dict.size <= 1) return emptyList()

        val srcW = bitmap.width
        val srcH = bitmap.height
        if (srcW <= 0 || srcH <= 0) return emptyList()

        val detBoxes = runScreenDet(env, detSession, bitmap, srcW, srcH)
        if (detBoxes.isEmpty()) return emptyList()

        val results = ArrayList<OcrLine>(detBoxes.size)
        for (detBox in detBoxes) {
            val box = detBox.aabb.clamped(srcW, srcH)
            if (box.width < 6 || box.height < 6) continue
            val patch = extractOrientedPatch(bitmap, detBox, srcW, srcH) ?: continue
            val recognized = try {
                if (detBox.isVertical) {
                    runVerticalPatchRec(env, recSession, dict, patch)
                } else {
                    runRecOnBitmap(env, recSession, dict, patch)
                }
            } finally {
                patch.recycle()
            } ?: continue
            val (text, score) = recognized
            if (text.isNotBlank() && score >= SCREEN_MIN_SCORE) {
                results += OcrLine(box = box, text = text, score = score, isVertical = detBox.isVertical)
            }
        }
        return results
    }

    private fun runScreenDet(
        env: OrtEnvironment,
        detSession: OrtSession,
        bitmap: Bitmap,
        srcW: Int,
        srcH: Int,
    ): List<OcrDetBox> {
        val maxSide = max(srcW, srcH)
        val scale = if (maxSide > SCREEN_DET_MAX_SIDE) SCREEN_DET_MAX_SIDE.toFloat() / maxSide else 1f
        val contentW = (srcW * scale).roundToInt().coerceAtLeast(32)
        val contentH = (srcH * scale).roundToInt().coerceAtLeast(32)
        val padW = ((contentW + 31) / 32) * 32
        val padH = ((contentH + 31) / 32) * 32

        val scaled = if (contentW != srcW || contentH != srcH) {
            Bitmap.createScaledBitmap(bitmap, contentW, contentH, true)
        } else {
            bitmap
        }
        val pixels = IntArray(contentW * contentH)
        scaled.getPixels(pixels, 0, contentW, 0, 0, contentW, contentH)
        if (scaled !== bitmap) scaled.recycle()

        val plane = padW * padH
        val tensor = FloatArray(3 * plane)
        val inv255 = 1f / 255f
        for (y in 0 until contentH) {
            val srcRow = y * contentW
            val dstRow = y * padW
            for (x in 0 until contentW) {
                val px = pixels[srcRow + x]
                val b = (px and 0xFF) * inv255
                val g = ((px ushr 8) and 0xFF) * inv255
                val r = ((px ushr 16) and 0xFF) * inv255
                val idx = dstRow + x
                tensor[idx] = (b - 0.485f) / 0.229f
                tensor[plane + idx] = (g - 0.456f) / 0.224f
                tensor[2 * plane + idx] = (r - 0.406f) / 0.225f
            }
        }

        val buf = ByteBuffer
            .allocateDirect(tensor.size * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        buf.put(tensor)
        buf.rewind()

        val inputTensor = OnnxTensor.createTensor(env, buf, longArrayOf(1L, 3L, padH.toLong(), padW.toLong()))
        return try {
            detSession.run(mapOf(ppOcrDetInput to inputTensor)).use { result ->
                val outTensor = result.get(0) as? OnnxTensor ?: return emptyList()
                val outBuf = outTensor.floatBuffer
                val outArr = FloatArray(outBuf.remaining())
                outBuf.get(outArr)
                DbNetPostProcess.extractDetBoxes(
                    probMap = outArr,
                    mapWidth = padW,
                    mapHeight = padH,
                    srcWidth = srcW,
                    srcHeight = srcH,
                    contentWidth = contentW,
                    contentHeight = contentH,
                )
            }
        } catch (_: Throwable) {
            emptyList()
        } finally {
            runCatching { inputTensor.close() }
        }
    }

    /**
     * 按旋转框拉平裁剪文字块：近正交框直接零插值裁剪；倾斜框通过仿射旋转拉成水平/正立竖排再识别。
     */
    private fun extractOrientedPatch(
        bitmap: Bitmap,
        detBox: OcrDetBox,
        srcW: Int,
        srcH: Int,
    ): Bitmap? {
        val box = detBox.aabb.clamped(srcW, srcH)
        if (box.width < 4 || box.height < 4) return null
        if (abs(detBox.angleDeg) < 4f) {
            return Bitmap.createBitmap(bitmap, box.left, box.top, box.width, box.height)
        }
        val outW: Int
        val outH: Int
        val deskewDeg: Float
        if (detBox.isVertical) {
            outW = detBox.minorLength.roundToInt().coerceIn(8, SCREEN_REC_MAX_WIDTH)
            outH = detBox.majorLength.roundToInt().coerceIn(8, SCREEN_REC_MAX_WIDTH)
            deskewDeg = if (detBox.angleDeg >= 0f) 90f - detBox.angleDeg else -90f - detBox.angleDeg
        } else {
            outW = detBox.majorLength.roundToInt().coerceIn(8, SCREEN_REC_MAX_WIDTH)
            outH = detBox.minorLength.roundToInt().coerceIn(8, SCREEN_REC_MAX_WIDTH)
            deskewDeg = -detBox.angleDeg
        }
        val bg = sampleCornerMedianColor(bitmap, box, srcW, srcH)
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(bg)
        val matrix = Matrix().apply {
            postTranslate(-detBox.centerX, -detBox.centerY)
            postRotate(deskewDeg)
            postTranslate(outW * 0.5f, outH * 0.5f)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(bitmap, matrix, paint)
        return out
    }

    private fun sampleCornerMedianColor(bitmap: Bitmap, box: OcrRect, srcW: Int, srcH: Int): Int {
        val x0 = box.left.coerceIn(0, srcW - 1)
        val x1 = (box.right - 1).coerceIn(0, srcW - 1)
        val y0 = box.top.coerceIn(0, srcH - 1)
        val y1 = (box.bottom - 1).coerceIn(0, srcH - 1)
        val c = intArrayOf(
            bitmap.getPixel(x0, y0),
            bitmap.getPixel(x1, y0),
            bitmap.getPixel(x0, y1),
            bitmap.getPixel(x1, y1),
        )
        val r = c.map { (it ushr 16) and 0xFF }.sorted()[2]
        val g = c.map { (it ushr 8) and 0xFF }.sorted()[2]
        val b = c.map { it and 0xFF }.sorted()[2]
        return Color.rgb(r, g, b)
    }

    /**
     * 竖排文本（如日漫/繁体竖排书）：
     * 1. 先按行墨水投影切出正立单字，横拼成一行送给 PP-OCRv5；
     * 2. 若置信度偏低，再尝试逆时针旋转 90° 识别（适配竖排旋转的英文/破折号等），取分更高者。
     */
    private fun runVerticalPatchRec(
        env: OrtEnvironment,
        recSession: OrtSession,
        dict: List<String>,
        crop: Bitmap,
    ): Pair<String, Float>? {
        val strip = verticalCropToHorizontalStrip(crop)
        val upright = if (strip != null) {
            try {
                runRecOnBitmap(env, recSession, dict, strip)
            } finally {
                strip.recycle()
            }
        } else {
            null
        }
        if (upright != null && upright.first.isNotBlank() && upright.second >= 0.72f) {
            return upright
        }
        val matrix = Matrix().apply { postRotate(-90f) }
        val rotated = Bitmap.createBitmap(crop, 0, 0, crop.width, crop.height, matrix, true)
        val rotRes = try {
            runRecOnBitmap(env, recSession, dict, rotated)
        } finally {
            if (rotated !== crop) rotated.recycle()
        }
        return when {
            upright == null || upright.first.isBlank() -> rotRes
            rotRes == null || rotRes.first.isBlank() -> upright
            rotRes.second > upright.second + 0.08f -> rotRes
            else -> upright
        }
    }

    /** 按墨水水平投影把一列正立竖排字拆成字格，横排拼接成高度 48 的水平图条。 */
    private fun verticalCropToHorizontalStrip(crop: Bitmap): Bitmap? {
        val w = crop.width
        val h = crop.height
        if (w <= 0 || h <= 0) return null
        val pixels = IntArray(w * h)
        crop.getPixels(pixels, 0, w, 0, 0, w, h)

        val border = ArrayList<Int>(2 * w + 2 * h)
        for (x in 0 until w) {
            border += pixels[x]
            border += pixels[(h - 1) * w + x]
        }
        for (y in 0 until h) {
            border += pixels[y * w]
            border += pixels[y * w + (w - 1)]
        }
        val bgR = border.map { (it ushr 16) and 0xFF }.sorted()[border.size / 2]
        val bgG = border.map { (it ushr 8) and 0xFF }.sorted()[border.size / 2]
        val bgB = border.map { it and 0xFF }.sorted()[border.size / 2]
        val bgColor = Color.rgb(bgR, bgG, bgB)

        val rowMax = IntArray(h)
        var minCol = w
        var maxCol = -1
        for (y in 0 until h) {
            val rowOff = y * w
            var maxDiff = 0
            for (x in 0 until w) {
                val px = pixels[rowOff + x]
                val dr = abs(((px ushr 16) and 0xFF) - bgR)
                val dg = abs(((px ushr 8) and 0xFF) - bgG)
                val db = abs((px and 0xFF) - bgB)
                val d = max(dr, max(dg, db))
                if (d > maxDiff) maxDiff = d
            }
            rowMax[y] = maxDiff
        }

        val sortedRow = rowMax.sortedArray()
        val baseline = sortedRow[(h * 0.15f).toInt().coerceIn(0, h - 1)]
        val thr = max(24, baseline + 22)

        for (y in 0 until h) {
            if (rowMax[y] <= thr) continue
            val rowOff = y * w
            for (x in 0 until w) {
                val px = pixels[rowOff + x]
                val d = max(
                    abs(((px ushr 16) and 0xFF) - bgR),
                    max(abs(((px ushr 8) and 0xFF) - bgG), abs((px and 0xFF) - bgB)),
                )
                if (d > thr) {
                    if (x < minCol) minCol = x
                    if (x > maxCol) maxCol = x
                }
            }
        }
        if (maxCol < minCol) return null
        val charW = max((maxCol - minCol + 1).toFloat(), w * 0.5f)

        val rawRuns = ArrayList<IntArray>()
        var inRun = false
        var start = 0
        for (y in 0 until h) {
            if (rowMax[y] > thr) {
                if (!inRun) {
                    inRun = true
                    start = y
                }
            } else if (inRun) {
                rawRuns += intArrayOf(start, y)
                inRun = false
            }
        }
        if (inRun) rawRuns += intArrayOf(start, h)

        // 合并属于同一个字内的上下断笔（如 こ / ご / ！ / ？ / 三）
        val merged = ArrayList<IntArray>()
        for (r in rawRuns) {
            if (r[1] - r[0] < 2) continue
            val prev = merged.lastOrNull()
            if (prev != null) {
                val gap = r[0] - prev[1]
                val combined = r[1] - prev[0]
                if (gap <= charW * 0.38f && combined <= charW * 1.15f) {
                    prev[1] = r[1]
                    continue
                }
            }
            merged += r
        }
        if (merged.isEmpty()) return null

        val slotH = HandwritingInk.IMAGE_HEIGHT
        val padY = 6
        val innerH = (slotH - 2 * padY).toFloat()

        data class GlyphTile(val src: Rect, val tw: Int, val th: Int, val advW: Int)
        val tiles = ArrayList<GlyphTile>()

        for (seg in merged) {
            val segH = seg[1] - seg[0]
            if (segH < 3) continue
            val nSplit = if (segH > charW * 1.45f) max(1, (segH / charW).roundToInt()) else 1
            for (k in 0 until nSplit) {
                val sy0 = (seg[0] + (k * segH) / nSplit - 1).coerceIn(0, h - 1)
                val sy1 = (seg[0] + ((k + 1) * segH) / nSplit + 1).coerceIn(sy0 + 1, h)
                var gx0 = w
                var gx1 = -1
                for (y in sy0 until sy1) {
                    val rowOff = y * w
                    for (x in 0 until w) {
                        val px = pixels[rowOff + x]
                        val d = max(
                            abs(((px ushr 16) and 0xFF) - bgR),
                            max(abs(((px ushr 8) and 0xFF) - bgG), abs((px and 0xFF) - bgB)),
                        )
                        if (d > thr) {
                            if (x < gx0) gx0 = x
                            if (x > gx1) gx1 = x
                        }
                    }
                }
                if (gx1 < gx0) continue
                val sx0 = (gx0 - 1).coerceAtLeast(0)
                val sx1 = (gx1 + 2).coerceAtMost(w)
                val sw = (sx1 - sx0).coerceAtLeast(1)
                val sh = (sy1 - sy0).coerceAtLeast(1)
                val scale = min(innerH / sh.toFloat(), innerH / sw.toFloat())
                val tw = (sw * scale).roundToInt().coerceAtLeast(4)
                val th = (sh * scale).roundToInt().coerceAtLeast(4)
                val advW = if (tw < innerH * 0.4f) {
                    max(tw + 6, (innerH * 0.45f).roundToInt())
                } else {
                    tw + 6
                }
                tiles += GlyphTile(Rect(sx0, sy0, sx1, sy1), tw, th, advW)
            }
        }
        if (tiles.isEmpty()) return null

        val totalW = (tiles.sumOf { it.advW } + 16).coerceIn(16, SCREEN_REC_MAX_WIDTH)
        val strip = Bitmap.createBitmap(totalW, slotH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(strip)
        canvas.drawColor(bgColor)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        var xCur = 8
        for (tile in tiles) {
            if (xCur + tile.advW > totalW) break
            val ox = xCur + (tile.advW - tile.tw) / 2
            val oy = (slotH - tile.th) / 2
            canvas.drawBitmap(crop, tile.src, Rect(ox, oy, ox + tile.tw, oy + tile.th), paint)
            xCur += tile.advW
        }
        return strip
    }

    private fun runRecOnBitmap(
        env: OrtEnvironment,
        recSession: OrtSession,
        dict: List<String>,
        source: Bitmap,
    ): Pair<String, Float>? {
        val recH = HandwritingInk.IMAGE_HEIGHT
        val recW = (source.width * recH.toFloat() / source.height.coerceAtLeast(1))
            .roundToInt()
            .coerceIn(16, SCREEN_REC_MAX_WIDTH)
        val resized = if (source.width != recW || source.height != recH) {
            Bitmap.createScaledBitmap(source, recW, recH, true)
        } else {
            source
        }
        val pixels = IntArray(recW * recH)
        resized.getPixels(pixels, 0, recW, 0, 0, recW, recH)
        if (resized !== source) resized.recycle()

        val plane = recW * recH
        val tensor = FloatArray(3 * plane)
        val inv127 = 1f / 127.5f
        for (i in 0 until plane) {
            val px = pixels[i]
            val b = (px and 0xFF) * inv127 - 1f
            val g = ((px ushr 8) and 0xFF) * inv127 - 1f
            val r = ((px ushr 16) and 0xFF) * inv127 - 1f
            tensor[i] = b
            tensor[plane + i] = g
            tensor[2 * plane + i] = r
        }

        val buf = ByteBuffer
            .allocateDirect(tensor.size * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        buf.put(tensor)
        buf.rewind()

        val inputTensor = OnnxTensor.createTensor(env, buf, longArrayOf(1L, 3L, recH.toLong(), recW.toLong()))
        return try {
            recSession.run(mapOf(ppOcrInput to inputTensor)).use { result ->
                val outTensor = result.get(0) as? OnnxTensor ?: return null
                val outShape = outTensor.info.shape
                if (outShape.size < 3) return null
                val timeSteps = outShape[1].toInt()
                val numClasses = outShape[2].toInt()
                val outBuf = outTensor.floatBuffer
                val probs = FloatArray(outBuf.remaining())
                outBuf.get(probs)
                CtcDecoder.decode(probs, timeSteps, numClasses, dict)
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { inputTensor.close() }
        }
    }

    private fun runModel(
        env: OrtEnvironment,
        current: OrtSession,
        strokes: List<InkStroke>,
    ): FloatArray? {
        val features = HandwritingInk.features(strokes)
        val mask = HandwritingInk.mask(strokes)
        val shape = longArrayOf(1L, HandwritingInk.FIXED_LEN.toLong(), HandwritingInk.FEATURE_DIM.toLong())
        val maskShape = longArrayOf(1L, HandwritingInk.FIXED_LEN.toLong())

        val dataBuffer = ByteBuffer
            .allocateDirect(features.size * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        dataBuffer.put(features)
        dataBuffer.rewind()

        val maskBuffer = ByteBuffer
            .allocateDirect(mask.size)
            .order(ByteOrder.nativeOrder())
        maskBuffer.put(mask)
        maskBuffer.rewind()

        val tensors = HashMap<String, OnnxTensor>(2)
        OnnxTensor.createTensor(env, dataBuffer, shape).let { tensors[dataInput] = it }
        maskInput?.let { name ->
            OnnxTensor.createTensor(env, maskBuffer, maskShape, OnnxJavaType.BOOL).let { tensors[name] = it }
        }
        return try {
            current.run(tensors).use { result ->
                val value = result.get(0).value
                when (value) {
                    is Array<*> -> value.firstOrNull() as? FloatArray
                    is FloatArray -> value
                    else -> null
                }
            }
        } finally {
            tensors.values.forEach { runCatching { it.close() } }
        }
    }

    /** 跑一次 PP-OCRv5 图像 CTC 推理，同时解出单字候选与整行多字候选。 */
    private fun runPpOcr(
        env: OrtEnvironment,
        strokes: List<InkStroke>,
        limit: Int,
    ): PpOcrOutput? {
        val current = ppOcrSession ?: return null
        val dict = ppOcrClasses
        if (dict.size <= 1) return null
        val image = HandwritingInk.renderImage(strokes) ?: return null
        val bounds = HandwritingInk.boundsOf(strokes) ?: return null
        val shape = longArrayOf(1L, 3L, image.height.toLong(), image.width.toLong())
        val dataBuffer = ByteBuffer
            .allocateDirect(image.tensor.size * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        dataBuffer.put(image.tensor)
        dataBuffer.rewind()

        val inputTensor = OnnxTensor.createTensor(env, dataBuffer, shape)
        return try {
            current.run(mapOf(ppOcrInput to inputTensor)).use { result ->
                val outTensor = result.get(0) as? OnnxTensor ?: return null
                val outShape = outTensor.info.shape
                if (outShape.size < 3) return null
                val timeSteps = outShape[1].toInt()
                val numClasses = outShape[2].toInt()
                if (timeSteps <= 0 || numClasses <= 1) return null
                val buf = outTensor.floatBuffer
                decodePpOcrBuffer(buf, timeSteps, numClasses, dict, bounds.width / bounds.height.coerceAtLeast(1f), limit)
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { inputTensor.close() }
        }
    }

    private fun decodePpOcrBuffer(
        buf: java.nio.FloatBuffer,
        timeSteps: Int,
        numClasses: Int,
        dict: List<String>,
        aspectRatio: Float,
        limit: Int,
    ): PpOcrOutput {
        val validClasses = minOf(numClasses, dict.size)
        val charMax = HashMap<Int, Float>(64)
        // 每个时间步保留前几名非 blank 的汉字类，供多字峰值切分与单字汇聚共用
        val stepTop = ArrayList<List<Pair<Int, Float>>>(timeSteps)
        val stepBlank = FloatArray(timeSteps)

        for (t in 0 until timeSteps) {
            val base = t * numClasses
            stepBlank[t] = buf.get(base)
            var best1 = -1; var score1 = 0.005f
            var best2 = -1; var score2 = 0.005f
            var best3 = -1; var score3 = 0.005f
            var best4 = -1; var score4 = 0.005f
            for (c in 1 until validClasses) {
                val p = buf.get(base + c)
                if (p <= score4) continue
                val tok = dict[c]
                if (!isAllowedPpOcrToken(tok)) continue
                val adjP = if (isHanzi(tok)) p else p * NON_HANZI_PRIOR
                val prevMax = charMax[c] ?: 0f
                if (adjP > prevMax) charMax[c] = adjP
                when {
                    p > score1 -> {
                        best4 = best3; score4 = score3
                        best3 = best2; score3 = score2
                        best2 = best1; score2 = score1
                        best1 = c; score1 = p
                    }
                    p > score2 -> {
                        best4 = best3; score4 = score3
                        best3 = best2; score3 = score2
                        best2 = c; score2 = p
                    }
                    p > score3 -> {
                        best4 = best3; score4 = score3
                        best3 = c; score3 = p
                    }
                    else -> {
                        best4 = c; score4 = p
                    }
                }
            }
            val list = ArrayList<Pair<Int, Float>>(4)
            if (best1 > 0) list += best1 to score1
            if (best2 > 0) list += best2 to score2
            if (best3 > 0) list += best3 to score3
            if (best4 > 0) list += best4 to score4
            stepTop += list
        }

        val singles = charMax.entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { (idx, score) -> dict[idx] to score }

        // 多字连写峰值检测：时间轴上出现多个被 blank 隔开的字符峰，且书写宽度达到多字比例
        val peaks = ArrayList<MutableList<Int>>()
        var currentPeak = ArrayList<Int>()
        for (t in 0 until timeSteps) {
            val top = stepTop[t].firstOrNull()
            if (stepBlank[t] < 0.85f && top != null && top.second >= 0.06f) {
                currentPeak += t
            } else if (currentPeak.isNotEmpty()) {
                peaks += currentPeak
                currentPeak = ArrayList()
            }
        }
        if (currentPeak.isNotEmpty()) peaks += currentPeak

        // 合并相邻且首选相同的峰（CTC 重复字符折叠）
        val collapsedPeaks = ArrayList<List<Int>>(peaks.size)
        for (peak in peaks) {
            val headChar = peak.mapNotNull { stepTop[it].firstOrNull() }.maxByOrNull { it.second }?.first ?: -1
            val prevPeak = collapsedPeaks.lastOrNull()
            val prevChar = prevPeak?.mapNotNull { stepTop[it].firstOrNull() }?.maxByOrNull { it.second }?.first ?: -2
            if (prevPeak != null && headChar == prevChar && headChar > 0) {
                collapsedPeaks[collapsedPeaks.lastIndex] = prevPeak + peak
            } else {
                collapsedPeaks += peak
            }
        }

        val multiPhrases = if (collapsedPeaks.size in 2..HandwritingSegmenter.MAX_SEGMENTS && aspectRatio >= 1.25f) {
            val segments = collapsedPeaks.map { steps ->
                val localMax = HashMap<Int, Float>()
                for (t in steps) {
                    for ((cls, p) in stepTop[t]) {
                        val old = localMax[cls] ?: 0f
                        if (p > old) localMax[cls] = p
                    }
                }
                localMax.entries
                    .sortedByDescending { it.value }
                    .take(4)
                    .map { (cls, p) -> HandwritingCandidate(dict[cls], p) }
            }
            val scoredPhrases = HandwritingPhrases.assembleScored(segments, limit = limit)
            val segCount = segments.size.coerceAtLeast(1).toDouble()
            scoredPhrases.map { phrase ->
                val avgProb = exp(phrase.score / segCount).toFloat().coerceIn(0.05f, 1f)
                phrase.text to avgProb
            }
        } else {
            emptyList()
        }

        return PpOcrOutput(singleChars = singles, multiPhrases = multiPhrases, aspectRatio = aspectRatio)
    }

    /** softmax 之后在汉字类里取 topK；概率按从高到低排，同一个字只留一条。 */
    private fun topCandidatePairs(logits: FloatArray, topK: Int): List<Pair<String, Float>> {
        val classes = classes
        if (classes.isEmpty() || logits.isEmpty()) return emptyList()
        var max = Float.NEGATIVE_INFINITY
        for (value in logits) if (value > max) max = value
        var sum = 0.0
        val exps = DoubleArray(logits.size)
        for (index in logits.indices) {
            val value = exp((logits[index] - max).toDouble())
            exps[index] = value
            sum += value
        }
        if (sum <= 0.0) return emptyList()
        val picked = ArrayList<Pair<String, Float>>(topK)
        val seen = HashSet<String>()
        val ranked = IntArray(classes.size) { it }
            .filter { index -> index < logits.size && isHanzi(classes[index]) }
            .sortedByDescending { index -> exps[index] }
        for (index in ranked) {
            val text = classes[index]
            if (!seen.add(text)) continue
            picked += text to (exps[index] / sum).toFloat()
            if (picked.size >= topK) break
        }
        return picked
    }

    /** 每个候选三个串：「字、分数、标记」；标记 0 普通、1 生僻字模板、2 用户学过。 */
    private fun encodeCandidates(picked: List<Pair<String, Float>>): Array<String> {
        if (picked.isEmpty()) return emptyArray()
        val result = ArrayList<String>(picked.size * 3)
        for ((text, score) in picked) {
            result += text
            result += score.toString()
            result += "0"
        }
        return result.toTypedArray()
    }

    private fun strokesOf(xs: FloatArray, ys: FloatArray, counts: IntArray): List<InkStroke> {
        if (xs.isEmpty() || ys.isEmpty() || counts.isEmpty()) return emptyList()
        val total = minOf(xs.size, ys.size)
        val strokes = ArrayList<InkStroke>(counts.size)
        var cursor = 0
        for (count in counts) {
            if (count <= 0 || cursor >= total) continue
            val points = ArrayList<InkPoint>(count)
            for (step in 0 until count) {
                if (cursor >= total) break
                points += InkPoint(x = xs[cursor], y = ys[cursor], timeMs = 0L)
                cursor++
            }
            if (points.isNotEmpty()) strokes += InkStroke(points)
        }
        return strokes
    }

    /** 读生僻字模板；元信息里的模型 sha 与当前模型对不上就不用（模板只配得上一份模型）。 */
    private fun loadRareTemplates(modelFile: java.io.File, sha: String) {
        rareTemplates = null
        runCatching {
            val meta = JSONObject(
                context.assets.open(HandwritingAssets.RARE_META_ASSET).use { it.readBytes().decodeToString() },
            )
            val expected = meta.optString("model_sha256", "")
            if (expected.isNotEmpty() && expected != sha) {
                android.util.Log.w("HandwritingInference", "生僻字模板与模型不匹配，跳过")
                return
            }
            val keep = meta.optInt("n", RareHandwritingTemplates.KEEP)
            val labels = meta.optString("labels", "")
            val bin = context.assets.open(HandwritingAssets.RARE_BIN_ASSET).use { it.readBytes() }
            rareTemplates = RareHandwritingTemplates.decode(labels, keep, bin)
        }
    }

    /** 用户学过的字：同一份笔迹特征够像就优先出它。 */
    private fun learnedMatches(logits: FloatArray): List<Pair<String, Float>> {
        val templates = userTemplates ?: return emptyList()
        if (templates.count == 0) return emptyList()
        val query = HandwritingFeatures.templateEntries(topRaw(logits, RareHandwritingTemplates.QUERY_TOP))
        return templates.match(query, USER_MATCH_LIMIT, UserHandwritingTemplates.MIN_SIMILARITY)
    }

    /**
     * 把这一笔收成 [word] 的模板；只收单字，模型没准备好时什么也不做。
     */
    @Synchronized
    fun learn(xs: FloatArray, ys: FloatArray, counts: IntArray, word: String): Boolean {
        val current = session ?: return false
        val env = environment ?: return false
        if (word.length != 1) return false
        val strokes = strokesOf(xs, ys, counts)
        if (strokes.isEmpty()) return false
        val logits = runModel(env, current, strokes) ?: return false
        val entries = HandwritingFeatures.templateEntries(topRaw(logits, RareHandwritingTemplates.QUERY_TOP))
        if (entries.isEmpty()) return false
        val templates = userTemplates ?: UserHandwritingTemplates.empty().also { userTemplates = it }
        templates.add(word, entries)
        saveUserTemplates()
        return true
    }

    /** 删掉某个字的模板（[word] 为空表示全清）。 */
    @Synchronized
    fun forget(word: String): Boolean {
        val templates = userTemplates ?: return false
        if (!templates.remove(word)) return false
        saveUserTemplates()
        return true
    }

    /** 用户模板存 filesDir：首行是它对的那份模型的 sha，换模型后整表作废。 */
    private fun userTemplateFile() = java.io.File(java.io.File(context.filesDir, "handwriting"), "user_templates.tsv")

    private fun loadUserTemplates(sha: String) {
        userTemplateSha = sha
        userTemplates = runCatching { readUserTemplates(sha) }
            .getOrDefault(UserHandwritingTemplates.empty())
    }

    private fun readUserTemplates(sha: String): UserHandwritingTemplates {
        val file = userTemplateFile()
        if (!file.isFile) return UserHandwritingTemplates.empty()
        val lines = file.readLines()
        val head = lines.firstOrNull().orEmpty()
        if (head.startsWith("#") && head.removePrefix("#").trim() != sha) {
            return UserHandwritingTemplates.empty()
        }
        val body = if (head.startsWith("#")) lines.drop(1) else lines
        return UserHandwritingTemplates.parse(body.joinToString("\n"))
    }

    private fun saveUserTemplates() {
        runCatching {
            val file = userTemplateFile()
            file.parentFile?.mkdirs()
            val temp = java.io.File(file.parentFile, file.name + ".tmp")
            temp.writeText("#" + userTemplateSha + "\n" + (userTemplates?.serialize().orEmpty()))
            if (!temp.renameTo(file)) temp.delete()
        }
    }

    /** 生僻字候选：模型字表外的字按模板余弦匹配补出来，分数是 0.5 × 余弦²。 */
    private fun rareMatches(logits: FloatArray): List<Pair<String, Float>> {
        val templates = rareTemplates ?: return emptyList()
        val raw = topRaw(logits, RareHandwritingTemplates.QUERY_TOP)
        return templates
            .match(raw, RARE_QUERY_LIMIT, RARE_MIN_SIMILARITY)
            .map { (text, similarity) -> text to (RARE_WEIGHT * similarity * similarity) }
    }

    /** 全类 softmax 的前 [limit] 项（类序号 + 概率）：模板要用原始类号，不能滤汉字也不能去重。 */
    private fun topRaw(logits: FloatArray, limit: Int): List<Pair<Int, Float>> {
        if (logits.isEmpty()) return emptyList()
        var max = Float.NEGATIVE_INFINITY
        for (value in logits) if (value > max) max = value
        var sum = 0.0
        val exps = DoubleArray(logits.size)
        for (index in logits.indices) {
            val value = exp((logits[index] - max).toDouble())
            exps[index] = value
            sum += value
        }
        if (sum <= 0.0) return emptyList()
        return logits.indices
            .sortedByDescending { exps[it] }
            .take(limit)
            .map { it to (exps[it] / sum).toFloat() }
    }

    private fun sha256(file: java.io.File): String = runCatching {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrDefault("")

    /** 认 CJK 统一表意文字基本区与扩展 A 区。 */
    private fun isHanzi(text: String): Boolean =
        text.length == 1 && (text[0] in HANZI_FIRST..HANZI_LAST || text[0] in EXT_A_FIRST..EXT_A_LAST)

    /** PP-OCRv5 手写支持汉字 + ASCII 数字/字母 + 常用中英文标点（排除句点以兼容 AIDL 过滤规则）。 */
    private fun isAllowedPpOcrToken(text: String): Boolean {
        if (text.length != 1) return false
        val ch = text[0]
        if (isHanzi(text)) return true
        if (ch in '0'..'9' || ch in 'A'..'Z' || ch in 'a'..'z') return true
        return ch in ALLOWED_HANDWRITING_PUNCT
    }

    /** 温度校准对数几率映射：`sigmoid(logOdds(p) / temp)`，用于双模概率对齐。 */
    private fun calibratedProb(prob: Float, temperature: Float): Float {
        val p = prob.coerceIn(1e-4f, 0.9999f).toDouble()
        val logit = ln(p / (1.0 - p)) / temperature.toDouble()
        return (1.0 / (1.0 + exp(-logit))).toFloat()
    }

    private companion object {
        const val INTRA_OP_THREADS = 2
        const val MAX_TOP_K = 50

        /** 双模对数几率校准参数与共识加成。 */
        const val OCHW_TEMP = 1.35f
        const val PPOCR_TEMP = 1.10f
        const val OCHW_CAL_WEIGHT = 0.55f
        const val PPOCR_CAL_WEIGHT = 0.45f
        const val CONSENSUS_BOOST = 1.18f

        /** 非汉字单字（数字/字母/标点）在孤立场景下相对汉字的轻先验系数，避免孤立「一」误成「1」。 */
        const val NON_HANZI_PRIOR = 0.85f

        /** OchwPro 单字首选分低于此阈值或 PP-OCRv5 多字置信度高且宽高比明显时，把整行多字候选置前。 */
        const val MULTI_CHAR_OCHW_CEILING = 0.42f
        const val MULTI_CHAR_PPOCR_PROMOTE_SCORE = 0.78f
        const val MULTI_CHAR_PROMOTE_ASPECT = 1.40f

        const val ALLOWED_HANDWRITING_PUNCT = "，。？！、：；,?!+-*/=@#%&()（）"

        /** 生僻字最多取几条候选、余弦门限与插入权重。 */
        const val RARE_QUERY_LIMIT = 8
        /** 一次最多补几个用户学过的字。 */
        const val USER_MATCH_LIMIT = 3
        const val RARE_MIN_SIMILARITY = 0.64f
        const val RARE_WEIGHT = 0.5f
        const val EXT_A_FIRST = '㐀'
        const val EXT_A_LAST = '䶿'
        const val HANZI_FIRST = '一'
        const val HANZI_LAST = '鿿'

        const val SCREEN_DET_MAX_SIDE = 1920
        const val SCREEN_REC_MAX_WIDTH = 1600
        const val SCREEN_MIN_SCORE = 0.35f
    }
}
