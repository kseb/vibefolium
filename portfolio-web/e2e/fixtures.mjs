import { test as base, expect } from '@playwright/test';
import { readFile } from 'node:fs/promises';
import { resolve } from 'node:path';
export { expect };
export const test = base.extend({
  diagnostics: [async ({ page }, use, testInfo) => {
    const messages = [];
    page.on('console', message => { if (message.type() === 'error' || message.type() === 'warning') messages.push(`${message.type()}: ${message.text()}`); });
    page.on('pageerror', error => messages.push(`pageerror: ${error.message}`));
    await use();
    await testInfo.attach('browser-console', { body: messages.join('\n'), contentType: 'text/plain' });
    if (testInfo.status !== testInfo.expectedStatus) {
      for (const name of ['backend', 'frontend']) {
        const content = await readFile(resolve(process.env.E2E_RUNTIME, `${name}.log`), 'utf8').catch(() => 'Log unavailable');
        await testInfo.attach(`${name}-log`, { body: content.slice(-100_000), contentType: 'text/plain' });
      }
    }
  }, { auto: true }],
});
