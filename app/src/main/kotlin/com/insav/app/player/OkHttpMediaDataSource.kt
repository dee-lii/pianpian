package com.insav.app.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.insav.data.net.Http
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream

/**
 * 基于全局 OkHttpClient（Http.client）的 Media3 DataSource。
 * 使 ExoPlayer 的 HLS / MP4 拉流与爬虫、封面图共享同一套手动代理（HTTP/SOCKS5）、TLS 与 CookieJar。
 */
@OptIn(UnstableApi::class)
class OkHttpMediaDataSource(
    private val callFactoryProvider: () -> Call.Factory,
    private val userAgent: String,
    private val defaultHeaders: Map<String, String>,
) : BaseDataSource(/* isNetwork = */ true) {

    private var dataSpec: DataSpec? = null
    private var response: Response? = null
    private var inputStream: InputStream? = null
    private var opened = false
    private var bytesToRead: Long = C.LENGTH_UNSET.toLong()
    private var bytesRead: Long = 0L

    override fun open(dataSpec: DataSpec): Long {
        this.dataSpec = dataSpec
        bytesRead = 0L
        bytesToRead = 0L
        transferInitializing(dataSpec)

        val request = buildRequest(dataSpec)
        val resp = try {
            callFactoryProvider().newCall(request).execute()
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                dataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            )
        }
        response = resp

        val code = resp.code
        if (!resp.isSuccessful) {
            val headers = resp.headers.toMultimap()
            val errorBody = runCatching { resp.body?.bytes() }.getOrNull() ?: ByteArray(0)
            closeConnectionQuietly()
            throw HttpDataSource.InvalidResponseCodeException(
                code,
                resp.message,
                null,
                headers,
                dataSpec,
                errorBody,
            )
        }

        val body = resp.body ?: run {
            closeConnectionQuietly()
            throw HttpDataSource.HttpDataSourceException(
                "Empty response body",
                dataSpec,
                androidx.media3.common.PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            )
        }

        inputStream = body.byteStream()
        val contentLength = body.contentLength()
        bytesToRead = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            contentLength != -1L -> contentLength
            else -> C.LENGTH_UNSET.toLong()
        }

        opened = true
        transferStarted(dataSpec)
        return bytesToRead
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesToRead != C.LENGTH_UNSET.toLong()) {
            val remaining = bytesToRead - bytesRead
            if (remaining <= 0L) return C.RESULT_END_OF_INPUT
            val toRead = minOf(length.toLong(), remaining).toInt()
            return readInternal(buffer, offset, toRead)
        }
        return readInternal(buffer, offset, length)
    }

    private fun readInternal(buffer: ByteArray, offset: Int, length: Int): Int {
        val stream = inputStream ?: return C.RESULT_END_OF_INPUT
        val read = try {
            stream.read(buffer, offset, length)
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                dataSpec!!,
                HttpDataSource.HttpDataSourceException.TYPE_READ,
            )
        }
        if (read == -1) return C.RESULT_END_OF_INPUT
        bytesRead += read
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = response?.request?.url?.toString()?.let(Uri::parse) ?: dataSpec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> {
        val raw = response?.headers?.toMultimap() ?: return emptyMap()
        val url = response?.request?.url?.toString().orEmpty()
        // GetAV 等站点会把标准 MPEG-TS 分片伪装为 .woff2 (Content-Type: font/woff2)，规范为 video/mp2t 避免 Media3 嗅探误判
        if (url.contains("deliveries", ignoreCase = true) || url.contains("seg-", ignoreCase = true)) {
            val ct = response?.header("Content-Type").orEmpty()
            if (ct.startsWith("font/", ignoreCase = true) || ct.startsWith("image/", ignoreCase = true)) {
                val fixed = raw.toMutableMap()
                val targetMime = if (url.contains("woff2", ignoreCase = true) || url.contains("seg-", ignoreCase = true)) {
                    "video/mp2t"
                } else {
                    "application/octet-stream"
                }
                fixed.keys.filter { it.equals("content-type", ignoreCase = true) }.forEach { fixed.remove(it) }
                fixed["Content-Type"] = listOf(targetMime)
                return fixed
            }
        }
        return raw
    }

    override fun close() {
        if (opened) {
            opened = false
            transferEnded()
        }
        closeConnectionQuietly()
        dataSpec = null
    }

    private fun buildRequest(dataSpec: DataSpec): Request {
        val builder = Request.Builder()
            .url(dataSpec.uri.toString())
            .header("User-Agent", userAgent)

        defaultHeaders.forEach { (k, v) ->
            if (v.isNotBlank()) builder.header(k, v)
        }
        dataSpec.httpRequestHeaders.forEach { (k, v) ->
            builder.header(k, v)
        }

        // 支持 Range 断点续传与进度拖动
        if (dataSpec.position != 0L || dataSpec.length != C.LENGTH_UNSET.toLong()) {
            val rangeEnd = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                (dataSpec.position + dataSpec.length - 1).toString()
            } else {
                ""
            }
            builder.header("Range", "bytes=${dataSpec.position}-$rangeEnd")
        }

        return builder.build()
    }

    private fun closeConnectionQuietly() {
        runCatching { inputStream?.close() }
        inputStream = null
        runCatching { response?.close() }
        response = null
    }

    class Factory(
        private val userAgent: String,
        private val defaultHeaders: Map<String, String> = emptyMap(),
        private val callFactoryProvider: () -> Call.Factory = { Http.client },
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            OkHttpMediaDataSource(callFactoryProvider, userAgent, defaultHeaders)
    }
}
