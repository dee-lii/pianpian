package com.insav.app.sync

import android.util.Base64
import com.insav.app.data.LocalStore
import com.insav.app.data.RemoteServerConfig
import com.insav.app.data.SavedVideo
import com.insav.app.data.WatchProgress
import com.insav.data.model.JavCode
import com.insav.data.model.PlayStream
import com.insav.data.model.VideoCard
import com.insav.data.model.VideoDetail
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * 与自建 INSAV Web 服务端（如 http://192.168.1.100:3880）联动的客户端：
 * - 采用 Proxy.NO_PROXY 直连局域网/公网自建服务端，不受科学代理分流干扰
 * - 支持一键双向合并同步「收藏夹 + 观看历史 + 秒级播放进度」
 * - 支持将当前解析好的高清视频流一键推送给服务端（NAS / Docker）后台高速下载并生成 NFO + 海报
 */
object WebSyncClient {

    private val directClient: OkHttpClient = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    @Serializable
    private data class AuthStatusResp(
        val hasPin: Boolean = false,
        val unlocked: Boolean = false,
    )

    @Serializable
    private data class BackupPayload(
        val version: Int = 1,
        val favorites: List<SavedVideo> = emptyList(),
        val history: List<SavedVideo> = emptyList(),
        val progress: Map<String, WatchProgress> = emptyMap(),
        val searchHistory: List<String> = emptyList(),
        val wumaDomain: String? = null,
    )

    @Serializable
    private data class ImportResp(
        val ok: Boolean = false,
        val favoritesCount: Int = 0,
        val historyCount: Int = 0,
        val backup: BackupPayload? = null,
        val error: String? = null,
    )

    @Serializable
    private data class RemoteVideoCard(
        val site: String,
        val id: String,
        val title: String,
        val url: String,
        val cover: String? = null,
        val duration: String? = null,
        val isPremium: Boolean = false,
        val code: String? = null,
    )

    @Serializable
    private data class RemoteMetaSnapshot(
        val actresses: List<String> = emptyList(),
        val tags: List<String> = emptyList(),
        val studio: String? = null,
        val releaseDate: String? = null,
        val description: String? = null,
    )

    @Serializable
    private data class PushDownloadReq(
        val card: RemoteVideoCard,
        val stream: PlayStream,
        val meta: RemoteMetaSnapshot,
    )

    @Serializable
    private data class PushDownloadResp(
        val error: String? = null,
    )

    private fun buildRequest(config: RemoteServerConfig, path: String): Request.Builder {
        val base = config.normalizedUrl
        if (base.isEmpty()) throw IllegalArgumentException("请先填写 Web 服务端地址")
        val b = Request.Builder().url("$base$path")
        if (config.pinCode.trim().isNotEmpty()) {
            b.header("x-insav-pin", config.pinCode.trim())
        }
        return b
    }

    /** 将 Web 端返回的 `/proxy/img?u=...` 还原为原始封面直连 URL，供 Android Coil 加载 */
    private fun unwrapWebProxyCover(cover: String?): String? {
        if (cover.isNullOrBlank()) return null
        if (!cover.startsWith("/proxy/img")) return cover
        val uParam = cover.substringAfter("?", "")
            .split("&")
            .firstOrNull { it.startsWith("u=") }
            ?.removePrefix("u=")
            ?: return null
        return runCatching {
            String(Base64.decode(uParam, Base64.URL_SAFE or Base64.NO_WRAP), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun normalizeSavedList(list: List<SavedVideo>): List<SavedVideo> =
        list.map { item ->
            item.copy(card = item.card.copy(cover = unwrapWebProxyCover(item.card.cover)))
        }

    /** 测试与自建 Web 服务端的连通性及 PIN 鉴权 */
    fun testConnection(config: RemoteServerConfig): Result<String> = runCatching {
        val start = System.currentTimeMillis()
        val req = buildRequest(config, "/api/auth/status").get().build()
        directClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw Exception("服务端返回 HTTP ${resp.code}")
            }
            val parsed = json.decodeFromString<AuthStatusResp>(body)
            val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            if (parsed.hasPin && !parsed.unlocked) {
                throw Exception("该服务端开启了 PIN 隐私锁，请填写正确的 PIN 密码")
            }
            "连接成功 (${elapsed}ms)" + if (parsed.hasPin) " · PIN 验证通过" else ""
        }
    }

    /** 双向无损合并同步：收藏夹 + 观看历史 + 秒级播放进度 */
    fun syncBidirectional(config: RemoteServerConfig, store: LocalStore): Result<String> = runCatching {
        val payload = BackupPayload(
            favorites = store.favorites.value,
            history = store.history.value,
            progress = store.watchProgress.value,
            searchHistory = store.searchHistory.value,
            wumaDomain = store.wumaDomain.value,
        )
        val reqBody = json.encodeToString(payload).toRequestBody(JSON_MEDIA)
        val req = buildRequest(config, "/api/backup/import").post(reqBody).build()

        directClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (resp.code == 401 || resp.code == 403) {
                throw Exception("PIN 密码错误或未授权 (HTTP ${resp.code})")
            }
            if (!resp.isSuccessful) {
                throw Exception("同步失败 (HTTP ${resp.code})")
            }
            val parsed = json.decodeFromString<ImportResp>(raw)
            val merged = parsed.backup ?: throw Exception(parsed.error ?: "服务端未返回合并数据")

            store.mergeRemoteSyncData(
                remoteFavorites = normalizeSavedList(merged.favorites),
                remoteHistory = normalizeSavedList(merged.history),
                remoteProgress = merged.progress,
            )
            "双向同步完成 · 共 ${parsed.favoritesCount} 条收藏、${parsed.historyCount} 条历史"
        }
    }

    /** 将影片流与完整详情元数据推送到自建 Web 服务端（NAS / Docker）后台下载 */
    fun pushDownloadToServer(
        config: RemoteServerConfig,
        detail: VideoDetail,
        stream: PlayStream,
    ): Result<String> = runCatching {
        val card: VideoCard = detail.card
        val code = JavCode.parse(card.id)?.full
            ?: JavCode.parse(card.title)?.full
            ?: JavCode.parse(card.url)?.full

        val reqPayload = PushDownloadReq(
            card = RemoteVideoCard(
                site = card.site,
                id = card.id,
                title = card.title,
                url = card.url,
                cover = card.cover,
                duration = card.duration,
                isPremium = card.isPremium,
                code = code,
            ),
            stream = stream,
            meta = RemoteMetaSnapshot(
                actresses = detail.actresses,
                tags = detail.tags,
                studio = detail.studio,
                releaseDate = detail.releaseDate,
                description = detail.description,
            ),
        )
        val reqBody = json.encodeToString(reqPayload).toRequestBody(JSON_MEDIA)
        val req = buildRequest(config, "/api/downloads").post(reqBody).build()

        directClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (resp.code == 401 || resp.code == 403) {
                throw Exception("服务端 PIN 验证失败，请检查设置")
            }
            if (!resp.isSuccessful) {
                val errMsg = runCatching { json.decodeFromString<PushDownloadResp>(raw).error }.getOrNull()
                throw Exception(errMsg ?: "推送失败 (HTTP ${resp.code})")
            }
            "已推送至服务端后台下载 (${code ?: card.id})"
        }
    }
}
