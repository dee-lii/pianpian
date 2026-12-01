package com.insav.app.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.insav.app.InsavApp
import com.insav.app.ui.components.StateEmptyView
import com.insav.app.ui.components.StateErrorCard
import com.insav.app.ui.components.VideoCardSkeleton
import com.insav.app.ui.components.VideoPosterCard
import com.insav.app.ui.theme.InsavColors
import com.insav.app.ui.theme.InsavIcons
import com.insav.data.model.VideoCard
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    vm: HomeViewModel,
    proxyActive: Boolean,
    onOpenDetail: (VideoCard) -> Unit,
    onOpenSettings: () -> Unit,
    onLaunchCloudflareVerify: (url: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by vm.uiState.collectAsStateWithLifecycle()
    val searchHistory by vm.searchHistory.collectAsStateWithLifecycle()
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val gridState = rememberLazyGridState()
    val scope = rememberCoroutineScope()

    // 切换站点或新搜索结果后回到顶部
    LaunchedEffect(state.selectedSite, state.activeQuery) {
        gridState.scrollToItem(0)
    }

    // 距离底部 4 张卡片时平滑触发预加载翻页
    LaunchedEffect(gridState, state.selectedSite, state.activeQuery) {
        snapshotFlow {
            val info = gridState.layoutInfo
            val total = info.totalItemsCount
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 4 && lastVisible >= total - 5
        }
            .distinctUntilChanged()
            .collect { nearEnd ->
                if (nearEnd) vm.loadMore()
            }
    }

    val showScrollTop by remember {
        derivedStateOf { gridState.firstVisibleItemIndex >= 4 }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(InsavColors.BgDeep),
    ) {
        // 顶部品牌栏
        HomeTopHeader(
            selectedSite = state.selectedSite,
            proxyActive = proxyActive,
            onOpenSettings = onOpenSettings,
        )

        // 远程公告横幅（若配置下发）
        val notice = state.remoteConfig?.notice?.trim().orEmpty()
        AnimatedVisibility(visible = notice.isNotEmpty() && !state.noticeDismissed) {
            NoticeBanner(
                notice = notice,
                onDismiss = vm::dismissNotice,
            )
        }

        // 站点切换胶囊条（四单站 + 全站聚合）
        SiteSelectorBar(
            selectedSite = state.selectedSite,
            onSelect = { site ->
                focusManager.clearFocus()
                vm.switchSite(site)
            },
        )

        // 现代化搜索栏
        SearchInputBar(
            value = state.searchInput,
            activeQuery = state.activeQuery,
            placeholder = if (state.selectedSite == "all") {
                "输入番号、演员或关键词全站并发搜索…"
            } else {
                "搜索番号、演员或关键词"
            },
            onValueChange = vm::onSearchInputChange,
            onSearch = {
                keyboard?.hide()
                focusManager.clearFocus()
                vm.submitSearch()
            },
            onClear = {
                keyboard?.hide()
                focusManager.clearFocus()
                vm.clearSearch()
            },
        )

        // 搜索历史快捷胶囊（仅在有历史且非加载错误时按需展示）
        if (searchHistory.isNotEmpty() && (state.selectedSite == "all" || state.activeQuery.isNotEmpty())) {
            SearchHistoryRow(
                history = searchHistory,
                activeQuery = state.activeQuery,
                onSelect = { q ->
                    keyboard?.hide()
                    focusManager.clearFocus()
                    vm.submitSearch(q)
                },
                onClearAll = vm::clearSearchHistory,
            )
        }

        // 全站聚合命中统计条
        if (state.selectedSite == "all" && state.aggregateCounts.isNotEmpty()) {
            AggregateSummaryBar(counts = state.aggregateCounts)
        }

        // 主内容区（下拉刷新 + 网格/骨架/错误/空态）
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            PullToRefreshBox(
                isRefreshing = state.isRefreshing,
                onRefresh = { vm.refresh(pullToRefresh = true) },
                modifier = Modifier.fillMaxSize(),
            ) {
                when {
                    state.error != null && state.cards.isEmpty() -> {
                        StateErrorCard(
                            message = state.error!!,
                            isCloudflare = state.isCloudflare,
                            onRetry = { vm.refresh() },
                            onCloudflareVerify = if (state.isCloudflare) {
                                { onLaunchCloudflareVerify(vm.cloudflareChallengeUrl()) }
                            } else null,
                        )
                    }

                    state.isInitialLoading -> {
                        SkeletonGrid()
                    }

                    state.selectedSite == "all" && state.activeQuery.isBlank() -> {
                        AggregatePromptView(
                            history = searchHistory,
                            onSelectQuery = { q -> vm.submitSearch(q) },
                        )
                    }

                    state.cards.isEmpty() -> {
                        StateEmptyView(
                            title = if (state.activeQuery.isNotBlank()) "未找到相关内容" else "暂无视频内容",
                            subtitle = if (state.activeQuery.isNotBlank()) {
                                "试试更换关键词，或切换到「全站聚合」搜遍四个站点"
                            } else {
                                "下拉刷新或切换其他站点试试"
                            },
                            actionLabel = if (state.activeQuery.isNotBlank() && state.selectedSite != "all") {
                                "去全站聚合搜索"
                            } else {
                                "重新加载"
                            },
                            onAction = {
                                if (state.activeQuery.isNotBlank() && state.selectedSite != "all") {
                                    vm.switchSite("all")
                                } else {
                                    vm.refresh()
                                }
                            },
                        )
                    }

                    else -> {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(2),
                            state = gridState,
                            contentPadding = PaddingValues(
                                start = 12.dp,
                                end = 12.dp,
                                top = 8.dp,
                                bottom = 24.dp,
                            ),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            items(
                                items = state.cards,
                                key = { "${it.site}|${it.id}|${it.url}" },
                            ) { card ->
                                VideoPosterCard(
                                    card = card,
                                    showSiteBadge = state.selectedSite == "all",
                                    onClick = {
                                        InsavApp.instance.cacheCardPreview(card)
                                        onOpenDetail(card)
                                    },
                                )
                            }

                            // 底部加载更多 / 失败重试 / 触底提示
                            item(span = { GridItemSpan(2) }) {
                                LoadMoreFooter(
                                    isLoadingMore = state.isLoadingMore,
                                    canLoadMore = state.canLoadMore,
                                    loadMoreError = state.loadMoreError,
                                    isAggregate = state.selectedSite == "all",
                                    totalCount = state.cards.size,
                                    onRetryLoadMore = vm::loadMore,
                                )
                            }
                        }
                    }
                }
            }

            // 回到顶部悬浮钮
            androidx.compose.animation.AnimatedVisibility(
                visible = showScrollTop,
                enter = fadeIn() + scaleIn(),
                exit = fadeOut() + scaleOut(),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp),
            ) {
                SmallFloatingActionButton(
                    onClick = { scope.launch { gridState.animateScrollToItem(0) } },
                    shape = CircleShape,
                    containerColor = InsavColors.BgElevated.copy(alpha = 0.94f),
                    contentColor = InsavColors.PrimaryGlow,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowUp,
                        contentDescription = "回到顶部",
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeTopHeader(
    selectedSite: String,
    proxyActive: Boolean,
    onOpenSettings: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(InsavColors.siteAccent(selectedSite)),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "INSAV",
                color = InsavColors.TextPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 1.2.sp,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = InsavColors.siteSubtitle(selectedSite),
                color = InsavColors.TextMuted,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Surface(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onOpenSettings),
            shape = RoundedCornerShape(10.dp),
            color = InsavColors.BgSurface,
            border = BorderStroke(
                width = 1.dp,
                color = if (proxyActive) InsavColors.SuccessGreen.copy(alpha = 0.55f) else InsavColors.BorderSubtle,
            ),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (proxyActive) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(InsavColors.SuccessGreen),
                    )
                    Spacer(Modifier.width(5.dp))
                } else {
                    Icon(
                        imageVector = InsavIcons.Tune,
                        contentDescription = "线路与代理",
                        tint = InsavColors.TextSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                }
                Text(
                    text = if (proxyActive) "代理中" else "代理/线路",
                    color = if (proxyActive) InsavColors.SuccessGreen else InsavColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
private fun NoticeBanner(
    notice: String,
    onDismiss: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(12.dp),
        color = InsavColors.WarningAmber.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, InsavColors.WarningAmber.copy(alpha = 0.3f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Info,
                contentDescription = null,
                tint = InsavColors.WarningAmber,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = notice,
                color = InsavColors.TextPrimary,
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(24.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "关闭公告",
                    tint = InsavColors.TextMuted,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

@Composable
private fun SiteSelectorBar(
    selectedSite: String,
    onSelect: (String) -> Unit,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(selectedSite) {
        val index = HOME_SITES.indexOf(selectedSite)
        if (index >= 0) {
            listState.animateScrollToItem(index)
        }
    }

    LazyRow(
        state = listState,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        items(HOME_SITES, key = { it }) { site ->
            val selected = site == selectedSite
            val accent = InsavColors.siteAccent(site)
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable { onSelect(site) },
                shape = RoundedCornerShape(999.dp),
                color = if (selected) accent else InsavColors.BgSurface,
                border = BorderStroke(
                    width = 1.dp,
                    color = if (selected) accent else InsavColors.BorderSubtle,
                ),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (site == "all") {
                        Icon(
                            imageVector = InsavIcons.Layers,
                            contentDescription = null,
                            tint = if (selected) Color.White else accent,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                    }
                    Text(
                        text = InsavColors.siteDisplayName(site),
                        color = if (selected) Color.White else InsavColors.TextSecondary,
                        fontSize = 12.8.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchInputBar(
    value: String,
    activeQuery: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    onSearch: () -> Unit,
    onClear: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .height(46.dp),
        shape = RoundedCornerShape(14.dp),
        color = InsavColors.BgSurface,
        border = BorderStroke(
            width = 1.dp,
            color = if (activeQuery.isNotBlank()) InsavColors.Primary.copy(alpha = 0.55f) else InsavColors.BorderSubtle,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 12.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = if (activeQuery.isNotBlank()) InsavColors.PrimaryGlow else InsavColors.TextMuted,
                modifier = Modifier.size(19.dp),
            )
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        color = InsavColors.TextMuted,
                        fontSize = 13.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = InsavColors.TextPrimary,
                        fontSize = 14.sp,
                    ),
                    cursorBrush = SolidColor(InsavColors.Primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (value.isNotEmpty() || activeQuery.isNotEmpty()) {
                IconButton(
                    onClick = onClear,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Clear,
                        contentDescription = "清除搜索",
                        tint = InsavColors.TextMuted,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onSearch),
                shape = RoundedCornerShape(10.dp),
                color = InsavColors.Primary,
            ) {
                Text(
                    text = "搜索",
                    color = Color.White,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
                )
            }
        }
    }
}

@Composable
private fun SearchHistoryRow(
    history: List<String>,
    activeQuery: String,
    onSelect: (String) -> Unit,
    onClearAll: () -> Unit,
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        item {
            Icon(
                imageVector = InsavIcons.History,
                contentDescription = null,
                tint = InsavColors.TextMuted,
                modifier = Modifier.size(14.dp),
            )
        }
        items(history.take(10), key = { it }) { keyword ->
            val isCurrent = keyword.equals(activeQuery, ignoreCase = true)
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onSelect(keyword) },
                shape = RoundedCornerShape(8.dp),
                color = if (isCurrent) InsavColors.PrimarySoft else InsavColors.BgElevated,
                border = BorderStroke(
                    width = 0.8.dp,
                    color = if (isCurrent) InsavColors.Primary else InsavColors.BorderSubtle,
                ),
            ) {
                Text(
                    text = keyword,
                    color = if (isCurrent) InsavColors.PrimaryGlow else InsavColors.TextSecondary,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                )
            }
        }
        item {
            Text(
                text = "清空",
                color = InsavColors.TextMuted,
                fontSize = 11.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = onClearAll)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun AggregateSummaryBar(counts: Map<String, Int>) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(counts.entries.toList(), key = { it.key }) { (site, count) ->
            val accent = InsavColors.siteAccent(site)
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = InsavColors.BgSurface,
                border = BorderStroke(1.dp, accent.copy(alpha = if (count > 0) 0.45f else 0.15f)),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(if (count > 0) accent else InsavColors.TextMuted),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "${InsavColors.siteDisplayName(site)} $count",
                        color = if (count > 0) InsavColors.TextPrimary else InsavColors.TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
private fun AggregatePromptView(
    history: List<String>,
    onSelectQuery: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(60.dp)
                .clip(CircleShape)
                .background(InsavColors.siteAccent("all").copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = InsavIcons.Layers,
                contentDescription = null,
                tint = InsavColors.siteAccent("all"),
                modifier = Modifier.size(30.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = "四站并发聚合搜索",
            color = InsavColors.TextPrimary,
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "在上方输入番号（如 SSIS-123）、演员名或关键词，一次并发检索 SupJav、Perverzija、JavHD 与 GetAV。",
            color = InsavColors.TextSecondary,
            style = MaterialTheme.typography.bodySmall,
        )
        if (history.isNotEmpty()) {
            Spacer(Modifier.height(20.dp))
            Text(
                text = "最近搜索",
                color = InsavColors.TextMuted,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(10.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                history.take(4).forEach { q ->
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onSelectQuery(q) },
                        shape = RoundedCornerShape(10.dp),
                        color = InsavColors.BgSurface,
                        border = BorderStroke(1.dp, InsavColors.BorderHighlight),
                    ) {
                        Text(
                            text = q,
                            color = InsavColors.TextPrimary,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SkeletonGrid() {
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        userScrollEnabled = false,
        modifier = Modifier.fillMaxSize(),
    ) {
        items(6) { VideoCardSkeleton() }
    }
}

@Composable
private fun LoadMoreFooter(
    isLoadingMore: Boolean,
    canLoadMore: Boolean,
    loadMoreError: String?,
    isAggregate: Boolean,
    totalCount: Int,
    onRetryLoadMore: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        when {
            isLoadingMore -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        color = InsavColors.Primary,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text("正在加载更多…", color = InsavColors.TextSecondary, fontSize = 12.5.sp)
                }
            }

            loadMoreError != null -> {
                OutlinedButton(
                    onClick = onRetryLoadMore,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, InsavColors.Primary.copy(alpha = 0.5f)),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = InsavColors.PrimaryGlow,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("加载更多失败，点击重试", color = InsavColors.PrimaryGlow, fontSize = 12.5.sp)
                }
            }

            !canLoadMore -> {
                Text(
                    text = if (isAggregate) "全站共命中 $totalCount 条结果" else "— 已加载全部内容 ($totalCount) —",
                    color = InsavColors.TextMuted,
                    fontSize = 12.sp,
                )
            }
        }
    }
}
