package com.insav.data

import com.insav.data.net.Sites
import com.insav.data.parsers.GetavParser
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*

/**
 * GetAV RSC 协议解析（fixture 按实测结构构造）
 */
class GetavStructureTest {

    /** RSC 流内的视频数据形态（title + images/cover 成对 + /zh/videos/{id}） */
    private val rscPayload = """
2:["$","div",null,{"children":[["\u0024","section",null,{"videos":[
{"id":"abc-123","title":"First Video Title Here","cover":"https://static.worldstatic.com/images/cover/abc-123.jpg","durationSeconds":720,"durationFormatted":"12:00"},
{"id":"def-456","title":"Second Video","cover":"https://static.worldstatic.com/images/cover/def-456.jpg","durationSeconds":1500}
]}]}]
""".trimIndent()

    @Test
    fun rscTitleExtraction() {
        val titles = Regex("\"title\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
            .findAll(rscPayload).map { it.groupValues[1] }.toList()
        assertEquals(2, titles.size)
        assertEquals("First Video Title Here", titles[0])
    }

    @Test
    fun rscCoverExtraction() {
        val covers = Regex("\"(https?://[^\"]*/images/cover/[^\"]*)\"")
            .findAll(rscPayload).map { it.groupValues[1] }.toList()
        assertEquals(2, covers.size)
        assertTrue(covers[0].contains("worldstatic.com"))
    }

    @Test
    fun rscVideoIdExtraction() {
        val ids = Regex("/zh/videos/([A-Za-z0-9]+(?:-[A-Za-z0-9]+)+)")
            .findAll("link to /zh/videos/abc-123 and /zh/videos/def-456 here")
            .map { it.groupValues[1] }.distinct().toList()
        assertEquals(listOf("abc-123", "def-456"), ids)
    }

    @Test
    fun videoSourcesEmbedPriority() {
        val p = GetavParser()
        // 多源时优先 embed 类型
        val sources = """
[{"type":"hls","url":"https://cdn/1.m3u8"},{"type":"embed","url":"https://perv.xtremestream.xyz/player/index.php?data=abc"}]
        """.trimIndent()
        assertEquals(
            "https://perv.xtremestream.xyz/player/index.php?data=abc",
            p.extractEmbedFromSources(sources),
        )
    }

    @Test
    fun videoSourcesFallbackAnyPlayerUrl() {
        val p = GetavParser()
        // 无 type 标记时按 url 内容匹配 embed/player
        val sources = """[{"url":"https://stream.example.com/player/xyz","priority":1}]"""
        assertEquals("https://stream.example.com/player/xyz", p.extractEmbedFromSources(sources))
    }

    @Test
    fun deliveriesExtractionFromDetail() {
        // 详情 RSC 流里的自有 CDN deliveries
        val html = """
garbage "videoSources":[{"type":"hls","url":"https://cdn.getav.net/deliveries/abc/master.m3u8"}]
also "url":"https://static.worldstatic.com/images/cover/x.jpg" noise
        """.trimIndent()
        val urls = Regex("\"url\"\\s*:\\s*\"([^\"]*deliveries[^\"]*)\"")
            .findAll(html).map { it.groupValues[1] }.toList()
        assertEquals(1, urls.size)
        assertTrue(urls[0].endsWith("master.m3u8"))
    }

    @Test
    fun coverProxyWrapsWorldstatic() {
        // worldstatic 有防盗链，应走 wsrv.nl 代理
        val proxied = Sites.proxyImage("https://static.worldstatic.com/images/cover/x.jpg", 600)
        assertNotNull(proxied)
        assertTrue(proxied!!.startsWith("https://wsrv.nl/?url="))
        assertTrue(proxied.contains("worldstatic"))
    }

    @Test
    fun rscHeaderContract() {
        // RSC 协议请求必须带的头（App Router 数据流）
        val headers = listOf("RSC" to "1", "Referer" to Sites.GETAV + "/zh")
        assertEquals("1", headers.toMap()["RSC"])
        assertEquals("https://getav.net/zh", headers.toMap()["Referer"])
    }
}
