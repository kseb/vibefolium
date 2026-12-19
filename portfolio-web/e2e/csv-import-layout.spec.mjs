import { test, expect } from '@playwright/test';

// API-supplied results isolate layout and transport from financial interpretation.
const options = [
  ['DEPOSIT', 'Deposit', 'Money enters the account; security holdings do not change.'],
  ['INTEREST', 'Interest', 'Interest income is credited to the account.'],
  ['REMOVAL', 'Withdrawal', 'Money leaves the account; security holdings do not change.'],
  ['DELIVERY_OUTBOUND', 'Outbound delivery', 'Securities leave the portfolio without a sale or a corresponding cash credit.'],
  ['SELL', 'Sell', 'Sell securities: holdings decrease and the proceeds are credited to the reference account.'],
  ['TRANSFER_IN', 'Cash transfer (inbound)', 'Money moves between your own accounts; the two sides belong to one transfer.'],
  ['TRANSFER_OUT', 'Cash transfer (outbound)', 'Money moves between your own accounts; the two sides belong to one transfer.'],
  ['PORTFOLIO_TRANSFER_IN', 'Portfolio transfer (inbound)', 'Securities move between your own portfolios without a purchase or sale.'],
  ['PORTFOLIO_TRANSFER_OUT', 'Portfolio transfer (outbound)', 'Securities move between your own portfolios without a purchase or sale.'],
].map(([targetType, label, description]) => ({ targetType, label, description, csvValue: targetType, group: 'Cash' }));

function fixture() {
  const accounts = [{ id: 'account-1', name: 'Cash', currency: 'EUR' }];
  const portfolios = [{ id: 'portfolio-1', name: 'Portfolio', currency: 'EUR' }];
  const preview = { importSessionId: 'session-1', documentId: 'csv-layout', fileName: 'income.csv',
    createdAt: '2026-10-01T00:00:00Z', expiresAt: '2026-10-02T00:00:00Z', delimiter: ';', skipRows: 0,
    skipTrailingRows: 0, sourceEncoding: 'UTF-8', importType: 'transaction', amountSemantics: 'AMOUNT_IS_FINAL',
    mappingRequired: false, rowCount: 2, validItemCount: 2, warningCount: 0, errorCount: 0, duplicateCount: 0,
    modes: [], targetFields: [{ code: 'type', name: 'Type', kind: 'ENUM', required: true, formats: [], defaultTypeMappings: options }],
    sourceColumns: [{ columnIndex: 0, header: 'Umsatztyp', samples: ['Eingang'], targetField: 'type', decimalSeparator: null,
      typeMappings: options, exactTypeMappings: [], typeValues: [{ sourceValue: 'Eingang', sourceRows: [8, 10], selectedTargetType: null,
        resolvedTypeCounts: { DEPOSIT: 1, INTEREST: 1 } }] }], accounts, portfolios,
    accountId: 'account-1', portfolioId: 'portfolio-1', items: [], errors: [], identifierFindings: [], transferCandidates: [] };
  return { batchId: 'batch-1', documentId: 'csv-layout', createdAt: preview.createdAt, expiresAt: preview.expiresAt,
    dateToleranceDays: 3, analyzed: false, files: [{ importSessionId: 'session-1', fileName: preview.fileName,
      accountId: 'account-1', accountName: 'Cash', accountCurrency: 'EUR', portfolioId: 'portfolio-1', portfolioName: 'Portfolio',
      preview, effectiveErrors: [], correlationResolvedRows: [] }], normalizedItems: [], transferCandidates: [], accounts, portfolios, errors: [] };
}

for (const width of [320, 390, 1280]) {
  test(`CSV upload and type mapping fit at ${width}px`, async ({ page }) => {
    await page.setViewportSize({ width, height: 1100 });
    await page.addInitScript(() => localStorage.setItem('portfolio.language', 'de'));
    const batch = fixture();
    await page.route('**/api/**', async route => {
      const path = new URL(route.request().url()).pathname;
      let json = {};
      if (path.endsWith('/auth/me')) json = {
        id: 'layout', displayName: 'Layout test', email: null, accessGranted: true,
      };
      else if (path.endsWith('/import-profiles/csv')) json = [];
      else if (path.includes('/imports/csv/batches')) {
        json = structuredClone(batch);
        if (route.request().method() === 'PUT') {
          const exact = route.request().postDataJSON().columns[0].exactTypeMappings ?? [];
          const column = json.files[0].preview.sourceColumns[0];
          column.exactTypeMappings = exact;
          column.typeValues[0].selectedTargetType = exact[0]?.targetType ?? null;
          column.typeValues[0].resolvedTypeCounts = exact.length ? { REMOVAL: 2 } : { DEPOSIT: 1, INTEREST: 1 };
        }
      }
      else if (path === '/api/workspaces/csv-layout') json = { id: 'csv-layout', name: 'Layout test', baseCurrency: 'EUR' };
      await route.fulfill({ json });
    });
    await page.goto('/workspaces/csv-layout/import-csv');
    await expect(page.locator('app-file-dropzone')).toBeVisible();
    await expect(page.locator('.file-card .import-settings')).not.toHaveAttribute('open', '');
    const name = `${'langer-dateiname-'.repeat(12)}.csv`;
    await page.locator('app-file-dropzone input[type=file]').setInputFiles({ name, mimeType: 'text/csv', buffer: Buffer.from('Date;Type;Amount') });
    await expect(page.locator('app-file-dropzone')).toContainText(name);
    expect(await page.locator('app-file-dropzone').evaluate(element => {
      const bounds = element.getBoundingClientRect();
      return [...element.querySelectorAll('*')].some(child => {
        const box = child.getBoundingClientRect();
        return box.width && (box.left < bounds.left - 1 || box.right > bounds.right + 1);
      });
    })).toBe(false);
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
    await page.locator('.file-card .import-settings > summary').press('Enter');
    const types = page.locator('.source-type-mappings');
    await expect(types).toContainText('Einlage');
    await expect(types).toContainText('Zinserträge');
    expect(await types.evaluate(element => element.scrollWidth <= element.clientWidth)).toBe(true);
    const select = types.locator('select');
    await expect(select).toHaveValue('');
    const labels = await select.locator('option').allTextContents();
    expect(labels.filter(label => label === 'Kontoübertrag (Eingang)')).toHaveLength(1);
    expect(labels.filter(label => label === 'Depotübertrag (Eingang)')).toHaveLength(1);
    await expect(page.locator('.advanced-type-mappings')).not.toHaveAttribute('open', '');
    await page.locator('.type-guide summary').click();
    await expect(page.locator('.type-guide')).toContainText('ohne Verkauf und ohne zugehörige Geldgutschrift');
    const response = page.waitForRequest(request => request.method() === 'PUT' && request.url().includes('/imports/csv/batches/'));
    await select.selectOption('REMOVAL');
    expect((await response).postDataJSON().columns[0].exactTypeMappings).toEqual([{ sourceValue: 'Eingang', targetType: 'REMOVAL' }]);
    await expect(types.locator('.source-type-row')).toContainText('Entnahme: Geld verlässt das Konto');
    const automatic = page.waitForRequest(request => request.method() === 'PUT' && request.url().includes('/imports/csv/batches/'));
    await select.selectOption('');
    expect((await automatic).postDataJSON().columns[0].exactTypeMappings).toEqual([]);
    await expect(types).toContainText('Zinserträge');
    await page.locator('.type-guide summary').click();
    await page.screenshot({ path: `/tmp/portfolio-csv-layout-${width}.png`, fullPage: true });
  });
}
