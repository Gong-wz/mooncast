const TV_MODE_KEY = 'mooncast_tv_mode';
const FOCUSABLE_SELECTOR =
  'button:not([disabled]), a[href], input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [role="button"]:not([disabled]), [tabindex="0"]';

function isVisible(el: HTMLElement): boolean {
  if (el.getAttribute('aria-hidden') === 'true') return false;
  const style = window.getComputedStyle(el);
  if (style.display === 'none' || style.visibility === 'hidden' || style.opacity === '0') return false;
  const rect = el.getBoundingClientRect();
  return rect.width > 0 && rect.height > 0;
}

function isTextInput(el: Element | null): boolean {
  if (!el || !(el instanceof HTMLElement)) return false;
  const tag = el.tagName;
  if (tag === 'TEXTAREA' || tag === 'SELECT') return true;
  if (tag === 'INPUT') {
    const type = ((el as HTMLInputElement).type || 'text').toLowerCase();
    return !['button', 'checkbox', 'radio', 'submit', 'reset', 'file', 'range', 'color'].includes(type);
  }
  return el.isContentEditable;
}

function findOverlayScope(): ParentNode {
  const overlays = Array.from(
    document.querySelectorAll<HTMLElement>(
      '[data-tv-overlay="1"], [role="dialog"], .fixed.inset-0, .fixed.z-\\[80\\], .fixed.z-\\[70\\], .fixed.z-50, .fixed.z-\\[90\\]'
    )
  ).filter(isVisible);
  if (overlays.length > 0) {
    return overlays[overlays.length - 1];
  }
  return document;
}

function collectFocusables(scope: ParentNode): HTMLElement[] {
  return Array.from(scope.querySelectorAll<HTMLElement>(FOCUSABLE_SELECTOR)).filter((el) => {
    if (el.hasAttribute('disabled') || el.getAttribute('aria-disabled') === 'true') return false;
    if (el.tabIndex < 0 && el.getAttribute('tabindex') !== '0') return false;
    return isVisible(el);
  });
}

function centerOf(el: HTMLElement): { x: number; y: number } {
  const r = el.getBoundingClientRect();
  return { x: r.left + r.width / 2, y: r.top + r.height / 2 };
}

type Dir = 'up' | 'down' | 'left' | 'right';

function pickNextByGeometry(current: HTMLElement | null, candidates: HTMLElement[], dir: Dir): HTMLElement | null {
  if (candidates.length === 0) return null;
  if (!current || !candidates.includes(current)) {
    return candidates[0];
  }
  const from = centerOf(current);
  let best: HTMLElement | null = null;
  let bestScore = Number.POSITIVE_INFINITY;

  for (const el of candidates) {
    if (el === current) continue;
    const to = centerOf(el);
    const dx = to.x - from.x;
    const dy = to.y - from.y;
    let primary = 0;
    let secondary = 0;
    switch (dir) {
      case 'up':
        if (dy >= -4) continue;
        primary = -dy;
        secondary = Math.abs(dx);
        break;
      case 'down':
        if (dy <= 4) continue;
        primary = dy;
        secondary = Math.abs(dx);
        break;
      case 'left':
        if (dx >= -4) continue;
        primary = -dx;
        secondary = Math.abs(dy);
        break;
      case 'right':
        if (dx <= 4) continue;
        primary = dx;
        secondary = Math.abs(dy);
        break;
    }
    const score = primary * 1000 + secondary * primary;
    if (score < bestScore) {
      bestScore = score;
      best = el;
    }
  }
  return best;
}

function markFocusRing(el: HTMLElement) {
  document.querySelectorAll('.tv-focus-ring').forEach((node) => node.classList.remove('tv-focus-ring'));
  el.classList.add('tv-focus-ring');
  el.focus({ preventScroll: true });
  el.scrollIntoView({ block: 'nearest', inline: 'nearest' });
}

function findActiveVideo(): HTMLVideoElement | null {
  const videos = Array.from(document.querySelectorAll('video')).filter((v) => isVisible(v));
  if (videos.length === 0) return null;
  const focused = document.activeElement;
  if (focused instanceof HTMLVideoElement && videos.includes(focused)) return focused;
  return videos[videos.length - 1];
}

function isVideoFocusedContext(): boolean {
  const video = findActiveVideo();
  if (!video) return false;
  const active = document.activeElement;
  if (active === video) return true;
  if (active instanceof HTMLElement && video.contains(active)) return true;
  const overlay = video.closest('[data-tv-overlay="1"], [role="dialog"], .fixed.inset-0');
  if (overlay && active instanceof HTMLElement && overlay.contains(active)) {
    return !isTextInput(active);
  }
  return false;
}

function closeTopOverlayOrExit(): boolean {
  const closeBtn = Array.from(
    document.querySelectorAll<HTMLElement>(
      '[data-tv-close="1"], [aria-label="关闭"], [aria-label="Close"], button[title="关闭"]'
    )
  )
    .filter(isVisible)
    .pop();
  if (closeBtn) {
    closeBtn.click();
    return true;
  }
  const dialogs = Array.from(
    document.querySelectorAll<HTMLElement>('[data-tv-overlay="1"], [role="dialog"]')
  ).filter(isVisible);
  if (dialogs.length > 0) {
    const esc = new KeyboardEvent('keydown', { key: 'Escape', bubbles: true });
    dialogs[dialogs.length - 1].dispatchEvent(esc);
    document.dispatchEvent(esc);
    return true;
  }
  return false;
}

function onKeyDown(e: KeyboardEvent) {
  if (!document.documentElement.classList.contains('tv-remote-mode')) return;
  const key = e.key;

  if (key === 'Escape' || (key === 'Backspace' && !isTextInput(document.activeElement))) {
    e.preventDefault();
    if (!closeTopOverlayOrExit()) {
      window.parent.postMessage({ type: 'glxos-tv-exit' }, '*');
    }
    return;
  }

  const video = findActiveVideo();
  if (video && isVideoFocusedContext()) {
    if (key === 'ArrowLeft') {
      e.preventDefault();
      video.currentTime = Math.max(0, video.currentTime - 10);
      return;
    }
    if (key === 'ArrowRight') {
      e.preventDefault();
      video.currentTime = Math.min(video.duration || video.currentTime + 10, video.currentTime + 10);
      return;
    }
    if (key === 'Enter' || key === ' ') {
      e.preventDefault();
      if (video.paused) void video.play();
      else video.pause();
      return;
    }
  }

  if (key === 'Enter') {
    const active = document.activeElement;
    if (active instanceof HTMLElement && active !== document.body) {
      e.preventDefault();
      active.click();
    }
    return;
  }

  let dir: Dir | null = null;
  if (key === 'ArrowUp') dir = 'up';
  else if (key === 'ArrowDown') dir = 'down';
  else if (key === 'ArrowLeft') dir = 'left';
  else if (key === 'ArrowRight') dir = 'right';
  if (!dir) return;

  if (isTextInput(document.activeElement)) return;

  e.preventDefault();
  const scope = findOverlayScope();
  const candidates = collectFocusables(scope);
  const current =
    document.activeElement instanceof HTMLElement && candidates.includes(document.activeElement)
      ? document.activeElement
      : null;
  const next = pickNextByGeometry(current, candidates, dir);
  if (next) markFocusRing(next);
}

export function isTvRemoteMode(): boolean {
  try {
    return sessionStorage.getItem(TV_MODE_KEY) === '1';
  } catch {
    return false;
  }
}

/** Enable TV remote mode when URL contains ?tv=1 (persisted for the session). */
export function enableTvRemoteMode(): () => void {
  try {
    const params = new URLSearchParams(window.location.search);
    if (params.get('tv') === '1') {
      sessionStorage.setItem(TV_MODE_KEY, '1');
    }
  } catch {
    // ignore
  }

  const enabled = isTvRemoteMode();
  document.documentElement.classList.toggle('tv-remote-mode', enabled);
  if (!enabled) {
    return () => undefined;
  }

  window.addEventListener('keydown', onKeyDown, true);

  requestAnimationFrame(() => {
    const candidates = collectFocusables(document);
    const preferred =
      candidates.find((el) => el.getAttribute('data-tv-autofocus') === '1') || candidates[0];
    if (preferred) markFocusRing(preferred);
  });

  return () => {
    window.removeEventListener('keydown', onKeyDown, true);
    document.querySelectorAll('.tv-focus-ring').forEach((node) => node.classList.remove('tv-focus-ring'));
  };
}
