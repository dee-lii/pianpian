import React, { useState } from 'react';
import { Clock, Crown, Film, Trash2 } from 'lucide-react';
import type { VideoCard as VideoCardType, WatchProgress } from '../lib/api';

const SITE_COLORS: Record<string, { label: string; bg: string; text: string }> = {
  supjav: { label: 'SupJav', bg: 'bg-[#FF4D6D]/20', text: 'text-[#FF6B85]' },
  getav: { label: 'GetAV', bg: 'bg-emerald-500/20', text: 'text-emerald-300' },
  javhd: { label: 'JavHD', bg: 'bg-sky-500/20', text: 'text-sky-300' },
  perverzija: { label: 'Perverzija', bg: 'bg-purple-500/20', text: 'text-purple-300' },
};

interface VideoCardProps {
  card: VideoCardType;
  progress?: WatchProgress | null;
  showSiteBadge?: boolean;
  onClick: (card: VideoCardType) => void;
  onDelete?: (card: VideoCardType) => void;
}

export const VideoCard: React.FC<VideoCardProps> = ({
  card,
  progress,
  showSiteBadge = false,
  onClick,
  onDelete,
}) => {
  const [imgLoaded, setImgLoaded] = useState(false);
  const [imgError, setImgError] = useState(false);

  const siteStyle = SITE_COLORS[card.site] || {
    label: card.site,
    bg: 'bg-white/10',
    text: 'text-zinc-200',
  };

  const progressRatio =
    progress && progress.duration > 10
      ? Math.min(1, Math.max(0, progress.position / progress.duration))
      : 0;

  return (
    <div
      role="button"
      tabIndex={0}
      onClick={() => onClick(card)}
      onKeyDown={(e) => {
        if (e.key === 'Enter' || e.key === ' ') {
          e.preventDefault();
          onClick(card);
        }
      }}
      className="group relative flex flex-col overflow-hidden rounded-2xl border border-[#242836] bg-[#141720] transition-all duration-200 hover:-translate-y-0.5 hover:border-[#FF4D6D]/45 hover:shadow-[0_12px_32px_rgba(0,0,0,0.45)] focus:outline-none focus:ring-2 focus:ring-[#FF4D6D]/60 cursor-pointer"
    >
      {/* 海报区 16:10 */}
      <div className="relative aspect-[16/10] w-full overflow-hidden bg-[#0E1017]">
        {!imgLoaded && !imgError && card.cover && (
          <div className="shimmer absolute inset-0" />
        )}

        {card.cover && !imgError ? (
          <img
            src={card.cover}
            alt={card.title}
            loading="lazy"
            decoding="async"
            onLoad={() => setImgLoaded(true)}
            onError={() => setImgError(true)}
            className={`h-full w-full object-cover transition-all duration-300 group-hover:scale-[1.04] ${
              imgLoaded ? 'opacity-100' : 'opacity-0'
            }`}
          />
        ) : (
          <div className="flex h-full w-full flex-col items-center justify-center gap-1.5 text-zinc-600">
            <Film className="h-7 w-7 opacity-60" />
            <span className="text-[11px]">暂无封面</span>
          </div>
        )}

        {/* 顶部渐变遮罩 */}
        <div className="pointer-events-none absolute inset-x-0 top-0 h-14 bg-gradient-to-b from-black/70 to-transparent" />
        {/* 底部渐变遮罩 */}
        <div className="pointer-events-none absolute inset-x-0 bottom-0 h-12 bg-gradient-to-t from-black/80 to-transparent" />

        {/* 左上角：站点标签 / VIP 标签 */}
        <div className="absolute left-2 top-2 flex items-center gap-1.5">
          {showSiteBadge && (
            <span
              className={`rounded-md px-1.5 py-0.5 text-[10px] font-semibold backdrop-blur-md ${siteStyle.bg} ${siteStyle.text} border border-white/10`}
            >
              {siteStyle.label}
            </span>
          )}
          {card.isPremium && (
            <span className="inline-flex items-center gap-0.5 rounded-md bg-amber-500/25 px-1.5 py-0.5 text-[10px] font-semibold text-amber-300 backdrop-blur-md border border-amber-400/30">
              <Crown className="h-2.5 w-2.5" />
              VIP
            </span>
          )}
        </div>

        {/* 右上角：删除按钮（用于片库） */}
        {onDelete && (
          <button
            type="button"
            title="移除"
            onClick={(e) => {
              e.stopPropagation();
              onDelete(card);
            }}
            className="absolute right-2 top-2 flex h-7 w-7 items-center justify-center rounded-full bg-black/65 text-zinc-300 opacity-0 backdrop-blur-md transition hover:bg-[#FF4D6D] hover:text-white group-hover:opacity-100 focus:opacity-100"
          >
            <Trash2 className="h-3.5 w-3.5" />
          </button>
        )}

        {/* 左下角：番号 */}
        {card.code && (
          <span className="absolute bottom-2 left-2 rounded-md bg-black/70 px-1.5 py-0.5 font-mono text-[10px] font-semibold tracking-wide text-[#FF6B85] backdrop-blur-md border border-white/10">
            {card.code}
          </span>
        )}

        {/* 右下角：时长 */}
        {card.duration && (
          <span className="absolute bottom-2 right-2 inline-flex items-center gap-1 rounded-md bg-black/75 px-1.5 py-0.5 text-[10px] font-medium text-zinc-200 backdrop-blur-md">
            <Clock className="h-2.5 w-2.5 text-zinc-400" />
            {card.duration}
          </span>
        )}

        {/* 底部播放进度条 */}
        {progressRatio > 0.01 && (
          <div className="absolute inset-x-0 bottom-0 h-1 bg-white/15">
            <div
              className="h-full bg-[#FF4D6D] transition-all"
              style={{ width: `${Math.round(progressRatio * 100)}%` }}
            />
          </div>
        )}
      </div>

      {/* 标题区 */}
      <div className="flex flex-1 flex-col justify-between p-3">
        <h3 className="line-clamp-2 text-[13px] font-medium leading-[1.45] text-[#F1F3F9] group-hover:text-white">
          {card.title}
        </h3>
      </div>
    </div>
  );
};

export const VideoCardSkeleton: React.FC = () => (
  <div className="overflow-hidden rounded-2xl border border-[#202432] bg-[#141720]">
    <div className="shimmer aspect-[16/10] w-full" />
    <div className="space-y-2 p-3">
      <div className="shimmer h-3.5 w-11/12 rounded" />
      <div className="shimmer h-3.5 w-2/3 rounded" />
    </div>
  </div>
);
