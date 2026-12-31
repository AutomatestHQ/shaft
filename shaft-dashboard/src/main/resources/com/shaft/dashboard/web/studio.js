(() => {
  const D = window.ShaftDash;
  const { state, apiGet, apiPost, esc, showToast, openModal } = D;

  let selectedPropFile = '';

  async function refreshPropertiesStudio() {
    try {
      const data = await apiGet('/api/properties');
      state.propertiesStudio = data;
      const files = data.files || [];
      if (!selectedPropFile && files.length > 0) {
        selectedPropFile = files[0].file;
      }
      renderPropertiesStudio();
    } catch (e) {
      const list = document.getElementById('prop-studio-rows');
      if (list) list.innerHTML = `<div class="warn-box">${esc(e.message)}</div>`;
    }
  }

  function renderPropertiesStudio() {
    const data = state.propertiesStudio;
    const sel = document.getElementById('prop-studio-file');
    const rowsEl = document.getElementById('prop-studio-rows');
    if (!data || !sel || !rowsEl) return;

    const files = data.files || [];
    sel.innerHTML = files.map(f =>
      `<option value="${esc(f.file)}" ${f.file === selectedPropFile ? 'selected' : ''}>${esc(f.file)}${f.profile ? ` (${esc(f.profile)})` : ''}</option>`
    ).join('') || '<option value="">No tracked property files found</option>';

    const current = files.find(f => f.file === selectedPropFile) || files[0];
    if (!current) {
      rowsEl.innerHTML = '<div class="muted">No tracked SHAFT property files found under src/main/resources/properties/ or src/test/resources/properties/.</div>';
      return;
    }
    selectedPropFile = current.file;
    const filter = (document.getElementById('prop-studio-search')?.value || '').trim().toLowerCase();
    const entries = (current.entries || []).filter(e =>
      !filter || e.key.toLowerCase().includes(filter) || (e.value || '').toLowerCase().includes(filter) || (e.comment || '').toLowerCase().includes(filter)
    );

    rowsEl.innerHTML = `
      <div class="table-wrap"><table class="data-table">
        <thead><tr><th>Key</th><th>Value</th><th>Action</th></tr></thead>
        <tbody>${entries.map((e, idx) => `<tr>
          <td><code>${esc(e.key)}</code>${e.comment ? `<div class="muted">${esc(e.comment)}</div>` : ''}</td>
          <td><input type="text" class="input-sm" id="prop-val-${idx}" value="${esc(e.value)}" style="width:100%;"></td>
          <td><button type="button" class="btn btn-secondary btn-xs" data-save-prop="${idx}" data-prop-key="${esc(e.key)}">Save</button></td>
        </tr>`).join('') || '<tr><td colspan="3" class="muted">No matching property entries.</td></tr>'}</tbody>
      </table></div>
    `;

    rowsEl.querySelectorAll('[data-save-prop]').forEach(btn => {
      btn.addEventListener('click', async () => {
        const key = btn.dataset.propKey;
        const val = document.getElementById(`prop-val-${btn.dataset.saveProp}`)?.value ?? '';
        await savePropertyUpdate(current.file, { [key]: val });
      });
    });
  }

  async function savePropertyUpdate(file, updates) {
    try {
      await apiPost('/api/properties', { file, updates });
      showToast(`Saved ${Object.keys(updates).join(', ')} to ${file}`);
      await refreshPropertiesStudio();
    } catch (e) {
      showToast(`Properties Studio: ${e.message}`);
    }
  }

  async function openEmailReportModal() {
    let status = { configured: false, host: '', port: 587, tlsMode: 'starttls', from: '' };
    try {
      status = await apiGet('/api/results/email/status');
    } catch (_) { /* ignore */ }

    const pillClass = status.configured ? 'badge-ok' : 'badge-warn';
    const pillText = status.configured
      ? `SMTP Ready (${status.tlsMode.toUpperCase()} · ${status.host}:${status.port})`
      : 'SMTP Unconfigured (mailto: fallback active)';

    openModal('Email Branded Allure Report', `
      <div style="margin-bottom:10px;"><span class="badge ${pillClass}">${esc(pillText)}</span></div>
      <div class="form-row-2">
        <label class="field"><span>Recipient Email (To)</span><input id="email-to" type="text" placeholder="qa-team@example.com" value="${esc(status.defaultTo || '')}"></label>
        <label class="field"><span>Subject</span><input id="email-subject" type="text" value="SHAFT Test Execution Report"></label>
      </div>
      <label class="field"><span>Note (Optional)</span><input id="email-note" type="text" placeholder="Nightly regression summary attached."></label>
      <label class="checkbox-inline" style="margin-bottom:12px;">
        <input id="email-attach-zip" type="checkbox" checked> Attach branded single-file Allure HTML zip (&le; 15 MB)
      </label>
      <div class="btn-group">
        <button type="button" id="btn-email-preview" class="btn btn-secondary btn-sm">Preview (Dry Run)</button>
        <button type="button" id="btn-email-send" class="btn btn-primary btn-sm">Send Email</button>
        <a id="email-mailto-link" class="btn btn-secondary btn-sm hidden" href="#">Open in Mail Client (mailto:)</a>
      </div>
      <div id="email-result-box" style="margin-top:12px;"></div>
    `);

    const runEmail = async dryRun => {
      const payload = {
        to: document.getElementById('email-to')?.value || '',
        subject: document.getElementById('email-subject')?.value || '',
        note: document.getElementById('email-note')?.value || '',
        archive: state.selectedArchive || '',
        attachAllureZip: Boolean(document.getElementById('email-attach-zip')?.checked),
        dryRun
      };
      const out = document.getElementById('email-result-box');
      try {
        const res = await apiPost('/api/results/email', payload);
        const mailto = document.getElementById('email-mailto-link');
        if (mailto && res.mailtoUrl) {
          mailto.href = res.mailtoUrl;
          mailto.classList.remove('hidden');
        }
        if (res.sent) {
          out.innerHTML = `<div class="info-banner">Email delivered via ${esc(res.tlsMode)} to ${esc((res.to || []).join(', '))}.</div>`;
        } else {
          out.innerHTML = `<div class="info-banner">${esc(res.message || 'Dry-run preview generated.')}</div><pre class="code-box">${esc(res.previewBody || '')}</pre>`;
        }
      } catch (e) {
        out.innerHTML = `<div class="warn-box">${esc(e.message)}</div>`;
      }
    };

    document.getElementById('btn-email-preview')?.addEventListener('click', () => runEmail(true));
    document.getElementById('btn-email-send')?.addEventListener('click', () => runEmail(false));
  }

  function openWebhookModal() {
    openModal('Webhook Notification Test', `
      <div class="form-row-2">
        <label class="field"><span>Provider</span>
          <select id="wh-provider">
            <option value="auto">Auto-Detect</option>
            <option value="slack">Slack</option>
            <option value="teams">Microsoft Teams</option>
            <option value="discord">Discord</option>
            <option value="json">Generic JSON</option>
          </select>
        </label>
        <label class="field"><span>Webhook URL (optional if in SecretsStore)</span><input id="wh-url" type="text" placeholder="https://hooks.slack.com/services/..."></label>
      </div>
      <label class="field"><span>Custom Message (Optional)</span><input id="wh-msg" type="text" placeholder="SHAFT execution update"></label>
      <label class="checkbox-inline" style="margin-bottom:12px;">
        <input id="wh-failure-only" type="checkbox"> Only trigger when run has failures
      </label>
      <div class="btn-group">
        <button type="button" id="btn-wh-dry" class="btn btn-secondary btn-sm">Preview Payload</button>
        <button type="button" id="btn-wh-send" class="btn btn-primary btn-sm">Send Test Notification</button>
      </div>
      <div id="wh-result-box" style="margin-top:12px;"></div>
    `);

    const runWh = async dryRun => {
      const out = document.getElementById('wh-result-box');
      try {
        const res = await apiPost('/api/notifications/webhook/test', {
          provider: document.getElementById('wh-provider')?.value || 'auto',
          url: document.getElementById('wh-url')?.value || '',
          message: document.getElementById('wh-msg')?.value || '',
          failureOnly: Boolean(document.getElementById('wh-failure-only')?.checked),
          dryRun
        });
        out.innerHTML = `<pre class="code-box">${esc(JSON.stringify(res, null, 2))}</pre>`;
      } catch (e) {
        out.innerHTML = `<div class="warn-box">${esc(e.message)}</div>`;
      }
    };
    document.getElementById('btn-wh-dry')?.addEventListener('click', () => runWh(true));
    document.getElementById('btn-wh-send')?.addEventListener('click', () => runWh(false));
  }

  async function refreshServicesStatus() {
    try {
      const res = await D.getServicesStatus?.();
      if (res && Array.isArray(res.services)) {
        state.services = res.services;
      }
      renderServicesPanel();
      D.renderRunnerReadiness?.();
    } catch (e) {
      showToast('Services status: ' + e.message);
    }
  }

  function renderServicesPanel() {
    const card = document.getElementById('services-card');
    const list = document.getElementById('services-status-list');
    if (!card || !list) return;
    const services = Array.isArray(state.services) && state.services.length > 0
      ? state.services
      : (state.config?.services || []);
    if (services.length === 0) {
      card.classList.add('hidden');
      list.innerHTML = '';
      return;
    }
    card.classList.remove('hidden');
    list.innerHTML = services.map(s => {
      const running = Boolean(s.running);
      const portText = s.tcpPort ? `Port :${esc(s.tcpPort)}` : 'Process';
      const canStart = s.hasStartCommand !== false;
      const canStop = s.hasStopCommand !== false;
      return `<div class="check-item" data-service-row="${esc(s.id)}">
        <div>
          <div class="check-item-title">${esc(s.label || s.id)}</div>
          <div class="check-item-detail"><code>${esc(s.id)}</code> · ${portText}</div>
        </div>
        <div class="btn-group">
          <span class="badge ${running ? 'badge-ok' : 'badge-warn'}">${running ? 'Running' : 'Stopped'}</span>
          ${canStart ? `<button type="button" class="btn btn-primary btn-xs" data-svc-start="${esc(s.id)}" ${running ? 'disabled' : ''}>Start</button>` : ''}
          ${canStop ? `<button type="button" class="btn btn-secondary btn-xs" data-svc-stop="${esc(s.id)}" ${!running ? 'disabled' : ''}>Stop</button>` : ''}
        </div>
      </div>`;
    }).join('');
    list.querySelectorAll('[data-svc-start]').forEach(btn => {
      btn.addEventListener('click', () => triggerStudioSetupAction({ action: 'service-start', serviceId: btn.dataset.svcStart }, btn));
    });
    list.querySelectorAll('[data-svc-stop]').forEach(btn => {
      btn.addEventListener('click', () => triggerStudioSetupAction({ action: 'service-stop', serviceId: btn.dataset.svcStop }, btn));
    });
  }

  function renderStudioQuickActions() {
    const wrap = document.getElementById('studio-quick-actions');
    if (!wrap) return;
    const cfg = state.config || {};
    const hostOs = (state.system?.host?.osFamily || '').toLowerCase();
    const hooks = Array.isArray(cfg.hooks) ? cfg.hooks : [];
    const mobile = cfg.mobile || null;
    const buttons = [];

    hooks.forEach(h => {
      const id = h.id || '';
      if (!id) return;
      buttons.push(`<button type="button" class="btn btn-secondary btn-xs" data-run-hook="${esc(id)}">Run Hook: ${esc(h.label || id)}</button>`);
    });

    if (mobile && typeof mobile === 'object') {
      if (mobile.canBuildAndroid || mobile.android || mobile.androidBuild) {
        buttons.push('<button type="button" class="btn btn-secondary btn-xs" data-build-mobile="android">Build Android App</button>');
      }
      if (mobile.canBuildIos || mobile.ios || mobile.iosBuild || (Array.isArray(mobile.iosBuildSchemes) && mobile.iosBuildSchemes.length > 0)) {
        const schemes = Array.isArray(mobile.iosBuildSchemes) ? mobile.iosBuildSchemes : [];
        const scheme = schemes[0] || mobile.scheme || '';
        const label = scheme ? `Build iOS App (${scheme})` : 'Build iOS App';
        buttons.push(`<button type="button" class="btn btn-secondary btn-xs" data-build-mobile="ios" data-mobile-scheme="${esc(scheme)}">${esc(label)}</button>`);
      }
    }

    if (hostOs === 'macos') {
      buttons.push('<button type="button" class="btn btn-danger btn-xs" id="btn-reset-host-proxy">Reset macOS Host Proxy</button>');
    }

    if (buttons.length === 0) {
      wrap.classList.add('hidden');
      wrap.innerHTML = '';
      return;
    }
    wrap.classList.remove('hidden');
    wrap.innerHTML = buttons.join('');

    wrap.querySelectorAll('[data-run-hook]').forEach(btn => {
      btn.addEventListener('click', () => triggerStudioSetupAction({ action: 'run-hook', hookId: btn.dataset.runHook }, btn));
    });
    wrap.querySelectorAll('[data-build-mobile]').forEach(btn => {
      btn.addEventListener('click', () => {
        const payload = { action: 'build-mobile-app', platform: btn.dataset.buildMobile };
        if (btn.dataset.mobileScheme) payload.scheme = btn.dataset.mobileScheme;
        triggerStudioSetupAction(payload, btn);
      });
    });
    document.getElementById('btn-reset-host-proxy')?.addEventListener('click', btnEv => {
      const confirmation = window.prompt(
        'This will reset macOS network proxy settings on active interfaces. Type RESET to confirm:',
        ''
      );
      if (confirmation !== 'RESET') {
        showToast('Host proxy reset cancelled (exact RESET required).');
        return;
      }
      triggerStudioSetupAction({ action: 'reset-host-proxy', confirm: 'RESET' }, btnEv.currentTarget);
    });
  }

  async function triggerStudioSetupAction(payload, btn) {
    await D.runCaliberAsyncAction?.(btn, {
      pendingLabel: 'Running...',
      successLabel: 'Started',
      action: async () => {
        const res = await apiPost('/api/setup/action', payload);
        showToast(res.message || `Started ${payload.action}`);
        D.pollLiveProgress?.();
        if (payload.action === 'service-start' || payload.action === 'service-stop') {
          setTimeout(() => refreshServicesStatus(), 1200);
        }
        return res;
      }
    });
  }

  function renderSecretPickers() {
    const sec = state.secrets || { keys: [], sessionTokens: [] };
    const keySel = document.getElementById('secret-key-select');
    if (keySel) {
      const prev = keySel.value;
      const grouped = new Map();
      (sec.keys || []).forEach(k => {
        const cat = k.category || 'General';
        if (!grouped.has(cat)) grouped.set(cat, []);
        grouped.get(cat).push(k);
      });
      const parts = ['<option value="">Custom key (type below)</option>'];
      grouped.forEach((items, cat) => {
        const opts = items.map(k => {
          const lbl = k.label ? `${k.label} (${k.key})` : k.key;
          const status = k.configured ? ' [configured]' : ' [unset]';
          return `<option value="${esc(k.key)}">${esc(lbl + status)}</option>`;
        }).join('');
        parts.push(`<optgroup label="${esc(cat)}">${opts}</optgroup>`);
      });
      keySel.innerHTML = parts.join('');
      if (prev) keySel.value = prev;
    }

    const sessSel = document.getElementById('session-file-select');
    if (sessSel) {
      const prev = sessSel.value;
      const tokens = sec.sessionTokens || [];
      sessSel.innerHTML = ['<option value="">Custom session JSON path (type below)</option>',
        ...tokens.map(t => {
          const fld = t.field || t.key || 'token';
          const st = t.expired ? 'Expired' : `${t.remainingMinutes}m left`;
          return `<option value="${esc(t.file)}" data-field="${esc(fld)}">${esc(t.file)} (${esc(fld)} · ${esc(st)})</option>`;
        })].join('');
      if (prev) sessSel.value = prev;
    }
  }

  function renderStudioEnvironment() {
    renderServicesPanel();
    renderStudioQuickActions();
    renderSecretPickers();
  }

  document.getElementById('btn-refresh-services')?.addEventListener('click', () => refreshServicesStatus());
  document.getElementById('secret-key-select')?.addEventListener('change', e => {
    const keyInput = document.getElementById('secret-key-input');
    if (keyInput && e.target.value) {
      keyInput.value = e.target.value;
    }
  });
  document.getElementById('session-file-select')?.addEventListener('change', e => {
    const fileInput = document.getElementById('session-file-input');
    const opt = e.target.selectedOptions?.[0];
    if (fileInput && e.target.value) {
      fileInput.value = e.target.value;
      fileInput.dataset.field = opt?.dataset?.field || '';
    }
  });

  document.getElementById('prop-studio-file')?.addEventListener('change', e => {
    selectedPropFile = e.target.value;
    renderPropertiesStudio();
  });
  document.getElementById('prop-studio-search')?.addEventListener('input', renderPropertiesStudio);
  document.getElementById('btn-prop-add')?.addEventListener('click', async () => {
    const file = document.getElementById('prop-studio-file')?.value || selectedPropFile;
    const key = (document.getElementById('prop-new-key')?.value || '').trim();
    const val = document.getElementById('prop-new-val')?.value || '';
    if (!file || !key) {
      showToast('Select a property file and enter a key name');
      return;
    }
    await savePropertyUpdate(file, { [key]: val });
  });
  document.getElementById('btn-open-email-modal')?.addEventListener('click', openEmailReportModal);
  document.getElementById('btn-open-webhook-modal')?.addEventListener('click', openWebhookModal);

  Object.assign(D, {
    refreshPropertiesStudio,
    renderPropertiesStudio,
    openEmailReportModal,
    openWebhookModal,
    refreshServicesStatus,
    renderServicesPanel,
    renderSecretPickers,
    renderStudioEnvironment
  });
})();
