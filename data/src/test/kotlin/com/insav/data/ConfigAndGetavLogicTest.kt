package com.insav.data

import com.insav.data.config.CryptoConfig
import com.insav.data.config.RemoteConfig
import com.insav.data.config.RemoteConfigService
import com.insav.data.parsers.GetavParser
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*

class ConfigAndGetavLogicTest {

    @Test
    fun remoteConfigJsonParse() {
        val json = """
{
  "schema": 1,
  "notice": "",
  "update": {
    "version": "1.3.0",
    "build": 5,
    "url": "https://github.com/ios151/Insav-releases/releases/latest",
    "notes": "新增外部字幕"
  },
  "hosts": {
    "1": [],
    "2": ["https://mirror2.example.com"],
    "3": [],
    "4": []
  }
}
        """.trimIndent()
        val svc = RemoteConfigService()
        val cfg = svcJsonParse(json)
        assertEquals(1, cfg.schema)
        assertEquals("1.3.0", cfg.update?.version)
        assertEquals(5, cfg.update?.build)
        assertTrue(cfg.hosts["1"]!!.isEmpty())
        assertEquals("https://mirror2.example.com", cfg.hosts["2"]!![0])
    }

    @Test
    fun remoteConfigToleratesUnknownFields() {
        // iOS 二进制里还有 crypto/wumaDiscovery/tokenSource 等字段，安卓侧 ignoreUnknownKeys
        val json = """
{"schema":1,"notice":"n","crypto":{"aesKey":"AAAABBBBCCCCDDDDEEEEFFFFGGGGHHHH","aesIVPrefix":"iv","suffix":"s","signKey":"k","imgKey":"ik","imgIV":"iiv"},"wumaDiscovery":"https://insaws.example.com/?u=xx&p=Lw==","tokenSource":"yik","futureField":123}
        """.trimIndent()
        val cfg = svcJsonParse(json)
        assertEquals("AAAABBBBCCCCDDDDEEEEFFFFGGGGHHHH", cfg.crypto?.aesKey)
        assertEquals(32, cfg.crypto?.aesKey?.length)
        assertTrue(cfg.wumaDiscovery!!.startsWith("https://"))
    }

    @Test
    fun applyLineReplacesHost() {
        val svc = RemoteConfigService()
        svc.setLocal(
            RemoteConfig(hosts = mapOf("2" to listOf("https://mirror2.example.com")))
        )
        val replaced = svc.applyLine("perverzija", "https://tube.perverzija.com/category/xxx/page/2", 1)
        assertEquals("https://mirror2.example.com/category/xxx/page/2", replaced)
        // lineIndex=0 → 原样
        assertEquals(
            "https://tube.perverzija.com/a",
            svc.applyLine("perverzija", "https://tube.perverzija.com/a", 0)
        )
    }

    @Test
    fun getavExtractEmbedFromSources() {
        val p = GetavParser()
        val sources = """
[{"id":"v1","type":"embed","url":"https:\/\/perv.xtremestream.xyz\/player\/index.php?data=abc123","priority":1},
 {"id":"v2","type":"hls","url":"https:\/\/cdn.getav.net\/deliveries\/v\/index.m3u8","priority":2}]
        """.trimIndent()
        assertEquals("https://perv.xtremestream.xyz/player/index.php?data=abc123", p.extractEmbedFromSources(sources))
    }

    @Test
    fun getavResolvePlayDeliveries() {
        // 直接验证 deliveries 正则提取逻辑（resolvePlay 的核心）
        val html = """
some rsc garbage "url":"https://cdn.getav.net/deliveries/abc/master.m3u8" more garbage
"url":"https://static.getav.net/images/cover/x.jpg"
        """.trimIndent()
        val urls = Regex("\"url\"\\s*:\\s*\"([^\"]*deliveries[^\"]*)\"").findAll(html).map { it.groupValues[1] }.toList()
        assertEquals(1, urls.size)
        assertEquals("https://cdn.getav.net/deliveries/abc/master.m3u8", urls[0])
    }

    private fun svcJsonParse(json: String): RemoteConfig {
        // 借助 service 内部同款 Json 配置解析（镜像其行为）
        val kJson = kotlinx.serialization.json.Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
        }
        return kJson.decodeFromString<RemoteConfig>(json)
    }
}
