package com.insav.data

import com.insav.data.parsers.JavhdParser
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*

/**
 * JavHD 纯逻辑：thumb-component 属性解析 + player_api JSON 解析
 */
class JavhdLogicTest {

    private val ajaxJson = """
{"status":1,"template":"\u003Cthumb-component\n      type-thumb=\u0022video\u0022\n      video-id=\u002288246\u0022\n      link-content=\u0022https:\/\/javhd.com\/en\/id\/88246\/japanese-brunette-with-small-tits-rides-reverse-cowgirl-in-uncensored\u0022\n      url-thumb=\u0022https:\/\/c4.cdnjhd.com\/content-01\/thumbs\/1-DB_017_f2c\/thumbs\/thumb1\/374x233\/thumb1.jpg\u0022\n                    has-label=\u0022premium\u0022\n            title=\u0022Japanese brunette with small tits rides reverse cowgirl in uncensored hardcore video\u0022\n      views=\u002211\u0022\n      likes=\u002250\u0022\n      \u003E\u003C\/thumb-component\u003E\u003Cthumb-component\n      type-thumb=\u0022video\u0022\n      video-id=\u002288247\u0022\n      link-content=\u0022\/en\/id\/88247\/second-video\u0022\n      url-thumb=\u0022https:\/\/c4.cdnjhd.com\/t2.jpg\u0022\n            title=\u0022Second video title\u0022\n      \u003E\u003C\/thumb-component\u003E","results_count":2,"pagination_params":{"current_page":1,"total_pages":42,"current_url":"https:\/\/javhd.com\/en\/japanese-porn-videos\/all","prev":"","next":"https:\/\/javhd.com\/en\/japanese-porn-videos\/all?page=2"},"actualTitle":"Uncensored"}
    """.trimIndent()

    @Test
    fun parseAjaxListTemplate() {
        // 用真实 parser 的 parseAjaxBody 测 unicode 转义 JSON 解析（不触网）
        val p = JavhdParser()
        val page = p.parseAjaxBody(ajaxJson)
        val cards = page.cards
        assertEquals(2, cards.size)
        assertEquals("88246", cards[0].id)
        assertEquals("https://javhd.com/en/id/88246/japanese-brunette-with-small-tits-rides-reverse-cowgirl-in-uncensored", cards[0].url)
        assertTrue(cards[0].cover!!.contains("374x233"))
        assertTrue(cards[0].isPremium)
        assertEquals("88247", cards[1].id)
        assertFalse(cards[1].isPremium)
    }

    @Test
    fun parsePlayerApiSources() {
        val p = JavhdParser()
        val json = """
{"title":"t","poster":"https:\/\/c4.cdnjhd.com\/p.jpg","id":131220,
 "sources":[{"label":"1080p","res":"1080","src":"https:\/\/c4.cdnjhd.com\/share2\/trailers\/88246\/1min_4000_n.mp4","type":"video\/mp4"},
            {"label":"720p","res":"720","src":"https:\/\/c4.cdnjhd.com\/t.mp4","type":"video\/mp4"}]}
        """.trimIndent()
        val result = p.parsePlayerApi(json, "131220")
        assertEquals(2, result.streams.size)
        assertEquals("1080p", result.streams[0].label)
        assertEquals(1080, result.streams[0].quality)
        assertEquals("https://c4.cdnjhd.com/share2/trailers/88246/1min_4000_n.mp4", result.streams[0].url)
        assertEquals("mp4", result.streams[0].type)
        assertEquals("javhd", result.site)
    }

    @Test
    fun parsePlayerApiEmptyFails() {
        val p = JavhdParser()
        assertThrows(com.insav.data.parsers.ParseException::class.java) {
            p.parsePlayerApi("""{"error":"not found"}""", "1")
        }
    }

    @Test
    fun decodeJsonString() {
        val p = JavhdParser()
        assertEquals("<thumb", p.decodeJsonString("\\u003Cthumb"))
        assertEquals("a/b&c", p.decodeJsonString("a\\/b\\u0026c"))
        assertEquals("say \"hi\"", p.decodeJsonString("say \\\"hi\\\""))
    }

    // ---- 镜像实现保留作为对照（parseAjaxBody 已覆盖） ----
    private fun parseTemplate(body: String): List<com.insav.data.model.VideoCard> {
        val p = JavhdParser()
        return p.parseAjaxBody(body).cards
    }
}
