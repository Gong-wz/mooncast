import React, { useEffect, useState } from 'react';
import { Loader2, RefreshCw, RotateCcw, Search, SlidersHorizontal, X } from 'lucide-react';
import { api } from '../api';
import type { DanmakuEpisodeCandidate, DanmakuMatchMeta, DanmakuPrefs, DanmakuSearchCandidate } from '../types';

interface DanmakuSettingsPopoverProps {
  prefs: DanmakuPrefs;
  loading: boolean;
  meta: DanmakuMatchMeta | null;
  emptyReason?: string;
  defaultQuery: string;
  mediaType?: string;
  authenticated: boolean;
  onChangePrefs: (patch: Partial<DanmakuPrefs>) => void;
  onBindCandidate: (cand: DanmakuSearchCandidate) => Promise<void>;
  onSelectEpisode?: (episodeNum: number) => Promise<void>;
  onResetAuto: () => Promise<void>;
  onRefresh: () => void;
  onClose: () => void;
}

const AREA_OPTIONS: { value: number; label: string }[] = [
  { value: 0.25, label: '1/4 屏' },
  { value: 0.5, label: '半屏' },
  { value: 0.75, label: '3/4 屏' },
  { value: 1.0, label: '全屏' },
];

export const DanmakuSettingsPopover: React.FC<DanmakuSettingsPopoverProps> = ({
  prefs,
  loading,
  meta,
  emptyReason,
  defaultQuery,
  mediaType,
  authenticated,
  onChangePrefs,
  onBindCandidate,
  onSelectEpisode,
  onResetAuto,
  onRefresh,
  onClose,
}) => {
  const [tab, setTab] = useState<'style' | 'switch'>('style');
  const [kw, setKw] = useState(defaultQuery);
  const [searching, setSearching] = useState(false);
  const [searchDone, setSearchDone] = useState(false);
  const [candidates, setCandidates] = useState<DanmakuSearchCandidate[]>([]);
  const [bindingId, setBindingId] = useState<string | null>(null);
  const [errMsg, setErrMsg] = useState('');
  const [epPickerOpen, setEpPickerOpen] = useState(false);
  const [epLoading, setEpLoading] = useState(false);
  const [epOptions, setEpOptions] = useState<DanmakuEpisodeCandidate[]>([]);
  const [epBusy, setEpBusy] = useState(false);

  useEffect(() => {
    setKw(defaultQuery);
  }, [defaultQuery]);

  const loadEpisodeList = async () => {
    if (!meta?.provider || !meta?.external_id) return;
    if (epPickerOpen) {
      setEpPickerOpen(false);
      return;
    }
    setEpPickerOpen(true);
    setEpLoading(true);
    setErrMsg('');
    try {
      const res = await api.listDanmakuEpisodes(meta.provider, meta.external_id);
      setEpOptions(res.items || []);
    } catch (err) {
      setErrMsg(err instanceof Error ? err.message : '拉取分集列表失败');
    } finally {
      setEpLoading(false);
    }
  };

  const applyEpisode = async (targetEp: number) => {
    if (!onSelectEpisode || targetEp <= 0 || epBusy) return;
    setEpBusy(true);
    setErrMsg('');
    try {
      await onSelectEpisode(targetEp);
      setEpPickerOpen(false);
    } catch (err) {
      setErrMsg(err instanceof Error ? err.message : '校准集数失败');
    } finally {
      setEpBusy(false);
    }
  };

  const handleSearch = async (e?: React.FormEvent) => {
    e?.preventDefault();
    const q = kw.trim();
    if (!q) return;
    setSearching(true);
    setErrMsg('');
    try {
      const res = await api.searchDanmaku(q, mediaType);
      setCandidates(res.items || []);
      setSearchDone(true);
    } catch (err) {
      setErrMsg(err instanceof Error ? err.message : '搜索弹幕源失败');
    } finally {
      setSearching(false);
    }
  };

  return (
    <div
      onClick={(e) => e.stopPropagation()}
      onPointerDown={(e) => e.stopPropagation()}
      className="w-[310px] sm:w-[340px] max-w-[calc(100vw-24px)] rounded-2xl bg-[#11141B]/95 backdrop-blur-2xl border border-white/15 shadow-2xl p-3.5 text-white text-[12px] space-y-3"
    >
      {/* Header */}
      <div className="flex items-center justify-between gap-2">
        <div className="flex items-center gap-1.5">
          <button
            type="button"
            onClick={() => setTab('style')}
            className={`px-2.5 py-1 rounded-lg text-[11px] font-medium cursor-pointer transition-colors ${
              tab === 'style' ? 'bg-[#0A84FF] text-white' : 'bg-white/8 text-white/75 hover:bg-white/15'
            }`}
          >
            <span className="inline-flex items-center gap-1">
              <SlidersHorizontal className="w-3 h-3" />
              弹幕设置
            </span>
          </button>
          <button
            type="button"
            onClick={() => {
              setTab('switch');
              if (!searchDone && kw.trim()) {
                void handleSearch();
              }
            }}
            className={`px-2.5 py-1 rounded-lg text-[11px] font-medium cursor-pointer transition-colors ${
              tab === 'switch' ? 'bg-[#0A84FF] text-white' : 'bg-white/8 text-white/75 hover:bg-white/15'
            }`}
          >
            换弹幕
          </button>
        </div>
        <button
          type="button"
          onClick={onClose}
          title="关闭弹幕面板"
          className="w-6 h-6 rounded-full hover:bg-white/15 flex items-center justify-center text-white/70 hover:text-white cursor-pointer"
        >
          <X className="w-3.5 h-3.5" />
        </button>
      </div>

      {/* Current source summary */}
      <div className="rounded-xl bg-white/6 border border-white/8 px-2.5 py-2 flex items-center justify-between gap-2">
        <div className="min-w-0">
          {loading ? (
            <div className="flex items-center gap-1.5 text-white/75 text-[11px]">
              <Loader2 className="w-3.5 h-3.5 animate-spin text-[#0A84FF]" />
              正在自动匹配弹幕...
            </div>
          ) : meta && meta.count > 0 ? (
            <div className="text-[11px] text-white/90 truncate">
              <span className="inline-block px-1.5 py-0.2 rounded bg-[#0A84FF]/25 text-[#60A5FA] mr-1.5 font-medium">
                {meta.provider_label || meta.provider}
              </span>
              {meta.title}
              {meta.episode_num > 0 ? ` · 第${meta.episode_num}集` : ''}
              <span className="text-white/55 ml-1">({meta.count}条)</span>
            </div>
          ) : (
            <div className="text-[11px] text-white/60 truncate">
              {prefs.enabled ? emptyReason || '暂未匹配到弹幕，可点「换弹幕」手选' : '弹幕已关闭，点击按钮即可开启'}
            </div>
          )}
        </div>
        {prefs.enabled && !loading && (
          <button
            type="button"
            onClick={onRefresh}
            title="重新匹配当前集弹幕"
            className="shrink-0 w-6 h-6 rounded-lg bg-white/8 hover:bg-white/18 flex items-center justify-center text-white/75 cursor-pointer"
          >
            <RefreshCw className="w-3 h-3" />
          </button>
        )}
      </div>

      {tab === 'style' ? (
        <div className="space-y-3">
          {/* 1. 字体大小 */}
          <div className="space-y-1">
            <div className="flex items-center justify-between text-[11px]">
              <span className="text-white/75">字体大小</span>
              <span className="font-mono text-[#60A5FA]">{Math.round(prefs.font_scale * 100)}%</span>
            </div>
            <input
              type="range"
              min={0.7}
              max={1.5}
              step={0.05}
              value={prefs.font_scale}
              onChange={(e) => onChangePrefs({ font_scale: Number(e.target.value) })}
              className="w-full accent-[#0A84FF] cursor-pointer h-1.5"
            />
          </div>

          {/* 2. 弹幕速度 */}
          <div className="space-y-1">
            <div className="flex items-center justify-between text-[11px]">
              <span className="text-white/75">弹幕速度</span>
              <span className="font-mono text-[#60A5FA]">{prefs.speed.toFixed(1)}x</span>
            </div>
            <input
              type="range"
              min={0.5}
              max={2.0}
              step={0.1}
              value={prefs.speed}
              onChange={(e) => onChangePrefs({ speed: Number(e.target.value) })}
              className="w-full accent-[#0A84FF] cursor-pointer h-1.5"
            />
          </div>

          {/* 3. 不透明度 */}
          <div className="space-y-1">
            <div className="flex items-center justify-between text-[11px]">
              <span className="text-white/75">不透明度</span>
              <span className="font-mono text-[#60A5FA]">{Math.round(prefs.opacity * 100)}%</span>
            </div>
            <input
              type="range"
              min={0.2}
              max={1.0}
              step={0.05}
              value={prefs.opacity}
              onChange={(e) => onChangePrefs({ opacity: Number(e.target.value) })}
              className="w-full accent-[#0A84FF] cursor-pointer h-1.5"
            />
          </div>

          {/* 4. 显示区域 */}
          <div className="space-y-1.5">
            <div className="text-[11px] text-white/75">显示区域</div>
            <div className="grid grid-cols-4 gap-1.5">
              {AREA_OPTIONS.map((opt) => {
                const active = Math.abs(prefs.area - opt.value) < 0.05;
                return (
                  <button
                    key={opt.value}
                    type="button"
                    onClick={() => onChangePrefs({ area: opt.value })}
                    className={`py-1.5 rounded-lg text-[11px] font-medium cursor-pointer transition-colors ${
                      active
                        ? 'bg-[#0A84FF] text-white shadow-sm shadow-[#0A84FF]/30'
                        : 'bg-white/8 text-white/75 hover:bg-white/15'
                    }`}
                  >
                    {opt.label}
                  </button>
                );
              })}
            </div>
          </div>

          <div className="flex items-center justify-between pt-1 border-t border-white/10 text-[10px] text-white/50">
            <span>{authenticated ? '已自动绑定账号同步四端' : '游客模式仅保存本机'}</span>
            <button
              type="button"
              onClick={() =>
                onChangePrefs({ font_scale: 1.0, speed: 1.0, opacity: 0.8, area: 0.5 })
              }
              className="text-white/70 hover:text-white inline-flex items-center gap-1 cursor-pointer"
            >
              <RotateCcw className="w-3 h-3" />
              恢复默认
            </button>
          </div>
        </div>
      ) : (
        <div className="space-y-2.5">
          {meta && meta.provider && meta.external_id && meta.episode_num > 0 && onSelectEpisode && (
            <div className="rounded-xl bg-white/6 border border-white/10 p-2 space-y-2">
              <div className="flex items-center justify-between gap-2">
                <div className="text-[11px] text-white/85 truncate">
                  集数校准：
                  <span className="font-semibold text-[#60A5FA]">第 {meta.episode_num} 集</span>
                  {meta.episode_offset ? (
                    <span className="ml-1 text-[10px] text-white/55">
                      ({meta.episode_offset > 0 ? `+${meta.episode_offset}` : meta.episode_offset})
                    </span>
                  ) : null}
                </div>
                <div className="flex items-center gap-1 shrink-0">
                  <button
                    type="button"
                    disabled={epBusy || meta.episode_num <= 1}
                    onClick={() => void applyEpisode(meta.episode_num - 1)}
                    className="px-2 py-0.5 rounded-md bg-white/10 hover:bg-white/20 text-[11px] text-white cursor-pointer disabled:opacity-40"
                  >
                    -1集
                  </button>
                  <button
                    type="button"
                    disabled={epBusy}
                    onClick={() => void loadEpisodeList()}
                    className="px-2 py-0.5 rounded-md bg-[#0A84FF]/85 hover:bg-[#0A84FF] text-[11px] text-white cursor-pointer disabled:opacity-40"
                  >
                    {epPickerOpen ? '收起' : '选集'}
                  </button>
                  <button
                    type="button"
                    disabled={epBusy}
                    onClick={() => void applyEpisode(meta.episode_num + 1)}
                    className="px-2 py-0.5 rounded-md bg-white/10 hover:bg-white/20 text-[11px] text-white cursor-pointer disabled:opacity-40"
                  >
                    +1集
                  </button>
                </div>
              </div>
              {epPickerOpen && (
                <div className="max-h-32 overflow-y-auto pt-1 border-t border-white/10">
                  {epLoading ? (
                    <div className="py-3 text-center text-[11px] text-white/55">正在加载该源分集…</div>
                  ) : epOptions.length === 0 ? (
                    <div className="py-3 text-center text-[11px] text-white/50">暂无可选分集</div>
                  ) : (
                    <div className="grid grid-cols-5 gap-1">
                      {epOptions.map((ep, idx) => {
                        const num = ep.episode_num > 0 ? ep.episode_num : idx + 1;
                        const active = num === meta.episode_num;
                        return (
                          <button
                            key={`${ep.episode_id}-${num}`}
                            type="button"
                            disabled={epBusy}
                            onClick={() => void applyEpisode(num)}
                            title={ep.title || `第${num}集`}
                            className={`py-1 rounded text-[11px] cursor-pointer transition-colors ${
                              active
                                ? 'bg-[#0A84FF] text-white font-semibold'
                                : 'bg-white/8 hover:bg-white/18 text-white/80'
                            }`}
                          >
                            {num}
                          </button>
                        );
                      })}
                    </div>
                  )}
                </div>
              )}
            </div>
          )}

          <form onSubmit={handleSearch} className="flex items-center gap-1.5">
            <input
              type="text"
              value={kw}
              onChange={(e) => setKw(e.target.value)}
              placeholder="输入片名手动搜弹幕源..."
              className="flex-1 min-w-0 px-2.5 py-1.5 rounded-lg bg-white/10 border border-white/12 text-[12px] text-white placeholder:text-white/40 outline-none focus:border-[#0A84FF]"
            />
            <button
              type="submit"
              disabled={searching}
              className="px-2.5 py-1.5 rounded-lg bg-[#0A84FF] hover:brightness-110 text-white text-[11px] font-medium inline-flex items-center gap-1 shrink-0 cursor-pointer disabled:opacity-60"
            >
              {searching ? <Loader2 className="w-3.5 h-3.5 animate-spin" /> : <Search className="w-3.5 h-3.5" />}
              搜索
            </button>
          </form>

          {meta?.bound && authenticated && (
            <button
              type="button"
              onClick={() => void onResetAuto()}
              className="w-full py-1.5 rounded-lg bg-white/8 hover:bg-white/15 text-[11px] text-white/80 cursor-pointer"
            >
              解除手动绑定，恢复全自动匹配
            </button>
          )}

          {errMsg && <div className="text-[11px] text-rose-400">{errMsg}</div>}

          <div className="max-h-52 overflow-y-auto space-y-1 pr-0.5">
            {candidates.length === 0 && searchDone && !searching ? (
              <div className="py-6 text-center text-[11px] text-white/45">
                未搜到匹配作品，试试去掉副标题或季号
              </div>
            ) : (
              candidates.map((c) => {
                const cid = `${c.provider}:${c.external_id}`;
                const busy = bindingId === cid;
                return (
                  <button
                    key={cid}
                    type="button"
                    disabled={!!bindingId}
                    onClick={async () => {
                      setBindingId(cid);
                      setErrMsg('');
                      try {
                        await onBindCandidate(c);
                        setTab('style');
                      } catch (err) {
                        setErrMsg(err instanceof Error ? err.message : '切换弹幕源失败');
                      } finally {
                        setBindingId(null);
                      }
                    }}
                    className="w-full text-left px-2.5 py-2 rounded-xl bg-white/6 hover:bg-white/14 transition-colors flex items-center justify-between gap-2 cursor-pointer disabled:opacity-50"
                  >
                    <div className="min-w-0">
                      <div className="text-[12px] text-white font-medium truncate">{c.title}</div>
                      <div className="text-[10px] text-white/55 flex items-center gap-1.5 mt-0.5">
                        <span className="px-1 rounded bg-white/10 text-white/80">
                          {c.provider_label || c.provider_name || c.provider}
                        </span>
                        {c.year > 0 && <span>{c.year}</span>}
                        {c.channel && <span>{c.channel}</span>}
                      </div>
                    </div>
                    {busy ? (
                      <Loader2 className="w-3.5 h-3.5 animate-spin text-[#0A84FF] shrink-0" />
                    ) : (
                      <span className="text-[10px] text-[#60A5FA] shrink-0">选用</span>
                    )}
                  </button>
                );
              })
            )}
          </div>
        </div>
      )}
    </div>
  );
};
