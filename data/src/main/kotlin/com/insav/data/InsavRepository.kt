package com.insav.data

import com.insav.data.config.RemoteConfig
import com.insav.data.config.RemoteConfigService
import com.insav.data.discovery.WumaDiscoveryService
import com.insav.data.model.*
import com.insav.data.net.Http
import com.insav.data.net.Sites
import com.insav.data.parsers.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/** 线路健康探测结果（含延迟） */
data class StreamProbeResult(
    val stream: PlayStream,
    val reachable: Boolean,
    val latencyMs: Long,
)

/**
 * 数据层门面（Repository）。
 * UI/ViewModel 只接触这个类。
 */
class InsavRepository(
    val registry: SiteRegistry = SiteRegistry(),
    val remoteConfig: RemoteConfigService = RemoteConfigService(),
    val wumaDiscovery: WumaDiscoveryService = WumaDiscoveryService(),
) {
    /** 每个站点当前选择的备用线路索引（0 = 默认直连，1..N = 远程配置 hosts 备用域名） */
    private val selectedLines = ConcurrentHashMap<String, Int>()

    // ---------- 远程配置 & 线路 & 无码站发现 ----------

    suspend fun loadConfig(force: Boolean = false): RemoteConfig =
        withContext(Dispatchers.IO) { remoteConfig.load(force) }

    suspend fun discoverWumaDomain(forceRefresh: Boolean = false): String =
        withContext(Dispatchers.IO) {
            val seeds = remoteConfig.cachedConfig()?.wumaSeedPages.orEmpty()
            wumaDiscovery.discover(seedPages = seeds, forceRefresh = forceRefresh)
        }

    fun cachedWumaDomain(): String? = wumaDiscovery.currentDomain()

    fun setSiteLine(site: String, lineIndex: Int) {
        selectedLines[site] = lineIndex.coerceAtLeast(0)
    }

    fun getSiteLine(site: String): Int = selectedLines[site] ?: 0

    fun siteHomeUrl(site: String): String = when (site) {
        "supjav" -> Sites.SUPJAV + "/"
        "perverzija" -> Sites.PERVERZIJA + "/"
        "javhd" -> Sites.JAVHD + "/en/japanese-porn-videos"
        "getav" -> Sites.GETAV + "/zh"
        else -> Sites.SUPJAV + "/"
    }

    // ---------- 列表 ----------

    suspend fun latest(site: String, page: Int = 1): VideoPage = withContext(Dispatchers.IO) {
        when (site) {
            "supjav" -> registry.supjav.latest(page)
            "perverzija" -> registry.perverzija.latest(page)
            "javhd" -> registry.javhd.latest(page = page)
            "getav" -> registry.getav.latest(page)
            else -> throw IllegalArgumentException(site)
        }
    }

    suspend fun search(site: String, keyword: String, page: Int = 1): VideoPage = withContext(Dispatchers.IO) {
        when (site) {
            "supjav" -> registry.supjav.search(keyword, page)
            "perverzija" -> registry.perverzija.search(keyword, page)
            "javhd" -> registry.javhd.search(keyword, page)
            "getav" -> registry.getav.search(keyword, page)
            else -> throw IllegalArgumentException(site)
        }
    }

    /** 聚合搜索：并发所有站点，站点失败不影响整体（保留协程取消信号） */
    suspend fun aggregateSearch(keyword: String): Map<String, VideoPage> = coroutineScope {
        val jobs = registry.allSites().map { site ->
            async {
                try {
                    site to search(site, keyword)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    site to VideoPage(emptyList())
                }
            }
        }
        jobs.associate { it.await() }
    }

    // ---------- 详情 / 播放 ----------

    suspend fun detail(site: String, url: String): VideoDetail = withContext(Dispatchers.IO) {
        when (site) {
            "supjav" -> registry.supjav.detail(url)
            "perverzija" -> registry.perverzija.detail(url)
            "javhd" -> registry.javhd.detail(url)
            "getav" -> registry.getav.detail(url)
            else -> throw IllegalArgumentException(site)
        }
    }

    /**
     * 完整播放解析：detail → 各站二跳（upload18/proto_api/player_api/deliveries）
     */
    suspend fun resolvePlay(site: String, detail: VideoDetail): PlayResult = withContext(Dispatchers.IO) {
        val result = when (site) {
            "supjav" -> registry.supjav.resolvePlay(detail)
            "perverzija" -> registry.perverzija.resolvePlay(detail)
            "javhd" -> registry.javhd.resolvePlay(detail)
            "getav" -> registry.getav.resolvePlay(detail)
            else -> throw IllegalArgumentException(site)
        }
        // 线路替换（远程配置 hosts）
        val lineIndex = getSiteLine(site)
        if (result.streams.isNotEmpty() && lineIndex > 0) {
            val applied = result.streams.map { s ->
                s.copy(url = remoteConfig.applyLine(site, s.url, lineIndex))
            }
            result.copy(streams = applied)
        } else {
            result
        }
    }

    // ---------- 播放健康探测（并发线路测速） ----------

    suspend fun probeStreamsDetailed(streams: List<PlayStream>): List<StreamProbeResult> =
        withContext(Dispatchers.IO) {
            coroutineScope {
                streams.map { s ->
                    async {
                        if (WebViewIntercept.isInterceptStream(s)) {
                            return@async StreamProbeResult(s, reachable = true, latencyMs = 0L)
                        }
                        val start = System.currentTimeMillis()
                        val ref = s.referer?.takeIf { it.isNotBlank() } ?: refererFor(s.url)
                        val ok = try {
                            val reqBuilder = if (ref.isNotBlank()) {
                                Http.request(s.url, "Referer" to ref)
                            } else {
                                Http.request(s.url)
                            }
                            Http.client.newCall(reqBuilder.build()).execute().use { r -> r.isSuccessful }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            false
                        }
                        val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                        StreamProbeResult(s, reachable = ok, latencyMs = elapsed)
                    }
                }.awaitAll()
            }
        }

    suspend fun probeStreams(streams: List<PlayStream>): List<Pair<PlayStream, Boolean>> =
        probeStreamsDetailed(streams).map { it.stream to it.reachable }

    fun refererFor(url: String): String = when {
        url.contains("helvid") || url.contains("upload18") -> "https://upload18.to/"
        url.contains("xtremestream") || url.contains("perverzija") -> "https://tube.perverzija.com/"
        url.contains("javhd") || url.contains("cdnjhd") -> Sites.JAVHD + "/"
        url.contains("getav") || url.contains("worldstatic") -> Sites.GETAV + "/"
        else -> ""
    }

    /** 合并某条流需要的全部防盗链请求头（供 ExoPlayer / LocalMediaServer 统一使用） */
    fun headersForStream(stream: PlayStream): Map<String, String> = buildMap {
        putAll(stream.headers)
        val ref = stream.referer?.takeIf { it.isNotBlank() }
            ?: get("Referer")?.takeIf { it.isNotBlank() }
            ?: refererFor(stream.url)
        if (ref.isNotBlank()) {
            put("Referer", ref)
            if (!containsKey("Origin") && ref.startsWith("http")) {
                put("Origin", ref.trimEnd('/'))
            }
        }
    }
}
