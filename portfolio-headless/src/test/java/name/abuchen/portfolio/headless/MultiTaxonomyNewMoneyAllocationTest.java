package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import name.abuchen.portfolio.headless.ApiDtos.MoneyValue;
import name.abuchen.portfolio.headless.ApiDtos.NewMoneyStatus;
import name.abuchen.portfolio.headless.ApiDtos.RebalanceMode;
import name.abuchen.portfolio.headless.ApiDtos.RebalancePreview;
import name.abuchen.portfolio.headless.ApiDtos.RebalancePreviewRequest;
import name.abuchen.portfolio.headless.ApiDtos.TargetImpact;
import name.abuchen.portfolio.headless.ApiDtos.TaxonomyImpact;
import name.abuchen.portfolio.headless.ApiDtos.TaxonomyPriority;
import name.abuchen.portfolio.headless.ApiDtos.TaxonomySelection;
import name.abuchen.portfolio.model.Classification;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientReconstruction;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.SecurityPrice;
import name.abuchen.portfolio.model.Taxonomy;
import name.abuchen.portfolio.model.Classification.Assignment;
import name.abuchen.portfolio.money.CurrencyConverterImpl;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.snapshot.ClientSnapshot;

class MultiTaxonomyNewMoneyAllocationTest
{
    @Test
    void regionOnlyHasSamePurchasesAsLegacyAndFullRebalanceIsUnchanged()
    {
        var f = new Fixture();
        f.conflict();
        var legacy = f.service().rebalancePreview(f.region.getId(), new RebalancePreviewRequest(f.money(10000), RebalanceMode.INVEST_NEW_MONEY, null, ApiDtos.CandidatePolicy.ALL_SECURITIES));
        var fullRequest = new RebalancePreviewRequest(f.money(10000), RebalanceMode.FULL_REBALANCE);
        var fullBefore = f.service().rebalancePreview(f.region.getId(), fullRequest);
        var multi = f.preview(10000, f.select(AutomaticTaxonomy.REGION, TaxonomyPriority.HIGH));
        budget(multi, 10000);
        assertThat(multi.adjustments()).isEqualTo(legacy.adjustments());
        assertThat(multi.optimization().exactTargetReachable()).isTrue();
        assertThat(f.service().rebalancePreview(f.region.getId(), fullRequest)).isEqualTo(fullBefore);
        // Removing the tautological root changes reported normalization, not the optimum.
        assertThat(multi.optimization().taxonomies().getFirst().relevantClassificationCount()).isEqualTo(2);
    }

    @Test
    void regionOnlyInteriorSplitSolutionMatchesLegacyNumerically()
    {
        var f = new Fixture();
        f.region = f.dimension(AutomaticTaxonomy.REGION, 6000, 6000, 2000);
        var legacy = f.service().rebalancePreview(f.region.getId(), new RebalancePreviewRequest(f.money(10000), RebalanceMode.INVEST_NEW_MONEY, null, ApiDtos.CandidatePolicy.ALL_SECURITIES));
        var multi = f.preview(10000, f.select(AutomaticTaxonomy.REGION, TaxonomyPriority.HIGH));
        budget(multi, 10000);
        assertThat(multi.adjustments()).isEqualTo(legacy.adjustments());
        assertThat(f.purchased(multi, f.a)).isEqualTo(5000);
        assertThat(f.purchased(multi, f.b)).isEqualTo(5000);
    }

    @Test
    void missingCurrentPricesRemainBlockingEvenForExcludedPurchaseVehicles()
    {
        var f = new Fixture(); f.conflict();
        f.holding.removeAllPrices();
        // PP can infer a fallback price from the most recent transaction; a
        // zero-quantity SELL leaves the holding open with no usable price.
        f.portfolio.addTransaction(new PortfolioTransaction(LocalDate.now().atStartOfDay().plusHours(1), "EUR", 0,
                        f.holding, 0, PortfolioTransaction.Type.SELL, 0, 0));
        var result = f.preview(10000, f.select(AutomaticTaxonomy.REGION, TaxonomyPriority.HIGH),
                        f.select(AutomaticTaxonomy.SECTOR, TaxonomyPriority.MEDIUM));
        assertThat(result.optimization().status()).isEqualTo(NewMoneyStatus.INVALID_ALLOCATION);
        assertThat(result.adjustments()).isEmpty();
        assertThat(result.warnings()).anyMatch(w -> w.contains("Missing current price"));
    }

    @Test
    void onePurchaseVectorBalancesConflictsAndAllowsIndividualWorsening()
    {
        var f = new Fixture(); f.conflict();
        var result = f.preview(10000, f.select(AutomaticTaxonomy.REGION, TaxonomyPriority.HIGH),
                        f.select(AutomaticTaxonomy.SECTOR, TaxonomyPriority.LOW));
        budget(result, 10000);
        assertThat(f.purchased(result, f.a)).isEqualTo(1250);
        assertThat(f.purchased(result, f.b)).isEqualTo(8750);
        var region = result.optimization().taxonomies().get(0);
        var sector = result.optimization().taxonomies().get(1);
        assertThat(region.impact()).isEqualTo(TargetImpact.IMPROVED);
        assertThat(sector.impact()).isEqualTo(TargetImpact.WORSENED);
        assertThat(region.normalizedWeight()).isEqualTo(.75);
        assertThat(region.errorBefore()).isEqualByComparingTo("0.5");
        assertThat(region.errorAfter()).isEqualByComparingTo("0.0625");
        assertThat(sector.errorBefore()).isZero();
        assertThat(sector.errorAfter()).isEqualByComparingTo("0.1875");
        assertThat(sector.relativeImprovement()).isNull();
        assertThat(result.optimization().combined().objectiveBefore()).isEqualByComparingTo("0.1875");
        assertThat(result.optimization().combined().objectiveAfter().doubleValue()).isCloseTo(.01171875, within(1e-12));
        assertThat(result.optimization().combined().improvement()).isPositive();
        assertThat(result.optimization().exactTargetReachable()).isFalse();
    }

    @Test
    void priorityChangesTheGlobalCompromise()
    {
        var f = new Fixture(); f.conflict();
        for (var weights : List.of(List.of(TaxonomyPriority.HIGH, TaxonomyPriority.LOW),
                        List.of(TaxonomyPriority.MEDIUM, TaxonomyPriority.MEDIUM), List.of(TaxonomyPriority.LOW, TaxonomyPriority.HIGH)))
        {
            var result = f.preview(10000, f.select(AutomaticTaxonomy.REGION, weights.get(0)), f.select(AutomaticTaxonomy.SECTOR, weights.get(1)));
            long expected = Math.round(5000.0 * weights.get(1).weight / (weights.get(0).weight + weights.get(1).weight));
            budget(result, 10000);
            assertThat(f.purchased(result, f.a)).isEqualTo(expected);
        }
    }

    @Test
    void allFourTaxonomiesAndBothGeographiesAreSupportedInStableOrder()
    {
        var f = new Fixture(); f.conflict();
        f.dimension(AutomaticTaxonomy.ASSET_CLASS, 10000, 10000, 0);
        f.dimension(AutomaticTaxonomy.COUNTRY, 10000, 10000, 0);
        var selections = new TaxonomySelection[] { f.select(AutomaticTaxonomy.COUNTRY, TaxonomyPriority.LOW),
                        f.select(AutomaticTaxonomy.ASSET_CLASS, TaxonomyPriority.MEDIUM),
                        f.select(AutomaticTaxonomy.SECTOR, TaxonomyPriority.MEDIUM), f.select(AutomaticTaxonomy.REGION, TaxonomyPriority.HIGH) };
        var result = f.preview(10001, selections);
        budget(result, 10001);
        assertThat(result.optimization().taxonomies()).extracting(TaxonomyImpact::taxonomy)
                        .containsExactly(AutomaticTaxonomy.REGION, AutomaticTaxonomy.SECTOR, AutomaticTaxonomy.ASSET_CLASS, AutomaticTaxonomy.COUNTRY);
        assertThat(result.optimization().taxonomies()).extracting(TaxonomyImpact::normalizedWeight).containsExactly(.375, .25, .25, .125);
        assertThat(result.warnings()).anyMatch(w -> w.contains("geography more influence"));
        java.util.Collections.reverse(Arrays.asList(selections));
        assertThat(f.preview(10001, selections)).isEqualTo(result);
    }

    @Test
    void invalidMissingAndEmptyTargetsAreExcludedAndWeightsRenormalized()
    {
        var f = new Fixture(); f.conflict();
        f.sector.getRoot().getChildren().getFirst().setWeight(1000);
        var result = f.preview(10000, f.select(AutomaticTaxonomy.REGION, TaxonomyPriority.HIGH),
                        f.select(AutomaticTaxonomy.SECTOR, TaxonomyPriority.MEDIUM), f.select(AutomaticTaxonomy.COUNTRY, TaxonomyPriority.LOW));
        budget(result, 10000);
        assertThat(result.optimization().taxonomies()).extracting(TaxonomyImpact::impact)
                        .containsExactly(TargetImpact.IMPROVED, TargetImpact.EXCLUDED, TargetImpact.EXCLUDED);
        assertThat(result.optimization().taxonomies().getFirst().normalizedWeight()).isEqualTo(1);
        assertThat(result.warnings()).noneMatch(w -> w.contains("excluded:") || w.contains("geography more influence"));
        assertThat(result.optimization().taxonomies().get(1).exclusionReason()).contains("100%");
        assertThatThrownBy(() -> f.preview(100, f.select(AutomaticTaxonomy.SECTOR, TaxonomyPriority.HIGH)))
                        .hasMessageContaining("No valid active taxonomy");
        f.sector.getRoot().getChildren().clear();
        assertThatThrownBy(() -> f.preview(100, f.select(AutomaticTaxonomy.SECTOR, TaxonomyPriority.HIGH)))
                        .hasMessageContaining("No relevant target classifications");
        assertThatThrownBy(() -> f.preview(100)).hasMessageContaining("No valid active taxonomy");
        assertThatThrownBy(() -> f.preview(100, f.select(AutomaticTaxonomy.REGION, TaxonomyPriority.HIGH),
                        f.select(AutomaticTaxonomy.REGION, TaxonomyPriority.LOW))).hasMessageContaining("only once");
    }

    @Test
    void emptyZeroTargetCategoriesDoNotDiluteNormalization()
    {
        var f = new Fixture(); f.conflict();
        var selected = new TaxonomySelection[] { f.select(AutomaticTaxonomy.REGION, TaxonomyPriority.HIGH),
                        f.select(AutomaticTaxonomy.SECTOR, TaxonomyPriority.MEDIUM) };
        var before = f.preview(10000, selected);
        for (int i = 0; i < 30; i++) f.child(f.sector.getRoot(), "Empty " + i, 0);
        var after = f.preview(10000, selected);
        budget(after, 10000);
        assertThat(after.adjustments()).isEqualTo(before.adjustments());
        assertThat(after.optimization().taxonomies().get(1).relevantClassificationCount()).isEqualTo(2);
        assertThat(after.optimization().combined()).isEqualTo(before.optimization().combined());
    }

    @Test
    void moreSectorClassificationsDoNotAutomaticallyOverpowerRegion()
    {
        var f = new Fixture(); f.conflict();
        var selected = new TaxonomySelection[] { f.select(AutomaticTaxonomy.REGION, TaxonomyPriority.HIGH),
                        f.select(AutomaticTaxonomy.SECTOR, TaxonomyPriority.LOW) };
        var before = f.preview(10000, selected);
        // Expand each Sector branch into a chain of 100% children. This triples
        // Sector's participating rows while preserving exactly the same exposure.
        for (var parent : f.sector.getRoot().getChildren())
        {
            var child = f.child(parent, parent.getName() + " detail", 10000);
            var leaf = f.child(child, child.getName() + " leaf", 10000);
            parent.getAssignments().forEach(leaf::addAssignment);
            parent.getAssignments().clear();
        }
        var after = f.preview(10000, selected);
        budget(after, 10000);
        assertThat(after.optimization().taxonomies().get(1).relevantClassificationCount()).isEqualTo(6);
        assertThat(after.adjustments()).isEqualTo(before.adjustments());
        assertThat(after.optimization().combined()).isEqualTo(before.optimization().combined());
    }

    @Test
    void centProjectionUsesCombinedObjectiveAndExactBudgetForOddAmounts()
    {
        for (int budget : new int[] { 1, 3, 99, 101 })
        {
            var f = new Fixture(); f.conflict();
            var result = f.preview(budget, f.select(AutomaticTaxonomy.REGION, TaxonomyPriority.HIGH), f.select(AutomaticTaxonomy.SECTOR, TaxonomyPriority.LOW));
            budget(result, budget);
            // Independent enumeration with canonical PP rounding, not solver coefficients.
            double best = Double.POSITIVE_INFINITY;
            for (int a = 0; a <= budget; a++) best = Math.min(best, f.objective(a, budget - a));
            assertThat(result.optimization().combined().objectiveAfter().doubleValue()).isCloseTo(best, within(1e-12));
        }
    }

    @Test
    void sparseEquivalenceIncludesSectorEvenWhenRegionIsIdentical()
    {
        var f = new Fixture(); f.conflict();
        f.region.getRoot().getChildren().getFirst().getAssignments().removeIf(a -> a.getInvestmentVehicle() == f.a);
        f.region.getRoot().getChildren().get(1).addAssignment(new Assignment(f.a));
        var regionOnly = f.preview(10000, f.select(AutomaticTaxonomy.REGION, TaxonomyPriority.HIGH));
        assertThat(regionOnly.adjustments()).hasSize(1);
        var both = f.preview(10000, f.select(AutomaticTaxonomy.REGION, TaxonomyPriority.HIGH), f.select(AutomaticTaxonomy.SECTOR, TaxonomyPriority.MEDIUM));
        budget(both, 10000);
        assertThat(both.adjustments()).hasSize(2);
        assertThat(f.purchased(both, f.a)).isEqualTo(5000);
        assertThat(both.optimization().exactTargetReachable()).isTrue();
    }

    @Test
    void exactReachabilityCannotBeInferredFromRegionAlone()
    {
        var f = new Fixture(); f.conflict();
        // All candidates have zero Sector-left exposure: Region can reach its target,
        // Sector cannot maintain its currently exact target after investing.
        f.sector.getRoot().getChildren().getFirst().getAssignments().removeIf(a -> a.getInvestmentVehicle() == f.a);
        f.sector.getRoot().getChildren().get(1).addAssignment(new Assignment(f.a));
        var result = f.preview(10000, f.select(AutomaticTaxonomy.REGION, TaxonomyPriority.HIGH), f.select(AutomaticTaxonomy.SECTOR, TaxonomyPriority.LOW));
        budget(result, 10000);
        assertThat(result.optimization().taxonomies().getFirst().errorAfter()).isZero();
        assertThat(result.optimization().exactTargetReachable()).isFalse();
    }

    @Test
    void noImprovingFullBudgetDoesNotClaimSuccess()
    {
        var f = new Fixture(); f.conflict();
        var result = f.preview(10000, f.select(AutomaticTaxonomy.SECTOR, TaxonomyPriority.HIGH));
        assertThat(result.optimization().status()).isEqualTo(NewMoneyStatus.NO_IMPROVEMENT);
        assertThat(result.adjustments()).isEmpty();
        assertThat(result.warnings()).anyMatch(w -> w.contains("No improving full-budget"));
    }

    @Test
    void compiledProjectionMatchesCanonicalPpForNestedSplitRootInternalAndUnassignedMoney()
    {
        var f = new Fixture(); f.conflict();
        var root = f.region.getRoot(); root.getChildren().clear();
        root.addAssignment(new Assignment(f.a, 1234));
        var parent = f.child(root, "Parent", 10000);
        parent.addAssignment(new Assignment(f.a, 2222));
        var l = f.child(parent, "L", 3333); var r = f.child(parent, "R", 6667);
        l.addAssignment(new Assignment(f.holding));
        l.addAssignment(new Assignment(f.a, 3000)); r.addAssignment(new Assignment(f.a, 3544));
        l.addAssignment(new Assignment(f.b, 1234)); r.addAssignment(new Assignment(f.b, 4321));
        var allocation = new TaxonomyAllocation(f.client, f.region, f.snapshot());
        var compiled = allocation.new PurchaseProjection(List.of(f.a, f.b));
        for (long a : new long[] { 0, 1, 2, 31, 99999 })
        {
            var expected = new TaxonomyAllocation(f.client, f.region, f.snapshot(), Map.of(f.a, Money.of("EUR", a), f.b, Money.of("EUR", 101)));
            var actual = compiled.project(new long[] { a, 101 });
            assertThat(actual.actual()).containsExactly(expected.nodes.values().stream().mapToLong(n -> n.actual.getAmount()).toArray());
            assertThat(actual.target()).containsExactly(expected.nodes.values().stream().mapToLong(n -> n.target.getAmount()).toArray());
            assertThat(actual.unassigned()).isEqualTo(expected.unassignedValue.getAmount());
        }
        budget(f.preview(10001, f.select(AutomaticTaxonomy.REGION, TaxonomyPriority.HIGH), f.select(AutomaticTaxonomy.SECTOR, TaxonomyPriority.LOW)), 10001);
    }

    @Test
    void disposableLargePortfolioWith120CandidatesAndAllTaxonomies()
    {
        var f = new Fixture(); f.conflict();
        f.dimension(AutomaticTaxonomy.ASSET_CLASS, 10000, 10000, 0);
        f.dimension(AutomaticTaxonomy.COUNTRY, 10000, 10000, 0);
        for (int i = 0; i < 118; i++)
        {
            var security = f.security("Candidate " + i, 400000);
            for (var t : f.client.getTaxonomies())
            {
                int left = (i % 10) * 1000;
                t.getRoot().getChildren().getFirst().addAssignment(new Assignment(security, left));
                t.getRoot().getChildren().get(1).addAssignment(new Assignment(security, 10000 - left));
            }
        }
        var selected = new TaxonomySelection[] { f.select(AutomaticTaxonomy.REGION, TaxonomyPriority.HIGH),
                        f.select(AutomaticTaxonomy.SECTOR, TaxonomyPriority.MEDIUM), f.select(AutomaticTaxonomy.ASSET_CLASS, TaxonomyPriority.MEDIUM),
                        f.select(AutomaticTaxonomy.COUNTRY, TaxonomyPriority.LOW) };
        long start = System.nanoTime();
        var result = f.preview(200001, selected);
        budget(result, 200001);
        assertThat(f.preview(200001, selected)).isEqualTo(result);
        System.out.printf("Multi-taxonomy disposable problem: 120 candidates, 12 matrix rows (8 scored), 120x120 Hessian, 1 equality; two solves %.3fs%n", (System.nanoTime() - start) / 1e9);
    }

    private static void budget(RebalancePreview result, long cents)
    {
        assertThat(result.optimization().status()).withFailMessage("%s", result.warnings()).isEqualTo(NewMoneyStatus.OPTIMIZED);
        assertThat(result.adjustments()).allSatisfy(a -> assertThat(a.adjustment().amount()).isPositive());
        assertThat(result.adjustments().stream().map(a -> a.adjustment().amount()).reduce(BigDecimal.ZERO, BigDecimal::add))
                        .isEqualByComparingTo(BigDecimal.valueOf(cents, 2));
        assertThat(result.residual().amount()).isZero();
    }

    static final class Fixture
    {
        final Client client = new Client();
        final Portfolio portfolio = new Portfolio("Portfolio");
        final Security holding, a, b;
        Taxonomy region, sector;
        Fixture()
        {
            client.setBaseCurrency("EUR"); client.addPortfolio(portfolio);
            holding = security("Holding", 10000); a = security("A", 0); b = security("B", 0);
        }
        void conflict()
        {
            region = dimension(AutomaticTaxonomy.REGION, 10000, 10000, 0);
            sector = dimension(AutomaticTaxonomy.SECTOR, 5000, 10000, 0);
        }
        Taxonomy dimension(AutomaticTaxonomy type, int heldLeft, int aLeft, int bLeft)
        {
            var t = ClientReconstruction.taxonomy(type.externalId(), type.displayName);
            t.setSource(AutomaticTaxonomy.SOURCE);
            var root = new Classification(null, type + " root", type.displayName); t.setRootNode(root); client.addTaxonomy(t);
            var left = child(root, type + " left", 5000); var right = child(root, type + " right", 5000);
            for (var entry : Map.of(holding, heldLeft, a, aLeft, b, bLeft).entrySet())
            {
                left.addAssignment(new Assignment(entry.getKey(), entry.getValue()));
                right.addAssignment(new Assignment(entry.getKey(), 10000 - entry.getValue()));
                t.setUsedForRebalancing(entry.getKey(), entry.getKey() != holding);
            }
            return t;
        }
        Classification child(Classification parent, String name, int weight)
        {
            var child = new Classification(parent, name, name); child.setWeight(weight); parent.addChild(child); return child;
        }
        Security security(String name, long cents)
        {
            var security = new Security(name, "EUR"); client.addSecurity(security);
            if (cents != 0)
            {
                security.addPrice(new SecurityPrice(LocalDate.now(), cents * (Values.Quote.factor() / Values.Amount.factor())));
                portfolio.addTransaction(new PortfolioTransaction(LocalDate.now().atStartOfDay(), "EUR", cents, security,
                                Values.Share.factorize(1), PortfolioTransaction.Type.DELIVERY_INBOUND, 0, 0));
            }
            return security;
        }
        MoneyValue money(long cents) { return new MoneyValue(BigDecimal.valueOf(cents, 2), "EUR"); }
        TaxonomySelection select(AutomaticTaxonomy t, TaxonomyPriority p) { return new TaxonomySelection(t, true, p); }
        TaxonomyService service() { return new TaxonomyService(client, new ExchangeRateProviderFactory(client)); }
        ClientSnapshot snapshot() { return ClientSnapshot.create(client, new CurrencyConverterImpl(new ExchangeRateProviderFactory(client), "EUR"), LocalDate.now()); }
        RebalancePreview preview(long cents, TaxonomySelection... selected)
        { return service().rebalancePreview(region.getId(), new RebalancePreviewRequest(money(cents), RebalanceMode.INVEST_NEW_MONEY, Arrays.asList(selected), ApiDtos.CandidatePolicy.ALL_SECURITIES)); }
        long purchased(RebalancePreview result, Security security)
        { return result.adjustments().stream().filter(a -> a.investmentVehicleId().equals(security.getUUID())).mapToLong(a -> a.adjustment().amount().movePointRight(2).longValueExact()).sum(); }
        double objective(long aValue, long bValue)
        {
            double sum = 0;
            for (var entry : Map.of(region, .75, sector, .25).entrySet())
            {
                var allocation = new TaxonomyAllocation(client, entry.getKey(), snapshot(), Map.of(a, Money.of("EUR", aValue), b, Money.of("EUR", bValue)));
                double squared = allocation.root.children.stream().mapToDouble(n -> Math.pow((double)n.actual.getAmount() - n.target.getAmount(), 2)).sum() / 2;
                sum += entry.getValue() * squared / Math.pow(10000 + aValue + bValue, 2);
            }
            return sum;
        }
    }
}
