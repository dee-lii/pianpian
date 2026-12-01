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
import { XtremeStreamPlayer } from './xtremestream.js';

export class PerverzijaParser {
  async latest(page = 1): Promise<VideoPage> {
    const url = page <= 1 ? `${Sites.PERVERZIJA}/` : `${Sites.PERVERZIJA}/page/${page}/`;
    return this.list(url, page);
  }

  async search(keyword: string, page = 1): Promise<VideoPage> {
    const enc = encodeURIComponent(keyword.trim());
    const base = `${Sites.PERVERZIJA}/?s=${enc}`;
    return this.list(page <= 1 ? base : `${base}&page=${page}`, page);
  }

  private async list(url: string, page: number): Promise<VideoPage> {
    const html = await httpGetText(url, {
      headers: browserNavigationHeaders(`${Sites.PERVERZIJA}/`, 'en-US,en;q=0.9'),
    });
    if (isCloudflareChallenge(html)) {
      throw new Error(`Cloudflare challenge at ${url}`);
    }

    const $ = cheerio.load(html);
    const cards: VideoCard[] = [];
    const seen = new Set<string>();

    $('div.video-item').each((_, el) => {
      const node = $(el);
      const a = node.find('.item-thumbnail a[href], a[href]').first();
      const rawHref = a.attr('href');
      if (!rawHref) return;

      const href = rawHref.startsWith('http')
        ? rawHref
        : `${Sites.PERVERZIJA}${rawHref.startsWith('/') ? rawHref : `/${rawHref}`}`;
      const slug = href.replace(/\/+$/, '').split('/').pop() || '';
      if (!slug || seen.has(slug)) return;
      seen.add(slug);

      const imgEl = node.find('img').first();
      const img = [
        imgEl.attr('data-src'),
        imgEl.attr('data-lazy-src'),
        imgEl.attr('src'),
      ].find((s) => s && !s.startsWith('data:'));

      const title = a.attr('title')?.trim() || a.text().trim() || slug;
      const duration =
        node.find('.time_dur, .duration, .video-duration').first().text().trim() || null;

      cards.push({
        site: 'perverzija',
        id: slug,
        title,
        url: href,
        cover: img || null,
        duration,
        code: parseJavCode(title),
      });
    });

    const nextPage =
      $('a[rel="next"], .nav-links .next a, a.next').first().attr('href') || null;
    return { cards, nextPage, currentPage: page };
  }

  async detail(url: string): Promise<VideoDetail> {
    const html = await httpGetText(url, {
      headers: browserNavigationHeaders(`${Sites.PERVERZIJA}/`, 'en-US,en;q=0.9'),
    });
    if (isCloudflareChallenge(html)) {
      throw new Error(`Cloudflare challenge at ${url}`);
    }

    const $ = cheerio.load(html);
    const slug = url.replace(/\/+$/, '').split('/').pop() || '';
    const rawTitle =
      $('h1.entry-title').first().text().trim() ||
      $('h1').first().text().trim() ||
      $('title').text();
    const title = rawTitle.replace(/\s*\|\s*Perverzija\.com\s*$/i, '').trim() || slug;

    const embed =
      $('iframe[src*="xtremestream"], iframe[src*="/player/index.php?data="]')
        .first()
        .attr('src') ||
      /<iframe[^>]+src="([^"]*\/player\/index\.php\?data=[0-9a-fA-F]{32}[^"]*)"/.exec(html)?.[1] ||
      null;

    const extractSectionLinks = (pattern: RegExp): string[] => {
      const m = pattern.exec(html);
      if (!m) return [];
      const sub = cheerio.load(m[1]);
      return Array.from(
        new Set(
          sub('a')
            .map((_, el) => sub(el).text().trim())
            .get()
            .filter(Boolean),
        ),
      );
    };

    const stars = extractSectionLinks(/<strong>\s*Stars?\s*:?\s*<\/strong>([\s\S]{1,1200}?)<\/div>/i);
    const actresses =
      stars.length > 0
        ? stars
        : Array.from(
            new Set(
              $('a[href*="/stars/"]')
                .map((_, el) => $(el).text().trim())
                .get()
                .filter(Boolean),
            ),
          );

    const studio =
      extractSectionLinks(/<strong>\s*(?:Studio|Site)s?\s*:?\s*<\/strong>([\s\S]{1,600}?)<\/div>/i)[0] ||
      $('a[href*="/studio/"]').first().text().trim() ||
      null;

    const secTags = extractSectionLinks(/<strong>\s*Tags?\s*:?\s*<\/strong>([\s\S]{1,8000}?)<\/div>/i);
    const tags =
      secTags.length > 0
        ? secTags
        : Array.from(
            new Set(
              $('a[rel="tag"], a[href*="/tag/"]')
                .map((_, el) => $(el).text().trim())
                .get()
                .filter(Boolean),
            ),
          );

    const isoDur = /"duration"\s*:\s*"(PT[^"]+)"/.exec(html)?.[1];
    const duration = isoDur ? this.parseIsoDuration(isoDur) : null;
    const description =
      $('meta[property="og:description"], meta[name="description"]').attr('content')?.trim() ||
      null;
    const cover = $('meta[property="og:image"]').attr('content')?.trim() || null;

    return {
      card: {
        site: 'perverzija',
        id: slug,
        title,
        url,
        cover,
        duration,
        code: parseJavCode(title),
      },
      actresses,
      tags,
      studio,
      description,
      embedUrl: embed,
    };
  }

  async resolvePlay(detail: VideoDetail): Promise<PlayResult> {
    if (!detail.embedUrl) {
      throw new Error(`Perverzija 详情无 xtremestream iframe: ${detail.card.url}`);
    }
    return XtremeStreamPlayer.resolve(
      'perverzija',
      detail.card.id,
      detail.embedUrl,
      detail.card.url,
    );
  }

  private parseIsoDuration(iso: string): string | null {
    const m = /PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?/.exec(iso);
    if (!m) return null;
    const h = parseInt(m[1] || '0', 10) || 0;
    const min = parseInt(m[2] || '0', 10) || 0;
    const s = parseInt(m[3] || '0', 10) || 0;
    if (h === 0 && min === 0 && s === 0) return null;
    if (h > 0) {
      return `${h}:${String(min).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
    }
    return `${String(min).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
  }
}
