import { useEffect, useState } from 'react';

export type GlxosView = 'cinema' | 'admin' | '';

const LEGACY_STORAGE_KEY = 'mooncast.glxos_view';

/**
 * Read ?glxos_view= strictly from the current URL query string without sticky
 * sessionStorage fallback, so navigating from /admin/cinema to /tv or
 * /apps/open/:id in the same tab never stays locked in admin view.
 */
export function readGlxosView(): GlxosView {
  if (typeof window === 'undefined') return '';
  try {
    sessionStorage.removeItem(LEGACY_STORAGE_KEY);
  } catch {
    /* ignore */
  }
  try {
    const raw = new URLSearchParams(window.location.search).get('glxos_view');
    if (raw === 'cinema' || raw === 'admin') {
      return raw;
    }
  } catch {
    /* ignore */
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
