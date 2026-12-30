// @ts-check
const fs = require('node:fs'), path = require('node:path');
const { test, expect } = require('@playwright/test');
const { mockApi } = require('./fixtures');
const { OUT, words, make } = require('../../tools/page_style.js');
const { watch, missed } = require('./page-style');

test('the ready-made style is that of the page: after a new style name, npm run style', async ({ browser, page }) => {
  test.skip(page.viewportSize().width < 768, 'once is enough');
  const css = await make(browser, words()), same = fs.readFileSync(OUT, 'utf8') === css;
  if (!same) fs.writeFileSync(path.join(__dirname, '../../test-results/page-style.css'), css);  // it comes with a failed run on GitHub
  expect(same, 'static/page-style.css is old: npm run style, or take page-style.css from this run').toBe(true);
});

test('the page has its style without a script, and a name put together from pieces is found', async ({ browser, page }) => {
  await watch(page);
  await mockApi(page);
  await page.goto('/#library');
  await expect(page.locator('#library-grid > *').first()).toBeVisible();
  expect(await page.evaluate(() => 'tailwind' in window)).toBe(false);
  await page.evaluate(() => document.body.insertAdjacentHTML('beforeend', '<p id="soon-gone" class="mt-[123px] our-own-name-7 px-4">x</p>'));
  await page.evaluate(() => document.getElementById('soon-gone').remove());
  expect(await missed(page, browser)).toEqual([`mt-[${123}px]`]);
});
