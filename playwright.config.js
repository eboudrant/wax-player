// @ts-check
const { defineConfig } = require('@playwright/test');

// Same setup as More'Wax: tests run in Docker (Dockerfile.test) so screenshots are identical on macOS and Linux CI.
// The API is mocked with fake data (tests/screenshots/fixtures.js): the server only serves the UI files.
module.exports = defineConfig({
  testDir: './tests/screenshots',
  snapshotPathTemplate: '{snapshotDir}/{projectName}/{arg}{ext}',
  timeout: 30_000,
  fullyParallel: true,
  retries: process.env.CI ? 1 : 0,
  expect: {
    toHaveScreenshot: { maxDiffPixels: 0, animations: 'disabled', caret: 'hide' },
  },
  use: {
    baseURL: 'http://127.0.0.1:8792',
    deviceScaleFactor: 1,
    colorScheme: 'dark',
    timezoneId: 'UTC',
    locale: 'en-US',
  },
  projects: [
    { name: 'mobile', use: { viewport: { width: 390, height: 844 }, hasTouch: true } },
    { name: 'desktop', use: { viewport: { width: 1280, height: 800 } } },
  ],
  webServer: {
    // no music folder, no device discovery, no online lookups: only the UI files are served
    command: 'HTTP_PORT=8792 DATA_DIR=/tmp/wax-screens MUSIC_DIR=/tmp/wax-screens/none METADATA_ONLINE=0 RENDERER_FILTER=no-device SCAN_INTERVAL_MIN=0 python3 server.py',
    port: 8792,
    reuseExistingServer: false,
    timeout: 30_000,
  },
});
