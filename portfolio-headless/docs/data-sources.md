# Data sources in vibefolium

This guide describes data retrieval specific to the web app. The [project overview](../../README.md)
summarizes the differences from Portfolio Performance.

- [Quote updates](#demand-driven-market-data)
- [External benchmarks](#external-benchmarks)
- [Automatic security classification](#automatic-security-classification)
- [Optional AI document analysis](#optional-ai-document-analysis)

## Demand-driven market data

In Portfolio Performance, the quote feed can be configured per security. For automatic updates,
vibefolium selects the provider on the server. It fetches daily quotes from **Yahoo Finance** by the security's ticker
(including the exchange suffix, when applicable), using Portfolio Performance's Yahoo parser.
It uses **CoinGecko** instead when the security has a valid CoinGecko coin ID, or when both
the ticker and name identify Bitcoin, Ethereum or Solana. CoinGecko requests use the coin ID and
the security's quote currency. The ISIN lookup described under automatic classification is for
classification metadata, so it does not fill in a missing ticker for automatic quote updates.

The overview and an hourly background job check current positions with a non-zero holding, an
active security and a ticker. They reuse stored PostgreSQL prices, fetch a missing price on demand,
and return a usable stale price while a background refresh runs.

Performance and security-history requests likewise fetch only a required missing range. Complete YTD, 1Y, or MAX
history is never downloaded again. Weekends and exchange holidays are evaluated through PP trade calendars;
known ticker suffixes additionally select an exchange timezone/session and unknown listings use a conservative
fallback session. Successful valuation changes increment the workspace `data_version` and invalidate the
reconstructed Client cache; cached Clients themselves are never mutated.

An automatic quote pause is a workspace setting for a single security. The security editor accepts an optional
reason and review date. Data quality lists paused securities and marks when a review is due. Clearing the pause
allows automatic latest and historical quote requests again. The review date leaves the pause in effect.
This extends Portfolio Performance: the core's inactive status has broader effects on security selection.
vibefolium stores the pause in PostgreSQL and values holdings through the original Portfolio Performance model
using stored quotes. The pause is local to vibefolium and is outside the Portfolio Performance XML format.

The small set of operator settings is:

```properties
portfolio.market-data.current-price-freshness=1h
portfolio.market-data.post-close-delay=1h
portfolio.market-data.provider-concurrency=1
portfolio.market-data.yahoo-minimum-interval=3s
portfolio.market-data.yahoo-initial-cooldown=1m
portfolio.market-data.yahoo-maximum-cooldown=2h
portfolio.market-data.refresh-enabled=true
portfolio.market-data.refresh-interval=1h
portfolio.market-data.scheduler-initial-delay=10s
portfolio.market-data.coingecko-demo-api-key=
portfolio.market-data.coingecko-api-key=
```

Equivalent `PORTFOLIO_MARKET_DATA_*` environment variables are supported. Every provider call carries a demand
reason (`CURRENT_VALUATION_STALE`, `CURRENT_VALUATION_MISSING`, `SCHEDULED_REFRESH`,
`HISTORICAL_RANGE_MISSING`, `NEW_SECURITY_INITIALIZATION`, or `SECURITY_CHART_RANGE_MISSING`). Overview responses expose only safe freshness
states: `FRESH`, `STALE_REFRESHING`, `STALE_PROVIDER_UNAVAILABLE`, and `MISSING`.

## External benchmarks

In performance analysis, you can compare against a security already in the workspace or search
**Yahoo Finance** for a separate listing by name or symbol. For a separate listing, vibefolium verifies
its symbol and trading currency, parses daily closing prices with the Portfolio Performance Yahoo
parser and keeps that price history in a separate PostgreSQL cache. Selecting a listing starts the
first history load in the background. Subsequent requests reuse coverage already fetched and
request only missing ranges.

See [performance analysis](workspace-api.md#data-quality-income-bookings-pdfs-and-performance-analysis)
for the benchmark options and the inputs used in the virtual portfolio comparison.

## Automatic security classification

DATABASE workspaces receive four managed PP taxonomies: Asset Class, Country, Region, and Sector. Imported
custom taxonomies are not claimed or rewritten. If a custom taxonomy has a conservatively matching display name,
the managed one is named `Automatic …` so ownership is explicit and the existing structure remains independent.
The stable managed key and PP-compatible taxonomy ID—not the translated or edited display name—identify each
managed taxonomy.
New securities become eligible after the financial transaction
commits; provider HTTP is never part of CSV or PP import. A first result is stored as a reviewable proposal,
while later refreshes of AUTO-managed assignments are applied transactionally. A MANUAL override locks only the
selected security/taxonomy pair and can explicitly be returned to AUTO. Provider failures retain the last
successful assignments and do not affect import, quotes, export, or workspace availability.

The scheduler defaults to weekly refreshes and refreshes only missing, stale, or identifier-changed securities
with a current non-zero holding. Workspace-wide manual refreshes use the same holding filter. Closed historical
positions retain existing classifications but do not trigger provider requests. An explicitly requested refresh
for one security remains available for historical investigation.
It can be configured with:

```properties
portfolio.classification.enabled=true
portfolio.classification.refresh-enabled=true
portfolio.classification.refresh-interval=7d
portfolio.classification.stale-after=7d
portfolio.classification.request-timeout=12s
portfolio.classification.max-response-bytes=5000000
portfolio.classification.openfigi-api-key=
portfolio.classification.providers.yahoo.enabled=true
portfolio.classification.providers.openfigi.enabled=true
portfolio.classification.providers.ishares.enabled=true
portfolio.classification.providers.amundi.enabled=true
portfolio.classification.providers.xtrackers.enabled=true
portfolio.classification.providers.vanguard.enabled=true
```

Every external source is independently optional. Setting `portfolio.classification.enabled=false` disables all
classification network traffic while imported and manual PP taxonomies remain usable. The corresponding environment
variables are listed in `.env.template`; secrets such as the optional OpenFIGI key are never returned or logged.

Dimension semantics are deliberately narrow:

- **Asset Class** uses the small PP-compatible vocabulary Equity, Fixed Income, Cash, Commodity, Real Estate,
  Crypto, and Other.
- **Country** for a direct equity is company-country/domicile metadata, not geographic revenue exposure. For a
  supported ETF it is official economic fund or benchmark exposure.
- **Region** is derived only from normalized Country weights using `default-region-mapping-v1`. It is an
  application-defined grouping, not provider region data.
- **Sector** uses the canonical eleven-sector vocabulary plus explicit Other. Industry is not automatically stored.

### Classification providers

- **Yahoo equity and fund metadata** first uses a configured PP ticker when it still resolves to the expected
  instrument type. Equities supply Equity, company
  country, sector, and optional industry. ETFs/funds use structured fund positions and weighted sector data;
  because Yahoo does not provide a compatible country breakdown here, Country and Region remain unassigned.
  Cryptocurrency instruments resolved by Yahoo receive the Crypto asset class; the common PP symbols BTC, ETH,
  and SOL are resolved to their Yahoo EUR metadata symbols. The provider uses Yahoo's structured quote-summary response behind a provider-specific
  cookie/crumb session; the response format is not a documented public contract and is isolated behind
  `SecurityClassificationProvider`. One retry is made only when that session expires. A missing, ambiguous, or
  unavailable result remains unsupported/failed rather than being guessed. If a configured listing ticker has
  no usable metadata, a valid ISIN is searched exactly and then resolved through OpenFIGI if necessary. Only
  exact Equity mappings for common stock, depositary receipt, ETF, or fund instruments are accepted, and their
  names/types are verified again against Yahoo; primary exchanges rank ahead of regional German listings.
  The optional `portfolio.classification.openfigi-api-key` (environment variable
  `PORTFOLIO_CLASSIFICATION_OPENFIGI_API_KEY`) raises the official request limit. Without a key, calls are paced.
  Only the ISIN is sent to OpenFIGI. This classification-only resolution never changes the security's persisted
  PP ticker. Derivative-looking securities are excluded before external identifier resolution.
- **Official Amundi/Lyxor factsheets** are addressed by exact ISIN and the returned PDF must repeat that ISIN.
  Country and sector benchmark exposure is used, including for synthetic funds. Documents without a supported
  allocation remain unsupported rather than being inferred.
- **DWS/Xtrackers official structured product data** is addressed by exact ISIN and must confirm that ISIN in the
  response. Countries and sectors come from the issuer's benchmark allocation, with an official factsheet fallback
  when the verified product response has no usable allocation. This represents index exposure for synthetic funds.
- **Vanguard official product catalog and GPX allocation data** dynamically resolve all products published in
  Vanguard's current Irish catalog. The catalog maps exact ISINs to opaque Vanguard product IDs; the subsequent
  country response must confirm the same ISIN. Provider version `official-gpx-v2` selects one
  dated country scheme (FT preferred, otherwise MSCI), never both, and uses fund weights only.
  No Vanguard ISIN list is kept in application code.
- **iShares/BlackRock official holdings CSV** dynamically resolves the current European exact-ISIN product
  catalog (and US products through an exact OpenFIGI ticker handoff). It aggregates
  official holding weights into country and sector, then derives regions internally.
  Only aggregate PP assignments are stored—never constituent rows. Fund domicile is ignored.

Each provider declares quality and exposure basis for every dimension it supplies. The service chooses the best
validated result independently for Asset Class, Country/Region, and Sector: official benchmark or fund exposure
beats general market metadata, while Yahoo can still fill a dimension absent from official data. Selection does
not depend on Spring bean order. Persisted DB-only provenance includes provider, adapter version, quality, exposure
basis (`FUND_HOLDINGS`, `BENCHMARK`, `FUND_ALLOCATION`, or `GENERAL_METADATA`), as-of date, refresh time, and
normalization version. A partial provider outage does not delete the last successful assignments.

UBS, L&G and VanEck do not yet expose a stable official exact-ISIN catalog plus complete country allocation that
has been integrated here. Yahoo can supply their asset class and sectors, but Country/Region remain unassigned
unless an official exposure source succeeds. No country is inferred from a fund name, domicile, top-ten list, or
similarly named replacement fund. There is deliberately no FMP, Twelve Data, or other commercial allocation
fallback.

Country aliases and sector labels use normalization version 2. Region is derived from normalized
country exposure after integer rounding so both totals stay exactly consistent. Mexico is assigned to North America; Russia and Turkey to
Europe. An explicit provider `Other` remains Other; unknown labels, cash, and unknown rows remain unclassified.
Totals within 0.5 percentage points of 100 are corrected as provider rounding; meaningful missing exposure is
left visible as PP's “Without classification”. Assignment weights retain PP's 1/100-percent precision. Material provider totals above 100.5% are rejected rather than proportionally limited.

Authenticated endpoints are under `/api/workspaces/{workspaceId}`: `GET /securities/{securityId}/classifications`,
proposal apply, and the per-taxonomy AUTO/MANUAL update. `GET /classifications/coverage` reports held-security
coverage per dimension, status, and contributing provider without exposing raw provider responses. Managed
AUTO classifications refresh automatically in the background: when a view or rebalancing needs them, missing or
stale AUTO data (older than `portfolio.classification.stale-after`, default 7 days) is refreshed on the shared
application task executor, deduplicated per security, with a minimal retry backoff (`portfolio.classification.retry-backoff`).
The periodic scheduler remains a safety net for current holdings. MANUAL assignments are never overwritten.
Provider URLs are fixed constants; no arbitrary URL is accepted from clients.

Automatic results remain ordinary Portfolio Performance taxonomy nodes and exact scaled-integer assignments.
Portfolio Performance continues to calculate hierarchy, allocation, targets, and “Without classification”. Export
writes only that normal PP structure; AUTO/MANUAL and provider metadata are deliberately removed from the PP XML.
Consequently assignments imported from a PP file are user-owned MANUAL assignments unless trusted in-process
metadata explicitly proves otherwise. They are not overwritten until the user switches that security/taxonomy
pair back to AUTO.

Accounts have one narrow managed-taxonomy rule: database reconstruction derives a normal 100% assignment from
every account to `Automatic Asset Class -> Cash`. The assignment is not stored in
`classification_assignments` and needs no account-management workflow. Any imported/stored account placement in
that managed taxonomy is replaced in the reconstructed read model, which prevents export/reimport duplicates.
Security assignments are unchanged, and accounts remain unassigned in Automatic Country, Region and Sector.
Because `TaxonomyAllocation` receives an ordinary PP assignment, account balances contribute to Cash actuals,
leave the Asset Class “Without classification” total, and are included in INVEST_NEW_MONEY's starting allocation.

### On-demand AI classification research

Enable research in the backend environment. For Mistral, use these values:

```dotenv
PORTFOLIO_CLASSIFICATION_AI_ENABLED=true
PORTFOLIO_CLASSIFICATION_AI_PROVIDER=mistral
PORTFOLIO_CLASSIFICATION_AI_MODEL=mistral-medium-latest
PORTFOLIO_CLASSIFICATION_AI_API_KEY=your_mistral_api_key
```

OpenAI remains the default provider. Use the provider's API key and a model that supports web search
and structured outputs. Both providers use the same JSON Schema and source validation. For Mistral,
vibefolium reads sources from completed web-search results as well as citations attached to the answer.
This supports structured replies that include sources only in the tool results.
[OpenAI Responses web search](https://developers.openai.com/api/docs/guides/tools-web-search) ·
[Mistral Conversations web search](https://docs.mistral.ai/studio/agents/agent-tools/websearch)

Research is available in the security classification manager for missing automatic assignments.
The user sees the recipient API endpoint and the exact security identifiers before searching. The search
sends the ISIN where available. Otherwise it sends the name and the WKN or ticker when available.
The preview displays evidence links and published allocation dates. Explicit confirmation
writes the normalized assignments with AI research provenance. The preview and its links are
temporary. Preview tokens are bound to the user, workspace and security, remain valid for 15 minutes,
and are stored in the backend process that issued them. Use the same backend instance for
preview and confirmation.

This web extension supplies source-backed suggestions for the managed Portfolio Performance taxonomies.
Portfolio Performance still calculates allocations from the confirmed assignments. Regular providers
can replace AI-sourced assignments on refresh. ETF weights come from explicitly published fund
allocations and any undocumented remainder stays unclassified.

For a category with an existing assignment, **Research again with AI** previews the current and
proposed weights side by side. Confirming replaces only that category and saves it as a manual
override with AI provenance. Automatic updates still apply to categories in automatic mode.
An override can be returned to automatic management from **Details and options**. Portfolio
Performance XML import and export use the same assignment structure for these weights.

Under the security classifications API, `POST /ai-research` takes the recipient and identifiers
returned as `aiResearch` by the details endpoint. The optional `taxonomyKey` selects an existing
managed category for replacement. `POST /ai-research/apply` takes the preview token.
If the affected assignments change before confirmation, the request returns a conflict and the
user can start a new search.

## Optional AI document analysis

The **AI assistant** can send selected, masked document excerpts and account and portfolio metadata,
including matching security identifiers, to the model API configured by the operator. vibefolium has
no default AI provider. The assistant shows the recipient and data categories before
**Upload and analyze with AI**, and **View sent excerpts** shows the excerpts used.

Regular CSV and PDF imports and the local **Reconcile data** workflow remain available without a model API.
See the [import and reconciliation guide](workspace-api.md#import-and-reconciliation-assistant) for setup,
document requirements, and how proposals are checked against the source.
