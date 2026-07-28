/* ============================================================
   Pawtrack — potty & crate training tracker
   Vanilla JS, no build step, persists to localStorage.
   ============================================================ */

const STORAGE_KEY = 'pawtrack:v1';
const AVATAR_OPTIONS = ['🐾', '🐕', '🐶', '🦮', '🐩', '🐕‍🦺'];

const EVENT_TYPES = {
  pee_out:      { label: 'Pee',        place: 'Outside', icon: '💧',  tint: 'forest',     category: 'success' },
  poo_out:      { label: 'Poo',        place: 'Outside', icon: '💩',  tint: 'forest',     category: 'success' },
  both_out:     { label: 'Pee & Poo',  place: 'Outside', icon: '💧💩', tint: 'forest',     category: 'success' },
  accident:     { label: 'Accident',   place: 'Inside',  icon: '⚠️',  tint: 'berry',      category: 'accident' },
  walk:         { label: 'Walk',       place: '',        icon: '🦮',  tint: 'sky',        category: 'other' },
  water:        { label: 'Water',      place: '',        icon: '🥤',  tint: 'sky',        category: 'other' },
  food:         { label: 'Fed',        place: '',        icon: '🍽️',  tint: 'mustard',    category: 'other' },
};

const QUICK_ACTIONS = ['pee_out', 'poo_out', 'both_out', 'accident', 'walk', 'water', 'food', 'crate_toggle'];
const ELIMINATION_TYPES = ['pee_out', 'poo_out', 'both_out', 'accident'];
const SUCCESS_TYPES = ['pee_out', 'poo_out', 'both_out'];

const CRATE_BEHAVIORS = {
  calm: { label: 'Calm', icon: '😌' },
  whined: { label: 'Whined', icon: '😟' },
  barked: { label: 'Barked', icon: '😤' },
  accident: { label: 'Accident in crate', icon: '⚠️' },
};

// ---------------------------------------------------------------
// State
// ---------------------------------------------------------------

function defaultState() {
  return {
    version: 1,
    dog: { name: '', emoji: '🐾', ageMonths: null, targetHoldHours: 3 },
    settings: { theme: 'auto', remindersEnabled: false },
    events: [],
    crateSessions: [],
    crateGoalMinutes: 30,
    notified: { warn: false, overdue: false },
  };
}

let state = loadState();

function loadState() {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return defaultState();
    const parsed = JSON.parse(raw);
    return Object.assign(defaultState(), parsed, {
      dog: Object.assign(defaultState().dog, parsed.dog || {}),
      settings: Object.assign(defaultState().settings, parsed.settings || {}),
      notified: Object.assign(defaultState().notified, parsed.notified || {}),
    });
  } catch (e) {
    console.error('Failed to load state', e);
    return defaultState();
  }
}

function saveState() {
  localStorage.setItem(STORAGE_KEY, JSON.stringify(state));
}

function uid() {
  return Date.now().toString(36) + Math.random().toString(36).slice(2, 8);
}

// ---------------------------------------------------------------
// Time helpers
// ---------------------------------------------------------------

function formatDuration(seconds) {
  seconds = Math.max(0, Math.floor(seconds));
  const h = Math.floor(seconds / 3600);
  const m = Math.floor((seconds % 3600) / 60);
  const s = seconds % 60;
  if (h > 0) return `${h}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
  return `${m}:${String(s).padStart(2, '0')}`;
}

function formatDurationWords(seconds) {
  seconds = Math.max(0, Math.floor(seconds));
  const h = Math.floor(seconds / 3600);
  const m = Math.floor((seconds % 3600) / 60);
  if (h > 0) return `${h}h ${m}m`;
  if (m > 0) return `${m}m`;
  return `${seconds}s`;
}

function formatClock(ts) {
  const d = new Date(ts);
  return d.toLocaleTimeString(undefined, { hour: 'numeric', minute: '2-digit' });
}

function dayKey(ts) {
  const d = new Date(ts);
  return `${d.getFullYear()}-${d.getMonth()}-${d.getDate()}`;
}

function formatDayLabel(ts) {
  const d = new Date(ts);
  const today = new Date();
  const yest = new Date();
  yest.setDate(today.getDate() - 1);
  if (dayKey(ts) === dayKey(today.getTime())) return 'Today';
  if (dayKey(ts) === dayKey(yest.getTime())) return 'Yesterday';
  return d.toLocaleDateString(undefined, { weekday: 'short', month: 'short', day: 'numeric' });
}

function toDatetimeLocalValue(ts) {
  const d = new Date(ts);
  const pad = n => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

function fromDatetimeLocalValue(str) {
  return new Date(str).getTime();
}

// ---------------------------------------------------------------
// Derived data helpers
// ---------------------------------------------------------------

function sortedEvents() {
  return [...state.events].sort((a, b) => b.ts - a.ts);
}

function lastEliminationEvent() {
  const list = state.events.filter(e => ELIMINATION_TYPES.includes(e.type)).sort((a, b) => b.ts - a.ts);
  return list[0] || null;
}

function lastAccident() {
  const list = state.events.filter(e => e.type === 'accident').sort((a, b) => b.ts - a.ts);
  return list[0] || null;
}

function successIntervals() {
  const successes = state.events.filter(e => SUCCESS_TYPES.includes(e.type)).sort((a, b) => a.ts - b.ts);
  const intervals = [];
  for (let i = 1; i < successes.length; i++) {
    const hours = (successes[i].ts - successes[i - 1].ts) / 3600000;
    if (hours > 0 && hours < 30) intervals.push({ ts: successes[i].ts, hours });
  }
  return intervals;
}

function activeCrateSession() {
  return state.crateSessions.find(s => s.end == null) || null;
}

function bestCrateMinutes() {
  let best = 0;
  state.crateSessions.forEach(s => {
    if (s.end && s.behavior !== 'accident') {
      const mins = (s.end - s.start) / 60000;
      if (mins > best) best = mins;
    }
  });
  return best;
}

function todaysEvents() {
  const today = dayKey(Date.now());
  return state.events.filter(e => dayKey(e.ts) === today);
}

// ---------------------------------------------------------------
// Rendering: shared bits
// ---------------------------------------------------------------

function tintClass(tint) { return `tint-${tint}`; }

function renderTimelineItem(ev) {
  const meta = EVENT_TYPES[ev.type];
  const title = meta.place ? `${meta.label} · ${meta.place}` : meta.label;
  return `
    <div class="timeline-item" data-event-id="${ev.id}">
      <div class="ti-icon ${tintClass(meta.tint)}">${meta.icon}</div>
      <div class="ti-body">
        <div class="ti-title">${title}</div>
        ${ev.notes ? `<div class="ti-meta">${escapeHtml(ev.notes)}</div>` : ''}
      </div>
      <div class="ti-time">${formatClock(ev.ts)}</div>
    </div>`;
}

function escapeHtml(str) {
  const div = document.createElement('div');
  div.textContent = str;
  return div.innerHTML;
}

function groupByDay(events) {
  const groups = [];
  let currentKey = null;
  events.forEach(ev => {
    const key = dayKey(ev.ts);
    if (key !== currentKey) {
      groups.push({ key, label: formatDayLabel(ev.ts), items: [] });
      currentKey = key;
    }
    groups[groups.length - 1].items.push(ev);
  });
  return groups;
}

// ---------------------------------------------------------------
// Today screen
// ---------------------------------------------------------------

function renderQuickGrid() {
  const grid = document.getElementById('quick-grid');
  grid.innerHTML = QUICK_ACTIONS.map(key => {
    if (key === 'crate_toggle') {
      const active = activeCrateSession();
      return `<button class="quick-btn" data-quick="crate_toggle">
        <span class="qb-icon tint-mustard">${active ? '🚪' : '📦'}</span>
        <span class="qb-label">${active ? 'End crate' : 'Start crate'}</span>
      </button>`;
    }
    const meta = EVENT_TYPES[key];
    return `<button class="quick-btn" data-quick="${key}">
      <span class="qb-icon ${tintClass(meta.tint)}">${meta.icon}</span>
      <span class="qb-label">${meta.label}${meta.place ? ' ' + meta.place : ''}</span>
    </button>`;
  }).join('');

  grid.querySelectorAll('[data-quick]').forEach(btn => {
    btn.addEventListener('click', () => handleQuickAction(btn.dataset.quick));
  });
}

function handleQuickAction(key) {
  if (key === 'crate_toggle') {
    toggleCrateSession();
    return;
  }
  logEvent(key, Date.now());
  const meta = EVENT_TYPES[key];
  showToast(`Logged: ${meta.label}${meta.place ? ' (' + meta.place + ')' : ''}`, () => undoLastEvent());
}

function logEvent(type, ts, notes) {
  const ev = { id: uid(), type, ts, notes: notes || '' };
  state.events.push(ev);
  if (ELIMINATION_TYPES.includes(type)) {
    state.notified.warn = false;
    state.notified.overdue = false;
  }
  saveState();
  renderAll();
  return ev;
}

let lastRemovedEvent = null;
function undoLastEvent() {
  const list = sortedEvents();
  if (!list.length) return;
  const target = list[0];
  lastRemovedEvent = target;
  state.events = state.events.filter(e => e.id !== target.id);
  saveState();
  renderAll();
}

function deleteEvent(id) {
  state.events = state.events.filter(e => e.id !== id);
  saveState();
  renderAll();
}

function renderTimerCard() {
  const last = lastEliminationEvent();
  const target = (state.dog.targetHoldHours || 3) * 3600;
  const ring = document.getElementById('ring-progress');
  const valueEl = document.getElementById('timer-value');
  const hintEl = document.getElementById('timer-hint');
  const circumference = 2 * Math.PI * 52;

  if (!last) {
    valueEl.textContent = '--:--';
    hintEl.textContent = 'Log her first potty break below';
    ring.style.strokeDashoffset = circumference;
    ring.style.stroke = 'var(--forest)';
    document.getElementById('topbar-status').textContent = 'No entries yet';
    return;
  }

  const elapsed = (Date.now() - last.ts) / 1000;
  const fraction = Math.min(elapsed / target, 1);
  valueEl.textContent = formatDuration(elapsed);

  let color = 'var(--forest)';
  let hint = `Last: ${EVENT_TYPES[last.type].label} at ${formatClock(last.ts)}`;
  if (fraction >= 1) {
    color = 'var(--berry)';
    hint = `Overdue — she's held it ${formatDurationWords(elapsed)} already`;
  } else if (fraction >= 0.7) {
    color = 'var(--mustard)';
    hint = `Getting close — target is ${state.dog.targetHoldHours}h`;
  }
  ring.style.stroke = color;
  ring.style.strokeDashoffset = String(circumference * (1 - fraction));
  hintEl.textContent = hint;

  const status = fraction >= 1 ? 'Overdue for a break' : fraction >= 0.7 ? 'Almost due' : 'All caught up';
  document.getElementById('topbar-status').textContent = status;

  checkReminder(elapsed, target);
}

function renderStreakRow() {
  const row = document.getElementById('streak-row');
  const accident = lastAccident();
  const accidentFreeSeconds = accident ? (Date.now() - accident.ts) / 1000 : (state.events.length ? (Date.now() - Math.min(...state.events.map(e => e.ts))) / 1000 : 0);
  const todaySuccesses = todaysEvents().filter(e => SUCCESS_TYPES.includes(e.type)).length;
  const intervals = successIntervals();
  const bestHold = intervals.length ? Math.max(...intervals.map(i => i.hours)) : 0;
  const crateBest = bestCrateMinutes();

  const pills = [
    { num: state.events.length ? formatDurationWords(accidentFreeSeconds * 1) : '—', lbl: 'Accident-free' },
    { num: todaySuccesses, lbl: "Today's successes" },
    { num: bestHold ? bestHold.toFixed(1) + 'h' : '—', lbl: 'Longest hold' },
    { num: crateBest ? Math.round(crateBest) + 'm' : '—', lbl: 'Best crate (calm)' },
  ];
  row.innerHTML = pills.map(p => `<div class="streak-pill"><span class="num">${p.num}</span><span class="lbl">${p.lbl}</span></div>`).join('');
}

function renderTodayTimeline() {
  const el = document.getElementById('today-timeline');
  const events = todaysEvents().sort((a, b) => b.ts - a.ts);
  if (!events.length) {
    el.innerHTML = `<div class="empty-state">Nothing logged yet today. Tap a button above to get started.</div>`;
    return;
  }
  el.innerHTML = events.map(renderTimelineItem).join('');
  bindTimelineClicks(el);
}

function bindTimelineClicks(container) {
  container.querySelectorAll('[data-event-id]').forEach(node => {
    node.addEventListener('click', () => openEditEventModal(node.dataset.eventId));
  });
}

// ---------------------------------------------------------------
// History screen
// ---------------------------------------------------------------

let historyFilter = 'all';
const HISTORY_FILTERS = [
  { key: 'all', label: 'All' },
  { key: 'success', label: 'Successes' },
  { key: 'accident', label: 'Accidents' },
  { key: 'other', label: 'Food & water' },
  { key: 'walk', label: 'Walks' },
];

function renderHistoryFilters() {
  const el = document.getElementById('history-filters');
  el.innerHTML = HISTORY_FILTERS.map(f => `<button class="chip ${f.key === historyFilter ? 'active' : ''}" data-filter="${f.key}">${f.label}</button>`).join('');
  el.querySelectorAll('[data-filter]').forEach(btn => {
    btn.addEventListener('click', () => { historyFilter = btn.dataset.filter; renderHistory(); });
  });
}

function renderHistoryTimeline() {
  const el = document.getElementById('history-timeline');
  let events = sortedEvents();
  if (historyFilter === 'success') events = events.filter(e => SUCCESS_TYPES.includes(e.type));
  else if (historyFilter === 'accident') events = events.filter(e => e.type === 'accident');
  else if (historyFilter === 'other') events = events.filter(e => ['food', 'water'].includes(e.type));
  else if (historyFilter === 'walk') events = events.filter(e => e.type === 'walk');

  if (!events.length) {
    el.innerHTML = `<div class="empty-state">No entries here yet.</div>`;
    return;
  }
  const groups = groupByDay(events);
  el.innerHTML = groups.map(g => `
    <div class="timeline-day-label">${g.label}</div>
    ${g.items.map(renderTimelineItem).join('')}
  `).join('');
  bindTimelineClicks(el);
}

function renderHistory() {
  renderHistoryFilters();
  renderHistoryTimeline();
}

// ---------------------------------------------------------------
// Crate screen
// ---------------------------------------------------------------

function toggleCrateSession() {
  const active = activeCrateSession();
  if (active) {
    openCrateEndModal(active);
  } else {
    state.crateSessions.push({ id: uid(), start: Date.now(), end: null, behavior: null, notes: '' });
    saveState();
    renderAll();
    showToast('Crate time started');
  }
}

function openCrateEndModal(session) {
  const html = `
    <h3>How did she do in the crate?</h3>
    <div class="modal-row">
      <span>Behavior</span>
      <div class="modal-choice-row" id="crate-behavior-choices">
        ${Object.entries(CRATE_BEHAVIORS).map(([k, v]) => `<button type="button" class="modal-choice" data-behavior="${k}">${v.icon} ${v.label}</button>`).join('')}
      </div>
    </div>
    <div class="modal-row">
      <span>Notes (optional)</span>
      <textarea id="crate-notes" placeholder="e.g. settled after 5 minutes"></textarea>
    </div>
    <div class="modal-actions">
      <button class="btn btn-secondary" id="modal-cancel">Cancel</button>
      <button class="btn btn-primary" id="crate-end-save">End crate time</button>
    </div>
  `;
  openModal(html);
  let chosen = 'calm';
  const choiceEls = document.querySelectorAll('#crate-behavior-choices .modal-choice');
  choiceEls.forEach(el => {
    if (el.dataset.behavior === chosen) el.classList.add('selected');
    el.addEventListener('click', () => {
      choiceEls.forEach(x => x.classList.remove('selected'));
      el.classList.add('selected');
      chosen = el.dataset.behavior;
    });
  });
  document.getElementById('modal-cancel').addEventListener('click', closeModal);
  document.getElementById('crate-end-save').addEventListener('click', () => {
    session.end = Date.now();
    session.behavior = chosen;
    session.notes = document.getElementById('crate-notes').value.trim();
    saveState();
    closeModal();
    renderAll();
    const mins = Math.round((session.end - session.start) / 60000);
    showToast(`Crate session logged: ${mins}m, ${CRATE_BEHAVIORS[chosen].label.toLowerCase()}`);
  });
}

function renderCrateHero() {
  const active = activeCrateSession();
  const stateEl = document.getElementById('crate-hero-state');
  const timeEl = document.getElementById('crate-hero-time');
  const btn = document.getElementById('crate-toggle-btn');
  if (active) {
    stateEl.textContent = 'In the crate';
    timeEl.textContent = formatDuration((Date.now() - active.start) / 1000) + ' so far';
    btn.textContent = 'End crate time';
  } else {
    stateEl.textContent = 'Not in crate';
    const last = [...state.crateSessions].filter(s => s.end).sort((a, b) => b.end - a.end)[0];
    timeEl.textContent = last ? `Last session ended ${formatClock(last.end)}` : 'No sessions yet';
    btn.textContent = 'Start crate time';
  }
}

function renderCrateGoal() {
  const active = activeCrateSession();
  const goalMin = state.crateGoalMinutes;
  const best = bestCrateMinutes();
  const currentMin = active ? (Date.now() - active.start) / 60000 : best;
  const pct = Math.min(100, (currentMin / goalMin) * 100);
  document.getElementById('crate-goal-fill').style.width = pct + '%';
  document.getElementById('crate-goal-text').textContent = `Goal: ${goalMin} min`;
  document.getElementById('crate-goal-best').textContent = `Best calm: ${best ? Math.round(best) + 'm' : '—'}`;
}

function renderCrateTimeline() {
  const el = document.getElementById('crate-timeline');
  const sessions = [...state.crateSessions].sort((a, b) => b.start - a.start);
  if (!sessions.length) {
    el.innerHTML = `<div class="empty-state">No crate sessions yet. Start one above.</div>`;
    return;
  }
  el.innerHTML = sessions.map(s => {
    if (!s.end) {
      return `<div class="timeline-item" data-crate-id="${s.id}">
        <div class="ti-icon tint-mustard">📦</div>
        <div class="ti-body"><div class="ti-title">In progress</div><div class="ti-meta">started ${formatClock(s.start)}</div></div>
        <div class="ti-time">now</div>
      </div>`;
    }
    const mins = Math.round((s.end - s.start) / 60000);
    const beh = CRATE_BEHAVIORS[s.behavior] || { label: 'Unknown', icon: '📦' };
    return `<div class="timeline-item" data-crate-id="${s.id}">
      <div class="ti-icon tint-mustard">${beh.icon}</div>
      <div class="ti-body">
        <div class="ti-title">${mins} min · ${beh.label}</div>
        ${s.notes ? `<div class="ti-meta">${escapeHtml(s.notes)}</div>` : ''}
      </div>
      <div class="ti-time">${formatClock(s.start)}</div>
    </div>`;
  }).join('');

  el.querySelectorAll('[data-crate-id]').forEach(node => {
    node.addEventListener('click', () => openEditCrateModal(node.dataset.crateId));
  });
}

function openEditCrateModal(id) {
  const session = state.crateSessions.find(s => s.id === id);
  if (!session) return;
  const html = `
    <h3>Edit crate session</h3>
    <div class="modal-row">
      <span>Start</span>
      <input type="datetime-local" id="edit-crate-start" value="${toDatetimeLocalValue(session.start)}">
    </div>
    <div class="modal-row">
      <span>End</span>
      <input type="datetime-local" id="edit-crate-end" value="${session.end ? toDatetimeLocalValue(session.end) : ''}">
    </div>
    <div class="modal-row">
      <span>Behavior</span>
      <div class="modal-choice-row" id="edit-crate-behaviors">
        ${Object.entries(CRATE_BEHAVIORS).map(([k, v]) => `<button type="button" class="modal-choice ${session.behavior === k ? 'selected' : ''}" data-behavior="${k}">${v.icon} ${v.label}</button>`).join('')}
      </div>
    </div>
    <div class="modal-row">
      <span>Notes</span>
      <textarea id="edit-crate-notes">${escapeHtml(session.notes || '')}</textarea>
    </div>
    <div class="modal-actions">
      <button class="btn btn-danger" id="edit-crate-delete">Delete</button>
      <button class="btn btn-primary" id="edit-crate-save">Save</button>
    </div>
  `;
  openModal(html);
  let chosen = session.behavior;
  const choiceEls = document.querySelectorAll('#edit-crate-behaviors .modal-choice');
  choiceEls.forEach(el => el.addEventListener('click', () => {
    choiceEls.forEach(x => x.classList.remove('selected'));
    el.classList.add('selected');
    chosen = el.dataset.behavior;
  }));
  document.getElementById('edit-crate-delete').addEventListener('click', () => {
    state.crateSessions = state.crateSessions.filter(s => s.id !== id);
    saveState(); closeModal(); renderAll();
  });
  document.getElementById('edit-crate-save').addEventListener('click', () => {
    session.start = fromDatetimeLocalValue(document.getElementById('edit-crate-start').value);
    const endVal = document.getElementById('edit-crate-end').value;
    session.end = endVal ? fromDatetimeLocalValue(endVal) : null;
    session.behavior = chosen;
    session.notes = document.getElementById('edit-crate-notes').value.trim();
    saveState(); closeModal(); renderAll();
  });
}

// ---------------------------------------------------------------
// Insights screen
// ---------------------------------------------------------------

function renderStatGrid() {
  const el = document.getElementById('stat-grid');
  const intervals = successIntervals();
  const recent = intervals.slice(-7);
  const prior = intervals.slice(-14, -7);
  const avgRecent = recent.length ? recent.reduce((a, b) => a + b.hours, 0) / recent.length : 0;
  const avgPrior = prior.length ? prior.reduce((a, b) => a + b.hours, 0) / prior.length : 0;
  const trend = avgPrior ? avgRecent - avgPrior : 0;

  const successCount = state.events.filter(e => SUCCESS_TYPES.includes(e.type)).length;
  const accidentCount = state.events.filter(e => e.type === 'accident').length;
  const total = successCount + accidentCount;
  const successRate = total ? Math.round((successCount / total) * 100) : null;

  const weekAgo = Date.now() - 7 * 86400000;
  const crateMinutesWeek = state.crateSessions
    .filter(s => s.end && s.start >= weekAgo)
    .reduce((sum, s) => sum + (s.end - s.start) / 60000, 0);

  const cards = [
    { num: avgRecent ? avgRecent.toFixed(1) + 'h' : '—', lbl: 'Avg hold, last 7 successes' + (trend ? (trend > 0 ? ' ▲' : ' ▼') : '') },
    { num: successRate != null ? successRate + '%' : '—', lbl: 'Success rate (all time)' },
    { num: Math.round(crateMinutesWeek), lbl: 'Crate minutes this week' },
    { num: total, lbl: 'Total potty logs' },
  ];
  el.innerHTML = cards.map(c => `<div class="stat-card"><div class="stat-num">${c.num}</div><div class="stat-lbl">${c.lbl}</div></div>`).join('');
}

function svgEl(tag, attrs) {
  const ns = 'http://www.w3.org/2000/svg';
  const el = document.createElementNS(ns, tag);
  Object.entries(attrs).forEach(([k, v]) => el.setAttribute(k, v));
  return el;
}

function renderBarChart(containerId, data, opts) {
  const container = document.getElementById(containerId);
  container.innerHTML = '';
  if (!data.length) {
    container.innerHTML = `<div class="empty-state">Not enough data yet — keep logging!</div>`;
    return;
  }
  const width = 300, height = 140, pad = 24;
  const max = Math.max(...data.map(d => d.value), opts.targetLine || 0, 1);
  const barW = (width - pad) / data.length;
  const svg = svgEl('svg', { viewBox: `0 0 ${width} ${height + 20}`, preserveAspectRatio: 'xMidYMid meet' });

  if (opts.targetLine) {
    const y = height - (opts.targetLine / max) * height;
    const line = svgEl('line', { x1: 0, x2: width, y1: y, y2: y, stroke: 'var(--ink-faint)', 'stroke-width': 1, 'stroke-dasharray': '4 4' });
    svg.appendChild(line);
  }

  data.forEach((d, i) => {
    const barH = Math.max(2, (d.value / max) * height);
    const x = i * barW + barW * 0.18;
    const w = barW * 0.64;
    const y = height - barH;
    const rect = svgEl('rect', { x, y, width: w, height: barH, rx: 4, fill: d.color || 'var(--terracotta)' });
    svg.appendChild(rect);
    const label = svgEl('text', { x: x + w / 2, y: height + 14, 'text-anchor': 'middle', 'font-size': '8', fill: 'var(--ink-faint)' });
    label.textContent = d.label;
    svg.appendChild(label);
  });
  container.appendChild(svg);
}

function renderDonutChart(containerId, segments) {
  const container = document.getElementById(containerId);
  container.innerHTML = '';
  const total = segments.reduce((a, s) => a + s.value, 0);
  if (!total) {
    container.innerHTML = `<div class="empty-state">Not enough data yet.</div>`;
    return;
  }
  const size = 160, r = 54, cx = 80, cy = 80, circumference = 2 * Math.PI * r;
  const svg = svgEl('svg', { viewBox: `0 0 ${size} ${size}`, preserveAspectRatio: 'xMidYMid meet' });
  let offsetAcc = 0;
  segments.forEach(seg => {
    if (!seg.value) return;
    const frac = seg.value / total;
    const dash = frac * circumference;
    const circle = svgEl('circle', {
      cx, cy, r, fill: 'none', stroke: seg.color, 'stroke-width': 20,
      'stroke-dasharray': `${dash} ${circumference - dash}`,
      'stroke-dashoffset': -offsetAcc,
      transform: `rotate(-90 ${cx} ${cy})`,
    });
    svg.appendChild(circle);
    offsetAcc += dash;
  });
  const label = svgEl('text', { x: cx, y: cy + 5, 'text-anchor': 'middle', 'font-size': '16', 'font-weight': '700', fill: 'var(--ink)' });
  label.textContent = total;
  svg.appendChild(label);
  container.appendChild(svg);

  const legend = document.createElement('div');
  legend.style.cssText = 'display:flex;flex-wrap:wrap;gap:10px;margin-top:10px;justify-content:center;';
  legend.innerHTML = segments.filter(s => s.value).map(s => `
    <span style="display:flex;align-items:center;gap:6px;font-size:0.8rem;color:var(--ink-soft);">
      <span style="width:10px;height:10px;border-radius:50%;background:${s.color};display:inline-block;"></span>
      ${s.label} (${s.value})
    </span>`).join('');
  container.appendChild(legend);
}

function renderInsights() {
  renderStatGrid();

  const intervals = successIntervals().slice(-14);
  renderBarChart('chart-interval', intervals.map(i => ({
    label: new Date(i.ts).toLocaleDateString(undefined, { month: 'numeric', day: 'numeric' }),
    value: Number(i.hours.toFixed(1)),
    color: i.hours >= (state.dog.targetHoldHours || 3) ? 'var(--forest)' : 'var(--terracotta)',
  })), { targetLine: state.dog.targetHoldHours });

  const days = [];
  for (let i = 13; i >= 0; i--) {
    const d = new Date();
    d.setDate(d.getDate() - i);
    d.setHours(0, 0, 0, 0);
    days.push(d.getTime());
  }
  const accidentData = days.map(dstart => {
    const dend = dstart + 86400000;
    const count = state.events.filter(e => e.type === 'accident' && e.ts >= dstart && e.ts < dend).length;
    return { label: new Date(dstart).toLocaleDateString(undefined, { month: 'numeric', day: 'numeric' }), value: count, color: 'var(--berry)' };
  });
  renderBarChart('chart-accidents', accidentData, {});

  const successCount = state.events.filter(e => SUCCESS_TYPES.includes(e.type)).length;
  const accidentCount = state.events.filter(e => e.type === 'accident').length;
  renderDonutChart('chart-location', [
    { label: 'Outside (success)', value: successCount, color: 'var(--forest)' },
    { label: 'Accidents (inside)', value: accidentCount, color: 'var(--berry)' },
  ]);
}

// ---------------------------------------------------------------
// Settings screen
// ---------------------------------------------------------------

function renderEmojiPicker(containerId, selected, onSelect) {
  const el = document.getElementById(containerId);
  el.innerHTML = AVATAR_OPTIONS.map(e => `<button type="button" class="emoji-opt ${e === selected ? 'selected' : ''}" data-emoji="${e}">${e}</button>`).join('');
  el.querySelectorAll('[data-emoji]').forEach(btn => {
    btn.addEventListener('click', () => {
      el.querySelectorAll('.emoji-opt').forEach(x => x.classList.remove('selected'));
      btn.classList.add('selected');
      onSelect(btn.dataset.emoji);
    });
  });
}

function renderSettings() {
  document.getElementById('set-name').value = state.dog.name;
  document.getElementById('set-age').value = state.dog.ageMonths || '';
  document.getElementById('set-target').value = state.dog.targetHoldHours;
  document.getElementById('set-reminders').checked = state.settings.remindersEnabled;
  renderEmojiPicker('set-emoji-picker', state.dog.emoji, (val) => { state.dog.emoji = val; saveState(); renderTopbar(); });
  renderAgeSuggestion();
  updateThemeUI();
}

function renderAgeSuggestion() {
  const age = state.dog.ageMonths;
  const el = document.getElementById('age-suggestion');
  if (!age || age < 1) { el.hidden = true; return; }
  const suggestedHours = Math.min(age + 1, 8);
  el.hidden = false;
  el.innerHTML = `Rule of thumb for a ${age}-month-old: about <strong>${suggestedHours}h</strong> max. Always follow your trainer or vet's specific guidance. <button type="button" id="apply-suggestion">Use ${suggestedHours}h</button>`;
  document.getElementById('apply-suggestion').addEventListener('click', () => {
    document.getElementById('set-target').value = suggestedHours;
    state.dog.targetHoldHours = suggestedHours;
    saveState();
    renderAll();
  });
}

function bindSettingsEvents() {
  document.getElementById('set-name').addEventListener('input', (e) => { state.dog.name = e.target.value; saveState(); renderTopbar(); });
  document.getElementById('set-age').addEventListener('input', (e) => { state.dog.ageMonths = e.target.value ? Number(e.target.value) : null; saveState(); renderAgeSuggestion(); });
  document.getElementById('set-target').addEventListener('input', (e) => { state.dog.targetHoldHours = Number(e.target.value) || 1; saveState(); renderAll(); });
  document.getElementById('set-reminders').addEventListener('change', (e) => {
    state.settings.remindersEnabled = e.target.checked;
    if (e.target.checked && 'Notification' in window && Notification.permission === 'default') {
      Notification.requestPermission();
    }
    saveState();
  });

  document.querySelectorAll('#theme-switch button').forEach(btn => {
    btn.addEventListener('click', () => setTheme(btn.dataset.theme));
  });

  document.getElementById('export-csv-btn').addEventListener('click', exportCsv);
  document.getElementById('export-json-btn').addEventListener('click', exportJson);
  document.getElementById('import-json-input').addEventListener('change', importJson);
  document.getElementById('reset-btn').addEventListener('click', confirmReset);
}

function exportCsv() {
  const rows = [['type', 'place', 'timestamp', 'notes']];
  sortedEvents().reverse().forEach(e => {
    const meta = EVENT_TYPES[e.type];
    rows.push([meta.label, meta.place || '', new Date(e.ts).toISOString(), e.notes || '']);
  });
  const csv = rows.map(r => r.map(v => `"${String(v).replace(/"/g, '""')}"`).join(',')).join('\n');
  downloadFile(csv, `pawtrack-${state.dog.name || 'log'}-${new Date().toISOString().slice(0, 10)}.csv`, 'text/csv');
}

function exportJson() {
  downloadFile(JSON.stringify(state, null, 2), `pawtrack-backup-${new Date().toISOString().slice(0, 10)}.json`, 'application/json');
}

function downloadFile(content, filename, mime) {
  const blob = new Blob([content], { type: mime });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url; a.download = filename;
  document.body.appendChild(a); a.click(); a.remove();
  URL.revokeObjectURL(url);
}

function importJson(e) {
  const file = e.target.files[0];
  if (!file) return;
  const reader = new FileReader();
  reader.onload = () => {
    try {
      const parsed = JSON.parse(reader.result);
      if (!parsed || !Array.isArray(parsed.events)) throw new Error('Invalid file');
      state = Object.assign(defaultState(), parsed, {
        dog: Object.assign(defaultState().dog, parsed.dog || {}),
        settings: Object.assign(defaultState().settings, parsed.settings || {}),
        notified: defaultState().notified,
      });
      saveState();
      renderAll();
      showToast('Backup imported');
    } catch (err) {
      alert('That file could not be imported. Make sure it is a Pawtrack backup JSON file.');
    }
  };
  reader.readAsText(file);
  e.target.value = '';
}

function confirmReset() {
  const html = `
    <h3>Reset all data?</h3>
    <p style="color:var(--ink-soft); font-size:0.9rem; margin-bottom:8px;">This deletes every logged event, crate session, and your dog's profile from this browser. Consider exporting a backup first. This cannot be undone.</p>
    <div class="modal-actions">
      <button class="btn btn-secondary" id="modal-cancel">Cancel</button>
      <button class="btn btn-danger" id="confirm-reset-btn">Delete everything</button>
    </div>
  `;
  openModal(html);
  document.getElementById('modal-cancel').addEventListener('click', closeModal);
  document.getElementById('confirm-reset-btn').addEventListener('click', () => {
    localStorage.removeItem(STORAGE_KEY);
    location.reload();
  });
}

// ---------------------------------------------------------------
// Theme
// ---------------------------------------------------------------

function setTheme(theme) {
  state.settings.theme = theme;
  saveState();
  applyTheme();
  updateThemeUI();
}

function applyTheme() {
  const root = document.documentElement;
  if (state.settings.theme === 'auto') root.removeAttribute('data-theme');
  else root.setAttribute('data-theme', state.settings.theme);
}

function updateThemeUI() {
  document.querySelectorAll('#theme-switch button').forEach(btn => {
    btn.classList.toggle('active', btn.dataset.theme === state.settings.theme);
  });
  const toggleBtn = document.getElementById('theme-toggle');
  const isDark = state.settings.theme === 'dark' || (state.settings.theme === 'auto' && window.matchMedia('(prefers-color-scheme: dark)').matches);
  toggleBtn.textContent = isDark ? '☀️' : '🌙';
}

document.getElementById('theme-toggle').addEventListener('click', () => {
  const order = ['light', 'dark', 'auto'];
  const next = order[(order.indexOf(state.settings.theme) + 1) % order.length];
  setTheme(next);
});

// ---------------------------------------------------------------
// Custom entry & edit modal
// ---------------------------------------------------------------

function openCustomEntryModal() {
  const typeKeys = ['pee_out', 'poo_out', 'both_out', 'accident', 'walk', 'water', 'food'];
  const html = `
    <h3>Custom entry</h3>
    <div class="modal-row">
      <span>Type</span>
      <div class="modal-choice-row" id="custom-type-choices">
        ${typeKeys.map(k => `<button type="button" class="modal-choice" data-type="${k}">${EVENT_TYPES[k].icon} ${EVENT_TYPES[k].label}</button>`).join('')}
      </div>
    </div>
    <div class="modal-row">
      <span>Time</span>
      <input type="datetime-local" id="custom-time" value="${toDatetimeLocalValue(Date.now())}">
    </div>
    <div class="modal-row">
      <span>Notes (optional)</span>
      <textarea id="custom-notes" placeholder="anything worth remembering"></textarea>
    </div>
    <div class="modal-actions">
      <button class="btn btn-secondary" id="modal-cancel">Cancel</button>
      <button class="btn btn-primary" id="custom-save">Save</button>
    </div>
  `;
  openModal(html);
  let chosen = typeKeys[0];
  const choiceEls = document.querySelectorAll('#custom-type-choices .modal-choice');
  choiceEls[0].classList.add('selected');
  choiceEls.forEach(el => el.addEventListener('click', () => {
    choiceEls.forEach(x => x.classList.remove('selected'));
    el.classList.add('selected');
    chosen = el.dataset.type;
  }));
  document.getElementById('modal-cancel').addEventListener('click', closeModal);
  document.getElementById('custom-save').addEventListener('click', () => {
    const ts = fromDatetimeLocalValue(document.getElementById('custom-time').value);
    const notes = document.getElementById('custom-notes').value.trim();
    logEvent(chosen, ts, notes);
    closeModal();
    showToast('Entry saved');
  });
}

function openEditEventModal(id) {
  const ev = state.events.find(e => e.id === id);
  if (!ev) return;
  const typeKeys = ['pee_out', 'poo_out', 'both_out', 'accident', 'walk', 'water', 'food'];
  const html = `
    <h3>Edit entry</h3>
    <div class="modal-row">
      <span>Type</span>
      <div class="modal-choice-row" id="edit-type-choices">
        ${typeKeys.map(k => `<button type="button" class="modal-choice ${ev.type === k ? 'selected' : ''}" data-type="${k}">${EVENT_TYPES[k].icon} ${EVENT_TYPES[k].label}</button>`).join('')}
      </div>
    </div>
    <div class="modal-row">
      <span>Time</span>
      <input type="datetime-local" id="edit-time" value="${toDatetimeLocalValue(ev.ts)}">
    </div>
    <div class="modal-row">
      <span>Notes</span>
      <textarea id="edit-notes">${escapeHtml(ev.notes || '')}</textarea>
    </div>
    <div class="modal-actions">
      <button class="btn btn-danger" id="edit-delete">Delete</button>
      <button class="btn btn-primary" id="edit-save">Save</button>
    </div>
  `;
  openModal(html);
  let chosen = ev.type;
  const choiceEls = document.querySelectorAll('#edit-type-choices .modal-choice');
  choiceEls.forEach(el => el.addEventListener('click', () => {
    choiceEls.forEach(x => x.classList.remove('selected'));
    el.classList.add('selected');
    chosen = el.dataset.type;
  }));
  document.getElementById('edit-delete').addEventListener('click', () => { deleteEvent(id); closeModal(); });
  document.getElementById('edit-save').addEventListener('click', () => {
    ev.type = chosen;
    ev.ts = fromDatetimeLocalValue(document.getElementById('edit-time').value);
    ev.notes = document.getElementById('edit-notes').value.trim();
    saveState(); closeModal(); renderAll();
  });
}

document.getElementById('custom-entry-btn').addEventListener('click', openCustomEntryModal);
document.getElementById('crate-goal-edit').addEventListener('click', () => {
  const html = `
    <h3>Crate goal</h3>
    <div class="modal-row">
      <span>Target minutes calm in the crate</span>
      <input type="number" id="goal-minutes" min="1" value="${state.crateGoalMinutes}">
    </div>
    <div class="modal-actions">
      <button class="btn btn-secondary" id="modal-cancel">Cancel</button>
      <button class="btn btn-primary" id="goal-save">Save</button>
    </div>
  `;
  openModal(html);
  document.getElementById('modal-cancel').addEventListener('click', closeModal);
  document.getElementById('goal-save').addEventListener('click', () => {
    state.crateGoalMinutes = Number(document.getElementById('goal-minutes').value) || 30;
    saveState(); closeModal(); renderAll();
  });
});

// ---------------------------------------------------------------
// Modal / toast primitives
// ---------------------------------------------------------------

function openModal(html) {
  document.getElementById('modal-content').innerHTML = html;
  document.getElementById('modal-backdrop').hidden = false;
}
function closeModal() {
  document.getElementById('modal-backdrop').hidden = true;
  document.getElementById('modal-content').innerHTML = '';
}
document.getElementById('modal-backdrop').addEventListener('click', (e) => {
  if (e.target.id === 'modal-backdrop') closeModal();
});

let toastTimer = null;
function showToast(message, undoFn) {
  const el = document.getElementById('toast');
  el.innerHTML = `<span>${escapeHtml(message)}</span>` + (undoFn ? `<button id="toast-undo">Undo</button>` : '');
  el.hidden = false;
  if (undoFn) {
    document.getElementById('toast-undo').addEventListener('click', () => {
      undoFn();
      el.hidden = true;
    });
  }
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { el.hidden = true; }, 3500);
}

// ---------------------------------------------------------------
// Reminders
// ---------------------------------------------------------------

function checkReminder(elapsedSeconds, targetSeconds) {
  if (!state.settings.remindersEnabled) return;
  if (!('Notification' in window) || Notification.permission !== 'granted') return;
  if (elapsedSeconds >= targetSeconds && !state.notified.overdue) {
    new Notification(`${state.dog.name || 'Your dog'} may need to go out`, { body: "She's held it longer than her target time." });
    state.notified.overdue = true;
    saveState();
  } else if (elapsedSeconds >= targetSeconds * 0.85 && !state.notified.warn) {
    new Notification(`Potty break coming up`, { body: `${state.dog.name || 'Your dog'} is approaching her target hold time.` });
    state.notified.warn = true;
    saveState();
  }
}

// ---------------------------------------------------------------
// Navigation
// ---------------------------------------------------------------

const SCREENS = ['today', 'history', 'crate', 'insights', 'settings'];

function goToScreen(name) {
  SCREENS.forEach(s => {
    document.getElementById(`screen-${s}`).hidden = s !== name;
  });
  document.querySelectorAll('.nav-btn').forEach(btn => btn.classList.toggle('active', btn.dataset.nav === name));
  if (name === 'history') renderHistory();
  if (name === 'crate') renderCrate();
  if (name === 'insights') renderInsights();
  if (name === 'settings') renderSettings();
}

document.querySelectorAll('.nav-btn').forEach(btn => {
  btn.addEventListener('click', () => goToScreen(btn.dataset.nav));
});

// ---------------------------------------------------------------
// Topbar / onboarding
// ---------------------------------------------------------------

function renderTopbar() {
  document.getElementById('topbar-avatar').textContent = state.dog.emoji || '🐾';
  document.getElementById('topbar-name').textContent = state.dog.name ? `${state.dog.name}'s Tracker` : 'Pawtrack';
}

function renderCrate() {
  renderCrateHero();
  renderCrateGoal();
  renderCrateTimeline();
}

function renderAll() {
  renderTopbar();
  renderTimerCard();
  renderStreakRow();
  renderQuickGrid();
  renderTodayTimeline();
  const activeScreen = SCREENS.find(s => !document.getElementById(`screen-${s}`).hidden);
  if (activeScreen === 'history') renderHistory();
  if (activeScreen === 'crate') renderCrate();
  if (activeScreen === 'insights') renderInsights();
  if (activeScreen === 'settings') renderSettings();
}

function initOnboarding() {
  renderEmojiPicker('ob-emoji-picker', state.dog.emoji, () => {});
  document.querySelectorAll('#ob-emoji-picker .emoji-opt')[0].classList.add('selected');
  document.getElementById('onboarding-form').addEventListener('submit', (e) => {
    e.preventDefault();
    state.dog.name = document.getElementById('ob-name').value.trim();
    const selected = document.querySelector('#ob-emoji-picker .emoji-opt.selected');
    state.dog.emoji = selected ? selected.dataset.emoji : '🐾';
    state.dog.targetHoldHours = Number(document.getElementById('ob-target').value) || 3;
    saveState();
    document.getElementById('onboarding').hidden = true;
    document.getElementById('app').hidden = false;
    renderAll();
    goToScreen('today');
  });
}

// ---------------------------------------------------------------
// Boot
// ---------------------------------------------------------------

function boot() {
  applyTheme();
  bindSettingsEvents();
  if (!state.dog.name) {
    document.getElementById('onboarding').hidden = false;
    initOnboarding();
  } else {
    document.getElementById('app').hidden = false;
    renderAll();
    goToScreen('today');
  }
  setInterval(() => {
    renderTimerCard();
    renderStreakRow();
    const activeScreen = SCREENS.find(s => !document.getElementById(`screen-${s}`).hidden);
    if (activeScreen === 'crate') { renderCrateHero(); renderCrateGoal(); }
    if (activeScreen === 'today') renderQuickGrid();
  }, 1000);

  if (window.matchMedia) {
    window.matchMedia('(prefers-color-scheme: dark)').addEventListener('change', () => {
      if (state.settings.theme === 'auto') updateThemeUI();
    });
  }
}

boot();
