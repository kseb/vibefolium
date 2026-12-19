package name.abuchen.portfolio.headless;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import name.abuchen.portfolio.headless.TaxonomyAllocation.Node;
import name.abuchen.portfolio.math.Rebalancer.FixedSumRebalancer;
import name.abuchen.portfolio.math.Rebalancer.RebalancingConstraint;
import name.abuchen.portfolio.math.Rebalancer.RebalancingSolution;
import name.abuchen.portfolio.model.Classification;
import name.abuchen.portfolio.model.InvestmentVehicle;
import name.abuchen.portfolio.model.Taxonomy;
import name.abuchen.portfolio.money.Money;

/**
 * Narrow adaptation of upstream cde4fd6d0 TaxonomyModel.rebalance(),
 * collectConstraints(), canBeRebalanced(), collectInvestmentVehicles(), addToMap().
 * Actuals/targets come exclusively from TaxonomyAllocation; PP solves unchanged.
 */
final class TaxonomyRebalancing
{
    private final Taxonomy taxonomy;

    TaxonomyRebalancing(Taxonomy taxonomy)
    {
        this.taxonomy = taxonomy;
    }

    RebalancingSolution solve(TaxonomyAllocation allocation, Money amount)
    {
        List<InvestmentVehicle> inexactDueToEmptyClassifications = new ArrayList<>();
        FixedSumRebalancer rebalancer = new FixedSumRebalancer(amount);
        collectConstraints(allocation.root, rebalancer, Collections.emptyMap(),
                        inexactDueToEmptyClassifications, Money.of(amount.getCurrencyCode(), 0), amount);
        RebalancingSolution solution = rebalancer.solve();
        solution.markAllAsInexact(inexactDueToEmptyClassifications);
        return solution;
    }

    private void collectConstraints(Node node, FixedSumRebalancer rebalancer,
                    Map<InvestmentVehicle, Double> investmentVehiclesInParentNodes,
                    List<? super InvestmentVehicle> inexactDueToEmptyClassifications,
                    Money unbalancedSumToHandle, Money amountToInvest)
    {
        double thisWeight = node.classification.getWeight() / (double) Classification.ONE_HUNDRED_PERCENT;
        Map<InvestmentVehicle, Double> newInvestmentVehiclesInParentNodes = new HashMap<>(investmentVehiclesInParentNodes);
        newInvestmentVehiclesInParentNodes.replaceAll((vehicle, weight) -> weight * thisWeight);
        for (var contribution : node.assignments)
        {
            var assignment = contribution.assignment();
            // Intentional correction to upstream: ancestor assignments must obey
            // the same exclusion flag as leaf assignments. Never let excluded
            // vehicles enter descendant equations (their actuals still count).
            if (taxonomy.isUsedForRebalancing(assignment.getInvestmentVehicle()))
                addToMap(newInvestmentVehiclesInParentNodes, assignment.getInvestmentVehicle(),
                                assignment.getWeight() / (double) Classification.ONE_HUNDRED_PERCENT);
        }

        Money unbalancedSum = unbalancedSumToHandle;
        List<Node> childrenToRebalance = new ArrayList<>();
        int rebalancableNodesWeight = 0;
        for (Node child : node.children)
        {
            if (canBeRebalanced(child))
            {
                childrenToRebalance.add(child);
                rebalancableNodesWeight += child.classification.getWeight();
            }
            else
            {
                unbalancedSum = unbalancedSum.add(child.target).subtract(child.actual);
            }
        }

        // PP otherwise divides by zero here and can pass NaN/Infinity through
        // monetary rounding. Reject an undefined equation rather than fabricate
        // a successful preview. This does not normalize inconsistent targets.
        if (!childrenToRebalance.isEmpty() && rebalancableNodesWeight == 0)
            throw new IllegalArgumentException("Rebalanceable child target weights sum to zero for " //$NON-NLS-1$
                            + node.classification.getName());
        for (Node child : childrenToRebalance)
        {
            double weightRatio = child.classification.getWeight() / (double) rebalancableNodesWeight;
            collectConstraints(child, rebalancer, new HashMap<>(newInvestmentVehiclesInParentNodes),
                            inexactDueToEmptyClassifications, unbalancedSum.multiplyAndRound(weightRatio),
                            amountToInvest.multiplyAndRound(weightRatio));
        }

        if (!unbalancedSum.isZero())
            for (Node child : childrenToRebalance)
                collectInvestmentVehicles(child, inexactDueToEmptyClassifications);

        if (childrenToRebalance.isEmpty())
        {
            Map<InvestmentVehicle, Double> equation = new HashMap<>();
            for (var contribution : node.assignments)
            {
                var assignment = contribution.assignment();
                if (taxonomy.isUsedForRebalancing(assignment.getInvestmentVehicle()))
                    addToMap(equation, assignment.getInvestmentVehicle(),
                                    assignment.getWeight() / (double) Classification.ONE_HUNDRED_PERCENT);
            }
            investmentVehiclesInParentNodes.forEach((vehicle, weight) -> addToMap(equation, vehicle, weight * thisWeight));
            rebalancer.addConstraint(new RebalancingConstraint(equation,
                            node.target.subtract(node.actual).add(unbalancedSumToHandle).add(amountToInvest)));
        }
    }

    private boolean canBeRebalanced(Node node)
    {
        return node.assignments.stream().anyMatch(c -> taxonomy.isUsedForRebalancing(c.assignment().getInvestmentVehicle()))
                        || node.children.stream().anyMatch(this::canBeRebalanced);
    }

    private void collectInvestmentVehicles(Node node, Collection<? super InvestmentVehicle> collection)
    {
        node.assignments.forEach(c -> collection.add(c.assignment().getInvestmentVehicle()));
        node.children.forEach(child -> collectInvestmentVehicles(child, collection));
    }

    private static void addToMap(Map<InvestmentVehicle, Double> map, InvestmentVehicle vehicle, double weight)
    {
        map.put(vehicle, map.getOrDefault(vehicle, 0d) + weight);
    }
}
