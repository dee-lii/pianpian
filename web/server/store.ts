import fs from 'node:fs';
import path from 'node:path';
import {
  DownloadTask,
  PlayerPrefs,
  ProxyConfig,
  RemoteConfig,
  SavedVideo,
  VideoCard,
  WatchProgress,
} from './types.js';

export interface StoreSchema {
  favorites: SavedVideo[];
  history: SavedVideo[];
  progress: Record<string, WatchProgress>;
  searchHistory: string[];
  downloads: DownloadTask[];
  proxy: ProxyConfig;
  playerPrefs: PlayerPrefs;
  siteLines: Record<string, number>;
  wumaDomain: string | null;
  pinCode: string;
  cookies: Record<string, string>;
  remoteConfig: RemoteConfig | null;
}

const DEFAULT_STORE: StoreSchema = {
  favorites: [],
  history: [],
  progress: {},
  searchHistory: [],
  downloads: [],
  proxy: {
    enabled: false,
    type: 'HTTP',
    host: '127.0.0.1',
    port: 7890,
    username: '',
    password: '',
  },
  playerPrefs: {
    longPressSpeed: 2.0,
    defaultPlayer: 'builtin',
    customScheme: 'myplayer://play?url={url}',
    downloadConcurrency: 8,
    maxConcurrentTasks: 2,
    exportNfoAndPoster: true,
  },
  siteLines: {},
  wumaDomain: null,
  pinCode: (process.env.INSAV_PIN || '').trim(),
  cookies: {},
  remoteConfig: null,
};

const DATA_DIR = path.resolve(process.cwd(), 'data');
const STORE_PATH = path.join(DATA_DIR, 'store.json');

class AppStore {
  private state: StoreSchema;
  private saveTimer: NodeJS.Timeout | null = null;
  private dirty = false;
  private writing = false;

  constructor() {
    this.state = this.load();
    const flushSyncOnExit = () => {
      if (this.dirty) {
        this.saveSync();
      }
    };
    process.once('exit', flushSyncOnExit);
    process.once('SIGINT', () => {
      flushSyncOnExit();
      process.exit(0);
    });
    process.once('SIGTERM', () => {
      flushSyncOnExit();
      process.exit(0);
    });
  }

  private load(): StoreSchema {
    try {
      if (!fs.existsSync(STORE_PATH)) {
        return structuredClone(DEFAULT_STORE);
      }
      const raw = fs.readFileSync(STORE_PATH, 'utf-8');
      const parsed = JSON.parse(raw);
      return {
        ...structuredClone(DEFAULT_STORE),
        ...parsed,
        proxy: { ...DEFAULT_STORE.proxy, ...(parsed.proxy || {}) },
        playerPrefs: { ...DEFAULT_STORE.playerPrefs, ...(parsed.playerPrefs || {}) },
      };
    } catch {
      return structuredClone(DEFAULT_STORE);
    }
  }

  private saveSync(): void {
    try {
      if (this.saveTimer) {
        clearTimeout(this.saveTimer);
        this.saveTimer = null;
      }
      this.dirty = false;
      if (!fs.existsSync(DATA_DIR)) {
        fs.mkdirSync(DATA_DIR, { recursive: true });
      }
      const tmpPath = `${STORE_PATH}.tmp`;
      fs.writeFileSync(tmpPath, JSON.stringify(this.state, null, 2), 'utf-8');
      fs.renameSync(tmpPath, STORE_PATH);
    } catch (err) {
      console.error('[Store] Failed to persist store.json:', err);
    }
  }

  /** 异步防抖合并写入（150ms），避免高频下载/播放进度更新阻塞主事件循环 */
  private save(): void {
    this.dirty = true;
    if (this.saveTimer) return;
    this.saveTimer = setTimeout(async () => {
      this.saveTimer = null;
      if (!this.dirty || this.writing) return;
      this.writing = true;
      this.dirty = false;
      try {
        await fs.promises.mkdir(DATA_DIR, { recursive: true });
        const tmpPath = `${STORE_PATH}.tmp`;
        await fs.promises.writeFile(tmpPath, JSON.stringify(this.state, null, 2), 'utf-8');
        await fs.promises.rename(tmpPath, STORE_PATH);
      } catch (err) {
        console.error('[Store] Async persist failed:', err);
      } finally {
        this.writing = false;
        if (this.dirty) this.save();
      }
    }, 150);
  }

  getState(): StoreSchema {
    return this.state;
  }

  // ---------- 收藏 ----------
  isFavorite(site: string, id: string): boolean {
    return this.state.favorites.some((v) => v.card.site === site && v.card.id === id);
  }

  toggleFavorite(card: VideoCard): boolean {
    const idx = this.state.favorites.findIndex(
      (v) => v.card.site === card.site && v.card.id === card.id,
    );
    let added = false;
    if (idx >= 0) {
      this.state.favorites.splice(idx, 1);
    } else {
      this.state.favorites.unshift({ card, timestamp: Date.now() });
      added = true;
    }
    this.save();
    return added;
  }

  removeFavorite(site: string, id: string): void {
    this.state.favorites = this.state.favorites.filter(
      (v) => !(v.card.site === site && v.card.id === id),
    );
    this.save();
  }

  clearFavorites(): void {
    this.state.favorites = [];
    this.save();
  }

  // ---------- 观看历史 & 续播进度 ----------
  recordHistory(card: VideoCard): void {
    this.state.history = [
      { card, timestamp: Date.now() },
      ...this.state.history.filter((v) => !(v.card.site === card.site && v.card.id === card.id)),
    ].slice(0, 120);
    this.save();
  }

  removeHistory(site: string, id: string): void {
    this.state.history = this.state.history.filter(
      (v) => !(v.card.site === site && v.card.id === id),
    );
    delete this.state.progress[`${site}:${id}`];
    this.save();
  }

  clearHistory(): void {
    this.state.history = [];
    this.state.progress = {};
    this.save();
  }

  updateProgress(site: string, id: string, position: number, duration: number): void {
    if (position <= 0) return;
    this.state.progress[`${site}:${id}`] = {
      position: Math.floor(position),
      duration: Math.floor(duration || 0),
      updatedAt: Date.now(),
    };
    this.save();
  }

  getProgress(site: string, id: string): WatchProgress | null {
    return this.state.progress[`${site}:${id}`] || null;
  }

  // ---------- 搜索历史 ----------
  addSearchQuery(q: string): void {
    const trimmed = q.trim();
    if (!trimmed) return;
    this.state.searchHistory = [
      trimmed,
      ...this.state.searchHistory.filter((item) => item.toLowerCase() !== trimmed.toLowerCase()),
    ].slice(0, 18);
    this.save();
  }

  clearSearchHistory(): void {
    this.state.searchHistory = [];
    this.save();
  }

  // ---------- 代理 / 偏好 / 线路 / PIN ----------
  setProxy(proxy: ProxyConfig): void {
    this.state.proxy = proxy;
    this.save();
  }

  setPlayerPrefs(prefs: Partial<PlayerPrefs>): void {
    this.state.playerPrefs = { ...this.state.playerPrefs, ...prefs };
    this.save();
  }

  setSiteLine(site: string, index: number): void {
    this.state.siteLines[site] = Math.max(0, index);
    this.save();
  }

  setWumaDomain(domain: string | null): void {
    this.state.wumaDomain = domain;
    this.save();
  }

  setPinCode(pin: string): void {
    this.state.pinCode = pin.trim();
    this.save();
  }

  setRemoteConfig(cfg: RemoteConfig): void {
    this.state.remoteConfig = cfg;
    this.save();
  }

  setCookieHeader(host: string, cookie: string): void {
    if (!cookie.trim()) {
      delete this.state.cookies[host];
    } else {
      this.state.cookies[host] = cookie.trim();
    }
    this.save();
  }

  clearCookies(): void {
    this.state.cookies = {};
    this.save();
  }

  // ---------- 离线下载任务 ----------
  getDownloads(): DownloadTask[] {
    return this.state.downloads;
  }

  upsertDownload(task: DownloadTask): void {
    const idx = this.state.downloads.findIndex((t) => t.id === task.id);
    if (idx >= 0) {
      this.state.downloads[idx] = task;
    } else {
      this.state.downloads.unshift(task);
    }
    this.save();
  }

  removeDownload(taskId: string): DownloadTask | null {
    const idx = this.state.downloads.findIndex((t) => t.id === taskId);
    if (idx < 0) return null;
    const [removed] = this.state.downloads.splice(idx, 1);
    this.save();
    return removed;
  }

  // ---------- 备份导出与去重合并恢复（同时供 Android 端双向同步使用） ----------
  exportBackup() {
    return {
      version: 1,
      exportedAt: Date.now(),
      favorites: this.state.favorites,
      history: this.state.history,
      progress: this.state.progress,
      searchHistory: this.state.searchHistory,
      playerPrefs: this.state.playerPrefs,
      siteLines: this.state.siteLines,
      wumaDomain: this.state.wumaDomain,
    };
  }

  importBackup(payload: any): { favoritesCount: number; historyCount: number } {
    if (!payload || typeof payload !== 'object') {
      throw new Error('无效的备份数据格式');
    }

    const mergeSavedList = (incoming: any[], current: SavedVideo[], limit: number): SavedVideo[] => {
      const map = new Map<string, SavedVideo>();
      for (const item of [...incoming, ...current]) {
        if (!item?.card?.site || !item?.card?.id) continue;
        const key = `${item.card.site}:${item.card.id}`;
        const prev = map.get(key);
        const ts = Number(item.timestamp || 0);
        if (!prev || ts > prev.timestamp) {
          map.set(key, { card: item.card, timestamp: ts || Date.now() });
        }
      }
      return Array.from(map.values())
        .sort((a, b) => b.timestamp - a.timestamp)
        .slice(0, limit);
    };

    if (Array.isArray(payload.favorites)) {
      this.state.favorites = mergeSavedList(payload.favorites, this.state.favorites, 500);
    }
    if (Array.isArray(payload.history)) {
      this.state.history = mergeSavedList(payload.history, this.state.history, 200);
    }
    if (payload.progress && typeof payload.progress === 'object') {
      for (const [k, val] of Object.entries(payload.progress as Record<string, WatchProgress>)) {
        if (!val || typeof val.position !== 'number') continue;
        const cur = this.state.progress[k];
        if (!cur || (val.updatedAt || 0) >= (cur.updatedAt || 0)) {
          this.state.progress[k] = {
            position: Math.floor(val.position),
            duration: Math.floor(val.duration || 0),
            updatedAt: Number(val.updatedAt || Date.now()),
          };
        }
      }
    }
    if (Array.isArray(payload.searchHistory)) {
      const seen = new Set<string>();
      const merged: string[] = [];
      for (const q of [...payload.searchHistory, ...this.state.searchHistory]) {
        const s = String(q || '').trim();
        if (!s || seen.has(s.toLowerCase())) continue;
        seen.add(s.toLowerCase());
        merged.push(s);
      }
      this.state.searchHistory = merged.slice(0, 20);
    }
    if (payload.wumaDomain && !this.state.wumaDomain) {
      this.state.wumaDomain = String(payload.wumaDomain);
    }

    this.save();
    return {
      favoritesCount: this.state.favorites.length,
      historyCount: this.state.history.length,
    };
  }
}

export const store = new AppStore();
