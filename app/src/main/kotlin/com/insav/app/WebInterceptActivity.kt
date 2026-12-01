package com.insav.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.insav.app.player.PlaybackRouter
import com.insav.app.ui.theme.InsavColors
import com.insav.app.ui.theme.InsavTheme
import com.insav.data.model.PlayStream
import com.insav.data.net.Http
import com.insav.data.net.Sites
import com.insav.data.parsers.WebViewIntercept
import kotlinx.coroutines.delay
import java.net.URI

/**
 * WebView 拦截嗅探页（Perverzija vt 流 / GetAV embed 流）：
 * 加载嵌入播放页，拦截 WebView 发出的真实 .m3u8 流地址后，
 * 立即停止加载并移交给 PlayerActivity 进行全屏原生播放。
 */
class WebInterceptActivity : ComponentActivity() {

    private var webViewRef: WebView? = null
    @Volatile
    private var intercepted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enterImmersiveMode()

        val embedUrl = intent.getStringExtra(EXTRA_URL)
        if (embedUrl.isNullOrBlank()) {
            finish()
            return
        }
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val referer = intent.getStringExtra(EXTRA_REFERER).orEmpty()
        val allowedHost = runCatching { URI(embedUrl).host }.getOrNull().orEmpty()

        setContent {
            InsavTheme {
                WebInterceptScreen(
                    embedUrl = embedUrl,
                    title = title,
                    allowedHost = allowedHost,
                    onBack = { finish() },
                    onWebViewReady = { webViewRef = it },
                    onStreamCaptured = { streamUrl ->
                        if (!intercepted) {
                            intercepted = true
                            runOnUiThread {
                                webViewRef?.stopLoading()
                                val finalReferer = referer.ifBlank { InsavApp.repo.refererFor(streamUrl) }
                                val capturedStream = PlayStream(
                                    label = "嗅探高清",
                                    url = streamUrl,
                                    type = if (streamUrl.contains(".mp4", ignoreCase = true)) "mp4" else "hls",
                                    referer = finalReferer,
                                    headers = if (finalReferer.isNotBlank()) mapOf("Referer" to finalReferer) else emptyMap(),
                                )
                                PlaybackRouter.playDirectStream(
                                    context = this,
                                    stream = capturedStream,
                                    title = title,
                                )
                                finish()
                            }
                        }
                    },
                )
            }
        }
    }

    private fun enterImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onDestroy() {
        webViewRef?.stopLoading()
        webViewRef?.destroy()
        webViewRef = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_URL = "url"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_REFERER = "referer"

        fun start(
            context: Context,
            embedUrl: String?,
            title: String = "",
            referer: String = "",
        ) {
            if (embedUrl.isNullOrBlank()) return
            context.startActivity(Intent(context, WebInterceptActivity::class.java).apply {
                putExtra(EXTRA_URL, embedUrl)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_REFERER, referer)
            })
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun WebInterceptScreen(
    embedUrl: String,
    title: String,
    allowedHost: String,
    onBack: () -> Unit,
    onWebViewReady: (WebView) -> Unit,
    onStreamCaptured: (String) -> Unit,
) {
    var statusText by remember { mutableStateOf("正在解析播放流，请稍候…") }
    var timedOut by remember { mutableStateOf(false) }
    var webView by remember { mutableStateOf<WebView?>(null) }

    // 协程定时器，随页面销毁自动取消，无 Handler 泄漏风险
    LaunchedEffect(embedUrl) {
        delay(12_000)
        timedOut = true
        statusText = "如未自动起播，请点击画面中的播放按钮"
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.mediaPlaybackRequiresUserGesture = false
                    settings.domStorageEnabled = true
                    settings.userAgentString = Http.userAgent.ifBlank { Sites.APPLE_UA }
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    setBackgroundColor(android.graphics.Color.BLACK)

                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(
                            view: WebView,
                            request: WebResourceRequest,
                        ): WebResourceResponse? {
                            val url = request.url.toString()
                            if (url.startsWith("http") && WebViewIntercept.isStreamUrl(url)) {
                                onStreamCaptured(url)
                            }
                            return null
                        }

                        override fun shouldOverrideUrlLoading(
                            view: WebView,
                            request: WebResourceRequest,
                        ): Boolean {
                            val host = request.url.host ?: return true
                            // 拦截广告外跳，仅允许目标播放源域
                            return host != allowedHost &&
                                !host.contains("xtremestream", ignoreCase = true) &&
                                !host.contains("getav", ignoreCase = true) &&
                                !host.contains("upload18", ignoreCase = true)
                        }
                    }

                    loadUrl(embedUrl)
                    webView = this
                    onWebViewReady(this)
                }
            },
        )

        // 顶部精简悬浮操作条
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(Color(0x9909090E)),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = Color.White,
                )
            }

            Spacer(Modifier.width(10.dp))

            Surface(
                shape = RoundedCornerShape(999.dp),
                color = Color(0xB309090E),
                modifier = Modifier.weight(1f, fill = false),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!timedOut) {
                        CircularProgressIndicator(
                            color = InsavColors.Primary,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        text = if (title.isNotBlank()) "$statusText · $title" else statusText,
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(Modifier.weight(1f))

            IconButton(
                onClick = {
                    timedOut = false
                    statusText = "正在重新加载播放页…"
                    webView?.reload()
                },
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(Color(0x9909090E)),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "重新加载",
                    tint = Color.White,
                )
            }
        }
    }
}
