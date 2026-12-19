# INVEST_NEW_MONEY candidate policy

`INVEST_NEW_MONEY` defaults to `BROAD_ETFS` in both the UI and API. The policy filters
purchase candidates before exposure matrices, QP columns, cent projection and sparse
consolidation. It does not change targets or add terms to the multi-taxonomy objective.
`FULL_REBALANCE` ignores the policy and continues to use the existing PP rebalancer.

## Policies and compatibility

| Policy | Allowed instruments |
| --- | --- |
| `BROAD_ETFS` (default) | Confidently classified global, regional or country broad-market ETF-like funds |
| `ETFS` | Those funds plus sector, thematic and other ETF-like funds; no individual equities, derivatives, leveraged/inverse products or other instruments |
| `ALL_SECURITIES` | The previous purchase universe, including eligible accounts and derivatives if the pre-existing rules allowed them |

The existing endpoint accepts an additional optional enum:

```json
{
  "mode": "INVEST_NEW_MONEY",
  "amount": { "currency": "EUR", "amount": 2000 },
  "candidatePolicy": "BROAD_ETFS",
  "taxonomies": [
    { "taxonomy": "REGION", "enabled": true, "priority": "HIGH" },
    { "taxonomy": "SECTOR", "enabled": true, "priority": "MEDIUM" }
  ]
}
```

The same policy also applies to requests without `taxonomies` (the original single-taxonomy
new-money path). Missing or null `candidatePolicy` means `BROAD_ETFS`. Older JSON remains
accepted, but old new-money clients requiring their exact previous universe must explicitly
send `ALL_SECURITIES`. Amount-only requests still default to `FULL_REBALANCE`.
Unknown policy values are rejected by the existing API enum validation.

## Classification and exact broad rules

`InvestmentVehicleClassifier` is an offline, deterministic read model over the reconstructed
Client. There is no schema change, provider request, security creation or persisted inferred type.
It returns `BROAD_MARKET_ETF`, `REGIONAL_BROAD_ETF`, `COUNTRY_BROAD_ETF`, `SECTOR_ETF`,
`THEMATIC_ETF`, `OTHER_ETF`, `INDIVIDUAL_EQUITY`, `DERIVATIVE` or `OTHER`.

Evidence and precedence:

1. Local security properties named `quoteType`, `securityType` or `instrumentType`, if present,
   provide explicit instrument identity. Derivative names/types, warrants, options, certificates,
   leveraged and inverse signals veto eligibility under both ETF policies. Explicit equity
   metadata overrides a fund-looking name; other explicit non-fund types remain `OTHER`.
2. Positive AUTO assignment provenance with exposure basis `FUND_HOLDINGS`, `BENCHMARK` or
   `FUND_ALLOCATION` establishes fund identity. These fields already survive DB reconstruction.
   Manual assignment provenance is not treated as provider evidence. Original provider response
   `quoteType` and arbitrary provider metadata are not currently persisted by the classifier pipeline.
3. When stronger identity data is absent, explicit ETF/UCITS terms or recognizable fund-family
   markers are fallback evidence. Amundi/Vanguard names additionally require an index-family
   marker. A non-fund with 100% managed Equity allocation, or an equity-name marker such as ADR,
   is classified as an individual equity. Unresolved identity stays `OTHER` and is excluded.
4. Sector/thematic/strategy words veto broad classification. Recognized canonical sector exposure
   of at least 70% in a single sector also classifies a fund as `SECTOR_ETF`. Diversification
   across sectors alone never establishes that a fund tracks a broad market.
5. Positive broad evidence must be a recognized broad index, from local `benchmark`, `index` or
   `indexName` properties where available, otherwise the name. The accepted families are:
   - Global: MSCI World, ACWI/All Country World (including IMI), FTSE All-World/Global All Cap,
     Total World Stock/Market.
   - Regional: MSCI Europe, Emerging Markets/EM, Pacific, Asia/Asia Pacific (including IMI),
     STOXX Europe 600/STOXX 600, FTSE Developed Europe/Developed Asia Pacific/Emerging.
   - Country: S&P 500/1500, Russell 1000/3000, Total US Stock/Market, MSCI Japan, China/China A,
     India, USA, Canada, Australia, Germany, France, UK, Korea, Brazil, Taiwan or Switzerland,
     FTSE Japan/China/UK All Share, TOPIX, CSI 300.
6. Only recognized issuer/core prefixes and conventional fund, currency and share-class suffixes
   may surround the index. Unknown qualifiers stay `OTHER_ETF`. The executable vocabulary is in
   `InvestmentVehicleClassifier.broadIndex`; punctuation/case normalize deterministically.
   The word “World” by itself is never broad evidence.

Names containing sector/industry or thematic signals (including semiconductors, cybersecurity,
robotics, healthcare innovation, clean energy) do not enter `BROAD_ETFS`. Narrow strategy signals
such as factors, quality, dividends, ESG/SRI, small/mid caps, volatility and covered calls remain
`OTHER_ETF` unless a future classifier explicitly supports their breadth. Unleveraged synthetic
broad funds are not excluded simply for using a swap.

This is deliberately conservative: cryptic broker abbreviations, unfamiliar index families and
many broad bond funds may remain `OTHER_ETF` or `OTHER`. Stale or misleading names/metadata are
an inherent limitation of a local heuristic. No ticker-only guess or online lookup fills the gap.
Explicit `ETFS` broadens to confidently identified funds; it does not infer an ETF from unknown
identity. ETF-like identity includes locally identified mutual/index funds with fund evidence.

## Existing eligibility, diagnostics and UI

The pre-existing assignment, metadata, retirement, current holding and explicit inclusion checks
run first. A positive assignment in any active taxonomy supplies a candidate, while an exclusion
in any active taxonomy wins. Unheld securities require an explicit existing rebalancing opt-in;
a default inclusion flag does not reopen closed positions. Candidate policy does not require
improvement in every taxonomy and does not rank instruments after optimization.

`optimization.candidateUniverse` returns `policy`, `evaluatedCount`, `eligibleCount`,
`exclusionCounts` and per-instrument `exclusions` with id, name, read-model type and reason.
Counts evaluate all workspace securities plus any pre-existing eligible account candidates.
Exclusion counts partition that total: pre-existing eligibility failures take precedence over
policy reasons. Thus a closed derivative is counted under `CLOSED_HISTORICAL_SECURITY`, while
its detailed `instrumentType` is still `DERIVATIVE`. Other eligibility reasons include
`RETIRED_SECURITY`, `REBALANCING_EXCLUDED` and `NO_USABLE_EXPOSURE`.

`optimization.missingEligibleInstruments` reports taxonomy, classification id/name, current and
target weight, and a human-readable reason. Weights are fractions of the current portfolio total.
An important deficit exceeds one cent and is at least one percentage point of current assets.
It is reported when no policy-eligible vehicle has both positive exposure and a positive marginal
change in `(actual - target) / total`, calculated from the existing PP purchase effects. This
covers absent exposure and small exposure that cannot reduce the relative deficit. Results are
stable in taxonomy/classification order; security exclusions are sorted by UUID and reason counts
by key. At zero starting assets, current-weight deficit diagnostics are omitted.

This is an instrument-coverage diagnostic, not a claim that the budget or combined targets are
fully reachable. It does not add constraints, change allocations or trigger fallback. A useful
partial solution still spends the exact full budget. No candidates returns the existing
`NO_ELIGIBLE_VEHICLES` status with diagnostics. Existing valuation, numerical and no-improvement
checks remain in force.

The UI offers “Broad ETFs only”, “All ETFs” and “All existing securities”, defaulting to the first.
It initially enables only the currently displayed managed taxonomy (or Region when the displayed
taxonomy is not managed). This avoids treating newly created, still-zero target hierarchies as if
the user had opted into them. Other configured target dimensions can be enabled explicitly for a
joint optimization. Changing either choice cancels stale results. Excluded target dimensions keep
their reason in the target-impact section instead of duplicating it in the general warning list;
the Country/Region overlap warning appears only when both dimensions are valid and active. The
result displays the selected universe and eligible count; missing exposures appear below the
recommendations, including when there is no proposal. Per-security technical exclusion details are
available in the API and are not shown by default.

## Regression coverage

Synthetic portfolio fixtures exercise broad-ETF eligibility, exclusion of individual
stocks, exact cent budgets, and useful partial solutions with missing exposure.
Tests cover the default candidate policy, deterministic diagnostics, explicit opt-in
for closed positions, and equivalence of the optimization objective for unchanged
candidate sets. Database integration tests verify that previews preserve workspace
data and the existing full-rebalance behavior.
