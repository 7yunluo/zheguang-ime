// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.File

/** 「猜你想打」端侧 ONNX 模型常量、目录与镜像配置。 */
object SentenceGuessModels {

    /** 独立于 `files/rime/` 的持久化目录，避免词库升级或 RimeAssets 重置误删已下载模型。 */
    const val STORAGE_RELATIVE_DIR = "guess/models"

    /** 主模型文件名（INT8 量化 MacBERT4CSC ONNX）。 */
    const val MODEL_FILE_NAME = "macbert4csc-int8.onnx"

    /** BERT 词表文件名。 */
    const val VOCAB_FILE_NAME = "vocab.txt"

    /** 可选 QiDeBERTa-CSC 模型文件名（若用户手动放入或未来切换，推理端自动优先加载）。 */
    const val QIDEBERTA_MODEL_FILE_NAME = "qideberta-csc-int8.onnx"
    const val QIDEBERTA_VOCAB_FILE_NAME = "qideberta-vocab.txt"

    /** 阶段二现代中文整句重排模型文件名（msime 25M uint8 ORT）。 */
    const val RERANKER_MODEL_FILE_NAME = "lm_step.ort"
    const val RERANKER_VOCAB_FILE_NAME = "rerank-vocab.json"
    const val RERANKER_CONFIG_FILE_NAME = "rerank-model.json"

    /** 模型最小合法体积（20 MB，拦截 HTML 错误页与截断文件，同时兼容未来更轻的蒸馏版）。 */
    const val MODEL_MIN_BYTES = 20L * 1024 * 1024

    /** 默认 INT8 模型近似体积（约 98.3 MB）。 */
    const val MODEL_APPROX_BYTES = 103_079_215L

    /** 词表最小合法体积（10 KB）。 */
    const val VOCAB_MIN_BYTES = 10L * 1024

    /** 词表近似体积（约 110 KB）。 */
    const val VOCAB_APPROX_BYTES = 112_640L

    /** 重排模型最小合法体积（4 MB，同时兼容 8M 与 25M 档位）。 */
    const val RERANKER_MIN_BYTES = 4L * 1024 * 1024

    /** 默认 25M 重排模型近似体积（约 29.4 MiB / 30.8 MB）。 */
    const val RERANKER_APPROX_BYTES = 30_834_960L

    /** 重排词表最小合法体积（8 KB）。 */
    const val RERANKER_VOCAB_MIN_BYTES = 8L * 1024

    /** 智能预测只需下载纠错模型与词表，重排模型已内置。 */
    const val TOTAL_APPROX_BYTES = MODEL_APPROX_BYTES + VOCAB_APPROX_BYTES
    const val REQUIRED_FREE_BYTES = 160L * 1024 * 1024

    /** 最少达到几个音节/汉字后才在停顿时触发预测。 */
    const val MIN_SYLLABLES = 2

    /** 单次送入模型的最大候选字数。 */
    const val MAX_CANDIDATE_CHARS = 48

    /** 附带的光标前文最大汉字数（CSC 编码器用 16 字，重排器支持 64 字多行上文）。 */
    const val MAX_CONTEXT_CHARS = 16
    const val RERANKER_MAX_CONTEXT_CHARS = 64

    /** 输入停顿防抖时长（毫秒）。 */
    const val DEBOUNCE_MS = 200L

    /** 开源协议声明（双模型均为 Apache-2.0）。 */
    const val MODEL_LICENSE = "Apache-2.0 · MacBERT4CSC + msime/pinyin-ime-keystroke-reranker-25M"

    private const val MODEL_HF_MIRROR =
        "https://hf-mirror.com/Xenova/macbert4csc-base-chinese/resolve/main/onnx/model_quantized.onnx"
    private const val MODEL_HF_ORIGIN =
        "https://huggingface.co/Xenova/macbert4csc-base-chinese/resolve/main/onnx/model_quantized.onnx"

    private const val VOCAB_HF_MIRROR =
        "https://hf-mirror.com/Xenova/macbert4csc-base-chinese/resolve/main/vocab.txt"
    private const val VOCAB_HF_ORIGIN =
        "https://huggingface.co/Xenova/macbert4csc-base-chinese/resolve/main/vocab.txt"

    /** 主模型下载镜像（优先国内镜像，均支持 HTTP Range 断点续传）。 */
    val MODEL_URLS: List<String> = listOf(MODEL_HF_MIRROR, MODEL_HF_ORIGIN)

    /** 词表下载镜像。 */
    val VOCAB_URLS: List<String> = listOf(VOCAB_HF_MIRROR, VOCAB_HF_ORIGIN)

    /** 在 [dir] 中解析当前生效的 CSC 模型与词表对（优先 QiDeBERTa-CSC，其次 MacBERT4CSC）。 */
    fun resolveActiveCscPair(dir: File): Pair<File, File>? {
        val qiModel = File(dir, QIDEBERTA_MODEL_FILE_NAME)
        val qiVocab = File(dir, QIDEBERTA_VOCAB_FILE_NAME)
        if (OnnxHeaderValidator.isValidFile(qiModel) && BertVocab.isValidFile(qiVocab)) {
            return qiModel to qiVocab
        }
        val macModel = File(dir, MODEL_FILE_NAME)
        val macVocab = File(dir, VOCAB_FILE_NAME)
        if (OnnxHeaderValidator.isValidFile(macModel) && BertVocab.isValidFile(macVocab)) {
            return macModel to macVocab
        }
        return null
    }

    /** 在 [dir] 中解析重排模型（`lm_step.ort` + `rerank-vocab.json`/`vocab.json` + 可选配置）。 */
    fun resolveRerankerFiles(dir: File): Triple<File, File, File?>? {
        val ort = File(dir, RERANKER_MODEL_FILE_NAME)
        if (!OrtHeaderValidator.isValidFile(ort)) return null
        val vocab = File(dir, RERANKER_VOCAB_FILE_NAME).takeIf { RerankerVocab.isValidFile(it) }
            ?: File(dir, "vocab.json").takeIf { RerankerVocab.isValidFile(it) }
            ?: return null
        val config = File(dir, RERANKER_CONFIG_FILE_NAME).takeIf { it.isFile }
            ?: File(dir, "model.json").takeIf { it.isFile }
        return Triple(ort, vocab, config)
    }
}

/**
 * 校验 ONNX ModelProto 二进制前缀：
 *
 * 读取前若干字节按 Protobuf wire format 扫描，拦截 HTML/JSON 错误页或损坏文件，
 * 并确认能读到合法的 `ir_version`（field 1, varint 1..100）或合法 ONNX 顶层字段序列。
 * 与 C++ `isValidOnnxHeader`、Rust `is_valid_onnx_header` 保持字节级一致。
 */
object OnnxHeaderValidator {

    const val HEADER_BYTES = 512

    fun isValid(header: ByteArray, fileSize: Long, minBytes: Long = SentenceGuessModels.MODEL_MIN_BYTES): Boolean {
        if (fileSize < minBytes || header.size < 16) return false
        val first = header[0].toInt() and 0xFF
        // 快速拦截 HTML / JSON / 纯文本错误页
        if (first == '<'.code || first == '{'.code || first == '['.code || first == ' '.code ||
            first == '\n'.code || first == '\r'.code || first == '\t'.code
        ) {
            return false
        }
        var offset = 0
        var validFields = 0
        var sawIrVersion = false
        while (offset < header.size && validFields < 16) {
            val tagPair = readVarint(header, offset) ?: break
            val tag = tagPair.first
            offset = tagPair.second
            if (tag == 0L) return false
            val fieldNumber = tag ushr 3
            val wireType = (tag and 0x07L).toInt()
            // ONNX ModelProto 顶层字段号分布在 1..20（ir_version=1, producer_name=2, ..., graph=7, opset_import=8, ...）
            if (fieldNumber < 1L || fieldNumber > 32L) return false
            when (wireType) {
                0 -> { // varint
                    val valPair = readVarint(header, offset) ?: break
                    val value = valPair.first
                    offset = valPair.second
                    if (fieldNumber == 1L) {
                        if (value < 1L || value > 100L) return false
                        sawIrVersion = true
                    }
                    validFields++
                }
                1 -> { // 64-bit
                    if (offset + 8 > header.size) break
                    offset += 8
                    validFields++
                }
                2 -> { // length-delimited
                    val lenPair = readVarint(header, offset) ?: break
                    val len = lenPair.first
                    offset = lenPair.second
                    if (len < 0L || len > fileSize) return false
                    validFields++
                    if (len > (header.size - offset).toLong()) {
                        // 大型字段（如 graph=7）超过前缀缓冲是正常现象，视为扫描完成
                        break
                    }
                    offset += len.toInt()
                }
                5 -> { // 32-bit
                    if (offset + 4 > header.size) break
                    offset += 4
                    validFields++
                }
                else -> return false
            }
        }
        return sawIrVersion || validFields >= 2
    }

    fun isValidFile(file: File, minBytes: Long = SentenceGuessModels.MODEL_MIN_BYTES): Boolean {
        if (!file.isFile) return false
        val size = file.length()
        if (size < minBytes) return false
        val buf = ByteArray(minOf(HEADER_BYTES.toLong(), size).toInt())
        val read = runCatching {
            file.inputStream().use { input ->
                var off = 0
                while (off < buf.size) {
                    val n = input.read(buf, off, buf.size - off)
                    if (n <= 0) break
                    off += n
                }
                off
            }
        }.getOrDefault(0)
        return read == buf.size && isValid(buf, size, minBytes)
    }

    private fun readVarint(buf: ByteArray, start: Int): Pair<Long, Int>? {
        var result = 0L
        var shift = 0
        var idx = start
        while (idx < buf.size && shift < 64) {
            val b = buf[idx++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return result to idx
            shift += 7
        }
        return null
    }
}

/** BERT WordPiece 单字词表：支持中文单字与特殊标记的双向查表。 */
class BertVocab private constructor(
    val idToToken: Array<String>,
    private val tokenToId: Map<String, Int>,
    val unkId: Int,
    val clsId: Int,
    val sepId: Int,
    val maskId: Int,
    val periodId: Int,
    val singleHanMask: BooleanArray,
    val singleHanChar: CharArray,
) {
    val size: Int get() = idToToken.size

    fun idOf(token: String): Int = tokenToId[token] ?: unkId

    fun idOfChar(ch: Char): Int =
        tokenToId[ch.toString()] ?: tokenToId[ch.lowercaseChar().toString()] ?: unkId

    companion object {
        const val MIN_TOKENS = 10_000
        const val TOKEN_UNK = "[UNK]"
        const val TOKEN_CLS = "[CLS]"
        const val TOKEN_SEP = "[SEP]"
        const val TOKEN_MASK = "[MASK]"

        fun isValidLines(lines: List<String>): Boolean {
            if (lines.size < MIN_TOKENS) return false
            var hasBertUnk = false
            var hasBertCls = false
            var hasBertSep = false
            var hasSpUnk = false
            var hasSpBos = false
            var hasSpEos = false
            val scan = minOf(lines.size, 256)
            for (i in 0 until scan) {
                when (lines[i].trim()) {
                    TOKEN_UNK -> hasBertUnk = true
                    TOKEN_CLS -> hasBertCls = true
                    TOKEN_SEP -> hasBertSep = true
                    "<unk>" -> hasSpUnk = true
                    "<s>" -> hasSpBos = true
                    "</s>" -> hasSpEos = true
                }
            }
            return (hasBertUnk && hasBertCls && hasBertSep) || (hasSpUnk && hasSpBos && hasSpEos)
        }

        fun isValidFile(file: File): Boolean {
            if (!file.isFile || file.length() < SentenceGuessModels.VOCAB_MIN_BYTES) return false
            return runCatching {
                val lines = file.readLines(Charsets.UTF_8)
                isValidLines(lines)
            }.getOrDefault(false)
        }

        fun fromLines(lines: List<String>): BertVocab? {
            if (!isValidLines(lines)) return null
            val tokens = Array(lines.size) { i -> lines[i].trim() }
            val map = HashMap<String, Int>(tokens.size * 2)
            val hanMask = BooleanArray(tokens.size)
            val hanChars = CharArray(tokens.size)
            var unk = 100
            var cls = 101
            var sep = 102
            var mask = 103
            var period = -1
            for (i in tokens.indices) {
                val tok = tokens[i]
                if (tok.isNotEmpty() && tok !in map) {
                    map[tok] = i
                }
                when (tok) {
                    TOKEN_UNK, "<unk>" -> unk = i
                    TOKEN_CLS, "<s>" -> cls = i
                    TOKEN_SEP, "</s>" -> sep = i
                    TOKEN_MASK, "<mask>" -> mask = i
                    "。" -> period = i
                }
                if (tok.length == 1 && isCommonHan(tok[0])) {
                    hanMask[i] = true
                    hanChars[i] = tok[0]
                }
            }
            return BertVocab(tokens, map, unk, cls, sep, mask, period, hanMask, hanChars)
        }

        fun load(file: File): BertVocab? {
            if (!file.isFile || file.length() < SentenceGuessModels.VOCAB_MIN_BYTES) return null
            return runCatching {
                fromLines(file.readLines(Charsets.UTF_8))
            }.getOrNull()
        }

        fun isCommonHan(ch: Char): Boolean {
            val code = ch.code
            return code in 0x4E00..0x9FFF
        }
    }
}

/** 校验 ONNX Runtime FlatBuffers `.ort` 文件头（offset 4..7 为 ASCII "ORTM"）。 */
object OrtHeaderValidator {
    fun isValid(
        header: ByteArray,
        fileSize: Long,
        minBytes: Long = SentenceGuessModels.RERANKER_MIN_BYTES,
    ): Boolean {
        if (header.size < 16 || fileSize < minBytes) return false
        return header[4] == 'O'.code.toByte() &&
            header[5] == 'R'.code.toByte() &&
            header[6] == 'T'.code.toByte() &&
            header[7] == 'M'.code.toByte()
    }

    fun isValidFile(
        file: File,
        minBytes: Long = SentenceGuessModels.RERANKER_MIN_BYTES,
    ): Boolean {
        if (!file.isFile) return false
        val size = file.length()
        if (size < minBytes || size < 16L) return false
        val buf = ByteArray(16)
        val read = runCatching {
            file.inputStream().use { it.read(buf) }
        }.getOrDefault(0)
        return read == 16 && isValid(buf, size, minBytes)
    }
}

/** msime 字符级重排模型配置（兼容 8x448 25M 与 6x256 8M）。 */
data class RerankerModelConfig(
    val layers: Int = 8,
    val heads: Int = 8,
    val headDim: Int = 56,
    val width: Int = 448,
    val contextChars: Int = 64,
    val bosId: Long = 2L,
    val unkId: Long = 1L,
)

/** msime 重排模型单字词表与配置解析器。 */
class RerankerVocab private constructor(
    private val charToId: Map<Char, Long>,
    val tokenCount: Int,
    val config: RerankerModelConfig,
) {
    fun idOfChar(ch: Char): Long = charToId[ch] ?: config.unkId

    companion object {
        fun isValidFile(file: File): Boolean {
            if (!file.isFile || file.length() < SentenceGuessModels.RERANKER_VOCAB_MIN_BYTES) {
                return false
            }
            return runCatching {
                val buf = ByteArray(256)
                val n = file.inputStream().use { it.read(buf) }
                if (n <= 0) return false
                val head = String(buf, 0, n, Charsets.UTF_8)
                head.contains("\"tokens\"") && head.contains("<bos>") && head.contains("<unk>")
            }.getOrDefault(false)
        }

        fun load(vocabFile: File, configFile: File? = null): RerankerVocab? {
            if (!isValidFile(vocabFile)) return null
            return runCatching {
                val vocabJson = vocabFile.readText(Charsets.UTF_8)
                val configJson = configFile?.takeIf { it.isFile }?.readText(Charsets.UTF_8).orEmpty()
                fromJsonStrings(vocabJson, configJson)
            }.getOrNull()
        }

        fun fromJsonStrings(vocabJson: String, configJson: String = ""): RerankerVocab? {
            if (vocabJson.isEmpty()) return null
            val keyPos = vocabJson.indexOf("\"tokens\"").let { if (it < 0) 0 else it }
            var pos = vocabJson.indexOf('[', keyPos)
            if (pos < 0) return null
            pos++

            val map = HashMap<Char, Long>(16384)
            var id = 0L
            var foundBos = -1L
            var foundUnk = -1L
            val sb = StringBuilder(8)
            val len = vocabJson.length
            while (pos < len) {
                while (pos < len && (vocabJson[pos] == ' ' || vocabJson[pos] == ',' ||
                        vocabJson[pos] == '\n' || vocabJson[pos] == '\r' || vocabJson[pos] == '\t')
                ) {
                    pos++
                }
                if (pos >= len || vocabJson[pos] == ']') break
                if (vocabJson[pos] != '"') break
                pos++
                sb.setLength(0)
                while (pos < len && vocabJson[pos] != '"') {
                    val c = vocabJson[pos++]
                    if (c == '\\' && pos < len) {
                        when (val esc = vocabJson[pos++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'u' -> if (pos + 4 <= len) {
                                val code = vocabJson.substring(pos, pos + 4).toIntOrNull(16)
                                pos += 4
                                if (code != null) sb.append(code.toChar())
                            }
                        }
                    } else {
                        sb.append(c)
                    }
                }
                if (pos < len && vocabJson[pos] == '"') pos++
                val tok = sb.toString()
                when {
                    tok == "<bos>" -> foundBos = id
                    tok == "<unk>" -> foundUnk = id
                    tok.length == 1 -> map[tok[0]] = id
                }
                id++
            }
            if (map.size < 1000) return null
            val cfg = RerankerModelConfig(
                layers = parseIntField(configJson, "layers", 8),
                heads = parseIntField(configJson, "heads", 8),
                headDim = parseIntField(configJson, "head_dim", 56),
                width = parseIntField(configJson, "width", 448),
                contextChars = parseIntField(configJson, "context_chars", 64),
                bosId = parseIntField(configJson, "bos", if (foundBos >= 0) foundBos.toInt() else 2).toLong(),
                unkId = parseIntField(configJson, "unk", if (foundUnk >= 0) foundUnk.toInt() else 1).toLong(),
            )
            return RerankerVocab(map, id.toInt(), cfg)
        }

        private fun parseIntField(json: String, key: String, fallback: Int): Int {
            val needle = "\"$key\""
            var pos = json.indexOf(needle)
            if (pos < 0) return fallback
            pos = json.indexOf(':', pos + needle.length)
            if (pos < 0) return fallback
            pos++
            while (pos < json.length && json[pos].isWhitespace()) pos++
            var neg = false
            if (pos < json.length && json[pos] == '-') {
                neg = true
                pos++
            }
            val start = pos
            while (pos < json.length && json[pos] in '0'..'9') pos++
            if (pos == start) return fallback
            val value = json.substring(start, pos).toIntOrNull() ?: return fallback
            return if (neg) -value else value
        }
    }
}
