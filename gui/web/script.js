const CLIENT_APP_NAMES = { tiktok: 'TikTok', instagram: 'Instagram', facebook: 'Facebook', youtube: 'YouTube' };

// "Last opened" cell: epoch seconds -> friendly local date/time, or "Never".
function fmtLastOpened(ts) {
  if (!ts) return '<span class="never">Never opened</span>';
  const d = new Date(ts * 1000);
  const now = new Date();
  const time = d.toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' });
  if (d.toDateString() === now.toDateString()) return 'Today, ' + time;
  const y = new Date(now); y.setDate(now.getDate() - 1);
  if (d.toDateString() === y.toDateString()) return 'Yesterday, ' + time;
  return d.toLocaleDateString([], { day: 'numeric', month: 'short' }) + ', ' + time;
}
const tbody = document.getElementById('profile-tbody');
const emptyState = document.getElementById('empty-state');
const tableWrap = document.querySelector('.profile-table');
const countLabel = document.getElementById('profile-count');
const statusDot = document.getElementById('status-dot');
const statusText = document.getElementById('status-text');
const genCountInput = document.getElementById('gen-count');
const searchInput = document.getElementById('search-input');

let allProfiles = [];
let allGroups = [];
let activeGroupFilter = null;  // null = "All Profiles"
let attentionFilter = false;   // true = only profiles whose sign-in needs attention
let selectedFiles = new Set();

function setStatus(text, mode) {
  statusText.textContent = text;
  statusDot.className = 'status-dot' + (mode ? ' ' + mode : '');
}

// Deterministic colour from canvas_seed, same one launcher.py uses for the
// favicon — keeps the row tag colour consistent with the actual launched window.
function seedToColor(seed) {
  let h = (Math.abs(seed || 1) * 2654435761) & 0xFFFFFF;
  const r = 90 + (h & 0x3F);
  const g = 90 + ((h >> 6) & 0x3F);
  const b = 90 + ((h >> 12) & 0x3F);
  return `rgb(${r},${g},${b})`;
}

function escapeHtml(text) {
  return String(text || '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
}

// Sign-in status: read from each profile's saved files, without opening it.
function needsAttention(p) {
  const st = p.google && p.google.state;
  return st === 'getting_old' || st === 'expired';
}

function lastUsedText(ts) {
  if (!ts) return '';
  const days = Math.floor((Date.now() / 1000 - ts) / 86400);
  if (days <= 0) return 'used today';
  if (days === 1) return 'used yesterday';
  if (days < 14) return `used ${days} days ago`;
  const weeks = Math.floor(days / 7);
  return `used ${weeks} weeks ago`;
}

function signinHtml(p) {
  const g = p.google || {};
  const used = lastUsedText(g.last_used);
  const labels = {
    signed_in: ['ok', 'Google: signed in'],
    getting_old: ['warn', 'Google: open soon'],
    expired: ['bad', 'Google: signed out'],
  };
  const parts = [];
  if (labels[g.state]) {
    const [cls, text] = labels[g.state];
    parts.push(`<span class="signin-badge signin-${cls}" title="${g.state === 'getting_old' ? 'Not used for 2+ weeks. Open it and browse for a minute so Google keeps it signed in.' : ''}">${text}</span>`);
  }
  if (used) parts.push(`<span class="signin-used">${used}</span>`);
  return parts.length ? `<div class="cell-sub signin-line">${parts.join(' ')}</div>` : '';
}

function updateAttentionNav() {
  const n = allProfiles.filter(needsAttention).length;
  const el = document.getElementById('attention-count');
  if (el) el.textContent = n;
  return n;
}

function currentlyVisibleProfiles() {
  const q = searchInput.value.trim().toLowerCase();
  return allProfiles.filter(p => {
    if (activeGroupFilter !== null && p.group !== activeGroupFilter) return false;
    if (attentionFilter && !needsAttention(p)) return false;
    if (q) {
      // Search by profile NO. (exact), name, client, account or phone number.
      if (/^\d{1,5}$/.test(q) && !q.startsWith('0')) return String(p.number) === q;   // 04… is a phone number
      const haystack = [p.id, p.client, p.account, p.phone_number, (p.phone_pretty || '').replace(/ /g, '')].join(' ').toLowerCase();
      if (!haystack.includes(q.replace(/ /g, '')) && !haystack.includes(q)) return false;
    }
    return true;
  });
}

function renderRows(profiles) {
  tbody.innerHTML = '';
  if (profiles.length === 0) {
    tableWrap.hidden = true;
    emptyState.hidden = false;
    return;
  }
  tableWrap.hidden = false;
  emptyState.hidden = true;

  profiles.forEach((p, i) => {
    const tr = document.createElement('tr');
    const groupHtml = p.group ? ` · <span class="group-tag">${p.group}</span>` : '';
    const clientHtml = p.client || p.account
      ? `<button class="client-line" data-client="${p.file}" title="Edit client details">👤 ${escapeHtml(p.client || 'No client')}${p.account ? ` · <span class="client-account">${escapeHtml(p.account)}</span>` : ''}</button>`
      : `<button class="client-line client-line-empty" data-client="${p.file}">+ Add client</button>`;
    const phoneHtml = p.phone_number
      ? `<button class="phone-line" data-phone="${p.file}" title="Phone number and codes">📱 ${escapeHtml(p.phone_pretty || p.phone_number)}</button>`
      : `<button class="phone-line phone-line-empty" data-phone="${p.file}">+ Add phone</button>`;
    tr.innerHTML = `
      <td class="col-checkbox"><input type="checkbox" data-file="${p.file}" ${selectedFiles.has(p.file) ? 'checked' : ''} /></td>
      <td class="col-tag"><span class="row-tag" style="background:${seedToColor(p.canvas_seed)}">${p.number || (i + 1)}</span></td>
      <td>
        <button class="cell-title cell-title-btn" data-rename="${p.file}" title="Click to rename">${p.id} ✎</button>
        <div class="cell-sub">${p.os}${groupHtml}</div>
        <div class="cell-sub">${clientHtml}</div>
        <div class="cell-sub">${phoneHtml}</div>
        ${signinHtml(p)}
      </td>
      <td class="cell-detail">${p.gpu || 'GPU unknown'}</td>
      <td class="cell-detail">${p.locale} · ${p.timezone}</td>
      <td>
        <button class="badge ${p.proxy_configured ? 'badge-ok' : 'badge-warn'}" data-edit-proxy="${p.file}">
          ${p.proxy_configured ? 'Configured' : 'No proxy'}
        </button>
      </td>
      <td class="cell-detail">${fmtLastOpened(p.last_opened)}</td>
      <td>
        <div class="row-actions">
          ${p.is_open
            ? `<button class="btn btn-danger btn-small" data-close="${p.file}">Close</button>`
            : `<button class="btn btn-primary btn-small" data-launch="${p.file}">Launch</button>`}
          <button class="btn btn-ghost btn-small" data-check="${p.file}">Check</button>
          <button class="btn btn-ghost btn-small" data-edit-fp="${p.file}" title="Edit fingerprint">⚙</button>
        </div>
      </td>
    `;
    tbody.appendChild(tr);
  });
}

function applyFilters() {
  renderRows(currentlyVisibleProfiles());
}

async function loadProfiles() {
  setStatus('Loading profiles…', 'busy');
  allProfiles = await window.pywebview.api.list_profiles();
  countLabel.textContent = `${allProfiles.length} profile${allProfiles.length === 1 ? '' : 's'}`;
  applyFilters();
  // Bring in client details edited on the phone app (and send statuses up for it).
  window.pywebview.api.cloud_sync_details().then(r => { if (r && r.changed) loadProfiles(); }).catch(() => {});
  const attention = updateAttentionNav();
  if (attention && !loadProfiles.reminded) {
    loadProfiles.reminded = true;
    setStatus(`${attention} signed-in profile${attention === 1 ? '' : 's'} need opening soon to stay signed in. See "Needs attention".`, 'bad');
  } else {
    setStatus('Ready.', '');
  }
}

searchInput.addEventListener('input', applyFilters);

// --- Groups ---
const groupFilterAll = document.getElementById('group-filter-all');
const groupsList = document.getElementById('groups-list');
const bulkActionsBar = document.getElementById('bulk-actions-bar');
const bulkSelectedCount = document.getElementById('bulk-selected-count');
const bulkGroupSelect = document.getElementById('bulk-group-select');
const bulkNewGroupInput = document.getElementById('bulk-new-group-input');
const selectAllCheckbox = document.getElementById('select-all');

async function loadGroups() {
  allGroups = await window.pywebview.api.list_groups();

  groupsList.innerHTML = '';
  allGroups.forEach(g => {
    const row = document.createElement('div');
    row.className = 'group-nav-row';
    row.innerHTML = `
      <a class="nav-item ${activeGroupFilter === g.name ? 'active' : ''}" data-group="${g.name}" href="#">
        ${g.name} <span class="group-count">${g.count}</span>
      </a>
      <button class="group-delete-btn" data-delete-group="${g.name}" title="Delete group (profiles stay, just ungrouped)">×</button>
    `;
    groupsList.appendChild(row);
  });

  // Keep the bulk-assign dropdown's existing-group options in sync too.
  const currentValue = bulkGroupSelect.value;
  bulkGroupSelect.innerHTML = '<option value="">Add to group…</option>' +
    allGroups.map(g => `<option value="${g.name}">${g.name} (${g.count})</option>`).join('') +
    '<option value="__new__">+ New group…</option>';
  if ([...bulkGroupSelect.options].some(o => o.value === currentValue)) {
    bulkGroupSelect.value = currentValue;
  }
}

const attentionNav = document.getElementById('attention-filter');
attentionNav.addEventListener('click', (e) => {
  e.preventDefault();
  activeGroupFilter = null;
  attentionFilter = true;
  groupFilterAll.classList.remove('active');
  groupsList.querySelectorAll('.nav-item').forEach(el => el.classList.remove('active'));
  attentionNav.classList.add('active');
  applyFilters();
});

groupFilterAll.addEventListener('click', (e) => {
  e.preventDefault();
  attentionFilter = false;
  attentionNav.classList.remove('active');
  activeGroupFilter = null;
  groupFilterAll.classList.add('active');
  groupsList.querySelectorAll('.nav-item').forEach(el => el.classList.remove('active'));
  applyFilters();
});

groupsList.addEventListener('click', async (e) => {
  const groupLink = e.target.closest('[data-group]');
  if (groupLink) {
    e.preventDefault();
    activeGroupFilter = groupLink.getAttribute('data-group');
    attentionFilter = false;
    attentionNav.classList.remove('active');
    groupFilterAll.classList.remove('active');
    groupsList.querySelectorAll('.nav-item').forEach(el => el.classList.remove('active'));
    groupLink.classList.add('active');
    applyFilters();
    return;
  }

  const deleteGroupName = e.target.getAttribute('data-delete-group');
  if (deleteGroupName) {
    if (!confirm(`Delete group "${deleteGroupName}"? Profiles stay — this only removes the grouping.`)) return;
    setStatus(`Deleting group "${deleteGroupName}"…`, 'busy');
    const result = await window.pywebview.api.delete_group(deleteGroupName);
    setStatus(result.message, result.ok ? 'ok' : 'bad');
    if (activeGroupFilter === deleteGroupName) activeGroupFilter = null;
    await loadProfiles();
    await loadGroups();
  }
});

// --- Row selection (checkboxes) ---
function updateBulkBar() {
  const count = selectedFiles.size;
  bulkActionsBar.hidden = count === 0;
  bulkSelectedCount.textContent = `${count} selected`;
  selectAllCheckbox.checked = count > 0 && currentlyVisibleProfiles().every(p => selectedFiles.has(p.file));
}

tbody.addEventListener('change', (e) => {
  const file = e.target.getAttribute('data-file');
  if (!file) return;
  if (e.target.checked) selectedFiles.add(file);
  else selectedFiles.delete(file);
  updateBulkBar();
});

selectAllCheckbox.addEventListener('change', () => {
  const visible = currentlyVisibleProfiles();
  if (selectAllCheckbox.checked) {
    visible.forEach(p => selectedFiles.add(p.file));
  } else {
    visible.forEach(p => selectedFiles.delete(p.file));
  }
  applyFilters();
  updateBulkBar();
});

bulkGroupSelect.addEventListener('change', () => {
  bulkNewGroupInput.hidden = bulkGroupSelect.value !== '__new__';
  if (!bulkNewGroupInput.hidden) bulkNewGroupInput.focus();
});

document.getElementById('btn-bulk-add-to-group').addEventListener('click', async () => {
  const groupName = bulkGroupSelect.value === '__new__' ? bulkNewGroupInput.value.trim() : bulkGroupSelect.value;
  if (!groupName) {
    setStatus('Pick or type a group name first.', 'bad');
    return;
  }
  setStatus(`Adding ${selectedFiles.size} profile(s) to "${groupName}"…`, 'busy');
  const result = await window.pywebview.api.assign_group([...selectedFiles], groupName);
  setStatus(result.message, result.ok ? 'ok' : 'bad');
  selectedFiles.clear();
  bulkGroupSelect.value = '';
  bulkNewGroupInput.value = '';
  bulkNewGroupInput.hidden = true;
  await loadProfiles();
  await loadGroups();
  updateBulkBar();
});

document.getElementById('btn-bulk-remove-from-group').addEventListener('click', async () => {
  setStatus(`Removing ${selectedFiles.size} profile(s) from their group…`, 'busy');
  const result = await window.pywebview.api.assign_group([...selectedFiles], '');
  setStatus(result.message, result.ok ? 'ok' : 'bad');
  selectedFiles.clear();
  await loadProfiles();
  await loadGroups();
  updateBulkBar();
});

document.getElementById('btn-bulk-clear').addEventListener('click', () => {
  selectedFiles.clear();
  applyFilters();
  updateBulkBar();
});

tbody.addEventListener('click', async (e) => {
  const editFile = e.target.getAttribute('data-edit-proxy');
  if (editFile) {
    openProxyModal(editFile);
    return;
  }

  const renameFile = e.target.getAttribute('data-rename');
  if (renameFile) {
    openRenameModal(renameFile);
    return;
  }

  const phoneBtn = e.target.closest('[data-phone]');
  if (phoneBtn) {
    openPhoneModal(phoneBtn.getAttribute('data-phone'));
    return;
  }

  const clientBtn = e.target.closest('[data-client]');
  if (clientBtn) {
    openClientModal(clientBtn.getAttribute('data-client'));
    return;
  }

  const fpFile = e.target.getAttribute('data-edit-fp');
  if (fpFile) {
    openFingerprintModal(fpFile);
    return;
  }

  const closeFile = e.target.getAttribute('data-close');
  if (closeFile) {
    e.target.disabled = true;
    setStatus('Closing…', 'busy');
    const res = await window.pywebview.api.close_profiles([closeFile]);
    setStatus(res.message, res.ok ? 'ok' : 'bad');
    await refreshOpenState();
    return;
  }

  const launchFile = e.target.getAttribute('data-launch');
  const checkFile = e.target.getAttribute('data-check');
  const file = launchFile || checkFile;
  if (!file) return;

  setStatus(`Launching ${file}…`, 'busy');
  const result = await window.pywebview.api.launch_profile(file, Boolean(checkFile));
  setStatus(result.message, result.ok ? 'ok' : 'bad');
  refreshOpenState();
});

// --- Open / close from the main screen ---
let lastOpenKey = '';

async function refreshOpenState() {
  let files;
  try {
    files = await window.pywebview.api.open_files();
  } catch (e) {
    return;
  }
  const openSet = new Set(files);
  const key = [...openSet].sort().join('|');
  document.getElementById('open-count').textContent = openSet.size ? `${openSet.size} open` : '';
  if (key === lastOpenKey) return;
  lastOpenKey = key;
  const closedSome = allProfiles.some(p => p.is_open && !openSet.has(p.file));
  allProfiles.forEach(p => { p.is_open = openSet.has(p.file); });
  if (closedSome) { loadProfiles(); return; }  // pick up fresh sign-in status
  applyFilters();
}
setInterval(refreshOpenState, 2500);

async function openByNumbers() {
  const input = document.getElementById('open-by-no');
  const text = input.value.trim();
  if (!text) {
    setStatus('Type the NO. of the profile(s) to open, like 14 or 3-8.', 'bad');
    return;
  }
  setStatus('Opening…', 'busy');
  const res = await window.pywebview.api.open_profiles(text);
  setStatus(res.message, res.ok ? 'ok' : 'bad');
  if (res.ok) input.value = '';
  refreshOpenState();
}
document.getElementById('btn-open-by-no').addEventListener('click', openByNumbers);
document.getElementById('open-by-no').addEventListener('keydown', (e) => { if (e.key === 'Enter') openByNumbers(); });

document.getElementById('btn-close-all').addEventListener('click', async () => {
  setStatus('Closing everything…', 'busy');
  const res = await window.pywebview.api.close_all_profiles();
  setStatus(res.message, res.ok ? 'ok' : 'bad');
  refreshOpenState();
});

document.getElementById('btn-bulk-open').addEventListener('click', async () => {
  if (!selectedFiles.size) return;
  const nums = allProfiles.filter(p => selectedFiles.has(p.file)).map(p => p.number).join(',');
  setStatus('Opening…', 'busy');
  const res = await window.pywebview.api.open_profiles(nums);
  setStatus(res.message, res.ok ? 'ok' : 'bad');
  refreshOpenState();
});

document.getElementById('btn-bulk-close').addEventListener('click', async () => {
  if (!selectedFiles.size) return;
  setStatus('Closing…', 'busy');
  const res = await window.pywebview.api.close_profiles([...selectedFiles]);
  setStatus(res.message, res.ok ? 'ok' : 'bad');
  refreshOpenState();
});

// --- Timed plan ---
const planModal = document.getElementById('plan-modal');
const planRows = document.getElementById('plan-rows');
const planStatus = document.getElementById('plan-status');
let planTimer = null;

const PLAN_KEYS = ['Down arrow', 'Up arrow', 'Page Down', 'Page Up', 'Space', 'Home', 'End',
  'Enter', 'Tab', 'Shift+Tab', 'Escape', 'Backspace', 'Left arrow', 'Right arrow',
  'Shift+N', 'Shift+P', 'K', 'N', 'P'];

function addActionLine(box, vals = {}) {
  const line = document.createElement('div');
  line.className = 'act-line';
  const keyOpts = PLAN_KEYS.map(k => `<option>${k}</option>`).join('');
  line.innerHTML = `
    <span>At</span>
    <input type="number" data-a="at" min="0" placeholder="10" class="act-sec" />
    <span>seconds</span>
    <select data-a="type"><option value="key">press a key</option><option value="text">type text</option><option value="click">click element</option><option value="next">next playlist item</option></select>
    <select data-a="key">${keyOpts}<option value="__custom__">Custom shortcut...</option></select>
    <input type="text" data-a="shortcut" class="act-text" placeholder="e.g. Ctrl+Shift+N" maxlength="40" title="Type a browser shortcut such as Shift+N or Ctrl+ArrowRight" hidden />
    <input type="number" data-a="repeat" min="1" max="50" value="1" class="act-rep" title="How many times" />
    <span data-a="times" title="times">times</span>
    <input type="text" data-a="text" maxlength="300" placeholder="text to type" class="act-text" />
    <input type="text" data-a="selector" maxlength="250" placeholder="CSS selector, e.g. button.next" class="act-text" title="Button CSS selector on your website" hidden />
    <select data-a="next-mode" hidden><option value="interval">Advance every N seconds</option><option value="ended">Advance when video ends</option></select>
    <label data-a="ad-label" hidden><input type="checkbox" data-a="check-ads" /> Check ads every 15 seconds (Skip Ad if available)</label>
    <span data-a="repeat-label" hidden>Repeat every</span>
    <input type="number" data-a="interval" min="0" max="3600" step="1" value="0" class="act-sec" title="Seconds between automatic clicks (0 = once)" hidden />
    <span data-a="interval-unit" hidden>seconds (0 = once)</span>
    <button class="plan-x" title="Remove this action">&times;</button>`;
  const sync = () => {
    const type = line.querySelector('[data-a=type]').value;
    const isKey = type === 'key', isClick = type === 'click', isNext = type === 'next';
    line.querySelector('[data-a=key]').hidden = !isKey;
    line.querySelector('[data-a=shortcut]').hidden = !isKey || line.querySelector('[data-a=key]').value !== '__custom__';
    line.querySelector('[data-a=repeat]').hidden = !isKey;
    line.querySelector('[data-a=times]').hidden = !isKey;
    line.querySelector('[data-a=text]').hidden = type !== 'text';
    line.querySelector('[data-a=selector]').hidden = !isClick;
    line.querySelector('[data-a=next-mode]').hidden = !isNext;
    const needsInterval = isClick || (isNext && line.querySelector('[data-a=next-mode]').value === 'interval');
    line.querySelector('[data-a=ad-label]').hidden = !isNext;
    line.querySelector('[data-a=interval]').hidden = !needsInterval;
    line.querySelector('[data-a=repeat-label]').hidden = !needsInterval;
    line.querySelector('[data-a=interval-unit]').hidden = !needsInterval;
  };
  line.querySelector('[data-a=at]').value = vals.at ?? '';
  line.querySelector('[data-a=type]').value = vals.type || 'key';
  if (vals.type === 'key' && vals.value) {
    const shortcut = vals.value;
    if (PLAN_KEYS.includes(shortcut)) {
      line.querySelector('[data-a=key]').value = shortcut;
    } else {
      line.querySelector('[data-a=key]').value = '__custom__';
      line.querySelector('[data-a=shortcut]').value = shortcut;
    }
  }
  line.querySelector('[data-a=key]').addEventListener('change', sync);
  line.querySelector('[data-a=repeat]').value = vals.repeat || 1;
  if (vals.type === 'text') line.querySelector('[data-a=text]').value = vals.value || '';
  if (vals.type === 'click') {
    line.querySelector('[data-a=selector]').value = vals.value || '';
    line.querySelector('[data-a=interval]').value = vals.interval ?? 0;
  }
  if (vals.type === 'next') {
    line.querySelector('[data-a=next-mode]').value = vals.mode === 'ad_aware' ? 'ended' : (vals.mode || 'interval');
    line.querySelector('[data-a=interval]').value = vals.mode === 'ad_aware' ? 180 : (vals.interval ?? 180);
    line.querySelector('[data-a=check-ads]').checked = vals.check_ads === true || vals.mode === 'ad_aware';
  }
  line.querySelector('[data-a=next-mode]').addEventListener('change', sync);
  line.querySelector('[data-a=type]').addEventListener('change', () => {
    if (line.querySelector('[data-a=type]').value === 'next'
        && Number(line.querySelector('[data-a=interval]').value) === 0) {
      line.querySelector('[data-a=interval]').value = 180;
    }
    sync();
  });
  line.querySelector('.plan-x').addEventListener('click', () => { line.remove(); refreshActCount(box); savePlan(); });
  sync();
  box.querySelector('.act-list').appendChild(line);
  refreshActCount(box);
}

function readActions(box) {
  return [...box.querySelectorAll('.act-line')].map(l => {
    const type = l.querySelector('[data-a=type]').value;
    return {
      at: l.querySelector('[data-a=at]').value.trim(),
      type,
      value: type === 'key'
        ? (l.querySelector('[data-a=key]').value === '__custom__'
            ? l.querySelector('[data-a=shortcut]').value.trim()
            : l.querySelector('[data-a=key]').value)
        : (type === 'click' ? l.querySelector('[data-a=selector]').value.trim()
          : (type === 'next' ? '' : l.querySelector('[data-a=text]').value)),
      repeat: type === 'key' ? l.querySelector('[data-a=repeat]').value : 1,
      interval: (type === 'click' || type === 'next') ? l.querySelector('[data-a=interval]').value : 0,
      mode: type === 'next' ? l.querySelector('[data-a=next-mode]').value : 'interval',
      check_ads: type === 'next' ? l.querySelector('[data-a=check-ads]').checked : false,
    };
  });
}

function refreshActCount(box) {
  const n = box.querySelectorAll('.act-line').length;
  const btn = box._btn;
  btn.textContent = n ? `Actions (${n})` : 'Actions';
}

function addPlanRow(vals = {}) {
  const tr = document.createElement('tr');
  tr.className = 'step-row';
  tr.innerHTML = `
    <td><input type="text" data-f="no" placeholder="e.g. 14" /></td>
    <td><input type="text" data-f="url" placeholder="e.g. example.com" /></td>
    <td><input type="number" data-f="seconds" min="5" placeholder="30" /></td>
    <td><input type="checkbox" data-f="scroll" title="Scroll the page down during this time" /></td>
    <td><button class="btn btn-ghost btn-small act-btn" title="Press keys, type text, or click buttons automatically">Actions</button></td>
    <td><button class="plan-x" title="Remove this step">&times;</button></td>`;
  tr.querySelector('[data-f=no]').value = vals.no || '';
  tr.querySelector('[data-f=url]').value = vals.url || '';
  tr.querySelector('[data-f=seconds]').value = vals.seconds || '';
  tr.querySelector('[data-f=scroll]').checked = Boolean(vals.scroll);

  const sub = document.createElement('tr');
  sub.className = 'act-row';
  sub.hidden = true;
  sub.innerHTML = `<td colspan="6"><div class="act-box">
      <div class="act-help">Happens automatically while this page is open. For automatic mobile/desktop navigation, choose Next playlist item. Choose Next timing independently (every N seconds of video playback or when the video ends). Optionally tick Check ads every 15 seconds: it only clicks Skip Ad if available, without altering your Next timing.</div>
      <div class="act-list"></div>
      <button class="btn btn-ghost btn-small act-add">+ Add action</button></div></td>`;
  const box = sub.querySelector('.act-box');
  box._btn = tr.querySelector('.act-btn');
  (vals.actions || []).forEach(a => addActionLine(box, a));
  sub.hidden = !(vals.actions && vals.actions.length);

  tr.querySelector('.act-btn').addEventListener('click', () => { sub.hidden = !sub.hidden; });
  sub.querySelector('.act-add').addEventListener('click', () => { addActionLine(box, { at: '', type: 'key' }); savePlan(); });
  tr.querySelector('.plan-x').addEventListener('click', () => { tr.remove(); sub.remove(); savePlan(); });
  sub.addEventListener('input', savePlan);
  sub.addEventListener('change', savePlan);
  tr.addEventListener('input', savePlan);
  planRows.appendChild(tr);
  planRows.appendChild(sub);
  refreshActCount(box);
}

function readPlanRows() {
  return [...planRows.querySelectorAll('tr.step-row')].map(tr => ({
    no: tr.querySelector('[data-f=no]').value.trim(),
    url: tr.querySelector('[data-f=url]').value.trim(),
    seconds: tr.querySelector('[data-f=seconds]').value.trim(),
    scroll: tr.querySelector('[data-f=scroll]').checked,
    actions: readActions(tr.nextElementSibling.querySelector('.act-box')),
  }));
}

function planMode() {
  return document.querySelector('input[name=plan-mode]:checked').value;
}

function savePlan() {
  try { localStorage.setItem('planSteps', JSON.stringify({ rows: readPlanRows(), mode: planMode() })); } catch (e) {}
}

function loadPlan() {
  let saved = null;
  try { saved = JSON.parse(localStorage.getItem('planSteps') || 'null'); } catch (e) {}
  planRows.innerHTML = '';
  const rows = saved && saved.rows && saved.rows.length ? saved.rows : [{}, {}];
  rows.forEach(addPlanRow);
  if (saved && saved.mode) {
    const r = document.querySelector(`input[name=plan-mode][value=${saved.mode}]`);
    if (r) r.checked = true;
  }
}

const STATE_TEXT = {
  waiting: 'waiting', opening: 'opening...', running: 'running', closing: 'closing...',
  done: 'done', failed: 'FAILED', stopped: 'stopped',
};

async function pollPlan() {
  let st;
  try { st = await window.pywebview.api.plan_status(); } catch (e) { return; }
  if (!st.items.length) { planStatus.hidden = true; return; }
  planStatus.hidden = false;
  const lines = st.items.map(i => {
    let t = `NO. ${i.no}  ${i.url.replace(/^https?:\/\//, '')}`;
    if (i.pages_total > 1) t += `  (site ${i.page_index + 1} of ${i.pages_total})`;
    t += `  -  ${STATE_TEXT[i.state] || i.state}`;
    if (i.state === 'running') t += `  (${i.left}s left${i.scroll ? ', scrolling' : ''})`;
    if (i.note) t += `  - ${i.note}`;
    return t;
  });
  if (!st.active) lines.push('', 'Plan finished.');
  planStatus.textContent = lines.join('\n');
  document.getElementById('plan-run').disabled = st.active;
  document.getElementById('open-count').dataset.plan = st.active ? '1' : '';
  if (!st.active && planTimer) { clearInterval(planTimer); planTimer = null; refreshOpenState(); }
}

function startPlanPolling() {
  if (planTimer) clearInterval(planTimer);
  planTimer = setInterval(pollPlan, 1000);
  pollPlan();
}

document.getElementById('nav-plan').addEventListener('click', (e) => {
  e.preventDefault();
  if (!planRows.children.length) loadPlan();
  planModal.hidden = false;
  startPlanPolling();
});
document.getElementById('plan-close').addEventListener('click', () => { planModal.hidden = true; });
document.getElementById('plan-add-row').addEventListener('click', () => { addPlanRow(); });

// --- Paste a script: one line per step, fills the table for you ---
const pasteBox = document.getElementById('plan-paste-box');
const pasteText = document.getElementById('plan-paste-text');
const pasteMsg = document.getElementById('plan-paste-msg');
document.getElementById('plan-paste-toggle').addEventListener('click', () => { pasteBox.hidden = !pasteBox.hidden; });

async function fillFromScript() {
  const res = await window.pywebview.api.plan_parse_script(pasteText.value);
  pasteMsg.hidden = false;
  if (!res.ok) {
    pasteMsg.textContent = res.problems.join('\n');
    return false;
  }
  planRows.innerHTML = '';
  res.rows.forEach(addPlanRow);
  savePlan();
  pasteMsg.textContent = `Filled ${res.rows.length} step(s). Check the table above, then press Run plan.`;
  return true;
}
document.getElementById('plan-paste-fill').addEventListener('click', fillFromScript);
document.getElementById('plan-paste-run').addEventListener('click', async () => {
  if (await fillFromScript()) document.getElementById('plan-run').click();
});
document.querySelectorAll('input[name=plan-mode]').forEach(r => r.addEventListener('change', savePlan));
document.getElementById('plan-run').addEventListener('click', async () => {
  savePlan();
  const res = await window.pywebview.api.plan_run(readPlanRows(), planMode());
  setStatus(res.message, res.ok ? 'ok' : 'bad');
  if (!res.ok) {
    planStatus.hidden = false;
    planStatus.textContent = (res.problems || [res.message]).join('\n');
    return;
  }
  startPlanPolling();
});
document.getElementById('plan-stop').addEventListener('click', async () => {
  const res = await window.pywebview.api.plan_stop();
  setStatus(res.message, 'ok');
});

// --- Rename modal ---
const renameModal = document.getElementById('rename-modal');
const renameNameInput = document.getElementById('rename-name');
let currentRenameFile = null;

function openRenameModal(filename) {
  currentRenameFile = filename;
  const profile = allProfiles.find(p => p.file === filename);
  renameNameInput.value = profile ? profile.id : '';
  renameModal.hidden = false;
  renameNameInput.focus();
  renameNameInput.select();
}

function closeRenameModal() {
  renameModal.hidden = true;
  currentRenameFile = null;
}

document.getElementById('rename-cancel').addEventListener('click', closeRenameModal);
renameModal.addEventListener('click', (e) => { if (e.target === renameModal) closeRenameModal(); });

document.getElementById('rename-save').addEventListener('click', async () => {
  if (!currentRenameFile) return;
  setStatus('Renaming…', 'busy');
  const result = await window.pywebview.api.rename_profile(currentRenameFile, renameNameInput.value);
  setStatus(result.message, result.ok ? 'ok' : 'bad');
  closeRenameModal();
  if (result.ok) await loadProfiles();
});

// --- Client details modal ---
const clientModal = document.getElementById('client-modal');
const clientModalSub = document.getElementById('client-modal-sub');
const clientNameInput = document.getElementById('client-name');
const clientAccountInput = document.getElementById('client-account');
let currentClientFile = null;

function openClientModal(file) {
  const p = allProfiles.find(x => x.file === file);
  if (!p) return;
  currentClientFile = file;
  clientModalSub.textContent = `Profile NO. ${p.number} · ${p.id}`;
  clientNameInput.value = p.client || '';
  clientAccountInput.value = p.account || '';
  clientModal.hidden = false;
  clientNameInput.focus();
}

function closeClientModal() {
  clientModal.hidden = true;
  currentClientFile = null;
}

document.getElementById('client-cancel').addEventListener('click', closeClientModal);
clientModal.addEventListener('click', (e) => { if (e.target === clientModal) closeClientModal(); });

document.getElementById('client-save').addEventListener('click', async () => {
  if (!currentClientFile) return;
  setStatus('Saving client details…', 'busy');
  const result = await window.pywebview.api.set_client_info(currentClientFile, clientNameInput.value, clientAccountInput.value);
  setStatus(result.message, result.ok ? 'ok' : 'bad');
  closeClientModal();
  if (result.ok) await loadProfiles();
});

// --- Fingerprint edit modal ---
const fpModal = document.getElementById('fp-modal');
const fpSub = document.getElementById('fp-modal-sub');
const fpPlatform = document.getElementById('fp-platform');
const fpGpuField = document.getElementById('fp-gpu-field');
const fpGpu = document.getElementById('fp-gpu');
const fpDeviceClass = document.getElementById('fp-device-class');
const fpHardwareLabel = document.getElementById('fp-hardware-label');
const fpHardware = document.getElementById('fp-hardware');
const fpLocale = document.getElementById('fp-locale');
const fpSeed = document.getElementById('fp-seed');
const fpUaPreview = document.getElementById('fp-user-agent-preview');
const fpFontsPreview = document.getElementById('fp-fonts-preview');
const fpIosCaveat = document.getElementById('fp-ios-caveat');

let fpOptions = null;      // fetched once, cached — the pools rarely change mid-session
let currentFpFile = null;

function fillSelect(select, options) {
  select.innerHTML = options.map(o => `<option value="${o.value}">${o.label}</option>`).join('');
}

function currentPlatformMeta() {
  return fpOptions.platforms.find(p => p.value === fpPlatform.value);
}

// Desktop (Windows/macOS): GPU picked independently of hardware/screen —
// any GPU legitimately pairs with any monitor/RAM on a real PC.
// Mobile (Android/iOS): GPU is hidden — a phone's chip/GPU/screen come as
// one fixed real-device bundle, so the "hardware" dropdown becomes the
// device picker instead, and there's nothing separate to choose for GPU.
function refreshForPlatformKind() {
  const meta = currentPlatformMeta();
  const isMobile = meta.kind === 'mobile';
  fpGpuField.hidden = isMobile;
  fpHardwareLabel.textContent = isMobile ? 'Device' : 'Hardware / screen';
  fpIosCaveat.hidden = fpPlatform.value !== 'ios';

  fillSelect(fpDeviceClass, meta.device_classes);
  if (!isMobile) fillSelect(fpGpu, fpOptions.gpus[fpPlatform.value]);
  refreshHardwareOptions();
  updatePreview();
}

function refreshHardwareOptions() {
  const meta = currentPlatformMeta();
  const source = meta.kind === 'mobile'
    ? fpOptions.devices[fpPlatform.value][fpDeviceClass.value]
    : fpOptions.hardware[fpDeviceClass.value];
  fillSelect(fpHardware, source);
  updatePreview();
}

// Live UA/fonts preview — recomputed client-side from cached fpOptions on
// every relevant change, no server round trip needed. This is what was
// broken before (switching Platform didn't update the preview text).
function updatePreview() {
  const meta = currentPlatformMeta();
  fpFontsPreview.textContent = meta.fonts_preview || '';
  if (meta.kind === 'mobile') {
    const devices = fpOptions.devices[fpPlatform.value][fpDeviceClass.value];
    const chosen = devices[fpHardware.value] || devices[0];
    fpUaPreview.textContent = chosen ? chosen.ua_preview : '';
  } else {
    fpUaPreview.textContent = meta.ua_preview || '';
  }
}

fpPlatform.addEventListener('change', refreshForPlatformKind);
fpDeviceClass.addEventListener('change', refreshHardwareOptions);
fpHardware.addEventListener('change', updatePreview);

document.getElementById('fp-randomize-seed').addEventListener('click', () => {
  fpSeed.value = Math.floor(100000 + Math.random() * 900000);
});

async function openFingerprintModal(filename) {
  currentFpFile = filename;
  fpSub.textContent = filename;

  if (!fpOptions) {
    fpOptions = await window.pywebview.api.get_fingerprint_options();
    fillSelect(fpPlatform, fpOptions.platforms);
    fillSelect(fpLocale, fpOptions.locales);
  }

  const config = await window.pywebview.api.get_profile_config(filename);
  if (!config.ok) {
    setStatus(config.message, 'bad');
    return;
  }

  fpPlatform.value = config.platform;
  const meta = currentPlatformMeta();
  const isMobile = meta.kind === 'mobile';
  fpGpuField.hidden = isMobile;
  fpHardwareLabel.textContent = isMobile ? 'Device' : 'Hardware / screen';
  fpIosCaveat.hidden = config.platform !== 'ios';

  fillSelect(fpDeviceClass, meta.device_classes);
  fpDeviceClass.value = config.device_class;

  if (!isMobile) {
    fillSelect(fpGpu, fpOptions.gpus[config.platform]);
    fpGpu.value = config.gpu_index;
    fillSelect(fpHardware, fpOptions.hardware[config.device_class]);
    fpHardware.value = config.hardware_index;
  } else {
    fillSelect(fpHardware, fpOptions.devices[config.platform][config.device_class]);
    fpHardware.value = config.device_index;
  }

  fpLocale.value = config.locale_index;
  fpSeed.value = config.canvas_seed;
  updatePreview();

  fpModal.hidden = false;
}

function closeFpModal() {
  fpModal.hidden = true;
  currentFpFile = null;
}

document.getElementById('fp-cancel').addEventListener('click', closeFpModal);
fpModal.addEventListener('click', (e) => { if (e.target === fpModal) closeFpModal(); });

document.getElementById('fp-save').addEventListener('click', async () => {
  if (!currentFpFile) return;
  const meta = currentPlatformMeta();
  const isMobile = meta.kind === 'mobile';
  const config = {
    platform: fpPlatform.value,
    device_class: fpDeviceClass.value,
    locale_index: fpLocale.value,
    canvas_seed: fpSeed.value,
  };
  if (isMobile) {
    config.device_index = fpHardware.value;
  } else {
    config.gpu_index = fpGpu.value;
    config.hardware_index = fpHardware.value;
  }
  setStatus('Saving fingerprint…', 'busy');
  const result = await window.pywebview.api.save_profile_config(currentFpFile, config);
  setStatus(result.message, result.ok ? 'ok' : 'bad');
  closeFpModal();
  if (result.ok) await loadProfiles();
});

document.getElementById('btn-generate').addEventListener('click', async () => {
  const count = genCountInput.value;
  setStatus(`Generating ${count} profiles…`, 'busy');
  const result = await window.pywebview.api.generate_profiles(count);
  setStatus(result.message, result.ok ? 'ok' : 'bad');
  if (result.ok) await loadProfiles();
});

document.getElementById('nav-open-folder').addEventListener('click', async (e) => {
  e.preventDefault();
  await window.pywebview.api.open_profiles_folder();
});

// --- Single-profile proxy modal ---
const proxyModal = document.getElementById('proxy-modal');
const proxyModalSub = document.getElementById('proxy-modal-sub');
const proxyPasteInput = document.getElementById('proxy-paste');
const proxyServerInput = document.getElementById('proxy-server');
const proxyUsernameInput = document.getElementById('proxy-username');
const proxyPasswordInput = document.getElementById('proxy-password');
let currentEditFile = null;

// Splits a pasted proxy into server/username/password, accepting either
// "server,username,password" (comma-separated, server can already include
// http://) or "host:port:username:password" (colon-separated — the format
// providers like Decodo export directly).
function parseProxyPaste(text) {
  text = text.trim();
  if (text.includes(',')) {
    const parts = text.split(',');
    if (parts.length < 2) return null;
    let server = parts[0].trim();
    if (!/^[a-z][a-z0-9+.-]*:\/\//i.test(server)) server = 'http://' + server;
    return {
      server,
      username: (parts[1] || '').trim(),
      password: parts.slice(2).join(',').trim(),
    };
  }
  const colonParts = text.split(':');
  if (colonParts.length >= 4 && !/^https?:/i.test(text)) {
    const [host, port, username, ...rest] = colonParts;
    return { server: `http://${host}:${port}`, username, password: rest.join(':') };
  }
  return null;
}

proxyPasteInput.addEventListener('input', () => {
  const parsed = parseProxyPaste(proxyPasteInput.value);
  if (parsed) {
    proxyServerInput.value = parsed.server;
    proxyUsernameInput.value = parsed.username;
    proxyPasswordInput.value = parsed.password;
  }
});

async function openProxyModal(filename) {
  currentEditFile = filename;
  proxyModalSub.textContent = filename;
  proxyPasteInput.value = '';
  const current = await window.pywebview.api.get_profile_proxy(filename);
  proxyServerInput.value = current.ok ? current.server : '';
  proxyUsernameInput.value = current.ok ? current.username : '';
  proxyPasswordInput.value = current.ok ? current.password : '';
  document.getElementById('proxy-start-url').value = current.ok ? (current.start_url || '') : '';
  proxyModal.hidden = false;
  proxyPasteInput.focus();
}

function closeProxyModal() {
  proxyModal.hidden = true;
  currentEditFile = null;
}

document.getElementById('proxy-cancel').addEventListener('click', closeProxyModal);
proxyModal.addEventListener('click', (e) => { if (e.target === proxyModal) closeProxyModal(); });

document.getElementById('proxy-save').addEventListener('click', async () => {
  if (!currentEditFile) return;
  setStatus(`Saving proxy for ${currentEditFile}…`, 'busy');
  const result = await window.pywebview.api.save_profile_proxy(
    currentEditFile,
    proxyServerInput.value,
    proxyUsernameInput.value,
    proxyPasswordInput.value,
    document.getElementById('proxy-start-url').value
  );
  setStatus(result.message, result.ok ? 'ok' : 'bad');
  closeProxyModal();
  if (result.ok) { await loadProfiles(); renderProxyManager(); }
});

// --- Bulk proxy modal ---
const bulkModal = document.getElementById('bulk-modal');
const bulkProxiesInput = document.getElementById('bulk-proxies');

document.getElementById('nav-bulk-proxy').addEventListener('click', (e) => {
  e.preventDefault();
  const rb = document.getElementById('bulk-result');
  if (rb) rb.hidden = true;
  bulkModal.hidden = false;
  bulkProxiesInput.focus();
});

function closeBulkModal() {
  bulkModal.hidden = true;
}

document.getElementById('bulk-cancel').addEventListener('click', closeBulkModal);
bulkModal.addEventListener('click', (e) => { if (e.target === bulkModal) closeBulkModal(); });

document.getElementById('bulk-save').addEventListener('click', async () => {
  const text = bulkProxiesInput.value;
  const resultBox = document.getElementById('bulk-result');
  resultBox.hidden = true;
  setStatus('Assigning proxies…', 'busy');
  const result = await window.pywebview.api.bulk_assign_proxies(text);
  setStatus(result.message, result.ok ? 'ok' : 'bad');
  const lines = [].concat(result.details || [], (result.skipped || []).map((s) => 'SKIPPED — ' + s));
  if (result.ok) { await loadProfiles(); renderProxyManager(); }
  if (result.ok && !(result.skipped && result.skipped.length)) {
    closeBulkModal();
    bulkProxiesInput.value = '';
  } else if (lines.length) {
    // Keep the box open so the user can see exactly which lines were
    // assigned and which weren't, instead of the result vanishing.
    resultBox.textContent = lines.join('\n');
    resultBox.hidden = false;
  }
});

// --- Built-in local API panel ---
const apiModal = document.getElementById('api-modal');

function apiExampleText(st) {
  return `# pip install patchright requests   (or playwright)
import requests
from patchright.sync_api import sync_playwright

BASE = "${st.url}"
HEAD = {"Authorization": "Bearer ${st.token}"}

def call(route, **body):
    r = requests.post(BASE + route, json=body, headers=HEAD).json()
    if r["error"]["code"] != 0:
        raise RuntimeError(r["error"]["message"])
    return r["data"]

print(call("profile-list", limit=5))                 # NO., name, group, is_open...
info = call("profile-open", profile_id=14)           # the profile in row NO. 14
with sync_playwright() as p:
    browser = p.chromium.connect_over_cdp(info["ws"])
    page = browser.contexts[0].pages[0]
    page.goto("https://example.com")
call("profile-close", profile_id=14)

# also: profile-open-batch {"profiles": ["1-5", 14]}, profile-opened-list,
# profile-close-all, profile-update-proxy, proxy-bulk-assign {"text": "..."}`;
}

function renderApiStatus(st) {
  document.getElementById('api-enabled').checked = st.enabled;
  document.getElementById('api-port').value = st.port;
  document.getElementById('api-token').value = st.token;
  document.getElementById('api-example').value = apiExampleText(st);
  const line = document.getElementById('api-status-line');
  if (st.error) {
    line.textContent = st.error;
  } else if (st.running) {
    line.textContent = `Running at ${st.url}  -  ${st.open_profiles} profile(s) open right now.`;
  } else {
    line.textContent = 'Off.';
  }
}

async function copyText(text, okMsg) {
  try {
    await navigator.clipboard.writeText(text);
    setStatus(okMsg, 'ok');
  } catch (e) {
    setStatus('Couldn\'t copy automatically - select the text and press Ctrl+C.', 'bad');
  }
}

document.getElementById('nav-api').addEventListener('click', async (e) => {
  e.preventDefault();
  renderApiStatus(await window.pywebview.api.api_status());
  apiModal.hidden = false;
});
document.getElementById('api-close').addEventListener('click', () => { apiModal.hidden = true; });
apiModal.addEventListener('click', (e) => { if (e.target === apiModal) apiModal.hidden = true; });
document.getElementById('api-enabled').addEventListener('change', async (e) => {
  renderApiStatus(await window.pywebview.api.api_set_enabled(e.target.checked));
});
document.getElementById('api-save-port').addEventListener('click', async () => {
  const res = await window.pywebview.api.api_set_port(document.getElementById('api-port').value);
  renderApiStatus(res);
  setStatus(res.message, res.ok ? 'ok' : 'bad');
});
document.getElementById('api-new-token').addEventListener('click', async () => {
  renderApiStatus(await window.pywebview.api.api_regenerate_token());
  setStatus('New token created - update any scripts using the old one.', 'ok');
});
document.getElementById('api-copy-token').addEventListener('click', () =>
  copyText(document.getElementById('api-token').value, 'Token copied.'));
document.getElementById('api-selftest').addEventListener('click', async () => {
  const out = document.getElementById('api-selftest-result');
  out.textContent = 'Testing...';
  const r = await window.pywebview.api.api_selftest();
  out.textContent = r.message;
  out.style.color = r.ok ? '#4ade80' : '#f87171';
});
document.getElementById('api-save-guide').addEventListener('click', async () => {
  const r = await window.pywebview.api.api_save_guide();
  setStatus(r.message, r.ok ? 'ok' : 'bad');
  const out = document.getElementById('api-selftest-result');
  out.textContent = r.message;
  out.style.color = r.ok ? '#4ade80' : '#f87171';
});
document.getElementById('api-copy-link').addEventListener('click', async () => {
  const st = await window.pywebview.api.api_status();
  copyText(st.url, 'Link copied: ' + st.url);
});
document.getElementById('api-copy-token-top').addEventListener('click', () =>
  copyText(document.getElementById('api-token').value, 'Token copied.'));
document.getElementById('api-copy-example').addEventListener('click', () =>
  copyText(document.getElementById('api-example').value, 'Example copied.'));

// Profiles only load once authenticated — see the auth gate logic below,
// which calls loadProfiles() itself after a successful sign-in or restore.

// --- Auth gate ---
const authGate = document.getElementById('auth-gate');
const appShell = document.getElementById('app-shell');
const authEmailInput = document.getElementById('auth-email');
const authPasswordInput = document.getElementById('auth-password');
const authNote = document.getElementById('auth-note');
const cloudSignedInAs = document.getElementById('cloud-signed-in-as');

function setAuthNote(text, mode) {
  authNote.textContent = text;
  authNote.className = 'auth-note' + (mode ? ' ' + mode : '');
}

async function enterApp(email) {
  authGate.hidden = true;
  appShell.hidden = false;
  cloudSignedInAs.textContent = email;

  // Automatically load whatever's already in your account, so profiles
  // are there the moment you sign in — no manual Pull needed on first load.
  setStatus('Loading your profiles from the cloud…', 'busy');
  const pullResult = await window.pywebview.api.cloud_pull();
  if (!pullResult.ok) {
    setStatus(pullResult.message, 'bad');
  }
  await loadProfiles();
  await loadGroups();
}

document.getElementById('auth-signup').addEventListener('click', async () => {
  setAuthNote('Creating account…');
  const result = await window.pywebview.api.cloud_sign_up(authEmailInput.value, authPasswordInput.value);
  setAuthNote(result.message, result.ok ? 'ok' : 'bad');
});

document.getElementById('auth-signin').addEventListener('click', async () => {
  setAuthNote('Signing in…');
  const codeRow = document.getElementById('auth-code-row');
  let result;
  if (!codeRow.hidden && document.getElementById('auth-code').value.trim()) {
    result = await window.pywebview.api.cloud_sign_in_code(document.getElementById('auth-code').value);
  } else {
    result = await window.pywebview.api.cloud_sign_in(authEmailInput.value, authPasswordInput.value);
    if (result.need_code) { codeRow.hidden = false; setAuthNote(result.message, 'ok'); return; }
  }
  if (result.ok) {
    codeRow.hidden = true; document.getElementById('auth-code').value = '';
    await enterApp(authEmailInput.value);
  } else {
    setAuthNote(result.message, 'bad');
  }
});

document.getElementById('btn-cloud-pull').addEventListener('click', async () => {
  setStatus('Pulling profiles from the cloud…', 'busy');
  const result = await window.pywebview.api.cloud_pull();
  setStatus(result.message, result.ok ? 'ok' : 'bad');
  if (result.ok) await loadProfiles();
});

document.getElementById('btn-cloud-push').addEventListener('click', async () => {
  setStatus('Pushing profiles to the cloud…', 'busy');
  const result = await window.pywebview.api.cloud_push();
  setStatus(result.message, result.ok ? 'ok' : 'bad');
});

document.getElementById('btn-cloud-signout').addEventListener('click', async () => {
  await window.pywebview.api.cloud_sign_out();
  appShell.hidden = true;
  authGate.hidden = false;
  authEmailInput.value = '';
  authPasswordInput.value = '';
  setAuthNote('');
});

// On startup: make sure Chromium is actually installed before showing
// anything else — no point letting someone sign in and pick a profile if
// Launch would just fail moments later because the browser engine isn't
// there yet. The setup gate stays up (with a retry option on failure)
// until this resolves; only then do we move on to the normal auth-gate /
// session-restore flow (which itself keeps the gate up until THAT
// resolves, so there's no flash of the profile table before we know
// whether you're actually signed in).
window.addEventListener('pywebviewready', async () => {
  const setupGate = document.getElementById('setup-gate');
  const setupStatus = document.getElementById('setup-status');
  const setupSpinner = document.getElementById('setup-spinner');
  const setupRetry = document.getElementById('setup-retry');

  async function runChromiumSetup() {
    try {
      setupStatus.textContent = 'Checking for updates...';
      const st = await window.pywebview.api.startup_tasks();
      if (st && st.updating) {
        setupStatus.textContent = 'Updating Trickster - it will reopen by itself in a moment.';
        return;
      }
    } catch (e) { /* carry on */ }
    setupStatus.textContent = 'Setting up the browser engine — this can take a minute on first run.';
    setupSpinner.hidden = false;
    setupRetry.hidden = true;
    const poll = setInterval(async () => {
      try {
        const st = await window.pywebview.api.engine_status();
        if (st && st.text) setupStatus.textContent = st.text;
      } catch (e) { /* ignore */ }
    }, 1000);
    let result;
    try {
      result = await window.pywebview.api.ensure_chromium();
    } finally {
      clearInterval(poll);
    }
    if (result.ok) {
      setupGate.hidden = true;
      authGate.hidden = false;
      let restored = await window.pywebview.api.cloud_try_restore();
      // No internet right now? Your saved sign-in is kept - keep trying for a minute.
      for (let i = 0; !restored.signed_in && restored.offline && i < 12; i++) {
        setAuthNote('Waiting for the internet... you will be signed in automatically.');
        await new Promise(r => setTimeout(r, 5000));
        restored = await window.pywebview.api.cloud_try_restore();
      }
      if (restored.signed_in) {
        setAuthNote('');
        await enterApp(restored.email);
      } else if (restored.offline) {
        setAuthNote("Can't reach the internet. Check your connection and reopen Trickster - you won't need to sign in again.");
      }
      // else: gate just stays visible, waiting for sign-in — nothing else to do.
    } else {
      setupSpinner.hidden = true;
      setupStatus.textContent = result.message || 'Browser engine setup failed.';
      setupRetry.hidden = false;
    }
  }

  setupRetry.addEventListener('click', runChromiumSetup);
  await runChromiumSetup();
});

// --- Team management ---
const teamModal = document.getElementById('team-modal');
const teamMembersList = document.getElementById('team-members-list');
const teamInviteRow = document.getElementById('team-invite-row');
const teamInviteLabel = document.getElementById('team-invite-label');
const teamInviteRole = document.getElementById('team-invite-role');
const teamInviteResult = document.getElementById('team-invite-result');
const teamJoinCode = document.getElementById('team-join-code');

async function loadTeamMembers() {
  const roleResult = await window.pywebview.api.cloud_get_role();
  const canManage = roleResult.role === 'owner' || roleResult.role === 'admin';

  teamInviteRow.hidden = !canManage;
  teamInviteLabel.hidden = !canManage;

  const result = await window.pywebview.api.cloud_list_members();
  if (!result.ok) {
    teamMembersList.innerHTML = `<p class="modal-sub">${result.message}</p>`;
    return;
  }

  teamMembersList.innerHTML = result.members.map(m => `
    <div class="team-member-row">
      <span class="team-member-email">${m.email}</span>
      ${m.is_you ? '<span class="team-member-you">YOU</span>' : ''}
      ${canManage && !m.is_you && m.role !== 'owner' ? `
        <select data-role-user="${m.user_id}">
          <option value="staff" ${m.role === 'staff' ? 'selected' : ''}>Staff</option>
          <option value="admin" ${m.role === 'admin' ? 'selected' : ''}>Admin</option>
        </select>
        <button class="btn btn-ghost btn-small" data-remove-user="${m.user_id}">Remove</button>
      ` : `<span class="cell-sub">${m.role}</span>`}
    </div>
  `).join('');
}

document.getElementById('nav-team').addEventListener('click', async (e) => {
  e.preventDefault();
  teamInviteResult.hidden = true;
  teamJoinCode.value = '';
  teamModal.hidden = false;
  await loadTeamMembers();
});

document.getElementById('team-close').addEventListener('click', () => { teamModal.hidden = true; });
teamModal.addEventListener('click', (e) => { if (e.target === teamModal) teamModal.hidden = true; });

teamMembersList.addEventListener('change', async (e) => {
  const userId = e.target.getAttribute('data-role-user');
  if (!userId) return;
  setStatus('Updating role…', 'busy');
  const result = await window.pywebview.api.cloud_update_member_role(userId, e.target.value);
  setStatus(result.message, result.ok ? 'ok' : 'bad');
});

teamMembersList.addEventListener('click', async (e) => {
  const userId = e.target.getAttribute('data-remove-user');
  if (!userId) return;
  setStatus('Removing member…', 'busy');
  const result = await window.pywebview.api.cloud_remove_member(userId);
  setStatus(result.message, result.ok ? 'ok' : 'bad');
  if (result.ok) await loadTeamMembers();
});

document.getElementById('team-create-invite').addEventListener('click', async () => {
  setStatus('Creating invite…', 'busy');
  const result = await window.pywebview.api.cloud_create_invite(teamInviteRole.value);
  setStatus(result.message, result.ok ? 'ok' : 'bad');
  if (result.ok) {
    teamInviteResult.textContent = `Code: ${result.code} — share this with your teammate`;
    teamInviteResult.hidden = false;
  }
});

document.getElementById('team-join-btn').addEventListener('click', async () => {
  const code = teamJoinCode.value.trim();
  if (!code) return;
  setStatus('Joining team…', 'busy');
  const result = await window.pywebview.api.cloud_redeem_invite(code);
  setStatus(result.message, result.ok ? 'ok' : 'bad');
  if (result.ok) {
    teamJoinCode.value = '';
    await loadTeamMembers();
    await window.pywebview.api.cloud_pull();
    await loadProfiles();
  }
});

// --- Extension management ---
const extModal = document.getElementById('ext-modal');
const extList = document.getElementById('ext-list');

async function loadExtensions() {
  const lockStatus = await window.pywebview.api.get_extension_lock_status();
  const lockLabel = document.getElementById('ext-lock-status');
  if (lockStatus.unlocked) {
    lockLabel.textContent = lockStatus.unlock_at
      ? `Unlocked (unlock time ${lockStatus.unlock_at} has passed) — removal is available below.`
      : 'Unlocked.';
  } else if (lockStatus.unlock_at) {
    lockLabel.textContent = `Locked — unlocks at ${lockStatus.unlock_at}.`;
  } else {
    lockLabel.textContent = 'Locked — no unlock time set. Extensions cannot be removed.';
  }

  const extensions = await window.pywebview.api.list_extensions();
  if (extensions.length === 0) {
    extList.innerHTML = '<p class="modal-sub">No extensions added yet.</p>';
    return;
  }
  extList.innerHTML = extensions.map(e => `
    <div class="team-member-row">
      <span class="team-member-email">${e.name}</span>
      <span class="cell-sub">v${e.version}</span>
      ${lockStatus.unlocked
        ? `<button class="btn btn-ghost btn-small" data-remove-ext="${e.folder}">Remove</button>`
        : `<span class="cell-sub">🔒 locked</span>`}
    </div>
  `).join('');
}

extList.addEventListener('click', async (e) => {
  const folder = e.target.getAttribute('data-remove-ext');
  if (!folder) return;
  setStatus(`Removing ${folder}…`, 'busy');
  const result = await window.pywebview.api.remove_extension(folder);
  setStatus(result.message, result.ok ? 'ok' : 'bad');
  if (result.ok) await loadExtensions();
});

document.getElementById('ext-set-unlock').addEventListener('click', async () => {
  const value = document.getElementById('ext-unlock-input').value;
  if (!value) return;
  setStatus('Setting unlock time…', 'busy');
  const result = await window.pywebview.api.set_extension_unlock_time(value);
  setStatus(result.message, result.ok ? 'ok' : 'bad');
  if (result.ok) await loadExtensions();
});

document.getElementById('nav-extensions').addEventListener('click', async (e) => {
  e.preventDefault();
  extModal.hidden = false;
  await loadExtensions();
});

document.getElementById('ext-close').addEventListener('click', () => { extModal.hidden = true; });
extModal.addEventListener('click', (e) => { if (e.target === extModal) extModal.hidden = true; });

document.getElementById('ext-add-folder').addEventListener('click', async () => {
  setStatus('Waiting for folder selection…', 'busy');
  const result = await window.pywebview.api.add_extension_from_folder();
  setStatus(result.message, result.ok ? 'ok' : 'bad');
  if (result.ok) await loadExtensions();
});

document.getElementById('ext-add-zip').addEventListener('click', async () => {
  setStatus('Waiting for file selection…', 'busy');
  const result = await window.pywebview.api.add_extension_from_zip();
  setStatus(result.message, result.ok ? 'ok' : 'bad');
  if (result.ok) await loadExtensions();
});

document.getElementById('ext-add-webstore').addEventListener('click', async () => {
  const input = document.getElementById('ext-webstore-url');
  const value = input.value.trim();
  if (!value) return;
  setStatus('Downloading extension from Chrome Web Store…', 'busy');
  const result = await window.pywebview.api.add_extension_from_webstore(value);
  setStatus(result.message, result.ok ? 'ok' : 'bad');
  if (result.ok) {
    input.value = '';
    await loadExtensions();
  }
});


// --- Daily 13-machine fleet scheduling ---
const fleetModal = document.getElementById('fleet-modal');
let fleetTimer = null;
async function pollFleetStatus() {
  try {
    const st = await window.pywebview.api.fleet_status();
    document.getElementById('fleet-status').textContent =
      'Active: ' + !!st.active + ' | machine: ' + st.machine +
      ' | pass: ' + (st.pass_number || 0) + '/4' +
      ' | running: ' + st.running + ' | clips completed: ' + st.completed +
      ' | failed batches: ' + st.failed +
      (st.last_error ? ' | last error: ' + st.last_error : '');
  } catch (e) {
    document.getElementById('fleet-status').textContent = String(e);
  }
}
document.getElementById('nav-fleet').addEventListener('click', async (e) => {
  e.preventDefault();
  const res = await window.pywebview.api.fleet_config_read();
  document.getElementById('fleet-json').value = res.text || '';
  document.getElementById('fleet-message').textContent = res.message || '';
  fleetModal.hidden = false;
  await pollFleetStatus();
  if (fleetTimer) clearInterval(fleetTimer);
  fleetTimer = setInterval(pollFleetStatus, 1500);
});
document.getElementById('fleet-close').addEventListener('click', () => {
  fleetModal.hidden = true;
  if (fleetTimer) clearInterval(fleetTimer);
  fleetTimer = null;
});
document.getElementById('fleet-save').addEventListener('click', async () => {
  const res = await window.pywebview.api.fleet_config_save(
    document.getElementById('fleet-json').value);
  document.getElementById('fleet-message').textContent = res.message || JSON.stringify(res);
});
document.getElementById('fleet-start').addEventListener('click', async () => {
  const saved = await window.pywebview.api.fleet_config_save(
    document.getElementById('fleet-json').value);
  if (!saved.ok) {
    document.getElementById('fleet-message').textContent = saved.message;
    return;
  }
  const res = await window.pywebview.api.fleet_start();
  document.getElementById('fleet-message').textContent = res.message || JSON.stringify(res);
  await pollFleetStatus();
});
document.getElementById('fleet-stop').addEventListener('click', async () => {
  const res = await window.pywebview.api.fleet_stop();
  document.getElementById('fleet-message').textContent = res.message || JSON.stringify(res);
  await pollFleetStatus();
});


// --- Visible GitHub update checks ---
const updateModal = document.getElementById('update-modal');
const updateStatusText = document.getElementById('update-status-text');
const updateInstall = document.getElementById('update-install');
async function checkTricksterUpdate() {
  updateStatusText.textContent = 'Checking the official GitHub release...';
  updateInstall.hidden = true;
  try {
    const res = await window.pywebview.api.update_check_now();
    updateStatusText.textContent =
      (res.current ? 'Installed build: ' + res.current + '. ' : '') +
      (res.latest ? 'Latest release: ' + res.latest + '. ' : '') + (res.message || '');
    updateInstall.hidden = !res.available || !res.installed;
  } catch (e) {
    updateStatusText.textContent = 'Could not check for updates: ' + e;
  }
}
document.getElementById('nav-updates').addEventListener('click', async e => {
  e.preventDefault();
  updateModal.hidden = false;
  await checkTricksterUpdate();
});
document.getElementById('update-close').addEventListener('click', () => { updateModal.hidden = true; });
document.getElementById('update-check').addEventListener('click', checkTricksterUpdate);
updateInstall.addEventListener('click', async () => {
  if (!confirm('Install the latest Trickster update? Close any active browser profiles first.')) return;
  updateInstall.disabled = true;
  updateStatusText.textContent = 'Downloading the latest setup file...';
  try {
    const res = await window.pywebview.api.update_install_now();
    updateStatusText.textContent = res.message || 'Update requested.';
  } catch (e) {
    updateStatusText.textContent = 'Update failed: ' + e;
  } finally {
    updateInstall.disabled = false;
  }
});


// Copy and say so inside the open panel (the main status bar is hidden behind it).
async function copyTo(elId, text, okMsg) {
  const el = document.getElementById(elId);
  try { await navigator.clipboard.writeText(text); el.textContent = okMsg; }
  catch (e) { el.textContent = "Couldn't copy automatically - select the text and press Ctrl+C."; }
}

// --- My Computers: control every Trickster signed in to this account ---
const devicesModal = document.getElementById('devices-modal');
let devicesTimer = null;
let devicesChecked = new Set();   // device ids ticked in the list ('all' when none ticked)
let devicesSql = '';

function esc(t) {
  return String(t == null ? '' : t).replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
}

function devicesTarget() {
  return devicesChecked.size ? Array.from(devicesChecked) : 'all';
}

function renderDevices(st) {
  const setup = document.getElementById('devices-setup');
  const main = document.getElementById('devices-main');
  const msg = document.getElementById('devices-message');
  if (!st.ok || !st.signed_in) {
    setup.hidden = true; main.hidden = true;
    msg.textContent = st.message || 'Sign in to your account first.';
    return;
  }
  msg.textContent = st.warning || '';
  if (st.needs_setup) { setup.hidden = false; main.hidden = true; return; }
  setup.hidden = true; main.hidden = false;
  document.getElementById('devices-this-name').textContent = st.this_device.name;

  const list = document.getElementById('devices-list');
  list.innerHTML = '';
  st.devices.forEach(d => {
    const row = document.createElement('label');
    row.style.cssText = 'display:flex;align-items:center;gap:10px;padding:8px 10px;border:1px solid var(--border);border-radius:8px;';
    const cb = document.createElement('input');
    cb.type = 'checkbox'; cb.style.width = 'auto';
    cb.disabled = !d.online;
    cb.checked = devicesChecked.has(d.device_id);
    cb.addEventListener('change', () => {
      if (cb.checked) devicesChecked.add(d.device_id); else devicesChecked.delete(d.device_id);
    });
    const dot = document.createElement('span');
    dot.className = 'status-dot ' + (d.online ? 'ok' : 'bad');
    const info = document.createElement('span');
    const open = d.open_profiles.length ? d.open_profiles.length + ' open' : 'nothing open';
    info.innerHTML = '<strong>' + esc(d.name) + '</strong>' + (d.this ? ' (this computer)' : '') +
      ' <span style="opacity:.7">- ' + (d.online ? 'online, ' + esc(open) : 'offline' + (d.seconds_ago < 86400 ? ', last seen ' + (d.seconds_ago < 120 ? d.seconds_ago + ' sec' : Math.round(d.seconds_ago / 60) + ' min') + ' ago' : '')) +
      (d.jobs_running ? ', ' + d.jobs_running + ' job(s) running' : '') + '</span>';
    row.append(cb, dot, info);
    if (!d.this) {
      const rm = document.createElement('button');
      rm.className = 'btn btn-ghost';
      rm.style.cssText = 'margin-left:auto;padding:4px 10px;';
      rm.textContent = 'Remove';
      rm.title = d.online ? 'Takes it off the list. It comes back by itself while Trickster is open on it.' : 'Takes it off the list.';
      rm.addEventListener('click', async (ev) => {
        ev.preventDefault(); ev.stopPropagation();
        const res = await window.pywebview.api.devices_remove(d.device_id);
        if (!res.ok) document.getElementById('devices-result').textContent = res.message || '';
        await refreshDevices();
      });
      row.appendChild(rm);
    }
    list.appendChild(row);
  });
  if (!st.devices.length) list.textContent = 'No computers yet.';
  const hint = document.createElement('div');
  hint.className = 'modal-sub';
  hint.textContent = devicesChecked.size ? 'Sending to the ticked computers.' : 'Nothing ticked = sends to ALL online computers.';
  list.appendChild(hint);

  const dl = document.getElementById('devices-profile-options');
  if (dl.childElementCount !== st.profiles.length) {
    dl.innerHTML = st.profiles.map(p => '<option value="' + esc(p) + '">').join('');
  }
  const act = document.getElementById('devices-activity');
  act.innerHTML = st.activity.length ? st.activity.map(a =>
    '<div>' + esc(a.device) + ': ' + esc(a.what) + ' - <strong>' + esc(a.status) + '</strong>' +
    (a.note ? ' (' + esc(a.note) + ')' : '') + '</div>').join('') : 'Nothing sent yet.';
}

async function refreshDevices() {
  try { renderDevices(await window.pywebview.api.devices_status()); }
  catch (e) { document.getElementById('devices-message').textContent = String(e); }
}

async function devicesSend(promise) {
  const res = await promise;
  document.getElementById('devices-result').textContent = res.message || '';
  await refreshDevices();
}

document.getElementById('nav-devices').addEventListener('click', async (e) => {
  e.preventDefault();
  devicesModal.hidden = false;
  document.getElementById('devices-message').textContent = 'Loading...';
  await refreshDevices();
  if (devicesTimer) clearInterval(devicesTimer);
  devicesTimer = setInterval(refreshDevices, 4000);
});
document.getElementById('devices-close').addEventListener('click', () => {
  devicesModal.hidden = true;
  if (devicesTimer) clearInterval(devicesTimer);
  devicesTimer = null;
});
document.getElementById('devices-recheck').addEventListener('click', refreshDevices);
document.getElementById('devices-copy-sql').addEventListener('click', async () => {
  if (!devicesSql) devicesSql = (await window.pywebview.api.devices_setup_sql()).sql;
  copyTo('devices-message', devicesSql, 'Setup code copied. Now paste it into the Supabase SQL Editor and press Run.');
});
document.getElementById('devices-open-supabase').addEventListener('click', () => {
  window.pywebview.api.devices_open_supabase();
});
document.getElementById('devices-rename').addEventListener('click', async (e) => {
  e.preventDefault();
  document.getElementById('devices-rename-row').hidden = false;
  document.getElementById('devices-rename-input').value = document.getElementById('devices-this-name').textContent;
  document.getElementById('devices-rename-input').focus();
});
document.getElementById('devices-rename-save').addEventListener('click', async () => {
  const res = await window.pywebview.api.devices_rename(document.getElementById('devices-rename-input').value);
  if (!res.ok) { document.getElementById('devices-result').textContent = res.message; return; }
  document.getElementById('devices-rename-row').hidden = true;
  await refreshDevices();
});
document.getElementById('devices-open-btn').addEventListener('click', () =>
  devicesSend(window.pywebview.api.devices_command(devicesTarget(), 'open', document.getElementById('devices-profile').value)));
document.getElementById('devices-close-btn').addEventListener('click', () =>
  devicesSend(window.pywebview.api.devices_command(devicesTarget(), 'close', document.getElementById('devices-profile').value)));
document.getElementById('devices-closeall-btn').addEventListener('click', () =>
  devicesSend(window.pywebview.api.devices_command(devicesTarget(), 'close_all', null)));
document.getElementById('devices-run-btn').addEventListener('click', () =>
  devicesSend(window.pywebview.api.devices_job(
    devicesTarget(), document.getElementById('devices-profile').value,
    document.getElementById('devices-url').value,
    parseInt(document.getElementById('devices-seconds').value, 10) || 30,
    document.getElementById('devices-scroll').checked)));


// --- Clients: consent, phone numbers and one-time verification codes ---
const clientsModal = document.getElementById('clients-modal');
let clientsTimer = null;
let clientsSql = '';
let shownCode = '';

function renderClients(st) {
  const setup = document.getElementById('clients-setup');
  const main = document.getElementById('clients-main');
  const msg = document.getElementById('clients-message');
  if (!st.ok) { setup.hidden = true; main.hidden = true; msg.textContent = st.message || ''; return; }
  msg.textContent = '';
  if (st.needs_setup) { setup.hidden = false; main.hidden = true; return; }
  setup.hidden = true; main.hidden = false;
  document.getElementById('clients-site-row').hidden = !!st.site_url;

  const list = document.getElementById('clients-list');
  list.innerHTML = '';
  if (!st.clients.length) list.textContent = 'No clients yet. Add one above, then send them their link.';
  st.clients.forEach(c => {
    const card = document.createElement('div');
    card.style.cssText = 'padding:10px 12px;border:1px solid var(--border);border-radius:8px;display:flex;flex-direction:column;gap:6px;';
    const badge = {invited: 'waiting for them to accept', active: 'active', revoked: 'switched off'}[c.status] || c.status;
    const head = document.createElement('div');
    head.innerHTML = '<strong>' + esc(c.name) + '</strong> <span style="opacity:.7">- ' + esc(badge) +
      (c.phone ? ' - ' + esc(c.phone) + (c.phone_os ? ' (' + esc(c.phone_os) + ')' : '') : '') + '</span>';
    card.appendChild(head);

    const row = document.createElement('div');
    row.style.cssText = 'display:flex;flex-wrap:wrap;gap:6px;';
    const mk = (label, fn, cls) => {
      const b = document.createElement('button');
      b.className = 'btn ' + (cls || 'btn-ghost'); b.style.padding = '4px 10px'; b.textContent = label;
      b.addEventListener('click', fn); row.appendChild(b); return b;
    };
    if (c.status !== 'revoked') mk('Copy client link', () => copyTo('clients-message', c.link, 'Link copied. Send it to ' + c.name + '.'));
    if (c.phone) mk('Copy number', () => copyTo('clients-message', c.phone, 'Number copied.'));
    if (c.status === 'active') {
      (c.allowed_apps || ['tiktok', 'instagram']).forEach(app =>
        mk('Get ' + CLIENT_APP_NAMES[app] + ' code', () => clientsRequest(c.id, app), 'btn-primary'));
    }
    mk('Consent record', async () => {
      const r = await window.pywebview.api.clients_consent_record(c.id);
      document.getElementById('clients-message').textContent = r.ok ? 'Consent record saved to your Documents folder and opened.' : (r.message || '');
    });
    if (c.status === 'active') mk('Switch off', async () => {
      if (!confirm('Switch off access for ' + c.name + '? Their number and any waiting codes are erased.')) return;
      await window.pywebview.api.clients_revoke(c.id); await refreshClients();
    });
    mk('Delete', async () => {
      if (!confirm('Delete ' + c.name + ' from your list?')) return;
      await window.pywebview.api.clients_delete(c.id); await refreshClients();
    });
    card.appendChild(row);
    clientExtras(c, st, card);

    c.requests.forEach(r => {
      const line = document.createElement('div');
      line.style.cssText = 'padding:6px 8px;background:rgba(45,212,191,.08);border-radius:6px;';
      const plat = CLIENT_APP_NAMES[r.platform] || 'App';
      if (r.status === 'waiting') {
        line.textContent = plat + ' code requested. Now start the ' + plat + ' sign-up or login. Waiting for the code from ' + c.name + "'s phone...";
      } else {
        line.append(plat + ' code has arrived. ');
        const show = document.createElement('button');
        show.className = 'btn btn-primary'; show.style.padding = '2px 10px'; show.textContent = 'Show code';
        show.addEventListener('click', async () => {
          const res = await window.pywebview.api.clients_take(r.id);
          if (!res.ok) { document.getElementById('clients-message').textContent = res.message; await refreshClients(); return; }
          shownCode = res.code;
          document.getElementById('clients-code-label').textContent = plat + ' code for ' + c.name + ':';
          document.getElementById('clients-code').textContent = res.code;
          document.getElementById('clients-code-box').hidden = false;
          await refreshClients();
        });
        line.appendChild(show);
      }
      card.appendChild(line);
    });
    list.appendChild(card);
  });

  const nice = {requested: 'asked for a code', received: 'code arrived', used: 'code shown to staff',
                expired: 'code expired unused', cancelled: 'request cancelled', consented: 'accepted the terms',
                revoked: 'switched access off', access_ended: 'access period ended, number erased', apps_changed: 'changed the allowed apps'};
  const au = document.getElementById('clients-audit');
  au.innerHTML = st.audit.length ? st.audit.map(a =>
    '<div>' + esc(new Date(a.when).toLocaleString()) + ' - ' + esc(a.client) +
    (a.platform ? ' (' + esc(a.platform) + ')' : '') + ': ' + esc(nice[a.action] || a.action) +
    (a.who ? ' - by ' + esc(a.who) : '') + '</div>').join('') : 'Nothing yet.';
}

let clientProfilesCache = [];
function clientsMsg(t) { document.getElementById('clients-message').textContent = t || ''; }

function clientExtras(c, st, card) {
  const line = () => { const d = document.createElement('div'); d.style.cssText = 'display:flex;flex-wrap:wrap;gap:6px;align-items:center;font-size:13px;'; return d; };
  const btn = (label, fn, cls) => { const b = document.createElement('button'); b.className = 'btn ' + (cls || 'btn-ghost'); b.style.padding = '2px 8px'; b.textContent = label; b.addEventListener('click', fn); return b; };
  const nameOf = f => (clientProfilesCache.find(p => p.file === f) || {}).id || f;

  // Browser profiles linked to this client
  const pl = line();
  pl.append(Object.assign(document.createElement('span'), { textContent: 'Profiles:', style: 'opacity:.7' }));
  if (!c.profiles.length) pl.append(Object.assign(document.createElement('span'), { textContent: 'none linked', style: 'opacity:.6' }));
  c.profiles.forEach(f => {
    const chip = document.createElement('span');
    chip.style.cssText = 'display:inline-flex;gap:4px;align-items:center;padding:2px 6px;border:1px solid var(--border);border-radius:6px;';
    chip.append(document.createTextNode(nameOf(f)));
    if (c.status === 'active') (c.allowed_apps || []).forEach(app =>
      chip.append(btn('Open + ' + CLIENT_APP_NAMES[app] + ' code', async () => {
        const r = await window.pywebview.api.clients_open_and_request(c.id, f, app);
        clientsMsg(r.ok ? (r.launched ? 'Opening ' + nameOf(f) + '. Now start the ' + CLIENT_APP_NAMES[app] + ' sign-up or login.' : (r.launch_message || '')) : (r.message || ''));
        await refreshClients();
      }, 'btn-primary')));
    chip.append(btn('x', async () => { await window.pywebview.api.clients_link(c.id, f, false); await refreshClients(); }));
    pl.append(chip);
  });
  const sel = document.createElement('select');
  sel.style.cssText = 'max-width:200px;';
  sel.innerHTML = '<option value="">Link a profile...</option>' + clientProfilesCache.filter(p => !c.profiles.includes(p.file))
    .map(p => '<option value="' + esc(p.file) + '">' + esc(p.id) + '</option>').join('');
  sel.addEventListener('change', async () => {
    if (!sel.value) return;
    const r = await window.pywebview.api.clients_link(c.id, sel.value, true);
    clientsMsg(r.ok ? '' : r.message); await refreshClients();
  });
  pl.append(sel);
  card.appendChild(pl);

  // How long they have agreed to
  if (c.status !== 'revoked') {
    const al = line();
    al.append(Object.assign(document.createElement('span'), { textContent: 'Access:', style: 'opacity:.7' }));
    const ends = c.access_until ? 'ends ' + new Date(c.access_until).toLocaleDateString() : 'until switched off';
    al.append(document.createTextNode(ends));
    const as = document.createElement('select');
    as.innerHTML = '<option value="">Change...</option><option value="30">1 month from now</option><option value="90">3 months from now</option>' +
      '<option value="180">6 months from now</option><option value="365">12 months from now</option><option value="0">No end date</option>';
    as.addEventListener('change', async () => {
      if (as.value === '') return;
      const r = await window.pywebview.api.clients_access(c.id, Number(as.value));
      clientsMsg(r.ok ? '' : r.message); await refreshClients();
    });
    al.append(as);
    card.appendChild(al);
  }

  // Which team members can see this client (owner/admin only)
  if (st.can_manage && st.members.length) {
    const wl = line();
    wl.append(Object.assign(document.createElement('span'), { textContent: 'Also visible to:', style: 'opacity:.7' }));
    st.members.forEach(m => {
      const lab = document.createElement('label'); lab.style.cssText = 'display:inline-flex;gap:4px;align-items:center;';
      const cb = document.createElement('input'); cb.type = 'checkbox'; cb.checked = c.assigned.includes(m.user_id);
      cb.addEventListener('change', async () => {
        const r = await window.pywebview.api.clients_assign(c.id, m.user_id, cb.checked);
        clientsMsg(r.ok ? '' : r.message); await refreshClients();
      });
      lab.append(cb, document.createTextNode(m.name));
      wl.append(lab);
    });
    wl.append(Object.assign(document.createElement('span'), { textContent: '(owners and admins always see everyone)', style: 'opacity:.55' }));
    card.appendChild(wl);
  }
}

async function refreshClients() {
  const ae = document.activeElement;
  if (ae && (ae.tagName === 'SELECT') && document.getElementById('clients-list').contains(ae)) return;  // don't reset a dropdown while it is open
  try {
    if (!clientProfilesCache.length) { try { clientProfilesCache = await window.pywebview.api.list_profiles(); } catch (e) { /* ignore */ } }
    renderClients(await window.pywebview.api.clients_status());
  }
  catch (e) { document.getElementById('clients-message').textContent = String(e); }
}

async function clientsRequest(id, platform) {
  const res = await window.pywebview.api.clients_request(id, platform);
  document.getElementById('clients-message').textContent = res.ok ? '' : (res.message || '');
  await refreshClients();
}

document.getElementById('nav-clients').addEventListener('click', async (e) => {
  e.preventDefault();
  clientsModal.hidden = false;
  document.getElementById('clients-message').textContent = 'Loading...';
  await refreshClients();
  if (clientsTimer) clearInterval(clientsTimer);
  clientsTimer = setInterval(refreshClients, 4000);
});
document.getElementById('clients-close').addEventListener('click', () => {
  clientsModal.hidden = true;
  if (clientsTimer) clearInterval(clientsTimer);
  clientsTimer = null;
  shownCode = '';
  document.getElementById('clients-code').textContent = '';
  document.getElementById('clients-code-box').hidden = true;
});
document.getElementById('clients-recheck').addEventListener('click', refreshClients);
document.getElementById('clients-copy-sql').addEventListener('click', async () => {
  if (!clientsSql) clientsSql = (await window.pywebview.api.clients_setup_sql()).sql;
  copyTo('clients-message', clientsSql, 'Setup code copied. Now paste it into the Supabase SQL Editor and press Run.');
});
document.getElementById('clients-open-supabase').addEventListener('click', () => window.pywebview.api.devices_open_supabase());
document.getElementById('clients-code-copy').addEventListener('click', () => copyTo('clients-message', shownCode, 'Code copied.'));
document.getElementById('clients-add').addEventListener('click', async () => {
  const res = await window.pywebview.api.clients_add(
    document.getElementById('clients-name').value, document.getElementById('clients-email').value);
  if (!res.ok) { document.getElementById('clients-message').textContent = res.message; return; }
  document.getElementById('clients-name').value = ''; document.getElementById('clients-email').value = '';
  copyTo('clients-message', res.link, 'Client added and their link is copied. Send it to them.');
  await refreshClients();
});

document.getElementById('clients-site-save').addEventListener('click', async () => {
  const res = await window.pywebview.api.clients_set_site(document.getElementById('clients-site').value);
  document.getElementById('clients-message').textContent = res.ok ? 'Saved.' : res.message;
  if (res.ok) await refreshClients();
});


// ---------------------------------------------------------------------------
// Health & Backups, and alerts
// ---------------------------------------------------------------------------
const healthModal = document.getElementById('health-modal');
let healthTimer = null;
const recentAlerts = [];

function showToast(text) {
  const box = document.getElementById('toast-box');
  const t = document.createElement('div');
  t.style.cssText = 'padding:10px 12px;background:#1d2b2a;border:1px solid #2dd4bf;border-radius:8px;color:#e8fffb;font-size:13px;';
  t.textContent = text;
  box.appendChild(t);
  setTimeout(() => t.remove(), 9000);
}

function renderAlerts() {
  document.getElementById('alerts-list').innerHTML = recentAlerts.length
    ? recentAlerts.slice().reverse().map(a => '<div>' + esc(a.at) + ' - ' + esc(a.text) + '</div>').join('') : 'Nothing yet.';
}

let lastAlertId = 0;
async function pollAlerts() {
  try {
    const r = await window.pywebview.api.alerts_poll(lastAlertId);
    if (!r || !r.ok) return;
    r.alerts.forEach(a => { recentAlerts.push(a); showToast(a.text); });
    lastAlertId = r.last_id;
    if (r.alerts.length) renderAlerts();
  } catch (e) { /* the window may still be starting */ }
}
window.addEventListener('pywebviewready', () => { pollAlerts(); setInterval(pollAlerts, 6000); });

const HEALTH_STATE = { ok: 'OK', slow: 'Slow', mismatch: 'Location mismatch', failed: 'Not working', none: 'No proxy', unknown: 'Not tested' };
const LOGIN_STATE = { logged_in: 'Logged in', logged_out: 'Logged out', unknown: 'Unknown' };

function renderHealth(st) {
  const list = document.getElementById('health-list');
  document.getElementById('health-progress').textContent = st.running
    ? 'Checking... ' + st.done + ' of ' + st.total : (st.total ? 'Last check: ' + st.done + ' profiles.' : '');
  if (!st.results.length) { list.innerHTML = ''; return; }
  const rows = st.results.slice().sort((a, b) => a.file.localeCompare(b.file)).map(r => {
    const p = r.proxy || {}; const bad = ['failed', 'mismatch'].includes(p.state);
    const lg = r.login || {};
    return '<tr' + (bad ? ' style="color:#ff9b9b"' : '') + '><td>' + esc(r.id) + '</td><td>' + esc(HEALTH_STATE[p.state] || p.state) +
      '</td><td>' + esc(p.message || '') + '</td><td>' + esc(p.ip || '') + '</td><td>TikTok: ' + esc(LOGIN_STATE[lg.tiktok] || '-') +
      '<br>Instagram: ' + esc(LOGIN_STATE[lg.instagram] || '-') + '</td><td><button class="btn btn-ghost" style="padding:2px 8px" data-backup="' +
      esc(r.file) + '">Back up</button></td></tr>';
  }).join('');
  list.innerHTML = '<table style="width:100%;font-size:12px;border-collapse:collapse;"><tr style="text-align:left;opacity:.7"><th>Profile</th><th>Proxy</th><th>Details</th><th>IP</th><th>Logins</th><th></th></tr>' + rows + '</table>';
  list.querySelectorAll('[data-backup]').forEach(b => b.addEventListener('click', async () => {
    const r = await window.pywebview.api.backup_profile(b.dataset.backup);
    document.getElementById('health-message').textContent = r.ok ? 'Backed up to ' + r.path : r.message;
  }));
}

async function refreshHealth() {
  try {
    const st = await window.pywebview.api.health_status();
    renderHealth(st);
    if (!st.running && healthTimer) { clearInterval(healthTimer); healthTimer = null; }
  } catch (e) { document.getElementById('health-message').textContent = String(e); }
}

async function startHealth(scope) {
  document.getElementById('health-message').textContent = '';
  await window.pywebview.api.health_run(scope);
  if (healthTimer) clearInterval(healthTimer);
  healthTimer = setInterval(refreshHealth, 1500);
  refreshHealth();
}

document.getElementById('nav-health').addEventListener('click', async (e) => {
  e.preventDefault();
  healthModal.hidden = false; renderAlerts(); refreshHealth();
});
document.getElementById('health-close').addEventListener('click', () => {
  healthModal.hidden = true;
  if (healthTimer) clearInterval(healthTimer); healthTimer = null;
});
document.getElementById('health-run-clients').addEventListener('click', () => startHealth('clients'));
document.getElementById('health-run-all').addEventListener('click', () => startHealth('all'));
document.getElementById('backup-folder').addEventListener('click', () => window.pywebview.api.backup_open_folder());
document.getElementById('backup-all').addEventListener('click', async () => {
  const msg = document.getElementById('health-message'); msg.textContent = 'Backing up...';
  const r = await window.pywebview.api.backup_all();
  msg.textContent = r.ok ? ('Backed up ' + r.done + ' profile(s) to ' + r.folder +
    (r.skipped_open ? '. Skipped ' + r.skipped_open + ' that are open. Close them and run it again.' : '') +
    (r.failed ? '. ' + r.failed + ' failed.' : '')) : r.message;
});
document.getElementById('backup-restore').addEventListener('click', async () => {
  const msg = document.getElementById('health-message');
  let r = await window.pywebview.api.backup_restore(false);
  if (r.need_confirm) {
    if (!confirm(r.profile + ' already exists on this computer. Replace it with the backup?')) { msg.textContent = 'Restore cancelled.'; return; }
    r = await window.pywebview.api.backup_restore(true, r.path);
  }
  msg.textContent = r.ok ? 'Restored ' + r.profile + '. Reopen the profile list to see it.' : (r.message || '');
});


// Two-step login (Trickster sign-in only; see the Health & Backups window)
async function mfaRefresh() {
  const st = document.getElementById('mfa-state');
  const r = await window.pywebview.api.mfa_status();
  const on = r && r.ok && r.enabled;
  st.textContent = !r || !r.ok ? 'Could not check: ' + (r && r.message || '') : on ? 'On. Signing in to Trickster asks for a code.' : 'Off. Anyone with your password can sign in.';
  document.getElementById('mfa-start').hidden = !(r && r.ok) || on;
  document.getElementById('mfa-off').hidden = !on;
  document.getElementById('mfa-confirm').hidden = true;
  document.getElementById('mfa-code').hidden = true;
  document.getElementById('mfa-secret').textContent = '';
}
let mfaMode = '';
document.getElementById('nav-health').addEventListener('click', () => { mfaRefresh(); });
document.getElementById('mfa-start').addEventListener('click', async () => {
  const r = await window.pywebview.api.mfa_start();
  if (!r.ok) { document.getElementById('mfa-secret').textContent = r.message; return; }
  mfaMode = 'on';
  document.getElementById('mfa-secret').textContent = 'In an authenticator app (Google Authenticator, Microsoft Authenticator, Authy) add a key manually and type this secret: ' + r.secret + ' . Then enter the 6-digit code it shows.';
  document.getElementById('mfa-code').hidden = false; document.getElementById('mfa-confirm').hidden = false;
  document.getElementById('mfa-start').hidden = true;
});
document.getElementById('mfa-off').addEventListener('click', () => {
  mfaMode = 'off';
  document.getElementById('mfa-secret').textContent = 'Enter a current 6-digit code to turn it off.';
  document.getElementById('mfa-code').hidden = false; document.getElementById('mfa-confirm').hidden = false;
});
document.getElementById('mfa-confirm').addEventListener('click', async () => {
  const code = document.getElementById('mfa-code').value;
  const r = mfaMode === 'on' ? await window.pywebview.api.mfa_finish(code) : await window.pywebview.api.mfa_turn_off(code);
  document.getElementById('mfa-code').value = '';
  if (r.ok) mfaRefresh(); else document.getElementById('mfa-secret').textContent = r.message;
});


// --- Android Emulator ---
const androidModal = document.getElementById('android-modal');
let androidTimer = null;

async function refreshAndroid() {
  const st = await window.pywebview.api.android_status();
  const job = await window.pywebview.api.android_job();
  const msg = job.running || job.message ? job.message : (st.message || '');
  document.getElementById('android-message').textContent = msg;
  document.getElementById('android-new').disabled = Boolean(job.running) || !st.installed;
  document.getElementById('android-new').textContent = st.template ? `+ New phone (copy of ${st.template})` : '+ New phone';
  const accel = document.getElementById('android-accel');
  accel.hidden = !st.accel_warning;
  accel.textContent = st.accel_warning || '';
  if (job.running && androidTimer) { clearInterval(androidTimer); androidTimer = setInterval(refreshAndroid, 1500); }
  document.getElementById('android-get-studio').hidden = Boolean(st.installed);
  document.getElementById('android-phones').innerHTML = (st.phones || []).map(ph => `
    <div class="android-row">
      <span class="android-name">📱 ${escapeHtml(ph.name)}${ph.template ? ' <span class="android-template">Template</span>' : ''}</span>
      <span class="android-state ${ph.running ? 'on' : ''}">${ph.running ? 'On' : 'Off'}</span>
      ${ph.running
        ? `<button class="btn btn-ghost btn-small" data-android-stop="${escapeHtml(ph.name)}">Turn off</button>`
        : `<button class="btn btn-primary btn-small" data-android-start="${escapeHtml(ph.name)}">Start</button>
           <button class="btn btn-ghost btn-small" data-android-copy="${escapeHtml(ph.name)}" title="Make a new phone with the same apps">Copy</button>
           <button class="btn btn-ghost btn-small" data-android-template="${ph.template ? '' : escapeHtml(ph.name)}" title="${ph.template ? 'Stop copying this phone for new phones' : 'New phones will be copies of this one, with its apps'}">${ph.template ? 'Not template' : 'Make template'}</button>
           <button class="btn btn-ghost btn-small" data-android-delete="${escapeHtml(ph.name)}" title="Delete this phone">🗑</button>`}
    </div>`).join('');
}

document.getElementById('nav-android').addEventListener('click', async (e) => {
  e.preventDefault();
  androidModal.hidden = false;
  document.getElementById('android-message').textContent = 'Loading...';
  await refreshAndroid();
  if (androidTimer) clearInterval(androidTimer);
  androidTimer = setInterval(refreshAndroid, 5000);
});
document.getElementById('android-close').addEventListener('click', () => {
  androidModal.hidden = true;
  if (androidTimer) clearInterval(androidTimer);
  androidTimer = null;
});
document.getElementById('android-refresh').addEventListener('click', refreshAndroid);
document.getElementById('android-get-studio').addEventListener('click', () => window.pywebview.api.android_get_studio());
document.getElementById('android-phones').addEventListener('click', async (e) => {
  const startName = e.target.getAttribute('data-android-start');
  const stopName = e.target.getAttribute('data-android-stop');
  const deleteName = e.target.getAttribute('data-android-delete');
  if (e.target.hasAttribute('data-android-template')) {
    const res = await window.pywebview.api.android_set_template(e.target.getAttribute('data-android-template'));
    document.getElementById('android-message').textContent = res.message;
    refreshAndroid();
    return;
  }
  const copyName = e.target.getAttribute('data-android-copy');
  if (copyName) {
    const res = await window.pywebview.api.android_copy(copyName, '');
    document.getElementById('android-message').textContent = res.message;
    if (androidTimer) clearInterval(androidTimer);
    androidTimer = setInterval(refreshAndroid, 1500);
    return;
  }
  if (deleteName) {
    if (!confirm(`Delete ${deleteName}? Its apps, sign-ins and files are removed for good.`)) return;
    const res = await window.pywebview.api.android_delete(deleteName);
    document.getElementById('android-message').textContent = res.message;
    refreshAndroid();
    return;
  }
  if (!startName && !stopName) return;
  e.target.disabled = true;
  const res = startName
    ? await window.pywebview.api.android_start(startName, false)
    : await window.pywebview.api.android_stop(stopName);
  document.getElementById('android-message').textContent = res.message;
  setTimeout(refreshAndroid, 3000);
});

document.getElementById('android-new').addEventListener('click', async () => {
  const input = document.getElementById('android-new-name');
  const res = await window.pywebview.api.android_create(input.value);
  document.getElementById('android-message').textContent = res.message;
  if (res.ok) input.value = '';
  if (androidTimer) clearInterval(androidTimer);
  androidTimer = setInterval(refreshAndroid, 1500);
  refreshAndroid();
});


// --- TrickLine: each profile's phone number and the codes it receives ---
const phoneModal = document.getElementById('phone-modal');
const phoneSelect = document.getElementById('phone-select');
const phoneNote = document.getElementById('phone-note');
const phoneTexts = document.getElementById('phone-texts');
let phoneFile = null, phoneNumber = '', phoneTimer = null, phoneNumbers = [];

function codeCell(code) {
  return code ? `<button class="code-chip" data-copy-code="${escapeHtml(code)}" title="Copy">${escapeHtml(code)}</button>` : '<span class="code-empty">—</span>';
}

async function copyCode(code, noteEl) {
  try { await navigator.clipboard.writeText(code); noteEl.textContent = `Copied ${code}. Paste it into the site.`; }
  catch { noteEl.textContent = `Code: ${code} (couldn't copy it, type it in)`; }
  setStatus(`Copied code ${code}.`, 'ok');
}

function showPhoneCurrent() {
  const p = allProfiles.find(x => x.file === phoneFile);
  document.getElementById('phone-current').textContent = phoneNumber ? (p && p.phone_pretty) || phoneNumber : 'No number linked yet';
  document.getElementById('phone-unlink').disabled = !phoneNumber;
  document.getElementById('phone-copy-number').disabled = !phoneNumber;
  if (!phoneNumber) phoneNote.textContent = 'Pick one of your TrickLine numbers and click Link. Use it when a site asks for a phone number, and its codes show up here.';
}

async function loadPhoneNumbers() {
  const res = await window.pywebview.api.trickline_numbers();
  if (!res.ok) { phoneNote.textContent = res.message; return; }
  phoneNumbers = res.numbers;
  const me = allProfiles.find(x => x.file === phoneFile);
  phoneSelect.innerHTML = phoneNumbers.map(n => {
    const others = n.used_by.filter(id => !me || id !== me.id);
    const extra = others.length ? `used by ${others.join(', ')}` : (n.label || 'free');
    return `<option value="${escapeHtml(n.e164)}">${escapeHtml(n.pretty)}  ·  ${escapeHtml(extra)}</option>`;
  }).join('');
  if (phoneNumbers.some(n => n.e164 === phoneNumber)) phoneSelect.value = phoneNumber;
  else {
    const free = phoneNumbers.find(n => !n.used_by.length);
    if (free) phoneSelect.value = free.e164;
  }
  if (!phoneNumbers.length) phoneNote.textContent = 'Your TrickLine has no numbers yet. Buy one in TrickLine: Numbers, then come back.';
}

async function refreshPhoneTexts() {
  if (phoneModal.hidden) return;
  if (!phoneNumber) { phoneTexts.innerHTML = ''; return; }
  const asked = phoneNumber;
  const res = await window.pywebview.api.trickline_messages(asked, 30);
  if (phoneModal.hidden || asked !== phoneNumber) return;
  if (!res.ok) { phoneNote.textContent = res.message; return; }
  phoneTexts.innerHTML = res.messages.map(m => `<tr><td>${escapeHtml(m.when)}</td><td>${escapeHtml(m.pretty_sender)}</td>
    <td>${codeCell(m.code)}</td><td class="code-text">${escapeHtml(m.body)}</td></tr>`).join('')
    || '<tr><td colspan="4" class="code-empty">No texts yet.</td></tr>';
  const newest = res.messages.find(m => m.code);
  if (!phoneNote.textContent.startsWith('Copied')) {
    phoneNote.textContent = newest ? `Newest code: ${newest.code} (${newest.when}). Updates every few seconds.`
      : 'No codes yet. Ask the site to send one; it shows up here within a few seconds.';
  }
}

async function openPhoneModal(file) {
  const p = allProfiles.find(x => x.file === file);
  if (!p) return;
  const st = await window.pywebview.api.trickline_status();
  if (!st.connected) { openTextsModal('Connect TrickLine first, then link a number to this profile.'); return; }
  phoneFile = file; phoneNumber = p.phone_number || '';
  document.getElementById('phone-modal-title').textContent = p.id;
  document.getElementById('phone-modal-sub').textContent = `Profile NO. ${p.number}${p.client ? ' · ' + p.client : ''}`;
  phoneNote.textContent = ''; phoneTexts.innerHTML = ''; phoneSelect.innerHTML = '<option>Loading…</option>';
  phoneModal.hidden = false;
  showPhoneCurrent();
  await loadPhoneNumbers();
  refreshPhoneTexts();
  clearInterval(phoneTimer);
  phoneTimer = setInterval(refreshPhoneTexts, 5000);
}

function closePhoneModal() {
  phoneModal.hidden = true; phoneFile = null; clearInterval(phoneTimer);
}

async function linkPhone(number) {
  const res = await window.pywebview.api.trickline_link(phoneFile, number);
  setStatus(res.message, res.ok ? 'ok' : 'bad');
  if (!res.ok) { phoneNote.textContent = res.message; return; }
  phoneNumber = number;
  const file = phoneFile;
  await loadProfiles();
  if (phoneFile !== file) return;
  phoneNote.textContent = '';
  showPhoneCurrent(); await loadPhoneNumbers(); refreshPhoneTexts();
}

document.getElementById('phone-link').addEventListener('click', async () => {
  const number = phoneSelect.value;
  if (!number || !number.startsWith('+')) return;
  const n = phoneNumbers.find(x => x.e164 === number);
  const me = allProfiles.find(x => x.file === phoneFile);
  const others = n ? n.used_by.filter(id => !me || id !== me.id) : [];
  if (others.length && !confirm(`${n.pretty} is already linked to ${others.join(', ')}. Link it to this profile too? Both will see the same texts.`)) return;
  await linkPhone(number);
});
document.getElementById('phone-unlink').addEventListener('click', async () => {
  if (!phoneNumber || !confirm('Unlink this number from the profile? The number stays in TrickLine.')) return;
  await linkPhone('');
});
document.getElementById('phone-copy-number').addEventListener('click', async () => {
  const p = allProfiles.find(x => x.file === phoneFile);
  const local = ((p && p.phone_pretty) || phoneNumber).replace(/ /g, '');
  await copyCode(local.startsWith('0') ? local : phoneNumber, phoneNote);
});
document.getElementById('phone-close').addEventListener('click', closePhoneModal);
phoneModal.addEventListener('click', (e) => {
  if (e.target === phoneModal) closePhoneModal();
  const chip = e.target.closest('[data-copy-code]');
  if (chip) copyCode(chip.getAttribute('data-copy-code'), phoneNote);
});

// --- Texts & Codes (every number) and connecting TrickLine ---
const textsModal = document.getElementById('texts-modal');
const tlMessage = document.getElementById('tl-message');
let textsTimer = null;

async function refreshInbox() {
  if (textsModal.hidden || document.getElementById('tl-inbox').hidden) return;
  const res = await window.pywebview.api.trickline_messages(null, 60);
  if (textsModal.hidden) return;
  if (!res.ok) { tlMessage.textContent = res.message; return; }
  if (tlMessage.textContent.startsWith('Couldn')) tlMessage.textContent = '';
  document.getElementById('tl-texts').innerHTML = res.messages.map(m => `<tr><td>${escapeHtml(m.when)}</td>
    <td>${escapeHtml(m.profiles.join(', ') || 'Not linked')}</td><td>${escapeHtml(m.pretty_number)}</td>
    <td>${codeCell(m.code)}</td><td class="code-text">${escapeHtml(m.body)}</td></tr>`).join('')
    || '<tr><td colspan="5" class="code-empty">No texts yet. They show up here a few seconds after they arrive.</td></tr>';
}

async function openTextsModal(message) {
  const st = await window.pywebview.api.trickline_status();
  document.getElementById('tl-connect').hidden = st.connected;
  document.getElementById('tl-inbox').hidden = !st.connected;
  document.getElementById('tl-disconnect').hidden = !st.connected;
  document.getElementById('tl-url').value = st.url;
  document.getElementById('tl-key').value = '';
  document.getElementById('tl-texts').innerHTML = '';
  tlMessage.textContent = message || '';
  textsModal.hidden = false;
  clearInterval(textsTimer);
  if (st.connected) { refreshInbox(); textsTimer = setInterval(refreshInbox, 5000); }
  else document.getElementById('tl-key').focus();
}

function closeTextsModal() { textsModal.hidden = true; clearInterval(textsTimer); }

document.getElementById('nav-texts').addEventListener('click', (e) => { e.preventDefault(); openTextsModal(); });
document.getElementById('tl-close').addEventListener('click', closeTextsModal);
textsModal.addEventListener('click', (e) => {
  if (e.target === textsModal) closeTextsModal();
  const chip = e.target.closest('[data-copy-code]');
  if (chip) copyCode(chip.getAttribute('data-copy-code'), tlMessage);
});
document.getElementById('tl-connect-btn').addEventListener('click', async (e) => {
  e.target.disabled = true; tlMessage.textContent = 'Checking…';
  const res = await window.pywebview.api.trickline_connect(document.getElementById('tl-url').value, document.getElementById('tl-key').value);
  e.target.disabled = false;
  if (!res.ok) { tlMessage.textContent = res.message; return; }
  setStatus(res.message, 'ok');
  await openTextsModal(res.message + ' Click "+ Add phone" under a profile to give it a number.');
});
document.getElementById('tl-disconnect').addEventListener('click', async () => {
  if (!confirm('Disconnect TrickLine? Your profiles keep their numbers, but codes stop showing until you connect again.')) return;
  const res = await window.pywebview.api.trickline_disconnect();
  setStatus(res.message, 'ok');
  await openTextsModal(res.message);
});

// ---- Managed accounts (shared with Trickster 3) ----
const managedModal = document.getElementById('managed-modal');
const managedList = document.getElementById('managed-list');
const managedEditModal = document.getElementById('managed-edit-modal');
const TWOFA_LABEL = { authenticator: 'Authenticator app (you hold it)', client_phone: "Client's phone", sms: 'SMS', none: 'No 2FA', unknown: 'Not set yet' };
const MSTATUS_LABEL = { active: 'Active', needs_signin: 'Needs sign-in', paused: 'Paused' };
let maEditingId = null;

async function loadManaged() {
  const result = await window.pywebview.api.cloud_managed_list();
  if (!result.ok) { managedList.innerHTML = `<p class="modal-sub">${escapeHtml(result.message || 'Could not load.')}</p>`; return; }
  if (!result.accounts.length) { managedList.innerHTML = `<p class="modal-sub">No accounts yet. Add one as you take on clients.</p>`; return; }
  managedList.innerHTML = result.accounts.map(a => {
    const bits = [TWOFA_LABEL[a.twofa] || a.twofa,
      a.profile_ref ? 'profile ' + escapeHtml(a.profile_ref) : '',
      a.recovery_email_client ? 'client email recovery ✓' : 'no client recovery ⚠',
      MSTATUS_LABEL[a.status] || a.status, escapeHtml(a.notes || '')].filter(Boolean).join(' · ');
    return `<div class="team-member-row${a.status === 'needs_signin' ? ' signin-warn' : ''}">
      <div style="flex:1"><strong>${escapeHtml(a.client)} — ${escapeHtml(a.platform || '?')}</strong><div class="modal-sub">${bits}</div></div>
      <button class="btn btn-ghost btn-small" data-ma-edit='${escapeHtml(JSON.stringify(a))}'>Edit</button>
      <button class="btn btn-ghost btn-small" data-ma-del="${a.id}" data-ma-name="${escapeHtml(a.client)}">Remove</button>
    </div>`;
  }).join('');
}

function openManagedEdit(a) {
  maEditingId = a.id || null;
  document.getElementById('managed-edit-title').textContent = a.id ? 'Edit account' : 'Add managed account';
  document.getElementById('ma-client').value = a.client || '';
  document.getElementById('ma-platform').value = a.platform || 'YouTube';
  document.getElementById('ma-profile').value = a.profile_ref || '';
  document.getElementById('ma-twofa').value = a.twofa || 'unknown';
  document.getElementById('ma-recovery').checked = !!a.recovery_email_client;
  document.getElementById('ma-status').value = a.status || 'active';
  document.getElementById('ma-taken').value = (a.taken_on || '').slice(0, 10);
  document.getElementById('ma-notes').value = a.notes || '';
  document.getElementById('ma-error').hidden = true;
  managedEditModal.hidden = false;
}

document.getElementById('nav-managed').addEventListener('click', async (e) => {
  e.preventDefault();
  managedModal.hidden = false;
  await loadManaged();
});
document.getElementById('managed-close').addEventListener('click', () => { managedModal.hidden = true; });
managedModal.addEventListener('click', (e) => { if (e.target === managedModal) managedModal.hidden = true; });
document.getElementById('managed-add').addEventListener('click', () => openManagedEdit({}));
managedList.addEventListener('click', async (e) => {
  const edit = e.target.closest('[data-ma-edit]');
  if (edit) { openManagedEdit(JSON.parse(edit.getAttribute('data-ma-edit'))); return; }
  const del = e.target.closest('[data-ma-del]');
  if (del) {
    if (!confirm(`Stop tracking ${del.getAttribute('data-ma-name')}'s account? This only removes the note here; the account itself is untouched.`)) return;
    const r = await window.pywebview.api.cloud_managed_delete(del.getAttribute('data-ma-del'));
    if (r.ok) await loadManaged(); else alert(r.message);
  }
});
document.getElementById('ma-cancel').addEventListener('click', () => { managedEditModal.hidden = true; });
document.getElementById('ma-save').addEventListener('click', async () => {
  const fields = {
    client: document.getElementById('ma-client').value,
    platform: document.getElementById('ma-platform').value,
    profile_ref: document.getElementById('ma-profile').value,
    twofa: document.getElementById('ma-twofa').value,
    recovery_email_client: document.getElementById('ma-recovery').checked,
    status: document.getElementById('ma-status').value,
    taken_on: document.getElementById('ma-taken').value,
    notes: document.getElementById('ma-notes').value,
  };
  const r = maEditingId
    ? await window.pywebview.api.cloud_managed_update(maEditingId, fields)
    : await window.pywebview.api.cloud_managed_add(fields);
  if (r.ok) { managedEditModal.hidden = true; await loadManaged(); }
  else { const err = document.getElementById('ma-error'); err.textContent = r.message; err.hidden = false; }
});

// ---- Profile Task Manager ----
const TASK_TYPES = { open_url: 'Open website', availability_check: 'Availability check', site_test: 'Test my own site', reminder: 'Reminder only' };
const TASK_PRIOS = { high: 'High', normal: 'Normal', low: 'Low' };
const TASK_STATES = { pending: 'Pending', ready: 'Ready', running: 'Running', completed: 'Completed', failed: 'Failed', cancelled: 'Cancelled' };
const SCHED_MODES = { none: 'No schedule', once: 'Once (on a date)', daily: 'Every day', weekly: 'Every week', monthly: 'Every month' };
const WEEKDAYS = ['Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday', 'Sunday'];
let taskFilter = 'all';
let taskEditingId = null;

function tasksResolveProfiles(textValue) {
  const ids = new Set();
  String(textValue || '').split(',').map(x => x.trim()).filter(Boolean).forEach(tok => {
    const range = tok.match(/^(\d+)\s*-\s*(\d+)$/);
    if (range) { const a = +range[1], b = +range[2]; allProfiles.forEach(p => { if (p.number >= Math.min(a, b) && p.number <= Math.max(a, b)) ids.add(p.id); }); return; }
    if (/^\d+$/.test(tok)) { const p = allProfiles.find(p => p.number === +tok); if (p) ids.add(p.id); return; }
    const byName = allProfiles.find(p => (p.id || '').toLowerCase() === tok.toLowerCase());
    if (byName) ids.add(byName.id);
  });
  return [...ids];
}
function tasksProfilesToText(ids) {
  return (ids || []).map(id => { const p = allProfiles.find(p => p.id === id); return p ? p.number : null; }).filter(x => x != null).sort((a, b) => a - b).join(', ');
}

const tasksModal = document.getElementById('tasks-modal');
const tasksList = document.getElementById('tasks-list');
const tasksFilters = document.getElementById('tasks-filters');
const taskEditModal = document.getElementById('task-edit-modal');
const taskJsonModal = document.getElementById('task-json-modal');

function drawTaskSchedule(sch) {
  sch = sch || {};
  const mode = document.getElementById('tk-mode').value;
  const wrap = document.getElementById('tk-sched');
  const time = `<label class="field-label">Time of day<input type="time" id="tk-time" value="${escapeHtml(sch.time || '09:00')}" /></label>`;
  const date = `<label class="field-label">Date<input type="date" id="tk-date" value="${escapeHtml(sch.date || '')}" /></label>`;
  const day = `<label class="field-label">Day of month (1-31)<input type="number" id="tk-day" min="1" max="31" value="${sch.day || 1}" /></label>`;
  const wd = `<label class="field-label">Day of week<select id="tk-weekday">${WEEKDAYS.map((t, i) => `<option value="${i}" ${i === (sch.weekday || 0) ? 'selected' : ''}>${t}</option>`).join('')}</select></label>`;
  let html = '';
  if (mode === 'once') html = date + time;
  if (mode === 'daily') html = time;
  if (mode === 'weekly') html = wd + time;
  if (mode === 'monthly') html = day + time;
  wrap.innerHTML = html;
}

function openTaskEdit(task) {
  task = task || {};
  const sch = task.schedule || {};
  taskEditingId = task.id || null;
  document.getElementById('task-edit-title').textContent = task.id ? 'Edit task' : 'New task';
  document.getElementById('tk-name').value = task.name || '';
  document.getElementById('tk-desc').value = task.description || '';
  document.getElementById('tk-url').value = task.url || '';
  document.getElementById('tk-type').value = task.type || 'open_url';
  document.getElementById('tk-prio').value = task.priority || 'normal';
  document.getElementById('tk-assign').value = task.profiles ? tasksProfilesToText(task.profiles)
    : allProfiles.filter(p => selectedFiles.has(p.file)).map(p => p.number).sort((a, b) => a - b).join(', ');
  document.getElementById('tk-group').value = task.group || '';
  document.getElementById('tk-mode').value = sch.mode || 'none';
  document.getElementById('tk-notes').value = task.notes || '';
  document.getElementById('tk-error').hidden = true;
  drawTaskSchedule(sch);
  taskEditModal.hidden = false;
}

async function loadTasks() {
  const result = await window.pywebview.api.cloud_tasks();
  if (!result.ok) { tasksList.innerHTML = `<p class="modal-sub">${escapeHtml(result.message || 'Could not load.')}</p>`; return; }
  const counts = { all: result.tasks.length };
  Object.keys(TASK_STATES).forEach(k => counts[k] = result.tasks.filter(t => t.status === k).length);
  const dueCount = result.tasks.filter(t => t.due_now).length;
  const chip = (key, label) => `<button class="btn btn-small ${taskFilter === key ? 'btn-primary' : 'btn-ghost'}" data-task-filter="${key}">${label}</button>`;
  tasksFilters.innerHTML = chip('all', `All (${counts.all})`) + (dueCount ? chip('due', `Due now (${dueCount})`) : '')
    + Object.entries(TASK_STATES).map(([k, t]) => counts[k] ? chip(k, `${t} (${counts[k]})`) : '').join('');
  const rows = result.tasks.filter(t => taskFilter === 'all' || (taskFilter === 'due' ? t.due_now : t.status === taskFilter));
  if (!rows.length) { tasksList.innerHTML = `<p class="modal-sub">${result.tasks.length ? 'No tasks match this filter.' : 'No tasks yet. Create one to get started.'}</p>`; return; }
  tasksList.innerHTML = rows.map(t => {
    const meta = [TASK_TYPES[t.type] || t.type, TASK_PRIOS[t.priority] + ' priority',
      (t.schedule && t.schedule.mode !== 'none') ? (SCHED_MODES[t.schedule.mode] + (t.next_due ? ' · next ' + t.next_due : '')) : '',
      escapeHtml(t.last_result || '')].filter(Boolean).join(' · ');
    const when = t.last_activity ? new Date(t.last_activity).toLocaleString() : '';
    const prog = t.progress || { done: 0, total: (t.profile_names || []).length };
    const assigns = t.assignments || [];
    const running = t.status === 'running';
    const paused = t.status === 'paused';

    // assignment checklist
    let checklist = '';
    if (assigns.length) {
      checklist = `<div class="task-progress">${prog.done} of ${prog.total} assignments done</div>
        <div class="task-assigns">` + assigns.map(a => `
          <label class="task-assign${a.missing ? ' task-assign-missing' : ''}">
            <input type="checkbox" data-task-tick="${t.id}" data-task-pid="${escapeHtml(a.id)}" ${a.done ? 'checked' : ''} ${a.missing ? 'disabled' : ''}/>
            <span>${escapeHtml(a.label)}${a.missing ? ' (profile not found)' : ''}</span>
          </label>`).join('') + `</div>`;
    } else {
      checklist = `<div class="modal-sub">No profiles assigned. Edit the task to add some.</div>`;
    }

    // reminder tasks: manual workflow note
    let workflow = '';
    if (t.type === 'reminder') {
      workflow = `<div class="task-workflow"><b>Manual steps:</b> open ${t.url ? `<span class="task-url">${escapeHtml(t.url)}</span>` : 'your site'} yourself, sign in, do the task, then tick each profile above as you finish. Trickster won't sign in or verify for you.</div>`;
    } else if (t.url) {
      workflow = `<div class="task-workflow"><span class="task-url">${escapeHtml(t.url)}</span></div>`;
    }

    // buttons
    const opener = t.url && (t.type === 'open_url' || t.type === 'site_test');
    const btns = [];
    if (t.status === 'pending' || t.status === 'ready') btns.push(`<button class="btn btn-primary btn-small" data-task-start="${t.id}">${opener ? '▶ Start &amp; open' : '▶ Start'}</button>`);
    if (t.status === 'completed' || t.status === 'cancelled') btns.push(`<button class="btn btn-primary btn-small" data-task-start="${t.id}">${opener ? 'Start &amp; open again' : 'Start again'}</button>`);
    if (running && opener) btns.push(`<button class="btn btn-primary btn-small" data-task-open="${t.id}">▶ Open profiles now</button>`);
    if (running) btns.push(`<button class="btn btn-ghost btn-small" data-task-pause="${t.id}">Pause</button>`);
    if (paused) btns.push(`<button class="btn btn-primary btn-small" data-task-resume="${t.id}">${opener ? 'Resume &amp; open' : 'Resume'}</button>`);
    if (opener && !running) btns.push(`<button class="btn btn-ghost btn-small" data-task-open="${t.id}">Open profiles</button>`);
    if (t.url) btns.push(`<button class="btn btn-ghost btn-small" data-task-check="${t.id}">Check</button>`);
    btns.push(`<button class="btn btn-ghost btn-small" data-task-edit="${t.id}">Edit</button>`);
    btns.push(`<button class="btn btn-ghost btn-small" data-task-dup="${t.id}">Duplicate</button>`);
    if (t.status !== 'completed') btns.push(`<button class="btn btn-ghost btn-small" data-task-complete="${t.id}">Complete</button>`);
    if (t.status !== 'cancelled' && t.status !== 'completed') btns.push(`<button class="btn btn-ghost btn-small" data-task-cancel="${t.id}">Cancel</button>`);
    btns.push(`<button class="btn btn-ghost btn-small" data-task-del="${t.id}" data-task-name="${escapeHtml(t.name)}">Delete</button>`);

    return `<div class="task-card${t.due_now ? ' task-due' : ''}">
      <div class="task-card-head">
        <strong>${t.due_now ? '⏰ ' : ''}${escapeHtml(t.name)}</strong>
        <span class="task-pill task-${t.status}">${TASK_STATES[t.status] || t.status}</span>
      </div>
      <div class="modal-sub task-meta">${meta}</div>
      ${t.description ? `<div class="task-desc">${escapeHtml(t.description)}</div>` : ''}
      ${workflow}
      ${checklist}
      ${t.missing && t.missing.length ? `<div class="modal-sub" style="color:var(--warn,#e0a800)">${t.missing.length} assigned profile(s) not found in your profile list</div>` : ''}
      ${when ? `<div class="modal-sub">Last activity: ${escapeHtml(when)}</div>` : ''}
      <div class="task-card-actions">${btns.join('')}</div>
    </div>`;
  }).join('');
}

// In-app confirm/notice — native confirm()/alert() are unreliable inside the
// app window (they can silently return "cancelled"), which stopped Open URL.
function appConfirm(text, okLabel, opts) {
  opts = opts || {};
  return new Promise(resolve => {
    const m = document.getElementById('confirm-modal');
    document.getElementById('confirm-text').textContent = text;
    const yes = document.getElementById('confirm-yes'), no = document.getElementById('confirm-no');
    yes.textContent = okLabel || 'OK';
    no.style.display = opts.noCancel ? 'none' : '';
    m.hidden = false;
    const done = v => { m.hidden = true; yes.onclick = null; no.onclick = null; resolve(v); };
    yes.onclick = () => done(true);
    no.onclick = () => done(false);
  });
}
function appNotice(text) { return appConfirm(text, 'OK', { noCancel: true }); }

async function taskById(id) {
  const r = await window.pywebview.api.cloud_tasks();
  return (r.tasks || []).find(x => x.id === id);
}
function isOpener(t) { return !!(t && t.url && (t.type === 'open_url' || t.type === 'site_test')); }
// Confirm, then open the task's profiles at its URL, then report the result in-app.
async function openTaskProfiles(id) {
  const t = await taskById(id);
  const n = t ? t.profile_names.length : 0;
  if (!(await appConfirm(`Open ${n} profile(s) at:\n${t ? t.url : ''}\n\nThis opens the profiles now — nothing is automated.`, 'Open now'))) { await loadTasks(); return; }
  const res = await window.pywebview.api.cloud_task_open(id);
  await loadTasks();
  if (res && res.message) await appNotice(res.message);
}

document.getElementById('nav-tasks').addEventListener('click', async (e) => { e.preventDefault(); tasksModal.hidden = false; await loadTasks(); });
document.getElementById('tasks-close').addEventListener('click', () => { tasksModal.hidden = true; });
tasksModal.addEventListener('click', (e) => { if (e.target === tasksModal) tasksModal.hidden = true; });
document.getElementById('task-add').addEventListener('click', () => openTaskEdit(null));
document.getElementById('tk-mode').addEventListener('change', () => drawTaskSchedule({
  time: (document.getElementById('tk-time') || {}).value, date: (document.getElementById('tk-date') || {}).value,
  weekday: +(document.getElementById('tk-weekday') || {}).value || 0, day: +(document.getElementById('tk-day') || {}).value || 1 }));
document.getElementById('tk-cancel').addEventListener('click', () => { taskEditModal.hidden = true; });

tasksFilters.addEventListener('click', (e) => { const b = e.target.closest('[data-task-filter]'); if (b) { taskFilter = b.getAttribute('data-task-filter'); loadTasks(); } });

// per-assignment checklist ticks
tasksList.addEventListener('change', async (e) => {
  const tick = e.target.closest('[data-task-tick]');
  if (!tick) return;
  await window.pywebview.api.cloud_task_assignment(tick.getAttribute('data-task-tick'), tick.getAttribute('data-task-pid'), tick.checked);
  await loadTasks();
});

tasksList.addEventListener('click', async (e) => {
  const get = a => e.target.closest(`[data-task-${a}]`);
  const edit = get('edit'); if (edit) { const r = await window.pywebview.api.cloud_tasks(); openTaskEdit((r.tasks || []).find(t => t.id === edit.getAttribute('data-task-edit'))); return; }
  const open = get('open');
  if (open) { await openTaskProfiles(open.getAttribute('data-task-open')); return; }
  const check = get('check'); if (check) { const res = await window.pywebview.api.cloud_task_check(check.getAttribute('data-task-check')); if (res && res.message) await appNotice(res.message); await loadTasks(); return; }
  const dup = get('dup'); if (dup) { await window.pywebview.api.cloud_task_duplicate(dup.getAttribute('data-task-dup')); await loadTasks(); return; }
  const start = get('start');
  if (start) {
    const id = start.getAttribute('data-task-start');
    await window.pywebview.api.cloud_task_start(id);   // mark running
    const t = await taskById(id);
    if (isOpener(t)) await openTaskProfiles(id); else await loadTasks();
    return;
  }
  const pause = get('pause'); if (pause) { await window.pywebview.api.cloud_task_pause(pause.getAttribute('data-task-pause')); await loadTasks(); return; }
  const resume = get('resume');
  if (resume) {
    const id = resume.getAttribute('data-task-resume');
    await window.pywebview.api.cloud_task_resume(id);
    const t = await taskById(id);
    if (isOpener(t)) await openTaskProfiles(id); else await loadTasks();
    return;
  }
  const comp = get('complete'); if (comp) { await window.pywebview.api.cloud_task_status(comp.getAttribute('data-task-complete'), 'completed'); await loadTasks(); return; }
  const canc = get('cancel'); if (canc) { await window.pywebview.api.cloud_task_status(canc.getAttribute('data-task-cancel'), 'cancelled'); await loadTasks(); return; }
  const del = get('del');
  if (del) {
    if (!confirm(`Delete "${del.getAttribute('data-task-name')}"? This can't be undone.`)) return;
    await window.pywebview.api.cloud_task_delete(del.getAttribute('data-task-del')); await loadTasks(); return;
  }
});

document.getElementById('tk-save').addEventListener('click', async () => {
  const fields = {
    id: taskEditingId || '', name: document.getElementById('tk-name').value, description: document.getElementById('tk-desc').value,
    url: document.getElementById('tk-url').value, type: document.getElementById('tk-type').value, priority: document.getElementById('tk-prio').value,
    group: document.getElementById('tk-group').value, notes: document.getElementById('tk-notes').value,
    profiles: tasksResolveProfiles(document.getElementById('tk-assign').value),
    schedule: { mode: document.getElementById('tk-mode').value,
      time: (document.getElementById('tk-time') || {}).value || '09:00', date: (document.getElementById('tk-date') || {}).value || '',
      weekday: +((document.getElementById('tk-weekday') || {}).value) || 0, day: +((document.getElementById('tk-day') || {}).value) || 1 },
  };
  if (!fields.name.trim()) { const err = document.getElementById('tk-error'); err.textContent = 'Give the task a name.'; err.hidden = false; return; }
  const r = await window.pywebview.api.cloud_task_save(fields);
  if (r.ok) { taskEditModal.hidden = true; await loadTasks(); }
  else { const err = document.getElementById('tk-error'); err.textContent = r.message; err.hidden = false; }
});

// import / export
document.getElementById('task-export-btn').addEventListener('click', async () => {
  const r = await window.pywebview.api.cloud_task_export(); if (!r.ok) { alert(r.message); return; }
  document.getElementById('task-json-title').textContent = 'Export tasks (JSON)';
  document.getElementById('task-json-sub').textContent = 'Copy this and save it as a .json file to back up or move your tasks.';
  document.getElementById('task-json-area').value = r.json;
  document.getElementById('task-json-area').readOnly = true;
  document.getElementById('task-json-replace-wrap').hidden = true;
  taskJsonModal.dataset.mode = 'export';
  taskJsonModal.hidden = false;
});
document.getElementById('task-import-btn').addEventListener('click', () => {
  document.getElementById('task-json-title').textContent = 'Import tasks (JSON)';
  document.getElementById('task-json-sub').textContent = 'Paste a tasks JSON file. Duplicate IDs are renumbered automatically so nothing is overwritten.';
  document.getElementById('task-json-area').value = '';
  document.getElementById('task-json-area').readOnly = false;
  document.getElementById('task-json-replace-wrap').hidden = false;
  document.getElementById('task-json-replace').checked = false;
  taskJsonModal.dataset.mode = 'import';
  taskJsonModal.hidden = false;
});
document.getElementById('task-json-cancel').addEventListener('click', () => { taskJsonModal.hidden = true; });
document.getElementById('task-json-ok').addEventListener('click', async () => {
  if (taskJsonModal.dataset.mode === 'export') {
    const area = document.getElementById('task-json-area'); area.select();
    if (navigator.clipboard) navigator.clipboard.writeText(area.value);
    taskJsonModal.hidden = true; return;
  }
  const res = await window.pywebview.api.cloud_task_import(document.getElementById('task-json-area').value, document.getElementById('task-json-replace').checked);
  if (res.ok) { taskJsonModal.hidden = true; await loadTasks(); } else { alert(res.message); }
});

// ---- Auto Sign-In (first-party session keeper) ----
const asiModal = document.getElementById('autosignin-modal');
const asiList = document.getElementById('asi-list');
const asiSiteModal = document.getElementById('asi-site-modal');
const asiJsonModal = document.getElementById('asi-json-modal');
let asiEditingId = null;

function asiBadge(label) {
  const key = (label || '').replace(/\s/g, '');
  return `<span class="task-pill asi-${key}">${label}</span>`;
}

async function loadAutoSignin() {
  const sres = await window.pywebview.api.autosignin_sites();
  if (!sres.ok) { asiList.innerHTML = `<p class="modal-sub">${escapeHtml(sres.message || 'Could not load.')}</p>`; return; }
  const all = await window.pywebview.api.autosignin_sessions();
  const sessions = (all.sessions || []);
  if (!sres.sites.length) { asiList.innerHTML = '<p class="modal-sub">No sites yet. Click “Add a site” to register one of your own websites.</p>'; return; }
  asiList.innerHTML = sres.sites.map(site => {
    const mine = sessions.filter(s => s.site_id === site.id);
    const cfg = site.configured ? '<span class="asi-signedin">ready</span>' : '<span class="asi-needslogin">needs client ID + endpoints</span>';
    const sessRows = mine.length ? mine.map(s => `
      <div class="team-member-row">
        <div style="flex:1;min-width:0"><strong>${escapeHtml(s.subject || 'session')}</strong> ${asiBadge(s.label)}
          <div class="modal-sub"><code>${escapeHtml(s.id)}</code></div></div>
        <div style="display:flex;gap:4px">
          <button class="btn btn-ghost btn-small" data-asi-renew="${s.id}" data-asi-site="${site.id}">Renew</button>
          <button class="btn btn-ghost btn-small" data-asi-revoke="${s.id}" data-asi-site="${site.id}">Revoke</button>
        </div></div>`).join('') : '<div class="modal-sub">No active session yet — click “Log in”.</div>';
    return `<div class="cloud-panel" style="margin-bottom:12px">
      <div style="display:flex;justify-content:space-between;gap:8px;flex-wrap:wrap">
        <div><strong>${escapeHtml(site.name)}</strong> <span class="modal-sub">${escapeHtml(site.url)}</span>
          <div class="modal-sub">Provider: ${escapeHtml(site.provider || '—')} · Config: ${cfg}</div></div>
        <div style="display:flex;gap:4px;flex-wrap:wrap;align-items:flex-start">
          <button class="btn btn-primary btn-small" data-asi-login="${site.id}">Log in</button>
          <button class="btn btn-ghost btn-small" data-asi-edit="${site.id}">Edit</button>
          <button class="btn btn-ghost btn-small" data-asi-del="${site.id}" data-asi-name="${escapeHtml(site.name)}">Delete</button>
        </div></div>
      <div style="margin-top:8px">${sessRows}</div>
    </div>`;
  }).join('');
}

function openAsiSite(site) {
  site = site || {};
  asiEditingId = site.id || null;
  document.getElementById('asi-site-title').textContent = site.id ? 'Edit site' : 'Add a site';
  document.getElementById('asi-f-name').value = site.name || '';
  document.getElementById('asi-f-url').value = site.url || '';
  document.getElementById('asi-f-provider').value = site.provider || '';
  document.getElementById('asi-f-client').value = site.client_id || '';
  document.getElementById('asi-f-secret').value = '';
  document.getElementById('asi-f-auth').value = site.authorize_endpoint || '';
  document.getElementById('asi-f-token').value = site.token_endpoint || '';
  document.getElementById('asi-f-userinfo').value = site.userinfo_endpoint || '';
  document.getElementById('asi-f-revoke').value = site.revoke_endpoint || '';
  document.getElementById('asi-f-scopes').value = site.scopes || 'openid profile offline_access';
  document.getElementById('asi-f-atl').value = site.access_token_lifetime || 3600;
  document.getElementById('asi-f-rtl').value = site.refresh_token_lifetime || 1209600;
  document.getElementById('asi-f-max').value = site.max_session_seconds || 2592000;
  document.getElementById('asi-site-error').hidden = true;
  asiSiteModal.hidden = false;
}

document.getElementById('nav-autosignin').addEventListener('click', async (e) => { e.preventDefault(); asiModal.hidden = false; await loadAutoSignin(); });
document.getElementById('autosignin-close').addEventListener('click', () => { asiModal.hidden = true; });
asiModal.addEventListener('click', (e) => { if (e.target === asiModal) asiModal.hidden = true; });
document.getElementById('asi-add').addEventListener('click', () => openAsiSite(null));
document.getElementById('asi-site-cancel').addEventListener('click', () => { asiSiteModal.hidden = true; });

document.getElementById('asi-site-save').addEventListener('click', async () => {
  const fields = {
    id: asiEditingId || undefined,
    name: document.getElementById('asi-f-name').value,
    url: document.getElementById('asi-f-url').value,
    provider: document.getElementById('asi-f-provider').value,
    client_id: document.getElementById('asi-f-client').value,
    authorize_endpoint: document.getElementById('asi-f-auth').value,
    token_endpoint: document.getElementById('asi-f-token').value,
    userinfo_endpoint: document.getElementById('asi-f-userinfo').value,
    revoke_endpoint: document.getElementById('asi-f-revoke').value,
    scopes: document.getElementById('asi-f-scopes').value,
    access_token_lifetime: +document.getElementById('asi-f-atl').value || 3600,
    refresh_token_lifetime: +document.getElementById('asi-f-rtl').value || 1209600,
    max_session_seconds: +document.getElementById('asi-f-max').value || 2592000,
  };
  const secret = document.getElementById('asi-f-secret').value;
  if (secret) fields.client_secret = secret;
  const r = await window.pywebview.api.autosignin_save_site(fields);
  if (r.ok) { asiSiteModal.hidden = false; asiSiteModal.hidden = true; await loadAutoSignin(); }
  else { const err = document.getElementById('asi-site-error'); err.textContent = r.message; err.hidden = false; }
});

asiList.addEventListener('click', async (e) => {
  const login = e.target.closest('[data-asi-login]');
  if (login) {
    const btn = login; btn.disabled = true; btn.textContent = 'Opening browser…';
    const r = await window.pywebview.api.autosignin_login(btn.getAttribute('data-asi-login'));
    btn.disabled = false; btn.textContent = 'Log in';
    if (!r.ok) alert(r.message || 'Login did not complete.');
    await loadAutoSignin();
    return;
  }
  const edit = e.target.closest('[data-asi-edit]');
  if (edit) { const r = await window.pywebview.api.autosignin_sites(); openAsiSite((r.sites || []).find(s => s.id === edit.getAttribute('data-asi-edit'))); return; }
  const del = e.target.closest('[data-asi-del]');
  if (del) {
    if (!confirm(`Remove ${del.getAttribute('data-asi-name')}? This forgets its saved sessions here (your account itself is untouched).`)) return;
    await window.pywebview.api.autosignin_delete_site(del.getAttribute('data-asi-del')); await loadAutoSignin(); return;
  }
  const renew = e.target.closest('[data-asi-renew]');
  if (renew) { await window.pywebview.api.autosignin_renew(renew.getAttribute('data-asi-renew'), renew.getAttribute('data-asi-site')); await loadAutoSignin(); return; }
  const revoke = e.target.closest('[data-asi-revoke]');
  if (revoke) { await window.pywebview.api.autosignin_revoke(revoke.getAttribute('data-asi-revoke'), revoke.getAttribute('data-asi-site')); await loadAutoSignin(); return; }
});

document.getElementById('asi-export').addEventListener('click', async () => {
  const r = await window.pywebview.api.autosignin_export();
  if (!r.ok) { alert(r.message); return; }
  document.getElementById('asi-json-title').textContent = 'Export (copy this)';
  document.getElementById('asi-json-area').value = r.json;
  asiJsonModal.dataset.mode = 'export';
  asiJsonModal.hidden = false;
});
document.getElementById('asi-import').addEventListener('click', () => {
  document.getElementById('asi-json-title').textContent = 'Import (paste JSON)';
  document.getElementById('asi-json-area').value = '';
  asiJsonModal.dataset.mode = 'import';
  asiJsonModal.hidden = false;
});
document.getElementById('asi-json-cancel').addEventListener('click', () => { asiJsonModal.hidden = true; });
document.getElementById('asi-json-ok').addEventListener('click', async () => {
  const area = document.getElementById('asi-json-area');
  if (asiJsonModal.dataset.mode === 'export') {
    area.select(); if (navigator.clipboard) navigator.clipboard.writeText(area.value);
    asiJsonModal.hidden = true; return;
  }
  const r = await window.pywebview.api.autosignin_import(area.value);
  if (r.ok) { asiJsonModal.hidden = true; await loadAutoSignin(); } else { alert(r.message); }
});

// --- Proxy Manager: every profile's current proxy in one place, edit any one, or bulk assign ---
const pmModal = document.getElementById('proxy-manager-modal');
const pmList = document.getElementById('pm-list');
const pmSearch = document.getElementById('pm-search');
const pmOnlyMissing = document.getElementById('pm-only-missing');

function renderProxyManager() {
  if (!pmModal || pmModal.hidden) return;
  const q = (pmSearch.value || '').toLowerCase().trim();
  const onlyMissing = pmOnlyMissing.checked;
  const total = allProfiles.length, withProxy = allProfiles.filter(p => p.proxy_configured).length;
  document.getElementById('pm-summary').textContent =
    `${withProxy} of ${total} profiles have a proxy. Click Edit to change one, or Bulk assign to set many at once.`;
  const rows = allProfiles.filter(p => {
    if (onlyMissing && p.proxy_configured) return false;
    if (!q) return true;
    return String(p.number).includes(q) || (p.file || '').toLowerCase().includes(q) || (p.proxy_server || '').toLowerCase().includes(q);
  });
  pmList.innerHTML = rows.map(p => `
    <div class="pm-row" data-pm-file="${p.file}">
      <span class="pm-no">${p.number}</span>
      <span class="pm-name" title="${escapeHtml(p.file || '')}">${escapeHtml(p.file || '')}</span>
      <span class="pm-proxy ${p.proxy_configured ? '' : 'pm-none'}">${p.proxy_configured ? escapeHtml(p.proxy_server || 'Configured') : 'No proxy'}</span>
      <span class="pm-health" data-pm-health="${p.file}"></span>
      <button class="btn btn-ghost btn-small" data-pm-test="${p.file}">Test</button>
      <button class="btn btn-ghost btn-small" data-pm-edit="${p.file}">Edit</button>
    </div>`).join('') || '<p class="modal-sub">No matching profiles.</p>';
}

async function openProxyManager() {
  pmModal.hidden = false;
  if (!allProfiles.length) await loadProfiles();
  renderProxyManager();
}

document.getElementById('nav-proxy-manager').addEventListener('click', async (e) => { e.preventDefault(); await openProxyManager(); });
document.getElementById('pm-close').addEventListener('click', () => { pmModal.hidden = true; });
pmModal.addEventListener('click', (e) => { if (e.target === pmModal) pmModal.hidden = true; });
pmSearch.addEventListener('input', renderProxyManager);
pmOnlyMissing.addEventListener('change', renderProxyManager);
document.getElementById('pm-bulk').addEventListener('click', () => {
  const rb = document.getElementById('bulk-result'); if (rb) rb.hidden = true;
  bulkModal.hidden = false; bulkProxiesInput.focus();
});
pmList.addEventListener('click', async (e) => {
  const edit = e.target.closest('[data-pm-edit]');
  if (edit) { openProxyModal(edit.getAttribute('data-pm-edit')); return; }
  const test = e.target.closest('[data-pm-test]');
  if (test) { await testOneProxy(test.getAttribute('data-pm-test')); return; }
});

function setHealth(file, text, cls) {
  const el = pmList.querySelector(`[data-pm-health="${CSS.escape(file)}"]`);
  if (el) { el.textContent = text; el.className = 'pm-health ' + (cls || ''); }
}

async function testOneProxy(file) {
  setHealth(file, 'testing…', 'pm-testing');
  try {
    const r = await window.pywebview.api.check_proxy(file);
    if (!r.ok) { setHealth(file, r.message || 'error', 'pm-down'); return; }
    if (r.status === 'none') { setHealth(file, 'no proxy', ''); }
    else if (r.status === 'up') { setHealth(file, `${r.ms} ms · ${r.ip || 'up'}`, r.rating === 'slow' ? 'pm-slow' : 'pm-up'); }
    else { setHealth(file, r.message || 'down', 'pm-down'); }
  } catch (err) { setHealth(file, 'error', 'pm-down'); }
}

document.getElementById('pm-clear-all').addEventListener('click', async () => {
  const files = [...pmList.querySelectorAll('[data-pm-file]')].map(el => el.getAttribute('data-pm-file'));
  const withProxy = allProfiles.filter(p => p.proxy_configured && files.includes(p.file)).map(p => p.file);
  if (!withProxy.length) { await appNotice('None of the shown profiles have a proxy to remove.'); return; }
  const scope = (withProxy.length === allProfiles.filter(p => p.proxy_configured).length) ? 'ALL' : 'the shown';
  if (!(await appConfirm(`Remove the proxy from ${withProxy.length} (${scope}) profile(s)? They'll run on your real IP until you assign a proxy again. Your profiles aren't deleted — only their proxies.`, 'Remove proxies'))) return;
  const res = await window.pywebview.api.clear_profiles_proxies(withProxy);
  await loadProfiles();
  renderProxyManager();
  await appNotice(res.ok ? `Removed proxy from ${res.cleared} profile(s).` : (res.message || 'Could not remove proxies.'));
});

document.getElementById('pm-test-all').addEventListener('click', async (e) => {
  const btn = e.target;
  const files = [...pmList.querySelectorAll('[data-pm-file]')].map(el => el.getAttribute('data-pm-file'));
  if (!files.length) return;
  if (files.length > 40 && !(await appConfirm(`Test ${files.length} proxies one by one? This can take a while. Tip: filter or search first to test fewer.`, 'Test them'))) return;
  btn.disabled = true; btn.textContent = 'Testing…';
  for (const f of files) { await testOneProxy(f); }  // sequential, so one bad proxy doesn't stall the rest
  btn.disabled = false; btn.textContent = 'Test shown';
});
