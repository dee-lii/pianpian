package com.insav.data.parsers

import com.insav.data.model.*
import com.insav.data.net.Http
import com.insav.data.net.Sites
import com.insav.data.net.isCloudflareChallenge
import com.insav.data.players.XtremeStreamPlayer
import org.jsoup.Jsoup

/**
 * Perverzija 解析器（欧美站，对齐 iOS 逆向 0x1001197a4 / 0x10011cb90）
 *
 * 列表： https://tube.perverzija.com/ （div.video-item）
 * 搜索： /?s={kw}
 * 详情： 标题 / Stars / Studio / Tags / ISO-8601 duration / xtremestream iframe
 * 播放： 统一委托给独立组件 XtremeStreamPlayer（proto_api + boot vt + castmedia + WebView 嗅探回退）
 */
class PerverzijaParser {

    fun latest(page: Int = 1): VideoPage =
        list(if (page <= 1) Sites.PERVERZIJA + "/" else Sites.PERVERZIJA + "/page/$page/", page)

    fun search(keyword: String, page: Int = 1): VideoPage {
        val base = Sites.PERVERZIJA + "/?s=${enc(keyword)}"
        return list(if (page <= 1) base else "$base&page=$page", page)
    }

    fun category(slug: String, page: Int = 1): VideoPage {
        val base = Sites.PERVERZIJA + "/category/$slug"
        return list(if (page <= 1) base else "$base/page/$page", page)
    }

    fun stars(name: String): VideoPage = list(Sites.PERVERZIJA + "/stars/${slugify(name)}", 1)

    private fun list(url: String, page: Int = 1): VideoPage {
        val html = Http.get(
            url,
            *Http.browserNavigationHeaders(
                referer = Sites.PERVERZIJA + "/",
                acceptLanguage = "en-US,en;q=0.9",
            ),
        )
        if (isCloudflareChallenge(html)) throw CloudflareException(url)
        val doc = Jsoup.parse(html, url)

        val cards = doc.select("div.video-item").mapNotNull { el ->
            val a = el.selectFirst(".item-thumbnail a[href], a[href]") ?: return@mapNotNull null
            val href = a.absUrl("href").ifBlank { a.attr("href") }
            if (!href.startsWith("http")) return@mapNotNull null
            val slug = href.trimEnd('/').substringAfterLast('/')
            if (slug.isEmpty()) return@mapNotNull null
            val imgEl = el.selectFirst("img")
            val img = listOf(
                imgEl?.attr("data-src"),
                imgEl?.attr("data-lazy-src"),
                imgEl?.attr("src"),
            ).firstOrNull { !it.isNullOrBlank() && !it.startsWith("data:") }
            val duration = el.selectFirst(".time_dur, .duration, .video-duration")?.text()?.takeIf { it.isNotBlank() }
            VideoCard(
                site = "perverzija",
                id = slug,
                title = (a.attr("title").ifBlank { a.text() }).ifBlank { slug },
                url = href,
                cover = Sites.directImage(img),
                duration = duration,
            )
        }.distinctBy { it.id }

        val next = doc.selectFirst("a[rel=next], .nav-links .next a, a.next, .pagination a:containsOwn(Next)")?.absUrl("href")
        return VideoPage(cards = cards, nextPage = next?.takeIf { it.isNotBlank() }, currentPage = page)
    }

    fun detail(url: String): VideoDetail {
        val html = Http.get(
            url,
            *Http.browserNavigationHeaders(
                referer = Sites.PERVERZIJA + "/",
                acceptLanguage = "en-US,en;q=0.9",
            ),
        )
        if (isCloudflareChallenge(html)) throw CloudflareException(url)
        return parseDetailHtml(html, url)
    }

    /** 独立详情解析（对齐 iOS 逆向 Stars / Studio / Tags / ISO-8601 Duration / iframe） */
    fun parseDetailHtml(html: String, url: String): VideoDetail {
        val doc = Jsoup.parse(html, url)
        val slug = url.trimEnd('/').substringAfterLast("/")

        val title = (doc.selectFirst("h1.entry-title")?.text()
            ?: doc.selectFirst("h1")?.text()
            ?: doc.title())
            .replace(Regex("""\s*\|\s*Perverzija\.com\s*$""", RegexOption.IGNORE_CASE), "")
            .trim()
            .ifBlank { slug }

        val iframe = doc.selectFirst("iframe[src*=xtremestream], iframe[src*=/player/index.php?data=]")
        val embed = iframe?.attr("src")?.takeIf { it.isNotBlank() }
            ?: Regex("""<iframe[^>]+src="([^"]*/player/index\.php\?data=[0-9a-fA-F]{32}[^"]*)"""").find(html)?.groupValues?.get(1)

        // Stars / Studio / Tags（按 iOS 正则区块精确拆分）
        val stars = extractLinksFromSection(html, """<strong>\s*Stars?\s*:?\s*</strong>([\s\S]{1,1200}?)</div>""")
            .ifEmpty { doc.select("a[href*=/stars/]").map { it.text().trim() }.filter { it.isNotBlank() }.distinct() }
        val studio = extractLinksFromSection(html, """<strong>\s*(?:Studio|Site)s?\s*:?\s*</strong>([\s\S]{1,600}?)</div>""")
            .firstOrNull()
            ?: doc.selectFirst("a[href*=/studio/]")?.text()?.trim()?.takeIf { it.isNotBlank() }
        val tags = extractLinksFromSection(html, """<strong>\s*Tags?\s*:?\s*</strong>([\s\S]{1,8000}?)</div>""")
            .ifEmpty { doc.select("a[rel=tag], a[href*=/tag/]").map { it.text().trim() }.filter { it.isNotBlank() }.distinct() }

        // ISO-8601 时长（如 "duration":"PT32M15S"）
        val duration = Regex(""""duration"\s*:\s*"(PT[^"]+)"""").find(html)?.groupValues?.get(1)
            ?.let { parseIsoDuration(it) }

        val desc = doc.selectFirst("meta[property=og:description], meta[name=description]")?.attr("content")
        val cover = doc.selectFirst("meta[property=og:image]")?.attr("content")

        return VideoDetail(
            card = VideoCard(
                site = "perverzija",
                id = slug,
                title = title,
                url = url,
                cover = Sites.directImage(cover),
                duration = duration,
            ),
            actresses = stars,
            tags = tags,
            studio = studio,
            description = desc,
            embedUrl = embed,
        )
    }

    // ---------- 播放：委托给独立 XtremeStreamPlayer ----------

    fun resolvePlay(detail: VideoDetail): PlayResult {
        val embed = detail.embedUrl
            ?: throw ParseException("perverzija 详情无 xtremestream iframe: ${detail.card.url}")
        return XtremeStreamPlayer.resolve(
            site = "perverzija",
            videoId = detail.card.id,
            embedUrl = embed,
            pageReferer = detail.card.url,
        )
    }

    /** 兼容旧单测入口：委托 XtremeStreamPlayer.parseProtoApi */
    fun parseProtoApi(body: String, origin: String): List<PlayStream> =
        XtremeStreamPlayer.parseProtoApi(body, origin)

    private fun extractLinksFromSection(html: String, sectionPattern: String): List<String> {
        val block = Regex(sectionPattern, RegexOption.IGNORE_CASE).find(html)?.groupValues?.get(1) ?: return emptyList()
        return Jsoup.parse(block).select("a").map { it.text().trim() }.filter { it.isNotBlank() }.distinct()
    }

    private fun parseIsoDuration(iso: String): String? {
        val m = Regex("""PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?""").find(iso) ?: return null
        val h = m.groupValues[1].toIntOrNull() ?: 0
        val min = m.groupValues[2].toIntOrNull() ?: 0
        val s = m.groupValues[3].toIntOrNull() ?: 0
        if (h == 0 && min == 0 && s == 0) return null
        return if (h > 0) "%d:%02d:%02d".format(h, min, s) else "%02d:%02d".format(min, s)
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    private fun slugify(name: String): String =
        name.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
}
