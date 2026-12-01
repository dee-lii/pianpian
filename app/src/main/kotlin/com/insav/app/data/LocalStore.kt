package com.insav.app.data

import android.content.Context
import com.insav.app.download.DownloadSettings
import com.insav.app.download.DownloadTask
import com.insav.app.player.PlayerPreferences
import com.insav.data.model.VideoCard
import com.insav.data.net.ProxyConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 本地持久化条目：用于收藏与观看历史
 */
@Serializable
data class SavedVideo(
    val card: VideoCard,
    val timestamp: Long = System.currentTimeMillis(),
)

/**
 * 秒级观看进度记录（用于海报进度条与自动断点续播，单位秒与 Web 端对齐）
 */
@Serializable
data class WatchProgress(
    val position: Int,
    val duration: Int,
    val updatedAt: Long = System.currentTimeMillis(),
)

/**
 * 连接自建 INSAV Web 服务端配置（用于双向同步收藏/历史/进度及远程推送 NAS 下载）
 */
@Serializable
data class RemoteServerConfig(
    val enabled: Boolean = false,
    val url: String = "",
    val pinCode: String = "",
) {
    val normalizedUrl: String
        get() {
            val t = url.trim().trimEnd('/')
            if (t.isEmpty()) return ""
            return if (t.startsWith("http://") || t.startsWith("https://")) t else "http://$t"
        }

    val isActive: Boolean
        get() = enabled && normalizedUrl.isNotEmpty()
}

/**
 * 轻量本地存储（SharedPreferences + kotlinx.serialization + StateFlow）。
 * 负责收藏、观看历史、搜索历史、站点线路选择和过盾 Cookie 持久化。
 */
class LocalStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    private val _favorites = MutableStateFlow<List<SavedVideo>>(loadList(KEY_FAVORITES))
    val favorites: StateFlow<List<SavedVideo>> = _favorites.asStateFlow()

    private val _history = MutableStateFlow<List<SavedVideo>>(loadList(KEY_HISTORY))
    val history: StateFlow<List<SavedVideo>> = _history.asStateFlow()

    private val _searchHistory = MutableStateFlow<List<String>>(loadStringList(KEY_SEARCH_HISTORY))
    val searchHistory: StateFlow<List<String>> = _searchHistory.asStateFlow()

    private val _siteLines = MutableStateFlow<Map<String, Int>>(loadSiteLines())
    val siteLines: StateFlow<Map<String, Int>> = _siteLines.asStateFlow()

    private val _proxyConfig = MutableStateFlow<ProxyConfig>(loadProxyConfig())
    val proxyConfig: StateFlow<ProxyConfig> = _proxyConfig.asStateFlow()

    private val _playerPreferences = MutableStateFlow<PlayerPreferences>(loadPlayerPreferences())
    val playerPreferences: StateFlow<PlayerPreferences> = _playerPreferences.asStateFlow()

    private val _downloadSettings = MutableStateFlow<DownloadSettings>(loadDownloadSettings())
    val downloadSettings: StateFlow<DownloadSettings> = _downloadSettings.asStateFlow()

    private val _downloads = MutableStateFlow<List<DownloadTask>>(loadDownloads())
    val downloads: StateFlow<List<DownloadTask>> = _downloads.asStateFlow()

    private val _watchProgress = MutableStateFlow<Map<String, WatchProgress>>(loadWatchProgress())
    val watchProgress: StateFlow<Map<String, WatchProgress>> = _watchProgress.asStateFlow()

    private val _remoteServerConfig = MutableStateFlow<RemoteServerConfig>(loadRemoteServerConfig())
    val remoteServerConfig: StateFlow<RemoteServerConfig> = _remoteServerConfig.asStateFlow()

    private val _wumaDomain = MutableStateFlow<String?>(prefs.getString(KEY_WUMA_DOMAIN, null))
    val wumaDomain: StateFlow<String?> = _wumaDomain.asStateFlow()

    // ---------- 收藏 ----------

    fun isFavorite(site: String, id: String): Boolean =
        _favorites.value.any { it.card.site == site && it.card.id == id }

    fun toggleFavorite(card: VideoCard): Boolean {
        val current = _favorites.value
        val exists = current.any { it.card.site == card.site && it.card.id == card.id }
        val updated = if (exists) {
            current.filterNot { it.card.site == card.site && it.card.id == card.id }
        } else {
            listOf(SavedVideo(card = card, timestamp = System.currentTimeMillis())) + current
        }
        _favorites.value = updated
        saveList(KEY_FAVORITES, updated)
        return !exists
    }

    fun removeFavorite(site: String, id: String) {
        val updated = _favorites.value.filterNot { it.card.site == site && it.card.id == id }
        _favorites.value = updated
        saveList(KEY_FAVORITES, updated)
    }

    fun clearFavorites() {
        _favorites.value = emptyList()
        prefs.edit().remove(KEY_FAVORITES).apply()
    }

    // ---------- 观看历史 ----------

    fun recordHistory(card: VideoCard) {
        val filtered = _history.value.filterNot { it.card.site == card.site && it.card.id == card.id }
        val updated = (listOf(SavedVideo(card = card, timestamp = System.currentTimeMillis())) + filtered)
            .take(MAX_HISTORY)
        _history.value = updated
        saveList(KEY_HISTORY, updated)
    }

    fun removeHistory(site: String, id: String) {
        val updated = _history.value.filterNot { it.card.site == site && it.card.id == id }
        _history.value = updated
        saveList(KEY_HISTORY, updated)
        val prog = _watchProgress.value.toMutableMap().apply { remove("$site:$id") }
        _watchProgress.value = prog
        prefs.edit().putString(KEY_WATCH_PROGRESS, json.encodeToString(prog)).apply()
    }

    fun clearHistory() {
        _history.value = emptyList()
        _watchProgress.value = emptyMap()
        prefs.edit().remove(KEY_HISTORY).remove(KEY_WATCH_PROGRESS).apply()
    }

    // ---------- 秒级播放进度记忆（断点续播） ----------

    fun updateWatchProgress(site: String, id: String, positionSec: Int, durationSec: Int) {
        if (site.isBlank() || id.isBlank() || positionSec <= 2) return
        val key = "$site:$id"
        val updated = _watchProgress.value.toMutableMap()
        updated[key] = WatchProgress(
            position = positionSec,
            duration = durationSec.coerceAtLeast(0),
            updatedAt = System.currentTimeMillis(),
        )
        _watchProgress.value = updated
        prefs.edit().putString(KEY_WATCH_PROGRESS, json.encodeToString(updated)).apply()
    }

    fun getWatchProgress(site: String, id: String): WatchProgress? =
        _watchProgress.value["$site:$id"]

    // ---------- 搜索历史 ----------

    fun addSearchQuery(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        val updated = (listOf(q) + _searchHistory.value.filterNot { it.equals(q, ignoreCase = true) })
            .take(MAX_SEARCH_HISTORY)
        _searchHistory.value = updated
        saveStringList(KEY_SEARCH_HISTORY, updated)
    }

    fun removeSearchQuery(query: String) {
        val updated = _searchHistory.value.filterNot { it == query }
        _searchHistory.value = updated
        saveStringList(KEY_SEARCH_HISTORY, updated)
    }

    fun clearSearchHistory() {
        _searchHistory.value = emptyList()
        prefs.edit().remove(KEY_SEARCH_HISTORY).apply()
    }

    // ---------- 站点线路偏好 ----------

    fun setSiteLine(site: String, lineIndex: Int) {
        val updated = _siteLines.value.toMutableMap().apply {
            this[site] = lineIndex.coerceAtLeast(0)
        }
        _siteLines.value = updated
        prefs.edit().putString(KEY_SITE_LINES, json.encodeToString(updated)).apply()
    }

    // ---------- 手动网络代理 ----------

    fun saveProxyConfig(config: ProxyConfig) {
        _proxyConfig.value = config
        prefs.edit().putString(KEY_PROXY_CONFIG, json.encodeToString(config)).apply()
    }

    // ---------- 播放方式与长按倍速偏好 ----------

    fun savePlayerPreferences(preferences: PlayerPreferences) {
        _playerPreferences.value = preferences
        prefs.edit().putString(KEY_PLAYER_PREFS, json.encodeToString(preferences)).apply()
    }

    // ---------- 多线程下载设置与任务持久化 ----------

    fun saveDownloadSettings(settings: DownloadSettings) {
        val normalized = settings.copy(
            threadCount = settings.threadCount.coerceIn(2, 32),
            maxConcurrentTasks = settings.maxConcurrentTasks.coerceIn(1, 8),
        )
        _downloadSettings.value = normalized
        prefs.edit().putString(KEY_DOWNLOAD_SETTINGS, json.encodeToString(normalized)).apply()
    }

    @Synchronized
    fun saveDownloads(tasks: List<DownloadTask>) {
        _downloads.value = tasks
        prefs.edit().putString(KEY_DOWNLOADS, json.encodeToString(tasks)).apply()
    }

    // ---------- 连接自建 Web 端配置与双向合并同步 ----------

    fun saveRemoteServerConfig(config: RemoteServerConfig) {
        _remoteServerConfig.value = config
        prefs.edit().putString(KEY_REMOTE_SERVER, json.encodeToString(config)).apply()
    }

    @Synchronized
    fun mergeRemoteSyncData(
        remoteFavorites: List<SavedVideo>,
        remoteHistory: List<SavedVideo>,
        remoteProgress: Map<String, WatchProgress>,
    ) {
        fun mergeSaved(a: List<SavedVideo>, b: List<SavedVideo>, max: Int): List<SavedVideo> {
            val map = LinkedHashMap<String, SavedVideo>()
            for (item in (a + b)) {
                val key = "${item.card.site}:${item.card.id}"
                val prev = map[key]
                if (prev == null || item.timestamp > prev.timestamp) {
                    map[key] = item
                }
            }
            return map.values.sortedByDescending { it.timestamp }.take(max)
        }

        val mergedFav = mergeSaved(remoteFavorites, _favorites.value, 500)
        val mergedHist = mergeSaved(remoteHistory, _history.value, MAX_HISTORY)
        val mergedProg = _watchProgress.value.toMutableMap()
        for ((k, v) in remoteProgress) {
            val cur = mergedProg[k]
            if (cur == null || v.updatedAt >= cur.updatedAt) {
                mergedProg[k] = v
            }
        }

        _favorites.value = mergedFav
        _history.value = mergedHist
        _watchProgress.value = mergedProg

        prefs.edit()
            .putString(KEY_FAVORITES, json.encodeToString(mergedFav))
            .putString(KEY_HISTORY, json.encodeToString(mergedHist))
            .putString(KEY_WATCH_PROGRESS, json.encodeToString(mergedProg))
            .apply()
    }

    // ---------- 无码站发现域名缓存 ----------

    fun saveWumaDomain(domain: String?) {
        _wumaDomain.value = domain
        if (domain.isNullOrBlank()) {
            prefs.edit().remove(KEY_WUMA_DOMAIN).apply()
        } else {
            prefs.edit().putString(KEY_WUMA_DOMAIN, domain).apply()
        }
    }

    // ---------- Cloudflare Cookie 持久化 ----------

    fun saveCookieHeader(host: String, cookieHeader: String) {
        prefs.edit().putString(KEY_COOKIE_PREFIX + host, cookieHeader).apply()
    }

    fun getCookieHeader(host: String): String? =
        prefs.getString(KEY_COOKIE_PREFIX + host, null)

    fun clearSavedCookies() {
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith(KEY_COOKIE_PREFIX) }.forEach { editor.remove(it) }
        editor.apply()
    }

    // ---------- 内部读写 ----------

    private fun loadList(key: String): List<SavedVideo> {
        val raw = prefs.getString(key, null) ?: return emptyList()
        return try {
            json.decodeFromString<List<SavedVideo>>(raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveList(key: String, list: List<SavedVideo>) {
        prefs.edit().putString(key, json.encodeToString(list)).apply()
    }

    private fun loadStringList(key: String): List<String> {
        val raw = prefs.getString(key, null) ?: return emptyList()
        return try {
            json.decodeFromString<List<String>>(raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveStringList(key: String, list: List<String>) {
        prefs.edit().putString(key, json.encodeToString(list)).apply()
    }

    private fun loadSiteLines(): Map<String, Int> {
        val raw = prefs.getString(KEY_SITE_LINES, null) ?: return emptyMap()
        return try {
            json.decodeFromString<Map<String, Int>>(raw)
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun loadProxyConfig(): ProxyConfig {
        val raw = prefs.getString(KEY_PROXY_CONFIG, null) ?: return ProxyConfig()
        return try {
            json.decodeFromString<ProxyConfig>(raw)
        } catch (_: Exception) {
            ProxyConfig()
        }
    }

    private fun loadPlayerPreferences(): PlayerPreferences {
        val raw = prefs.getString(KEY_PLAYER_PREFS, null) ?: return PlayerPreferences()
        return try {
            json.decodeFromString<PlayerPreferences>(raw)
        } catch (_: Exception) {
            PlayerPreferences()
        }
    }

    private fun loadDownloadSettings(): DownloadSettings {
        val raw = prefs.getString(KEY_DOWNLOAD_SETTINGS, null) ?: return DownloadSettings()
        return try {
            json.decodeFromString<DownloadSettings>(raw)
        } catch (_: Exception) {
            DownloadSettings()
        }
    }

    private fun loadDownloads(): List<DownloadTask> {
        val raw = prefs.getString(KEY_DOWNLOADS, null) ?: return emptyList()
        return try {
            json.decodeFromString<List<DownloadTask>>(raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun loadWatchProgress(): Map<String, WatchProgress> {
        val raw = prefs.getString(KEY_WATCH_PROGRESS, null) ?: return emptyMap()
        return try {
            json.decodeFromString<Map<String, WatchProgress>>(raw)
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun loadRemoteServerConfig(): RemoteServerConfig {
        val raw = prefs.getString(KEY_REMOTE_SERVER, null) ?: return RemoteServerConfig()
        return try {
            json.decodeFromString<RemoteServerConfig>(raw)
        } catch (_: Exception) {
            RemoteServerConfig()
        }
    }

    companion object {
        private const val PREFS_NAME = "insav_local_store"
        private const val KEY_FAVORITES = "favorites_v1"
        private const val KEY_HISTORY = "history_v1"
        private const val KEY_SEARCH_HISTORY = "search_history_v1"
        private const val KEY_SITE_LINES = "site_lines_v1"
        private const val KEY_PROXY_CONFIG = "proxy_config_v1"
        private const val KEY_PLAYER_PREFS = "player_prefs_v1"
        private const val KEY_DOWNLOAD_SETTINGS = "download_settings_v1"
        private const val KEY_DOWNLOADS = "downloads_v1"
        private const val KEY_WATCH_PROGRESS = "watch_progress_v1"
        private const val KEY_REMOTE_SERVER = "remote_server_v1"
        private const val KEY_WUMA_DOMAIN = "wuma_domain_v1"
        private const val KEY_COOKIE_PREFIX = "cf_cookie_"
        private const val MAX_HISTORY = 100
        private const val MAX_SEARCH_HISTORY = 16
    }
}
