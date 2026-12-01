package com.insav.data.parsers

import com.insav.data.model.*
import com.insav.data.net.Http
import com.insav.data.net.Sites
import com.insav.data.net.isCloudflareChallenge
import com.insav.data.players.HelvidPlayer
import org.jsoup.Jsoup

/**
 * SupJav 解析器（对齐 iOS 逆向 0x1001f8f8c / 0x1001fc598 / 0x1001fc924）
 *
 * 列表： https://supjav.blog/  与  /category/{slug}
 * 搜索： https://supjav.blog/search?keyword={kw}&page={page}
 * 详情： /video/{code}  → og:title / <h1> / Actresses / Code / Runtime / category tags + <iframe src>
 * 播放： 统一委托给独立组件 HelvidPlayer（upload18 → window.PLAYER_CONFIG → helvid m3u8）
 */
class SupJavParser {

    // ---------- 列表 ----------

    fun search(keyword: String, page: Int = 1): VideoPage {
        val url = Sites.SUPJAV + "/search?keyword=${enc(keyword)}" + if (page > 1) "&page=$page" else ""
        return list(url, page)
    }

    fun latest(page: Int = 1): VideoPage =
        list(if (page <= 1) Sites.SUPJAV + "/" else Sites.SUPJAV + "/?page=$page", page)

    fun category(path: String, page: Int = 1): VideoPage {
        val base = if (path.startsWith("/")) path else "/category/$path"
        return list(Sites.SUPJAV + base + if (page > 1) "?page=$page" else "", page)
    }

    private fun list(url: String, page: Int = 1): VideoPage {
        val html = Http.get(url, *Http.browserNavigationHeaders(referer = Sites.SUPJAV + "/"))
        if (isCloudflareChallenge(html)) throw CloudflareException(url)
        val doc = Jsoup.parse(html, url)

        val cards = doc.select("div.box-item").mapNotNull { el ->
            val a = el.selectFirst("a[href*=/video/]") ?: return@mapNotNull null
            val rawHref = a.attr("href")
            val href = when {
                rawHref.startsWith("http") -> rawHref
                rawHref.startsWith("/") -> Sites.SUPJAV + rawHref
                else -> Sites.SUPJAV + "/" + rawHref.trimStart('/')
            }
            val code = extractSlug(href)
            val imgEl = el.selectFirst("img")
            val img = listOf(
                imgEl?.attr("data-src"),
                imgEl?.attr("data-original"),
                imgEl?.attr("src"),
            ).firstOrNull { !it.isNullOrBlank() && !it.startsWith("data:") }
            val title = el.selectFirst(".detail a")?.text()?.trim().ifBlankOrNull()
                ?: imgEl?.attr("alt")?.trim().ifBlankOrNull()
                ?: a.attr("alt").trim().ifBlankOrNull()
                ?: code
            VideoCard(
                site = "supjav",
                id = code,
                title = cleanTitle(title),
                url = href,
                cover = Sites.directImage(img),
                duration = el.selectFirst(".duration, .time")?.text()?.takeIf { it.isNotBlank() },
            )
        }.distinctBy { it.id }

        val nextRaw = doc.selectFirst(".pagination a:containsOwn(Next), a:containsOwn(Next »)")?.attr("href")
        val next = if (nextRaw.isNullOrBlank()) {
            null
        } else if (nextRaw.startsWith("http")) {
            nextRaw
        } else {
            resolvePageUrl(url, nextRaw)
        }
        return VideoPage(cards = cards, nextPage = next, currentPage = page)
    }

    // ---------- 详情 ----------

    fun detail(url: String): VideoDetail {
        val html = Http.get(url, *Http.browserNavigationHeaders(referer = Sites.SUPJAV + "/"))
        if (isCloudflareChallenge(html)) throw CloudflareException(url)
        return parseDetailHtml(html, url)
    }

    /** 独立详情解析（对齐 iOS 逆向字段：og:title / h1 / Actresses / Code / Runtime / category） */
    fun parseDetailHtml(html: String, url: String): VideoDetail {
        val doc = Jsoup.parse(html, url)
        val codeFromUrl = extractSlug(url)
        val codeField = Regex("""<span>\s*Code:\s*</span>\s*<span>([\s\S]{0,200}?)</span>""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)?.let { Jsoup.parse(it).text().trim() }
            ?.takeIf { it.isNotBlank() && !isPlaceholderMeta(it) }
        val code = codeField ?: codeFromUrl

        val rawTitle = doc.selectFirst("#page-video h1, h1")?.text()?.trim().ifBlankOrNull()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim().ifBlankOrNull()
            ?: code
        val title = cleanTitle(rawTitle)

        val playerDiv = doc.selectFirst("#player iframe, .player iframe, iframe[src*=upload18], iframe[src*=/play/index/]")
        val embed = playerDiv?.attr("src")?.takeIf { it.isNotBlank() }

        // 演员：DOM 链接 + iOS `<span>Actresses:</span><span>...</span>` 区块双路合并
        val domActresses = doc.select("a[href*=/actor/], .actors a").map { it.text().trim() }
        val spanActresses = Regex("""<span>\s*Actresses?:\s*</span>\s*<span>([\s\S]{0,200}?)</span>""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)?.let { block ->
                val sub = Jsoup.parse(block)
                val links = sub.select("a").map { it.text().trim() }
                if (links.isNotEmpty()) links else sub.text().split(",", "、", "/").map { it.trim() }
            }.orEmpty()
        val actresses = (domActresses + spanActresses)
            .filter { it.isNotBlank() && !isPlaceholderMeta(it) }
            .distinct()

        // 标签：/tag/ + /category/{slug}
        val tags = (doc.select("a[href*=/tag/], .tags a, a[href*=/category/]").map { it.text().trim() })
            .filter { it.isNotBlank() && it.length <= 36 && !isPlaceholderMeta(it) }
            .distinct()

        // 时长：`<span>Runtime:</span><span>...</span>`
        val runtime = Regex("""<span>\s*Runtime:\s*</span>\s*<span>([\s\S]{0,200}?)</span>""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)?.let { Jsoup.parse(it).text().trim() }
            ?.takeIf { it.isNotBlank() && !isPlaceholderMeta(it) }
            ?.let { normalizeRuntime(it) }

        val cover = doc.selectFirst("meta[property=og:image]")?.attr("content")?.ifBlankOrNull()
            ?: doc.selectFirst("#page-video img[data-src]")?.attr("data-src")?.ifBlankOrNull()
            ?: doc.selectFirst("#page-video img[src]")?.attr("src")?.ifBlankOrNull()

        return VideoDetail(
            card = VideoCard(
                site = "supjav",
                id = code,
                title = title,
                url = url,
                cover = Sites.directImage(cover),
                duration = runtime,
            ),
            actresses = actresses,
            tags = tags,
            embedUrl = embed,
        )
    }

    // ---------- 播放解析：委托给独立 HelvidPlayer ----------

    fun resolvePlay(detail: VideoDetail): PlayResult = HelvidPlayer.resolve(
        site = "supjav",
        videoId = detail.card.id,
        embedUrl = detail.embedUrl,
        pageReferer = detail.card.url,
    )

    /** 兼容旧单测入口：委托 HelvidPlayer.extractPlayerConfig */
    fun extractPlayerConfig(html: String): Map<String, String> = HelvidPlayer.extractPlayerConfig(html)

    fun searchByCode(code: JavCode): VideoPage = search(code.full)

    // ---------- utils ----------

    private fun extractSlug(url: String): String {
        Regex("""/video/([a-zA-Z0-9-]+)""").find(url)?.let { return it.groupValues[1] }
        Regex("""[?&]slug=([a-zA-Z0-9-]+)""").find(url)?.let { return it.groupValues[1] }
        return url.trimEnd('/').substringAfterLast("/")
    }

    private fun cleanTitle(raw: String): String = raw
        .replace(Regex("""\s*JAV Video HD\s*\|\s*SupJav\s*$""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\s*\|\s*SupJav\s*$""", RegexOption.IGNORE_CASE), "")
        .trim()

    private fun isPlaceholderMeta(s: String): Boolean =
        Regex("""^(unknown|updating|n/a|-|none)$""", RegexOption.IGNORE_CASE).matches(s.trim())

    private fun normalizeRuntime(raw: String): String {
        Regex("""^(\d{1,3})\s*min""", RegexOption.IGNORE_CASE).find(raw.trim())?.let { m ->
            val mins = m.groupValues[1].toIntOrNull() ?: return raw
            return if (mins >= 60) "%d:%02d:00".format(mins / 60, mins % 60) else "%d:00".format(mins)
        }
        return raw.trim()
    }

    private fun resolvePageUrl(current: String, rel: String): String = try {
        java.net.URI(current).resolve(rel).toString()
    } catch (_: Exception) {
        current + rel
    }

    private fun String?.ifBlankOrNull(): String? = this?.takeIf { it.isNotBlank() }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
}

class CloudflareException(url: String) : RuntimeException("Cloudflare challenge at $url")
class ParseException(msg: String) : RuntimeException(msg)
