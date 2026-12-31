// The Now Playing screen's layout (static/js/np-layout.js): run with `node --test tests/np-layout.test.js` (CI: JavaScript job).
// The page's measures are faked: a title block of one line on a wide column, two on a narrow one.
const test = require('node:test');
const assert = require('node:assert/strict');
const L = require('../static/js/np-layout.js');

/** Measures like the page's: top bar 70, waveform 56 + times 20, buttons 84, volume row 48, meters 12 apart. */
function page({ oneLine = 150, twoLines = 200, breakAt = 520, top = 70 } = {}) {
  return () => ({
    top, scrub: 76, wave: 56, transport: 84, actions: 48, mg: 12, note: 0,
    infoAt: w => (w >= breakAt ? oneLine : twoLines),
  });
}

const solve = (W, H, stage = 'cover', measure = page()) => L.solve({ W, H, stage, measure });

/** The right column beside the cover, top to bottom: text, (meters,) buttons, volume and the room under it. */
function rightColumn(r, m) {
  return m.infoAt(r.panel) + m.transport + m.actions + 2 * r.gap + r.pad + (r.meters ? r.gap + r.meters : 0);
}

test('a laptop: two columns, the right one as tall as the cover and its waveform', () => {
  const m = page()();
  const r = solve(1280, 800);
  assert.equal(r.wide, true);
  assert.equal(r.aligned, true);
  assert.equal(r.panelH, r.art + r.gap + m.scrub);
  assert.ok(Math.abs(rightColumn(r, m) - r.panelH) <= 1, 'title at the top of the cover, volume level with the waveform');
  assert.ok(r.meters >= L.MIN_METERS, 'small meters in what the text leaves');
  // the cover, the gaps and the edges fill the width and fit the height
  assert.equal(r.gap * 3 + r.art + r.panel, 1280);
  assert.ok(70 + 2 * r.gap + r.panelH <= 800);
});

test('the text beside the cover on one line each (the details on the cover\'s other side): larger meters', () => {
  const before = solve(1280, 800, 'cover', page({ oneLine: 150 }));  // title, artist, album, facts and story
  const m = page({ oneLine: 85, twoLines: 85 })();
  const r = solve(1280, 800, 'cover', () => m);  // title, artist, album: one line each, at any width
  assert.ok(r.meters > before.meters, `${r.meters} <= ${before.meters}`);
  assert.ok(r.meters * L.METER * 2 + m.mg <= r.panel + 1, 'as wide as the column at most');
  assert.ok(Math.abs(rightColumn(r, m) - r.panelH) <= 1, 'still level with the cover and the waveform');
  assert.equal(r.split, false);
});

test('the volume row\'s middle level with the waveform\'s: the room under it', () => {
  const r = solve(1280, 800);
  assert.equal(r.pad, 76 - 56 / 2 - 48 / 2);
});

test('a phone: one column, the cover as wide as the text, everything fits the height', () => {
  const m = page()();
  const r = solve(390, 844);
  assert.equal(r.wide, false);
  assert.ok(r.art <= 390 - 2 * r.gap);
  assert.equal(r.panel, Math.max(r.art, 300));
  const used = 70 + 2 * r.gap + r.art + m.scrub + m.infoAt(r.panel) + m.transport + m.actions + 4 * r.gap;
  assert.ok(used <= 844 + 1, `${used} > 844`);
});

test('a tablet upright: one column, small meters only in room the cover cannot use', () => {
  const r = solve(768, 1024);
  assert.equal(r.wide, false);
  assert.equal(r.meters, 0, 'the cover is limited by the height: no meters at its expense');
  const tall = solve(600, 1600);
  assert.equal(tall.art, 600 - 2 * tall.gap, 'the cover as wide as the screen');
  assert.ok(tall.meters >= L.MIN_METERS, 'the room left: small meters');
});

test('no room for small meters: the cover keeps its size, the buttons stay with the volume', () => {
  const m = page({ oneLine: 230, twoLines: 230 })();
  const r = solve(1280, 720, 'cover', page({ oneLine: 230, twoLines: 230 }));
  assert.equal(r.wide, true);
  assert.equal(r.meters, 0);
  assert.equal(r.split, true);
  assert.equal(r.aligned, true);
  assert.ok(rightColumn(r, m) < r.panelH, 'the rest between the text and the buttons');
});

test('the drawer open beside a laptop screen: still two columns, the cover not squeezed', () => {
  const r = solve(860, 800);
  assert.equal(r.wide, true);
  assert.ok(r.panel >= L.MIN_PANEL);
  assert.ok(r.art >= 300);
});

test('a phone on its side: the small spacing, two halves', () => {
  const r = solve(844, 390, 'cover', page({ top: 56, oneLine: 100, twoLines: 130, breakAt: 400 }));
  assert.equal(r.gap, 10);
  assert.equal(r.halves, true);
  assert.equal(solve(1280, 500, 'meters').halves, undefined);
  assert.ok(!solve(560, 500, 'cover', page({ top: 56, oneLine: 100, twoLines: 130, breakAt: 200 })).halves, 'the rest is higher than the cover');
});

test('big meters: beside the rest on a wide screen, across the top on a phone', () => {
  const wide = solve(1920, 1080, 'meters');
  assert.equal(wide.wide, true);
  assert.ok(wide.big > 900);
  const phone = solve(390, 844, 'meters');
  assert.equal(phone.across, true);
  assert.equal(phone.big, Math.floor(((390 - 2 * phone.gap - 12) / 3.1) * 3.1 + 12));
});

test('big meters never vanish: a long title on a short screen takes a smaller spacing first', () => {
  const r = solve(1280, 720, 'meters', page({ oneLine: 230, twoLines: 280, breakAt: 900 }));
  assert.ok(r.big > 0);
  assert.ok(r.gap < L.gap(1280, 720, true), 'a smaller spacing');
});

test('the spacing: larger on larger screens, within its limits', () => {
  assert.equal(L.gap(1280, 800, true), 58);
  assert.equal(L.gap(3440, 1440, true), 80);
  assert.equal(L.gap(390, 844, false), 29);
  assert.equal(L.gap(844, 390, true), 10);
  assert.equal(L.gap(1280, 800, true, 0.5), 29);
});

test('an episode has no small meters, whatever the room: the columns stay level', () => {
  const m = { ...page()(), none: true };
  for (const [W, H] of [[1280, 800], [820, 1180], [390, 844]]) {
    const r = solve(W, H, 'cover', () => m);
    assert.equal(r.meters, 0);
    if (r.wide) assert.ok(rightColumn(r, m) <= r.panelH + 1);
  }
});

test("an episode's meters: there, on their way, or never", () => {
  const says = (t, chosen, kept = false) => Object.values(L.episode(t, chosen, kept)).join(' ');
  assert.equal(says({ meters: true, meters_coming: false }, 'cover'), 'cover there there');
  assert.equal(says({ meters: true }, 'meters'), 'meters there there');
  assert.equal(says({ meters: false, meters_coming: true }, 'cover'), 'cover kept kept');
  assert.equal(says({ meters: false, meters_coming: true }, 'meters'), 'cover none kept');
  assert.equal(says({ meters: false, meters_coming: false }, 'cover'), 'cover none none');
  assert.equal(says({}, 'meters'), 'cover none none', 'an older server');
  assert.equal(says({ meters: false, meters_coming: false }, 'cover', true), 'cover kept kept', 'they do not come after all: nothing moves');
});
