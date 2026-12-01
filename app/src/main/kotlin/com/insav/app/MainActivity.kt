package com.insav.app

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.insav.app.download.DownloadTask
import com.insav.app.player.PlaybackRouter
import com.insav.app.ui.detail.DetailScreen
import com.insav.app.ui.detail.DetailViewModel
import com.insav.app.ui.downloads.DownloadsScreen
import com.insav.app.ui.home.HomeScreen
import com.insav.app.ui.home.HomeViewModel
import com.insav.app.ui.library.LibraryScreen
import com.insav.app.ui.settings.SettingsBottomSheet
import com.insav.app.ui.theme.InsavColors
import com.insav.app.ui.theme.InsavIcons
import com.insav.app.ui.theme.InsavTheme
import com.insav.data.model.PlayResult
import com.insav.data.net.Sites
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            InsavTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = InsavColors.BgDeep,
                ) {
                    InsavRootNav()
                }
            }
        }
    }
}

private enum class MainTab(val label: String, val icon: ImageVector) {
    DISCOVER("发现", Icons.Rounded.Home),
    DOWNLOADS("下载", InsavIcons.Download),
    LIBRARY("片库", Icons.Rounded.Favorite),
}

@Composable
private fun InsavRootNav() {
    val nav = rememberNavController()
    val context = LocalContext.current
    val homeVm: HomeViewModel = viewModel()
    val homeState by homeVm.uiState.collectAsStateWithLifecycle()
    val siteLines by homeVm.siteLines.collectAsStateWithLifecycle()
    val proxyConfig by InsavApp.store.proxyConfig.collectAsStateWithLifecycle()
    val playerPrefs by InsavApp.store.playerPreferences.collectAsStateWithLifecycle()
    val downloadSettings by InsavApp.store.downloadSettings.collectAsStateWithLifecycle()
    val remoteServerConfig by InsavApp.store.remoteServerConfig.collectAsStateWithLifecycle()
    val downloads by InsavApp.store.downloads.collectAsStateWithLifecycle()
    val wumaDomain by InsavApp.store.wumaDomain.collectAsStateWithLifecycle()

    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { }

    val hasActiveDownloads = downloads.any { it.isActive }
    LaunchedEffect(hasActiveDownloads) {
        if (hasActiveDownloads && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    var currentTab by remember { mutableStateOf(MainTab.DISCOVER) }
    var showSettings by remember { mutableStateOf(false) }

    // 统一 Cloudflare 安全验证回调（验证通过后触发对应页面自动刷新）
    var pendingCfCallback by remember { mutableStateOf<(() -> Unit)?>(null) }
    val cfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            pendingCfCallback?.invoke()
        }
        pendingCfCallback = null
    }

    fun launchCfVerify(url: String, onVerified: () -> Unit) {
        pendingCfCallback = onVerified
        cfLauncher.launch(CfChallengeActivity.createIntent(context, url))
    }

    fun openDetail(site: String, url: String) {
        nav.navigate("detail?site=${Uri.encode(site)}&url=${Uri.encode(url)}")
    }

    fun routePlayback(result: PlayResult, title: String, streamIndex: Int) {
        PlaybackRouter.play(
            context = context,
            result = result,
            title = title,
            streamIndex = streamIndex,
        )
    }

    fun playOfflineTask(task: DownloadTask) {
        val path = task.filePath ?: return
        val f = File(path)
        if (!f.exists()) return
        InsavApp.store.recordHistory(task.card)
        PlayerActivity.startDirect(
            context = context,
            url = Uri.fromFile(f).toString(),
            type = if (task.mimeType == "video/mp2t") "mp2t" else "mp4",
            title = task.fileName ?: task.card.title,
            label = "本地离线文件",
            site = task.card.site,
            videoId = task.card.id,
        )
    }

    NavHost(navController = nav, startDestination = "main") {
        composable("main") {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(InsavColors.BgDeep),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) {
                    when (currentTab) {
                        MainTab.DISCOVER -> {
                            HomeScreen(
                                vm = homeVm,
                                proxyActive = proxyConfig.isActive,
                                onOpenDetail = { card -> openDetail(card.site, card.url) },
                                onOpenSettings = { showSettings = true },
                                onLaunchCloudflareVerify = { url ->
                                    launchCfVerify(url) { homeVm.refresh() }
                                },
                            )
                        }

                        MainTab.DOWNLOADS -> {
                            DownloadsScreen(
                                onOpenDetail = { card -> openDetail(card.site, card.url) },
                                onPlayOffline = { task -> playOfflineTask(task) },
                                onOpenSettings = { showSettings = true },
                            )
                        }

                        MainTab.LIBRARY -> {
                            LibraryScreen(
                                onOpenDetail = { card -> openDetail(card.site, card.url) },
                            )
                        }
                    }
                }

                InsavBottomBar(
                    selectedTab = currentTab,
                    activeDownloadCount = downloads.count { it.isActive },
                    onSelect = { currentTab = it },
                )
            }
        }

        composable(
            route = "detail?site={site}&url={url}",
            arguments = listOf(
                navArgument("site") { type = NavType.StringType },
                navArgument("url") { type = NavType.StringType },
            ),
        ) { backStackEntry ->
            val site = backStackEntry.arguments?.getString("site") ?: "supjav"
            val url = backStackEntry.arguments?.getString("url") ?: ""
            val detailVm: DetailViewModel = viewModel(backStackEntry)

            DetailScreen(
                site = site,
                url = url,
                vm = detailVm,
                onBack = { nav.popBackStack() },
                onPlayResult = { result, title, index ->
                    routePlayback(result, title, index)
                },
                onPlayOffline = { task ->
                    playOfflineTask(task)
                },
                onOpenDownloads = {
                    currentTab = MainTab.DOWNLOADS
                    nav.popBackStack("main", inclusive = false)
                },
                onSearchKeyword = { keyword, targetSite ->
                    currentTab = MainTab.DISCOVER
                    homeVm.searchFromDetail(keyword, targetSite)
                    nav.popBackStack("main", inclusive = false)
                },
                onLaunchCloudflareVerify = { cfUrl ->
                    launchCfVerify(cfUrl) { detailVm.load(site, url, force = true) }
                },
            )
        }
    }

    if (showSettings) {
        SettingsBottomSheet(
            remoteConfig = homeState.remoteConfig,
            siteLines = siteLines,
            proxyConfig = proxyConfig,
            playerPrefs = playerPrefs,
            downloadSettings = downloadSettings,
            remoteServerConfig = remoteServerConfig,
            wumaDomain = wumaDomain,
            onDismiss = { showSettings = false },
            onRefreshConfig = { homeVm.loadRemoteConfig(force = true) },
            onSelectLine = { site, idx -> homeVm.setSiteLine(site, idx) },
            onSaveProxy = { cfg ->
                InsavApp.instance.applyProxyConfig(cfg)
                homeVm.refresh()
            },
            onSavePlayerPrefs = { prefs ->
                InsavApp.store.savePlayerPreferences(prefs)
            },
            onSaveDownloadSettings = { dlCfg ->
                InsavApp.store.saveDownloadSettings(dlCfg)
                InsavApp.downloader.notifySettingsChanged()
            },
            onSaveRemoteServerConfig = { remoteCfg ->
                InsavApp.store.saveRemoteServerConfig(remoteCfg)
            },
            onSaveWumaDomain = { domain ->
                InsavApp.store.saveWumaDomain(domain)
            },
            onLaunchGetavVerify = {
                launchCfVerify(Sites.GETAV + "/zh") {
                    if (homeState.selectedSite == "getav") {
                        homeVm.refresh()
                    }
                }
            },
        )
    }
}

@Composable
private fun InsavBottomBar(
    selectedTab: MainTab,
    activeDownloadCount: Int,
    onSelect: (MainTab) -> Unit,
) {
    Surface(
        color = InsavColors.BgSurface,
        border = BorderStroke(1.dp, InsavColors.BorderSubtle),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MainTab.entries.forEach { tab ->
                val selected = tab == selectedTab
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSelect(tab) },
                    shape = RoundedCornerShape(12.dp),
                    color = if (selected) InsavColors.PrimarySoft else Color.Transparent,
                    border = if (selected) BorderStroke(1.dp, InsavColors.Primary.copy(alpha = 0.45f)) else null,
                ) {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = tab.icon,
                            contentDescription = tab.label,
                            tint = if (selected) InsavColors.PrimaryGlow else InsavColors.TextMuted,
                            modifier = Modifier.size(19.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = tab.label,
                            color = if (selected) Color.White else InsavColors.TextSecondary,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        )
                        if (tab == MainTab.DOWNLOADS && activeDownloadCount > 0) {
                            Spacer(Modifier.width(5.dp))
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = InsavColors.SuccessGreen.copy(alpha = 0.22f),
                            ) {
                                Text(
                                    text = activeDownloadCount.toString(),
                                    color = InsavColors.SuccessGreen,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
