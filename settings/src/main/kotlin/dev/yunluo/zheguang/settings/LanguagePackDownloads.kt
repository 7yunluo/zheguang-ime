// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import dev.yunluo.zheguang.core.RimeLanguagePack
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient
import okhttp3.Request

/** 键盘和设置页共用下载任务。调用方离开后仅完成文件缓存，不自动切换键盘。 */
object LanguagePackDownloads {
    private const val REPO = "7yunluo/zheguang-ime"
    private const val PATH = "engine-rime/src/main/assets"
    private const val REV = RimeLanguagePack.REVISION
    private val mirrors = listOf(
        "https://cdn.jsdmirror.com/gh/$REPO@$REV/$PATH",
        "https://gh-proxy.com/https://raw.githubusercontent.com/$REPO/$REV/$PATH",
        "https://cdn.jsdelivr.net/gh/$REPO@$REV/$PATH",
    )
    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(120, TimeUnit.SECONDS)
            .followSslRedirects(false)
            .build()
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = mutableMapOf<RimeLanguagePack, Deferred<Boolean>>()
    private val percentages = MutableStateFlow<Map<String, Int>>(emptyMap())
    val progress = percentages.asStateFlow()

    fun available(context: Context, code: String): Boolean =
        RimeLanguagePack.forCode(code)?.available(context.filesDir) ?: true

    suspend fun ensure(context: Context, code: String): Boolean {
        val pack = RimeLanguagePack.forCode(code) ?: return true
        val root = context.filesDir
        if (pack.available(root)) return true
        val job = synchronized(jobs) {
            jobs[pack]?.takeIf { it.isActive } ?: scope.async {
                percentages.update { it + (code to 0) }
                try {
                    download(pack, root)
                    pack.available(root)
                } catch (_: IOException) {
                    false
                } catch (_: SecurityException) {
                    false
                } finally {
                    percentages.update { it - code }
                }
            }.also { jobs[pack] = it }
        }
        return job.await()
    }

    private fun download(pack: RimeLanguagePack, root: File) {
        val dir = pack.storage(root)
        val sources = mirrors.toMutableList()
        var done = 0L
        for (file in pack.files) {
            if (!file.present(dir)) {
                val source = sources.firstOrNull { base ->
                    val request = Request.Builder().url("$base/${pack.assetDir}/${file.name}").build()
                    try {
                        client.newCall(request).execute().use { response ->
                            if (response.code != 200) throw IOException("HTTP ${response.code}")
                            val body = response.body ?: throw IOException("词库为空")
                            file.save(dir, body.byteStream()) { count ->
                                val percent = ((done + count) * 100 / pack.size).toInt().coerceAtMost(99)
                                if (percentages.value[pack.code] != percent) {
                                    percentages.update { it + (pack.code to percent) }
                                }
                            }
                        }
                        true
                    } catch (_: IOException) {
                        false
                    }
                } ?: throw IOException("词库下载失败")
                // 同一网络下，后续文件优先沿用成功的镜像。
                sources.remove(source)
                sources.add(0, source)
            }
            done += file.size
        }
    }
}
