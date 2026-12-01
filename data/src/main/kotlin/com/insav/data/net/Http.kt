package com.insav.data.net

import kotlinx.serialization.Serializable
import okhttp3.CipherSuite
import okhttp3.ConnectionSpec
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.TlsVersion
import java.net.Authenticator
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 手动网络代理配置（支持 HTTP / SOCKS5 及可选账号密码认证）
 */
@Serializable
data class ProxyConfig(
    val enabled: Boolean = false,
    val type: String = TYPE_HTTP, // "HTTP" | "SOCKS"
    val host: String = "",
    val port: Int = 7890,
    val username: String = "",
    val password: String = "",
) {
    val isValid: Boolean
        get() = host.trim().isNotEmpty() && port in 1..65535

    val isActive: Boolean
        get() = enabled && isValid

    fun displaySummary(): String {
        if (!isActive) return "未启用（跟随系统网络）"
        val scheme = if (type.equals(TYPE_SOCKS, ignoreCase = true)) "SOCKS5" else "HTTP"
        return "$scheme · ${host.trim()}:$port"
    }

    companion object {
        const val TYPE_HTTP = "HTTP"
        const val TYPE_SOCKS = "SOCKS"

        /**
         * 支持解析用户输入/粘贴的代理地址，如：
         * - "127.0.0.1:7890"
         * - "http://192.168.1.5:7890"
         * - "socks5://user:pass@127.0.0.1:1080"
         */
        fun parseInput(raw: String, fallbackType: String = TYPE_HTTP, fallbackPort: Int = 7890): ProxyConfig {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ProxyConfig(type = fallbackType, port = fallbackPort)
            val hasScheme = trimmed.contains("://")
            val normalized = if (hasScheme) trimmed else "http://$trimmed"
            return try {
                val uri = java.net.URI(normalized)
                val parsedType = when {
                    trimmed.startsWith("socks", ignoreCase = true) -> TYPE_SOCKS
                    trimmed.startsWith("http", ignoreCase = true) -> TYPE_HTTP
                    else -> fallbackType
                }
                val host = uri.host ?: trimmed.substringBefore(":")
                val port = if (uri.port in 1..65535) uri.port else fallbackPort
                val userInfo = uri.userInfo.orEmpty()
                val user = userInfo.substringBefore(":", "")
                val pass = if (userInfo.contains(":")) userInfo.substringAfter(":") else ""
                ProxyConfig(
                    enabled = true,
                    type = parsedType,
                    host = host,
                    port = port,
                    username = user,
                    password = pass,
                )
            } catch (_: Exception) {
                ProxyConfig(enabled = true, type = fallbackType, host = trimmed, port = fallbackPort)
            }
        }
    }
}

/** 代理连通性测试结果 */
data class ProxyTestResult(
    val success: Boolean,
    val latencyMs: Long,
    val message: String,
)

/**
 * 站点常量：域名、UA、默认线路
 */
object Sites {
    const val SUPJAV = "https://supjav.blog"
    const val UPLOAD18_PLAY = "https://upload18.to/play/index/"
    const val PERVERZIJA = "https://tube.perverzija.com"
    val XTREME_HOSTS = listOf(
        "https://perv.xtremestream.xyz",
        "https://pervm1.xtremestream.xyz",
        "https://pervm2.xtremestream.xyz",
        "https://pervl5.xtremestream.xyz",
        "https://pervl6.xtremestream.xyz",
    )
    const val GETAV = "https://getav.net"
    const val GETAV_CDN = "https://static.worldstatic.com"
    const val JAVHD = "https://javhd.com"

    const val IMAGE_PROXY = "https://wsrv.nl/?url="
    const val APPLE_UA =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1"

    /** 番号/封面常见 host，需要防盗链代理时走 wsrv.nl */
    fun proxyImage(url: String?, width: Int = 600): String? {
        if (url.isNullOrBlank()) return null
        if (url.startsWith("data:")) return null
        return "$IMAGE_PROXY${java.net.URLEncoder.encode(url, "UTF-8")}&output=jpg&w=$width"
    }

    /** 规范化直连封面 URL（避免 wsrv.nl 域名策略拦截导致 400） */
    fun directImage(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val trimmed = url.trim()
        if (trimmed.startsWith("data:", ignoreCase = true)) return null
        return when {
            trimmed.startsWith("https://") || trimmed.startsWith("http://") -> trimmed
            trimmed.startsWith("//") -> "https:$trimmed"
            else -> trimmed
        }
    }

    /** 若 URL 是旧版 wsrv.nl 代理链接，解包还原原始直连图地址 */
    fun unwrapProxyImage(url: String?): String? {
        if (url.isNullOrBlank()) return null
        if (!url.startsWith(IMAGE_PROXY)) return directImage(url)
        val encoded = url.removePrefix(IMAGE_PROXY).substringBefore("&")
        return runCatching {
            directImage(java.net.URLDecoder.decode(encoded, "UTF-8"))
        }.getOrNull() ?: url
    }
}

/**
 * 共享 HTTP 客户端工厂。所有 Parser / 图片 / 播放器共用同一网络层与 CookieJar，支持代理热切换。
 */
object Http {
    @Volatile
    var userAgent: String = Sites.APPLE_UA

    val cookieJar = MemoryCookieJar()

    @Volatile
    var proxyConfig: ProxyConfig = ProxyConfig()
        private set

    private val versionCounter = AtomicInteger(1)
    val clientVersion: Int get() = versionCounter.get()

    @Volatile
    private var _client: OkHttpClient? = null

    val client: OkHttpClient
        get() = _client ?: synchronized(this) {
            _client ?: buildClient(proxyConfig).also { _client = it }
        }

    /** 更新代理配置并立即热重建 OkHttpClient（保留共享 CookieJar） */
    fun updateProxy(config: ProxyConfig) {
        synchronized(this) {
            proxyConfig = config
            applySocksAuthenticator(config)
            _client = buildClient(config)
            versionCounter.incrementAndGet()
        }
    }

    /** 用临时客户端测试代理连通性（不影响当前全局客户端） */
    fun testProxy(config: ProxyConfig, testUrl: String = Sites.SUPJAV + "/"): ProxyTestResult {
        if (config.enabled && !config.isValid) {
            return ProxyTestResult(false, 0L, "代理地址或端口无效")
        }
        val prevAuthConfig = proxyConfig
        val start = System.currentTimeMillis()
        return try {
            if (config.isActive) applySocksAuthenticator(config)
            val tempClient = buildClient(
                config = config,
                connectTimeoutSec = 8,
                readTimeoutSec = 10,
            )
            val req = request(
                testUrl,
                *browserNavigationHeaders(),
            ).build()
            tempClient.newCall(req).execute().use { resp ->
                val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                if (resp.isSuccessful || resp.code in 300..399) {
                    ProxyTestResult(true, elapsed, "连接成功 · HTTP ${resp.code} (${elapsed}ms)")
                } else {
                    ProxyTestResult(false, elapsed, "代理已连通但目标返回 HTTP ${resp.code}")
                }
            }
        } catch (e: Exception) {
            val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            ProxyTestResult(false, elapsed, e.localizedMessage ?: e.javaClass.simpleName)
        } finally {
            // 还原当前生效配置的 SOCKS 认证器
            applySocksAuthenticator(prevAuthConfig)
        }
    }

    private fun buildClient(
        config: ProxyConfig,
        connectTimeoutSec: Long = 15,
        readTimeoutSec: Long = 25,
    ): OkHttpClient {
        val specs = listOf(
            ConnectionSpec.MODERN_TLS,
            ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
                .tlsVersions(TlsVersion.TLS_1_2)
                .cipherSuites(
                    CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256,
                    CipherSuite.TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256,
                    CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384,
                    CipherSuite.TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384,
                    CipherSuite.TLS_ECDHE_ECDSA_WITH_CHACHA20_POLY1305_SHA256,
                    CipherSuite.TLS_ECDHE_RSA_WITH_CHACHA20_POLY1305_SHA256,
                )
                .build(),
            ConnectionSpec.COMPATIBLE_TLS,
            ConnectionSpec.CLEARTEXT,
        )
        val dispatcher = okhttp3.Dispatcher().apply {
            maxRequests = 128
            maxRequestsPerHost = 64
        }
        val connectionPool = okhttp3.ConnectionPool(32, 2, TimeUnit.MINUTES)
        val builder = OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(connectionPool)
            .cookieJar(cookieJar)
            .connectionSpecs(specs)
            .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .writeTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .followRedirects(true)

        if (config.isActive) {
            val proxyType = if (config.type.equals(ProxyConfig.TYPE_SOCKS, ignoreCase = true)) {
                Proxy.Type.SOCKS
            } else {
                Proxy.Type.HTTP
            }
            builder.proxy(Proxy(proxyType, InetSocketAddress.createUnresolved(config.host.trim(), config.port)))
            if (proxyType == Proxy.Type.HTTP && config.username.isNotBlank()) {
                val credential = Credentials.basic(config.username, config.password)
                builder.proxyAuthenticator { _, response ->
                    if (response.request.header("Proxy-Authorization") != null) {
                        null
                    } else {
                        response.request.newBuilder()
                            .header("Proxy-Authorization", credential)
                            .build()
                    }
                }
            }
        }
        return builder.build()
    }

    private fun applySocksAuthenticator(config: ProxyConfig) {
        if (config.isActive &&
            config.type.equals(ProxyConfig.TYPE_SOCKS, ignoreCase = true) &&
            config.username.isNotBlank()
        ) {
            val user = config.username
            val pass = config.password.toCharArray()
            Authenticator.setDefault(object : Authenticator() {
                override fun getPasswordAuthentication(): PasswordAuthentication {
                    return PasswordAuthentication(user, pass)
                }
            })
        } else {
            Authenticator.setDefault(null)
        }
    }

    /** 标准浏览器页面导航请求头（避免 Cloudflare 误判裸 UA 为无头爬虫返回 403） */
    fun browserNavigationHeaders(
        referer: String? = null,
        acceptLanguage: String = "zh-CN,zh;q=0.9,en;q=0.8",
    ): Array<Pair<String, String>> = buildList {
        add("Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,*/*;q=0.8")
        add("Accept-Language" to acceptLanguage)
        add("Sec-Fetch-Dest" to "document")
        add("Sec-Fetch-Mode" to "navigate")
        add("Sec-Fetch-Site" to if (referer.isNullOrBlank()) "none" else "same-origin")
        add("Sec-Fetch-User" to "?1")
        add("Upgrade-Insecure-Requests" to "1")
        if (!referer.isNullOrBlank()) {
            add("Referer" to referer)
        }
    }.toTypedArray()

    fun request(url: String, vararg headers: Pair<String, String>): Request.Builder {
        val b = Request.Builder().url(url).header("User-Agent", userAgent)
        for ((k, v) in headers) b.header(k, v)
        return b
    }

    /** 同步 GET（解析器都在 IO 线程调用） */
    fun get(url: String, vararg headers: Pair<String, String>): String {
        client.newCall(request(url, *headers).build()).execute().use { resp ->
            val body = resp.body?.string() ?: ""
            if (!resp.isSuccessful) throw HttpException(resp.code, url, body.take(300))
            return body
        }
    }

    class HttpException(val code: Int, val url: String, val snippet: String) :
        RuntimeException("HTTP $code for $url :: $snippet")
}

/** Cloudflare 拦截页特征（注意：challenge-platform 脚本引用存在于所有 CF 站点，不算拦截） */
fun isCloudflareChallenge(html: String): Boolean =
    // 拦截页标题 + 无实质内容
    (html.contains("Attention Required") && !html.contains("video-item") && !html.contains("entry-title")) ||
        html.contains("cf-browser-verification") ||
        html.contains("cf_chl_opt") ||
        html.contains("Just a moment...") ||
        html.contains("Checking your browser before accessing") ||
        html.contains("Enable JavaScript and cookies to continue")

/** 判断任意异常是否属于 Cloudflare 拦截（403/503 或 CloudflareException） */
fun isCloudflareError(error: Throwable?): Boolean {
    if (error == null) return false
    if (error is com.insav.data.parsers.CloudflareException) return true
    if (error is Http.HttpException) {
        if (error.code == 403 || error.code == 503) {
            return isCloudflareChallenge(error.snippet) ||
                error.url.contains("getav.net", ignoreCase = true) ||
                error.snippet.contains("cloudflare", ignoreCase = true) ||
                error.snippet.contains("Just a moment", ignoreCase = true)
        }
    }
    return false
}
