package com.insav.data.players

import com.insav.data.model.PlayResult
import com.insav.data.model.PlayStream
import com.insav.data.net.Http
import com.insav.data.net.Sites
import com.insav.data.parsers.ParseException
import java.net.URI

/**
 * 独立 HELVID 播放器前端（对齐 iOS 逆向 0x1001f7c90 / 0x1001f7dcc）
 *
 * 服务对象：SupJav、无码站（Upload18 / HELVID 共用前端）。
 * 负责拉取播放页（如 https://upload18.to/play/index/{code} 或 upload18.org），
 * 提取 window.PLAYER_CONFIG 中的「helvid · 签名直连」与「helvid · alternate720」线路，
 * 并动态附带真实嵌入页 origin 作为 Referer，避免域名轮换触发 403。
 */
object HelvidPlayer {

    /**
     * 解析 HELVID 嵌入播放页，返回多条可用 HLS 线路。
     */
    fun resolve(
        site: String,
        videoId: String,
        embedUrl: String?,
        pageReferer: String,
    ): PlayResult {
        val targetEmbed = embedUrl?.takeIf { it.isNotBlank() }
            ?: (Sites.UPLOAD18_PLAY + videoId.trim().trimEnd('/').substringAfterLast("/"))
        val embedOrigin = extractOriginReferer(targetEmbed)
        // 注意：upload18 会检测 Sec-Fetch-Dest: document 防地址栏直访并隐藏 PLAYER_CONFIG，
        // 必须按 iframe 嵌入方式请求（Sec-Fetch-Dest: iframe + Referer）
        val html = Http.get(
            targetEmbed,
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.8",
            "Referer" to pageReferer,
            "Sec-Fetch-Dest" to "iframe",
            "Sec-Fetch-Mode" to "navigate",
            "Sec-Fetch-Site" to "cross-site",
        )
        val streams = parsePlayerHtml(html, embedOrigin)
        if (streams.isEmpty()) {
            throw ParseException("HELVID 播放页未返回可用流: $targetEmbed")
        }
        return PlayResult(site = site, id = videoId, streams = streams)
    }

    /** 从 HELVID 播放页 HTML 提取全部线路（无网络纯逻辑，便于单测） */
    fun parsePlayerHtml(html: String, embedOrigin: String = "https://upload18.to/"): List<PlayStream> {
        val cfg = extractPlayerConfig(html)
        val streams = mutableListOf<PlayStream>()
        val originNoSlash = embedOrigin.trimEnd('/')
        val baseHeaders = buildMap {
            if (embedOrigin.isNotBlank()) put("Referer", embedOrigin)
            if (originNoSlash.startsWith("http")) put("Origin", originNoSlash)
        }

        cfg["m3u8"]?.takeIf { it.isNotBlank() }?.let { url ->
            streams += PlayStream(
                label = "helvid · 签名直连",
                url = url,
                type = "hls",
                quality = 1080,
                referer = embedOrigin,
                headers = baseHeaders,
            )
        }
        cfg["alternate720"]?.takeIf { it.isNotBlank() }?.let { url ->
            if (streams.none { it.url == url }) {
                streams += PlayStream(
                    label = "helvid · alternate720",
                    url = url,
                    type = "hls",
                    quality = 720,
                    referer = embedOrigin,
                    headers = baseHeaders,
                )
            }
        }
        // 兜底：正则扫描页面中直接暴露（或 JSON 转义斜杠）的 m3u8 链接
        if (streams.isEmpty()) {
            val unescapedHtml = html.replace("\\/", "/").replace("\\u0026", "&")
            Regex("""https?://[^"'\s]+\.m3u8[^"'\s]*""").findAll(unescapedHtml).forEach { m ->
                val url = m.value.unescapeJson()
                if (streams.none { it.url == url }) {
                    streams += PlayStream(
                        label = "helvid · HLS",
                        url = url,
                        type = "hls",
                        referer = embedOrigin,
                        headers = baseHeaders,
                    )
                }
            }
        }
        return streams
    }

    /** 提取 window.PLAYER_CONFIG = {...} JSON 字段（注意 Android ICU 引擎要求显式转义 \}） */
    fun extractPlayerConfig(html: String): Map<String, String> {
        val m = Regex("""window\.PLAYER_CONFIG\s*=\s*\{([\s\S]*?)\};""").find(html) ?: return emptyMap()
        val body = m.groupValues[1]
        val out = mutableMapOf<String, String>()
        for (key in listOf("m3u8", "alternate720", "videoHash", "videoKey", "vodId")) {
            val km = Regex(""""$key"\s*:\s*"((?:[^"\\]|\\.)*)"""").find(body) ?: continue
            out[key] = km.groupValues[1].unescapeJson()
        }
        return out
    }

    fun extractOriginReferer(url: String): String = try {
        val uri = URI(url)
        if (!uri.scheme.isNullOrBlank() && !uri.authority.isNullOrBlank()) {
            "${uri.scheme}://${uri.authority}/"
        } else {
            "https://upload18.to/"
        }
    } catch (_: Exception) {
        "https://upload18.to/"
    }

    private fun String.unescapeJson(): String = this
        .replace("\\/", "/")
        .replace("\\u0026", "&")
        .replace("\\\"", "\"")
        .replace("\\\\", "\\")
}
