// @ts-check
const { test, expect } = require('@playwright/test');
const { mockApi, updateState } = require('./fixtures');
const FAKE = require('../../demo/fake-data.js');

const isDesktop = page => page.viewportSize().width >= 768;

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

  for (const theme of ['warm', 'blue-glow', 'ember']) {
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

  test('a new album pops up a toast: Go to opens it, Play plays it; a batch is one toast', async ({ page }) => {
    let list = FAKE.ALBUMS;
    let played = null;
    await openLibrary(page);
    await page.route('**/api/albums', route => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(list) }));
    await page.route('**/api/player/play', route => {
      played = route.request().postDataJSON();
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(FAKE.player()) });
    });
    const reload = () => page.evaluate(() => { loadAlbums(); });  // as the status poll does; the toasts are awaited below
    const toasts = page.locator('#toast-container .action-toast:not(.closing)');
    const fresh = (id, extra = {}) => ({ ...FAKE.ALBUMS[1], id, folder: `Fake Music/New ${id}`, title: `New Album ${id}`, ...extra });

    list = [...FAKE.ALBUMS, { ...FAKE.ALBUMS[2], id: 900, title: 'Regrouped' }];  // another id, the same folder: not new
    await reload();
    await expect(page.locator('#library-grid')).toContainText('Regrouped');
    await expect(toasts).toHaveCount(0);

    list = [...list, fresh(901, { arriving: true })];
    await reload();
    await expect(toasts).toHaveCount(1);
    await expect(toasts).toContainText('New Album 901');
    await expect(toasts.locator('.action-toast-label')).toHaveText('New album, arriving');
    await expect(toasts.locator('.action-toast-sub')).toHaveText(FAKE.ALBUMS[1].artist);
    await page.mouse.move(0, 0);
    await expect(toasts).toHaveScreenshot('toast-new-album.png');
    await toasts.locator('button', { hasText: 'Play' }).click();
    await expect.poll(() => played).toEqual({ album_id: 901, index: 0 });
    await expect(toasts).toHaveCount(0);

    list = [...list, fresh(902)];
    await reload();
    await toasts.locator('button', { hasText: 'Go to' }).click();
    await expect(page).toHaveURL(/#album\/902$/);

    list = [...list, ...[903, 904, 905, 906].map(id => fresh(id))];
    await reload();
    await expect(toasts).toHaveCount(1);
    await expect(toasts).toContainText('4 new albums');
    await toasts.locator('button', { hasText: 'Show' }).click();
    await expect(page).toHaveURL(/#library$/);
    await expect(page.locator('#sort-select')).toHaveValue('added');
  });

  test('toasts pile up: three shown, the rest folded, spread open, cleared', async ({ page }) => {
    await openLibrary(page);
    await page.evaluate(() => { for (let i = 1; i <= 5; i++) actionToast({ text: `Album ${i}`, label: 'New album', sub: 'Artist', actions: [['Play', 'bi-play-fill', () => {}]] }); });
    const shown = page.locator('#toast-container .app-toast:not(.closing):visible');
    await expect(shown).toHaveCount(3);
    await expect(shown.last()).toContainText('Album 5');  // the newest at the bottom
    await expect(page.locator('.toast-more-btn')).toHaveText('+2 more');
    await page.locator('.toast-more-btn').click();
    await expect(shown).toHaveCount(5);
    await page.locator('.toast-clear').click();
    await expect(page.locator('#toast-container .app-toast:not(.closing)')).toHaveCount(0);
  });

  test('a toast is swiped away; a short drag springs back; the same toast twice is one', async ({ page }) => {
    await page.clock.install({ time: new Date(FAKE.NOW * 1000) });  // no toast leaves on its own meanwhile
    await openLibrary(page);
    await page.evaluate(() => { toast('Saved'); toast('Saved'); actionToast({ text: 'Swipe me', key: 'k' }); });
    const live = page.locator('#toast-container .app-toast:not(.closing)');
    await expect(live).toHaveCount(2);
    const drag = async (part, px = 0) => {
      const box = await live.last().boundingBox();  // measured each time: the stack may have moved
      const dx = px || box.width * part;
      await page.mouse.move(box.x + 20, box.y + box.height / 2);
      await page.mouse.down();
      await page.mouse.move(box.x + 20 + dx / 2, box.y + box.height / 2, { steps: 4 });
      await page.mouse.move(box.x + 20 + dx, box.y + box.height / 2, { steps: 4 });
      await page.mouse.up();
    };
    await drag(0, 40);
    await expect(live).toHaveCount(2);  // not far enough: back in place
    await expect(live.last()).toHaveCSS('transform', 'none');
    await drag(0.6);
    await expect(live).toHaveCount(1);
    await expect(live).toContainText('Saved');
  });

  test('a notification stays 30 s, feedback 4 s; the clock stops under the pointer', async ({ page }) => {
    await page.clock.install({ time: new Date(FAKE.NOW * 1000) });
    await openLibrary(page);
    const live = page.locator('#toast-container .app-toast:not(.closing)');
    await page.evaluate(() => { toast('Re-syncing the library'); actionToast({ text: 'New Album', key: 'n' }); });
    await expect(live).toHaveCount(2);
    await page.clock.fastForward(5000);
    await expect(live).toHaveCount(1);
    await expect(live).toContainText('New Album');
    await page.locator('#toast-container .action-toast').hover();
    await page.clock.fastForward(60000);
    await expect(live).toHaveCount(1);  // paused while the pointer is on it
    await page.mouse.move(0, 0);
    await page.clock.fastForward(24000);
    await expect(live).toHaveCount(1);
    await page.clock.fastForward(2000);
    await expect(live).toHaveCount(0);  // 30 s in all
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
    await expect(page.locator('#np-full')).toBeVisible();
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
    await expect(page.locator('#np-full')).toBeVisible();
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
      [route => route.fulfill({ status: 500, body: '{}' }), 'wax-player had a problem (500): try again'],
      [route => route.abort('connectionrefused'), 'wax-player cannot be reached: is the server running?'],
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

  test('a search that names an artist: the albums first, then the tracks', async ({ page }) => {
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
    await box.fill('paper');  // a title: the tracks first, as ever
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
    await more.click();
    await expect(cards).toHaveCount(total);
    await expect(more).toBeHidden();
    await expect(cards.last()).toContainText('Aaron Example');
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

  test('Discogs: without a token the picker does not mention it', async ({ page }) => {
    await mockApi(page);
    await page.route('**/api/albums/1', r => r.fulfill({ json: { ...FAKE.albumDetail(1), discogs_covers: false } }));
    await page.goto('/#album/1');
    await page.locator('.cover-edit-btn').click();
    await expect(page.locator('#cover-src-deezer')).toBeVisible();
    await expect(page.locator('#cover-src-discogs')).toHaveCount(0);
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

  test('compilation shows track artists', async ({ page }) => {
    await openAlbum(page, 8);
    await expect(page.locator('#detail-body')).toContainText('Nell Arbor');
  });
});

test.describe('Player', () => {
  test('device picker', async ({ page }) => {
    await openLibrary(page);
    await page.locator('#renderer-btn').click();
    await expect(page.locator('#renderer-list')).toContainText('Living Room');
    await expect(page).toHaveScreenshot('device-picker.png');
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

  test('mouse wheel on the volume, level in the middle of the screen', async ({ page }) => {
    test.skip(!isDesktop(page), 'the volume slider is desktop only');
    await openLibrary(page);
    const sent = [];
    await page.route('**/api/player/volume', route => {
      sent.push(route.request().postDataJSON());
      return route.fulfill({ status: 200, contentType: 'application/json', body: '{}' });
    });
    await page.locator('#np-volume-wrap').hover();
    await page.mouse.wheel(0, -100);  // one notch up: 2 steps
    await page.mouse.wheel(0, -100);
    await expect(page.locator('#volume-osd')).toHaveClass(/show/);
    await expect(page.locator('#volume-osd-value')).toHaveText('36');
    await expect(page.locator('#np-volume')).toHaveValue('36');
    await expect.poll(() => sent.at(-1)?.volume).toBe(36);
    await page.mouse.wheel(0, 100);
    await expect(page.locator('#volume-osd-value')).toHaveText('34');
    await expect(page.locator('#volume-osd-limit')).toHaveText('max 50');
    await expect(page.locator('#volume-osd')).toHaveScreenshot('volume-osd.png', { animations: 'disabled' });
    await expect(page.locator('#volume-osd')).not.toHaveClass(/show/, { timeout: 3000 });  // fades out on its own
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
    await expect(page.locator('#queue-clear')).toBeHidden();
    await expect(page).toHaveScreenshot('history.png');
  });

  test('incognito: lit in the top bar, said in the history', async ({ page }) => {
    await openLibrary(page, { player: { incognito: true } });
    await expect(page.locator('#incognito-btn')).toHaveAttribute('aria-pressed', 'true');
    await page.locator('#np-queue').click();
    await page.locator('#drawer-tab-history').click();
    await expect(page.locator('#history-list')).toContainText('Incognito is on');
    await expect(page).toHaveScreenshot('incognito.png');
  });
});

test.describe('Now Playing screen', () => {
  /** Lit pixels of a canvas: the meter is drawn. */
  const lit = canvas => canvas.evaluate(c => {
    const d = c.getContext('2d').getImageData(0, 0, c.width, c.height).data;
    let n = 0;
    for (let i = 3; i < d.length; i += 4) if (d[i] > 100) n++;
    return n;
  });

  async function openScreen(page, opts = {}) {
    await openLibrary(page, opts);
    await page.locator('#np-title').click();  // the title opens it on every screen (the expand button is not on phones)
    await expect(page).toHaveURL(/#now$/);
    await expect(page.locator('#np-full')).toBeVisible();
    await expect(page.locator('#npf-facts')).toHaveText('2019 · FLAC 16/44.1 · Ambient · levelled \u22123.5 dB');  // the album gain applied
    await expect(page.locator('#npf-seek')).toHaveClass(/wave/);  // the waveform is in: the layout is final
  }

  test('cover, meters and big buttons', async ({ page }) => {
    await openScreen(page);
    await expect(page.locator('#npf-seek')).toHaveClass(/wave/);  // the seek bar is the track's waveform
    await expect.poll(() => lit(page.locator('#npf-wave'))).toBeGreaterThan(500);
    await expect(page.locator('#npf-title')).toHaveText(await page.locator('#np-title').textContent());
    await expect(page.locator('#now-playing')).toBeHidden();  // the bar steps aside
    const art = await page.locator('#npf-art').boundingBox();  // the waveform under the cover, as wide as it
    const wave = await page.locator('#npf-seek').boundingBox();
    expect(Math.abs(wave.x - art.x)).toBeLessThan(2);
    expect(Math.abs(wave.width - art.width)).toBeLessThan(2);
    expect(wave.y).toBeGreaterThan(art.y + art.height);
    if (isDesktop(page)) {  // two columns: the title level with the cover's top, the volume with the waveform's middle
      const title = await page.locator('#npf-title').boundingBox();
      const volume = await page.locator('#npf-volume-range').boundingBox();
      expect(Math.abs(title.y - art.y), 'title top').toBeLessThan(8);
      expect(Math.abs(volume.y + volume.height / 2 - (wave.y + wave.height / 2)), 'volume middle').toBeLessThan(3);
    }
    if (isDesktop(page)) {
      await expect.poll(() => lit(page.locator('.npf-meter').first())).toBeGreaterThan(1000);
    } else {  // a phone: no room for the small meters (the big meters button)
      await expect(page.locator('#npf-meters')).toBeHidden();
    }
    await expect(page.locator('#npf-art')).not.toHaveClass(/show-details/);  // the cover first
    await expect(page).toHaveScreenshot('now-playing.png');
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
    await expect(page.locator('#np-full')).toBeVisible();
    await page.locator('#npf-cover').click();  // the side is remembered
    await page.reload();
    await expect(page.locator('#np-full')).toBeVisible();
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
    await page.goto('/#now');
    await expect(page.locator('#npf-title')).toHaveText('Nothing playing');
    await expect(page.locator('#npf-details-btn')).toBeDisabled();
    await expect(page.locator('#npf-cover')).toBeDisabled();
    await expect(page.locator('#npf-art')).not.toHaveClass(/show-details/);
  });

  test('blue glow meters: a watts scale over the dB, in black glass', async ({ page }) => {
    const meters = { delay_ms: 0, power_w: 150 };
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
    await page.locator('#npf-album').click();
    await expect(page.locator('#album-panel')).toBeVisible();
    await expect(page.locator('#album-panel .track-current')).toHaveCount(1);  // the playing track stands out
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
    await expect(page.locator('#np-full')).toBeVisible();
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

  test('opens from a link, closes with Escape and Back', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#now');
    await expect(page.locator('#np-full')).toBeVisible();
    await page.keyboard.press('Escape');
    await expect(page.locator('#np-full')).toBeHidden();
    await expect(page).toHaveURL(/#library$/);
    await page.locator('#np-title').click();
    await expect(page.locator('#np-full')).toBeVisible();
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
    await page.goto('/#now');
    await expect(page.locator('#np-full')).toBeVisible();
    await expect(page.locator('#npf-volume-value')).toHaveText('32');
    await expect(page.locator('#npf-volume-db')).toHaveText('-10 dB');
    await page.locator('#npf-title').hover();
    await page.mouse.wheel(0, -100);  // one notch up: 2 steps, sent once
    await expect.poll(() => sent.at(-1)).toBe(34);
    await expect(page.locator('#npf-volume-value')).toHaveText('34');
    if (isDesktop(page)) {
      await expect(page.locator('#npf-volume-range')).toBeVisible();
      await page.locator('#npf-volume-range').fill('50');  // the device's limit is 50
      await expect.poll(() => sent.at(-1)).toBe(50);
    } else {
      await expect(page.locator('#npf-volume-range')).toBeHidden();  // a phone: - and +, and the wheel
    }
  });

  test('the volume buttons with a finger: a tap is a click, a swipe from one is a swipe', async ({ page }) => {
    test.skip(isDesktop(page), 'a touch screen');
    const sent = [];
    await mockApi(page);
    await page.route('**/api/player/volume', route => {
      sent.push(route.request().postDataJSON().volume);
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(FAKE.player({ volume: sent.at(-1) })) });
    });
    await page.goto('/#now');
    await expect(page.locator('#npf-volume-value')).toHaveText('32');
    await page.getByRole('button', { name: 'Louder' }).tap();
    await expect.poll(() => sent).toEqual([34]);  // once, not twice
    await page.getByRole('button', { name: 'Quieter' }).tap();
    await expect.poll(() => sent).toEqual([34, 32]);
    const b = await page.getByRole('button', { name: 'Louder' }).boundingBox();
    const cdp = await page.context().newCDPSession(page);
    const touch = (type, dy) => cdp.send('Input.dispatchTouchEvent', { type, touchPoints: type === 'touchEnd' ? [] : [{ x: b.x + b.width / 2, y: b.y + b.height / 2 + dy }] });
    await touch('touchStart', 0);
    for (let i = 1; i <= 6; i++) { await page.waitForTimeout(60); await touch('touchMove', i * 15); }
    await touch('touchEnd', 90);
    await page.waitForTimeout(300);
    expect(sent.at(-1), 'a swipe down from +: quieter, and no click at its end').toBeLessThan(32);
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
        await expect(page.locator('#np-full')).toBeVisible();
      }
      const slider = page.locator(sel);
      await expect(slider).toBeVisible();
      const value = async () => Number(await slider.inputValue());
      /** A real finger (the browser's touch events): down on the slider at `at` of its width, `dx` px over `ms`, up;
       *  `during`: the device reports that volume before the finger lifts. Gives the value while still held. */
      const cdp = await page.context().newCDPSession(page);
      let sentWhileHeld = 0;
      const swipe = async (dx, ms, during = null, at = 0.5, steps = 6, dy = 0, from = slider) => {
        const r = await from.boundingBox();
        const y0 = r.y + r.height / 2;
        const x0 = from === slider ? r.x + r.width * at : r.x + r.width / 2;
        const touch = (type, x, y) => cdp.send('Input.dispatchTouchEvent', { type, touchPoints: type === 'touchEnd' ? [] : [{ x, y }] });
        await touch('touchStart', x0, y0);
        const before = sent.length;
        for (let i = 1; i <= steps; i++) {
          await page.waitForTimeout(ms / steps);
          await touch('touchMove', x0 + (dx * i) / steps, y0 + (dy * i) / steps);
        }
        if (during !== null) await page.evaluate(v => _applyState({ ...playerState, volume: v }, playerState.zone), during);
        const held = await value();
        sentWhileHeld = sent.length - before;
        await touch('touchEnd', x0 + dx, y0 + dy);
        await page.waitForTimeout(50);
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
      await swipe(60, 600);
      const slow = (await value()) - start;
      expect(slow, 'a slow swipe right: louder').toBeGreaterThan(0);
      expect(sentWhileHeld, 'sent while the finger moves, not only once it stops').toBeGreaterThanOrEqual(2);
      let before = await value();
      await swipe(0, 600, null, 0.5, 6, -60);
      expect(await value(), 'a swipe up: louder').toBeGreaterThan(before);
      before = await value();
      await swipe(0, 600, null, 0.5, 6, 60);
      expect(await value(), 'down: quieter').toBeLessThan(before);
      before = await value();
      await swipe(60, 600, null, 0.5, 6, 0, page.locator(sel === '#np-volume' ? '#np-volume-wrap i' : '#npf-volume .bi-volume-down-fill'));
      expect(await value(), 'from the speaker icon beside the slider too').toBeGreaterThan(before);
      before = await value();
      await swipe(-60, 600);
      expect(await value(), 'left: quieter').toBeLessThan(before);
      await page.evaluate(() => setVolume(10));  // room to go up (the swipes above may have reached the limit)
      before = await value();
      await swipe(60, 0, null, 0.5, 2);  // two big moves: a flick (each touch takes some 60 ms to reach the page here)
      expect((await value()) - before, 'a fast swipe goes further than a slow one').toBeGreaterThan(slow);
      const held = await swipe(-20, 300, 3);
      expect(held, 'held: the update did not move it').toBeGreaterThan(3);
      await swipe(400, 0, null, 0.5, 2);
      expect(await value(), 'the device limit').toBeLessThanOrEqual(50);
      await expect.poll(() => sent.length).toBeGreaterThan(0);
      if (sel === '#npf-volume-range') await page.evaluate(() => NowPlaying.close());
    }
  });

  test('repeat and shuffle buttons: on the bar and Now Playing, lit when on, repeat cycles off, all, one', async ({ page }) => {
    const sent = [];
    await mockApi(page);
    let state = FAKE.player();
    await page.route('**/api/player/{repeat,shuffle}', route => {
      const body = route.request().postDataJSON();
      const cmd = new URL(route.request().url()).pathname.split('/').pop();
      sent.push([cmd, body]);
      state = { ...state, ...(cmd === 'repeat' ? { repeat: body.mode } : { shuffle: body.on }) };
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(state) });
    });
    await page.goto('/#now');
    await expect(page.locator('#np-full')).toBeVisible();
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
    await page.locator('#npf-volume').scrollIntoViewIfNeeded();  // under the lab's header
    const cdp = await page.context().newCDPSession(page);
    const r = await page.locator('#npf-volume').boundingBox();  // the row: on a phone it has - and + but no slider
    const y = r.y + r.height / 2;
    const touch = (type, x, yy = y) => cdp.send('Input.dispatchTouchEvent', { type, touchPoints: type === 'touchEnd' ? [] : [{ x, y: yy }] });
    const x = r.x + r.width / 2;
    await touch('touchStart', x);
    for (let i = 1; i <= 5; i++) {
      await page.waitForTimeout(80);
      await touch('touchMove', x, y - i * 12);  // straight up
    }
    await expect(page.locator('#lab-held')).toHaveText(/held/);
    await touch('touchEnd', x);
    await expect.poll(async () => Number(await page.locator('#lab-level').textContent())).toBeGreaterThan(25);
    await expect(page.locator('#lab-dir')).toHaveText('up: louder');
    await expect.poll(async () => Number(await page.locator('#lab-sent').textContent())).toBeGreaterThan(0);
    expect(requests, 'a pretend device: nothing reaches the server').toEqual([]);
  });

  test('quiet listening: the meters show the music\'s own level, the volume plays no part', async ({ page }) => {
    await mockApi(page, { player: { volume: 12, volume_db: -40 } });  // turned well down
    await page.goto('/#now');
    await expect(page.locator('#np-full')).toBeVisible();
    if (!isDesktop(page)) await page.locator('#npf-stage-btn').click();  // a phone shows the meters in big mode
    const meter = page.locator('#np-full .npf-meter:visible').first();
    // the pretend track is about -21 dBFS RMS with beats: the needle swings around the middle of the dial (meter-scale.js)
    await expect.poll(async () => Number(await meter.getAttribute('data-travel'))).toBeGreaterThan(0.35);
    expect(Number(await meter.getAttribute('data-travel'))).toBeLessThan(0.93);  // short of the red (0 dB)
    expect(await meter.getAttribute('data-range')).toBeNull();  // no range switch any more
    await expect(meter).toHaveScreenshot('meter-quiet-volume.png', { maxDiffPixels: 3000 });
  });

  test('a phone on its side: the cover, the waveform under it and the controls fit', async ({ page }) => {
    await page.setViewportSize({ width: 844, height: 390 });
    await openScreen(page);
    const box = await page.locator('#np-full').boundingBox();
    for (const sel of ['#npf-art', '#npf-seek', '#npf-pos', '#npf-play', '#npf-heart']) {
      const b = await page.locator(sel).boundingBox();
      expect(b.y + b.height, sel).toBeLessThanOrEqual(box.y + box.height + 1);
    }
    expect((await page.locator('#npf-art').boundingBox()).width).toBeGreaterThan(200);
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
        device: '#npf-device' })) {
        const el = document.querySelector(s);
        if (!shown(el)) continue;
        const r = el.getBoundingClientRect();
        blocks[k] = { x: r.left - np.left, y: r.top - np.top, w: r.width, h: r.height, r: r.right - np.left, b: r.bottom - np.top };
      }
      return { W: np.width, H: np.height, g: parseFloat(getComputedStyle(body).rowGap), wide: getComputedStyle(body).flexDirection === 'row',
        split: document.getElementById('np-full').classList.contains('npf-split'), blocks };
    });
    const { W, H, g, blocks: b } = m;
    const near = (a, c, tol = 2) => Math.abs(a - c) <= tol;
    const issues = [];
    const content = ['art', 'big', 'scrub', 'info', 'meters', 'transport', 'actions'].filter(k => b[k]);
    for (const k of content) {
      if (b[k].x < -1 || b[k].r > W + 1 || b[k].y < b.top.b - 1 || b[k].b > H + 1) issues.push(`${k} outside the screen`);
    }
    if (b.art && !near(b.art.w, b.art.h, 1)) issues.push('the cover is not square');
    const left = Math.min(...content.map(k => b[k].x));
    const right = W - Math.max(...content.map(k => b[k].r));
    const top = Math.min(...content.map(k => b[k].y)) - b.top.b;
    const bottom = H - Math.max(...content.map(k => b[k].b));
    if (!near(left, right) || !near(top, bottom)) issues.push(`not centred: left ${left}, right ${right}, top ${top}, bottom ${bottom}`);
    if (left < g - 1 || top < g - 1) issues.push('an edge closer than the spacing');
    let cols = [content];
    if (m.wide) {
      const first = content.filter(k => b[k].r <= b.panel.x + 2);
      cols = [first, content.filter(k => !first.includes(k))];
      if (!near(b.panel.x - Math.max(...first.map(k => b[k].r)), g)) issues.push('the gap between the columns');
    }
    for (const col of cols) {
      col.sort((p, q) => b[p].y - b[q].y);
      for (let i = 1; i < col.length; i++) {
        const d = b[col[i]].y - b[col[i - 1]].b;
        const splitGap = m.split && col[i - 1] === 'info' && col[i] === 'transport';  // no room for meters: the buttons stay with the volume
        if (!near(d, g) && !(splitGap && d > g)) issues.push(`${col[i - 1]} to ${col[i]}: ${d.toFixed(1)} for ${g}`);
      }
    }
    if (!near(b.device.x + b.device.w / 2, W / 2)) issues.push(`the device not in the middle of the top bar: ${b.device.x + b.device.w / 2} for ${W / 2}`);
    if (m.wide && b.art) {
      if (!(b.title.y - b.art.y >= -7 && b.title.y - b.art.y <= 1)) issues.push('the title not level with the cover');
      if (!near(b.actions.y + b.actions.h / 2, b.wave.y + b.wave.h / 2)) issues.push('the volume row not level with the waveform');
    }
    return issues;
  }

  for (const [w, h] of [[360, 640], [390, 844], [844, 390], [768, 1024], [1024, 768], [1280, 720], [1280, 800], [1440, 900], [1920, 1080], [2560, 1440]]) {
    for (const stage of ['cover', 'meters']) {
      for (const queue of w >= 1024 ? [false, true] : [false]) {
        test(`layout ${w}x${h}, ${stage}${queue ? ', the drawer open' : ''}: one spacing, aligned, inside the screen`, async ({ page }) => {
          test.skip(!isDesktop(page), 'every size from one project');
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
});

test.describe('Pages', () => {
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

  test('settings', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#settings');
    await expect(page.locator('#settings-folders')).toContainText('/volume1/music');
    await expect(page.locator('#settings-devices')).toContainText('Living Room');
    await expect(page.locator('#settings-devices [data-max-label]').first()).toHaveText('50');
    await expect(page.locator('#settings-devices [data-max-label]').nth(1)).toHaveText('No limit');
    await expect(page.locator('#queue-mode')).toHaveValue('device');
    await expect(page.locator('#queue-mode-help')).toContainText('Like Roon');
    await expect(page.locator('#settings-devices')).toContainText('Volume levelling between albums');
    await expect(page.locator('#scan-check')).toHaveValue('5');  // new music looked for every 5 minutes
    await expect(page.locator('#scan-arriving')).toHaveText('');
    await expect(page.locator('[data-settings-sum="updates"]')).toHaveText('1.2.3 · up to date');  // the version, to check an update
    await expect(page.locator('#toast-container .action-toast')).toHaveCount(0);  // no card when up to date
    // the list: each category with a summary of what it holds
    await expect(page.locator('[data-settings-sum="devices"]')).toHaveText('2 devices · a queue per device');
    await expect(page.locator('[data-settings-sum="appearance"]')).toHaveText('Warm · default text');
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
    await expect(page.locator('.settings-hit')).toHaveCount(3);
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

  test('settings: the theme, for the whole app at once', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#settings/devices');
    await expect(page).toHaveURL(/#settings\/devices$/);  // the page stays in the address after loading
    await page.locator('#settings-devices summary').first().click();
    const power = page.locator('#settings-devices label', { hasText: 'Rated power' }).first();
    await expect(power).toBeHidden();  // for the blue meters only
    await page.evaluate(() => { location.hash = '#settings/appearance'; });  // on a phone the list is behind the page
    await expect(page.locator('#theme-select')).toHaveValue('warm');
    await expect(page.locator('#theme-select option')).toHaveText(['Warm', 'Blue glow', 'Ember']);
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
    await expect(page.locator('link[data-wx-fonts][href*="family=Saira"]')).toHaveCount(1);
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

  test('Ember: the whole app in a tube amp\'s glow, the warm meters', async ({ page }) => {
    await openLibrary(page, { status: { theme: 'ember' } });
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'ember');
    await expect(page).toHaveScreenshot('ember-library.png');
    await page.goto('/#album/1');
    await expect(page.locator('#detail-body h3').first()).toBeVisible();
    await page.waitForLoadState('networkidle');
    await expect(page).toHaveScreenshot('ember-album.png');
    await page.goto('/#now');
    await expect(page.locator('#np-full')).toBeVisible();
    await expect(page.locator('#np-full')).toHaveClass(/face-warm/);
    await expect(page.locator('#npf-seek')).toHaveClass(/wave/);
    await page.mouse.move(0, 0);
    await page.evaluate(() => document.activeElement?.blur());  // opened by its address: no keyboard focus ring in the picture
    await expect(page).toHaveScreenshot('ember-now-playing.png', { maxDiffPixels: 12000 });  // the needles move with the music
  });

  test('text size: this browser only, every text bigger, the spacing kept', async ({ page }) => {
    const sent = [];
    await mockApi(page);
    page.on('request', r => { if (r.method() === 'POST') sent.push(r.url()); });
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
    await page.goto('/#now');
    await expect(page.locator('#npf-seek')).toHaveClass(/wave/);
    await page.mouse.move(0, 0);
    await page.evaluate(() => document.activeElement?.blur());
    // the device's name is cut, it never covers the buttons beside it
    const [left, device, right] = await Promise.all(['#npf-details-btn', '#npf-device', '#npf-stage-btn'].map(s => page.locator(s).boundingBox()));
    expect(device.x).toBeGreaterThanOrEqual(left.x + left.width);
    expect(device.x + device.width).toBeLessThanOrEqual(right.x);
    await expect(page).toHaveScreenshot('text-larger-now-playing.png', { maxDiffPixels: 12000 });  // the needles move
  });

  test('fonts per theme: the theme shown asks for its own, once', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#settings/appearance');
    const links = page.locator('link[data-wx-fonts]');
    await expect(links).toHaveCount(1);  // Warm's
    await expect(links.first()).toHaveAttribute('href', /family=Noto\+Serif.*family=Manrope/);
    // a theme with fonts of its own (as a theme file would set them)
    await page.addStyleTag({ content: '[data-theme="ember"] { --wx-font-source: "family=Space+Grotesk:wght@400;700"; --wx-font-headline: "Space Grotesk", sans-serif; }' });
    await page.locator('#theme-select').selectOption('ember');
    await expect(links).toHaveCount(2);
    await expect(links.nth(1)).toHaveAttribute('href', /family=Space\+Grotesk/);
    expect(await page.evaluate(() => getComputedStyle(document.querySelector('#view-settings h2')).fontFamily)).toContain('Space Grotesk');
    await page.locator('#theme-select').selectOption('warm');
    await page.locator('#theme-select').selectOption('ember');
    await expect(links).toHaveCount(2);  // asked once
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

test.describe('Design system showcase (static/lab/)', () => {
  test('themes side by side, each panel in its own theme', async ({ page }) => {
    await page.goto('/static/lab/themes.html');
    await expect(page.locator('.lab-theme')).toHaveCount(3);
    await expect(page.locator('.lab-theme[data-theme="blue-glow"] [data-face]')).toHaveText('blue');
    await expect(page.locator('#lab-version')).toHaveText(/^v\d/);
    await page.waitForLoadState('networkidle');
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
    await link.click();
    expect(new URL(page.url()).hash).toBe('');
  });

  test('tokens: the roles of every theme, their contrast; the lab has a theme of its own', async ({ page }) => {
    await page.goto('/static/lab/tokens.html');
    await expect(page.locator('#roles td.mono').first()).toHaveText('--wx-bg');
    await expect(page.locator('#contrast tr').nth(1)).toContainText('14.4');  // on-surface on bg, Warm
    await expect(page.locator('#fonts tr[data-theme]')).toHaveCount(3);  // the fonts of every theme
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
    await page.locator('#toast-container .toast-close').first().click();
    await expect(page.locator('#toast-container .app-toast:not(.closing)')).toHaveCount(0);
    await page.mouse.move(0, 0);
    await expect(page).toHaveScreenshot('set-album.png');

    await page.getByRole('button', { name: 'Edit set' }).click();
    await page.locator('#set-ungroup').click();
    await expect(page.locator('#detail-body h3').first()).toHaveText('Paper Lanterns');
    await page.locator('#toast-container').getByText('Undo').click();
    await expect(page.locator('#detail-body h3').first()).toHaveText('Tides');
  });

  test('covers selected on the wall, in the order they are tapped', async ({ page }) => {
    await open(page, '#library');
    const card = id => page.locator(`#library-grid [data-album-id="${id}"]`);
    if (isDesktop(page)) {
      await page.locator('#select-toggle').click();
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
    await expect(page.locator('#detail-body .disc-strip button')).toHaveCount(4);  // numbers to jump to a disc
    await expect(page.locator('body')).not.toHaveClass(/selecting/);
    await page.locator('#detail-body .disc-strip').scrollIntoViewIfNeeded();
    await page.locator('.disc-strip button').nth(2).click();
    await expect(page.locator('#detail-body .disc-heading').nth(2)).toBeInViewport();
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
    for (const theme of ['blue-glow', 'ember']) {
      await page.evaluate(id => WaxDesign.apply(id), theme);
      await page.waitForLoadState('networkidle');
      const fits = await dialog(page).locator('.app-modal-content').evaluate(el => [...el.querySelectorAll('*')].every(x => x.getBoundingClientRect().right <= el.getBoundingClientRect().right + 1));
      expect(fits).toBe(true);
      await expect(page).toHaveScreenshot(`set-group-${theme}-larger.png`);
    }
  });
});

test.describe('Edit album: its details corrected, the files left alone', () => {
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
    for (const theme of ['blue-glow', 'ember']) {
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
  const SELF = { self_update: true, image: '1.2.0', image_built: NOW - 60 * 86400, previous: '1.2.2', can_go_back: true, can_update: true };
  // Now and then a fresh Chrome sets "What's new" one pixel wider, and what follows moves by that pixel (125 and 188 pixels seen)
  const WHATS_NEW = { maxDiffPixels: 250 };
  const bare = page => page.addStyleTag({ content: '#now-playing, #bottom-nav, #toast-container, #top-nav, header { display: none !important; }' });  // fixed bars over the page

  test('the card: once a day, closed for this version only', async ({ page }) => {
    await mockApi(page, { update: { ...NEWER, ...SELF } });
    await page.goto('/#library');
    const card = page.locator('#toast-container .action-toast');
    await expect(card).toContainText('wax-player 1.3.0 is available');
    await expect(card).toContainText('You have 1.2.3');
    await expect(card.locator('.action-toast-btn')).toHaveText([/What's new/, /Update/]);
    await expect(page.locator('[data-settings-badge="updates"]')).toHaveText('1.3.0');
    await page.waitForLoadState('networkidle');
    await expect(card).toHaveScreenshot('update-card.png', WHATS_NEW);
    await page.reload();
    await expect(page.locator('[data-settings-sum="updates"]')).toHaveText('1.2.3 · 1.3.0 available');  // Updates.init has run
    await expect(card).toHaveCount(0);  // shown today already
    await page.evaluate(() => localStorage.removeItem('wp.updateShown'));
    await page.reload();
    await card.locator('.action-toast-close').click();
    expect(await page.evaluate(() => localStorage.getItem('wp.updateDismissed'))).toBe('1.3.0');
  });

  test('the card of a server that cannot update itself says how to', async ({ page }) => {
    await mockApi(page, { update: NEWER });
    await page.goto('/#library');
    const card = page.locator('#toast-container .action-toast');
    await expect(card.locator('.action-toast-btn')).toHaveText([/What's new/, /How to update/]);
    await card.locator('.action-toast-btn', { hasText: 'How to update' }).click();
    await expect(page).toHaveURL(/#settings\/updates$/);
    await expect(page.locator('#updates-update')).toContainText('YAML Configurations');
    await expect(page.locator('#updates-update')).toContainText('change 1.2.3 to 1.3.0');
    await page.addStyleTag({ content: '#now-playing, #bottom-nav, #toast-container { display: none !important; }' });
    await page.waitForLoadState('networkidle');
    await expect(page.locator('#updates-settings')).toHaveScreenshot('settings-updates-by-hand.png', WHATS_NEW);
  });

  test('Settings > Updates: update from the page, confirmed, followed, then the new version', async ({ page }) => {
    await page.addInitScript(() => localStorage.setItem('wp.updateDismissed', '1.3.0'));
    await mockApi(page, { update: { ...NEWER, ...SELF } });
    await page.goto('/#settings/updates');
    await expect(page.locator('[data-settings-sum="updates"]')).toHaveText('1.2.3 · 1.3.0 available');
    await expect(page.locator('#updates-update')).toContainText('Update to 1.3.0');
    await expect(page.locator('#updates-image')).toContainText('1.2.0');
    await expect(page.locator('#updates-image')).not.toContainText('More than a year old');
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
    await expect(page.locator('#toast-container .action-toast')).toContainText('wax-player 1.3.0 is running');  // the page came back by itself
    await expect(page.locator('#updates-version')).toContainText('1.3.0');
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

  test('a release that needs a new image, an old image, the old task', async ({ page }) => {
    await mockApi(page, { update: { ...NEWER, ...SELF, can_update: false, needs_image: true, image_built: NOW - 400 * 86400, old_task: true, data_from: '1.2.9' } });
    await page.goto('/#settings/updates');
    await expect(page.locator('#updates-update')).toContainText('1.3.0 needs a new image');
    await expect(page.locator('#updates-update')).toContainText('change 1.2.0 to 1.3.0');  // the number in the project's file, not the running one
    await expect(page.locator('#updates-image')).toContainText('More than a year old');
    await expect(page.locator('.update-note')).toHaveText([/last used with 1.2.9/, /no longer needed/]);
    await bare(page);
    await page.waitForLoadState('networkidle');
    await expect(page.locator('#updates-settings')).toHaveScreenshot('settings-updates-image.png', WHATS_NEW);
  });

  test('offline: no check, the switch off', async ({ page }) => {
    await mockApi(page, { update: { latest: '', check: { on: true, locked: false, offline: true, checked: 0, error: '' } } });
    await page.goto('/#settings/updates');
    await expect(page.locator('#updates-check input')).toBeDisabled();
    await expect(page.locator('#updates-check input')).not.toBeChecked();
    await expect(page.locator('#updates-check')).toContainText('Offline mode');
    await expect(page.locator('[data-settings-sum="updates"]')).toHaveText('1.2.3 · not checked');
  });

  test('Find a setting knows the update', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#settings');
    await page.locator('#settings-find').fill('upgrade');
    await expect(page.locator('#settings-results')).toContainText('Update now');
  });
});
