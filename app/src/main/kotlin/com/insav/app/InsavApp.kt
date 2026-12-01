package com.insav.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.insav.app.data.LocalStore
import com.insav.app.download.VideoDownloadManager
import com.insav.data.InsavRepository
import com.insav.data.model.VideoCard
import com.insav.data.net.Http
import com.insav.data.net.ProxyConfig
import com.insav.data.net.Sites
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap

/**
 * 全局应用容器：统一管理单例 Repository、本地持久化 Store、卡片预览缓存、全局代理生效，
 * 并通过 Coil ImageLoaderFactory 动态复用 Http.client（支持代理热切换与旧 wsrv 链接自动解包）。
 */
class InsavApp : Application(), ImageLoaderFactory {

    lateinit var repository: InsavRepository
        private set

    lateinit var localStore: LocalStore
        private set

    lateinit var downloadManager: VideoDownloadManager
        private set

    /** 列表点击进详情页时的瞬时预览缓存，避免详情页白屏等待 */
    private val cardPreviewCache = ConcurrentHashMap<String, VideoCard>()

    @Volatile
    private var cachedImageClientVersion: Int = -1

    @Volatile
    private var cachedImageClient: OkHttpClient? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        repository = InsavRepository()
        localStore = LocalStore(this)
        downloadManager = VideoDownloadManager(this, localStore)

        // 恢复已保存的手动代理配置
        Http.updateProxy(localStore.proxyConfig.value)

        // 恢复已保存的无码站发现域名缓存
        repository.wumaDiscovery.setCachedDomain(localStore.wumaDomain.value)

        // 恢复已保存的线路偏好
        localStore.siteLines.value.forEach { (site, index) ->
            repository.setSiteLine(site, index)
        }

        // 恢复已保存的 Cloudflare Cookie（如 getav.net）
        listOf("getav.net", "supjav.blog", "tube.perverzija.com").forEach { host ->
            localStore.getCookieHeader(host)?.let { header ->
                if (header.isNotBlank()) {
                    Http.cookieJar.injectCookieHeader(host, header)
                }
            }
        }
    }

    /** 保存并立即热应用代理配置（爬虫、封面图与 ExoPlayer 全链路实时生效） */
    fun applyProxyConfig(config: ProxyConfig) {
        localStore.saveProxyConfig(config)
        Http.updateProxy(config)
    }

    private fun currentImageClient(): OkHttpClient {
        val ver = Http.clientVersion
        val existing = cachedImageClient
        if (existing != null && cachedImageClientVersion == ver) return existing
        return synchronized(this) {
            val latestVer = Http.clientVersion
            val again = cachedImageClient
            if (again != null && cachedImageClientVersion == latestVer) {
                again
            } else {
                Http.client.newBuilder()
                    .addInterceptor(Interceptor { chain ->
                        val original = chain.request()
                        val rawUrl = original.url.toString()
                        val targetUrl = Sites.unwrapProxyImage(rawUrl) ?: rawUrl
                        val ref = imageRefererFor(targetUrl)

                        val reqBuilder = original.newBuilder()
                            .url(targetUrl)
                            .header("User-Agent", Http.userAgent.ifBlank { Sites.APPLE_UA })
                            .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                            .header("Sec-Fetch-Dest", "image")
                            .header("Sec-Fetch-Mode", "no-cors")
                            .header("Sec-Fetch-Site", "cross-site")
                        if (ref.isNotBlank()) {
                            reqBuilder.header("Referer", ref)
                        }
                        chain.proceed(reqBuilder.build())
                    })
                    .build()
                    .also {
                        cachedImageClient = it
                        cachedImageClientVersion = latestVer
                    }
            }
        }
    }

    override fun newImageLoader(): ImageLoader {
        // 动态 Call.Factory：代理变更后无需重启 App 即可让新图片请求立刻走新代理
        val dynamicCallFactory = Call.Factory { request ->
            currentImageClient().newCall(request)
        }
        return ImageLoader.Builder(this)
            .callFactory(dynamicCallFactory)
            .crossfade(true)
            .respectCacheHeaders(false)
            .build()
    }

    private fun imageRefererFor(url: String): String = when {
        url.contains("cdnjhd", ignoreCase = true) || url.contains("javhd", ignoreCase = true) ->
            Sites.JAVHD + "/"
        url.contains("perverzija", ignoreCase = true) ->
            Sites.PERVERZIJA + "/"
        url.contains("getav", ignoreCase = true) || url.contains("worldstatic", ignoreCase = true) ->
            Sites.GETAV + "/"
        url.contains("upload18", ignoreCase = true) || url.contains("supjav", ignoreCase = true) ->
            Sites.SUPJAV + "/"
        else -> ""
    }

    fun cacheCardPreview(card: VideoCard) {
        cardPreviewCache["${card.site}|${card.url}"] = card
    }

    fun getCardPreview(site: String, url: String): VideoCard? =
        cardPreviewCache["$site|$url"]

    companion object {
        lateinit var instance: InsavApp
            private set

        val repo: InsavRepository get() = instance.repository
        val store: LocalStore get() = instance.localStore
        val downloader: VideoDownloadManager get() = instance.downloadManager
    }
}
