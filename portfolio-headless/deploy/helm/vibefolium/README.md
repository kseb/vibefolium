# Deploy vibefolium on Kubernetes

The chart runs one pod with the Angular server and the Spring Boot backend. The
Angular server forwards API and OAuth requests to the backend over loopback.
Both share the public HTTPS origin. The pod is recreated during upgrades, so
active backend sessions and import previews are lost.

Provide PostgreSQL, Pocket ID, and an HTTPS ingress controller. Register a
confidential Pocket ID client with the callback
`https://portfolio.example.org/login/oauth2/code/pocket-id` and the logout
callback `https://portfolio.example.org/login`. Configure the allowed user groups and API key as described in the [backend guide](../../../README.md).

The chart creates the `vibefolium-env` Secret in the release namespace from the
`secret.env` values. Provide the individual backend environment variables:

- `PORTFOLIO_DB_URL` (for example `jdbc:postgresql://postgres:5432/portfolio`)
- `PORTFOLIO_DB_USER` and `PORTFOLIO_DB_PASSWORD`
- `PORTFOLIO_OIDC_ISSUER_URI` and `PORTFOLIO_OIDC_CLIENT_ID`
- `PORTFOLIO_OIDC_CLIENT_SECRET` and `PORTFOLIO_POCKET_ID_API_KEY`

The chart renders the Spring Boot actuator management server on port 9091 with
the `metrics` container port used by the Prometheus scrape. Override
`management.port` or disable the management server with `management.enabled=false`.

For a private registry package, set `imagePullSecrets` to a Secret with read access.
Create the TLS Secret for the public hostname, or configure your ingress
controller to obtain the certificate. Set the ingress controller's request
body limit to at least 50 MiB for portfolio imports.

Download `vibefolium-X.Y.Z.tgz` from the corresponding GitHub Release in
`kseb/vibefolium` and set `VERSION` to the vibefolium version `X.Y.Z`. The archive
references the tested images by digest in `ghcr.io/kseb/vibefolium-headless`
and `ghcr.io/kseb/vibefolium-web`. If using a registry mirror, override
`images.headless.repository` and `images.web.repository` and ensure it contains
the release digests. An explicit image tag overrides the digest.

```sh
helm upgrade --install vibefolium "vibefolium-$VERSION.tgz" \
  --namespace portfolio --wait \
  --set secret.create=true \
  --set ingress.enabled=true \
  --set ingress.className=nginx \
  --set ingress.host=portfolio.example.org \
  --set ingress.tlsSecretName=vibefolium-tls
```

The chart creates a PVC for CSV import profiles and retains it on uninstall.
Set `persistence.existingClaim` to use a pre-provisioned claim. Back up both
PostgreSQL and the PVC before upgrading. If another component provides HTTPS,
leave the Ingress disabled and route through the chart's ClusterIP service.

## CI and release versions

Branch pushes build the backend with the matching Portfolio Performance core
using JDK 25, build Angular and both container images, run both unit test suites,
and check Helm rendering. The backend image runs on Java 25. PostgreSQL
Testcontainers tests and Playwright E2E can be run locally using the
[backend](../../../README.md#build-from-a-fresh-checkout) and
[frontend](../../../../portfolio-web/README.md#isolated-browser-testing-no-pocket-id-account-required)
guides.

In `kseb/vibefolium`, a successful build on `main`
publishes both tested images under the commit's 12-character SHA and the
`snapshot` tag. A `vibefolium/image-*` tag can publish a specific commit by SHA.
To deploy `snapshot`, configure both image tags as `snapshot` and use the
`Always` pull policy. After both images are published, restart the Deployment to
pull the new images.

After publishing both snapshot images, CI keeps the current snapshot and the five
newest older SHA-tagged versions of each image. Older versions with a single
commit-SHA tag are eligible for removal after 30 days. Release tags, other aliases,
builds requested with an existing `vibefolium/image-*` Git tag, and untagged manifests
are preserved. Use a release digest for a deployment that needs a long-lived pin.
For cleanup, grant the repository **Admin** under **Manage Actions access** for
both GHCR packages.

To publish a release, tag the selected commit and push that tag to the
repository. For example, with `origin` as the Git remote:

```sh
git tag -a vibefolium-0.2.0 HEAD -m "vibefolium 0.2.0"
git push origin refs/tags/vibefolium-0.2.0
```

The tag supplies the shared vibefolium version for the images and the Helm
chart. The release workflow runs the CI checks, starts the built images with
a fresh PostgreSQL instance and the test OIDC provider, and checks database
migrations and the Nginx API proxy. It then pushes both images under `X.Y.Z`
and publishes the GitHub Release with the digest-pinned chart archive. The
release notes record the Portfolio Performance core version from Maven, the
full build commit, and both image digests. GitHub Container Registry controls
package visibility independently of GitHub repository visibility. The PP version follows the core
used by the tagged commit, including Maven snapshot versions.

Keep release tags immutable. A subsequent fix gets a new vibefolium version.
The source chart uses a development placeholder. When deploying it directly,
set both image tags explicitly.
