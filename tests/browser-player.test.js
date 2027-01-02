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
  const p = { screen: { metadata: null, setActionHandler() {} }, noted: 0, up: true, status: 206, sent: [], toasts: [], said: null, takes: true, refuses: 502, length: 200, lost: false, zone: 'browser:client-0123456789' };
  let due = null;
  let gate = null;  // an answer that is still on its way
  let answer = { active: true, cmd: 1, uri: A, load: 1, position: 0, next_uri: '/media/2.flac?e=2', want: 'PLAYING', seek: { seq: 0, to: 0 }, volume: null };
  class Audio {
    constructor() { Object.assign(this, { src: '', paused: true, ended: false, currentTime: 0, duration: 200, volume: 1, readyState: 4, error: null, on: {} }); made.push(this); }
    addEventListener(name, fn) { (this.on[name] ||= []).push(fn); }
    removeAttribute() { this.src = ''; }
    load() { Object.assign(this, { readyState: p.slow ? 0 : 4, currentTime: 0, paused: true, error: null, duration: p.length }); }
    play() { if (p.header) { this.waits = true; return new Promise(() => {}); } this.paused = false; return Promise.resolve(); }
    pause() { this.paused = true; this.waits = false; }
    canPlayType() { return 'maybe'; }
  }
  const store = { getItem: () => 'client-0123456789', setItem() {} };
  const listen = { addEventListener() {} };
  const box = {
    Audio, PcmPlayer: class { static unlock() {} }, Rooms: { playedHere: () => { p.noted += 1; } }, WAX_CLIENT: 'client-0123456789', WaxZone: { used() {}, get: () => p.zone }, waxHeaders: h => h,
    localStorage: store, sessionStorage: store, navigator: { userAgent: 'Chrome/1 Linux', maxTouchPoints: 0, mediaSession: p.screen }, crypto, AbortController, Uint8Array, Number, Math, JSON,
    AbortSignal: { timeout: () => 'a limit' }, MediaMetadata: class { constructor(m) { Object.assign(this, m); } }, shownTitle: t => t.title, isEpisode: () => false,
    Date, MediaError: { MEDIA_ERR_NETWORK: NETWORK, MEDIA_ERR_SRC_NOT_SUPPORTED: UNSUPPORTED }, window: listen, document: { ...listen, hidden: false },
    toast: text => p.toasts.push(text), playerState: { has_next: true }, playerCommand: cmd => p.sent.push(cmd),
    clearTimeout() {}, setTimeout: (fn, ms) => { if (ms < 5000) due = fn; return 1; },  // not the time limits of the requests
    fetch: async (url, how) => {
      if (!p.up) throw new TypeError('Failed to fetch');
      if (url === '/api/hello') {
        p.asked = (p.asked || 0) + 1;
        assert.ok(how.signal, 'not without an end');
        await p.atHello?.();
        return { ok: !p.away, status: p.away ? 502 : 200, json: async () => ({ app: p.app || 'wax-player' }) };
      }
      if (url === p.silent) throw new DOMException('too long', 'TimeoutError');
      if (url === A && p.hangs) { if (how.signal) throw new DOMException('too long', 'TimeoutError'); return new Promise(() => {}); }
      if (url === '/api/browser/sync') p.said = JSON.parse(how.body).report;
      if (url.startsWith('/api/player/')) {
        p.sent.push(url.slice(12));
        if (p.takes) answer = { ...answer, cmd: answer.cmd + 1, want: url.endsWith('pause') ? 'PAUSED_PLAYBACK' : 'PLAYING' };
        if (p.lost) throw new TypeError('Failed to fetch');  // it was taken, and nobody hears of it
        return { ok: p.takes, status: p.takes ? 200 : p.refuses, json: async () => ({ error: p.takes ? '' : 'no' }) };
      }
      const now = answer;
      if (url === '/api/browser/sync') await gate;
      return { ok: true, status: url === A ? p.status : 200, json: async () => now };
    },
  };
  vm.runInNewContext(`${code};globalThis.here = BrowserPlayer;`, box);
  p.here = box.here;
  p.press = async what => { const done = box.here.press(what); if (done) box.here.tell(); await rest(); return done; };
  const rest = async () => { for (let i = 0; i < 8; i++) await new Promise(r => setImmediate(r)); };
  p.sync = async a => { answer = { ...answer, ...a }; await rest(); due?.(); await rest(); };
  p.heard = () => made.find(el => el.src && !el.paused)?.src;
  p.fetched = uri => made.some(el => el.src === uri);
  p.holdAnswer = () => { let open; gate = new Promise(r => { open = r; }); return async () => { gate = null; open(); await rest(); }; };
  p.track = () => made.find(el => el.src === A);
  p.element = src => made.find(el => el.src === src);
  p.next = () => made.find(el => el.src === '/media/2.flac?e=2');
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
  assert.match(p.toasts.join(), /connection to Wax Player was lost/);
  p.up = true;
  await p.sync();
  assert.deepEqual([p.said.state, p.said.position], ['TRANSITIONING', 73]);
  assert.deepEqual([p.track().currentTime, p.track().paused], [73, false]);
  assert.equal(p.toasts.length, 1);
});

test('only the publisher of an episode does not answer: tried once more, then passed over, and no word of a lost connection', async () => {
  for (const code of [NETWORK, UNSUPPORTED]) {
    const p = page();
    await p.sync();
    p.status = 502;
    await p.breaks(code, 73);
    assert.deepEqual([p.sent, p.toasts, p.track().currentTime], [[], [], 73]);
    await p.breaks(code, 73);
    assert.deepEqual(p.sent, ['next']);
    assert.deepEqual(p.toasts, ['This track could not be played: skipped']);
  }
});

test('it breaks while it is paused, or Pause is pressed while the server is asked: no other track begins, and Play goes on from there', async () => {
  for (const status of [502, 206, 404]) {
    const p = page();
    await p.sync();
    p.status = status;
    await p.press('pause');
    await p.breaks(UNSUPPORTED, 73);
    await p.sync();
    await p.breaks(UNSUPPORTED, 73);
    assert.deepEqual([p.sent, p.toasts, p.heard(), p.here.position()], [['pause'], [], undefined, 73]);
    p.status = 206;
    await p.press('resume');
    await p.sync();
    assert.deepEqual([p.heard(), p.track().currentTime, p.sent], [A, 73, ['pause', 'resume']]);
  }
  const p = page();
  await p.sync();
  p.status = 502;
  await p.breaks(NETWORK, 73);
  p.atHello = () => p.here.press('pause');
  await p.breaks(NETWORK, 73);
  assert.deepEqual([p.sent.includes('next'), p.heard()], [false, undefined]);
});

test('Play after a Pause is a new try, also of a place that was tried before', async () => {
  const p = page();
  await p.sync();
  p.status = 502;
  await p.breaks(NETWORK, 73);
  await p.press('pause');
  await p.breaks(NETWORK, 73);
  await p.press('resume');
  await p.breaks(NETWORK, 73);
  assert.deepEqual([p.sent, p.toasts], [['pause', 'resume'], []]);
});

test('another track is played while the server is asked: what broke is of no interest any more', async () => {
  const p = page();
  await p.sync();
  p.status = 502;
  await p.breaks(NETWORK, 73);
  p.atHello = () => p.sync({ load: 2, uri: '/media/3.flac?e=3' });
  await p.breaks(NETWORK, 73);
  p.atHello = null;
  await p.sync();
  assert.deepEqual([p.heard(), p.sent, p.toasts], ['/media/3.flac?e=3', [], []]);
});

test('a publisher that never answers: the episode is passed over; a track of the library waits', async () => {
  const E = '/media/100000000007.mp3?e=9';
  const p = page();
  await p.sync({ load: 2, uri: E });
  p.silent = E;
  for (let i = 0; i < 2; i++) await breaks(p, E, NETWORK, 73);
  assert.deepEqual([p.sent, p.toasts], [['next'], ['This track could not be played: skipped']]);
  const q = page();
  await q.sync();
  q.silent = A;
  for (let i = 0; i < 2; i++) await q.breaks(NETWORK, 73);
  assert.deepEqual([q.sent, q.asked], [[], undefined]);
  assert.match(q.toasts.join(), /connection to Wax Player was lost/);
});

test('the episode is gone at its publisher, or a proxy has a page of its own: neither is said to be the format', async () => {
  const p = page();
  await p.sync();
  p.status = 404;
  for (let i = 0; i < 2; i++) await p.breaks(UNSUPPORTED, 0);
  assert.deepEqual(p.toasts, ['This track could not be played: skipped']);
  const q = page();
  await q.sync();
  Object.assign(q, { status: 502, app: 'a page of a proxy' });
  await q.breaks(NETWORK, 73);
  assert.match(q.toasts.join(), /connection to Wax Player was lost/);
});

test('a proxy answers for a server that is away: the server is asked itself, and the music waits', async () => {
  const p = page();
  await p.sync();
  Object.assign(p, { status: 502, away: true });
  await p.breaks(NETWORK, 73);
  assert.deepEqual([p.sent, p.asked], [[], 1]);
  assert.match(p.toasts.join(), /connection to Wax Player was lost/);
});

test('until the file is there again, the place is where it goes on, not the start: for the bar and for the server', async () => {
  const p = page();
  await p.sync();
  p.up = false;
  await p.breaks(NETWORK, 73);
  assert.equal(p.here.position(), 73);
  await p.sync();
  Object.assign(p, { up: true, slow: true });
  await p.sync();
  await p.sync();
  assert.deepEqual([p.track().currentTime, p.here.position(), p.said.position], [0, 73, 73]);
  const metadata = el => { el.readyState = 4; el.on.loadedmetadata.splice(0).forEach(fn => fn()); };
  await p.sync({ cmd: 2, seek: { seq: 1, to: 20 } });
  assert.equal(p.here.position(), 20, 'another place meanwhile');
  metadata(p.track());
  assert.deepEqual([p.track().currentTime, p.here.position()], [20, 20]);
  p.track().currentTime = 25;
  assert.equal(p.here.position(), 25, 'its own clock again');
});

test('the connection goes once more before the file is there: the place is kept', async () => {
  const p = page();
  await p.sync();
  p.up = false;
  await p.breaks(NETWORK, 73);
  Object.assign(p, { up: true, slow: true });
  await p.sync();
  await p.sync();
  p.up = false;
  await p.breaks(NETWORK, 0);
  assert.equal(p.here.position(), 73);
  Object.assign(p, { up: true, slow: false });
  await p.sync();
  await p.sync();
  assert.deepEqual([p.track().currentTime, p.track().paused, p.sent.length], [73, false, 0]);
});

test('the server was away, then the line breaks while the file loads: that is the first try of the file, not a reason to skip', async () => {
  const p = page();
  await p.sync();
  p.up = false;
  await p.breaks(NETWORK, 73);
  Object.assign(p, { up: true, slow: true });
  await p.sync();
  await p.sync();
  p.slow = false;
  await p.breaks(NETWORK, 0);
  assert.deepEqual([p.sent.length, p.track().currentTime, p.track().paused], [0, 73, false]);
  await p.breaks(NETWORK, 73);
  assert.deepEqual(p.sent, ['next'], 'at the same place again, with the server there: it is the file');
});

test('back to the start of the track (Previous): while it plays, and while its file loads', async () => {
  const p = page();
  await p.sync();
  p.track().currentTime = 73;
  await p.sync({ cmd: 2, seek: { seq: 1, to: 0 } });
  assert.deepEqual([p.track().currentTime, p.here.position()], [0, 0]);
  p.up = false;
  await p.breaks(NETWORK, 73);
  Object.assign(p, { up: true, slow: true });
  await p.sync();
  await p.sync();
  await p.sync({ cmd: 3, seek: { seq: 2, to: 0 } });
  assert.equal(p.here.position(), 0);
  const el = p.track();
  el.readyState = 4;
  el.on.loadedmetadata.splice(0).forEach(fn => fn());
  assert.equal(el.currentTime, 0);
});

test('another place just before the file says it is there: that one counts', async () => {
  const p = page();
  await p.sync();
  p.up = false;
  await p.breaks(NETWORK, 73);
  Object.assign(p, { up: true, slow: true });
  await p.sync();
  await p.sync();
  const el = p.track();
  el.readyState = 1;
  await p.sync({ cmd: 2, seek: { seq: 1, to: 20 } });
  el.on.loadedmetadata.splice(0).forEach(fn => fn());
  assert.deepEqual([el.currentTime, p.here.position()], [20, 20]);
});

test('another track while the file is not there yet: it starts at its start', async () => {
  const p = page();
  await p.sync();
  p.up = false;
  await p.breaks(NETWORK, 73);
  Object.assign(p, { up: true, slow: true });
  await p.sync();
  const el = p.track();
  await p.sync({ cmd: 3, load: 2, uri: '/media/9.flac?e=9' });
  assert.equal(p.here.position(), 0);
  el.readyState = 4;
  el.on.loadedmetadata.splice(0).forEach(fn => fn());
  assert.deepEqual([el.src, el.currentTime], ['/media/9.flac?e=9', 0]);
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
  Object.assign(p, { status: 502, away: true });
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

test('Pause while the server is away counts more than what was said to it before, a volume from elsewhere too; another track does not wait for it', async () => {
  const p = page();
  await p.sync();
  p.up = false;
  await p.press('pause');
  p.up = true;
  await p.sync({ cmd: 5, want: 'PLAYING', volume: 40 });
  assert.deepEqual([p.track().paused, p.sent], [true, ['pause']]);
  p.up = false;
  await p.press('resume');
  await p.press('pause');
  p.up = true;
  await p.sync({ cmd: 9, uri: '/media/7.flac?e=7', load: 2, next_uri: '', want: 'PLAYING' });  // an album started from another client
  assert.equal(p.heard(), '/media/7.flac?e=7');
  assert.deepEqual(p.sent, ['pause']);
});

test('the answer to a Pause is lost, then Play is pressed: the server follows, and the other way round', async () => {
  for (const [first, last, playing] of [['pause', 'resume', true], ['resume', 'pause', false]]) {
    const p = page();
    await p.sync();
    if (first === 'resume') { await p.press('pause'); await p.sync(); }
    p.lost = true;
    await p.press(first);
    p.lost = false;
    p.up = false;
    await p.press(last);
    p.up = true;
    await p.sync();
    await p.sync();
    await p.sync();
    assert.deepEqual([!p.track().paused, p.sent.at(-1)], [playing, last], first);
  }
});

test('Pause is told again after an answer from a proxy, once more after a no from the server, then the server is followed', async () => {
  const p = page();
  await p.sync();
  p.takes = false;
  await p.press('pause');
  await p.sync();
  assert.deepEqual([p.track().paused, p.sent.length], [true, 2]);
  p.refuses = 409;
  await p.sync();
  assert.equal(p.track().paused, true);
  await p.sync();
  await p.sync();
  assert.deepEqual([p.track().paused, p.sent.length, p.toasts], [false, 4, ['no']]);
});

test('Pause from the lock screen while the page shows another device, and the server is away: told when it is back, then quiet here', async () => {
  const p = page();
  await p.sync();
  p.zone = 'uuid:speaker';
  p.up = false;
  await p.press('pause');
  await p.sync();
  p.up = true;
  await p.sync();
  await p.sync();
  assert.deepEqual([p.sent, p.heard()], [['pause'], undefined]);
});

test('the last track ends while the server is away: a Play from before is not told, or it would start again', async () => {
  const p = page();
  await p.sync({ next_uri: '' });
  p.up = false;
  await p.press('pause');
  await p.press('resume');
  const el = p.track();
  Object.assign(el, { ended: true, paused: true, currentTime: 200 });
  el.on.ended.forEach(fn => fn({ target: el }));
  p.up = true;
  await p.sync({ want: 'STOPPED' });
  assert.deepEqual([p.sent, p.said.state], [[], 'ENDED']);
});

test('Stop from elsewhere while the server is away: a Play pressed here before is not told', async () => {
  const p = page();
  await p.sync();
  p.up = false;
  await p.press('pause');
  await p.press('resume');
  p.up = true;
  await p.sync({ cmd: 4, want: 'STOPPED' });
  await p.sync();
  assert.deepEqual([p.sent, p.heard()], [[], undefined]);
});

test('Pause just after Next: the answer about the new track was asked before it, and does not undo it', async () => {
  const p = page();
  await p.sync();
  const answered = p.holdAnswer();
  await p.sync({ cmd: 2, uri: '/media/7.flac?e=7', load: 2, next_uri: '' });
  await p.press('pause');
  await answered();
  assert.deepEqual([p.heard(), p.sent], [undefined, ['pause']]);
  await p.sync();
  assert.equal(p.heard(), undefined);
});

test('the next track failed while it was fetched ahead: at its turn it is fetched again, and plays', async () => {
  const p = page();
  await p.sync();
  p.track().currentTime = 180;
  await p.sync();
  assert.ok(p.fetched('/media/2.flac?e=2'));
  p.next().error = { code: UNSUPPORTED };  // the server was away: the browser calls it that
  const track = p.track();
  Object.assign(track, { ended: true });
  track.on.ended.forEach(fn => fn({ target: track }));
  assert.deepEqual([p.next().error, p.next().paused], [null, false]);
  assert.equal(p.sent.length, 0);
});

test('Pause from another screen while an AIFF still reads its header: it does not start', async () => {
  const p = page();
  p.header = true;  // it says "paused" until its header is here
  await p.sync();
  assert.deepEqual([p.track().paused, p.track().waits], [true, true]);
  await p.sync({ cmd: 2, want: 'PAUSED_PLAYBACK' });
  assert.equal(p.track().waits, false);
});

test('while paused, the other buttons are not Play: volume, a place, the next one', async () => {
  const p = page();
  await p.sync();
  await p.press('pause');
  await p.sync();
  for (const other of ['volume', 'seek', 'next', 'previous', 'play', 'repeat', 'shuffle', 'incognito', 'sleep', 'stop', 'pause']) {
    assert.equal(await p.press(other), false, other);
  }
  assert.deepEqual([p.track().paused, p.sent], [true, ['pause']]);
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
  assert.deepEqual(p.toasts.map(t => /connection to Wax Player was lost/.test(t)), [true]);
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

// ── from outside, with compressed music on: lossless tracks come compressed ──

const SMALL = '/api/files/1.mp3?stream=1';
const breaks = async (p, src, code, at = 0) => {
  const el = p.element(src);
  Object.assign(el, { currentTime: at, paused: true, error: { code } });
  el.on.error.forEach(fn => fn({ target: el }));
  await p.sync();
};

test('compressed: what is heard is smaller, what the server hears of is the track', async () => {
  const p = page();
  await p.sync({ compressed: true, uri: '/media/1.aiff?e=1', next_uri: '/media/2.mp3?e=2' });
  await p.sync();
  assert.deepEqual([p.heard(), p.said.uri], [SMALL, '/media/1.aiff?e=1']);
  p.element(SMALL).currentTime = 180;
  await p.sync();
  assert.ok(p.fetched('/media/2.mp3?e=2'), 'small as it is');
});

test('compressed: refused, or broken off, the track itself plays from the same place, and nothing is said', async () => {
  for (const [code, at] of [[UNSUPPORTED, 0], [NETWORK, 73]]) {
    const p = page();
    await p.sync({ compressed: true, load: 2 });
  await p.sync();
    await breaks(p, SMALL, code, at);
    assert.deepEqual([p.heard(), p.element(A).currentTime, p.sent, p.toasts], [A, at, [], []]);
    await breaks(p, A, UNSUPPORTED, at);
    assert.deepEqual(p.sent, ['next'], 'the track itself does not play either');
  }
});

test('compressed: Safari takes a line that is cut for the end of the track: the rest plays as it is, and nothing is skipped', async () => {
  const p = page();
  await p.sync({ compressed: true, load: 2 });
  await p.sync();
  const el = p.element(SMALL), ends = at => { Object.assign(el, { currentTime: at, duration: at, ended: true, paused: true }); el.on.ended.forEach(fn => fn({ target: el })); };
  el.on.loadedmetadata.forEach(fn => fn());
  ends(120);
  await p.sync();
  assert.deepEqual([p.heard(), p.element(A).currentTime, p.said.uri, p.sent], [A, 120, A, []]);
  el.ended = false;
  await p.sync({ load: 3, uri: '/media/3.flac?e=3', next_uri: '/media/2.flac?e=2' });
  await p.sync();
  el.on.loadedmetadata.forEach(fn => fn());
  ends(200);
  assert.equal(p.heard(), '/api/files/2.mp3?stream=1', 'at its real end the next one follows');
});

test('compressed: the next one is refused while this one plays', async () => {
  const p = page();
  await p.sync({ compressed: true, load: 2 });
  await p.sync();
  p.element(SMALL).currentTime = 180;
  await p.sync();
  await breaks(p, '/api/files/2.mp3?stream=1', UNSUPPORTED);
  assert.deepEqual([p.heard(), p.fetched('/media/2.flac?e=2'), p.sent], [SMALL, true, []]);
});

test('compressed: the server goes away and comes back, and it goes on compressed', async () => {
  const p = page();
  await p.sync({ compressed: true, load: 2 });
  await p.sync();
  p.up = false;
  await breaks(p, SMALL, NETWORK, 73);
  p.up = true;
  await p.sync();
  await p.sync();
  assert.deepEqual([p.heard(), p.element(SMALL).currentTime, p.sent], [SMALL, 73, []]);
});

test('a track breaks off, and whether the server is there is never answered: it counts as lost, and goes on', async () => {
  const p = page();
  await p.sync();
  p.hangs = true;
  await p.breaks(NETWORK, 73);
  p.hangs = false;
  await p.sync();
  assert.deepEqual([p.heard(), p.track().currentTime], [A, 73]);
});

test('the music leaves and comes back within a track: the lock screen has its title again', async () => {
  const p = page();
  await p.sync();
  const state = { zone: p.zone, track: { id: 1, title: 'one', artist: '', album: '', art_hash: '' }, playing: true };
  p.here.onState(state);
  assert.equal(p.screen.metadata.title, 'one');
  await p.sync({ active: false });
  assert.equal(p.screen.metadata, null);
  await p.sync({ active: true });
  p.here.onState(state);
  assert.equal(p.screen.metadata?.title, 'one');
});
