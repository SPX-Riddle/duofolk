import { defineConfig } from '@playwright/test';
export default defineConfig({
  testDir: './e2e',
  timeout: 150000,
  workers: 1,
  retries: 0,
  use: {
    browserName: 'chromium',
    channel: process.env.PLAYWRIGHT_CHANNEL,
    locale: 'en-US',
    trace: 'retain-on-failure',
    video: 'retain-on-failure',
    screenshot: 'only-on-failure',
  },
  reporter: [['list'], ['json', { outputFile: 'test-results/results.json' }]],
  webServer: [
    {
      command: 'corepack pnpm exec vite --port 5173',
      url: 'http://127.0.0.1:5173/chat/login',
      reuseExistingServer: false,
      env: { DUOFOLK_BASE_PATH: '/chat' },
    },
    {
      command: 'corepack pnpm exec vite --port 5174',
      url: 'http://127.0.0.1:5174/nested/site/login',
      reuseExistingServer: false,
      env: { DUOFOLK_BASE_PATH: '/nested/site' },
    },
    {
      command: 'corepack pnpm exec vite preview --port 5175',
      url: 'http://127.0.0.1:5175/login',
      reuseExistingServer: false,
      env: { DUOFOLK_BASE_PATH: '/' },
    },
    {
      command: 'corepack pnpm exec vite preview --port 5176',
      url: 'http://127.0.0.1:5176/deep/chat/login',
      reuseExistingServer: false,
      env: { DUOFOLK_BASE_PATH: '/deep/chat' },
    },
  ],
});
