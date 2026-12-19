# Security metadata editing — implementation report

## API and editable fields

- Authenticated `PATCH /api/workspaces/{workspaceId}/securities/{securityId}?expectedDataVersion=N`.
- `GET /api/workspaces/{workspaceId}/securities/{securityId}/metadata` returns the four editable values and
  their consistent `dataVersion`, without market-data requests.
- `securityId` follows the existing detail route: the PP external ID, which can also be a non-UUID string.
- Supported JSON fields: `name`, `isin`, `tickerSymbol`, `wkn`. Omitted fields are unchanged; optional identifiers
  can be cleared with null or an empty string. Unsupported fields and non-string values are rejected.
- Both routes check workspace ownership and scope the security lookup to that workspace. The mutation also
  uses the existing authentication and CSRF protection.

## Validation

Name, ticker and WKN are trimmed. Name cannot be empty. Maximum lengths follow the existing columns:
name 500, ticker 100, WKN 32, input ISIN 32. ISIN whitespace is removed, casing is normalized, and the final
value must match PP's 12-character structure and `Isin.isValid` check. This intentionally retains the utility's
existing compatibility exceptions for reserved institution-specific prefixes; it does not guess corrections.

Another security using the normalized target ISIN in the same workspace causes HTTP 409 `DUPLICATE_SECURITY_ISIN` with the conflicting security ID/name.
The UI offers a separate reviewed merge; an ordinary PATCH never merges automatically. Other workspaces do not participate in this
check. No ticker or WKN uniqueness rule is introduced.

## Persistence, identity and concurrency

One transaction locks the workspace through `WorkspaceRevisionService`, validates `expectedDataVersion`,
and updates the four metadata columns of the existing security row. A stale revision returns the established
HTTP 409 `WORKSPACE_REVISION_CONFLICT`. The workspace lock also serializes competing identifier edits.

The internal PostgreSQL security UUID and PP external ID never change. Transaction events, legs and units,
taxonomy assignments, and price rows are not updated, recreated or deleted. Reconstruction retains the PP
identity with corrected metadata; PP XML export/reload preserves this identity and the existing history.
No custom PP XML metadata is added.

An actual change advances `dataVersion` exactly once and invalidates the reconstructed Client cache only after
commit. No-op edits do neither. Rollbacks preserve the previous version and cache.

## Classification and market data

ISIN, ticker or WKN changes mark existing AUTO states `STALE`, clear the old identifier fingerprint and pending
proposal, and preserve current assignments and provenance. MANUAL states and assignments remain unchanged.
The existing scheduler/explicit refresh eligibility logic picks up the new metadata. Results and failures from
provider work started with old identifiers are ignored. A successful new snapshot stores the new fingerprint,
so it does not remain eligible merely because of the identifier edit.

Saving does not call classification or market-data providers and does not discard historical prices. Future
demand-driven market-data requests reconstruct the updated Security. Existing market-data revision checks
prevent a result based on an older workspace snapshot from being committed after the edit.

No persisted automatically derived symbol-resolution cache was found that needs deletion. Yahoo market data
reads the current ticker; classification symbol resolution uses current identifiers. An explicitly configured
PP CoinGecko coin ID remains authoritative and is preserved: it is provider configuration, not an automatically
cached old-identifier mapping. Editing that explicit provider setting remains a separate possible follow-up.
Existing provider cooldown/failure state is retained; this feature does not force a retry or full history refresh.

## Frontend

The DATABASE detail page has a small Edit security form with current values, Save and Cancel. Successful saves
update displayed metadata in place without navigation or a quote refresh. API validation errors and revision
conflicts stay visible in the form. Identifier changes show the history-preservation and future-resolution note.
The form prevents duplicate submissions and saving after a failed metadata read.

## Verification

- Backend: 43 tests passed, no failures or skips, across DatabaseSecurityDetailIntegrationTest,
  WorkspaceRevisionIntegrationTest, AutomaticClassificationIntegrationTest, AutomaticClassificationServiceTest,
  and MarketDataDemandServiceTest. PostgreSQL integration tests ran in isolated Docker containers with Java 21.
- Tests compare existing database history rows before/after edits, verify both identities, MANUAL preservation,
  AUTO eligibility, old-result rejection, fresh-fingerprint persistence, reconstruction and real PP export/reload,
  invalid and duplicate ISINs, workspace scoping, authentication/CSRF, no-op behavior, exact revision advancement,
  after-commit invalidation, and rollback.
- Frontend: all 93 tests in 12 files passed. Includes action visibility, populated values, saving in place,
  validation/duplicate/revision errors, cancel, failed metadata loading, and encoded API routing/revision transport.
- Production frontend build passed, with a warning that the initial bundle exceeds the configured 500 kB warning
  threshold (approximately 654 kB; below the 1 MB error threshold).

## Changed files

Backend, under `portfolio-headless/`:

- `src/main/java/name/abuchen/portfolio/headless/SecurityMetadataController.java` (new)
- `src/main/java/name/abuchen/portfolio/headless/SecurityMetadataService.java` (new)
- `src/main/java/name/abuchen/portfolio/headless/ClassificationPersistenceService.java`
- `src/test/java/name/abuchen/portfolio/headless/DatabaseSecurityDetailIntegrationTest.java`
- `README.md`
- `SECURITY_METADATA_EDITING.md` (this report)

Frontend, under `portfolio-web/src/app/`:

- `portfolio-api.types.ts`
- `portfolio-api.service.ts`
- `portfolio-api.service.spec.ts`
- `security-detail.component.ts`
- `security-detail.component.html`
- `security-detail.component.css`
- `security-detail.component.spec.ts`

No migrations or upstream Portfolio Performance module changes were needed.
