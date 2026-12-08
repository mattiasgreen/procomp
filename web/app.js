import {
  ApiError,
  buildService,
  buildServices,
  cancelBuild,
  cancelBuilds,
  deleteProfile,
  fetchGatewayLogs,
  fetchGitBranches,
  fetchGitStatus,
  fetchInspect,
  fetchOperations,
  fetchServiceLogs,
  fetchStatus,
  gcServices,
  gitCancel,
  gitClone,
  gitFetch,
  gitPull,
  gitStash,
  gitSwitch,
  installGitHooks,
  reconcileGateway,
  restartGateway,
  saveProfile,
  startGateway,
  stopGateway,
  stopServices,
  streamGatewayLogs,
  streamRestartServices,
  streamServiceLogs,
  streamStartServices,
  updateRoutes,
  useProfile,
} from './api.js';

import { initDiagnosticsDrawer } from './diagnostics.js';

const DEFAULT_POLL_INTERVAL_MS = 5000;
const OPERATIONS_POLL_INTERVAL_MS = 800;
const INITIAL_LOG_LINES = 200;
const OLDER_LOG_PAGE_LINES = 200;
const MAX_LOG_LINES = 5000;
const MAX_PAUSED_LOG_LINES = 50000;
const AUTOSCROLL_REENGAGE_THRESHOLD_PX = 8;
const LOAD_OLDER_TOP_THRESHOLD_PX = 48;
const MAX_CLI_HISTORY = 500;
const STORAGE_KEY_AUTO_RECONCILE = 'procomp.gatewayAutoReconcile';
const STORAGE_KEY_AUTO_REFRESH = 'procomp.autoRefresh';
const STORAGE_KEY_REFRESH_INTERVAL = 'procomp.refreshIntervalMs';

const state = {
  estate: null,
  profiles: [],
  configPath: '',
  buildInfo: null,
  gatewayAutoReconcile: true,
  autoRefresh: true,
  refreshIntervalMs: DEFAULT_POLL_INTERVAL_MS,
  view: 'services',
  servicesFilter: {
    query: '',
    localOnly: false,
  },
  selectedServices: new Set(),
  inFlightCells: new Map(),
  activeOperations: {
    builds: new Set(),
    git: new Set(),
    processes: new Set(),
  },
  operationsWatcherTimer: null,
  operationsWatcherInFlight: false,
  lastOperationsKey: '',
  pollTimer: null,
  statusInFlightCount: 0,
  statusSeq: 0,
  gitByRepository: new Map(),
  gitInFlightCount: 0,
  gitSeq: 0,
  gitLastUpdated: null,
  hasTriggeredInitialGitRefresh: false,
  hasExplicitCliCommand: false,
  hasRecordedInitialCliCommand: false,
  cliHistory: [],
  cliHistoryOpen: false,
  cliHistorySeq: 0,
  gitHooksCollapsed: false,
  pollErrorActive: false,
  drawer: {
    open: false,
    service: null,
  },
  logs: {
    targetType: null,
    targetService: null,
    err: false,
    build: false,
    git: false,
    autoScroll: true,
    wrap: false,
    sidebarQuery: '',
    filterQuery: '',
    entries: [],
    matchedCount: 0,
    stream: null,
    streamSeq: 0,
    startOffset: 0,
    hasOlder: false,
    loadingOlder: false,
    truncated: false,
    programmaticScroll: false,
    pointerDown: false,
    lastTouchY: null,
  },
  activeStarts: new Map(),
  startSeq: 0,
  activeActions: new Map(),
  actionSeq: 0,
  conflictService: null,
  profileDialog: {
    mode: 'create',
    originalName: null,
    submitting: false,
  },
  gitSwitch: {
    repository: null,
    services: [],
    dirty: false,
    branches: [],
    selectedBranch: null,
    filter: '',
  },
  pillMenu: {
    open: false,
    kind: null,
    service: null,
  },
};

const dom = {
  appShell: document.getElementById('app-shell'),
  buildInfo: document.getElementById('build-info'),
  projectName: document.getElementById('project-name'),
  configPath: document.getElementById('config-path'),
  navTabServices: document.getElementById('nav-tab-services'),
  navTabLogs: document.getElementById('nav-tab-logs'),
  navTabLogsTarget: document.getElementById('nav-tab-logs-target'),
  pollIndicator: document.getElementById('poll-indicator'),
  pollLabel: document.getElementById('poll-label'),
  lastUpdated: document.getElementById('last-updated'),
  chkAutoRefresh: document.getElementById('chk-auto-refresh'),
  selectRefreshInterval: document.getElementById('select-refresh-interval'),
  btnRefresh: document.getElementById('btn-refresh'),
  refreshSpinner: document.getElementById('refresh-spinner'),
  btnRefreshGit: document.getElementById('btn-refresh-git'),
  refreshGitSpinner: document.getElementById('refresh-git-spinner'),

  viewServices: document.getElementById('view-services'),
  viewLogs: document.getElementById('view-logs'),

  errorBanner: document.getElementById('error-banner'),
  errorCode: document.getElementById('error-code'),
  errorMessage: document.getElementById('error-message'),
  errorDetails: document.getElementById('error-details'),
  btnDismissError: document.getElementById('btn-dismiss-error'),

  progressStrip: document.getElementById('progress-strip'),
  progressStripTitle: document.getElementById('progress-strip-title'),
  progressList: document.getElementById('progress-list'),

  gitHooksBanner: document.getElementById('git-hooks-banner'),
  gitHooksSummary: document.getElementById('git-hooks-summary'),
  gitHooksList: document.getElementById('git-hooks-list'),
  btnGitHooksToggle: document.getElementById('btn-git-hooks-toggle'),
  btnGitHooksInstallAll: document.getElementById('btn-git-hooks-install-all'),

  gatewayType: document.getElementById('gateway-type'),
  gatewayEndpoint: document.getElementById('gateway-endpoint'),
  gatewayTelemetry: document.getElementById('gateway-telemetry'),
  gatewayOwner: document.getElementById('gateway-owner'),
  gatewayHealth: document.getElementById('gateway-health'),
  gatewaySync: document.getElementById('gateway-sync'),
  gatewayPid: document.getElementById('gateway-pid'),
  gatewayUptime: document.getElementById('gateway-uptime'),
  gatewayRss: document.getElementById('gateway-rss'),
  gatewayActions: document.getElementById('gateway-actions'),
  gatewayUnconfigured: document.getElementById('gateway-unconfigured'),
  chkGatewayAutoReconcile: document.getElementById('chk-gateway-auto-reconcile'),
  btnGatewayReconcile: document.getElementById('btn-gateway-reconcile'),
  btnGatewayStart: document.getElementById('btn-gateway-start'),
  btnGatewayRestart: document.getElementById('btn-gateway-restart'),
  btnGatewayStop: document.getElementById('btn-gateway-stop'),
  btnGatewayLogs: document.getElementById('btn-gateway-logs'),
  gatewayDriftAlert: document.getElementById('gateway-drift-alert'),
  gatewayDriftList: document.getElementById('gateway-drift-list'),
  btnDriftReconcile: document.getElementById('btn-drift-reconcile'),

  memorySummaryBar: document.getElementById('memory-summary-bar'),
  memoryEstateTotal: document.getElementById('memory-estate-total'),
  memoryEstateShare: document.getElementById('memory-estate-share'),
  memoryHostRam: document.getElementById('memory-host-ram'),
  memoryCommitStat: document.getElementById('memory-commit-stat'),
  memoryHostCommit: document.getElementById('memory-host-commit'),
  memoryCommitFill: document.getElementById('memory-commit-fill'),

  profileList: document.getElementById('profile-list'),
  btnSaveProfile: document.getElementById('btn-save-profile'),
  bulkScopeBadge: document.getElementById('bulk-scope-badge'),
  btnBulkRouteLocal: document.getElementById('btn-bulk-route-local'),
  btnBulkRouteRemote: document.getElementById('btn-bulk-route-remote'),
  btnGitFetchLocal: document.getElementById('btn-git-fetch-local'),
  btnGitPullLocal: document.getElementById('btn-git-pull-local'),
  btnBuildScope: document.getElementById('btn-build-scope'),
  btnCancelBuilds: document.getElementById('btn-cancel-builds'),
  btnStartLocal: document.getElementById('btn-start-local'),
  btnRestartManaged: document.getElementById('btn-restart-managed'),
  btnStopManaged: document.getElementById('btn-stop-managed'),
  btnRunGc: document.getElementById('btn-run-gc'),
  btnClearSelection: document.getElementById('btn-clear-selection'),

  servicesSummary: document.getElementById('services-summary'),
  servicesFilterInput: document.getElementById('services-filter-input'),
  btnServicesLocalOnly: document.getElementById('btn-services-local-only'),
  chkSelectAllServices: document.getElementById('chk-select-all-services'),
  servicesTbody: document.getElementById('services-tbody'),

  bulkConfirmDialog: document.getElementById('bulk-confirm-dialog'),
  bulkConfirmBadge: document.getElementById('bulk-confirm-badge'),
  bulkConfirmTitle: document.getElementById('bulk-confirm-title'),
  bulkConfirmSummary: document.getElementById('bulk-confirm-summary'),
  bulkConfirmTargets: document.getElementById('bulk-confirm-targets'),
  bulkConfirmCli: document.getElementById('bulk-confirm-cli'),
  btnBulkConfirmCancel: document.getElementById('btn-bulk-confirm-cancel'),
  btnBulkConfirmOk: document.getElementById('btn-bulk-confirm-ok'),

  detailDrawer: document.getElementById('detail-drawer'),
  drawerTargetLabel: document.getElementById('drawer-target-label'),
  drawerServiceName: document.getElementById('drawer-service-name'),
  btnDrawerClose: document.getElementById('btn-drawer-close'),
  panelInspect: document.getElementById('panel-inspect'),
  inspectStatusNote: document.getElementById('inspect-status-note'),
  btnInspectRefresh: document.getElementById('btn-inspect-refresh'),
  inspectContent: document.getElementById('inspect-content'),

  logsSidebarFilter: document.getElementById('logs-sidebar-filter'),
  logsTargetList: document.getElementById('logs-target-list'),
  logsTargetKind: document.getElementById('logs-target-kind'),
  logsTargetName: document.getElementById('logs-target-name'),
  logsSourceGroup: document.getElementById('logs-source-group'),
  btnLogsSourceService: document.getElementById('btn-logs-source-service'),
  btnLogsSourceBuild: document.getElementById('btn-logs-source-build'),
  btnLogsSourceGit: document.getElementById('btn-logs-source-git'),
  btnLogsStdout: document.getElementById('btn-logs-stdout'),
  btnLogsStderr: document.getElementById('btn-logs-stderr'),
  logsStreamStatus: document.getElementById('logs-stream-status'),
  logsLineCount: document.getElementById('logs-line-count'),
  logsFilterInput: document.getElementById('logs-filter-input'),
  chkLogsWrap: document.getElementById('chk-logs-wrap'),
  chkLogsAutoscroll: document.getElementById('chk-logs-autoscroll'),
  btnLogsClear: document.getElementById('btn-logs-clear'),
  btnLogsReconnect: document.getElementById('btn-logs-reconnect'),
  logsOutput: document.getElementById('logs-output'),

  cliHistoryPanel: document.getElementById('cli-history-panel'),
  cliHistorySummary: document.getElementById('cli-history-summary'),
  cliHistoryEmpty: document.getElementById('cli-history-empty'),
  cliHistoryList: document.getElementById('cli-history-list'),
  btnCopyCliHistory: document.getElementById('btn-copy-cli-history'),
  btnClearCliHistory: document.getElementById('btn-clear-cli-history'),
  btnCloseCliHistory: document.getElementById('btn-close-cli-history'),

  cliCommandEcho: document.getElementById('cli-command-echo'),
  btnCopyCli: document.getElementById('btn-copy-cli'),
  btnCliHistory: document.getElementById('btn-cli-history'),
  cliHistoryCount: document.getElementById('cli-history-count'),

  conflictDialog: document.getElementById('conflict-dialog'),
  gitSwitchDialog: document.getElementById('git-switch-dialog'),
  gitSwitchRepoName: document.getElementById('git-switch-repo-name'),
  gitSwitchServices: document.getElementById('git-switch-services'),
  gitSwitchFetched: document.getElementById('git-switch-fetched'),
  btnGitSwitchFetch: document.getElementById('btn-git-switch-fetch'),
  btnGitSwitchDefault: document.getElementById('btn-git-switch-default'),
  gitSwitchDirtyBanner: document.getElementById('git-switch-dirty-banner'),
  gitSwitchDirtySummary: document.getElementById('git-switch-dirty-summary'),
  btnGitSwitchStash: document.getElementById('btn-git-switch-stash'),
  gitSwitchError: document.getElementById('git-switch-error'),
  gitSwitchFilter: document.getElementById('git-switch-filter'),
  gitSwitchLoading: document.getElementById('git-switch-loading'),
  gitSwitchBranchList: document.getElementById('git-switch-branch-list'),
  btnGitSwitchCancel: document.getElementById('btn-git-switch-cancel'),
  btnGitSwitchConfirm: document.getElementById('btn-git-switch-confirm'),
  pillActionMenu: document.getElementById('pill-action-menu'),
  conflictServiceName: document.getElementById('conflict-service-name'),
  conflictLoading: document.getElementById('conflict-loading'),
  conflictError: document.getElementById('conflict-error'),
  conflictDetails: document.getElementById('conflict-details'),
  conflictPort: document.getElementById('conflict-port'),
  conflictPid: document.getElementById('conflict-pid'),
  conflictCmdline: document.getElementById('conflict-cmdline'),
  conflictParents: document.getElementById('conflict-parents'),
  conflictCliPreview: document.getElementById('conflict-cli-preview'),
  btnConflictCancel: document.getElementById('btn-conflict-cancel'),
  btnConflictConfirm: document.getElementById('btn-conflict-confirm'),

  profileDialog: document.getElementById('profile-dialog'),
  profileDialogTitle: document.getElementById('profile-dialog-title'),
  profileNameInput: document.getElementById('profile-name-input'),
  profileOverwriteWarning: document.getElementById('profile-overwrite-warning'),
  profileDialogError: document.getElementById('profile-dialog-error'),
  profileSelectedCount: document.getElementById('profile-selected-count'),
  btnProfileSelectAll: document.getElementById('btn-profile-select-all'),
  btnProfileClearAll: document.getElementById('btn-profile-clear-all'),
  profileServicesList: document.getElementById('profile-services-list'),
  profileCliPreview: document.getElementById('profile-cli-preview'),
  profileDeleteConfirm: document.getElementById('profile-delete-confirm'),
  profileDeleteConfirmText: document.getElementById('profile-delete-confirm-text'),
  btnProfileDeleteCancel: document.getElementById('btn-profile-delete-cancel'),
  btnProfileDeleteConfirm: document.getElementById('btn-profile-delete-confirm'),
  btnProfileDelete: document.getElementById('btn-profile-delete'),
  btnProfileCancel: document.getElementById('btn-profile-cancel'),
  btnProfileSave: document.getElementById('btn-profile-save'),
};

/* ---------- Pure Display Formatters ---------- */

function el(tag, className = '', text = null) {
  const node = document.createElement(tag);
  if (className) {
    node.className = className;
  }
  if (text !== null && text !== undefined) {
    node.textContent = String(text);
  }
  return node;
}

function formatUptime(seconds) {
  if (seconds === null || seconds === undefined || Number.isNaN(seconds)) {
    return '—';
  }
  const total = Math.max(0, Math.floor(seconds));
  if (total < 60) {
    return `${total}s`;
  }
  const minutes = Math.floor(total / 60);
  const remSec = total % 60;
  if (minutes < 60) {
    return `${minutes}m ${remSec}s`;
  }
  const hours = Math.floor(minutes / 60);
  const remMin = minutes % 60;
  if (hours < 24) {
    return `${hours}h ${remMin}m`;
  }
  const days = Math.floor(hours / 24);
  const remHours = hours % 24;
  return `${days}d ${remHours}h`;
}

function formatBytes(bytes) {
  if (bytes === null || bytes === undefined || Number.isNaN(bytes)) {
    return '—';
  }
  if (bytes < 1024) {
    return `${bytes} B`;
  }
  const kb = bytes / 1024;
  if (kb < 1024) {
    return `${kb.toFixed(1)} KB`;
  }
  const mb = kb / 1024;
  if (mb < 1024) {
    return `${mb.toFixed(1)} MB`;
  }
  return `${(mb / 1024).toFixed(2)} GB`;
}

function stateBadgeClass(lifecycle) {
  switch (lifecycle) {
    case 'RUNNING':
      return 'badge-local';
    case 'STOPPING':
      return 'badge-stopping';
    case 'CRASHED':
      return 'badge-crashed';
    case 'STOPPED':
      return 'badge-stopped';
    default:
      return 'badge-neutral';
  }
}

function healthBadgeClass(health) {
  switch (health) {
    case 'HEALTHY':
      return 'badge-healthy';
    case 'UNHEALTHY':
      return 'badge-starting';
    default:
      return 'badge-neutral';
  }
}

function ownerBadgeClass(owner) {
  switch (owner) {
    case 'MANAGED':
      return 'badge-managed';
    case 'UNMANAGED':
      return 'badge-unmanaged';
    case 'CONFLICT':
      return 'badge-conflict';
    case 'NONE':
      return 'badge-none';
    default:
      return 'badge-neutral';
  }
}

function syncBadgeClass(syncStatus) {
  switch (syncStatus) {
    case 'IN_SYNC':
      return 'badge-in-sync';
    case 'DRIFTED':
      return 'badge-drifted';
    case 'OFFLINE':
      return 'badge-offline';
    default:
      return 'badge-neutral';
  }
}

function formatClockTime(date) {
  return date.toLocaleTimeString([], { hour12: false });
}

function parseOrTerms(query) {
  const raw = (query || '').trim();
  if (!raw) {
    return [];
  }
  return raw
    .split('|')
    .map((term) => term.trim().toLowerCase())
    .filter(Boolean);
}

function matchesOrQuery(text, query) {
  const terms = parseOrTerms(query);
  if (terms.length === 0) {
    return true;
  }
  const haystack = String(text ?? '').toLowerCase();
  return terms.some((term) => haystack.includes(term));
}

function isPriorityService(row) {
  return (
    row.route === 'LOCAL' ||
    (Boolean(row.owner) && row.owner !== 'NONE') ||
    row.buildRun?.displayState === 'RUNNING'
  );
}

function sortServicesLocalFirst(services) {
  return services
    .map((row, idx) => ({ row, idx, priority: isPriorityService(row) ? 0 : 1 }))
    .sort((a, b) => a.priority - b.priority || a.idx - b.idx)
    .map((item) => item.row);
}

function targetDotClass(lifecycle, health) {
  if (lifecycle === 'CRASHED') {
    return 'target-dot-crashed';
  }
  if (lifecycle === 'STOPPED' || !lifecycle) {
    return 'target-dot-stopped';
  }
  if (health === 'HEALTHY') {
    return 'target-dot-healthy';
  }
  return 'target-dot-starting';
}

function hasBuildRunLogs(displayState) {
  return (
    displayState === 'RUNNING' ||
    displayState === 'SUCCEEDED' ||
    displayState === 'FAILED' ||
    displayState === 'UNKNOWN'
  );
}

/* ---------- CLI Command Echo, History & Error Banner ---------- */

function setCliCommand(command, { explicit = true, recordHistory = true, errorCode = null } = {}) {
  if (!command) {
    return null;
  }
  if (!explicit && state.hasExplicitCliCommand) {
    return null;
  }
  if (explicit) {
    state.hasExplicitCliCommand = true;
  }
  dom.cliCommandEcho.textContent = command;
  dom.cliCommandEcho.title = command;

  const shouldRecord = recordHistory && (explicit || !state.hasRecordedInitialCliCommand);
  if (!shouldRecord) {
    return null;
  }

  state.hasRecordedInitialCliCommand = true;
  const entry = {
    id: ++state.cliHistorySeq,
    command,
    timestamp: formatClockTime(new Date()),
    errorCode,
  };
  state.cliHistory.push(entry);
  if (state.cliHistory.length > MAX_CLI_HISTORY) {
    state.cliHistory.splice(0, state.cliHistory.length - MAX_CLI_HISTORY);
  }
  renderCliHistory();
  return entry;
}

function renderCliHistory() {
  const count = state.cliHistory.length;
  dom.cliHistoryCount.textContent = String(count);
  dom.cliHistorySummary.textContent = `${count} ${count === 1 ? 'command' : 'commands'}`;
  dom.btnCopyCliHistory.disabled = count === 0;
  dom.btnClearCliHistory.disabled = count === 0;

  if (!state.cliHistoryOpen) {
    return;
  }

  dom.cliHistoryList.replaceChildren();
  if (count === 0) {
    dom.cliHistoryEmpty.hidden = false;
    dom.cliHistoryList.hidden = true;
    return;
  }

  dom.cliHistoryEmpty.hidden = true;
  dom.cliHistoryList.hidden = false;

  for (let i = count - 1; i >= 0; i -= 1) {
    const item = state.cliHistory[i];
    const li = el('li', 'cli-history-item');
    li.append(
      el('span', 'cli-history-index mono muted', `#${i + 1}`),
      el('span', 'cli-history-time mono muted', item.timestamp),
    );
    const cmdEl = el('code', 'cli-history-cmd', item.command);
    cmdEl.title = item.command;
    li.append(cmdEl);

    if (item.errorCode) {
      const errBadge = el('span', 'badge badge-danger', 'ERR');
      errBadge.title = item.errorCode;
      li.append(errBadge);
    }

    const copyBtn = el('button', 'btn btn-secondary btn-xs cli-history-copy', 'Copy');
    copyBtn.type = 'button';
    copyBtn.title = 'Copy command';
    copyBtn.addEventListener('click', () => copyTextToClipboard(item.command, copyBtn, 'Copy'));
    li.append(copyBtn);

    dom.cliHistoryList.append(li);
  }
}

function setCliHistoryOpen(open) {
  state.cliHistoryOpen = open;
  dom.cliHistoryPanel.hidden = !open;
  dom.btnCliHistory.setAttribute('aria-expanded', String(open));
  dom.btnCliHistory.classList.toggle('active', open);
  if (open) {
    renderCliHistory();
  }
}

function clearCliHistory() {
  state.cliHistory = [];
  state.hasRecordedInitialCliCommand = true;
  renderCliHistory();
}

function showError(err, { fromPoll = false, recordCliHistory = true } = {}) {
  state.pollErrorActive = fromPoll;
  const code = err instanceof ApiError ? err.code : 'ERROR';
  const message = err instanceof Error ? err.message : String(err);
  const details = err instanceof ApiError && err.details ? err.details : {};

  if (err instanceof ApiError && err.cliCommand) {
    setCliCommand(err.cliCommand, {
      explicit: !fromPoll,
      recordHistory: recordCliHistory,
      errorCode: code,
    });
  }

  dom.errorCode.textContent = code;
  dom.errorMessage.textContent = message;

  dom.errorDetails.replaceChildren();
  const entries = Object.entries(details);
  if (entries.length > 0) {
    for (const [key, val] of entries) {
      dom.errorDetails.append(el('dt', '', key), el('dd', '', val));
    }
    dom.errorDetails.hidden = false;
  } else {
    dom.errorDetails.hidden = true;
  }

  dom.errorBanner.hidden = false;
}

function clearError() {
  state.pollErrorActive = false;
  dom.errorBanner.hidden = true;
}

/* ---------- Poll Status Indicator ---------- */

function updatePollIndicator(mode, labelText) {
  dom.pollIndicator.dataset.state = mode;
  dom.pollLabel.textContent = labelText;
}

/* ---------- Rendering: Header, Gateway, Profiles, Services ---------- */

function formatBuildTimestamp(isoString) {
  if (!isoString) {
    return '';
  }
  const date = new Date(isoString);
  if (Number.isNaN(date.getTime())) {
    return String(isoString);
  }
  const pad = (n) => String(n).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

function renderHeader() {
  const project = state.estate?.project || 'Project';
  dom.projectName.textContent = project;
  document.title = `${project} — procomp`;
  dom.configPath.textContent = state.configPath || '';
  dom.configPath.title = state.configPath || '';

  if (dom.buildInfo) {
    const commit = state.buildInfo?.commit || '';
    const buildTime = state.buildInfo?.buildTime || '';
    if (commit) {
      const formattedTime = formatBuildTimestamp(buildTime);
      dom.buildInfo.textContent = formattedTime ? `${commit} · ${formattedTime}` : commit;
      dom.buildInfo.title = buildTime
        ? `Build commit: ${commit} (${buildTime})`
        : `Build commit: ${commit}`;
      dom.buildInfo.hidden = false;
    } else {
      dom.buildInfo.textContent = '';
      dom.buildInfo.title = '';
      dom.buildInfo.hidden = true;
    }
  }
}

function renderGitHooks() {
  const gitHooks = state.estate?.gitHooks;
  if (!gitHooks || !gitHooks.configured || !gitHooks.hasWarnings) {
    dom.gitHooksBanner.hidden = true;
    dom.gitHooksList.replaceChildren();
    return;
  }

  if (gitHooks.sourceError) {
    dom.gitHooksSummary.textContent = `Mandatory Git hooks could not be checked: ${gitHooks.sourceError}`;
    dom.btnGitHooksInstallAll.hidden = true;
    dom.btnGitHooksToggle.hidden = true;
    dom.gitHooksList.hidden = true;
    dom.gitHooksList.replaceChildren();
    dom.gitHooksBanner.hidden = false;
    return;
  }

  dom.btnGitHooksInstallAll.hidden = false;
  dom.btnGitHooksToggle.hidden = false;

  const allRepos = gitHooks.repositories || [];
  const nameCounts = new Map();
  for (const repo of allRepos) {
    nameCounts.set(repo.repository, (nameCounts.get(repo.repository) || 0) + 1);
  }

  const issueRepos = allRepos.filter(
    (repo) => repo.status === 'MISSING_HOOKS' || repo.status === 'OUTDATED_HOOKS',
  );
  const parts = [];
  if (gitHooks.missingHookCount > 0) {
    parts.push(`${gitHooks.missingHookCount} missing`);
  }
  if (gitHooks.outdatedHookCount > 0) {
    parts.push(`${gitHooks.outdatedHookCount} outdated`);
  }
  const detail = parts.length > 0 ? ` (${parts.join(', ')})` : '';
  dom.gitHooksSummary.textContent =
    `Mandatory Git hooks need attention in ${gitHooks.repositoriesWithIssuesCount}/${gitHooks.checkedRepositoryCount} Repositories${detail}.`;

  dom.gitHooksList.replaceChildren();
  for (const repo of issueRepos) {
    const li = el('li', 'git-hooks-item');
    const info = el('div', 'git-hooks-item-info');
    const isAmbiguous = (nameCounts.get(repo.repository) || 0) > 1;
    const repoLabel = isAmbiguous ? repo.path : repo.repository;
    const targetFilter = isAmbiguous ? repo.path : repo.repository;
    info.append(el('span', 'mono git-hooks-repo', repoLabel));

    const missing = (repo.hooks || []).filter((h) => h.state === 'MISSING').map((h) => h.name);
    const outdated = (repo.hooks || [])
      .filter((h) => h.state === 'OUTDATED' || h.state === 'NOT_EXECUTABLE')
      .map((h) => h.name);
    const repoParts = [];
    if (missing.length > 0) {
      repoParts.push(`missing: ${missing.join(', ')}`);
    }
    if (outdated.length > 0) {
      repoParts.push(`outdated: ${outdated.join(', ')}`);
    }
    info.append(el('span', 'muted mono', repoParts.join(' · ')));

    const btn = el(
      'button',
      'btn btn-secondary btn-sm',
      missing.length > 0 && outdated.length > 0
        ? 'Install / Upgrade'
        : missing.length > 0
          ? 'Install'
          : 'Upgrade',
    );
    btn.type = 'button';
    btn.addEventListener('click', () => handleInstallGitHooks([targetFilter], btn));

    li.append(info, btn);
    dom.gitHooksList.append(li);
  }

  dom.gitHooksList.hidden = state.gitHooksCollapsed;
  dom.btnGitHooksToggle.textContent = state.gitHooksCollapsed ? 'Show Details' : 'Hide Details';
  dom.btnGitHooksToggle.setAttribute('aria-expanded', String(!state.gitHooksCollapsed));
  dom.gitHooksBanner.hidden = false;
}

async function handleInstallGitHooks(repositories, triggerBtn) {
  clearError();
  if (triggerBtn) {
    triggerBtn.disabled = true;
  }
  try {
    const payload = await installGitHooks(repositories);
    setCliCommand(payload.cliCommand, { explicit: true });
    await refreshStatus({ explicit: false });
  } catch (err) {
    showError(err);
  } finally {
    if (triggerBtn) {
      triggerBtn.disabled = false;
    }
  }
}

function renderGateway() {
  const gw = state.estate?.gateway;
  if (!gw || !gw.configured) {
    dom.gatewayType.textContent = '';
    dom.gatewayEndpoint.textContent = '';
    dom.gatewayTelemetry.hidden = true;
    dom.gatewayActions.hidden = true;
    dom.gatewayUnconfigured.hidden = false;
    dom.gatewayDriftAlert.hidden = true;
    return;
  }

  dom.gatewayTelemetry.hidden = false;
  dom.gatewayActions.hidden = false;
  dom.gatewayUnconfigured.hidden = true;

  dom.gatewayType.textContent = gw.type ? `[${gw.type}]` : '';
  const endpointParts = [];
  if (gw.port !== null && gw.port !== undefined) {
    endpointParts.push(`:${gw.port}`);
  }
  if (gw.adminUrl) {
    endpointParts.push(gw.adminUrl);
  }
  dom.gatewayEndpoint.textContent = endpointParts.join(' · ');

  const ownerLabel = gw.provenance ? `${gw.owner || 'NONE'} (${gw.provenance})` : (gw.owner || 'NONE');
  dom.gatewayOwner.textContent = ownerLabel;
  dom.gatewayOwner.className = `badge ${ownerBadgeClass(gw.owner)}`;

  const gwBadgeText = gw.state === 'RUNNING' && gw.health ? gw.health : (gw.state || 'STOPPED');
  dom.gatewayHealth.textContent = gwBadgeText;
  dom.gatewayHealth.className = `badge ${gw.state === 'RUNNING' && gw.health ? healthBadgeClass(gw.health) : stateBadgeClass(gw.state || 'STOPPED')}`;
  dom.gatewayHealth.title = gw.healthResponse || gw.healthEndpoint || '';

  dom.gatewaySync.textContent = gw.syncStatus || 'OFFLINE';
  dom.gatewaySync.className = `badge ${syncBadgeClass(gw.syncStatus)}`;

  dom.gatewayPid.textContent = gw.pid !== null && gw.pid !== undefined ? `PID ${gw.pid}` : '';
  dom.gatewayUptime.textContent =
    gw.uptimeSeconds !== null && gw.uptimeSeconds !== undefined
      ? `up ${formatUptime(gw.uptimeSeconds)}`
      : '';
  const gwMemParts = [];
  if (gw.rssBytes !== null && gw.rssBytes !== undefined) {
    gwMemParts.push(`${formatBytes(gw.rssBytes)} RSS`);
  }
  if (gw.privateBytes !== null && gw.privateBytes !== undefined) {
    gwMemParts.push(`${formatBytes(gw.privateBytes)} Private`);
  }
  dom.gatewayRss.textContent = gwMemParts.join(' · ');

  const isDrifted =
    gw.syncStatus === 'DRIFTED' ||
    (Array.isArray(gw.drifted) && gw.drifted.length > 0) ||
    (Array.isArray(gw.staleMappings) && gw.staleMappings.length > 0);

  dom.btnGatewayReconcile.className = isDrifted ? 'btn btn-warning' : 'btn btn-secondary';

  if (gw.owner === 'UNMANAGED') {
    dom.btnGatewayStop.disabled = true;
    dom.btnGatewayStop.title = 'Unmanaged Gateway Process — never killed by procomp';
    dom.btnGatewayRestart.disabled = true;
    dom.btnGatewayRestart.title = 'Unmanaged Gateway Process — never killed by procomp';
  } else if (gw.owner === 'CONFLICT') {
    dom.btnGatewayStop.disabled = true;
    dom.btnGatewayStop.title = 'Conflict Process occupying Gateway port — resolve conflict first';
    dom.btnGatewayRestart.disabled = true;
    dom.btnGatewayRestart.title = 'Conflict Process occupying Gateway port — resolve conflict first';
  } else if (gw.owner === 'NONE' || !gw.owner) {
    dom.btnGatewayStop.disabled = true;
    dom.btnGatewayStop.title = 'Gateway Process is not running';
    dom.btnGatewayRestart.disabled = false;
    dom.btnGatewayRestart.title = 'Start Managed Gateway Process';
  } else if (gw.state === 'STOPPING') {
    dom.btnGatewayStop.disabled = true;
    dom.btnGatewayStop.title = 'Gateway Process is stopping';
    dom.btnGatewayRestart.disabled = true;
    dom.btnGatewayRestart.title = 'Gateway Process is currently stopping';
  } else {
    dom.btnGatewayStop.disabled = false;
    dom.btnGatewayStop.title = 'Stop Managed Gateway Process';
    dom.btnGatewayRestart.disabled = false;
    dom.btnGatewayRestart.title = 'Restart Managed Gateway Process';
  }

  if (isDrifted) {
    dom.gatewayDriftList.replaceChildren();
    for (const item of gw.drifted || []) {
      const li = el('li');
      li.textContent = `${item.service}: desired ${item.desired}, live ${item.live}`;
      dom.gatewayDriftList.append(li);
    }
    for (const stale of gw.staleMappings || []) {
      const li = el('li');
      const label = stale.service || stale.id || 'unknown';
      const target = stale.targetUrl ? ` -> ${stale.targetUrl}` : '';
      li.textContent = `Stale mapping (${label})${target}`;
      dom.gatewayDriftList.append(li);
    }
    dom.gatewayDriftAlert.hidden = false;
  } else {
    dom.gatewayDriftAlert.hidden = true;
  }
}

function getCurrentLocalServices() {
  const services = state.estate?.services || [];
  return services.filter((s) => s.route === 'LOCAL').map((s) => s.service);
}

function sameServiceSet(a, b) {
  if (a.length !== b.length) {
    return false;
  }
  const setA = new Set(a);
  if (setA.size !== b.length) {
    return false;
  }
  for (const item of b) {
    if (!setA.has(item)) {
      return false;
    }
  }
  return true;
}

function renderProfiles() {
  dom.profileList.replaceChildren();
  const currentLocals = getCurrentLocalServices();
  if (!state.profiles || state.profiles.length === 0) {
    dom.profileList.append(el('span', 'muted', 'No Profiles configured'));
    return;
  }

  for (const profile of state.profiles) {
    const locals = Array.isArray(profile.local) ? profile.local : [];
    const isActive = state.estate !== null && sameServiceSet(locals, currentLocals);
    const group = el('div', isActive ? 'profile-pill-group active' : 'profile-pill-group');
    group.dataset.profile = profile.name;

    const btn = el('button', isActive ? 'profile-pill active' : 'profile-pill');
    btn.type = 'button';
    btn.setAttribute('aria-pressed', String(isActive));
    btn.title = locals.length > 0 ? `LOCAL: ${locals.join(', ')}` : 'All Services REMOTE';
    btn.append(
      el('span', '', profile.name),
      el('span', 'profile-pill-count', `${locals.length} LOCAL`),
    );
    btn.addEventListener('click', () => handleUseProfile(profile.name, btn));

    const editBtn = el('button', 'profile-pill-edit', '✎');
    editBtn.type = 'button';
    editBtn.title = `Edit Profile '${profile.name}'`;
    editBtn.setAttribute('aria-label', `Edit profile ${profile.name}`);
    editBtn.addEventListener('click', () => openEditProfileDialog(profile));

    group.append(btn, editBtn);
    dom.profileList.append(group);
  }
}

function isServiceStarting(serviceName, row = null) {
  for (const entry of state.activeStarts.values()) {
    if (entry.targets && entry.targets.size > 0) {
      if (entry.targets.has(serviceName)) {
        return true;
      }
      continue;
    }
    if (entry.services.length > 0) {
      if (entry.services.includes(serviceName)) {
        return true;
      }
      continue;
    }
    if (entry.all) {
      return true;
    }
    const targetRow = row || (state.estate?.services || []).find((s) => s.service === serviceName);
    if (!targetRow || targetRow.route === 'LOCAL') {
      return true;
    }
  }
  return false;
}

function getVisibleServices() {
  const services = state.estate?.services || [];
  const sorted = sortServicesLocalFirst(services);
  const query = state.servicesFilter.query;
  const localOnly = state.servicesFilter.localOnly;
  return sorted.filter((row) => {
    if (localOnly && row.route !== 'LOCAL') {
      return false;
    }
    return matchesOrQuery(row.service, query);
  });
}

function renderMemoryBar() {
  if (!dom.memorySummaryBar) {
    return;
  }
  const estate = state.estate;
  if (!estate) {
    dom.memorySummaryBar.hidden = true;
    return;
  }
  const totalRss = estate.totalRssBytes;
  const totalPriv = estate.totalPrivateBytes;
  const host = estate.hostMemory;
  const procomp = estate.procompMemory;

  const hasEstate = (totalRss !== null && totalRss !== undefined) || (totalPriv !== null && totalPriv !== undefined);
  if (!hasEstate && !host) {
    dom.memorySummaryBar.hidden = true;
    return;
  }

  dom.memorySummaryBar.hidden = false;

  const estateParts = [];
  if (totalRss !== null && totalRss !== undefined) {
    estateParts.push(`${formatBytes(totalRss)} RSS`);
  }
  if (totalPriv !== null && totalPriv !== undefined) {
    estateParts.push(`${formatBytes(totalPriv)} Private`);
  }
  dom.memoryEstateTotal.textContent = estateParts.length > 0 ? estateParts.join(' · ') : '—';

  // Build breakdown tooltip (Services + Gateway + procomp)
  const svcRss = (estate.services || []).reduce((acc, s) => acc + (typeof s.rssBytes === 'number' ? s.rssBytes : 0), 0);
  const svcPriv = (estate.services || []).reduce((acc, s) => acc + (typeof s.privateBytes === 'number' ? s.privateBytes : 0), 0);
  const gwRss = typeof estate.gateway?.rssBytes === 'number' ? estate.gateway.rssBytes : 0;
  const gwPriv = typeof estate.gateway?.privateBytes === 'number' ? estate.gateway.privateBytes : 0;
  const pcRss = typeof procomp?.rssBytes === 'number' ? procomp.rssBytes : 0;
  const pcPriv = typeof procomp?.privateBytes === 'number' ? procomp.privateBytes : 0;
  const tipLines = [
    `Services: ${formatBytes(svcRss)} RSS / ${formatBytes(svcPriv)} Private`,
    `Gateway: ${formatBytes(gwRss)} RSS / ${formatBytes(gwPriv)} Private`,
  ];
  if (procomp) {
    tipLines.push(`procomp (PID ${procomp.pid}): ${formatBytes(pcRss)} RSS / ${formatBytes(pcPriv)} Private`);
  }
  dom.memoryEstateTotal.title = tipLines.join('\n');

  if (host && typeof host.totalPhysicalBytes === 'number' && host.totalPhysicalBytes > 0) {
    const compareBytes = typeof totalPriv === 'number' ? totalPriv : totalRss;
    if (typeof compareBytes === 'number') {
      const pct = Math.min(100, Math.round((compareBytes / host.totalPhysicalBytes) * 100));
      dom.memoryEstateShare.textContent = `(${formatBytes(compareBytes)} / ${formatBytes(host.totalPhysicalBytes)} · ${pct}% of PC RAM)`;
    } else {
      dom.memoryEstateShare.textContent = '';
    }

    const availPart =
      typeof host.availablePhysicalBytes === 'number'
        ? ` (${formatBytes(host.availablePhysicalBytes)} free)`
        : '';
    dom.memoryHostRam.textContent = `${formatBytes(host.totalPhysicalBytes)}${availPart}`;
  } else {
    dom.memoryEstateShare.textContent = '';
    dom.memoryHostRam.textContent = '—';
  }

  if (
    host &&
    typeof host.systemCommittedBytes === 'number' &&
    typeof host.commitLimitBytes === 'number' &&
    host.commitLimitBytes > 0
  ) {
    dom.memoryCommitStat.hidden = false;
    const leftPart =
      typeof host.commitAvailableBytes === 'number'
        ? ` (${formatBytes(host.commitAvailableBytes)} left)`
        : '';
    dom.memoryHostCommit.textContent = `${formatBytes(host.systemCommittedBytes)} / ${formatBytes(host.commitLimitBytes)}${leftPart}`;
    const pct = Math.max(0, Math.min(100, Math.round((host.systemCommittedBytes / host.commitLimitBytes) * 100)));
    dom.memoryCommitFill.style.width = `${pct}%`;
    dom.memoryCommitFill.dataset.level = pct >= 85 ? 'danger' : pct >= 70 ? 'warn' : 'ok';
  } else {
    dom.memoryCommitStat.hidden = true;
  }
}

function renderServices() {
  const services = state.estate?.services || [];
  dom.servicesTbody.replaceChildren();

  const localCount = services.filter((s) => s.route === 'LOCAL').length;
  const healthyCount = services.filter((s) => s.health === 'HEALTHY').length;
  const totalRss = state.estate?.totalRssBytes;
  const totalPriv = state.estate?.totalPrivateBytes;
  const memParts = [];
  if (totalRss !== null && totalRss !== undefined) {
    memParts.push(`${formatBytes(totalRss)} RSS`);
  }
  if (totalPriv !== null && totalPriv !== undefined) {
    memParts.push(`${formatBytes(totalPriv)} Private`);
  }
  const rssPart = memParts.length > 0 ? ` · Total: ${memParts.join(' / ')}` : '';

  const query = state.servicesFilter.query;
  const localOnly = state.servicesFilter.localOnly;
  const filtered = getVisibleServices();

  const isFiltered = localOnly || parseOrTerms(query).length > 0;
  if (isFiltered) {
    dom.servicesSummary.textContent = `${filtered.length} of ${services.length} services · ${localCount} LOCAL · ${healthyCount} HEALTHY${rssPart}`;
  } else {
    dom.servicesSummary.textContent = `${services.length} total · ${localCount} LOCAL · ${healthyCount} HEALTHY${rssPart}`;
  }

  dom.btnServicesLocalOnly.classList.toggle('active', localOnly);
  dom.btnServicesLocalOnly.setAttribute('aria-pressed', String(localOnly));

  const visibleNames = filtered.map((r) => r.service);
  if (dom.chkSelectAllServices) {
    const selectedVisibleCount = visibleNames.filter((n) => state.selectedServices.has(n)).length;
    dom.chkSelectAllServices.checked = visibleNames.length > 0 && selectedVisibleCount === visibleNames.length;
    dom.chkSelectAllServices.indeterminate = selectedVisibleCount > 0 && selectedVisibleCount < visibleNames.length;
  }

  if (services.length === 0) {
    const tr = el('tr');
    const td = el('td', 'empty-cell', 'No Services defined in this Project.');
    td.colSpan = 13;
    tr.append(td);
    dom.servicesTbody.append(tr);
    renderBulkActionsBar();
    return;
  }

  if (filtered.length === 0) {
    const tr = el('tr');
    const td = el('td', 'empty-cell', 'No Services match the current filter.');
    td.colSpan = 13;
    tr.append(td);
    dom.servicesTbody.append(tr);
    renderBulkActionsBar();
    return;
  }

  for (const row of filtered) {
    const tr = el('tr');
    if (state.drawer.open && state.drawer.service === row.service) {
      tr.classList.add('row-selected');
    }
    if (row.owner === 'CONFLICT') {
      tr.classList.add('row-conflict');
    }

    // SELECT checkbox
    const tdSelect = el('td', 'col-select');
    const chk = document.createElement('input');
    chk.type = 'checkbox';
    chk.checked = state.selectedServices.has(row.service);
    chk.setAttribute('aria-label', `Select service ${row.service}`);
    chk.addEventListener('click', (event) => event.stopPropagation());
    chk.addEventListener('change', () => {
      if (chk.checked) {
        state.selectedServices.add(row.service);
      } else {
        state.selectedServices.delete(row.service);
      }
      renderServices();
    });
    tdSelect.append(chk);

    // SERVICE
    const tdName = el('td', 'service-name-cell', row.service);

    // ROUTE toggle (LOCAL | REMOTE)
    const tdRoute = el('td');
    const routeToggle = el('div', 'segmented-control');
    routeToggle.setAttribute('role', 'group');
    routeToggle.setAttribute('aria-label', `Route for ${row.service}`);

    const routePending = isCellBusy(row, 'route');
    const btnLocal = el('button', `seg-btn route-local${row.route === 'LOCAL' ? ' active' : ''}`, 'LOCAL');
    btnLocal.type = 'button';
    btnLocal.disabled = routePending;
    btnLocal.dataset.service = row.service;
    btnLocal.dataset.action = 'route-local';
    btnLocal.setAttribute('aria-pressed', String(row.route === 'LOCAL'));
    btnLocal.addEventListener('click', () => {
      if (row.route !== 'LOCAL') {
        handleRouteToggle(row.service, 'LOCAL', routeToggle);
      }
    });

    const btnRemote = el('button', `seg-btn route-remote${row.route === 'REMOTE' ? ' active' : ''}`, 'REMOTE');
    btnRemote.type = 'button';
    btnRemote.disabled = routePending;
    btnRemote.dataset.service = row.service;
    btnRemote.dataset.action = 'route-remote';
    btnRemote.setAttribute('aria-pressed', String(row.route === 'REMOTE'));
    btnRemote.addEventListener('click', () => {
      if (row.route !== 'REMOTE') {
        handleRouteToggle(row.service, 'REMOTE', routeToggle);
      }
    });

    routeToggle.append(btnLocal, btnRemote);
    if (routePending) {
      routeToggle.append(el('span', 'cell-spinner'));
    }
    tdRoute.append(routeToggle);

    // OWNER + provenance
    const tdOwner = el('td');
    tdOwner.append(el('span', `badge ${ownerBadgeClass(row.owner)}`, row.owner));
    if (row.provenance) {
      tdOwner.append(el('span', 'provenance-tag', row.provenance));
    }

    // STATE (+ inline STALE tag) — clickable pill opens Process actions popover; spins only on active transitions
    const tdState = el('td');
    const stateWrap = el('div', 'health-cell-wrap');
    const stateSpinning = isCellBusy(row, 'health');
    const lifecycleState = row.state || 'STOPPED';
    const stateBtn = el('button', `badge badge-clickable badge-pill-trigger ${stateBadgeClass(lifecycleState)}`);
    stateBtn.type = 'button';
    stateBtn.dataset.service = row.service;
    stateBtn.dataset.pill = 'state';
    stateBtn.setAttribute('aria-haspopup', 'menu');
    if (stateSpinning) {
      stateBtn.append(el('span', 'cell-spinner'));
    }
    stateBtn.append(document.createTextNode(lifecycleState));
    stateBtn.title = `Click for Process actions (${row.service})`;
    stateBtn.addEventListener('click', (event) => {
      event.stopPropagation();
      openPillMenu('health', row, stateBtn);
    });
    stateWrap.append(stateBtn);
    if (row.stale) {
      const staleBadge = el('span', 'badge badge-stale', 'STALE');
      staleBadge.title = 'Managed Process was started before the latest Artifact was built — restart Process';
      stateWrap.append(staleBadge);
    }
    tdState.append(stateWrap);

    // HEALTH — pure observed health status (HEALTHY / UNHEALTHY / —); never spins
    const tdHealth = el('td');
    const healthTip = [row.healthEndpoint, row.healthNote].filter(Boolean).join(' — ');
    if (row.health) {
      const healthBadge = el('span', `badge ${healthBadgeClass(row.health)}`, row.health);
      healthBadge.dataset.pill = 'health';
      if (healthTip) {
        healthBadge.title = healthTip;
      }
      tdHealth.append(healthBadge);
    } else {
      const dash = el('span', 'muted mono', '—');
      if (healthTip) {
        dash.title = healthTip;
      }
      tdHealth.append(dash);
    }

    // BUILD — clickable pill opens Build actions popover (NO_BUILDER stays static)
    const tdBuild = el('td');
    const buildRunState = row.buildRun?.displayState || 'NO_BUILDER';
    const buildQueued = buildRunState !== 'RUNNING' && state.activeOperations.builds.has(row.service);
    const buildDisplayLabel = buildQueued ? 'QUEUED' : buildRunState;
    const buildSpinning = isCellBusy(row, 'build');
    if (buildRunState !== 'NO_BUILDER') {
      const buildBtn = el('button', `badge badge-clickable badge-pill-trigger ${buildBadgeClass(buildDisplayLabel)}`);
      buildBtn.type = 'button';
      buildBtn.dataset.service = row.service;
      buildBtn.dataset.pill = 'build';
      buildBtn.setAttribute('aria-haspopup', 'menu');
      if (buildSpinning) {
        buildBtn.append(el('span', 'cell-spinner'));
      }
      buildBtn.append(document.createTextNode(buildDisplayLabel));
      buildBtn.title = buildQueued
        ? `Queued for Build Run (${row.service}) — Click for Build actions`
        : buildRunState === 'ARTIFACT_PRESENT' && row.buildRun?.status === 'FAILED'
          ? `Artifact on disk is newer than last failed build${row.buildRun.reason ? ` (${row.buildRun.reason})` : ''} — Click for Build actions`
          : row.buildRun?.reason
            ? `${row.buildRun.reason} — Click for Build actions`
            : `Click for Build actions (${row.service})`;
      buildBtn.addEventListener('click', (event) => {
        event.stopPropagation();
        openPillMenu('build', row, buildBtn);
      });
      tdBuild.append(buildBtn);
    } else {
      tdBuild.append(el('span', `badge ${buildBadgeClass(buildRunState)}`, buildRunState));
    }

    // GIT — clickable pill opens Git actions popover (NO_REPO stays static)
    const tdGit = el('td');
    const git = row.git;
    if (!git) {
      if (row.repository) {
        const pendingBadge = el('span', 'badge badge-neutral');
        if (state.gitInFlightCount > 0) {
          pendingBadge.append(el('span', 'cell-spinner'));
          pendingBadge.append(document.createTextNode('Git…'));
          pendingBadge.title = `Refreshing local Git status for ${row.repository}…`;
        } else {
          pendingBadge.textContent = '—';
          pendingBadge.title = `Repository ${row.repository} — Click Refresh Git to load Git status`;
        }
        tdGit.append(pendingBadge);
      } else {
        tdGit.append(el('span', 'badge badge-neutral', 'NO_REPO'));
      }
    } else {
      const gitQueued = git.latestRun?.status !== 'RUNNING' && state.activeOperations.git.has(git.repository);
      const gitLabel = gitQueued ? 'QUEUED' : (git.compact || git.state || 'NO_REPO');
      const gitSpinning = isCellBusy(row, 'git');
      const gitBadgeCls = gitQueued ? 'badge-starting' : gitBadgeClass(git);
      const gitBtn = el('button', `badge badge-clickable badge-pill-trigger ${gitBadgeCls}`);
      gitBtn.type = 'button';
      gitBtn.dataset.service = row.service;
      gitBtn.dataset.repository = git.repository;
      gitBtn.dataset.pill = 'git';
      gitBtn.setAttribute('aria-haspopup', 'menu');
      if (gitSpinning) {
        gitBtn.append(el('span', 'cell-spinner'));
      }
      gitBtn.append(document.createTextNode(gitLabel));
      gitBtn.title = gitQueued
        ? `Queued for Git Run (${git.repository}) — Click for Git actions`
        : `Repository ${git.repository} — Click for Git actions`;
      gitBtn.addEventListener('click', (event) => {
        event.stopPropagation();
        openPillMenu('git', row, gitBtn);
      });
      tdGit.append(gitBtn);
    }

    // PORT, PID, UPTIME, RSS, PRIVATE
    const tdPort = el('td', 'mono', row.port ?? '—');
    const tdPid = el('td', 'mono', row.pid ?? '—');
    const tdUptime = el('td', 'mono', formatUptime(row.uptimeSeconds));
    const tdRss = el('td', 'mono', formatBytes(row.rssBytes));
    const tdPrivate = el('td', 'mono', formatBytes(row.privateBytes));

    tr.append(tdSelect, tdName, tdRoute, tdOwner, tdState, tdHealth, tdBuild, tdGit, tdPort, tdPid, tdUptime, tdRss, tdPrivate);
    dom.servicesTbody.append(tr);
  }
  renderBulkActionsBar();
}

const GATEWAY_RECONCILE_ACTIVITY = Object.freeze({
  title: 'Reconciling Gateway',
  target: 'gateway',
  message: 'Reconciling Gateway…',
});

function beginActivity({
  buildService = null,
  gitRepo = null,
  title = 'Running Actions',
  target = '',
  message = 'Working…',
} = {}) {
  const id = `action-${++state.actionSeq}`;
  const entry = {
    buildService,
    gitRepo,
    title,
    target,
    message,
  };
  state.activeActions.set(id, entry);
  renderProgressStrip();

  let finished = false;
  return {
    update(patch = {}) {
      if (finished) {
        return;
      }
      if (patch.title !== undefined) {
        entry.title = patch.title;
      }
      if (patch.target !== undefined) {
        entry.target = patch.target;
      }
      if (patch.message !== undefined) {
        entry.message = patch.message;
      }
      renderProgressStrip();
    },
    finish() {
      if (finished) {
        return;
      }
      finished = true;
      state.activeActions.delete(id);
      renderProgressStrip();
    },
  };
}

function collectActiveProgressItems() {
  const items = [];
  const activeBuildServices = new Set();
  const activeGitRepos = new Set();

  for (const entry of state.activeStarts.values()) {
    items.push({
      title: 'Starting Processes',
      target: entry.target || entry.label,
      message: entry.message,
    });
  }

  for (const entry of state.activeActions.values()) {
    items.push({
      title: entry.title,
      target: entry.target,
      message: entry.message,
    });
    if (entry.buildService) {
      activeBuildServices.add(entry.buildService);
    }
    if (entry.gitRepo) {
      activeGitRepos.add(entry.gitRepo);
    }
  }

  const services = state.estate?.services || [];
  const seenRunningGitRepos = new Set();
  for (const row of services) {
    if (row.buildRun?.displayState === 'RUNNING' && !activeBuildServices.has(row.service)) {
      items.push({
        title: 'Building Services',
        target: row.service,
        message: 'Build Run in progress…',
      });
    }
    const git = row.git;
    if (
      git?.latestRun?.status === 'RUNNING' &&
      git.repository &&
      !activeGitRepos.has(git.repository) &&
      !seenRunningGitRepos.has(git.repository)
    ) {
      seenRunningGitRepos.add(git.repository);
      const op = git.latestRun.operation ? `${git.latestRun.operation} ` : '';
      items.push({
        title: 'Running Git Operations',
        target: git.repository,
        message: `Git ${op}in progress…`,
      });
    }
  }

  return items;
}

function renderProgressStrip() {
  const items = collectActiveProgressItems();
  if (items.length === 0) {
    dom.progressStrip.hidden = true;
    dom.progressList.replaceChildren();
    return;
  }

  const uniqueTitles = new Set(items.map((item) => item.title).filter(Boolean));
  dom.progressStripTitle.textContent =
    uniqueTitles.size === 1 ? [...uniqueTitles][0] : 'Running Actions';

  dom.progressList.replaceChildren();
  for (const item of items) {
    const li = el('li');
    if (item.target) {
      li.append(el('span', 'progress-target', `[${item.target}]`));
    }
    li.append(el('span', '', item.message));
    dom.progressList.append(li);
  }
  dom.progressStrip.hidden = false;
}

/* ---------- Polling & Discovery ---------- */

function applyGitStateToEstate(estate) {
  if (!estate || !Array.isArray(estate.services)) {
    return;
  }
  for (const row of estate.services) {
    if (row.repository && state.gitByRepository.has(row.repository)) {
      row.git = state.gitByRepository.get(row.repository);
    }
  }
}

function updateGitRefreshTooltip() {
  if (!dom.btnRefreshGit) {
    return;
  }
  if (state.gitLastUpdated) {
    dom.btnRefreshGit.title = `Refresh local Git status for Repositories (last refreshed ${formatClockTime(state.gitLastUpdated)})`;
  } else {
    dom.btnRefreshGit.title = 'Refresh local Git status for Repositories (procomp git status)';
  }
}

async function refreshGitStatus({ explicit = false, force = false } = {}) {
  if (state.gitInFlightCount > 0 && !explicit && !force) {
    return;
  }
  const reqSeq = ++state.gitSeq;
  state.gitInFlightCount += 1;
  if (dom.refreshGitSpinner) {
    dom.refreshGitSpinner.hidden = false;
  }
  if (explicit && dom.btnRefreshGit) {
    dom.btnRefreshGit.disabled = true;
  }
  if (state.estate) {
    renderServices();
  }

  const localOnly = state.servicesFilter.localOnly;
  try {
    const payload = await fetchGitStatus({ localOnly });
    if (reqSeq !== state.gitSeq) {
      return;
    }
    const repos = Array.isArray(payload?.data?.repositories) ? payload.data.repositories : [];
    for (const repoRow of repos) {
      if (repoRow && repoRow.repository) {
        state.gitByRepository.set(repoRow.repository, repoRow);
      }
    }
    state.gitLastUpdated = new Date();
    updateGitRefreshTooltip();
    if (explicit && payload?.cliCommand) {
      setCliCommand(payload.cliCommand, { explicit: true });
    }
    if (state.estate) {
      applyGitStateToEstate(state.estate);
      renderServices();
      renderProgressStrip();
    }
  } catch (err) {
    if (reqSeq !== state.gitSeq) {
      return;
    }
    if (explicit) {
      showError(err, { fromPoll: false });
    }
  } finally {
    state.gitInFlightCount = Math.max(0, state.gitInFlightCount - 1);
    if (dom.refreshGitSpinner && state.gitInFlightCount === 0) {
      dom.refreshGitSpinner.hidden = true;
    }
    if (explicit && dom.btnRefreshGit) {
      dom.btnRefreshGit.disabled = false;
    }
    if (state.estate) {
      renderServices();
    }
  }
}

async function refreshStatus({ explicit = false, force = false } = {}) {
  if (state.statusInFlightCount > 0 && !explicit && !force) {
    return;
  }
  const reqSeq = ++state.statusSeq;
  state.statusInFlightCount += 1;
  if (dom.refreshSpinner) {
    dom.refreshSpinner.hidden = false;
  }
  if (explicit) {
    dom.btnRefresh.disabled = true;
  }

  const scope = state.servicesFilter.localOnly ? 'local' : 'all';
  try {
    const payload = await fetchStatus({ scope, includeGit: false });
    if (reqSeq !== state.statusSeq) {
      return;
    }
    if (payload.gitIncluded === true && Array.isArray(payload.data?.services)) {
      for (const row of payload.data.services) {
        if (row.git && row.git.repository) {
          state.gitByRepository.set(row.git.repository, row.git);
        }
      }
    }
    applyGitStateToEstate(payload.data);
    state.estate = payload.data;
    const hasConfiguredRepos = (state.estate?.services || []).some((r) => Boolean(r.repository || r.git));
    if (dom.btnRefreshGit) {
      dom.btnRefreshGit.hidden = !hasConfiguredRepos;
    }
    if (!state.hasTriggeredInitialGitRefresh && hasConfiguredRepos) {
      const needsInitialGit = (state.estate?.services || []).some(
        (r) => r.repository && !r.git && !state.gitByRepository.has(r.repository),
      );
      if (needsInitialGit) {
        state.hasTriggeredInitialGitRefresh = true;
        refreshGitStatus({ explicit: false });
      }
    }
    state.profiles = payload.profiles || [];
    state.configPath = payload.configPath || '';
    state.buildInfo = payload.buildInfo || null;
    const activeOps = payload.activeOperations || {};
    state.activeOperations.builds = new Set(Array.isArray(activeOps.builds) ? activeOps.builds : []);
    state.activeOperations.git = new Set(Array.isArray(activeOps.git) ? activeOps.git : []);
    state.activeOperations.processes = new Set(Array.isArray(activeOps.processes) ? activeOps.processes : []);
    state.lastOperationsKey = serializeActiveOperations(state.activeOperations);
    syncOperationsWatcher();

    if (payload.cliCommand) {
      setCliCommand(payload.cliCommand, { explicit });
    }

    if (state.pollErrorActive) {
      clearError();
    }

    const activeEl = document.activeElement;
    const focusKey =
      activeEl instanceof HTMLElement &&
      dom.servicesTbody.contains(activeEl) &&
      activeEl.dataset.service &&
      activeEl.dataset.action
        ? { service: activeEl.dataset.service, action: activeEl.dataset.action }
        : null;
    const sidebarFocusKey =
      activeEl instanceof HTMLElement &&
      dom.logsTargetList.contains(activeEl) &&
      activeEl.dataset.targetType
        ? { targetType: activeEl.dataset.targetType, service: activeEl.dataset.service || '' }
        : null;

    renderHeader();
    renderGitHooks();
    renderMemoryBar();
    renderGateway();
    renderProfiles();
    renderServices();
    renderProgressStrip();
    renderLogsSidebar();

    if (state.view === 'logs' && !state.logs.targetType) {
      if (ensureLogsTargetSelected()) {
        renderViewTabs();
        renderLogsHeader();
        renderLogsSidebar();
        startActiveLogStream();
      }
    }

    if (focusKey) {
      const targetBtn = Array.from(dom.servicesTbody.querySelectorAll('button')).find(
        (b) => b.dataset.service === focusKey.service && b.dataset.action === focusKey.action,
      );
      if (targetBtn && !targetBtn.disabled) {
        targetBtn.focus({ preventScroll: true });
      }
    } else if (sidebarFocusKey) {
      const targetBtn = Array.from(dom.logsTargetList.querySelectorAll('button')).find(
        (b) =>
          b.dataset.targetType === sidebarFocusKey.targetType &&
          (b.dataset.service || '') === sidebarFocusKey.service,
      );
      if (targetBtn) {
        targetBtn.focus({ preventScroll: true });
      }
    }

    dom.lastUpdated.textContent = formatClockTime(new Date());
    if (!state.autoRefresh) {
      updatePollIndicator('paused', 'Manual');
    } else if (document.visibilityState === 'visible') {
      updatePollIndicator('live', 'Live');
    } else {
      updatePollIndicator('paused', 'Paused');
    }
  } catch (err) {
    if (reqSeq !== state.statusSeq) {
      return;
    }
    updatePollIndicator('error', 'Error');
    showError(err, { fromPoll: !explicit });
  } finally {
    state.statusInFlightCount = Math.max(0, state.statusInFlightCount - 1);
    if (dom.refreshSpinner && state.statusInFlightCount === 0) {
      dom.refreshSpinner.hidden = true;
    }
    if (explicit) {
      dom.btnRefresh.disabled = false;
    }
  }
}

function startPolling() {
  stopPolling();
  if (!state.autoRefresh) {
    updatePollIndicator('paused', 'Manual');
    return;
  }
  if (document.visibilityState !== 'visible') {
    updatePollIndicator('paused', 'Paused (tab hidden)');
    return;
  }
  updatePollIndicator('live', 'Live');
  state.pollTimer = window.setInterval(() => {
    if (document.visibilityState === 'visible' && state.autoRefresh) {
      refreshStatus({ explicit: false });
    }
  }, state.refreshIntervalMs);
}

function stopPolling() {
  if (state.pollTimer !== null) {
    window.clearInterval(state.pollTimer);
    state.pollTimer = null;
  }
}

function hasActiveServerOperations(ops = state.activeOperations) {
  return ops.builds.size > 0 || ops.git.size > 0 || ops.processes.size > 0;
}

function serializeActiveOperations(ops) {
  const b = [...ops.builds].sort().join(',');
  const g = [...ops.git].sort().join(',');
  const p = [...ops.processes].sort().join(',');
  return `${b}|${g}|${p}`;
}

function stopOperationsWatcher() {
  if (state.operationsWatcherTimer !== null) {
    window.clearInterval(state.operationsWatcherTimer);
    state.operationsWatcherTimer = null;
  }
  state.operationsWatcherInFlight = false;
}

function syncOperationsWatcher() {
  if (!hasActiveServerOperations() || document.visibilityState !== 'visible') {
    stopOperationsWatcher();
    return;
  }
  if (state.operationsWatcherTimer !== null) {
    return;
  }
  state.operationsWatcherTimer = window.setInterval(async () => {
    if (state.operationsWatcherInFlight || document.visibilityState !== 'visible') {
      return;
    }
    if (!hasActiveServerOperations()) {
      stopOperationsWatcher();
      return;
    }
    state.operationsWatcherInFlight = true;
    try {
      const payload = await fetchOperations();
      const raw = payload?.data || {};
      const nextOps = {
        builds: new Set(Array.isArray(raw.builds) ? raw.builds : []),
        git: new Set(Array.isArray(raw.git) ? raw.git : []),
        processes: new Set(Array.isArray(raw.processes) ? raw.processes : []),
      };
      const nextKey = serializeActiveOperations(nextOps);
      const changed = nextKey !== state.lastOperationsKey;
      const prevGitKey = [...state.activeOperations.git].sort().join(',');
      const nextGitKey = [...nextOps.git].sort().join(',');
      const gitOpsChanged = prevGitKey !== nextGitKey;
      state.lastOperationsKey = nextKey;
      const nowEmpty = !hasActiveServerOperations(nextOps);
      if (nowEmpty) {
        stopOperationsWatcher();
      }
      if (changed) {
        state.activeOperations = nextOps;
        await refreshStatus({ explicit: false, force: true });
        if (gitOpsChanged) {
          await refreshGitStatus({ explicit: false, force: true });
        }
      }
    } catch {
      // Ignore transient errors from lightweight operations watcher.
    } finally {
      state.operationsWatcherInFlight = false;
    }
  }, OPERATIONS_POLL_INTERVAL_MS);
}

/* ---------- Gateway Auto-Reconcile Preference ---------- */

function loadAutoReconcilePreference() {
  try {
    const stored = window.localStorage.getItem(STORAGE_KEY_AUTO_RECONCILE);
    if (stored === 'false') {
      return false;
    }
    if (stored === 'true') {
      return true;
    }
  } catch {
    // Ignore storage access failures and fall back to default.
  }
  return true;
}

function saveAutoReconcilePreference(enabled) {
  try {
    window.localStorage.setItem(STORAGE_KEY_AUTO_RECONCILE, String(enabled));
  } catch {
    // Ignore storage access failures.
  }
}

function canAutoReconcileGateway() {
  const gw = state.estate?.gateway;
  return Boolean(
    state.gatewayAutoReconcile &&
      gw &&
      gw.configured &&
      gw.health === 'HEALTHY',
  );
}

/* ---------- Action Handlers ---------- */

async function runAction(
  controls,
  actionFn,
  { onSettled = null, autoReconcile = false, activity = null, refreshGit = false } = {},
) {
  const list = Array.from(controls || []).filter(Boolean);
  for (const control of list) {
    control.disabled = true;
  }
  const active = activity ? beginActivity(activity) : null;
  const shouldRefreshGit = refreshGit || Boolean(activity?.gitRepo);
  let actionSucceeded = false;
  try {
    const payload = await actionFn();
    actionSucceeded = true;
    if (payload && payload.cliCommand) {
      setCliCommand(payload.cliCommand, { explicit: true });
    }
    if (autoReconcile && canAutoReconcileGateway()) {
      dom.btnGatewayReconcile.disabled = true;
      active?.update(GATEWAY_RECONCILE_ACTIVITY);
      try {
        const reconcilePayload = await reconcileGateway();
        if (reconcilePayload && reconcilePayload.cliCommand) {
          setCliCommand(reconcilePayload.cliCommand, { explicit: true });
        }
      } finally {
        dom.btnGatewayReconcile.disabled = false;
      }
    }
    if (onSettled) {
      onSettled();
    }
    clearError();
    await refreshStatus({ explicit: false, force: true });
    if (shouldRefreshGit) {
      await refreshGitStatus({ explicit: false, force: true });
    }
  } catch (err) {
    if (onSettled) {
      onSettled();
    }
    showError(err);
    if (actionSucceeded) {
      await refreshStatus({ explicit: false, force: true });
      if (shouldRefreshGit) {
        await refreshGitStatus({ explicit: false, force: true });
      }
    }
  } finally {
    active?.finish();
    for (const control of list) {
      control.disabled = false;
    }
    renderMemoryBar();
    renderGateway();
  }
}

function handleRouteToggle(serviceName, targetRoute, toggleGroup) {
  return withCellsInFlight([serviceName], 'route', () =>
    runAction(toggleGroup.querySelectorAll('button'), () => updateRoutes([serviceName], targetRoute), {
      autoReconcile: true,
      activity: {
        title: 'Updating Route',
        target: serviceName,
        message: `Setting Route to ${targetRoute}…`,
      },
    }),
  );
}

function handleUseProfile(profileName, btn) {
  return runAction([btn], () => useProfile(profileName), {
    autoReconcile: true,
    activity: {
      title: 'Applying Profile',
      target: profileName,
      message: 'Applying Profile…',
    },
  });
}

function handleStartServices(services = [], options = {}) {
  const emptyLabel = options.all ? 'All' : 'LOCAL';
  return runStreamingLifecycle('start', services, emptyLabel, 'Starting…', streamStartServices, options);
}

function handleRestartServices(services = [], options = {}) {
  return runStreamingLifecycle('restart', services, 'Managed', 'Restarting…', streamRestartServices, options);
}

function applyLifecycleOutcomes(data) {
  const outcomes = Array.isArray(data?.outcomes) ? data.outcomes : [];
  const rows = state.estate?.services;
  if (outcomes.length === 0 || !Array.isArray(rows)) {
    return false;
  }
  const byName = new Map(rows.map((r) => [r.service, r]));
  let updated = false;
  for (const outcome of outcomes) {
    const row = byName.get(outcome?.service);
    if (!row) {
      continue;
    }
    if (outcome.owner !== undefined) {
      row.owner = outcome.owner;
    }
    if (outcome.provenance !== undefined) {
      row.provenance = outcome.provenance;
    }
    if (outcome.state !== undefined) {
      row.state = outcome.state;
    }
    if (outcome.health !== undefined) {
      row.health = outcome.health;
    }
    if (outcome.pid !== undefined) {
      row.pid = outcome.pid;
    }
    if (outcome.healthEndpoint !== undefined) {
      row.healthEndpoint = outcome.healthEndpoint;
    }
    if (outcome.healthResponse !== undefined) {
      row.healthResponse = outcome.healthResponse;
    }
    updated = true;
  }
  return updated;
}

function runStreamingLifecycle(prefix, services, emptyLabel, initialMessage, streamFn, options = {}) {
  const id = `${prefix}-${++state.startSeq}`;
  const label = services.length > 0 ? services.join(', ') : emptyLabel;
  const initialTargets =
    Array.isArray(options.targetServices) && options.targetServices.length > 0
      ? options.targetServices
      : services;
  const entry = {
    label,
    services,
    targets: new Set(initialTargets),
    all: Boolean(options.all),
    target: label,
    message: initialMessage,
    stream: null,
    historyEntry: null,
  };

  return new Promise((resolve) => {
    let settled = false;
    const finish = () => {
      if (!settled) {
        settled = true;
        resolve();
      }
    };

    entry.stream = streamFn(services, {
      all: Boolean(options.all),
      profile: options.profile || null,
      timeoutSeconds: 30,
      onMeta(payload) {
        if (payload.cliCommand) {
          entry.historyEntry = setCliCommand(payload.cliCommand, { explicit: true });
        }
        if (Array.isArray(payload.targets) && payload.targets.length > 0) {
          entry.targets = new Set(payload.targets);
          renderServices();
        }
      },
      onProgress(payload) {
        entry.target = payload.target || label;
        entry.message = payload.message || initialMessage;
        renderProgressStrip();
      },
      async onDone(payload) {
        if (payload.cliCommand) {
          setCliCommand(payload.cliCommand, {
            explicit: true,
            recordHistory: !entry.historyEntry,
          });
        }
        applyLifecycleOutcomes(payload.data);
        clearError();
        try {
          await refreshStatus({ explicit: false, force: true });
        } finally {
          state.activeStarts.delete(id);
          renderProgressStrip();
          renderServices();
          finish();
        }
      },
      async onError(err) {
        if (entry.historyEntry) {
          entry.historyEntry.errorCode = err instanceof ApiError ? err.code : 'ERROR';
          renderCliHistory();
          showError(err, { recordCliHistory: false });
        } else {
          showError(err);
        }
        try {
          await refreshStatus({ explicit: false, force: true });
        } finally {
          state.activeStarts.delete(id);
          renderProgressStrip();
          renderServices();
          finish();
        }
      },
    });

    state.activeStarts.set(id, entry);
    renderProgressStrip();
    renderServices();
  });
}

function handleStopServices(services = [], triggerBtn = null) {
  const isBulk = services.length === 0;
  return withCellsInFlight(services, 'health', () =>
    runAction([triggerBtn], () => stopServices(services, { all: false, killConflict: false }), {
      activity: {
        title: 'Stopping Processes',
        target: isBulk ? 'Managed' : services.join(', '),
        message: isBulk ? 'Stopping Managed Processes…' : 'Stopping Process…',
      },
    }),
  );
}

/* ---------- Top-Level Views: Services & Fullscreen Logs ---------- */

function renderViewTabs() {
  const isLogs = state.view === 'logs';
  dom.appShell.classList.toggle('mode-logs', isLogs);

  dom.navTabServices.classList.toggle('active', !isLogs);
  dom.navTabServices.setAttribute('aria-selected', String(!isLogs));
  dom.navTabLogs.classList.toggle('active', isLogs);
  dom.navTabLogs.setAttribute('aria-selected', String(isLogs));

  dom.viewServices.hidden = isLogs;
  dom.viewLogs.hidden = !isLogs;

  if (state.logs.targetType === 'gateway') {
    dom.navTabLogsTarget.textContent = '· gateway';
    dom.navTabLogsTarget.hidden = false;
  } else if (state.logs.targetType === 'service' && state.logs.targetService) {
    dom.navTabLogsTarget.textContent = `· ${state.logs.targetService}`;
    dom.navTabLogsTarget.hidden = false;
  } else {
    dom.navTabLogsTarget.textContent = '';
    dom.navTabLogsTarget.hidden = true;
  }
}

function ensureLogsTargetSelected() {
  const services = state.estate?.services || [];
  const gatewayConfigured = Boolean(state.estate?.gateway?.configured);

  if (state.logs.targetType === 'gateway' && gatewayConfigured) {
    return true;
  }
  if (state.logs.targetType === 'service' && state.logs.targetService) {
    if (services.length === 0 || services.some((s) => s.service === state.logs.targetService)) {
      return true;
    }
  }

  const sorted = sortServicesLocalFirst(services);
  const firstPriority = sorted.find(isPriorityService);
  if (firstPriority) {
    state.logs.targetType = 'service';
    state.logs.targetService = firstPriority.service;
    return true;
  }
  if (gatewayConfigured) {
    state.logs.targetType = 'gateway';
    state.logs.targetService = null;
    state.logs.build = false;
    return true;
  }
  if (sorted.length > 0) {
    state.logs.targetType = 'service';
    state.logs.targetService = sorted[0].service;
    return true;
  }
  return false;
}

function switchAppView(view) {
  if (view !== 'services' && view !== 'logs') {
    return;
  }
  if (state.view === view) {
    return;
  }

  if (state.view === 'logs') {
    closeLogStream();
  }

  state.view = view;
  if (view === 'logs') {
    ensureLogsTargetSelected();
    renderViewTabs();
    renderLogsHeader();
    renderLogsSidebar();
    startActiveLogStream();
  } else {
    renderViewTabs();
  }
}

function openLogsView(targetType, serviceName = null, { build = null, git = null, err = null } = {}) {
  const prevTargetType = state.logs.targetType;
  const prevTargetService = state.logs.targetService;
  const prevBuild = state.logs.build;
  const prevGit = state.logs.git;
  const prevErr = state.logs.err;

  state.logs.targetType = targetType;
  state.logs.targetService = targetType === 'service' ? serviceName : null;

  if (targetType === 'gateway') {
    state.logs.build = false;
    state.logs.git = false;
  } else {
    if (build !== null) {
      state.logs.build = Boolean(build);
      if (state.logs.build) state.logs.git = false;
    }
    if (git !== null) {
      state.logs.git = Boolean(git);
      if (state.logs.git) state.logs.build = false;
    }
  }
  if (err !== null) {
    state.logs.err = Boolean(err);
  }

  const wasLogs = state.view === 'logs';
  state.view = 'logs';

  renderViewTabs();
  renderLogsHeader();
  renderLogsSidebar();

  const changed =
    !wasLogs ||
    prevTargetType !== state.logs.targetType ||
    prevTargetService !== state.logs.targetService ||
    prevBuild !== state.logs.build ||
    prevGit !== state.logs.git ||
    prevErr !== state.logs.err ||
    !state.logs.stream;

  if (changed) {
    startActiveLogStream();
  }
}

function renderLogsHeader() {
  const isGateway = state.logs.targetType === 'gateway';
  dom.logsTargetKind.textContent = isGateway ? 'Gateway' : 'Service';
  dom.logsTargetName.textContent = isGateway ? 'gateway' : (state.logs.targetService || '—');
  dom.logsSourceGroup.hidden = isGateway;

  const isServiceSource = !state.logs.build && !state.logs.git;
  dom.btnLogsSourceService.classList.toggle('active', isServiceSource);
  dom.btnLogsSourceService.setAttribute('aria-pressed', String(isServiceSource));
  dom.btnLogsSourceBuild.classList.toggle('active', state.logs.build);
  dom.btnLogsSourceBuild.setAttribute('aria-pressed', String(state.logs.build));
  dom.btnLogsSourceGit.classList.toggle('active', state.logs.git);
  dom.btnLogsSourceGit.setAttribute('aria-pressed', String(state.logs.git));
  dom.btnLogsStdout.classList.toggle('active', !state.logs.err);
  dom.btnLogsStdout.setAttribute('aria-pressed', String(!state.logs.err));
  dom.btnLogsStderr.classList.toggle('active', state.logs.err);
  dom.btnLogsStderr.setAttribute('aria-pressed', String(state.logs.err));
}

function renderLogsSidebar() {
  dom.logsTargetList.replaceChildren();
  const query = state.logs.sidebarQuery;
  const gw = state.estate?.gateway;
  const services = sortServicesLocalFirst(state.estate?.services || []);

  let itemCount = 0;

  if (gw && gw.configured && matchesOrQuery('gateway', query)) {
    const isActive = state.logs.targetType === 'gateway';
    const item = el('button', `logs-target-item${isActive ? ' active' : ''}`);
    item.type = 'button';
    if (isActive) {
      item.setAttribute('aria-current', 'true');
    }
    item.dataset.targetType = 'gateway';

    const left = el('span', 'logs-target-item-left');
    left.append(
      el('span', `target-dot ${targetDotClass(gw.state, gw.health)}`),
      el('span', 'logs-target-item-name', 'gateway'),
    );
    item.append(left);
    item.addEventListener('click', () => openLogsView('gateway', null));
    dom.logsTargetList.append(item);
    itemCount += 1;
  }

  const filteredServices = services.filter((row) => matchesOrQuery(row.service, query));
  if (filteredServices.length > 0 && gw && gw.configured) {
    dom.logsTargetList.append(el('div', 'logs-target-group-label', 'Services'));
  }

  for (const row of filteredServices) {
    const isActive = state.logs.targetType === 'service' && state.logs.targetService === row.service;
    const item = el('button', `logs-target-item${isActive ? ' active' : ''}`);
    item.type = 'button';
    if (isActive) {
      item.setAttribute('aria-current', 'true');
    }
    item.dataset.targetType = 'service';
    item.dataset.service = row.service;

    const left = el('span', 'logs-target-item-left');
    left.append(
      el('span', `target-dot ${targetDotClass(row.state, row.health)}`),
      el('span', 'logs-target-item-name', row.service),
    );
    item.append(left);

    if (row.buildRun?.displayState === 'RUNNING') {
      item.append(el('span', 'logs-target-tag logs-target-tag-building', 'BUILD'));
    } else if (row.route === 'LOCAL') {
      item.append(el('span', 'logs-target-tag logs-target-tag-local', 'LOCAL'));
    }

    item.addEventListener('click', () => openLogsView('service', row.service));
    dom.logsTargetList.append(item);
    itemCount += 1;
  }

  if (itemCount === 0) {
    dom.logsTargetList.append(
      el('div', 'logs-sidebar-empty', query.trim() ? 'No matching targets.' : 'No targets available.'),
    );
  }
}

/* ---------- Detail Drawer: Inspect ---------- */

function openInspectDrawer(serviceName) {
  state.drawer.open = true;
  state.drawer.service = serviceName;

  dom.drawerTargetLabel.textContent = 'Inspect';
  dom.drawerServiceName.textContent = serviceName;
  dom.detailDrawer.hidden = false;

  renderServices();
  loadInspection(serviceName);

  dom.detailDrawer.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
}

function closeDrawer() {
  state.drawer.open = false;
  state.drawer.service = null;
  dom.detailDrawer.hidden = true;
  renderServices();
}

async function loadInspection(serviceName) {
  dom.inspectStatusNote.textContent = 'Running Inspection…';
  dom.btnInspectRefresh.disabled = true;
  const activity = beginActivity({
    title: 'Inspecting Service',
    target: serviceName,
    message: 'Running Inspection…',
  });
  try {
    const payload = await fetchInspect(serviceName);
    if (state.drawer.service !== serviceName) {
      return;
    }
    setCliCommand(payload.cliCommand, { explicit: true });
    renderInspection(payload.data);
    dom.inspectStatusNote.textContent = `Inspected at ${formatClockTime(new Date())}`;
  } catch (err) {
    if (state.drawer.service !== serviceName) {
      return;
    }
    dom.inspectStatusNote.textContent = 'Inspection failed';
    showError(err);
  } finally {
    activity.finish();
    dom.btnInspectRefresh.disabled = false;
  }
}

function renderInspection(report) {
  dom.inspectContent.replaceChildren();

  const grid = el('dl', 'inspect-grid');
  const ownerText = report.provenance ? `${report.owner} (${report.provenance})` : report.owner;
  const items = [
    ['Port', report.port ?? '—'],
    ['Desired Route', report.desiredRoute ?? '—'],
    ['Live Gateway Route', report.liveGatewayRoute ?? '—'],
    ['Owner', ownerText ?? '—'],
    ['Lifecycle State', report.state ?? '—'],
    ['Health Status', report.health ?? '—'],
    ['PID', report.pid ?? '—'],
    ['Uptime', formatUptime(report.uptimeSeconds)],
    ['Stale', report.stale ? 'YES' : 'NO'],
    ['RSS', formatBytes(report.rssBytes)],
    ['Private Bytes', formatBytes(report.privateBytes)],
    ['Health Endpoint', report.healthEndpoint ?? '—'],
    ['Health Response', report.healthResponse || '—'],
    ['Stdout Log Path', report.outLogPath || '—'],
    ['Stderr Log Path', report.errLogPath || '—'],
  ];
  if (report.buildRun) {
    items.push(['Build Run', report.buildRun.displayState]);
    if (report.buildRun.pid !== null && report.buildRun.pid !== undefined) {
      items.push(['Build PID', report.buildRun.pid]);
    }
    if (report.buildRun.exitCode !== null && report.buildRun.exitCode !== undefined) {
      items.push(['Build Exit Code', report.buildRun.exitCode]);
    }
    if (report.buildRun.reason) {
      items.push(['Build Reason', report.buildRun.reason]);
    }
    if (report.buildRun.stdoutLog) {
      items.push(['Build Stdout Log', report.buildRun.stdoutLog]);
    }
    if (report.buildRun.stderrLog) {
      items.push(['Build Stderr Log', report.buildRun.stderrLog]);
    }
  }
  if (report.git) {
    items.push(['Repository', `${report.git.repository} (${report.git.root})`]);
    items.push(['Git Status', report.git.compact || report.git.state]);
    if (report.git.upstream) {
      items.push(['Git Upstream', `${report.git.upstream} (↑${report.git.ahead} ↓${report.git.behind})`]);
    }
    if (report.git.lastFetchedAt) {
      items.push(['Last Fetched', report.git.lastFetchedAt]);
    }
    if (report.git.latestRun) {
      items.push(['Latest Git Run', `${report.git.latestRun.status} (${report.git.latestRun.operation})`]);
      if (report.git.latestRun.reason) {
        items.push(['Git Run Reason', report.git.latestRun.reason]);
      }
      if (report.git.latestRun.stdoutLog) {
        items.push(['Git Stdout Log', report.git.latestRun.stdoutLog]);
      }
      if (report.git.latestRun.stderrLog) {
        items.push(['Git Stderr Log', report.git.latestRun.stderrLog]);
      }
    }
  }

  for (const [label, value] of items) {
    const box = el('div', 'inspect-item');
    box.append(el('dt', '', label), el('dd', '', value));
    grid.append(box);
  }
  dom.inspectContent.append(grid);

  // Command line
  const cmdBlock = el('div', 'inspect-block');
  cmdBlock.append(
    el('span', 'inspect-block-title', 'Command Line'),
    el('pre', 'code-block', report.commandLine || '—'),
  );
  dom.inspectContent.append(cmdBlock);

  // Arguments
  if (Array.isArray(report.arguments) && report.arguments.length > 0) {
    const argsBlock = el('div', 'inspect-block');
    argsBlock.append(
      el('span', 'inspect-block-title', `Arguments (${report.arguments.length})`),
      el('pre', 'code-block', report.arguments.join('\n')),
    );
    dom.inspectContent.append(argsBlock);
  }

  // Context-aware diagnostic commands
  if (Array.isArray(report.diagnosticCommands) && report.diagnosticCommands.length > 0) {
    const diagBlock = el('div', 'inspect-block');
    diagBlock.append(el('span', 'inspect-block-title', 'Diagnostic Commands'));
    const list = el('ul', 'diag-cmd-list');
    for (const item of report.diagnosticCommands) {
      const li = el('li', 'diag-cmd-item');
      const header = el('div', 'diag-cmd-header');
      header.append(el('span', 'diag-cmd-label', item.label || 'Command'));
      if (item.note) {
        header.append(el('span', 'diag-cmd-note muted', item.note));
      }
      const row = el('div', 'diag-cmd-row');
      row.append(el('code', 'diag-cmd-code mono', item.command));
      const copyBtn = el('button', 'btn btn-secondary btn-xs', 'Copy');
      copyBtn.type = 'button';
      copyBtn.title = `Copy ${item.label || 'command'}`;
      copyBtn.addEventListener('click', () => copyTextToClipboard(item.command, copyBtn, 'Copy'));
      row.append(copyBtn);
      li.append(header, row);
      list.append(li);
    }
    diagBlock.append(list);
    dom.inspectContent.append(diagBlock);
  }

  // Parent process chain
  const parentsBlock = el('div', 'inspect-block');
  const chain = Array.isArray(report.parentChain) ? report.parentChain : [];
  parentsBlock.append(el('span', 'inspect-block-title', `Parent Process Chain (${chain.length})`));

  if (chain.length === 0) {
    parentsBlock.append(el('div', 'muted', 'No parent Process information available.'));
  } else {
    const table = el('table', 'parent-table');
    const thead = el('thead');
    const headRow = el('tr');
    headRow.append(el('th', '', 'PID'), el('th', '', 'EXECUTABLE'), el('th', '', 'COMMAND LINE'));
    thead.append(headRow);
    table.append(thead);

    const tbody = el('tbody');
    for (const parent of chain) {
      const tr = el('tr');
      tr.append(
        el('td', '', parent.pid ?? '—'),
        el('td', '', parent.executable || '—'),
        el('td', 'parent-cmd', parent.commandLine || '—'),
      );
      tbody.append(tr);
    }
    table.append(tbody);
    parentsBlock.append(table);
  }
  dom.inspectContent.append(parentsBlock);
}

/* ---------- Live SSE Logs ---------- */

let logsHistoryBannerEl = null;
let logsLinesEl = null;
let pendingLogLines = [];
/** @type {?number} */
let pendingLogFlushRaf = null;

function ensureLogsContainers() {
  if (!logsHistoryBannerEl || !logsLinesEl || !dom.logsOutput.contains(logsLinesEl)) {
    logsHistoryBannerEl = el('div', 'logs-history-banner');
    logsHistoryBannerEl.id = 'logs-history-banner';
    logsHistoryBannerEl.hidden = true;
    logsLinesEl = el('div', 'logs-lines');
    logsLinesEl.id = 'logs-lines';
    dom.logsOutput.replaceChildren(logsHistoryBannerEl, logsLinesEl);
  }
}

function renderLogsHistoryBanner() {
  ensureLogsContainers();
  logsHistoryBannerEl.replaceChildren();

  if (state.logs.entries.length === 0 && !state.logs.hasOlder && !state.logs.truncated) {
    logsHistoryBannerEl.hidden = true;
    return;
  }

  if (state.logs.hasOlder) {
    const btn = el(
      'button',
      'btn btn-secondary btn-xs',
      state.logs.loadingOlder ? 'Loading…' : 'Load older',
    );
    btn.type = 'button';
    btn.id = 'btn-logs-load-older';
    btn.disabled = state.logs.loadingOlder;
    btn.addEventListener('click', () => {
      if (state.logs.autoScroll) {
        setLogsAutoScroll(false);
      }
      loadOlderLogs();
    });
    logsHistoryBannerEl.append(btn);
    logsHistoryBannerEl.hidden = false;
    return;
  }

  if (state.logs.truncated) {
    logsHistoryBannerEl.append(el('span', 'logs-history-marker', 'Log file was reset'));
    logsHistoryBannerEl.hidden = false;
    return;
  }

  if (state.logs.entries.length > 0) {
    logsHistoryBannerEl.append(el('span', 'logs-history-marker', 'Start of log'));
    logsHistoryBannerEl.hidden = false;
    return;
  }

  logsHistoryBannerEl.hidden = true;
}

function runProgrammaticScroll(scrollFn) {
  state.logs.programmaticScroll = true;
  scrollFn();
  window.requestAnimationFrame(() => {
    state.logs.programmaticScroll = false;
  });
}

function scrollLogsToBottom() {
  runProgrammaticScroll(() => {
    dom.logsOutput.scrollTop = dom.logsOutput.scrollHeight;
  });
}

function trimLogsToCap(cap) {
  if (state.logs.entries.length <= cap) {
    return;
  }
  const excess = state.logs.entries.length - cap;
  const query = state.logs.filterQuery;
  ensureLogsContainers();
  for (let i = 0; i < excess; i += 1) {
    const evicted = state.logs.entries[i];
    if (evicted && matchesOrQuery(evicted.line, query) && state.logs.matchedCount > 0) {
      if (logsLinesEl.firstElementChild) {
        logsLinesEl.firstElementChild.remove();
      }
      state.logs.matchedCount = Math.max(0, state.logs.matchedCount - 1);
    }
  }
  state.logs.entries.splice(0, excess);
  if (state.logs.matchedCount === 0 && state.logs.entries.length > 0) {
    logsLinesEl.replaceChildren(el('div', 'log-empty', 'No log lines match the current filter.'));
  }
  updateLogsLineCount();
}

function setLogsAutoScroll(enabled, { scrollToBottom = true } = {}) {
  state.logs.autoScroll = enabled;
  dom.chkLogsAutoscroll.checked = enabled;
  if (enabled) {
    trimLogsToCap(MAX_LOG_LINES);
    if (scrollToBottom) {
      scrollLogsToBottom();
    }
  }
}

function splitRawLogLines(text) {
  if (!text) {
    return [];
  }
  const lines = [];
  let start = 0;
  for (let i = 0; i < text.length; i += 1) {
    if (text.charCodeAt(i) === 10) {
      lines.push(text.slice(start, i + 1));
      start = i + 1;
    }
  }
  if (start < text.length) {
    lines.push(text.slice(start));
  }
  return lines;
}

function setLogsStreamBadge(text, badgeClass) {
  dom.logsStreamStatus.textContent = text;
  dom.logsStreamStatus.className = `badge ${badgeClass}`;
}

function hasActiveLogFilter() {
  return parseOrTerms(state.logs.filterQuery).length > 0;
}

function updateLogsLineCount() {
  const total = state.logs.entries.length;
  if (hasActiveLogFilter()) {
    dom.logsLineCount.textContent = `${state.logs.matchedCount} / ${total} ${total === 1 ? 'line' : 'lines'}`;
  } else {
    dom.logsLineCount.textContent = `${total} ${total === 1 ? 'line' : 'lines'}`;
  }
}

function clearLogsOutput({ resetHistory = false } = {}) {
  ensureLogsContainers();
  cancelPendingLogFlush();
  state.logs.entries = [];
  state.logs.matchedCount = 0;
  if (resetHistory) {
    state.logs.startOffset = 0;
    state.logs.hasOlder = false;
    state.logs.loadingOlder = false;
    state.logs.truncated = false;
  }
  updateLogsLineCount();
  logsLinesEl.replaceChildren(el('div', 'log-empty', 'Waiting for log output…'));
  renderLogsHistoryBanner();
}

function renderFilteredLogs() {
  ensureLogsContainers();
  const query = state.logs.filterQuery;
  const total = state.logs.entries.length;

  if (total === 0) {
    state.logs.matchedCount = 0;
    updateLogsLineCount();
    logsLinesEl.replaceChildren(el('div', 'log-empty', 'Waiting for log output…'));
    renderLogsHistoryBanner();
    return;
  }

  const fragment = document.createDocumentFragment();
  let matched = 0;
  for (const entry of state.logs.entries) {
    if (matchesOrQuery(entry.line, query)) {
      fragment.append(el('div', entry.stderr ? 'log-line log-line-err' : 'log-line', entry.line));
      matched += 1;
    }
  }

  state.logs.matchedCount = matched;
  updateLogsLineCount();

  if (matched === 0) {
    logsLinesEl.replaceChildren(el('div', 'log-empty', 'No log lines match the current filter.'));
  } else {
    logsLinesEl.replaceChildren(fragment);
  }
  renderLogsHistoryBanner();
}

function cancelPendingLogFlush() {
  pendingLogLines = [];
  if (pendingLogFlushRaf !== null) {
    window.cancelAnimationFrame(pendingLogFlushRaf);
    pendingLogFlushRaf = null;
  }
}

function flushPendingLogLines() {
  pendingLogFlushRaf = null;
  if (pendingLogLines.length === 0) {
    return;
  }
  ensureLogsContainers();
  const batch = pendingLogLines;
  pendingLogLines = [];

  const prevTotal = state.logs.entries.length;
  const query = state.logs.filterQuery;
  const frag = document.createDocumentFragment();
  let addedMatched = 0;

  for (const item of batch) {
    const entry = { line: item.line, stderr: item.isStderr };
    state.logs.entries.push(entry);
    if (matchesOrQuery(entry.line, query)) {
      frag.append(el('div', entry.stderr ? 'log-line log-line-err' : 'log-line', entry.line));
      addedMatched += 1;
    }
  }

  if (addedMatched > 0) {
    if (state.logs.matchedCount === 0) {
      logsLinesEl.replaceChildren();
    }
    logsLinesEl.append(frag);
    state.logs.matchedCount += addedMatched;
  } else if (state.logs.matchedCount === 0 && state.logs.entries.length > 0) {
    logsLinesEl.replaceChildren(el('div', 'log-empty', 'No log lines match the current filter.'));
  }

  const activeCap = state.logs.autoScroll ? MAX_LOG_LINES : MAX_PAUSED_LOG_LINES;
  trimLogsToCap(activeCap);
  updateLogsLineCount();

  if (prevTotal === 0) {
    renderLogsHistoryBanner();
  }

  if (state.logs.autoScroll) {
    scrollLogsToBottom();
  }
}

function appendLogLine(line, isStderr) {
  pendingLogLines.push({ line, isStderr });
  if (pendingLogFlushRaf === null) {
    pendingLogFlushRaf = window.requestAnimationFrame(flushPendingLogLines);
  }
}

async function loadOlderLogs() {
  if (state.view !== 'logs' || !state.logs.targetType) {
    return;
  }
  if (!state.logs.hasOlder || state.logs.loadingOlder || state.logs.startOffset <= 0) {
    return;
  }
  const seq = state.logs.streamSeq;
  const beforeOffset = state.logs.startOffset;
  const isStderr = state.logs.err;

  state.logs.loadingOlder = true;
  renderLogsHistoryBanner();

  try {
    const payload =
      state.logs.targetType === 'gateway'
        ? await fetchGatewayLogs({
            lines: OLDER_LOG_PAGE_LINES,
            err: isStderr,
            beforeOffset,
          })
        : await fetchServiceLogs(state.logs.targetService, {
            lines: OLDER_LOG_PAGE_LINES,
            err: isStderr,
            build: state.logs.build,
            git: state.logs.git,
            beforeOffset,
          });

    if (seq !== state.logs.streamSeq) {
      return;
    }

    const data = payload?.data || {};
    state.logs.startOffset = typeof data.startOffset === 'number' ? data.startOffset : 0;
    state.logs.hasOlder = Boolean(data.hasOlder);
    state.logs.truncated = Boolean(data.truncated);
    state.logs.loadingOlder = false;

    const olderLines = splitRawLogLines(data.text || '');
    const prevScrollHeight = dom.logsOutput.scrollHeight;
    const prevScrollTop = dom.logsOutput.scrollTop;

    ensureLogsContainers();
    if (olderLines.length > 0) {
      const olderEntries = olderLines.map((line) => ({ line, stderr: isStderr }));
      state.logs.entries = olderEntries.concat(state.logs.entries);

      const query = state.logs.filterQuery;
      const frag = document.createDocumentFragment();
      let addedMatched = 0;
      for (const entry of olderEntries) {
        if (matchesOrQuery(entry.line, query)) {
          frag.append(el('div', entry.stderr ? 'log-line log-line-err' : 'log-line', entry.line));
          addedMatched += 1;
        }
      }
      if (addedMatched > 0) {
        if (state.logs.matchedCount === 0) {
          logsLinesEl.replaceChildren();
        }
        logsLinesEl.prepend(frag);
        state.logs.matchedCount += addedMatched;
      } else if (state.logs.matchedCount === 0) {
        logsLinesEl.replaceChildren(el('div', 'log-empty', 'No log lines match the current filter.'));
      }
      updateLogsLineCount();
    }

    renderLogsHistoryBanner();

    const heightDelta = dom.logsOutput.scrollHeight - prevScrollHeight;
    if (heightDelta !== 0) {
      runProgrammaticScroll(() => {
        dom.logsOutput.scrollTop = Math.max(0, prevScrollTop + heightDelta);
      });
    }
  } catch (err) {
    if (seq !== state.logs.streamSeq) {
      return;
    }
    state.logs.loadingOlder = false;
    renderLogsHistoryBanner();
    showError(err);
  }
}

function closeLogStream() {
  state.logs.streamSeq += 1;
  state.logs.loadingOlder = false;
  cancelPendingLogFlush();
  if (state.logs.stream) {
    state.logs.stream.close();
    state.logs.stream = null;
  }
  dom.btnLogsReconnect.hidden = true;
  setLogsStreamBadge('Disconnected', 'badge-neutral');
}

function closePillMenu() {
  if (!state.pillMenu.open) return;
  state.pillMenu.open = false;
  state.pillMenu.kind = null;
  state.pillMenu.service = null;
  dom.pillActionMenu.hidden = true;
  dom.pillActionMenu.replaceChildren();
}

function addPillMenuItem(label, { danger = false, disabled = false, title = '', action = '', onClick } = {}) {
  const btn = el('button', `pill-menu-item${danger ? ' pill-menu-item-danger' : ''}`, label);
  btn.type = 'button';
  btn.setAttribute('role', 'menuitem');
  btn.disabled = disabled;
  if (title) btn.title = title;
  if (action) btn.dataset.action = action;
  btn.addEventListener('click', (event) => {
    event.stopPropagation();
    closePillMenu();
    if (onClick) onClick(btn);
  });
  dom.pillActionMenu.append(btn);
}

function openPillMenu(kind, row, anchorEl) {
  if (state.pillMenu.open && state.pillMenu.kind === kind && state.pillMenu.service === row.service) {
    closePillMenu();
    return;
  }
  dom.pillActionMenu.replaceChildren();
  state.pillMenu.open = true;
  state.pillMenu.kind = kind;
  state.pillMenu.service = row.service;

  if (kind === 'health') {
    dom.pillActionMenu.append(el('div', 'pill-menu-header mono', `Process · ${row.service}`));
    const starting = isServiceStarting(row.service);
    const isStopping = row.state === 'STOPPING' || (isCellInFlight(row.service, 'health') && !starting);
    addPillMenuItem(starting ? 'Starting…' : 'Start', {
      disabled: starting || isStopping,
      action: 'start',
      title: isStopping ? `${row.service} is currently stopping` : `Start ${row.service}`,
      onClick: () => handleStartServices([row.service]),
    });
    if (row.owner === 'MANAGED') {
      addPillMenuItem('Restart', {
        disabled: starting || isStopping,
        action: 'restart',
        title: row.stale
          ? `Restart stale Managed Process for ${row.service}`
          : `Restart Managed Process for ${row.service}`,
        onClick: () => handleRestartServices([row.service]),
      });
    }
    if (row.owner === 'CONFLICT') {
      addPillMenuItem('Kill Conflict…', {
        danger: true,
        action: 'kill-conflict',
        title: `Inspect and kill conflicting Process on port ${row.port ?? ''}`,
        onClick: () => openConflictDialog(row.service),
      });
    } else {
      const canStop = row.owner === 'MANAGED' && !isStopping;
      const stopTitle =
        row.owner === 'MANAGED'
          ? isStopping
            ? `Stopping ${row.service}…`
            : `Stop Managed Process for ${row.service}`
          : row.owner === 'UNMANAGED'
            ? 'Unmanaged Process — never killed by procomp'
            : 'No running Process';
      addPillMenuItem(isStopping ? 'Stopping…' : 'Stop', {
        disabled: !canStop,
        action: 'stop',
        title: stopTitle,
        onClick: (btn) => handleStopServices([row.service], btn),
      });
    }
    dom.pillActionMenu.append(el('div', 'pill-menu-divider'));
    addPillMenuItem('Inspect', {
      action: 'inspect',
      title: `Inspect ${row.service}`,
      onClick: () => openInspectDrawer(row.service),
    });
    addPillMenuItem('Logs', {
      action: 'logs',
      title: `Stream live Logs for ${row.service}`,
      onClick: () => openLogsView('service', row.service, { build: false, git: false }),
    });
  } else if (kind === 'build') {
    const buildRunState = row.buildRun?.displayState || 'NO_BUILDER';
    dom.pillActionMenu.append(el('div', 'pill-menu-header mono', `Build · ${row.service}`));
    if (buildRunState === 'RUNNING') {
      addPillMenuItem('Cancel Build', {
        danger: true,
        action: 'cancel-build',
        title: `Cancel active Build Run for ${row.service}`,
        onClick: (btn) => handleCancelBuild(row.service, btn),
      });
    } else if (buildRunState === 'UNKNOWN') {
      addPillMenuItem('Force Build', {
        action: 'build',
        title: `Clear UNKNOWN Build Run and rebuild ${row.service}`,
        onClick: (btn) => handleBuildService(row.service, true, btn),
      });
    } else {
      addPillMenuItem('Build', {
        action: 'build',
        title: `Build ${row.service}`,
        onClick: (btn) => handleBuildService(row.service, false, btn),
      });
    }
    if (hasBuildRunLogs(buildRunState)) {
      dom.pillActionMenu.append(el('div', 'pill-menu-divider'));
      addPillMenuItem('Build Logs', {
        action: 'build-logs',
        title: `View Build logs for ${row.service}`,
        onClick: () => openLogsView('service', row.service, { build: true, git: false, err: false }),
      });
    }
  } else if (kind === 'git' && row.git) {
    const git = row.git;
    const sharedSuffix = git.services && git.services.length > 1 ? ` (${git.services.length} services)` : '';
    dom.pillActionMenu.append(el('div', 'pill-menu-header mono', `Git · ${git.repository}${sharedSuffix}`));
    const gitRunning = git.latestRun?.status === 'RUNNING';
    if (gitRunning) {
      addPillMenuItem('Cancel Git', {
        danger: true,
        action: 'git-cancel',
        title: `Cancel running Git Run for ${git.repository}`,
        onClick: (btn) =>
          runAction([btn], () => gitCancel([git.repository]), {
            activity: {
              gitRepo: git.repository,
              title: 'Canceling Git Run',
              target: git.repository,
              message: 'Canceling Git Run…',
            },
          }),
      });
    } else if (git.state === 'NOT_CLONED') {
      addPillMenuItem('Clone', {
        action: 'git-clone',
        title: `Clone Repository ${git.repository}`,
        onClick: (btn) =>
          runAction([btn], () => gitClone([git.repository]), {
            activity: {
              gitRepo: git.repository,
              title: 'Cloning Repositories',
              target: git.repository,
              message: 'Cloning Repository…',
            },
          }),
      });
    } else if (git.state === 'CLONED') {
      addPillMenuItem('Fetch', {
        action: 'git-fetch',
        title: `Fetch Repository ${git.repository}`,
        onClick: (btn) =>
          runAction([btn], () => gitFetch([git.repository]), {
            activity: {
              gitRepo: git.repository,
              title: 'Fetching Repositories',
              target: git.repository,
              message: 'Fetching Repository…',
            },
          }),
      });
      addPillMenuItem('Pull', {
        disabled: Boolean(git.dirty),
        action: 'git-pull',
        title: git.dirty
          ? `Cannot pull ${git.repository}: working tree is dirty`
          : `Fast-forward pull Repository ${git.repository}`,
        onClick: (btn) =>
          runAction([btn], () => gitPull([git.repository]), {
            activity: {
              gitRepo: git.repository,
              title: 'Pulling Repositories',
              target: git.repository,
              message: 'Pulling Repository…',
            },
          }),
      });
      addPillMenuItem('Switch…', {
        action: 'git-switch',
        title: `Switch branch for Repository ${git.repository}`,
        onClick: () => openGitSwitchDialog(git.repository, row.service),
      });
      addPillMenuItem('Stash (incl. untracked)', {
        disabled: !git.dirty,
        action: 'git-stash',
        title: git.dirty
          ? `Stash uncommitted and untracked changes in Repository ${git.repository}`
          : `Working tree for ${git.repository} is clean`,
        onClick: (btn) =>
          runAction([btn], () => gitStash({ targets: [git.repository], includeUntracked: true }), {
            activity: {
              gitRepo: git.repository,
              title: 'Stashing Repositories',
              target: git.repository,
              message: 'Stashing changes…',
            },
          }),
      });
    }
    if (git.latestRun) {
      dom.pillActionMenu.append(el('div', 'pill-menu-divider'));
      addPillMenuItem('Git Logs', {
        action: 'git-logs',
        title: `View Git logs for ${git.repository}`,
        onClick: () => openLogsView('service', row.service, { build: false, git: true, err: false }),
      });
    }
  }

  dom.pillActionMenu.hidden = false;
  const rect = anchorEl.getBoundingClientRect();
  const menuRect = dom.pillActionMenu.getBoundingClientRect();
  const top = Math.min(rect.bottom + 4, window.innerHeight - menuRect.height - 8);
  const left = Math.min(rect.left, window.innerWidth - menuRect.width - 8);
  dom.pillActionMenu.style.top = `${Math.max(8, top)}px`;
  dom.pillActionMenu.style.left = `${Math.max(8, left)}px`;
}

function buildBadgeClass(displayState) {
  switch (displayState) {
    case 'SUCCEEDED':
    case 'ARTIFACT_PRESENT':
      return 'badge-healthy';
    case 'RUNNING':
    case 'QUEUED':
      return 'badge-starting';
    case 'FAILED':
    case 'UNKNOWN':
      return 'badge-danger';
    default:
      return 'badge-neutral';
  }
}

function gitBadgeClass(git) {
  if (!git) return 'badge-neutral';
  if (git.latestRun?.status === 'RUNNING') return 'badge-starting';
  if (git.latestRun?.status === 'UNKNOWN' || git.state === 'NOT_GIT') return 'badge-danger';
  if (git.state === 'NOT_CLONED') return 'badge-neutral';
  if (git.dirty || git.fetchAgeWarning) return 'badge-stale';
  if (git.behind > 0) return 'badge-starting';
  return 'badge-healthy';
}

async function openGitSwitchDialog(repoName, serviceName) {
  state.gitSwitch.repository = repoName;
  state.gitSwitch.services = [];
  state.gitSwitch.dirty = false;
  state.gitSwitch.branches = [];
  state.gitSwitch.selectedBranch = null;
  state.gitSwitch.filter = '';

  dom.gitSwitchRepoName.textContent = repoName;
  dom.gitSwitchServices.textContent = '';
  dom.gitSwitchFetched.textContent = '';
  dom.gitSwitchFilter.value = '';
  dom.gitSwitchError.hidden = true;
  dom.gitSwitchDirtyBanner.hidden = true;
  dom.gitSwitchBranchList.replaceChildren();
  dom.gitSwitchLoading.hidden = false;
  dom.btnGitSwitchConfirm.disabled = true;

  if (!dom.gitSwitchDialog.open) {
    dom.gitSwitchDialog.showModal();
  }
  await loadGitSwitchBranches(repoName);
}

async function loadGitSwitchBranches(repoName) {
  dom.gitSwitchLoading.hidden = false;
  dom.gitSwitchError.hidden = true;
  try {
    const payload = await fetchGitBranches(repoName);
    if (payload.cliCommand) {
      setCliCommand(payload.cliCommand, { explicit: true });
    }
    const data = payload.data;
    state.gitSwitch.services = data.services || [];
    state.gitSwitch.dirty = Boolean(data.dirty);
    state.gitSwitch.branches = data.branches || [];

    dom.gitSwitchServices.textContent =
      state.gitSwitch.services.length > 0
        ? ` (shared by: ${state.gitSwitch.services.join(', ')})`
        : '';
    dom.gitSwitchFetched.textContent = data.lastFetchedAt
      ? `Fetched: ${data.lastFetchedAt.replace('T', ' ').slice(0, 16)}Z`
      : 'Never fetched';

    if (state.gitSwitch.dirty) {
      dom.gitSwitchDirtySummary.textContent =
        `Working tree has uncommitted or untracked changes (${data.stagedCount || 0} staged, ${data.unstagedCount || 0} modified, ${data.untrackedCount || 0} untracked). Stash before switching.`;
      dom.gitSwitchDirtyBanner.hidden = false;
    } else {
      dom.gitSwitchDirtyBanner.hidden = true;
    }
    dom.btnGitSwitchDefault.disabled = state.gitSwitch.dirty;
    renderGitSwitchBranchList();
  } catch (err) {
    dom.gitSwitchError.textContent = err instanceof Error ? err.message : String(err);
    dom.gitSwitchError.hidden = false;
  } finally {
    dom.gitSwitchLoading.hidden = true;
  }
}

function renderGitSwitchBranchList() {
  dom.gitSwitchBranchList.replaceChildren();
  const q = state.gitSwitch.filter.trim().toLowerCase();
  const filtered = state.gitSwitch.branches.filter((b) =>
    !q || b.name.toLowerCase().includes(q) || (b.shortSubject || '').toLowerCase().includes(q),
  );
  if (filtered.length === 0) {
    dom.gitSwitchBranchList.append(el('div', 'muted git-branch-empty', 'No matching branches.'));
  } else {
    for (const b of filtered) {
      const isSelected = state.gitSwitch.selectedBranch === b.name;
      const btn = el('button', `git-branch-item${isSelected ? ' selected' : ''}${b.current ? ' current' : ''}`);
      btn.type = 'button';
      btn.setAttribute('role', 'option');
      btn.setAttribute('aria-selected', String(isSelected));
      const top = el('div', 'git-branch-top');
      top.append(
        el('span', 'mono git-branch-name', (b.current ? '* ' : '') + b.name),
        el('span', 'badge badge-neutral git-branch-origin', b.origin),
        el('span', 'mono muted git-branch-date', (b.lastCommitAt || '').replace('T', ' ').slice(0, 16) + 'Z'),
      );
      btn.append(top);
      if (b.shortSubject) {
        btn.append(el('div', 'muted git-branch-subject', b.shortSubject));
      }
      btn.addEventListener('click', () => {
        state.gitSwitch.selectedBranch = b.name;
        renderGitSwitchBranchList();
      });
      dom.gitSwitchBranchList.append(btn);
    }
  }
  dom.btnGitSwitchConfirm.disabled = state.gitSwitch.dirty || !state.gitSwitch.selectedBranch;
}

function closeGitSwitchDialog() {
  if (dom.gitSwitchDialog.open) {
    dom.gitSwitchDialog.close();
  }
  state.gitSwitch.repository = null;
}

async function handleGitSwitchFetch() {
  const repo = state.gitSwitch.repository;
  if (!repo) return;
  dom.btnGitSwitchFetch.disabled = true;
  dom.gitSwitchError.hidden = true;
  const activity = beginActivity({
    gitRepo: repo,
    title: 'Fetching Repositories',
    target: repo,
    message: 'Fetching Repository…',
  });
  try {
    const payload = await gitFetch([repo]);
    if (payload.cliCommand) setCliCommand(payload.cliCommand, { explicit: true });
    await loadGitSwitchBranches(repo);
    await Promise.all([
      refreshStatus({ explicit: false }),
      refreshGitStatus({ explicit: false, force: true }),
    ]);
  } catch (err) {
    dom.gitSwitchError.textContent = err instanceof Error ? err.message : String(err);
    dom.gitSwitchError.hidden = false;
  } finally {
    activity.finish();
    dom.btnGitSwitchFetch.disabled = false;
  }
}

async function handleGitSwitchStash() {
  const repo = state.gitSwitch.repository;
  if (!repo) return;
  dom.btnGitSwitchStash.disabled = true;
  dom.gitSwitchError.hidden = true;
  const activity = beginActivity({
    gitRepo: repo,
    title: 'Stashing Repositories',
    target: repo,
    message: 'Stashing changes…',
  });
  try {
    const payload = await gitStash({ targets: [repo], includeUntracked: true });
    if (payload.cliCommand) setCliCommand(payload.cliCommand, { explicit: true });
    await loadGitSwitchBranches(repo);
    await Promise.all([
      refreshStatus({ explicit: false }),
      refreshGitStatus({ explicit: false, force: true }),
    ]);
  } catch (err) {
    dom.gitSwitchError.textContent = err instanceof Error ? err.message : String(err);
    dom.gitSwitchError.hidden = false;
  } finally {
    activity.finish();
    dom.btnGitSwitchStash.disabled = false;
  }
}

async function handleGitSwitchExecute(useDefault) {
  const repo = state.gitSwitch.repository;
  if (!repo) return;
  const branch = useDefault ? null : state.gitSwitch.selectedBranch;
  if (!useDefault && !branch) return;
  dom.btnGitSwitchConfirm.disabled = true;
  dom.btnGitSwitchDefault.disabled = true;
  dom.gitSwitchError.hidden = true;
  const activity = beginActivity({
    gitRepo: repo,
    title: 'Switching Branch',
    target: repo,
    message: useDefault ? 'Switching to default branch…' : `Switching to ${branch}…`,
  });
  try {
    const payload = await gitSwitch({ branch, useDefault, targets: [repo] });
    if (payload.cliCommand) setCliCommand(payload.cliCommand, { explicit: true });
    closeGitSwitchDialog();
    await Promise.all([
      refreshStatus({ explicit: false }),
      refreshGitStatus({ explicit: false, force: true }),
    ]);
  } catch (err) {
    dom.gitSwitchError.textContent = err instanceof Error ? err.message : String(err);
    dom.gitSwitchError.hidden = false;
    await loadGitSwitchBranches(repo);
  } finally {
    activity.finish();
  }
}

function handleBuildService(serviceName, force, button) {
  return withCellsInFlight([serviceName], 'build', () =>
    runAction([button], () => buildService(serviceName, { force }), {
      activity: {
        buildService: serviceName,
        title: 'Building Services',
        target: serviceName,
        message: force ? 'Starting forced Build Run…' : 'Starting Build Run…',
      },
    }),
  );
}

function handleCancelBuild(serviceName, button) {
  return withCellsInFlight([serviceName], 'build', () =>
    runAction([button], () => cancelBuild(serviceName), {
      activity: {
        buildService: serviceName,
        title: 'Canceling Build',
        target: serviceName,
        message: 'Canceling Build Run…',
      },
    }),
  );
}

function startActiveLogStream() {
  if (state.view !== 'logs' || !state.logs.targetType) {
    return;
  }
  closeLogStream();
  const seq = ++state.logs.streamSeq;
  clearLogsOutput({ resetHistory: true });
  setLogsAutoScroll(true, { scrollToBottom: false });
  renderLogsHeader();
  dom.btnLogsReconnect.hidden = true;
  setLogsStreamBadge('Connecting…', 'badge-starting');

  let logHistoryEntry = null;
  const handlers = {
    lines: INITIAL_LOG_LINES,
    err: state.logs.err,
    build: state.logs.build,
    git: state.logs.git,
    onOpen() {
      if (seq !== state.logs.streamSeq) {
        return;
      }
      dom.btnLogsReconnect.hidden = true;
      setLogsStreamBadge('Streaming', 'badge-healthy');
    },
    onMeta(payload) {
      if (seq !== state.logs.streamSeq) {
        return;
      }
      if (payload.cliCommand) {
        logHistoryEntry = setCliCommand(payload.cliCommand, { explicit: true });
      }
      if (typeof payload.startOffset === 'number') {
        state.logs.startOffset = payload.startOffset;
      }
      if (typeof payload.hasOlder === 'boolean') {
        state.logs.hasOlder = payload.hasOlder;
      }
      state.logs.truncated = false;
      renderLogsHistoryBanner();
      dom.btnLogsReconnect.hidden = true;
      setLogsStreamBadge('Streaming', 'badge-healthy');
    },
    onLog(payload) {
      if (seq !== state.logs.streamSeq) {
        return;
      }
      appendLogLine(payload.line ?? '', Boolean(payload.stderr));
    },
    onError(err) {
      if (seq !== state.logs.streamSeq) {
        return;
      }
      state.logs.stream = null;
      dom.btnLogsReconnect.hidden = false;
      if (err) {
        setLogsStreamBadge('Error', 'badge-danger');
        if (logHistoryEntry) {
          logHistoryEntry.errorCode = err instanceof ApiError ? err.code : 'ERROR';
          renderCliHistory();
          showError(err, { recordCliHistory: false });
        } else {
          showError(err);
        }
      } else {
        setLogsStreamBadge('Disconnected', 'badge-neutral');
      }
    },
  };

  if (state.logs.targetType === 'gateway') {
    state.logs.stream = streamGatewayLogs(handlers);
  } else if (state.logs.targetService) {
    state.logs.stream = streamServiceLogs(state.logs.targetService, handlers);
  }
}

/* ---------- Conflict Kill Confirmation <dialog> ---------- */

async function openConflictDialog(serviceName) {
  state.conflictService = serviceName;
  dom.conflictServiceName.textContent = serviceName;
  dom.conflictCliPreview.textContent = 'Loading CLI command…';
  dom.conflictLoading.hidden = false;
  dom.conflictError.hidden = true;
  dom.conflictDetails.hidden = true;
  dom.btnConflictConfirm.disabled = true;

  if (typeof dom.conflictDialog.showModal === 'function') {
    dom.conflictDialog.showModal();
  } else {
    dom.conflictDialog.setAttribute('open', '');
  }
  dom.btnConflictCancel.focus();

  try {
    const payload = await fetchInspect(serviceName);
    if (state.conflictService !== serviceName) {
      return;
    }
    const report = payload.data;
    dom.conflictPort.textContent = report.port ?? '—';
    dom.conflictPid.textContent = report.pid ?? '—';
    dom.conflictCmdline.textContent = report.commandLine || '—';
    const parents = Array.isArray(report.parentChain) ? report.parentChain : [];
    dom.conflictParents.textContent =
      parents.length > 0
        ? parents.map((p) => `${p.pid} (${p.executable || p.commandLine || 'unknown'})`).join(' ← ')
        : '—';
    dom.conflictCliPreview.textContent = payload.killConflictCliCommand || '—';

    dom.conflictLoading.hidden = true;
    dom.conflictDetails.hidden = false;
    dom.btnConflictConfirm.disabled = report.owner !== 'CONFLICT';
  } catch (err) {
    if (state.conflictService !== serviceName) {
      return;
    }
    dom.conflictLoading.hidden = true;
    dom.conflictCliPreview.textContent = '(unavailable — inspection failed)';
    dom.conflictError.textContent = err instanceof Error ? err.message : String(err);
    dom.conflictError.hidden = false;
    dom.btnConflictConfirm.disabled = true;
  }
}

function closeConflictDialog() {
  state.conflictService = null;
  if (dom.conflictDialog.open) {
    dom.conflictDialog.close();
  }
}

function confirmConflictKill() {
  const serviceName = state.conflictService;
  if (!serviceName) {
    return;
  }
  return runAction(
    [dom.btnConflictConfirm],
    () => stopServices([serviceName], { all: false, killConflict: true }),
    {
      onSettled: closeConflictDialog,
      activity: {
        title: 'Stopping Conflicting Process',
        target: serviceName,
        message: 'Terminating conflicting Process…',
      },
    },
  );
}

/* ---------- Clipboard Copy ---------- */

async function copyTextToClipboard(text, buttonEl, defaultLabel = 'Copy') {
  if (!text) {
    return;
  }
  try {
    if (navigator.clipboard && navigator.clipboard.writeText) {
      await navigator.clipboard.writeText(text);
    } else {
      const textarea = document.createElement('textarea');
      textarea.value = text;
      textarea.style.position = 'fixed';
      textarea.style.opacity = '0';
      document.body.append(textarea);
      textarea.select();
      document.execCommand('copy');
      textarea.remove();
    }
    if (buttonEl) {
      buttonEl.textContent = 'Copied';
      window.setTimeout(() => {
        buttonEl.textContent = defaultLabel;
      }, 1500);
    }
  } catch {
    if (buttonEl) {
      buttonEl.textContent = 'Copy failed';
      window.setTimeout(() => {
        buttonEl.textContent = defaultLabel;
      }, 1500);
    }
  }
}

function copyCliCommand() {
  const text = dom.cliCommandEcho.textContent || '';
  return copyTextToClipboard(text, dom.btnCopyCli, 'Copy');
}

function copyCliHistory() {
  if (state.cliHistory.length === 0) {
    return;
  }
  const text = state.cliHistory.map((item) => item.command).join('\n');
  return copyTextToClipboard(text, dom.btnCopyCliHistory, 'Copy All');
}

/* ---------- Profile Create / Edit / Delete Dialog ---------- */

function validateProfileNameClient(name) {
  if (!name || name.trim().length === 0) {
    return 'Profile name is required.';
  }
  if (name.startsWith('-')) {
    return "Profile name must not start with '-'.";
  }
  if (/[\s/\\]/.test(name)) {
    return "Profile name must not contain whitespace, '/', or '\\'.";
  }
  return null;
}

function getCheckedProfileServices() {
  const checked = [];
  for (const input of dom.profileServicesList.querySelectorAll('input[type="checkbox"]')) {
    if (input.checked) {
      checked.push(input.value);
    }
  }
  return checked;
}

function populateProfileServiceCheckboxes(selectedServices) {
  dom.profileServicesList.replaceChildren();
  const selectedSet = new Set(selectedServices);
  const services = state.estate?.services || [];
  if (services.length === 0) {
    dom.profileServicesList.append(el('span', 'muted', 'No Services configured'));
    return;
  }
  for (const svc of services) {
    const label = el('label', 'profile-service-option');
    const checkbox = document.createElement('input');
    checkbox.type = 'checkbox';
    checkbox.value = svc.service;
    checkbox.checked = selectedSet.has(svc.service);
    checkbox.addEventListener('change', updateProfileDialogState);
    label.append(checkbox, el('span', '', svc.service));
    dom.profileServicesList.append(label);
  }
}

function setAllProfileServiceCheckboxes(checked) {
  for (const input of dom.profileServicesList.querySelectorAll('input[type="checkbox"]')) {
    input.checked = checked;
  }
  updateProfileDialogState();
}

function openCreateProfileDialog() {
  state.profileDialog = {
    mode: 'create',
    originalName: null,
    submitting: false,
  };
  dom.profileDialogTitle.textContent = 'Save Profile';
  dom.profileNameInput.value = '';
  dom.profileNameInput.disabled = false;
  dom.btnProfileDelete.hidden = true;
  hideProfileDeleteConfirm();
  dom.profileDialogError.hidden = true;
  populateProfileServiceCheckboxes(getCurrentLocalServices());
  updateProfileDialogState();
  if (!dom.profileDialog.open) {
    dom.profileDialog.showModal();
  }
  dom.profileNameInput.focus();
}

function openEditProfileDialog(profile) {
  state.profileDialog = {
    mode: 'edit',
    originalName: profile.name,
    submitting: false,
  };
  dom.profileDialogTitle.textContent = `Edit Profile: ${profile.name}`;
  dom.profileNameInput.value = profile.name;
  dom.profileNameInput.disabled = true;
  dom.btnProfileDelete.hidden = false;
  hideProfileDeleteConfirm();
  dom.profileDialogError.hidden = true;
  populateProfileServiceCheckboxes(Array.isArray(profile.local) ? profile.local : []);
  updateProfileDialogState();
  if (!dom.profileDialog.open) {
    dom.profileDialog.showModal();
  }
}

function closeProfileDialog() {
  hideProfileDeleteConfirm();
  if (dom.profileDialog.open) {
    dom.profileDialog.close();
  }
}

function showProfileDeleteConfirm() {
  const name = state.profileDialog.originalName;
  if (!name) {
    return;
  }
  dom.profileDeleteConfirmText.textContent = `Delete Profile '${name}' from procomp.json?`;
  dom.profileDeleteConfirm.hidden = false;
  dom.profileCliPreview.textContent = `procomp profile delete ${name}`;
}

function hideProfileDeleteConfirm() {
  dom.profileDeleteConfirm.hidden = true;
  if (dom.profileDialog.open) {
    updateProfileDialogState();
  }
}

function isSnapshotMode() {
  return (
    state.profileDialog.mode === 'create' &&
    sameServiceSet(getCheckedProfileServices(), getCurrentLocalServices())
  );
}

function updateProfileDialogState() {
  const rawName = dom.profileNameInput.value;
  const selected = getCheckedProfileServices();
  dom.profileSelectedCount.textContent = `(${selected.length} selected)`;

  const nameError = state.profileDialog.mode === 'create' ? validateProfileNameClient(rawName) : null;
  if (state.profileDialog.mode === 'create' && rawName.length > 0 && nameError !== null) {
    dom.profileDialogError.textContent = nameError;
    dom.profileDialogError.hidden = false;
  } else if (state.profileDialog.mode === 'create' && !state.profileDialog.submitting) {
    dom.profileDialogError.hidden = true;
  }

  const existingNames = new Set((state.profiles || []).map((p) => p.name));
  const willOverwrite =
    state.profileDialog.mode === 'create' && nameError === null && existingNames.has(rawName);
  if (willOverwrite) {
    dom.profileOverwriteWarning.textContent = `Profile '${rawName}' already exists. Saving will overwrite it in procomp.json.`;
    dom.profileOverwriteWarning.hidden = false;
  } else {
    dom.profileOverwriteWarning.hidden = true;
  }

  const displayName = rawName.length > 0 ? rawName : '<name>';
  if (!dom.profileDeleteConfirm.hidden && state.profileDialog.originalName) {
    dom.profileCliPreview.textContent = `procomp profile delete ${state.profileDialog.originalName}`;
  } else if (isSnapshotMode()) {
    dom.profileCliPreview.textContent = `procomp profile save ${displayName}`;
  } else if (selected.length === 0) {
    dom.profileCliPreview.textContent = `procomp profile save ${displayName} --none`;
  } else {
    dom.profileCliPreview.textContent = `procomp profile save ${displayName} ${selected.join(' ')}`;
  }

  dom.btnProfileSave.disabled = state.profileDialog.submitting || nameError !== null;
  dom.btnProfileSave.textContent = willOverwrite ? 'Overwrite Profile' : 'Save Profile';
}

async function runProfileDialogMutation(actionFn, disabledControls, activity = null) {
  state.profileDialog.submitting = true;
  dom.profileDialogError.hidden = true;
  for (const control of disabledControls) {
    control.disabled = true;
  }
  const active = activity ? beginActivity(activity) : null;
  try {
    const payload = await actionFn();
    if (payload && payload.cliCommand) {
      setCliCommand(payload.cliCommand, { explicit: true });
    }
    closeProfileDialog();
    clearError();
    await refreshStatus({ explicit: false });
  } catch (err) {
    dom.profileDialogError.textContent =
      err instanceof ApiError ? `[${err.code}] ${err.message}` : String(err);
    dom.profileDialogError.hidden = false;
    if (err instanceof ApiError && err.cliCommand) {
      setCliCommand(err.cliCommand, { explicit: true, errorCode: err.code });
    }
  } finally {
    active?.finish();
    state.profileDialog.submitting = false;
    for (const control of disabledControls) {
      control.disabled = false;
    }
    updateProfileDialogState();
  }
}

async function submitProfileDialog() {
  if (state.profileDialog.submitting) {
    return;
  }
  const name =
    state.profileDialog.mode === 'edit'
      ? state.profileDialog.originalName
      : dom.profileNameInput.value;

  const validationError = validateProfileNameClient(name);
  if (validationError) {
    dom.profileDialogError.textContent = validationError;
    dom.profileDialogError.hidden = false;
    return;
  }

  const useSnapshot = isSnapshotMode();
  const selected = getCheckedProfileServices();
  await runProfileDialogMutation(
    () => saveProfile(name, useSnapshot ? { fromCurrentRoutes: true } : { local: selected }),
    [dom.btnProfileSave, dom.btnProfileDelete],
    {
      title: 'Saving Profile',
      target: name,
      message: 'Saving Profile…',
    },
  );
}

async function confirmDeleteProfile() {
  const name = state.profileDialog.originalName;
  if (!name || state.profileDialog.submitting) {
    return;
  }
  await runProfileDialogMutation(
    () => deleteProfile(name),
    [dom.btnProfileDeleteConfirm, dom.btnProfileSave],
    {
      title: 'Deleting Profile',
      target: name,
      message: 'Deleting Profile…',
    },
  );
}

/* ---------- Event Wiring & Lifecycle ---------- */

function closeAllStreams() {
  stopOperationsWatcher();
  closeLogStream();
  for (const entry of state.activeStarts.values()) {
    if (entry.stream) {
      entry.stream.close();
    }
  }
  state.activeStarts.clear();
}

function isEditableTarget(target) {
  if (!(target instanceof HTMLElement)) {
    return false;
  }
  if (target.isContentEditable) {
    return true;
  }
  const tag = target.tagName;
  if (tag === 'TEXTAREA' || tag === 'SELECT') {
    return true;
  }
  if (tag === 'INPUT') {
    const type = (target.getAttribute('type') || 'text').toLowerCase();
    return type !== 'checkbox' && type !== 'radio' && type !== 'button' && type !== 'submit' && type !== 'reset';
  }
  return false;
}

function handleGlobalKeydown(event) {
  if (event.ctrlKey || event.metaKey || event.altKey) {
    return;
  }
  if (dom.conflictDialog.open) {
    return;
  }

  const target = event.target;
  if (isEditableTarget(target)) {
    if (event.key === 'Escape') {
      if (target === dom.servicesFilterInput) {
        if (dom.servicesFilterInput.value) {
          dom.servicesFilterInput.value = '';
          state.servicesFilter.query = '';
          renderServices();
        } else {
          dom.servicesFilterInput.blur();
        }
        event.preventDefault();
      } else if (target === dom.logsSidebarFilter) {
        if (dom.logsSidebarFilter.value) {
          dom.logsSidebarFilter.value = '';
          state.logs.sidebarQuery = '';
          renderLogsSidebar();
        } else {
          dom.logsSidebarFilter.blur();
        }
        event.preventDefault();
      } else if (target === dom.logsFilterInput) {
        if (dom.logsFilterInput.value) {
          dom.logsFilterInput.value = '';
          state.logs.filterQuery = '';
          renderFilteredLogs();
        } else {
          dom.logsFilterInput.blur();
        }
        event.preventDefault();
      }
    }
    return;
  }

  if (event.key === '1') {
    event.preventDefault();
    switchAppView('services');
  } else if (event.key === '2') {
    event.preventDefault();
    switchAppView('logs');
  } else if (event.key === '/') {
    event.preventDefault();
    const input = state.view === 'logs' ? dom.logsFilterInput : dom.servicesFilterInput;
    input.focus();
    input.select();
  } else if (event.key === 'Escape') {
    if (state.view === 'logs') {
      if (state.logs.filterQuery) {
        dom.logsFilterInput.value = '';
        state.logs.filterQuery = '';
        renderFilteredLogs();
      } else {
        switchAppView('services');
      }
    } else if (state.servicesFilter.query) {
      dom.servicesFilterInput.value = '';
      state.servicesFilter.query = '';
      renderServices();
    } else if (state.drawer.open) {
      closeDrawer();
    }
  }
}

function cellKey(serviceName, kind) {
  return `${serviceName}\0${kind}`;
}

function isCellInFlight(serviceName, kind) {
  return (state.inFlightCells.get(cellKey(serviceName, kind)) || 0) > 0;
}

function beginCellsInFlight(serviceNames, kind) {
  for (const name of serviceNames) {
    const key = cellKey(name, kind);
    state.inFlightCells.set(key, (state.inFlightCells.get(key) || 0) + 1);
  }
  if (state.estate) {
    renderServices();
  }
}

function endCellsInFlight(serviceNames, kind) {
  for (const name of serviceNames) {
    const key = cellKey(name, kind);
    const next = (state.inFlightCells.get(key) || 0) - 1;
    if (next <= 0) {
      state.inFlightCells.delete(key);
    } else {
      state.inFlightCells.set(key, next);
    }
  }
  if (state.estate) {
    renderServices();
  }
}

async function withCellsInFlight(serviceNames, kind, actionFn) {
  beginCellsInFlight(serviceNames, kind);
  try {
    return await actionFn();
  } finally {
    endCellsInFlight(serviceNames, kind);
  }
}

/**
 * Single source of truth for whether a table cell displays a spinner:
 * derives from server-reported transitional domain state (identical for CLI and UI actions)
 * plus client-side HTTP request-acknowledgement latency (`inFlightCells`).
 */
function isCellBusy(row, kind) {
  if (isCellInFlight(row.service, kind)) {
    return true;
  }
  switch (kind) {
    case 'route':
      return false;
    case 'health':
      return (
        row.state === 'STOPPING' ||
        state.activeOperations.processes.has(row.service) ||
        isServiceStarting(row.service, row)
      );
    case 'build': {
      const buildRunState = row.buildRun?.displayState || 'NO_BUILDER';
      return buildRunState === 'RUNNING' || state.activeOperations.builds.has(row.service);
    }
    case 'git': {
      const git = row.git;
      if (!git) {
        return false;
      }
      return git.latestRun?.status === 'RUNNING' || state.activeOperations.git.has(git.repository);
    }
    default:
      return false;
  }
}

function loadAutoRefreshPreference() {
  try {
    const raw = window.localStorage.getItem(STORAGE_KEY_AUTO_REFRESH);
    if (raw === 'false') {
      return false;
    }
  } catch {
    // ignore storage errors
  }
  return true;
}

function saveAutoRefreshPreference(enabled) {
  try {
    window.localStorage.setItem(STORAGE_KEY_AUTO_REFRESH, enabled ? 'true' : 'false');
  } catch {
    // ignore storage errors
  }
}

function loadRefreshIntervalPreference() {
  try {
    const raw = Number(window.localStorage.getItem(STORAGE_KEY_REFRESH_INTERVAL));
    if ([2000, 5000, 10000, 30000].includes(raw)) {
      return raw;
    }
  } catch {
    // ignore storage errors
  }
  return DEFAULT_POLL_INTERVAL_MS;
}

function saveRefreshIntervalPreference(ms) {
  try {
    window.localStorage.setItem(STORAGE_KEY_REFRESH_INTERVAL, String(ms));
  } catch {
    // ignore storage errors
  }
}

function resolveBulkScope() {
  const allRows = state.estate?.services || [];
  const allNames = allRows.map((r) => r.service);
  if (state.selectedServices.size > 0) {
    const selected = allRows.filter((r) => state.selectedServices.has(r.service));
    return {
      mode: 'selected',
      rows: selected,
      services: selected.map((r) => r.service),
      badge: `SELECTED (${selected.length})`,
    };
  }
  if (state.servicesFilter.localOnly) {
    const localRows = allRows.filter((r) => r.route === 'LOCAL');
    return {
      mode: 'local',
      rows: localRows,
      services: localRows.map((r) => r.service),
      badge: `LOCAL (${localRows.length})`,
    };
  }
  const localRows = allRows.filter((r) => r.route === 'LOCAL');
  return {
    mode: 'all',
    rows: allRows,
    services: allNames,
    localRows,
    badge: `ALL (${allRows.length})`,
  };
}

function renderBulkActionsBar() {
  if (!dom.bulkScopeBadge) {
    return;
  }
  const scope = resolveBulkScope();
  dom.bulkScopeBadge.textContent = scope.badge;

  const isSelected = scope.mode === 'selected';
  if (dom.btnBulkRouteLocal) {
    dom.btnBulkRouteLocal.hidden = !isSelected;
  }
  if (dom.btnBulkRouteRemote) {
    dom.btnBulkRouteRemote.hidden = !isSelected;
  }
  if (dom.btnClearSelection) {
    dom.btnClearSelection.hidden = !isSelected;
    dom.btnClearSelection.textContent = isSelected ? `Clear (${scope.services.length})` : 'Clear';
  }

  const labelSuffix =
    scope.mode === 'selected' ? `Selected (${scope.services.length})` : scope.mode === 'local' ? 'LOCAL' : 'All';
  dom.btnGitFetchLocal.textContent = `Fetch ${labelSuffix}`;
  dom.btnGitPullLocal.textContent = `Pull ${labelSuffix}`;
  if (dom.btnBuildScope) {
    dom.btnBuildScope.textContent = `Build ${labelSuffix}`;
  }
  if (dom.btnCancelBuilds) {
    const activeBuilds = (state.estate?.services || []).filter(
      (r) => r.buildRun?.displayState === 'RUNNING' || state.activeOperations.builds.has(r.service),
    ).length;
    dom.btnCancelBuilds.hidden = activeBuilds === 0;
    dom.btnCancelBuilds.textContent = activeBuilds > 0 ? `Cancel Builds (${activeBuilds})` : 'Cancel Builds';
  }
  dom.btnStartLocal.textContent = `Start ${labelSuffix}`;
  dom.btnRestartManaged.textContent =
    scope.mode === 'selected' ? `Restart Selected (${scope.services.length})` : 'Restart Managed';
  dom.btnStopManaged.textContent =
    scope.mode === 'selected' ? `Stop Selected (${scope.services.length})` : 'Stop Managed';
  if (dom.btnRunGc) {
    dom.btnRunGc.textContent =
      scope.mode === 'selected' ? `Run GC (${scope.services.length})` : 'Run GC';
    dom.btnRunGc.title =
      scope.mode === 'selected'
        ? `Run jcmd GC.run on ${scope.services.length} selected service(s)`
        : 'Run jcmd GC.run on all running LOCAL Services, Gateway, and procomp';
  }
}

function confirmBulkAction({ badge = 'BULK ACTION', title = 'Confirm Bulk Action', summary = '', targets = [], cliCommand = '' }) {
  if (!dom.bulkConfirmDialog || targets.length <= 1) {
    return Promise.resolve(true);
  }
  return new Promise((resolve) => {
    dom.bulkConfirmBadge.textContent = badge;
    dom.bulkConfirmTitle.textContent = title;
    dom.bulkConfirmSummary.textContent = summary;
    dom.bulkConfirmTargets.replaceChildren();
    for (const t of targets) {
      dom.bulkConfirmTargets.append(el('li', '', t));
    }
    dom.bulkConfirmCli.textContent = cliCommand;

    const cleanup = (accepted) => {
      dom.btnBulkConfirmOk.removeEventListener('click', onOk);
      dom.btnBulkConfirmCancel.removeEventListener('click', onCancel);
      dom.bulkConfirmDialog.removeEventListener('cancel', onCancel);
      if (dom.bulkConfirmDialog.open) {
        dom.bulkConfirmDialog.close();
      }
      resolve(accepted);
    };
    const onOk = () => cleanup(true);
    const onCancel = () => cleanup(false);

    dom.btnBulkConfirmOk.addEventListener('click', onOk);
    dom.btnBulkConfirmCancel.addEventListener('click', onCancel);
    dom.bulkConfirmDialog.addEventListener('cancel', onCancel);
    dom.bulkConfirmDialog.showModal();
  });
}

async function handleBulkGitOp(op, button) {
  const scope = resolveBulkScope();
  const repoRows = scope.rows.filter((r) => Boolean(r.git?.repository || r.repository));
  const uniqueRepos = [...new Set(repoRows.map((r) => r.git?.repository || r.repository))];
  const serviceTargets = repoRows.map((r) => r.service);
  const allFlag = scope.mode === 'all';
  const explicitTargets = scope.mode === 'selected' ? scope.services : [];
  const cliPreview =
    allFlag
      ? `procomp git ${op} --all`
      : explicitTargets.length > 0
        ? `procomp git ${op} ${explicitTargets.join(' ')}`
        : `procomp git ${op}`;

  const ok = await confirmBulkAction({
    badge: `GIT ${op.toUpperCase()}`,
    title: `${op === 'fetch' ? 'Fetch' : 'Pull'} ${uniqueRepos.length} Repositories?`,
    summary: `This will run git ${op} across ${uniqueRepos.length} Repositories:`,
    targets: uniqueRepos,
    cliCommand: cliPreview,
  });
  if (!ok) {
    return;
  }

  beginCellsInFlight(serviceTargets, 'git');
  try {
    const fn = op === 'fetch' ? gitFetch : gitPull;
    await runAction([button], () => fn(explicitTargets, { all: allFlag, async: true }), {
      refreshGit: true,
      activity: {
        title: `${op === 'fetch' ? 'Fetching' : 'Pulling'} Repositories`,
        target: scope.badge,
        message: `Running git ${op} (${scope.badge})…`,
      },
    });
  } finally {
    endCellsInFlight(serviceTargets, 'git');
  }
}

async function handleBulkBuild(button) {
  const scope = resolveBulkScope();
  const buildable = scope.rows
    .filter((r) => (r.buildRun?.displayState || 'NO_BUILDER') !== 'NO_BUILDER')
    .map((r) => r.service);
  const allFlag = scope.mode === 'all';
  const explicitTargets = scope.mode === 'selected' ? scope.services : [];
  const cliPreview =
    allFlag
      ? 'procomp build --all'
      : explicitTargets.length > 0
        ? `procomp build ${explicitTargets.join(' ')}`
        : 'procomp build';

  const ok = await confirmBulkAction({
    badge: 'BUILD',
    title: `Build ${buildable.length} Services?`,
    summary: `This will start bounded-parallel Build Runs for ${buildable.length} Services:`,
    targets: buildable,
    cliCommand: cliPreview,
  });
  if (!ok) {
    return;
  }

  beginCellsInFlight(buildable, 'build');
  try {
    await runAction([button], () => buildServices(explicitTargets, { all: allFlag }), {
      activity: {
        title: 'Building Services',
        target: scope.badge,
        message: `Starting Build Runs (${scope.badge})…`,
      },
    });
  } finally {
    endCellsInFlight(buildable, 'build');
  }
}

async function handleBulkStart() {
  const scope = resolveBulkScope();
  const allFlag = scope.mode === 'all';
  const explicitTargets = scope.mode === 'selected' ? scope.services : [];
  const cliPreview =
    allFlag
      ? 'procomp start --all'
      : explicitTargets.length > 0
        ? `procomp start ${explicitTargets.join(' ')}`
        : 'procomp start';

  const ok = await confirmBulkAction({
    badge: 'START',
    title: `Start ${scope.services.length} Services?`,
    summary: `This will start ${scope.services.length} Services in bounded startup waves:`,
    targets: scope.services,
    cliCommand: cliPreview,
  });
  if (!ok) {
    return;
  }

  beginCellsInFlight(scope.services, 'health');
  try {
    if (allFlag) {
      await handleStartServices([], { all: true, targetServices: scope.services });
    } else {
      await handleStartServices(explicitTargets, { targetServices: scope.services });
    }
  } finally {
    endCellsInFlight(scope.services, 'health');
  }
}

async function handleBulkRestart() {
  const scope = resolveBulkScope();
  const explicitTargets = scope.mode === 'selected' ? scope.services : [];
  const managedTargets =
    explicitTargets.length > 0
      ? explicitTargets
      : (state.estate?.services || [])
          .filter((r) => r.owner === 'MANAGED' && r.state !== 'STOPPED' && r.state !== 'CRASHED')
          .map((r) => r.service);
  const cliPreview =
    explicitTargets.length > 0 ? `procomp restart ${explicitTargets.join(' ')}` : 'procomp restart';

  const ok = await confirmBulkAction({
    badge: 'RESTART',
    title: `Restart ${managedTargets.length} Services?`,
    summary: `This will restart ${managedTargets.length} Services:`,
    targets: managedTargets,
    cliCommand: cliPreview,
  });
  if (!ok) {
    return;
  }

  beginCellsInFlight(managedTargets, 'health');
  try {
    await handleRestartServices(explicitTargets, { targetServices: managedTargets });
  } finally {
    endCellsInFlight(managedTargets, 'health');
  }
}

async function handleBulkStop(button) {
  const scope = resolveBulkScope();
  const explicitTargets = scope.mode === 'selected' ? scope.services : [];
  const managedTargets =
    explicitTargets.length > 0
      ? explicitTargets
      : (state.estate?.services || []).filter((r) => r.owner === 'MANAGED').map((r) => r.service);
  const cliPreview =
    explicitTargets.length > 0 ? `procomp stop ${explicitTargets.join(' ')}` : 'procomp stop';

  const ok = await confirmBulkAction({
    badge: 'STOP',
    title: `Stop ${managedTargets.length} Managed Services?`,
    summary: `This will stop ${managedTargets.length} Managed Services in parallel (leaving Gateway running):`,
    targets: managedTargets,
    cliCommand: cliPreview,
  });
  if (!ok) {
    return;
  }

  beginCellsInFlight(managedTargets, 'health');
  try {
    await handleStopServices(explicitTargets, button);
  } finally {
    endCellsInFlight(managedTargets, 'health');
  }
}

async function handleBulkGc(button) {
  const scope = resolveBulkScope();
  const explicitTargets = scope.mode === 'selected' ? scope.services : [];
  const label = explicitTargets.length > 0 ? `${explicitTargets.length} selected` : 'LOCAL + Gateway + procomp';
  await runAction(
    button ? [button] : [],
    async () => {
      const payload = await gcServices(explicitTargets);
      const data = payload?.data;
      if (data && data.failedCount > 0) {
        const failedDetails = (data.results || [])
          .filter((r) => r.disposition === 'FAILED')
          .map((r) => `${r.target}: ${r.detail || 'failed'}`)
          .join('; ');
        showError({
          code: 'JVM_GC_PARTIAL_FAILURE',
          message: `GC ran on ${data.ranCount} JVM(s), ${data.failedCount} failed: ${failedDetails}`,
          details: {},
        });
      }
      return payload;
    },
    {
      activity: {
        title: 'Running JVM GC',
        target: label,
        message: `Running jcmd GC.run (${label})…`,
      },
    },
  );
}

async function handleBulkRoute(route, button) {
  const services = [...state.selectedServices];
  if (services.length === 0) {
    return;
  }
  const ok = await confirmBulkAction({
    badge: `ROUTE ${route}`,
    title: `Set ${services.length} Services to ${route}?`,
    summary: `This will update the Routing Table for ${services.length} Services:`,
    targets: services,
    cliCommand: `procomp route ${services.join(' ')} ${route.toLowerCase()}`,
  });
  if (!ok) {
    return;
  }
  beginCellsInFlight(services, 'route');
  try {
    await runAction([button], () => updateRoutes(services, route), {
      activity: {
        title: `Updating Routes (${route})`,
        target: `${services.length} services`,
        message: `Setting ${services.length} Services to ${route}…`,
      },
    });
    if (state.gatewayAutoReconcile && state.estate?.gateway?.configured && state.estate.gateway.health === 'HEALTHY') {
      await runAction([], () => reconcileGateway(), { activity: GATEWAY_RECONCILE_ACTIVITY });
    }
  } finally {
    endCellsInFlight(services, 'route');
  }
}

function init() {
  dom.navTabServices.addEventListener('click', () => switchAppView('services'));
  dom.navTabLogs.addEventListener('click', () => switchAppView('logs'));

  dom.btnRefresh.addEventListener('click', () => refreshStatus({ explicit: true }));
  if (dom.btnRefreshGit) {
    dom.btnRefreshGit.addEventListener('click', () => refreshGitStatus({ explicit: true }));
  }
  dom.btnDismissError.addEventListener('click', clearError);

  state.autoRefresh = loadAutoRefreshPreference();
  state.refreshIntervalMs = loadRefreshIntervalPreference();
  if (dom.chkAutoRefresh) {
    dom.chkAutoRefresh.checked = state.autoRefresh;
    dom.chkAutoRefresh.addEventListener('change', () => {
      state.autoRefresh = dom.chkAutoRefresh.checked;
      saveAutoRefreshPreference(state.autoRefresh);
      if (state.autoRefresh) {
        startPolling();
      } else {
        stopPolling();
        updatePollIndicator('paused', 'Manual');
      }
    });
  }
  if (dom.selectRefreshInterval) {
    dom.selectRefreshInterval.value = String(state.refreshIntervalMs);
    dom.selectRefreshInterval.addEventListener('change', () => {
      const parsed = Number(dom.selectRefreshInterval.value);
      if (Number.isFinite(parsed) && parsed >= 1000) {
        state.refreshIntervalMs = parsed;
        saveRefreshIntervalPreference(parsed);
        if (state.autoRefresh) {
          startPolling();
        }
      }
    });
  }

  state.gatewayAutoReconcile = loadAutoReconcilePreference();
  dom.chkGatewayAutoReconcile.checked = state.gatewayAutoReconcile;
  dom.chkGatewayAutoReconcile.addEventListener('change', () => {
    state.gatewayAutoReconcile = dom.chkGatewayAutoReconcile.checked;
    saveAutoReconcilePreference(state.gatewayAutoReconcile);
  });

  dom.btnGatewayReconcile.addEventListener('click', () =>
    runAction([dom.btnGatewayReconcile], () => reconcileGateway(), {
      activity: GATEWAY_RECONCILE_ACTIVITY,
    }),
  );
  dom.btnDriftReconcile.addEventListener('click', () =>
    runAction([dom.btnDriftReconcile], () => reconcileGateway(), {
      activity: GATEWAY_RECONCILE_ACTIVITY,
    }),
  );
  dom.btnGatewayStart.addEventListener('click', () =>
    runAction([dom.btnGatewayStart], () => startGateway({ detach: false, timeoutSeconds: 30 }), {
      activity: {
        title: 'Starting Gateway',
        target: 'gateway',
        message: 'Starting Gateway Process…',
      },
    }),
  );
  dom.btnGatewayRestart.addEventListener('click', () =>
    runAction([dom.btnGatewayRestart], () => restartGateway({ detach: false, timeoutSeconds: 30 }), {
      activity: {
        title: 'Restarting Gateway',
        target: 'gateway',
        message: 'Restarting Gateway Process…',
      },
    }),
  );
  dom.btnGatewayStop.addEventListener('click', () =>
    runAction([dom.btnGatewayStop], () => stopGateway(), {
      activity: {
        title: 'Stopping Gateway',
        target: 'gateway',
        message: 'Stopping Gateway Process…',
      },
    }),
  );
  dom.btnGatewayLogs.addEventListener('click', () => openLogsView('gateway', null));
  dom.btnGitHooksToggle.addEventListener('click', () => {
    state.gitHooksCollapsed = !state.gitHooksCollapsed;
    renderGitHooks();
  });
  dom.btnGitHooksInstallAll.addEventListener('click', () =>
    handleInstallGitHooks([], dom.btnGitHooksInstallAll),
  );

  dom.btnStartLocal.addEventListener('click', () => handleBulkStart());
  dom.btnRestartManaged.addEventListener('click', () => handleBulkRestart());
  dom.btnStopManaged.addEventListener('click', () => handleBulkStop(dom.btnStopManaged));
  if (dom.btnRunGc) {
    dom.btnRunGc.addEventListener('click', () => handleBulkGc(dom.btnRunGc));
  }
  if (dom.btnBuildScope) {
    dom.btnBuildScope.addEventListener('click', () => handleBulkBuild(dom.btnBuildScope));
  }
  if (dom.btnCancelBuilds) {
    dom.btnCancelBuilds.addEventListener('click', () =>
      runAction([dom.btnCancelBuilds], () => cancelBuilds([], { all: false }), {
        activity: {
          title: 'Cancelling Builds',
          target: 'RUNNING',
          message: 'Cancelling active Build Runs…',
        },
      }),
    );
  }
  if (dom.btnBulkRouteLocal) {
    dom.btnBulkRouteLocal.addEventListener('click', () => handleBulkRoute('LOCAL', dom.btnBulkRouteLocal));
  }
  if (dom.btnBulkRouteRemote) {
    dom.btnBulkRouteRemote.addEventListener('click', () => handleBulkRoute('REMOTE', dom.btnBulkRouteRemote));
  }
  if (dom.btnClearSelection) {
    dom.btnClearSelection.addEventListener('click', () => {
      state.selectedServices.clear();
      renderServices();
    });
  }
  if (dom.chkSelectAllServices) {
    dom.chkSelectAllServices.addEventListener('change', () => {
      const rows = getVisibleServices();
      if (dom.chkSelectAllServices.checked) {
        for (const r of rows) {
          state.selectedServices.add(r.service);
        }
      } else {
        for (const r of rows) {
          state.selectedServices.delete(r.service);
        }
      }
      renderServices();
    });
  }

  dom.servicesFilterInput.addEventListener('input', () => {
    state.servicesFilter.query = dom.servicesFilterInput.value;
    renderServices();
  });

  dom.btnServicesLocalOnly.addEventListener('click', async () => {
    state.servicesFilter.localOnly = !state.servicesFilter.localOnly;
    renderServices();
    await refreshStatus({ explicit: false, force: true });
    if (!state.servicesFilter.localOnly) {
      const hasUnloadedRepo = (state.estate?.services || []).some(
        (r) => r.repository && !state.gitByRepository.has(r.repository),
      );
      if (hasUnloadedRepo) {
        refreshGitStatus({ explicit: false });
      }
    }
  });

  dom.btnDrawerClose.addEventListener('click', closeDrawer);
  dom.btnInspectRefresh.addEventListener('click', () => {
    if (state.drawer.service) {
      loadInspection(state.drawer.service);
    }
  });

  dom.logsSidebarFilter.addEventListener('input', () => {
    state.logs.sidebarQuery = dom.logsSidebarFilter.value;
    renderLogsSidebar();
  });

  dom.logsFilterInput.addEventListener('input', () => {
    state.logs.filterQuery = dom.logsFilterInput.value;
    renderFilteredLogs();
  });

  dom.chkLogsWrap.addEventListener('change', () => {
    state.logs.wrap = dom.chkLogsWrap.checked;
    dom.logsOutput.classList.toggle('no-wrap', !state.logs.wrap);
  });

  dom.btnLogsSourceService.addEventListener('click', () => {
    if (state.logs.build || state.logs.git) {
      state.logs.build = false;
      state.logs.git = false;
      startActiveLogStream();
    }
  });

  dom.btnLogsSourceBuild.addEventListener('click', () => {
    if (!state.logs.build) {
      state.logs.build = true;
      state.logs.git = false;
      startActiveLogStream();
    }
  });

  dom.btnLogsSourceGit.addEventListener('click', () => {
    if (!state.logs.git) {
      state.logs.git = true;
      state.logs.build = false;
      startActiveLogStream();
    }
  });

  dom.btnGitFetchLocal.addEventListener('click', () => handleBulkGitOp('fetch', dom.btnGitFetchLocal));
  dom.btnGitPullLocal.addEventListener('click', () => handleBulkGitOp('pull', dom.btnGitPullLocal));

  dom.gitSwitchFilter.addEventListener('input', () => {
    state.gitSwitch.filter = dom.gitSwitchFilter.value;
    renderGitSwitchBranchList();
  });
  dom.btnGitSwitchFetch.addEventListener('click', handleGitSwitchFetch);
  dom.btnGitSwitchStash.addEventListener('click', handleGitSwitchStash);
  dom.btnGitSwitchDefault.addEventListener('click', () => handleGitSwitchExecute(true));
  dom.btnGitSwitchConfirm.addEventListener('click', () => handleGitSwitchExecute(false));
  dom.btnGitSwitchCancel.addEventListener('click', closeGitSwitchDialog);

  dom.btnLogsStdout.addEventListener('click', () => {
    if (state.logs.err) {
      state.logs.err = false;
      startActiveLogStream();
    }
  });

  dom.btnLogsStderr.addEventListener('click', () => {
    if (!state.logs.err) {
      state.logs.err = true;
      startActiveLogStream();
    }
  });

  dom.chkLogsAutoscroll.addEventListener('change', () => {
    setLogsAutoScroll(dom.chkLogsAutoscroll.checked);
  });

  dom.logsOutput.addEventListener(
    'wheel',
    (event) => {
      if (event.deltaY < 0 && state.logs.autoScroll) {
        setLogsAutoScroll(false);
      }
    },
    { passive: true },
  );

  dom.logsOutput.addEventListener(
    'touchstart',
    (event) => {
      if (event.touches.length === 1) {
        state.logs.lastTouchY = event.touches[0].clientY;
      }
    },
    { passive: true },
  );

  dom.logsOutput.addEventListener(
    'touchmove',
    (event) => {
      if (event.touches.length === 1 && state.logs.lastTouchY !== null) {
        const currentY = event.touches[0].clientY;
        if (currentY > state.logs.lastTouchY && state.logs.autoScroll) {
          setLogsAutoScroll(false);
        }
        state.logs.lastTouchY = currentY;
      }
    },
    { passive: true },
  );

  dom.logsOutput.addEventListener(
    'touchend',
    () => {
      state.logs.lastTouchY = null;
    },
    { passive: true },
  );

  dom.logsOutput.addEventListener('keydown', (event) => {
    if (
      (event.key === 'ArrowUp' || event.key === 'PageUp' || event.key === 'Home') &&
      state.logs.autoScroll
    ) {
      setLogsAutoScroll(false);
    }
  });

  dom.logsOutput.addEventListener('pointerdown', () => {
    state.logs.pointerDown = true;
  });

  window.addEventListener('pointerup', () => {
    state.logs.pointerDown = false;
  });

  dom.logsOutput.addEventListener('scroll', () => {
    const distanceFromBottom =
      dom.logsOutput.scrollHeight - dom.logsOutput.scrollTop - dom.logsOutput.clientHeight;

    if (distanceFromBottom <= AUTOSCROLL_REENGAGE_THRESHOLD_PX) {
      if (!state.logs.autoScroll) {
        setLogsAutoScroll(true, { scrollToBottom: false });
      }
    } else if (!state.logs.programmaticScroll || state.logs.pointerDown) {
      if (state.logs.autoScroll) {
        setLogsAutoScroll(false);
      }
    }

    if (
      !state.logs.programmaticScroll &&
      !state.logs.autoScroll &&
      dom.logsOutput.scrollTop <= LOAD_OLDER_TOP_THRESHOLD_PX &&
      state.logs.hasOlder &&
      !state.logs.loadingOlder &&
      state.logs.entries.length > 0
    ) {
      loadOlderLogs();
    }
  });

  dom.btnLogsClear.addEventListener('click', () => clearLogsOutput({ resetHistory: true }));
  dom.btnLogsReconnect.addEventListener('click', () => {
    startActiveLogStream();
  });

  const diagnosticsDrawer = initDiagnosticsDrawer({ copyTextToClipboard });
  dom.btnCopyCli.addEventListener('click', copyCliCommand);
  dom.btnCliHistory.addEventListener('click', () => {
    const next = !state.cliHistoryOpen;
    setCliHistoryOpen(next);
    if (next) {
      diagnosticsDrawer.onOpen();
    }
  });
  dom.btnCloseCliHistory.addEventListener('click', () => setCliHistoryOpen(false));
  dom.btnCopyCliHistory.addEventListener('click', copyCliHistory);
  dom.btnClearCliHistory.addEventListener('click', clearCliHistory);

  document.addEventListener('click', (event) => {
    if (
      state.pillMenu.open &&
      (!(event.target instanceof Node) || !dom.pillActionMenu.contains(event.target))
    ) {
      closePillMenu();
    }
  });

  document.addEventListener('keydown', (event) => {
    if (event.key === 'Escape' && state.pillMenu.open) {
      closePillMenu();
      return;
    }
    if (event.key === 'Escape' && state.cliHistoryOpen && !dom.conflictDialog.open && !dom.profileDialog.open) {
      setCliHistoryOpen(false);
      dom.btnCliHistory.focus();
    }
  });

  dom.btnConflictCancel.addEventListener('click', closeConflictDialog);
  dom.btnConflictConfirm.addEventListener('click', confirmConflictKill);
  dom.conflictDialog.addEventListener('cancel', () => {
    state.conflictService = null;
  });

  dom.btnSaveProfile.addEventListener('click', openCreateProfileDialog);
  dom.profileNameInput.addEventListener('input', updateProfileDialogState);
  dom.profileNameInput.addEventListener('keydown', (event) => {
    if (event.key === 'Enter') {
      event.preventDefault();
      submitProfileDialog();
    }
  });
  dom.btnProfileSelectAll.addEventListener('click', () => setAllProfileServiceCheckboxes(true));
  dom.btnProfileClearAll.addEventListener('click', () => setAllProfileServiceCheckboxes(false));
  dom.btnProfileCancel.addEventListener('click', closeProfileDialog);
  dom.btnProfileSave.addEventListener('click', submitProfileDialog);
  dom.btnProfileDelete.addEventListener('click', showProfileDeleteConfirm);
  dom.btnProfileDeleteCancel.addEventListener('click', hideProfileDeleteConfirm);
  dom.btnProfileDeleteConfirm.addEventListener('click', confirmDeleteProfile);
  dom.profileDialog.addEventListener('cancel', () => {
    hideProfileDeleteConfirm();
  });

  document.addEventListener('keydown', handleGlobalKeydown);

  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'visible') {
      syncOperationsWatcher();
    } else {
      stopOperationsWatcher();
    }
    if (!state.autoRefresh) {
      stopPolling();
      updatePollIndicator('paused', 'Manual');
      return;
    }
    if (document.visibilityState === 'visible') {
      refreshStatus({ explicit: false });
      startPolling();
    } else {
      stopPolling();
      updatePollIndicator('paused', 'Paused (tab hidden)');
    }
  });

  window.addEventListener('pagehide', closeAllStreams);
  window.addEventListener('beforeunload', closeAllStreams);

  renderViewTabs();
  renderCliHistory();
  refreshStatus({ explicit: false });
  startPolling();
}

init();
