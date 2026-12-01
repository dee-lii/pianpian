import { PlayResult, PlayStream } from '../types.js';
import { Sites, httpGetText, iframeHeaders } from '../net/http.js';

export class HelvidPlayer {
  static async resolve(
    site: string,
    videoId: string,
    embedUrl: string | null | undefined,
    pageReferer: string,
  ): Promise<PlayResult> {
    const cleanId = videoId.trim().replace(/\/+$/, '').split('/').pop() || videoId;
    const targetEmbed = embedUrl && embedUrl.trim() ? embedUrl.trim() : `${Sites.UPLOAD18_PLAY}${cleanId}`;
    const embedOrigin = HelvidPlayer.extractOriginReferer(targetEmbed);

    const html = await httpGetText(targetEmbed, {
      headers: iframeHeaders(pageReferer),
    });

    const streams = HelvidPlayer.parsePlayerHtml(html, embedOrigin);
    if (streams.length === 0) {
      throw new Error(`HELVID 播放页未返回可用流: ${targetEmbed}`);
    }
    return { site, id: videoId, streams };
  }

  static parsePlayerHtml(html: string, embedOrigin = 'https://upload18.to/'): PlayStream[] {
    const cfg = HelvidPlayer.extractPlayerConfig(html);
    const streams: PlayStream[] = [];
    const originNoSlash = embedOrigin.replace(/\/+$/, '');
    const headers: Record<string, string> = {
      Referer: embedOrigin,
      Origin: originNoSlash,
    };

    if (cfg.m3u8) {
      streams.push({
        label: 'helvid · 签名直连',
        url: cfg.m3u8,
        type: 'hls',
        quality: 1080,
        referer: embedOrigin,
        headers,
      });
    }

    if (cfg.alternate720 && !streams.some((s) => s.url === cfg.alternate720)) {
      streams.push({
        label: 'helvid · alternate720',
        url: cfg.alternate720,
        type: 'hls',
        quality: 720,
        referer: embedOrigin,
        headers,
      });
    }

    if (streams.length === 0) {
      const unescaped = html.replace(/\\\//g, '/').replace(/\\u0026/g, '&');
      const re = /https?:\/\/[^"'\s]+\.m3u8[^"'\s]*/g;
      let m: RegExpExecArray | null;
      while ((m = re.exec(unescaped)) !== null) {
        const url = HelvidPlayer.unescapeJson(m[0]);
        if (!streams.some((s) => s.url === url)) {
          streams.push({
            label: 'helvid · HLS',
            url,
            type: 'hls',
            referer: embedOrigin,
            headers,
          });
        }
      }
    }

    return streams;
  }

  static extractPlayerConfig(html: string): Record<string, string> {
    const m = /window\.PLAYER_CONFIG\s*=\s*\{([\s\S]*?)\};/.exec(html);
    if (!m) return {};
    const body = m[1];
    const out: Record<string, string> = {};
    for (const key of ['m3u8', 'alternate720', 'videoHash', 'videoKey', 'vodId']) {
      const km = new RegExp(`"${key}"\\s*:\\s*"((?:[^"\\\\]|\\\\.)*)"`).exec(body);
      if (km && km[1]) {
        out[key] = HelvidPlayer.unescapeJson(km[1]);
      }
    }
    return out;
  }

  static extractOriginReferer(url: string): string {
    try {
      const u = new URL(url);
      return `${u.protocol}//${u.host}/`;
    } catch {
      return 'https://upload18.to/';
    }
  }

  static unescapeJson(s: string): string {
    return s
      .replace(/\\\\u0026/g, '&')
      .replace(/\\u0026/g, '&')
      .replace(/\\\//g, '/')
      .replace(/\\"/g, '"')
      .replace(/\\\\/g, '\\');
  }
}
