(() => {
  const STORAGE_KEY = 'shaft-dashboard-theme';
  const ALL_MODES = ['system', 'light', 'dark'];
  const root = document.documentElement;
  const listeners = new Set();

  let policy = {
    lockTheme: false,
    allowedThemes: [...ALL_MODES],
    defaultTheme: null
  };

  function normalize(mode) {
    return (mode === 'light' || mode === 'dark') ? mode : 'system';
  }

  function resolveFallbackMode() {
    if (policy.defaultTheme && policy.allowedThemes.includes(policy.defaultTheme)) {
      return policy.defaultTheme;
    }
    return policy.allowedThemes[0] || 'system';
  }

  function coerceAllowed(mode) {
    const valid = normalize(mode);
    if (policy.lockTheme) {
      return resolveFallbackMode();
    }
    return policy.allowedThemes.includes(valid) ? valid : resolveFallbackMode();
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

  function syncThemeSelectControl(activeMode) {
    const sel = document.getElementById('dashboard-theme-select');
    if (!sel) return;
    Array.from(sel.options).forEach(opt => {
      const allowed = policy.allowedThemes.includes(opt.value);
      opt.hidden = !allowed;
      opt.disabled = !allowed;
    });
    const locked = policy.lockTheme || policy.allowedThemes.length <= 1;
    sel.disabled = locked;
    sel.classList.toggle('hidden', locked);
    sel.value = activeMode;
  }

  function apply(mode) {
    const valid = coerceAllowed(mode);
    if (valid === 'system') {
      root.removeAttribute('data-theme');
    } else {
      root.setAttribute('data-theme', valid);
    }
    syncThemeSelectControl(valid);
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
    if (policy.lockTheme) {
      return;
    }
    const valid = coerceAllowed(mode);
    try {
      localStorage.setItem(STORAGE_KEY, valid);
    } catch (_) {
      // Storage may be disabled in private or sandboxed sessions.
    }
  }

  function configurePolicy(opts) {
    const cfg = opts || {};
    const def = (cfg.defaultTheme === 'light' || cfg.defaultTheme === 'dark' || cfg.defaultTheme === 'system')
      ? cfg.defaultTheme
      : null;
    const lockTheme = Boolean(cfg.lockTheme);
    let allowed = null;
    if (Array.isArray(cfg.allowedThemes)) {
      const cleaned = cfg.allowedThemes
        .map(v => String(v || '').trim().toLowerCase())
        .filter((v, idx, arr) => ALL_MODES.includes(v) && arr.indexOf(v) === idx);
      if (cleaned.length > 0) {
        allowed = cleaned;
      }
    }
    if (!allowed) {
      allowed = lockTheme ? [def || 'system'] : [...ALL_MODES];
    }
    policy = {
      lockTheme,
      allowedThemes: allowed,
      defaultTheme: def
    };
    const fallback = resolveFallbackMode();
    if (lockTheme) {
      return apply(fallback);
    }
    if (hasSavedPreference()) {
      const saved = readSaved();
      if (allowed.includes(saved)) {
        return apply(saved);
      }
    }
    return apply(fallback);
  }

  function applyDefault(defaultTheme) {
    if (defaultTheme && typeof defaultTheme === 'object') {
      return configurePolicy(defaultTheme);
    }
    if (!hasSavedPreference() && (defaultTheme === 'light' || defaultTheme === 'dark' || defaultTheme === 'system')) {
      return apply(defaultTheme);
    }
    const current = coerceAllowed(readSaved());
    syncThemeSelectControl(current);
    notify(current);
    return current;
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
      syncThemeSelectControl(coerceAllowed(readSaved()));
      sel.addEventListener('change', () => {
        const applied = apply(sel.value);
        save(applied);
      });
    }
    if (window.matchMedia) {
      const mq = window.matchMedia('(prefers-color-scheme: dark)');
      const onMediaChange = () => {
        if (!root.hasAttribute('data-theme') && policy.allowedThemes.includes('system') && !policy.lockTheme) {
          apply('system');
        }
      };
      if (mq.addEventListener) mq.addEventListener('change', onMediaChange);
      else if (mq.addListener) mq.addListener(onMediaChange);
    }
  });

  window.ShaftTheme = { apply, applyDefault, configurePolicy, readSaved, effectiveMode, onChange };
})();
