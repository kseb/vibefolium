package name.abuchen.portfolio.headless;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToDoubleFunction;

import org.ojalgo.optimisation.ExpressionsBasedModel;
import org.ojalgo.optimisation.Optimisation;
import org.ojalgo.type.context.NumberContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Webapp-only convex least squares on the budget simplex; has no PP or DTO dependencies. */
final class NewMoneyAllocationOptimizer
{
    private static final Logger LOG = LoggerFactory.getLogger(NewMoneyAllocationOptimizer.class);
    private static final NumberContext SOLVER_PRECISION = NumberContext.of(14, 12);
    // ojAlgo's refinement targets 1e-15 and examines sqrt(target) at its iteration
    // limit, but can return OPTIMAL without enforcing either. Independently cap
    // fraction noise at that fallback scale AND cap the repair in Money.
    private static final double BUDGET_FRACTION_TOLERANCE = Math.sqrt(1e-15);
    private static final double BOUND_FRACTION_TOLERANCE = 1e-9;
    private static final double FEASIBILITY_REPAIR_CENTS = 0.01;
    // A continuous solution must be certified within half a cent of the best RMS
    // classification error. This is independent of the later integer projection.
    private static final double CONTINUOUS_RMS_ACCURACY_CENTS = 0.5;

    record Inputs(double[] deviation, double[][] effects, long[][] exposure, long[] holdings, String[] ids) {}
    record SolverDiagnostics(String state, long budget, double rawFractionSum, double rawMoneySum,
                    double solverObjective, double minimumFraction, double equalityResidual,
                    double continuousObjective, double gap, double checkedGap, double gapTolerance) {}
    record ProjectionDiagnostics(long moneySum, double relaxedObjective, double roundedRms,
                    double rmsDegradation, double allowedRmsDegradation) {}
    record Solution(long[] purchases, double optimalityGap, SolverDiagnostics solver,
                    ProjectionDiagnostics projection) {}

    /** Stack scaled taxonomy residuals into the existing single QP. The same
     * candidate column participates in every taxonomy; full unscaled exposure
     * vectors define equivalence even when an objective row has zero weight. */
    Solution solve(List<CandidateInvestment> candidates, double[] deviation, Map<String, double[]> rowScales,
                    long budget, ToDoubleFunction<long[]> roundedRmsError, double ppRoundingRmsBound)
    {
        int rows = rowScales.values().stream().mapToInt(a -> a.length).sum();
        double[][] effects = new double[rows][candidates.size()];
        long[][] exposure = new long[rows][candidates.size()];
        double[] scaledDeviation = deviation.clone();
        int row = 0;
        for (var taxonomy : rowScales.entrySet())
            for (int local = 0; local < taxonomy.getValue().length; local++, row++)
            {
                double scale = taxonomy.getValue()[local];
                scaledDeviation[row] *= scale;
                for (int i = 0; i < candidates.size(); i++)
                {
                    var vector = candidates.get(i).taxonomies().get(taxonomy.getKey());
                    effects[row][i] = vector.deviationEffects()[local] * scale;
                    exposure[row][i] = vector.classificationWeights()[local];
                }
            }
        return solve(new Inputs(scaledDeviation, effects, exposure,
                        candidates.stream().mapToLong(CandidateInvestment::holding).toArray(),
                        candidates.stream().map(CandidateInvestment::id).toArray(String[]::new)),
                        budget, roundedRmsError, ppRoundingRmsBound);
    }

    Solution solve(Inputs input, long budget, ToDoubleFunction<long[]> roundedRmsError)
    {
        return solve(input, budget, roundedRmsError, 0);
    }

    Solution solve(Inputs input, long budget, ToDoubleFunction<long[]> roundedRmsError, double ppRoundingRmsBound)
    {
        validateInput(input, budget);
        int count = input.ids().length;
        // Solve in budget fractions y = x / budget, so bounds are always [0,1].
        // min ||b / budget + C y||², y >= 0, sum(y) = 1.
        var model = new ExpressionsBasedModel();
        model.options.time_abort = 10000;
        // Rank-deficient exposure profiles can lose budget feasibility with the
        // default double KKT solve. Extended precision keeps the same QP and
        // strict post-solve checks; no objective/constraint tolerance is relaxed.
        model.options.feasibility = SOLVER_PRECISION;
        model.options.convex().extendedPrecision(true).iterative(SOLVER_PRECISION);
        // Rank-deficient KKT refinement is sensitive to arbitrary UUID ordering.
        // Put larger linear coefficients first (stable ID tie break). This is only
        // a column permutation of the identical QP; map results back afterwards.
        double[] linearTerms = new double[count];
        for (int i = 0; i < count; i++)
            for (int row = 0; row < input.deviation().length; row++)
                linearTerms[i] += 2 * input.effects()[row][i] * (input.deviation()[row] / budget);
        Integer[] order = java.util.stream.IntStream.range(0, count).boxed().toArray(Integer[]::new);
        Arrays.sort(order, java.util.Comparator.<Integer>comparingDouble(i -> linearTerms[i]).reversed()
                        .thenComparing(i -> input.ids()[i]));
        var spend = model.newExpression("budget").level(1);
        for (int i : order)
            spend.set(model.newVariable(input.ids()[i]).lower(0).upper(1), 1);
        var objective = model.newExpression("target deviation").weight(1);
        for (int i = 0; i < count; i++)
        {
            objective.set(i, linearTerms[order[i]]);
            for (int j = i; j < count; j++)
            {
                double quadratic = 0;
                for (double[] row : input.effects()) quadratic += row[order[i]] * row[order[j]];
                objective.set(i, j, quadratic * (i == j ? 1 : 2));
            }
        }
        try
        {
            var result = model.minimise();
            double[] originalOrder = new double[count];
            for (int i = 0; i < count; i++) originalOrder[order[i]] = result.doubleValue(i);
            return finish(input, budget, Optimisation.Result.of(result.getValue(), result.getState(), originalOrder),
                            roundedRmsError, ppRoundingRmsBound);
        }
        finally { model.dispose(); }
    }

    // Package-visible to exercise raw solver failures and numerical repairs without
    // depending on platform-specific KKT noise in regression tests.
    Solution finish(Inputs input, long budget, Optimisation.Result result,
                    ToDoubleFunction<long[]> roundedRmsError, double ppRoundingRmsBound)
    {
        validateInput(input, budget);
        int count = input.ids().length;
        double[] raw = new double[count];
        for (int i = 0; i < count; i++) raw[i] = result.doubleValue(i);
        double sum = Arrays.stream(raw).sum();
        double minimum = Arrays.stream(raw).min().orElseThrow();
        String rawDiagnostic = "state=" + result.getState() + ", budget=" + budget + ", rawFractionSum=" + sum
                        + ", rawMoneySum=" + sum * budget + ", solverObjective=" + result.getValue()
                        + ", minimumFraction=" + minimum + ", equalityResidual=" + (sum - 1);
        if (!result.getState().isOptimal())
            throw failure("New-money optimization did not converge", rawDiagnostic);
        if (!Double.isFinite(result.getValue()) || !Double.isFinite(ppRoundingRmsBound) || ppRoundingRmsBound < 0)
            throw failure("Optimizer returned a non-finite or invalid objective", rawDiagnostic);
        double boundTolerance = Math.min(BOUND_FRACTION_TOLERANCE, FEASIBILITY_REPAIR_CENTS / budget);
        double[] fractions = raw.clone();
        double boundRepair = 0;
        for (int i = 0; i < count; i++)
        {
            if (!Double.isFinite(raw[i]) || raw[i] < -boundTolerance || raw[i] > 1 + boundTolerance)
                throw failure("Optimizer returned an invalid budget fraction", rawDiagnostic);
            fractions[i] = Math.max(0, Math.min(1, raw[i]));
            boundRepair += Math.abs(fractions[i] - raw[i]);
        }
        double clampedSum = Arrays.stream(fractions).sum();
        double budgetTolerance = Math.min(BUDGET_FRACTION_TOLERANCE, FEASIBILITY_REPAIR_CENTS / budget);
        // Check both raw and repaired feasibility, including aggregate bound noise.
        if (!Double.isFinite(sum) || Math.abs(sum - 1) > budgetTolerance
                        || Math.abs(clampedSum - 1) + boundRepair > budgetTolerance)
            throw failure("Optimizer did not satisfy the investment budget", rawDiagnostic + ", tolerance=" + budgetTolerance);
        for (int i = 0; i < count; i++) fractions[i] /= clampedSum;

        double[] residual = residual(input, fractions, budget);
        double objective = squaredNorm(residual);
        double minGradient = Double.POSITIVE_INFINITY, meanGradient = 0, gradientScale = 1;
        for (int i = 0; i < count; i++)
        {
            double gradient = 0;
            for (int row = 0; row < residual.length; row++) gradient += 2 * input.effects()[row][i] * residual[row];
            minGradient = Math.min(minGradient, gradient);
            meanGradient += fractions[i] * gradient;
            gradientScale = Math.max(gradientScale, Math.abs(gradient));
        }
        // Convexity: F* >= max(0, F - gap). Thus min(F, gap) bounds the
        // possible objective improvement; convert half a Money cent in RMS to
        // the SAME budget-normalized squared-error units as the first-order gap.
        double gap = Math.max(0, meanGradient - minGradient);
        double checkedGap = Math.min(objective, gap);
        double norm = Math.sqrt(objective);
        double accuracy = Math.min(norm, CONTINUOUS_RMS_ACCURACY_CENTS * Math.sqrt(residual.length) / budget);
        double gapTolerance = accuracy * (2 * norm - accuracy)
                        + comparisonTolerance(gradientScale) * (count + residual.length);
        var diagnostics = new SolverDiagnostics(result.getState().name(), budget, sum, sum * budget,
                        result.getValue(), minimum, sum - 1, objective, gap, checkedGap, gapTolerance);
        if (!Double.isFinite(objective) || !Double.isFinite(gap) || checkedGap > gapTolerance)
            throw failure("New-money optimization failed its optimality check", diagnostics);

        long[] purchases = new long[count];
        long remaining = budget;
        BigDecimal decimalSum = Arrays.stream(fractions).mapToObj(BigDecimal::valueOf)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
        for (int i = 0; i < count; i++)
        {
            // Divide by the exact decimal sum before flooring. Double summation
            // drift cannot create an overspend, even at large supported budgets.
            purchases[i] = BigDecimal.valueOf(fractions[i]).multiply(BigDecimal.valueOf(budget))
                            .divide(decimalSum, 0, RoundingMode.FLOOR).longValueExact();
            remaining = Math.subtractExact(remaining, purchases[i]);
        }
        if (remaining < 0 || remaining >= count)
            throw failure("Optimizer rounding exceeded the cent reconciliation tolerance", diagnostics);
        double projectionBound = projectionRmsBound(input, budget, fractions, purchases, remaining);
        // Every cent chooses the best available PP-rounded objective. Ties within
        // floating evaluation precision prefer purchase size, then holdings/ID.
        while (remaining-- > 0)
        {
            int best = -1;
            double bestError = Double.POSITIVE_INFINITY;
            for (int i = 0; i < count; i++)
            {
                purchases[i]++;
                double error = checkedRms(roundedRmsError, purchases);
                purchases[i]--;
                double tolerance = comparisonTolerance(error);
                if (best < 0 || error < bestError - tolerance
                                || (Math.abs(error - bestError) <= tolerance && preferred(i, best, purchases, input)))
                { best = i; bestError = error; }
            }
            purchases[best]++;
        }
        purchases = consolidateEquivalentProfiles(input, purchases, roundedRmsError);
        var projection = validateProjection(input, budget, purchases, norm * budget / Math.sqrt(residual.length),
                        projectionBound, ppRoundingRmsBound, roundedRmsError);
        LOG.debug("New-money optimization: solver={}, projection={}", diagnostics, projection);
        return new Solution(purchases, gap, diagnostics, projection);
    }

    private static void validateInput(Inputs input, long budget)
    {
        if (input.ids().length == 0 || budget <= 0)
            throw new IllegalArgumentException("Positive budget and eligible vehicles required");
        if (input.deviation().length == 0 || input.effects().length != input.deviation().length
                        || Arrays.stream(input.deviation()).anyMatch(x -> !Double.isFinite(x))
                        || Arrays.stream(input.effects()).anyMatch(row -> row.length != input.ids().length
                                        || Arrays.stream(row).anyMatch(x -> !Double.isFinite(x))))
            throw new IllegalArgumentException("Invalid new-money optimization coefficients");
    }

    private static double[] residual(Inputs input, double[] fractions, long budget)
    {
        double[] residual = input.deviation().clone();
        for (int row = 0; row < residual.length; row++)
        {
            residual[row] /= budget;
            for (int i = 0; i < fractions.length; i++) residual[row] += input.effects()[row][i] * fractions[i];
        }
        return residual;
    }

    private static double squaredNorm(double[] vector)
    {
        return Arrays.stream(vector).map(x -> x * x).sum();
    }

    private static double comparisonTolerance(double scale)
    {
        return 8 * Math.ulp(Math.max(1, Math.abs(scale)));
    }

    private static double checkedRms(ToDoubleFunction<long[]> objective, long[] purchases)
    {
        double value = objective.applyAsDouble(purchases);
        if (!Double.isFinite(value) || value < 0)
            throw failure("Optimizer returned a non-finite or invalid projected objective", "roundedRms=" + value);
        return value;
    }

    // If k cents remain, each row's additional effect lies in [k min(C), k max(C)].
    // This bounds ALL possible greedy remainder placements without assuming that
    // a cent solution is globally optimal. Equivalent-profile consolidation has
    // the same affine effect and must also preserve the actual PP-rounded error.
    static double projectionRmsBound(Inputs input, long budget, double[] fractions, long[] floor, long remaining)
    {
        double squared = 0;
        for (double[] row : input.effects())
        {
            double floorChange = 0;
            for (int i = 0; i < floor.length; i++) floorChange += row[i] * (floor[i] - fractions[i] * budget);
            double low = floorChange + remaining * Arrays.stream(row).min().orElseThrow();
            double high = floorChange + remaining * Arrays.stream(row).max().orElseThrow();
            double bound = Math.max(Math.abs(low), Math.abs(high));
            squared += bound * bound;
        }
        return Math.sqrt(squared / input.effects().length);
    }

    static ProjectionDiagnostics validateProjection(Inputs input, long budget, long[] purchases, double continuousRms,
                    double centRmsBound, double ppRoundingRmsBound, ToDoubleFunction<long[]> roundedRmsError)
    {
        long sum = 0;
        for (long purchase : purchases)
        {
            if (purchase < 0) throw failure("Invalid monetary budget after optimization", "Negative purchase");
            sum = Math.addExact(sum, purchase);
        }
        if (sum != budget) throw failure("Invalid monetary budget after optimization", "moneySum=" + sum + ", budget=" + budget);
        double[] fractions = Arrays.stream(purchases).mapToDouble(x -> (double) x / budget).toArray();
        double relaxedObjective = squaredNorm(residual(input, fractions, budget));
        double relaxedRms = Math.sqrt(relaxedObjective / input.effects().length) * budget;
        double roundedRms = checkedRms(roundedRmsError, purchases);
        double allowed = centRmsBound + ppRoundingRmsBound;
        var diagnostics = new ProjectionDiagnostics(sum, relaxedObjective, roundedRms, roundedRms - continuousRms, allowed);
        double evaluationScale = Math.max(budget, Arrays.stream(input.deviation()).map(Math::abs).max().orElseThrow());
        double numericTolerance = comparisonTolerance(Math.max(evaluationScale, Math.max(roundedRms, continuousRms)))
                        * (input.ids().length + input.effects().length);
        if (!Double.isFinite(relaxedRms) || relaxedRms - continuousRms > centRmsBound + numericTolerance
                        || roundedRms - continuousRms > allowed + numericTolerance)
            throw failure("New-money optimization failed its cent projection check", diagnostics);
        return diagnostics;
    }

    private static IllegalArgumentException failure(String message, Object diagnostics)
    {
        // UI receives only the concise message; logs retain numbers, never IDs,
        // security names, transactions or the user's full solver input matrix.
        LOG.warn("{}: {}", message, diagnostics);
        return new IllegalArgumentException(message);
    }

    static long[] consolidateEquivalentProfiles(Inputs input, long[] purchases, ToDoubleFunction<long[]> roundedRmsError)
    {
        int count = purchases.length;
        // Conservative secondary preference: consolidate only identical full
        // classification exposure profiles, and only if PP-rounded RMS error
        // does not increase beyond floating-point evaluation precision.
        Map<String, List<Integer>> interchangeable = new LinkedHashMap<>();
        for (int i = 0; i < count; i++)
        {
            long[] profile = new long[input.exposure().length];
            for (int row = 0; row < profile.length; row++) profile[row] = input.exposure()[row][i];
            interchangeable.computeIfAbsent(Arrays.toString(profile), key -> new ArrayList<>()).add(i);
        }
        for (var group : interchangeable.values())
        {
            int chosen = group.stream().min((a, b) -> {
                int holding = Long.compare(input.holdings()[b], input.holdings()[a]);
                return holding != 0 ? holding : input.ids()[a].compareTo(input.ids()[b]);
            }).orElseThrow();
            long[] candidate = purchases.clone();
            long sum = 0;
            for (int i : group) { sum += candidate[i]; candidate[i] = 0; }
            candidate[chosen] = sum;
            double current = checkedRms(roundedRmsError, purchases);
            if (checkedRms(roundedRmsError, candidate) <= current + comparisonTolerance(current))
                purchases = candidate;
        }
        return purchases;
    }

    private static boolean preferred(int i, int previous, long[] purchases, Inputs input)
    {
        if (previous < 0) return true;
        if (purchases[i] != purchases[previous]) return purchases[i] > purchases[previous];
        if (input.holdings()[i] != input.holdings()[previous]) return input.holdings()[i] > input.holdings()[previous];
        return input.ids()[i].compareTo(input.ids()[previous]) < 0;
    }
}
