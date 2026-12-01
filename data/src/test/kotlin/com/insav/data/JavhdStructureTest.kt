package com.insav.data

import com.insav.data.net.Sites
import com.insav.data.parsers.JavhdParser
import org.jsoup.Jsoup
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*

/**
 * JavHD 真实页面结构解析（fixture 来自实测抓取）
 */
class JavhdStructureTest {

    /** 真实详情页 player-component（实测抓取 /en/id/88246/...） */
    private val detailHtml = """
<div class="adaptive-page-video">
<player-component
                  player-type="general"
                  role="GUEST"
                  content-path="/en/player_api?videoId=131220&amp;is_trailer=1"
                  content-id="131220"
                  content-class="show_content_studio"
                  :autoplay-time="0.1"
></player-component>
</div>
<meta property="og:image" content="https://c4.cdnjhd.com/content-01/thumbs/1130x706/thumb1.jpg">
<a href="https://javhd.com/en/model/Sakura-Nozomi">Sakura Nozomi</a>
<h1>Japanese brunette with small tits rides reverse cowgirl in uncensored hardcore video | JAVHD</h1>
    """.trimIndent()

    @Test
    fun parsePlayerComponent() {
        val doc = Jsoup.parse(detailHtml, "https://javhd.com/en/id/88246/x")
        val pc = doc.selectFirst("player-component")
        assertEquals("131220", pc?.attr("content-id"))
        assertEquals("/en/player_api?videoId=131220&is_trailer=1", pc?.attr("content-path"))
        // 完整播放 API URL 构造
        val api = Sites.JAVHD + pc!!.attr("content-path")
        assertEquals("https://javhd.com/en/player_api?videoId=131220&is_trailer=1", api)
    }

    @Test
    fun parseModelLink() {
        val doc = Jsoup.parse(detailHtml, Sites.JAVHD)
        val models = doc.select("a[href*=/model/]").map { it.text() }
        assertEquals(listOf("Sakura Nozomi"), models)
    }

    @Test
    fun parsePosterMeta() {
        val doc = Jsoup.parse(detailHtml, Sites.JAVHD)
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
        assertTrue(poster!!.contains("cdnjhd.com"))
    }

    @Test
    fun titleSuffixStrip() {
        val doc = Jsoup.parse(detailHtml, Sites.JAVHD)
        val title = doc.selectFirst("h1")?.text()
            ?.replace(Regex("\\s*\\|\\s*JAVHD\\s*$"), "")
        assertEquals(
            "Japanese brunette with small tits rides reverse cowgirl in uncensored hardcore video",
            title,
        )
    }

    @Test
    fun decodeJsonStringRealTemplate() {
        val p = JavhdParser()
        // 真实 AJAX 响应里的转义序列组合
        val escaped = "\\u003Cthumb-component\\n video-id=\\u002288246\\u0022 link=\\u0022https:\\/\\/javhd.com\\/en\\/id\\/88246\\/x\\u0022\\u003E"
        val decoded = p.decodeJsonString(escaped)
        assertTrue(decoded.startsWith("<thumb-component"))
        assertTrue(decoded.contains("\n"))
        assertTrue(decoded.contains("video-id=\"88246\""))
        assertTrue(decoded.contains("https://javhd.com/en/id/88246/x"))
    }

    @Test
    fun ajaxListPaginationParams() {
        // 真实分页 JSON 字段
        val body = """{"pagination_params":{"current_page":3,"total_pages":1050,"next":"https:\/\/javhd.com\/en\/japanese-porn-videos?page=4"}}"""
        val totalPages = Regex("\"total_pages\"\\s*:\\s*(\\d+)").find(body)?.groupValues?.get(1)?.toIntOrNull()
        val currentPage = Regex("\"current_page\"\\s*:\\s*(\\d+)").find(body)?.groupValues?.get(1)?.toIntOrNull()
        val next = Regex("\"next\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(body)?.groupValues?.get(1)
            ?.replace("\\/", "/")
        assertEquals(1050, totalPages)
        assertEquals(3, currentPage)
        assertEquals("https://javhd.com/en/japanese-porn-videos?page=4", next)
    }

    @Test
    fun playerApiRealResponse() {
        val p = JavhdParser()
        // 实测 player_api 完整响应（节选）
        val json = """
{"title":"Japanese brunette with small tits rides reverse cowgirl in uncensored hardcore video","poster":"https:\/\/c4.cdnjhd.com\/content-01\/thumbs\/1-DB_017_f2c\/thumbs\/thumb1\/1130x706\/thumb1.jpg","stats":{"videoTrackingUrl":"https:\/\/javhd.com\/user\/stat\/track"},"id":131220,"thumbnails":{"sprites":["https:\/\/c1.cdnjav.com\/content-01\/thumbs\/thumb1.jpg"]},"sources":[{"label":"1080p","res":"1080","src":"https:\/\/c4.cdnjhd.com\/share2\/trailers\/88246\/1min_4000_n.mp4","type":"video\/mp4"}]}
        """.trimIndent()
        val result = p.parsePlayerApi(json, "131220")
        assertEquals(1, result.streams.size)
        assertEquals("1080p", result.streams[0].label)
        assertEquals("https://c4.cdnjhd.com/share2/trailers/88246/1min_4000_n.mp4", result.streams[0].url)
        assertEquals("mp4", result.streams[0].type)
    }

    @Test
    fun latestPathNoAllSuffix() {
        // 实测：/all 会 302，正确路径是基础路径 + ?page=N
        fun buildPath(sort: String, page: Int): String {
            val sb = StringBuilder("/en/japanese-porn-videos")
            if (sort.isNotBlank()) sb.append("/$sort")
            if (page > 1) sb.append("?page=$page")
            return sb.toString()
        }
        assertEquals("/en/japanese-porn-videos", buildPath("", 1))
        assertEquals("/en/japanese-porn-videos?page=5", buildPath("", 5))
        assertEquals("/en/japanese-porn-videos/popular", buildPath("popular", 1))
        assertEquals("/en/japanese-porn-videos/top?page=2", buildPath("top", 2))
    }
}
