import { defineConfig, devices } from '@playwright/test';
import { resolve } from 'node:path';
if (!process.env.E2E_RUNTIME) throw new Error('Use npm run test:e2e to start an isolated, seeded environment.');
export default defineConfig({
  testDir: '.', testMatch: '*.spec.mjs', fullyParallel: false, workers: 1, retries: 0,
  timeout: 120_000, expect: { timeout: 20_000 },
  outputDir: resolve(process.env.E2E_RUNTIME, 'browser-artifacts'),
  reporter: [['list'], ['html', { outputFolder: resolve(process.env.E2E_RUNTIME, 'report'), open: 'never' }]],
  use: { actionTimeout: 15_000, navigationTimeout: 30_000, baseURL: 'http://127.0.0.1:14200', locale: 'en-US', trace: 'retain-on-failure', screenshot: 'only-on-failure', video: 'retain-on-failure' },
  projects: [{ name: 'desktop', use: { ...devices['Desktop Chrome'] } },
    { name: 'mobile', use: { ...devices['Pixel 7'], defaultBrowserType: 'chromium' } }],
});
