import React, { useEffect, useState } from 'react';
import {
  Activity,
  Building2,
  Calendar,
  Check,
  CheckCircle2,
  Clock,
  Copy,
  Download,
  ExternalLink,
  Heart,
  Loader2,
  Play,
  RefreshCw,
  Tag,
  User,
  X,
} from 'lucide-react';
import {
  api,
  EXTERNAL_PLAYERS,
  toAbsoluteProxyUrl,
  type DownloadTask,
  type PlayerPrefs,
  type PlayStream,
  type VideoCard,
  type VideoDetail,
  type VideoMetaSnapshot,
} from '../lib/api';

interface DetailModalProps {
  card: VideoCard;
  playerPrefs: PlayerPrefs;
  downloads: DownloadTask[];
  onClose: () => void;
  onPlay: (detail: VideoDetail, streams: PlayStream[], streamIndex: number) => void;
  onPlayOffline: (task: DownloadTask) => void;
  onStartDownload: (
    card: VideoCard,
    stream: PlayStream,
    meta?: VideoMetaSnapshot | null,
  ) => Promise<void>;
  onOpenDownloads: () => void;
  onSearchTag: (keyword: string) => void;
  onFavoriteChanged: (isFav: boolean, favorites: Array<{ card: VideoCard; timestamp: number }>) => void;
}

export const DetailModal: React.FC<DetailModalProps> = ({
  card,
  playerPrefs,
  downloads,
  onClose,
  onPlay,
  onPlayOffline,
  onStartDownload,
  onOpenDownloads,
  onSearchTag,
  onFavoriteChanged,
}) => {
  const [detail, setDetail] = useState<VideoDetail | null>(null);
  const [detailLoading, setDetailLoading] = useState(true);
  const [detailError, setDetailError] = useState<string | null>(null);

  const [streams, setStreams] = useState<PlayStream[]>([]);
  const [streamsLoading, setStreamsLoading] = useState(false);
  const [streamsError, setStreamsError] = useState<string | null>(null);

  const [probing, setProbing] = useState(false);
  const [probeMap, setProbeMap] = useState<Record<string, { reachable: boolean; latencyMs: number }>>({});

  const [isFavorite, setIsFavorite] = useState(false);
  const [copiedCode, setCopiedCode] = useState(false);
  const [copiedLink, setCopiedLink] = useState(false);
  const [showExternal, setShowExternal] = useState(false);
  const [startingDownload, setStartingDownload] = useState(false);

  const existingDownload = downloads.find(
    (t) => t.card.site === card.site && t.card.id === card.id,
  );
  const firstDownloadableStream = streams.find(
    (s) => s.type !== 'embed' && s.type !== 'webview',
  );

  const handleDownloadStream = async (stream?: PlayStream) => {
    const targetStream = stream || firstDownloadableStream;
    if (!targetStream || startingDownload) return;
    setStartingDownload(true);
    try {
      const rawCard = detail?.rawCard || detail?.card || card;
      const meta: VideoMetaSnapshot | null = detail
        ? {
            actresses: detail.actresses,
            tags: detail.tags,
            studio: detail.studio,
            releaseDate: detail.releaseDate,
            description: detail.description,
          }
        : null;
      await onStartDownload(rawCard, targetStream, meta);
    } finally {
      setStartingDownload(false);
    }
  };

  const loadDetailAndStreams = async () => {
    setDetailLoading(true);
    setDetailError(null);
    setStreams([]);
    setStreamsError(null);
    setProbeMap({});
    try {
      const d = await api.detail(card.site, card.url);
      setDetail(d);
      setIsFavorite(Boolean(d.isFavorite));
      setDetailLoading(false);

      setStreamsLoading(true);
      try {
        const res = await api.resolvePlay(card.site, d);
        setStreams(res.streams || []);
        if (!res.streams || res.streams.length === 0) {
          setStreamsError('未解析到可播放线路');
        }
      } catch (err) {
        setStreamsError(err instanceof Error ? err.message : '播放线路解析失败');
      } finally {
        setStreamsLoading(false);
      }
    } catch (err) {
      setDetailError(err instanceof Error ? err.message : '加载详情失败');
      setDetailLoading(false);
    }
  };

  useEffect(() => {
    loadDetailAndStreams();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [card.site, card.url]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onClose();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose]);

  const handleToggleFavorite = async () => {
    const targetCard = detail?.rawCard || detail?.card || card;
    try {
      const res = await api.toggleFavorite(targetCard);
      setIsFavorite(res.isFavorite);
      onFavoriteChanged(res.isFavorite, res.favorites);
    } catch {
      // ignore
    }
  };

  const handleCopyCode = async () => {
    const code = detail?.card.code || card.code;
    if (!code) return;
    await navigator.clipboard.writeText(code).catch(() => {});
    setCopiedCode(true);
    window.setTimeout(() => setCopiedCode(false), 1600);
  };

  const handleProbe = async () => {
    if (streams.length === 0 || probing) return;
    setProbing(true);
    try {
      const res = await api.probeStreams(streams);
      const map: Record<string, { reachable: boolean; latencyMs: number }> = {};
      for (const r of res.results) {
        map[r.url] = { reachable: r.reachable, latencyMs: r.latencyMs };
      }
      setProbeMap(map);
    } catch {
      // ignore
    } finally {
      setProbing(false);
    }
  };

  const handlePrimaryPlay = (idx = 0) => {
    if (!detail || streams.length === 0) return;
    if (playerPrefs.defaultPlayer && playerPrefs.defaultPlayer !== 'builtin') {
      launchExternal(playerPrefs.defaultPlayer, idx);
      return;
    }
    onPlay(detail, streams, idx);
  };

  const launchExternal = (playerId: string, idx = 0) => {
    const stream = streams[idx];
    if (!stream) return;
    const opt = EXTERNAL_PLAYERS.find((p) => p.id === playerId);
    if (!opt) return;
    const absUrl = toAbsoluteProxyUrl(stream.proxyUrl || stream.url);
    window.location.href = opt.buildUrl(absUrl, playerPrefs.customScheme);
    setShowExternal(false);
  };

  const handleCopyStreamLink = async () => {
    const stream = streams[0];
    if (!stream) return;
    const absUrl = toAbsoluteProxyUrl(stream.proxyUrl || stream.url);
    await navigator.clipboard.writeText(absUrl).catch(() => {});
    setCopiedLink(true);
    window.setTimeout(() => setCopiedLink(false), 1600);
  };

  const displayCard = detail?.card || card;

  return (
    <div
      className="fixed inset-0 z-40 flex items-end justify-center bg-black/75 p-0 backdrop-blur-sm sm:items-center sm:p-4"
      onClick={onClose}
    >
      <div
        onClick={(e) => e.stopPropagation()}
        className="relative flex max-h-[92vh] w-full max-w-3xl flex-col overflow-hidden rounded-t-3xl border border-[#242836] bg-[#141720] shadow-2xl sm:rounded-3xl"
      >
        {/* 顶部封面 Hero */}
        <div className="relative aspect-[16/8.5] w-full shrink-0 overflow-hidden bg-[#0E1017]">
          {displayCard.cover && (
            <img
              src={displayCard.cover}
              alt={displayCard.title}
              className="h-full w-full object-cover"
            />
          )}
          <div className="absolute inset-0 bg-gradient-to-t from-[#141720] via-[#141720]/35 to-black/50" />

          {/* 关闭与收藏按钮 */}
          <div className="absolute right-3 top-3 flex items-center gap-2">
            <button
              type="button"
              onClick={handleToggleFavorite}
              className={`flex h-9 w-9 items-center justify-center rounded-full backdrop-blur-md transition ${
                isFavorite
                  ? 'bg-[#FF4D6D] text-white'
                  : 'bg-black/55 text-zinc-200 hover:bg-black/80'
              }`}
              title={isFavorite ? '取消收藏' : '加入收藏'}
            >
              <Heart className={`h-4 w-4 ${isFavorite ? 'fill-current' : ''}`} />
            </button>
            <button
              type="button"
              onClick={onClose}
              className="flex h-9 w-9 items-center justify-center rounded-full bg-black/55 text-white backdrop-blur-md transition hover:bg-black/80"
              title="关闭"
            >
              <X className="h-5 w-5" />
            </button>
          </div>

          {/* 左下角：站点、番号、时长 */}
          <div className="absolute bottom-3 left-4 right-4 flex flex-wrap items-center gap-2">
            <span className="rounded-md bg-white/15 px-2 py-0.5 text-[11px] font-semibold uppercase tracking-wide text-white backdrop-blur-md">
              {displayCard.site}
            </span>
            {displayCard.code && (
              <button
                type="button"
                onClick={handleCopyCode}
                className="inline-flex items-center gap-1 rounded-md bg-[#FF4D6D]/25 px-2 py-0.5 font-mono text-[11px] font-semibold text-[#FF6B85] backdrop-blur-md border border-[#FF4D6D]/30 hover:bg-[#FF4D6D]/35"
              >
                {copiedCode ? <Check className="h-3 w-3" /> : <Copy className="h-3 w-3" />}
                {displayCard.code}
              </button>
            )}
            {displayCard.duration && (
              <span className="inline-flex items-center gap-1 rounded-md bg-black/60 px-2 py-0.5 text-[11px] text-zinc-200 backdrop-blur-md">
                <Clock className="h-3 w-3 text-zinc-400" />
                {displayCard.duration}
              </span>
            )}
          </div>
        </div>

        {/* 内容滚动区 */}
        <div className="flex-1 overflow-y-auto px-5 pb-6 pt-3">
          <h2 className="text-base font-semibold leading-snug text-white sm:text-lg">
            {displayCard.title}
          </h2>

          {/* 主操作区 */}
          <div className="mt-4 flex flex-wrap items-center gap-2.5">
            <button
              type="button"
              disabled={streamsLoading || streams.length === 0}
              onClick={() => handlePrimaryPlay(0)}
              className="inline-flex flex-1 items-center justify-center gap-2 rounded-2xl bg-[#FF4D6D] px-5 py-3 text-sm font-semibold text-white shadow-[0_8px_24px_rgba(255,77,109,0.35)] transition hover:bg-[#ff375b] disabled:opacity-50 sm:flex-none sm:min-w-[150px]"
            >
              {streamsLoading ? (
                <>
                  <Loader2 className="h-4 w-4 animate-spin" />
                  正在解析线路...
                </>
              ) : (
                <>
                  <Play className="h-4 w-4 fill-current" />
                  立即播放
                </>
              )}
            </button>

            {/* 缓存下载 / 离线状态按钮 */}
            {existingDownload?.status === 'completed' && existingDownload.streamUrl ? (
              <>
                <button
                  type="button"
                  onClick={() => {
                    onClose();
                    onPlayOffline(existingDownload);
                  }}
                  className="inline-flex items-center gap-1.5 rounded-2xl border border-emerald-500/40 bg-emerald-500/15 px-4 py-3 text-xs font-semibold text-emerald-300 transition hover:bg-emerald-500/25"
                >
                  <CheckCircle2 className="h-4 w-4" />
                  离线秒播
                </button>
                {existingDownload.downloadUrl && (
                  <a
                    href={existingDownload.downloadUrl}
                    download={existingDownload.exportName}
                    className="inline-flex items-center gap-1.5 rounded-2xl border border-[#2A3042] bg-[#1A1E2B] px-3.5 py-3 text-xs font-medium text-zinc-200 transition hover:border-emerald-500/40 hover:text-white"
                    title="保存 MP4 文件到本地"
                  >
                    <Download className="h-4 w-4" />
                    存到本地
                  </a>
                )}
              </>
            ) : existingDownload &&
              (existingDownload.status === 'queued' ||
                existingDownload.status === 'downloading' ||
                existingDownload.status === 'remuxing') ? (
              <button
                type="button"
                onClick={() => {
                  onClose();
                  onOpenDownloads();
                }}
                className="inline-flex items-center gap-1.5 rounded-2xl border border-[#FF4D6D]/40 bg-[#FF4D6D]/15 px-4 py-3 text-xs font-semibold text-[#FF859B] transition hover:bg-[#FF4D6D]/25"
              >
                <Loader2 className="h-4 w-4 animate-spin" />
                {existingDownload.status === 'remuxing'
                  ? '封装 MP4 中...'
                  : `下载中 ${existingDownload.progress}% · 查看`}
              </button>
            ) : existingDownload &&
              (existingDownload.status === 'paused' ||
                existingDownload.status === 'failed' ||
                existingDownload.status === 'canceled') ? (
              <button
                type="button"
                disabled={startingDownload || streamsLoading}
                onClick={() => handleDownloadStream()}
                className="inline-flex items-center gap-1.5 rounded-2xl border border-amber-500/40 bg-amber-500/15 px-4 py-3 text-xs font-semibold text-amber-200 transition hover:bg-amber-500/25 disabled:opacity-50"
                title="从上次保存的断点进度处继续下载"
              >
                {startingDownload ? (
                  <Loader2 className="h-4 w-4 animate-spin" />
                ) : (
                  <Download className="h-4 w-4 text-amber-300" />
                )}
                {existingDownload.progress > 0
                  ? `继续下载 (${existingDownload.progress}%)`
                  : '继续下载'}
              </button>
            ) : (
              <button
                type="button"
                disabled={streamsLoading || !firstDownloadableStream || startingDownload}
                onClick={() => handleDownloadStream()}
                className="inline-flex items-center gap-1.5 rounded-2xl border border-[#2A3042] bg-[#1A1E2B] px-4 py-3 text-xs font-medium text-zinc-200 transition hover:border-[#FF4D6D]/50 hover:text-white disabled:opacity-40"
                title={
                  firstDownloadableStream
                    ? '后台多线程下载并封装为 MP4'
                    : '当前暂无可下载直连线路'
                }
              >
                {startingDownload ? (
                  <Loader2 className="h-4 w-4 animate-spin text-[#FF4D6D]" />
                ) : (
                  <Download className="h-4 w-4 text-[#FF6B85]" />
                )}
                缓存下载
              </button>
            )}

            {/* 外部播放器下拉 */}
            <div className="relative">
              <button
                type="button"
                disabled={streams.length === 0}
                onClick={() => setShowExternal((v) => !v)}
                className="inline-flex items-center gap-1.5 rounded-2xl border border-[#2A3042] bg-[#1A1E2B] px-4 py-3 text-xs font-medium text-zinc-200 transition hover:border-[#3A4259] hover:text-white disabled:opacity-40"
              >
                <ExternalLink className="h-4 w-4" />
                外部播放器
              </button>

              {showExternal && (
                <div className="absolute left-0 top-13 z-30 w-56 rounded-2xl border border-[#2A3042] bg-[#181C28] p-1.5 shadow-2xl">
                  {EXTERNAL_PLAYERS.filter((p) => p.id !== 'builtin').map((p) => (
                    <button
                      key={p.id}
                      type="button"
                      onClick={() => launchExternal(p.id, 0)}
                      className="flex w-full items-center justify-between rounded-xl px-3 py-2 text-left text-xs text-zinc-200 transition hover:bg-white/10"
                    >
                      <span className="font-medium">{p.label}</span>
                      <span className="text-[10px] text-zinc-400">{p.platform}</span>
                    </button>
                  ))}
                  <div className="my-1 border-t border-white/10" />
                  <button
                    type="button"
                    onClick={handleCopyStreamLink}
                    className="flex w-full items-center gap-2 rounded-xl px-3 py-2 text-left text-xs text-zinc-200 transition hover:bg-white/10"
                  >
                    {copiedLink ? <Check className="h-3.5 w-3.5 text-emerald-400" /> : <Copy className="h-3.5 w-3.5" />}
                    <span>{copiedLink ? '已复制代理流链接' : '复制 M3U8 反代链接'}</span>
                  </button>
                </div>
              )}
            </div>

            <button
              type="button"
              onClick={loadDetailAndStreams}
              className="inline-flex h-11 w-11 items-center justify-center rounded-2xl border border-[#2A3042] bg-[#1A1E2B] text-zinc-300 transition hover:text-white"
              title="重新解析"
            >
              <RefreshCw className={`h-4 w-4 ${detailLoading || streamsLoading ? 'animate-spin' : ''}`} />
            </button>
          </div>

          {/* 详情加载错误 */}
          {detailError && (
            <div className="mt-4 rounded-xl border border-red-500/30 bg-red-500/10 px-4 py-3 text-xs text-red-300">
              {detailError}
            </div>
          )}

          {/* 线路列表 */}
          <div className="mt-5">
            <div className="mb-2 flex items-center justify-between">
              <span className="text-xs font-semibold text-zinc-300">
                可用线路 ({streams.length})
              </span>
              {streams.length > 0 && (
                <button
                  type="button"
                  disabled={probing}
                  onClick={handleProbe}
                  className="inline-flex items-center gap-1 rounded-lg bg-white/5 px-2.5 py-1 text-[11px] text-zinc-300 transition hover:bg-white/10 hover:text-white"
                >
                  <Activity className={`h-3 w-3 ${probing ? 'animate-pulse text-[#FF4D6D]' : ''}`} />
                  {probing ? '测速中...' : '一键测速'}
                </button>
              )}
            </div>

            {streamsError && (
              <div className="rounded-xl border border-amber-500/30 bg-amber-500/10 px-3.5 py-2.5 text-xs text-amber-200">
                {streamsError}
              </div>
            )}

            {streams.length > 0 && (
              <div className="grid grid-cols-2 gap-2 sm:grid-cols-3">
                {streams.map((s, idx) => {
                  const probe = probeMap[s.url];
                  const canDl = s.type !== 'embed' && s.type !== 'webview';
                  return (
                    <div
                      key={`${s.url}-${idx}`}
                      className="flex items-center justify-between rounded-xl border border-[#252A3A] bg-[#191D2A] px-3 py-2 transition hover:border-[#FF4D6D]/50 hover:bg-[#1F2435]"
                    >
                      <button
                        type="button"
                        onClick={() => detail && onPlay(detail, streams, idx)}
                        className="min-w-0 flex-1 text-left"
                      >
                        <div className="truncate text-xs font-medium text-white">{s.label}</div>
                        <div className="mt-0.5 text-[10px] uppercase text-zinc-400">{s.type}</div>
                      </button>
                      <div className="ml-2 flex shrink-0 items-center gap-1.5">
                        {probe && (
                          <span
                            className={`rounded-md px-1.5 py-0.5 font-mono text-[10px] ${
                              probe.reachable
                                ? 'bg-emerald-500/15 text-emerald-300'
                                : 'bg-red-500/15 text-red-400'
                            }`}
                          >
                            {probe.reachable ? `${probe.latencyMs}ms` : '不可达'}
                          </span>
                        )}
                        {canDl && !existingDownload && (
                          <button
                            type="button"
                            onClick={() => handleDownloadStream(s)}
                            className="flex h-7 w-7 items-center justify-center rounded-lg bg-white/5 text-zinc-300 transition hover:bg-[#FF4D6D] hover:text-white"
                            title={`下载此线路 (${s.label})`}
                          >
                            <Download className="h-3.5 w-3.5" />
                          </button>
                        )}
                      </div>
                    </div>
                  );
                })}
              </div>
            )}
          </div>

          {/* 演员 / 片商 / 发行日期 / 标签 */}
          {detail && (
            <div className="mt-5 space-y-3 border-t border-white/5 pt-4 text-xs">
              {(detail.studio || detail.releaseDate) && (
                <div className="flex flex-wrap gap-4 text-zinc-400">
                  {detail.studio && (
                    <span className="inline-flex items-center gap-1.5">
                      <Building2 className="h-3.5 w-3.5 text-zinc-500" />
                      {detail.studio}
                    </span>
                  )}
                  {detail.releaseDate && (
                    <span className="inline-flex items-center gap-1.5">
                      <Calendar className="h-3.5 w-3.5 text-zinc-500" />
                      {detail.releaseDate}
                    </span>
                  )}
                </div>
              )}

              {detail.actresses.length > 0 && (
                <div className="flex flex-wrap items-center gap-1.5">
                  <span className="inline-flex items-center gap-1 text-zinc-400 mr-1">
                    <User className="h-3.5 w-3.5" />
                    演员:
                  </span>
                  {detail.actresses.map((name) => (
                    <button
                      key={name}
                      type="button"
                      onClick={() => {
                        onClose();
                        onSearchTag(name);
                      }}
                      className="rounded-lg bg-[#FF4D6D]/15 px-2.5 py-1 text-[11px] font-medium text-[#FF859B] transition hover:bg-[#FF4D6D]/25"
                    >
                      {name}
                    </button>
                  ))}
                </div>
              )}

              {detail.tags.length > 0 && (
                <div className="flex flex-wrap items-center gap-1.5">
                  <span className="inline-flex items-center gap-1 text-zinc-400 mr-1">
                    <Tag className="h-3.5 w-3.5" />
                    标签:
                  </span>
                  {detail.tags.slice(0, 18).map((tag) => (
                    <button
                      key={tag}
                      type="button"
                      onClick={() => {
                        onClose();
                        onSearchTag(tag);
                      }}
                      className="rounded-lg border border-[#252A3A] bg-[#191D2A] px-2 py-0.5 text-[11px] text-zinc-300 transition hover:border-[#FF4D6D]/40 hover:text-white"
                    >
                      {tag}
                    </button>
                  ))}
                </div>
              )}

              {detail.description && (
                <p className="leading-relaxed text-zinc-400">{detail.description}</p>
              )}
            </div>
          )}
        </div>
      </div>
    </div>
  );
};
