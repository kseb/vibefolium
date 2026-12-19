# DATABASE security detail flow

## Previous flow

The active workspace overview rendered holding names as plain text. The existing
SecurityDetailComponent expected documentId/id and requested obsolete
/api/documents/{documentId}/securities/{id} and transaction APIs; it had no active
Angular route. The workspace security endpoint accepted an internal PostgreSQL
security UUID and returned DatabasePortfolioRepository's metadata-only DTO with
null shares/value/performance and empty holdings.

## Implemented flow

A holding name in the DATABASE overview links to
/workspaces/:workspaceId/securities/:securityId. The guarded route loads the
existing SecurityDetailComponent using the PP security ID supplied by the overview.
The component also handles parameter changes and cancels outdated requests.

GET /api/workspaces/{workspaceId}/securities/{securityId}?period=1Y verifies
ownership, resolves the PP identifier inside that workspace's reconstructed Client,
and validates the period before requesting market data. Missing, foreign, and
internal database IDs receive the existing not-found response. Supported periods
are 1M, 3M, 6M, YTD, 1Y (default), 3Y, and MAX. MAX starts immediately before the
security's first non-future transaction, respecting PP's exclusive interval start.

MarketDataDemandService retains its existing current-holding quote behavior and
requests missing history only for the selected security and period. After demand
completes, DatabaseClientReconstructionService.reconstructCurrent supplies the
current committed revision for PortfolioService calculations. There is no manual
quote refresh or unconditional full-history request.

GET /api/workspaces/{workspaceId}/securities/{securityId}/transactions uses the
existing PortfolioService.getSecurityTransactions path, including its linked-entry
deduplication and fees/taxes/owner mapping. Optional from/to filters remain
supported. The detail page requests all security transactions independently of the
selected performance period.

## PP logic reused

- PortfolioService.getSecurity and its existing holding, value, currency-conversion,
  and performance DTO mapping.
- PortfolioSnapshot and ClientSnapshot for shares, current value, and holdings.
- LazySecurityPerformanceSnapshot and its existing security record for FIFO cost,
  gains, dividends, fees/taxes, TTWROR, and IRR.
- PortfolioService.getSecurityTransactions for economic security events.
- Security.getSecurityPrice and getPricesIncludingLatest for stored price data.

The DTO adds priceHistory containing dated prices within the selected range. The
existing value chart renders those prices without fabricated performance values.
Unavailable PP performance or conversion values remain null; empty price history
is explicitly displayed. Fully sold securities retain transaction history and can
show historical performance through MAX despite zero current holdings.

## Adapted and removed code

SecurityDetailComponent now has only workspace runtime parameters and APIs. Its
document-not-found, encrypted-document, and document-load branches were removed,
along with unused manual quote-action styles. Obsolete security-detail links in
inactive overview/transaction document branches were removed. No document-specific
security-detail routing tests remain. Other legacy document features were left
outside this change.

The unused metadata-only DatabasePortfolioRepository.security method and its now
unused externalSecurityId helper were removed. Its raw stored-price repository
query remains available for existing uses; the detail chart uses the PP-backed
priceHistory DTO instead.

The account-balance placeholder in DatabaseWorkspaceComponent now formats the
existing currentBalance/currency response, preserving zero and unavailable values.

## Changed files

Backend paths under portfolio-headless:

- src/main/java/name/abuchen/portfolio/headless/ApiDtos.java
- src/main/java/name/abuchen/portfolio/headless/DatabasePortfolioRepository.java
- src/main/java/name/abuchen/portfolio/headless/DatabaseWorkspaceService.java
- src/main/java/name/abuchen/portfolio/headless/PortfolioService.java
- src/main/java/name/abuchen/portfolio/headless/WorkspaceController.java
- src/test/java/name/abuchen/portfolio/headless/DatabaseSecurityDetailIntegrationTest.java
- SECURITY_DETAIL_FLOW.md

Frontend paths under portfolio-web/src/app:

- app.component.html
- app.component.spec.ts
- app.routes.ts
- database-workspace.component.ts
- database-workspace.component.spec.ts
- performance-chart.component.ts
- performance-chart.renderer.ts
- portfolio-api.service.ts
- portfolio-api.service.spec.ts
- portfolio-api.types.ts
- security-detail.component.ts
- security-detail.component.html
- security-detail.component.css
- security-detail.component.spec.ts
- transactions.component.html
- transactions.component.spec.ts

No upstream Portfolio Performance module was changed by this task. Pre-existing
workspace changes were preserved.

## Validation

- Complete backend suite, Java 21: mvn -f portfolio-headless/pom.xml test.
  174 tests: 169 passed, zero failures/errors, 5 existing opt-in checks skipped.
  PostgreSQL integration tests executed through Docker/Testcontainers, including
  all 10 new security-detail integration tests. Skips require real import files
  or explicit live-provider/classification/factsheet settings.
- Complete frontend suite: npm --prefix portfolio-web test.
  86 tests passed across 12 files. Includes actual holding-link navigation through
  the guarded Angular route, component loading, workspace API IDs, loading/error
  and retry behavior, period selection, current holdings/value, PP performance,
  transactions, chart data, sold securities, route changes, and account balances.
- Production frontend build: npm --prefix portfolio-web run build.
  Successful. Initial bundle 640.39 kB exceeds the configured 500 kB warning budget;
  no build error.

## Remaining legacy security-detail dependencies

None in the active security-detail route, component, API calls, or holdings link.
Unrelated legacy document branches elsewhere in the application remain out of scope.
