/*
 * DEVELOPMENT / TEST ONLY. Not packaged in any APK.
 *
 * Renders the shipped Command Center assets (app/src/main/assets/cc) in headless Chromium and drives them with
 * clearly labelled TEST snapshots through the same JarvisCC API the app uses. Checks:
 *   - no page errors or console errors,
 *   - the WebGL "mind" starts (or the documented fallback is used),
 *   - text from the app is rendered as text (an HTML/script payload must not create elements or run),
 *   - every state renders, and the bridge receives user actions.
 * Usage: node cc-dev/render-check.js [outDir]   (screenshots are written to outDir when given)
 */
'use strict';
const { chromium } = require('playwright');
const http = require('http');
const fs = require('fs');
const path = require('path');

const ROOT = path.join(__dirname, '..', 'app', 'src', 'main', 'assets', 'cc');
const OUT = process.argv[2] || '';
const TYPES = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.woff2': 'font/woff2', '.txt': 'text/plain' };

function serve() {
  return new Promise((resolve) => {
    const srv = http.createServer((req, res) => {
      const p = path.normalize(decodeURIComponent(req.url.split('?')[0])).replace(/^([/\\])+/, '');
      const f = path.join(ROOT, p || 'index.html');
      if (!f.startsWith(ROOT) || !fs.existsSync(f) || fs.statSync(f).isDirectory()) { res.writeHead(404); res.end(); return; }
      res.writeHead(200, { 'Content-Type': TYPES[path.extname(f)] || 'application/octet-stream' });
      fs.createReadStream(f).pipe(res);
    });
    srv.listen(0, '127.0.0.1', () => resolve(srv));
  });
}

// TEST DATA ONLY: labels in the shape the app sends. Values are invented for rendering and never shipped.
const TEST_LABELS = {
  desktop: { name: 'Desktop', meta: 'TEST connected' }, glasses: { name: 'Glasses', meta: 'TEST not connected' },
  calendar: { name: 'Calendar', meta: 'TEST access needed', attention: true }, vision: { name: 'Vision', meta: 'TEST phone camera' },
  reminders: { name: 'Reminders', meta: 'TEST none set' }, memory: { name: 'Memory', meta: 'TEST offline' },
  displays: { name: 'Displays', meta: 'TEST unknown' }, notifications: { name: 'Notifications', meta: 'TEST 1 waiting', progress: 0.5 }
};
const XSS = '<img src=x onerror="window.__pwned=1"><script>window.__pwned=2</script>';

(async () => {
  const srv = await serve();
  const base = 'http://127.0.0.1:' + srv.address().port + '/';
  const browser = await chromium.launch({ args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist'] });
  const failures = [];
  const check = (ok, what) => { if (!ok) failures.push(what); console.log((ok ? 'PASS ' : 'FAIL ') + what); };

  for (const vp of [{ name: 'flip5-main', width: 412, height: 1006 }, { name: 'flip5-cover', width: 360, height: 374 }]) {
    const page = await browser.newPage({ viewport: { width: vp.width, height: vp.height }, deviceScaleFactor: 1 });
    const errors = [];
    page.on('pageerror', (e) => errors.push('pageerror: ' + e.message));
    page.on('console', (m) => { if (m.type() === 'error') errors.push('console: ' + m.text()); });
    await page.addInitScript(() => { window.__posts = []; window.JarvisBridge = { post: (s) => window.__posts.push(JSON.parse(s)) }; });
    await page.goto(base + 'index.html');
    await page.waitForFunction(() => window.__posts.some((p) => p.type === 'ready'), null, { timeout: 10000 });
    check(true, vp.name + ': page ready');

    const apply = (snap) => page.evaluate((s) => window.JarvisCC.apply(JSON.stringify(s)), snap);
    const shot = async (n) => { await page.waitForTimeout(900); if (OUT) await page.screenshot({ path: path.join(OUT, vp.name + '-' + n + '.png') }); };

    await apply({ phase: 'idle', labels: TEST_LABELS, tab: 'command', ask: 'TEST: מה המצב?', reply: 'TEST reply text.' });
    await shot('idle');
    const glOk = await page.evaluate(() => document.getElementById('gl').width > 300);
    check(glOk, vp.name + ': WebGL mind canvas allocated');

    await apply({ phase: 'listening', ask: 'TEST partial transcript', reply: '' });
    await page.evaluate(() => window.JarvisCC.level(0.7));
    await shot('listening');
    await apply({ phase: 'executing', target: 'desktop', ask: 'TEST: צילום מסך', reply: '' });
    await shot('executing');
    await apply({ phase: 'success', target: null, status: 'Done', reply: '' });
    await shot('success');
    await apply({ phase: 'speaking', reply: 'TEST: this reply is revealed word by word while it is spoken.' });
    await page.evaluate(() => window.JarvisCC.reveal(4));
    await shot('speaking');
    await apply({ phase: 'error', status: 'Problem', hint: 'TEST: the PC is offline', reply: '' });
    await shot('error');
    await apply({ phase: 'notice', target: 'notifications', status: 'New message', hint: 'From TEST sender', reply: XSS,
      labels: Object.assign({}, TEST_LABELS, { notifications: { name: XSS, meta: XSS } }), actions: [{ id: 'reply', label: XSS }] });
    await shot('notice');

    // Pages (lists and switches) with an injection attempt in every text field
    await apply({ phase: 'idle', tab: 'settings', page: { id: 'settings', title: 'Settings', rows: [
      { id: 'a', kind: 'switch', name: 'TEST switch on', line: 'TEST', on: true },
      { id: 'b', kind: 'switch', name: 'TEST switch off', line: 'TEST', on: false },
      { id: 'c', name: XSS, line: XSS, detail: XSS, acts: [{ id: 'x', label: XSS }] },
      { id: 'd', name: 'TEST row', line: 'TEST', link: true },
      { id: 'e', name: 'TEST row', line: 'TEST' }, { id: 'f', name: 'TEST row 6', line: 'TEST scroll' }] } });
    await shot('settings');
    const pwned = await page.evaluate(() => window.__pwned || 0);
    const imgs = await page.evaluate(() => document.querySelectorAll('img, #stage script').length);
    check(pwned === 0 && imgs === 0, vp.name + ': app text is never interpreted as HTML');

    if (vp.name === 'flip5-main') {
      await page.click('.row.sw >> nth=0');
      await page.click('#nav button[data-tab="memory"]');
      await apply({ phase: 'idle', tab: 'command', page: null });
      await page.click('#core');
      await page.click('#typeBtn');
      await page.fill('#ask', 'TEST typed command');
      await page.press('#ask', 'Enter');
      const posts = await page.evaluate(() => window.__posts.map((p) => p.type));
      check(['switch', 'tab', 'core', 'send'].every((t) => posts.includes(t)), 'flip5-main: bridge receives switch, tab, core and send');
      await page.evaluate(() => window.JarvisCC.layout({ fold: 'half', hingeTop: 480, hingeBottom: 500, insetTop: 32, insetBottom: 16 }));
      await apply({ phase: 'speaking', reply: 'TEST: Flex mode layout.' });
      await shot('tabletop');
      await page.evaluate(() => window.JarvisCC.pause(true));
      const paused = await page.evaluate(() => new Promise((r) => { const c = document.getElementById('cv'); const a = c.toDataURL(); setTimeout(() => r(a === c.toDataURL()), 400); }));
      check(paused, 'flip5-main: drawing stops while paused');
    }
    check(errors.length === 0, vp.name + ': no script errors' + (errors.length ? ' (' + errors.join(' | ') + ')' : ''));
    await page.close();
  }
  await browser.close();
  srv.close();
  console.log(failures.length ? 'FAILED: ' + failures.length : 'ALL PASSED');
  process.exit(failures.length ? 1 : 0);
})().catch((e) => { console.error(e); process.exit(2); });
