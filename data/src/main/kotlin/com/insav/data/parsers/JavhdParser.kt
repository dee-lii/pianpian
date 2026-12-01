package com.insav.data.parsers

import com.insav.data.model.*
import com.insav.data.net.Http
import com.insav.data.net.isCloudflareChallenge
import com.insav.data.net.Sites
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

/**
 * JavHD 解析器
 *
 * 列表： /en/japanese-porn-videos{,/category/x}{,/justadded|popular|top}{,/all}?page=N
 *        必须带 X-Requested-With: XMLHttpRequest → JSON {status, template, results_count, pagination_params}
 *        template 内嵌 <thumb-component ...> HTML 片段
 * 详情： /en/id/{videoId}/{slug} → <player-component content-path="/en/player_api?videoId=..&is_trailer=1">
 * 播放： /en/player_api?videoId={id}&is_trailer=1 → {sources:[{label,res,src,type}]}
 * 搜索： /en/search?q= （页面） + /en/api/suggestions?q={kw}&extended=1（JSON）
 */
class JavhdParser {

    // ---------- 列表 ----------

    fun latest(sort: String = "", page: Int = 1): VideoPage {
        // sort: "" | justadded | popular | top；分页直接 ?page=N（/all 会 302）
        val path = buildString {
            append("/en/japanese-porn-videos")
            if (sort.isNotBlank()) append("/$sort")
            if (page > 1) append("?page=$page")
        }
        return ajaxList(path)
    }

    fun category(path: String, page: Int = 1): VideoPage {
        val p = if (path.startsWith("/en/japanese-porn-videos")) path else "/en/japanese-porn-videos/category/$path"
        return ajaxList(p + if (page > 1) "?page=$page" else "")
    }

    /**
     * AJAX 列表：响应 JSON 的 template 字段是 unicode 转义的内嵌 HTML（\u003Cthumb-component...）。
     * 先解 JSON 字符串转义，再解析 thumb-component 片段。
     */
    fun ajaxList(path: String): VideoPage {
        val url = Sites.JAVHD + "$path"
        val body = Http.get(url, "X-Requested-With" to "XMLHttpRequest")
        return parseAjaxBody(body, path)
    }

    /** 解析 AJAX 响应体（独立出来便于测试）。正则用 possessive 量词避免大响应回溯爆栈 */
    fun parseAjaxBody(body: String, basePath: String = ""): VideoPage {
        // 优先抽取 template 字段并解码转义；失败则退回直接解析原文
        val templateMatch = Regex("\"template\"\\s*:\\s*\"((?:[^\"\\\\]*+(?:\\\\.[^\"\\\\]*+)*+))\"").find(body)
        val html = templateMatch?.groupValues?.get(1)?.let { decodeJsonString(it) } ?: body

        val cards = mutableListOf<VideoCard>()
        Regex("<thumb-component\\b((?:[^>\"]|\"[^\"]*\")*)>").findAll(html).forEach { m ->
            val attrs = parseAttrs(m.groupValues[1])
            val videoId = attrs["video-id"] ?: return@forEach
            val link = attrs["link-content"] ?: return@forEach
            val full = if (link.startsWith("http")) link else Sites.JAVHD + "$link"
            cards += VideoCard(
                site = "javhd",
                id = videoId,
                title = attrs["title"] ?: "",
                url = full,
                cover = attrs["url-thumb"],
                isPremium = attrs.containsKey("has-label") && attrs["has-label"] == "premium",
            )
        }
        // 分页信息
        val totalPages = Regex("\"total_pages\"\\s*:\\s*(\\d+)").find(body)?.groupValues?.get(1)?.toIntOrNull()
        val currentPage = Regex("\"current_page\"\\s*:\\s*(\\d+)").find(body)?.groupValues?.get(1)?.toIntOrNull() ?: 1
        val nextUrl = Regex("\"next\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(body)?.groupValues?.get(1)
            ?.replace("\\/", "/")
        return VideoPage(
            cards = cards,
            nextPage = nextUrl?.takeIf { it.isNotBlank() },
            currentPage = currentPage,
            totalPages = totalPages,
        )
    }

    /** JSON 字符串转义解码：\uXXXX / \/ / \" / \\ / \n / \t / \r */
    fun decodeJsonString(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val n = s[i + 1]) {
                    'u' -> {
                        if (i + 5 < s.length) {
                            val hex = s.substring(i + 2, i + 6)
                            val code = hex.toIntOrNull(16)
                            if (code != null) {
                                sb.append(code.toChar())
                                i += 6
                                continue
                            }
                        }
                        sb.append(n); i += 2
                    }
                    '/' -> { sb.append('/'); i += 2 }
                    '"' -> { sb.append('"'); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    'n' -> { sb.append('\n'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    'b' -> { sb.append('\b'); i += 2 }
                    'f' -> { sb.append(''); i += 2 }
                    else -> { sb.append(n); i += 2 }
                }
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    // ---------- 详情 ----------

    fun detail(url: String): VideoDetail {
        val html = Http.get(url, *Http.browserNavigationHeaders(referer = Sites.JAVHD + "/en/", acceptLanguage = "en-US,en;q=0.9"))
        if (isCloudflareChallenge(html)) throw CloudflareException(url)
        val doc = Jsoup.parse(html, url)

        val playerComp = doc.selectFirst("player-component")
        val contentId = playerComp?.attr("content-id")
            ?: Regex("/en/id/(\\d+)(?:/|$)").find(url)?.groupValues?.get(1)
            ?: Regex("videoId[=/](\\d+)").find(html)?.groupValues?.get(1)
        val contentPath = playerComp?.attr("content-path")

        val h1 = doc.selectFirst("h1")
        val rawTitle = h1?.attr("title")?.takeIf { it.isNotBlank() }
            ?: h1?.text()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.takeIf { it.isNotBlank() }
            ?: doc.title()
        val title = rawTitle.replace(Regex("""\s*\|\s*JAVHD\s*$""", RegexOption.IGNORE_CASE), "").trim()

        // application/ld+json 提取 uploadDate / thumbnailUrl / description（对齐 iOS 0x1000e0444）
        val ldJson = Regex("""<script[^>]*application/ld\+json[^>]*>([\s\S]*?)</script>""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1).orEmpty()
        val releaseDate = Regex(""""uploadDate"\s*:\s*"(\d{4}-\d{2}-\d{2})""").find(ldJson)?.groupValues?.get(1)
        val ldThumb = Regex(""""thumbnailUrl"\s*:\s*"((?:[^"\\]|\\.)*)"""").find(ldJson)?.groupValues?.get(1)?.replace("\\/", "/")
        val ldDesc = Regex(""""description"\s*:\s*"((?:[^"\\]|\\.)*)"""").find(ldJson)?.groupValues?.get(1)?.unescape()

        val cover = doc.selectFirst("meta[property=og:image]")?.attr("content")?.takeIf { it.isNotBlank() }
            ?: ldThumb
            ?: Regex(""""poster"\s*:\s*"((?:[^"\\]|\\.)*)"""").find(html)?.groupValues?.get(1)?.replace("\\/", "/")

        val actresses = doc.select("a[href*=/model/], .content-info__link[href*=/model/]")
            .map { it.text().trim() }.filter { it.isNotBlank() }.distinct()
        val categories = doc.select("a[href*=/sex-categories/], a[href*=category], .adaptive-page-video__categories a")
            .map { it.text().trim() }.filter { it.isNotBlank() }.distinct()

        return VideoDetail(
            card = VideoCard(
                site = "javhd",
                id = contentId ?: url.substringAfter("/id/").substringBefore("/"),
                title = title,
                url = url,
                cover = Sites.directImage(cover),
                isPremium = html.contains("premium", ignoreCase = true) && contentPath?.contains("is_trailer=1") == true,
            ),
            actresses = actresses,
            tags = categories,
            releaseDate = releaseDate,
            description = ldDesc ?: doc.selectFirst("meta[name=description]")?.attr("content"),
            embedUrl = contentPath?.let { if (it.startsWith("http")) it else Sites.JAVHD + it },
        )
    }

    // ---------- 播放 ----------

    /**
     * 调 player_api。返回 sources 数组。is_trailer=1 时免费用户拿预告片。
     * 有 VIP token 时可去掉 is_trailer 参数拿正片（token 体系在 InsavApi）。
     */
    fun resolvePlay(detail: VideoDetail, asTrailer: Boolean = true): PlayResult {
        val apiPath = detail.embedUrl ?: "/en/player_api?videoId=${detail.card.id}&is_trailer=${if (asTrailer) 1 else 0}"
        val url = if (apiPath.startsWith("http")) apiPath else Sites.JAVHD + "$apiPath"
        val body = Http.get(url, "X-Requested-With" to "XMLHttpRequest", "Referer" to detail.card.url)
        return parsePlayerApi(body, detail.card.id)
    }

    fun parsePlayerApi(json: String, id: String): PlayResult {
        val streams = mutableListOf<PlayStream>()
        Regex("\\{[^{}]*\"src\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"[^{}]*\\}").findAll(json).forEach { m ->
            val obj = m.groupValues[0]
            val src = m.groupValues[1].replace("\\/", "/").replace("\\u0026", "&")
            val label = Regex("\"label\"\\s*:\\s*\"([^\"]*)\"").find(obj)?.groupValues?.get(1) ?: "video"
            val res = Regex("\"res\"\\s*:\\s*\"?([0-9]+)\"?").find(obj)?.groupValues?.get(1)?.toIntOrNull()
            val type = Regex("\"type\"\\s*:\\s*\"([^\"]*)\"").find(obj)?.groupValues?.get(1) ?: ""
            streams += PlayStream(
                label = label,
                url = src,
                type = if (type.contains("mp4") || src.endsWith(".mp4")) "mp4" else "hls",
                quality = res,
            )
        }
        if (streams.isEmpty()) throw ParseException("player_api 无 sources: ${json.take(200)}")
        return PlayResult(site = "javhd", id = id, streams = streams)
    }

    // ---------- 搜索 ----------

    fun search(keyword: String, page: Int = 1): VideoPage =
        ajaxList("/en/search?q=${enc(keyword)}" + if (page > 1) "&page=$page" else "")

    /** 搜索建议 JSON（models/videos/categories） */
    fun suggestions(keyword: String): List<ActorInfo> {
        val body = Http.get(Sites.JAVHD + "/en/api/suggestions?q=${enc(keyword)}&extended=1")
        val models = mutableListOf<ActorInfo>()
        Regex("\\{[^{}]*\"dir\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"[^{}]*\\}").findAll(body).forEach loop@{ m ->
            val obj = m.groupValues[0]
            val name = Regex("\"title\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(obj)?.groupValues?.get(1) ?: return@loop
            val dir = m.groupValues[1]
            val count = Regex("\"videosAmount\"\\s*:\\s*(\\d+)").find(obj)?.groupValues?.get(1)?.toIntOrNull()
            models += ActorInfo(
                name = name.unescape(),
                url = Sites.JAVHD + "/en/model/$dir",
                cover = Regex("\"thumbUrlMedium\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(obj)
                    ?.groupValues?.get(1)?.replace("\\/", "/"),
                videoCount = count,
            )
        }
        return models
    }

    private fun parseAttrs(attrText: String): Map<String, String> {
        val out = mutableMapOf<String, String>()
        Regex("(?:^|\\s)([A-Za-z][A-Za-z0-9_-]*)=\"([^\"]*)\"").findAll(attrText).forEach { m ->
            out[m.groupValues[1].lowercase()] = m.groupValues[2]
                .replace("&quot;", "\"").replace("&amp;", "&").replace("\\/", "/")
        }
        return out
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    private fun String.unescape(): String = this.replace("\\/", "/").replace("\\u0026", "&").replace("\\\"", "\"")
}
