import { PlayResult, PlayStream } from '../types.js';
import { Sites, browserNavigationHeaders, httpGetText } from '../net/http.js';

export class XtremeStreamPlayer {
  static async resolve(
    site: string,
    videoId: string,
    embedUrl: string,
    pageReferer = `${Sites.PERVERZIJA}/`,
  ): Promise<PlayResult> {
    const dataMatch = /[?&]data=([0-9a-fA-F]{32})/.exec(embedUrl);
    const originMatch = /^(https?:\/\/[^/]+)/.exec(embedUrl);
    const origin = originMatch ? originMatch[1] : Sites.XTREME_HOSTS[0];
    const dataId = dataMatch ? dataMatch[1] : null;

    if (dataId) {
      let bootVt: string | null = null;
      try {
        const pageHtml = await httpGetText(embedUrl, {
          headers: browserNavigationHeaders(pageReferer, 'en-US,en;q=0.9'),
        });
        const directM3u8 = /https?:\/\/[^"'\s]+\.m3u8[^"'\s]*/.exec(pageHtml)?.[0];
        if (directM3u8) {
          return {
            site,
            id: videoId,
            streams: [
              {
                label: 'XtremeStream · 直连 HLS',
                url: directM3u8,
                type: 'hls',
                referer: `${origin}/`,
                headers: { Referer: `${origin}/`, Origin: origin },
              },
            ],
          };
        }
        bootVt = XtremeStreamPlayer.extractBootSignature(pageHtml);
      } catch {
        // Ignore and try proto_api
      }

      const candidateHosts = [origin, ...Sites.XTREME_HOSTS.filter((h) => h !== origin)];
      for (const host of candidateHosts) {
        const attempts: string[] = [];
        if (bootVt) {
          const encVt = encodeURIComponent(bootVt);
          attempts.push(`${host}/player/proto_api.php?data=${dataId}&vt=${encVt}`);
          attempts.push(`${host}/player/proto_api.php?data=${dataId}&op=castmedia&q=${encVt}`);
        }
        attempts.push(`${host}/player/proto_api.php?_b=boot0&data=${dataId}`);

        for (const apiUrl of attempts) {
          try {
            const body = await httpGetText(apiUrl, {
              headers: {
                'X-XS-P': '1',
                Referer: embedUrl,
                Origin: host,
              },
              timeoutMs: 8000,
            });
            const streams = XtremeStreamPlayer.parseProtoApi(body, host, `${host}/`);
            if (streams.length > 0) {
              return { site, id: videoId, streams };
            }
          } catch {
            // Try next node
          }
        }
      }
    }

    return {
      site,
      id: videoId,
      streams: [
        {
          label: '网页嵌入播放（XtremeStream）',
          url: embedUrl,
          type: 'embed',
          referer: pageReferer,
        },
      ],
    };
  }

  static extractBootSignature(html: string): string | null {
    const m = /boot\(\s*["']?[0-9a-fA-F]{32}["']?\s*,\s*["']([^"']+)["']/.exec(html);
    return m?.[1]?.trim() || null;
  }

  static parseProtoApi(body: string, origin: string, referer = `${origin}/`): PlayStream[] {
    const out: PlayStream[] = [];
    const trimmed = body.trim();
    const headers = { Referer: referer, Origin: origin.replace(/\/+$/, '') };

    if (trimmed.startsWith('#EXTM3U') || trimmed.includes('#EXT-X-STREAM-INF')) {
      const re = /#EXT-X-STREAM-INF:[^\n]*RESOLUTION=(\d+)x(\d+)[^\n]*\n(\S+)/g;
      let m: RegExpExecArray | null;
      while ((m = re.exec(trimmed)) !== null) {
        const h = parseInt(m[2], 10);
        const rel = m[3];
        const url = rel.startsWith('http')
          ? rel
          : `${origin}${rel.startsWith('/') ? '' : '/'}${rel}`;
        out.push({
          label: `${h}p`,
          url,
          type: 'hls',
          quality: isNaN(h) ? null : h,
          referer,
          headers,
        });
      }
      return out.sort((a, b) => (b.quality || 0) - (a.quality || 0));
    }

    const jsonRe = /"(?:file|url|src)"\s*:\s*"((?:[^"\\]|\\.)*)"/g;
    let m: RegExpExecArray | null;
    while ((m = jsonRe.exec(body)) !== null) {
      const u = m[1].replace(/\\\//g, '/').replace(/\\u0026/g, '&');
      if (u.includes('m3u8') || u.includes('.mp4')) {
        out.push({
          label: u.includes('m3u8') ? 'XtremeStream · HLS' : 'XtremeStream · MP4',
          url: u,
          type: u.includes('m3u8') ? 'hls' : 'mp4',
          referer,
          headers,
        });
      }
    }
    return out;
  }
}
