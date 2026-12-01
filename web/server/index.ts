import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';
import { Readable } from 'node:stream';
import { Hono } from 'hono';
import { getCookie, setCookie } from 'hono/cookie';
import { serve } from '@hono/node-server';
import { DownloadTask, PlayStream, SITE_METAS, VideoCard, VideoDetail } from './types.js';
import { store } from './store.js';
import { proxyApp, encodeUrlParam } from './proxy.js';
import { repository } from './parsers/registry.js';
import { wumaDiscovery } from './parsers/wuma.js';
import { searchSubtitles } from './parsers/subtitles.js';
import { testProxyConnection } from './net/http.js';
import { buildExportFilename, downloadManager, getDiskSpaceInfo } from './downloader.js';

const app = new Hono();

function decorateCardCover(card: VideoCard): VideoCard {
  if (!card.cover || card.cover.startsWith('/proxy/')) return card;
  return {
    ...card,
    cover: `/proxy/img?u=${encodeUrlParam(card.cover)}`,
  };
}

function decorateDownloadTask(task: DownloadTask) {
  const ext = task.fileName ? path.extname(task.fileName) || '.mp4' : '.mp4';
  const exportName = buildExportFilename(task.card, ext, task.fileName);
  const ready = task.status === 'completed' && Boolean(downloadManager.getTaskFilePath(task));
  return {
    ...task,
    card: decorateCardCover(task.card),
    exportName,
    streamUrl: ready ? `/api/downloads/${encodeURIComponent(task.id)}/file` : null,
    downloadUrl: ready ? `/api/downloads/${encodeURIComponent(task.id)}/file?download=1` : null,
  };
}

const SESSION_SECRET = crypto.randomBytes(32);

function signPinToken(pin: string): string {
  return crypto.createHmac('sha256', SESSION_SECRET).update(pin).digest('hex');
}

function safeEqualStr(a: string, b: string): boolean {
  const bufA = Buffer.from(a);
  const bufB = Buffer.from(b);
  if (bufA.length !== bufB.length) return false;
  return crypto.timingSafeEqual(bufA, bufB);
}

function isUnlocked(c: any): boolean {
  const pin = store.getState().pinCode;
  if (!pin) return true;
  const headerPin = c.req.header('x-insav-pin') || '';
  if (headerPin && safeEqualStr(headerPin, pin)) return true;
  const cookieToken = getCookie(c, 'insav_pin') || '';
  const expectedToken = signPinToken(pin);
  return Boolean(cookieToken) && (safeEqualStr(cookieToken, expectedToken) || safeEqualStr(cookieToken, pin));
}

// PIN 隐私锁中间件（开启 PIN 时保护业务 API 与媒体反代）
app.use('*', async (c, next) => {
  const p = c.req.path;
  if (
    p === '/api/auth/status' ||
    p === '/api/auth/verify' ||
    (!p.startsWith('/api/') && !p.startsWith('/proxy/'))
  ) {
    return next();
  }
  if (!isUnlocked(c)) {
    return c.json({ error: 'PIN_REQUIRED', message: '请输入访问口令解锁' }, 401);
  }
  return next();
});

// 挂载媒体反代路由 /proxy/*
app.route('/proxy', proxyApp);

// ---------- 鉴权 & 初始化 ----------
app.get('/api/auth/status', (c) => {
  const pin = store.getState().pinCode;
  return c.json({
    hasPin: Boolean(pin),
    unlocked: isUnlocked(c),
  });
});

app.post('/api/auth/verify', async (c) => {
  const body = await c.req.json().catch(() => ({}));
  const input = String(body?.pin || '').trim();
  const pin = store.getState().pinCode;
  if (!pin || safeEqualStr(input, pin)) {
    if (pin) {
      setCookie(c, 'insav_pin', signPinToken(pin), {
        path: '/',
        httpOnly: true,
        maxAge: 30 * 86400,
        sameSite: 'Lax',
      });
    }
    return c.json({ ok: true, unlocked: true });
  }
  return c.json({ ok: false, message: '口令错误' }, 403);
});

app.get('/api/bootstrap', async (c) => {
  const st = store.getState();
  // 后台异步加载一次远程配置
  if (!st.remoteConfig) {
    repository.loadRemoteConfig().catch(() => {});
  }
  return c.json({
    sites: SITE_METAS,
    favorites: st.favorites.map((v) => ({ ...v, card: decorateCardCover(v.card) })),
    history: st.history.map((v) => ({ ...v, card: decorateCardCover(v.card) })),
    downloads: downloadManager.listTasks().map(decorateDownloadTask),
    disk: getDiskSpaceInfo(),
    progress: st.progress,
    searchHistory: st.searchHistory,
    proxy: st.proxy,
    playerPrefs: st.playerPrefs,
    siteLines: st.siteLines,
    wumaDomain: st.wumaDomain,
    remoteConfig: st.remoteConfig,
    hasPin: Boolean(st.pinCode),
  });
});

// ---------- 列表 / 搜索 / 聚合 ----------
app.get('/api/list', async (c) => {
  const site = c.req.query('site') || 'supjav';
  const page = Math.max(1, parseInt(c.req.query('page') || '1', 10) || 1);
  try {
    const res = await repository.latest(site, page);
    return c.json({
      ...res,
      cards: res.cards.map(decorateCardCover),
    });
  } catch (err: any) {
    return c.json({ error: err?.message || '列表加载失败' }, 502);
  }
});

app.get('/api/search', async (c) => {
  const site = c.req.query('site') || 'supjav';
  const q = (c.req.query('q') || '').trim();
  const page = Math.max(1, parseInt(c.req.query('page') || '1', 10) || 1);
  if (!q) {
    return c.json({ cards: [], currentPage: 1, nextPage: null, counts: {} });
  }
  store.addSearchQuery(q);

  try {
    if (site === 'all') {
      const agg = await repository.aggregateSearch(q);
      return c.json({
        cards: agg.cards.map(decorateCardCover),
        counts: agg.counts,
        currentPage: 1,
        nextPage: null,
      });
    }
    const res = await repository.search(site, q, page);
    return c.json({
      ...res,
      cards: res.cards.map(decorateCardCover),
    });
  } catch (err: any) {
    return c.json({ error: err?.message || '搜索失败' }, 502);
  }
});

// ---------- 详情 / 播放解析 / 测速 / 字幕 ----------
app.get('/api/detail', async (c) => {
  const site = c.req.query('site') || 'supjav';
  const url = c.req.query('url') || '';
  if (!url) return c.json({ error: '缺少详情 URL' }, 400);

  try {
    const detail = await repository.detail(site, url);
    return c.json({
      ...detail,
      rawCard: detail.card,
      card: decorateCardCover(detail.card),
      isFavorite: store.isFavorite(detail.card.site, detail.card.id),
      progress: store.getProgress(detail.card.site, detail.card.id),
    });
  } catch (err: any) {
    return c.json({ error: err?.message || '详情加载失败' }, 502);
  }
});

app.post('/api/play', async (c) => {
  try {
    const body = await c.req.json();
    const site: string = body.site || 'supjav';
    const detail: VideoDetail = body.detail;
    if (!detail?.card?.url) {
      return c.json({ error: '无效的详情参数' }, 400);
    }

    // 记录观看历史（存储原始图片 URL 或反代 URL 均可）
    store.recordHistory(detail.card);

    const playResult = await repository.resolvePlay(site, detail);
    const decoratedStreams = playResult.streams.map((s) => {
      if (s.type === 'embed' || s.type === 'webview') {
        return { ...s, proxyUrl: s.url };
      }
      const refParam = s.referer ? `&ref=${encodeURIComponent(s.referer)}` : '';
      const endpoint = s.type === 'mp4' ? '/proxy/seg' : '/proxy/hls';
      return {
        ...s,
        proxyUrl: `${endpoint}?u=${encodeUrlParam(s.url)}${refParam}`,
      };
    });

    return c.json({
      ...playResult,
      streams: decoratedStreams,
    });
  } catch (err: any) {
    return c.json({ error: err?.message || '播放地址解析失败' }, 502);
  }
});

app.post('/api/probe', async (c) => {
  try {
    const body = await c.req.json();
    const streams = Array.isArray(body?.streams) ? body.streams : [];
    const results = await repository.probeStreams(streams);
    return c.json({ results });
  } catch (err: any) {
    return c.json({ error: err?.message || '测速失败' }, 500);
  }
});

app.get('/api/subtitles', async (c) => {
  const q = (c.req.query('q') || '').trim();
  if (!q) return c.json({ subtitles: [] });
  const list = await searchSubtitles(q);
  return c.json({
    subtitles: list.map((item) => ({
      ...item,
      vttUrl: `/proxy/sub?u=${encodeUrlParam(item.url)}`,
    })),
  });
});

// ---------- 片库（收藏 / 历史 / 续播进度） ----------
app.post('/api/favorites/toggle', async (c) => {
  const body = await c.req.json();
  const card: VideoCard = body.card;
  if (!card?.site || !card?.id) return c.json({ error: '无效卡片' }, 400);
  const isFavorite = store.toggleFavorite(card);
  return c.json({
    isFavorite,
    favorites: store.getState().favorites.map((v) => ({ ...v, card: decorateCardCover(v.card) })),
  });
});

app.delete('/api/favorites', (c) => {
  const site = c.req.query('site');
  const id = c.req.query('id');
  if (site && id) {
    store.removeFavorite(site, id);
  } else {
    store.clearFavorites();
  }
  return c.json({
    favorites: store.getState().favorites.map((v) => ({ ...v, card: decorateCardCover(v.card) })),
  });
});

app.delete('/api/history', (c) => {
  const site = c.req.query('site');
  const id = c.req.query('id');
  if (site && id) {
    store.removeHistory(site, id);
  } else {
    store.clearHistory();
  }
  return c.json({
    history: store.getState().history.map((v) => ({ ...v, card: decorateCardCover(v.card) })),
    progress: store.getState().progress,
  });
});

app.post('/api/progress', async (c) => {
  const body = await c.req.json().catch(() => ({}));
  const { site, id, position, duration } = body;
  if (site && id && typeof position === 'number') {
    store.updateProgress(site, id, position, Number(duration || 0));
  }
  return c.json({ ok: true });
});

app.delete('/api/search-history', (c) => {
  store.clearSearchHistory();
  return c.json({ searchHistory: [] });
});

// ---------- 离线下载管理与本地文件流 ----------
app.get('/api/downloads', (c) => {
  return c.json({
    downloads: downloadManager.listTasks().map(decorateDownloadTask),
    disk: getDiskSpaceInfo(),
  });
});

app.post('/api/downloads', async (c) => {
  try {
    const body = await c.req.json();
    const card: VideoCard = body?.card;
    const stream: PlayStream = body?.stream;
    const meta = body?.meta || null;
    if (!card?.site || !card?.id || !stream?.url) {
      return c.json({ error: '缺少影片或线路信息' }, 400);
    }
    const task = downloadManager.enqueue(card, stream, meta);
    return c.json({
      task: decorateDownloadTask(task),
      downloads: downloadManager.listTasks().map(decorateDownloadTask),
      disk: getDiskSpaceInfo(),
    });
  } catch (err: any) {
    return c.json({ error: err?.message || '创建下载任务失败' }, 400);
  }
});

app.post('/api/downloads/:id/pause', (c) => {
  const id = c.req.param('id');
  const task = downloadManager.pause(id);
  if (!task) return c.json({ error: '下载任务不存在' }, 404);
  return c.json({
    task: decorateDownloadTask(task),
    downloads: downloadManager.listTasks().map(decorateDownloadTask),
  });
});

app.post('/api/downloads/:id/cancel', (c) => {
  const id = c.req.param('id');
  const task = downloadManager.pause(id);
  if (!task) return c.json({ error: '下载任务不存在' }, 404);
  return c.json({
    task: decorateDownloadTask(task),
    downloads: downloadManager.listTasks().map(decorateDownloadTask),
  });
});

app.post('/api/downloads/:id/resume', async (c) => {
  const id = c.req.param('id');
  const body = await c.req.json().catch(() => ({}));
  const task = downloadManager.resume(id, body?.stream);
  if (!task) return c.json({ error: '下载任务不存在' }, 404);
  return c.json({
    task: decorateDownloadTask(task),
    downloads: downloadManager.listTasks().map(decorateDownloadTask),
  });
});

app.post('/api/downloads/:id/retry', async (c) => {
  const id = c.req.param('id');
  const body = await c.req.json().catch(() => ({}));
  const task = downloadManager.resume(id, body?.stream);
  if (!task) return c.json({ error: '下载任务不存在' }, 404);
  return c.json({
    task: decorateDownloadTask(task),
    downloads: downloadManager.listTasks().map(decorateDownloadTask),
  });
});

app.delete('/api/downloads/:id', (c) => {
  const id = c.req.param('id');
  downloadManager.delete(id);
  return c.json({
    downloads: downloadManager.listTasks().map(decorateDownloadTask),
  });
});

app.get('/api/downloads/:id/file', (c) => {
  const id = c.req.param('id');
  const task = downloadManager.getTask(id);
  if (!task) return c.text('Download task not found', 404);

  const filePath = downloadManager.getTaskFilePath(task);
  if (!filePath) return c.text('Downloaded file not found on disk', 404);

  const stat = fs.statSync(filePath);
  const totalSize = stat.size;
  const ext = path.extname(filePath).toLowerCase();
  const contentType = task.mimeType || (ext === '.ts' ? 'video/mp2t' : 'video/mp4');
  const exportName = buildExportFilename(task.card, ext || '.mp4', task.fileName);
  const isAttachment = c.req.query('download') === '1';

  const baseHeaders: Record<string, string> = {
    'Content-Type': contentType,
    'Accept-Ranges': 'bytes',
    'Access-Control-Allow-Origin': '*',
  };

  if (isAttachment) {
    const asciiSafe = exportName.replace(/[^\x20-\x7E]/g, '_').replace(/"/g, '');
    baseHeaders['Content-Disposition'] =
      `attachment; filename="${asciiSafe || `video${ext || '.mp4'}`}"; filename*=UTF-8''${encodeURIComponent(exportName)}`;
  }

  const range = c.req.header('range');
  if (range) {
    const m = /bytes=(\d*)-(\d*)/.exec(range);
    if (m) {
      const start = m[1] ? parseInt(m[1], 10) : 0;
      const end = m[2] ? Math.min(totalSize - 1, parseInt(m[2], 10)) : totalSize - 1;
      if (start >= 0 && start <= end && start < totalSize) {
        const chunkSize = end - start + 1;
        const stream = fs.createReadStream(filePath, { start, end });
        return new Response(Readable.toWeb(stream) as any, {
          status: 206,
          headers: {
            ...baseHeaders,
            'Content-Range': `bytes ${start}-${end}/${totalSize}`,
            'Content-Length': String(chunkSize),
          },
        });
      }
    }
  }

  const stream = fs.createReadStream(filePath);
  return new Response(Readable.toWeb(stream) as any, {
    status: 200,
    headers: {
      ...baseHeaders,
      'Content-Length': String(totalSize),
    },
  });
});

// ---------- 设置 / 代理 / 无码站发现 ----------
app.post('/api/settings/proxy', async (c) => {
  const proxy = await c.req.json();
  store.setProxy({
    enabled: Boolean(proxy.enabled),
    type: proxy.type === 'SOCKS' ? 'SOCKS' : 'HTTP',
    host: String(proxy.host || '').trim(),
    port: parseInt(String(proxy.port || '7890'), 10) || 7890,
    username: String(proxy.username || '').trim(),
    password: String(proxy.password || ''),
  });
  return c.json({ proxy: store.getState().proxy });
});

app.post('/api/settings/proxy/test', async (c) => {
  const proxy = await c.req.json();
  const result = await testProxyConnection({
    enabled: true,
    type: proxy.type === 'SOCKS' ? 'SOCKS' : 'HTTP',
    host: String(proxy.host || '').trim(),
    port: parseInt(String(proxy.port || '7890'), 10) || 7890,
    username: String(proxy.username || '').trim(),
    password: String(proxy.password || ''),
  });
  return c.json(result);
});

app.post('/api/settings/player', async (c) => {
  const prefs = await c.req.json();
  store.setPlayerPrefs(prefs);
  downloadManager.notifySettingsChanged();
  return c.json({ playerPrefs: store.getState().playerPrefs });
});

app.post('/api/settings/line', async (c) => {
  const { site, lineIndex } = await c.req.json();
  if (site) store.setSiteLine(site, Number(lineIndex || 0));
  return c.json({ siteLines: store.getState().siteLines });
});

app.post('/api/settings/pin', async (c) => {
  const { pin } = await c.req.json();
  const cleanPin = String(pin || '').trim();
  store.setPinCode(cleanPin);
  if (cleanPin) {
    setCookie(c, 'insav_pin', signPinToken(cleanPin), {
      path: '/',
      httpOnly: true,
      maxAge: 30 * 86400,
      sameSite: 'Lax',
    });
  }
  return c.json({ hasPin: Boolean(cleanPin) });
});

app.post('/api/wuma/discover', async (c) => {
  try {
    const domain = await wumaDiscovery.discover(true);
    return c.json({ domain });
  } catch (err: any) {
    return c.json({ error: err?.message || '自动发现失败' }, 502);
  }
});

app.post('/api/config/refresh', async (c) => {
  const cfg = await repository.loadRemoteConfig(true);
  return c.json({ remoteConfig: cfg });
});

// ---------- 片库备份导出 / 恢复导入（同时支持 Android 客户端双向同步） ----------
app.get('/api/backup/export', (c) => {
  return c.json(store.exportBackup());
});

app.post('/api/backup/import', async (c) => {
  try {
    const payload = await c.req.json();
    const stats = store.importBackup(payload);
    const st = store.getState();
    return c.json({
      ok: true,
      ...stats,
      favorites: st.favorites.map((v) => ({ ...v, card: decorateCardCover(v.card) })),
      history: st.history.map((v) => ({ ...v, card: decorateCardCover(v.card) })),
      progress: st.progress,
      backup: store.exportBackup(),
    });
  } catch (err: any) {
    return c.json({ error: err?.message || '备份导入失败' }, 400);
  }
});

// ---------- 生产环境静态文件托管 ----------
const DIST_DIR = path.resolve(process.cwd(), 'dist');
app.get('*', async (c) => {
  if (!fs.existsSync(DIST_DIR)) {
    return c.text('INSAV API Server running. Run `pnpm dev` or `pnpm build`.', 200);
  }
  const reqPath = c.req.path === '/' ? '/index.html' : c.req.path;
  const filePath = path.join(DIST_DIR, reqPath);
  const safePath = filePath.startsWith(DIST_DIR) && fs.existsSync(filePath) && fs.statSync(filePath).isFile()
    ? filePath
    : path.join(DIST_DIR, 'index.html');

  const ext = path.extname(safePath).toLowerCase();
  const mimeMap: Record<string, string> = {
    '.html': 'text/html; charset=utf-8',
    '.js': 'application/javascript; charset=utf-8',
    '.css': 'text/css; charset=utf-8',
    '.json': 'application/json; charset=utf-8',
    '.webmanifest': 'application/manifest+json; charset=utf-8',
    '.svg': 'image/svg+xml',
    '.png': 'image/png',
    '.ico': 'image/x-icon',
  };
  const content = await fs.promises.readFile(safePath);
  const isHashedAsset = safePath.includes(`${path.sep}assets${path.sep}`);
  return new Response(content, {
    status: 200,
    headers: {
      'Content-Type': mimeMap[ext] || 'application/octet-stream',
      'Cache-Control': isHashedAsset ? 'public, max-age=31536000, immutable' : 'no-cache',
    },
  });
});

const PORT = parseInt(process.env.PORT || '3880', 10) || 3880;

// 防止单个上游 CDN 连接重置（如 ECONNRESET / TLS 握手中断）导致整个常驻服务退出
process.on('unhandledRejection', (reason: any) => {
  console.warn('[Server] Ignored unhandled rejection:', reason?.message || reason);
});
process.on('uncaughtException', (err: any) => {
  console.warn('[Server] Ignored uncaught exception:', err?.message || err);
});

serve({ fetch: app.fetch, port: PORT, hostname: '0.0.0.0' }, () => {
  const nets = os.networkInterfaces();
  const lanIps: string[] = [];
  for (const list of Object.values(nets)) {
    for (const net of list || []) {
      if (net.family === 'IPv4' && !net.internal) lanIps.push(net.address);
    }
  }
  console.log(`\n🎬 INSAV Web Server started:`);
  console.log(`   Local:   http://127.0.0.1:${PORT}`);
  lanIps.forEach((ip) => console.log(`   LAN:     http://${ip}:${PORT}`));
});
