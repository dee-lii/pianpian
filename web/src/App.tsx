import React, { Suspense, lazy, useCallback, useEffect, useRef, useState } from 'react';
import {
  AlertTriangle,
  ArrowUp,
  Bookmark,
  Compass,
  Download,
  Film,
  Globe,
  History,
  Loader2,
  Megaphone,
  RefreshCw,
  Search,
  Settings,
  Trash2,
  X,
} from 'lucide-react';
import {
  api,
  EXTERNAL_PLAYERS,
  toAbsoluteProxyUrl,
  type BootstrapData,
  type DiskSpaceInfo,
  type DownloadTask,
  type PlayerPrefs,
  type PlayStream,
  type ProxyConfig,
  type RemoteConfig,
  type SavedVideo,
  type SiteMeta,
  type VideoCard as VideoCardType,
  type VideoDetail,
  type VideoMetaSnapshot,
  type WatchProgress,
} from './lib/api';
import { VideoCard, VideoCardSkeleton } from './components/VideoCard';
import { DetailModal } from './components/DetailModal';
import { SettingsModal } from './components/SettingsModal';
import { PinLockOverlay } from './components/PinLockOverlay';
import { DownloadsView } from './components/DownloadsView';

const VideoPlayer = lazy(() =>
  import('./components/VideoPlayer').then((m) => ({ default: m.VideoPlayer })),
);

const DEFAULT_SITES: SiteMeta[] = [
  { id: 'supjav', displayName: 'SupJav', subtitle: '日本 · 有码 / 无码', accent: '#FF4D6D' },
  { id: 'getav', displayName: 'GetAV', subtitle: '日本 · 中字 / 无码 / 4K', accent: '#10B981' },
  { id: 'javhd', displayName: 'JavHD', subtitle: '日本 · 会员站', accent: '#38BDF8' },
  { id: 'perverzija', displayName: 'Perverzija', subtitle: '欧美 · 片商 / 演员', accent: '#A855F7' },
  { id: 'all', displayName: '全站聚合', subtitle: '四站并发搜索', accent: '#F59E0B' },
];

export const App: React.FC = () => {
  // 鉴权与初始化状态
  const [authChecked, setAuthChecked] = useState(false);
  const [locked, setLocked] = useState(false);
  const [sites, setSites] = useState<SiteMeta[]>(DEFAULT_SITES);
  const [favorites, setFavorites] = useState<SavedVideo[]>([]);
  const [history, setHistory] = useState<SavedVideo[]>([]);
  const [downloads, setDownloads] = useState<DownloadTask[]>([]);
  const [diskSpace, setDiskSpace] = useState<DiskSpaceInfo | null>(null);
  const [progressMap, setProgressMap] = useState<Record<string, WatchProgress>>({});
  const [searchHistory, setSearchHistory] = useState<string[]>([]);
  const [proxy, setProxy] = useState<ProxyConfig>({
    enabled: false,
    type: 'HTTP',
    host: '127.0.0.1',
    port: 7890,
  });
  const [playerPrefs, setPlayerPrefs] = useState<PlayerPrefs>({
    longPressSpeed: 2.0,
    defaultPlayer: 'builtin',
    customScheme: 'myplayer://play?url={url}',
  });
  const [wumaDomain, setWumaDomain] = useState<string | null>(null);
  const [remoteConfig, setRemoteConfig] = useState<RemoteConfig | null>(null);
  const [hasPin, setHasPin] = useState(false);

  // 导航与列表状态
  const [tab, setTab] = useState<'discover' | 'library' | 'downloads'>('discover');
  const [libraryTab, setLibraryTab] = useState<'favorites' | 'history'>('favorites');
  const [activeSite, setActiveSite] = useState<string>('supjav');
  const [searchInput, setSearchInput] = useState('');
  const [activeQuery, setActiveQuery] = useState('');
  const [showSearchHistory, setShowSearchHistory] = useState(false);

  const [cards, setCards] = useState<VideoCardType[]>([]);
  const [page, setPage] = useState(1);
  const [hasMore, setHasMore] = useState(false);
  const [loading, setLoading] = useState(false);
  const [loadingMore, setLoadingMore] = useState(false);
  const [listError, setListError] = useState<string | null>(null);
  const [aggCounts, setAggCounts] = useState<Record<string, number> | null>(null);

  // 弹窗状态
  const [selectedCard, setSelectedCard] = useState<VideoCardType | null>(null);
  const [playerSession, setPlayerSession] = useState<{
    card: VideoCardType;
    streams: PlayStream[];
    streamIndex: number;
    progress?: WatchProgress | null;
  } | null>(null);
  const [showSettings, setShowSettings] = useState(false);
  const [showBackTop, setShowBackTop] = useState(false);

  const sentinelRef = useRef<HTMLDivElement>(null);
  const requestSeqRef = useRef(0);

  const applyBootstrap = useCallback((data: BootstrapData) => {
    if (data.sites?.length) setSites(data.sites);
    setFavorites(data.favorites || []);
    setHistory(data.history || []);
    setDownloads(data.downloads || []);
    if (data.disk) setDiskSpace(data.disk);
    setProgressMap(data.progress || {});
    setSearchHistory(data.searchHistory || []);
    if (data.proxy) setProxy(data.proxy);
    if (data.playerPrefs) setPlayerPrefs(data.playerPrefs);
    setWumaDomain(data.wumaDomain || null);
    setRemoteConfig(data.remoteConfig || null);
    setHasPin(Boolean(data.hasPin));
  }, []);

  const initApp = useCallback(async () => {
    try {
      const status = await api.authStatus();
      setHasPin(status.hasPin);
      if (status.hasPin && !status.unlocked) {
        setLocked(true);
        setAuthChecked(true);
        return;
      }
      setLocked(false);
      const boot = await api.bootstrap();
      applyBootstrap(boot);
    } catch {
      // 网络暂不可用时不阻塞 UI
    } finally {
      setAuthChecked(true);
    }
  }, [applyBootstrap]);

  useEffect(() => {
    initApp();
  }, [initApp]);

  // 拉取列表或搜索
  const fetchFeed = useCallback(
    async (site: string, query: string, targetPage: number, append: boolean) => {
      if (site === 'all' && !query.trim()) {
        setCards([]);
        setHasMore(false);
        setListError(null);
        setAggCounts(null);
        setLoading(false);
        setLoadingMore(false);
        return;
      }

      const seq = ++requestSeqRef.current;
      if (append) setLoadingMore(true);
      else {
        setLoading(true);
        setListError(null);
        setAggCounts(null);
      }

      try {
        const res = query.trim()
          ? await api.search(site, query.trim(), targetPage)
          : await api.list(site, targetPage);
        if (seq !== requestSeqRef.current) return;

        setCards((prev) => {
          if (!append) return res.cards;
          const seen = new Set(prev.map((c) => `${c.site}:${c.id}`));
          const merged = [...prev];
          for (const c of res.cards) {
            const k = `${c.site}:${c.id}`;
            if (!seen.has(k)) {
              seen.add(k);
              merged.push(c);
            }
          }
          return merged;
        });
        setPage(targetPage);
        setHasMore(Boolean(res.nextPage));
        if ('counts' in res && res.counts) setAggCounts(res.counts as Record<string, number>);

        if (query.trim() && targetPage === 1) {
          setSearchHistory((prev) => [query.trim(), ...prev.filter((x) => x !== query.trim())].slice(0, 15));
        }
      } catch (err) {
        if (seq !== requestSeqRef.current) return;
        setListError(err instanceof Error ? err.message : '加载失败，请检查网络或代理设置');
      } finally {
        if (seq === requestSeqRef.current) {
          setLoading(false);
          setLoadingMore(false);
        }
      }
    },
    [],
  );

  useEffect(() => {
    if (!authChecked || locked) return;
    fetchFeed(activeSite, activeQuery, 1, false);
  }, [authChecked, locked, activeSite, activeQuery, fetchFeed]);

  // 无限滚动观察器
  useEffect(() => {
    const el = sentinelRef.current;
    if (!el || tab !== 'discover' || !hasMore || loading || loadingMore) return;
    const obs = new IntersectionObserver(
      (entries) => {
        if (entries[0]?.isIntersecting) {
          fetchFeed(activeSite, activeQuery, page + 1, true);
        }
      },
      { rootMargin: '320px' },
    );
    obs.observe(el);
    return () => obs.disconnect();
  }, [tab, hasMore, loading, loadingMore, activeSite, activeQuery, page, fetchFeed]);

  // 返回顶部按钮显隐
  useEffect(() => {
    const onScroll = () => setShowBackTop(window.scrollY > 500);
    window.addEventListener('scroll', onScroll, { passive: true });
    return () => window.removeEventListener('scroll', onScroll);
  }, []);

  // 当存在进行中的下载任务或处于「下载」标签页时，自动轮询同步实时下载进度与速度
  const hasActiveDownloads = downloads.some(
    (t) => t.status === 'queued' || t.status === 'downloading' || t.status === 'remuxing',
  );
  useEffect(() => {
    if (!authChecked || locked) return;
    if (!hasActiveDownloads && tab !== 'downloads') return;
    const timer = window.setInterval(() => {
      api
        .listDownloads()
        .then((res) => {
          setDownloads(res.downloads || []);
          if (res.disk) setDiskSpace(res.disk);
        })
        .catch(() => {});
    }, 1200);
    return () => window.clearInterval(timer);
  }, [authChecked, locked, hasActiveDownloads, tab]);

  const handleStartDownload = useCallback(
    async (card: VideoCardType, stream: PlayStream, meta?: VideoMetaSnapshot | null) => {
      const res = await api.createDownload(card, stream, meta);
      setDownloads(res.downloads || []);
      if (res.disk) setDiskSpace(res.disk);
    },
    [],
  );

  const handlePlayOffline = useCallback(
    (task: DownloadTask) => {
      if (!task.streamUrl) return;
      if (playerPrefs.defaultPlayer && playerPrefs.defaultPlayer !== 'builtin') {
        const opt = EXTERNAL_PLAYERS.find((p) => p.id === playerPrefs.defaultPlayer);
        if (opt) {
          window.location.href = opt.buildUrl(
            toAbsoluteProxyUrl(task.streamUrl),
            playerPrefs.customScheme,
          );
          return;
        }
      }
      const key = `${task.card.site}:${task.card.id}`;
      setPlayerSession({
        card: task.card,
        streams: [
          {
            label: `本地离线文件 · ${task.stream.label}`,
            url: task.streamUrl,
            proxyUrl: task.streamUrl,
            type: 'mp4',
          },
        ],
        streamIndex: 0,
        progress: progressMap[key] || null,
      });
    },
    [playerPrefs, progressMap],
  );

  const handleSearchSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    setShowSearchHistory(false);
    setTab('discover');
    setActiveQuery(searchInput.trim());
  };

  const triggerKeywordSearch = (kw: string) => {
    setSearchInput(kw);
    setActiveQuery(kw);
    setShowSearchHistory(false);
    setTab('discover');
  };

  const handlePlayFromDetail = (detail: VideoDetail, streams: PlayStream[], streamIndex: number) => {
    const key = `${detail.card.site}:${detail.card.id}`;
    setPlayerSession({
      card: detail.card,
      streams,
      streamIndex,
      progress: detail.progress || progressMap[key] || null,
    });
    // 刷新一下历史记录
    api
      .bootstrap()
      .then((b) => {
        setHistory(b.history || []);
        setProgressMap(b.progress || {});
      })
      .catch(() => {});
  };

  const handleProgressUpdated = useCallback(
    (site: string, id: string, position: number, duration: number) => {
      setProgressMap((prev) => ({
        ...prev,
        [`${site}:${id}`]: { position, duration, updatedAt: Date.now() },
      }));
    },
    [],
  );

  const handleDeleteSaved = async (card: VideoCardType) => {
    try {
      if (libraryTab === 'favorites') {
        const res = await api.removeFavorite(card.site, card.id);
        setFavorites(res.favorites);
      } else {
        const res = await api.removeHistory(card.site, card.id);
        setHistory(res.history);
        setProgressMap(res.progress);
      }
    } catch {
      // ignore
    }
  };

  const handleClearLibrary = async () => {
    try {
      if (libraryTab === 'favorites') {
        const res = await api.removeFavorite();
        setFavorites(res.favorites);
      } else {
        const res = await api.removeHistory();
        setHistory(res.history);
        setProgressMap(res.progress);
      }
    } catch {
      // ignore
    }
  };

  if (!authChecked) {
    return (
      <div className="flex min-h-screen items-center justify-center bg-[#0B0D12] text-zinc-400">
        <Loader2 className="h-7 w-7 animate-spin text-[#FF4D6D]" />
      </div>
    );
  }

  if (locked) {
    return (
      <PinLockOverlay
        onUnlocked={() => {
          setLocked(false);
          api.bootstrap().then(applyBootstrap).catch(() => {});
        }}
      />
    );
  }

  const libraryItems = libraryTab === 'favorites' ? favorites : history;
  const activeDownloadCount = downloads.filter(
    (t) => t.status === 'queued' || t.status === 'downloading' || t.status === 'remuxing',
  ).length;

  return (
    <div className="min-h-screen bg-[#0B0D12] text-[#F1F3F9]">
      {/* 顶部粘性导航栏 */}
      <header className="sticky top-0 z-30 border-b border-white/[0.06] bg-[#0B0D12]/85 backdrop-blur-xl">
        <div className="mx-auto flex max-w-7xl flex-wrap items-center gap-3 px-4 py-3">
          {/* Brand */}
          <button
            type="button"
            onClick={() => {
              setTab('discover');
              setActiveQuery('');
              setSearchInput('');
              window.scrollTo({ top: 0, behavior: 'smooth' });
            }}
            className="flex items-center gap-2.5 text-left"
          >
            <div className="flex h-9 w-9 items-center justify-center rounded-xl bg-gradient-to-br from-[#FF4D6D] to-[#B81D4E] text-white shadow-[0_4px_16px_rgba(255,77,109,0.35)]">
              <Film className="h-5 w-5" />
            </div>
            <div className="leading-tight">
              <div className="text-sm font-extrabold tracking-wider text-white">INSAV</div>
              <div className="text-[10px] font-medium text-zinc-400">Web Cinema</div>
            </div>
          </button>

          {/* 发现 / 片库 切换 */}
          <nav className="ml-1 flex items-center rounded-xl border border-[#222634] bg-[#131620] p-1">
            <button
              type="button"
              onClick={() => setTab('discover')}
              className={`inline-flex items-center gap-1.5 rounded-lg px-3 py-1.5 text-xs font-semibold transition ${
                tab === 'discover'
                  ? 'bg-[#FF4D6D] text-white'
                  : 'text-zinc-400 hover:text-white'
              }`}
            >
              <Compass className="h-3.5 w-3.5" />
              发现
            </button>
            <button
              type="button"
              onClick={() => setTab('library')}
              className={`inline-flex items-center gap-1.5 rounded-lg px-3 py-1.5 text-xs font-semibold transition ${
                tab === 'library'
                  ? 'bg-[#FF4D6D] text-white'
                  : 'text-zinc-400 hover:text-white'
              }`}
            >
              <Bookmark className="h-3.5 w-3.5" />
              片库
              {favorites.length > 0 && (
                <span className="rounded-full bg-black/25 px-1.5 text-[10px]">
                  {favorites.length}
                </span>
              )}
            </button>
            <button
              type="button"
              onClick={() => setTab('downloads')}
              className={`inline-flex items-center gap-1.5 rounded-lg px-3 py-1.5 text-xs font-semibold transition ${
                tab === 'downloads'
                  ? 'bg-[#FF4D6D] text-white'
                  : 'text-zinc-400 hover:text-white'
              }`}
            >
              <Download className="h-3.5 w-3.5" />
              下载
              {activeDownloadCount > 0 ? (
                <span className="inline-flex items-center gap-1 rounded-full bg-emerald-500/25 px-1.5 text-[10px] text-emerald-300">
                  <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-emerald-400" />
                  {activeDownloadCount}
                </span>
              ) : (
                downloads.length > 0 && (
                  <span className="rounded-full bg-black/25 px-1.5 text-[10px]">
                    {downloads.length}
                  </span>
                )
              )}
            </button>
          </nav>

          {/* 搜索栏 */}
          <form
            onSubmit={handleSearchSubmit}
            className="relative order-last w-full flex-1 sm:order-none sm:w-auto sm:max-w-md sm:ml-auto"
          >
            <Search className="pointer-events-none absolute left-3.5 top-1/2 h-4 w-4 -translate-y-1/2 text-zinc-500" />
            <input
              type="text"
              value={searchInput}
              onFocus={() => setShowSearchHistory(true)}
              onBlur={() => window.setTimeout(() => setShowSearchHistory(false), 180)}
              onChange={(e) => setSearchInput(e.target.value)}
              placeholder="搜索番号、演员或关键词..."
              className="w-full rounded-xl border border-[#242836] bg-[#141720] py-2 pl-10 pr-9 text-xs text-white placeholder:text-zinc-500 transition focus:border-[#FF4D6D] focus:outline-none"
            />
            {searchInput && (
              <button
                type="button"
                onClick={() => {
                  setSearchInput('');
                  setActiveQuery('');
                }}
                className="absolute right-2.5 top-1/2 -translate-y-1/2 rounded-full p-1 text-zinc-400 hover:text-white"
              >
                <X className="h-3.5 w-3.5" />
              </button>
            )}

            {/* 搜索历史下拉 */}
            {showSearchHistory && searchHistory.length > 0 && (
              <div className="absolute inset-x-0 top-11 z-40 rounded-2xl border border-[#242836] bg-[#141720]/98 p-3 shadow-2xl backdrop-blur-xl">
                <div className="mb-2 flex items-center justify-between text-[11px] text-zinc-400">
                  <span>最近搜索</span>
                  <button
                    type="button"
                    onMouseDown={(e) => e.preventDefault()}
                    onClick={() => {
                      api.clearSearchHistory().then((r) => setSearchHistory(r.searchHistory)).catch(() => {});
                    }}
                    className="text-zinc-500 hover:text-red-400"
                  >
                    清空
                  </button>
                </div>
                <div className="flex flex-wrap gap-1.5">
                  {searchHistory.map((item) => (
                    <button
                      key={item}
                      type="button"
                      onMouseDown={(e) => e.preventDefault()}
                      onClick={() => triggerKeywordSearch(item)}
                      className="rounded-lg bg-white/5 px-2.5 py-1 text-xs text-zinc-200 transition hover:bg-[#FF4D6D]/20 hover:text-[#FF859B]"
                    >
                      {item}
                    </button>
                  ))}
                </div>
              </div>
            )}
          </form>

          {/* 右侧：代理状态 & 设置 */}
          <div className="ml-auto flex items-center gap-2 sm:ml-0">
            <button
              type="button"
              onClick={() => setShowSettings(true)}
              className={`hidden items-center gap-1.5 rounded-xl border px-2.5 py-1.5 text-[11px] font-medium transition md:inline-flex ${
                proxy.enabled
                  ? 'border-emerald-500/30 bg-emerald-500/10 text-emerald-300'
                  : 'border-[#242836] bg-[#141720] text-zinc-400 hover:text-white'
              }`}
              title="代理设置"
            >
              <Globe className="h-3.5 w-3.5" />
              {proxy.enabled ? `${proxy.type} ${proxy.host}:${proxy.port}` : '直连模式'}
            </button>
            <button
              type="button"
              onClick={() => setShowSettings(true)}
              className="flex h-9 w-9 items-center justify-center rounded-xl border border-[#242836] bg-[#141720] text-zinc-300 transition hover:border-[#3A4259] hover:text-white"
              title="系统设置"
            >
              <Settings className="h-4 w-4" />
            </button>
          </div>
        </div>
      </header>

      {/* 主体内容 */}
      <main className="mx-auto max-w-7xl px-4 py-5">
        {/* 远程公告 */}
        {remoteConfig?.notice && tab === 'discover' && (
          <div className="mb-4 flex items-center gap-2.5 rounded-2xl border border-[#FF4D6D]/20 bg-[#FF4D6D]/8 px-4 py-2.5 text-xs text-zinc-200">
            <Megaphone className="h-4 w-4 shrink-0 text-[#FF4D6D]" />
            <span>{remoteConfig.notice}</span>
          </div>
        )}

        {tab === 'discover' ? (
          <>
            {/* 站点切换栏 */}
            <div className="mb-5 flex items-center gap-2 overflow-x-auto pb-1">
              {sites.map((s) => {
                const active = activeSite === s.id;
                return (
                  <button
                    key={s.id}
                    type="button"
                    onClick={() => setActiveSite(s.id)}
                    className={`group flex shrink-0 items-center gap-2 rounded-2xl border px-4 py-2 text-xs font-semibold transition ${
                      active
                        ? 'border-[#FF4D6D]/60 bg-[#FF4D6D]/15 text-white shadow-[0_4px_16px_rgba(255,77,109,0.18)]'
                        : 'border-[#222634] bg-[#141720] text-zinc-400 hover:border-[#32384D] hover:text-zinc-200'
                    }`}
                  >
                    <span
                      className="h-2 w-2 rounded-full"
                      style={{ backgroundColor: s.accent }}
                    />
                    <span>{s.displayName}</span>
                  </button>
                );
              })}

              {activeQuery && (
                <div className="ml-auto flex shrink-0 items-center gap-2 rounded-xl bg-white/5 px-3 py-1.5 text-xs text-zinc-300">
                  <span>搜索: “{activeQuery}”</span>
                  <button
                    type="button"
                    onClick={() => {
                      setActiveQuery('');
                      setSearchInput('');
                    }}
                    className="text-zinc-400 hover:text-white"
                  >
                    <X className="h-3.5 w-3.5" />
                  </button>
                </div>
              )}
            </div>

            {/* 聚合搜索各站命中统计 */}
            {activeSite === 'all' && aggCounts && (
              <div className="mb-4 flex flex-wrap items-center gap-2 text-xs text-zinc-400">
                <span>各站命中：</span>
                {Object.entries(aggCounts).map(([siteId, count]) => (
                  <span
                    key={siteId}
                    className="rounded-lg border border-[#242836] bg-[#141720] px-2.5 py-1 text-zinc-200"
                  >
                    {siteId}: <strong className="text-[#FF6B85]">{count}</strong>
                  </span>
                ))}
              </div>
            )}

            {/* 全站聚合未输入关键词引导 */}
            {activeSite === 'all' && !activeQuery ? (
              <div className="flex flex-col items-center justify-center rounded-3xl border border-dashed border-[#262B3B] bg-[#11141C] px-6 py-16 text-center">
                <Search className="h-10 w-10 text-amber-400/80" />
                <h3 className="mt-3 text-base font-semibold text-white">四站并发聚合搜索</h3>
                <p className="mt-1 max-w-md text-xs text-zinc-400">
                  在顶部搜索框输入番号、演员或关键词，将同时查询 SupJav、GetAV、JavHD、Perverzija 并去重汇总。
                </p>
                {searchHistory.length > 0 && (
                  <div className="mt-5 flex flex-wrap justify-center gap-2">
                    {searchHistory.slice(0, 8).map((kw) => (
                      <button
                        key={kw}
                        type="button"
                        onClick={() => triggerKeywordSearch(kw)}
                        className="rounded-xl border border-[#262B3B] bg-[#171B26] px-3 py-1.5 text-xs text-zinc-200 hover:border-[#FF4D6D]/50 hover:text-white"
                      >
                        {kw}
                      </button>
                    ))}
                  </div>
                )}
              </div>
            ) : loading ? (
              <div className="grid grid-cols-2 gap-3.5 sm:grid-cols-3 lg:grid-cols-4">
                {Array.from({ length: 12 }).map((_, i) => (
                  <VideoCardSkeleton key={i} />
                ))}
              </div>
            ) : listError ? (
              <div className="flex flex-col items-center justify-center rounded-3xl border border-red-500/20 bg-[#141720] px-6 py-16 text-center">
                <AlertTriangle className="h-10 w-10 text-red-400" />
                <p className="mt-3 text-sm font-medium text-zinc-200">{listError}</p>
                <div className="mt-4 flex gap-2.5">
                  <button
                    type="button"
                    onClick={() => fetchFeed(activeSite, activeQuery, 1, false)}
                    className="inline-flex items-center gap-1.5 rounded-xl bg-[#FF4D6D] px-4 py-2 text-xs font-semibold text-white hover:bg-[#ff375b]"
                  >
                    <RefreshCw className="h-3.5 w-3.5" />
                    重试
                  </button>
                  <button
                    type="button"
                    onClick={() => setShowSettings(true)}
                    className="rounded-xl border border-[#2A3042] bg-[#1A1E2B] px-4 py-2 text-xs font-medium text-zinc-200 hover:text-white"
                  >
                    检查代理设置
                  </button>
                </div>
              </div>
            ) : cards.length === 0 ? (
              <div className="flex flex-col items-center justify-center rounded-3xl border border-[#222634] bg-[#12151E] px-6 py-16 text-center">
                <Film className="h-9 w-9 text-zinc-600" />
                <p className="mt-3 text-sm text-zinc-400">暂无匹配内容</p>
              </div>
            ) : (
              <>
                <div className="grid grid-cols-2 gap-3.5 sm:grid-cols-3 lg:grid-cols-4">
                  {cards.map((card) => (
                    <VideoCard
                      key={`${card.site}:${card.id}`}
                      card={card}
                      progress={progressMap[`${card.site}:${card.id}`]}
                      showSiteBadge={activeSite === 'all'}
                      onClick={setSelectedCard}
                    />
                  ))}
                </div>

                {/* 底部无限滚动哨兵 */}
                <div ref={sentinelRef} className="mt-8 flex justify-center py-4">
                  {loadingMore ? (
                    <div className="inline-flex items-center gap-2 text-xs text-zinc-400">
                      <Loader2 className="h-4 w-4 animate-spin text-[#FF4D6D]" />
                      正在加载第 {page + 1} 页...
                    </div>
                  ) : hasMore ? (
                    <button
                      type="button"
                      onClick={() => fetchFeed(activeSite, activeQuery, page + 1, true)}
                      className="rounded-xl border border-[#262B3B] bg-[#141720] px-5 py-2 text-xs font-medium text-zinc-300 hover:border-[#FF4D6D]/50 hover:text-white"
                    >
                      加载更多
                    </button>
                  ) : (
                    <span className="text-xs text-zinc-600">已经到底啦</span>
                  )}
                </div>
              </>
            )}
          </>
        ) : tab === 'downloads' ? (
          <DownloadsView
            downloads={downloads}
            disk={diskSpace}
            onPlayOffline={handlePlayOffline}
            onOpenDetail={setSelectedCard}
            onPause={(id) => {
              api.pauseDownload(id).then((r) => setDownloads(r.downloads)).catch(() => {});
            }}
            onResume={(id) => {
              api.resumeDownload(id).then((r) => setDownloads(r.downloads)).catch(() => {});
            }}
            onDelete={(id) => {
              api.deleteDownload(id).then((r) => setDownloads(r.downloads)).catch(() => {});
            }}
          />
        ) : (
          /* 片库页：收藏 & 历史 */
          <div>
            <div className="mb-5 flex flex-wrap items-center justify-between gap-3">
              <div className="flex items-center gap-2">
                <button
                  type="button"
                  onClick={() => setLibraryTab('favorites')}
                  className={`inline-flex items-center gap-1.5 rounded-2xl border px-4 py-2 text-xs font-semibold transition ${
                    libraryTab === 'favorites'
                      ? 'border-[#FF4D6D]/60 bg-[#FF4D6D]/15 text-white'
                      : 'border-[#222634] bg-[#141720] text-zinc-400 hover:text-white'
                  }`}
                >
                  <Bookmark className="h-3.5 w-3.5" />
                  我的收藏 ({favorites.length})
                </button>
                <button
                  type="button"
                  onClick={() => setLibraryTab('history')}
                  className={`inline-flex items-center gap-1.5 rounded-2xl border px-4 py-2 text-xs font-semibold transition ${
                    libraryTab === 'history'
                      ? 'border-[#FF4D6D]/60 bg-[#FF4D6D]/15 text-white'
                      : 'border-[#222634] bg-[#141720] text-zinc-400 hover:text-white'
                  }`}
                >
                  <History className="h-3.5 w-3.5" />
                  观看历史 ({history.length})
                </button>
              </div>

              {libraryItems.length > 0 && (
                <button
                  type="button"
                  onClick={handleClearLibrary}
                  className="inline-flex items-center gap-1.5 rounded-xl border border-red-500/25 bg-red-500/10 px-3 py-1.5 text-xs text-red-300 hover:bg-red-500/20"
                >
                  <Trash2 className="h-3.5 w-3.5" />
                  清空{libraryTab === 'favorites' ? '收藏' : '历史'}
                </button>
              )}
            </div>

            {libraryItems.length === 0 ? (
              <div className="flex flex-col items-center justify-center rounded-3xl border border-[#222634] bg-[#12151E] px-6 py-16 text-center">
                {libraryTab === 'favorites' ? (
                  <Bookmark className="h-9 w-9 text-zinc-600" />
                ) : (
                  <History className="h-9 w-9 text-zinc-600" />
                )}
                <p className="mt-3 text-sm text-zinc-400">
                  {libraryTab === 'favorites' ? '还没有收藏任何影片' : '暂无观看记录'}
                </p>
              </div>
            ) : (
              <div className="grid grid-cols-2 gap-3.5 sm:grid-cols-3 lg:grid-cols-4">
                {libraryItems.map((item) => (
                  <VideoCard
                    key={`${item.card.site}:${item.card.id}`}
                    card={item.card}
                    progress={progressMap[`${item.card.site}:${item.card.id}`]}
                    showSiteBadge
                    onClick={setSelectedCard}
                    onDelete={handleDeleteSaved}
                  />
                ))}
              </div>
            )}
          </div>
        )}
      </main>

      {/* 返回顶部按钮 */}
      {showBackTop && (
        <button
          type="button"
          onClick={() => window.scrollTo({ top: 0, behavior: 'smooth' })}
          className="fixed bottom-6 right-5 z-20 flex h-11 w-11 items-center justify-center rounded-full border border-white/10 bg-[#181C28]/90 text-white shadow-xl backdrop-blur-md transition hover:bg-[#FF4D6D]"
          title="返回顶部"
        >
          <ArrowUp className="h-5 w-5" />
        </button>
      )}

      {/* 详情弹窗 */}
      {selectedCard && (
        <DetailModal
          card={selectedCard}
          playerPrefs={playerPrefs}
          downloads={downloads}
          onClose={() => setSelectedCard(null)}
          onPlay={handlePlayFromDetail}
          onPlayOffline={handlePlayOffline}
          onStartDownload={handleStartDownload}
          onOpenDownloads={() => setTab('downloads')}
          onSearchTag={triggerKeywordSearch}
          onFavoriteChanged={(_isFav, nextFavs) => setFavorites(nextFavs)}
        />
      )}

      {/* 全屏视频播放器（按需懒加载 hls.js） */}
      {playerSession && (
        <Suspense
          fallback={
            <div className="fixed inset-0 z-50 flex items-center justify-center bg-black">
              <Loader2 className="h-8 w-8 animate-spin text-[#FF4D6D]" />
            </div>
          }
        >
          <VideoPlayer
            card={playerSession.card}
            streams={playerSession.streams}
            initialStreamIndex={playerSession.streamIndex}
            initialProgress={playerSession.progress}
            playerPrefs={playerPrefs}
            downloadTask={
              downloads.find(
                (t) =>
                  t.card.site === playerSession.card.site && t.card.id === playerSession.card.id,
              ) || null
            }
            onStartDownload={(stream) => handleStartDownload(playerSession.card, stream)}
            onClose={() => setPlayerSession(null)}
            onProgressUpdated={handleProgressUpdated}
          />
        </Suspense>
      )}

      {/* 系统设置弹窗 */}
      {showSettings && (
        <SettingsModal
          proxy={proxy}
          playerPrefs={playerPrefs}
          wumaDomain={wumaDomain}
          hasPin={hasPin}
          remoteConfig={remoteConfig}
          onClose={() => setShowSettings(false)}
          onProxySaved={(p) => {
            setProxy(p);
            fetchFeed(activeSite, activeQuery, 1, false);
          }}
          onPlayerPrefsSaved={setPlayerPrefs}
          onWumaUpdated={setWumaDomain}
          onPinUpdated={setHasPin}
          onRemoteConfigUpdated={setRemoteConfig}
          onBackupImported={({ favorites: favs, history: hist, progress: prog }) => {
            setFavorites(favs);
            setHistory(hist);
            setProgressMap(prog);
          }}
        />
      )}
    </div>
  );
};
export default App;
