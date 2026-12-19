package name.abuchen.portfolio.headless;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import name.abuchen.portfolio.headless.ApiDtos.ClassificationProjection;
import name.abuchen.portfolio.headless.ApiDtos.CombinedTargetImpact;
import name.abuchen.portfolio.headless.ApiDtos.MoneyValue;
import name.abuchen.portfolio.headless.ApiDtos.NewMoneyStatus;
import name.abuchen.portfolio.headless.ApiDtos.NewMoneySummary;
import name.abuchen.portfolio.headless.ApiDtos.RebalanceAdjustment;
import name.abuchen.portfolio.headless.ApiDtos.RebalanceCompatibility;
import name.abuchen.portfolio.headless.ApiDtos.RebalanceMode;
import name.abuchen.portfolio.headless.ApiDtos.RebalancePreview;
import name.abuchen.portfolio.headless.ApiDtos.RebalanceSolverStatus;
import name.abuchen.portfolio.headless.ApiDtos.TargetImpact;
import name.abuchen.portfolio.headless.ApiDtos.TaxonomyImpact;
import name.abuchen.portfolio.headless.ApiDtos.TaxonomySelection;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.InvestmentVehicle;
import name.abuchen.portfolio.model.Taxonomy;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.snapshot.ClientSnapshot;

/** One weighted QP over canonical PP allocations, with precompiled Money projections. */
final class MultiTaxonomyNewMoneyAllocation
{
    record Selected(TaxonomySelection selection, Taxonomy taxonomy, TaxonomyAllocation allocation, String exclusion) {}

    private static final class Dimension
    {
        final Selected selected;
        final boolean[] relevant;
        final int count;
        double weight;
        TaxonomyAllocation.PurchaseProjection projection;
        TaxonomyAllocation.PurchaseEffects effects;

        Dimension(Selected selected)
        {
            this.selected = selected;
            var nodes = new ArrayList<>(selected.allocation.nodes.values());
            relevant = new boolean[nodes.size()];
            // Exclude the tautological root and empty zero-target branches. A node
            // participates if its entire target path is positive OR its subtree has
            // positive assignments. Zero targets with actual exposure still matter.
            Map<String, Boolean> targetPath = new LinkedHashMap<>();
            int n = 0;
            for (int row = 0; row < nodes.size(); row++)
            {
                var node = nodes.get(row);
                boolean target = node.classification.getWeight() > 0
                                && (node.parentId == null || targetPath.get(node.parentId));
                targetPath.put(node.classification.getId(), target);
                relevant[row] = row != 0 && (target || assigned(node));
                if (relevant[row]) n++;
            }
            count = n;
        }

        private static boolean assigned(TaxonomyAllocation.Node node)
        {
            return node.assignments.stream().anyMatch(c -> c.assignment().getWeight() > 0)
                            || node.children.stream().anyMatch(Dimension::assigned);
        }

        double squared(TaxonomyAllocation.Projected values)
        {
            double sum = 0;
            for (int row = 0; row < relevant.length; row++)
                if (relevant[row]) sum += Math.pow((double) values.actual()[row] - values.target()[row], 2);
            return sum / count;
        }
    }

    private final ClientSnapshot snapshot;
    private final List<Selected> selected;
    private final List<Dimension> active = new ArrayList<>();
    private final List<InvestmentVehicle> vehicles;
    private final NewMoneyCandidateUniverse universe;
    private final List<String> warnings = new ArrayList<>();
    private final List<String> valuationWarnings;

    MultiTaxonomyNewMoneyAllocation(Client client, ClientSnapshot snapshot, List<Selected> selected, List<String> valuationWarnings)
    {
        this(client, snapshot, selected, valuationWarnings, ApiDtos.CandidatePolicy.ALL_SECURITIES);
    }

    MultiTaxonomyNewMoneyAllocation(Client client, ClientSnapshot snapshot, List<Selected> selected,
                    List<String> valuationWarnings, ApiDtos.CandidatePolicy policy)
    {
        this.snapshot = snapshot;
        this.valuationWarnings = valuationWarnings;
        this.selected = new ArrayList<>();
        var exclusionWarnings = new ArrayList<String>();
        for (Selected item : selected)
        {
            String exclusion = item.exclusion;
            if (exclusion == null && !item.allocation.warnings.isEmpty())
                exclusion = String.join("; ", item.allocation.warnings);
            if (exclusion == null)
            {
                var dimension = new Dimension(item);
                if (dimension.count == 0) exclusion = "No relevant target classifications";
                else active.add(dimension);
            }
            this.selected.add(new Selected(item.selection, item.taxonomy, item.allocation, exclusion));
            if (exclusion != null)
                exclusionWarnings.add(item.selection.taxonomy().displayName + " excluded: " + exclusion);
        }
        if (active.isEmpty())
            throw new IllegalArgumentException("No valid active taxonomy remains. " + String.join("; ", exclusionWarnings));
        double totalWeight = active.stream().mapToInt(d -> d.selected.selection.priority().weight).sum();
        active.forEach(d -> d.weight = d.selected.selection.priority().weight / totalWeight);
        // Preserve the existing assigned/held/explicit-opt-in policy. Union eligible
        // assignments, but honor an exclusion in ANY active taxonomy.
        var existingCandidates = active.stream().flatMap(d -> NewMoneyAllocation.existingCandidates(d.selected.taxonomy, snapshot,
                        d.selected.allocation).stream()).distinct()
                        .filter(v -> active.stream().allMatch(d -> d.selected.taxonomy.isUsedForRebalancing(v)))
                        .sorted(Comparator.comparing(InvestmentVehicle::getUUID)).toList();
        universe = new NewMoneyCandidateUniverse(client, snapshot, active.stream().map(d -> d.selected.taxonomy).toList(),
                        existingCandidates, policy);
        vehicles = universe.vehicles();
        for (Dimension d : active)
        {
            d.projection = d.selected.allocation.new PurchaseProjection(vehicles);
            d.effects = d.selected.allocation.purchaseEffects(vehicles);
        }
        warnings.addAll(valuationWarnings);
        if (active.stream().anyMatch(d -> d.selected.selection.taxonomy() == AutomaticTaxonomy.COUNTRY)
                        && active.stream().anyMatch(d -> d.selected.selection.taxonomy() == AutomaticTaxonomy.REGION))
            warnings.add("Country and Region overlap geographically, so using both gives geography more influence.");
    }

    RebalancePreview preview(Money amount)
    {
        long current = snapshot.getMonetaryAssets().getAmount();
        long projected;
        try { projected = Math.addExact(current, amount.getAmount()); }
        catch (ArithmeticException e) { throw new IllegalArgumentException("Projected portfolio exceeds Money range", e); }
        if (amount.getAmount() <= 0) throw new IllegalArgumentException("New investment amount must be positive");
        if (current < 0 || projected > Long.MAX_VALUE / 10000
                        || snapshot.getPositionsByVehicle().values().stream().anyMatch(p ->
                                        Math.abs((double) p.getValuation().getAmount()) + amount.getAmount() > Long.MAX_VALUE / 10000))
            throw new IllegalArgumentException("Portfolio outside supported new-money valuation range");
        if (!valuationWarnings.isEmpty()) return result(amount, new long[vehicles.size()], NewMoneyStatus.INVALID_ALLOCATION, null);
        if (vehicles.isEmpty())
        {
            warnings.add("No eligible assigned investment vehicles are available for the active taxonomies.");
            return result(amount, new long[0], NewMoneyStatus.NO_ELIGIBLE_VEHICLES, null);
        }
        int rows = active.stream().mapToInt(d -> d.relevant.length).sum();
        var scales = new LinkedHashMap<String, double[]>();
        double[] deviation = new double[rows];
        int offset = 0;
        for (Dimension d : active)
        {
            double[] scale = new double[d.relevant.length];
            int row = 0;
            for (var node : d.selected.allocation.nodes.values())
            {
                // The existing solver reports RMS over all rows. Multiplying by
                // sqrt(rows*w/n) makes that RMS exactly the combined Money RMS.
                scale[row] = d.relevant[row] ? Math.sqrt(rows * d.weight / d.count) : 0;
                deviation[offset++] = (double) node.actual.getAmount() - node.target.getAmount();
                row++;
            }
            scales.put(d.selected.taxonomy.getId(), scale);
        }
        List<CandidateInvestment> candidates = new ArrayList<>();
        for (int i = 0; i < vehicles.size(); i++)
        {
            var exposures = new LinkedHashMap<String, CandidateInvestment.Exposure>();
            for (Dimension d : active)
            {
                long[] exposure = new long[d.relevant.length];
                double[] effect = new double[exposure.length];
                for (int row = 0; row < exposure.length; row++)
                {
                    exposure[row] = d.effects.exposure()[row][i];
                    effect[row] = d.effects.deviation()[row][i];
                }
                exposures.put(d.selected.taxonomy.getId(), new CandidateInvestment.Exposure(exposure, effect));
            }
            var vehicle = vehicles.get(i);
            var position = snapshot.getPositionsByVehicle().get(vehicle);
            candidates.add(new CandidateInvestment(vehicle.getUUID(), position == null ? 0 : position.getValuation().getAmount(), exposures));
        }
        double roundingBound = Math.sqrt(active.stream().mapToDouble(d ->
                        d.weight * d.projection.roundingSquaredBound(d.relevant) / d.count).sum());
        try
        {
            var solution = new NewMoneyAllocationOptimizer().solve(candidates, deviation, scales, amount.getAmount(),
                            this::combinedMoneyRms, roundingBound);
            double before = combinedMoneyRms(new long[vehicles.size()]);
            double after = combinedMoneyRms(solution.purchases());
            // A fixed full-spend budget cannot always improve an already balanced
            // or restricted portfolio. Never label that case a successful improvement.
            if (current > 0 && after / projected >= before / current - 1e-12)
            {
                warnings.add("No improving full-budget purchase proposal was found for these targets and eligible vehicles.");
                return result(amount, new long[vehicles.size()], NewMoneyStatus.NO_IMPROVEMENT, solution.optimalityGap());
            }
            return result(amount, solution.purchases(), NewMoneyStatus.OPTIMIZED, solution.optimalityGap());
        }
        catch (IllegalArgumentException e)
        {
            warnings.add(e.getMessage());
            return result(amount, new long[vehicles.size()], NewMoneyStatus.NUMERICAL_FAILURE, null);
        }
    }

    private double combinedMoneyRms(long[] purchases)
    {
        return Math.sqrt(combinedMoneySquared(purchases));
    }

    private double combinedMoneySquared(long[] purchases)
    {
        return active.stream().mapToDouble(d -> d.weight * d.squared(d.projection.project(purchases))).sum();
    }

    private RebalancePreview result(Money requested, long[] purchases, NewMoneyStatus status, Double gap)
    {
        long allocated = Arrays.stream(purchases).sum();
        long current = snapshot.getMonetaryAssets().getAmount(), projected = current + allocated;
        List<RebalanceAdjustment> adjustments = new ArrayList<>();
        for (int i = 0; i < purchases.length; i++)
            if (purchases[i] > 0)
            {
                var vehicle = vehicles.get(i);
                adjustments.add(new RebalanceAdjustment(vehicle.getUUID(), vehicle instanceof Account ? "ACCOUNT" : "SECURITY",
                                vehicle.getName(), money(purchases[i]), null, null));
            }
        List<TaxonomyImpact> impacts = new ArrayList<>();
        boolean exact = status == NewMoneyStatus.OPTIMIZED;
        for (Selected item : selected)
        {
            if (item.exclusion != null)
            {
                impacts.add(new TaxonomyImpact(item.selection.taxonomy(), item.taxonomy == null ? null : item.taxonomy.getId(),
                                item.selection.taxonomy().displayName, item.selection.priority(), 0, 0,
                                null, null, null, null, TargetImpact.EXCLUDED, item.exclusion, List.of()));
                continue;
            }
            Dimension d = active.stream().filter(a -> a.selected.selection.taxonomy() == item.selection.taxonomy()).findFirst().orElseThrow();
            var before = d.projection.project(new long[vehicles.size()]);
            var after = d.projection.project(purchases);
            BigDecimal errorBefore = ratio(Math.sqrt(d.squared(before)), current);
            BigDecimal errorAfter = ratio(Math.sqrt(d.squared(after)), projected);
            BigDecimal improvement = difference(errorBefore, errorAfter);
            List<ClassificationProjection> classifications = new ArrayList<>();
            int row = 0;
            for (var node : item.allocation.nodes.values())
            {
                if (d.relevant[row])
                {
                    long a = before.actual()[row], t = before.target()[row], b = after.actual()[row], u = after.target()[row];
                    exact &= Math.abs((double) b - u) <= 1;
                    classifications.add(new ClassificationProjection(node.classification.getId(), node.classification.getName(), node.parentId,
                                    money(a), money(t), money(b), money(u), ratio(a, current), ratio(t, current),
                                    ratio(b, projected), ratio(u, projected), ratio((double) a - t, current), ratio((double) b - u, projected)));
                }
                row++;
            }
            impacts.add(new TaxonomyImpact(item.selection.taxonomy(), item.taxonomy.getId(), item.taxonomy.getName(),
                            item.selection.priority(), d.weight, d.count, errorBefore, errorAfter, improvement,
                            relative(improvement, errorBefore), impact(improvement), null, classifications));
        }
        BigDecimal before = ratio(combinedMoneyRms(new long[vehicles.size()]), current);
        BigDecimal after = ratio(combinedMoneyRms(purchases), projected);
        BigDecimal squaredBefore = current == 0 ? null : BigDecimal.valueOf(combinedMoneySquared(new long[vehicles.size()]) / Math.pow(current, 2));
        BigDecimal squaredAfter = projected == 0 ? null : BigDecimal.valueOf(combinedMoneySquared(purchases) / Math.pow(projected, 2));
        BigDecimal improvement = difference(squaredBefore, squaredAfter);
        var combined = new CombinedTargetImpact(squaredBefore, squaredAfter, improvement, relative(improvement, squaredBefore));
        var first = active.getFirst();
        var firstAfter = first.projection.project(purchases);
        var summary = new NewMoneySummary(status, "WEIGHTED_MEAN_SQUARED_TAXONOMY_DEVIATION_TOTAL_RELATIVE", money(allocated),
                        money(projected), money(firstAfter.unassigned()), before, after, difference(before, after), exact,
                        adjustments.size(), gap, List.of(), List.copyOf(impacts), combined)
                        .withCandidates(universe.summary(), active.stream().flatMap(d ->
                                        universe.missing(d.selected.taxonomy, d.selected.allocation, current).stream()).toList());
        return new RebalancePreview(first.selected.taxonomy.getId(), first.selected.taxonomy.getName(), snapshot.getTime(),
                        money(requested.getAmount()), money(current), money(first.selected.allocation.root.actual.getAmount()),
                        money(first.selected.allocation.unassignedValue.getAmount()),
                        status == NewMoneyStatus.OPTIMIZED ? RebalanceSolverStatus.OPTIMIZED : RebalanceSolverStatus.UNSUPPORTED,
                        List.copyOf(adjustments), money(allocated), money(0), money(allocated), money(requested.getAmount() - allocated),
                        false, false, false, RebalanceCompatibility.BUY_ONLY_COMPATIBLE, List.copyOf(warnings), RebalanceMode.INVEST_NEW_MONEY, summary);
    }

    private MoneyValue money(long value) { return PortfolioService.moneyValue(Money.of(snapshot.getCurrencyCode(), value)); }
    private static BigDecimal ratio(double value, long total) { return total == 0 ? null : BigDecimal.valueOf(value / total); }
    private static BigDecimal difference(BigDecimal before, BigDecimal after) { return before == null || after == null ? null : before.subtract(after); }
    private static BigDecimal relative(BigDecimal improvement, BigDecimal before)
    {
        return before == null || before.signum() == 0 || improvement == null ? null
                        : improvement.divide(before, java.math.MathContext.DECIMAL64);
    }
    private static TargetImpact impact(BigDecimal improvement)
    {
        return improvement == null ? TargetImpact.UNAVAILABLE : improvement.abs().doubleValue() <= 1e-12 ? TargetImpact.UNCHANGED
                        : improvement.signum() > 0 ? TargetImpact.IMPROVED : TargetImpact.WORSENED;
    }
}
