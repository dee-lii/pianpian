package com.insav.app.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.insav.app.InsavApp
import com.insav.data.config.RemoteConfig
import com.insav.data.model.VideoCard
import com.insav.data.model.VideoPage
import com.insav.data.net.isCloudflareError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 首页支持的 Tab 列表（四单站 + 全站聚合）
 */
val HOME_SITES = listOf("supjav", "perverzija", "javhd", "getav", "all")

data class HomeUiState(
    val selectedSite: String = "supjav",
    val searchInput: String = "",
    val activeQuery: String = "",
    val cards: List<VideoCard> = emptyList(),
    val page: Int = 1,
    val canLoadMore: Boolean = true,
    val isInitialLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val isLoadingMore: Boolean = false,
    val error: String? = null,
    val isCloudflare: Boolean = false,
    val loadMoreError: String? = null,
    val aggregateCounts: Map<String, Int> = emptyMap(),
    val remoteConfig: RemoteConfig? = null,
    val noticeDismissed: Boolean = false,
)

private data class SiteCacheEntry(
    val cards: List<VideoCard>,
    val page: Int,
    val canLoadMore: Boolean,
    val activeQuery: String,
    val aggregateCounts: Map<String, Int> = emptyMap(),
)

class HomeViewModel : ViewModel() {

    private val repo = InsavApp.repo
    private val store = InsavApp.store

    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    val searchHistory: StateFlow<List<String>> = store.searchHistory
    val siteLines: StateFlow<Map<String, Int>> = store.siteLines

    private val siteCache = mutableMapOf<String, SiteCacheEntry>()
    private var refreshJob: Job? = null
    private var loadMoreJob: Job? = null

    init {
        loadRemoteConfig()
        loadSite(site = "supjav", query = "", forceRefresh = true, pullToRefresh = false)
    }

    fun loadRemoteConfig(force: Boolean = false) {
        viewModelScope.launch {
            try {
                val cfg = repo.loadConfig(force)
                _uiState.update { it.copy(remoteConfig = cfg) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 远程配置拉取失败静默降级
            }
        }
    }

    fun dismissNotice() {
        _uiState.update { it.copy(noticeDismissed = true) }
    }

    fun onSearchInputChange(value: String) {
        _uiState.update { it.copy(searchInput = value) }
    }

    fun submitSearch(overrideQuery: String? = null) {
        val raw = (overrideQuery ?: _uiState.value.searchInput).trim()
        if (raw.isNotEmpty()) {
            store.addSearchQuery(raw)
        }
        val currentSite = _uiState.value.selectedSite
        _uiState.update { it.copy(searchInput = raw, activeQuery = raw) }
        loadSite(site = currentSite, query = raw, forceRefresh = true, pullToRefresh = false)
    }

    fun clearSearch() {
        val currentSite = _uiState.value.selectedSite
        _uiState.update { it.copy(searchInput = "", activeQuery = "") }
        if (currentSite == "all") {
            _uiState.update {
                it.copy(
                    cards = emptyList(),
                    aggregateCounts = emptyMap(),
                    error = null,
                    isCloudflare = false,
                    canLoadMore = false,
                )
            }
        } else {
            loadSite(site = currentSite, query = "", forceRefresh = false, pullToRefresh = false)
        }
    }

    /** 从详情页点击演员/标签跳转搜索 */
    fun searchFromDetail(keyword: String, preferredSite: String? = null) {
        val q = keyword.trim()
        if (q.isEmpty()) return
        store.addSearchQuery(q)
        val targetSite = preferredSite?.takeIf { it in HOME_SITES } ?: _uiState.value.selectedSite
        _uiState.update {
            it.copy(
                selectedSite = targetSite,
                searchInput = q,
                activeQuery = q,
            )
        }
        loadSite(site = targetSite, query = q, forceRefresh = true, pullToRefresh = false)
    }

    fun switchSite(targetSite: String) {
        val cur = _uiState.value
        if (targetSite == cur.selectedSite) return

        // 取消正在进行的旧站点请求，杜绝竞态覆盖
        refreshJob?.cancel()
        loadMoreJob?.cancel()

        val query = cur.activeQuery
        val cacheKey = cacheKey(targetSite, query)
        val cached = siteCache[cacheKey]

        if (cached != null) {
            _uiState.update {
                it.copy(
                    selectedSite = targetSite,
                    cards = cached.cards,
                    page = cached.page,
                    canLoadMore = cached.canLoadMore,
                    aggregateCounts = cached.aggregateCounts,
                    isInitialLoading = false,
                    isRefreshing = false,
                    isLoadingMore = false,
                    error = null,
                    isCloudflare = false,
                    loadMoreError = null,
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                selectedSite = targetSite,
                cards = emptyList(),
                page = 1,
                canLoadMore = targetSite != "all",
                aggregateCounts = emptyMap(),
                error = null,
                isCloudflare = false,
                loadMoreError = null,
                isLoadingMore = false,
                isRefreshing = false,
            )
        }

        if (targetSite == "all" && query.isBlank()) {
            return
        }

        loadSite(site = targetSite, query = query, forceRefresh = true, pullToRefresh = false)
    }

    fun refresh(pullToRefresh: Boolean = false) {
        val cur = _uiState.value
        loadSite(
            site = cur.selectedSite,
            query = cur.activeQuery,
            forceRefresh = true,
            pullToRefresh = pullToRefresh,
        )
    }

    private fun loadSite(
        site: String,
        query: String,
        forceRefresh: Boolean,
        pullToRefresh: Boolean,
    ) {
        val key = cacheKey(site, query)
        if (!forceRefresh) {
            siteCache[key]?.let { cached ->
                _uiState.update {
                    it.copy(
                        selectedSite = site,
                        activeQuery = query,
                        cards = cached.cards,
                        page = cached.page,
                        canLoadMore = cached.canLoadMore,
                        aggregateCounts = cached.aggregateCounts,
                        isInitialLoading = false,
                        isRefreshing = false,
                        error = null,
                        isCloudflare = false,
                    )
                }
                return
            }
        }

        refreshJob?.cancel()
        loadMoreJob?.cancel()

        if (site == "all" && query.isBlank()) {
            _uiState.update {
                it.copy(
                    cards = emptyList(),
                    isInitialLoading = false,
                    isRefreshing = false,
                    error = null,
                    isCloudflare = false,
                    canLoadMore = false,
                    aggregateCounts = emptyMap(),
                )
            }
            return
        }

        refreshJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isInitialLoading = !pullToRefresh && it.cards.isEmpty(),
                    isRefreshing = pullToRefresh || it.cards.isNotEmpty(),
                    isLoadingMore = false,
                    error = null,
                    isCloudflare = false,
                    loadMoreError = null,
                )
            }

            if (site == "all") {
                try {
                    val resultMap = repo.aggregateSearch(query)
                    val counts = resultMap.mapValues { (_, page) -> page.cards.size }
                    // 轮询交错合并，避免单个站点结果占满首屏
                    val merged = interleaveCards(resultMap.values.map { it.cards })
                    siteCache[key] = SiteCacheEntry(
                        cards = merged,
                        page = 1,
                        canLoadMore = false,
                        activeQuery = query,
                        aggregateCounts = counts,
                    )
                    _uiState.update {
                        it.copy(
                            cards = merged,
                            page = 1,
                            canLoadMore = false,
                            aggregateCounts = counts,
                            isInitialLoading = false,
                            isRefreshing = false,
                            error = null,
                            isCloudflare = false,
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _uiState.update {
                        it.copy(
                            isInitialLoading = false,
                            isRefreshing = false,
                            error = e.message ?: "聚合搜索失败",
                            isCloudflare = isCloudflareError(e),
                        )
                    }
                }
                return@launch
            }

            // 单站请求：瞬时网络波动自动重试最多 2 次，Cloudflare 错误直接中断不再无意义重试
            var lastError: Throwable? = null
            var resultPage: VideoPage? = null
            for (attempt in 1..3) {
                try {
                    resultPage = if (query.isBlank()) repo.latest(site, 1) else repo.search(site, query, 1)
                    lastError = null
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = e
                    if (isCloudflareError(e)) break
                    if (attempt < 3) delay(1200L)
                }
            }

            if (resultPage != null) {
                val hasMore = computeCanLoadMore(resultPage, 1)
                siteCache[key] = SiteCacheEntry(
                    cards = resultPage.cards,
                    page = 1,
                    canLoadMore = hasMore,
                    activeQuery = query,
                )
                _uiState.update {
                    it.copy(
                        cards = resultPage.cards,
                        page = 1,
                        canLoadMore = hasMore,
                        isInitialLoading = false,
                        isRefreshing = false,
                        error = null,
                        isCloudflare = false,
                        loadMoreError = null,
                    )
                }
            } else {
                val err = lastError
                _uiState.update {
                    it.copy(
                        isInitialLoading = false,
                        isRefreshing = false,
                        error = err?.message ?: "加载失败",
                        isCloudflare = isCloudflareError(err),
                    )
                }
            }
        }
    }

    fun loadMore() {
        val cur = _uiState.value
        if (cur.selectedSite == "all" || cur.isInitialLoading || cur.isRefreshing || cur.isLoadingMore || !cur.canLoadMore) {
            return
        }
        val requestSite = cur.selectedSite
        val requestQuery = cur.activeQuery
        val nextPage = cur.page + 1

        loadMoreJob?.cancel()
        loadMoreJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMore = true, loadMoreError = null) }
            try {
                val videoPage = if (requestQuery.isBlank()) {
                    repo.latest(requestSite, nextPage)
                } else {
                    repo.search(requestSite, requestQuery, nextPage)
                }
                // 校验返回时站点/搜索词未被切走
                val latestState = _uiState.value
                if (latestState.selectedSite != requestSite || latestState.activeQuery != requestQuery) {
                    return@launch
                }
                val knownKeys = latestState.cards.mapTo(HashSet()) { "${it.site}|${it.id}" }
                val appended = videoPage.cards.filter { "${it.site}|${it.id}" !in knownKeys }
                val merged = latestState.cards + appended
                val hasMore = appended.isNotEmpty() && computeCanLoadMore(videoPage, nextPage)

                siteCache[cacheKey(requestSite, requestQuery)] = SiteCacheEntry(
                    cards = merged,
                    page = nextPage,
                    canLoadMore = hasMore,
                    activeQuery = requestQuery,
                )
                _uiState.update {
                    it.copy(
                        cards = merged,
                        page = nextPage,
                        canLoadMore = hasMore,
                        isLoadingMore = false,
                        loadMoreError = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoadingMore = false,
                        loadMoreError = e.message ?: "加载更多失败",
                    )
                }
            }
        }
    }

    fun setSiteLine(site: String, lineIndex: Int) {
        repo.setSiteLine(site, lineIndex)
        store.setSiteLine(site, lineIndex)
    }

    fun removeSearchHistory(keyword: String) {
        store.removeSearchQuery(keyword)
    }

    fun clearSearchHistory() {
        store.clearSearchHistory()
    }

    fun cloudflareChallengeUrl(): String = repo.siteHomeUrl(_uiState.value.selectedSite)

    private fun computeCanLoadMore(videoPage: VideoPage, currentPage: Int): Boolean {
        if (videoPage.cards.isEmpty()) return false
        if (videoPage.nextPage != null) return true
        val total = videoPage.totalPages
        return total == null || total > currentPage
    }

    private fun interleaveCards(lists: List<List<VideoCard>>): List<VideoCard> {
        val out = mutableListOf<VideoCard>()
        val seen = HashSet<String>()
        val maxLen = lists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until maxLen) {
            for (list in lists) {
                val item = list.getOrNull(i) ?: continue
                if (seen.add("${item.site}|${item.id}")) {
                    out += item
                }
            }
        }
        return out
    }

    private fun cacheKey(site: String, query: String): String = "$site::${query.trim().lowercase()}"
}
