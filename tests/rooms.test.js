// Run: node --test tests/rooms.test.js
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const Rooms = require('../static/js/rooms.js');

const MIN = 60 * 1000, NOW = 1e12;
const [KITCHEN, LIVING] = ['uuid:kitchen', 'uuid:living'];
const answer = (playing, over = {}) => ({
  queue_auto: true, known: true, devices: [LIVING, KITCHEN].map(udn => ({ udn, name: udn, playing: playing.includes(udn), ours: true })), ...over,
});
const pick = (a, over = {}) => Rooms.pick(a, { at: 'browser:me', played: 0, now: NOW, ...over });

test('the room that plays is shown', () => {
  assert.equal(pick(answer([KITCHEN])), KITCHEN);
  assert.equal(pick(answer([KITCHEN]), { at: LIVING }), KITCHEN, 'also from a room that does not play');
  assert.equal(pick(answer([KITCHEN]), { at: '' }), KITCHEN);
});

test('several play: the one last shown here, else the one chosen last, which the server says first', () => {
  assert.equal(pick(answer([LIVING, KITCHEN]), { at: KITCHEN }), '', 'it stays');
  assert.equal(pick(answer([LIVING, KITCHEN])), LIVING);
});

test('it stays where it was', () => {
  assert.equal(pick(answer([])), '', 'nothing plays');
  assert.equal(pick(null), '', 'no answer in time');
  assert.equal(pick(answer([KITCHEN], { known: false })), '', 'the server has just started');
  assert.equal(pick(answer([KITCHEN], { queue_auto: false })), '', 'another setting');
});

test('music of its own keeps this browser on itself for 15 minutes', () => {
  assert.equal(pick(answer([KITCHEN]), { played: NOW - 2000 }), '');
  assert.equal(pick(answer([KITCHEN]), { played: NOW - 14 * MIN }), '');
  assert.equal(pick(answer([KITCHEN]), { played: NOW - 15 * MIN }), KITCHEN);
  assert.equal(pick(answer([KITCHEN]), { played: NOW + 60 * MIN }), KITCHEN, 'a clock that was wrong does not keep it for ever');
});

/** A tab of the browser whose localStorage is `store`. */
function tab(store, over = {}, said = {}) {
  const box = {
    localStorage: { getItem: k => store[k] ?? null, setItem: (k, v) => { store[k] = v; }, removeItem: k => { delete store[k]; } },
    crypto, Uint8Array, Date, Math, Number, Promise, setTimeout: (fn, ms, v) => setTimeout(fn, Math.min(ms, 50), v),
    BrowserPlayer: { started: Promise.resolve(), playing: () => false }, ...over,
  };
  const js = f => fs.readFileSync(path.join(__dirname, '../static/js', f), 'utf8');
  vm.runInNewContext(`${js('api.js')}\napiGet = async () => (${JSON.stringify(answer([KITCHEN], said))});\n${js('rooms.js')}\nthis.zone = WaxZone; this.rooms = Rooms;`, box);
  return box;
}

test('a tab that opens on another room leaves the open ones where they are', async () => {
  const store = { 'wp.zone': LIVING };
  const first = tab(store), second = tab(store);
  await second.rooms.asOpened();
  assert.equal(second.zone.get(), KITCHEN);
  assert.equal(first.zone.get(), LIVING);
  assert.equal(tab(store).zone.get(), KITCHEN, 'the one last shown, for the next one');
  first.zone.set('uuid:bath');  // chosen by hand: for every tab, as always
  assert.deepEqual([first.zone.get(), second.zone.get()], ['uuid:bath', 'uuid:bath']);
});

test('music that goes on here as the page opens keeps it here', async () => {
  let playing = false;
  const started = new Promise(done => setTimeout(() => { playing = true; done(); }, 10));
  const page = tab({ 'wp.zone': 'browser:me' }, { BrowserPlayer: { started, playing: () => playing } });
  await page.rooms.asOpened();
  assert.equal(page.zone.get(), 'browser:me');
  const slow = tab({ 'wp.zone': 'browser:me' }, { BrowserPlayer: { started: new Promise(() => {}), playing: () => false } });
  await slow.rooms.asOpened();
  assert.equal(slow.zone.get(), 'browser:me', 'not known in time: it stays');
});

test('a device chosen while the question is out stays, and a full storage stops nothing', async () => {
  const page = tab({ 'wp.zone': LIVING });
  const asked = page.rooms.asOpened();
  page.zone.set('uuid:bath');
  await asked;
  assert.equal(page.zone.get(), 'uuid:bath');
  const store = { 'wp.zone': LIVING, 'wp.browserId': 'client-0123456789' };
  const full = tab(store);
  full.localStorage.setItem = () => { throw new Error('QuotaExceededError'); };
  await full.rooms.asOpened();
  assert.equal(full.zone.get(), LIVING);
});

test('with another setting the page waits for nothing else', { timeout: 2000 }, async () => {
  const page = tab({ 'wp.zone': LIVING }, { BrowserPlayer: { started: new Promise(() => {}), playing: () => false }, setTimeout() {} }, { queue_auto: false });
  await page.rooms.asOpened();  // no time limit here: it would never end
  assert.equal(page.zone.get(), LIVING);
});
