package com.insav.data

import com.insav.data.config.RemoteConfig
import com.insav.data.config.RemoteConfigService
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*

/**
 * Repository 门面逻辑（离线部分：线路替换、路由、站点注册）
 */
class InsavRepositoryTest {

    @Test
    fun siteRegistryRoutes() {
        val r = com.insav.data.parsers.SiteRegistry()
        assertSame(r.supjav, r.parser("supjav"))
        assertSame(r.perverzija, r.parser("perverzija"))
        assertSame(r.javhd, r.parser("javhd"))
        assertSame(r.getav, r.parser("getav"))
        assertThrows(IllegalArgumentException::class.java) { r.parser("unknown") }
        assertEquals(listOf("supjav", "perverzija", "javhd", "getav"), r.allSites())
    }

    @Test
    fun applyLineAllSites() {
        val svc = RemoteConfigService()
        svc.setLocal(
            RemoteConfig(
                hosts = mapOf(
                    "1" to listOf("https://supjav-mirror.example.com"),
                    "2" to listOf("https://perv-mirror.example.com"),
                    "3" to listOf("https://getav-mirror.example.com"),
                    "4" to listOf("https://javhd-mirror.example.com"),
                )
            )
        )
        assertEquals(
            "https://supjav-mirror.example.com/video/abc",
            svc.applyLine("supjav", "https://supjav.blog/video/abc", 1),
        )
        assertEquals(
            "https://perv-mirror.example.com/category/x",
            svc.applyLine("perverzija", "https://tube.perverzija.com/category/x", 1),
        )
        assertEquals(
            "https://getav-mirror.example.com/zh/videos/abc-123",
            svc.applyLine("getav", "https://getav.net/zh/videos/abc-123", 1),
        )
        assertEquals(
            "https://javhd-mirror.example.com/en/japanese-porn-videos",
            svc.applyLine("javhd", "https://javhd.com/en/japanese-porn-videos", 1),
        )
        // 查询参数保留
        assertEquals(
            "https://supjav-mirror.example.com/?s=abc&page=2",
            svc.applyLine("supjav", "https://supjav.blog/?s=abc&page=2", 1),
        )
    }

    @Test
    fun applyLineOutOfRangeKeepsOriginal() {
        val svc = RemoteConfigService()
        svc.setLocal(RemoteConfig(hosts = mapOf("1" to listOf("https://m.example.com"))))
        // lineIndex 超界
        assertEquals(
            "https://supjav.blog/a",
            svc.applyLine("supjav", "https://supjav.blog/a", 5),
        )
        // hosts 空
        svc.setLocal(RemoteConfig())
        assertEquals(
            "https://supjav.blog/a",
            svc.applyLine("supjav", "https://supjav.blog/a", 1),
        )
    }

    @Test
    fun javCodeRoundTrip() {
        // 搜索场景：番号提取后用于构造搜索词
        val code = com.insav.data.model.JavCode.parse("Watch [AST-039] online free")
        assertNotNull(code)
        assertEquals("AST-039", code!!.full)
        assertEquals("AST", code.prefix)
        assertEquals("039", code.number)
    }

    @Test
    fun sitesConstantsConsistency() {
        // 站点常量与 iOS 版一致（逆向确认）
        assertEquals("https://supjav.blog", com.insav.data.net.Sites.SUPJAV)
        assertEquals("https://upload18.to/play/index/", com.insav.data.net.Sites.UPLOAD18_PLAY)
        assertEquals("https://tube.perverzija.com", com.insav.data.net.Sites.PERVERZIJA)
        assertEquals("https://getav.net", com.insav.data.net.Sites.GETAV)
        assertEquals("https://javhd.com", com.insav.data.net.Sites.JAVHD)
        assertEquals(5, com.insav.data.net.Sites.XTREME_HOSTS.size)
        assertTrue(com.insav.data.net.Sites.XTREME_HOSTS.all { it.contains("xtremestream.xyz") })
    }

    @Test
    fun cloudflareDetectionPositiveCases() {
        // 真实 CF 拦截页特征
        assertTrue(com.insav.data.net.isCloudflareChallenge("<title>Attention Required! | Cloudflare</title>"))
        assertTrue(com.insav.data.net.isCloudflareChallenge("cf-browser-verification"))
        assertTrue(com.insav.data.net.isCloudflareChallenge("cf_chl_opt"))
        assertTrue(com.insav.data.net.isCloudflareChallenge("Just a moment..."))
    }

    @Test
    fun cloudflareDetectionNegativeCases() {
        // 正常页面带 challenge-platform 脚本引用不算拦截（实测 perverzija 首页有此脚本）
        val normalPage = "<html><script src=\"/cdn-cgi/challenge-platform/scripts/jsd/main.js\"></script><div class=\"video-item\">content</div></html>"
        assertFalse(com.insav.data.net.isCloudflareChallenge(normalPage))
        // 有正文内容的 Attention 字样（标题引用）不算
        val contentPage = "<div>Discussing Attention Required pages</div><div class=\"entry-title\">video</div>"
        assertFalse(com.insav.data.net.isCloudflareChallenge(contentPage))
        assertFalse(com.insav.data.net.isCloudflareChallenge("<html><body>ok</body></html>"))
    }

    @Test
    fun memoryCookieJarHeaderInjection() {
        val jar = com.insav.data.net.MemoryCookieJar()
        val count = jar.injectCookieHeader("getav.net", "foo=bar; cf_clearance=token_12345; theme=dark")
        assertEquals(3, count)
        assertTrue(jar.hasCookie("getav.net", "cf_clearance"))
        assertFalse(jar.hasCookie("getav.net", "missing"))
    }

    @Test
    fun webViewInterceptPlayResultRoundTrip() {
        val original = com.insav.data.model.PlayResult(
            site = "supjav",
            id = "AST-039",
            streams = listOf(
                com.insav.data.model.PlayStream(
                    label = "主线路 HLS",
                    url = "https://helvid.com/m/test.m3u8?a=1&b=2",
                    type = "hls",
                    quality = 1080,
                ),
                com.insav.data.model.PlayStream(
                    label = "备用 720p",
                    url = "https://helvid.com/m/test720.m3u8",
                    type = "hls",
                    quality = 720,
                ),
            ),
        )
        val json = com.insav.data.parsers.WebViewIntercept.encodePlayResult(original)
        val decoded = com.insav.data.parsers.WebViewIntercept.decodePlayResult(json)
        assertEquals(original, decoded)
        assertFalse(com.insav.data.parsers.WebViewIntercept.needsIntercept(original))

        val interceptResult = com.insav.data.parsers.WebViewIntercept.of(
            "perverzija",
            "slug-1",
            "https://perv.xtremestream.xyz/player/index.php?data=1234",
        )
        assertTrue(com.insav.data.parsers.WebViewIntercept.needsIntercept(interceptResult))
        assertEquals(
            "https://perv.xtremestream.xyz/player/index.php?data=1234",
            com.insav.data.parsers.WebViewIntercept.extractEmbed(
                com.insav.data.parsers.WebViewIntercept.encodePlayResult(interceptResult)
            ),
        )
    }

    @Test
    fun repositoryLineSelectionAndCloudflareDetection() {
        val repo = InsavRepository()
        assertEquals(0, repo.getSiteLine("supjav"))
        repo.setSiteLine("supjav", 2)
        assertEquals(2, repo.getSiteLine("supjav"))
        repo.setSiteLine("supjav", -1)
        assertEquals(0, repo.getSiteLine("supjav"))

        assertTrue(com.insav.data.net.isCloudflareError(com.insav.data.parsers.CloudflareException("https://getav.net/zh")))
        assertTrue(com.insav.data.net.isCloudflareError(com.insav.data.net.Http.HttpException(403, "https://getav.net/zh", "Forbidden")))
        assertFalse(com.insav.data.net.isCloudflareError(com.insav.data.net.Http.HttpException(404, "https://supjav.blog/x", "Not Found")))
    }

    @Test
    fun imageUrlDirectAndUnwrap() {
        val raw = "https://upload18.cc/v/KSXA-54059/poster.jpg"
        assertEquals(raw, com.insav.data.net.Sites.directImage(raw))
        assertEquals("https://cdn.example.com/a.jpg", com.insav.data.net.Sites.directImage("//cdn.example.com/a.jpg"))
        assertNull(com.insav.data.net.Sites.directImage("data:image/gif;base64,R0lGOD"))

        val proxied = com.insav.data.net.Sites.proxyImage(raw)!!
        assertTrue(proxied.startsWith("https://wsrv.nl/?url="))
        assertEquals(raw, com.insav.data.net.Sites.unwrapProxyImage(proxied))
    }

    @Test
    fun proxyConfigParseAndValidate() {
        val http = com.insav.data.net.ProxyConfig.parseInput("127.0.0.1:7890")
        assertTrue(http.isActive)
        assertEquals("HTTP", http.type)
        assertEquals("127.0.0.1", http.host)
        assertEquals(7890, http.port)

        val socks = com.insav.data.net.ProxyConfig.parseInput("socks5://alice:secret@192.168.1.9:10808")
        assertTrue(socks.isActive)
        assertEquals("SOCKS", socks.type)
        assertEquals("192.168.1.9", socks.host)
        assertEquals(10808, socks.port)
        assertEquals("alice", socks.username)
        assertEquals("secret", socks.password)

        val invalid = com.insav.data.net.ProxyConfig(enabled = true, host = "", port = 7890)
        assertFalse(invalid.isActive)
    }

    @Test
    fun getavRscEscapedListAndStreamsParse() {
        val parser = com.insav.data.parsers.GetavParser()
        val listHtml = """
            <script>self.__next_f.push([1,"{\"movies\":[{\"id\":\"JUR-910\",\"title\":\"JUR-910 测试标题\",\"img\":null,\"localImg\":\"/images/cover/JUR-910_abc.jpg\",\"durationFormatted\":\"02:25:42.000\"}]}"])</script>
        """.trimIndent()
        val page = parser.parseListHtml(listHtml, 1)
        assertEquals(1, page.cards.size)
        assertEquals("jur-910", page.cards[0].id)
        assertEquals("JUR-910 测试标题", page.cards[0].title)
        assertEquals("https://static.worldstatic.com/images/cover/JUR-910_abc.jpg", page.cards[0].cover)
        assertEquals("02:25:42", page.cards[0].duration)

        val detailHtml = """
            <script>self.__next_f.push([1,"\"videoSources\":[{\"id\":\"a1\",\"type\":\"raw_240p\",\"url\":\"https://static.worldstatic.com/cdn/assets/deliveries/v2/abc/index.txt?t=1\\u0026e=1829088000\",\"priority\":20},{\"id\":\"a2\",\"type\":\"raw_1080p\",\"url\":\"https://static.worldstatic.com/cdn/assets/deliveries/v2/def/index.txt?t=2\\u0026e=1829088000\",\"priority\":25}]"])</script>
        """.trimIndent()
        val streams = parser.extractStreamsFromHtml(detailHtml)
        assertEquals(2, streams.size)
        assertEquals("1080p HLS", streams[0].label)
        assertEquals(1080, streams[0].quality)
        assertEquals("hls", streams[0].type)
        assertEquals("https://getav.net/", streams[0].referer)
        assertEquals(
            "https://static.worldstatic.com/cdn/assets/deliveries/v2/def/index.txt?t=2&e=1829088000",
            streams[0].url,
        )
        assertFalse(streams[0].url.contains("\\"))
    }

    @Test
    fun helvidAndWumaDiscoveryAndFc2Code() {
        // 1) FC2-PPV 番号解析
        val fc2 = com.insav.data.model.JavCode.parse("FC2-PPV-4512345 标题")
        assertNotNull(fc2)
        assertEquals("FC2-PPV-4512345", fc2!!.full)

        // 2) HelvidPlayer 独立组件解析
        val helvidHtml = """
            window.PLAYER_CONFIG = {"m3u8":"https:\/\/helvid.com\/m\/a.m3u8?k=1\u0026d=apple","alternate720":"https:\/\/helvid.com\/m\/720.m3u8"};
        """.trimIndent()
        val helvidStreams = com.insav.data.players.HelvidPlayer.parsePlayerHtml(helvidHtml, "https://upload18.to/")
        assertEquals(2, helvidStreams.size)
        assertEquals("helvid · 签名直连", helvidStreams[0].label)
        assertEquals("helvid · alternate720", helvidStreams[1].label)
        assertEquals("https://upload18.to/", helvidStreams[0].referer)

        // 3) WumaDiscoveryService 解析跳转页 window.atob 中转地址
        val wuma = com.insav.data.discovery.WumaDiscoveryService()
        val seedHtml = """var strU=window.atob("aHR0cHM6Ly9hd3NpbnMucHZldDg5LmNvbQ==")+"/?u="+..."""
        val relay = wuma.extractRelayUrl(seedHtml)
        assertEquals("https://awsins.pvet89.com", relay)
        val relayReq = wuma.buildRelayRequestUrl(relay!!, "https://wuma.qjdx34.com/")
        assertEquals("https://awsins.pvet89.com/?u=aHR0cHM6Ly93dW1hLnFqZHgzNC5jb20=&p=Lw==", relayReq)

        // 4) XtremeStreamPlayer boot('32hex', 'vt') 提取
        val bootHtml = """boot("0123456789abcdef0123456789abcdef", "dG9rZW5fMTIz")"""
        assertEquals("dG9rZW5fMTIz", com.insav.data.players.XtremeStreamPlayer.extractBootSignature(bootHtml))
    }
}
