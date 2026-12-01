import React, { useState } from 'react';
import { Lock, ShieldAlert } from 'lucide-react';
import { api } from '../lib/api';

interface PinLockOverlayProps {
  onUnlocked: () => void;
}

export const PinLockOverlay: React.FC<PinLockOverlayProps> = ({ onUnlocked }) => {
  const [pin, setPin] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!pin.trim() || submitting) return;
    setSubmitting(true);
    setError(null);
    try {
      await api.verifyPin(pin.trim());
      onUnlocked();
    } catch (err) {
      setError(err instanceof Error ? err.message : '访问密码错误');
      setPin('');
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-[#0B0D12]/95 p-4 backdrop-blur-xl">
      <div className="w-full max-w-sm rounded-3xl border border-[#242836] bg-[#141720] p-7 shadow-2xl">
        <div className="mx-auto mb-4 flex h-14 w-14 items-center justify-center rounded-2xl bg-[#FF4D6D]/15 text-[#FF4D6D] border border-[#FF4D6D]/30">
          <Lock className="h-7 w-7" />
        </div>
        <h1 className="text-center text-xl font-bold text-white">INSAV 隐私锁</h1>
        <p className="mt-1.5 text-center text-xs text-zinc-400">
          当前服务已开启 PIN 访问保护，请输入密码继续
        </p>

        <form onSubmit={handleSubmit} className="mt-6 space-y-4">
          <input
            type="password"
            inputMode="numeric"
            autoFocus
            value={pin}
            onChange={(e) => setPin(e.target.value)}
            placeholder="请输入 PIN 密码"
            className="w-full rounded-xl border border-[#2A3042] bg-[#0E1017] px-4 py-3 text-center text-lg tracking-[0.35em] text-white placeholder:tracking-normal placeholder:text-zinc-500 focus:border-[#FF4D6D] focus:outline-none"
          />

          {error && (
            <div className="flex items-center justify-center gap-1.5 rounded-lg bg-red-500/10 px-3 py-2 text-xs text-red-400">
              <ShieldAlert className="h-3.5 w-3.5 shrink-0" />
              <span>{error}</span>
            </div>
          )}

          <button
            type="submit"
            disabled={submitting || !pin.trim()}
            className="w-full rounded-xl bg-[#FF4D6D] py-3 text-sm font-semibold text-white transition hover:bg-[#ff375b] disabled:opacity-50"
          >
            {submitting ? '验证中...' : '解锁进入'}
          </button>
        </form>
      </div>
    </div>
  );
};
