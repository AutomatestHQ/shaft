(() => {
  const STORAGE_KEY = 'shaft-dashboard-theme';
  const root = document.documentElement;

  function normalize(mode) {
    return (mode === 'light' || mode === 'dark') ? mode : 'system';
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
    return valid;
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
      const onChange = () => {
        if (!root.hasAttribute('data-theme')) {
          apply('system');
        }
      };
      if (mq.addEventListener) mq.addEventListener('change', onChange);
      else if (mq.addListener) mq.addListener(onChange);
    }
  });

  window.ShaftTheme = { apply, readSaved };
})();
