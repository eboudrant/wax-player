// The player bar and the Up next list (static/js/player.js): quick taps, a track that changes under a finger, an answer that comes late. A pretend page.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const code = fs.readFileSync(path.join(__dirname, '..', 'static/js/player.js'), 'utf8');

function page() {
  const els = {};
  const none = () => {};
  const any = new Proxy({}, { get: (t, k) => (k === 'isOpen' ? () => false : none) });
  const element = id => {
    const names = new Set(id === 'queue-drawer' || id === 'body' ? ['queue-open'] : []);
    return {
      id, on: {}, attrs: {}, dataset: {}, style: { setProperty: none }, innerHTML: '', offsetWidth: 10,
      classList: { add: n => names.add(n), remove: n => names.delete(n), toggle: (n, on) => names[on ? 'add' : 'delete'](n), contains: n => names.has(n) },
      addEventListener(name, fn) { (this.on[name] ||= []).push(fn); },
      setAttribute(k, v) { this.attrs[k] = v; }, getAttribute(k) { return this.attrs[k]; }, removeAttribute: none,
      querySelector: () => null, querySelectorAll: () => [], appendChild: none, contains: () => false, setPointerCapture: none,
      getBoundingClientRect: () => ({ left: 0, width: 100, top: 0 }),
    };
  };
  const el = id => (els[id] ||= element(id));
  const p = { el, sent: [], held: [], asked: [], zone: 'A' };
  const box = {
    document: { getElementById: el, querySelector: () => null, querySelectorAll: () => [], createElement: () => element(''), addEventListener: none, body: el('body'), hidden: false },
    window: {}, requestAnimationFrame: none, setTimeout: () => 0, clearTimeout: none, performance, Date, Math, JSON, AbortController, AbortSignal, encodeURIComponent,
    WaxZone: { used() {}, get: () => p.zone }, waxHeaders: h => h, openNowPlaying: none, drawerTab: 'queue',
    BrowserPlayer: { udn: 'browser:x', press: () => false, comeHere: async () => true, position: () => null, untold: () => false, onState: none },
    Acts: { add: none }, playedEdge: () => 0, Asleep: { hasDevice: async () => true, far: () => false, halted: none, update: none }, Profiles: { heard: none, byMark: () => '' },
    Jam: { queue: none, runsHere: () => false, drawer: none, steps: () => null, mark: () => '' }, Sleep: any, Podcasts: any, Bookmarks: any, CoverColors: any, Playlists: any, PlayingIcon: any, Waveform: any, NowPlaying: any, Marquee: any, Keys: { keep: (at, draw) => draw() },
    likesSaid: none, drawLinks: none, artistLink: String, albumLink: t => t.album, Jumps: { drop: none, waits: () => false }, heartButton: () => '', isEpisode: () => false, shownTitle: t => t?.title || '', esc: String, say: String, rowKey: () => '',
    fmtDuration: String, holdPlace: (at, draw) => { draw(); return true; }, failureText: String, toast: none, DeviceKinds: { icon: () => '', of: () => '' }, _discTitle: () => '',
    fetch: (url, how) => { p.sent.push([url.replace('/api/player/', ''), JSON.parse(how.body)]); return new Promise(answer => p.held.push(s => answer({ ok: true, json: async () => s }))); },
    apiGet: url => new Promise(answer => p.asked.push({ url, answer })),
  };
  vm.runInNewContext(`${code};Object.assign(globalThis, { api: { _applyState, cycleRepeat, toggleShuffle, initSeekBar, _loadQueue, shown: () => _queueShown } });`, box);
  p.rest = async () => { for (let i = 0; i < 12; i++) await new Promise(r => setImmediate(r)); };
  return Object.assign(p, box.api);
}

const state = (more = {}) => ({
  renderer: { udn: 'A', name: 'A' }, zone: 'A', connected: true, track: { id: 1, duration: 300, title: 'one' }, index: 0, position: 290, playing: true,
  repeat: 'off', shuffle: false, queue_length: 3, queue_version: 3, volume: null, ...more,
});

test('two quick taps on Repeat are two steps', async () => {
  const p = page();
  p._applyState(state());
  p.cycleRepeat();
  p.cycleRepeat();
  await p.rest();
  assert.deepEqual(p.sent, [['repeat', { mode: 'all' }], ['repeat', { mode: 'one' }]]);
});

test('an answer from before a tap does not take it back', async () => {
  const p = page();
  p._applyState(state());
  p.cycleRepeat();
  await p.rest();
  p._applyState(state());  // a look that was on its way
  p.cycleRepeat();
  await p.rest();
  p.held[0](state({ repeat: 'all' }));  // to the first tap
  await p.rest();
  p.cycleRepeat();
  await p.rest();
  assert.deepEqual(p.sent.map(([, body]) => body.mode), ['all', 'one', 'off']);
  p.held[1](state({ repeat: 'one' }));
  p.held[2](state({ repeat: 'off' }));
  await p.rest();
  p._applyState(state({ repeat: 'all' }));  // changed elsewhere, later
  p.cycleRepeat();
  await p.rest();
  assert.equal(p.sent.at(-1)[1].mode, 'one');
});

for (const next of [true, false]) {
  test(next ? 'the next track begins under a finger on the bar: no jump in that one' : 'a finger on the bar: a jump where it lets go', async () => {
    const p = page();
    p._applyState(state());
    p.initSeekBar();
    const bar = p.el('np-seek');
    const finger = { button: 0, pointerId: 1, clientX: 80, preventDefault() {} };
    bar.on.pointerdown.forEach(fn => fn(finger));
    if (next) p._applyState(state({ track: { id: 2, duration: 200, title: 'two' }, index: 1, position: 0 }));
    bar.on.pointerup.forEach(fn => fn(finger));
    await p.rest();
    assert.deepEqual(p.sent, next ? [] : [['seek', { position: 240 }]]);
  });
}

test('the queue of the device before comes late: the one of the chosen device stays', async () => {
  const p = page();
  const line = title => ({ version: 3, index: 0, items: [{ entry: 1, id: 1, pos: 0, title, artist: '', album: '' }] });
  p._applyState(state());
  p.asked.length = 0;
  p._loadQueue(true);
  p.zone = 'B';
  p._loadQueue(true, true);
  const [ofA, ofB] = p.asked;
  ofB.answer(line('of B'));
  await p.rest();
  ofA.answer(line('of A'));
  await p.rest();
  assert.equal(p.shown().items[0].title, 'of B');
});
