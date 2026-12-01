import {
  PlayResult,
  PlayStream,
  RemoteConfig,
  VideoCard,
  VideoDetail,
  VideoPage,
} from '../types.js';
import { Sites, httpGetText, httpStream, refererFor } from '../net/http.js';
import { store } from '../store.js';
import { SupJavParser } from './supjav.js';
import { GetavParser } from './getav.js';
import { JavhdParser } from './javhd.js';
import { PerverzijaParser } from './perverzija.js';

const ALL_SITES = ['supjav', 'getav', 'javhd', 'perverzija'] as const;

class InsavRepository {
  readonly supjav = new SupJavParser();
  readonly getav = new GetavParser();
  readonly javhd = new JavhdParser();
  readonly perverzija = new PerverzijaParser();

  async loadRemoteConfig(force = false): Promise<RemoteConfig> {
    const existing = store.getState().remoteConfig;
    if (!force && existing) return existing;
    try {
      const raw = await httpGetText(Sites.REMOTE_CONFIG_URL, { timeoutMs: 10_000 });
      const parsed = JSON.parse(raw) as RemoteConfig;
      const cfg: RemoteConfig = {
        schema: parsed.schema || 1,
        notice: parsed.notice || '',
        hosts: parsed.hosts || {},
        wumaSeedPages: parsed.wumaSeedPages || [],
        update: parsed.update,
      };
      store.setRemoteConfig(cfg);
      return cfg;
    } catch {
      return existing || { schema: 1, notice: '', hosts: {} };
    }
  }

  async latest(site: string, page = 1): Promise<VideoPage> {
    switch (site) {
      case 'supjav':
        return this.supjav.latest(page);
      case 'getav':
        return this.getav.latest(page);
      case 'javhd':
        return this.javhd.latest(page);
      case 'perverzija':
        return this.perverzija.latest(page);
      default:
        throw new Error(`未知站点: ${site}`);
    }
  }

  async search(site: string, keyword: string, page = 1): Promise<VideoPage> {
    switch (site) {
      case 'supjav':
        return this.supjav.search(keyword, page);
      case 'getav':
        return this.getav.search(keyword, page);
      case 'javhd':
        return this.javhd.search(keyword, page);
      case 'perverzija':
        return this.perverzija.search(keyword, page);
      default:
        throw new Error(`未知站点: ${site}`);
    }
  }

  async aggregateSearch(keyword: string): Promise<{
    cards: VideoCard[];
    counts: Record<string, number>;
  }> {
    const entries = await Promise.all(
      ALL_SITES.map(async (site) => {
        try {
          const page = await this.search(site, keyword, 1);
          return [site, page.cards] as const;
        } catch {
          return [site, [] as VideoCard[]] as const;
        }
      }),
    );

    const counts: Record<string, number> = {};
    const lists: VideoCard[][] = [];
    for (const [site, list] of entries) {
      counts[site] = list.length;
      lists.push(list);
    }

    // 交错合并，避免单站占满首屏
    const merged: VideoCard[] = [];
    const seen = new Set<string>();
    const maxLen = Math.max(0, ...lists.map((l) => l.length));
    for (let i = 0; i < maxLen; i++) {
      for (const list of lists) {
        const card = list[i];
        if (!card) continue;
        const key = `${card.site}|${card.id}`;
        if (!seen.has(key)) {
          seen.add(key);
          merged.push(card);
        }
      }
    }

    return { cards: merged, counts };
  }

  async detail(site: string, url: string): Promise<VideoDetail> {
    switch (site) {
      case 'supjav':
        return this.supjav.detail(url);
      case 'getav':
        return this.getav.detail(url);
      case 'javhd':
        return this.javhd.detail(url);
      case 'perverzija':
        return this.perverzija.detail(url);
      default:
        throw new Error(`未知站点: ${site}`);
    }
  }

  async resolvePlay(site: string, detail: VideoDetail): Promise<PlayResult> {
    let result: PlayResult;
    switch (site) {
      case 'supjav':
        result = await this.supjav.resolvePlay(detail);
        break;
      case 'getav':
        result = await this.getav.resolvePlay(detail);
        break;
      case 'javhd':
        result = await this.javhd.resolvePlay(detail);
        break;
      case 'perverzija':
        result = await this.perverzija.resolvePlay(detail);
        break;
      default:
        throw new Error(`未知站点: ${site}`);
    }

    const lineIdx = store.getState().siteLines[site] || 0;
    if (lineIdx > 0 && result.streams.length > 0) {
      result = {
        ...result,
        streams: result.streams.map((s) => ({
          ...s,
          url: this.applyLine(site, s.url, lineIdx),
        })),
      };
    }
    return result;
  }

  async probeStreams(
    streams: PlayStream[],
  ): Promise<Array<{ url: string; reachable: boolean; latencyMs: number }>> {
    return Promise.all(
      streams.map(async (s) => {
        if (s.type === 'embed' || s.type === 'webview') {
          return { url: s.url, reachable: true, latencyMs: 0 };
        }
        const start = Date.now();
        try {
          const ref = s.referer || refererFor(s.url);
          const res = await httpStream(s.url, {
            headers: {
              ...(s.headers || {}),
              ...(ref ? { Referer: ref } : {}),
            },
            timeoutMs: 8000,
          });
          res.stream.destroy();
          const elapsed = Math.max(1, Date.now() - start);
          return {
            url: s.url,
            reachable: res.statusCode >= 200 && res.statusCode < 400,
            latencyMs: elapsed,
          };
        } catch {
          return { url: s.url, reachable: false, latencyMs: Math.max(1, Date.now() - start) };
        }
      }),
    );
  }

  private applyLine(site: string, url: string, lineIndex: number): string {
    const cfg = store.getState().remoteConfig;
    if (!cfg) return url;
    const key =
      site === 'supjav'
        ? '1'
        : site === 'perverzija'
          ? '2'
          : site === 'getav'
            ? '3'
            : site === 'javhd'
              ? '4'
              : site;
    const list = cfg.hosts?.[key];
    if (!list || lineIndex <= 0 || lineIndex > list.length) return url;
    try {
      const u = new URL(url);
      const t = new URL(list[lineIndex - 1]);
      u.protocol = t.protocol;
      u.host = t.host;
      return u.toString();
    } catch {
      return url;
    }
  }
}

export const repository = new InsavRepository();
