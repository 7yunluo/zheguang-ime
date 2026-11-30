// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings.sync

import android.net.Uri
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.xml.parsers.DocumentBuilderFactory
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** WebDAV 上的一个条目。 */
internal data class DavEntry(
    val name: String,
    val directory: Boolean,
    val lastModifiedMs: Long,
    val bytes: Long,
)

/** WebDAV 带 ETag 条件请求的结果。 */
internal sealed interface DavConditionalGet {
    data object NotModified : DavConditionalGet
    data object NotFound : DavConditionalGet
    data class Hit(val bytes: ByteArray, val etag: String) : DavConditionalGet
}

/**
 * 最小 WebDAV 客户端：建目录、列目录、上传、下载、删除。
 *
 * WebDAV 的 PROPFIND / MKCOL 不在 HttpURLConnection 支持的方法里，所以这里用 OkHttp 发自定义方法。
 */
internal class WebDavClient(
    baseUrl: String,
    private val username: String,
    private val password: String,
    rootPath: String,
) {

    private val root = rootPath.trim().trim('/')
    private val base: HttpUrl = run {
        val url = baseUrl.trim().trimEnd('/')
        val parsed = url.toHttpUrlOrNull() ?: throw IOException("WebDAV 服务器地址不对")
        if (parsed.scheme == "http" && !isPrivateHost(parsed.host)) {
            throw IOException("公网 WebDAV 请使用 HTTPS；局域网地址才允许 HTTP")
        }
        parsed
    }

    private val client = sharedClient

    private val authorization: String = Credentials.basic(username, password)

    /** 建好配置的目录，顺带确认账号能登录。 */
    fun ensureRoot() {
        ensureDirectory("")
    }

    /** 在配置目录下再建一层子目录，例如手动备份的 `backups`。 */
    fun ensureDirectory(relative: String) {
        val combined = listOf(root.trim('/'), relative.trim('/'))
            .filter { it.isNotBlank() }
            .joinToString("/")
        var path = ""
        for (segment in combined.split('/').filter { it.isNotBlank() }) {
            path = if (path.isEmpty()) segment else "$path/$segment"
            mkcol(rootUrl(path))
        }
    }

    /** 列目录，返回名字、是否目录、修改时间与大小。 */
    fun list(relative: String = ""): List<DavEntry> {
        // 目录 PROPFIND 要带末尾斜杠，否则 Apache 会 301 到带斜杠的地址
        val directoryUrl = url(relative).newBuilder().addPathSegment("").build()
        val request = Request.Builder()
            .url(directoryUrl)
            .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML_TYPE))
            .header("Authorization", authorization)
            .header("Depth", "1")
            .header("User-Agent", USER_AGENT)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw error(response.code, response.body?.string())
            val body = response.body ?: throw IOException("WebDAV 没有返回内容")
            val xml = readLimited(body.byteStream(), MAX_XML_BYTES)
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                runCatching { isXIncludeAware = false }
                runCatching { isExpandEntityReferences = false }
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
                runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            }
            val doc = factory.newDocumentBuilder().parse(xml.inputStream())
            val result = ArrayList<DavEntry>()
            val nodes = doc.getElementsByTagNameNS("DAV:", "response")
            for (index in 0 until nodes.length) {
                val element = nodes.item(index) as? org.w3c.dom.Element ?: continue
                val href = element.getElementsByTagNameNS("DAV:", "href")
                    .item(0)?.textContent?.trim().orEmpty()
                if (href.isEmpty()) continue
                val name = runCatching { Uri.parse(href).lastPathSegment }.getOrNull()
                    ?.let { Uri.decode(it) }
                    ?: href.trimEnd('/').substringAfterLast('/')
                if (name.isEmpty() || name == ".") continue
                val directory = element.getElementsByTagNameNS("DAV:", "collection").length > 0
                val modified = element.getElementsByTagNameNS("DAV:", "getlastmodified")
                    .item(0)?.textContent?.let(::parseTime) ?: 0L
                val bytes = element.getElementsByTagNameNS("DAV:", "getcontentlength")
                    .item(0)?.textContent?.toLongOrNull() ?: 0L
                result.add(DavEntry(name, directory, modified, bytes))
            }
            return result
        }
    }

    /** 读一个文件，404 返回 null。 */
    fun get(relative: String): ByteArray? =
        when (val result = getIfChanged(relative, knownTag = null)) {
            DavConditionalGet.NotFound, DavConditionalGet.NotModified -> null
            is DavConditionalGet.Hit -> result.bytes
        }

    /** 带 ETag 条件读一个文件，304 返回 [DavConditionalGet.NotModified]（零正文流量）。 */
    fun getIfChanged(relative: String, knownTag: String?): DavConditionalGet {
        val builder = Request.Builder()
            .url(url(relative))
            .get()
            .header("Authorization", authorization)
            .header("User-Agent", USER_AGENT)
        if (!knownTag.isNullOrBlank() && !knownTag.startsWith("sha256:")) {
            builder.header("If-None-Match", knownTag)
        }
        client.newCall(builder.build()).execute().use { response ->
            if (response.code == 304) return DavConditionalGet.NotModified
            if (response.code == 404) return DavConditionalGet.NotFound
            if (!response.isSuccessful) throw error(response.code, response.body?.string())
            val body = response.body ?: return DavConditionalGet.Hit(ByteArray(0), response.header("ETag").orEmpty())
            if (body.contentLength() > MAX_FILE_BYTES) throw IOException("WebDAV 文件太大")
            val bytes = body.bytes()
            val etag = response.header("ETag").orEmpty()
            return DavConditionalGet.Hit(bytes, etag)
        }
    }

    /** 覆盖上传一个文件，返回服务端给的 ETag（没有则空）。 */
    fun put(relative: String, bytes: ByteArray): String {
        if (bytes.size > MAX_FILE_BYTES) throw IOException("同步包超过 64 MB")
        val request = Request.Builder()
            .url(url(relative))
            .put(bytes.toRequestBody(BINARY_TYPE))
            .header("Authorization", authorization)
            .header("User-Agent", USER_AGENT)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw error(response.code, response.body?.string())
            return response.header("ETag").orEmpty()
        }
    }

    /** 删除一个文件，不存在也算成功。 */
    fun delete(relative: String) {
        val request = Request.Builder()
            .url(url(relative))
            .delete()
            .header("Authorization", authorization)
            .header("User-Agent", USER_AGENT)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful && response.code != 404) {
                throw error(response.code, response.body?.string())
            }
        }
    }

    private fun mkcol(target: HttpUrl) {
        val request = Request.Builder()
            .url(target)
            .method("MKCOL", null)
            .header("Authorization", authorization)
            .header("User-Agent", USER_AGENT)
            .build()
        client.newCall(request).execute().use { response ->
            // 已存在时服务器可能回 405，目录已存在也可能给 301（带斜杠），都算成功
            if (!response.isSuccessful && response.code !in setOf(301, 405)) {
                throw error(response.code, response.body?.string())
            }
        }
    }

    /** 建目录时只拼配置的目录本身，不能再叠一遍 root。 */
    private fun rootUrl(relative: String): HttpUrl {
        val builder = base.newBuilder()
        if (relative.isNotBlank()) builder.addPathSegments(relative.trim('/'))
        return builder.build()
    }

    private fun url(relative: String): HttpUrl {
        val builder = base.newBuilder()
        if (root.isNotEmpty()) builder.addPathSegments(root)
        val clean = relative.trim().trim('/')
        if (clean.isNotEmpty()) builder.addPathSegments(clean)
        return builder.build()
    }

    private fun error(code: Int, body: String?): IOException {
        val text = body?.take(300)?.replace('\n', ' ')
        return IOException(if (text.isNullOrBlank()) "WebDAV HTTP $code" else "WebDAV HTTP $code：$text")
    }

    private fun readLimited(input: java.io.InputStream, limit: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > limit) throw IOException("WebDAV 目录列表太大")
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun parseTime(text: String): Long = runCatching {
        ZonedDateTime.parse(text.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
    }.getOrDefault(0L)

    companion object {
        /** 这个地址是不是局域网（本地网络权限与 HTTP 放行都按它判断）。 */
        internal fun isLocalAddress(baseUrl: String): Boolean {
            val parsed = baseUrl.trim().trimEnd('/').toHttpUrlOrNull() ?: return false
            return isPrivateHost(parsed.host)
        }

        /** 本机、私有网段与 .local 域名。 */
        internal fun isPrivateHost(host: String): Boolean {
            val value = host.trim().lowercase()
            if (value == "localhost" || value == "::1" || value == "[::1]" ||
                value.endsWith(".local") || value.endsWith(".home.arpa")
            ) {
                return true
            }
            if (value == "10.0.2.2") return true
            if (value.contains(':')) {
                return value.startsWith("fc") || value.startsWith("fd") || value.startsWith("fe80")
            }
            val parts = value.split('.')
            if (parts.size != 4) return false
            val numbers = parts.map { it.toIntOrNull() ?: return false }
            if (numbers.any { it !in 0..255 }) return false
            return numbers[0] == 10 ||
                (numbers[0] == 172 && numbers[1] in 16..31) ||
                (numbers[0] == 192 && numbers[1] == 168) ||
                numbers[0] == 127
        }

        private const val USER_AGENT = "ZheGuangIME"
        private const val MAX_XML_BYTES = 8L * 1024 * 1024
        private const val MAX_FILE_BYTES = 64L * 1024 * 1024
        private val sharedClient = OkHttpClient.Builder()
            .proxy(java.net.Proxy.NO_PROXY)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            // WebDAV 的 301/302 可能把 PUT/PROPFIND 改成 GET，重定向直接报错更安全
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        private val XML_TYPE = "application/xml; charset=utf-8".toMediaType()
        private val BINARY_TYPE = "application/octet-stream".toMediaType()
        private const val PROPFIND_BODY =
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                "<d:propfind xmlns:d=\"DAV:\"><d:prop>" +
                "<d:getlastmodified/><d:getcontentlength/><d:resourcetype/>" +
                "</d:prop></d:propfind>"
    }
}
