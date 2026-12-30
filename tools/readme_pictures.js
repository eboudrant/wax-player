#!/usr/bin/env node
/**
 * The README's pictures, docs/pictures/: the demo site in a browser, without its strip at the top. Run after a change that they should show:
 *   npm install && npx playwright install chromium && node tools/readme_pictures.js
 * They are in the light face of the demo's theme; SCHEME=dark takes the dark one, OUT=<folder> puts them elsewhere.
 * The music "plays" on one of the demo's pretend devices, so nothing is heard and any Chromium will do.
 */
const fs = require('node:fs'), http = require('node:http'), os = require('node:os'), path = require('node:path');
const { execFileSync } = require('node:child_process');
const { chromium } = require('playwright');

const ROOT = path.join(__dirname, '..'), OUT = process.env.OUT || path.join(ROOT, 'docs', 'pictures');
const TYPES = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.json': 'application/json', '.svg': 'image/svg+xml', '.png': 'image/png', '.woff2': 'font/woff2' };

const PHONE = { width: 390, height: 844 }, COMPUTER = { width: 1280, height: 800 };
const PICTURES = [
  { name: 'album', size: COMPUTER, open: page => page.evaluate(() => { location.hash = '#album/3'; }), ready: '.track-row' },
  { name: 'library', size: PHONE, open: async () => {}, ready: '#library-grid [data-album-id]' },
  { name: 'now-playing', size: PHONE, open: page => page.evaluate(() => NowPlaying.openScreen()), ready: '#npf-title' },
  { name: 'history', size: PHONE, open: async page => { await page.locator('#np-queue').click(); await page.locator('#drawer-tab-history').click(); }, ready: '#history-list .history-resume' },
  { name: 'settings', size: PHONE, open: page => page.evaluate(() => { location.hash = '#settings'; }), ready: '#settings-nav button, #settings-nav a',
    last: page => page.evaluate(() => SettingsNav.tidy({ errors: 0, warnings: 0 })) },  // the demo's example of a copy to fix looks like a fault in a picture,
];

function serve(folder) {
  const server = http.createServer((req, res) => {
    let file = path.join(folder, decodeURIComponent(new URL(req.url, 'http://x').pathname));
    if (file.endsWith(path.sep)) file += 'index.html';
    if (!file.startsWith(folder) || !fs.existsSync(file)) { res.writeHead(404).end(); return; }
    res.writeHead(200, { 'Content-Type': TYPES[path.extname(file)] || 'application/octet-stream' }).end(fs.readFileSync(file));
  });
  return new Promise(done => { server.listen(0, '127.0.0.1', () => done(server)); });
}

async function take(browser, address, { name, size, open, ready, last }) {
  const context = await browser.newContext({ viewport: size, colorScheme: process.env.SCHEME || 'light', reducedMotion: 'reduce', timezoneId: 'Europe/Paris', hasTouch: size === PHONE });
  try {
    const page = await context.newPage();
    await page.goto(address);
    await page.waitForSelector('#library-grid [data-album-id]', { state: 'attached' });
    await page.addStyleTag({ content: '#demo-banner { display: none }' });
    // the second album, in the living room, and 1:23 of it heard
    await page.evaluate(async () => {
      await apiPost('/api/renderers/select', { udn: 'uuid:fake-1' });
      await apiPost('/api/player/play', { album_id: 2, index: 0 });
      await apiPost('/api/player/seek', { position: 83 });
      await pollPlayer();
    });
    await open(page);
    await page.locator(ready).first().waitFor();
    await page.mouse.move(0, 0);
    await page.waitForTimeout(2500);  // the covers' colours, the lamps of the meters
    await last?.(page);
    await page.screenshot({ path: path.join(OUT, `${name}.png`) });
  } finally {
    await context.close();
  }
}

(async () => {
  const folder = fs.mkdtempSync(path.join(os.tmpdir(), 'wax-pictures-'));
  let server, browser;
  try {
    execFileSync('python3', [path.join(ROOT, 'demo', 'build.py'), path.join(folder, 'site')], { stdio: 'ignore' });
    fs.mkdirSync(OUT, { recursive: true });
    server = await serve(path.join(folder, 'site'));
    browser = await chromium.launch();
    await Promise.all(PICTURES.map(p => take(browser, `http://127.0.0.1:${server.address().port}/`, p)));
    console.log(PICTURES.map(p => `docs/pictures/${p.name}.png`).join('\n'));
  } finally {
    await browser?.close();
    server?.close();
    fs.rmSync(folder, { recursive: true, force: true });
  }
})().catch(e => { console.error(e.message); process.exitCode = 1; });
