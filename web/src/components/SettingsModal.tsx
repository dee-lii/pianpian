import React, { useRef, useState } from 'react';
import {
  CheckCircle2,
  Compass,
  DatabaseBackup,
  Download,
  ExternalLink,
  Gauge,
  Globe,
  Loader2,
  Lock,
  RefreshCw,
  ShieldCheck,
  Upload,
  Wifi,
  X,
  XCircle,
} from 'lucide-react';
import {
  api,
  EXTERNAL_PLAYERS,
  type PlayerPrefs,
  type ProxyConfig,
  type RemoteConfig,
  type SavedVideo,
  type WatchProgress,
} from '../lib/api';

interface SettingsModalProps {
  proxy: ProxyConfig;
  playerPrefs: PlayerPrefs;
  wumaDomain: string | null;
  hasPin: boolean;
  remoteConfig: RemoteConfig | null;
  onClose: () => void;
  onProxySaved: (proxy: ProxyConfig) => void;
  onPlayerPrefsSaved: (prefs: PlayerPrefs) => void;
  onWumaUpdated: (domain: string) => void;
  onPinUpdated: (hasPin: boolean) => void;
  onRemoteConfigUpdated: (cfg: RemoteConfig) => void;
  onBackupImported?: (data: {
    favorites: SavedVideo[];
    history: SavedVideo[];
    progress: Record<string, WatchProgress>;
  }) => void;
}

export const SettingsModal: React.FC<SettingsModalProps> = ({
  proxy,
  playerPrefs,
  wumaDomain,
  hasPin,
  remoteConfig,
  onClose,
  onProxySaved,
  onPlayerPrefsSaved,
  onWumaUpdated,
  onPinUpdated,
  onRemoteConfigUpdated,
  onBackupImported,
}) => {
  // 代理配置状态
  const [proxyForm, setProxyForm] = useState<ProxyConfig>(proxy);
  const [proxySaving, setProxySaving] = useState(false);
  const [proxyTesting, setProxyTesting] = useState(false);
  const [proxyMsg, setProxyMsg] = useState<{ ok: boolean; text: string } | null>(null);

  // 播放器偏好状态
  const [prefsForm, setPrefsForm] = useState<PlayerPrefs>(playerPrefs);
  const [prefsSavedTip, setPrefsSavedTip] = useState(false);

  // 无码站发现
  const [wumaLoading, setWumaLoading] = useState(false);
  const [wumaError, setWumaError] = useState<string | null>(null);

  // PIN 密码
  const [pinInput, setPinInput] = useState('');
  const [pinSaving, setPinSaving] = useState(false);
  const [pinTip, setPinTip] = useState<string | null>(null);

  // 远程配置刷新 & 数据备份导入导出
  const [cfgRefreshing, setCfgRefreshing] = useState(false);
  const [backupTip, setBackupTip] = useState<{ ok: boolean; text: string } | null>(null);
  const fileInputRef = useRef<HTMLInputElement>(null);

  const handleExportBackup = async () => {
    setBackupTip(null);
    try {
      const data = await api.exportBackup();
      const blob = new Blob([JSON.stringify(data, null, 2)], { type: 'application/json' });
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      const day = new Date().toISOString().slice(0, 10).replace(/-/g, '');
      a.href = url;
      a.download = `insav-backup-${day}.json`;
      a.click();
      URL.revokeObjectURL(url);
      setBackupTip({ ok: true, text: '备份文件已导出下载' });
    } catch (err) {
      setBackupTip({ ok: false, text: err instanceof Error ? err.message : '导出备份失败' });
    }
  };

  const handleImportBackupFile = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    e.target.value = '';
    if (!file) return;
    setBackupTip(null);
    try {
      const text = await file.text();
      const parsed = JSON.parse(text);
      const res = await api.importBackup(parsed);
      onBackupImported?.({
        favorites: res.favorites,
        history: res.history,
        progress: res.progress,
      });
      setBackupTip({
        ok: true,
        text: `恢复成功 · 当前共 ${res.favoritesCount} 条收藏、${res.historyCount} 条历史`,
      });
    } catch (err) {
      setBackupTip({ ok: false, text: err instanceof Error ? err.message : '导入文件解析失败' });
    }
  };

  // 智能粘贴解析 http://host:port 或 socks5://host:port 或 host:port
  const handleHostChange = (val: string) => {
    const trimmed = val.trim();
    const urlMatch = /^(https?|socks5?):\/\/(?:([^:@]+):([^@]+)@)?([^:/]+):(\d+)/i.exec(trimmed);
    if (urlMatch) {
      const proto = urlMatch[1].toLowerCase().startsWith('socks') ? 'SOCKS' : 'HTTP';
      setProxyForm((p) => ({
        ...p,
        type: proto,
        host: urlMatch[4],
        port: Number(urlMatch[5]),
        username: urlMatch[2] || p.username,
        password: urlMatch[3] || p.password,
      }));
      return;
    }
    const hostPort = /^([a-zA-Z0-9.-]+):(\d{2,5})$/.exec(trimmed);
    if (hostPort) {
      setProxyForm((p) => ({
        ...p,
        host: hostPort[1],
        port: Number(hostPort[2]),
      }));
      return;
    }
    setProxyForm((p) => ({ ...p, host: val }));
  };

  const handleTestProxy = async () => {
    setProxyTesting(true);
    setProxyMsg(null);
    try {
      const res = await api.testProxy({ ...proxyForm, enabled: true });
      if (res.success && !proxyForm.enabled) {
        setProxyForm((p) => ({ ...p, enabled: true }));
      }
      setProxyMsg({
        ok: res.success,
        text: res.message,
      });
    } catch (err) {
      setProxyMsg({ ok: false, text: err instanceof Error ? err.message : '测试失败' });
    } finally {
      setProxyTesting(false);
    }
  };

  const handleSaveProxy = async (forceEnabled?: boolean) => {
    setProxySaving(true);
    setProxyMsg(null);
    const nextProxy: ProxyConfig = {
      ...proxyForm,
      enabled: forceEnabled !== undefined ? forceEnabled : proxyForm.enabled,
    };
    setProxyForm(nextProxy);
    try {
      const res = await api.saveProxy(nextProxy);
      onProxySaved(res.proxy);
      setProxyMsg({
        ok: true,
        text: res.proxy.enabled
          ? `已启用代理 (${res.proxy.type} ${res.proxy.host}:${res.proxy.port})`
          : '已切换为直连模式',
      });
    } catch (err) {
      setProxyMsg({ ok: false, text: err instanceof Error ? err.message : '保存失败' });
    } finally {
      setProxySaving(false);
    }
  };

  const handleSavePrefs = async (next: PlayerPrefs) => {
    setPrefsForm(next);
    try {
      const res = await api.savePlayerPrefs(next);
      onPlayerPrefsSaved(res.playerPrefs);
      setPrefsSavedTip(true);
      window.setTimeout(() => setPrefsSavedTip(false), 1500);
    } catch {
      // ignore
    }
  };

  const handleDiscoverWuma = async () => {
    setWumaLoading(true);
    setWumaError(null);
    try {
      const res = await api.discoverWuma();
      onWumaUpdated(res.domain);
    } catch (err) {
      setWumaError(err instanceof Error ? err.message : '发现失败');
    } finally {
      setWumaLoading(false);
    }
  };

  const handleSavePin = async (clear = false) => {
    setPinSaving(true);
    setPinTip(null);
    try {
      const res = await api.savePin(clear ? '' : pinInput.trim());
      onPinUpdated(res.hasPin);
      setPinInput('');
      setPinTip(res.hasPin ? 'PIN 隐私锁已启用' : '已关闭 PIN 隐私锁');
    } catch (err) {
      setPinTip(err instanceof Error ? err.message : '操作失败');
    } finally {
      setPinSaving(false);
    }
  };

  const handleRefreshRemote = async () => {
    setCfgRefreshing(true);
    try {
      const res = await api.refreshConfig();
      onRemoteConfigUpdated(res.remoteConfig);
    } finally {
      setCfgRefreshing(false);
    }
  };

  return (
    <div
      className="fixed inset-0 z-40 flex items-end justify-center bg-black/75 p-0 backdrop-blur-sm sm:items-center sm:p-4"
      onClick={onClose}
    >
      <div
        onClick={(e) => e.stopPropagation()}
        className="flex max-h-[90vh] w-full max-w-2xl flex-col overflow-hidden rounded-t-3xl border border-[#242836] bg-[#141720] shadow-2xl sm:rounded-3xl"
      >
        {/* 标题栏 */}
        <div className="flex items-center justify-between border-b border-white/10 px-5 py-4">
          <h2 className="text-base font-bold text-white">系统设置</h2>
          <button
            type="button"
            onClick={onClose}
            className="flex h-8 w-8 items-center justify-center rounded-full bg-white/5 text-zinc-300 hover:bg-white/10 hover:text-white"
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        {/* 内容区 */}
        <div className="flex-1 space-y-5 overflow-y-auto p-5 text-sm">
          {/* 1. 出站代理设置 */}
          <section className="rounded-2xl border border-[#242836] bg-[#10131B] p-4">
            <div className="flex items-center justify-between">
              <div className="flex items-center gap-2">
                <Globe className="h-4 w-4 text-[#FF4D6D]" />
                <h3 className="font-semibold text-white">服务端出站代理</h3>
              </div>
              <label className="inline-flex cursor-pointer items-center gap-2 text-xs text-zinc-300">
                <span>{proxyForm.enabled ? '已启用' : '直连'}</span>
                <input
                  type="checkbox"
                  checked={proxyForm.enabled}
                  onChange={(e) => setProxyForm((p) => ({ ...p, enabled: e.target.checked }))}
                  className="h-4 w-4 accent-[#FF4D6D]"
                />
              </label>
            </div>
            <p className="mt-1 text-xs text-zinc-400">
              抓取与媒体反代均走此代理（如本地 Clash 127.0.0.1:7890），支持直接粘贴完整代理地址。
            </p>

            <div className="mt-3.5 grid grid-cols-1 gap-3 sm:grid-cols-12">
              <div className="flex gap-1.5 sm:col-span-3">
                {(['HTTP', 'SOCKS'] as const).map((t) => (
                  <button
                    key={t}
                    type="button"
                    onClick={() => setProxyForm((p) => ({ ...p, type: t }))}
                    className={`flex-1 rounded-xl py-2 text-xs font-semibold transition ${
                      proxyForm.type === t
                        ? 'bg-[#FF4D6D] text-white'
                        : 'border border-[#262B3B] bg-[#171B26] text-zinc-300'
                    }`}
                  >
                    {t === 'SOCKS' ? 'SOCKS5' : 'HTTP'}
                  </button>
                ))}
              </div>
              <input
                type="text"
                value={proxyForm.host}
                onChange={(e) => handleHostChange(e.target.value)}
                placeholder="主机地址，如 127.0.0.1"
                className="rounded-xl border border-[#262B3B] bg-[#171B26] px-3 py-2 text-xs text-white placeholder:text-zinc-500 focus:border-[#FF4D6D] focus:outline-none sm:col-span-6"
              />
              <input
                type="number"
                value={proxyForm.port || ''}
                onChange={(e) => setProxyForm((p) => ({ ...p, port: Number(e.target.value) || 0 }))}
                placeholder="端口"
                className="rounded-xl border border-[#262B3B] bg-[#171B26] px-3 py-2 text-xs text-white placeholder:text-zinc-500 focus:border-[#FF4D6D] focus:outline-none sm:col-span-3"
              />
            </div>

            <div className="mt-2.5 grid grid-cols-2 gap-3">
              <input
                type="text"
                value={proxyForm.username || ''}
                onChange={(e) => setProxyForm((p) => ({ ...p, username: e.target.value }))}
                placeholder="用户名（可选）"
                className="rounded-xl border border-[#262B3B] bg-[#171B26] px-3 py-2 text-xs text-white placeholder:text-zinc-500 focus:border-[#FF4D6D] focus:outline-none"
              />
              <input
                type="password"
                value={proxyForm.password || ''}
                onChange={(e) => setProxyForm((p) => ({ ...p, password: e.target.value }))}
                placeholder="密码（可选）"
                className="rounded-xl border border-[#262B3B] bg-[#171B26] px-3 py-2 text-xs text-white placeholder:text-zinc-500 focus:border-[#FF4D6D] focus:outline-none"
              />
            </div>

            {proxyMsg && (
              <div
                className={`mt-3 flex items-center gap-1.5 rounded-xl px-3 py-2 text-xs ${
                  proxyMsg.ok
                    ? 'bg-emerald-500/10 text-emerald-300'
                    : 'bg-red-500/10 text-red-400'
                }`}
              >
                {proxyMsg.ok ? <CheckCircle2 className="h-3.5 w-3.5" /> : <XCircle className="h-3.5 w-3.5" />}
                <span>{proxyMsg.text}</span>
              </div>
            )}

            <div className="mt-3.5 flex flex-wrap gap-2">
              <button
                type="button"
                disabled={proxyTesting || !proxyForm.host || !proxyForm.port}
                onClick={handleTestProxy}
                className="inline-flex items-center gap-1.5 rounded-xl border border-[#2A3042] bg-[#181C28] px-3.5 py-2 text-xs font-medium text-zinc-200 hover:bg-[#202636] disabled:opacity-50"
              >
                {proxyTesting ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Wifi className="h-3.5 w-3.5" />}
                测试连接
              </button>
              <button
                type="button"
                disabled={proxySaving || !proxyForm.host || !proxyForm.port}
                onClick={() => handleSaveProxy(true)}
                className="inline-flex items-center gap-1.5 rounded-xl bg-[#FF4D6D] px-4 py-2 text-xs font-semibold text-white hover:bg-[#ff375b] disabled:opacity-50"
              >
                {proxySaving ? '保存中...' : '启用并保存代理'}
              </button>
              {proxy.enabled && (
                <button
                  type="button"
                  disabled={proxySaving}
                  onClick={() => handleSaveProxy(false)}
                  className="inline-flex items-center gap-1.5 rounded-xl border border-[#2A3042] bg-[#181C28] px-3.5 py-2 text-xs font-medium text-zinc-300 hover:text-white disabled:opacity-50"
                >
                  关闭代理（切回直连）
                </button>
              )}
            </div>
          </section>

          {/* 2. 播放器与长按倍速偏好 */}
          <section className="rounded-2xl border border-[#242836] bg-[#10131B] p-4">
            <div className="flex items-center justify-between">
              <div className="flex items-center gap-2">
                <Gauge className="h-4 w-4 text-[#FF4D6D]" />
                <h3 className="font-semibold text-white">播放器与长按倍速</h3>
              </div>
              {prefsSavedTip && <span className="text-xs text-emerald-400">已自动保存</span>}
            </div>

            <div className="mt-3 space-y-3">
              <div>
                <div className="mb-1.5 text-xs text-zinc-400">长按默认倍速（播放时按住画面可左右滑实时调速）</div>
                <div className="grid grid-cols-4 gap-2">
                  {[1.5, 2.0, 2.5, 3.0].map((spd) => (
                    <button
                      key={spd}
                      type="button"
                      onClick={() => handleSavePrefs({ ...prefsForm, longPressSpeed: spd })}
                      className={`rounded-xl py-2 font-mono text-xs font-semibold transition ${
                        prefsForm.longPressSpeed === spd
                          ? 'bg-[#FF4D6D] text-white'
                          : 'border border-[#262B3B] bg-[#171B26] text-zinc-300 hover:text-white'
                      }`}
                    >
                      {spd.toFixed(1)}x
                    </button>
                  ))}
                </div>
              </div>

              <div>
                <div className="mb-1.5 text-xs text-zinc-400">点击“立即播放”的默认方式</div>
                <select
                  value={prefsForm.defaultPlayer}
                  onChange={(e) => handleSavePrefs({ ...prefsForm, defaultPlayer: e.target.value })}
                  className="w-full rounded-xl border border-[#262B3B] bg-[#171B26] px-3 py-2 text-xs text-white focus:border-[#FF4D6D] focus:outline-none"
                >
                  {EXTERNAL_PLAYERS.map((p) => (
                    <option key={p.id} value={p.id}>
                      {p.label}（{p.platform}）
                    </option>
                  ))}
                </select>
              </div>

              {prefsForm.defaultPlayer === 'custom' && (
                <div>
                  <div className="mb-1 text-xs text-zinc-400">自定义 URL Scheme（使用 {'{url}'} 作为占位符）</div>
                  <input
                    type="text"
                    value={prefsForm.customScheme}
                    onChange={(e) => setPrefsForm((p) => ({ ...p, customScheme: e.target.value }))}
                    onBlur={() => handleSavePrefs(prefsForm)}
                    className="w-full rounded-xl border border-[#262B3B] bg-[#171B26] px-3 py-2 font-mono text-xs text-white focus:border-[#FF4D6D] focus:outline-none"
                  />
                </div>
              )}
            </div>
          </section>

          {/* 2.5 离线下载设置 */}
          <section className="rounded-2xl border border-[#242836] bg-[#10131B] p-4">
            <div className="flex items-center justify-between">
              <div className="flex items-center gap-2">
                <Download className="h-4 w-4 text-[#FF4D6D]" />
                <h3 className="font-semibold text-white">多线程下载设置</h3>
              </div>
              {prefsSavedTip && <span className="text-xs text-emerald-400">已自动保存</span>}
            </div>
            <p className="mt-1 text-xs text-zinc-400">
              下载完成后自动按番号命名保存（如 <span className="font-mono text-zinc-300">STAR-842.mp4</span>），避免文件名乱码。
            </p>

            <div className="mt-3.5 space-y-3.5">
              <div>
                <div className="mb-1.5 text-xs text-zinc-400">
                  单任务并发下载线程数（每线程独立建立连接通道突破限速）
                </div>
                <div className="grid grid-cols-4 gap-2">
                  {[4, 8, 16, 32].map((num) => (
                    <button
                      key={num}
                      type="button"
                      onClick={() => handleSavePrefs({ ...prefsForm, downloadConcurrency: num })}
                      className={`rounded-xl py-2 font-mono text-xs font-semibold transition ${
                        (prefsForm.downloadConcurrency || 8) === num
                          ? 'bg-[#FF4D6D] text-white'
                          : 'border border-[#262B3B] bg-[#171B26] text-zinc-300 hover:text-white'
                      }`}
                    >
                      {num} 线程
                    </button>
                  ))}
                </div>
              </div>

              <div>
                <div className="mb-1.5 text-xs text-zinc-400">同时下载任务数（超出任务自动排队等待）</div>
                <div className="grid grid-cols-4 gap-2">
                  {[1, 2, 3, 5].map((cnt) => (
                    <button
                      key={cnt}
                      type="button"
                      onClick={() => handleSavePrefs({ ...prefsForm, maxConcurrentTasks: cnt })}
                      className={`rounded-xl py-2 font-mono text-xs font-semibold transition ${
                        (prefsForm.maxConcurrentTasks || 2) === cnt
                          ? 'bg-[#FF4D6D] text-white'
                          : 'border border-[#262B3B] bg-[#171B26] text-zinc-300 hover:text-white'
                      }`}
                    >
                      {cnt} 个任务
                    </button>
                  ))}
                </div>
              </div>

              <label className="flex cursor-pointer items-center justify-between rounded-xl border border-[#222738] bg-[#151824] px-3 py-2.5">
                <div>
                  <div className="text-xs font-medium text-white">
                    自动生成 Jellyfin / Emby / Infuse 媒体库元数据
                  </div>
                  <div className="mt-0.5 text-[11px] text-zinc-400">
                    下载完成后同目录生成同名 <span className="font-mono">.nfo</span>（演员/片商/简介）与 <span className="font-mono">-poster.jpg</span> 封面海报
                  </div>
                </div>
                <input
                  type="checkbox"
                  checked={prefsForm.exportNfoAndPoster !== false}
                  onChange={(e) =>
                    handleSavePrefs({ ...prefsForm, exportNfoAndPoster: e.target.checked })
                  }
                  className="ml-3 h-4 w-4 shrink-0 accent-[#FF4D6D]"
                />
              </label>
            </div>
          </section>

          {/* 3. 无码站三级域名发现 */}
          <section className="rounded-2xl border border-[#242836] bg-[#10131B] p-4">
            <div className="flex items-center justify-between">
              <div className="flex items-center gap-2">
                <Compass className="h-4 w-4 text-emerald-400" />
                <h3 className="font-semibold text-white">无码站最新域名发现</h3>
              </div>
              <button
                type="button"
                disabled={wumaLoading}
                onClick={handleDiscoverWuma}
                className="inline-flex items-center gap-1.5 rounded-xl bg-emerald-500/15 px-3 py-1.5 text-xs font-medium text-emerald-300 transition hover:bg-emerald-500/25 disabled:opacity-50"
              >
                <RefreshCw className={`h-3.5 w-3.5 ${wumaLoading ? 'animate-spin' : ''}`} />
                {wumaLoading ? '探测中...' : '重新发现'}
              </button>
            </div>
            {wumaDomain ? (
              <div className="mt-3 flex items-center justify-between rounded-xl border border-emerald-500/25 bg-emerald-500/5 px-3.5 py-2.5">
                <span className="truncate font-mono text-xs text-emerald-300">{wumaDomain}</span>
                <a
                  href={wumaDomain}
                  target="_blank"
                  rel="noreferrer"
                  className="ml-2 inline-flex shrink-0 items-center gap-1 text-xs font-medium text-emerald-300 hover:underline"
                >
                  打开 <ExternalLink className="h-3 w-3" />
                </a>
              </div>
            ) : (
              <p className="mt-2 text-xs text-zinc-500">尚未发现，点击右侧“重新发现”探测最新可用入口。</p>
            )}
            {wumaError && <p className="mt-2 text-xs text-red-400">{wumaError}</p>}
          </section>

          {/* 4. PIN 隐私访问锁 */}
          <section className="rounded-2xl border border-[#242836] bg-[#10131B] p-4">
            <div className="flex items-center justify-between">
              <div className="flex items-center gap-2">
                <Lock className="h-4 w-4 text-amber-400" />
                <h3 className="font-semibold text-white">PIN 隐私访问锁</h3>
              </div>
              <span
                className={`inline-flex items-center gap-1 rounded-full px-2.5 py-0.5 text-[11px] ${
                  hasPin
                    ? 'bg-emerald-500/15 text-emerald-300'
                    : 'bg-zinc-800 text-zinc-400'
                }`}
              >
                <ShieldCheck className="h-3 w-3" />
                {hasPin ? '已保护' : '未设置'}
              </span>
            </div>
            <p className="mt-1 text-xs text-zinc-400">
              适合局域网或公网部署时保护页面与 API 访问。
            </p>
            <div className="mt-3 flex gap-2">
              <input
                type="password"
                inputMode="numeric"
                value={pinInput}
                onChange={(e) => setPinInput(e.target.value)}
                placeholder={hasPin ? '输入新 PIN 以修改' : '设置 4-8 位数字密码'}
                className="flex-1 rounded-xl border border-[#262B3B] bg-[#171B26] px-3 py-2 text-xs text-white placeholder:text-zinc-500 focus:border-[#FF4D6D] focus:outline-none"
              />
              <button
                type="button"
                disabled={pinSaving || !pinInput.trim()}
                onClick={() => handleSavePin(false)}
                className="rounded-xl bg-[#FF4D6D] px-4 py-2 text-xs font-semibold text-white hover:bg-[#ff375b] disabled:opacity-50"
              >
                设置
              </button>
              {hasPin && (
                <button
                  type="button"
                  disabled={pinSaving}
                  onClick={() => handleSavePin(true)}
                  className="rounded-xl border border-red-500/30 bg-red-500/10 px-3 py-2 text-xs font-medium text-red-300 hover:bg-red-500/20"
                >
                  清除
                </button>
              )}
            </div>
            {pinTip && <p className="mt-2 text-xs text-emerald-400">{pinTip}</p>}
          </section>

          {/* 5. 片库备份与恢复 */}
          <section className="rounded-2xl border border-[#242836] bg-[#10131B] p-4">
            <div className="flex items-center gap-2">
              <DatabaseBackup className="h-4 w-4 text-sky-400" />
              <h3 className="font-semibold text-white">片库数据备份与恢复</h3>
            </div>
            <p className="mt-1 text-xs text-zinc-400">
              一键导出或合并恢复收藏夹、观看历史与播放进度（导入时自动去重合并，不会覆盖丢失现有收藏）。
            </p>
            <div className="mt-3 flex flex-wrap gap-2">
              <button
                type="button"
                onClick={handleExportBackup}
                className="inline-flex items-center gap-1.5 rounded-xl border border-[#2A3042] bg-[#181C28] px-3.5 py-2 text-xs font-medium text-zinc-200 hover:text-white"
              >
                <Download className="h-3.5 w-3.5 text-sky-400" />
                导出备份 (.json)
              </button>
              <button
                type="button"
                onClick={() => fileInputRef.current?.click()}
                className="inline-flex items-center gap-1.5 rounded-xl border border-[#2A3042] bg-[#181C28] px-3.5 py-2 text-xs font-medium text-zinc-200 hover:text-white"
              >
                <Upload className="h-3.5 w-3.5 text-emerald-400" />
                导入恢复备份
              </button>
              <input
                ref={fileInputRef}
                type="file"
                accept="application/json,.json"
                onChange={handleImportBackupFile}
                className="hidden"
              />
            </div>
            {backupTip && (
              <p
                className={`mt-2 text-xs ${
                  backupTip.ok ? 'text-emerald-400' : 'text-red-400'
                }`}
              >
                {backupTip.text}
              </p>
            )}
          </section>

          {/* 6. 远程配置 */}
          <section className="flex items-center justify-between rounded-2xl border border-[#242836] bg-[#10131B] px-4 py-3">
            <div>
              <div className="text-xs font-semibold text-white">远程配置与公告</div>
              <div className="mt-0.5 text-[11px] text-zinc-400">
                {remoteConfig?.notice ? remoteConfig.notice : '与 iOS/Android 同步最新公告与无码站种子页'}
              </div>
            </div>
            <button
              type="button"
              disabled={cfgRefreshing}
              onClick={handleRefreshRemote}
              className="inline-flex shrink-0 items-center gap-1 rounded-xl border border-[#2A3042] bg-[#181C28] px-3 py-1.5 text-xs text-zinc-200 hover:text-white"
            >
              <RefreshCw className={`h-3.5 w-3.5 ${cfgRefreshing ? 'animate-spin' : ''}`} />
              刷新
            </button>
          </section>
        </div>
      </div>
    </div>
  );
};
