import React, { useEffect, useRef } from 'react';
import type { CompactDanmakuItem, DanmakuPrefs } from '../types';

interface DanmakuCanvasProps {
  videoRef: React.RefObject<HTMLVideoElement | null>;
  items: CompactDanmakuItem[];
  prefs: DanmakuPrefs;
  offsetSec?: number;
}

interface ActiveComment {
  text: string;
  mode: number; // 1=scroll, 4=bottom, 5=top
  color: string;
  startTime: number;
  duration: number;
  width: number;
  lane: number;
  y: number;
}

const LANE_H_GAP = 14;
const MAX_ONSCREEN = 60;

function rgbIntToHex(rgb: number): string {
  const safe = Number.isFinite(rgb) && rgb > 0 ? Math.min(0xffffff, Math.max(0, Math.floor(rgb))) : 0xffffff;
  return '#' + safe.toString(16).padStart(6, '0');
}

function binarySearchFirst(items: CompactDanmakuItem[], targetTime: number): number {
  let lo = 0;
  let hi = items.length;
  while (lo < hi) {
    const mid = (lo + hi) >>> 1;
    if (items[mid][0] < targetTime) lo = mid + 1;
    else hi = mid;
  }
  return lo;
}

/**
 * 纯 HTML5 Canvas 轻量弹幕渲染层：
 * - pointer-events: none，位于控制栏之下，绝不阻挡任何点击/手势；
 * - Seek 跳跃 > 2.5s 自动清屏重定位，彻底杜绝拖进度条糊脸；
 * - 轨道追尾碰撞检测 + 14px 横向安全间隙 + 白字黑描边；
 * - 支持字体大小 / 速度 / 透明度 / 显示区域 0ms 实时响应。
 */
export const DanmakuCanvas: React.FC<DanmakuCanvasProps> = ({
  videoRef,
  items,
  prefs,
  offsetSec = 0,
}) => {
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const prefsRef = useRef<DanmakuPrefs>(prefs);
  const itemsRef = useRef<CompactDanmakuItem[]>(items);
  const offsetRef = useRef<number>(offsetSec);
  const activeRef = useRef<ActiveComment[]>([]);
  const cursorRef = useRef<number>(0);
  const lastVideoTimeRef = useRef<number>(-1);
  const lastItemsRef = useRef<CompactDanmakuItem[]>(items);
  const anchorVideoRef = useRef<number>(-1);
  const anchorWallRef = useRef<number>(0);
  const lastDrawSigRef = useRef<string>('');
  const nextLaneRef = useRef<number>(0);

  prefsRef.current = prefs;
  itemsRef.current = items;
  offsetRef.current = offsetSec;

  // 弹幕数据源更换或关闭时立刻清屏
  useEffect(() => {
    if (lastItemsRef.current !== items) {
      lastItemsRef.current = items;
      activeRef.current = [];
      lastVideoTimeRef.current = -1;
      anchorVideoRef.current = -1;
      lastDrawSigRef.current = '';
      nextLaneRef.current = 0;
      const v = videoRef.current;
      cursorRef.current = v ? binarySearchFirst(items, (v.currentTime || 0) - offsetRef.current) : 0;
    }
  }, [items, videoRef]);

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    if (!prefs.enabled) {
      activeRef.current = [];
      const ctx = canvas.getContext('2d');
      if (ctx) ctx.clearRect(0, 0, canvas.width, canvas.height);
      return;
    }

    const ctx = canvas.getContext('2d');
    if (!ctx) return;

    let rafId = 0;
    let cssW = 0;
    let cssH = 0;
    let dpr = Math.min(window.devicePixelRatio || 1, 2);

    const syncSize = () => {
      const rect = canvas.getBoundingClientRect();
      const w = Math.max(1, Math.floor(rect.width));
      const h = Math.max(1, Math.floor(rect.height));
      const nextDpr = Math.min(window.devicePixelRatio || 1, 2);
      if (w !== cssW || h !== cssH || nextDpr !== dpr) {
        cssW = w;
        cssH = h;
        dpr = nextDpr;
        canvas.width = Math.floor(w * dpr);
        canvas.height = Math.floor(h * dpr);
      }
    };

    syncSize();
    const ro = typeof ResizeObserver !== 'undefined' ? new ResizeObserver(syncSize) : null;
    ro?.observe(canvas);

    const onSeekClear = () => {
      activeRef.current = [];
      lastVideoTimeRef.current = -1;
      anchorVideoRef.current = -1;
      lastDrawSigRef.current = '';
      nextLaneRef.current = 0;
    };
    const videoEl = videoRef.current;
    videoEl?.addEventListener('seeked', onSeekClear);

    const renderFrame = () => {
      rafId = requestAnimationFrame(renderFrame);
      const p = prefsRef.current;
      if (!p.enabled) {
        if (lastDrawSigRef.current !== 'off') {
          ctx.clearRect(0, 0, canvas.width, canvas.height);
          lastDrawSigRef.current = 'off';
        }
        return;
      }
      const v = videoRef.current;
      if (!v || cssW < 20 || cssH < 20) return;

      const curItems = itemsRef.current;
      if (!curItems || curItems.length === 0) {
        if (activeRef.current.length > 0 || lastDrawSigRef.current !== 'empty') {
          activeRef.current = [];
          ctx.clearRect(0, 0, canvas.width, canvas.height);
          lastDrawSigRef.current = 'empty';
        }
        return;
      }

      const rawT = (v.currentTime || 0) - offsetRef.current;
      const nowWall = performance.now() / 1000;
      const isPlaying = !v.paused && !v.ended && v.readyState >= 2;
      const rateMul = Math.max(0.5, Math.min(2.5, v.playbackRate || 1.0));

      // 单调墙钟平滑插值：彻底消除 Safari HLS / 120Hz 屏幕下 video.currentTime 阶梯微抖
      let t = rawT;
      if (!isPlaying || anchorVideoRef.current < 0) {
        anchorVideoRef.current = rawT;
        anchorWallRef.current = nowWall;
        t = rawT;
      } else {
        const predicted = anchorVideoRef.current + (nowWall - anchorWallRef.current) * rateMul;
        if (Math.abs(rawT - predicted) > 0.14) {
          anchorVideoRef.current = rawT;
          anchorWallRef.current = nowWall;
          t = rawT;
        } else {
          t = predicted;
        }
      }

      // 暂停且样式/尺寸/时间未变时跳过重绘，零闲置 GPU 消耗
      const drawSig = `${isPlaying ? 1 : 0}|${t.toFixed(3)}|${cssW}x${cssH}|${p.font_scale}|${p.speed}|${p.opacity}|${p.area}|${activeRef.current.length}`;
      if (!isPlaying && drawSig === lastDrawSigRef.current) {
        return;
      }
      lastDrawSigRef.current = drawSig;

      const lastT = lastVideoTimeRef.current;

      // Seek > 2.5s 或回退 > 0.3s：立刻清屏重定位，防止糊脸
      if (lastT < 0 || Math.abs(t - lastT) > 2.5 || t < lastT - 0.3) {
        activeRef.current = [];
        nextLaneRef.current = 0;
        cursorRef.current = binarySearchFirst(curItems, Math.max(0, t - 0.1));
      }
      lastVideoTimeRef.current = t;

      // 屏幕自适应基准字号（兼顾手机竖屏、横屏与 4K 显示器）
      const baseFont = Math.max(14, Math.min(30, Math.round(cssH * 0.044)));
      const fontSize = Math.max(12, Math.round(baseFont * (p.font_scale || 1.0)));
      const lineHeight = Math.round(fontSize * 1.32);
      const topPad = Math.max(8, Math.round(cssH * 0.02));
      const rawArea = p.area || 0.5;
      const effectiveArea = rawArea >= 0.95 ? 0.92 : rawArea;
      const areaHeight = Math.max(lineHeight, Math.floor((cssH - topPad * 2) * effectiveArea));
      const laneCount = Math.max(1, Math.floor(areaHeight / lineHeight));

      ctx.save();
      ctx.scale(dpr, dpr);
      ctx.clearRect(0, 0, cssW, cssH);
      ctx.font = `600 ${fontSize}px -apple-system, BlinkMacSystemFont, "PingFang SC", "Microsoft YaHei", sans-serif`;
      ctx.textBaseline = 'top';
      ctx.globalAlpha = Math.max(0.2, Math.min(1, p.opacity ?? 0.8));

      // 仅在播放态发射新弹幕（暂停时保持画面静止）
      if (isPlaying) {
        const speedMul = Math.max(0.5, Math.min(2.0, p.speed || 1.0));
        const scrollDur = 8.2 / (speedMul * rateMul);
        const fixedDur = 4.2 / rateMul;

        const list = activeRef.current;
        while (cursorRef.current < curItems.length) {
          const item = curItems[cursorRef.current];
          if (item[0] > t) break;
          cursorRef.current++;

          // 过期太久的直接跳过
          if (t - item[0] > 1.8) continue;
          if (list.length >= MAX_ONSCREEN) continue;

          const text = item[3];
          if (!text) continue;
          const mode = item[1] === 4 || item[1] === 5 ? item[1] : 1;
          const width = ctx.measureText(text).width;

          let chosenLane = -1;
          if (mode === 1) {
            const newSpeed = (cssW + width) / scrollDur;
            const startLane = nextLaneRef.current % laneCount;
            for (let off = 0; off < laneCount; off++) {
              const lane = (startLane + off) % laneCount;
              let blocked = false;
              for (let i = list.length - 1; i >= 0; i--) {
                const other = list[i];
                if (other.mode !== 1 || other.lane !== lane) continue;
                const elapsed = t - other.startTime;
                const otherSpeed = (cssW + other.width) / other.duration;
                const otherRight = cssW - otherSpeed * elapsed + other.width;
                // 1) 右边界必须已完全进入屏幕并留出安全间隙
                if (otherRight + LANE_H_GAP > cssW) {
                  blocked = true;
                  break;
                }
                // 2) 追尾检测：若新弹幕更快，检查在旧弹幕离开左侧前是否会追上
                if (newSpeed > otherSpeed) {
                  const otherRemain = Math.max(0, other.duration - elapsed);
                  const newTailAtOtherExit = cssW - newSpeed * otherRemain;
                  if (newTailAtOtherExit < LANE_H_GAP) {
                    blocked = true;
                    break;
                  }
                }
                break; // 只看同轨道最新发射的一条即可
              }
              if (!blocked) {
                chosenLane = lane;
                nextLaneRef.current = (lane + 1) % laneCount;
                break;
              }
            }
          } else {
            // 顶部/底部固定弹幕
            for (let lane = 0; lane < laneCount; lane++) {
              const targetLane = mode === 4 ? laneCount - 1 - lane : lane;
              const occupied = list.some(
                (o) => o.mode === mode && o.lane === targetLane && t - o.startTime < o.duration
              );
              if (!occupied) {
                chosenLane = targetLane;
                break;
              }
            }
          }

          if (chosenLane < 0) continue;

          list.push({
            text,
            mode,
            color: rgbIntToHex(item[2]),
            startTime: t,
            duration: mode === 1 ? scrollDur : fixedDur,
            width,
            lane: chosenLane,
            y: topPad + chosenLane * lineHeight,
          });
        }
      }

      // 绘制当前所有存活弹幕并清理已离屏弹幕
      const nextActive: ActiveComment[] = [];
      ctx.lineWidth = Math.max(2, Math.round(fontSize * 0.13));
      ctx.lineJoin = 'round';
      ctx.strokeStyle = 'rgba(0, 0, 0, 0.78)';

      for (let i = 0; i < activeRef.current.length; i++) {
        const cm = activeRef.current[i];
        const elapsed = t - cm.startTime;
        if (elapsed < 0 || elapsed > cm.duration) continue;

        let x = 0;
        if (cm.mode === 1) {
          const progress = elapsed / cm.duration;
          x = cssW - (cssW + cm.width) * progress;
          if (x + cm.width < -10) continue;
        } else {
          x = Math.max(8, (cssW - cm.width) / 2);
        }

        // 若显示区域动态缩小，超出当前区域的弹幕也立即隐藏
        const drawY = topPad + cm.lane * lineHeight;
        if (drawY + lineHeight > topPad + areaHeight + lineHeight * 0.35) {
          nextActive.push(cm);
          continue;
        }

        ctx.strokeText(cm.text, x, drawY);
        ctx.fillStyle = cm.color;
        ctx.fillText(cm.text, x, drawY);
        nextActive.push(cm);
      }
      activeRef.current = nextActive;
      ctx.restore();
    };

    rafId = requestAnimationFrame(renderFrame);
    return () => {
      cancelAnimationFrame(rafId);
      ro?.disconnect();
      videoEl?.removeEventListener('seeked', onSeekClear);
    };
  }, [prefs.enabled, videoRef]);

  if (!prefs.enabled) return null;

  return (
    <canvas
      ref={canvasRef}
      aria-hidden="true"
      className="absolute inset-0 w-full h-full pointer-events-none z-[12]"
    />
  );
};
