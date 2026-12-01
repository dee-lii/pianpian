package com.insav.app.ui.settings

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowInsetsControllerCompat
import com.insav.app.InsavApp
import com.insav.app.WebInterceptActivity
import com.insav.app.data.RemoteServerConfig
import com.insav.app.download.DownloadSettings
import com.insav.app.player.PlayerPreferences
import com.insav.app.player.PreferredPlayer
import com.insav.app.sync.WebSyncClient
import com.insav.app.ui.theme.InsavColors
import com.insav.app.ui.theme.InsavIcons
import com.insav.data.config.RemoteConfig
import com.insav.data.net.Http
import com.insav.data.net.ProxyConfig
import com.insav.data.net.ProxyTestResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val CONFIGURABLE_SITES = listOf(
    "supjav" to "1",
    "perverzija" to "2",
    "getav" to "3",
    "javhd" to "4",
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsBottomSheet(
    remoteConfig: RemoteConfig?,
    siteLines: Map<String, Int>,
    proxyConfig: ProxyConfig,
    playerPrefs: PlayerPreferences,
    downloadSettings: DownloadSettings,
    remoteServerConfig: RemoteServerConfig,
    wumaDomain: String?,
    onDismiss: () -> Unit,
    onRefreshConfig: () -> Unit,
    onSelectLine: (site: String, lineIndex: Int) -> Unit,
    onSaveProxy: (ProxyConfig) -> Unit,
    onSavePlayerPrefs: (PlayerPreferences) -> Unit,
    onSaveDownloadSettings: (DownloadSettings) -> Unit,
    onSaveRemoteServerConfig: (RemoteServerConfig) -> Unit,
    onSaveWumaDomain: (String?) -> Unit,
    onLaunchGetavVerify: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hasGetavClearance = remember(remoteConfig) {
        Http.cookieJar.hasCookie("getav.net", "cf_clearance")
    }

    // 手动代理草稿
    var proxyEnabled by remember(proxyConfig) { mutableStateOf(proxyConfig.enabled) }
    var proxyType by remember(proxyConfig) { mutableStateOf(proxyConfig.type) }
    var proxyHost by remember(proxyConfig) { mutableStateOf(proxyConfig.host) }
    var proxyPortText by remember(proxyConfig) { mutableStateOf(proxyConfig.port.toString()) }
    var proxyUsername by remember(proxyConfig) { mutableStateOf(proxyConfig.username) }
    var proxyPassword by remember(proxyConfig) { mutableStateOf(proxyConfig.password) }
    var showAuthFields by remember(proxyConfig) {
        mutableStateOf(proxyConfig.username.isNotBlank() || proxyConfig.password.isNotBlank())
    }
    var testingProxy by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<ProxyTestResult?>(null) }

    // 自定义 Scheme 模板草稿
    var customSchemeDraft by remember(playerPrefs.customSchemeTemplate) {
        mutableStateOf(playerPrefs.customSchemeTemplate)
    }

    // 无码站域名发现状态
    var discoveringWuma by remember { mutableStateOf(false) }
    var wumaError by remember { mutableStateOf<String?>(null) }

    // 自建 Web 服务端联动草稿
    var remoteEnabled by remember(remoteServerConfig) { mutableStateOf(remoteServerConfig.enabled) }
    var remoteUrl by remember(remoteServerConfig) { mutableStateOf(remoteServerConfig.url) }
    var remotePin by remember(remoteServerConfig) { mutableStateOf(remoteServerConfig.pinCode) }
    var remoteBusy by remember { mutableStateOf(false) }
    var remoteFeedback by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    fun buildDraftRemoteConfig(): RemoteServerConfig = RemoteServerConfig(
        enabled = remoteEnabled,
        url = remoteUrl.trim(),
        pinCode = remotePin.trim(),
    )

    fun buildDraftProxy(): ProxyConfig = ProxyConfig(
        enabled = proxyEnabled,
        type = proxyType,
        host = proxyHost.trim(),
        port = proxyPortText.trim().toIntOrNull() ?: 0,
        username = proxyUsername.trim(),
        password = proxyPassword,
    )

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = InsavColors.BgSurface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = InsavColors.BorderHighlight) },
    ) {
        val sheetView = LocalView.current
        SideEffect {
            val dialogWindow = (sheetView.parent as? DialogWindowProvider)?.window
            if (dialogWindow != null) {
                val controller = WindowInsetsControllerCompat(dialogWindow, sheetView)
                controller.isAppearanceLightStatusBars = false
                controller.isAppearanceLightNavigationBars = false
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp),
        ) {
            // 标题栏
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "播放、代理与源设置",
                    color = InsavColors.TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                )
                TextButton(onClick = {
                    onRefreshConfig()
                    Toast.makeText(context, "正在刷新远程配置…", Toast.LENGTH_SHORT).show()
                }) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = InsavColors.PrimaryGlow,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("刷新配置", color = InsavColors.PrimaryGlow, fontSize = 12.5.sp)
                }
            }

            Spacer(Modifier.height(10.dp))

            // ========== 1. 播放方式与长按倍速 ==========
            SectionLabel("播放方式与长按倍速")
            Spacer(Modifier.height(8.dp))

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = InsavColors.BgElevated,
                border = BorderStroke(1.dp, InsavColors.BorderSubtle),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "默认播放引擎（${playerPrefs.preferredPlayer.subtitle}）",
                        color = InsavColors.TextSecondary,
                        fontSize = 11.5.sp,
                    )
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        PreferredPlayer.entries.forEach { option ->
                            val selected = option == playerPrefs.preferredPlayer
                            SelectableChip(
                                label = option.displayName,
                                selected = selected,
                                onClick = {
                                    onSavePlayerPrefs(playerPrefs.copy(preferredPlayer = option))
                                },
                            )
                        }
                    }

                    // 自定义 URL Scheme 模板输入
                    AnimatedVisibility(visible = playerPrefs.preferredPlayer == PreferredPlayer.CUSTOM) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            CompactInputField(
                                value = customSchemeDraft,
                                onValueChange = { customSchemeDraft = it },
                                label = "自定义播放器 URL Scheme（{url} 占位）",
                                placeholder = "myplayer://play?url={url}",
                                modifier = Modifier.weight(1f),
                            )
                            Button(
                                onClick = {
                                    onSavePlayerPrefs(playerPrefs.copy(customSchemeTemplate = customSchemeDraft.trim()))
                                    Toast.makeText(context, "已保存自定义 Scheme", Toast.LENGTH_SHORT).show()
                                },
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = InsavColors.Primary),
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                modifier = Modifier.height(42.dp),
                            ) {
                                Text("保存", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    HorizontalDivider(color = InsavColors.BorderSubtle)
                    Spacer(Modifier.height(12.dp))

                    // 长按倍速档位
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "长按画面默认倍速",
                                color = InsavColors.TextPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "播放时按住屏幕快进，左右滑还可实时调速",
                                color = InsavColors.TextMuted,
                                fontSize = 11.sp,
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        PlayerPreferences.LONG_PRESS_SPEED_OPTIONS.forEach { spd ->
                            val selected = playerPrefs.longPressSpeed == spd
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(9.dp))
                                    .clickable {
                                        onSavePlayerPrefs(playerPrefs.copy(longPressSpeed = spd))
                                    },
                                shape = RoundedCornerShape(9.dp),
                                color = if (selected) InsavColors.PrimarySoft else InsavColors.BgSurface,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) InsavColors.Primary else InsavColors.BorderSubtle,
                                ),
                            ) {
                                Box(
                                    modifier = Modifier.padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "${spd}x",
                                        color = if (selected) InsavColors.PrimaryGlow else InsavColors.TextSecondary,
                                        fontSize = 12.5.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    // 本地反代 & 外播失败回退开关
                    CompactSwitchRow(
                        title = "外播自动走本地反代（LocalMediaServer）",
                        subtitle = "给 VLC / MX Player 等自动注入 Referer 防盗链头与代理",
                        checked = playerPrefs.useLocalProxyForExternal,
                        onCheckedChange = {
                            onSavePlayerPrefs(playerPrefs.copy(useLocalProxyForExternal = it))
                        },
                    )
                    CompactSwitchRow(
                        title = "外部播放器打不开时自动回退内置播放器",
                        subtitle = "避免未安装外播应用导致无法播放",
                        checked = playerPrefs.fallbackToBuiltin,
                        onCheckedChange = {
                            onSavePlayerPrefs(playerPrefs.copy(fallbackToBuiltin = it))
                        },
                    )
                }
            }

            Spacer(Modifier.height(18.dp))

            // ========== 1.5 多线程下载设置 ==========
            SectionLabel("多线程离线下载设置（自动按番号保存）")
            Spacer(Modifier.height(8.dp))

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = InsavColors.BgElevated,
                border = BorderStroke(1.dp, InsavColors.BorderSubtle),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "单任务并发下载线程数（多线程同时拉取分片提升速度）",
                        color = InsavColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        DownloadSettings.THREAD_OPTIONS.forEach { count ->
                            val selected = downloadSettings.threadCount == count
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(9.dp))
                                    .clickable {
                                        onSaveDownloadSettings(downloadSettings.copy(threadCount = count))
                                    },
                                shape = RoundedCornerShape(9.dp),
                                color = if (selected) InsavColors.PrimarySoft else InsavColors.BgSurface,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) InsavColors.Primary else InsavColors.BorderSubtle,
                                ),
                            ) {
                                Box(
                                    modifier = Modifier.padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "${count}线程",
                                        color = if (selected) InsavColors.PrimaryGlow else InsavColors.TextSecondary,
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(color = InsavColors.BorderSubtle)
                    Spacer(Modifier.height(12.dp))

                    Text(
                        text = "同时下载任务数（超出任务自动排队等待）",
                        color = InsavColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        DownloadSettings.TASK_OPTIONS.forEach { maxTasks ->
                            val selected = downloadSettings.maxConcurrentTasks == maxTasks
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(9.dp))
                                    .clickable {
                                        onSaveDownloadSettings(downloadSettings.copy(maxConcurrentTasks = maxTasks))
                                    },
                                shape = RoundedCornerShape(9.dp),
                                color = if (selected) InsavColors.PrimarySoft else InsavColors.BgSurface,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) InsavColors.Primary else InsavColors.BorderSubtle,
                                ),
                            ) {
                                Box(
                                    modifier = Modifier.padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "${maxTasks}个任务",
                                        color = if (selected) InsavColors.PrimaryGlow else InsavColors.TextSecondary,
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "文件保存规则：优先提取番号命名（如 STAR-842.ts / STAR-842.mp4），完成后自动同步至手机公共目录 Download/INSAV/",
                        color = InsavColors.TextMuted,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                    )
                }
            }

            Spacer(Modifier.height(18.dp))

            // ========== 1.8 连接自建 Web 服务端（双向同步 & NAS 远程下载） ==========
            SectionLabel("连接自建 Web 服务端（收藏进度同步 & 推送 NAS 下载）")
            Spacer(Modifier.height(8.dp))

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = InsavColors.BgElevated,
                border = BorderStroke(
                    1.dp,
                    if (remoteServerConfig.isActive) InsavColors.SuccessGreen.copy(alpha = 0.45f) else InsavColors.BorderSubtle,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "启用自建 Web 服务联动",
                                color = InsavColors.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = if (remoteServerConfig.isActive) {
                                    "已连接 · ${remoteServerConfig.normalizedUrl}"
                                } else {
                                    "与 Docker / NAS 版共享收藏夹、播放秒数并支持远程推送下载"
                                },
                                color = if (remoteServerConfig.isActive) InsavColors.SuccessGreen else InsavColors.TextMuted,
                                fontSize = 11.2.sp,
                            )
                        }
                        Switch(
                            checked = remoteEnabled,
                            onCheckedChange = { checked ->
                                remoteEnabled = checked
                                remoteFeedback = null
                                if (!checked && remoteServerConfig.enabled) {
                                    onSaveRemoteServerConfig(buildDraftRemoteConfig().copy(enabled = false))
                                }
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = InsavColors.Primary,
                                uncheckedThumbColor = InsavColors.TextSecondary,
                                uncheckedTrackColor = InsavColors.BgSurface,
                            ),
                        )
                    }

                    AnimatedVisibility(visible = remoteEnabled) {
                        Column(modifier = Modifier.padding(top = 12.dp)) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                CompactInputField(
                                    value = remoteUrl,
                                    onValueChange = {
                                        remoteUrl = it
                                        remoteFeedback = null
                                    },
                                    label = "Web 服务地址",
                                    placeholder = "http://192.168.1.100:3880",
                                    modifier = Modifier.weight(1.7f),
                                )
                                CompactInputField(
                                    value = remotePin,
                                    onValueChange = {
                                        remotePin = it
                                        remoteFeedback = null
                                    },
                                    label = "PIN 密码（选填）",
                                    placeholder = "未设留空",
                                    isPassword = true,
                                    modifier = Modifier.weight(0.95f),
                                )
                            }

                            remoteFeedback?.let { (ok, msg) ->
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = msg,
                                    color = if (ok) InsavColors.SuccessGreen else InsavColors.ErrorRed,
                                    fontSize = 11.5.sp,
                                )
                            }

                            Spacer(Modifier.height(10.dp))

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        val draft = buildDraftRemoteConfig().copy(enabled = true)
                                        if (draft.normalizedUrl.isEmpty()) {
                                            remoteFeedback = false to "请先填写服务端地址"
                                            return@OutlinedButton
                                        }
                                        remoteBusy = true
                                        remoteFeedback = null
                                        scope.launch {
                                            val res = withContext(Dispatchers.IO) {
                                                WebSyncClient.testConnection(draft)
                                            }
                                            remoteBusy = false
                                            res.onSuccess { msg ->
                                                onSaveRemoteServerConfig(draft)
                                                remoteFeedback = true to "$msg（已自动保存）"
                                            }.onFailure { err ->
                                                remoteFeedback = false to (err.message ?: "连接失败")
                                            }
                                        }
                                    },
                                    enabled = !remoteBusy,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, InsavColors.BorderHighlight),
                                    modifier = Modifier.weight(1f).height(40.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp),
                                ) {
                                    Text("测试并保存", color = InsavColors.TextPrimary, fontSize = 12.sp)
                                }

                                Button(
                                    onClick = {
                                        val draft = buildDraftRemoteConfig().copy(enabled = true)
                                        if (draft.normalizedUrl.isEmpty()) {
                                            remoteFeedback = false to "请先填写服务端地址"
                                            return@Button
                                        }
                                        onSaveRemoteServerConfig(draft)
                                        remoteBusy = true
                                        remoteFeedback = null
                                        scope.launch {
                                            val res = withContext(Dispatchers.IO) {
                                                WebSyncClient.syncBidirectional(draft, InsavApp.store)
                                            }
                                            remoteBusy = false
                                            res.onSuccess { msg ->
                                                remoteFeedback = true to msg
                                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                            }.onFailure { err ->
                                                remoteFeedback = false to (err.message ?: "同步失败")
                                            }
                                        }
                                    },
                                    enabled = !remoteBusy,
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = InsavColors.Primary),
                                    modifier = Modifier.weight(1.15f).height(40.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text("双向同步片库", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(18.dp))

            // ========== 2. 手动网络代理 ==========
            SectionLabel("手动网络代理（列表 / 封面 / 视频流全局生效）")
            Spacer(Modifier.height(8.dp))

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = InsavColors.BgElevated,
                border = BorderStroke(
                    width = 1.dp,
                    color = if (proxyConfig.isActive) InsavColors.SuccessGreen.copy(alpha = 0.45f) else InsavColors.BorderSubtle,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(if (proxyConfig.isActive) InsavColors.SuccessGreen else InsavColors.TextMuted),
                        )
                        Spacer(Modifier.width(9.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "启用手动代理",
                                color = InsavColors.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = proxyConfig.displaySummary(),
                                color = if (proxyConfig.isActive) InsavColors.SuccessGreen else InsavColors.TextMuted,
                                fontSize = 11.5.sp,
                            )
                        }
                        Switch(
                            checked = proxyEnabled,
                            onCheckedChange = { checked ->
                                proxyEnabled = checked
                                testResult = null
                                if (!checked && proxyConfig.enabled) {
                                    onSaveProxy(buildDraftProxy().copy(enabled = false))
                                    Toast.makeText(context, "已关闭手动代理，恢复直连", Toast.LENGTH_SHORT).show()
                                }
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = InsavColors.Primary,
                                uncheckedThumbColor = InsavColors.TextSecondary,
                                uncheckedTrackColor = InsavColors.BgSurface,
                            ),
                        )
                    }

                    AnimatedVisibility(visible = proxyEnabled) {
                        Column(modifier = Modifier.padding(top = 12.dp)) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("协议", color = InsavColors.TextMuted, fontSize = 12.sp)
                                Spacer(Modifier.width(4.dp))
                                SelectableChip(
                                    label = "HTTP",
                                    selected = proxyType == ProxyConfig.TYPE_HTTP,
                                    onClick = { proxyType = ProxyConfig.TYPE_HTTP },
                                )
                                SelectableChip(
                                    label = "SOCKS5",
                                    selected = proxyType == ProxyConfig.TYPE_SOCKS,
                                    onClick = { proxyType = ProxyConfig.TYPE_SOCKS },
                                )
                            }

                            Spacer(Modifier.height(10.dp))

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                CompactInputField(
                                    value = proxyHost,
                                    onValueChange = { input ->
                                        testResult = null
                                        if (input.contains("://") || Regex("^[^:\\s]+:\\d{2,5}$").matches(input.trim())) {
                                            val parsed = ProxyConfig.parseInput(
                                                raw = input,
                                                fallbackType = proxyType,
                                                fallbackPort = proxyPortText.toIntOrNull() ?: 7890,
                                            )
                                            proxyType = parsed.type
                                            proxyHost = parsed.host
                                            proxyPortText = parsed.port.toString()
                                            if (parsed.username.isNotBlank()) {
                                                proxyUsername = parsed.username
                                                proxyPassword = parsed.password
                                                showAuthFields = true
                                            }
                                        } else {
                                            proxyHost = input
                                        }
                                    },
                                    label = "代理主机（支持粘贴 host:port）",
                                    placeholder = "如 127.0.0.1",
                                    modifier = Modifier.weight(1.7f),
                                )
                                CompactInputField(
                                    value = proxyPortText,
                                    onValueChange = { raw ->
                                        testResult = null
                                        proxyPortText = raw.filter { it.isDigit() }.take(5)
                                    },
                                    label = "端口",
                                    placeholder = "7890",
                                    keyboardType = KeyboardType.Number,
                                    modifier = Modifier.weight(0.9f),
                                )
                            }

                            Spacer(Modifier.height(8.dp))

                            Text(
                                text = if (showAuthFields) "▾ 隐藏账号密码认证" else "▸ 添加账号密码认证（可选）",
                                color = InsavColors.TextSecondary,
                                fontSize = 11.5.sp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { showAuthFields = !showAuthFields }
                                    .padding(vertical = 4.dp),
                            )

                            AnimatedVisibility(visible = showAuthFields) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                                ) {
                                    CompactInputField(
                                        value = proxyUsername,
                                        onValueChange = { proxyUsername = it },
                                        label = "用户名",
                                        placeholder = "选填",
                                        modifier = Modifier.weight(1f),
                                    )
                                    CompactInputField(
                                        value = proxyPassword,
                                        onValueChange = { proxyPassword = it },
                                        label = "密码",
                                        placeholder = "选填",
                                        isPassword = true,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }

                            testResult?.let { res ->
                                Spacer(Modifier.height(10.dp))
                                Surface(
                                    shape = RoundedCornerShape(9.dp),
                                    color = if (res.success) InsavColors.SuccessGreen.copy(alpha = 0.14f)
                                    else InsavColors.ErrorRed.copy(alpha = 0.14f),
                                    border = BorderStroke(
                                        1.dp,
                                        if (res.success) InsavColors.SuccessGreen.copy(alpha = 0.4f)
                                        else InsavColors.ErrorRed.copy(alpha = 0.4f),
                                    ),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        text = res.message,
                                        color = if (res.success) InsavColors.SuccessGreen else InsavColors.ErrorRed,
                                        fontSize = 11.5.sp,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    )
                                }
                            }

                            Spacer(Modifier.height(12.dp))

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        val draft = buildDraftProxy().copy(enabled = true)
                                        if (!draft.isValid) {
                                            testResult = ProxyTestResult(false, 0, "请先填写有效的代理主机和端口（1~65535）")
                                            return@OutlinedButton
                                        }
                                        testingProxy = true
                                        testResult = null
                                        scope.launch {
                                            val result = withContext(Dispatchers.IO) {
                                                Http.testProxy(draft)
                                            }
                                            testingProxy = false
                                            testResult = result
                                        }
                                    },
                                    enabled = !testingProxy,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, InsavColors.BorderHighlight),
                                    modifier = Modifier.weight(1f).height(42.dp),
                                ) {
                                    if (testingProxy) {
                                        CircularProgressIndicator(
                                            color = InsavColors.PrimaryGlow,
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(15.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text("测试中…", color = InsavColors.TextSecondary, fontSize = 12.5.sp)
                                    } else {
                                        Icon(
                                            imageVector = InsavIcons.Bolt,
                                            contentDescription = null,
                                            tint = InsavColors.PrimaryGlow,
                                            modifier = Modifier.size(15.dp),
                                        )
                                        Spacer(Modifier.width(5.dp))
                                        Text("测试连接", color = InsavColors.TextPrimary, fontSize = 12.5.sp)
                                    }
                                }

                                Button(
                                    onClick = {
                                        val draft = buildDraftProxy()
                                        if (draft.enabled && !draft.isValid) {
                                            Toast.makeText(context, "请输入有效的代理地址和端口", Toast.LENGTH_SHORT).show()
                                            return@Button
                                        }
                                        onSaveProxy(draft)
                                        Toast.makeText(
                                            context,
                                            if (draft.isActive) "代理已应用：${draft.displaySummary()}" else "已关闭手动代理",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = InsavColors.Primary),
                                    modifier = Modifier.weight(1f).height(42.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(5.dp))
                                    Text("保存并应用", fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(18.dp))

            // ========== 3. 无码站自动发现（iOS v1.3.1 独立通道） ==========
            SectionLabel("无码站（域名轮换自动发现通道）")
            Spacer(Modifier.height(8.dp))

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = InsavColors.BgElevated,
                border = BorderStroke(1.dp, InsavColors.BorderSubtle),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "无码站最新域名",
                                color = InsavColors.TextPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = wumaDomain ?: "尚未发现 · 点击下方按钮从种子页自动获取",
                                color = if (wumaDomain != null) InsavColors.SuccessGreen else InsavColors.TextMuted,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    wumaError?.let { err ->
                        Spacer(Modifier.height(6.dp))
                        Text(err, color = InsavColors.ErrorRed, fontSize = 11.5.sp)
                    }

                    Spacer(Modifier.height(10.dp))

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        OutlinedButton(
                            onClick = {
                                discoveringWuma = true
                                wumaError = null
                                scope.launch {
                                    try {
                                        val latest = InsavApp.repo.discoverWumaDomain(forceRefresh = true)
                                        onSaveWumaDomain(latest)
                                        Toast.makeText(context, "已发现最新域名：$latest", Toast.LENGTH_SHORT).show()
                                    } catch (e: Exception) {
                                        wumaError = e.message ?: "自动发现失败"
                                    } finally {
                                        discoveringWuma = false
                                    }
                                }
                            },
                            enabled = !discoveringWuma,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, InsavColors.BorderHighlight),
                            modifier = Modifier.weight(1f).height(40.dp),
                        ) {
                            if (discoveringWuma) {
                                CircularProgressIndicator(
                                    color = InsavColors.PrimaryGlow,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(14.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("发现中…", color = InsavColors.TextSecondary, fontSize = 12.sp)
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    tint = InsavColors.PrimaryGlow,
                                    modifier = Modifier.size(15.dp),
                                )
                                Spacer(Modifier.width(5.dp))
                                Text("重新发现域名", color = InsavColors.TextPrimary, fontSize = 12.sp)
                            }
                        }

                        if (!wumaDomain.isNullOrBlank()) {
                            Button(
                                onClick = {
                                    onDismiss()
                                    WebInterceptActivity.start(
                                        context = context,
                                        embedUrl = wumaDomain,
                                        title = "无码站",
                                        referer = "$wumaDomain/",
                                    )
                                },
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = InsavColors.Primary),
                                modifier = Modifier.weight(1f).height(40.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("嗅探打开", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(18.dp))

            // ========== 4. 站点安全通行证 ==========
            SectionLabel("站点安全通行证")
            Spacer(Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = InsavColors.BgElevated,
                border = BorderStroke(1.dp, InsavColors.BorderSubtle),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(
                                if (hasGetavClearance) InsavColors.SuccessGreen.copy(alpha = 0.16f)
                                else InsavColors.PrimarySoft,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = InsavIcons.Shield,
                            contentDescription = null,
                            tint = if (hasGetavClearance) InsavColors.SuccessGreen else InsavColors.PrimaryGlow,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "GetAV 浏览器验证",
                            color = InsavColors.TextPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = if (hasGetavClearance) "已持有 cf_clearance 通行凭证" else "默认直连可用 · 仅触发拦截时需验证",
                            color = InsavColors.TextSecondary,
                            fontSize = 11.5.sp,
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            onDismiss()
                            onLaunchGetavVerify()
                        },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        border = BorderStroke(1.dp, InsavColors.Primary.copy(alpha = 0.6f)),
                    ) {
                        Text(
                            text = if (hasGetavClearance) "重新验证" else "手动验证",
                            color = InsavColors.PrimaryGlow,
                            fontSize = 12.sp,
                        )
                    }
                }
            }

            Spacer(Modifier.height(18.dp))

            // ========== 5. 四站备用线路 ==========
            SectionLabel("四站备用线路（远程 hosts 配置）")
            Spacer(Modifier.height(8.dp))

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                CONFIGURABLE_SITES.forEach { (site, key) ->
                    val mirrors = remoteConfig?.hosts?.get(key).orEmpty()
                    val selectedIdx = siteLines[site] ?: 0
                    val accent = InsavColors.siteAccent(site)

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = InsavColors.BgElevated,
                        border = BorderStroke(1.dp, InsavColors.BorderSubtle),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(accent),
                                )
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    text = InsavColors.siteDisplayName(site),
                                    color = InsavColors.TextPrimary,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = if (mirrors.isEmpty()) "默认直连" else "共 ${mirrors.size + 1} 条线路",
                                    color = InsavColors.TextMuted,
                                    fontSize = 11.sp,
                                )
                            }

                            Spacer(Modifier.height(8.dp))

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                LineChip(
                                    label = "默认直连",
                                    selected = selectedIdx == 0,
                                    accent = accent,
                                    onClick = { onSelectLine(site, 0) },
                                )
                                mirrors.forEachIndexed { i, mirrorUrl ->
                                    val idx = i + 1
                                    val shortHost = mirrorUrl
                                        .removePrefix("https://")
                                        .removePrefix("http://")
                                        .substringBefore("/")
                                    LineChip(
                                        label = "备用$idx · ${shortHost.take(14)}",
                                        selected = selectedIdx == idx,
                                        accent = accent,
                                        onClick = { onSelectLine(site, idx) },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(18.dp))

            OutlinedButton(
                onClick = {
                    Http.cookieJar.clear()
                    InsavApp.store.clearSavedCookies()
                    Toast.makeText(context, "已清空站点 Cookie 缓存", Toast.LENGTH_SHORT).show()
                },
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, InsavColors.BorderHighlight),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Delete,
                    contentDescription = null,
                    tint = InsavColors.TextSecondary,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text("清除站点 Cookie 缓存", color = InsavColors.TextSecondary, fontSize = 12.5.sp)
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        color = InsavColors.TextMuted,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
private fun CompactSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, color = InsavColors.TextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = InsavColors.TextMuted, fontSize = 10.8.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = InsavColors.Primary,
                uncheckedThumbColor = InsavColors.TextSecondary,
                uncheckedTrackColor = InsavColors.BgSurface,
            ),
        )
    }
}

@Composable
private fun SelectableChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(8.dp),
        color = if (selected) InsavColors.PrimarySoft else InsavColors.BgSurface,
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) InsavColors.Primary else InsavColors.BorderSubtle,
        ),
    ) {
        Text(
            text = label,
            color = if (selected) InsavColors.PrimaryGlow else InsavColors.TextSecondary,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun CompactInputField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Text,
    isPassword: Boolean = false,
) {
    Column(modifier = modifier) {
        Text(
            text = label,
            color = InsavColors.TextMuted,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(4.dp))
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = InsavColors.BgSurface,
            border = BorderStroke(1.dp, InsavColors.BorderSubtle),
            modifier = Modifier.fillMaxWidth().height(42.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        color = InsavColors.TextMuted,
                        fontSize = 13.sp,
                        maxLines = 1,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = InsavColors.TextPrimary,
                        fontSize = 13.5.sp,
                    ),
                    cursorBrush = SolidColor(InsavColors.Primary),
                    keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
                    visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun LineChip(
    label: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(9.dp),
        color = if (selected) accent.copy(alpha = 0.22f) else InsavColors.BgSurface,
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) accent else InsavColors.BorderSubtle,
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(13.dp),
                )
                Spacer(Modifier.width(4.dp))
            }
            Text(
                text = label,
                color = if (selected) Color.White else InsavColors.TextSecondary,
                fontSize = 11.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
            )
        }
    }
}
