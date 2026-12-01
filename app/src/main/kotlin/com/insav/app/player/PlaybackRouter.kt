package com.insav.app.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.insav.app.InsavApp
import com.insav.app.PlayerActivity
import com.insav.app.WebInterceptActivity
import com.insav.data.model.PlayResult
import com.insav.data.model.PlayStream
import com.insav.data.net.Http
import com.insav.data.parsers.WebViewIntercept
import kotlinx.serialization.Serializable
import java.net.URLEncoder

/**
 * 播放方式枚举（对齐 iOS `ExternalPlayer` 与 Android 生态主流播放器）
 */
@Serializable
enum class PreferredPlayer(
    val displayName: String,
    val subtitle: String,
) {
    BUILTIN("内置播放器", "ExoPlayer 直连 · 长按倍速 / 选线"),
    LOCAL_SERVER_BUILTIN("内置 + 本地反代", "经 LocalMediaServer 反代播防盗链流"),
    VLC("VLC", "开源全能播放器"),
    MX_PLAYER("MX Player", "硬件解码 · 支持手势"),
    MPV("mpv", "极客级高精度播放器"),
    NPLAYER("nPlayer", "专业网络流播放器"),
    SYSTEM("系统选择播放器", "弹出系统菜单选择已安装播放器"),
    BROWSER("浏览器打开", "交给系统浏览器打开链接"),
    CUSTOM("自定义 URL Scheme", "使用自定义模板如 myplayer://play?url={url}"),
}

/**
 * 播放器偏好设置（持久化在 LocalStore）
 */
@Serializable
data class PlayerPreferences(
    val preferredPlayer: PreferredPlayer = PreferredPlayer.BUILTIN,
    val customSchemeTemplate: String = "myplayer://play?url={url}",
    val longPressSpeed: Float = 2.0f,
    val fallbackToBuiltin: Boolean = true,
    val useLocalProxyForExternal: Boolean = true,
) {
    companion object {
        val LONG_PRESS_SPEED_OPTIONS = listOf(1.5f, 2.0f, 2.5f, 3.0f)
    }
}

/**
 * 统一播放路由器（对齐 iOS `PlaybackRouter`）：
 * 支持内置 ExoPlayer、本地反代服务 LocalMediaServer、以及多款外部播放器与自定义 URL Scheme。
 */
object PlaybackRouter {

    fun play(
        context: Context,
        result: PlayResult,
        title: String,
        streamIndex: Int = 0,
        overridePlayer: PreferredPlayer? = null,
    ) {
        val chosen = result.streams.getOrNull(streamIndex) ?: result.streams.firstOrNull() ?: return

        // webview / embed 类型先走嗅探页，嗅探出真实 m3u8 后再按播放路由起播
        if (WebViewIntercept.isInterceptStream(chosen) || WebViewIntercept.needsIntercept(result)) {
            WebInterceptActivity.start(
                context = context,
                embedUrl = chosen.url,
                title = title,
                referer = chosen.referer ?: InsavApp.repo.refererFor(chosen.url),
            )
            return
        }

        val prefs = InsavApp.store.playerPreferences.value
        val targetPlayer = overridePlayer ?: prefs.preferredPlayer
        val playable = result.streams.filter { !WebViewIntercept.isInterceptStream(it) }
        val mappedIdx = playable.indexOf(chosen).coerceAtLeast(0)
        val filteredResult = result.copy(streams = playable)

        when (targetPlayer) {
            PreferredPlayer.BUILTIN -> {
                PlayerActivity.start(context, filteredResult, title, mappedIdx)
            }

            PreferredPlayer.LOCAL_SERVER_BUILTIN -> {
                val localUrl = buildLocalProxyUrl(chosen)
                PlayerActivity.startDirect(
                    context = context,
                    url = localUrl,
                    type = chosen.type,
                    title = title,
                    label = "${chosen.label} · 本地反代",
                    site = result.site,
                    videoId = result.id,
                )
            }

            else -> {
                val ok = launchExternalPlayer(context, chosen, title, targetPlayer, prefs)
                if (!ok) {
                    if (prefs.fallbackToBuiltin) {
                        Toast.makeText(
                            context,
                            "未检测到 ${targetPlayer.displayName}，已自动回退到内置播放器",
                            Toast.LENGTH_SHORT,
                        ).show()
                        PlayerActivity.start(context, filteredResult, title, mappedIdx)
                    } else {
                        Toast.makeText(
                            context,
                            "无法打开 ${targetPlayer.displayName}，请检查是否已安装",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
        }
    }

    /** 供 WebInterceptActivity 嗅探出真实直连流后直接按路由起播 */
    fun playDirectStream(
        context: Context,
        stream: PlayStream,
        title: String,
        overridePlayer: PreferredPlayer? = null,
    ) {
        play(
            context = context,
            result = PlayResult(site = "direct", id = title, streams = listOf(stream)),
            title = title,
            streamIndex = 0,
            overridePlayer = overridePlayer,
        )
    }

    private fun buildLocalProxyUrl(stream: PlayStream): String {
        val headers = InsavApp.repo.headersForStream(stream)
        val isHls = stream.type != "mp4" && !stream.url.contains(".mp4", ignoreCase = true)
        return LocalMediaServer.register(
            targetUrl = stream.url,
            headers = headers,
            isHls = isHls,
        )
    }

    private fun launchExternalPlayer(
        context: Context,
        stream: PlayStream,
        title: String,
        player: PreferredPlayer,
        prefs: PlayerPreferences,
    ): Boolean {
        val headers = InsavApp.repo.headersForStream(stream)
        val needsProxy = prefs.useLocalProxyForExternal &&
            (headers.isNotEmpty() || Http.proxyConfig.isActive)
        val targetUrl = if (needsProxy && player != PreferredPlayer.BROWSER) {
            buildLocalProxyUrl(stream)
        } else {
            stream.url
        }

        val mime = if (stream.type == "mp4" || targetUrl.contains(".mp4", ignoreCase = true)) {
            "video/mp4"
        } else {
            "application/x-mpegURL"
        }

        return when (player) {
            PreferredPlayer.VLC -> tryPackages(
                context = context,
                packages = listOf("org.videolan.vlc"),
                url = targetUrl,
                mime = mime,
                title = title,
            )

            PreferredPlayer.MX_PLAYER -> tryPackages(
                context = context,
                packages = listOf("com.mxtech.videoplayer.pro", "com.mxtech.videoplayer.ad"),
                url = targetUrl,
                mime = mime,
                title = title,
                headers = headers,
            )

            PreferredPlayer.MPV -> tryPackages(
                context = context,
                packages = listOf("is.xyz.mpv"),
                url = targetUrl,
                mime = mime,
                title = title,
            )

            PreferredPlayer.NPLAYER -> tryPackages(
                context = context,
                packages = listOf("com.newin.nplayer.pro", "com.newin.nplayer.free"),
                url = targetUrl,
                mime = mime,
                title = title,
            )

            PreferredPlayer.SYSTEM -> runCatching {
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(Uri.parse(targetUrl), "video/*")
                    putExtra("title", title)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(Intent.createChooser(intent, "选择外部播放器"))
                true
            }.getOrDefault(false)

            PreferredPlayer.BROWSER -> runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(stream.url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                true
            }.getOrDefault(false)

            PreferredPlayer.CUSTOM -> launchCustomScheme(context, prefs.customSchemeTemplate, targetUrl)

            else -> false
        }
    }

    private fun tryPackages(
        context: Context,
        packages: List<String>,
        url: String,
        mime: String,
        title: String,
        headers: Map<String, String> = emptyMap(),
    ): Boolean {
        for (pkg in packages) {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse(url), mime)
                setPackage(pkg)
                putExtra("title", title)
                if (headers.isNotEmpty()) {
                    // 兼容 MX Player headers extra
                    val flat = headers.entries.flatMap { listOf(it.key, it.value) }.toTypedArray()
                    putExtra("headers", flat)
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (runCatching { context.startActivity(intent); true }.getOrDefault(false)) {
                return true
            }
        }
        return false
    }

    private fun launchCustomScheme(context: Context, template: String, url: String): Boolean {
        val clean = template.trim()
        if (clean.isEmpty()) return false
        val encoded = URLEncoder.encode(url, "UTF-8")
        val deepLink = if (clean.contains("{url}")) {
            clean.replace("{url}", encoded)
        } else {
            clean + encoded
        }
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(deepLink)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
