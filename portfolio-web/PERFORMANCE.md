# Performance changes — 2026-10-23

Comparison against the P2 working tree, using the same local production build configuration.
Sizes below are raw bytes/kB (decimal), not browser response times.

| Metric | Before | After |
| --- | ---: | ---: |
| Initial build output | 463.55 kB | 441.07 kB |
| Transactions component chunk | 474,382 bytes | 25,336 bytes |
| Chart.js code across all chunks (esbuild `bytesInOutput`) | 196,753 bytes | 172,358 bytes |
| Rendered rows in one 2,000-row import preview table | 2,000 | 50 |

The transactions chunk is about 94.7% smaller. Its previous largest inputs included PrimeNG's
DatePicker (83,021 bytes), Table (82,909), Select (46,788), InputNumber (30,055), Scroller (25,151)
and Paginator (17,340). The transaction page used none of their sorting/filtering/paging controls:
its existing server pagination, selections and filters now surround a semantic HTML table.

Chart registration now includes only the used line/bar controllers, scales and plugins. Chart.js
instances are updated in place for data, currency and locale changes; switching between a line and
bar chart still creates the appropriate chart type. Updated X keys are also used for synchronized
hover. All plotted financial values still come from backend responses.

The 109.41-kB theme is still awaited before the application is shown. It is additional to the initial
build output; these numbers must not be interpreted as the complete cold-start transfer budget.
The small synthetic backend timing sample does not establish a reliable end-to-end latency gain.
No hardware-dependent timing limit is used as a test acceptance criterion.

## Backend coordination and preparation

- Concurrent readers of one workspace serialize reconstruction/cache rechecks through a dedicated
  build gate. Invalidation uses a separate monitor and remains able to complete while a model is
  being built. Existing revision/generation checks reject old models; a failed build releases the gate.
- Portfolio filtering through PP's `PortfolioClientFilter` and the earliest transaction-date scan are
  reused across period/history requests. The read-only scope cache has eight entries, a five-minute
  TTL and keys containing workspace, revision, portfolio and source-client identity.
- An unchanged source model is filtered once, rather than separately before and after quote demand.
  A revision or source-client change rebuilds the scope. Authorization, revision reads and market-data
  freshness/coverage checks still run on requests served from a result cache; missing prices can be
  retried normally.
- Set the logger `name.abuchen.portfolio.headless.PerformanceTimings` to DEBUG to distinguish
  `prepare`, `scope-lookup`, `scope-build`, `period` and `history`. Timings do not log financial values.

Domain calculations remain in the original PP core; no financial formulas or aggregate SQL were added.

## Bounded rendering and formatting

CSV item previews, normalized results, transfer candidates, identifier findings, correlation evidence
and errors are paginated. PDF item previews use the same 50-row component. Paging changes only the
visible slice. The complete server preview and selections remain intact, including selections on
other pages; CSV confirmation still submits the batch identity and imports the complete server batch.
Server refreshes preserve the current page, clamping it only if the result becomes shorter.

Locale-sensitive number/date/collation formatters share bounded 128-entry LRU caches. Locale, currency
and formatting options are part of each key; changing language does not reuse the wrong formatter.
CSV identifier/correlation lookups are indexed per preview with weak references instead of repeatedly
searching all imported rows during rendering.

## Reproduce the checks

```sh
npm run build -- --stats-json
npm test
npm run test:e2e
```

Build metadata is written to `dist/vibefolium-web/stats.json`. The browser suite includes
an actual 2,000-row CSV preview and confirmation, verifies 50 displayed rows and all 2,000 persisted
transactions, and exercises chart period, projection and language changes on desktop/mobile.
Timing attachments in its HTML report are development-build diagnostics, not production SLAs.

Run the backend suite with Java 21 and Docker:

```sh
mvn -f portfolio-headless/pom.xml test -DreuseForks=false -DforkCount=2
```

Focused regression coverage includes concurrent reconstruction, independent workspaces, commit during
reconstruction, recovery after failure, scoped PP result parity, authorization on cache hits and quote
updates committed while preparing a calculation.

Verified locally: 201 frontend tests passed; 489 backend tests passed with seven optional tests skipped;
all 26 desktop/mobile browser tests passed against a fresh database. The production build succeeded.

## Chart latency follow-up — 2026-10-23

Chart requests now use stored PP data immediately and request missing historical prices in the
background. `marketDataRefreshing` is response state, attached outside the revision-keyed financial
result cache. Angular requests period and annual history in parallel, retains displayed charts while
polling, reconciles revisions, and cancels polling on navigation/reload/destruction. A localized notice
makes the pending price refresh visible. Financial calculations still use the original PP core.

Market-data inspection uses the shared read-only reconstructed Client. Only provider work receives an
isolated PP duplicate; stale-current-price duplication now happens inside the background job. Historical
requests coalesce, and unfillable/failed ranges respect the configured current-price freshness window
(default two hours). Retry entries include workspace, security, ticker/feed and effective date range,
are bounded to 512, and are removed if a concurrent revision rejects the price write.

`latestPriceObservations` previously transferred every historical price and discarded all but one per
security in Java. It now uses an indexed PostgreSQL lateral lookup with `LIMIT 1` per security,
preserving date priority, LATEST-over-HISTORICAL ties and workspace isolation. No financial aggregate
or new index is needed.

Read-only local diagnostic on the existing 97-security / 1,769-transaction model, using a pooled
PostgreSQL connection and the actual reconstruction, repository and calculation services:

| Backend service call | First sample | Subsequent samples |
| --- | ---: | ---: |
| Overview (includes initial model construction) | 1,050 ms | 10–12 ms |
| Period performance | 85 ms | 11–13 ms |
| Annual history | 103 ms | 13–15 ms |

Providers were disabled and queued refresh jobs were deliberately not executed, so this measures
returning stored data without waiting for a provider. Authentication was stubbed for the local read-only
diagnostic. These are service timings, not measured browser rendering/network latency or a guaranteed
one-second cold start. Initial model construction remains the cold-start limitation.

Validation: 204 frontend tests and the production build passed. The complete backend suite passed
(502 tests, seven optional skips), followed by 30 focused tests covering the final observation query,
PP mutation isolation, background refresh/coalescing/cooldown and performance result-cache state.
