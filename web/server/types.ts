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
  actresses: string[];
  tags: string[];
  studio?: string | null;
  releaseDate?: string | null;
  description?: string | null;
  embedUrl?: string | null;
}

export interface PlayStream {
  label: string;
  url: string;
  type: 'hls' | 'mp4' | 'webview' | 'embed';
  quality?: number | null;
  referer?: string | null;
  headers?: Record<string, string>;
}

export interface PlayResult {
  site: string;
  id: string;
  streams: PlayStream[];
  subtitleHint?: string | null;
}

export interface VideoPage {
  cards: VideoCard[];
  nextPage?: string | null;
  currentPage: number;
  totalPages?: number | null;
}

export interface ProxyConfig {
  enabled: boolean;
  type: 'HTTP' | 'SOCKS';
  host: string;
  port: number;
  username?: string;
  password?: string;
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
  progress: number; // 0 ~ 100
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
}

export interface RemoteConfig {
  schema: number;
  notice?: string;
  hosts: Record<string, string[]>;
  wumaSeedPages?: string[];
  update?: {
    version: string;
    build: number;
    url: string;
    notes?: string;
  };
}

export interface SiteMeta {
  id: string;
  displayName: string;
  subtitle: string;
  accent: string;
}

export const SITE_METAS: SiteMeta[] = [
  { id: 'supjav', displayName: 'SupJav', subtitle: '日本 · 有码 / 无码', accent: '#FF4D6D' },
  { id: 'getav', displayName: 'GetAV', subtitle: '日本 · 中字 / 无码 / 4K', accent: '#10B981' },
  { id: 'javhd', displayName: 'JavHD', subtitle: '日本 · 会员站', accent: '#38BDF8' },
  { id: 'perverzija', displayName: 'Perverzija', subtitle: '欧美 · 片商 / 演员', accent: '#A855F7' },
  { id: 'all', displayName: '全站聚合', subtitle: '四站并发搜索', accent: '#F59E0B' },
];

const BLACKLIST = new Set([
  'HERE', 'THE', 'AND', 'FOR', 'WITH', 'FROM', 'THIS', 'THAT', 'WHAT', 'WHEN', 'HTTP', 'HTML',
]);

/** 从任意文本提取番号，如 "AST-039"、"SSIS 123"、"FC2-PPV-123456" */
export function parseJavCode(text?: string | null): string | null {
  if (!text) return null;
  const upper = text.trim().toUpperCase();
  const fc2 = /(?:^|[^A-Z])(FC2)[\s_-]?PPV[\s_-]?(\d{4,8})(?![0-9])/.exec(upper);
  if (fc2) {
    return `FC2-PPV-${fc2[2]}`;
  }
  const m = /(?:^|[^A-Za-z])([A-Z]{2,6})[-_ ]?(\d{2,5})(?![0-9])/.exec(upper);
  if (!m) return null;
  const prefix = m[1];
  const num = m[2];
  if (BLACKLIST.has(prefix)) return null;
  return `${prefix}-${num}`;
}
