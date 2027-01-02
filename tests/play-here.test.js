// The page as a player (static/js/browser-player.js) follows the cases of every client that plays: shared/cases/play-here.json. A pretend <audio>, no sound.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const root = path.join(__dirname, '..');
const { cases } = JSON.parse(fs.readFileSync(path.join(root, 'shared/cases/play-here.json'), 'utf8'));
const code = fs.readFileSync(path.join(root, 'static/js/browser-player.js'), 'utf8');

class Audio {
  constructor() { Object.assign(this, { src: '', paused: true, ended: false, currentTime: 0, duration: 200, volume: 1, readyState: 4, on: {} }); }
  addEventListener(name, fn) { (this.on[name] ||= []).push(fn); }
  removeAttribute() { this.src = ''; }
  load() { Object.assign(this, { currentTime: 0, ended: false, paused: true }); Audio.last = this; }
  play() { this.paused = false; return Promise.resolve(); }
  pause() { this.paused = true; }
  canPlayType() { return 'maybe'; }
  end() { Object.assign(this, { ended: true, paused: true }); this.on.ended?.forEach(fn => fn({ target: this })); }
}

/** The page, whose syncs are answered by hand. */
function page() {
  const made = [];
  let answer = { active: false };
  let said = null;
  let due = null;
  let meanwhile = null;
  const store = { getItem: () => 'client-0123456789', setItem() {} };
  const listen = { addEventListener() {} };
  const box = {
    Audio: class extends Audio { constructor() { super(); made.push(this); } },
    PcmPlayer: class { static unlock() {} }, Rooms: { playedHere() {} }, WAX_CLIENT: 'client-0123456789', WaxZone: { used() {}, get: () => 'browser:client-0123456789' }, waxHeaders: h => h,
    localStorage: store, sessionStorage: store, navigator: { userAgent: 'Chrome/1 Linux', maxTouchPoints: 0 }, crypto, AbortController, Uint8Array, Number, Date, JSON, MediaError: {},
    window: listen, document: { ...listen, hidden: false }, toast() {}, playerState: null, clearTimeout() {}, setTimeout: (fn, ms) => { if (ms !== 5000) due = fn; return 1; },
    fetch: (url, how) => {
      said = JSON.parse(how.body).report;
      if (said.uri && said.uri === answer.next_uri) answer = { ...answer, uri: said.uri, next_uri: '' };  // as the server: it moved on by itself
      const old = answer;
      meanwhile?.();
      meanwhile = null;
      return Promise.resolve({ ok: true, json: () => Promise.resolve(old) });
    },
  };
  vm.runInNewContext(code, box);
  const rest = () => new Promise(r => setImmediate(r));
  return {
    async sync(a) { if (a) answer = a; await rest(); due?.(); await rest(); await rest(); },
    said: () => said,
    /** Between the next question and its answer. */
    meanwhile(fn) { meanwhile = fn; },
    /** What is heard: the one of the two elements that has the track. */
    heard: uri => made.find(el => el.src === uri) || made.find(el => el.src) || made[1],
    playing: () => made.filter(el => el.src && !el.paused),
  };
}

for (const c of cases) {
  test(`the page: ${c.name}`, async () => {
    const p = page();
    await p.sync({ active: false });
    let uri = '';
    for (const [n, step] of c.steps.entries()) {
      const where = `step ${n + 1}`;
      if (step.answer) { await p.sync(step.answer); uri = step.answer.uri || ''; }
      if (step.goes) p.heard(uri).currentTime = step.goes;
      if (step.ends) p.heard(uri).end();
      if (step.hears) {
        const el = p.heard(step.hears.uri);
        assert.equal(el.src, step.hears.uri, where);
        assert.equal(p.playing().length, step.hears.playing ? 1 : 0, `${where}: plays`);
        if (step.hears.uri) assert.equal(el.currentTime, step.hears.at, `${where}: at`);
        uri = step.hears.uri;
      }
      if (step.says) {
        await p.sync();
        for (const [k, v] of Object.entries(step.says)) assert.equal(p.said()[k], v, `${where}: says ${k}`);
      }
    }
  });
}

test('the page: a track that ends between a question and its answer does not come back', async () => {
  const p = page();
  await p.sync({ active: false });
  const { answer } = cases.find(c => c.name.startsWith('The next track follows')).steps[0];
  await p.sync(answer);
  p.meanwhile(() => p.heard(answer.uri).end());
  await p.sync();
  assert.equal(p.playing().length, 1);
  assert.equal(p.playing()[0].src, answer.next_uri);
  await p.sync();  // then the server knows
  assert.equal(p.said().uri, answer.next_uri);
  assert.equal(p.playing()[0].src, answer.next_uri);
});

test('the page says back the numbers of the last answer: a server that started again needs them to let the music go on', async () => {
  const p = page();
  await p.sync({ active: true, cmd: 4, uri: '/media/1.flac?e=a', load: 2, position: 0, next_uri: '', want: 'PLAYING', seek: { seq: 7, to: 30 }, volume: null });
  await p.sync();
  assert.deepEqual([p.said().cmd, p.said().load, p.said().seek], [4, 2, 7]);
});
