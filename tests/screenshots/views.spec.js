// @ts-check
const { test, expect } = require('@playwright/test');
const { mockApi, updateState } = require('./fixtures');
const FAKE = require('../../demo/fake-data.js');
const { watch, missed, dead, unexplained } = require('./page-style');

// every place that a test opens: is each of its style names in static/page-style.css?
test.beforeEach(({ page }) => watch(page));
test.afterEach(async ({ page, browser }) => {
  expect(await missed(page, browser), 'names that Tailwind knows and static/page-style.css lacks: write them whole, then npm run style').toEqual([]);
  expect(await dead(page), 'what a button says and static/js/acts.js cannot do: Acts.add in the file it comes from').toEqual([]);
  expect(await unexplained(page), 'a locked control says why: Locked.html or Locked.set (static/js/locked.js)').toEqual([]);
});

const isDesktop = page => page.viewportSize().width >= 768;

/** The Now Playing screen is there, and has finished rising. */
async function landed(page) {
  await expect(page.locator('#np-full')).toBeVisible();
  await expect.poll(() => page.evaluate(() => document.getElementById('np-full').getAnimations().length)).toBe(0);
}

async function openLibrary(page, opts) {
  await mockApi(page, opts);
  await page.goto('/#library');
  await expect(page.locator('#library-grid > *').first()).toBeVisible();
  await page.waitForLoadState('networkidle');
}

async function openAlbum(page, id = 1) {
  await mockApi(page);
  await page.goto(`/#album/${id}`);
  await expect(page.locator('#view-album')).toBeVisible();
  await expect(page.locator('#detail-body h3').first()).toBeVisible();
  await page.waitForLoadState('networkidle');
}

/** Titles as long as the longest in a real library: files of a mix that have their whole tracklist as a title. */
const PIECES = ['Nell Arbor. Lantern Street', 'The Lowlands with Tomas Reyes. Not Another Winter - Night Ferry Mix', 'Quill. Copper Wire - The Long Dub',
  'Ima Sato and the Harbour Orchestra. This Is No Holiday', 'Birch. It Only Just Started'];
const mixTitle = from => PIECES.map((p, i) => `${String(from + i).padStart(2, '0')} ${p}`).join(' / ');
const LONG_TITLES = [mixTitle(1), mixTitle(6), mixTitle(11),
  'Concerto for Small Boats in D Minor, Op. 14: III. Allegro ma non troppo, Quasi una Fantasia (Live at the Old Customs House)',
  'The Long Way Round the Harbour (Late Night Version)', 'Last Tram Home'];

/** Album 1 with these titles, the first of them playing, and in the queue. */
async function openLongTitles(page) {
  await mockApi(page, { slides: true });
  const album = FAKE.albumDetail(1);
  album.tracks = album.tracks.map((t, i) => ({ ...t, title: LONG_TITLES[i] }));
  const state = FAKE.player();
  state.track = { ...state.track, id: album.tracks[0].id, title: LONG_TITLES[0] };
  const queue = FAKE.queue();
  queue.items = queue.items.map((it, i) => ({ ...it, title: LONG_TITLES[i % 3] }));
  await page.route('**/api/albums/1', r => r.fulfill({ json: album }));
  await page.route('**/api/player', r => r.fulfill({ json: state }));
  await page.route('**/api/player/queue', r => r.fulfill({ json: queue }));
  await page.goto('/#album/1');
  await expect(page.locator('#detail-body .track-row').first()).toBeVisible();
  await page.waitForLoadState('networkidle');
}

/** A finger on the page (the browser's own touch events) that carries its own times: how fast it goes does not depend on the computer.
 *  `down(x, y)`, `move(x, y, ms)`: there, that long after the last one; `up()`. */
async function finger(page) {
  const cdp = await page.context().newCDPSession(page);
  let at = Date.now() / 1000 - 60;  // in the past: the browser takes no event from the future
  const send = (type, touchPoints) => cdp.send('Input.dispatchTouchEvent', { type, touchPoints, timestamp: at });
  return {
    down: (x, y) => { at += 1; return send('touchStart', [{ x, y }]); },
    move: (x, y, ms) => { at += ms / 1000; return send('touchMove', [{ x, y }]); },
    up: () => { at += 0.005; return send('touchEnd', []); },
  };
}

test.describe('Devices', () => {
  const ODD = "uuid:x'),window.ran=1,('";  // an id is what the device says it is

  test('a browser without a place says so once, and can choose another device', async ({ page }) => {
    await mockApi(page);
    let full = true, asked = 0;
    await page.route('**/api/player', (r) => {
      asked++;
      return full ? r.fulfill({ status: 503, contentType: 'application/json', body: '{"error": "too many browsers are playing"}' }) : r.fallback();
    });
    await page.goto('/');
    await expect(page.getByText('too many browsers are playing')).toHaveCount(1);
    await page.evaluate(() => { window.said = []; const was = toast; toast = (m, k) => { said.push(m); was(m, k); }; });
    const before = asked;
    await expect.poll(() => asked, { timeout: 15000 }).toBeGreaterThan(before + 1);
    expect(await page.evaluate(() => said), 'said once').toEqual([]);
    await page.evaluate(() => openRendererPicker());
    await expect(page.locator('#renderer-list')).not.toContainText('Could not load');
    full = false;
    await expect.poll(() => page.evaluate(() => _toldNoPlace)).toBe(false);
  });

  test('a quote in a device\'s id is never run as code', async ({ page }) => {
    const sent = [];
    const device = { udn: ODD, name: "Kim's streamer", manufacturer: 'Test', model: 'One', host: '10.0.0.9', selected: false, last_seen: 0, max_volume: 100,
      meters: { delay_ms: 0, power_w: 150, sensitivity: 100 }, levelling: false };
    await openLibrary(page);
    await page.route('**/api/renderers', r => r.fulfill({ json: { renderers: [device], selected: '', queue_mode: 'device', searching: false, last_search: 0, filter: '', listener_error: '' } }));
    await page.route('**/api/renderers/*', r => {
      sent.push(r.request().postDataJSON().udn);
      return r.fulfill({ status: 409, json: { error: 'renderer not found, search again' } });
    });
    await page.evaluate(() => openRendererPicker());
    await page.locator('#renderer-list button', { hasText: "Kim's streamer" }).click();
    await page.evaluate(() => AppModal.hide('renderer-modal'));
    await page.goto('/#settings/devices');
    const open = page.locator('.settings-device');
    await open.locator('summary').click();
    const drawn = await open.elementHandle();
    await open.locator('[data-part="levelling"] input').click();
    await page.waitForFunction(el => !el.isConnected, drawn);  // the refused setting draws the devices again: not the slider of before
    await open.locator('[aria-label^="Meter timing"]').press('ArrowRight');
    await expect.poll(() => sent.length).toBe(3);
    expect(sent).toEqual([ODD, ODD, ODD]);
    expect(await page.evaluate(() => window.ran)).toBeUndefined();
  });

  test('a volume turned off in the device: said in Settings, no limit and no levelling to set', async ({ page }) => {
    const [first, second] = FAKE.RENDERERS.renderers;
    const off = (d, volume) => ({ ...d, capabilities: { ...d.capabilities, volume, levelling: 'volume' } });
    await mockApi(page);
    await page.route('**/api/renderers', r => r.fulfill({ json: { ...FAKE.RENDERERS, renderers: [off(first, 'off'), off(second, 'refused')] } }));
    const again = [];
    await page.route('**/api/renderers/volume_again', r => { again.push(r.request().postDataJSON().udn); return r.fulfill({ json: FAKE.RENDERERS }); });
    await page.goto('/#settings/devices');
    const devices = page.locator('.settings-device');
    await expect(devices.first().locator('summary')).toContainText('Volume off in the device');
    for (const d of await devices.all()) await d.locator('summary').click();
    await expect(devices.first()).toContainText("turned off in this device's own settings");
    await expect(devices.first().locator('[aria-label^="Max volume"]')).toHaveCount(0);
    await expect(devices.first().locator('[data-part="levelling"] input')).toHaveCount(0);
    if (isDesktop(page)) await page.addStyleTag({ content: 'body > header { visibility: hidden; }' });  // it would cover the first device
    await expect(page.locator('#settings-devices')).toHaveScreenshot('settings-volume-off.png');
    await devices.nth(1).locator('button', { hasText: 'Try again' }).click();
    await expect.poll(() => again).toEqual([second.udn]);
  });

  test('a dialog opened again while it closes is there, and the page keeps its place', async ({ page }) => {
    await openLibrary(page);
    await page.evaluate(() => { document.body.style.minHeight = '3000px'; window.scrollTo(0, 400); });
    const dialog = page.locator('#renderer-modal');
    await page.evaluate(() => { openRendererPicker(); AppModal.hide('renderer-modal'); openRendererPicker(); });
    await page.waitForTimeout(400);  // past the end of the first closing
    await expect(dialog).toHaveClass(/active/);
    await expect(dialog.locator('button', { hasText: 'Living Room' }).first()).toBeVisible();
    await expect(page.locator('.app-modal-backdrop')).toHaveCount(1);
    await page.evaluate(() => { AppModal.hide('renderer-modal'); AppModal.show('sets-modal'); });  // another one while it closes
    await expect(dialog).toBeHidden();
    await page.keyboard.press('Escape');
    await expect(page.locator('#sets-modal')).toBeHidden();
    await expect(page.locator('.app-modal-backdrop')).toHaveCount(0);
    expect(await page.evaluate(() => [document.body.style.position, AppModal.top(), window.scrollY])).toEqual(['', null, 400]);
  });

  test('the list of players comes back by itself after a failed request', async ({ page }) => {
    await openLibrary(page);
    await page.clock.install();
    let down = false;
    await page.route('**/api/renderers', r => (down ? r.abort() : r.fallback()));
    await page.evaluate(() => openRendererPicker());
    const list = page.locator('#renderer-list');
    await expect(list).toContainText('Living Room');
    down = true;
    await page.clock.runFor(4500);
    await expect(list).toContainText('Could not load devices');
    down = false;
    await page.clock.runFor(4500);  // the same answer as before the error
    await expect(list).toContainText('Living Room');
    await expect(list).not.toContainText('Could not load');
  });

  test('settings when the server does not answer: it is said, and each control shows what is kept', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#settings/devices');
    const device = page.locator('.settings-device').first();
    await device.locator('summary').click();
    const limit = device.locator('[aria-label^="Max volume"]');
    const kept = await limit.inputValue();
    let up = false;
    for (const path of ['renderers/max_volume', 'settings/scan_check', 'libraries/remove']) await page.route(`**/api/${path}`, r => (up ? r.fulfill({ json: {} }) : r.abort()));
    const move = to => limit.evaluate((el, v) => { el.value = v; el.dispatchEvent(new Event('input')); el.dispatchEvent(new Event('change')); }, to);
    await move('35');
    await expect(page.locator('.app-toast.error')).toContainText('Could not save the limit');
    await expect(limit).toHaveValue(kept);
    await page.route('**/api/renderers/max_volume', r => r.fulfill({ status: 403, json: { error: 'only from the local network' } }), { times: 1 });
    await move('35');
    await expect(page.locator('.app-toast.error').last()).toContainText('only from the local network');
    await expect(limit).toHaveValue(kept);
    up = true;
    await move('40');
    await expect.poll(() => limit.evaluate(el => el.defaultValue)).toBe('40');
    up = false;
    await move('55');
    await expect(limit).toHaveValue('40');  // the last one saved, not the first one drawn
    await page.evaluate(() => SettingsNav.show('folders'));
    const check = page.locator('#scan-check');
    await expect(check.locator('option')).not.toHaveCount(0);
    const every = await check.inputValue();
    await check.selectOption(every === '60' ? '15' : '60');
    await expect(check).toHaveValue(every);
    const off = await page.evaluate(async () => {
      window.confirm = () => true;
      const btn = document.createElement('button');
      await removeFolder('extra', btn);
      return btn.disabled;
    });
    expect(off).toBe(false);
    await expect(page.locator('.app-toast.error').last()).toContainText('cannot be reached');
  });

  test('the queue when the server does not answer: it is said', async ({ page }) => {
    await openLibrary(page);
    await page.route('**/api/player/queue/**', r => r.abort());
    await page.evaluate(() => queueAlbum(1, 'next'));
    await expect(page.locator('.app-toast.error')).toContainText('cannot be reached');
  });
});

test.describe('Library', () => {
  test('cover grid', async ({ page }) => {
    await openLibrary(page);
    await expect(page.locator('#nav-badge')).toContainText('12 albums');
    await expect(page.locator('#now-playing')).toBeVisible();
    await expect(page).toHaveScreenshot('library.png');
  });

  test('sort: newest first when nothing was chosen; a saved choice stays', async ({ page }) => {
    await openLibrary(page);
    await expect(page.locator('#sort-select')).toHaveValue('added');
    const newest = [...FAKE.ALBUMS].sort((a, b) => b.added_at - a.added_at)[0];
    await expect(page.locator('#library-grid h3').first()).toHaveText(newest.title);
    await page.goto('/#library/tracks');
    await expect(page.locator('#sort-select')).toHaveValue('added');
    await expect(page.locator('#sort-dir')).toHaveAttribute('title', 'Descending');
    await page.evaluate(() => { localStorage.setItem('wp.sort', 'title'); localStorage.setItem('wp.trackSort', 'title'); localStorage.setItem('wp.trackDesc', '0'); });
    await page.reload();
    await expect(page.locator('#sort-select')).toHaveValue('title');
    await expect(page.locator('#sort-dir')).toHaveAttribute('title', 'Ascending');
    await page.goto('/#library');
    await expect(page.locator('#sort-select')).toHaveValue('title');
  });

  test('shuffle: a random order, kept until the next shuffle; not on a list', async ({ page }) => {
    await openLibrary(page);
    const titles = () => page.locator('#library-grid h3').allTextContents();
    const shuffle = page.locator('#shuffle-albums');
    await expect(shuffle).toHaveAttribute('aria-pressed', 'false');
    await shuffle.click();
    await expect(page.locator('#sort-select')).toHaveValue('random');
    await expect(shuffle).toHaveAttribute('aria-pressed', 'true');
    const first = await titles();
    expect([...first].sort()).toEqual(FAKE.ALBUMS.map(a => a.title).sort());  // every album, once
    await page.locator('#filter-input').fill('x');  // a redraw keeps the order
    await page.locator('#filter-input').fill('');
    await expect.poll(titles).toEqual(first);
    const orders = new Set([first.join('|')]);
    for (let i = 0; i < 5 && orders.size < 2; i++) {  // a new order at a press (12 albums: the same twice is unlikely)
      await shuffle.click();
      orders.add((await titles()).join('|'));
    }
    expect(orders.size).toBeGreaterThan(1);
    await page.reload();
    await expect(page.locator('#sort-select')).toHaveValue('random');  // the choice is saved, like the other sorts
    await page.goto('/#library/genres');
    await expect(shuffle).toBeHidden();
    await page.goto('/#library/tracks');
    await expect(shuffle).toBeHidden();
  });

  for (const [start, tab] of [['#library', 'genres'], ['#library/tags', 'tracks'], ['#album/1', 'genres']]) {
    test(`a place opened while the library loads is kept: ${start}, then ${tab}`, async ({ page }) => {
      await mockApi(page);
      let answer;
      const held = new Promise(r => { answer = r; });
      await page.route('**/api/albums', async route => { await held; await route.fallback(); });
      await page.goto(`/${start}`);
      await page.locator(`#browse-tabs [data-mode="${tab}"]`).click();
      answer();
      await expect(page.locator('[data-settings-sum="updates"]')).not.toBeEmpty();  // Updates.init has run: the page has started
      await expect(page).toHaveURL(new RegExp(`#library/${tab}$`));
      await expect(page.locator(`#browse-tabs [data-mode="${tab}"]`)).toHaveClass(/active/);
      await expect(page.locator('#shuffle-albums')).toBeHidden();
    });
  }

  for (const theme of ['wax', 'blue-glow', 'silver-hifi', 'black-hifi', 'graphite', 'pixel']) {
    test(`sort menu in ${theme}: the theme's colours, the chosen item and the focus marked`, async ({ page }) => {
      test.skip(!isDesktop(page), 'the same menu on a phone, drawn by the phone');
      await openLibrary(page, { status: { theme } });
      await expect(page.locator('html')).toHaveAttribute('data-theme', theme);
      const select = page.locator('#sort-select');
      await select.click();
      await expect(page.locator('#sort-select option:checked')).toHaveText('Recent');
      await page.keyboard.press('ArrowDown');  // the keys: a ring on the item they are on
      await expect(page.locator('#sort-select option:focus-visible')).toHaveText('Title');
      const box = await select.boundingBox();
      await expect(page).toHaveScreenshot(`sort-menu-${theme}.png`, { clip: { x: box.x - 200, y: box.y - 16, width: 420, height: 230 } });
    });
  }

  test("the title: the icon's letters in every theme but Pixel, one name for a screen reader, the bar as high as without", async ({ page }) => {
    await openLibrary(page);
    const title = page.getByRole('heading', { level: 1 }).getByRole('button', { name: 'Wax Player', exact: true });
    for (const theme of ['wax', 'blue-glow', 'silver-hifi', 'black-hifi', 'graphite', 'pixel']) {
      await page.evaluate(t => WaxDesign.apply(t), theme);
      const letters = title.locator('.title-letters'), word = title.locator('.title-word');
      await expect(title).toBeVisible();
      await expect(theme === 'pixel' ? word : letters, theme).toBeVisible();
      await expect(theme === 'pixel' ? letters : word, theme).toBeHidden();
      const [now, plain] = await page.evaluate(() => {  // the same bar with nothing but the words
        const bar = document.querySelector('header'), b = document.getElementById('app-name'), was = [b.className, b.innerHTML], high = bar.offsetHeight;
        b.className = '';
        b.textContent = 'Wax Player';
        const words = bar.offsetHeight;
        [b.className, b.innerHTML] = was;
        return [high, words];
      });
      expect(now, theme).toBe(plain);
    }
  });

  test('an older album list that comes late does not take the place of the newer one', async ({ page }) => {
    await openLibrary(page);
    const list = await page.evaluate(() => albums);
    const newer = [...list, { ...list[0], id: 9001, title: 'Just Copied', folder: 'Just Copied' }];
    let late = null, n = 0;
    await page.route('**/api/albums', async route => {
      if (n++) return route.fulfill({ json: newer });
      await new Promise(done => { late = done; });
      return route.fulfill({ json: list });
    });
    await page.evaluate(() => { loadAlbums().then(() => { window.lateCame = true; }); });
    await expect.poll(() => late !== null).toBe(true);
    await page.evaluate(() => { loadAlbums(); });
    await expect.poll(() => page.evaluate(() => albums.length)).toBe(newer.length);
    late();
    await expect.poll(() => page.evaluate(() => window.lateCame)).toBe(true);
    expect(await page.evaluate(() => albums.length)).toBe(newer.length);
  });

  test('a new album is told once: Show opens it; several at once are one message', async ({ page }) => {
    let list = FAKE.ALBUMS;
    await openLibrary(page);
    await page.route('**/api/albums', route => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(list) }));
    const reload = () => page.evaluate(() => { loadAlbums(); });  // as the status poll does; the messages are awaited below
    const told = page.locator('#toast-container .action-toast:not(.closing)');
    const fresh = (id, extra = {}) => ({ ...FAKE.ALBUMS[1], id, folder: `Fake Music/New ${id}`, title: `New Album ${id}`, ...extra });

    list = [...FAKE.ALBUMS, { ...FAKE.ALBUMS[2], id: 900, title: 'Regrouped' }];  // another id, the same folder: not new
    await reload();
    await expect(page.locator('#library-grid')).toContainText('Regrouped');
    await expect(told).toHaveCount(0);

    list = [...list, fresh(901, { arriving: true })];
    await reload();
    await expect(told.locator('.toast-text')).toHaveText('New Album 901');
    await expect(told.locator('.toast-small')).toHaveText(`New album, arriving \u00b7 ${FAKE.ALBUMS[1].artist}`);
    await expect(told.locator('.toast-cover')).toBeVisible();
    await page.mouse.move(0, 0);
    await expect(told).toHaveScreenshot('toast-new-album.png');
    await told.getByRole('button').click();
    await expect(page).toHaveURL(/#album\/901$/);
    await expect(told).toHaveCount(0);

    list = [...list, fresh(902), fresh(903)];
    await reload();
    await expect(told).toHaveCount(1);
    await expect(told).toContainText('2 new albums');
    await told.getByRole('button', { name: 'Show' }).click();
    await expect(page).toHaveURL(/#library$/);
    await expect(page.locator('#sort-select')).toHaveValue('added');
  });

  const message = page => page.locator('#toast-container .app-toast:not(.closing)');
  const stopped = async page => {
    await page.clock.install({ time: new Date(FAKE.NOW * 1000) });  // nothing leaves by itself meanwhile
    await openLibrary(page);
  };

  test('short messages: one at a time, each kind with its sign; an error is not pushed away in its first 4 seconds', async ({ page }) => {
    await stopped(page);
    const sign = kind => expect(message(page).locator('.toast-sign')).toHaveClass(`toast-sign ${kind}`);
    await page.evaluate(() => { toast('Volume limited to 50'); toast('Saved', 'success'); });
    await expect(message(page)).toHaveText('Saved');
    await sign('done');
    await page.evaluate(() => toast('It did not work', 'error'));
    await expect(message(page)).toHaveText('It did not work');
    await expect(message(page)).toHaveAttribute('role', 'alert');
    await sign('error');
    await page.evaluate(() => { toast('Copied'); toast('Folder path copied'); });
    await page.clock.fastForward(2500);
    await expect(message(page)).toHaveText('It did not work');
    await page.clock.fastForward(1600);
    await expect(message(page)).toHaveText('Folder path copied');  // the last word, once
    await sign('info');
    await page.clock.fastForward(4700);
    await expect(message(page)).toHaveCount(0);
    await page.evaluate(() => { toast('One', 'error'); toast('Another', 'error'); });  // two errors: the newer one at once
    await expect(message(page)).toHaveText('Another');
    await page.clock.fastForward(8100);
    await expect(message(page)).toHaveCount(0);
  });

  test('a short message goes with a swipe down or sideways, or Esc; a short drag springs back; twice the same is one', async ({ page }) => {
    await stopped(page);
    const drag = async (dx, dy) => {
      await message(page).evaluate(e => Promise.all(e.getAnimations({ subtree: true }).map(x => x.finished.catch(() => {}))));  // it is in its place
      const box = await message(page).boundingBox();
      const [x, y] = [box.x + 30, box.y + 20];
      await page.mouse.move(x, y);
      await page.mouse.down();
      await page.mouse.move(x + dx / 2, y + dy / 2, { steps: 4 });
      await page.mouse.move(x + dx, y + dy, { steps: 4 });
      await page.mouse.up();
    };
    const say = () => page.evaluate(() => { toast('Saved for this browser'); toast('Saved for this browser'); });
    await say();
    await drag(8, 0);
    await expect(message(page)).toHaveCount(1);
    await expect(message(page)).toHaveCSS('transform', 'none');
    await drag(0, -60);  // up is no way out
    await expect(message(page)).toHaveCount(1);
    for (const way of [[150, 0], [-150, 0], [0, 40]]) {
      await drag(...way);
      await expect(message(page)).toHaveCount(0);
      await say();
      await expect(message(page)).toHaveCount(1);
    }
    await page.keyboard.press('Escape');
    await expect(message(page)).toHaveCount(0);
  });

  test('a notice stays 30 s, comes back after a line of feedback, and waits under the pointer; Esc closes it only from its button', async ({ page }) => {
    await stopped(page);
    await page.evaluate(() => {
      window.gone = 0;
      window.notice = (text, key) => actionToast({ text, key, action: ['Show', () => {}], onDismiss: () => { window.gone++; } });
      notice('New Album', 'n');
    });
    await page.clock.fastForward(10000);
    await page.evaluate(() => toast('Saved'));
    await expect(message(page)).toHaveText('Saved');
    await page.clock.fastForward(4700);
    await expect(message(page)).toContainText('New Album');  // 20 s left
    await message(page).hover();
    await page.clock.fastForward(60000);
    await expect(message(page)).toContainText('New Album');
    await page.mouse.move(0, 0);
    await page.clock.fastForward(19000);
    await expect(message(page)).toHaveCount(1);
    await page.clock.fastForward(1500);
    await expect(message(page)).toHaveCount(0);

    await page.evaluate(() => { notice('New Album', 'n'); toast('Saved'); });
    await page.clock.pauseAt(new Date(FAKE.NOW * 1000 + 3600e3));
    await page.evaluate(() => { Toasts.clear(); notice('New Album', 'n'); toast('Saved'); });
    await page.keyboard.press('Escape');
    await page.clock.runFor(260);
    await expect(page.locator('.app-toast')).toHaveCount(0);  // the one is gone before the other comes
    await page.clock.runFor(200);
    await expect(page.locator('.app-toast')).toHaveCount(0);
    await page.clock.runFor(100);
    await expect(message(page)).toContainText('New Album');
    await page.evaluate(() => Toasts.clear());
    await page.clock.runFor(1000);
    await page.clock.resume();

    await page.evaluate(() => notice('Old', 'o'));
    await page.clock.fastForward(29000);
    await page.evaluate(() => toast('Saved'));
    await page.clock.fastForward(4700);
    await page.clock.fastForward(2500);
    await expect(message(page)).toContainText('Old');  // 4 s at least, not the one second that was left
    await page.evaluate(() => toast('Saved'));
    await expect(message(page)).toHaveText('Saved');
    await page.clock.fastForward(4700);
    await expect(message(page)).toHaveCount(0);  // it came back once already

    await page.evaluate(() => { notice('First', 'a'); toast('Saved'); notice('Second', 'b'); });
    await expect(message(page)).toHaveText('Saved');  // a notice does not push feedback away
    await page.evaluate(() => Toasts.close('a'));     // one that no longer applies does not come
    await page.clock.fastForward(4700);
    await expect(message(page)).toContainText('Second');
    await page.keyboard.press('Escape');
    await expect(message(page)).toHaveCount(1);
    expect(await page.evaluate(() => window.gone)).toBe(0);
    await message(page).getByRole('button').press('Escape');
    await expect(message(page)).toHaveCount(0);
    expect(await page.evaluate(() => window.gone)).toBe(1);
  });

  test('a short message under a finger or the mouse: replaced, or let go outside, it still leaves; one at its end stays in its place', async ({ page }) => {
    await stopped(page);
    const still = () => message(page).evaluate(e => Promise.all(e.getAnimations({ subtree: true }).map(x => x.finished.catch(() => {}))));
    const middle = async () => {
      await still();
      const box = await message(page).boundingBox();
      return [box.x + 20, box.y + 20, box];
    };
    await page.evaluate(() => actionToast({ text: 'New Album', key: 'n', action: ['Show', () => {}] }));
    const [x, y] = await middle();
    await page.mouse.move(x, y);
    await page.mouse.down();
    await page.evaluate(() => toast('Saved'));
    await page.mouse.up();
    await page.mouse.move(0, 0);
    await page.clock.fastForward(4100);
    await page.clock.fastForward(600);
    await expect(message(page)).toContainText('New Album');
    await page.clock.fastForward(31000);
    await expect(message(page)).toHaveCount(0);

    await page.evaluate(() => toast('Let go outside'));
    const [x2, , box] = await middle();
    await page.mouse.move(x2, box.y + 2);
    await page.mouse.down();
    await page.mouse.move(x2, box.y - 3);
    await page.mouse.up();
    await page.mouse.move(0, 0);
    await page.clock.fastForward(4100);
    await expect(message(page)).toHaveCount(0);

    await page.evaluate(() => toast('It leaves'));
    await still();
    const jump = await page.evaluate(() => {
      const e = document.querySelector('.app-toast'), was = e.getBoundingClientRect().bottom;
      Toasts.clear();
      return Math.abs(e.getBoundingClientRect().bottom - was);
    });
    expect(jump).toBeLessThan(5);

    await page.evaluate(() => { window.times = 0; Toasts.show({ text: 'Removed', kind: 'done', action: ['Undo', () => { window.times++; }] }); });
    await page.evaluate(() => { const b = document.querySelector('.app-toast:not(.closing) .toast-do'); b.click(); b.click(); });
    expect(await page.evaluate(() => window.times)).toBe(1);

    await page.evaluate(() => toast('No answer', 'error'));  // said again: it is new again
    await page.clock.fastForward(5000);
    await page.evaluate(() => { toast('No answer', 'error'); toast('Copied'); });
    await expect(message(page)).toHaveText('No answer');
    await page.clock.fastForward(4100);
    await expect(message(page)).toHaveText('Copied');
  });

  test('the look of short messages, and a long one: two lines, all of it after a tap', async ({ page }) => {
    await stopped(page);
    const shot = async name => {
      await page.clock.fastForward(1000);
      await expect(message(page)).toHaveScreenshot(name);
    };
    await page.evaluate(() => toast('Added to the queue', 'success'));
    await shot('message-done.png');
    await page.evaluate(() => Toasts.show({ text: 'Added to Sunday morning', kind: 'done', action: ['Undo', () => {}] }));
    await shot('message-undo.png');
    await page.evaluate(() => toast('The album details were not saved: Wax Player could not be reached. Look at your connection, then open the window and press Save again', 'error'));
    await shot('message-long-error.png');
    const cut = () => message(page).locator('.toast-text').evaluate(p => p.scrollHeight > p.clientHeight + 1);
    const wide = await message(page).evaluate(e => [e.getBoundingClientRect().left >= 12, e.offsetWidth <= 480]);
    expect(wide).toEqual([true, true]);
    expect(await cut()).toBe(true);
    await message(page).locator('.toast-text').click();
    expect(await cut()).toBe(false);
  });

  test('an album still being copied is marked arriving, on its tile and its page', async ({ page }) => {
    const albums = FAKE.ALBUMS.map(a => ({ ...a, arriving: a.id === 1 }));
    await mockApi(page, { albums, status: { scan: { ...FAKE.LIBRARIES.scan, arriving: { folders: 1, albums: [1] } } } });
    await page.route('**/api/albums/1', route => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ ...FAKE.albumDetail(1), arriving: true }) }));
    await page.goto('/#library');
    await expect(page.locator('#library-grid .arriving-badge')).toHaveCount(1);
    await page.addStyleTag({ content: '#now-playing, #bottom-nav { display: none !important; }' });  // fixed bars would cover the tile
    await expect(page.locator('#library-grid > *', { has: page.locator('.arriving-badge') })).toHaveScreenshot('library-arriving.png');
    await page.goto('/#album/1');
    await expect(page.locator('#detail-body .arriving-chip')).toContainText('Arriving · 6 tracks so far');
  });

  test('shortcuts: what the page can do, then what is wanted anywhere; the keyboard, Escape', async ({ page }) => {
    await openLibrary(page);
    const btn = page.locator('#shortcuts-btn'), menu = page.locator('.pop-menu');
    const names = () => menu.locator('.pop-name').allTextContents();
    await btn.click();
    expect(await names()).toEqual(['Select albums', 'Theme', 'Text size', 'Sleep timer', ...(isDesktop(page) ? [] : ['Full screen']), 'Rescan the library', 'Check for updates']);
    await page.mouse.move(0, 0);
    await expect(page).toHaveScreenshot('shortcuts.png');
    await page.keyboard.press('Escape');
    await expect(menu).toHaveCount(0);
    await expect(btn).toBeFocused();
    await page.keyboard.press('Enter');
    await page.keyboard.press('End');
    await expect(menu.getByRole('menuitem').last()).toBeFocused();
    await btn.click();  // the button again: closed
    await expect(menu).toHaveCount(0);
    await page.goto('/#stats');
    await btn.click();
    expect((await names())[0]).toBe('Theme');  // nothing to select there
    await page.goto('/#album/1');
    await expect(menu).toHaveCount(0);  // another page
    await expect(page.locator('#detail-body h3').first()).toBeVisible();
    await btn.click();
    expect((await names()).slice(0, 6)).toEqual(['Play next', 'Add to queue', 'Add to a playlist', 'Edit details', 'Change cover', 'Choose a device']);
    const asked = page.waitForRequest('**/api/albums/1/details');
    await menu.getByRole('menuitem', { name: 'Edit details' }).click();
    await asked;
  });

  test('shortcuts: a theme at once, the menu stays to try another; the text size; the sleep timer', async ({ page }) => {
    const sent = [];
    await openLibrary(page);
    await page.route('**/api/settings/theme', r => { sent.push(r.request().postDataJSON()); return r.fulfill({ json: {} }); });
    await page.route('**/api/player/sleep', r => { sent.push(r.request().postDataJSON()); return r.fallback(); });
    const menu = page.locator('.pop-menu');
    await page.locator('#shortcuts-btn').click();
    await menu.getByRole('menuitem', { name: /^Theme/ }).click();
    await expect(menu.getByRole('menuitemradio', { name: 'Black hifi' })).toHaveAttribute('aria-checked', 'true');
    await menu.getByRole('menuitemradio', { name: 'Graphite' }).click();
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'graphite');
    await expect(menu.getByRole('menuitemradio', { name: 'Graphite' })).toHaveAttribute('aria-checked', 'true');
    await expect(menu.getByRole('menuitemradio', { name: 'Graphite' })).toBeFocused();
    expect(sent).toEqual([{ theme: 'graphite' }]);
    await menu.getByRole('menuitem', { name: 'Theme' }).click();  // back
    await expect(menu.getByRole('menuitem', { name: /^Theme/ })).toContainText('Graphite');
    await menu.getByRole('menuitem', { name: /^Text size/ }).click();
    await menu.getByRole('menuitemradio', { name: 'Larger' }).click();
    expect(await page.evaluate(() => WaxDesign.textSize())).toBe('larger');
    await menu.getByRole('menuitem', { name: 'Text size' }).click();
    await menu.getByRole('menuitem', { name: /^Sleep timer/ }).click();
    await menu.getByRole('menuitem', { name: 'In 30 minutes' }).click();
    await expect(menu).toHaveCount(0);
    await expect.poll(() => sent.at(-1)).toEqual({ minutes: 30 });
  });

  test('shortcuts: check for updates, and to its page when there is one', async ({ page }) => {
    await openLibrary(page);
    let newer = false;
    await page.route('**/api/update/check', r => r.fulfill({ json: { newer, latest: '99.1.0', check: { error: '' }, names: {} } }));
    const check = async () => {
      await page.locator('#shortcuts-btn').click();
      await page.getByRole('menuitem', { name: 'Check for updates' }).click();
    };
    await check();
    await expect(page.locator('#toast-container')).toContainText('This is the latest release');
    await expect(page).toHaveURL(/#library$/);
    newer = true;
    await check();
    await expect(page).toHaveURL(/#settings\/updates$/);
  });

  test('an album opened from the wall: its cover grows into the page, and goes back into the wall', async ({ page }) => {
    await openLibrary(page);
    await page.evaluate(() => {  // what flies, and from where
      window.flown = [];
      const real = Element.prototype.animate;
      Element.prototype.animate = function (frames, ...a) {
        const f = String(frames[0].transform || '');
        if (this.classList.contains('cover-flies')) window.flown.push([this.classList.contains('album-cover') ? 'page' : 'wall', /translate/.test(f)]);
        return real.call(this, frames, ...a);
      };
    });
    const flown = () => page.evaluate(() => window.flown.splice(0));
    const still = async () => {
      await expect(page.locator('.cover-flies')).toHaveCount(0);
      await page.waitForTimeout(400);
    };
    const card = page.locator('#library-grid [data-album-id="3"]');
    await card.scrollIntoViewIfNeeded();
    const y = await page.evaluate(() => window.scrollY);
    await page.evaluate(() => {  // the first album drawn: its cover starts as large as the one on the wall
      const wall = document.querySelector('#library-grid [data-album-id="3"] .select-on').getBoundingClientRect();
      const real = window.requestAnimationFrame;
      new MutationObserver((_, o) => {
        const c = document.querySelector('#detail-body .cover-flies');
        if (!c) return;
        o.disconnect();
        const a = c.getAnimations()[0];
        a.pause();
        a.currentTime = 0;
        real(() => real(() => { const r = c.getBoundingClientRect(); window.first = [r.x - wall.x, r.y - wall.y, r.width - wall.width].map(Math.abs); a.play(); }));
      }).observe(document.getElementById('detail-body'), { childList: true, subtree: true, attributes: true });
    });
    await card.click({ position: { x: 20, y: 20 } });
    await expect(page.locator('#detail-body h3').first()).toBeVisible();
    await expect.poll(() => page.evaluate(() => window.first && Math.max(...window.first))).toBeLessThan(14);  // the wall's cover is a little larger under the pointer
    await still();
    expect(await flown()).toEqual([['page', true]]);
    expect(await page.locator('#detail-body .album-cover').evaluate(e => getComputedStyle(e).transform)).toBe('none');
    await page.goBack();
    await expect(card).toBeVisible();
    await still();
    expect(await flown()).toEqual([['wall', true]]);
    expect(await page.evaluate(() => window.scrollY)).toBe(y);
    await page.evaluate(() => { toggleViewMode(); });  // the small covers
    await card.click({ position: { x: 10, y: 10 } });
    await expect(page.locator('#detail-body h3').first()).toBeVisible();
    await still();
    expect(await flown()).toEqual([['page', true]]);
    await page.evaluate(() => { location.hash = '#stats'; });
    await expect(page.locator('#view-stats')).toBeVisible();
    await page.evaluate(() => { location.hash = '#album/5'; });  // from a page without its cover: no flight
    await expect(page.locator('#detail-body h3').first()).toBeVisible();
    await still();
    expect(await flown()).toEqual([]);
    await page.emulateMedia({ reducedMotion: 'reduce' });
    await page.evaluate(() => { location.hash = '#library'; });
    await card.click({ position: { x: 10, y: 10 } });
    await expect(page.locator('#detail-body h3').first()).toBeVisible();
    await page.goBack();
    await expect(card).toBeVisible();
    expect(await flown()).toEqual([]);
  });

  test('an album that takes a moment to arrive: the wall stays until its cover flies, never an empty page or the album as it was', async ({ page }) => {
    await openLibrary(page);
    let wait = 120;
    await page.route('**/api/albums/3', async route => { await new Promise(r => setTimeout(r, wait)); await route.fallback(); });
    await page.evaluate(() => {  // what is on screen at each frame, until the page has moved
      window.watchFrames = () => {
        const seen = window.seen = [];
        const look = () => {
          const body = document.getElementById('detail-body');
          const now = currentView !== 'album' ? 'wall' : !body.children.length ? 'empty' : body.getAnimations({ subtree: true }).length ? 'moves' : 'still';
          if (seen.at(-1) !== now) seen.push(now);
          if (now !== 'still' || !seen.includes('moves')) requestAnimationFrame(look);
        };
        look();
      };
    });
    const card = page.locator('#library-grid [data-album-id="3"]');
    const open = async () => {
      await card.scrollIntoViewIfNeeded();
      await page.evaluate(() => window.watchFrames());
      await card.click({ position: { x: 20, y: 20 } });
      await expect.poll(() => page.evaluate(() => window.seen.at(-1))).toBe('still');
      return page.evaluate(() => window.seen);
    };
    expect(await open()).toEqual(['wall', 'moves', 'still']);
    await page.goBack();
    await expect(card).toBeVisible();
    expect(await open()).toEqual(['wall', 'moves', 'still']);  // the same album again: its page of before is not shown first
    await page.goBack();
    await expect(card).toBeVisible();
    wait = 400;  // a slow server: the page opens empty rather than nothing answering the tap
    expect(await open()).toEqual(['wall', 'empty', 'moves', 'still']);
    await page.goBack();
    await expect(card).toBeVisible();
    await card.click({ position: { x: 20, y: 20 } });  // and one left before it opened stays closed
    await page.evaluate(() => { location.hash = '#stats'; });
    await page.waitForTimeout(600);
    await expect(page.locator('#view-stats')).toBeVisible();
    await expect(page.locator('#view-album')).toBeHidden();
  });

  test('the name in the top bar: to the top, then all the albums; the order stays', async ({ page }) => {
    await openLibrary(page);
    const name = page.locator('#app-name');
    await page.evaluate(() => { onSortChange('title'); toggleLikedOnly(); Selection.start(); });
    await page.locator('#filter-input').fill('a');
    await page.evaluate(() => { document.body.style.minHeight = '3000px'; window.scrollTo(0, 600); });
    await name.click();
    await expect.poll(() => page.evaluate(() => window.scrollY)).toBe(0);
    await expect(page.locator('#filter-input')).toHaveValue('a');  // the first tap only goes up
    await name.click();
    await expect(page.locator('#filter-input')).toHaveValue('');
    expect(await page.evaluate(() => [likedOnly, tagFilter, Selection.active(), sortMode])).toEqual([false, '', false, 'title']);
    for (const place of ['#library/genres', '#stats', '#settings/updates', '#album/1']) {
      await page.goto(`/${place}`);
      await page.evaluate(() => window.scrollTo(0, 0));
      await name.click();
      await expect(page).toHaveURL(/#library$/);
      await expect(page.locator('#library-grid > *').first()).toBeVisible();
    }
  });

  test('full screen from the top bar on every page; it stays on from page to page and with Now Playing', async ({ page }) => {
    await openLibrary(page);
    if (page.viewportSize().width < 640) {  // a phone: no room in the top bar, the Now Playing screen has it
      await expect(page.locator('#fullscreen-btn')).toBeHidden();
      return;
    }
    const btn = page.locator('#fullscreen-btn');
    const full = () => page.evaluate(() => !!document.fullscreenElement);
    await expect(btn).toBeVisible();
    await btn.click();
    await expect.poll(full).toBe(true);
    await expect(btn).toHaveAttribute('aria-pressed', 'true');
    await expect(btn).toHaveAttribute('title', 'Exit full screen');
    await page.evaluate(() => { location.hash = '#stats'; });
    await expect(page.locator('#view-stats')).toBeVisible();
    expect(await full()).toBe(true);  // another page: still full screen
    await page.evaluate(() => NowPlaying.openScreen());
    await landed(page);
    await expect(page.locator('#npf-fullscreen')).toHaveAttribute('aria-pressed', 'true');  // one state, both buttons
    await page.keyboard.press('Escape');  // Escape leaves full screen first, as browsers do
    await page.evaluate(() => NowPlaying.close());
    await expect(page.locator('#np-full')).toBeHidden();
    if (!await full()) await btn.click();  // full screen needs a click (Escape may have left it)
    await expect.poll(full).toBe(true);
    await page.evaluate(() => NowPlaying.openScreen());
    await page.evaluate(() => NowPlaying.close());
    expect(await full()).toBe(true);  // closing Now Playing keeps it: it is the app's
    await btn.click();
    await expect.poll(full).toBe(false);
    await expect(btn).toHaveAttribute('aria-pressed', 'false');
  });

  test('opened from the Home Screen: no browser bars, so no full-screen button', async ({ page }) => {
    await page.addInitScript(() => Object.defineProperty(navigator, 'standalone', { get: () => true }));  // iOS Home Screen app
    await openLibrary(page);
    await expect(page.locator('#fullscreen-btn')).toBeHidden();
    await page.evaluate(() => NowPlaying.openScreen());
    await landed(page);
    await expect(page.locator('#npf-fullscreen')).toBeHidden();
  });

  test('in full screen, a pull down at the top of the page is held (Safari would leave full screen)', async ({ page }) => {
    await openLibrary(page);
    const pull = (dy, scroll = 0) => page.evaluate(([dy, scroll]) => {
      Object.defineProperty(document, 'fullscreenElement', { configurable: true, get: () => document.documentElement });
      window.scrollTo(0, scroll);
      const at = y => [new Touch({ identifier: 1, target: document.body, clientX: 100, clientY: y })];
      document.body.dispatchEvent(new TouchEvent('touchstart', { touches: at(200), bubbles: true, cancelable: true }));
      const move = new TouchEvent('touchmove', { touches: at(200 + dy), bubbles: true, cancelable: true });
      document.body.dispatchEvent(move);
      delete document.fullscreenElement;
      return move.defaultPrevented;
    }, [dy, scroll]);
    test.skip(!(await page.evaluate(() => typeof Touch === 'function' && 'ontouchstart' in window)), 'touch events');
    expect(await pull(80)).toBe(true);  // at the top, pulling down: held
    expect(await pull(-80)).toBe(false);  // scrolling the page down: free
    expect(await pull(80, 600)).toBe(false);  // scrolled: pulling down scrolls back up, as always
  });

  test('an album that cannot be loaded says why: missing, a server error, or the server not reachable', async ({ page }) => {
    await openLibrary(page);
    const toastText = page.locator('#toast-container .app-toast:not(.closing)').last();
    for (const [answer, text] of [
      [route => route.fulfill({ status: 404, body: '{}' }), 'Album not found'],
      [route => route.fulfill({ status: 500, body: '{}' }), 'Wax Player had a problem (500): try again'],
      [route => route.abort('connectionrefused'), 'Wax Player cannot be reached: is the server running?'],
    ]) {
      await page.unroute('**/api/albums/1');
      await page.route('**/api/albums/1', answer);
      await page.evaluate(() => { openAlbumPage(1); });  // not awaited: on a failure the page goes back to the library meanwhile
      await expect(toastText).toHaveText(text);
      await page.evaluate(() => Toasts.clear());
    }
  });

  test('cover wall', async ({ page }) => {
    test.skip(!isDesktop(page), 'the wall toggle is desktop only');
    await openLibrary(page);
    await page.locator('#view-toggle').click();
    await expect(page.locator('.wall-card').first()).toBeVisible();
    await expect(page).toHaveScreenshot('library-wall.png');
  });

  for (const wall of [false, true]) {
    test(`the play button of a cover: play now, play next, add to queue (${wall ? 'wall' : 'grid'})`, async ({ page }) => {
      await openLibrary(page);
      if (wall) await page.evaluate(() => toggleViewMode());
      await page.evaluate(() => {
        window.sentList = [];
        window.playAlbum = (...a) => window.sentList.push(['play', ...a]);
        window.queueAlbum = (...a) => window.sentList.push(['queue', ...a]);
      });
      const card = page.locator('#library-grid [data-album-id]').first();
      const id = Number(await card.getAttribute('data-album-id'));
      const button = card.locator('.album-play');
      const menu = page.getByRole('menu');
      const hovers = await page.evaluate(() => matchMedia('(hover: hover)').matches);
      if (wall && !hovers) {
        await expect(button).toBeHidden();
        return;
      }
      if (hovers) await expect(button).toHaveCSS('opacity', '0');
      await card.hover();
      await expect(button).toHaveCSS('opacity', '1');
      await card.evaluate(el => Promise.all(el.getAnimations({ subtree: true }).map(a => a.finished)));  // the cover grows a little: the menu is placed after
      await button.click();
      await expect(menu.getByRole('menuitem')).toHaveText(['Play now', 'Play next', 'Add to queue', 'Add to a playlist']);
      if (!wall) await expect(page).toHaveScreenshot('library-album-menu.png');
      await page.keyboard.press('Escape');
      await expect(menu).toHaveCount(0);
      await expect(button).toBeFocused();
      for (const name of ['Play now', 'Play next', 'Add to queue']) {
        await card.hover();
        await button.click();
        await menu.getByRole('menuitem', { name }).click();
        await expect(menu).toHaveCount(0);
      }
      expect(await page.evaluate(() => window.sentList)).toEqual([['play', id, 0], ['queue', id, 'next'], ['queue', id, 'end']]);
      await button.click();  // a click elsewhere closes it, and so does the button itself
      await button.evaluate(el => el.click());  // not click(): it may scroll the page first, and that closes the menu too
      await expect(menu).toHaveCount(0);
      await button.click();
      await page.keyboard.press('ArrowUp');
      await expect(menu.getByRole('menuitem').last()).toBeFocused();
      await page.mouse.click(2, 300);
      await expect(menu).toHaveCount(0);
      await button.click();
      await page.evaluate(() => document.dispatchEvent(new Event('scroll')));  // nothing moved: the menu stays
      await expect(menu).toHaveCount(1);
      if (wall) await page.keyboard.press('Escape');  // a dozen small covers: nothing to scroll
      else await page.evaluate(() => scrollTo(0, 120));
      await expect(menu).toHaveCount(0);
      await page.evaluate(() => scrollTo(0, 0));
      expect(await page.evaluate(() => currentView)).toBe('library');  // the album's page never opened
      await page.evaluate(() => Selection.start());
      await expect(button).toBeHidden();
    });
  }

  test('tag filter', async ({ page }) => {
    await openLibrary(page);
    await page.locator('.filter-chip', { hasText: 'late night' }).click();
    await expect(page.locator('#library-grid > *')).toHaveCount(2);
    await expect(page).toHaveScreenshot('library-tag-filter.png');
  });

  test('track search', async ({ page }) => {
    await openLibrary(page);
    await page.locator('#filter-input').fill('paper');
    await expect(page.locator('#library-tracks')).toContainText('Tracks');
    await expect(page).toHaveScreenshot('library-search.png');
  });

  test('a search that names an artist or an album: the albums first, then the tracks', async ({ page }) => {
    await openLibrary(page);
    const top = sel => page.locator(sel).evaluate(el => el.getBoundingClientRect().top);
    const box = page.locator('#filter-input');
    await box.fill('quiet');  // the beginning of The Quiet Harbour
    await expect(page.locator('#library-albums-head')).toBeVisible();
    await expect(page.locator('#library-grid [data-album-id]').first()).toContainText('The Quiet Harbour');
    await expect(page.locator('#library-tracks .track-row-search').first()).toContainText('The Quiet Harbour');
    expect(await top('#library-grid')).toBeLessThan(await top('#library-tracks'));
    await expect(page.locator('main h3:visible', { hasText: /^Albums$/ })).toHaveCount(1);
    await expect(page).toHaveScreenshot('library-search-artist.png');
    await box.fill('paper');  // an album's title too
    await expect(page.locator('#library-grid [data-album-id]').first()).toContainText('Paper');
    await expect(page.locator('#library-albums-head')).toBeVisible();
    expect(await top('#library-grid')).toBeLessThan(await top('#library-tracks'));
    await box.fill('flac');  // neither: the tracks first
    await expect(page.locator('#library-tracks .track-row-search').first()).toContainText('Paper');
    await expect(page.locator('#library-albums-head')).toBeHidden();
    expect(await top('#library-tracks')).toBeLessThan(await top('#library-grid'));
    await expect(page.locator('main h3:visible', { hasText: /^Albums$/ })).toHaveCount(1);
    await page.locator('#filter-clear').click();
    await expect(page.locator('#library-tracks')).toBeHidden();
    await expect(page.locator('#library-albums-head')).toBeHidden();
  });

  test('a search within a tag: its albums and its tracks only, and a way out', async ({ page }) => {
    await openLibrary(page, { live: true });
    await page.locator('.filter-chip', { hasText: 'own on vinyl' }).click();
    const cards = page.locator('#library-grid [data-album-id]');
    const rows = page.locator('#library-tracks .track-row-search');
    await expect(cards).toHaveCount(1);
    const { inside, outside, count } = await page.evaluate(() => {
      const inside = albums.find(a => a.tags.includes('own on vinyl')).artist;
      const outside = albums.find(a => !a.tags.includes('own on vinyl') && a.artist !== inside).artist;
      return { inside, outside, count: albums.filter(a => a.artist === outside).length };
    });
    await page.locator('#filter-input').fill(outside);
    const note = page.locator('#library-narrowed');
    await expect(note).toContainText(`No album matches in “own on vinyl”, ${count} in the whole library.`);
    await expect(page.locator('#library-tracks')).toHaveText(`No track matches “${outside}” in “own on vinyl”.`);
    expect((await note.boundingBox()).y).toBeLessThan((await page.locator('#library-tracks').boundingBox()).y);
    await page.locator('#filter-input').fill(inside);  // what is in the tag is found
    await expect(cards).toHaveCount(1);
    await expect(rows.first()).toContainText(inside);
    await page.locator('#filter-input').fill(outside);
    await note.getByText('Search the whole library').click();
    await expect(cards).toHaveCount(count);
    await expect(rows.first()).toContainText(outside);
    await expect(page.locator('.filter-chip.active')).toHaveCount(0);
    await page.locator('.filter-chip', { hasText: 'own on vinyl' }).click();  // a button pressed with the text there: the tracks follow
    await expect(rows).toHaveCount(0);
    await page.locator('.filter-chip', { hasText: 'own on vinyl' }).click();
    await expect(rows.first()).toContainText(outside);
    await page.locator('#filter-input').fill('nothing like this');
    await expect(page.locator('#library-grid')).toHaveText('No album matches.');
  });

  test('punctuation and accents do not hide an album', async ({ page }) => {
    await openLibrary(page);
    const cards = page.locator('#library-grid [data-album-id]');
    for (const text of ['Paper Lanterns,', 'paper-lanterns', '(quiet harbour)', 'påper lantérns']) {
      await page.locator('#filter-input').fill(text);
      await expect(cards.first(), text).toContainText('The Quiet Harbour');
    }
    expect(await page.evaluate(() => [namesArtist('the quiet harbour,', 'The Quiet Harbour'), namesArtist('quiet', 'The Quiet Harbour'), namesArtist('harbour', 'The Quiet Harbour'),
      namesArtist('mira', 'Mira feat. Someone'), namesArtist('!!!', '!!!'), searchWords('!!!').length])).toEqual([2, 1, 0, 2, 2, 1]);
  });

  test('many albums of the artist named: the first rows, and all of them on request', async ({ page }) => {
    await openLibrary(page);
    await page.evaluate(() => {
      const a = albums.find(x => x.artist === 'The Quiet Harbour');
      for (let i = 0; i < 20; i++) albums.push({ ...a, id: 9000 + i, title: `Bootleg ${i + 1}` });
      albums.push({ ...a, id: 9100, artist: 'Aaron Example', title: 'Songs of the Quiet Harbour' });  // only mentions the name
      renderLibrary();
    });
    await page.locator('#filter-input').fill('the quiet harbour');
    const cards = page.locator('#library-grid [data-album-id]');
    const more = page.locator('#library-albums-more button');
    const total = Number(await page.locator('#library-albums-head span').textContent());
    expect(total).toBeGreaterThan(20);
    expect(await cards.count()).toBeLessThan(total);
    await expect(more).toHaveText(`Show all ${total} albums`);
    const before = await cards.count();
    await more.click();
    await expect(cards).toHaveCount(total);
    await expect(more).toBeHidden();
    await expect(cards.nth(before).locator('[data-act]')).toBeFocused();  // the button is gone: on with the first that is new
    await expect(cards.last()).toContainText('Aaron Example');
    await page.evaluate(() => { _albumsShowAll = false; toggleViewMode(); });  // the small covers
    await expect(more).toBeVisible();
    const small = await cards.count();
    await more.click();
    await expect(cards.nth(small).locator('[data-act]')).toBeFocused();
    await page.evaluate(() => toggleViewMode());
    await page.locator('#filter-input').fill('the quiet');  // another search: the first rows again
    await expect(more).toBeVisible();
    await page.evaluate(() => { location.hash = '#library/artists'; });  // a list of names has no albums under it
    await expect(page.locator('#library-albums-head')).toBeHidden();
    await expect(more).toBeHidden();
  });

  test('nothing playing, no device', async ({ page }) => {
    await openLibrary(page, { player: null });
    await expect(page.locator('#now-playing')).toBeHidden();
    await expect(page.locator('#renderer-name')).toHaveText('Choose a device');
  });
});

const PEOPLE = [{ id: 'main', name: 'Robin', color: 'sand' }, { id: 'sam', name: 'Sam', color: 'sky' }, { id: 'kim', name: 'Kim', color: 'leaf' }];

test.describe('Profiles: who is listening', () => {
  const chosen = page => page.evaluate(() => localStorage.getItem('wp.profile'));

  /** A browser that knows who listens there. */
  const knows = (page, id) => page.addInitScript(i => { if (!localStorage.getItem('wp.profile')) localStorage.setItem('wp.profile', i); }, id);

  test('one person: nothing of it shows', async ({ page }) => {
    await openLibrary(page);
    await expect(page.locator('#profile-btn')).toBeHidden();
    await expect(page.locator('#profile-ask')).toBeHidden();
  });

  test('several: this browser asks once, then remembers', async ({ page }) => {
    await openLibrary(page, { people: PEOPLE });
    const ask = page.locator('#profile-ask');
    await expect(ask).toContainText('Who is listening?');
    await expect(ask.locator('.person-choice')).toHaveCount(3);
    await page.keyboard.press('Escape');  // a question that needs an answer
    await expect(ask).toBeVisible();
    await expect(page).toHaveScreenshot('profile-ask.png');
    await ask.getByRole('button', { name: 'Sam' }).click();
    await expect(ask).toBeHidden();
    expect(await chosen(page)).toBe('sam');
    await expect(page.locator('#profile-btn')).toHaveAttribute('aria-label', 'Sam is listening here. Change who listens');
    const asked = page.waitForRequest(r => new URL(r.url()).pathname === '/api/albums');
    await page.reload();
    expect((await asked).headers()['x-wax-profile']).toBe('sam');
    await expect(page.locator('#profile-btn')).toHaveText('S');
    await expect(ask).toBeHidden();
  });

  test('another person with the letter, two taps: likes and the history follow', async ({ page }) => {
    await mockApi(page, { live: 'people' });
    await page.goto('/#settings/profiles');
    // a name for the first person, then the second
    await page.locator('#profile-add').click();
    await expect(page.locator('#profile-title')).toHaveText('First, your own name');
    await page.locator('#profile-save').click();
    await expect(page.locator('#profile-error')).toHaveText('Your profile needs a name');
    await page.locator('#profile-name').fill('Robin');
    await expect(page.locator('#profile-modal')).toHaveScreenshot('profile-first.png');
    await page.locator('#profile-save').click();
    await expect(page.locator('#profile-title')).toHaveText('New profile');
    await page.locator('#profile-name').fill('Robin');
    await page.locator('#profile-save').click();
    await expect(page.locator('#profile-error')).toContainText('already');
    await page.locator('#profile-name').fill('Sam');
    await expect(page.locator('#profile-modal')).toHaveScreenshot('profile-new.png');
    await page.locator('#profile-save').click();
    await expect(page.locator('#settings-profiles > div')).toHaveCount(2);
    await expect(page.locator('#settings-profiles')).toContainText('Listening here');
    expect(await chosen(page), 'who made the other one is not asked').toBe('main');
    await expect(page.locator('.app-toast')).toContainText('Sam can now be chosen');
    await page.evaluate(() => Toasts.clear());
    await expect(page.locator('.app-toast')).toHaveCount(0);
    await page.evaluate(() => document.activeElement.blur());
    await page.mouse.move(0, 0);  // the dialog's Save was above the dots of the first line
    await expect(page).toHaveScreenshot('settings-profiles.png');

    await page.goto('/#album/2');
    const like = page.locator('#view-album [data-on-click^="toggleLike(\'album\'"]').first();
    const before = await like.evaluate(b => b.classList.contains('liked'));
    if (!before) await like.click();
    await expect(like).toHaveClass(/liked/);
    await expect(page.locator('#profile-btn'), 'not on an album').toBeHidden();
    const go = hash => page.evaluate(h => { location.hash = h; }, hash);
    await go('#library');
    await expect(page.locator('#library-grid > *').first()).toBeVisible();
    await page.locator('#profile-btn').click();
    await expect(page.locator('.pop-menu')).toContainText('Profiles');
    await expect(page).toHaveScreenshot('profile-menu.png');
    await page.locator('.pop-menu').getByText('Sam').click();
    await expect(page.locator('.pop-menu')).toBeHidden();
    await go('#album/2');
    await expect(like).not.toHaveClass(/liked/);
    await page.locator('#np-queue').click();
    await page.locator('#drawer-tab-history').click();
    await expect(page.locator('#history-list')).toContainText('What Sam listened to');
    await page.keyboard.press('Escape');
    await go('#library');
    await page.locator('#profile-btn').click();
    await page.locator('.pop-menu').getByText('Robin').click();
    await go('#album/2');
    await expect(like).toHaveClass(/liked/);
  });

  test('up next: a letter on the tracks somebody else added', async ({ page }) => {
    await knows(page, 'main');
    await mockApi(page, { live: 'people' });
    await page.goto('/#library');
    await expect(page.locator('#library-grid > *').first()).toBeVisible();
    await page.evaluate(async () => {
      await apiPost('/api/player/play', { album_id: 2, index: 0 });
      const { made } = await apiPost('/api/profiles', { name: 'Sam', color: 'sky' });
      const headers = { 'Content-Type': 'application/json', 'X-Wax-Profile': made };
      await fetch('/api/player/queue/add', { method: 'POST', headers, body: JSON.stringify({ track_ids: [101, 102], where: 'next' }) });
      await pollStatus();
      await pollPlayer();
    });
    await page.locator('#np-queue').click();
    await expect(page.locator('#queue-list .person-by')).toHaveCount(2);
    await expect(page.locator('#queue-list .person-by').first()).toHaveAttribute('title', 'Added by Sam');
    await expect(page.locator('#queue-drawer')).toHaveScreenshot('profile-queue.png');
  });

  test('renamed or removed elsewhere while this page is open', async ({ page }) => {
    await mockApi(page, { live: 'people' });
    await page.goto('/#library');
    await expect(page.locator('#library-grid > *').first()).toBeVisible();
    const kim = await page.evaluate(async () => {
      await apiPost('/api/profiles', { name: 'Sam' });
      return (await apiPost('/api/profiles', { name: 'Kim' })).made;
    });
    await page.evaluate(() => { pollStatus(); });  // not awaited: the page may load itself anew
    await page.locator('.person-choice', { hasText: 'Kim' }).click();
    await expect(page.locator('#profile-btn')).toHaveText('K');
    await page.evaluate(id => apiPost(`/api/profiles/${id}`, { name: 'Alex' }), kim);
    await page.evaluate(() => pollStatus());
    await expect(page.locator('#profile-btn')).toHaveText('A');
    expect(await chosen(page)).toBe(kim);
    await page.evaluate(id => apiPost(`/api/profiles/${id}/remove`, {}), kim);
    await page.evaluate(() => pollStatus());
    await expect(page.locator('#profile-ask')).toBeVisible();
    await expect(page.locator('.person-choice')).toHaveCount(2);
  });

  test('a like is not left on the wall for the next person, also when neither had one', async ({ page }) => {
    await knows(page, 'main');
    await mockApi(page, { live: 'people' });
    await page.goto('/#library');
    await expect(page.locator('#library-grid > *').first()).toBeVisible();
    const { sam, kim, id } = await page.evaluate(async () => {
      const made = async name => (await apiPost('/api/profiles', { name })).made;
      return { sam: await made('Sam'), kim: await made('Kim'), id: albums[0].id };
    });
    const liked = () => page.evaluate(i => albums.find(a => a.id === i).liked, id);
    await page.evaluate(() => pollStatus());
    await page.evaluate(p => Profiles.choose(p), sam);
    await expect.poll(() => page.evaluate(() => albums.some(a => a.liked))).toBe(false);
    await page.evaluate(i => { location.hash = `#album/${i}`; }, id);
    const like = page.locator(`#view-album [data-like="album:${id}"]`).first();
    await like.click();
    await expect.poll(liked).toBe(true);
    await page.evaluate(p => Profiles.choose(p), kim);
    await expect.poll(liked).toBe(false);
  });

  test('a name with a quote: the question keeps its focus from one poll to the next', async ({ page }) => {
    await openLibrary(page, { people: [PEOPLE[0], { id: 'sam', name: 'Sam "Sunny"', color: 'sky' }] });
    const sam = page.locator('.person-choice', { hasText: 'Sunny' });
    await sam.focus();
    await page.evaluate(() => pollStatus());
    await expect(sam).toBeFocused();
  });

  /** The PIN typed in the dialog, one field after the other. */
  async function type(page, ...pins) {
    for (const pin of pins) {
      await page.locator('#pin-field').pressSequentially(pin);
    }
  }

  test('a PIN: set, asked for once, and only an admin has all the settings', async ({ page }) => {
    await knows(page, 'main');
    await mockApi(page, { live: 'people' });
    await page.goto('/#settings/profiles');
    const pin = page.locator('#settings-pin');
    await expect(pin).toContainText('Everybody can change every setting');
    const sam = await page.evaluate(async () => (await apiPost('/api/profiles', { name: 'Sam', color: 'sky' })).made);
    await page.evaluate(() => pollStatus());
    await page.evaluate(id => Profiles.choose(id), sam);
    await expect(pin).toContainText('An admin can set one');
    await expect(pin.locator('button')).toHaveCount(0);
    await page.evaluate(() => Profiles.choose('main'));
    await expect(pin.locator('button')).toHaveCount(1);
    await page.evaluate(() => Toasts.clear());
    await expect(page.locator('.app-toast')).toHaveCount(0);
    await pin.getByText('Set a PIN').click();
    await expect(page.locator('#pin-field')).toBeFocused();
    await type(page, '4821', '4822');
    await expect(page.locator('#pin-error')).toHaveText('Not the same. Choose it again.');
    await expect(page.locator('#pin-modal')).toHaveScreenshot('pin-set.png');
    await expect(page.locator('#pin-field')).toHaveAttribute('type', 'text');  // in a password field the browser offers to make up a password
    await type(page, '4821', '4821');
    await expect(page.locator('#pin-modal')).toBeHidden();
    await expect(pin).toContainText('Only an admin can change the settings');
    await page.evaluate(() => Toasts.clear());
    await expect(page.locator('.app-toast')).toHaveCount(0);
    await page.evaluate(() => document.activeElement.blur());
    await page.mouse.move(0, 0);
    await expect(page).toHaveScreenshot('settings-pin.png');

    // Sam is no admin
    await page.evaluate(id => Profiles.choose(id), sam);
    await expect(page.locator('#view-settings')).toHaveClass(/settings-own/);
    await expect(page.locator('#settings-pin')).toBeHidden();
    await page.evaluate(() => { location.hash = '#settings'; });
    await expect(page.locator('.settings-cat:visible')).toHaveCount(1);
    await expect(page.locator('#settings-admin')).toContainText('Listen as Me');
    await page.evaluate(() => Toasts.clear());
    await expect(page.locator('.app-toast')).toHaveCount(0);
    await expect(page).toHaveScreenshot('settings-own.png');
    await page.locator('#settings-find').fill('backup');
    await expect(page.locator('#settings-results')).toContainText('No setting matches');
    await page.locator('#settings-find').fill('');
    expect(await page.evaluate(() => apiPost('/api/profiles', { name: 'Kim' }).then(() => 'done', e => e.message))).toContain('403');

    // back to the admin: this browser knows the PIN, until it is told to ask again
    await page.locator('#settings-admin button').click();
    await expect(page.locator('#view-settings')).not.toHaveClass(/settings-own/);
    await page.evaluate(() => { location.hash = '#settings/profiles'; });
    await pin.getByText('Ask again on this browser').click();
    await expect(page.locator('#view-settings')).toHaveClass(/settings-own/);
    await page.evaluate(() => { location.hash = '#settings'; });
    await page.locator('#settings-admin').getByText('Enter the PIN').click();
    await type(page, '0000');
    await expect(page.locator('#pin-error')).toHaveText('This is not the PIN.');
    await type(page, '4821');
    await expect(page.locator('#pin-modal')).toBeHidden();
    await expect(page.locator('#view-settings')).not.toHaveClass(/settings-own/);
  });

  test('profiles: their order, dragged by the dots or moved with the arrow keys, the same everywhere', async ({ page }) => {
    await knows(page, 'main');
    await mockApi(page, { live: 'people' });
    await page.goto('/#settings/profiles');
    const names = () => page.locator('.person-line .truncate').allTextContents();
    await expect(page.locator('.person-line')).toHaveCount(1);
    await expect(page.locator('.person-handle')).toHaveCount(0);  // alone: nothing to order
    await page.evaluate(async () => {
      await apiPost('/api/profiles/main', { name: 'Anna' });
      for (const name of ['Ben', 'Clara', 'Dora']) await apiPost('/api/profiles', { name });
      await pollStatus();
    });
    await expect.poll(names).toEqual(['Anna', 'Ben', 'Clara', 'Dora']);
    const touch = await page.locator('.person-line').last().evaluate(l => {
      const [line, dots, pencil] = [l, l.querySelector('.person-handle'), l.querySelector('[title="Edit"]')].map(e => e.getBoundingClientRect());
      return [dots.width, dots.height, line.right - dots.right, dots.left >= pencil.right];
    });
    expect(touch).toEqual([44, 44, 0, true]);  // room for a finger, and a miss does not open Edit
    const sent = [];
    page.on('request', r => { if (r.url().endsWith('/api/profiles/order')) sent.push(r.postDataJSON().ids.length); });
    await page.locator('#settings-profiles').evaluate(el => el.scrollIntoView({ block: 'center' }));
    const at = async n => { const b = await page.locator('.person-handle').nth(n).boundingBox(); return [b.x + b.width / 2, b.y + b.height / 2]; };
    const [x, y] = await at(3), [, second] = await at(1), [, third] = await at(2);
    await page.mouse.move(x, y);
    await page.mouse.down();
    await page.mouse.move(x, (third + second) / 2, { steps: 5 });
    await expect(page.locator('.person-line.dragged')).toContainText('Dora');
    await page.waitForTimeout(250);
    await expect(page.locator('#settings-profiles')).toHaveScreenshot('profiles-dragged.png');
    await page.keyboard.press('Escape');  // let go where it was
    await page.mouse.up();
    expect(await names()).toEqual(['Anna', 'Ben', 'Clara', 'Dora']);
    expect(sent).toEqual([]);
    await page.mouse.move(x, y);
    await page.mouse.down();
    await page.mouse.move(x, second, { steps: 5 });
    await page.mouse.up();
    await expect.poll(names).toEqual(['Anna', 'Dora', 'Ben', 'Clara']);
    await expect.poll(() => sent).toEqual([4]);
    // quick presses on the keys, the first answer the slowest: the last order stays, and so does the focus
    let slow = 0;
    await page.route('**/api/profiles/order', async r => {
      await new Promise(done => setTimeout(done, slow++ ? 0 : 400));
      return r.fallback();
    });
    await page.locator('.person-handle').nth(1).focus();
    for (const key of ['ArrowDown', 'ArrowDown', 'ArrowDown']) await page.keyboard.press(key);  // the last place already, the third time
    await expect(page.locator('#profile-say')).toHaveText('Dora, 4 of 4');
    await page.evaluate(() => pollStatus());  // it still says the order of before
    expect(await names()).toEqual(['Anna', 'Ben', 'Clara', 'Dora']);
    const known = () => page.evaluate(async () => (await apiGet('/api/status')).profiles.sort((a, b) => a.place - b.place).map(p => p.name));
    await expect.poll(known).toEqual(['Anna', 'Ben', 'Clara', 'Dora']);
    expect(await names()).toEqual(['Anna', 'Ben', 'Clara', 'Dora']);
    await expect(page.locator('.person-handle').nth(3)).toBeFocused();
    await page.keyboard.press('ArrowUp');
    await expect.poll(known).toEqual(['Anna', 'Ben', 'Dora', 'Clara']);
    await page.locator('#profile-btn').click();
    await expect.poll(() => page.locator('.pop-name').allTextContents()).toEqual(['Anna', 'Ben', 'Dora', 'Clara', 'Profiles…']);
    await page.keyboard.press('Escape');
    // not saved: as it was, with a word
    await page.unroute('**/api/profiles/order');
    await page.route('**/api/profiles**', r => r.abort());  // the server is away: nor can they be read again
    await page.route('**/api/profiles/order', r => r.abort());
    await page.locator('.person-handle').first().focus();
    await page.keyboard.press('ArrowDown');
    await expect(page.locator('body')).toContainText('Could not save the order');
    await expect.poll(names).toEqual(['Anna', 'Ben', 'Dora', 'Clara']);
    await expect(page.locator('.person-handle').first()).toBeFocused();
  });

  test('profiles: moved without dragging, by the menu of the dots', async ({ page }) => {
    await knows(page, 'main');
    await mockApi(page, { live: 'people' });
    await page.goto('/#settings/profiles');
    await expect(page.locator('.person-line')).toHaveCount(1);
    await page.evaluate(async () => {
      await apiPost('/api/profiles/main', { name: 'Anna' });
      for (const name of ['Ben', 'Clara']) await apiPost('/api/profiles', { name });
      await pollStatus();
    });
    const names = () => page.locator('.person-line .truncate').allTextContents(), item = name => page.getByRole('menuitem', { name });
    await expect.poll(names).toEqual(['Anna', 'Ben', 'Clara']);
    await page.getByRole('button', { name: 'Move Anna' }).click();
    await item('Move down').click();
    await expect(page).toHaveScreenshot('profiles-moved.png');
    await item('Move down').press('Enter');
    await expect(page.locator('#profile-say')).toHaveText('Anna, 3 of 3');
    await item('Move down').press('Enter');  // the last place already
    const known = () => page.evaluate(async () => (await apiGet('/api/status')).profiles.sort((a, b) => a.place - b.place).map(p => p.name));
    await expect.poll(known).toEqual(['Ben', 'Clara', 'Anna']);
    await page.keyboard.press('Escape');
    await expect(page.locator('.person-handle').nth(2)).toBeFocused();
    await expect(page.locator('#settings-profiles')).toBeVisible();  // Esc closed the menu, and nothing else
  });

  test('profiles: a line is held while news come, moved while a failed order is read again, and a late answer', async ({ page }) => {
    await knows(page, 'main');
    await mockApi(page, { live: 'people' });
    await page.goto('/#settings/profiles');
    const names = () => page.locator('.person-line .truncate').allTextContents();
    const known = () => page.evaluate(async () => (await apiGet('/api/status')).profiles.sort((a, b) => a.place - b.place).map(p => p.name));
    await expect(page.locator('.person-line')).toHaveCount(1);
    await page.evaluate(async () => {
      await apiPost('/api/profiles/main', { name: 'Anna' });
      for (const name of ['Ben', 'Clara']) await apiPost('/api/profiles', { name });
      await pollStatus();
    });
    await expect.poll(names).toEqual(['Anna', 'Ben', 'Clara']);
    await page.locator('#settings-profiles').evaluate(el => el.scrollIntoView({ block: 'center' }));
    // somebody else puts them in another order, and somebody new comes, while Anna is held: she goes behind Ben all the same
    const at = async n => { const b = await page.locator('.person-handle').nth(n).boundingBox(); return [b.x + b.width / 2, b.y + b.height / 2]; };
    const [x, y] = await at(0), [, second] = await at(1);
    await page.mouse.move(x, y);
    await page.mouse.down();
    await page.mouse.move(x, second, { steps: 5 });
    const read = page.waitForResponse(r => r.url().endsWith('/api/profiles'));
    await page.evaluate(async () => {
      const ids = Profiles.list().map(p => p.id);
      await apiPost('/api/profiles/order', { ids: [ids[2], ids[1], ids[0]] });
      await pollStatus();
    });
    await read;
    await expect(page.locator('.person-line.dragged')).toContainText('Anna');  // still held
    await page.mouse.up();
    await expect.poll(known).toEqual(['Ben', 'Anna', 'Clara']);
    await expect.poll(names).toEqual(['Ben', 'Anna', 'Clara']);
    // an answer that was asked before a move, and comes after it was saved
    let go;
    const held = new Promise(done => { go = done; });
    let first = true;
    await page.route('**/api/profiles', async r => {
      if (!first) return r.fallback();
      first = false;
      await held;
      return r.fulfill({ json: before });
    });
    const before = await page.evaluate(() => fetch('/api/status').then(r => r.json()).then(s => ({ profiles: s.profiles, profile: 'main', colors: ['sand'], most: 12 })));
    await page.evaluate(() => { Profiles.renderSettings(); });
    await page.locator('.person-handle').first().focus();
    await page.keyboard.press('ArrowDown');
    await expect.poll(known).toEqual(['Anna', 'Ben', 'Clara']);
    const drawn = page.evaluate(() => new Promise(done => {  // every order that is drawn from now on
      const seen = [], box = document.getElementById('settings-profiles');
      new MutationObserver(() => seen.push([...box.querySelectorAll('.person-line .truncate')].map(n => n.textContent).join())).observe(box, { childList: true });
      setTimeout(() => done(seen), 500);
    }));
    const late = page.waitForResponse(r => r.url().endsWith('/api/profiles'));
    go();
    await late;
    expect((await drawn).filter(o => o !== 'Anna,Ben,Clara')).toEqual([]);
    expect(await names()).toEqual(['Anna', 'Ben', 'Clara']);
    await page.unroute('**/api/profiles');
    // the first order fails; the next one is made while the profiles are read again: it is sent
    let again;
    const reading = new Promise(done => { again = done; });
    let refuse = true;
    await page.route('**/api/profiles/order', r => { if (!refuse) return r.fallback(); refuse = false; return r.abort(); });
    await page.route('**/api/profiles', async r => { await reading; return r.fallback(); });
    await page.locator('.person-handle').first().focus();
    await page.keyboard.press('ArrowDown');
    await expect(page.locator('body')).toContainText('Could not save the order');
    await page.locator('.person-handle').nth(2).focus();
    await page.keyboard.press('ArrowUp');
    await expect.poll(known).toEqual(['Anna', 'Clara', 'Ben']);
    again();
    await expect.poll(names).toEqual(['Anna', 'Clara', 'Ben']);
  });

  test('the first profile hands the admin over to another one, before there is a PIN', async ({ page }) => {
    await knows(page, 'main');
    await mockApi(page, { live: 'people' });
    await page.goto('/#settings/profiles');
    const row = name => page.locator('#settings-profiles > *', { hasText: name });
    const edit = async name => { await row(name).locator('[title="Edit"]').click(); await expect(page.locator('#profile-modal')).toBeVisible(); };
    const save = async () => { await page.locator('#profile-save').click(); await expect(page.locator('#profile-modal')).toBeHidden(); };
    const admin = page.locator('#profile-admin');
    await expect(row('Me')).not.toContainText('Admin');  // alone: nothing to say
    await page.evaluate(async () => { await apiPost('/api/profiles', { name: 'Sam', color: 'sky' }); await pollStatus(); });
    await expect(row('Me')).toContainText('Admin');
    await edit('Me');
    await expect(admin).toBeChecked();
    await expect(admin).toBeDisabled();
    await expect(page.locator('#profile-modal')).toContainText('make somebody else an admin first');
    await save();
    await edit('Sam');
    await admin.check();
    await expect(page.locator('#profile-modal')).toHaveScreenshot('profile-admin.png');
    await save();
    await edit('Me');
    await admin.uncheck();
    await save();
    await expect(row('Me')).not.toContainText('Admin');
    await expect(page.locator('#settings-pin')).toContainText('An admin can set one: Sam.');
    await expect(page.locator('#settings-pin button')).toHaveCount(0);
    await edit('Sam');
    await expect(admin).toBeDisabled();
    await expect(page.locator('#profile-remove')).toBeHidden();  // nothing in it yet, but the only admin
    // another colour says nothing of the admin, which another page may have changed meanwhile
    const saved = page.waitForRequest(r => r.method() === 'POST' && r.url().includes('/api/profiles/'));
    await page.locator('.person-color[data-person="leaf"]').click();
    await save();
    expect((await saved).postDataJSON()).toEqual({ name: 'Sam', color: 'leaf' });
    // what only an admin gets is asked for as the one who listens here
    const sam = await page.evaluate(() => { const { id } = Profiles.list().find(p => p.name === 'Sam'); Profiles.choose(id); return id; });
    for (const [path, what] of [['/api/fs', () => { browseFolders('/music'); }], ['/api/libraries/add', () => { _folderCommand('add', { path: '/music' }); }]]) {
      const asked = page.waitForRequest(r => r.url().includes(path));
      await page.evaluate(what);
      expect((await asked).headers()['x-wax-profile']).toBe(sam);
    }
    await page.evaluate(() => { location.hash = '#settings/backup'; });
    await expect(page.locator('a[href*="/api/backup/download/"]').first()).toHaveAttribute('href', new RegExp(`profile=${sam}$`));
  });

  test('choosing an admin asks for the PIN; without it, the question comes back', async ({ page }) => {
    await mockApi(page, { live: 'people' });
    await page.goto('/#library');
    await expect(page.locator('#library-grid > *').first()).toBeVisible();
    await page.evaluate(async () => {
      await apiPost('/api/profiles', { name: 'Sam' });
      await apiPost('/api/admin/pin', { pin: '4821' });
      await apiPost('/api/admin/lock');
      await pollStatus();
    });
    await page.locator('.person-choice', { hasText: 'Me' }).click();
    await expect(page.locator('#pin-text')).toContainText('Me is an admin');
    await page.keyboard.press('Escape');
    await expect(page.locator('#profile-ask')).toBeVisible();
    expect(await chosen(page)).toBeNull();
    await page.locator('.person-choice', { hasText: 'Me' }).click();
    await type(page, '4821');
    await expect.poll(() => chosen(page)).toBe('main');
    await expect(page.locator('#profile-ask')).toBeHidden();
  });

  test('an easy new PIN is refused, and only the new one is asked again', async ({ page }) => {
    await mockApi(page, { live: 'people' });
    await page.goto('/#settings/profiles');
    await page.locator('#settings-pin').getByRole('button', { name: 'Set a PIN' }).click();
    await type(page, '1234');
    await type(page, '1234');
    await expect(page.locator('#pin-error')).toHaveText('That one is easy to guess. Choose another.');
    await expect(page.locator('#pin-fields')).toContainText('New PIN');
    await type(page, '4821');
    await type(page, '4821');
    await expect(page.locator('#pin-modal')).toBeHidden();
    await page.locator('#settings-pin').getByRole('button', { name: 'Change it' }).click();
    await type(page, '4821');
    await type(page, '7777');
    await type(page, '7777');
    await expect(page.locator('#pin-error')).toHaveText('That one is easy to guess. Choose another.');
    await type(page, '5079');  // the old one is not asked again
    await type(page, '5079');
    await expect(page.locator('#pin-modal')).toBeHidden();
  });

  /** Everybody's page with a PIN, asked for it. */
  async function asked(page, pin = '4821', before = () => {}) {
    await mockApi(page, { live: 'people' });
    await before();
    await page.goto('/#settings');
    await page.evaluate(async p => { await apiPost('/api/admin/pin', { pin: p }); await apiPost('/api/admin/lock'); await pollStatus(); }, pin);
    await page.locator('#settings-admin').getByText('Enter the PIN').click();
    await expect(page.locator('#pin-field')).toBeFocused();
  }

  test('the PIN in boxes: the 4th digit sends it once; wrong, it is empty and ready', async ({ page }) => {
    await asked(page);
    const sent = [];
    let go = null;
    await page.route('**/api/admin/unlock', async r => { sent.push(r.request().postDataJSON().pin); await new Promise(done => { go = done; }); await r.fallback(); });
    const field = page.locator('#pin-field'), boxes = page.locator('.number-box'), said = page.locator('#number-boxes-typed');
    await field.pressSequentially('48');
    await expect(boxes).toHaveText(['•', '8', '', '']);  // the last one can be read, for a moment
    await expect(boxes).toHaveText(['•', '•', '', '']);
    await expect(said).toHaveText('2 of 4 typed');
    expect(await page.locator('#pin-modal').ariaSnapshot()).not.toMatch(/\b(48|8)\b/);
    await expect(page.locator('#pin-buttons')).toBeHidden();
    await page.keyboard.press('Backspace');
    await field.pressSequentially('x0');
    await expect(said).toHaveText('2 of 4 typed');
    await field.pressSequentially('0012');  // two more than it takes
    await expect.poll(() => sent).toEqual(['4000']);
    await expect(page.locator('#pin-wait')).toBeVisible();
    await expect(field).toBeFocused();
    await expect(boxes).toHaveText(['•', '•', '•', '•']);  // the last one is never shown
    go();
    await expect(page.locator('#pin-error')).toHaveText('This is not the PIN.');
    await expect(boxes).toHaveText(['', '', '', '']);
    await expect(field).toBeFocused();
    await expect(page.locator('#pin-wait')).toBeHidden();
    await expect(page.locator('#pin-modal')).toHaveScreenshot('pin-wrong.png');
    await field.pressSequentially('4821');
    await expect(page.locator('#pin-error')).toHaveText('');
    await expect.poll(() => sent).toEqual(['4000', '4821']);
    go();
    await expect(page.locator('#pin-modal')).toBeHidden();
  });

  /** Admins[what] of a page with a PIN, its requests held back: h.sent, h.go(), h.answer (else the pretend server's own). */
  async function held(page, what, url) {
    await asked(page);
    const h = { sent: [], errors: [] };
    page.on('pageerror', e => h.errors.push(e.message));
    await page.keyboard.press('Escape');
    await expect(page.locator('#pin-modal')).toBeHidden();
    await page.route(url, async r => {
      h.sent.push(r.request().postDataJSON());
      await new Promise(done => { h.go = done; });
      await (h.answer ? r.fulfill(h.answer) : r.fallback());
    });
    await page.evaluate(w => { window.ran = 0; Admins[w](w === 'enter' ? () => { window.ran += 1; } : undefined); }, what);
    return h;
  }

  test('a key held down types one digit, and Enter during a request sends no second one', async ({ page }) => {
    const h = await held(page, 'enter', '**/api/admin/unlock');
    for (let i = 0; i < 12; i++) await page.keyboard.down('7');
    await page.keyboard.up('7');
    await expect(page.locator('#number-boxes-typed')).toHaveText('1 of 4 typed');
    await page.locator('#pin-field').pressSequentially('777');
    await expect.poll(() => h.sent.length).toBe(1);
    await page.keyboard.press('Enter');
    await page.keyboard.press('Enter');
    await page.waitForTimeout(200);
    expect(h.sent).toEqual([{ pin: '7777' }]);
    h.go();
    await expect(page.locator('#pin-error')).toHaveText('This is not the PIN.');
  });

  test('no digit of the PIN is in the page but the one just typed, and the last is never shown', async ({ page }) => {
    const h = await held(page, 'enter', '**/api/admin/unlock');
    await page.evaluate(() => {
      window.seen = [];
      const look = () => window.seen.push([...document.querySelectorAll('.number-box')].map(b => b.textContent).join(''));
      new MutationObserver(look).observe(document.getElementById('pin-boxes'), { subtree: true, childList: true, characterData: true });
    });
    await page.locator('#pin-field').pressSequentially('4821');
    await expect.poll(() => h.sent.length).toBe(1);
    expect(await page.evaluate(() => window.seen.join(' '))).not.toContain('1');
    const parts = await page.evaluate(() => [document.getElementById('pin-field').value, document.getElementById('pin-boxes').innerHTML.replace(/number-boxes?|\bof 4\b|4 typed|4 digits|4th/g, '')]);
    expect(parts[0]).toBe('••••');
    expect(parts[1]).not.toMatch(/4821|821|48/);
    h.go();
    await expect(page.locator('#pin-modal')).toBeHidden();
  });

  test('a keyboard that sends all it has written with each key: the digits are right', async ({ page }) => {
    const h = await held(page, 'enter', '**/api/admin/unlock');
    const keys = await page.context().newCDPSession(page);
    const write = async all => { for (const text of all) await keys.send('Input.imeSetComposition', { text, selectionStart: text.length, selectionEnd: text.length }); };
    const field = page.locator('#pin-field'), typed = page.locator('#number-boxes-typed');
    await write(['0', '00', '000', '0000']);
    await expect.poll(() => h.sent).toEqual([{ pin: '0000' }]);
    await expect(field).toHaveValue('••••');
    await write(['5', '57']);  // while it is on its way: not taken, and not kept for later
    await expect(field).toHaveValue('••••');
    h.go();
    await expect(page.locator('#pin-error')).toHaveText('This is not the PIN.');
    await expect(field).toHaveValue('');
    await write(['4']);
    await expect(typed).toHaveText('1 of 4 typed');
    await write(['48', '482', '4821']);
    await expect.poll(() => h.sent.length).toBe(2);
    expect(h.sent[1]).toEqual({ pin: '4821' });
    h.go();
    await expect(page.locator('#pin-modal')).toBeHidden();
  });

  test('the PIN dialog closed during a request: what needed it does not run; a wrong answer comes too late', async ({ page }) => {
    const h = await held(page, 'enter', '**/api/admin/unlock');
    const field = page.locator('#pin-field'), dialog = page.locator('#pin-modal');
    await field.pressSequentially('0000');
    await expect.poll(() => h.sent.length).toBe(1);
    await page.keyboard.press('Escape');
    await expect(dialog).toBeHidden();
    h.go();
    await page.waitForTimeout(200);
    await page.evaluate(() => { Admins.enter(() => { window.ran += 1; }); });
    await expect(page.locator('#pin-error')).toHaveText('');
    await field.pressSequentially('4821');
    await expect.poll(() => h.sent.length).toBe(2);
    await page.keyboard.press('Escape');
    h.go();  // the right one, while it closes
    await expect.poll(() => page.evaluate(() => Admins.ok())).toBe(true);
    await expect(dialog).toBeHidden();
    expect([await page.evaluate(() => window.ran), h.errors]).toEqual([0, []]);
  });

  test('the PIN dialog closed and opened at once is whole, and what waits for it is kept', async ({ page }) => {
    await asked(page);
    await page.keyboard.press('Escape');
    await page.evaluate(() => { window.ran = 0; Admins.enter(() => { window.ran += 1; }); });
    await expect(page.locator('#pin-field')).toBeFocused();
    await page.waitForTimeout(350);  // the end of the first one would have come by now
    await page.locator('#pin-field').pressSequentially('4821');
    await expect.poll(() => page.evaluate(() => window.ran)).toBe(1);
  });

  test('the server away, or something else in the way, is no wrong PIN: no red boxes', async ({ page }) => {
    const h = await held(page, 'remove', '**/api/admin/pin');
    h.answer = { status: 409, json: { error: 'turn off Wax Everywhere first' } };
    await page.locator('#pin-field').pressSequentially('4821');
    await page.locator('#pin-save').click();
    await expect.poll(() => h.sent.length).toBe(1);
    h.go();
    await expect(page.locator('#pin-error')).toHaveText('Turn off Wax Everywhere first.');
    await expect(page.locator('.number-boxes')).not.toHaveClass(/is-wrong/);
  });

  test('a server that does not say how long the PIN is: the field and the button', async ({ page }) => {
    await mockApi(page, { live: 'people' });
    await page.goto('/#settings');
    await page.evaluate(() => { Admins.take({ pin: true, device: false, may: false }); Admins.enter(); });
    await expect(page.locator('#pin-field')).toBeFocused();
    await expect(page.locator('.number-box')).toHaveCount(0);
    await expect(page.locator('#pin-save')).toBeVisible();
  });

  test('the PIN filled in at once waits for OK, and none is pasted', async ({ page }) => {
    await asked(page);
    const field = page.locator('#pin-field');
    for (const [kind, type] of [['ClipboardEvent', 'paste'], ['DragEvent', 'drop']]) {
      expect(await field.evaluate((f, [k, t]) => !f.dispatchEvent(new window[k](t, { bubbles: true, cancelable: true })), [kind, type]), type).toBe(true);
    }
    await field.fill('4821');
    await expect(page.locator('#pin-save')).toBeVisible();
    await page.waitForTimeout(300);
    await expect(page.locator('#pin-modal')).toBeVisible();
    await page.keyboard.press('Enter');
    await expect(page.locator('#pin-modal')).toBeHidden();
  });

  test('a longer PIN has a field and a button', async ({ page }) => {
    await asked(page, '482148');
    await expect(page.locator('.number-box')).toHaveCount(0);
    await expect(page.locator('#pin-field')).toHaveCSS('-webkit-text-security', 'disc');
    await page.locator('#pin-field').pressSequentially('482148');
    await page.locator('#pin-save').click();
    await expect(page.locator('#pin-modal')).toBeHidden();
  });

  test('too many wrong PINs: counted down, then ready', async ({ page }) => {
    await asked(page, '4821', () => page.clock.install({ time: new Date(FAKE.NOW * 1000) }));
    await page.route('**/api/admin/unlock', r => r.fulfill({ status: 429, json: { error: 'this is not the PIN: try again in 30 seconds', wait: 30 } }), { times: 1 });
    await page.locator('#pin-field').pressSequentially('0000');
    const says = page.locator('#pin-error [aria-hidden]');
    await expect(says).toHaveText('Try again in 30 seconds.');
    await page.clock.fastForward(10000);
    await expect(says).toHaveText(/^Try again in (20|19) seconds\.$/);
    await page.locator('#pin-field').pressSequentially('4821');
    await expect(page.locator('#number-boxes-typed')).toHaveText('0 of 4 typed');
    await page.clock.fastForward(21000);
    await expect(page.locator('#pin-error')).toHaveText('');
    await expect(page.locator('#pin-field')).toBeFocused();
    await expect(page.locator('#number-boxes-typed')).toHaveText('0 of 4 typed');
    await page.locator('#pin-field').pressSequentially('4821');
    await expect(page.locator('#pin-modal')).toBeHidden();
  });

  test('removing the PIN takes a button', async ({ page }) => {
    await mockApi(page, { live: 'people' });
    await page.goto('/#settings/profiles');
    await page.evaluate(async () => { await apiPost('/api/admin/pin', { pin: '4821' }); await pollStatus(); });
    await page.locator('#settings-pin').getByText('Remove it').click();
    await expect(page.locator('#pin-save')).toBeHidden();
    await page.locator('#pin-field').pressSequentially('4821');
    await expect(page.locator('#pin-save')).toHaveText('Remove the PIN');
    await page.locator('#pin-save').click();
    await expect(page.locator('#pin-modal')).toBeHidden();
    await expect(page.locator('#settings-pin')).toContainText('Set a PIN');
  });

  test('the boxes of the PIN on a narrow phone with the largest text, in each theme', async ({ page }) => {
    await page.setViewportSize({ width: 320, height: 640 });
    await asked(page);
    await page.locator('#pin-field').pressSequentially('48');
    for (const theme of await page.evaluate(() => WaxDesign.themes.map(t => t.id))) {
      await page.evaluate(id => { WaxDesign.apply(id); document.documentElement.style.setProperty('--wx-text-scale', '1.3'); }, theme);
      expect(await page.evaluate(() => {
        const all = [...document.querySelectorAll('.number-box')].map(b => b.getBoundingClientRect()), d = document.querySelector('#pin-modal .app-modal-content').getBoundingClientRect();
        return all.every((b, i) => b.left > d.left && b.right < d.right && b.width > 30 && (!i || b.left > all[i - 1].right));
      }), theme).toBe(true);
    }
  });

  test('who is no admin and opens a closed page of the settings has what is theirs', async ({ page }) => {
    await mockApi(page, { live: 'people' });
    await page.goto('/#library');
    await expect(page.locator('#library-grid > *').first()).toBeVisible();
    await page.evaluate(async () => {
      const { made } = await apiPost('/api/profiles', { name: 'Sam' });
      await apiPost('/api/admin/pin', { pin: '4821' });
      await apiPost('/api/admin/lock');
      WaxProfile.set(made);
      location.hash = '#settings/devices';
    });
    await page.reload();
    await expect(page.locator('#settings-admin')).toContainText('Listen as Me');
    await expect(page.locator('[data-settings-page="devices"]')).toBeHidden();
    // an admin elsewhere makes Sam one: what the note offers is another thing now
    await page.evaluate(() => Profiles.seen({ profiles: Profiles.list().map(p => ({ ...p, admin: true })), admin: { pin: true, device: false, may: false } }));
    await expect(page.locator('#settings-admin')).toContainText('Enter the PIN');
  });

  test('another colour for the first one, who has no name yet', async ({ page }) => {
    await mockApi(page, { live: 'people' });
    await page.goto('/#settings/profiles');
    await page.locator('[data-profile="main"] [title="Edit"]').click();
    await expect(page.locator('#profile-name')).toHaveAttribute('placeholder', 'Me');
    await page.locator('.person-color[data-person="leaf"]').click();
    await page.locator('#profile-save').click();
    await expect(page.locator('#profile-modal')).toBeHidden();
    await expect(page.locator('#settings-profiles [data-person="leaf"]')).toHaveText('M');
  });

  test('what the server refuses is said in the dialog; a tablet on a stand is not asked', async ({ page }) => {
    await mockApi(page, { live: 'people' });
    await page.goto('/#settings/profiles');
    await page.evaluate(() => apiPost('/api/profiles', { name: 'Sam' }).then(() => { localStorage.setItem('wp.profile', 'main'); return pollStatus(); }));
    await page.locator('#profile-add').click();
    await page.locator('#profile-name').fill('sam');
    await page.locator('#profile-save').click();
    await expect(page.locator('#profile-error')).not.toBeEmpty();
    await expect(page.locator('#profile-modal')).toBeVisible();
    await page.evaluate(() => localStorage.removeItem('wp.profile'));
    await page.goto('/?now');
    await page.evaluate(() => pollStatus());
    await expect(page.locator('#profile-ask')).toBeHidden();
  });
});

test.describe('Setup wizard', () => {
  const FOLDER = { name: '', path: '/music', display: '/music', primary: true, available: true, tracks: 0 };

  async function openSetup(page, setup = {}) {
    await mockApi(page, { player: null, setup });
    await page.goto('/#library');
    await expect(page.locator('#setup-wizard')).toBeVisible();
    await page.waitForLoadState('networkidle');
  }

  test('music folder', async ({ page }) => {
    const asked = page.waitForRequest(r => new URL(r.url()).pathname === '/api/fs');
    await openSetup(page, { folders: [FOLDER] });
    expect(new URL((await asked).url()).searchParams.get('path'), 'the music folder, not the home folder (/app in Docker)').toBe('');
    await expect(page.locator('#setup-browser')).toContainText('Vinyl Rips');
    await expect(page.locator('#setup-next')).toBeEnabled();
    await expect(page).toHaveScreenshot('setup-folder.png');
  });

  test('music that already plays: its bar does not cover the buttons', async ({ page }) => {
    await mockApi(page, { setup: { folders: [FOLDER] } });
    await page.goto('/#library');
    await expect(page.locator('#setup-next')).toBeEnabled();
    await page.waitForLoadState('networkidle');
    await page.waitForTimeout(300);
    await page.locator('#setup-next').click({ timeout: 3000 });
    await expect(page.locator('#now-playing')).toBeHidden();
  });

  test('no folder yet', async ({ page }) => {
    await openSetup(page);
    await expect(page.locator('#setup-next')).toBeDisabled();
  });

  test('device', async ({ page }) => {
    await openSetup(page, { folders: [FOLDER] });
    await page.locator('#setup-next').click();
    await expect(page.locator('#setup-step')).toContainText('Living Room');
    await expect(page).toHaveScreenshot('setup-device.png');
  });

  test('a double click on Next is one step', async ({ page }) => {
    await openSetup(page, { folders: [FOLDER] });
    await page.locator('#setup-next').dblclick();
    await expect(page.locator('#setup-title')).toHaveText('Where do you listen?');
    await page.waitForTimeout(200);
    await expect(page.locator('#setup-title')).toHaveText('Where do you listen?');
  });

  test('no device found: it can play in this browser meanwhile', async ({ page }) => {
    await openSetup(page, { folders: [FOLDER] });
    await page.route('**/api/renderers', r => r.fulfill({ json: { renderers: [], selected: '', queue_mode: 'device', searching: false, last_search: 0, filter: '', listener_error: '' } }));
    await page.locator('#setup-next').click();
    await expect(page.locator('#setup-step')).toContainText('Meanwhile you can listen in this browser');
    await expect(page.locator('#setup-next')).toContainText('Skip for now');
    await expect(page.locator('#setup-next')).toBeEnabled();
    await page.locator('#setup-back').click();
    await expect(page.locator('#setup-title')).toHaveText('Where is your music?');
    await page.locator('#setup-next').click();
    await expect(page.locator('#setup-title')).toHaveText('Where do you listen?');  // drawn again, though nothing changed in it
  });

  test('album info online', async ({ page }) => {
    await openSetup(page, { folders: [FOLDER] });
    await page.locator('#setup-next').click();
    await expect(page.locator('#setup-step')).toContainText('Living Room');
    await page.locator('#setup-next').click();
    await expect(page.locator('#setup-title')).toHaveText('Album info and covers');
    await expect(page).toHaveScreenshot('setup-online.png');
  });
});

test.describe('Browse', () => {
  test('artists', async ({ page }) => {
    await openLibrary(page);
    await page.locator('#browse-tabs [data-mode="artists"]').click();
    await expect(page).toHaveURL(/#library\/artists$/);
    // A to Z, "The Quiet Harbour" under Q; two albums
    await expect(page.locator('#browse-body .browse-card', { hasText: 'The Quiet Harbour' })).toContainText('2 albums');
    await expect(page).toHaveScreenshot('browse-artists.png');
    await page.locator('#browse-body .browse-card', { hasText: 'The Quiet Harbour' }).click();
    await expect(page.locator('#browse-body h2')).toHaveText('The Quiet Harbour');
    await expect(page.locator('#library-grid > *')).toHaveCount(2);
    await expect(page).toHaveScreenshot('browse-artist.png');
  });

  test('album page links to its artist', async ({ page }) => {
    await openAlbum(page, 1);
    await page.locator('#view-album a', { hasText: 'The Quiet Harbour' }).click();
    await expect(page).toHaveURL(/#library\/artists\/the%20quiet%20harbour$/);
    await expect(page.locator('#library-grid > *')).toHaveCount(2);
  });

  test('genres', async ({ page }) => {
    await openLibrary(page);
    await page.locator('#browse-tabs [data-mode="genres"]').click();
    await expect(page).toHaveURL(/#library\/genres$/);
    await expect(page.locator('#browse-body .browse-card', { hasText: 'Electronic' })).toContainText('2 albums');  // "Techno, Electronic" counts
    await expect(page).toHaveScreenshot('browse-genres.png');
    await page.locator('#browse-body .browse-card', { hasText: 'Ambient' }).click();
    await expect(page.locator('#browse-body h2')).toHaveText('Ambient');
    await expect(page.locator('#library-grid > *')).toHaveCount(2);
    await page.goBack();
    await expect(page.locator('#browse-body .browse-card').first()).toBeVisible();
  });

  test('record labels: cards, lines for those with one album, and the albums without', async ({ page }) => {
    await openLibrary(page, { labels: true });
    await page.locator('#browse-tabs [data-mode="labels"]').click();
    await expect(page).toHaveURL(/#library\/labels$/);
    const body = page.locator('#browse-body'), cards = body.locator('.browse-card'), lines = body.locator('.label-line');
    await expect(cards.locator('h3')).toHaveText(['Kettledrum & Moth', 'Lopsided Lantern', 'Ninth Umbrella Records']);
    await expect(lines).toHaveCount(2);
    await expect(body).toContainText('With one album · 2 labels');
    await expect(page).toHaveScreenshot('browse-labels.png');
    await body.locator('.label-rest').scrollIntoViewIfNeeded();
    await expect(page).toHaveScreenshot('browse-labels-end.png');

    await page.locator('#filter-input').fill('moth');
    await expect(cards).toHaveCount(1);
    await expect(lines).toHaveCount(0);
    await cards.click();  // the words found the label: they do not look for its albums too
    await expect(body.locator('h2')).toHaveText('Kettledrum & Moth');
    await expect(page.locator('#filter-input')).toHaveValue('');
    await expect(page.locator('#library-grid [data-album-id]')).toHaveCount(3);
    await page.goBack();
    await page.locator('#filter-input').fill('ferry');
    await expect(cards).toHaveCount(0);
    await expect(body.locator('.label-rest')).toHaveCount(0);
    await lines.click();  // its one album
    await expect(page).toHaveURL(/#album\/8$/);
    const chip = page.locator('.album-chips').getByRole('link', { name: 'Ferrywhistle' });
    await expect(chip).toHaveAttribute('href', '#library/labels/ferrywhistle');
    await chip.click();
    await expect(body.locator('h2')).toHaveText('Ferrywhistle');
    await expect(page.locator('#library-grid > *')).toHaveCount(1);

    await page.evaluate(() => { location.hash = '#library/labels'; });
    await body.locator('.label-rest').click();
    await expect(body.locator('h2')).toHaveText('Label not known');
    await expect(page.locator('#library-grid > *')).toHaveCount(await page.evaluate(() => Labels.without().length));
  });

  test('two albums are compared: whole, side by side, what differs marked; and back to the selection', async ({ page }) => {
    await openLibrary(page);
    const song = (n, title, duration) => ({ id: 100 + n, title, artist: 'The Quiet Harbour', track_no: n, disc_no: 0, duration, codec: 'flac', sample_rate: 44100, bits: 16, liked: false, plays: 0 });
    const names = ['Harbour Lights Out', 'The Long Way Round', 'Lantern Weather', 'Kettle Song', 'Northern Window', 'A Map of the Cellar', 'Ferry Timetable', 'Good Night, Boathouse'];
    const one = { id: 1, title: 'Paper Lanterns', artist: 'The Quiet Harbour', year: 2019, genre: 'Alternative', format: 'FLAC 16/44.1', track_count: 8, duration: 1800, plays: 0, liked: false, tags: ['late night'],
      labels: [{ id: 'x', name: 'Kettledrum & Moth' }], added_at: 1714737600, path: '/music/The Quiet Harbour/Paper Lanterns', art_hash: 'fake1', tracks: names.map((t, i) => song(i + 1, t, 190 + i * 9)), info: null };
    const two = { ...one, id: 2, genre: 'Rock', track_count: 9, duration: 2110, plays: 1, added_at: 1798459200, path: '/music/The Quiet Harbour/Paper Lanterns [CD]', art_hash: 'fake2',
      tracks: [...one.tracks.map((t, i) => (i === 3 ? { ...t, title: 'Kettle Song (with Mara Lindqvist)' } : { ...t, duration: t.duration + 0.6 })), song(9, 'Nets and Lamps (Remix)', 310)] };
    let fails = true;
    for (const a of [one, two]) await page.route(`**/api/albums/${a.id}`, r => (fails ? r.abort() : r.fulfill({ json: a })));
    const compare = page.locator('#select-compare');
    await page.evaluate(() => Selection.start());
    await expect(compare).toBeHidden();
    for (const id of [1, 2]) await page.locator(`#library-grid [data-album-id="${id}"] [data-act]`).click();
    await expect(page.locator('#select-count').locator('..')).toHaveText('2 selected, you can compare them');
    await expect(page).toHaveScreenshot('compare-select.png');
    await page.locator('#library-grid [data-album-id="3"] [data-act]').click();
    await expect(compare).toBeHidden();  // three are too many
    await page.locator('#library-grid [data-album-id="3"] [data-act]').click();
    await compare.click();
    await expect(page).toHaveURL(/#compare\/1,2$/);
    await expect(page.locator('#compare-body [role="alert"]')).toHaveText('The albums could not be loaded');
    fails = false;
    await page.getByRole('button', { name: 'Try again' }).click();
    const body = page.locator('#compare-body');
    await expect(body.locator('.cmp-sum')).toHaveText('The same 8 tracks, one with another title. The right one has 1 more: Nets and Lamps (Remix). Also different: Tracks, Length, Genre, Plays, Folder, Added, Cover.');
    await expect(body.locator('h2')).toBeFocused();
    await expect(page).toHaveTitle(/Compare/);
    await expect(body.locator('.cmp-chip.cmp-other').first()).toHaveText('8 tracks, the right one: 9 tracks');
    await expect(body.locator('.cmp-tracks tbody tr')).toHaveCount(9);
    await expect(body.locator('.cmp-tracks td.cmp-other')).toHaveText([/Kettle Song\s*Other title/, /Lindqvist\)\s*Other title/, /Remix\)\s*Only here/]);
    await expect(body.locator('.cmp-not')).toHaveText('Not on this one');
    const tracks = body.getByRole('table', { name: 'Tracks' });
    await expect(tracks.getByRole('columnheader')).toHaveText(['Left: Paper Lanterns', 'Right: Paper Lanterns']);
    await expect(tracks.getByRole('row')).toHaveCount(10);
    await expect(tracks.getByRole('row', { name: 'Row 4' }).getByRole('cell')).toHaveCount(2);
    await expect(body.getByRole('table', { name: 'Facts' }).getByRole('rowheader').first()).toHaveText('Record label');
    await expect(body.getByRole('button', { name: 'Play, left: Paper Lanterns' })).toBeVisible();
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
    await page.mouse.move(0, 0);  // it lay on a title, which has another color then
    // the whole page in one image: without the bars, which would stand in its middle
    await page.evaluate(() => { for (const el of document.querySelectorAll('body *')) if (getComputedStyle(el).position === 'fixed') el.style.visibility = 'hidden'; });
    await expect(page).toHaveScreenshot('compare.png', { fullPage: true });
    // the mark can be read, and its line seen, in every theme
    for (const { id } of await page.evaluate(() => WaxDesign.themes)) {
      await page.evaluate(t => WaxDesign.apply(t), id);
      const [words, line, outline] = await page.evaluate(() => {
        const rgb = c => (c.match(/[\d.]+/g) || []).map(Number), over = ([r, g, b, a = 1], under) => [r, g, b].map((v, i) => v * a + under[i] * (1 - a));
        const light = c => { const [r, g, b] = c.map(v => { const x = v / 255; return x <= 0.03928 ? x / 12.92 : ((x + 0.055) / 1.055) ** 2.4; }); return 0.2126 * r + 0.7152 * g + 0.0722 * b; };
        const contrast = (a, b) => { const [x, y] = [light(a), light(b)].sort((m, n) => n - m); return (x + 0.05) / (y + 0.05); };
        const css = el => getComputedStyle(el), ground = rgb(css(document.body).backgroundColor).slice(0, 3);
        const cell = document.querySelector('.cmp-tracks td.cmp-other'), chip = document.querySelector('.cmp-chip.cmp-other'), tint = over(rgb(css(cell).backgroundColor), ground);
        return [Math.min(contrast(rgb(css(cell.querySelector('.cmp-words')).color), tint), contrast(rgb(css(cell.querySelector('.cmp-time')).color), tint)),
          contrast(rgb(css(cell).borderLeftColor), ground), contrast(rgb(css(chip).borderTopColor), ground)];
      });
      expect([id, words >= 4.5, line >= 3, outline >= 3]).toEqual([id, true, true, true]);
      if (id === 'silver-hifi') await expect(page).toHaveScreenshot('compare-silver.png', { fullPage: true });
    }
    await page.evaluate(() => WaxDesign.apply('black-hifi'));

    await body.getByRole('link', { name: 'Right: Paper Lanterns, The Quiet Harbour' }).click();
    await expect(page).toHaveURL(/#album\/2$/);
    two.year = 2021;  // corrected meanwhile
    await page.goBack();
    await expect(body.locator('.cmp-chip').filter({ hasText: '2021' }).first()).toBeVisible();
    await expect(body.getByRole('link', { name: 'Right: Paper Lanterns, The Quiet Harbour' })).toBeFocused();
    await page.keyboard.press('Escape');
    await expect(page).toHaveURL(/#library$/);
    await expect(page.locator('#select-count')).toHaveText('2 selected');  // as it was
    await expect(compare).toBeFocused();
    await page.goto('about:blank');
    await page.goto('/#compare/1,2');  // an address of its own
    await expect(body.locator('.cmp-tracks tbody tr')).toHaveCount(9);
    fails = true;  // another person is chosen, and no answer comes: nothing of the last one stays
    await page.evaluate(() => Compare.otherPerson());
    await expect(body.getByRole('alert')).toHaveText('The albums could not be loaded');
    await expect(body.locator('table')).toHaveCount(0);
    await body.getByRole('button', { name: 'Close' }).click();
    await expect(page).toHaveURL(/#library$/);
    await expect(page.locator('#browse-tabs .active')).toBeFocused();
  });

  const TABS = ['albums', 'playlists', 'podcasts', 'artists', 'genres', 'labels', 'tags', 'folders', 'tracks'], TAGS = ['late night', 'rain', 'sea'];
  const withOrder = (more = {}) => ({ can: ['order'], tags: TAGS, order: { tabs: [...TABS], tags: [...TAGS], changed: [], usual: { tabs: TABS, tags: TAGS } }, ...more });
  const tabsSeen = page => page.locator('#browse-tabs [data-mode]:not(.hidden)'), tagsSeen = page => page.locator('#library-chips [data-tag]');
  const middle = async el => { const b = await el.boundingBox(); return [b.x + b.width / 2, b.y + b.height / 2]; };

  test('a tab and a tag are held and dragged to another place; a short click opens', async ({ page }) => {
    const opts = withOrder();
    await openLibrary(page, opts);
    const tab = mode => page.locator(`#browse-tabs [data-mode="${mode}"]`), saved = [];
    page.on('request', r => { if (r.method() === 'POST' && r.url().endsWith('/api/order')) saved.push(r.postDataJSON()); });
    await page.mouse.move(...await middle(tab('artists')));
    await page.mouse.down();
    await expect(tab('artists')).toHaveClass(/held/);
    const [x, y] = await middle(tab('albums'));
    await page.mouse.move(x + 20, y, { steps: 4 });
    await page.mouse.move(x - 20, y, { steps: 4 });
    await expect(page).toHaveScreenshot('order-held.png');
    await page.mouse.up();
    await expect(tabsSeen(page).first()).toHaveText('Artists');
    await expect(page).toHaveURL(/#library$/);  // it was dragged, not opened
    await expect.poll(() => saved).toEqual([{ tabs: ['artists', 'albums', 'playlists', 'podcasts', 'genres', 'labels', 'tags', 'folders', 'tracks'] }]);
    await expect(page.locator('#order-say')).toHaveText('Artists, 1 of 8');
    await expect(page.locator('.pop-menu')).toHaveCount(0);

    await page.mouse.move(...await middle(tagsSeen(page).first()));
    await page.mouse.down();
    await expect(tagsSeen(page).first()).toHaveClass(/held/);
    const [tx, ty] = await middle(tagsSeen(page).nth(1));
    await page.mouse.move(tx + 10, ty, { steps: 5 });
    await page.keyboard.press('Escape');  // back where it was
    await page.mouse.up();
    await page.waitForTimeout(250);  // it glides back
    await expect(tagsSeen(page)).toHaveText([/late night/, /rain/, /sea/]);
    expect(saved.length).toBe(1);
    await page.mouse.move(...await middle(tagsSeen(page).first()));
    await page.mouse.down();
    await expect(tagsSeen(page).first()).toHaveClass(/held/);
    await page.mouse.move(tx + 10, ty, { steps: 5 });
    await page.mouse.up();
    await expect(tagsSeen(page)).toHaveText([/rain/, /late night/, /sea/]);
    await expect(page.locator('#library-chips > *').first()).toHaveText('Liked');
    await expect(page.locator('#library-chips .active')).toHaveCount(0);  // no tag was chosen by it
    await tab('artists').click();
    await expect(page).toHaveURL(/#library\/artists$/);

    await page.goto('about:blank');
    await page.goto('/');  // the web app opens with the first tab
    await expect(tab('artists')).toHaveClass(/active/);
    await expect(tagsSeen(page)).toHaveText([/rain/, /late night/, /sea/]);
  });

  test('with a finger: held, a tab is dragged and the row stays; moved at once, the row scrolls', async ({ page }) => {
    test.skip(isDesktop(page), 'a finger on a phone');
    await openLibrary(page, withOrder());
    const cdp = await page.context().newCDPSession(page), row = page.locator('#browse-tabs'), tab = mode => page.locator(`#browse-tabs [data-mode="${mode}"]`);
    const touch = (type, x, y) => cdp.send('Input.dispatchTouchEvent', { type, touchPoints: type === 'touchEnd' ? [] : [{ x, y }] });
    const slide = async (x, y, by) => { for (let i = 1; i <= 8; i++) { await touch('touchMove', x + by * i / 8, y); await page.waitForTimeout(16); } };
    const [x, y] = await middle(tab('artists')), [first] = await middle(tab('albums'));
    await touch('touchStart', x, y);
    await expect(tab('artists')).toHaveClass(/held/);
    await slide(x, y, first - 20 - x);
    expect(await row.evaluate(el => el.scrollLeft)).toBe(0);  // it does not scroll too
    await touch('touchEnd');
    await expect(tabsSeen(page).first()).toHaveText('Artists');
    await expect(page).toHaveURL(/#library$/);

    await touch('touchStart', 300, y);
    await slide(300, y, -150);
    await touch('touchEnd');
    await expect.poll(() => row.evaluate(el => el.scrollLeft)).toBeGreaterThan(20);
    await expect(page.locator('.held, .pop-menu')).toHaveCount(0);
    await expect(tabsSeen(page).first()).toHaveText('Artists');

    await row.evaluate(el => { el.scrollLeft = 0; });
    const [px, py] = await middle(tab('playlists'));
    await touch('touchStart', px, py);
    await expect(tab('playlists')).toHaveClass(/held/);
    await touch('touchEnd');  // let go in its place
    await expect(page.getByRole('menuitem', { name: 'Move left' })).toBeVisible();
    await expect(page).toHaveURL(/#library$/);
  });

  test('the order by the small menu: a right click, the keyboard, or held and let go', async ({ page }) => {
    await openLibrary(page, withOrder());
    const playlists = page.locator('#browse-tabs [data-mode="playlists"]'), item = name => page.getByRole('menuitem', { name });
    await playlists.click({ button: 'right' });
    await expect(item('Usual order')).toHaveCount(0);
    await item('Move left').click();
    await expect(tabsSeen(page).first()).toHaveText('Playlists');
    await expect(item('Move left')).toHaveAttribute('aria-disabled', 'true');  // it is the first, and the menu stays
    await expect(item('Move left')).toBeFocused();
    await expect(item('Usual order')).toBeVisible();
    await expect(page.locator('#order-say')).toHaveText('Playlists, 1 of 8');
    await expect(page).toHaveScreenshot('order-menu.png');
    await page.evaluate(() => { window.said = []; new MutationObserver(() => said.push(document.getElementById('order-say').textContent)).observe(document.getElementById('order-say'), { childList: true }); });
    await page.keyboard.press('Enter');  // at the end: nothing moves, and the place is said again
    await expect.poll(() => page.evaluate(() => said.join('|'))).toBe('|Playlists, 1 of 8');
    await expect(tabsSeen(page).first()).toHaveText('Playlists');
    await page.keyboard.press('End');
    await expect(item('Usual order')).toBeFocused();
    await page.keyboard.press('Escape');
    await expect(playlists).toBeFocused();
    await expect(playlists).toHaveAccessibleDescription('Hold, right-click or press Shift+F10 to change the order');
    await page.keyboard.press('Shift+F10');
    await item('Usual order').press('Enter');
    await expect(tabsSeen(page).first()).toHaveText('Albums');
    await expect(page.locator('.pop-menu')).toHaveCount(0);
    await expect(page.locator('#order-say')).toHaveText('Playlists, 2 of 8');
    await expect(playlists).not.toHaveAttribute('aria-expanded');

    await page.mouse.move(...await middle(tagsSeen(page).last()));
    await page.mouse.down();
    await expect(tagsSeen(page).last()).toHaveClass(/held/);
    await page.mouse.up();
    await expect(item('Move right')).toHaveAttribute('aria-disabled', 'true');
    await item('Move left').press('Enter');
    await expect(tagsSeen(page)).toHaveText([/late night/, /sea/, /rain/]);
    await page.evaluate(() => { allTags = allTags.filter(t => t.tag !== 'sea'); renderChips(); });  // its last album lost it, on another device
    await item('Move right').click();
    await expect(tagsSeen(page)).toHaveText([/late night/, /rain/]);
    await page.mouse.click(5, 300);
    await expect(page.locator('.pop-menu')).toHaveCount(0);
    await page.locator('#library-chips > *', { hasText: 'Liked' }).click({ button: 'right' });
    await expect(page.locator('.pop-menu')).toHaveCount(0);
  });

  test('an order that could not be read is not written over; what is not saved goes back to what the server has', async ({ page }) => {
    const opts = withOrder({ order: { tabs: ['genres', 'artists', ...TABS.filter(t => !['genres', 'artists'].includes(t))], tags: ['sea', 'rain', 'late night'], changed: ['tabs', 'tags'], usual: { tabs: TABS, tags: TAGS } } });
    let reads = 'fail', saves = [];
    await mockApi(page, opts);
    await page.route('**/api/order', async r => {
      if (r.request().method() === 'GET') return reads === 'fail' ? r.abort() : r.fallback();
      const how = saves.shift();
      if (how) await how;
      return how ? r.abort() : r.fallback();
    });
    await page.goto('/#library');
    await expect(tabsSeen(page).first()).toHaveText('Albums');
    await expect(tagsSeen(page)).toHaveCount(3);
    await page.locator('#browse-tabs [data-mode="tags"]').click({ button: 'right' });
    await expect(page.locator('.pop-menu')).toHaveCount(0);  // nobody knows the order: nothing moves
    reads = 'well';
    await page.evaluate(() => Order.load());
    await expect(tabsSeen(page).first()).toHaveText('Genres');
    await expect(tagsSeen(page)).toHaveText([/sea/, /rain/, /late night/]);

    // three quick moves of a tag and one of a tab, and the first request fails: all of it goes back
    let go;
    saves = [new Promise(done => { go = done; })];
    await tagsSeen(page).first().click({ button: 'right' });
    const right = page.getByRole('menuitem', { name: 'Move right' });
    await right.click();
    await right.click();
    await page.keyboard.press('Escape');
    await page.locator('#browse-tabs [data-mode="artists"]').click({ button: 'right' });
    await page.getByRole('menuitem', { name: 'Move left' }).click();
    await expect(tabsSeen(page).first()).toHaveText('Artists');
    await expect(tagsSeen(page)).toHaveText([/rain/, /late night/, /sea/]);
    go();
    await expect(page.locator('.toast-text')).toHaveText('The order could not be saved');
    await expect(tabsSeen(page).first()).toHaveText('Genres');
    await expect(tagsSeen(page)).toHaveText([/sea/, /rain/, /late night/]);
    await expect(page.locator('.pop-menu')).toHaveCount(0);
    await expect(page.locator('#browse-tabs [data-mode="artists"]')).toBeFocused();

    // another person is chosen while a menu is open: what is moved then is nobody's
    const sent = [];
    page.on('request', r => { if (r.method() === 'POST' && r.url().endsWith('/api/order')) sent.push(r.url()); });
    await page.locator('#browse-tabs [data-mode="genres"]').click({ button: 'right' });
    reads = 'fail';
    await page.evaluate(() => Order.load());
    await right.click();
    await expect(tabsSeen(page).first()).toHaveText('Albums');
    expect(sent).toEqual([]);
  });

  test('the web app opens with the podcasts when they are the first tab, and there are any', async ({ page }) => {
    const order = () => ({ tabs: ['podcasts', 'genres', ...TABS.filter(t => !['podcasts', 'genres'].includes(t))], tags: [...TAGS], changed: ['tabs'], usual: { tabs: TABS, tags: TAGS } });
    await mockApi(page, withOrder({ order: order(), status: { podcasts: true } }));
    await page.goto('/');
    await expect(page.locator('#browse-tabs .active')).toHaveText('Podcasts');
    await page.goto('about:blank');
    await page.unrouteAll({ behavior: 'ignoreErrors' });
    await mockApi(page, withOrder({ order: order(), status: { podcasts: false } }));
    await page.goto('/');
    await expect(page.locator('#browse-tabs .active')).toHaveText('Genres');
  });

  test('a server without an order: a tab that is held stays, and a right click is the browser\'s', async ({ page }) => {
    await openLibrary(page);
    await page.mouse.move(...await middle(page.locator('#browse-tabs [data-mode="artists"]')));
    await page.mouse.down();
    await page.waitForTimeout(600);
    await expect(page.locator('.held')).toHaveCount(0);
    await page.mouse.up();
    await page.locator('#browse-tabs [data-mode="artists"]').click({ button: 'right' });
    await expect(page.locator('.pop-menu')).toHaveCount(0);
  });

  test('a label is hidden: it leaves the list, its albums stay, and it comes back by Undo or in Settings', async ({ page }) => {
    await openLibrary(page, { labels: true, can: ['hidden_labels'] });
    await page.locator('#browse-tabs [data-mode="labels"]').click();
    const body = page.locator('#browse-body'), names = body.locator('.browse-card h3'), rest = await body.locator('.label-rest').textContent();
    const more = name => body.getByRole('button', { name: `More about ${name}`, exact: true });
    await more('Lopsided Lantern').click();
    await expect(page).toHaveScreenshot('label-menu.png');
    await page.getByRole('menuitem', { name: 'Hide this label' }).press('Enter');
    await expect(names).toHaveText(['Kettledrum & Moth', 'Ninth Umbrella Records']);
    await expect(more('Ninth Umbrella Records')).toBeFocused();  // the next one
    await expect(body.locator('.label-rest')).toHaveText(rest);  // its albums are not "not known"
    await expect(page.locator('.toast-text')).toHaveText('Lopsided Lantern is hidden');
    await page.locator('.toast-do').press('Enter');
    await expect(names).toHaveCount(3);
    await expect(more('Lopsided Lantern')).toBeFocused();

    await body.locator('.browse-card', { hasText: 'Kettledrum' }).click();  // on its own page
    await more('Kettledrum & Moth').click();
    await page.getByRole('menuitem', { name: 'Hide this label' }).click();
    await expect(page).toHaveURL(/#library\/labels$/);
    await expect(page.locator('#browse-tabs .active')).toBeFocused();
    await expect(names).toHaveText(['Lopsided Lantern', 'Ninth Umbrella Records']);
    await body.locator('.label-line', { hasText: 'Ferrywhistle' }).locator('.label-more').click();  // one with a single album
    await page.getByRole('menuitem', { name: 'Hide this label' }).click();
    await expect(body.locator('.label-line')).toHaveCount(1);
    await expect(page).toHaveURL(/#library\/labels$/);

    await page.goto('/#album/8');
    await expect(page.locator('.album-chips [data-label]')).toHaveText('Ferrywhistle');
    await expect(page.locator('.album-chips').getByRole('link', { name: 'Ferrywhistle' })).toHaveCount(0);  // it leads nowhere

    await page.goto('/#settings/labels');
    const hidden = page.locator('#settings-hidden-labels');
    await expect(hidden.getByRole('button')).toHaveCount(2);
    await page.evaluate(() => Toasts.clear());
    await expect(page.locator('.toast-text')).toHaveCount(0);
    await expect(page).toHaveScreenshot('settings-hidden-labels.png');
    await hidden.getByRole('button', { name: 'Show again: Ferrywhistle' }).press('Enter');
    await expect(hidden.getByRole('button', { name: 'Show again: Kettledrum & Moth' })).toBeFocused();
    await page.keyboard.press('Enter');
    await expect(hidden).toHaveText('No label is hidden.');
    await page.goto('/#settings');
    await expect(page.locator('[data-settings-cat="labels"]')).toBeHidden();
  });

  test('Settings > Hidden labels follows what another browser does, and each button works after that', async ({ page }) => {
    const opts = { labels: true, can: ['hidden_labels'], hidden: { 'lopsided lantern': true, 'kettledrum & moth': true } };
    await mockApi(page, opts);
    await page.goto('/#settings/labels');  // the library stands on its albums
    const names = page.locator('#settings-hidden-labels [data-name]'), turn = n => page.evaluate(t => { playerState.labels_turn = t; Labels.seen({ running: true, done: t, total: 99 }); }, n);
    await expect(names).toHaveCount(2);
    await turn(1);
    await names.first().click();
    await expect(names).toHaveCount(1);
    await turn(2);
    await names.first().click();
    await expect(page.locator('#settings-hidden-labels')).toHaveText('No label is hidden.');
    opts.hidden.ferrywhistle = true;  // in another browser
    await turn(3);
    await expect(names).toHaveCount(1);
  });

  test('a server that cannot hide labels: no menu', async ({ page }) => {
    await openLibrary(page, { labels: true });
    await page.locator('#browse-tabs [data-mode="labels"]').click();
    await expect(page.locator('.browse-card')).toHaveCount(3);
    await expect(page.locator('.label-more')).toHaveCount(0);
  });

  test('a label opened by its address, with a name of any kind', async ({ page }) => {
    const name = 'The <b>Very</b> Long & Winding "Recording" Company of the Upper Lakes / Lower Hills';
    await mockApi(page, { labels: [{ id: 'long / "one"', name, count: 2, albums: [1, 2] }, { id: '$$ & $\' tapes', name: '$$ & $\' Tapes', count: 2, albums: [3, 4] }, { id: 'gone', name: 'Gone', count: 1, albums: [999] }] });
    await page.goto(`/#library/labels/${encodeURIComponent('long / "one"')}`);
    await expect(page.locator('#browse-body h2')).toHaveText(name);
    await expect(page.locator('#library-grid > *')).toHaveCount(2);
    expect(await page.locator('#browse-body h2').evaluate(e => [e.children.length, e.scrollWidth <= e.clientWidth, document.documentElement.scrollWidth <= innerWidth])).toEqual([0, true, true]);
    await page.evaluate(() => goBrowse('labels'));
    await expect(page.locator('.browse-card')).toHaveCount(2);
    await expect(page.locator('.label-line')).toHaveCount(0);  // its album is not in the library
    await page.locator('.browse-card', { hasText: 'Winding' }).click();
    await expect(page.locator('#browse-body h2')).toHaveText(name);
    // signs that mean something to String.replace are plain letters of a name
    await page.evaluate(() => goBrowse('labels'));
    await page.locator('.browse-card', { hasText: 'Tapes' }).click();
    await expect(page.locator('#browse-body h2')).toHaveText("$$ & $' Tapes");
    await expect(page.locator('#library-grid > *')).toHaveCount(2);
  });

  test('labels are looked for: one line says how far it is, and it goes when all is done', async ({ page }) => {
    let labels = [], sought = { running: true, done: 0, total: 14 };
    await mockApi(page);
    await page.route('**/api/labels', route => route.fulfill({ json: labels }));
    await page.route('**/api/status', route => route.fulfill({ json: { albums: 14, tracks: 90, version: '1.2.3', theme: 'black-hifi', scan: { running: false }, profiles: [], profile: 'main', labels: sought } }));
    await page.goto('/#library/labels');
    const body = page.locator('#browse-body');
    await expect(page.locator('#labels-sought')).toHaveText('Looking for labels: 0 of 14 albums');
    await expect(body).not.toContainText('Label not known');
    await expect(body).not.toContainText('No label');
    labels = [{ id: 'x', name: 'Ferrywhistle', count: 1, albums: [8] }];
    sought = { running: true, done: 7, total: 14 };
    await page.evaluate(() => pollStatus());
    await expect(page.locator('#labels-sought')).toHaveText('Looking for labels: 7 of 14 albums');
    await expect(body.locator('.label-line')).toContainText('Ferrywhistle');
    // an answer that is on its way while more is found: another one follows it, and what has the focus keeps it
    const line = body.locator('[data-act="row"]', { hasText: 'Ferrywhistle' });
    await line.focus();
    let go;
    const held = new Promise(r => { go = r; });
    await page.route('**/api/labels', async route => { const was = labels; await held; await route.fulfill({ json: was }); });
    sought = { running: true, done: 8, total: 14 };
    await page.evaluate(() => pollStatus());
    labels = [...labels, { id: 'y', name: 'Tin Weathercock', count: 2, albums: [2, 3] }];
    sought = { running: false, done: 14, total: 14 };
    await page.evaluate(() => pollStatus());
    go();
    await expect(body.locator('.browse-card')).toContainText('Tin Weathercock');
    await expect(line).toBeFocused();
    await expect(page.locator('#labels-sought')).toBeHidden();
  });

  test('the labels did not come: a button asks again', async ({ page }) => {
    await mockApi(page, { labels: true });
    let fails = true;
    await page.route('**/api/labels', route => (fails ? route.abort() : route.fallback()));
    await page.goto('/#library/labels');
    const again = page.locator('#browse-body button');
    await expect(again).toBeVisible();
    fails = false;
    await again.click();
    await expect(page.locator('#browse-body .browse-card')).toHaveCount(3);
  });

  test('tags', async ({ page }) => {
    await openLibrary(page);
    await page.goto('/#library/tags');
    await expect(page.locator('#browse-body .browse-card')).toHaveCount(2);
    await page.locator('#browse-body .browse-card', { hasText: 'late night' }).click();
    await expect(page.locator('#library-grid > *')).toHaveCount(2);
  });

  test('folders', async ({ page }) => {
    await openLibrary(page);
    await page.goto('/#library/folders');
    await expect(page.locator('#browse-body .browse-card')).toHaveCount(2);  // Fake Music, Vinyl Rips
    await page.locator('#browse-body .browse-card', { hasText: 'Fake Music' }).click();
    await expect(page.locator('#browse-body .browse-card')).toHaveCount(1);  // Club
    await expect(page.locator('#library-grid > *')).toHaveCount(9);
    await expect(page).toHaveScreenshot('browse-folders.png');
    await page.locator('#browse-body .browse-card', { hasText: 'Club' }).click();
    await expect(page.locator('#library-grid > *')).toHaveCount(2);
    await page.locator('#browse-body a.album-back', { hasText: 'Fake Music' }).click();
    await expect(page.locator('#library-grid > *')).toHaveCount(9);
  });

  test('folders: the word that found a folder still finds the folders in it', async ({ page }) => {
    const albums = FAKE.ALBUMS.slice(0, 3).map((a, i) => ({ ...a, artist: 'Neon Harbor', folder: ['Neon Harbor Live/LP1/First', 'Neon Harbor Live/LP2/Second', 'Else/Other'][i] }));
    await mockApi(page, { albums });
    await page.goto('/#library/folders');
    await page.locator('#filter-input').fill('neon');
    await page.locator('#browse-body .browse-card', { hasText: 'Neon Harbor Live' }).click();
    await expect(page.locator('#browse-body .browse-card')).toHaveText([/LP1/, /LP2/]);
    await expect(page.locator('#browse-body')).toContainText('2 albums');
    await expect(page.locator('#library-grid')).not.toContainText('No album matches');
    await page.locator('#filter-input').fill('nowhere');
    await expect(page.locator('#browse-body .browse-card')).toHaveCount(0);
    await expect(page.locator('#library-grid')).toContainText('No album matches');
  });

  test('folders: one that is found has no "No album matches" under it', async ({ page }) => {
    const albums = FAKE.ALBUMS.slice(0, 3).map((a, i) => ({ ...a, artist: i < 2 ? 'Neon Harbor' : 'Somebody', folder: ['Box/LP1/First', 'Box/LP2/Second', 'Loose'][i] }));
    await mockApi(page, { albums });
    await page.goto('/#library/folders');
    await expect(page.locator('#library-grid > *')).toHaveCount(1);
    await page.locator('#filter-input').fill('neon');
    await expect(page.locator('#browse-body .browse-card')).toHaveText([/Box/]);
    await expect(page.locator('#library-grid')).toHaveText('');
    await page.locator('#filter-input').fill('somebody');
    await expect(page.locator('#browse-body .browse-card')).toHaveCount(0);
    await expect(page.locator('#library-grid > [data-album-id]')).toHaveCount(1);
  });

  test('an album whose tracks write its artist in capitals does not repeat the name', async ({ page }) => {
    const album = { ...FAKE.albumDetail(1), artist: 'Neon Harbor' };
    album.tracks = album.tracks.map(t => ({ ...t, artist: 'NEON HARBOR' }));
    await mockApi(page);
    await page.route('**/api/albums/1', r => r.fulfill({ json: album }));
    await page.goto('/#album/1');
    await expect(page.locator('.track-row').first()).toBeVisible();
    await expect(page.locator('.track-row', { hasText: 'NEON HARBOR' })).toHaveCount(0);
  });

  test('track list, sorted by length', async ({ page }) => {
    await openLibrary(page);
    await page.goto('/#library/tracks');
    await expect(page.locator('.tl-track')).toHaveCount(72);
    await expect(page.locator('#browse-body')).toContainText('72 tracks');
    await page.locator('#sort-select').selectOption('duration');  // longest first
    await expect(page.locator('.tl-track').first()).toContainText('6:25');
    await expect(page).toHaveScreenshot('browse-tracks.png');
    await page.locator('#sort-dir').click();
    await expect(page.locator('.tl-track').first()).toContainText('3:00');
  });
});

test.describe('Album', () => {
  test('album page', async ({ page }) => {
    await openAlbum(page, 1);
    await expect(page.locator('#detail-body')).toContainText('Play next');
    await expect(page).toHaveScreenshot('album.png');
  });

  test('cover picker', async ({ page }) => {
    await openAlbum(page, 1);
    await page.locator('.cover-edit-btn').click();
    await expect(page.locator('#cover-modal.active')).toBeVisible();
    await expect(page.locator('#cover-src-musicbrainz .cover-choice')).toHaveCount(3);
    await expect(page.locator('#cover-src-apple .cover-choice')).toHaveCount(2);
    await expect(page.locator('#cover-src-deezer')).toContainText('Nothing found');
    await expect(page.locator('#cover-src-discogs .cover-choice')).toHaveCount(4);
    await expect(page.locator('#cover-src-files .cover-choice.current')).toHaveCount(1);  // the cover in use
    await page.waitForLoadState('networkidle');
    await expect(page).toHaveScreenshot('cover-picker.png');
    await page.locator('#cover-src-musicbrainz .cover-choice').first().click();
    await expect(page.locator('#cover-modal.active')).toBeHidden();
    await expect(page.locator('#detail-body img').first()).toHaveAttribute('src', /fake000000000011/);
  });

  test('a cover on its way for one album leaves the picker open for another', async ({ page }) => {
    await openAlbum(page, 1);
    let go;
    await page.route('**/api/albums/1/cover', async r => { await new Promise(f => { go = f; }); return r.fallback(); });
    await page.locator('.cover-edit-btn').click();
    await page.locator('#cover-src-musicbrainz .cover-choice').first().click();
    await expect.poll(() => !!go).toBe(true);
    await page.keyboard.press('Escape');
    await page.evaluate(() => { location.hash = '#album/3'; });
    await expect.poll(() => page.evaluate(() => _currentAlbum?.id)).toBe(3);
    await page.evaluate(() => { openCoverPicker(); });
    go();
    await expect(page.locator('#toast-container')).toContainText('Cover updated');
    await expect(page.locator('#cover-modal.active')).toBeVisible();
  });

  test('the same message twice: its Undo is about what was done last', async ({ page }) => {
    await openAlbum(page, 1);
    await page.evaluate(() => {
      window.undone = [];
      for (const what of ['first', 'second']) actionToast({ label: 'Not a set', text: 'It is not suggested again', key: 'same', action: ['Undo', () => { window.undone.push(what); }] });
    });
    await expect(page.locator('.app-toast')).toHaveCount(1);
    await page.locator('.app-toast .toast-do').click();
    expect(await page.evaluate(() => window.undone)).toEqual(['second']);
  });

  test('Discogs: a chip to the album there, its covers last in the picker, its message when it refuses', async ({ page }) => {
    await openAlbum(page, 2);  // MusicBrainz does not know this one
    const chip = page.locator('#detail-body .discogs-chip');
    await expect(chip).toHaveAttribute('href', 'https://www.discogs.com/master/2');
    await expect(chip).toHaveAttribute('rel', 'noopener');
    await page.locator('.cover-edit-btn').click();
    const discogs = page.locator('#cover-results section').last();
    await expect(discogs.locator('.cover-choice')).toHaveCount(4);
    await discogs.scrollIntoViewIfNeeded();
    await page.waitForLoadState('networkidle');
    await page.mouse.move(0, 0);  // no hover
    await expect(page.locator('#cover-modal .app-modal-content')).toHaveScreenshot('cover-picker-discogs.png');
    await page.route('**/api/albums/2/covers?source=discogs*', r => r.fulfill({ json: { candidates: [], error: 'Discogs asks to slow down: try again in a minute' } }));
    await page.locator('#cover-query').fill('Other words');
    await page.locator('#cover-query').press('Enter');
    await expect(page.locator('#cover-src-discogs')).toContainText('slow down');
    await page.goto('/#album/5');  // not on Discogs either
    await expect(page.locator('#detail-body')).toContainText('Play next');
    await expect(page.locator('#detail-body .discogs-chip')).toHaveCount(0);
  });

  test('Discogs is named beside a cover from there, and nowhere else', async ({ page }) => {
    await openAlbum(page, 1);
    await expect(page.locator('#detail-body .discogs-credit')).toHaveCount(0);
    await page.route('**/api/albums/1', r => r.fulfill({ json: { ...FAKE.albumDetail(1), cover_source: 'discogs', cover_page: 'https://www.discogs.com/release/12' } }));
    await page.reload();
    const credit = page.locator('#detail-body .discogs-credit');
    await expect(credit).toHaveText('Data provided by Discogs.');
    await expect(credit.locator('a')).toHaveAttribute('href', 'https://www.discogs.com/release/12');
    await expect(credit.locator('a')).toHaveAttribute('rel', 'noopener');
    await page.waitForLoadState('networkidle');
    await expect(page.locator('.album-top')).toHaveScreenshot('discogs-credit.png');
  });

  test('Discogs: without a token the picker does not mention it', async ({ page }) => {
    await mockApi(page);
    await page.route('**/api/albums/1', r => r.fulfill({ json: { ...FAKE.albumDetail(1), discogs_covers: false } }));
    await page.goto('/#album/1');
    await page.locator('.cover-edit-btn').click();
    await expect(page.locator('#cover-src-deezer')).toBeVisible();
    await expect(page.locator('#cover-src-discogs')).toHaveCount(0);
  });

  for (const theme of ['wax', 'black-hifi', 'silver-hifi', 'graphite', 'pixel', 'blue-glow']) {
    test(`the playing track has a bold title and a speaker, and no ground: ${theme}`, async ({ page }) => {
      await openLibrary(page, { status: { theme } });
      await page.goto('/#album/1');
      const now = page.locator('#detail-body .track-current');
      await expect(now).toHaveCount(1);
      await expect(now.locator('[data-act="row"]')).toHaveAttribute('aria-current', 'true');
      await expect(now.getByRole('img', { name: 'Playing' })).toBeVisible();
      await expect(now.locator('.track-no')).toBeHidden();
      await expect(page.locator('#detail-body .track-now:visible')).toHaveCount(1);
      await page.evaluate(() => document.fonts.ready);
      const list = page.locator('#detail-body .tracklist');
      await list.scrollIntoViewIfNeeded();
      await page.addStyleTag({ content: '#now-playing, #bottom-nav { display: none !important; }' });
      await page.mouse.move(0, 0);
      const looks = await now.evaluate(row => {
        const [its, other] = [row, row.previousElementSibling].map(e => getComputedStyle(e));
        return { ground: its.backgroundColor, lines: [its.borderBottomWidth, other.borderBottomWidth], weight: getComputedStyle(row.querySelector('.track-name')).fontWeight };
      });
      expect(looks).toEqual({ ground: 'rgba(0, 0, 0, 0)', lines: ['0px', '0px'], weight: '600' });
      await expect(list).toHaveScreenshot(`album-playing-${theme}.png`);
      if (isDesktop(page)) {  // under the mouse: play again from here
        await now.hover();
        await expect(now.locator('.track-now')).toBeHidden();
        await expect(now.locator('.track-play')).toBeVisible();
      }
    });
  }

  test('the track one taps to play shows the speaker, though the finger was there last', async ({ page }) => {
    test.skip(isDesktop(page));
    await openAlbum(page);
    const row = page.locator('#detail-body .track-row').nth(3);
    await row.locator('.track-name').tap();
    await page.evaluate(id => { playerState.track.id = id; _markCurrentTrack(); }, Number(await row.getAttribute('data-track-id')));
    expect(await row.evaluate(r => r.matches(':hover')), 'the hover stays').toBe(true);
    await expect(row.locator('.track-now')).toBeVisible();
    await expect(row.locator('.track-play')).toBeHidden();
  });

  test('box set: discs keep their own titles', async ({ page }) => {
    await openAlbum(page, 10);
    await expect(page.locator('#detail-body')).toContainText('3 discs');
    await expect(page.locator('#detail-body')).toContainText('Paper Moons');
    const list = page.locator('#detail-body .track-row').first().locator('..');
    await list.scrollIntoViewIfNeeded();
    await page.addStyleTag({ content: '#now-playing, #bottom-nav { display: none !important; }' });
    await expect(list).toHaveScreenshot('album-box-set.png');
  });

  test('an album\'s lines: all of one height, two lines of title at most, the whole one in the menu', async ({ page }) => {
    await openLongTitles(page);
    const list = page.locator('#detail-body .tracklist');
    const row = n => list.locator('.track-row').nth(n);
    await list.scrollIntoViewIfNeeded();
    await page.addStyleTag({ content: '#now-playing, #bottom-nav { display: none !important; }' });
    const lines = n => row(n).locator('.track-name').evaluate(p => Math.round(p.clientHeight / parseFloat(getComputedStyle(p).lineHeight)));
    expect([await lines(0), await lines(5)]).toEqual([2, 1]);
    expect(await list.locator('.track-row').evaluateAll(rows => [...new Set(rows.map(r => r.offsetHeight))])).toEqual([56]);
    await expect(list).toHaveScreenshot('album-long-titles.png');

    // between what is seen: time, 16, heart, 16, dots, 20 to the edge, or with a mouse the three buttons; what can be tapped is as high as the line
    const mouse = isDesktop(page);
    await row(0).hover();
    await expect(row(0).locator('.track-dots')).toBeVisible({ visible: !mouse });
    await expect(row(0).locator('.track-wide:visible')).toHaveCount(mouse ? 3 : 0);
    const gaps = await row(0).evaluate(r => {
      const text = document.createRange();
      text.selectNodeContents(r.querySelector('.track-length'));
      const seen = [text, ...r.querySelectorAll('.track-buttons i')].map(e => e.getBoundingClientRect()).filter(b => b.width).map(b => [b.left, b.right]);
      if (r.querySelector('.track-dots').offsetWidth) seen[seen.length - 1] = [seen.at(-1)[0] + 6.5, seen.at(-1)[1] - 6.5];  // the dots, in the middle of their 16
      return [...seen.slice(1).map((b, n) => b[0] - seen[n][1]), r.getBoundingClientRect().right - seen.at(-1)[1]];
    });
    gaps.forEach((gap, n) => expect(Math.abs(gap - (n === gaps.length - 1 ? 20 : 16)), `gap ${n}: ${gap}`).toBeLessThan(1.3));  // a letter's own room
    for (const [width, height] of await row(0).locator('.track-buttons button:visible').evaluateAll(all => all.map(e => [e.offsetWidth, e.offsetHeight]))) {
      expect(width).toBeGreaterThanOrEqual(mouse ? 32 : 40);
      expect(height).toBeGreaterThan(53);
    }
    await expect(row(0).locator('.track-name'), 'the whole title is the mouse\'s hint').toHaveAttribute('title', LONG_TITLES[0]);
    if (mouse) return void await expect(list).toHaveScreenshot('album-line-buttons.png');

    const plays = [];
    page.on('request', r => { if (r.method() === 'POST') plays.push(r.url()); });
    await row(0).locator('.track-dots').click();
    const menu = page.locator('.pop-menu');
    await expect(menu.locator('.pop-head-name')).toHaveText(LONG_TITLES[0].split(' / ').join(' '));
    await expect(menu.getByRole('menuitem').first()).toBeFocused();
    await expect(page).toHaveScreenshot('album-track-menu.png');
    await expect(menu).toHaveAccessibleName(new RegExp(`^${LONG_TITLES[0].slice(0, 12).replace(/[^\w ]/g, '.')}`));
    await page.keyboard.press('Escape');
    // a title as long as a whole list of songs, in a low window: all the choices are there
    await page.setViewportSize({ width: 390, height: 420 });
    await row(0).locator('.track-name').evaluate(p => { p.textContent = 'Every song of the evening / One after the other / '.repeat(30); });
    await row(0).locator('.track-dots').click();
    const head = await menu.locator('.pop-head-name').evaluate(p => [p.clientHeight / parseFloat(getComputedStyle(p).lineHeight), p.scrollHeight > p.clientHeight * 5]);
    expect(head[0]).toBeLessThanOrEqual(5.6);
    expect(head[1], 'a line for each piece').toBe(true);
    const last = await menu.getByRole('menuitem').last().boundingBox();
    expect(last.y + last.height).toBeLessThanOrEqual(420);
    await page.keyboard.press('Escape');
    await expect(menu).toHaveCount(0);
    expect(plays, 'the menu plays nothing').toEqual([]);
  });

  const waves = page => page.locator('#detail-body .track-current .playing-icon .wave').evaluateAll(all => all.map(w => w.style.opacity).join(' '));

  test('the playing line: its waves follow the music, and one answer is asked for a track', async ({ page }) => {
    let asked = 0;
    await openLongTitles(page);
    await page.route('**/api/tracks/*/meters', r => { asked += 1; return r.fallback(); });
    const now = page.locator('#detail-body .track-current');
    await expect(now.locator('.playing-icon')).toHaveCount(1);
    expect(await now.evaluate(e => getComputedStyle(e).backgroundColor), 'no ground').toBe('rgba(0, 0, 0, 0)');
    await now.scrollIntoViewIfNeeded();
    expect([asked, await waves(page)], 'not at once: who goes through an album asks for none').toEqual([0, '  ']);
    await expect.poll(() => waves(page), { timeout: 8000 }).not.toBe('  ');
    const one = await waves(page);
    let ms = FAKE.NOW * 1000;
    await expect.poll(async () => { await page.clock.setFixedTime(new Date(ms += 400)); return waves(page); }).not.toBe(one);  // the tests' clock stands still by itself
    expect(asked).toBe(1);
  });

  for (const [why, before] of [
    ['less movement is asked for', page => page.emulateMedia({ reducedMotion: 'reduce' })],
    ['the music is paused', page => page.evaluate(() => { playerState.playing = false; const f = _applyState; window._applyState = (s, z) => f({ ...s, playing: false }, z); PlayingIcon.look(); })],
    ['the line is not on the screen', page => page.evaluate(() => { document.querySelector('#detail-body .tracklist').style.marginTop = '4000px'; })],
    ['the page is not looked at', page => page.evaluate(() => { Object.defineProperty(document, 'hidden', { get: () => true }); })],
    ['something lies over it: Now Playing, a window, a phone\'s drawer', page => page.evaluate(() => { document.body.insertAdjacentHTML('beforeend', '<div style="position:fixed;inset:0;z-index:9999"></div>'); })],
  ]) {
    test(`the playing line stays still, and asks for no levels: ${why}`, async ({ page }) => {
      let asked = 0;
      await openLongTitles(page);
      await before(page);
      await page.route('**/api/tracks/*/meters', r => { asked += 1; return r.fallback(); });
      await page.waitForTimeout(5500);
      expect([asked, await waves(page)]).toEqual([0, '  ']);
    });
  }

  test('a cut title slides under the mouse, one at a time; the polls do not stop it', async ({ page }) => {
    test.skip(!isDesktop(page));
    await openLongTitles(page);
    const bar = page.locator('#np-title');
    const moving = () => page.evaluate(() => [...document.querySelectorAll('.sliding')].map(e => e.id || e.className.split(' ')[0]));
    await expect(bar).toHaveText(LONG_TITLES[0]);
    await page.waitForTimeout(1800);
    expect(await moving(), 'nothing by itself where there is a mouse').toEqual([]);
    await page.evaluate(() => toggleQueue());
    const rows = page.locator('#queue-list .queue-row');
    await expect(rows.first()).toBeVisible();
    await bar.hover();
    await expect.poll(moving).toEqual(['np-title']);
    await page.waitForTimeout(1500);  // a poll has drawn the bar again
    const at = () => page.locator('.slide-line').evaluate(e => new DOMMatrix(getComputedStyle(e).transform).e);
    expect(await at()).toBeLessThan(-40);
    await rows.nth(0).hover();
    await expect.poll(moving).toEqual(['queue-title']);
    await rows.nth(2).hover();
    await expect.poll(moving).toEqual(['queue-title']);
    await expect(rows.nth(2).locator('.sliding')).toHaveCount(1);
    await page.locator('#nav-badge').hover();
    await expect.poll(moving).toEqual([]);
    await expect(page.locator('.slide-line')).toHaveCount(0);

    await page.emulateMedia({ reducedMotion: 'reduce' });
    await bar.hover();
    await expect(bar).toHaveAttribute('title', LONG_TITLES[0]);
    await page.waitForTimeout(800);
    expect(await moving()).toEqual([]);
  });

  test('on a touch screen the title that plays slides once for each track, no other', async ({ page }) => {
    test.skip(isDesktop(page));
    await page.addInitScript(() => {  // a phone has no mouse to hover with: this browser says it has
      const real = window.matchMedia.bind(window);
      window.matchMedia = q => (q === '(hover: none)' ? { matches: true } : real(q));
      window.__slides = [];
      const animate = Element.prototype.animate;
      Element.prototype.animate = function (...a) {
        if (this.className !== 'slide-line') return animate.apply(this, a);
        window.__slides.push(this.parentElement.id);
        return animate.call(this, a[0], { ...a[1], duration: 300 });
      };
    });
    await openLongTitles(page);
    const slides = () => page.evaluate(() => window.__slides);
    await expect.poll(slides).toEqual(['np-title']);
    await expect(page.locator('.sliding')).toHaveCount(0);  // back to its start
    await page.waitForTimeout(2500);  // more polls
    expect(await slides()).toEqual(['np-title']);
    await page.evaluate(() => openNowPlaying());
    await landed(page);
    await expect.poll(slides).toEqual(['np-title', 'npf-title']);
    await expect(page.locator('.sliding')).toHaveCount(0);
    await page.waitForTimeout(2000);
    expect(await slides()).toHaveLength(2);
  });

  test('album page opens from the library, Back returns to it', async ({ page }) => {
    await openLibrary(page);
    await page.locator('#library-grid > *').nth(2).click();
    await expect(page).toHaveURL(/#album\/\d+$/);
    await expect(page.locator('#view-album')).toBeVisible();
    await expect(page.locator('#view-library')).toBeHidden();
    await page.locator('.album-back').click();
    await expect(page).toHaveURL(/#library$/);
    await expect(page.locator('#library-grid > *').first()).toBeVisible();
  });

  test('about this album', async ({ page }) => {
    await openAlbum(page, 1);
    await page.locator('#album-info').scrollIntoViewIfNeeded();
    await page.locator('.about-section summary').first().click();
    await expect(page.locator('#album-info')).toContainText('Text from Wikipedia');
    await expect(page).toHaveScreenshot('album-about.png');
  });

  test('every tag and genre leads to its albums: album page, Album tab, Now Playing, statistics', async ({ page }) => {
    await openAlbum(page, 1);
    const body = page.locator('#detail-body');
    await body.locator('.tag-chip a', { hasText: 'late night' }).click();
    await expect(page).toHaveURL(/#library\/tags\/late%20night$/);
    await expect(page.locator('#browse-body h2')).toHaveText('late night');
    await expect(page.locator('#library-grid > *').first()).toBeVisible();
    await page.goBack();
    await body.locator('a.wx-link', { hasText: /^Ambient$/ }).first().click();
    await expect(page).toHaveURL(/#library\/genres\/ambient$/);
    await expect(page.locator('#browse-body h2')).toHaveText('Ambient');
    await page.goBack();
    // genres found online: a link when the library has albums under that name, else plain text
    await expect(body.locator('section a.wx-link', { hasText: /^ambient$/ })).toBeVisible();
    await expect(body.locator('section', { hasText: 'About this album' }).getByText('chamber pop')).toBeVisible();
    await expect(body.locator('a', { hasText: 'chamber pop' })).toHaveCount(0);
    await page.evaluate(() => { setDrawerTab('album'); openQueue(); });
    await page.locator('#queue-drawer a.wx-link', { hasText: /^Ambient$/ }).first().click();
    await expect(page).toHaveURL(/#library\/genres\/ambient$/);
    await page.evaluate(() => { closeQueue(); openNowPlaying(); NowPlaying.toggleDetails(); });
    await page.locator('#npf-facts a', { hasText: 'Ambient' }).click();
    await expect(page.locator('#np-full')).toBeHidden();
    await expect(page).toHaveURL(/#library\/genres\/ambient$/);
    await page.goto('/#stats');
    await page.evaluate(() => setStatsTab('library'));
    await page.locator('#stats-body a.wx-link', { hasText: /^Electronic$/ }).click();
    await expect(page.locator('#browse-body h2')).toHaveText('Electronic');
  });

  test('an album of two genres has a link for each', async ({ page }) => {
    await openLibrary(page);
    const html = await page.evaluate(() => genreChips('Techno, Electronic; <b>Odd'));
    expect(html.match(/<a /g).length).toBe(2);
    expect(html).toContain('&lt;b&gt;Odd');
  });

  test('a tag chosen from the suggestions is added at once, one typed waits for Enter', async ({ page }) => {
    const sent = [];
    await mockApi(page);
    await page.route('**/api/albums/1/tags', route => {
      sent.push(route.request().postDataJSON().tags);
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ ...FAKE.albumDetail(1), tags: sent.at(-1) }) });
    });
    await page.goto('/#album/1');
    const field = page.locator('#album-tags .tag-input');
    await expect(page.locator('#tag-suggestions option')).toHaveCount(2);
    await field.pressSequentially('own on vinyl');  // all of a known tag, typed: it could go on
    await page.waitForTimeout(200);
    expect(sent).toEqual([]);
    await field.press('Enter');
    await expect(field).toHaveValue('');
    expect(sent.map(t => t.at(-1))).toEqual(['own on vinyl']);
    // chosen: this browser without a window has no list to open, so what browsers send then (an unmarked event, or a marked one)
    const choose = (value, type) => field.evaluate((el, [v, t]) => {
      el.value = v;
      el.dispatchEvent(t ? new InputEvent('input', { inputType: t, bubbles: true }) : new Event('input', { bubbles: true }));
    }, [value, type]);
    for (const [i, type] of ['', 'insertReplacementText'].entries()) {
      await choose('own on vinyl', type);
      await expect.poll(() => sent.length).toBe(2 + i);
      expect(sent.at(-1).at(-1)).toBe('own on vinyl');
      await expect(field).toHaveValue('');
      await expect(field).toBeFocused();  // ready for another one
    }
    await choose('own', 'insertReplacementText');  // a word the keyboard corrected: no tag of that name
    await page.waitForTimeout(200);
    expect(sent.length, 'each once').toBe(3);
  });

  test('opened for the first time a browser is on itself, and where it was used before it stays', async ({ page }) => {
    const asked = [];
    let met = 0;
    page.on('request', r => {
      const p = new URL(r.url()).pathname;
      if (p === '/api/player') asked.push(r.headers()['x-wax-zone'] || '');
      if (p === '/api/browser/sync' && !asked.length) met += 1;
    });
    await openLibrary(page);
    const id = await page.evaluate(() => localStorage.getItem('wp.browserId'));
    expect(asked[0]).toBe(`browser:${id}`);
    expect(met, 'the server meets it first').toBe(1);
    await page.evaluate(() => { localStorage.removeItem('wp.zone'); localStorage.removeItem('wp.zoneBegan'); });  // as one was before that never chose
    asked.length = 0;
    await page.reload();
    await expect.poll(() => asked.length).toBeGreaterThan(0);
    expect(asked[0]).toBe('');
  });

  test('compilation shows track artists', async ({ page }) => {
    await openAlbum(page, 8);
    await expect(page.locator('#detail-body')).toContainText('Nell Arbor');
  });
});

test.describe('Player', () => {
  /** This browser is the device, but another tab of it is the one that plays: what is asked of the server, one after the other. */
  const otherTab = async (page, playing) => {
    const asked = [];
    await mockApi(page, { playing: { devices: [] } });
    await page.addInitScript(() => {
      localStorage.setItem('wp.browserId', 'client-0123456789');
      localStorage.setItem('wp.zone', 'browser:client-0123456789');
    });
    const state = { ...FAKE.player(), zone: 'browser:client-0123456789', playing, transport: playing ? 'PLAYING' : 'PAUSED_PLAYBACK',
      renderer: { ...FAKE.player().renderer, udn: 'browser:client-0123456789', name: 'This browser' } };
    await page.route('**/api/player', r => r.fulfill({ json: state }));
    await page.route('**/api/browser/sync', r => r.fulfill({ json: { active: false } }));
    await page.route(/\/api\/(browser\/select|player\/(resume|next|play|queue\/jump)|history\/\d+\/play)$/, r => {
      asked.push(new URL(r.request().url()).pathname.replace(/^\/api\/|\d+\//g, ''));
      return r.fulfill({ json: state });
    });
    await page.goto('/#library');
    await expect(page.locator('#np-play')).toBeVisible();
    await page.waitForLoadState('networkidle');
    return asked;
  };

  test('another tab of this browser is the player: what starts music here makes this page the player first', async ({ page }) => {
    const asked = await otherTab(page, false);
    const starts = async (what, then) => {
      asked.length = 0;
      await what();
      await expect.poll(() => asked.join(' ')).toBe(`browser/select ${then}`);
      await Promise.all([page.waitForResponse('**/api/browser/sync'), page.evaluate(() => BrowserPlayer.syncSoon(0))]);
      await page.waitForTimeout(400);  // it has heard that it is not the player, as before
    };
    await starts(() => page.locator('#np-play').click(), 'player/resume');
    await starts(() => page.locator('#np-next').click(), 'player/next');
    await starts(() => page.evaluate(() => playerCommand('play', { album_id: 1 })), 'player/play');
    await starts(() => page.evaluate(() => _queueCommand('jump', { entry: 1 })), 'player/queue/jump');
    await starts(() => page.evaluate(() => playFromHistory(1, true)), 'history/play');
  });

  test('another tab of this browser is the player: another device chosen there meanwhile is not given up', async ({ page }) => {
    const asked = await otherTab(page, false);
    await page.evaluate(() => localStorage.setItem('wp.zone', 'uuid:kitchen'));  // the other tab, a moment ago
    await page.locator('#np-play').click();
    await expect.poll(() => asked.join(' ')).toBe('player/resume');
  });

  test('another device is chosen before the server has answered: the music does not start', async ({ page }) => {
    const asked = await otherTab(page, false);
    let answer;
    await page.route('**/api/browser/select', async r => { await new Promise(done => { answer = done; }); await r.fulfill({ json: await page.evaluate(() => playerState) }); });
    await page.locator('#np-play').click();
    await expect.poll(() => !!answer).toBe(true);
    await page.evaluate(() => _zoneChanged('uuid:kitchen'));
    answer();
    await page.waitForTimeout(300);
    expect(asked).toEqual([]);
    expect(await page.evaluate(() => WaxZone.get())).toBe('uuid:kitchen');
  });

  test('music that plays in another tab stays there', async ({ page }) => {
    const asked = await otherTab(page, true);
    await page.locator('#np-next').click();
    await expect.poll(() => asked.join(' ')).toBe('player/next');
  });

  test('a track the device could not play is said once, a device that does not answer is not', async ({ page }) => {
    await openLibrary(page);
    await expect(page.locator('#now-playing')).toBeVisible();
    const toasts = page.locator('.app-toast.error');
    const state = extra => page.evaluate(e => _applyState({ ...playerState, connected: true, error: '', ...e }), extra);
    const said = { error: 'Living Room could not play Song 1: on to the next track' };
    await state({});
    await state(said);
    await state(said);
    await expect(toasts).toHaveCount(1);
    await expect(toasts).toContainText('could not play Song 1');
    await state({ connected: false, error: 'no answer from the device' });
    await expect(toasts).toHaveCount(1);
  });

  test('device picker', async ({ page }) => {
    await openLibrary(page);
    await page.locator('#renderer-btn').click();
    const chosen = page.locator('#renderer-list [aria-current="true"]');
    await expect(chosen).toHaveCount(1);
    await expect(chosen).toContainText('Living Room');
    await expect(chosen.getByText('Living Room')).toHaveCSS('font-weight', '700');
    await expect(page.locator('#renderer-list').getByText('Studio')).toHaveCSS('font-weight', '400');
    await expect(page).toHaveScreenshot('device-picker.png');
  });

  test('a Sonos group is one line, with its rooms', async ({ page }) => {
    const list = JSON.parse(JSON.stringify(FAKE.RENDERERS));
    const sonos = { manufacturer: 'Sonos, Inc.', model: 'Sonos One', selected: false, max_volume: 100, power: '', playing: false };
    list.renderers.push(
      { ...list.renderers[1], ...sonos, udn: 'uuid:fake-3', name: 'Kitchen + 2', host: '10.0.0.31', rooms: ['Kitchen', 'Hall', 'Office'] },
      { ...list.renderers[1], ...sonos, udn: 'uuid:fake-4', name: 'Patio', host: '10.0.0.34', rooms: [] });
    await openLibrary(page);
    await page.route('**/api/renderers', r => r.fulfill({ json: list }));
    await page.locator('#renderer-btn').click();
    await expect(page.locator('[data-udn="uuid:fake-3"]').first()).toContainText('Kitchen, Hall, Office');
    await expect(page.locator('[data-udn="uuid:fake-4"]').first()).toHaveText(/Patio\s+Sonos, Inc\. Sonos One\s*$/);  // no address
    await expect(page.locator('#renderer-modal .app-modal-content')).toHaveScreenshot('device-picker-group.png');
  });

  test('a phone and a tablet have an icon of their own, and one that is gone says so', async ({ page }) => {
    const list = JSON.parse(JSON.stringify(FAKE.RENDERERS));
    const device = (model, name) => ({ udn: 'browser:another-screen', name, manufacturer: model, model, host: '', browser: true, rooms: [], selected: true });
    const player = { connected: true };
    const plays = (model, name) => {
      player.renderer = device(model, name);
      list.renderers = [...FAKE.RENDERERS.renderers.map(r => ({ ...r, selected: false })), player.renderer];
      list.selected = player.renderer.udn;
    };
    plays('Phone', 'Kitchen phone');
    await openLibrary(page, { player });
    await page.route('**/api/renderers', r => r.fulfill({ json: list }));
    const top = page.locator('#renderer-btn i').first(), row = page.locator('#renderer-list [data-udn="browser:another-screen"]');
    await expect(top).toHaveClass(/bi-phone/);
    await page.locator('#renderer-btn').click();
    await expect(row.locator('i').first()).toHaveClass(/bi-phone-fill text-primary/);
    await expect(row).toHaveText(/^\s*Kitchen phone\s+Phone\s*$/);
    await expect(row).not.toContainText('Out of reach');

    for (const [model, name, icon] of [['Web browser', 'Safari on Mac', /bi-laptop-fill/], ['Web browser', 'Safari on iPhone', /bi-phone-fill/], ['Tablet', 'Kitchen tablet', /bi-tablet-landscape-fill/]]) {
      plays(model, name);
      await page.evaluate(async () => { await pollPlayer(); await _refreshRendererList(); });
      await expect(row).toContainText(name);
      await expect(row.locator('i').first()).toHaveClass(icon);
      await expect(top).toHaveClass(icon);
    }
    player.connected = false;  // closed, or it left the house
    await page.evaluate(async () => { await pollPlayer(); await _refreshRendererList(); });
    await expect(row).toContainText('Out of reach');
    await expect(row).toBeDisabled();
    await expect(page.locator('#renderer-btn')).toHaveAttribute('title', 'Kitchen tablet is out of reach. Choose the device to play on');
    await expect(page.locator('#renderer-modal .app-modal-content')).toHaveScreenshot('device-picker-gone.png');
    await page.evaluate(() => { AppModal.hide('renderer-modal'); openNowPlaying(); });
    await expect(page.locator('#npf-device i').first()).toHaveClass(/bi-tablet-landscape-fill/);
  });

  /** The device picker's requests: what was sent, and devices that change as the server's would. */
  async function sleepy(page, player = {}) {
    const sent = [];
    const state = { ...FAKE.player(), ...player };
    const list = JSON.parse(JSON.stringify(FAKE.RENDERERS));
    await openLibrary(page, { player });
    const json = (route, body, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });
    await page.route('**/api/player', route => json(route, state));
    await page.route('**/api/renderers', route => json(route, list));
    await page.route('**/api/renderers/power', route => {
      const b = route.request().postDataJSON();
      sent.push(b);
      if (b.udn === 'uuid:fake-2' && sent.length > 2) return json(route, { ...state, error: 'Studio did not wake up' }, 409);
      Object.assign(list.renderers.find(r => r.udn === b.udn), { power: b.on ? 'on' : 'standby', playing: false });
      return json(route, list);
    });
    await page.route('**/api/player/sleep', route => {
      const b = route.request().postDataJSON();
      sent.push(b);
      state.sleep = b.after ? { after: b.after, left: null } : b.minutes ? { after: '', left: b.minutes * 60 } : null;
      return json(route, state);
    });
    await page.locator('#renderer-btn').click();
    return { sent, state };
  }

  test('the power button: asks before it stops music, wakes at once', async ({ page }) => {
    const { sent } = await sleepy(page);
    const list = page.locator('#renderer-list');
    const studio = list.locator('button[data-udn="uuid:fake-2"]').first(), power = b => b.evaluate(el => getComputedStyle(el).color);
    await expect(studio).toHaveAccessibleName(/^Studio Asleep Fernhill Audio Mini$/);  // no word to see, one to hear
    await expect(studio.locator('.sr-only')).toHaveText('Asleep');
    expect(await power(page.getByRole('button', { name: 'Wake: Studio' }))).toMatch(/0\.35\)$/);
    expect(await power(page.getByRole('button', { name: 'Put to sleep: Living Room' }))).toMatch(/^rgb\(/);
    await page.getByRole('button', { name: 'Wake: Studio' }).click();
    await expect(page.getByRole('button', { name: 'Put to sleep: Studio' })).toBeVisible();
    expect(sent).toEqual([{ udn: 'uuid:fake-2', on: true }]);
    await page.getByRole('button', { name: 'Put to sleep: Living Room' }).click();
    expect(sent.length, 'it plays: asked first').toBe(1);
    await page.getByRole('button', { name: 'Stop and sleep' }).click();
    await expect(page.getByRole('button', { name: 'Wake: Living Room' })).toBeVisible();
    expect(sent[1]).toEqual({ udn: 'uuid:fake-1', on: false });
    await page.getByRole('button', { name: 'Put to sleep: Studio' }).click();  // nothing plays there: no question; this time it fails
    await expect(page.locator('#toast-container')).toContainText('Studio did not wake up');
    await expect(page.getByRole('button', { name: 'Put to sleep: Studio' })).toBeVisible();
  });

  test('sleep when idle: per device with a standby, in Settings', async ({ page }) => {
    const sent = [];
    await mockApi(page);
    const list = JSON.parse(JSON.stringify(FAKE.RENDERERS));
    list.renderers[1].power = '';  // a device without a standby
    await page.route('**/api/renderers', r => r.fulfill({ json: list }));
    await page.route('**/api/renderers/idle_sleep', r => {
      const b = r.request().postDataJSON();
      sent.push(b);
      list.renderers.find(d => d.udn === b.udn).idle_sleep = b.minutes;
      return r.fulfill({ json: list });
    });
    await page.goto('/#settings/devices');
    const cards = page.locator('#settings-devices details');
    await expect(cards.first().locator('[data-device-summary]')).toContainText('sleeps after 20 min');
    await expect(cards.nth(1).locator('[data-device-summary]')).not.toContainText('sleep');
    await cards.first().locator('summary').click();
    await cards.first().locator('[data-part="idle"] select').selectOption('60');
    await expect(cards.first().locator('[data-device-summary]')).toContainText('sleeps after 60 min');
    await cards.nth(1).locator('summary').click();
    await expect(cards.nth(1).locator('[data-part="idle"]')).toHaveCount(0);
    expect(sent).toEqual([{ udn: 'uuid:fake-1', minutes: 60 }]);
  });

  test('the sleep timer: chosen, shown beside the device, turned off', async ({ page }) => {
    const { sent } = await sleepy(page);
    const box = page.locator('#sleep-timer');
    const marks = page.locator('[data-sleep-mark]');
    await expect(box).toHaveText(/Sleep timer\s*Off/);  // one line, until it is tapped
    await box.getByRole('button', { name: 'Sleep timer' }).click();
    await expect(box).toContainText('Living Room goes to sleep after:');
    await expect(marks.first()).toBeHidden();
    await box.getByRole('button', { name: '30 min' }).click();
    await expect(box).toContainText('Living Room goes to sleep in 30 min');
    await expect(marks.first()).toBeVisible();
    await expect(marks.first()).toHaveAttribute('title', 'Sleep timer: in 30 min');
    await box.getByRole('button', { name: 'This album', exact: true }).click();
    await expect(box).toContainText('Living Room goes to sleep after this album');
    await expect(box.getByRole('button', { name: 'This album', exact: true })).toHaveAttribute('aria-pressed', 'true');
    await page.mouse.move(0, 0);
    await page.waitForLoadState('networkidle');
    await expect(page).toHaveScreenshot('sleep-timer.png');
    await box.getByRole('button', { name: 'Turn off' }).click();
    await expect(marks.first()).toBeHidden();
    expect(sent).toEqual([{ minutes: 30 }, { after: 'album' }, {}]);
  });

  test('the sleep timer of a device without a standby, of the radio, and of a device asleep', async ({ page }) => {
    const { state } = await sleepy(page, { can_sleep: false });
    const box = page.locator('#sleep-timer');
    await box.getByRole('button', { name: 'Sleep timer' }).click();
    await expect(box).toContainText('The music on Living Room pauses after:');
    const now = over => { Object.assign(state, over); return page.evaluate(() => { _schedulePoll(0); }); };  // what the server says from here on, asked at once
    await now({ can_sleep: true, external: true, track: null });
    await expect(box.getByRole('button', { name: '15 min' })).toBeVisible();
    await expect(box.getByRole('button', { name: 'This album' })).toHaveCount(0);  // nobody knows when the radio's ends
    await now({ standby: true, connected: false });
    await expect(box).toBeHidden();
  });

  /** The living room sleeps. `asked`: every command that is sent, with the device it is for; `state`: what the server says. */
  async function asleepRoom(page, over = {}) {
    await openLibrary(page, { player: { standby: true, connected: false, playing: false, transport: 'PAUSED_PLAYBACK', position: 83, ...over } });
    const state = await page.evaluate(() => apiGet('/api/player'));
    const asked = [];
    await page.route('**/api/player', r => r.fulfill({ json: state }));
    await page.route('**/api/browser/select', async r => {
      const { client } = r.request().postDataJSON();
      Object.assign(state, { zone: `browser:${client}`, renderer: { udn: `browser:${client}`, name: 'This browser' }, standby: false, connected: true });
      await r.fulfill({ json: state });
    });
    await page.route(/api\/(player\/(play|resume|next|previous|seek|pause|queue\/jump)|history\/\d+\/play|renderers\/select)$/, async r => {
      asked.push([r.request().url().split('/api/')[1], r.request().headers()['x-wax-zone'].split(':')[0], r.request().postDataJSON()]);
      await r.fulfill({ json: state });
    });
    return { state, asked, ask: page.locator('#asleep-ask') };
  }

  /** No device chosen yet. `asked`: what is sent, in order; `rooms`: the devices, Living Room asleep. */
  async function noDevice(page) {
    const { state, asked, ask } = await asleepRoom(page, { renderer: null, zone: '', track: null, queue_length: 0 });
    const rooms = structuredClone(FAKE.RENDERERS);
    rooms.selected = '';
    for (const r of rooms.renderers) Object.assign(r, { selected: false, playing: false, power: r.udn === 'uuid:fake-1' ? 'standby' : 'on' });
    await page.route('**/api/renderers', r => r.fulfill({ json: rooms }));
    await page.route('**/api/renderers/select', async r => {
      const { udn } = r.request().postDataJSON();
      asked.push(['renderers/select', udn]);
      Object.assign(state, { zone: udn, renderer: rooms.renderers.find(d => d.udn === udn), standby: udn === 'uuid:fake-1', connected: udn !== 'uuid:fake-1' });
      await r.fulfill({ json: state });
    });
    await page.evaluate(() => { WaxZone.set(''); return pollPlayer(); });
    asked.length = 0;
    return { state, asked, ask, list: page.locator('#renderer-modal'), room: n => page.locator(`#renderer-list button[data-udn="uuid:fake-${n}"]`).first() };
  }

  test('no device yet, Play, and one asleep is chosen: it plays there, without a second question', async ({ page }) => {
    const { asked, ask, list, room } = await noDevice(page);
    await page.evaluate(() => { playAlbum(1); });
    await expect(room(1)).toContainText('Asleep');
    expect(asked).toEqual([]);
    await room(1).click();
    await expect.poll(() => asked).toEqual([['renderers/select', 'uuid:fake-1'], ['player/play', 'uuid', { album_id: 1, index: 0 }]]);
    await expect(list).toBeHidden();
    await expect(ask).toBeHidden();
    await expect(page.locator('#toast-container')).toContainText('Waking Living Room…');
    await page.evaluate(() => { const now = Date.now; Date.now = () => now() + 25000; _levelAt = Date.now(); playAlbum(2); });
    await expect(ask, 'later it asks as always').toBeVisible();
    expect(asked.length).toBe(2);
  });

  test('no device yet: what was tapped is kept for each way to start music, and sent once', async ({ page }) => {
    const { state, asked, room } = await noDevice(page);
    const items = [{ id: 11, entry: 5, pos: 0, title: 'One' }, { id: 12, entry: 6, pos: 1, title: 'Two' }];
    await page.route('**/api/player/queue', r => r.fulfill({ json: { items, index: -1 } }));
    for (const [tap, want] of [
      ["playerCommand('play', { playlist: 3, shuffle: true })", ['player/play', 'uuid', { playlist: 3, shuffle: true }]],
      ["playerCommand('play', { album_id: 1, track_id: 7 })", ['player/play', 'uuid', { album_id: 1, track_id: 7 }]],
      ['playFromHistory(3, true)', ['history/3/play', 'uuid', { resume: true }]],
      ["_queueCommand('jump', { entry: 6, pos: 1 })", ['player/play', 'uuid', { track_ids: [11, 12], index: 1 }]],
      ["playerCommand('resume')", ['player/play', 'uuid', { track_ids: [11, 12], index: 0 }]],
    ]) {
      Object.assign(state, { renderer: null, zone: '' });
      await page.evaluate(() => { WaxZone.set(''); return pollPlayer(); });
      asked.length = 0;
      await page.evaluate(t => { eval(`${t}`); }, tap);
      await expect(room(2)).toBeVisible();
      await room(2).evaluate(b => { b.click(); b.click(); });
      await expect.poll(() => asked, tap).toEqual([['renderers/select', 'uuid:fake-2'], want]);
      await page.waitForTimeout(350);  // the list has gone, and nothing came after
      expect(asked.length, tap).toBe(2);
    }
  });

  test('no device yet: the list is closed, or opened by hand, and nothing plays', async ({ page }) => {
    const { asked, list, room } = await noDevice(page);
    await page.evaluate(() => { playAlbum(1); });
    await expect(room(2)).toBeVisible();
    await page.keyboard.press('Escape');
    await expect(list).toBeHidden();
    await page.evaluate(() => openRendererPicker());
    await room(2).click();
    await expect(page.locator('#toast-container')).toContainText('Studio selected');
    expect(asked).toEqual([['renderers/select', 'uuid:fake-2']]);
  });

  test('no device yet: one that cannot be chosen says so, and the next one plays', async ({ page }) => {
    const { asked, room } = await noDevice(page);
    await page.evaluate(() => { playAlbum(1); });
    await page.route('**/api/renderers/select', r => r.fulfill({ status: 502, json: { error: 'renderer not found' } }), { times: 1 });
    await room(1).click();
    await expect(page.locator('#toast-container')).toContainText('Could not select this device');
    expect(asked).toEqual([]);
    await room(2).click();
    await expect.poll(() => asked.map(a => a[0])).toEqual(['renderers/select', 'player/play']);
  });

  test('no device yet: a late answer neither closes the list that was opened since, nor changes what is chosen there', async ({ page }) => {
    const { state, asked, list, room } = await noDevice(page);
    let late;
    const answer = new Promise(r => { late = r; });
    await page.route('**/api/renderers/select', async r => {
      await answer;
      await r.fulfill({ json: { ...state, zone: 'uuid:fake-1', renderer: { udn: 'uuid:fake-1', name: 'Living Room' } } });
    }, { times: 1 });
    await page.evaluate(() => { playAlbum(1); });
    await room(1).click();
    await page.keyboard.press('Escape');
    await expect(list).toBeHidden();
    await page.evaluate(() => { playerCommand('play', { album_id: 1, track_id: 7 }); });
    await expect(list).toBeVisible();
    const said = page.waitForResponse('**/api/renderers/select');
    late();
    await said;
    await page.waitForTimeout(350);
    await expect(list).toBeVisible();
    await room(2).click();
    await expect.poll(() => asked).toEqual([['renderers/select', 'uuid:fake-2'], ['player/play', 'uuid', { album_id: 1, track_id: 7 }]]);
    await expect(page.locator('#renderer-name')).toHaveText('Studio');
  });

  test('the device was only not found for a while: Play is for it, with the place it had', async ({ page }) => {
    const { state, asked, list, room } = await noDevice(page);
    Object.assign(state, { zone: 'uuid:fake-2', position: 83 });
    await page.evaluate(() => { WaxZone.set('uuid:fake-2'); return pollPlayer(); });
    await page.evaluate(() => { playerCommand('resume'); });
    await room(2).click();
    await expect.poll(() => asked).toEqual([['renderers/select', 'uuid:fake-2'], ['player/resume', 'uuid', {}]]);
    asked.length = 0;
    await expect(list).toBeHidden();
    await page.evaluate(() => { playerState = { ...playerState, renderer: null }; playerCommand('resume'); });  // found since this page last asked
    await expect.poll(() => asked).toEqual([['player/resume', 'uuid', {}]]);
    await expect(list).toBeHidden();
  });

  test('no device yet, and this browser is chosen: it plays here', async ({ page }) => {
    const { asked, list } = await noDevice(page);
    await page.evaluate(() => { playAlbum(1); });
    await list.getByRole('button', { name: 'This browser' }).click();
    await expect.poll(() => asked).toEqual([['player/play', 'browser', { album_id: 1, index: 0 }]]);
    await expect(list).toBeHidden();
  });

  test('Play for a device asleep asks first, and wakes it only then', async ({ page }) => {
    const { asked, ask } = await asleepRoom(page);
    await page.locator('#np-play').click();
    await expect(ask).toContainText('Living Room is asleep');
    await expect(ask).toContainText('Where do you want to play?');
    expect(asked).toEqual([]);
    await ask.getByRole('button', { name: 'Close' }).click();  // plays nothing
    await expect(ask).toBeHidden();
    await page.locator('#np-play').click();
    await expect(ask.getByRole('button', { name: 'Wake up Living Room' })).toBeVisible();
    await page.evaluate(() => { Asleep.wake(); Asleep.wake(); Asleep.here(); });  // tapped twice, while the dialog goes
    await expect.poll(() => asked.map(a => a[0])).toEqual(['player/resume']);
    await expect(page.locator('#toast-container')).toContainText('Waking Living Room…');
    await page.locator('#np-next').click();  // it wakes up already: not asked again
    await expect.poll(() => asked.length).toBe(2);
    await expect(ask).toBeHidden();
  });

  test('an album for a device asleep: named in the question, and played in this browser as it was tapped', async ({ page }) => {
    const { asked, ask } = await asleepRoom(page);
    await page.evaluate(() => { playAlbum(1); });
    await expect(ask).toContainText(`Where do you want to play ${await page.evaluate(() => albums.find(a => a.id === 1).title)}?`);
    await expect(ask.locator('.app-modal-content')).toHaveScreenshot('asleep-ask.png');
    await ask.getByRole('button', { name: 'Play in this browser' }).click();
    await expect.poll(() => asked).toEqual([['player/play', 'browser', { album_id: 1, index: 0 }]]);
  });

  test('Play for a device asleep, in this browser: its queue goes on here, from the same place', async ({ page }) => {
    const { asked, ask } = await asleepRoom(page);
    const queue = await page.evaluate(() => apiGet('/api/player/queue'));
    await page.locator('#np-play').click();
    await ask.getByRole('button', { name: 'Play in this browser' }).click();
    await expect.poll(() => asked).toEqual([
      ['player/play', 'browser', { track_ids: queue.items.map(t => t.id), index: queue.items.findIndex(t => t.pos === queue.index) }],
      ['player/seek', 'browser', { position: 83 }],
    ]);
  });

  test('another device is chosen while the question stands: neither answer sends it anything', async ({ page }) => {
    const { asked, ask } = await asleepRoom(page);
    await page.evaluate(() => { clearTimeout(_playerPoll); _schedulePoll = () => {}; });
    for (const answer of ['wake', 'here']) {
      await page.evaluate(() => { playAlbum(1); });
      await expect(ask).toBeVisible();
      await page.evaluate(a => { const was = WaxZone.get(); WaxZone.set('uuid:kitchen'); Asleep[a](); WaxZone.set(was); }, answer);  // by another tab
      await expect(ask).toBeHidden();
    }
    await page.waitForTimeout(200);
    expect(asked).toEqual([]);
  });

  test('another device is chosen while the queue starts here: no jump in its music', async ({ page }) => {
    const { state, asked, ask } = await asleepRoom(page);
    await page.route('**/api/player/play', async r => {
      asked.push(['player/play']);
      await page.evaluate(() => WaxZone.set('uuid:kitchen'));
      await r.fulfill({ json: state });
    });
    await page.locator('#np-play').click();
    await ask.getByRole('button', { name: 'Play in this browser' }).click();
    await expect.poll(() => asked.length).toBe(1);
    await page.waitForTimeout(300);
    expect(asked).toEqual([['player/play']]);
  });

  test('a state of long ago said that music plays: the device is looked at again', async ({ page }) => {
    const { asked, ask } = await asleepRoom(page);
    await page.evaluate(() => {
      clearTimeout(_playerPoll);
      _schedulePoll = () => {};
      playerState = { ...playerState, playing: true, standby: false, connected: true };
      _levelAt = Date.now() - 3600 * 1000;
      playAlbum(1);
    });
    await expect(ask).toBeVisible();
    expect(asked).toEqual([]);
  });

  test('a state of long ago and no answer: nothing is sent', async ({ page }) => {
    const { asked, ask } = await asleepRoom(page, { standby: false, connected: true });
    await page.evaluate(() => { clearTimeout(_playerPoll); _schedulePoll = () => {}; _levelAt = 0; });
    await page.route('**/api/player', r => r.abort());
    await page.locator('#np-play').click();
    await expect(page.locator('#toast-container')).toContainText(await page.evaluate(() => UNREACHABLE));
    await expect(ask).toBeHidden();
    expect(asked).toEqual([]);
  });

  test('the queue of a device asleep cannot be read: only waking it is offered', async ({ page }) => {
    const { ask } = await asleepRoom(page);
    await page.route('**/api/player/queue', r => r.fulfill({ status: 500, json: { error: 'no' } }));
    await page.locator('#np-play').click();
    await expect(ask.getByRole('button', { name: 'Wake up Living Room' })).toBeVisible();
    await expect(ask.getByRole('button', { name: 'Play in this browser' })).toBeHidden();
  });

  test('a device went to sleep a moment ago: looked at again before it is told to play; and the question goes when it wakes', async ({ page }) => {
    const { state, asked, ask } = await asleepRoom(page, { standby: false, connected: true });
    await page.evaluate(() => { clearTimeout(_playerPoll); _schedulePoll = () => {}; _levelAt = 0; });
    state.standby = true;
    await page.evaluate(() => { playFromHistory(3, false); });
    await expect(ask).toBeVisible();
    expect(asked).toEqual([]);
    state.standby = false;
    await page.evaluate(() => pollPlayer());
    await expect(ask).toBeHidden();
    expect(asked).toEqual([]);
  });

  test('a device asleep is chosen while music plays: the music stays until it is said', async ({ page }) => {
    const { asked, ask } = await asleepRoom(page, { standby: false, connected: true, playing: true });
    await page.evaluate(() => openRendererPicker());
    const studio = page.locator('#renderer-list button[data-udn="uuid:fake-2"]').first();
    await studio.click();
    await expect(ask).toContainText('Studio is asleep');
    await ask.getByRole('button', { name: 'Keep playing on Living Room' }).click();
    await expect(page.locator('.app-modal-visible')).toHaveCount(0);
    expect(asked).toEqual([]);
    await page.evaluate(() => openRendererPicker());
    await studio.click();
    await ask.getByRole('button', { name: 'Wake up Studio' }).click();
    await expect.poll(() => asked.map(a => a[0])).toEqual(['renderers/select']);
  });

  for (const [where, button] of [['/#library', '#np-play'], ['/?now', '#npf-play']]) {
    test(`a click on Play counts when the state comes in the middle of it: ${button}`, async ({ page }) => {
      await mockApi(page);
      await page.goto(where);
      await expect(page.locator(`${button} .bi-pause-fill`)).toBeVisible();
      await page.waitForLoadState('networkidle');
      const paused = page.waitForRequest('**/api/player/pause', { timeout: 5000 });
      const box = await page.locator(button).boundingBox();
      await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
      await page.mouse.down();
      await page.evaluate(() => _applyState(structuredClone(playerState)));
      await page.mouse.up();
      await paused;
    });
  }

  test('a click on Search again counts when the list comes in the middle of it', async ({ page }) => {
    await openLibrary(page);
    await page.evaluate(() => openRendererPicker());
    const icon = page.locator('#renderer-search .bi-arrow-repeat');
    await expect(icon).toBeVisible();
    await page.waitForTimeout(400);  // the dialog has come to rest
    const asked = page.waitForRequest('**/api/renderers/search', { timeout: 5000 });
    const box = await icon.boundingBox();
    await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
    await page.mouse.down();
    await page.evaluate(() => _refreshRendererList());
    await page.mouse.up();
    await asked;
  });

  test('drag the seek thumb', async ({ page }) => {
    await openLibrary(page);
    const seeks = [];
    await page.route('**/api/player/seek', route => {
      seeks.push(route.request().postDataJSON());
      return route.fulfill({ status: 200, contentType: 'application/json', body: '{}' });
    });
    const box = await page.locator('#np-seek').boundingBox();
    const y = box.y + box.height / 2;
    await page.mouse.move(box.x + box.width * 0.37, y);
    await page.mouse.down();
    await page.mouse.move(box.x + box.width * 0.5, y, { steps: 5 });
    await page.mouse.move(box.x + box.width * 0.75, y, { steps: 5 });
    await expect(page.locator('#np-time')).toHaveText('2:46 / 3:41');  // preview while dragging, nothing sent yet
    await expect(page.locator('#np-seek .seek-tip')).toHaveText('2:46');  // the time under the pointer
    expect(seeks).toHaveLength(0);
    await page.mouse.up();
    await expect.poll(() => seeks.length).toBe(1);
    expect(seeks[0].position).toBe(166);  // 75% of 3:41
    await expect(page.locator('#np-seek')).toHaveClass(/seeking/);  // on the target until the device reports it
  });

  test('hover the seek bar: the time under the pointer', async ({ page }) => {
    await openLibrary(page);
    await page.waitForLoadState('networkidle');
    const box = await page.locator('#np-seek').boundingBox();
    await page.mouse.move(box.x + box.width * 0.5, box.y + box.height / 2);
    await expect(page.locator('#np-seek .seek-tip')).toHaveClass(/on/);
    await expect(page.locator('#np-seek .seek-tip')).toHaveText('1:51');  // half of 3:41 (110.5 s)
    await page.waitForTimeout(200);  // its fade in
    await expect(page).toHaveScreenshot('seek-hover.png', { clip: { x: box.x, y: Math.max(0, box.y - 40), width: box.width, height: box.height + 48 } });
    await page.mouse.move(box.x + box.width * 0.5, box.y - 120);
    await expect(page.locator('#np-seek .seek-tip')).not.toHaveClass(/on/);
  });

  test('waveform seek bar', async ({ page }) => {
    await openLibrary(page);
    await expect(page.locator('#np-seek')).toHaveClass(/wave/);
    await expect(page.locator('#np-wave-dur')).toHaveText('3:41');
    // the bars are drawn: some pixels of the canvas are not transparent
    await expect.poll(() => page.locator('#np-wave').evaluate(c => {
      const d = c.getContext('2d').getImageData(0, 0, c.width, c.height).data;
      let lit = 0;
      for (let i = 3; i < d.length; i += 4) if (d[i] > 100) lit++;
      return lit;
    })).toBeGreaterThan(500);
    await expect(page.locator('#now-playing')).toHaveScreenshot('waveform.png');
  });

  test('waveform uses the full width of a wide window', async ({ page }) => {
    test.skip(!isDesktop(page), 'one-row bar from 1024 px');
    await page.setViewportSize({ width: 1920, height: 900 });
    await openLibrary(page);
    await expect(page.locator('#np-seek')).toHaveClass(/wave/);
    const bar = await page.locator('#now-playing').boundingBox();
    const wave = await page.locator('#np-seek').boundingBox();
    expect(wave.width).toBeGreaterThan(bar.width - 880);  // cover, title, controls (repeat and shuffle too) and volume take the rest
    await expect(page.locator('#now-playing')).toHaveScreenshot('waveform-wide.png');
  });

  test('on a phone the title has room: play, next and Up next only', async ({ page }) => {
    test.skip(isDesktop(page), 'phones');
    await openLibrary(page);
    await expect(page.locator('#np-prev')).toBeHidden();
    await expect(page.locator('#np-expand')).toBeHidden();  // the cover and the title open the Now Playing screen
    await expect(page.locator('#np-next')).toBeVisible();
    expect((await page.locator('#np-title').boundingBox()).width).toBeGreaterThan(100);
    await page.locator('#np-art').click();
    await expect(page).toHaveURL(/#now$/);
  });

  test('an episode: its waveform grows while the server fetches it, and is dropped when that breaks off', async ({ page }) => {
    test.setTimeout(60_000);  // it is slow on purpose
    let has = { waveform: false, waveform_part: 0 }, until = 0, asked = 0;
    await mockApi(page, { live: 'podcasts' });
    await page.addInitScript(() => {
      const real = window.fetch;
      window.__has = { waveform: false, waveform_part: 0 };
      window.fetch = async (...a) => {
        const r = await real(...a);
        if (!/\/api\/player(\/(play|seek|jump))?(\?|$)/.test(String(a[0]?.url || a[0])) || !r.ok) return r;  // also what a command answers
        const s = await r.json();
        if (s.track) Object.assign(s.track, window.__has);
        return new Response(JSON.stringify(s), { status: 200, headers: { 'Content-Type': 'application/json' } });
      };
    });
    await page.route(/\/waveform(\?part=1)?$/, r => {
      asked++;
      if (has.waveform) return r.fulfill({ json: { duration: 9060, points: Array(1000).fill(255) } });
      return until && r.request().url().endsWith('?part=1') ? r.fulfill({ json: { until, points: Array(Math.round(until / 9.06)).fill(200) } }) : r.fulfill({ status: 404, json: {} });
    });
    const say = async (more, to = 0) => { has = { ...has, ...more }; until = to; await page.evaluate(h => { window.__has = h; }, has); };
    // the heights of the bars in ten places from left to right, in parts of the canvas
    const heights = () => page.evaluate(() => {
      const c = document.getElementById('np-wave'), x = c.getContext('2d');
      return Array.from({ length: 10 }, (_, i) => {
        const d = x.getImageData(Math.floor((i + 0.3) * c.width / 10), 0, 4, Math.floor(c.height * 0.6)).data;
        let rows = 0;
        for (let y = 0; y < c.height * 0.6 - 1; y++) if ([0, 1, 2, 3].some(k => d[(Math.floor(y) * 4 + k) * 4 + 3] > 100)) rows++;
        return rows / c.height;
      });
    });
    const tall = async () => (await heights()).map(h => h > 0.3);
    await page.goto('/#podcast/1');
    await page.locator('#podcast-body .pod-line').nth(1).click();
    await expect(page.locator('body')).toHaveClass(/plays-episode/);
    await expect(page.locator('#np-seek')).not.toHaveClass(/wave/);
    asked = 0;  // the track before it was asked for
    await page.waitForTimeout(1500);
    expect(asked, 'nothing is asked for before it is said').toBe(0);
    // how high the first bars stand, frame by frame
    const watch = () => page.evaluate(() => {
      const c = document.getElementById('np-wave');
      window.__steps = new Set();
      const look = () => {
        const d = c.getContext('2d').getImageData(Math.floor(c.width * 0.13), 0, 3, Math.floor(c.height * 0.6)).data;
        window.__steps.add(d.filter((v, i) => i % 4 === 3 && v > 100).length);
        window.__looks = requestAnimationFrame(look);
      };
      cancelAnimationFrame(window.__looks);
      look();
    });
    const steps = () => page.evaluate(() => window.__steps.size);
    await watch();
    for (const step of [4, 8, 12, 16]) {
      await say({ waveform_part: step }, 9060 * step / 40);
      await page.waitForTimeout(1100);
    }
    await expect(page.locator('#np-seek')).toHaveClass(/wave/);
    // nothing new comes for a while: it goes on all the same, slower, and never gets there
    const inked = () => page.evaluate(() => {
      const c = document.getElementById('np-wave'), d = c.getContext('2d').getImageData(0, 0, c.width, c.height).data;
      let sum = 0;
      for (let k = 3; k < d.length; k += 4) sum += d[k];
      return sum;
    });
    const went = [await inked()];
    for (let k = 0; k < 6; k++) { await page.waitForTimeout(400); went.push(await inked()); }
    expect(went.every((v, k) => !k || v > went[k - 1]), `it stood still: ${went}`).toBe(true);
    await expect.poll(async () => (await tall()).filter(Boolean).length, { timeout: 15_000 }).toBeGreaterThan(2);
    expect((await tall()).slice(5), 'what is to come is flat').toEqual(Array(5).fill(false));
    expect(await steps(), 'they rise').toBeGreaterThan(4);
    const box = await page.locator('#np-seek').boundingBox();
    await page.mouse.move(box.x + box.width * 0.2, box.y + box.height / 2);
    await page.mouse.down();
    await page.mouse.move(box.x + box.width * 0.25, box.y + box.height / 2);
    const before = asked;
    await page.waitForTimeout(3000);
    expect(asked, 'nothing is asked for on a timer').toBe(before);
    await say({ waveform_part: 32 }, 9060 * 0.8);
    await page.waitForTimeout(1500);
    expect((await tall()).slice(5), 'nothing moves under a finger').toEqual(Array(5).fill(false));
    await page.mouse.up();
    await page.mouse.move(0, 0);
    await expect.poll(async () => (await tall()).filter(Boolean).length, { timeout: 20_000 }).toBeGreaterThan(6);
    expect((await tall())[9]).toBe(false);
    await say({ waveform: true, waveform_part: 0 });
    await expect.poll(async () => (await tall()).filter(Boolean).length, { timeout: 15_000 }).toBeGreaterThan(8);
    await say({ waveform: false, waveform_part: 12 }, 9060 * 0.3);  // played again, and it is another file now
    await expect.poll(async () => (await tall()).filter(Boolean).length, { timeout: 15_000 }).toBeLessThan(5);
    await say({ waveform: true, waveform_part: 0 });
    await expect.poll(async () => (await tall()).filter(Boolean).length, { timeout: 15_000 }).toBeGreaterThan(8);
    await page.waitForTimeout(1200);
    const then = asked;
    await page.waitForTimeout(2500);
    expect(asked, 'it is asked for once when it is whole').toBe(then);
    await say({ waveform: false, waveform_part: 0 });  // another file plays by now
    await expect(page.locator('#np-seek')).not.toHaveClass(/wave/);
    await page.emulateMedia({ reducedMotion: 'reduce' });
    await watch();
    await say({ waveform_part: 16 }, 9060 * 0.4);
    await expect.poll(async () => (await tall()).filter(Boolean).length, { timeout: 15_000 }).toBeGreaterThan(2);
    expect(await steps(), 'or are there at once').toBeLessThan(4);
  });

  test('no waveform: plain seek line', async ({ page }) => {
    await mockApi(page);
    await page.route('**/api/tracks/*/waveform', route => route.fulfill({ status: 404, contentType: 'application/json', body: '{}' }));
    await page.goto('/#library');
    await expect(page.locator('#now-playing')).toBeVisible();
    await page.waitForLoadState('networkidle');
    await expect(page.locator('#np-seek')).not.toHaveClass(/wave/);
    await expect(page.locator('#np-thumb')).toBeVisible();
    await expect(page.locator('#now-playing')).toHaveScreenshot('seek-line.png');
  });

  test('the cover of another source that does not come: the empty one', async ({ page }) => {
    const now = { title: 'Morning Show', artist: 'Radio Example', album: '', source: 'Internet Radio', duration: 0, encoding: '', state: 'play', art: 'abc123' };
    await openLibrary(page, { player: { track: null, external: true, now, playing: true, position: 1260 } });
    await page.route('**/api/player/art**', r => r.fulfill({ status: 404, body: '' }));
    await page.reload();
    await expect(page.locator('#np-art i.bi-vinyl.text-xl')).toBeVisible();
    await expect(page.locator('#np-art img')).toHaveCount(0);
    await page.locator('#np-art').click();
    await expect(page.locator('#npf-cover i.bi-vinyl')).toBeVisible();
    await expect(page.locator('#npf-cover img')).toHaveCount(0);
  });

  test('another source on the device', async ({ page }) => {
    const now = { title: 'Morning Show', artist: 'Radio Example', album: '', source: 'Internet Radio', duration: 0, encoding: '', state: 'play', art: 'abc123' };
    await openLibrary(page, { player: { track: null, external: true, now, playing: true, position: 1260, has_next: true, has_previous: true } });
    await expect(page.locator('#np-title')).toHaveText('Morning Show');
    await expect(page.locator('#np-artist')).toHaveText('Radio Example · Internet Radio');
    await expect(page.locator('#np-play i')).toHaveClass(/bi-pause-fill/);
    await expect(page.locator('#np-seek')).not.toHaveClass(/wave/);
    await expect(page.locator('#now-playing')).toHaveScreenshot('another-source.png');
  });

  test('the artist in the bar leads to the artist page, the rest of the bar to Now Playing', async ({ page }) => {
    await openLibrary(page);
    const link = page.locator('#np-artist a');
    await expect(link).toHaveText('The Quiet Harbour');
    await expect(page.locator('#np-artist')).toHaveText('The Quiet Harbour · Paper Lanterns');
    if (isDesktop(page)) {
      await link.click();
    } else {  // a finger: the zone is larger than the letters, a tap just under them counts
      const zone = await link.boundingBox();
      expect(zone.height, 'zone to touch').toBeGreaterThanOrEqual(32);
      await page.touchscreen.tap(zone.x + zone.width / 2, zone.y + zone.height - 6);
    }
    await expect(page).toHaveURL(/#library\/artists\/the%20quiet%20harbour$/);
    await expect(page.locator('#browse-body h2')).toHaveText('The Quiet Harbour');
    await expect(page.locator('#library-grid > *')).toHaveCount(2);
    await expect(page.locator('#np-full')).toBeHidden();
    await page.goBack();
    await expect(page).toHaveURL(/#library$/);
    // the album's name, beside the link, still opens the Now Playing screen; so does the title
    const line = await page.locator('#np-artist').boundingBox();
    const name = await link.boundingBox();
    await page.mouse.click(name.x + name.width + 12, line.y + 10);
    await expect(page).toHaveURL(/#now$/);
    await page.goBack();
    await page.locator('#np-title').click();
    await expect(page).toHaveURL(/#now$/);
  });

  test('the artist link with the keyboard; it stays the same element from poll to poll', async ({ page }) => {
    await openLibrary(page);
    const link = page.locator('#np-artist a');
    await link.evaluate(el => { el.dataset.seen = '1'; });
    for (let i = 0; i < 2; i++) await page.waitForResponse('**/api/player');
    await expect(link).toHaveAttribute('data-seen', '1');
    await link.focus();
    await page.keyboard.press('Enter');
    await expect(page.locator('#browse-body h2')).toHaveText('The Quiet Harbour');
  });

  test('an artist with no page is plain text; the artist of another source is a link when the library has it', async ({ page }) => {
    const track = { id: 1, title: 'Harbour Lights', artist: 'A Guest feat. Nobody', album: 'Paper Lanterns', album_id: 1, art_hash: '', duration: 221, liked: false };
    await openLibrary(page, { player: { track } });
    await expect(page.locator('#np-artist')).toHaveText('A Guest feat. Nobody · Paper Lanterns');
    await expect(page.locator('#np-artist a')).toHaveCount(0);
    await page.locator('#np-artist').click();
    await expect(page).toHaveURL(/#now$/);
    await expect(page.locator('#npf-artist')).toHaveText('A Guest feat. Nobody');
    await expect(page.locator('#npf-artist a')).toHaveCount(0);

    const now = { title: 'Morning Show', artist: 'Velvet Static', album: '', source: 'Internet Radio', duration: 0, encoding: '', state: 'play', art: '' };
    await openLibrary(page, { player: { track: null, external: true, now } });
    await page.reload();
    await expect(page.locator('#np-artist a')).toHaveText('Velvet Static');
  });

  test('the artist link from over the page: the drawer, a dialog and the search words step aside', async ({ page }) => {
    await openLibrary(page);
    const link = page.locator('#np-artist a');
    await page.locator('#filter-input').fill('brass');
    await page.locator('#np-queue').click();
    await expect(page.locator('body')).toHaveClass(/queue-open/);
    await link.click();
    await expect(page.locator('#library-grid > *')).toHaveCount(2);  // all of the artist's albums, not only those matching "brass"
    await expect(page.locator('#filter-input')).toHaveValue('');
    if (isDesktop(page)) await expect(page.locator('body')).toHaveClass(/queue-open/);  // beside the page: it stays
    else await expect(page.locator('body')).not.toHaveClass(/queue-open/);
    await page.goto('/#settings');
    await page.evaluate(() => { closeQueue(); AppModal.show('sets-modal'); });
    await expect(page.locator('#sets-modal')).toHaveClass(/active/);
    await link.click();
    await expect(page.locator('#sets-modal')).toBeHidden();
    await expect(page.locator('#browse-body h2')).toHaveText('The Quiet Harbour');
    await expect(page.locator('#browse-body h2')).toBeInViewport();
  });

  test('after a click on the volume slider it follows the device again, and the wheel counts from there', async ({ page }) => {
    test.skip(!isDesktop(page), 'the volume slider is desktop only');
    await openLibrary(page);
    const sent = [];
    await page.route('**/api/player/volume', r => { sent.push(r.request().postDataJSON().volume); return r.fulfill({ json: {} }); });
    const vol = page.locator('#np-volume');
    await vol.click();
    await expect(vol).toBeFocused();
    await expect.poll(() => sent.length).toBe(1);
    await page.evaluate(() => { _volumeTouched = 0; _applyState({ ...playerState, volume: 10 }); });  // turned down on the device, a while later
    await expect(vol).toHaveValue('10');
    await page.mouse.wheel(0, -100);
    await expect.poll(() => sent.at(-1)).toBe(11);
  });

  test('while the mouse holds the volume slider, the device does not move it', async ({ page }) => {
    test.skip(!isDesktop(page), 'the volume slider is desktop only');
    await openLibrary(page);
    await page.route('**/api/player/volume', r => r.fulfill({ json: {} }));
    const vol = page.locator('#np-volume');
    await vol.hover();
    await page.mouse.down();
    const held = await vol.inputValue();
    const told = () => page.evaluate(() => { _volumeTouched = 0; _applyState({ ...playerState, volume: 3 }); });
    await told();
    await expect(vol).toHaveValue(held);
    await page.mouse.up();
    await told();
    await expect(vol).toHaveValue('3');
  });

  test('volume: a step counts from the level the device has now, never from where a slider was left', async ({ page }) => {
    test.skip(!isDesktop(page), 'the volume slider is desktop only');
    await openLibrary(page);
    const sent = [];
    let level = 32;
    await page.route('**/api/player/volume', r => { sent.push(r.request().postDataJSON().volume); return r.fulfill({ json: {} }); });
    await page.route('**/api/player', r => r.fulfill({ json: FAKE.player({ volume: level }) }));
    const vol = page.locator('#np-volume');
    const old = change => page.evaluate(c => { _volumeTouched = 0; _applyState({ ...playerState, ...c }); }, change);
    const notch = async () => { const n = sent.length; await page.mouse.wheel(0, -100); await expect.poll(() => sent.length).toBe(n + 1); return sent.at(-1); };

    await vol.hover();
    await page.mouse.down({ button: 'right' });  // its release may never come: the system's menu takes it
    level = 10;
    await old({ volume: 10 });
    await expect(vol).toHaveValue('10');
    expect(await notch(), 'after a right click').toBe(11);
    await page.mouse.up({ button: 'right' });

    await old({ volume: 32 });
    await page.mouse.down();  // held still, while it is turned down on the device
    await expect.poll(() => sent.length).toBe(2);  // the click's own level
    await old({ volume: 10 });
    await page.mouse.up();
    expect(await notch(), 'let go after a while').toBe(11);

    await old({ volume: 32 });
    const before = sent.length;
    await page.evaluate(() => {
      _levelAt = 0;  // the page was hidden, and it was turned down meanwhile
      document.getElementById('np-volume-wrap').dispatchEvent(new WheelEvent('wheel', { deltaY: -100, bubbles: true, cancelable: true }));
    });
    await expect.poll(() => page.evaluate(() => playerState.volume)).toBe(10);  // asked for at once
    await page.waitForTimeout(200);
    expect(sent.length, 'nothing is sent from an old level').toBe(before);
    expect(await notch(), 'the next one counts from the level of now').toBe(11);

    await page.evaluate(() => { setVolume(48); _applyState({ ...playerState, volume: 10, renderer: { ...playerState.renderer, udn: 'uuid:another' } }); });
    await page.waitForTimeout(300);
    expect(sent.at(-1), 'a level meant for one device does not reach another').not.toBe(48);
    expect(await page.evaluate(() => _levelNow())).toBe(10);

    const quiet = async (what, why) => { const n = sent.length; await page.evaluate(what); await page.waitForTimeout(300); expect(sent.length, why).toBe(n); };
    await vol.focus();
    for (const [key, to] of [['PageUp', 20], ['Control+ArrowUp', 11]]) {
      await old({ volume: 10 });
      await page.evaluate(() => { document.getElementById('np-volume').value = 40; });  // where it was left
      await page.keyboard.press(key);
      await expect.poll(() => sent.at(-1), key).toBe(to);
    }
    await quiet(() => {
      const other = WaxZone.get;
      _volumeTouched = 0;
      WaxZone.get = () => 'uuid:another';  // chosen in another tab, not heard of here yet
      volumeStep(1);
      setVolume(48);
      WaxZone.get = other;
    }, 'nothing is sent to a device this page does not show');
  });

  test('volume with a finger: on from the level of now, and no tap while it is not known', async ({ page }) => {
    test.skip(!isDesktop(page), 'the volume slider is desktop only');
    await openLibrary(page);
    const sent = [];
    await page.route('**/api/player/volume', r => { sent.push(r.request().postDataJSON().volume); return r.fulfill({ json: {} }); });
    await page.route('**/api/player', () => {});  // no answer
    const finger = (type, dx, before = '') => page.evaluate(([type, dx, before]) => {
      if (before === 'turned down') { _volumeTouched = 0; _applyState({ ...playerState, volume: 10 }); }
      if (before === 'not known') { _volumeTouched = 0; _levelAt = 0; }
      const input = document.getElementById('np-volume'), r = input.getBoundingClientRect();
      input.dispatchEvent(new PointerEvent(type, { pointerId: 7, pointerType: 'touch', bubbles: true, cancelable: true, clientX: r.left + r.width * 0.8 + dx, clientY: r.top + r.height / 2 }));
    }, [type, dx, before]);

    await finger('pointerdown', 0, 'not known');
    await finger('pointermove', -30);
    await finger('pointerup', -30);
    await page.waitForTimeout(300);
    expect(sent, 'a swipe while the level is not known').toEqual([]);

    await finger('pointerdown', 0, 'turned down');
    await page.evaluate(() => { _applyState({ ...playerState, volume: 40 }); });
    await finger('pointermove', 20);
    await expect.poll(() => sent.at(-1)).toBeGreaterThan(39);
    await finger('pointermove', 32, 'turned down');  // the finger lay still meanwhile
    await expect.poll(() => sent.at(-1)).toBeLessThan(20);
    await finger('pointerup', 32);
  });

  test('volume with a finger: a quick flick up or down is one step, and nothing louder is sent on the way', async ({ page }) => {
    test.skip(!isDesktop(page), 'the volume slider is desktop only');
    await openLibrary(page);
    const sent = [];
    await page.route('**/api/player/volume', r => { sent.push(r.request().postDataJSON().volume); return r.fulfill({ json: {} }); });
    await page.route('**/api/player', () => {});  // no answer
    const flick = (dx, dy) => page.evaluate(async ([dx, dy]) => {
      _levelAt = Date.now();
      const input = document.getElementById('np-volume'), r = input.getBoundingClientRect();
      const finger = (type, part) => input.dispatchEvent(new PointerEvent(type, { pointerId: 7, pointerType: 'touch', bubbles: true, cancelable: true,
        clientX: r.left + r.width / 2 + dx * part, clientY: r.top + r.height / 2 + dy * part }));
      finger('pointerdown', 0);
      for (let i = 1; i <= 6; i++) finger('pointermove', i / 6);
      finger('pointerup', 1);
    }, [dx, dy]);
    await flick(0, -200);
    await expect.poll(() => sent.at(-1)).toBe(37);  // from 32
    await flick(0, -200);
    await expect.poll(() => sent.at(-1)).toBe(42);
    await flick(0, 200);
    await expect.poll(() => sent.at(-1)).toBe(37);
    expect(Math.max(...sent)).toBe(42);
    await flick(200, 0);  // sideways as before
    await expect.poll(() => sent.at(-1)).toBe(50);
  });

  test('mouse wheel on the volume, level in the middle of the screen', async ({ page }) => {
    test.skip(!isDesktop(page), 'the volume slider is desktop only');
    await openLibrary(page);
    const sent = [];
    await page.route('**/api/player/volume', route => {
      sent.push(route.request().postDataJSON());
      return route.fulfill({ status: 200, contentType: 'application/json', body: '{}' });
    });
    await page.locator('#np-volume-wrap').hover();
    for (let i = 0; i < 3; i++) await page.mouse.wheel(0, -100);  // one notch up: 1 step
    await expect(page.locator('#volume-osd')).toHaveClass(/show/);
    await expect(page.locator('#volume-osd-value')).toHaveText('35');
    await expect(page.locator('#np-volume')).toHaveValue('35');
    await expect.poll(() => sent.at(-1)?.volume).toBe(35);
    await page.mouse.wheel(0, 100);
    await expect(page.locator('#volume-osd-value')).toHaveText('34');
    await expect(page.locator('#volume-osd-limit')).toHaveText('max 50');
    await expect(page.locator('#volume-osd')).toHaveScreenshot('volume-osd.png', { animations: 'disabled' });
    await expect(page.locator('#volume-osd')).not.toHaveClass(/show/, { timeout: 3000 });  // fades out on its own
  });

  test('one notch of the wheel is one step of volume, whatever the mouse sends for it', async ({ page }) => {
    await openLibrary(page);
    /** The volume's change for a row of events: [px, ms since the one before, in lines]. */
    const turn = events => page.evaluate(list => {
      const w = { px: 0 };
      let at = 1000, steps = 0;
      for (const [delta, after, lines] of list) { at += after; steps += wheelStep(w, delta, !!lines, at); }
      return steps;
    }, events);
    const notch = size => [[-size, 200], ...Array(7).fill([-size, 12])];  // smooth scrolling: a row of small events
    expect(await turn([[-100, 0]]), 'Chrome on Windows').toBe(1);
    expect(await turn([[-150, 0]]), 'a larger one').toBe(1);
    expect(await turn([[-480, 0]]), 'made longer by the system').toBe(1);
    expect(await turn([[-4.000244140625, 0]]), 'a slow notch on a Mac').toBe(1);
    expect(await turn([[-3, 0, true]]), 'in lines: Firefox').toBe(1);
    expect(await turn(notch(15))).toBe(1);
    expect(await turn([...notch(15), ...notch(15), ...notch(15)])).toBe(3);
    expect(await turn(Array(5).fill([-120, 25])), 'turned fast').toBe(5);
    expect(await turn([[-100, 0], [-100, 150], [100, 150]]), 'up, up, down').toBe(1);
    expect(await turn([[-15, 0], [15, 10]]), 'turned back at once').toBe(0);
    expect(await turn(Array(60).fill([-10, 16])), 'a swipe of 600 px on a trackpad').toBe(5);
    expect(await turn([[-1, 0], [1, 300], [-1, 300]]), 'a finger resting on a trackpad').toBe(0);
  });

  test('volume limit: the wheel stops at the device maximum', async ({ page }) => {
    test.skip(!isDesktop(page), 'the volume slider is desktop only');
    await openLibrary(page, { player: { volume: 46 } });
    const sent = [];
    await page.route('**/api/player/volume', route => {
      sent.push(route.request().postDataJSON());
      return route.fulfill({ status: 200, contentType: 'application/json', body: '{}' });
    });
    await expect(page.locator('#np-volume')).toHaveAttribute('max', '50');
    await page.locator('#np-volume-wrap').hover();
    for (let i = 0; i < 5; i++) await page.mouse.wheel(0, -100);
    await expect(page.locator('#volume-osd-value')).toHaveText('50');
    await expect.poll(() => sent.at(-1)?.volume).toBe(50);
  });

  test('no volume control on the device: no slider', async ({ page }) => {
    test.skip(!isDesktop(page), 'the volume slider is desktop only');
    await openLibrary(page, { player: { volume: null, can_volume: false } });
    await expect(page.locator('#np-volume-wrap')).toBeHidden();
  });

  test('device connected: shown in green', async ({ page }) => {
    await openLibrary(page);
    await expect(page.locator('#renderer-btn')).toHaveClass(/connected/);
    await expect(page.locator('#renderer-btn')).toHaveCSS('color', 'rgb(74, 222, 128)');
  });

  test('device not answering: muted, no volume control', async ({ page }) => {
    await openLibrary(page, { player: { connected: false, can_volume: false, playing: false, transport: 'STOPPED' } });
    await expect(page.locator('#renderer-btn')).toHaveClass(/offline/);
    await expect(page.locator('#renderer-btn')).toHaveAttribute('title', /not answering/);
    await expect(page.locator('#np-volume-wrap')).toBeHidden();
    await expect(page.locator('header')).toHaveScreenshot('header-device-offline.png');
  });

  test('device in standby: muted, no volume control', async ({ page }) => {
    await openLibrary(page, { player: { connected: false, standby: true, can_volume: false, playing: false, transport: 'PAUSED_PLAYBACK' } });
    await expect(page.locator('#renderer-btn')).toHaveClass(/offline/);
    await expect(page.locator('#renderer-btn')).toHaveAttribute('title', /in standby/);
    await expect(page.locator('#np-volume-wrap')).toBeHidden();
  });

  test('up next', async ({ page }) => {
    await openLibrary(page);
    await page.locator('#np-queue').click();
    await expect(page.locator('#queue-list')).toContainText('Up next');
    await expect(page.locator('#np-queue')).toHaveAttribute('aria-expanded', 'true');
    await expect(page).toHaveScreenshot('queue.png');
    await page.keyboard.press('Escape');
    await expect(page.locator('#queue-drawer')).toBeHidden();
  });

  test('history: the past half of the timeline', async ({ page }) => {
    await openLibrary(page);
    await page.locator('#np-queue').click();
    await page.locator('#drawer-tab-history').click();
    await expect(page.locator('#history-list')).toContainText('Yesterday');
    await expect(page.locator('#history-list')).toContainText('stopped at 2:13');
    await expect(page.locator('#history-list .history-resume')).toHaveCount(1);
    await expect(page.locator('#queue-more')).toBeHidden();
    await page.mouse.move(0, 0);  // the drawer slid in under the pointer: no other tab lit
    await expect(page).toHaveScreenshot('history.png');
  });

  test('incognito: lit in the top bar, said in the history', async ({ page }) => {
    await openLibrary(page, { player: { incognito: true } });
    await expect(page.locator('#incognito-btn')).toHaveAttribute('aria-pressed', 'true');
    await page.locator('#np-queue').click();
    await page.locator('#drawer-tab-history').click();
    await expect(page.locator('#history-list')).toContainText('Incognito is on');
    await page.mouse.move(0, 0);  // the drawer slid in under the pointer: no other tab lit
    await expect(page).toHaveScreenshot('incognito.png');
  });
});

test('a script that got into the page as text is not run, and a button of ours still does what it says', async ({ page }) => {
  await openLibrary(page);
  await page.evaluate(() => {
    window.ran = [];
    document.getElementById('library-grid').insertAdjacentHTML('beforebegin', `<div id="smuggled"><img src="/nothing.jpg" onerror="ran.push('error')"><b onclick="ran.push('click')">x</b>
      <i data-on-click="ran.push(1)">y</i><i data-on-click="fetch('/api/status')">z</i></div>`);
    const s = document.createElement('script');
    s.textContent = "ran.push('script')";
    document.body.append(s);
  });
  const said = [];
  page.on('pageerror', e => said.push(e.message));
  for (const tag of ['b', 'i >> nth=0', 'i >> nth=1']) await page.locator(`#smuggled ${tag}`).click();
  await expect.poll(() => said).toEqual(['ran.push is not one of the page\'s acts', "fetch is not one of the page's acts"]);
  expect(await page.evaluate(() => ran)).toEqual([]);
  await page.evaluate(() => { document.getElementById('smuggled').remove(); window.__actsMet.clear(); });  // what the end of each test would find
  await page.locator('[data-on-click="openRendererPicker()"]:visible').first().click();
  await expect(page.locator('#renderer-modal')).toBeVisible();
});

test.describe('Nothing cut, covered or in a colour of the browser', () => {
  test('the keyboard is seen in the theme\'s own colour', async ({ page }) => {
    await openLibrary(page, { status: { theme: 'wax' } });
    await page.goto('/#album/3');
    const frame = l => l.evaluate(e => { const s = getComputedStyle(e); return [s.outlineStyle, s.outlineColor === `rgb(${getComputedStyle(document.documentElement).getPropertyValue('--wx-primary').trim().split(/\s+/).join(', ')})`]; });
    const back = page.locator('.album-back');
    await expect(back).toBeVisible();
    await page.keyboard.press('Tab');
    await back.focus();
    expect(await frame(back)).toEqual(['solid', true]);
    await page.evaluate(() => openQueue());
    await page.locator('#drawer-tab-queue').focus();
    expect(await frame(page.locator('#drawer-tab-queue'))).toEqual(['solid', true]);
  });

  const box = (page, sel) => page.locator(sel).first().boundingBox();

  test('with larger text the player stays above the tabs of a phone', async ({ page }) => {
    test.skip(isDesktop(page), 'the tabs are on a phone');
    await openLibrary(page);
    for (const size of ['small', 'default', 'large', 'larger']) {
      await page.evaluate(s => WaxDesign.setTextSize(s), size);
      await page.waitForTimeout(100);
      const bar = await box(page, '#now-playing'), icon = await box(page, '#bottom-nav i'), nav = await box(page, '#bottom-nav');
      expect(bar.y + bar.height, `${size}: above the icons`).toBeLessThanOrEqual(icon.y);
      expect(bar.y + bar.height, `${size}: no gap`).toBeGreaterThanOrEqual(nav.y);
    }
  });

  const FRIENDS = [
    { number: 1, name: 'Lea', letter: 'L', color: 'straw', added: 2, waiting: 1 }, { number: 2, name: 'Tom', letter: 'T', color: 'sky', added: 2, waiting: 1 },
    { number: 3, name: 'Mia', letter: 'M', color: 'rose', added: 0, waiting: 0 },
  ];
  const TURNS = q => ({ ...q, items: q.items.map((it, i) => ({ ...it, ...({ 2: { guest: 1 }, 3: { guest: 2 }, 5: { guest: 1 }, 7: { guest: 2 } }[i] || {}) })) });
  const RUNS = { running: true, address: `https://music.example.com/jam#${'Zx9_'.repeat(10)}abc`, code_seconds: 840, guests: FRIENDS };

  test('a jam: one tap on the friends in Up next, and the code is there', async ({ page }) => {
    await openLibrary(page, { jam: true });
    await page.evaluate(() => { localStorage.setItem('wp.drawerTab', 'queue'); openQueue(); });
    const start = page.getByRole('button', { name: 'Start a jam' });
    await expect(start).toBeVisible();
    await expect(page.locator('#jam-line')).toBeHidden();
    await expect(page).toHaveScreenshot('jam-start.png');
    await start.click();
    await expect(page.locator('#jam-modal h3')).toHaveText('Your jam');
    await expect(page.locator('#jam-code svg')).toBeVisible();
    await expect(page.locator('#jam-minutes')).toHaveText('New guests for 14 more minutes');
    await page.keyboard.press('Escape');
    await expect(page.locator('#jam-line')).toContainText('only you');
    await expect(start).toBeHidden();
  });

  test('the head of Up next has room for its tabs and the friends, in every theme and on a small phone', async ({ page }) => {
    if (!isDesktop(page)) await page.setViewportSize({ width: 320, height: 640 });
    await openLibrary(page, { jam: true });
    await page.evaluate(() => { localStorage.setItem('wp.drawerTab', 'queue'); openQueue(); });
    await expect(page.locator('#jam-start')).toBeVisible();
    for (const theme of await page.evaluate(() => WaxDesign.themes.map(t => t.id))) {
      await page.evaluate(t => WaxDesign.apply(t), theme);
      await page.evaluate(() => document.fonts.ready);
      const [tabs, start, close, drawer] = await page.evaluate(() => ['#drawer-tab-queue', '#jam-start', '.drawer-head .detail-overlay-btn', '#queue-drawer'].map(s => document.querySelector(s)).map(e => e.getBoundingClientRect()));
      expect(tabs.right, theme).toBeLessThanOrEqual(start.left);
      expect(start.right, theme).toBeLessThanOrEqual(close.left);
      expect(close.right, theme).toBeLessThanOrEqual(drawer.right);
    }
  });

  test('a jam runs: who is in it, whose song each one is, and only the songs of the house move', async ({ page }) => {
    await openLibrary(page, { jam: RUNS, queue: TURNS });
    await page.evaluate(() => { localStorage.setItem('wp.drawerTab', 'queue'); openQueue(); });
    await expect(page.locator('#jam-line')).toContainText('Jam · 4 people');
    const rows = page.locator('#queue-list .queue-row');
    await expect(rows.nth(1).locator('.person')).toHaveText('L');
    await expect(rows.nth(1)).toContainText('Added by Lea');
    await expect(rows.nth(1).getByTitle('Move up')).toHaveCount(0);
    await expect(rows.nth(1).getByTitle('Remove')).toHaveCount(1);
    await expect(rows.nth(3).locator('.person')).toHaveText('S');
    await expect(rows.nth(3).getByTitle('Move up')).toBeDisabled();  // the first that waits of the house
    await expect(rows.nth(3).getByTitle('Move down')).toBeEnabled();
    await expect(rows.nth(5).getByTitle('Move down')).toBeDisabled();  // the last of the house, a guest's behind it
    await expect(page).toHaveScreenshot('jam-up-next.png');
  });

  test('a jam runs: every page says so at the button of Up next, and repeat and shuffle rest', async ({ page }) => {
    await openLibrary(page, { jam: RUNS, queue: TURNS });
    const button = page.locator('#np-queue');
    await expect(button.locator('.jam-badge')).toHaveText('4');
    await expect(button).toHaveAccessibleName('Up next, a jam with 4 people');
    await expect(button).toHaveAttribute('title', 'Up next, a jam with 4 people');
    for (const id of ['np-shuffle', 'np-repeat', 'npf-shuffle', 'npf-repeat']) await expect(page.locator(`#${id}`)).toBeDisabled();
    await expect(page).toHaveScreenshot('jam-badge.png');
  });

  test('your jam: the window, a new name, somebody removed, the end', async ({ page }) => {
    await openLibrary(page, { jam: RUNS, queue: TURNS });
    const said = [];
    page.on('dialog', d => { said.push(d.message()); d.accept(); });
    await page.evaluate(() => { localStorage.setItem('wp.drawerTab', 'queue'); openQueue(); });
    await page.locator('#jam-line').click();
    await expect(page.locator('#jam-people li')).toHaveCount(4);
    await expect(page).toHaveScreenshot('jam-window.png');
    await page.locator('#jam-modal .jam-end').scrollIntoViewIfNeeded();
    await expect(page).toHaveScreenshot('jam-window-end.png');
    await page.getByRole('button', { name: 'Change the name' }).click();
    await page.locator('#jam-name').fill('Kim');
    await page.keyboard.press('Enter');
    await expect(page.locator('#jam-called')).toContainText("Friends see: Kim's jam");
    await page.getByRole('button', { name: 'Change the name' }).click();
    await page.keyboard.press('Escape');
    await expect(page.locator('#jam-called')).toContainText("Friends see: Kim's jam");
    await page.getByRole('button', { name: 'Remove Lea' }).click();
    await expect(page.locator('#jam-people li')).toHaveCount(3);
    await expect(page.locator('#jam-code svg')).toHaveCount(0);
    await expect(page.locator('#jam-minutes')).toHaveText('Nobody new can join now. Who is in stays in.');
    await expect(page).toHaveScreenshot('jam-door-closed.png');
    await page.getByRole('button', { name: 'Show a new code' }).click();
    await expect(page.locator('#jam-code svg')).toBeVisible();
    await page.getByRole('button', { name: 'End the jam' }).click();
    await expect(page.locator('#jam-modal')).toBeHidden();
    await expect(page.locator('#jam-line')).toBeHidden();
    expect(said.map(x => x.split('?')[0])).toEqual(['Remove Lea', 'End the jam']);
  });

  test('your jam is switched off elsewhere: its window goes, also while a name is typed', async ({ page }) => {
    await openLibrary(page, { jam: RUNS });
    await page.evaluate(() => { localStorage.setItem('wp.drawerTab', 'queue'); openQueue(); });
    await expect(page.locator('#queue-list .person').first()).toBeAttached();
    await page.locator('#jam-line').click();
    await page.getByRole('button', { name: 'Change the name' }).click();
    await page.locator('#jam-name').fill('Kim');
    await page.route('**/api/jam**', r => r.fulfill({ status: 404, contentType: 'application/json', body: '{"error":"off"}' }));
    await page.evaluate(() => { Jam.seen(''); Jam.rename(); return Jam.named(); });
    await expect(page.locator('#jam-modal')).toBeHidden();
    await expect(page.locator('#toast-container')).toContainText('The jam is over');
    await expect(page.locator('#queue-list .person, .jam-badge')).toHaveCount(0);
  });

  test('a jam: two taps start one, and the focus stays where one is', async ({ page }) => {
    const sent = [];
    page.on('request', r => { if (r.url().endsWith('/api/jam/start')) sent.push(1); });
    await openLibrary(page, { jam: true });
    await page.evaluate(() => { localStorage.setItem('wp.drawerTab', 'queue'); openQueue(); });
    await expect(page.locator('#jam-start')).toBeVisible();
    await page.evaluate(() => { Jam.start(); Jam.start(); });
    await expect(page.locator('#jam-modal')).toBeVisible();
    expect(sent.length).toBe(1);
    await page.getByRole('button', { name: 'Change the name' }).click();
    await page.keyboard.press('Escape');
    await expect(page.getByRole('button', { name: 'Change the name' })).toBeFocused();
    await page.keyboard.press('Escape');
    await expect(page.locator('#jam-line')).toBeFocused();
  });

  test('two people at home: a song of the other one is theirs, and a jam of theirs is not said to be yours', async ({ page }) => {
    const people = [{ id: 'main', name: 'Ann', color: 'sand' }, { id: 'kim', name: 'Kim', color: 'coral' }];
    const queue = q => ({ ...q, items: q.items.map((it, i) => ({ ...it, by: i === 2 ? 'main' : 'kim' })) });
    await openLibrary(page, { jam: { ...RUNS, by: 'kim', name: 'Kim', letter: 'K' }, queue, people });
    await page.evaluate(() => { localStorage.setItem('wp.drawerTab', 'queue'); openQueue(); });
    const rows = page.locator('#queue-list .queue-row');
    await expect(rows.nth(1)).toContainText('Added by Ann');
    await expect(rows.nth(2)).toContainText('Added by Kim');
    await expect(rows.nth(2).locator('.person')).toHaveAttribute('data-person', 'host');
    await page.locator('#jam-line').click();
    await expect(page.locator('#jam-people li').first()).toContainText('Kim');
    await expect(page.locator('#jam-people')).not.toContainText('You');
  });

  test('a name in a jam is text, and turns nothing around it', async ({ page }) => {
    const odd = [{ ...FRIENDS[0], name: '" onx="1<img src=x>\u05d0\u05d1', letter: '<img src=x>' }, { ...FRIENDS[1], name: '\ufdfd'.repeat(20), letter: '\ufdfd' }];
    await openLibrary(page, { jam: { ...RUNS, name: '"><b>x', guests: odd }, queue: TURNS });
    await page.evaluate(() => { localStorage.setItem('wp.drawerTab', 'queue'); openQueue(); });
    await page.locator('#jam-line').click();
    await expect(page.locator('#jam-people li')).toHaveCount(3);
    await expect(page.locator('#jam-people img, #jam-called b, #queue-list .person img, #jam-line img, [onx]')).toHaveCount(0);
    await expect(page.locator('#jam-people button').first()).toHaveAttribute('aria-label', `Remove ${odd[0].name}`);
    expect(await page.locator('#jam-people .jam-name, #jam-called .jam-name, #queue-list .jam-name').evaluateAll(l => l.length > 3 && l.every(e => e.tagName === 'BDI'))).toBe(true);
    expect(await page.locator('#jam-people li').evaluateAll(l => l.every(e => e.scrollWidth <= e.clientWidth + 1))).toBe(true);
  });

  test('a jam on another device is said here too, and without the switch there is nothing of it', async ({ page }) => {
    await openLibrary(page, { jam: { ...RUNS, player: { udn: 'uuid:other', name: 'Kitchen' } }, queue: TURNS });
    await page.evaluate(() => { localStorage.setItem('wp.drawerTab', 'queue'); openQueue(); });
    await expect(page.locator('#jam-line')).toContainText('Jam on Kitchen · 4 people');
    await page.evaluate(() => _loadQueue(true));
    await expect(page.locator('#queue-list .queue-row').nth(1).getByTitle('Move down')).toHaveCount(1);
    await expect(page.locator('#np-queue .jam-badge')).toHaveText('4');
    await expect(page.locator('#npf-shuffle')).toBeEnabled();  // the turns are taken elsewhere
    await expect(page.locator('#queue-list .person')).toHaveCount(0);
    const other = await page.context().newPage(), asked = [];
    other.on('request', r => { if (r.url().includes('/api/jam')) asked.push(r.url()); });
    await openLibrary(other);
    await other.evaluate(() => { localStorage.setItem('wp.drawerTab', 'queue'); openQueue(); });
    await expect(other.locator('.queue-row').first()).toBeVisible();
    await expect(other.locator('#jam-line, #jam-start')).toHaveCount(2);
    await expect(other.locator('#jam-start')).toBeHidden();
    expect(asked).toEqual([]);
    await other.goto('/#settings/experimental');
    await expect(other.locator('#settings-podcasts')).toBeVisible();
    await expect(other.locator('#settings-jam')).toBeHidden();
    await other.close();
  });

  test('Settings: a jam with friends needs Wax Everywhere, and its switch says so', async ({ page }, info) => {
    const sent = [];
    await mockApi(page, { jamOff: 'Turn on Wax Everywhere first.' });
    page.on('request', r => { if (r.method() === 'POST' && r.url().includes('/settings/')) sent.push(r.url()); });
    await page.goto('/#settings/experimental');
    const box = page.locator('#settings-jam'), input = box.locator('input'), bubble = page.locator('#why-say');
    await expect(input).toBeDisabled();
    await expect(bubble).not.toHaveClass(/on/);
    await input.click({ force: true });  // a finger or the mouse: the reason, and nothing else
    await expect(bubble).toHaveClass(/on/);
    await expect(bubble).toHaveText('Turn on Wax Everywhere first.');
    await expect(input).not.toBeChecked();
    await expect(bubble).toBeInViewport({ ratio: 1 });
    await page.mouse.move(0, 0);
    await expect(page).toHaveScreenshot('locked-says-why.png');
    await page.keyboard.press('Escape');
    await expect(bubble).not.toHaveClass(/on/);
    await box.locator('label').click({ position: { x: 20, y: 10 }, force: true });  // its name belongs to it
    await expect(bubble).toHaveClass(/on/);
    await page.mouse.click(6, 300);  // somewhere else
    await expect(bubble).not.toHaveClass(/on/);
    await input.focus();
    await expect(bubble).toHaveClass(/on/);
    await expect(input).toHaveAttribute('aria-description', 'Turn on Wax Everywhere first.');
    await page.keyboard.press('Space');
    await expect(input).not.toBeChecked();
    if (info.project.name === 'desktop') {
      await page.mouse.click(6, 300);
      await input.hover({ force: true });
      await expect(bubble).toHaveClass(/on/);
      await page.mouse.move(0, 0);
      await expect(bubble).not.toHaveClass(/on/);
    }
    expect(sent).toEqual([]);
    await box.getByRole('link', { name: 'Wax Everywhere' }).click();
    await expect(page).toHaveURL(/#settings\/outside$/);
  });

  test('why a button is locked is seen above its dialog, and goes when the keyboard goes on', async ({ page }) => {
    await openLibrary(page, { live: true });
    await page.locator('#browse-tabs [data-mode="playlists"]').click();
    const names = async name => {
      await expect(page).toHaveURL(/#library\/playlists$/);
      await expect(page.locator('#browse-body [data-playlist]').first()).toBeVisible();
      await page.waitForLoadState('networkidle');
      await page.evaluate(() => { Playlists.make(); });
      await expect(page.locator('#playlist-name')).toHaveClass(/active/);
      const save = page.locator('#playlist-name-save'), bubble = page.locator('#why-say');
      await page.locator('#playlist-name-field').fill('');
      await save.click({ force: true });
      await expect(bubble).toHaveText('Type a name first.');
      expect(await bubble.evaluate(b => {  // nothing lies over it
        b.style.pointerEvents = 'auto';
        const r = b.getBoundingClientRect(), top = document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2);
        b.style.pointerEvents = '';
        return top === b;
      })).toBe(true);
      await page.locator('#playlist-name-field').focus();
      await expect(bubble).not.toHaveClass(/on/);
      await page.keyboard.press('Enter');  // the form's button is locked: nothing is sent
      await expect(bubble).toHaveClass(/on/);
      await page.locator('#playlist-name-field').fill(name);
      await expect(bubble).not.toHaveClass(/on/);
      await save.click();
      await expect(page.locator('#playlist-name')).not.toHaveClass(/active/);
    };
    await names('For the harbour');
    await expect(page).toHaveURL(/#playlist\//);  // it opens
    await page.goto('/#library/playlists');
    await names('For the night');  // the same button once more
  });

  test('Up next: the length of a track is whole, whatever its names', async ({ page }) => {
    await openLibrary(page);
    await page.evaluate(() => openQueue());
    const length = page.locator('.queue-row').nth(1).getByText('4:22', { exact: true });
    await expect(length).toBeVisible();
    expect(await length.evaluate(e => e.scrollWidth <= e.clientWidth + 1 && getComputedStyle(e).textOverflow !== 'ellipsis')).toBe(true);
  });

  test("an artist's name has the whole line on a phone", async ({ page }) => {
    await mockApi(page);
    await page.goto('/#library/artists/the%20quiet%20harbour');
    const name = page.locator('#browse-body h2');
    await expect(name).toHaveText('The Quiet Harbour');
    expect(await name.evaluate(e => e.scrollWidth <= e.clientWidth)).toBe(true);
  });

  test('a tick has the ink of the theme on its colour, in every theme', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#settings/backup');
    await expect(page.locator('#backup-on')).toBeChecked();
    for (const id of await page.evaluate(() => WaxDesign.themes.map(t => t.id))) {
      const got = await page.evaluate(t => {
        WaxDesign.apply(t);
        const of = name => `rgb(${getComputedStyle(document.documentElement).getPropertyValue(name).trim().split(/\s+/).join(', ')})`;
        const box = document.getElementById('backup-on');
        return { box: getComputedStyle(box).backgroundColor === of('--wx-primary'), tick: getComputedStyle(box, '::before').backgroundColor === of('--wx-on-primary') };
      }, id);
      expect(got, id).toEqual({ box: true, tick: true });
    }
  });

  test('a field in use has the colour of the theme', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#settings/backup');
    const dir = page.locator('#backup-dir');
    await dir.focus();
    const got = await page.evaluate(() => {
      const mix = `rgb(${getComputedStyle(document.documentElement).getPropertyValue('--wx-primary').trim().split(/\s+/).join(', ')})`;
      const look = id => getComputedStyle(document.getElementById(id));
      return { mix, border: look('backup-dir').borderTopColor, ring: look('backup-dir').boxShadow };
    });
    expect(got.border).toBe(got.mix);
    expect(got.ring).toContain(got.mix);
  });

  test('with the large meters the buttons stay in their column', async ({ page }) => {
    test.skip(!isDesktop(page), 'two columns');
    await page.addInitScript(() => localStorage.setItem('wp.npStage', 'meters'));
    await mockApi(page);
    for (const [width, height] of [[1024, 768], [1280, 800], [1920, 1080]]) {
      await page.setViewportSize({ width, height });
      await page.goto('/?now');
      await landed(page);
      const column = await box(page, '#npf-seek'), first = await box(page, '.npf-transport > :first-child'), last = await box(page, '.npf-transport > :last-child');
      expect(first.x, `${width}: left`).toBeGreaterThanOrEqual(column.x - 1);
      expect(last.x + last.width, `${width}: right`).toBeLessThanOrEqual(column.x + column.width + 1);
    }
  });
});

test.describe('Now Playing screen', () => {
  test('the theme Wax: a plain player', async ({ page }) => {
    await openLibrary(page, { status: { theme: 'wax' } });
    await page.evaluate(() => NowPlaying.openScreen());
    await landed(page);
    expect(await page.evaluate(() => ['#np-full', '#now-playing'].flatMap(s => ['', '::before'].map(p => getComputedStyle(document.querySelector(s), p).backgroundImage))))
      .toEqual(['none', 'none', 'none', 'none']);
  });

  /** Lit pixels of a canvas: the meter is drawn. */
  const lit = canvas => canvas.evaluate(c => {
    if (!c.width || !c.height) return 0;  // not laid out yet
    const d = c.getContext('2d').getImageData(0, 0, c.width, c.height).data;
    let n = 0;
    for (let i = 3; i < d.length; i += 4) if (d[i] > 100) n++;
    return n;
  });

  async function openScreen(page, opts = {}) {
    await openLibrary(page, opts);
    await page.locator('#np-title').click();  // the title opens it on every screen (the expand button is not on phones)
    await expect(page).toHaveURL(/#now$/);
    await landed(page);
    await expect(page.locator('#npf-facts')).toHaveText('2019 · FLAC 16/44.1 · Ambient · levelled \u22123.5 dB');  // the album gain applied
    await expect(page.locator('#npf-seek')).toHaveClass(/wave/);  // the waveform is in: the layout is final
  }

  test('cover, meters and big buttons', async ({ page }) => {
    await openScreen(page);
    await expect(page.locator('#npf-seek')).toHaveClass(/wave/);  // the seek bar is the track's waveform
    await expect.poll(() => lit(page.locator('#npf-wave'))).toBeGreaterThan(500);
    await expect(page.locator('#npf-title')).toHaveText(await page.locator('#np-title').textContent());
    await expect(page.locator('#now-playing')).toBeHidden();  // the bar steps aside
    const art = await page.locator('#npf-art').boundingBox();
    const wave = await page.locator('#npf-seek').boundingBox();
    expect(Math.abs(wave.x - art.x)).toBeLessThan(2);
    expect(wave.y).toBeGreaterThan(art.y + art.height);
    if (isDesktop(page)) {  // two columns: the waveform under both, the title level with the cover's top, the volume in the top bar
      const title = await page.locator('#npf-title').boundingBox(), panel = await page.locator('.npf-panel').boundingBox();
      const volume = await page.locator('#npf-volume').boundingBox(), meters = await page.locator('#npf-stage-btn').boundingBox();
      expect(Math.abs(title.y - art.y), 'title top').toBeLessThan(8);
      expect(Math.abs(wave.x + wave.width - panel.x - panel.width), 'as wide as both').toBeLessThan(2);
      expect(wave.height).toBe(80);
      expect(Math.abs(volume.y + volume.height / 2 - meters.y - meters.height / 2), 'level with the sign of the VU meters').toBeLessThan(2);
      expect(volume.x + volume.width).toBeLessThan(meters.x);
    } else expect(Math.abs(wave.width - art.width), 'as wide as the cover').toBeLessThan(2);
    if (isDesktop(page)) {
      await expect.poll(() => lit(page.locator('.npf-meter').first())).toBeGreaterThan(1000);
    } else {  // a phone: no room for the small meters (the big meters button)
      await expect(page.locator('#npf-meters')).toBeHidden();
    }
    await expect(page.locator('#npf-art')).not.toHaveClass(/show-details/);  // the cover first
    await expect(page).toHaveScreenshot('now-playing.png');
  });

  test('the levels are asked for again when the server had too much to do, and then no more', async ({ page }) => {
    await openLibrary(page);
    let asked = 0;
    await page.route('**/api/tracks/*/meters', route => (++asked === 1 ? route.fulfill({ status: 503, json: { error: 'too much at once' } }) : route.fallback()));
    await page.locator('#np-title').click();
    await expect.poll(() => asked).toBe(2);
    await page.waitForTimeout(2300);
    expect(asked).toBe(2);
  });

  test('a lost answer about the levels is asked for again', async ({ page }) => {
    await openLibrary(page);
    let asked = 0;
    await page.route('**/api/tracks/*/meters', route => (++asked === 1 ? route.abort() : route.fallback()));
    await page.locator('#np-title').click();
    await expect.poll(() => asked).toBe(2);
  });

  test('a track without a waveform is asked about once', async ({ page }) => {
    let asked = 0;
    await mockApi(page);
    await page.route('**/api/tracks/*/waveform', route => { asked += 1; return route.fulfill({ status: 404, json: { error: 'not found' } }); });
    await page.goto('/#library');
    await expect.poll(() => asked).toBe(1);
    await page.waitForTimeout(200);
    await page.evaluate(() => { for (let i = 0; i < 5; i++) Waveform.update(playerState); });
    await page.waitForTimeout(200);
    expect(asked).toBe(1);
  });

  test('the waveform is drawn again only when its played part moves, not on every frame', async ({ page }) => {
    await openScreen(page);
    await page.mouse.move(0, 0);
    const draws = await page.evaluate(async () => {
      const ctx = document.getElementById('npf-wave').getContext('2d');
      let n = 0;
      const clear = ctx.clearRect.bind(ctx);
      ctx.clearRect = (...a) => { n++; return clear(...a); };
      await new Promise(r => setTimeout(r, 1500));
      delete ctx.clearRect;
      return n;
    });
    expect(draws).toBeGreaterThan(0);  // playing: the played part grows
    expect(draws).toBeLessThan(15);  // a few pixels a second, where 60 frames a second drew it 90 times
  });

  test('a tap on the cover: the album details in its place, scrolling inside it; the rest does not move', async ({ page }) => {
    await openScreen(page);
    const box = sel => page.locator(sel).boundingBox();
    const art = await box('#npf-art');
    const panel = await box('.npf-panel');
    await page.locator('#npf-cover').click();
    await expect(page.locator('#npf-art')).toHaveClass(/show-details/);
    const details = page.locator('#npf-details');
    await expect(details).toBeFocused();
    await expect(page.locator('#npf-d-title')).toHaveText('The Long Way Round');
    await expect(page.locator('#npf-d-track')).toHaveText('Track 2 of 6 · 3:41 · 3 plays');
    await expect(page.locator('#npf-d-about')).toContainText('second studio album');
    await expect(page.locator('#npf-art')).not.toHaveClass(/flipping/);  // turned over
    expect(await box('#npf-details')).toEqual(art);  // the cover's square, no larger
    expect(await box('.npf-panel')).toEqual(panel);  // the right column, the meters, the buttons: where they were
    expect(await details.evaluate(e => e.scrollHeight > e.clientHeight + 40)).toBe(true);  // more than the square holds
    await expect(details).toHaveClass(/more-below/);  // a fade where it goes on
    await page.mouse.move(0, 0);
    await expect(page).toHaveScreenshot('now-playing-details.png');
    await details.hover();
    await page.mouse.wheel(0, 300);  // the wheel scrolls the details (elsewhere it is the volume)
    await expect.poll(() => details.evaluate(e => e.scrollTop)).toBeGreaterThan(0);
    await expect(details).toHaveClass(/more-above/);
    await expect(page.locator('#npf-volume-value')).toHaveText('32');
    await page.locator('#npf-d-title').click();  // a tap on the text: the cover again
    await expect(page.locator('#npf-art')).not.toHaveClass(/show-details/);
    await expect(page.locator('#npf-cover')).toBeFocused();
    await page.keyboard.press('Enter');  // the keyboard: Enter on the cover, Escape back to it (the screen stays)
    await expect(page.locator('#npf-art')).toHaveClass(/show-details/);
    await page.keyboard.press('Escape');
    await expect(page.locator('#npf-art')).not.toHaveClass(/show-details/);
    await landed(page);
    await page.locator('#npf-cover').click();  // the side is remembered
    await page.reload();
    await page.locator('#np-title').click();  // the page opened with the player minimized
    await landed(page);
    await expect(page.locator('#npf-art')).toHaveClass(/show-details/);
  });

  test('big meters', async ({ page }) => {
    await openScreen(page);
    await page.locator('#npf-stage-btn').click();
    await expect(page.locator('#npf-art')).toBeHidden();
    await expect(page.locator('#npf-stage .npf-meter')).toHaveCount(2);
    await expect(page.locator('.npf-panel #npf-seek')).toHaveCount(1);  // the waveform back above the volume
    await page.locator('#npf-stage-btn').click();
    await expect(page.locator('#npf-stage #npf-seek')).toHaveCount(1);  // and under the cover again
    await page.locator('#npf-stage-btn').click();
    await expect.poll(() => lit(page.locator('#npf-stage .npf-meter').last())).toBeGreaterThan(1000);
    await expect(page).toHaveScreenshot('now-playing-meters.png');
  });

  test('the info button in the top bar: the details or the cover, from the big meters too', async ({ page }) => {
    await openScreen(page);
    const btn = page.locator('#npf-details-btn');
    await expect(btn).toHaveAttribute('aria-pressed', 'false');
    await btn.click();
    await expect(page.locator('#npf-art')).toHaveClass(/show-details/);
    await expect(btn).toHaveAttribute('aria-pressed', 'true');
    await expect(btn).toBeFocused();  // a toggle: the focus stays on it
    await btn.click();
    await expect(page.locator('#npf-art')).not.toHaveClass(/show-details/);
    await expect(btn).toHaveAttribute('aria-pressed', 'false');
    await page.locator('#npf-stage-btn').click();  // the big meters: the button brings the cover's place back, with the details
    await expect(page.locator('#npf-art')).toBeHidden();
    await btn.click();
    await expect(page.locator('#npf-art')).toBeVisible();
    await expect(page.locator('#npf-art')).toHaveClass(/show-details/);
    await expect(page.locator('#npf-stage-btn')).toHaveAttribute('aria-pressed', 'false');
    await expect(btn).toHaveAttribute('aria-pressed', 'true');
  });

  test('nothing playing: no details to show', async ({ page }) => {
    await mockApi(page, { player: { track: null, playing: false, queue_length: 0, has_next: false, has_previous: false } });
    await page.goto('/?now');
    await expect(page.locator('#npf-title')).toHaveText('Nothing playing');
    await expect(page.locator('#npf-details-btn')).toBeDisabled();
    await expect(page.locator('#npf-cover')).toBeDisabled();
    await expect(page.locator('#npf-art')).not.toHaveClass(/show-details/);
  });

  test('blue glow meters: a watts scale over the dB, in black glass', async ({ page }) => {
    const meters = { delay_ms: 0, power_w: 150, sensitivity: 100 };
    await openScreen(page, { player: { meters }, status: { theme: 'blue-glow' } });  // the app's theme gives the meters their face
    await page.locator('#npf-stage-btn').click();
    await expect(page.locator('#npf-meters')).toHaveClass(/face-blue/);
    await expect.poll(() => page.locator('#npf-stage .npf-meter').first().getAttribute('data-face')).toBe('blue');
    await expect.poll(() => lit(page.locator('#npf-stage .npf-meter').last())).toBeGreaterThan(1000);
    await page.mouse.move(0, 0);
    await expect(page.locator('#npf-meters')).toHaveScreenshot('meters-blue.png', { maxDiffPixels: 6000 });  // the needles move with the music
    await expect(page.locator('#np-full')).toHaveClass(/face-blue/);  // the whole screen in black glass, light blue controls
    await expect(page).toHaveScreenshot('now-playing-blue-meters.png', { maxDiffPixels: 12000 });
    await page.locator('#npf-stage-btn').click();  // back to the cover: its colours, faint, on the black
    await expect(page.locator('#npf-art')).toBeVisible();
    await page.mouse.move(0, 0);
    await expect(page).toHaveScreenshot('now-playing-blue.png', { maxDiffPixels: 12000 });
  });

  test('album info on the Album tab', async ({ page }) => {
    await openScreen(page);
    await page.evaluate(() => NowPlaying.openDrawer('album'));
    await expect(page.locator('#album-panel')).toBeVisible();
    await expect(page.locator('#album-panel .track-current .track-now')).toBeVisible();  // the playing track stands out
    await expect(page.locator('#drawer-album-info')).toContainText('About this album');
    await expect(page.locator('#drawer-tab-album')).toHaveClass(/active/);
    await expect(page).toHaveScreenshot('now-playing-album.png');
  });

  test('the artist leads to the artist page; Back returns to Now Playing, then to the page before', async ({ page }) => {
    await openScreen(page);
    const link = page.locator('#npf-artist a');
    await expect(link).toHaveText('The Quiet Harbour');
    if (isDesktop(page)) {
      await link.click();
    } else {
      const zone = await link.boundingBox();
      expect(zone.height, 'zone to touch').toBeGreaterThanOrEqual(36);
      await page.touchscreen.tap(zone.x + zone.width / 2, zone.y + zone.height / 2);
    }
    await expect(page.locator('#np-full')).toBeHidden();
    await expect(page.locator('#browse-body h2')).toHaveText('The Quiet Harbour');
    await expect(page.locator('#now-playing')).toBeVisible();
    await page.goBack();
    await expect(page).toHaveURL(/#now$/);
    await landed(page);
    await page.keyboard.press('Escape');
    await expect(page.locator('#np-full')).toBeHidden();
    await expect(page).toHaveURL(/#library$/);
  });

  test('the artist on the details side is a link too; a tap elsewhere there still shows the cover', async ({ page }) => {
    await openScreen(page);
    await page.locator('#npf-cover').click();
    await expect(page.locator('#npf-art')).toHaveClass(/show-details/);
    await page.locator('#npf-d-title').click();
    await expect(page.locator('#npf-art')).not.toHaveClass(/show-details/);
    await page.locator('#npf-cover').click();
    await page.locator('#npf-d-artist a').click();
    await expect(page.locator('#np-full')).toBeHidden();
    await expect(page.locator('#browse-body h2')).toHaveText('The Quiet Harbour');
  });

  const movement = page => page.evaluate(() => {  // what moves, by name: the sleeve turning, the screen rising
    window.moved = [];
    const real = Element.prototype.animate;
    Element.prototype.animate = function (...a) { window.moved.push(this.id); return real.apply(this, a); };
  });

  test('the cover turns over, the screen rises from the bar and goes back down; also when changed on the way', async ({ page }) => {
    await openLibrary(page);
    await movement(page);
    await page.locator('#np-title').click();
    await landed(page);
    expect((await page.locator('#np-full').boundingBox()).y).toBe(0);
    await page.locator('#npf-cover').click();
    await page.locator('#npf-details-btn').click();  // back before it is over
    await expect(page.locator('#npf-art')).not.toHaveClass(/flipping|show-details/);
    expect(await page.evaluate(() => window.moved)).toEqual(['np-full', 'npf-art', 'npf-art']);
    await page.evaluate(() => { NowPlaying.hide(); NowPlaying.show(); });  // up again on its way down
    await landed(page);
    await page.locator('#npf-play').click({ trial: true });
    await page.goBack();
    await expect(page.locator('#np-full')).toBeHidden();
    expect(await page.evaluate(() => document.getElementById('np-full').getAnimations().length)).toBe(0);
  });

  test('less movement asked for: the cover and the screen change at once', async ({ page }) => {
    await page.emulateMedia({ reducedMotion: 'reduce' });
    await openLibrary(page);
    await movement(page);
    await page.locator('#np-title').click();
    await page.locator('#npf-cover').click();
    await expect(page.locator('#npf-art')).toHaveClass(/show-details/);
    await page.goBack();
    await expect(page.locator('#np-full')).toBeHidden();
    expect(await page.evaluate(() => window.moved)).toEqual([]);
  });

  test('Up next is in the top bar: opens the drawer on its tab, and closes it', async ({ page }) => {
    await openScreen(page);
    await expect(page.locator('#np-full :is(.npf-info, .npf-actions) button[data-like]')).toHaveCount(1);  // the heart
    await expect(page.locator('#npf-volume button')).toHaveCount(2);  // quieter, louder: seen with the big meters
    await page.evaluate(() => setDrawerTab('history'));
    await page.locator('#npf-queue').click();
    await expect(page.locator('#drawer-tab-queue')).toHaveClass(/active/);
    await expect(page.locator('#npf-queue')).toHaveAttribute('aria-expanded', 'true');
    if (!isDesktop(page)) return;  // over the screen on a phone: its own close button
    await page.locator('#npf-queue').click();
    await expect(page.locator('body')).not.toHaveClass(/queue-open/);
  });

  test('shortcuts on the Now Playing screen: to the album; Escape closes the menu, not the screen', async ({ page }) => {
    await openScreen(page);
    const menu = page.locator('.pop-menu');
    await page.locator('#npf-shortcuts').click();
    await expect(menu.locator('.pop-name')).toHaveText(['Go to the album', 'Theme', 'Text size', 'Sleep timer', ...(isDesktop(page) ? [] : ['Full screen'])]);
    await page.keyboard.press('Escape');
    await expect(menu).toHaveCount(0);
    await expect(page.locator('#np-full')).toBeVisible();
    await page.locator('#npf-shortcuts').click();
    await menu.getByRole('menuitem', { name: 'Go to the album' }).click();
    await expect(page.locator('#np-full')).toBeHidden();
    await expect(page).toHaveURL(/#album\/1$/);
  });

  // what was open when wax-player was left does not come back with it
  const leave = (page, minutes) => page.evaluate(min => {
    const turn = hidden => { Object.defineProperty(document, 'hidden', { value: hidden, configurable: true }); document.dispatchEvent(new Event('visibilitychange')); };
    const now = Date.now;
    turn(true);
    Date.now = () => now() + min * 60000;
    turn(false);
    Date.now = now;
  }, minutes);

  test('opened again: the player is minimized, whatever was open', async ({ page }) => {
    await openLibrary(page);
    await page.locator('#np-queue').click();
    await expect(page.locator('body')).toHaveClass(/queue-open/);
    await page.evaluate(() => openNowPlaying());
    await landed(page);
    await page.reload();
    await expect(page.locator('#now-playing')).toBeVisible();
    await page.waitForLoadState('networkidle');
    await expect(page.locator('#np-full')).toBeHidden();
    await expect(page.locator('body')).not.toHaveClass(/queue-open/);
    await expect(page).toHaveURL(/#library$/);
    await page.goto('about:blank');
    await page.goto('/#now');  // the address the browser remembered
    await expect(page.locator('#now-playing')).toBeVisible();
    await page.waitForLoadState('networkidle');
    await expect(page.locator('#np-full')).toBeHidden();
  });

  test('come back to after a while: minimized too; after a moment, as it was left', async ({ page }) => {
    await openLibrary(page);
    await page.goto('/#stats');
    await page.evaluate(() => { openNowPlaying(); openQueue(); });
    await landed(page);
    await leave(page, 2);
    await page.waitForTimeout(300);
    await landed(page);
    await expect(page.locator('body')).toHaveClass(/queue-open/);
    await leave(page, 11);
    await expect(page.locator('#np-full')).toBeHidden();
    await expect(page.locator('body')).not.toHaveClass(/queue-open/);
    await expect(page).toHaveURL(/#stats$/);  // the page below it
  });

  test('a tablet on a stand, /?now: the Now Playing screen at every start, and it stays', async ({ page }) => {
    await mockApi(page);
    await page.goto('/?now');
    await landed(page);
    await page.reload();
    await landed(page);
    await leave(page, 60);
    await page.waitForTimeout(300);
    await landed(page);
  });

  test('opens from the address of a tablet on a stand, closes with Escape and Back', async ({ page }) => {
    await mockApi(page);
    await page.goto('/?now');
    await landed(page);
    await page.keyboard.press('Escape');
    await expect(page.locator('#np-full')).toBeHidden();
    await expect(page).toHaveURL(/#library$/);
    await page.locator('#np-title').click();
    await landed(page);
    await page.goBack();
    await expect(page.locator('#np-full')).toBeHidden();
  });

  test('volume with the mouse: the wheel anywhere, the slider; the needles follow the volume in dB', async ({ page }) => {
    const sent = [];
    await mockApi(page);
    await page.route('**/api/player/volume', route => {
      sent.push(route.request().postDataJSON().volume);
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(FAKE.player({ volume: sent.at(-1), volume_db: -10 + (sent.at(-1) - 32) / 2 })) });
    });
    await page.goto('/?now');
    await landed(page);
    await expect(page.locator('#npf-volume-value')).toHaveText('32');
    await expect(page.locator('#npf-volume-db')).toHaveText('-10 dB');
    await page.locator('#npf-title').hover();
    await page.mouse.wheel(0, -100);  // one notch up: 1 step
    await expect.poll(() => sent.at(-1)).toBe(33);
    await expect(page.locator('#npf-volume-value')).toHaveText('33');
    await expect(page.locator('#npf-volume-range')).toBeVisible();
    await page.locator('#npf-volume-range').fill('50');  // the device's limit is 50
    await expect.poll(() => sent.at(-1)).toBe(50);
  });

  test('the volume buttons with a finger: a tap is a click, a swipe from one is a swipe', async ({ page }) => {
    test.skip(isDesktop(page), 'a touch screen');
    const sent = [];
    await mockApi(page);
    await page.route('**/api/player/volume', route => {
      sent.push(route.request().postDataJSON().volume);
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(FAKE.player({ volume: sent.at(-1) })) });
    });
    await page.goto('/?now');
    await expect(page.locator('#npf-volume-value')).toHaveText('32');
    await expect(page.getByRole('button', { name: 'Louder' })).toBeHidden();  // under the cover: one sign, the slider, the number
    await page.locator('#npf-stage-btn').tap();
    await page.getByRole('button', { name: 'Louder' }).tap();
    await expect.poll(() => sent).toEqual([34]);  // once, not twice
    await page.getByRole('button', { name: 'Quieter' }).tap();
    await expect.poll(() => sent).toEqual([34, 32]);
    const b = await page.getByRole('button', { name: 'Louder' }).boundingBox();
    const touch = await finger(page);
    const [x, y] = [b.x + b.width / 2, b.y + b.height / 2];
    await touch.down(x, y);
    for (let i = 1; i <= 6; i++) await touch.move(x, y + i * 15, 60);
    await touch.up();
    await expect.poll(() => sent.at(-1), 'a swipe down from +: quieter').toBeLessThan(32);
    await page.waitForTimeout(300);
    expect(sent.at(-1), 'and no click at its end').toBeLessThan(32);
  });

  test('volume with a finger: a swipe by its direction and speed, a tap sets it there, held against updates', async ({ page }) => {
    test.skip(isDesktop(page), 'a touch screen (the phone project, at a tablet size)');
    const sent = [];
    await page.setViewportSize({ width: 1024, height: 768 });  // an iPad: the sliders show
    await mockApi(page);
    await page.route('**/api/player/volume', route => {
      sent.push(route.request().postDataJSON().volume);
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(FAKE.player({ volume: sent.at(-1) })) });
    });
    await page.goto('/#library');
    for (const sel of ['#np-volume', '#npf-volume-range']) {  // the player bar's, then the Now Playing screen's
      if (sel === '#npf-volume-range') {
        await page.evaluate(() => NowPlaying.openScreen());
        await landed(page);
      }
      const slider = page.locator(sel);
      await expect(slider).toBeVisible();
      const value = async () => Number(await slider.inputValue());
      /** A real finger (the browser's touch events): down on the slider at `at` of its width, `dx` px over `ms`, up;
       *  `during`: the device reports that volume before the finger lifts. Gives the value while still held. */
      const touch = await finger(page);
      const swipe = async (dx, ms, during = null, at = 0.5, steps = 6, dy = 0, from = slider, whileHeld = null) => {
        const r = await from.boundingBox();
        const y0 = r.y + r.height / 2;
        const x0 = from === slider ? r.x + r.width * at : r.x + r.width / 2;
        await touch.down(x0, y0);
        for (let i = 1; i <= steps; i++) await touch.move(x0 + (dx * i) / steps, y0 + (dy * i) / steps, ms / steps);
        if (whileHeld) await whileHeld();
        if (during !== null) await page.evaluate(v => _applyState({ ...playerState, volume: v }, playerState.zone), during);
        const held = await value();
        await touch.up();
        await expect.poll(() => page.evaluate(() => _volumeHeld)).toBe(false);
        return held;
      };
      await page.evaluate(() => setVolume(25));  // from the middle (the last slider ended at the limit)
      let start = await value();
      expect(start).toBe(25);
      await swipe(0, 120, null, 0.8);  // a tap at 80% of the slider
      expect(await value(), 'a tap: the volume where it was tapped').toBe(40);
      await swipe(0, 120, null, 0.5);
      expect(await value(), 'half way: half the slider (its end is the device limit, 50)').toBe(25);
      start = await value();
      const already = sent.length;
      await swipe(60, 600, null, 0.5, 6, 0, slider, () => expect.poll(() => sent.length - already, 'sent before the finger lifts').toBeGreaterThan(0));
      const slow = (await value()) - start;
      expect(slow, 'a slow swipe right: louder').toBeGreaterThan(0);
      let before = await value();
      await swipe(0, 600, null, 0.5, 6, -60);
      expect(await value(), 'a swipe up: louder').toBeGreaterThan(before);
      before = await value();
      await swipe(0, 600, null, 0.5, 6, 60);
      expect(await value(), 'down: quieter').toBeLessThan(before);
      before = await value();
      await swipe(60, 600, null, 0.5, 6, 0, page.locator(sel === '#np-volume' ? '#np-volume-wrap i' : '#npf-volume .npf-volume-sign'));
      expect(await value(), 'from the speaker icon beside the slider too').toBeGreaterThan(before);
      before = await value();
      await swipe(-60, 600);
      expect(await value(), 'left: quieter').toBeLessThan(before);
      await page.evaluate(() => setVolume(10));  // room to go up (the swipes above may have reached the limit)
      before = await value();
      await swipe(60, 40, null, 0.5, 2);  // a flick
      expect((await value()) - before, 'a fast swipe goes further than a slow one').toBeGreaterThan(slow);
      const held = await swipe(-20, 300, 3);
      expect(held, 'held: the update did not move it').toBeGreaterThan(3);
      await swipe(400, 40, null, 0.5, 2);
      expect(await value(), 'the device limit').toBeLessThanOrEqual(50);
      await expect.poll(() => sent.length).toBeGreaterThan(0);
      if (sel === '#npf-volume-range') await page.evaluate(() => NowPlaying.close());
    }
  });

  test('repeat and shuffle buttons: on the bar and Now Playing, lit when on, repeat cycles off, all, one', async ({ page }) => {
    const sent = [];
    await mockApi(page);
    let state = FAKE.player();
    // the page asks again after each press: the answer has what was pressed, or the button would go back
    await page.route(url => url.pathname === '/api/player', route => route.fulfill({ json: state }));
    await page.route('**/api/player/{repeat,shuffle}', route => {
      const body = route.request().postDataJSON();
      const cmd = new URL(route.request().url()).pathname.split('/').pop();
      sent.push([cmd, body]);
      state = { ...state, ...(cmd === 'repeat' ? { repeat: body.mode } : { shuffle: body.on }) };
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(state) });
    });
    await page.goto('/?now');
    await landed(page);
    const repeat = page.locator('#npf-repeat');
    const shuffle = page.locator('#npf-shuffle');
    await expect(repeat).toHaveAttribute('aria-pressed', 'false');
    await repeat.click();
    await expect.poll(() => sent.at(-1)).toEqual(['repeat', { mode: 'all' }]);
    await expect(repeat).toHaveAttribute('title', 'Repeat: the whole queue');
    await repeat.click();
    await expect.poll(() => sent.at(-1)).toEqual(['repeat', { mode: 'one' }]);
    await expect(repeat.locator('i')).toHaveClass(/bi-repeat-1/);
    await shuffle.click();
    await expect.poll(() => sent.at(-1)).toEqual(['shuffle', { on: true }]);
    await expect(shuffle).toHaveAttribute('aria-pressed', 'true');
    await page.mouse.move(0, 0);
    await expect(page.locator('.npf-transport')).toHaveScreenshot('transport-repeat-shuffle.png');
    if (isDesktop(page)) {  // the player bar has them too (a phone's bar has no room: the Now Playing screen has them)
      await page.evaluate(() => NowPlaying.close());
      await expect(page.locator('#np-repeat')).toHaveAttribute('aria-pressed', 'true');
      await expect(page.locator('#np-shuffle')).toHaveAttribute('aria-pressed', 'true');
      await page.locator('#np-repeat').click();
      await expect.poll(() => sent.at(-1)).toEqual(['repeat', { mode: 'off' }]);
    }
  });

  test('the component lab: an index, and the volume page with the app\'s own swipe on a pretend device, nothing sent', async ({ page }) => {
    test.skip(isDesktop(page), 'a touch screen');
    const requests = [];
    page.on('request', r => { if (r.url().includes('/api/')) requests.push(r.url()); });
    await page.goto('/static/lab/');
    await page.locator('a.lab-item', { hasText: 'Volume' }).click();
    await expect(page).toHaveURL(/\/static\/lab\/volume\.html$/);
    await page.waitForLoadState('load');  // its scripts listen now: a finger before that moves nothing
    await page.locator('#npf-volume').scrollIntoViewIfNeeded();  // under the lab's header
    const touch = await finger(page);
    const r = await page.locator('#npf-volume').boundingBox();  // the row
    const y = r.y + r.height / 2;
    const x = r.x + r.width / 2;
    await touch.down(x, y);
    for (let i = 1; i <= 5; i++) await touch.move(x, y - i * 12, 80);  // straight up
    await expect(page.locator('#lab-held')).toHaveText(/^held/);  // not "not held"
    await touch.up();
    await expect.poll(async () => Number(await page.locator('#lab-level').textContent())).toBeGreaterThan(25);
    await expect(page.locator('#lab-dir')).toHaveText('up: louder');
    await expect.poll(async () => Number(await page.locator('#lab-sent').textContent())).toBeGreaterThan(0);
    expect(requests, 'a pretend device: nothing reaches the server').toEqual([]);
  });

  test('nothing plays, or the device sleeps: the screen does not redraw itself without end', async ({ page }) => {
    await page.addInitScript(() => {
      localStorage.setItem('wp.npStage', 'meters');
      window.drawn = 0;
      const real = CanvasRenderingContext2D.prototype.clearRect;
      CanvasRenderingContext2D.prototype.clearRect = function (...a) { if (this.canvas.matches('.npf-meter')) window.drawn++; return real.apply(this, a); };
    });
    for (const player of [null, { playing: false, transport: 'PAUSED_PLAYBACK', connected: false }]) {
      await page.unrouteAll({ behavior: 'ignoreErrors' });
      await mockApi(page, { player });
      await page.goto('about:blank');
      await page.goto('/?now');
      await expect(page.locator('#np-full .npf-meter').first()).toBeVisible();
      await page.waitForTimeout(1500);  // the needles and the lamps come to rest
      const before = await page.evaluate(() => window.drawn);
      await page.waitForTimeout(1000);
      expect(await page.evaluate(() => window.drawn) - before, 'two meters, once or twice in a second: not 60 times').toBeLessThan(12);
    }
  });

  test('quiet listening: the meters show the music\'s own level, the volume plays no part', async ({ page }) => {
    await mockApi(page, { player: { volume: 12, volume_db: -40 } });  // turned well down
    await page.goto('/?now');
    await landed(page);
    if (!isDesktop(page)) await page.locator('#npf-stage-btn').click();  // a phone shows the meters in big mode
    const meter = page.locator('#np-full .npf-meter:visible').first();
    // the pretend track is about -16 dBFS RMS with beats: the needle swings around the middle of the dial (meter-scale.js)
    await expect.poll(async () => Number(await meter.getAttribute('data-travel'))).toBeGreaterThan(0.35);
    expect(Number(await meter.getAttribute('data-travel'))).toBeLessThan(0.75);  // not in the top quarter
    expect(await meter.getAttribute('data-range')).toBeNull();  // no range switch any more
    await expect(meter).toHaveScreenshot('meter-quiet-volume.png', { maxDiffPixels: 3000 });
  });

  test('a phone on its side: the cover in one half, the waveform and the controls in the other', async ({ page }) => {
    await page.setViewportSize({ width: 844, height: 390 });
    await openScreen(page);
    const box = await page.locator('#np-full').boundingBox();
    for (const sel of ['#npf-art', '#npf-seek', '#npf-pos', '#npf-play', '#npf-heart']) {
      const b = await page.locator(sel).boundingBox();
      expect(b.y + b.height, sel).toBeLessThanOrEqual(box.y + box.height + 1);
    }
    expect((await page.locator('#npf-art').boundingBox()).width).toBeGreaterThan(300);
    await expect(page).toHaveScreenshot('now-playing-sideways.png');
  });

  /** The blocks of the screen and what breaks the layout's rules: one spacing for every gap and the edges, the cover square,
   * nothing outside the screen, on two columns the title level with the cover's top and the volume with the waveform. */
  async function layoutIssues(page) {
    const m = await page.evaluate(() => {
      const np = document.getElementById('np-full').getBoundingClientRect();
      const body = document.querySelector('.npf-body');
      const shown = el => el && el.offsetParent !== null && el.getBoundingClientRect().height > 0;
      const blocks = {};
      for (const [k, s] of Object.entries({ top: '.npf-top', art: '#npf-art', big: '#npf-stage .npf-meters', scrub: '#npf-scrub', wave: '#npf-seek',
        info: '.npf-info', title: '#npf-title', meters: '#npf-meters-slot .npf-meters', transport: '.npf-transport', actions: '.npf-actions', panel: '.npf-panel',
        device: '#npf-device', volume: '#npf-volume' })) {
        const el = document.querySelector(s);
        if (!shown(el)) continue;
        const r = el.getBoundingClientRect();
        blocks[k] = { x: r.left - np.left, y: r.top - np.top, w: r.width, h: r.height, r: r.right - np.left, b: r.bottom - np.top };
      }
      return { W: np.width, H: np.height, g: parseFloat(getComputedStyle(body).rowGap), wide: document.getElementById('np-full').classList.contains('npf-wide'),
        block: parseFloat(getComputedStyle(document.querySelector('.npf-panel')).rowGap), row: document.getElementById('np-full').classList.contains('npf-one-row'), halves: document.getElementById('np-full').classList.contains('npf-halves'), blocks };
    });
    const { W, H, g, blocks: b } = m;
    const near = (a, c, tol = 2) => Math.abs(a - c) <= tol;
    const issues = [];
    const content = ['art', 'big', 'scrub', 'info', 'meters', 'transport', 'actions'].filter(k => b[k]);
    for (const k of content) {
      if (b[k].x < -1 || b[k].r > W + 1 || b[k].y < b.top.b - 1 || b[k].b > H + 1) issues.push(`${k} outside the screen`);
    }
    if (b.art && !near(b.art.w, b.art.h, 1)) issues.push('the cover is not square');
    if (m.halves && !b.art) return ['not laid out yet'];
    if (m.halves) {  // a phone on its side: the cover in the middle of its half, the rest in the other as in portrait
      const half = (W - 3 * g) / 2;
      if (!near(b.art.x + b.art.w / 2, g + half / 2)) issues.push('the cover not in the middle of its half');
      if (!near(b.panel.x, 2 * g + half) || !near(b.panel.r, W - g)) issues.push('the rest not in its half');
      const order = ['scrub', 'info', 'transport', 'actions'].filter(k => b[k]);
      order.slice(1).forEach((k, i) => { if (b[k].y < b[order[i]].b - 1) issues.push(`${order[i]} over ${k}`); });
      if (b.art.y - b.top.b < g - 1 || H - b.art.b < g - 1) issues.push('an edge closer than the spacing');
      return issues;
    }
    const left = Math.min(...content.map(k => b[k].x));
    const right = W - Math.max(...content.map(k => b[k].r));
    const top = Math.min(...content.map(k => b[k].y)) - b.top.b;
    const bottom = H - Math.max(...content.map(k => b[k].b));
    const under = m.wide && b.art;  // the waveform under both columns
    if (!near(left, right) || !near(top, bottom)) issues.push(`not centred: left ${left}, right ${right}, top ${top}, bottom ${bottom}`);
    if (left < g - 1 || top < g - 1) issues.push('an edge closer than the spacing');
    let cols = [content];
    if (m.wide) {
      const beside = content.filter(k => !(under && (k === 'scrub' || (m.row && k === 'actions'))));
      const first = beside.filter(k => b[k].r <= b.panel.x + 2);
      cols = [first, beside.filter(k => !first.includes(k))];
      if (!near(b.panel.x - Math.max(...first.map(k => b[k].r)), g)) issues.push('the gap between the columns');
    }
    for (const col of cols) {
      col.sort((p, q) => b[p].y - b[q].y);
      for (let i = 1; i < col.length; i++) {
        const d = b[col[i]].y - b[col[i - 1]].b;
        if (under ? d < m.block - 2 : !near(d, g)) issues.push(`${col[i - 1]} to ${col[i]}: ${d.toFixed(1)} for ${under ? m.block : g}`);
      }
    }
    if (!near(b.device.x + b.device.w / 2, W / 2)) issues.push(`the device not in the middle of the top bar: ${b.device.x + b.device.w / 2} for ${W / 2}`);
    if (m.wide && b.art) {
      if (!(b.title.y - b.art.y >= -7 && b.title.y - b.art.y <= 1)) issues.push('the title not level with the cover');
      const last = b.transport;
      if (!near(last.b, b.art.b)) issues.push('the buttons not level with the cover\'s foot');
      if (!near(b.scrub.x, b.art.x) || !near(b.scrub.r, b.panel.r) || !near(b.scrub.y - b.art.b, g)) issues.push('the waveform not under both columns');
      if (m.row && !near(b.actions.y + b.actions.h / 2, b.transport.y + b.transport.h / 2)) issues.push('the heart not level with the buttons');
      if (b.volume && m.row !== (b.volume.b <= b.top.b + 1)) issues.push('the volume not in its place');
    }
    return issues;
  }

  for (const [w, h] of [[360, 640], [390, 844], [844, 390], [768, 1024], [1024, 768], [1280, 720], [1280, 800], [1440, 900], [1920, 1080], [2560, 1440]]) {
    for (const stage of ['cover', 'meters']) {
      for (const queue of w >= 1024 ? [false, true] : [false]) {
        test(`layout ${w}x${h}, ${stage}${queue ? ', the drawer open' : ''}: one spacing, aligned, inside the screen`, async ({ page }) => {
          test.skip(!isDesktop(page), 'every size from one project');
          await page.emulateMedia({ reducedMotion: 'reduce' });  // where things are, not how they come: a sliding screen this large takes seconds without a graphics chip
          await page.setViewportSize({ width: w, height: h });
          await openScreen(page);
          if (stage === 'meters') await page.locator('#npf-stage-btn').click();
          if (queue) await page.evaluate(() => NowPlaying.openDrawer('queue'));
          await expect.poll(() => layoutIssues(page), { timeout: 5000 }).toEqual([]);
        });
      }
    }
  }

  for (const [w, h] of [[1280, 720], [1280, 800], [1024, 768], [390, 844]]) {
    test(`layout ${w}x${h}, a long title (one line, cut): the same rules`, async ({ page }) => {
      test.skip(!isDesktop(page), 'every size from one project');
      const base = FAKE.player();
      await page.setViewportSize({ width: w, height: h });
      await openScreen(page, { player: { track: { ...base.track, title: 'Endless, Nameless (Hidden Track) and the Long Winter Morning Sessions',
        artist: 'The Quiet Harbour featuring Mara Lindqvist and the Night Ferry Orchestra' } } });
      await expect.poll(() => layoutIssues(page), { timeout: 5000 }).toEqual([]);
      const title = await page.locator('#npf-title').evaluate(e => ({ h: e.getBoundingClientRect().height, line: parseFloat(getComputedStyle(e).lineHeight) }));
      expect(title.h, 'one line').toBeLessThan(title.line * 1.5);
    });
  }

  for (const [w, h] of [[1280, 720], [1280, 800], [1024, 768]]) {
    test(`layout ${w}x${h}, big meters and a long title (two lines there): the same rules`, async ({ page }) => {
      test.skip(!isDesktop(page), 'every size from one project');
      const base = FAKE.player();
      await page.setViewportSize({ width: w, height: h });
      await openScreen(page, { player: { track: { ...base.track, title: 'Endless, Nameless (Hidden Track) and the Long Winter Morning Sessions' } } });
      await page.locator('#npf-stage-btn').click();
      await expect.poll(() => layoutIssues(page), { timeout: 5000 }).toEqual([]);
      const title = await page.locator('#npf-title').evaluate(e => ({ h: e.getBoundingClientRect().height, line: parseFloat(getComputedStyle(e).lineHeight) }));
      expect(title.h, 'two lines').toBeGreaterThan(title.line * 1.5);
    });
  }

  test('a cut title beside the cover: it slides once, and the mouse on it shows the whole name', async ({ page }) => {
    test.skip(!isDesktop(page), 'two columns');
    const base = FAKE.player(), whole = 'Endless, Nameless (Hidden Track) and the Long Winter Morning Sessions';
    await openScreen(page, { slides: true, player: { track: { ...base.track, title: whole } } });
    const title = page.locator('#npf-title'), tip = page.locator('#npf-title-tip');
    await expect(title).toHaveClass(/cut/);
    await expect(title).toHaveClass(/sliding/);  // by itself, with a mouse too
    await title.hover();
    await expect(tip).toBeVisible();
    await expect(tip).toHaveText(whole);
    await expect(title).not.toHaveClass(/sliding/);
    expect(await title.getAttribute('title')).toBeFalsy();  // one tooltip, not two
    const box = await tip.boundingBox();
    expect(box.x + box.width).toBeLessThanOrEqual(1280);
    await page.mouse.move(5, 795);
    await expect(tip).toBeHidden();
    await page.waitForTimeout(2000);
    await expect(title).not.toHaveClass(/sliding/);  // once for each track
  });

  test('one column: the heart beside the artist, the volume above the buttons, a higher waveform', async ({ page }) => {
    test.skip(isDesktop(page), 'a phone');
    const base = FAKE.player();
    await openScreen(page, { player: { track: { ...base.track, title: 'Endless, Nameless (Hidden Track) and the Long Winter Morning Sessions' } } });
    const at = async sel => { const b = await page.locator(sel).boundingBox(); return { ...b, foot: b.y + b.height, right: b.x + b.width }; };
    const [heart, title, album, volume, play, cover] = [await at('#npf-heart'), await at('#npf-title'), await at('#npf-album'), await at('#npf-volume'), await at('#npf-play'), await at('#npf-art')];
    expect(heart.y).toBeGreaterThanOrEqual(title.foot - 6);
    expect(heart.width).toBe(48);
    expect(album.right).toBeLessThanOrEqual(heart.x + 1);
    expect(volume.y).toBeGreaterThanOrEqual(album.foot);
    expect(volume.foot).toBeLessThan(play.y);
    expect(844 - volume.foot, 'far from the edge, whose drags are the system\'s').toBeGreaterThan(90);
    expect((await at('#npf-seek')).height).toBe(68);
    expect(cover.width).toBeGreaterThan(315);
    await expect(page.locator('#npf-title')).toHaveClass(/cut/);
    for (const sel of ['#npf-volume .npf-volume-db', '#npf-volume .bi-volume-up-fill']) await expect(page.locator(sel)).toBeHidden();
  });

  test('a title that fits has no tooltip and does not fade', async ({ page }) => {
    test.skip(!isDesktop(page), 'two columns');
    await openScreen(page);
    await expect(page.locator('#np-full')).toHaveClass(/npf-under/);
    await expect(page.locator('#npf-title')).not.toHaveClass(/cut/);
    await page.locator('#npf-title').hover();
    await page.waitForTimeout(500);
    await expect(page.locator('#npf-title-tip')).toBeHidden();
  });

  test('the volume: in the top bar on a wide screen, under the buttons on a narrower one and with the big meters', async ({ page }) => {
    test.skip(!isDesktop(page), 'every size from one project');
    await openScreen(page);
    const inTop = page.locator('.npf-top #npf-volume'), below = page.locator('#npf-actions #npf-volume');
    await expect(inTop).toBeVisible();
    await expect(page.locator('#npf-heart button')).toBeVisible();
    await page.locator('#npf-volume-range').focus();
    await page.setViewportSize({ width: 1024, height: 768 });
    await expect(below).toBeVisible();
    await expect(page.locator('#npf-volume-range')).toBeFocused();  // the keyboard stays on it
    await expect(page.locator('#npf-heart button')).toBeVisible();
    await page.setViewportSize({ width: 1280, height: 800 });
    await expect(inTop).toBeVisible();
    await expect(page.locator('#npf-volume-range')).toBeFocused();
    await page.locator('#npf-stage-btn').click();
    await expect(below).toBeVisible();
  });

  test('every control fits the screen', async ({ page }) => {
    await openScreen(page);
    const box = await page.locator('#np-full').boundingBox();
    for (const sel of ['#npf-art', '#npf-play', '#npf-prev', '#npf-next', '#npf-seek', '#npf-heart', '#npf-device', '#npf-details-btn', '#npf-stage-btn']) {
      const b = await page.locator(sel).boundingBox();
      expect(b.x, sel).toBeGreaterThanOrEqual(box.x);
      expect(b.y, sel).toBeGreaterThanOrEqual(box.y);
      expect(b.x + b.width, sel).toBeLessThanOrEqual(box.x + box.width + 1);
      expect(b.y + b.height, sel).toBeLessThanOrEqual(box.y + box.height + 1);
    }
  });
});

test.describe('Smooth movements', () => {
  /** Safari on a phone takes the colour of its bars from what appears at the page's edges: how often something did (theme.js lookAgain). */
  const edgesOf = async (page, standalone) => {
    await page.addInitScript(was => {
      if (was !== null) Object.defineProperty(navigator, 'standalone', { get: () => was });
      window.__edges = [];
      new MutationObserver(all => all.forEach(m => m.addedNodes.forEach(n => {
        if (n.className === 'wx-edge') window.__edges.push([n.getBoundingClientRect().top <= 0 ? 'top' : 'bottom', getComputedStyle(n).backgroundColor].join(' '));
      }))).observe(document, { childList: true, subtree: true });
    }, standalone);
    await openLibrary(page, { status: { theme: 'wax' } });
    await expect(page.locator('.wx-edge')).toHaveCount(0);
    return () => page.evaluate(() => window.__edges.splice(0));
  };
  const BLACK = ['top rgb(17, 17, 17)', 'bottom rgb(17, 17, 17)'];

  test('the bars of Safari on a phone follow the theme, and a dialog that closes', async ({ page }) => {
    const edges = await edgesOf(page, false);
    await edges();
    await page.evaluate(() => WaxDesign.apply('silver-hifi', { save: false }));
    await expect.poll(async () => (await edges()).length).toBe(2);
    await expect(page.locator('.wx-edge')).toHaveCount(0);  // for a moment only
    await page.evaluate(() => WaxDesign.apply('wax', { save: false }));
    await expect.poll(edges).toEqual(BLACK);
    await expect(page.locator('.wx-edge')).toHaveCount(0);
    await page.evaluate(() => WaxDesign.apply('graphite', { save: false }));
    await expect.poll(async () => (await edges()).length).toBe(2);
    await expect(page.locator('.wx-edge')).toHaveCount(0);
    await page.evaluate(() => AppModal.show('details-modal'));
    await page.waitForTimeout(400);
    expect(await edges()).toEqual([]);
    await page.evaluate(() => AppModal.hide('details-modal'));
    await expect.poll(async () => (await edges()).map(e => e.split(' ')[0])).toEqual(['bottom']);  // the top was not under it
    await expect(page.locator('.wx-edge')).toHaveCount(0);
    await page.evaluate(() => { WaxDesign.apply('wax', { save: false }); return NowPlaying.openScreen(); });
    await landed(page);
    await expect(page.locator('.wx-edge')).toHaveCount(0);
    await edges();
    await page.evaluate(() => WaxDesign.lookAgain());
    expect(await edges()).toEqual(BLACK);
  });

  for (const [where, standalone] of [['in the Home Screen app', true], ['in another browser', null]]) {
    test(`nothing is put at the edges of the page ${where}`, async ({ page }) => {
      const edges = await edgesOf(page, standalone);
      await page.evaluate(() => WaxDesign.apply('graphite', { save: false }));
      await page.waitForTimeout(400);
      expect(await edges()).toEqual([]);
    });
  }

  test('albums far from the screen are skipped, the near ones are left alone', async ({ page }) => {
    await mockApi(page);
    await page.setViewportSize({ width: 390, height: 300 });
    await page.goto('/#library');
    const cards = page.locator('#library-grid [data-album-id]');
    await expect(cards.first()).toHaveAttribute('data-near', '');
    await expect(cards.last()).not.toHaveAttribute('data-near', '');
    await expect(cards.last()).toHaveCSS('content-visibility', 'auto');
    await expect(cards.first()).toHaveCSS('content-visibility', 'visible');
    const height = await page.evaluate(() => document.documentElement.scrollHeight);
    await page.evaluate(() => scrollTo(0, document.documentElement.scrollHeight));
    await expect(cards.last()).toHaveAttribute('data-near', '');
    await expect(cards.first()).not.toHaveAttribute('data-near', '');
    expect(Math.abs(await page.evaluate(() => document.documentElement.scrollHeight) - height), 'the page keeps its length').toBeLessThan(60);
  });
});

test.describe('Device test', () => {
  const STEPS = ['flac', 'mp3', 'wav', 'aiff', 'hires', 'pause', 'seek', 'next', 'gapless', 'stop', 'volume', 'screen', 'standby'];
  const FOUND = { ...Object.fromEntries(STEPS.map(s => [s, 'ok'])), gapless: 'gap', aiff: 'failed', standby: 'skipped' };

  /** A pretend server: asks one question of each kind, then gives the result. */
  async function pretend(page, answers) {
    const asks = [['flac', 'beeps', {}], ['seek', 'pitch', { flac: 'ok', mp3: 'ok', wav: 'ok', aiff: 'failed', hires: 'ok', pause: 'ok' }]];
    const now = () => {
      const a = asks[answers.length];
      const base = { token: 't', error: '', steps: STEPS, verdict: '' };
      return a ? { ...base, state: 'running', step: a[0], results: a[2], ask: { id: `q${answers.length}`, kind: a[1] } }
        : { ...base, state: 'done', step: 'standby', results: FOUND, ask: null, verdict: 'limits' };
    };
    await page.route('**/api/devicetest/start', r => r.fulfill({ json: now() }));
    await page.route('**/api/devicetest?*', r => r.fulfill({ json: now() }));
    await page.route('**/api/devicetest/answer', r => { answers.push(r.request().postDataJSON()); return r.fulfill({ json: now() }); });
    await page.route('**/api/devicetest/stop', r => { answers.push('stop'); return r.fulfill({ json: { ...now(), state: 'stopped' } }); });
  }

  async function openTest(page) {
    await mockApi(page);
    await page.goto('/#settings/devices');
    const device = page.locator('.settings-device').first();
    await device.locator('summary').click();
    await device.locator('[data-part="test"] button').click();
    await expect(page.locator('#devicetest-body')).toContainText('about 4 minutes');
  }

  test('beeps are counted, questions asked, the result named', async ({ page }) => {
    const answers = [];
    await openTest(page);
    await pretend(page, answers);
    const box = page.locator('#devicetest-modal .app-modal-content');
    await expect(box).toHaveScreenshot('devicetest-intro.png');
    await page.locator('#devicetest-body button', { hasText: 'Start' }).click();
    await expect(page.locator('#devicetest-ask')).toContainText('How many beeps');
    await page.locator('#devicetest-ask button', { hasText: '4' }).click();
    await expect(page.locator('#devicetest-ask')).toContainText('high or low');
    await expect(box).toHaveScreenshot('devicetest-question.png');
    await page.locator('#devicetest-ask button', { hasText: 'High' }).click();
    await expect(page.locator('#devicetest-body')).toContainText('Works, with limits');
    await expect(page.locator('[data-step="aiff"]')).toContainText('does not work');
    await expect(box).toHaveScreenshot('devicetest-result.png');
    expect(answers.map(a => [a.udn, a.token, a.ask, a.value])).toEqual([['uuid:fake-1', 't', 'q0', '4'], ['uuid:fake-1', 't', 'q1', 'high']]);
  });

  test('closed while the test is still starting: it is stopped, nobody would answer it', async ({ page }) => {
    await mockApi(page);
    let go;
    const held = new Promise(r => { go = r; });
    const stopped = [];
    await page.route('**/api/devicetest/**', async r => {
      const what = new URL(r.request().url()).pathname.split('/').pop();
      if (what === 'stop') stopped.push(r.request().postDataJSON().token);
      if (what === 'start') await held;
      await r.fulfill({ json: { token: 't', state: 'running', step: 'flac', steps: {}, ask: null } });
    });
    await page.goto('/#settings/devices');
    await page.locator('.settings-device summary').first().click();
    await page.evaluate(() => { DeviceTest.open(document.querySelector('.settings-device').dataset.udn); });
    await expect(page.locator('#devicetest-modal')).toBeVisible();
    const starting = page.waitForRequest('**/api/devicetest/start');
    await page.evaluate(() => { DeviceTest.start(); });
    await starting;
    await page.evaluate(() => AppModal.hide('devicetest-modal'));
    await expect(page.locator('#devicetest-modal')).toBeHidden();
    go();
    await expect.poll(() => stopped).toEqual(['t']);
  });

  test('the report is shown whole before GitHub opens, and a firmware can be added', async ({ page }) => {
    await mockApi(page);
    const [first] = FAKE.RENDERERS.renderers;
    const tested = { at: FAKE.NOW, verdict: 'pass', steps: {} };
    const asked = [];
    await page.route('**/api/renderers', r => r.fulfill({ json: { ...FAKE.RENDERERS, renderers: [{ ...first, tested }] } }));
    await page.route('**/api/devicetest/report', r => {
      const { firmware } = r.request().postDataJSON();
      asked.push(firmware);
      return r.fulfill({ json: { text: `{\n  "maker": "Fernhill Audio",\n  "model": "Stream 2",\n  "firmware": "${firmware}",\n  "verdict": "pass"\n}`,
        url: `https://github.com/eboudrant/wax-player-certified/issues/new?template=device-report.yml&fw=${firmware}`, ask_firmware: true, firmware, name_in_model: false } });
    });
    await page.goto('/#settings/devices');
    await page.locator('.settings-device summary').click();
    await page.locator('[data-part="test"] button', { hasText: 'Send the report' }).click();
    await expect(page.locator('#devicetest-report')).toHaveValue(/"model": "Stream 2"/);
    await page.locator('#devicetest-firmware').fill('1.4');
    await page.locator('#devicetest-firmware').press('Tab');
    await expect(page.locator('#devicetest-report')).toHaveValue(/"firmware": "1.4"/);
    await expect(page.locator('#devicetest-send')).toHaveAttribute('href', /fw=1\.4$/);
    await expect(page.locator('#devicetest-send')).toHaveAttribute('rel', 'noopener noreferrer');
    expect(asked).toEqual(['', '1.4']);
    const copy = page.locator('#devicetest-modal button', { hasText: 'Copy' });
    await expect(copy).toBeFocused();  // nothing was drawn anew
    await copy.blur();
    await expect(page.locator('#devicetest-modal .app-modal-content')).toHaveScreenshot('devicetest-report.png');
  });

  test('the picker marks a certified model, and offers the test of another once', async ({ page }) => {
    await mockApi(page);
    const [first, second] = FAKE.RENDERERS.renderers;
    const devices = [{ ...first, selected: false }, { ...second, power: 'on', selected: true, ask_test: true }];
    const closed = [];
    await page.route('**/api/renderers', r => r.fulfill({ json: { ...FAKE.RENDERERS, renderers: devices } }));
    await page.route('**/api/devicetest/later', r => { closed.push(r.request().postDataJSON().udn); return r.fulfill({ json: {} }); });
    await page.goto('/');
    await page.evaluate(() => openRendererPicker());
    const list = page.locator('#renderer-list');
    await expect(list.getByRole('img', { name: 'Certified for Wax Player' })).toHaveCount(1);
    await expect(list.locator('[data-ask-test]')).toContainText('Mini is not certified yet');
    await expect(page.locator('#renderer-modal .app-modal-content')).toHaveScreenshot('devicetest-picker.png');
    await list.getByRole('button', { name: 'Do not ask again for this device' }).click();
    await expect(list.locator('[data-ask-test]')).toHaveCount(0);
    expect(closed).toEqual(['uuid:fake-2']);
  });

  async function certificate(page, over) {
    const [first] = FAKE.RENDERERS.renderers;
    await mockApi(page);
    await page.route('**/api/renderers', r => r.fulfill({ json: { ...FAKE.RENDERERS, renderers: [{ ...first, ...over }] } }));
    await page.goto('/#settings/devices');
    await page.locator('.settings-device summary').click();
    return page.locator('[data-part="certified"]');
  }

  test('Settings says what a certificate rests on', async ({ page }) => {
    const part = await certificate(page, {});
    await expect(part).toContainText('Certified for Wax Player · tested by 3 people · firmware v1.4');
    await expect(part).toContainText('A short gap between tracks');
  });

  test('a certificate with limits names them', async ({ page }) => {
    const url = 'https://github.com/eboudrant/wax-player-certified';
    const part = await certificate(page, { certified: { status: 'limits', people: 1, firmware: [], not_ok: { aiff: 'failed', volume: 'off' }, url } });
    await expect(part).toContainText("The volume can be turned on or off in the device's settings");
    await expect(part).toContainText('with limits · tested by 1 person');
    await expect(part).toContainText('AIFF: does not work');
    await expect(part.locator('a')).toHaveAttribute('href', url);
  });

  test('closed in the middle: the test stops', async ({ page }) => {
    const answers = [];
    await openTest(page);
    await pretend(page, answers);
    await page.locator('#devicetest-body button', { hasText: 'Start' }).click();
    await expect(page.locator('#devicetest-ask')).toContainText('How many beeps');
    await page.locator('#devicetest-modal [aria-label="Close"]').click();
    await expect.poll(() => answers).toEqual(['stop']);
  });

  test('a page reloaded in the middle ends its test', async ({ page }) => {
    const answers = [];
    await openTest(page);
    await pretend(page, answers);
    await page.locator('#devicetest-body button', { hasText: 'Start' }).click();
    await expect(page.locator('#devicetest-ask')).toContainText('How many beeps');
    // Playwright no longer sees what a page sends as it leaves (it still arrives): the page notes it down for the next one
    await page.evaluate(() => {
      const send = window.fetch;
      window.fetch = (url, o) => {
        if (url === '/api/devicetest/stop') sessionStorage.setItem('stopped', JSON.stringify({ keepalive: o.keepalive, body: JSON.parse(o.body) }));
        return send(url, o);
      };
    });
    await page.reload();
    const stopped = await page.evaluate(() => sessionStorage.getItem('stopped'));
    expect(JSON.parse(stopped)).toEqual({ keepalive: true, body: { udn: 'uuid:fake-1', token: 't' } });
  });

  test('the gap is explained before it plays, and one check is done again on its own', async ({ page }) => {
    await mockApi(page);
    const [first] = FAKE.RENDERERS.renderers;
    const tested = { at: FAKE.NOW, verdict: 'limits', steps: FOUND };
    await page.route('**/api/renderers', r => r.fulfill({ json: { ...FAKE.RENDERERS, renderers: [{ ...first, tested }] } }));
    const { gapless, next, ...others } = FOUND;
    const answers = [];
    const started = [];
    let at = 10;  // seconds into the tone
    const now = () => {
      const base = { token: 't', error: '', steps: STEPS, only: 'gapless', step: 'next', verdict: '', results: others };
      const kind = ['ready', 'steady', 'steady'][answers.length];
      const sound = answers.length ? { kind: 'gap', at, cut: 15, length: 20, paused: false } : null;
      return kind ? { ...base, sound, state: 'running', ask: { id: `q${answers.length}`, kind } }
        : { ...base, state: 'done', ask: null, verdict: 'limits', results: { ...FOUND, gapless: 'ok' } };
    };
    await page.route('**/api/devicetest/start', r => { started.push(r.request().postDataJSON()); return r.fulfill({ json: now() }); });
    await page.route('**/api/devicetest?*', r => r.fulfill({ json: now() }));
    await page.route('**/api/devicetest/answer', r => { answers.push(r.request().postDataJSON().value); return r.fulfill({ json: now() }); });
    await page.goto('/#settings/devices');
    await page.locator('.settings-device summary').click();
    await page.locator('[data-part="test"] button', { hasText: 'Test again' }).click();
    const box = page.locator('#devicetest-modal .app-modal-content');
    const ask = page.locator('#devicetest-ask');
    await expect(page.locator('[data-step="gapless"]')).toContainText('a short gap');
    await page.getByRole('button', { name: 'Check again: No gap between tracks' }).click();
    await expect(ask).toContainText('It is two tracks');
    await expect(box).toHaveScreenshot('devicetest-gap.png');
    const bar = page.locator('#devicetest-sound');
    await expect(bar).toBeHidden();
    await ask.getByRole('button', { name: 'Play it' }).click();
    await expect(bar).toBeVisible();
    const share = part => bar.locator(part).evaluate(e => { const b = e.parentElement.getBoundingClientRect(), r = e.getBoundingClientRect(); return [(r.left - b.left) / b.width, (r.right - b.left) / b.width]; });
    const [from, to] = await share('.devicetest-mark');
    expect(from).toBeLessThan(15 / 20);
    expect(to).toBeGreaterThan(15 / 20);
    expect((await share('.devicetest-played'))[1]).toBeGreaterThan(0.45);
    at = 20;  // over
    await expect.poll(async () => (await share('.devicetest-played'))[1]).toBeGreaterThan(0.999);
    await expect(box).toHaveScreenshot('devicetest-gap-bar.png');
    await ask.getByRole('button', { name: 'Play again' }).click();
    await expect.poll(() => answers.length).toBe(2);
    await ask.getByRole('button', { name: 'No, one long tone' }).click();
    await expect(page.locator('[data-step="gapless"]')).toHaveAttribute('data-result', 'ok');
    expect(started).toEqual([{ udn: first.udn, step: 'gapless' }]);
    expect(answers).toEqual(['play', 'replay', 'steady']);
    await page.getByRole('button', { name: 'Test everything again' }).click();
    await expect(page.locator('#devicetest-body')).toContainText('about 4 minutes');
  });

  test('what plays is drawn: the beeps are over, a pause, a jump, a lower volume, what its screen shows', async ({ page }) => {
    await openTest(page);
    let state = {};
    const now = () => ({ token: 't', error: '', steps: STEPS, verdict: '', results: {}, state: 'running', ask: null, sound: null, ...state });
    await page.route(/\/api\/devicetest(\/start|\/stop|\?)/, r => r.fulfill({ json: now() }));
    const ask = (step, kind, sound) => { state = { step, sound, ask: kind && { id: kind, kind } }; };
    const tone = (kind, at, cut, length, paused = false) => ({ kind, at, cut, length, paused });
    const box = page.locator('#devicetest-modal .app-modal-content');
    const here = page.locator('.devicetest-here');
    const bar = page.locator('.devicetest-bar');
    ask('flac', 'beeps', { kind: 'beeps', over: false });
    await page.locator('#devicetest-body button', { hasText: 'Start' }).click();
    await expect(here).toHaveText('Playing…');
    await expect(bar).toBeHidden();
    ask('flac', 'beeps', { kind: 'beeps', over: true });
    await expect(here).toHaveText('That was all of them');
    await expect(box).toHaveScreenshot('devicetest-beeps.png');
    ask('pause', null, tone('pause', 2, null, 12));
    await expect(page.locator('#devicetest-ask')).toContainText('In a moment it pauses');
    await expect(bar).toBeVisible();
    ask('pause', null, tone('pause', 4, 4, 12, true));
    await expect(page.locator('#devicetest-ask')).toContainText('Paused now: it should be quiet');
    await expect(here).toHaveText('paused');
    await expect.poll(() => page.locator('#devicetest-sound').evaluate(e => parseFloat(e.style.getPropertyValue('--played')))).toBeCloseTo(33.33, 1);
    await expect(box).toHaveScreenshot('devicetest-pause.png');
    ask('pause', null, tone('pause', 5, 4, 12));
    await expect(page.locator('#devicetest-ask')).toContainText('It goes on');
    ask('pause', 'paused', tone('pause', 12, 4, 12));
    await expect(page.locator('#devicetest-ask')).toContainText('Did the tone stop for a moment');
    await expect(here).toHaveText('paused here');
    ask('seek', 'pitch', tone('jump', 45, 32, 45));
    await expect(here).toHaveText('jumps to here');
    ask('volume', 'quieter', tone('quieter', 12, 3.4, 12));
    await expect(here).toHaveText('turned down here');
    await expect(box).toHaveScreenshot('devicetest-quieter.png');
    ask('screen', 'screen', null);
    await expect(page.locator('.devicetest-screen')).toBeVisible();
    await expect(page.locator('#devicetest-sound')).toBeHidden();
    await expect(box).toHaveScreenshot('devicetest-screen.png');
  });

  test('a device asleep is woken from the page of the test, then it starts', async ({ page }) => {
    await mockApi(page);
    const [first] = FAKE.RENDERERS.renderers;
    let power = 'standby';
    let refuses = true;
    const sent = [];
    const all = () => ({ json: { ...FAKE.RENDERERS, renderers: [{ ...first, power }] } });
    await page.route('**/api/renderers', r => r.fulfill(all()));
    await page.route('**/api/renderers/power', r => {
      sent.push(r.request().postDataJSON());
      if (refuses) return r.fulfill({ status: 409, json: { error: 'Living Room did not wake up' } });
      power = 'on';
      return r.fulfill(all());
    });
    await page.route('**/api/devicetest/start', r => { power = 'standby'; return r.fulfill({ status: 409, json: { error: 'Living Room is asleep: wake it first' } }); });
    await page.goto('/#settings/devices');
    await page.locator('.settings-device summary').click();
    await page.locator('[data-part="test"] button').click();
    const body = page.locator('#devicetest-body');
    const wake = body.getByRole('button', { name: 'Wake it up' });
    const start = body.getByRole('button', { name: 'Start' });
    await expect(body).toContainText('Living Room is asleep.');
    await expect(start).toHaveCount(0);
    await expect(page.locator('#devicetest-modal .app-modal-content')).toHaveScreenshot('devicetest-asleep.png');
    await wake.click();
    await expect(body).toContainText('did not wake up');
    refuses = false;
    await wake.click();
    await expect(start).toBeVisible();
    await expect(body).not.toContainText('asleep');
    expect(sent).toEqual([{ udn: first.udn, on: true }, { udn: first.udn, on: true }]);
    await start.click();  // it fell asleep again since: the button is back
    await expect(wake).toBeVisible();
  });

  test('what a test found stays with the device; a refusal is said', async ({ page }) => {
    await mockApi(page);
    const [first] = FAKE.RENDERERS.renderers;
    const tested = { at: FAKE.NOW, verdict: 'pass', steps: {} };
    await page.route('**/api/renderers', r => r.fulfill({ json: { ...FAKE.RENDERERS, renderers: [{ ...first, tested }] } }));
    await page.route('**/api/devicetest/start', r => r.fulfill({ status: 409, json: { error: 'Living Room is asleep: wake it first' } }));
    await page.goto('/#settings/devices');
    await page.locator('.settings-device summary').click();
    await expect(page.locator('[data-part="test"]')).toContainText('all good');
    await page.locator('[data-part="test"] button', { hasText: 'Test again' }).click();
    await page.locator('#devicetest-body button', { hasText: 'Start' }).click();
    await expect(page.locator('#devicetest-body')).toContainText('wake it first');
  });

  test('closed while it starts, and open again for another device: the test of the first one is stopped', async ({ page }) => {
    await mockApi(page);
    let answer;
    const waits = new Promise(go => { answer = go; });
    const stopped = [];
    await page.route('**/api/devicetest/start', async r => { await waits; return r.fulfill({ json: { token: 't1', state: 'running', steps: {}, ask: null } }); });
    await page.route('**/api/devicetest/stop', r => { stopped.push(r.request().postDataJSON()); return r.fulfill({ json: {} }); });
    await page.goto('/#settings/devices');
    const open = async n => {
      const card = page.locator('.settings-device').nth(n);
      if (!await card.evaluate(el => el.open)) await card.locator('summary').click();
      await card.locator('[data-part="test"] button', { hasText: /Test/ }).last().click();
      await expect(page.locator('#devicetest-body')).toBeVisible();
    };
    await open(0);
    const start = page.locator('#devicetest-body button', { hasText: 'Start' });
    await start.click();
    await page.locator('#devicetest-modal [data-dismiss="modal"]').first().click();
    await expect(page.locator('#devicetest-modal')).toBeHidden();
    await open(1);
    answer();
    await expect.poll(() => stopped).toEqual([{ udn: 'uuid:fake-1', token: 't1' }]);
    await expect(page.locator('#devicetest-body')).toContainText('Studio');  // the second one's, as it was opened
  });

  /** The test of the first device runs and asks something. */
  async function askedSomething(page) {
    const run = { token: 't1', state: 'running', step: 'flac', results: {}, sound: null, ask: { id: 'q1', kind: 'beeps' } };
    const said = { starts: 0, stopped: [], late: null };
    await mockApi(page);
    await page.route('**/api/devicetest/start', r => {
      said.starts++;
      return said.starts > 1 ? r.fulfill({ status: 409, json: { error: 'a device test is running' } }) : r.fulfill({ json: run });
    });
    await page.route('**/api/devicetest?*', r => r.fulfill({ json: run }));
    await page.route('**/api/devicetest/stop', r => { said.stopped.push(r.request().postDataJSON()); return r.fulfill({ json: {} }); });
    await page.route('**/api/devicetest/answer', async r => { await said.late; return r.fulfill({ json: run }); });
    await page.goto('/#settings/devices');
    await page.locator('.settings-device').first().locator('summary').click();
    await page.locator('[data-part="test"] button', { hasText: 'Test this device' }).first().click();
    return said;
  }

  test('a double click on Start is one start, and the test goes on', async ({ page }) => {
    const said = await askedSomething(page);
    await page.locator('#devicetest-body button', { hasText: 'Start' }).evaluate(b => { b.click(); b.click(); });
    await expect(page.locator('#devicetest-ask')).toContainText('How many beeps');
    expect([said.starts, said.stopped]).toEqual([1, []]);
  });

  test('closed and opened for another device at once, with an answer on its way: the first test stops, the second window stays', async ({ page }) => {
    const said = await askedSomething(page);
    await page.locator('#devicetest-body button', { hasText: 'Start' }).click();
    let answer;
    said.late = new Promise(go => { answer = go; });
    await page.locator('#devicetest-ask button', { hasText: '3' }).click();
    await page.evaluate(() => { AppModal.hide('devicetest-modal'); DeviceTest.open('uuid:fake-2'); });
    await expect.poll(() => said.stopped).toEqual([{ udn: 'uuid:fake-1', token: 't1' }]);
    const heard = page.waitForResponse('**/api/devicetest/answer');
    answer();
    await heard;
    await page.waitForTimeout(400);  // longer than the time to the next look at the test
    await expect(page.locator('#devicetest-modal')).toBeVisible();
    await expect(page.locator('#devicetest-body')).toContainText('Studio');
    expect(said.stopped.length).toBe(1);
  });
});

test.describe('Timing calibration', () => {
  test('play clicks, tap along, save the measured timing', async ({ page }) => {
    const taps = [];
    let saved = null;
    const clicks = Array.from({ length: 16 }, (_, i) => 4 + i);
    const running = n => ({ token: 't1', state: 'playing', error: '', position: 6.2, clicks, length: 21, precision_ms: 18,
      taps: Math.max(0, n - 4), delay_ms: n >= 7 ? 184 : null, spread_ms: n >= 7 ? 12 : null, ok: n >= 10 });
    await mockApi(page);
    const json = (route, body) => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) });
    await page.route('**/api/calibration/start', route => json(route, running(0)));
    await page.route('**/api/calibration?*', route => json(route, running(taps.length)));
    await page.route('**/api/calibration/tap', route => { taps.push(route.request().postDataJSON()); return json(route, running(taps.length)); });
    await page.route('**/api/calibration/finish', route => json(route, { ...running(taps.length), state: 'done' }));
    await page.route('**/api/calibration/save', route => {
      saved = route.request().headers()['x-wax-zone'];
      return json(route, { ...running(taps.length), state: 'done', renderers: FAKE.RENDERERS });
    });
    await page.goto('/#settings/devices');
    await page.locator('#settings-devices summary').first().click();  // a device opens with a tap
    await page.locator('#settings-devices button', { hasText: 'Calibrate' }).first().click();
    await expect(page.locator('#calibrate-title')).toHaveText('Timing of Living Room');
    await expect(page.locator('#calibrate-body')).toContainText('comes back afterwards');
    await expect(page.locator('#calibrate-modal .app-modal-content')).toHaveScreenshot('calibrate-intro.png');
    await page.locator('#calibrate-body button', { hasText: 'Start' }).click();
    await expect(page.locator('#cal-hint')).toHaveText('Tap along with the clicks');
    for (let i = 0; i < 12; i++) await page.locator('#cal-tap').dispatchEvent('pointerdown');
    await page.keyboard.press('Space');  // the keyboard taps too
    await expect.poll(() => taps.length).toBe(13);
    expect(taps.every(t => t.token === 't1' && t.at > 1e9)).toBe(true);  // on the server's clock, in seconds
    await expect(page.locator('#cal-estimate')).toHaveText('about 184 ms');
    await expect(page.locator('#calibrate-modal .app-modal-content')).toHaveScreenshot('calibrate-taps.png');
    await page.locator('#calibrate-body button', { hasText: 'Stop' }).click();
    await expect(page.locator('#calibrate-body')).toContainText('184 ms');
    await expect(page.locator('#calibrate-modal .app-modal-content')).toHaveScreenshot('calibrate-result.png');
    await page.locator('#calibrate-body button', { hasText: 'Save as timing' }).click();
    await expect.poll(() => saved).toBe('uuid:fake-1');  // about the device chosen in Settings
    await expect(page.locator('#calibrate-modal')).toBeHidden();
  });

  /** Two devices in Settings; the first one's answers to start and finish wait until they are let go. */
  async function slowDevice(page) {
    const run = { token: 't1', state: 'playing', error: '', position: 6.2, clicks: [4, 5, 6], length: 21, taps: 9, delay_ms: 184, spread_ms: 12, ok: true };
    const finished = [];
    const waits = {};
    await mockApi(page);
    await page.route('**/api/calibration/start', async route => { await waits.start; return route.fulfill({ json: run }); });
    await page.route('**/api/calibration?*', route => route.fulfill({ json: run }));
    await page.route('**/api/calibration/finish', async route => {
      finished.push([route.request().headers()['x-wax-zone'], route.request().postDataJSON().token]);
      await waits.finish;
      return route.fulfill({ json: { ...run, state: 'done' } });
    });
    await page.goto('/#settings/devices');
    const open = async n => {
      const card = page.locator('.settings-device').nth(n);
      if (!await card.evaluate(el => el.open)) await card.locator('summary').click();
      await card.locator('button', { hasText: 'Calibrate' }).click();
      await expect(page.locator('#calibrate-body')).toContainText('A click plays on');
    };
    const later = name => { let go; waits[name] = new Promise(r => { go = r; }); return go; };
    return { open, later, finished };
  }

  test('closed while the clicks play: its result does not come up in the window of the next device', async ({ page }) => {
    const { open, later, finished } = await slowDevice(page);
    await open(0);
    await page.locator('#calibrate-body button', { hasText: 'Start' }).click();
    await expect(page.locator('#cal-hint')).toHaveText('Tap along with the clicks');
    const answer = later('finish');  // a device may take seconds to stop
    await page.keyboard.press('Escape');
    await expect.poll(() => finished).toEqual([['uuid:fake-1', 't1']]);
    await open(1);
    const heard = page.waitForResponse('**/api/calibration/finish');
    answer();
    await heard;
    await page.waitForTimeout(600);  // longer than the time between two looks at the run
    await expect(page.locator('#calibrate-body')).toContainText('A click plays on');
  });

  test('closed while it starts, and open again for another device: the clicks of the first one are stopped', async ({ page }) => {
    const { open, later, finished } = await slowDevice(page);
    const answer = later('start');
    await open(0);
    await page.locator('#calibrate-body button', { hasText: 'Start' }).click();
    await expect(page.locator('#cal-hint')).toHaveText('Starting…');
    await page.keyboard.press('Escape');
    await open(1);
    answer();
    await expect.poll(() => finished).toEqual([['uuid:fake-1', 't1']]);
    await expect(page.locator('#calibrate-body')).toContainText('A click plays on');
  });
});

test.describe('Pages', () => {
  test('back: with a dialog or the drawer open it is not another page unseen behind them, and each page keeps its place', async ({ page }) => {
    const albums = Array.from({ length: 200 }, (_, i) => ({ ...FAKE.ALBUMS[i % FAKE.ALBUMS.length], id: i + 1, folder: `Fake/${i}` }));
    await openLibrary(page, { albums });
    const y = () => page.evaluate(() => Math.round(window.scrollY));
    const go = hash => page.evaluate(h => { location.hash = h; }, hash);
    await go('#library/genres');
    await expect(page.locator('#browse-body .browse-card').first()).toBeVisible();
    await go('#library');
    await expect(page.locator('#library-grid > *').first()).toBeVisible();
    await page.evaluate(() => { window.scrollTo(0, 2000); openRendererPicker(); });
    await expect(page.locator('#renderer-modal')).toBeVisible();
    await page.goBack();
    await expect(page.locator('#renderer-modal')).toBeHidden();
    await expect(page.locator('#browse-body .browse-card').first()).toBeVisible();
    expect([await y(), await page.evaluate(() => document.body.style.position)]).toEqual([0, '']);
    await page.goForward();
    await expect.poll(y).toBe(2000);
    await page.evaluate(() => { openRendererPicker(); AppModal.hide('renderer-modal'); });  // on its way out when the page changes
    await page.evaluate(() => { location.hash = '#library/genres'; });
    await page.waitForTimeout(400);
    expect(await y()).toBe(0);
    await page.goBack();
    await expect.poll(y).toBe(2000);
    await page.evaluate(() => openQueue());
    await page.goBack();
    await expect(page.locator('#browse-body .browse-card').first()).toBeAttached();
    expect(await page.evaluate(() => queueIsOpen())).toBe(isDesktop(page));  // beside the page it stays
  });

  test('stats', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#stats');
    await expect(page.locator('#stats-body')).toContainText('Top albums');
    await page.waitForLoadState('networkidle');
    await expect(page).toHaveScreenshot('stats.png');
  });

  test.describe('listening in detail', () => {
    test.use({ timezoneId: 'UTC' });
    for (const [name, heading] of [['stats-over-time', 'Over time'], ['stats-when', 'When you listen'], ['stats-skips', 'Skips and completion']]) {
      test(name, async ({ page }) => {
        await mockApi(page);
        await page.goto('/#stats');
        const h = page.locator('#stats-body h3', { hasText: heading });
        await expect(h).toBeVisible();
        await page.waitForLoadState('networkidle');
        await h.evaluate(el => window.scrollTo(0, el.getBoundingClientRect().top + window.scrollY - 90));
        await expect(page).toHaveScreenshot(`${name}.png`);
      });
    }
  });

  test('library stats', async ({ page }) => {
    await mockApi(page);
    await page.addInitScript(() => localStorage.setItem('wp.statsTab', 'library'));
    await page.goto('/#stats');
    await expect(page.locator('#stats-body')).toContainText('Audio quality');
    await expect(page.locator('#stats-body')).toContainText('413 GB');
    await expect(page.locator('#stats-periods')).toBeHidden();  // the listening period does not apply here
    await page.waitForLoadState('networkidle');
    await expect(page).toHaveScreenshot('stats-library.png');
  });

  // Settings > Devices > Queue, "Automatic" (static/js/rooms.js)
  const KITCHEN_PLAYS = { queue_auto: true, devices: [{ udn: 'uuid:kitchen', name: 'Kitchen', playing: true, ours: true }] };

  test('automatic: the page opens on the room that plays, and commands nothing', async ({ page }) => {
    const [zones, sent] = [[], []];
    page.on('request', r => {
      if (r.url().endsWith('/api/player')) zones.push(r.headers()['x-wax-zone']);
      if (r.method() === 'POST' && !r.url().endsWith('/api/browser/sync')) sent.push(r.url());
    });
    await mockApi(page, { playing: KITCHEN_PLAYS });
    await page.goto('/');
    await expect.poll(() => zones.length).toBeGreaterThan(0);
    expect(zones[0]).toBe('uuid:kitchen');  // from its first look on
    expect(sent).toEqual([]);
  });

  test('automatic: music of its own, or an answer that comes too late, and the page stays where it was', async ({ page }) => {
    const zones = [];
    page.on('request', r => { if (r.url().endsWith('/api/player')) zones.push(r.headers()['x-wax-zone']); });
    await mockApi(page, { playing: KITCHEN_PLAYS });
    await page.addInitScript(() => localStorage.setItem('wp.browserId', 'used-before-today'));  // a new one begins with itself
    await page.addInitScript(at => localStorage.setItem('wp.playedHere', String(at)), FAKE.NOW * 1000 - 5 * 60000);
    await page.goto('/');
    await expect.poll(() => zones.length).toBeGreaterThan(0);
    expect(zones[0]).toBe('');
    zones.length = 0;
    await page.addInitScript(() => localStorage.removeItem('wp.playedHere'));
    let answer;
    const held = new Promise(done => { answer = done; });
    await page.route('**/api/playing', async r => { await held; await r.fulfill({ json: { known: true, ...KITCHEN_PLAYS } }); });
    await page.reload();
    await expect.poll(() => zones.length).toBeGreaterThan(0);  // it did not wait for it
    const late = page.waitForResponse('**/api/playing');
    answer();
    await late;
    expect(await page.evaluate(() => WaxZone.get())).not.toBe('uuid:kitchen');
  });

  test('the queue can be automatic', async ({ page }) => {
    await mockApi(page);
    await page.route('**/api/settings/queue_mode', r => r.fulfill({ json: { queue_mode: 'device', queue_auto: r.request().postDataJSON().mode === 'auto' } }));
    await page.goto('/#settings/devices');
    await expect(page.locator('#queue-mode')).toHaveValue('device');
    await page.locator('#queue-mode').selectOption({ label: 'Automatic' });
    await expect(page.locator('#queue-mode-help')).toContainText('Shows what plays at home');
    await expect(page.locator('[data-settings-sum="devices"]')).toContainText('automatic queue');
    await page.waitForLoadState('networkidle');
    await expect(page.locator('#settings-queue')).toHaveScreenshot('settings-queue-automatic.png');
  });

  test('settings', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#settings');
    await expect(page.locator('#settings-folders')).toContainText('/volume1/music');
    await expect(page.locator('#settings-devices')).toContainText('Living Room');
    await expect(page.locator('#settings-devices [data-max-label]').first()).toHaveText('50');
    await expect(page.locator('#settings-devices [data-max-label]').nth(1)).toHaveText('No limit');
    await expect(page.locator('#queue-mode')).toHaveValue('device');
    await expect(page.locator('#queue-mode-help')).toContainText('Each device has its own queue');
    await expect(page.locator('#settings-devices')).toContainText('Volume levelling between albums');
    await expect(page.locator('#scan-check')).toHaveValue('5');  // new music looked for every 5 minutes
    await expect(page.locator('#scan-arriving')).toHaveText('');
    await expect(page.locator('[data-settings-sum="updates"]')).toHaveText('1.2.3 · up to date');  // the version, to check an update
    await expect(page.locator('#toast-container .action-toast')).toHaveCount(0);  // no card when up to date
    // the list: each category with a summary of what it holds
    await expect(page.locator('[data-settings-sum="devices"]')).toHaveText('2 devices · a queue per device');
    await expect(page.locator('[data-settings-sum="appearance"]')).toHaveText('Black hifi · default text');
    await expect(page.locator('[data-settings-sum="folders"]')).toContainText('2 folders');
    await expect(page.locator('[data-settings-badge="tidy"]')).toHaveText('1 error');
    await expect(page.locator('[data-settings-sum="services"]')).toHaveText('Discogs: connected as example_listener');
    await expect(page.locator('[data-settings-page="devices"]')).toBeVisible({ visible: isDesktop(page) });  // a desktop shows Devices beside the list
    await page.waitForLoadState('networkidle');
    await expect(page).toHaveScreenshot('settings.png');
    // a device is one line; a tap opens it
    await page.locator('[data-settings-cat="devices"]').click();
    await expect(page).toHaveURL(/#settings\/devices$/);
    const device = page.locator('#settings-devices details').first();
    await expect(device).toContainText('Max volume 50 · levelling on');
    await expect(device.locator('[data-max-label]')).toBeHidden();
    await device.locator('summary').click();
    await expect(device.locator('[data-max-label]')).toBeVisible();
    await page.addStyleTag({ content: '#now-playing, #bottom-nav { display: none !important; }' });  // fixed bars would cover the section
    await expect(page.locator('#settings-devices')).toHaveScreenshot('settings-devices.png');
    await page.reload();
    await expect(page.locator('#settings-devices details').first()).toHaveAttribute('open', '');  // kept in this browser
  });

  test('settings: find a setting by another word, its page opens on it', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#settings');
    await expect(page.locator('[data-settings-sum="devices"]')).toHaveText('2 devices · a queue per device');
    await page.locator('#settings-find').fill('nothing like this');
    await expect(page.locator('#settings-results')).toContainText('No setting matches');
    await page.locator('#settings-find').fill('');
    await expect(page.locator('#settings-results')).toBeHidden();
    await expect(page.locator('#settings-nav')).toBeVisible();
    await page.locator('#settings-find').fill('needles');
    await expect(page.locator('#settings-nav')).toBeHidden();
    await expect(page.locator('.settings-hit')).toHaveCount(4);
    await expect(page.locator('.settings-hit').first()).toContainText('Meter timing');
    await expect(page.locator('.settings-hit').first()).toContainText('Devices');
    await page.addStyleTag({ content: '#now-playing, #bottom-nav { display: none !important; }' });
    await expect(page.locator('#settings-side')).toHaveScreenshot('settings-search.png');
    await page.locator('#settings-find').press('Enter');
    await expect(page).toHaveURL(/#settings\/devices$/);
    const device = page.locator('#settings-devices details').first();
    await expect(device).toHaveAttribute('open', '');  // a device's setting: the device opens
    await expect(device.locator('[data-part="meters"]')).toHaveClass(/settings-glow/);
    await expect(device.locator('[data-part="meters"]')).toBeInViewport();
  });

  test("a phone's top bar: the app's name stays on one line, the device's gives way", async ({ page }) => {
    test.skip(isDesktop(page), 'a phone');
    await mockApi(page);
    await page.route('**/api/renderers', r => r.fulfill({ json: { ...FAKE.RENDERERS, selected: '', renderers: [] } }));
    await page.goto('/#library');
    for (const theme of await page.evaluate(() => WaxDesign.themes.map(t => t.id))) {
      for (const size of ['default', 'larger']) {
        await page.evaluate(([t, s]) => { WaxDesign.apply(t, { save: false }); WaxDesign.setTextSize(s); }, [theme, size]);
        for (const [width, full] of [[360, false], [390, false], [360, true], [390, true]]) {
          await page.setViewportSize({ width, height: 844 });
          const bar = await page.evaluate(async full => {
            const person = document.getElementById('profile-btn');
            document.getElementById('renderer-name').textContent = 'Choose a device';
            person.innerHTML = '<span class="person">S</span>';
            person.classList.toggle('hidden', !full);  // full: several profiles, incognito on, the device asleep
            document.querySelector('#renderer-btn [data-sleep-mark]').classList.toggle('hidden', !full);
            document.getElementById('incognito-btn').classList.toggle('active', full);
            void document.body.offsetWidth;  // the theme's fonts are asked for by a layout only
            await document.fonts.ready;
            const h1 = document.querySelector('body > header h1'), box = id => document.getElementById(id).getBoundingClientRect();
            return { lines: Math.round(h1.offsetHeight / parseFloat(getComputedStyle(h1).lineHeight)), name: box('app-name').right, next: box('incognito-btn').left, end: box('shortcuts-btn').right, device: box('renderer-name').width, button: box('renderer-btn').right, after: box(full ? 'profile-btn' : 'shortcuts-btn').left };
          }, full);
          const where = `${theme}, ${size} text, ${width} wide${full ? ', full' : ''}`;
          expect(bar.lines, where).toBe(1);
          expect(bar.name, where).toBeLessThanOrEqual(bar.next);
          expect(bar.end, where).toBeLessThanOrEqual(width);
          expect(bar.button, where).toBeLessThanOrEqual(bar.after);
          if (!full) expect(bar.device, where).toBeGreaterThan(24);
        }
      }
    }
  });

  test('a copy button at home, where the page is plain http: the older way, on a page and in a dialog', async ({ page, context }) => {
    await context.grantPermissions(['clipboard-read']);
    await page.addInitScript(() => {  // without https there is no navigator.clipboard at all; the test keeps it to look
      window.realClipboard = navigator.clipboard;
      Object.defineProperty(navigator, 'clipboard', { value: undefined });
    });
    await mockApi(page);
    await page.goto('/#settings');
    const copied = () => page.evaluate(() => window.realClipboard.readText());
    await page.evaluate(() => {
      const button = document.createElement('button');
      button.id = 'try-copy';
      button.style.cssText = 'position: fixed; top: 40%; left: 40%; z-index: 9999';
      button.textContent = 'Copy';
      button.onclick = async () => { button.dataset.said = await copyText(button.dataset.text); };
      document.body.append(button);
    });
    const button = page.locator('#try-copy');
    const press = async text => {
      await button.evaluate((b, t) => { b.dataset.text = t; delete b.dataset.said; }, text);
      await button.click();
      await expect(button).toHaveAttribute('data-said', 'true');
      expect(await copied()).toBe(text);
      await expect(button).toBeFocused();
      expect(await page.locator('textarea[aria-hidden]').count()).toBe(0);
    };
    await press('https://music.example.com/auth/callback');
    await page.evaluate(() => {
      AppModal.show('pin-modal');
      document.getElementById('pin-modal').append(document.getElementById('try-copy'));
    });
    await press('/music/An Artist/An Album');
  });

  test('settings: help is one line under the list, found by another word too', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#settings');
    const help = page.locator('#settings-help');
    await expect(help).toBeVisible();
    await expect(help).toHaveAttribute('href', 'https://github.com/eboudrant/wax-player/issues/new/choose');
    await expect(help).toHaveAttribute('rel', /noreferrer/);  // GitHub is not told the address of this server
    await page.locator('#settings-find').fill('problem');
    await expect(page.locator('.settings-hit').first()).toContainText('Help, or tell what does not work');
    await page.locator('#settings-find').press('Enter');
    await expect(help).toHaveClass(/settings-glow/);
    await expect(help).toBeInViewport();  // the list is back, with the line in it
    await expect(page.locator('#settings-results')).toBeHidden();
  });

  test('settings: a phone shows the list, then a page, and Back returns to the list', async ({ page }) => {
    test.skip(isDesktop(page), 'the list stays beside the page on a desktop');
    await mockApi(page);
    await page.goto('/#settings');
    await expect(page.locator('#settings-side')).toBeVisible();
    await expect(page.locator('#settings-pages')).toBeHidden();
    await page.locator('[data-settings-cat="backup"]').click();
    await expect(page.locator('#settings-side')).toBeHidden();
    await expect(page.locator('[data-settings-page="backup"] .settings-back')).toBeVisible();
    await page.locator('[data-settings-page="backup"] .settings-back').click();
    await expect(page).toHaveURL(/#settings$/);
    await expect(page.locator('#settings-side')).toBeVisible();
    await page.locator('[data-settings-cat="tidy"]').click();
    await page.goBack();  // the browser's Back too
    await expect(page.locator('#settings-side')).toBeVisible();
  });

  test('settings: how far the needles go, per device', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#settings/devices');
    await page.locator('#settings-devices summary').first().click();
    const slider = page.locator('#settings-devices input[aria-label^="Meter sensitivity"]').first();
    await expect(slider).toHaveValue('100');
    const saved = page.waitForRequest(r => r.url().endsWith('/api/renderers/meters'));
    await slider.fill('80');
    await expect(page.locator('[data-sensitivity-label]').first()).toBeVisible();
    expect((await saved).postDataJSON()).toEqual({ udn: FAKE.RENDERERS.renderers[0].udn, sensitivity: 80 });
  });

  test('settings: the theme, for the whole app at once', async ({ page }) => {
    await mockApi(page, { status: { theme: 'graphite' } });
    await page.goto('/#settings/devices');
    await expect(page).toHaveURL(/#settings\/devices$/);  // the page stays in the address after loading
    await page.locator('#settings-devices summary').first().click();
    const power = page.locator('#settings-devices label', { hasText: 'Rated power' }).first();
    await expect(power).toBeHidden();  // for the blue meters only
    await page.evaluate(() => { location.hash = '#settings/appearance'; });  // on a phone the list is behind the page
    await expect(page.locator('#theme-select')).toHaveValue('graphite');
    await expect(page.locator('#theme-select option')).toHaveText(['Wax', 'Blue glow', 'Silver hifi', 'Black hifi', 'Graphite', 'Pixel']);
    const saved = page.waitForRequest(r => r.url().endsWith('/api/settings/theme'));
    await page.locator('#theme-select').selectOption('blue-glow');
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'blue-glow');
    expect((await saved).postDataJSON()).toEqual({ theme: 'blue-glow' });
    await expect(page.locator('[data-settings-sum="appearance"]')).toHaveText('Blue glow · default text');
    await page.goBack();  // to Devices: the device is still open
    await expect(power).toBeVisible();
    await expect.poll(() => page.locator('meta[name="theme-color"]').getAttribute('content')).toBe('rgba(5, 5, 6, 1)');  // the browser's bar too
    expect(await page.evaluate(() => localStorage.getItem('wax-design-theme'))).toBe('blue-glow');  // the next visit starts in it
  });

  test('Blue glow: the whole app in black glass and light blue, in Saira', async ({ page }) => {
    await openLibrary(page, { status: { theme: 'blue-glow' } });
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'blue-glow');
    await expect.poll(() => page.evaluate(() => document.fonts.check('700 16px Saira'))).toBe(true);
    expect(await page.evaluate(() => getComputedStyle(document.body).fontFamily)).toMatch(/^Saira/);
    await expect(page).toHaveScreenshot('blue-glow-library.png');
    await page.goto('/#album/1');
    await expect(page.locator('#detail-body h3').first()).toBeVisible();
    await page.waitForLoadState('networkidle');
    await expect(page).toHaveScreenshot('blue-glow-album.png');
    await page.goto('/#settings');
    await expect(page.locator('#theme-select')).toHaveValue('blue-glow');
    await page.waitForLoadState('networkidle');
    await expect(page).toHaveScreenshot('blue-glow-settings.png');
  });

  // the newer themes: a light one and two-tone ones (data-wx-part), their meters (meter-faces.js)
  const NEWER = [
    ['wax', 'Michroma', 'dark', 'black and white, plain, on a device set to light too'],
    ['silver-hifi', 'Michroma', 'silver', 'a light aluminium front, the player and its meters in silver too'],
    ['black-hifi', 'Michroma', 'amber', 'the same receiver in black, the play button in gold'],
    ['graphite', 'Montserrat', 'dark', 'a black screen in a grey case, the dark meters first'],
    ['pixel', 'Press Start 2P', 'pixel', 'charcoal, white, one pixel font at three quarters of the size, a pixel needle'],
  ];
  for (const [theme, font, face, what] of NEWER) {
    test(`${theme}: ${what}`, async ({ page }) => {
      await page.emulateMedia({ colorScheme: 'light' });  // no theme goes by it: the tests' device is set to dark
      await openLibrary(page, { status: { theme } });
      await expect(page.locator('html')).toHaveAttribute('data-theme', theme);
      await expect.poll(() => page.evaluate(f => document.fonts.check(`16px "${f}"`), font)).toBe(true);
      await page.evaluate(() => document.fonts.ready);
      await expect(page).toHaveScreenshot(`${theme}-library.png`);
      await page.goto('/#album/1');
      await expect(page.locator('#detail-body h3').first()).toBeVisible();
      await page.waitForLoadState('networkidle');
      await expect(page).toHaveScreenshot(`${theme}-album.png`);
      await page.goto('/?now');
      await expect(page.locator('#npf-seek')).toHaveClass(/wave/);
      await expect(page.locator('#np-full')).toHaveClass(new RegExp(`face-${face}`));
      await page.mouse.move(0, 0);
      await page.evaluate(() => document.activeElement?.blur());
      await expect(page).toHaveScreenshot(`${theme}-now-playing.png`, { maxDiffPixels: 12000 });  // the needles move with the music
      await page.locator('#npf-stage-btn').click();
      await page.mouse.move(0, 0);
      await expect(page.locator('#npf-stage .npf-meter').first()).toHaveAttribute('data-face', face);
      await expect(page).toHaveScreenshot(`${theme}-meters.png`, { maxDiffPixels: 12000 });
    });
  }

  test("Wax is black, whatever the device's own setting is", async ({ page }) => {
    await openLibrary(page, { status: { theme: 'wax' } });
    const seen = () => page.evaluate(() => [getComputedStyle(document.body).backgroundColor, getComputedStyle(document.getElementById('now-playing')).backgroundColor,
      document.querySelector('meta[name="theme-color"]').content.replace(/, 1\)$/, ')').replace('rgba', 'rgb'), getComputedStyle(document.getElementById('sort-select')).colorScheme]);
    for (const colorScheme of ['light', 'dark']) {
      await page.emulateMedia({ colorScheme });
      expect(await seen(), colorScheme).toEqual(['rgb(17, 17, 17)', 'rgb(17, 17, 17)', 'rgb(17, 17, 17)', 'dark']);
    }
  });

  test('every meter face fills the same frame: the same box for the meters in every theme', async ({ page }) => {
    const boxes = {};
    for (const theme of ['blue-glow', 'silver-hifi', 'graphite', 'pixel']) {
      await mockApi(page, { status: { theme } });
      await page.addInitScript(() => localStorage.setItem('wp.npStage', 'meters'));
      await page.goto('/?now');
      await expect(page.locator('#npf-stage .npf-meter').first()).toBeVisible();
      await page.waitForTimeout(300);
      const b = await page.locator('#npf-stage .npf-meter').first().boundingBox();
      boxes[theme] = [Math.round(b.width), Math.round(b.height)];
    }
    expect(new Set(Object.values(boxes).map(String)).size, JSON.stringify(boxes)).toBe(1);
  });

  test('Graphite: Meters dark or light, kept with the theme on the server, for this theme only', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#settings/appearance');
    await expect(page.locator('#settings-meter-look')).toBeHidden();  // Black hifi has one face
    await page.locator('#theme-select').selectOption('graphite');
    await expect(page.locator('#settings-meter-look')).toBeVisible();
    await expect(page.locator('#meter-look-select option')).toHaveText(['Dark', 'Light']);
    await expect(page.locator('#meter-look-select')).toHaveValue('dark');
    await expect(page.locator('[data-settings-sum="appearance"]')).toHaveText('Graphite · dark meters · default text');
    const saved = page.waitForRequest(r => r.url().endsWith('/api/settings/theme') && 'meters' in (r.postDataJSON() || {}));
    await page.locator('#meter-look-select').selectOption('light');
    expect((await saved).postDataJSON()).toEqual({ meters: 'light' });
    await expect(page.locator('html')).toHaveAttribute('data-meters', 'light');
    await expect(page.locator('[data-settings-sum="appearance"]')).toHaveText('Graphite · light meters · default text');
    await page.goto('/?now');  // the server said light: the screen opens with it
    await expect(page.locator('#np-full')).toHaveClass(/face-light/);
    await page.locator('#npf-stage-btn').click();
    await page.mouse.move(0, 0);
    await expect(page.locator('#npf-stage .npf-meters')).toHaveScreenshot('meters-graphite-light.png', { maxDiffPixels: 6000 });
    await page.evaluate(() => WaxDesign.apply('black-hifi'));
    await expect(page.locator('#np-full')).toHaveClass(/face-amber/);  // the look is Graphite's: Black hifi keeps its own face
  });

  test("the cover's colour: behind what plays and in the album's details, the buttons keep the theme's", async ({ page }) => {
    const track = color => ({ track: { ...FAKE.player().track, cover_color: color } });
    let color = '#3f5f9e';
    await mockApi(page, { status: { cover_colors: 'slight' } });
    await page.route('**/api/player', r => r.fulfill({ json: FAKE.player(track(color)) }));
    await page.addInitScript(() => localStorage.setItem('wp.npSide', 'details'));
    await page.goto('/?now');
    const full = page.locator('#np-full'), details = page.locator('#npf-details');
    const token = (l, name) => l.evaluate((el, n) => WaxDesign.token(el, n), name);
    await expect(full).toHaveAttribute('data-cover-color', '');
    await expect(page.locator('#npf-d-about')).not.toBeEmpty();
    const theirs = await page.evaluate(() => { const el = document.getElementById('npf-play'); return [WaxDesign.token(el, 'primary'), WaxDesign.token(el, 'danger')]; });
    expect(await token(details, 'primary')).not.toBe(theirs[0]);
    await page.mouse.move(0, 0);
    await page.waitForTimeout(1000);  // the colour has come
    await expect(page.locator('.npf-bg')).toHaveCSS('opacity', '0');
    await expect(page).toHaveScreenshot('cover-colour-details.png', { maxDiffPixels: 6000 });  // the needles move
    color = '';  // a black and white cover next: the theme's own again, all of it
    await expect(full).not.toHaveAttribute('data-cover-color', '', { timeout: 10000 });
    expect(await token(details, 'primary')).toBe(theirs[0]);
    expect(await token(full, 'surface')).toBe(await page.evaluate(() => { const el = document.createElement('div'); el.dataset.wxPart = 'now'; document.body.append(el); const v = WaxDesign.token(el, 'surface'); el.remove(); return v; }));
    await expect(page.locator('.npf-bg')).toHaveCSS('opacity', '0');  // and no blurred picture instead
    color = null;  // one whose colour nobody knows: its picture, blurred
    await expect(full).not.toHaveClass(/cover-tint/, { timeout: 10000 });
    await expect(page.locator('.npf-bg')).not.toHaveCSS('opacity', '0');
  });

  test("the cover's colour is a choice of the profile: Off, Slight, More", async ({ page }) => {
    await mockApi(page, { status: { cover_colors: 'slight' }, player: { track: { ...FAKE.player().track, cover_color: '#3f5f9e' } } });
    await page.goto('/#settings/appearance');
    const select = page.locator('#cover-colors-select'), bar = page.locator('#now-playing');
    await expect(select.locator('option')).toHaveText(['Off', 'Slight', 'More']);
    await expect(select).toHaveValue('slight');
    await expect(bar).toHaveAttribute('data-cover-color', '');
    const slight = await bar.evaluate(el => WaxDesign.token(el, 'surface'));
    const saved = page.waitForRequest(r => r.url().endsWith('/api/settings/theme') && r.method() === 'POST');
    await select.selectOption('more');
    expect((await saved).postDataJSON()).toEqual({ cover_colors: 'more' });
    expect(await bar.evaluate(el => WaxDesign.token(el, 'surface'))).not.toBe(slight);
    await select.selectOption('off');
    await expect(bar).not.toHaveAttribute('data-cover-color', '');
    await page.reload();
    await expect(select).toHaveValue('off');  // the server kept it
    await page.goto('/?now');
    await expect(page.locator('.npf-bg')).not.toHaveCSS('opacity', '0');  // as before: the cover itself, blurred
  });

  test('text size: this browser only, every text bigger, the spacing kept', async ({ page }) => {
    const sent = [];
    await mockApi(page);
    // Settings looks for a new version, and a new browser says that it is there
    page.on('request', r => { if (r.method() === 'POST' && !/\/api\/(update\/check|browser\/sync)$/.test(r.url())) sent.push(r.url()); });
    await page.goto('/#settings/appearance');
    await expect(page.locator('#text-size-select option')).toHaveText(['Small', 'Default', 'Large', 'Larger']);
    await expect(page.locator('#text-size-select')).toHaveValue('default');
    await page.locator('#text-size-select').selectOption('larger');
    await expect.poll(() => page.evaluate(() => document.documentElement.style.getPropertyValue('--wx-text-scale'))).toBe('1.3');
    expect(await page.evaluate(() => localStorage.getItem('wax-design-text-size'))).toBe('larger');
    expect(sent, 'nothing sent: the size is this browser\'s').toEqual([]);
    await page.goto('/#library');
    await expect(page.locator('#library-grid > *').first()).toBeVisible();
    await page.waitForLoadState('networkidle');
    await expect(page).toHaveScreenshot('text-larger-library.png');
    await page.goto('/?now');
    await expect(page.locator('#npf-seek')).toHaveClass(/wave/);
    await page.mouse.move(0, 0);
    await page.evaluate(() => document.activeElement?.blur());
    // the device's name is cut, it never covers the buttons beside it
    const [left, device, right] = await Promise.all(['#npf-details-btn', '#npf-device', '#npf-stage-btn'].map(s => page.locator(s).boundingBox()));
    expect(device.x).toBeGreaterThanOrEqual(left.x + left.width);
    expect(device.x + device.width).toBeLessThanOrEqual(right.x);
    await expect(page).toHaveScreenshot('text-larger-now-playing.png', { maxDiffPixels: 12000 });  // the needles move
  });

  test('a theme chosen while the status is on its way stays', async ({ page }) => {
    await mockApi(page);
    let answer;
    const held = new Promise(r => { answer = r; });
    await page.route('**/api/status', async r => { await held; await r.fulfill({ json: { albums: 1, tracks: 1, music_dir: '/music', scan: {}, theme: 'black-hifi', meters: 'dark', version: '1.2.3' } }); }, { times: 1 });
    await page.goto('/#settings/appearance');
    await page.locator('#theme-select').selectOption('graphite');
    const old = page.waitForResponse('**/api/status');
    answer();
    await (await old).finished();
    await page.evaluate(() => new Promise(r => setTimeout(r, 100)));
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'graphite');
  });

  test('the look comes from wax-player only, and only the fonts of the theme shown', async ({ page }) => {
    const others = [], fonts = [];
    page.on('request', r => {
      const url = new URL(r.url());
      if (/^https?:$/.test(url.protocol) && url.origin !== new URL(page.url()).origin && page.url() !== 'about:blank') others.push(r.url());
      if (url.pathname.endsWith('.woff2') && !url.pathname.includes('bootstrap-icons')) fonts.push(url.pathname.split('/').pop());
    });
    await mockApi(page);
    await page.goto('/#settings/appearance');
    await expect(page.locator('#theme-select')).toBeVisible();
    await expect.poll(() => page.evaluate(() => document.fonts.check('16px Barlow') && document.fonts.check('16px Michroma'))).toBe(true);
    await expect.poll(() => fonts.length).toBeGreaterThan(0);
    expect(fonts.filter(f => !/^(barlow|michroma)/.test(f))).toEqual([]);  // Black hifi's
    await page.locator('#theme-select').selectOption('blue-glow');
    await expect.poll(() => fonts.some(f => f.startsWith('saira'))).toBe(true);
    expect(await page.evaluate(() => getComputedStyle(document.querySelector('#view-settings h2')).fontFamily)).toMatch(/^Saira/);
    expect(new Set(fonts).size).toBe(fonts.length);  // each one once
    expect(others).toEqual([]);
  });

  test('settings: how often new music is looked for, and what is arriving', async ({ page }) => {
    let sent = null;
    const arriving = { ...FAKE.LIBRARIES.scan, arriving: { folders: 2, albums: [1] } };
    await mockApi(page, { status: { scan: arriving } });
    await page.route('**/api/libraries', route => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ ...FAKE.LIBRARIES, scan: arriving }) }));
    await page.route('**/api/settings/scan_check', route => {
      sent = route.request().postDataJSON();
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ scan: { ...arriving, check_min: sent.minutes } }) });
    });
    await page.goto('/#settings/folders');
    await expect(page.locator('#scan-arriving')).toHaveText('New music arriving in 2 folders: each track is added once its copy is done.');
    await page.locator('#scan-check').selectOption('15');
    await expect.poll(() => sent).toEqual({ minutes: 15 });
    await page.locator('#scan-check').selectOption('0');
    await expect.poll(() => sent).toEqual({ minutes: 0 });
  });

  test('the line under the top bar says what a scan does', async ({ page }) => {
    const idle = FAKE.LIBRARIES.scan;
    const scan = { ...idle, running: true, phase: 'walking', total: 0, done: 0, started_at: idle.started_at + 500 };
    const status = { albums: 1200, tracks: 12000, scan };
    await page.clock.install();
    await mockApi(page);
    await page.route('**/api/status', r => r.fulfill({ json: { music_dir: '/music', version: '1.2.3', ...status } }));
    await page.goto('/');
    const line = page.locator('#scan-progress'), says = line.locator('.scan-say');
    const badge = page.locator('#nav-badge'), small = line.locator('.scan-now');
    await expect(badge).toHaveText('1,200 albums');
    await page.clock.runFor(1600);
    await expect(line).toBeHidden();  // nothing of a scan that is over in a moment
    await page.clock.runFor(2000);
    await expect(line).toHaveAttribute('aria-label', 'Looking for new music');
    await expect(badge).toHaveText('Looking for new music');
    await expect(says).toBeHidden();
    Object.assign(scan, { phase: 'reading tags', total: 12000, done: 1000 });
    await page.clock.runFor(2000);
    await expect(line).toHaveAttribute('aria-label', 'Reading your music: 1,000 of 12,000 files');
    scan.done = 2400;
    await page.clock.fastForward(90000);
    await page.clock.runFor(2000);
    await page.clock.runFor(2000);
    await expect(line).toHaveAttribute('aria-label', /^Reading your music: 2,400 of 12,000 files, about \d+ minutes left$/);
    await expect(badge).toHaveText('Reading your music: 2,400 of 12,000 files');
    await expect(small).toHaveText('Reading your music: 2,400 of 12,000 files');
    await expect(isDesktop(page) ? badge : small).toBeVisible();
    await expect(isDesktop(page) ? small : badge).toBeHidden();
    expect(await (isDesktop(page) ? badge : small).evaluate(el => el.scrollWidth <= el.clientWidth && el.getClientRects().length === 1), 'whole, on one line').toBe(true);
    expect((await line.boundingBox()).height).toBeGreaterThanOrEqual(isDesktop(page) ? 16 : 24);
    const top = await page.locator('#app-name').boundingBox(), at = await line.boundingBox();
    expect(at.y, 'nothing of the top bar lies under it').toBeGreaterThanOrEqual(top.y + top.height - 1);

    if (!isDesktop(page)) {  // nothing moves for the small line, and what stays at the top goes on behind it
      const tabs = page.locator('#view-library section.sticky'), y = async () => (await tabs.locator('> *').first().boundingBox()).y;
      const shown = await y();
      expect(await page.evaluate(() => { const l = document.getElementById('scan-progress'); l.classList.add('hidden'); const at = document.querySelector('#view-library section.sticky > *').getBoundingClientRect().y; l.classList.remove('hidden'); return at; })).toBe(shown);
      await page.evaluate(() => scrollTo(0, 400));
      expect(await y()).toBeGreaterThanOrEqual((await small.boundingBox()).y + (await small.boundingBox()).height - 1);
      await page.evaluate(() => scrollTo(0, 0));
    }
    await line.click();  // a tap, or with the mouse
    await expect(says).toBeVisible();
    await expect(says).toHaveText(/^Reading your music: 2,400 of/);
    await expect(small).toBeHidden();  // not both at one place
    const box = await says.boundingBox(), width = page.viewportSize().width;
    expect(box.x >= 0 && box.x + box.width <= width, `inside the window: ${JSON.stringify(box)}`).toBe(true);
    expect(await says.evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true);
    await page.mouse.move(width / 2, 500);
    await expect(says).toBeVisible();  // it stays until a tap elsewhere
    await page.keyboard.press('Escape');
    await expect(says).toBeHidden();

    Object.assign(scan, { phase: 'grouping albums' });  // done and total are still those of the reading
    await page.clock.runFor(2000);
    await expect(line).toHaveAttribute('aria-label', 'Sorting the albums');
    await expect(badge).toHaveText('Sorting the albums');
    await line.click();

    Object.assign(scan, { running: false, phase: 'idle', finished_at: scan.started_at + 900 });
    await page.clock.runFor(2000);
    await expect(says).toBeVisible();
    await expect(says).toHaveText('Your music is up to date: 1,200 albums');
    await expect(page.locator('#scan-over')).toHaveText('Your music is up to date: 1,200 albums');
    await expect(badge).toHaveText('1,200 albums');
    await page.clock.runFor(7000);
    await expect(line).toBeHidden();
  });

  test('the words of a scan have room at every width', async ({ page }) => {
    const scan = { ...FAKE.LIBRARIES.scan, running: true, phase: 'reading tags', total: 112000, done: 102400 };
    await page.clock.install();
    await mockApi(page, { status: { albums: 1200, scan } });
    await page.goto('/');
    await page.clock.runFor(4000);
    await expect(page.locator('#nav-badge')).toHaveText(/^Reading your music/);
    for (const width of [1100, 960, 959, 820, 768, 767, 640, 360]) {
      await page.setViewportSize({ width, height: 800 });
      const badge = page.locator('#nav-badge'), small = page.locator('.scan-now'), one = width >= 960 ? badge : small;
      await expect(one).toBeVisible();
      await expect(width >= 960 ? small : badge).toBeHidden();
      expect(await one.evaluate(el => el.scrollWidth <= el.clientWidth && el.clientHeight < 30), `${width}: whole, on one line`).toBe(true);
    }
  });

  test('a scan that stops at once says why, and a server that is gone says nothing', async ({ page }) => {
    const scan = { ...FAKE.LIBRARIES.scan };
    let gone = false, asked = 0;
    await page.clock.install();
    await mockApi(page);
    await page.route('**/api/status', r => { asked++; return gone ? r.abort() : r.fulfill({ json: { music_dir: '/music', version: '1.2.3', albums: 90, tracks: 900, scan } }); });
    await page.goto('/');
    const line = page.locator('#scan-progress'), says = line.locator('.scan-say'), badge = page.locator('#nav-badge');
    await expect.poll(() => asked).toBeGreaterThan(0);
    await page.clock.runFor(500);
    const fails = async () => { Object.assign(scan, { phase: 'error', error: 'music folder not found: /music', finished_at: scan.finished_at + 60 }); await page.clock.fastForward(16000); await page.clock.runFor(500); };
    await fails();  // nobody saw it go on
    await expect(says).toBeVisible();
    await expect(says).toHaveText('The scan stopped: music folder not found: /music');
    await page.clock.runFor(7000);
    await expect(line).toBeHidden();
    await fails();
    await expect(line).toBeHidden();  // the same once more, each hour
    await page.evaluate(() => startScan());
    await page.clock.runFor(1000);
    await fails();
    await expect(says).toBeVisible();  // asked for: told again
    await page.clock.runFor(7000);

    Object.assign(scan, { running: true, phase: 'walking', error: '', started_at: scan.finished_at + 60 });
    await page.clock.fastForward(16000);
    await page.clock.runFor(4000);
    await expect(line).toBeVisible();
    gone = true;
    await page.clock.runFor(2500);
    await expect(line).toBeHidden();
    await expect(badge).toHaveText('Offline');
    gone = false;
    await page.clock.runFor(5500);
    await expect(line).toBeVisible();
    await line.focus();
    await page.keyboard.press('Enter');
    await expect(says).toBeVisible();
    await page.keyboard.press('Enter');
    await expect(says).toBeHidden();
  });

  test('an empty library says what the first scan does, once and with the time', async ({ page }) => {
    const scan = { ...FAKE.LIBRARIES.scan, running: true, phase: 'reading tags', total: 12000, done: 1000 };
    await page.clock.install();
    await mockApi(page, { albums: [], status: { albums: 0, tracks: 0, scan } });
    await page.goto('/');
    const middle = page.locator('#library-empty-subtitle');
    await expect(middle).toHaveText('Reading your music: 1,000 of 12,000 files');
    await page.clock.runFor(4000);
    scan.done = 2400;
    await page.clock.fastForward(95000);
    await page.clock.runFor(2000);
    await expect(middle).toHaveText(/^Reading your music: 2,400 of 12,000 files\nAbout \d+ minutes left$/, { useInnerText: true });
    await expect(page.locator('#nav-badge')).toBeHidden();
    await expect(page.locator('.scan-now')).toBeHidden();
    await expect(page.locator('#scan-progress')).toBeVisible();  // the line itself stays
  });

  test('a short scan that nobody looked at ends without a word, one that broke off tells it once', async ({ page }) => {
    const idle = FAKE.LIBRARIES.scan;
    const scan = { ...idle };
    let n = 0;
    await page.clock.install();
    await mockApi(page);
    await page.route('**/api/status', r => r.fulfill({ json: { music_dir: '/music', version: '1.2.3', albums: 90, tracks: 900, scan } }));
    await page.goto('/');
    const line = page.locator('#scan-progress');
    const goes = async end => {
      const began = idle.finished_at + 1000 * ++n;
      Object.assign(scan, { running: true, phase: 'walking', started_at: began, error: '' });
      await page.clock.fastForward(16000);
      await page.clock.runFor(4000);
      await expect(line).toBeVisible();
      Object.assign(scan, { running: false, phase: 'idle', finished_at: began + 5, ...end });
      await page.clock.runFor(1600);
    };
    await expect(line).toBeHidden();
    await goes({});
    await expect(line).toBeHidden();
    const broken = { phase: 'error', error: 'music folder not found: /music' };
    await goes(broken);
    await expect(line.locator('.scan-say')).toHaveText('The scan stopped: music folder not found: /music');
    await line.click();  // a tap closes it
    await expect(line).toBeHidden();
    await goes(broken);
    await expect(line).toBeHidden();
  });

  test('settings: the music files that a scan left out, by kind', async ({ page }) => {
    let kinds = { OGG: 12, M4A: 1200 };
    const scan = () => ({ ...FAKE.LIBRARIES.scan, changes: { ...FAKE.LIBRARIES.scan.changes, left_out: kinds } });
    await mockApi(page);
    await page.route('**/api/libraries', route => route.fulfill({ json: { ...FAKE.LIBRARIES, scan: scan() } }));
    const said = page.locator('#settings-left-out');
    const open = async () => { await page.goto('/#library'); await page.goto('/#settings/folders'); await page.reload(); };
    await open();
    await expect(said).toHaveText('1,212 music files were left out: 1,200 M4A, 12 OGG.');
    kinds = { M4A: 200, OGG: 12, DSF: 9, WMA: 8, APE: 6 };
    await open();
    await expect(said).toHaveText('235 music files were left out: 200 M4A, 12 OGG, 9 DSF and 14 others.');
    kinds = { M4A: 1 };
    await open();
    await expect(said).toHaveText('1 music file was left out (M4A).');
    kinds = undefined;
    await open();
    await expect(page.locator('#settings-scan')).toContainText('Last scan');
    await expect(said).toBeHidden();
  });

  test('an empty library says which music files were left out', async ({ page }) => {
    const scan = { ...FAKE.LIBRARIES.scan, changes: { files: 0, albums: 0, left_out: { ALAC: 8, OGG: 3 } } };
    await mockApi(page, { status: { albums: 0, tracks: 0, scan } });
    await page.route(/\/api\/albums(\?.*)?$/, route => route.fulfill({ json: [] }));
    await page.goto('/#library');
    await expect(page.locator('#library-empty')).toBeVisible();
    await expect(page.locator('#library-empty-subtitle')).toHaveText('11 music files were left out: 8 ALAC, 3 OGG. Wax Player reads FLAC, MP3, WAV, AIFF and AAC (.m4a).');
    scan.error = '1 file could not be read';  // something to say, with a scan that ended well
    await page.reload();
    await expect(page.locator('#library-empty-subtitle')).toHaveText('11 music files were left out: 8 ALAC, 3 OGG. Wax Player reads FLAC, MP3, WAV, AIFF and AAC (.m4a). 1 file could not be read');
    scan.phase = 'error';
    await page.reload();
    await expect(page.locator('#library-empty-subtitle')).toHaveText('Scan failed: 1 file could not be read');
  });

  test('a dialog: it has a name, Tab stays in it, and the focus goes back where it was', async ({ page }) => {
    await mockApi(page, { live: true });
    await page.goto('/#album/1');
    await page.waitForLoadState('networkidle');
    const focused = () => page.evaluate(() => {
      const el = document.activeElement;
      return { in: el.closest('.app-modal')?.id || '', id: el.id };
    });
    const edit = page.locator('button[data-on-click^="AlbumEdit.open"]').first();
    await edit.focus();
    await page.keyboard.press('Enter');
    const dialog = page.getByRole('dialog', { name: 'Edit album' });
    await expect(dialog).toBeVisible();
    await expect(dialog).toHaveAttribute('aria-modal', 'true');
    expect(await focused()).toEqual({ in: 'details-modal', id: 'details-modal' });

    const stops = new Set();
    for (let i = 0; i < 30; i++) {  // more than there are: round and round
      await page.keyboard.press(i < 15 ? 'Tab' : 'Shift+Tab');
      expect((await focused()).in).toBe('details-modal');
      stops.add(await page.evaluate(() => document.activeElement.outerHTML.slice(0, 80)));
    }
    expect(stops.size).toBeGreaterThan(4);
    await page.evaluate(() => document.activeElement.blur());  // what had the focus is drawn again: Tab still finds the dialog
    await page.keyboard.press('Tab');
    expect((await focused()).in).toBe('details-modal');

    await page.locator('#edit-cover-change').focus();  // a dialog over the dialog
    await page.keyboard.press('Enter');
    await expect(page.getByRole('dialog', { name: 'Choose a cover' })).toBeVisible();
    expect((await focused()).in).toBe('cover-modal');
    await page.keyboard.press('Escape');
    expect(await focused()).toEqual({ in: 'details-modal', id: 'edit-cover-change' });
    await page.keyboard.press('Escape');
    await expect(dialog).toBeHidden();
    await expect(edit).toBeFocused();
  });

  test('every control has a name, and the heart says whether it is on', async ({ page }) => {
    // what a screen reader gets: no control without a name, no icon read as a character. A field's placeholder is no name
    const nameless = async () => [
      ...(await page.locator('body').ariaSnapshot()).split('\n').filter(l => /[\ue000-\uf8ff]|^\s*- (button|link|textbox|combobox|searchbox|slider|checkbox|spinbutton)( \[[^\]]*\])*:?$/.test(l)),
      ...await page.evaluate(() => [...document.querySelectorAll('input[placeholder]')]
        .filter(el => el.checkVisibility({ visibilityProperty: true }) && !el.getAttribute('aria-label') && !el.labels.length && !el.title).map(el => el.outerHTML.slice(0, 120))),
    ];
    await mockApi(page, { live: true });
    await page.goto('/#album/1');
    await page.waitForLoadState('networkidle');
    const found = {};
    found.album = await nameless();
    const heart = page.locator('#detail-body .track-row .heart-btn').first();
    await expect(heart).toHaveAttribute('aria-pressed', 'false');
    await heart.click();
    await expect(heart).toHaveAttribute('aria-pressed', 'true');
    await expect(heart).toHaveAccessibleName(/^Like ./);
    await page.evaluate(() => openCoverPicker());
    found.covers = await nameless();
    await page.keyboard.press('Escape');
    for (const place of ['#library', '#stats', '#now', ...['devices', 'appearance', 'folders', 'tidy', 'history', 'services', 'backup', 'updates'].map(p => `#settings/${p}`)]) {
      await page.goto(`/${place}`);
      await page.waitForLoadState('networkidle');
      found[place] = await nameless();
    }
    expect(Object.entries(found).filter(([, bad]) => bad.length)).toEqual([]);
  });

  test('the keyboard alone: from the wall into an album, a track played, and back to the same card', async ({ page }) => {
    await mockApi(page, { live: true });
    const sent = [];
    page.on('request', r => { if (r.method() === 'POST') sent.push([new URL(r.url()).pathname, r.postDataJSON()]); });
    await page.goto('/#library');
    await expect(page.locator('#library-grid > *').first()).toBeVisible();
    await page.waitForLoadState('networkidle');
    const cardAt = () => page.evaluate(() => [...document.querySelectorAll('#library-grid > *')].indexOf(document.activeElement.closest('[data-album-id]')));
    await page.locator('#library-grid [data-act="row"]').first().focus();
    const columns = await page.evaluate(() => getComputedStyle(document.getElementById('library-grid')).gridTemplateColumns.split(' ').length);
    await page.keyboard.press('ArrowRight');
    expect(await cardAt()).toBe(1);
    await page.keyboard.press('ArrowDown');
    expect(await cardAt()).toBe(1 + columns);
    await page.keyboard.press('End');
    expect(await cardAt()).toBe(await page.locator('#library-grid > *').count() - 1);
    await page.keyboard.press('Home');
    expect(await cardAt()).toBe(0);
    await page.keyboard.press('ArrowRight');
    await page.keyboard.press('Tab');  // the play button of the same card, then out of the wall
    await expect(page.locator('#library-grid .album-play').nth(1)).toBeFocused();
    expect(await cardAt()).toBe(1);
    await page.keyboard.press('Tab');
    expect(await cardAt()).toBe(-1);
    expect(await page.evaluate(() => document.activeElement !== document.body)).toBe(true);
    await page.keyboard.press('Shift+Tab');  // and back in, where it was
    expect(await cardAt()).toBe(1);
    await expect(page.locator('#library-grid > *').nth(1)).toHaveCSS('outline-style', 'solid');

    await page.keyboard.press('Enter');
    await expect(page.locator('#detail-body .track-row').first()).toBeVisible();
    await expect(page.locator('#detail-body .album-back')).toBeFocused();
    const id = Number(new URL(page.url()).hash.split('/')[1]);
    await page.locator('#detail-body .track-row [data-act]').first().focus();
    await page.keyboard.press('ArrowDown');
    await expect(page.locator('#detail-body .track-row').nth(1).locator('.track-dots')).toHaveCSS('opacity', '1');
    sent.length = 0;
    await page.keyboard.press('Space');
    await expect.poll(() => sent.map(s => s[1])).toContainEqual(expect.objectContaining({ album_id: id, index: 1 }));
    await page.keyboard.press('Escape');
    await expect(page.locator('#view-library')).toBeVisible();
    expect(await cardAt()).toBe(1);
  });

  test('the keyboard in the queue: opened, a track moved with the focus on it, closed again', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#library');
    const queue = await page.evaluate(() => fetch('/api/player/queue').then(r => r.json()));
    await page.route('**/api/player/queue', r => r.fulfill({ json: queue }));
    await page.route('**/api/player/queue/move', r => {
      const { pos, to } = r.request().postDataJSON();
      queue.items.splice(to, 0, queue.items.splice(pos, 1)[0]);
      queue.items.forEach((it, i) => { it.pos = i; });
      queue.version += 1;
      return r.fulfill({ json: { ok: true } });
    });
    await page.waitForLoadState('networkidle');
    await page.locator('#np-queue').focus();
    await page.keyboard.press('Enter');
    await expect(page.locator('#drawer-tab-queue')).toBeFocused();
    const rows = page.locator('#queue-list .queue-row');
    await expect(rows.nth(2)).toBeVisible();
    const title = await rows.nth(1).locator('.queue-title').innerText();
    await rows.nth(1).locator('.queue-title').focus();
    const down = rows.nth(1).locator('button[title="Move down"]');
    for (let i = 0; i < 4 && !(await down.evaluate(b => b === document.activeElement)); i++) await page.keyboard.press('Tab');
    await expect(down).toBeFocused();
    await page.keyboard.press('Enter');
    await expect(rows.nth(2).locator('.queue-title')).toHaveText(title);
    await expect(rows.nth(2).locator('button[title="Move down"]')).toBeFocused();  // drawn again: the same button of the same track
    const last = await rows.count() - 1;
    for (let i = 2; i < last; i++) {
      await page.keyboard.press('Enter');
      await expect(rows.nth(i + 1).locator('.queue-title')).toHaveText(title);
    }
    await expect(rows.nth(last).locator('[data-act="row"]')).toBeFocused();  // no further down: on the track, never on "Remove"
    await page.keyboard.press('Escape');
    await expect(page.locator('#np-queue')).toBeFocused();
  });

  test('the drawer: its titles fit beside the close button in every theme and text size, Clear is beside what it clears', async ({ page }, info) => {
    await mockApi(page);
    await page.goto('/#library');
    await page.waitForLoadState('networkidle');
    await page.evaluate(() => openQueue());
    await expect(page.locator('#queue-list .queue-section', { hasText: 'Up next' }).locator('#queue-more')).toBeVisible();
    for (const width of info.project.name === 'mobile' ? [320, 390] : [1280]) {
      await page.setViewportSize({ width, height: 800 });
      for (const theme of await page.evaluate(() => WaxDesign.themes.map(t => t.id))) {
        for (const scale of [1, 1.3]) {
          const room = await page.evaluate(async ([t, k]) => {
            document.documentElement.dataset.theme = t;
            document.documentElement.style.setProperty('--wx-text-scale', k);
            await document.fonts.ready;
            await new Promise(r => setTimeout(r, 50));
            await document.fonts.ready;
            return document.querySelector('.drawer-head .detail-overlay-btn').getBoundingClientRect().left - document.getElementById('drawer-tab-queue').getBoundingClientRect().right;
          }, [theme, scale]);
          expect(room, `${width} px, ${theme}, text ${scale}`).toBeGreaterThan(4);
        }
      }
    }
    await page.locator('#drawer-tab-history').click();
    await expect(page.locator('#queue-more')).toBeHidden();
  });

  test('the keyboard in a search: a track found is reached from the box, its album too; a mouse sees no ring', async ({ page }) => {
    await openLibrary(page, { live: true });
    await page.locator('#filter-input').fill('paper');
    const row = page.locator('#library-tracks .queue-row').first();
    await expect(row).toBeVisible();
    await row.locator('[data-act="row"]').focus();
    await page.keyboard.press('Tab');
    await expect(row.locator('a.wx-link')).toBeFocused();
    await page.keyboard.press('Enter');
    await expect(page).toHaveURL(/#album\/\d+/);
    await page.goBack();
    await page.locator('#filter-input').fill('');
    await page.locator('#library-grid > *').first().hover();
    await page.mouse.down();
    await expect(page.locator('#library-grid > *').first()).toHaveCSS('outline-style', 'none');
    await page.mouse.up();
  });

  test('settings: an album recognised in another folder, with a link to it', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#settings/tidy');
    const row = page.locator('#settings-moved');
    await expect(row.locator('li')).toHaveCount(1);
    await expect(row).toHaveScreenshot('moved-folders.png');
    await row.locator('a').click();
    await expect(page).toHaveURL(/#album\/\d+/);
  });

  test('settings: duplicate albums, reviewed in a dialog, cleaned up by hand', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#settings/tidy');
    await expect(page.locator('#duplicates-summary')).toHaveText('Duplicate albums: 1 error, 2 warnings');
    await page.locator('#duplicates-review').click();
    await expect(page.locator('#duplicates-body')).toContainText('Same folder');
    await expect(page.locator('#duplicates-body')).toContainText('one album whose tags disagree');
    await expect(page.locator('#duplicates-body')).toContainText('Nothing to remove: give every track album Night Ferry and artist Mara Lindqvist');
    await expect(page.locator('#duplicates-body > div').first().locator('button', { hasText: 'Fix…' })).toHaveCount(0);
    await expect(page.locator('#duplicates-body')).toContainText('same files');
    await expect(page.locator('#duplicates-body')).toContainText('can remove');
    await expect(page.locator('#duplicates-bar')).toContainText('Fix selected');
    await page.waitForLoadState('networkidle');  // the covers
    await expect(page.locator('#duplicates-modal .app-modal-content')).toHaveScreenshot('duplicates.png');
  });

  test('review: a typed title counts with quotes of either kind', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#settings/tidy');
    await expect(page.locator('#duplicates-review')).toBeVisible();
    await page.evaluate(() => { document.getElementById('remove-body').innerHTML = ''; _confirmStep2("Don't Look", 'Move', () => {}); });
    const typed = title => page.evaluate(v => {
      const input = document.getElementById('remove-typed');
      input.value = v;
      input.dispatchEvent(new Event('input'));
      return !Locked.is(document.getElementById('remove-go'));
    }, title);
    expect(await typed('don\u2019t look')).toBe(true);
    expect(await typed("Don't Look ")).toBe(true);
    expect(await typed('Dont Look')).toBe(false);
  });

  test('settings: fixing several duplicates selected, confirmed with REMOVE n', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#settings/tidy');
    await page.addStyleTag({ content: '#toast-container { display: none !important; }' });
    await page.locator('#duplicates-review').click();
    await expect(page.locator('#fix-selected')).toBeDisabled();
    await expect(page.locator('#duplicates-body input[type=checkbox]')).toHaveCount(2);  // warnings only, not the error
    await page.locator('#duplicates-bar button', { hasText: 'Select all' }).click();
    await expect(page.locator('#fix-selected')).toHaveText(/Fix selected \(2\)/);
    await page.locator('#fix-selected').click();
    await expect(page.locator('#remove-title')).toHaveText('Fix 2 duplicates?');
    await page.mouse.move(0, 0);
    await page.waitForTimeout(400);
    await expect(page.locator('#remove-modal .app-modal-content')).toHaveScreenshot('fix-selected-step1.png', { maxDiffPixels: 6000 });
    await page.locator('#remove-next').click();
    await page.locator('#remove-typed').fill('remove 2');
    await expect(page.locator('#remove-go')).toBeDisabled();  // exactly REMOVE 2
    await page.locator('#remove-typed').fill('REMOVE 2');
    await expect(page.locator('#remove-go')).toBeEnabled();
    await page.locator('#remove-go').click();
    await expect(page.locator('#remove-modal')).toBeHidden();
    await expect(page.locator('#duplicates-body')).not.toContainText('can remove');
    await expect(page.locator('#duplicates-body')).toContainText('Same folder');  // the error stays: one by one only
  });

  test('outside: Google\'s JSON file fills in both values', async ({ page }) => {
    const outside = { on: false, open: false, port: 8782, pin: true, host: '', client_id: '', has_secret: false, way_back: '', people: [], browsers: [] };
    await mockApi(page, { outside });
    const sent = [];
    await page.route('**/api/outside/**', r => {
      const what = new URL(r.request().url()).pathname.replace('/api/outside/', ''), body = r.request().postDataJSON();
      sent.push([what, body]);
      if (what === 'address') Object.assign(outside, { host: 'music.example.com', way_back: 'https://music.example.com/auth/callback' });
      if (what === 'client') Object.assign(outside, { client_id: body.client_id, has_secret: true });
      return r.fulfill({ json: outside });
    });
    const id = '123.apps.googleusercontent.com', web = { client_id: id, project_id: 'music', client_secret: 'pretend', redirect_uris: ['https://music.example.com/auth/callback'] };
    const choose = made => page.setInputFiles('#outside-file', { name: 'client_secret.json', mimeType: 'application/json', buffer: Buffer.from(typeof made === 'string' ? made : JSON.stringify(made)) });
    const give = (type, on, text) => page.evaluate(([type, on, text]) => {  // pasted or dropped; whether the page took it
      const data = new DataTransfer();
      if (type === 'paste') data.setData('text', text); else data.items.add(new File([text], 'client_secret.json'));
      const e = type === 'paste' ? new ClipboardEvent(type, { clipboardData: data, bubbles: true, cancelable: true }) : new DragEvent(type, { dataTransfer: data, bubbles: true, cancelable: true });
      return !document.querySelector(on).dispatchEvent(e);
    }, [type, on, text]);
    const says = page.locator('#outside-file-says'), client = page.locator('#outside-client'), secret = page.locator('#outside-secret');
    await page.goto('/#settings/outside');
    await choose('not JSON');
    await expect(says).toContainText('This is not the file that Google gives');
    await choose({ installed: web });
    await expect(says).toContainText('with the type Web application');
    await choose({ web: { ...web, client_secret: undefined } });
    await expect(says).toContainText('no secret in it');
    await expect(client).toHaveValue('');  // nothing is taken from those
    await choose({ web });
    await expect(says).toContainText('Save the address above too');
    await page.fill('#outside-host', 'https://music.example.com');
    await page.locator('#outside-host').press('Enter');
    await expect(says).toContainText('Google has the line above');  // checked once there is an address
    await expect(client).toHaveValue(id);
    await expect(secret).toHaveValue('pretend');
    await client.fill('typed');
    await expect(says).toHaveText('');
    expect(await give('paste', '#outside-client', id)).toBe(false);  // an ID alone is pasted as always
    expect(await give('paste', '#outside-secret', JSON.stringify({ web: { ...web, redirect_uris: undefined } }))).toBe(true);
    await expect(client).toHaveValue(id);
    await expect(says).toContainText('the line above was missing');
    expect(await give('drop', '#outside-people', JSON.stringify({ web }))).toBe(true);
    await expect(says).toContainText('Google has the line above');
    expect(sent.map(s => s[0])).toEqual(['address']);  // nothing leaves the page before Save
    await secret.press('Enter');
    await expect(page.locator('.outside-step.done')).toHaveCount(2);
    expect(sent[1]).toEqual(['client', { client_id: id, client_secret: 'pretend' }]);
    await expect(page.locator('#toast-container')).toContainText('Now delete Google\'s file');
    await expect(secret).toHaveValue('');
    await expect(says).toHaveText('');
    outside.people.push({ address: 'kim@example.com', profile: 'main', came: false });  // all is set up: the form is closed
    await page.reload();
    await expect(client).toHaveCount(0);
    expect(await give('drop', '#outside-settings', JSON.stringify({ web }))).toBe(true);  // else the browser would show it
    await expect(page.locator('#toast-container')).toContainText('press Change first');
  });

  test('outside: from nothing to somebody who may come in', async ({ page }) => {
    const outside = { on: false, open: false, port: 8782, pin: true, host: '', client_id: '', has_secret: false, way_back: '', people: [], browsers: [] };
    await mockApi(page, { outside });
    const sent = [];
    let no = '';
    await page.route('**/api/outside/**', r => {
      const what = new URL(r.request().url()).pathname.replace('/api/outside/', ''), body = r.request().postDataJSON();
      sent.push([what, body]);
      if (no) return r.fulfill({ status: 400, json: { error: no } });
      if (what === 'address') Object.assign(outside, { host: 'music.example.com', way_back: 'https://music.example.com/auth/callback' });
      if (what === 'client') Object.assign(outside, { client_id: body.client_id, has_secret: true });
      if (what === 'people') outside.people.push({ ...body, came: false });
      if (what === 'people/remove') outside.people = [];
      if (what === 'switch') outside.on = outside.open = body.on;
      return r.fulfill({ json: outside });
    });
    page.on('dialog', d => d.accept());
    await page.goto('/#settings/outside');
    await expect(page.locator('#outside-switch input')).toBeDisabled();
    expect(await page.locator('#outside-switch input').evaluate(e => [e.offsetWidth, getComputedStyle(e).backgroundImage])).toEqual([44, 'none']);  // a switch, not a checkbox
    await page.addStyleTag({ content: '#toast-container { display: none; }' });  // what is said on the way is in the way of the buttons
    await page.fill('#outside-client', '123.apps.googleusercontent.com');
    await page.fill('#outside-host', 'https://music.example.com');
    await page.locator('#outside-host').press('Enter');
    await expect(page.locator('#outside-way-back')).toHaveText('https://music.example.com/auth/callback');
    await expect(page.locator('#outside-client')).toHaveValue('123.apps.googleusercontent.com');  // typed before, not saved yet
    await expect(page.locator('#outside-settings').getByRole('link', { name: 'Google\'s page for sign-ins' })).toHaveAttribute('href', 'https://console.cloud.google.com/auth/clients');
    await expect(page).toHaveScreenshot('settings-outside-steps.png', { fullPage: true });
    await page.fill('#outside-secret', 'pretend');
    no = 'refused';
    await page.locator('#outside-secret').press('Enter');
    await expect.poll(() => sent.length).toBe(2);
    await expect(page.locator('#outside-secret')).toHaveValue('pretend');  // refused: it stays
    no = '';
    await page.locator('#outside-secret').press('Enter');
    await expect(page.locator('#outside-secret')).toHaveValue('');
    await expect(page.locator('.outside-step.done')).toHaveCount(2);
    await page.click('#outside-add');
    await page.fill('#outside-address', 'kim@example.com');
    await page.locator('#outside-address').press('Enter');
    await expect(page.locator('#outside-people')).toContainText('Has not signed in yet.');
    await page.locator('#outside-switch input').click();
    await expect(page.locator('#outside-switch')).toContainText('At music.example.com.');
    no = 'refused';
    await page.locator('#outside-switch input').click();
    await expect.poll(() => sent.at(-1)).toEqual(['switch', { on: false }]);
    await expect(page.locator('#outside-switch input')).toBeChecked();  // still open, and shown so
    no = '';
    await page.locator('#outside-people li button').click();
    await expect(page.locator('#outside-people')).toContainText('Nobody.');
    expect(sent.at(-1)).toEqual(['people/remove', { address: 'kim@example.com' }]);
  });

  test('outside: who is on the list, and the browsers that are signed in', async ({ page }) => {
    const at = Date.UTC(2025, 10, 30, 12) / 1000;
    const outside = { on: true, open: true, port: 8782, home_port: 8780, pin: true, check: { host: 'music.example.com', found: 'outside', port: 0, status: 0, trusted: true, at: Date.UTC(2025, 10, 30, 12) / 1000 }, host: 'music.example.com', client_id: '1.apps.googleusercontent.com', has_secret: true,
      way_back: 'https://music.example.com/auth/callback',
      people: [{ address: 'robin@example.com', profile: 'main', came: true }, { address: 'alex@example.com', profile: 'gone', came: false }],
      browsers: [{ id: 'aa', address: 'robin@example.com', browser: 'Chrome on Android', made: at, used: at }, { id: 'bb', address: 'robin@example.com', browser: 'Safari on Mac', made: at, used: at }] };
    await mockApi(page, { outside });
    const sent = [];
    await page.route('**/api/outside/**', r => {
      sent.push(r.request().postDataJSON());
      outside.browsers.shift();
      return r.fulfill({ json: outside });
    });
    page.on('dialog', d => d.accept());
    await page.goto('/#settings/outside');
    await expect(page.locator('#outside-people')).toContainText('Signed in on 2 devices.');
    await expect(page.locator('#outside-people li').nth(1).locator('select')).toHaveValue('');  // its profile is gone: nobody gets in
    await expect(page.locator('[data-settings-sum="outside"]')).toHaveText('Listen away from home · open, 2 signed in');
    await expect(page).toHaveScreenshot('settings-outside.png', { fullPage: true });
    await page.locator('#outside-browsers button').first().click();
    await expect(page.locator('#outside-people')).toContainText('Signed in on 1 device.');
    expect(sent).toEqual([{ id: 'aa' }]);
  });

  test('outside: a device is invited, comes in, and is removed', async ({ page }) => {
    const at = Date.UTC(2025, 10, 30, 12) / 1000;
    const outside = { on: false, open: false, port: 8782, home_port: 8780, pin: true, check: null, host: 'music.example.com', client_id: '1.apps.googleusercontent.com', has_secret: true,
      way_back: 'https://music.example.com/auth/callback', people: [{ address: 'robin@example.com', profile: 'main', came: true }],
      browsers: [{ id: 'aa', address: 'robin@example.com', browser: 'Safari on Mac', made: at, used: at }], devices: [], invitation: null, client: true };
    const secret = 'AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8';
    await mockApi(page, { outside, people: [{ id: 'main', name: 'Robin', color: 'sand', admin: true }, { id: 'b2', name: 'Kim', color: 'mint' }, { id: 'c3', name: 'Alex', color: 'lilac' }] });
    await page.addInitScript(() => localStorage.setItem('wp.profile', 'main'));
    const sent = [], asked = [];
    let no = '', n = 0;
    await page.route('**/api/outside/**', r => {
      const what = new URL(r.request().url()).pathname.replace('/api/outside/', ''), body = r.request().postDataJSON();
      sent.push([what, body]);
      if (no) return r.fulfill({ status: 400, json: { error: no } });
      if (what === 'invite' && body.profile) {
        outside.invitation = { id: `i${++n}`, profile: body.profile, ends: 0, device: '' };
        return r.fulfill({ json: { id: `i${n}`, ends: 0, good: 900, code: '48217730', text: `wax-player://invite/1/music.example.com/${secret}/192.168.1.20:8780/0123456789abcdef0123456789abcdef` } });
      }
      if (what === 'invite') outside.invitation = null;
      if (what === 'device') outside.devices = outside.devices.filter(d => d.id !== body.id);
      if (what === 'browsers/remove' && body.all) outside.browsers = outside.devices = [];
      return r.fulfill({ json: outside });
    });
    page.on('dialog', d => { asked.push(d.message()); d.accept(); });
    await page.goto('/#settings/outside');
    const invite = page.locator('#outside-invite'), win = page.locator('#invite-modal'), title = page.locator('#invite-title'), code = win.locator('.wx-qr'), says = page.locator('#invite-says');
    await expect(invite).toBeDisabled();
    outside.client = false;  // no client that can scan was ever here: no button for nothing
    await page.evaluate(() => Outside.render());
    await expect(page.locator('#outside-people')).not.toContainText('Invite a device');
    expect(await page.evaluate(() => { SettingsNav.find('invite a device'); return document.querySelector('#settings-results').textContent; })).not.toContain('Invite a device');
    outside.client = true;
    await page.evaluate(() => { SettingsNav.find(''); return Outside.render(); });
    await expect(page.locator('#outside-people')).toContainText('Turn on “Open to the outside” first: an invitation needs it.');
    outside.on = outside.open = true;
    await page.evaluate(() => Outside.render());
    await invite.click();
    await expect(title).toHaveText('Who is it for?');  // asked, never guessed
    await expect(win).toHaveScreenshot('invite-who.png');
    await win.getByRole('button', { name: 'Kim' }).click();
    await expect(title).toHaveText('An invitation for Kim');
    await expect(title).toBeFocused();
    const how = page.locator('#invite-how');
    await expect(how).toHaveText('Scan it in Wax Player on the device, not with its camera.');
    expect((await how.boundingBox()).y).toBeLessThan((await code.boundingBox()).y);  // read before one points at it
    await expect(says).toBeEmpty();
    await expect(page.locator('#invite-more')).toHaveText('It works for 15 more minutes, once. Whoever has it gets in as Kim.');
    expect(await code.evaluate(e => [e.getBoundingClientRect().width >= 264, ...['rect', 'path'].map(x => getComputedStyle(e.querySelector(x)).fill)])).toEqual([true, 'rgb(255, 255, 255)', 'rgb(0, 0, 0)']);
    const typed = page.locator('#invite-typed');  // the same invitation, for a device without a camera
    await expect(typed).toContainText('No camera? Type this code on it, at home');
    await expect(page.locator('#invite-code')).toHaveText('4821 7730');
    expect((await code.boundingBox()).y).toBeLessThan((await typed.boundingBox()).y);
    await expect(win).toHaveScreenshot('invite-code.png');
    const size = page.viewportSize(), look = await page.evaluate(() => document.documentElement.dataset.theme);
    await page.setViewportSize({ width: 320, height: 640 });  // all 8 digits, in every theme
    for (const theme of await page.evaluate(() => WaxDesign.themes.map(t => t.id))) {
      await page.evaluate(async t => { WaxDesign.apply(t); await document.fonts.ready; }, theme);
      await expect.poll(() => typed.evaluate(e => {
        const text = document.createRange(), box = e.parentElement.getBoundingClientRect();
        text.selectNodeContents(e.querySelector('#invite-code'));
        const r = text.getBoundingClientRect();
        return r.left >= box.left - 1 && r.right <= box.right + 1;
      }), theme).toBe(true);
    }
    await page.setViewportSize(size);
    await page.evaluate(t => WaxDesign.apply(t), look);
    expect(await page.evaluate(() => document.body.innerHTML + JSON.stringify({ ...localStorage, ...sessionStorage }))).not.toContain(secret);  // in the squares only
    outside.invitation.code_over = true;  // five wrong ones, from whomever
    await expect(typed).toContainText('Too many wrong codes.');
    await expect(typed).toContainText('The square code is still good.');
    await expect(page.locator('#invite-code')).toHaveCount(0);
    await expect(code).toBeVisible();
    await expect(win).toHaveScreenshot('invite-code-over.png');
    await typed.getByRole('button', { name: 'New code' }).click();
    await expect(page.locator('#invite-code')).toHaveText('4821 7730');
    await win.getByRole('button', { name: 'Close' }).click();  // closed: it is good no more
    await expect.poll(() => sent.at(-1)).toEqual(['invite', { take_back: 'i2' }]);
    await expect(page.locator('.wx-qr, #invite-code')).toHaveCount(0);

    await page.evaluate(() => { Invite.open(); Invite.choose('b2'); });
    await expect(code).toBeVisible();
    await page.evaluate(() => { AppModal.hide('invite-modal'); Invite.open(); });  // closed and opened again in a moment: the first is taken back, and the list is there
    await expect.poll(() => sent.at(-1)).toEqual(['invite', { take_back: 'i3' }]);
    await expect(win.locator('.invite-who')).toHaveCount(3);
    await win.getByRole('button', { name: 'Kim' }).click();
    await expect(code).toBeVisible();
    outside.devices = [{ id: 'd1', name: 'A device', profile: 'b2', made: at + 60, used: at + 60 }, { id: 'd2', name: 'Kitchen tablet', profile: 'c3', made: at - 86400, used: at - 60 }];
    outside.invitation = { ...outside.invitation, device: 'd1' };
    await expect(title).toHaveText('Kim’s device is in');
    await expect(how).toBeEmpty();
    await expect(typed).toBeEmpty();
    await expect(win).toHaveScreenshot('invite-in.png');
    await win.getByRole('button', { name: 'Done' }).click();
    await expect(win).toBeHidden();
    expect(sent.at(-1)[1]).toEqual({ profile: 'b2' });  // there was nothing to take back
    await expect(page.locator('#outside-browsers li')).toContainText(['Kim’s device', 'Safari on Mac', 'Kitchen tablet']);  // the last used first
    await expect(page.locator('[data-settings-sum="outside"]')).toHaveText('Listen away from home · open, 3 signed in');
    await page.evaluate(() => WaxDesign.apply('silver-hifi'));
    await expect(page).toHaveScreenshot('settings-outside-devices.png', { fullPage: true });
    await page.getByRole('button', { name: 'Remove Kim’s device' }).click();
    await expect(page.locator('#outside-browsers li')).toHaveCount(2);
    expect([sent.at(-1), asked.at(-1)]).toEqual([['device', { id: 'd1', remove: true }], 'Remove Kim’s device? To come back it needs a new invitation.']);
    await page.click('#outside-all');
    await expect(page.locator('#outside-browsers')).toContainText('Nobody.');
    expect([sent.at(-1), asked.at(-1)]).toEqual([['browsers/remove', { all: true }], 'Remove all 2? They are signed out at once. People can sign in again, invited devices need a new invitation.']);
  });

  test('outside: who was not used for thirty days is offered to be removed', async ({ page }) => {
    const at = Date.UTC(2025, 9, 2, 12) / 1000;
    const outside = { on: true, open: true, port: 8782, home_port: 8780, pin: true, check: null, host: 'music.example.com', client_id: '1.apps.googleusercontent.com', has_secret: true,
      way_back: 'https://music.example.com/auth/callback', people: [{ address: 'robin@example.com', profile: 'main', came: true }],
      browsers: [{ id: 'aa', address: 'robin@example.com', browser: 'Safari on Mac', made: at, used: at + 58 * 86400, idle: false }, { id: 'bb', address: 'robin@example.com', browser: 'Chrome on Android', made: at - 60, used: at, idle: true }],
      devices: [{ id: 'd1', name: 'Kitchen <b>tablet</b>', profile: 'main', made: at - 86400, used: at + 86400, waits: 0, idle: true }, { id: 'd2', name: 'Hall tablet', profile: 'main', made: at - 86400, used: at - 86400, waits: 0, idle: true }],
      invitation: null, client: true };
    await mockApi(page, { outside });
    const sent = [], asked = [];
    let yes = false, back = [];
    await page.route('**/api/outside/idle/remove', r => {
      const { ids } = r.request().postDataJSON();
      sent.push(ids);
      const stays = x => !ids.includes(x.id) || back.includes(x.id);
      const came = { id: `n${sent.length}`, name: 'Porch tablet', profile: 'main', made: at + 80 * 86400, used: at + 80 * 86400, waits: 0, idle: false };  // meanwhile
      Object.assign(outside, { browsers: outside.browsers.filter(stays), devices: [...outside.devices.filter(stays), came] });
      return r.fulfill({ json: outside });
    });
    page.on('dialog', d => { asked.push(d.message()); return yes ? d.accept() : d.dismiss(); });
    await page.goto('/#settings/outside');
    const line = page.locator('#outside-idle');
    await expect(line).toContainText('3 of these were not used away from home for 30 days or more.');
    await line.evaluate(e => e.scrollIntoView({ block: 'center' }));
    await expect(line).toHaveScreenshot('settings-outside-idle.png');
    await line.getByRole('button', { name: 'Remove them' }).click();
    expect(asked[0]).toMatch(/^Remove these 3\? Use at home is not counted\.\n\nKitchen <b>tablet<\/b>: last used on .+\nChrome on Android: last used on .+\nHall tablet: came in on .+\n\nAn invited device needs a new invitation to listen away from home again\. People can sign in again\.$/);
    expect(sent).toEqual([]);  // no is no
    yes = true;
    back = ['d1'];  // it was used while the question was open: the server leaves it
    await line.getByRole('button', { name: 'Remove them' }).click();
    await expect(line).toContainText('Kitchen <b>tablet</b> was not used away from home for 30 days or more.');
    expect(sent).toEqual([['d1', 'bb', 'd2']]);
    await expect(page.getByText('Removed 2', { exact: true })).toBeVisible();  // not one less, as another one came in
    back = [];
    await line.getByRole('button', { name: 'Remove it' }).click();
    await expect(line).toHaveCount(0);
    await expect(page.locator('#outside-browsers li')).toHaveCount(3);
  });

  test('outside: a device that a person let in is new until somebody has seen it', async ({ page }) => {
    const at = Date.UTC(2025, 10, 30, 12) / 1000;
    const outside = { on: true, open: true, port: 8782, home_port: 8780, pin: true, check: null, host: 'music.example.com', client_id: '1.apps.googleusercontent.com', has_secret: true,
      way_back: 'https://music.example.com/auth/callback', people: [{ address: 'robin@example.com', profile: 'main', came: true }],
      browsers: [{ id: 'aa', address: 'robin@example.com', browser: 'Safari on Mac', made: at, used: at + 7200 }],
      devices: [{ id: 'd1', name: 'Kitchen tablet', profile: 'main', made: at, used: at, waits: 0, person: 'robin@example.com', new: true }], invitation: null, client: true };
    await mockApi(page, { outside });
    const sent = [], asked = [];
    await page.route('**/api/outside/device', r => {
      const body = r.request().postDataJSON();
      sent.push(body);
      if (body.seen) outside.devices[0].new = false;
      if (body.remove) outside.devices = [];
      return r.fulfill({ json: outside });
    });
    page.on('dialog', d => { asked.push(d.message()); return d.message().startsWith('Sign out') ? d.dismiss() : d.accept(); });
    await page.goto('/#settings/outside');
    const line = page.locator('#outside-browsers li').first();
    await expect(line).toContainText('Kitchen tablet');  // on top, though the browser was used later
    await expect(line).toContainText('New. Let in from outside by');
    await expect(page.locator('#outside-people')).toContainText('Signed in on 2 devices.');
    await expect(page.locator('[data-settings-sum="outside"]')).toHaveText('Open, 2 signed in');  // beside the badge there is room for this alone
    await page.locator('#outside-browsers').evaluate(e => e.scrollIntoView({ block: 'center' }));  // not under the player's bar
    await expect(page.locator('#outside-browsers')).toHaveScreenshot('settings-outside-new-device.png');
    await page.getByRole('button', { name: 'Seen: Kitchen tablet' }).click();
    await expect(page.locator('#outside-browsers li').last()).toContainText('Kitchen tablet');
    await expect(page.locator('#outside-browsers')).not.toContainText('New.');
    await page.getByRole('button', { name: 'Sign out Safari on Mac' }).click();
    expect(asked.pop()).toMatch(/can sign in again\. A device that they let in stays: remove it too if you do not know it\.$/);
    await page.getByRole('button', { name: 'Remove Kitchen tablet' }).click();
    await expect(page.locator('#outside-browsers li')).toHaveCount(1);
    expect(sent).toEqual([{ id: 'd1', seen: true }, { id: 'd1', remove: true }]);
    outside.devices = [{ id: 'd2', name: 'Hall tablet', profile: 'main', made: at, used: at, waits: 0, unused: true }];  // still listed, so that it can be removed
    await page.reload();
    await expect(page.locator('#outside-browsers li').last()).toContainText('Not used outside for 90 days: it does not get in there any more.');
    await expect(page.getByRole('button', { name: 'Remove Hall tablet' })).toBeVisible();
    await expect(page.locator('#outside-people')).toContainText('Signed in on 1 device.');  // the browser alone
    Object.assign(outside, { on: false, open: false, people: [], browsers: [] });  // set-up not whole any more: it can be removed all the same
    await page.reload();
    await expect(page.locator('#outside-settings')).toContainText('Your router and proxy');
    await page.getByRole('button', { name: 'Remove Hall tablet' }).click();
    await expect(page.locator('#outside-browsers')).toHaveCount(0);
    expect(asked[0]).toMatch(/^Remove Kitchen tablet\? .+ can let it in again\. To keep them out, remove robin@example\.com from the list\.$/);
  });

  test('outside: a device takes its invitation at home, and waits for its first time outside', async ({ page }) => {
    const at = Date.UTC(2025, 10, 30, 12) / 1000;
    const outside = { on: true, open: true, port: 8782, home_port: 8780, pin: true, check: null, host: 'music.example.com', client_id: '1.apps.googleusercontent.com', has_secret: true,
      way_back: 'https://music.example.com/auth/callback', people: [{ address: 'robin@example.com', profile: 'main', came: true }], browsers: [], devices: [], invitation: null, client: true };
    await mockApi(page, { outside, people: [{ id: 'main', name: 'Robin', color: 'sand', admin: true }, { id: 'b2', name: 'Kim', color: 'mint' }] });
    await page.addInitScript(() => localStorage.setItem('wp.profile', 'main'));
    await page.route('**/api/outside/**', r => {
      const body = r.request().postDataJSON();
      if (body.id) outside.devices = [];
      if (!body.profile) return r.fulfill({ json: outside });
      outside.invitation = { id: 'i1', profile: body.profile, ends: 0, device: '' };
      return r.fulfill({ json: { id: 'i1', ends: 0, good: 900, code: '48217730', text: 'wax-player://invite/1/music.example.com/AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8/-/-' } });
    });
    page.on('dialog', d => d.accept());
    await page.goto('/#settings/outside');
    await page.click('#outside-invite');
    await page.getByRole('button', { name: 'Kim' }).click();
    await expect(page.locator('#invite-modal .wx-qr')).toBeVisible();
    outside.devices = [{ id: 'd1', name: 'A device', profile: 'b2', made: at, used: at, waits: at + 30 * 86400 }];
    outside.invitation.device = 'd1';
    await expect(page.locator('#invite-title')).toHaveText('Kim’s device has it');
    await expect(page.locator('#invite-says')).toHaveText('Open it away from home once, before December 30. From then on it works there.');
    await expect(page.locator('#invite-modal')).toHaveScreenshot('invite-waits.png');
    await page.getByRole('button', { name: 'Done' }).click();
    await expect(page.locator('#outside-browsers li')).toContainText(['Kim. Waits for its first time outside, until December 30']);
    await expect(page.locator('[data-settings-sum="outside"]')).toHaveText('Listen away from home · open, 0 signed in');
    await page.getByRole('button', { name: 'Remove Kim’s device' }).click();
    await expect(page.locator('#outside-browsers')).toContainText('Nobody.');
  });

  test('outside: an invitation that is good no more', async ({ page }) => {
    const outside = { on: true, open: true, port: 8782, home_port: 8780, pin: true, check: null, host: 'music.example.com', client_id: '1.apps.googleusercontent.com', has_secret: true,
      way_back: 'https://music.example.com/auth/callback', people: [{ address: 'robin@example.com', profile: 'main', came: true }], browsers: [], devices: [], invitation: null, client: true };
    await mockApi(page, { outside, people: [{ id: 'main', name: 'Robin', color: 'sand', admin: true }] });
    const later = s => page.clock.setFixedTime(new Date((FAKE.NOW + s) * 1000));  // the page's time stands still, its timers go on
    let no = '', n = 0;
    await page.route('**/api/outside/**', r => {
      const body = r.request().postDataJSON();
      if (no) return r.fulfill({ status: 400, json: { error: no } });
      outside.invitation = body.profile ? { id: `i${++n}`, profile: body.profile, ends: 0, device: '' } : null;
      return r.fulfill({ json: body.profile ? { id: `i${n}`, ends: 0, good: 900, code: '48217730', text: `wax-player://invite/1/music.example.com/${'A'.repeat(43)}/-/-` } : outside });
    });
    await page.goto('/#settings/outside');
    const says = page.locator('#invite-says'), more = page.locator('#invite-more'), code = page.locator('#invite-modal .wx-qr'), again = page.getByRole('button', { name: 'New code' });
    no = 'there is room for 50 devices: remove one first';
    await page.click('#outside-invite');  // one profile: nothing to ask
    await expect(says).toHaveText('There is room for 50 devices: remove one first.');
    no = '';
    await page.getByRole('button', { name: 'Try again' }).click();
    await expect(code).toBeVisible();
    await later(14 * 60 + 5);
    await expect(more).toHaveText('It works for less than a minute, once. Whoever has it gets in as Robin.');
    await later(15 * 60 + 5);
    await expect(says).toHaveText('The 15 minutes are over.');
    await expect(code).toHaveCount(0);
    await expect(page.locator('#invite-modal')).toHaveScreenshot('invite-over.png');
    await again.click();
    await expect(code).toBeVisible();
    outside.invitation = null;  // another page made one, or took it back
    await expect(says).toHaveText('This code is not good any more.');
    await again.click();
    await expect(code).toBeVisible();
    outside.on = outside.open = false;
    await expect(says).toHaveText('It is closed to the outside now.');
    await expect(again).toHaveCount(0);
  });

  test('outside: where the address leads, said plainly', async ({ page }) => {
    const at = Date.UTC(2025, 10, 30, 12) / 1000;
    const outside = { on: false, open: false, port: 8782, home_port: 8780, pin: true, host: 'music.example.com', client_id: '1.apps.googleusercontent.com', has_secret: true,
      way_back: '', people: [{ address: 'robin@example.com', profile: 'main', came: true }], browsers: [], check: null };
    await mockApi(page, { outside });
    let next = { found: 'home', port: 443 }, answer = null;
    await page.route('**/api/outside/**', async r => {
      const what = new URL(r.request().url()).pathname.replace('/api/outside/', '');
      if (what === 'switch') outside.on = outside.open = r.request().postDataJSON().on;
      if (what === 'check') {
        await new Promise(done => { answer = done; });
        outside.check = { host: outside.host, status: 0, port: 0, trusted: true, at, ...next };
      }
      return r.fulfill({ json: structuredClone(outside) });
    });
    await page.goto('/#settings/outside');
    const line = page.locator('#outside-check'), button = line.locator('button');
    await expect(page.locator('#outside-switch')).toContainText('Closed.');
    await expect(line).toHaveCount(0);
    await page.locator('#outside-switch input').click();  // turned on: looked at once
    await expect(line).toContainText('Looking where music.example.com leads.');
    await expect.poll(() => !!answer).toBe(true);
    answer();
    await expect(line).toContainText('music.example.com leads to port 8780, the one for home, without a sign-in. Send it to port 8782 now');
    await page.mouse.move(0, 0);
    await expect(page.locator('#outside-switch')).toHaveScreenshot('outside-check-home.png');
    for (const [found, says] of [
      [{ found: 'home', port: 8780 }, 'Port 8780 answers at music.example.com. That is the port for home, without a sign-in: close it on your router now'],
      [{ found: 'nothing' }, 'Could not be checked: nobody answers at music.example.com from here.'],
      [{ found: 'inside' }, 'Could not be checked: here at home, music.example.com leads straight into the house.'],
      [{ found: 'other', status: 404 }, 'Could not be checked: something else answers at music.example.com from here (404).'],
      [{ found: 'no_name' }, 'Could not be checked: this server does not find the name music.example.com yet. A new name can take an hour'],
      [{ found: 'partly' }, 'another could not be looked at from here'],
      [{ found: 'partly', port: 8780 }, 'something answers at its port 8780 too'],
      [{ found: 'home', port: 80 }, 'http://music.example.com, without the s of https, leads to port 8780'],
      [{ found: 'outside', trusted: false }, 'Browsers will not trust its certificate: look at your proxy.'],
      [{ found: 'outside' }, 'music.example.com leads to port 8782, as it should. This was seen from home: check it once with a phone too'],
    ]) {
      next = found;
      answer = null;
      await button.click();
      await expect.poll(() => !!answer).toBe(true);
      answer();
      await expect(line).toContainText(says);
      await expect(line.locator('.bi-check-lg')).toHaveCount(found.found === 'outside' && found.trusted !== false ? 1 : 0);
    }
    next = { found: 'home', port: 443 };  // it said all is right: another change during the look keeps nothing of that
    answer = null;
    await button.click();
    await expect.poll(() => !!answer).toBe(true);
    const put = page.waitForResponse('**/api/outside/people');
    await page.locator('#outside-people li select').dispatchEvent('change');
    await put;
    await expect(line).toContainText('Looking where');
    answer();
    await expect(line).toContainText('leads to port 8780');
    next = { found: 'outside' };
    await page.click('#outside-add');  // the answer comes while somebody types: nothing of theirs is lost
    await page.fill('#outside-address', 'alex@example');
    answer = null;
    await page.evaluate(() => { Outside.check(); });
    await expect.poll(() => !!answer).toBe(true);
    answer();
    await expect(line).toContainText('as it should');
    await expect(page.locator('#outside-address')).toBeFocused();
    await expect(page.locator('#outside-address')).toHaveValue('alex@example');
  });

  test('outside: first an admin PIN, then the rest', async ({ page }) => {
    const outside = { on: false, pin: false, forbidden: false, why: 'pin' };
    await mockApi(page, { outside });
    await page.goto('/#settings/outside');
    const box = page.locator('#outside-pin');
    await expect(page.locator('#outside-guide')).toHaveAttribute('href', /listen-from-outside\.md$/);
    await expect(box).toContainText('It closed by itself, because there was no admin PIN any more.');
    await expect(page.locator('#outside-switch, #outside-people, #outside-setup')).toHaveCount(0);
    await expect(page.locator('[data-settings-sum="outside"]')).toHaveText('Listen away from home · closed');
    await expect(box).toHaveScreenshot('outside-pin-first.png');
    await box.getByRole('button', { name: 'Set an admin PIN' }).click();
    await expect(page.locator('#pin-title')).toHaveText('Set an admin PIN');
  });

  test('outside: closed by an update or by the project\'s file, and said so', async ({ page }) => {
    const outside = { on: false, open: false, port: 8782, home_port: 8780, pin: true, forbidden: false, why: 'update', host: 'music.example.com', client_id: '1.apps.googleusercontent.com',
      has_secret: true, way_back: '', people: [{ address: 'robin@example.com', profile: 'main', came: true }], browsers: [], check: null };
    await mockApi(page, { outside });
    await page.goto('/#settings/outside');
    const box = page.locator('#outside-switch');
    await expect(box).toContainText('An update left it closed.');
    await expect(box.locator('input')).toBeEnabled();
    Object.assign(outside, { on: true, why: '', forbidden: true });
    await page.reload();
    await expect(box).toContainText('forbids it, with OUTSIDE');
    await expect(box.locator('input')).toBeEnabled();  // it can still be turned off
    await expect(page.locator('[data-settings-sum="outside"]')).toHaveText('Listen away from home · closed');
    Object.assign(outside, { on: false, why: 'update' });
    await page.reload();
    await expect(box.locator('input')).toBeDisabled();
    await expect(box).not.toContainText('turn it on');
  });

  test('outside: found by its name, by the one it had, and by what it is for', async ({ page }) => {
    await mockApi(page, { outside: { on: true, open: true, port: 8782, home_port: 8780, pin: true, check: null, host: 'music.example.com', client_id: '1.apps.googleusercontent.com', has_secret: true,
      way_back: '', people: [{ address: 'robin@example.com', profile: 'main', came: true }], browsers: [], devices: [], invitation: null, client: true } });
    await page.goto('/#settings');
    await expect(page.locator('[data-settings-cat="outside"]')).toContainText('Wax Everywhere');
    await expect(page.locator('[data-settings-sum="outside"]')).toHaveText('Listen away from home · open, 0 signed in');
    const cut = await page.evaluate(async () => {  // the whole line can be read in each theme, with the largest letters too
      const line = document.querySelector('[data-settings-sum="outside"]'), found = [];
      const largest = WaxDesign.textSizes.reduce((a, b) => (b.scale > a.scale ? b : a)).id;
      for (const theme of WaxDesign.themes) for (const size of ['default', largest]) {
        WaxDesign.apply(theme.id, { save: false });
        WaxDesign.setTextSize(size);
        await new Promise(r => setTimeout(r, 50));  // its fonts begin to load
        await document.fonts.ready;
        if (line.scrollWidth > line.clientWidth || line.scrollHeight > line.clientHeight + 1) found.push(`${theme.id} ${size}`);
      }
      WaxDesign.setTextSize('default');
      return found;
    });
    expect(cut).toEqual([]);
    for (const words of ['outside', 'everywhere', 'listen away from home']) {
      await page.fill('#settings-find', words);
      for (const found of ['Open to the outside', 'Who may come in from outside', 'Invite a device']) await expect(page.locator('#settings-results')).toContainText(found);
    }
  });

  test('settings: what is experimental is off until it is turned on', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#settings/experimental');
    await expect(page.getByRole('switch', { name: 'Podcasts' })).not.toBeChecked();
    await expect(page.getByRole('switch', { name: 'Compressed music away from home' })).toBeHidden();  // it moved
    await expect(page.locator('[data-settings-sum="experimental"]')).toHaveText('Nothing turned on');
    await expect(page).toHaveScreenshot('settings-experimental.png');
    await page.getByRole('switch', { name: 'Podcasts' }).click();
    await expect(page.locator('[data-settings-sum="experimental"]')).toHaveText('1 turned on');
  });

  test('settings: compressed music away from home, off until it is turned on', async ({ page }) => {
    await mockApi(page, { outside: { on: false, pin: false, forbidden: false, why: '' } });
    let on = false, up = true;
    const sent = [];
    await page.route('**/api/settings/small_stream', r => {
      if (!up) return r.abort();
      if (r.request().method() === 'POST') sent.push(on = r.request().postDataJSON().on);
      return r.fulfill({ json: { on, off: '' } });
    });
    await page.goto('/#settings/outside');
    const sw = page.getByRole('switch', { name: 'Compressed music away from home' });
    await expect(sw).not.toBeChecked();
    await expect(page.locator('[data-settings-page="outside"]')).toHaveScreenshot('settings-small-stream.png');
    await sw.click();
    await expect(sw).toBeChecked();
    await expect(page.locator('[data-settings-sum="experimental"]')).toHaveText('Nothing turned on');  // it is none of those
    up = false;
    await sw.click();
    await expect(page.locator('body')).toContainText('Could not save the setting');
    await expect(sw).toBeChecked();
    expect(sent).toEqual([true]);
  });

  test('outside: a server without such a port shows nothing of it', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#settings/outside');
    await expect(page.locator('[data-settings-page="outside"]')).toBeHidden();
    await expect(page.locator('[data-settings-cat="outside"]')).toBeHidden();
    await page.goto('/#settings');
    for (const words of ['google account', 'everywhere', 'away from home']) {
      await page.fill('#settings-find', words);
      await expect(page.locator('#settings-results')).not.toContainText(/outside|Everywhere/);
    }
  });

  /** The page as the port for outside gives it (server/door.py _page). */
  async function fromOutside(page, opts = {}) {
    await mockApi(page, opts);
    await page.route(u => u.pathname === '/', async r => {
      const there = await r.fetch();
      return r.fulfill({ response: there, body: (await there.text()).replace('<html ', '<html data-outside="0123456789ab" ') });
    });
    await page.route('**/auth/me', r => r.fulfill({ json: { address: 'kim@example.com', profile: 'main' } }));
    await page.route(u => u.pathname === '/auth/', r => r.fulfill({ contentType: 'text/html', body: '<h1>Sign in to listen</h1>' }));
  }

  test('outside: listening there, without what is for home only', async ({ page }) => {
    await fromOutside(page);
    const out = [];
    await page.route('**/auth/out', r => { out.push(r.request().method()); return r.fulfill({ json: { ok: true } }); });
    await page.goto('/#settings/devices');
    await expect(page.locator('#view-library')).toBeVisible();
    for (const what of ['#renderer-btn', '[data-view="settings"]']) for (const el of await page.locator(what).all()) await expect(el).toBeHidden();
    await page.click('#shortcuts-btn');
    await expect(page.locator('[role=menu]')).toContainText('Text size');
    for (const no of ['Rescan', 'Theme', 'Choose a device', 'Select']) await expect(page.locator('[role=menu]')).not.toContainText(no);
    await page.keyboard.press('Escape');
    await page.goto('/#album/1');
    await expect(page.locator('#view-album')).toBeVisible();
    await expect(page.getByRole('button', { name: 'Play', exact: true })).toBeVisible();
    await expect(page.getByRole('button', { name: /^(Edit|Change cover|Find a cover|Refresh info)$/ })).toHaveCount(0);
    await page.goto('/#library');
    await page.click('#profile-btn');
    await expect(page.locator('[role=menu]')).toContainText('kim@example.com');
    await expect(page).toHaveScreenshot('outside.png');
    await page.getByRole('menuitem', { name: /Sign out/ }).click();
    await expect(page).toHaveURL(/\/auth\/\?why=out$/);
    expect(out).toEqual(['POST']);
  });

  test('outside: playlists are there as at home; many tracks are saved in parts', async ({ page }) => {
    await fromOutside(page, { live: true });
    const sent = [];
    page.on('request', r => { if (r.method() === 'POST' && r.url().includes('/api/playlists')) sent.push([new URL(r.url()).pathname, r.postDataJSON()]); });
    await page.goto('/#album/1');
    await expect(page.locator('#view-album')).toBeVisible();
    await page.click('#shortcuts-btn');
    await expect(page.locator('[role=menu]')).toContainText('Add to a playlist');
    await page.keyboard.press('Escape');
    await page.goto('/#library/playlists');
    await expect(page.locator('.browse-tab[data-mode="playlists"]')).toBeVisible();
    await page.locator('[data-playlist]').first().click();
    await expect(page.locator('.pl-line').first()).toBeVisible();
    const n = await page.evaluate(() => fetch('/api/albums/1').then(r => r.json()).then(a => a.tracks[0].id));
    await page.evaluate(n => { Playlists.save(Array.from({ length: 9000 }, () => n)); }, n);
    await page.locator('#playlist-name-save').click();
    await expect(page.locator('#toast-container')).toContainText('Saved as');
    const id = sent[0][1].id;
    expect(sent.map(([p, b]) => [p, b.track_ids?.length, b.once])).toEqual([['/api/playlists', undefined, undefined],
      [`/api/playlists/${id}/add`, 4000, `${id}-0`], [`/api/playlists/${id}/add`, 4000, `${id}-4000`], [`/api/playlists/${id}/add`, 1000, `${id}-8000`]]);
    expect(await page.evaluate(i => fetch(`/api/playlists/${i}`).then(r => r.json()).then(p => p.tracks), id)).toBe(9000);
    const tracks = i => page.evaluate(i => fetch(`/api/playlists/${i}`).then(r => r.json()).then(p => p.tracks), i);
    // the second part is refused: Save goes on from there. And one whose tracks are all gone keeps the others from nothing
    let no = true;
    await page.route('**/add', r => (no && r.request().postDataJSON().once.endsWith('-4000') ? r.fulfill({ status: 503, json: { error: 'too much at once: wait a moment' } }) : r.fallback()));
    sent.length = 0;
    await page.evaluate(n => { Playlists.save([...Array(4000).fill(n), ...Array(4000).fill(999999), ...Array(1000).fill(n)]); }, n);
    await page.locator('#playlist-name-save').click();
    await expect(page.locator('#toast-container')).toContainText('press Save again');
    await expect(page.locator('#playlist-name')).toBeVisible();
    expect(await tracks(sent[0][1].id)).toBe(4000);
    no = false;
    await page.locator('#playlist-name-save').click();
    await expect(page.locator('#playlist-name')).toBeHidden();
    await expect(page.locator('#toast-container')).toContainText('without 4,000 tracks');
    expect(await tracks(sent[0][1].id)).toBe(5000);
    // some of the first part are gone, which it said before Save was pressed again
    no = true;
    await page.evaluate(n => { Playlists.save([...Array(3988).fill(n), ...Array(12).fill(999999), ...Array(1000).fill(n)]); }, n);
    await page.locator('#playlist-name-save').click();
    await expect(page.locator('#playlist-name-save')).toBeEnabled();
    no = false;
    await page.locator('#playlist-name-save').click();
    await expect(page.locator('#toast-container')).toContainText('without 12 tracks');
  });

  test('outside: closed while it saves, and a part is refused; the window open by then is about something else', async ({ page }) => {
    await fromOutside(page, { live: true });
    await page.goto('/#library');
    await expect(page.locator('#view-library')).toBeVisible();
    const n = await page.evaluate(() => fetch('/api/albums/1').then(r => r.json()).then(a => a.tracks[0].id));
    let go, status = 503;
    await page.route('**/add', async r => {
      await new Promise(f => { go = f; });
      return status === 503 ? r.fulfill({ status, json: { error: 'too much at once: wait a moment' } }) : r.fallback();
    });
    for (status of [503, 200]) {
      go = null;
      await page.evaluate(n => { Playlists.save(Array(5000).fill(n)); }, n);
      await page.locator('#playlist-name-field').fill(`Long ${status}`);
      await page.locator('#playlist-name-save').click();
      await expect.poll(() => !!go).toBe(true);
      await page.keyboard.press('Escape');
      await page.evaluate(() => { Playlists.make(); });
      await page.locator('#playlist-name-field').fill('Another');
      const first = go;
      go = null;
      first();
      if (status === 200) { await expect.poll(() => !!go).toBe(true); go(); }
      await expect(page.locator('#toast-container')).toContainText(status === 503 ? 'Not all of Long 503 is saved' : 'Saved as Long 200');
      await expect(page.locator('.app-toast:not(.closing) .toast-sign').first()).toHaveClass(`toast-sign ${status === 503 ? 'error' : 'done'}`);
      await expect(page.locator('#playlist-name')).toBeVisible();
      await expect(page.locator('#playlist-name-field')).toHaveValue('Another');
      await expect(page.locator('#playlist-name-save')).toBeEnabled();
      await page.keyboard.press('Escape');
    }
  });

  test('another person chosen while a queue is saved: nothing is told to them, and their window stays', async ({ page }) => {
    await fromOutside(page, { live: true });
    await page.goto('/#library');
    await expect(page.locator('#view-library')).toBeVisible();
    let go;
    await page.route('**/add', async r => { await new Promise(f => { go = f; }); return r.fallback(); });
    await page.evaluate(() => { Playlists.save(Array(5000).fill(1)); });
    await page.locator('#playlist-name-save').click();
    await expect.poll(() => !!go).toBe(true);
    await page.evaluate(() => { Playlists.again(); Playlists.make(); });
    go();
    await page.waitForTimeout(500);
    await expect(page.locator('#playlist-name-title')).toHaveText('New playlist');
    await expect(page.locator('#playlist-name')).toBeVisible();
    await expect(page.locator('#toast-container')).not.toContainText(/saved|Saved/);
  });

  test('outside: signed out somewhere else, the page leads to the sign-in', async ({ page }) => {
    await fromOutside(page);
    await page.goto('/#library');
    await expect(page.locator('#view-library')).toBeVisible();
    await page.route('**/api/player*', r => r.fulfill({ status: 401, json: { error: 'sign in first', sign_in: true } }));
    await expect(page).toHaveURL(/\/auth\/\?why=out$/);
  });

  test('settings: Discogs, a field about to be pasted into is left alone while links are looked for', async ({ page }) => {
    await mockApi(page);
    await page.route('**/api/discogs', r => r.fulfill({ json: { configured: true, username: 'kim', local: true, online: true, error: '', search: { running: true, done: 1, total: 9, found: 0 } } }));
    await page.clock.install();
    await page.goto('/#settings/services');
    await page.getByRole('button', { name: 'Change token' }).click();
    const token = page.locator('#discogs-token');
    await expect(token).toBeFocused();
    await token.evaluate(el => { el.dataset.same = 'yes'; });
    await page.clock.runFor(11000);
    await expect(token).toBeFocused();
    await expect(token).toHaveAttribute('data-same', 'yes');
    const asked = page.waitForRequest('**/api/discogs');
    await token.evaluate(el => el.blur());
    await page.clock.runFor(6000);
    await asked;  // and then it goes on
  });

  test('settings: Discogs, a token begun while an answer is on its way stays, and a lost answer is not the end', async ({ page }) => {
    await mockApi(page);
    const json = { configured: true, username: 'kim', local: true, online: true, error: 'The token was refused', search: { running: true, done: 1, total: 9, found: 0 } };
    let asked = 0, go;
    await page.route('**/api/discogs', async r => {
      asked += 1;
      if (asked === 2) return r.abort();
      if (asked === 3) await new Promise(f => { go = f; });
      return r.fulfill({ json });
    });
    await page.clock.install();
    await page.goto('/#settings/services');
    const token = page.locator('#discogs-token');
    await expect(token).toBeVisible();
    await page.clock.runFor(5500);
    await expect.poll(() => asked).toBe(2);
    await expect(token).toBeVisible();  // the answer was lost: the page stays as it was
    await expect.poll(async () => { await page.clock.runFor(1000); return !!go; }).toBe(true);
    await token.fill('not-a-real-token');
    const answered = page.waitForResponse('**/api/discogs');
    go();
    await answered;
    await page.clock.runFor(1000);
    await expect(token).toHaveValue('not-a-real-token');
  });

  test('settings: Discogs, the token pasted once and never shown again', async ({ page }) => {
    await mockApi(page, { discogs: { configured: false, username: '' } });
    await page.goto('/#settings/services');
    const box = page.locator('#discogs-settings');
    await expect(box).toContainText('No token yet');
    await expect(page.locator('#discogs-token')).toHaveAttribute('type', 'password');
    await expect(box).toHaveScreenshot('settings-discogs-none.png');
    await page.route('**/api/discogs/token', r => r.fulfill({ status: 400, json: { error: 'Discogs refused this token' } }));
    await page.locator('#discogs-token').fill('not-a-real-token');
    await page.locator('#discogs-save').click();
    await expect(page.locator('body')).toContainText('Discogs refused this token');
    await expect(page.locator('#discogs-token')).toHaveValue('not-a-real-token');  // to correct it
    await mockApi(page);  // accepted
    await page.locator('#discogs-save').click();
    await expect(box).toContainText('Connected as example_listener');
    await expect(page.locator('#discogs-token')).toHaveCount(0);
    await expect(box).toHaveScreenshot('settings-discogs.png');
  });

  test('settings: backups, a local folder every day, restore confirmed with RESTORE', async ({ page }) => {
    await mockApi(page);
    const sent = [];
    page.on('request', r => { if (r.method() === 'POST' && r.url().includes('/api/backup/')) sent.push([new URL(r.url()).pathname, r.postDataJSON()]); });
    await page.goto('/#settings/backup');
    await page.addStyleTag({ content: '#toast-container, #now-playing, #bottom-nav { display: none !important; }' });
    const box = page.locator('#backup-settings');
    await expect(box).toContainText('/data/backups');
    await expect(page.locator('#backup-list li')).toHaveCount(5);  // with the Drive's
    await expect(page.locator('#backup-list li:visible')).toHaveCount(3);  // the last three, the rest on demand
    await expect(page.locator('#backup-restore')).toContainText('Careful: cannot be undone');
    await expect(page.locator('[data-settings-sum="backup"]')).toHaveText(/^every day at 03:30 · last /);
    await expect(page.locator('#backup-keep')).toHaveValue('30');
    await expect(page.locator('#backup-time')).toHaveValue('03:30');
    await page.waitForLoadState('networkidle');  // fonts and icons in
    await expect(box).toHaveScreenshot('settings-backup.png');
    await page.locator('#backup-more').click();
    await expect(page.locator('#backup-list li:visible')).toHaveCount(5);
    await expect(page.locator('#backup-more')).toBeHidden();
    await expect(page.locator('#backup-restore')).toHaveScreenshot('settings-backup-restore.png');
    await page.locator('#backup-keep').selectOption('10');
    await expect.poll(() => sent.length).toBe(1);
    expect(sent[0]).toEqual(['/api/backup/settings', { keep: 10 }]);
    await page.locator('#backup-list li').first().locator('button', { hasText: 'Restore' }).click();
    await expect(page.locator('#remove-title')).toHaveText('Restore a backup');
    await expect(page.locator('#remove-body')).toContainText('backed up first');
    await page.locator('#remove-next').click();
    await page.locator('#remove-typed').fill('restore');
    await expect(page.locator('#remove-go')).toBeDisabled();  // exactly RESTORE
    await page.locator('#remove-typed').fill('RESTORE');
    await expect(page.locator('#remove-go')).toBeEnabled();
  });

  test('settings: an hour is saved once it is typed, and the field stays', async ({ page }) => {
    await mockApi(page);
    const sent = [];
    page.on('request', r => { if (r.method() === 'POST' && r.url().includes('/api/backup/')) sent.push(r.postDataJSON()); });
    await page.goto('/#settings/backup');
    const hour = page.locator('#backup-time');
    await hour.focus();
    for (const value of ['01:30', '', '11:30', '23:30']) {  // as a browser tells it, digit by digit
      await hour.evaluate((el, v) => { el.value = v; el.dispatchEvent(new Event('change', { bubbles: true })); }, value);
      await page.waitForTimeout(100);
    }
    await expect.poll(() => sent.length).toBe(1);
    await expect(page.locator('[data-settings-sum="backup"]')).toHaveText(/^every day at 23:30/);
    expect(sent).toEqual([{ time: '23:30' }]);
    await expect(hour).toBeFocused();
    await expect(hour).toHaveValue('23:30');
    const now = await hour.inputValue();
    await hour.evaluate(el => { el.focus(); el.value = ''; el.dispatchEvent(new Event('change', { bubbles: true })); el.blur(); });
    await expect(hour, 'left empty: what is saved').toHaveValue(now);
  });

  test('settings: an hour, then another setting at once: the page shows both', async ({ page }) => {
    await mockApi(page);
    const s = { local_on: true, dir: '', keep: 30, time: '03:30', include_library: false, drive_on: true, drive_keep: 30 };
    await page.route('**/api/backup/settings', async route => {
      const b = route.request().postDataJSON();
      if (b.time) await new Promise(r => setTimeout(r, 400));  // the hour arrives last
      Object.assign(s, b);
      return route.fulfill({ json: { ok: true } });
    });
    await page.route('**/api/backup', async route => route.fulfill({ json: { settings: { ...s }, folder: '/data/backups', keep_choices: [5, 10, 30, 90], local: true, backups: [], status: { running: false, last_ok: 0, last_size: 0, error: '' } } }));
    await page.goto('/#settings/backup');
    const hour = page.locator('#backup-time');
    await hour.evaluate(el => { el.focus(); el.value = '23:30'; el.dispatchEvent(new Event('change', { bubbles: true })); });
    await page.locator('#backup-keep').selectOption('10');
    await expect.poll(() => s).toMatchObject({ time: '23:30', keep: 10 });
    await expect(hour).toHaveValue('23:30');
    await expect(page.locator('#backup-keep')).toHaveValue('10');
  });

  test('settings: an hour is saved when the page goes right after', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#settings/backup');
    await expect(page.locator('#backup-time')).toBeVisible();
    const sent = page.waitForRequest(r => r.method() === 'POST' && r.url().includes('/api/backup/settings'), { timeout: 600 });
    await page.locator('#backup-time').evaluate(el => {
      el.value = '23:30';
      el.dispatchEvent(new Event('change', { bubbles: true }));
      window.dispatchEvent(new Event('pagehide'));
    });
    expect((await sent).postDataJSON()).toEqual({ time: '23:30' });
  });

  test('settings: what is typed in Backup stays when something else is saved, and when it is refused', async ({ page }) => {
    await mockApi(page, { drive: { configured: false, client_id: '', connected: false, account: '', error: '', backups: [], pending: null } });
    await page.route('**/api/backup/drive/client', r => r.fulfill({ status: 400, json: { error: 'paste the client ID and its secret' } }));
    await page.goto('/#settings/backup');
    const again = () => page.waitForResponse(r => new URL(r.url()).pathname === '/api/backup');
    await page.locator('#backup-dir').fill('/backups/one');
    let drawn = again();
    await page.locator('#backup-keep').selectOption('10');
    await drawn;
    await page.waitForTimeout(200);
    await expect(page.locator('#backup-dir')).toHaveValue('/backups/one');
    await page.locator('#drive-client-id').fill('1-fake.apps.googleusercontent.com');
    drawn = again();
    await page.locator('#backup-drive').locator('button', { hasText: 'Save' }).click();
    await drawn;
    await page.waitForTimeout(200);
    await expect(page.locator('#drive-client-id')).toHaveValue('1-fake.apps.googleusercontent.com');
    drawn = again();
    await page.locator('button', { hasText: 'Use this folder' }).click();
    await drawn;
    await expect(page.locator('#backup-dir')).toHaveValue('');  // saved: what the server says it is
  });

  test('settings: a lost answer about the folders leaves the other pages', async ({ page }) => {
    await mockApi(page);
    await page.route('**/api/libraries', r => r.abort());
    await page.goto('/#settings/devices');
    await expect(page.locator('#settings-devices')).toContainText('Living Room');
    await expect(page.locator('#settings-folders')).toContainText('Could not load the folders.');
    await expect(page.locator('#backup-folder')).toContainText('/data/backups');
  });

  test('the first list of albums is lost: it is asked for again', async ({ page }) => {
    await mockApi(page);
    await page.route('**/api/albums', r => r.abort(), { times: 1 });
    await page.goto('/#library');
    await expect.poll(() => page.evaluate(() => albums.length)).toBeGreaterThan(0);
    await expect(page.locator('#loading')).toBeHidden();
  });

  test('settings: Google Drive backups, connected with a code entered at google.com/device', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#settings/backup');
    await page.addStyleTag({ content: '#toast-container, #now-playing, #bottom-nav { display: none !important; }' });
    const drive = page.locator('#backup-drive');
    await expect(drive).toContainText('listener@example.com');
    await expect(page.locator('#drive-on')).toBeChecked();
    await expect(page.locator('#backup-list li')).toHaveCount(5);  // 3 in the folder, 2 on the Drive, newest first
    const onDrive = page.locator('#backup-list li', { has: page.locator('.bi-cloud') });
    await expect(onDrive).toHaveCount(2);
    await expect(onDrive.locator('a', { hasText: 'Download' })).toHaveCount(0);  // it is in your Drive
    await page.waitForLoadState('networkidle');  // fonts and icons in
    await expect(page.locator('#backup-settings')).toHaveScreenshot('settings-backup-drive.png');
    await onDrive.first().locator('button', { hasText: 'Restore' }).click();
    await expect(page.locator('#remove-title')).toHaveText('Restore a backup');
  });

  test('settings: Google Drive not connected yet: the code to enter', async ({ page }) => {
    await mockApi(page, { drive: {
      configured: true, client_id: '1-fake.apps.googleusercontent.com', connected: false, account: '', error: '', backups: [],
      pending: { user_code: 'WXYZ-ABCD', verification_url: 'https://www.google.com/device', expires: 4102444800 },
    } });
    await page.goto('/#settings/backup');
    await page.addStyleTag({ content: '#toast-container, #now-playing, #bottom-nav { display: none !important; }' });
    await expect(page.locator('#drive-code')).toHaveText('WXYZ-ABCD');
    await expect(page.locator('#backup-drive')).toContainText('google.com/device');
    await page.waitForLoadState('networkidle');  // fonts and icons in
    await expect(page.locator('#backup-drive')).toHaveScreenshot('settings-backup-drive-code.png');
    const asked = page.waitForResponse(r => new URL(r.url()).pathname === '/api/backup');
    await page.locator('#backup-dir').fill('/backups/wax');
    await asked;  // the check made every 3 s while the code shows
    await page.waitForTimeout(200);
    await expect(page.locator('#backup-dir')).toHaveValue('/backups/wax');  // a folder being typed stays
  });

  test('settings: fixing one duplicate, confirmed twice', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#settings/tidy');
    await page.addStyleTag({ content: '#toast-container { display: none !important; }' });  // toasts fade at their own pace
    await expect(page.locator('#removal-help')).toContainText('.wax-trash');
    await page.locator('#duplicates-review').click();
    await page.locator('#duplicates-body > div', { hasText: 'Old rips' }).locator('button', { hasText: 'Fix…' }).click();
    await expect(page.locator('#remove-title')).toHaveText('Remove this copy?');
    await expect(page.locator('#remove-body')).toContainText('The whole folder');
    await page.mouse.move(0, 0);  // no button left hovered under the pointer
    await page.waitForTimeout(400);  // the dialog's fade in
    await expect(page.locator('#remove-modal .app-modal-content')).toHaveScreenshot('remove-step1.png', { maxDiffPixels: 6000 });  // text antialiasing varies under the dialog's layer
    await page.locator('#remove-next').click();
    await expect(page.locator('#remove-go')).toBeDisabled();
    const title = (await page.locator('#remove-body b').first().textContent()).trim();
    await page.locator('#remove-typed').fill(title.slice(0, -1));
    await expect(page.locator('#remove-go')).toBeDisabled();
    await page.locator('#remove-typed').fill(title);
    await expect(page.locator('#remove-go')).toBeEnabled();
    await page.mouse.move(0, 0);
    await expect(page.locator('#remove-modal .app-modal-content')).toHaveScreenshot('remove-step2.png', { maxDiffPixels: 6000 });  // text antialiasing varies under the dialog's layer
    await page.locator('#remove-go').click();
    await expect(page.locator('#remove-modal')).toBeHidden();
    await expect(page.locator('#duplicates-body')).not.toContainText('Old rips');
    await page.keyboard.press('Escape');
    await expect(page.locator('#trash-usage')).toContainText('Trash: 7 files');
    await page.locator('#trash-empty').click();
    await expect(page.locator('#remove-body')).toContainText('cannot be undone');
    await page.locator('#remove-next').click();
    await page.locator('#remove-typed').fill('delete');
    await expect(page.locator('#remove-go')).toBeDisabled();  // exactly DELETE
    await page.locator('#remove-typed').fill('DELETE');
    await page.locator('#remove-go').click();
    await expect(page.locator('#trash-row')).toBeHidden();
  });

  test('settings: re-sync progress', async ({ page }) => {
    await mockApi(page, { status: {
      album_info: { running: false, done: 12, total: 12, found: 9 },
      covers: { running: true, done: 25, total: 69, found: 7 },
    } });
    await page.goto('/#settings/folders');
    const box = page.locator('#settings-sync');
    await expect(box).toContainText('Re-sync in progress');
    await expect(box).toContainText('25 / 69 · 7 found');
    await expect(box).toContainText('9 found');
    await expect(page.locator('#settings-rescan')).toBeDisabled();
    await page.addStyleTag({ content: '#now-playing, #bottom-nav { display: none !important; }' });
    await expect(box).toHaveScreenshot('settings-sync.png');
  });
});

test.describe('Hearts on a like', () => {
  const heart = page => page.locator('#view-album .heart-btn[data-like="album:1"]:visible').first();
  const like = page => page.route('**/api/like', r => r.fulfill({ json: { ok: true } }));

  test('they rise, take no taps, and leave nothing behind; an unlike breaks one', async ({ page }) => {
    await openAlbum(page);
    await like(page);
    await page.evaluate(() => {
      window.effects = [];
      for (const f of ['hearts', 'broken']) { const real = WaxParticles[f]; WaxParticles[f] = el => { window.effects.push(f); real(el); }; }
    });
    const first = await heart(page).evaluate(b => b.classList.contains('liked')) ? 'broken' : 'hearts';
    await heart(page).click();
    await expect(page.locator('canvas.wx-particles')).toHaveCount(1);
    await expect(page.locator('canvas.wx-particles')).toHaveCount(0);
    if (first === 'hearts') {
      await heart(page).click();
      await expect(heart(page)).not.toHaveClass(/liked/);
      await expect(page.locator('canvas.wx-particles')).toHaveCount(0);
    }
    await heart(page).click();
    await expect.poll(() => page.evaluate(() => window.effects), { intervals: [20] }).toEqual(first === 'hearts' ? ['hearts', 'broken', 'hearts'] : ['broken', 'hearts']);
    await expect(page.locator('canvas.wx-particles')).toHaveCSS('pointer-events', 'none');
    await expect(heart(page)).toHaveClass(/liked/);
    await expect(page.locator('canvas.wx-particles')).toHaveCount(0);  // over by itself
    expect(await page.evaluate(() => WaxParticles.running())).toBe(false);
  });

  test('none with reduced motion: the heart is filled all the same', async ({ page }) => {
    await page.emulateMedia({ reducedMotion: 'reduce' });
    await openAlbum(page);
    await like(page);
    if (await heart(page).evaluate(b => b.classList.contains('liked'))) await heart(page).click();
    await expect(heart(page)).not.toHaveClass(/liked/);
    await heart(page).click();
    await expect(heart(page)).toHaveClass(/liked/);
    await expect(page.locator('canvas.wx-particles')).toHaveCount(0);
  });
});

test.describe('Design system showcase (static/lab/)', () => {
  test('themes side by side, each panel in its own theme', async ({ page }) => {
    await page.goto('/static/lab/themes.html');
    await expect(page.locator('.lab-theme')).toHaveCount(6);
    await expect(page.locator('.lab-theme[data-theme="blue-glow"] [data-face]')).toHaveText('blue');
    await expect(page.locator('#lab-version')).toHaveText(/^v\d/);
    await page.waitForLoadState('networkidle');
    for (const font of ['Saira', 'Michroma', 'Barlow', 'Montserrat', 'Press Start 2P']) {  // every panel in its own font before the picture
      await expect.poll(() => page.evaluate(f => document.fonts.check(`16px "${f}"`), font)).toBe(true);
    }
    await page.evaluate(() => document.fonts.ready);
    await page.waitForTimeout(300);  // the panels laid out again in their fonts
    await expect(page).toHaveScreenshot('lab-themes.png', { fullPage: true });
  });

  test('components: a name with a page is a link, one without is plain text; the lab stays where it is', async ({ page }) => {
    await page.goto('/static/lab/components.html');
    const link = page.locator('#link-artist a');
    await expect(link).toHaveText('Astrid Vale');
    await expect(page.locator('#link-none')).toHaveText('A Guest feat. Nobody · Orbit Songs');
    await expect(page.locator('#link-none a')).toHaveCount(0);
    await expect(page.locator('#card-1')).toContainText('Orbit Songs');  // the rest of the page is drawn
    await expect(page.locator('#heart-on .heart-btn')).toBeVisible();
    await expect(page.locator('#faces canvas')).toHaveCount(10);  // the faces of meter-faces.js, two each
    await link.click();
    expect(new URL(page.url()).hash).toBe('');
  });

  test('tokens: the roles of every theme, their contrast; the lab has a theme of its own', async ({ page }) => {
    await page.goto('/static/lab/tokens.html');
    await expect(page.locator('#roles td.mono').first()).toHaveText('--wx-bg');
    await expect(page.locator('#contrast tr').nth(1)).toContainText('16.6');  // on-surface on bg, Blue glow
    await expect(page.locator('#fonts tr[data-theme]')).toHaveCount(6);  // the fonts of every theme
    await expect(page.locator('#scale code', { hasText: 'text-sm' })).toContainText('14px');
    await page.locator('#scale-pick').fill('1.5');  // only the card follows the slider
    await expect(page.locator('#scale code', { hasText: 'text-sm' })).toContainText('21px');
    expect(await page.evaluate(() => getComputedStyle(document.querySelector('.lab-lead')).fontSize)).toBe('16px');
    await page.locator('#lab-theme').selectOption('blue-glow');
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'blue-glow');
    expect(await page.evaluate(() => localStorage.getItem('wax-design-theme'))).toBeNull();  // the app's own choice is left alone
    await page.waitForLoadState('networkidle');
    await page.addStyleTag({ content: '.lab-header { position: static; }' });  // the sticky header would cover the table
    await expect(page.locator('#roles')).toHaveScreenshot('lab-tokens-roles.png');
  });
});

test.describe('An album of many discs', () => {
  const NAMES = ['First Light', 'Paper Boats', 'Harbour Lights', 'Ember', 'Low Tide Letters', 'A Winter in the Valley', 'Lamp Oil', 'The Long Way Round, Part Two',
    'Copper', '', 'Small Hours', 'Kettle', 'Demos One', 'Demos Two'];
  const TITLES = ['Silver Garden', 'Early Lights', 'Last Tram Home', 'Slow Lantern', 'Winter Morning', 'Hollow Road', 'Amber Boats', 'Harbour Letters', 'Paper Tide', 'Northern Weather'];
  const COUNT = n => (n === 14 ? 2 : 6 + (n * 7) % 5);  // the last one is short
  const id = (disc, no) => 9000 + disc * 100 + no;

  /** Album 1 with 14 discs. `playing`: the track that plays. */
  async function open(page, { playing = 0, hash = '#album/1' } = {}) {
    await mockApi(page);
    const album = FAKE.albumDetail(1);
    const one = album.tracks[0];
    album.title = 'The Complete Recordings';
    album.set = true;
    album.tracks = NAMES.flatMap((name, d) => Array.from({ length: COUNT(d + 1) }, (_, i) => ({ ...one, id: id(d + 1, i + 1), title: TITLES[(i + d) % 10], track_no: i + 1,
      disc_no: d + 1, disc_title: name || album.title, duration: 150 + ((i * 37 + d * 11) % 200), plays: 0, listened: 0, liked: false })));
    album.track_count = album.tracks.length;
    album.duration = album.tracks.reduce((s, t) => s + t.duration, 0);
    const state = FAKE.player();
    if (playing) state.track = { ...state.track, id: playing, album_id: 1 };
    const sent = [];
    await page.route('**/api/albums/1', r => r.fulfill({ json: album }));
    await page.route('**/api/player', r => r.fulfill({ json: state }));
    page.on('request', r => { if (r.method() === 'POST' && r.url().includes('/api/player/')) sent.push([r.url().split('/api/player/')[1], r.postDataJSON()]); });
    await page.goto(`/${hash}`);
    await page.waitForLoadState('networkidle');
    return { album, sent, state };
  }
  const pick = page => page.locator('#disc-pick');
  const all = page => page.locator('#disc-all');
  const rows = page => page.locator('#disc-tracks .track-row');
  const item = (page, name) => page.getByRole('menuitemradio', { name });

  test('one disc is shown, the selector opens the others, and the choice is kept on this device', async ({ page }) => {
    const { sent } = await open(page);
    await expect(pick(page)).toHaveText('Disc 1 · First Light');
    const chips = await page.locator('.album-chips').evaluate(e => [e.offsetHeight, e.scrollWidth > e.clientWidth, document.documentElement.scrollWidth <= innerWidth]);
    if (isDesktop(page)) expect(chips[1]).toBe(false);
    else expect([chips[0] < 40, ...chips.slice(1)]).toEqual([true, true, true]);  // one row that slides, the page does not
    await expect(pick(page)).toHaveAccessibleName('Disc 1 of 14, First Light, choose a disc');
    await expect(rows(page)).toHaveCount(COUNT(1));
    await expect(page.locator('.disc-heading')).toHaveCount(0);
    await expect(page).toHaveScreenshot('discs.png');

    await pick(page).click();
    await expect(page.locator('.pop-menu button')).toHaveCount(14);
    await expect(item(page, 'First Light')).toBeFocused();
    await page.keyboard.press('1');  // a number of two digits
    await page.keyboard.press('2');
    await expect(item(page, 'Kettle')).toBeFocused();
    await page.keyboard.press('ArrowUp');
    await expect(item(page, 'Small Hours')).toBeFocused();
    await page.keyboard.press('ArrowDown');
    await page.keyboard.press('Enter');
    await expect(page.locator('.pop-menu')).toHaveCount(0);
    await expect(pick(page)).toHaveText('Disc 12 · Kettle');
    await expect(pick(page)).toBeFocused();
    await expect(page.locator('#disc-say')).toHaveText(`Disc 12, Kettle, ${COUNT(12)} tracks`);
    await expect(rows(page)).toHaveCount(COUNT(12));
    await expect(rows(page).first()).toHaveAttribute('data-track-id', String(id(12, 1)));

    // a tap plays the album from there, the buttons only this disc
    const before = NAMES.slice(0, 11).reduce((n, _, d) => n + COUNT(d + 1), 0);
    await rows(page).nth(1).locator('[data-act="row"]').click();
    await page.getByRole('button', { name: 'Play disc 12' }).click();
    await page.getByRole('button', { name: 'More for disc 12' }).click();
    await page.getByRole('menuitem', { name: 'Add to queue' }).click();
    const ids = Array.from({ length: COUNT(12) }, (_, i) => id(12, i + 1));
    await expect.poll(() => sent.length).toBe(3);
    expect(sent[0]).toEqual(['play', expect.objectContaining({ album_id: 1, index: before + 1 })]);
    expect(sent[1]).toEqual(['play', expect.objectContaining({ track_ids: ids })]);
    expect(sent[2]).toEqual(['queue/add', expect.objectContaining({ track_ids: ids, where: 'end' })]);

    await page.reload();
    await expect(pick(page)).toHaveText('Disc 12 · Kettle');
    await page.evaluate(() => _renderAlbumBody(_currentAlbum));  // drawn again after an edit: still there
    await expect(pick(page)).toHaveText('Disc 12 · Kettle');
  });

  test('the disc that plays opens first and has the sound sign; a disc without a name says its number', async ({ page }) => {
    const { state } = await open(page, { playing: id(10, 3) });
    await expect(pick(page)).toHaveText('Disc 10');
    await expect(rows(page).nth(2)).toHaveClass(/track-current/);
    state.track = { ...state.track, id: id(11, 1) };  // the music goes on: the page does not change by itself
    await page.evaluate(() => pollPlayer());
    await expect(rows(page)).toHaveCount(COUNT(10));
    await expect(pick(page)).toHaveText('Disc 10');
    await pick(page).click();
    await expect(item(page, 'Disc 10')).toHaveAttribute('aria-checked', 'true');
    await expect(item(page, 'Disc 10')).toBeInViewport();
    await page.keyboard.press('Escape');
    for (const part of [0.25, 0.5, 0.75]) {  // the button between two pixels: the list still opens where there is room
      await page.evaluate(p => { document.getElementById('disc-bar').style.transform = `translateY(${p}px)`; }, part);
      await pick(page).click();
      await expect(item(page, 'Disc 10')).toBeInViewport({ ratio: 1 });
      await page.keyboard.press('Escape');
    }
    await page.evaluate(() => { document.getElementById('disc-bar').style.transform = ''; });
    await pick(page).click();
    await expect(item(page, 'Small Hours').getByLabel('Playing')).toBeVisible();
    await expect(page.locator('.pop-menu .bi-volume-up-fill')).toHaveCount(1);
    await expect(page).toHaveScreenshot('discs-open.png');
    await page.keyboard.press('Escape');
    await expect(pick(page)).toBeFocused();
    await expect(page.locator('#view-album')).toBeVisible();
  });

  test('"All" is one list; the bar stays and says the disc one is in, a choice goes there', async ({ page }) => {
    const { album } = await open(page);
    await expect(all(page)).toHaveAttribute('aria-pressed', 'false');
    await all(page).click();
    await expect(all(page)).toHaveAttribute('aria-pressed', 'true');
    await expect(rows(page)).toHaveCount(album.tracks.length);
    await expect(page.locator('.disc-heading')).toHaveCount(14);
    const underBar = n => page.evaluate(d => document.querySelector(`#disc-tracks .disc-heading[data-disc="${d}"]`).getBoundingClientRect().top
      - document.getElementById('disc-bar').getBoundingClientRect().bottom, n);

    await pick(page).click();
    await item(page, 'Low Tide Letters').click();
    await expect(pick(page)).toHaveText('Disc 5 · Low Tide Letters');
    expect(Math.abs(await underBar(5))).toBeLessThan(2);
    await expect(page).toHaveScreenshot('discs-all.png');

    await page.evaluate(() => document.querySelector('#disc-tracks .disc-heading[data-disc="7"]').scrollIntoView({ block: 'start', behavior: 'instant' }));
    await page.evaluate(() => window.scrollBy({ top: 60, behavior: 'instant' }));
    await expect(pick(page)).toHaveText('Disc 7 · Lamp Oil');
    await expect(page.locator('#disc-bar')).toBeInViewport();

    await pick(page).click();  // the last one is too short to come up to the bar
    await item(page, 'Demos Two').click();
    await page.waitForTimeout(100);
    await expect(pick(page)).toHaveText('Disc 14 · Demos Two');

    await all(page).click();  // back to the one disc that the bar says, from its first track
    await expect(rows(page)).toHaveCount(2);
    await expect(rows(page).first()).toBeInViewport();
    await all(page).click();
    await expect(pick(page)).toHaveText('Disc 14 · Demos Two');
    await expect(rows(page).last()).toBeInViewport();
    await page.reload();  // it opens with one disc
    await expect(all(page)).toHaveAttribute('aria-pressed', 'false');
  });

  test('what is done meanwhile stays: a like, the disc behind Now Playing, a list open while the page is drawn again', async ({ page }) => {
    await open(page, { playing: id(2, 1) });
    await page.route('**/api/like', r => r.fulfill({ json: { ok: true } }));
    const choose = async name => { await pick(page).click(); await item(page, name).click(); };
    const heart = page.locator(`#disc-tracks [data-like="track:${id(2, 2)}"]`);
    await heart.click();
    await expect(heart).toHaveClass(/liked/);
    await choose('Ember');
    await page.evaluate(t => showLike('track', t, true), id(5, 1));  // on another screen
    await choose('Low Tide Letters');
    await expect(page.locator(`#disc-tracks [data-like="track:${id(5, 1)}"]`)).toHaveClass(/liked/);
    await choose('Paper Boats');
    await expect(heart).toHaveClass(/liked/);

    await choose('Ember');
    await page.evaluate(() => NowPlaying.openScreen());
    await landed(page);
    await page.evaluate(() => NowPlaying.close());
    await expect(page.locator('#np-full')).toBeHidden();
    await expect(pick(page)).toHaveText('Disc 4 · Ember');

    await pick(page).click();
    await page.keyboard.press('ArrowRight');  // not the next album
    await expect(page.locator('.pop-menu')).toBeVisible();
    expect(await page.evaluate(() => location.hash)).toBe('#album/1');
    await page.evaluate(() => _renderAlbumBody(_currentAlbum));
    await item(page, 'Kettle').click();
    await expect(pick(page)).toHaveText('Disc 12 · Kettle');
    await expect(pick(page)).toBeFocused();
    await page.evaluate(() => Discs.choose(99));  // a disc the album does not have
    await expect(pick(page)).toHaveText('Disc 12 · Kettle');
  });

  test('opened for a track: its disc, the track in view', async ({ page }) => {
    await open(page, { playing: id(2, 1), hash: '#library' });
    await page.evaluate(t => showAlbum(1, t), id(9, 8));
    await expect(pick(page)).toHaveText('Disc 9 · Copper');
    await expect(rows(page).nth(7)).toBeInViewport();
    await page.evaluate(() => { location.hash = '#library'; });
    await expect(page.locator('#view-album')).toBeHidden();
    await page.evaluate(() => showAlbum(1));  // and not for that track again
    await expect(pick(page)).toHaveText('Disc 2 · Paper Boats');
  });

  test('large text: "All" goes below the name', async ({ page }) => {
    test.skip(isDesktop(page));
    await page.addInitScript(() => localStorage.setItem('wp.discs', '[[1, 8]]'));
    await open(page);
    await page.evaluate(() => document.documentElement.style.setProperty('--wx-text-scale', '1.3'));
    await expect.poll(() => page.evaluate(() => getComputedStyle(document.getElementById('disc-bar')).top === `${document.querySelector('body > header').offsetHeight}px`)).toBe(true);
    const [name, button] = [await pick(page).boundingBox(), await all(page).boundingBox()];
    expect(button.y).toBeGreaterThanOrEqual(name.y + name.height);
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
  });
});

test.describe('Sets: albums grouped into one', () => {
  const dialog = page => page.locator('#set-modal');
  const names = page => dialog(page).locator('.set-name').evaluateAll(els => els.map(e => e.value));

  async function open(page, hash) {
    await mockApi(page, { live: true });
    await page.goto(`/${hash}`);
    await page.waitForLoadState('networkidle');
  }

  test('from an album: the likely set filled in, its order changed, grouped, taken apart, brought back', async ({ page }) => {
    await open(page, '#album/9');
    await expect(page.locator('.set-hint')).toContainText('Disc 2 of a set of 2?');
    await expect(page.locator('.set-hint')).toHaveScreenshot('set-hint.png');
    await page.locator('.set-hint').getByText('Group discs').click();
    await expect(dialog(page).locator('#set-title')).toHaveValue('Tides');
    expect(await names(page)).toEqual(['Paper Lanterns', 'Slow Weather']);
    await expect(page).toHaveScreenshot('set-group.png');

    // the handle dragged with the mouse, then the arrow keys
    const grip = n => dialog(page).locator('.set-grip').nth(n);
    const a = await grip(0).boundingBox(), b = await grip(1).boundingBox();
    await page.mouse.move(a.x + a.width / 2, a.y + a.height / 2);
    await page.mouse.down();
    await page.mouse.move(b.x + b.width / 2, b.y + b.height / 2 + 6, { steps: 5 });
    await page.mouse.up();
    expect(await names(page)).toEqual(['Slow Weather', 'Paper Lanterns']);
    await grip(1).focus();
    await page.keyboard.press('ArrowUp');
    expect(await names(page)).toEqual(['Paper Lanterns', 'Slow Weather']);

    // without dragging: a tap on the handle, and Enter on it
    await expect(page.locator('.pop-menu')).toHaveCount(0);  // a drag opens none
    await grip(0).click();
    await page.getByRole('menuitem', { name: 'Move down' }).click();
    expect(await names(page)).toEqual(['Slow Weather', 'Paper Lanterns']);
    await expect(dialog(page).locator('#set-say')).toHaveText('Paper Lanterns is now 2 of 2');
    await expect(page.getByRole('menuitem', { name: 'Move down' })).toHaveAttribute('aria-disabled', 'true');
    await page.keyboard.press('Escape');
    await expect(dialog(page)).toBeVisible();
    await expect(grip(1)).toBeFocused();
    await page.keyboard.press('Enter');
    await page.getByRole('menuitem', { name: 'Move up' }).press('Enter');
    expect(await names(page)).toEqual(['Paper Lanterns', 'Slow Weather']);
    await page.keyboard.press('Escape');
    await grip(0).press('ArrowDown');
    await expect(dialog(page).locator('#set-say')).toHaveText('Paper Lanterns is now 2 of 2');
    await grip(1).press('ArrowUp');
    await expect(dialog(page).locator('#set-say')).toHaveText('Paper Lanterns is now 1 of 2');
    await page.waitForTimeout(320);
    await grip(0).evaluate(el => el.dispatchEvent(new MouseEvent('click', { bubbles: true, detail: 1 })));  // a screen reader's, without a press
    await expect(page.locator('.pop-menu')).toBeVisible();
    await page.keyboard.press('Escape');

    await dialog(page).locator('.set-name').nth(1).fill('Slow');
    await dialog(page).locator('#set-search').fill('harbour lights');  // another album added
    await dialog(page).locator('#set-found .set-add').first().click();
    await expect(dialog(page).locator('#set-save')).toHaveText('Group 3 discs');
    await dialog(page).locator('.set-remove').nth(2).click();
    await dialog(page).locator('#set-save').click();

    await expect(page.locator('#detail-body h3').first()).toHaveText('Tides');
    await expect(page.locator('#detail-body .disc-heading')).toHaveCount(2);
    await expect(page.locator('#detail-body .disc-heading').nth(1)).toContainText('Slow');
    await expect(page.locator('#nav-badge')).toHaveText('11 albums');
    await page.evaluate(() => Toasts.clear());
    await expect(page.locator('#toast-container .app-toast:not(.closing)')).toHaveCount(0);
    await page.mouse.move(0, 0);
    await expect(page).toHaveScreenshot('set-album.png');

    await page.getByRole('button', { name: 'Edit set' }).click();
    await page.locator('#set-ungroup').click();
    await expect(page.locator('#detail-body h3').first()).toHaveText('Paper Lanterns');
    await page.locator('#toast-container').getByText('Undo').click();
    await expect(page.locator('#detail-body h3').first()).toHaveText('Tides');

    // closed before the answer: its page shows an album, not a set that is no more
    let go;
    const held = new Promise(r => { go = r; });
    await page.route('**/api/sets/*/ungroup', async route => { await held; return route.fallback(); });
    await page.getByRole('button', { name: 'Edit set' }).click();
    await page.locator('#set-ungroup').click();
    await page.evaluate(() => { AppModal.close('set-modal'); });
    await expect(page.locator('#set-modal')).toBeHidden();
    go();
    await expect(page.locator('#detail-body h3').first()).toHaveText('Paper Lanterns');
  });

  test('all on one disc: numbers typed, dragged and moved with the keys, made, undone', async ({ page }) => {
    await open(page, '#album/9');
    await page.locator('.set-hint').getByText('Group discs').click();
    const rows = dialog(page).locator('#set-tracks .set-track');
    const titles = async n => (await rows.locator('.text-on-surface.truncate').allTextContents()).slice(0, n);
    const number = n => rows.nth(n).locator('.track-number');
    await expect(rows.first()).toBeHidden();
    await dialog(page).getByRole('radio').nth(1).click();
    await expect(rows).toHaveCount(12);
    await expect(dialog(page).locator('#set-count')).toHaveText('12 tracks');
    await expect(dialog(page).locator('#set-order')).toContainText('Order: as chosen');
    const was = await titles(4);

    await number(0).fill('3');  // Tab goes on to the next row, whose number is chosen
    await page.keyboard.press('Tab');
    await expect.poll(() => titles(4)).toEqual([was[1], was[2], was[0], was[3]]);
    await expect(dialog(page).locator('#set-order')).toContainText('by hand');
    await expect(dialog(page).locator('#set-say')).toHaveText(`${was[0]} is now 3 of 12`);
    await expect(rows.nth(0).locator('.set-grip, .track-number').first()).toBeVisible();
    await number(1).fill('');  // nothing typed: as before
    await page.keyboard.press('Enter');
    await expect(number(1)).toHaveValue('2');
    await expect(number(1)).toBeFocused();
    await rows.nth(2).locator('.set-grip').focus();
    await page.keyboard.press('ArrowUp');
    await expect.poll(() => titles(3)).toEqual([was[1], was[0], was[2]]);
    const a = await rows.nth(1).locator('.set-grip').boundingBox(), b = await rows.nth(0).locator('.set-grip').boundingBox();
    await page.mouse.move(a.x + a.width / 2, a.y + a.height / 2);
    await page.mouse.down();
    await page.mouse.move(b.x + b.width / 2, b.y + b.height / 2 - 6, { steps: 5 });
    await page.mouse.up();
    await expect.poll(() => titles(3)).toEqual([was[0], was[1], was[2]]);

    await number(4).fill('1');
    await page.keyboard.press('Enter');
    await expect(rows.nth(4)).toContainText(was[3]);
    const hand = await titles(5);
    await dialog(page).locator('#set-order').click();  // another order, and back to one's own
    await page.getByRole('menuitemradio', { name: 'as chosen' }).click();
    await expect.poll(() => titles(4)).toEqual(was);
    await dialog(page).locator('#set-order').click();
    await page.getByRole('menuitemradio', { name: 'by hand' }).click();
    await expect.poll(() => titles(5)).toEqual(hand);
    await page.evaluate(() => document.activeElement.blur());
    await page.mouse.move(0, 0);
    await expect(page).toHaveScreenshot('one-disc-step.png');

    await dialog(page).locator('#set-save').click();
    await expect(page.locator('#detail-body h3').first()).toHaveText('Tides');
    await expect(page.locator('#detail-body .disc-heading')).toHaveCount(0);
    await expect(page.locator('#detail-body .track-row')).toHaveCount(12);
    await expect(page.locator('#detail-body .track-no').nth(11)).toHaveText('12');
    await expect(page.locator('#toast-container')).toContainText('Made one disc of 12 tracks');
    await expect(page).toHaveScreenshot('one-disc-album.png');
    await page.locator('#toast-container').getByText('Undo').click();
    await expect(page.locator('#detail-body h3').first()).toHaveText('Paper Lanterns');  // the first of them, as after Ungroup
    await expect(page.locator('.set-hint')).toBeVisible();
  });

  test('one disc: a number still being typed counts, whatever is pressed next', async ({ page }) => {
    await open(page, '#album/9');
    const step = async () => {
      await page.locator('.set-hint').getByText('Group discs').click();
      await dialog(page).getByRole('radio').nth(1).click();
    };
    const rows = dialog(page).locator('#set-tracks .set-track');
    const titles = async n => (await rows.locator('.text-on-surface.truncate').allTextContents()).slice(0, n);
    /** A press that lasts: what is drawn meanwhile must not swallow it. */
    const press = async where => {
      await where.scrollIntoViewIfNeeded();  // a click before may have scrolled the list
      const b = await where.boundingBox();
      await page.mouse.move(b.x + b.width / 2, b.y + b.height / 2);
      await page.mouse.down();
      await page.waitForTimeout(80);
      await page.mouse.up();
    };
    const type = async (n, text) => { await rows.nth(n).locator('.track-number').click(); await page.keyboard.type(text); };
    await step();
    const was = await titles(12);
    await type(0, '2');
    await press(dialog(page).locator('#set-order b'));
    await expect(page.getByRole('menu')).toHaveAttribute('aria-label', 'Order: by hand');
    await page.getByRole('menuitemradio', { name: 'by hand' }).click();
    expect(await titles(3)).toEqual([was[1], was[0], was[2]]);
    await type(0, '3');
    await press(dialog(page).locator('[data-one="false"] span:visible'));
    await expect(rows.first()).toBeHidden();
    await dialog(page).getByRole('radio').nth(1).click();
    expect(await titles(3)).toEqual([was[0], was[2], was[1]]);

    let go;  // the tracks of another album come while a number is half typed
    const held = new Promise(r => { go = r; });
    await page.route('**/api/sets/draft?*alone=1', async route => { await held; return route.fallback(); });
    await dialog(page).locator('#set-search').fill('harbour lights');
    await dialog(page).locator('#set-found .set-add').first().click();
    await type(0, '1');
    go();
    await expect(rows).not.toHaveCount(12);
    await page.keyboard.type('2');
    await expect(rows.nth(0).locator('.track-number')).toHaveValue('12');
    await page.keyboard.press('Enter');
    await expect(rows.nth(11)).toContainText(was[0]);
    await expect(rows.nth(11).locator('.track-number')).toBeFocused();
    await expect(rows.nth(11)).toBeInViewport();
    await page.keyboard.type('3');  // in place of the 12
    await page.keyboard.press('Enter');
    await expect(rows.nth(2)).toContainText(was[0]);
    const end = await rows.last().getAttribute('data-key');  // the number that has the focus is far up: the list stays with the finger
    await dialog(page).locator('#set-body').evaluate(e => { e.scrollTop = e.scrollHeight; });
    const above = await rows.nth(-2).boundingBox(), grip = await rows.last().locator('.set-grip').boundingBox();
    await page.mouse.move(grip.x + grip.width / 2, grip.y + grip.height / 2);
    await page.mouse.down();
    await page.mouse.move(grip.x + grip.width / 2, above.y + above.height / 2 - 6, { steps: 4 });
    await page.mouse.up();
    await expect(rows.nth(-2)).toHaveAttribute('data-key', end);
    const first = await rows.first().getAttribute('data-key'), steps = await rows.count() - 1;
    await rows.first().locator('.set-grip').focus();
    for (let i = 0; i < steps; i++) await page.keyboard.press('ArrowDown');  // the list goes along
    await expect(rows.last()).toHaveAttribute('data-key', first);
    await expect(rows.last().locator('.set-grip')).toBeInViewport({ ratio: 1 });

    let sent;
    await page.route('**/api/sets', r => { sent = r.request().postDataJSON(); return r.fallback(); });
    const last = await rows.last().getAttribute('data-key');
    await rows.last().locator('.track-number').click();
    await page.keyboard.type('1');
    await press(dialog(page).locator('#set-save'));
    await expect(dialog(page)).toBeHidden();
    expect(`t${sent.tracks[0].id}`).toBe(last);
  });

  test('one disc: as chosen follows the albums, and a track that is away keeps its place', async ({ page }) => {
    await open(page, '#album/9');
    await page.locator('.set-hint').getByText('Group discs').click();
    const rows = dialog(page).locator('#set-tracks .set-track');
    const keys = () => rows.evaluateAll(els => els.map(e => e.dataset.key));
    await dialog(page).getByRole('radio').nth(1).click();
    const was = await keys();
    await dialog(page).getByRole('radio').nth(0).click();
    await dialog(page).locator('#set-discs .set-grip').nth(1).focus();
    await page.keyboard.press('ArrowUp');
    await dialog(page).getByRole('radio').nth(1).click();
    await expect(dialog(page).locator('#set-order')).toContainText('as chosen');
    expect(await keys()).toEqual([...was.slice(6), ...was.slice(0, 6)]);
    await dialog(page).getByRole('button', { name: 'Close', exact: true }).click();
    await expect(dialog(page)).toBeHidden();
    await page.waitForLoadState('networkidle');

    const away = await page.evaluate(async () => (await fetch('/api/sets/draft?albums=1,9')).json());
    away.merged = true;
    Object.assign(away.tracks[2], { id: null, missing: true, disc: '' });
    await page.route('**/api/sets/draft?albums=9', route => route.fulfill({ json: away }));
    await page.evaluate(() => { AlbumSets.open([9]); });
    await expect(rows.nth(2)).toContainText('Not in the library right now');
    await dialog(page).locator('#set-search').fill('harbour lights');
    await dialog(page).locator('#set-found .set-add').first().click();
    await expect(rows).not.toHaveCount(12);
    await expect(rows.nth(2)).toContainText('Not in the library right now');
  });

  test('an album is added to a disc of one: its tracks come along, and go with it', async ({ page }) => {
    await open(page, '#album/9');
    await page.locator('.set-hint').getByText('Group discs').click();
    await dialog(page).getByRole('radio').nth(1).click();
    const rows = dialog(page).locator('#set-tracks .set-track');
    await dialog(page).locator('#set-search').fill('harbour lights');
    await dialog(page).locator('#set-found .set-add').first().click();
    await expect(rows).not.toHaveCount(12);
    await expect(dialog(page).locator('#set-save')).toBeEnabled();
    const all = await rows.count();
    await expect(dialog(page).locator('#set-save')).toContainText('Make one disc');
    await dialog(page).getByRole('radio').nth(0).click();
    await dialog(page).locator('.set-remove').nth(0).click();
    await dialog(page).getByRole('radio').nth(1).click();
    await expect(rows).toHaveCount(all - 6);
    expect(await dialog(page).locator('.track-number').evaluateAll(els => els.map(e => e.value))).toEqual(Array.from({ length: all - 6 }, (_, i) => String(i + 1)));
  });

  test('one album of two discs is made one disc from its page, and has its discs again', async ({ page }) => {
    await mockApi(page, { live: true });
    const album = FAKE.albumDetail(1);
    album.set_hint = null;
    album.tracks = album.tracks.map((t, i) => ({ ...t, disc_no: 1 + Math.floor(i / 3), track_no: 1 + (i % 3) }));
    const tracks = album.tracks.map((t, i) => ({ id: t.id, ref: `t${t.id}`, title: t.title, artist: t.artist, duration: t.duration, art_hash: '', file: `0${1 + (i % 3)}.flac`, file_number: 1 + (i % 3),
      tag_disc: t.disc_no, tag_number: t.track_no, disc: 'a', number: i + 1, missing: false }));
    const step = { set: '', cover: '', title: album.title, artist: album.artist, year: album.year, genre: album.genre, more: [], merged: false, order_from: 'tags', tracks,
      discs: [{ id: 1, ref: 'a', name: album.title, title: album.title, artist: album.artist, year: album.year, track_count: 6, duration: 1, art_hash: album.art_hash, disc_count: 2, missing: false }] };
    let asked = '', sent;
    await page.route('**/api/albums/1', r => r.fulfill({ json: album }));
    await page.route('**/api/sets/draft?*', r => { asked = r.request().url().split('?')[1]; return r.fulfill({ json: step }); });
    await page.route('**/api/sets', r => { sent = r.request().postDataJSON(); return r.fulfill({ json: { ok: true, album: 1 } }); });
    await page.goto('/#album/1');
    await page.waitForLoadState('networkidle');
    await expect(page.locator('.one-disc-line')).toContainText('2 discs');
    await expect(page.locator('.one-disc-line')).toHaveScreenshot('one-disc-line.png');
    await page.getByRole('button', { name: 'Make one disc' }).click();
    await expect.poll(() => asked).toBe('albums=1&alone=1');
    await expect(dialog(page).locator('#set-heading')).toHaveText('Make one disc');
    await expect(dialog(page).locator('#set-tracks .set-track').nth(3)).toContainText('Disc 2, track 1');
    await expect(dialog(page).locator('#set-order')).toContainText('disc after disc');
    await expect(dialog(page).locator('#set-search')).toBeHidden();
    await expect(page).toHaveScreenshot('one-disc-alone.png');
    await dialog(page).locator('#set-save').click();
    await expect(dialog(page)).toBeHidden();
    expect([sent.merged, sent.tracks, sent.genre]).toEqual([true, tracks.map(t => ({ id: t.id })), album.genre]);

    Object.assign(step, { set: 'x', merged: true });  // later: the step of that set
    await page.evaluate(() => { AlbumSets.open([1]); });
    await expect(dialog(page).locator('#set-ungroup')).toHaveText('Back to 2 discs');
    await expect(dialog(page).locator('#set-one')).toBeHidden();
  });

  test('the step says that it works, takes no second press, and says when nobody answered', async ({ page }) => {
    await open(page, '#album/9');
    let go, sent = 0;
    const held = new Promise(r => { go = r; });
    let lost = 'all';
    await page.route('**/api/sets', async route => {
      sent += 1;
      if (lost === 'all') return route.abort();
      if (lost) return route.fulfill({ status: 200, contentType: 'application/json', body: '{"alb' });  // cut off on its way
      await held;
      return route.fallback();
    });
    await page.locator('.set-hint').getByText('Group discs').click();
    const save = dialog(page).locator('#set-save');
    await save.click();
    await expect(dialog(page).locator('#set-error')).toContainText('It may be done all the same');
    await expect(save).toHaveText('Group 2 discs');
    await expect(save).toBeEnabled();

    lost = 'half';
    await save.click();
    await expect.poll(() => sent).toBe(2);
    await expect(dialog(page).locator('#set-error')).toContainText('It may be done all the same');
    await expect(save).toBeEnabled();

    lost = '';
    await save.click();
    await expect(save).toHaveText('Grouping…');
    await expect(save).toBeDisabled();
    await expect(dialog(page).locator('#set-error')).toBeEmpty();
    await dialog(page).locator('.set-grip').nth(1).focus();
    await page.keyboard.press('ArrowUp');  // drawn again meanwhile: still at work
    await expect(save).toHaveText('Grouping…');
    await page.evaluate(() => AlbumSets.save());
    await expect(dialog(page).locator('#set-cancel')).toHaveText('Close');  // it stops nothing
    await expect(dialog(page).locator('.set-footer')).toHaveScreenshot('set-working.png', { animations: 'disabled' });
    expect(sent).toBe(3);
    const news = dialog(page).locator('#set-news');
    await expect(news).toBeHidden();
    await expect(news).toHaveText('It takes longer than usual. You can close this, it goes on.', { timeout: 8000 });
    await expect(dialog(page).locator('.set-footer')).toHaveScreenshot('set-slow.png', { animations: 'disabled' });
    go();
    await expect(page.locator('#detail-body h3').first()).toHaveText('Tides');

    await page.getByRole('button', { name: 'Edit set' }).click();
    await expect(news).toBeEmpty();
    await expect(save).toHaveText('Save');
    await expect(dialog(page).locator('#set-cancel')).toHaveText('Cancel');
    await expect(dialog(page).locator('#set-ungroup')).toBeEnabled();
    let take;
    const waits = new Promise(r => { take = r; });
    await page.route('**/api/sets/*/ungroup', async route => { await waits; return route.fallback(); });
    await dialog(page).locator('#set-ungroup').click();
    await expect(save).toHaveText('Ungrouping…');
    await expect(dialog(page).locator('#set-ungroup')).toBeDisabled();
    take();
    await expect(page.locator('#detail-body h3').first()).toHaveText('Paper Lanterns');
  });

  test('covers selected on the wall, in the order they are tapped', async ({ page }) => {
    await open(page, '#library');
    const card = id => page.locator(`#library-grid [data-album-id="${id}"]`);
    if (isDesktop(page)) {
      await page.locator('#shortcuts-btn').click();
      await page.getByRole('menuitem', { name: 'Select albums' }).click();
      await expect(page.locator('#select-count')).toHaveText('Tap the covers to group');
      await card(7).click();
    } else {  // a phone: a long press starts it, and does not open the album
      await card(7).scrollIntoViewIfNeeded();
      const box = await card(7).boundingBox();
      const at = { pointerType: 'touch', pointerId: 5, bubbles: true, clientX: box.x + 40, clientY: box.y + 40 };
      await page.clock.resume();
      await card(7).locator('.select-on').dispatchEvent('pointerdown', at);
      await expect(page.locator('#select-count')).toHaveText('1 selected');
      await card(7).locator('.select-on').dispatchEvent('pointerup', at);
      await card(7).locator('.select-on').dispatchEvent('click');
      await expect(page.locator('#view-album')).toBeHidden();
      await expect(page.locator('#select-count')).toHaveText('1 selected');
    }
    await expect(page.locator('#select-group')).toBeDisabled();
    for (const id of [3, 5, 2, 11]) await card(id).click();
    await card(11).click();  // out again
    await expect(page.locator('#select-count')).toHaveText('4 selected');
    await page.evaluate(() => window.scrollTo(0, 0));
    await page.mouse.move(0, 0);
    await expect(page).toHaveScreenshot('library-select.png');
    await page.locator('#select-group').click();
    await expect(dialog(page).locator('.set-disc')).toHaveCount(4);
    expect(await names(page)).toEqual(['Neon Atlas', 'Glass Orchard', 'Low Tide Radio', 'Night Ferry']);
    await dialog(page).locator('#set-cover').click();  // each disc has its own cover: choose
    await expect(dialog(page).locator('.set-cover-choice')).toHaveCount(4);
    await dialog(page).locator('.set-cover-choice').nth(2).click();
    await dialog(page).locator('#set-title').fill('Four of a Kind');
    await dialog(page).locator('#set-save').click();
    await expect(page.locator('#detail-body h3').first()).toHaveText('Four of a Kind');
    await expect(page.locator('body')).not.toHaveClass(/selecting/);
    await expect(page.locator('#disc-pick')).toHaveText('Disc 1 · Neon Atlas');  // four discs: one at a time
    await expect(page.locator('#detail-body .disc-heading')).toHaveCount(0);
    await page.locator('#disc-pick').click();
    await page.getByRole('menuitemradio', { name: 'Low Tide Radio' }).click();
    await expect(page.locator('#disc-pick')).toHaveText('Disc 3 · Low Tide Radio');
  });

  test('the library finds a set by a disc, and the queue names its discs', async ({ page }) => {
    await open(page, '#album/1');
    await page.locator('.set-hint').getByText('Group discs').click();
    await page.locator('#set-save').click();
    await expect(page.locator('#detail-body h3').first()).toHaveText('Tides');
    await page.locator('#detail-body .disc-heading').nth(1).getByRole('button', { name: 'Add disc 2 to the queue' }).click();
    await page.locator('#np-queue').click();
    await expect(page.locator('#queue-list .queue-disc').last()).toHaveText('Disc 2 · Slow Weather');
    await page.evaluate(() => { closeQueue(); location.hash = '#library'; });
    await page.locator('#filter-input').fill('slow weather');
    await expect(page.locator('#library-grid [data-album-id]')).toHaveCount(1);
    await expect(page.locator('#library-grid')).toContainText('Disc 2: Slow Weather');
    await expect(page.locator('#library-grid')).toContainText('2 discs');
  });

  test('Settings lists the likely sets; one refused is not suggested again', async ({ page }) => {
    await open(page, '#settings/tidy');
    await expect(page.locator('#sets-summary')).toHaveText('1 likely set of discs shown as separate albums');
    await page.locator('#sets-review').click();
    await expect(page.locator('#sets-modal .set-suggestion')).toContainText('Tides');
    await expect(page.locator('#sets-modal .app-modal-content')).toHaveScreenshot('sets-review.png');
    await page.locator('#sets-modal').getByText('Not a set').click();
    await expect(page.locator('#sets-summary')).toHaveText('No discs to group.');
    await page.locator('#toast-container').getByText('Undo').click();
    await expect(page.locator('#sets-summary')).toHaveText('1 likely set of discs shown as separate albums');
  });

  test('the grouping step with the largest text, in each theme', async ({ page }) => {
    await page.addInitScript(() => localStorage.setItem('wax-design-text-size', 'larger'));
    await open(page, '#album/9');
    await page.locator('.set-hint').getByText('Group discs').click();
    await expect(dialog(page).locator('#set-title')).toHaveValue('Tides');
    for (const theme of ['blue-glow', 'silver-hifi', 'pixel']) {  // the two widest fonts too
      await page.evaluate(id => WaxDesign.apply(id), theme);
      await page.waitForLoadState('networkidle');
      const fits = await dialog(page).locator('.app-modal-content').evaluate(el => [...el.querySelectorAll('*')].every(x => x.getBoundingClientRect().right <= el.getBoundingClientRect().right + 1));
      expect(fits).toBe(true);
      await expect(page).toHaveScreenshot(`set-group-${theme}-larger.png`);
    }
  });
});

test.describe('Track titles online: an edition is picked, the files left alone', () => {
  const form = page => page.locator('#details-modal');
  const box = page => page.locator('#titles-modal');
  const ONLINE = ['Harbour Lights Out', 'The Long Way Round', 'Small Hours', 'Northern Window', 'Last Tram Home'];

  /** Edit album of an album whose files all say "Track Title", and the search there. `answers`: what the server says to each search. */
  async function open(page, answers) {
    await mockApi(page, { live: true });
    const sent = [];
    await page.route('**/api/albums/1/titles/find', async route => {
      sent.push(route.request().postDataJSON());
      const a = answers[Math.min(sent.length, answers.length) - 1];
      if (a === 'never') return;
      await route.fulfill({ status: a.why ? 503 : 200, json: a });
    });
    await page.goto('/#album/1');
    await page.waitForLoadState('networkidle');
    const ours = await page.evaluate(() => _currentAlbum.tracks.map(t => ({ id: t.id, no: t.track_no, duration: t.duration })));
    const line = (from, to, more, names, fits) => ({
      id: more.id, editions: 1, from, to, country: '', format: 'CD', track_count: ours.length, fits, changes: ours.length, first: names.slice(0, 4), ...more,
      titles: ours.map((t, i) => ({ track: t.id, disc: 1, no: t.no, old: 'Track Title', new: names[i] || '', duration: t.duration, length: i === 3 ? 192 : t.duration, fits: names[i] ? i !== 3 : null, same: false })),
    });
    const found = { editions: [
      line(1998, 2021, { id: 'demo-1', editions: 8, format: '' }, ONLINE, 4),
      line(1998, 1998, { id: 'demo-2', country: 'Japan' }, ['夜の港', '雨のあと', '小さな時間'], 4),
      line(0, 0, { id: 'demo-3', track_count: 16 }, ONLINE, null),
    ] };
    answers.forEach((a, i) => { if (a === 'found') answers[i] = found; });
    await page.locator('#detail-body button', { hasText: /^\s*Edit\s*$/ }).click();
    await form(page).getByText('Find the track titles online').click();
    return sent;
  }

  test('the editions, the titles of one, used and undone', async ({ page }) => {
    await open(page, ['found']);
    const lines = box(page).locator('.titles-edition');
    await expect(lines).toHaveCount(3);
    await expect(lines.nth(0)).toContainText('1998 to 2021');
    await expect(lines.nth(0)).toContainText('8 editions');
    await expect(lines.nth(1)).toContainText('1998 · Japan');
    await expect(lines.nth(2)).toContainText('Date unknown');
    await expect(lines.nth(2).locator('.titles-fit')).toHaveCount(0);  // no lengths online: nothing is said
    await page.mouse.move(0, 0);
    await expect(page).toHaveScreenshot('titles-editions.png');
    await lines.nth(0).click();
    await expect(box(page).getByRole('heading')).toHaveText('New titles');
    const ticks = box(page).getByRole('checkbox');
    await expect(ticks.nth(0)).toBeChecked();
    await expect(ticks.nth(3)).not.toBeChecked();  // its length does not fit
    await expect(page).toHaveScreenshot('titles-new.png');

    const body = page.waitForRequest(r => r.url().endsWith('/api/albums/1/titles'));
    await ticks.nth(1).uncheck();
    await ticks.nth(3).check();
    await box(page).getByText('Use these titles').click();
    const sent = (await body).postDataJSON();
    expect(Object.keys(sent).sort()).toEqual(['edition', 'tracks']);  // never a title
    expect(sent.edition).toBe('demo-1');
    await expect(box(page)).toBeHidden();
    await expect(form(page)).toContainText('from online');
    await expect(page.locator('#detail-body')).toContainText('(Album Version)');  // as the pretend server has that edition
    await page.locator('#toast-container').getByText('Undo').click();
    await expect(page.locator('#detail-body')).not.toContainText('(Album Version)');
    const asked = page.waitForRequest(r => r.url().includes('/api/tracks?'));  // the list of tracks that was read before is read anew
    await page.evaluate(() => { AppModal.hide('details-modal'); location.hash = '#library/tracks'; });
    await asked;
    await expect(form(page)).not.toContainText('from online');
  });

  test('back to the files’ titles, and what was typed in the form stays', async ({ page }) => {
    await open(page, ['found']);
    await box(page).locator('.titles-edition').first().click();
    await box(page).getByText('Use these titles').click();
    await expect(box(page)).toBeHidden();
    await form(page).locator('#edit-title').fill('Typed');
    await form(page).getByText('Back to the files’ titles').click();
    await expect(form(page).getByText('Back to the files’ titles')).toHaveCount(0);
    await expect(form(page).locator('#edit-title')).toHaveValue('Typed');
  });

  test('looking, busy, nothing found, other words', async ({ page }) => {
    const sent = await open(page, [{ why: 'busy', error: 'MusicBrainz is busy' }, { editions: [] }, 'found']);
    await expect(box(page)).toContainText('MusicBrainz is busy');
    await page.mouse.move(0, 0);
    await expect(page).toHaveScreenshot('titles-busy.png');
    await box(page).getByText('Try again').click();
    await expect(box(page).getByRole('heading')).toHaveText('Nothing found');
    await expect(box(page).getByLabel('Title')).toHaveValue('Paper Lanterns');
    await expect(page).toHaveScreenshot('titles-nothing.png');
    await box(page).getByLabel('Title').fill('Lanterns');
    await box(page).getByLabel('Title').press('Enter');
    await expect(box(page).locator('.titles-edition')).toHaveCount(3);
    expect(sent[2].title).toBe('Lanterns');
    await box(page).getByText('Search other words').click();
    await expect(box(page).getByLabel('Title')).toHaveValue('Lanterns');
    await box(page).getByRole('button', { name: 'Back' }).click();
    await expect(box(page).locator('.titles-edition')).toHaveCount(3);
  });

  test('a search that takes its time can be closed', async ({ page }) => {
    await open(page, ['never']);
    await expect(box(page)).toContainText('Looking online');
    await box(page).getByRole('button', { name: 'Close' }).click();
    await expect(box(page)).toBeHidden();
    await expect(form(page)).toBeVisible();
  });
});

test.describe('Edit album: its details corrected, the files left alone', () => {
  test('an iPhone does not enlarge the page at a tap in a field; elsewhere nothing changes', async ({ page }) => {
    await openAlbum(page);
    const largest = () => page.evaluate(() => /maximum-scale=1(,|$)/.test(document.querySelector('meta[name="viewport"]').content));
    expect(await largest()).toBe(false);  // in other browsers it would take two fingers away too
    await page.addInitScript(() => Object.defineProperty(navigator, 'standalone', { get: () => false }));  // only there it is known
    await page.reload();
    await expect(page.locator('#detail-body h3').first()).toBeVisible();
    expect(await largest()).toBe(true);
  });

  const form = page => page.locator('#details-modal');
  const editButton = page => page.locator('#detail-body button', { hasText: /^\s*Edit\s*$/ });
  const field = (page, name) => form(page).locator(`.edit-field[data-field="${name}"]`);

  async function open(page, id = 1) {
    await mockApi(page, { live: true });
    await page.goto(`/#album/${id}`);
    await page.waitForLoadState('networkidle');
    await editButton(page).click();
    await expect(form(page)).toHaveClass(/active/);
  }

  test('corrected, shown on the page and the wall, undone field by field', async ({ page }) => {
    await open(page);
    await expect(form(page).locator('#edit-title')).toHaveValue('Paper Lanterns');
    await expect(form(page).locator('.edit-undo:visible')).toHaveCount(0);
    await form(page).locator('#edit-title').fill('Paper Lanterns, Remastered');
    await expect(field(page, 'title').locator('.edit-undo')).toBeVisible();
    await field(page, 'genre').getByText('MusicBrainz').click();
    await expect(form(page).locator('#edit-genre')).toHaveValue('Ambient, Downtempo, Chamber pop');
    await expect(form(page).locator('#edit-genre')).toBeFocused();
    await form(page).locator('#edit-body').evaluate(el => { el.scrollTop = 0; });
    await page.evaluate(() => document.activeElement.blur());
    await page.mouse.move(0, 0);
    await expect(page).toHaveScreenshot('edit-album.png');
    await form(page).locator('#edit-artist').fill('Quiet Harbour Trio');
    await form(page).locator('#edit-artist').press('Enter');  // saves, like the button
    await expect(form(page)).toBeHidden();
    await expect(page.locator('#detail-body h3').first()).toHaveText('Paper Lanterns, Remastered');
    await expect(page.locator('#detail-body')).toContainText('Quiet Harbour Trio');
    await expect(page.locator('#np-title')).toBeVisible();
    expect(await page.evaluate(() => albums.find(a => a.id === 1).title)).toBe('Paper Lanterns, Remastered');

    await editButton(page).click();
    await expect(form(page).locator('.edit-undo:visible')).toHaveCount(3);
    await field(page, 'title').locator('.edit-undo').click();
    await expect(form(page).locator('#edit-title')).toHaveValue('Paper Lanterns');
    await form(page).locator('#edit-save').click();
    await expect(page.locator('#detail-body h3').first()).toHaveText('Paper Lanterns');
    await expect(page.locator('#detail-body')).toContainText('Quiet Harbour Trio');  // only the title was undone
  });

  test('a refused value is told in the form, and nothing typed is lost', async ({ page }) => {
    await open(page);
    await form(page).locator('#edit-title').fill('Kept');
    await form(page).locator('#edit-year').fill('19');
    await form(page).locator('#edit-save').click();
    await expect(form(page).locator('#edit-error')).toHaveText('the year must have four digits');
    await expect(form(page).locator('#edit-title')).toHaveValue('Kept');
    await form(page).locator('#edit-year').fill('');
    await form(page).locator('#edit-save').click();
    await expect(form(page)).toBeHidden();
    await expect(page.locator('#detail-body h3').first()).toHaveText('Kept');
  });

  test('another spelling of an artist of the library is offered', async ({ page }) => {
    await open(page, 2);
    await form(page).locator('#edit-artist').fill('quiet harbour');
    await field(page, 'artist').getByText('The Quiet Harbour').click();
    await expect(form(page).locator('#edit-artist')).toHaveValue('The Quiet Harbour');
    await expect(form(page).locator('#edit-twin')).toBeHidden();
  });

  test('the name of another album: told, and the two can be grouped', async ({ page }) => {
    await open(page, 2);
    await form(page).locator('#edit-title').fill('Slow weather');
    await form(page).locator('#edit-artist').fill('The Quiet Harbour');
    await expect(form(page).locator('#edit-twin')).toContainText('They stay two albums.');
    await form(page).locator('#edit-twin').getByText('Group them').click();
    await expect(page.locator('#set-modal')).toHaveClass(/active/);
    await expect(page.locator('#set-modal .set-disc')).toHaveCount(2);
  });

  test('text is text, never markup', async ({ page }) => {
    await open(page);
    const bad = '"><img src=x onerror="window.hacked=1"><b>\'x';
    await form(page).locator('#edit-title').fill(bad);
    await form(page).locator('#edit-artist').fill(bad);
    await form(page).locator('#edit-genre').fill(bad);
    await form(page).locator('#edit-save').click();
    await expect(page.locator('#detail-body h3').first()).toHaveText(bad);
    await editButton(page).click();
    await expect(form(page).locator('#edit-title')).toHaveValue(bad);
    await page.evaluate(() => { AppModal.hide('details-modal'); location.hash = '#library'; });
    await expect(page.locator('#library-grid')).toContainText(bad);
    expect(await page.evaluate(() => window.hacked)).toBeUndefined();
  });

  test('a picture of one\'s own: sent as it is, the form kept open behind the picker', async ({ page }) => {
    await open(page);
    await form(page).locator('#edit-title').fill('Typed before');
    await form(page).locator('#edit-cover-change').click();
    await expect(page.locator('#cover-modal')).toHaveClass(/active/);
    const file = { name: 'cover.png', mimeType: 'image/png', buffer: Buffer.from('89504e470d0a1a0a', 'hex') };
    await page.locator('#cover-file').setInputFiles({ ...file, name: 'cover.gif', mimeType: 'image/gif' });
    await expect(page.locator('#toast-container')).toContainText('Use a JPEG, PNG or WebP picture');
    const [sent] = await Promise.all([page.waitForRequest('**/cover/upload'), page.locator('#cover-file').setInputFiles(file)]);
    expect(sent.headers()['content-type']).toBe('image/png');
    await expect(page.locator('#cover-modal')).toBeHidden();
    await expect(form(page).locator('#edit-cover img')).toHaveAttribute('src', /fake000000000011/);
    await expect(form(page).locator('#edit-title')).toHaveValue('Typed before');
  });

  test('the form with the largest text, in each theme', async ({ page }) => {
    await page.addInitScript(() => localStorage.setItem('wax-design-text-size', 'larger'));
    await open(page);
    await form(page).locator('#edit-title').fill('Paper Lanterns, Remastered');
    await page.evaluate(() => document.activeElement.blur());
    for (const theme of ['blue-glow', 'silver-hifi', 'pixel']) {  // the two widest fonts too
      await page.evaluate(id => WaxDesign.apply(id), theme);
      await page.waitForLoadState('networkidle');
      const fits = await form(page).locator('.app-modal-content').evaluate(el => [...el.querySelectorAll('*')].every(x => x.getBoundingClientRect().right <= el.getBoundingClientRect().right + 1));
      expect(fits).toBe(true);
      await expect(page).toHaveScreenshot(`edit-album-${theme}-larger.png`);
    }
  });
});

test.describe('new versions (updates.js)', () => {
  const NOW = FAKE.NOW;
  const NEWER = { latest: '1.3.0', newer: true, published: NOW - 86400, url: 'https://github.com/eboudrant/wax-player/releases/tag/v1.3.0' };
  const SELF = { self_update: true, image: '1.2.0', base: 1, base_name: 'base-2026.1', base_latest: true, image_built: NOW - 60 * 86400, previous: '1.2.2', can_go_back: true, can_update: true };
  // Now and then a fresh Chrome sets "What's new" one pixel wider, and what follows moves by that pixel (125 and 188 pixels seen)
  const WHATS_NEW = { maxDiffPixels: 250 };
  const bare = page => page.addStyleTag({ content: '#now-playing, #bottom-nav, #toast-container, #top-nav, header { display: none !important; }' });  // fixed bars over the page

  test('the card: once a day, closed for this version only', async ({ page }) => {
    await mockApi(page, { update: { ...NEWER, ...SELF } });
    await page.goto('/#library');
    const card = page.locator('#toast-container .action-toast');
    await expect(card).toContainText('Wax Player 1.3.0 is available');
    await expect(card).toContainText('You have 1.2.3');
    await expect(card.locator('.toast-do')).toHaveText('Update');
    await expect(page.locator('[data-settings-badge="updates"]')).toHaveText('1.3.0');
    await page.waitForLoadState('networkidle');
    await expect(card).toHaveScreenshot('update-card.png', WHATS_NEW);
    await page.reload();
    await expect(page.locator('[data-settings-sum="updates"]')).toHaveText('1.2.3 · 1.3.0 available');  // Updates.init has run
    await expect(card).toHaveCount(0);  // shown today already
    await page.evaluate(() => localStorage.removeItem('wp.updateShown'));
    await page.reload();
    await card.locator('.toast-do').press('Escape');
    expect(await page.evaluate(() => localStorage.getItem('wp.updateDismissed'))).toBe('1.3.0');
  });

  test('the card of a server that cannot update itself says how to', async ({ page }) => {
    await mockApi(page, { update: NEWER });
    await page.goto('/#library');
    const card = page.locator('#toast-container .action-toast');
    await expect(card.locator('.toast-do')).toHaveText('How to update');
    await card.locator('.toast-do', { hasText: 'How to update' }).click();
    await expect(page).toHaveURL(/#settings\/updates$/);
    await expect(page.locator('#updates-update')).toContainText('YAML Configurations');
    await expect(page.locator('#updates-update')).toContainText('after wax-player: write 1.3.0');
    await page.addStyleTag({ content: '#now-playing, #bottom-nav, #toast-container { display: none !important; }' });
    await page.waitForLoadState('networkidle');
    await expect(page.locator('#updates-settings')).toHaveScreenshot('settings-updates-by-hand.png', WHATS_NEW);
  });

  test('Settings > Updates: the end of the server log, and all of it as a file', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#settings/updates');
    const box = page.locator('#updates-log');
    await expect(box.locator('pre')).toContainText('2026-12-04 22:15:08  Wax Player 1.2.3 is running');  // of another day
    await expect(box.locator('pre')).toContainText('\n09:41:17  an episode gets no waveform or meters: the disk is too full');
    await expect(box.getByRole('link', { name: 'Save the log' })).toHaveAttribute('href', /^\/api\/log\/file\?profile=/);
    await bare(page);
    await page.waitForLoadState('networkidle');
    await expect(box).toHaveScreenshot('settings-updates-log.png');
    await expect(page.locator('#debug-is-on')).toHaveCount(0);  // no word of it while it is off
    await page.route('**/api/log', async r => r.fulfill({ json: { days: 7, today: '2026-12-05', lines: [], debug: 'debug-mcp.key' } }));
    await page.reload();
    await expect(page.locator('#debug-is-on')).toContainText('the key in debug-mcp.key');
    await expect(page.locator('#debug-is-on')).toContainText('It can change nothing.');
    await page.route('**/api/log', r => r.fulfill({ status: 403, json: { error: 'only an admin', admin: true } }));
    await page.reload();
    await expect(page.locator('#updates-version')).toBeVisible();
    await expect(box).toBeEmpty();  // nothing for who may not read it
  });

  /** As server-kotlin/shared/memory.md: a calm night's number that rises for a day after a start, and more by day. */
  const memoryOf = range => {
    const [whole, every] = { day: [86400, 300], week: [604800, 3600], month: [2592000, 10800], quarter: [7948800, 28800] }[range];
    const now = 1796464800, from = now - whole, MB = 1048576, points = [];
    const starts = [{ at: now - Math.floor(whole * 0.7), clean: false, updated: null }, { at: now - Math.floor(whole * 0.4), clean: true, updated: 'app-2027.9' }];
    for (let t = from; t <= now; t += every) {
      const start = starts.filter(s => s.at <= t).pop()?.at ?? from - whole * 0.3;
      if (t > starts[0].at - 5 * every && t < starts[0].at) continue;  // it was off: a hole
      const calm = 42 + 16 * (1 - Math.exp(-(t - start) / 86400)) + ((t - start) / 2592000) * 12;
      const busy = 7 * Math.abs(Math.sin(t / 9000)) + 4 * Math.abs(Math.sin(t / 2100));
      const mean = Math.round((calm + busy) * MB);
      points.push(range === 'day' ? [t, mean, mean, mean] : [t, Math.round(calm * MB), mean, Math.round((calm + busy * 2.2) * MB)]);
    }
    const of = (n, how) => points.reduce((a, p) => how(a, p[n]), points[0][n]);
    return { range, now, from, every, bytes: 61 * MB, high: 200 * MB, since: from, points, starts, lowest: of(1, Math.min), highest: of(3, Math.max),
      mean: points.reduce((a, p) => a + p[2], 0) / points.length };
  };

  const chartTap = (box, pointerType) => box.locator('#memory-chart').evaluate((el, kind) => {
    const r = el.getBoundingClientRect(), at = { clientX: r.left + r.width * 0.8, clientY: r.top + 40, pointerType: kind, bubbles: true };
    for (const what of ['pointerdown', 'pointerup', 'pointerleave']) el.dispatchEvent(new PointerEvent(what, at));
  }, pointerType);

  test('Settings > Updates: how much memory the server uses, closed at first, asked for only when it is opened', async ({ page }) => {
    await mockApi(page);
    const asked = [];
    await page.route('**/api/log', r => r.fulfill({ json: { days: 7, today: '2026-12-05', lines: [], memory: 61.4 * 1048576 } }));
    await page.route('**/api/log/memory?*', r => {
      const range = new URL(r.request().url()).searchParams.get('range');
      asked.push(range);
      return r.fulfill({ json: memoryOf(range) });
    });
    await page.goto('/#settings/updates');
    const box = page.locator('#updates-memory');
    await expect(box.locator('#memory-now')).toHaveText('61 MB');
    await expect(box.locator('#memory-chart')).toHaveCount(0);
    await page.goto('/#settings');
    await page.locator('#settings-find').fill('ram');
    await page.locator('#settings-results').getByRole('option', { name: 'Server memory' }).click();
    await expect(box.locator('#memory-now')).toBeVisible();
    await page.waitForLoadState('networkidle');
    expect(asked).toEqual([]);
    await bare(page);
    await expect(box).toHaveScreenshot('settings-memory-closed.png');
    await box.locator('summary').click();
    await expect(box.locator('#memory-says')).toHaveText(/^Highest \d+ MB, average \d+ MB, lowest \d+ MB$/);
    await expect(box.locator('.mem-start')).toHaveCount(2);
    await expect(box.locator('.mem-high')).toHaveCount(0);  // far from it
    await expect(box.locator('polyline')).toHaveCount(2);  // nothing is drawn where nothing was noted
    await expect(box).toHaveScreenshot('settings-memory-day.png');
    await box.getByRole('button', { name: '3 months' }).click();
    await expect(box.getByRole('button', { name: '3 months' })).toHaveAttribute('aria-pressed', 'true');
    await expect(box.locator('.mem-band')).toHaveCount(2);
    await expect(box).toContainText('after it had ended unexpectedly');
    await expect(box).toHaveScreenshot('settings-memory-quarter.png');
    const chart = await box.locator('#memory-chart').boundingBox();
    await page.mouse.move(chart.x + chart.width * 0.8, chart.y + 50);
    await expect(box.locator('#memory-says')).toHaveText(/ at .*: \d+ MB \(\d+ MB to \d+ MB\)$/);
    const told = box.getByRole('status');
    await expect(told).toHaveText(/^Highest .*\. 2 starts, the last: Updated to app-2027\.9$/);  // as the range was loaded, and nothing since
    await page.mouse.move(0, 0);
    await expect(box.locator('#memory-says')).toHaveText(/^Highest/);
    const slider = box.getByRole('slider', { name: 'Server memory' });
    await slider.focus();
    await page.keyboard.press('ArrowLeft');  // the newest step first, then earlier ones
    await expect(slider).toHaveAttribute('aria-valuetext', /^Week of .*, highest \d+ MB$/);
    await page.keyboard.press('Home');
    await expect(slider).toHaveAttribute('aria-valuenow', '1');
    await expect(told).toHaveText(/^Highest/);
    await page.keyboard.press('Escape');
    await expect(box.locator('#memory-says')).toHaveText(/^Highest/);
    await expect(slider).toHaveAttribute('aria-valuetext', /^Highest/);
    await expect(slider).toHaveAttribute('aria-valuenow', await slider.getAttribute('aria-valuemax'));
    await chartTap(box, 'touch');
    await expect(box.locator('#memory-says')).toHaveText(/ MB to /);  // the finger is gone, and it stays
    await box.locator('#memory-body p').last().dispatchEvent('pointerdown', { bubbles: true });
    await expect(box.locator('#memory-says')).toHaveText(/^Highest/);
    expect(asked).toEqual(['day', 'quarter']);
    const much = memoryOf('week');
    await page.route('**/api/log/memory?*', r => r.fulfill({ json: { ...much, points: much.points.map(p => [p[0], ...p.slice(1).map(n => n * 2)]) } }));
    await box.getByRole('button', { name: 'Week' }).click();
    await expect(box.locator('.mem-high')).toHaveCount(1);
    await expect(box).toContainText('Over 200 MB for long is worth a look.');
    await page.route('**/api/log/memory?*', r => r.fulfill({ json: { ...memoryOf('week'), points: [], starts: [] } }));
    await box.getByRole('button', { name: 'Week' }).click();
    await expect(box).toContainText('No data yet');
    await page.route('**/api/log/memory?*', r => r.fulfill({ status: 500, json: { error: 'no' } }));
    await box.getByRole('button', { name: 'Month', exact: true }).click();
    await expect(box).toContainText('Could not be loaded');
    await expect(told).toHaveText('Could not be loaded');
    await page.route('**/api/log/memory?*', r => r.fulfill({ json: memoryOf('month') }));
    await box.getByRole('button', { name: 'Try again' }).press('Enter');
    await expect(slider).toBeFocused();
    await page.route('**/api/log', r => r.fulfill({ json: { days: 7, today: '2026-12-05', lines: [] } }));
    await page.reload();
    await expect(page.locator('#updates-log a')).toBeVisible();
    await expect(box).toBeEmpty();  // a server that does not count it
    await page.goto('/#settings');
    await page.locator('#settings-find').fill('server memory');
    await expect(page.locator('#settings-results')).not.toContainText('Server memory');
  });

  test('Settings > Updates: update from the page, confirmed, followed, then the new version', async ({ page }) => {
    await page.addInitScript(() => localStorage.setItem('wp.updateDismissed', '1.3.0'));
    await mockApi(page, { update: { ...NEWER, ...SELF } });
    await page.goto('/#settings/updates');
    await expect(page.locator('[data-settings-sum="updates"]')).toHaveText('1.2.3 · 1.3.0 available');
    await expect(page.locator('#updates-update')).toContainText('Update to 1.3.0');
    await expect(page.locator('#updates-base')).toContainText('Python and ffmpeg');
    await expect(page.locator('#updates-base > span')).toHaveText('base-2026.1');
    await expect(page.locator('#updates-base')).not.toContainText('More than a year old');
    await expect(page.locator('#updates-back')).toContainText('Go back to 1.2.2');
    await page.addStyleTag({ content: '#now-playing, #bottom-nav { display: none !important; }' });
    await page.waitForLoadState('networkidle');
    await expect(page).toHaveScreenshot('settings-updates.png', WHATS_NEW);
    await page.locator('#updates-update button', { hasText: 'Update' }).click();
    await expect(page.locator('#update-modal')).toHaveClass(/active/);
    await expect(page.locator('#update-title')).toHaveText('Update to 1.3.0?');
    await expect(page.locator('#update-body')).toContainText('1.2.3 comes back by itself');
    await page.mouse.move(0, 0);  // no button under the pointer: no hover in the picture
    await page.evaluate(() => document.activeElement?.blur());
    await expect(page.locator('#update-modal .app-modal-content')).toHaveScreenshot('update-confirm.png', WHATS_NEW);
    let now = null;  // what the server says from the request on
    const under = state => ({ ...NEWER, ...SELF, can_update: false, can_go_back: false, step: { state, to: '1.3.0', at: NOW } });
    await page.route('**/api/update', r => {
      if (r.request().method() === 'POST') now = under('downloading');
      return now ? r.fulfill({ json: updateState(now) }) : r.fallback();
    });
    const [sent] = await Promise.all([page.waitForRequest(r => r.method() === 'POST' && new URL(r.url()).pathname === '/api/update'), page.locator('#update-go').click()]);
    expect(sent.postDataJSON()).toEqual({ version: '1.3.0', confirm: '1.3.0' });
    await expect(page.locator('#updates-update')).toContainText('Downloading 1.3.0');
    await expect(page.locator('#updates-update')).toContainText('The music keeps playing');
    await expect(page.locator('#updates-back')).toHaveCount(0);
    now = under('starting');
    await expect(page.locator('#updates-update')).toContainText('Starting 1.3.0');
    now = { ...NEWER, ...SELF, current: '1.3.0', newer: false, can_update: false, can_go_back: false, trial: true, previous: '1.2.3',
      result: { from: '1.2.3', to: '1.3.0', outcome: 'updated', message: 'Updated from 1.2.3 to 1.3.0.', at: NOW, log: [] } };
    await expect(page.locator('#toast-container .action-toast')).toContainText('Wax Player 1.3.0 is running', { timeout: 15000 });  // the page came back by itself: up to 2 s, then a reload
    await expect(page.locator('#updates-version')).toContainText('1.3.0');
    await expect(page.locator('.update-result')).toHaveCount(0);  // it worked: nothing more to say
  });

  test('go back to the version before', async ({ page }) => {
    await mockApi(page, { update: { ...SELF, can_update: false } });
    await page.goto('/#settings/updates');
    await page.locator('#updates-back button').click();
    await expect(page.locator('#update-title')).toHaveText('Go back to 1.2.2?');
    await page.mouse.move(0, 0);
    await page.evaluate(() => document.activeElement?.blur());
    await page.waitForLoadState('networkidle');
    await expect(page.locator('#update-modal .app-modal-content')).toHaveScreenshot('update-back.png', WHATS_NEW);
    const [sent] = await Promise.all([page.waitForRequest(r => r.method() === 'POST' && new URL(r.url()).pathname === '/api/update/back'), page.locator('#update-go').click()]);
    expect(sent.postDataJSON()).toEqual({ version: '1.2.2', confirm: '1.2.2' });
  });

  test('a version that did not start: what happened, no card for it, Try again', async ({ page }) => {
    const log = ['wax-player 1.3.0', 'sqlite3.OperationalError: no such column: albums.mood'];
    await mockApi(page, { update: { ...NEWER, ...SELF, skipped: 'failed', result: { from: '1.2.3', to: '1.3.0', outcome: 'rolled_back', at: NOW - 600, log,
      message: '1.3.0 did not start: it ended by itself. Back on 1.2.3, nothing was lost.' } } });
    await page.goto('/#settings/updates');
    const card = page.locator('#toast-container .action-toast');
    await expect(card).toContainText('1.3.0 did not start');  // once, instead of the new version's card
    await expect(card).toHaveCount(1);
    await expect(page.locator('#updates-update button')).toHaveText(/Try again/);
    await bare(page);
    await page.locator('.update-result summary').click();
    await expect(page.locator('.update-log')).toContainText('no such column');
    await page.waitForLoadState('networkidle');
    await expect(page.locator('#updates-settings')).toHaveScreenshot('settings-updates-failed.png', WHATS_NEW);
    await page.reload();
    await expect(page.locator('#updates-update button')).toHaveText(/Try again/);
    await expect(card).toHaveCount(0);  // told once, and the version that failed is not offered again by itself
  });

  const upToDate = page => page.locator('#updates-base .bi-check2');

  test('Base has the same mark as App when it is the latest one, whatever version its image was made with', async ({ page }) => {
    const names = { '26.4.0': 'app-2026.4', '26.3.0': 'app-2026.3' };
    await mockApi(page, { update: { ...SELF, names, current: '26.4.0', latest: '26.4.0', previous: '26.3.0', image: '26.1.0', can_update: false } });
    await page.goto('/#settings/updates');
    await expect(page.locator('#updates-version .bi-check2')).toBeVisible();
    await expect(upToDate(page)).toBeVisible();
    await expect(upToDate(page)).toHaveAttribute('title', 'The latest Base');
    await bare(page);
    await page.waitForLoadState('networkidle');
    await expect(page.locator('#updates-settings')).toHaveScreenshot('settings-updates-latest.png', WHATS_NEW);
  });

  test('a release that needs a new Base: no mark, where to look, the old task', async ({ page }) => {
    await mockApi(page, { update: { ...NEWER, ...SELF, can_update: false, base_latest: false, needs_image: true, needs_base: 2, needs_base_name: 'base-2027.1', image_built: NOW - 400 * 86400, old_task: true, data_from: '1.2.9' } });
    await page.goto('/#settings/updates');
    await expect(page.locator('#updates-update')).toContainText('1.3.0 needs base-2027.1');
    await expect(page.locator('#updates-update')).toContainText('after wax-player: write base-2027.1');
    await expect(page.locator('#updates-base')).toContainText('base-2027.1 is out: see Update below.');
    await expect(page.locator('#updates-base')).not.toContainText('More than a year old');  // one thing to do, said once
    await expect(upToDate(page)).toHaveCount(0);
    await expect(page.locator('.update-note')).toHaveText([/last used with 1.2.9/, /no longer needed/]);
    await bare(page);
    await page.waitForLoadState('networkidle');
    await expect(page.locator('#updates-settings')).toHaveScreenshot('settings-updates-base.png', WHATS_NEW);
    const docker = page.locator('#updates-update .update-docker');  // another machine than a Synology: Docker's commands, on a tap
    await expect(docker.locator('pre').first()).toBeHidden();
    await docker.locator('summary').click();
    await expect(docker.locator('pre').first()).toHaveText(/docker compose pull\s+docker compose up -d/);
    await expect(docker.locator('pre').last()).toContainText('docker pull eboudrant/wax-player:base-2027.1');
    await expect(docker).toHaveScreenshot('settings-updates-docker.png');
  });

  const FIX = { ...SELF, base_latest: false, base_fix: 'base-2026.1.1' };

  test('a fix of Base: no mark, the steps, and the app still updates', async ({ page }) => {
    await mockApi(page, { update: { ...FIX, can_update: false } });
    await page.goto('/#settings/updates');
    await expect(page.locator('[data-settings-sum="updates"]')).toHaveText('1.2.3 · base-2026.1.1 is out');
    await expect(page.locator('#updates-base')).toContainText('base-2026.1.1 is out: see Update below.');
    await expect(upToDate(page)).toHaveCount(0);
    const steps = page.locator('#updates-base-fix');
    await expect(steps).toContainText('Fixes only: Wax Player updates without it too.');
    await expect(steps).toContainText('after wax-player: write base-2026.1.1');
    await bare(page);
    await page.waitForLoadState('networkidle');
    await expect(page.locator('#updates-settings')).toHaveScreenshot('settings-updates-fix.png', WHATS_NEW);
    await page.route('**/api/update', r => r.fulfill({ json: updateState({ ...NEWER, ...FIX }) }));
    await page.reload();
    await expect(page.locator('#updates-update button', { hasText: 'Update' })).toBeVisible();
    await expect(steps).toBeVisible();
  });

  test('the notice of a fix of Base: once for each fix, after the one of a new version', async ({ page }) => {
    await mockApi(page, { update: { ...NEWER, ...FIX } });
    await page.goto('/#library');
    const card = page.locator('#toast-container .action-toast');
    await expect(card).toHaveCount(1);
    await expect(card).toContainText('1.3.0 is available');
    await page.route('**/api/update', r => r.fulfill({ json: updateState({ ...FIX, can_update: false }) }));
    await page.reload();
    await expect(card).toContainText('base-2026.1.1 is out');
    await page.waitForLoadState('networkidle');
    await expect(card).toHaveScreenshot('update-base-fix-card.png');
    await card.locator('.toast-do', { hasText: 'How to update' }).click();
    await expect(page).toHaveURL(/#settings\/updates$/);
    await expect(page.locator('#updates-base-fix')).toBeVisible();
    await page.reload();
    await expect(page.locator('#updates-base-fix')).toBeVisible();
    await expect(card).toHaveCount(0);
    await page.route('**/api/update', r => r.fulfill({ json: updateState({ ...FIX, can_update: false, base_fix: 'base-2026.1.2' }) }));
    await page.reload();
    await expect(card).toContainText('base-2026.1.2 is out');
    await card.locator('.toast-do').press('Escape');
    await page.reload();
    await expect(page.locator('#updates-base-fix')).toContainText('base-2026.1.2');
    await expect(card).toHaveCount(0);
  });

  test('nothing known of Base: no mark, nothing to do; more than a year old: said', async ({ page }) => {
    await mockApi(page, { update: { ...SELF, base_latest: false, can_update: false, latest: '', published: 0, check: { on: false, locked: false, offline: false, checked: 0, error: '' } } });
    await page.goto('/#settings/updates');
    await expect(page.locator('#updates-base > span')).toHaveText('base-2026.1');
    await expect(upToDate(page)).toHaveCount(0);
    await expect(page.locator('#updates-base')).not.toContainText('is out');
    await page.route('**/api/update', r => r.fulfill({ json: updateState({ ...SELF, can_update: false, image_built: NOW - 400 * 86400 }) }));
    await page.reload();
    await expect(page.locator('#updates-base')).toContainText('More than a year old');
    await expect(upToDate(page)).toBeVisible();
  });

  test('the names: app- and base-, the number itself in small print', async ({ page }) => {
    const names = { '26.3.0': 'app-2026.3', '26.2.0': 'app-2026.2' };
    await mockApi(page, { update: { ...NEWER, ...SELF, names, current: '26.2.0', latest: '26.3.0', image: '0.10.0', previous: '0.11.0' } });
    await page.goto('/#library');
    const card = page.locator('#toast-container .action-toast');
    await expect(card.locator('.toast-text')).toHaveText('app-2026.3 is available');  // and "Wax Player 0.11.0" for an older number
    await expect(card).toContainText('You have app-2026.2');
    await page.goto('/#settings/updates');
    await expect(page.locator('[data-settings-sum="updates"]')).toHaveText('app-2026.2 · app-2026.3 available');
    await expect(page.locator('#updates-version')).toContainText('build 26.2.0');
    await expect(page.locator('#updates-back')).toContainText('Go back to 0.11.0');
    await bare(page);
    await page.waitForLoadState('networkidle');
    await expect(page.locator('#updates-settings')).toHaveScreenshot('settings-updates-names.png', WHATS_NEW);
  });

  test('a large change: said in the card, in Settings and before the update, also by a later release', async ({ page }) => {
    const large = { ...NEWER, ...SELF, large_change: '1.3.0' };
    await mockApi(page, { update: large });
    await page.goto('/#settings/updates');
    await expect(page.locator('#toast-container .action-toast')).toContainText('A large change. You have 1.2.3');
    await expect(page.locator('#updates-update')).toContainText('A large change. Read what is new first.');
    await bare(page);
    await page.waitForLoadState('networkidle');
    await expect(page.locator('#updates-settings')).toHaveScreenshot('settings-updates-large.png', WHATS_NEW);
    await page.locator('#updates-update button', { hasText: 'Update' }).click();
    await expect(page.locator('#update-body li').first()).toHaveText('A large change. Read what is new first.');
    await page.route('**/api/update', r => r.fulfill({ json: updateState({ ...large, latest: '1.3.1' }) }));
    await page.reload();
    await expect(page.locator('#updates-update')).toContainText('It brings a large change, made in 1.3.0.');
  });

  const AUTO = { available: true, on: true, time: '04:00', why: '', next: 0, urgent: false, last: false };

  test('automatic updates: the switch and its hour, the night a version is planned for, not this one', async ({ page }) => {
    const said = { ...NEWER, ...SELF };
    let auto = { ...AUTO, on: false };
    const sent = [];
    await mockApi(page);
    await page.route('**/api/update*/**', r => {
      if (r.request().method() !== 'POST') return r.fallback();  // the release notes
      const path = new URL(r.request().url()).pathname, body = r.request().postDataJSON();
      if (path !== '/api/update/check') sent.push([path, body]);  // asked by opening Settings
      if (path === '/api/update/auto') auto = { ...auto, ...body, next: body.on ?? auto.on ? NOW + 10 * 3600 : 0 };
      if (path === '/api/update/auto/not') auto = { ...auto, next: 0, why: 'not' };
      return r.fulfill({ json: updateState({ ...said, auto }) });
    });
    await page.route('**/api/update', r => r.fulfill({ json: updateState({ ...said, auto }) }));
    await page.goto('/#settings/updates');
    const row = page.locator('#updates-auto'), now = page.locator('#updates-update');
    await expect(row.locator('input[type=checkbox]')).not.toBeChecked();
    await expect(page.locator('#updates-auto-time')).toHaveCount(0);
    await expect(now).toContainText('Update to 1.3.0');
    await row.locator('input[type=checkbox]').check();
    await expect(now).toContainText(/1.3.0 installs by itself\s+(Today|Tomorrow) after 04:00, when nothing plays/);
    await expect(page.locator('[data-settings-sum="updates"]')).toHaveText('1.2.3 · 1.3.0 installs by itself');
    await expect(page.locator('[data-settings-badge="updates"]')).toBeEmpty();  // nothing to press
    await bare(page);
    await page.evaluate(() => document.activeElement?.blur());
    await page.mouse.move(0, 0);
    await page.waitForLoadState('networkidle');
    await expect(page.locator('#updates-settings')).toHaveScreenshot('settings-updates-auto.png', WHATS_NEW);
    await page.locator('#updates-auto-time').fill('02:30');
    await page.locator('#updates-auto-time').blur();
    await expect(now).toContainText('after 02:30');
    await now.locator('button', { hasText: 'Not this one' }).click();
    await expect(now).toContainText('You left it out: it waits for your click.');
    await expect(now.locator('button')).toHaveText(/Update/);
    expect(sent).toEqual([['/api/update/auto', { on: true }], ['/api/update/auto', { time: '02:30' }], ['/api/update/auto/not', { version: '1.3.0' }]]);
  });

  test('automatic updates: no card for a planned version, one for a large change and one the morning after; off without the check', async ({ page }) => {
    await mockApi(page, { update: { ...NEWER, ...SELF, auto: { ...AUTO, next: NOW + 10 * 3600 } } });
    await page.goto('/#library');
    const card = page.locator('#toast-container .action-toast');
    await expect(page.locator('[data-settings-sum="updates"]')).toHaveText(/installs by itself/);  // Updates.init has run
    await expect(card).toHaveCount(0);
    const say = async over => {
      await page.unroute('**/api/update');
      await page.route('**/api/update', r => r.fulfill({ json: updateState(over) }));
      await page.reload();
    };
    await say({ ...NEWER, ...SELF, large_change: '1.3.0', auto: { ...AUTO, why: 'large' } });
    await expect(card).toContainText('A large change.');
    const result = { from: '1.2.2', to: '1.2.3', outcome: 'updated', message: '', at: NOW - 3600, log: [] };
    await say({ ...SELF, can_update: false, result, auto: { ...AUTO, last: true } });
    await expect(card).toContainText('Wax Player 1.2.3 is running');
    await expect(card).toContainText('Installed by itself');
    await say({ ...SELF, can_update: false, auto: { ...AUTO, available: false } });
    await page.goto('/#settings/updates');
    await expect(page.locator('#updates-auto input')).toBeDisabled();
    await expect(page.locator('#updates-auto')).toContainText('Turn on "Tell me about new versions" first.');
  });

  test('a page left open over an update takes the new files, not while somebody types', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#library');
    await expect(page.locator('[data-settings-sum="updates"]')).not.toBeEmpty();
    await page.evaluate(() => { window.before = true; Updates.seen('1.2.3'); });
    expect(await page.evaluate(() => window.before)).toBe(true);
    await page.locator('#filter-input').fill('paper');
    await page.clock.setFixedTime(new Date((NOW + 11 * 60) * 1000));  // nobody touched it for a while: only the cursor in the box holds it
    await page.evaluate(() => Updates.seen('1.3.0'));
    expect(await page.evaluate(() => window.before)).toBe(true);
    await page.locator('#filter-input').blur();
    await Promise.all([page.waitForEvent('load'), page.evaluate(() => { Updates.seen('1.3.0'); })]);
    expect(await page.evaluate(() => window.before)).toBeUndefined();
  });

  test('opening Settings asks for new versions: shown when there is one, nothing said otherwise', async ({ page }) => {
    const asked = [];
    let now = updateState({ check: { on: true, locked: false, offline: false, checked: NOW - 3 * 3600, error: '' } });
    await mockApi(page);
    await page.route('**/api/update', r => r.fulfill({ json: now }));
    await page.route('**/api/update/check', r => {
      asked.push(r.request().postDataJSON());
      now = { ...now, check: { ...now.check, checked: NOW }, ...(asked.length > 1 ? { latest: '1.3.0', newer: true } : {}) };
      return r.fulfill({ json: now });
    });
    await page.goto('/#library');
    await expect(page.locator('#library-grid > *').first()).toBeVisible();
    expect(asked, 'not before').toEqual([]);
    await page.goto('/#settings/updates');
    await expect(page.locator('#updates-checked')).toHaveText('Checked just now');
    expect(asked).toEqual([{ opened: true }]);
    await expect(page.locator('#updates-latest')).toContainText('1.2.3');
    await page.goto('/#library');
    await expect(page.locator('#library-grid')).toBeVisible();  // left for sure: two addresses at once are one change for the page
    await page.goto('/#settings/updates');  // another time: one is out
    await expect(page.locator('#updates-latest')).toContainText('1.3.0');
    await expect(page.locator('[data-settings-sum="updates"]')).toContainText('1.3.0 available');
    expect(asked.length).toBe(2);
    await expect(page.locator('#toast-container')).toBeEmpty();  // the page says it, no message pops up
  });

  test('opening Settings with the check off, or offline, asks nothing', async ({ page }) => {
    const asked = [];
    await mockApi(page);
    await page.route('**/api/update/check', r => { asked.push(1); return r.fulfill({ json: updateState() }); });
    for (const check of [{ on: false, locked: false, offline: false }, { on: true, locked: false, offline: true }]) {
      await page.route('**/api/update', r => r.fulfill({ json: updateState({ check: { checked: 0, error: '', ...check } }) }));
      await page.goto('about:blank');
      await page.goto('/#settings/updates');
      await expect(page.locator('#updates-check input')).not.toBeChecked();
      await page.waitForLoadState('networkidle');
    }
    expect(asked).toEqual([]);
  });

  test('offline: no check, the switch off', async ({ page }) => {
    await mockApi(page, { update: { latest: '', check: { on: true, locked: false, offline: true, checked: 0, error: '' } } });
    await page.goto('/#settings/updates');
    await expect(page.locator('#updates-check input')).toBeDisabled();
    await expect(page.locator('#updates-check input')).not.toBeChecked();
    await expect(page.locator('#updates-check')).toContainText('This server is set to stay offline. To look for new versions, set METADATA_ONLINE=1 in its project file.');
    await expect(page.locator('[data-settings-sum="updates"]')).toHaveText('1.2.3 · not checked');
  });

  // release-notes.js: invented releases, the newest not installed yet unless a test says so
  const note = (version, name, installed, items, also = [], soon = '') => ({ version, name, date: '2026-11-20', installed, soon,
    items: items.map(([title, text, show = '']) => ({ title, text, show, for: '' })), also: also.map(text => ({ title: '', text, show: '', for: '' })) });
  const NOTES = [
    note('1.3.0', '1.3.0', false, [['Quieter needles', 'They rest when nothing plays. <b>Each device</b> has its own setting.', 'Meter sensitivity']], ['The clock is on time.'], 'A second clock.'),
    note('1.2.3', '1.2.3', true, [['Bigger covers', 'The wall shows them larger.', '#library'], ['A calmer needle', 'It swings around the middle.', 'Meter sensitivity']], ['Two small fixes.']),
    note('1.2.2', '1.2.2', true, [['Text size', 'Larger words, for this browser.', 'Text size']]),
  ];
  const win = page => page.locator('#notes-modal');

  test('the notes of a new version are read in the app, then its update', async ({ page }) => {
    await mockApi(page, { update: { ...NEWER, ...SELF }, notes: NOTES });
    await page.goto('/#library');
    const card = page.locator('#toast-container .action-toast');
    await expect(card).toContainText('Quieter needles, and 1 more. You have 1.2.3');
    await card.locator('.toast-do', { hasText: "What's new" }).click();
    await expect(win(page)).toHaveClass(/active/);
    await expect(page.locator('#notes-title')).toHaveText("What's new in 1.3.0");
    await expect(page.locator('#notes-body')).toContainText('<b>Each device</b>');  // plain text, whatever it holds
    await expect(page.locator('#notes-body')).toContainText('A second clock.');
    await expect(page.locator('.notes-show')).toHaveCount(0);  // not here yet
    await expect(page.locator('#notes-foot a')).toHaveAttribute('href', /releases\/tag\/v1\.3\.0$/);
    await bare(page);
    await page.waitForLoadState('networkidle');
    await expect(win(page).locator('.app-modal-content')).toHaveScreenshot('notes-new-version.png', WHATS_NEW);
    await page.locator('#notes-go').click();
    await expect(page.locator('#update-title')).toHaveText('Update to 1.3.0?');
    await page.locator('#update-body .update-link').click();  // and back to them from the question
    await expect(win(page)).toHaveClass(/active/);
    await page.locator('#notes-go').click();
    await expect(win(page)).not.toHaveClass(/active/);
    await expect(page.locator('#update-modal')).toHaveClass(/active/);
  });

  test('a server that was updated: the open page loads again when it is left or untouched, never under a finger', async ({ page }) => {
    let version = '1.2.3', loads = 0;
    await mockApi(page);
    await page.route('**/api/status', async r => r.fulfill({ json: { albums: 1, tracks: 1, music_dir: '/music', scan: {}, theme: 'black-hifi', version } }));
    page.on('load', () => { loads += 1; });
    const poll = () => page.evaluate(async () => { await pollStatus(); await new Promise(r => setTimeout(r, 300)); });
    const at = min => page.clock.setFixedTime(new Date((FAKE.NOW + min * 60) * 1000));
    await page.goto('/');
    await poll();
    version = '1.3.0';  // updated, by itself or from another page
    await page.evaluate(() => { window.same = true; });
    await page.locator('[data-view="settings"]:visible').first().click();
    await poll();
    expect(await page.evaluate(() => window.same)).toBe(true);
    await expect(page.locator('#view-settings')).toBeVisible();
    await at(9);
    await page.locator('#view-settings h2, #view-settings h1').first().click();
    await at(18);  // 9 minutes after the last touch
    await poll();
    expect([await page.evaluate(() => window.same), loads]).toEqual([true, 1]);
    // left: the new page is there when one comes back
    const again = page.waitForEvent('load');
    await page.evaluate(() => {
      Object.defineProperty(document, 'hidden', { configurable: true, get: () => true });
      document.dispatchEvent(new Event('visibilitychange'));
    });
    await again;
    await poll();
    expect(loads).toBe(2);  // once
    // untouched for ten minutes, a tablet on a wall
    version = '1.4.0';
    await poll();
    expect(loads).toBe(2);
    await at(40);
    const third = page.waitForEvent('load');
    await page.evaluate(() => { pollStatus(); });
    await third;
  });

  test('an update on its way: a line that fails for a moment loads nothing, the new version waits until the page is left', async ({ page }) => {
    let now = updateState({ step: { state: 'downloading', to: '1.3.0', at: NOW } }), up = true, loads = 0;
    const status = {};
    await mockApi(page, { status });
    await page.route('**/api/update', r => (up ? r.fulfill({ json: now }) : r.abort()));
    await page.route('**/api/status', r => (up ? r.fallback() : r.abort()));
    page.on('load', () => { loads += 1; });
    const leave = () => page.evaluate(() => {
      Object.defineProperty(document, 'hidden', { configurable: true, get: () => true });
      document.dispatchEvent(new Event('visibilitychange'));
    });
    let asks = 0;
    page.on('response', r => { asks += r.url().endsWith('/api/update'); });
    await page.goto('/#library');
    await expect.poll(() => asks, 'the page follows it').toBeGreaterThan(1);
    up = false;
    await expect(page.locator('.app-toast')).toContainText('restarting');
    up = true;
    await page.waitForResponse('**/api/update');
    await page.waitForResponse('**/api/update');
    expect(loads, 'the same version').toBe(1);
    status.version = '1.3.0';
    now = updateState({ current: '1.3.0' });
    await page.waitForResponse('**/api/update');
    await page.waitForTimeout(500);
    expect(loads, 'somebody uses it').toBe(1);
    up = false;  // out of the Wi-Fi
    await leave();
    await page.waitForTimeout(500);
    expect([loads, await page.evaluate(() => location.pathname)], 'no server to load it from').toEqual([1, '/']);
    up = true;
    const again = page.waitForEvent('load');
    await leave();
    await again;
  });

  test('after an update: what is new since the version this browser last used, told once; Show me', async ({ page }) => {
    await page.addInitScript(() => { if (!localStorage.getItem('wp.updateVersionSeen')) localStorage.setItem('wp.updateVersionSeen', '1.2.1'); });
    const result = { from: '1.2.2', to: '1.2.3', outcome: 'updated', message: '', at: NOW - 3600, log: [] };
    await mockApi(page, { update: { ...SELF, can_update: false, result, auto: { available: true, on: true, time: '04:00', why: '', next: 0, urgent: false, last: true } }, notes: NOTES.slice(1) });
    await page.goto('/#library');
    const card = page.locator('#toast-container .action-toast');
    await expect(card).toContainText('Wax Player 1.2.3 is running');
    await expect(card).toContainText(/Installed by itself .*Bigger covers, and 3 more/);
    await page.waitForLoadState('networkidle');
    await expect(card).toHaveScreenshot('notes-card.png', WHATS_NEW);
    await card.locator('.toast-do', { hasText: "What's new" }).click();
    await expect(page.locator('#notes-date')).toHaveText('and in the release before it');
    await expect(page.locator('.notes-version')).toHaveText([/^1\.2\.3/, /^1\.2\.2/]);  // not the one it had
    await bare(page);
    await expect(win(page).locator('.app-modal-content')).toHaveScreenshot('notes-several.png', WHATS_NEW);
    await page.locator('.notes-item', { hasText: 'A calmer needle' }).locator('.notes-show').click();
    await expect(page).toHaveURL(/#settings\/devices$/);
    const meters = page.locator('#settings-devices [data-part="meters"]').first();
    await expect(meters).toBeInViewport();
    await expect(meters).toHaveClass(/settings-glow/);
    await page.goto('/#library');
    await page.reload();
    await expect(page.locator('[data-settings-sum="updates"]')).not.toBeEmpty();
    await page.waitForLoadState('networkidle');
    await expect(card).toHaveCount(0);
  });

  test('the notes of a new version lead to how it is done where this server cannot do it itself', async ({ page }) => {
    await mockApi(page, { update: NEWER, notes: NOTES });
    await page.goto('/#library');
    await page.locator('#toast-container .toast-do', { hasText: "What's new" }).click();
    await win(page).getByRole('button', { name: 'How to update' }).click();
    await expect(win(page)).not.toHaveClass(/active/);
    await expect(page).toHaveURL(/#settings\/updates$/);
    await page.locator('#updates-settings').getByText("What's new").first().click();
    await expect(win(page)).toHaveClass(/active/);
    await expect(win(page).getByRole('button', { name: 'How to update' })).toHaveCount(0);  // it is on this page already
  });

  test('a new version that came another way is told too; a first visit is told nothing', async ({ page }) => {
    await mockApi(page, { update: { ...SELF, can_update: false }, notes: NOTES.slice(1) });
    await page.goto('/#library');
    await expect.poll(() => page.evaluate(() => localStorage.getItem('wp.updateVersionSeen'))).toBe('1.2.3');
    const card = page.locator('#toast-container .action-toast');
    await expect(card).toHaveCount(0);
    await page.evaluate(() => localStorage.setItem('wp.updateVersionSeen', '1.2.2'));
    await page.reload();
    await expect(card).toContainText('Wax Player 1.2.3 is running');
    await expect(card).toContainText('Bigger covers, and 2 more');
    await page.evaluate(() => localStorage.setItem('wp.updateVersionSeen', '1.2.9'));  // went back: nothing new
    await page.reload();
    await expect.poll(() => page.evaluate(() => localStorage.getItem('wp.updateVersionSeen'))).toBe('1.2.3');
    await expect(card).toHaveCount(0);
  });

  test('Settings > Updates keeps the release notes', async ({ page }) => {
    await mockApi(page, { update: { ...SELF, can_update: false }, notes: NOTES.slice(1) });
    await page.goto('/#settings/updates');
    const rows = page.locator('#updates-notes .settings-cat');
    await expect(rows).toHaveCount(2);
    await expect(page.locator('#updates-notes a')).toHaveAttribute('href', /\/wax-player\/releases$/);  // the older ones
    await bare(page);
    await page.waitForLoadState('networkidle');
    await expect(page.locator('#updates-notes')).toHaveScreenshot('settings-updates-notes.png', WHATS_NEW);
    await rows.nth(1).click();
    await expect(page.locator('#notes-title')).toHaveText("What's new in 1.2.2");
    await page.locator('.notes-show').click();
    await expect(page).toHaveURL(/#settings\/appearance$/);
    await expect(page.locator('#settings-text-size')).toHaveClass(/settings-glow/);
    await page.goto('/#settings/updates');
    await page.locator('#updates-latest .update-link').click();
    await expect(page.locator('#notes-title')).toHaveText("What's new in 1.2.3");
  });

  test('Find a setting knows the update', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#settings');
    await page.locator('#settings-find').fill('upgrade');
    await expect(page.locator('#settings-results')).toContainText('Update now');
  });
});

test.describe('what file plays', () => {
  const plays = (track, more = {}) => ({ track: { ...FAKE.player().track, ...track }, as_it_is: true, ...more });
  const open = async (page, player) => {
    await openLibrary(page, { player });
    await page.evaluate(() => openNowPlaying());
    await landed(page);
  };
  const q = page => page.locator('#npf-quality');

  test('between the two times, and a tap explains it', async ({ page }) => {
    await open(page, plays({ codec: 'flac', sample_rate: 96000, bits: 24 }));
    await expect(q(page)).toHaveText('Hi-resFLAC 24/96');
    await expect(q(page)).toHaveAttribute('aria-label', 'Hi-res, FLAC 24/96: about the sound');
    const at = await page.locator('.npf-times').evaluate(row => {
      const [a, b, c] = ['#npf-pos', '#npf-quality', '#npf-dur'].map(s => row.querySelector(s).getBoundingClientRect());
      return a.right < b.left && b.right < c.left && b.height >= 44 && Math.abs(a.top - row.querySelector('#npf-quality > span').getBoundingClientRect().top) < 2;
    });
    expect(at).toBe(true);
    await page.mouse.move(0, 0);
    await expect(page.locator('#npf-scrub')).toHaveScreenshot('quality-times.png', { mask: [page.locator('#npf-wave')] });
    await q(page).click();
    await expect(page.locator('#quality-info')).toContainText('Living Room gets your file as it is.');
    await expect(page.locator('#quality-colors li')).toHaveText(['Hi-resmore than a CD', 'CD qualitynothing lost', 'CompressedMP3, AAC']);
    await expect(page.locator('#quality-info .app-modal-content')).toHaveScreenshot('quality-info.png');
    const head = s => page.evaluate(x => { SoundQuality.onState({ ...playerState, ...x }); return [document.getElementById('quality-head').textContent, document.getElementById('npf-quality').getAttribute('aria-label')]; }, s);
    expect(await head({ track: { id: 2, codec: 'mp3', sample_rate: 44100, bits: 0 } })).toEqual(['CompressedMP3 44.1', 'Compressed, MP3 44.1: about the sound']);  // the next track, with the card open
    expect((await head({ track: { id: 100000001001, kind: 'episode', codec: 'aac', sample_rate: 48000, bits: 0 } }))[1]).toBe('Compressed, AAC 48: about the sound');
  });

  test('too narrow: the format gives way, the grade stays', async ({ page }) => {
    await open(page, plays({ codec: 'flac', sample_rate: 44100, bits: 16 }));
    const seen = () => page.locator('.npf-times').evaluate(row => {
      const box = row.querySelector('#npf-quality > span').getBoundingClientRect(), inside = s => row.querySelector(s).getBoundingClientRect().top < box.bottom - 2;
      return [inside('.npf-grade'), inside('.npf-format')];
    });
    expect(await seen()).toEqual([true, true]);
    await page.locator('.npf-times').evaluate(row => { row.style.width = '170px'; });
    expect(await seen()).toEqual([true, false]);
    expect(await page.locator('.npf-grade').evaluate(g => g.getBoundingClientRect().right <= document.getElementById('npf-quality').getBoundingClientRect().right + 1)).toBe(true);
  });

  test('nothing where it is not known, not so, or an older server does not say it', async ({ page }) => {
    await openLibrary(page, { player: plays({ codec: 'mp3', sample_rate: 44100, bits: 0 }) });
    const said = await page.evaluate(() => {  // in one go: the player's own state comes each second. With the screen closed nothing fades
      const el = document.getElementById('npf-quality'), mp3 = { id: 1, codec: 'mp3', sample_rate: 44100, bits: 0 };
      const now = s => { SoundQuality.onState({ ...playerState, as_it_is: true, external: false, track: mp3, ...s }); return el.hidden ? '' : el.textContent; };
      return [now({}), now({ as_it_is: false }), now({}), now({ as_it_is: undefined }), now({}), now({ external: true, track: null }), now({}), now({ track: { id: 1, codec: '', sample_rate: 0, bits: 0 } }),
        now({ track: { id: 1, codec: '<b>x</b>', sample_rate: 44100, bits: 16 } }), now({ track: { ...mp3, id: 100000001001, kind: 'episode', bitrate: 128 } }), now(null), (SoundQuality.onState(null), el.hidden)];
    });
    const mp3 = 'CompressedMP3 44.1';
    expect(said).toEqual([mp3, '', mp3, '', mp3, '', mp3, '', '', 'Compressed', mp3, true]);  // an episode: its format stands under its title
  });
});

test.describe('podcasts', () => {
  const openTab = async (page, opts = {}) => {
    await openLibrary(page, { live: 'podcasts', ...opts });
    await page.locator('#browse-tabs [data-mode="podcasts"]').click();
    await expect(page.locator('#browse-body [data-podcast]').first()).toBeVisible();
  };
  const openOne = async (page, id = 1) => {
    await openLibrary(page, { live: 'podcasts' });
    await page.goto(`/#podcast/${id}`);
    await expect(page.locator('#podcast-body .pod-line').first()).toBeVisible();
    await page.waitForLoadState('networkidle');
  };
  const says = page => page.locator('.pod-line').evaluateAll(rows => rows.slice(0, 3).map(r => r.querySelector('.pod-says').textContent.trim()));

  test('off until they are turned on in Settings > Experimental', async ({ page }) => {
    await mockApi(page);
    let on = false;
    await page.route('**/api/settings/podcasts', r => {
      if (r.request().method() === 'POST') on = r.request().postDataJSON().on;
      return r.fulfill({ json: { on, off: '' } });
    });
    const tab = page.locator('#browse-tabs [data-mode="podcasts"]');
    await page.goto('/#library/podcasts');  // an address kept from before
    await expect(page.locator('#library-grid > *').first()).toBeVisible();
    await expect(tab).toBeHidden();
    await expect(page).toHaveURL(/#library$/);
    const asked = [];
    page.on('request', r => { if (r.url().includes('/api/podcasts')) asked.push(r.url()); });
    await page.goto('about:blank');
    await page.goto('/#podcast/1');
    await expect(page.locator('#library-grid > *').first()).toBeVisible();
    await expect(page).toHaveURL(/#library$/);
    await page.waitForLoadState('networkidle');
    await page.evaluate(() => { location.hash = '#library/podcasts'; });
    await expect(page).toHaveURL(/#library$/);
    expect(asked).toEqual([]);
    await page.goto('/#settings/experimental');
    await page.getByRole('switch', { name: 'Podcasts' }).click();
    await expect(page.locator('[data-settings-sum="experimental"]')).toHaveText('1 turned on');
    await expect(tab).not.toHaveClass(/hidden/);
    await page.getByRole('switch', { name: 'Podcasts' }).click();
    await expect(page.locator('[data-settings-sum="experimental"]')).toHaveText('Nothing turned on');
    await expect(tab).toHaveClass(/hidden/);
  });

  test('the page of a podcast is left when they are turned off elsewhere', async ({ page }) => {
    await openOne(page);
    await page.evaluate(() => Podcasts.here(false));
    await expect(page.locator('#library-grid > *').first()).toBeVisible();
    await expect(page.locator('#browse-tabs [data-mode="podcasts"]')).toBeHidden();
    await expect(page).toHaveURL(/#library$/);
  });

  test('the tab: going on, the podcasts, the search', async ({ page }) => {
    await openTab(page);
    await expect(page.locator('.pod-go-on')).toContainText(/Night Drive · [A-Z][a-z]+ \d+(, \d{4})? · 1 h 12 left/);
    await expect(page.locator('[data-podcast] h3')).toHaveText(['The Harbour Hour', 'Night Drive', 'Small Rooms', 'Two Turntables, One Kitchen']);  // the newest episode first
    await expect(page.locator('.pod-news').first()).toHaveText('1 new');
    await page.mouse.move(0, 0);
    await expect(page).toHaveScreenshot('podcasts.png');
    await page.locator('#filter-input').fill('ROOMS');
    await expect(page.locator('[data-podcast] h3')).toHaveText(['Small Rooms']);
    await expect(page.locator('.pod-go-on')).toHaveCount(0);
    await page.locator('[data-podcast]').click();
    await expect(page).toHaveURL(/#podcast\/2$/);
    await page.locator('#podcast-body .album-back').click();
    await expect(page).toHaveURL(/#library\/podcasts$/);
    await page.locator('#browse-tabs [data-mode="albums"]').click();
    await expect(page.locator('#podcast-add-wide')).toBeHidden();
    await expect(page.locator('#sort-box')).toBeVisible();
  });

  test('one is added from a link', async ({ page }) => {
    await openTab(page);
    await page.locator(isDesktop(page) ? '#podcast-add-wide' : '#browse-body .btn-ghost-new').click();
    const link = page.locator('#podcast-link'), yes = page.locator('#podcast-add-yes');
    await expect(link).toBeFocused();
    await expect(yes).toBeDisabled();
    await link.fill('https://nothing.example/');
    await expect(page.locator('#podcast-found')).toHaveText('No podcast found at this link.');
    await expect(yes).toHaveText('Try again');
    await expect(yes).toBeEnabled();
    await link.fill('https://attic.example/feed');
    await expect(page.locator('#podcast-found')).toContainText('3 episodes');
    await expect(page.locator('#podcast-add .app-modal-content')).toHaveScreenshot('podcast-add.png');
    await yes.click();
    await expect(page.locator('#podcast-add')).toBeHidden();
    await expect(page.locator('[data-podcast] h3')).toContainText(['Field Notes from the Attic']);
  });

  test('its page: new, begun and played, by hand and by the page', async ({ page }) => {
    await openOne(page);
    expect(await says(page)).toEqual([expect.stringMatching(/^[A-Z][a-z]+ \d+(, \d{4})?$/), expect.stringMatching(/^[A-Z][a-z]+ \d+(, \d{4})? · 1 h 12 left$/), expect.stringMatching(/^Played, [A-Z][a-z]+ \d+(, \d{4})?$/)]);
    expect((await page.locator('.pod-length').allTextContents()).slice(0, 3)).toEqual(['Length 2 h 40', 'Length 2 h 31', 'Length 2 h 37']);
    await expect(page.locator('#podcast-play')).toHaveText('Go on · 1 h 12 left');
    await page.mouse.move(0, 0);
    await expect(page).toHaveScreenshot('podcast.png');
    await page.locator('.pod-which .filter-chip', { hasText: 'New' }).click();
    await expect(page.locator('.pod-line')).toHaveCount(1);
    await page.locator('.pod-more').click();
    await page.getByRole('menuitem', { name: 'Mark as played' }).click();
    await expect(page.locator('#podcast-lines')).toContainText('Nothing new.');
    await page.locator('.pod-which .filter-chip', { hasText: 'All' }).click();
    await expect(page.locator('.pod-line').first()).toContainText('Played');
    await page.locator('#podcast-more').scrollIntoViewIfNeeded();
    await expect(page.locator('.pod-line')).toHaveCount(65);
  });

  test('nothing new, and back to all; one marked by hand is drawn at once', async ({ page }) => {
    await openOne(page, 2);
    const rows = await page.locator('.pod-line').count(), chip = name => page.locator('.pod-which .filter-chip', { hasText: name });
    await chip('New').click();
    await expect(page.locator('#podcast-lines')).toHaveText('Nothing new.');
    await chip('All').click();
    await expect(page.locator('.pod-line')).toHaveCount(rows);
    await expect(page.locator('.pod-line').first()).toContainText('left');
    await page.locator('.pod-more').first().click();
    await page.getByRole('menuitem', { name: 'Mark as played' }).click();
    await expect(page.locator('.pod-line').first()).toContainText('Played');
    await expect(page.locator('#podcast-play')).not.toContainText('Go on');
    await page.route('**/api/podcasts/2?*new=1', route => route.abort());
    await chip('New').click();
    await expect(chip('All')).toHaveClass(/active/);
    await expect(page.locator('.pod-line')).toHaveCount(rows);
  });

  test('the episodes with the keyboard: arrows, and the focus stays when the list is drawn again', async ({ page }) => {
    await openOne(page);
    const title = n => page.locator('.pod-line').nth(n).locator('[data-act="row"]');
    await title(0).focus();
    await page.keyboard.press('ArrowDown');
    await expect(title(1)).toBeFocused();
    await page.keyboard.press('Enter');
    await expect(page.locator('.pod-line.current')).toHaveCount(1);
    await expect(title(1)).toBeFocused();
  });

  test('one column: an episode\'s title has one line too, and two only where less movement is asked for', async ({ page }) => {
    test.skip(isDesktop(page), 'a phone');
    await openOne(page);
    await page.locator('.pod-line').nth(1).click();
    await expect(page.locator('body')).toHaveClass(/plays-episode/);
    await page.evaluate(() => openNowPlaying());
    await landed(page);
    const title = page.locator('#npf-title'), lines = () => title.evaluate(e => Math.round(e.offsetHeight / parseFloat(getComputedStyle(e).lineHeight)));
    await expect(title).toHaveClass(/cut/);
    expect(await lines()).toBe(1);
    await page.emulateMedia({ reducedMotion: 'reduce' });
    await page.evaluate(() => NowPlaying.fitSoon());
    await expect.poll(lines).toBe(2);
  });

  test('an episode plays: 10 seconds back and forward, no shuffle, a heart, its notes, what its file is', async ({ page }) => {
    await openOne(page);
    const sent = [];
    page.on('request', r => { if (r.url().includes('/api/player/')) sent.push([new URL(r.url()).pathname.slice(12), r.postDataJSON()]); });
    await page.locator('.pod-line').nth(1).click();
    await expect(page.locator('body')).toHaveClass(/plays-episode/);
    await page.locator('#now-playing .for-episode').last().click();
    await expect.poll(() => sent.filter(([c]) => c !== 'queue').map(([c, b]) => [c, b.episode ? 'episode' : b.seconds])).toEqual([['play', 'episode'], ['jump', 10]]);
    for (const id of ['#np-next', '#np-prev', '#now-playing [data-shuffle]']) await expect(page.locator(id)).toBeHidden();
    await expect(page.locator('#now-playing [data-like^="episode:"]')).toHaveCount(1);
    await expect(page.locator('.pod-line.current')).toHaveCount(1);
    await page.evaluate(() => openNowPlaying());
    await expect(page.locator('#npf-dur')).toHaveText(/^\u22121:1\d:\d\d$/);
    await expect(page.locator('#npf-artist')).toHaveText('Night Drive');
    await expect(page.locator('#npf-heart button')).toBeVisible();
    await expect(page.locator('#npf-facts')).toHaveText('MP3 128 kbit/s');
    await expect(page.locator('#npf-d-about')).toContainText('Wet streets');
    await expect(page.locator('#np-full')).toHaveScreenshot('now-episode.png');
    await page.evaluate(() => playerCommand('play', { track_ids: [101] }));
    await expect(page.locator('body')).not.toHaveClass(/plays-episode/);
    await expect(page.locator('#npf-next')).toBeVisible();
  });

  test('quick taps on 10 seconds add up into one jump; the other button takes away; another episode or the timeline drops what waits', async ({ page }) => {
    await openOne(page);
    const sent = [];
    page.on('request', r => { if (r.url().endsWith('/api/player/jump')) sent.push(r.postDataJSON().seconds); });
    await page.locator('.pod-line').nth(1).click();
    await expect(page.locator('body')).toHaveClass(/plays-episode/);
    await page.evaluate(() => openNowPlaying());
    const back = page.locator('#np-full [data-jump="-1"]'), on = page.locator('#np-full [data-jump="1"]'), at = () => page.evaluate(() => _expected());
    await expect(on).toHaveAttribute('aria-label', 'Forward 10 seconds');
    // in one go: a slow machine must not make two jumps of them
    const taps = ways => page.evaluate(w => w.map(way => {
      document.querySelector(`#np-full [data-jump="${way}"]`).click();
      return [...document.querySelectorAll('#np-full [data-jump] b')].map(b => b.textContent).join(' ');
    }), ways);
    const from = await at();
    expect(await taps([1, 1, 1, -1])).toEqual(['10 10', '10 20', '10 30', '10 20']);
    expect(await at()).toBeCloseTo(from + 20, 0);  // shown before anything is sent
    expect(sent).toEqual([]);
    await expect.poll(() => sent).toEqual([20]);
    await expect(on.locator('b')).toHaveText('10');
    await expect(page.locator('#jump-say')).toHaveText('20 seconds forward');
    expect(await taps([1, -1])).toEqual(['10 10', '10 10']);  // nothing
    expect(await taps([-1, -1])).toEqual(['10 10', '20 10']);
    await expect.poll(() => sent).toEqual([20, -20]);
    expect((await taps(Array(10).fill(1))).at(-1)).toBe('10 100');
    await expect(on.locator('b')).toHaveClass(/long/);
    await page.locator('#npf-seek').click({ position: { x: 120, y: 10 } });
    await expect(on.locator('b')).toHaveText('10');
    const there = await at();
    await taps([1, 1]);
    await page.evaluate(() => Jumps.drop());
    expect(await at()).toBeCloseTo(there, 0);  // nothing was sent: the time shown goes back
    await taps([1]);
    await page.evaluate(() => playerCommand('play', { track_ids: [101] }));
    await expect(page.locator('body')).not.toHaveClass(/plays-episode/);
    await page.waitForTimeout(700);
    expect(sent).toEqual([20, -20]);
    await expect(back.locator('b')).toHaveText('10');
  });

  test('from an episode to its podcast: the player, the liked ones, Up next with a mouse', async ({ page }, info) => {
    await openOne(page);
    const inSight = async id => {
      await expect(page).toHaveURL(/#podcast\/\d+$/);
      await expect(page.locator(`#podcast-lines [data-episode="${id}"]`)).toBeInViewport();
    };
    const id = await page.locator('.pod-line').last().getAttribute('data-episode'), last = page.locator(`.pod-line[data-episode="${id}"]`);  // more may come below it
    await last.locator('.pod-more').click();
    await expect(page.getByRole('menuitem', { name: 'Go to the podcast' })).toHaveCount(0);  // this is its page
    await expect(page.getByRole('menuitem', { name: 'Like', exact: true })).toHaveCount(0);  // its heart is on the line
    await page.keyboard.press('Escape');
    await last.locator('.heart-btn').click();
    await last.click();
    await expect(page.locator('body')).toHaveClass(/plays-episode/);
    await page.evaluate(() => { location.hash = '#library/podcasts'; });
    await page.getByRole('button', { name: 'Liked' }).click();
    await page.locator(`.pod-liked[data-episode="${id}"] .pod-more`).click();
    await page.getByRole('menuitem', { name: 'Go to the podcast' }).click();
    await inSight(id);
    await page.evaluate(() => { location.hash = '#library/albums'; openNowPlaying(); });
    await page.locator('#npf-artist a').click();
    await expect(page.locator('#np-full')).toBeHidden();
    await inSight(id);
    await page.evaluate(() => { location.hash = '#library/albums'; openQueue(); });
    const line = page.locator('#queue-list .queue-row.current');
    await expect(line.locator('a.wx-link')).toHaveText('Night Drive');
    expect(await line.locator('a.wx-link').evaluate(a => getComputedStyle(a).pointerEvents)).toBe(info.project.name === 'mobile' ? 'none' : 'auto');
  });

  test('from a track to its album: the menu of a line, the name in Now Playing', async ({ page }, info) => {
    await openLibrary(page, { live: true });
    await page.locator('#filter-input').fill('paper lanterns');
    const row = page.locator('#library-tracks .queue-row[data-album="1"]').first(), id = await row.getAttribute('data-track-id');  // of the album that plays
    if (info.project.name === 'mobile') {
      await row.locator('.track-menu').click();
      await expect(page.getByRole('menuitem')).toHaveText(['Play next', 'Add to queue', 'Add to a playlist', 'Go to the album']);
      await page.getByRole('menuitem', { name: 'Go to the album' }).click();
    } else await row.locator('a.wx-link').click();
    await expect(page).toHaveURL(/#album\/\d+$/);
    await expect(page.locator(`#detail-body .track-row[data-track-id="${id}"]`)).toBeInViewport();
    await page.evaluate(t => { playerCommand('play', { track_ids: [t] }); }, Number(id));
    await page.goBack();
    await page.evaluate(() => openNowPlaying());
    await page.locator('#npf-album a').click();
    await expect(page.locator('#np-full')).toBeHidden();
    await expect(page.locator(`#detail-body .track-row[data-track-id="${id}"]`)).toBeInViewport();
    if (info.project.name !== 'mobile') return;
    await page.locator(`#detail-body .track-row[data-track-id="${id}"] .track-dots`).click();
    await expect(page.getByRole('menuitem', { name: 'Add to queue' })).toBeVisible();
    await expect(page.getByRole('menuitem', { name: 'Go to the album' })).toHaveCount(0);
  });

  test('an episode is liked: on its line, while it plays, and all of them on the tab', async ({ page }) => {
    await openOne(page);
    const row = n => page.locator('.pod-line').nth(n), heart = '[data-like^="episode:"]';
    await expect(page.locator(`.pod-line ${heart}`)).toHaveCount(await page.locator('.pod-line').count());
    await expect(page.locator(`.pod-line ${heart}.liked`)).toHaveCount(0);
    await row(2).locator(heart).click();
    await expect(row(2).locator(heart)).toHaveClass(/liked/);
    await expect(page.locator('body')).not.toHaveClass(/plays-episode/);  // a heart plays nothing
    await row(1).click();
    await expect(page.locator('#np-heart button')).toHaveAttribute('aria-pressed', 'false');
    await page.locator('#np-heart button').click();
    await expect(row(1).locator(heart)).toHaveClass(/liked/);
    await page.goto('/#library/podcasts');
    await page.locator('#browse-body .filter-chip', { hasText: 'Liked' }).click();
    await expect(page.locator('#browse-body .pod-heading')).toHaveText('Liked episodes 2');
    await expect(page.locator('#browse-body [data-podcast]')).toHaveCount(0);
    await expect(page.locator('.pod-go-on')).toHaveCount(0);
    expect((await page.locator('#browse-body .pod-says').allTextContents()).map(t => t.trim())).toEqual([expect.stringMatching(/^Night Drive · [A-Z][a-z]+ \d+(, \d{4})? · 1 h 1\d left$/), expect.stringMatching(/^(Played, )?Night Drive · [A-Z][a-z]+ \d+(, \d{4})? · 2 h 37$/)]);
    await page.mouse.move(0, 0);
    await page.waitForLoadState('networkidle');
    await expect(page).toHaveScreenshot('podcasts-liked.png');
    await row(1).locator('.heart-btn').click();
    await expect(page.locator('#browse-body .pod-line')).toHaveCount(1);
    await expect(page.locator('body')).toHaveClass(/plays-episode/);
    await row(0).locator('.heart-btn').click();
    await expect(page.locator('#browse-body')).toContainText('No liked episode yet');
    await expect(page.locator('#np-heart button')).toHaveAttribute('aria-pressed', 'false');
    await page.locator('#browse-body .filter-chip', { hasText: 'Liked' }).click();
    await expect(page.locator('#browse-body [data-podcast]').first()).toBeVisible();
  });

  test('bookmarks: one tap, a color and a text, the list at the side, removed and back', async ({ page }) => {
    await openOne(page);
    await page.locator('.pod-line').nth(1).click();
    await page.goto('/#now');
    const button = page.locator('#npf-bookmark'), flags = page.locator('.npf-dot'), pill = page.locator('#npf-marks-open'), dialog = page.locator('#bookmark-edit');
    await expect(button).toBeVisible();
    await expect(pill).toBeHidden();
    await button.click();
    await expect(flags).toHaveCount(1);
    await expect(button.locator('i')).toHaveClass(/bi-bookmark-fill/);
    await expect(page.locator('#npf-mark-say')).toHaveText(/^Bookmark at 1:\d\d:\d\d saved$/);
    await expect(dialog).toBeHidden();
    await button.click();
    await expect(flags).toHaveCount(1);  // so close to the first: none
    await expect(button.locator('i')).not.toHaveClass(/bi-bookmark-fill/);
    await page.evaluate(() => { for (const [n, position, more] of [[1, 1360, {}], [2, 7471, { color: 'yellow' }]]) apiPost('/api/podcasts/bookmark', { id: String(n).repeat(32), episode: playerState.track.id, position, ...more }); });
    await page.evaluate(() => Bookmarks.read());
    await expect(flags).toHaveCount(3);
    await expect(pill).toHaveText('3');
    // a tap on a dot opens its bookmark, and the music stays where it is
    const before = await page.locator('#npf-pos').textContent(), wave = await page.locator('#npf-seek').boundingBox(), dot = await flags.nth(1).boundingBox();
    expect(dot.y).toBeGreaterThan(wave.y);
    expect(dot.y + dot.height).toBeLessThan(wave.y + wave.height);
    await page.mouse.click(dot.x + 4, dot.y + 4);
    await expect(page.locator('#npf-pos')).toHaveText(before);
    await expect(dialog).toContainText(/Bookmark at 1:\d\d:\d\d/);
    await expect(dialog).toContainText('Anyone at home who opens your profile can read it.');
    await dialog.locator('textarea').fill('Long middle part with the two pianos');
    await dialog.getByRole('radio', { name: 'Blue' }).check({ force: true });
    await page.mouse.move(0, 0);
    await page.waitForTimeout(400);
    await page.waitForLoadState('networkidle');
    await expect(page).toHaveScreenshot('bookmark-edit.png');
    await dialog.getByRole('button', { name: 'Save' }).click();
    await expect(dialog).toBeHidden();
    await expect(flags.nth(1)).toHaveAttribute('data-color', 'blue');
    await pill.click();
    const rows = page.locator('#marks-list .mark-row');
    await expect(rows).toHaveCount(3);
    await expect(rows.nth(1)).toContainText('Long middle part with the two pianos');
    await expect(page.locator('#queue-drawer')).toHaveCSS('visibility', 'visible');
    await page.waitForTimeout(400);
    await page.mouse.move(0, 0);
    await expect(page).toHaveScreenshot('bookmarks.png');
    await rows.nth(2).locator('.mark-play').click();
    await expect(page.locator('#npf-pos')).toHaveText(/^2:04:3\d$/);
    await rows.nth(1).click();
    await expect(dialog).toBeVisible();
    await expect(dialog.locator('#bookmark-who')).toBeHidden();
    await dialog.getByRole('button', { name: 'Remove' }).click();
    await expect(flags).toHaveCount(2);
    await page.getByRole('button', { name: 'Undo' }).click();
    await expect(flags).toHaveCount(3);
    await expect(flags.nth(1)).toHaveAttribute('data-color', 'blue');
    await expect(flags.nth(1)).toHaveAttribute('aria-label', /two pianos/);
    await page.goto('/#podcast/1');
    await expect(page.locator('#podcast-body .pod-line').nth(1).locator('.pod-marks')).toHaveText('3');
    await expect(page.locator('.pod-marks')).toHaveCount(1);
    await page.evaluate(() => { closeQueue(); openQueue(); });
    await expect(page.locator('.drawer-tab.active')).toBeVisible();  // the timeline again
  });

  test('bookmarks made, colored and removed on another device show here by themselves', async ({ page }) => {
    await openOne(page);
    await page.locator('.pod-line').nth(1).click();
    await page.goto('/#now');
    await expect(page.locator('#npf-bookmark')).toBeVisible();
    const flags = page.locator('.npf-dot'), asked = [];
    page.on('request', r => { if (/\/api\/podcasts\/episodes\/\d+$/.test(r.url())) asked.push(r.url()); });
    const there = body => page.evaluate(b => fetch('/api/podcasts/bookmark', { method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json' }), body: JSON.stringify({ id: '1'.repeat(32), episode: playerState.track.id, ...b }) }).then(r => r.ok), body);
    expect(await there({ position: 1360 })).toBe(true);
    await expect(flags).toHaveCount(1);
    await there({ color: 'yellow' });
    await expect(flags).toHaveAttribute('data-color', 'yellow');
    await there({ gone: true });
    await expect(flags).toHaveCount(0);
    expect(asked.length, 'each change is read once').toBe(3);
    await page.waitForTimeout(2500);
    expect(asked.length, 'and nothing without one').toBe(3);

    // the list is open, and the keyboard is in it: it stays on its bookmark when one comes before it
    await there({ id: '2'.repeat(32), position: 3000 });
    await expect(flags).toHaveCount(1);
    await page.evaluate(() => Bookmarks.toggle());
    const row = page.locator(`.mark-row[data-mark="${'2'.repeat(32)}"] .mark-time`);
    await row.focus();
    await there({ id: '3'.repeat(32), position: 100 });
    await expect(page.locator('.mark-row')).toHaveCount(2);
    await expect(row).toBeFocused();

    // a read that fails is made up for
    let fails = 1;
    await page.route(/\/api\/podcasts\/episodes\/\d+$/, r => (fails-- > 0 ? r.fulfill({ status: 500, json: { error: 'x' } }) : r.fallback()));
    await there({ id: '4'.repeat(32), position: 6000 });
    await expect(page.locator('.mark-row')).toHaveCount(3, { timeout: 12000 });
  });

  test('bookmarks on the timeline: a drag snaps to one and says what it is, two very close open a zoomed piece', async ({ page }) => {
    await openOne(page);
    await page.locator('.pod-line').nth(1).click();
    await page.goto('/#now');
    await expect(page.locator('#npf-bookmark')).toBeVisible();
    await page.evaluate(async () => {
      for (const [n, position, more] of [[1, 1360, {}], [2, 3485, { color: 'yellow', comment: 'The song from the harbour' }], [3, 5590, { color: 'blue' }], [4, 5702, { color: 'pink', comment: 'The second piano comes in' }]]) await apiPost('/api/podcasts/bookmark', { id: String(n).repeat(32), episode: playerState.track.id, position, ...more });
      await Bookmarks.read();
    });
    const dots = page.locator('.npf-dot'), tip = page.locator('#npf-mark-tip'), at = page.locator('#npf-pos'), dialog = page.locator('#bookmark-edit');
    await expect(dots).toHaveCount(4);
    await page.waitForTimeout(400);
    const place = async n => { const b = await dots.nth(n).boundingBox(); return [b.x + b.width / 2, b.y + b.height / 2]; };
    const [x, y] = await place(1), seeks = [];
    page.on('request', r => { if (r.url().endsWith('/api/player/seek')) seeks.push(r.postDataJSON().position); });
    // a mouse over a dot is told what it is; beside it, the time under the pointer
    await page.mouse.move(x + 5, y);
    await expect(tip).toContainText('The song from the harbour');
    await page.mouse.move(x + 30, y);
    await expect(tip).toBeHidden();
    // dragged: caught, held, free again; then let go on it
    await page.mouse.down();
    await page.mouse.move(x + 14, y, { steps: 4 });
    await expect(tip).toBeHidden();
    await page.mouse.move(x + 6, y);
    await expect(at).toHaveText('58:05');
    await page.mouse.move(x - 11, y);
    await expect(at).toHaveText('58:05');
    await expect(dots.nth(1)).toHaveClass(/held/);
    await page.mouse.move(x - 14, y);
    await expect(at).not.toHaveText('58:05');
    await page.mouse.move(x - 3, y);
    await page.waitForTimeout(300);
    await expect(page).toHaveScreenshot('bookmark-snapped.png');
    await page.mouse.up();
    await expect.poll(() => seeks).toEqual([3485]);
    await tip.click();  // it stays for a while: a tap on it opens the bookmark
    await expect(dialog.locator('textarea')).toHaveValue('The song from the harbour');
    await dialog.getByRole('button', { name: 'Save' }).click();
    await expect(dialog).toBeHidden();
    // two so close: one place, and the music waits for the choice
    const [x3, y3] = await place(2), [x4] = await place(3), near = (x3 + x4) / 2;
    expect(x4 - x3).toBeLessThan(16);
    await page.mouse.move(near + 40, y3);
    await page.mouse.down();
    await page.mouse.move(near + 5, y3, { steps: 3 });
    await page.mouse.up();
    const choices = tip.locator('.mark-choice');
    await expect(choices).toHaveText(['1:33:10', '1:35:02']);
    const [one, two] = [await choices.nth(0).boundingBox(), await choices.nth(1).boundingBox()], bar = await page.locator('#npf-scrub').boundingBox();
    expect(two.x - one.x).toBeGreaterThanOrEqual(48);
    expect(one.x).toBeGreaterThanOrEqual(bar.x);
    expect(two.x + two.width).toBeLessThanOrEqual(bar.x + bar.width);
    await page.waitForTimeout(300);
    await expect(page).toHaveScreenshot('bookmarks-close.png');
    await expect.poll(() => seeks).toEqual([3485]);
    await page.keyboard.press('Escape');  // closes the piece, not the screen
    await expect(tip).toBeHidden();
    await expect(page.locator('#np-full')).toBeVisible();
    await page.mouse.click(near, y3);
    await expect(choices).toHaveCount(2);
    await page.mouse.click(x, y3 + 6);  // a tap elsewhere on the timeline: closed, and the bookmark there opens
    await expect(dialog).toBeVisible();
    await dialog.getByRole('button', { name: 'Save' }).click();
    await expect(dialog).toBeHidden();
    await page.mouse.click(near, y3);
    await page.mouse.click(x + 60, y3);  // closed, the music stays
    await expect(tip).toBeHidden();
    await expect.poll(() => seeks).toEqual([3485]);
    await page.mouse.click(near, y3);
    await choices.nth(1).click();
    await expect(tip).toContainText('The second piano comes in');
    await expect.poll(() => seeks).toEqual([3485, 5702]);
    await expect(tip).toBeHidden({ timeout: 4000 });
    // beside a dot nothing snaps: exactly there
    await page.mouse.click(x + 12, y);
    await expect.poll(() => seeks.length).toBe(3);
    expect(Math.abs(seeks[2] - 3485)).toBeGreaterThan(60);
    // a second finger beside the box, and the box gone while the first one holds a group: the music stays
    await page.mouse.move(near + 40, y3);
    await page.mouse.down();
    await page.mouse.move(near, y3, { steps: 3 });
    await expect(choices).toHaveCount(2);
    await page.evaluate(() => document.getElementById('npf-pos').dispatchEvent(new PointerEvent('pointerdown', { bubbles: true, isPrimary: false, pointerId: 99 })));
    await page.mouse.up();
    await expect(choices).toHaveCount(2);
    expect(seeks).toHaveLength(3);
    // on its side there is no room above: the box is seen all the same
    const size = page.viewportSize();
    await page.setViewportSize({ width: 844, height: 390 });
    await expect(tip).toBeHidden();
    await page.waitForTimeout(500);
    const [a1, b1] = await place(2);
    await page.mouse.click(a1, b1);
    await expect(choices).toHaveCount(2);
    const seen = await tip.boundingBox();
    expect(seen.y).toBeGreaterThanOrEqual(0);
    expect(seen.y + seen.height).toBeLessThanOrEqual(390);
    expect(await choices.nth(0).evaluate(e => { const r = e.getBoundingClientRect(); return e.contains(document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2)); })).toBe(true);
    await page.goBack();
    await expect(page.locator('#np-full')).toBeHidden();
    await expect(tip).toBeEmpty();
    await page.goto('/#now');
    await page.setViewportSize(size);
    await expect(dots.nth(1)).toBeVisible();
    // from the keyboard
    await page.locator('#npf-seek').focus();
    await page.keyboard.press('PageUp');
    await expect(page.locator('#npf-mark-say')).toHaveText('Bookmark at 1:33:10, Blue');
    await page.keyboard.press('PageDown');
    await expect(page.locator('#npf-mark-say')).toHaveText('Bookmark at 58:05, Yellow, The song from the harbour');
  });

  test('bookmarks on a slow line: nothing goes to the next person, and no list from before', async ({ page }) => {
    await openOne(page);
    await page.locator('.pod-line').nth(1).click();
    await page.goto('/#now');
    const flags = page.locator('.npf-dot'), sent = [];
    const tap = position => page.evaluate(p => { window._expected = () => p; Bookmarks.add(); }, position);
    const slow = ms => page.route('**/api/podcasts/bookmark', async r => { sent.push(r.request().postDataJSON()); await new Promise(done => setTimeout(done, ms)); await r.fallback(); });
    await expect(page.locator('#npf-bookmark')).toBeVisible();
    await page.evaluate(() => { for (const [n, position] of [[1, 1360], [2, 7471]]) apiPost('/api/podcasts/bookmark', { id: String(n).repeat(32), episode: playerState.track.id, position }); });
    // a tap while they are read: all are there afterwards
    await page.route('**/api/podcasts/episodes/*', async r => { await new Promise(done => setTimeout(done, 400)); await r.fallback(); });
    await page.evaluate(() => { Bookmarks.read(); });
    await tap(3000);
    await expect(flags).toHaveCount(3);
    // a read that begins while a change is on its way
    await slow(700);
    await tap(4000);
    await page.evaluate(() => { Bookmarks.read(); });
    await expect(flags).toHaveCount(4);
    await page.waitForTimeout(1600);
    await expect(flags).toHaveCount(4);
    // two taps, and another person before the second went out
    sent.length = 0;
    await tap(5000);
    await tap(6000);
    await page.waitForTimeout(100);
    await page.evaluate(() => Podcasts.again());
    expect(await page.locator('#npf-mark-tip').innerHTML()).toBe('');  // nor does what the box said stay
    await page.waitForTimeout(1800);
    expect(sent.map(b => b.position)).toEqual([5000]);
  });

  test('bookmarks from the keyboard: one stop, the arrows go on', async ({ page }) => {
    await openOne(page);
    await page.locator('.pod-line').nth(1).click();
    await page.goto('/#now');
    await expect(page.locator('#npf-bookmark')).toBeVisible();
    await page.evaluate(async () => { for (const [n, position] of [[1, 1360], [2, 3485], [3, 7471]]) await apiPost('/api/podcasts/bookmark', { id: String(n).repeat(32), episode: playerState.track.id, position }); await Bookmarks.read(); });
    const flags = page.locator('.npf-dot');
    await expect(page.locator('.npf-dot[tabindex="0"]')).toHaveCount(1);
    await flags.first().focus();
    await page.keyboard.press('ArrowRight');
    await expect(flags.nth(1)).toBeFocused();
    await expect(page.locator('.npf-dot[tabindex="0"]')).toHaveCount(1);
    await page.keyboard.press('Enter');
    await expect(page.locator('#bookmark-edit')).toContainText('Bookmark at 58:05');
  });

  test('likes of episodes on a slow line: asked once, and no late answer takes a heart away', async ({ page }) => {
    await openTab(page);
    await page.evaluate(() => apiPost('/api/like', { kind: 'episode', id: 100000001062, liked: true }));
    const asked = [];
    await page.route('**/api/podcasts/liked*', async r => { asked.push(r.request().url()); await new Promise(done => setTimeout(done, 2200)); await r.fallback(); });
    const chip = page.locator('#browse-body .filter-chip');
    await chip.click();
    await expect(page.locator('#browse-body .pod-line')).toHaveCount(1);
    await page.waitForTimeout(1500);
    expect(asked).toHaveLength(1);
    await page.unroute('**/api/podcasts/liked*');
    await page.goto('/#podcast/1');
    const row = n => page.locator('#podcast-body .pod-line').nth(n), like = n => row(n).locator('.heart-btn').click();
    await row(3).locator('.heart-btn').click();
    await expect(row(3).locator('.heart-btn')).not.toHaveClass(/liked/);
    await page.locator('#podcast-body .filter-chip').last().click();
    await page.locator('#podcast-body .filter-chip').first().click();
    await expect(row(3).locator('.heart-btn')).not.toHaveClass(/liked/);
    await like(3);
    await expect(row(3).locator('.heart-btn')).toHaveClass(/liked/);
    let late = 0;
    await page.route('**/api/podcasts/1?*', async r => { const old = await page.evaluate(u => fetch(u).then(x => x.text()), '/api/podcasts/1?start=0&old').catch(() => ''); late++; await new Promise(done => setTimeout(done, 900)); return old ? r.fulfill({ contentType: 'application/json', body: old }) : r.fallback(); }, { times: 1 });
    await row(4).locator('.pod-more').click();
    await page.getByRole('menuitem', { name: 'Mark as' }).click();
    await like(5);
    await expect.poll(() => late).toBe(1);
    await page.waitForTimeout(1200);
    await expect(row(5).locator('.heart-btn')).toHaveClass(/liked/);
    await page.evaluate(() => history.back());
    await expect(page.locator('#browse-body .pod-line')).toHaveCount(2);
  });

  test('an episode gets its waveform while it plays', async ({ page }) => {
    await page.addInitScript(() => {  // the server has none yet
      window.noOutline = true;
      const json = Response.prototype.json;
      Response.prototype.json = async function () {
        const o = await json.call(this);
        if (window.noOutline && o?.track?.waveform) o.track.waveform = false;
        return o;
      };
    });
    const asked = [];
    page.on('request', r => { if (/\/1\d{11}\/waveform$/.test(r.url())) asked.push(r.url()); });  // an episode's number
    await openOne(page);
    await page.locator('.pod-line').nth(1).click();
    await expect(page.locator('body')).toHaveClass(/plays-episode/);
    await page.evaluate(() => openNowPlaying());
    await expect(page.locator('#npf-dur')).toHaveText(/^\u2212/);
    await expect(page.locator('#npf-seek')).not.toHaveClass(/wave/);
    expect(asked).toEqual([]);
    await page.waitForTimeout(400);
    const places = () => page.evaluate(() => ['npf-cover', 'npf-title', 'npf-seek', 'npf-dur', 'npf-play', 'np-seek', 'now-playing'].map(id => {
      const r = document.getElementById(id).getBoundingClientRect();
      return [id, Math.round(r.top), Math.round(r.height)];
    }));
    const before = await places();
    // a finger is on the bar: it waits until that lets go
    await page.evaluate(() => { document.getElementById('npf-seek').classList.add('dragging'); window.noOutline = false; });
    await page.evaluate(() => playerCommand('jump', { seconds: 30 }));
    await expect.poll(() => asked.length).toBe(1);
    await page.waitForTimeout(300);
    await expect(page.locator('#npf-seek')).not.toHaveClass(/wave/);
    await page.evaluate(() => document.getElementById('npf-seek').classList.remove('dragging'));
    await expect(page.locator('#npf-seek')).toHaveClass(/wave/);
    expect(await places()).toEqual(before);  // nothing moves when it comes
    await expect(page.locator('#np-seek')).toHaveClass(/wave/);
    expect(asked.length).toBe(1);
    await expect(page.locator('#npf-dur')).toHaveText(/^\u2212/);
    await page.evaluate(() => playerCommand('play', { track_ids: [101] }));
    await expect(page.locator('body')).not.toHaveClass(/plays-episode/);
  });

  for (const chosen of ['cover', 'meters']) {
    test(`an episode gets its meters while it plays, ${chosen} chosen`, async ({ page }) => {
      await page.setViewportSize({ width: 1180, height: 820 });
      await page.addInitScript(mode => {
        localStorage.setItem('wp.npStage', mode);
        window.levels = 'coming';  // the server is at it
        const json = Response.prototype.json;
        Response.prototype.json = async function () {
          const o = await json.call(this);
          if (o?.track?.kind === 'episode') Object.assign(o.track, { meters: window.levels === 'there', meters_coming: window.levels === 'coming' });
          return o;
        };
      }, chosen);
      const asked = [];
      page.on('request', r => { if (/\/1\d{11}\/meters$/.test(r.url())) asked.push(r.url()); });  // an episode's number
      const news = () => page.evaluate(() => playerCommand('jump', { seconds: 30 }));
      await openOne(page);
      const { metersJson } = require('../../demo/fake-data.js');
      await page.route(/\/1\d{11}\/meters$/, r => r.fulfill({ json: metersJson(9060, 3) }));  // as long as the episode
      await page.locator('.pod-line').nth(1).click();
      await expect(page.locator('body')).toHaveClass(/plays-episode/);
      await page.evaluate(() => openNowPlaying());
      await expect(page.locator('#npf-cover')).toBeVisible();
      await page.waitForTimeout(500);
      const places = () => page.evaluate(() => ['npf-cover', 'npf-title', 'npf-seek', 'npf-play', 'npf-fullscreen', 'npf-queue', 'npf-meters'].map(id => {
        const r = document.getElementById(id).getBoundingClientRect();
        return [id, Math.round(r.left), Math.round(r.top), Math.round(r.height)];
      }));
      const before = await places();
      for (const id of ['#npf-meters', '#npf-stage-btn']) await expect(page.locator(id)).toBeHidden();
      expect(before.at(-1)[3] > 0).toBe(chosen === 'cover');  // a place is kept for the small ones only
      expect(asked).toEqual([]);

      await page.mouse.move(5, 812);  // the ground: a press that does nothing
      await page.mouse.down();
      await page.evaluate(() => { window.levels = 'there'; });
      await news();
      await expect.poll(() => asked.length).toBe(1);
      await page.waitForTimeout(300);
      await expect(page.locator('#npf-meters')).toBeHidden();  // not while the button is down
      await page.mouse.up();
      await expect(page.locator('#npf-meters')).toBeVisible();
      await expect(page.locator('#npf-stage-btn')).toBeVisible();
      await page.waitForTimeout(500);
      if (chosen === 'cover') {
        expect(await places()).toEqual(before);  // nothing moves when they come
        await page.locator('#npf-stage-btn').click();
      }
      await expect(page.locator('#np-full')).toHaveClass(/stage-meters/);
      await expect(page.locator('#npf-cover')).toBeHidden();
      await expect.poll(() => page.evaluate(() => Number(document.querySelector('#np-full .npf-meter').dataset.travel))).toBeGreaterThan(0.2);  // the needles are up
      const title = page.locator('#npf-title');  // three lines beside the big meters, the whole of it; a longer one has one line, and slides
      const lines = () => title.evaluate(e => Math.round(e.offsetHeight / parseFloat(getComputedStyle(e).lineHeight)));
      await expect(title).not.toHaveClass(/one-line/);
      expect(await lines()).toBe(3);
      expect(await title.evaluate(e => e.scrollHeight <= e.clientHeight + 4)).toBe(true);
      expect(asked.length).toBe(1);

      await page.evaluate(() => { window.levels = 'never'; });  // the next one has none
      await page.evaluate(() => playerCommand('play', { track_ids: [101] }));
      await expect(page.locator('body')).not.toHaveClass(/plays-episode/);
      await expect(page.locator('#np-full')).toHaveClass(/stage-meters/);
      await page.evaluate(() => { closeNowPlaying(); });
      await page.goto('/#podcast/1');
      await page.locator('.pod-line').nth(2).click();
      await expect(page.locator('body')).toHaveClass(/plays-episode/);
      await page.evaluate(() => openNowPlaying());
      await expect(page.locator('#npf-cover')).toBeVisible();
      for (const id of ['#npf-meters', '#npf-stage-btn']) await expect(page.locator(id)).toBeHidden();
      expect((await places()).at(-1)[3]).toBe(0);
    });
  }

  test('the meters of an episode wait while its notes are read, and for no finger that is gone', async ({ page }) => {
    await page.setViewportSize({ width: 1180, height: 820 });
    await page.addInitScript(() => {
      localStorage.setItem('wp.npStage', 'meters');
      window.levels = 'coming';
      const json = Response.prototype.json;
      Response.prototype.json = async function () {
        const o = await json.call(this);
        if (o?.track?.kind === 'episode') Object.assign(o.track, { meters: window.levels === 'there', meters_coming: window.levels === 'coming' });
        return o;
      };
    });
    const says = async levels => {
      await page.evaluate(l => { window.levels = l; }, levels);
      await page.evaluate(() => playerCommand('jump', { seconds: 30 }));
    };
    const full = page.locator('#np-full');
    await openOne(page);
    await page.locator('.pod-line').nth(1).click();
    await expect(page.locator('body')).toHaveClass(/plays-episode/);
    await page.evaluate(() => openNowPlaying());
    await expect(full).toHaveClass(/meters-kept/);
    await page.locator('#npf-cover').click();
    await expect(page.locator('#npf-art')).toHaveClass(/show-details/);
    await says('there');
    await expect(page.locator('#npf-stage-btn')).toBeVisible();
    await page.waitForTimeout(400);
    await expect(page.locator('#npf-details')).toBeVisible();  // still being read
    await expect(full).not.toHaveClass(/stage-meters/);
    await page.keyboard.press('Escape');
    await expect(full).toHaveClass(/stage-meters/);
    expect(await page.evaluate(() => localStorage.getItem('wp.npStage'))).toBe('meters');

    // a finger whose end nobody saw, then another one
    await says('coming');
    await expect(full).toHaveClass(/meters-kept/);
    await page.evaluate(() => {
      const touch = (type, pointerId) => document.body.dispatchEvent(new PointerEvent(type, { pointerId, pointerType: 'touch', isPrimary: true, bubbles: true }));
      touch('pointerdown', 77);
      touch('pointerdown', 78);
      touch('pointerup', 78);
    });
    await says('there');
    await expect(full).toHaveClass(/stage-meters/);

    // they do not come after all: the place stays while it is looked at, and is gone when the screen opens again
    await says('coming');
    await expect(full).toHaveClass(/meters-kept/);
    await says('never');
    await page.waitForTimeout(300);
    await expect(full).toHaveClass(/meters-kept/);
    await page.evaluate(() => closeNowPlaying());
    await expect(full).toBeHidden();
    await page.evaluate(() => openNowPlaying());
    await expect(full).toHaveClass(/meters-none/);
  });

  test('titles without what they all begin with, the whole one on its details', async ({ page }) => {
    await openOne(page, 3);
    await expect(page.locator('.pod-title')).toHaveText(['The last pilot boat', 'Who paints the buoys?', 'Fog, explained by a fog horn', 'Ice in the locks', 'Rope, and when to trust it']);
    await page.locator('.pod-line').first().click();
    await expect(page.locator('#np-title')).toHaveText('The last pilot boat');
    await expect(page.locator('#np-artist')).toHaveText('The Harbour Hour');
    await page.evaluate(() => openNowPlaying());
    await expect(page.locator('#npf-title')).toHaveText('The last pilot boat');
    await expect(page.locator('#npf-d-title')).toHaveText('The Harbour Hour - The last pilot boat');
  });

  test('an episode between songs: in a playlist and in Up next', async ({ page }) => {
    await openOne(page, 1);
    const menu = async (n, name) => {
      await page.locator('#podcast-lines .pod-more').nth(n).click();
      if (name === 'Play next') await expect(page.locator('[role=menu]').getByRole('menuitem')).toHaveText(['Play next', 'Add to queue', 'Add to a playlist', 'Liked', 'Play from the start', 'Mark as played', 'About this episode'].map(w => (w === 'Liked' ? /^Liked?$/ : w)));
      await page.getByRole('menuitem', { name, exact: true }).click();
    };
    await menu(1, 'Add to a playlist');
    await expect(page.locator('#playlist-add-sub')).toHaveText('Night Drive 211: Rain on the tunnel roof · Night Drive');
    await page.locator('#playlist-add-list [data-playlist="fake-playlist-0002"]').click();
    await expect(page.locator('#toast-container')).toContainText('Added to For the train');
    // one of a podcast that is left afterwards, and one played already
    await page.evaluate(async () => {
      const post = (path, body) => fetch(path, { method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json' }), body: JSON.stringify(body) }).then(r => r.json());
      const first = id => fetch(`/api/podcasts/${id}`).then(r => r.json()).then(p => p.items[0].id);
      const p = await post('/api/playlists/fake-playlist-0002/add', { track_ids: [await first(3), await first(4), 804] });
      await post('/api/playlists/fake-playlist-0002/move', { items: [p.added[1]], after: 1 });
      await post('/api/podcasts/3/remove', {});
    });
    await page.goto('/#library/playlists');
    const card = page.locator('.browse-card[data-playlist="fake-playlist-0002"]');
    await expect(card).toContainText('4 tracks, 3 episodes');
    await card.click();
    const lines = page.locator('#playlist-lines .pl-line'), begun = lines.filter({ hasText: 'Rain on the tunnel roof' }), left = lines.filter({ hasText: 'The last pilot boat' });
    await expect(page.locator('#playlist-facts')).toContainText('4 tracks, 3 episodes');
    await expect(begun.locator('.pl-title')).toHaveText('Rain on the tunnel roof');
    await expect(left.locator('.pl-title')).toHaveText('The last pilot boat');
    await expect(begun).toContainText(/Night Drive · [A-Z][a-z]+ \d+(, \d{4})? · 1 h 12 left/);
    // on a phone the line below says how far it is, and the podcast's name has the place
    const narrow = page.viewportSize().width < 640;
    expect(await begun.locator('.pod-left').evaluate(e => e.offsetWidth)).toBeLessThan(narrow ? 2 : 200);
    if (narrow) expect(await begun.locator('.pod-from').evaluate(e => e.scrollWidth <= e.clientWidth)).toBe(true);
    await expect(begun.locator('.wx-link')).toHaveAttribute('href', '#podcast/1');
    await expect(begun).toContainText('2 h 31');
    await expect(begun.locator('.pod-bar')).toBeVisible();
    await expect(left).toHaveClass(/gone/);
    await expect(left).toContainText('You no longer follow its podcast');
    await expect(page.locator('.pl-gone')).toHaveCount(0);  // it may come back: "Remove them" is for files that are gone
    expect(new Set(await lines.evaluateAll(ls => ls.slice(0, -1).map(l => l.offsetHeight))).size).toBe(1);  // a dragged line counts on it
    await page.evaluate(() => Toasts.clear());
    await page.mouse.move(0, 0);
    await page.evaluate(() => window.scrollTo(0, document.body.scrollHeight));
    await expect(page).toHaveScreenshot('playlist-episodes.png');
    await left.locator('.pl-title').click();
    expect(await page.evaluate(() => fetch('/api/player', { headers: waxHeaders() }).then(r => r.json()).then(s => s.track?.kind || ''))).toBe('');

    // the line that plays
    await begun.locator('.pl-title').click();
    await expect(begun).toHaveClass(/current/);
    await expect(page.locator('#np-title')).toHaveText('Night Drive 211: Rain on the tunnel roof');
    await lines.first().locator('.pl-title').click();
    await expect(lines.first()).toHaveClass(/current/);
    await expect(begun).not.toHaveClass(/current/);
    await page.evaluate(() => openQueue());
    const row = page.locator('#queue-list .queue-row').filter({ hasText: 'Rain on the tunnel roof' });
    await expect(row).toContainText(/Night Drive · [A-Z][a-z]+ \d+(, \d{4})? · 1 h \d\d left/);
    await expect(row).toContainText('2 h 31');
    await expect(row.locator('.pod-bar')).toBeVisible();
    await expect(page.locator('#queue-list .queue-row')).toHaveCount(6);  // the one that was left is not among them
    await expect(page.locator('#queue-list .queue-row').filter({ hasText: 'Songs our neighbours' })).not.toHaveClass(/played/);
    await expect(page.locator('#queue-drawer')).toHaveScreenshot('queue-episodes.png');
    // heard to its end on another page meanwhile: Up next and the playlist say so
    await page.evaluate(async () => {
      const id = Number(playerState.track.id && document.querySelector('.pl-line [href="#podcast/1"]').closest('.pl-line').dataset.trackId);
      await fetch(`/api/podcasts/episodes/${id}`, { method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json' }), body: JSON.stringify({ played: true }) });
      queuePlacesChanged();
      Playlists.placesChanged();
    });
    await expect(row.locator('.pod-bar')).toHaveCount(0);
    await expect(begun.locator('.pod-bar')).toHaveCount(0);
    await page.locator('#queue-more').click();
    await page.getByRole('menuitem', { name: 'Save as a playlist' }).click();
    await expect(page.locator('#playlist-name-sub')).toContainText('4 tracks, 2 episodes');
    await page.keyboard.press('Escape');

    // podcasts are turned off elsewhere: the page that is open says so
    await page.evaluate(() => closeQueue());
    for (const on of [true, false]) {  // liked, and not any more, on another screen: the line says so
      await page.evaluate(on => showLike('episode', Number(document.querySelector('.pl-line [href="#podcast/1"]').closest('.pl-line').dataset.trackId), on), on);
      await expect(begun.locator('.heart-btn')).toHaveAttribute('aria-pressed', String(on));
    }
    await begun.locator('.heart-btn').click();
    await expect(begun.locator('.heart-btn')).toHaveClass(/liked/);
    const now = await page.evaluate(() => fetch('/api/playlists/fake-playlist-0002', { headers: waxHeaders() }).then(r => r.json()));
    const off = { ...now, items: now.items.map(i => (i.kind ? { ...i, can_play: false, why: 'left', position: 0, liked: false, art_hash: '' } : i)) };
    await page.route('**/api/playlists/fake-playlist-0002*', r => r.fulfill({ json: off }));
    await page.evaluate(() => Podcasts.here(false));
    await expect(lines.filter({ hasText: 'Podcasts are turned off' })).toHaveCount(3);
    await page.evaluate(() => Podcasts.here(true));  // the same answer, for another reason
    await expect(lines.filter({ hasText: 'You no longer follow its podcast' })).toHaveCount(3);
  });

  test('a long name of a podcast gives way, the date and the time stay', async ({ page }) => {
    await openTab(page);
    const seen = await page.evaluate(() => {
      const box = document.body.appendChild(document.createElement('div'));
      box.style.width = '358px';
      const e = { id: 1, title: 'A walk', published: 1700000000, duration: 7200, position: 3600, played: false };
      box.innerHTML = Podcasts.lineHtml(e, 'A podcast with a name that is far too long for a phone');
      const at = s => box.querySelector(s), row = at('.pod-says').getBoundingClientRect(), name = at('.pod-from');
      const inside = () => at('.pod-when').getBoundingClientRect().right <= at('.pod-says').getBoundingClientRect().right + 1;
      const said = { inside: inside(), cut: name.scrollWidth > name.clientWidth, words: at('.pod-when').textContent, lines: row.height < 30 };
      box.innerHTML = Podcasts.lineHtml({ ...e, published: 0 }, 'Short');
      said.undated = at('.pod-says').textContent.trim();
      box.style.width = '272px';
      box.innerHTML = Podcasts.lineHtml(e, 'A podcast');
      said.narrow = inside();
      box.remove();
      return said;
    });
    expect(seen).toEqual({ inside: true, cut: true, words: ' · Nov 14, 2023 · 1 h left', lines: true, undated: 'Short · 1 h left', narrow: true });
  });

  /** Bookmarks of this person, the first one given made last: [podcast, episode from its newest on, seconds, color, text]. */
  const marked = (page, list) => page.evaluate(async all => {
    for (const [podcast, n, position, color, comment] of all.reverse()) {
      const { items } = await apiGet(`/api/podcasts/${podcast}?start=0`), id = [...crypto.getRandomValues(new Uint8Array(16))].map(b => b.toString(16).padStart(2, '0')).join('');
      const r = await Podcasts.post('bookmark', { id, episode: items[n].id, position, color, comment });
      if (!r) throw new Error('not saved');
    }
    YourBookmarks.changed();
  }, list);
  const MARKS = [[1, 1, 3486, 'yellow', 'The song from the harbour'], [2, 0, 750, 'green', 'Ask Ida about this book'], [3, 1, 3850, '', 'The ferry that never came'], [1, 3, 1360, 'blue', ''], [2, 1, 1905, 'pink', 'Recipe for the soup']];

  test('your bookmarks: the last three, all of them, played, changed and removed', async ({ page }) => {
    await openTab(page, { can: ['bookmarks_all'] });
    const names = page.locator('#browse-body .mark-name'), pill = page.locator('.pod-which-tab .filter-chip', { hasText: 'Bookmarks' });
    await expect(pill).toHaveCount(0);  // none yet
    await marked(page, MARKS);
    await expect(names).toHaveText(['The song from the harbour', 'Ask Ida about this book', 'The ferry that never came']);
    await expect(page.locator('.mark-says').first()).toHaveText(/^58:06 · Night Drive 211: Rain/);
    await expect(page.locator('#browse-body .pod-heading')).toHaveText(['Go on', 'Your podcasts', 'Your bookmarks']);
    await page.mouse.move(0, 0);
    await page.locator('.mark-section').scrollIntoViewIfNeeded();
    await expect(page.locator('.mark-section')).toHaveScreenshot('bookmarks-last.png');
    await page.locator('.mark-section .btn-ghost-new').click();
    await expect(pill).toHaveAttribute('aria-pressed', 'true');
    await expect(page.locator('#browse-body .pod-heading')).toHaveText('Your bookmarks 5');
    await expect(names).toHaveText(['The song from the harbour', 'Ask Ida about this book', 'The ferry that never came', /^Night Drive 209/, 'Recipe for the soup']);
    await expect(page.locator('.mark-says').nth(3)).toHaveText('22:40 · Night Drive');  // no text: the episode is the title, its podcast below
    await page.mouse.move(0, 0);
    await page.waitForLoadState('networkidle');
    await expect(page).toHaveScreenshot('bookmarks-all.png');
    // the button plays from there, in another episode than the one that plays
    const sent = page.waitForRequest(r => r.url().endsWith('/api/player/play'));
    await page.locator('.mark-line .mark-play').nth(1).click();
    expect((await sent).postDataJSON().at).toBe(750);
    await expect(page.locator('#bookmark-edit')).toBeHidden();
    // the line opens it
    await names.nth(3).click();
    await expect(page.locator('#bookmark-title')).toHaveText('Bookmark at 22:40');
    await page.locator('#bookmark-text').fill('The petrol station');
    await page.locator('#bookmark-save').click();
    await expect(names.nth(3)).toHaveText('The petrol station');
    await names.nth(0).click();
    await page.locator('#bookmark-edit .mark-remove').click();
    await expect(names).toHaveCount(4);
    await expect(page.locator('#browse-body .pod-count')).toHaveText('4');
    await expect.poll(() => page.evaluate(() => document.activeElement.closest('.mark-line')?.querySelector('.mark-name').textContent)).toBe('Ask Ida about this book');  // the one that took its place
    await page.locator('#toast-container').getByRole('button', { name: 'Undo' }).click();
    await expect(names).toHaveCount(5);
    // the search looks at texts, episodes and podcasts; Liked and Bookmarks take turns
    await page.locator('#filter-input').fill('petrol');
    await expect(names).toHaveText(['The petrol station']);
    await page.locator('#filter-input').fill('nothing like it');
    await expect(page.locator('#browse-body')).toContainText('Nothing matches.');
    await page.locator('#filter-input').fill('');
    await page.locator('.pod-which-tab .filter-chip', { hasText: 'Liked' }).click();
    await expect(pill).toHaveAttribute('aria-pressed', 'false');
    await expect(page.locator('#browse-body .pod-heading')).toHaveText('Liked episodes');
    await pill.click();
    await expect(page.locator('#browse-body .pod-heading')).toHaveText('Your bookmarks 5');
    await pill.click();
    await expect(page.locator('#browse-body [data-podcast]').first()).toBeVisible();
  });

  test('your bookmarks: an episode that is gone, more than one page, a text that is no HTML', async ({ page }) => {
    await openTab(page, { can: ['bookmarks_all'] });
    const item = { id: 100000001001, podcast: 1, title: 'Night Drive 1', short_title: 'Night Drive 1', podcast_title: 'Night Drive', art_hash: '', gone: false };
    const mark = n => ({ id: String(n).padStart(32, '0'), episode: item.id, position: 60 * n, color: '', comment: n === 1 ? '<b>1</b>' : '', added: 1000 - n, item: { ...item, gone: n === 2 } });
    const asked = [];
    await page.route('**/api/podcasts/bookmarks?*', r => {
      const start = Number(new URL(r.request().url()).searchParams.get('start')), next = start ? start - 1 : 0;  // another device made one meanwhile
      asked.push(start);
      return r.fulfill({ json: { total: 120, more: next + 50 < 120, items: Array.from({ length: Math.min(50, 120 - next) }, (_, i) => mark(next + i + 1)) } });
    });
    await page.evaluate(() => YourBookmarks.changed());
    await page.locator('.pod-which-tab .filter-chip', { hasText: 'Bookmarks' }).click();
    const lines = page.locator('.mark-line');
    await expect(lines.first().locator('.mark-name')).toHaveText('<b>1</b>');
    await expect(lines.nth(1)).toHaveClass(/gone/);
    await expect(lines.nth(1)).toContainText('No longer available');
    await expect(lines.nth(1).locator('.mark-play')).toHaveCount(0);
    await lines.nth(1).click();
    await expect(page.locator('#bookmark-title')).toBeVisible();
    await expect(page.locator('#bookmark-play')).toBeHidden();
    await page.keyboard.press('Escape');
    await expect(page.locator('#bookmark-edit')).toBeHidden();
    await expect(lines).toHaveCount(50);
    await lines.last().scrollIntoViewIfNeeded();
    await expect(lines).toHaveCount(99);  // not the one that came twice
    await lines.last().scrollIntoViewIfNeeded();
    await expect(lines).toHaveCount(120);
    expect(await lines.evaluateAll(all => new Set(all.map(l => l.dataset.mark)).size)).toBe(120);
  });

  /** So many bookmarks as the server would answer them, 50 at a time; `state`: { total, slow (ms), fails, gone, asked }. */
  const manyMarks = (page, state) => page.route('**/api/podcasts/bookmarks?*', async r => {
    const start = Number(new URL(r.request().url()).searchParams.get('start'));
    state.asked.push(start);
    if (state.slow) await new Promise(done => setTimeout(done, state.slow));
    if (state.fails) return r.abort();
    const mark = n => ({ id: String(n).padStart(32, '0'), episode: 100000001001, position: 60 * n, color: '', comment: `Mark ${n}`, added: 9000 - n,
      item: { id: 100000001001, podcast: 1, title: 'Night Drive 1', short_title: 'Night Drive 1', podcast_title: 'Night Drive', art_hash: '', gone: n === state.gone } });
    return r.fulfill({ json: { total: state.total, more: start + 50 < state.total, items: Array.from({ length: Math.max(0, Math.min(50, state.total - start)) }, (_, i) => mark(start + i + 1)) } });
  });
  const allMarks = async (page, state) => {
    await openTab(page, { can: ['bookmarks_all'] });
    await manyMarks(page, state);
    await page.evaluate(() => YourBookmarks.changed());
    await page.locator('.pod-which-tab .filter-chip', { hasText: 'Bookmarks' }).click();
    await expect(page.locator('#browse-body .pod-count')).toBeVisible();
  };

  test('your bookmarks: the focus stays on its line while more come, and a search reads to the end', async ({ page }) => {
    const state = { total: 230, slow: 150, asked: [] }, lines = page.locator('.mark-line');
    await allMarks(page, state);
    await expect(lines).toHaveCount(50);
    await lines.nth(44).locator('.mark-name').focus();
    await lines.last().scrollIntoViewIfNeeded();
    await expect.poll(() => lines.count()).toBeGreaterThan(50);
    expect(await page.evaluate(() => document.activeElement.closest('.mark-line')?.querySelector('.mark-name').textContent)).toBe('Mark 45');
    // typed for longer than the two seconds after which the list is read anew
    await page.locator('#filter-input').pressSequentially('mark 229', { delay: 320 });
    await expect(lines).toHaveCount(1);
    await expect(lines).toContainText('Mark 229');
    await page.waitForTimeout(700);
    const asked = state.asked.length;
    await page.waitForTimeout(700);
    expect(state.asked.length, 'it has come to rest').toBe(asked);
    expect(asked).toBeLessThan(20);
  });

  test('your bookmarks: a server away for a moment closes nothing, and the next page is tried again by hand', async ({ page }) => {
    const state = { total: 120, asked: [] }, lines = page.locator('.mark-line');
    await allMarks(page, state);
    await page.route('**/api/hello', r => r.abort());
    state.fails = true;
    await page.evaluate(async () => { Hello.forget(); await YourBookmarks.load(); await YourBookmarks.load(); });
    await expect(lines).toHaveCount(50);
    await lines.last().scrollIntoViewIfNeeded();
    const again = page.locator('#browse-body').getByRole('button', { name: /again/i });
    await expect(again).toBeVisible();
    const asked = state.asked.length;
    await page.waitForTimeout(500);
    expect(state.asked.length).toBe(asked);
    state.fails = false;
    await page.unroute('**/api/hello');
    await again.click();
    await expect.poll(() => lines.count()).toBeGreaterThan(50);
  });

  test('your bookmarks: Undo brings back one of an episode that is gone', async ({ page }) => {
    await allMarks(page, { total: 3, gone: 2, asked: [] });
    const sent = [];
    await page.route('**/api/podcasts/bookmark', r => { sent.push(r.request().postDataJSON()); return r.fulfill({ json: { ...sent.at(-1) } }); });
    await page.locator('.mark-line').nth(1).click();
    await page.locator('#bookmark-edit .mark-remove').click();
    await page.locator('#toast-container').getByRole('button', { name: 'Undo' }).click();
    await expect.poll(() => sent.length).toBe(2);
    expect(sent[0].gone).toBe(true);
    expect(sent[1]).toEqual({ id: expect.stringMatching(/^[0-9a-f]{32}$/), episode: 100000001001, position: 120, color: '', comment: 'Mark 2', podcast: 1, title: 'Night Drive 1' });  // not `gone`: that takes it away
  });

  test('a server without the answer for all bookmarks: nothing of it, and it is not asked', async ({ page }) => {
    const asked = [];
    page.on('request', r => { if (r.url().includes('/api/podcasts/bookmarks')) asked.push(r.url()); });
    await openTab(page);
    await marked(page, MARKS);
    await page.evaluate(() => YourBookmarks.load());
    await expect(page.locator('.mark-section, .mark-line')).toHaveCount(0);
    await expect(page.locator('.pod-which-tab .filter-chip')).toHaveCount(1);
    expect(asked).toEqual([]);
  });

  test('no longer followed, and back', async ({ page }) => {
    await openOne(page, 3);
    await page.locator('#podcast-body [aria-haspopup]').first().click();
    await page.getByRole('menuitem', { name: 'Stop following' }).click();
    await expect(page).toHaveURL(/#library\/podcasts$/);
    await expect(page.locator('[data-podcast]')).toHaveCount(3);
    await page.locator('#toast-container').getByRole('button', { name: 'Undo' }).click();
    await expect(page.locator('[data-podcast]')).toHaveCount(4);
  });
});

test.describe('radio', () => {
  const openTab = async page => {
    await page.goto('about:blank');
    await mockApi(page, { live: 'podcasts' });
    await page.goto('/#library');
    await expect(page.locator('#library-grid > *').first()).toBeVisible();
    await expect(page.locator('#browse-tabs [data-mode="radio"]')).toBeHidden();  // off at first
    await page.evaluate(async () => { await apiPost('/api/settings/radio', { on: true }); await pollStatus(); });
    await page.locator('#browse-tabs [data-mode="radio"]').click();
    await expect(page.locator('.rad-card')).toHaveCount(4);
  };
  const card = (page, name) => page.locator('.rad-card', { hasText: name });

  test('the tab: a tile plays its station and stops it, and one is removed', async ({ page }) => {
    await openTab(page);
    await expect(page.locator('.rad-name')).toHaveText(['Kettle Wave', 'Morning Ferry', 'Night Tower', 'Radio Example']);
    await expect(page.locator('.rad-says')).toHaveText(['AAC 192 kbit/s', 'Plays at home only', 'MP3 128 kbit/s', 'AAC 192 kbit/s']);
    await card(page, 'Radio Example').click();
    await expect(card(page, 'Radio Example').locator('.rad-says')).toHaveText('Live');
    await expect(card(page, 'Radio Example').locator('.rad-name')).toHaveAccessibleName('Radio Example, Live');
    await expect(card(page, 'Radio Example').locator('.rad-name')).toHaveAttribute('aria-current', 'true');
    expect(await page.evaluate(() => [playerState.playing, playerState.external, playerState.station.name])).toEqual([true, true, 'Radio Example']);
    await page.mouse.move(0, 0);
    await expect(page).toHaveScreenshot('radio-tab.png');
    await page.evaluate(() => WaxDesign.apply('silver-hifi'));
    await expect(page).toHaveScreenshot('radio-tab-silver.png');
    await page.evaluate(() => WaxDesign.apply('black-hifi'));
    await card(page, 'Night Tower').locator('.rad-name').press('Enter');
    await expect(card(page, 'Night Tower').locator('.rad-says')).toHaveText('Live');
    await expect(card(page, 'Radio Example').locator('.rad-says')).toHaveText('AAC 192 kbit/s');
    await card(page, 'Night Tower').click();
    await expect(card(page, 'Night Tower').locator('.rad-says')).toHaveText('MP3 128 kbit/s');
    expect(await page.evaluate(() => playerState.playing)).toBe(false);

    await card(page, 'Kettle Wave').getByRole('button', { name: 'More for Kettle Wave' }).click();
    await expect(page.getByRole('menuitem')).toHaveText(['Edit', 'Remove']);
    await page.getByRole('menuitem', { name: 'Remove' }).click();
    await expect(page.locator('#playlist-ask')).toContainText('Remove Kettle Wave?');
    await expect(page.locator('#playlist-ask')).toContainText('You can add it again with its address.');
    await page.locator('#playlist-ask-yes').click();
    await expect(page.locator('.rad-card')).toHaveCount(3);
    await page.locator('#filter-input').fill('tower');
    await expect(page.locator('.rad-card')).toHaveCount(1);
    await page.locator('#filter-input').fill('');

    await page.evaluate(async () => { await apiPost('/api/settings/radio', { on: false }); await pollStatus(); });  // turned off elsewhere
    await expect(page.locator('#browse-tabs [data-mode="radio"]')).toBeHidden();
    await expect(page).toHaveURL(/#library$/);
  });

  test('a station is added by its address, and edited', async ({ page }) => {
    await openTab(page);
    const form = page.locator('#radio-form'), yes = page.locator('#radio-yes'), address = page.locator('#radio-address');
    await page.getByRole('button', { name: 'Add a station' }).locator('visible=true').click();
    await expect(address).toBeFocused();
    await expect(form).toContainText('The station sees the internet address of your home or phone.');
    await expect(page.locator('#radio-more')).toBeHidden();
    await address.fill('https://radio.example/news');
    await expect(page.locator('#radio-found')).toHaveText('This is a web page, not a stream. Look for the address of the stream on it.');
    await expect(yes).toHaveText('Try again');
    await expect(page).toHaveScreenshot('radio-wrong.png');
    await address.fill('https://radio.example/live.aac');
    await expect(page.locator('#radio-found')).toHaveText('It plays: AAC 192 kbit/s');
    await expect(page.locator('#radio-name')).toHaveValue('Radio Example');
    await expect(page).toHaveScreenshot('radio-add.png');
    await page.locator('#radio-name').fill('Harbour Radio');
    await expect(page.locator('#radio-picture .rad-letter')).toHaveText('H');
    await yes.click();
    await expect(form).toBeHidden();
    await expect(page.locator('.rad-name')).toHaveText(['Harbour Radio', 'Kettle Wave', 'Morning Ferry', 'Night Tower', 'Radio Example']);

    await card(page, 'Harbour Radio').getByRole('button', { name: 'More for Harbour Radio' }).click();
    await page.getByRole('menuitem', { name: 'Edit' }).click();
    await expect(address).toHaveValue('https://radio.example/live.aac');
    await expect(yes).toHaveText('Save');
    await page.locator('#radio-name').fill('<b>Harbour</b>');  // a name is words, never HTML
    await yes.click();
    await expect(page.locator('.rad-name').first()).toHaveText('<b>Harbour</b>');
    await card(page, '<b>Harbour</b>').getByRole('button', { name: 'More' }).click();
    await page.getByRole('menuitem', { name: 'Edit' }).click();
    await address.fill('https://radio.example/kettle-wave.aac');
    await expect(page.locator('#radio-found')).toHaveText('You have this station already');
  });
});

test.describe('playlists', () => {
  const titles = page => page.locator('#playlist-lines .pl-title').allInnerTexts();
  const openTab = async (page, opts = {}) => {
    await openLibrary(page, { live: true, ...opts });
    await page.locator('#browse-tabs [data-mode="playlists"]').click();
    await expect(page.locator('#browse-body [data-playlist]').first()).toBeVisible();
  };
  const openOne = async (page, id = 'fake-playlist-0001') => {
    await openLibrary(page, { live: true });
    await page.goto(`/#playlist/${id}`);
    await expect(page.locator('#playlist-body h3').first()).toBeVisible();
    await page.waitForLoadState('networkidle');
  };
  const told = page => page.locator('#toast-container .app-toast');

  test('the tab: a new one first, the search, the order, and Back from a playlist', async ({ page }) => {
    await openTab(page);
    const cards = page.locator('#browse-body .browse-card h3');
    await expect(cards).toHaveText(['New playlist', 'Sunday morning', 'For the train', 'To listen to again']);
    await expect(page.locator('#filter-input')).toHaveAttribute('placeholder', 'Search playlists…');
    await page.mouse.move(0, 0);
    await expect(page).toHaveScreenshot('playlists.png');
    await page.locator('#sort-select').selectOption('name');
    await expect(cards).toHaveText(['New playlist', 'For the train', 'Sunday morning', 'To listen to again']);
    await page.locator('#filter-input').fill('MORN');
    await expect(cards).toHaveText(['Sunday morning']);
    await page.locator('#filter-input').fill('');
    await cards.nth(2).click();
    await expect(page).toHaveURL(/#playlist\/fake-playlist-0001$/);
    await page.locator('#playlist-body .album-back').click();
    await expect(page).toHaveURL(/#library\/playlists$/);
    await expect(cards.first()).toBeVisible();
  });

  test('on a phone the chosen tab comes into view, and the names fade where more follow', async ({ page }) => {
    test.skip(isDesktop(page));
    await openLibrary(page, { live: true });
    const tabs = page.locator('#browse-tabs');
    await expect(tabs).toHaveAttribute('data-after', '');
    await expect(tabs).not.toHaveAttribute('data-before', '');
    await page.goto('/#album/1');
    await expect(page.locator('#detail-body .track-row').first()).toBeVisible();
    await page.goto('/#library/tracks');  // from another page: it could not be measured there
    await expect(page.locator('#browse-tabs [data-mode="tracks"]')).toBeInViewport({ ratio: 0.99 });
    await expect(tabs).toHaveAttribute('data-before', '');
    await expect(tabs).not.toHaveAttribute('data-after', '');
  });

  test('no playlists yet, then the first one', async ({ page }) => {
    await openLibrary(page, { live: true });
    await page.evaluate(async () => {
      for (const p of (await apiGet('/api/playlists')).playlists) await apiPost(`/api/playlists/${p.id}/delete`);
    });
    await page.locator('#browse-tabs [data-mode="playlists"]').click();
    await expect(page.locator('#browse-body')).toContainText('No playlists yet');
    await expect(page.locator('.pl-deleted')).toContainText('4');
    await page.locator('#browse-body .btn-primary-new').click();
    const field = page.locator('#playlist-name-field'), save = page.locator('#playlist-name-save');
    await expect(field).toBeFocused();
    await expect(save).toBeDisabled();
    await field.fill('   ');
    await expect(save).toBeDisabled();
    await field.fill('Rain <img src=x onerror="window.bad=1"> & "roof"');
    await page.keyboard.press('Enter');
    await expect(page.locator('#playlist-body h3').first()).toHaveText('Rain <img src=x onerror="window.bad=1"> & "roof"');  // text, never a part of the page
    await expect(page.locator('#playlist-body')).toContainText('Nothing in it yet.');
    await expect(page.locator('#playlist-body .btn-compact')).toHaveCount(2);  // Rename and Delete: there is nothing to play
    expect(await page.evaluate(() => window.bad)).toBeUndefined();
  });

  test('its page: what plays from where, the line whose file is gone, a cross with a way back', async ({ page }) => {
    await openOne(page);
    await expect(page.locator('#playlist-body')).toContainText('1 track is no longer in the library. It is skipped.');
    await page.mouse.move(0, 0);
    await expect(page).toHaveScreenshot('playlist.png', { fullPage: true });
    const before = await titles(page);
    const rows = page.locator('.pl-line');
    const played = [];
    page.on('request', r => { if (r.url().endsWith('/api/player/play')) played.push(r.postDataJSON()); });
    await rows.nth(5).locator('.pl-title').click();  // gone: nothing plays
    await rows.nth(2).locator('.pl-title').click();
    await expect.poll(() => played).toEqual([{ playlist: 'fake-playlist-0001', item: 3 }]);
    await page.locator('#playlist-body [aria-label="Shuffle"]').click();
    await expect.poll(() => played.length).toBe(2);
    expect(played[1]).toEqual({ playlist: 'fake-playlist-0001', shuffle: true });
    await rows.nth(1).locator('.pl-out').click();
    await expect(rows).toHaveCount(before.length - 1);
    await expect(told(page).last()).toContainText('Removed Paper Boats');
    await page.locator('.toast-do').click();
    await expect.poll(() => titles(page)).toEqual(before);  // where it was
    await page.locator('.pl-gone button').click();
    await expect(page.locator('.pl-gone')).toHaveCount(0);
    await expect(rows).toHaveCount(before.length - 1);
  });

  test('a line is moved by its handle, with the mouse and with the arrow keys', async ({ page }) => {
    await openOne(page);
    const before = await titles(page);
    const moved = [];
    page.on('request', r => { if (r.url().endsWith('/move')) moved.push(r.postDataJSON()); });
    const handle = page.locator('.pl-handle').nth(1);
    await page.evaluate(() => document.querySelectorAll('.pl-line')[2].scrollIntoView({ block: 'center' }));  // far from where the page scrolls along
    const from = await handle.boundingBox(), to = await page.locator('.pl-handle').nth(3).boundingBox();
    await page.mouse.move(from.x + 8, from.y + 20);
    await page.mouse.down();
    await page.mouse.move(to.x + 8, (from.y + to.y) / 2 + 20, { steps: 4 });
    await page.mouse.move(to.x + 8, to.y + 20, { steps: 4 });
    await expect(page.locator('.pl-line.dragged .pl-title')).toHaveText(before[1]);
    await page.mouse.up();
    const after = [before[0], before[2], before[3], before[1], ...before.slice(4)];
    await expect.poll(() => titles(page)).toEqual(after);
    expect(moved).toEqual([{ items: [2], after: 4 }]);  // which line, behind which one
    await page.locator('.pl-handle').nth(3).focus();
    await page.keyboard.press('ArrowUp');
    await expect.poll(() => titles(page)).toEqual([before[0], before[2], before[1], ...before.slice(3)]);
    await expect(page.locator('.pl-line').nth(2).locator('.pl-handle')).toBeFocused();
    await expect(page.locator('#playlist-say')).toHaveText(`${before[1]}: 3 of ${before.length}`);
    await page.keyboard.press('ArrowUp');
    await page.keyboard.press('ArrowUp');
    await page.keyboard.press('ArrowUp');  // the first place already
    await expect.poll(() => titles(page)).toEqual([before[1], before[0], ...before.slice(2)]);
    await expect.poll(() => page.evaluate(async () => (await apiGet('/api/playlists/fake-playlist-0001')).items.map(i => i.title))).toEqual([before[1], before[0], ...before.slice(2)]);
    await page.reload();  // as the server has it
    await expect.poll(() => titles(page)).toEqual([before[1], before[0], ...before.slice(2)]);
  });

  test('a line is moved without dragging: a tap on its handle opens Move up and Move down', async ({ page }) => {
    await openOne(page);
    const before = await titles(page), item = name => page.getByRole('menuitem', { name }), handle = n => page.locator('.pl-line').nth(n).locator('.pl-handle');
    await expect(handle(1)).toHaveAccessibleName(`Move ${before[1]}`);
    await handle(1).evaluate(el => el.scrollIntoView({ block: 'center' }));
    const size = await handle(1).evaluate(el => {  // what a finger hits, though less is seen
      const box = el.getBoundingClientRect(), x = box.left + box.width / 2, y = box.top + box.height / 2, mine = (x, y) => document.elementFromPoint(x, y)?.closest('.pl-handle') === el;
      const far = (dx, dy) => { let n = 0; while (n < 60 && mine(x + dx * (n + 1), y + dy * (n + 1))) n++; return n; };
      return [far(-1, 0) + far(1, 0) + 1, far(0, -1) + far(0, 1) + 1];
    });
    expect(Math.min(...size)).toBeGreaterThanOrEqual(43);  // 44, read in whole pixels
    await handle(1).click();
    await expect(page.locator('.pop-head-name')).toHaveText(before[1].split(/\s+\/\s+/).join('\n'));
    await item('Move down').click();
    await item('Move down').click();  // the menu stays, and goes along
    await expect.poll(() => titles(page)).toEqual([before[0], before[2], before[3], before[1], ...before.slice(4)]);
    await expect(page.locator('#playlist-say')).toHaveText(`${before[1]}: 4 of ${before.length}`);
    await expect(handle(3)).toHaveAttribute('aria-expanded', 'true');
    const known = () => page.evaluate(async () => (await apiGet('/api/playlists/fake-playlist-0001')).items.map(i => i.title));
    await expect.poll(known).toEqual([before[0], before[2], before[3], before[1], ...before.slice(4)]);
    await page.keyboard.press('Escape');
    await expect(page.locator('.pop-menu')).toHaveCount(0);
    await expect(handle(3)).toBeFocused();
    await handle(0).press('Enter');
    await expect(item('Move up')).toHaveAttribute('aria-disabled', 'true');
    await item('Move up').press('Enter');  // at the end: it stays, and says where it is
    await expect(page.locator('#playlist-say')).toHaveText(`${before[0]}: 1 of ${before.length}`);
    await expect(item('Move up')).toBeFocused();
    await page.keyboard.press('Escape');
    // a drag that ends where it began opens no menu
    await page.evaluate(() => document.querySelectorAll('.pl-line')[2].scrollIntoView({ block: 'center' }));
    const b = await handle(2).boundingBox();
    await page.mouse.move(b.x + 8, b.y + 20);
    await page.mouse.down();
    await page.mouse.move(b.x + 8, b.y + 34, { steps: 3 });
    await page.mouse.move(b.x + 8, b.y + 20, { steps: 3 });
    await page.mouse.up();
    await page.waitForTimeout(100);
    await expect(page.locator('.pop-menu')).toHaveCount(0);
    // the playlist is read again while the menu is open, and says something else: the menu still moves its line
    const now = await titles(page);
    await handle(1).click();
    await page.evaluate(() => { const real = apiGet; window.apiGet = apiGet = async path => { const got = await real(path); if (got.items) got.items[0].liked = !got.items[0].liked; return got; }; });
    await item('Move down').click();
    await expect.poll(() => titles(page)).toEqual([now[0], now[2], now[1], ...now.slice(3)]);
    await page.waitForTimeout(300);
    await item('Move down').click();
    await expect.poll(() => titles(page)).toEqual([now[0], now[2], now[3], now[1], ...now.slice(4)]);
    await handle(3).click();  // the button of the menu, drawn again meanwhile: a press closes it
    await expect(page.locator('.pop-menu')).toHaveCount(0);
    // not saved: the lines go back, and the menu goes
    await page.route('**/api/playlists/**', r => r.abort());
    await handle(2).click();
    await item('Move up').click();
    await expect(page.locator('.pop-menu')).toHaveCount(0);
    await expect(handle(2)).toBeFocused();
  });

  test('review: a double click takes one track out, not two', async ({ page }) => {
    await openOne(page);
    const before = await titles(page);
    await page.locator('.pl-out').first().dblclick();
    await page.waitForTimeout(200);
    expect(await titles(page)).toEqual(before.slice(1));
    expect(await page.evaluate(() => Playlists.nameOf('fake-playlist-0001'))).not.toBe('');
  });

  test('a playlist changed elsewhere meanwhile is shown as it is', async ({ page }) => {
    await openOne(page);
    await page.evaluate(() => apiPost('/api/playlists/fake-playlist-0001/add', { track_ids: [902] }));
    const n = await page.locator('.pl-line').count();
    await page.locator('.pl-out').first().click();
    await expect(page.locator('.pl-line')).toHaveCount(n);  // one less, and the one from elsewhere
  });

  test('quick changes come in their order, and one that fails goes back without leaving the page', async ({ page }) => {
    await openOne(page);
    const before = await titles(page);
    let slow = 0;
    await page.route('**/fake-playlist-0001/move', async r => {  // the first is the slowest
      await new Promise(done => setTimeout(done, slow++ ? 0 : 400));
      return r.fallback();
    });
    await page.locator('.pl-handle').first().focus();
    for (let i = 0; i < 3; i++) await page.keyboard.press('ArrowDown');
    const after = [...before.slice(1, 4), before[0], ...before.slice(4)];
    await expect.poll(() => titles(page)).toEqual(after);
    await expect(page.locator('.pl-line').nth(3).locator('.pl-handle')).toBeInViewport({ ratio: 1 });
    const known = () => page.evaluate(async () => (await apiGet('/api/playlists/fake-playlist-0001')).items.map(i => i.title));
    await expect.poll(known).toEqual(after);
    await page.route('**/api/playlists/**', r => r.abort());
    await page.route('**/api/playlists', r => r.abort());
    await page.locator('.pl-out').first().click();
    await expect(told(page).last()).toBeVisible();
    await expect.poll(() => titles(page)).toEqual(after);  // the line is there again
    await expect(page).toHaveURL(/#playlist\/fake-playlist-0001$/);
  });

  test('a press on a handle moves nothing, near the bars neither; a like stays when the lines are drawn again', async ({ page }) => {
    await openOne(page);
    const before = await titles(page);
    const moved = [];
    page.on('request', r => { if (r.url().endsWith('/move')) moved.push(1); });
    const handle = page.locator('.pl-handle').nth(2);
    await page.setViewportSize({ width: page.viewportSize().width, height: 500 });
    await handle.evaluate(el => window.scrollBy(0, el.getBoundingClientRect().top - 90));  // so near to the top that a dragged line would scroll the page
    const at = await handle.boundingBox(), y = await page.evaluate(() => window.scrollY);
    await page.mouse.move(at.x + 8, at.y + 15);
    await page.mouse.down();
    await page.waitForTimeout(300);
    expect(await page.evaluate(() => window.scrollY)).toBe(y);
    await page.mouse.up();
    expect(await titles(page)).toEqual(before);
    expect(moved).toEqual([]);
    await page.evaluate(() => showLike('track', 203, true));  // a heart tapped anywhere
    await page.locator('.pl-out').first().click();
    await expect(page.locator('.pl-line')).toHaveCount(before.length - 1);
    await expect(page.locator('.pl-line .heart-btn[data-like="track:203"]')).toHaveClass(/liked/);
  });

  test('of two changes the second fails; left and here again while one is on its way', async ({ page }) => {
    await openOne(page);
    const lines = page.locator('.pl-line'), before = await titles(page);
    let answers = 1, both;
    const clicked = new Promise(done => { both = done; });
    await page.route('**/api/playlists/**', async r => {
      const ok = r.request().method() === 'GET' ? answers > 0 : answers-- > 0;
      await clicked;
      return ok ? r.fallback() : r.abort();
    });
    await page.locator('.pl-out').first().click();
    await page.locator('.pl-out').first().click();
    await expect(lines).toHaveCount(before.length - 2);
    // a line is held when the failure comes: it is let go, and nothing else is moved instead
    const h = await page.locator('.pl-handle').nth(2).boundingBox();
    await page.mouse.move(h.x + h.width / 2, h.y + h.height / 2);
    await page.mouse.down();
    await page.mouse.move(h.x + h.width / 2, h.y + h.height / 2 - 40, { steps: 4 });
    both();
    await expect(lines).toHaveCount(before.length - 1);
    await page.mouse.up();
    await expect.poll(() => titles(page)).toEqual(before.slice(1));  // the first is done, the second is not
    await page.unroute('**/api/playlists/**');
    let go;
    const held = new Promise(done => { go = done; });
    await page.route('**/fake-playlist-0001/remove', async r => { await held; return r.fallback(); });
    await page.locator('.pl-out').first().click();
    await expect(lines).toHaveCount(before.length - 2);
    await page.goto('/#playlist/fake-playlist-0002');
    await expect(lines).toHaveCount(3);
    await page.goto('/#playlist/fake-playlist-0001');
    await expect(page.locator('#playlist-title')).toHaveText('Sunday morning');
    go();
    await expect.poll(() => titles(page)).toEqual(before.slice(2));
  });

  test('one change elsewhere that leaves nothing to do for the one made here: the page shows the lines as they are', async ({ page }) => {
    await openOne(page);
    const lines = page.locator('.pl-line');
    const order = () => lines.evaluateAll(all => all.map(l => Number(l.dataset.entry)));
    const real = () => page.evaluate(async () => (await apiGet('/api/playlists/fake-playlist-0001')).items.map(i => i.item));
    const elsewhere = (what, body) => page.evaluate(([w, b]) => apiPost(`/api/playlists/fake-playlist-0001/${w}`, b), [what, body]);
    let [a, b, c, ...rest] = await order();
    await elsewhere('remove', { items: [a, b] });  // the page does not know; its own take-out of the first one is nothing new then
    await page.locator('.pl-out').first().click();
    await expect.poll(order).toEqual([c, ...rest]);
    [a, b, c, ...rest] = await order();
    await elsewhere('move', { items: [a], after: b });  // b, a, c there; still a, b, c here
    const told = page.waitForResponse('**/fake-playlist-0001/move');
    await page.locator('.pl-handle').nth(2).focus();
    await page.keyboard.press('ArrowUp');  // c behind a: there it is behind a already
    await told;
    await expect.poll(order).toEqual([b, a, c, ...rest]);
    expect(await real()).toEqual([b, a, c, ...rest]);
    await elsewhere('move', { items: [c], after: 0 });
    await page.locator('#playlist-body [aria-label="Rename"]').click();
    await page.locator('#playlist-name-save').click();  // the name it has
    await expect.poll(order).toEqual([c, b, a, ...rest]);
  });

  test('an Undo whose answer is lost: the page shows whether it was done', async ({ page }) => {
    await openOne(page);
    const before = await titles(page);
    await page.locator('.pl-out').first().click();
    await expect(page.locator('.pl-line')).toHaveCount(before.length - 1);
    await page.evaluate(() => {
      const real = window.fetch;
      window.fetch = async (url, o) => {
        const r = await real(url, o);
        if (String(url).endsWith('/put_back')) throw new TypeError('lost');
        return r;
      };
    });
    await page.locator('.toast-do').click();
    await expect.poll(() => titles(page)).toEqual(before);
  });

  test('added to the playlist that is open, and the answer is lost: the page shows whether it was done', async ({ page }) => {
    await openOne(page);
    const lines = page.locator('.pl-line'), n = await lines.count();
    await page.evaluate(() => {
      const real = window.fetch;
      window.lose = '/add';
      window.fetch = async (url, o) => {
        const r = await real(url, o);
        if (window.lose && String(url).endsWith(window.lose)) throw new TypeError('lost');
        return r;
      };
    });
    const add = async () => {
      await page.evaluate(() => Playlists.addAlbum(1));
      await page.locator('#playlist-add-list [data-playlist="fake-playlist-0001"]').click();
    };
    await add();
    await expect(lines).toHaveCount(n + 6);
    await expect(page.locator('#playlist-add')).toBeVisible();  // pressed again, it counts once
    await page.evaluate(() => { window.lose = ''; });
    await page.locator('#playlist-add-list [data-playlist="fake-playlist-0001"]').click();
    await expect(page.locator('#playlist-add')).toBeHidden();
    await expect(lines).toHaveCount(n + 6);
    await add();
    await expect(lines).toHaveCount(n + 12);
    await page.evaluate(() => { window.lose = '/remove'; });
    await page.locator('.toast-do').last().click();
    await expect(lines).toHaveCount(n + 6);

    // closed and opened for other music before the answer: that window stays
    let go;
    const held = new Promise(r => { go = r; });
    await page.route('**/fake-playlist-0001/add', async route => { await held; return route.fallback(); });
    await add();
    await page.evaluate(() => AppModal.hide('playlist-add'));
    await expect(page.locator('#playlist-add')).toBeHidden();
    await page.evaluate(() => Playlists.addAlbum(2));
    await expect(page.locator('#playlist-add-list [data-playlist]').first()).toBeVisible();
    go();
    await expect(lines).toHaveCount(n + 12);
    await page.waitForTimeout(400);
    await expect(page.locator('#playlist-add')).toBeVisible();
  });

  test('changed elsewhere, then renamed here; added to while it is open; Escape on Now Playing', async ({ page }) => {
    await openTab(page);
    await page.locator('[data-playlist="fake-playlist-0001"]').click();
    await expect(page.locator('#playlist-title')).toHaveText('Sunday morning');
    const lines = page.locator('.pl-line'), n = await lines.count();
    await page.evaluate(() => apiPost('/api/playlists/fake-playlist-0001/remove', { items: [2] }));
    await page.locator('#playlist-body [aria-label="Rename"]').click();
    await page.locator('#playlist-name-field').fill('Slow morning');
    await page.locator('#playlist-name-save').click();
    await expect(page.locator('#playlist-title')).toHaveText('Slow morning');
    await expect(lines).toHaveCount(n - 1);
    await page.evaluate(() => Playlists.addAlbum(1));
    await page.locator('#playlist-add-list [data-playlist="fake-playlist-0001"]').click();
    await expect(lines).toHaveCount(n - 1 + 6);
    await page.locator('.toast-do').click();
    await expect(lines).toHaveCount(n - 1);
    await page.evaluate(() => NowPlaying.openScreen());
    await expect(page.locator('#np-full')).toBeVisible();
    await page.keyboard.press('Escape');
    await expect(page.locator('#np-full')).toBeHidden();
    await page.waitForTimeout(300);  // a second step back would come now
    await expect(page).toHaveURL(/#playlist\/fake-playlist-0001$/);
  });

  test('rename, delete with a question, and the way back', async ({ page }) => {
    await openTab(page);
    await page.locator('[data-playlist="fake-playlist-0001"]').click();
    await page.locator('#playlist-body [aria-label="Rename"]').click();
    await expect(page.locator('#playlist-name-field')).toHaveValue('Sunday morning');
    await page.keyboard.type('Slow morning');  // the old name is selected
    await page.locator('#playlist-name-save').click();
    await expect(page.locator('#playlist-body h3').first()).toHaveText('Slow morning');
    await expect(page.locator('#playlist-name')).toBeHidden();
    await page.locator('#playlist-body [aria-label="Delete"]').click();
    await expect(page.locator('#playlist-ask')).toContainText('You can bring it back for 30 days.');
    await page.locator('#playlist-ask [data-dismiss]').click();
    await expect(page.locator('#playlist-ask')).toBeHidden();
    await page.locator('#playlist-body [aria-label="Delete"]').click();
    await page.locator('#playlist-ask-yes').click();
    await expect(page).toHaveURL(/#library\/playlists$/);
    await expect(page.locator('[data-playlist="fake-playlist-0001"]')).toHaveCount(0);
    await expect(told(page).last()).toContainText('Slow morning is deleted');
    await page.locator('.toast-do').click();
    await expect(page.locator('[data-playlist="fake-playlist-0001"]')).toBeVisible();
  });

  test('deleted ones: brought back, or gone for good after a question', async ({ page }) => {
    await openTab(page);
    await page.locator('.pl-deleted').click();
    const rows = page.locator('#browse-body .pl-pick');
    await expect(rows).toHaveCount(1);
    await expect(rows.first()).toContainText('25 days left');
    await page.mouse.move(0, 0);
    await expect(page).toHaveScreenshot('playlists-deleted.png');
    await rows.first().getByRole('button', { name: 'Bring back' }).click();
    await expect(page.locator('#browse-body')).toContainText('Nothing here.');
    await page.evaluate(() => apiPost('/api/playlists/fake-playlist-0004/delete'));
    await page.goto('/#library/playlists');
    await page.locator('.pl-deleted').click();
    await rows.first().getByRole('button', { name: 'Delete for good' }).click();
    await expect(page.locator('#playlist-ask')).toContainText('It cannot be brought back.');
    await page.locator('#playlist-ask-yes').click();
    await expect(rows).toHaveCount(0);
    expect(await page.evaluate(() => apiGet('/api/playlists?deleted=1'))).toEqual({ playlists: [], deleted: 0 });
  });

  test('add a track to one that has it already, undo, and an album to a new one', async ({ page }) => {
    await openLibrary(page, { live: true });
    await page.goto('/#album/1');
    const row = page.locator('#detail-body .track-row').first();
    await row.hover();
    if (isDesktop(page)) await row.locator('[title="Add to a playlist"]').click();
    else {  // little room: one button with the three
      await row.locator('.track-dots').click();
      await expect(page.locator('.pop-menu [role^="menuitem"]')).toHaveText(['Play next', 'Add to queue', 'Add to a playlist']);
      await page.locator('.pop-menu [role^="menuitem"]').last().click();
    }
    const picks = page.locator('#playlist-add-list .pl-pick');
    await expect(picks).toHaveCount(4);
    await expect(picks.nth(1).locator('[aria-label="Is in it"]')).toBeVisible();
    await expect(picks.nth(2).locator('[aria-label="Is in it"]')).toHaveCount(0);
    await page.mouse.move(0, 0);
    await expect(page.locator('#playlist-add .app-modal-content')).toHaveCSS('opacity', '1');
    await expect(page.locator('#playlist-add .app-modal-content')).toHaveScreenshot('playlist-add.png');
    const tracks = () => page.evaluate(async () => (await apiGet('/api/playlists/fake-playlist-0001')).items.map(i => i.id));
    const before = await tracks();
    await picks.nth(1).click();
    await expect(told(page).last()).toContainText('Added to Sunday morning');
    expect(await tracks()).toEqual([...before, 101]);
    await page.locator('.toast-do').click();
    await expect.poll(tracks).toEqual(before);
    await page.locator('#shortcuts-btn').click();
    await page.getByRole('menuitem', { name: 'Add to a playlist' }).click();
    await expect(page.locator('#playlist-add-sub')).toHaveText('Paper Lanterns · 6 tracks');
    await picks.first().click();
    await expect(page.locator('#playlist-name-sub')).toHaveText('With the 6 tracks of Paper Lanterns');
    await page.locator('#playlist-name-field').fill('Winter walks');
    await page.locator('#playlist-name-save').click();
    await expect(told(page).last()).toContainText('Saved as Winter walks');
    await page.locator('.toast-do').click();
    await expect(page.locator('.pl-line')).toHaveCount(6);
  });

  test('an answer about what plays that never comes: the page asks again', async ({ page }) => {
    await openLibrary(page);
    await page.evaluate(() => { AbortSignal.timeout = () => { const c = new AbortController(); setTimeout(() => c.abort(new DOMException('', 'TimeoutError')), 300); return c.signal; }; });
    let asked = 0;
    await page.route('**/api/player', r => { if (++asked > 1) return r.fulfill({ json: FAKE.player({ volume: 12 }) }); });
    await expect.poll(() => page.evaluate(() => playerState.volume), { timeout: 10000 }).toBe(12);
  });

  test('several taken out of Up next quickly: those that were tapped, no others', async ({ page }) => {
    await openLibrary(page, { live: true });
    const wrote = [];
    let state = await page.evaluate(() => apiGet('/api/player/queue'));  // a server that takes its time
    state = { ...state, index: 1, version: 50 };
    const now = () => ({ ...FAKE.player(), queue_version: state.version, queue_length: state.items.length });
    await page.route('**/api/player', r => r.fulfill({ json: now() }));
    await page.route('**/api/player/queue', r => r.fulfill({ json: state }));
    await page.route('**/api/player/queue/*', async r => {
      const { pos, to } = r.request().postDataJSON();
      await new Promise(done => setTimeout(done, 150));
      const items = [...state.items];
      const [it] = items.splice(pos, 1);
      if (to !== undefined) items.splice(to, 0, it);
      else wrote.push(it.entry);
      state = { index: 1, version: state.version + 1, items: items.map((x, i) => ({ ...x, pos: i, current: i === 1 })) };
      return r.fulfill({ json: now() });
    });
    await page.evaluate(() => { openQueue(); return pollPlayer(); });
    const all = state.items.map(i => i.entry);
    await expect(page.locator('#queue-list .queue-row')).toHaveCount(all.length - 1);
    await page.evaluate(() => { for (const n of [1, 2, 3]) document.querySelectorAll('#queue-list .queue-row')[n].querySelector('[title="Remove"]').click(); });
    await expect.poll(() => wrote).toEqual(all.slice(2, 5));
    await expect(page.locator('#queue-list .queue-row')).toHaveCount(all.length - 4);
    await page.evaluate(() => { const down = document.querySelectorAll('#queue-list .queue-row')[1].querySelector('[title="Move down"]'); for (let i = 0; i < 9; i++) down.click(); });
    await expect.poll(() => state.items.at(-1).entry).toBe(all[5]);  // to the end, and no further
    expect(wrote.length).toBe(3);

    // done, but its answer was lost: the next tap must not count from the old places
    state = { index: 1, version: 90, items: (await page.evaluate(() => apiGet('/api/player/queue'))).items };
    await page.evaluate(() => pollPlayer());
    await expect.poll(() => page.evaluate(() => _queueVersion)).toBe(90);
    const left = state.items.map(i => i.entry);
    let lost = true;
    await page.route('**/api/player/queue/remove', async r => {
      if (!lost) return r.fallback();
      lost = false;
      const { pos } = r.request().postDataJSON();
      const items = state.items.filter((_, i) => i !== pos);
      wrote.push(state.items[pos].entry);
      state = { index: 1, version: 91, items: items.map((x, i) => ({ ...x, pos: i })) };
      return r.fulfill({ status: 502, json: {} });
    });
    await page.evaluate(() => { for (const n of [1, 2]) document.querySelectorAll('#queue-list .queue-row')[n].querySelector('[title="Remove"]').click(); });
    await expect.poll(() => wrote.slice(3)).toEqual(left.slice(2, 4));

    // right after Shuffle: the one that was tapped, wherever it was dealt
    await expect.poll(() => page.evaluate(() => _queueShown.version)).toBe(state.version);
    await page.route('**/api/player/shuffle', async r => {
      await new Promise(done => setTimeout(done, 150));
      const [a, b, ...rest] = state.items;
      state = { index: 1, version: state.version + 1, items: [a, b, ...rest.reverse()].map((x, i) => ({ ...x, pos: i })) };
      return r.fulfill({ json: now() });
    });
    const next = state.items[2].entry;
    await page.evaluate(() => { toggleShuffle(); document.querySelectorAll('#queue-list .queue-row')[1].querySelector('[title="Remove"]').click(); });
    await expect.poll(() => wrote[5]).toBe(next);

    // another device chosen while a change waits: that one's queue is left alone
    const added = [];
    await page.route('**/api/player/queue/add', r => { added.push(1); return r.fulfill({ json: now() }); });
    await page.evaluate(() => { const get = WaxZone.get; toggleShuffle(); queueAlbum(1, 'end'); WaxZone.get = () => 'uuid:another'; return _queueTurn.then(() => { WaxZone.get = get; }); });
    expect(added).toEqual([]);

    // a track that takes long to start (its device wakes up) holds up nothing
    let wake;
    const asleep = new Promise(r => { wake = r; });
    const jumps = [];
    await page.route('**/api/player/queue/jump', async r => { jumps.push(r.request().postDataJSON().pos); await asleep; return r.fulfill({ json: now() }).catch(() => {}); });
    await page.evaluate(() => { const [a, b] = _queueShown.items; queueJump(a.entry); queueJump(b.entry); });
    await expect.poll(() => jumps).toEqual([0, 1]);
    wake();
  });

  test('what plays and what comes next, saved from Up next', async ({ page }) => {
    await openLibrary(page, { live: true });
    await expect(page.locator('#np-title')).toHaveText('The Long Way Round');  // the second of eight
    await page.evaluate(() => openQueue());
    await page.locator('#queue-more').click();
    await expect(page.locator('.pop-menu [role="menuitem"]')).toHaveText(['Save as a playlist', 'Clear what comes next']);
    await page.keyboard.press('Enter');
    await expect(page.locator('#playlist-name-sub')).toHaveText('What plays and what comes next: 7 tracks');
    await expect(page.locator('#playlist-name-field')).not.toHaveValue('');  // the day
    await page.keyboard.type('Tonight');
    await page.keyboard.press('Enter');
    await expect(told(page).last()).toContainText('Saved as Tonight');
    const saved = await page.evaluate(async () => {
      const p = (await apiGet('/api/playlists')).playlists.find(x => x.name === 'Tonight');
      return (await apiGet(`/api/playlists/${p.id}`)).items.map(i => i.id);
    });
    expect(saved).toEqual([102, 103, 104, 105, 106, 201, 202]);
    await page.locator('#queue-more').click();
    await page.getByRole('menuitem', { name: 'Clear what comes next' }).click();
    await expect(page.locator('#queue-list .queue-row')).toHaveCount(1);
  });

  test('another person has their own', async ({ page }) => {
    await openLibrary(page, { live: 'people' });
    const kim = await page.evaluate(async () => {
      const p = await apiPost('/api/profiles', { name: 'Kim', color: 'sky' });
      return p.profiles.find(x => x.name === 'Kim').id;
    });
    await page.evaluate(() => { WaxProfile.set('main'); return pollStatus(); });
    await page.goto('/#playlist/fake-playlist-0001');
    await expect(page.locator('.pl-line').first()).toBeVisible();
    await page.evaluate(id => Profiles.choose(id), kim);
    await expect(page).toHaveURL(/#library\/playlists$/);
    await expect(page.locator('#browse-body')).toContainText('No playlists yet');
  });
});

// ── what is kept right on the library's pages when answers come late, or not at all ──

test.describe('library: late answers and lost ones', () => {
  test('a heart tapped twice, then another person is chosen before it is sent: it stays with the one who tapped', async ({ page }) => {
    await openLibrary(page, { live: 'people' });
    const kim = await page.evaluate(async () => {
      const p = await apiPost('/api/profiles', { name: 'Kim', color: 'sky' });
      return p.profiles.find(x => x.name === 'Kim').id;
    });
    await page.evaluate(() => { WaxProfile.set('main'); return pollStatus(); });
    await page.goto('/#album/2');
    const heart = page.locator('#detail-body [data-like="album:2"]');
    await expect(heart).toBeVisible();
    const sent = [];
    let go;
    const held = new Promise(r => { go = r; });
    await page.route('**/api/like', async route => { sent.push(route.request().headers()['x-wax-profile']); await held; return answer(route, { ok: true }); });
    await heart.click();
    await expect.poll(() => sent.length).toBe(1);
    await heart.click();
    await page.evaluate(id => Profiles.choose(id), kim);
    await expect.poll(() => page.evaluate(() => WaxProfile.get())).toBe(kim);
    await page.waitForLoadState('networkidle');
    await expect(heart).toHaveAttribute('aria-pressed', 'false');
    await heart.click();  // Kim's own, one tap: like, whatever still waits for the one before
    await expect(heart).toHaveAttribute('aria-pressed', 'true');
    go();
    await expect.poll(() => [...sent].sort()).toEqual([kim, 'main', 'main'].sort());
    await page.waitForFunction(() => !_likesGoing.size);
    await expect(heart).toHaveAttribute('aria-pressed', 'true');
  });

  test('Liked, a search, the album and the history in the drawer: no answer is not "nothing", and a tap asks again', async ({ page }) => {
    await openLibrary(page);
    let away = true;
    for (const path of ['liked/tracks', 'search?*', 'history?*', 'albums/1']) await page.route(`**/api/${path}`, route => (away ? route.abort() : route.fallback()));
    const tracks = page.locator('#library-tracks');
    await page.evaluate(() => { toggleLikedOnly(); });
    await expect(tracks).toContainText('The liked tracks did not load');
    await expect(tracks).not.toContainText('No liked track yet');
    away = false;
    await tracks.getByRole('button', { name: 'Try again' }).click();
    await expect(tracks.locator('.queue-row').first()).toBeVisible();
    await page.evaluate(() => { toggleLikedOnly(); });
    await page.locator('#filter-input').fill('paper');
    await expect(tracks.locator('.queue-row').first()).toBeVisible();
    away = true;
    await page.locator('#filter-input').fill('paper boat');
    await expect(tracks).toContainText('The tracks did not load');
    await expect(tracks.locator('.queue-row')).toHaveCount(0);
    for (const [tab, list, words, row] of [['album', '#album-panel', 'The album did not load', '.track-row'], ['history', '#history-list', 'The history did not load', '.queue-row']]) {
      away = true;
      await page.evaluate(t => { if (!queueIsOpen()) openQueue(); setDrawerTab(t); }, tab);
      await expect(page.locator(list)).toContainText(words);
      away = false;
      await page.locator(list).getByRole('button', { name: 'Try again' }).click();
      await expect(page.locator(`${list} ${row}`).first()).toBeVisible();
    }
  });

  test('a heart tapped twice before the answer: liked, then not', async ({ page }) => {
    await openLibrary(page);
    await page.goto('/#album/2');
    const heart = page.locator('#detail-body [data-like="album:2"]');
    await expect(heart).toHaveAttribute('aria-pressed', 'false');
    const sent = [];
    let go;
    const held = new Promise(r => { go = r; });
    await page.route('**/api/like', async route => { sent.push(route.request().postDataJSON().liked); await held; return answer(route, { ok: true }); });
    await heart.click();
    await expect.poll(() => sent.length).toBe(1);
    await expect(heart).toHaveAttribute('aria-pressed', 'true');  // seen at once, not only when the answer is here
    expect(await page.evaluate(() => heartButton('album', 2, false))).toContain('aria-pressed="true"');  // drawn from an answer of before the tap
    await heart.click();
    await expect(heart).toHaveAttribute('aria-pressed', 'false');
    go();
    await expect.poll(() => sent).toEqual([true, false]);
    await expect(heart).toHaveAttribute('aria-pressed', 'false');
    await page.waitForFunction(() => !_likesGoing.size);
    await page.route('**/api/like', route => route.abort());
    await heart.click();
    await expect(page.locator('.toast-list')).toContainText('Could not save the like');
    await expect(heart).toHaveAttribute('aria-pressed', 'false');  // as the server knows it
  });

  test('the library is asked about again when an answer never comes', async ({ page }) => {
    await openLibrary(page);
    const patience = await page.evaluate(async () => {
      let asked;
      const real = AbortSignal.timeout;
      AbortSignal.timeout = ms => { asked = ms; return real.call(AbortSignal, ms); };
      await pollStatus();
      AbortSignal.timeout = real;
      return asked;
    });
    expect(patience).toBeGreaterThan(0);
  });

  test('Tracks: the next page goes behind the rows that are there; another order is drawn anew', async ({ page }) => {
    await openLibrary(page);
    const one = FAKE.albumDetail(1).tracks[0];
    await page.route('**/api/tracks?*', route => {
      const q = new URL(route.request().url()).searchParams, offset = Number(q.get('offset')), base = q.get('sort') === 'year' ? 5000 : 0;
      return answer(route, { total: 450, offset, tracks: Array.from({ length: Math.min(200, 450 - offset) }, (_, i) => ({ ...one, id: base + offset + i + 1, title: `Track ${offset + i}` })) });
    });
    await page.goto('/#library/tracks');
    const rows = page.locator('.tl-track');
    await expect(rows).toHaveCount(200);
    await page.waitForLoadState('networkidle');
    await page.evaluate(() => { document.querySelector('.tl-track').kept = true; });
    await page.evaluate(() => window.scrollTo(0, 1e6));
    await expect(rows).toHaveCount(400);
    await page.evaluate(() => window.scrollTo(0, 1e6));
    await expect(rows).toHaveCount(450);
    await expect(page.locator('#tl-more')).toHaveCount(0);
    expect(await page.evaluate(() => document.querySelector('.tl-track').kept)).toBe(true);
    expect(await rows.evaluateAll(l => l.every((r, i) => r.dataset.trackId === String(i + 1) && r.getAttribute('data-on-click') === `playTrackList(${i})`))).toBe(true);
    for (const size of ['', await page.evaluate(() => WaxDesign.textSizes.at(-1).id)]) {  // drawn again, far down: the same rows are seen
      if (size) await page.evaluate(s => WaxDesign.setTextSize(s), size);
      const moved = await page.evaluate(async () => {
        const frame = () => new Promise(r => requestAnimationFrame(() => setTimeout(r)));
        const at = () => Math.round(document.querySelectorAll('.tl-track')[300].getBoundingClientRect().top);
        _drawTrackList();
        document.querySelectorAll('.tl-track')[300].scrollIntoView();
        await frame();
        document.querySelectorAll('.tl-track')[300].scrollIntoView();
        await frame();
        const was = at(), y = window.scrollY;
        _drawTrackList();
        window.scrollTo(0, y);
        await frame();
        return Math.abs(at() - was);
      });
      expect(moved).toBeLessThan(60);  // a row at most
    }
    await page.evaluate(() => { document.querySelector('.tl-track').kept = true; });
    await page.evaluate(() => setTrackSort('year', false));
    await expect(rows.first()).toHaveAttribute('data-track-id', '5001');
    expect(await page.evaluate(() => document.querySelector('.tl-track').kept)).toBeUndefined();
  });

  const answer = (route, body, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });

  test('two tags one right after the other: both stay', async ({ page }) => {
    await openLibrary(page, { live: true });
    await page.goto('/#album/2');
    const field = page.locator('#album-tags .tag-input');
    await expect(field).toBeVisible();
    await page.evaluate(() => { addAlbumTag(2, 'rainy day'); addAlbumTag(2, 'long drive'); });
    await field.fill('half a wo');  // being typed when the answers come
    await expect(page.locator('#album-tags .tag-chip')).toHaveText(['rainy day', 'long drive']);
    await expect(field).toHaveValue('half a wo');
    expect((await page.evaluate(() => apiGet('/api/albums/2'))).tags).toEqual(['rainy day', 'long drive']);
  });

  test('review: a tag that could not be saved is in the field again, and one being typed stays when the page is drawn anew', async ({ page }) => {
    await openLibrary(page, { live: true });
    await page.goto('/#album/2');
    const field = page.locator('#album-tags .tag-input');
    await page.route('**/api/albums/2/tags', route => route.abort());
    await field.fill('rainy day');
    await field.press('Enter');
    await expect(page.locator('#album-tags .tag-chip')).toHaveCount(0);
    await expect(field).toHaveValue('rainy day');
    await page.evaluate(() => reloadAlbumPage());
    await expect(field).toHaveValue('rainy day');
    await expect(field).toBeFocused();
  });

  test('review: tracks found late do not come onto another tab', async ({ page }) => {
    await openLibrary(page, { live: true });
    let go;
    const held = new Promise(r => { go = r; });
    await page.route('**/api/search?*', async route => { await held; return route.fallback(); });
    const asked = page.waitForRequest('**/api/search?*');
    await page.locator('#filter-input').fill('pa');
    await asked;
    await page.evaluate(() => setBrowse('artists'));
    const here = page.waitForResponse('**/api/search?*');
    go();
    await here;
    await page.waitForTimeout(100);
    await expect(page.locator('#library-tracks')).toBeHidden();
  });

  test('review: a letter typed and taken back while the tracks load: they come all the same', async ({ page }) => {
    await openLibrary(page, { live: true });
    let go;
    const held = new Promise(r => { go = r; });
    let first = true;
    await page.route('**/api/tracks?*', async route => { if (first) { first = false; await held; } return route.fallback(); });
    const asked = page.waitForRequest('**/api/tracks?*');
    await page.evaluate(() => setBrowse('tracks'));
    await asked;
    const here = page.waitForResponse('**/api/tracks?*');
    await page.evaluate(() => { document.getElementById('filter-input').value = 'x'; });
    go();
    await here;
    await page.waitForTimeout(100);
    await expect(page.locator('.tl-track')).toHaveCount(0);
    await page.evaluate(() => { document.getElementById('filter-input').value = ''; renderTrackList(); });
    await expect(page.locator('.tl-track').first()).toBeVisible();
  });

  test('a tag saved late does not come onto the next album', async ({ page }) => {
    await openLibrary(page, { live: true });
    await page.goto('/#album/2');
    await expect(page.locator('#album-tags')).toHaveAttribute('data-album-id', '2');
    let go;
    const held = new Promise(r => { go = r; });
    await page.route('**/api/albums/2/tags', async route => { await held; return route.fallback(); });
    await page.evaluate(() => { addAlbumTag(2, 'rainy day'); });
    await page.goto('/#album/4');
    await expect(page.locator('#album-tags')).toHaveAttribute('data-album-id', '4');
    const saved = page.waitForResponse('**/api/albums/2/tags');
    go();
    await saved;
    await expect.poll(() => page.evaluate(() => albums.find(a => a.id === 2).tags)).toEqual(['rainy day']);
    await expect(page.locator('#album-tags')).toHaveAttribute('data-album-id', '4');
    await expect(page.locator('#album-tags .tag-chip')).toHaveCount(0);
    expect(await page.evaluate(() => _currentAlbum.id)).toBe(4);
  });

  test('the last album of a tag loses it: the wall is whole again', async ({ page }) => {
    await openLibrary(page, { live: true });
    const all = await page.locator('#library-grid > *').count();
    await page.evaluate(() => setTagFilter('own on vinyl'));
    await expect(page.locator('#library-grid > *')).toHaveCount(1);
    await page.evaluate(async () => { await apiPost('/api/albums/1/tags', { tags: [] }); await loadTags(); });
    await expect(page.locator('#library-grid > *')).toHaveCount(all);
  });

  test('a heart stays when its list is drawn again', async ({ page }) => {
    await openLibrary(page);
    await page.route('**/api/like', route => answer(route, { ok: true }));
    await page.goto('/#library/tracks');
    const heart = page.locator('.tl-track .heart-btn:not(.liked)').first();
    const which = await heart.getAttribute('data-like');
    await page.evaluate(w => toggleLike('track', Number(w.split(':')[1]), document.querySelector(`.tl-track [data-like="${w}"]`)), which);
    await expect(page.locator(`.tl-track [data-like="${which}"]`)).toHaveClass(/liked/);
    await page.evaluate(() => _drawTrackList());
    await expect(page.locator(`.tl-track [data-like="${which}"]`)).toHaveClass(/liked/);
  });

  test('Tracks: a page that does not come is asked for again by a tap, never over and over', async ({ page }) => {
    await openLibrary(page);
    let asked = 0, away = true;
    await page.route('**/api/tracks?*', route => { asked++; return away ? answer(route, { error: 'away' }, 503) : route.fallback(); });
    await page.goto('/#library/tracks');
    const again = page.locator('#browse-body').getByRole('button', { name: 'Try again' });
    await expect(again).toBeVisible();
    await page.waitForTimeout(500);
    expect(asked).toBe(1);
    away = false;
    await again.click();
    await expect(page.locator('.tl-track').first()).toBeVisible();
    await expect(again).toHaveCount(0);
  });

  test('History: the same for its next page', async ({ page }) => {
    await openLibrary(page);
    let asked = 0, away = true;
    await page.route('**/api/history?*', async route => {
      if (!route.request().url().includes('before=')) return answer(route, { items: FAKE.historyItems(), next_before: 5 });
      asked++;
      return away ? answer(route, { error: 'away' }, 503) : answer(route, { items: [], next_before: null });
    });
    await page.locator('#np-queue').click();
    await page.locator('#drawer-tab-history').click();
    const again = page.locator('#history-list').getByRole('button', { name: 'Try again' });
    await expect(again).toBeVisible();
    await page.locator('#history-list').evaluate(el => { el.scrollTop = el.scrollHeight; });  // the end of the list lies above the player bar
    await page.waitForTimeout(500);
    expect(asked).toBe(1);
    away = false;
    await again.click();
    await expect(again).toHaveCount(0);
  });

  test('Tracks follows a scan, and keeps its place meanwhile', async ({ page }) => {
    await openLibrary(page);
    await page.goto('/#library/tracks');
    await expect(page.locator('.tl-track')).toHaveCount(72);
    await page.route('**/api/albums', route => answer(route, FAKE.ALBUMS.slice(1)));
    let go;
    const held = new Promise(r => { go = r; });
    await page.route('**/api/tracks?*', async route => {
      await held;
      return answer(route, { total: 1, offset: 0, tracks: [{ ...FAKE.tracksFor(FAKE.ALBUMS[1])[0], title: 'New Since The Scan', album_id: 2, album: 'x', added: 1 }] });
    });
    await page.evaluate(() => loadAlbums());
    await expect(page.locator('.tl-track')).toHaveCount(72);  // not emptied while it is asked for
    go();
    await expect(page.locator('.tl-track')).toHaveCount(1);
    await expect(page.locator('.tl-track')).toContainText('New Since The Scan');
  });

  test('Edit details: "Group them" closes it before the step that groups', async ({ page }) => {
    await openLibrary(page, { live: true });
    await page.goto('/#album/2');
    await expect(page.locator('#detail-body h3').first()).toBeVisible();
    const other = await page.evaluate(() => apiGet('/api/albums/4'));
    await page.evaluate(() => { AlbumEdit.open(); });
    await page.locator('#edit-title').fill(other.title);
    await page.locator('#edit-artist').fill(other.artist);
    await page.getByText('Group them').click();
    await expect(page.locator('#set-modal')).toBeVisible();
    await expect(page.locator('#details-modal')).toBeHidden();
  });

  test('Edit details closed while it saves: it is said, and the page shows it', async ({ page }) => {
    await openLibrary(page, { live: true });
    await page.goto('/#album/2');
    await expect(page.locator('#detail-body h3').first()).toBeVisible();
    let go;
    const held = new Promise(r => { go = r; });
    await page.route('**/api/albums/2/details', async route => { if (route.request().method() === 'POST') await held; return route.fallback(); });
    await page.evaluate(() => { AlbumEdit.open(); });
    await page.locator('#edit-title').fill('Another Name');
    await page.locator('#edit-save').click();
    await page.evaluate(() => AppModal.close('details-modal'));
    go();
    await expect(page.getByText('Album details saved')).toBeVisible();
    await expect(page.locator('#detail-body')).toContainText('Another Name');
  });

  test('Folders finds a name without its accents', async ({ page }) => {
    const list = FAKE.ALBUMS.map((a, i) => (i > 1 ? a : { ...a, folder: `Fake Music/\u00c9t\u00e9 \u00e0 N\u00eemes/${i}` }));
    await openLibrary(page, { albums: list });
    await page.goto(`/#library/folders/${encodeURIComponent('Fake Music')}`);
    const cards = page.locator('#browse-body button[data-path]');
    await expect(cards).toHaveCount(2);  // that one and Club
    await page.evaluate(() => { document.getElementById('filter-input').value = 'ete a nimes'; onFilterInput(); });
    await expect(cards).toHaveCount(1);
    await expect(cards).toContainText('N\u00eemes');
  });

  test('Back before the album has come: once is enough', async ({ page }) => {
    await openLibrary(page);
    await page.evaluate(() => goBrowse('genres'));
    await page.evaluate(() => goBrowse('folders'));
    let go;
    const held = new Promise(r => { go = r; });
    await page.route('**/api/albums/3', async route => { await held; return answer(route, { error: 'away' }, 503); });
    await page.evaluate(() => showAlbum(3));
    await expect(page.locator('#view-album')).toBeVisible();
    await page.goBack();
    await expect(page).toHaveURL(/#library\/folders$/);
    const said = page.waitForResponse('**/api/albums/3');
    go();
    await said;
    await page.waitForTimeout(300);
    await expect(page).toHaveURL(/#library\/folders$/);
  });
});

// ── lists and pages stay where they were ──

const rowsOf = (n, make) => Array.from({ length: n }, (_, i) => make(i));

test('place: a track taken out far down in Up next: the list stays there, also when the next track begins', async ({ page }) => {
  await openLibrary(page);
  const { items: [one], ...queue } = FAKE.queue();
  let version = 900, index = 0, list = rowsOf(80, i => ({ ...one, entry: 100 + i, title: `Piece ${i}` }));
  const answer = () => ({ ...queue, version, index, items: list.map((it, pos) => ({ ...it, pos, current: pos === index, played: pos < index })) });
  await page.route('**/api/player/queue', r => r.fulfill({ json: answer() }));
  await page.route('**/api/player', r => r.fulfill({ json: { ...FAKE.player(), queue_version: version } }));
  await page.route('**/api/player/queue/remove', r => {
    list = list.filter(it => it.entry !== r.request().postDataJSON().entry);
    version += 1;
    return r.fulfill({ json: { ...FAKE.player(), queue_version: version } });
  });
  await page.evaluate(() => { setDrawerTab('queue'); openQueue(); });
  const rows = page.locator('#queue-list .queue-row');
  await expect(rows).toHaveCount(80);
  await page.waitForLoadState('networkidle');
  await page.evaluate(() => { document.getElementById('queue-list').scrollTop = 2300; });
  const top = entry => page.evaluate(e => Math.round(document.querySelector(`#queue-list [data-entry="${e}"]`).getBoundingClientRect().top), entry);
  await page.locator('#queue-list [data-entry="146"]').scrollIntoViewIfNeeded();
  const was = await top(145);
  await page.locator('#queue-list [data-entry="146"] [title="Remove"]').click();
  await expect(rows).toHaveCount(79);
  expect(Math.abs(await top(145) - was)).toBeLessThanOrEqual(1);
  index = 1;
  version += 1;
  await page.evaluate(() => pollPlayer());
  await expect(rows).toHaveCount(78);
  expect(Math.abs(await top(145) - was)).toBeLessThanOrEqual(1);
  list = rowsOf(60, i => ({ ...one, entry: 500 + i, title: `Other ${i}` }));  // another album is played: what plays is seen
  index = 0;
  version += 1;
  await page.evaluate(() => pollPlayer());
  await expect(rows).toHaveCount(60);
  await expect(page.locator('#queue-list [data-entry="500"]')).toBeInViewport();
});

test('place: the history keeps the pages it has loaded and its place when another track begins', async ({ page }) => {
  await openLibrary(page);
  const one = FAKE.historyItems()[1];
  let newest = 1000;
  await page.route('**/api/history?**', r => {
    const before = Number(new URL(r.request().url()).searchParams.get('before') || newest + 1);
    return r.fulfill({ json: { items: rowsOf(50, i => ({ ...one, id: before - 1 - i, title: `Piece ${before - 1 - i}` })), next_before: before - 50 } });
  });
  await page.evaluate(() => { setDrawerTab('history'); openQueue(); });
  const rows = page.locator('#history-list .queue-row');
  await expect(rows).toHaveCount(50);
  await page.waitForFunction(() => !_hist.loading && !_histPending);
  await page.waitForTimeout(100);
  await page.evaluate(() => { const l = document.getElementById('history-list'); l.scrollTop = l.scrollHeight; });
  await expect(rows).toHaveCount(100);
  await page.evaluate(() => { document.getElementById('history-list').scrollTop = 2500; });
  const top = () => page.evaluate(() => Math.round(document.querySelector('#history-list [data-entry="955"]').getBoundingClientRect().top));
  const was = await top();
  newest = 1001;
  await page.evaluate(() => loadHistory());
  await expect(rows).toHaveCount(101);
  expect(Math.abs(await top() - was)).toBeLessThanOrEqual(1);
  await page.evaluate(() => setDrawerTab('history'));  // opened anew: the newest
  await expect(rows).toHaveCount(50);
});

test('place: an album is where it was left, after Now Playing and with the browser\'s Back, also without an answer', async ({ page }) => {
  await openLibrary(page);
  const album = FAKE.albumDetail(3);
  await page.route('**/api/albums/3', r => r.fulfill({ json: { ...album, tracks: rowsOf(40, i => ({ ...album.tracks[0], id: 900 + i, track_no: i + 1, title: `Piece ${i}` })) } }));
  const y = () => page.evaluate(() => Math.round(window.scrollY));
  await page.evaluate(() => showAlbum(3));
  await expect(page.locator('#detail-body .track-row')).toHaveCount(40);
  await page.evaluate(() => window.scrollTo(0, 1500));
  await page.evaluate(() => openNowPlaying());
  await landed(page);
  await page.evaluate(() => closeNowPlaying());
  await expect(page.locator('#np-full')).toBeHidden();
  await page.waitForLoadState('networkidle');
  expect(await y()).toBe(1500);
  await page.evaluate(() => { location.hash = '#library/genres'; });
  await expect(page.locator('#view-album')).toBeHidden();
  await page.goBack();
  await expect(page.locator('#view-album')).toBeVisible();
  await expect.poll(y).toBe(1500);
  await page.route('**/api/albums/3', r => r.abort());
  await page.evaluate(() => openNowPlaying());
  await landed(page);
  await page.evaluate(() => closeNowPlaying());
  await expect(page.locator('#np-full')).toBeHidden();
  await page.waitForLoadState('networkidle');
  expect([await y(), await page.evaluate(() => location.hash)]).toEqual([1500, '#album/3']);
  await page.unroute('**/api/albums/3');
  await page.evaluate(() => { location.hash = '#library'; });
  await expect(page.locator('#view-album')).toBeHidden();
  await page.evaluate(() => showAlbum(3));  // opened anew: from its top
  await expect(page.locator('#view-album')).toBeVisible();
  await expect.poll(y).toBe(0);
});

test('place: an album gone back to after another one that did not come is never an empty page', async ({ page }) => {
  await openLibrary(page);
  await page.evaluate(() => showAlbum(3));
  await expect(page.locator('#detail-body .track-row').first()).toBeVisible();
  await page.route('**/api/albums/*', r => r.abort());
  await page.evaluate(() => showAlbum(4));
  await expect(page).toHaveURL(/#library$/);  // back at the one before, which does not come either
  await expect(page.locator('#library-grid > *').first()).toBeVisible();
});

test.describe('Short messages have room', () => {
  test('without a button, with one, and too long for a line', async ({ page }) => {
    await openLibrary(page);
    const told = page.locator('#toast-container .app-toast:not(.closing)');
    await page.evaluate(() => { toast('Cover updated', 'success'); });
    await expect(told).toHaveScreenshot('toast-plain.png');
    await page.evaluate(() => { Toasts.show({ text: 'Track titles changed', kind: 'done', key: 'a', action: ['Undo', () => {}] }); });
    await expect(told).toContainText('Undo');
    await expect.poll(async () => {  // once it has opened, its button can be pressed over the whole height, as far as the edge
      const all = await told.boundingBox(), undo = await told.locator('.toast-do').boundingBox();
      return [all.height, undo.height, all.x + all.width - undo.x - undo.width].map(Math.round);
    }).toEqual([60, 60, 0]);
    await expect(told).toHaveScreenshot('toast-undo.png');
    await page.evaluate(() => { Toasts.show({ text: 'The album “A Rather Long Title for a Record” is no longer in the playlist “Songs for a Long Train”', kind: 'done', key: 'b', action: ['Undo', () => {}] }); });
    await expect(told).toContainText('Long Train');
    await expect(told).toHaveScreenshot('toast-long.png');
  });

  test('a narrow screen, large text and a long button: the words keep their room', async ({ page }) => {
    await page.setViewportSize({ width: 320, height: 640 });
    for (const theme of ['black-hifi', 'pixel']) {
      await openLibrary(page);
      await page.evaluate(t => {
        document.documentElement.dataset.theme = t;
        document.documentElement.style.setProperty('--wx-text-scale', '1.15');
        Toasts.show({ text: 'Wax Player has a new version', kind: 'notify', key: `n-${t}`, action: ['How to update', () => {}] });
      }, theme);
      const told = page.locator('#toast-container .app-toast:not(.closing)');
      await expect.poll(async () => (await told.boundingBox())?.width).toBeGreaterThan(250);
      await expect(told.locator('.toast-was')).toHaveCount(0);
      const [all, words, button] = await Promise.all(['.toast-in', '.toast-words', '.toast-do'].map(c => told.locator(c).boundingBox()));
      expect(words.width, theme).toBeGreaterThan(90);
      expect(button.x + button.width, theme).toBeLessThanOrEqual(all.x + all.width + 1);
    }
  });
});
