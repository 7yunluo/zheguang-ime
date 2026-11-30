// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.desktop

import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

/** 带 ETag 条件请求的下载结果。 */
internal sealed interface CloudConditionalDownload {
    data object NotModified : CloudConditionalDownload
    data object NotFound : CloudConditionalDownload
    data class Hit(val bytes: ByteArray, val sha256: String) : CloudConditionalDownload
}

/** 带 HTTP 状态码的异常，用来判断 401 重登。 */
internal class CloudHttpException(val code: Int, message: String) : IOException(message)

/** 云端的一份备份元数据。 */
internal data class CloudBackup(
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
 * 协议与 Android 侧 `settings/sync/CloudClient.kt` 一致：备份正文由调用方加密，这里只管 HTTP、登录 token 与元数据。
 */
internal class CloudClient(baseUrl: String, timeoutSeconds: Int) {

    private val base: URI = run {
        val url = baseUrl.trim().trimEnd('/')
        if (url.isEmpty()) throw IOException("未配置云端服务器地址，请先运行 zheguang-sync config cloud_url=<服务器地址>")
        val uri = runCatching { URI.create(url) }.getOrElse { throw IOException("云端服务器地址不对") }
        if (uri.scheme != "https" && !isPrivateHost(uri.host.orEmpty())) {
            throw IOException("云端同步必须使用 HTTPS")
        }
        uri
    }
    private val timeout: Duration = Duration.ofSeconds(timeoutSeconds.coerceIn(5, 600).toLong())
    private val client: HttpClient = sharedClient
    @Volatile
    private var activeWaitFuture: CompletableFuture<HttpResponse<ByteArray>>? = null

    /** 取账号的派生盐；账号不存在返回 null。 */
    fun prelogin(username: String): String? {
        val url = "${api("salt")}?username=${URLEncoder.encode(username, Charsets.UTF_8)}"
        val response = send(HttpRequest.newBuilder(URI.create(url)).GET().timeout(timeout))
        if (response.statusCode() == 404) return null
        if (response.statusCode() !in 200..299) throw error(response)
        val body = objectOf(response)
        return body.string("kdf_salt")?.takeIf { it.isNotEmpty() }
    }

    /** 注册账号，返回登录 token。 */
    fun register(username: String, kdfSalt: String, authKey: ByteArray): String {
        val payload = Json.objectOf(
            "username" to username,
            "kdf_salt" to kdfSalt,
            "auth_key" to base64(authKey),
        )
        return tokenOf(post(api("register"), payload))
    }

    /** 登录，返回 token。 */
    fun login(username: String, authKey: ByteArray): String {
        val payload = Json.objectOf(
            "username" to username,
            "auth_key" to base64(authKey),
        )
        return tokenOf(post(api("login"), payload))
    }

    /** 列出备份。 */
    fun list(token: String): List<CloudBackup> {
        val response = send(
            HttpRequest.newBuilder(URI.create(api("backups")))
                .GET()
                .timeout(timeout)
                .header("Authorization", "Bearer $token")
                .header("User-Agent", USER_AGENT),
        )
        if (response.statusCode() !in 200..299) throw error(response)
        val items = objectOf(response).array("backups").orEmpty()
        val result = ArrayList<CloudBackup>(items.size)
        for (item in items) {
            @Suppress("UNCHECKED_CAST")
            val entry = item as? Map<String, Any?> ?: continue
            result.add(
                CloudBackup(
                    id = entry.string("id").orEmpty(),
                    slot = entry.string("slot").orEmpty(),
                    name = entry.string("name").orEmpty(),
                    createdAt = millis(entry.number("created_at") ?: 0L),
                    updatedAt = millis(entry.number("updated_at") ?: 0L),
                    size = entry.number("size") ?: 0L,
                    sha256 = entry.string("sha256").orEmpty(),
                ),
            )
        }
        return result
    }

    /** 上传一份密文备份；旧服务端尚未放开 `auto-*` 的 `auto` 槽位时自动回落 `manual` 槽位。 */
    fun upload(token: String, id: String, slot: String, encryptedName: String, bytes: ByteArray) {
        val response = putOnce(token, id, slot, encryptedName, bytes)
        if (response.statusCode() == 400 && slot == "auto" && id.startsWith("auto-")) {
            val retry = putOnce(token, id, "manual", encryptedName, bytes)
            if (retry.statusCode() !in 200..299) throw error(retry)
            return
        }
        if (response.statusCode() !in 200..299) throw error(response)
    }

    private fun putOnce(
        token: String,
        id: String,
        slot: String,
        encryptedName: String,
        bytes: ByteArray,
    ): HttpResponse<ByteArray> = send(
        HttpRequest.newBuilder(URI.create(api("backups/$id")))
            .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes))
            .timeout(timeout)
            .header("Authorization", "Bearer $token")
            .header("X-ZG-Slot", slot)
            .header("X-ZG-Name", encryptedName)
            .header("Content-Type", "application/octet-stream")
            .header("User-Agent", USER_AGENT),
    )

    /** 下载一份密文备份；404 返回 null。 */
    fun downloadOrNull(token: String, id: String): ByteArray? =
        when (val result = downloadIfChanged(token, id, knownSha256 = null)) {
            CloudConditionalDownload.NotFound, CloudConditionalDownload.NotModified -> null
            is CloudConditionalDownload.Hit -> result.bytes
        }

    /** 按已知 SHA-256（ETag）条件下载密文；未变化返回 [CloudConditionalDownload.NotModified]。 */
    fun downloadIfChanged(token: String, id: String, knownSha256: String?): CloudConditionalDownload {
        val builder = HttpRequest.newBuilder(URI.create(api("backups/$id")))
            .GET()
            .timeout(timeout)
            .header("Authorization", "Bearer $token")
            .header("User-Agent", USER_AGENT)
        if (!knownSha256.isNullOrBlank()) {
            builder.header("If-None-Match", "\"$knownSha256\"")
        }
        val response = send(builder)
        return parseDownloadResponse(response)
    }

    /** 长轮询等待云端剪贴板变化；无变化 204 返回 NotModified（零正文流量），支持随时取消。 */
    fun waitClipboard(token: String, sinceSha256: String?, timeoutSeconds: Int = 30): CloudConditionalDownload {
        val clamped = timeoutSeconds.coerceIn(1, 55)
        val encodedSince = URLEncoder.encode(sinceSha256.orEmpty(), Charsets.UTF_8)
        val request = HttpRequest.newBuilder(URI.create(api("clipboard/wait?since=$encodedSince&timeout=$clamped")))
            .GET()
            .timeout(Duration.ofSeconds((clamped + 15).toLong()))
            .header("Authorization", "Bearer $token")
            .header("User-Agent", USER_AGENT)
            .build()
        val future = client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray())
        activeWaitFuture = future
        val response = try {
            future.get()
        } catch (e: CancellationException) {
            throw InterruptedException("剪贴板长轮询已取消").apply { initCause(e) }
        } catch (e: ExecutionException) {
            when (val cause = e.cause) {
                is IOException -> throw IOException("云端请求失败：${cause.message}", cause)
                else -> throw IOException("云端请求失败：${cause?.message ?: e.message}", e)
            }
        } finally {
            if (activeWaitFuture === future) activeWaitFuture = null
        }
        return parseDownloadResponse(response)
    }

    /** 立即中断正在挂起的长轮询请求（用于退出或准备上传前让位）。 */
    fun cancelWait() {
        activeWaitFuture?.cancel(true)
    }

    private fun parseDownloadResponse(response: HttpResponse<ByteArray>): CloudConditionalDownload {
        if (response.statusCode() == 304 || response.statusCode() == 204) return CloudConditionalDownload.NotModified
        if (response.statusCode() == 404) return CloudConditionalDownload.NotFound
        if (response.statusCode() !in 200..299) throw error(response)
        if (response.body().size > MAX_BACKUP_BYTES) throw IOException("云端备份太大")
        val sha = response.headers().firstValue("X-ZG-Sha256").orElse("")
            .ifBlank { response.headers().firstValue("ETag").orElse("").trim().trim('"') }
        return CloudConditionalDownload.Hit(response.body(), sha)
    }

    /** 下载一份密文备份。 */
    fun download(token: String, id: String): ByteArray =
        downloadOrNull(token, id) ?: throw IOException("云端备份不存在：$id")

    /** 删除一份密文备份或分片。 */
    fun delete(token: String, id: String) {
        val response = send(
            HttpRequest.newBuilder(URI.create(api("backups/$id")))
                .DELETE()
                .timeout(timeout)
                .header("Authorization", "Bearer $token")
                .header("User-Agent", USER_AGENT),
        )
        if (response.statusCode() !in 200..299 && response.statusCode() != 404) {
            throw error(response)
        }
    }

    private fun api(path: String): String = "${base}/api/v1/$path"

    private fun post(url: String, json: String): Map<String, Any?> {
        val response = send(
            HttpRequest.newBuilder(URI.create(url))
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .timeout(timeout)
                .header("Content-Type", "application/json; charset=utf-8")
                .header("User-Agent", USER_AGENT),
        )
        if (response.statusCode() !in 200..299) throw error(response)
        return objectOf(response)
    }

    private fun send(builder: HttpRequest.Builder): HttpResponse<ByteArray> {
        val request = builder.header("User-Agent", USER_AGENT).build()
        return try {
            client.send(request, HttpResponse.BodyHandlers.ofByteArray())
        } catch (e: IOException) {
            throw IOException("云端请求失败：${e.message}", e)
        }
    }

    /** 响应体当 JSON 对象读。 */
    private fun objectOf(response: HttpResponse<ByteArray>): Map<String, Any?> {
        val text = response.body().toString(Charsets.UTF_8)
        @Suppress("UNCHECKED_CAST")
        return runCatching { Json.parse(text) as? Map<String, Any?> }.getOrNull() ?: emptyMap()
    }

    private fun tokenOf(body: Map<String, Any?>): String =
        body.string("token")?.takeIf { it.isNotEmpty() } ?: throw IOException("服务器没有返回登录凭证")

    /** 错误信息在响应的 `error` 字段里。 */
    private fun error(response: HttpResponse<ByteArray>): IOException {
        val message = objectOf(response).string("error").orEmpty()
        val code = response.statusCode()
        return CloudHttpException(code, if (message.isBlank()) "同步服务器 HTTP $code" else message)
    }

    private fun base64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    /** 兼容旧服务端返回的秒级时间戳。 */
    private fun millis(value: Long): Long = if (value in 1..9_999_999_999L) value * 1000 else value

    companion object {
        private const val USER_AGENT = "ZheGuangSync"
        private const val MAX_BACKUP_BYTES = 64L * 1024 * 1024
        private val sharedClient: HttpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(20))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build()

        /** 本机与私有网段才允许明文 HTTP。 */
        private fun isPrivateHost(host: String): Boolean {
            val value = host.trim().lowercase()
            if (value.isEmpty()) return false
            if (value == "localhost" || value == "::1" || value == "[::1]") return true
            val parts = value.split('.')
            if (parts.size != 4) return false
            val numbers = parts.map { it.toIntOrNull() ?: return false }
            if (numbers.any { it !in 0..255 }) return false
            return numbers[0] == 10 ||
                (numbers[0] == 172 && numbers[1] in 16..31) ||
                (numbers[0] == 192 && numbers[1] == 168) ||
                numbers[0] == 127
        }
    }
}
