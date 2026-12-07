import { defineConfig } from '@playwright/test';

const baseURL = 'http://127.0.0.1:4319';

export default defineConfig({
  testDir: './tests',
  forbidOnly: true,
  workers: 2,
  reporter: 'list',
  use: { baseURL, browserName: 'chromium', channel: process.env.PLAYWRIGHT_CHANNEL },
  webServer: {
    // Disable the development API proxy even for traffic initiated by the browser's download manager.
    command: 'npm start -- --host 127.0.0.1 --port 4319 --proxy-config tests/proxy.conf.json',
    url: baseURL,
    reuseExistingServer: false,
    timeout: 120_000
  }
});
