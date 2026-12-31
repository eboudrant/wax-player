// @ts-check
// The page of a jam's guest (static/guest/), as the entrance sends it (server/door.py), with a pretend jam behind it. What the entrance itself lets
// through is tested in tests/test_jam_guests.py.
const fs = require('node:fs'), path = require('node:path');
const { test, expect } = require('@playwright/test');

const GUEST = path.join(__dirname, '../../static/guest'), CODE = 'a'.repeat(43);
const file = name => fs.readFileSync(path.join(GUEST, name), 'utf8');
/** The colours that the entrance writes into the style (`_colors` in server/door.py): without them no rule that has one counts. */
function colors() {
  const design = path.join(GUEST, '../wax-design'), said = {};
  const read = css => { for (const [, name, value] of css.matchAll(/(--wx-[\w-]+):\s*([^;]+);/g)) said[name] = value; };
  read(fs.readFileSync(path.join(design, 'tokens.css'), 'utf8'));
  read(fs.readFileSync(path.join(design, 'themes/black-hifi.css'), 'utf8').split('}')[0]);
  const value = v => (v.startsWith('var(') ? value(said[v.slice(4, -1)]) : v);
  const used = new Set([...file('page.css').matchAll(/var\(--([\w-]+)/g)].map(m => m[1]).filter(n => said[`--wx-${n}`]));
  return `html { ${[...used].map(n => `--${n}: ${value(said[`--wx-${n}`])};`).join(' ')} }`;
}
const line = (item, by, title, artist = 'Velda Marrow') => ({ item, by, title, artist, cover: '' });
const refused = (status, why, error) => ({ status, json: { why, error } });

/** The jam behind the page. `asked`: what the page asked for, in order. */
async function jam(page, { inside = false } = {}) {
  const s = {
    inside, over: false, away: false, slow: 0, some: [{ song: 'w5', title: 'Gravel Season', artist: 'Copperwick', cover: '' }], line: true, asked: [], playing: true, may_skip: false, now: line(1, 0, 'Pylon Garden'), next: [line(2, 0, 'Static for Two')],
    people: [{ number: 0, name: 'Sam', letter: 'S', color: 'host' }, { number: 1, name: '<i>Lea</i>', letter: 'L', color: 'sky' }],
  };
  const answer = (what, body, url) => {
    if (what === 'look') return s.over || body.code !== CODE ? refused(403, 'code', 'old') : { json: { host: 'Sam' } };
    if (what === 'join') { if (!body.name) return refused(400, 'name', 'A name has 1 to 20 letters.'); s.inside = true; return { json: { ok: true } }; }
    if (s.away) return refused(401, 'away', 'You are no longer in this jam.');
    if (!s.inside || s.over) return refused(401, 'out', 'You are not in a jam here.');
    if (what === 'now') return { json: { host: 'Sam', you: 1, people: s.people, now: s.now, next: s.next, playing: s.playing, may_skip: s.may_skip, ends_in: 900 } };
    if (what === 'search') return { json: { songs: url.searchParams.get('q') === 'none' ? [] : [{ song: 'w1', title: '<b>Hush</b>', artist: 'Tin Aquarium', cover: '' }] } };
    if (what === 'some') return { json: { songs: s.some } };
    if (what === 'add') { s.next.push(line(9, 1, '<b>Hush</b>', 'Tin Aquarium')); return { json: { ok: true, item: 9 } }; }
    if (what === 'take') s.next = s.next.filter(x => x.item !== body.item);
    if (what === 'leave') s.inside = false;
    return { json: { ok: true } };
  };
  await page.route('**/jam', r => r.fulfill({ contentType: 'text/html', body: file('page.html') }));
  await page.route('**/jam/**', async r => {
    const url = new URL(r.request().url()), what = url.pathname.replace('/jam/', '');
    if (what.startsWith('page.')) return r.fulfill({ contentType: what.endsWith('js') ? 'text/javascript' : 'text/css', body: file(what).replace('/*colors*/', colors) });
    if (what.startsWith('font/')) return r.abort();
    if (!s.line) return r.abort();
    const body = r.request().postDataJSON();
    if (!['now', 'some'].includes(what)) s.asked.push([what, body || url.search]);
    const said = answer(what, body, url);
    if (what === 'now' && s.slow) await new Promise(done => setTimeout(done, s.slow));
    return r.fulfill(said);
  });
  page.on('dialog', d => d.accept());
  return s;
}

const plus = page => page.locator('#found .add');

test('a guest of a jam comes in with the code, which leaves the address', async ({ page }) => {
  const s = await jam(page);
  await page.goto(`/jam#${CODE}`);
  await expect(page.locator('#join h1')).toHaveText("Sam's jam");
  expect(page.url()).toMatch(/\/jam$/);
  await page.getByRole('button', { name: 'Join' }).click();
  await expect(page.locator('#join-says')).toHaveText('A name has 1 to 20 letters.');
  await page.getByLabel('Your name').fill('Lea');
  await expect(page.getByLabel('Your name'), 'one ring, not two').toHaveCSS('outline-width', '1px');
  await page.keyboard.press('Enter');
  await expect(page.locator('#jam h1')).toHaveText("Sam's jam");
  await expect(page.locator('#now')).toContainText('Velda Marrow\u00a0· plays now');
  const once = s.asked[1][1].once;
  expect(once, 'asked twice, one guest').toMatch(/^[0-9a-f]{32}$/);
  expect(s.asked).toEqual([['look', { code: CODE }], ['join', { code: CODE, name: '', once }], ['join', { code: CODE, name: 'Lea', once }]]);
  expect(await page.evaluate(() => [localStorage.length, sessionStorage.length])).toEqual([0, 0]);
  await page.reload();
  await expect(page.locator('#jam h1'), 'the pass is enough').toBeVisible();
});

test('without a code, or with an old one, a guest of a jam is told what to do', async ({ page }) => {
  await jam(page);
  await page.goto('/jam');
  await expect(page.locator('#closed h1')).toHaveText('Scan the code');
  await page.goto('about:blank');
  await page.goto('/jam#old');
  await expect(page.locator('#closed h1')).toHaveText('This code is over');
  await expect(page.locator('#again')).toBeHidden();
  await expect(page.locator('#closed h1')).toBeFocused();
  await expect(page.locator('#closed h1')).toHaveCSS('outline-style', 'none');
  await page.evaluate(code => { location.hash = code; }, CODE);  // the camera opens the new one where the page is already
  await expect(page.locator('#join h1')).toHaveText("Sam's jam");
  expect(page.url()).toMatch(/\/jam$/);
});

test('a guest of a jam searches, adds a song and takes it back; names and titles are text', async ({ page }) => {
  const s = await jam(page, { inside: true });
  await page.goto('/jam');
  await expect(page.locator('#next button'), "another's song has no cross").toHaveCount(0);
  await expect(page.locator('#found .title'), 'something to begin with').toHaveText(['Gravel Season']);
  await page.getByLabel('Search the music here').fill('h');
  await page.getByLabel('Search the music here').fill('hush');
  await expect(page.locator('#found .title')).toHaveText(['<b>Hush</b>']);
  s.slow = 700;
  await plus(page).focus();
  await page.keyboard.press('Enter');
  await page.waitForTimeout(200);
  await plus(page).click({ force: true });  // the second tap comes before the tick
  await expect(plus(page)).toHaveAttribute('aria-disabled', 'true');
  await expect(plus(page)).toHaveAccessibleName('<b>Hush</b> is added');
  await expect(plus(page)).toBeFocused();
  s.slow = 0;
  await expect(plus(page)).toHaveAccessibleName('<b>Hush</b> is added');
  await expect(page.locator('#mine')).toHaveText('<i>Lea</i>, one of your songs is waiting');
  await expect(page.locator('main b, main i')).toHaveCount(0);
  await page.getByRole('button', { name: 'Take <b>Hush</b> out' }).click();
  await expect(plus(page)).not.toHaveAttribute('aria-disabled');
  await expect(page.locator('#next h2'), 'the row is gone').toBeFocused();
  expect(s.asked).toEqual([['search', '?q=hush'], ['add', { song: 'w1' }], ['take', { item: 9 }]]);
  await page.getByLabel('Search the music here').fill('none');
  await expect(page.locator('#found .none')).toHaveText('Nothing found');
  await page.getByLabel('Search the music here').fill('');
  await expect(page.locator('#found .title')).toHaveText(['Gravel Season']);
  await expect(page.locator('#says')).toHaveText('');
  await expect(page.locator('#heard')).toHaveText('<b>Hush</b> is added');
});

test('a guest of a jam with nothing to suggest sees no empty list', async ({ page }) => {
  const s = await jam(page, { inside: true });
  s.some = [];
  await page.goto('/jam');
  await expect(page.locator('#next .title')).toHaveText(['Static for Two']);
  await page.waitForTimeout(300);
  await expect(page.locator('#found')).toBeHidden();
  await page.locator('#search').fill('hush');
  await expect(page.locator('#found .title')).toHaveText(['<b>Hush</b>']);
});

test('a guest of a jam skips only where the host allows it, and the page says why nothing plays', async ({ page }) => {
  const s = await jam(page, { inside: true });
  await page.goto('/jam');
  await expect(page.locator('#now .title')).toHaveText('Pylon Garden');
  await expect(page.locator('#now .round')).toHaveCount(0);
  s.may_skip = true;
  await page.getByRole('button', { name: 'Skip Pylon Garden' }).click();
  expect(s.asked).toEqual([['skip', { item: 1 }]]);
  s.playing = false;
  await expect(page.locator('#now')).toContainText('paused');
  await expect(page.locator('#now .round')).toHaveCount(0);
  s.now = null;
  await expect(page.locator('#now')).toHaveText('Sam has to start the music');
});

test('the end of a jam, a lost connection, and leaving', async ({ page }) => {
  const s = await jam(page, { inside: true });
  await page.goto('/jam');
  await expect(page.locator('#jam')).toBeVisible();
  s.line = false;
  await expect(page.locator('#says')).toHaveText('No connection. Trying again.', { timeout: 8000 });
  await expect(page.locator('#jam')).toBeVisible();
  s.line = true;
  await expect(page.locator('#says')).toHaveText('', { timeout: 8000 });
  s.over = true;
  await page.locator('#found .add').click();
  await expect(page.locator('#closed h1')).toHaveText('This jam is over', { timeout: 8000 });
  await page.waitForTimeout(500);
  await expect(page.locator('#closed h1'), 'and it stays').toHaveText('This jam is over');
  s.over = false;
  s.away = true;
  await page.reload();
  await expect(page.locator('#closed h1')).toHaveText('You are no longer in this jam');
  s.away = false;
  await page.reload();
  await page.getByRole('button', { name: 'Leave the jam', exact: true }).click();
  await expect(page.locator('#closed h1')).toHaveText('You left the jam');
  expect(s.asked.at(-1)).toEqual(['leave', {}]);
});

test('the page of a guest of a jam fits the smallest phone, with large text', async ({ page }) => {
  const s = await jam(page, { inside: true });
  s.may_skip = true;
  s.next = [line(2, 1, 'A title without an end '.repeat(8)), line(3, 0, 'Wide'.repeat(40), 'Wide'.repeat(40))];
  s.now = line(1, 0, 'Wide'.repeat(40), 'Wide'.repeat(40));
  await page.setViewportSize({ width: 320, height: 568 });
  await page.goto('/jam');
  await page.addStyleTag({ content: 'html { font-size: 24px }' });
  await expect(page.getByRole('button', { name: /^Take/ })).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(320);
  for (const b of await page.locator('#jam button').all()) {
    const box = await b.boundingBox();
    expect(Math.min(box.width, box.height)).toBeGreaterThanOrEqual(44);
    expect(box.x + box.width).toBeLessThanOrEqual(320);
  }
});
