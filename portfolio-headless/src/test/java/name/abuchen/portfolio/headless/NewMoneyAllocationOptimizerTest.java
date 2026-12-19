package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.Random;

import org.junit.jupiter.api.Test;

/** Tests the constrained solver independently of PP or its unconstrained rebalancer. */
class NewMoneyAllocationOptimizerTest
{
    @Test
    void solvesInteriorLeastSquaresWithAnExactBudget()
    {
        var input = input(new double[] { -100, -300 }, new double[][] { { 1, 0 }, { 0, 1 } });
        assertThat(solve(input, 400)).containsExactly(100, 300);
    }

    @Test
    void nonnegativityIsAnOptimizationConstraintNotPostHocClamping()
    {
        // Without the bounds the answer would be -400 / +600. The constrained
        // optimum is on the boundary, and still spends exactly 200.
        var input = input(new double[] { 400, -600 }, new double[][] { { 1, 0 }, { 0, 1 } });
        assertThat(solve(input, 200)).containsExactly(0, 200);
    }

    @Test
    void manyCoupledTwoVehicleProblemsMatchIndependentAnalyticSimplexMinimum()
    {
        var random = new Random(90210);
        for (int example = 0; example < 50; example++)
        {
            double[][] c = new double[4][2];
            double[] b = new double[4];
            double numerator = 0, denominator = 0;
            long budget = 200000;
            for (int r = 0; r < 4; r++)
            {
                c[r][0] = random.nextDouble() - .5; c[r][1] = random.nextDouble() - .5;
                b[r] = (random.nextDouble() - .5) * 1000000;
                double slope = c[r][0] - c[r][1];
                numerator += slope * (b[r] + c[r][1] * budget);
                denominator += slope * slope;
            }
            double expected = Math.max(0, Math.min(budget, -numerator / denominator));
            long[] purchases = solve(input(b, c), budget);
            assertThat((double) purchases[0]).isCloseTo(expected, org.assertj.core.data.Offset.offset(1d));
            assertThat(Arrays.stream(purchases).sum()).isEqualTo(budget);
        }
    }

    @Test
    void sparsePreferenceNeverCombinesDifferentProfilesThatImproveTargetFit()
    {
        var input = input(new double[] { 0, 0 }, new double[][] { { 1, 0 }, { 0, 1 } });
        assertThat(solve(input, 100)).containsExactly(50, 50);
    }

    @Test
    void identicalProfilesConsolidateByHoldingsThenUuidIndependentOfInputOrder()
    {
        var input = new NewMoneyAllocationOptimizer.Inputs(new double[] { 0 }, new double[][] { { 1, 1, 1 } },
                        new long[][] { { 10000, 10000, 10000 } }, new long[] { 50, 100, 100 }, new String[] { "a", "c", "b" });
        assertThat(solve(input, 200000)).containsExactly(0, 0, 200000);
        var permuted = new NewMoneyAllocationOptimizer.Inputs(input.deviation(), input.effects(), input.exposure(),
                        new long[] { 100, 50, 100 }, new String[] { "b", "a", "c" });
        assertThat(solve(permuted, 200000)).containsExactly(200000, 0, 0);
    }

    @Test
    void sparseConsolidationIsRejectedWhenRoundedProjectionWouldGetWorse()
    {
        var input = new NewMoneyAllocationOptimizer.Inputs(new double[] { 0 }, new double[][] { { 1, 1 } },
                        new long[][] { { 5000, 5000 } }, new long[] { 100, 0 }, new String[] { "a", "b" });
        var purchases = NewMoneyAllocationOptimizer.consolidateEquivalentProfiles(input, new long[] { 50, 50 },
                        x -> x[0] == 0 || x[1] == 0 ? 1 : 0);
        assertThat(purchases).containsExactly(50, 50);
    }

    @Test
    void validatesPositiveBudgetAndNonemptyUniverse()
    {
        var input = input(new double[] { 0 }, new double[][] { { 1 } });
        assertThatThrownBy(() -> solve(input, 0)).hasMessageContaining("Positive budget");
        assertThatThrownBy(() -> solve(input(new double[0], new double[0][0]), 100)).hasMessageContaining("eligible");
    }

    @Test
    void rankDeficientProfilesPreserveBudgetAcrossVehiclePermutations()
    {
        for (int overweight = 0; overweight < 41; overweight++)
        {
            double[][] effects = new double[3][41];
            for (int i = 0; i < 41; i++)
            {
                effects[1][i] = i == overweight ? .5 : -.5;
                effects[2][i] = -effects[1][i];
            }
            var input = input(new double[] { 0, 44800000, -44800000 }, effects);
            long[] purchases = solve(input, 200000);
            assertThat(Arrays.stream(purchases).sum()).isEqualTo(200000);
            assertThat(purchases[overweight]).isZero();
        }
    }

    @Test
    void tinyBudgetResidualFromOriginalSplitAssignmentFailureIsRepairedExactly()
    {
        var input = input(new double[] { 0, 0, 560, -560 },
                        new double[][] { { 0, 0 }, { 0, 0 }, { -.12, .08 }, { .12, -.08 } });
        var solution = finish(input, 10001, .67997199801684, .32002799002596);
        assertThat(solution.solver().rawFractionSum()).isLessThan(1 - 1e-8);
        assertThat(solution.projection().moneySum()).isEqualTo(10001);
        assertThat(solution.purchases()).containsExactly(6800, 3201);
    }

    @Test
    void tinyNegativeSolverNoiseIsRepairedButMaterialViolationsStillFail()
    {
        var input = input(new double[] { 400, -600 }, new double[][] { { 1, 0 }, { 0, 1 } });
        assertThat(finish(input, 200, -5e-12, 1 + 5e-12).purchases()).containsExactly(0, 200);
        assertThatThrownBy(() -> finish(input, 200, -1e-5, 1 + 1e-5)).hasMessageContaining("invalid budget fraction");
        assertThatThrownBy(() -> finish(input, 200, .4, .5)).hasMessageContaining("investment budget");
        assertThatThrownBy(() -> finish(input, 200, Double.NaN, 1)).hasMessageContaining("invalid budget fraction");
        assertThatThrownBy(() -> finish(input, 200, Double.POSITIVE_INFINITY, 0)).hasMessageContaining("invalid budget fraction");
        // A small fraction can still represent materially missing Money at scale.
        assertThatThrownBy(() -> finish(input, 1000000000, .5, .5 - 1e-8)).hasMessageContaining("investment budget");
    }

    @Test
    void infeasibleStatusAndNonFiniteObjectivesAreRejected()
    {
        var input = input(new double[] { 0 }, new double[][] { { 1 } });
        assertThatThrownBy(() -> new NewMoneyAllocationOptimizer().finish(input, 100,
                        org.ojalgo.optimisation.Optimisation.Result.of(0, org.ojalgo.optimisation.Optimisation.State.INFEASIBLE, 1),
                        x -> 0, 0)).hasMessageContaining("did not converge");
        assertThatThrownBy(() -> new NewMoneyAllocationOptimizer().finish(input, 100,
                        org.ojalgo.optimisation.Optimisation.Result.of(Double.NaN, org.ojalgo.optimisation.Optimisation.State.OPTIMAL, 1),
                        x -> 0, 0)).hasMessageContaining("invalid objective");
        assertThatThrownBy(() -> new NewMoneyAllocationOptimizer().solve(input, 100, x -> Double.NaN))
                        .hasMessageContaining("projected objective");
    }

    @Test
    void materiallyNonOptimalContinuousAndCentSolutionsRemainRejected()
    {
        var input = input(new double[] { -10000, -30000 }, new double[][] { { 1, 0 }, { 0, 1 } });
        assertThatThrownBy(() -> finish(input, 40000, .75, .25)).hasMessageContaining("optimality check");
        assertThatThrownBy(() -> NewMoneyAllocationOptimizer.validateProjection(input, 40000,
                        new long[] { 20000, 20000 }, 0, 1, 0, x -> rms(input, x)))
                        .hasMessageContaining("cent projection check");
        assertThatThrownBy(() -> NewMoneyAllocationOptimizer.validateProjection(input, 40000,
                        new long[] { 10000, 30000 }, 0, 1, 1, x -> 100))
                        .hasMessageContaining("cent projection check");
        assertThatThrownBy(() -> NewMoneyAllocationOptimizer.validateProjection(input, 40000,
                        new long[] { 10000, 29999 }, 0, 1, 0, x -> rms(input, x)))
                        .hasMessageContaining("monetary budget");
    }

    @Test
    void manyRemainderCentsChooseTheBestAvailableObjectiveDeterministically()
    {
        int count = 64;
        double[][] effects = new double[count][count];
        for (int i = 0; i < count; i++) effects[i][i] = 1;
        var input = input(new double[count], effects);
        double[] raw = new double[count];
        Arrays.fill(raw, 1d / count);
        var solution = finish(input, 63, raw); // All 63 cents must be redistributed.
        assertThat(Arrays.stream(solution.purchases()).allMatch(x -> x >= 0 && x <= 1)).isTrue();
        assertThat(solution.projection().moneySum()).isEqualTo(63);
        assertThat(solution.projection().rmsDegradation()).isLessThan(.01);
        assertThat(finish(input, 63, raw).purchases()).containsExactly(solution.purchases());
        // Independent separable minimum: a second cent in one vehicle costs
        // more than a first cent in an unbought vehicle. Check the final ID tie.
        assertThat(Arrays.stream(solution.purchases()).filter(x -> x == 0).count()).isEqualTo(1);
        assertThat(solution.purchases()[9]).isZero(); // vehicle-9 sorts last.
    }

    @Test
    void acceptsTinySuboptimalWeightWhenMonetaryErrorIsBelowHalfACent()
    {
        long budget = 200000;
        var input = input(new double[] { budget }, new double[][] { { 1, 0 } });
        var solution = finish(input, budget, 0.000001, 0.999999);

        assertThat(solution.solver().gap()).isBetween(0.0000019, 0.0000021);
        assertThat(solution.purchases()).containsExactly(0, budget);
        assertThat(solution.projection().moneySum()).isEqualTo(budget);
        assertThat(solution.projection().rmsDegradation()).isLessThan(0.5);
        assertThat(solve(input, budget)).containsExactly(0, budget);
    }

    private static NewMoneyAllocationOptimizer.Solution finish(NewMoneyAllocationOptimizer.Inputs input, long budget, double... raw)
    {
        return new NewMoneyAllocationOptimizer().finish(input, budget,
                        org.ojalgo.optimisation.Optimisation.Result.of(0, org.ojalgo.optimisation.Optimisation.State.OPTIMAL, raw),
                        x -> rms(input, x), 0);
    }

    private static NewMoneyAllocationOptimizer.Inputs input(double[] b, double[][] c)
    {
        int count = c.length == 0 ? 0 : c[0].length;
        long[][] exposure = new long[count][count];
        String[] ids = new String[count];
        for (int i = 0; i < count; i++) { exposure[i][i] = 10000; ids[i] = "vehicle-" + i; }
        return new NewMoneyAllocationOptimizer.Inputs(b, c, exposure, new long[count], ids);
    }
    private static long[] solve(NewMoneyAllocationOptimizer.Inputs input, long budget)
    {
        return new NewMoneyAllocationOptimizer().solve(input, budget, x -> rms(input, x)).purchases();
    }

    private static double rms(NewMoneyAllocationOptimizer.Inputs input, long[] x)
    {
        double squared = 0;
        for (int r = 0; r < input.deviation().length; r++)
        {
            double error = input.deviation()[r];
            for (int i = 0; i < x.length; i++) error += input.effects()[r][i] * x[i];
            squared += error * error;
        }
        return Math.sqrt(squared / input.deviation().length);
    }
}
