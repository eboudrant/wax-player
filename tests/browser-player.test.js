// The page as a player when a track breaks off (static/js/browser-player.js): a lost connection is no reason to skip. A pretend <audio>.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const code = fs.readFileSync(path.join(__dirname, '..', 'static/js/browser-player.js'), 'utf8');
const NETWORK = 2;
const UNSUPPORTED = 4;
const A = '/media/1.flac?e=1';

function page() {
  const made = [];
  const p = { noted: 0, up: true, status: 206, sent: [], toasts: [], said: null };
  let due = null;
  let answer = { active: true, cmd: 1, uri: A, load: 1, position: 0, next_uri: '/media/2.flac?e=2', want: 'PLAYING', seek: { seq: 0, to: 0 }, volume: null };
  class Audio {
    constructor() { Object.assign(this, { src: '', paused: true, ended: false, currentTime: 0, duration: 200, volume: 1, readyState: 4, error: null, on: {} }); made.push(this); }
    addEventListener(name, fn) { (this.on[name] ||= []).push(fn); }
    removeAttribute() { this.src = ''; }
    load() { Object.assign(this, { currentTime: 0, paused: true, error: null }); }
    play() { this.paused = false; return Promise.resolve(); }
    pause() { this.paused = true; }
    canPlayType() { return 'maybe'; }
  }
  const store = { getItem: () => 'client-0123456789', setItem() {} };
  const listen = { addEventListener() {} };
  vm.runInNewContext(code, {
    Audio, PcmPlayer: class { static unlock() {} }, Rooms: { playedHere: () => { p.noted += 1; } }, WAX_CLIENT: 'client-0123456789', WaxZone: { get: () => 'browser:client-0123456789' }, waxHeaders: h => h,
    localStorage: store, sessionStorage: store, navigator: { userAgent: 'Chrome/1 Linux', maxTouchPoints: 0 }, crypto, AbortController, Uint8Array, Number, Math, JSON,
    Date, MediaError: { MEDIA_ERR_NETWORK: NETWORK, MEDIA_ERR_SRC_NOT_SUPPORTED: UNSUPPORTED }, window: listen, document: { ...listen, hidden: false },
    toast: text => p.toasts.push(text), playerState: { has_next: true }, playerCommand: cmd => p.sent.push(cmd),
    clearTimeout() {}, setTimeout: (fn, ms) => { if (ms !== 5000) due = fn; return 1; },
    fetch: async (url, how) => {
      if (!p.up) throw new TypeError('Failed to fetch');
      if (url === '/api/browser/sync') p.said = JSON.parse(how.body).report;
      return { ok: true, status: url === A ? p.status : 200, json: async () => answer };
    },
  });
  const rest = async () => { for (let i = 0; i < 8; i++) await new Promise(r => setImmediate(r)); };
  p.sync = async a => { answer = { ...answer, ...a }; await rest(); due?.(); await rest(); };
  p.track = () => made.find(el => el.src === A);
  p.breaks = async (error, at) => { const el = p.track(); Object.assign(el, { currentTime: at, paused: true, error: { code: error } }); el.on.error.forEach(fn => fn({ target: el })); await rest(); };
  return p;
}

test('the server goes away in the middle of a track: nothing is skipped, and it goes on from there', async () => {
  const p = page();
  await p.sync();
  p.up = false;
  await p.breaks(NETWORK, 73);
  await p.sync();
  assert.deepEqual(p.sent, []);
  assert.match(p.toasts.join(), /connection to wax-player was lost/);
  p.up = true;
  await p.sync();
  assert.deepEqual([p.said.state, p.said.position], ['TRANSITIONING', 73]);
  assert.deepEqual([p.track().currentTime, p.track().paused], [73, false]);
  assert.equal(p.toasts.length, 1);
});

test('the server is not there as a track starts: the browser calls it an unknown format, and it is not skipped', async () => {
  const p = page();
  await p.sync();
  p.up = false;
  await p.breaks(UNSUPPORTED, 0);
  assert.deepEqual(p.sent, []);
  p.up = true;
  await p.sync({ want: 'PAUSED_PLAYBACK' });  // paused meanwhile: it waits
  assert.equal(p.track().paused, true);
  await p.sync({ want: 'PLAYING' });
  assert.equal(p.track().paused, false);
});

test('behind a proxy that answers for a server that is away: said once, and nothing is skipped', async () => {
  const p = page();
  await p.sync();
  p.status = 502;
  await p.breaks(NETWORK, 30);
  await p.sync();
  await p.breaks(NETWORK, 30);
  assert.deepEqual([p.sent.length, p.toasts.length], [0, 1]);
});

test('a connection cut for a moment: tried again at once, then skipped if it breaks at the same place', async () => {
  const p = page();
  await p.sync();
  await p.breaks(NETWORK, 40);
  assert.deepEqual([p.sent.length, p.toasts.length, p.track().currentTime, p.track().paused], [0, 0, 40, false]);
  await p.breaks(NETWORK, 40);
  assert.deepEqual(p.sent, ['next']);
});

test('a format the browser does not play is skipped', async () => {
  const p = page();
  await p.sync();
  await p.breaks(UNSUPPORTED, 0);
  assert.deepEqual(p.sent, ['next']);
  assert.match(p.toasts.join(), /FLAC does not play in this browser: skipped/);
});

test('that music plays here is noted, for the next time the page opens (rooms.js); paused, it is not', async () => {
  const p = page();
  await p.sync();
  await p.sync();
  assert.ok(p.noted > 0);
  await p.sync({ want: 'PAUSED_PLAYBACK' });
  const before = p.noted;
  await p.sync();
  assert.equal(p.noted, before);
});
