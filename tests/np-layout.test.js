// The Now Playing screen's layout (static/js/np-layout.js): run with `node --test tests/np-layout.test.js` (CI: JavaScript job).
// The page's measures are faked: a title block of one line on a wide column, two on a narrow one.
const test = require('node:test');
const assert = require('node:assert/strict');
const L = require('../static/js/np-layout.js');

/** Measures like the page's: top bar 70, waveform 56 + times 20, buttons 84 (324 wide at least), volume row 48, meters 12 apart. */
function page({ oneLine = 150, twoLines = 200, breakAt = 520, top = 70 } = {}) {
  return () => ({
    top, scrub: 76, wave: 56, waveMost: 80, bar: true, transport: 84, buttons: 324, actions: 48, mg: 12, note: 0,
    infoAt: w => (w >= breakAt ? oneLine : twoLines),
  });
}

const solve = (W, H, stage = 'cover', measure = page()) => L.solve({ W, H, stage, measure });

/** The right column beside the cover, top to bottom: text, (meters,) buttons, (the volume's row); each gap the least there is. */
function rightColumn(r, m) {
  return m.infoAt(r.panel) + (r.meters ? r.block + r.meters : 0) + r.block + m.transport + (r.row ? 0 : r.block + m.actions);
}

test('a laptop: two columns, the right one as tall as the cover, the waveform under both', () => {
  const m = page()();
  const r = solve(1280, 800);
  assert.deepEqual([r.wide, r.under, r.row, r.aligned, r.block], [true, true, true, true, 28]);
  assert.equal(r.panelH, r.art);
  assert.equal(r.wave, 80);
  assert.equal(70 + 3 * r.gap + r.art + 20 + r.wave, 800, 'the cover as large as the height allows');
  assert.equal(r.gap * 3 + r.art + r.panel, 1280);
  assert.ok(r.meters >= L.MIN_METERS, 'small meters in what the text leaves');
  assert.ok(rightColumn(r, m) <= r.art + 1);
});

test('the meters as high as the room between the text and the buttons, and never wider than the column', () => {
  const m = page({ oneLine: 85, twoLines: 85 })();
  const tall = solve(1600, 760, 'cover', () => m);
  assert.ok(Math.abs(rightColumn(tall, m) - tall.art) <= 1, 'all of the height');
  const narrow = solve(1180, 900, 'cover', () => m);
  assert.ok(Math.abs(narrow.meters * L.METER * 2 + m.mg - narrow.panel) <= 4, 'all of the width');
  assert.ok(rightColumn(narrow, m) < narrow.art);
});

test('the volume in the top bar where the device keeps its place beside it, else in a row of its own', () => {
  const m = { ...page()(), bar: false };
  assert.equal(solve(1100, 800).row, true);
  const r = solve(1100, 800, 'cover', () => m);
  assert.deepEqual([r.wide, r.row], [true, false]);
  assert.ok(rightColumn(r, m) <= r.art + 1, 'its row fits beside the cover');
  const none = solve(1100, 800, 'cover', () => ({ ...m, actions: 0 }));
  assert.deepEqual([none.art, none.panel, none.wave], [r.art, r.panel, r.wave], 'without a volume nothing else moves');
});

test('the buttons and the heart always fit the right column', () => {
  for (const [W, H] of [[1100, 1000], [1180, 900], [1280, 1000], [1440, 1200]]) {
    const r = solve(W, H, 'cover', () => ({ ...page()(), buttons: 400 }));
    if (r.row) assert.ok(r.panel >= 400 + 112, `${W}x${H}: ${r.panel}`);
  }
});

test('a phone: one column, the cover as wide as the text, everything fits the height', () => {
  const m = page()();
  const r = solve(390, 844);
  assert.equal(r.wide, false);
  assert.ok(r.art <= 390 - 2 * r.gap);
  assert.equal(r.panel, Math.max(r.art, 300));
  const used = 70 + 2 * r.gap + r.art + 20 + r.wave + m.infoAt(r.panel) + m.transport + m.actions + 4 * r.gap;
  assert.ok(used <= 844 + 1, `${used} > 844`);
});

test('one column: the waveform takes the room that is left, and a little of the cover; on a tight screen it stays as it was', () => {
  const m = page({ oneLine: 85, twoLines: 85 })();
  const low = { ...m, waveMost: 56 };
  for (const [W, H] of [[390, 844], [430, 932], [375, 667], [820, 1180]]) {
    const before = solve(W, H, 'cover', () => low), r = solve(W, H, 'cover', () => m);
    assert.ok(r.wave >= 56 && r.wave <= 80, `${W}x${H}: ${r.wave}`);
    assert.ok(r.art >= Math.floor(before.art * 0.95), `${W}x${H}: ${r.art} of ${before.art}`);
    assert.ok(r.wave === 80 || r.art <= Math.ceil(before.art * 0.95) + 1 || r.art === before.art, 'all that it may have');
  }
  const more = solve(390, 844, 'cover', () => ({ ...m, actions: 0 }));
  assert.ok(more.art >= solve(390, 844, 'cover', () => m).art, 'without a volume its place goes to the cover');
});

test('a tablet upright: one column, small meters only in room the cover cannot use', () => {
  const r = solve(768, 1024);
  assert.equal(r.wide, false);
  assert.equal(r.meters, 0, 'the cover is limited by the height: no meters at its expense');
  const tall = solve(600, 1600);
  assert.equal(tall.art, 600 - 2 * tall.gap, 'the cover as wide as the screen');
  assert.ok(tall.meters >= L.MIN_METERS, 'the room left: small meters');
});

test('no room for small meters: none, the rest stays as it is', () => {
  const m = page({ oneLine: 290, twoLines: 290 })();
  const r = solve(1280, 720, 'cover', () => m);
  assert.deepEqual([r.wide, r.meters, r.aligned], [true, 0, true]);
  assert.ok(rightColumn(r, m) < r.panelH);
});

test('the drawer open beside a laptop screen: still two columns, the cover not squeezed', () => {
  const r = solve(860, 800);
  assert.equal(r.wide, true);
  assert.ok(r.panel >= L.MIN_PANEL);
  assert.ok(r.art >= 280, `${r.art}`);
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
