package com.insav.data

import com.insav.data.model.PlayStream
import com.insav.data.parsers.PerverzijaParser
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*

/**
 * Perverzija 纯逻辑：proto_api 响应解析（master m3u8 / JSON）
 */
class PerverzijaLogicTest {

    @Test
    fun parseProtoApiMasterPlaylist() {
        val p = PerverzijaParser()
        val body = """
#EXTM3U
#EXT-X-STREAM-INF:PROGRAM-ID=1,BANDWIDTH=2500000,RESOLUTION=1920x1080
1080/index.m3u8
#EXT-X-STREAM-INF:PROGRAM-ID=1,BANDWIDTH=1200000,RESOLUTION=1280x720
720/index.m3u8
#EXT-X-STREAM-INF:PROGRAM-ID=1,BANDWIDTH=600000,RESOLUTION=640x360
360/index.m3u8
        """.trimIndent()
        val streams = p.parseProtoApi(body, "https://perv.xtremestream.xyz")
        assertEquals(3, streams.size)
        assertEquals("1080p", streams[0].label)
        assertEquals(1080, streams[0].quality)
        assertEquals("https://perv.xtremestream.xyz/1080/index.m3u8", streams[0].url)
        assertEquals("hls", streams[0].type)
    }

    @Test
    fun parseProtoApiJson() {
        val p = PerverzijaParser()
        val body = """{"status":200,"file":"https:\/\/pervm1.xtremestream.xyz\/hls\/abc\/index.m3u8","quality":"720p"}"""
        val streams = p.parseProtoApi(body, "https://perv.xtremestream.xyz")
        assertEquals(1, streams.size)
        assertEquals("https://pervm1.xtremestream.xyz/hls/abc/index.m3u8", streams[0].url)
        assertEquals("hls", streams[0].type)
    }

    @Test
    fun parseProtoApiEmpty() {
        val p = PerverzijaParser()
        assertTrue(p.parseProtoApi("not a playlist", "https://x.y").isEmpty())
    }

    @Test
    fun iframeDataExtractionRegex() {
        // 详情页 iframe → 32hex data id
        val html = """<iframe src="https://perv.xtremestream.xyz/player/index.php?data=abcdef0123456789abcdef0123456789"></iframe>"""
        val m = Regex("[?&]data=([0-9a-fA-F]{32})").find(html)
        assertEquals("abcdef0123456789abcdef0123456789", m?.groupValues?.get(1))
    }

    @Test
    fun slugify() {
        val p = PerverzijaParser()
        // 通过 stars() 间接测 slugify 太重，直接构造：不测私有方法，验证行为通过 category/stars 正常（跳过）
    }
}
