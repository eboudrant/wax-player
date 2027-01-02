// The charts of Stats with the keyboard and for a screen reader: their numbers are in a table, and in the bubble that the arrows show.
const { test, expect } = require('@playwright/test');
const { mockApi } = require('./fixtures');

async function open(page) {
  await mockApi(page);
  await page.goto('/#stats');
  await expect(page.locator('.tl-chart')).toBeVisible();
  await page.waitForLoadState('networkidle');
}

test('the numbers of both charts are in a table', async ({ page }) => {
  await open(page);
  const over = page.getByRole('table', { name: /^Time heard per/ });
  const tips = await page.locator('.tl-col').evaluateAll(all => all.map(el => el.dataset.tip.split('|')).filter(([, v]) => v !== 'Nothing played'));
  expect(tips.length).toBeGreaterThan(3);
  const rows = await over.locator('tbody tr').evaluateAll(all => all.map(r => [...r.children].map(c => c.textContent)));
  expect(rows.map(([when, heard, n]) => [when, `${heard} · ${n} track${n === '1' ? '' : 's'}`])).toEqual(tips);
  const week = page.getByRole('table', { name: 'Time heard by weekday and hour' });
  await expect(week.locator('tbody tr')).toHaveCount(7);
  await expect(week.locator('thead th')).toHaveCount(25);
  await expect(week.locator('tbody th').first()).toHaveText('Mondays');
});

for (const [chart, row] of [['.tl-cols', 0], ['.hm', 24]]) test(`one Tab stop, and the arrows show the bubble: ${chart}`, async ({ page }) => {
  await open(page);
  const marks = page.locator(`${chart} [data-tip]`), stop = page.locator(`${chart} [tabindex="0"]`), bubble = page.locator('#chart-tip');
  await expect(stop).toHaveCount(1);
  const at = () => marks.evaluateAll(all => all.indexOf(document.activeElement));
  const says = async () => (await marks.nth(await at()).getAttribute('data-tip')).split('|');
  await stop.evaluate(el => el.focus({ focusVisible: true }));
  const first = await at();
  await expect(bubble).toBeVisible();
  for (const [key, by] of [['ArrowLeft', -1], ['ArrowLeft', -1], ['ArrowRight', 1], ...(row ? [['ArrowUp', -row], ['ArrowDown', row]] : [])]) {
    const was = await at();
    await page.keyboard.press(key);
    const now = await at();
    expect(now).toBe(was + by >= 0 && was + by < await marks.count() ? was + by : was);
    await expect(bubble).toBeVisible();
    for (const part of await says()) await expect(bubble).toContainText(part);
    await expect(marks.nth(now)).toHaveAccessibleName((await says()).join(': '));
  }
  await expect(stop, 'still one').toHaveCount(1);
  await page.keyboard.press('Home');
  expect(await at()).toBe(row ? first - (first % row) : 0);
  await page.keyboard.press('ArrowLeft');
  await page.keyboard.press('End');
  await page.keyboard.press('Escape');
  await expect(bubble).toBeHidden();
  expect(await at(), 'the focus stays').toBeGreaterThan(-1);
  await page.keyboard.press('Tab');
  expect(await at(), 'one Tab, and out').toBe(-1);
});

test('the chosen period and step are said, and the keyboard stays on the step', async ({ page }) => {
  await open(page);
  const pressed = box => page.locator(`${box} [aria-pressed="true"]`);
  await expect(pressed('#stats-periods')).toHaveText('All time');
  await page.getByRole('button', { name: '30 days' }).click();
  await expect(pressed('#stats-periods')).toHaveText('30 days');
  await expect(pressed('#stats-over-time')).toHaveText('Auto');
  await page.getByRole('button', { name: 'Week', exact: true }).focus();
  await page.keyboard.press('Enter');
  await expect(pressed('#stats-over-time')).toHaveText('Week');
  await expect(page.getByRole('button', { name: 'Week', exact: true })).toBeFocused();
  await expect(page.getByRole('table', { name: 'Time heard per week' })).toHaveCount(1);
});

test('at 200% on a phone the square with the focus and its bubble are above the player bar', async ({ page }) => {
  await page.setViewportSize({ width: 195, height: 422 });
  await open(page);
  await page.locator('.hm [tabindex="0"]').evaluate(el => el.focus({ focusVisible: true }));
  for (const key of ['ArrowDown', 'ArrowDown', 'ArrowDown', 'ArrowDown', 'ArrowDown', 'ArrowDown', 'End']) await page.keyboard.press(key);
  await page.waitForTimeout(200);
  const [mark, bubble, bar] = await Promise.all(['.hm [tabindex="0"]', '#chart-tip', '#now-playing'].map(s => page.locator(s).boundingBox()));
  expect(mark.y + mark.height).toBeLessThanOrEqual(bar.y);
  expect(bubble.y + bubble.height).toBeLessThanOrEqual(mark.y + 1);
  expect(bubble.x + bubble.width).toBeLessThanOrEqual(195);
});
