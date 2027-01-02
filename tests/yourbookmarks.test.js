// How often "Your bookmarks" asks the server (static/js/yourbookmarks.js): run with `node --test tests/yourbookmarks.test.js` (CI: JavaScript job).
// The page's own code on a fake tab, a fake server and a clock of its own, so that minutes take none.
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const SRC = fs.readFileSync(path.join(__dirname, '../static/js/yourbookmarks.js'), 'utf8').split('\nActs.of(')[0];

function tab({ marks, ms, text = '', endInSight = true }) {
  let now = 1e6, timers = [], n = 0, html = '';
  const it = { asked: [], total: marks, text, away: new Set(), fails: false };
  const at = (f, d) => timers.push({ t: now + d, i: n++, f });
  const list = () => Array.from({ length: it.total }, (_, i) => i).filter(i => !it.away.has(i));
  const ctx = {
    Date: { now: () => now }, window: { scrollTo() {} }, document: { getElementById: id => (id === 'marks-rest' && html.includes('id="marks-rest"') ? {} : null), querySelector: () => null },
    apiGet: url => new Promise((done, no) => {
      it.asked.push(url);
      at(() => {
        if (it.fails) return no(new Error('away'));
        const s = Number(url.split('start=')[1]), all = list();
        done({ total: all.length, more: s + 50 < all.length, items: all.slice(s, s + 50).map(i => ({ id: `m${i}`, comment: `c${i}`, position: i, color: '', item: { title: 't', podcast_title: 'p' } })) });
      }, ms);
    }),
    Hello: { can: async () => true, forget() {} }, Podcasts: { drawTab: () => it.draw(), cover: () => '', onTab: () => true, showBookmarks() {} },
    shownTitle: e => e.title, fmtDuration: String, esc: String, rowKey: () => '', foldText: s => s.toLowerCase(), moreFailedHtml: () => 'again',
    IntersectionObserver: class { constructor(f) { this.f = f; } observe() { this.on = true; if (endInSight) at(() => this.on && this.f([{ isIntersecting: true }]), 16); } disconnect() { this.on = false; } },
  };
  const Y = vm.runInContext(`${SRC};YourBookmarks`, vm.createContext(ctx));
  it.Y = Y;
  it.draw = () => { html = Y.shows() ? Y.allHtml(it.text) : Y.sectionHtml(); Y.drawn(it.text); };
  it.lines = () => (html.match(/data-mark="/g) || []).length;
  it.html = () => html;
  it.run = async seconds => {
    const until = now + seconds * 1000;
    for (;;) {
      for (let i = 0; i < 6; i++) await new Promise(r => setImmediate(r));
      timers.sort((a, b) => a.t - b.t || a.i - b.i);
      if (!timers.length || timers[0].t > until) break;
      const x = timers.shift();
      now = x.t;
      x.f();
    }
    now = until;
  };
  return it;
}

for (const [name, opts] of Object.entries({ 'the end is in sight': {}, 'a search looks at all of them': { text: 'c' }, 'each answer takes a second': { text: 'c', ms: 1000 } })) {
  test(`500 bookmarks are read once, then it is quiet: ${name}`, async () => {
    const t = tab({ marks: 500, ms: 250, ...opts });
    t.draw();
    await t.run(5);
    t.Y.toggle();
    await t.run(60);
    assert.equal(t.lines(), 500);
    const asked = t.asked.length;
    assert.ok(asked <= 13, `${asked} questions for 10 pages`);
    await t.run(300);
    assert.equal(t.asked.length, asked);
  });
}

test('the tab is drawn again for another reason: the first page only, all of them when one was made or taken away elsewhere', async () => {
  const t = tab({ marks: 200, ms: 50 });
  t.draw();
  await t.run(5);
  t.Y.toggle();
  await t.run(20);
  let asked = t.asked.length;
  t.draw();
  await t.run(5);
  assert.equal(t.asked.length, asked + 1);
  t.away.add(120);
  asked = t.asked.length;
  t.draw();
  await t.run(5);
  assert.equal(t.lines(), 199);
  assert.ok(!t.html().includes('data-mark="m120"'));
  assert.ok(t.asked.length - asked <= 5);
});

test('one taken away between two pages leaves none out', async () => {
  const t = tab({ marks: 120, ms: 50, endInSight: false });
  t.draw();
  await t.run(5);
  t.Y.toggle();
  await t.run(5);
  t.away.add(10);
  t.Y.rest();
  await t.run(5);
  assert.ok(t.html().includes('data-mark="m50"'), 'the one that moved up between the pages');
  assert.ok(!t.html().includes('data-mark="m10"'));
});

test('a server away: nothing is asked by itself, and what was changed meanwhile is read later', async () => {
  const t = tab({ marks: 120, ms: 50, endInSight: false });
  t.draw();
  await t.run(5);
  t.Y.toggle();
  await t.run(5);
  t.Y.rest();
  await t.run(5);
  assert.equal(t.lines(), 100);
  t.fails = true;
  t.Y.changed();
  await t.run(60);
  const asked = t.asked.length;
  assert.equal(t.lines(), 100, 'what is there stays');
  t.fails = false;
  await t.run(60);
  assert.equal(t.asked.length, asked);
  t.draw();
  await t.run(5);
  assert.equal(t.asked.length, asked + 2, 'both pages, as the change could be in either');
});
