#!/usr/bin/env bash
set -euo pipefail

oidc_provider="$(cd "$(dirname "$0")/../../portfolio-web/e2e" && pwd -P)/oidc-provider.mjs"
headless_image="${1:-vibefolium-headless:ci}"
web_image="${2:-vibefolium-web:ci}"
prefix="vibefolium-smoke-$$"
network="$prefix"
postgres="$prefix-postgres"
web="$prefix-web"
oidc="$prefix-oidc"
headless="$prefix-headless"

cleanup() {
  local status=$?
  if (( status != 0 )); then
    for container in "$postgres" "$web" "$oidc" "$headless"; do
      docker logs --tail 100 "$container" >&2 || true
    done
  fi
  docker rm -fv "$headless" "$oidc" "$web" "$postgres" >/dev/null 2>&1 || true
  docker network rm "$network" >/dev/null 2>&1 || true
}
trap cleanup EXIT

wait_for() {
  for (( attempt = 0; attempt < 45; attempt++ )); do
    if "$@"; then
      return 0
    fi
    sleep 2
  done
  echo "Timed out waiting for $*" >&2
  return 1
}

docker network create "$network" >/dev/null
docker run -d --name "$postgres" --network "$network" --network-alias postgres \
  -e POSTGRES_DB=portfolio -e POSTGRES_USER=portfolio -e POSTGRES_PASSWORD=portfolio \
  postgres:17-alpine >/dev/null
wait_for docker exec "$postgres" pg_isready -q -h 127.0.0.1 -U portfolio -d portfolio

# Kubernetes runs web and headless in the same pod, with the proxy using loopback.
docker run -d --name "$web" --network "$network" -p 127.0.0.1::8080 "$web_image" >/dev/null
docker run -d --name "$oidc" --network "container:$web" \
  --mount "type=bind,source=$oidc_provider,target=/oidc-provider.mjs,readonly" \
  node:24-alpine node /oidc-provider.mjs >/dev/null
wait_for docker exec "$oidc" node -e \
  'fetch("http://127.0.0.1:11411/.well-known/openid-configuration").then(r => { if (!r.ok) process.exitCode = 1; }, () => { process.exitCode = 1; })'

docker run -d --name "$headless" --network "container:$web" \
  -e SERVER_ADDRESS=127.0.0.1 -e SERVER_PORT=8081 \
  -e PORTFOLIO_DB_URL=jdbc:postgresql://postgres:5432/portfolio \
  -e PORTFOLIO_DB_USER=portfolio -e PORTFOLIO_DB_PASSWORD=portfolio \
  -e PORTFOLIO_CONFIG_DIRECTORY=/tmp/vibefolium \
  -e PORTFOLIO_OIDC_ISSUER_URI=http://localhost:11411 \
  -e PORTFOLIO_OIDC_CLIENT_ID=portfolio-e2e -e PORTFOLIO_OIDC_CLIENT_SECRET=local-test-only \
  -e PORTFOLIO_POCKET_ID_API_KEY=local-directory-test-only \
  -e PORTFOLIO_CLASSIFICATION_REFRESH_ENABLED=false -e PORTFOLIO_MARKET_DATA_REFRESH_ENABLED=false \
  "$headless_image" >/dev/null

url="http://$(docker port "$web" 8080/tcp)"
api_ready() {
  local headers
  headers="$(curl --silent --max-time 3 --dump-header - --output /dev/null "$url/api/auth/me")" || return 1
  grep -qE '^HTTP/[^ ]+ 401([[:space:]]|$)' <<<"$headers" &&
    grep -qi '^Set-Cookie: XSRF-TOKEN=' <<<"$headers"
}
wait_for api_ready

index="$(curl --fail --silent --show-error --max-time 5 "$url/")"
grep -q '<app-root' <<<"$index"

migrated="$(docker exec "$postgres" psql -U portfolio -d portfolio -At -v ON_ERROR_STOP=1 \
  -c 'SELECT count(*) > 0 AND bool_and(success) FROM flyway_schema_history')"
test "$migrated" = t
echo 'Angular, the API proxy, and Flyway migrations passed the container smoke test.'
