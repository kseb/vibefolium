package name.abuchen.portfolio.headless;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import name.abuchen.portfolio.headless.ApiDtos.ClassificationProjection;
import name.abuchen.portfolio.headless.ApiDtos.MoneyValue;
import name.abuchen.portfolio.headless.ApiDtos.NewMoneyStatus;
import name.abuchen.portfolio.headless.ApiDtos.NewMoneySummary;
import name.abuchen.portfolio.headless.ApiDtos.RebalanceAdjustment;
import name.abuchen.portfolio.headless.ApiDtos.RebalanceCompatibility;
import name.abuchen.portfolio.headless.ApiDtos.RebalanceMode;
import name.abuchen.portfolio.headless.ApiDtos.RebalancePreview;
import name.abuchen.portfolio.headless.ApiDtos.RebalanceSolverStatus;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.InvestmentVehicle;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.Taxonomy;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.snapshot.ClientSnapshot;

/** Bridges PP valuation/targets to the webapp-only optimizer, without portfolio writes. */
final class NewMoneyAllocation
{
    private final Client client;
    private final Taxonomy taxonomy;
    private final ClientSnapshot snapshot;
    private final TaxonomyAllocation before;
    private final List<String> warnings;
    private final List<InvestmentVehicle> vehicles;
    private final NewMoneyCandidateUniverse universe;

    NewMoneyAllocation(Client client, Taxonomy taxonomy, ClientSnapshot snapshot,
                    TaxonomyAllocation before, List<String> warnings)
    {
        this(client, taxonomy, snapshot, before, warnings, ApiDtos.CandidatePolicy.ALL_SECURITIES);
    }

    NewMoneyAllocation(Client client, Taxonomy taxonomy, ClientSnapshot snapshot,
                    TaxonomyAllocation before, List<String> warnings, ApiDtos.CandidatePolicy policy)
    {
        this.client = client;
        this.taxonomy = taxonomy;
        this.snapshot = snapshot;
        this.before = before;
        this.warnings = new ArrayList<>(warnings);
        universe = new NewMoneyCandidateUniverse(client, snapshot, List.of(taxonomy),
                        existingCandidates(taxonomy, snapshot, before), policy);
        vehicles = universe.vehicles();
    }

    static List<InvestmentVehicle> existingCandidates(Taxonomy taxonomy, ClientSnapshot snapshot, TaxonomyAllocation allocation)
    {
        return allocation.nodes.values().stream().flatMap(node -> node.assignments.stream())
                        .filter(c -> c.assignment().getWeight() > 0)
                        .map(c -> c.assignment().getInvestmentVehicle())
                        .filter(taxonomy::isUsedForRebalancing).filter(v -> eligiblePurchase(v, taxonomy, snapshot)).distinct()
                        .sorted(Comparator.comparing(InvestmentVehicle::getUUID)).toList();
    }

    private static boolean eligiblePurchase(InvestmentVehicle vehicle, Taxonomy taxonomy, ClientSnapshot snapshot)
    {
        if (vehicle.getUUID() == null || vehicle.getUUID().isBlank() || vehicle.getName() == null || vehicle.getName().isBlank())
            return false;
        if (vehicle instanceof Account account) return !account.isRetired();
        if (!(vehicle instanceof Security security) || security.isRetired() || security.getCurrencyCode() == null)
            return false;
        var position = snapshot.getPositionsByVehicle().get(security);
        boolean held = position != null && position.getPosition().getShares() > 0;
        // PP defaults inclusion to true, even for long-closed historical securities.
        // An absent flag is therefore not an explicit choice to buy an unheld asset.
        // Read the public Classification metadata using PP Taxonomy's existing key.
        boolean explicitlyIncluded = Boolean.TRUE.equals(taxonomy.getRoot().getData("rebalancing-included:" + security.getUUID()));
        return held || explicitlyIncluded;
    }

    RebalancePreview preview(Money amount)
    {
        if (amount.getAmount() <= 0) throw new IllegalArgumentException("New investment amount must be positive");
        // PP's weighted money implementation multiplies long amount by scaled
        // weight before rounding. Stay within that exact range, including new money.
        long projected;
        try { projected = Math.addExact(snapshot.getMonetaryAssets().getAmount(), amount.getAmount()); }
        catch (ArithmeticException e) { throw new IllegalArgumentException("Projected portfolio exceeds Money range", e); }
        if (snapshot.getMonetaryAssets().getAmount() < 0 || projected > Long.MAX_VALUE / 10000
                        || snapshot.getPositionsByVehicle().values().stream().anyMatch(p ->
                                        Math.abs((double) p.getValuation().getAmount()) + amount.getAmount() > Long.MAX_VALUE / 10000))
            throw new IllegalArgumentException("Portfolio outside supported new-money valuation range");
        if (!warnings.isEmpty())
            return result(amount, new long[vehicles.size()], before, NewMoneyStatus.INVALID_ALLOCATION, null);
        if (vehicles.isEmpty())
        {
            warnings.add("No eligible assigned investment vehicles are available for this taxonomy.");
            return result(amount, new long[0], before, NewMoneyStatus.NO_ELIGIBLE_VEHICLES, null);
        }
        var effects = before.purchaseEffects(vehicles);
        double[] deviation = before.nodes.values().stream()
                        .mapToDouble(n -> n.actual.getAmount() - n.target.getAmount()).toArray();
        long[] holdings = vehicles.stream().mapToLong(v -> {
            var position = snapshot.getPositionsByVehicle().get(v);
            return position == null ? 0 : position.getValuation().getAmount();
        }).toArray();
        var inputs = new NewMoneyAllocationOptimizer.Inputs(deviation, effects.deviation(), effects.exposure(), holdings,
                        vehicles.stream().map(InvestmentVehicle::getUUID).toArray(String[]::new));
        try
        {
            var solution = new NewMoneyAllocationOptimizer().solve(inputs, amount.getAmount(), x -> rms(project(x)), ppRoundingRmsBound());
            return result(amount, solution.purchases(), project(solution.purchases()), NewMoneyStatus.OPTIMIZED,
                            solution.optimalityGap());
        }
        catch (IllegalArgumentException e)
        {
            warnings.add(e.getMessage());
            return result(amount, new long[vehicles.size()], before, NewMoneyStatus.NUMERICAL_FAILURE, null);
        }
    }

    /** Bound PP's change in rounding error relative to the affine relaxation.
     * Each changed fractional assignment contributes at most one cent (difference
     * of two half-cent rounding errors). Propagate this through the same target
     * recursion; each fractional child target adds at most one further cent.
     */
    List<InvestmentVehicle> candidates() { return vehicles; }

    private double ppRoundingRmsBound()
    {
        Map<TaxonomyAllocation.Node, Double> direct = new LinkedHashMap<>();
        Map<TaxonomyAllocation.Node, Double> actual = new LinkedHashMap<>();
        collectRoundingBounds(before.root, direct, actual);
        double squared = targetRoundingBound(before.root, actual.get(before.root), direct, actual);
        return Math.sqrt(squared / before.nodes.size());
    }

    private double collectRoundingBounds(TaxonomyAllocation.Node node, Map<TaxonomyAllocation.Node, Double> direct,
                    Map<TaxonomyAllocation.Node, Double> actual)
    {
        double own = node.assignments.stream().filter(c -> vehicles.contains(c.assignment().getInvestmentVehicle()))
                        .filter(c -> c.assignment().getWeight() > 0
                                        && c.assignment().getWeight() < name.abuchen.portfolio.model.Classification.ONE_HUNDRED_PERCENT)
                        .count();
        direct.put(node, own);
        double total = own;
        for (var child : node.children) total += collectRoundingBounds(child, direct, actual);
        actual.put(node, total);
        return total;
    }

    private double targetRoundingBound(TaxonomyAllocation.Node node, double targetBound,
                    Map<TaxonomyAllocation.Node, Double> direct, Map<TaxonomyAllocation.Node, Double> actual)
    {
        // Root target equals its actual exactly for a validated taxonomy.
        double deviationBound = node == before.root ? 0 : actual.get(node) + targetBound;
        double squared = deviationBound * deviationBound;
        for (var child : node.children)
        {
            double weight = child.classification.getWeight()
                            / (double) name.abuchen.portfolio.model.Classification.ONE_HUNDRED_PERCENT;
            double childBound = weight * (targetBound + direct.get(node)) + (weight > 0 && weight < 1 ? 1 : 0);
            squared += targetRoundingBound(child, childBound, direct, actual);
        }
        return squared;
    }

    private TaxonomyAllocation project(long[] purchases)
    {
        Map<InvestmentVehicle, Money> additions = new LinkedHashMap<>();
        for (int i = 0; i < purchases.length; i++)
            if (purchases[i] != 0) additions.put(vehicles.get(i), Money.of(snapshot.getCurrencyCode(), purchases[i]));
        return new TaxonomyAllocation(client, taxonomy, snapshot, additions);
    }

    private RebalancePreview result(Money requested, long[] purchases, TaxonomyAllocation after,
                    NewMoneyStatus status, Double gap)
    {
        var adjustments = new ArrayList<RebalanceAdjustment>();
        long allocated = 0;
        for (int i = 0; i < purchases.length; i++)
        {
            if (purchases[i] == 0) continue;
            allocated = Math.addExact(allocated, purchases[i]);
            var vehicle = vehicles.get(i);
            adjustments.add(new RebalanceAdjustment(vehicle.getUUID(), vehicle instanceof Account ? "ACCOUNT" : "SECURITY",
                            vehicle.getName(), money(purchases[i]), null, null)); // PP solver flags do not apply.
        }
        long current = snapshot.getMonetaryAssets().getAmount();
        long projected = Math.addExact(current, allocated);
        BigDecimal errorBefore = error(before, current), errorAfter = error(after, projected);
        boolean exact = status == NewMoneyStatus.OPTIMIZED && after.nodes.values().stream()
                        .allMatch(n -> Math.abs((double) n.actual.getAmount() - n.target.getAmount()) <= 1);
        var classifications = before.nodes.values().stream().map(n -> {
            var next = after.nodes.get(n.classification.getId());
            return new ClassificationProjection(n.classification.getId(), n.classification.getName(), n.parentId,
                            money(n.actual.getAmount()), money(n.target.getAmount()), money(next.actual.getAmount()),
                            money(next.target.getAmount()), ratio(n.actual.getAmount(), current), ratio(n.target.getAmount(), current),
                            ratio(next.actual.getAmount(), projected), ratio(next.target.getAmount(), projected),
                            ratio(n.actual.getAmount() - n.target.getAmount(), current),
                            ratio(next.actual.getAmount() - next.target.getAmount(), projected));
        }).toList();
        var summary = new NewMoneySummary(status, "RMS_CLASSIFICATION_DEVIATION_TOTAL_RELATIVE", money(allocated), money(projected),
                        money(after.unassignedValue.getAmount()), errorBefore, errorAfter,
                        errorBefore == null || errorAfter == null ? null : errorBefore.subtract(errorAfter),
                        exact, adjustments.size(), gap, classifications)
                        .withCandidates(universe.summary(), universe.missing(taxonomy, before, current));
        return new RebalancePreview(taxonomy.getId(), taxonomy.getName(), snapshot.getTime(), money(requested.getAmount()),
                        money(current), money(before.root.actual.getAmount()), money(before.unassignedValue.getAmount()),
                        status == NewMoneyStatus.OPTIMIZED ? RebalanceSolverStatus.OPTIMIZED : RebalanceSolverStatus.UNSUPPORTED,
                        List.copyOf(adjustments), money(allocated), money(0), money(allocated), money(requested.getAmount() - allocated),
                        false, false, false, RebalanceCompatibility.BUY_ONLY_COMPATIBLE, List.copyOf(warnings),
                        RebalanceMode.INVEST_NEW_MONEY, summary);
    }

    private MoneyValue money(long amount) { return PortfolioService.moneyValue(Money.of(snapshot.getCurrencyCode(), amount)); }
    private static BigDecimal ratio(long value, long total)
    {
        return total == 0 ? null : BigDecimal.valueOf((double) value / total);
    }
    private static BigDecimal error(TaxonomyAllocation allocation, long total)
    {
        return total == 0 ? null : BigDecimal.valueOf(rms(allocation) / total);
    }
    private static double rms(TaxonomyAllocation allocation)
    {
        double squared = 0;
        for (var node : allocation.nodes.values())
        {
            double delta = (double) node.actual.getAmount() - node.target.getAmount();
            squared += delta * delta;
        }
        return Math.sqrt(squared / allocation.nodes.size());
    }
}
