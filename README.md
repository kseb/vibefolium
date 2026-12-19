# vibefolium

vibefolium is a self-hosted web app for tracking and analyzing investment portfolios.
It uses the [Portfolio Performance](https://github.com/portfolio-performance/portfolio) engine for
valuations, returns, taxonomies and supported import formats.

Sign in through Pocket ID to open your portfolios in the browser. Workspaces live in PostgreSQL.
Start with an empty portfolio or import an existing Portfolio Performance file. You can export the
current workspace as a file for the desktop app.

## What you can do

- Review holdings, account balances, income and historical performance. Compare performance with a
  benchmark and explore savings and growth scenarios in the wealth projection.
- Record bookings, preview CSV and PDF imports, and reconcile statements against account balances
  or holdings before confirming changes.
- Review country, region, sector and asset-class allocations, set targets, and preview how an
  additional investment could move your portfolio toward those targets.

## Where vibefolium gets its data

The data retrieval below is specific to the web app. The [data sources guide](portfolio-headless/docs/data-sources.md)
covers provider selection, refresh rules and configuration.

| Feature | Source in vibefolium |
| --- | --- |
| Automatic quote updates | Yahoo Finance by ticker, or CoinGecko for supported cryptocurrencies. The web app selects the source for automatic updates and fetches missing or stale data as needed. |
| External benchmarks | Yahoo Finance listing search and daily closing prices. vibefolium can compare with an external listing without adding it to your workspace. |
| Automatic classifications | Yahoo Finance for company and fund metadata, OpenFIGI for identifier lookup, and official fund or index exposure from iShares/BlackRock, Amundi/Lyxor, Xtrackers/DWS and Vanguard. Region weights are derived from country weights. |
| Optional AI document analysis | The model API configured by your installation receives selected, masked excerpts and matching metadata when you choose to analyze with AI. |

## Run vibefolium

```sh
git clone https://github.com/kseb/vibefolium.git
cd vibefolium
```

- [Run locally](portfolio-headless/README.md#local-services-and-configuration) with Java 25, Maven,
  Node, and Docker Compose for PostgreSQL and Pocket ID.
- [Deploy behind an HTTPS reverse proxy](portfolio-headless/README.md#deploy-on-a-server)
  or [deploy on Kubernetes with Helm](portfolio-headless/deploy/helm/vibefolium/README.md).
- [Develop and test the frontend](portfolio-web/README.md), including an isolated browser test environment
  with synthetic portfolios.

## Screenshots

Both screenshots show the same synthetic test portfolio.

### Portfolio overview

![Portfolio overview with balances and historical performance charts](portfolio-web/docs/screenshots/portfolio-overview.png)

### Wealth projection

![Wealth projection comparing four growth scenarios over 20 years](portfolio-web/docs/screenshots/wealth-projection.png)
