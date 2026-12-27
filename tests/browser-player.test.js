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
  const p = { noted: 0, up: true, status: 206, sent: [], toasts: [], said: null, takes: true, refuses: 502, length: 200 };
  let due = null;
  let answer = { active: true, cmd: 1, uri: A, load: 1, position: 0, next_uri: '/media/2.flac?e=2', want: 'PLAYING', seek: { seq: 0, to: 0 }, volume: null };
  class Audio {
    constructor() { Object.assign(this, { src: '', paused: true, ended: false, currentTime: 0, duration: 200, volume: 1, readyState: 4, error: null, on: {} }); made.push(this); }
    addEventListener(name, fn) { (this.on[name] ||= []).push(fn); }
    removeAttribute() { this.src = ''; }
    load() { Object.assign(this, { currentTime: 0, paused: true, error: null, duration: p.length }); }
    play() { this.paused = false; return Promise.resolve(); }
    pause() { this.paused = true; }
    canPlayType() { return 'maybe'; }
  }
  const store = { getItem: () => 'client-0123456789', setItem() {} };
  const listen = { addEventListener() {} };
  const box = {
    Audio, PcmPlayer: class { static unlock() {} }, Rooms: { playedHere: () => { p.noted += 1; } }, WAX_CLIENT: 'client-0123456789', WaxZone: { get: () => 'browser:client-0123456789' }, waxHeaders: h => h,
    localStorage: store, sessionStorage: store, navigator: { userAgent: 'Chrome/1 Linux', maxTouchPoints: 0 }, crypto, AbortController, Uint8Array, Number, Math, JSON,
    Date, MediaError: { MEDIA_ERR_NETWORK: NETWORK, MEDIA_ERR_SRC_NOT_SUPPORTED: UNSUPPORTED }, window: listen, document: { ...listen, hidden: false },
    toast: text => p.toasts.push(text), playerState: { has_next: true }, playerCommand: cmd => p.sent.push(cmd),
    clearTimeout() {}, setTimeout: (fn, ms) => { if (ms < 5000) due = fn; return 1; },  // not the time limits of the requests
    fetch: async (url, how) => {
      if (!p.up) throw new TypeError('Failed to fetch');
      if (url === '/api/browser/sync') p.said = JSON.parse(how.body).report;
      if (url.startsWith('/api/player/')) {
        p.sent.push(url.slice(12));
        if (p.takes) answer = { ...answer, cmd: answer.cmd + 1, want: url.endsWith('pause') ? 'PAUSED_PLAYBACK' : 'PLAYING' };
        return { ok: p.takes, status: p.takes ? 200 : p.refuses, json: async () => ({ error: p.takes ? '' : 'no' }) };
      }
      return { ok: true, status: url === A ? p.status : 200, json: async () => answer };
    },
  };
  vm.runInNewContext(`${code};globalThis.here = BrowserPlayer;`, box);
  p.press = async what => { const done = box.here.press(what); if (done) box.here.tell(); await rest(); return done; };
  const rest = async () => { for (let i = 0; i < 8; i++) await new Promise(r => setImmediate(r)); };
  p.sync = async a => { answer = { ...answer, ...a }; await rest(); due?.(); await rest(); };
  p.fetched = uri => made.some(el => el.src === uri);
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

test('Pause while the server is away: it is quiet at once, stays so when the server is back, and the server is told', async () => {
  const p = page();
  await p.sync();
  p.up = false;
  assert.equal(await p.press('pause'), true);
  assert.equal(p.track().paused, true);
  await p.sync();
  p.up = true;
  await p.sync();  // this answer still says PLAYING
  assert.deepEqual([p.track().paused, p.said.state, p.sent], [true, 'PAUSED_PLAYBACK', ['pause']]);
  await p.sync();
  await p.sync();
  assert.deepEqual([p.track().paused, p.sent.length], [true, 1]);  // told once
  await p.sync({ cmd: 9, want: 'PLAYING' });  // Play from elsewhere: the server's word counts again
  assert.equal(p.track().paused, false);
});

test('Pause, then Play, while the server is away: it plays, and only that is told', async () => {
  const p = page();
  await p.sync();
  p.up = false;
  await p.press('pause');
  await p.press('resume');
  assert.equal(p.track().paused, false);
  p.up = true;
  await p.sync();
  await p.sync();
  assert.deepEqual([p.track().paused, p.sent], [false, ['resume']]);
});

test('somebody else gave a command meanwhile: what was pressed here before is forgotten', async () => {
  const p = page();
  await p.sync();
  p.up = false;
  await p.press('pause');
  p.up = true;
  await p.sync({ cmd: 5, want: 'PLAYING' });
  assert.deepEqual([p.track().paused, p.sent], [false, []]);
});

test('Pause is told again after an answer from a proxy, not after a no from the server', async () => {
  const p = page();
  await p.sync();
  p.takes = false;
  await p.press('pause');
  await p.sync();
  assert.deepEqual([p.track().paused, p.sent.length], [true, 2]);
  p.refuses = 409;
  await p.sync();
  await p.sync();
  assert.deepEqual([p.track().paused, p.sent.length], [false, 3]);
});

test('nothing plays here: Pause and Play are for the server alone', async () => {
  const p = page();
  await p.sync({ active: false });
  assert.deepEqual([await p.press('pause'), await p.press('resume')], [false, false]);
  await p.sync({ active: true, want: 'STOPPED' });
  assert.equal(await p.press('resume'), false);
});

test('nothing moves on the line and the sound waits: said once, and again only after an answer', async () => {
  const p = page();
  await p.sync();
  p.up = false;
  await p.sync();
  assert.equal(p.toasts.length, 0);  // it plays on from what is there
  p.track().readyState = 2;
  await p.sync();
  await p.sync();
  await p.sync();
  assert.deepEqual(p.toasts.map(t => /connection to wax-player was lost/.test(t)), [true]);
  p.up = true;
  await p.sync();
  p.up = false;
  await p.sync();
  assert.equal(p.toasts.length, 1);  // one unanswered: a busy line
  await p.sync();
  assert.equal(p.toasts.length, 2);
});

test('the next track is fetched near the end of this one, not while its length is not known yet: a slow line is for what plays', async () => {
  const p = page();
  await p.sync({ active: false });
  const next = '/media/2.flac?e=2';
  p.length = NaN;
  await p.sync({ active: true });
  await p.sync();
  assert.equal(p.fetched(next), false);
  p.track().duration = 200;
  await p.sync();
  assert.equal(p.fetched(next), false);
  p.track().currentTime = 175;
  await p.sync();
  assert.equal(p.fetched(next), true);
});
