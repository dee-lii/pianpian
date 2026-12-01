package com.insav.app.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import com.insav.app.InsavApp
import com.insav.app.ui.theme.InsavColors
import com.insav.app.ui.theme.InsavIcons
import com.insav.data.model.JavCode
import com.insav.data.model.VideoCard

/**
 * 骨架屏流光画笔
 */
@Composable
fun shimmerBrush(): Brush {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val translate by transition.animateFloat(
        initialValue = -300f,
        targetValue = 900f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1250, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "shimmerOffset",
    )
    return Brush.linearGradient(
        colors = listOf(
            Color(0xFF171722),
            Color(0xFF252536),
            Color(0xFF171722),
        ),
        start = Offset(translate, 0f),
        end = Offset(translate + 320f, 180f),
    )
}

/**
 * 视频卡片骨架占位
 */
@Composable
fun VideoCardSkeleton(modifier: Modifier = Modifier) {
    val brush = shimmerBrush()
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = InsavColors.BgSurface,
        border = BorderStroke(1.dp, InsavColors.BorderSubtle),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1.52f)
                    .background(brush),
            )
            Column(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.92f)
                        .height(13.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(brush),
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.58f)
                        .height(13.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(brush),
                )
            }
        }
    }
}

/**
 * 影院级视频海报卡片
 */
@Composable
fun VideoPosterCard(
    card: VideoCard,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showSiteBadge: Boolean = false,
    subtitleNote: String? = null,
) {
    val context = LocalContext.current
    val progressMap by InsavApp.store.watchProgress.collectAsStateWithLifecycle()
    val watchProg = progressMap["${card.site}:${card.id}"]
    val progressRatio = if (watchProg != null && watchProg.duration > 10) {
        (watchProg.position.toFloat() / watchProg.duration.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val javCode = remember(card.id, card.title) {
        JavCode.parse(card.id)?.full ?: JavCode.parse(card.title)?.full
    }
    val siteAccent = InsavColors.siteAccent(card.site)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = InsavColors.BgSurface,
        border = BorderStroke(1.dp, InsavColors.BorderSubtle),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1.52f)
                    .background(InsavColors.BgElevated),
            ) {
                if (!card.cover.isNullOrBlank()) {
                    val imageRequest = remember(card.cover) {
                        ImageRequest.Builder(context)
                            .data(card.cover)
                            .crossfade(220)
                            .build()
                    }
                    SubcomposeAsyncImage(
                        model = imageRequest,
                        contentDescription = card.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        loading = {
                            Box(Modifier.fillMaxSize().background(shimmerBrush()))
                        },
                        error = {
                            PosterPlaceholder(siteAccent)
                        },
                    )
                } else {
                    PosterPlaceholder(siteAccent)
                }

                // 底部渐变遮罩，让角标清晰易读
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .align(Alignment.BottomCenter)
                        .background(InsavColors.ScrimBottom),
                )

                // 左上角：聚合/片库场景下的站点徽章
                if (showSiteBadge) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(7.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(siteAccent.copy(alpha = 0.88f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = InsavColors.siteDisplayName(card.site),
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = 12.sp,
                        )
                    }
                }

                // 右上角：VIP 标识
                if (card.isPremium) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(7.dp),
                        shape = RoundedCornerShape(6.dp),
                        color = InsavColors.VipGoldBg,
                        border = BorderStroke(0.8.dp, InsavColors.VipGold.copy(alpha = 0.7f)),
                    ) {
                        Text(
                            text = "VIP",
                            color = InsavColors.VipGold,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }

                // 左下角：自动识别的番号微章
                if (javCode != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(7.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xB809090E))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = javCode,
                            color = InsavColors.PrimaryGlow,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.3.sp,
                        )
                    }
                }

                // 右下角：时长胶囊
                card.duration?.takeIf { it.isNotBlank() }?.let { duration ->
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(7.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xC209090E))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = duration,
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }

                // 底部红色观看进度条（断点续播提示）
                if (progressRatio > 0.01f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .align(Alignment.BottomStart)
                            .background(Color(0x44FFFFFF)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(progressRatio)
                                .background(InsavColors.Primary),
                        )
                    }
                }
            }

            // 标题区：固定两行高度确保双列对齐整齐
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 9.dp),
            ) {
                Text(
                    text = card.title.ifBlank { card.id },
                    color = InsavColors.TextPrimary,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontSize = 12.8.sp,
                        lineHeight = 17.5.sp,
                    ),
                    maxLines = 2,
                    minLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitleNote.isNullOrBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = subtitleNote,
                        color = InsavColors.TextMuted,
                        fontSize = 10.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun PosterPlaceholder(accent: Color) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    colors = listOf(InsavColors.BgElevated, accent.copy(alpha = 0.14f)),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(Color(0x33FFFFFF)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.PlayArrow,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.65f),
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

/**
 * 智能错误状态面板（支持识别 Cloudflare 安全验证并引导一键过盾）
 */
@Composable
fun StateErrorCard(
    message: String,
    isCloudflare: Boolean,
    onRetry: () -> Unit,
    onCloudflareVerify: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = InsavColors.BgSurface,
            border = BorderStroke(
                1.dp,
                if (isCloudflare) InsavColors.WarningAmber.copy(alpha = 0.4f) else InsavColors.BorderSubtle,
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(
                            if (isCloudflare) InsavColors.WarningAmber.copy(alpha = 0.14f)
                            else InsavColors.ErrorRed.copy(alpha = 0.14f),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isCloudflare) InsavIcons.Shield else Icons.Rounded.Warning,
                        contentDescription = null,
                        tint = if (isCloudflare) InsavColors.WarningAmber else InsavColors.ErrorRed,
                        modifier = Modifier.size(28.dp),
                    )
                }

                Spacer(Modifier.height(14.dp))

                Text(
                    text = if (isCloudflare) "需要 Cloudflare 安全验证" else "内容加载失败",
                    color = InsavColors.TextPrimary,
                    style = MaterialTheme.typography.titleMedium,
                )

                Spacer(Modifier.height(6.dp))

                Text(
                    text = if (isCloudflare) {
                        "该站点开启了人机验证，完成一次浏览器验证后即可自动同步通行凭证并直连访问。"
                    } else {
                        message.take(180)
                    },
                    color = InsavColors.TextSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                )

                Spacer(Modifier.height(20.dp))

                if (isCloudflare && onCloudflareVerify != null) {
                    Button(
                        onClick = onCloudflareVerify,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = InsavColors.Primary),
                        modifier = Modifier.fillMaxWidth().height(46.dp),
                    ) {
                        Icon(
                            imageVector = InsavIcons.Shield,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("立即进行安全验证", fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = onRetry,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, InsavColors.BorderHighlight),
                        modifier = Modifier.fillMaxWidth().height(42.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            tint = InsavColors.TextSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("直接重试", color = InsavColors.TextSecondary)
                    }
                } else {
                    Button(
                        onClick = onRetry,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = InsavColors.Primary),
                        modifier = Modifier.height(44.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("重新加载", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

/**
 * 优雅空状态视图
 */
@Composable
fun StateEmptyView(
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = title,
            color = InsavColors.TextPrimary,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = subtitle,
            color = InsavColors.TextMuted,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
        )
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            Spacer(Modifier.height(18.dp))
            OutlinedButton(
                onClick = onAction,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, InsavColors.Primary.copy(alpha = 0.6f)),
            ) {
                Text(actionLabel, color = InsavColors.PrimaryGlow)
            }
        }
    }
}
