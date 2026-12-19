package name.abuchen.portfolio.headless;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import name.abuchen.portfolio.model.Classification;
import name.abuchen.portfolio.model.Classification.Assignment;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.InvestmentVehicle;
import name.abuchen.portfolio.model.Taxonomy;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.snapshot.AssetPosition;
import name.abuchen.portfolio.snapshot.ClientSnapshot;

/**
 * Read-only adaptation of PP desktop TaxonomyModel.addUnassigned(),
 * visitActuals(), hasWeightError() and RecalculateTargetsAttachedModel.recalculate()
 * (upstream cde4fd6d0). No UI dependencies or rebalancing solver are needed.
 */
final class TaxonomyAllocation
{
    record Contribution(Assignment assignment, Money actual) {}

    static final class Node
    {
        final Classification classification;
        final String parentId;
        final List<Node> children = new ArrayList<>();
        final List<Contribution> assignments = new ArrayList<>();
        Money direct;
        Money actual;
        Money target;

        Node(Classification classification, String parentId)
        {
            this.classification = classification;
            this.parentId = parentId;
        }
    }

    final Node root;
    final Map<String, Node> nodes = new LinkedHashMap<>();
    final List<Contribution> unassigned = new ArrayList<>();
    final List<String> warnings = new ArrayList<>();
    final Money unassignedValue;
    private final Map<InvestmentVehicle, AssetPosition> positions;
    private final Map<InvestmentVehicle, Integer> assignedWeights = new LinkedHashMap<>();
    private final Money zero;
    private final Map<InvestmentVehicle, Money> purchases;
    private final boolean hasTargets;

    TaxonomyAllocation(Client client, Taxonomy taxonomy, ClientSnapshot snapshot)
    {
        this(client, taxonomy, snapshot, Map.of());
    }

    TaxonomyAllocation(Client client, Taxonomy taxonomy, ClientSnapshot snapshot, boolean hasTargets)
    {
        this(client, taxonomy, snapshot, Map.of(), hasTargets);
    }

    /** Revalue hypothetical purchases in reporting currency; never mutate Client or snapshot. */
    TaxonomyAllocation(Client client, Taxonomy taxonomy, ClientSnapshot snapshot, Map<InvestmentVehicle, Money> purchases)
    {
        this(client, taxonomy, snapshot, purchases, true);
    }

    private TaxonomyAllocation(Client client, Taxonomy taxonomy, ClientSnapshot snapshot,
                    Map<InvestmentVehicle, Money> purchases, boolean hasTargets)
    {
        this.purchases = Map.copyOf(purchases);
        this.hasTargets = hasTargets;
        positions = snapshot.getPositionsByVehicle();
        zero = Money.of(snapshot.getCurrencyCode(), 0);
        client.getSecurities().forEach(vehicle -> assignedWeights.put(vehicle, 0));
        client.getAccounts().forEach(vehicle -> assignedWeights.put(vehicle, 0));
        root = build(taxonomy.getRoot(), null);

        // TaxonomyModel.addUnassigned(): missing exposure becomes a synthetic
        // assignment. Overassigned vehicles are warned about, never normalized.
        assignedWeights.forEach((vehicle, weight) -> {
            if (weight > Classification.ONE_HUNDRED_PERCENT)
                warnings.add("Assignment weights exceed 100% for " + vehicle.getName()); //$NON-NLS-1$
            if (weight < Classification.ONE_HUNDRED_PERCENT)
                unassigned.add(contribution(new Assignment(vehicle, Classification.ONE_HUNDRED_PERCENT - weight)));
        });
        unassigned.sort(Comparator.comparing(c -> c.assignment().getInvestmentVehicle().getName(),
                        String.CASE_INSENSITIVE_ORDER));
        unassignedValue = unassigned.stream().map(Contribution::actual).reduce(zero, Money::add);

        // PP's virtual root actual is the sum of classified and unassigned
        // assignment actuals, NOT snapshot monetary assets. Its target subtracts
        // unassigned actuals, leaving root.actual (including assignment rounding).
        // The taxonomy root is itself a child of that virtual root, so its stored
        // weight is applied even when invalid; do not silently force it to 100%.
        if (hasTargets)
        {
            if (root.classification.getWeight() != Classification.ONE_HUNDRED_PERCENT)
                warnings.add("Taxonomy root target weight must be 100%"); //$NON-NLS-1$
            assignTargets(root, weighted(root.actual, root.classification.getWeight()));
        }
    }

    private Node build(Classification classification, Classification parent)
    {
        if (classification == null || nodes.containsKey(classification.getId()))
            throw new IllegalArgumentException("Inconsistent taxonomy structure: missing, repeated or cyclic classification"); //$NON-NLS-1$
        Node node = new Node(classification, parent == null ? null : parent.getId());
        nodes.put(classification.getId(), node);
        if (classification.getParent() != parent)
            warnings.add("Inconsistent classification parent for " + classification.getName()); //$NON-NLS-1$
        if (hasTargets && (classification.getWeight() < 0 || classification.getWeight() > Classification.ONE_HUNDRED_PERCENT))
            warnings.add("Target weight outside 0–100% for " + classification.getName()); //$NON-NLS-1$
        // TaxonomyModel.hasWeightError(): every classification sibling group
        // must total 100%. Leaves have no sibling group to validate here.
        if (hasTargets && !classification.getChildren().isEmpty()
                        && classification.getChildrenWeight() != Classification.ONE_HUNDRED_PERCENT)
            warnings.add("Child target weights must total 100% for " + classification.getName()); //$NON-NLS-1$
        classification.getChildren().stream().sorted(Comparator.comparingInt(Classification::getRank))
                        .forEach(child -> node.children.add(build(child, classification)));

        for (Assignment assignment : classification.getAssignments())
        {
            InvestmentVehicle vehicle = assignment.getInvestmentVehicle();
            if (!assignedWeights.containsKey(vehicle))
                throw new IllegalArgumentException("Assignment references an investment vehicle outside the client"); //$NON-NLS-1$
            if (assignment.getWeight() < 0 || assignment.getWeight() > Classification.ONE_HUNDRED_PERCENT)
                warnings.add("Assignment weight outside 0–100% for " + vehicle.getName()); //$NON-NLS-1$
            assignedWeights.merge(vehicle, assignment.getWeight(), Math::addExact);
            node.assignments.add(contribution(assignment));
        }
        // TaxonomyModel.visitActuals(): round EACH assignment's converted money,
        // then sum assignment and classification children at EVERY tree level.
        node.direct = node.assignments.stream().map(Contribution::actual).reduce(zero, Money::add);
        node.actual = node.children.stream().map(child -> child.actual).reduce(node.direct, Money::add);
        return node;
    }

    private Contribution contribution(Assignment assignment)
    {
        AssetPosition position = positions.get(assignment.getInvestmentVehicle());
        Money valuation = position == null ? zero : position.getValuation();
        valuation = valuation.add(purchases.getOrDefault(assignment.getInvestmentVehicle(), zero));
        return new Contribution(assignment, weighted(valuation, assignment.getWeight()));
    }

    private void assignTargets(Node node, Money target)
    {
        // RecalculateTargetsAttachedModel.recalculate(): subtract direct
        // assignment ACTUALS before distributing to classification children.
        node.target = target;
        Money available = target.subtract(node.direct);
        for (Node child : node.children)
            assignTargets(child, weighted(available, child.classification.getWeight()));
    }

    record PurchaseEffects(double[][] deviation, long[][] exposure) {}

    record Projected(long[] actual, long[] target, long unassigned) {}

    /** Compiles this canonical allocation once; projection preserves per-assignment
     * Money rounding and the parent/direct target recursion without rebuilding trees. */
    final class PurchaseProjection
    {
        private record Part(int candidate, long current, int weight) {}
        private final List<Node> order = new ArrayList<>(nodes.values());
        private final int[] parents = new int[order.size()];
        private final List<List<Part>> parts = new ArrayList<>();
        private final List<Part> remainder;

        PurchaseProjection(List<InvestmentVehicle> vehicles)
        {
            for (int row = 0; row < order.size(); row++)
            {
                Node node = order.get(row);
                parents[row] = node.parentId == null ? -1 : order.indexOf(nodes.get(node.parentId));
                parts.add(compile(node.assignments, vehicles));
            }
            remainder = compile(unassigned, vehicles);
        }

        private List<Part> compile(List<Contribution> contributions, List<InvestmentVehicle> vehicles)
        {
            return contributions.stream().map(c -> {
                var vehicle = c.assignment().getInvestmentVehicle();
                var position = positions.get(vehicle);
                return new Part(vehicles.indexOf(vehicle), position == null ? 0 : position.getValuation().getAmount(),
                                c.assignment().getWeight());
            }).toList();
        }

        private long value(List<Part> contributions, long[] additions)
        {
            long sum = 0;
            for (Part part : contributions)
                sum += Math.round((part.current + (part.candidate < 0 ? 0 : additions[part.candidate]))
                                * part.weight / (double) Classification.ONE_HUNDRED_PERCENT);
            return sum;
        }

        Projected project(long[] additions)
        {
            long[] direct = new long[order.size()], actual = new long[order.size()], target = new long[order.size()];
            for (int row = 0; row < order.size(); row++) actual[row] = direct[row] = value(parts.get(row), additions);
            for (int row = order.size() - 1; row > 0; row--) actual[parents[row]] += actual[row];
            for (int row = 0; row < order.size(); row++)
            {
                long available = parents[row] < 0 ? actual[row] : target[parents[row]] - direct[parents[row]];
                target[row] = Math.round(available * order.get(row).classification.getWeight()
                                / (double) Classification.ONE_HUNDRED_PERCENT);
            }
            return new Projected(actual, target, value(remainder, additions));
        }

        double roundingSquaredBound(boolean[] relevant)
        {
            double[] direct = new double[order.size()], actual = new double[order.size()], target = new double[order.size()];
            for (int row = 0; row < order.size(); row++)
                actual[row] = direct[row] = parts.get(row).stream()
                                .filter(p -> p.candidate >= 0 && p.weight > 0 && p.weight < Classification.ONE_HUNDRED_PERCENT).count();
            for (int row = order.size() - 1; row > 0; row--) actual[parents[row]] += actual[row];
            double squared = 0;
            target[0] = actual[0];
            for (int row = 1; row < order.size(); row++)
            {
                double weight = order.get(row).classification.getWeight() / (double) Classification.ONE_HUNDRED_PERCENT;
                target[row] = weight * (target[parents[row]] + direct[parents[row]]) + (weight > 0 && weight < 1 ? 1 : 0);
                if (relevant[row]) squared += Math.pow(actual[row] + target[row], 2);
            }
            return squared;
        }
    }

    /**
     * Affine relaxation of the SAME target recursion for constrained optimization.
     * Each column is one reporting-currency minor unit added to a vehicle.
     * The constant is this allocation's PP-rounded actual minus target. Effects
     * relax only subsequent rounding; final purchases are projected above with
     * PP's per-assignment and recursive Money rounding, never with this matrix.
     */
    PurchaseEffects purchaseEffects(List<InvestmentVehicle> vehicles)
    {
        var order = new ArrayList<>(nodes.values());
        Map<Node, long[]> actual = new java.util.HashMap<>();
        Map<Node, long[]> direct = new java.util.HashMap<>();
        collectExposure(root, vehicles, actual, direct);
        double[][] deviations = new double[order.size()][vehicles.size()];
        long[][] exposure = new long[order.size()][vehicles.size()];
        double[] rootTarget = new double[vehicles.size()];
        for (int i = 0; i < vehicles.size(); i++)
            rootTarget[i] = actual.get(root)[i] / (double) Classification.ONE_HUNDRED_PERCENT
                            * root.classification.getWeight() / Classification.ONE_HUNDRED_PERCENT;
        collectTargetEffects(root, rootTarget, order, actual, direct, deviations, exposure);
        return new PurchaseEffects(deviations, exposure);
    }

    private void collectExposure(Node node, List<InvestmentVehicle> vehicles, Map<Node, long[]> actual, Map<Node, long[]> direct)
    {
        long[] own = new long[vehicles.size()];
        for (var contribution : node.assignments)
        {
            int index = vehicles.indexOf(contribution.assignment().getInvestmentVehicle());
            if (index >= 0) own[index] += contribution.assignment().getWeight();
        }
        direct.put(node, own);
        long[] sum = own.clone();
        for (Node child : node.children)
        {
            collectExposure(child, vehicles, actual, direct);
            for (int i = 0; i < sum.length; i++) sum[i] += actual.get(child)[i];
        }
        actual.put(node, sum);
    }

    private void collectTargetEffects(Node node, double[] target, List<Node> order, Map<Node, long[]> actual,
                    Map<Node, long[]> direct, double[][] deviations, long[][] exposure)
    {
        int row = order.indexOf(node);
        exposure[row] = actual.get(node).clone();
        for (int i = 0; i < target.length; i++)
            deviations[row][i] = actual.get(node)[i] / (double) Classification.ONE_HUNDRED_PERCENT - target[i];
        for (Node child : node.children)
        {
            double[] childTarget = new double[target.length];
            for (int i = 0; i < target.length; i++)
                childTarget[i] = (target[i] - direct.get(node)[i] / (double) Classification.ONE_HUNDRED_PERCENT)
                                * child.classification.getWeight() / Classification.ONE_HUNDRED_PERCENT;
            collectTargetEffects(child, childTarget, order, actual, direct, deviations, exposure);
        }
    }

    private static Money weighted(Money money, int weight)
    {
        // Deliberately retain PP's Math.round and scaled integer weight order.
        // Money.multiplyAndRound or rounding split positions is not equivalent.
        return Money.of(money.getCurrencyCode(),
                        Math.round(money.getAmount() * weight / (double) Classification.ONE_HUNDRED_PERCENT));
    }
}
