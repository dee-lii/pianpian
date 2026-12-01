package com.insav.app.ui.detail

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import com.insav.app.InsavApp
import com.insav.app.download.DownloadStatus
import com.insav.app.download.DownloadTask
import com.insav.app.ui.components.StateErrorCard
import com.insav.app.ui.components.shimmerBrush
import com.insav.app.ui.theme.InsavColors
import com.insav.app.ui.theme.InsavIcons
import com.insav.data.StreamProbeResult
import com.insav.data.model.JavCode
import com.insav.data.model.PlayResult
import com.insav.data.model.PlayStream
import com.insav.data.parsers.WebViewIntercept
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DetailScreen(
    site: String,
    url: String,
    onBack: () -> Unit,
    onPlayResult: (result: PlayResult, title: String, streamIndex: Int) -> Unit,
    onPlayOffline: (DownloadTask) -> Unit,
    onOpenDownloads: () -> Unit,
    onSearchKeyword: (keyword: String, site: String) -> Unit,
    onLaunchCloudflareVerify: (url: String) -> Unit,
    vm: DetailViewModel = viewModel(),
) {
    val state by vm.uiState.collectAsStateWithLifecycle()
    val allDownloads by InsavApp.store.downloads.collectAsStateWithLifecycle()
    val remoteServerCfg by InsavApp.store.remoteServerConfig.collectAsStateWithLifecycle()
    var pushingRemote by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    LaunchedEffect(site, url) {
        vm.load(site, url)
    }

    val displayCard = state.detail?.card ?: state.previewCard
    val existingDownload = remember(allDownloads, displayCard?.site, displayCard?.id) {
        displayCard?.let { card ->
            allDownloads.firstOrNull { it.card.site == card.site && it.card.id == card.id }
        }
    }
    val displayTitle = displayCard?.title?.ifBlank { displayCard.id } ?: "视频详情"
    val javCode = remember(displayCard?.id, displayCard?.title) {
        displayCard?.let { JavCode.parse(it.id)?.full ?: JavCode.parse(it.title)?.full }
    }
    val siteAccent = InsavColors.siteAccent(site)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(InsavColors.BgDeep),
    ) {
        if (state.error != null && state.detail == null && state.previewCard == null) {
            Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = Color.White)
                    }
                    Text("视频详情", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                }
                StateErrorCard(
                    message = state.error!!,
                    isCloudflare = state.isCloudflare,
                    onRetry = { vm.load(site, url, force = true) },
                    onCloudflareVerify = if (state.isCloudflare) {
                        { onLaunchCloudflareVerify(vm.cloudflareChallengeUrl()) }
                    } else null,
                )
            }
            return@Box
        }

        Column(modifier = Modifier.fillMaxSize()) {
            // 可滚动内容区
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
            ) {
                // Hero 封面区域
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1.58f)
                        .background(InsavColors.BgElevated),
                ) {
                    val coverUrl = displayCard?.cover
                    if (!coverUrl.isNullOrBlank()) {
                        SubcomposeAsyncImage(
                            model = ImageRequest.Builder(context)
                                .data(coverUrl)
                                .crossfade(250)
                                .build(),
                            contentDescription = displayTitle,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                            loading = { Box(Modifier.fillMaxSize().background(shimmerBrush())) },
                        )
                    }

                    // 顶部暗影渐层
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(100.dp)
                            .align(Alignment.TopCenter)
                            .background(InsavColors.ScrimTop),
                    )

                    // 底部无缝融入背景渐层
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(110.dp)
                            .align(Alignment.BottomCenter)
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(Color.Transparent, InsavColors.BgDeep.copy(alpha = 0.72f), InsavColors.BgDeep),
                                ),
                            ),
                    )

                    // 顶部悬浮操作栏（安全避让状态栏）
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                            .align(Alignment.TopCenter),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(Color(0x8809090E)),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "返回",
                                tint = Color.White,
                            )
                        }

                        IconButton(
                            onClick = {
                                val added = vm.toggleFavorite()
                                Toast.makeText(
                                    context,
                                    if (added) "已加入收藏" else "已取消收藏",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            },
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(Color(0x8809090E)),
                        ) {
                            Icon(
                                imageVector = if (state.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                contentDescription = "收藏",
                                tint = if (state.isFavorite) InsavColors.Primary else Color.White,
                            )
                        }
                    }

                    // 左下角微章组：站点 + 番号（点击复制）+ 时长 + VIP
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(7.dp),
                            color = siteAccent,
                        ) {
                            Text(
                                text = InsavColors.siteDisplayName(site),
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                        if (javCode != null) {
                            Surface(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(7.dp))
                                    .clickable {
                                        clipboard.setText(AnnotatedString(javCode))
                                        Toast.makeText(context, "已复制番号 $javCode", Toast.LENGTH_SHORT).show()
                                    },
                                shape = RoundedCornerShape(7.dp),
                                color = InsavColors.BgElevated,
                                border = BorderStroke(1.dp, InsavColors.Primary.copy(alpha = 0.6f)),
                            ) {
                                Text(
                                    text = "$javCode · 复制",
                                    color = InsavColors.PrimaryGlow,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                        displayCard?.duration?.takeIf { it.isNotBlank() }?.let { dur ->
                            Surface(
                                shape = RoundedCornerShape(7.dp),
                                color = Color(0xB309090E),
                            ) {
                                Text(
                                    text = dur,
                                    color = InsavColors.TextPrimary,
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                        if (displayCard?.isPremium == true) {
                            Surface(
                                shape = RoundedCornerShape(7.dp),
                                color = InsavColors.VipGoldBg,
                                border = BorderStroke(0.8.dp, InsavColors.VipGold),
                            ) {
                                Text(
                                    text = "VIP",
                                    color = InsavColors.VipGold,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }
                }

                // 正文详情信息区
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                ) {
                    Text(
                        text = displayTitle,
                        color = InsavColors.TextPrimary,
                        style = MaterialTheme.typography.headlineSmall.copy(fontSize = 18.sp, lineHeight = 25.sp),
                    )

                    Spacer(Modifier.height(12.dp))

                    // 详情加载中状态提示 / 失败重拉条
                    if (state.isLoading) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(vertical = 8.dp),
                        ) {
                            CircularProgressIndicator(
                                color = InsavColors.Primary,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("正在加载完整影片信息…", color = InsavColors.TextMuted, fontSize = 12.5.sp)
                        }
                    } else if (state.error != null) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = InsavColors.ErrorRed.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, InsavColors.ErrorRed.copy(alpha = 0.35f)),
                            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = if (state.isCloudflare) "该页面需要 Cloudflare 验证" else state.error!!.take(120),
                                    color = InsavColors.TextPrimary,
                                    fontSize = 12.sp,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    onClick = {
                                        if (state.isCloudflare) {
                                            onLaunchCloudflareVerify(vm.cloudflareChallengeUrl())
                                        } else {
                                            vm.load(site, url, force = true)
                                        }
                                    },
                                ) {
                                    Text(
                                        text = if (state.isCloudflare) "去验证" else "重试",
                                        color = InsavColors.PrimaryGlow,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }
                    }

                    state.detail?.let { detail ->
                        // 片商 & 发行日期行
                        if (!detail.studio.isNullOrBlank() || !detail.releaseDate.isNullOrBlank()) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(bottom = 12.dp),
                            ) {
                                detail.studio?.takeIf { it.isNotBlank() }?.let { studio ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Rounded.Star,
                                            contentDescription = null,
                                            tint = InsavColors.TextMuted,
                                            modifier = Modifier.size(15.dp),
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(studio, color = InsavColors.TextSecondary, fontSize = 12.5.sp)
                                    }
                                }
                                detail.releaseDate?.takeIf { it.isNotBlank() }?.let { date ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Rounded.DateRange,
                                            contentDescription = null,
                                            tint = InsavColors.TextMuted,
                                            modifier = Modifier.size(15.dp),
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(date, color = InsavColors.TextSecondary, fontSize = 12.5.sp)
                                    }
                                }
                            }
                        }

                        // 演员胶囊（点击回首页搜索）
                        if (detail.actresses.isNotEmpty()) {
                            SectionTitle(title = "出演演员（点击检索）")
                            Spacer(Modifier.height(8.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                detail.actresses.take(16).forEach { actress ->
                                    Surface(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .clickable { onSearchKeyword(actress, site) },
                                        shape = RoundedCornerShape(999.dp),
                                        color = InsavColors.PrimarySoft,
                                        border = BorderStroke(1.dp, InsavColors.Primary.copy(alpha = 0.45f)),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Person,
                                                contentDescription = null,
                                                tint = InsavColors.PrimaryGlow,
                                                modifier = Modifier.size(13.dp),
                                            )
                                            Spacer(Modifier.width(4.dp))
                                            Text(
                                                text = actress,
                                                color = InsavColors.TextPrimary,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Medium,
                                            )
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(16.dp))
                        }

                        // 分类标签胶囊（点击回首页搜索）
                        if (detail.tags.isNotEmpty()) {
                            SectionTitle(title = "影片标签")
                            Spacer(Modifier.height(8.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                verticalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                detail.tags.take(18).forEach { rawTag ->
                                    val cleanTag = rawTag.trimStart('#').trim()
                                    if (cleanTag.isEmpty()) return@forEach
                                    Surface(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable { onSearchKeyword(cleanTag, site) },
                                        shape = RoundedCornerShape(8.dp),
                                        color = InsavColors.BgSurface,
                                        border = BorderStroke(1.dp, InsavColors.BorderSubtle),
                                    ) {
                                        Text(
                                            text = "# $cleanTag",
                                            color = InsavColors.TextSecondary,
                                            fontSize = 11.8.sp,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(16.dp))
                        }

                        // 简介
                        detail.description?.trim()?.takeIf { it.isNotEmpty() }?.let { desc ->
                            SectionTitle(title = "简介")
                            Spacer(Modifier.height(6.dp))
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = InsavColors.BgSurface,
                                border = BorderStroke(1.dp, InsavColors.BorderSubtle),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = desc,
                                    color = InsavColors.TextSecondary,
                                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp),
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                            Spacer(Modifier.height(16.dp))
                        }

                        // 播放线路与测速面板
                        if (remoteServerCfg.isActive) {
                            OutlinedButton(
                                onClick = {
                                    if (pushingRemote) return@OutlinedButton
                                    pushingRemote = true
                                    vm.resolveAndPushToRemoteServer(
                                        onPushed = { msg ->
                                            pushingRemote = false
                                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                        },
                                        onError = { err ->
                                            pushingRemote = false
                                            Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                                        },
                                    )
                                },
                                enabled = !pushingRemote && !state.isResolving,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, InsavColors.SuccessGreen.copy(alpha = 0.55f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 12.dp)
                                    .height(42.dp),
                            ) {
                                if (pushingRemote) {
                                    CircularProgressIndicator(
                                        color = InsavColors.SuccessGreen,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    Spacer(Modifier.width(7.dp))
                                    Text("正在推送至自建服务端…", color = InsavColors.SuccessGreen, fontSize = 12.5.sp)
                                } else {
                                    Icon(
                                        imageVector = InsavIcons.Download,
                                        contentDescription = null,
                                        tint = InsavColors.SuccessGreen,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "推送到自建服务端下载（NAS / Docker 后台缓存 + NFO）",
                                        color = InsavColors.SuccessGreen,
                                        fontSize = 12.2.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }

                        StreamPanel(
                            playResult = state.playResult,
                            isResolving = state.isResolving,
                            isProbing = state.isProbing,
                            probeResults = state.probeResults,
                            resolveError = state.resolveError,
                            onResolveAndProbe = vm::resolveStreamsOnly,
                            onReprobe = vm::probeCurrentStreams,
                            onPickStream = { index ->
                                val pr = state.playResult ?: return@StreamPanel
                                vm.recordPlayHistory()
                                onPlayResult(pr, displayTitle, index)
                            },
                            onDownloadStream = { stream ->
                                vm.resolveAndDownload(
                                    preferredStream = stream,
                                    onStarted = {
                                        Toast.makeText(context, "已加入多线程下载队列", Toast.LENGTH_SHORT).show()
                                    },
                                    onError = { err ->
                                        Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                                    },
                                )
                            },
                        )
                    }

                    Spacer(Modifier.height(24.dp))
                }
            }

            // 吸底播放主操作栏
            Surface(
                color = InsavColors.BgSurface,
                border = BorderStroke(1.dp, InsavColors.BorderSubtle),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding(),
                ) {
                    state.resolveError?.let { err ->
                        Text(
                            text = "解析失败：${err.take(160)}",
                            color = InsavColors.ErrorRed,
                            fontSize = 11.5.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(InsavColors.ErrorRed.copy(alpha = 0.12f))
                                .padding(horizontal = 16.dp, vertical = 7.dp),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                    // 收藏快捷钮
                    Surface(
                        modifier = Modifier
                            .size(50.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable {
                                val added = vm.toggleFavorite()
                                Toast.makeText(
                                    context,
                                    if (added) "已加入收藏" else "已取消收藏",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            },
                        shape = RoundedCornerShape(14.dp),
                        color = if (state.isFavorite) InsavColors.PrimarySoft else InsavColors.BgElevated,
                        border = BorderStroke(
                            1.dp,
                            if (state.isFavorite) InsavColors.Primary else InsavColors.BorderHighlight,
                        ),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (state.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                contentDescription = "收藏",
                                tint = if (state.isFavorite) InsavColors.Primary else InsavColors.TextSecondary,
                            )
                        }
                    }

                    // 多线程离线缓存快捷按钮
                    val dlCompleted = existingDownload?.status == DownloadStatus.COMPLETED &&
                        existingDownload.filePath?.let { File(it).exists() } == true
                    val dlActive = existingDownload?.isActive == true
                    val dlResumable = existingDownload != null && !dlCompleted && !dlActive

                    Surface(
                        modifier = Modifier
                            .height(50.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(enabled = state.detail != null && !state.isResolving) {
                                when {
                                    dlCompleted -> existingDownload?.let { onPlayOffline(it) }
                                    dlActive -> onOpenDownloads()
                                    else -> {
                                        vm.resolveAndDownload(
                                            onStarted = {
                                                Toast.makeText(
                                                    context,
                                                    if (dlResumable) "已从断点继续下载" else "已加入多线程下载队列",
                                                    Toast.LENGTH_SHORT,
                                                ).show()
                                            },
                                            onError = { err ->
                                                Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                                            },
                                        )
                                    }
                                }
                            },
                        shape = RoundedCornerShape(14.dp),
                        color = when {
                            dlCompleted -> InsavColors.SuccessGreen.copy(alpha = 0.16f)
                            dlActive -> InsavColors.PrimarySoft
                            dlResumable -> InsavColors.VipGoldBg
                            else -> InsavColors.BgElevated
                        },
                        border = BorderStroke(
                            1.dp,
                            when {
                                dlCompleted -> InsavColors.SuccessGreen.copy(alpha = 0.55f)
                                dlActive -> InsavColors.Primary
                                dlResumable -> InsavColors.VipGold.copy(alpha = 0.6f)
                                else -> InsavColors.BorderHighlight
                            },
                        ),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = InsavIcons.Download,
                                contentDescription = "缓存下载",
                                tint = when {
                                    dlCompleted -> InsavColors.SuccessGreen
                                    dlActive -> InsavColors.PrimaryGlow
                                    dlResumable -> InsavColors.VipGold
                                    else -> InsavColors.TextPrimary
                                },
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = when {
                                    dlCompleted -> "离线播"
                                    dlActive -> "${existingDownload?.progress ?: 0}%"
                                    dlResumable && (existingDownload?.progress ?: 0) > 0 ->
                                        "继续 ${existingDownload?.progress}%"
                                    dlResumable -> "继续"
                                    else -> "缓存"
                                },
                                color = when {
                                    dlCompleted -> InsavColors.SuccessGreen
                                    dlActive -> InsavColors.PrimaryGlow
                                    dlResumable -> InsavColors.VipGold
                                    else -> InsavColors.TextPrimary
                                },
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }

                    // 渐变主播放按钮
                    val canPlay = state.detail != null && !state.isResolving
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                if (canPlay) InsavColors.PrimaryGradient
                                else Brush.horizontalGradient(listOf(InsavColors.BgElevated, InsavColors.BgElevated)),
                            )
                            .clickable(enabled = canPlay) {
                                vm.resolveAndPlay { result, title ->
                                    onPlayResult(result, title, 0)
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (state.isResolving) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(
                                    color = Color.White,
                                    strokeWidth = 2.2.dp,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = "正在解析高清流…",
                                    color = Color.White,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    tint = if (canPlay) Color.White else InsavColors.TextMuted,
                                    modifier = Modifier.size(24.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = if (state.playResult != null) "立即播放" else "解析并播放",
                                    color = if (canPlay) Color.White else InsavColors.TextMuted,
                                    fontSize = 15.5.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                }
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        text = title,
        color = InsavColors.TextMuted,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.4.sp,
    )
}

@Composable
private fun StreamPanel(
    playResult: PlayResult?,
    isResolving: Boolean,
    isProbing: Boolean,
    probeResults: Map<String, StreamProbeResult>,
    resolveError: String?,
    onResolveAndProbe: () -> Unit,
    onReprobe: () -> Unit,
    onPickStream: (Int) -> Unit,
    onDownloadStream: (PlayStream) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = InsavColors.BgSurface,
        border = BorderStroke(1.dp, InsavColors.BorderSubtle),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = InsavIcons.Bolt,
                        contentDescription = null,
                        tint = InsavColors.PrimaryGlow,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "播放线路与清晰度",
                        color = InsavColors.TextPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                TextButton(
                    onClick = if (playResult == null) onResolveAndProbe else onReprobe,
                    enabled = !isResolving && !isProbing,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    if (isResolving || isProbing) {
                        CircularProgressIndicator(
                            color = InsavColors.PrimaryGlow,
                            strokeWidth = 1.8.dp,
                            modifier = Modifier.size(13.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (isResolving) "解析中" else "测速中",
                            color = InsavColors.TextSecondary,
                            fontSize = 12.sp,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            tint = InsavColors.PrimaryGlow,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (playResult == null) "预解析测速" else "重新测速",
                            color = InsavColors.PrimaryGlow,
                            fontSize = 12.sp,
                        )
                    }
                }
            }

            if (resolveError != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "解析异常：${resolveError.take(150)}",
                    color = InsavColors.ErrorRed,
                    fontSize = 12.sp,
                )
            }

            if (playResult == null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "点击下方「解析并播放」自动选取最佳流，或点右上角「预解析测速」查看所有可用清晰度。",
                    color = InsavColors.TextMuted,
                    fontSize = 12.sp,
                )
            } else {
                Spacer(Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    playResult.streams.forEachIndexed { idx, stream ->
                        StreamOptionRow(
                            stream = stream,
                            probe = probeResults[stream.url],
                            onClick = { onPickStream(idx) },
                            onDownload = if (!WebViewIntercept.isInterceptStream(stream)) {
                                { onDownloadStream(stream) }
                            } else null,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StreamOptionRow(
    stream: PlayStream,
    probe: StreamProbeResult?,
    onClick: () -> Unit,
    onDownload: (() -> Unit)? = null,
) {
    val isWebview = WebViewIntercept.isInterceptStream(stream)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = InsavColors.BgElevated,
        border = BorderStroke(1.dp, InsavColors.BorderSubtle),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            probe == null -> InsavColors.PrimaryGlow
                            probe.reachable -> InsavColors.SuccessGreen
                            else -> InsavColors.ErrorRed
                        },
                    ),
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stream.label,
                    color = InsavColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = when {
                        isWebview -> "浏览器嗅探模式 · 自动接管原生播放"
                        stream.quality != null -> "${stream.type.uppercase()} · ${stream.quality}p"
                        else -> stream.type.uppercase()
                    },
                    color = InsavColors.TextMuted,
                    fontSize = 11.sp,
                )
            }
            if (probe != null && !isWebview) {
                Text(
                    text = if (probe.reachable) "${probe.latencyMs}ms" else "超时",
                    color = if (probe.reachable) InsavColors.SuccessGreen else InsavColors.ErrorRed,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.width(8.dp))
            }
            if (onDownload != null) {
                Surface(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onDownload),
                    shape = RoundedCornerShape(8.dp),
                    color = InsavColors.BgSurface,
                    border = BorderStroke(1.dp, InsavColors.BorderSubtle),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = InsavIcons.Download,
                            contentDescription = "下载此线路",
                            tint = InsavColors.TextSecondary,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
            }
            Icon(
                imageVector = Icons.Rounded.PlayArrow,
                contentDescription = "播放",
                tint = InsavColors.PrimaryGlow,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
