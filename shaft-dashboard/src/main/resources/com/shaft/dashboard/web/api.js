(() => {
  const token = document.querySelector('meta[name="shaft-token"]')?.getAttribute('content') || '';
  const authMode = document.querySelector('meta[name="shaft-auth-mode"]')?.getAttribute('content') || 'loopback';

  const state = {
    authMode,
    authHeader: sessionStorage.getItem('shaftDashAuth') || '',
    authStatus: null,
    workspaces: null,
    config: null,
    catalog: null,
    catalogFetchedAt: 0,
    system: null,
    secrets: null,
    services: [],
    setupGuide: null,
    cloudApps: null,
    results: null,
    archives: [],
    archiveTrend: null,
    selectedArchive: '',
    resultsPage: 1,
    resultsPageSize: 50,
    batchMode: false,
    matrixMode: false,
    selectedBatchItems: [],
    selectedGroups: [],
    liveProgress: null,
    schedules: null,
    lastLogSeq: 0,
    logLines: [],
    eventSource: null,
    sseBackoffMs: 1000,
    lastPreview: null,
    hudMinimized: false,
    hudDismissed: false,
    dismissedHealthSignature: '',
    activityCount: 0,
    branches: [],
    pipelinePlatformFilter: 'all',
    resultsShowAll: false
  };

  function authHeaders(extra = {}) {
    const headers = { ...extra };
    if (state.authHeader) {
      headers['Authorization'] = state.authHeader;
    }
    return headers;
  }

  async function apiGet(path) {
    const res = await fetch(path, { headers: authHeaders() });
    if (res.status === 401) {
      window.ShaftDash?.openAuthModal?.();
      throw new Error(`${path}: Unauthorized (HTTP 401)`);
    }
    if (!res.ok) {
      let msg = `${path}: HTTP ${res.status}`;
      try { const d = await res.json(); if (d.error) msg = d.error; } catch (_) {}
      throw new Error(msg);
    }
    return res.json();
  }

  async function apiPost(path, body) {
    const res = await fetch(path, {
      method: 'POST',
      headers: authHeaders({
        'Content-Type': 'application/json',
        'X-SHAFT-Token': token
      }),
      body: JSON.stringify(body || {})
    });
    if (res.status === 401) {
      window.ShaftDash?.openAuthModal?.();
    }
    const data = await res.json();
    if (!res.ok) {
      throw new Error(data.error || `HTTP ${res.status}`);
    }
    return data;
  }

  function getServicesStatus() {
    return apiGet('/api/services/status');
  }

  function getBranches(repo) {
    const query = repo ? `?repo=${encodeURIComponent(repo)}` : '';
    return apiGet(`/api/branches${query}`);
  }

  function esc(v) {
    return String(v ?? '').replace(/[&<>"']/g, c => ({
      '&': '&amp;',
      '<': '&lt;',
      '>': '&gt;',
      '"': '&quot;',
      "'": '&#39;'
    }[c]));
  }

  function showToast(msg) {
    const el = document.getElementById('toast-banner');
    if (!el) return;
    el.textContent = msg;
    el.classList.remove('hidden');
    clearTimeout(showToast._timer);
    showToast._timer = setTimeout(() => el.classList.add('hidden'), 4200);
  }

  function formatElapsed(sec) {
    const s = Math.max(0, Math.floor(sec || 0));
    const m = Math.floor(s / 60);
    const rem = s % 60;
    const h = Math.floor(m / 60);
    if (h > 0) return `${h}h ${String(m % 60).padStart(2, '0')}m ${String(rem).padStart(2, '0')}s`;
    return `${String(m).padStart(2, '0')}:${String(rem).padStart(2, '0')}`;
  }

  function switchTab(tabKey) {
    document.querySelectorAll('.nav-tab').forEach(b => {
      const active = b.dataset.tab === tabKey;
      b.classList.toggle('active', active);
      b.setAttribute('aria-selected', String(active));
    });
    document.querySelectorAll('.tab-panel').forEach(p => {
      p.classList.toggle('active', p.id === `tab-${tabKey}`);
    });
    if ((tabKey === 'runner' || tabKey === 'overview') && Date.now() - state.catalogFetchedAt > 2500) {
      window.ShaftDash?.refreshCatalog?.({ silent: true }).catch(() => {});
    }
  }

  let lastModalTrigger = null;

  function openModal(title, html) {
    const backdrop = document.getElementById('modal-backdrop');
    if (backdrop && backdrop.classList.contains('hidden')) {
      lastModalTrigger = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    }
    document.getElementById('modal-title').textContent = title;
    document.getElementById('modal-body').innerHTML = html;
    backdrop.classList.remove('hidden');
    document.getElementById('modal-close')?.focus();
  }

  function closeModal() {
    const backdrop = document.getElementById('modal-backdrop');
    if (backdrop && !backdrop.classList.contains('hidden')) {
      backdrop.classList.add('hidden');
      if (lastModalTrigger && document.contains(lastModalTrigger)) {
        lastModalTrigger.focus();
      }
      lastModalTrigger = null;
    }
  }

  function beginActivity(label) {
    state.activityCount = (state.activityCount || 0) + 1;
    const bar = document.getElementById('global-activity-bar');
    const txt = document.getElementById('global-activity-text');
    if (bar && txt) {
      txt.textContent = label || 'Working...';
      bar.classList.remove('hidden');
    }
    const sync = document.getElementById('pill-auto-sync');
    if (sync) {
      sync.classList.add('is-syncing');
      sync.textContent = 'Syncing...';
    }
  }

  function endActivity() {
    state.activityCount = Math.max(0, (state.activityCount || 0) - 1);
    if (state.activityCount === 0) {
      document.getElementById('global-activity-bar')?.classList.add('hidden');
      const sync = document.getElementById('pill-auto-sync');
      if (sync) {
        sync.classList.remove('is-syncing');
        sync.textContent = 'Live';
      }
    }
  }

  async function withActivity(label, fn) {
    beginActivity(label);
    try {
      return await fn();
    } finally {
      endActivity();
    }
  }

  function setButtonBusy(btn, busy, busyLabel) {
    if (!btn) return;
    if (busy) {
      btn.dataset.origLabel = btn.textContent;
      btn.disabled = true;
      btn.classList.add('is-busy');
      if (busyLabel) btn.textContent = busyLabel;
    } else {
      btn.disabled = false;
      btn.classList.remove('is-busy');
      if (btn.dataset.origLabel) {
        btn.textContent = btn.dataset.origLabel;
        delete btn.dataset.origLabel;
      }
    }
  }

  async function runCaliberAsyncAction(btn, { pendingLabel = 'Working...', successLabel = 'Done', action } = {}) {
    if (typeof action !== 'function') return undefined;
    if (!btn) return action();
    if (btn.dataset.caliberPending === '1') return undefined;

    const origLabel = btn.dataset.caliberOrigLabel || btn.textContent;
    btn.dataset.caliberOrigLabel = origLabel;
    btn.dataset.caliberPending = '1';

    const reducedMotion = Boolean(window.matchMedia?.('(prefers-reduced-motion: reduce)')?.matches);
    const rect = btn.getBoundingClientRect();
    const lockedWidth = rect.width > 0 ? `${rect.width}px` : '';
    const prevInlineSize = btn.style.inlineSize;
    const prevTransform = btn.style.transform;
    if (lockedWidth) {
      btn.style.inlineSize = lockedWidth;
    }

    // Phase 1: Tap feedback (scale 0.97, 0ms under reduced motion) -> Phase 2: Pending lock + OpticalIconSwap (180ms)
    btn.classList.remove('is-confirmed', 'caliber-confirm-pulse');
    btn.dataset.caliberState = 'pending';
    if (!reducedMotion) {
      btn.style.transform = prevTransform ? `${prevTransform} scale(0.97)` : 'scale(0.97)';
      requestAnimationFrame(() => { btn.style.transform = prevTransform; });
    }
    btn.disabled = true;
    btn.setAttribute('aria-busy', 'true');
    btn.classList.add('is-pending', 'caliber-optical-icon-swap');
    btn.textContent = pendingLabel;

    try {
      const result = await action();
      // Phase 3: Settled ConfirmPulse (220ms, 0ms under reduced motion)
      btn.classList.remove('is-pending', 'caliber-optical-icon-swap');
      btn.removeAttribute('aria-busy');
      btn.dataset.caliberState = 'confirmed';
      btn.textContent = successLabel;
      btn.classList.add('is-confirmed', 'caliber-confirm-pulse');
      // Phase 4: Reset to idle with zero CLS
      btn._caliberResetTimer = setTimeout(() => {
        btn.classList.remove('is-confirmed', 'caliber-confirm-pulse');
        btn.dataset.caliberState = 'idle';
        btn.textContent = origLabel;
        btn.style.inlineSize = prevInlineSize;
        btn.disabled = false;
        delete btn.dataset.caliberPending;
        delete btn.dataset.caliberOrigLabel;
        btn._caliberResetTimer = null;
      }, reducedMotion ? 120 : 1200);
      return result;
    } catch (err) {
      btn.classList.remove('is-pending', 'caliber-optical-icon-swap', 'is-confirmed', 'caliber-confirm-pulse');
      btn.removeAttribute('aria-busy');
      btn.dataset.caliberState = 'error';
      btn.textContent = origLabel;
      btn.style.inlineSize = prevInlineSize;
      btn.disabled = false;
      delete btn.dataset.caliberPending;
      delete btn.dataset.caliberOrigLabel;
      showToast(err?.message || 'Action failed');
      return undefined;
    }
  }

  document.getElementById('modal-close')?.addEventListener('click', closeModal);
  document.getElementById('modal-backdrop')?.addEventListener('click', e => {
    if (e.target.id === 'modal-backdrop') closeModal();
  });
  document.addEventListener('keydown', e => {
    if (e.key === 'Escape') {
      const lb = document.querySelector('.lightbox-overlay');
      if (lb) {
        lb.remove();
        return;
      }
      closeModal();
    }
  });

  window.ShaftDash = {
    token,
    authMode,
    state,
    authHeaders,
    apiGet,
    apiPost,
    getServicesStatus,
    getBranches,
    esc,
    showToast,
    formatElapsed,
    switchTab,
    openModal,
    closeModal,
    beginActivity,
    endActivity,
    withActivity,
    setButtonBusy,
    runCaliberAsyncAction
  };
})();
