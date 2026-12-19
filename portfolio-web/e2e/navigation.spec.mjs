import { test, expect } from './fixtures.mjs';
import { readFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { login, api, baseURL } from './seed.mjs';
const runtime = process.env.E2E_RUNTIME;
const manifest = JSON.parse(await readFile(resolve(runtime, 'seed.json'), 'utf8'));

test('portfolio actions are visible up front and work from the keyboard', async ({ page }) => {
  await login(page);
  const create = page.getByRole('button', { name: 'Create portfolio', exact: true });
  const upload = page.getByRole('main').getByRole('button', { name: 'Import file', exact: true });
  await expect(create).toBeInViewport();
  await expect(upload).toBeInViewport();
  await upload.click();
  const importDialog = page.getByRole('dialog', { name: 'Import Portfolio Performance file' });
  await expect(importDialog.getByLabel('Choose file')).toBeFocused();
  const password = importDialog.getByLabel('Password (encrypted files only)');
  await expect(password).toBeHidden();
  await importDialog.getByText('Optional import settings', { exact: true }).click();
  await password.fill('test password');
  await page.keyboard.press('Escape');
  await expect(importDialog).toBeHidden();
  await expect(upload).toBeFocused();
  await upload.press('Enter');
  await expect(importDialog).toBeVisible();
  await expect(password).toBeHidden();
  await importDialog.getByText('Optional import settings', { exact: true }).click();
  await expect(password).toHaveValue('');
  await importDialog.getByRole('button', { name: 'Cancel', exact: true }).click();
  await expect(upload).toBeFocused();

  await create.click();
  const createDialog = page.getByRole('dialog', { name: 'Create portfolio' });
  const name = createDialog.getByLabel('Name', { exact: true });
  await expect(name).toBeFocused();
  await name.fill(`TEST · Layout · ${Date.now()}`);
  await name.press('Enter');
  const start = page.getByRole('region', { name: 'Get your portfolio started' });
  await expect(start.getByRole('link', { name: 'Set up accounts' })).toBeVisible();
  await expect(page.getByRole('main').getByRole('link', { name: 'Import', exact: true })).toHaveCount(0);
});

test('OIDC login, responsive navigation, details, keyboard and logout', async ({ page, context, isMobile }, testInfo) => {
  const errors = []; page.on('pageerror', error => errors.push(error.message));
  await login(page);
  await page.screenshot({ path: resolve(runtime, `p2-home-${testInfo.project.name}.png`), fullPage: true });
  const workspace = manifest.Alice.representative.id;
  await page.goto(`/workspaces/${workspace}/overview`);
  await expect(page.getByRole('heading', { name: 'Portfolio overview', exact: true })).toBeVisible();
  const destinations = [ ['income', 'Dividends & interest', '.metrics'], ['transactions', 'Transactions', '.transactions-panel'],
    ['taxonomies', 'Taxonomies', '.summary-grid'], ['', 'Master data', 'main .summary'],
    ['data-quality', 'Data quality', 'main .table-frame'], ['wealth-projection', 'Wealth Projection', '.headline-grid'] ];
  for (const [path, label, content] of destinations) {
    if (isMobile) await page.getByRole('button', { name: 'Menu', exact: true }).click();
    const navigation = page.getByRole('navigation', { name: 'Navigation', exact: true }).filter({ visible: true });
    await navigation.getByRole('link', { name: label, exact: true }).click();
    const expectedPath = `/workspaces/${workspace}${path ? '/' + path : ''}`;
    await expect(page).toHaveURL(url => url.pathname === expectedPath || (path === 'taxonomies' && url.pathname.startsWith(expectedPath + '/')));
    await expect(page.locator('main h1')).toHaveCount(1);
    await expect(page.locator('main h1')).toBeVisible();
    await expect(page.locator(content)).toBeVisible();
    await expect(page.locator('app-ui-error')).toHaveCount(0);
  }
  const options = await (await api(context, 'GET', `/api/workspaces/${workspace}/booking-options`)).json();
  await page.goto(`/workspaces/${workspace}/securities/${options.securities[0].id}`);
  await expect(page.getByRole('heading', { name: options.securities[0].name, exact: true })).toBeVisible();
  // The skip link is the first keyboard stop in the workspace shell.
  await page.reload();
  await expect(page.getByRole('heading', { name: options.securities[0].name, exact: true })).toBeVisible();
  await page.keyboard.press('Tab');
  await expect(page.getByRole('link', { name: 'Skip to content' })).toBeFocused();
  await page.locator('.user-menu summary').click();
  const providerLogout = page.waitForResponse(response =>
    response.url() === 'http://localhost:11411/end-session' && response.request().method() === 'POST');
  await page.getByRole('button', { name: 'Sign out', exact: true }).click();
  expect((await providerLogout).status()).toBe(302);
  await expect(page).toHaveURL(`${baseURL}/login`);
  expect((await context.request.get(`${baseURL}/api/workspaces`)).status()).toBe(401);
  await login(page, 'Bob');
  expect((await context.request.get(`${baseURL}/api/workspaces/${workspace}`)).status()).toBe(404);
  await expect(page.getByRole('heading', { name: 'TEST · Bob private', exact: true })).toBeVisible();
  expect(errors).toEqual([]);
  await testInfo.attach('console-errors', { body: JSON.stringify(errors), contentType: 'application/json' });
});

test('empty and large portfolio render and report elapsed time', async ({ page, context }, testInfo) => {
  await login(page);
  for (const key of ['empty', 'large']) {
    const started = Date.now();
    const id = manifest.Alice[key].id;
    const response = await api(context, 'GET', `/api/workspaces/${id}/overview`);
    const overview = await response.json();
    if (key === 'empty') expect(overview.holdings).toHaveLength(0);
    else expect(overview.holdings.length).toBeGreaterThan(0);
    await page.goto(`/workspaces/${id}/overview`);
    await expect(page.locator('.summary-grid')).toBeVisible();
    const elapsedMs = Date.now() - started;
    if (key === 'large') await page.screenshot({ path: resolve(runtime, `verified-${testInfo.project.name}.png`), fullPage: false });
    console.log(`${key} portfolio overview: ${elapsedMs} ms (API + browser, development build)`);
    await testInfo.attach(`${key}-timing`, { body: JSON.stringify({ elapsedMs, includesApiWarmup: true, build: 'development' }), contentType: 'application/json' });
  }
});


test('skip link focuses current workspace content without navigation', async ({ page }) => {
  await login(page);
  await page.goto(`/workspaces/${manifest.Alice.representative.id}/overview`);
  await expect(page.getByRole('heading', { name: 'Portfolio overview', exact: true })).toBeVisible();
  await page.keyboard.press('Tab');
  await expect(page.getByRole('link', { name: 'Skip to content' })).toBeFocused();
  const currentUrl = page.url();
  await page.keyboard.press('Enter');
  await expect(page.locator('#workspace-content')).toBeFocused({ timeout: 2000 });
  expect(page.url()).toBe(currentUrl);
});

test('the localized import entry is shared by transactions and navigation', async ({ page, isMobile }) => {
  if (isMobile) await page.setViewportSize({ width: 390, height: 844 });
  await login(page);
  const base = `/workspaces/${manifest.Alice.representative.id}`;
  for (const [locale, title, oldTitle, defaultMode, reconcileMode] of [
    ['en', 'Import', 'Reconcile data', 'Only add new bookings', 'Reconcile with existing data'],
    ['de', 'Importieren', 'Daten abgleichen', 'Nur neue Buchungen hinzufügen', 'Mit vorhandenen Daten abgleichen'],
  ]) {
    await page.evaluate(language => localStorage.setItem('portfolio.language', language), locale);
    await page.goto(base + '/overview');
    await expect(page.getByRole('main').getByRole('link', { name: title, exact: true })).toHaveCount(0);
    await page.goto(base + '/transactions');
    const link = page.getByRole('main').getByRole('link', { name: title, exact: true });
    await expect(link).toHaveAttribute('href', base + '/import');
    await link.press('Enter');
    await expect(page.getByRole('heading', { name: title, exact: true })).toBeVisible();
    const onlyNew = page.getByRole('radio', { name: defaultMode, exact: true });
    await expect(onlyNew).toBeChecked();
    await onlyNew.focus();
    await page.keyboard.press('ArrowDown');
    await expect(page.getByRole('radio', { name: reconcileMode, exact: true })).toBeChecked();
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
    if (isMobile) await page.getByRole('button', { name: locale === 'de' ? 'Menü' : 'Menu', exact: true }).click();
    const navigation = page.locator('.workspace-navigation').filter({ visible: true });
    const destination = navigation.getByRole('link', { name: title, exact: true });
    await expect(destination).toHaveAttribute('href', base + '/import');
    await expect(navigation.getByRole('link', { name: oldTitle, exact: true })).toHaveCount(0);
    await expect(destination).toHaveAttribute('aria-current', 'page');
    await destination.focus();
    await page.keyboard.press('Shift+Tab');
    await page.keyboard.press('Tab');
    await expect(destination).toBeFocused();
    expect(await destination.evaluate(element => getComputedStyle(element).outlineStyle)).toBe('solid');
    if (isMobile) await page.keyboard.press('Escape');
  }
  await page.goto(base + '/import-csv-batch');
  await expect(page).toHaveURL(url => url.pathname === base + '/import-csv');
  await page.goto(base + '/import-pdf');
  await expect(page.locator('app-pdf-import')).toBeVisible();
  for (const route of ['reconcile', 'reconcile/ai', 'reconcile/local', 'ai-assistant']) {
    await page.goto(base + '/' + route);
    await expect(page).toHaveURL(url => url.pathname === base + '/import'
      && url.searchParams.get('mode') === 'reconcile'
      && url.searchParams.get('method') === (route === 'reconcile/local' ? 'local' : null));
    await expect(page.getByRole('radio', { name: 'Mit vorhandenen Daten abgleichen' })).toBeChecked();
  }
});

test('AI import previews synthetic bookings and requires renewed consent for a new recipient', async ({ page, isMobile }, testInfo) => {
  if (isMobile) await page.setViewportSize({ width: 390, height: 844 });
  await login(page);
  const initialRecipient = 'https://initial.example/v1/chat/completions';
  const changedRecipient = 'https://changed.example/v1/chat/completions';
  const files = [
    { id: 'pdf', name: 'statement.pdf', pdf: true, hasReadableText: true, lines: [] },
    { id: 'csv', name: 'cash.csv', pdf: false, hasReadableText: true, lines: [] },
  ];
  const pending = { id: 'synthetic-run', files, expiresAt: '2026-12-01T10:00:00Z', result: null,
    options: { accounts: [], portfolios: [], securities: [] },
    decisions: { files: [], controls: [], actions: [] }, status: [], proposal: null };
  const proposal = { token: 'preview', dataVersion: 1, canConfirm: true, issues: [], comparisons: [],
    suggestedActions: [], suggestedControls: [], changes: [{
      transactionId: 'new', owner: 'Test Cash', before: null, source: { fileId: 'csv', line: 2 }, fileName: 'cash.csv', ai: true,
      after: { dateTime: '2026-11-18T00:00:00', type: 'DEPOSIT', amount: '75.35', currency: 'EUR' },
    }] };
  const calls = [];
  await page.route(/\/api\/workspaces\/[^/]+\/reconciliations(?:\/.*)?$/, async route => {
    const endpoint = new URL(route.request().url()).pathname.split('/reconciliations').at(-1);
    calls.push(endpoint);
    switch (endpoint) {
      case '/provider':
        return route.fulfill({ json: { enabled: true, recipient: initialRecipient } });
      case '':
        expect(route.request().postData()).toMatch(/name="mode"\s+import/);
        return route.fulfill({ json: pending });
      case '/synthetic-run/disclosure':
        return route.fulfill({ json: { token: 'consent', recipient: changedRecipient, excerpts: [], owners: [] } });
      case '/synthetic-run/analyze':
        expect(route.request().postDataJSON()).toEqual({ token: 'consent' });
        return route.fulfill({ json: { ...pending, proposal,
          status: files.map(file => ({ fileId: file.id, ai: true, aiReviewed: true, issues: [], columns: [] })) } });
      case '/synthetic-run/confirm':
        expect(route.request().postDataJSON()).toEqual({ token: 'preview' });
        return route.fulfill({ json: { runId: pending.id, dataVersion: 2, changes: 1 } });
      default:
        return route.abort();
    }
  });

  await page.goto(`/workspaces/${manifest.Alice.representative.id}/import`);
  await expect(page.getByText(initialRecipient, { exact: true })).toBeVisible();
  await page.getByLabel('CSV and PDF documents', { exact: true }).setInputFiles([
    { name: 'statement.pdf', mimeType: 'application/pdf', buffer: await readFile(resolve(runtime, 'statement.pdf')) },
    { name: 'cash.csv', mimeType: 'text/csv', buffer: Buffer.from('Date;Type;Value\n2026-11-18;DEPOSIT;75.35\n') },
  ]);
  const analyze = page.getByRole('button', { name: 'Analyze with AI', exact: true });
  await expect(analyze).toBeEnabled();
  expect(calls).toEqual(['/provider']);
  await analyze.press('Enter');
  await expect(page.getByText(changedRecipient, { exact: true })).toBeVisible();
  expect(calls).toEqual(['/provider', '', '/synthetic-run/disclosure']);
  await analyze.press('Enter');

  const table = page.getByRole('table');
  await expect(table).toContainText('Test Cash');
  await expect(table).toContainText('75.35 EUR');
  await expect(table).toContainText('Nov 18, 2026');
  expect(calls).not.toContain('/synthetic-run/confirm');
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
  await page.screenshot({ path: testInfo.outputPath('ai-import-preview.png'), fullPage: true });

  await page.getByRole('button', { name: 'Confirm import', exact: true }).press('Enter');
  await expect(page.getByRole('heading', { name: 'Import complete', exact: true })).toBeVisible();
  expect(calls.at(-1)).toBe('/synthetic-run/confirm');
});
