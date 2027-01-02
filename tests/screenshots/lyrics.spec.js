// Lyrics on the Now Playing screen (static/js/lyrics.js): from files beside the music, an experiment. All words are invented.
const { test, expect } = require('@playwright/test');
const { mockApi } = require('./fixtures');

const AT = 83;  // seconds into the track: the fourth line

/** The screen, with a track that has lyrics; `shown`: they were on already. */
async function openNow(page, kind = 'synced', { shown = true, ...opts } = {}) {
  const asked = [];
  page.on('request', r => { if (/\/api\/(player\/seek|tracks\/\d+\/lyrics)$/.test(r.url())) asked.push([r.url().split('/').pop(), r.postDataJSON()]); });
  await mockApi(page, { lyrics: kind, player: { playing: false, transport: 'PAUSED_PLAYBACK', position: AT }, ...opts });
  if (shown) await page.addInitScript(() => localStorage.setItem('wp.npLyrics', localStorage.getItem('wp.npLyrics') ?? '1'));
  await page.goto('/?now');
  await expect(page.locator('#npf-title')).not.toBeEmpty();
  await page.waitForLoadState('networkidle');
  return asked;
}

const box = (page, s) => page.locator(s).first().boundingBox();
const lines = page => page.locator('#npf-ly-lines .ly-words');

test('the button is there for a track with lyrics only; they take the cover\'s place or that of the small meters, and nothing else moves', async ({ page }) => {
  const asked = await openNow(page, 'synced', { shown: false });
  const button = page.getByRole('button', { name: 'Lyrics' });
  await expect(button).toHaveAttribute('aria-pressed', 'false');
  expect(asked, 'nothing is asked before they are wanted').toEqual([]);
  const places = () => Promise.all(['#npf-title', '#npf-play', '#npf-seek', '#npf-heart', '#npf-art', '#npf-lyrics-btn'].map(async s => Object.values(await box(page, s)).map(Math.round)));
  const before = await places();
  await button.click();
  await expect(button).toHaveAttribute('aria-pressed', 'true');
  await expect(lines(page).first()).toBeVisible();
  await page.waitForTimeout(400);
  expect(await places()).toEqual(before);
  const [words, cover, title, play] = await Promise.all(['#npf-lyrics', '#npf-art', '#npf-title', '#npf-play'].map(s => box(page, s)));
  if (page.viewportSize().width > 1000) {
    await expect(page.locator('#npf-cover')).toBeVisible();
    await expect(page.locator('#npf-meters')).toBeHidden();
    expect(words.y).toBeGreaterThanOrEqual(title.y + title.height);
    expect(words.y + words.height).toBeLessThanOrEqual(play.y);
  } else {
    expect(words).toEqual(cover);
    await expect(page.locator('#npf-cover')).toHaveCSS('opacity', '0');
  }
  await page.reload();
  await expect(lines(page).first(), 'they are there again').toBeVisible();
  await button.click();
  await expect(page.locator('#npf-lyrics')).toBeHidden();
  await expect(page.locator('#npf-cover')).toHaveCSS('opacity', '1');
});

test('without lyrics, and while they are turned off, nothing of them is there', async ({ page }) => {
  await openNow(page, '');
  await expect(page.locator('#npf-lyrics-btn')).toBeHidden();
  await expect(page.locator('#npf-lyrics')).toBeHidden();
  await expect(page.locator('#npf-cover')).toHaveCSS('opacity', '1');
});

test('the sung line: marked, its top at a third; a tap on another one plays from there', async ({ page }) => {
  const asked = await openNow(page);
  const sung = page.locator('#npf-ly-lines [aria-current]');
  await expect(sung).toHaveText('With paper sails and empty nets');
  const third = async () => {
    const [b, l] = [await box(page, '#npf-ly-lines'), await box(page, '#npf-ly-lines .sung')];
    return Math.abs(l.y - b.y - b.height / 3);
  };
  await expect.poll(third).toBeLessThan(3);
  await expect(page).toHaveScreenshot('lyrics.png');
  await lines(page).filter({ hasText: 'And all the boats' }).first().click();
  await expect(sung).toContainText('And all the boats');
  expect(asked.filter(a => a[0] === 'seek').map(a => a[1].position)).toEqual([74]);  // 74.5: a device takes whole seconds
  await expect.poll(third).toBeLessThan(3);
});

test('by hand: it does not follow, "Current line" is under the lines and brings it back', async ({ page }) => {
  await openNow(page);
  const now = page.getByRole('button', { name: 'Current line' });
  await expect(now).toBeHidden();
  await page.locator('#npf-ly-lines').hover();
  await page.mouse.wheel(0, 400);
  await expect(now).toBeVisible();
  await expect(now.locator('i')).toHaveClass(/bi-arrow-up/);
  const [b, l] = [await box(page, '#npf-ly-now'), await box(page, '#npf-ly-lines')];
  expect(l.y + l.height, 'no word under the button').toBeLessThanOrEqual(b.y);
  const at = await page.locator('#npf-ly-lines').evaluate(el => el.scrollTop);
  await page.evaluate(() => pollPlayer?.());
  await page.waitForTimeout(300);
  expect(await page.locator('#npf-ly-lines').evaluate(el => el.scrollTop), 'an answer of the player moves nothing').toBe(at);
  await expect(page).toHaveScreenshot('lyrics-by-hand.png');
  await now.click();
  await expect(now).toBeHidden();
  await expect(page.locator('#npf-ly-lines .sung')).toBeInViewport();
});

test('a line that the edge cuts fades out, a whole one does not', async ({ page }) => {
  await openNow(page);
  for (let y = 0; y < 300; y += 23) {
    const wrong = await page.locator('#npf-ly-lines').evaluate(async (el, y) => {
      el.scrollTop = y;
      await new Promise(done => setTimeout(done, 60));  // a scroll is looked at with the next picture
      const all = el.getBoundingClientRect(), gap = 0.7 * parseFloat(getComputedStyle(el).fontSize);
      const top = all.top + (el.classList.contains('cut-above') ? gap : 0), foot = all.bottom - (el.classList.contains('cut-below') ? gap : 0);
      const out = [];
      for (const w of el.querySelectorAll('.ly-words')) {
        const r = w.getBoundingClientRect(), pad = parseFloat(getComputedStyle(w).paddingTop), [a, b] = [r.top + pad, r.bottom - pad];
        const whole = a >= all.top && b <= all.bottom, cut = (a < all.top && b > all.top + 8) || (b > all.bottom && a < all.bottom - 8);
        if (whole && (a < top - 1 || b > foot + 1)) out.push(['faded', w.textContent, y, a - top, foot - b]);
        if (cut && top === all.top && foot === all.bottom) out.push(['not faded', w.textContent, y]);
      }
      return out;
    }, y);
    expect(wrong).toEqual([]);
  }
});

test('the keyboard: one stop, the arrows go from line to line, Enter plays from there', async ({ page }) => {
  const asked = await openNow(page);
  await page.locator('#npf-lyrics-btn').evaluate(el => el.focus());
  for (let n = 0; n < 12 && !await page.evaluate(() => !!document.activeElement.closest('#npf-ly-lines')); n++) await page.keyboard.press('Shift+Tab');
  await expect(page.locator('#npf-ly-lines .sung .ly-words'), 'first the line that is sung').toBeFocused();
  await page.keyboard.press('Home');
  await page.keyboard.press('ArrowDown');
  await page.keyboard.press('ArrowDown');
  await expect(lines(page).nth(2)).toBeFocused();
  await expect(page.getByRole('button', { name: 'Current line' })).toBeVisible();
  await page.keyboard.press('Tab');
  expect(await page.evaluate(() => !!document.activeElement.closest('#npf-ly-lines')), 'Tab leaves the lines').toBe(false);
  await page.keyboard.press('Shift+Tab');
  await expect(lines(page).nth(2), 'and comes back to the one it left').toBeFocused();
  await page.keyboard.press('Enter');
  await expect.poll(() => asked.filter(a => a[0] === 'seek').length).toBe(1);
  await expect(page.locator('#npf-ly-lines [aria-current]')).toContainText('And all the boats');
});

test('the keyboard comes in during a part without words: the line after it', async ({ page }) => {
  await openNow(page, 'synced', { player: { playing: false, position: 104 } });
  await expect(page.locator('#npf-ly-lines .sung')).toHaveClass(/ly-pause/);
  await page.locator('#npf-lyrics-btn').focus();
  for (let n = 0; n < 12 && !await page.evaluate(() => !!document.activeElement.closest('#npf-ly-lines')); n++) await page.keyboard.press('Shift+Tab');
  await expect(lines(page).filter({ hasText: 'The tide has somewhere else to be' }).first()).toBeFocused();
});

test('two lines at the same time, and a part without words', async ({ page }) => {
  await openNow(page, 'synced', { player: { playing: false, position: 88 } });
  const sung = page.locator('#npf-ly-lines .sung');
  await expect(sung.locator('.ly-first')).toHaveText('You count the windows on the hill');
  await expect(sung.locator('.ly-second')).toHaveText('Du zählst die Fenster auf dem Hügel');
  await expect(page).toHaveScreenshot('lyrics-two-lines.png');
  await page.locator('.ly-pause').first().evaluate(el => el.scrollIntoView());
  await expect(page.locator('.ly-pause').first()).toHaveAttribute('aria-hidden', 'true');
});

test('lyrics without times: plain text, nothing to press', async ({ page }) => {
  await openNow(page, 'plain');
  await expect(page.locator('#npf-ly-lines .ly-text').first()).toHaveText('The harbour lamps are burning low');
  await expect(lines(page)).toHaveCount(0);
  await page.locator('#npf-ly-lines').hover();
  await page.mouse.wheel(0, 200);
  await expect.poll(() => page.locator('#npf-ly-lines').evaluate(el => el.scrollTop)).toBeGreaterThan(10);
  await expect(page.locator('#npf-ly-now')).toBeHidden();
  await page.locator('#npf-ly-lines').evaluate(el => { el.scrollTop = 0; });
  await expect(page).toHaveScreenshot('lyrics-plain.png');
});

test('the words of a file are text, never a part of the page', async ({ page }) => {
  await mockApi(page, { lyrics: 'synced', player: { playing: false, position: AT } });
  await page.route('**/api/tracks/*/lyrics', r => r.fulfill({ json: { kind: 'synced', lines: [{ at: 1, text: '<img src=x onerror=alert(1)><b>bold</b>' }] } }));
  await page.addInitScript(() => localStorage.setItem('wp.npLyrics', '1'));
  await page.goto('/?now');
  await expect(lines(page).first()).toHaveText('<img src=x onerror=alert(1)><b>bold</b>');
  expect(await page.locator('#npf-ly-lines img, #npf-ly-lines b').count()).toBe(0);
});

test('the big meters: the button brings the cover and the lyrics; the details and the lyrics are one place on a phone', async ({ page }) => {
  await openNow(page);
  await page.locator('#npf-stage-btn').click();
  const button = page.getByRole('button', { name: 'Lyrics' });
  await expect(button).toHaveAttribute('aria-pressed', 'false');
  await expect(page.locator('#npf-lyrics')).toBeHidden();
  await button.click();
  await expect(button).toHaveAttribute('aria-pressed', 'true');
  await expect(lines(page).first()).toBeVisible();
  await page.locator('#npf-details-btn').click();
  await expect(page.locator('#npf-details')).toHaveCSS('opacity', '1');
  await expect(button).toHaveAttribute('aria-pressed', String(page.viewportSize().width > 1000));
  if (page.viewportSize().width > 1000) return;
  await button.click();
  await expect(page.locator('#npf-details')).toHaveCSS('opacity', '0');
  await expect(lines(page).first()).toBeVisible();
});

test('the wheel under the lines scrolls them, and is never the volume', async ({ page }) => {
  await openNow(page);
  const volume = [];
  page.on('request', r => { if (r.url().includes('/volume')) volume.push(r.url()); });
  await page.locator('#npf-ly-lines').hover();
  await page.mouse.wheel(0, 300);
  await page.locator('#npf-ly-now').hover();
  const at = () => page.locator('#npf-ly-lines').evaluate(el => el.scrollTop);
  const before = await at();
  await page.mouse.wheel(0, 120);
  await expect.poll(at).toBeGreaterThan(before);
  await page.waitForTimeout(300);
  expect(volume).toEqual([]);
});

test('from the big meters the info button shows the details, also where the lyrics have their place', async ({ page }) => {
  await openNow(page);
  await page.locator('#npf-stage-btn').click();
  await page.locator('#npf-details-btn').click();
  await expect(page.locator('#npf-details')).toHaveCSS('opacity', '1');
});

test('an answer that does not come: asked again later, and not while the screen is closed', async ({ page }) => {
  await page.clock.install();
  await mockApi(page, { lyrics: 'synced', player: { playing: false, position: AT } });
  let asked = 0;
  await page.route('**/api/tracks/*/lyrics', r => { asked++; return r.fulfill({ status: 500, json: { error: 'x' } }); });
  await page.addInitScript(() => localStorage.setItem('wp.npLyrics', '1'));
  await page.goto('/?now');
  await expect(page.locator('.ly-say')).toHaveText('The lyrics did not come. Trying again.');
  expect(asked).toBe(1);
  await page.clock.fastForward(5100);
  await expect.poll(() => asked).toBe(2);
  await page.clock.fastForward(5100);
  expect(asked, 'twice as long each time').toBe(2);
  await page.evaluate(() => closeNowPlaying());
  await page.clock.fastForward(60000);
  await page.clock.fastForward(60000);
  expect(asked).toBe(2);
});

test('scrolled by hand, they stay there when the place on the page is another one', async ({ page }) => {
  test.skip(page.viewportSize().width < 1000, 'one place only');
  await openNow(page);
  await page.locator('#npf-ly-lines').hover();
  await page.mouse.wheel(0, 300);
  const at = () => page.locator('#npf-ly-lines').evaluate(el => el.scrollTop);
  await expect.poll(at).toBeGreaterThan(200);
  await page.waitForTimeout(200);
  await page.setViewportSize({ width: 820, height: 1180 });
  await expect(page.locator('#npf-art > #npf-lyrics')).toBeVisible();
  expect(await at()).toBeGreaterThan(200);
  await expect(page.locator('#npf-ly-now')).toBeVisible();
});

test('settings: lyrics are off until they are turned on, and then it says how many there are', async ({ page }) => {
  const server = { lyrics: '', status: { scan: { running: false, finished_at: 100 } } };
  await mockApi(page, server);
  await page.goto('/#settings/experimental');
  const lyrics = page.getByRole('switch', { name: 'Lyrics' }), told = page.locator('#settings-lyrics-says');
  await expect(lyrics).not.toBeChecked();
  await expect(told).toHaveText('');  // nothing is said when the page is opened
  await lyrics.focus();
  await page.keyboard.press('Space');
  await expect(told).toHaveText('Looking for lyrics files');
  await expect(page.locator('#settings-lyrics')).toContainText('Looking for lyrics files');
  server.lyrics = 'synced';
  server.status.scan = { running: false, finished_at: 200 };  // over between two looks
  await expect(page.locator('#settings-lyrics')).toContainText('1,200 of 12,000 tracks have lyrics');
  await expect(told).toHaveText('1,200 of 12,000 tracks have lyrics');
  await expect(lyrics).toBeFocused();
  await lyrics.blur();
  await expect(page.locator('#settings-lyrics')).toHaveScreenshot('settings-lyrics.png');
});
