// AIFF in a browser that does not play it (static/js/pcm-player.js): the real player on a pretend AudioContext and server, with invented files.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const code = fs.readFileSync(path.join(__dirname, '..', 'static/js/pcm-player.js'), 'utf8');
const RATE = 8000;

/** One channel of silence, 16 bit. `says`: the seconds in the header, `holds`: the seconds that are there. */
function aiff(says, holds = says) {
  const b = Buffer.alloc(54 + holds * RATE * 2);
  b.write('FORM', 0); b.writeUInt32BE(b.length - 8, 4); b.write('AIFFCOMM', 8); b.writeUInt32BE(18, 16);
  b.writeUInt16BE(1, 20); b.writeUInt32BE(says * RATE, 22); b.writeUInt16BE(16, 26);
  b.writeUInt16BE(16383 + 12, 28); b.writeUInt16BE((RATE << 3) & 0xffff, 30);  // 8000 as an 80 bit number: 1.953125 x 2^12
  b.write('SSND', 38); b.writeUInt32BE(8 + holds * RATE * 2, 42);
  return b;
}

function page(files) {
  const p = { asked: [], held: {}, sources: [], line: null };
  class Ctx {
    constructor() { this.state = 'running'; this.currentTime = 0; p.ctx = this; }
    createGain() { return { gain: { value: 1 }, connect() {} }; }
    createBuffer(c, n) { return { n, getChannelData: () => new Float32Array(n) }; }
    createBufferSource() {
      const s = { connect() {}, stop() { s.stopped = true; }, start(at) { s.begins = at; s.ends = at + s.buffer.n / RATE; p.sources.push(s); } };
      return s;
    }
  }
  const box = {
    window: { AudioContext: Ctx }, EventTarget, Event, DOMException, AbortController, DataView, Uint8Array, Float32Array, String, Math, Number, Array, Promise, Error, setTimeout,
    fetch: async (url, { headers }) => {
      const [, from, to] = headers.Range.match(/bytes=(\d+)-(\d+)/).map(Number);
      p.asked.push([url, from, to]);
      await p.held[url];
      const all = files[url];
      if (to < from || from >= all.length) return { ok: false, status: 416 };
      const part = all.subarray(from, to + 1);
      return { ok: true, status: 206, arrayBuffer: async () => new Uint8Array(part).buffer, body: p.line ? p.line(part) : new Blob([part]).stream() };
    },
  };
  vm.runInNewContext(`${code};globalThis.P = PcmPlayer;`, box);
  p.el = new box.P();
  p.heard = [];
  for (const name of ['play', 'playing', 'pause', 'ended', 'error']) p.el.addEventListener(name, () => p.heard.push(name));
  p.rest = async () => { for (let i = 0; i < 20; i++) await new Promise(r => setImmediate(r)); };
  p.until = async t => {  // the clock goes on: what has been played is over
    p.ctx.currentTime = t;
    for (const s of p.sources.filter(x => !x.stopped && !x.over && x.ends <= t)) { s.over = true; s.onended(); }
    await p.rest();
  };
  return p;
}

test('a file from its start to its end', async () => {
  const p = page({ a: aiff(3) });
  p.el.src = 'a';
  await p.el.play();
  await p.rest();
  assert.equal(p.el.duration, 3);
  await p.until(1);
  assert.deepEqual([p.el.ended, p.el.paused], [false, false]);
  await p.until(4);
  assert.deepEqual([p.el.ended, p.el.currentTime, p.heard.at(-1)], [true, 3, 'ended']);
});

test('another file is picked while the first one is still loading: that one plays', async () => {
  const p = page({ a: aiff(3), b: aiff(5) });
  let come, comeToo;
  p.held.a = new Promise(r => { come = r; });
  p.held.b = new Promise(r => { comeToo = r; });
  p.el.src = 'a';
  const first = p.el.play();
  await p.rest();
  p.el.src = 'b';
  const second = p.el.play();
  await p.rest();
  come();
  await p.rest();
  comeToo();
  await Promise.all([first, second]);
  await p.rest();
  assert.deepEqual([p.el.duration, p.el.paused, p.heard], [5, false, ['play', 'playing']]);
});

test('the file before it was gone, and says so late: the present one plays all the same', async () => {
  const p = page({ a: Buffer.alloc(0), b: aiff(5) });
  let come;
  p.held.a = new Promise(r => { come = r; });
  p.el.src = 'a';
  p.el.play();
  await p.rest();
  p.el.src = 'b';
  come();
  await p.el.play();
  await p.rest();
  assert.deepEqual([p.el.error, p.el.paused], [null, false]);
});

test('Pause while the file is still loading counts', async () => {
  const p = page({ a: aiff(3) });
  let come;
  p.held.a = new Promise(r => { come = r; });
  p.el.src = 'a';
  const asked = p.el.play();
  await p.rest();
  p.el.pause();
  come();
  await asked;
  await p.rest();
  assert.deepEqual([p.el.paused, p.heard], [true, []]);
  await p.el.play();
  await p.rest();
  assert.equal(p.el.paused, false);
});

test('a file that holds less than its header says ends where its sound ends', async () => {
  const p = page({ a: aiff(40, 2) });
  p.el.src = 'a';
  await p.el.play();
  await p.rest();
  await p.until(1);
  assert.equal(p.el.ended, false);
  await p.until(3);
  assert.deepEqual([p.el.ended, p.heard.at(-1)], [true, 'ended']);
});

test('a seek to the very end is the end, not an error', async () => {
  const p = page({ a: aiff(3) });
  p.el.src = 'a';
  await p.el.play();
  await p.rest();
  p.el.currentTime = 3;
  await p.rest();
  assert.deepEqual([p.el.ended, p.el.error, p.heard.includes('error')], [true, null, false]);
  assert.ok(p.asked.every(([, from, to]) => to >= from));
});

test('the line stands still for longer than what is here: silence, and then the music goes on where it was', async () => {
  const p = page({ a: aiff(12) });
  let come;
  const again = new Promise(r => { come = r; });
  p.line = part => new ReadableStream({
    async start(c) {
      c.enqueue(new Uint8Array(part.subarray(0, 2 * RATE * 2)));
      await again;
      c.enqueue(new Uint8Array(part.subarray(2 * RATE * 2)));
      c.close();
    },
  });
  p.el.src = 'a';
  await p.el.play();
  await p.rest();
  await p.until(1);
  assert.equal(p.el.readyState, 4);
  await p.until(7);
  assert.deepEqual([p.el.currentTime, p.el.readyState, p.el.ended], [2, 2, false], 'it waits at 2 seconds');
  come();
  await p.rest();
  const late = p.sources.slice(2).map(s => s.begins);
  assert.ok(late.length > 4 && late.every((at, i) => at >= (i ? late[i - 1] + 0.999 : 7)), `one after the other: ${late}`);
  await p.until(8.08);
  assert.deepEqual([Math.round(p.el.currentTime), p.el.readyState], [3, 4]);
  p.held.a = new Promise(() => {});
  p.el.currentTime = 9;
  assert.equal(p.el.readyState, 1, 'a jump, and nothing is here yet');
});
