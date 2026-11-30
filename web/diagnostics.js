// Diagnostics & OS Commands drawer tabs (ES6 module)

function formatLocalIsoTimestamp(isoUtc) {
  if (!isoUtc) return '';
  const date = new Date(isoUtc);
  if (Number.isNaN(date.getTime())) return isoUtc;
  const pad = (n, len = 2) => String(n).padStart(len, '0');
  const offsetMin = -date.getTimezoneOffset();
  const sign = offsetMin >= 0 ? '+' : '-';
  const absMin = Math.abs(offsetMin);
  const offH = pad(Math.floor(absMin / 60));
  const offM = pad(absMin % 60);
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}.${pad(date.getMilliseconds(), 3)}${sign}${offH}:${offM}`;
}

export function initDiagnosticsDrawer({ copyTextToClipboard }) {
  const tabButtons = Array.from(document.querySelectorAll('[data-history-tab]'));
  const paneCli = document.getElementById('pane-cli-history');
  const paneCommands = document.getElementById('pane-os-commands');
  const paneDiagnostics = document.getElementById('pane-diagnostics');
  const cliActions = document.getElementById('cli-history-tab-actions');
  const cmdActions = document.getElementById('diag-commands-actions');
  const logActions = document.getElementById('diag-logs-actions');

  const chkProbes = document.getElementById('chk-diag-probes');
  const selShell = document.getElementById('sel-diag-shell');
  const btnCmdRefresh = document.getElementById('btn-diag-commands-refresh');
  const cmdList = document.getElementById('diag-commands-list');
  const cmdEmpty = document.getElementById('diag-commands-empty');

  const selCategory = document.getElementById('sel-diag-category');
  const btnLogsRefresh = document.getElementById('btn-diag-logs-refresh');
  const logsList = document.getElementById('diag-logs-list');
  const logsEmpty = document.getElementById('diag-logs-empty');

  if (!paneCli || !paneCommands || !paneDiagnostics) {
    return { onOpen: () => {} };
  }

  let activeTab = 'cli';
  let lastCommands = [];
  let shellInitialized = false;

  async function fetchDiagnostics(params) {
    const qs = new URLSearchParams(params);
    const resp = await fetch(`/api/diagnostics?${qs.toString()}`);
    const payload = await resp.json();
    if (!resp.ok || !payload.ok) {
      throw new Error(payload?.error?.message || `HTTP ${resp.status}`);
    }
    return payload.data;
  }

  function renderCommands() {
    const dialect = selShell.value || 'powershell';
    cmdList.innerHTML = '';
    cmdEmpty.hidden = lastCommands.length > 0;
    for (const ev of lastCommands) {
      const li = document.createElement('li');
      li.className = 'cli-history-item diag-cmd-item';

      const meta = document.createElement('div');
      meta.className = 'diag-meta';
      const ts = document.createElement('span');
      ts.className = 'cli-history-time mono';
      ts.textContent = formatLocalIsoTimestamp(ev.ts);
      meta.appendChild(ts);

      const badge = document.createElement('span');
      badge.className = 'diag-badge mono';
      badge.textContent = ev.kind || 'workload';
      meta.appendChild(badge);

      if (ev.target) {
        const tgt = document.createElement('span');
        tgt.className = 'diag-target mono';
        tgt.textContent = ev.target;
        meta.appendChild(tgt);
      }

      const stats = [];
      if (ev.pid != null) stats.push(`pid=${ev.pid}`);
      if (ev.exitCode != null) stats.push(`exit=${ev.exitCode}`);
      if (ev.durationMs != null) stats.push(`${ev.durationMs}ms`);
      if (stats.length > 0) {
        const st = document.createElement('span');
        st.className = 'muted mono';
        st.textContent = stats.join(' ');
        meta.appendChild(st);
      }

      const snippetText = ev[dialect] || ev.raw || (ev.argv || []).join(' ');
      const copyBtn = document.createElement('button');
      copyBtn.type = 'button';
      copyBtn.className = 'btn btn-secondary btn-sm cli-history-copy';
      copyBtn.textContent = 'Copy';
      copyBtn.addEventListener('click', () => copyTextToClipboard(snippetText, copyBtn, 'Copy'));
      meta.appendChild(copyBtn);

      const code = document.createElement('code');
      code.className = 'cli-history-cmd mono';
      code.textContent = snippetText;

      li.appendChild(meta);
      li.appendChild(code);
      cmdList.appendChild(li);
    }
  }

  async function loadCommands() {
    try {
      const data = await fetchDiagnostics({
        kind: 'commands',
        includeProbes: chkProbes.checked ? 'true' : 'false',
        limit: '200',
      });
      if (!shellInitialized && data.defaultShell) {
        selShell.value = data.defaultShell;
        shellInitialized = true;
      }
      lastCommands = data.events || [];
      renderCommands();
    } catch {
      lastCommands = [];
      renderCommands();
    }
  }

  async function loadDiagnostics() {
    try {
      const params = { kind: 'all', limit: '200' };
      if (selCategory.value) {
        params.category = selCategory.value;
      }
      const data = await fetchDiagnostics(params);
      const events = data.events || [];
      logsList.innerHTML = '';
      logsEmpty.hidden = events.length > 0;
      for (const ev of events) {
        const li = document.createElement('li');
        li.className = 'cli-history-item';

        const ts = document.createElement('span');
        ts.className = 'cli-history-time mono';
        ts.textContent = formatLocalIsoTimestamp(ev.ts);

        const cat = document.createElement('span');
        cat.className = 'diag-badge mono';
        cat.textContent = ev.category || 'diag';

        const text = document.createElement('code');
        text.className = 'cli-history-cmd mono';
        const targetPrefix = ev.target ? `${ev.target}: ` : '';
        if (ev.type === 'command') {
          text.textContent = `${targetPrefix}[${ev.kind}] ${(ev.argv || []).join(' ')}`;
        } else if (ev.type === 'http') {
          text.textContent = `${targetPrefix}${ev.method} ${ev.url} -> ${ev.statusCode ?? 'ERR'} (${ev.durationMs}ms)`;
        } else if (ev.type === 'session_started') {
          text.textContent = `${ev.modality} start: ${ev.invocation}`;
        } else if (ev.type === 'session_finished') {
          text.textContent = `${ev.modality} finish: ${ev.invocation} -> ${ev.statusCode} (${ev.durationMs}ms)`;
        } else {
          const detailPairs = ev.details && typeof ev.details === 'object'
            ? Object.entries(/** @type {!Object} */ (ev.details)).map(([k, v]) => `${k}=${v}`).join(', ')
            : '';
          text.textContent = `${targetPrefix}${ev.message || ''}${detailPairs ? ` (${detailPairs})` : ''}`;
        }

        li.appendChild(ts);
        li.appendChild(cat);
        li.appendChild(text);
        logsList.appendChild(li);
      }
    } catch {
      logsList.innerHTML = '';
      logsEmpty.hidden = false;
    }
  }

  function setActiveTab(tab) {
    activeTab = tab;
    for (const btn of tabButtons) {
      const isSelected = btn.dataset.historyTab === tab;
      btn.classList.toggle('active', isSelected);
      btn.setAttribute('aria-selected', String(isSelected));
    }
    paneCli.hidden = tab !== 'cli';
    paneCommands.hidden = tab !== 'commands';
    paneDiagnostics.hidden = tab !== 'diagnostics';
    cliActions.hidden = tab !== 'cli';
    cmdActions.hidden = tab !== 'commands';
    logActions.hidden = tab !== 'diagnostics';

    if (tab === 'commands') {
      loadCommands();
    } else if (tab === 'diagnostics') {
      loadDiagnostics();
    }
  }

  for (const btn of tabButtons) {
    btn.addEventListener('click', () => setActiveTab(btn.dataset.historyTab));
  }
  chkProbes.addEventListener('change', loadCommands);
  selShell.addEventListener('change', renderCommands);
  btnCmdRefresh.addEventListener('click', loadCommands);
  selCategory.addEventListener('change', loadDiagnostics);
  btnLogsRefresh.addEventListener('click', loadDiagnostics);

  return {
    onOpen() {
      if (activeTab === 'commands') {
        loadCommands();
      } else if (activeTab === 'diagnostics') {
        loadDiagnostics();
      }
    },
  };
}
