package com.insav.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.ui.PlayerView
import com.insav.app.player.LocalMediaServer
import com.insav.app.player.OkHttpMediaDataSource
import com.insav.app.player.PlaybackRouter
import com.insav.app.player.PlayerPreferences
import com.insav.app.player.PreferredPlayer
import com.insav.app.ui.theme.InsavColors
import com.insav.app.ui.theme.InsavIcons
import com.insav.app.ui.theme.InsavTheme
import com.insav.data.model.PlayResult
import com.insav.data.model.PlayStream
import com.insav.data.net.Http
import com.insav.data.net.Sites
import com.insav.data.parsers.WebViewIntercept
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlin.math.abs

/**
 * 沉浸式 Media3 / ExoPlayer 播放页：
 * - 长按任意画面触发倍速快进（默认 2.0x，支持 1.5x/2.0x/2.5x/3.0x，按住左右滑动可实时调速，松手即恢复原速）
 * - 双击左/右快退快进 10 秒、双击中间暂停/播放、单击切换控制条
 * - 支持多线路/清晰度无感切线（保留进度）、本地反代重试、一键转外部播放器、精准错误分类诊断
 */
class PlayerActivity : ComponentActivity() {

    private var player: ExoPlayer? = null
    private var playerViewRef: PlayerView? = null
    private var streams: List<PlayStream> = emptyList()
    private var videoTitle: String = ""
    private var videoSite: String = ""
    private var videoId: String = ""

    private val currentStreamIndex = mutableIntStateOf(0)
    private val currentSpeed = mutableFloatStateOf(1.0f)
    private val preferredLongPressSpeed = mutableFloatStateOf(2.0f)
    private val activeBoostSpeed = mutableFloatStateOf(2.0f)
    private val isBoosting = mutableStateOf(false)
    private val isBuffering = mutableStateOf(true)
    private val controlsVisible = mutableStateOf(true)
    private val playbackError = mutableStateOf<String?>(null)
    private val showSpeedMenu = mutableStateOf(false)
    private val showStreamMenu = mutableStateOf(false)
    private val seekHintText = mutableStateOf<String?>(null)

    private var speedBeforeBoost = 1.0f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enterImmersiveMode()

        videoTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        videoSite = intent.getStringExtra(EXTRA_SITE).orEmpty()
        videoId = intent.getStringExtra(EXTRA_VIDEO_ID).orEmpty()
        if (videoSite.isBlank() || videoId.isBlank()) {
            intent.getStringExtra(EXTRA_PLAY_RESULT_JSON)?.let { jsonStr ->
                WebViewIntercept.decodePlayResult(jsonStr)?.let { pr ->
                    if (videoSite.isBlank()) videoSite = pr.site
                    if (videoId.isBlank()) videoId = pr.id
                }
            }
        }
        preferredLongPressSpeed.floatValue = InsavApp.store.playerPreferences.value.longPressSpeed
        activeBoostSpeed.floatValue = preferredLongPressSpeed.floatValue

        streams = resolveStreamsFromIntent(intent)
        if (streams.isEmpty()) {
            Toast.makeText(this, "未找到可播放的视频流", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val initialIndex = intent.getIntExtra(EXTRA_STREAM_INDEX, 0).coerceIn(0, streams.lastIndex)
        currentStreamIndex.intValue = initialIndex

        val savedProg = InsavApp.store.getWatchProgress(videoSite, videoId)
        val resumeMs = if (savedProg != null &&
            savedProg.position > 5 &&
            (savedProg.duration <= 0 || savedProg.position < savedProg.duration - 6)
        ) {
            seekHintText.value = "已续播至 ${formatMinutesSeconds(savedProg.position)}"
            savedProg.position * 1000L
        } else 0L

        val initialStream = streams[initialIndex]
        val exoPlayer = buildExoPlayer(initialStream)
        player = exoPlayer
        prepareStream(exoPlayer, initialStream, startPositionMs = resumeMs)

        // 每 5 秒自动持久化秒级观看进度（供海报进度条、下次续播及与 Web 端同步）
        lifecycleScope.launch {
            while (isActive) {
                delay(5000L)
                persistCurrentWatchProgress()
            }
        }

        setContent {
            InsavTheme {
                PlayerOverlayScreen(
                    exoPlayer = exoPlayer,
                    title = videoTitle,
                    streams = streams,
                    selectedIndex = currentStreamIndex.intValue,
                    speed = currentSpeed.floatValue,
                    preferredLongPressSpeed = preferredLongPressSpeed.floatValue,
                    activeBoostSpeed = activeBoostSpeed.floatValue,
                    boosting = isBoosting.value,
                    buffering = isBuffering.value,
                    controlsVisible = controlsVisible.value,
                    errorMessage = playbackError.value,
                    seekHintText = seekHintText.value,
                    showSpeedMenu = showSpeedMenu.value,
                    showStreamMenu = showStreamMenu.value,
                    onPlayerViewBound = { playerViewRef = it },
                    onBack = { finish() },
                    onControlsVisibilityChanged = { visible ->
                        controlsVisible.value = visible
                        if (!visible) {
                            showSpeedMenu.value = false
                            showStreamMenu.value = false
                        }
                    },
                    onToggleControls = { toggleControllerVisibility() },
                    onLongPressStart = { startSpeedBoost() },
                    onLongPressSlideSpeed = { newBoostSpeed -> updateBoostSpeed(newBoostSpeed) },
                    onLongPressEnd = { endSpeedBoost() },
                    onDoubleTapSeek = { deltaMs -> handleDoubleTapAction(deltaMs) },
                    onToggleSpeedMenu = {
                        showStreamMenu.value = false
                        showSpeedMenu.value = !showSpeedMenu.value
                    },
                    onToggleStreamMenu = {
                        showSpeedMenu.value = false
                        showStreamMenu.value = !showStreamMenu.value
                    },
                    onSelectSpeed = { targetSpeed ->
                        currentSpeed.floatValue = targetSpeed
                        speedBeforeBoost = targetSpeed
                        if (!isBoosting.value) {
                            player?.setPlaybackSpeed(targetSpeed)
                        }
                        showSpeedMenu.value = false
                    },
                    onSelectLongPressSpeed = { targetBoost ->
                        preferredLongPressSpeed.floatValue = targetBoost
                        val oldPrefs = InsavApp.store.playerPreferences.value
                        InsavApp.store.savePlayerPreferences(oldPrefs.copy(longPressSpeed = targetBoost))
                        Toast.makeText(this, "长按倍速已设为 ${targetBoost}x", Toast.LENGTH_SHORT).show()
                    },
                    onSelectStream = { index ->
                        showStreamMenu.value = false
                        switchStream(index)
                    },
                    onOpenExternal = {
                        val stream = streams.getOrNull(currentStreamIndex.intValue) ?: return@PlayerOverlayScreen
                        player?.pause()
                        PlaybackRouter.playDirectStream(
                            context = this,
                            stream = stream,
                            title = videoTitle,
                            overridePlayer = PreferredPlayer.SYSTEM,
                        )
                    },
                    onRetry = {
                        val pos = player?.currentPosition?.coerceAtLeast(0L) ?: 0L
                        switchStream(currentStreamIndex.intValue, resumePos = pos)
                    },
                    onRetryViaLocalServer = {
                        val stream = streams.getOrNull(currentStreamIndex.intValue) ?: return@PlayerOverlayScreen
                        val pos = player?.currentPosition?.coerceAtLeast(0L) ?: 0L
                        val headers = InsavApp.repo.headersForStream(stream)
                        val isHls = stream.type != "mp4" && !stream.url.contains(".mp4", ignoreCase = true)
                        val localUrl = LocalMediaServer.register(stream.url, headers, isHls = isHls)
                        val proxiedStream = stream.copy(url = localUrl, referer = null, headers = emptyMap())
                        player?.let { prepareStream(it, proxiedStream, pos) }
                    },
                    onSwitchNextStream = {
                        if (streams.size > 1) {
                            val nextIdx = (currentStreamIndex.intValue + 1) % streams.size
                            switchStream(nextIdx)
                        }
                    },
                    onClearSeekHint = { seekHintText.value = null },
                )
            }
        }
    }

    private fun resolveStreamsFromIntent(intent: Intent): List<PlayStream> {
        val resultJson = intent.getStringExtra(EXTRA_PLAY_RESULT_JSON)
        if (!resultJson.isNullOrBlank()) {
            val decoded = WebViewIntercept.decodePlayResult(resultJson)
            if (decoded != null) {
                val playable = decoded.streams.filter {
                    (it.url.startsWith("http") || it.url.startsWith("file://") || it.url.startsWith("content://")) &&
                        !WebViewIntercept.isInterceptStream(it)
                }
                if (playable.isNotEmpty()) return playable
            }
        }
        val directUrl = intent.getStringExtra(EXTRA_URL)
        if (!directUrl.isNullOrBlank()) {
            val type = intent.getStringExtra(EXTRA_TYPE) ?: "hls"
            val label = intent.getStringExtra(EXTRA_LABEL) ?: if (type == "mp4") "MP4" else "HLS"
            val referer = intent.getStringExtra(EXTRA_REFERER)
            return listOf(PlayStream(label = label, url = directUrl, type = type, referer = referer))
        }
        return emptyList()
    }

    @OptIn(UnstableApi::class)
    private fun createDataSourceFactory(stream: PlayStream): DataSource.Factory {
        val explicitReferer = intent.getStringExtra(EXTRA_REFERER).orEmpty()
        val mergedHeaders = buildMap {
            putAll(InsavApp.repo.headersForStream(stream))
            if (explicitReferer.isNotBlank() && !containsKey("Referer")) {
                put("Referer", explicitReferer)
                if (explicitReferer.startsWith("http")) {
                    put("Origin", explicitReferer.trimEnd('/'))
                }
            }
        }
        val httpFactory = OkHttpMediaDataSource.Factory(
            userAgent = Http.userAgent.ifBlank { Sites.APPLE_UA },
            defaultHeaders = mergedHeaders,
        )
        // 支持本地 file:// / content:// 离线视频与远程 http(s):// 统一加载
        return DefaultDataSource.Factory(this, httpFactory)
    }

    @OptIn(UnstableApi::class)
    private fun buildExoPlayer(stream: PlayStream): ExoPlayer {
        val factory = DefaultMediaSourceFactory(createDataSourceFactory(stream))
        return ExoPlayer.Builder(this)
            .setMediaSourceFactory(factory)
            .build()
            .apply {
                addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        isBuffering.value = playbackState == Player.STATE_BUFFERING
                        if (playbackState == Player.STATE_READY) {
                            playbackError.value = null
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        isBuffering.value = false
                        playbackError.value = diagnosePlaybackError(error)
                    }
                })
            }
    }

    /** 对齐 iOS `PlayFailure` 精确错误分类文案 */
    private fun diagnosePlaybackError(error: PlaybackException): String {
        val cause = error.cause
        return when (cause) {
            is HttpDataSource.InvalidResponseCodeException -> when (cause.responseCode) {
                403, 410 -> "播放地址已过期或被防盗链拒绝 (HTTP ${cause.responseCode})，可尝试「本地反代重试」或返回重新解析"
                404 -> "片源分片不存在 (HTTP 404)，该视频可能已下架"
                else -> "服务器返回异常状态 HTTP ${cause.responseCode}"
            }
            else -> {
                val root = findRootCause(error)
                when (root) {
                    is UnknownHostException -> "域名解析失败，请检查网络连接或手动代理设置"
                    is SSLException -> "安全连接失败（TLS 干扰或代理证书异常），请检查网络/代理"
                    is SocketTimeoutException -> "线路连接超时，可切换备用清晰度或检查代理"
                    else -> error.localizedMessage ?: "播放失败 (${error.errorCodeName})"
                }
            }
        }
    }

    private fun findRootCause(t: Throwable): Throwable {
        var cur: Throwable = t
        while (cur.cause != null && cur.cause !== cur) {
            cur = cur.cause!!
        }
        return cur
    }

    @OptIn(UnstableApi::class)
    private fun prepareStream(exoPlayer: ExoPlayer, stream: PlayStream, startPositionMs: Long) {
        playbackError.value = null
        isBuffering.value = true
        val isLocalFile = stream.url.startsWith("file://") || stream.url.startsWith("content://")
        val isProgressive = isLocalFile ||
            stream.type == "mp4" ||
            stream.type == "mp2t" ||
            stream.url.contains(".mp4", ignoreCase = true) ||
            stream.url.endsWith(".ts", ignoreCase = true)

        val mediaItem = if (isProgressive) {
            MediaItem.fromUri(stream.url)
        } else {
            MediaItem.Builder()
                .setUri(stream.url)
                .setMimeType(MimeTypes.APPLICATION_M3U8)
                .build()
        }
        val extractorsFactory = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
        val mediaSource = DefaultMediaSourceFactory(createDataSourceFactory(stream), extractorsFactory)
            .createMediaSource(mediaItem)
        exoPlayer.setMediaSource(mediaSource, startPositionMs)
        exoPlayer.setPlaybackSpeed(currentSpeed.floatValue)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }

    private fun switchStream(targetIndex: Int, resumePos: Long? = null) {
        val exoPlayer = player ?: return
        val safeIdx = targetIndex.coerceIn(0, streams.lastIndex)
        val savedPos = resumePos ?: exoPlayer.currentPosition.coerceAtLeast(0L)
        currentStreamIndex.intValue = safeIdx
        prepareStream(exoPlayer, streams[safeIdx], startPositionMs = savedPos)
    }

    @OptIn(UnstableApi::class)
    private fun toggleControllerVisibility() {
        val view = playerViewRef ?: return
        if (playbackError.value != null) return
        if (view.isControllerFullyVisible) {
            view.hideController()
        } else {
            view.showController()
        }
    }

    private fun startSpeedBoost() {
        if (isBoosting.value) return
        val exoPlayer = player ?: return
        isBoosting.value = true
        speedBeforeBoost = currentSpeed.floatValue
        val boost = preferredLongPressSpeed.floatValue
        activeBoostSpeed.floatValue = boost
        exoPlayer.setPlaybackSpeed(boost)
    }

    private fun updateBoostSpeed(newBoostSpeed: Float) {
        if (!isBoosting.value) return
        if (activeBoostSpeed.floatValue == newBoostSpeed) return
        activeBoostSpeed.floatValue = newBoostSpeed
        player?.setPlaybackSpeed(newBoostSpeed)
    }

    private fun endSpeedBoost() {
        if (!isBoosting.value) return
        isBoosting.value = false
        player?.setPlaybackSpeed(speedBeforeBoost)
    }

    private fun handleDoubleTapAction(deltaMs: Long) {
        val exoPlayer = player ?: return
        if (deltaMs == 0L) {
            if (exoPlayer.isPlaying) {
                exoPlayer.pause()
                seekHintText.value = "已暂停"
            } else {
                exoPlayer.play()
                seekHintText.value = "继续播放"
            }
        } else {
            val dur = exoPlayer.duration
            val rawTarget = exoPlayer.currentPosition + deltaMs
            val target = if (dur > 0) rawTarget.coerceIn(0L, dur) else rawTarget.coerceAtLeast(0L)
            exoPlayer.seekTo(target)
            seekHintText.value = if (deltaMs > 0) "+${deltaMs / 1000}s 快进" else "${deltaMs / 1000}s 快退"
        }
    }

    private fun enterImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enterImmersiveMode()
    }

    private fun formatMinutesSeconds(sec: Int): String {
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
    }

    private fun persistCurrentWatchProgress() {
        val p = player ?: return
        if (videoSite.isBlank() || videoId.isBlank() || videoSite == "direct") return
        val posSec = (p.currentPosition / 1000L).toInt()
        val durSec = if (p.duration > 0L) (p.duration / 1000L).toInt() else 0
        if (posSec > 2) {
            InsavApp.store.updateWatchProgress(videoSite, videoId, posSec, durSec)
        }
    }

    override fun onStop() {
        super.onStop()
        persistCurrentWatchProgress()
        endSpeedBoost()
        player?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        playerViewRef?.player = null
        playerViewRef = null
        player?.release()
        player = null
    }

    companion object {
        private const val EXTRA_PLAY_RESULT_JSON = "play_result_json"
        private const val EXTRA_STREAM_INDEX = "stream_index"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_URL = "url"
        private const val EXTRA_TYPE = "type"
        private const val EXTRA_LABEL = "label"
        private const val EXTRA_REFERER = "referer"
        private const val EXTRA_SITE = "site"
        private const val EXTRA_VIDEO_ID = "video_id"

        fun start(
            context: Context,
            playResult: PlayResult,
            title: String = "",
            streamIndex: Int = 0,
        ) {
            val json = WebViewIntercept.encodePlayResult(playResult)
            context.startActivity(Intent(context, PlayerActivity::class.java).apply {
                putExtra(EXTRA_PLAY_RESULT_JSON, json)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_STREAM_INDEX, streamIndex)
                putExtra(EXTRA_SITE, playResult.site)
                putExtra(EXTRA_VIDEO_ID, playResult.id)
            })
        }

        fun startDirect(
            context: Context,
            url: String,
            type: String = "hls",
            title: String = "",
            referer: String = "",
            label: String = "HLS",
            site: String = "",
            videoId: String = "",
        ) {
            context.startActivity(Intent(context, PlayerActivity::class.java).apply {
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_TYPE, type)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_REFERER, referer)
                putExtra(EXTRA_LABEL, label)
                putExtra(EXTRA_SITE, site)
                putExtra(EXTRA_VIDEO_ID, videoId)
            })
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun PlayerOverlayScreen(
    exoPlayer: ExoPlayer,
    title: String,
    streams: List<PlayStream>,
    selectedIndex: Int,
    speed: Float,
    preferredLongPressSpeed: Float,
    activeBoostSpeed: Float,
    boosting: Boolean,
    buffering: Boolean,
    controlsVisible: Boolean,
    errorMessage: String?,
    seekHintText: String?,
    showSpeedMenu: Boolean,
    showStreamMenu: Boolean,
    onPlayerViewBound: (PlayerView) -> Unit,
    onBack: () -> Unit,
    onControlsVisibilityChanged: (Boolean) -> Unit,
    onToggleControls: () -> Unit,
    onLongPressStart: () -> Unit,
    onLongPressSlideSpeed: (Float) -> Unit,
    onLongPressEnd: () -> Unit,
    onDoubleTapSeek: (Long) -> Unit,
    onToggleSpeedMenu: () -> Unit,
    onToggleStreamMenu: () -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onSelectLongPressSpeed: (Float) -> Unit,
    onSelectStream: (Int) -> Unit,
    onOpenExternal: () -> Unit,
    onRetry: () -> Unit,
    onRetryViaLocalServer: () -> Unit,
    onSwitchNextStream: () -> Unit,
    onClearSeekHint: () -> Unit,
) {
    val speedOptions = remember { listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f) }
    val boostOptions = remember { PlayerPreferences.LONG_PRESS_SPEED_OPTIONS }
    val currentLabel = streams.getOrNull(selectedIndex)?.label ?: "默认"
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    var gestureBoxSize by remember { mutableStateOf(IntSize.Zero) }

    // 双击提示自动淡出
    LaunchedEffect(seekHintText) {
        if (seekHintText != null) {
            delay(850)
            onClearSeekHint()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        // 底层 ExoPlayer PlayerView
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = exoPlayer
                    useController = true
                    controllerShowTimeoutMs = 3500
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    setControllerVisibilityListener(
                        PlayerView.ControllerVisibilityListener { visibility ->
                            onControlsVisibilityChanged(visibility == View.VISIBLE)
                        },
                    )
                    onPlayerViewBound(this)
                }
            },
            update = { view ->
                val hasError = errorMessage != null
                if (hasError) {
                    view.hideController()
                    view.useController = false
                } else if (!view.useController) {
                    view.useController = true
                }
            },
        )

        // 智能手势层：精准响应长按倍速（支持按住左右滑动调速）、双击快进退/暂停、单击切控制条
        // 控制条显示时自动留出顶部栏和底部进度条交互区，绝不抢占原生控件
        if (errorMessage == null) {
            val touchSlopPx = with(density) { 18.dp.toPx() }
            val stepPx = with(density) { 80.dp.toPx() }
            var lastTapTime by remember { mutableLongStateOf(0L) }
            var lastTapX by remember { mutableFloatStateOf(0f) }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(
                        top = if (controlsVisible) 70.dp else 0.dp,
                        bottom = if (controlsVisible) 96.dp else 0.dp,
                    )
                    .onSizeChanged { gestureBoxSize = it }
                    .pointerInput(preferredLongPressSpeed) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val downPos = down.position
                            var longPressed = false
                            var movedTooMuchBeforeLongPress = false
                            var baseBoostIdx = boostOptions.indexOf(preferredLongPressSpeed).coerceAtLeast(1)
                            var currentBoostIdx = baseBoostIdx

                            try {
                                // 在 280ms 窗口内观察是快速抬起（点击）还是持续按住（长按倍速）
                                val liftedBeforeTimeout = withTimeoutOrNull(280L) {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id }
                                            ?: event.changes.firstOrNull()
                                            ?: return@withTimeoutOrNull true
                                        if (!change.pressed) {
                                            return@withTimeoutOrNull true
                                        }
                                        val dx = change.position.x - downPos.x
                                        val dy = change.position.y - downPos.y
                                        if (abs(dx) > touchSlopPx || abs(dy) > touchSlopPx) {
                                            movedTooMuchBeforeLongPress = true
                                        }
                                    }
                                    @Suppress("UNREACHABLE_CODE")
                                    false
                                }

                                if (liftedBeforeTimeout == true) {
                                    // 短按：区分单击与双击
                                    if (!movedTooMuchBeforeLongPress) {
                                        val now = System.currentTimeMillis()
                                        if (now - lastTapTime <= 280L && abs(downPos.x - lastTapX) < size.width * 0.25f) {
                                            lastTapTime = 0L
                                            val width = gestureBoxSize.width.coerceAtLeast(1)
                                            val delta = when {
                                                downPos.x < width * 0.33f -> -10_000L
                                                downPos.x > width * 0.67f -> 10_000L
                                                else -> 0L
                                            }
                                            onDoubleTapSeek(delta)
                                        } else {
                                            lastTapTime = now
                                            lastTapX = downPos.x
                                            onToggleControls()
                                        }
                                    }
                                } else if (!movedTooMuchBeforeLongPress) {
                                    // 触发长按倍速！
                                    longPressed = true
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onLongPressStart()

                                    // 持续跟踪直到松手；按住同时左右滑动可实时在 1.5x / 2.0x / 2.5x / 3.0x 间切速
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id }
                                            ?: event.changes.firstOrNull()
                                            ?: break
                                        change.consume()
                                        if (!change.pressed) break

                                        val deltaX = change.position.x - downPos.x
                                        val stepDelta = (deltaX / stepPx).toInt()
                                        val targetIdx = (baseBoostIdx + stepDelta).coerceIn(0, boostOptions.lastIndex)
                                        if (targetIdx != currentBoostIdx) {
                                            currentBoostIdx = targetIdx
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onLongPressSlideSpeed(boostOptions[targetIdx])
                                        }
                                    }
                                }
                            } finally {
                                if (longPressed) {
                                    onLongPressEnd()
                                }
                            }
                        }
                    },
            )
        }

        // 顶栏（随控制条淡入淡出）
        AnimatedVisibility(
            visible = (controlsVisible || errorMessage != null) && !boosting,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color(0xD9000000), Color.Transparent),
                        ),
                    )
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(Color(0x55000000)),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "返回",
                        tint = Color.White,
                    )
                }

                Spacer(Modifier.width(12.dp))

                Text(
                    text = title.ifBlank { "正在播放" },
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )

                Spacer(Modifier.width(10.dp))

                // 多线路/清晰度切换胶囊
                if (streams.size > 1) {
                    PlayerPillButton(
                        text = currentLabel,
                        active = showStreamMenu,
                        onClick = onToggleStreamMenu,
                    )
                    Spacer(Modifier.width(8.dp))
                }

                // 倍速与长按倍速配置胶囊
                PlayerPillButton(
                    text = if (speed == 1.0f) "倍速" else "${speed}x",
                    active = showSpeedMenu || speed != 1.0f,
                    onClick = onToggleSpeedMenu,
                )

                Spacer(Modifier.width(8.dp))

                // 外部播放器接力按钮
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(onClick = onOpenExternal),
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0x73000000),
                    border = BorderStroke(1.dp, Color(0x44FFFFFF)),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = "外部播放器",
                            tint = Color.White,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("外播", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // 长按倍速顶部居中脉冲胶囊
        AnimatedVisibility(
            visible = boosting,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 22.dp),
        ) {
            SpeedBoostPill(activeBoostSpeed = activeBoostSpeed)
        }

        // 双击快进/快退/暂停轻提示胶囊
        AnimatedVisibility(
            visible = seekHintText != null && !boosting,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 72.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = Color(0xCC12121B),
                border = BorderStroke(1.dp, InsavColors.BorderHighlight),
            ) {
                Text(
                    text = seekHintText.orEmpty(),
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 7.dp),
                )
            }
        }

        // 缓冲加载指示器
        if (buffering && errorMessage == null) {
            Surface(
                modifier = Modifier.align(Alignment.Center),
                shape = RoundedCornerShape(16.dp),
                color = Color(0xAA09090E),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        color = InsavColors.Primary,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text("正在缓冲…", color = Color.White, fontSize = 13.sp)
                }
            }
        }

        // 倍速 + 长按倍速配置浮层
        AnimatedVisibility(
            visible = showSpeedMenu,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 60.dp, end = 16.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = Color(0xF014141F),
                border = BorderStroke(1.dp, InsavColors.BorderHighlight),
                modifier = Modifier.width(214.dp),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = "常规播放倍速",
                        color = InsavColors.TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        speedOptions.forEach { option ->
                            val selected = option == speed
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onSelectSpeed(option) },
                                shape = RoundedCornerShape(8.dp),
                                color = if (selected) InsavColors.Primary else InsavColors.BgElevated,
                            ) {
                                Box(
                                    modifier = Modifier.padding(vertical = 7.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "${option}x",
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(color = InsavColors.BorderSubtle)
                    Spacer(Modifier.height(10.dp))

                    Text(
                        text = "长按画面倍速（按住左右滑可实时调）",
                        color = InsavColors.TextMuted,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        boostOptions.forEach { boostOpt ->
                            val selected = boostOpt == preferredLongPressSpeed
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onSelectLongPressSpeed(boostOpt) },
                                shape = RoundedCornerShape(8.dp),
                                color = if (selected) InsavColors.PrimarySoft else InsavColors.BgElevated,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) InsavColors.PrimaryGlow else InsavColors.BorderSubtle,
                                ),
                            ) {
                                Box(
                                    modifier = Modifier.padding(vertical = 7.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "${boostOpt}x",
                                        color = if (selected) InsavColors.PrimaryGlow else Color.White,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 线路 / 清晰度选择浮层
        AnimatedVisibility(
            visible = showStreamMenu,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 60.dp, end = 92.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = Color(0xEA14141F),
                border = BorderStroke(1.dp, InsavColors.BorderHighlight),
                modifier = Modifier.widthIn(min = 176.dp, max = 250.dp),
            ) {
                Column(modifier = Modifier.padding(vertical = 6.dp)) {
                    streams.forEachIndexed { idx, stream ->
                        val selected = idx == selectedIndex
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectStream(idx) }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stream.label,
                                color = if (selected) InsavColors.PrimaryGlow else Color.White,
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (selected) {
                                Spacer(Modifier.width(8.dp))
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = InsavColors.PrimaryGlow,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 播放错误恢复面板
        if (errorMessage != null) {
            Surface(
                modifier = Modifier
                    .align(Alignment.Center)
                    .widthIn(max = 420.dp)
                    .padding(24.dp),
                shape = RoundedCornerShape(18.dp),
                color = Color(0xF214141F),
                border = BorderStroke(1.dp, InsavColors.ErrorRed.copy(alpha = 0.5f)),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = null,
                        tint = InsavColors.ErrorRed,
                        modifier = Modifier.size(30.dp),
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "视频流加载失败",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = errorMessage.take(180),
                        color = InsavColors.TextSecondary,
                        fontSize = 12.sp,
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onRetry,
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = InsavColors.Primary),
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("重试", fontSize = 12.5.sp)
                        }
                        OutlinedButton(
                            onClick = onRetryViaLocalServer,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, InsavColors.Primary.copy(alpha = 0.6f)),
                        ) {
                            Text("本地反代重试", color = InsavColors.PrimaryGlow, fontSize = 12.5.sp)
                        }
                        if (streams.size > 1) {
                            OutlinedButton(
                                onClick = onSwitchNextStream,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, InsavColors.BorderHighlight),
                            ) {
                                Text("切线", color = Color.White, fontSize = 12.5.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SpeedBoostPill(activeBoostSpeed: Float) {
    val transition = rememberInfiniteTransition(label = "boostArrows")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 3f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 750, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "arrowPhase",
    )

    Surface(
        shape = RoundedCornerShape(999.dp),
        color = Color(0xD912121B),
        border = BorderStroke(1.dp, InsavColors.Primary.copy(alpha = 0.8f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = InsavIcons.Bolt,
                contentDescription = null,
                tint = InsavColors.PrimaryGlow,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(5.dp))
            Row {
                repeat(3) { idx ->
                    val alpha = if (phase.toInt() == idx) 1f else 0.35f
                    Text(
                        text = "›",
                        color = InsavColors.PrimaryGlow,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.alpha(alpha),
                    )
                }
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = "${activeBoostSpeed}x 倍速快进中",
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "左右滑调速",
                color = InsavColors.TextMuted,
                fontSize = 11.sp,
            )
        }
    }
}

@Composable
private fun PlayerPillButton(
    text: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(999.dp),
        color = if (active) InsavColors.Primary.copy(alpha = 0.28f) else Color(0x73000000),
        border = BorderStroke(
            width = 1.dp,
            color = if (active) InsavColors.PrimaryGlow else Color(0x44FFFFFF),
        ),
    ) {
        Text(
            text = text,
            color = if (active) InsavColors.PrimaryGlow else Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}
