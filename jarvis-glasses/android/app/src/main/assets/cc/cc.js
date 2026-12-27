/*
 * JARVIS Command Center controller.
 *
 * Visuals are ported from the approved design (Main.dc.html): geometry, crystals, lightning, callouts, atmosphere
 * and the orbit used by the list pages are unchanged. Everything the screen *says* comes from the app through
 * window.JarvisCC.apply(json); this file never invents a status, count or metric. The design's scripted demo
 * conversation and its timed fake notifications are intentionally not ported.
 *
 * Security: data from the app (transcripts, notification text, memory) is untrusted text. It is only ever
 * assigned with textContent; no innerHTML, no eval. Outgoing calls go through window.JarvisBridge.post(json).
 */
'use strict';
(function () {
  const TAU = Math.PI * 2;
  const lerp = (a, b, k) => a + (b - a) * k;
  const DW = 412;                       // design width (CSS px; equals dp on the Galaxy Z Flip 5 main screen)

  // Orbit slots from the design. Content (name, meta) is supplied by the app per slot id.
  const SLOTS = [
    { id: 'desktop', at: 243, s: 'l', y: 98, ly: 146, x0: 20, x1: 122 },
    { id: 'glasses', at: 300, s: 'r', y: 108, ly: 156, x0: 392, x1: 296 },
    { id: 'calendar', at: 204, s: 'l', y: 176, ly: 224, x0: 20, x1: 112 },
    { id: 'vision', at: 335, s: 'r', y: 190, ly: 238, x0: 392, x1: 308 },
    { id: 'reminders', at: 156, s: 'l', y: 462, ly: 460, x0: 20, x1: 112 },
    { id: 'memory', at: 27, s: 'r', y: 452, ly: 450, x0: 392, x1: 294 },
    { id: 'displays', at: 118, s: 'l', y: 546, ly: 544, x0: 20, x1: 140 },
    { id: 'notifications', at: 62, s: 'r', y: 538, ly: 536, x0: 392, x1: 282 }
  ];
  const STATUS = {
    idle: ['Standing by', 'Touch the core to speak'], listening: ['Listening', 'Touch again to stop'],
    thinking: ['Thinking', ''], executing: ['Working on it', ''], speaking: ['Speaking', 'Touch to interrupt'],
    notice: ['New message', ''], success: ['Done', ''], error: ['Problem', '']
  };
  const MODES = ['listening', 'thinking', 'executing', 'speaking', 'notice', 'success', 'error'];
  const arcX0 = (y) => -640 + Math.sqrt(Math.max(0, 490000 - (y - 578) * (y - 578)));

  // ------------------------------------------------------------------------------------------------ state
  /** Snapshot from the app. Defaults describe "nothing known yet", never fake activity. */
  let S = {
    phase: 'idle', status: '', hint: '', ask: '', askLive: false, reply: '', speakReveal: true,
    target: null, actions: [], labels: {}, tab: 'command', page: null, lowPower: false, warn: false
  };
  const U = { typing: false, open: -1, revealed: -1, revealTimer: 0, driven: false, paused: false, level: 0,
    layout: { fold: 'flat', hingeTop: 0, hingeBottom: 0, insetTop: 0, insetBottom: 0 }, fullH: 0 };

  const $ = (id) => document.getElementById(id);
  const stage = $('stage'), cv = $('cv');
  let gl = $('gl');

  function post(msg) {
    // The app injects JarvisBridge either as an origin-restricted message port (postMessage) or, on old WebViews,
    // as a JavaScript interface (post). Both accept one JSON string.
    try {
      const B = window.JarvisBridge, s = JSON.stringify(msg);
      if (B && B.postMessage) B.postMessage(s); else if (B && B.post) B.post(s);
    } catch (e) { /* app gone */ }
  }

  // ---------------------------------------------------------------------------------------------- geometry
  let geo = null;
  function computeGeo() {
    const vw = window.innerWidth || DW, vh = window.innerHeight || 1006, L = U.layout;
    let mode = 'normal';
    if (L.fold === 'half' && L.hingeTop > 200 && vh - L.hingeBottom > 285) mode = 'tabletop';
    else if (vh * DW / vw < 925 || vh < 700) mode = 'compact';
    const s = mode === 'compact' ? 1 : vw / DW;
    const W = mode === 'compact' ? vw : DW, H = vh / s;
    if (Math.abs(W - (geo ? geo.W : 0)) > 1) U.fullH = 0;
    U.fullH = Math.max(U.fullH, H);
    const kb = U.typing && (mode === 'compact' || U.fullH - H > 120);           // soft keyboard open
    const g = { mode, s, W, H, kb, insetTop: L.insetTop / s, insetBottom: L.insetBottom / s };
    if (mode === 'compact') {
      const top = g.insetTop + (H > 520 ? 44 : 4);
      const radius = Math.max(23, Math.min(W * 0.32, (H - top - g.insetBottom - 254) / 2.35));
      Object.assign(g, { cx: W / 2, cy: top + radius * 1.12, scale: radius / 138, otherY: top + 36, otherScale: 0.2,
        panelTop: top + radius * 2.32, mindH: H, arcShift: 0, rowsTop: g.insetTop + 112 });
    } else if (mode === 'tabletop') {
      const top = L.hingeTop / s, bottom = L.hingeBottom / s, sc = Math.max(0.35, Math.min(0.85, (top - 120) / (2 * 138 * 1.1)));
      Object.assign(g, { cx: W / 2, cy: Math.max(80, top / 2 + 18), scale: sc, otherY: Math.max(80, top / 2 + 18), otherScale: sc * 0.62,
        panelTop: bottom + 14, mindH: Math.min(H, top + 20), arcShift: bottom + 56 - 330, rowsTop: bottom + 56, hinge: [top, bottom] });
    } else {
      const panelTop = Math.max(604, Math.min(626, H - 320));
      Object.assign(g, { cx: 206, cy: 342, scale: 1, otherY: 160, otherScale: 0.46, panelTop, mindH: Math.min(H, 640), arcShift: 0, rowsTop: 330 });
    }
    return g;
  }

  function applyGeo() {
    const g = geo = computeGeo();
    document.body.classList.toggle('compact', g.mode === 'compact');
    document.body.classList.toggle('tabletop', g.mode === 'tabletop');
    stage.style.width = g.W + 'px'; stage.style.height = g.H + 'px';
    stage.style.transform = g.s === 1 ? '' : 'scale(' + g.s + ')';
    gl.style.width = g.W + 'px'; gl.style.height = g.mindH + 'px';
    cv.style.width = g.W + 'px'; cv.style.height = g.H + 'px';
    $('top').style.top = Math.max(44, g.insetTop + 10) + 'px';
    const nav = $('nav'), compact = g.mode === 'compact';
    const navH = (compact ? 58 : 68) + Math.max(compact ? 4 : 20, g.insetBottom);
    nav.style.height = navH + 'px'; nav.hidden = g.kb;
    document.body.classList.toggle('small', g.H <= 520);
    document.body.classList.toggle('typing', U.typing);
    if (compact) $('top').style.top = (g.insetTop + 10) + 'px';
    const panel = $('panel');
    panel.style.top = (g.kb ? Math.max(g.insetTop + 6, g.H - 225) : g.panelTop) + 'px';
    panel.style.bottom = (g.kb ? 8 : navH + 5) + 'px';
    const flex = g.mode === 'tabletop';
    $('back').style.top = (compact ? g.insetTop + 6 : flex ? g.rowsTop - 112 : 214) + 'px';
    $('title').style.top = (compact ? g.insetTop + 14 : flex ? g.rowsTop - 64 : 266) + 'px';
    $('pageNote').style.top = (compact ? g.insetTop + 60 : flex ? g.rowsTop - 26 : 306) + 'px';
    $('categories').style.top = (g.rowsTop - 52) + 'px';
    $('rows').style.top = g.rowsTop + 'px';
    $('rows').style.bottom = (navH + 6) + 'px';
    if (eng) eng.resize();
    placeCore(); layoutRows();
  }

  // ---------------------------------------------------------------------------------------------- DOM
  const labelEls = SLOTS.map((slot) => {
    const b = document.createElement('button');
    b.type = 'button'; b.className = 'label';
    const n = document.createElement('span'); n.className = 'n';
    const m = document.createElement('span'); m.className = 'm';
    b.append(n, m);
    b.style.left = (slot.s === 'l' ? 20 : 262) + 'px'; b.style.top = slot.y + 'px'; b.style.textAlign = slot.s === 'l' ? 'left' : 'right';
    b.addEventListener('click', () => post({ type: 'label', id: slot.id }));
    $('labels').appendChild(b);
    return { b, n, m };
  });

  const home = () => S.tab === 'command';

  function placeCore() {
    if (!geo) return;
    const h = home(), d = (h ? 230 * geo.scale : 112 * geo.otherScale / 0.46), y = h ? geo.cy : geo.otherY;
    const c = $('core');
    c.style.left = (geo.cx - d / 2) + 'px'; c.style.top = (y - d / 2) + 'px'; c.style.width = d + 'px'; c.style.height = d + 'px';
    c.hidden = !h && geo.mode === 'compact';
    c.setAttribute('aria-label', S.phase === 'idle' || S.phase === 'notice' || S.phase === 'success' || S.phase === 'error' ? 'לחץ כדי לדבר' : 'עצירה');
  }

  function renderLabels() {
    const busy = !!S.target;
    SLOTS.forEach((slot, i) => {
      const L = S.labels[slot.id], el = labelEls[i];
      if (!L) { el.b.hidden = true; return; }
      el.b.hidden = false;
      const hot = S.target === slot.id;
      el.n.textContent = ui(L.name || ''); el.m.textContent = ui(L.meta || '');
      el.b.style.color = hot ? '#ffffff' : '#d3ecfb';
      el.m.style.color = hot ? '#8fecff' : (L.attention ? '#ffcf9f' : '#9cbdd6');
      el.b.style.opacity = busy && !hot ? 0.62 : 1;
      el.b.setAttribute('aria-label', (L.name || '') + ', ' + (L.meta || ''));
    });
  }

  const hebrew = {
    'Standing by': 'מוכן', 'Touch the core to speak': 'לחץ במרכז כדי לדבר',
    'Listening': 'מקשיב', 'Touch again to stop': 'לחץ שוב לעצירה',
    'Speaking': 'מדבר', 'Touch to interrupt': 'לחץ לעצירה', 'Thinking': 'חושב',
    'Done': 'בוצע', 'Problem': 'שגיאה', 'Working on it': 'מבצע', 'New message': 'הודעה חדשה',
    'Desktop': 'מחשב', 'Glasses': 'משקפיים', 'Vision': 'מצלמה', 'Calendar': 'יומן',
    'Memory': 'זיכרון', 'Reminders': 'תזכורות', 'Displays': 'מסכים', 'Notifications': 'התראות',
    'Access needed': 'נדרשת הרשאה', 'None set': 'אין תזכורות', 'PC offline': 'המחשב מנותק',
    'Glasses camera': 'משקפיים', 'Phone camera': 'טלפון', 'Offline': 'מנותק', 'Connected': 'מחובר',
    'Not connected': 'לא מחובר', 'Needs your approval': 'נדרש אישור', 'Cancelled': 'בוטל', 'Nothing was done': 'הפעולה לא בוצעה', 'Not paired': 'לא מצומד', 'Unavailable in Test': 'בגרסת Full בלבד',
    'I didn’t catch that': 'נסה שוב', 'Settings': 'הגדרות', 'Workspace': 'מחשב וכלים', 'Conversations': 'שיחות'
  };
  const ui = (s) => Object.prototype.hasOwnProperty.call(hebrew, s) ? hebrew[s] : s;
  let timerUntil = 0, timerTick;
  function countdown() {
    clearTimeout(timerTick);
    const n = Math.max(0, Math.ceil((timerUntil - performance.now()) / 1000));
    const button = $('timerBtn');
    const digits = (v) => String(v).padStart(2,'0');
    const clock = (n >= 3600 ? digits(Math.floor(n / 3600)) + ':' : '') + digits(Math.floor(n/60)%60) + ':' + digits(n%60);
    button.textContent = n ? clock : 'טיימר';
    button.setAttribute('aria-label', n ? 'הזמן שנותר בטיימר ' + clock : 'טיימר');
    button.classList.toggle('running', n > 0);
    if (n && !U.paused) timerTick = setTimeout(countdown, 500);
  }
  // The camera strip: what the picture, album or show is doing, its own buttons and the seconds left to answer.
  let cameraUntil = 0, cameraTick;
  function cameraCountdown() {
    clearTimeout(cameraTick);
    const n = Math.max(0, Math.ceil((cameraUntil - performance.now()) / 1000));
    $('cameraTime').textContent = n ? n + ' שנ׳' : '';
    if (n && !U.paused) cameraTick = setTimeout(cameraCountdown, 500);
  }
  function renderCamera() {
    const c = S.camera, box = $('camera'), confirming = (S.actions || []).some(a => a.id === 'confirm.yes');
    box.hidden = !c || confirming || U.typing;
    const line = c ? c.text : '';
    if ($('cameraText').textContent !== line) $('cameraText').textContent = line;
    const acts = $('cameraActs');
    acts.replaceChildren();
    ((c && c.actions) || []).forEach((a) => {
      const b = document.createElement('button');
      b.type = 'button'; b.className = 'act' + (a.danger ? ' danger' : ''); b.textContent = a.label;
      b.addEventListener('click', () => post({ type: 'action', id: a.id }));
      acts.appendChild(b);
    });
  }
  $('photoBtn').addEventListener('click', () => post({type:'action',id:'photo.shoot'}));
  $('dailyBtn').addEventListener('click', () => post({type:'tab',tab:'daily'}));
  $('videoBtn').addEventListener('click', () => post({type:'action',id:'daily.video'}));
  $('timerBtn').addEventListener('click', () => post({type:'action',id:'timer.open'}));
  $('claudeBtn').addEventListener('click', () => post({type:'action',id:'claude.menu'}));
  function renderPanel() {
    const st = STATUS[S.phase] || STATUS.idle;
    const status = $('status');
    status.textContent = ui(S.status || st[0]);
    const confirming = (S.actions || []).some(a => a.id === 'confirm.yes');
    $('quick').hidden = confirming || U.typing || ['thinking','executing','listening'].includes(S.phase) ||
      !!(S.camera && (S.camera.actions || []).length > 4);      // a picture that waits for a choice needs the room
    $('typeBtn').hidden = confirming;
    status.classList.toggle('warn', S.phase === 'error' || !!S.warn);
    $('hint').textContent = ui(S.hint != null && S.hint !== '' ? S.hint : st[1]);
    const askEl = $('askText');
    askEl.textContent = S.ask || '';
    askEl.classList.toggle('live', S.phase === 'listening' || !!S.askLive);
    renderReply();
    const acts = $('actions');
    acts.replaceChildren();
    (S.actions || []).forEach((a) => {
      const b = document.createElement('button');
      b.type = 'button'; b.className = 'act' + (a.danger ? ' danger' : ''); b.textContent = a.label;
      b.addEventListener('click', () => post({ type: 'action', id: a.id }));
      acts.appendChild(b);
    });
    acts.hidden = !(S.actions && S.actions.length);
    renderCamera();
    placeCore();
  }

  // Reply text: revealed word by word while speaking (driven by the TTS engine when it reports word ranges).
  let lastReply = null;
  function renderReply() {
    const el = $('replyText'), text = S.reply || '';
    if (text !== lastReply) {
      lastReply = text; U.driven = false; clearInterval(U.revealTimer);
      U.revealed = S.phase === 'speaking' && S.speakReveal ? 0 : -1;
      if (U.revealed === 0) {
        U.revealTimer = setInterval(() => {
          if (U.driven) return;
          U.revealed++; showReply();
          if (U.revealed >= words().length) { clearInterval(U.revealTimer); }
        }, 210);
      }
    }
    if (S.phase !== 'speaking' && U.revealed >= 0) { U.revealed = -1; clearInterval(U.revealTimer); }
    showReply();
    function words() { return text.split(/\s+/).filter(Boolean); }
    function showReply() {
      const w = words();
      el.textContent = U.revealed < 0 ? text : w.slice(0, Math.max(1, U.revealed)).join(' ');
    }
  }

  // ------------------------------------------------------------------------------------------- list pages
  let rowMarks = [];          // {y, hot} in stage units, consumed by the orbit drawing
  const groups = [
    ['הכול', null], ['משקפיים', ['lensConnect','daily.still','daily.frame','daily.collect','daily.albums','daily.shutter','daily.video','daily.battery','daily.colour','daily.sample','daily.compare','daily.photo','daily.scan']],
    ['קניות', ['shopping','daily.scan','daily.phone','daily.price','daily.products']],
    ['זיכרון', ['daily.journal','daily.note','daily.photo','daily.albums']], ['תסריט', ['daily.edit','daily.first','daily.again']],
    ['טלפון', ['daily.follow','timer.open','claude.menu']]
  ];
  let category = 0;
  function renderCategories() {
    const bar = $('categories');
    if (!bar.children.length) groups.forEach(([title], i) => {
      const b = document.createElement('button');
      b.type = 'button'; b.textContent = title;
      b.addEventListener('click', () => { category = i; $('rows').scrollTop = 0; renderPage(); });
      bar.appendChild(b);
    });
    Array.from(bar.children).forEach((b,i) => b.setAttribute('aria-pressed', i === category ? 'true' : 'false'));
  }
  function renderPage() {
    const p = S.page, h = home();
    $('labels').hidden = !h || (geo && geo.mode !== 'normal');
    $('panel').hidden = !h;
    document.body.classList.toggle('subpage', !h);
    const daily = !h && p && p.id === 'daily';
    document.body.classList.toggle('daily', !!daily);
    $('categories').hidden = !daily;
    if (!daily) category = 0;
    if (daily) renderCategories();
    $('page').hidden = h || !p;
    document.querySelectorAll('#nav button').forEach((b) => b.setAttribute('aria-current', b.dataset.tab === (p && p.tabOf || S.tab) ? 'page' : 'false'));
    if (h || !p) { rowMarks = []; return; }
    $('title').textContent = ui(p.title || '');
    if (geo) $('title').style.top = (geo.mode === 'compact' ? geo.insetTop + 14 : daily ? geo.rowsTop - 110 : geo.rowsTop - 64) + 'px';
    $('back').hidden = !p.back;
    $('pageNote').textContent = p.note || '';
    $('pageNote').hidden = daily || !p.note;
    const rows = $('rows');
    const keepScroll = rows.dataset.page === p.id ? rows.scrollTop : 0;
    rows.dataset.page = p.id || '';
    rows.replaceChildren();
    if (!p.rows || !p.rows.length) {
      const e = document.createElement('div'); e.className = 'empty'; e.textContent = p.empty || 'Nothing here yet.';
      rows.appendChild(e);
    }
    (p.rows || []).forEach((r, i) => {
      if (daily && category && !groups[category][1].includes(r.id)) return;
      const wrap = document.createElement('div');
      const isSw = r.kind === 'switch', open = U.open === i && !isSw && !!(r.detail || (r.acts && r.acts.length));
      wrap.className = 'row' + (isSw ? ' sw' : '') + (isSw && r.on ? ' on' : '') + (open ? ' open' : '');
      const b = document.createElement('button');
      b.type = 'button'; b.className = 'main';
      const n = document.createElement('span'); n.className = 'n'; n.dir = 'auto'; n.textContent = r.name || '';
      const m = document.createElement('span'); m.className = 'm'; m.dir = 'auto'; m.textContent = open && r.detail ? r.detail : (r.line || '');
      if (r.attention) m.style.color = '#ffcf9f';
      if (isSw) {
        b.setAttribute('role', 'switch'); b.setAttribute('aria-checked', r.on ? 'true' : 'false');
        const t = document.createElement('span'); t.className = 'txt'; t.append(n, m);
        const ring = document.createElement('span'); ring.className = 'knobRing'; ring.setAttribute('aria-hidden', 'true');
        const k = document.createElement('span'); k.className = 'knob'; ring.appendChild(k);
        b.append(t, ring);
        b.addEventListener('click', () => post({ type: 'switch', page: p.id, id: r.id, on: !r.on }));
      } else {
        b.append(n, m);
        b.setAttribute('aria-expanded', open ? 'true' : 'false');
        b.addEventListener('click', () => {
          if (r.link) { post({ type: 'row', page: p.id, id: r.id }); return; }
          U.open = U.open === i ? -1 : i; renderPage();
        });
      }
      wrap.appendChild(b);
      if (open && r.acts && r.acts.length) {
        const acts = document.createElement('div'); acts.className = 'acts';
        r.acts.forEach((a) => {
          const ab = document.createElement('button'); ab.type = 'button'; ab.className = 'act' + (a.danger ? ' danger' : '');
          ab.textContent = a.label;
          ab.addEventListener('click', () => post({ type: 'rowAction', page: p.id, row: r.id, id: a.id }));
          acts.appendChild(ab);
        });
        wrap.appendChild(acts);
      }
      rows.appendChild(wrap);
    });
    rows.scrollTop = keepScroll;
    layoutRows();
  }

  function layoutRows() {
    const rows = $('rows');
    if (!geo || rows.offsetParent === null || geo.mode === 'compact' || S.tab === 'daily') { rowMarks = []; return; }
    const top = geo.rowsTop, marks = [], st = rows.scrollTop, p = S.page;
    Array.from(rows.children).forEach((el, i) => {
      if (!el.classList.contains('row')) return;
      const y = top + el.offsetTop - st + 14 + 14;               // the design's dot sits 14px into the row
      const x = arcX0(y - geo.arcShift);
      el.firstChild.style.marginLeft = Math.round(x + 24) + 'px';
      const acts = el.querySelector('.acts'); if (acts) acts.style.marginLeft = Math.round(x + 24) + 'px';
      el.firstChild.style.width = 'calc(100% - ' + Math.round(x + 24) + 'px)';
      const r = p && p.rows && p.rows[i];
      if (y > top - 10 && y < geo.H - 90) marks.push({ y, x, sw: !!(r && r.kind === 'switch'), hot: r ? (r.kind === 'switch' ? !!r.on : U.open === i) : false });
    });
    rowMarks = marks;
  }
  $('rows').addEventListener('scroll', () => requestAnimationFrame(layoutRows), { passive: true });

  // ---------------------------------------------------------------------------------------------- input
  $('core').addEventListener('click', () => post({ type: 'core' }));
  $('typeBtn').addEventListener('click', () => setTyping(!U.typing));
  function setTyping(on) {
    U.typing = on;
    $('askForm').hidden = !on;
    $('typeBtn').setAttribute('aria-pressed', on ? 'true' : 'false');
    if (on) setTimeout(() => $('ask').focus(), 30); else $('ask').blur();
    applyGeo(); renderPanel();
    post({ type: 'typing', on });
  }
  $('askForm').addEventListener('submit', (e) => {
    e.preventDefault();
    const v = $('ask').value.trim();
    if (!v) return;
    $('ask').value = '';
    setTyping(false);
    post({ type: 'send', text: v });
  });
  $('back').addEventListener('click', () => { U.open = -1; post({ type: 'back' }); });
  document.querySelectorAll('#nav button').forEach((b) => b.addEventListener('click', () => {
    U.open = -1; if (U.typing) setTyping(false); post({ type: 'tab', tab: b.dataset.tab });
  }));
  window.addEventListener('resize', () => { applyGeo(); renderPage(); });

  // --------------------------------------------------------------------------------------------- engine
  class Engine {
    constructor() {
      this.fires = Array.from({ length: 6 }, () => ({ n: [0, 0, 1], age: 9, seed: 0 })); this.nf = 0; this.next = 0.4;
      this.t = 0; this.spin = 2; this.mind = null; this.noGpu = false; this.okFlash = 0; this.lastPhase = 'idle';
      let s = 7;
      const rnd = () => (s = (s * 16807) % 2147483647) / 2147483647;
      const sprite = (rgb) => {
        const k = document.createElement('canvas'); k.width = k.height = 128;
        const x = k.getContext('2d'), gr = x.createRadialGradient(64, 64, 0, 64, 64, 64);
        gr.addColorStop(0, 'rgba(' + rgb + ',1)'); gr.addColorStop(0.12, 'rgba(' + rgb + ',.62)');
        gr.addColorStop(0.35, 'rgba(' + rgb + ',.18)'); gr.addColorStop(0.7, 'rgba(' + rgb + ',.04)'); gr.addColorStop(1, 'rgba(' + rgb + ',0)');
        x.fillStyle = gr; x.fillRect(0, 0, 128, 128); return k;
      };
      this.sp = { w: sprite('236,249,255'), c: sprite('80,214,255'), b: sprite('38,112,255'), v: sprite('142,116,255'), a: sprite('255,170,110') };
      this.dustSeed = Array.from({ length: 46 }, () => [rnd(), rnd(), rnd(), rnd()]);
      this.shards = Array.from({ length: 11 }, () => ({ a: rnd() * TAU, r: 1.12 + rnd() * 0.62, tilt: rnd() * TAU, w: (0.05 + rnd() * 0.09), z: 1.8 + rnd() * 3.4, s: rnd() * 9 }));
      this.k = { home: 1, sel: SLOTS.map(() => 0), speed: 1 };
      MODES.forEach((m) => { this.k[m] = 0; });
      this.pos = { x: geo.cx, y: geo.cy, s: geo.scale };
      this.g = cv.getContext('2d');
      this.resize();
    }
    resize() {
      const dpr = S.lowPower ? 2 : Math.max(2, Math.min(2.5, (window.devicePixelRatio || 1) * geo.s));
      this.dpr = dpr; cv.width = Math.round(geo.W * dpr); cv.height = Math.round(geo.H * dpr);
      this.dust = this.dustSeed.map((d) => [d[0] * geo.W, d[1], d[2], d[3]]);
      if (this.mind) {           // a canvas whose WebGL context was released cannot be reused: swap in a fresh one
        this.mind.free(); this.mind = null;
        const fresh = gl.cloneNode(false); gl.replaceWith(fresh); gl = fresh;
      }
      this.noGpu = false; this.mindSize = [geo.W, geo.mindH];
    }
    ignite() {
      if (this.mind || this.noGpu) return;
      try { this.mind = new Mind(gl, this.mindSize[0], this.mindSize[1], S.lowPower ? 1.25 : 1.75); } catch (e) { this.noGpu = true; }
    }
    tune(dt) {
      this.pace = lerp(this.pace ?? 0.016, dt, 0.06); this.seen = (this.seen || 0) + 1;
      if (this.mind && this.seen > (this.pace > 0.04 ? 8 : 50) && this.pace > 0.023 && this.mind.scale > 0.7) { this.mind.resize(Math.max(0.7, this.mind.scale * (this.pace > 0.04 ? 0.6 : 0.8))); this.seen = 0; }
    }
    impulse(dir) {
      const z = 0.25 + 0.7 * Math.random(), a = Math.random() * TAU, r = Math.sqrt(1 - z * z);
      const n = dir || [Math.cos(a) * r, Math.sin(a) * r, z];
      this.fires[this.nf++ % 6] = { n, age: -0.22, seed: Math.random() * 99 };
    }
    dot(x, y, r, col, a) { this.g.globalAlpha = Math.max(0, Math.min(1, a)); this.g.drawImage(this.sp[col], x - r, y - r, r * 2, r * 2); }
    line(pts, col, w, a) {
      const g = this.g; g.globalAlpha = Math.max(0, Math.min(1, a)); g.strokeStyle = col; g.lineWidth = w;
      g.beginPath(); pts.forEach((p, i) => (i ? g.lineTo(p[0], p[1]) : g.moveTo(p[0], p[1]))); g.stroke();
    }
    bolt(x0, y0, x1, y1, seed, a, w) {
      const len = Math.hypot(x1 - x0, y1 - y0), N = Math.max(6, Math.round(len / 5)), nx = -(y1 - y0) / len, ny = (x1 - x0) / len, pts = [], f = Math.floor(this.t * 22);
      const h = (n) => { const v = Math.sin(n * 91.7 + seed * 13.1 + f * 0.37) * 43758.5; return v - Math.floor(v) - 0.5; };
      for (let i = 0; i <= N; i++) {
        const q = i / N, env = Math.sin(q * Math.PI), off = env * (len * 0.13 * Math.sin(q * 5 + seed) + len * 0.05 * Math.sin(q * 17 + seed * 3 + this.t * 6) + 5 * h(i));
        pts.push([x0 + (x1 - x0) * q + nx * off, y0 + (y1 - y0) * q + ny * off]);
      }
      this.line(pts, '#1f6dff', w * 5, a * 0.16); this.line(pts, '#58c8ff', w * 2, a * 0.4); this.line(pts, '#f0fbff', w * 0.8, a);
      return pts;
    }
    crystal(x, y, r, spin, seed, light) {
      const g = this.g, c = Math.cos(spin), s = Math.sin(spin), k = Math.cos(seed + spin * 0.6), l = Math.sin(seed + spin * 0.6);
      const V = [[1, 0, 0], [-1, 0, 0], [0, 1.3, 0], [0, -1.3, 0], [0, 0, 1], [0, 0, -1]].map(([a, b, d]) => { const X = a * c + d * s, Z = -a * s + d * c; return [X * k - b * l, X * l + b * k, Z]; });
      const F = [[0, 2, 4], [2, 1, 4], [1, 3, 4], [3, 0, 4], [2, 0, 5], [1, 2, 5], [3, 1, 5], [0, 3, 5]];
      g.globalCompositeOperation = 'source-over'; g.lineWidth = 0.5;
      for (const f of F) {
        const [A, B, C] = f.map((i) => V[i]), n = [(B[1] - A[1]) * (C[2] - A[2]) - (B[2] - A[2]) * (C[1] - A[1]), (B[2] - A[2]) * (C[0] - A[0]) - (B[0] - A[0]) * (C[2] - A[2]), (B[0] - A[0]) * (C[1] - A[1]) - (B[1] - A[1]) * (C[0] - A[0])];
        if (n[2] <= 0) continue;
        const m = Math.hypot(n[0], n[1], n[2]), d = Math.max(0, (n[0] * -0.5 + n[1] * -0.62 + n[2] * 0.6) / m), e = Math.min(1, 0.08 + d * d * 1.05 + light * 0.25);
        g.globalAlpha = 0.94; g.fillStyle = 'rgb(' + Math.round(lerp(4, 205, e)) + ',' + Math.round(lerp(34, 247, e)) + ',' + Math.round(lerp(92, 255, Math.sqrt(e))) + ')';
        g.beginPath(); g.moveTo(x + A[0] * r, y + A[1] * r); g.lineTo(x + B[0] * r, y + B[1] * r); g.lineTo(x + C[0] * r, y + C[1] * r); g.closePath(); g.fill();
        g.globalAlpha = 0.6; g.strokeStyle = '#9fe6ff'; g.stroke();
      }
      g.globalCompositeOperation = 'lighter';
    }
    draw(dt, skip) {
      const k = this.k, g = this.g, h = home(), e = 1 - Math.pow(0.02, dt), phase = S.phase;
      if (phase !== this.lastPhase) {
        if (phase === 'success') { this.okFlash = 1; for (let i = 0; i < 3; i++) this.impulse(); }
        this.lastPhase = phase;
      }
      this.okFlash = Math.max(0, this.okFlash - dt * 0.9);
      for (const m of MODES) k[m] = lerp(k[m], phase === m ? 1 : 0, e);
      k.home = lerp(k.home, h ? 1 : 0, e);
      const ti = SLOTS.findIndex((sl) => sl.id === S.target);
      k.sel.forEach((v, i) => { k.sel[i] = lerp(v, ti === i ? 1 : 0, e); });
      k.speed = lerp(k.speed, phase === 'thinking' ? 5.5 : phase === 'executing' ? 2.2 : phase === 'listening' ? 1.5 : phase === 'error' ? 0.55 : 1, e);
      const P = this.pos;
      P.x = lerp(P.x, geo.cx, e); P.y = lerp(P.y, h ? geo.cy : geo.otherY, e); P.s = lerp(P.s, h ? geo.scale : geo.otherScale, e);
      this.t += dt; this.spin += dt * k.speed;
      const t = this.t, sp = this.spin;
      // speech envelope: syllables inside phrases; while listening, the real microphone level when the recogniser reports it
      const mic = Math.min(1, U.level);
      const amp = k.speaking * (0.25 + 0.75 * Math.abs(Math.sin(t * 7.3) * Math.sin(t * 3.1 + 1))) + k.listening * (0.12 + 0.5 * mic);

      this.next -= dt;
      for (const f of this.fires) f.age += dt;
      if (this.next <= 0) { this.impulse(); this.next = (phase === 'thinking' ? 0.2 : phase === 'speaking' ? 0.45 : phase === 'executing' ? 0.5 : phase === 'error' ? 2.4 : 1.3) * (0.6 + Math.random() * 0.8); }
      if (skip) return;
      this.ignite();
      const R = 138 * P.s * (1 + 0.012 * Math.sin(t * 0.9) - 0.03 * k.listening);
      const W = geo.W, H = geo.H, labelsOn = geo.mode === 'normal';

      g.setTransform(this.dpr, 0, 0, this.dpr, 0, 0);
      g.globalCompositeOperation = 'source-over'; g.globalAlpha = 1; g.clearRect(0, 0, W, H);
      g.globalCompositeOperation = 'lighter'; g.lineCap = 'round'; g.lineJoin = 'round';

      // atmosphere
      const dTop = H * 0.556, dSpan = H * 0.378;
      for (const d of this.dust) {
        const y = (d[1] * dSpan - t * (2 + d[2] * 4) + dSpan * 100) % dSpan + dTop;
        this.dot(d[0] + 6 * Math.sin(t * 0.2 + d[3] * 9), y, 1.5 + d[2] * 2.5, 'c', (0.1 + 0.25 * d[3]) * (0.6 + 0.4 * Math.sin(t + d[3] * 20)));
      }
      if (this.mind) {
        this.mind.render({ x: P.x, y: P.y, r: R, t: t + sp * 0.35, spin: sp, amp, k: [k.listening, k.thinking, k.speaking, k.executing],
          fire: this.fires.map((f) => [...f.n, f.age < 0 ? 9 : f.age]), warn: k.error, ok: Math.max(k.success * 0.6, this.okFlash) });
      } else { this.dot(P.x, P.y, R * 1.5, k.error > 0.5 ? 'a' : 'b', 0.9); this.dot(P.x, P.y, R * 0.7, 'c', 0.8); this.dot(P.x, P.y, R * 0.3, 'w', 1); }

      // an impulse leaves the nucleus as a bolt, then its region of the sphere ignites
      for (const f of this.fires) {
        const life = f.age + 0.22; if (life > 0.62) continue;
        const reach = Math.min(1, life / 0.22), a = life < 0.22 ? 0.9 : (1 - (life - 0.22) / 0.4) * (0.55 + 0.45 * Math.sin(life * 90));
        const ex = P.x + f.n[0] * R * 0.97 * reach, ey = P.y + f.n[1] * R * 0.97 * reach, q = 9 * P.s / Math.max(0.2, Math.hypot(f.n[0], f.n[1]) * R * reach);
        if (Math.hypot(ex - P.x, ey - P.y) < 14) continue;
        const pts = this.bolt(P.x + (ex - P.x) * Math.min(0.5, q), P.y + (ey - P.y) * Math.min(0.5, q), ex, ey, f.seed, Math.max(0, a), 1.1 * (0.5 + P.s / 2));
        const m = pts[Math.floor(pts.length * 0.55)], b = Math.atan2(ey - P.y, ex - P.x) + (f.seed % 2 > 1 ? 0.7 : -0.7), bl = R * 0.36 * reach;
        this.bolt(m[0], m[1], m[0] + Math.cos(b) * bl, m[1] + Math.sin(b) * bl, f.seed + 5, Math.max(0, a) * 0.6, 0.7);
        this.dot(ex, ey, 16 * P.s, 'c', Math.max(0, a)); this.dot(ex, ey, 7 * P.s, 'w', Math.max(0, a));
      }

      // success: a clean ring leaves the core once
      if (this.okFlash > 0.01) {
        for (let n = 0; n < 2; n++) {
          const f = Math.min(1, (1 - this.okFlash) * 1.15 + n * 0.18);
          g.globalAlpha = Math.max(0, this.okFlash * (1 - f) * 0.9); g.strokeStyle = '#d6f7ff'; g.lineWidth = 1.4 - n * 0.5;
          g.beginPath(); g.arc(P.x, P.y, R * (1.02 + f * 0.55), 0, TAU); g.stroke();
        }
      }

      // loose crystals drifting round the field
      for (const c of this.shards) {
        const a = c.a + sp * c.w, x = P.x + Math.cos(a) * R * c.r * 1.12, y = P.y + Math.sin(a) * R * c.r * 0.78 + 10 * Math.sin(a * 2 + c.tilt) * P.s, z = 0.5 + 0.5 * Math.sin(a + c.tilt);
        const near = (v, a2, b2) => Math.max(0, Math.min(1, (v - a2) / 16 + 1, (b2 - v) / 16 + 1));
        const hide = labelsOn ? k.home * near(Math.abs(x - 206), 76, 400) * Math.max(near(y, 96, 240), near(y, 450, 590)) : 0, u = (0.55 + 0.6 * z) * (0.4 + 0.6 * P.s / Math.max(0.46, geo.scale)) * (1 - hide);
        if (u < 0.05) continue;
        this.dot(x, y, c.z * 3 * u, 'b', 0.35); this.crystal(x, y, c.z * u, t * (0.3 + c.w * 3) + c.s, c.s, 0);
      }

      // each information crystal rides the edge of the mind beside its label; thinking sets them loose
      const info = SLOTS.map((L, i) => {
        const a = L.at * Math.PI / 180 + (0.07 + 0.13 * k.thinking) * Math.sin(t * (0.45 + 0.9 * k.thinking) + i * 2.1), r = R * (1.03 + 0.025 * Math.sin(t * 0.7 + i * 1.3) + 0.1 * k.thinking * Math.sin(t * 1.9 + i));
        return [P.x + Math.cos(a) * r, P.y + Math.sin(a) * r, Math.sin(t * 0.6 + i)];
      });
      SLOTS.forEach((L, i) => {
        if (!S.labels[L.id]) return;
        const q = info[i], hot = k.sel[i], busy = Math.max(k.executing, k.notice, ...k.sel);
        const a = labelsOn ? k.home * lerp(0.62, hot > 0.02 ? lerp(0.3, 1, hot) : 0.26, busy) * (1 - 0.4 * k.thinking) : 0;
        const z = (q[2] + 1) / 2, col = hot > 0.3 ? '#d6f7ff' : '#6fdcff';
        const cr = (6.2 + 1.6 * z + 2.4 * hot) * (0.35 + 0.65 * P.s);
        this.dot(q[0], q[1], cr * (2.4 + hot), 'c', 0.5 + 0.4 * hot);
        if (a < 0.01) { this.crystal(q[0], q[1], cr, t * 0.5 + i, i * 1.7, hot); return; }
        const tip = [L.x1, L.ly];
        this.line([q, tip, [L.x0, L.ly]], col, 0.8 + hot * 0.6, a);
        this.dot(tip[0], tip[1], 4, 'w', a);
        const prog = S.labels[L.id].progress;
        if (typeof prog === 'number' && prog >= 0 && prog <= 1) this.line([[L.x0, L.ly], [lerp(L.x0, L.x1, prog), L.ly]], '#8fe8ff', 2.4, k.home * 0.9);
        const cir = (r, al) => { g.globalAlpha = Math.max(0, al); g.strokeStyle = col; g.lineWidth = 1; g.beginPath(); g.arc(q[0], q[1], r, 0, TAU); g.stroke(); };
        if (k.notice * hot > 0.02) for (let n = 0; n < 3; n++) { const f = (t * 0.7 + n / 3) % 1; cir(7 + f * 30, k.notice * hot * (1 - f) * 0.9); }
        if (k.executing * hot > 0.02) {
          const path = [[P.x, P.y], q, tip, [L.x0, L.ly]], len = path.slice(1).map((p, n) => Math.hypot(p[0] - path[n][0], p[1] - path[n][1])), sum = len.reduce((x, y) => x + y, 0);
          this.bolt(P.x, P.y, q[0], q[1], 3, k.executing * hot, 1.5); this.bolt(P.x, P.y, q[0], q[1], 8, k.executing * hot * 0.55, 0.9);
          for (let n = 0; n < 10; n++) {
            let d = ((t * 0.75 + n / 16) % 1) * sum, m = 0; while (m < 2 && d > len[m]) d -= len[m++];
            const f = Math.min(1, d / len[m]); this.dot(lerp(path[m][0], path[m + 1][0], f), lerp(path[m][1], path[m + 1][1], f), n % 4 ? 5 : 10, 'w', k.executing * hot);
          }
        }
        this.crystal(q[0], q[1], cr, t * (0.5 + hot) + i, i * 1.7, hot);
      });

      // other sections: entries strung along one great orbit
      const o2 = 1 - k.home;
      if (o2 > 0.02 && geo.mode !== 'compact') {
        const pts = [], y0 = geo.rowsTop - 80, y1 = H - 94;
        for (let y = y0; y <= y1; y += 8) pts.push([arcX0(y - geo.arcShift), y]);
        this.line(pts, '#5fdcff', 0.9, o2 * 0.55);
        for (const mk of rowMarks) {
          const x = mk.x, y = mk.y;
          if (mk.hot && !mk.sw) { g.globalAlpha = o2 * 0.4; g.strokeStyle = '#8fe8ff'; g.lineWidth = 0.8; g.beginPath(); g.moveTo(P.x, P.y); g.bezierCurveTo(P.x - 90, P.y + 60, x - 14, y - 70, x, y); g.stroke(); }
          this.dot(x, y, mk.hot ? 13 : 7, 'c', o2); this.dot(x, y, mk.hot ? 6 : 3, 'w', o2);
          if (mk.hot) { g.globalAlpha = o2 * 0.7; g.strokeStyle = '#8fe8ff'; g.lineWidth = 0.9; g.beginPath(); g.arc(x, y, 8, 0, TAU); g.stroke(); }
        }
        for (let n = 0; n < 3; n++) { const y = y0 + ((t * 0.05 + n / 3) % 1) * (y1 - y0); this.dot(arcX0(y - geo.arcShift), y, 5, 'w', o2 * 0.8); }
      }
      g.globalAlpha = 1;
    }
  }

  // ----------------------------------------------------------------------------------------------- loop
  let eng = null, raf = 0, idleSince = performance.now();
  const reduced = window.matchMedia ? window.matchMedia('(prefers-reduced-motion: reduce)') : null;
  function frozen() { return U.paused || document.hidden || (reduced && reduced.matches); }
  function run() {
    cancelAnimationFrame(raf); raf = 0;
    if (!eng) return;
    if (frozen()) { if (!U.paused && !document.hidden) settle(); return; }
    let last = performance.now();
    const step = (now) => {
      raf = requestAnimationFrame(step);
      // 60 fps cap (120 Hz screens); 30 fps after 20 s standing by or in power saving.
      const quiet = S.lowPower || (S.phase === 'idle' && now - idleSince > 20000 && !U.typing);
      if (now - last < (quiet ? 30 : 11)) return;
      const dt = Math.min(0.05, (now - last) / 1000); last = now;
      eng.tune(dt); eng.draw(dt);
    };
    raf = requestAnimationFrame(step);
  }
  function settle() {           // reduced motion: one still, representative frame
    eng.t = 7; eng.spin = 7;
    for (let i = 0; i < 70; i++) eng.draw(0.05, true);
    eng.draw(0);
  }
  document.addEventListener('visibilitychange', run);
  if (reduced && reduced.addEventListener) reduced.addEventListener('change', run);

  // -------------------------------------------------------------------------------------------- app API
  window.JarvisCC = {
    /** Full snapshot of what the screen should show (JSON string or object). */
    apply(json) {
      const next = typeof json === 'string' ? JSON.parse(json) : json;
      // Partial snapshots are allowed: only fields present in `next` change.
      const tabChanged = 'tab' in next && next.tab !== S.tab;
      const pageChanged = 'page' in next && JSON.stringify(next.page || null) !== JSON.stringify(S.page || null);
      const lowChanged = 'lowPower' in next && !!next.lowPower !== !!S.lowPower;
      const pageIdChanged = 'page' in next && ((S.page && S.page.id) || null) !== ((next.page && next.page.id) || null);
      if ('phase' in next && next.phase !== S.phase) idleSince = performance.now();
      if ('phase' in next && next.phase !== S.phase) { if (!('status' in next)) next.status = ''; if (!('hint' in next)) next.hint = ''; }
      S = Object.assign({}, S, next);
      if ('timerMs' in next) { timerUntil = performance.now() + Math.max(0,Number(next.timerMs) || 0); countdown(); }
      if ('camera' in next) { cameraUntil = performance.now() + 1000 * Math.max(0, Number(next.camera && next.camera.seconds) || 0); cameraCountdown(); }
      if (!S.labels) S.labels = {};
      if (tabChanged || pageIdChanged) U.open = -1;
      renderLabels(); renderPanel();
      if (tabChanged || pageChanged) renderPage();
      if (lowChanged && eng) { eng.resize(); }
      placeCore();
    },
    /** Microphone level 0..1 while listening (from the recogniser). */
    level(v) { U.level = Math.max(0, Math.min(1, +v || 0)); },
    /** The TTS engine reached word n (1-based) of the current reply. */
    reveal(n) { U.driven = true; if (U.revealed >= 0) { U.revealed = Math.max(U.revealed, n | 0); renderReply(); } },
    /** Stop all animation while the app is in the background. */
    pause(on) { U.paused = !!on; countdown(); cameraCountdown(); run(); },
    /** Window geometry from the app: fold state, hinge band and system-bar insets in CSS px. */
    layout(json) { U.layout = Object.assign(U.layout, typeof json === 'string' ? JSON.parse(json) : json); applyGeo(); renderPage(); },
    /** Close the keyboard input (e.g. after the app consumed it). */
    closeTyping() { if (U.typing) setTyping(false); }
  };

  $('date').textContent = new Date().toLocaleDateString('he-IL', { weekday: 'long', day: 'numeric', month: 'long' });
  setInterval(() => { $('date').textContent = new Date().toLocaleDateString('he-IL', { weekday: 'long', day: 'numeric', month: 'long' }); }, 60000);
  applyGeo();
  eng = new Engine();
  renderLabels(); renderPanel(); renderPage();
  run();
  post({ type: 'ready' });
})();
