package com.insav.data.discovery

import com.insav.data.net.Http
import java.net.URI
import java.util.Base64

/**
 * 无码站三级域名自动发现服务（对齐 iOS v1.3.1 `wumaSeedPages` / `wumaDiscovery` 机制）
 *
 * 实测链路：
 * 1. 读取种子页列表（优先远程配置 `wumaSeedPages`，回退内置 `https://wuma.qjdx34.com/`、`https://yik.yanyunhome.com`）
 * 2. 拉取跳转页 HTML，提取 JS 内 `window.atob("...")` 的中转服务地址（如 `https://awsins.pvet89.com`）
 * 3. 拼装中转 URL：`{relay}/?u={base64(origin)}&p={base64("/")}`
 * 4. 不自动跟随重定向，读取 `302 Location` 即当前可用最新域名（如 `https://wuma.ktwx47.com`）
 * 5. 内存缓存，连不上时支持强制重新发现
 */
class WumaDiscoveryService {

    @Volatile
    private var cachedDomain: String? = null

    fun currentDomain(): String? = cachedDomain

    fun setCachedDomain(domain: String?) {
        cachedDomain = domain?.trim()?.trimEnd('/')?.takeIf { it.startsWith("https://") }
    }

    /**
     * 发现无码站最新可用域名
     */
    fun discover(
        seedPages: List<String> = DEFAULT_SEED_PAGES,
        forceRefresh: Boolean = false,
    ): String {
        if (!forceRefresh) {
            cachedDomain?.let { return it }
        }
        val candidates = (seedPages + DEFAULT_SEED_PAGES)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        if (candidates.isEmpty()) {
            throw DiscoveryException("没有配置无码站的跳转页地址")
        }

        val errors = mutableListOf<String>()
        for (seed in candidates) {
            if (!seed.startsWith("https://", ignoreCase = true)) {
                errors += "跳转页地址无效（必须是 https）: $seed"
                continue
            }
            // 每个种子最多尝试 2 次，吸收偶发 TLS/网络抖动
            for (attempt in 1..2) {
                try {
                    val discovered = discoverFromSeed(seed)
                    cachedDomain = discovered
                    return discovered
                } catch (e: Exception) {
                    if (attempt == 2) {
                        val host = runCatching { URI(seed).host }.getOrDefault(seed)
                        errors += "$host: ${e.message ?: e.javaClass.simpleName}"
                    }
                }
            }
        }
        throw DiscoveryException(
            if (errors.isEmpty()) "无码站还没有可用的域名，自动发现没成功"
            else errors.joinToString("；"),
        )
    }

    private fun discoverFromSeed(seedUrl: String): String {
        val noRedirectClient = Http.client.newBuilder()
            .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        // 第 1 步：拉取跳转页
        val (statusCode, location, html) = noRedirectClient.newCall(
            Http.request(seedUrl, *Http.browserNavigationHeaders()).build()
        ).execute().use { resp ->
            Triple(resp.code, resp.header("Location"), resp.body?.string().orEmpty())
        }

        // 若种子页本身直接 302 到目标域名
        if (statusCode in 300..399 && !location.isNullOrBlank()) {
            return normalizeOrigin(location)
        }
        if (statusCode !in 200..299) {
            throw DiscoveryException("跳转页打不开 (HTTP $statusCode)")
        }

        // 第 2 步：从 HTML 解析中转服务地址（window.atob("...") 或直链）
        val relayOrigin = extractRelayUrl(html)
            ?: throw DiscoveryException("跳转页里没找到中转服务的地址")

        // 第 3 步：拼接中转请求 URL
        val relayUrl = buildRelayRequestUrl(relayOrigin, seedUrl)
            ?: throw DiscoveryException("中转服务的地址拼不出来")

        // 第 4 步：请求中转服务拿 302 Location 落地最新域名（跨站用 cross-site 头）
        val targetLocation = noRedirectClient.newCall(
            Http.request(
                relayUrl,
                "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.8",
                "Referer" to seedUrl,
                "Sec-Fetch-Dest" to "document",
                "Sec-Fetch-Mode" to "navigate",
                "Sec-Fetch-Site" to "cross-site",
            ).build()
        ).execute().use { resp ->
            resp.header("Location")
        }

        if (targetLocation.isNullOrBlank()) {
            throw DiscoveryException("中转服务没有返回跳转")
        }
        return normalizeOrigin(targetLocation)
    }

    /** 从跳转页 JS 提取 `window.atob("...")` 解码后的中转域名 */
    fun extractRelayUrl(html: String): String? {
        val atobRegex = Regex("""atob\(\s*["']([A-Za-z0-9+/=]{8,})["']\s*\)""")
        atobRegex.findAll(html).forEach { m ->
            val decoded = runCatching {
                String(Base64.getDecoder().decode(m.groupValues[1]), Charsets.UTF_8).trim()
            }.getOrNull()
            if (!decoded.isNullOrBlank() && decoded.startsWith("https://", ignoreCase = true)) {
                return decoded.trimEnd('/')
            }
        }
        // 兜底：页面 meta refresh 或 window.location 直链
        val direct = Regex("""(?:location\.href|url)\s*=\s*["']?(https://[^"'\s;>]+)""")
            .find(html)?.groupValues?.get(1)
        return direct?.trimEnd('/')
    }

    /** 构造中转服务 URL：`{relay}/?u={base64(origin)}&p={base64(path)}` */
    fun buildRelayRequestUrl(relayOrigin: String, seedUrl: String): String? = try {
        val seedUri = URI(seedUrl)
        val origin = "${seedUri.scheme}://${seedUri.authority}"
        val pathAndQuery = (seedUri.rawPath.takeIf { !it.isNullOrBlank() } ?: "/") +
            (seedUri.rawQuery?.let { "?$it" } ?: "")
        val u = Base64.getEncoder().encodeToString(origin.toByteArray(Charsets.UTF_8))
        val p = Base64.getEncoder().encodeToString(pathAndQuery.toByteArray(Charsets.UTF_8))
        "${relayOrigin.trimEnd('/')}/?u=$u&p=$p"
    } catch (_: Exception) {
        null
    }

    private fun normalizeOrigin(url: String): String {
        val uri = URI(url.trim())
        val scheme = uri.scheme ?: "https"
        val auth = uri.authority ?: throw DiscoveryException("没有可用的站点域名")
        return "$scheme://$auth"
    }

    class DiscoveryException(message: String) : RuntimeException(message)

    companion object {
        val DEFAULT_SEED_PAGES = listOf(
            "https://wuma.qjdx34.com/",
            "https://yik.yanyunhome.com",
        )
    }
}
