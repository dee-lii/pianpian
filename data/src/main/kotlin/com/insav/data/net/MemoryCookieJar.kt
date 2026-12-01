package com.insav.data.net

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import java.util.concurrent.ConcurrentHashMap

/**
 * 简单内存 CookieJar：跨请求保持会话（GetAV 过盾后 cf_clearance、JavHD 会话等）。
 */
class MemoryCookieJar : CookieJar {
    private val store = ConcurrentHashMap<String, List<Cookie>>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        val key = hostKey(url)
        val merged = (store[key] ?: emptyList()).filter { old ->
            cookies.none { it.name == old.name && it.domain == old.domain && it.path == old.path }
        } + cookies
        store[key] = merged
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        val matched = mutableListOf<Cookie>()
        for ((key, list) in store.entries) {
            val valid = list.filter { it.expiresAt > now }
            if (valid.size != list.size) {
                store[key] = valid
            }
            for (cookie in valid) {
                if (cookie.matches(url)) {
                    matched += cookie
                }
            }
        }
        return matched
    }

    /** GetAV WebView 过盾后把 cf_clearance 注入这里 */
    fun inject(host: String, name: String, value: String, path: String = "/", domain: String = host) {
        val cleanDomain = domain.removePrefix(".")
        val url = HttpUrl.Builder().scheme("https").host(host).build()
        val cookie = Cookie.Builder()
            .name(name)
            .value(value)
            .domain(cleanDomain)
            .path(path)
            .expiresAt(System.currentTimeMillis() + 30L * 24 * 3600 * 1000)
            .build()
        val key = hostKey(url)
        store[key] = (store[key] ?: emptyList()).filter { it.name != name } + cookie
    }

    /**
     * 批量注入来自 Android CookieManager.getCookie(url) 的整串 Cookie（形如 "a=1; cf_clearance=xxx; b=2"）
     */
    fun injectCookieHeader(host: String, cookieHeader: String): Int {
        if (cookieHeader.isBlank()) return 0
        var count = 0
        cookieHeader.split(";").forEach { part ->
            val trimmed = part.trim()
            val eq = trimmed.indexOf('=')
            if (eq > 0) {
                val name = trimmed.substring(0, eq).trim()
                val value = trimmed.substring(eq + 1).trim()
                if (name.isNotEmpty() && value.isNotEmpty()) {
                    inject(host = host, name = name, value = value, domain = host)
                    count++
                }
            }
        }
        return count
    }

    /** 检查某站点是否已有指定名称的有效 Cookie（如 cf_clearance） */
    fun hasCookie(host: String, name: String): Boolean {
        val url = HttpUrl.Builder().scheme("https").host(host).build()
        return loadForRequest(url).any { it.name == name }
    }

    fun clear() = store.clear()

    private fun hostKey(url: HttpUrl): String = "${url.scheme}://${url.host}"
}
