package com.insav.data.parsers

import com.insav.data.model.*
import com.insav.data.net.Http
import com.insav.data.net.Sites
import com.insav.data.net.isCloudflareChallenge
import org.jsoup.Jsoup

/**
 * GetAV 解析器（Next.js App Router 站，SSR + RSC 协议）
 *
 * 列表： /zh (首页) /zh/search?q={kw} /zh/videos/{id}
 * 数据： 携带标准浏览器导航头即可直接返回 200 SSR HTML + Next.js RSC Flight payload；
 *       列表项内嵌在 RSC JSON 中（id / title / localImg / durationFormatted），
 *       详情页内嵌 videoSources（static.worldstatic.com/cdn/assets/deliveries/.../index.txt HLS 流）。
 */
class GetavParser {

    /** 最近访问过的详情页 HTML 缓存：避免 detail() 成功后再点播放重复请求触发 CF 403 或超时 */
    private val detailHtmlCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** WebView 过盾后调用：注入单个 cookie */
    fun injectCookie(name: String, value: String) {
        Http.cookieJar.inject("getav.net", name, value, domain = "getav.net")
    }

    /** WebView 过盾后调用：批量注入 CookieManager 返回的整串 Cookie */
    fun injectCookieHeader(cookieHeader: String): Int =
        Http.cookieJar.injectCookieHeader("getav.net", cookieHeader)

    // ---------- 页面请求 ----------

    private fun page(url: String, referer: String? = null): String {
        val html = try {
            Http.get(url, *Http.browserNavigationHeaders(referer = referer))
        } catch (e: Http.HttpException) {
            if (e.code == 403 || e.code == 503 || isCloudflareChallenge(e.snippet)) {
                throw CloudflareException(url)
            }
            throw e
        }
        if (isCloudflareChallenge(html)) throw CloudflareException(url)
        return html
    }

    // ---------- 列表 ----------

    fun latest(page: Int = 1): VideoPage {
        val url = if (page <= 1) Sites.GETAV + "/zh" else Sites.GETAV + "/zh?page=$page"
        val html = page(url, referer = if (page > 1) Sites.GETAV + "/zh" else null)
        return parseListHtml(html, page)
    }

    fun search(keyword: String, page: Int = 1): VideoPage {
        val url = Sites.GETAV + "/zh/search?q=${enc(keyword)}" + if (page > 1) "&page=$page" else ""
        val html = page(url, referer = Sites.GETAV + "/zh")
        return parseListHtml(html, page)
    }

    /** 解析 SSR HTML 与 Next.js RSC Flight payload */
    fun parseListHtml(html: String, page: Int = 1): VideoPage {
        val cards = mutableListOf<VideoCard>()
        val seenIds = HashSet<String>()

        // 1) 优先从 RSC payload（已转义或未转义 JSON）提取完整卡片（含高清 localImg 封面与时长）
        val normalized = normalizeRscPayload(html)
        val movieObjRe = Regex(
            """"id"\s*:\s*"([A-Za-z0-9_-]{3,40})"\s*,\s*"title"\s*:\s*"((?:[^"\\]|\\.)*)"([^}]{0,700})"""
        )
        movieObjRe.findAll(normalized).forEach { m ->
            val rawId = m.groupValues[1].trim()
            val title = m.groupValues[2].unescape().trim()
            val rest = m.groupValues[3]
            // 排除非影片对象（影片对象含 localImg / img / durationFormatted / videoLength）
            if (!rest.contains("localImg") && !rest.contains("durationFormatted") && !rest.contains("videoLength")) {
                return@forEach
            }
            val slug = rawId.lowercase()
            if (!seenIds.add(slug)) return@forEach

            val localImg = Regex(""""localImg"\s*:\s*"([^"]+)"""").find(rest)?.groupValues?.get(1)?.unescape()
            val rawImg = Regex(""""img"\s*:\s*"([^"]+)"""").find(rest)?.groupValues?.get(1)?.unescape()
            val coverUrl = resolveGetavImage(localImg ?: rawImg)
            val duration = Regex(""""durationFormatted"\s*:\s*"([^"]+)"""").find(rest)
                ?.groupValues?.get(1)
                ?.substringBefore(".")
                ?.takeIf { it.isNotBlank() && it != "00:00:00" }

            cards += VideoCard(
                site = "getav",
                id = slug,
                title = title.ifBlank { rawId },
                url = Sites.GETAV + "/zh/videos/$slug",
                cover = coverUrl,
                duration = duration,
            )
        }

        // 2) 补齐 SSR DOM 中的 <a> 链接（用于兼容简单页面或兜底）
        val doc = Jsoup.parse(html)
        doc.select("a[href*=/zh/videos/]").forEach { a ->
            val href = a.absUrl("href").ifBlank { Sites.GETAV + a.attr("href") }
            val id = href.substringAfter("/zh/videos/").trimEnd('/').substringBefore("?").lowercase()
            if (id.isBlank() || !seenIds.add(id)) return@forEach

            val imgEl = a.selectFirst("img")
            val img = listOf(
                imgEl?.attr("data-src"),
                imgEl?.attr("data-original"),
                imgEl?.attr("src"),
            ).firstOrNull { !it.isNullOrBlank() && !it.startsWith("data:") }

            val title = a.attr("title").ifBlank {
                a.closest("div, article")?.selectFirst("h3, h2, .title")?.attr("title")?.ifBlank { null }
                    ?: a.closest("div, article")?.selectFirst("h3, h2, .title")?.text()
                    ?: a.text()
            }.ifBlank { id.uppercase() }

            cards += VideoCard(
                site = "getav",
                id = id,
                title = title,
                url = Sites.GETAV + "/zh/videos/$id",
                cover = resolveGetavImage(img),
            )
        }

        // 3) 兜底正则（极简 RSC 流）
        if (cards.isEmpty()) {
            val titleRe = Regex(""""title"\s*:\s*"((?:[^"\\]|\\.)*)"""")
            val coverRe = Regex(""""(https?://[^"]*/images/cover/[^"]*)"""")
            val titles = titleRe.findAll(normalized).map { it.groupValues[1].unescape() }.toList()
            val covers = coverRe.findAll(normalized).map { it.groupValues[1].unescape() }.toList()
            val ids = Regex("/zh/videos/([A-Za-z0-9]+(?:-[A-Za-z0-9]+)+)").findAll(normalized)
                .map { it.groupValues[1].lowercase() }.distinct().toList()
            ids.forEachIndexed { i, id ->
                cards += VideoCard(
                    site = "getav",
                    id = id,
                    title = titles.getOrNull(i) ?: id.uppercase(),
                    url = Sites.GETAV + "/zh/videos/$id",
                    cover = resolveGetavImage(covers.getOrNull(i) ?: covers.getOrNull(0)),
                )
            }
        }

        return VideoPage(cards = cards, currentPage = page)
    }

    // ---------- 详情 ----------

    fun detail(url: String): VideoDetail {
        val fullUrl = if (url.startsWith("http")) url else Sites.GETAV + (if (url.startsWith("/")) url else "/$url")
        val html = page(fullUrl, referer = Sites.GETAV + "/zh")
        if (detailHtmlCache.size > 24) detailHtmlCache.clear()
        detailHtmlCache[fullUrl] = html
        val normalized = normalizeRscPayload(html)
        val doc = Jsoup.parse(html, fullUrl)
        val id = fullUrl.substringAfter("/zh/videos/").trimEnd('/').substringBefore("?")

        val title = doc.selectFirst("h1")?.text()?.takeIf { it.isNotBlank() }
            ?: doc.title().replace(Regex("\\s*[|\\-]\\s*GetAV.*$"), "").ifBlank { id.uppercase() }

        val localImg = Regex(""""localImg"\s*:\s*"([^"]+)"""").find(normalized)?.groupValues?.get(1)?.unescape()
        val ogImg = doc.selectFirst("meta[property=og:image]")?.attr("content")
            ?.takeIf { it.isNotBlank() && !it.contains("logo", ignoreCase = true) }
        val cover = localImg
            ?: Regex(""""(https?://[^"]*/images/cover/[^"]*)"""").find(normalized)?.groupValues?.get(1)
            ?: ogImg

        val actresses = doc.select("a[href*=/zh/stars/], a[href*=/stars/]")
            .map { it.text().trim() }.filter { it.isNotBlank() }.distinct()
        val tags = doc.select("a[href*=/zh/genres/], a[href*=/genres/], a[href*=/tags/]")
            .map { it.text().trim() }.filter { it.isNotBlank() }.distinct()
        val duration = Regex(""""durationFormatted"\s*:\s*"([^"]+)"""").find(normalized)
            ?.groupValues?.get(1)
            ?.substringBefore(".")
            ?.takeIf { it.isNotBlank() && it != "00:00:00" }
        val releaseDate = Regex(""""releaseDate"\s*:\s*"\$?D?(\d{4}-\d{2}-\d{2})"""").find(normalized)
            ?.groupValues?.get(1)

        // videoSources JSON 数组（Android ICU 正则要求显式转义 \] 与 \}）
        val sourcesJson = Regex(""""videoSources"\s*:\s*\[([\s\S]*?)\]""").find(normalized)?.groupValues?.get(1)
        val embed = sourcesJson?.let { extractEmbedFromSources(it) }
            ?: doc.selectFirst("iframe[src]")?.attr("src")?.takeIf { it.isNotBlank() }

        val desc = doc.selectFirst("meta[name=description], meta[property=og:description]")?.attr("content")

        return VideoDetail(
            card = VideoCard(
                site = "getav",
                id = id,
                title = title,
                url = url,
                cover = resolveGetavImage(cover),
                duration = duration,
            ),
            actresses = actresses,
            tags = tags,
            releaseDate = releaseDate,
            description = desc,
            embedUrl = embed,
        )
    }

    /** videoSources 数组里找 embed/iframe 类型的 url */
    fun extractEmbedFromSources(sourcesArray: String): String? {
        Regex("\\{[^{}]*\\}").findAll(sourcesArray).forEach { m ->
            val obj = m.groupValues[0]
            val type = Regex("\"type\"\\s*:\\s*\"([^\"]*)\"").find(obj)?.groupValues?.get(1) ?: ""
            val url = Regex("\"url\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(obj)?.groupValues?.get(1) ?: return@forEach
            if (type.contains("embed", true) || type.contains("iframe", true)) return url.unescape()
        }
        return Regex("\"url\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*(?:embed|iframe|player)[^\"]*)\"")
            .find(sourcesArray)?.groupValues?.get(1)?.unescape()
    }

    // ---------- 播放 ----------

    /**
     * GetAV 的播放源主要是 static.worldstatic.com/cdn/assets/deliveries/.../index.txt（标准 HLS 播放列表）
     * 或第三方 embed。
     */
    fun resolvePlay(detail: VideoDetail): PlayResult {
        val targetUrl = if (detail.card.url.startsWith("http")) {
            detail.card.url
        } else {
            Sites.GETAV + (if (detail.card.url.startsWith("/")) detail.card.url else "/${detail.card.url}")
        }
        // 优先使用详情页已拉取的 HTML 缓存，避免二次请求触发 Cloudflare 限流或网络抖动
        val cached = detailHtmlCache[targetUrl]
        if (!cached.isNullOrBlank()) {
            val cachedStreams = extractStreamsFromHtml(cached, detail.embedUrl)
            if (cachedStreams.isNotEmpty()) {
                return PlayResult(site = "getav", id = detail.card.id, streams = cachedStreams)
            }
        }
        val html = page(targetUrl, referer = Sites.GETAV + "/zh")
        detailHtmlCache[targetUrl] = html
        val streams = extractStreamsFromHtml(html, detail.embedUrl)
        if (streams.isEmpty()) throw ParseException("getav 未解析到播放地址: $targetUrl")
        return PlayResult(site = "getav", id = detail.card.id, streams = streams)
    }

    /** 从 GetAV 详情页 HTML（含 RSC 转义 payload）中提取所有播放流（独立出来便于单测） */
    fun extractStreamsFromHtml(html: String, fallbackEmbed: String? = null): List<PlayStream> {
        val normalized = normalizeRscPayload(html)
        val streams = mutableListOf<PlayStream>()
        val getavRef = Sites.GETAV + "/"

        // 1) videoSources 数组（含 priority 排序与清晰度标签：raw_1080p / raw_720p / hls / mp4）
        // 注意：Android ART 使用 ICU 正则引擎，字面量 \] 与 \} 必须转义
        val prioritizedStreams = mutableListOf<Pair<Int, PlayStream>>()
        val getavHeaders = mapOf("Referer" to getavRef, "Origin" to Sites.GETAV)
        Regex(""""videoSources"\s*:\s*\[([\s\S]*?)\]""").findAll(normalized).forEach { srcs ->
            Regex("""\{[^{}]*\}""").findAll(srcs.groupValues[1]).forEach { m ->
                val obj = m.groupValues[0]
                val source = Regex(""""source"\s*:\s*"([^"]*)"""").find(obj)?.groupValues?.get(1)?.trim().orEmpty()
                val type = Regex(""""type"\s*:\s*"([^"]*)"""").find(obj)?.groupValues?.get(1) ?: ""
                val priority = Regex(""""priority"\s*:\s*(\d+)""").find(obj)?.groupValues?.get(1)?.toIntOrNull() ?: 99
                val url = Regex(""""url"\s*:\s*"((?:[^"\\]|\\.)*)"""").find(obj)
                    ?.groupValues?.get(1)?.unescape() ?: return@forEach
                if (!url.startsWith("http")) return@forEach
                if (prioritizedStreams.any { it.second.url == url }) return@forEach

                val isDeliveryOrHls = url.contains("deliveries", true) ||
                    url.contains(".m3u8", true) ||
                    url.contains("index.txt", true) ||
                    type.contains("hls", true) ||
                    type.startsWith("raw_", true)
                val isMp4 = url.contains(".mp4", true) || type.contains("mp4", true)

                if (isDeliveryOrHls || isMp4) {
                    val quality = when {
                        type.contains("2160", true) || type.contains("4k", true) -> 2160
                        type.contains("1080", true) -> 1080
                        type.contains("720", true) -> 720
                        type.contains("480", true) -> 480
                        type.contains("360", true) -> 360
                        type.contains("240", true) -> 240
                        else -> null
                    }
                    val baseLabel = when {
                        quality != null -> "${quality}p HLS"
                        type.isNotBlank() -> type
                        isMp4 -> "MP4"
                        else -> "HLS"
                    }
                    val sameLabelCount = prioritizedStreams.count { it.second.label.startsWith(baseLabel) }
                    val label = when {
                        sameLabelCount > 0 && source.isNotBlank() -> "$baseLabel · 备用${sameLabelCount + 1}"
                        sameLabelCount > 0 -> "$baseLabel · 线路${sameLabelCount + 1}"
                        source.isNotBlank() -> "$baseLabel · $source"
                        else -> baseLabel
                    }
                    prioritizedStreams += priority to PlayStream(
                        label = label,
                        url = url,
                        type = if (isMp4 && !isDeliveryOrHls) "mp4" else "hls",
                        quality = quality,
                        referer = getavRef,
                        headers = getavHeaders,
                    )
                }
            }
        }
        // GetAV priority 数值越大优先级越高（实测 1080p=25, 720p=23, 480p/240p=20）
        prioritizedStreams
            .sortedWith(compareByDescending<Pair<Int, PlayStream>> { it.first }.thenByDescending { it.second.quality ?: 0 })
            .forEach { streams += it.second }

        // 2) 兜底：全局匹配 deliveries HLS 地址
        Regex(""""url"\s*:\s*"([^"]*deliveries[^"]*)"""").findAll(normalized).forEach { m ->
            val u = m.groupValues[1].unescape()
            if (u.startsWith("http") && streams.none { it.url == u }) {
                streams += PlayStream(
                    label = "HLS 线路 ${streams.size + 1}",
                    url = u,
                    type = "hls",
                    referer = getavRef,
                    headers = getavHeaders,
                )
            }
        }

        // 3) 第三方 embed（xtremestream 等）兜底
        if (streams.isEmpty()) {
            val embed = fallbackEmbed
                ?: Regex("""(?:embedUrl|iframe)[^\n]{0,200}?[?&]data=([0-9a-fA-F]{32})""").find(normalized)?.value
            if (embed != null) {
                streams += PlayStream(label = "WebView 嗅探播放", url = embed, type = "embed", referer = getavRef)
            }
        }
        return streams
    }

    /** 把 Next.js Flight payload 中双重/单重转义还原为标准 JSON（避免 \\u0026 变成 \& 破坏签名 URL） */
    private fun normalizeRscPayload(html: String): String = html
        .replace("\\\\u0026", "&")
        .replace("\\u0026", "&")
        .replace("\\\\u003d", "=")
        .replace("\\u003d", "=")
        .replace("\\\\u002f", "/")
        .replace("\\u002f", "/")
        .replace("\\\"", "\"")
        .replace("\\/", "/")

    private fun resolveGetavImage(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        if (trimmed.startsWith("data:", ignoreCase = true)) return null
        val full = when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("/images/") || trimmed.startsWith("/cdn/") -> Sites.GETAV_CDN + trimmed
            trimmed.startsWith("/") -> Sites.GETAV + trimmed
            else -> "${Sites.GETAV_CDN}/$trimmed"
        }
        return Sites.directImage(full)
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    private fun String.unescape(): String = this
        .replace("\\\\u0026", "&")
        .replace("\\u0026", "&")
        .replace("\\\\u003d", "=")
        .replace("\\u003d", "=")
        .replace("\\/", "/")
        .replace("\\\"", "\"")
        .replace("\\\\", "\\")
}
