import { defineConfig, devices } from '@playwright/test';

const artifacts = process.env.E2E_ARTIFACT_DIR ?? 'test-results';

export default defineConfig({
  testDir: './e2e',
  testMatch: '**/*.spec.ts',
  fullyParallel: false,
  // Both viewport projects exercise one shared tenant and its catalog version.
  // Run them sequentially so one project's catalog update cannot stale the other's verification.
  workers: 1,
  forbidOnly: Boolean(process.env.CI),
  retries: process.env.CI ? 1 : 0,
  reporter: [['list'], ['html', { outputFolder: `${artifacts}/report`, open: 'never' }]],
  outputDir: `${artifacts}/results`,
  timeout: 45_000,
  expect: { timeout: 8_000 },
  use: {
    baseURL: process.env.E2E_BASE_URL ?? 'http://127.0.0.1:18081',
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
  },
  projects: [
    { name: 'desktop-chromium', use: { ...devices['Desktop Chrome'] } },
    { name: 'mobile-chromium', use: { ...devices['Pixel 7'] } },
  ],
});
