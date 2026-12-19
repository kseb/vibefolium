# Portfolio Headless Guidelines

These instructions supplement the repository-level `AGENTS.md` and apply to all work under `portfolio-headless/`.

## Portfolio Performance Core Is the Domain Engine

The upstream `name.abuchen.portfolio` bundle must remain the authoritative implementation for portfolio domain semantics and calculations. PostgreSQL is the system of record for the web application, but database rows must be reconstructed into the original Portfolio Performance model before domain behavior is evaluated.

Reuse the Portfolio Performance core wherever it already provides the required behavior, especially for:

- clients, accounts, portfolios, securities, transactions, cross entries, and taxonomies;
- money, quote and share scaling, currencies, conversions, and exchange rates;
- holdings, positions, snapshots, performance, returns, costs, taxes, and fees;
- taxonomy allocation, targets, and full rebalancing;
- Portfolio Performance file loading, validation, duplication, and export;
- CSV extraction, mapping, validation, duplicate detection, transfer detection, and insertion;
- supported quote-feed contracts and parsers.

Do not replace these capabilities with SQL calculations, controller/service-local formulas, copied source, or a parallel headless domain model merely for convenience. Persistence DTOs and API DTOs may represent the data at boundaries, but they must not become a second source of domain truth.

## Required Design Approach

For domain operations, follow this flow unless a documented exception applies:

```text
PostgreSQL -> DatabaseClientReconstructionService -> PP Client/model -> PP calculation -> API DTO
```

Keep web-specific code focused on authentication, authorization, persistence, orchestration, concurrency, API mapping, and capabilities that the Portfolio Performance core genuinely does not provide.

Adapters around the core must be narrow. Do not copy an upstream algorithm into `portfolio-headless` when it can be called directly. If the core API is inaccessible, first look for an existing public API or a small general-purpose adapter. Any change to an upstream Portfolio Performance module remains subject to the repository-level restriction and must be the smallest viable addition.

## Exceptions and Intentional Extensions

A headless-specific implementation is acceptable only when the Portfolio Performance core has no equivalent, or when the web requirement is deliberately different. Examples include authentication, database persistence, automatic classification providers, workspace revisions, and the explicitly separate invest-new-money optimizer.

For every such implementation that touches portfolio semantics:

- document why the PP core cannot be reused;
- state whether the behavior extends or intentionally differs from PP;
- identify the closest upstream behavior or algorithm, if one exists;
- add regression tests that prove parity for shared semantics and make intentional differences explicit;
- avoid presenting a web-specific result as native Portfolio Performance behavior.

If an adapter is based on upstream implementation details, record the upstream class/method and revision in its documentation. Reflection into non-public core methods is a last resort and requires a focused compatibility test.

## Testing Requirements

Every change to portfolio semantics must test the integration with the original core, not only mocks or locally reimplemented expectations. Depending on the affected feature, tests should cover one or more of:

- reconstructed database data produces the same PP snapshot, position, or performance result;
- scaled money, quote, share, currency, tax, and fee values retain PP precision and meaning;
- CSV preview and confirmation retain PP importer validation and duplicate/transfer semantics;
- taxonomy allocation and full rebalancing remain compatible with the PP calculation;
- PP import -> database persistence -> reconstruction -> PP export/load preserves supported data;
- an intentional extension is compared with a stable PP baseline and its deviation is asserted explicitly.

When a change could silently bypass the core, add a focused parity or round-trip regression test. Run at least `mvn -f portfolio-headless/pom.xml test` for backend changes when the environment permits, and report any skipped integration tests or unavailable external services.

## Review Checklist

Before completing a change, verify:

- Could existing PP core behavior be called instead of implemented again?
- Is the reconstructed `Client` still the input to domain calculations?
- Are PostgreSQL and API mappings free of hidden portfolio formulas?
- Are PP precision, transaction types, signs, and taxonomy semantics preserved?
- Does the test fail if the code accidentally stops using or diverges from the PP behavior?
- Is every deliberate difference visible in documentation and tests?
