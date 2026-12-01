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

export class JavhdParser {
  async latest(page = 1, sort = ''): Promise<VideoPage> {
    let path = '/en/japanese-porn-videos';
    if (sort) path += `/${sort}`;
    if (page > 1) path += `?page=${page}`;
    return this.ajaxList(path);
  }

  async search(keyword: string, page = 1): Promise<VideoPage> {
    const enc = encodeURIComponent(keyword.trim());
    const path = `/en/search?q=${enc}${page > 1 ? `&page=${page}` : ''}`;
    return this.ajaxList(path);
  }

  private async ajaxList(path: string): Promise<VideoPage> {
    const url = `${Sites.JAVHD}${path}`;
    const body = await httpGetText(url, {
      headers: {
        'X-Requested-With': 'XMLHttpRequest',
        Referer: `${Sites.JAVHD}/en/`,
      },
    });
    return this.parseAjaxBody(body);
  }

  parseAjaxBody(body: string): VideoPage {
    let html = body;
    try {
      const parsed = JSON.parse(body);
      if (typeof parsed.template === 'string') {
        html = parsed.template;
      }
    } catch {
      const m = /"template"\s*:\s*"((?:[^"\\]|\\.)*)"/.exec(body);
      if (m) {
        try {
          html = JSON.parse(`"${m[1]}"`);
        } catch {
          html = m[1].replace(/\\u003[cC]/g, '<').replace(/\\u003[eE]/g, '>').replace(/\\"/g, '"').replace(/\\\//g, '/');
        }
      }
    }

    const cards: VideoCard[] = [];
    const compRe = /<thumb-component\b((?:[^>"]|"[^"]*")*)>/g;
    let m: RegExpExecArray | null;
    while ((m = compRe.exec(html)) !== null) {
      const attrs = this.parseAttrs(m[1]);
      const videoId = attrs['video-id'];
      const link = attrs['link-content'];
      if (!videoId || !link) continue;
      const fullUrl = link.startsWith('http') ? link : `${Sites.JAVHD}${link}`;
      const title = attrs['title'] || videoId;
      cards.push({
        site: 'javhd',
        id: videoId,
        title,
        url: fullUrl,
        cover: attrs['url-thumb'] || null,
        isPremium: attrs['has-label'] === 'premium',
        code: parseJavCode(title),
      });
    }

    const totalPages = parseInt(/"total_pages"\s*:\s*(\d+)/.exec(body)?.[1] || '0', 10) || null;
    const currentPage = parseInt(/"current_page"\s*:\s*(\d+)/.exec(body)?.[1] || '1', 10) || 1;
    const nextRaw = /"next"\s*:\s*"((?:[^"\\]|\\.)*)"/.exec(body)?.[1]?.replace(/\\\//g, '/');

    return {
      cards,
      nextPage: nextRaw && nextRaw.trim() ? nextRaw : null,
      currentPage,
      totalPages,
    };
  }

  async detail(url: string): Promise<VideoDetail> {
    const html = await httpGetText(url, {
      headers: browserNavigationHeaders(`${Sites.JAVHD}/en/`, 'en-US,en;q=0.9'),
    });
    if (isCloudflareChallenge(html)) {
      throw new Error(`Cloudflare challenge at ${url}`);
    }

    const $ = cheerio.load(html);
    const playerComp = $('player-component').first();
    const contentId =
      playerComp.attr('content-id') ||
      /\/en\/id\/(\d+)(?:\/|$)/.exec(url)?.[1] ||
      /videoId[=/](\d+)/.exec(html)?.[1] ||
      url.split('/id/')[1]?.split('/')[0] ||
      '';
    const contentPath = playerComp.attr('content-path');

    const h1 = $('h1').first();
    const rawTitle =
      h1.attr('title')?.trim() ||
      h1.text().trim() ||
      $('meta[property="og:title"]').attr('content')?.trim() ||
      $('title').text();
    const title = rawTitle.replace(/\s*\|\s*JAVHD\s*$/i, '').trim();

    const ldJson =
      /<script[^>]*application\/ld\+json[^>]*>([\s\S]*?)<\/script>/i.exec(html)?.[1] || '';
    const releaseDate = /"uploadDate"\s*:\s*"(\d{4}-\d{2}-\d{2})"/.exec(ldJson)?.[1] || null;
    const ldThumb = /"thumbnailUrl"\s*:\s*"((?:[^"\\]|\\.)*)"/
      .exec(ldJson)?.[1]
      ?.replace(/\\\//g, '/');
    const ldDesc = /"description"\s*:\s*"((?:[^"\\]|\\.)*)"/
      .exec(ldJson)?.[1]
      ?.replace(/\\"/g, '"')
      ?.replace(/\\\//g, '/');

    const cover =
      $('meta[property="og:image"]').attr('content')?.trim() ||
      ldThumb ||
      /"poster"\s*:\s*"((?:[^"\\]|\\.)*)"/.exec(html)?.[1]?.replace(/\\\//g, '/') ||
      null;

    const actresses = Array.from(
      new Set(
        $('a[href*="/model/"], .content-info__link[href*="/model/"]')
          .map((_, el) => $(el).text().trim())
          .get()
          .filter(Boolean),
      ),
    );
    const tags = Array.from(
      new Set(
        $('a[href*="/sex-categories/"], a[href*="category"], .adaptive-page-video__categories a')
          .map((_, el) => $(el).text().trim())
          .get()
          .filter(Boolean),
      ),
    );

    const embedUrl = contentPath
      ? contentPath.startsWith('http')
        ? contentPath
        : `${Sites.JAVHD}${contentPath}`
      : null;

    return {
      card: {
        site: 'javhd',
        id: contentId,
        title,
        url,
        cover,
        isPremium: /premium/i.test(html) && Boolean(contentPath?.includes('is_trailer=1')),
        code: parseJavCode(title),
      },
      actresses,
      tags,
      releaseDate,
      description: ldDesc || $('meta[name="description"]').attr('content')?.trim() || null,
      embedUrl,
    };
  }

  async resolvePlay(detail: VideoDetail): Promise<PlayResult> {
    const apiPath =
      detail.embedUrl || `/en/player_api?videoId=${detail.card.id}&is_trailer=1`;
    const url = apiPath.startsWith('http') ? apiPath : `${Sites.JAVHD}${apiPath}`;
    const body = await httpGetText(url, {
      headers: {
        'X-Requested-With': 'XMLHttpRequest',
        Referer: detail.card.url,
      },
    });
    return this.parsePlayerApi(body, detail.card.id, detail.card.url);
  }

  parsePlayerApi(json: string, id: string, pageReferer = `${Sites.JAVHD}/`): PlayResult {
    const streams: PlayStream[] = [];
    const re = /\{[^{}]*"src"\s*:\s*"((?:[^"\\]|\\.)*)"[^{}]*\}/g;
    let m: RegExpExecArray | null;
    while ((m = re.exec(json)) !== null) {
      const obj = m[0];
      const src = m[1].replace(/\\\//g, '/').replace(/\\u0026/g, '&');
      const label = /"label"\s*:\s*"([^"]*)"/.exec(obj)?.[1] || 'video';
      const res = parseInt(/"res"\s*:\s*"?([0-9]+)"?/.exec(obj)?.[1] || '0', 10) || null;
      const type = /"type"\s*:\s*"([^"]*)"/.exec(obj)?.[1] || '';
      streams.push({
        label,
        url: src,
        type: type.includes('mp4') || src.includes('.mp4') ? 'mp4' : 'hls',
        quality: res,
        referer: pageReferer,
        headers: { Referer: pageReferer, Origin: Sites.JAVHD },
      });
    }
    if (streams.length === 0) {
      throw new Error(`JavHD player_api 未返回可用流`);
    }
    return { site: 'javhd', id, streams };
  }

  private parseAttrs(attrText: string): Record<string, string> {
    const out: Record<string, string> = {};
    const re = /(?:^|\s):?([A-Za-z][A-Za-z0-9_-]*)="([^"]*)"/g;
    let m: RegExpExecArray | null;
    while ((m = re.exec(attrText)) !== null) {
      out[m[1].toLowerCase()] = m[2]
        .replace(/&quot;/g, '"')
        .replace(/&amp;/g, '&')
        .replace(/\\\//g, '/');
    }
    return out;
  }
}
