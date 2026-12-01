import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { spawn } from 'node:child_process';
import { HttpError, httpGetBuffer, httpStream, imageHeaders, refererFor } from './net/http.js';
import { decodeUrlParam } from './proxy.js';
import { repository } from './parsers/registry.js';
import { store } from './store.js';
import {
  parseJavCode,
  type DiskSpaceInfo,
  type DownloadTask,
  type PlayStream,
  type VideoCard,
  type VideoMetaSnapshot,
} from './types.js';

export const DOWNLOADS_DIR = path.resolve(process.cwd(), 'data', 'downloads');
const WORK_ROOT_DIR = path.join(DOWNLOADS_DIR, '.work');
const MIN_FREE_DISK_BYTES = 300 * 1024 * 1024; // 剩余空间低于 300MB 时阻止新建下载任务

const DEFAULT_MAX_TASKS = 2;
const DEFAULT_CONCURRENCY = 8;
const MP4_CHUNK_SIZE = 4 * 1024 * 1024; // 4MB 分块并发下载直链 MP4
const SEGMENT_MAX_RETRIES = 8;

function getDownloadConcurrency(): number {
  const raw = Number(store.getState().playerPrefs?.downloadConcurrency || DEFAULT_CONCURRENCY);
  return Math.max(2, Math.min(32, Math.floor(raw) || DEFAULT_CONCURRENCY));
}

function getMaxConcurrentTasks(): number {
  const raw = Number(store.getState().playerPrefs?.maxConcurrentTasks || DEFAULT_MAX_TASKS);
  return Math.max(1, Math.min(8, Math.floor(raw) || DEFAULT_MAX_TASKS));
}

interface HlsKeySpec {
  method: 'NONE' | 'AES-128';
  uri?: string;
  iv?: Buffer;
}

interface HlsSegmentSpec {
  index: number;
  seq: number;
  url: string;
  key: HlsKeySpec;
}

interface ParsedMediaPlaylist {
  initMapUrl?: string;
  initMapKey?: HlsKeySpec;
  segments: HlsSegmentSpec[];
}

function ensureDirs(): void {
  if (!fs.existsSync(DOWNLOADS_DIR)) {
    fs.mkdirSync(DOWNLOADS_DIR, { recursive: true });
  }
  if (!fs.existsSync(WORK_ROOT_DIR)) {
    fs.mkdirSync(WORK_ROOT_DIR, { recursive: true });
  }
}

function getTaskWorkDir(taskId: string): string {
  return path.join(WORK_ROOT_DIR, path.basename(taskId));
}

function segmentFileName(index: number): string {
  return `seg_${String(index).padStart(6, '0')}.bin`;
}

let ffmpegAvailableCache: boolean | null = null;
async function checkFfmpegAvailable(): Promise<boolean> {
  if (ffmpegAvailableCache !== null) return ffmpegAvailableCache;
  return new Promise((resolve) => {
    const proc = spawn('ffmpeg', ['-version'], { stdio: 'ignore' });
    proc.on('error', () => {
      ffmpegAvailableCache = false;
      resolve(false);
    });
    proc.on('close', (code) => {
      ffmpegAvailableCache = code === 0;
      resolve(code === 0);
    });
  });
}

function runFfmpegRemux(inputPath: string, outputPath: string, signal: AbortSignal): Promise<void> {
  return new Promise((resolve, reject) => {
    const args = [
      '-y',
      '-loglevel',
      'error',
      '-i',
      inputPath,
      '-c',
      'copy',
      '-bsf:a',
      'aac_adtstoasc',
      '-movflags',
      '+faststart',
      outputPath,
    ];
    const proc = spawn('ffmpeg', args, { stdio: ['ignore', 'ignore', 'pipe'] });
    let stderr = '';
    proc.stderr.on('data', (chunk) => {
      stderr += String(chunk);
    });
    const onAbort = () => {
      proc.kill('SIGKILL');
      reject(new Error('已暂停下载'));
    };
    signal.addEventListener('abort', onAbort, { once: true });

    proc.on('error', (err) => {
      signal.removeEventListener('abort', onAbort);
      reject(err);
    });
    proc.on('close', (code) => {
      signal.removeEventListener('abort', onAbort);
      if (code === 0) resolve();
      else reject(new Error(stderr.trim() || `ffmpeg exited with code ${code}`));
    });
  });
}

function buildHeaders(
  targetUrl: string,
  explicitReferer?: string | null,
  extraHeaders?: Record<string, string>,
): Record<string, string> {
  const ref = explicitReferer || refererFor(targetUrl);
  const headers: Record<string, string> = { ...(extraHeaders || {}) };
  if (ref) {
    headers.Referer = ref;
    try {
      headers.Origin = new URL(ref).origin;
    } catch {
      // ignore
    }
  }
  return headers;
}

function resolveUrl(raw: string, baseUrl: string): string {
  const trimmed = raw.trim();
  if (trimmed.startsWith('http://') || trimmed.startsWith('https://')) return trimmed;
  return new URL(trimmed, baseUrl).toString();
}

function parseAttributeList(attrText: string): Record<string, string> {
  const attrs: Record<string, string> = {};
  const re = /([A-Z0-9-]+)=("([^"]*)"|([^,]*))/gi;
  let m: RegExpExecArray | null;
  while ((m = re.exec(attrText)) !== null) {
    attrs[m[1].toUpperCase()] = m[3] !== undefined ? m[3] : m[4];
  }
  return attrs;
}

function parseIvHex(ivStr?: string): Buffer | undefined {
  if (!ivStr) return undefined;
  const clean = ivStr.trim().replace(/^0x/i, '').padStart(32, '0').slice(-32);
  if (!/^[0-9a-fA-F]{32}$/.test(clean)) return undefined;
  return Buffer.from(clean, 'hex');
}

function sequenceIv(seq: number): Buffer {
  const buf = Buffer.alloc(16, 0);
  buf.writeBigUInt64BE(BigInt(Math.max(0, seq)), 8);
  return buf;
}

function decryptAes128(data: Buffer, key: Buffer, iv: Buffer): Buffer {
  const decipher = crypto.createDecipheriv('aes-128-cbc', key, iv);
  return Buffer.concat([decipher.update(data), decipher.final()]);
}

/** 解析 Master Playlist，返回最高码率/分辨率子清单 URL */
function pickBestVariantFromMaster(masterText: string, baseUrl: string): string | null {
  const lines = masterText.split(/\r?\n/);
  const variants: Array<{ bandwidth: number; height: number; url: string }> = [];

  for (let i = 0; i < lines.length; i++) {
    const line = lines[i].trim();
    if (!line.startsWith('#EXT-X-STREAM-INF:')) continue;
    const attrs = parseAttributeList(line.slice('#EXT-X-STREAM-INF:'.length));
    const bw = parseInt(attrs.BANDWIDTH || attrs['AVERAGE-BANDWIDTH'] || '0', 10) || 0;
    let height = 0;
    if (attrs.RESOLUTION) {
      const rm = /(\d+)x(\d+)/i.exec(attrs.RESOLUTION);
      if (rm) height = parseInt(rm[2], 10) || 0;
    }
    for (let j = i + 1; j < lines.length; j++) {
      const next = lines[j].trim();
      if (!next) continue;
      if (next.startsWith('#')) break;
      variants.push({ bandwidth: bw, height, url: resolveUrl(next, baseUrl) });
      i = j;
      break;
    }
  }

  if (variants.length === 0) return null;
  variants.sort((a, b) => b.height - a.height || b.bandwidth - a.bandwidth);
  return variants[0].url;
}

/** 解析 Media Playlist 为有序分片与密钥信息 */
function parseMediaPlaylist(playlistText: string, baseUrl: string): ParsedMediaPlaylist {
  const lines = playlistText.split(/\r?\n/);
  let mediaSeq = 0;
  let currentKey: HlsKeySpec = { method: 'NONE' };
  let initMapUrl: string | undefined;
  let initMapKey: HlsKeySpec | undefined;
  const segments: HlsSegmentSpec[] = [];

  for (const rawLine of lines) {
    const line = rawLine.trim();
    if (!line) continue;

    if (line.startsWith('#EXT-X-MEDIA-SEQUENCE:')) {
      mediaSeq = parseInt(line.slice('#EXT-X-MEDIA-SEQUENCE:'.length).trim(), 10) || 0;
      continue;
    }

    if (line.startsWith('#EXT-X-KEY:')) {
      const attrs = parseAttributeList(line.slice('#EXT-X-KEY:'.length));
      const method = (attrs.METHOD || 'NONE').toUpperCase();
      if (method === 'NONE') {
        currentKey = { method: 'NONE' };
      } else if (method === 'AES-128' && attrs.URI) {
        currentKey = {
          method: 'AES-128',
          uri: resolveUrl(attrs.URI, baseUrl),
          iv: parseIvHex(attrs.IV),
        };
      } else {
        throw new Error(`暂不支持的 HLS 加密算法: ${method}`);
      }
      continue;
    }

    if (line.startsWith('#EXT-X-MAP:')) {
      const attrs = parseAttributeList(line.slice('#EXT-X-MAP:'.length));
      if (attrs.URI && !initMapUrl) {
        initMapUrl = resolveUrl(attrs.URI, baseUrl);
        initMapKey = { ...currentKey };
      }
      continue;
    }

    if (line.startsWith('#')) continue;

    const seq = mediaSeq + segments.length;
    segments.push({
      index: segments.length,
      seq,
      url: resolveUrl(line, baseUrl),
      key: { ...currentKey },
    });
  }

  return { initMapUrl, initMapKey, segments };
}

/** 优先提取标准番号（如 STAR-842 / FC2-PPV-123456），无番号时回退干净标题 */
export function resolveCanonicalBaseName(card: VideoCard): string {
  const code =
    parseJavCode(card.code) ||
    parseJavCode(card.id) ||
    parseJavCode(card.title) ||
    parseJavCode(card.url) ||
    (card.code ? card.code.trim().toUpperCase() : null);

  if (code) {
    return code.replace(/[\\/:*?"<>|\r\n]+/g, '-').trim();
  }

  const cleanTitle = (card.title || '')
    .replace(/[\\/:*?"<>|\r\n\t]+/g, ' ')
    .replace(/\s+/g, ' ')
    .trim()
    .slice(0, 55);
  if (cleanTitle) return cleanTitle;

  const cleanId = (card.id || 'video')
    .replace(/[^A-Za-z0-9_-]+/g, '-')
    .replace(/-+/g, '-')
    .replace(/^-|-$/g, '');
  return cleanId || 'video';
}

function allocateFinalFileName(card: VideoCard, ext: string): string {
  ensureDirs();
  const base = resolveCanonicalBaseName(card);
  const dotExt = ext.startsWith('.') ? ext : `.${ext}`;
  let candidate = `${base}${dotExt}`;
  let suffix = 2;
  while (fs.existsSync(path.join(DOWNLOADS_DIR, candidate)) && suffix < 1000) {
    candidate = `${base} (${suffix})${dotExt}`;
    suffix++;
  }
  return candidate;
}

export function getDiskSpaceInfo(): DiskSpaceInfo | null {
  try {
    ensureDirs();
    const st = fs.statfsSync(DOWNLOADS_DIR);
    const bsize = Number(st.bsize || 4096);
    return {
      freeBytes: Number(st.bavail) * bsize,
      totalBytes: Number(st.blocks) * bsize,
    };
  } catch {
    return null;
  }
}

function escapeXml(str?: string | null): string {
  if (!str) return '';
  return str
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&apos;');
}

function buildMovieNfoXml(
  card: VideoCard,
  meta: VideoMetaSnapshot | null | undefined,
  code: string | null,
  posterFileName?: string | null,
): string {
  const title = card.title || code || card.id;
  const displayTitle = code && !title.toUpperCase().includes(code) ? `${code} ${title}` : title;
  const releaseDate = meta?.releaseDate || '';
  const year = /^(\d{4})/.exec(releaseDate)?.[1] || '';
  const actresses = meta?.actresses || [];
  const tags = meta?.tags || [];

  const lines = [
    '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>',
    '<movie>',
    `  <title>${escapeXml(displayTitle)}</title>`,
    `  <originaltitle>${escapeXml(title)}</originaltitle>`,
  ];
  if (code) {
    lines.push(`  <num>${escapeXml(code)}</num>`);
    lines.push(`  <uniqueid type="jav" default="true">${escapeXml(code)}</uniqueid>`);
  }
  if (meta?.description) {
    lines.push(`  <plot>${escapeXml(meta.description)}</plot>`);
  }
  if (meta?.studio) {
    lines.push(`  <studio>${escapeXml(meta.studio)}</studio>`);
  }
  if (releaseDate) {
    lines.push(`  <premiered>${escapeXml(releaseDate)}</premiered>`);
    lines.push(`  <releasedate>${escapeXml(releaseDate)}</releasedate>`);
  }
  if (year) {
    lines.push(`  <year>${escapeXml(year)}</year>`);
  }
  if (posterFileName) {
    lines.push(`  <thumb aspect="poster">${escapeXml(posterFileName)}</thumb>`);
    lines.push(`  <fanart><thumb>${escapeXml(posterFileName)}</thumb></fanart>`);
  }
  for (const tag of tags) {
    lines.push(`  <genre>${escapeXml(tag)}</genre>`);
    lines.push(`  <tag>${escapeXml(tag)}</tag>`);
  }
  for (const name of actresses) {
    lines.push('  <actor>');
    lines.push(`    <name>${escapeXml(name)}</name>`);
    lines.push('  </actor>');
  }
  lines.push('</movie>', '');
  return lines.join('\n');
}

export function buildExportFilename(card: VideoCard, ext: string, savedFileName?: string | null): string {
  if (savedFileName && !savedFileName.startsWith('dl_')) {
    return path.basename(savedFileName);
  }
  const base = resolveCanonicalBaseName(card);
  const dotExt = ext.startsWith('.') ? ext : `.${ext}`;
  return `${base}${dotExt}`;
}

class DownloadManager {
  private controllers = new Map<string, AbortController>();
  private runningIds = new Set<string>();

  constructor() {
    ensureDirs();
    this.recoverInterruptedTasks();
  }

  /** 服务启动时：1. 将运行中任务置为 paused 保留断点；2. 自动将旧版 dl_xxx 乱码文件名迁移为番号文件名 */
  private recoverInterruptedTasks(): void {
    const list = store.getDownloads();
    for (const task of list) {
      if (task.status === 'queued' || task.status === 'downloading' || task.status === 'remuxing') {
        task.status = 'paused';
        task.speedBytesPerSec = 0;
        task.error = '已暂停（已保留断点缓存，点击继续即可接着下）';
        task.updatedAt = Date.now();
        store.upsertDownload(task);
      } else if (
        task.status === 'completed' &&
        task.fileName &&
        task.fileName.startsWith('dl_')
      ) {
        const oldPath = path.join(DOWNLOADS_DIR, path.basename(task.fileName));
        if (fs.existsSync(oldPath)) {
          const ext = path.extname(task.fileName) || '.mp4';
          const newName = allocateFinalFileName(task.card, ext);
          try {
            fs.renameSync(oldPath, path.join(DOWNLOADS_DIR, newName));
            task.fileName = newName;
            store.upsertDownload(task);
          } catch {
            // ignore
          }
        }
      }
    }
  }

  notifySettingsChanged(): void {
    this.schedule();
  }

  listTasks(): DownloadTask[] {
    return store.getDownloads();
  }

  getTask(taskId: string): DownloadTask | undefined {
    return store.getDownloads().find((t) => t.id === taskId);
  }

  getTaskFilePath(task: DownloadTask): string | null {
    if (!task.fileName) return null;
    const safeName = path.basename(task.fileName);
    const full = path.join(DOWNLOADS_DIR, safeName);
    return fs.existsSync(full) ? full : null;
  }

  enqueue(card: VideoCard, stream: PlayStream, meta?: VideoMetaSnapshot | null): DownloadTask {
    if (stream.type === 'embed' || stream.type === 'webview') {
      throw new Error('该线路为网页嵌入播放，暂不支持直接下载，请切换为 HLS / MP4 线路');
    }

    const disk = getDiskSpaceInfo();
    if (disk && disk.freeBytes > 0 && disk.freeBytes < MIN_FREE_DISK_BYTES) {
      throw new Error('宿主机磁盘剩余空间不足 300 MB，请清理空间后再创建下载任务');
    }

    // 检查是否已有相同站点+影片的任务：
    // - 若进行中或已完成，直接返回；
    // - 若之前暂停或网络中断失败，直接用最新流地址唤醒断点续传！
    const existing = store
      .getDownloads()
      .find((t) => t.card.site === card.site && t.card.id === card.id);
    if (existing) {
      if (meta && !existing.meta) {
        existing.meta = meta;
        store.upsertDownload(existing);
      }
      if (
        existing.status === 'queued' ||
        existing.status === 'downloading' ||
        existing.status === 'remuxing' ||
        (existing.status === 'completed' && this.getTaskFilePath(existing))
      ) {
        return existing;
      }
      return this.resume(existing.id, stream)!;
    }

    const id = `dl_${Date.now().toString(36)}_${Math.random().toString(36).slice(2, 7)}`;
    const now = Date.now();
    const task: DownloadTask = {
      id,
      card,
      stream,
      status: 'queued',
      progress: 0,
      downloadedBytes: 0,
      totalBytes: null,
      speedBytesPerSec: 0,
      completedSegments: 0,
      totalSegments: 0,
      fileName: null,
      fileSize: null,
      mimeType: null,
      meta: meta || null,
      hasNfo: false,
      error: null,
      createdAt: now,
      updatedAt: now,
    };

    store.upsertDownload(task);
    this.schedule();
    return task;
  }

  /** 暂停下载：终止当前网络连接，但完整保留 .work/<taskId> 中所有已下载分片或 .part 字节 */
  pause(taskId: string): DownloadTask | null {
    const task = this.getTask(taskId);
    if (!task) return null;

    const ctrl = this.controllers.get(taskId);
    if (ctrl) {
      ctrl.abort();
      this.controllers.delete(taskId);
    }
    this.runningIds.delete(taskId);

    if (task.status === 'queued' || task.status === 'downloading' || task.status === 'remuxing') {
      task.status = 'paused';
      task.speedBytesPerSec = 0;
      task.error = null;
      task.updatedAt = Date.now();
      store.upsertDownload(task);
    }
    this.schedule();
    return task;
  }

  /** 兼容旧 cancel 调用：行为等同于暂停保留断点 */
  cancel(taskId: string): DownloadTask | null {
    return this.pause(taskId);
  }

  /** 继续下载（断点续传）：保留已有 progress / downloadedBytes / completedSegments 与本地缓存分片 */
  resume(taskId: string, overrideStream?: PlayStream): DownloadTask | null {
    const task = this.getTask(taskId);
    if (!task) return null;
    if (task.status === 'downloading' || task.status === 'remuxing') return task;

    if (overrideStream) {
      task.stream = overrideStream;
    }
    task.status = 'queued';
    task.speedBytesPerSec = 0;
    task.error = null;
    task.updatedAt = Date.now();
    store.upsertDownload(task);

    this.schedule();
    return task;
  }

  /** 兼容旧 retry 调用 */
  retry(taskId: string, overrideStream?: PlayStream): DownloadTask | null {
    return this.resume(taskId, overrideStream);
  }

  /** 彻底删除任务及所有已完成文件、断点临时分片目录 */
  delete(taskId: string): boolean {
    const ctrl = this.controllers.get(taskId);
    if (ctrl) {
      ctrl.abort();
      this.controllers.delete(taskId);
    }
    this.runningIds.delete(taskId);

    const removed = store.removeDownload(taskId);
    this.cleanupAllTaskFiles(taskId, removed?.fileName);
    this.schedule();
    return Boolean(removed);
  }

  private cleanupWorkDir(taskId: string): void {
    fs.rmSync(getTaskWorkDir(taskId), { recursive: true, force: true });
    for (const suffix of ['.part', '.raw.ts', '.mp4.part']) {
      fs.rmSync(path.join(DOWNLOADS_DIR, `${path.basename(taskId)}${suffix}`), { force: true });
    }
  }

  private cleanupAllTaskFiles(taskId: string, finalFileName?: string | null): void {
    this.cleanupWorkDir(taskId);
    if (finalFileName) {
      const safeName = path.basename(finalFileName);
      const stem = path.basename(safeName, path.extname(safeName));
      fs.rmSync(path.join(DOWNLOADS_DIR, safeName), { force: true });
      fs.rmSync(path.join(DOWNLOADS_DIR, `${stem}.nfo`), { force: true });
      fs.rmSync(path.join(DOWNLOADS_DIR, `${stem}-poster.jpg`), { force: true });
    }
  }

  /** 当原播放链接因防盗链 Token 过期返回 403/410 时，自动从源站详情页刷新同线路最新地址 */
  private async tryRefreshStreamUrl(task: DownloadTask): Promise<boolean> {
    if (!task.card?.url || !task.card?.site) return false;
    try {
      const detail = await repository.detail(task.card.site, task.card.url);
      const playRes = await repository.resolvePlay(task.card.site, detail);
      const candidates = playRes.streams.filter(
        (s) => s.type !== 'embed' && s.type !== 'webview',
      );
      if (candidates.length === 0) return false;

      // 优先匹配相同清晰度或相同 label 的线路
      const matched =
        candidates.find(
          (s) =>
            (task.stream.quality && s.quality === task.stream.quality) ||
            s.label === task.stream.label,
        ) || candidates[0];

      task.stream = matched;
      task.updatedAt = Date.now();
      store.upsertDownload(task);
      return true;
    } catch {
      return false;
    }
  }

  private schedule(): void {
    const maxTasks = getMaxConcurrentTasks();
    if (this.runningIds.size >= maxTasks) return;
    const queued = store
      .getDownloads()
      .filter((t) => t.status === 'queued' && !this.runningIds.has(t.id))
      .sort((a, b) => a.createdAt - b.createdAt);

    while (this.runningIds.size < maxTasks && queued.length > 0) {
      const next = queued.shift()!;
      this.runTask(next);
    }
  }

  private async runTask(task: DownloadTask): Promise<void> {
    ensureDirs();
    this.runningIds.add(task.id);
    const ctrl = new AbortController();
    this.controllers.set(task.id, ctrl);

    task.status = 'downloading';
    task.error = null;
    task.speedBytesPerSec = 0;
    task.updatedAt = Date.now();
    store.upsertDownload(task);

    try {
      const isMp4Direct =
        task.stream.type === 'mp4' &&
        !task.stream.url.includes('.m3u8') &&
        !task.stream.url.includes('index.txt');

      if (isMp4Direct) {
        await this.downloadDirectMp4Resumable(task, ctrl.signal);
      } else {
        await this.downloadHlsStreamResumable(task, ctrl.signal);
      }
    } catch (err: any) {
      const currentStatus = task.status as string;
      if (ctrl.signal.aborted || currentStatus === 'paused' || currentStatus === 'canceled') {
        task.status = 'paused';
        task.error = null;
      } else {
        // 网络彻底断开失败时，同样保留已下载的断点分片和进度百分比，提示可直接继续
        task.status = 'failed';
        const resumeHint =
          task.completedSegments > 0 || task.downloadedBytes > 0
            ? '（已保存断点进度，点击继续即可接着下载）'
            : '';
        task.error = `${err?.message || '网络连接中断'}${resumeHint}`;
      }
      task.speedBytesPerSec = 0;
      task.updatedAt = Date.now();
      store.upsertDownload(task);
    } finally {
      this.controllers.delete(task.id);
      this.runningIds.delete(task.id);
      this.schedule();
    }
  }

  /** MP4 直链优先采用多线程 Range 分块并发下载（自动支持分片级断点续传），不支持 Range 时回退单流续传 */
  private async downloadDirectMp4Resumable(
    task: DownloadTask,
    signal: AbortSignal,
    refreshedOnce = false,
  ): Promise<void> {
    const workDir = getTaskWorkDir(task.id);
    fs.mkdirSync(workDir, { recursive: true });
    const finalName = allocateFinalFileName(task.card, '.mp4');
    const finalPath = path.join(DOWNLOADS_DIR, finalName);

    // 1. 发起 1 字节探测请求，判断是否支持 206 Partial Content 及获取总字节数
    const probeRes = await httpStream(task.stream.url, {
      headers: buildHeaders(task.stream.url, task.stream.referer, { Range: 'bytes=0-0' }),
      timeoutMs: 20_000,
      connectionSlot: 1,
    });
    probeRes.stream.destroy();

    if ((probeRes.statusCode === 403 || probeRes.statusCode === 410) && !refreshedOnce) {
      const refreshed = await this.tryRefreshStreamUrl(task);
      if (refreshed) {
        return this.downloadDirectMp4Resumable(task, signal, true);
      }
    }

    const contentRange = String(probeRes.headers['content-range'] || '');
    const rangeTotalMatch = /bytes\s+\d+-\d+\/(\d+)/i.exec(contentRange);
    const totalFromRange = rangeTotalMatch ? Number(rangeTotalMatch[1]) : 0;

    if (probeRes.statusCode === 206 && totalFromRange > MP4_CHUNK_SIZE) {
      await this.downloadDirectMp4ParallelChunks(task, totalFromRange, workDir, finalName, finalPath, signal);
      return;
    }

    // 回退：小文件或不支持 Range 的上游采用单流续传
    const partPath = path.join(workDir, 'direct.part');
    let existingBytes = fs.existsSync(partPath) ? fs.statSync(partPath).size : 0;
    const extraHeaders: Record<string, string> = {};
    if (existingBytes > 0) {
      extraHeaders.Range = `bytes=${existingBytes}-`;
    }

    const upstream = await httpStream(task.stream.url, {
      headers: buildHeaders(task.stream.url, task.stream.referer, extraHeaders),
      timeoutMs: 30_000,
      connectionSlot: 1,
    });

    if (upstream.statusCode === 416 && existingBytes > 0) {
      upstream.stream.resume();
      fs.renameSync(partPath, finalPath);
      this.markTaskCompleted(task, finalName, finalPath, 'video/mp4');
      this.cleanupWorkDir(task.id);
      return;
    }

    if (upstream.statusCode < 200 || upstream.statusCode >= 300) {
      upstream.stream.destroy();
      throw new Error(`上游返回 HTTP ${upstream.statusCode}`);
    }

    const isPartial = upstream.statusCode === 206 && existingBytes > 0;
    if (!isPartial) {
      existingBytes = 0;
    }

    const contentLen = Number(upstream.headers['content-length'] || 0) || null;
    const totalLen = contentLen ? existingBytes + contentLen : task.totalBytes || null;
    task.totalBytes = totalLen;
    task.downloadedBytes = existingBytes;

    const out = fs.createWriteStream(partPath, { flags: isPartial ? 'a' : 'w' });
    let downloaded = existingBytes;
    let windowBytes = 0;
    let lastSpeedTick = Date.now();
    let lastPersistTick = Date.now();

    const onAbort = () => {
      upstream.stream.destroy(new Error('已暂停'));
      out.end();
    };
    signal.addEventListener('abort', onAbort, { once: true });

    try {
      for await (const chunk of upstream.stream) {
        if (signal.aborted) throw new Error('已暂停');
        const buf = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
        if (!out.write(buf)) {
          await new Promise<void>((r) => out.once('drain', r));
        }
        downloaded += buf.length;
        windowBytes += buf.length;
        task.downloadedBytes = downloaded;

        const now = Date.now();
        if (now - lastSpeedTick >= 800) {
          task.speedBytesPerSec = Math.round((windowBytes * 1000) / (now - lastSpeedTick));
          windowBytes = 0;
          lastSpeedTick = now;
          if (totalLen && totalLen > 0) {
            task.progress = Math.min(99, Math.round((downloaded / totalLen) * 100));
          }
          task.updatedAt = now;
        }
        if (now - lastPersistTick >= 2000) {
          lastPersistTick = now;
          store.upsertDownload(task);
        }
      }
      await new Promise<void>((resolve, reject) => {
        out.end(() => resolve());
        out.on('error', reject);
      });
    } finally {
      signal.removeEventListener('abort', onAbort);
    }

    if (signal.aborted) throw new Error('已暂停');

    fs.renameSync(partPath, finalPath);
    this.markTaskCompleted(task, finalName, finalPath, 'video/mp4');
    this.cleanupWorkDir(task.id);
  }

  /** MP4 多连接 Range 并发分块下载 */
  private async downloadDirectMp4ParallelChunks(
    task: DownloadTask,
    totalBytes: number,
    workDir: string,
    finalName: string,
    finalPath: string,
    signal: AbortSignal,
  ): Promise<void> {
    const totalChunks = Math.ceil(totalBytes / MP4_CHUNK_SIZE);
    task.totalBytes = totalBytes;
    task.totalSegments = totalChunks;

    const existingFiles = new Set(fs.readdirSync(workDir));
    let completedCount = 0;
    let downloadedBytes = 0;
    const missingChunks: Array<{ index: number; start: number; end: number; expectedLen: number }> = [];

    for (let i = 0; i < totalChunks; i++) {
      const start = i * MP4_CHUNK_SIZE;
      const end = Math.min(totalBytes - 1, start + MP4_CHUNK_SIZE - 1);
      const expectedLen = end - start + 1;
      const fname = segmentFileName(i);
      if (existingFiles.has(fname)) {
        const sz = fs.statSync(path.join(workDir, fname)).size;
        if (sz === expectedLen) {
          completedCount++;
          downloadedBytes += sz;
          continue;
        }
      }
      missingChunks.push({ index: i, start, end, expectedLen });
    }

    task.completedSegments = completedCount;
    task.downloadedBytes = downloadedBytes;
    task.progress = Math.min(98, Math.round((downloadedBytes / totalBytes) * 98));
    task.updatedAt = Date.now();
    store.upsertDownload(task);

    if (missingChunks.length > 0) {
      let cursor = 0;
      let windowBytes = 0;
      let lastSpeedTick = Date.now();
      let lastPersistTick = Date.now();
      let fatalError: any = null;
      const concurrency = getDownloadConcurrency();

      const worker = async (slot: number) => {
        while (!signal.aborted && !fatalError) {
          const idx = cursor++;
          if (idx >= missingChunks.length) return;
          const chunkSpec = missingChunks[idx];
          try {
            const { buffer } = await this.fetchBufferWithRetry(
              task.stream.url,
              task.stream.referer,
              signal,
              slot,
              { Range: `bytes=${chunkSpec.start}-${chunkSpec.end}` },
            );
            if (signal.aborted) return;

            const finalSegPath = path.join(workDir, segmentFileName(chunkSpec.index));
            const tmpSegPath = `${finalSegPath}.tmp`;
            await fs.promises.writeFile(tmpSegPath, buffer);
            await fs.promises.rename(tmpSegPath, finalSegPath);

            completedCount++;
            downloadedBytes += buffer.length;
            windowBytes += buffer.length;
            task.completedSegments = completedCount;
            task.downloadedBytes = downloadedBytes;
            task.progress = Math.min(98, Math.round((downloadedBytes / totalBytes) * 98));

            const now = Date.now();
            if (now - lastSpeedTick >= 800) {
              task.speedBytesPerSec = Math.round((windowBytes * 1000) / (now - lastSpeedTick));
              windowBytes = 0;
              lastSpeedTick = now;
              task.updatedAt = now;
            }
            if (now - lastPersistTick >= 2000) {
              lastPersistTick = now;
              store.upsertDownload(task);
            }
          } catch (err) {
            if (!fatalError) fatalError = err;
            return;
          }
        }
      };

      const workerCount = Math.min(concurrency, missingChunks.length);
      await Promise.all(Array.from({ length: workerCount }, (_, i) => worker(i + 1)));

      if (signal.aborted) throw new Error('已暂停');
      if (fatalError) throw fatalError;
    }

    task.status = 'remuxing';
    task.progress = 99;
    task.speedBytesPerSec = 0;
    store.upsertDownload(task);

    await this.concatSegmentsToFile(workDir, totalChunks, false, finalPath, signal);
    this.markTaskCompleted(task, finalName, finalPath, 'video/mp4');
    this.cleanupWorkDir(task.id);
  }

  private async fetchBufferWithRetry(
    url: string,
    referer: string | null | undefined,
    signal: AbortSignal,
    connectionSlot = 1,
    extraHeaders?: Record<string, string>,
  ): Promise<{ buffer: Buffer; finalUrl: string; statusCode: number }> {
    let lastErr: any;
    for (let attempt = 1; attempt <= SEGMENT_MAX_RETRIES; attempt++) {
      if (signal.aborted) throw new Error('已暂停');
      try {
        const res = await httpStream(url, {
          headers: buildHeaders(url, referer, extraHeaders),
          timeoutMs: 45_000,
          connectionSlot,
        });
        if (res.statusCode < 200 || res.statusCode >= 300) {
          res.stream.resume();
          throw new HttpError(res.statusCode, url, '');
        }
        const chunks: Buffer[] = [];
        for await (const chunk of res.stream) {
          if (signal.aborted) {
            res.stream.destroy();
            throw new Error('已暂停');
          }
          chunks.push(Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk));
        }
        return {
          buffer: Buffer.concat(chunks),
          finalUrl: res.finalUrl || url,
          statusCode: res.statusCode,
        };
      } catch (err: any) {
        lastErr = err;
        if (signal.aborted) throw err;
        // 403 / 410 等鉴权失效不盲目重试 5 次，直接上抛触发流地址自动刷新
        if (err instanceof HttpError && (err.statusCode === 403 || err.statusCode === 410)) {
          throw err;
        }
        if (attempt < SEGMENT_MAX_RETRIES) {
          const isGatewayOverload =
            err instanceof HttpError &&
            (err.statusCode === 429 ||
              err.statusCode === 502 ||
              err.statusCode === 503 ||
              err.statusCode === 504);
          const baseDelay = isGatewayOverload
            ? Math.min(12_000, 1800 * Math.pow(1.5, attempt - 1))
            : Math.min(5000, 700 * Math.pow(1.7, attempt - 1));
          const jitter = Math.floor(Math.random() * 800);
          await new Promise((r) => setTimeout(r, baseDelay + jitter));
        }
      }
    }
    throw lastErr || new Error('分片下载超时');
  }

  /** HLS 分片级原子断点续传：每个已解密分片独立保存为 seg_XXXXXX.bin，断网/暂停/重启后自动跳过已存在分片 */
  private async downloadHlsStreamResumable(
    task: DownloadTask,
    signal: AbortSignal,
    refreshedOnce = false,
  ): Promise<void> {
    const workDir = getTaskWorkDir(task.id);
    fs.mkdirSync(workDir, { recursive: true });
    const referer = task.stream.referer;

    // 1. 拉取 M3U8 清单（若 403/410 签名过期，自动回源站刷新流地址）
    let firstPlaylist: { buffer: Buffer; finalUrl: string };
    try {
      firstPlaylist = await this.fetchBufferWithRetry(task.stream.url, referer, signal);
    } catch (err: any) {
      if (
        !refreshedOnce &&
        err instanceof HttpError &&
        (err.statusCode === 403 || err.statusCode === 410)
      ) {
        const refreshed = await this.tryRefreshStreamUrl(task);
        if (refreshed) {
          return this.downloadHlsStreamResumable(task, signal, true);
        }
      }
      throw err;
    }

    let mediaText = firstPlaylist.buffer.toString('utf-8');
    let mediaBaseUrl = firstPlaylist.finalUrl;

    if (mediaText.includes('#EXT-X-STREAM-INF')) {
      const bestUrl = pickBestVariantFromMaster(mediaText, mediaBaseUrl);
      if (!bestUrl) throw new Error('未能从 Master M3U8 中解析出有效子流');
      const subRes = await this.fetchBufferWithRetry(bestUrl, referer, signal);
      mediaText = subRes.buffer.toString('utf-8');
      mediaBaseUrl = subRes.finalUrl;
    }

    const parsed = parseMediaPlaylist(mediaText, mediaBaseUrl);
    const total = parsed.segments.length;
    if (total === 0) {
      throw new Error('M3U8 清单中未找到任何视频分片');
    }

    task.totalSegments = total;

    // 2. 扫描 .work/<taskId> 中已落盘的分片，立即恢复断点进度！
    const existingFiles = new Set(fs.readdirSync(workDir));
    let completedCount = 0;
    let downloadedBytes = 0;

    const initSegPath = path.join(workDir, 'init.bin');
    if (existingFiles.has('init.bin')) {
      downloadedBytes += fs.statSync(initSegPath).size;
    }

    const missingSegments: HlsSegmentSpec[] = [];
    for (const seg of parsed.segments) {
      const fname = segmentFileName(seg.index);
      if (existingFiles.has(fname)) {
        const sz = fs.statSync(path.join(workDir, fname)).size;
        if (sz > 0) {
          completedCount++;
          downloadedBytes += sz;
          continue;
        }
      }
      missingSegments.push(seg);
    }

    task.completedSegments = completedCount;
    task.downloadedBytes = downloadedBytes;
    task.progress = Math.min(97, Math.round((completedCount / total) * 97));
    task.updatedAt = Date.now();
    store.upsertDownload(task);

    // 密钥缓存
    const keyCache = new Map<string, Promise<Buffer>>();
    const getAesKey = (uri: string): Promise<Buffer> => {
      let p = keyCache.get(uri);
      if (!p) {
        p = this.fetchBufferWithRetry(uri, referer, signal).then(
          (r) => {
            if (r.buffer.length !== 16) {
              throw new Error(`AES-128 密钥长度异常 (${r.buffer.length} bytes)`);
            }
            return r.buffer;
          },
          (err) => {
            keyCache.delete(uri);
            throw err;
          },
        );
        p.catch(() => {});
        keyCache.set(uri, p);
      }
      return p;
    };

    const fetchAndDecryptSegment = async (
      url: string,
      keySpec: HlsKeySpec,
      seq: number,
      slot: number,
    ): Promise<Buffer> => {
      const { buffer } = await this.fetchBufferWithRetry(url, referer, signal, slot);
      if (keySpec.method === 'AES-128' && keySpec.uri) {
        const keyBuf = await getAesKey(keySpec.uri);
        const ivBuf = keySpec.iv || sequenceIv(seq);
        return decryptAes128(buffer, keyBuf, ivBuf);
      }
      return buffer;
    };

    // 3. 如需 fMP4 init segment 且本地尚未缓存，先原子写入 init.bin
    if (parsed.initMapUrl && !fs.existsSync(initSegPath)) {
      const initBuf = await fetchAndDecryptSegment(
        parsed.initMapUrl,
        parsed.initMapKey || { method: 'NONE' },
        0,
        1,
      );
      const tmpInit = `${initSegPath}.tmp`;
      fs.writeFileSync(tmpInit, initBuf);
      fs.renameSync(tmpInit, initSegPath);
      downloadedBytes += initBuf.length;
      task.downloadedBytes = downloadedBytes;
    }

    // 4. 多路独立 TCP/TLS 连接并发下载所有缺失分片
    if (missingSegments.length > 0) {
      let cursor = 0;
      let windowBytes = 0;
      let lastSpeedTick = Date.now();
      let lastPersistTick = Date.now();
      let fatalError: any = null;
      const concurrency = getDownloadConcurrency();

      const worker = async (slot: number) => {
        while (!signal.aborted && !fatalError) {
          const idx = cursor++;
          if (idx >= missingSegments.length) return;
          const seg = missingSegments[idx];
          try {
            const buf = await fetchAndDecryptSegment(seg.url, seg.key, seg.seq, slot);
            if (signal.aborted) return;

            const finalSegPath = path.join(workDir, segmentFileName(seg.index));
            const tmpSegPath = `${finalSegPath}.tmp`;
            await fs.promises.writeFile(tmpSegPath, buf);
            await fs.promises.rename(tmpSegPath, finalSegPath);

            completedCount++;
            downloadedBytes += buf.length;
            windowBytes += buf.length;

            task.completedSegments = completedCount;
            task.downloadedBytes = downloadedBytes;
            task.progress = Math.min(97, Math.round((completedCount / total) * 97));

            const now = Date.now();
            if (now - lastSpeedTick >= 800) {
              task.speedBytesPerSec = Math.round((windowBytes * 1000) / (now - lastSpeedTick));
              windowBytes = 0;
              lastSpeedTick = now;
              task.updatedAt = now;
            }
            if (now - lastPersistTick >= 2000) {
              lastPersistTick = now;
              store.upsertDownload(task);
            }
          } catch (err) {
            if (!fatalError) fatalError = err;
            return;
          }
        }
      };

      const workerCount = Math.min(concurrency, missingSegments.length);
      await Promise.all(Array.from({ length: workerCount }, (_, i) => worker(i + 1)));

      if (signal.aborted) throw new Error('已暂停');
      if (fatalError) {
        // 如果分片中途遇到 403/410 签名过期，且尚未刷新过流地址，自动刷新并无缝接着刚才刚落盘的分片继续下！
        if (
          !refreshedOnce &&
          fatalError instanceof HttpError &&
          (fatalError.statusCode === 403 || fatalError.statusCode === 410)
        ) {
          const refreshed = await this.tryRefreshStreamUrl(task);
          if (refreshed) {
            return this.downloadHlsStreamResumable(task, signal, true);
          }
        }
        throw fatalError;
      }
    }

    if (signal.aborted) throw new Error('已暂停');

    // 5. 所有分片已齐全，按顺序流式合并为临时 raw.ts 并调用 FFmpeg 无损封装 MP4
    task.status = 'remuxing';
    task.progress = 98;
    task.speedBytesPerSec = 0;
    task.updatedAt = Date.now();
    store.upsertDownload(task);

    const mergedPath = path.join(workDir, 'merged.raw.ts');
    await this.concatSegmentsToFile(workDir, total, fs.existsSync(initSegPath), mergedPath, signal);

    const headerBuf = Buffer.alloc(12);
    const fd = fs.openSync(mergedPath, 'r');
    fs.readSync(fd, headerBuf, 0, 12, 0);
    fs.closeSync(fd);
    const isAlreadyMp4 = headerBuf.subarray(4, 8).toString('ascii') === 'ftyp';

    let finalName = allocateFinalFileName(task.card, '.mp4');
    let finalMime = 'video/mp4';
    const mp4Path = path.join(DOWNLOADS_DIR, finalName);

    if (isAlreadyMp4) {
      fs.renameSync(mergedPath, mp4Path);
    } else if (await checkFfmpegAvailable()) {
      try {
        await runFfmpegRemux(mergedPath, mp4Path, signal);
      } catch (err) {
        if (signal.aborted) throw err;
        fs.rmSync(mp4Path, { force: true });
        finalName = allocateFinalFileName(task.card, '.ts');
        finalMime = 'video/mp2t';
        fs.renameSync(mergedPath, path.join(DOWNLOADS_DIR, finalName));
      }
    } else {
      finalName = allocateFinalFileName(task.card, '.ts');
      finalMime = 'video/mp2t';
      fs.renameSync(mergedPath, path.join(DOWNLOADS_DIR, finalName));
    }

    const finalPath = path.join(DOWNLOADS_DIR, finalName);
    this.markTaskCompleted(task, finalName, finalPath, finalMime);
    this.cleanupWorkDir(task.id);
  }

  private async concatSegmentsToFile(
    workDir: string,
    totalSegments: number,
    hasInit: boolean,
    destPath: string,
    signal: AbortSignal,
  ): Promise<void> {
    const out = fs.createWriteStream(destPath);
    try {
      const appendFile = async (srcPath: string) => {
        const buf = await fs.promises.readFile(srcPath);
        if (!out.write(buf)) {
          await new Promise<void>((r) => out.once('drain', r));
        }
      };

      if (hasInit) {
        await appendFile(path.join(workDir, 'init.bin'));
      }
      for (let i = 0; i < totalSegments; i++) {
        if (signal.aborted) throw new Error('已暂停');
        await appendFile(path.join(workDir, segmentFileName(i)));
      }
      await new Promise<void>((resolve, reject) => {
        out.end(() => resolve());
        out.on('error', reject);
      });
    } catch (err) {
      out.destroy();
      throw err;
    }
  }

  private markTaskCompleted(
    task: DownloadTask,
    finalName: string,
    finalPath: string,
    mimeType: string,
  ): void {
    const finalStat = fs.statSync(finalPath);
    task.fileName = finalName;
    task.fileSize = finalStat.size;
    task.downloadedBytes = finalStat.size;
    task.totalBytes = finalStat.size;
    task.mimeType = mimeType;
    task.progress = 100;
    task.speedBytesPerSec = 0;
    task.error = null;
    task.status = 'completed';
    task.updatedAt = Date.now();
    store.upsertDownload(task);

    if (store.getState().playerPrefs?.exportNfoAndPoster !== false) {
      this.writeMediaLibrarySidecars(task, finalName).catch(() => {});
    }
  }

  /** 自动生成同名 .nfo 元数据文件与 -poster.jpg 高清海报，供 Jellyfin / Emby / Infuse 直接刮削识别 */
  private async writeMediaLibrarySidecars(task: DownloadTask, finalName: string): Promise<void> {
    const stem = path.basename(finalName, path.extname(finalName));
    let meta = task.meta;
    let coverUrl = task.card.cover || null;

    if (!meta && task.card.url) {
      try {
        const detail = await repository.detail(task.card.site, task.card.url);
        meta = {
          actresses: detail.actresses,
          tags: detail.tags,
          studio: detail.studio,
          releaseDate: detail.releaseDate,
          description: detail.description,
        };
        coverUrl = coverUrl || detail.card.cover || null;
        task.meta = meta;
      } catch {
        // ignore
      }
    }

    // 解包 /proxy/img?u=... 为原始直连图片地址
    if (coverUrl && coverUrl.startsWith('/proxy/img')) {
      const qIdx = coverUrl.indexOf('?');
      if (qIdx >= 0) {
        const params = new URLSearchParams(coverUrl.slice(qIdx + 1));
        coverUrl = decodeUrlParam(params.get('u')) || null;
      }
    }

    let posterSavedName: string | null = null;
    if (coverUrl && (coverUrl.startsWith('http://') || coverUrl.startsWith('https://'))) {
      try {
        const imgRes = await httpGetBuffer(coverUrl, {
          headers: imageHeaders(coverUrl),
          timeoutMs: 15_000,
        });
        if (imgRes.statusCode >= 200 && imgRes.statusCode < 300 && imgRes.buffer.length > 512) {
          posterSavedName = `${stem}-poster.jpg`;
          await fs.promises.writeFile(path.join(DOWNLOADS_DIR, posterSavedName), imgRes.buffer);
        }
      } catch {
        // ignore
      }
    }

    const code =
      parseJavCode(task.card.code) ||
      parseJavCode(task.card.id) ||
      parseJavCode(task.card.title) ||
      parseJavCode(task.card.url);
    const nfoContent = buildMovieNfoXml(task.card, meta, code, posterSavedName);
    await fs.promises.writeFile(path.join(DOWNLOADS_DIR, `${stem}.nfo`), nfoContent, 'utf-8');
    task.hasNfo = true;
    store.upsertDownload(task);
  }
}

export const downloadManager = new DownloadManager();
