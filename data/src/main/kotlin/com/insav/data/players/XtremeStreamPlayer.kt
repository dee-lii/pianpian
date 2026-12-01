package com.insav.data.players

import com.insav.data.model.PlayResult
import com.insav.data.model.PlayStream
import com.insav.data.net.Http
import com.insav.data.net.Sites
import com.insav.data.parsers.WebViewIntercept
import java.net.URLEncoder

/**
 * 独立 XtremeStream 播放器前端（对齐 iOS 逆向 0x10011cb90）
 *
 * 线路节点：perv / pervm1 / pervm2 / pervl5 / pervl6 .xtremestream.xyz
 * 解析流程：
 * 1) 从 iframe 提取 32 位 hex dataId 与 origin
 * 2) 尝试拉取 iframe 播放页提取 JS `boot('<32hex>', '<vt>')` 签名，再请求 proto_api / castmedia 兜底
 * 3) 多节点尝试直连 proto_api（含 X-XS-P 头）
 * 4) 若均被浏览器 JS 动态 vt 拦截，则回落为 WebViewIntercept 嗅探模式
 */
object XtremeStreamPlayer {

    private val DATA_ID_REGEX = Regex("""[?&]data=([0-9a-fA-F]{32})""")
    private val ORIGIN_REGEX = Regex("""^(https?://[^/]+)""")
    private val BOOT_REGEX = Regex("""boot\(\s*["']?[0-9a-fA-F]{32}["']?\s*,\s*["']([^"']+)["']""")
    private val VARIANT_REGEX = Regex("""#EXT-X-STREAM-INF:[^\n]*RESOLUTION=(\d+)x(\d+)[^\n]*\n(\S+)""")

    fun resolve(
        site: String,
        videoId: String,
        embedUrl: String,
        pageReferer: String = Sites.PERVERZIJA + "/",
    ): PlayResult {
        val dataId = DATA_ID_REGEX.find(embedUrl)?.groupValues?.get(1)
        val origin = ORIGIN_REGEX.find(embedUrl)?.groupValues?.get(1) ?: Sites.XTREME_HOSTS[0]

        if (dataId != null) {
            // 1) 尝试加载播放页，探测内嵌 m3u8 或 boot('32hex', 'vt') 静态签名
            val bootVt = runCatching {
                val pageHtml = Http.get(embedUrl, *Http.browserNavigationHeaders(referer = pageReferer))
                // 页面若直接暴露 m3u8 则直接返回
                val directM3u8 = Regex("""https?://[^"'\s]+\.m3u8[^"'\s]*""").find(pageHtml)?.value
                if (!directM3u8.isNullOrBlank()) {
                    return PlayResult(
                        site = site,
                        id = videoId,
                        streams = listOf(
                            PlayStream(
                                label = "XtremeStream · 直连 HLS",
                                url = directM3u8,
                                type = "hls",
                                referer = "$origin/",
                                headers = mapOf("Referer" to "$origin/", "Origin" to origin),
                            )
                        ),
                    )
                }
                extractBootSignature(pageHtml)
            }.getOrNull()

            val candidateHosts = listOf(origin) + Sites.XTREME_HOSTS.filter { it != origin }

            // 2) 遍历四台 XtremeStream 线路，优先带 boot vt，随后尝试 _b=boot0 和 castmedia 兜底
            for (host in candidateHosts) {
                val attempts = buildList {
                    if (!bootVt.isNullOrBlank()) {
                        val encVt = URLEncoder.encode(bootVt, "UTF-8")
                        add("$host/player/proto_api.php?data=$dataId&vt=$encVt")
                        add("$host/player/proto_api.php?data=$dataId&op=castmedia&q=$encVt")
                    }
                    add("$host/player/proto_api.php?_b=boot0&data=$dataId")
                }
                for (apiUrl in attempts) {
                    try {
                        val body = Http.get(
                            apiUrl,
                            "X-XS-P" to "1",
                            "Referer" to embedUrl,
                            "Origin" to host,
                        )
                        val streams = parseProtoApi(body, host, "$host/")
                        if (streams.isNotEmpty()) {
                            return PlayResult(site = site, id = videoId, streams = streams)
                        }
                    } catch (_: Exception) {
                        // forbidden-vt / 403 → 继续尝试下一节点或回退 WebView 嗅探
                    }
                }
            }

            // 3) 均需要动态 JS vt 签名 → 回落 WebView 拦截嗅探
            return WebViewIntercept.of(site, videoId, embedUrl)
        }

        // 无 32hex dataId 时直接扫描播放页，兜底 WebView 嗅探
        val page = runCatching {
            Http.get(embedUrl, *Http.browserNavigationHeaders(referer = pageReferer))
        }.getOrDefault("")
        val m3u8 = Regex("""https?://[^"'\s]+\.m3u8[^"'\s]*""").find(page)?.value
            ?: return WebViewIntercept.of(site, videoId, embedUrl)
        return PlayResult(
            site = site,
            id = videoId,
            streams = listOf(
                PlayStream(
                    label = "HLS · XtremeStream 自适应码率（兜底）",
                    url = m3u8,
                    type = "hls",
                    referer = "$origin/",
                    headers = mapOf("Referer" to "$origin/", "Origin" to origin),
                )
            ),
        )
    }

    /** 提取播放页中 JS `boot('<32hex>', '<signature>')` 的第二参数 */
    fun extractBootSignature(html: String): String? =
        BOOT_REGEX.find(html)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }

    /** 解析 proto_api 响应：Master Playlist 或 JSON */
    fun parseProtoApi(
        body: String,
        origin: String,
        referer: String = "$origin/",
    ): List<PlayStream> {
        val out = mutableListOf<PlayStream>()
        val trimmed = body.trim()
        val reqHeaders = mapOf("Referer" to referer, "Origin" to origin.trimEnd('/'))

        if (trimmed.startsWith("#EXTM3U") || trimmed.contains("#EXT-X-STREAM-INF")) {
            VARIANT_REGEX.findAll(trimmed).forEach { m ->
                val (_, h, rel) = m.destructured
                val url = if (rel.startsWith("http")) rel else origin + (if (rel.startsWith("/")) "" else "/") + rel
                out += PlayStream(
                    label = "${h}p",
                    url = url,
                    type = "hls",
                    quality = h.toIntOrNull(),
                    referer = referer,
                    headers = reqHeaders,
                )
            }
            if (out.isEmpty()) {
                out += PlayStream(
                    label = "HLS · XtremeStream 自适应码率（兜底）",
                    url = origin,
                    type = "hls",
                    referer = referer,
                    headers = reqHeaders,
                )
            }
            return out.sortedByDescending { it.quality ?: 0 }
        }

        // JSON 形式：提取 file / url / src
        Regex(""""(?:file|url|src)"\s*:\s*"((?:[^"\\]|\\.)*)"""").findAll(body).forEach { m ->
            val u = m.groupValues[1].replace("\\/", "/").replace("\\u0026", "&")
            if (u.contains("m3u8") || u.contains(".mp4")) {
                out += PlayStream(
                    label = if (u.contains("m3u8")) "XtremeStream · HLS" else "XtremeStream · MP4",
                    url = u,
                    type = if (u.contains("m3u8")) "hls" else "mp4",
                    referer = referer,
                    headers = reqHeaders,
                )
            }
        }
        return out
    }
}
