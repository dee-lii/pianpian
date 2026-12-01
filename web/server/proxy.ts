import { Hono } from 'hono';
import { Readable } from 'node:stream';
import {
  httpGetBuffer,
  httpGetText,
  httpStream,
  imageHeaders,
  refererFor,
} from './net/http.js';
import { convertSrtToVtt } from './parsers/subtitles.js';

export const proxyApp = new Hono();

export function encodeUrlParam(url: string): string {
  return Buffer.from(url, 'utf-8').toString('base64url');
}

export function decodeUrlParam(encoded?: string | null): string | null {
  if (!encoded) return null;
  try {
    const decoded = Buffer.from(encoded, 'base64url').toString('utf-8').trim();
    return decoded.startsWith('http://') || decoded.startsWith('https://') ? decoded : null;
  } catch {
    return null;
  }
}

/** 封面图片反代：自动补防盗链 Referer 与浏览器图片头 */
proxyApp.get('/img', async (c) => {
  const targetUrl = decodeUrlParam(c.req.query('u'));
  if (!targetUrl) return c.text('Invalid image URL', 400);

  try {
    const upstream = await httpStream(targetUrl, {
      headers: imageHeaders(targetUrl),
      timeoutMs: 15_000,
    });

    const ct = upstream.headers['content-type'] || 'image/jpeg';
    const headers = new Headers({
      'Content-Type': Array.isArray(ct) ? ct[0] : ct,
      'Cache-Control': 'public, max-age=86400',
      'Access-Control-Allow-Origin': '*',
    });
    if (upstream.headers['content-length']) {
      headers.set('Content-Length', String(upstream.headers['content-length']));
    }

    return new Response(Readable.toWeb(upstream.stream) as any, {
      status: upstream.statusCode,
      headers,
    });
  } catch (err: any) {
    return c.text(err?.message || 'Image proxy failed', 502);
  }
});

/** HLS M3U8 清单反代：自动重写子清单、分片及 #EXT-X-KEY URI */
proxyApp.get('/hls', async (c) => {
  const targetUrl = decodeUrlParam(c.req.query('u'));
  if (!targetUrl) return c.text('Invalid HLS URL', 400);
  const explicitRef = c.req.query('ref') || '';
  const referer = explicitRef || refererFor(targetUrl);

  try {
    const reqHeaders: Record<string, string> = {};
    if (referer) {
      reqHeaders.Referer = referer;
      try {
        const refOrigin = new URL(referer).origin;
        reqHeaders.Origin = refOrigin;
      } catch {
        // ignore
      }
    }

    const upstream = await httpStream(targetUrl, {
      headers: reqHeaders,
      timeoutMs: 20_000,
    });

    const chunks: Buffer[] = [];
    for await (const chunk of upstream.stream) {
      chunks.push(Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk));
    }
    const rawText = Buffer.concat(chunks).toString('utf-8');
    if (upstream.statusCode < 200 || upstream.statusCode >= 300) {
      return c.text(rawText.slice(0, 300), upstream.statusCode as any);
    }

    const baseUrl = upstream.finalUrl || targetUrl;
    const isMaster = rawText.includes('#EXT-X-STREAM-INF');
    const rewritten = rewriteM3u8Playlist(rawText, baseUrl, referer, isMaster);

    return new Response(rewritten, {
      status: 200,
      headers: {
        'Content-Type': 'application/vnd.apple.mpegurl; charset=utf-8',
        'Cache-Control': 'no-cache',
        'Access-Control-Allow-Origin': '*',
      },
    });
  } catch (err: any) {
    return c.text(err?.message || 'HLS playlist proxy failed', 502);
  }
});

function rewriteM3u8Playlist(
  playlist: string,
  baseUrl: string,
  referer: string,
  isMaster: boolean,
): string {
  const refParam = referer ? `&ref=${encodeURIComponent(referer)}` : '';

  const resolveAbs = (rawRef: string): string => {
    const trimmed = rawRef.trim();
    if (trimmed.startsWith('http://') || trimmed.startsWith('https://')) return trimmed;
    try {
      return new URL(trimmed, baseUrl).toString();
    } catch {
      return trimmed;
    }
  };

  const buildSegProxy = (rawRef: string): string => {
    const abs = resolveAbs(rawRef);
    return `/proxy/seg?u=${encodeUrlParam(abs)}${refParam}`;
  };

  const buildHlsProxy = (rawRef: string): string => {
    const abs = resolveAbs(rawRef);
    return `/proxy/hls?u=${encodeUrlParam(abs)}${refParam}`;
  };

  const lines = playlist.split(/\r?\n/);
  let expectSubPlaylist = false;

  const outLines = lines.map((line) => {
    const trimmed = line.trim();
    if (!trimmed) return line;

    if (trimmed.startsWith('#')) {
      if (trimmed.startsWith('#EXT-X-STREAM-INF')) {
        expectSubPlaylist = true;
      }
      if (trimmed.includes('URI="')) {
        return line.replace(/URI="([^"]+)"/g, (_, uriVal: string) => {
          const isSubM3u8 =
            trimmed.startsWith('#EXT-X-MEDIA') &&
            (uriVal.includes('.m3u8') || uriVal.includes('index.txt'));
          const proxied = isSubM3u8 ? buildHlsProxy(uriVal) : buildSegProxy(uriVal);
          return `URI="${proxied}"`;
        });
      }
      return line;
    }

    const isChildPlaylist =
      expectSubPlaylist ||
      isMaster ||
      /\.m3u8(\?|$)/i.test(trimmed) ||
      /index\.txt(\?|$)/i.test(trimmed);
    expectSubPlaylist = false;

    return isChildPlaylist ? buildHlsProxy(trimmed) : buildSegProxy(trimmed);
  });

  return outLines.join('\n');
}

/** 分片 / MP4 / AES-128 密钥流式反代：完整透传 Range / 206，修正 GetAV .woff2 Content-Type */
proxyApp.get('/seg', async (c) => {
  const targetUrl = decodeUrlParam(c.req.query('u'));
  if (!targetUrl) return c.text('Invalid segment URL', 400);
  const explicitRef = c.req.query('ref') || '';
  const referer = explicitRef || refererFor(targetUrl);

  try {
    const reqHeaders: Record<string, string> = {};
    if (referer) {
      reqHeaders.Referer = referer;
      try {
        reqHeaders.Origin = new URL(referer).origin;
      } catch {
        // ignore
      }
    }
    const range = c.req.header('range');
    const ifRange = c.req.header('if-range');
    if (range) reqHeaders.Range = range;
    if (ifRange) reqHeaders['If-Range'] = ifRange;

    const upstream = await httpStream(targetUrl, {
      headers: reqHeaders,
      timeoutMs: 25_000,
    });

    const rawCt = String(upstream.headers['content-type'] || 'application/octet-stream');
    let contentType = rawCt;
    const lowerUrl = targetUrl.toLowerCase();
    if (
      (lowerUrl.includes('deliveries') || lowerUrl.includes('seg-')) &&
      (rawCt.startsWith('font/') || rawCt.startsWith('image/'))
    ) {
      contentType =
        lowerUrl.includes('woff2') || lowerUrl.includes('seg-')
          ? 'video/mp2t'
          : 'application/octet-stream';
    }

    const headers = new Headers({
      'Content-Type': contentType,
      'Access-Control-Allow-Origin': '*',
      'Accept-Ranges': String(upstream.headers['accept-ranges'] || 'bytes'),
    });
    if (upstream.headers['content-length']) {
      headers.set('Content-Length', String(upstream.headers['content-length']));
    }
    if (upstream.headers['content-range']) {
      headers.set('Content-Range', String(upstream.headers['content-range']));
    }

    return new Response(Readable.toWeb(upstream.stream) as any, {
      status: upstream.statusCode,
      headers,
    });
  } catch (err: any) {
    return c.text(err?.message || 'Segment proxy failed', 502);
  }
});

/** 字幕反代并自动将 SRT 转换为 WebVTT */
proxyApp.get('/sub', async (c) => {
  const targetUrl = decodeUrlParam(c.req.query('u'));
  if (!targetUrl) return c.text('Invalid subtitle URL', 400);

  try {
    const raw = await httpGetText(targetUrl, { timeoutMs: 12_000 });
    const vtt = convertSrtToVtt(raw);
    return new Response(vtt, {
      status: 200,
      headers: {
        'Content-Type': 'text/vtt; charset=utf-8',
        'Access-Control-Allow-Origin': '*',
        'Cache-Control': 'public, max-age=3600',
      },
    });
  } catch (err: any) {
    return c.text(err?.message || 'Subtitle proxy failed', 502);
  }
});
