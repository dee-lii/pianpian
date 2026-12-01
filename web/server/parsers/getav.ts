import * as cheerio from 'cheerio';
import {
  PlayResult,
  PlayStream,
  VideoCard,
  VideoDetail,
  VideoPage,
  parseJavCode,
} from '../types.js';
import {
  Sites,
  browserNavigationHeaders,
  httpGetText,
  isCloudflareChallenge,
} from '../net/http.js';

export class GetavParser {
  private detailHtmlCache = new Map<string, string>();

  private async page(url: string, referer?: string): Promise<string> {
    const html = await httpGetText(url, {
      headers: browserNavigationHeaders(referer),
    });
    if (isCloudflareChallenge(html)) {
      throw new Error(`Cloudflare challenge at ${url}`);
    }
    return html;
  }

  async latest(page = 1): Promise<VideoPage> {
    const url = page <= 1 ? `${Sites.GETAV}/zh` : `${Sites.GETAV}/zh?page=${page}`;
    const html = await this.page(url, page > 1 ? `${Sites.GETAV}/zh` : undefined);
    return this.parseListHtml(html, page);
  }

  async search(keyword: string, page = 1): Promise<VideoPage> {
    const enc = encodeURIComponent(keyword.trim());
    const url = `${Sites.GETAV}/zh/search?q=${enc}${page > 1 ? `&page=${page}` : ''}`;
    const html = await this.page(url, `${Sites.GETAV}/zh`);
    return this.parseListHtml(html, page);
  }

  parseListHtml(html: string, page = 1): VideoPage {
    const cards: VideoCard[] = [];
    const seenIds = new Set<string>();
    const normalized = this.normalizeRscPayload(html);

    const movieObjRe =
      /"id"\s*:\s*"([A-Za-z0-9_-]{3,40})"\s*,\s*"title"\s*:\s*"((?:[^"\\]|\\.)*)"([^}]{0,700})/g;
    let m: RegExpExecArray | null;
    while ((m = movieObjRe.exec(normalized)) !== null) {
      const rawId = m[1].trim();
      const title = this.unescape(m[2]).trim();
      const rest = m[3];
      if (
        !rest.includes('localImg') &&
        !rest.includes('durationFormatted') &&
        !rest.includes('videoLength')
      ) {
        continue;
      }
      const slug = rawId.toLowerCase();
      if (seenIds.has(slug)) continue;
      seenIds.add(slug);

      const localImg = /"localImg"\s*:\s*"([^"]+)"/.exec(rest)?.[1];
      const rawImg = /"img"\s*:\s*"([^"]+)"/.exec(rest)?.[1];
      const cover = this.resolveGetavImage(localImg || rawImg);
      const durMatch = /"durationFormatted"\s*:\s*"([^"]+)"/.exec(rest)?.[1];
      const duration = durMatch ? durMatch.split('.')[0] : null;

      cards.push({
        site: 'getav',
        id: slug,
        title: title || rawId,
        url: `${Sites.GETAV}/zh/videos/${slug}`,
        cover,
        duration: duration && duration !== '00:00:00' ? duration : null,
        code: parseJavCode(rawId) || parseJavCode(title),
      });
    }

    const $ = cheerio.load(html);
    $('a[href*="/zh/videos/"]').each((_, el) => {
      const a = $(el);
      const rawHref = a.attr('href') || '';
      const id = rawHref.split('/zh/videos/')[1]?.replace(/\/+$/, '').split('?')[0]?.toLowerCase();
      if (!id || seenIds.has(id)) return;
      seenIds.add(id);

      const imgEl = a.find('img').first();
      const img = [
        imgEl.attr('data-src'),
        imgEl.attr('data-original'),
        imgEl.attr('src'),
      ].find((s) => s && !s.startsWith('data:'));

      const title =
        a.attr('title')?.trim() ||
        a.closest('div, article').find('h3, h2, .title').first().attr('title')?.trim() ||
        a.closest('div, article').find('h3, h2, .title').first().text().trim() ||
        a.text().trim() ||
        id.toUpperCase();

      cards.push({
        site: 'getav',
        id,
        title,
        url: `${Sites.GETAV}/zh/videos/${id}`,
        cover: this.resolveGetavImage(img),
        code: parseJavCode(id) || parseJavCode(title),
      });
    });

    return {
      cards,
      nextPage: cards.length >= 12 ? `${Sites.GETAV}/zh?page=${page + 1}` : null,
      currentPage: page,
    };
  }

  async detail(url: string): Promise<VideoDetail> {
    const fullUrl = url.startsWith('http')
      ? url
      : `${Sites.GETAV}${url.startsWith('/') ? url : `/${url}`}`;
    const html = await this.page(fullUrl, `${Sites.GETAV}/zh`);
    if (this.detailHtmlCache.size > 30) this.detailHtmlCache.clear();
    this.detailHtmlCache.set(fullUrl, html);

    const normalized = this.normalizeRscPayload(html);
    const $ = cheerio.load(html);
    const id = fullUrl.split('/zh/videos/')[1]?.replace(/\/+$/, '').split('?')[0] || '';

    const title =
      $('h1').first().text().trim() ||
      $('title')
        .text()
        .replace(/\s*[|-]\s*GetAV.*$/i, '')
        .trim() ||
      id.toUpperCase();

    const localImg = /"localImg"\s*:\s*"([^"]+)"/.exec(normalized)?.[1];
    const ogImg = $('meta[property="og:image"]').attr('content')?.trim();
    const validOg = ogImg && !ogImg.toLowerCase().includes('logo') ? ogImg : null;
    const cover = this.resolveGetavImage(
      localImg || /"(https?:\/\/[^"]*\/images\/cover\/[^"]*)"/.exec(normalized)?.[1] || validOg,
    );

    const actresses = Array.from(
      new Set(
        $('a[href*="/zh/stars/"], a[href*="/stars/"]')
          .map((_, el) => $(el).text().trim())
          .get()
          .filter(Boolean),
      ),
    );
    const tags = Array.from(
      new Set(
        $('a[href*="/zh/genres/"], a[href*="/genres/"], a[href*="/tags/"]')
          .map((_, el) => $(el).text().trim().replace(/^#+/, '').trim())
          .get()
          .filter(Boolean),
      ),
    );

    const duration =
      /"durationFormatted"\s*:\s*"([^"]+)"/.exec(normalized)?.[1]?.split('.')[0] || null;
    const releaseDate =
      /"releaseDate"\s*:\s*"\$?D?(\d{4}-\d{2}-\d{2})"/.exec(normalized)?.[1] || null;
    const description =
      $('meta[name="description"], meta[property="og:description"]').attr('content')?.trim() ||
      null;

    return {
      card: {
        site: 'getav',
        id,
        title,
        url: fullUrl,
        cover,
        duration: duration && duration !== '00:00:00' ? duration : null,
        code: parseJavCode(id) || parseJavCode(title),
      },
      actresses,
      tags,
      releaseDate,
      description,
    };
  }

  async resolvePlay(detail: VideoDetail): Promise<PlayResult> {
    const targetUrl = detail.card.url.startsWith('http')
      ? detail.card.url
      : `${Sites.GETAV}${detail.card.url.startsWith('/') ? detail.card.url : `/${detail.card.url}`}`;

    const cached = this.detailHtmlCache.get(targetUrl);
    if (cached) {
      const cachedStreams = this.extractStreamsFromHtml(cached);
      if (cachedStreams.length > 0) {
        return { site: 'getav', id: detail.card.id, streams: cachedStreams };
      }
    }

    const html = await this.page(targetUrl, `${Sites.GETAV}/zh`);
    this.detailHtmlCache.set(targetUrl, html);
    const streams = this.extractStreamsFromHtml(html);
    if (streams.length === 0) {
      throw new Error(`GetAV 未解析到播放地址: ${targetUrl}`);
    }
    return { site: 'getav', id: detail.card.id, streams };
  }

  extractStreamsFromHtml(html: string): PlayStream[] {
    const normalized = this.normalizeRscPayload(html);
    const getavRef = `${Sites.GETAV}/`;
    const headers = { Referer: getavRef, Origin: Sites.GETAV };
    const prioritized: Array<{ priority: number; stream: PlayStream }> = [];

    const vsRe = /"videoSources"\s*:\s*\[([\s\S]*?)\]/g;
    let vsMatch: RegExpExecArray | null;
    while ((vsMatch = vsRe.exec(normalized)) !== null) {
      const objRe = /\{[^{}]*\}/g;
      let objMatch: RegExpExecArray | null;
      while ((objMatch = objRe.exec(vsMatch[1])) !== null) {
        const obj = objMatch[0];
        const source = /"source"\s*:\s*"([^"]*)"/.exec(obj)?.[1]?.trim() || '';
        const type = /"type"\s*:\s*"([^"]*)"/.exec(obj)?.[1] || '';
        const priority = parseInt(/"priority"\s*:\s*(\d+)/.exec(obj)?.[1] || '0', 10) || 0;
        const rawUrl = /"url"\s*:\s*"((?:[^"\\]|\\.)*)"/.exec(obj)?.[1];
        if (!rawUrl) continue;
        const url = this.unescape(rawUrl);
        if (!url.startsWith('http')) continue;
        if (prioritized.some((p) => p.stream.url === url)) continue;

        const isHls =
          url.includes('deliveries') ||
          url.includes('.m3u8') ||
          url.includes('index.txt') ||
          type.toLowerCase().includes('hls') ||
          type.toLowerCase().startsWith('raw_');
        const isMp4 = url.includes('.mp4') || type.toLowerCase().includes('mp4');
        if (!isHls && !isMp4) continue;

        const quality = type.includes('2160') || type.toLowerCase().includes('4k')
          ? 2160
          : type.includes('1080')
            ? 1080
            : type.includes('720')
              ? 720
              : type.includes('480')
                ? 480
                : type.includes('360')
                  ? 360
                  : type.includes('240')
                    ? 240
                    : null;

        const baseLabel = quality ? `${quality}p HLS` : type || (isMp4 ? 'MP4' : 'HLS');
        const sameCount = prioritized.filter((p) => p.stream.label.startsWith(baseLabel)).length;
        const label =
          sameCount > 0
            ? `${baseLabel} · 备用${sameCount + 1}`
            : source
              ? `${baseLabel} · ${source}`
              : baseLabel;

        prioritized.push({
          priority,
          stream: {
            label,
            url,
            type: isMp4 && !isHls ? 'mp4' : 'hls',
            quality,
            referer: getavRef,
            headers,
          },
        });
      }
    }

    // priority 越大越优先，其次按清晰度降序
    prioritized.sort(
      (a, b) => b.priority - a.priority || (b.stream.quality || 0) - (a.stream.quality || 0),
    );
    const streams = prioritized.map((p) => p.stream);

    const delivRe = /"url"\s*:\s*"([^"]*deliveries[^"]*)"/g;
    let dm: RegExpExecArray | null;
    while ((dm = delivRe.exec(normalized)) !== null) {
      const u = this.unescape(dm[1]);
      if (u.startsWith('http') && !streams.some((s) => s.url === u)) {
        streams.push({
          label: `HLS 线路 ${streams.length + 1}`,
          url: u,
          type: 'hls',
          referer: getavRef,
          headers,
        });
      }
    }

    return streams;
  }

  private normalizeRscPayload(html: string): string {
    return html
      .replace(/\\\\u0026/g, '&')
      .replace(/\\u0026/g, '&')
      .replace(/\\\\u003d/g, '=')
      .replace(/\\u003d/g, '=')
      .replace(/\\\\u002f/g, '/')
      .replace(/\\u002f/g, '/')
      .replace(/\\"/g, '"')
      .replace(/\\\//g, '/');
  }

  private unescape(s: string): string {
    return s
      .replace(/\\\\u0026/g, '&')
      .replace(/\\u0026/g, '&')
      .replace(/\\\\u003d/g, '=')
      .replace(/\\u003d/g, '=')
      .replace(/\\\//g, '/')
      .replace(/\\"/g, '"')
      .replace(/\\\\/g, '\\');
  }

  private resolveGetavImage(raw?: string | null): string | null {
    if (!raw || !raw.trim()) return null;
    const trimmed = raw.trim();
    if (trimmed.toLowerCase().startsWith('data:')) return null;
    if (trimmed.startsWith('http://') || trimmed.startsWith('https://')) return trimmed;
    if (trimmed.startsWith('//')) return `https:${trimmed}`;
    if (trimmed.startsWith('/images/') || trimmed.startsWith('/cdn/')) {
      return `${Sites.GETAV_CDN}${trimmed}`;
    }
    if (trimmed.startsWith('/')) return `${Sites.GETAV}${trimmed}`;
    return `${Sites.GETAV_CDN}/${trimmed}`;
  }
}
