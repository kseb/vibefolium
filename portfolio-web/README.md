# vibefolium frontend

This Angular 21 app serves the browser UI. The [backend](../portfolio-headless/README.md) handles Pocket ID
sign-in, PostgreSQL storage, imports and exports, and Portfolio Performance calculations. After sign-in,
**My portfolios** lets you create a workspace or import a Portfolio Performance file.

## Start locally

Follow the backend guide to [start PostgreSQL and Pocket ID](../portfolio-headless/README.md#local-services-and-configuration),
[configure user access](../portfolio-headless/README.md#user-access-in-pocket-id), and
[build and start the backend](../portfolio-headless/README.md#build-from-a-fresh-checkout).
Use the Node version declared in [package.json](package.json). From the repository root, run:

```sh
npm --prefix portfolio-web ci
npm --prefix portfolio-web start
```

Open `http://localhost:4200/login`. The Angular dev server proxies `/api`, `/oauth2` and
`/login/oauth2` to `http://localhost:8080`.

## Checks

From the repository root:

```sh
npm --prefix portfolio-web test
npm --prefix portfolio-web run build
```

## Isolated browser testing (no Pocket ID account required)

The [browser test guide](e2e/README.md) covers the synthetic test portfolios, interactive
`test:env` and automated `test:e2e` workflows.

## Workspace workflows

- **Imports** offer a preview before confirmation, with inline account and investment portfolio creation in
  CSV imports. See [workspace imports](../portfolio-headless/docs/workspace-api.md#database-native-csv-imports).
- **Taxonomies** show automatic classification proposals, source and date, weights, and AUTO/MANUAL status.
  Use **Apply automatic classifications** to accept first proposals and **Set manual** to protect an assignment.
  See [automatic classification](../portfolio-headless/docs/data-sources.md#automatic-security-classification).
- **Rebalance** offers **Invest new money** for a purchase-only preview and **Full rebalance** for the
  Portfolio Performance solver. See [rebalancing](../portfolio-headless/docs/taxonomies-and-rebalancing.md#invest-new-money-database-read-only).

## Navigation, theme and languages

Workspace routes share a responsive shell. `workspace-navigation.ts` defines menu groups and the parent
section for detail routes. Use **My portfolios** to switch workspaces. The breadcrumb shows the current portfolio, and the route reuse
strategy recreates pages that read workspace parameters from route snapshots.

PrimeNG 21 Community components use an Aura preset in `ui-theme.ts`. Shared surface, spacing, typography,
form and table styles live in `styles.css`; `ui-primitives.ts` supplies the common page header and
semantic action, metric and state containers. Chart.js uses `chart-theme.ts`. No commercial theme or
LTS package is required.

The UI supports German and English through Transloco. Browser languages are checked in preference order,
with English as fallback. The user can choose Automatic, Deutsch or English; only that preference is
stored in local storage (`portfolio.language`). Dates, numbers, titles, chart labels and PrimeNG controls
follow the active language without reloading. Date-only values use UTC to preserve the calendar date.

Add UI messages as English/German pairs in `src/app/i18n/catalogs.ts` and render them with `uiText`.
Use `uiCode` for transport enum labels and `uiDate` for display dates. Always provide an explicit option
value when translating a native select label. Entity names, input values, API payloads and original
backend diagnostics must stay unchanged. The translation service supports parameters for messages
containing names or counts. Backend calculations remain authoritative.

Tests cover navigation, workspace switching, translation completeness and live locale changes. Test
workers are limited to two to avoid competing Angular/PrimeNG compilation on local machines.

## Performance validation

Overview requests period performance with `includeHistory=false`. After period results arrive, annual
returns load independently through `/performance-history`; history has a separate loading/error/retry
state and is retained across reporting-period and benchmark changes. Portfolio changes cancel previous
history requests. When responses contain different `dataVersion` values, the older part is requested
again before combining them; continuous revision changes stop after three retries with an explicit retry
message. Financial calculations continue to run exclusively in the backend PP engine.

See [PERFORMANCE.md](PERFORMANCE.md) for the P3 build comparison, bounded import previews, formatter
reuse, chart updates and regression checks. Use `npm run build -- --stats-json` to inspect the actual
production chunk graph; development-server bundle sizes are not comparable.
