package com.insav.app.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.insav.app.InsavApp
import com.insav.app.download.DownloadTask
import com.insav.app.sync.WebSyncClient
import com.insav.data.StreamProbeResult
import com.insav.data.model.PlayResult
import com.insav.data.model.PlayStream
import com.insav.data.model.VideoCard
import com.insav.data.model.VideoDetail
import com.insav.data.net.isCloudflareError
import com.insav.data.parsers.WebViewIntercept
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class DetailUiState(
    val site: String = "",
    val url: String = "",
    val previewCard: VideoCard? = null,
    val detail: VideoDetail? = null,
    val isLoading: Boolean = true,
    val error: String? = null,
    val isCloudflare: Boolean = false,
    val isFavorite: Boolean = false,
    val isResolving: Boolean = false,
    val resolveError: String? = null,
    val playResult: PlayResult? = null,
    val isProbing: Boolean = false,
    val probeResults: Map<String, StreamProbeResult> = emptyMap(),
)

class DetailViewModel : ViewModel() {

    private val repo = InsavApp.repo
    private val store = InsavApp.store

    private val _uiState = MutableStateFlow(DetailUiState())
    val uiState: StateFlow<DetailUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null
    private var resolveJob: Job? = null
    private var probeJob: Job? = null

    fun load(site: String, url: String, force: Boolean = false) {
        val cur = _uiState.value
        if (!force && cur.site == site && cur.url == url && cur.detail != null) {
            return
        }

        val preview = InsavApp.instance.getCardPreview(site, url)
        val fav = preview?.let { store.isFavorite(it.site, it.id) } ?: false

        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    site = site,
                    url = url,
                    previewCard = preview ?: it.previewCard,
                    isLoading = true,
                    error = null,
                    isCloudflare = false,
                    isFavorite = fav,
                    resolveError = null,
                )
            }

            try {
                val raw = repo.detail(site, url)
                // 补齐列表卡片中可能存在的封面/时长字段
                val mergedCard = raw.card.copy(
                    cover = raw.card.cover ?: preview?.cover,
                    duration = raw.card.duration ?: preview?.duration,
                    isPremium = raw.card.isPremium || (preview?.isPremium == true),
                )
                val mergedDetail = raw.copy(card = mergedCard)
                val isFav = store.isFavorite(mergedCard.site, mergedCard.id)
                _uiState.update {
                    it.copy(
                        detail = mergedDetail,
                        previewCard = mergedCard,
                        isLoading = false,
                        error = null,
                        isCloudflare = false,
                        isFavorite = isFav,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        error = e.message ?: "详情加载失败",
                        isCloudflare = isCloudflareError(e),
                    )
                }
            }
        }
    }

    fun toggleFavorite(): Boolean {
        val card = _uiState.value.detail?.card ?: _uiState.value.previewCard ?: return false
        val nowFavorite = store.toggleFavorite(card)
        _uiState.update { it.copy(isFavorite = nowFavorite) }
        return nowFavorite
    }

    /**
     * 解析并触发播放：若已有缓存结果直接返回，否则向站点解析最新播放流。
     */
    fun resolveAndPlay(
        forceRefresh: Boolean = false,
        onReady: (PlayResult, String) -> Unit,
    ) {
        val state = _uiState.value
        val detail = state.detail ?: return
        if (state.isResolving) return

        // 记录观看历史
        store.recordHistory(detail.card)

        if (!forceRefresh && state.playResult != null) {
            onReady(state.playResult, detail.card.title)
            return
        }

        resolveJob?.cancel()
        resolveJob = viewModelScope.launch {
            _uiState.update { it.copy(isResolving = true, resolveError = null) }
            try {
                val result = repo.resolvePlay(state.site, detail)
                _uiState.update {
                    it.copy(
                        isResolving = false,
                        playResult = result,
                        resolveError = null,
                        probeResults = emptyMap(),
                    )
                }
                onReady(result, detail.card.title)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isResolving = false,
                        resolveError = e.message ?: "播放地址解析失败",
                    )
                }
            }
        }
    }

    /** 仅解析线路列表但不立刻跳转（用于查看/测速多清晰度） */
    fun resolveStreamsOnly() {
        val state = _uiState.value
        val detail = state.detail ?: return
        if (state.isResolving) return

        resolveJob?.cancel()
        resolveJob = viewModelScope.launch {
            _uiState.update { it.copy(isResolving = true, resolveError = null) }
            try {
                val result = repo.resolvePlay(state.site, detail)
                _uiState.update {
                    it.copy(
                        isResolving = false,
                        playResult = result,
                        resolveError = null,
                    )
                }
                probeCurrentStreams()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isResolving = false,
                        resolveError = e.message ?: "解析线路失败",
                    )
                }
            }
        }
    }

    /** 并发测速已解析的所有流 */
    fun probeCurrentStreams() {
        val streams = _uiState.value.playResult?.streams ?: return
        if (streams.isEmpty() || _uiState.value.isProbing) return

        probeJob?.cancel()
        probeJob = viewModelScope.launch {
            _uiState.update { it.copy(isProbing = true) }
            try {
                val results = repo.probeStreamsDetailed(streams)
                _uiState.update {
                    it.copy(
                        isProbing = false,
                        probeResults = results.associateBy { r -> r.stream.url },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(isProbing = false) }
            }
        }
    }

    fun recordPlayHistory() {
        val card = _uiState.value.detail?.card ?: _uiState.value.previewCard ?: return
        store.recordHistory(card)
    }

    /** 解析（如尚未解析）并将指定或最佳直连线路加入多线程离线下载 */
    fun resolveAndDownload(
        preferredStream: PlayStream? = null,
        onStarted: (DownloadTask) -> Unit,
        onError: (String) -> Unit,
    ) {
        val state = _uiState.value
        val detail = state.detail ?: return

        if (preferredStream != null) {
            runCatching { InsavApp.downloader.enqueue(detail.card, preferredStream) }
                .onSuccess(onStarted)
                .onFailure { onError(it.message ?: "无法创建下载任务") }
            return
        }

        val existingStreams = state.playResult?.streams
        if (!existingStreams.isNullOrEmpty()) {
            val downloadable = existingStreams.firstOrNull { !WebViewIntercept.isInterceptStream(it) }
            if (downloadable == null) {
                onError("该片源当前仅支持嗅探播放，请先点击播放嗅探真实地址")
                return
            }
            runCatching { InsavApp.downloader.enqueue(detail.card, downloadable) }
                .onSuccess(onStarted)
                .onFailure { onError(it.message ?: "无法创建下载任务") }
            return
        }

        if (state.isResolving) return
        resolveJob?.cancel()
        resolveJob = viewModelScope.launch {
            _uiState.update { it.copy(isResolving = true, resolveError = null) }
            try {
                val result = repo.resolvePlay(state.site, detail)
                _uiState.update {
                    it.copy(
                        isResolving = false,
                        playResult = result,
                        resolveError = null,
                    )
                }
                val downloadable = result.streams.firstOrNull { !WebViewIntercept.isInterceptStream(it) }
                if (downloadable == null) {
                    onError("该片源当前仅支持嗅探播放，暂无法直接下载")
                    return@launch
                }
                val task = InsavApp.downloader.enqueue(detail.card, downloadable)
                onStarted(task)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = e.message ?: "解析下载线路失败"
                _uiState.update { it.copy(isResolving = false, resolveError = msg) }
                onError(msg)
            }
        }
    }

    /** 将影片流一键推送给自建 Web 服务端（如家里 NAS / Docker）后台下载 */
    fun resolveAndPushToRemoteServer(
        onPushed: (String) -> Unit,
        onError: (String) -> Unit,
    ) {
        val cfg = store.remoteServerConfig.value
        if (!cfg.isActive) {
            onError("请先在设置中启用并填写自建 Web 服务端地址")
            return
        }
        val state = _uiState.value
        val detail = state.detail ?: return

        viewModelScope.launch {
            try {
                val streams = state.playResult?.streams ?: run {
                    _uiState.update { it.copy(isResolving = true, resolveError = null) }
                    val pr = repo.resolvePlay(state.site, detail)
                    _uiState.update { it.copy(isResolving = false, playResult = pr) }
                    pr.streams
                }
                val target = streams.firstOrNull { !WebViewIntercept.isInterceptStream(it) }
                if (target == null) {
                    onError("该线路需要浏览器嗅探，暂无法远程推送下载")
                    return@launch
                }
                val res = withContext(Dispatchers.IO) {
                    WebSyncClient.pushDownloadToServer(cfg, detail, target)
                }
                res.onSuccess(onPushed).onFailure { onError(it.message ?: "推送失败") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(isResolving = false) }
                onError(e.message ?: "推送失败")
            }
        }
    }

    fun cloudflareChallengeUrl(): String {
        val state = _uiState.value
        return state.url.ifBlank { repo.siteHomeUrl(state.site) }
    }
}
