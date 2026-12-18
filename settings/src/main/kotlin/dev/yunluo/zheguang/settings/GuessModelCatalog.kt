// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import android.os.StatFs
import dev.yunluo.zheguang.core.SentenceGuessModels
import java.io.File
import java.util.Locale

/** 「智能预测」端侧预测模型目录、校验与存储管理。 */
object GuessModelCatalog {

    const val MODEL_NAME = "智能预测模型（MacBERT）"
    const val MODEL_DESCRIPTION = "结合内置候选重排模型，预测整句和纠正错别字"
    const val SIZE_LABEL = "约 99 MB"

    /** 独立于 `files/rime/` 的持久化目录，避免词库升级或重置误删已下载模型。 */
    fun rootDir(context: Context): File = File(context.filesDir, SentenceGuessModels.STORAGE_RELATIVE_DIR)

    fun modelFile(context: Context): File = File(rootDir(context), SentenceGuessModels.MODEL_FILE_NAME)

    fun modelPartFile(context: Context): File = File(rootDir(context), "${SentenceGuessModels.MODEL_FILE_NAME}.part")

    fun vocabFile(context: Context): File = File(rootDir(context), SentenceGuessModels.VOCAB_FILE_NAME)

    fun vocabPartFile(context: Context): File = File(rootDir(context), "${SentenceGuessModels.VOCAB_FILE_NAME}.part")

    fun qidebertaModelFile(context: Context): File = File(rootDir(context), SentenceGuessModels.QIDEBERTA_MODEL_FILE_NAME)

    fun qidebertaVocabFile(context: Context): File = File(rootDir(context), SentenceGuessModels.QIDEBERTA_VOCAB_FILE_NAME)

    fun rerankerModelFile(context: Context): File = File(rootDir(context), SentenceGuessModels.RERANKER_MODEL_FILE_NAME)

    fun rerankerModelPartFile(context: Context): File =
        File(rootDir(context), "${SentenceGuessModels.RERANKER_MODEL_FILE_NAME}.part")

    fun rerankerVocabFile(context: Context): File = File(rootDir(context), SentenceGuessModels.RERANKER_VOCAB_FILE_NAME)

    fun rerankerVocabPartFile(context: Context): File =
        File(rootDir(context), "${SentenceGuessModels.RERANKER_VOCAB_FILE_NAME}.part")

    fun rerankerConfigFile(context: Context): File = File(rootDir(context), SentenceGuessModels.RERANKER_CONFIG_FILE_NAME)

    fun rerankerConfigPartFile(context: Context): File =
        File(rootDir(context), "${SentenceGuessModels.RERANKER_CONFIG_FILE_NAME}.part")

    fun isInstalled(context: Context): Boolean =
        SentenceGuessModels.resolveActiveCscPair(rootDir(context)) != null

    fun installedBytes(context: Context): Long {
        val dir = rootDir(context)
        val csc = SentenceGuessModels.resolveActiveCscPair(dir) ?: return 0L
        return csc.first.length() + csc.second.length()
    }

    fun partialBytes(context: Context): Long {
        val installed = isInstalled(context)
        var bytes = 0L
        if (!installed) {
            val mp = modelPartFile(context).takeIf { it.isFile }?.length() ?: 0L
            val m = modelFile(context).takeIf { it.isFile }?.length() ?: 0L
            bytes += if (mp > 0L) mp else m
        }
        return bytes
    }

    fun availableStorageBytes(context: Context): Long = runCatching {
        StatFs(context.filesDir.absolutePath).availableBytes
    }.getOrDefault(Long.MAX_VALUE)

    /** 删除已下载的全部主模型、重排模型、词表及断点续传残留。 */
    fun delete(context: Context) {
        val dir = rootDir(context)
        listOf(
            modelFile(context),
            modelPartFile(context),
            vocabFile(context),
            vocabPartFile(context),
            qidebertaModelFile(context),
            qidebertaVocabFile(context),
            rerankerModelFile(context),
            rerankerModelPartFile(context),
            rerankerVocabFile(context),
            rerankerVocabPartFile(context),
            rerankerConfigFile(context),
            rerankerConfigPartFile(context),
            File(dir, "vocab.json"),
            File(dir, "model.json"),
        ).forEach { it.delete() }
    }

    fun formatSizeMb(bytes: Long): String {
        if (bytes <= 0L) return "0 MB"
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 100.0) {
            String.format(Locale.US, "%.0f MB", mb)
        } else {
            String.format(Locale.US, "%.1f MB", mb)
        }
    }
}
