# Security merging

Use **Merge securities** on the security that should keep its identity. Choose the other existing security with
the desired name, ISIN, ticker and WKN. The duplicate-ISIN error also offers a direct entry with the other security
preselected. No transaction statement is required and no real portfolio is modified until Confirm merge.

## Behavior

- The opened security's internal UUID and PP external ID survive. The other security's transaction relationships
  move to that row without recreating transactions, economic events, legs or units. The other security row is removed.
- The selected other security supplies the four metadata fields, calendar, online ID and feed configuration.
  Both securities must have the same currency. Notes are combined, and property conflicts prefer the other entry.
- Ratio 1 leaves historical share quantities and price values unchanged. An explicitly chosen ratio multiplies
  all share quantities belonging to the opened security (including dividend share counts), and divides its prices.
  This creates a continuous, retrospectively adjusted history in new share units. It does not record a dated
  corporate action. Cash payments and other transactions, if applicable, must be represented separately.
- Cash amounts, transaction dates, fees, taxes and cross-entry relationships remain unchanged. Transactions are
  never automatically deduplicated. The preview reports the resulting combined holding.
- Unique price dates/types are retained. For overlapping records, the reviewed CURRENT/OTHER policy chooses
  which to keep. Price adjustment rounds to PP's stored quote precision; share adjustments must be exact at
  eight decimals. Invalid/overflowing adjustments are rejected before persistence.
- Taxonomies present on only one security retain their assignments. For overlapping taxonomies the reviewed
  policy chooses one complete assignment set; this can include manual assignments. The preview names the affected
  taxonomies. Selected MANUAL state remains manual; AUTO states become stale with old proposals cleared.
- No provider calls are made inside the merge. Normal demand-driven reads after the merge use the reconstructed
  security and new metadata.

## API and transaction guarantees

All routes are authenticated and scoped to an owned workspace, using existing PP external IDs in the URL:

- `GET /api/workspaces/{workspaceId}/securities/{securityId}/merge`: all other securities, including unheld entries.
- `POST .../merge/preview`: `{otherSecurityId, ratio, pricePreference, classificationPreference}`.
- `POST .../merge?expectedDataVersion=N`: the reviewed request and existing workspace revision contract.

Preferences are `CURRENT` or `OTHER`. The preview is read-only and returns the workspace dataVersion with its
counts and choices. Confirmation locks and validates that revision and revalidates the request. The transaction
backs up affected data, performs the merge, increments dataVersion exactly once, and invalidates the cache only
after commit. Repeating the original confirmation conflicts instead of repeating adjustments. Rollback restores
both securities, all data, revision, audit state, and the existing cache.

Migration `V9__security_merge_audit.sql` creates a workspace-owned audit table containing the original securities,
transaction legs, prices, properties, assignments and classification states, plus the reviewed request. This is a
recovery snapshot for an operator, not an implemented user-facing Undo feature. The snapshot does not appear in PP XML.

## Verification

The existing focused regression set plus the new merge cases covers preview without mutation, stable surviving
identity, row and cash-value preservation, ratio adjustments, overlapping prices, classification/property choices,
real PP export/reload, audit serialization, rollback and after-commit invalidation, stale/repeated confirmation,
workspace ownership, currency mismatch and unsupported precision. Frontend tests cover candidate selection,
ratio defaults, preview content, conflict choices, cancellation, confirm-only persistence, duplicate submissions,
revision/validation errors, and the direct duplicate-ISIN entry point.

Frontend: 100 tests passed in 13 files. Production build passed with an initial bundle warning (approximately
668 kB versus a 500 kB warning budget, below the 1 MB error budget).

## Files

Backend:
- `src/main/java/name/abuchen/portfolio/headless/SecurityMergeService.java`
- `src/main/java/name/abuchen/portfolio/headless/SecurityMergeController.java`
- `src/main/java/name/abuchen/portfolio/headless/DuplicateSecurityIdentifierException.java`
- `src/main/java/name/abuchen/portfolio/headless/SecurityMetadataService.java`
- `src/main/java/name/abuchen/portfolio/headless/ApiExceptionHandler.java`
- `src/main/resources/db/migration/V9__security_merge_audit.sql`
- `src/test/java/name/abuchen/portfolio/headless/DatabaseSecurityDetailIntegrationTest.java`
- `README.md`, `SECURITY_METADATA_EDITING.md`, `SECURITY_MERGING.md`

Frontend (`portfolio-web/src/app/`):
- `security-merge.component.ts`, `.html`, `.css`, `.spec.ts`
- `security-detail.component.ts`, `.html`, `.spec.ts`
- `portfolio-api.types.ts`, `portfolio-api.service.ts`, `portfolio-api.service.spec.ts`

No upstream PP modules were changed for this feature. No user's securities were merged during development.
