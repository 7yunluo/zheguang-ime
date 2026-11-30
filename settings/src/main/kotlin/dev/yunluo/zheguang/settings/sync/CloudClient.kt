// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings.sync

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject

/** 带 HTTP 状态码的云端同步异常，用于区分 401 token 过期并自动重登。 */
internal class CloudHttpException(val code: Int, message: String) : IOException(message)

/** 带 ETag 条件请求的下载结果。 */
internal sealed interface CloudConditionalDownload {
    data object NotModified : CloudConditionalDownload
    data object NotFound : CloudConditionalDownload
    data class Hit(val bytes: ByteArray, val sha256: String) : CloudConditionalDownload
}

/** 云端的一份备份元数据。 */
internal data class CloudBackupMeta(
    val id: String,
    val slot: String,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
    val size: Long,
    val sha256: String = "",
)

/**
 * 云端同步接口客户端。
 *
 * 备份正文在调用方已经加密，这里只负责 HTTP、登录 token 与元数据。
 */
internal class CloudClient(baseUrl: String) {

    private val base: HttpUrl = run {
        val url = baseUrl.trim().trimEnd('/')
        if (url.isEmpty()) throw IOException("请先填写云端服务器地址")
        val parsed = url.toHttpUrlOrNull() ?: throw IOException("云端服务器地址不对")
        if (parsed.scheme != "https" && !WebDavClient.isPrivateHost(parsed.host)) {
            throw IOException("公网云端同步必须使用 HTTPS；局域网地址才允许 HTTP")
        }
        parsed
    }

    private val client = sharedClient

    /** 注册账号，返回登录 token。 */
    fun register(username: String, kdfSalt: String, authKey: ByteArray): String {
        val body = JSONObject()
            .put("username", username)
            .put("kdf_salt", kdfSalt)
            .put("auth_key", base64(authKey))
            .toString()
        return tokenOf(post(api("register"), body.toRequestBody(JSON_TYPE)))
    }

    /** 登录，返回 token。 */
    fun login(username: String, authKey: ByteArray): String {
        val body = JSONObject()
            .put("username", username)
            .put("auth_key", base64(authKey))
            .toString()
        return tokenOf(post(api("login"), body.toRequestBody(JSON_TYPE)))
    }

    /** 取账号的派生盐；账号不存在返回 null。 */
    fun prelogin(username: String): String? {
        val url = api("salt").newBuilder().addQueryParameter("username", username).build()
        val request = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", USER_AGENT)
            .build()
        client.newCall(request).execute().use { response ->
            if (response.code == 404) return null
            if (!response.isSuccessful) throw error(response.code, response.body?.string())
            val body = JSONObject(response.body?.string().orEmpty())
            return body.optString("kdf_salt").takeIf { it.isNotEmpty() }
        }
    }

    /** 列出备份。 */
    fun list(token: String): List<CloudBackupMeta> {
        val request = Request.Builder()
            .url(api("backups"))
            .get()
            .header("Authorization", "Bearer $token")
            .header("User-Agent", USER_AGENT)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw error(response.code, response.body?.string())
            val body = JSONObject(response.body?.string().orEmpty())
            val array = body.optJSONArray("backups") ?: return emptyList()
            val result = ArrayList<CloudBackupMeta>(array.length())
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                result.add(
                    CloudBackupMeta(
                        id = item.optString("id"),
                        slot = item.optString("slot"),
                        name = item.optString("name"),
                        createdAt = millis(item.optLong("created_at")),
                        updatedAt = millis(item.optLong("updated_at")),
                        size = item.optLong("size"),
                        sha256 = item.optString("sha256"),
                    ),
                )
            }
            return result
        }
    }

    /** 上传一份密文备份；旧服务端尚未放开 `auto-*` 的 `auto` 槽位时自动回落 `manual` 槽位。 */
    fun upload(token: String, id: String, slot: String, encryptedName: String, bytes: ByteArray) {
        val status = putOnce(token, id, slot, encryptedName, bytes)
        if (status == 400 && slot == "auto" && id.startsWith("auto-")) {
            val retryStatus = putOnce(token, id, "manual", encryptedName, bytes)
            if (retryStatus !in 200..299) throw IOException("同步服务器 HTTP $retryStatus")
        }
    }

    private fun putOnce(token: String, id: String, slot: String, encryptedName: String, bytes: ByteArray): Int {
        val request = Request.Builder()
            .url(api("backups/$id"))
            .put(bytes.toRequestBody(BINARY_TYPE))
            .header("Authorization", "Bearer $token")
            .header("X-ZG-Slot", slot)
            .header("X-ZG-Name", encryptedName)
            .header("User-Agent", USER_AGENT)
            .build()
        client.newCall(request).execute().use { response ->
            if (response.isSuccessful) return response.code
            if (response.code == 400 && slot == "auto" && id.startsWith("auto-")) return 400
            throw error(response.code, response.body?.string())
        }
    }

    /** 下载一份密文备份；404 时返回 null。 */
    fun downloadOrNull(token: String, id: String): ByteArray? =
        when (val result = downloadIfChanged(token, id, knownSha256 = null)) {
            CloudConditionalDownload.NotFound, CloudConditionalDownload.NotModified -> null
            is CloudConditionalDownload.Hit -> result.bytes
        }

    /** 按已知 SHA-256（ETag）条件下载密文；未变化返回 [CloudConditionalDownload.NotModified]。 */
    fun downloadIfChanged(token: String, id: String, knownSha256: String?): CloudConditionalDownload {
        val builder = Request.Builder()
            .url(api("backups/$id"))
            .get()
            .header("Authorization", "Bearer $token")
            .header("User-Agent", USER_AGENT)
        if (!knownSha256.isNullOrBlank()) {
            builder.header("If-None-Match", "\"$knownSha256\"")
        }
        client.newCall(builder.build()).execute().use { response ->
            return parseDownloadResponse(response)
        }
    }

    /**
     * 长轮询等待剪贴板更新；协程取消时立刻断开在途请求。
     *
     * 超时无更新时服务端回 `204`（零正文流量），有变化时直接带回密文。
     */
    suspend fun waitClipboard(
        token: String,
        sinceSha256: String?,
        timeoutSeconds: Int = 30,
    ): CloudConditionalDownload {
        val clamped = timeoutSeconds.coerceIn(1, 55)
        val url = api("clipboard/wait").newBuilder()
            .addQueryParameter("since", sinceSha256.orEmpty())
            .addQueryParameter("timeout", clamped.toString())
            .build()
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", "Bearer $token")
            .header("User-Agent", USER_AGENT)
            .build()
        val waitClient = client.newBuilder()
            .readTimeout((clamped + 15).toLong(), TimeUnit.SECONDS)
            .build()
        return suspendCancellableCoroutine { cont ->
            val call = waitClient.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        try {
                            val parsed = parseDownloadResponse(it)
                            if (cont.isActive) cont.resume(parsed)
                        } catch (t: Throwable) {
                            if (cont.isActive) cont.resumeWithException(t)
                        }
                    }
                }
            })
        }
    }

    private fun parseDownloadResponse(response: Response): CloudConditionalDownload {
        if (response.code == 304 || response.code == 204) return CloudConditionalDownload.NotModified
        if (response.code == 404) return CloudConditionalDownload.NotFound
        if (!response.isSuccessful) throw error(response.code, response.body?.string())
        val body = response.body ?: throw IOException("云端没有返回内容")
        if (body.contentLength() > MAX_BACKUP_BYTES) throw IOException("云端备份太大")
        val bytes = body.bytes()
        val sha = response.header("X-ZG-Sha256")
            ?.takeIf { it.isNotBlank() }
            ?: response.header("ETag")?.trim()?.trim('"').orEmpty()
        return CloudConditionalDownload.Hit(bytes, sha)
    }

    /** 下载一份密文备份。 */
    fun download(token: String, id: String): ByteArray =
        downloadOrNull(token, id) ?: throw IOException("备份不存在")

    /** 删除一份备份。 */
    fun delete(token: String, id: String) {
        val request = Request.Builder()
            .url(api("backups/$id"))
            .delete()
            .header("Authorization", "Bearer $token")
            .header("User-Agent", USER_AGENT)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful && response.code != 404) {
                throw error(response.code, response.body?.string())
            }
        }
    }

    private fun api(path: String): HttpUrl = base.newBuilder().addPathSegments("api/v1/$path").build()

    private fun post(url: HttpUrl, body: okhttp3.RequestBody): JSONObject {
        val request = Request.Builder()
            .url(url)
            .post(body)
            .header("User-Agent", USER_AGENT)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw error(response.code, response.body?.string())
            return JSONObject(response.body?.string().orEmpty())
        }
    }

    private fun tokenOf(body: JSONObject): String =
        body.optString("token").takeIf { it.isNotEmpty() }
            ?: throw IOException("服务器没有返回登录凭证")

    private fun error(code: Int, body: String?): IOException {
        val message = runCatching {
            JSONObject(body.orEmpty()).optString("error")
        }.getOrNull().orEmpty()
        return CloudHttpException(code, if (message.isBlank()) "同步服务器 HTTP $code" else message)
    }

    private fun base64(bytes: ByteArray): String =
        java.util.Base64.getEncoder().encodeToString(bytes)

    /** 兼容旧服务端返回的秒级时间戳。 */
    private fun millis(value: Long): Long =
        if (value in 1..9_999_999_999L) value * 1000 else value

    companion object {
        private const val USER_AGENT = "ZheGuangIME"
        private const val MAX_BACKUP_BYTES = 64L * 1024 * 1024
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
        private val BINARY_TYPE = "application/octet-stream".toMediaType()
        private val sharedClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
