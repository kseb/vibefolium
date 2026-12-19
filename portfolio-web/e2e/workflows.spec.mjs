import { test, expect } from './fixtures.mjs';
import { readFile } from 'node:fs/promises';
import { randomUUID } from 'node:crypto';
import { resolve } from 'node:path';
import { login, api, importPortfolio, baseURL } from './seed.mjs';
const runtime = process.env.E2E_RUNTIME;

test.beforeEach(async ({ page }) => { await login(page); });
async function workspace(context, testInfo) {
  return importPortfolio(context, runtime, `TEST · ${testInfo.title} · ${randomUUID().slice(0, 8)}`);
}
async function transactions(context, id) {
  return (await api(context, 'GET', `/api/workspaces/${id}/transactions`)).json();
}

test('ownership and CSRF remain enforced', async ({ context, browser }) => {
  const sessionCookies = await context.cookies(baseURL);
  expect(sessionCookies.some(cookie => cookie.name === 'PORTFOLIO_E2E_SESSION')).toBe(true);
  expect(sessionCookies.some(cookie => cookie.name === 'JSESSIONID')).toBe(false);
  expect((await context.request.post(`${baseURL}/api/workspaces`, { data: { name: 'No CSRF', baseCurrency: 'EUR' } })).status()).toBe(403);
  const other = await browser.newContext({ locale: 'en-US' });
  try {
    const page = await other.newPage(); await login(page, 'Bob');
    const privateWorkspace = await (await api(other, 'POST', '/api/workspaces', { data: { name: `Bob isolation test · ${randomUUID().slice(0, 8)}`, baseCurrency: 'EUR' } })).json();
    const owned = (await (await api(context, 'GET', '/api/workspaces')).json()).map(item => item.id);
    expect(owned).not.toContain(privateWorkspace.id);
    expect((await context.request.get(`${baseURL}/api/workspaces/${privateWorkspace.id}/performance?includeHistory=false`)).status()).toBe(404);
    const cookie = (await context.cookies(baseURL)).find(item => item.name === 'XSRF-TOKEN');
    expect((await context.request.post(`${baseURL}/api/workspaces/${privateWorkspace.id}/transactions/preview`, {
      headers: { 'X-XSRF-TOKEN': decodeURIComponent(cookie.value) }, data: { transactionId: null, draft: {} },
    })).status()).toBe(404);
  } finally { await other.close(); }
});

test('master data and overview open the same security and preserve metadata edits', async ({ page, context }, testInfo) => {
  const { id } = await importPortfolio(context, runtime, `TEST · Security navigation · ${randomUUID().slice(0, 8)}`, 'representative.xml');
  const securities = await (await api(context, 'GET', `/api/workspaces/${id}/securities`)).json();
  expect(securities.length).toBeGreaterThan(0);
  const security = securities[0];
  await page.goto(`/workspaces/${id}`);
  await page.getByRole('link', { name: security.name, exact: true }).click();
  await expect(page).toHaveURL(url => url.pathname === `/workspaces/${id}/securities/${security.id}` && url.searchParams.get('returnTo') === `/workspaces/${id}`);
  await expect(page.getByRole('navigation', { name: 'Breadcrumbs' })).toContainText(security.name);
  await expect(page.locator('.desktop-sidebar a[aria-current="page"]')).toHaveText('Master data');
  await expect(page.getByRole('heading', { name: security.name, exact: true })).toBeVisible();
  await expect(page.locator('app-ui-error')).toHaveCount(0);
  const detail = await (await api(context, 'GET', `/api/workspaces/${id}/securities/${security.id}`)).json();
  expect(detail.id).not.toBe(security.id);
  await page.getByRole('button', { name: 'Edit security', exact: true }).click();
  const dialog = page.getByRole('dialog', { name: 'Edit security', exact: true });
  const editedName = `${security.name} edited`;
  await dialog.getByRole('textbox', { name: 'Name', exact: true }).fill(editedName);
  await dialog.getByRole('button', { name: 'Save', exact: true }).click();
  await expect(dialog).toHaveCount(0);
  await expect(page.getByRole('heading', { name: editedName, exact: true })).toBeVisible();
  await page.reload();
  await expect(page.getByRole('heading', { name: editedName, exact: true })).toBeVisible();
  await page.getByRole('link', { name: '← Back', exact: true }).click();
  await expect(page).toHaveURL(`${baseURL}/workspaces/${id}`);
  await page.goto(`/workspaces/${id}/overview?period=MAX`);
  await page.getByRole('link', { name: editedName, exact: true }).click();
  await expect(page).toHaveURL(url => url.pathname === `/workspaces/${id}/securities/${detail.id}` && url.searchParams.get('returnTo')?.startsWith(`/workspaces/${id}/overview`));
  await expect(page.getByRole('heading', { name: editedName, exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Edit security', exact: true }).click();
  await expect(dialog.getByRole('textbox', { name: 'Name', exact: true })).toHaveValue(editedName);
  await dialog.getByRole('button', { name: 'Cancel', exact: true }).click();
  await expect(page.locator('app-ui-error')).toHaveCount(0);
  await page.getByRole('link', { name: '← Back', exact: true }).click();
  await expect(page).toHaveURL(url => url.pathname === `/workspaces/${id}/overview` && url.searchParams.get('period') === 'MAX');
});

test('booking preview, create, edit, reload and delete through UI', async ({ page, context }, testInfo) => {
  const { id } = await (await api(context, 'POST', '/api/workspaces', { data: {
    name: `TEST · Empty booking workflow · ${randomUUID().slice(0, 8)}`, baseCurrency: 'EUR',
  } })).json();
  await page.goto(`/workspaces/${id}/transactions/new`);
  await page.getByRole('combobox', { name: 'Type', exact: true }).selectOption('DEPOSIT');
  await page.getByRole('textbox', { name: 'Name', exact: true }).fill('E2E Cash');
  await page.getByRole('button', { name: 'Create', exact: true }).click();
  await page.getByRole('combobox', { name: 'Account', exact: true }).selectOption({ label: 'E2E Cash · EUR' });
  await page.getByLabel('Date & time', { exact: true }).fill('2024-09-10T12:00');
  await page.getByLabel('Booked amount', { exact: true }).fill('321.45');
  await page.getByLabel('Note', { exact: true }).fill('E2E booking lifecycle');
  const before = (await transactions(context, id)).totalElements;
  await page.getByRole('button', { name: 'Preview booking', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Booking preview', exact: true })).toBeVisible();
  expect((await transactions(context, id)).totalElements).toBe(before);
  await page.getByRole('button', { name: 'Save booking', exact: true }).click();
  await expect(page).toHaveURL(url => url.pathname === `/workspaces/${id}/transactions`);
  let row = page.getByRole('row').filter({ hasText: 'E2E booking lifecycle' });
  await expect(row).toContainText('321.45');
  await row.getByRole('link', { name: 'Edit booking', exact: true }).click();
  await page.getByLabel('Booked amount', { exact: true }).fill('322.45');
  await page.getByRole('button', { name: 'Preview booking', exact: true }).click();
  await page.getByRole('button', { name: 'Save booking', exact: true }).click();
  await expect(page).toHaveURL(url => url.pathname === `/workspaces/${id}/transactions`);
  await page.reload();
  row = page.getByRole('row').filter({ hasText: 'E2E booking lifecycle' });
  await expect(row).toContainText('322.45');
  await row.getByRole('checkbox').check();
  page.once('dialog', dialog => dialog.accept());
  await page.getByRole('button', { name: 'Delete selected', exact: true }).click();
  await expect(row).toHaveCount(0);
  expect((await transactions(context, id)).totalElements).toBe(before);
});

async function uploadCsv(page, id) {
  await page.goto(`/workspaces/${id}/import-csv`);
  await page.getByLabel('CSV files', { exact: true }).setInputFiles(resolve(runtime, 'deposit.csv'));
  await page.getByRole('button', { name: 'Create preview', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'deposit.csv', exact: true })).toBeVisible();
  const account = page.getByRole('combobox', { name: 'Account', exact: true });
  if (!await account.isVisible()) await page.locator('.file-card .import-settings > summary').click();
  await account.selectOption({ label: 'Test Cash' });
  await expect(page.getByRole('button', { name: 'Confirm import', exact: true })).toBeEnabled();
}

test('CSV preview cancellation, confirmation and duplicate import', async ({ page, context }, testInfo) => {
  const { id } = await workspace(context, testInfo);
  const before = (await transactions(context, id)).totalElements;
  await uploadCsv(page, id);
  expect((await transactions(context, id)).totalElements).toBe(before);
  await page.getByRole('button', { name: 'Cancel import', exact: true }).click();
  expect((await transactions(context, id)).totalElements).toBe(before);
  await uploadCsv(page, id);
  await page.getByRole('button', { name: 'Confirm import', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'CSV import complete', exact: true })).toBeVisible();
  expect((await transactions(context, id)).totalElements).toBe(before + 1);
  await uploadCsv(page, id);
  await expect(page.locator('.preview-table')).toContainText(/DUPLICATE/i);
  await page.getByRole('button', { name: 'Confirm import', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'CSV import complete', exact: true })).toBeVisible();
  expect((await transactions(context, id)).totalElements).toBe(before + 1);
});

test('multiple CSV files present transfer suggestions before confirmation', async ({ page, context }, testInfo) => {
  const { id } = await workspace(context, testInfo);
  const before = (await transactions(context, id)).totalElements;
  const file = (name, type, amount) => ({ name, mimeType: 'text/csv',
    buffer: Buffer.from(`Date;Type;Value;Currency;Note\n2024-08-12;${type};${amount};EUR;Synthetic transfer\n`) });
  await page.goto(`/workspaces/${id}/import-csv`);
  await page.getByLabel('CSV files', { exact: true }).setInputFiles([
    file('outgoing.csv', 'WITHDRAWAL', '-102.34'), file('incoming.csv', 'DEPOSIT', '102.34'),
  ]);
  await page.getByRole('button', { name: 'Add files', exact: true }).click();
  for (const [filename, accountName] of [['outgoing.csv', 'Test Cash'], ['incoming.csv', 'Test Reserve']]) {
    const section = page.locator('.file-card').filter({ has: page.getByRole('heading', { name: filename, exact: true }) });
    await expect(section).toBeVisible();
    const account = section.getByRole('combobox', { name: 'Account', exact: true });
    if (!await account.isVisible()) await section.locator('.import-settings > summary').click();
    await account.selectOption({ label: accountName });
  }
  const confirm = page.getByRole('button', { name: 'Confirm import', exact: true });
  await expect(confirm).toHaveCount(0);
  await page.getByRole('button', { name: 'Create preview', exact: true }).last().click();
  await expect(page.getByRole('row').filter({ hasText: 'Test Cash' }).filter({ hasText: 'Test Reserve' })).toBeVisible();
  expect((await transactions(context, id)).totalElements).toBe(before);
  await expect(confirm).toBeEnabled();
  await confirm.click();
  await expect(page.getByRole('heading', { name: 'CSV import complete', exact: true })).toBeVisible();
  expect((await transactions(context, id)).totalElements).toBeGreaterThan(before);
});

async function uploadPdf(page, id, filename = 'statement.pdf') {
  await page.goto(`/workspaces/${id}/import-pdf`);
  await page.getByLabel('PDF files', { exact: true }).setInputFiles({ name: filename, mimeType: 'application/pdf', buffer: await readFile(resolve(runtime, 'statement.pdf')) });
  await page.getByRole('button', { name: 'Create preview', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Extracted items', exact: true })).toBeVisible();
  await page.getByRole('combobox', { name: 'Account', exact: true }).selectOption({ label: 'Test Cash · EUR' });
  await page.getByRole('combobox', { name: 'Portfolio', exact: true }).selectOption({ label: 'Test Broker' });
  for (const checkbox of await page.getByRole('checkbox', { name: /^Import / }).all()) await checkbox.check();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
  const table = page.locator('.table-frame');
  await expect(table).toBeVisible();
  const update = page.getByRole('button', { name: 'Update preview', exact: true });
  if (await update.isVisible()) await update.click();
}

test('PDF preview cancellation, confirmation and duplicate detection', async ({ page, context }, testInfo) => {
  const { id } = await workspace(context, testInfo);
  const before = (await transactions(context, id)).totalElements;
  await uploadPdf(page, id);
  await expect(page.getByRole('button', { name: 'Confirm import', exact: true })).toBeEnabled();
  expect((await transactions(context, id)).totalElements).toBe(before);
  await page.getByRole('button', { name: 'Cancel import', exact: true }).click();
  await expect(page.getByLabel('PDF files', { exact: true })).toBeVisible();
  expect((await transactions(context, id)).totalElements).toBe(before);
  await uploadPdf(page, id);
  await expect(page.getByRole('button', { name: 'Confirm import', exact: true })).toBeEnabled();
  await page.getByRole('button', { name: 'Confirm import', exact: true }).click();
  await expect(page.getByRole('status')).toContainText('imported');
  expect((await transactions(context, id)).totalElements).toBeGreaterThan(before);
  const importedCount = (await transactions(context, id)).totalElements;
  await uploadPdf(page, id);
  await expect(page.locator('table')).toContainText('Duplicate');
  await expect(page.getByRole('button', { name: 'Confirm import', exact: true })).toBeDisabled();
  expect((await transactions(context, id)).totalElements).toBe(importedCount);
});

// Keep long file names inside the table's scroll container at a narrow viewport.
test('PDF preview remains usable at 320 pixels', async ({ page, context }, testInfo) => {
  await page.setViewportSize({ width: 320, height: 740 });
  const { id } = await workspace(context, testInfo);
  const before = (await transactions(context, id)).totalElements;
  const filename = 'statement-with-a-very-long-unbroken-file-name-for-narrow-preview-layout.pdf';
  await uploadPdf(page, id, filename);
  await expect(page.getByRole('button', { name: 'Confirm import', exact: true })).toBeEnabled();
  await page.getByRole('button', { name: 'Cancel import', exact: true }).click();
  await expect(page.getByLabel('PDF files', { exact: true })).toBeVisible();
  expect((await transactions(context, id)).totalElements).toBe(before);
  await uploadPdf(page, id, filename);
  await page.getByRole('button', { name: 'Confirm import', exact: true }).click();
  await expect(page.getByRole('status')).toContainText('imported');
  expect((await transactions(context, id)).totalElements).toBeGreaterThan(before);
});


test('transaction filters and page survive cancellation, saving, reload and browser history', async ({ page, context }, testInfo) => {
  const { id } = await importPortfolio(context, runtime, `TEST · Filter context · ${randomUUID().slice(0, 8)}`, 'representative.xml');
  const path = `/workspaces/${id}/transactions`;
  await page.goto(`${path}?type=BUY&size=5&page=1`);
  await expect(page.locator('.pagination')).toContainText('Page 2');
  const edit = page.getByRole('link', { name: 'Edit booking', exact: true }).first();
  const editUrl = await edit.getAttribute('href');
  await edit.click();
  const breadcrumbs = page.getByRole('navigation', { name: 'Breadcrumbs' });
  await expect(breadcrumbs).toContainText('Transactions');
  const returnLink = new URL(await breadcrumbs.getByRole('link', { name: 'Transactions', exact: true }).getAttribute('href'), baseURL);
  expect(returnLink.pathname).toBe(path);
  expect(returnLink.searchParams.get('page')).toBe('1');
  expect(returnLink.searchParams.get('type')).toBe('BUY');
  const note = page.getByLabel('Note', { exact: true });
  const original = await note.inputValue();
  await note.fill('Unsaved note');
  await page.screenshot({ path: resolve(runtime, `p2-editor-${testInfo.project.name}.png`), fullPage: true });
  page.once('dialog', dialog => dialog.dismiss());
  await page.getByRole('button', { name: 'Cancel', exact: true }).click();
  await expect(note).toHaveValue('Unsaved note');
  page.once('dialog', dialog => dialog.accept());
  await page.getByRole('button', { name: 'Cancel', exact: true }).click();
  await expect(page).toHaveURL(url => url.pathname === path && url.searchParams.get('page') === '1' && url.searchParams.get('size') === '5' && url.searchParams.get('type') === 'BUY');
  await page.goto(editUrl);
  await expect(note).toHaveValue(original);
  await note.fill('Saved with filter context');
  await page.getByRole('button', { name: 'Preview booking', exact: true }).click();
  await page.getByRole('button', { name: 'Save booking', exact: true }).click();
  await expect(page).toHaveURL(url => url.pathname === path && url.searchParams.get('page') === '1' && url.searchParams.get('type') === 'BUY');
  await page.reload();
  await expect(page.getByRole('combobox', { name: 'Type', exact: true })).toHaveValue('BUY');
  await expect(page.locator('tbody')).toContainText('Saved with filter context');
  await page.getByRole('button', { name: '← Previous', exact: true }).click();
  await expect(page.locator('.pagination')).toContainText('Page 1');
  await page.goBack();
  await expect(page.locator('.pagination')).toContainText('Page 2');
  await expect(page.getByRole('combobox', { name: 'Type', exact: true })).toHaveValue('BUY');
});

test('master data creates an account, portfolio and security in place', async ({ page, context }, testInfo) => {
  const { id } = await (await api(context, 'POST', '/api/workspaces', { data: { name: `TEST · Master data · ${randomUUID().slice(0, 8)}`, baseCurrency: 'EUR' } })).json();
  await page.goto(`/workspaces/${id}`);
  const form = page.locator('app-entity-creation-form');
  await form.getByRole('textbox', { name: 'Name', exact: true }).fill('Created cash');
  await form.getByRole('button', { name: 'Create', exact: true }).click();
  await expect(page.getByRole('cell', { name: 'Created cash', exact: true })).toBeVisible();
  // Account creation can close the onboarding panel once the workspace is no longer empty.
  await page.getByText('Create missing account, portfolio or security', { exact: true }).click();
  await form.getByRole('combobox', { name: 'Kind', exact: true }).selectOption('PORTFOLIO');
  await form.getByRole('textbox', { name: 'Name', exact: true }).fill('Created broker');
  await form.getByRole('combobox', { name: 'Reference account', exact: true }).selectOption({ label: 'Created cash' });
  await form.getByRole('button', { name: 'Create', exact: true }).click();
  await expect(page.getByRole('cell', { name: 'Created broker', exact: true })).toBeVisible();
  await form.getByRole('combobox', { name: 'Kind', exact: true }).selectOption('SECURITY');
  await form.getByRole('textbox', { name: 'Name', exact: true }).fill('Created fund');
  await form.getByRole('button', { name: 'Create', exact: true }).click();
  await expect(page.getByRole('link', { name: 'Created fund', exact: true })).toBeVisible();
  await expect(page).toHaveURL(`${baseURL}/workspaces/${id}`);
  await page.screenshot({ path: resolve(runtime, `p2-masterdata-${testInfo.project.name}.png`), fullPage: true });
  await page.reload();
  await expect(page.getByRole('cell', { name: 'Created broker', exact: true })).toBeVisible();
  await expect(page.getByRole('link', { name: 'Created fund', exact: true })).toBeVisible();
});

test('large CSV preview renders bounded pages and confirms every imported row', async ({ page, context }, testInfo) => {
  test.setTimeout(180_000);
  const { id } = await workspace(context, testInfo);
  const before = (await transactions(context, id)).totalElements;
  const rows = Array.from({ length: 2000 }, (_, index) => `2024-08-12;DEPOSIT;${index + 1}.00;EUR;Synthetic large CSV row ${index + 1}`);
  const csv = 'Date;Type;Value;Currency;Note\n' + rows.join('\n') + '\n';
  await page.goto(`/workspaces/${id}/import-csv`);
  await page.getByLabel('CSV files', { exact: true }).setInputFiles({ name: 'large.csv', mimeType: 'text/csv', buffer: Buffer.from(csv) });
  const started = Date.now();
  await page.getByRole('button', { name: 'Create preview', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'large.csv', exact: true })).toBeVisible({ timeout: 90_000 });
  const account = page.getByRole('combobox', { name: 'Account', exact: true });
  if (!await account.isVisible()) await page.locator('.file-card .import-settings > summary').click();
  await account.selectOption({ label: 'Test Cash' });
  const pager = page.locator('app-preview-page').filter({ has: page.locator('.preview-table') });
  await expect(pager.locator('tbody tr')).toHaveCount(50, { timeout: 90_000 });
  const elapsedMs = Date.now() - started;
  await expect(pager.getByRole('navigation')).toContainText('Page 1 of 40');
  await expect(pager.locator('tbody tr').first().locator('td').first()).toHaveText('2');
  await pager.getByRole('button', { name: 'Next →', exact: true }).click();
  await expect(pager.locator('tbody tr').first().locator('td').first()).toHaveText('52');
  await expect(pager.locator('tbody tr')).toHaveCount(50);
  await pager.getByRole('button', { name: '← Previous', exact: true }).click();
  await expect(pager.locator('tbody tr').first().locator('td').first()).toHaveText('2');
  await testInfo.attach('large-csv-preview', { body: JSON.stringify({ totalRows: 2000, renderedRows: 50, elapsedMs, build: 'development' }), contentType: 'application/json' });
  await page.screenshot({ path: resolve(runtime, `p3-large-csv-${testInfo.project.name}.png`), fullPage: false });
  await page.evaluate(() => window.scrollTo(0, 0));
  const confirm = page.getByRole('button', { name: 'Confirm import', exact: true });
  await expect(confirm).toBeInViewport();
  await confirm.click();
  await expect(page.getByRole('heading', { name: 'CSV import complete', exact: true })).toBeVisible({ timeout: 90_000 });
  expect((await transactions(context, id)).totalElements).toBe(before + 2000);
});

test('charts refresh period, projection assumptions and locale without browser errors', async ({ page, context }) => {
  const errors = []; page.on('pageerror', error => errors.push(error.message));
  const { id } = await importPortfolio(context, runtime, `TEST · Chart updates · ${randomUUID().slice(0, 8)}`, 'representative.xml');
  await page.goto(`/workspaces/${id}/overview`);
  await expect(page.locator('.performance-metrics').filter({ has: page.getByText('Start value', { exact: true }) })).toBeVisible();
  await page.getByRole('button', { name: 'MAX', exact: true }).click();
  await expect(page.locator('.performance-metrics').filter({ has: page.getByText('Start value', { exact: true }) })).toBeVisible();
  await page.getByRole('button', { name: '1Y', exact: true }).click();
  await expect(page.locator('.performance-metrics').filter({ has: page.getByText('Start value', { exact: true }) })).toBeVisible();
  await page.locator('canvas').first().hover();
  await page.goto(`/workspaces/${id}/wealth-projection`);
  await expect(page.locator('.headline-grid')).toBeVisible();
  const investment = page.getByRole('spinbutton', { name: /Monthly investment/ });
  const response = page.waitForResponse(result => result.url().endsWith(`/api/workspaces/${id}/wealth-projection`) && result.request().method() === 'POST');
  await investment.fill('2500'); await investment.press('Tab');
  expect((await (await response).json()).monthlyContribution.amount).toBe(2500);
  await expect(page.locator('.headline-grid').getByText('€2,500', { exact: true })).toBeVisible();
  const horizonResponse = page.waitForResponse(result => result.url().endsWith(`/api/workspaces/${id}/wealth-projection`) && result.request().method() === 'POST');
  const savedHorizon = page.waitForResponse(result =>
    result.url().endsWith(`/api/workspaces/${id}/wealth-projection/settings`) &&
    result.request().method() === 'PUT' && result.request().postDataJSON().horizonYears === 10);
  await page.getByRole('combobox', { name: 'Projection horizon', exact: true }).selectOption('10');
  expect((await (await horizonResponse).json()).horizonYears).toBe(10);
  expect((await savedHorizon).status()).toBe(204);
  await page.reload();
  await expect(investment).toHaveValue('2500');
  await expect(page.getByRole('combobox', { name: 'Projection horizon', exact: true })).toHaveValue('10');
  await expect(page.locator('.headline-grid')).toBeVisible();
  await page.locator('.user-menu summary').click();
  await page.getByRole('combobox', { name: 'Language', exact: true }).selectOption('de');
  await expect(page.locator('html')).toHaveAttribute('lang', 'de');
  await page.locator('.user-menu summary').click();
  await page.locator('canvas').first().hover();
  expect(errors).toEqual([]);
});

test('custom performance dates and the virtual benchmark use the selected reporting period', async ({ page, context }, testInfo) => {
  const errors = [];
  page.on('pageerror', error => errors.push(error.message));
  const { id } = await importPortfolio(context, runtime, `TEST · Custom range · ${randomUUID().slice(0, 8)}`, 'representative.xml');
  await page.goto(`/workspaces/${id}/overview?from=2025-01-01&to=2025-12-31`);
  const from = page.getByLabel('Start date', { exact: true });
  const to = page.getByLabel('End date', { exact: true });
  await expect(from).toHaveValue('2025-01-01');
  await expect(to).toHaveValue('2025-12-31');
  const chart = page.getByRole('img', { name: 'Portfolio value over time', exact: true });
  await expect(chart).toBeVisible();

  if (testInfo.project.name === 'desktop') {
    await chart.scrollIntoViewIfNeeded();
    const box = await chart.boundingBox();
    const y = box.y + box.height / 2;
    await page.mouse.move(box.x + box.width * .75, y);
    await page.mouse.down();
    await page.mouse.move(box.x + box.width * .35, y, { steps: 6 });
    await page.mouse.up();
    await expect(page).toHaveURL(url => url.searchParams.get('from') > '2025-01-01'
      && url.searchParams.get('to') < '2025-12-31'
      && url.searchParams.get('from') < url.searchParams.get('to'));
    await page.goBack();
    await expect(from).toHaveValue('2025-01-01');
  }

  await from.fill('2025-06-01');
  await page.getByRole('button', { name: 'Apply', exact: true }).click();
  await expect(page).toHaveURL(url => url.searchParams.get('from') === '2025-06-01' && url.searchParams.get('to') === '2025-12-31');
  await page.getByRole('combobox', { name: 'Benchmark', exact: true }).click();
  await page.getByRole('option', { name: /Synthetic Fund 1/ }).click();
  const comparison = page.locator('.virtual-benchmark');
  await expect(comparison).toContainText('Virtual benchmark portfolio · Synthetic Fund 1');
  await expect(comparison).toContainText('Benchmark price date');
  await expect(comparison.getByRole('img', { name: 'Actual and virtual portfolio value over time' })).toBeVisible();
  await expect(comparison).toContainText('Shared opening value');
  await expect(page.getByRole('radio', { name: 'From the reporting start' })).toBeChecked();
  await page.getByRole('radio', { name: 'Since inception' }).check();
  await expect(page).toHaveURL(url => url.searchParams.get('benchmarkBasis') === 'SINCE_INCEPTION');
  await expect(comparison).toContainText('The virtual portfolio invests the same external cash flows since inception.');
  expect(errors).toEqual([]);
});

test('dragging a reporting period survives a background chart refresh', async ({ page, context, isMobile }) => {
  test.skip(isMobile, 'Reporting-period dragging uses a mouse.');
  const { id } = await importPortfolio(context, runtime, `TEST · Chart refresh · ${randomUUID().slice(0, 8)}`, 'representative.xml');
  const refresh = Promise.withResolvers();
  const calculation = Promise.withResolvers();
  let requests = 0;
  await page.route(`**/api/workspaces/${id}/performance?*`, async route => {
    const request = ++requests;
    const response = await route.fetch();
    const performance = await response.json();
    if (request === 2) {
      await refresh.promise;
      performance.startValue.amount = 123456;
    }
    if (request > 2) await calculation.promise;
    await route.fulfill({ response, json: { ...performance, marketDataRefreshing: request === 1 } });
  });

  try {
    await page.goto(`/workspaces/${id}/overview?from=2025-01-01&to=2025-12-31`);
    const chart = page.getByRole('img', { name: 'Accumulated portfolio performance over time', exact: true });
    await chart.scrollIntoViewIfNeeded();
    const box = await chart.boundingBox();
    const y = box.y + box.height / 2;
    await page.mouse.move(box.x + box.width * .25, y);
    await page.mouse.down();
    await page.mouse.move(box.x + box.width * .45, y, { steps: 4 });

    refresh.resolve();
    await expect(page.getByText('€123,456.00', { exact: true })).toBeVisible();
    await page.mouse.move(box.x + box.width * .75, box.y - 8, { steps: 5 });
    await page.mouse.up();
    await expect(page).toHaveURL(url => url.searchParams.get('from') > '2025-01-01'
      && url.searchParams.get('to') < '2025-12-31'
      && url.searchParams.get('from') < url.searchParams.get('to'), { timeout: 4000 });
    await expect(chart).toBeVisible();
    await expect(page.getByText('Calculating historical performance with Portfolio Performance…')).toBeAttached();
    calculation.resolve();
    await expect(page.getByText('€123,456.00', { exact: true })).toBeHidden();
  } finally {
    refresh.resolve();
    calculation.resolve();
  }
});

test('benchmark picker offers external listings and keeps risk details at the bottom', async ({ page, context }) => {
  const { id } = await importPortfolio(context, runtime, `TEST · External benchmark · ${randomUUID().slice(0, 8)}`,
    'representative.xml');
  await page.goto(`/workspaces/${id}/overview?from=2025-01-01&to=2025-12-31`);
  const picker = page.getByRole('combobox', { name: 'Benchmark', exact: true });
  await picker.click();
  await expect(page.getByRole('option', { name: /MSCI World.*EUNL\.DE.*Xetra.*EUR/ })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Choose benchmark', exact: true })).toHaveCount(0);
  await picker.fill('Example World');
  const xetra = page.getByRole('option', { name: /Example World ETF.*E2E-WORLD\.DE.*Xetra.*EUR/ });
  await expect(xetra).toBeVisible();
  await expect(page.getByRole('option', { name: /Example World ETF.*E2E-WORLD\.L.*London.*GBP/ })).toBeVisible();
  await xetra.click();
  await expect(page).toHaveURL(url => url.searchParams.get('benchmarkSymbol') === 'E2E-WORLD.DE');
  const comparison = page.locator('.virtual-benchmark');
  await expect(comparison.getByRole('img', { name: 'Actual and virtual portfolio value over time' })).toBeVisible();
  await expect(comparison).toContainText('Example World ETF');
  const securities = await (await api(context, 'GET', `/api/workspaces/${id}/securities`)).json();
  expect(securities.some(security => security.tickerSymbol === 'E2E-WORLD.DE')).toBe(false);

  await page.getByRole('button', { name: '3M', exact: true }).click();
  await expect(page).toHaveURL(url => url.searchParams.get('benchmarkSymbol') === 'E2E-WORLD.DE'
    && url.searchParams.get('period') === '3M');
  await page.reload();
  await expect(picker).toHaveValue(/Example World ETF.*E2E-WORLD\.DE/);
  const risk = page.locator('details.risk-details');
  await expect(risk).toBeVisible();
  expect(await risk.evaluate(element => element.open)).toBe(false);
  await risk.locator('summary').click();
  await expect(risk.getByText(/performance fell from its previous high/)).toBeVisible();
  await expect(risk.getByRole('img', { name: 'Portfolio drawdown' })).toBeVisible();
});
