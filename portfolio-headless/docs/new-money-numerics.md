# Numerical checks for new-money optimization

The solver uses budget fractions. Its feasibility and optimality checks run before cent
allocation. The projection preserves the integer budget and checks the change in
classification error against a rounding bound.

## Acceptance criteria and mathematical justification

Internal solver settings remain (14,12), extended precision, and a 10-second abort limit.
The checks have separate purposes:

1. **Feasibility repair:** raw budget error and aggregate bound clipping plus repaired-budget
   residual must fit `min(sqrt(1e-15), 0.01 / B)` in fraction units. Individual bound noise
   additionally must fit `min(1e-9, 0.01 / B)`. Thus the former budget limit increases only
   to the solver's anticipated refinement fallback scale, while large budgets have a stricter
   Money cap. Material negatives, NaN/infinity and missing budget still fail.
2. **Continuous optimality:** for simplex gradient `g`, `gap = g·y - min(g)` and convexity
   imply `F* >= max(0, F - gap)`. The possible squared-objective improvement is bounded by
   `min(F, gap)`. For `m` rows and `a = min(sqrt(F), 0.5 * sqrt(m) / B)`, require
   `min(F, gap) <= a * (2 * sqrt(F) - a)` plus arithmetic-evaluation allowance.
   Equivalently, the certified RMS improvement is at most **half a cent**. Near zero error, the
   nonnegative objective lower bound accounts for floating-point evaluation.
3. **Arithmetic comparisons:** eight ULPs at the relevant scale (at least one), multiplied
   by the operation dimensions for accumulated computations. Projection evaluation uses
   input monetary scale to account for cancellation near a zero residual. This replaces
   the old `1e-7`-cent tie/consolidation comparison; it is not a Money budget tolerance.
4. **Cent projection:** sum accepted decimal fractions exactly; floor each rational share
   `B * fraction / decimalSum`. Fewer than `n` cents remain. At every step evaluate each
   candidate with the existing PP-rounded RMS objective. Resolve numeric ties by purchase
   size, holdings, then ID. All remainder accounting and final equality use integer cents.
5. **Objective degradation:** for each row, let `d = C·(floor - B*y)` and let `k` cents remain.
   Any remainder placement changes that row within `[d + k*min(C), d + k*max(C)]`.
   The RMS norm of these row bounds limits relaxed RMS degradation by the triangle
   inequality. This envelope is determined before redistribution, not from the final answer.
   Equivalent-profile consolidation must also pass this check and preserve PP-rounded RMS.
   Separately bound PP rounding: each changed fractional assignment contributes at most one
   cent of change in rounding error, as does each fractional target rounding operation.
   Propagate these bounds through the existing target recursion and combine them in RMS.
   Actual PP RMS must fit the cent-placement envelope plus this PP-rounding envelope.

## Genuinely wrong rank-deficient solutions

Expanding the old rank-deficiency test from 12 to all 41 vehicle positions exposed an
additional solver problem hidden by the original limited test coverage and random UUIDs.
For some positions, ojAlgo returned `OPTIMAL` with continuous gap approximately **898**
(`F = 100800.5`, budget 200,000 cents), far above both the old tolerance and the new
approximately **0.00274955224** allowance. These results remain unacceptable.

Order QP columns by descending linear coefficient, with stable ID ties, and map the result
back to the original vehicles. This is a permutation of the **same objective, constraints,
and variables**, not a new optimizer or modified weights. All 41 positions now pass.
This is a numerical ordering measure, not a guarantee that ojAlgo can solve every possible
ill-conditioned problem; the independent feasibility and optimality checks remain necessary.

## Regression coverage

Synthetic optimizer tests check exact cent budgets, rank-deficient candidate profiles,
and the acceptance of a continuous solution whose possible improvement is below half
a cent. Separate tests check that materially suboptimal solutions are rejected.
