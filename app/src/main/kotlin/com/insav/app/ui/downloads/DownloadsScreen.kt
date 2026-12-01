package com.insav.app.ui.downloads

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import com.insav.app.InsavApp
import com.insav.app.download.DownloadNaming
import com.insav.app.download.DownloadStatus
import com.insav.app.download.DownloadTask
import com.insav.app.ui.components.StateEmptyView
import com.insav.app.ui.components.shimmerBrush
import com.insav.app.ui.theme.InsavColors
import com.insav.app.ui.theme.InsavIcons
import com.insav.data.model.JavCode
import com.insav.data.model.VideoCard
import java.io.File

@Composable
fun DownloadsScreen(
    onOpenDetail: (VideoCard) -> Unit,
    onPlayOffline: (DownloadTask) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val store = InsavApp.store
    val downloader = InsavApp.downloader
    val downloads by store.downloads.collectAsStateWithLifecycle()
    val settings by store.downloadSettings.collectAsStateWithLifecycle()

    val activeCount = downloads.count { it.isActive }
    val completedCount = downloads.count { it.status == DownloadStatus.COMPLETED }
    val totalBytes = downloads.sumOf { it.downloadedBytes }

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
                .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "离线下载",
                color = InsavColors.TextPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.ExtraBold,
            )

            TextButton(onClick = onOpenSettings) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = "下载设置",
                    tint = InsavColors.PrimaryGlow,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = "${settings.threadCount}线程 · 同时${settings.maxConcurrentTasks}任务",
                    color = InsavColors.PrimaryGlow,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        // 状态统计胶囊栏
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = InsavColors.BgSurface,
            border = BorderStroke(1.dp, InsavColors.BorderSubtle),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "进行中 $activeCount · 已完成 $completedCount",
                    color = InsavColors.TextSecondary,
                    fontSize = 12.sp,
                )
                Text(
                    text = "已缓存 ${DownloadNaming.formatBytes(totalBytes)}",
                    color = InsavColors.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        if (downloads.isEmpty()) {
            StateEmptyView(
                title = "暂无离线下载任务",
                subtitle = "在影片详情页点击「缓存」按钮即可多线程高速下载，完成后自动按番号命名保存至 Download/INSAV/",
            )
        } else {
            LazyColumn(
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(
                    items = downloads,
                    key = { it.id },
                ) { task ->
                    DownloadTaskCard(
                        task = task,
                        onOpenDetail = {
                            InsavApp.instance.cacheCardPreview(task.card)
                            onOpenDetail(task.card)
                        },
                        onPlayOffline = { onPlayOffline(task) },
                        onPause = { downloader.pause(task.id) },
                        onResume = { downloader.resume(task.id) },
                        onDelete = { downloader.delete(task.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadTaskCard(
    task: DownloadTask,
    onOpenDetail: () -> Unit,
    onPlayOffline: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val code = JavCode.parse(task.card.id)?.full
        ?: JavCode.parse(task.card.title)?.full
        ?: JavCode.parse(task.card.url)?.full
    val isCompleted = task.status == DownloadStatus.COMPLETED &&
        task.filePath?.let { File(it).exists() } == true

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = InsavColors.BgSurface,
        border = BorderStroke(1.dp, InsavColors.BorderSubtle),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(11.dp),
            ) {
                // 封面缩略图
                Box(
                    modifier = Modifier
                        .width(114.dp)
                        .aspectRatio(1.6f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(InsavColors.BgElevated)
                        .clickable(onClick = onOpenDetail),
                ) {
                    if (!task.card.cover.isNullOrBlank()) {
                        SubcomposeAsyncImage(
                            model = ImageRequest.Builder(context)
                                .data(task.card.cover)
                                .crossfade(200)
                                .build(),
                            contentDescription = task.card.title,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                            loading = { Box(Modifier.fillMaxSize().background(shimmerBrush())) },
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(5.dp),
                        color = Color(0xBF09090E),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(5.dp),
                    ) {
                        Text(
                            text = InsavColors.siteDisplayName(task.card.site),
                            color = Color.White,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                        )
                    }
                    if (!code.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(5.dp),
                            color = Color(0xCC09090E),
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(5.dp),
                        ) {
                            Text(
                                text = code,
                                color = InsavColors.PrimaryGlow,
                                fontSize = 9.5.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                            )
                        }
                    }
                }

                // 标题与状态信息
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = task.card.title,
                        color = InsavColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable(onClick = onOpenDetail),
                    )

                    Spacer(Modifier.height(5.dp))

                    when (task.status) {
                        DownloadStatus.QUEUED -> {
                            Text(
                                text = if (task.hasPartialProgress) "排队等待中（已存 ${task.progress}%）" else "排队等待中…",
                                color = InsavColors.VipGold,
                                fontSize = 11.5.sp,
                            )
                        }

                        DownloadStatus.DOWNLOADING -> {
                            val segText = if (task.totalSegments > 0) {
                                " · 分片 ${task.completedSegments}/${task.totalSegments}"
                            } else ""
                            val spdText = if (task.speedBytesPerSec > 0L) {
                                " · ${DownloadNaming.formatBytes(task.speedBytesPerSec)}/s"
                            } else ""
                            Text(
                                text = "下载中 ${task.progress}%$segText$spdText",
                                color = InsavColors.PrimaryGlow,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "已下载 ${DownloadNaming.formatBytes(task.downloadedBytes)}",
                                color = InsavColors.TextMuted,
                                fontSize = 11.sp,
                            )
                        }

                        DownloadStatus.MERGING -> {
                            Text(
                                text = "正在合并分片并按番号保存…",
                                color = InsavColors.PrimaryGlow,
                                fontSize = 11.5.sp,
                            )
                        }

                        DownloadStatus.PAUSED -> {
                            val segText = if (task.totalSegments > 0) " (${task.completedSegments}/${task.totalSegments})" else ""
                            Text(
                                text = "已暂停 · 已存 ${task.progress}%$segText · ${DownloadNaming.formatBytes(task.downloadedBytes)}",
                                color = InsavColors.VipGold,
                                fontSize = 11.5.sp,
                            )
                        }

                        DownloadStatus.FAILED -> {
                            Text(
                                text = task.error ?: "下载中断",
                                color = InsavColors.ErrorRed,
                                fontSize = 11.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        DownloadStatus.COMPLETED -> {
                            val savedLabel = task.publicPath ?: task.fileName ?: DownloadNaming.resolveBaseName(task.card)
                            Text(
                                text = "已保存：$savedLabel",
                                color = InsavColors.SuccessGreen,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${DownloadNaming.formatBytes(task.downloadedBytes)} · ${task.stream.label}",
                                color = InsavColors.TextMuted,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            }

            // 进度条
            if (task.isActive || ((task.status == DownloadStatus.PAUSED || task.status == DownloadStatus.FAILED) && task.hasPartialProgress)) {
                Spacer(Modifier.height(9.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(InsavColors.BgElevated),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth((task.progress.coerceIn(2, 100)) / 100f)
                            .clip(RoundedCornerShape(999.dp))
                            .background(
                                if (task.isActive) InsavColors.PrimaryGradient
                                else Brush.horizontalGradient(listOf(InsavColors.VipGold, InsavColors.VipGold)),
                            ),
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // 底部按钮行
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isCompleted) {
                    Button(
                        onClick = onPlayOffline,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = InsavColors.Primary),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.height(34.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("离线播放", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.width(8.dp))
                } else if (task.isActive) {
                    OutlinedButton(
                        onClick = onPause,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, InsavColors.VipGold.copy(alpha = 0.55f)),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.height(34.dp),
                    ) {
                        Icon(
                            imageVector = InsavIcons.Pause,
                            contentDescription = null,
                            tint = InsavColors.VipGold,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("暂停", color = InsavColors.VipGold, fontSize = 12.sp)
                    }
                    Spacer(Modifier.width(8.dp))
                } else {
                    Button(
                        onClick = onResume,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = InsavColors.Primary),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.height(34.dp),
                    ) {
                        Icon(
                            imageVector = if (task.hasPartialProgress) Icons.Rounded.PlayArrow else Icons.Rounded.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (task.hasPartialProgress) "继续下载" else "重新下载",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                }

                Surface(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onDelete),
                    shape = RoundedCornerShape(10.dp),
                    color = InsavColors.BgElevated,
                    border = BorderStroke(1.dp, InsavColors.BorderSubtle),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Delete,
                            contentDescription = "删除",
                            tint = InsavColors.TextSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}
