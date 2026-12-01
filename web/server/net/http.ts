import http from 'node:http';
import https from 'node:https';
import http2 from 'node:http2';
import net from 'node:net';
import tls from 'node:tls';
import zlib from 'node:zlib';
import { Readable } from 'node:stream';
import { HttpsProxyAgent } from 'https-proxy-agent';
import { SocksProxyAgent } from 'socks-proxy-agent';
import { ProxyConfig } from '../types.js';
import { store } from '../store.js';

export const Sites = {
  SUPJAV: 'https://supjav.blog',
  UPLOAD18_PLAY: 'https://upload18.to/play/index/',
  PERVERZIJA: 'https://tube.perverzija.com',
  XTREME_HOSTS: [
    'https://perv.xtremestream.xyz',
    'https://pervm1.xtremestream.xyz',
    'https://pervm2.xtremestream.xyz',
    'https://pervl5.xtremestream.xyz',
    'https://pervl6.xtremestream.xyz',
  ],
  GETAV: 'https://getav.net',
  GETAV_CDN: 'https://static.worldstatic.com',
  JAVHD: 'https://javhd.com',
  REMOTE_CONFIG_URL:
    'https://gist.githubusercontent.com/ios151/6d0c896bfc5771978aa630db763b7af5/raw/insav.json',
  APPLE_UA:
    'Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1',
};

export function refererFor(url: string): string {
  const lower = url.toLowerCase();
  if (lower.includes('helvid') || lower.includes('upload18')) return 'https://upload18.to/';
  if (lower.includes('xtremestream') || lower.includes('perverzija')) return `${Sites.PERVERZIJA}/`;
  if (lower.includes('javhd') || lower.includes('cdnjhd')) return `${Sites.JAVHD}/`;
  if (lower.includes('getav') || lower.includes('worldstatic')) return `${Sites.GETAV}/`;
  if (lower.includes('supjav')) return `${Sites.SUPJAV}/`;
  return '';
}

export function browserNavigationHeaders(
  referer?: string,
  acceptLanguage = 'zh-CN,zh;q=0.9,en;q=0.8',
): Record<string, string> {
  const headers: Record<string, string> = {
    'User-Agent': Sites.APPLE_UA,
    Accept: 'text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,*/*;q=0.8',
    'Accept-Language': acceptLanguage,
    'Sec-Fetch-Dest': 'document',
    'Sec-Fetch-Mode': 'navigate',
    'Sec-Fetch-Site': referer ? 'same-origin' : 'none',
    'Sec-Fetch-User': '?1',
    'Upgrade-Insecure-Requests': '1',
  };
  if (referer) {
    headers.Referer = referer;
  }
  return headers;
}

/** HELVID (upload18) 必须使用 iframe 头，防止被当成地址栏直访而隐藏 PLAYER_CONFIG */
export function iframeHeaders(referer: string): Record<string, string> {
  return {
    'User-Agent': Sites.APPLE_UA,
    Accept: 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8',
    'Accept-Language': 'zh-CN,zh;q=0.9,en;q=0.8',
    Referer: referer,
    'Sec-Fetch-Dest': 'iframe',
    'Sec-Fetch-Mode': 'navigate',
    'Sec-Fetch-Site': 'cross-site',
  };
}

export function imageHeaders(targetUrl: string): Record<string, string> {
  const ref = refererFor(targetUrl);
  const headers: Record<string, string> = {
    'User-Agent': Sites.APPLE_UA,
    Accept: 'image/avif,image/webp,image/apng,image/*,*/*;q=0.8',
    'Accept-Language': 'zh-CN,zh;q=0.9,en;q=0.8',
    'Sec-Fetch-Dest': 'image',
    'Sec-Fetch-Mode': 'no-cors',
    'Sec-Fetch-Site': 'cross-site',
  };
  if (ref) headers.Referer = ref;
  return headers;
}

export function isCloudflareChallenge(html: string): boolean {
  return (
    (html.includes('Attention Required') &&
      !html.includes('video-item') &&
      !html.includes('entry-title')) ||
    html.includes('cf-browser-verification') ||
    html.includes('cf_chl_opt') ||
    html.includes('Just a moment...') ||
    html.includes('Checking your browser before accessing') ||
    html.includes('Enable JavaScript and cookies to continue')
  );
}

export class HttpError extends Error {
  constructor(
    public readonly statusCode: number,
    public readonly url: string,
    public readonly snippet: string,
  ) {
    const host = (() => {
      try {
        return new URL(url).hostname;
      } catch {
        return url;
      }
    })();
    const msg = isCloudflareChallenge(snippet)
      ? `站点 ${host} 返回 Cloudflare 安全拦截 (HTTP ${statusCode})，请尝试切换代理节点或稍后重试`
      : `请求 ${host} 失败 (HTTP ${statusCode})`;
    super(msg);
  }
}

export interface RequestOptions {
  method?: 'GET' | 'HEAD';
  headers?: Record<string, string>;
  followRedirects?: boolean;
  timeoutMs?: number;
  proxyOverride?: ProxyConfig;
  /** 独立连接槽位（0 为常规共享连接；下载器各线程传入不同槽位以建立多条独立 TCP/TLS 并发管道） */
  connectionSlot?: number;
}

export interface StreamResponse {
  statusCode: number;
  statusMessage: string;
  headers: http.IncomingHttpHeaders;
  stream: Readable;
  finalUrl: string;
}

type TunnelAgent = SocksProxyAgent | HttpsProxyAgent<string>;

function resolveEffectiveProxy(proxyOverride?: ProxyConfig): ProxyConfig | null {
  const cfg = proxyOverride ?? store.getState().proxy;
  if (!cfg || !cfg.enabled || !cfg.host?.trim() || !(cfg.port >= 1 && cfg.port <= 65535)) {
    return null;
  }
  return cfg;
}

function proxySignature(cfg: ProxyConfig | null): string {
  if (!cfg) return 'direct';
  return `${cfg.type}://${cfg.username || ''}@${cfg.host.trim()}:${cfg.port}`;
}

const agentPool = new Map<string, TunnelAgent>();

function buildAgent(proxyCfg?: ProxyConfig): TunnelAgent | undefined {
  const cfg = resolveEffectiveProxy(proxyCfg);
  if (!cfg) return undefined;
  const sig = proxySignature(cfg);
  const cached = agentPool.get(sig);
  if (cached) return cached;

  const auth =
    cfg.username && cfg.username.trim()
      ? `${encodeURIComponent(cfg.username.trim())}:${encodeURIComponent(cfg.password || '')}@`
      : '';
  const hostPort = `${cfg.host.trim()}:${cfg.port}`;
  const agent =
    cfg.type === 'SOCKS'
      ? new SocksProxyAgent(`socks5h://${auth}${hostPort}`, { keepAlive: true, maxSockets: 64 })
      : new HttpsProxyAgent(`http://${auth}${hostPort}`, { keepAlive: true, maxSockets: 64 });

  if (agentPool.size > 8) agentPool.clear();
  agentPool.set(sig, agent);
  return agent;
}

/** 提取清晰的底层网络错误描述（兼容双栈 Happy Eyeballs 抛出的空 message AggregateError） */
function formatNetworkError(err: any, rawUrl: string, usingProxy: boolean): Error {
  if (err instanceof HttpError) return err;
  let host = rawUrl;
  try {
    host = new URL(rawUrl).hostname;
  } catch {
    // ignore
  }

  let detail = '';
  if (err && Array.isArray(err.errors) && err.errors.length > 0) {
    const codes = Array.from(
      new Set(err.errors.map((e: any) => e?.code || e?.message).filter(Boolean)),
    );
    detail = codes.join(', ');
  } else {
    detail = err?.code || err?.message || String(err || '未知网络错误');
  }

  if (!usingProxy) {
    return new Error(
      `无法直连 ${host} (${detail})，请在右上角「系统设置」中启用出站代理后重试`,
    );
  }
  return new Error(`通过代理连接 ${host} 失败 (${detail})`);
}

function getCookieForUrl(urlObj: URL): string | undefined {
  const cookies = store.getState().cookies;
  const host = urlObj.hostname;
  for (const [domain, cookieStr] of Object.entries(cookies)) {
    if (host === domain || host.endsWith(`.${domain}`)) {
      return cookieStr;
    }
  }
  return undefined;
}

function saveResponseCookies(urlObj: URL, setCookieHeader?: string | string[]): void {
  if (!setCookieHeader) return;
  const list = Array.isArray(setCookieHeader) ? setCookieHeader : [setCookieHeader];
  const host = urlObj.hostname;
  const existing = store.getState().cookies[host] || '';
  const map = new Map<string, string>();
  existing
    .split(';')
    .map((s) => s.trim())
    .filter(Boolean)
    .forEach((pair) => {
      const eq = pair.indexOf('=');
      if (eq > 0) map.set(pair.slice(0, eq).trim(), pair.slice(eq + 1).trim());
    });
  for (const raw of list) {
    const firstPart = raw.split(';')[0]?.trim();
    if (!firstPart) continue;
    const eq = firstPart.indexOf('=');
    if (eq > 0) {
      map.set(firstPart.slice(0, eq).trim(), firstPart.slice(eq + 1).trim());
    }
  }
  if (map.size > 0) {
    const merged = Array.from(map.entries())
      .map(([k, v]) => `${k}=${v}`)
      .join('; ');
    store.setCookieHeader(host, merged);
  }
}

function wrapDecompression(resStream: Readable, encodingHeader?: string, method = 'GET'): Readable {
  if (method === 'HEAD') return resStream;
  const encoding = (encodingHeader || '').toLowerCase();
  let outputStream: Readable = resStream;
  if (encoding === 'gzip' || encoding === 'x-gzip') {
    outputStream = resStream.pipe(zlib.createGunzip());
  } else if (encoding === 'deflate') {
    outputStream = resStream.pipe(zlib.createInflate());
  } else if (encoding === 'br') {
    outputStream = resStream.pipe(zlib.createBrotliDecompress());
  }
  if (outputStream !== resStream) {
    resStream.on('error', (err) => outputStream.destroy(err));
  }
  return outputStream;
}

// ---------- HTTP/2 多路复用连接池（同时支持直连与 HTTP / SOCKS5 代理隧道） ----------
const h2SessionPool = new Map<string, http2.ClientHttp2Session>();
const h2PendingConnect = new Map<string, Promise<http2.ClientHttp2Session | null>>();
const h1OnlyOrigins = new Set<string>();

async function openTlsSocket(
  urlObj: URL,
  agent: TunnelAgent | undefined,
  timeoutMs: number,
): Promise<tls.TLSSocket> {
  const host = urlObj.hostname;
  const port = urlObj.port ? parseInt(urlObj.port, 10) : 443;

  let rawSocket: net.Socket | undefined;
  if (agent) {
    rawSocket = await Promise.race([
      agent.connect({} as http.ClientRequest, { host, port, secureEndpoint: false }),
      new Promise<never>((_, reject) =>
        setTimeout(() => reject(new Error(`代理隧道握手超时 (${timeoutMs}ms)`)), timeoutMs),
      ),
    ]);
  }

  return new Promise<tls.TLSSocket>((resolve, reject) => {
    const tlsSocket = rawSocket
      ? tls.connect({
          socket: rawSocket,
          servername: net.isIP(host) ? undefined : host,
          ALPNProtocols: ['h2', 'http/1.1'],
        })
      : tls.connect({
          host,
          port,
          servername: net.isIP(host) ? undefined : host,
          ALPNProtocols: ['h2', 'http/1.1'],
        });

    const timer = setTimeout(() => {
      tlsSocket.destroy(new Error(`TLS 握手超时 (${timeoutMs}ms)`));
    }, timeoutMs);

    const onError = (err: Error) => {
      clearTimeout(timer);
      reject(err);
    };

    tlsSocket.once('error', onError);
    tlsSocket.once('secureConnect', () => {
      clearTimeout(timer);
      tlsSocket.removeListener('error', onError);
      resolve(tlsSocket);
    });
  });
}

async function acquireH2Session(
  urlObj: URL,
  proxyCfg: ProxyConfig | null,
  agent: TunnelAgent | undefined,
  timeoutMs: number,
  connectionSlot = 0,
): Promise<{ session: http2.ClientHttp2Session | null; fallbackSocket?: tls.TLSSocket }> {
  const originKey = `${proxySignature(proxyCfg)}|${urlObj.origin}`;
  if (h1OnlyOrigins.has(originKey)) {
    return { session: null };
  }

  const poolKey = `${originKey}|slot:${connectionSlot}`;
  const existing = h2SessionPool.get(poolKey);
  if (existing && !existing.closed && !existing.destroyed) {
    return { session: existing };
  }
  h2SessionPool.delete(poolKey);

  const pending = h2PendingConnect.get(poolKey);
  if (pending) {
    const shared = await pending;
    if (shared && !shared.closed && !shared.destroyed) {
      return { session: shared };
    }
    return { session: null };
  }

  let fallbackSocketForCaller: tls.TLSSocket | undefined;
  const connectPromise = (async (): Promise<http2.ClientHttp2Session | null> => {
    const tlsSocket = await openTlsSocket(urlObj, agent, timeoutMs);
    if (tlsSocket.alpnProtocol !== 'h2') {
      h1OnlyOrigins.add(originKey);
      fallbackSocketForCaller = tlsSocket;
      return null;
    }

    // 调大 HTTP/2 流控接收窗口至 16MB/32MB，消除跨境高延迟链路下默认 64KB 窗口导致的吞吐受限
    const session = http2.connect(urlObj.origin, {
      createConnection: () => tlsSocket,
      settings: {
        initialWindowSize: 16 * 1024 * 1024,
      },
    });
    try {
      session.setLocalWindowSize(32 * 1024 * 1024);
    } catch {
      // ignore
    }

    const evict = () => {
      if (h2SessionPool.get(poolKey) === session) {
        h2SessionPool.delete(poolKey);
      }
    };
    session.on('error', () => {
      evict();
    });
    session.on('close', evict);
    session.on('goaway', evict);
    session.setTimeout(55_000, () => {
      evict();
      session.close();
    });

    h2SessionPool.set(poolKey, session);
    return session;
  })();

  h2PendingConnect.set(poolKey, connectPromise);
  try {
    const session = await connectPromise;
    return { session, fallbackSocket: fallbackSocketForCaller };
  } finally {
    h2PendingConnect.delete(poolKey);
  }
}

const H2_FORBIDDEN_HEADERS = new Set([
  'connection',
  'keep-alive',
  'proxy-connection',
  'transfer-encoding',
  'upgrade',
  'host',
]);

function executeH2Request(
  session: http2.ClientHttp2Session,
  urlObj: URL,
  method: string,
  reqHeaders: Record<string, string>,
  timeoutMs: number,
): Promise<{ status: number; headers: http.IncomingHttpHeaders; stream: Readable }> {
  return new Promise((resolve, reject) => {
    const h2Headers: http2.OutgoingHttpHeaders = {
      ':method': method,
      ':authority': urlObj.host,
      ':scheme': urlObj.protocol.replace(':', ''),
      ':path': `${urlObj.pathname}${urlObj.search}`,
    };

    for (const [k, v] of Object.entries(reqHeaders)) {
      const lower = k.toLowerCase();
      if (H2_FORBIDDEN_HEADERS.has(lower) || v === undefined) continue;
      h2Headers[lower] = v;
    }

    let req: http2.ClientHttp2Stream;
    try {
      req = session.request(h2Headers);
    } catch (err) {
      reject(err);
      return;
    }

    req.setTimeout(timeoutMs, () => {
      req.close(http2.constants.NGHTTP2_CANCEL);
      reject(new Error(`HTTP/2 请求超时 (${timeoutMs}ms)`));
    });

    let responded = false;
    req.once('error', (err) => {
      if (!responded) reject(err);
    });

    req.once('response', (rawHeaders) => {
      responded = true;
      const status = Number(rawHeaders[':status'] || 500);
      const outHeaders: http.IncomingHttpHeaders = {};
      for (const [k, v] of Object.entries(rawHeaders)) {
        if (k.startsWith(':')) continue;
        outHeaders[k] = v as any;
      }
      resolve({ status, headers: outHeaders, stream: req });
    });

    req.end();
  });
}

function executeH1Request(
  urlObj: URL,
  method: string,
  reqHeaders: Record<string, string>,
  agent: TunnelAgent | undefined,
  timeoutMs: number,
  preconnectedTlsSocket?: tls.TLSSocket,
): Promise<{ status: number; statusMessage: string; headers: http.IncomingHttpHeaders; stream: Readable }> {
  const isHttps = urlObj.protocol === 'https:';
  const lib = isHttps ? https : http;

  return new Promise((resolve, reject) => {
    const reqOpts: https.RequestOptions = {
      method,
      headers: reqHeaders,
      timeout: timeoutMs,
    };
    if (preconnectedTlsSocket) {
      reqOpts.agent = false;
      reqOpts.createConnection = () => preconnectedTlsSocket;
    } else if (agent) {
      reqOpts.agent = agent;
    }

    const req = lib.request(urlObj, reqOpts, (res) => {
      resolve({
        status: res.statusCode || 500,
        statusMessage: res.statusMessage || 'OK',
        headers: res.headers,
        stream: res,
      });
    });

    req.on('timeout', () => {
      req.destroy(new Error(`请求超时 (${timeoutMs}ms)`));
    });
    req.on('error', reject);
    req.end();
  });
}

export async function httpStream(
  rawUrl: string,
  options: RequestOptions = {},
  redirectCount = 0,
): Promise<StreamResponse> {
  const urlObj = new URL(rawUrl);
  const isHttps = urlObj.protocol === 'https:';
  const followRedirects = options.followRedirects ?? true;
  const timeoutMs = options.timeoutMs ?? 22_000;
  const method = options.method || 'GET';
  const effectiveProxy = resolveEffectiveProxy(options.proxyOverride);
  const agent = buildAgent(options.proxyOverride);

  const reqHeaders: Record<string, string> = {
    'User-Agent': Sites.APPLE_UA,
    'Accept-Encoding': 'gzip, deflate, br',
    ...(options.headers || {}),
  };

  if (!reqHeaders.Cookie) {
    const savedCookie = getCookieForUrl(urlObj);
    if (savedCookie) reqHeaders.Cookie = savedCookie;
  }

  try {
    let status = 500;
    let statusMessage = 'OK';
    let resHeaders: http.IncomingHttpHeaders = {};
    let rawResStream: Readable;

    if (isHttps) {
      const slot = options.connectionSlot ?? 0;
      const { session, fallbackSocket } = await acquireH2Session(
        urlObj,
        effectiveProxy,
        agent,
        timeoutMs,
        slot,
      );
      if (session) {
        try {
          const h2Res = await executeH2Request(session, urlObj, method, reqHeaders, timeoutMs);
          status = h2Res.status;
          resHeaders = h2Res.headers;
          rawResStream = h2Res.stream;
        } catch (err: any) {
          // 若复用连接刚好被服务端关闭，自动重连一次
          session.destroy();
          const retry = await acquireH2Session(urlObj, effectiveProxy, agent, timeoutMs, slot);
          if (retry.session) {
            const h2Res = await executeH2Request(
              retry.session,
              urlObj,
              method,
              reqHeaders,
              timeoutMs,
            );
            status = h2Res.status;
            resHeaders = h2Res.headers;
            rawResStream = h2Res.stream;
          } else {
            const h1Res = await executeH1Request(
              urlObj,
              method,
              reqHeaders,
              agent,
              timeoutMs,
              retry.fallbackSocket,
            );
            status = h1Res.status;
            statusMessage = h1Res.statusMessage;
            resHeaders = h1Res.headers;
            rawResStream = h1Res.stream;
          }
        }
      } else {
        const h1Res = await executeH1Request(
          urlObj,
          method,
          reqHeaders,
          agent,
          timeoutMs,
          fallbackSocket,
        );
        status = h1Res.status;
        statusMessage = h1Res.statusMessage;
        resHeaders = h1Res.headers;
        rawResStream = h1Res.stream;
      }
    } else {
      const h1Res = await executeH1Request(urlObj, method, reqHeaders, agent, timeoutMs);
      status = h1Res.status;
      statusMessage = h1Res.statusMessage;
      resHeaders = h1Res.headers;
      rawResStream = h1Res.stream;
    }

    saveResponseCookies(urlObj, resHeaders['set-cookie']);

    if (
      followRedirects &&
      status >= 300 &&
      status < 400 &&
      resHeaders.location &&
      redirectCount < 6
    ) {
      rawResStream.resume();
      const nextUrl = new URL(String(resHeaders.location), urlObj).toString();
      return httpStream(nextUrl, options, redirectCount + 1);
    }

    const outputStream = wrapDecompression(
      rawResStream,
      Array.isArray(resHeaders['content-encoding'])
        ? resHeaders['content-encoding'][0]
        : resHeaders['content-encoding'],
      method,
    );

    return {
      statusCode: status,
      statusMessage,
      headers: resHeaders,
      stream: outputStream,
      finalUrl: rawUrl,
    };
  } catch (err: any) {
    throw formatNetworkError(err, rawUrl, Boolean(effectiveProxy));
  }
}

export async function httpGetBuffer(
  url: string,
  options: RequestOptions = {},
): Promise<{ statusCode: number; headers: http.IncomingHttpHeaders; buffer: Buffer }> {
  const res = await httpStream(url, options);
  const chunks: Buffer[] = [];
  for await (const chunk of res.stream) {
    chunks.push(Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk));
  }
  return {
    statusCode: res.statusCode,
    headers: res.headers,
    buffer: Buffer.concat(chunks),
  };
}

export async function httpGetText(url: string, options: RequestOptions = {}): Promise<string> {
  const { statusCode, buffer } = await httpGetBuffer(url, options);
  const text = buffer.toString('utf-8');
  if (statusCode < 200 || statusCode >= 300) {
    throw new HttpError(statusCode, url, text);
  }
  return text;
}

export async function testProxyConnection(config: ProxyConfig): Promise<{
  success: boolean;
  latencyMs: number;
  message: string;
}> {
  if (config.enabled && (!config.host?.trim() || !(config.port >= 1 && config.port <= 65535))) {
    return { success: false, latencyMs: 0, message: '代理主机或端口无效' };
  }
  const start = Date.now();
  try {
    const res = await httpStream(Sites.GETAV + '/zh', {
      headers: browserNavigationHeaders(),
      timeoutMs: 10_000,
      proxyOverride: config,
    });
    res.stream.resume();
    const elapsed = Math.max(1, Date.now() - start);
    if (res.statusCode >= 200 && res.statusCode < 400) {
      return {
        success: true,
        latencyMs: elapsed,
        message: `连接成功 · GetAV HTTP ${res.statusCode} (${elapsed}ms)`,
      };
    }
    return {
      success: false,
      latencyMs: elapsed,
      message: `代理已连通但目标返回 HTTP ${res.statusCode}`,
    };
  } catch (err: any) {
    const elapsed = Math.max(1, Date.now() - start);
    return {
      success: false,
      latencyMs: elapsed,
      message: err?.message || '代理连接失败',
    };
  }
}
