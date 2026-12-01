package com.insav.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.insav.app.ui.theme.InsavColors
import com.insav.app.ui.theme.InsavTheme
import com.insav.data.net.Http
import com.insav.data.net.Sites
import java.net.URI

/**
 * Cloudflare 安全验证页面：
 * 展示真实可见的 WebView，由用户完成站点的浏览器人机验证后，
 * 将浏览器会话 Cookie 同步到 Http.cookieJar 并持久化，返回后自动刷新内容。
 */
class CfChallengeActivity : ComponentActivity() {

    private var webViewRef: WebView? = null
    private var synced = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val targetUrl = intent.getStringExtra(EXTRA_URL) ?: (Sites.GETAV + "/zh")
        val targetHost = intent.getStringExtra(EXTRA_HOST)
            ?: runCatching { URI(targetUrl).host }.getOrNull()
            ?: "getav.net"

        setContent {
            InsavTheme {
                CfChallengeContent(
                    targetUrl = targetUrl,
                    targetHost = targetHost,
                    onBack = { finish() },
                    onWebViewReady = { webViewRef = it },
                    onSyncAndFinish = { manual ->
                        syncCookiesAndFinish(targetUrl, targetHost, manual)
                    },
                )
            }
        }
    }

    private fun syncCookiesAndFinish(url: String, host: String, manual: Boolean) {
        if (synced) return
        val cm = CookieManager.getInstance()
        cm.flush()
        val cookieHeader = cm.getCookie(url).orEmpty().ifBlank {
            cm.getCookie("https://$host/").orEmpty()
        }
        val hasClearance = cookieHeader.contains("cf_clearance=", ignoreCase = true)
        if (!manual && !hasClearance) return

        if (cookieHeader.isNotBlank()) {
            Http.cookieJar.injectCookieHeader(host, cookieHeader)
            InsavApp.store.saveCookieHeader(host, cookieHeader)
        }
        if (cookieHeader.isNotBlank() || manual) {
            synced = true
            Toast.makeText(
                this,
                if (hasClearance) "安全验证通过，正在刷新…" else "已同步站点状态，正在刷新…",
                Toast.LENGTH_SHORT,
            ).show()
            setResult(RESULT_OK)
            finish()
        }
    }

    override fun onDestroy() {
        webViewRef?.stopLoading()
        webViewRef?.destroy()
        webViewRef = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_URL = "url"
        private const val EXTRA_HOST = "host"

        fun createIntent(context: Context, url: String, host: String? = null): Intent =
            Intent(context, CfChallengeActivity::class.java).apply {
                putExtra(EXTRA_URL, url)
                if (host != null) putExtra(EXTRA_HOST, host)
            }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun CfChallengeContent(
    targetUrl: String,
    targetHost: String,
    onBack: () -> Unit,
    onWebViewReady: (WebView) -> Unit,
    onSyncAndFinish: (manual: Boolean) -> Unit,
) {
    var progress by remember { mutableIntStateOf(0) }
    var pageTitle by remember { mutableStateOf("正在加载验证页…") }
    var webView by remember { mutableStateOf<WebView?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(InsavColors.BgDeep)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // 顶栏
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(InsavColors.BgSurface)
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = InsavColors.TextPrimary,
                )
            }
            Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(
                    text = "安全验证 · $targetHost",
                    color = InsavColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = pageTitle,
                    color = InsavColors.TextMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = { webView?.reload() }) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "刷新",
                    tint = InsavColors.TextSecondary,
                )
            }
            Button(
                onClick = { onSyncAndFinish(true) },
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                colors = ButtonDefaults.buttonColors(containerColor = InsavColors.Primary),
                modifier = Modifier.height(34.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text("完成", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        // 提示条
        Surface(
            color = InsavColors.BgElevated,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "请在下方页面完成人机验证，页面正常打开后将自动返回，或点击右上角「完成」。",
                color = InsavColors.TextSecondary,
                fontSize = 11.5.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }

        if (progress in 1..99) {
            LinearProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = InsavColors.Primary,
                trackColor = InsavColors.BgElevated,
            )
        }

        AndroidView(
            modifier = Modifier.fillMaxWidth().weight(1f),
            factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.userAgentString = Http.userAgent.ifBlank { Sites.APPLE_UA }
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    setBackgroundColor(android.graphics.Color.parseColor("#09090E"))

                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                            progress = newProgress
                        }

                        override fun onReceivedTitle(view: WebView?, title: String?) {
                            if (!title.isNullOrBlank()) pageTitle = title
                        }
                    }

                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?,
                        ): Boolean = false

                        override fun onPageFinished(view: WebView?, url: String?) {
                            super.onPageFinished(view, url)
                            val title = view?.title.orEmpty()
                            val stillChallenge = title.contains("Just a moment", ignoreCase = true) ||
                                title.contains("Attention Required", ignoreCase = true)
                            if (!stillChallenge) {
                                onSyncAndFinish(false)
                            }
                        }
                    }

                    loadUrl(targetUrl)
                    webView = this
                    onWebViewReady(this)
                }
            },
        )
    }
}
