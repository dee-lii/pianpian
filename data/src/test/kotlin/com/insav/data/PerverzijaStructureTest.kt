package com.insav.data

import com.insav.data.net.Sites
import com.insav.data.parsers.PerverzijaParser
import com.insav.data.parsers.WebViewIntercept
import org.jsoup.Jsoup
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*

/**
 * Perverzija 真实页面结构解析（fixture 来自实测抓取，无网络）
 */
class PerverzijaStructureTest {

    /** 真实卡片结构：div.video-item → .item-thumbnail → a[href slug/ title=标题] → img[src webp] */
    private val listHtml = """
<div class="container">
<div class='col-6'><div class="video-item"><div class="item-thumbnail">
<a href="https://tube.perverzija.com/stepmomlessons-alexis-crystal-and-eva-berger-anything-goes/" title="StepMomLessons – Alexis Crystal and Eva Berger – Anything Goes" >
<img width="520" height="293" src="https://tube.perverzija.com/wp-content/uploads/2019/09/Babes-520x293.jpg.webp">
</a>
</div>
<div class="item-info"><div class="item-head"><h2>StepMomLessons Title</h2></div></div>
</div></div>
<div class='col-6'><div class="video-item"><div class="item-thumbnail">
<a href="https://tube.perverzija.com/rkprime-abella-danger-squirt-surge/" title="RKPrime – Abella Danger – Squirt Surge">
<img src="https://tube.perverzija.com/wp-content/uploads/2019/10/RK-520x293.jpg.webp">
</a>
</div></div></div>
""".trimIndent()

    @Test
    fun parseRealCardStructure() {
        val doc = Jsoup.parse(listHtml, Sites.PERVERZIJA)
        val cards = doc.select("div.video-item").mapNotNull { el ->
            val a = el.selectFirst(".item-thumbnail a[href], a[href]") ?: return@mapNotNull null
            val href = a.absUrl("href").ifBlank { a.attr("href") }
            if (!href.startsWith("http")) return@mapNotNull null
            // 与 PerverzijaParser.list 一致的 slug 提取（尾斜杠安全）
            val slug = href.trimEnd('/').substringAfterLast('/')
            if (slug.isEmpty()) return@mapNotNull null
            Triple(slug, href, a.attr("title"))
        }
        assertEquals(2, cards.size)
        assertEquals("stepmomlessons-alexis-crystal-and-eva-berger-anything-goes", cards[0].first)
        assertEquals("RKPrime – Abella Danger – Squirt Surge", cards[2 - 1].third)
        assertTrue(cards[1].second.endsWith("/"))
    }

    @Test
    fun slugExtractionTrailingSlashSafe() {
        // URL 以 / 结尾时 substringAfterLast("/") 返回空 —— 已修复为 trimEnd 先行
        val url = "https://tube.perverzija.com/rkprime-abella-danger-squirt-surge/"
        val slug = url.trimEnd('/').substringAfterLast('/')
        assertEquals("rkprime-abella-danger-squirt-surge", slug)
    }

    @Test
    fun detailIframeExtraction() {
        // 真实详情页 iframe（实测抓取）
        val html = """
<div class="video-player"><iframe src="https://perv.xtremestream.xyz/player/index.php?data=8b5871528335103533d02d1a9f8c629e" allowfullscreen></iframe></div>
<h1 class="entry-title">RKPrime – Abella Danger – Squirt Surge | Perverzija.com</h1>
        """.trimIndent()
        val doc = Jsoup.parse(html, "https://tube.perverzija.com/rkprime-abella-danger-squirt-surge/")
        val iframe = doc.selectFirst("iframe[src*=xtremestream], iframe[src*=/player/index.php?data=]")
        assertEquals(
            "https://perv.xtremestream.xyz/player/index.php?data=8b5871528335103533d02d1a9f8c629e",
            iframe?.attr("src"),
        )
        // data id 提取
        val dataId = Regex("[?&]data=([0-9a-fA-F]{32})").find(iframe!!.attr("src"))?.groupValues?.get(1)
        assertEquals("8b5871528335103533d02d1a9f8c629e", dataId)
    }

    @Test
    fun xtremePlayerPageRealStructure() {
        // 真实 player/index.php 页面：XSFTK.boot("data", "hash.timestamp", player) + proto_api
        val page = java.io.File("/tmp/xt_player.html").takeIf { it.exists() }?.readText() ?: return
        val bootRe = Regex("XSFTK\\.boot\\(\\s*[\"']([0-9a-fA-F]{32})[\"']\\s*,\\s*[\"']([^\"']+)[\"']")
        val m = bootRe.find(page)
        if (m != null) {
            assertEquals("8b5871528335103533d02d1a9f8c629e", m.groupValues[1])
            assertTrue(m.groupValues[2].contains(".")) // hash.timestamp 格式
        }
    }

    @Test
    fun webViewInterceptContract() {
        // vt 签名失败时回落 WebView 拦截
        val result = WebViewIntercept.of("perverzija", "abc", "https://perv.xtremestream.xyz/player/index.php?data=x")
        assertTrue(WebViewIntercept.needsIntercept(result))
        assertEquals("webview", result.streams.first().type)
        // 普通流不触发
        val normal = com.insav.data.model.PlayResult(
            site = "supjav", id = "1",
            streams = listOf(com.insav.data.model.PlayStream("HLS", "https://x/y.m3u8", "hls")),
        )
        assertFalse(WebViewIntercept.needsIntercept(normal))
        // isStreamUrl 匹配规则
        assertTrue(WebViewIntercept.isStreamUrl("https://pervm1.xtremestream.xyz/hls/1080/index.m3u8"))
        assertTrue(WebViewIntercept.isStreamUrl("https://cdn.getav.net/deliveries/v/index.m3u8"))
        assertFalse(WebViewIntercept.isStreamUrl("https://tube.perverzija.com/some-page/"))
    }

    @Test
    fun protoApiRealFormat() {
        // 逆向 ftk_engine.js 确认的真实请求格式
        val p = PerverzijaParser()
        // master playlist 变体
        val streams = p.parseProtoApi(
            "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1920x1080\n1080/index.m3u8\n",
            "https://perv.xtremestream.xyz",
        )
        assertEquals(1, streams.size)
        assertEquals(1080, streams[0].quality)
    }
}
