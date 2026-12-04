// @ts-check
const { test, expect } = require('@playwright/test');
const { mockApi } = require('./fixtures');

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
  await expect(page.locator('#detail-modal.active')).toBeVisible();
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

  test('nothing playing, no device', async ({ page }) => {
    await openLibrary(page, { player: null });
    await expect(page.locator('#now-playing')).toBeHidden();
    await expect(page.locator('#renderer-name')).toHaveText('Choose a device');
  });
});

test.describe('Album', () => {
  test('album page', async ({ page }) => {
    await openAlbum(page, 1);
    await expect(page.locator('#detail-body')).toContainText('Play next');
    await expect(page).toHaveScreenshot('album.png');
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

  test('up next', async ({ page }) => {
    await openLibrary(page);
    await page.locator('#np-queue').click();
    await expect(page.locator('#queue-list')).toContainText('Up next');
    await expect(page).toHaveScreenshot('queue.png');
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

  test('settings', async ({ page }) => {
    await mockApi(page);
    await page.goto('/#settings');
    await expect(page.locator('#settings-folders')).toContainText('/volume1/music');
    await page.waitForLoadState('networkidle');
    await expect(page).toHaveScreenshot('settings.png');
  });
});
