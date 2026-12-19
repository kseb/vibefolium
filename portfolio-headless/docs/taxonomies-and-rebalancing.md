# Taxonomies and rebalancing

See [automatic classification](data-sources.md#automatic-security-classification) for sources,
assignment ownership and refresh behavior.

- [Allocation](#target-versus-actual-allocation) and [target weights](#editing-native-taxonomy-target-weights)
- [Full rebalance](#read-only-pp-full-rebalancing-preview)
- [Invest new money](#invest-new-money-database-read-only) and [candidate policy](#new-money-candidate-policy)
- [Rebalancing diagnostics](#real-rebalancing-input-diagnostics)

## Derived workspace classifications

The web application adds three read-only views to database workspaces, including existing
workspaces. Portfolio Performance's native taxonomies store explicit assignments. vibefolium
builds these taxonomies from the reconstructed PP client on demand and uses the same PP
snapshot and taxonomy allocation path to value the assignments.

- **Currency** groups cash accounts by account currency and securities by the quote currency
  recorded in PP. Fund holdings and currency hedges require separate exposure data.
- **Instrument type** groups cash accounts, ETFs, stocks, bonds, other funds, ETCs/ETNs,
  derivatives and cryptocurrencies. It prefers a recognized instrument type from security
  metadata and uses the existing instrument classifier and explicit name markers as fallback.
  Short names can identify an ETF for display when a recognized index or global investment theme
  appears with a currency and a share-class suffix such as Acc or Dist. Equity exposure alone
  leaves the instrument unassigned in these views. The new-money candidate policy retains its
  existing evidence rules.
- **Instrument profile** groups cash accounts and reuses the invest-new-money instrument
  classifier for stocks, broad-market funds, sector and thematic funds, other funds, and
  derivatives. Securities with an undetermined profile appear under **Without classification**.

The views show current allocations and their contributions. They have no target weights and
are generated without writing assignments, creating refresh work, or adding trees to PP exports.

## Target versus actual allocation

`GET /api/workspaces/{workspaceId}/taxonomies/{taxonomyId}` uses the reconstructed DATABASE
`Client`, PP `ClientSnapshot`, and the read-only `TaxonomyAllocation` component. Classification
and unassigned drill-downs consume the same rounded assignment contributions as the tree.
There is no rebalancing solver, recommendation, new investment cashflow, or persistence change.

The narrow adaptation tracks upstream PP revision `cde4fd6d0`:

- `TaxonomyModel.visitActuals()`: convert snapshot positions to base currency, apply and round
  each assignment weight separately, then sum at every classification level (including root).
- `TaxonomyModel.addUnassigned()`: create synthetic assignments for exposure below 100%; cash
  accounts follow the same rules as securities. Unassigned exposure is never redistributed.
- `RecalculateTargetsAttachedModel.recalculate()`: the virtual-root target excludes unassigned
  actuals. Apply the taxonomy root's stored weight, then recursively subtract each parent's
  direct assignment actuals before applying and rounding child target weights.
- `TaxonomyModel.hasWeightError()`: require a 100% root and 100% child classification totals;
  warn about overassigned vehicles. Partial assignments are valid because PP adds a remainder.

Root and internal assignments remain classified. No level uses `GroupByTaxonomy` to override
actuals. `classifiedValue` is the taxonomy root's actual; `unassignedValue` is the sum of rounded
synthetic assignments. These can sum to a different amount from `totalValue` because the latter
remains PP snapshot monetary assets, while desktop rounds individual assignments (or the
configuration overassigns exposure). We preserve these differences rather than normalizing them.

`TaxonomyNode.targetValue` is an explicit `MoneyValue`, alongside `currentValue` and
`deviationValue`. All monetary values use the workspace base currency and PP money precision.
API percentage semantics are preserved and differ intentionally from desktop's parent-relative
columns:

| Field | Meaning |
| --- | --- |
| `configuredWeight` | Stored classification weight / PP `ONE_HUNDRED_PERCENT`, relative to the parent's distributable target. The root's stored weight is exposed too. |
| `percentage` | Actual value / snapshot `totalValue`. |
| `targetPercentage` | Target value / snapshot `totalValue`. |
| `deviationPercentage` | (Actual minus target) / snapshot `totalValue`; the UI labels this as percentage points. |
| `deviationValue` | Actual minus target: positive overweight, negative underweight. |
| Contribution `assignmentWeight` | Fraction of the investment vehicle assigned here, not a target weight. |

Ratios are fractions (0.25 means 25%) and null for a zero denominator. Classification drill-down
percentages use the same snapshot denominator. The synthetic unassigned drill-down retains its
existing `targetPercentage: 0` sentinel; the UI displays “No target” and no deviation for it.
No additional parent-relative percentage fields are needed for this slice.

Invalid weights are returned unchanged with allocation warnings. Negative/out-of-range weights
and inconsistent parent references receive additional headless diagnostics. Cycles, repeated
classification IDs and foreign investment-vehicle references cannot be represented as a coherent
tree and are rejected; DATABASE reconstruction already rejects malformed persisted trees.

`TaxonomyAllocationParityTest` records desktop-derived expected values for root/internal/nested
assignments, splits and independent cent rounding, unassigned cash, invalid weights, empty
holdings and conversion-before-weighting. It uses real PP snapshots, with a fixed exchange-rate
fixture for foreign cash; it does not load the UI bundle. `DatabaseTaxonomyAllocationIntegrationTest`
checks the existing endpoint after PostgreSQL import/reconstruction, ownership and unchanged
revision/no market-data calls. The frontend tests cover monetary targets and signed deviations.

## Editing native taxonomy target weights

The DATABASE taxonomy page offers **Edit targets**, a batch tree editor with **Save** and **Cancel**.
Inputs show parent-relative target percentages; actual percentages remain relative to snapshot
portfolio total. A classification under Equity is edited as a percentage of Equity's distributable
target (after direct assignment actuals), not as a global portfolio percentage. No assignment
weights, provider modes, provenance or automatic classification settings are edited.

`GET /api/workspaces/{workspaceId}/taxonomies/{taxonomyId}` now includes `dataVersion` from the
same reconstructed client used for its allocation calculation. File-backed detail has null revision.
Save uses the existing optimistic-concurrency convention:

```http
PATCH /api/workspaces/{workspaceId}/taxonomies/{taxonomyId}/targets?expectedDataVersion=7
Content-Type: application/json

{"targets":[{"classificationId":"equity","weight":8000},{"classificationId":"cash","weight":2000}]}
```

The response is `{"dataVersion":8}` (or the unchanged version for a no-op). The UI reloads taxonomy
detail after success, updating targets and deviations immediately. Existing previews are cleared
when the allocation revision changes so stale results are not displayed as current.

Weights are exact PP scaled integers in `classifications.weight_scaled`: **10000 = 100%**,
**2500 = 25%**. They reconstruct through `Classification.setWeight()` and round-trip through
PP export/import. No migration, parallel target model, default target generation or UI bundle
change is needed. The editor parses decimal percentage text into these integers, supporting
at most two fractional percentage digits; persisted percentages are never floating-point numbers.

Validation and transaction rules:

- Authentication, workspace ownership, DATABASE storage and CSRF protection apply as usual.
- Only a nonempty `targets` array of unique classification IDs and integer weights is accepted.
  Unknown fields (including hierarchy changes), missing/foreign nodes and synthetic unassigned/
  virtual-root IDs are rejected. Each weight must be between 0 and 10000.
- The real taxonomy root must remain 100%; it is read-only in the editor. The backend accepts
  its canonical 10000 value but rejects another root target. Existing hierarchy must have one
  root, valid parent references and no cycles.
- Submitted sibling groups must not exceed 100%. Totals below 100% can be stored, as PP's model
  permits, but receive the established allocation warning (`TaxonomyModel.hasWeightError()`
  expects 100%). No values are normalized. Unrelated existing invalid groups are not rewritten;
  the full-tree editor validates all its submitted groups together.
- One transaction locks/checks the workspace using `WorkspaceRevisionService.validateExpected()`;
  all validation precedes updates. Only changed classification rows' `weight_scaled` fields are
  updated. A logical save advances revision exactly once; cache invalidation runs after commit.
- A no-op performs no updates and keeps revision/cache unchanged. A stale revision, even on a
  no-op, returns the established HTTP 409 conflict. Failure/rollback restores rows/revision and
  does not invalidate cache. The UI preserves the draft on conflict and requires an explicit
  reload/review, rather than silently retrying against a newer revision.

`TaxonomyTargetsIntegrationTest` covers single and batch edits, nested targets, unchanged internal
and PP IDs/hierarchy/assignments/provenance, no-op and revision conflict, invalid batches, rollback
and cache identity, ownership/CSRF, native reconstruction, and export → `ClientFactory.load` →
reimport parity. Frontend tests cover populated nested inputs, integer conversion, validation,
save/cancel, refreshed target/deviation values, missing nodes and explicit conflict recovery.

Implementation files for target editing:

- Backend: `TaxonomyTargetsService.java`, `TaxonomyTargetsController.java`, `ApiDtos.java`,
  `TaxonomyService.java`, `DatabaseWorkspaceService.java`, and this README.
- Backend tests: `TaxonomyTargetsIntegrationTest.java`.
- Frontend: `taxonomy-targets.component.ts/.html/.css/.spec.ts`, `portfolio-api.types.ts`,
  `portfolio-api.service.ts/.spec.ts`, `taxonomy.component.ts/.html/.spec.ts` and the revision
  invalidation input in `rebalance-preview.component.ts`.

## Read-only PP full-rebalancing preview

`POST /api/workspaces/{workspaceId}/taxonomies/{taxonomyId}/rebalance-preview` is an
authenticated, CSRF-protected DATABASE-only analysis endpoint. Example request:

```json
{"mode":"FULL_REBALANCE","amount":{"currency":"EUR","amount":2000}}
```

The currency must exactly match the workspace base currency. The amount must be present,
representable as PP `Money`, and contain no fractional minor units. Positive amounts are new
external cashflow; zero performs a net-zero rebalance; negative amounts are withdrawals.
Existing account balances remain in snapshot actuals and are not counted again as new cash.

The service shares `TaxonomyService.Calculation` / `TaxonomyAllocation` with taxonomy detail.
`TaxonomyRebalancing` adapts upstream `TaxonomyModel.rebalance()`, `collectConstraints()`,
`canBeRebalanced()`, `collectInvestmentVehicles()` and `addToMap()` at revision `cde4fd6d0`.
It uses the unchanged PP `Rebalancer.FixedSumRebalancer`, `RebalancingConstraint` and
`RebalancingSolution` (including PP's Commons Math 3.6.1 SVD solver). There is no UI bundle
dependency. This mode retains the existing PP solver; the separate new-money mode below uses its own constrained optimizer.

Response fields:

- `taxonomyId`, `taxonomyName`, `valuationDate`, `requestedAmount`, `currentTotalValue`,
  `classifiedValue`, `unassignedValue` describe the same current allocation context as detail.
- `adjustments[]` contains stable PP external `investmentVehicleId`, `type` (`SECURITY` or
  `ACCOUNT`), `name`, signed `adjustment`, `exact` and `ambiguous`. A vehicle appears once even
  when assigned in multiple classifications. Names never identify results.
- `solverStatus` is `EXACT`, `AMBIGUOUS`, `INEXACT`, `INEXACT_AMBIGUOUS`, or `NO_ADJUSTMENTS`.
  Exactness/ambiguity come from PP, including the desktop empty-classification inexact markers.
- `totalPositiveAdjustments` is nonnegative, `totalNegativeAdjustments` is signed nonpositive,
  `netAdjustment` is their sum, and `residual` is requested amount minus net. All are MoneyValue.
- `containsNegativeAdjustments`, `anyAmbiguous`, `anyInexact`, `compatibility`, and allocation
  `warnings` keep diagnostics separate from the suggested monetary adjustments.

Positive adjustments add/invest; negative adjustments reduce/sell/withdraw. Negative amounts
are never clamped or redistributed. `BUY_ONLY_COMPATIBLE` means only that every returned
adjustment is nonnegative (also true of an empty result); otherwise compatibility is
`REQUIRES_REDUCTIONS`. It is NOT a constrained buy-only solution, a uniqueness claim, or a
promise that all cash can be allocated. PP's fixed-sum solver can return an exact rounded
solution with a nonzero residual; the endpoint reports this unchanged. Synthetic unassigned
exposure is not added to the solver; a partially assigned vehicle still uses its actual PP
assignment coefficients, so the requested amount and physical net adjustments can differ.

Two deliberate differences from the inspected desktop constraint builder:

1. `Taxonomy.isUsedForRebalancing()` also filters assignments propagated from ancestors.
   Upstream omits this filter for those coefficients. Excluded root/internal vehicles must
   not receive adjustments; they remain included in actual valuation and target calculation.
2. When eligible child classification weights sum to zero, the request fails clearly instead
   of allowing division by zero / NaN into PP monetary rounding. Other inconsistent targets
   retain PP's solver behavior and diagnostics without normalization.

The endpoint only reconstructs/reads; it creates no transactions or orders, changes no weights,
requests no market-data updates, and does not invalidate the client cache or advance revision.
`TaxonomyRebalancingTest` covers desktop-derived fixtures and comparisons with explicitly
constructed PP equations for all supported hierarchy/inclusion/rounding cases.
`DatabaseTaxonomyAllocationIntegrationTest` compares full before/after financial table rows,
revision and cached client identity, including persisted exclusion flags, and verifies owner/CSRF
checks. Frontend tests cover the request, signed diagnostics, errors and stale-response cancellation.

The DATABASE taxonomy page's **Rebalance** action opens a compact amount form and preview;
the form defaults to **Invest new money**, with **Full rebalance** as the other mode. There are no execution actions, order quantities, fees or taxes.

## Invest new money (DATABASE, read-only)

The form now jointly optimizes the selected managed automatic taxonomies with one weighted
ojAlgo QP. It defaults to Region High, Sector Medium, Asset Class Medium and Country Low.
Each dimension has its own checkbox and priority. Country and Region both contribute, with
an informational geography-overlap hint. Results show purchases, the combined improvement,
per-taxonomy trade-offs and category changes.

Supply `taxonomies: [{taxonomy: "REGION", enabled: true, priority: "HIGH"}, ...]` on the
existing request to use joint optimization. Invalid/missing target systems are excluded with
warnings and the remaining weights renormalized; no valid active taxonomy is rejected.
The combined cent-rounded objective must improve, otherwise the response is NO_IMPROVEMENT
with no purchase recommendations. A zero starting portfolio has no before ratio.

See [the complete mathematical, API and verification report](../MULTI_TAXONOMY_NEW_MONEY.md)
for normalization, candidate vectors, cent projection, sparse equivalence, example results,
compatibility, test results and limitations. All calculations continue to use the database-native
reconstructed Client without changing financial data or its revision/cache.

The legacy single-taxonomy request remains supported on the same endpoint:

```json
{"mode":"INVEST_NEW_MONEY","amount":{"currency":"EUR","amount":2000}}
```

`mode` is echoed in every response. Omitted/null mode retains `FULL_REBALANCE` for existing
API clients. New money requires a strictly positive amount in workspace currency, exactly
representable in PP Money minor units. Existing cash is included in snapshot assets; the
request is additional external capital. It does not withdraw or transfer existing cash.

### Legacy single-taxonomy inputs and optimization boundary

`NewMoneyAllocation` consumes the reconstructed Client, ClientSnapshot, and the same
TaxonomyAllocation as the detail page. One variable exists per distinct **existing** security
or account with a positive assignment in the selected taxonomy and
`Taxonomy.isUsedForRebalancing(vehicle) == true`. Securities must also be active, have a usable
PP identity/currency, and have a positive calculated holding or an **explicitly stored** PP
inclusion flag. Default inclusion=true alone does not opt in historical closed securities.
Assigned active accounts remain eligible. Exclusions apply at every depth. Excluded
vehicles and unassigned exposure retain their current valuation. Unrelated/unassigned
vehicles never become fallback cash recipients. Partially assigned vehicles remain eligible;
their unassigned fraction also grows after purchases. Overlapping split profiles are evaluated
jointly; invalid/over-100% assignments are diagnosed, not normalized.

`TaxonomyAllocation.purchaseEffects()` obtains cumulative assignment exposure and the target
response from the same recursion as the display: root target is classified actual value;
child target is its configured weight times (parent target minus direct assignment actuals).
Root/internal assignments therefore affect descendants' target bases. PP currency conversion
happens before classification weighting. Purchases are reporting-currency valuation additions,
not synthetic transactions or share trades. Both actuals **and targets after investment** are
recomputed with TaxonomyAllocation on whole post-purchase vehicle valuations, including PP's
per-assignment rounding and recursive target rounding. No SQL valuation formulas are used.

### Formulation and solver

`NewMoneyAllocationOptimizer` is domain-neutral and contains no PP/HTTP/DTO mapping. It solves
convex least squares on the budget simplex:

- Variable `x_i` is new money for eligible vehicle i, in reporting-currency minor units.
- Constraints: `x_i >= 0`, `sum(x_i) = B` (and the implied bound `x_i <= B`).
- Primary objective: minimize `sum_r (b_r + C_r x)^2` over every real classification, including
  parents and root, with equal weight per node. Synthetic unassigned has no configured target
  and is not an objective row. Including parents intentionally measures both parent and child
  target errors; deeper taxonomies therefore have more objective rows.
- `b` is current PP-rounded actual minus target. `C` comes from the shared taxonomy recursion,
  including the change in targets caused by the investment. Solver coordinates are `y=x/B`,
  with objective `||b/B + C y||²`, keeping bounds at `[0,1]`.

This is a continuous relaxation of Money rounding, **not an alternative target model**. Final
projection and diagnostics always use exact PP Money rounding. The continuous optimum does
not certify a global optimum of the discrete, rounded-cent objective. No mixed-integer solver
or global trade-count optimizer is included in this slice.

The existing PP/Commons Math 3.6.1 dependencies provide SVD/linear optimization but no suitable
convex QP solver for nonnegative variables plus exact budget. We use **ojAlgo 55.2.0**
(`ExpressionsBasedModel`): a pure Java mathematical library with convex QP support and no
transitive runtime dependencies, isolated behind the optimizer. See the
[official project](https://github.com/optimatika/ojAlgo) and
[optimization documentation](https://www.ojalgo.org/mathematical-optimisation/).

The QP retains extended precision and internal feasibility/iteration context (14,12).
Columns are ordered by descending linear coefficient, then UUID, to avoid observed
order-dependent failures in rank-deficient KKT refinement; results are mapped back to vehicle order.
The objective and constraints are unchanged. An `OPTIMAL` status is necessary but insufficient:

- Raw budget residual and aggregate bound repair must fit both `sqrt(1e-15)` in fractions
  and **0.01 cent** in Money. Individual bound noise also stays within `1e-9` in fractions.
- The convex simplex gap `g·y - min(g)` certifies a continuous RMS error within **0.5 cent**
  of its lower bound, plus floating evaluation precision. This uses portfolio/budget scale,
  not a fixed relative gradient threshold. It runs before cent projection.
- Separate checks bound degradation from whole-cent projection and PP's assignment/target
  rounding. Non-finite results, material infeasibility and material suboptimality still fail.

Solve timeout is 10 seconds. Failure yields `NUMERICAL_FAILURE` with no recommendations and
safe numerical diagnostics in backend logs. The UI receives a concise message. Guardrails
retain PP's safe scaled-long range and reject negative total assets. See
[the numerical investigation and tolerance derivation](new-money-numerics.md).

### Exact spend and practical recommendations

1. Normalize the accepted fractions using an exact decimal denominator, then floor to whole
   Money minor units. Strictly fewer than `n` cents remain. Reconciliation uses integer cents.
2. Allocate each remaining cent to the vehicle giving the lowest **reprojected PP-rounded**
   RMS monetary error. Ties within eight floating-point ULPs of the error (scale at least one)
   prefer the currently larger purchase, then larger current holding, then stable UUID.
3. For identical cumulative exposure profiles, try consolidation into the largest holding
   (UUID breaks ties). Accept only if PP-rounded RMS does not increase beyond that same
   floating evaluation tolerance. Distinct profiles are not consolidated.
4. Verify nonnegative purchases, exact integer sum `B`, and the derived objective-degradation
   bounds. Return **all** nonzero purchases. No minimum-order threshold discards money.

### Response and interpretation

Successful new-money responses have `solverStatus=OPTIMIZED`, zero residual and zero negative
adjustments. `adjustments` uses the existing stable vehicle ID, type, name and MoneyValue;
its PP-specific `exact` and `ambiguous` flags are null. The old aggregate PP ambiguity/inexact
flags are false and do not describe this optimizer. `compatibility` still describes signs.
`optimization` is null for FULL_REBALANCE and contains these new-money fields:

- `status`: `OPTIMIZED`, `NO_ELIGIBLE_VEHICLES`, `INVALID_ALLOCATION`, or `NUMERICAL_FAILURE`.
  Unsupported responses have no purchases, zero allocated, unchanged projected values, and
  residual equal to requested money. Invalid target/assignment weights or missing current
  valuation inputs must be resolved first. Inconsistent tree structures remain validation errors.
- `totalAllocated`, `projectedPortfolioValue` (snapshot assets plus allocated money),
  `projectedUnassignedValue`, `purchaseCount`, and `continuousOptimalityGap`.
- `objective=RMS_CLASSIFICATION_DEVIATION_TOTAL_RELATIVE`: each error is the RMS of actual
  minus target over all real classification nodes divided by that time's snapshot asset total.
  `errorBefore`, `errorAfter`, and their difference `improvement` are API ratios, not 0–100
  values. A zero asset total yields null, as on the existing allocation API. The fixed final
  budget makes the post-total denominator constant, so minimizing monetary squared error
  minimizes this projected ratio too. Spending can leave error unchanged or increase it;
  the UI does not claim improvement in that case.
- `exactTargetReachable`: true only when the returned feasible purchase vector leaves **every**
  real classification within one Money minor unit (EUR 0.01) of its recalculated target.
  Spending the entire budget alone is insufficient. False means this proposal does not
  demonstrate a target fit within that tolerance; it is not a discrete infeasibility proof.
- `classifications`: stable id/name/parent id, actual and target Money before/after, actual and
  target percentage ratios before/after, and signed deviations before/after. Each denominator
  is the corresponding complete portfolio total, including unassigned cash. Target percentage
  after can differ from before, especially with direct assignments and unclassified exposure.

An unreachable target is an ordinary optimized result, not an unsupported response. The UI
shows this alongside recommended purchases, their exact total, and before/after allocation.
Mode, amount, workspace, taxonomy, currency and data-version changes invalidate stale previews.

### Verification and limitations

`NewMoneyAllocationOptimizerTest` independently tests constraints and analytic two-variable
convex minima, cent handling and conservative sparsity. `NewMoneyAllocationTest` tests the
PP input/projection boundary, hierarchy, splits, accounts/FX, exclusion, unassigned fractions,
empty portfolios, one cent, invalid weights and unreachable targets. It does **not** compare
buy-only outputs with PP's intentionally unconstrained solver. The mandatory pathological
fixture has a EUR 900,000 overweight holding, 40 interchangeable securities, and EUR 2,000
new money: it returns one nonnegative EUR 2,000 purchase, no offsetting reductions, and a
positive improvement while truthfully reporting that targets remain unreached.

`DatabaseTaxonomyAllocationIntegrationTest` exercises the authenticated mode API, then compares
complete before/after JSON rows for workspaces, securities/properties/prices, accounts,
portfolios, economic events/legs/units, taxonomies, classifications/target weights, assignments
and classification-state metadata. Workspace revision and reconstructed Client identity are
unchanged; no market-data update is requested. It also checks CSRF and foreign-owner rejection.

Legacy requests optimize only the route taxonomy. Requests with the new selection array jointly
optimize the selected managed targets as described in the linked report. No product discovery,
share quantities, order/transaction creation, taxes, fees or persistence changes. Sparsity is deliberately limited
to identical profiles; dense QP/projection costs may limit very large universes. Numerical failure
is explicit. Discrete global optimality and globally minimum trade count are not promised.

## New-money candidate policy

`INVEST_NEW_MONEY` now defaults to `BROAD_ETFS` in the API and UI. Use `ETFS` for all eligible
ETF-like funds or explicitly send `ALL_SECURITIES` to retain the previous candidate universe.
`FULL_REBALANCE` is unchanged. See [candidate policy rules and regression findings](../CANDIDATE_POLICY.md)
for classification criteria, compatibility, diagnostics and synthetic candidate-policy tests.

## Rebalancing input diagnostics

Vanguard supplies separate country allocation schemes. The importer selects one scheme
before deriving regional weights. Missing-price diagnostics show PP-calculated shares and, when
established from actual transactions, the date of the latest zero-share SELL. Such holdings
remain valuation participants and block INVEST_NEW_MONEY even when excluded from purchases.
No historical quantities are silently repaired.
