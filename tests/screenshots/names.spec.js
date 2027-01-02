// What a screen reader says of the page: names, values and the title of the tab.
const { test, expect } = require('@playwright/test');
const { mockApi, ALBUMS } = require('./fixtures');

test('each heart says what it likes, the same before and after', async ({ page }) => {
  await mockApi(page);
  await page.route('**/api/like', r => r.fulfill({ json: { liked: r.request().postDataJSON().liked } }));
  await page.goto('/#album/1');
  const row = page.locator('#detail-body .track-row').first();
  const heart = row.locator('.heart-btn');
  const name = `Like ${await row.locator('.track-name').textContent()}`;
  await expect(heart).toHaveAccessibleName(name);
  await heart.click();
  await expect(heart).toHaveAttribute('aria-pressed', 'true');
  await expect(heart).toHaveAccessibleName(name);
  await expect(page.locator(`#detail-body [data-like="album:1"]`)).toHaveAccessibleName(`Like ${ALBUMS[0].title}`);
  for (const at of ['/#library/tracks', '/#library']) {
    await page.goto(at);
    await page.waitForLoadState('networkidle');
    const names = await page.locator('.heart-btn').evaluateAll(all => all.map(b => b.getAttribute('aria-label')));
    expect(names.length).toBeGreaterThan(0);
    for (const n of names) expect(n).toMatch(/^Like \S/);
  }
});

test('the main button says what it will do, in the bar and on Now Playing; the large seek bar says the time', async ({ page }) => {
  const opts = { player: { playing: false, transport: 'PAUSED_PLAYBACK' } };
  await mockApi(page, opts);
  await page.goto('/');
  await expect(page.locator('#np-play')).toHaveAccessibleName('Play');
  await page.evaluate(() => openNowPlaying());
  await expect(page.locator('#npf-play')).toHaveAccessibleName('Play');
  await expect(page.locator('#npf-seek')).toHaveAttribute('aria-valuetext', '1:23 of 3:41');
  await page.evaluate(() => _applyState({ ...playerState, playing: true, transport: 'PLAYING' }));
  await expect(page.locator('#npf-play')).toHaveAccessibleName('Pause');
  await expect(page.locator('#np-play')).toHaveAttribute('aria-label', 'Pause');
});

test('each page has a title of its own', async ({ page }) => {
  await mockApi(page);
  const at = async (hash, title) => {
    await page.evaluate(h => { location.hash = h; }, hash);
    await expect(page).toHaveTitle(title);
  };
  await page.goto('/');
  await expect(page).toHaveTitle('Albums · Wax Player');
  await at('#library/genres', 'Genres · Wax Player');
  await at('#album/1', `${ALBUMS[0].title} · Wax Player`);
  await at('#album/2', `${ALBUMS[1].title} · Wax Player`);
  await at('#stats', 'Stats · Wax Player');
  await at('#settings', 'Settings · Wax Player');
  await at('#settings/backup', 'Backup · Wax Player');
  await at('#now', 'Now Playing · Wax Player');
  await page.goBack();
  await expect(page).toHaveTitle('Backup · Wax Player');
});
