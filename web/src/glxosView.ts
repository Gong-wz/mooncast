import { useEffect, useState } from 'react';

export type GlxosView = 'cinema' | 'admin' | '';

const STORAGE_KEY = 'mooncast.glxos_view';

/** Read ?glxos_view= and keep it for this browser tab so tab switches cannot drop it. */
export function readGlxosView(): GlxosView {
  if (typeof window === 'undefined') return '';
  try {
    const raw = new URLSearchParams(window.location.search).get('glxos_view');
    if (raw === 'cinema' || raw === 'admin') {
      sessionStorage.setItem(STORAGE_KEY, raw);
      return raw;
    }
    const saved = sessionStorage.getItem(STORAGE_KEY);
    if (saved === 'cinema' || saved === 'admin') return saved;
  } catch {
    /* sessionStorage may be blocked */
  }
  return '';
}

export function useGlxosView(): GlxosView {
  const [view, setView] = useState<GlxosView>(readGlxosView);
  useEffect(() => {
    const sync = () => setView(readGlxosView());
    sync();
    window.addEventListener('popstate', sync);
    window.addEventListener('hashchange', sync);
    return () => {
      window.removeEventListener('popstate', sync);
      window.removeEventListener('hashchange', sync);
    };
  }, []);
  return view;
}
