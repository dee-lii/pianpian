import { browserNavigationHeaders, httpStream } from '../net/http.js';
import { store } from '../store.js';

const DEFAULT_SEED_PAGES = ['https://wuma.qjdx34.com/', 'https://yik.yanyunhome.com'];

export class WumaDiscoveryService {
  async discover(forceRefresh = false): Promise<string> {
    const cached = store.getState().wumaDomain;
    if (!forceRefresh && cached) return cached;

    const remoteSeeds = store.getState().remoteConfig?.wumaSeedPages || [];
    const candidates = Array.from(new Set([...remoteSeeds, ...DEFAULT_SEED_PAGES]))
      .map((s) => s.trim())
      .filter((s) => s.startsWith('https://'));

    const errors: string[] = [];
    for (const seed of candidates) {
      for (let attempt = 1; attempt <= 2; attempt++) {
        try {
          const domain = await this.discoverFromSeed(seed);
          store.setWumaDomain(domain);
          return domain;
        } catch (err: any) {
          if (attempt === 2) {
            const host = new URL(seed).hostname;
            errors.push(`${host}: ${err?.message || '发现失败'}`);
          }
        }
      }
    }

    throw new Error(errors.join('；') || '无码站还没有可用的域名，自动发现没成功');
  }

  private async discoverFromSeed(seedUrl: string): Promise<string> {
    const res1 = await httpStream(seedUrl, {
      headers: browserNavigationHeaders(),
      followRedirects: false,
      timeoutMs: 10_000,
    });

    const chunks: Buffer[] = [];
    for await (const chunk of res1.stream) {
      chunks.push(Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk));
    }
    const html = Buffer.concat(chunks).toString('utf-8');

    if (res1.statusCode >= 300 && res1.statusCode < 400 && res1.headers.location) {
      return this.normalizeOrigin(res1.headers.location);
    }
    if (res1.statusCode < 200 || res1.statusCode >= 300) {
      throw new Error(`跳转页打不开 (HTTP ${res1.statusCode})`);
    }

    const relayOrigin = this.extractRelayUrl(html);
    if (!relayOrigin) {
      throw new Error('跳转页里没找到中转服务的地址');
    }

    const relayUrl = this.buildRelayRequestUrl(relayOrigin, seedUrl);
    const res2 = await httpStream(relayUrl, {
      headers: {
        Accept: 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8',
        'Accept-Language': 'zh-CN,zh;q=0.9,en;q=0.8',
        Referer: seedUrl,
        'Sec-Fetch-Dest': 'document',
        'Sec-Fetch-Mode': 'navigate',
        'Sec-Fetch-Site': 'cross-site',
      },
      followRedirects: false,
      timeoutMs: 10_000,
    });
    res2.stream.resume();

    const loc = res2.headers.location;
    if (!loc) {
      throw new Error('中转服务没有返回跳转');
    }
    return this.normalizeOrigin(loc);
  }

  extractRelayUrl(html: string): string | null {
    const re = /atob\(\s*["']([A-Za-z0-9+/=]{8,})["']\s*\)/g;
    let m: RegExpExecArray | null;
    while ((m = re.exec(html)) !== null) {
      try {
        const decoded = Buffer.from(m[1], 'base64').toString('utf-8').trim();
        if (decoded.toLowerCase().startsWith('https://')) {
          return decoded.replace(/\/+$/, '');
        }
      } catch {
        // ignore
      }
    }
    const direct = /(?:location\.href|url)\s*=\s*["']?(https:\/\/[^"'\s;>]+)/.exec(html)?.[1];
    return direct ? direct.replace(/\/+$/, '') : null;
  }

  buildRelayRequestUrl(relayOrigin: string, seedUrl: string): string {
    const u = new URL(seedUrl);
    const origin = `${u.protocol}//${u.host}`;
    const pathAndQuery = (u.pathname || '/') + (u.search || '');
    const b64U = Buffer.from(origin, 'utf-8').toString('base64');
    const b64P = Buffer.from(pathAndQuery, 'utf-8').toString('base64');
    return `${relayOrigin.replace(/\/+$/, '')}/?u=${b64U}&p=${b64P}`;
  }

  private normalizeOrigin(url: string): string {
    const u = new URL(url.trim());
    return `${u.protocol}//${u.host}`;
  }
}

export const wumaDiscovery = new WumaDiscoveryService();
