# Workspace API and imports

See the [backend guide](../README.md) for setup and the [data sources guide](data-sources.md)
for external providers.

- [Workspaces and Portfolio Performance file compatibility](#database-only-workspace-api)
- [Security metadata](#security-metadata-maintenance) and [merging securities](#explicit-security-merging)
- [CSV imports](#database-native-csv-imports) and [statement reconciliation](#import-and-reconciliation-assistant)
- [Bookings, income, PDF imports and performance analysis](#data-quality-income-bookings-pdfs-and-performance-analysis)
- [Progressive performance loading and caching](#progressive-performance-loading-and-result-caches)

## DATABASE-only workspace API

The backend loads uploads through `ClientFactory.load` and imports them into PostgreSQL in one
transaction. For export it reconstructs a `Client` from the database and generates a validated
file with `ClientFactory.exportAs`. Temporary uploads and exports are deleted after the request.
Passwords for encrypted imports stay in request-local character arrays, are cleared after loading,
and are never persisted.

- `GET /api/workspaces` lists only the current user's workspaces.
- `POST /api/workspaces` with `{"name":"My portfolio","baseCurrency":"EUR"}` creates an empty workspace.
- `POST /api/workspaces/imports` accepts multipart `file`, optional `name`, and optional request-only `password`.
- `GET /api/workspaces/{id}/export` downloads the current database state as a PP-compatible XML file.
- Workspace reads for client, overview, performance, accounts, portfolios, securities/prices, transactions, and
  taxonomies remain under `/api/workspaces/{id}/...`.

Import is atomic: a failed load or database write leaves no workspace. The response contains a compatibility
report. Accounts, portfolios/reference accounts, securities/properties/prices, exact transaction events/legs/
units/forex, and taxonomies/classifications/assignments are supported. Watchlists and investment plans are
reported when present but are not migrated yet; they are never silently described as supported.

Export always uses the reconstructed current database `Client`; it never returns an original upload or writes
XML manually. Before delivery, the backend reloads the generated file through `ClientFactory` and compares base
currency, identities and relationships, prices, transaction types/amounts/shares/cross entries/units/forex,
taxonomies/classifications/assignments, current valuation/holdings/account balances, and YTD/1Y/MAX TTWROR and
IRR. A failed validation returns an error instead of a broken download.

## Security metadata maintenance

The DATABASE security detail page provides a compact **Edit security** form for name, ISIN, ticker and WKN.
`GET /api/workspaces/{workspaceId}/securities/{securityId}/metadata` reads editable values and their
`dataVersion` together without requesting market data. `PATCH` on the security route, with
`expectedDataVersion` as a query parameter, updates only these fields on the existing row. The security route
uses the PP external ID, including non-UUID legacy IDs. Both endpoints enforce workspace ownership.

Identifiers and names are trimmed; ISIN is uppercased, whitespace-normalized and checked using PP's ISIN
structure/checksum utility. Duplicate ISINs within a workspace are rejected without merging. Blank names,
unsupported fields, wrong types and values exceeding database column limits are rejected. Empty optional
identifiers clear the corresponding value; omitted fields remain unchanged.

The update preserves both identities and all history, advances `dataVersion` once only when data changes, and
invalidates reconstruction after commit. Identifier changes mark AUTO classification state stale and discard
old proposals; MANUAL state and all existing assignments remain intact. Provider results fetched with old
identifiers cannot overwrite the edited state. No provider HTTP is triggered by reading or saving metadata.

See [implementation and verification report](../SECURITY_METADATA_EDITING.md) for concurrency, provider behavior,
changed files, and tests.

## Explicit security merging

The security detail page now also offers **Merge securities**. A duplicate-ISIN error identifies the conflicting
entry and offers **Review merge with existing security**, including securities with no current holdings.
Choose the existing entry with the new metadata, review the combined history, then explicitly confirm.
A normal metadata Save never merges automatically.

The opened security keeps its database and PP identity; the other entry contributes its transactions, prices,
name/identifiers and feed settings and is removed. Cash amounts, dates, fees and taxes remain unchanged.
An optional ratio defaults to 1. If share quantities changed, it multiplies the opened security's historical
transaction share quantities and divides its prices so the combined history uses the new share units.
This expresses history retrospectively in new units; it is not a dated corporate-action booking and does not
create any cash compensation, sale, or tax transaction. Ratios requiring more than eight share decimals are rejected.

The preview shows overlapping prices and taxonomies and the selected conflict policies. Unique history is
retained; no transactions are automatically deduplicated. A transactional database audit snapshot preserves both
original records and all affected dependent data before changes. The UI currently has no Undo action.

`GET .../securities/{securityId}/merge` lists candidates, `POST .../merge/preview` returns a revision-bound preview,
and `POST .../merge?expectedDataVersion=N` confirms it. Both securities must belong to the owned workspace and
have the same currency. The merge advances dataVersion once and invalidates reconstruction after commit.
Migration V9 adds only `security_merge_audit`. See [merge verification report](../SECURITY_MERGING.md).

## Removed legacy production behavior

There is no filesystem discovery, live XML workspace, document registry, explicit XML save/reload, dirty-file
state, external-file conflict handling, `/api/documents/**` route, or `XML_LEGACY` UI.

## DATABASE-native CSV imports

The generic CSV mapper keeps embedded fees and taxes as PP transaction units, including on trades and income.
The amount represents the booked debit or credit. Choose `AMOUNT_IS_FINAL` for a booked amount or
`AMOUNT_EXCLUDES_CHARGES` for a pre-charge amount. Explicit fee and tax rows stay separate. When charges exceed
a gross credit, the generic mapper asks for clarification instead of creating new bookings.

The format selector offers the Trade Republic and XTB CSV extractors from the original PP core. Selecting one
delegates format parsing, booking amounts and charge handling to that extractor. These extractors provide
file-level provenance. The generic mapper also reports source rows. PDF import uses the upstream extractor
registry and runs PP's PDFBox 1 fallback in an isolated loader alongside the modern parser.

Every workspace, including a completely empty one, exposes single- and multi-file CSV imports under
`/api/workspaces/{workspaceId}/imports/csv`. Parsing, mappings, skip rows, decimal/type formats, security matching,
duplicate checks, profiles, and transfer detection continue to use Portfolio Performance semantics on an isolated
in-memory Client. Preview never mutates PostgreSQL or the reconstructed-client cache.

`CsvImportService` is the shared import-session pipeline. A single upload is one file session; batch import composes
the same file sessions and adds cross-file review only. Both entry points use `CsvTransferMatcher`. PP exact-duplicate
evaluation runs before transfer matching, so an exact re-import stays a duplicate while a valid opposite leg remains
eligible. Matching requires opposite compatible cash directions, equal amount and currency, different accounts, and
the configured date window; account-name/reference evidence adjusts the deterministic score. The pool contains valid
rows in the current session and standalone persisted DEPOSIT/REMOVAL legs. Transactions already carrying a PP
cross-entry are excluded. Multiple edges sharing a leg are reported as ambiguous and are never auto-selected.

Report structure and prose inference are headless extensions: PP's CSV importer expects a rectangular table and
mapped transaction fields and does not interpret report preambles, footers or labelled amounts embedded in prose.
Structural records retain their original logical row numbers. A malformed final transaction remains unresolved,
and only data rows contribute samples to automatic field inference.

The batch can combine an unsigned execution (shares and price) with a negative security cash booking through a
unique matching ISIN or WKN, equal final amount and currency, and the configured date window. Conflicting
identifiers and multiple matches block confirmation. The resulting purchase is one native PP cross entry.
Single-file previews explain the missing direction or shares. Text identifiers are projected into the public
PP CSV extractor before validation; bare WKNs in descriptions require an exact, unique known security match.

Coupons and dividends without a security remain blocked dividends. They are never reclassified as interest.
Neutral settlement rows with explicit interest evidence can become PP interest transactions. Clearly labelled
income taxes become PP TAX units while the reported final cash amount is retained; any explicit gross amount
must reconcile with net plus taxes. Unreadable amounts or conflicting currencies block the row. These narrow
adapters extend text interpretation only; PP import actions, duplicate checks, monetary precision and domain
objects remain authoritative. Sanitized report fixtures and importer-to-PP-model tests cover these extensions.

When a new row completes a persisted standalone transfer leg, the append transaction upgrades the original economic
event in place, retains its event ID, leg/PP external ID, source, note, and `imported_at`, then appends only the missing
leg. Consequently reconstruction and export see a native PP `AccountTransferEntry`, and the movement is classified as
internal rather than an external contribution or withdrawal.

Accounts and investment portfolios can be proposed inside the import. An optional account opening balance is
materialized only at confirmation as a normal DEPOSIT or REMOVAL transaction with source
`MANUAL_OPENING_BALANCE`; no balance column exists. Opening balances are deliberately absent from CSV duplicate
and transfer matching. Confirmation appends the supported workspace delta in one PostgreSQL transaction,
increments `data_version` once, and invalidates the reconstruction cache after commit.

Migration V11 adds nullable immutable `economic_events.imported_at` with a default for new events. Existing legacy
rows remain NULL because their actual import time cannot be recovered without inventing false precision. The
transaction-list DTO exposes this value as `importedAt`; quantity corrections and metadata updates do not modify it.

## Data quality, income, bookings, PDFs and performance analysis

The database workspace navigation now includes Data quality, Income, New booking and PDF import.
Financial amounts, signs, cross entries, validation, currency conversion and risk metrics are evaluated on the
reconstructed PP model. The web UI only collects inputs and renders the backend results.

All routes below require workspace ownership and use `/api/workspaces/{workspaceId}`:

| Route | Purpose |
| --- | --- |
| `GET /data-quality` | Quote freshness without fetching, classification/weight diagnostics, missing FX, negative holdings and zero-share trades. Returns correction references and `dataVersion`. |
| `GET /income` | Net by default; `from`, `to`, `gross`, `accountId`, `securityId`, `type` filter PP dividend and interest payments. Attached taxes/fees are separate; missing FX makes affected totals unavailable. |
| `GET /booking-options` | PP UUIDs for accounts, portfolios and securities used by the new workflows. |
| `GET /transactions/{id}/details` | Complete fixed-type draft; accepts an economic-event UUID or the PP UUID of either booking leg. |
| `POST /transactions/preview` | `{ transactionId, draft }` on an isolated PP copy, with normalized booking legs, before/after holdings and balances, warnings and revision. |
| `POST /transactions`, `PUT /transactions/{id}` | Create/edit with required `expectedDataVersion`. Linked legs commit atomically. Edits retain event, PP and leg identities and import source. |
| `POST /booking-entities` | Minimal account, portfolio or security creation; commits immediately and requires a new booking preview. |
| `POST /imports/pdf` | Multipart `files`: 1–50 text-based PDFs, combined limit 50 MB. Returns per-file errors, recognized bank and selectable items. |
| `PUT /imports/pdf/{sessionId}` | Explicit `selectedIds`, `excludedFiles`, account/portfolio and optional secondary owners for transfers. |
| `POST /imports/pdf/{sessionId}/entities` | Stage missing accounts/portfolios within the import; only confirmation persists them. |
| `POST /imports/pdf/{sessionId}/confirm`, `DELETE /imports/pdf/{sessionId}` | Revision-checked atomic confirmation or cancellation. Repeated successful confirmation returns the original result. |
| `GET /performance` | Risk data and optional benchmark returns and virtual portfolio. Use `benchmarkSecurityId` for a workspace security or `benchmarkSymbol` for an external Yahoo listing. |
| `GET /benchmarks/search?q=…` | Search Yahoo listings by name or symbol. Returns listing identifiers, exchange, currency when available and provider availability. |

Income detail IDs and benchmark IDs are PP UUIDs from `booking-options`. Transaction filters also accept
legacy database IDs. Amounts in booking drafts are decimal strings and use PP money/share precision; `units`
and `targetUnits` expose imported fees, taxes and foreign gross values without discarding them when editing.
`V12__booking_audit.sql` adds a separate audit trail for manual creation and edits. Earlier migrations remain
unchanged. A stale preview returns HTTP 409 and must be generated again.

PDF previews belong to the authenticated user and workspace, expire after 45 minutes and are held in memory.
Restarting the backend requires another upload. Temporary PDFs are deleted immediately after extraction.
Completion removes the working model and extracted data; only a small idempotency result remains until expiry.
Unknown, unreadable or unsupported files/items block the batch until explicitly excluded. Duplicate detection
uses the shared PP validation actions against both the workspace and preceding selected items. PDFs need a readable text layer.

`HeadlessPdfExtraction` reuses the complete `PDFImportAssistant` registry and public PP PDFBox adapters.
At upstream revision `cde4fd6d0`, `PDFImportAssistant.run` reaches an OSGi-only version lookup that fails in
Spring Boot. The narrow adapter therefore reads the private registry through one guarded reflective accessor;
its compatibility test verifies the registered importers. Bank parsing and text sanitization remain in PP.

Benchmark curves use `PerformanceIndex.forSecurity` in reporting currency, over the common available history,
starting at zero. The comparison is a price comparison without additional distribution reinvestment.
Unavailable benchmark data is a visible partial failure and does not discard portfolio analysis. Drawdown,
its duration in days, and volatility come directly from the public PP APIs for the chosen portfolio scope.
The volatility value is PP's reporting-period measure, rather than an additional annualized estimate.

The virtual portfolio is a headless extension to PP's price-return benchmark. It reads
`PerformanceIndex.getTransferals()` for the requested PP portfolio scope and applies the daily net
flows from inception. It buys or sells fractional units at the latest positive quote on or before
each flow date, using PP exchange rates. The selected reporting start limits the displayed series.
The response at `benchmark.virtualPortfolio` includes actual and virtual end values, their difference,
the price date, and daily values in the reporting currency. The chosen price series determines
the treatment of distributions. The simulation adds no fees or taxes. Missing inputs or withdrawals
the virtual portfolio cannot fund return a status with the affected date when applicable.

For `benchmarkBasis=PERIOD_START`, the virtual portfolio buys fractional units with PP's opening
portfolio value on the reporting reference date. PP includes that day's transactions in the
opening value, so the simulation applies external flows starting on the following day. This
mode needs benchmark quotes only around the selected period. The API defaults to
`SINCE_INCEPTION` for compatibility. The web analysis defaults to the reporting start.

External benchmark listings and daily prices are cached separately from workspace securities in
PostgreSQL. The Yahoo chart response confirms the symbol and trading currency before the PP quote
parser reads the closing prices. The first selection schedules the required history in the background.
Follow-up requests reuse stored coverage, request missing edges only, and coalesce work for the
same listing. The benchmark cache revision updates the comparison independently of the workspace
revision. The response includes the quote source, fetch status and earliest cached quote date.

Regression tests include every booking type, foreign units, identity/source preservation, audit rollback,
revision conflicts, actual PDF text extraction for Trade Republic/ING/Comdirect, duplicate batches,
explicit exclusions, session ownership/expiry, income conversion and direct PP risk/benchmark comparisons.
The existing export validator reloads every exported PP file and checks bookings, units, valuations and performance.
Run the full backend tests with Java 21 and Docker available. `-DreuseForks=false` isolates Spring datasource
contexts when running multiple classes whose Testcontainers PostgreSQL instances restart between classes.

## Import and reconciliation assistant

The **Reconcile data** workspace page runs locally. The separate **AI assistant** page also
offers import preparation and AI-assisted interpretation. The existing CSV and PDF
import pages work independently. Reconciliation prepares bookings on an isolated PP client
and uses PP for validation, matching, account balances, and dated holdings. Stock splits
rescale eligible historical share quantities as in PP's `StockSplitModel.applyChanges`
(at revision `d0b627643`) for the depot under review and its linked transfer legs. The user
confirms that prices already reflect the split. ISIN exchanges are paired deliveries at the
supplied acquisition cost. A manually approved position adjustment with unknown acquisition
cost has a zero placeholder and a note identifying the missing cost.

CSV holdings statements supply dated quantity controls. Header and row evidence distinguish
these valuations from transaction exports. The core's reconstructed portfolio snapshots
provide the comparison quantities. AI can suggest the depot for an unassigned statement.
Identifier overlap must uniquely support that suggestion before it is applied.

For a readable PDF with no matching PP extractor, the AI assistant can propose cash
transactions and a closing balance. The server checks each proposal against its source
line. The cash statement fallback can prepare the complete proposal when it can identify
every row and reconcile their sum with the printed opening and closing balances. Explicitly
empty statements contribute their closing balance. Other PDF proposals remain available for
individual review when their source supports them. A statement dividend can be booked as
the documented net credit in the account currency. PP requires a gross FX unit when the
security currency differs, so this fallback explicitly records that FX, gross value and
withholding are unavailable and applies the remaining PP import checks.

To enable the optional AI provider, set `PORTFOLIO_AI_ENABLED=true` and configure
`PORTFOLIO_AI_BASE_URL`, `PORTFOLIO_AI_API_KEY` and `PORTFOLIO_AI_MODEL` in the backend
environment. The provider remains disabled if any setting is blank. Use the provider's
HTTPS API base URL and a model that supports Chat Completions with structured JSON-schema
output. OpenAI-compatible gateways must support `max_completion_tokens`.

The optional `PORTFOLIO_AI_REVIEW_MODEL` uses the same configured endpoint and
credentials. The booking review sends all eligible groups in bounded batches to
`PORTFOLIO_AI_MODEL` and escalates unresolved groups to the review model when set.
The review response reports group counts, provider token usage and elapsed time.

After the initial mapping preview, `POST /{id}/review/disclosure` returns the
models and masked rows for explicit consent. `POST /{id}/review` consumes that
one-time token. `POST /{id}/review/selection` takes the current proposal token,
an alternative ID and a `selected` flag. The regular confirmation endpoint
persists the selected proposal. To compare strategies against synthetic rows,
run `ReconciliationReviewTest#benchmarksConfiguredModelsAgainstSyntheticBookingGroups`
with `-Dportfolio.ai-review.benchmark=true` and configured provider variables.


The app server reads the documents. The assistant shows the configured recipient and data
categories before **Upload and analyze with AI**. That action sends selected, masked
excerpts and account and portfolio metadata, including matching security identifiers.
**View sent excerpts** shows what the analysis used. PDFs need a readable text layer.
For image-only PDFs, use a text-based copy from the source or keep the upload as reference
evidence. Provider processing and retention depend on the configured provider account.

The authenticated API is under `/api/workspaces/{id}/reconciliations`. A run accepts up
to 30 files or 20 MB total, is scoped to the workspace and authenticated user and expires
after 45 minutes. File assignments and manually staged decisions can regenerate a preview.
The server checks the preview token and workspace revision before applying the complete change
set in one database transaction. It advances the revision once and records the before/after
booking drafts and provider approvals in `reconciliation_audit`. Raw uploads and provider
responses are transient. If a statement shows an unexplained difference, the user can
review it and explicitly stage a dated adjustment with evidence.

## Progressive performance loading and result caches

`GET /api/workspaces/{id}/performance` accepts `includeHistory=false` for period metrics, time series,
risk and optional benchmark data without annual calculations. Omitting the parameter keeps the previous
combined response. `GET /api/workspaces/{id}/performance-history?to=YYYY-MM-DD&portfolioId=...` returns
annual returns and since-inception metrics separately. Both DATABASE responses include `dataVersion`;
clients must not combine different revisions. The original PP calculation APIs remain authoritative.

Period metrics and risk share one PP `PerformanceIndex`; a benchmark reuses it if its comparison interval
matches. Annual calculations have their own cache, independent of the selected reporting start date and
benchmark. Each cache has at most 64 immutable results, a five-minute monotonic TTL and shared in-flight
calculations for identical keys. Workspace, revision, end date and portfolio form both keys; period keys
also contain the start date and benchmark. All requests authorize before cache access. Exceptions are
never cached, and a new data revision cannot hit an old result. Caches are process-local and cold after restart.

Existing current/historical quote acquisition and coverage checks still run before looking up calculation
results. Missing historical data can therefore delay a first request even when PP calculations are faster.

Enable DEBUG for `name.abuchen.portfolio.headless.PerformanceTimings` and
`name.abuchen.portfolio.headless.PerformanceResultCache` to see operational timings and cache hits, misses
and coalesced requests. Phases are reconstruction, current/historical/benchmark quotes, period-index,
risk, benchmark and period/history totals. Logs contain no portfolio identifiers or financial values.
`DatabasePerformanceServiceTest.recordsComparableSyntheticTimingsWithoutTimingAssertions` compares the
previous combined path, the new period path and a warmed cache on the same synthetic twelve-year PP model.
Its medians exclude real provider and database latency and are not an end-to-end service-level promise.

Local validation on 2026-10-16 (Java 21, identical synthetic twelve-year cash model, mocked persistence
and quote acquisition) recorded the following milliseconds. Warm values are medians of three samples;
these small samples document the comparison, not a production speedup guarantee.

| Path | Milliseconds |
| --- | ---: |
| First period request | 0.961 |
| First separate history request | 4.611 |
| Changed period request | 0.928 |
| Previous combined calculation, warm | 2.940 |
| Shared-index period calculation, warm | 0.359 |
| Repeated period request, cached | 0.321 |

The full backend suite passed with 490 tests (7 skipped) using Java 21 and
`mvn -o -f portfolio-headless/pom.xml test -DreuseForks=false -DforkCount=1
-Dportfolio.market-data.refresh-enabled=false -Dportfolio.market-data.scheduler-initial-delay=24h
-Dportfolio.classification.refresh-enabled=false -Dportfolio.classification.scheduler-initial-delay=24h`.
Scheduled provider work is disabled for deterministic test isolation. Frontend validation passed 179 tests
and the production build (462.08 kB initial bundle). Mocked-browser checks covered German and English at
360, 768 and 1440 px, progressive loading, retained history, independent history errors and keyboard drawer closure.

## Reconstruction and performance preparation

Reconstruction readers coordinate per workspace while revision invalidation remains independently
accessible. Filtered PP clients and earliest transaction dates share a bounded, revision/source-aware
read-only scope cache across performance and history requests. Authorization and quote coverage checks
remain active on cached results. DEBUG logs from `PerformanceTimings` separate preparation, scope
lookup/build and calculation. See [performance validation](../../portfolio-web/PERFORMANCE.md) for the
measurements, cache bounds and regression commands.
