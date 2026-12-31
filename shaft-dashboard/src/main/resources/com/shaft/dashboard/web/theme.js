(() => {
  const STORAGE_KEY = 'shaft-dashboard-theme';
  const root = document.documentElement;
  const listeners = new Set();

  function normalize(mode) {
    return (mode === 'light' || mode === 'dark') ? mode : 'system';
  }

  function effectiveMode() {
    const explicit = root.getAttribute('data-theme');
    if (explicit === 'dark' || explicit === 'light') {
      return explicit;
    }
    try {
      if (window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches) {
        return 'dark';
      }
    } catch (_) {
      // Fallback to light.
    }
    return 'light';
  }

  function notify(mode) {
    const detail = { mode, effective: effectiveMode() };
    listeners.forEach(fn => {
      try { fn(detail); } catch (_) { /* ignore listener errors */ }
    });
    try {
      document.dispatchEvent(new CustomEvent('shaft-theme-change', { detail }));
    } catch (_) { /* ignore */ }
  }

  function apply(mode) {
    const valid = normalize(mode);
    if (valid === 'system') {
      root.removeAttribute('data-theme');
    } else {
      root.setAttribute('data-theme', valid);
    }
    const sel = document.getElementById('dashboard-theme-select');
    if (sel) {
      sel.value = valid;
    }
    notify(valid);
    return valid;
  }

  function hasSavedPreference() {
    try {
      const raw = localStorage.getItem(STORAGE_KEY);
      return raw === 'light' || raw === 'dark' || raw === 'system';
    } catch (_) {
      return false;
    }
  }

  function readSaved() {
    try {
      return normalize(localStorage.getItem(STORAGE_KEY));
    } catch (_) {
      return 'system';
    }
  }

  function save(mode) {
    try {
      localStorage.setItem(STORAGE_KEY, mode);
    } catch (_) {
      // Storage may be disabled in private or sandboxed sessions.
    }
  }

  function applyDefault(defaultTheme) {
    if (!hasSavedPreference() && (defaultTheme === 'light' || defaultTheme === 'dark' || defaultTheme === 'system')) {
      return apply(defaultTheme);
    }
    notify(readSaved());
    return readSaved();
  }

  function onChange(fn) {
    if (typeof fn === 'function') {
      listeners.add(fn);
    }
    return () => listeners.delete(fn);
  }

  apply(readSaved());

  document.addEventListener('DOMContentLoaded', () => {
    const sel = document.getElementById('dashboard-theme-select');
    if (sel) {
      sel.value = readSaved();
      sel.addEventListener('change', () => {
        save(apply(sel.value));
      });
    }
    if (window.matchMedia) {
      const mq = window.matchMedia('(prefers-color-scheme: dark)');
      const onMediaChange = () => {
        if (!root.hasAttribute('data-theme')) {
          apply('system');
        }
      };
      if (mq.addEventListener) mq.addEventListener('change', onMediaChange);
      else if (mq.addListener) mq.addListener(onMediaChange);
    }
  });

  window.ShaftTheme = { apply, applyDefault, readSaved, effectiveMode, onChange };
})();
