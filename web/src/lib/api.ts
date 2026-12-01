export interface VideoCard {
  site: string;
  id: string;
  title: string;
  url: string;
  cover?: string | null;
  duration?: string | null;
  isPremium?: boolean;
  code?: string | null;
}

export interface VideoDetail {
  card: VideoCard;
  rawCard?: VideoCard;
  actresses: string[];
  tags: string[];
  studio?: string | null;
  releaseDate?: string | null;
  description?: string | null;
  embedUrl?: string | null;
  isFavorite?: boolean;
  progress?: WatchProgress | null;
}

export interface PlayStream {
  label: string;
  url: string;
  proxyUrl: string;
  type: 'hls' | 'mp4' | 'webview' | 'embed';
  quality?: number | null;
  referer?: string | null;
}

export interface PlayResult {
  site: string;
  id: string;
  streams: PlayStream[];
}

export interface SubtitleItem {
  id: string;
  name: string;
  lang: string;
  url: string;
  vttUrl: string;
}

export interface SavedVideo {
  card: VideoCard;
  timestamp: number;
}

export interface WatchProgress {
  position: number;
  duration: number;
  updatedAt: number;
}

export interface ProxyConfig {
  enabled: boolean;
  type: 'HTTP' | 'SOCKS';
  host: string;
  port: number;
  username?: string;
  password?: string;
}

export interface PlayerPrefs {
  longPressSpeed: number;
  defaultPlayer: string;
  customScheme: string;
  downloadConcurrency?: number;
  maxConcurrentTasks?: number;
  exportNfoAndPoster?: boolean;
}

export interface VideoMetaSnapshot {
  actresses?: string[];
  tags?: string[];
  studio?: string | null;
  releaseDate?: string | null;
  description?: string | null;
}

export interface DiskSpaceInfo {
  freeBytes: number;
  totalBytes: number;
}

export type DownloadStatus =
  | 'queued'
  | 'downloading'
  | 'remuxing'
  | 'paused'
  | 'completed'
  | 'failed'
  | 'canceled';

export interface DownloadTask {
  id: string;
  card: VideoCard;
  stream: PlayStream;
  status: DownloadStatus;
  progress: number;
  downloadedBytes: number;
  totalBytes?: number | null;
  speedBytesPerSec: number;
  completedSegments: number;
  totalSegments: number;
  fileName?: string | null;
  fileSize?: number | null;
  mimeType?: string | null;
  meta?: VideoMetaSnapshot | null;
  hasNfo?: boolean;
  error?: string | null;
  createdAt: number;
  updatedAt: number;
  exportName: string;
  streamUrl: string | null;
  downloadUrl: string | null;
}

export interface RemoteConfig {
  schema: number;
  notice?: string;
  hosts: Record<string, string[]>;
  wumaSeedPages?: string[];
}

export interface SiteMeta {
  id: string;
  displayName: string;
  subtitle: string;
  accent: string;
}

export interface BootstrapData {
  sites: SiteMeta[];
  favorites: SavedVideo[];
  history: SavedVideo[];
  downloads: DownloadTask[];
  disk?: DiskSpaceInfo | null;
  progress: Record<string, WatchProgress>;
  searchHistory: string[];
  proxy: ProxyConfig;
  playerPrefs: PlayerPrefs;
  siteLines: Record<string, number>;
  wumaDomain: string | null;
  remoteConfig: RemoteConfig | null;
  hasPin: boolean;
}

async function requestJson<T>(url: string, init?: RequestInit): Promise<T> {
  const res = await fetch(url, {
    ...init,
    headers: {
      'Content-Type': 'application/json',
      ...(init?.headers || {}),
    },
  });
  const data = await res.json().catch(() => ({}));
  if (!res.ok) {
    throw new Error(data?.error || data?.message || `HTTP ${res.status}`);
  }
  return data as T;
}

export const api = {
  authStatus: () => requestJson<{ hasPin: boolean; unlocked: boolean }>('/api/auth/status'),
  verifyPin: (pin: string) =>
    requestJson<{ ok: boolean; unlocked: boolean }>('/api/auth/verify', {
      method: 'POST',
      body: JSON.stringify({ pin }),
    }),
  bootstrap: () => requestJson<BootstrapData>('/api/bootstrap'),
  list: (site: string, page = 1) =>
    requestJson<{ cards: VideoCard[]; nextPage: string | null; currentPage: number }>(
      `/api/list?site=${encodeURIComponent(site)}&page=${page}`,
    ),
  search: (site: string, q: string, page = 1) =>
    requestJson<{
      cards: VideoCard[];
      nextPage: string | null;
      currentPage: number;
      counts?: Record<string, number>;
    }>(`/api/search?site=${encodeURIComponent(site)}&q=${encodeURIComponent(q)}&page=${page}`),
  detail: (site: string, url: string) =>
    requestJson<VideoDetail>(
      `/api/detail?site=${encodeURIComponent(site)}&url=${encodeURIComponent(url)}`,
    ),
  resolvePlay: (site: string, detail: VideoDetail) =>
    requestJson<PlayResult>('/api/play', {
      method: 'POST',
      body: JSON.stringify({
        site,
        detail: { ...detail, card: detail.rawCard || detail.card },
      }),
    }),
  probeStreams: (streams: PlayStream[]) =>
    requestJson<{ results: Array<{ url: string; reachable: boolean; latencyMs: number }> }>(
      '/api/probe',
      {
        method: 'POST',
        body: JSON.stringify({ streams }),
      },
    ),
  subtitles: (q: string) =>
    requestJson<{ subtitles: SubtitleItem[] }>(`/api/subtitles?q=${encodeURIComponent(q)}`),
  toggleFavorite: (card: VideoCard) =>
    requestJson<{ isFavorite: boolean; favorites: SavedVideo[] }>('/api/favorites/toggle', {
      method: 'POST',
      body: JSON.stringify({ card }),
    }),
  removeFavorite: (site?: string, id?: string) =>
    requestJson<{ favorites: SavedVideo[] }>(
      site && id
        ? `/api/favorites?site=${encodeURIComponent(site)}&id=${encodeURIComponent(id)}`
        : '/api/favorites',
      { method: 'DELETE' },
    ),
  removeHistory: (site?: string, id?: string) =>
    requestJson<{ history: SavedVideo[]; progress: Record<string, WatchProgress> }>(
      site && id
        ? `/api/history?site=${encodeURIComponent(site)}&id=${encodeURIComponent(id)}`
        : '/api/history',
      { method: 'DELETE' },
    ),
  saveProgress: (site: string, id: string, position: number, duration: number) =>
    requestJson<{ ok: boolean }>('/api/progress', {
      method: 'POST',
      body: JSON.stringify({ site, id, position, duration }),
    }),
  clearSearchHistory: () =>
    requestJson<{ searchHistory: string[] }>('/api/search-history', { method: 'DELETE' }),
  listDownloads: () =>
    requestJson<{ downloads: DownloadTask[]; disk?: DiskSpaceInfo | null }>('/api/downloads'),
  createDownload: (card: VideoCard, stream: PlayStream, meta?: VideoMetaSnapshot | null) =>
    requestJson<{ task: DownloadTask; downloads: DownloadTask[]; disk?: DiskSpaceInfo | null }>(
      '/api/downloads',
      {
        method: 'POST',
        body: JSON.stringify({ card, stream, meta }),
      },
    ),
  pauseDownload: (id: string) =>
    requestJson<{ task: DownloadTask; downloads: DownloadTask[] }>(
      `/api/downloads/${encodeURIComponent(id)}/pause`,
      { method: 'POST' },
    ),
  resumeDownload: (id: string, stream?: PlayStream) =>
    requestJson<{ task: DownloadTask; downloads: DownloadTask[] }>(
      `/api/downloads/${encodeURIComponent(id)}/resume`,
      {
        method: 'POST',
        body: JSON.stringify(stream ? { stream } : {}),
      },
    ),
  cancelDownload: (id: string) =>
    requestJson<{ task: DownloadTask; downloads: DownloadTask[] }>(
      `/api/downloads/${encodeURIComponent(id)}/pause`,
      { method: 'POST' },
    ),
  retryDownload: (id: string, stream?: PlayStream) =>
    requestJson<{ task: DownloadTask; downloads: DownloadTask[] }>(
      `/api/downloads/${encodeURIComponent(id)}/resume`,
      {
        method: 'POST',
        body: JSON.stringify(stream ? { stream } : {}),
      },
    ),
  deleteDownload: (id: string) =>
    requestJson<{ downloads: DownloadTask[] }>(`/api/downloads/${encodeURIComponent(id)}`, {
      method: 'DELETE',
    }),
  saveProxy: (proxy: ProxyConfig) =>
    requestJson<{ proxy: ProxyConfig }>('/api/settings/proxy', {
      method: 'POST',
      body: JSON.stringify(proxy),
    }),
  testProxy: (proxy: ProxyConfig) =>
    requestJson<{ success: boolean; latencyMs: number; message: string }>(
      '/api/settings/proxy/test',
      {
        method: 'POST',
        body: JSON.stringify(proxy),
      },
    ),
  savePlayerPrefs: (prefs: Partial<PlayerPrefs>) =>
    requestJson<{ playerPrefs: PlayerPrefs }>('/api/settings/player', {
      method: 'POST',
      body: JSON.stringify(prefs),
    }),
  saveSiteLine: (site: string, lineIndex: number) =>
    requestJson<{ siteLines: Record<string, number> }>('/api/settings/line', {
      method: 'POST',
      body: JSON.stringify({ site, lineIndex }),
    }),
  savePin: (pin: string) =>
    requestJson<{ hasPin: boolean }>('/api/settings/pin', {
      method: 'POST',
      body: JSON.stringify({ pin }),
    }),
  discoverWuma: () =>
    requestJson<{ domain: string }>('/api/wuma/discover', { method: 'POST' }),
  refreshConfig: () =>
    requestJson<{ remoteConfig: RemoteConfig }>('/api/config/refresh', { method: 'POST' }),
  exportBackup: () => requestJson<Record<string, unknown>>('/api/backup/export'),
  importBackup: (payload: unknown) =>
    requestJson<{
      ok: boolean;
      favoritesCount: number;
      historyCount: number;
      favorites: SavedVideo[];
      history: SavedVideo[];
      progress: Record<string, WatchProgress>;
    }>('/api/backup/import', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
};

export interface ExternalPlayerOption {
  id: string;
  label: string;
  platform: string;
  buildUrl: (absoluteStreamUrl: string, customTemplate?: string) => string;
}

/** 对齐 iOS PlayerRouting.swift 与全平台外部播放器 URL Scheme */
export const EXTERNAL_PLAYERS: ExternalPlayerOption[] = [
  {
    id: 'builtin',
    label: '网页内置播放器',
    platform: '全平台',
    buildUrl: (u) => u,
  },
  {
    id: 'iina',
    label: 'IINA',
    platform: 'macOS',
    buildUrl: (u) => `iina://weblink?url=${encodeURIComponent(u)}`,
  },
  {
    id: 'infuse',
    label: 'Infuse',
    platform: 'iOS / macOS / Apple TV',
    buildUrl: (u) => `infuse://x-callback-url/play?url=${encodeURIComponent(u)}`,
  },
  {
    id: 'vidhub',
    label: 'VidHub',
    platform: 'iOS / macOS',
    buildUrl: (u) => `open-vidhub://x-callback-url/play?url=${encodeURIComponent(u)}`,
  },
  {
    id: 'senplayer',
    label: 'SenPlayer',
    platform: 'iOS',
    buildUrl: (u) => `SenPlayer://x-callback-url/play?url=${encodeURIComponent(u)}`,
  },
  {
    id: 'vlc',
    label: 'VLC',
    platform: 'iOS / Android / 桌面',
    buildUrl: (u) => `vlc://${u}`,
  },
  {
    id: 'nplayer',
    label: 'nPlayer',
    platform: 'iOS / Android',
    buildUrl: (u) => `nplayer-${u}`,
  },
  {
    id: 'mxplayer',
    label: 'MX Player',
    platform: 'Android',
    buildUrl: (u) =>
      `intent:${u}#Intent;package=com.mxtech.videoplayer.ad;type=application/x-mpegURL;end`,
  },
  {
    id: 'custom',
    label: '自定义 Scheme',
    platform: '自定义',
    buildUrl: (u, tpl = 'myplayer://play?url={url}') =>
      tpl.includes('{url}') ? tpl.replace('{url}', encodeURIComponent(u)) : `${tpl}${encodeURIComponent(u)}`,
  },
];

export function toAbsoluteProxyUrl(proxyOrHttpUrl: string): string {
  if (proxyOrHttpUrl.startsWith('http://') || proxyOrHttpUrl.startsWith('https://')) {
    return proxyOrHttpUrl;
  }
  return `${window.location.origin}${proxyOrHttpUrl.startsWith('/') ? '' : '/'}${proxyOrHttpUrl}`;
}
