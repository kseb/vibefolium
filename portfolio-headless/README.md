# vibefolium backend

The Java 25 backend serves the [Angular frontend](../portfolio-web/README.md), signs users in through
Pocket ID and stores workspaces in PostgreSQL. It reconstructs the Portfolio Performance model for
calculations and exports. See the [project overview](../README.md) for user-facing features.

## Guides

- [Local setup](#local-services-and-configuration) covers infrastructure, build and Pocket ID access.
- [Server deployment](#deploy-on-a-server) covers HTTPS, persistence and Kubernetes.
- [System status and metrics](#system-status-and-metrics) covers account and quote monitoring.
- [Data sources](docs/data-sources.md) covers quotes, external benchmarks, automatic classification and optional AI.
- [Workspace API and imports](docs/workspace-api.md) covers file compatibility, bookings, security editing, reconciliation and performance.
- [Taxonomies and rebalancing](docs/taxonomies-and-rebalancing.md) covers allocation, targets and the new-money optimizer.

## Local services and configuration

Create the ignored local configuration once:

```sh
cd vibefolium
cp portfolio-headless/.env.template portfolio-headless/.env
openssl rand -base64 32
openssl rand -hex 32
```

Set `POCKET_ID_ENCRYPTION_KEY` to the first value and `PORTFOLIO_DB_PASSWORD` to the second in
`portfolio-headless/.env`. Add the Pocket ID OIDC client ID and secret after registration.
For an existing PostgreSQL volume, keep its current password until you change it in PostgreSQL.
Both services bind to 127.0.0.1 only.
Start PostgreSQL and Pocket ID:

```sh
docker compose --env-file portfolio-headless/.env -f portfolio-headless/docker-compose.yml up -d --wait
```

The local Pocket ID service listens on `http://localhost:1411`. For browser development, register the callback
`http://localhost:4200/login/oauth2/code/pocket-id` and the logout callback
`http://localhost:4200/login`, then follow the access setup below.

## Build from a fresh checkout

Use a Java 25 JDK at version 25.0.5.1 or later, Maven, and the Node version declared in the frontend's
`package.json`. The Maven reactor builds the matching core and PDF bundles from this checkout and installs
them into the local Maven repository.

```sh
cd vibefolium
mvn -f portfolio-app/pom.xml -Plocal-dev -am \
  -pl :portfolio-target-definition,:name.abuchen.portfolio.pdfbox1,:name.abuchen.portfolio.pdfbox3,:name.abuchen.portfolio,:portfolio-headless \
  -DskipTests clean install
npm --prefix portfolio-web ci
npm --prefix portfolio-web run build
```

Start the backend with the local development environment from the previous section.

```sh
set -a
. portfolio-headless/.env
set +a
java -jar portfolio-headless/target/portfolio-headless-0.90.1-SNAPSHOT.jar
```

Run `mvn -f portfolio-headless/pom.xml test -DreuseForks=false` with Docker available for the PostgreSQL tests.
Flyway creates and migrates the database on startup. `PORTFOLIO_CONFIG_DIRECTORY` contains durable CSV import profiles.

## User access in Pocket ID

1. In Pocket ID, create a user group such as `portfolio` and add the users who need access, including your own
   account. Under **OIDC Clients → Portfolio → Allowed User Groups**, select the group and save. You can select
   more than one group.
2. Create a key under **Administration → API Keys**. Pocket ID gives the key the creating administrator's
   privileges. Keep it in the backend environment and rotate it when it expires. Portfolio uses it for
   `GET /api/oidc/clients/{id}` and `GET /api/users/{id}` at the configured OIDC issuer.
3. Set the required API key in the backend environment and restart the backend.

   ```dotenv
   PORTFOLIO_POCKET_ID_API_KEY=replace-with-pocket-id-api-key
   ```

Pocket ID group membership controls sign-in and existing sessions. Portfolio rechecks protected requests at
least once a minute when the user is active. Removing a user from the allowed groups or disabling their account
blocks access and retains their data. Adding the user back restores their existing portfolios. Portfolio matches
existing accounts by the same issuer and OIDC subject. During an upgrade from local approvals, keep the existing
issuer and configure the allowed groups before starting the new backend. Pocket ID group membership now decides
access for all users, including existing accounts.

Portfolio checks local accounts once a minute. The first Pocket ID `user_not_found` response blocks access and
starts a 24-hour retention period that survives backend restarts. After 24 hours, a fresh `user_not_found`
response triggers permanent removal of the local account, sessions, workspace data, import profiles, and
previews. If Pocket ID reports the account exists again, Portfolio cancels the pending deletion. If Pocket ID
is unreachable or the key expires, Portfolio denies access when a fresh check is due and waits for a confirmed
response before deleting data. Backups and exported files follow their own retention schedules.

## Deploy on a server

Run one backend instance with PostgreSQL and serve the Angular production build through the same HTTPS origin.
The application keeps login sessions and active import previews in the backend process. Put the database and
`PORTFOLIO_CONFIG_DIRECTORY` on persistent storage, and back up both before upgrades.

Register a confidential authorization-code client in Pocket ID. Use the public callback
`https://portfolio.example.org/login/oauth2/code/pocket-id` with scopes `openid profile email`. Set
`https://portfolio.example.org/login` under **Logout Callback URLs** so browser sign-out also ends the Pocket ID
session and returns to vibefolium. Keep the client secret and database password in the backend's environment.
Example settings for Caddy on the same host follow.

```sh
SERVER_ADDRESS=127.0.0.1
PORTFOLIO_FORWARD_HEADERS_STRATEGY=framework
PORTFOLIO_SESSION_COOKIE_SECURE=true
PORTFOLIO_OIDC_ISSUER_URI=https://identity.example.org
PORTFOLIO_OIDC_CLIENT_ID=portfolio
PORTFOLIO_CONFIG_DIRECTORY=/var/lib/portfolio-web
```

Also set `PORTFOLIO_OIDC_CLIENT_SECRET`, `PORTFOLIO_POCKET_ID_API_KEY`, `PORTFOLIO_DB_URL`,
`PORTFOLIO_DB_USER`, and `PORTFOLIO_DB_PASSWORD`.
Copy the contents of `portfolio-web/dist/vibefolium-web/browser` to `/srv/portfolio-web`. Run the
backend as a dedicated user with write access to its persistent directory and to the system temporary directory.
Only the proxy should be able to reach the backend port when forwarded headers are enabled.

```caddyfile
portfolio.example.org {
    @backend path /api/* /oauth2/* /login/oauth2/*
    handle @backend {
        reverse_proxy 127.0.0.1:8080
    }
    handle {
        root * /srv/portfolio-web
        try_files {path} /index.html
        file_server
    }
}
```

Open the public URL, sign in as a member of an allowed Pocket ID group, and create an empty workspace to check the
callback, cookie, and database configuration.

## Kubernetes and releases

See the [Helm deployment guide](deploy/helm/vibefolium/README.md) for Kubernetes configuration,
push checks, and versioned vibefolium releases.

## System status and metrics

Create a dedicated Pocket ID group for system status and set `PORTFOLIO_STATUS_ADMIN_GROUP_ID` to its ID.
Members who also have Portfolio access can open **System status** in the account menu. The page lists local
accounts and workspaces, including accounts without a workspace and accounts awaiting cleanup after removal from
Pocket ID. It shows global database size and estimated data size per workspace and owner. The estimate sums the
stored representations of workspace-owned rows. The database total also reflects shared data, indexes and other
database storage. Each booking is one economic event, including paired buys, sells and transfers.

A background job measures the inventory every five minutes. **Refresh** reloads the latest measurement and current
job states. The page marks stale results after a failed
measurement or after ten minutes. Job counts refer to items removed by each scheduled sweep, and
job statistics reset when the backend restarts.

Set `PORTFOLIO_MANAGEMENT_PORT=9091` to enable a separate HTTP listener for metrics. The default bind address is
`127.0.0.1`. Set `PORTFOLIO_MANAGEMENT_ADDRESS` to a private interface IP for a scraper on another host, and
restrict access to that interface and port. Keep the listener outside the public reverse proxy. The endpoint
accepts scrapes directly on this interface.

```sh
curl --fail http://127.0.0.1:9091/actuator/prometheus
```

| Metric families | What they measure |
| --- | --- |
| `http_server_requests_seconds_*`, `jvm_*`, `process_*`, `hikaricp_*` | Request counts, outcomes and latency, runtime resources, and database connections |
| `portfolio_inventory_*`, `portfolio_database_size_bytes` | Global counts, last successful measurement, collection failures, and PostgreSQL size |
| `portfolio_cleanup_*` | Runs by result, duration, removed entries, errors, running state, and last success by job |
| `portfolio_quotes_requests_total` | Workspace quote requests by kind, source (`scheduled`, `demand`, or `manual`), and outcome |
| `portfolio_quotes_stored_total` | Current and historical quote rows inserted or updated in committed refresh transactions |
| `portfolio_quotes_active_issues`, `portfolio_quotes_affected_securities`, `portfolio_quotes_last_*_timestamp_seconds` | Unresolved fetch issues by kind, affected securities, and the times of the last request, stored change, and completed scheduled run |

The inventory and job series use aggregate values and fixed job labels. The scrape endpoint serves in-memory
samples. Alert on the age of the last successful inventory sample to catch stalled collection.

The status page lists workspace securities with a failed or partial quote request in the last 24 hours.
A successful request for the same workspace, security, and quote kind clears that issue. The page shows the
100 most recent issues and counts each security once per workspace. Routine checks that reuse a cached quote
do not increment request counters, and an unchanged quote can be a successful request without a stored change.
The quotes section covers scheduled, on-demand, and manual workspace security refreshes. Counters and the
list of unresolved issues start afresh when the backend restarts.

For example, `sum by (kind) (increase(portfolio_quotes_stored_total[1h]))` shows the number of
changed quotes stored over the past hour. Security names, tickers, and workspace names are available in the
admin page.

## Isolated browser-test backend

See [the browser-test workflow](../portfolio-web/README.md#isolated-browser-testing-no-pocket-id-account-required)
for `npm run test:env` and `npm run test:e2e`. Both use the test-classpath-only `BrowserTestApplication`,
a separate `docker-compose.e2e.yml` PostgreSQL instance and a loopback OIDC test provider. The normal
`PortfolioHeadless` entry point, production security configuration and public API remain unchanged.

The launcher uses fixed local test connection settings and does not load `.env`. The harness strips
inherited application/Spring environment overrides, checks ports before starting, and records build and
server logs. Flyway migrates only the new `portfolio_e2e` database on port 15432. The database lives in
container tmpfs and disappears during cleanup. The regular database and Pocket ID remain running.

Synthetic fixtures are built through the original PP model and serializer. Financial calculations and
imports still use PP. A primary market-data gateway is registered only by the explicitly launched test
configuration, supplying deterministic synthetic inputs without network requests. Automatic
classification is disabled in this environment. Neither this gateway nor the test launcher is packaged
in the production JAR. No upstream PP module changes are required.

For a complete backend regression run with isolated Spring/Testcontainers lifetimes per test class:

```sh
mvn -f portfolio-headless/pom.xml test -DforkCount=2 -DreuseForks=false
```

This avoids reusing a cached Spring context whose container was stopped by an earlier test class.
Optional real-file and live-provider verification tests still require their explicit opt-in properties.

The test callback uses `http://127.0.0.1:14200/login/oauth2/code/pocket-id` and the distinct session
cookie `PORTFOLIO_E2E_SESSION`, keeping it separate from the regular localhost development application.
