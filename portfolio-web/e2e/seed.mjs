import { chromium } from '@playwright/test';
import { readFile, writeFile } from 'node:fs/promises';
import { resolve } from 'node:path';
export const baseURL = 'http://127.0.0.1:14200';
export async function login(page, user = 'Alice') {
  await page.goto(`${baseURL}/login`);
  await page.getByRole('link', { name: /Sign in with Pocket ID|Mit Pocket ID anmelden/ }).click();
  await page.getByRole('button', { name: `Test ${user}`, exact: true }).click();
  await page.waitForURL(`${baseURL}/`);
  await page.getByRole('heading', { name: /My portfolios|Meine Portfolios/, exact: true }).waitFor();
}
export async function api(context, method, path, options = {}) {
  await context.request.get(`${baseURL}/api/auth/me`);
  const cookies = await context.cookies(baseURL);
  const csrf = cookies.find(cookie => cookie.name === 'XSRF-TOKEN')?.value;
  const response = await context.request.fetch(`${baseURL}${path}`, {
    method, ...options, headers: { 'X-XSRF-TOKEN': decodeURIComponent(csrf ?? ''), ...options.headers }, timeout: 120_000,
  });
  if (!response.ok()) throw new Error(`${method} ${path}: ${response.status()} ${(await response.text()).slice(0, 1000)}`);
  return response;
}
export async function importPortfolio(context, runtime, name, fixture = 'accounts.xml') {
  const response = await api(context, 'POST', '/api/workspaces/imports', { multipart: {
    name, file: { name: fixture, mimeType: 'application/xml', buffer: await readFile(resolve(runtime, fixture)) },
  } });
  return (await response.json()).workspace;
}
export async function seed(runtime, signal) {
  const browser = await chromium.launch();
  const abort = () => { void browser.close(); };
  signal?.addEventListener('abort', abort, { once: true });
  try {
    const manifest = {};
    for (const user of ['Alice', 'Bob']) {
      const context = await browser.newContext({ locale: 'en-US' });
      const page = await context.newPage();
      await context.tracing.start({ screenshots: true, snapshots: true });
      try { await login(page, user); }
      catch (error) {
        await page.screenshot({ path: resolve(runtime, 'seed-failure.png'), fullPage: true });
        await writeFile(resolve(runtime, 'seed-failure.txt'), `${page.url()}\n${await page.locator('body').innerText()}`);
        await context.tracing.stop({ path: resolve(runtime, 'seed-failure.zip') });
        throw new Error(`Seeding login failed at ${page.url()}: ${error.message}`);
      }
      await context.tracing.stop();
      manifest[user] = {};
      if (user === 'Alice') {
        manifest[user].empty = await (await api(context, 'POST', '/api/workspaces', { data: { name: 'TEST · Empty', baseCurrency: 'EUR' } })).json();
        manifest[user].representative = await importPortfolio(context, runtime, 'TEST · Representative', 'representative.xml');
        manifest[user].large = await importPortfolio(context, runtime, 'TEST · Large · 2000 trades', 'large.xml');
      } else {
        manifest[user].private = await importPortfolio(context, runtime, 'TEST · Bob private');
      }
      await context.storageState({ path: resolve(runtime, `${user.toLowerCase()}-auth.json`) });
      await context.close();
    }
    await writeFile(resolve(runtime, 'seed.json'), JSON.stringify(manifest, null, 2));
  } finally { signal?.removeEventListener('abort', abort); await browser.close(); }
}
