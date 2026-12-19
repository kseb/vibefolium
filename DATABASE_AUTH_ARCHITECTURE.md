# Database and Authentication Architecture

Status: original architecture decision record. The DATABASE-first cutover is now implemented; see
`portfolio-headless/README.md` for the current runtime architecture and commands. Sections describing the former
XML-backed implementation are retained as historical decision context, not current production behavior.

## 1. Executive decision

The web application should move to a PostgreSQL-backed web domain whose aggregate root is a user-owned
`workspace`. Portfolio Performance files should become import/export artifacts, not the live persistence format.
Portfolio Performance (PP) remains the semantic compatibility layer: every PP file is loaded and migrated by
`ClientFactory`, and calculations continue to run on a reconstructed PP `Client`.

The recommended shape is:

```mermaid
flowchart LR
    XML["PP XML / portfolio / zip"] <--> Adapter["PP import/export adapter"]
    Adapter <--> Domain["Workspace domain"]
    Domain <--> DB[(PostgreSQL)]
    DB <--> API["Authorized REST services"]
    API <--> UI["Angular frontend"]
    DB --> Rebuild["Client reconstruction"]
    Rebuild --> Calc["PP snapshots and calculations"]
```

The central transaction design is an `economic_event` with one or more exact `transaction_leg` rows and ordered
`transaction_unit` rows. That preserves the two PP transactions behind a buy/sell or transfer without presenting
them as unrelated events.

Use PostgreSQL, Flyway, jOOQ, Spring Security sessions, UUID primary keys, PP-compatible scaled integers for PP
financial primitives, and `NUMERIC` only where PP itself uses `BigDecimal`. Do not permanently dual-write XML and
the database.

## 2. Repository evidence and current architecture

This proposal is based on the current `portfolio-headless`, `portfolio-web`, and
`name.abuchen.portfolio` implementations.

### 2.1 Current document and `Client` lifecycle

`PortfolioDocumentService` scans one configured data directory for `.xml`, `.portfolio`, and `.zip` files. A
`DocumentEntry` is held in a process-local `ConcurrentHashMap` and lazily loads one mutable `Client` through
`ClientFactory.load`. Its public document ID is SHA-256 of the file name, so renaming a file changes its identity.

Operations that mutate a document use the per-`DocumentEntry` monitor through `withClientLock`. Changes mutate the
in-memory `Client` immediately and set an in-memory dirty flag. They are not durable until the explicit save API is
called. Save writes a temporary PP file through `ClientFactory.save`, reloads it for a basic count validation,
creates a `.bak`, and replaces the source. It rejects an external file change by comparing modification time and
size. Reload replaces the whole `Client`, and dirty changes require explicit discard confirmation.

This gives safe single-process file replacement but not database transactions, durable uncommitted changes,
multi-instance coordination, user ownership, or row-level concurrency.

### 2.2 Current DTO boundary and APIs

`ApiDtos` already prevents direct JSON serialization of PP model objects. The current API exposes explicit DTOs for:

- document state, client counts, accounts, portfolios, securities, holdings, overview, and performance;
- paged normalized transaction events and security transactions;
- taxonomies, classifications, assignments/contributions;
- quote configuration, phase results, and update summaries;
- CSV preview/mapping, profiles, batches, normalized items, transfer candidates, and confirmation results.

This boundary should remain. DTOs should be backed by database query models or reconstructed PP calculations, not
by exposing persistence records or PP objects.

### 2.3 Current stable IDs

| Concept | Current ID | Consequence |
|---|---|---|
| Document | SHA-256 of file name | Stable only while the file name is unchanged |
| Account, portfolio, security, transaction | PP UUID string | Appropriate import identity; constructors normally generate UUIDs |
| Taxonomy, classification | PP string ID | Usually UUID-like, but PP also has special IDs such as `$unassigned$` |
| Security price | Security plus date; no object UUID | Natural uniqueness currently comes from the time series |
| CSV session, batch, profile | Random UUID string | Session/batch are temporary; profile is persisted |
| Batch item | Session ID plus item index | Preview identity only, not durable domain identity |

Database workspace UUIDs must replace filename hashes as authoritative IDs. Existing PP UUIDs should be retained as
import aliases and, when valid UUIDs, reused as database IDs where this creates no collision.

### 2.4 Current CSV import behavior

`CsvImportService` stores uploaded normalized UTF-8 CSV files and parser state in process memory for 45 minutes. It
uses PP's `CSVImporter`, `CSVExtractor`, validation actions, duplicate detection, and `InsertAction`. Confirmation
mutates the live `Client`, then marks the document dirty. Batch import composes multiple sessions, normalizes account
transactions, detects likely transfers, and creates `AccountTransferEntry` instances for confirmed pairs.

Batch confirmation is serialized in one JVM, but it is not all-or-nothing: item application catches failures and
continues, and already inserted PP objects remain in memory. A database transaction will permit an explicit atomic
mode and durable item-level audit.

CSV profiles are versioned application configuration in
`<portfolio.data-directory>/config/csv-import-profiles.json`. They are document-scoped, use opaque UUIDs, preserve
header/occurrence mappings, and target PP account/portfolio UUIDs. Writes use a temporary file and atomic move where
available.

### 2.5 Current quote persistence

`QuoteUpdateService` invokes PP quote feeds, applies historical `SecurityPrice` values and `LatestSecurityPrice`
directly to `Security`, updates feed metadata in `SecurityProperty`, and marks the document dirty. The current
headless compatibility rule substitutes Yahoo Finance when the configured historical PP provider is encountered.
Prices become durable only after explicit document save.

### 2.6 Current taxonomies and transactions

Taxonomies are trees of `Classification` objects. Nodes have IDs, parent/children order, weights scaled by 100,
rank, color, description, and arbitrary data. `Classification.Assignment` points to an `InvestmentVehicle` (in the
current model, principally `Account` or `Security`) and has weight, rank, and arbitrary data.

PP stores exact transactions on their owners:

- `BuySellEntry`: one `PortfolioTransaction` and one `AccountTransaction`, linked by one `CrossEntry`;
- `AccountTransferEntry`: `TRANSFER_OUT` and `TRANSFER_IN` account transactions;
- `PortfolioTransferEntry`: `TRANSFER_OUT` and `TRANSFER_IN` portfolio transactions;
- standalone account or portfolio transactions: one transaction without a cross entry.

Every transaction has its own UUID, date/time, currency, scaled amount, optional security, shares, note, source,
updated timestamp, and ordered units. Units are `GROSS_VALUE`, `FEE`, or `TAX` and can carry amount, forex amount,
and exact `BigDecimal` exchange rate. `Client.getAllTransactions()` deliberately de-duplicates cross entries for
display by selecting one representative leg. The database must preserve both storage legs even when the API shows
one event.

### 2.7 `ClientFactory` compatibility behavior

`ClientFactory` recognizes XML, compressed XML/protobuf, protobuf, and encrypted PP files. XML loading applies
`upgradeModel`; the current `Client` file version is 70. The migrations include UUID fixes, transaction/unit
migrations, taxonomy/settings changes, feed changes, and dashboard/configuration changes. Save format is governed by
the client's `SaveFlag`s.

Unknown protobuf `Any` extensions are retained in `Client.extensions`. Arbitrary future XML fields are not exposed
as a general opaque tree. A newer-than-supported PP file is rejected. Therefore the adapter must always use a current
upstream `ClientFactory`, but original artifacts are still needed for audit/recovery.

## 3. Database choice

### PostgreSQL

PostgreSQL is the production recommendation.

- Transactions, foreign keys, checks, partial indexes, and row locking fit the linked-event model.
- Native UUID, precise `NUMERIC`, and JSONB cover stable identity, exchange rates, and typed auxiliary metadata.
- Flyway migrations and PostgreSQL backup/restore are mature.
- Concurrency behavior matches a multi-user server rather than an embedded file database.
- Testcontainers can run the real database engine in integration tests.

### H2

H2 is acceptable only for narrow unit tests or an optional zero-setup developer demo. It should not be the default
persistence integration-test database: PostgreSQL UUID, JSONB, locking, index, constraint, and SQL behavior differ
enough to create false confidence. Prefer Testcontainers PostgreSQL for repository and transaction tests.

### Concrete recommendation

Use PostgreSQL in production and normal development. Use Testcontainers PostgreSQL in integration tests. If H2 is
retained at all, restrict it to tests that do not claim SQL or migration compatibility.

## 4. Web domain boundaries

The database should not mirror the Java object graph. It should contain stable server concepts:

- a user owns workspaces;
- a workspace contains accounts, investment portfolios, securities, prices, classifications, and economic events;
- exact PP transactions are legs of an event;
- fees, taxes, and forex gross values are ordered transaction units;
- imports and quote runs are auditable workflows;
- XML artifacts and auxiliary metadata support compatibility and recovery.

Balances, holdings, current values, IRR, and TTWROR are derived, not authoritative tables. They can be cached but
must be reproducible from transactions, prices, and configuration.

```mermaid
erDiagram
    USERS ||--o{ WORKSPACES : owns
    WORKSPACES ||--o{ ACCOUNTS : contains
    WORKSPACES ||--o{ INVESTMENT_PORTFOLIOS : contains
    ACCOUNTS ||--o{ INVESTMENT_PORTFOLIOS : "reference account"
    WORKSPACES ||--o{ SECURITIES : contains
    SECURITIES ||--o{ SECURITY_PRICES : has
    WORKSPACES ||--o{ ECONOMIC_EVENTS : records
    ECONOMIC_EVENTS ||--|{ TRANSACTION_LEGS : groups
    TRANSACTION_LEGS ||--o{ TRANSACTION_UNITS : has
    ACCOUNTS ||--o{ TRANSACTION_LEGS : owns
    INVESTMENT_PORTFOLIOS ||--o{ TRANSACTION_LEGS : owns
    SECURITIES ||--o{ TRANSACTION_LEGS : references
    WORKSPACES ||--o{ TAXONOMIES : has
    TAXONOMIES ||--|{ CLASSIFICATIONS : contains
    CLASSIFICATIONS ||--o{ CLASSIFICATION_ASSIGNMENTS : assigns
    USERS ||--o{ CSV_IMPORT_PROFILES : owns
    WORKSPACES ||--o{ CSV_IMPORT_PROFILES : scopes
    WORKSPACES ||--o{ IMPORT_BATCHES : audits
```

## 5. Transaction model

### 5.1 Design A: one event with typed legs and units

`economic_event` is the API/domain identity and atomic boundary. `transaction_leg` preserves every PP transaction,
including its PP UUID, owner, PP type, exact amount/shares, and per-leg metadata. `transaction_unit` preserves every
ordered fee/tax/gross-value unit.

The normalized event type set covers `BUY`, `SELL`, `DIVIDEND`, `DEPOSIT`, `WITHDRAWAL`, `INTEREST`,
`INTEREST_CHARGE`, `FEES`, `FEES_REFUND`, `TAXES`, `TAX_REFUND`, `DELIVERY_INBOUND`, `DELIVERY_OUTBOUND`,
`ACCOUNT_TRANSFER`, and `PORTFOLIO_TRANSFER`. The exact PP enum remains on each leg; this avoids losing the
`DIVIDENDS` naming or collapsing transfer directions during export.

Examples:

| Event | Legs |
|---|---|
| Deposit | one account leg `DEPOSIT` |
| Dividend | one account leg `DIVIDENDS`, optional security, fee/tax/gross units |
| Buy | account leg `BUY` + portfolio leg `BUY`, roles `CASH` and `SECURITY` |
| Account transfer | account `TRANSFER_OUT` + account `TRANSFER_IN`, roles `SOURCE` and `DESTINATION` |
| Portfolio transfer | portfolio `TRANSFER_OUT` + portfolio `TRANSFER_IN` |
| Delivery | one portfolio `DELIVERY_INBOUND` or `DELIVERY_OUTBOUND` leg |

Advantages: economic operations cannot accidentally separate; API queries are straightforward; one database
transaction owns the invariant; exact PP legs remain available for reconstruction. The cost is a polymorphic owner
constraint and event-type-specific validation.

### 5.2 Design B: separate account and portfolio transaction tables plus linkage

This closely resembles PP: `account_transaction` and `portfolio_transaction` have a nullable `cross_entry_id`, and a
cross-entry table indicates buy/sell or transfer. It makes direct reconstruction obvious, but reporting requires
unions, generic units need two parent relations, and a single economic event has no natural API/audit/version entity.
JPA inheritance would add further complexity without solving database invariants.

### 5.3 Recommendation

Choose Design A. It is web-oriented without losing the original PP representation. Keep exact leg types rather than
deriving them on export. Validate event shapes in both database constraints where possible and a single domain
validator:

- `BUY`/`SELL`: exactly one account and one portfolio leg, same security, compatible amount/currency, matching PP
  types;
- `ACCOUNT_TRANSFER`: exactly two account legs with `SOURCE`/`DESTINATION` and OUT/IN types;
- `PORTFOLIO_TRANSFER`: exactly two portfolio legs with `SOURCE`/`DESTINATION`, same security and shares;
- standalone events: exactly one leg of the allowed owner/type;
- a leg belongs to exactly one event and exactly one owner;
- unit currencies and forex/exchange-rate combinations obey `Transaction.Unit` rules.

The exact per-leg date, note, source, amount, and UUID are authoritative for roundtrip. Normalized event fields are
query aids and must be validated against the legs.

## 6. Numeric precision

PP's persisted primitives are already scaled integers. Preserve them directly:

| Value | PP representation | Database representation | API mapping |
|---|---|---|---|
| Money | `long`, `Values.Money.precision() = 2` | `BIGINT amount_minor` + currency | `BigDecimal.valueOf(value, 2)` |
| Shares | `long`, precision 8 | `BIGINT shares_scaled` | `BigDecimal.valueOf(value, 8)` |
| Security price/quote | `long`, precision 8 | `BIGINT price_scaled` | `BigDecimal.valueOf(value, 8)` |
| Classification weight | `int`, precision 2 | `INTEGER weight_scaled` | divide by 10²; 100% = 10,000 |
| Exchange rate | `BigDecimal` | `NUMERIC(38,18)` | exact `BigDecimal` with trailing-zero differences ignored |
| Persisted percentage, if needed | not a universal fixed PP primitive | `NUMERIC(38,18)` | exact decimal |

Scaled integers are preferred for PP-native values because they are lossless, compact, and cannot acquire a scale
that PP cannot represent. `NUMERIC` is preferred for exchange rates and future web-native ratios. Never use SQL
`REAL`, `FLOAT`, or `DOUBLE PRECISION` for financial persistence. Validate arithmetic overflow before converting a
database value to PP `long`/`int`.

## 7. Identity strategy

- Use application-generated UUIDs as primary keys. UUIDv7 is preferred for new web records because it is opaque,
  sortable, and safe to generate outside the database. UUIDv4 remains acceptable if the chosen Java UUID library
  does not yet provide v7 reliably.
- Do not expose generated numeric sequence IDs. Numeric surrogate keys would be smaller but create ID translation
  during offline import and are easier to enumerate accidentally.
- Each PP-origin entity also has nullable `pp_external_id TEXT`; artifact and batch records retain provenance. Always generate an
  independent database UUID: the same PP file can legitimately be imported into two users' workspaces, so a PP UUID
  is unique only within a workspace. Retain the exact PP string as a workspace-scoped import/export identity.
- For a new database entity, initialize its `pp_external_id` once with the database UUID text. Copying/importing a
  workspace preserves PP external IDs but creates new database IDs.
- Classifications keep database UUID identity and their exact PP string ID separately because PP has special IDs.
  Synthetic `$unassigned$` is an API calculation node, not a stored classification row.
- Security prices use a UUID primary key for audit/API evolution plus unique `(security_id, price_date, price_kind)`.
- A new workspace UUID replaces the filename hash. Store `legacy_document_id` temporarily for route migration. API
  routes ultimately expose database UUIDs; a time-boxed compatibility resolver can translate old PP UUID route IDs
  within the already authorized workspace. CSV profile targets are translated during workspace import.

There is a concrete reconstruction constraint: PP's constructors that accept UUIDs for accounts, portfolios,
securities, and transactions are package-private. A future export/calculation adapter therefore needs one small,
supported PP-core reconstruction factory that can create these objects with explicit UUIDs and link cross entries.
Do not use reflection, do not mutate XStream fields, and do not write XML manually.

## 8. Proposed relational schema

The following is conceptual DDL, not a migration. Every mutable table also has `created_at`, `updated_at` where useful.

### 8.1 Users and ownership

#### `users`

- PK: `id UUID`
- Important columns: `email_normalized`, `email_display`, `password_hash`, `display_name`, `enabled`,
  `credentials_changed_at`, `last_login_at`
- Unique: `email_normalized`
- Indexes: enabled users by normalized email
- Version: `version BIGINT NOT NULL`

#### `workspaces`

- PK: `id UUID`
- Important columns: `owner_user_id`, `name`, `base_currency`, `storage_mode` (`DATABASE`, transitional
  `XML_LEGACY`), `legacy_document_id`, `source_file_version`, `domain_schema_version`, `data_version`
- FK: `owner_user_id -> users.id`
- Unique: `(owner_user_id, lower(name))`; nullable unique `legacy_document_id`
- Indexes: `(owner_user_id, updated_at)`
- Version: `version BIGINT`; increment `data_version` once per committed financial/configuration mutation

Future sharing can add `workspace_members(workspace_id, user_id, role)` without changing ownership or domain IDs.
Do not implement sharing in the first version.

### 8.2 Accounts, portfolios, and securities

#### `accounts`

- PK: `id UUID`
- Columns: `workspace_id`, `pp_external_id`, `name`, `currency_code`, `note`, `retired`, `pp_updated_at`, `rank`
- FK: `workspace_id -> workspaces.id ON DELETE CASCADE`
- Unique: `(workspace_id, pp_external_id)` when non-null
- Indexes: `(workspace_id, retired, rank)`
- Version: `version BIGINT`

#### `investment_portfolios`

- PK: `id UUID`
- Columns: `workspace_id`, `pp_external_id`, `name`, `note`, `retired`, `reference_account_id`, `pp_updated_at`,
  `rank`
- FKs: workspace; reference account; enforce the reference account belongs to the same workspace in service logic
  or a composite FK
- Unique/index/version: analogous to accounts

#### `securities`

- PK: `id UUID`
- Columns: workspace, PP external ID, `online_id`, name, currency, target currency, note, ISIN, WKN, ticker,
  calendar, type, retired, historical/latest feed IDs and URLs, industry classification, PP updated timestamp, rank
- FK: workspace
- Unique: `(workspace_id, pp_external_id)` when non-null; do not globally require ISIN/ticker uniqueness
- Indexes: workspace/name, workspace/ISIN, workspace/ticker, active quote-provider candidates
- Version: `version BIGINT`

#### `security_properties`

- PK: `id UUID`
- Columns: `security_id`, `property_type`, `property_name`, `property_value`, `rank`
- FK: security
- Unique: `(security_id, property_type, property_name)`
- Index: security

#### `security_events`

- PK: `id UUID`
- Columns: security, PP event type, date, details, source, subtype payload JSONB for known specialized event fields,
  rank
- FK/index: security/date
- Version: `version BIGINT`

#### `security_prices`

- PK: `id UUID`
- Columns: security, `price_date`, `price_kind` (`HISTORICAL`, `LATEST`), `price_scaled BIGINT`, optional
  `high_scaled`, `low_scaled`, `volume`, `provider_id`, `provider_observation_key`, `observed_at`
- FK: security
- Unique: `(security_id, price_date, price_kind)`
- Indexes: `(security_id, price_date DESC)` and provider observation key when present
- Version: `version BIGINT`

Historical and latest prices remain distinguishable because PP stores them separately. A later normalization can
merge them only if roundtrip tests prove it safe.

### 8.3 Economic events and exact PP legs

#### `economic_events`

- PK: `id UUID`
- Columns: workspace, normalized `event_type`, `occurred_at`, optional security, `source`, `note`,
  `import_batch_id`, `external_source_key`, `event_metadata JSONB`
- FKs: workspace, security, import batch
- Unique: optional `(workspace_id, external_source_key)` when an importer supplies a reliable idempotency key
- Indexes: workspace/date/type, workspace/security/date
- Version: `version BIGINT`

#### `transaction_legs`

- PK: `id UUID`
- Columns: workspace, event, `pp_external_id`, `leg_role`, `owner_kind`, nullable `account_id`, nullable
  `investment_portfolio_id`, `pp_transaction_kind` (`ACCOUNT`/`PORTFOLIO`), exact `pp_transaction_type`,
  `date_time`, currency, `amount_minor BIGINT`, optional security, `shares_scaled BIGINT`, `ex_date_time`, note,
  source, PP updated timestamp, rank
- FKs: workspace, event, account, investment portfolio, security
- Checks: exactly one owner FK; owner kind matches FK; account transaction has no portfolio owner; portfolio
  transaction has no account owner; shares are zero where PP semantics require it
- Unique: `(workspace_id, pp_external_id)` when non-null; `(event_id, leg_role)`
- Indexes: event/rank, account/date, portfolio/date, security/date
- Version: `version BIGINT`

#### `transaction_units`

- PK: `id UUID`
- Columns: leg, rank, type (`GROSS_VALUE`, `FEE`, `TAX`), amount currency and minor units, nullable forex currency
  and minor units, nullable `exchange_rate NUMERIC(38,18)`
- FK: leg
- Unique: `(transaction_leg_id, rank)`; do not make unit type unique because PP permits a list
- Checks: forex amount and exchange rate are both null or both present; `GROSS_VALUE` requires forex/rate as PP does
- Index: leg/type

There are no separate financial `taxes` or `fees` tables: they are exact typed components of a transaction leg.
Tax reporting views can project `transaction_units` without weakening roundtrip fidelity.

### 8.4 Taxonomies and classifications

#### `taxonomies`

- PK: `id UUID`
- Columns: workspace, PP external ID, name, source, `dimensions JSONB`, rank
- FK/unique/index: workspace; unique PP ID per workspace; workspace/rank
- Version: `version BIGINT`

#### `classifications`

- PK: `id UUID`
- Columns: taxonomy, exact PP string ID, parent classification, name, description, color, `weight_scaled INTEGER`,
  rank, `classification_data JSONB`, `is_root`
- FKs: taxonomy and self-parent
- Unique: `(taxonomy_id, pp_external_id)` and `(parent_id, rank)` where practical
- Indexes: taxonomy/parent/rank
- Version: `version BIGINT`

#### `classification_assignments`

- PK: `id UUID`
- Columns: classification, nullable account, nullable security, `vehicle_kind`, `weight_scaled INTEGER`, rank,
  `assignment_data JSONB`
- FKs: classification, account, security
- Check: exactly one vehicle FK and kind matches it
- Unique: `(classification_id, vehicle_kind, account/security identity)`
- Indexes: classification/rank, account, security
- Version: `version BIGINT`

### 8.5 Attributes and auxiliary PP configuration

#### `attribute_definitions`

- PK: `id UUID`; columns: workspace, exact PP ID, name, label, source, target class, converter class, type name,
  note, rank, properties JSONB
- FK: workspace; unique: `(workspace_id, pp_external_id)`; indexes: workspace/target class/rank
- Version: `version BIGINT`

#### `attribute_values`

- PK: `id UUID`; columns: workspace, definition, target kind, nullable account/portfolio/security/plan FK,
  `value_type`, normalized `value_json JSONB`, optional binary artifact reference
- FKs: workspace, definition and the selected target; check: exactly one target and matching target kind
- Unique: definition/target; indexes: workspace/target and definition
- Version: `version BIGINT`

Known scalar/date/boolean/amount/share/quote/bookmark/limit-price values get typed adapter codecs. Images belong in a
bounded binary artifact store, not inline unbounded JSON. Unknown converter values are auxiliary and make a fully
lossless export conditional.

#### `watchlists`

- PK: `id UUID`; columns: workspace, name, rank
- FK: workspace; unique: `(workspace_id, rank)`; index: workspace/name
- Version: `version BIGINT`

#### `watchlist_securities`

- PK: `id UUID`; columns: watchlist, security, rank
- FKs: watchlist/security; unique: `(watchlist_id, security_id)` and `(watchlist_id, rank)`
- Indexes: watchlist/rank and security; no independent version (the watchlist version is the aggregate guard)

#### `investment_plans`

- PK: `id UUID`; columns: workspace, PP external ID if introduced upstream, name, note, type, security, account,
  portfolio, auto-generate, start date, interval, amount/fee/tax scaled values, rank, attributes payload
- FKs: workspace/security/account/portfolio; unique PP ID per workspace when present
- Checks: owner/security combination matches plan type; indexes: workspace/rank and each referenced target
- Version: `version BIGINT`

#### `investment_plan_transactions`

- PK: `id UUID`; columns: plan, transaction leg, rank
- FKs: plan/leg; unique: `(plan_id, transaction_leg_id)` and `(plan_id, rank)`
- Indexes: plan/rank and leg; no independent version (plan/event versions guard changes)

#### `dashboards`

- PK: `id UUID`; columns: workspace, exact PP dashboard ID, name, rank, configuration JSONB, columns/widgets JSONB,
  payload version
- FK: workspace; unique: `(workspace_id, pp_external_id)` and `(workspace_id, rank)`; index: workspace/rank
- Version: `version BIGINT`

#### `workspace_configuration`

- PK: `id UUID`; columns: workspace, namespace, configuration key, rank, payload version, `value_json JSONB`
- FK: workspace; unique: `(workspace_id, namespace, configuration_key)`; index: workspace/namespace/rank
- Version: `version BIGINT`

#### `workspace_extensions`

- PK: `id UUID`; columns: workspace, rank, protobuf type URL, protobuf bytes/binary-artifact reference, adapter version
- FK: workspace; unique: `(workspace_id, rank)`; index: workspace/type URL
- Version: `version BIGINT`

These compatibility tables are not required for the first read API cutover, but the import report must disclose any
area not yet mapped.

### 8.6 Import profiles and audit

#### `csv_import_profiles`

- PK: `id UUID`
- Columns: owner user, workspace, name, import type, skip rows, delimiter, target account/portfolio, expected column
  count, filename pattern, parser settings JSONB
- FKs: user/workspace/account/portfolio
- Unique: `(user_id, workspace_id, lower(name))`
- Indexes: user/workspace, target account, target portfolio
- Version: `version BIGINT`

Profiles are user-owned and workspace-scoped because their target IDs are workspace data. A later reusable template
can split parser mapping from workspace targets; do not silently retarget a profile across workspaces.

#### `csv_import_profile_columns`

- PK: `id UUID`; columns: profile, rank, exact header, occurrence, target field, decimal separator
- FK: profile; unique: profile/header/occurrence, profile/target field, and profile/rank; index: profile/rank
- No independent version; the profile version guards the aggregate

#### `csv_import_profile_type_mappings`

- PK: `id UUID`; columns: profile column, target type, CSV value, rank
- FK: profile column; unique: `(profile_column_id, target_type)` and `(profile_column_id, rank)`
- Index: profile column/rank; no independent version

#### `import_batches`

- PK: `id UUID`; columns: workspace, initiating user, kind, status, timestamps, committed workspace version, summary
  counts, bounded error summary
- FKs: workspace/user; unique: optional client idempotency key per workspace
- Indexes: workspace/time/status and user/time; `version BIGINT` guards workflow transitions

#### `import_files`

- PK: `id UUID`; columns: batch, sanitized original name, checksum, byte size, parser/profile snapshot JSONB, target
  account/portfolio, temporary artifact reference, retention deadline, rank
- FKs: batch/account/portfolio; unique: `(batch_id, rank)` and optional `(batch_id, checksum)` policy
- Indexes: batch/rank, checksum, retention deadline; `version BIGINT` while preview configuration is mutable

#### `import_items`

- PK: `id UUID`; columns: file, original source row, item rank, normalized candidate JSONB, status/decision,
  resulting event ID, messages JSONB
- FKs: file/event; unique: `(file_id, item_rank)`; do not assume source row is unique
- Indexes: file/source row, status, resulting event; no independent version after batch commit

Uploaded raw CSV retention should be short and policy-controlled. Audit metadata can remain longer without storing
bank files indefinitely.

### 8.7 Quote audit and XML artifacts

#### `quote_update_runs`, `quote_update_items`

`quote_update_runs` has UUID PK; workspace/user FKs; start/end, status, counts and requested scope columns; optional
unique idempotency key per workspace; workspace/time/status and user/time indexes; and `version BIGINT` while running.

`quote_update_items` has UUID PK; run/security and previous/new price FKs; configured/effective provider,
historical/latest phase status, safe reason code, bounded technical detail and rank columns; unique `(run_id,
security_id)`; run/rank and security/time indexes; no independent version after run completion.

Provider credentials or cookies never belong in these tables.

#### `xml_artifacts`

- PK UUID; workspace, type (`ORIGINAL_IMPORT`, `EXPORT`, `BACKUP`), object-store key or bounded binary reference,
  original sanitized filename, SHA-256, byte size, PP file version, format flags, encrypted flag, created by/at,
  adapter version, semantic validation status
- Unique: workspace/hash/type where useful
- Index: workspace/time
- FKs: workspace/creating user; `version BIGINT` for validation/retention state transitions
- No absolute server path is exposed through the API

#### `unsupported_payloads`

- PK UUID; workspace, optional owning domain entity, namespace, payload version, JSONB or binary artifact reference,
  roundtrip policy (`REHYDRATABLE`, `AUDIT_ONLY`, `BLOCKS_LOSSLESS_EXPORT`)
- FKs: workspace and a typed owning-entity reference resolved by adapter rules
- Unique: workspace/owner/namespace/rank; indexes: workspace/namespace and owner
- Version: `version BIGINT`

## 9. PP import mapping and compatibility matrix

Import flow:

```text
uploaded artifact
  -> ClientFactory.load(file, password, progress)
  -> current migrated Client
  -> semantic validator and import report
  -> one database transaction through PP-to-domain adapter
  -> retained original artifact and checksum
```

| PP class/concept | Database concept | Status | Notes and risks |
|---|---|---|---|
| `Client` | `workspaces` plus configuration/extension tables | MAPPABLE WITH ADAPTER | Base currency and financial lists are direct; desktop configuration is separate |
| `Account` | `accounts`, attributes | LOSSLESSLY MAPPABLE | Preserve UUID, currency, note, retired, order, timestamps |
| `Portfolio` | `investment_portfolios`, attributes | LOSSLESSLY MAPPABLE | Preserve reference account and order |
| `Security` | `securities`, properties, events, attributes | MAPPABLE WITH ADAPTER | Feed URLs/properties/events and latest quote require child tables |
| `SecurityPrice`/`LatestSecurityPrice` | `security_prices` | LOSSLESSLY MAPPABLE | Preserve historical/latest distinction and 8-digit scaled values |
| `AccountTransaction` | event + account leg + units | MAPPABLE WITH ADAPTER | Preserve exact PP type, UUID, ex-date, units and owner |
| `PortfolioTransaction` | event + portfolio leg + units | MAPPABLE WITH ADAPTER | Preserve shares and delivery/transfer semantics |
| `BuySellEntry` | BUY/SELL event with cash/security legs | MAPPABLE WITH ADAPTER | Both leg UUIDs and all units must survive |
| `AccountTransferEntry` | ACCOUNT_TRANSFER event with source/destination legs | MAPPABLE WITH ADAPTER | Must remain one transfer even if dates/amounts later diverge |
| `PortfolioTransferEntry` | PORTFOLIO_TRANSFER event with two portfolio legs | MAPPABLE WITH ADAPTER | Preserve same security, shares, leg UUIDs |
| `CrossEntry` | event type plus leg roles | MAPPABLE WITH ADAPTER | Reconstructed, never serialized as an arbitrary class name |
| `Transaction.Unit` | `transaction_units` | LOSSLESSLY MAPPABLE | Preserve list order, forex and exact rate |
| `Taxonomy` | `taxonomies` | LOSSLESSLY MAPPABLE | Dimensions use versioned JSONB |
| `Classification` | `classifications` | MAPPABLE WITH ADAPTER | Tree order, data map, special IDs, colors, weights |
| `Classification.Assignment` | `classification_assignments` | MAPPABLE WITH ADAPTER | Typed vehicle FK plus data JSONB |
| Notes and sources | columns on owning records | LOSSLESSLY MAPPABLE | Do not normalize or concatenate |
| Attribute definitions/values | attribute tables | NEEDS AUXILIARY/JSON STORAGE | Known converter codecs; unknown types may block lossless export |
| Security events/properties | child tables | MAPPABLE WITH ADAPTER | Specialized dividend event fields need typed/versioned payload |
| Watchlists | watchlist tables | LOSSLESSLY MAPPABLE | Ordered security references |
| Investment plans | plan tables and leg links | MAPPABLE WITH ADAPTER | Generated transaction links and attributes need focused tests |
| Dashboards | versioned configuration JSONB | NEEDS AUXILIARY/JSON STORAGE | Desktop-only, internal configuration shape may evolve |
| Bookmarks/configuration sets/client properties | namespaced workspace configuration | NEEDS AUXILIARY/JSON STORAGE | Preserve order and exact strings/types |
| Protobuf `Any` extensions | `workspace_extensions` bytes | NEEDS AUXILIARY/JSON STORAGE | Rehydratable when current PP still exposes the extension |
| Unknown future XML fields | original artifact only | CURRENTLY UNSUPPORTED | `ClientFactory` does not expose a generic unknown-XML fragment model |
| Deprecated legacy fields migrated by `ClientFactory` | modern mapped model | MAPPABLE WITH ADAPTER | Do not reproduce old migrations in the database adapter |

Every import produces a compatibility report listing mapped counts, auxiliary payloads, warnings, and fields that
would make a later export non-lossless.

## 10. Forward compatibility

Always load through the current upstream `ClientFactory`. It upgrades old PP files to the current `Client`, so the
database adapter only maps one modern model version. Store both `fileVersionAfterRead` and adapter/schema versions.
When PP changes, update the PP dependency first, add adapter support for the new current model, and add a database
migration only when the web domain needs new structure.

This strategy avoids recreating PP's historical migrations. It does not allow an old application to import a file
created by a newer unsupported PP version, and it cannot preserve arbitrary future XML fields that the current loader
rejects or discards. Original-artifact retention is recovery, not a magic merge mechanism.

## 11. PP export

Export flow:

```text
authorized workspace snapshot at data_version N
  -> database-to-PP adapter
  -> reconstructed Client with exact IDs and cross entries
  -> adapter validation
  -> ClientFactory.save/saveAs
  -> ClientFactory.load exported artifact
  -> semantic comparison
  -> downloadable artifact and audit row
```

Never generate PP XML directly. The adapter reconstructs accounts, portfolios/reference accounts, securities,
historical/latest prices, exact transaction legs and units, buy/sell and transfer `CrossEntry`s, taxonomies,
classifications/assignments, and supported attributes/configuration. `ClientFactory` chooses serialization.

Export must use a transactionally consistent database snapshot. If the workspace changes during a long export, the
artifact is explicitly labeled as version N; it is not a mixture of versions. A requested XML export should use PP's
official save path with XML flags. Other PP-compatible formats can be offered later.

The narrow core reconstruction factory identified in section 7 is a prerequisite for preserving UUIDs without
reflection. It should create model objects with explicit IDs and provide supported linkage helpers; it must not add
database knowledge to PP core.

## 12. Roundtrip correctness

Roundtrip tests use real sanitized PP fixtures:

```text
original artifact -> ClientFactory.load -> baseline Client
original artifact -> import adapter -> PostgreSQL
PostgreSQL -> reconstruction adapter -> ClientFactory.save
exported artifact -> ClientFactory.load -> roundtripped Client
baseline semantic projection <-> roundtripped semantic projection
```

Byte equality is neither expected nor useful. Semantic equality includes:

- base currency; ordered account/portfolio/security identities and important metadata;
- account counts and balances at multiple dates;
- holdings by portfolio/security at multiple dates;
- security identifiers, historical/latest prices, events and feed metadata;
- exact transaction-leg counts, UUIDs, PP types, owners, dates, amounts, currencies, shares, notes and sources;
- cross-entry event shape and counterpart identity;
- ordered fee/tax/gross units including forex amount and exchange rate;
- taxonomy tree IDs/order/weights/colors/data and assignment vehicle/weight/rank;
- watchlists, plans, attributes, dashboards/configuration according to their declared support status.

Calculation parity compares the original and roundtripped `Client` using PP code for selected historical and current
dates and periods:

- account snapshots and client total value;
- portfolio holdings and valuations;
- TTWROR and IRR;
- realized/unrealized gains, dividends, fees, and taxes;
- taxonomy classified/unassigned values.

Exact integer primitives must match. For PP calculations returning doubles, compare with documented tight tolerances
and also compare the underlying cash flows/time series to distinguish harmless floating-order differences from data
loss. Include multi-currency, same-day transactions, multiple units of one type, partial assignments, transfers, and
files upgraded from older PP versions.

## 13. Unsupported-data preservation and user safety

Do not store the entire PP file as the primary model. Retain the exact original artifact, checksum, encryption flag,
and import report as an auxiliary recovery artifact. For encrypted input, retain the original encrypted bytes; never
persist the import password.

Use structured tables for understood financial data, versioned JSONB for known but query-irrelevant desktop
configuration, and typed binary payloads for exposed protobuf extensions/images. Mark every payload with whether it
can be rehydrated. If unsupported content cannot be reconstructed, export still may be offered as a best-effort PP
file only after a clear warning; the untouched original remains downloadable.

User recovery has three independent layers:

1. regular PostgreSQL backups with tested point-in-time restore;
2. retained original imports and validated export artifacts;
3. an always-available explicit PP export, with compatibility status shown before download.

## 14. Authentication and authorization

### 14.1 Authentication

Use Spring Security with normalized email/username plus password, server-side `HttpSession`, and form/JSON login
appropriate to the Angular client. Do not introduce JWT without a stateless cross-service or mobile-client need.

- Rotate the session ID on authentication to prevent fixation.
- Cookies: `HttpOnly`, `Secure` outside local development, `SameSite=Lax`, narrow path, sensible idle and absolute
  timeouts.
- Invalidate the server session and cookie on logout and password change.
- Keep CSRF enabled. Angular can send Spring's cookie-backed CSRF token in the expected header for mutating calls.
- Apply login throttling/backoff and avoid account-enumerating error messages.

### 14.2 Password storage

Use `DelegatingPasswordEncoder` with an explicit `{id}` prefix. Prefer Argon2id for new hashes because it is
memory-hard; configure parameters against production hardware for roughly 250–500 ms and a bounded memory cost.
Keep a bcrypt delegate to verify and transparently upgrade older hashes after successful login. If the additional
Argon2 provider cannot be operated reliably in the first deployment, bcrypt cost 12 is an acceptable initial encoded
format, but plaintext, fast hashes, and reversible encryption are never acceptable.

### 14.3 Authorization boundary

Backend authorization is authoritative:

```text
authenticated principal
  -> workspace lookup constrained by owner/access grant
  -> domain operation constrained by workspace_id
  -> child entity lookup constrained by the same workspace_id
```

Never fetch a child globally by UUID and then trust a route workspace ID. Repository methods should require both
workspace and entity ID, or operate in an already authorized workspace scope. Apply the same rule to profiles,
imports, quote runs, original artifacts, and exports. Frontend route guards improve UX only.

The first model is one owner with many workspaces. Preserve room for a future membership table and roles, but do not
implement teams or sharing now.

## 15. Quote updates with database persistence

Quote providers should not require saving PP XML:

```text
authorized workspace/security
  -> construct minimal PP Security snapshot with feed properties
  -> existing PP QuoteFeed/Yahoo infrastructure
  -> validate and normalize SecurityPrice/LatestSecurityPrice
  -> one DB transaction upserts prices/properties and records quote audit
  -> increment workspace data_version and invalidate Client cache after commit
```

Historical feed update policies (`REPLACE`, `REPLACE_IF_SOURCE_CHANGED`, append) must be applied transactionally.
Provider identity metadata remains on `security_properties`/prices. Create only the PP objects needed by the feed;
do not reconstruct and mutate/save a whole `Client` merely to persist one quote. Secrets belong in server secret
management or encrypted per-user credential storage introduced for a concrete provider—not in security metadata,
logs, or quote audit details.

## 16. Reusing PP calculations

### Option A: reconstruct a `Client` from DB on demand

Highest correctness and upstream maintainability. It uses existing `ClientSnapshot`, `PortfolioSnapshot`,
`PerformanceIndex`, IRR, taxonomy, currency conversion, and security-performance code. Reconstruction has a bounded
cost and one adapter to test.

### Option B: keep a mutable cached `Client` synchronized with DB

Read performance is attractive, but every mutation needs two-phase synchronization with the database. Rollback,
multi-instance updates, stale references, and quote/import partial failure make correctness substantially harder.

### Option C: rewrite calculations against SQL/domain objects

Potentially efficient for reporting, but duplicates mature financial semantics and creates permanent divergence from
upstream PP. It is not justified now.

### Recommendation and cache

Choose A with a small local cache keyed by `(workspace_id, data_version)`. On a miss, read a consistent workspace
snapshot and reconstruct one read-only-by-convention `Client`. After any committed mutation, increment
`data_version` and evict that workspace after commit. Never mutate the cached instance for imports or quote updates.
Bound cache size/idle time; do not add distributed caching yet. Concurrent misses may be coalesced per workspace.

## 17. Concurrency and transactions

Database transactions replace the current mutable-dirty/save window. A CSV confirmation can validate all selected
items and either commit every accepted event/profile/audit change together or roll back. If product behavior retains
partial acceptance, each rejected item is an explicit audit result; unexpected exceptions still roll back the whole
confirmation.

Use a simple hybrid strategy:

- `version BIGINT` optimistic locking on mutable rows and workspace;
- require the client workspace version (`If-Match` or request field) for user edits;
- acquire the workspace row `FOR UPDATE` for aggregate mutations such as batch confirmation, XML import replacement,
  and quote-history replacement;
- increment `data_version` exactly once before commit;
- invalidate caches only after commit;
- return HTTP 409 with the current version on a stale write.

This serializes complex writes per workspace while allowing unrelated users/workspaces and read queries to proceed.
Do not use JVM locks as the correctness boundary once PostgreSQL is authoritative.

## 18. Data access and migrations

### Data access

Use jOOQ with generated records and Spring transaction management. The domain has polymorphic owner constraints,
event/leg queries, reporting, JSONB, explicit locking, and PostgreSQL-specific indexes. jOOQ makes SQL and transaction
boundaries visible while retaining type safety. JPA/Hibernate would encourage an object graph mirroring PP, hide
important query behavior, and make event/leg polymorphism and large history collections awkward. Plain JDBC gives
control but adds repetitive mapping and weak compile-time query safety.

Do not mix JPA and jOOQ initially. Small Spring JDBC utilities are acceptable only for infrastructure that jOOQ does
not improve.

### Migrations

Use Flyway. It fits ordered, reviewed SQL migrations, Spring Boot startup validation, and jOOQ code generation from a
known schema. Liquibase is capable but its extra abstraction is not useful when PostgreSQL SQL, constraints, and
indexes are intentional.

Useful PostgreSQL features are UUID, `NUMERIC`, JSONB, partial/compound indexes, check constraints, transactional DDL,
and row locking. Avoid triggers containing domain logic, stored financial calculations, exotic extensions, and
database-generated API semantics.

## 19. XML-to-database migration strategy

Avoid big-bang replacement. Each phase leaves the application runnable:

1. **Database/auth foundation:** users, workspaces, ownership enforcement, Flyway/jOOQ, sessions; existing XML
   workspaces remain operational behind the current services.
2. **Lossless import slice:** import PP through `ClientFactory` into database accounts, portfolios, securities,
   prices, event/legs/units, taxonomies, and artifact/audit records; expose a compatibility report.
3. **DB read APIs:** route existing DTOs for imported database workspaces through database queries; continue PP
   reconstruction for derived values.
4. **Calculation reconstruction:** complete and cache DB-to-`Client`; prove snapshot/performance/taxonomy parity.
5. **Database mutations:** make CSV confirmation transactional and move CSV profiles/history into DB.
6. **Quote persistence:** write provider results directly to price/property tables and audit runs.
7. **Validated PP export:** reconstruct exact IDs/cross entries/configuration, save with `ClientFactory`, reload, and
   semantic-compare before download.
8. **Controlled cutover:** offer migration of each legacy XML workspace to a new DB workspace, show parity results,
   and keep the original artifact downloadable.

### Temporary legacy mode

Support `XML_LEGACY` and `DATABASE` as explicit workspace storage modes during migration, with separate service
implementations behind the same DTO/API facade. Do not dual-write one workspace to XML and DB: failure ordering,
identity translation, and calculation drift would create a second distributed transaction problem. New features
should target DB mode; legacy mode is frozen except critical fixes. Remove it after controlled migration and a
published support window.

## 20. Security review

- **CSRF/session fixation:** Spring Security defaults plus explicit CSRF integration, session rotation, secure cookie
  flags, logout invalidation.
- **IDOR/tenant leakage:** every query constrained by authorized workspace; negative cross-user integration tests;
  avoid existence-revealing differences between 403/404 where appropriate.
- **Uploads:** bounded streaming size, sanitized names, content/format validation, temporary isolation, expiry,
  checksum, malware scanning hook, and no user-controlled server paths.
- **XML:** continue using the allowlisted PP `ClientFactory` XStream configuration; update dependencies promptly;
  never switch to a generic permissive XML deserializer. Bound decompressed size/entry count to address zip bombs.
- **CSV:** retain UTF-8/BOM and parser limits; protect against formula injection only when exporting CSV; never log
  row contents by default.
- **Quote providers:** outbound timeouts, response limits, rate limits, SSRF-safe provider configuration, no arbitrary
  URL provider for untrusted users, secrets redaction.
- **Exports/artifacts:** authorize every download, use non-guessable short-lived URLs if object storage is used,
  preserve audit, and set safe content disposition.
- **Sensitive logs:** log workspace/user/event IDs and safe reason codes, not passwords, session IDs, full holdings,
  bank CSV rows, access tokens, or absolute private paths.
- **Database:** least-privilege application role, TLS, encrypted backups, secret rotation, tested restores.

## 21. Ranked risks and mitigations

1. **Transaction/cross-entry roundtrip fidelity — critical.** Mitigate with event+exact-leg storage, a reconstruction
   factory, shape validators, and extensive semantic fixtures before any write cutover.
2. **Hidden PP fields and desktop configuration — high.** Mitigate with the mapping report, typed auxiliary storage,
   original artifact retention, and explicit lossless-export status.
3. **UUID-preserving reconstruction — high.** Package-private PP constructors currently block a clean external
   adapter. Add one narrow core factory later; never use reflection/manual XML.
4. **Future PP model evolution — high.** Always load through current `ClientFactory`, version adapters, and update
   upstream before accepting newer files.
5. **Calculation parity — high.** Reconstruct PP `Client`, compare cash flows and selected performance periods, and
   avoid rewriting calculations.
6. **Authorization/data isolation — high.** Workspace-constrained repositories, method authorization, and adversarial
   cross-user tests are mandatory.
7. **Taxonomy/custom attribute fidelity — medium/high.** Preserve exact IDs/order/data with JSONB codecs and fixtures.
8. **Concurrent writes/cache staleness — medium.** Workspace row locking, optimistic versions, after-commit eviction.
9. **Temporary dual-mode complexity — medium.** Explicit storage modes and no dual writes; time-box legacy support.
10. **Operational PostgreSQL/auth burden — medium.** Managed PostgreSQL where possible, Flyway, backups, monitoring,
    password/session operational runbooks.

## 22. Final recommendations

### A. Recommended database

PostgreSQL is the production and normal development database. Use Testcontainers PostgreSQL for integration tests;
H2 is optional only for non-compatibility unit tests.

### B. Recommended data-access layer

jOOQ plus Spring transaction management, generated from a Flyway-managed schema. It provides the required SQL and
constraint control without forcing the PP object graph into ORM entities.

### C. Recommended authentication design

Spring Security with email/password, `DelegatingPasswordEncoder` preferring Argon2id, server-side sessions, secure
cookies, CSRF protection, authoritative workspace-scoped backend authorization, and no JWT.

### D. Recommended PP calculation reuse strategy

Reconstruct a read-only PP `Client` from a consistent DB snapshot and cache it locally by workspace `data_version`.
Invalidate after committed writes. Do not synchronize a mutable cached client and do not rewrite PP calculations.

### E. Recommended XML import/export strategy

Always import with the current `ClientFactory`, map the migrated modern `Client`, retain the original artifact, and
export by reconstructing a `Client` and calling `ClientFactory.save/saveAs`. Reload and semantically validate every
export; never write or patch XML manually.

### F. Proposed relational schema

Use user-owned workspaces; accounts/portfolios/securities/prices; economic events with exact legs and ordered units;
taxonomy/classification/assignment tables; typed attributes plus versioned auxiliary metadata; database-scoped CSV
profiles/import audit; quote audit; and original/export artifact records. UUIDs are primary identities and PP IDs are
preserved import aliases.

### G. Lossless-roundtrip risks

The principal risks are exact cross-entry reconstruction, package-private UUID constructors, multiple transaction
units/forex semantics, specialized attributes/configuration, and future fields not exposed by `ClientFactory`.
Financial core data is representable; complete desktop-configuration roundtrip must remain a measured capability,
not an assumption.

### H. Incremental migration plan

Introduce auth/database foundations, add import and compatibility reporting, cut read APIs to DB workspaces, prove
reconstructed calculations, then move CSV/quotes, add validated export, and finally migrate legacy workspaces. Keep
explicit legacy XML mode temporarily but never dual-write.

### I. First implementation step

Create one isolated database/auth foundation slice: add PostgreSQL/Testcontainers configuration, the first Flyway
migration containing only `users` and `workspaces`, jOOQ generation for those tables, Spring Security session login,
and integration tests proving that User A cannot list or resolve User B's workspace; keep every existing XML-backed
portfolio endpoint and behavior unchanged behind the current legacy service.
