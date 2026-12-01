package com.insav.app.ui.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.insav.app.InsavApp
import com.insav.app.data.SavedVideo
import com.insav.app.ui.components.StateEmptyView
import com.insav.app.ui.components.VideoPosterCard
import com.insav.app.ui.theme.InsavColors
import com.insav.app.ui.theme.InsavIcons
import com.insav.data.model.VideoCard
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class LibraryTab { FAVORITES, HISTORY }

@Composable
fun LibraryScreen(
    onOpenDetail: (VideoCard) -> Unit,
    modifier: Modifier = Modifier,
) {
    val store = InsavApp.store
    val favorites by store.favorites.collectAsStateWithLifecycle()
    val history by store.history.collectAsStateWithLifecycle()
    var selectedTab by remember { mutableStateOf(LibraryTab.FAVORITES) }
    var showClearDialog by remember { mutableStateOf(false) }

    val currentList: List<SavedVideo> = when (selectedTab) {
        LibraryTab.FAVORITES -> favorites
        LibraryTab.HISTORY -> history
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(InsavColors.BgDeep),
    ) {
        // 顶栏
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "片库",
                color = InsavColors.TextPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.ExtraBold,
            )

            if (currentList.isNotEmpty()) {
                TextButton(onClick = { showClearDialog = true }) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = null,
                        tint = InsavColors.TextMuted,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (selectedTab == LibraryTab.FAVORITES) "清空收藏" else "清空历史",
                        color = InsavColors.TextSecondary,
                        fontSize = 12.5.sp,
                    )
                }
            }
        }

        // 双胶囊分段切换
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SegmentTabButton(
                label = "我的收藏 (${favorites.size})",
                icon = Icons.Rounded.Favorite,
                selected = selectedTab == LibraryTab.FAVORITES,
                onClick = { selectedTab = LibraryTab.FAVORITES },
                modifier = Modifier.weight(1f),
            )
            SegmentTabButton(
                label = "观看历史 (${history.size})",
                icon = InsavIcons.History,
                selected = selectedTab == LibraryTab.HISTORY,
                onClick = { selectedTab = LibraryTab.HISTORY },
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(Modifier.height(6.dp))

        if (currentList.isEmpty()) {
            StateEmptyView(
                title = if (selectedTab == LibraryTab.FAVORITES) "还没有收藏任何影片" else "暂无观看记录",
                subtitle = if (selectedTab == LibraryTab.FAVORITES) {
                    "在影片详情页点击爱心即可快速收藏，随时回看"
                } else {
                    "你播放过的影片会自动记录在这里"
                },
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(
                    items = currentList,
                    key = { "${selectedTab.name}|${it.card.site}|${it.card.id}" },
                ) { item ->
                    Box {
                        VideoPosterCard(
                            card = item.card,
                            showSiteBadge = true,
                            subtitleNote = formatRelativeTime(item.timestamp),
                            onClick = {
                                InsavApp.instance.cacheCardPreview(item.card)
                                onOpenDetail(item.card)
                            },
                        )
                        // 右上角快捷移除按钮
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(6.dp)
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(Color(0xB309090E))
                                .clickable {
                                    if (selectedTab == LibraryTab.FAVORITES) {
                                        store.removeFavorite(item.card.site, item.card.id)
                                    } else {
                                        store.removeHistory(item.card.site, item.card.id)
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "移除",
                                tint = Color.White.copy(alpha = 0.85f),
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            containerColor = InsavColors.BgSurface,
            titleContentColor = InsavColors.TextPrimary,
            textContentColor = InsavColors.TextSecondary,
            title = {
                Text(if (selectedTab == LibraryTab.FAVORITES) "确认清空收藏？" else "确认清空观看历史？")
            },
            text = {
                Text("此操作不可撤销，本地记录将被全部移除。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (selectedTab == LibraryTab.FAVORITES) store.clearFavorites() else store.clearHistory()
                        showClearDialog = false
                    },
                ) {
                    Text("确认清空", color = InsavColors.ErrorRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text("取消", color = InsavColors.TextSecondary)
                }
            },
        )
    }
}

@Composable
private fun SegmentTabButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .height(42.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = if (selected) InsavColors.PrimarySoft else InsavColors.BgSurface,
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) InsavColors.Primary else InsavColors.BorderSubtle,
        ),
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) InsavColors.PrimaryGlow else InsavColors.TextMuted,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                color = if (selected) InsavColors.TextPrimary else InsavColors.TextSecondary,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            )
        }
    }
}

private fun formatRelativeTime(timestampMs: Long): String {
    val diffSec = ((System.currentTimeMillis() - timestampMs) / 1000L).coerceAtLeast(0L)
    return when {
        diffSec < 60 -> "刚刚"
        diffSec < 3600 -> "${diffSec / 60} 分钟前"
        diffSec < 86400 -> "${diffSec / 3600} 小时前"
        diffSec < 86400 * 7 -> "${diffSec / 86400} 天前"
        else -> SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(timestampMs))
    }
}
