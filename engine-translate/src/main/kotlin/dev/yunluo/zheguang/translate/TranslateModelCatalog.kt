// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.translate

import android.content.Context
import dev.yunluo.zheguang.core.TranslateDirection
import dev.yunluo.zheguang.core.TranslateHelper
import dev.yunluo.zheguang.core.TranslateLanguage
import java.io.File
import java.util.Locale
import org.json.JSONArray

/** 单个离线翻译模型文件声明。 */
data class TranslateModelFile(
    val fileName: String,
    val urls: List<String>,
    val sha256: String,
    val expectedBytes: Long,
)

/** 单向离线翻译模型描述（Mozilla Firefox Translations int8 模型）。 */
data class TranslateModelSpec(
    val id: String,
    val from: TranslateLanguage,
    val to: TranslateLanguage,
    val version: String,
    val name: String,
    val description: String,
    val sizeLabel: String,
    val totalBytes: Long,
    val modelFile: String,
    val sourceVocabFile: String,
    val targetVocabFile: String,
    val shortlistFile: String,
    val files: List<TranslateModelFile>,
)

/** 离线翻译模型目录与本地就绪状态检查（涵盖 Mozilla Firefox 57 组双向模型，经英文中转）。 */
object TranslateModelCatalog {

    const val MODEL_ZH_EN = "translate-zh-en"
    const val MODEL_EN_ZH = "translate-en-zh"

    private const val RESOURCE_PATH = "/translate_models.json"

    val all: List<TranslateModelSpec> by lazy { loadCatalog() }

    private val byPair: Map<Pair<TranslateLanguage, TranslateLanguage>, TranslateModelSpec> by lazy {
        all.associateBy { it.from to it.to }
    }

    val zhToEn: TranslateModelSpec by lazy {
        specFor(TranslateLanguage.ZH, TranslateLanguage.EN)
            ?: error("缺少 $MODEL_ZH_EN 模型清单")
    }

    val enToZh: TranslateModelSpec by lazy {
        specFor(TranslateLanguage.EN, TranslateLanguage.ZH)
            ?: error("缺少 $MODEL_EN_ZH 模型清单")
    }

    fun specFor(from: TranslateLanguage, to: TranslateLanguage): TranslateModelSpec? =
        byPair[from to to]

    fun specFor(direction: TranslateDirection): TranslateModelSpec? =
        specFor(direction.from, direction.to)

    /** 展开某个翻译方向需要的所有底层单向模型（直译 1 个，经英文中转 2 个）。 */
    fun specsFor(direction: TranslateDirection): List<TranslateModelSpec> =
        TranslateHelper.offlineLegs(direction).mapNotNull { specFor(it) }

    /** 批量解析多个方向所需要的底层模型（去重且保序）。 */
    fun specsFor(directions: List<TranslateDirection>): List<TranslateModelSpec> {
        val out = LinkedHashSet<TranslateModelSpec>()
        directions.forEach { dir -> out.addAll(specsFor(dir)) }
        return out.toList()
    }

    /** 某个非英语语种与英文的双向模型包（[X->EN, EN->X]）。 */
    fun partnerSpecs(lang: TranslateLanguage): List<TranslateModelSpec> {
        if (!lang.isOfflinePartner) return emptyList()
        return listOfNotNull(
            specFor(lang, TranslateLanguage.EN),
            specFor(TranslateLanguage.EN, lang),
        )
    }

    fun isPartnerInstalled(context: Context, lang: TranslateLanguage): Boolean {
        val pair = partnerSpecs(lang)
        return pair.size == 2 && pair.all { isInstalled(context, it) }
    }

    fun isDirectionReady(context: Context, direction: TranslateDirection): Boolean {
        val legs = TranslateHelper.offlineLegs(direction)
        if (legs.isEmpty()) return false
        return legs.all { leg ->
            val spec = specFor(leg) ?: return false
            isInstalled(context, spec)
        }
    }

    fun modelDir(context: Context, modelId: String): File =
        File(context.applicationContext.filesDir, "translate_models/$modelId")

    fun isInstalled(context: Context, spec: TranslateModelSpec): Boolean {
        val dir = modelDir(context, spec.id)
        if (!dir.isDirectory) return false
        return spec.files.all { file ->
            val target = File(dir, file.fileName)
            target.isFile && target.length() == file.expectedBytes
        }
    }

    fun installedCount(context: Context): Int = all.count { isInstalled(context, it) }

    fun installedBytes(context: Context, spec: TranslateModelSpec): Long {
        val dir = modelDir(context, spec.id)
        if (!dir.isDirectory) return 0L
        return spec.files.sumOf { file ->
            val f = File(dir, file.fileName)
            if (f.isFile) f.length() else 0L
        }
    }

    fun deleteModel(context: Context, spec: TranslateModelSpec): Boolean {
        OfflineTranslation.closeIfUsing(spec.id)
        val dir = modelDir(context, spec.id)
        return !dir.exists() || dir.deleteRecursively()
    }

    fun formatSizeMb(bytes: Long): String =
        String.format(Locale.US, "%.1f MB", bytes / (1024f * 1024f))

    private fun loadCatalog(): List<TranslateModelSpec> {
        val stream = TranslateModelCatalog::class.java.getResourceAsStream(RESOURCE_PATH)
            ?: error("找不到离线翻译模型清单 $RESOURCE_PATH")
        val raw = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val array = JSONArray(raw)
        val result = ArrayList<TranslateModelSpec>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.getJSONObject(i)
            val id = obj.getString("id")
            val from = TranslateLanguage.ofCode(obj.getString("from")) ?: continue
            val to = TranslateLanguage.ofCode(obj.getString("to")) ?: continue
            val version = obj.optString("version", "1.0")
            val filesArr = obj.getJSONArray("files")
            val files = ArrayList<TranslateModelFile>(filesArr.length())
            var total = 0L
            for (j in 0 until filesArr.length()) {
                val fObj = filesArr.getJSONObject(j)
                val urlsArr = fObj.getJSONArray("urls")
                val urls = ArrayList<String>(urlsArr.length())
                for (k in 0 until urlsArr.length()) {
                    urls.add(urlsArr.getString(k))
                }
                val bytes = fObj.getLong("expectedBytes")
                total += bytes
                files.add(
                    TranslateModelFile(
                        fileName = fObj.getString("fileName"),
                        urls = urls,
                        sha256 = fObj.getString("sha256"),
                        expectedBytes = bytes,
                    ),
                )
            }
            val displayName = when (id) {
                MODEL_ZH_EN -> "中译英离线模型"
                MODEL_EN_ZH -> "英译中离线模型"
                else -> "${from.label} → ${to.label}"
            }
            result.add(
                TranslateModelSpec(
                    id = id,
                    from = from,
                    to = to,
                    version = version,
                    name = displayName,
                    description = "Mozilla Firefox 翻译模型（int8 · v$version）",
                    sizeLabel = formatSizeMb(total),
                    totalBytes = total,
                    modelFile = obj.getString("modelFile"),
                    sourceVocabFile = obj.getString("sourceVocabFile"),
                    targetVocabFile = obj.getString("targetVocabFile"),
                    shortlistFile = obj.optString("shortlistFile", ""),
                    files = files,
                ),
            )
        }
        return result
    }
}
