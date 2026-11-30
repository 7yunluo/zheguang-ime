package dev.yunluo.zheguang.speech

import android.content.Context
import java.io.File

/** 本地语音识别引擎模式。 */
enum class SpeechEngineMode(val code: String, val label: String, val summary: String) {
    XASR_STREAMING(
        code = "xasr_streaming",
        label = "X-ASR 流式",
        summary = "边说边出字，自带中英标点并支持联系人/词库热词加权（约 128 MB，推荐）",
    ),
    XASR(
        code = "xasr",
        label = "X-ASR 非流式",
        summary = "停顿或松手后整句精校并带标点，支持联系人/词库热词（约 130 MB）",
    ),
    SENSEVOICE(
        code = "sensevoice",
        label = "SenseVoice",
        summary = "支持中英粤日韩并自带标点，停顿或松手出字（约 228 MB）",
    ),
    DOLPHIN(
        code = "dolphin",
        label = "Dolphin 多方言",
        summary = "支持 22 种中国方言与多语识别，停顿或松手出字（约 250 MB）",
    ),
    TWO_PASS(
        code = "two_pass",
        label = "双模型精校",
        summary = "说话时 X-ASR 流式实时出字，停顿或松手后由离线模型二次精校定稿",
    ),
    ONLINE_API(
        code = "online_api",
        label = "在线 API",
        summary = "通过配置的在线语音识别接口转写，无需下载离线模型",
    ),
    ;

    companion object {
        val DEFAULT = XASR_STREAMING

        fun of(code: String?): SpeechEngineMode = entries.firstOrNull { it.code == code } ?: DEFAULT
    }
}

/** 单个模型文件声明（含主链接、镜像与 SHA-256 校验）。 */
data class SpeechModelFile(
    val fileName: String,
    val urls: List<String>,
    val sha256: String,
    val expectedBytes: Long,
)

/** 离线语音模型描述。 */
data class SpeechModelSpec(
    val id: String,
    val name: String,
    val description: String,
    val sizeLabel: String,
    val files: List<SpeechModelFile>,
    val archiveUrls: List<String> = emptyList(),
    val archiveSha256: String = "",
    val archiveExpectedBytes: Long = 0L,
)

/** 离线语音模型目录与本地就绪检查。 */
object SpeechModelCatalog {

    const val MODEL_SENSEVOICE = "sensevoice-multilingual-int8"
    const val MODEL_XASR = "xasr-zh-en-punct-int8"
    const val MODEL_XASR_STREAMING = "xasr-streaming-zh-en-punct-int8"
    const val MODEL_DOLPHIN = "dolphin-small-ctc-multi-lang-int8"
    const val MODEL_PUNCTUATION = "punct-ct-transformer-zh-en-int8"
    const val MODEL_DPDFNET2 = "denoise-dpdfnet2"

    private const val CYIME_RELEASE = "https://github.com/Cyletix/CyIME/releases/download/models/"
    private const val CYIME_MODELSCOPE = "https://www.modelscope.cn/models/Cyletix/cyime-model/resolve/master/"
    private const val SHERPA_ASR_RELEASE = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/"
    private const val SHERPA_PUNCT_RELEASE = "https://github.com/k2-fsa/sherpa-onnx/releases/download/punctuation-models/"
    private const val SHERPA_ENHANCE_RELEASE = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speech-enhancement-models/"
    private const val DOLPHIN_MODELSCOPE =
        "https://www.modelscope.cn/models/csukuangfj/sherpa-onnx-dolphin-small-ctc-multi-lang-int8-2025-04-02/resolve/master/"
    private const val DOLPHIN_HF_MIRROR =
        "https://hf-mirror.com/csukuangfj/sherpa-onnx-dolphin-small-ctc-multi-lang-int8-2025-04-02/resolve/main/"

    private fun githubWithMirrors(url: String): List<String> = listOf(
        "https://gh-proxy.com/$url",
        url,
    )

    val senseVoice = SpeechModelSpec(
        id = MODEL_SENSEVOICE,
        name = "SenseVoice",
        description = "中、英、粤、日、韩多语识别，自带标点",
        sizeLabel = "228 MB",
        files = listOf(
            SpeechModelFile(
                fileName = "model.int8.onnx",
                urls = listOf(
                    CYIME_MODELSCOPE + "sensevoice-multilingual-int8-2365baeacb50-model.int8.onnx",
                    "https://hf-mirror.com/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07/model.int8.onnx",
                    "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07/model.int8.onnx",
                    CYIME_RELEASE + "sensevoice-multilingual-int8-2365baeacb50-model.int8.onnx",
                ),
                sha256 = "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51",
                expectedBytes = 239_233_841L,
            ),
            SpeechModelFile(
                fileName = "tokens.txt",
                urls = listOf(
                    CYIME_MODELSCOPE + "sensevoice-multilingual-int8-2365baeacb50-tokens.txt",
                    "https://hf-mirror.com/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07/tokens.txt",
                    "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07/tokens.txt",
                    CYIME_RELEASE + "sensevoice-multilingual-int8-2365baeacb50-tokens.txt",
                ),
                sha256 = "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc",
                expectedBytes = 315_894L,
            ),
        ),
    )

    val xasr = SpeechModelSpec(
        id = MODEL_XASR,
        name = "X-ASR 非流式",
        description = "松手后整句精校，自带中英标点与热词",
        sizeLabel = "130 MB",
        archiveUrls = listOf(
            CYIME_MODELSCOPE + "sherpa-onnx-x-asr-zipformer-transducer-zh-en-punct-int8-2026-06-03.tar.bz2",
            SHERPA_ASR_RELEASE + "sherpa-onnx-x-asr-zipformer-transducer-zh-en-punct-int8-2026-06-03.tar.bz2",
        ),
        archiveSha256 = "5d02c36d7b44e886b7c8f0d8e051f8713acab96c264bb6ef9e718be39a6a2224",
        archiveExpectedBytes = 136_396_739L,
        files = listOf(
            SpeechModelFile("encoder-epoch-99-avg-1.int8.onnx", emptyList(), "", 161_015_713L),
            SpeechModelFile("decoder-epoch-99-avg-1.onnx", emptyList(), "", 11_309_084L),
            SpeechModelFile("joiner-epoch-99-avg-1.int8.onnx", emptyList(), "", 2_581_422L),
            SpeechModelFile("tokens.txt", emptyList(), "", 58_806L),
        ),
    )

    val xasrStreaming = SpeechModelSpec(
        id = MODEL_XASR_STREAMING,
        name = "X-ASR 流式",
        description = "边说边出字，自带中英标点与热词",
        sizeLabel = "128 MB",
        archiveUrls = githubWithMirrors(
            SHERPA_ASR_RELEASE + "sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05.tar.bz2",
        ),
        archiveSha256 = "fa5f63d618e5a01526e275a358bb7772e403f84808a4769fba52cffd8160bf74",
        archiveExpectedBytes = 133_895_136L,
        files = listOf(
            SpeechModelFile("encoder.int8.onnx", emptyList(), "", 155_278_641L),
            SpeechModelFile("decoder.onnx", emptyList(), "", 11_309_084L),
            SpeechModelFile("joiner.int8.onnx", emptyList(), "", 2_581_422L),
            SpeechModelFile("tokens.txt", emptyList(), "", 58_806L),
        ),
    )

    val dolphin = SpeechModelSpec(
        id = MODEL_DOLPHIN,
        name = "Dolphin 多方言",
        description = "支持 22 种中国方言与多语识别，CTC 推理快（可配合标点模型）",
        sizeLabel = "250 MB",
        files = listOf(
            SpeechModelFile(
                fileName = "model.int8.onnx",
                urls = listOf(
                    DOLPHIN_MODELSCOPE + "model.int8.onnx",
                    DOLPHIN_HF_MIRROR + "model.int8.onnx",
                ),
                sha256 = "",
                expectedBytes = 0L,
            ),
            SpeechModelFile(
                fileName = "tokens.txt",
                urls = listOf(
                    DOLPHIN_MODELSCOPE + "tokens.txt",
                    DOLPHIN_HF_MIRROR + "tokens.txt",
                ),
                sha256 = "",
                expectedBytes = 0L,
            ),
        ),
    )

    val punctuation = SpeechModelSpec(
        id = MODEL_PUNCTUATION,
        name = "中英标点模型",
        description = "可选标点恢复（CT-Transformer），为 Dolphin 等无标点模型自动加标点",
        sizeLabel = "62 MB",
        archiveUrls = githubWithMirrors(
            SHERPA_PUNCT_RELEASE + "sherpa-onnx-punct-ct-transformer-zh-en-vocab272727-2024-04-12-int8.tar.bz2",
        ),
        files = listOf(
            SpeechModelFile("model.int8.onnx", emptyList(), "", 0L),
        ),
    )

    val dpdfnet2 = SpeechModelSpec(
        id = MODEL_DPDFNET2,
        name = "DPDFNet 2",
        description = "可选增强降噪，装好自动替换内置的 GTCRN",
        sizeLabel = "9.8 MB",
        files = listOf(
            SpeechModelFile(
                fileName = "dpdfnet2.onnx",
                urls = githubWithMirrors(SHERPA_ENHANCE_RELEASE + "dpdfnet2.onnx"),
                sha256 = "ce35d6025fc71df0ef10d1540e1b7916837bbfe5f6896deb744508d2cad487a9",
                expectedBytes = 10_249_356L,
            ),
        ),
    )

    val all: List<SpeechModelSpec> = listOf(xasrStreaming, xasr, senseVoice, dolphin, punctuation, dpdfnet2)

    fun find(id: String): SpeechModelSpec? = all.firstOrNull { it.id == id }

    fun rootDir(context: Context): File = File(context.filesDir, "speech/models")

    fun modelDir(context: Context, modelId: String): File = File(rootDir(context), modelId)

    fun isModelReady(context: Context, modelId: String): Boolean {
        val spec = find(modelId) ?: return false
        val dir = modelDir(context, modelId)
        return spec.files.all { file ->
            val f = File(dir, file.fileName)
            if (file.expectedBytes > 0L) {
                f.isFile && f.length() == file.expectedBytes
            } else {
                f.isFile && f.length() > 0L
            }
        }
    }

    /** 根据当前所选模式和本地已下载模型（或在线 API 就绪状态），解析实际可运行的模式；不可用时返回 null。 */
    fun resolveRunnableMode(
        context: Context,
        preferred: SpeechEngineMode,
        onlineReady: Boolean = false,
    ): SpeechEngineMode? {
        if (preferred == SpeechEngineMode.ONLINE_API) {
            return if (onlineReady) SpeechEngineMode.ONLINE_API else null
        }
        val hasXasrStreaming = isModelReady(context, MODEL_XASR_STREAMING)
        val hasSense = isModelReady(context, MODEL_SENSEVOICE)
        val hasXasr = isModelReady(context, MODEL_XASR)
        val hasDolphin = isModelReady(context, MODEL_DOLPHIN)
        val hasOffline = hasXasr || hasSense || hasDolphin
        return when (preferred) {
            SpeechEngineMode.ONLINE_API -> null
            SpeechEngineMode.XASR_STREAMING -> when {
                hasXasrStreaming -> SpeechEngineMode.XASR_STREAMING
                hasXasr -> SpeechEngineMode.XASR
                hasSense -> SpeechEngineMode.SENSEVOICE
                hasDolphin -> SpeechEngineMode.DOLPHIN
                else -> null
            }

            SpeechEngineMode.SENSEVOICE -> when {
                hasSense -> SpeechEngineMode.SENSEVOICE
                hasXasrStreaming -> SpeechEngineMode.XASR_STREAMING
                hasXasr -> SpeechEngineMode.XASR
                hasDolphin -> SpeechEngineMode.DOLPHIN
                else -> null
            }

            SpeechEngineMode.XASR -> when {
                hasXasr -> SpeechEngineMode.XASR
                hasXasrStreaming -> SpeechEngineMode.XASR_STREAMING
                hasSense -> SpeechEngineMode.SENSEVOICE
                hasDolphin -> SpeechEngineMode.DOLPHIN
                else -> null
            }

            SpeechEngineMode.DOLPHIN -> when {
                hasDolphin -> SpeechEngineMode.DOLPHIN
                hasXasrStreaming -> SpeechEngineMode.XASR_STREAMING
                hasXasr -> SpeechEngineMode.XASR
                hasSense -> SpeechEngineMode.SENSEVOICE
                else -> null
            }

            SpeechEngineMode.TWO_PASS -> when {
                hasXasrStreaming && hasOffline -> SpeechEngineMode.TWO_PASS
                hasXasrStreaming -> SpeechEngineMode.XASR_STREAMING
                hasXasr -> SpeechEngineMode.XASR
                hasSense -> SpeechEngineMode.SENSEVOICE
                hasDolphin -> SpeechEngineMode.DOLPHIN
                else -> null
            }
        }
    }

    fun deleteModel(context: Context, modelId: String) {
        modelDir(context, modelId).deleteRecursively()
    }
}
