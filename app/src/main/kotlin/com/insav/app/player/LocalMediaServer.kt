package com.insav.app.player

import android.util.Base64
import com.insav.data.net.Http
import com.insav.data.net.Sites
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * 本地 HTTP 媒体反代服务（对齐 iOS 版 `LocalMediaServer`，监听 http://127.0.0.1:{port}）
 *
 * 核心能力：
 * 1. 给不支持自定义 Referer / Origin / UA / Proxy 的外部播放器（VLC / MX Player / 系统播放器）
 *    或内置播放器提供无防盗链本地流地址
 * 2. 完整透传 Range / 206 Partial Content / 416 Range Not Satisfiable，支持进度条任意拖动
 * 3. 自动识别 M3U8 播放列表并重写内部相对/绝对分片与密钥 URI，保证 HLS 全程走本地代理与手动代理
 */
object LocalMediaServer {

    private data class StreamSession(
        val targetUrl: String,
        val headers: Map<String, String>,
        val userAgent: String,
    )

    private val sessions = ConcurrentHashMap<String, StreamSession>()
    private val executor = Executors.newCachedThreadPool()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var listeningPort: Int = 0

    /** 启动（若尚未运行）并注册一条需要请求头反代的流，返回 http://127.0.0.1:{port}/... */
    fun register(
        targetUrl: String,
        headers: Map<String, String>,
        isHls: Boolean = true,
        userAgent: String = Http.userAgent.ifBlank { Sites.APPLE_UA },
    ): String {
        ensureStarted()
        // 清理过多历史会话，避免内存堆积
        if (sessions.size > 32) {
            sessions.keys.take(16).forEach { sessions.remove(it) }
        }
        val token = UUID.randomUUID().toString().replace("-", "").take(16)
        sessions[token] = StreamSession(
            targetUrl = targetUrl,
            headers = headers,
            userAgent = userAgent,
        )
        val ext = if (isHls) "index.m3u8" else "video.mp4"
        return "http://127.0.0.1:$listeningPort/s/$token/$ext"
    }

    @Synchronized
    private fun ensureStarted() {
        if (serverSocket != null && serverSocket?.isClosed == false && listeningPort > 0) return
        val ss = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
        serverSocket = ss
        listeningPort = ss.localPort
        executor.execute { acceptLoop(ss) }
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed) {
            try {
                val client = ss.accept()
                executor.execute { handleClient(client) }
            } catch (_: IOException) {
                if (ss.isClosed) break
            }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            sock.soTimeout = 30_000
            val input = BufferedInputStream(sock.getInputStream())
            val output = BufferedOutputStream(sock.getOutputStream())

            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val rawPath = parts[1]

            val reqHeaders = mutableMapOf<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    reqHeaders[line.substring(0, colon).trim().lowercase()] =
                        line.substring(colon + 1).trim()
                }
            }

            if (method != "GET" && method != "HEAD") {
                writeSimpleStatus(output, 405, "Method Not Allowed")
                return
            }

            val resolved = resolveTarget(rawPath)
            if (resolved == null) {
                writeSimpleStatus(output, 404, "Not Found")
                return
            }
            val (token, session, upstreamUrl) = resolved

            val upstreamReqBuilder = Request.Builder()
                .url(upstreamUrl)
                .header("User-Agent", session.userAgent)
            if (method == "HEAD") upstreamReqBuilder.head()

            session.headers.forEach { (k, v) ->
                if (v.isNotBlank()) upstreamReqBuilder.header(k, v)
            }
            reqHeaders["range"]?.let { upstreamReqBuilder.header("Range", it) }
            reqHeaders["if-range"]?.let { upstreamReqBuilder.header("If-Range", it) }

            try {
                Http.client.newCall(upstreamReqBuilder.build()).execute().use { resp ->
                    val status = resp.code
                    val statusText = resp.message.ifBlank { reasonPhrase(status) }
                    val contentType = resp.header("Content-Type") ?: "application/octet-stream"
                    val isPlaylist = status in 200..299 && (
                        contentType.contains("mpegurl", ignoreCase = true) ||
                            upstreamUrl.contains(".m3u8", ignoreCase = true) ||
                            upstreamUrl.contains("index.txt", ignoreCase = true)
                        )

                    if (isPlaylist && method == "GET") {
                        val rawBody = resp.body?.string().orEmpty()
                        if (rawBody.trimStart().startsWith("#EXTM3U")) {
                            val rewritten = rewriteM3u8(rawBody, upstreamUrl, token)
                            val bytes = rewritten.toByteArray(Charsets.UTF_8)
                            writeHeaders(
                                output = output,
                                status = 200,
                                statusText = "OK",
                                headers = mapOf(
                                    "Content-Type" to "application/vnd.apple.mpegurl; charset=utf-8",
                                    "Content-Length" to bytes.size.toString(),
                                    "Access-Control-Allow-Origin" to "*",
                                    "Cache-Control" to "no-cache",
                                    "Connection" to "close",
                                ),
                            )
                            output.write(bytes)
                            output.flush()
                            return
                        } else {
                            val bytes = rawBody.toByteArray(Charsets.UTF_8)
                            writeHeaders(
                                output = output,
                                status = status,
                                statusText = statusText,
                                headers = mapOf(
                                    "Content-Type" to contentType,
                                    "Content-Length" to bytes.size.toString(),
                                    "Connection" to "close",
                                ),
                            )
                            output.write(bytes)
                            output.flush()
                            return
                        }
                    }

                    val respHeaders = linkedMapOf<String, String>()
                    val normalizedCt = if (
                        (upstreamUrl.contains("deliveries", ignoreCase = true) || upstreamUrl.contains("seg-", ignoreCase = true)) &&
                        (contentType.startsWith("font/", ignoreCase = true) || contentType.startsWith("image/", ignoreCase = true))
                    ) {
                        if (upstreamUrl.contains("woff2", ignoreCase = true) || upstreamUrl.contains("seg-", ignoreCase = true)) {
                            "video/mp2t"
                        } else {
                            "application/octet-stream"
                        }
                    } else {
                        contentType
                    }
                    respHeaders["Content-Type"] = normalizedCt
                    resp.header("Content-Length")?.let { respHeaders["Content-Length"] = it }
                    resp.header("Content-Range")?.let { respHeaders["Content-Range"] = it }
                    respHeaders["Accept-Ranges"] = resp.header("Accept-Ranges") ?: "bytes"
                    respHeaders["Access-Control-Allow-Origin"] = "*"
                    respHeaders["Connection"] = "close"

                    writeHeaders(output, status, statusText, respHeaders)
                    if (method == "GET") {
                        resp.body?.byteStream()?.use { stream ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                val read = stream.read(buf)
                                if (read == -1) break
                                output.write(buf, 0, read)
                            }
                        }
                    }
                    output.flush()
                }
            } catch (e: Exception) {
                runCatching {
                    writeSimpleStatus(output, 502, "Bad Gateway", e.message ?: "Upstream error")
                }
            }
        }
    }

    private fun resolveTarget(rawPath: String): Triple<String, StreamSession, String>? {
        val pathOnly = rawPath.substringBefore("?")
        val query = rawPath.substringAfter("?", "")

        // /s/{token}/index.m3u8
        if (pathOnly.startsWith("/s/")) {
            val segs = pathOnly.removePrefix("/s/").split("/")
            val token = segs.firstOrNull() ?: return null
            val session = sessions[token] ?: return null
            return Triple(token, session, session.targetUrl)
        }

        // /p/{token}?u={urlEncodedBase64}
        if (pathOnly.startsWith("/p/")) {
            val token = pathOnly.removePrefix("/p/").substringBefore("/")
            val session = sessions[token] ?: return null
            val uParam = query.split("&")
                .firstOrNull { it.startsWith("u=") }
                ?.removePrefix("u=")
                ?: return null
            val decoded = runCatching {
                val rawB64 = URLDecoder.decode(uParam, "UTF-8")
                String(Base64.decode(rawB64, Base64.URL_SAFE or Base64.NO_WRAP), Charsets.UTF_8)
            }.getOrNull() ?: return null
            return Triple(token, session, decoded)
        }
        return null
    }

    /** 重写 M3U8 中所有分片、子清单与 #EXT-X-KEY / #EXT-X-MAP URI 指向本机反代 */
    private fun rewriteM3u8(playlist: String, baseUrl: String, token: String): String {
        val baseUri = runCatching { URI(baseUrl) }.getOrNull()
        val uriAttrRegex = Regex("""URI="([^"]+)"""")

        fun proxyUrlFor(rawRef: String): String {
            val abs = resolveAbsoluteUrl(baseUri, rawRef.trim())
            val b64 = Base64.encodeToString(abs.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP)
            val enc = URLEncoder.encode(b64, "UTF-8")
            return "http://127.0.0.1:$listeningPort/p/$token?u=$enc"
        }

        return playlist.lineSequence().joinToString("\n") { line ->
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> line
                trimmed.startsWith("#") -> {
                    if (trimmed.contains("URI=\"")) {
                        uriAttrRegex.replace(line) { m ->
                            """URI="${proxyUrlFor(m.groupValues[1])}""""
                        }
                    } else {
                        line
                    }
                }
                else -> proxyUrlFor(trimmed)
            }
        }
    }

    private fun resolveAbsoluteUrl(baseUri: URI?, ref: String): String {
        if (ref.startsWith("http://") || ref.startsWith("https://")) return ref
        if (baseUri == null) return ref
        return runCatching { baseUri.resolve(ref).toString() }.getOrDefault(ref)
    }

    private fun readLine(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (baos.size() == 0) null else baos.toString("UTF-8")
            }
            if (b == '\n'.code) {
                val bytes = baos.toByteArray()
                val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, Charsets.UTF_8)
            }
            baos.write(b)
            prev = b
        }
    }

    private fun writeHeaders(
        output: BufferedOutputStream,
        status: Int,
        statusText: String,
        headers: Map<String, String>,
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append(' ').append(statusText).append("\r\n")
        headers.forEach { (k, v) ->
            sb.append(k).append(": ").append(v).append("\r\n")
        }
        sb.append("\r\n")
        output.write(sb.toString().toByteArray(Charsets.UTF_8))
    }

    private fun writeSimpleStatus(
        output: BufferedOutputStream,
        status: Int,
        statusText: String,
        body: String = statusText,
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        writeHeaders(
            output = output,
            status = status,
            statusText = statusText,
            headers = mapOf(
                "Content-Type" to "text/plain; charset=utf-8",
                "Content-Length" to bytes.size.toString(),
                "Connection" to "close",
            ),
        )
        output.write(bytes)
        output.flush()
    }

    private fun reasonPhrase(code: Int): String = when (code) {
        200 -> "OK"
        206 -> "Partial Content"
        302 -> "Found"
        403 -> "Forbidden"
        404 -> "Not Found"
        416 -> "Range Not Satisfiable"
        else -> "Status $code"
    }
}
