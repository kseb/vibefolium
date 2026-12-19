# Isolated browser testing (no Pocket ID account required)

The test environment runs the real frontend, backend, PostgreSQL and PP engine. A local OIDC provider
replaces Pocket ID and offers **Test Alice** and **Test Bob**, without passkeys. It exercises the normal
OAuth authorization-code flow, signed tokens, application sessions, CSRF and workspace ownership.
There is no frontend authentication bypass and no production test-login endpoint.

Requirements: a Java **25** JDK at version **25.0.5.1** or later (`JAVA_HOME`), Maven, Node (as specified in
package.json), Docker with Compose, and the core PP Maven artifacts required by the normal backend build. On a fresh checkout build/install
those artifacts using the [backend build instructions](../../portfolio-headless/README.md#build-from-a-fresh-checkout).
Install browser dependencies once:

```sh
cd portfolio-web
npm ci
npx playwright install chromium
# On Linux CI: npx playwright install --with-deps chromium
npm run test:oidc
npm run test:env
```

Open **http://127.0.0.1:14200**, click **Sign in with Pocket ID**, and choose a test user. Alice has empty,
representative and large portfolios (2,000 trades, 25 securities); Bob has a private portfolio. All data
are synthetic. PP XML is generated with the PP model/serializer and imported through the existing API.
CSV and a real text PDF rendered from a sanitized extractor fixture are available in the printed output
folder. Market data comes from a test-only provider; classification refreshes are disabled. The environment
never loads the normal `.env` or contacts Pocket ID, Yahoo or classification providers.

`Ctrl+C` stops only services started by this command and removes its disposable database. Restarting
creates fresh data. If startup fails, fix the error shown in the printed logs and rerun; occupied ports
are reported without stopping existing services. Ports are bound to loopback: frontend **14200**,
backend **18080**, OIDC **11411**, PostgreSQL **15432**. Test databases use a distinct Compose project
and container-local temporary storage, with no production volumes.

For the complete automated run, stop any interactive `test:env` first, then run:

```sh
npm run test:e2e
```

This starts and seeds a fresh environment, runs Chromium desktop and mobile workflow tests,
and cleans up even after failures. Missing Docker, failed startup or failed seeding returns a nonzero
exit status. Tests use their own workspaces. HTML reports, failure screenshots, traces, videos,
browser-console output and server logs are retained under the ignored `test-results/environment-*`
folder. View a report with `npx playwright show-report <printed-folder>/report`.

The suite covers login/logout, CSRF, ownership, navigation/detail pages, empty/large portfolios,
keyboard navigation, booking preview/create/edit/delete/persistence, CSV and PDF cancellation,
confirmation and duplicate detection. Timings are diagnostic measurements from a development build,
not hardware-independent performance thresholds. Production PP formulas are never duplicated in tests.
Any application bugs exposed by these checks should be fixed separately, not hidden by test mocks.

This does **not** validate real Pocket ID/WebAuthn or real market-data providers. Those integrations
continue to require their separate tests. The test launcher and synthetic quote service are in backend
test sources and excluded from production packages. Test OIDC signing keys, codes and tokens exist
only for the current process. Generated browser sessions contain synthetic users only and are ignored
by Git; treat the environment as local development tooling, never deploy it.

If the terminal or its process tree is forcibly killed (for example SIGKILL), no program can guarantee
running its shutdown handler. The printed folder contains `control.json` with the environment PID and
its exact Docker project name. Send `SIGTERM` to that PID for a graceful stop. If it is already gone,
remove only the recorded project with:

```sh
docker compose -p <project-from-control.json> -f ../portfolio-headless/docker-compose.e2e.yml down --volumes
```

The explicitly expected failures in [KNOWN_ISSUES.md](KNOWN_ISSUES.md) document existing application
bugs. They retain the intended assertions and turn into unexpected passes when the application is fixed.

The test browser origin deliberately uses **127.0.0.1**, while the normal documented development URL
uses **localhost**. This keeps browser CSRF cookies separate across the two environments; different
ports alone would not isolate cookies. The test backend additionally uses the distinct session cookie
`PORTFOLIO_E2E_SESSION`. Always use the printed test URL rather than substituting another hostname.
