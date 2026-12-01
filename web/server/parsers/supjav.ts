import * as cheerio from 'cheerio';
import {
  PlayResult,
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
import { HelvidPlayer } from './helvid.js';

export class SupJavParser {
  async latest(page = 1): Promise<VideoPage> {
    const url = page <= 1 ? `${Sites.SUPJAV}/` : `${Sites.SUPJAV}/?page=${page}`;
    return this.list(url, page);
  }

  async search(keyword: string, page = 1): Promise<VideoPage> {
    const enc = encodeURIComponent(keyword.trim());
    const url = `${Sites.SUPJAV}/search?keyword=${enc}${page > 1 ? `&page=${page}` : ''}`;
    return this.list(url, page);
  }

  private async list(url: string, page: number): Promise<VideoPage> {
    const html = await httpGetText(url, {
      headers: browserNavigationHeaders(`${Sites.SUPJAV}/`),
    });
    if (isCloudflareChallenge(html)) {
      throw new Error(`Cloudflare challenge at ${url}`);
    }

    const $ = cheerio.load(html);
    const cards: VideoCard[] = [];
    const seen = new Set<string>();

    $('div.box-item').each((_, el) => {
      const node = $(el);
      const a = node.find('a[href*="/video/"]').first();
      const rawHref = a.attr('href');
      if (!rawHref) return;

      const href = rawHref.startsWith('http')
        ? rawHref
        : rawHref.startsWith('/')
          ? `${Sites.SUPJAV}${rawHref}`
          : `${Sites.SUPJAV}/${rawHref}`;
      const code = this.extractSlug(href);
      if (!code || seen.has(code)) return;
      seen.add(code);

      const imgEl = node.find('img').first();
      const img = [
        imgEl.attr('data-src'),
        imgEl.attr('data-original'),
        imgEl.attr('src'),
      ].find((src) => src && !src.startsWith('data:'));

      const rawTitle =
        node.find('.detail a').first().text().trim() ||
        imgEl.attr('alt')?.trim() ||
        a.attr('alt')?.trim() ||
        code;
      const title = this.cleanTitle(rawTitle);
      const duration = node.find('.duration, .time').first().text().trim() || null;

      cards.push({
        site: 'supjav',
        id: code,
        title,
        url: href,
        cover: img || null,
        duration,
        code: parseJavCode(code) || parseJavCode(title),
      });
    });

    const nextHref = $('.pagination a')
      .filter((_, el) => $(el).text().includes('Next'))
      .first()
      .attr('href');
    let nextPage: string | null = null;
    if (nextHref) {
      try {
        nextPage = new URL(nextHref, url).toString();
      } catch {
        nextPage = nextHref;
      }
    }

    return { cards, nextPage, currentPage: page };
  }

  async detail(url: string): Promise<VideoDetail> {
    const html = await httpGetText(url, {
      headers: browserNavigationHeaders(`${Sites.SUPJAV}/`),
    });
    if (isCloudflareChallenge(html)) {
      throw new Error(`Cloudflare challenge at ${url}`);
    }

    const $ = cheerio.load(html);
    const codeFromUrl = this.extractSlug(url);
    const codeMatch = /<span>\s*Code:\s*<\/span>\s*<span>([\s\S]{0,200}?)<\/span>/i.exec(html);
    const codeField = codeMatch ? cheerio.load(codeMatch[1]).text().trim() : '';
    const code = codeField && !this.isPlaceholder(codeField) ? codeField : codeFromUrl;

    const rawTitle =
      $('#page-video h1, h1').first().text().trim() ||
      $('meta[property="og:title"]').attr('content')?.trim() ||
      code;
    const title = this.cleanTitle(rawTitle);

    const embed =
      $('#player iframe, .player iframe, iframe[src*="upload18"], iframe[src*="/play/index/"]')
        .first()
        .attr('src')
        ?.trim() || null;

    const actressSet = new Set<string>();
    $('a[href*="/actor/"], .actors a').each((_, el) => {
      const t = $(el).text().trim();
      if (t && !this.isPlaceholder(t)) actressSet.add(t);
    });
    const spanAct = /<span>\s*Actresses?:\s*<\/span>\s*<span>([\s\S]{0,200}?)<\/span>/i.exec(html);
    if (spanAct) {
      const sub = cheerio.load(spanAct[1]);
      const links = sub('a')
        .map((_, el) => sub(el).text().trim())
        .get();
      const items = links.length > 0 ? links : sub.text().split(/[,、/]/).map((s) => s.trim());
      items.forEach((t) => {
        if (t && !this.isPlaceholder(t)) actressSet.add(t);
      });
    }

    const tagSet = new Set<string>();
    $('a[href*="/tag/"], .tags a, a[href*="/category/"]').each((_, el) => {
      const t = $(el).text().trim();
      if (t && t.length <= 36 && !this.isPlaceholder(t)) tagSet.add(t);
    });

    const runtimeMatch = /<span>\s*Runtime:\s*<\/span>\s*<span>([\s\S]{0,200}?)<\/span>/i.exec(html);
    const runtimeRaw = runtimeMatch ? cheerio.load(runtimeMatch[1]).text().trim() : '';
    const duration =
      runtimeRaw && !this.isPlaceholder(runtimeRaw) ? this.normalizeRuntime(runtimeRaw) : null;

    const cover =
      $('meta[property="og:image"]').attr('content')?.trim() ||
      $('#page-video img[data-src]').attr('data-src')?.trim() ||
      $('#page-video img[src]').attr('src')?.trim() ||
      null;

    return {
      card: {
        site: 'supjav',
        id: code,
        title,
        url,
        cover,
        duration,
        code: parseJavCode(code) || parseJavCode(title),
      },
      actresses: Array.from(actressSet),
      tags: Array.from(tagSet),
      embedUrl: embed,
    };
  }

  async resolvePlay(detail: VideoDetail): Promise<PlayResult> {
    return HelvidPlayer.resolve('supjav', detail.card.id, detail.embedUrl, detail.card.url);
  }

  private extractSlug(url: string): string {
    const m1 = /\/video\/([a-zA-Z0-9-]+)/.exec(url);
    if (m1) return m1[1];
    const m2 = /[?&]slug=([a-zA-Z0-9-]+)/.exec(url);
    if (m2) return m2[1];
    return url.replace(/\/+$/, '').split('/').pop() || url;
  }

  private cleanTitle(raw: string): string {
    return raw
      .replace(/\s*JAV Video HD\s*\|\s*SupJav\s*$/i, '')
      .replace(/\s*\|\s*SupJav\s*$/i, '')
      .trim();
  }

  private isPlaceholder(s: string): boolean {
    return /^(unknown|updating|n\/a|-|none)$/i.test(s.trim());
  }

  private normalizeRuntime(raw: string): string {
    const m = /^(\d{1,3})\s*min/i.exec(raw.trim());
    if (m) {
      const mins = parseInt(m[1], 10);
      if (!isNaN(mins)) {
        return mins >= 60
          ? `${Math.floor(mins / 60)}:${String(mins % 60).padStart(2, '0')}:00`
          : `${mins}:00`;
      }
    }
    return raw.trim();
  }
}
