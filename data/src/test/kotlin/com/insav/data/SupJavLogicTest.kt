package com.insav.data

import com.insav.data.parsers.SupJavParser
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.assertThrows

/**
 * 纯逻辑测试：PlayerConfig 提取（无网络）
 */
class SupJavLogicTest {

    private val playerHtml = """
        <html><head><script>
        window.PLAYER_CONFIG = {"theme":"glass","m3u8":"https:\/\/helvid.com\/m\/L3YvQVNULTAzOS9oZng0dzBnZXl4L3BsYXlsaXN0Lm0zdTg?e=1794547873\u0026h=PXgUGD0-fyIKe6IUqadbF8bJ84bpkWI8qXpK7bUoh78\u0026s=aDrS29pO9jNA2QgVGWORLWKO\u0026x=1794547873\u0026d=apple\u0026i=64.186.242.0%2F24\u0026v=ast-039\u0026k=W0sJUA9k8L8d_rlCHiEGjvYT3EZW3-5slg-HRDVuckE\u0026name=upload18.m3u8","alternate720":"","workerDomains":["helvid.com"],"nativeHlsPreferred":true,"videoHash":"0608832c2fd00e0fa81a0eb30c8416c5","videoKey":"ast-039","vodId":"2000042304","vodUid":"225","minViewTime":600,"thumb":"","duration":0,"previewSeeks":[],"loc":1};
        </script></head><body>ok</body></html>
    """.trimIndent()

    @Test
    fun extractPlayerConfigM3u8() {
        val p = SupJavParser()
        val cfg = p.extractPlayerConfig(playerHtml)
        val m3u8 = cfg["m3u8"]!!
        assertTrue(m3u8.startsWith("https://helvid.com/m/"))
        assertTrue(m3u8.contains("e=1794547873"))
        assertTrue(m3u8.contains("&h=PXgUGD0-fyIKe6IUqadbF8bJ84bpkWI8qXpK7bUoh78"))
        assertTrue(m3u8.contains("d=apple"))
        assertTrue(m3u8.contains("v=ast-039"))
        assertTrue(m3u8.endsWith("name=upload18.m3u8"))
        // alternate720 为空不该出现在结果里
        assertEquals("", cfg["alternate720"])
        assertEquals("ast-039", cfg["videoKey"])
        assertEquals("2000042304", cfg["vodId"])
    }

    @Test
    fun extractPlayerConfigMissing() {
        val p = SupJavParser()
        assertTrue(p.extractPlayerConfig("<html>no config</html>").isEmpty())
    }

    @Test
    fun supjavDetailIframeRegex() {
        // 真实详情页结构（实测抓取）
        val html = """
        <div id="body">
          <div class="container" id="page-video" @vue:mounted="init">
            <div id="player" ref="player">
              <iframe src="https://upload18.org/play/index/ast-039" frameborder="0" allowfullscreen></iframe>
            </div>
            <h1>AST-039 Innate Pornographic Mother of Duty 12 People 4 Hours</h1>
          </div>
        </div>
        """.trimIndent()
        val doc = org.jsoup.Jsoup.parse(html, "https://supjav.blog/video/ast-039")
        val iframe = doc.selectFirst("#player iframe")
        assertEquals("https://upload18.org/play/index/ast-039", iframe?.attr("src"))
    }
}
