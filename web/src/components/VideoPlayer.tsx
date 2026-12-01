import React, { useCallback, useEffect, useRef, useState } from 'react';
import Hls from 'hls.js';
import {
  AlertCircle,
  Captions,
  CheckCircle2,
  Download,
  ExternalLink,
  FastForward,
  Loader2,
  Maximize,
  Minimize,
  Pause,
  PictureInPicture2,
  Play,
  RotateCcw,
  RotateCw,
  Sliders,
  Volume2,
  VolumeX,
  X,
  Zap,
} from 'lucide-react';
import {
  api,
  EXTERNAL_PLAYERS,
  toAbsoluteProxyUrl,
  type DownloadTask,
  type PlayerPrefs,
  type PlayStream,
  type SubtitleItem,
  type VideoCard,
  type WatchProgress,
} from '../lib/api';

const BOOST_SPEEDS = [1.5, 2.0, 2.5, 3.0];
const NORMAL_SPEEDS = [0.75, 1.0, 1.25, 1.5, 2.0];
const LONG_PRESS_MS = 260;

function formatTime(sec: number): string {
  if (!Number.isFinite(sec) || sec < 0) return '00:00';
  const s = Math.floor(sec);
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const r = s % 60;
  const pad = (n: number) => String(n).padStart(2, '0');
  return h > 0 ? `${h}:${pad(m)}:${pad(r)}` : `${pad(m)}:${pad(r)}`;
}

interface VideoPlayerProps {
  card: VideoCard;
  streams: PlayStream[];
  initialStreamIndex?: number;
  initialProgress?: WatchProgress | null;
  playerPrefs: PlayerPrefs;
  downloadTask?: DownloadTask | null;
  onStartDownload?: (stream: PlayStream) => Promise<void>;
  onClose: () => void;
  onProgressUpdated?: (site: string, id: string, position: number, duration: number) => void;
}

export const VideoPlayer: React.FC<VideoPlayerProps> = ({
  card,
  streams,
  initialStreamIndex = 0,
  initialProgress,
  playerPrefs,
  downloadTask,
  onStartDownload,
  onClose,
  onProgressUpdated,
}) => {
  const containerRef = useRef<HTMLDivElement>(null);
  const videoRef = useRef<HTMLVideoElement>(null);
  const hlsRef = useRef<Hls | null>(null);

  const [streamIndex, setStreamIndex] = useState(
    Math.min(initialStreamIndex, Math.max(0, streams.length - 1)),
  );
  const currentStream = streams[streamIndex];
  const isEmbed = currentStream?.type === 'embed' || currentStream?.type === 'webview';

  const [playing, setPlaying] = useState(false);
  const [buffering, setBuffering] = useState(true);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const [currentTime, setCurrentTime] = useState(0);
  const [duration, setDuration] = useState(0);
  const [volume, setVolume] = useState(1);
  const [muted, setMuted] = useState(false);
  const [normalSpeed, setNormalSpeed] = useState(1.0);
  const [isFullscreen, setIsFullscreen] = useState(false);
  const [showControls, setShowControls] = useState(true);
  const [activeMenu, setActiveMenu] = useState<'none' | 'stream' | 'speed' | 'subtitle' | 'external'>('none');

  // 长按倍速状态
  const [boostActive, setBoostActive] = useState(false);
  const [boostSpeed, setBoostSpeed] = useState(playerPrefs.longPressSpeed || 2.0);
  const boostSpeedRef = useRef(playerPrefs.longPressSpeed || 2.0);
  const boostActiveRef = useRef(false);
  const normalSpeedRef = useRef(1.0);

  // 快进/快退提示浮层
  const [seekToast, setSeekToast] = useState<string | null>(null);
  const seekToastTimer = useRef<number | null>(null);

  // 字幕状态
  const [subtitles, setSubtitles] = useState<SubtitleItem[]>([]);
  const [subLoading, setSubLoading] = useState(false);
  const [subLoadedOnce, setSubLoadedOnce] = useState(false);
  const [activeSubUrl, setActiveSubUrl] = useState<string | null>(null);

  // 手势与计时器 refs
  const controlsTimerRef = useRef<number | null>(null);
  const longPressTimerRef = useRef<number | null>(null);
  const pointerDownRef = useRef<{ x: number; y: number; time: number; active: boolean }>({
    x: 0,
    y: 0,
    time: 0,
    active: false,
  });
  const lastTapRef = useRef<{ time: number; x: number }>({ time: 0, x: 0 });
  const pendingSeekRef = useRef<number | null>(
    initialProgress && initialProgress.position > 5 && initialProgress.duration > 30
      ? initialProgress.position
      : null,
  );
  const keyRightDownTimeRef = useRef<number>(0);
  const keyRightTimerRef = useRef<number | null>(null);

  useEffect(() => {
    normalSpeedRef.current = normalSpeed;
    if (!boostActiveRef.current && videoRef.current) {
      videoRef.current.playbackRate = normalSpeed;
    }
  }, [normalSpeed]);

  const flashToast = useCallback((msg: string) => {
    setSeekToast(msg);
    if (seekToastTimer.current) window.clearTimeout(seekToastTimer.current);
    seekToastTimer.current = window.setTimeout(() => setSeekToast(null), 900);
  }, []);

  const scheduleHideControls = useCallback(() => {
    if (controlsTimerRef.current) window.clearTimeout(controlsTimerRef.current);
    controlsTimerRef.current = window.setTimeout(() => {
      if (videoRef.current && !videoRef.current.paused) {
        setShowControls(false);
        setActiveMenu('none');
      }
    }, 3200);
  }, []);

  const revealControls = useCallback(() => {
    setShowControls(true);
    scheduleHideControls();
  }, [scheduleHideControls]);

  // 启动/结束长按倍速
  const startBoost = useCallback(
    (speed?: number) => {
      const target = speed ?? (playerPrefs.longPressSpeed || 2.0);
      boostActiveRef.current = true;
      boostSpeedRef.current = target;
      setBoostActive(true);
      setBoostSpeed(target);
      if (videoRef.current) {
        videoRef.current.playbackRate = target;
        if (videoRef.current.paused) {
          videoRef.current.play().catch(() => {});
        }
      }
    },
    [playerPrefs.longPressSpeed],
  );

  const stopBoost = useCallback(() => {
    if (!boostActiveRef.current) return;
    boostActiveRef.current = false;
    setBoostActive(false);
    if (videoRef.current) {
      videoRef.current.playbackRate = normalSpeedRef.current;
    }
  }, []);

  // 加载流（hls.js / 原生 HLS / MP4）
  useEffect(() => {
    if (!currentStream || isEmbed) {
      setBuffering(false);
      return;
    }
    const video = videoRef.current;
    if (!video) return;

    setErrorMsg(null);
    setBuffering(true);

    if (hlsRef.current) {
      hlsRef.current.destroy();
      hlsRef.current = null;
    }

    const srcUrl = currentStream.proxyUrl || currentStream.url;
    const isHls = currentStream.type === 'hls' || srcUrl.includes('/proxy/hls') || srcUrl.includes('.m3u8');

    const applyPendingSeek = () => {
      if (pendingSeekRef.current != null && Number.isFinite(pendingSeekRef.current)) {
        const target = pendingSeekRef.current;
        pendingSeekRef.current = null;
        if (target > 2 && (!video.duration || target < video.duration - 5)) {
          video.currentTime = target;
          flashToast(`已续播至 ${formatTime(target)}`);
        }
      }
    };

    if (isHls && Hls.isSupported()) {
      const hls = new Hls({
        enableWorker: true,
        lowLatencyMode: false,
        backBufferLength: 60,
        maxBufferLength: 30,
        fragLoadingTimeOut: 20000,
        manifestLoadingTimeOut: 20000,
      });
      hlsRef.current = hls;
      hls.loadSource(srcUrl);
      hls.attachMedia(video);

      hls.on(Hls.Events.MANIFEST_PARSED, () => {
        applyPendingSeek();
        video.playbackRate = boostActiveRef.current ? boostSpeedRef.current : normalSpeedRef.current;
        video.play().catch(() => {});
      });

      hls.on(Hls.Events.ERROR, (_evt, data) => {
        if (data.fatal) {
          if (data.type === Hls.ErrorTypes.NETWORK_ERROR) {
            setErrorMsg('网络加载中断，请尝试切换线路或检查代理设置');
            hls.startLoad();
          } else if (data.type === Hls.ErrorTypes.MEDIA_ERROR) {
            hls.recoverMediaError();
          } else {
            setErrorMsg(`播放失败 (${data.details})，请切换其他线路`);
          }
          setBuffering(false);
        }
      });
    } else {
      // iOS Safari 原生 HLS 或直链 MP4
      video.src = srcUrl;
      const onLoadedMeta = () => {
        applyPendingSeek();
        video.playbackRate = boostActiveRef.current ? boostSpeedRef.current : normalSpeedRef.current;
        video.play().catch(() => {});
      };
      video.addEventListener('loadedmetadata', onLoadedMeta, { once: true });
    }

    return () => {
      if (hlsRef.current) {
        hlsRef.current.destroy();
        hlsRef.current = null;
      }
    };
  }, [currentStream, isEmbed, flashToast]);

  // 定期上报播放进度
  useEffect(() => {
    if (isEmbed) return;
    const report = () => {
      const video = videoRef.current;
      if (!video || !Number.isFinite(video.duration) || video.duration < 10) return;
      const pos = Math.floor(video.currentTime);
      const dur = Math.floor(video.duration);
      if (pos > 2) {
        api.saveProgress(card.site, card.id, pos, dur).catch(() => {});
        onProgressUpdated?.(card.site, card.id, pos, dur);
      }
    };
    const timer = window.setInterval(report, 5000);
    return () => {
      window.clearInterval(timer);
      report();
    };
  }, [card.site, card.id, isEmbed, onProgressUpdated]);

  // 监听全屏变化
  useEffect(() => {
    const onFs = () => setIsFullscreen(Boolean(document.fullscreenElement));
    document.addEventListener('fullscreenchange', onFs);
    return () => document.removeEventListener('fullscreenchange', onFs);
  }, []);

  const togglePlay = useCallback(() => {
    const video = videoRef.current;
    if (!video) return;
    if (video.paused) {
      video.play().catch(() => {});
    } else {
      video.pause();
    }
    revealControls();
  }, [revealControls]);

  const seekBy = useCallback(
    (delta: number) => {
      const video = videoRef.current;
      if (!video || !Number.isFinite(video.duration)) return;
      const next = Math.max(0, Math.min(video.duration, video.currentTime + delta));
      video.currentTime = next;
      setCurrentTime(next);
      flashToast(delta > 0 ? `快进 +${delta}s` : `后退 ${delta}s`);
    },
    [flashToast],
  );

  const toggleFullscreen = useCallback(() => {
    const el = containerRef.current;
    const video = videoRef.current as (HTMLVideoElement & { webkitEnterFullscreen?: () => void }) | null;
    if (document.fullscreenElement) {
      document.exitFullscreen().catch(() => {});
    } else if (el?.requestFullscreen) {
      el.requestFullscreen().catch(() => {
        video?.webkitEnterFullscreen?.();
      });
    } else if (video?.webkitEnterFullscreen) {
      video.webkitEnterFullscreen();
    }
  }, []);

  const togglePiP = useCallback(async () => {
    const video = videoRef.current;
    if (!video || !document.pictureInPictureEnabled) return;
    try {
      if (document.pictureInPictureElement) {
        await document.exitPictureInPicture();
      } else {
        await video.requestPictureInPicture();
      }
    } catch {
      // ignore
    }
  }, []);

  // 键盘快捷键（支持长按 ArrowRight 触发倍速）
  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.target instanceof HTMLInputElement || e.target instanceof HTMLTextAreaElement) return;
      if (e.key === 'Escape') {
        if (document.fullscreenElement) {
          document.exitFullscreen().catch(() => {});
        } else {
          onClose();
        }
        return;
      }
      if (isEmbed) return;

      if (e.key === ' ' || e.key.toLowerCase() === 'k') {
        e.preventDefault();
        togglePlay();
      } else if (e.key === 'ArrowLeft') {
        e.preventDefault();
        seekBy(-10);
      } else if (e.key === 'ArrowRight') {
        e.preventDefault();
        if (!e.repeat && keyRightDownTimeRef.current === 0) {
          keyRightDownTimeRef.current = Date.now();
          keyRightTimerRef.current = window.setTimeout(() => {
            startBoost();
          }, LONG_PRESS_MS);
        }
      } else if (e.key === 'ArrowUp') {
        e.preventDefault();
        const v = Math.min(1, volume + 0.1);
        setVolume(v);
        if (videoRef.current) videoRef.current.volume = v;
        flashToast(`音量 ${Math.round(v * 100)}%`);
      } else if (e.key === 'ArrowDown') {
        e.preventDefault();
        const v = Math.max(0, volume - 0.1);
        setVolume(v);
        if (videoRef.current) videoRef.current.volume = v;
        flashToast(`音量 ${Math.round(v * 100)}%`);
      } else if (e.key.toLowerCase() === 'f') {
        e.preventDefault();
        toggleFullscreen();
      } else if (e.key.toLowerCase() === 'm') {
        e.preventDefault();
        setMuted((prev) => {
          const next = !prev;
          if (videoRef.current) videoRef.current.muted = next;
          return next;
        });
      }
    };

    const onKeyUp = (e: KeyboardEvent) => {
      if (e.key === 'ArrowRight') {
        if (keyRightTimerRef.current) {
          window.clearTimeout(keyRightTimerRef.current);
          keyRightTimerRef.current = null;
        }
        const heldMs = keyRightDownTimeRef.current ? Date.now() - keyRightDownTimeRef.current : 0;
        keyRightDownTimeRef.current = 0;
        if (boostActiveRef.current) {
          stopBoost();
        } else if (heldMs > 0 && heldMs < LONG_PRESS_MS) {
          seekBy(10);
        }
      }
    };

    window.addEventListener('keydown', onKeyDown);
    window.addEventListener('keyup', onKeyUp);
    return () => {
      window.removeEventListener('keydown', onKeyDown);
      window.removeEventListener('keyup', onKeyUp);
    };
  }, [isEmbed, onClose, togglePlay, seekBy, startBoost, stopBoost, volume, flashToast, toggleFullscreen]);

  // 触屏 / 鼠标手势：长按倍速 + 左右滑调速 + 双击快进退/暂停
  const handlePointerDown = (e: React.PointerEvent<HTMLDivElement>) => {
    if (e.button !== 0 && e.pointerType === 'mouse') return;
    e.currentTarget.setPointerCapture(e.pointerId);
    pointerDownRef.current = { x: e.clientX, y: e.clientY, time: Date.now(), active: true };

    if (longPressTimerRef.current) window.clearTimeout(longPressTimerRef.current);
    longPressTimerRef.current = window.setTimeout(() => {
      if (pointerDownRef.current.active) {
        startBoost();
      }
    }, LONG_PRESS_MS);
  };

  const handlePointerMove = (e: React.PointerEvent<HTMLDivElement>) => {
    if (!pointerDownRef.current.active) return;
    const dx = e.clientX - pointerDownRef.current.x;
    const dy = e.clientY - pointerDownRef.current.y;

    if (!boostActiveRef.current) {
      // 尚未触发长按，如果移动幅度过大则取消长按判定
      if (Math.hypot(dx, dy) > 18 && longPressTimerRef.current) {
        window.clearTimeout(longPressTimerRef.current);
        longPressTimerRef.current = null;
      }
      return;
    }

    // 已进入长按倍速状态：左右滑动切换档位 [1.5, 2.0, 2.5, 3.0]
    const baseIdx = Math.max(0, BOOST_SPEEDS.indexOf(playerPrefs.longPressSpeed || 2.0));
    const step = Math.round(dx / 55);
    const nextIdx = Math.max(0, Math.min(BOOST_SPEEDS.length - 1, baseIdx + step));
    const nextSpeed = BOOST_SPEEDS[nextIdx];
    if (nextSpeed !== boostSpeedRef.current) {
      boostSpeedRef.current = nextSpeed;
      setBoostSpeed(nextSpeed);
      if (videoRef.current) {
        videoRef.current.playbackRate = nextSpeed;
      }
    }
  };

  const handlePointerUp = (e: React.PointerEvent<HTMLDivElement>) => {
    if (longPressTimerRef.current) {
      window.clearTimeout(longPressTimerRef.current);
      longPressTimerRef.current = null;
    }
    const wasActive = pointerDownRef.current.active;
    pointerDownRef.current.active = false;

    if (boostActiveRef.current) {
      stopBoost();
      return;
    }
    if (!wasActive) return;

    // 短按判定：双击 vs 单击
    const now = Date.now();
    const rect = e.currentTarget.getBoundingClientRect();
    const relX = (e.clientX - rect.left) / Math.max(1, rect.width);

    if (now - lastTapRef.current.time < 280) {
      lastTapRef.current = { time: 0, x: 0 };
      if (relX < 0.33) {
        seekBy(-10);
      } else if (relX > 0.67) {
        seekBy(10);
      } else {
        togglePlay();
      }
    } else {
      lastTapRef.current = { time: now, x: relX };
      setShowControls((prev) => {
        const next = !prev;
        if (next) scheduleHideControls();
        else setActiveMenu('none');
        return next;
      });
    }
  };

  const handleSwitchStream = (idx: number) => {
    if (idx === streamIndex) {
      setActiveMenu('none');
      return;
    }
    if (videoRef.current && videoRef.current.currentTime > 2) {
      pendingSeekRef.current = videoRef.current.currentTime;
    }
    setStreamIndex(idx);
    setActiveMenu('none');
  };

  const handleOpenSubtitles = async () => {
    const nextMenu = activeMenu === 'subtitle' ? 'none' : 'subtitle';
    setActiveMenu(nextMenu);
    if (nextMenu === 'subtitle' && !subLoadedOnce) {
      setSubLoading(true);
      try {
        const q = card.code || card.title.slice(0, 32);
        const res = await api.subtitles(q);
        setSubtitles(res.subtitles || []);
      } catch {
        setSubtitles([]);
      } finally {
        setSubLoading(false);
        setSubLoadedOnce(true);
      }
    }
  };

  const launchExternal = (playerId: string) => {
    if (!currentStream) return;
    const opt = EXTERNAL_PLAYERS.find((p) => p.id === playerId);
    if (!opt) return;
    const absUrl = toAbsoluteProxyUrl(currentStream.proxyUrl || currentStream.url);
    const schemeUrl = opt.buildUrl(absUrl, playerPrefs.customScheme);
    window.location.href = schemeUrl;
    setActiveMenu('none');
  };

  return (
    <div
      ref={containerRef}
      className="fixed inset-0 z-50 flex flex-col bg-black select-none"
      onMouseMove={revealControls}
    >
      {/* 顶部信息栏 */}
      <div
        className={`pointer-events-auto absolute inset-x-0 top-0 z-30 flex items-center justify-between gap-3 bg-gradient-to-b from-black/85 via-black/45 to-transparent px-4 py-3 transition-opacity duration-200 ${
          showControls || isEmbed ? 'opacity-100' : 'pointer-events-none opacity-0'
        }`}
      >
        <div className="flex min-w-0 items-center gap-3">
          <button
            type="button"
            onClick={onClose}
            className="flex h-9 w-9 shrink-0 items-center justify-center rounded-full bg-white/10 text-white backdrop-blur-md transition hover:bg-white/20"
            title="返回 (Esc)"
          >
            <X className="h-5 w-5" />
          </button>
          <div className="min-w-0">
            <div className="flex items-center gap-2">
              {card.code && (
                <span className="shrink-0 rounded bg-[#FF4D6D]/25 px-1.5 py-0.5 font-mono text-[11px] font-semibold text-[#FF6B85]">
                  {card.code}
                </span>
              )}
              <h2 className="truncate text-sm font-medium text-white">{card.title}</h2>
            </div>
            <p className="text-[11px] text-zinc-400">
              {currentStream?.label || '默认线路'} · 长按画面或按住 → 键可倍速快进（左右滑调速）
            </p>
          </div>
        </div>

        {/* 右上角：缓存下载 & 外部播放器菜单触发 */}
        <div className="flex shrink-0 items-center gap-2">
          {!isEmbed &&
            currentStream &&
            !currentStream.url.startsWith('/api/downloads/') &&
            onStartDownload && (
              <>
                {downloadTask?.status === 'completed' && downloadTask.downloadUrl ? (
                  <a
                    href={downloadTask.downloadUrl}
                    download={downloadTask.exportName}
                    className="inline-flex items-center gap-1.5 rounded-xl bg-emerald-500/20 px-3 py-1.5 text-xs font-medium text-emerald-300 backdrop-blur-md transition hover:bg-emerald-500/30"
                    title="已缓存，点击存到本地"
                  >
                    <CheckCircle2 className="h-3.5 w-3.5" />
                    <span className="hidden sm:inline">存到本地</span>
                  </a>
                ) : downloadTask &&
                  (downloadTask.status === 'queued' ||
                    downloadTask.status === 'downloading' ||
                    downloadTask.status === 'remuxing') ? (
                  <span className="inline-flex items-center gap-1.5 rounded-xl bg-[#FF4D6D]/25 px-3 py-1.5 text-xs font-medium text-[#FF859B] backdrop-blur-md">
                    <Loader2 className="h-3.5 w-3.5 animate-spin" />
                    <span>{downloadTask.progress}%</span>
                  </span>
                ) : (
                  <button
                    type="button"
                    onClick={() => {
                      onStartDownload(currentStream)
                        .then(() => flashToast('已加入后台缓存下载队列'))
                        .catch((err) => flashToast(err?.message || '创建下载任务失败'));
                    }}
                    className="inline-flex items-center gap-1.5 rounded-xl bg-white/10 px-3 py-1.5 text-xs font-medium text-zinc-100 backdrop-blur-md transition hover:bg-white/20"
                    title="后台缓存下载此视频"
                  >
                    <Download className="h-3.5 w-3.5" />
                    <span className="hidden sm:inline">缓存</span>
                  </button>
                )}
              </>
            )}

          <div className="relative">
            <button
              type="button"
              onClick={() => setActiveMenu(activeMenu === 'external' ? 'none' : 'external')}
              className="inline-flex items-center gap-1.5 rounded-xl bg-white/10 px-3 py-1.5 text-xs font-medium text-zinc-100 backdrop-blur-md transition hover:bg-white/20"
            >
              <ExternalLink className="h-3.5 w-3.5" />
              <span className="hidden sm:inline">外部播放器</span>
            </button>

            {activeMenu === 'external' && (
              <div className="absolute right-0 top-11 z-40 w-56 rounded-2xl border border-[#2A3042] bg-[#141720]/95 p-1.5 shadow-2xl backdrop-blur-xl">
                {EXTERNAL_PLAYERS.filter((p) => p.id !== 'builtin').map((p) => (
                  <button
                    key={p.id}
                    type="button"
                    onClick={() => launchExternal(p.id)}
                    className="flex w-full items-center justify-between rounded-xl px-3 py-2 text-left text-xs text-zinc-200 transition hover:bg-white/10"
                  >
                    <span className="font-medium">{p.label}</span>
                    <span className="text-[10px] text-zinc-400">{p.platform}</span>
                  </button>
                ))}
              </div>
            )}
          </div>
        </div>
      </div>

      {/* 主视频区 */}
      <div className="relative flex flex-1 items-center justify-center overflow-hidden bg-black">
        {isEmbed ? (
          <iframe
            src={currentStream.url}
            title={card.title}
            allowFullScreen
            allow="autoplay; fullscreen; picture-in-picture"
            className="h-full w-full border-0"
          />
        ) : (
          <>
            <video
              ref={videoRef}
              playsInline
              crossOrigin="anonymous"
              onPlay={() => {
                setPlaying(true);
                setBuffering(false);
                scheduleHideControls();
              }}
              onPause={() => {
                setPlaying(false);
                setShowControls(true);
              }}
              onWaiting={() => setBuffering(true)}
              onCanPlay={() => setBuffering(false)}
              onTimeUpdate={(e) => setCurrentTime(e.currentTarget.currentTime)}
              onDurationChange={(e) => {
                const d = e.currentTarget.duration;
                if (Number.isFinite(d)) setDuration(d);
              }}
              onError={() => {
                setBuffering(false);
                setErrorMsg('视频解码或网络出错，请尝试切换线路');
              }}
              className="h-full w-full max-h-screen object-contain"
            >
              {activeSubUrl && (
                <track
                  key={activeSubUrl}
                  kind="subtitles"
                  src={activeSubUrl}
                  srcLang="zh"
                  label="中文字幕"
                  default
                />
              )}
            </video>

            {/* 透明手势交互层：长按倍速 + 左右滑调速 + 双击快进退 */}
            <div
              onPointerDown={handlePointerDown}
              onPointerMove={handlePointerMove}
              onPointerUp={handlePointerUp}
              onPointerCancel={handlePointerUp}
              onContextMenu={(e) => e.preventDefault()}
              className="absolute inset-0 z-10 touch-none"
            />

            {/* 长按倍速顶部胶囊 */}
            {boostActive && (
              <div className="pointer-events-none absolute top-16 left-1/2 z-30 -translate-x-1/2">
                <div className="flex items-center gap-2 rounded-full border border-[#FF4D6D]/50 bg-black/80 px-4 py-2 text-xs font-semibold text-white shadow-[0_0_24px_rgba(255,77,109,0.45)] backdrop-blur-md">
                  <Zap className="h-4 w-4 animate-pulse text-[#FF4D6D]" />
                  <FastForward className="h-3.5 w-3.5 text-[#FF6B85]" />
                  <span>{boostSpeed.toFixed(1)}x 倍速快进中</span>
                  <span className="text-[11px] font-normal text-zinc-300">· 左右滑调速</span>
                </div>
                <div className="mt-1.5 flex items-center justify-center gap-1.5">
                  {BOOST_SPEEDS.map((s) => (
                    <span
                      key={s}
                      className={`rounded-full px-2 py-0.5 text-[10px] font-mono ${
                        s === boostSpeed
                          ? 'bg-[#FF4D6D] text-white font-bold'
                          : 'bg-black/65 text-zinc-400'
                      }`}
                    >
                      {s.toFixed(1)}x
                    </span>
                  ))}
                </div>
              </div>
            )}

            {/* 快进/音量提示 */}
            {seekToast && !boostActive && (
              <div className="pointer-events-none absolute top-20 left-1/2 z-30 -translate-x-1/2 rounded-full bg-black/75 px-4 py-1.5 text-xs font-medium text-white backdrop-blur-md">
                {seekToast}
              </div>
            )}

            {/* 缓冲圈 */}
            {buffering && !errorMsg && (
              <div className="pointer-events-none absolute inset-0 z-20 flex items-center justify-center">
                <div className="flex flex-col items-center gap-2 rounded-2xl bg-black/65 px-5 py-4 backdrop-blur-md">
                  <Loader2 className="h-8 w-8 animate-spin text-[#FF4D6D]" />
                  <span className="text-xs text-zinc-300">正在缓冲视频流...</span>
                </div>
              </div>
            )}

            {/* 错误态 */}
            {errorMsg && (
              <div className="absolute inset-0 z-20 flex items-center justify-center p-4">
                <div className="max-w-sm rounded-2xl border border-red-500/30 bg-[#141720]/95 p-5 text-center shadow-2xl">
                  <AlertCircle className="mx-auto h-8 w-8 text-red-400" />
                  <p className="mt-2 text-sm text-zinc-200">{errorMsg}</p>
                  {streams.length > 1 && (
                    <button
                      type="button"
                      onClick={() => handleSwitchStream((streamIndex + 1) % streams.length)}
                      className="mt-4 rounded-xl bg-[#FF4D6D] px-4 py-2 text-xs font-semibold text-white hover:bg-[#ff375b]"
                    >
                      切换到下一条线路
                    </button>
                  )}
                </div>
              </div>
            )}
          </>
        )}
      </div>

      {/* 底部控制栏（非 iframe 模式） */}
      {!isEmbed && (
        <div
          className={`pointer-events-auto absolute inset-x-0 bottom-0 z-30 bg-gradient-to-t from-black/90 via-black/60 to-transparent px-4 pb-4 pt-10 transition-opacity duration-200 ${
            showControls ? 'opacity-100' : 'pointer-events-none opacity-0'
          }`}
        >
          {/* 进度条 */}
          <div className="mb-3 flex items-center gap-3">
            <span className="w-12 text-right font-mono text-[11px] text-zinc-300">
              {formatTime(currentTime)}
            </span>
            <input
              type="range"
              min={0}
              max={Math.max(duration, 1)}
              step={0.5}
              value={Math.min(currentTime, Math.max(duration, 1))}
              onChange={(e) => {
                const v = Number(e.target.value);
                setCurrentTime(v);
                if (videoRef.current) videoRef.current.currentTime = v;
              }}
              className="h-1.5 flex-1 cursor-pointer appearance-none rounded-full bg-white/25 accent-[#FF4D6D]"
            />
            <span className="w-12 font-mono text-[11px] text-zinc-400">
              {formatTime(duration)}
            </span>
          </div>

          {/* 按钮行 */}
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex items-center gap-1.5 sm:gap-2.5">
              <button
                type="button"
                onClick={togglePlay}
                className="flex h-9 w-9 items-center justify-center rounded-full bg-[#FF4D6D] text-white transition hover:bg-[#ff375b]"
                title={playing ? '暂停 (Space)' : '播放 (Space)'}
              >
                {playing ? <Pause className="h-4 w-4" /> : <Play className="h-4 w-4 translate-x-0.5" />}
              </button>

              <button
                type="button"
                onClick={() => seekBy(-10)}
                className="flex h-8 w-8 items-center justify-center rounded-lg text-zinc-200 hover:bg-white/10"
                title="后退 10 秒"
              >
                <RotateCcw className="h-4 w-4" />
              </button>
              <button
                type="button"
                onClick={() => seekBy(10)}
                className="flex h-8 w-8 items-center justify-center rounded-lg text-zinc-200 hover:bg-white/10"
                title="快进 10 秒"
              >
                <RotateCw className="h-4 w-4" />
              </button>

              {/* 音量（桌面显示） */}
              <div className="hidden items-center gap-1.5 sm:flex">
                <button
                  type="button"
                  onClick={() => {
                    const next = !muted;
                    setMuted(next);
                    if (videoRef.current) videoRef.current.muted = next;
                  }}
                  className="flex h-8 w-8 items-center justify-center rounded-lg text-zinc-200 hover:bg-white/10"
                >
                  {muted || volume === 0 ? <VolumeX className="h-4 w-4" /> : <Volume2 className="h-4 w-4" />}
                </button>
                <input
                  type="range"
                  min={0}
                  max={1}
                  step={0.05}
                  value={muted ? 0 : volume}
                  onChange={(e) => {
                    const v = Number(e.target.value);
                    setVolume(v);
                    setMuted(v === 0);
                    if (videoRef.current) {
                      videoRef.current.volume = v;
                      videoRef.current.muted = v === 0;
                    }
                  }}
                  className="h-1 w-20 cursor-pointer accent-[#FF4D6D]"
                />
              </div>
            </div>

            {/* 右侧工具：线路 / 倍速 / 字幕 / 画中画 / 全屏 */}
            <div className="relative flex items-center gap-1.5">
              {/* 线路切换 */}
              {streams.length > 1 && (
                <div className="relative">
                  <button
                    type="button"
                    onClick={() => setActiveMenu(activeMenu === 'stream' ? 'none' : 'stream')}
                    className="inline-flex items-center gap-1 rounded-lg bg-white/10 px-2.5 py-1.5 text-xs font-medium text-white hover:bg-white/20"
                  >
                    <Sliders className="h-3.5 w-3.5" />
                    <span>{currentStream?.label || '线路'}</span>
                  </button>
                  {activeMenu === 'stream' && (
                    <div className="absolute bottom-11 right-0 z-40 w-52 max-h-60 overflow-y-auto rounded-2xl border border-[#2A3042] bg-[#141720]/95 p-1.5 shadow-2xl backdrop-blur-xl">
                      {streams.map((s, idx) => (
                        <button
                          key={`${s.url}-${idx}`}
                          type="button"
                          onClick={() => handleSwitchStream(idx)}
                          className={`flex w-full items-center justify-between rounded-xl px-3 py-2 text-left text-xs transition ${
                            idx === streamIndex
                              ? 'bg-[#FF4D6D]/20 text-[#FF6B85] font-semibold'
                              : 'text-zinc-200 hover:bg-white/10'
                          }`}
                        >
                          <span className="truncate">{s.label}</span>
                          <span className="ml-2 shrink-0 uppercase text-[10px] opacity-70">{s.type}</span>
                        </button>
                      ))}
                    </div>
                  )}
                </div>
              )}

              {/* 常驻倍速 */}
              <div className="relative">
                <button
                  type="button"
                  onClick={() => setActiveMenu(activeMenu === 'speed' ? 'none' : 'speed')}
                  className="rounded-lg bg-white/10 px-2.5 py-1.5 font-mono text-xs font-medium text-white hover:bg-white/20"
                >
                  {normalSpeed}x
                </button>
                {activeMenu === 'speed' && (
                  <div className="absolute bottom-11 right-0 z-40 w-28 rounded-2xl border border-[#2A3042] bg-[#141720]/95 p-1.5 shadow-2xl backdrop-blur-xl">
                    {NORMAL_SPEEDS.map((s) => (
                      <button
                        key={s}
                        type="button"
                        onClick={() => {
                          setNormalSpeed(s);
                          setActiveMenu('none');
                        }}
                        className={`block w-full rounded-xl px-3 py-1.5 text-center font-mono text-xs transition ${
                          s === normalSpeed
                            ? 'bg-[#FF4D6D]/20 text-[#FF6B85] font-semibold'
                            : 'text-zinc-200 hover:bg-white/10'
                        }`}
                      >
                        {s}x
                      </button>
                    ))}
                  </div>
                )}
              </div>

              {/* 字幕 */}
              <div className="relative">
                <button
                  type="button"
                  onClick={handleOpenSubtitles}
                  className={`flex h-8 w-8 items-center justify-center rounded-lg transition ${
                    activeSubUrl
                      ? 'bg-[#FF4D6D]/25 text-[#FF6B85]'
                      : 'text-zinc-200 hover:bg-white/10'
                  }`}
                  title="在线字幕"
                >
                  <Captions className="h-4 w-4" />
                </button>
                {activeMenu === 'subtitle' && (
                  <div className="absolute bottom-11 right-0 z-40 w-64 max-h-64 overflow-y-auto rounded-2xl border border-[#2A3042] bg-[#141720]/95 p-2 shadow-2xl backdrop-blur-xl">
                    <div className="mb-1.5 flex items-center justify-between px-2 text-[11px] text-zinc-400">
                      <span>迅雷在线字幕</span>
                      {activeSubUrl && (
                        <button
                          type="button"
                          onClick={() => {
                            setActiveSubUrl(null);
                            setActiveMenu('none');
                          }}
                          className="text-[#FF6B85] hover:underline"
                        >
                          关闭字幕
                        </button>
                      )}
                    </div>
                    {subLoading ? (
                      <div className="flex items-center justify-center py-6 text-xs text-zinc-400">
                        <Loader2 className="mr-2 h-4 w-4 animate-spin" />
                        搜索字幕中...
                      </div>
                    ) : subtitles.length === 0 ? (
                      <div className="py-5 text-center text-xs text-zinc-500">未找到匹配字幕</div>
                    ) : (
                      subtitles.map((sub) => (
                        <button
                          key={sub.id}
                          type="button"
                          onClick={() => {
                            setActiveSubUrl(sub.vttUrl);
                            setActiveMenu('none');
                          }}
                          className={`block w-full truncate rounded-xl px-2.5 py-2 text-left text-xs transition ${
                            activeSubUrl === sub.vttUrl
                              ? 'bg-[#FF4D6D]/20 text-[#FF6B85]'
                              : 'text-zinc-200 hover:bg-white/10'
                          }`}
                        >
                          {sub.name}
                        </button>
                      ))
                    )}
                  </div>
                )}
              </div>

              {/* 画中画 */}
              <button
                type="button"
                onClick={togglePiP}
                className="hidden h-8 w-8 items-center justify-center rounded-lg text-zinc-200 hover:bg-white/10 sm:flex"
                title="画中画"
              >
                <PictureInPicture2 className="h-4 w-4" />
              </button>

              {/* 全屏 */}
              <button
                type="button"
                onClick={toggleFullscreen}
                className="flex h-8 w-8 items-center justify-center rounded-lg text-zinc-200 hover:bg-white/10"
                title="全屏 (F)"
              >
                {isFullscreen ? <Minimize className="h-4 w-4" /> : <Maximize className="h-4 w-4" />}
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
};
