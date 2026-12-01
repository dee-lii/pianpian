package com.insav.data

import com.insav.data.net.Sites
import org.jsoup.Jsoup
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*

/**
 * SupJav 真实页面结构解析（fixture 来自实测抓取）
 */
class SupJavStructureTest {

    /** 真实首页卡片：div.box-item → .thumb a[href绝对] img[alt] → .detail a[href相对] */
    private val listHtml = """
<div class="row box-item-list gutter-20">
<div class='col-6 col-sm-4 col-lg-3'>
    <div class='box-item'>
        <div class='thumb'>
            <a href='https://supjav.blog/video/ast-039'>
                <img src='https://upload18.cc/v/AST-039/poster.jpg' alt='AST-039 Innate Pornographic Mother of Duty'>
            </a>
        </div>
        <div class='detail'>
            <a href='video/ast-039'>
                 AST-039 Innate Pornographic Mother of Duty 12 People 4 Hours
            </a>
        </div>
    </div>
</div>
<div class='col-6 col-sm-4 col-lg-3'>
    <div class='box-item'>
        <div class='thumb'>
            <a href='https://supjav.blog/video/diy-011'>
                <img src='https://upload18.cc/v/DIY-011/poster.jpg' alt='DIY-011 A woman'>
            </a>
        </div>
        <div class='detail'><a href='video/diy-011'> DIY-011 Test </a></div>
    </div>
</div>
</div>
<div class="pagination mt-4"><a href="?page=2" class="btn">Next »</a></div>
""".trimIndent()

    @Test
    fun parseBoxItemCards() {
        val doc = Jsoup.parse(listHtml, Sites.SUPJAV + "/")
        val cards = doc.select("div.box-item")
        assertEquals(2, cards.size)

        val first = cards.first()!!
        val a = first.selectFirst("a[href*=/video/]")!!
        val rawHref = a.attr("href")
        assertTrue(rawHref.startsWith("http")) // .thumb 里是绝对链接
        val href = if (rawHref.startsWith("http")) rawHref else Sites.SUPJAV + "/" + rawHref.trimStart('/')
        assertEquals("https://supjav.blog/video/ast-039", href)
        assertEquals("ast-039", href.trimEnd('/').substringAfterLast("/"))

        // 标题优先 .detail a 文本
        val title = first.selectFirst(".detail a")?.text()?.trim()
        assertTrue(title!!.startsWith("AST-039"))
        // 封面
        val img = first.selectFirst("img[src]")?.attr("src")
        assertTrue(img!!.contains("upload18.cc"))
    }

    @Test
    fun relativeDetailLinkResolves() {
        // .detail 里是相对链接 video/ast-039
        val doc = Jsoup.parse(listHtml, Sites.SUPJAV + "/")
        val detailA = doc.selectFirst(".detail a")!!
        val resolved = java.net.URI(Sites.SUPJAV + "/").resolve(detailA.attr("href")).toString()
        assertEquals("https://supjav.blog/video/ast-039", resolved)
    }

    @Test
    fun paginationNextRelative() {
        val doc = Jsoup.parse(listHtml, Sites.SUPJAV + "/")
        val nextRaw = doc.selectFirst(".pagination a:containsOwn(Next)")?.attr("href")
        assertEquals("?page=2", nextRaw)
        // 相对 ?page= 拼回当前页
        val resolved = java.net.URI(Sites.SUPJAV + "/").resolve(nextRaw).toString()
        assertEquals("https://supjav.blog/?page=2", resolved)
    }

    @Test
    fun upload18PlayUrlBuild() {
        // 详情 embed 缺失时从番号构造 upload18 播放页
        val url = "https://supjav.blog/video/ast-039"
        val built = Sites.UPLOAD18_PLAY + url.trimEnd('/').substringAfterLast("/")
        assertEquals("https://upload18.to/play/index/ast-039", built)
    }

    @Test
    fun helvidM3u8UrlShape() {
        // 实测 PLAYER_CONFIG.m3u8 的参数形状（d=apple 签名 + IP 网段绑定）
        val sample = "https://helvid.com/m/L3YvQVNULTAzOS9oZng0dzBnZXl4L3BsYXlsaXN0Lm0zdTg?e=1794547873&h=PXgUGD0&s=abc&x=1794547873&d=apple&i=64.186.242.0%2F24&v=ast-039&k=KEY&name=upload18.m3u8"
        assertTrue(sample.contains("d=apple"))
        assertTrue(sample.contains("v=ast-039"))
        assertTrue(Regex("https?://helvid\\.com/m/[^?]+\\?").containsMatchIn(sample))
    }
}
