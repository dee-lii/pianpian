package com.insav.data.parsers

import com.insav.data.model.PlayResult
import com.insav.data.model.PlayStream
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * WebView 拦截契约（对齐 iOS 版 InterceptionMonitor 行为）
 *
 * XtremeStream 的 proto_api 带 vt 签名校验（签名在浏览器 JS 上下文生成，
 * 依赖 cookie + boot token + 浏览器环境），纯 HTTP 复刻会 403 forbidden-vt。
 * iOS 版的方案：WKWebView 加载 iframe 播放页，拦截 WKWebView 发出的真实
 * 网络请求，抓取 .m3u8 播放地址。
 */
object WebViewIntercept {
    const val TYPE = "webview"
    const val TYPE_EMBED = "embed"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    /** 判断某条流是否需要 WebView 拦截 */
    fun isInterceptStream(stream: PlayStream): Boolean =
        stream.type == TYPE || stream.type == TYPE_EMBED

    /** 判断 PlayResult 是否仅能走 WebView 拦截（所有可用流都是 webview/embed 型） */
    fun needsIntercept(result: PlayResult): Boolean =
        result.streams.isNotEmpty() && result.streams.all { isInterceptStream(it) }

    /** 构造一个 WebView 拦截型 PlayResult */
    fun of(site: String, id: String, embedUrl: String): PlayResult = PlayResult(
        site = site,
        id = id,
        streams = listOf(PlayStream(label = "WebView 嗅探播放", url = embedUrl, type = TYPE)),
    )

    /** shouldInterceptRequest 里的匹配规则 */
    fun isStreamUrl(url: String): Boolean =
        url.contains(".m3u8", ignoreCase = true) ||
            url.contains("/hls/", ignoreCase = true) ||
            url.contains("deliveries", ignoreCase = true)

    /** 类型安全序列化 PlayResult */
    fun encodePlayResult(result: PlayResult): String = json.encodeToString(result)

    /** 类型安全反序列化 PlayResult */
    fun decodePlayResult(playResultJson: String): PlayResult? = try {
        json.decodeFromString<PlayResult>(playResultJson)
    } catch (_: Exception) {
        null
    }

    /** 从 PlayResult JSON 里提取 embed 地址（webview/embed 型流） */
    fun extractEmbed(playResultJson: String): String? {
        decodePlayResult(playResultJson)?.let { res ->
            return res.streams.firstOrNull { isInterceptStream(it) }?.url
                ?: res.streams.firstOrNull { it.url.startsWith("http") }?.url
        }
        return Regex("\"url\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").findAll(playResultJson)
            .map { it.groupValues[1].replace("\\/", "/").replace("\\u0026", "&") }
            .firstOrNull { it.startsWith("http") }
    }
}
