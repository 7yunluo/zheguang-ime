// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.desktop

import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import javax.xml.parsers.DocumentBuilderFactory

/** WebDAV 上的一个条目。 */
internal data class DavEntry(
    val name: String,
    val directory: Boolean,
    val lastModified: Long,
    val bytes: Long,
)

/** WebDAV 带 ETag 条件请求的结果。 */
internal sealed interface DavConditionalGet {
    data object NotModified : DavConditionalGet
    data object NotFound : DavConditionalGet
    data class Hit(val bytes: ByteArray, val etag: String) : DavConditionalGet
}

/**
 * 最小 WebDAV 客户端：建目录、列目录、上传、下载。
 *
 * `HttpClient` 也带不了 PROPFIND / MKCOL，两者都按自定义方法手工构造请求。
 */
internal class WebDavClient(
    baseUrl: String,
    private val username: String,
    private val password: String,
    rootPath: String,
    timeoutSeconds: Int,
) {

    private val root = rootPath.trim().trim('/')
    private val base: URI = run {
        val url = baseUrl.trim().trimEnd('/')
        val uri = runCatching { URI.create(url) }.getOrElse { throw IOException("WebDAV 服务器地址不对") }
        if (uri.scheme == "http" && !isPrivateHost(uri.host.orEmpty())) {
            throw IOException("公网 WebDAV 请使用 HTTPS；局域网地址才允许 HTTP")
        }
        uri
    }
    private val timeout: Duration = Duration.ofSeconds(timeoutSeconds.coerceIn(5, 600).toLong())
    private val client: HttpClient = sharedClient
    private val authorization: String =
        "Basic " + Base64.getEncoder().encodeToString("$username:$password".toByteArray(Charsets.UTF_8))

    /** 建好配置的目录，顺带确认账号能登录。 */
    fun ensureRoot() = ensureDirectory("")

    /** 在配置目录下再建一层子目录。 */
    fun ensureDirectory(relative: String) {
        val segments = ArrayList<String>()
        if (root.isNotEmpty()) {
            segments.addAll(root.split('/').filter { it.isNotBlank() })
        }
        segments.addAll(relative.trim('/').split('/').filter { it.isNotBlank() })
        val prefix = ArrayList<String>(segments.size)
        for (segment in segments) {
            prefix.add(segment)
            mkcol(buildRaw(prefix))
        }
    }

    /** 列目录，返回名字、是否目录、修改时间与大小。 */
    fun list(relative: String = ""): List<DavEntry> {
        val request = HttpRequest.newBuilder(directoryUri(relative))
            .method("PROPFIND", HttpRequest.BodyPublishers.ofString(PROPFIND_BODY))
            .timeout(timeout)
            .header("Authorization", authorization)
            .header("Depth", "1")
            .header("Content-Type", "application/xml; charset=utf-8")
            .header("User-Agent", USER_AGENT)
            .build()
        val response = send(request)
        if (response.statusCode() !in 200..299) throw error(response)
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { isXIncludeAware = false }
            runCatching { isExpandEntityReferences = false }
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
        }
        val doc = factory.newDocumentBuilder()
            .parse(java.io.ByteArrayInputStream(response.body()))
        val nodes = doc.getElementsByTagNameNS("DAV:", "response")
        val result = ArrayList<DavEntry>(nodes.length)
        for (index in 0 until nodes.length) {
            val element = nodes.item(index) as? org.w3c.dom.Element ?: continue
            val href = element.getElementsByTagNameNS("DAV:", "href")
                .item(0)?.textContent?.trim().orEmpty()
            if (href.isEmpty()) continue
            val name = URLDecoder.decode(
                href.trimEnd('/').substringAfterLast('/'),
                Charsets.UTF_8,
            )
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

    /** 读一个文件，404 返回 null。 */
    fun get(relative: String): ByteArray? =
        when (val result = getIfChanged(relative, knownTag = null)) {
            DavConditionalGet.NotFound, DavConditionalGet.NotModified -> null
            is DavConditionalGet.Hit -> result.bytes
        }

    /** 带 ETag 条件读一个文件，304 返回 [DavConditionalGet.NotModified]。 */
    fun getIfChanged(relative: String, knownTag: String?): DavConditionalGet {
        val builder = HttpRequest.newBuilder(uri(relative))
            .GET()
            .timeout(timeout)
            .header("Authorization", authorization)
            .header("User-Agent", USER_AGENT)
        if (!knownTag.isNullOrBlank() && !knownTag.startsWith("sha256:")) {
            builder.header("If-None-Match", knownTag)
        }
        val response = send(builder.build())
        if (response.statusCode() == 304) return DavConditionalGet.NotModified
        if (response.statusCode() == 404) return DavConditionalGet.NotFound
        if (response.statusCode() !in 200..299) throw error(response)
        val etag = response.headers().firstValue("ETag").orElse("")
        return DavConditionalGet.Hit(response.body(), etag)
    }

    /** 覆盖上传一个文件，返回服务端给的 ETag（没有则空）。 */
    fun put(relative: String, bytes: ByteArray): String {
        if (bytes.size > MAX_FILE_BYTES) throw IOException("同步包超过 64 MB")
        val request = HttpRequest.newBuilder(uri(relative))
            .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes))
            .timeout(timeout)
            .header("Authorization", authorization)
            .header("Content-Type", "application/octet-stream")
            .header("User-Agent", USER_AGENT)
            .build()
        val response = send(request)
        if (response.statusCode() !in 200..299) throw error(response)
        return response.headers().firstValue("ETag").orElse("")
    }

    /** 删除一个文件，不存在也算成功。 */
    fun delete(relative: String) {
        val request = HttpRequest.newBuilder(uri(relative))
            .DELETE()
            .timeout(timeout)
            .header("Authorization", authorization)
            .header("User-Agent", USER_AGENT)
            .build()
        val response = send(request)
        if (response.statusCode() !in 200..299 && response.statusCode() != 404) {
            throw error(response)
        }
    }

    private fun mkcol(target: URI) {
        val request = HttpRequest.newBuilder(target)
            .method("MKCOL", HttpRequest.BodyPublishers.noBody())
            .timeout(timeout)
            .header("Authorization", authorization)
            .header("User-Agent", USER_AGENT)
            .build()
        val response = send(request)
        // 已存在时部分服务器回 405，目录带斜杠时会 301，都算成功
        if (response.statusCode() !in 200..299 && response.statusCode() !in setOf(301, 405)) {
            throw error(response)
        }
    }

    private fun send(request: HttpRequest): HttpResponse<ByteArray> = try {
        client.send(request, HttpResponse.BodyHandlers.ofByteArray())
    } catch (e: IOException) {
        throw IOException("WebDAV 请求失败：${e.message}", e)
    }

    /** 建目录时只拼配置的目录本身，不能再叠一遍 root。 */
    private fun uri(relative: String): URI {
        val segments = ArrayList<String>()
        if (relative.isNotBlank()) segments.addAll(relative.trim('/').split('/'))
        return build(segments)
    }

    /** 列目录要带末尾斜杠，否则 Apache 会 301 到带斜杠的地址。 */
    private fun directoryUri(relative: String): URI {
        val target = uri(relative).toString()
        return URI.create(if (target.endsWith("/")) target else "$target/")
    }

    private fun build(extra: List<String>): URI {
        val all = ArrayList<String>()
        if (root.isNotEmpty()) all.addAll(root.split('/'))
        all.addAll(extra)
        return buildRaw(all)
    }

    private fun buildRaw(segments: List<String>): URI {
        val builder = StringBuilder(base.toString())
        for (segment in segments) {
            if (segment.isBlank()) continue
            if (!builder.endsWith("/")) builder.append('/')
            builder.append(encode(segment))
        }
        return URI.create(builder.toString())
    }

    private fun error(response: HttpResponse<ByteArray>): IOException {
        val text = response.body().toString(Charsets.UTF_8).take(300).replace('\n', ' ').trim()
        return IOException(if (text.isEmpty()) "WebDAV HTTP ${response.statusCode()}" else "WebDAV HTTP ${response.statusCode()}：$text")
    }

    private fun parseTime(text: String): Long = runCatching {
        ZonedDateTime.parse(text.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
    }.getOrDefault(0L)

    companion object {
        private const val USER_AGENT = "ZheGuangSync"
        private const val MAX_FILE_BYTES = 64L * 1024 * 1024
        private val sharedClient: HttpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(20))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build()
        private const val PROPFIND_BODY =
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                "<d:propfind xmlns:d=\"DAV:\"><d:prop>" +
                "<d:getlastmodified/><d:getcontentlength/><d:resourcetype/>" +
                "</d:prop></d:propfind>"

        private fun encode(segment: String): String =
            URLEncoder.encode(segment, Charsets.UTF_8).replace("+", "%20")

        /** 这个地址是不是局域网（本机、私有网段与 .local）。 */
        internal fun isLocalAddress(baseUrl: String): Boolean {
            val uri = runCatching { URI.create(baseUrl.trim().trimEnd('/')) }.getOrNull() ?: return false
            return isPrivateHost(uri.host.orEmpty())
        }

        /** 本机、私有网段与 .local 域名。 */
        private fun isPrivateHost(host: String): Boolean {
            val value = host.trim().lowercase()
            if (value.isEmpty()) return false
            if (value == "localhost" || value == "::1" || value == "[::1]" ||
                value.endsWith(".local") || value.endsWith(".home.arpa")
            ) {
                return true
            }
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
    }
}
