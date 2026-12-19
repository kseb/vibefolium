# Joint automatic-taxonomy investment optimization

Implemented in `portfolio-headless/` and `portfolio-web/`. The existing authenticated
`INVEST_NEW_MONEY` preview jointly optimizes Region, Sector, Asset Class and Country with one
buy-only ojAlgo QP. Portfolio Performance core modules, FULL_REBALANCE, providers, target
weights, transactions, reconstruction and revision/cache implementations were not changed.

1. **Final mathematical objective**

   Let B be requested new money, V current snapshot assets, x_i the purchase of candidate i,
   A_Tr(x) the actual classification value, and P_Tr(x) its canonical PP target. Solve:

   ```text
   minimize F(x) = Σ_T [w_T / n_T × Σ_r ((A_Tr(x) − P_Tr(x)) / (V+B))²]
   subject to x_i ≥ 0 and Σ_i x_i = B
   ```

   The QP uses the existing affine relaxation `b_Tr + Σ_i C_Tri x_i` of PP's monetary
   deviation, anchored at current PP-rounded values. `TaxonomyAllocation.purchaseEffects()`
   supplies C, including changes to target values. Root targets equal classified actuals;
   each child receives its stored weight times its parent's target minus the parent's direct
   assignment actuals. Targets are not frozen before investment or flattened into independent
   global percentages. Unassigned money remains in V and V+B and outside the configured target
   model. Currency conversion, cash, nested/root/internal assignments and splits retain PP rules.

   All taxonomy residuals are stacked into one matrix. Solver coordinates remain y=x/B.
   With D total matrix rows, each scored row is multiplied by `sqrt(D*w_T/n_T)`; the fixed
   D, B and V+B factors do not change the minimizer. ojAlgo minimizes a quadratic squared
   norm directly; it never takes the square root of a decision-dependent expression.

2. **Taxonomy normalization**

   Priorities are normalized over valid, enabled taxonomies to weights summing to one.
   Each squared taxonomy deviation is divided by its number n_T of participating nodes.
   The deterministic rule excludes the root (whose deviation is identically zero) and counts
   a non-root node if every weight on its target path is positive, or if its subtree has a
   positive assignment. This includes empty nodes with a genuine positive target and
   zero-target nodes with exposure. Empty zero-target branches cannot dilute the score.
   Both internal and leaf target equations participate, preserving existing PP semantics.

   Missing managed taxonomies, allocation warnings/invalid weights and root-only taxonomies
   are excluded with reasons. Their diagnostic weight is zero; remaining priorities are
   renormalized. No valid enabled taxonomy yields HTTP 400 with the reasons. Missing current
   prices or FX conversions remain portfolio-wide blocking valuation errors, even if the
   affected vehicle is excluded from purchases. Missing targets are never invented.

3. **Default priorities**

   | Taxonomy | Enabled | Priority | Weight when all four are valid |
   |---|---|---|---|
   | Region | Yes | High (3) | 0.375 |
   | Sector | Yes | Medium (2) | 0.25 |
   | Asset Class | Yes | Medium (2) | 0.25 |
   | Country | Yes | Low (1) | 0.125 |

   These are the new UI defaults. The API requires a priority for each supplied selection;
   omitting the whole selection array deliberately retains the legacy single-taxonomy API.

4. **Country and Region overlap**

   Both contribute independently with their full configured priority. The form and API warning
   explain: “Country and Region overlap geographically, so using both gives geography more
   influence.” There is no hidden removal, discount or blocking warning. Managed identities
   use stable PP IDs plus managed source provenance, never translated taxonomy display names.

5. **Candidate exposure representation**

   The solver overload accepts `List<CandidateInvestment>`. Each candidate contains its
   stable ID, current holding and an exposure map keyed by active taxonomy ID. Each map value
   contains a full scaled-integer classification exposure vector and the PP-derived deviation
   effect vector, both in canonical preorder. One candidate column affects all taxonomies.

   Selection stays outside the solver and reuses the existing eligible-assignment policy:
   held or explicitly included active securities, and assigned active accounts. Candidates
   are the union from valid active taxonomies, with exclusions in any active taxonomy honored.
   An unheld security still requires explicit inclusion; unknown instruments are not discovered.
   UUID sorting is deterministic. The list boundary allows a future policy to filter candidates
   before solving; no stock list, ETF discovery or new investment policy was introduced.

6. **Cent rounding**

   The existing continuous-QP → floor → remainder redistribution → sparse consolidation →
   certification pipeline remains. Every remaining cent evaluates the **combined weighted
   objective**, using PP-rounded whole post-purchase vehicle values and recursive targets.
   `TaxonomyAllocation.PurchaseProjection` compiles the canonical tree once into indexed
   contributions and parents; no ClientSnapshot or taxonomy tree is rebuilt in this loop.

   Every successful proposal is nonnegative and spends exactly B in Money minor units.
   The existing half-cent continuous RMS optimality certificate now applies to weighted
   combined Money RMS. The cent-projection bound uses the scaled combined matrix; the PP
   rounding allowance propagates assignment/target rounding per taxonomy and combines those
   bounds with the same w_T/n_T factors. A material failure yields NUMERICAL_FAILURE.

7. **Sparse equivalence**

   The existing conservative grouping now compares the concatenated **full unscaled exposure
   vectors across every active taxonomy**, including root/internal nodes and unscored rows.
   Equal Region exposure alone is insufficient. Consolidation must also preserve combined
   PP-rounded fit within floating evaluation precision. Largest current holding, then stable
   UUID, breaks consolidation ties. Cent ties still prefer purchase size, then holding/UUID.

8. **exactTargetReachable**

   True only for a successful final cent proposal whose every participating classification in
   **every valid active taxonomy** is within one Money minor unit of its PP-rounded target.
   Excluded dimensions are clearly reported and cannot be mistaken for validated targets.
   The omitted root has identically zero error; omitted empty zero-target branches do too.
   This flag demonstrates the returned proposal's fit, not a discrete infeasibility proof
   when false. Exact spending alone never establishes reachability.

9. **API changes and compatibility**

   Existing route:
   `POST /api/workspaces/{workspaceId}/taxonomies/{taxonomyId}/rebalance-preview`.
   Example new body (amount is in currency major units, as before):

   ```json
   {
     "mode": "INVEST_NEW_MONEY",
     "amount": { "currency": "EUR", "amount": 2000 },
     "taxonomies": [
       { "taxonomy": "REGION", "enabled": true, "priority": "HIGH" },
       { "taxonomy": "SECTOR", "enabled": true, "priority": "MEDIUM" },
       { "taxonomy": "ASSET_CLASS", "enabled": true, "priority": "MEDIUM" },
       { "taxonomy": "COUNTRY", "enabled": true, "priority": "LOW" }
     ]
   }
   ```

   A supplied array controls the complete selection; omitted entries are disabled. Empty/all
   disabled selections, duplicate dimensions and invalid enum values are rejected. The route
   taxonomy must exist, but the array determines the managed objectives. Null/omitted array
   invokes exactly the old route-taxonomy optimizer, including custom taxonomies. Null/omitted
   mode remains FULL_REBALANCE. That mode ignores the new array and keeps its existing solver.

   `optimization.taxonomies[]` reports every enabled dimension's identity, priority, normalized
   weight, participating count, before/after RMS ratios, absolute/relative improvement,
   IMPROVED/UNCHANGED/WORSENED/EXCLUDED/UNAVAILABLE status, exclusion reason and category changes.
   Category changes reuse ClassificationProjection with before/after actuals, targets and signed
   deviations. Before and after ratios use their corresponding full portfolio totals.

   `optimization.combined` reports squared weighted objectives, absolute improvement and relative
   improvement. The existing summary `errorBefore/errorAfter/improvement` remain RMS-style values,
   now for the combined objective. The objective identifier distinguishes the new semantics.
   Legacy scalar taxonomy/unassigned fields describe the first valid active taxonomy; they must
   not be summed across dimensions. New results use the per-taxonomy classification arrays.

   Relative improvement is null for a zero/undefined baseline. A zero starting portfolio has
   no before ratio, so initialization is allowed with UNAVAILABLE before-impact diagnostics.
   Otherwise the rounded combined RMS ratio must improve by more than 1e-12. If no such
   full-budget proposal is found, NO_IMPROVEMENT returns no purchases and the full residual;
   its after diagnostics describe that unchanged allocation. It never claims success or proves
   that no better discrete solution exists. Missing valuations and numerical failures likewise
   produce no purchases. No request writes orders, targets, transactions or metadata.

10. **Frontend flow**

    Rebalance → Invest new money → amount → “Consider these targets”, with four independent
    checkboxes and High/Medium/Low dropdowns. Geography overlap is informational. Changes to
    selection/priority, mode, amount, workspace, taxonomy, currency or revision invalidate and
    cancel stale previews. Selecting no targets produces an inline validation message.

    Results show Recommended purchases, exact total/residual, then Target impact: combined
    objective improvement, each taxonomy's priority and RMS before/after, explicit worsening
    or exclusion, and expandable category comparisons. The copy describes a weighted compromise
    and remaining deviations without promising perfect balance or executable orders.

11. **Verified before/after example**

    A EUR 100 holding is entirely Region-left and split 50/50 between two sectors. Both target
    systems aim for 50/50. Only candidates A (Region-left/Sector-left) and B (Region-right/
    Sector-right) are eligible. Invest EUR 100 with Region High and Sector Low.

    The joint solution buys **EUR 12.50 A + EUR 87.50 B**:

    | Dimension | Before RMS | After RMS | Absolute improvement | Relative improvement |
    |---|---:|---:|---:|---:|
    | Region, weight 0.75 | 50% | 6.25% | 43.75 percentage points | 87.5% |
    | Sector, weight 0.25 | 0% | 18.75% | −18.75 percentage points | Undefined at zero baseline |

    Region-left becomes 56.25% against 50%; Sector-left becomes 31.25% against 50%.
    Combined squared objective: **0.1875 → 0.01171875**, improvement **0.17578125 / 93.75%**.
    Sector worsens; the global fit improves. exactTargetReachable is false. Equal priorities
    instead buy EUR 25 A; Region Low/Sector High buy EUR 37.50 A. These are analytic minima
    asserted by tests, not hypothetical screenshots.

12. **Single-taxonomy parity**

    Managed Region-only requests reproduce the legacy purchase vectors exactly in both a
    boundary solution (all EUR 100 into B) and an interior split-exposure solution (EUR 50 each
    into A and B). The new RMS omits the tautological root, so its normalization differs from
    the legacy score; this constant factor does not change the optimum. Legacy requests retain
    their original score. Existing full-rebalance parity fixtures also pass unchanged.

13. **Verification and performance**

    Backend: 91 focused tests across MultiTaxonomyNewMoneyAllocationTest (15),
    NewMoneyAllocationTest (19), NewMoneyAllocationOptimizerTest (14),
    TaxonomyAllocationParityTest (14), TaxonomyRebalancingTest (17), PortfolioTaxonomyTest (4),
    DatabaseTaxonomyAllocationIntegrationTest (2), and TaxonomyTargetsIntegrationTest (6).
    PostgreSQL integration runs use disposable Docker containers. They verify all four dimensions
    through authenticated JSON, ownership/CSRF, invalid priorities, unchanged complete financial
    rows, unchanged data version/cache identity and no market-data requests.

    Frontend: 141 tests across 16 files passed; the final component rerun passed all 16 tests.
    Angular production build passed with an initial bundle warning: approximately 706 kB
    against the configured 500 kB warning threshold.

    The disposable large fixture has EUR 472,100 current assets and 120 eligible candidates,
    four active taxonomies, 12 matrix rows (8 participating), a 120×120 Hessian and one budget
    equality. Two deterministic solves completed in approximately 0.5 seconds locally.
    Construction is polynomial (dense QP coefficients O(D*N²)); projection uses precompiled
    assignments, not taxonomy reconstruction. No live portfolio was modified for testing.

    Tests also cover classification-count normalization using repeated equivalent nested target
    rows, empty zero-target rows, missing/invalid dimensions, no valid selection, current-price
    blocking, conflicting exact reachability, all-taxonomy sparse equivalence, canonical nested
    PP projection parity, and independent enumeration of all cent splits for small odd budgets.

14. **Mathematical limits retained**

    The QP relaxes assignment and target Money rounding; cent reconciliation is deterministic and
    bounded but does not claim global discrete optimality or minimum purchase count. A fixed
    positive budget plus candidate restrictions can make strict improvement impossible. Finite
    precision and the 10-second solver limit can yield an explicit numerical failure. Squared
    per-category normalization does not make differently partitioned or differently deep target
    systems economically identical; PP internal target equations remain part of the score.
    Country and Region intentionally overlap. Missing exposure retains PP unassigned behavior;
    investing in partially unassigned candidates can dilute total-relative error without repairing
    classification coverage. The future candidate-policy layer may restrict such candidates.
    Per-taxonomy worsening caps, fees, taxes, lot sizes, selling and ETF discovery are deferred.
