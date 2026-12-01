package com.insav.data.config

import com.insav.data.net.Http
import kotlinx.serialization.json.Json

/**
 * 远程配置服务：拉取 insav.json（gist），失败回落到内置默认。
 * 线程安全、带简单内存缓存。
 */
class RemoteConfigService(
    private val configUrl: String = DEFAULT_CONFIG_URL,
) {
    @Volatile
    private var cached: RemoteConfig? = null

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    suspend fun load(forceRefresh: Boolean = false): RemoteConfig {
        if (!forceRefresh) cached?.let { return it }
        return try {
            val raw = Http.get(configUrl)
            val cfg = json.decodeFromString<RemoteConfig>(raw)
            cached = cfg
            cfg
        } catch (e: Exception) {
            cached ?: RemoteConfig()
        }
    }

    fun cachedConfig(): RemoteConfig? = cached

    fun setLocal(cfg: RemoteConfig) { cached = cfg }

    /** 线路替换：把源域名换成远程 hosts 里配置的备用域名 */
    fun applyLine(site: String, url: String, lineIndex: Int = 0): String {
        val cfg = cached ?: return url
        val list = cfg.hosts[site.lineKey()] ?: return url
        if (list.isEmpty() || lineIndex <= 0 || lineIndex > list.size) return url
        val target = list[lineIndex - 1]
        // 把 host 部分替换掉
        return try {
            val u = java.net.URI(url)
            val t = java.net.URI(target)
            java.net.URI(t.scheme, t.authority, u.path, u.query, u.fragment).toString()
        } catch (e: Exception) { url }
    }

    private fun String.lineKey(): String = when (this) {
        "supjav" -> "1"
        "perverzija" -> "2"
        "getav" -> "3"
        "javhd" -> "4"
        else -> this
    }

    companion object {
        const val DEFAULT_CONFIG_URL =
            "https://gist.githubusercontent.com/ios151/6d0c896bfc5771978aa630db763b7af5/raw/insav.json"
    }
}
