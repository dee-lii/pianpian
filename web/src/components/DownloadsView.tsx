import React from 'react';
import {
  AlertCircle,
  CheckCircle2,
  Clock,
  Download,
  Film,
  HardDriveDownload,
  Loader2,
  Pause,
  Play,
  RotateCcw,
  Trash2,
} from 'lucide-react';
import type { DiskSpaceInfo, DownloadTask, VideoCard } from '../lib/api';

export function formatBytes(bytes?: number | null): string {
  if (!bytes || bytes <= 0) return '0 B';
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  let idx = 0;
  let val = bytes;
  while (val >= 1024 && idx < units.length - 1) {
    val /= 1024;
    idx++;
  }
  return `${val.toFixed(idx >= 2 ? 2 : idx === 1 ? 1 : 0)} ${units[idx]}`;
}

interface DownloadsViewProps {
  downloads: DownloadTask[];
  disk?: DiskSpaceInfo | null;
  onPlayOffline: (task: DownloadTask) => void;
  onOpenDetail: (card: VideoCard) => void;
  onPause: (id: string) => void;
  onResume: (id: string) => void;
  onDelete: (id: string) => void;
}

export const DownloadsView: React.FC<DownloadsViewProps> = ({
  downloads,
  disk,
  onPlayOffline,
  onOpenDetail,
  onPause,
  onResume,
  onDelete,
}) => {
  const activeCount = downloads.filter(
    (t) => t.status === 'queued' || t.status === 'downloading' || t.status === 'remuxing',
  ).length;
  const pausedOrInterruptedCount = downloads.filter(
    (t) => t.status === 'paused' || t.status === 'failed' || t.status === 'canceled',
  ).length;
  const completedTasks = downloads.filter((t) => t.status === 'completed');
  const totalDiskBytes = downloads.reduce(
    (acc, t) => acc + (t.fileSize || t.downloadedBytes || 0),
    0,
  );

  return (
    <div>
      {/* 顶部统计栏 */}
      <div className="mb-5 flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-[#222634] bg-[#131620] px-4 py-3">
        <div className="flex flex-wrap items-center gap-4 text-xs">
          <div className="flex items-center gap-2 font-semibold text-white">
            <HardDriveDownload className="h-4 w-4 text-[#FF4D6D]" />
            <span>离线下载中心</span>
          </div>
          <span className="text-zinc-400">
            进行中: <strong className="text-emerald-400">{activeCount}</strong>
          </span>
          {pausedOrInterruptedCount > 0 && (
            <span className="text-zinc-400">
              待续传: <strong className="text-amber-300">{pausedOrInterruptedCount}</strong>
            </span>
          )}
          <span className="text-zinc-400">
            已完成: <strong className="text-white">{completedTasks.length}</strong>
          </span>
          <span className="text-zinc-400">
            已缓存空间: <strong className="text-zinc-200">{formatBytes(totalDiskBytes)}</strong>
          </span>
          {disk && disk.totalBytes > 0 && (
            <span className="text-zinc-400">
              磁盘剩余:{' '}
              <strong
                className={
                  disk.freeBytes < 2 * 1024 * 1024 * 1024 ? 'text-amber-300' : 'text-emerald-300'
                }
              >
                {formatBytes(disk.freeBytes)}
              </strong>{' '}
              / {formatBytes(disk.totalBytes)}
            </span>
          )}
        </div>
        <span className="text-[11px] text-zinc-500">
          支持分片级断点续传：暂停、断网或重启后点击「继续下载」无需重头开始
        </span>
      </div>

      {downloads.length === 0 ? (
        <div className="flex flex-col items-center justify-center rounded-3xl border border-[#222634] bg-[#12151E] px-6 py-16 text-center">
          <Download className="h-10 w-10 text-zinc-600" />
          <p className="mt-3 text-sm font-medium text-zinc-300">暂无下载任务</p>
          <p className="mt-1 text-xs text-zinc-500">
            在影片详情页或播放界面点击「缓存下载」，支持随时暂停与断网断点续传
          </p>
        </div>
      ) : (
        <div className="space-y-3">
          {downloads.map((task) => {
            const isActive =
              task.status === 'queued' ||
              task.status === 'downloading' ||
              task.status === 'remuxing';
            const isCompleted = task.status === 'completed' && Boolean(task.streamUrl);
            const isPaused = task.status === 'paused' || task.status === 'canceled';
            const isFailed = task.status === 'failed';
            const hasPartial = task.progress > 0 || task.downloadedBytes > 0 || task.completedSegments > 0;

            return (
              <div
                key={task.id}
                className="flex flex-col gap-3.5 rounded-2xl border border-[#242836] bg-[#141720] p-3.5 transition hover:border-[#32384D] sm:flex-row sm:items-center"
              >
                {/* 缩略图 */}
                <button
                  type="button"
                  onClick={() => onOpenDetail(task.card)}
                  className="relative aspect-[16/10] w-full shrink-0 overflow-hidden rounded-xl bg-[#0E1017] sm:w-44"
                >
                  {task.card.cover ? (
                    <img
                      src={task.card.cover}
                      alt={task.card.title}
                      className="h-full w-full object-cover"
                    />
                  ) : (
                    <div className="flex h-full w-full items-center justify-center text-zinc-600">
                      <Film className="h-6 w-6" />
                    </div>
                  )}
                  <span className="absolute left-2 top-2 rounded bg-black/70 px-1.5 py-0.5 text-[10px] font-semibold uppercase text-zinc-200 backdrop-blur-md">
                    {task.card.site}
                  </span>
                  {task.card.code && (
                    <span className="absolute bottom-1.5 left-2 rounded bg-black/75 px-1.5 py-0.5 font-mono text-[10px] font-semibold text-[#FF6B85]">
                      {task.card.code}
                    </span>
                  )}
                </button>

                {/* 中间信息与进度 */}
                <div className="min-w-0 flex-1 space-y-2">
                  <div className="flex items-start justify-between gap-2">
                    <h3
                      onClick={() => onOpenDetail(task.card)}
                      className="line-clamp-2 cursor-pointer text-sm font-medium text-white hover:text-[#FF6B85]"
                    >
                      {task.card.title}
                    </h3>
                  </div>

                  {/* 状态行 */}
                  <div className="flex flex-wrap items-center gap-x-3 gap-y-1 text-xs">
                    <span className="rounded-md bg-white/5 px-2 py-0.5 text-[11px] text-zinc-300">
                      {task.stream.label}
                    </span>

                    {task.status === 'queued' && (
                      <span className="inline-flex items-center gap-1 text-amber-300">
                        <Clock className="h-3.5 w-3.5" />
                        排队等待中{hasPartial ? `（已缓存 ${task.progress}%）` : '...'}
                      </span>
                    )}

                    {task.status === 'downloading' && (
                      <>
                        <span className="inline-flex items-center gap-1 font-medium text-[#FF6B85]">
                          <Loader2 className="h-3.5 w-3.5 animate-spin" />
                          下载中 {task.progress}%
                        </span>
                        {task.totalSegments > 0 && (
                          <span className="font-mono text-[11px] text-zinc-400">
                            分片 {task.completedSegments}/{task.totalSegments}
                          </span>
                        )}
                        <span className="font-mono text-[11px] text-zinc-300">
                          {formatBytes(task.downloadedBytes)}
                        </span>
                        {task.speedBytesPerSec > 0 && (
                          <span className="font-mono text-[11px] text-emerald-400">
                            {formatBytes(task.speedBytesPerSec)}/s
                          </span>
                        )}
                      </>
                    )}

                    {task.status === 'remuxing' && (
                      <span className="inline-flex items-center gap-1 text-sky-300">
                        <Loader2 className="h-3.5 w-3.5 animate-spin" />
                        正在无损封装 MP4...
                      </span>
                    )}

                    {isPaused && (
                      <>
                        <span className="inline-flex items-center gap-1 font-medium text-amber-300">
                          <Pause className="h-3.5 w-3.5" />
                          已暂停 {hasPartial ? `· 已存 ${task.progress}%` : ''}
                        </span>
                        {task.totalSegments > 0 && (
                          <span className="font-mono text-[11px] text-zinc-400">
                            分片 {task.completedSegments}/{task.totalSegments}
                          </span>
                        )}
                        {task.downloadedBytes > 0 && (
                          <span className="font-mono text-[11px] text-zinc-300">
                            {formatBytes(task.downloadedBytes)}
                          </span>
                        )}
                      </>
                    )}

                    {isFailed && (
                      <>
                        <span className="inline-flex items-center gap-1 text-red-400">
                          <AlertCircle className="h-3.5 w-3.5 shrink-0" />
                          <span>{task.error || '下载中断'}</span>
                        </span>
                        {hasPartial && (
                          <span className="font-mono text-[11px] text-amber-300">
                            已缓存 {task.progress}% ({formatBytes(task.downloadedBytes)})
                          </span>
                        )}
                      </>
                    )}

                    {isCompleted && (
                      <>
                        <span className="inline-flex items-center gap-1 font-medium text-emerald-400">
                          <CheckCircle2 className="h-3.5 w-3.5" />
                          已完成 · {formatBytes(task.fileSize || task.downloadedBytes)}
                        </span>
                        <span className="rounded bg-emerald-500/10 px-1.5 py-0.5 font-mono text-[11px] text-emerald-300">
                          {task.exportName}
                        </span>
                        {task.hasNfo && (
                          <span className="rounded bg-sky-500/15 px-1.5 py-0.5 text-[10px] font-semibold text-sky-300">
                            NFO+海报
                          </span>
                        )}
                      </>
                    )}
                  </div>

                  {/* 进度条：活跃或存在已缓存断点进度时始终显示 */}
                  {(isActive || ((isPaused || isFailed) && hasPartial)) && (
                    <div className="h-1.5 w-full overflow-hidden rounded-full bg-white/10">
                      <div
                        className={`h-full rounded-full transition-all duration-300 ${
                          isActive
                            ? 'bg-gradient-to-r from-[#FF4D6D] to-[#FF859B]'
                            : 'bg-amber-400/80'
                        }`}
                        style={{ width: `${Math.max(2, task.progress)}%` }}
                      />
                    </div>
                  )}
                </div>

                {/* 右侧操作按钮 */}
                <div className="flex shrink-0 flex-wrap items-center gap-2 sm:justify-end">
                  {isCompleted && (
                    <>
                      <button
                        type="button"
                        onClick={() => onPlayOffline(task)}
                        className="inline-flex items-center gap-1.5 rounded-xl bg-[#FF4D6D] px-3.5 py-2 text-xs font-semibold text-white transition hover:bg-[#ff375b]"
                      >
                        <Play className="h-3.5 w-3.5 fill-current" />
                        离线播放
                      </button>
                      {task.downloadUrl && (
                        <a
                          href={task.downloadUrl}
                          download={task.exportName}
                          className="inline-flex items-center gap-1.5 rounded-xl border border-emerald-500/35 bg-emerald-500/15 px-3 py-2 text-xs font-medium text-emerald-300 transition hover:bg-emerald-500/25"
                          title="将 MP4 文件保存到手机或电脑本地"
                        >
                          <Download className="h-3.5 w-3.5" />
                          存到本地
                        </a>
                      )}
                    </>
                  )}

                  {isActive && (
                    <button
                      type="button"
                      onClick={() => onPause(task.id)}
                      className="inline-flex items-center gap-1.5 rounded-xl border border-amber-500/30 bg-amber-500/10 px-3 py-2 text-xs font-medium text-amber-300 hover:bg-amber-500/20"
                      title="暂停并保留当前下载进度"
                    >
                      <Pause className="h-3.5 w-3.5" />
                      暂停
                    </button>
                  )}

                  {(isPaused || isFailed) && (
                    <button
                      type="button"
                      onClick={() => onResume(task.id)}
                      className="inline-flex items-center gap-1.5 rounded-xl bg-[#FF4D6D] px-3.5 py-2 text-xs font-semibold text-white transition hover:bg-[#ff375b]"
                      title="从已保存的断点处继续下载"
                    >
                      {hasPartial ? (
                        <>
                          <Play className="h-3.5 w-3.5 fill-current" />
                          继续下载
                        </>
                      ) : (
                        <>
                          <RotateCcw className="h-3.5 w-3.5" />
                          重新下载
                        </>
                      )}
                    </button>
                  )}

                  <button
                    type="button"
                    onClick={() => onDelete(task.id)}
                    className="inline-flex h-8 w-8 items-center justify-center rounded-xl border border-[#2A3042] bg-[#1A1E2B] text-zinc-400 transition hover:border-red-500/40 hover:bg-red-500/15 hover:text-red-300"
                    title="彻底删除任务及缓存文件"
                  >
                    <Trash2 className="h-3.5 w-3.5" />
                  </button>
                </div>
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
};
